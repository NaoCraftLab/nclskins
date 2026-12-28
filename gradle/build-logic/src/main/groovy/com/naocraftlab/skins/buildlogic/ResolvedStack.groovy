package com.naocraftlab.skins.buildlogic

import groovy.json.JsonSlurper
import java.util.jar.JarFile

final class ResolvedStack {
    private static final Set<String> REFERENCES = ['cpm', 'ears', 'waveycapes', 'fancymenu', 'konkrete', 'melody'] as Set
    private static final String YACL = 'yet_another_config_lib_v3'

    static Map verify(Map catalog, Map target, Map runtime, List<String> graph, Collection<File> files,
                      boolean compile, boolean developmentClasspath = false) {
        Map loader = target.loader
        String family = loader.id
        Map optional = catalog.optionalDependencies
        String fancy = CatalogTools.optionalCompileTargetId(catalog, target, 'fancymenu')
        String yacl = CatalogTools.optionalCompileTargetId(catalog, target, YACL)
        String wavey = CatalogTools.optionalCompileTargetId(catalog, target, 'waveycapes')
        if (target.artifact.remapJar) {
            graph = graph.collect { it.replaceFirst(/^remapped\.([^:]+:[^:]+)-[0-9a-f]{8}(?:-common)?:/, '$1:') }
        }
        Map required = ['com.google.code.gson:gson': loader.gsonVersion]
        if (family == 'forge') {
            required['io.github.llamalad7:mixinextras-forge'] = catalog.plugins.mixinExtras
            required['net.minecraftforge:fmlloader'] = runtime.minecraftVersion + '-' + runtime.loaderVersion
        }
        if (family == 'fabric') {
            required['net.fabricmc:fabric-loader'] = runtime.loaderVersion
            required['net.fabricmc.fabric-api:fabric-api'] = runtime.apiVersion
            required['io.github.llamalad7:mixinextras-fabric'] = loader.mixinExtrasVersion
        } else if (family == 'neoforge') {
            required['net.neoforged:neoforge'] = runtime.loaderVersion
            if (compile) required['io.github.llamalad7:mixinextras-neoforge'] = loader.mixinExtrasVersion
        }
        required.each { module, version -> CompatibilityHarness.requireComponent(graph, module, version) }
        String modMenuVersion = runtime.modMenuVersion ?: loader.modMenuVersion
        Map selected = ['maven.modrinth:modmenu': modMenuVersion,
                        'dev.isxander:yet-another-config-lib': optional[YACL].versions[yacl],
                        'maven.modrinth:Wq5SjeWM': optional.fancymenu.versions[fancy],
                        ('maven.modrinth:' + optional.waveycapes.projectId): optional.waveycapes.artifacts[wavey].versionId,
                        ('maven.modrinth:' + optional.cpm.projectId): optional.cpm.versions[target.id]]
        if (family == 'forge') {
            String suffix = '_mapped_parchment_' + CatalogTools.parchmentVersion(catalog, target) + '-' + runtime.minecraftVersion
            selected = selected.collectEntries { module, version -> [(module): version + suffix] }
        }
        selected['io.github.llamalad7:mixinextras-' + family] = loader.mixinExtrasVersion
        if (family == 'forge') selected['io.github.llamalad7:mixinextras-common'] = catalog.plugins.mixinExtras
        if (!compile && graph.any { String coordinate ->
            coordinate.startsWith('maven.modrinth:') && coordinate != 'maven.modrinth:modmenu:' + modMenuVersion
        }) throw new IllegalStateException('Unexpected optional module in resolved runtime')
        selected.each { module, version ->
            if (graph.any { it.startsWith(module + ':') }) CompatibilityHarness.requireComponent(graph, module, version)
        }
        Map versions = [:].withDefault { [] }
        boolean verifyGame = family == 'neoforge' && !compile
        List games = []
        files.findAll { it.isFile() && it.name.endsWith('.jar') }.each { file ->
            new JarFile(file, false).withCloseable { jar ->
                readVersions(target, jar, versions)
                if (compile && jar.getEntry('com/tom/cpm/client/PlayerProfile.class') &&
                        !jar.getEntry('com/tom/cpm/shared/animation/PersistentAnimationState.class')) {
                    throw new IllegalStateException("${target.id}: incompatible CPM API: missing PersistentAnimationState")
                }
                if (verifyGame) {
                    jar.entries().findAll { it.name == 'version.json' }.each { entry ->
                        games.add(jar.getInputStream(entry).withCloseable { new JsonSlurper().parse(it).id })
                    }
                }
            }
        }
        if (verifyGame && games != [runtime.minecraftVersion]) {
            throw new IllegalStateException("${target.id}: expected Minecraft ${runtime.minecraftVersion}, resolved ${games}")
        }
        Map expected = [(family == 'fabric' ? 'fabricloader' : family): runtime.loaderVersion]
        if (family == 'fabric') {
            expected['fabric-api'] = runtime.apiVersion
            if (!runtime.standalone) expected.modmenu = modMenuVersion
        }
        if (versions.containsKey('mixinextras')) expected.mixinextras = loader.mixinExtrasVersion
        if (compile) {
            expected.cpm = CatalogTools.cpmVersion(catalog, target)
            expected.waveycapes = optional.waveycapes.artifacts[wavey].version
            expected.fancymenu = optional.fancymenu.apiVersions[fancy]
            expected[YACL] = optional[YACL].versions[yacl]
        } else {
            rejectReferences(versions.keySet())
            if (runtime.standalone && versions.keySet().any { it in [YACL, 'sqlite_jdbc', 'sqlite-jdbc', 'modmenu'] }) {
                throw new IllegalStateException('Standalone runtime contains optional mods')
            }
            if (versions.containsKey(YACL) || (developmentClasspath && !runtime.standalone &&
                    !target.compileOnlyOptionalReferences?.containsKey(YACL) && !CatalogTools.yaclClientRunOnly(target))) {
                if (target.compileOnlyOptionalReferences?.containsKey(YACL)) throw new IllegalStateException('YACL compile reference leaked')
                expected[YACL] = optional[YACL].versions[target.id]
            }
        }
        expected.each { id, version ->
            if (!version || versions[id] != [version]) {
                throw new IllegalStateException("${target.id}: expected ${id}:${version}, resolved ${versions[id]}")
            }
        }
        versions
    }

    static void verifyApiModules(List<String> graph, List<String> declarations, boolean remapped) {
        Set expected = declarations as Set
        if (remapped) expected.removeIf { it.startsWith('net.fabricmc.fabric-api:fabric-api-deprecated:') }
        Set actual = graph.collect { it.replaceFirst(/^remapped\.([^:]+:[^:]+)-[0-9a-f]{8}(?:-common|-client)?:/, '$1:') }
                .findAll { it.startsWith('net.fabricmc.fabric-api:') } as Set
        if (!expected || expected != actual) {
            throw new IllegalStateException("Fabric API module drift: missing ${expected - actual}, unexpected ${actual - expected}")
        }
    }

    static Map readVersions(Map target, JarFile jar, Map versions) {
        String family = target.loader.id
        if (family == 'fabric') {
            def entry = jar.getEntry('fabric.mod.json')
            Map mod = entry ? jar.getInputStream(entry).withCloseable { new JsonSlurper().parse(it) } : null
            List api = ['ModMenuApi', 'ConfigScreenFactory']
            if (target.capabilities.updateNotification == 'modmenu-static-catalog') {
                api.addAll(['UpdateChecker', 'UpdateInfo', 'UpdateChannel'])
            }
            api.each { type ->
                boolean provided = jar.getEntry('com/terraformersmc/modmenu/api/' + type + '.class') != null
                if (provided != (mod?.id == 'modmenu')) {
                    throw new IllegalStateException("${new File(jar.name).name}: unexpected Mod Menu API provider for ${type}")
                }
            }
            if (mod) versions[mod.id].add(mod.version)
            return mod
        }
        def entry = jar.getEntry(family == 'forge' ? 'META-INF/mods.toml' : 'META-INF/neoforge.mods.toml')
        if (!entry) return
        String text = jar.getInputStream(entry).withCloseable { it.getText('UTF-8') }
        text.split(/(?m)^\h*\[\[mods\]\]\h*(?:#.*)?$/).drop(1).each { section ->
            String block = section.split(/(?m)^\s*\[/, 2)[0]
            def id = block =~ /(?m)^\s*modId\s*=\s*["']([^"']+)["']/
            def version = block =~ /(?m)^\s*version\s*=\s*["']([^"']+)["']/
            if (!id.find()) return
            String value = version.find() ? version.group(1) : null
            if (value == '${file.jarVersion}') value = jar.manifest?.mainAttributes?.getValue('Implementation-Version')
            if (id.group(1) == 'forge' && value == '${global.forgeVersion}') {
                value = jar.manifest?.getAttributes('net/minecraftforge/versions/forge/')?.getValue('Implementation-Version')
            }
            versions[id.group(1)].add(value)
        }
        return null
    }

    static void rejectReferences(Collection ids) {
        if (!Collections.disjoint(REFERENCES, ids)) throw new IllegalStateException('Compile-only mod in runtime')
    }
}