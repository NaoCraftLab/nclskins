package com.naocraftlab.skins.buildlogic

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import static org.junit.jupiter.api.Assertions.*

final class WorkflowGradleExecutionTest {
    @TempDir File root

    @Test void gradlePagesRunsReleaseToolchainWithPinnedMainCatalogAndBoundedInventory() {
        new File(root, 'settings.gradle').text = "rootProject.name='pages-fixture'\n"
        File repository = new File(System.getProperty('repositoryRoot', '../..'))
        new File(root, 'gradle').mkdirs()
        File catalog = new File(root, 'gradle/targets.json')
        Map data = CatalogTools.loadCatalog(repository)
        Map target = CatalogTools.selectTarget(data, 'fabric-26.4')
        target.releaseEligible = true
        catalog.text = CatalogTools.json(data)
        File build = new File(root, 'build.gradle')
        build.text = '''
tasks.register('generateUpdateCatalog') {
    inputs.file('required-release-inventory.json')
    doLast { throw new GradleException('PINNED CATALOG TOOLCHAIN MUST NOT RUN') }
}
'''
        ReleaseSelection.git(root, ['init', '-q', '-b', 'main'])
        String catalogCommit = commit('pinned main catalog with old toolchain')
        target.releaseEligible = false
        catalog.text = CatalogTools.json(data)
        String mainTip = commit('main advanced without the target')
        ReleaseSelection.git(root, ['checkout', '-qb', 'release/1.4.0', catalogCommit])
        catalog.text = CatalogTools.json(data)

        String version = '1.4.0-beta.4'
        String name = target.artifact.file.toString().replace('{modVersion}', version)
        new File(root, 'published.json').text = JsonOutput.toJson([[draft: false, tag_name: version,
                html_url: 'https://github.com/NaoCraftLab/nclskins/releases/tag/' + version,
                assets: [[name: name, browser_download_url: 'https://github.com/NaoCraftLab/nclskins/releases/download/' +
                        version + '/' + name.replace('+', '%2B')]]]])
        String registration = new File(repository, 'build.gradle').text
        int start = registration.indexOf("tasks.register('generateUpdateCatalog', GenerateUpdateCatalogTask) {")
        int end = registration.indexOf('\n}\n', start) + 3
        assertTrue(start >= 0 && end > start)
        registration = registration.substring(start, end)
        build.text = '''
import com.naocraftlab.skins.buildlogic.*
plugins { id 'com.naocraftlab.skins.build-tools' }
def requestedUpdateCatalogInventory = null
def requestedUpdateCatalogOutput = 'build/site'
''' + registration + '''
tasks.named('generateUpdateCatalog') {
    branchTransport = { String branch -> providers.gradleProperty('main').get() }
    inventoryTransport = { int page ->
        file('reads').append(page.toString() + '\\n')
        [status: 200, headers: [:], body: file('published.json').bytes]
    }
}
tasks.register('test') { doLast { throw new GradleException('QUALITY MUST NOT RUN') } }
tasks.register('assemble') { doLast { throw new GradleException('ASSETS MUST NOT RUN') } }
'''
        String releaseCommit = commit('release event toolchain and a different catalog')
        def result = GradleRunner.create().withProjectDir(root).withPluginClasspath()
                .withEnvironment(new LinkedHashMap<>(System.getenv()) + [NCLSKINS_CATALOG_WORKFLOW: 'true',
                        SOURCE_COMMIT: releaseCommit, CALLER_CATALOG_COMMIT: catalogCommit,
                        EVENT_NAME: 'push', EVENT_REF: 'refs/tags/' + version])
                .withArguments('generateUpdateCatalog', '-Pmain=' + mainTip, '--console=plain').build()
        assertEquals([':generateUpdateCatalog'], result.tasks*.path)
        assertFalse(new File(root, '.agents').exists())
        assertFalse(new File(root, 'openspec').exists())
        assertEquals('1\n', new File(root, 'reads').text)
        Map published = new JsonSlurper().parse(new File(root, 'build/site/updates/v1/catalog.json')) as Map
        assertEquals([version], published.targets['fabric-26.4'].versions)
        assertFalse(new File(root, 'build/libs').exists())
    }

    private String commit(String message) {
        ReleaseSelection.git(root, ['add', '.'])
        ReleaseSelection.git(root, ['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                '-c', 'commit.gpgsign=false', 'commit', '-qm', message])
        ReleaseSelection.git(root, ['rev-parse', 'HEAD']).trim()
    }
}
