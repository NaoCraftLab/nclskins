package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class EarlyReleaseCatalogTest {
    private final File repository = new File('../..').canonicalFile

    @Test
    void stableTargetRetainsIsolatedReferencesAndJoinsEverySiblingOnce() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        List<Map> expectedRelease = catalog.targets.findAll { it.releaseEligible }
        List<Map> siblings = expectedRelease.findAll { it.id != target.id }

        assertEquals('3.9.12+26.4-fabric', CatalogTools.optionalDependencyVersion(
                catalog, target, 'yet_another_config_lib_v3'))

        assertEquals(expectedRelease*.id, CatalogTools.releaseTargets(catalog)*.id)
        assertEquals(expectedRelease.size(), CatalogTools.releaseTargets(catalog)*.id.toSet().size())
        assertEquals(siblings, CatalogTools.releaseTargets(catalog).findAll { it.id != target.id })
        assertEquals('fabric-26.4', CatalogTools.optionalCompileTargetId(catalog, target, 'fancymenu'))
        assertEquals('fabric-26.3', CatalogTools.optionalCompileTargetId(catalog, target, 'waveycapes'))
        assertEquals('ox900qeK', CatalogTools.cpmArtifact(catalog, target, false).versionId)
        assertEquals('ox900qeK', CatalogTools.cpmArtifact(catalog, target, true).versionId)
        assertEquals('*', CatalogTools.optionalDependencyPredicate(catalog, target, 'cpm'))
        assertEquals([], catalog.optionalDependencies.fancymenu.runtimeArtifacts[target.id])
        assertTrue(catalog.optionalDependencies.fancymenu.runtimeUnavailableTargets.contains(target.id))
    }

    @Test
    void publicationRejectsExperimentalMarkersAndRuntimeDonors() {
        ['earlyStage', 'unknownStage', 'stableStage', 'snapshot',
         'runtimeAlias', 'donor', 'runtimeDonor', 'waveyRuntimePin'].each { mutation ->
            Map catalog = CatalogTools.loadCatalog(repository)
            Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
            switch (mutation) {
                case 'earlyStage': target.releaseStage = 'early'; break
                case 'unknownStage': target.releaseStage = 'earlly'; break
                case 'stableStage': CatalogTools.selectTarget(catalog, 'fabric-26.3').releaseStage = 'early'; break
                case 'snapshot': target.minecraft.compileVersion = '26.4-snapshot-10'; break
                case 'runtimeAlias': target.minecraft.runtimeVersion = '26.4'; break
                case 'donor': target.compileOnlyOptionalReferences.waveycapes = 'fabric-26.2'; break
                case 'runtimeDonor': catalog.optionalDependencies.fancymenu.runtimeArtifacts[target.id] =
                        ['maven.modrinth:Wq5SjeWM:vfSqvnY7']; break
                case 'waveyRuntimePin': catalog.optionalDependencies.waveycapes.artifacts[target.id] =
                        catalog.optionalDependencies.waveycapes.artifacts['fabric-26.3']; break
            }
            assertThrows(IllegalArgumentException, { CatalogTools.releaseTargets(catalog) }, mutation)
        }
    }

    @Test
    void compileOnlyCpmCannotOverlapRuntimeOrEnterPublication() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map cpm = catalog.optionalDependencies.cpm
        cpm.compileOnlyArtifacts = [(target.id): cpm.artifacts[target.id]]
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog) }
        assertThrows(IllegalArgumentException) { CatalogTools.cpmArtifact(catalog, target, false) }
        cpm.versions.remove(target.id)
        cpm.artifacts.remove(target.id)
        assertThrows(IllegalArgumentException) { CatalogTools.cpmArtifact(catalog, target, false) }
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog) }
    }

    @Test
    void historicalBetaExcludesUnverifiedCpmWithoutRemovingRuntimeSibling() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map release = [version: '1.4.0-beta.4', channel: 'beta']
        Map early = AssembleReleaseTask.publicationTarget(catalog,
                CatalogTools.selectTarget(catalog, 'fabric-26.4'), release, [:], [:]).dependencies
        Map stable = AssembleReleaseTask.publicationTarget(catalog,
                CatalogTools.selectTarget(catalog, 'fabric-26.3'), release, [:], [:]).dependencies
        assertTrue(stable.modrinth.any { it.projectId == 'h1E7sQNL' && it.type == 'optional' })
        assertTrue(stable.curseforge.any { it.projectId == 440597 && it.type == 'optional' })
        assertEquals(stable.modrinth.findAll { it.projectId != 'h1E7sQNL' }, early.modrinth)
        assertEquals(stable.curseforge.findAll { it.projectId != 440597 }, early.curseforge)
    }

    @Test
    void historicalBaselineCannotEnterNewPublicationOrUpdateProjection() {
        Map catalog = earlyCatalog()
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog) }
        ['1.3.2', '1.3.3', '1.4.0-beta.4', '1.4.0-beta.5', '1.4.0-beta.6', '1.4.0'].each { version ->
            assertThrows(IllegalArgumentException) {
                AssembleReleaseTask.publicationTarget(catalog, target, [version: version, channel: 'release'], [:], [:])
            }
        }
        assertThrows(IllegalArgumentException) { UpdateCatalogSite.nativeRuntimeVersions(target) }
        assertEquals('nclskins-1.3.2+26.4-fabric.jar', AssembleReleaseTask.artifactName(target, '1.3.2'))
    }

    @Test
    void patchListsOnlyFinalFabricOnBothPlatforms() {
        ['1.3.3', '1.4.0-beta.5', '1.4.0-beta.6'].each { verifyFinalFabric(it) }
    }

    private void verifyFinalFabric(String version) {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map item = AssembleReleaseTask.publicationTarget(catalog, target,
                [version: version, channel: version.contains('beta') ? 'beta' : 'release'], [:], [:])
        Map manifest = [platforms: catalog.mod.platforms, releaseNotes: [text: 'Fix']]
        assertEquals(['26.4'], PublicationSupport.modrinthMetadata(manifest, item).game_versions)
        assertEquals(['26.4', 'Fabric', 'Client', 'Server', 'Java 25'],
                PublicationSupport.curseForgeMetadata(manifest, item).gameVersionNames)
        assertFalse(item.containsKey('releaseStage') || item.containsKey('runtimeVersion'))
        assertTrue(PublicationSupport.validPublicationGameVersions(item))
        assertFalse(PublicationSupport.validPublicationGameVersions(item + [gameVersions: ['26.4', '26.4-rc-2']]))
        assertFalse(PublicationSupport.validPublicationGameVersions(item + [releaseStage: 'early',
                runtimeVersion: '26.4-pre.3', gameVersions: ['26.4-pre-3']]))
        assertEquals('26.4', CatalogTools.minecraftCompileVersion(target))
        assertEquals(['26.4', '26.4.1'], UpdateCatalogSite.nativeRuntimeVersions(target))
    }

    @Test
    void sourceRecoveryReadsOnlyOriginalEarlyIdentities() {
        Map catalog = earlyCatalog()
        Map commits = ['1.3.2': StandaloneBackfill.COMMIT,
                       '1.3.3': 'bc343d175485e4523c398de27ffd174c69e8d664',
                       '1.4.0-beta.4': '8689f49076371d3fab418f1fc5f3f80fd4069dfa',
                       '1.4.0-beta.5': '8c758108266069acdb6d9a644afa985c88adc226']
        commits.each { String version, String commit ->
            Map original = CatalogTools.materialize(catalog) as Map
            if (version in ['1.3.2', '1.4.0-beta.4']) {
                original.targets.removeAll { it.id == 'neoforge-26.4' }
            } else {
                Map neo = CatalogTools.selectTarget(original, 'neoforge-26.4')
                neo.compileOnlyOptionalReferences = [fancymenu: 'neoforge-26.3', waveycapes: 'neoforge-26.3',
                                                     yet_another_config_lib_v3: 'neoforge-26.3']
                Map changed = CatalogTools.materialize(original) as Map
                changed.optionalDependencies.cpm.versions[neo.id] = 'otherPin'
                assertThrows(IllegalArgumentException) {
                    MaterializeHistoricalReleaseSourcesTask.historicalProductionNames(changed, version, commit)
                }
            }
            List names = MaterializeHistoricalReleaseSourcesTask.historicalProductionNames(original, version, commit)
            assertEquals(original.targets.collect { it.artifact.file.replace('{modVersion}', version) }, names)
            Map withFamily = CatalogTools.materialize(original) as Map
            CatalogTools.selectTarget(withFamily, 'fabric-26.4').compatibility = [minecraftVersions: ['26.4']]
            assertThrows(IllegalArgumentException) {
                MaterializeHistoricalReleaseSourcesTask.historicalProductionNames(withFamily, version, commit)
            }
            assertThrows(IllegalArgumentException) {
                MaterializeHistoricalReleaseSourcesTask.historicalProductionNames(original, version, 'a' * 40)
            }
            assertThrows(IllegalArgumentException) {
                MaterializeHistoricalReleaseSourcesTask.historicalProductionNames(original, '1.4.0', commit)
            }
            CatalogTools.selectTarget(original, 'fabric-26.4').minecraft.compileVersion = '26.4-rc-2'
            assertThrows(IllegalArgumentException) {
                MaterializeHistoricalReleaseSourcesTask.historicalProductionNames(original, version, commit)
            }
        }
    }

    private Map earlyCatalog() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        target.releaseStage = 'early'
        target.remove('compatibility')
        target.loader.version = '0.20.1'
        target.loader.predicate = '>=0.20.1'
        target.compileOnlyOptionalReferences.fancymenu = 'fabric-26.3'
        catalog.optionalDependencies.fancymenu.versions.remove(target.id)
        catalog.optionalDependencies.fancymenu.apiVersions.remove(target.id)
        target.releaseEligible = true
        target.minecraft.compileVersion = '26.4-pre-3'
        target.minecraft.runtimeVersion = '26.4-pre.3'
        target.minecraft.minimumRuntimeVersion = '26.4-pre.3'
        target.minecraft.predicate = '>=26.4-pre.3'
        catalog
    }
}
