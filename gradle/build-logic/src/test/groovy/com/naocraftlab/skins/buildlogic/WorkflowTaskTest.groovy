package com.naocraftlab.skins.buildlogic

import groovy.json.JsonOutput
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import static org.junit.jupiter.api.Assertions.*

final class WorkflowTaskTest {
    @TempDir File root

    @Test void pagesAdmissionRejectsForeignRefsAndMismatchedSourceBeforeInventoryOrOutputMutation() {
        File catalog = new File(root, 'gradle/targets.json')
        catalog.parentFile.mkdirs()
        catalog.text = '{"targets":[]}'
        ReleaseSelection.git(root, ['init', '-q', '-b', 'main'])
        String main = commitCatalog('main')
        ReleaseSelection.git(root, ['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                '-c', 'tag.gpgSign=false', 'tag', '-am', 'catalog alias', 'catalog-alias'])
        String catalogAlias = ReleaseSelection.git(root, ['rev-parse', 'catalog-alias']).trim()
        ReleaseSelection.git(root, ['checkout', '-qb', 'foreign'])
        catalog.text = '{"targets":[],"foreign":true}'
        String foreignCatalog = commitCatalog('catalog outside main')
        ReleaseSelection.git(root, ['checkout', '-qb', 'release/1.4.0', main])
        catalog.text = '{"targets":[],"release":true}'
        String release = commitCatalog('pipeline source outside main')

        def project = ProjectBuilder.builder().withProjectDir(root).build()
        def task = project.tasks.create('site', GenerateUpdateCatalogTask)
        File output = new File(root, 'build/site')
        output.mkdirs()
        new File(output, 'old').text = 'deployed predecessor'
        task.outputDirectory.set(output)
        task.allowedOutputRoot.set(new File(root, 'build'))
        task.workflowSnapshot.set(true)
        task.sourceCommit.set(release)
        task.callerCatalogCommit.set('')
        task.eventName.set('workflow_dispatch')
        task.eventRef.set('refs/heads/other')
        task.branchTransport = { String branch -> main }
        int reads = 0
        task.inventoryTransport = { int page -> reads++; [status: 200, headers: [:], body: '[]'.bytes] }
        assertEquals('Invalid pinned current-main catalog source',
                assertThrows(IllegalStateException) { task.generate() }.message)

        task.eventName.set('push')
        task.eventRef.set('refs/tags/1.4.0-beta.4')
        task.callerCatalogCommit.set(foreignCatalog)
        assertTrue(assertThrows(IllegalStateException) { task.generate() }.message.startsWith(
                "git merge-base --is-ancestor ${foreignCatalog} ${main} failed:"))

        task.callerCatalogCommit.set(catalogAlias)
        assertEquals('Invalid pinned current-main catalog source',
                assertThrows(IllegalStateException) { task.generate() }.message)

        task.callerCatalogCommit.set(main)
        task.sourceCommit.set(foreignCatalog)
        assertEquals('Invalid pinned catalog pipeline source',
                assertThrows(IllegalStateException) { task.generate() }.message)
        assertEquals(0, reads)
        assertEquals('deployed predecessor', new File(output, 'old').text)
    }

    @Test void actionArtifactExtractionRefusesEscapesAndCollisions() {
        File destination = new File(root, 'bundle')
        assertThrows(IllegalStateException) {
            ReleaseDownload.unpackActionsArtifact(zip(['../escaped': 'unsafe']), destination)
        }
        assertFalse(new File(root, 'escaped').exists())
        ReleaseDownload.unpackActionsArtifact(zip(['release-plan.json': '{}', 'assets/example.jar': 'fixture']), destination)
        assertEquals('fixture', new File(destination, 'assets/example.jar').text)
        assertThrows(IllegalStateException) {
            ReleaseDownload.unpackActionsArtifact(zip(['/absolute': 'unsafe']), new File(root, 'bad'))
        }
    }

    @Test void livePagesSnapshotPreservesModBytesAcrossPluginOnlyAndFailsClosedAtBoundary() {
        def project = ProjectBuilder.builder().withProjectDir(root).build()
        File catalog = new File(root, 'gradle/targets.json')
        catalog.parentFile.mkdirs()
        Map data = CatalogTools.loadCatalog(new File(System.getProperty('repositoryRoot', '../..')))
        String unpublishedTarget = 'neoforge-26.4'
        CatalogTools.selectTarget(data, unpublishedTarget).releaseEligible = false
        catalog.text = CatalogTools.json(data)
        ReleaseSelection.git(root, ['init', '-q', '-b', 'main'])
        String sha = commitCatalog('catalog')
        String advanced = commitCatalog('main advanced')
        ReleaseSelection.git(root, ['checkout', '--detach', sha])
        def task = project.tasks.create('liveCatalog', GenerateUpdateCatalogTask)
        File output = new File(root, 'build/site')
        task.outputDirectory.set(output)
        task.allowedOutputRoot.set(new File(root, 'build'))
        task.workflowSnapshot.set(true)
        task.sourceCommit.set(sha)
        task.callerCatalogCommit.set('')
        task.eventName.set('workflow_dispatch')
        task.eventRef.set('refs/heads/main')
        task.branchTransport = { String branch -> sha }
        def asset = { String name -> [name: name, browser_download_url:
                'https://github.com/NaoCraftLab/nclskins/releases/download/1.0.0/' + name.replace('+', '%2B')] }
        String mod = CatalogTools.selectTarget(data, 'fabric-26.2').artifact.file.replace('{modVersion}', '1.0.0')
        String experimental = CatalogTools.selectTarget(data, unpublishedTarget).artifact.file.replace('{modVersion}', '1.0.0')
        Map release = [draft: false, tag_name: '1.0.0', html_url: 'https://github.com/NaoCraftLab/nclskins/releases/tag/1.0.0',
                assets: [asset(mod), asset(experimental), asset('nclskins-plugin-1.0.0.1.jar')]]
        List calls = []
        task.inventoryTransport = { int page -> calls.add(page); [status: 200, headers: [:], body: JsonOutput.toJson([release]).bytes] }
        task.generate()
        File common = new File(output, 'updates/v1/catalog.json')
        byte[] before = common.bytes
        assertFalse(common.text.contains(unpublishedTarget))
        assertFalse(new File(output, "updates/v1/native/${unpublishedTarget}.json").exists())
        release.assets[-1] = asset('nclskins-plugin-1.0.0.2.jar')
        task.generate()
        assertArrayEquals(before, common.bytes)
        assertEquals([1, 1], calls)
        task.inventoryTransport = { int page -> [status: 200, headers: [:], body: JsonOutput.toJson(
                page == 1 ? (1..100).collect { [id: it] } : [[id: 101]]).bytes] }
        assertThrows(IllegalArgumentException) { task.generate() }
        assertArrayEquals(before, common.bytes)
        task.branchTransport = { String branch -> advanced }
        int rejectedReads = 0
        task.inventoryTransport = { int page -> rejectedReads++; throw new AssertionError('inventory must not run') }
        assertEquals('Manual current-main source drifted',
                assertThrows(IllegalStateException) { task.generate() }.message)
        assertEquals(0, rejectedReads)
        assertArrayEquals(before, common.bytes)
    }

    private String commitCatalog(String message) {
        ReleaseSelection.git(root, ['add', 'gradle/targets.json'])
        ReleaseSelection.git(root, ['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid',
                '-c', 'commit.gpgsign=false', 'commit', '--allow-empty', '-qm', message])
        ReleaseSelection.git(root, ['rev-parse', 'HEAD']).trim()
    }

    private static byte[] zip(Map<String, String> files) {
        def out = new ByteArrayOutputStream()
        new java.util.zip.ZipOutputStream(out).withCloseable { zip ->
            files.each { name, text -> zip.putNextEntry(new java.util.zip.ZipEntry(name)); zip.write(text.bytes); zip.closeEntry() }
        }
        out.toByteArray()
    }
}
