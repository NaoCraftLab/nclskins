package com.naocraftlab.skins.buildlogic

import groovy.json.JsonOutput
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import static org.junit.jupiter.api.Assertions.*

class ResolvedStackTest {
    private static final List<String> MENU_API = ['ModMenuApi', 'ConfigScreenFactory', 'UpdateChecker', 'UpdateInfo', 'UpdateChannel']
    @TempDir File directory
    private final Map catalog = CatalogTools.loadCatalog(new File('../..').canonicalFile)

    @Test void stableRuntimeRejectsCompileOnlyArchivesEvenWithTheRightCoordinates() {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map runtime = CatalogTools.compatibilityRuntime(target, '26.4')
        File production = mod('nclskins', '1.4.0')
        List graph = ['net.fabricmc:fabric-loader:' + runtime.loaderVersion,
                      'net.fabricmc.fabric-api:fabric-api:' + runtime.apiVersion]
        List files = [production, mod('fabricloader', runtime.loaderVersion), mod('fabric-api', runtime.apiVersion),
                      archive('game', 'version.json', '{"id":"26.4"}')]
        CompatibilityHarness.verifyFabricClasspath(files, graph, runtime, production)
        ['waveycapes', 'fancymenu', 'konkrete', 'melody', 'cpm', 'ears'].each { id ->
            File leak = mod(id, '1.0.0')
            assertThrows(IllegalStateException) {
                CompatibilityHarness.verifyFabricClasspath(files + leak, graph, runtime, production)
            }
        }
    }

    @Test void refusesHiddenUpgradesAndMissingOrWrongCompileInputs() {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map runtime = CatalogTools.compatibilityRuntime(target, '26.4')
        List graph = ['net.fabricmc:fabric-loader:' + runtime.loaderVersion, 'net.fabricmc.fabric-api:fabric-api:' + runtime.apiVersion,
                      'com.google.code.gson:gson:2.15.0', 'io.github.llamalad7:mixinextras-fabric:0.5.5']
        List files = [mod('fabricloader', runtime.loaderVersion), mod('fabric-api', runtime.apiVersion),
                      mod('modmenu', runtime.modMenuVersion), mod('yet_another_config_lib_v3', '3.9.12+26.4-fabric'),
                      mod('cpm', '0.6.28b'), mod('fancymenu', '3.11.3'), mod('waveycapes', '1.11.3')]
        ResolvedStack.verify(catalog, target, runtime, graph, files, true)
        graph.each { coordinate ->
            assertThrows(IllegalStateException) {
                ResolvedStack.verify(catalog, target, runtime, graph - coordinate + (coordinate + '.1'), files, true)
            }
        }
        files.each { missing ->
            assertThrows(IllegalStateException) { ResolvedStack.verify(catalog, target, runtime, graph, files - missing, true) }
        }
        mod('fancymenu', '3.9.14')
        assertThrows(IllegalStateException) { ResolvedStack.verify(catalog, target, runtime, graph, files, true) }
        mod('fancymenu', '3.11.3')
        ResolvedStack.verify(catalog, target, runtime, graph, files, true)
        archive('modmenu', 'fabric.mod.json', '{"id":"modmenu","version":"22.0.0-rc.1"}')
        assertThrows(IllegalStateException) { ResolvedStack.verify(catalog, target, runtime, graph, files, true) }
    }

    @Test void profileWithoutAnimationStateIsNotCompatibleEvenWhenCpmMetadataMatches() {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map runtime = CatalogTools.compatibilityRuntime(target, '26.4')
        List graph = ['net.fabricmc:fabric-loader:' + runtime.loaderVersion, 'net.fabricmc.fabric-api:fabric-api:' + runtime.apiVersion,
                      'com.google.code.gson:gson:2.15.0', 'io.github.llamalad7:mixinextras-fabric:0.5.5']
        List files = [mod('fabricloader', runtime.loaderVersion), mod('fabric-api', runtime.apiVersion),
                      mod('modmenu', runtime.modMenuVersion), mod('yet_another_config_lib_v3', '3.9.12+26.4-fabric'),
                      mod('fancymenu', '3.11.3'), mod('waveycapes', '1.11.3')]
        File incompatible = archive('cpm', 'fabric.mod.json', '{"id":"cpm","version":"0.6.28b"}',
                ['com/tom/cpm/client/PlayerProfile.class'])
        def error = assertThrows(IllegalStateException) {
            ResolvedStack.verify(catalog, target, runtime, graph, files + incompatible, true)
        }
        assertTrue(error.message.contains('PersistentAnimationState'))
    }

    @Test void developmentRuntimeRequiresTheConfiguredYacl() {
        Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.1')
        Map runtime = CatalogTools.compatibilityRuntime(target, '26.1')
        List graph = ['com.google.code.gson:gson:2.13.2', 'net.neoforged:neoforge:' + runtime.loaderVersion]
        def neo = archive('neo', 'META-INF/neoforge.mods.toml',
                '[[mods]]\nmodId="neoforge"\nversion="' + runtime.loaderVersion + '"')
        def yacl = archive('config', 'META-INF/neoforge.mods.toml',
                '[[mods]]\nmodId="yet_another_config_lib_v3"\nversion="3.9.5+26.1-neoforge"')
        def game = archive('minecraft', 'version.json', '{"id":"26.1"}')
        ResolvedStack.verify(catalog, target, runtime, graph, [neo, yacl, game], false, true)
        assertThrows(IllegalStateException) {
            ResolvedStack.verify(catalog, target, runtime, graph, [neo, game], false, true)
        }
        assertThrows(IllegalStateException) {
            ResolvedStack.verify(catalog, target, runtime, graph,
                    [neo, yacl, archive('other', 'version.json', '{"id":"26.1.1"}')], false, true)
        }
    }

    @Test void neoForgeAliasBindsLoaderBytesNotJustRequestedVersion() {
        Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.1')
        Map runtime = CatalogTools.compatibilityRuntime(target, '26.1.1')
        List graph = ['com.google.code.gson:gson:2.13.2', 'net.neoforged:neoforge:26.1.1.0-beta']
        def neo = { version -> archive('neo', 'META-INF/neoforge.mods.toml',
                '[[mods]]\nmodId="neoforge"\nversion="' + version + '"') }
        def game = { id -> archive('patched', 'version.json', JsonOutput.toJson([id: id])) }
        ResolvedStack.verify(catalog, target, runtime, graph, [neo('26.1.1.0-beta'), game('26.1.1')], false)
        assertThrows(IllegalStateException) {
            ResolvedStack.verify(catalog, target, runtime, graph, [neo('26.1.0.1-beta'), game('26.1.1')], false)
        }
        Map substituted = runtime + [loaderVersion: target.loader.version]
        assertThrows(IllegalStateException) {
            ResolvedStack.verify(catalog, target, substituted,
                    [graph.first(), 'net.neoforged:neoforge:' + target.loader.version],
                    [neo(target.loader.version), game('26.1')], false)
        }
        assertThrows(IllegalStateException) {
            ResolvedStack.verify(catalog, target, runtime, graph, [neo(runtime.loaderVersion)], false)
        }
    }

    @Test void splitModuleDriftCannotHideBehindAnUnchangedAggregate() {
        String group = 'net.fabricmc.fabric-api:'
        List declared = [group + 'fabric-api:1', group + 'fabric-api-deprecated:1', group + 'fabric-api-base:2']
        List mapped = ['remapped.' + group + 'fabric-api-49744476-common:1',
                       'remapped.' + group + 'fabric-api-base-49744476-common:2',
                       'remapped.' + group + 'fabric-api-base-49744476-client:2']
        ResolvedStack.verifyApiModules(mapped, declared, true)
        ResolvedStack.verifyApiModules(declared, declared, false)
        [mapped.take(1), mapped.take(2) + (mapped.last() + '.1'), mapped + (group + 'fabric-extra:1')].each { changed ->
            assertThrows(IllegalStateException) { ResolvedStack.verifyApiModules(changed, declared, true) }
        }
    }

    @Test void fabricClientChecksDeclaredMixinExtrasBeforeLaunch() {
        checkMenuLaunch('requirements')
    }

    @Test void menuApiMarkerCannotReplaceTheConfigurationFactory() {
        checkMenuLaunch('api')
    }

    @Test void physicalMixinExtrasDriftNamesTheIncompatibleConfig() {
        checkMenuLaunch('drift')
    }

    @Test void loomSplitConfigIsCheckedInTheClientHalfRegardlessOfOrder() {
        checkMenuLaunch('split')
    }

    private void checkMenuLaunch(String scenario) {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.2')
        def loader = target.loader
        Map runtime = [loaderVersion: loader.version, apiVersion: loader.apiVersion,
                       minecraftVersion: '26.2', standalone: false]
        File sql = archive('driver', 'fabric.mod.json', '{"id":"sqlite-jdbc","version":"3.53.2.0+2026-06-06"}', ['org/sqlite/JDBC.class'])
        List base = [archive('game', 'version.json', '{"id":"26.2"}'), mod('fabricloader', loader.version),
                     mod('fabric-api', loader.apiVersion), sql,
                     archive('config', 'fabric.mod.json', '{"id":"yet_another_config_lib_v3","version":"3.9.5+26.2-fabric"}',
                             ['dev/isxander/yacl3/api/YetAnotherConfigLib.class'] + parserLibraries())]
        def check = { name, version, jars, pin = version ->
            loader.mixinExtrasVersion = pin
            LaunchClasspath.verify(catalog, target, runtime, name, base + mod('mixinextras', version) + jars, [sql], false, [])
        }
        ['runClient', 'runClientLicensed'].each { name ->
            File menu = menuWithMixins('0.5.4')
            check(name, '0.5.4', [menu])
            if (scenario == 'api') {
                ['ConfigScreenFactory', 'UpdateChecker', 'UpdateInfo', 'UpdateChannel'].each { missing ->
                    def failure = assertThrows(IllegalStateException) {
                        check(name, '0.5.4', [menuWithMixins('0.5.4', MENU_API - missing)])
                    }
                    assertTrue(failure.message.contains(missing), failure.message)
                }
                return
            }
            if (scenario == 'drift') {
                def failure = assertThrows(IllegalStateException) { check(name, '0.5.0', [menu], '0.5.4') }
                assertTrue(failure.message.contains('mixins.modmenu.json'), failure.message)
                return
            }
            if (scenario == 'split') {
                File common = splitJar('common', 'fabric.mod.json', [id: 'example', version: '1',
                        mixins: [[config: 'example.client.json', environment: 'client']]])
                File client = splitJar('client', 'example.client.json', [mixinextras: [minVersion: '0.5.4']])
                check(name, '0.5.4', [menu, common, client])
                check(name, '0.5.4', [client, common, menu])
                assertThrows(IllegalStateException) { check(name, '0.5.4', [menu, common]) }
                splitJar('client', 'example.client.json', [mixinextras: [minVersion: '0.5.5']])
                def failure = assertThrows(IllegalStateException) { check(name, '0.5.4', [menu, common, client]) }
                assertTrue(failure.message.contains('0.5.5'), failure.message)
                return
            }
            check(name, '0.5.10', [menu])
            def error = assertThrows(IllegalStateException) { check(name, '0.5.0', [menu]) }
            ['mixins.modmenu.json', '0.5.4', '0.5.0'].each { assertTrue(error.message.contains(it), error.message) }
            assertThrows(IllegalStateException) { check(name, '0.5.4', []) }
            assertThrows(IllegalStateException) { check(name, '0.5.4', [menu, menu]) }
            assertThrows(IllegalStateException) { check(name, '0.5.4', [mod('modmenu', '20.0.1')]) }
            assertThrows(IllegalStateException) { check(name, '0.5.4', [menuWithMixins('0.5.4', [])]) }
            assertThrows(IllegalStateException) { check(name, '0.5.4', [menuWithMixins('0.5.10')]) }
            assertThrows(IllegalStateException) { check(name, '0.5.4', [menuWithMixins('invalid')]) }
        }
    }

    private File splitJar(String side, String path, Map content) {
        File file = new File(directory, "example-12345678-${side}-1.jar")
        new ZipOutputStream(new FileOutputStream(file)).withCloseable { zip ->
            zip.putNextEntry(new ZipEntry('META-INF/MANIFEST.MF'))
            zip.write("Manifest-Version: 1.0\r\nFabric-Loom-Split-Environment-Name: ${side}\r\n\r\n".getBytes('UTF-8'))
            zip.closeEntry()
            zip.putNextEntry(new ZipEntry(path))
            zip.write(JsonOutput.toJson(content).getBytes('UTF-8'))
            zip.closeEntry()
        }
        file
    }

    private File menuWithMixins(String minimum, List<String> api = MENU_API) {
        File file = new File(directory, 'menu.jar')
        Map descriptor = [id: 'modmenu', version: '20.0.0-beta.1', mixins: ['mixins.modmenu.json',
                [config: 'server.json', environment: 'server'], [config: 'client.json', environment: 'client']]]
        Map contents = ['fabric.mod.json': descriptor, 'mixins.modmenu.json': [mixinextras: [minVersion: minimum]],
                        'client.json': [mixinextras: [minVersion: '0.5.0']], 'server.json': [mixinextras: [minVersion: '9.0.0']]]
        new ZipOutputStream(new FileOutputStream(file)).withCloseable { zip ->
            contents.each { path, data ->
                zip.putNextEntry(new ZipEntry(path))
                zip.write(JsonOutput.toJson(data).getBytes('UTF-8'))
                zip.closeEntry()
            }
            api.each { type ->
                zip.putNextEntry(new ZipEntry('com/terraformersmc/modmenu/api/' + type + '.class'))
                zip.write(1)
                zip.closeEntry()
            }
        }
        file
    }

    private static List<String> parserLibraries() {
        return ['org/quiltmc/parsers/json/gson/GsonReader.class', 'org/quiltmc/parsers/json/gson/GsonWriter.class',
                'com/twelvemonkeys/lang/Validate.class', 'com/twelvemonkeys/io/FileUtil.class',
                'com/twelvemonkeys/image/ImageUtil.class', 'com/twelvemonkeys/imageio/AbstractMetadata.class',
                'com/twelvemonkeys/imageio/metadata/Directory.class', 'com/twelvemonkeys/imageio/plugins/webp/WebPImageReader.class',
                'org/quiltmc/parsers/json/JsonReader.class', 'org/quiltmc/parsers/json/JsonWriter.class']
    }

    @Test void licensedAndOrdinaryClientsNeedTheParserEvenWithIdenticalYaclMetadata() {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-1.20.1')
        Map runtime = [loaderVersion: target.loader.version, apiVersion: target.loader.apiVersion,
                       minecraftVersion: target.minecraft.version, standalone: false]
        File game = archive('game', 'version.json', '{"id":"1.20.1"}')
        List base = [game, mod('fabricloader', runtime.loaderVersion), mod('fabric-api', runtime.apiVersion),
                     mod('modmenu', target.loader.modMenuVersion), mod('mixinextras', target.loader.mixinExtrasVersion),
                     archive('config', 'fabric.mod.json', '{"id":"yet_another_config_lib_v3","version":"3.4.0+1.20.1-fabric"}',
                             ['dev/isxander/yacl3/api/YetAnotherConfigLib.class'])]
        File sql = archive('driver', 'fabric.mod.json', '{"id":"sqlite-jdbc","version":"3.53.2.0+2026-06-06"}', ['org/sqlite/JDBC.class'])
        File libs = archive('libraries', 'marker', '', parserLibraries().dropRight(2))
        File parser = archive('parser', 'marker', '', parserLibraries().takeRight(2))
        def verify = { name, paths -> LaunchClasspath.verify(catalog, target, runtime, name, paths, [sql], false, []) }
        ['runClient', 'runClientLicensed'].each { name ->
            verify(name, base + [sql, libs, parser])
            def missing = assertThrows(IllegalStateException) { verify(name, base + [sql, libs]) }
            assertTrue(missing.message.contains('JsonWriter'))
            assertThrows(IllegalStateException) { verify(name, base + [libs, parser]) }
            assertThrows(IllegalStateException) { verify(name, base + [sql, libs, parser, mod('fabric-extra', '1')]) }
        }
        verify('runServer', base)
        assertThrows(IllegalStateException) { verify('runServer', base + sql) }
    }

    @Test void lateNeoLibrariesAreClientOnly() {
        verifyLateNeoLibraries('26.3', '3.9.7+26.3-neoforge')
        verifyLateNeoLibraries('26.4', '3.9.12+26.4-neoforge')
    }

    private void verifyLateNeoLibraries(String game, String yacl) {
        Map target = CatalogTools.selectTarget(catalog, 'neoforge-' + game)
        Map runtime = [loaderVersion: target.loader.version, minecraftVersion: target.minecraft.version, standalone: false]
        def neo = { id, version, classes -> archive(id, 'META-INF/neoforge.mods.toml',
                '[[mods]]\nmodId="' + id + '"\nversion="' + version + '"', classes) }
        List base = [neo('neoforge', runtime.loaderVersion, []), archive('game', 'version.json', JsonOutput.toJson([id: game]))]
        String sqliteVersion = CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc').version
        File sql = neo('sqlite_jdbc', sqliteVersion, ['org/sqlite/JDBC.class'])
        File config = neo('yet_another_config_lib_v3', yacl, ['dev/isxander/yacl3/api/YetAnotherConfigLib.class'])
        def verify = { name, paths -> LaunchClasspath.verify(catalog, target, runtime, name, paths, [sql], false, [], config) }
        verify('runServer', base)
        File unpatched = new File(directory, 'original.jar')
        unpatched.bytes = config.bytes
        assertThrows(IllegalStateException) { verify('runClient', base + [sql, unpatched]) }
        [config, sql].each { late ->
            assertThrows(IllegalStateException) { verify('runServer', base + late) }
            ['runClient', 'runClientLicensed'].each { name ->
                verify(name, base + [sql, config])
                assertThrows(IllegalStateException) { verify(name, base + late) }
                assertThrows(IllegalStateException) { verify(name, base + [sql, config, late]) }
            }
        }
        assertTrue(catalog.optionalDependencies.yet_another_config_lib_v3.runtimeTargets.remove(target.id))
        ['runClient', 'runClientLicensed'].each { name ->
            assertThrows(IllegalStateException) { verify(name, base + sql) }
        }
    }

    private File mod(String id, String version) {
        List entries = id == 'modmenu' ? MENU_API.collect { 'com/terraformersmc/modmenu/api/' + it + '.class' } : []
        archive(id, 'fabric.mod.json', JsonOutput.toJson([id: id, version: version]), entries)
    }

    private File archive(String id, String path, String content, List<String> entries = []) {
        File file = new File(directory, id + '.jar')
        new ZipOutputStream(new FileOutputStream(file)).withCloseable { zip ->
            zip.putNextEntry(new ZipEntry(path))
            zip.write(content.getBytes('UTF-8'))
            zip.closeEntry()
            entries.each { name ->
                zip.putNextEntry(new ZipEntry(name))
                zip.write(1)
                zip.closeEntry()
            }
        }
        file
    }
}