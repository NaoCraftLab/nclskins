package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.*

class FamilyRuntimeTest {
    private static final String RC = '26.4.1-rc-1'
    private static final String API = '0.169.3+26.4.1'
    private final File root = new File('../..').canonicalFile
    private final Map catalog = CatalogTools.loadCatalog(root)
    private final Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')

    FamilyRuntimeTest() {
        configureCandidate(target)
        CatalogTools.selectTarget(catalog, 'neoforge-26.4').remove('compatibility')
    }

    static void configureCandidate(Map target) {
        target.loader.putAll(version: '0.20.0', apiVersion: '0.168.1+26.4')
        target.compatibility = [minecraftVersions: ['26.4'],
                loaderVersions: ['26.4': target.loader.version],
                serverPorts: ['26.4': 25581],
                developmentRuntimes: [[minecraftVersion: RC, runtimeVersion: '26.4.1-rc.1',
                                       loaderVersion: '0.20.0', apiVersion: API,
                                       serverPort: 25583, standalone: true]]]
    }

    @Test
    void onlyFabricGetsAnIsolatedStandaloneCandidate() {
        assertEquals(['26.4', RC], CatalogTools.targetRuntimeSpecs(target)*.minecraftVersion)
        assertEquals(['26.4'], UpdateCatalogSite.nativeRuntimeVersions(target))
        assertEquals(['26.4'], AssembleReleaseTask.publicationGameVersions(target, '1.4.0'))
        assertEquals(['26.4'], CatalogTools.targetRuntimeSpecs(CatalogTools.selectTarget(catalog, 'neoforge-26.4'))*.minecraftVersion)
        assertEquals(['LAN', 'Fabric'], RunDirectorySupport.serverEntries(catalog, RC)*.name)
        Map runtime = CatalogTools.compatibilityRuntime(target, RC)
        assertEquals('26.4.1-rc.1', runtime.runtimeVersion)
        assertEquals(API, runtime.apiVersion)
        assertEquals('0.20.0', runtime.loaderVersion)
        assertEquals(runtime.loaderVersion, target.loader.version)
        assertTrue(runtime.developmentOnly && runtime.standalone)
        String script = CompatibilityHarness.buildFile(root, catalog, target, runtime, new File(root, 'production.jar'))
        assertTrue(script.contains('fabric-api:' + API))
        assertTrue(script.contains('minecraft:' + RC))
        assertFalse(['modmenu', 'sqlite', 'yet-another-config-lib', 'fancymenu', 'waveycapes', 'cpm'].any { script.contains(it) })
        List names = IdeaRunConfigurations.orderedConfigurationNames(catalog)
        assertEquals(3, names.count { it.startsWith('26.4.1:fabric:') })
        assertTrue(names.indexOf('26.4.1:fabric:runClient') < names.indexOf('26.4:fabric:runClient'))
        List dirs = RunLayout.RUN_KINDS.collect { kind ->
            assertEquals("run${kind}Fabric2641".toString(), IdeaRunConfigurations.taskName(target, RC, kind))
            assertFalse(IdeaRunConfigurations.render(target, RC, kind).contains('rc'))
            File dir = RunLayout.modDirectory(root, target, RC, kind)
            assertNotEquals(RunLayout.modDirectory(root, target, kind), dir)
            assertTrue(script.contains(dir.canonicalPath))
            dir
        }
        assertEquals(3, dirs.toSet().size())
    }

    @Test
    void persistentLaunchIdentitySurvivesPromotion(@TempDir File directory) {
        def projection = { String id -> RunLayout.RUN_KINDS.collect { kind ->
            [IdeaRunConfigurations.render(target, id, kind), IdeaRunConfigurations.fileName(target, id, kind),
             RunLayout.modDirectory(directory, target, id, kind)]
        } }
        def expected = projection('26.4.1')
        Map row = target.compatibility.developmentRuntimes.first()
        ['snapshot-1', 'pre-3', 'rc-1', 'rc-2'].each { phase ->
            String id = '26.4.1-' + phase
            row.minecraftVersion = id
            row.runtimeVersion = '26.4.1-' + phase.replace('snapshot', 'alpha').replace('-', '.')
            assertEquals(expected, projection(id))
            Map runtime = CatalogTools.compatibilityRuntime(target, id)
            assertEquals(id, runtime.minecraftVersion)
            assertTrue(CompatibilityHarness.buildFile(directory, catalog, target, runtime, new File(directory, 'prod.jar')).contains('minecraft:' + id))
            RunDirectorySupport.prepareClients(directory, catalog, id)
            ['client', 'client-licensed'].each { mode ->
                assertTrue(new File(directory, "runs/26.4.1/fabric/${mode}/servers.dat").isFile())
            }
            assertFalse(new File(directory, 'runs/' + id).exists())
        }
        target.compatibility.developmentRuntimes.add(row + [minecraftVersion: RC, runtimeVersion: '26.4.1-rc.1', serverPort: 25584])
        assertFalse(errors(target).empty)
        target.compatibility.developmentRuntimes.remove(1)
        target.compatibility.minecraftVersions.add('26.4.1')
        target.compatibility.loaderVersions['26.4.1'] = target.loader.version
        target.compatibility.serverPorts['26.4.1'] = 25584
        assertFalse(errors(target).empty)
        target.compatibility.remove('developmentRuntimes')
        assertEquals(expected, projection(CatalogTools.compatibilityRuntime(target, '26.4.1').minecraftVersion))
    }

    @Test
    void promotionReplacesCandidateWithoutChangingTheArtifactOrCompileFloor() {
        String file = target.artifact.file
        target.compatibility = [minecraftVersions: ['26.4', '26.4.1'],
                loaderVersions: ['26.4': target.loader.version, '26.4.1': '0.20.2'],
                apiVersions: ['26.4': target.loader.apiVersion, '26.4.1': API],
                serverPorts: ['26.4': 25581, '26.4.1': 25583]]
        assertEquals([], errors(target))
        assertEquals(['26.4', '26.4.1'], UpdateCatalogSite.nativeRuntimeVersions(target))
        assertEquals(['26.4', '26.4.1'], AssembleReleaseTask.publicationGameVersions(target, '1.4.0'))
        assertThrows(IllegalArgumentException) { CatalogTools.compatibilityRuntime(target, RC) }
        Map runtime = CatalogTools.compatibilityRuntime(target, '26.4.1')
        String script = CompatibilityHarness.buildFile(root, catalog, target, runtime, new File(root, file))
        assertTrue(script.contains('fabric-loader:0.20.2'))
        assertTrue(script.contains('fabric-api:' + API))
        assertEquals('26.4', CatalogTools.minecraftCompileVersion(target))
        assertEquals(file, target.artifact.file)
        assertEquals(1, CatalogTools.releaseTargets(catalog, '1.4.0').count { it.id == target.id })
    }

    @Test
    void publicAliasesCannotEscapeTheExplicitFamily() {
        ['26.40.1', '26.4.0', '26.4.01', RC, '26.4', '26.4.1+build'].each { alias ->
            target.compatibility = [minecraftVersions: ['26.4', alias]]
            assertThrows(IllegalArgumentException) { UpdateCatalogSite.nativeRuntimeVersions(target) }
        }
    }

    @Test
    void runtimeAdmissionRejectsBrokenIdentitiesPinsAndCollisions() {
        assertEquals([], errors(target))
        [ { it.minecraftVersion = '26.40.1-rc-1' }, { it.minecraftVersion = '26.4.1' },
          { it.runtimeVersion = '26.4.1-rc.2' }, { it.serverPort = 25581 },
          { it.serverPort = 65536 }, { it.serverPort = 1234.5 },
          { it.loaderVersion = 'latest' }, { it.remove('apiVersion') }, { it.apiVersion = '0.169.+' },
          { it.standalone = false }, { it.releaseEligible = true } ].each { mutate ->
            Map copy = CatalogTools.materialize(target) as Map
            mutate(copy.compatibility.developmentRuntimes.first())
            assertFalse(errors(copy).empty)
        }
        def records = target.compatibility.developmentRuntimes
        records.add(records.first() + [serverPort: 25584])
        assertFalse(errors(target).empty)
    }

    private static List errors(Map target) {
        List failures = []
        CatalogTools.validateCompatibility(target, target.loader.id, target.minecraft.version, target.loader, failures)
        failures
    }

    @Test
    void resolvedJarContentsMustMatchTheSelectedGameAndMods(@TempDir File directory) {
        Map runtime = CatalogTools.compatibilityRuntime(target, RC)
        List graph = ['net.fabricmc:fabric-loader:0.20.0', 'net.fabricmc.fabric-api:fabric-api:' + API]
        File game = fixture(directory, 'game', 'version.json', [id: RC])
        File production = fixture(directory, 'mod', 'fabric.mod.json', [id: 'nclskins', version: '1'])
        List files = [game, production,
                      fixture(directory, 'loader', 'fabric.mod.json', [id: 'fabricloader', version: '0.20.0']),
                      fixture(directory, 'api', 'fabric.mod.json', [id: 'fabric-api', version: API])]
        CompatibilityHarness.verifyFabricClasspath(files, graph, runtime, production)
        [files - game, files - production,
         files + fixture(directory, 'renamed', 'fabric.mod.json', [id: 'nclskins', version: '2']),
         files + fixture(directory, 'donor', 'fabric.mod.json', [id: 'waveycapes', version: '1']),
         files - files.last() + fixture(directory, 'upgraded', 'fabric.mod.json', [id: 'fabric-api', version: '0.169.4+26.4.1']),
         files - game + fixture(directory, 'foreign', 'version.json', [id: '26.4'])].each { changed ->
            assertThrows(IllegalStateException) {
                CompatibilityHarness.verifyFabricClasspath(changed, graph, runtime, production)
            }
        }
    }

    private static File fixture(File directory, String name, String entry, Map metadata) {
        File jar = new File(directory, name + '.jar')
        new java.util.zip.ZipOutputStream(jar.newOutputStream()).withCloseable { zip ->
            zip.putNextEntry(new java.util.zip.ZipEntry(entry))
            zip.write(CatalogTools.json(metadata).getBytes('UTF-8'))
            zip.closeEntry()
        }
        jar
    }

    @Test
    void resolvedGraphRejectsMissingReplacedAndUpgradedComponents() {
        String module = 'net.fabricmc.fabric-api:fabric-api'
        String pin = module + ':' + API
        CompatibilityHarness.requireComponent([pin, module + '-base:1.0'], module, API)
        [[], [module + ':0.169.4+26.4.1'], [pin, pin], [module + '-base:1.0']].each { graph ->
            assertThrows(IllegalStateException) { CompatibilityHarness.requireComponent(graph, module, API) }
        }
    }

    @Test
    void runtimeTasksCannotCollideAfterRemovingSeparators() {
        Map sibling = CatalogTools.materialize(target) as Map
        sibling.remove('compatibility')
        sibling.minecraft.version = '2.64'
        List failures = []
        CatalogTools.validateRunIdentities([target, sibling], failures)
        assertTrue(failures.any { it.contains('duplicate runtime task') })
    }

    @Test
    void apiProjectionCannotLoseOrMoveTheBaseOrAdmitAPatchBelowItsMinimum() {
        Map family = target.compatibility
        family.apiVersions = ['26.4': target.loader.apiVersion]
        assertEquals([], errors(target))
        family.apiVersions = ['26.4': API]
        assertFalse(errors(target).empty)
        family.apiVersions = [:]
        assertFalse(errors(target).empty)
        family.remove('apiVersions')
        family.developmentRuntimes.first().apiVersion = '0.100.0+26.4.1'
        assertFalse(errors(target).empty)
        family.developmentRuntimes.first().apiVersion = API
        family.developmentRuntimes.first().loaderVersion = '0.19.9'
        assertFalse(errors(target).empty)
    }

    @Test
    void verifierRejectsStaleApiAndChangedProductionBytes(@TempDir File directory) {
        File jar = new File(directory, target.path + '/build/libs/' + target.artifact.file.replace('{modVersion}', '1'))
        jar.parentFile.mkdirs()
        jar.text = 'first'
        String hash = CatalogTools.sha256(jar.bytes)
        File report = new File(directory, 'build/compatibility-runs/fabric-26.4/verification.json')
        report.parentFile.mkdirs()
        Map data = [schemaVersion: 2, target: target.id, artifact: jar.canonicalPath, sha256: hash,
                    runtimes: [[minecraftVersion: '26.4', loaderVersion: target.loader.version]],
                    bindings: [[runtimeVersion: '26.4', apiVersion: target.loader.apiVersion, sha256: hash]]]
        report.text = CatalogTools.json(data)
        List failures = []
        CompatibilityHarness.verifyCompatibilityReport(directory, target, '1', failures)
        assertTrue(failures.empty)
        data.bindings.first().apiVersion = API
        report.text = CatalogTools.json(data)
        CompatibilityHarness.verifyCompatibilityReport(directory, target, '1', failures)
        assertFalse(failures.empty)
        failures.clear()
        data.bindings.first().apiVersion = target.loader.apiVersion
        report.text = CatalogTools.json(data)
        jar.text = 'second'
        CompatibilityHarness.verifyCompatibilityReport(directory, target, '1', failures)
        assertFalse(failures.empty)
    }
}