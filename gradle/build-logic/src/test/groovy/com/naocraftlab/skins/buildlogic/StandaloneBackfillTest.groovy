package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import static org.junit.jupiter.api.Assertions.*

class StandaloneBackfillTest {
    private final File root = new File('../..').canonicalFile
    @TempDir File temp

    @Test void approvedCpmReleaseUsesSharedNotesAndOnlyExactOptionalRelations() {
        Map catalog = CatalogTools.loadCatalog(root)
        Map target = CatalogTools.selectTarget(catalog, StandaloneBackfill.TARGET)
        Map release = [version: '1.3.3', channel: 'release']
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
        Map catalog = CatalogTools.loadCatalog(root)
        Map target = CatalogTools.selectTarget(catalog, StandaloneBackfill.TARGET)
        String version = '1.3.3'
        new File(temp, AssembleReleaseTask.artifactName(target, version)).createNewFile()
        AssembleReleaseTask.validateExistingAssetSet(temp, catalog, version)
        assertEquals([AssembleReleaseTask.sourceArtifactName(target, version)] as Set,
                AssembleReleaseTask.expectedHistoricalSourceNames(temp, catalog, version))
        assertEquals(catalog.targets*.id, ReleaseSelection.selectFromPaths(root, catalog, [], false, [], version).targetIds)
        assertEquals(catalog.targets*.id, ReleaseSelection.selectFromPaths(root, catalog,
                ['targets/1.20.1/forge/build.gradle'], true, [], version).targetIds)
        assertFalse(ReleaseSelection.selectFromPaths(root, catalog, [], false, [], '1.3.2').targetIds.contains(target.id))
        ['1.4.0-beta.6', '1.3.4', null].each { other ->
            assertTrue(ReleaseSelection.selectFromPaths(root, catalog, [], false, [], other).targetIds.contains(target.id))
        }
    }

    @Test void sealedCpmReleaseRejectsChangedRelationsNotesAndVersion() {
        Map catalog = CatalogTools.loadCatalog(root)
        String version = '1.3.3'
        Map release = [version: version, channel: 'release', prerelease: false, notes: 'CPM startup fix']
        List components = CatalogTools.releaseTargets(catalog, version).collect { target ->
            AssembleReleaseTask.publicationTarget(catalog, target, release,
                    ReleasePlan.placeholder(AssembleReleaseTask.artifactName(target, version), 'mod', target.id),
                    ReleasePlan.placeholder(AssembleReleaseTask.sourceArtifactName(target, version), 'mod-sources', target.id)) +
                    [build: true, preserve: false]
        }
        String commit = 'a' * 40
        Map plan = [schemaVersion: 1, version: version, mode: 'tag', sourceCommit: commit, tagCommit: commit,
                    serverState: [schemaVersion: 1, sealed: true, currentVersion: version,
                                  sourceCommit: commit, activeVersion: '1.2.0'],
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
        String metadata = MetadataRenderer.neoforge(catalog, target, '1.3.3')
        assertTrue(metadata.contains('modId="cpm"\ntype="optional"'))
        ['fancymenu', 'waveycapes', 'yet_another_config_lib_v3'].each { id ->
            assertFalse(metadata.contains('modId="' + id + '"'), id)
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
        Map plan = approvedPlan()
        File file = new File(temp,'plan.json'); file.text = CatalogTools.json(ReleasePlan.seal(plan))
        assertEquals([StandaloneBackfill.TARGET], ReleasePlan.load(file).buildTargetIds)
        [ { it.release.notes += '!' }, { it.components.last().historicalFabricListing = true },
          { it.tagObject = '0'*40 }, { it.tagCommit = '1'*40 }, { it.existingRelease.id++ },
          { it.existingRelease.body += ' ' }, { it.existingRelease.name += '!' },
          { it.pluginReplacement = [file:'plugin.jar'] }, { it.buildPlugin = true },
          { it.buildTargetIds += 'fabric-26.3' }, { it.components.first().build = true },
          { it.components.first().preserve = false }, { it.components.first().states.curseforge.action = 'upload' },
          { it.components.last().states.modrinth.action = 'update-metadata' },
          { it.components.first().states.modrinth.remoteId = 'changed' }, { it.preservedGithub.first().id++ },
          { it.components.first().sourcesAsset.sha256 = '0'*64 }, { it.components.remove(0) } ].each { mutation ->
            Map changed = CatalogTools.materialize(plan) as Map; mutation(changed)
            assertThrows(IllegalStateException) { ReleasePlan.seal(changed) }
        }
    }

    private Map approvedPlan() {
        Map catalog = CatalogTools.loadCatalog(root)
        String version = StandaloneBackfill.VERSION
        String body = new File(root,'CHANGELOG.md').text.split('(?m)^## 1\\.3\\.2\\s*$')[1].split('(?m)^## ')[0].trim()
        Map state = [schemaVersion:2, sealed:true, currentVersion:version, requestedVersion:version,
                componentKind:'mod-only',reason:'mod-only',publish:false,modVersion:version,pluginVersion:'1.2.0.2',
                activeVersion:'1.2.0',sourceCommit:StandaloneBackfill.COMMIT]
        List preserved = []; List components = []
        StandaloneBackfill.historicalAssets().each { id, row ->
            preserved.add([id:row.github,file:row.file,sha256:row.sha256])
            components.add([id:id, asset:[file:row.file,sha256:row.sha256],sourcesAsset:[file:row.file.replace('.jar','-sources.jar'),sha256:row.sourceSha256],
                    build:false,preserve:true,states:[modrinth:[action:'skip',remoteId:row.modrinth],curseforge:[action:'upload-source',remoteId:row.curseforge]]])
        }
        components.find { it.id == 'fabric-26.4' }.historicalFabricListing = true
        Map target = CatalogTools.selectTarget(catalog,StandaloneBackfill.TARGET)
        components.add(AssembleReleaseTask.publicationTarget(catalog,target,[version:version,channel:'release'],
                [file:StandaloneBackfill.FILE],[file:StandaloneBackfill.FILE.replace('.jar','-sources.jar')]) +
                [build:true,preserve:false,states:[modrinth:[action:'upload'],curseforge:[action:'upload']]])
        [schemaVersion:1,version:version,mode:'backfill',tagObject:StandaloneBackfill.TAG,tagCommit:StandaloneBackfill.COMMIT,
         sourceCommit:'a'*40, existingRelease:[id:466518979,body:'## Mod Changelog\n\n'+body+'\n',name:'NCL Skins 1.3.2',prerelease:false],
         release:[version:version,channel:'release',prerelease:false,notes:body+'\n'],
         serverState:state,platforms:catalog.mod.platforms,components:components,preservedGithub:preserved,buildPlugin:false,
         pluginReplacement:null,buildTargetIds:[StandaloneBackfill.TARGET]]
    }
}
