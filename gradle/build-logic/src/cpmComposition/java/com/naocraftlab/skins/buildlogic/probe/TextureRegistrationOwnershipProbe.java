package com.naocraftlab.skins.buildlogic.probe;

import com.naocraftlab.skins.client.NativePlayerSkinLifecycle;
import com.naocraftlab.skins.client.NativeTextureRegistration;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;
import java.net.Proxy;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import org.objectweb.asm.tree.*;

public final class TextureRegistrationOwnershipProbe {
    private static final String PRODUCT = "com/naocraftlab/skins/compat/client/identifier/";
    private static final String NATIVE = "net/minecraft/client/renderer/texture/";
    private static final String SELF = TextureRegistrationOwnershipProbe.class.getName().replace('.', '/');
    private static final Queue<Runnable> IO = new ArrayDeque<>();
    private static final Queue<Runnable> CLIENT = new ArrayDeque<>();
    private static int creations;
    private static Object creationHook;
    private static Runnable afterCreation;
    private static Client client;
    private static boolean provider;
    private static final List<Image> images = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        if (TextureRegistrationOwnershipProbe.class.getClassLoader().getResource(PRODUCT + "IdentifierNativeTextureBackend.class") == null) {
            System.out.println("Texture registration ownership: identifier backend not selected");
            return;
        }
        provider = TextureRegistrationOwnershipProbe.class.getClassLoader().getResource(PRODUCT + "FeatureSkinTextureDownloader.class") != null;
        Map<String, String> names = new HashMap<>();
        names.put("net/minecraft/client/Minecraft", internal(Client.class));
        names.put("net/minecraft/resources/Identifier", internal(Id.class));
        names.put("com/mojang/blaze3d/platform/NativeImage", internal(Image.class));
        names.put("net/minecraft/core/ClientAsset$Texture", internal(Asset.class));
        names.put(NATIVE + "TextureManager", internal(Manager.class));
        names.put(NATIVE + "AbstractTexture", internal(Texture.class));
        names.put(NATIVE + "DynamicTexture", internal(Dynamic.class));
        names.put(NATIVE + "TextureResources", internal(Resources.class));
        names.put(NATIVE + "TextureProvider", internal(Provider.class));
        names.put(NATIVE + "ExternalTextureProvider", internal(External.class));
        names.put(NATIVE + "SkinTextureDownloader", SELF + "$LinkedDownloader");
        names.put("com/llamalad7/mixinextras/injector/wrapoperation/Operation", internal(Operation.class));
        names.put("com/llamalad7/mixinextras/sugar/ref/LocalRef", internal(Ref.class));
        names.put(PRODUCT + "SneakyUnmodifiedSkinPixels", internal(Pixels.class));
        names.put("com/naocraftlab/skins/runtime/CapeProjection", internal(Projection.class));
        names.put(PRODUCT + "mixin/TextureManagerProviderAccessor", internal(ManagerAccess.class));
        names.put(PRODUCT + "mixin/TextureManagerEntryProviderAccessor", internal(EntryAccess.class));
        List<String> owners = new ArrayList<>(List.of("IdentifierNativeTextureBackend", "IdentifierTextureRegistry", "IdentifierTextureRegistry$NativeTexture"));
        if (provider) owners.addAll(List.of("FeatureSkinTextureDownloader", "FeatureSkinTextureDownloader$1"));
        else owners.addAll(List.of("RegisteredTextureAccess", "SkinTextureRegistrationOwner"));
        owners.forEach(owner -> names.put(PRODUCT + owner, SELF + "$Linked" + owner));
        Map<String, byte[]> definitions = new HashMap<>();
        for (String owner : owners) definitions.put(names.get(PRODUCT + owner).replace('/', '.'), remap(node(PRODUCT + owner), names));
        ClassNode downloader = new ClassNode(Opcodes.ASM9);
        downloader.version = Opcodes.V17; downloader.access = Opcodes.ACC_PUBLIC;
        downloader.name = SELF + "$LinkedDownloader"; downloader.superName = internal(Downloader.class);
        MethodNode init = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", "(Ljava/net/Proxy;L" + internal(Manager.class) + ";Ljava/util/concurrent/Executor;)V", null, null);
        init.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        init.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
        init.instructions.add(new VarInsnNode(Opcodes.ALOAD, 2));
        init.instructions.add(new VarInsnNode(Opcodes.ALOAD, 3));
        init.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, downloader.superName, "<init>", init.desc, false));
        init.instructions.add(new InsnNode(Opcodes.RETURN)); init.maxStack = 4; init.maxLocals = 4;
        downloader.methods.add(init);
        ClassNode downloadHook = node(PRODUCT + "mixin/SkinTextureDownloaderProviderMixin");
        if (provider && args.length > 0) bypassAdmission(downloadHook, "ncl$admitOwnedImage", "mayPublish");
        if (!provider) verifyBinding(downloadHook, "nclskins$captureSkinPixels",
                "registerTextureInManager(Lnet/minecraft/core/ClientAsset$Texture;Lcom/mojang/blaze3d/platform/NativeImage;)Ljava/util/concurrent/CompletableFuture;");
        merge(downloader, downloadHook, names);
        definitions.put(downloader.name.replace('/', '.'), remap(downloader, names));
        String managerName = SELF + "$LinkedManager";
        if (!provider) {
            ClassNode manager = new ClassNode(Opcodes.ASM9);
            manager.version = Opcodes.V17; manager.access = Opcodes.ACC_PUBLIC;
            manager.name = managerName; manager.superName = internal(Manager.class);
            MethodNode ctor = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
            ctor.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
            ctor.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, manager.superName, "<init>", "()V", false));
            ctor.instructions.add(new InsnNode(Opcodes.RETURN)); ctor.maxStack = 1; ctor.maxLocals = 1;
            manager.methods.add(ctor);
            ClassNode hook = node(PRODUCT + "mixin/TextureManagerRegistrationMixin");
            verifyBinding(hook, "nclskins$publishRegisteredSkin",
                    "register(Lnet/minecraft/resources/Identifier;Lnet/minecraft/client/renderer/texture/AbstractTexture;)V");
            if (Arrays.asList(args).contains("missing-admission")) bypassImageOwner(hook);
            verifyCreationSite();
            ClassNode creation = node(PRODUCT + "mixin/DynamicTextureRegistrationMixin");
            if (Arrays.asList(args).contains("missing-creation")) bypassAdmission(creation, "nclskins$createOwned", "isCurrent");
            creation.access = Opcodes.ACC_PUBLIC;
            creation.methods.stream().filter(m -> m.name.equals("<init>")).forEach(m -> m.access = Opcodes.ACC_PUBLIC);
            names.put(creation.name, SELF + "$LinkedCreation");
            definitions.put((SELF + "$LinkedCreation").replace('/', '.'), remap(creation, names));
            merge(manager, hook, names);
            definitions.put(managerName.replace('/', '.'), remap(manager, names));
        }
        ClassLoader loader = new ClassLoader(TextureRegistrationOwnershipProbe.class.getClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = definitions.get(name);
                if (bytes == null) throw new ClassNotFoundException(name);
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        Class<?> registry = loader.loadClass(names.get(PRODUCT + "IdentifierTextureRegistry").replace('/', '.'));
        Manager manager = provider ? new Manager() : (Manager) loader.loadClass(managerName.replace('/', '.')).getConstructor().newInstance();
        client = new Client(manager);
        if (!provider) creationHook = loader.loadClass((SELF + "$LinkedCreation").replace('/', '.')).getConstructor().newInstance();
        List<String> modes = args.length == 0 ? List.of("normal", "retired-before-io", "retired-before-client", "foreign")
                : List.of("retired-before-client");
        if (!provider) {
            modes = args.length == 0 ? List.of("normal", "retired-before-io", "retired-before-client", "retired-before-register", "foreign")
                    : List.of(args[0].equals("missing-creation") ? "retired-before-client" : "retired-before-register");
        }
        for (String mode : modes) {
            int imageStart = images.size();
            int beforeCreate = creations;
            int releases = manager.releases, registrations = manager.registrations;
            Object owner = registry.getConstructor().newInstance();
            byte[] png = png();
            Object handle = registry.getMethod("registerSkin", String.class, byte[].class).invoke(owner, "a".repeat(64), png);
            String path = (String) handle.getClass().getMethod("location").invoke(handle);
            check(!IO.isEmpty() && CLIENT.isEmpty(), "real backend schedules held download before client admission");
            if (mode.equals("retired-before-io")) registry.getMethod("close").invoke(owner);
            drain(IO);
            if (!provider && mode.equals("retired-before-io")) {
                check(CLIENT.isEmpty(), "retired image is rejected before scheduling native registration");
            } else {
                check(!CLIENT.isEmpty(), "download completion queues client callback separately");
            }
            if (mode.equals("retired-before-client")) registry.getMethod("close").invoke(owner);
            if (mode.equals("retired-before-register")) afterCreation = () -> {
                try { registry.getMethod("close").invoke(owner); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            };
            drain(CLIENT);
            check(afterCreation == null, "retirement between creation and register must run");
            boolean retired = mode.startsWith("retired");
            if (!provider) check(creations == beforeCreate + (retired && !mode.equals("retired-before-register") ? 0 : 1),
                    "only current images may create native textures: " + mode);
            if (retired) {
                check(manager.registrations == registrations, "retired download must not restore native registration: " + mode);
                check(!manager.byPath.containsKey(new Id(path)), "retired registration remains absent");
                check(images.get(imageStart).closes == 1, "rejected downloaded image closes exactly once");
            } else {
                check(manager.registrations == registrations + 1, "ordinary callback registers once");
                check(NativePlayerSkinLifecycle.isReady(path), "real owner completion becomes ready");
                Object owned = manager.byPath.get(new Id(path));
                Object foreign = null;
                if (mode.equals("foreign")) {
                    foreign = provider ? new External(new Resources()) : new Dynamic(() -> "foreign", new Image());
                    if (provider) manager.registerProvider(new Id(path), (Provider<?, ?>) foreign);
                    else {
                        check(creations == beforeCreate + 2, "unbound image creates a texture once");
                        manager.register(new Id(path), (Texture) foreign);
                    }
                }
                registry.getMethod("close").invoke(owner);
                registry.getMethod("close").invoke(owner);
                if (mode.equals("foreign")) {
                    check(manager.byPath.get(new Id(path)) == foreign, "old cleanup preserves exact foreign mapping");
                    check(manager.releases == releases, "foreign mapping is not released");
                    if (provider) check(((External) foreign).resources.closes == 0, "foreign provider resources remain owned");
                    manager.byPath.remove(new Id(path));
                } else {
                    check(!manager.byPath.containsKey(new Id(path)) && manager.releases == releases + 1, "ordinary repeated owner close releases exact registration once");
                }
                if (provider) check(((External) owned).resources.closes == 1, "owned provider resources close exactly once");
                else check(((Texture) owned).closes == 1, "owned dynamic resource closes exactly once");
            }
            registry.getMethod("close").invoke(owner);
            check(IO.isEmpty() && CLIENT.isEmpty(), "both lanes settle");
            if (!provider) {
                check(NativeTextureRegistration.forImage(images.get(imageStart)) == null,
                        "image ownership clears after success and rejection");
            }
            check(NativePlayerSkinLifecycle.registration(path).isEmpty(), "real lifecycle retired without revival");
            System.out.println("Texture registration " + (provider ? "provider" : "dynamic") + " " + mode + " PASS");
        }
        if (args.length == 0 && !provider) {
            try {
                main(new String[]{"missing-creation"});
                throw new AssertionError("missing creation predicate was accepted");
            } catch (AssertionError expected) {
                check(expected.getMessage().equals("only current images may create native textures: retired-before-client"),
                        "creation sensitivity must fail before registration: " + expected);
                check(IO.isEmpty() && CLIENT.isEmpty(), "creation sensitivity lanes settle");
                System.out.println("Texture creation admission sensitivity rejected");
            }
        }
        if (args.length == 0) {
            try {
                main(new String[]{"missing-admission"});
                throw new AssertionError("missing admission mutant was accepted");
            } catch (AssertionError expected) {
                check(expected.getMessage().equals("retired download must not restore native registration: " + (provider ? "retired-before-client" : "retired-before-register")),
                        "sensitivity rejects the intended registration side effect, not setup or another guarantee: " + expected);
                check(IO.isEmpty() && CLIENT.isEmpty(), "sensitivity lanes settle");
                System.out.println("Texture registration missing-admission sensitivity rejected by late-registration assertion");
            }
        }
    }

    private static void verifyCreationSite() throws Exception {
        ClassNode texture = node(NATIVE + "DynamicTexture");
        MethodNode ctor = texture.methods.stream().filter(m -> m.name.equals("<init>") && m.desc.equals(
                "(Ljava/util/function/Supplier;Lcom/mojang/blaze3d/platform/NativeImage;)V")).findFirst().orElseThrow();
        int calls = 0;
        boolean stored = false;
        for (AbstractInsnNode insn : ctor.instructions) {
            if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTFIELD
                    && field.owner.equals(texture.name) && field.name.equals("pixels")
                    && field.desc.equals("Lcom/mojang/blaze3d/platform/NativeImage;")) stored = true;
            if (insn instanceof MethodInsnNode call && call.owner.equals(texture.name) && call.name.equals("createTexture")
                    && call.desc.equals("(Ljava/util/function/Supplier;)V")) {
                check(stored, "native pixels must be available before GPU creation");
                calls++;
            }
        }
        check(calls == 1, "one native texture creation point");
    }

    private static byte[] png() throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", out);
        return out.toByteArray();
    }
    private static void drain(Queue<Runnable> queue) { while (!queue.isEmpty()) queue.remove().run(); }
    private static InputStream resource(String owner) { return TextureRegistrationOwnershipProbe.class.getClassLoader().getResourceAsStream(owner + ".class"); }
    private static ClassNode node(String owner) throws Exception {
        ClassNode node = new ClassNode(Opcodes.ASM9);
        try (InputStream input = resource(owner)) { if (input == null) throw new AssertionError("missing selected class " + owner); new ClassReader(input).accept(node, 0); }
        return node;
    }
    private static byte[] remap(ClassNode node, Map<String, String> names) {
        ClassWriter writer = new ClassWriter(0);
        node.accept(new ClassRemapper(writer, new Remapper(Opcodes.ASM9) { @Override public String map(String name) { return names.getOrDefault(name, name); } }));
        return writer.toByteArray();
    }
    private static void bypassAdmission(ClassNode mixin, String name, String predicate) {
        MethodNode method = mixin.methods.stream().filter(candidate -> candidate.name.equals(name)).findFirst().orElseThrow();
        int mutations = 0;
        for (AbstractInsnNode instruction : method.instructions.toArray()) {
            if (instruction instanceof MethodInsnNode call && call.name.equals(predicate) && call.desc.endsWith(")Z")) {
                InsnList bypass = new InsnList();
                bypass.add(new InsnNode(Opcodes.POP)); bypass.add(new InsnNode(Opcodes.ICONST_1));
                method.instructions.insert(call, bypass); mutations++;
            }
        }
        check(mutations == 1, "one compiled admission predicate bypass, preserving registration witness and cleanup");
    }
    private static void bypassImageOwner(ClassNode mixin) {
        MethodNode method = mixin.methods.stream().filter(candidate -> candidate.name.equals("nclskins$publishRegisteredSkin")).findFirst().orElseThrow();
        int mutations = 0;
        for (AbstractInsnNode instruction : method.instructions.toArray()) {
            if (instruction instanceof MethodInsnNode call && call.owner.equals(internal(NativeTextureRegistration.class))
                    && call.name.equals("forImage")) {
                InsnList bypass = new InsnList();
                bypass.add(new InsnNode(Opcodes.POP)); bypass.add(new InsnNode(Opcodes.ACONST_NULL));
                method.instructions.insert(call, bypass); mutations++;
            }
        }
        check(mutations == 1, "one compiled image-owner lookup bypass");
    }
    private static void verifyBinding(ClassNode mixin, String name, String descriptor) {
        MethodNode method = mixin.methods.stream().filter(candidate -> candidate.name.equals(name)).findFirst().orElseThrow();
        AnnotationNode binding = method.visibleAnnotations.stream().filter(annotation -> annotation.desc.equals("Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;")).findFirst().orElseThrow();
        Map<String, Object> values = new HashMap<>();
        for (int index = 0; index < binding.values.size(); index += 2) values.put((String) binding.values.get(index), binding.values.get(index + 1));
        check(values.equals(Map.of("method", List.of(descriptor),
                "require", 1, "expect", 1, "allow", 1)), "compiled admission hook has exact required native register binding");
    }
    private static void merge(ClassNode target, ClassNode mixin, Map<String, String> names) {
        names.put(mixin.name, target.name);
        mixin.fields.stream().filter(field -> !field.name.equals("textureManager") && !field.name.equals("byPath")).forEach(target.fields::add);
        mixin.methods.stream().filter(method -> !method.name.equals("<init>")).forEach(target.methods::add);
        target.interfaces.addAll(mixin.interfaces);
    }
    private static String internal(Class<?> type) { return type.getName().replace('.', '/'); }
    private static void check(boolean condition, String reason) { if (!condition) throw new AssertionError(reason); }
    private static Object invoke(Object receiver, String name, Object[] args, Operation<?> fallback) {
        Method method = null;
        for (Class<?> type = receiver.getClass(); type != null && method == null; type = type.getSuperclass()) {
            method = Arrays.stream(type.getDeclaredMethods()).filter(candidate -> candidate.getName().equals(name)).findFirst().orElse(null);
        }
        if (method == null) return fallback.call(args);
        try { method.setAccessible(true); return method.invoke(receiver, args); }
        catch (InvocationTargetException failure) { Throwable cause = failure.getCause(); if (cause instanceof RuntimeException runtime) throw runtime; if (cause instanceof Error error) throw error; throw new AssertionError(cause); }
        catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }

    public interface Operation<T> { T call(Object... args); }
    public interface Ref<T> { T get(); void set(T value); }
    public static final class Holder<T> implements Ref<T> { private T value; public T get() { return value; } public void set(T value) { this.value = value; } }
    public record Id(String value) { public static Id fromNamespaceAndPath(String namespace, String path) { return new Id(namespace + ':' + path); } public String getNamespace() { return value.substring(0, value.indexOf(':')); } @Override public String toString() { return value; } }
    public interface Asset { Id texturePath(); }
    public record Downloaded(Id texturePath) implements Asset { }
    public interface Pixels { int[] nclskins$takeUnmodifiedSkinPixels(); void nclskins$rememberUnmodifiedSkinPixels(int[] pixels); }
    public static class Image implements AutoCloseable, Pixels {
        public int closes;
        public Image() { images.add(this); }
        public Image(int width, int height, boolean clear) { this(); }
        public static Image read(InputStream input) { return new Image(); }
        public int getWidth() { return 64; } public int getHeight() { return 64; }
        public int getPixel(int x, int y) { return 0; } public void setPixelABGR(int x, int y, int value) { }
        public int[] nclskins$takeUnmodifiedSkinPixels() { return null; } public void nclskins$rememberUnmodifiedSkinPixels(int[] pixels) { }
        public void close() { closes++; }
    }
    public static class Texture implements AutoCloseable { public int closes; public void close() { closes++; } }
    public static class Dynamic extends Texture {
        private final Image image;
        public Dynamic(Supplier<String> name, Image image) {
            this.image = image;
            Operation<Void> create = args -> {
                check(args[0] == this && args[1] == name, "constructor preserves receiver and label");
                creations++;
                Runnable action = afterCreation;
                afterCreation = null;
                if (action != null) action.run();
                return null;
            };
            invoke(creationHook, "nclskins$createOwned", new Object[]{this, name, create}, create);
        }
        public Image getPixels() { return image; }
        @Override public void close() { super.close(); image.close(); }
    }
    public static class Resources implements AutoCloseable {
        public int closes;
        public Resources() { }
        public static Resources from2dImage(Supplier<String> name, Image image) { return new Resources(); }
        public void close() { closes++; }
    }
    public interface Provider<A, B> { }
    public static class External implements Provider<Object, Object> { public final Resources resources; public External(Resources resources) { this.resources = resources; } }
    public interface EntryAccess { Provider<?, ?> ncl$getProvider(); }
    public record Entry(Provider<?, ?> ncl$getProvider) implements EntryAccess { }
    public interface ManagerAccess { Map<?, ?> ncl$getEntries(); }
    public static class Manager implements ManagerAccess {
        public final Map<Id, Object> byPath = new HashMap<>();
        public int releases, registrations;
        public void register(Id id, Texture texture) {
            Operation<Void> commit = args -> { Object old = byPath.put((Id) args[0], args[1]); if (old instanceof Texture previous) previous.close(); registrations++; return null; };
            invoke(this, "nclskins$publishRegisteredSkin", new Object[]{id, texture, commit}, commit);
        }
        public Texture getTexture(Id id) { return (Texture) byPath.get(id); }
        public void registerProvider(Id id, Provider<?, ?> value) { byPath.put(id, value); registrations++; }
        public Map<?, ?> ncl$getEntries() { Map<Id, Entry> result = new HashMap<>(); byPath.forEach((id, value) -> result.put(id, new Entry((Provider<?, ?>) value))); return result; }
        public void release(Id id) { releases++; Object value = byPath.remove(id); if (value instanceof Texture texture) texture.close(); }
    }
    public static class Client implements Executor {
        public final Manager manager;
        public Client(Manager manager) { this.manager = manager; }
        public static Client getInstance() { return client; }
        public boolean isSameThread() { return true; }
        public Manager getTextureManager() { return manager; }
        public Proxy getProxy() { return Proxy.NO_PROXY; }
        public void execute(Runnable task) { CLIENT.add(task); }
    }
    public static class Downloader implements AutoCloseable {
        public final Manager textureManager;
        private final Executor executor;
        private final Map<Id, Resources> owned = new HashMap<>();
        public Downloader(Proxy proxy, Manager manager, Executor executor) { textureManager = manager; this.executor = executor; }
        public CompletableFuture<Asset> downloadAndRegisterSkin(Id id, Path path, String sentinel, boolean legacy) {
            CompletableFuture<Asset> ready = new CompletableFuture<>();
            if (!provider) {
                IO.add(() -> {
                    Image image = new Image();
                    Asset asset = new Downloaded(id);
                    Operation<CompletableFuture<Asset>> enqueue = args -> {
                        CompletableFuture<Asset> result = new CompletableFuture<>();
                        executor.execute(() -> {
                            try {
                                textureManager.register((Id) ((Asset) args[0]).texturePath(), new Dynamic(() -> "fixture", (Image) args[1]));
                                result.complete((Asset) args[0]);
                            } catch (Throwable failure) { result.completeExceptionally(failure); }
                        });
                        return result;
                    };
                    try {
                        CompletableFuture<?> submitted = (CompletableFuture<?>) invoke(this, "nclskins$captureSkinPixels",
                                new Object[]{asset, image, enqueue}, enqueue);
                        submitted.whenComplete((completed, failure) -> {
                            if (failure == null) ready.complete((Asset) completed);
                            else ready.completeExceptionally(failure);
                        });
                    } catch (Throwable failure) { ready.completeExceptionally(failure); }
                });
                return ready;
            }
            IO.add(() -> { Image image = new Image(); executor.execute(() -> {
                try {
                    Asset asset = new Downloaded(id);
                        Operation<Asset> body = args -> {
                            Resources resource = Resources.from2dImage(() -> "fixture", image);
                            External external = new External(resource); Holder<Provider<?, ?>> ref = new Holder<>();
                            Operation<Void> register = ignored -> { textureManager.registerProvider(id, external); return null; };
                            invoke(this, "ncl$registerSkinProvider", new Object[]{textureManager, id, external, register, ref}, register);
                            owned.put(id, resource); image.close();
                            invoke(this, "ncl$rememberOwnedProvider", new Object[]{asset, image, ref}, ignored -> asset);
                            return asset;
                        };
                        ready.complete((Asset) invoke(this, "ncl$admitOwnedImage", new Object[]{image, asset, body}, body));

                } catch (Throwable failure) { ready.completeExceptionally(failure); }
            }); });
            return ready;
        }
        public void close() {
            owned.forEach((id, resource) -> {
                Operation<Void> release = ignored -> { textureManager.release(id); return null; };
                invoke(this, "ncl$releaseOwnedProvider", new Object[]{textureManager, id, release}, release);
                resource.close();
            });
        }
    }
    public static class Projection { public static void skinTextureReady(String path, int[] pixels, Object owner) { } }
}
