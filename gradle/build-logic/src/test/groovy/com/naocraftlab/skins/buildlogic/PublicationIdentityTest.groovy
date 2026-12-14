package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import static org.junit.jupiter.api.Assertions.*

class PublicationIdentityTest {
    @TempDir File root

    static Map joint() {
        Map plan = StableFamilyReleaseTest.modPlan('1.4.0-beta.6', 'beta')
        Map catalog = CatalogTools.loadCatalog(new File('../..').canonicalFile)
        String version = '1.4.0.1-beta.6'
        plan.serverState += [schemaVersion: 2, requestedVersion: plan.version, modVersion: plan.version,
                pluginVersion: version, reason: 'joint', componentKind: 'joint', publish: true,
                activeVersion: plan.version, protocolIds: catalog.serverPlugin.protocols, matrixId: catalog.serverPlugin.matrixId]
        List games = AssembleReleaseTask.serverPluginGameVersions(catalog)
        plan.components << [id: 'server-plugin', kind: 'server-plugin', name: version + '+universal', versionNumber: version,
                build: true, preserve: false, channel: 'beta', minecraftVersion: games.first(), gameVersions: games,
                platforms: catalog.serverPlugin.platforms, environment: 'server', javaRelease: 17,
                javaReleases: AssembleReleaseTask.serverPluginJavaReleases(catalog),
                loaders: AssembleReleaseTask.serverPluginLoaders(catalog.serverPlugin.compatibility),
                asset: ReleasePlan.placeholder('nclskins-plugin-' + version + '.jar', 'server-plugin', null),
                sourcesAsset: ReleasePlan.placeholder('nclskins-plugin-' + version + '-sources.jar', 'server-plugin-sources', null)]
        plan.buildPlugin = true
        plan
    }

    static void rejectChanges(Map plan, File file) {
        file.text = CatalogTools.json(ReleasePlan.seal(plan))
        assertEquals(plan.version, ReleasePlan.load(file).version)
        [ { p -> p.components.removeAll { it.id == 'server-plugin' }; p.buildPlugin = false },
          { p -> p.release.channel = 'release'; p.release.prerelease = false; p.components*.channel = 'release' },
          { p -> p.release.prerelease = false },
          { p -> p.components.last().versionNumber = '1.4.0.2-beta.6' },
          { p -> p.components.last().channel = 'release' },
          { p -> p.components.last().asset.file = 'renamed.jar' },
          { p -> p.serverState.publish = false } ].each { change ->
            Map altered = CatalogTools.materialize(plan) as Map
            change(altered)
            altered.digest = CatalogTools.sha256(CatalogTools.json(altered).getBytes('UTF-8'))
            file.text = CatalogTools.json(altered)
            assertThrows(IllegalStateException) { ReleasePlan.load(file) }
            altered.remove('digest')
            assertThrows(IllegalStateException) { ReleasePlan.seal(altered) }
        }
    }

    @Test void jointCannotLoseItsPluginOrChangeChannel() {
        rejectChanges(joint(), new File(root, 'plan.json'))
    }

    @Test void consistentButFalseChannelIsNotAuthority() {
        Map plan = StableFamilyReleaseTest.modPlan('1.4.0-beta.6', 'release')
        assertThrows(IllegalStateException) { ReleasePlan.seal(plan) }
    }

    @Test void jointManifestCannotOmitPair() {
        Map plan = joint()
        assertThrows(IllegalStateException) {
            PublicationSupport.validateServerPlugin([version: plan.version,
                    serverPlugin: plan.serverState + [publish: false, publications: [:]]], [:])
        }
    }

    private static Map remote(String version, String file, String channel) {
        [modrinth: [[name: version + '+universal', version_number: version, version_type: channel,
                     files: [[primary: true, filename: file]]]],
         curseforge: [[displayName: version + '+universal', fileName: file, releaseType: channel]]]
    }

    @Test void preservedBuildOneKeepsActualAssetAndBothMarketplaceCoordinates() {
        ['1.4.0': '1.4.0.1', '1.4.0-beta.6': '1.4.0.1-beta.6'].each { base, full ->
            String file = 'nclskins-plugin-' + base + '.jar'
            Map component = [id: 'server-plugin', versionNumber: base, asset: [file: file],
                             channel: base.contains('-') ? 'beta' : 'release']
            [base, full].each { version ->
                Map copy = new LinkedHashMap(component)
                PlanReleaseTask.adoptPreservedPluginCoordinate(copy, remote(version, file, component.channel))
                assertEquals(version, copy.versionNumber)
                assertEquals(file, copy.asset.file)
            }
            Map conflict = remote(full, file, component.channel)
            conflict.curseforge.first().displayName = base + '+universal'
            assertThrows(IllegalStateException) { PlanReleaseTask.adoptPreservedPluginCoordinate(component, conflict) }
            Map duplicate = remote(full, file, component.channel)
            duplicate.modrinth *= 2
            assertThrows(IllegalStateException) { PlanReleaseTask.adoptPreservedPluginCoordinate(component, duplicate) }
        }
    }

    @Test void laterBuildCannotAdoptLegacyFile() {
        String file = 'nclskins-plugin-1.4.0.jar'
        Map component = [id: 'server-plugin', versionNumber: '1.4.0', asset: [file: file], channel: 'release']
        assertThrows(IllegalStateException) {
            PlanReleaseTask.adoptPreservedPluginCoordinate(component, remote('1.4.0.2', file, 'release'))
        }
    }

    @Test void historicalUnnumberedPairIsPreservedButCannotAuthorizeNewBuild() {
        Map plan = joint()
        plan.mode = 'backfill'
        plan.buildPlugin = false
        plan.serverState = [schemaVersion: 1, sealed: true, sourceCommit: plan.sourceCommit,
                currentVersion: plan.version, activeVersion: plan.version, publish: false, reason: 'unchanged',
                currentFingerprint: 'a' * 64, activeFingerprint: 'a' * 64, protocolIds: ['fixture'], matrixId: 'fixture']
        Map plugin = plan.components.last()
        plugin.asset.file = 'nclskins-plugin-' + plan.version + '.jar'
        plugin.sourcesAsset.file = 'nclskins-plugin-' + plan.version + '-sources.jar'
        plugin.build = false
        plugin.preserve = true
        File file = new File(root, 'legacy.json')
        [plan.version, '1.4.0.1-beta.6'].each { version ->
            plugin.versionNumber = version
            plugin.name = version + '+universal'
            file.text = CatalogTools.json(ReleasePlan.seal(plan))
            assertEquals(version, ReleasePlan.load(file).components.last().versionNumber)
            PublicationSupport.validateServerPlugin([version: plan.version, channel: 'beta', preservedTargetIds: ['server-plugin'],
                    serverPlugin: plan.serverState + [publish: true, publications: [:], publication: plugin,
                            artifact: plugin.asset, sourcesArtifact: plugin.sourcesAsset]],
                    [(plugin.asset.file): plugin.asset, (plugin.sourcesAsset.file): plugin.sourcesAsset])
        }
        plugin.preserve = false
        plan.buildPlugin = plugin.build = true
        assertThrows(IllegalStateException) { ReleasePlan.seal(plan) }
    }

    @Test void wrongChannelIsNotAnotherPreservedCoordinate() {
        String file = 'nclskins-plugin-1.4.0.jar'
        Map component = [id: 'server-plugin', versionNumber: '1.4.0', asset: [file: file], channel: 'release']
        Map conflict = remote('1.4.0.1', file, 'release')
        conflict.curseforge.first().releaseType = 'beta'
        assertThrows(IllegalStateException) { PlanReleaseTask.adoptPreservedPluginCoordinate(component, conflict) }
    }

    @Test void schemaDowngradeCannotHideSelectedJoint() {
        Map plan = joint()
        plan.serverState.schemaVersion = 1
        plan.serverState.publish = false
        plan.buildPlugin = false
        plan.components.removeLast()
        assertThrows(IllegalStateException) { ReleasePlan.seal(plan) }
    }
}
