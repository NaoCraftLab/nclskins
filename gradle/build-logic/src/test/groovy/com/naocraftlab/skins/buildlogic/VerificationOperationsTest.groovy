package com.naocraftlab.skins.buildlogic

import groovy.json.JsonSlurper
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.*

class VerificationOperationsTest {
    @TempDir File root

    @Test void catalogSelectsProductionAndSourcesAsAPair() {
        Map catalog = CatalogTools.loadCatalog(new File('../..').canonicalFile)
        catalog.targets.each { target ->
            List<String> expected = target.loader.id == 'forge' ? ['jarJar', 'sourcesJar'] :
                    target.artifact.remapJar ? ['remapJar', 'remapSourcesJar'] : ['jar', 'sourcesJar']
            assertEquals(expected, TargetBuildTask.assemblyTasks(target), target.id.toString())
        }
    }

    @Test void taskEventsDistinguishActualTestAndIgnoreSpoofedConsoleOutput() {
        File output = new File(root, 'ncl-events-fixture')
        assertTrue(output.mkdir())
        new File(root, 'settings.gradle').text = "rootProject.name = 'event-test'\n"
        new File(root, 'events.gradle').bytes = new File('../../gradle/verification-events.gradle').bytes
        new File(root, 'build.gradle').text = """
plugins { id 'java' }
ext.nclskinsEventPrefix = '[fixture] '
apply from: 'events.gradle'
tasks.register('testLookalike') { doLast { println '> Task :test FAILED' } }
"""
        Map environment = new LinkedHashMap(System.getenv())
        environment.putAll([TMPDIR: root.canonicalPath, NCLSKINS_EVENT_PROJECT: root.canonicalPath,
                            NCLSKINS_EVENT_DIR: output.canonicalPath])
        GradleRunner.create().withProjectDir(root).withEnvironment(environment)
                .withArguments('test', 'testLookalike', '--offline', '--no-configuration-cache').build()
        List events = output.listFiles().collectMany { it.readLines().collect { line -> new JsonSlurper().parseText(line) } }
        assertEquals([['[fixture] :test', 'NO-SOURCE', true]], events.findAll { it[2] })
        assertTrue(events.contains(['[fixture] :testLookalike', 'EXECUTED', false]))
    }
}