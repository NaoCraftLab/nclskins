package com.naocraftlab.skins.buildlogic

import groovy.json.JsonOutput
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import static org.junit.jupiter.api.Assertions.*

class ResolvedStackTest {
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
        ['waveycapes', 'fancymenu', 'konkrete', 'melody', 'cpm'].each { id ->
            File leak = mod(id, '1.0.0')
            assertThrows(IllegalStateException) {
                CompatibilityHarness.verifyFabricClasspath(files + leak, graph, runtime, production)
            }
        }
    }

    @Test void refusesHiddenUpgradesAndMissingOrWrongCompileInputs() {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map runtime = CatalogTools.compatibilityRuntime(target, '26.4')
        List graph = ['net.fabricmc:fabric-loader:0.20.0', 'net.fabricmc.fabric-api:fabric-api:0.168.1+26.4',
                      'com.google.code.gson:gson:2.15.0', 'io.github.llamalad7:mixinextras-fabric:0.5.5']
        List files = [mod('fabricloader', '0.20.0'), mod('fabric-api', '0.168.1+26.4'),
                      mod('modmenu', '22.0.0-alpha.8'), mod('yet_another_config_lib_v3', '3.9.11+26.4-fabric'),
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
    }

    @Test void profileWithoutAnimationStateIsNotCompatibleEvenWhenCpmMetadataMatches() {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map runtime = CatalogTools.compatibilityRuntime(target, '26.4')
        List graph = ['net.fabricmc:fabric-loader:0.20.0', 'net.fabricmc.fabric-api:fabric-api:0.168.1+26.4',
                      'com.google.code.gson:gson:2.15.0', 'io.github.llamalad7:mixinextras-fabric:0.5.5']
        List files = [mod('fabricloader', '0.20.0'), mod('fabric-api', '0.168.1+26.4'),
                      mod('modmenu', '22.0.0-alpha.8'), mod('yet_another_config_lib_v3', '3.9.11+26.4-fabric'),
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

    @Test void licensedAndOrdinaryClientsNeedTheParserEvenWithIdenticalYaclMetadata() {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-1.20.1')
        Map runtime = [loaderVersion: target.loader.version, apiVersion: target.loader.apiVersion,
                       minecraftVersion: target.minecraft.version, standalone: false]
        File game = archive('game', 'version.json', '{"id":"1.20.1"}')
        List base = [game, mod('fabricloader', runtime.loaderVersion), mod('fabric-api', runtime.apiVersion),
                     mod('modmenu', target.loader.modMenuVersion),
                     archive('config', 'fabric.mod.json', '{"id":"yet_another_config_lib_v3","version":"3.4.0+1.20.1-fabric"}',
                             ['dev/isxander/yacl3/api/YetAnotherConfigLib.class'])]
        File sql = archive('driver', 'fabric.mod.json', '{"id":"sqlite-jdbc","version":"3.53.2.0+2026-06-06"}', ['org/sqlite/JDBC.class'])
        File libs = archive('libraries', 'marker', '', ['org/quiltmc/parsers/json/gson/GsonReader.class',
                'org/quiltmc/parsers/json/gson/GsonWriter.class', 'com/twelvemonkeys/lang/Validate.class',
                'com/twelvemonkeys/io/FileUtil.class', 'com/twelvemonkeys/image/ImageUtil.class',
                'com/twelvemonkeys/imageio/AbstractMetadata.class', 'com/twelvemonkeys/imageio/metadata/Directory.class',
                'com/twelvemonkeys/imageio/plugins/webp/WebPImageReader.class'])
        File parser = archive('parser', 'marker', '', ['org/quiltmc/parsers/json/JsonReader.class', 'org/quiltmc/parsers/json/JsonWriter.class'])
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
        Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.3')
        Map runtime = [loaderVersion: target.loader.version, minecraftVersion: target.minecraft.version, standalone: false]
        def neo = { id, version, classes -> archive(id, 'META-INF/neoforge.mods.toml',
                '[[mods]]\nmodId="' + id + '"\nversion="' + version + '"', classes) }
        List base = [neo('neoforge', runtime.loaderVersion, []), archive('game', 'version.json', '{"id":"26.3"}')]
        File sql = neo('sqlite_jdbc', '3.53.2.0+2026-06-06', ['org/sqlite/JDBC.class'])
        File config = neo('yet_another_config_lib_v3', '3.9.7+26.3-neoforge', ['dev/isxander/yacl3/api/YetAnotherConfigLib.class'])
        def verify = { name, paths -> LaunchClasspath.verify(catalog, target, runtime, name, paths, [sql], false, []) }
        verify('runServer', base)
        [config, sql].each { late ->
            assertThrows(IllegalStateException) { verify('runServer', base + late) }
            ['runClient', 'runClientLicensed'].each { name ->
                verify(name, base + [sql, config])
                assertThrows(IllegalStateException) { verify(name, base + late) }
            }
        }
    }

    private File mod(String id, String version) {
        archive(id, 'fabric.mod.json', JsonOutput.toJson([id: id, version: version]))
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