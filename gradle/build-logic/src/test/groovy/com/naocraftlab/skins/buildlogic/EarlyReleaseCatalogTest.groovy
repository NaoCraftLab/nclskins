package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class EarlyReleaseCatalogTest {
    private final File repository = new File('../..').canonicalFile

    @Test
    void explicitEarlyTargetRetainsIsolatedReferencesAndJoinsEveryStableSiblingOnce() {
        Map catalog = earlyCatalog()
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        List<Map> expectedRelease = catalog.targets.findAll { it.id != 'neoforge-26.4' }
        List<Map> siblings = expectedRelease.findAll { it.id != target.id }

        assertEquals('3.9.11+26.4-fabric', CatalogTools.optionalDependencyVersion(
                catalog, target, 'yet_another_config_lib_v3'))
        assertEquals('1.19.7', target.loomVersion)

        assertEquals(expectedRelease*.id, CatalogTools.releaseTargets(catalog)*.id)
        assertEquals(13, CatalogTools.releaseTargets(catalog)*.id.toSet().size())
        assertEquals(siblings, CatalogTools.releaseTargets(catalog).findAll { it.id != target.id })
        assertEquals('fabric-26.3', CatalogTools.optionalCompileTargetId(catalog, target, 'fancymenu'))
        assertEquals('fabric-26.3', CatalogTools.optionalCompileTargetId(catalog, target, 'waveycapes'))
        assertEquals('ox900qeK', CatalogTools.cpmArtifact(catalog, target, false).versionId)
        assertEquals('ox900qeK', CatalogTools.cpmArtifact(catalog, target, true).versionId)
        assertEquals('*', CatalogTools.optionalDependencyPredicate(catalog, target, 'cpm'))
        assertEquals([], catalog.optionalDependencies.fancymenu.runtimeArtifacts[target.id])
        assertTrue(catalog.optionalDependencies.fancymenu.runtimeUnavailableTargets.contains(target.id))
    }

    @Test
    void earlyScopeRejectsInvalidMarkersBoundsAndRuntimeDonors() {
        ['missingStage', 'unknownStage', 'stableStage', 'snapshot', 'upperBound', 'exactLock',
         'runtimeAlias', 'donor', 'runtimeDonor', 'waveyRuntimePin', 'ineligible'].each { mutation ->
            Map catalog = earlyCatalog()
            Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
            switch (mutation) {
                case 'missingStage': target.remove('releaseStage'); break
                case 'unknownStage': target.releaseStage = 'earlly'; break
                case 'stableStage': CatalogTools.selectTarget(catalog, 'fabric-26.3').releaseStage = 'early'; break
                case 'snapshot': target.minecraft.compileVersion = '26.4-snapshot-10'; break
                case 'upperBound': target.minecraft.predicate += ' <26.4'; break
                case 'exactLock': target.minecraft.predicate = '=26.4-pre.3'; break
                case 'runtimeAlias': target.minecraft.runtimeVersion = '26.4'; break
                case 'donor': target.compileOnlyOptionalReferences.waveycapes = 'fabric-26.2'; break
                case 'runtimeDonor': catalog.optionalDependencies.fancymenu.runtimeArtifacts[target.id] =
                        catalog.optionalDependencies.fancymenu.runtimeArtifacts['fabric-26.3']; break
                case 'waveyRuntimePin': catalog.optionalDependencies.waveycapes.artifacts[target.id] =
                        catalog.optionalDependencies.waveycapes.artifacts['fabric-26.3']; break
                case 'ineligible': target.releaseEligible = false; break
            }
            if (mutation in ['runtimeDonor', 'waveyRuntimePin']) {
                assertThrows(IllegalArgumentException, { CatalogTools.releaseTargets(catalog) }, mutation)
            } else {
                String excluded = mutation == 'stableStage' ? 'fabric-26.3' : target.id
                assertFalse(CatalogTools.releaseTargets(catalog)*.id.contains(excluded), mutation)
            }
        }
    }

    @Test
    void compileOnlyCpmCannotOverlapRuntimeOrTurnAnotherTargetIntoAnEarlyRelease() {
        Map catalog = earlyCatalog()
        Map early = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map stable = CatalogTools.selectTarget(catalog, 'fabric-26.3')
        Map cpm = catalog.optionalDependencies.cpm
        Map reference = cpm.artifacts[early.id]
        cpm.compileOnlyArtifacts = [(early.id): reference]
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog) }
        cpm.compileOnlyArtifacts.remove(early.id)
        cpm.versions.remove(stable.id)
        cpm.artifacts.remove(stable.id)
        cpm.compileOnlyArtifacts[stable.id] = reference
        assertFalse(CatalogTools.releaseTargets(catalog)*.id.contains(stable.id))
        assertThrows(IllegalArgumentException) { CatalogTools.cpmArtifact(catalog, stable, false) }
    }

    @Test
    void historicalBetaExcludesUnverifiedCpmWithoutRemovingRuntimeSibling() {
        Map catalog = earlyCatalog()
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
    void earlyPublicationAndNativeUpdatesUseTheirDistinctExplicitBaselineIds() {
        Map catalog = earlyCatalog()
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map publication = AssembleReleaseTask.publicationTarget(catalog, target,
                [version: '1.3.2', channel: 'release'], [:], [:])

        assertEquals(['26.4-pre-3'], publication.gameVersions)
        assertEquals('early', publication.releaseStage)
        assertEquals('26.4-pre.3', publication.runtimeVersion)
        assertTrue(PublicationSupport.validPublicationGameVersions(publication))
        ['stage', 'runtime', 'final', 'sibling', 'extra'].each { mutation ->
            Map changed = CatalogTools.materialize(publication) as Map
            switch (mutation) {
                case 'stage': changed.remove('releaseStage'); break
                case 'runtime': changed.runtimeVersion = '26.4'; break
                case 'final': changed.gameVersions = ['26.4']; break
                case 'sibling': changed.id = 'fabric-26.3'; break
                case 'extra': changed.gameVersions += '26.4'; break
            }
            assertFalse(PublicationSupport.validPublicationGameVersions(changed), mutation)
        }
        assertEquals('26.4', publication.minecraftVersion)
        assertEquals('nclskins-1.3.2+26.4-fabric.jar', AssembleReleaseTask.artifactName(target, '1.3.2'))
        assertEquals(['26.4-pre.3'], UpdateCatalogSite.nativeRuntimeVersions(target))
    }

    @Test
    void patchListsOnlyFinalFabricOnBothPlatforms() {
        ['1.3.3', '1.4.0-beta.5'].each { verifyFinalFabric(it) }
    }

    private void verifyFinalFabric(String version) {
        Map catalog = earlyCatalog()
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
        assertEquals('26.4-pre-3', CatalogTools.minecraftCompileVersion(target))
    }

    private Map earlyCatalog() {
        Map catalog = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        target.releaseStage = 'early'
        target.releaseEligible = true
        target.minecraft.compileVersion = '26.4-pre-3'
        target.minecraft.runtimeVersion = '26.4-pre.3'
        target.minecraft.minimumRuntimeVersion = '26.4-pre.3'
        target.minecraft.predicate = '>=26.4-pre.3'
        catalog
    }
}
