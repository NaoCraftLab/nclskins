package com.naocraftlab.skins.buildlogic

import groovy.xml.XmlSlurper
import org.gradle.testfixtures.ProjectBuilder

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import static org.junit.jupiter.api.Assertions.*

class LaunchOwnershipTest {
    @TempDir File root
    final File repository = new File('../..').canonicalFile
    final Map catalog = CatalogTools.loadCatalog(repository)
    final Map target = CatalogTools.selectTarget(catalog, 'fabric-26.4')

    @Test void foreignConfigurationWithMatchingNameIsNeverReplaced() {
        def task = ProjectBuilder.builder().withProjectDir(root).build().tasks.create('generate', GenerateIdeaRunConfigurationsTask)
        task.catalogFile.set(new File(repository, 'gradle/targets.json'))
        task.outputDirectory.set(root)
        task.workspaceFile.set(new File(root, 'workspace.xml'))
        File destination = new File(root, IdeaRunConfigurations.fileName(target, 'Client'))
        String foreign = '<component><configuration name="' + IdeaRunConfigurations.configurationName(target, 'Client') + '"/></component>'
        destination.text = foreign
        assertThrows(IllegalStateException) { task.generate() }
        assertEquals(foreign, destination.text)
        assertTrue(destination.delete())
        File old = new File(root, IdeaRunConfigurations.previousFileNames(target, 'LicensedClient').first())
        old.text = '<component><configuration name="' + IdeaRunConfigurations.previousConfigurationNames(target, 'LicensedClient').first() + '"/></component>'
        byte[] before = old.bytes
        task.generate()
        task.generate()
        assertArrayEquals(before, old.bytes)
        assertTrue(destination.text.contains(IdeaRunConfigurations.GENERATED_MARKER))
    }

    @Test void promotionDoesNotOverwriteAmbiguousServerListsOrMoveOldDirectories() {
        String rc = '26.4.1-rc-1'
        FamilyRuntimeTest.configureCandidate(target)
        CatalogTools.selectTarget(catalog, 'neoforge-26.4').remove('compatibility')
        List sentinels = ['26.4.1', rc, '26.4.1-rc-2'].collectMany { version ->
            ['client/config/sentinel', 'server/world/sentinel'].collect { path ->
                File file = new File(root, 'runs/' + version + '/fabric/' + path)
                file.parentFile.mkdirs()
                file.text = file.name
                file
            }
        }
        RunDirectorySupport.prepareClients(root, catalog, rc)
        def list = new File(RunLayout.modDirectory(root, target, rc, 'Client'), 'servers.dat').toPath()
        def data = MinecraftServerList.read(list)
        def rows = data.value.servers.value.values
        rows.first().value.ip = new MinecraftServerList.NbtTag(MinecraftServerList.STRING, 'external.invalid:25565')
        MinecraftServerList.writeAtomic(list, data)
        [false, true].each { duplicate ->
            if (duplicate) {
                rows.first().value.ip = new MinecraftServerList.NbtTag(MinecraftServerList.STRING, '127.0.0.1:25565')
                rows.add(rows.first())
                MinecraftServerList.writeAtomic(list, data)
            }
            byte[] before = list.toFile().bytes
            assertThrows(org.gradle.api.GradleException) { RunDirectorySupport.prepareClients(root, catalog, rc) }
            assertArrayEquals(before, list.toFile().bytes)
        }
        sentinels.each { assertEquals('sentinel', it.text) }
    }

    @Test void ideaAndNestedTargetUseSeparateHistoryAndPluginOutputs() {
        String xml = IdeaRunConfigurations.render(target, '26.4', 'Client')
        String parameters = new XmlSlurper().parseText(xml).configuration.ExternalSystemSettings.option
                .find { it.@name == 'scriptParameters' }.@value.toString()
        List outer = parameters.split(' "') as List
        outer = (outer.first().split(' ') as List) + [outer.last().replace('$PROJECT_DIR$', root.absolutePath).replace('"', '')]
        List child = TargetRunTask.command(root, catalog, target, 'Client', false, true)
        assertNotEquals(outer.last(), child[child.indexOf('--project-cache-dir') + 1])
        assertNotEquals(outer.find { it.startsWith('-PnclskinsBuildLogicWorkspace=') },
                child.find { it.startsWith('-PnclskinsBuildLogicWorkspace=') })
        File wrapper = new File(root, 'gradlew')
        ['gradlew', 'gradle/wrapper/gradle-wrapper.jar', 'gradle/wrapper/gradle-wrapper.properties'].each { path ->
            File file = new File(root, path)
            file.parentFile.mkdirs()
            file.bytes = new File(repository, path).bytes
        }
        assertTrue(wrapper.setExecutable(true))
        File nested = new File(root, target.path)
        nested.mkdirs()
        new File(nested, 'settings.gradle').text = "rootProject.name = 'child'"
        new File(nested, 'build.gradle').text = "tasks.register('runClient') { doLast { file('observed').text = gradle.startParameter.projectCacheDir.canonicalPath } }"
        new File(root, 'settings.gradle').text = "rootProject.name = 'outer'"
        new File(root, 'build.gradle').text = "tasks.register('nested', Exec) { commandLine(" + child.inspect() + ") }"
        ProcessBuilder builder = new ProcessBuilder([wrapper.absolutePath] + outer + ['nested', '--offline', '--no-daemon'])
                .directory(root).redirectErrorStream(true)
        TargetRuntime.configureEnvironment(builder, TargetRuntime.resolveJavaHome(17))
        ReleaseProcess.run(builder, 'nested-fixture', 120) { println it }
        assertEquals(new File(child[child.indexOf('--project-cache-dir') + 1]).canonicalPath, new File(nested, 'observed').text)
    }
}
