package com.naocraftlab.skins.buildlogic;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import static org.junit.jupiter.api.Assertions.*;

public class TextureOwnershipTest {
    @TempDir(factory = ConfiguredScratch.class) Path work;
    static final Path ROOT = Path.of("../..").toAbsolutePath().normalize();
    static final String NATIVE = "net.minecraft.client.renderer.texture.";

    public static class ConfiguredScratch implements TempDirFactory {
        @Override
        public Path createTempDirectory(AnnotatedElementContext element, ExtensionContext extension) throws Exception {
            String configured = System.getenv("TMPDIR");
            Path root = Path.of(configured == null || configured.isBlank()
                    ? System.getProperty("java.io.tmpdir") : configured);
            return Files.createTempDirectory(root, "texture-ownership-");
        }
    }

    @Test void fixtureUsesConfiguredScratchWithoutChangingJvmProperties() throws Exception {
        String configured = System.getenv("TMPDIR");
        Path root = Path.of(configured == null || configured.isBlank()
                ? System.getProperty("java.io.tmpdir") : configured);
        assertEquals(root.toRealPath(), work.toRealPath().getParent());
    }

    @Test void dynamicOldReleasePreservesReplacement() throws Exception { replacement("dynamic-texture-upload", false); }
    @Test void providerOldReleasePreservesReplacement() throws Exception { replacement("provider-texture-upload", true); }

    @Test void featureCleanupDoesNotOwnForeignReplacement() throws Exception {
        try (URLClassLoader loader = compile("provider-texture-upload")) {
            Class<?> idType = loader.loadClass("net.minecraft.resources.Identifier");
            Object id = idType.getConstructor(String.class).newInstance("nclskins:feature");
            Class<?> lifecycle = loader.loadClass("com.naocraftlab.skins.client.NativePlayerSkinLifecycle");
            Object registration = lifecycle.getMethod("pending", String.class).invoke(null, id.toString());
            Class<?> managerType = loader.loadClass(NATIVE + "TextureManager");
            Object manager = managerType.getConstructor().newInstance();
            Class<?> feature = loader.loadClass("com.naocraftlab.skins.compat.client.identifier.FeatureSkinTextureDownloader");
            var ctor = feature.getDeclaredConstructor(Proxy.class, managerType, Executor.class, idType); ctor.setAccessible(true);
            Object downloader = ctor.newInstance(Proxy.NO_PROXY, manager, (Executor) Runnable::run, id);
            Class<?> providerType = loader.loadClass(NATIVE + "TextureProvider");
            Object owned = loader.loadClass(NATIVE + "ExternalTextureProvider").getConstructors()[0]
                    .newInstance(loader.loadClass(NATIVE + "TextureResources").getConstructor().newInstance());
            Object foreign = loader.loadClass(NATIVE + "ExternalTextureProvider").getConstructors()[0]
                    .newInstance(loader.loadClass(NATIVE + "TextureResources").getConstructor().newInstance());
            var remember = Arrays.stream(feature.getMethods()).filter(m -> m.getName().equals("rememberProvider")).findFirst();
            assertTrue(remember.isPresent(), "feature owner must remember its registered provider");
            remember.orElseThrow().invoke(downloader, owned);
            managerType.getMethod("registerProvider", idType, providerType).invoke(manager, id, owned);
            assertEquals(true, feature.getMethod("ownsRegisteredProvider", managerType, idType).invoke(downloader, manager, id));
            managerType.getMethod("registerProvider", idType, providerType).invoke(manager, id, foreign);
            assertEquals(false, feature.getMethod("ownsRegisteredProvider", managerType, idType).invoke(downloader, manager, id));
            assertEquals(true, feature.getMethod("mayPublish", idType).invoke(downloader, id));
            registration.getClass().getMethod("retire").invoke(registration);
            assertEquals(false, feature.getMethod("mayPublish", idType).invoke(downloader, id));
            assertSame(foreign, ((Map<?, ?>) managerType.getField("textures").get(manager)).get(id));
        }
    }

    @Test void legacyOldReleasePreservesReplacement() throws Exception { registryReplacement("resource-location-legacy", "playerinfo"); }
    @Test void modernOldReleasePreservesReplacement() throws Exception { registryReplacement("resource-location-modern", "skinlookup"); }

    @ParameterizedTest(name = "{0}: {2}")
    @CsvSource({
            "resource-location-legacy, playerinfo, lookupFailure",
            "resource-location-legacy, playerinfo, releaseFailure",
            "resource-location-modern, skinlookup, lookupFailure",
            "resource-location-modern, skinlookup, releaseFailure"
    })
    void registryDeletesStagedSkinWhenNativeCleanupFails(String family, String namespace, String fault)
            throws Exception {
        try (URLClassLoader loader = compile(family)) {
            Class<?> hostType = loader.loadClass("net.minecraft.client.Minecraft");
            Object manager = hostType.getField("manager").get(hostType.getMethod("getInstance").invoke(null));
            Class<?> managerType = manager.getClass();
            Class<?> registryType = loader.loadClass("com.naocraftlab.skins.compat.client.resourcelocation."
                    + namespace + ".ResourceLocationTextureRegistry");
            AutoCloseable registry = (AutoCloseable) registryType.getConstructor().newInstance();
            registryType.getMethod("registerSkin", String.class, byte[].class)
                    .invoke(registry, "a".repeat(64), skinPng());
            Map<?, ?> entries = (Map<?, ?>) managerType.getField("textures").get(manager);
            assertEquals(1, entries.size());
            Object texture = entries.values().iterator().next();
            Path staged = (Path) texture.getClass().getField("staged").get(texture);
            try {
                assertTrue(Files.isRegularFile(staged), "native texture received the staged file");
                RuntimeException failure = new IllegalStateException(fault);
                managerType.getField(fault).set(manager, failure);

                assertSame(failure, assertThrows(RuntimeException.class, registry::close));
                assertEquals(1, managerType.getField("lookups").getInt(manager));
                assertEquals(fault.equals("releaseFailure") ? 1 : 0, managerType.getField("releases").getInt(manager));
                assertTrue(Files.notExists(staged), "registry must remove its staged PNG");
                assertTrue(Files.notExists(staged.getParent()), "registry must remove its staging directory");
            } finally {
                Files.deleteIfExists(staged);
                Files.deleteIfExists(staged.getParent());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"constructor", "release"})
    void providerClosesResourcesWhenNativeOperationFails(String phase) throws Exception {
        try (URLClassLoader loader = compile("provider-texture-upload")) {
            Class<?> hostType = loader.loadClass("net.minecraft.client.Minecraft");
            Object host = hostType.getConstructor().newInstance();
            Object manager = hostType.getField("manager").get(host);
            Class<?> managerType = manager.getClass();
            Class<?> idType = loader.loadClass("net.minecraft.resources.Identifier");
            Object id = idType.getConstructor(String.class).newInstance("nclskins:provider-fault");
            Class<?> imageType = loader.loadClass("com.mojang.blaze3d.platform.NativeImage");
            Object image = imageType.getConstructor().newInstance();
            Class<?> external = loader.loadClass(NATIVE + "ExternalTextureProvider");
            Class<?> backend = loader.loadClass("com.naocraftlab.skins.compat.client.identifier.IdentifierNativeTextureBackend");
            Method upload = backend.getDeclaredMethod("upload", hostType, idType, String.class, imageType);
            upload.setAccessible(true);
            Map<?, ?> entries = (Map<?, ?>) managerType.getField("textures").get(manager);
            RuntimeException failure = new IllegalStateException(phase);
            if (phase.equals("constructor")) {
                external.getField("constructorFailure").set(null, failure);
                assertSame(failure, assertThrows(InvocationTargetException.class,
                        () -> upload.invoke(null, host, id, "fault", image)).getCause());
                assertTrue(entries.isEmpty(), "a failed constructor must not publish a provider");
                assertEquals(0, managerType.getField("releases").getInt(manager));
            } else {
                Runnable release = (Runnable) upload.invoke(null, host, id, "fault", image);
                assertNotNull(entries.get(id), "release must start with an owned provider");
                managerType.getField("releaseFailure").set(manager, failure);
                assertSame(failure, assertThrows(RuntimeException.class, release::run));
                assertEquals(1, managerType.getField("releases").getInt(manager));
            }
            Object resources = external.getField("constructorResources").get(null);
            assertNotNull(resources, "provider constructor must receive the owned resources");
            assertEquals(1, resources.getClass().getField("closes").getInt(resources));
            assertEquals(1, imageType.getField("closes").getInt(image));
        }
    }

    void registryReplacement(String family, String namespace) throws Exception {
        try (URLClassLoader loader = compile(family)) {
            Class<?> hostType = loader.loadClass("net.minecraft.client.Minecraft");
            Object host = hostType.getMethod("getInstance").invoke(null);
            Object manager = hostType.getField("manager").get(host);
            Class<?> registry = loader.loadClass("com.naocraftlab.skins.compat.client.resourcelocation." + namespace + ".ResourceLocationTextureRegistry");
            Object a = registry.getConstructor().newInstance();
            Object b = registry.getConstructor().newInstance();
            Class<?> kind = loader.loadClass("com.naocraftlab.skins.client.TextureRegistry$TextureKind");
            Object imageKind = Enum.valueOf(kind.asSubclass(Enum.class), family.endsWith("legacy") ? "PLAYER_SKIN" : "IMAGE");
            byte[] png = skinPng();
            Method register = registry.getMethod("register", kind, String.class, byte[].class);
            register.invoke(a, imageKind, "a".repeat(64), png);
            register.invoke(b, imageKind, "a".repeat(64), png);
            Map<?, ?> entries = (Map<?, ?>) manager.getClass().getField("textures").get(manager);
            Object current = entries.values().iterator().next();
            registry.getMethod("close").invoke(a);
            assertSame(current, entries.values().stream().findFirst().orElse(null), "old registry must preserve replacement");
            registry.getMethod("close").invoke(b);
            registry.getMethod("close").invoke(b);
            assertTrue(entries.isEmpty());
            assertEquals(1, manager.getClass().getField("releases").getInt(manager));
        }
    }

    private static byte[] skinPng() throws java.io.IOException {
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", png);
        return png.toByteArray();
    }

    void replacement(String family, boolean provider) throws Exception {
        try (URLClassLoader loader = compile(family)) {
            Class<?> hostType = loader.loadClass("net.minecraft.client.Minecraft");
            Object host = hostType.getConstructor().newInstance();
            Object manager = hostType.getField("manager").get(host);
            Class<?> idType = loader.loadClass("net.minecraft.resources.Identifier");
            Object id = idType.getConstructor(String.class).newInstance("nclskins:shared");
            Class<?> imageType = loader.loadClass("com.mojang.blaze3d.platform.NativeImage");
            Class<?> backend = loader.loadClass("com.naocraftlab.skins.compat.client.identifier.IdentifierNativeTextureBackend");
            Method upload = backend.getDeclaredMethod("upload", hostType, idType, String.class, imageType);
            upload.setAccessible(true);
            Runnable a = (Runnable) upload.invoke(null, host, id, "A", imageType.getConstructor().newInstance());
            Map<?, ?> entries = (Map<?, ?>) manager.getClass().getField("textures").get(manager);
            Object old = entries.get(id);
            Runnable b = (Runnable) upload.invoke(null, host, id, "B", imageType.getConstructor().newInstance());
            Object current = entries.get(id);
            assertNotSame(old, current);
            a.run();
            assertSame(current, entries.get(id), "old owner must not detach B");
            assertEquals(0, manager.getClass().getField("releases").getInt(manager));
            b.run();
            assertNull(entries.get(id));
            assertEquals(1, manager.getClass().getField("releases").getInt(manager));
            if (provider) {
                Object oldResources = old.getClass().getField("resources").get(old);
                Object newResources = current.getClass().getField("resources").get(current);
                assertEquals(1, oldResources.getClass().getField("closes").getInt(oldResources));
                assertEquals(1, newResources.getClass().getField("closes").getInt(newResources));
            }
        }
    }

    URLClassLoader compile(String family) throws Exception {
        Path output = work.resolve(family); Files.createDirectories(output);
        Map<String, String> names = new HashMap<>();
        names.put(internal(Host.class), "net/minecraft/client/Minecraft");
        names.put(internal(Id.class), "net/minecraft/resources/Identifier");
        names.put(internal(Image.class), "com/mojang/blaze3d/platform/NativeImage");
        names.put(internal(Manager.class), NATIVE.replace('.', '/') + "TextureManager");
        names.put(internal(Dynamic.class), NATIVE.replace('.', '/') + "DynamicTexture");
        names.put(internal(Abstract.class), NATIVE.replace('.', '/') + "AbstractTexture");
        names.put(internal(Resources.class), NATIVE.replace('.', '/') + "TextureResources");
        names.put(internal(Provider.class), NATIVE.replace('.', '/') + "TextureProvider");
        names.put(internal(External.class), NATIVE.replace('.', '/') + "ExternalTextureProvider");
        names.put(internal(Entry.class), "com/naocraftlab/skins/buildlogic/LinkedTextureEntry");
        names.put(internal(Downloader.class), NATIVE.replace('.', '/') + "SkinTextureDownloader");
        names.put(internal(ManagerAccess.class), "com/naocraftlab/skins/compat/client/identifier/mixin/TextureManagerProviderAccessor");
        names.put(internal(EntryAccess.class), "com/naocraftlab/skins/compat/client/identifier/mixin/TextureManagerEntryProviderAccessor");
        names.put(internal(RegisteredAccess.class), "com/naocraftlab/skins/compat/client/identifier/RegisteredTextureAccess");
        names.put(internal(Http.class), NATIVE.replace('.', '/') + "HttpTexture");
        names.put(internal(RegisteredSkin.class), "com/naocraftlab/skins/buildlogic/LinkedRegisteredSkin");
        boolean legacy = family.startsWith("resource-location-");
        if (legacy) {
            names.put(internal(Id.class), "net/minecraft/resources/ResourceLocation");
            names.put(internal(Http.class), NATIVE.replace('.', '/') + "HttpTexture");
            names.put(internal(DefaultSkin.class), "net/minecraft/client/resources/DefaultPlayerSkin");
            names.put(internal(RegisteredSkin.class), "com/naocraftlab/skins/compat/client/resourcelocation/"
                    + (family.endsWith("legacy") ? "playerinfo" : "skinlookup") + "/RegisteredSkinTexture");
        }
        for (Class<?> type : List.of(Host.class, Id.class, Image.class, Manager.class, Dynamic.class,
                Resources.class, Provider.class, External.class, Entry.class, Downloader.class, ManagerAccess.class, EntryAccess.class, RegisteredAccess.class, Http.class, DefaultSkin.class, RegisteredSkin.class, Abstract.class)) {
            if (!names.containsKey(internal(type))) continue;
            ClassWriter writer = new ClassWriter(0);
            try (var input = type.getResourceAsStream("/" + internal(type) + ".class")) {
                new ClassReader(input).accept(new ClassRemapper(writer, new Remapper(Opcodes.ASM9) {
                    @Override public String map(String name) { return names.getOrDefault(name, name); }
                }) {
                    @Override public void visitNestHost(String host) { }
                    @Override public void visitNestMember(String member) { }
                    @Override public void visitInnerClass(String name, String outer, String inner, int access) { }
                }, 0);
            }
            byte[] linked = writer.toByteArray();
            if (legacy && (type == RegisteredSkin.class || type == Http.class)) {
                ClassWriter augmented = new ClassWriter(0);
                new ClassReader(linked).accept(new ClassVisitor(Opcodes.ASM9, augmented) {
                    @Override public void visitEnd() {
                        for (String[] method : List.of(
                                new String[]{"nclskins$skinRegistration", "(Lcom/naocraftlab/skins/client/NativePlayerSkinLifecycle$Registration;)V"},
                                new String[]{"nclskins$admittedSkinTexture", "()V"})) {
                            int access = Opcodes.ACC_PUBLIC | (type == RegisteredSkin.class ? Opcodes.ACC_ABSTRACT : 0);
                            MethodVisitor visitor = super.visitMethod(access, method[0], method[1], null, null);
                            if (type == Http.class) {
                                visitor.visitCode(); visitor.visitInsn(Opcodes.RETURN);
                                visitor.visitMaxs(0, method[1].equals("()V") ? 1 : 2);
                            }
                            visitor.visitEnd();
                        }
                        super.visitEnd();
                    }
                }, 0);
                linked = augmented.toByteArray();
            }
            Path target = output.resolve(names.get(internal(type)) + ".class");
            Files.createDirectories(target.getParent()); Files.write(target, linked);
        }
        String classpath = output.toString();
        List<String> args = new ArrayList<>(List.of("--release", "17", "-sourcepath", ROOT.resolve("client-contract/src/main/java") + java.io.File.pathSeparator + ROOT.resolve("compat/capabilities/textures/identifier/src/main/java"), "-classpath", classpath, "-d", output.toString()));
        Path sources = ROOT.resolve("compat/capabilities/textures/" + family + "/src/main/java");
        try (var files = Files.walk(sources)) { files.filter(p -> p.toString().endsWith(".java")).forEach(p -> args.add(p.toString())); }
        if (family.equals("provider-texture-upload")) {
            args.add(ROOT.resolve("client-contract/src/main/java/com/naocraftlab/skins/client/NativePlayerSkinLifecycle.java").toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, System.out, System.err, args.toArray(String[]::new)), "fixture compilation");
        return new URLClassLoader(new URL[]{output.toUri().toURL()}, getClass().getClassLoader());
    }

    static String internal(Class<?> type) { return type.getName().replace('.', '/'); }
    public static class Id { final String value; public Id(String value) { this.value = value; } public Id(String ns, String path) { value = ns + ":" + path; } public static Id fromNamespaceAndPath(String ns, String path) { return new Id(ns, path); } @Override public String toString() { return value; } @Override public int hashCode() { return value.hashCode(); } @Override public boolean equals(Object other) { return other instanceof Id id && value.equals(id.value); } }
    public static class Image implements AutoCloseable { public int closes; public Image() { } public Image(int width, int height, boolean clear) { } public static Image read(java.io.InputStream input) { return new Image(); } public int getWidth() { return 64; } public int getHeight() { return 64; } public void setPixelRGBA(int x, int y, int value) { } public void close() { closes++; } }
    public static class Host implements Executor { public static final Host INSTANCE = new Host(); public static Host getInstance() { return INSTANCE; } public boolean isSameThread() { return true; } public final Manager manager = new Manager(); public Manager getTextureManager() { return manager; } public Proxy getProxy() { return Proxy.NO_PROXY; } public void execute(Runnable r) { r.run(); } }
    public static class Abstract implements AutoCloseable { public void close() { } }
    public static class Dynamic extends Abstract { public int closes; public Dynamic(Supplier<String> name, Image image) { } public Dynamic(Image image) { } public void close() { closes++; } }
    public static class Resources implements AutoCloseable { public int closes; public static Resources from2dImage(Supplier<String> name, Image image) { return new Resources(); } public void close() { closes++; } }
    public interface Provider<A, B> { }
    public interface ManagerAccess { Map<?, ?> ncl$getEntries(); }
    public interface EntryAccess { Provider<?, ?> ncl$getProvider(); }
    public interface RegisteredAccess { boolean nclskins$isRegistered(Id id, Abstract texture); }
    public static class External implements Provider<Object, Object> {
        public static RuntimeException constructorFailure;
        public static Resources constructorResources;
        public final Resources resources;
        public External(Resources resources) {
            constructorResources = resources;
            if (constructorFailure != null) throw constructorFailure;
            this.resources = resources;
        }
    }
    public static class Entry implements EntryAccess { public Provider provider; public Entry(Provider provider) { this.provider = provider; } public Provider<?, ?> ncl$getProvider() { return provider; } }
    public static class Manager implements ManagerAccess, RegisteredAccess {
        public boolean nclskins$isRegistered(Id id, Abstract texture) { return textures.get(id) == texture; }
        public final Map<Id, Object> textures = new HashMap<>(); public int releases;
        public int lookups;
        public RuntimeException lookupFailure, releaseFailure;
        public Map<?, ?> ncl$getEntries() { Map<Id, Entry> entries = new HashMap<>(); textures.forEach((id, value) -> entries.put(id, new Entry((Provider) value))); return entries; }
        public Id register(String name, Dynamic value) { Id id = new Id("fixture:" + name + "/" + textures.size()); register(id, value); return id; }
        public void register(Id id, Dynamic value) { textures.put(id, value); }
        public void register(Id id, Http value) { textures.put(id, value); }
        public void registerProvider(Id id, Provider value) { textures.put(id, value); }
        public Abstract getTexture(Id id) { return (Abstract) textures.get(id); }
        public Abstract getTexture(Id id, Abstract fallback) {
            lookups++;
            if (lookupFailure != null) throw lookupFailure;
            return (Abstract) textures.getOrDefault(id, fallback);
        }
        public void release(Id id) {
            releases++;
            if (releaseFailure != null) throw releaseFailure;
            Object value = textures.remove(id);
            if (value instanceof Dynamic d) d.close();
        }
    }
    public interface RegisteredSkin { void nclskins$registeredSkinLocation(Id id); }
    public static class Http extends Abstract implements RegisteredSkin {
        public final Path staged;
        public void nclskins$registeredSkinLocation(Id id) { }
        public Http(java.io.File file, String sentinel, Id fallback, boolean legacy, Runnable callback) { staged = file.toPath(); }
        public void close() { }
    }
    public static class DefaultSkin { public static DefaultSkin get(UUID id) { return new DefaultSkin(); } public Id texture() { return new Id("fixture:default"); } public static Id getDefaultSkin() { return new Id("fixture:default"); } }
    public static class Downloader implements AutoCloseable {
        public Downloader(Proxy proxy, Manager manager, Executor executor) { }
        public CompletableFuture<Object> downloadAndRegisterSkin(Id id, Path path, String sentinel, boolean legacy) { return new CompletableFuture<>(); }
        public void close() { }
    }
}
