package com.naocraftlab.skins.buildlogic

import groovy.json.JsonSlurper
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.AnnotatedElementContext
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.io.TempDirFactory
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import java.nio.file.Files
import java.nio.file.Path

import static org.junit.jupiter.api.Assertions.*

class MetadataBaselineInputsTest {
    @TempDir(factory = ConfiguredScratch) File workspace
    private File testKitHome
    private final File repository = new File('../..').canonicalFile
    private static final Map<Integer, List<File>> fixtureLocations = [:]

    static class ConfiguredScratch implements TempDirFactory {
        @Override
        Path createTempDirectory(AnnotatedElementContext element, ExtensionContext extension) {
            String configured = System.getenv('TMPDIR')
            Path root = Path.of(configured == null || configured.isBlank()
                    ? System.getProperty('java.io.tmpdir') : configured)
            Files.createTempDirectory(root, 'metadata-baseline-')
        }
    }

    @BeforeAll static void resetFixtureLocations() {
        fixtureLocations.clear()
    }

    @AfterAll static void junitCleansWorkspacesWithoutOwningDaemonCaches() {
        fixtureLocations.values().each { List<File> locations ->
            assertFalse(locations[0].exists(), "JUnit workspace was not cleaned: ${locations[0]}")
            assertTrue(locations[1].isDirectory(), "JUnit removed the TestKit cache: ${locations[1]}")
        }
    }

    @Test void workspaceUsesConfiguredScratch() {
        String configured = System.getenv('TMPDIR')
        Path scratch = new File(configured == null || configured.isBlank()
                ? System.getProperty('java.io.tmpdir') : configured).canonicalFile.toPath()
        assertEquals(scratch, workspace.canonicalFile.parentFile.toPath())
    }

    @ParameterizedTest(name = 'case {0} owns its cache outside the JUnit workspace')
    @ValueSource(ints = [1, 2])
    void actualRunnerReusesOnlyItsOwnBuildOwnedCache(int caseId) {
        File root = fixture()
        new File(root, 'build.gradle').append('''
tasks.register('reportFixtureHome') {
    doLast { file('build/fixture-home.txt').text = gradle.gradleUserHomeDir.canonicalPath }
}
''')
        def first = runner(root, '1.4.0').withArguments('fabricMetadata', 'neoforgeMetadata',
                'reportFixtureHome', '--console=plain', '--stacktrace').build()
        ['fabricMetadata', 'neoforgeMetadata'].each {
            assertEquals(TaskOutcome.SUCCESS, first.task(':' + it).outcome)
        }
        File home = new File(new File(root, 'build/fixture-home.txt').text).canonicalFile
        assertMetadata(root, '1.4.0')
        assertFalse(home.toPath().startsWith(workspace.canonicalFile.toPath()),
                "Daemon cache must not be owned by JUnit: ${home}")
        String configured = System.getProperty('nclskins.metadataTestKitRoot')
        assertNotNull(configured)
        assertEquals(new File(configured).canonicalFile, home.parentFile)
        assertTrue(new File(home, 'caches').isDirectory())
        assertEquals(TaskOutcome.SUCCESS, first.task(':reportFixtureHome').outcome)
        def repeated = runner(root, '1.4.0').withArguments('fabricMetadata', 'neoforgeMetadata',
                'reportFixtureHome', '--console=plain', '--stacktrace').build()
        assertEquals(TaskOutcome.SUCCESS, repeated.task(':reportFixtureHome').outcome)
        ['fabricMetadata', 'neoforgeMetadata'].each {
            assertEquals(TaskOutcome.UP_TO_DATE, repeated.task(':' + it).outcome)
        }
        assertEquals(home.path, new File(root, 'build/fixture-home.txt').text)
        fixtureLocations.values().each { List<File> other ->
            assertNotEquals(other[0], workspace.canonicalFile)
            assertNotEquals(other[1], home)
        }
        fixtureLocations[caseId] = [workspace.canonicalFile, home]
        println "fixture-case=${caseId}; workspace=${workspace.canonicalPath}; cache=${home}"
    }

    File fixture() {
        File root = new File(workspace, 'project')
        new File(root, 'gradle').mkdirs()
        new File(root, 'gradle/targets.json').bytes = new File(repository, 'gradle/targets.json').bytes
        new File(root, 'gradle/version.properties').text = 'modVersion=1.2.2\n'
        new File(root, 'gradle/plugin-version.properties').text = 'pluginVersion=1.2.0\npluginBuild=3\n'
        new File(root, 'settings.gradle').text = "rootProject.name = 'metadata-baseline-fixture'\n"
        String script = new File(repository, 'gradle/target-conventions.gradle').text
        String registration = script.substring(script.indexOf('def generateTargetMetadata ='),
                script.indexOf('def generateBlockbenchResources ='))
        new File(root, 'build.gradle').text = '''
plugins { id 'com.naocraftlab.skins.build-tools' }
def repositoryRoot = layout.projectDirectory
def configuredVersion = nclskinsCatalogTools.loadVersion(projectDir)
['fabric', 'neoforge'].each { loader ->
    def currentTargetId = loader + '-26.2'
    def generatedMetadataDirectory = layout.buildDirectory.dir(loader)
''' + registration.replace("'generateTargetMetadata'", "loader + 'Metadata'") + '''
}
'''
        root
    }

    GradleRunner runner(File root, String baseline) {
        Map<String, String> environment = new HashMap<>(System.getenv())
        environment.remove('NCLSKINS_SERVER_PLUGIN_BASELINE')
        if (baseline != null) environment.NCLSKINS_SERVER_PLUGIN_BASELINE = baseline
        if (testKitHome == null) {
            Path parent = Path.of(System.getProperty('nclskins.metadataTestKitRoot'))
            testKitHome = Files.createTempDirectory(Files.createDirectories(parent), 'case-').toFile()
        }
        GradleRunner.create().withProjectDir(root).withPluginClasspath()
                .withTestKitDir(testKitHome)
                .withEnvironment(environment)
                .withArguments('fabricMetadata', 'neoforgeMetadata', '--console=plain', '--stacktrace')
    }

    void assertMetadata(File root, String baseline, String version = '1.2.2') {
        ['fabric', 'neoforge'].each { String loader ->
            File compatibility = new File(root, "build/${loader}/nclskins-server-compatibility.json")
            Map actual = new JsonSlurper().parse(compatibility) as Map
            assertEquals([requiredServerPluginVersion: baseline,
                    protocolIds: ['appearance-refresh-v1', 'proxy-refresh-v1'], matrixId: 'official-v1'], actual)
            if (loader == 'fabric') {
                Map descriptor = new JsonSlurper().parse(new File(root, 'build/fabric/fabric.mod.json')) as Map
                assertEquals('nclskins', descriptor.id)
                assertEquals(version, descriptor.version)
                assertEquals('*', descriptor.environment)
            } else {
                String descriptor = new File(root, 'build/neoforge/META-INF/neoforge.mods.toml').text
                assertTrue(descriptor.readLines().contains('modId="nclskins"'))
                assertTrue(descriptor.readLines().contains('version="' + version + '"'))
            }
            println "${loader}: ${actual}; descriptor=${version}; sha256=${BuildReceipt.hash(compatibility)}"
        }
    }

    @Test void equivalentSpellingsFallbackAndPlanOnlyChangesKeepOutputsUpToDate() {
        File root = fixture()
        runner(root, '1.4.0').build()
        Map explicit = BuildReceipt.treeContents(new File(root, 'build/fabric'))
        ['  1.4.0  ', '1.4.0'].each { String baseline ->
            def result = runner(root, baseline).build()
            ['fabricMetadata', 'neoforgeMetadata'].each {
                assertEquals(TaskOutcome.UP_TO_DATE, result.task(':' + it).outcome)
            }
            assertEquals(explicit, BuildReceipt.treeContents(new File(root, 'build/fabric')))
            assertMetadata(root, '1.4.0')
        }
        new File(root, 'release-plan.json').text = '{"digest":"first","path":"one"}'
        assertEquals(TaskOutcome.UP_TO_DATE, runner(root, '1.4.0').build().task(':fabricMetadata').outcome)
        new File(root, 'release-plan.json').text = '{"digest":"second","path":"two"}'
        assertEquals(TaskOutcome.UP_TO_DATE, runner(root, '1.4.0').build().task(':fabricMetadata').outcome)
        Map fallback
        [null, '', '   ', '1.2.0', null].eachWithIndex { String baseline, int index ->
            def result = runner(root, baseline).build()
            ['fabricMetadata', 'neoforgeMetadata'].each {
                assertEquals(index == 0 ? TaskOutcome.SUCCESS : TaskOutcome.UP_TO_DATE,
                        result.task(':' + it).outcome)
            }
            assertMetadata(root, '1.2.0')
            Map hashes = BuildReceipt.treeContents(new File(root, 'build/fabric'))
            if (index == 0) fallback = hashes
            else assertEquals(fallback, hashes)
        }
        new File(root, 'gradle/version.properties').text = 'modVersion=1.2.3\n'
        def changed = runner(root, null).build()
        ['fabricMetadata', 'neoforgeMetadata'].each {
            assertEquals(TaskOutcome.SUCCESS, changed.task(':' + it).outcome)
        }
        assertMetadata(root, '1.2.0', '1.2.3')
    }

    @Test void explicitPropertyWinsOverAmbientBaseline() {
        File root = fixture()
        new File(root, 'build.gradle').append('''
['fabricMetadata', 'neoforgeMetadata'].each { name ->
    tasks.named(name) { requiredServerPluginVersion.set('1.4.0') }
}
''')
        runner(root, '1.5.0-beta.2').build()
        assertMetadata(root, '1.4.0')
    }

    @Test void invalidOverridesFailBeforeRemovingExistingMetadata() {
        File root = fixture()
        ['1.4.0-alpha.1', '1.5.0-beta.2'].each { String baseline ->
            runner(root, baseline).build()
            assertMetadata(root, baseline)
        }
        Map original = BuildReceipt.treeContents(new File(root, 'build'))
        ['v1.4.0', '1.4.0.1', '01.4.0', '1.04.0', '1.4.00', '1.4.0-beta.0',
         '1.4.0-rc.1', '1.4.0+build', 'arbitrary'].each { String invalid ->
            def rejected = runner(root, invalid).buildAndFail()
            assertTrue(rejected.output.contains('NCLSKINS_SERVER_PLUGIN_BASELINE must be an exact no-v SemVer'), rejected.output)
            assertEquals(original, BuildReceipt.treeContents(new File(root, 'build')))
            assertFalse(BuildReceipt.location(root).exists())
        }
        new File(root, 'build.gradle').append('''
tasks.named('fabricMetadata') { requiredServerPluginVersion.set('v1.4.0') }
''')
        runner(root, '1.4.0').buildAndFail()
        assertEquals(original, BuildReceipt.treeContents(new File(root, 'build')))
    }

    @Test void standaloneVerificationRejectsMissingAndCorruptArtifactsWithoutGeneration() {
        File root = fixture()
        new File(root, 'build.gradle').append('''
tasks.register('verifyFixture', com.naocraftlab.skins.buildlogic.VerifyArtifactsTask) {
    repositoryDirectory.set(layout.projectDirectory)
    catalogFile.set(layout.projectDirectory.file('gradle/targets.json'))
    versionFile.set(layout.projectDirectory.file('gradle/version.properties'))
    targetId.set('neoforge-26.2')
}
''')
        def missing = runner(root, '1.4.0').withArguments('verifyFixture', '--console=plain').buildAndFail()
        assertTrue(missing.output.contains('missing production artifact'), missing.output)
        assertNull(missing.task(':neoforgeMetadata'))
        assertFalse(new File(root, 'build/neoforge').exists())
        Map target = new JsonSlurper().parse(new File(root, 'gradle/targets.json')).targets.find { it.id == 'neoforge-26.2' }
        File jar = new File(root, target.path + '/build/libs/' + target.artifact.file.replace('{modVersion}', '1.2.2'))
        jar.parentFile.mkdirs()
        jar.text = 'corrupt artifact'
        String original = BuildReceipt.hash(jar)
        def corrupt = runner(root, '1.4.0').withArguments('verifyFixture', '--console=plain').buildAndFail()
        assertNull(corrupt.task(':neoforgeMetadata'))
        assertEquals(original, BuildReceipt.hash(jar))
        assertFalse(new File(root, 'build/neoforge').exists())
    }

    @Test void changingBaselineRegeneratesWithoutCleanOrRerun() {
        File root = fixture()
        ['1.4.0', '1.4.0', '1.5.0-beta.2', '1.5.0-beta.2'].eachWithIndex { String baseline, int index ->
            def result = runner(root, baseline).build()
            ['fabricMetadata', 'neoforgeMetadata'].each { String task ->
                println "step=${index}; requested=${baseline}; ${task}=${result.task(':' + task).outcome}"
            }
            assertMetadata(root, baseline)
            ['fabricMetadata', 'neoforgeMetadata'].each { String task ->
                assertEquals(index % 2 == 0 ? TaskOutcome.SUCCESS : TaskOutcome.UP_TO_DATE,
                        result.task(':' + task).outcome, "step=${index}, baseline=${baseline}")
            }
        }
    }

    @Test void characterizesExplicitBaselineForFabricAndNeoForge262() {
        File root = fixture()
        def result = runner(root, '1.4.0').build()
        ['fabricMetadata', 'neoforgeMetadata'].each {
            assertEquals(TaskOutcome.SUCCESS, result.task(':' + it).outcome)
        }
        assertMetadata(root, '1.4.0')
    }

    @Test void productionAndSourcesIndependentlyRequireExactCompatibilityMetadata() {
        Map catalog = CatalogTools.loadCatalog(repository)
        File production = new File(workspace, 'mod.jar')
        File sources = new File(workspace, 'mod-sources.jar')
        def write = { File file, String value ->
            new java.util.zip.ZipOutputStream(new FileOutputStream(file)).withCloseable { zip ->
                zip.putNextEntry(new java.util.zip.ZipEntry('nclskins-server-compatibility.json'))
                zip.write(value.getBytes('UTF-8'))
                zip.closeEntry()
            }
        }
        String correct = MetadataRenderer.serverCompatibility(catalog, '1.2.0')
        [production, sources].each { file -> write(file, correct) }
        List errors = []
        MetadataRenderer.verifyServerCompatibility(production, catalog, '1.2.0', errors)
        assertTrue(errors.empty)
        [production, sources].each { file ->
            [MetadataRenderer.serverCompatibility(catalog, '1.2.1'), '{}', '{'].each { value ->
                write(file, value)
                errors.clear()
                MetadataRenderer.verifyServerCompatibility(production, catalog, '1.2.0', errors)
                assertEquals(1, errors.size())
                assertTrue(errors.first().startsWith(file.name + ':'))
            }
            write(file, correct)
        }
    }

    @Test void functionalBaselineIgnoresBuildOnlyBumpForFabricAndNeoForge262() {
        File root = fixture()
        runner(root, null).build()
        assertMetadata(root, '1.2.0')
        File plugin = new File(root, 'gradle/plugin-version.properties')
        plugin.text = 'pluginVersion=1.2.0\npluginBuild=4\n'
        def repeat = runner(root, null).build()
        ['fabricMetadata', 'neoforgeMetadata'].each { assertEquals(TaskOutcome.UP_TO_DATE, repeat.task(':' + it).outcome) }
        assertMetadata(root, '1.2.0')
        plugin.text = 'pluginVersion=1.2.1-beta.1\npluginBuild=1\n'
        runner(root, null).build()
        assertMetadata(root, '1.2.1-beta.1')
    }
}
