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
        ['fabric-26.4': 'ox900qeK', 'fabric-26.3': 'PlpYva18', 'neoforge-26.4': 'XcwWaV93'].each { id, pin ->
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
            assertEquals(id, CatalogTools.optionalCompileTargetId(catalog, target, 'cpm'))
            assertEquals(pin, catalog.optionalDependencies.cpm.artifacts[id].versionId)
            assertEquals([pin], cpm('compileOnly')*.version)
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
        List ids = catalog.targets*.id
        assertEquals(14, ids.toSet().size())
        assertEquals(ids, CatalogTools.historicalTargets(catalog)*.id)
        ['1.3.2', '1.4.0-beta.4'].each { version ->
            assertEquals(ids, CatalogTools.releaseTargets(catalog, version)*.id)
            assertEquals(ids - target.id, CatalogTools.unplannedReleaseTargets(catalog, version)*.id)
        }
        ['1.3.3-beta.1', '1.3.3', '1.3.4', '1.4.0-beta.5', '1.4.0-beta.6', '1.4.0', null].each { version ->
            assertEquals(ids, CatalogTools.releaseTargets(catalog, version)*.id)
            assertEquals(ids, CatalogTools.unplannedReleaseTargets(catalog, version)*.id)
            assertTrue(CatalogTools.nativeUpdateEndpoint(target, version))
        }
        List inventory = ['1.3.2', '1.3.3'].collect { [version: it, targetIds: [target.id], url: "https://example.org/${it}"] }
        inventory.add([version: '1.3.4', targetIds: ['fabric-26.4'], url: 'https://example.org/next'])
        assertEquals(['1.3.2', '1.3.3'], UpdateCatalogSite.catalog(catalog, inventory).targets[target.id].versions)
        assertEquals('1.3.3', UpdateCatalogSite.nativeCatalog(catalog, inventory, target.id).promos['26.4-latest'])
        assertTrue(CatalogTools.optionalDependencyDevelopmentRuntimeEnabled(catalog, target, 'yet_another_config_lib_v3'))
        assertNull(CatalogTools.optionalDependencyPredicate(catalog, target, 'yet_another_config_lib_v3', '1.3.3'))
        assertEquals('maven.modrinth:bTTf2DEw:Dp5AlTCK',
                CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc').coordinate)
        assertTrue(CatalogTools.releaseTargets(catalog).contains(target))
        ['fancymenu', 'waveycapes', 'yet_another_config_lib_v3'].each { mod ->
            assertEquals(mod == 'waveycapes' ? 'neoforge-26.3' : target.id, CatalogTools.optionalCompileTargetId(catalog, target, mod))
        }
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
    void developmentClientsUseExactLibrariesWithoutPublishingCompileOnlyReferences() {
        Map catalog = CatalogTools.loadCatalog(repository)
        String yacl = 'yet_another_config_lib_v3'
        List runtimeIds = catalog.optionalDependencies[yacl].runtimeTargets
        assertEquals(catalog.targets*.id as Set, runtimeIds as Set)
        assertEquals(runtimeIds.size(), runtimeIds.toSet().size())
        assertEquals(['neoforge-26.3', 'neoforge-26.4'], catalog.targets.findAll {
            CatalogTools.yaclClientRunOnly(it)
        }*.id)
        catalog.targets.each { target ->
            assertTrue(CatalogTools.optionalDependencyDevelopmentRuntimeEnabled(catalog, target, yacl))
            assertEquals(target.id, CatalogTools.optionalCompileTargetId(catalog, target, yacl))
            assertEquals(target.minecraft.version == '26.4' ? 'maven.modrinth:bTTf2DEw:Dp5AlTCK' : 'maven.modrinth:bTTf2DEw:EEE7nXWy',
                    CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc').coordinate)
            if (target.loader.id == 'fabric') {
                assertNotNull(target.loader.modMenuVersion)
                assertEquals('sqlite-jdbc', CatalogTools.fabricDependencyId(catalog, target, 'sqlite_jdbc'))
            }
            ['earsBuzz', 'earsWard', 'earsThermite'].each { family ->
                assertFalse(CatalogTools.optionalDependencyDevelopmentRuntimeEnabled(catalog, target, family))
                assertNull(CatalogTools.optionalDependencyPredicate(catalog, target, family))
            }
            target.compileOnlyOptionalReferences?.keySet()?.each { dependency ->
                ['1.4.0-beta.5', '1.4.0-beta.6'].each { version ->
                    assertNull(CatalogTools.optionalDependencyPredicate(catalog, target, dependency, version))
                }
            }
        }
    }

    @Test
    void localNeoForgeCannotPromoteOrReplaceAnExactOrForeignPin() {
        ['missingReference', 'donor', 'foreign', 'exact', 'fancyRuntime', 'cpmRuntime', 'yaclExact', 'loader', 'minecraft'].each { mutation ->
            Map catalog = CatalogTools.loadCatalog(repository)
            Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
            switch (mutation) {
                case 'loader': target.loader.id = 'fabric'; break
                case 'minecraft': target.minecraft.compileVersion = '26.4-pre-3'; break
                case 'cpmRuntime': catalog.optionalDependencies.cpm.artifacts[target.id] = 'donor'; break
                case 'yaclExact': target.compileOnlyOptionalReferences.yet_another_config_lib_v3.exact = 'foreign'; break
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
    void experimentalTargetResolvesDonorPinsButRemainsOutsideReleaseSelection() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        target.releaseEligible = false
        target.remove('compatibility')
        target.compileOnlyOptionalReferences.fancymenu = 'fabric-26.3'
        catalog.optionalDependencies.fancymenu.versions.remove(target.id)
        catalog.optionalDependencies.fancymenu.apiVersions.remove(target.id)
        target.minecraft.putAll(compileVersion: '26.4-pre-3', runtimeVersion: '26.4-pre.3',
                    minimumRuntimeVersion: '26.4-pre.3', predicate: '>=26.4-pre.3')

        assertEquals(14, catalog.targets.size())
        assertEquals(catalog.targets*.id - target.id, CatalogTools.releaseTargets(catalog)*.id)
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

        Map cpm = catalog.optionalDependencies.cpm
        cpm.compileOnlyArtifacts = [(target.id): cpm.artifacts.remove(target.id)]
        cpm.versions.remove(target.id)
        assertEquals('ox900qeK', CatalogTools.cpmArtifact(catalog, target, false).versionId)
        assertNull(CatalogTools.cpmArtifact(catalog, target, true))
        assertNull(CatalogTools.optionalDependencyPredicate(catalog, target, 'cpm'))
        assertFalse(CatalogTools.historicalTargets(catalog).contains(target))
    }

    @Test
    void referencesCannotBePromotedOrUseAnAmbiguousOrForeignDonor() {
        [promote: 'optional compile references require', sameTarget: 'invalid fancymenu compile reference donor',
         otherLine: 'invalid fancymenu compile reference donor', otherLoader: 'invalid waveycapes compile reference donor',
         knownExactPin: 'ambiguous or incompatible fancymenu', claimedRuntime: 'cannot have runtime artifacts'].each { mutation, expected ->
            Map catalog = CatalogTools.loadCatalog(repository)
            Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
            target.releaseEligible = false
            target.remove('compatibility')
            target.compileOnlyOptionalReferences.fancymenu = 'fabric-26.3'
            catalog.optionalDependencies.fancymenu.versions.remove(target.id)
            catalog.optionalDependencies.fancymenu.apiVersions.remove(target.id)
            target.minecraft.putAll(compileVersion: '26.4-pre-3', runtimeVersion: '26.4-pre.3',
                    minimumRuntimeVersion: '26.4-pre.3', predicate: '>=26.4-pre.3')
            Map fancy = catalog.optionalDependencies.fancymenu
            switch (mutation) {
                case 'promote': target.releaseEligible = true; break
                case 'sameTarget': target.compileOnlyOptionalReferences.fancymenu = target.id; break
                case 'otherLine': target.compileOnlyOptionalReferences.fancymenu = 'fabric-26.2'; break
                case 'otherLoader': target.compileOnlyOptionalReferences.waveycapes = 'neoforge-26.3'; break
                case 'knownExactPin': fancy.versions[target.id] = fancy.versions['fabric-26.3']; break
                case 'claimedRuntime': fancy.runtimeArtifacts[target.id] = ['maven.modrinth:Wq5SjeWM:vfSqvnY7']; break
            }
            def error = assertThrows(IllegalArgumentException, {
                CatalogTools.optionalCompileTargetId(catalog, target, 'fancymenu')
            }, mutation)
            assertTrue(error.message.contains(expected), error.message)
            if (mutation == 'promote') {
                assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog) }
            }
        }
    }
}
