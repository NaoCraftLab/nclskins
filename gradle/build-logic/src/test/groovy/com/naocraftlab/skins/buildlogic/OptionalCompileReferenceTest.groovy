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
        assertEquals(catalog.targets*.id, CatalogTools.releaseTargets(catalog, '1.3.3')*.id)
        assertEquals(14, CatalogTools.releaseTargets(catalog, '1.3.3')*.id.toSet().size())
        ['1.3.3-beta.1', '1.3.4', null].each { version ->
            assertTrue(CatalogTools.releaseTargets(catalog, version).contains(target))
            assertTrue(CatalogTools.nativeUpdateEndpoint(target, version))
        }
        List inventory = ['1.3.2', '1.3.3'].collect { [version: it, targetIds: [target.id], url: "https://example.org/${it}"] }
        inventory.add([version: '1.3.4', targetIds: ['fabric-26.4'], url: 'https://example.org/next'])
        assertEquals(['1.3.2', '1.3.3'], UpdateCatalogSite.catalog(catalog, inventory).targets[target.id].versions)
        assertEquals('1.3.3', UpdateCatalogSite.nativeCatalog(catalog, inventory, target.id).promos['26.4-latest'])
        assertTrue(CatalogTools.optionalDependencyDevelopmentRuntimeEnabled(catalog, target, 'yet_another_config_lib_v3'))
        assertNull(CatalogTools.optionalDependencyPredicate(catalog, target, 'yet_another_config_lib_v3', '1.3.3'))
        assertEquals('maven.modrinth:bTTf2DEw:EEE7nXWy',
                CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc').coordinate)
        assertTrue(CatalogTools.releaseTargets(catalog).contains(target))
        ['fancymenu', 'waveycapes', 'yet_another_config_lib_v3'].each { mod ->
            assertEquals(mod == 'waveycapes' ? 'neoforge-26.3' : target.id, CatalogTools.optionalCompileTargetId(catalog, target, mod))
        }
        CatalogTools.validate(repository, catalog)
    }

    @Test
    void developmentCoverageCannotSilentlyDropMatchingClientLibraries() {
        Map catalog = CatalogTools.loadCatalog(repository)
        CatalogTools.validate(repository, catalog)
        Map yacl = catalog.optionalDependencies.yet_another_config_lib_v3
        assertEquals(catalog.targets*.id as Set, yacl.runtimeTargets as Set)
        ['fabric-26.4', 'neoforge-26.4', 'forge-1.20.1'].each { id ->
            assertTrue(yacl.runtimeTargets.remove(id))
            assertThrows(IllegalArgumentException) { CatalogTools.validate(repository, catalog) }
            yacl.runtimeTargets.add(id)
        }
        yacl.runtimeTargets.add('neoforge-26.4')
        assertThrows(IllegalArgumentException) { CatalogTools.validate(repository, catalog) }
        yacl.runtimeTargets.remove('neoforge-26.4')
        CatalogTools.validate(repository, catalog)
        catalog.optionalDependencies.sqlite_jdbc.developmentVersions['neoforge-26.4'] = null
        assertThrows(IllegalArgumentException) { CatalogTools.validate(repository, catalog) }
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
        target.compileOnlyOptionalReferences.fancymenu = 'fabric-26.3'
        catalog.optionalDependencies.fancymenu.versions.remove(target.id)
        catalog.optionalDependencies.fancymenu.apiVersions.remove(target.id)
        target.minecraft.putAll(compileVersion: '26.4-pre-3', runtimeVersion: '26.4-pre.3',
                    minimumRuntimeVersion: '26.4-pre.3', predicate: '>=26.4-pre.3')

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
        [promote: 'must not be release eligible', sameTarget: 'invalid fancymenu compile reference donor',
         otherLine: 'invalid fancymenu compile reference donor', otherLoader: 'invalid waveycapes compile reference donor',
         knownExactPin: 'ambiguous or incompatible fancymenu', claimedRuntime: 'cannot have runtime artifacts',
         removeReference: 'WaveyCapes must pin'].each { mutation, expected ->
            Map catalog = CatalogTools.loadCatalog(repository)
            Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
            target.releaseEligible = false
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
                case 'removeReference': target.compileOnlyOptionalReferences.remove('waveycapes'); break
            }
            def error = assertThrows(IllegalArgumentException, { CatalogTools.validate(repository, catalog) }, mutation)
            assertTrue(error.message.contains(expected), error.message)
            if (mutation == 'promote') {
                assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog) }
            }
        }
    }
}
