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
        assertFalse(CatalogTools.releaseTargets(catalog, '1.4.0-beta.5').contains(target))
        Map listing = AssembleReleaseTask.publicationTarget(catalog, target, [version: version, channel: 'beta'], [:], [:])
        assertEquals('beta', listing.channel)
        assertEquals(['26.4'], listing.gameVersions)
        assertEquals(['bTTf2DEw'], listing.dependencies.modrinth*.projectId)
        assertEquals(['sqlite-jdbc'], listing.dependencies.curseforge*.slug)
        assertTrue(listing.releaseNotes.contains('has not been verified'))
        assertTrue(MetadataRenderer.neoforge(catalog, target, version).contains('native/neoforge-26.4.json'))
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
        assertThrows(IllegalArgumentException) {
            AssembleReleaseTask.publicationTarget(catalog,target,release + [version:'1.3.3'],[:],[:])
        }
        assertFalse(MetadataRenderer.neoforge(catalog,target,'1.3.3').contains('updateJSONURL='))
        catalog.optionalDependencies.fancymenu.versions['neoforge-26.3'] = 'other'
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog,'1.3.2') }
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
        [ { it.tagObject = '0'*40 }, { it.tagCommit = '1'*40 }, { it.existingRelease.id++ },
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
         serverState:state,platforms:catalog.mod.platforms,components:components,preservedGithub:preserved,buildPlugin:false,
         pluginReplacement:null,buildTargetIds:[StandaloneBackfill.TARGET]]
    }
}
