package com.naocraftlab.skins.buildlogic;

import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import static org.junit.jupiter.api.Assertions.*;

class ExtractionScrollControllerTest {
    private static final Path ROOT = Path.of("../..").toAbsolutePath().normalize();
    private static final String GUI = "com.naocraftlab.skins.compat.client.identifier.extraction.";
    @TempDir(factory = ConfiguredScratch.class) Path work;

    public static class ConfiguredScratch implements TempDirFactory {
        @Override
        public Path createTempDirectory(AnnotatedElementContext element, ExtensionContext extension) throws Exception {
            String configured = System.getenv("TMPDIR");
            Path root = Path.of(configured == null || configured.isBlank()
                    ? System.getProperty("java.io.tmpdir") : configured);
            return Files.createTempDirectory(root, "scroll-controller-contract-");
        }
    }

    @Test void ownedNativeContractDistinguishesWheelGateFromChromeSuppression() {
        Host host = new Host(new Label());
        assertTrue(host.mouseScrolled(0, 0, 0, -0.5));
        assertEquals(16.0, host.scrollAmount());
        host.visible = false;
        assertFalse(host.mouseScrolled(0, 0, 0, -1));
        Host noChrome = new Host(new Label()) {
            @Override protected boolean scrollable() { return false; }
        };
        assertFalse(noChrome.mouseScrolled(0, 0, 0, -0.5));
        assertEquals(0.0, noChrome.scrollAmount());
        noChrome.requireScrollable = false;
        assertTrue(noChrome.mouseScrolled(0, 0, 0, -0.5));
        assertEquals(16.0, noChrome.scrollAmount());
    }

    @Test void compiledControllerScrollsWhenNativeWheelRequiresScrollable() throws Exception {
        try (Controller controller = compile()) {
            controller.surface(40.0, 120.0, 30.0);
            assertFalse((boolean) controller.call("scrollable"));
            assertTrue(controller.wheel(0, -0.5), "compiled controller must bypass the native wheel gate, not enable native chrome");
            assertEquals(55.0, controller.offset());
            assertFalse((boolean) controller.call("scrollable"));
            assertEquals(1, controller.field("offsetWrites"));
        }
    }

    @Test void signedFractionalRepeatedWheelPreservesBaselineDisplacement() throws Exception {
        try (Controller controller = compile()) {
            controller.set("requireScrollable", false);
            controller.surface(40.0, 120.0, 30.0);
            assertTrue(controller.wheel(0, -0.25));
            assertEquals(47.5, controller.offset());
            assertTrue(controller.wheel(0, -0.25));
            assertEquals(55.0, controller.offset());
            assertTrue(controller.wheel(0, 0.5));
            assertEquals(40.0, controller.offset());
            assertEquals(3, controller.field("offsetWrites"));
        }
    }

    @Test void dominantHorizontalAndVerticalTieMoveOnlyOnce() throws Exception {
        try (Controller controller = compile()) {
            controller.surface(40.0, 120.0, 30.0);
            assertTrue(controller.wheel(-0.75, 0.25));
            assertEquals(62.5, controller.offset());
            assertTrue(controller.wheel(-0.5, 0.5));
            assertEquals(47.5, controller.offset());
            assertEquals(2, controller.field("offsetWrites"));
        }
    }

    @Test void emptyHiddenZeroAndNativeClampsRetainConsumptionContract() throws Exception {
        try (Controller controller = compile()) {
            assertFalse(controller.wheel(0, -1));
            controller.surface(40.0, 120.0, 30.0);
            assertFalse(controller.wheel(0, 0));
            controller.set("visible", false);
            assertFalse(controller.wheel(0, -1));
            assertEquals(40.0, controller.offset());
            assertEquals(0, controller.field("offsetWrites"));
            controller.set("visible", true);
            assertTrue(controller.wheel(0, 10));
            assertEquals(0.0, controller.offset());
            assertTrue(controller.wheel(0, 1));
            assertEquals(0.0, controller.offset());
            assertTrue(controller.wheel(0, -10));
            assertEquals(120.0, controller.offset());
            assertTrue(controller.wheel(0, -1));
            assertEquals(120.0, controller.offset());
            controller.call("synchronize", Optional.class, Optional.empty());
            assertFalse(controller.wheel(0, -1));
        }
    }

    @Test void realNativeScrollSyncAcceptsFeedbackWithoutResettingFractionalOffset() throws Exception {
        try (Controller controller = compile()) {
            controller.surface(40.0, 120.0, 30.0);
            assertTrue(controller.wheel(0, -0.25));
            controller.call("acceptedRuntimeOffset", double.class, 47.5);
            assertEquals(0, controller.surface(47.5, 120.0, 30.0));
            assertEquals(47.5, controller.offset());
            assertTrue(controller.wheel(0, -0.25));
            assertEquals(55.0, controller.offset());
            controller.surface(12.5, 120.0, 30.0);
            assertEquals(12.5, controller.offset());
        }
    }

    private Controller compile() throws Exception {
        String configured = System.getenv("TMPDIR");
        if (configured != null && !configured.isBlank()) {
            assertEquals(Path.of(configured).toRealPath(), work.toRealPath().getParent());
        }
        Map<Class<?>, String> names = Map.of(
                GuiContract.class, GUI + "GuiExtraction",
                Host.class, GUI + "GuiExtraction$ScrollAreaHost",
                Label.class, "net.minecraft.network.chat.Component",
                Graphics.class, "net.minecraft.client.gui.GuiGraphicsExtractor",
                Narration.class, "net.minecraft.client.gui.narration.NarrationElementOutput");
        for (var entry : names.entrySet()) {
            ClassWriter writer = new ClassWriter(0);
            try (var input = entry.getKey().getResourceAsStream("/" + internal(entry.getKey()) + ".class")) {
                new ClassReader(input).accept(new ClassRemapper(writer, new Remapper(Opcodes.ASM9) {
                    @Override public String map(String name) {
                        return names.entrySet().stream().filter(e -> internal(e.getKey()).equals(name))
                                .map(e -> e.getValue().replace('.', '/')).findFirst().orElse(name);
                    }
                }) {
                    @Override public void visitNestHost(String host) { }
                    @Override public void visitNestMember(String member) { }
                    @Override public void visitInnerClass(String name, String outer, String inner, int access) { }
                    @Override public void visitEnd() {
                        writer.visitInnerClass((GUI + "GuiExtraction$ScrollAreaHost").replace('.', '/'),
                                (GUI + "GuiExtraction").replace('.', '/'), "ScrollAreaHost", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC);
                        super.visitEnd();
                    }
                }, 0);
            }
            Path output = work.resolve(entry.getValue().replace('.', '/') + ".class");
            Files.createDirectories(output.getParent());
            Files.write(output, writer.toByteArray());
        }
        Path view = work.resolve("ViewSpec.java");
        Files.writeString(view, """
                package com.naocraftlab.skins.runtime;
                public final class ViewSpec {
                    public static final class Scrollbar {
                        public enum Orientation { HORIZONTAL, VERTICAL }
                    }
                    public record ScrollSurface(String id, Bounds viewport, Scrollbar.Orientation orientation,
                            double offsetPixels, double maximumPixels, double wheelStepPixels) { }
                }
                """);
        List<String> args = new ArrayList<>(List.of("--release", "17", "-classpath", work.toString(), "-d", work.toString(), view.toString()));
        for (String source : List.of(
                "client-runtime/src/main/java/com/naocraftlab/skins/runtime/Bounds.java",
                "client-runtime/src/main/java/com/naocraftlab/skins/runtime/NativeScrollSync.java",
                "compat/capabilities/gui/extraction-shared/src/main/java/com/naocraftlab/skins/compat/client/identifier/extraction/ExtractionScrollController.java")) {
            args.add(ROOT.resolve(source).toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, System.out, System.err, args.toArray(String[]::new)), "owned native-contract fixture compilation");
        URLClassLoader loader = new URLClassLoader(new URL[]{work.toUri().toURL()}, getClass().getClassLoader());
        Class<?> type = loader.loadClass(GUI + "ExtractionScrollController");
        var constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        return new Controller(loader, type, constructor.newInstance());
    }

    private record Controller(URLClassLoader loader, Class<?> type, Object instance) implements AutoCloseable {
        Object call(String name, Class<?> parameter, Object value) throws Exception {
            Method method = type.getDeclaredMethod(name, parameter);
            method.setAccessible(true);
            return method.invoke(instance, value);
        }
        Object call(String name) throws Exception {
            Method method = type.getDeclaredMethod(name);
            method.setAccessible(true);
            return method.invoke(instance);
        }
        boolean wheel(double horizontal, double vertical) throws Exception {
            Method method = type.getDeclaredMethod("forwardScroll", double.class, double.class, double.class, double.class);
            method.setAccessible(true);
            return (boolean) method.invoke(instance, 25.0, 30.0, horizontal, vertical);
        }
        double offset() throws Exception { return (double) call("offsetPixels"); }
        Object field(String name) throws Exception { return type.getField(name).get(instance); }
        void set(String name, Object value) throws Exception { type.getField(name).set(instance, value); }
        int surface(double offset, double maximum, double step) throws Exception {
            Class<?> bounds = loader.loadClass("com.naocraftlab.skins.runtime.Bounds");
            Object viewport = bounds.getConstructor(int.class, int.class, int.class, int.class).newInstance(20, 20, 100, 80);
            Class<?> orientation = loader.loadClass("com.naocraftlab.skins.runtime.ViewSpec$Scrollbar$Orientation");
            Class<?> surface = loader.loadClass("com.naocraftlab.skins.runtime.ViewSpec$ScrollSurface");
            Object value = surface.getConstructors()[0].newInstance("owned-scroll", viewport, orientation.getEnumConstants()[1], offset, maximum, step);
            int before = (int) field("offsetWrites");
            call("synchronize", Optional.class, Optional.of(value));
            int writes = (int) field("offsetWrites") - before;
            set("offsetWrites", 0);
            return writes;
        }
        @Override public void close() throws Exception { loader.close(); }
    }

    private static String internal(Class<?> type) { return type.getName().replace('.', '/'); }
    public static class Label { public static Label empty() { return new Label(); } }
    public static class Graphics { }
    public interface Narration { }
    public static class GuiContract { public static boolean isVisible(Host host) { return host.visible; } }
    public static class Host {
        public boolean visible = true;
        public boolean requireScrollable = true;
        public int offsetWrites;
        private double offset;
        private int height = 80;
        public Host(Label label) { }
        public void setRectangle(int width, int height, int x, int y) { this.height = height; }
        public int getHeight() { return height; }
        public double scrollAmount() { return offset; }
        public void setScrollAmount(double value) { offsetWrites++; offset = Math.max(0.0, Math.min(maxScrollAmount(), value)); }
        public int maxScrollAmount() { return 120; }
        protected boolean scrollable() { return true; }
        protected double scrollRate() { return 32.0; }
        protected int contentHeight() { return height + maxScrollAmount(); }
        protected boolean shouldExtractScrollbar() { return true; }
        protected void handleCursor(Graphics graphics) { }
        protected void updateWidgetNarration(Narration output) { }
        public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
            if (!visible || (requireScrollable && !scrollable())) return false;
            setScrollAmount(scrollAmount() - vertical * scrollRate());
            return true;
        }
    }
}
