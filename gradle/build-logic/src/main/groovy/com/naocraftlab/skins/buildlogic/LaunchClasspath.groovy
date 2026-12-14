package com.naocraftlab.skins.buildlogic

import groovy.json.JsonSlurper
import java.util.jar.JarFile
import java.util.zip.ZipInputStream

final class LaunchClasspath {
    private static final String YACL = 'yet_another_config_lib_v3'
    private static final String JDBC = 'org/sqlite/JDBC.class'
    private static final String CONFIG = 'dev/isxander/yacl3/api/YetAnotherConfigLib.class'
    private static final Set<String> LIBRARIES = [
            'org/quiltmc/parsers/json/JsonReader.class', 'org/quiltmc/parsers/json/JsonWriter.class',
            'org/quiltmc/parsers/json/gson/GsonReader.class', 'org/quiltmc/parsers/json/gson/GsonWriter.class',
            'com/twelvemonkeys/lang/Validate.class', 'com/twelvemonkeys/io/FileUtil.class',
            'com/twelvemonkeys/image/ImageUtil.class', 'com/twelvemonkeys/imageio/AbstractMetadata.class',
            'com/twelvemonkeys/imageio/metadata/Directory.class',
            'com/twelvemonkeys/imageio/plugins/webp/WebPImageReader.class'] as Set

    static Map verify(Map catalog, Map target, Map runtime, String name, Collection<File> files,
                      Collection<File> sqliteFiles, boolean harness, List<String> apiModules) {
        boolean client = name != 'runServer'
        boolean fabric = target.loader.id == 'fabric'
        Map pin = CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc')
        boolean sqlite = client && !runtime.standalone && pin != null
        boolean yacl = !runtime.standalone && !target.compileOnlyOptionalReferences?.containsKey(YACL) &&
                (client || (!harness && target.id != 'neoforge-26.3'))
        Map versions = [:].withDefault { [] }
        Map providers = [:].withDefault { [] }
        Set markers = [JDBC, CONFIG] as Set
        if (fabric && client) markers.addAll(LIBRARIES)
        List games = []
        files.findAll { it.isFile() && it.name.endsWith('.jar') }.each { file ->
            new JarFile(file, false).withCloseable { jar ->
                ResolvedStack.readVersions(target.loader.id, jar, versions)
                markers.each { path ->
                    if (jar.getEntry(path)) providers[path].add(file.canonicalFile)
                }
                if (jar.getEntry('version.json')) {
                    games.add(jar.getInputStream(jar.getEntry('version.json')).withCloseable { new JsonSlurper().parse(it).id })
                }
                if (fabric && client && jar.getEntry('fabric.mod.json')) {
                    def mod = jar.getInputStream(jar.getEntry('fabric.mod.json')).withCloseable { new JsonSlurper().parse(it) }
                    if (mod.id == YACL) {
                        mod.jars?.each { nested ->
                            def entry = jar.getEntry(nested.file)
                            if (!entry) throw new IllegalStateException("Missing YACL library ${nested.file}")
                            new ZipInputStream(jar.getInputStream(entry)).withCloseable { zip ->
                                for (def item = zip.nextEntry; item != null; item = zip.nextEntry) {
                                    if (LIBRARIES.contains(item.name)) providers[item.name].add(nested.file)
                                }
                            }
                        }
                    }
                }
            }
        }
        String label = "${target.id} ${name}"
        ResolvedStack.rejectReferences(versions.keySet())
        int gameParts = target.sourceLayout == 'fabricSplit' && client ? 2 : 1
        if (games != [runtime.minecraftVersion] * gameParts) {
            throw new IllegalStateException("${label}: expected Minecraft ${runtime.minecraftVersion}, resolved ${games}")
        }
        Map expected = [(fabric ? 'fabricloader' : target.loader.id): [runtime.loaderVersion],
                        (YACL): yacl ? [catalog.optionalDependencies[YACL].versions[target.id]] : [],
                        'sqlite-jdbc': sqlite && fabric ? [pin.version] : [],
                        sqlite_jdbc: sqlite && !fabric ? [pin.version] : []]
        if (fabric) {
            expected['fabric-api'] = [runtime.apiVersion]
            apiModules.each { coordinate ->
                def (group, module, version) = coordinate.split(':')
                if (module != 'fabric-api-deprecated' && (client || versions.containsKey(module))) {
                    expected[module] = [version]
                }
            }
            if (versions.keySet().any { it.startsWith('fabric-') && !expected.containsKey(it) }) {
                throw new IllegalStateException("${label}: unexpected Fabric API module")
            }
            if (client || runtime.standalone) expected.modmenu = runtime.standalone ? [] : [target.loader.modMenuVersion]
        }
        expected.each { id, values ->
            if ((versions.get(id) ?: []) != values) {
                throw new IllegalStateException("${label}: expected ${id} ${values}, resolved ${versions.get(id)}")
            }
        }
        if (providers[JDBC] != (sqlite ? sqliteFiles.collect { it.canonicalFile } : []) || providers[JDBC].size() != (sqlite ? 1 : 0)) {
            throw new IllegalStateException("${label}: wrong SQLite JDBC class provider")
        }
        if (providers[CONFIG].size() != (yacl ? 1 : 0)) throw new IllegalStateException("${label}: wrong YACL class provider")
        if (fabric && client) {
            def wrong = LIBRARIES.findAll { providers[it].size() != (yacl ? 1 : 0) }
            if (wrong) throw new IllegalStateException("${label}: unexpected YACL library providers for ${wrong}")
        }
        [mods: versions, games: games, providers: providers.collectEntries { path, sources ->
            [(path): sources.collect { it instanceof File ? it.name : it }]
        }]
    }
}
