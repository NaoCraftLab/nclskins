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

    private static final String LOOM_SIDE = 'Fabric-Loom-Split-Environment-Name'

    private static Map readMixin(JarFile jar, String path) {
        def entry = jar.getEntry(path)
        if (!entry) throw new IllegalStateException("${new File(jar.name).name}: missing Mixin configuration ${path}")
        jar.getInputStream(entry).withCloseable { new JsonSlurper().parse(it) as Map }
    }

    private static Map clientMixin(JarFile jar, String path, Collection<File> files) {
        if (jar.getEntry(path) || jar.manifest?.mainAttributes?.getValue(LOOM_SIDE) != 'common') {
            return readMixin(jar, path)
        }
        String name = new File(jar.name).name.replaceFirst(/(-[0-9a-f]{8})-common-/, '$1-client-')
        def matches = files.findAll { it.name == name && it.isFile() }
        if (matches.size() != 1) throw new IllegalStateException("Expected one Loom client JAR ${name} for ${path}")
        new JarFile(matches.first(), false).withCloseable { client ->
            if (client.manifest?.mainAttributes?.getValue(LOOM_SIDE) != 'client') {
                throw new IllegalStateException("Missing Loom client half for ${path}")
            }
            readMixin(client, path)
        }
    }

    private static void collectClientMixins(JarFile jar, Map mod, Collection<File> files, Map<String, String> minima) {
        if (mod.environment == 'server') return
        mod.mixins?.each { declaration ->
            if (declaration instanceof Map && declaration.environment == 'server') return
            String path = declaration instanceof Map ? declaration.config : declaration
            def minimum = clientMixin(jar, path, files).mixinextras?.minVersion
            if (minimum == null) return
            if (!(minimum instanceof String) || !(minimum ==~ /\d+\.\d+\.\d+/)) {
                throw new IllegalStateException("${mod.id} ${path}: invalid MixinExtras minimum ${minimum}")
            }
            minima["${mod.id} ${path}".toString()] = minimum
        }
    }

    private static void verifyMixinExtras(String label, List versions, Map<String, String> minima) {
        if (versions.size() != 1 || !(versions.first() ==~ /\d+\.\d+\.\d+/)) {
            throw new IllegalStateException("${label}: expected one MixinExtras version, resolved ${versions}")
        }
        String available = versions.first()
        List actual = available.tokenize('.')*.toBigInteger()
        minima.each { source, minimum ->
            List required = minimum.tokenize('.')*.toBigInteger()
            int order = (actual[0] <=> required[0]) ?: (actual[1] <=> required[1]) ?: (actual[2] <=> required[2])
            if (order < 0) {
                throw new IllegalStateException("${label} ${source}: requires MixinExtras >=${minimum}, resolved ${available}")
            }
        }
    }

    static Map verify(Map catalog, Map target, Map runtime, String name, Collection<File> files,
                      Collection<File> sqliteFiles, boolean harness, List<String> apiModules, File patchedYacl = null) {
        boolean client = name != 'runServer'
        boolean fabric = target.loader.id == 'fabric'
        Map pin = CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc')
        boolean sqlite = client && !runtime.standalone
        if (sqlite && pin == null) throw new IllegalStateException("${target.id}: missing SQLite client artifact")
        boolean localYacl = CatalogTools.optionalCompileTargetId(catalog, target, YACL) == target.id
        if (!runtime.standalone && localYacl != CatalogTools.optionalDependencyDevelopmentRuntimeEnabled(catalog, target, YACL)) {
            throw new IllegalStateException("${target.id}: inconsistent YACL development runtime coverage")
        }
        boolean yacl = !runtime.standalone && localYacl &&
                (client || (!harness && !CatalogTools.yaclClientRunOnly(target)))
        Map versions = [:].withDefault { [] }
        Map<String, String> minima = [:]
        Map providers = [:].withDefault { [] }
        Set markers = [JDBC, CONFIG] as Set
        if (fabric && client) markers.addAll(LIBRARIES)
        List games = []
        files.findAll { it.isFile() && it.name.endsWith('.jar') }.each { file ->
            new JarFile(file, false).withCloseable { jar ->
                Map mod = ResolvedStack.readVersions(target, jar, versions)
                markers.each { path ->
                    if (jar.getEntry(path)) providers[path].add(file.canonicalFile)
                }
                if (jar.getEntry('version.json')) {
                    games.add(jar.getInputStream(jar.getEntry('version.json')).withCloseable { new JsonSlurper().parse(it).id })
                }
                if (fabric && client && mod) {
                    collectClientMixins(jar, mod, files, minima)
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
            if (client) {
                verifyMixinExtras(label, versions.mixinextras, minima)
                expected.mixinextras = [target.loader.mixinExtrasVersion]
            }
            if (client || runtime.standalone) expected.modmenu = runtime.standalone ? [] :
                    [runtime.modMenuVersion ?: target.loader.modMenuVersion]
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
        if (yacl && (patchedYacl != null || (!harness && CatalogTools.yaclClientRunOnly(target))) &&
                providers[CONFIG] != [patchedYacl?.canonicalFile]) {
            throw new IllegalStateException("${label}: expected the adapted YACL artifact")
        }
        if (fabric && client) {
            def wrong = LIBRARIES.findAll { providers[it].size() != (yacl ? 1 : 0) }
            if (wrong) throw new IllegalStateException("${label}: unexpected YACL library providers for ${wrong}")
        }
        [mods: versions, games: games, providers: providers.collectEntries { path, sources ->
            [(path): sources.collect { it instanceof File ? it.name : it }]
        }]
    }
}
