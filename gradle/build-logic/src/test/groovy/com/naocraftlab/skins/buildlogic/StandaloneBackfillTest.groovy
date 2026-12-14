package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import static org.junit.jupiter.api.Assertions.*

class StandaloneBackfillTest {
    private final File root = new File('../..').canonicalFile
    @TempDir File temp

    @Test void betaBackfillAdmitsOnlyTheExactPublishedBetaAndStandaloneTarget() {
        Map catalog = CatalogTools.loadCatalog(root)
        Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
        String version = '1.4.0-beta.4'
        assertTrue(CatalogTools.releaseTargets(catalog, version).contains(target))
        assertTrue(CatalogTools.releaseTargets(catalog, '1.4.0-beta.6').contains(target))
        assertFalse(StandaloneBackfill.supports('1.4.0-beta.6'))
        Map listing = AssembleReleaseTask.publicationTarget(catalog, target, [version: version, channel: 'beta'], [:], [:])
        assertEquals('beta', listing.channel)
        assertEquals(['26.4'], listing.gameVersions)
        assertEquals(['bTTf2DEw'], listing.dependencies.modrinth*.projectId)
        assertEquals(['sqlite-jdbc'], listing.dependencies.curseforge*.slug)
        assertTrue(listing.releaseNotes.contains('has not been verified'))
        assertTrue(MetadataRenderer.neoforge(catalog, target, version).contains('native/neoforge-26.4.json'))
    }

    @Test void approvedCpmReleaseUsesSharedNotesAndOnlyExactOptionalRelations() {
        ['1.3.3', '1.4.0-beta.5'].each { verifyCpmRelations(it) }
    }

    private void verifyCpmRelations(String version) {
        Map catalog = CatalogTools.loadCatalog(root)
        Map target = CatalogTools.selectTarget(catalog, StandaloneBackfill.TARGET)
        Map release = [version: version, channel: version.contains('beta') ? 'beta' : 'release']
        Map manifest = [releaseNotes: [text: 'CPM startup fix'], platforms: catalog.mod.platforms]
        Map candidate = AssembleReleaseTask.publicationTarget(catalog, target, release, [:], [:])
        Map view = PublishPlatformsTask.manifestForTarget(manifest, candidate)
        Map mr = PublicationSupport.modrinthMetadata(view, candidate)
        Map cf = PublicationSupport.curseForgeMetadata(view, candidate)
        assertEquals([[project_id: 'bTTf2DEw', dependency_type: 'optional'],
                      [project_id: 'h1E7sQNL', dependency_type: 'optional']], mr.dependencies.toSorted { it.project_id })
        assertEquals([[slug: 'custom-player-models', projectID: 439870, type: 'optionalDependency'],
                      [slug: 'sqlite-jdbc', projectID: 560832, type: 'optionalDependency']], cf.relations.projects.sort { it.slug })
        [mr, cf, PublicationSupport.curseForgeSourcesMetadata(view, candidate, '123')].each {
            assertEquals('CPM startup fix', it.changelog)
        }
        assertEquals(['upload', 'upload'], ReleasePlan.classify(candidate,
                [modrinth: [], curseforge: []], false).states.values()*.action)
    }

    @Test void releaseRejectsConsistentButUnapprovedCpmPin() {
        Map catalog = CatalogTools.loadCatalog(root)
        String id = StandaloneBackfill.TARGET
        catalog.optionalDependencies.cpm.versions[id] = 'otherPin'
        catalog.optionalDependencies.cpm.artifacts[id].versionId = 'otherPin'
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog, '1.3.3') }
    }

    @Test void releaseSelectionAndAssetRecoveryUseExactVersion() {
        ['1.3.3', '1.4.0-beta.5'].each { verifySelectionAndAssets(it) }
    }

    private void verifySelectionAndAssets(String version) {
        Map catalog = CatalogTools.loadCatalog(root)
        Map target = CatalogTools.selectTarget(catalog, StandaloneBackfill.TARGET)
        File assets = new File(temp, version)
        assertTrue(assets.mkdir())
        new File(assets, AssembleReleaseTask.artifactName(target, version)).createNewFile()
        AssembleReleaseTask.validateExistingAssetSet(assets, catalog, version)
        assertEquals([AssembleReleaseTask.sourceArtifactName(target, version)] as Set,
                AssembleReleaseTask.expectedHistoricalSourceNames(assets, catalog, version))
        assertEquals(catalog.targets*.id, ReleaseSelection.selectFromPaths(root, catalog, [], false, [], version).targetIds)
        assertEquals(catalog.targets*.id, ReleaseSelection.selectFromPaths(root, catalog,
                ['targets/1.20.1/forge/build.gradle'], true, [], version).targetIds)
        ['1.3.2', '1.4.0-beta.4'].each { historical ->
            assertFalse(ReleaseSelection.selectFromPaths(root, catalog, [], false, [], historical).targetIds.contains(target.id))
        }
        ['1.4.0-beta.6', '1.3.4', null].each { other ->
            assertTrue(ReleaseSelection.selectFromPaths(root, catalog, [], false, [], other).targetIds.contains(target.id))
        }
    }

    @Test void historicalCpmSourcesAcceptOnlyPinnedPrePromotionDonors() {
        Map catalog = CatalogTools.loadCatalog(root)
        Map fabric = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        fabric.remove('compatibility')
        fabric.releaseStage = 'early'
        fabric.minecraft = [version: '26.4', epoch: '26.4', compileVersion: '26.4-pre-3',
                            predicate: '>=26.4-pre.3', runtimeVersion: '26.4-pre.3', minimumRuntimeVersion: '26.4-pre.3']
        fabric.compileOnlyOptionalReferences = [fancymenu: 'fabric-26.3', waveycapes: 'fabric-26.3']
        Map neo = CatalogTools.selectTarget(catalog, StandaloneBackfill.TARGET)
        neo.compileOnlyOptionalReferences = [fancymenu: 'neoforge-26.3', waveycapes: 'neoforge-26.3',
                                             yet_another_config_lib_v3: 'neoforge-26.3']
        ['1.3.3': 'bc343d175485e4523c398de27ffd174c69e8d664',
         '1.4.0-beta.5': '8c758108266069acdb6d9a644afa985c88adc226'].each { version, commit ->
            Map historical = CatalogTools.materialize(catalog) as Map
            assertEquals(historical.targets.findAll { it.releaseEligible }.collect {
                AssembleReleaseTask.artifactName(it, version)
            }, MaterializeHistoricalReleaseSourcesTask.historicalProductionNames(historical, version, commit))
            Map changedPin = CatalogTools.materialize(historical) as Map
            changedPin.optionalDependencies.fancymenu.versions['neoforge-26.3'] = 'another'
            assertThrows(IllegalArgumentException) {
                MaterializeHistoricalReleaseSourcesTask.historicalProductionNames(changedPin, version, commit)
            }
            CatalogTools.selectTarget(historical, neo.id).compileOnlyOptionalReferences.waveycapes = 'neoforge-26.2'
            assertThrows(IllegalArgumentException) {
                MaterializeHistoricalReleaseSourcesTask.historicalProductionNames(historical, version, commit)
            }
        }
    }

    @Test void sealedCpmReleaseRejectsChangedRelationsNotesAndVersion() {
        ['1.3.3', '1.4.0-beta.5'].each { verifySealedCpmRelease(it) }
    }

    private void verifySealedCpmRelease(String version) {
        Map catalog = CatalogTools.loadCatalog(root)
        Map release = [version: version, channel: version.contains('beta') ? 'beta' : 'release',
                       prerelease: version.contains('beta'), notes: 'CPM startup fix']
        List components = CatalogTools.releaseTargets(catalog, version).collect { target ->
            AssembleReleaseTask.publicationTarget(catalog, target, release,
                    ReleasePlan.placeholder(AssembleReleaseTask.artifactName(target, version), 'mod', target.id),
                    ReleasePlan.placeholder(AssembleReleaseTask.sourceArtifactName(target, version), 'mod-sources', target.id)) +
                    [build: true, preserve: false]
        }
        String commit = 'a' * 40
        Map plan = [schemaVersion: 2, version: version, requestedVersion: version, componentKind: 'mod-only',
                    mode: 'tag', sourceCommit: commit, tagCommit: commit,
                    serverState: [schemaVersion: 2, sealed: true, currentVersion: version, requestedVersion: version,
                                  functionalVersion: '1.2.0', activeVersion: '1.2.0', modVersion: version,
                                  pluginVersion: '1.2.0.3', componentKind: 'mod-only', reason: 'mod-only', publish: false],
                    platforms: catalog.mod.platforms, release: release, components: components, buildTargetIds: components*.id, buildPlugin: false]
        File file = new File(temp, 'cpm-plan.json')
        file.text = CatalogTools.json(ReleasePlan.seal(plan))
        assertEquals(catalog.targets*.id, ReleasePlan.load(file).buildTargetIds)
        [ { p, t -> t.dependencies.modrinth.removeAll { it.projectId == 'h1E7sQNL' } },
          { p, t -> t.dependencies.curseforge.find { it.projectId == 439870 }.type = 'required' },
          { p, t -> t.dependencies.curseforge << [projectId: 1, slug: 'fancymenu', type: 'optional'] },
          { p, t -> p.components.find { it.id == 'fabric-26.4' }.gameVersions = ['26.4-pre-3'] },
          { p, t -> p.components.find { it.id == 'fabric-26.4' }.releaseStage = 'early' },
          { p, t -> t.releaseNotes = StandaloneBackfill.DISCLOSURE },
          { p, t -> p.buildTargetIds.remove(t.id) },
          { p, t -> p.components.remove(t); p.buildTargetIds.remove(t.id) },
          { p, t -> p.version = p.serverState.currentVersion = '1.3.4' } ].each { mutate ->
            Map changed = CatalogTools.materialize(plan) as Map
            mutate(changed, changed.components.find { it.id == StandaloneBackfill.TARGET })
            assertThrows(IllegalStateException) { ReleasePlan.seal(changed) }
            changed.digest = CatalogTools.sha256(CatalogTools.json(changed).getBytes('UTF-8'))
            file.text = CatalogTools.json(changed)
            assertThrows(IllegalStateException) { ReleasePlan.load(file) }
        }
    }

    @Test void nativeCpmReleaseDoesNotDeclareCompileOnlyDonors() {
        Map catalog = CatalogTools.loadCatalog(root)
        Map target = CatalogTools.selectTarget(catalog, StandaloneBackfill.TARGET)
        ['1.3.3', '1.4.0-beta.5'].each { version ->
            String metadata = MetadataRenderer.neoforge(catalog, target, version)
            assertTrue(metadata.contains('modId="cpm"\ntype="optional"'))
            assertTrue(metadata.contains('updateJSONURL='))
            ['fancymenu', 'waveycapes', 'yet_another_config_lib_v3'].each { id ->
                assertFalse(metadata.contains('modId="' + id + '"'), id)
            }
        }
        assertTrue(MetadataRenderer.neoforge(catalog, target, '1.3.2').contains('modId="fancymenu"'))
    }

    @Test void disclosureAndRelationsReachOnlyApprovedListing() {
        Map catalog = CatalogTools.loadCatalog(root)
        Map target = CatalogTools.selectTarget(catalog, StandaloneBackfill.TARGET)
        Map manifest = [releaseNotes: [text: 'Shared changelog'], platforms: catalog.mod.platforms]
        Map release = [version: '1.3.2', channel: 'release']
        Map candidate = AssembleReleaseTask.publicationTarget(catalog, target, release, [:], [:])
        Map view = PublishPlatformsTask.manifestForTarget(manifest, candidate)
        Map mr = PublicationSupport.modrinthMetadata(view, candidate)
        Map cf = PublicationSupport.curseForgeMetadata(view, candidate)
        assertEquals(['bTTf2DEw'], mr.dependencies*.project_id)
        assertEquals(['sqlite-jdbc'], cf.relations.projects*.slug)
        assertEquals(cf.changelog, mr.changelog)
        assertEquals(cf.changelog, PublicationSupport.curseForgeSourcesMetadata(view,candidate,'123').changelog)
        assertTrue(['CPM','FancyMenu','WaveyCapes','YACL','has not been verified'].every { mr.changelog.contains(it) })
        assertEquals('Shared changelog',manifest.releaseNotes.text)
        Map next = AssembleReleaseTask.publicationTarget(catalog, target, release + [version: '1.3.4'], [:], [:])
        assertFalse(next.containsKey('releaseNotes'))
        assertTrue(next.dependencies.modrinth*.projectId.contains('h1E7sQNL'))
        assertTrue(MetadataRenderer.neoforge(catalog,target,'1.3.2').contains('updateJSONURL='))
        assertTrue(MetadataRenderer.neoforge(catalog,target,'1.3.4').contains('updateJSONURL='))
        catalog.optionalDependencies.fancymenu.versions['neoforge-26.3'] = 'other'
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog,'1.3.2') }
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog,'1.3.3') }
        assertTrue(CatalogTools.historicalTargets(catalog).contains(target))
    }

    @Test void sealAndReadbackRejectAnyWideningOfHistoricalWriteSet() {
        [false, true].each { boolean beta -> verifyWriteSet(approvedPlan(beta)) }
    }

    private void verifyWriteSet(Map plan) {
        File file = new File(temp,'plan.json'); file.text = CatalogTools.json(ReleasePlan.seal(plan))
        assertEquals([StandaloneBackfill.TARGET], ReleasePlan.load(file).buildTargetIds)
        Map outputs = ReleaseProcess.ciOutputs(ReleasePlan.load(file), 'b' * 40, false)
        assertEquals('{"include":[{"id":"neoforge-26.4"}]}', outputs.matrix)
        assertEquals('{"include":[]}', ReleaseProcess.ciOutputs(ReleasePlan.load(file), 'b' * 40, true).matrix)
        [ { it.release.notes += '!' }, { it.components.last().historicalFabricListing = true },
          { it.components.find { c -> c.id == 'fabric-26.4' }.remove('historicalFabricListing') },
          { it.tagObject = '0'*40 }, { it.tagCommit = '1'*40 }, { it.existingRelease.id++ },
          { it.existingRelease.body += ' ' }, { it.existingRelease.name += '!' },
          { it.existingRelease.prerelease = !it.existingRelease.prerelease }, { it.sourceBranch = 'other' },
          { it.pluginReplacement = [file:'plugin.jar'] }, { it.buildPlugin = true },
          { it.buildTargetIds += 'fabric-26.3' }, { it.components.first().build = true },
          { it.components.first().preserve = false }, { it.components.first().states.curseforge.action = 'upload' },
          { it.components.last().states.modrinth.action = 'update-metadata' },
          { it.components.first().states.modrinth.remoteId = 'changed' }, { it.preservedGithub.first().id++ },
          { it.components.first().sourcesAsset.sha256 = '0'*64 }, { it.components.remove(0) } ].each { mutation ->
            Map changed = CatalogTools.materialize(plan) as Map; mutation(changed)
            assertThrows(IllegalStateException) { ReleasePlan.seal(changed) }
        }
        if (plan.version == '1.4.0-beta.4') {
            Map changed = CatalogTools.materialize(plan) as Map
            changed.components.first().states.curseforge.action = 'upload-source'
            assertThrows(IllegalStateException) { ReleasePlan.seal(changed) }
        }
    }

    private Map approvedPlan(boolean beta) {
        Map catalog = CatalogTools.loadCatalog(root)
        String version = beta ? '1.4.0-beta.4' : '1.3.2'
        String body = new File(root,'CHANGELOG.md').text.split('(?m)^## 1\\.3\\.2\\s*$')[1].split('(?m)^## ')[0].trim()
        Map state = [schemaVersion:2, sealed:true, currentVersion:version, requestedVersion:version, functionalVersion:'1.2.0',
                componentKind:'mod-only',reason:'mod-only',publish:false,modVersion:version,pluginVersion:'1.2.0.2',
                activeVersion:'1.2.0']
        List preserved = []; List components = []
        StandaloneBackfill.historicalAssets(version).each { id, row ->
            preserved.add([id:row.github,file:row.file,sha256:row.sha256])
            components.add([id:id, asset:[file:row.file,sha256:row.sha256],sourcesAsset:[file:row.file.replace('.jar','-sources.jar'),sha256:row.sourceSha256],
                    build:false,preserve:true,states:[modrinth:[action:'skip',remoteId:row.modrinth],
                                                    curseforge:[action:beta ? 'skip' : 'upload-source',remoteId:row.curseforge]]])
        }
        components.find { it.id == 'fabric-26.4' }.historicalFabricListing = true
        Map target = CatalogTools.selectTarget(catalog,StandaloneBackfill.TARGET)
        String file = "nclskins-${version}+26.4-neoforge.jar".toString()
        components.add(AssembleReleaseTask.publicationTarget(catalog,target,[version:version,channel:beta ? 'beta' : 'release'],
                [file:file],[file:file.replace('.jar','-sources.jar')]) +
                [build:true,preserve:false,states:[modrinth:[action:'upload'],curseforge:[action:'upload']]])
        [schemaVersion:2,version:version,requestedVersion:version,componentKind:'mod-only',sourceBranch:beta ? 'release/1.4.0' : 'main',
         mode:'backfill',tagObject:beta ? '61096c49c109d486a40218aa445a0c29adc1efac' : StandaloneBackfill.TAG,
         tagCommit:beta ? '8689f49076371d3fab418f1fc5f3f80fd4069dfa' : StandaloneBackfill.COMMIT,
         sourceCommit:'a'*40, existingRelease:[id:beta ? 466914300 : 466518979,body:'## Mod Changelog\n\n'+body+'\n',
                                             name:"NCL Skins ${version}".toString(),prerelease:beta],
         release:[version:version,channel:beta ? 'beta' : 'release',prerelease:beta,notes:body+'\n'],
         serverState:state,platforms:catalog.mod.platforms,components:components,preservedGithub:preserved,buildPlugin:false,
         pluginReplacement:null,buildTargetIds:[StandaloneBackfill.TARGET]]
    }
}
