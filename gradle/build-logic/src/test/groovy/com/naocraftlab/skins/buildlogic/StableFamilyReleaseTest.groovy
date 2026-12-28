package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class StableFamilyReleaseTest {
    private final Map catalog = CatalogTools.loadCatalog(new File('../..').canonicalFile)

    @Test
    void futureReleasesSelectEveryEligibleTargetExactlyOnce() {
        List expected = catalog.targets.findAll { it.releaseEligible }*.id
        assertTrue(expected.containsAll(['fabric-26.4', 'neoforge-26.4']))
        ['1.3.4', '1.4.0-beta.6', '1.4.0'].each { version ->
            assertEquals(expected, CatalogTools.releaseTargets(catalog, version)*.id, version)
            assertTrue(CatalogTools.nativeUpdateEndpoint(CatalogTools.selectTarget(catalog, 'neoforge-26.4'), version))
        }
    }

    @Test
    void deepFreezeReleasesTargetBothFinalGames() {
        Map fabric = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        ['fabric', 'neoforge'].each { loader ->
            Map family = CatalogTools.selectTarget(catalog, loader + '-26.4')
            List games = ['26.4', '26.4.1']
            assertEquals(games, AssembleReleaseTask.publicationGameVersions(family, '1.3.5'))
            assertEquals(games, UpdateCatalogSite.nativeRuntimeVersions(family))
            assertEquals(games, CatalogTools.targetRuntimeSpecs(family)*.minecraftVersion)
            assertEquals(3, IdeaRunConfigurations.orderedConfigurationNames(catalog).count {
                it.startsWith("26.4.1:${loader}:")
            })
        }
        assertEquals('26.4', CatalogTools.minecraftCompileVersion(fabric))
        assertEquals('>=26.4', fabric.minecraft.predicate)
        assertFalse(fabric.development.containsKey('runMinecraftVersion'))
        Map manifest = [platforms: catalog.mod.platforms, releaseNotes: [text: 'Fixture']]
        List<Map> components = modPlan('1.3.5').components.findAll { it.minecraftVersion == '26.4' }
        assertEquals(['fabric-26.4', 'neoforge-26.4'], components*.id)
        components.each { component ->
            assertEquals(['26.4', '26.4.1'], PublicationSupport.modrinthMetadata(manifest, component).game_versions)
            assertEquals(['26.4', '26.4.1'],
                    PublicationSupport.curseForgeMetadata(manifest, component).gameVersionNames.take(2))
        }
    }

    @Test
    void historicalDeepFreezeReleasesRetainTheirOriginalMinecraftTags() {
        ['1.3.2', '1.3.3', '1.3.4', '1.4.0-beta.4', '1.4.0-beta.5', '1.4.0-beta.6'].each { version ->
            List<Map> components = modPlan(version, version.contains('-beta.') ? 'beta' : 'release')
                    .components.findAll { it.minecraftVersion == '26.4' }
            assertEquals(['fabric-26.4', 'neoforge-26.4'], components*.id)
            components.each { component ->
                assertEquals(['26.4'], component.gameVersions, version)
                Map manifest = [platforms: catalog.mod.platforms, releaseNotes: [text: 'Fixture']]
                assertEquals(['26.4'], PublicationSupport.modrinthMetadata(manifest, component).game_versions)
                assertFalse(PublicationSupport.curseForgeMetadata(manifest, component).gameVersionNames.contains('26.4.1'))
            }
        }
    }

    @Test
    void betaPlanRejectsRehashedRosterAndListingSubstitutions(@org.junit.jupiter.api.io.TempDir File temp) {
        Map plan = modPlan('1.4.0-beta.6', 'beta')
        File file = new File(temp, 'plan.json')
        file.text = CatalogTools.json(ReleasePlan.seal(plan))
        assertEquals(plan.buildTargetIds, ReleasePlan.load(file).buildTargetIds)
        [ { p -> p.components.remove(0); p.buildTargetIds.remove(0) },
          { p -> p.components.add(p.components.first()); p.buildTargetIds.add(p.buildTargetIds.first()) },
          { p -> p.components.first().gameVersions += '1.20.2-rc-1' },
          { p -> p.components.first().gameVersions += '1.20.2' },
          { p -> p.components.first().asset.file = 'other.jar' },
          { p -> p.components.last().dependencies.modrinth.clear() },
          { p -> p.components.last().releaseNotes = StandaloneBackfill.DISCLOSURE },
          { p -> p.components.last().historicalFabricListing = true },
          { p -> p.buildTargetIds.remove(0) } ].each { mutate ->
            Map changed = CatalogTools.materialize(plan) as Map
            mutate(changed)
            assertThrows(IllegalStateException) { ReleasePlan.seal(changed) }
            changed.digest = CatalogTools.sha256(CatalogTools.json(changed).getBytes('UTF-8'))
            file.text = CatalogTools.json(changed)
            assertThrows(IllegalStateException) { ReleasePlan.load(file) }
        }
    }

    static Map modPlan(String version, String channel = 'release') {
        Map source = CatalogTools.loadCatalog(new File('../..').canonicalFile)
        Map release = [version: version, channel: channel, prerelease: channel != 'release', notes: 'Fixture']
        List components = CatalogTools.releaseTargets(source, version).collect { target ->
            AssembleReleaseTask.publicationTarget(source, target, release,
                    ReleasePlan.placeholder(AssembleReleaseTask.artifactName(target, version), 'mod', target.id),
                    ReleasePlan.placeholder(AssembleReleaseTask.sourceArtifactName(target, version), 'mod-sources', target.id)) +
                    [build: true, preserve: false]
        }
        String commit = 'a' * 40
        Map selection = ServerPluginVersion.select(version, version, '1.2.0.1')
        [schemaVersion: 2, version: version, requestedVersion: version, componentKind: 'mod-only',
         mode: 'tag', sourceCommit: commit, tagCommit: commit,
         serverState: selection + [schemaVersion: 2, sealed: true, activeVersion: '1.2.0',
                                   reason: 'mod-only', publish: false], platforms: source.mod.platforms,
         release: release, components: components, buildTargetIds: components*.id, buildPlugin: false]
    }

    @Test
    void rejectsEarlyTargetEvenWithFormerExplicitStage() {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        target.releaseStage = 'early'
        target.minecraft.putAll(compileVersion: '26.4-pre-3', runtimeVersion: '26.4-pre.3',
                minimumRuntimeVersion: '26.4-pre.3', predicate: '>=26.4-pre.3')
        assertThrows(IllegalArgumentException) { CatalogTools.releaseTargets(catalog, '1.4.0') }
        assertThrows(IllegalArgumentException) { UpdateCatalogSite.nativeRuntimeVersions(target) }
        assertFalse(CatalogTools.nativeUpdateEndpoint(target, '1.4.0'))
    }

    @Test
    void nativeEndpointDoesNotAcceptExperimentalAliases() {
        Map target = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
        target.compatibility = [minecraftVersions: ['26.4', '26.4.1-rc-1']]
        assertThrows(IllegalArgumentException) { CatalogTools.nativeUpdateEndpoint(target, '1.4.0') }
        assertThrows(IllegalArgumentException) { UpdateCatalogSite.files(catalog, []) }
        assertThrows(IllegalArgumentException) { AssembleReleaseTask.publicationGameVersions(target, '1.4.0') }
    }

    @Test
    void bothPayloadsRejectEarlyVersionsEvenIfProviderStillListsThem() {
        Map manifest = [platforms: catalog.mod.platforms, releaseNotes: [text: 'Fixture']]
        Map item = modPlan('1.4.0-beta.6', 'beta').components.find { it.id == 'fabric-26.4' }
        Map changed = item + [gameVersions: ['26.4', '26.4.1-rc-1']]
        assertThrows(IllegalStateException) { PublicationSupport.modrinthMetadata(manifest, changed) }
        assertThrows(IllegalStateException) { PublicationSupport.curseForgeMetadata(manifest, changed) }
    }

    @Test
    void serverVersionsComeFromPublicBackendsOnly() {
        assertEquals(catalog.serverPlugin.compatibility.keySet() as Set,
                AssembleReleaseTask.serverPluginGameVersions(catalog) as Set)
    }
}
