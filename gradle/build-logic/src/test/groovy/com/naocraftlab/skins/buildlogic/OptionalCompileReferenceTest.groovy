package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.gradle.testfixtures.ProjectBuilder

import static org.junit.jupiter.api.Assertions.*

class OptionalCompileReferenceTest {
    private final File repository = new File('../..').canonicalFile
    @TempDir File workspace

    @Test
    void actualCpmConventionKeepsTheExactReferenceOutOfRuntime() {
        Map catalog = CatalogTools.loadCatalog(repository)
        ['fabric-26.4': 'ox900qeK', 'fabric-26.3': 'y57itTtd', 'neoforge-26.4': 'XcwWaV93'].each { id, pin ->
            Map target = CatalogTools.selectTarget(catalog, id)
            File root = new File(workspace, id)
            assertTrue(root.mkdir())
            def project = ProjectBuilder.builder().withProjectDir(root).build()
            project.pluginManager.apply('java')
            project.ext.targetCatalog = catalog
            project.ext.targetSpec = target
            project.ext.nclskinsCatalogTools = CatalogTools
            project.ext.nclskinsCpmCompileConfiguration = 'compileOnly'
            project.apply(from: new File(repository, 'gradle/cpm-conventions.gradle'))

            def cpm = { String configuration ->
                project.configurations.getByName(configuration).allDependencies.findAll {
                    it.group == 'maven.modrinth' && it.name == 'h1E7sQNL'
                }
            }
            assertEquals([pin], cpm('compileClasspath')*.version)
            assertFalse(cpm('compileClasspath').first().transitive)
            assertTrue(cpm('runtimeClasspath').isEmpty())
            assertEquals([pin], cpm('testRuntimeClasspath')*.version)
        }
    }

    @Test
    void finalNeoForgeUsesOnlyLocalSameLoaderCompileReferences() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
        assertEquals('26.4', CatalogTools.minecraftCompileVersion(target))
        assertFalse(UpdateCatalogSite.catalog(catalog, []).targets.containsKey(target.id))
        assertEquals([:], UpdateCatalogSite.nativeCatalog(catalog, [], target.id).promos)
        assertTrue(CatalogTools.releaseTargets(catalog, '1.3.2').contains(target))
        assertEquals(catalog.targets*.id, CatalogTools.releaseTargets(catalog, '1.3.3')*.id)
        assertEquals(14, CatalogTools.releaseTargets(catalog, '1.3.3')*.id.toSet().size())
        assertEquals(catalog.targets*.id, CatalogTools.releaseTargets(catalog, '1.4.0-beta.5')*.id)
        assertTrue(CatalogTools.nativeUpdateEndpoint(target, '1.4.0-beta.5'))
        ['1.3.3-beta.1', '1.3.4', '1.4.0-beta.6', '1.4.0', null].each { version ->
            assertFalse(CatalogTools.releaseTargets(catalog, version).contains(target))
            assertFalse(CatalogTools.nativeUpdateEndpoint(target, version))
        }
        List inventory = ['1.3.2', '1.3.3'].collect { [version: it, targetIds: [target.id], url: "https://example.org/${it}"] }
        inventory.add([version: '1.3.4', targetIds: ['fabric-26.4'], url: 'https://example.org/next'])
        assertEquals(['1.3.2', '1.3.3'], UpdateCatalogSite.catalog(catalog, inventory).targets[target.id].versions)
        assertEquals('1.3.3', UpdateCatalogSite.nativeCatalog(catalog, inventory, target.id).promos['26.4-latest'])
        assertFalse(CatalogTools.optionalDependencyDevelopmentRuntimeEnabled(catalog, target, 'yet_another_config_lib_v3'))
        assertNull(CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc'))
        assertFalse(CatalogTools.releaseTargets(catalog).any { it.id == target.id })
        ['fancymenu', 'waveycapes', 'yet_another_config_lib_v3'].each { mod ->
            assertEquals('neoforge-26.3', CatalogTools.optionalCompileTargetId(catalog, target, mod))
        }
        assertTrue(CatalogTools.historicalTargets(catalog).contains(target))
    }

    @Test
    void pagesIncludeBetaOnlyWhenItsTargetAssetExists() {
        Map catalog = CatalogTools.loadCatalog(repository)
        String id = 'neoforge-26.4'
        List inventory = [[version: '1.3.3', targetIds: [id], url: 'https://example.org/stable'],
                          [version: '1.4.0-beta.5', targetIds: ['fabric-26.4'], url: 'https://example.org/beta']]
        assertEquals(['1.3.3'], UpdateCatalogSite.catalog(catalog, inventory).targets[id].versions)
        inventory[1].targetIds << id
        assertTrue(UpdateCatalogSite.catalog(catalog, inventory).targets[id].versions.contains('1.4.0-beta.5'))
    }

    @Test
    void localNeoForgeCannotPromoteOrReplaceAnExactOrForeignPin() {
        ['missingReference', 'donor', 'foreign', 'exact', 'fancyRuntime', 'cpmRuntime', 'yaclRuntime', 'loader', 'minecraft'].each { mutation ->
            Map catalog = CatalogTools.loadCatalog(repository)
            Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
            switch (mutation) {
                case 'loader': target.loader.id = 'fabric'; break
                case 'minecraft': target.minecraft.compileVersion = '26.4-pre-3'; break
                case 'cpmRuntime': catalog.optionalDependencies.cpm.artifacts[target.id] = 'donor'; break
                case 'yaclRuntime': catalog.optionalDependencies.yet_another_config_lib_v3.runtimeTargets += target.id; break
                case 'missingReference': target.compileOnlyOptionalReferences.remove('waveycapes'); break
                case 'donor': target.compileOnlyOptionalReferences.cpm = 'neoforge-26.3'; break
                case 'foreign': target.compileOnlyOptionalReferences.cpm = 'fabric-26.3'; break
                case 'exact': catalog.optionalDependencies.cpm.versions[target.id] = 'exactPin'; break
                case 'fancyRuntime': catalog.optionalDependencies.fancymenu.runtimeArtifacts[target.id] = ['donor']; break
            }
            assertThrows(IllegalArgumentException, {
                CatalogTools.optionalCompileTargetId(catalog, target, 'cpm')
            }, mutation)
        }
    }

    @Test
    void cpmUsesExactCompileAndTestInputsWithoutShippingThem() {
        Map catalog = CatalogTools.loadCatalog(repository)
        ['fabric-26.4': 'ox900qeK', 'neoforge-26.4': 'XcwWaV93'].each { id, pin ->
            def project = org.gradle.testfixtures.ProjectBuilder.builder().build()
            project.pluginManager.apply('java')
            project.ext.targetCatalog = catalog
            project.ext.targetSpec = CatalogTools.selectTarget(catalog, id)
            project.ext.nclskinsCatalogTools = CatalogTools
            project.ext.nclskinsCpmCompileConfiguration = 'compileOnly'
            project.apply(from: new File(repository, 'gradle/cpm-conventions.gradle'))
            assertEquals(id, CatalogTools.optionalCompileTargetId(catalog, project.targetSpec, 'cpm'))
            assertEquals(pin, catalog.optionalDependencies.cpm.artifacts[id].versionId)
            assertEquals([pin], project.configurations.compileOnly.dependencies*.version)
            assertEquals([pin], project.configurations.testRuntimeClasspath.allDependencies*.version)
            assertTrue(project.configurations.runtimeClasspath.allDependencies.empty)
        }
    }

    @Test
    void experimentalTargetResolvesDonorPinsButRemainsOutsideReleaseSelection() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        target.releaseEligible = false
        target.remove('releaseStage')

        assertEquals(14, catalog.targets.size())
        assertEquals(12, CatalogTools.releaseTargets(catalog).size())
        assertEquals(false, target.releaseEligible)
        assertFalse(CatalogTools.releaseTargets(catalog).any { it.id == target.id })
        assertEquals('fabric-26.3', CatalogTools.optionalCompileTargetId(catalog, target, 'fancymenu'))
        assertEquals('fabric-26.3', CatalogTools.optionalCompileTargetId(catalog, target, 'waveycapes'))
        assertEquals('fabric-26.4', CatalogTools.optionalCompileTargetId(catalog, target, 'cpm'))
        assertEquals('26.4-pre-3', CatalogTools.minecraftCompileVersion(target))
        assertEquals('26.4-pre.3', CatalogTools.minecraftExperimentalRuntimeVersion(
                target.minecraft.version, CatalogTools.minecraftCompileVersion(target)))
        assertEquals('26.4-pre.3', target.minecraft.runtimeVersion)
        assertEquals('>=26.4-pre.3', target.minecraft.predicate)
        assertFalse(catalog.optionalDependencies.fancymenu.versions.containsKey(target.id))
        assertFalse(catalog.optionalDependencies.waveycapes.artifacts.containsKey(target.id))
        assertEquals([], catalog.optionalDependencies.fancymenu.runtimeArtifacts[target.id])
        assertNull(CatalogTools.optionalDependencyVersion(catalog, target, 'waveycapes'))
        assertNull(CatalogTools.optionalDependencyPredicate(catalog, target, 'waveycapes'))
    }

    @Test
    void referencesCannotBePromotedOrUseAnAmbiguousOrForeignDonor() {
        [promote: 'optional compile references require', sameTarget: 'invalid fancymenu compile reference donor',
         otherLine: 'invalid fancymenu compile reference donor', otherLoader: 'invalid waveycapes compile reference donor',
         knownExactPin: 'ambiguous or incompatible fancymenu', claimedRuntime: 'cannot have runtime artifacts'].each { mutation, expected ->
            Map catalog = CatalogTools.loadCatalog(repository)
            Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
            target.releaseEligible = false
            target.remove('releaseStage')
            Map fancy = catalog.optionalDependencies.fancymenu
            switch (mutation) {
                case 'promote': target.releaseEligible = true; break
                case 'sameTarget': target.compileOnlyOptionalReferences.fancymenu = target.id; break
                case 'otherLine': target.compileOnlyOptionalReferences.fancymenu = 'fabric-26.2'; break
                case 'otherLoader': target.compileOnlyOptionalReferences.waveycapes = 'neoforge-26.3'; break
                case 'knownExactPin': fancy.versions[target.id] = fancy.versions['fabric-26.3']; break
                case 'claimedRuntime': fancy.runtimeArtifacts[target.id] = fancy.runtimeArtifacts['fabric-26.3']; break
            }
            def error = assertThrows(IllegalArgumentException, {
                CatalogTools.optionalCompileTargetId(catalog, target, 'fancymenu')
            }, mutation)
            assertTrue(error.message.contains(expected), error.message)
            if (mutation == 'promote') {
                assertFalse(CatalogTools.releaseTargets(catalog).any { it.id == target.id })
            }
        }
    }
}
