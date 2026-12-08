package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class OptionalCompileReferenceTest {
    private final File repository = new File('../..').canonicalFile

    @Test
    void finalNeoForgeUsesOnlyLocalSameLoaderCompileReferences() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
        assertEquals('26.4', CatalogTools.minecraftCompileVersion(target))
        assertTrue(UpdateCatalogSite.catalog(catalog, []).targets.containsKey(target.id))
        assertEquals([:], UpdateCatalogSite.nativeCatalog(catalog, [], target.id).promos)
        assertTrue(CatalogTools.releaseTargets(catalog, '1.3.2').contains(target))
        assertFalse(CatalogTools.releaseTargets(catalog, '1.3.3').contains(target))
        assertFalse(CatalogTools.optionalDependencyDevelopmentRuntimeEnabled(catalog, target, 'yet_another_config_lib_v3'))
        assertNull(CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc'))
        assertFalse(CatalogTools.releaseTargets(catalog).any { it.id == target.id })
        ['cpm', 'fancymenu', 'waveycapes', 'yet_another_config_lib_v3'].each { mod ->
            assertEquals('neoforge-26.3', CatalogTools.optionalCompileTargetId(catalog, target, mod))
        }
        CatalogTools.validate(repository, catalog)
    }

    @Test
    void localNeoForgeCannotPromoteOrReplaceAnExactOrForeignPin() {
        ['missingReference', 'foreign', 'exact', 'fancyRuntime', 'cpmRuntime', 'yaclRuntime', 'loader', 'minecraft'].each { mutation ->
            Map catalog = CatalogTools.loadCatalog(repository)
            Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
            switch (mutation) {
                case 'loader': target.loader.id = 'fabric'; break
                case 'minecraft': target.minecraft.compileVersion = '26.4-pre-3'; break
                case 'cpmRuntime': catalog.optionalDependencies.cpm.artifacts[target.id] = 'donor'; break
                case 'yaclRuntime': catalog.optionalDependencies.yet_another_config_lib_v3.runtimeTargets += target.id; break
                case 'missingReference': target.compileOnlyOptionalReferences.remove('waveycapes'); break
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
    void cpmReferenceNeverEntersTestRuntime() {
        Map catalog = CatalogTools.loadCatalog(repository)
        def project = org.gradle.testfixtures.ProjectBuilder.builder().build()
        project.pluginManager.apply('java')
        project.ext.targetCatalog = catalog
        project.ext.targetSpec = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
        project.ext.nclskinsCatalogTools = CatalogTools
        project.ext.nclskinsCpmCompileConfiguration = 'compileOnly'
        project.apply(from: new File(repository, 'gradle/cpm-conventions.gradle'))
        assertTrue(project.configurations.testRuntimeClasspath.allDependencies.empty)
        assertEquals([catalog.optionalDependencies.cpm.versions['neoforge-26.3']],
                project.configurations.compileOnly.dependencies*.version)
    }

    @Test
    void experimentalTargetResolvesDonorPinsButRemainsOutsideReleaseSelection() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        target.releaseEligible = false
        target.remove('releaseStage')

        CatalogTools.validate(repository, catalog)
        assertFalse(CatalogTools.releaseTargets(catalog).any { it.id == target.id })
        assertEquals('fabric-26.3', CatalogTools.optionalCompileTargetId(catalog, target, 'fancymenu'))
        assertEquals('fabric-26.3', CatalogTools.optionalCompileTargetId(catalog, target, 'waveycapes'))
        assertEquals('fabric-26.4', CatalogTools.optionalCompileTargetId(catalog, target, 'cpm'))
        assertEquals('26.4-pre-3', CatalogTools.minecraftCompileVersion(target))
        assertEquals('>=26.4-pre.3', target.minecraft.predicate)
    }

    @Test
    void referencesCannotBePromotedOrUseAnAmbiguousOrForeignDonor() {
        [promote: 'optional compile references require', sameTarget: 'invalid fancymenu compile reference donor',
         otherLine: 'invalid fancymenu compile reference donor', otherLoader: 'invalid waveycapes compile reference donor',
         knownExactPin: 'ambiguous or incompatible fancymenu', claimedRuntime: 'cannot have runtime artifacts',
         removeReference: 'WaveyCapes must pin'].each { mutation, expected ->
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
                case 'removeReference': target.compileOnlyOptionalReferences.remove('waveycapes'); break
            }
            def error = assertThrows(IllegalArgumentException, { CatalogTools.validate(repository, catalog) }, mutation)
            assertTrue(error.message.contains(expected), error.message)
            if (mutation == 'promote') {
                assertFalse(CatalogTools.releaseTargets(catalog).any { it.id == target.id })
            }
        }
    }
}
