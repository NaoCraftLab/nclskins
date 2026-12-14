package com.naocraftlab.skins.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

abstract class MaterializeHistoricalReleaseSourcesTask extends DefaultTask {
    @Internal
    abstract DirectoryProperty getRepositoryDirectory()

    @InputFile
    abstract RegularFileProperty getCatalogFile()

    @InputFile
    abstract RegularFileProperty getVersionFile()

    @Input
    abstract Property<String> getReleaseTag()

    @Input
    abstract Property<String> getHistoricalRef()

    @InputDirectory
    abstract DirectoryProperty getExistingAssetsDirectory()

    @OutputDirectory
    abstract DirectoryProperty getSourcesDirectory()

    @TaskAction
    void materialize() {
        File repository = repositoryDirectory.get().asFile
        String version = CatalogTools.loadVersion(versionFile.get().asFile.toPath())
        if (releaseTag.get() != version) {
            throw new IllegalStateException(
                    "Historical source tag ${releaseTag.get()} differs from configured version ${version}")
        }
        Map currentCatalog = CatalogTools.loadCatalog(repository)
        String ref = historicalRef.get()
        HistoricalReleaseSources.requireReachableRef(repository, ref, version)
        File existing = existingAssetsDirectory.get().asFile
        AssembleReleaseTask.validateExistingAssetSet(existing, currentCatalog, version)

        List<Map> historicalTargets = CatalogTools.unplannedReleaseTargets(currentCatalog, version).findAll { Map target ->
            new File(existing, AssembleReleaseTask.artifactName(target, version)).isFile()
        }
        String pluginName = currentCatalog.serverPlugin.artifact.toString()
                .replace('{pluginVersion}', version)
        boolean includePlugin = new File(existing, pluginName).isFile()
        if (historicalTargets.isEmpty() && !includePlugin) {
            throw new IllegalStateException(
                    'Compatibility backfill requires at least one existing production JAR')
        }

        File output = sourcesDirectory.get().asFile
        if (output.exists() && !output.deleteDir()) {
            throw new IllegalStateException("Could not clean historical source output: ${output}")
        }
        Files.createDirectories(output.toPath())

        File worktree = Files.createTempDirectory('nclskins-historical-source-worktree-').toFile()
        if (!worktree.delete()) {
            throw new IllegalStateException("Could not prepare historical worktree path: ${worktree}")
        }
        boolean worktreeAdded = false
        try {
            ReleaseSelection.git(repository, [
                    'worktree', 'add', '--detach', worktree.absolutePath,
                    ref
            ])
            worktreeAdded = true
            String tagCommit = HistoricalReleaseSources.requireCheckout(
                    repository, worktree, ref, version)
            Map taggedCatalog = CatalogTools.loadCatalog(worktree)
            validateTaggedCatalog(worktree, taggedCatalog)

            List<String> missingHistoricalProduction = historicalProductionNames(taggedCatalog, version, tagCommit)
                    .findAll { String name -> !new File(existing, name).isFile() }
            if (!missingHistoricalProduction.isEmpty()) {
                throw new IllegalStateException(
                        'Existing release is missing historical production JARs: ' +
                                missingHistoricalProduction.sort().join(', '))
            }

            List<File> copied = []
            historicalTargets.each { Map currentTarget ->
                Map taggedTarget = CatalogTools.selectTarget(
                        taggedCatalog, currentTarget.id.toString())
                String expectedProduction = AssembleReleaseTask.artifactName(currentTarget, version)
                if (taggedTarget.releaseEligible != true ||
                        AssembleReleaseTask.artifactName(taggedTarget, version) != expectedProduction) {
                    throw new IllegalStateException(
                            "${currentTarget.id}: tagged target identity differs from existing production")
                }
                buildTaggedTarget(worktree, taggedCatalog, taggedTarget)
                String sourceName = AssembleReleaseTask.sourceArtifactName(taggedTarget, version)
                File source = new File(worktree, "${taggedTarget.path}/build/libs/${sourceName}")
                copied.add(copySource(source, new File(output, sourceName)))
            }
            if (includePlugin) {
                String currentSourceName = currentCatalog.serverPlugin.sourcesArtifact.toString()
                        .replace('{pluginVersion}', version)
                String taggedPluginName = taggedCatalog.serverPlugin.artifact.toString()
                        .replace('{pluginVersion}', version)
                String taggedSourceName = taggedCatalog.serverPlugin.sourcesArtifact.toString()
                        .replace('{pluginVersion}', version)
                if (taggedPluginName != pluginName || taggedSourceName != currentSourceName) {
                    throw new IllegalStateException(
                            'Tagged server plugin artifact identity differs from existing production')
                }
                runGradle(worktree, taggedCatalog.serverPlugin.packaging.buildJdk as int,
                        ['-PnclskinsBuildLogicWorkspace=historical-plugin',
                         '--project-cache-dir', new File(worktree, '.gradle/workspaces/historical-plugin').absolutePath,
                         ':server-plugin:sourcesJar'])
                copied.add(copySource(
                        new File(worktree, "server-plugin/build/libs/${taggedSourceName}"),
                        new File(output, taggedSourceName)))
            }
            HistoricalReleaseSources.writeIndex(output, version, tagCommit, copied)
            HistoricalReleaseSources.verify(
                    output, version, tagCommit, copied.collect { it.name } as Set<String>)
        } catch (Exception error) {
            output.deleteDir()
            throw error
        } finally {
            if (worktreeAdded) {
                try {
                    ReleaseSelection.git(repository, [
                            'worktree', 'remove', '--force', worktree.absolutePath])
                } catch (Exception cleanup) {
                    logger.warn("Could not remove historical source worktree: ${cleanup.message}")
                }
            }
            if (worktree.exists()) worktree.deleteDir()
        }
    }

    static void buildTaggedTarget(File worktree, Map catalog, Map target) {
        File targetDirectory = new File(worktree, target.path.toString())
        File wrapper = TargetRuntime.wrapper(worktree, catalog, target)
        String javaHome = TargetRuntime.resolveJavaHome(target.java.buildJdk as int)
        List<String> arguments = [
                "-PnclskinsSourceGraph=${TargetBuildTask.sourceGraphFingerprint(worktree)}".toString(),
                "-PnclskinsBuildLogicWorkspace=historical-${target.id}".toString(),
                '--project-cache-dir', new File(worktree, ".gradle/workspaces/historical-${target.id}").absolutePath,
                '-p', targetDirectory.absolutePath
        ] + TargetBuildTask.assemblyTasks(target)
        runProcess([wrapper.absolutePath] + arguments, worktree, javaHome,
                "Historical target ${target.id}")
    }

    static List<String> historicalProductionNames(Map catalog, String version, String commit) {
        Map early = catalog.targets.find { it.id == 'fabric-26.4' && it.releaseStage == 'early' }
        if (early == null) {
            return CatalogTools.unplannedReleaseTargets(catalog, version).collect { AssembleReleaseTask.artifactName(it, version) }
        }
        Map commits = [(StandaloneBackfill.VERSION): StandaloneBackfill.COMMIT,
                       '1.3.3': 'bc343d175485e4523c398de27ffd174c69e8d664',
                       '1.4.0-beta.4': '8689f49076371d3fab418f1fc5f3f80fd4069dfa',
                       '1.4.0-beta.5': '8c758108266069acdb6d9a644afa985c88adc226']
        if (!commit || commits[version] != commit || early.releaseEligible != true || early.loader?.id != 'fabric' ||
                early.minecraft != [version: '26.4', epoch: '26.4', compileVersion: '26.4-pre-3',
                                    predicate: '>=26.4-pre.3', runtimeVersion: '26.4-pre.3', minimumRuntimeVersion: '26.4-pre.3'] ||
                early.artifact?.file != 'nclskins-{modVersion}+26.4-fabric.jar' || early.containsKey('compatibility') ||
                early.compileOnlyOptionalReferences != [fancymenu: 'fabric-26.3', waveycapes: 'fabric-26.3']) {
            throw new IllegalArgumentException('Unexpected early release source identity')
        }
        List<Map> historical = [early]
        Map neo = catalog.targets.find { it.id == StandaloneBackfill.TARGET }
        if (neo?.compileOnlyOptionalReferences?.fancymenu == 'neoforge-26.3') {
            if (StandaloneBackfill.supports(version) || neo.releaseEligible != true ||
                    neo.minecraft != [version: '26.4', predicate: '[26.4,)', epoch: '26.4'] ||
                    neo.loader?.id != 'neoforge' || neo.loader.version != '26.4.0.0-beta' ||
                    neo.containsKey('compatibility') || neo.containsKey('releaseStage') ||
                    neo.artifact?.file != 'nclskins-{modVersion}+26.4-neoforge.jar' ||
                    neo.compileOnlyOptionalReferences != [fancymenu: 'neoforge-26.3', waveycapes: 'neoforge-26.3',
                                                          yet_another_config_lib_v3: 'neoforge-26.3'] ||
                    catalog.optionalDependencies.fancymenu.versions['neoforge-26.3'] != 'WZJI2jni' ||
                    catalog.optionalDependencies.waveycapes.artifacts['neoforge-26.3']?.versionId != 'ypIJFpel' ||
                    catalog.optionalDependencies.yet_another_config_lib_v3.versions['neoforge-26.3'] != '3.9.7+26.3-neoforge' ||
                    catalog.optionalDependencies.cpm.versions[neo.id] != 'XcwWaV93' ||
                    catalog.optionalDependencies.cpm.artifacts[neo.id]?.versionId != 'XcwWaV93') {
                throw new IllegalArgumentException('Unexpected historical NeoForge release source identity')
            }
            historical.add(neo)
        }
        Map siblings = catalog + [targets: catalog.targets.findAll { !historical.contains(it) }]
        List selected = CatalogTools.unplannedReleaseTargets(siblings, version)
        catalog.targets.findAll { historical.contains(it) || selected.contains(it) }.collect {
            AssembleReleaseTask.artifactName(it, version)
        }
    }

    static void validateTaggedCatalog(File worktree, Map catalog) {
        Object buildJdk = (catalog.serverPlugin as Map)?.packaging?.buildJdk
        if (!(buildJdk instanceof Number)) {
            throw new IllegalStateException(
                    'Historical catalog has no server plugin build JDK')
        }
        catalog.targets.findAll { it.releaseEligible == true }.each {
            CatalogTools.repositoryRelative(worktree, it.path, 'historical target')
        }
    }

    static void runGradle(File worktree, int javaVersion, List<String> arguments) {
        String javaHome = TargetRuntime.resolveJavaHome(javaVersion)
        runProcess([new File(worktree, 'gradlew').absolutePath] + arguments,
                worktree, javaHome, 'Historical server plugin sources')
    }

    static void runProcess(
            List<String> command, File directory, String javaHome, String description) {
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory)
        builder.redirectErrorStream(true)
        TargetRuntime.configureEnvironment(builder, javaHome)
        Process process = builder.start()
        String output = process.inputStream.getText('UTF-8')
        int exit = process.waitFor()
        if (exit != 0) {
            throw new IllegalStateException(
                    "${description} failed (${exit})\n${output.takeRight(16000)}")
        }
    }

    static File copySource(File source, File destination) {
        if (!HistoricalReleaseSources.safeSourceName(source.name) ||
                !Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("Missing or unsafe historical source artifact: ${source}")
        }
        Files.copy(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        destination
    }
}
