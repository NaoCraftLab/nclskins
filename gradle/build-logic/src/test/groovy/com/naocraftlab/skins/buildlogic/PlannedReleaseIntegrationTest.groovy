package com.naocraftlab.skins.buildlogic


import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import static org.junit.jupiter.api.Assertions.*

final class PlannedReleaseIntegrationTest {
    private final File repository = new File('../..').canonicalFile

    @Test
    void planRecoverAssembleAndRecheckNeoForgeOnlyWithoutHistoricalBuilds() {
        verifyPlan(false)
    }

    @Test
    void taggedAncestorStateSurvivesAssemblyAndResumeButOtherStateSourceIsRejected() {
        verifyPlan(false, false, true)
    }

    @Test
    void freshProductionBaselineMustMatchPinnedState() {
        verifyPlan(false, false, false, 'asset')
    }

    @Test
    void freshSourcesBaselineMustMatchPinnedState() {
        verifyPlan(false, false, false, 'sourcesAsset')
    }

    @Test
    void componentReceiptRemainsBoundToExactPlanWhenBaselineMatches() {
        verifyPlan(false, false, false, 'planDigest')
    }

    @Test
    void recoveredArchivesKeepOlderBaselineBytesThroughAssemblyAndBundleReadback() {
        verifyPlan(false, false, false, null, true)
    }

    @Test
    void planNewPluginBuildPreservesModsAndReplacesOnlyOldPlugin() {
        verifyPlan(true)
    }

    @Test
    void freshBetaPlansExportsAndAssemblesEveryEligibleComponent() {
        verifyPlan(false, true)
    }

    @Test
    void pluginOnlyPlansFromDescendantThenNextModTagSkipsOldPlugin() {
        verifyPluginOnly(true)
    }

    @Test
    void firstPluginOnlyBuildKeepsHistoricalModReleaseBody() {
        verifyPluginOnly(false)
    }

    private void verifyPluginOnly(boolean hasPreviousPlugin) {
        File fixture = Files.createTempDirectory('plugin-only-release-').toFile()
        try {
            File source = fixtureRepository(new File(fixture, 'source'), false, false)
            String historical = ReleaseSelection.git(source, ['rev-parse', 'HEAD']).trim()
            File mod = new File(source, 'gradle/version.properties')
            File plugin = new File(source, 'gradle/plugin-version.properties')
            File notes = new File(source, 'PLUGIN_CHANGELOG.md')
            mod.text = 'modVersion=1.1.0\n'
            plugin.text = 'pluginVersion=1.0.0\npluginBuild=2\n'
            notes.text = '## 1.0.0.2\n\nFixture Folia notes\n'
            ReleaseSelection.git(source, ['add', 'gradle', 'PLUGIN_CHANGELOG.md'])
            ReleaseSelection.git(source, ['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                                          '-c', 'commit.gpgsign=false', 'commit', '-qm', 'New plugin build'])
            String candidate = ReleaseSelection.git(source, ['rev-parse', 'HEAD']).trim()
            def project = ProjectBuilder.builder().withProjectDir(fixture).build()
            FixturePlatforms platform = project.tasks.create('preflightReleasePlatforms', FixturePlatforms)
            platform.filesDirectory = new File(fixture, 'remote-files')
            platform.filesDirectory.mkdirs()
            platform.replacePlugin = true
            platform.repository = source
            platform.version = '1.0.0'
            platform.recoveredBaseline = '1.0.0'
            FixtureGithub github = project.tasks.create('preflightGithubRelease', FixtureGithub)
            github.platform = platform
            github.commit = historical
            github.hasPreviousPlugin = hasPreviousPlugin
            PlanReleaseTask planner = project.tasks.create('planFixture', PlanReleaseTask)
            planner.repositoryDirectory.set(source)
            planner.releaseTag.set('1.0.0.2')
            File planDirectory = new File(fixture, 'plan')
            File planFile = new File(planDirectory, 'release-plan.json')
            planner.outputDirectory.set(planDirectory)
            planner.planRelease()
            Map plan = ReleasePlan.load(planFile)
            assertEquals('1.0.0.2', plan.version)
            assertEquals(candidate, plan.sourceCommit)
            assertEquals(historical, plan.tagCommit)
            assertEquals([], plan.buildTargetIds)
            assertTrue(plan.buildPlugin)
            assertEquals(['server-plugin'], platform.components*.id)
            assertEquals('Fixture Folia notes', plan.pluginNotes.trim())
            Map originalMods = github.release().assets.findAll { !it.name.startsWith('nclskins-plugin-') }
                    .collectEntries { [(it.name): it] }
            assertFalse(originalMods.isEmpty())
            Map component = plan.components.first()
            assertTrue(component.gameVersions.contains('26.4'))
            assertFalse(component.gameVersions.contains('26.1'))
            assertTrue(component.gameVersions.containsAll(['26.1.1', '26.1.2']))
            platform.unavailableCurseForgeTag = '26.4'
            assertEquals('server-plugin: platform game version or loader is not available',
                    assertThrows(IllegalStateException) {
                        PlanReleaseTask.verifyAvailability(platform, [component], 'fixture', 'fixture')
                    }.message)
            platform.unavailableCurseForgeTag = null
            [component.asset, component.sourcesAsset].each { Map artifact ->
                File destination = new File(source, "server-plugin/build/libs/${artifact.file}")
                FixturePlatforms.writeJar(destination, destination.name, '1.0.0')
            }
            ExportReleaseComponentTask exporter = project.tasks.create('exportPlugin', ExportReleaseComponentTask)
            exporter.repositoryDirectory.set(source)
            exporter.planFile.set(planFile)
            exporter.componentId.set('server-plugin')
            exporter.outputDirectory.set(new File(planDirectory, 'assets'))
            exporter.exportComponent()
            AssemblePlannedReleaseTask assembler = project.tasks.create('bundlePlugin', AssemblePlannedReleaseTask)
            assembler.repositoryDirectory.set(source)
            assembler.planFile.set(planFile)
            assembler.componentDirectory.set(new File(planDirectory, 'assets'))
            File bundles = new File(fixture, 'release')
            assembler.releaseRoot.set(bundles)
            assembler.assemble()
            File bundle = new File(bundles, '1.0.0.2')
            Map manifest = PublicationSupport.loadManifest(bundle)
            assertEquals(0, manifest.targetCount)
            assertEquals(['server-plugin', 'server-plugin-sources'], manifest.assets*.kind)
            github.bundleDirectory.set(bundle)
            github.commit = candidate
            assertThrows(IllegalStateException) { github.publish() }
            assertTrue(github.mutations.isEmpty())
            github.commit = historical
            File preservedJar = new File(platform.filesDirectory, originalMods.keySet().first().toString())
            byte[] preservedBytes = preservedJar.bytes
            preservedJar.text = 'unexpected replacement'
            assertThrows(IllegalStateException) { github.publish() }
            assertTrue(github.mutations.isEmpty())
            preservedJar.bytes = preservedBytes
            github.publish()
            List<String> expectedMutations = hasPreviousPlugin ? ['POST', 'DELETE'] : ['POST']
            assertEquals(expectedMutations, github.mutations)
            assertEquals(originalMods, github.release().assets.findAll { !it.name.startsWith('nclskins-plugin-') }
                    .collectEntries { [(it.name): it] })
            assertEquals('Original release notes', github.body)
            github.publish()
            assertEquals(expectedMutations, github.mutations)

            new File(source, 'CHANGELOG.md').text = '## 1.1.0\n\nFixture next mod notes\n'
            ReleaseSelection.git(source, ['add', 'CHANGELOG.md'])
            ReleaseSelection.git(source, ['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                                          '-c', 'commit.gpgsign=false', 'commit', '-qm', 'Next mod release'])
            ReleaseSelection.git(source, ['tag', '1.1.0'])
            assertEquals(historical, ReleaseSelection.git(source, ['rev-parse', '1.0.0']).trim())
            platform.fresh = true
            github.commit = ReleaseSelection.git(source, ['rev-parse', 'HEAD']).trim()
            planner.releaseTag.set('1.1.0')
            planner.planRelease()
            Map next = ReleasePlan.load(planFile)
            assertFalse(next.buildPlugin)
            assertEquals('1.0.0', next.serverState.activeVersion)
            assertEquals(CatalogTools.releaseTargets(CatalogTools.loadCatalog(source))*.id, next.buildTargetIds)
            assertEquals(next.buildTargetIds, platform.components*.id)
        } finally { fixture.deleteDir() }
    }

    @Test
    void compatibilityBuildPreservesBaselineButNewProtocolKeepsOldFunctionalVersion() {
        File fixture = Files.createTempDirectory(
                new File(System.getenv('TMPDIR') ?: System.getProperty('java.io.tmpdir')).toPath(),
                'plugin-baseline-integration-').toFile()
        try {
            File source = fixtureRepository(new File(fixture, 'source'), false, false)
            new File(source, 'gradle/version.properties').text = 'modVersion=1.1.0-beta.1\n'
            new File(source, 'gradle/plugin-version.properties').text = 'pluginVersion=1.0.0\npluginBuild=2\n'
            Map catalog = CatalogTools.loadCatalog(source)
            catalog.serverPlugin.matrixId = 'fixture-compatibility-update'
            Map state = ServerPluginReleaseState.compute(source, catalog, '1.1.0-beta.1')
            assertTrue(state.publish)
            assertEquals('1.0.0.2', state.pluginVersion)
            assertEquals('1.0.0', state.activeVersion)
            catalog.serverPlugin.protocols = ['fixture-new-protocol']
            Map protocolUpdate = ServerPluginReleaseState.compute(source, catalog, '1.1.0-beta.1')
            assertTrue(protocolUpdate.publish)
            assertEquals('1.0.0.2', protocolUpdate.pluginVersion)
            assertEquals('1.0.0', protocolUpdate.activeVersion)
        } finally { fixture.deleteDir() }
    }

    private void verifyPlan(boolean replacePlugin, boolean fresh = false, boolean ancestor = false,
                            String wrong = null, boolean recoveredOld = false) {
        File fixture = Files.createTempDirectory(
                new File(System.getenv('TMPDIR') ?: System.getProperty('java.io.tmpdir')).toPath(),
                'planned-release-integration-').toFile()
        try {
            File source = fixtureRepository(new File(fixture, 'source'), fresh, replacePlugin)
            String unrelatedCommit = null
            if (ancestor) {
                new File(source, 'fixture-history.txt').text = 'U\n'
                commitFixture(source, 'Intermediate U')
                unrelatedCommit = ReleaseSelection.git(source, ['rev-parse', 'HEAD']).trim()
                new File(source, 'fixture-history.txt').text = 'S\n'
                commitFixture(source, 'Checkout S')
            }
            def project = ProjectBuilder.builder().withProjectDir(fixture).build()
            FixturePlatforms platform = project.tasks.create('preflightReleasePlatforms', FixturePlatforms)
            platform.filesDirectory = new File(fixture, 'remote-files')
            platform.filesDirectory.mkdirs()
            platform.replacePlugin = replacePlugin
            platform.fresh = fresh
            platform.repository = source
            platform.version = CatalogTools.loadVersion(source)
            if (fresh) {
                File pluginVersion = new File(source, 'gradle/plugin-version.properties')
                String originalVersion = pluginVersion.text
                pluginVersion.text = 'pluginVersion=1.0.0\npluginBuild=2\n'
                assertTrue(assertThrows(IllegalStateException) {
                    ServerPluginReleaseState.compute(source, CatalogTools.loadCatalog(source), platform.version)
                }.message.contains('Plugin functional version must match release'))
                pluginVersion.text = originalVersion
            }
            platform.baseline = ServerPluginReleaseState.compute(source, CatalogTools.loadCatalog(source), platform.version).activeVersion
            platform.recoveredBaseline = recoveredOld ? '0.9.0' : platform.baseline
            FixtureGithub github = project.tasks.create('preflightGithubRelease', FixtureGithub)
            github.platform = platform
            github.commit = ReleaseSelection.git(source, ['rev-parse', "refs/tags/${platform.version}^{commit}"]).trim()
            FixturePlanner planner = project.tasks.create('planFixture', FixturePlanner)
            planner.replacePlugin = replacePlugin
            planner.fresh = fresh
            planner.filesDirectory = platform.filesDirectory
            planner.repositoryDirectory.set(source)
            planner.releaseTag.set(platform.version)
            File planDirectory = new File(fixture, 'plan')
            planner.outputDirectory.set(planDirectory)
            planner.planRelease()
            Map plan = ReleasePlan.load(new File(planDirectory, 'release-plan.json'))
            ReleasePlan.requireCheckout(source, plan)
            if (ancestor) {
                assertNotEquals(plan.tagCommit, plan.sourceCommit)
                assertEquals(plan.tagCommit, plan.serverState.sourceCommit)
                assertEquals('1.0.0', plan.serverState.activeVersion)
                assertNotEquals(unrelatedCommit, plan.tagCommit)
                assertNotEquals(unrelatedCommit, plan.sourceCommit)
                ReleaseSelection.git(source, ['merge-base', '--is-ancestor', plan.tagCommit, plan.sourceCommit])
                Map invalid = CatalogTools.materialize(plan) as Map
                invalid.remove('digest')
                invalid.serverState.sourceCommit = unrelatedCommit
                File invalidFile = new File(planDirectory, 'wrong-state-source.json')
                assertThrows(IllegalStateException) { ReleasePlan.seal(invalid) }
                invalid.digest = CatalogTools.sha256(CatalogTools.json(invalid).getBytes('UTF-8'))
                invalidFile.text = CatalogTools.json(invalid)
                println "W2 ancestor T=${plan.tagCommit}, S=${plan.sourceCommit}, U=${unrelatedCommit}; plan=${plan.digest}"
                assertEquals('Invalid release plan server plugin state',
                        assertThrows(IllegalStateException) { ReleasePlan.load(invalidFile) }.message)
                Map wrongSource = new LinkedHashMap(plan) + [sourceCommit: unrelatedCommit]
                assertTrue(assertThrows(IllegalStateException) {
                    ReleasePlan.requireCheckout(source, wrongSource)
                }.message.contains('another source commit or version'))
                assertThrows(IllegalStateException) {
                    ReleasePlan.requireCheckout(source, new LinkedHashMap(plan) + [version: '1.0.1'])
                }
            }
            List expectedIds = CatalogTools.loadCatalog(source).targets.findAll { it.releaseEligible }*.id
            int preservedCount = fresh ? 0 : expectedIds.size() - (replacePlugin ? 1 : 0)
            if (fresh) {
                assertEquals(expectedIds, plan.buildTargetIds)
                Map fabricFinal = plan.components.find { it.id == 'fabric-26.4' }
                assertEquals(['26.4', '26.4.1'], fabricFinal.gameVersions)
                ['26.4', '26.4.1', 'Fabric', 'Java 25'].each { String missing ->
                    platform.unavailableCurseForgeTag = missing
                    assertEquals('fabric-26.4: platform game version or loader is not available',
                            assertThrows(IllegalStateException) {
                                PlanReleaseTask.verifyAvailability(platform, [fabricFinal], 'fixture', 'fixture')
                            }.message, missing)
                }
                platform.unavailableCurseForgeTag = null
                assertTrue(plan.buildPlugin)
                assertTrue(plan.components.every { it.build && !it.preserve && it.channel == 'beta' })
                assertEquals('1.1.0-beta.1', plan.serverState.activeVersion)
                assertEquals('1.1.0.1-beta.1', plan.serverState.pluginVersion)
                PublicationIdentityTest.rejectChanges(plan.findAll { key, value -> key != 'digest' },
                        new File(source, 'substitution.json'))
                assertTrue(plan.preservedGithub.isEmpty())
                assertNull(plan.pluginReplacement)
            } else {
                assertEquals(['neoforge-26.3'], plan.buildTargetIds)
                assertEquals(replacePlugin, plan.buildPlugin)
                assertEquals(preservedCount, plan.components.count { it.preserve })
                assertEquals(preservedCount, plan.preservedGithub.size())
                Map plugin = (plan.components as List<Map>).find { it.id == 'server-plugin' }
                assertEquals("${platform.version}.${replacePlugin ? 2 : 1}".toString(), plugin.versionNumber)
                assertEquals("${platform.version}.${replacePlugin ? 2 : 1}+universal".toString(), plugin.name)
                Map preservedPlugin = (plan.preservedGithub as List<Map>).find {
                    it.assetFile == "nclskins-plugin-${platform.version}.jar"
                }
                if (replacePlugin) {
                    assertNull(preservedPlugin)
                    assertEquals("nclskins-plugin-${platform.version}.1.jar".toString(), plan.pluginReplacement.file)
                } else {
                    assertEquals("nclskins-plugin-${platform.version}.1.jar".toString(), preservedPlugin.file)
                }
            }
            assertTrue(platform.requests.every { it.startsWith('GET ') })
            (plan.components as List<Map>).findAll { it.build }.each { Map component ->
                String componentPath = component.id == 'server-plugin' ? 'server-plugin' :
                        CatalogTools.selectTarget(CatalogTools.loadCatalog(source), component.id.toString()).path
                ['asset', 'sourcesAsset'].each { String key ->
                    File destination = new File(source, "${componentPath}/build/libs/${component[key].file}")
                    FixturePlatforms.writeJar(destination, destination.name,
                            component.id == 'neoforge-26.3' && key == wrong ? '1.9.0' : platform.baseline)
                }
                ExportReleaseComponentTask exporter = project.tasks.create(
                        "export-${component.id}", ExportReleaseComponentTask)
                exporter.repositoryDirectory.set(source)
                exporter.planFile.set(new File(planDirectory, 'release-plan.json'))
                exporter.componentId.set(component.id.toString())
                exporter.outputDirectory.set(new File(planDirectory, 'assets'))
                exporter.exportComponent()
                if (wrong == 'planDigest' && component.id == 'neoforge-26.3') {
                    File receiptFile = new File(planDirectory, 'assets/neoforge-26.3.receipt.json')
                    Map receipt = CatalogTools.materialize(new groovy.json.JsonSlurper().parse(receiptFile)) as Map
                    receipt.planDigest = '0' * 64
                    receiptFile.text = CatalogTools.json(receipt)
                }
            }
            AssemblePlannedReleaseTask assembly = project.tasks.create('assembleFixture', AssemblePlannedReleaseTask)
            assembly.repositoryDirectory.set(source)
            assembly.planFile.set(new File(planDirectory, 'release-plan.json'))
            assembly.componentDirectory.set(new File(planDirectory, 'assets'))
            assembly.releaseRoot.set(new File(fixture, 'release'))
            if (wrong != null) {
                String message = assertThrows(IllegalStateException) { assembly.assemble() }.message
                if (wrong == 'planDigest') assertEquals('Component receipt belongs to another plan or commit', message)
                else {
                    assertTrue(message.contains('requires server plugin 1.9.0, expected active 1.0.0'), message)
                    assertEquals(wrong == 'sourcesAsset', message.contains('-sources.jar'))
                }
                return
            }
            assembly.assemble()
            File bundle = new File(fixture, "release/${platform.version}")
            Map bundleBytes = BuildReceipt.treeContents(bundle)
            Map manifest = PublicationSupport.loadManifest(bundle)
            assertEquals(bundleBytes, BuildReceipt.treeContents(bundle))
            if (recoveredOld) {
                Map preserved = manifest.targets.find { it.preserve }
                assertNotNull(preserved)
                ['asset', 'sourcesAsset'].each { String key ->
                    File file = new File(bundle, 'assets/' + preserved[key].file)
                    AssembleReleaseTask.requireServerPluginBaseline(file, '0.9.0')
                    assertEquals(preserved[key].sha256, ReleaseBundle.sha256(file))
                }
            }
            assertEquals(preservedCount, manifest.preservedTargetIds.size())
            assertEquals(expectedIds, manifest.targets*.id)
            Map inventory = platform.fetchAll(manifest, PublishPlatformsTask.publicationTargets(manifest), 'fixture', 'fixture')
            Map states = platform.classifyPerTarget(PublishPlatformsTask.publicationTargets(manifest), inventory)
            PublishPlatformsTask.requirePreserved(manifest, states)
            ['modrinth', 'curseforge'].each { String name ->
                assertEquals(fresh ? plan.components*.id : replacePlugin ? ['neoforge-26.3', 'server-plugin'] : ['neoforge-26.3'], states[name].findAll { id, state -> state.action == 'upload' }.keySet() as List)
            }
            Map githubPlan = GithubReleaseSupport.plan(manifest, fresh ? [] : github.release().assets as List<Map>) { it.sha256 }
            assertTrue(githubPlan.conflicts.isEmpty())
            assertEquals(preservedCount, githubPlan.actions.count { it.action == 'keep' })
            assertEquals(fresh ? expectedIds.size() + 1 : replacePlugin ? 2 : 1, githubPlan.actions.count { it.action == 'upload' })
            if (fresh) {
                Map fabricFinal = manifest.targets.find { it.id == 'fabric-26.4' }
                assertEquals(['26.4', '26.4.1'], fabricFinal.gameVersions)
                assertEquals(['26.4', '26.4.1'], PublicationSupport.modrinthMetadata(manifest, fabricFinal).game_versions)
                assertEquals(['26.4', '26.4.1', 'Fabric', 'Client', 'Server', 'Java 25'],
                        PublicationSupport.curseForgeMetadata(manifest, fabricFinal).gameVersionNames)
                assertTrue(manifest.prerelease)
                assertEquals('beta', manifest.channel)
                assertEquals((expectedIds.size() + 1) * 2, manifest.assets.size())
                assertEquals('nclskins-plugin-1.1.0.1-beta.1.jar', manifest.serverPlugin.artifact.file)
                assertEquals('1.1.0-beta.1', manifest.serverPlugin.activeVersion)
                PublishPlatformsTask.publicationTargets(manifest).each { Map target ->
                    Map targetManifest = PublishPlatformsTask.manifestForTarget(manifest, target)
                    assertEquals('beta', PublicationSupport.modrinthMetadata(targetManifest, target).version_type)
                    assertEquals('beta', target.channel)
                }
                assertTrue(githubPlan.actions.every { !it.file?.endsWith('-sources.jar') })
            }
            if (replacePlugin) {
                String originalBody = github.body
                assertEquals('Fixture plugin notes', manifest.serverPlugin.publication.releaseNotes.toString().trim())
                github.bundleDirectory.set(bundle)
                github.publish()
                assertEquals(['POST', 'POST', 'DELETE'], github.mutations)
                github.publish()
                assertEquals(['POST', 'POST', 'DELETE'], github.mutations)
                assertEquals(originalBody, github.body)
                assertFalse(github.release().assets.any { it.name == plan.pluginReplacement.file })
            }
            assembly.assemble()
            assertEquals(manifest, PublicationSupport.loadManifest(bundle))
            manifest.assets.each { Map asset ->
                assertEquals(asset.sha256, ReleaseBundle.sha256(new File(bundle, 'assets/' + asset.file)))
            }
            File tamper = new File(bundle, 'assets/' + manifest.targets.first().asset.file)
            Files.writeString(tamper.toPath(), 'tampered')
            assertThrows(IllegalStateException) { PublicationSupport.loadManifest(bundle) }
        } finally { fixture.deleteDir() }
    }

    private static void commitFixture(File source, String message) {
        ReleaseSelection.git(source, ['add', 'fixture-history.txt'])
        ReleaseSelection.git(source, ['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                                      '-c', 'commit.gpgsign=false', 'commit', '-qm', message])
    }

    private File fixtureRepository(File source, boolean fresh, boolean replacePlugin) {
        source.mkdirs()
        ReleaseSelection.git(repository, ['ls-files', '--cached', '--others', '--exclude-standard']).readLines().unique().each { String path ->
            File original = new File(repository, path)
            if (original.isFile()) {
                File destination = new File(source, path)
                destination.parentFile.mkdirs()
                Files.copy(original.toPath(), destination.toPath())
            }
        }
        String version = fresh ? '1.1.0-beta.1' : '1.0.0'
        String pluginVersion = ServerPluginVersion.parse("pluginVersion=${version}\npluginBuild=${replacePlugin ? 2 : 1}\n")
        new File(source, 'gradle/version.properties').text = "modVersion=${version}\n"
        new File(source, 'gradle/plugin-version.properties').text = "pluginVersion=${version}\npluginBuild=${replacePlugin ? 2 : 1}\n"
        new File(source, 'CHANGELOG.md').text = "## ${version}\n\nFixture mod notes\n"
        new File(source, 'PLUGIN_CHANGELOG.md').text = "## ${pluginVersion}\n\nFixture plugin notes\n"
        ReleaseSelection.git(source, ['init', '-q'])
        ReleaseSelection.git(source, ['add', '.'])
        ReleaseSelection.git(source, ['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                                      '-c', 'commit.gpgsign=false', 'commit', '-qm', 'Release fixture'])
        ReleaseSelection.git(source, ['tag', version])
        source
    }

    abstract static class FixturePlanner extends PlanReleaseTask {
        File filesDirectory
        boolean replacePlugin
        boolean fresh
        @Override Map pluginState(File repository, Map catalog, String version) {
            Map state = super.pluginState(repository, catalog, version)
            if (!fresh) state.pluginVersion = replacePlugin ? "${version}.2".toString() : version
            state
        }
        @Override String pluginReleaseNotes(File repository, Map state) {
            fresh ? super.pluginReleaseNotes(repository, state) : 'Fixture plugin notes\n'
        }

        @Override File download(String url, File destination, Map hashes) {
            File source = new File(filesDirectory, url.substring(url.lastIndexOf('/') + 1))
            assertEquals(hashes.sha512, ReleaseBundle.sha512(source))
            Files.copy(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            destination
        }
    }

    abstract static class FixturePlatforms extends PublishPlatformsTask {
        File filesDirectory
        String version
        boolean replacePlugin
        String baseline
        String recoveredBaseline
        boolean fresh
        File repository
        List<Map> components = []
        List<String> requests = []
        String unavailableCurseForgeTag
        private static final List<String> FINAL_GAMES = ['1.20.1', '1.21.1', '1.21.11',
                '26.1', '26.1.1', '26.1.2', '26.2', '26.3', '26.4', '26.4.1']

        @Override String requireSecret(String name) { 'fixture-secret' }

        @Override Map<String, Map<String, List<Map>>> fetchAll(Map manifest, List<Map> targets, String token, String key) {
            components = targets
            Map result = [modrinth: [:], curseforge: [:]]
            targets.eachWithIndex { Map original, int index ->
                Map target = CatalogTools.materialize(original) as Map
                if (replacePlugin && target.id == 'server-plugin') {
                    target.versionNumber = "${version}.1".toString()
                    target.name = "${version}.1+universal".toString()
                    target.asset.file = "nclskins-plugin-${version}.jar".toString()
                    target.sourcesAsset.file = "nclskins-plugin-${version}-sources.jar".toString()
                    target.gameVersions = target.gameVersions.findAll { it != '26.3' }
                }
                if (fresh || target.id == 'neoforge-26.3') {
                    result.modrinth[target.id] = []
                    result.curseforge[target.id] = []
                    return
                }
                ['asset', 'sourcesAsset'].each { String field ->
                    Map expected = target[field] as Map
                    File file = new File(filesDirectory, expected.file.toString())
                    if (!file.exists()) writeJar(file, file.name, recoveredBaseline)
                    target[field] = AssembleReleaseTask.assetMetadata(file, expected.kind.toString(), expected.target?.toString())
                }
                if (target.id == 'server-plugin' && target.versionNumber == version) {
                    target.versionNumber = "${target.versionNumber}.1"
                    target.name = "${target.versionNumber}+universal"
                }
                Map mr = PublicationSupport.modrinthMetadata(manifestForTarget(manifest, target), target)
                mr.id = "mr-${index}"
                mr.files = [[filename: target.asset.file, primary: true, file_type: null,
                             hashes: [sha1: target.asset.sha1, sha512: target.asset.sha512], url: "fixture/${target.asset.file}".toString()],
                            [filename: target.sourcesAsset.file, primary: false, file_type: 'sources-jar',
                             hashes: [sha1: target.sourcesAsset.sha1, sha512: target.sourcesAsset.sha512], url: "fixture/${target.sourcesAsset.file}".toString()]]
                if (target.id == 'server-plugin') mr.environment = 'unknown'
                Map cf = [id: index * 2 + 1, displayName: target.name, releaseType: target.channel,
                          gameVersions: PublicationSupport.curseForgeMetadata(manifestForTarget(manifest, target), target).gameVersionNames,
                          fileName: target.asset.file, hashes: [[algo: 1, value: target.asset.sha1]],
                          dependencies: target.dependencies.curseforge.collect { [modId: it.projectId, relationType: it.type == 'required' ? 3 : 2] }]
                Map sources = [id: index * 2 + 2, parentProjectFileId: cf.id,
                               fileName: target.sourcesAsset.file, hashes: [[algo: 1, value: target.sourcesAsset.sha1]]]
                result.modrinth[target.id] = [mr]
                result.curseforge[target.id] = target.id == 'server-plugin' ? [cf] : [cf, sources]
            }
            result
        }

        @Override HttpResult request(String method, String url, Map<String, String> headers, byte[] body,
                String contentType, Set<Integer> statuses, List<String> secrets) {
            requests.add("${method} ${url}".toString())
            Object response
            if (url.endsWith('/tag/game_version')) response = (FINAL_GAMES + '26.4-pre-3').collect { [version: it] }
            else if (url.endsWith('/tag/loader')) response = components.collectMany { PublicationSupport.desiredLoaders(it) as List }.unique().collect { [name: it] }
            else if (url.endsWith('/api/game/versions')) response = (FINAL_GAMES +
                    ['26.4-snapshot', 'Fabric', 'Forge', 'NeoForge', 'Client', 'Server', 'Java 17', 'Java 21', 'Java 25'])
                    .findAll { it != unavailableCurseForgeTag }.collect { [name: it] }
            else if (url.endsWith('/user')) response = [:]
            else throw new AssertionError("Unexpected request ${method} ${url}")
            new HttpResult(200, CatalogTools.json(response))
        }

        static void writeJar(File file, String marker, String baseline) {
            file.parentFile.mkdirs()
            new ZipOutputStream(Files.newOutputStream(file.toPath())).withCloseable { zip ->
                zip.putNextEntry(new ZipEntry('nclskins-server-compatibility.json'))
                zip.write(CatalogTools.json([requiredServerPluginVersion: baseline, marker: marker]).getBytes('UTF-8'))
                zip.closeEntry()
            }
        }
    }

    abstract static class FixtureGithub extends PublishGithubReleaseTask {
        FixturePlatforms platform
        String commit
        String body = 'Original release notes'
        List<String> mutations = []
        boolean initialized
        boolean hasPreviousPlugin = true
        @Override String requireEnvironment(String name) { 'fixture-token' }
        @Override String requireRepository() { 'fixture/repository' }
        @Override Map findRelease(String api, String repo, String tag, String token) {
            if (platform.fresh) return null
            if (initialized) return release()
            initialized = true
            Map catalog = CatalogTools.loadCatalog(platform.repository)
            CatalogTools.releaseTargets(catalog).findAll { it.id != 'neoforge-26.3' }.each { Map target ->
                FixturePlatforms.writeJar(new File(platform.filesDirectory, AssembleReleaseTask.artifactName(target, platform.version)),
                        AssembleReleaseTask.artifactName(target, platform.version), platform.recoveredBaseline)
            }
            String plugin = "nclskins-plugin-${platform.version}.jar"
            if (hasPreviousPlugin) {
                FixturePlatforms.writeJar(new File(platform.filesDirectory, plugin), plugin, platform.recoveredBaseline)
            }
            release()
        }
        Map release() {
            [id: 1, body: body, name: 'Existing release', prerelease: false,
             assets: platform.filesDirectory.listFiles().findAll {
                 !it.name.endsWith('-sources.jar') &&
                         (hasPreviousPlugin || it.name != "nclskins-plugin-${platform.version}.jar")
             }.collect {
                 String name = it.name == "nclskins-plugin-${platform.version}.jar"
                         ? "nclskins-plugin-${platform.version}.1.jar" : it.name
                 [id: name, name: name, sha256: ReleaseBundle.sha256(it)]
             }]
        }
        @Override String remoteSha256(String api, String repo, Map asset, String token) { asset.sha256 }
        @Override HttpResult request(String method, String url, Map<String, String> headers, byte[] body,
                String contentType, Set<Integer> statuses, String secret, boolean acceptJson = true) {
            if (method == 'GET') return new HttpResult(200, CatalogTools.json([object: [type: 'commit', sha: commit]]).getBytes('UTF-8'))
            mutations.add(method)
            if (method == 'PATCH') {
                this.body = new groovy.json.JsonSlurper().parse(body).body
                return new HttpResult(200, CatalogTools.json(release()).getBytes('UTF-8'))
            }
            if (method == 'POST') {
                String name = URLDecoder.decode(url.substring(url.indexOf('?name=') + 6), 'UTF-8')
                new File(platform.filesDirectory, name).bytes = body
                return new HttpResult(201, CatalogTools.json([id: name]).getBytes('UTF-8'))
            }
            if (method == 'DELETE') {
                assertTrue(new File(platform.filesDirectory, "nclskins-plugin-${platform.version}.2.jar").isFile())
                assertTrue(new File(platform.filesDirectory, "nclskins-plugin-${platform.version}.jar").delete())
                return new HttpResult(204, new byte[0])
            }
            throw new AssertionError("Unexpected request ${method} ${url}")
        }
    }
}
