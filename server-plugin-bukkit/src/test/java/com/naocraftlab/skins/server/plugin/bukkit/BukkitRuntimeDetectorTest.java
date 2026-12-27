package com.naocraftlab.skins.server.plugin.bukkit;

import com.naocraftlab.skins.server.plugin.common.ExactAdapterSelector;
import com.naocraftlab.skins.server.plugin.common.ServerRuntimeIdentity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BukkitRuntimeDetectorTest {
    @Test
    void extractsMinecraftVersionFromLegacyBukkitQualifier() {
        assertEquals("1.20.1", BukkitRuntimeDetector.minecraftVersion(
                "1.20.1-R0.1-SNAPSHOT"));
    }

    @Test
    void extractsMinecraftVersionFromModernPaperBuildQualifier() {
        assertEquals("26.1.2", BukkitRuntimeDetector.minecraftVersion(
                "26.1.2.build.74"));
        assertEquals("26.2", BukkitRuntimeDetector.minecraftVersion(
                "26.2.build.112"));
        assertEquals("26.3", BukkitRuntimeDetector.minecraftVersion(
                "26.3-rc-3-R0.1-SNAPSHOT"));
    }

    @Test
    void mapsBothAuthlib7RuntimePatchesToOneFamilyAdapterWithoutFallback() {
        ExactAdapterSelector<BukkitNativeAdapter> selector = BukkitAdapterCatalog.selector();
        ServerRuntimeIdentity firstPatch = paper("26.1.1");
        ServerRuntimeIdentity secondPatch = paper("26.1.2");

        assertTrue(selector.select(firstPatch).supported());
        assertTrue(selector.select(secondPatch).supported());
        assertEquals("paper-authlib7", selector.select(firstPatch).load().id());
        assertEquals("paper-authlib7", selector.select(secondPatch).load().id());
        assertFalse(selector.select(paper("26.1.3")).supported());
    }

    @Test
    void everyCataloguedIdentitySelectsExactlyOneExpectedBinding() {
        ExactAdapterSelector<BukkitNativeAdapter> selector = BukkitAdapterCatalog.selector();
        List<ExpectedBinding> expected = List.of(
                binding("1.20.1", ServerRuntimeIdentity.Family.CRAFTBUKKIT, "legacy-authlib4"),
                binding("1.20.1", ServerRuntimeIdentity.Family.SPIGOT, "legacy-authlib4"),
                binding("1.20.1", ServerRuntimeIdentity.Family.PAPER, "paper-authlib4"),
                binding("1.20.1", ServerRuntimeIdentity.Family.PURPUR, "paper-authlib4"),
                binding("1.20.1", ServerRuntimeIdentity.Family.FOLIA, "paper-authlib4"),
                binding("1.21.1", ServerRuntimeIdentity.Family.PAPER, "paper-authlib6"),
                binding("1.21.1", ServerRuntimeIdentity.Family.PURPUR, "paper-authlib6"),
                binding("1.21.11", ServerRuntimeIdentity.Family.PAPER, "paper-authlib7"),
                binding("1.21.11", ServerRuntimeIdentity.Family.PURPUR, "paper-authlib7"),
                binding("1.21.11", ServerRuntimeIdentity.Family.FOLIA, "paper-authlib7"),
                binding("26.1.1", ServerRuntimeIdentity.Family.PAPER, "paper-authlib7"),
                binding("26.1.2", ServerRuntimeIdentity.Family.PAPER, "paper-authlib7"),
                binding("26.1.2", ServerRuntimeIdentity.Family.PURPUR, "paper-authlib7"),
                binding("26.1.2", ServerRuntimeIdentity.Family.FOLIA, "paper-authlib7"),
                binding("26.2", ServerRuntimeIdentity.Family.PAPER, "paper-authlib9"),
                binding("26.2", ServerRuntimeIdentity.Family.PURPUR, "paper-authlib9"),
                binding("26.2", ServerRuntimeIdentity.Family.FOLIA, "paper-authlib9"));

        expected.forEach(binding -> {
            ExactAdapterSelector.Selection<BukkitNativeAdapter> selection =
                    selector.select(binding.identity());
            assertTrue(selection.supported(), binding.identity().toString());
            assertEquals(binding.adapterId(), selection.load().id());
        });
    }

    @Test
    void nearbyUnsupportedIdentitiesNeverFallBack() {
        ExactAdapterSelector<BukkitNativeAdapter> selector = BukkitAdapterCatalog.selector();

        assertFalse(selector.select(paper("1.21.2")).supported());
        assertFalse(selector.select(paper("26.1.3")).supported());
        assertFalse(selector.select(new ServerRuntimeIdentity(
                "1.21.1",
                ServerRuntimeIdentity.Family.FOLIA,
                ServerRuntimeIdentity.ThreadingModel.REGIONIZED)).supported());
        assertFalse(selector.select(new ServerRuntimeIdentity(
                "1.21.1",
                ServerRuntimeIdentity.Family.CRAFTBUKKIT,
                ServerRuntimeIdentity.ThreadingModel.CLASSIC)).supported());
    }

    @Test
    void selectsExactSessionServiceAdapterOnlyForSupportedPaperVersions() {
        ExactAdapterSelector<BukkitNativeAdapter> selector = BukkitAdapterCatalog.selector();

        assertTrue(selector.select(paper("26.3")).supported());
        assertEquals("paper-authlib10", selector.select(paper("26.3")).load().id());
        assertEquals("paper-authlib10", selector.select(paper("26.4")).load().id());
        assertFalse(selector.select(paper("26.3.1")).supported());
        assertFalse(selector.select(paper("26.4.2")).supported());
        assertFalse(selector.select(binding("26.4", ServerRuntimeIdentity.Family.FOLIA,
                "paper-authlib10").identity()).supported());
    }

    @Test
    void supportsExactPurpurVersionsWithAuthlib10Adapter() {
        ExactAdapterSelector<BukkitNativeAdapter> selector = BukkitAdapterCatalog.selector();

        assertTrue(selector.select(purpur("26.3")).supported());
        assertEquals("paper-authlib10", selector.select(purpur("26.3")).load().id());
        String version = BukkitRuntimeDetector.minecraftVersion("26.4.build.2665-experimental");
        assertEquals("26.4", version);
        assertTrue(selector.select(purpur(version)).supported());
        BukkitNativeAdapter adapter = selector.select(purpur(version)).load();
        assertEquals("paper-authlib10", adapter.id());
        assertEquals(purpur(version), adapter.identity());
        assertEquals("paper-authlib10", selector.select(purpur("26.4.1")).load().id());
        assertEquals("paper-authlib10", selector.select(paper("26.4.1")).load().id());
        assertFalse(selector.select(purpur("26.4.2")).supported());
    }

    @Test
    void canvasReadinessRejectsMissingEntitySchedulerBeforeBindingPublication() {
        ServerRuntimeIdentity identity = BukkitRuntimeDetector.detect("Canvas", "26.3", true, true).identity();
        BukkitNativeAdapter adapter = BukkitAdapterCatalog.selector().select(identity).load();
        ClassLoader missingScheduler = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals("io.papermc.paper.threadedregions.scheduler.EntityScheduler")) {
                    throw new ClassNotFoundException(name);
                }
                return super.loadClass(name, resolve);
            }
        };
        var binding = adapter.verifyAbi(missingScheduler, "org.bukkit.craftbukkit", Logger.getAnonymousLogger());
        assertFalse(binding.compatible());
        assertEquals("paper-authlib10 missing exact ABI leaf: ClassNotFoundException", binding.diagnostic());
    }

    @Test
    void selectsCanvasOnTheExactAdapterEpochAndNoOthers() {
        ExactAdapterSelector<BukkitNativeAdapter> selector = BukkitAdapterCatalog.selector();
        Map.of("1.21.11", "paper-authlib7", "26.1.2", "paper-authlib7", "26.2", "paper-authlib9",
                "26.3", "paper-authlib10", "26.4", "paper-authlib10", "26.4.1", "paper-authlib10")
                .forEach((version, adapterId) -> {
                    ServerRuntimeIdentity identity = BukkitRuntimeDetector.detect("Canvas", version, true, true).identity();
                    assertEquals(ServerRuntimeIdentity.ThreadingModel.REGIONIZED, identity.threadingModel());
                    assertEquals(adapterId, selector.select(identity).load().id());
                });
        for (String version : new String[]{"1.20.1", "1.21.1", "26.1", "26.1.1", "26.4.2"}) {
            assertFalse(selector.select(BukkitRuntimeDetector.detect("Canvas", version, true, true).identity()).supported());
        }
    }

    @Test
    void distinguishesCanvasFromUnknownForksWithoutPaperFallback() {
        ExactAdapterSelector<BukkitNativeAdapter> selector = BukkitAdapterCatalog.selector();
        for (String version : new String[]{"26.4", "26.4.1"}) {
            ServerRuntimeIdentity identity = BukkitRuntimeDetector.detect(
                    "Canvas", version + ".build.6-experimental", true, true).identity();
            assertEquals(ServerRuntimeIdentity.Family.CANVAS, identity.family());
            assertEquals("paper-authlib10", selector.select(identity).load().id());
            assertFalse(BukkitRuntimeDetector.detect("Canvas", version, false, true).supported());
            assertFalse(BukkitRuntimeDetector.detect("UnknownFork", version, false, true).supported());
            assertFalse(BukkitRuntimeDetector.detect("UnknownFork", version, true, true).supported());
            assertFalse(selector.select(BukkitRuntimeDetector.detect("Canvas", "26.4.2", true, true)
                    .identity()).supported());
        }
    }

    @Test
    void selectsAuthlib10ForExactRegionizedFolia263WithoutVersionFallback() {
        ExactAdapterSelector<BukkitNativeAdapter> selector = BukkitAdapterCatalog.selector();
        String version = BukkitRuntimeDetector.minecraftVersion("26.3.build.23-stable");
        assertEquals("26.3", version);
        ExpectedBinding expected = binding(version, ServerRuntimeIdentity.Family.FOLIA, "paper-authlib10");
        ExactAdapterSelector.Selection<BukkitNativeAdapter> selection = selector.select(expected.identity());
        assertTrue(selection.supported());
        assertEquals(expected.adapterId(), selection.load().id());
        assertEquals(expected.identity(), selection.load().identity());
        assertFalse(selector.select(binding("26.3.1", ServerRuntimeIdentity.Family.FOLIA,
                expected.adapterId()).identity()).supported());
    }

    private static ServerRuntimeIdentity purpur(String version) {
        return new ServerRuntimeIdentity(
                version,
                ServerRuntimeIdentity.Family.PURPUR,
                ServerRuntimeIdentity.ThreadingModel.CLASSIC);
    }

    private static ServerRuntimeIdentity paper(String version) {
        return new ServerRuntimeIdentity(
                version,
                ServerRuntimeIdentity.Family.PAPER,
                ServerRuntimeIdentity.ThreadingModel.CLASSIC);
    }

    private static ExpectedBinding binding(
            String version,
            ServerRuntimeIdentity.Family family,
            String adapterId) {
        return new ExpectedBinding(
                new ServerRuntimeIdentity(
                        version,
                        family,
                        family == ServerRuntimeIdentity.Family.FOLIA
                                ? ServerRuntimeIdentity.ThreadingModel.REGIONIZED
                                : ServerRuntimeIdentity.ThreadingModel.CLASSIC),
                adapterId);
    }

    private record ExpectedBinding(ServerRuntimeIdentity identity, String adapterId) {
    }
}
