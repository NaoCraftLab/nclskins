package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import static org.junit.jupiter.api.Assertions.*

class StandaloneBackfillTest {
    private final File root = new File('../..').canonicalFile
    @TempDir File temp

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
        assertThrows(IllegalArgumentException) {
            AssembleReleaseTask.publicationTarget(catalog,target,release + [version:'1.3.3'],[:],[:])
        }
        assertFalse(MetadataRenderer.neoforge(catalog,target,'1.3.3').contains('updateJSONURL='))
        catalog.optionalDependencies.fancymenu.versions['neoforge-26.3'] = 'other'
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog,'1.3.2') }
        assertTrue(CatalogTools.historicalTargets(catalog).contains(target))
    }

    @Test void sealAndReadbackRejectAnyWideningOfHistoricalWriteSet() {
        Map plan = approvedPlan()
        File file = new File(temp,'plan.json'); file.text = CatalogTools.json(ReleasePlan.seal(plan))
        assertEquals([StandaloneBackfill.TARGET], ReleasePlan.load(file).buildTargetIds)
        [ { it.tagObject = '0'*40 }, { it.tagCommit = '1'*40 }, { it.existingRelease.id++ },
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
        Map target = CatalogTools.selectTarget(catalog,StandaloneBackfill.TARGET)
        components.add(AssembleReleaseTask.publicationTarget(catalog,target,[version:version,channel:'release'],
                [file:StandaloneBackfill.FILE],[file:StandaloneBackfill.FILE.replace('.jar','-sources.jar')]) +
                [build:true,preserve:false,states:[modrinth:[action:'upload'],curseforge:[action:'upload']]])
        [schemaVersion:1,version:version,mode:'backfill',tagObject:StandaloneBackfill.TAG,tagCommit:StandaloneBackfill.COMMIT,
         sourceCommit:'a'*40, existingRelease:[id:466518979,body:'## Mod Changelog\n\n'+body+'\n',name:'NCL Skins 1.3.2',prerelease:false],
         serverState:state,platforms:catalog.mod.platforms,components:components,preservedGithub:preserved,buildPlugin:false,
         pluginReplacement:null,buildTargetIds:[StandaloneBackfill.TARGET]]
    }
}
