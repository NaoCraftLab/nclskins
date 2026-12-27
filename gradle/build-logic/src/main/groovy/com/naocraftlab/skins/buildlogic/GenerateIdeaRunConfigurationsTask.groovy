package com.naocraftlab.skins.buildlogic

import groovy.xml.XmlSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

abstract class GenerateIdeaRunConfigurationsTask extends DefaultTask {
    @InputFile
    abstract RegularFileProperty getCatalogFile()

    @OutputDirectory
    abstract DirectoryProperty getOutputDirectory()

    @Internal
    abstract RegularFileProperty getWorkspaceFile()

    @TaskAction
    void generate() {
        Map catalog = CatalogTools.loadJson(catalogFile.get().asFile.toPath())
        File output = outputDirectory.get().asFile
        output.mkdirs()
        Set<String> names = [] as Set
        Set<String> generatedFiles = [] as Set
        Set<String> existingManagedNames = existingManagedNames(output)
        IdeaRunConfigurations.orderedModRuntimes(catalog).each { Map runtime ->
            Map target = runtime.target as Map
            String minecraftVersion = runtime.minecraftVersion.toString()
            IdeaRunConfigurations.RUN_KINDS.each { String runKind ->
                String name = IdeaRunConfigurations.configurationName(
                        target, minecraftVersion, runKind)
                if (!names.add(name)) throw new IllegalStateException("Duplicate IDEA run configuration ${name}")
                File destination = new File(output, IdeaRunConfigurations.fileName(
                        target, minecraftVersion, runKind))
                generatedFiles.add(destination.name)
                List<String> previousNames = runtime.baseline
                        ? IdeaRunConfigurations.previousConfigurationNames(target, runKind) : []
                GenerateIdeaRunConfigurationsTask.requireManagedDestination(destination)
                if (destination.isFile()) {
                    String existingName
                    try { existingName = new XmlSlurper().parse(destination).configuration.@name.toString() }
                    catch (Exception error) { throw new IllegalStateException("Cannot parse existing IDEA run configuration ${destination}", error) }
                    if (existingName != name && !previousNames.contains(existingName)) throw new IllegalStateException("IDEA run configuration path is occupied by ${existingName}: ${destination}")
                }
                String content = IdeaRunConfigurations.render(
                        target, minecraftVersion, runKind)
                if (!destination.isFile() || destination.getText('UTF-8') != content) Files.writeString(destination.toPath(), content, StandardCharsets.UTF_8)
            }
        }
        IdeaRunConfigurations.orderedTopologies(catalog).each { Map topology ->
            String name = ServerPluginRuntimeSupport.configurationName(topology)
            if (!names.add(name)) throw new IllegalStateException("Duplicate IDEA run configuration ${name}")
            File destination = new File(output, ServerPluginRuntimeSupport.configurationFileName(topology))
            generatedFiles.add(destination.name)
            GenerateIdeaRunConfigurationsTask.requireManagedDestination(destination)
            String content = IdeaRunConfigurations.renderServerPlugin(topology)
            if (!destination.isFile() || destination.getText('UTF-8') != content) {
                Files.writeString(destination.toPath(), content, StandardCharsets.UTF_8)
            }
        }
        output.listFiles({ File file -> file.name.endsWith('.xml') } as FileFilter)?.each { File file ->
            if (!generatedFiles.contains(file.name) && GenerateIdeaRunConfigurationsTask.managed(file)) {
                Files.delete(file.toPath())
            }
        }
        updateWorkspace(workspaceFile.get().asFile, existingManagedNames,
                IdeaRunConfigurations.orderedConfigurationNames(catalog),
                IdeaRunConfigurations.previousToCurrentNames(catalog))
        logger.lifecycle("Generated ${names.size()} Gradle IDEA run configurations in ${output}")
    }

    private static boolean managed(File file) {
        !Files.isSymbolicLink(file.toPath()) && file.isFile() &&
                file.getText('UTF-8').startsWith('<!-- ' + IdeaRunConfigurations.GENERATED_MARKER + ' -->')
    }

    private static void requireManagedDestination(File file) {
        if (Files.isSymbolicLink(file.toPath()) || (file.exists() && !managed(file))) {
            throw new IllegalStateException("IDEA run configuration path is user-owned: ${file}")
        }
    }

    private static Set<String> existingManagedNames(File output) {
        Set<String> result = [] as Set
        output.listFiles({ File file -> file.name.endsWith('.xml') } as FileFilter)?.each { File file ->
            if (managed(file)) {
                try { result.add(new XmlSlurper().parse(file).configuration.@name.toString()) }
                catch (Exception error) { throw new IllegalStateException("Cannot parse managed IDEA run configuration ${file}", error) }
            }
        }
        result
    }

    static void updateWorkspace(File workspace, Set<String> oldManagedNames,
                                List<String> orderedNames, Map<String, String> renamed) {
        if (Files.isSymbolicLink(workspace.toPath())) {
            throw new IllegalStateException("IDEA workspace is a symlink: ${workspace}")
        }
        String text = workspace.isFile() ? workspace.getText('UTF-8') : '<project version="4">\n</project>\n'
        def factory = DocumentBuilderFactory.newInstance()
        factory.setFeature('http://apache.org/xml/features/disallow-doctype-decl', true)
        def document = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)).withCloseable {
            factory.newDocumentBuilder().parse(it)
        }
        Element project = document.documentElement
        if (project.tagName != 'project') throw new IllegalStateException("Malformed IDEA workspace: ${workspace}")
        Element manager = children(project, 'component').find { it.getAttribute('name') == 'RunManager' }
        if (manager == null) {
            manager = document.createElement('component')
            manager.setAttribute('name', 'RunManager')
            project.appendChild(manager)
        }
        List<Element> lists = children(manager, 'list')
        List<Element> items = lists.collectMany { children(it, 'item') }
        Set<String> managedValues = (oldManagedNames + orderedNames + renamed.keySet()).collect {
            "Gradle.${it}".toString()
        } as Set
        List<Element> userItems = items.findAll { !managedValues.contains(it.getAttribute('itemvalue')) }
        List<String> orderedValues = orderedNames.collect { "Gradle.${it}".toString() }
        String oldSelection = manager.getAttribute('selected')
        String replacement = oldSelection.startsWith('Gradle.') ? renamed[oldSelection.substring(7)] : null
        if (lists.size() == 1 && replacement == null &&
                items.collect { it.getAttribute('itemvalue') } ==
                        userItems.collect { it.getAttribute('itemvalue') } + orderedValues) return
        Element order = lists ? lists.first() : document.createElement('list')
        if (!lists) manager.appendChild(order)
        items.each { it.parentNode.removeChild(it) }
        lists.drop(1).each { manager.removeChild(it) }
        userItems.each { order.appendChild(it) }
        orderedValues.each { String value ->
            Element item = document.createElement('item')
            item.setAttribute('itemvalue', value)
            order.appendChild(item)
        }
        if (replacement != null) manager.setAttribute('selected', "Gradle.${replacement}")
        StringWriter output = new StringWriter()
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(document), new StreamResult(output))
        ServerPluginRuntimeSupport.writeAtomic(workspace.toPath(), output.toString())
    }

    private static List<Element> children(Element parent, String tag) {
        def nodes = parent.childNodes
        (0..<nodes.length).collect { nodes.item(it) }.findAll { it instanceof Element && it.tagName == tag } as List<Element>
    }
}
