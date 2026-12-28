package com.naocraftlab.skins.buildlogic

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.process.ExecOperations
import org.gradle.process.ExecResult

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipFile

final class CompatibilityHarness {
    private CompatibilityHarness() {}

    static void verify(File root, Map catalog, Map target, String modVersion, boolean developmentOnly = false) {
        List<Map> selected = CatalogTools.targetRuntimeSpecs(target).findAll { it.developmentOnly == developmentOnly }
        if (!selected) throw new IllegalArgumentException("${target.id}: no matching compatibility runtime")
        File directory = new File(root, "build/compatibility-runs/${target.id}")
        File report = new File(directory, developmentOnly ? 'development-verification.json' : 'verification.json')
        java.nio.file.Files.deleteIfExists(report.toPath())
        String expected = sha256(artifact(root, target, modVersion))
        if (developmentOnly) {
            List<String> errors = []
            verifyCompatibilityReport(root, target, modVersion, errors)
            if (errors) throw new IllegalStateException(errors.join('; '))
        }
        List<Map> results = selected.collect { Map runtime ->
            prepareAndResolve(root, catalog, target, modVersion, runtime.minecraftVersion, 'Verification')
        }
        if (results.any { it.sha256 != expected }) {
            throw new IllegalStateException("${target.id}: compatibility runtimes used different production JAR hashes")
        }
        report.parentFile.mkdirs()
        report.setText(JsonOutput.prettyPrint(JsonOutput.toJson([
                schemaVersion: 2,
                target       : target.id,
                artifact     : artifact(root, target, modVersion).canonicalPath,
                sha256       : expected,
                runtimes     : results.collect { [minecraftVersion: it.minecraftVersion, loaderVersion: it.loaderVersion] },
                bindings     : results.collect { [runtimeVersion: it.runtimeVersion, apiVersion: it.apiVersion, sha256: it.sha256] }
        ])) + '\n', StandardCharsets.UTF_8.name())
    }

    static void verifyCompatibilityReport(
            File root, Map target, String version, List<String> errors) {
        if (!(target.compatibility instanceof Map)) return
        File reportFile = new File(root, "build/compatibility-runs/${target.id}/verification.json")
        if (!reportFile.isFile()) {
            errors.add("${target.id}: missing runtime compatibility verification report")
            return
        }
        Map report
        try {
            report = CatalogTools.loadJson(reportFile)
        } catch (Exception error) {
            errors.add("${target.id}: invalid runtime compatibility report: ${error.message}")
            return
        }
        File production = artifact(root, target, version)
        String digest = production.isFile() ? sha256(production) : ''
        List expectedRuntimes = (target.compatibility.minecraftVersions as List).collect { Object mc ->
            [minecraftVersion: mc, loaderVersion: target.compatibility.loaderVersions[mc]]
        }
        List bindings = expectedRuntimes.collect { Map runtime ->
            [runtimeVersion: runtime.minecraftVersion, sha256: digest,
             apiVersion: target.compatibility.apiVersions?.get(runtime.minecraftVersion) ?: target.loader?.apiVersion]
        }
        if (!digest || !(report.schemaVersion instanceof Integer) || report.schemaVersion != 2 || report.bindings != bindings ||
                report.target != target.id || report.artifact != production.canonicalPath ||
                report.sha256 != digest || report.runtimes != expectedRuntimes) {
            errors.add("${target.id}: runtime compatibility report differs from the current production JAR or catalog")
        }
    }

    static void run(
            File root, Map catalog, Map target, String modVersion,
            String minecraftVersion, String kind, boolean dryRun,
            boolean developmentLogging, ExecOperations execOperations) {
        Map result = prepareAndResolve(root, catalog, target, modVersion, minecraftVersion, kind)
        File harness = result.directory as File
        File gameDirectory = RunLayout.modDirectory(root, target, minecraftVersion, kind)
        if (!dryRun && kind == 'Server') {
            RunDirectorySupport.prepareTargetServer(root, catalog, target, minecraftVersion)
            new File(gameDirectory, 'logs/latest.log').delete()
        } else if (!dryRun) {
            RunDirectorySupport.prepareClient(root, catalog, target, minecraftVersion, kind)
        }
        File wrapper = TargetRuntime.wrapper(root, catalog, target)
        List<String> command = [
                wrapper.absolutePath,
                '-p',
                harness.absolutePath,
                '--no-daemon',
                "-PnclskinsBuildLogicWorkspace=${workspace(target, minecraftVersion, kind)}".toString(),
                '--project-cache-dir',
                new File(root, ".gradle/workspaces/${workspace(target, minecraftVersion, kind)}").absolutePath,
                kind == 'LicensedClient' ? 'runClientLicensed' : "run${kind}".toString()]
        if (result.patchedClient) command.add('-PnclskinsPatchedClient=true')
        if (developmentLogging) command.add('-PnclskinsDevLogging=true')
        if (kind == 'Server' && target.loader.id == 'fabric') {
            command.add("--args=--nogui --port ${result.serverPort}".toString())
        }
        if (dryRun) command.add('--dry-run')
        executeInteractive(
                command, root, target, "compatibility ${minecraftVersion} run${kind}", execOperations)
    }

    private static Map prepareAndResolve(
            File root, Map catalog, Map target, String modVersion, String minecraftVersion,
            String kind) {
        Map runtime = CatalogTools.compatibilityRuntime(target, minecraftVersion)
        File production = artifact(root, target, modVersion)
        if (!production.isFile()) {
            throw new IllegalStateException("${target.id}: missing production JAR ${production}; build the target first")
        }
        String before = sha256(production)
        File harness = new File(root, "build/compatibility-runs/${target.id}/${minecraftVersion}/${kind}")
        harness.mkdirs()
        extractAccessRules(production, harness, target)
        new File(harness, 'settings.gradle').setText(settings(target), StandardCharsets.UTF_8.name())
        new File(harness, 'build.gradle').setText(
                buildFile(root, catalog, target, runtime, production), StandardCharsets.UTF_8.name())
        new File(harness, 'gradle.properties').setText(
                'org.gradle.jvmargs=-Xmx2G -Dfile.encoding=UTF-8\norg.gradle.configuration-cache=false\n',
                StandardCharsets.UTF_8.name())
        File wrapper = TargetRuntime.wrapper(root, catalog, target)
        List<String> resolveCommand = [wrapper.absolutePath, '-p', harness.absolutePath, '--no-daemon',
                 "-PnclskinsBuildLogicWorkspace=${workspace(target, minecraftVersion, kind)}".toString(),
                 '--project-cache-dir',
                 new File(root, ".gradle/workspaces/${workspace(target, minecraftVersion, kind)}").absolutePath,
                 'resolveCompatibilityRuntime']
        execute(resolveCommand, root, target, "compatibility ${minecraftVersion} resolution")
        File classpathFile = new File(harness, 'runtime-classpath.txt')
        if (!classpathFile.isFile() || classpathFile.text.isBlank()) {
            throw new IllegalStateException("${target.id}: compatibility ${minecraftVersion} produced no runtime classpath")
        }
        File clientClasspathFile = new File(harness, 'client-runtime-classpath.txt')
        if (!clientClasspathFile.isFile() || clientClasspathFile.text.isBlank() != runtime.standalone) {
            throw new IllegalStateException(
                    "${target.id}: compatibility ${minecraftVersion} unexpected client optional runtime classpath")
        }
        List<File> files = classpathFile.text.trim().split(java.util.regex.Pattern.quote(File.pathSeparator))
                .collect { new File(it).canonicalFile }
        if (files.count { it == production.canonicalFile } != 1 ||
                files.any { it != production.canonicalFile && it.name.startsWith('nclskins-') }) {
            throw new IllegalStateException("${target.id}: unexpected production JAR in resolved classpath")
        }
        List<String> graph = new File(harness, 'runtime-components.txt').readLines('UTF-8')
        ResolvedStack.verify(catalog, target, runtime, graph, files, false)
        List apiModules = []
        if (target.loader.id == 'fabric') {
            verifyFabricClasspath(files, graph, runtime, production)
            apiModules = new File(harness, 'api-modules.txt').readLines('UTF-8')
            ResolvedStack.verifyApiModules(graph, apiModules, false)
        }
        List optional = runtime.standalone ? [] : verifyClientArtifacts(catalog, target, minecraftVersion, clientClasspathFile)
        boolean patchedClient = !runtime.standalone && target.loader.id == 'neoforge' &&
                target.minecraft.version in ['26.2', '26.3', '26.4']
        if (patchedClient) {
            List<File> copies = ['sqlite', 'yacl'].collect { new File(harness, "patched-client/${it}.jar") }
            NeoForgeRuntimeMetadata.patchSqlite(optional[0].toPath(), copies[0].toPath())
            NeoForgeRuntimeMetadata.patchYacl(optional[1].toPath(), copies[1].toPath(),
                    CatalogTools.optionalDependencyVersion(catalog, target, 'yet_another_config_lib_v3'),
                    runtime.minecraftVersion.toString(), runtime.loaderVersion.toString())
            execute(resolveCommand + ['-PnclskinsPatchedClient=true'], root, target,
                    "compatibility ${minecraftVersion} patched classpath resolution")
            optional = copies*.canonicalFile
        }
        ['runClient', 'runClientLicensed', 'runServer'].each { name ->
            List paths = new File(harness, name + '-classpath.txt').readLines('UTF-8').collect { new File(it).canonicalFile }
            if (paths.count { it == production.canonicalFile } != 1 ||
                    (name != 'runServer' && !paths.containsAll(optional))) {
                throw new IllegalStateException("${target.id}: incomplete ${name} classpath")
            }
            LaunchClasspath.verify(catalog, target, runtime, name, paths, optional.take(1), true,
                    apiModules, patchedClient ? optional[1] : null)
        }
        Map abi = CatalogTools.loadJson(new File(root, 'gradle/abi-fingerprints.json'))
        File javap = new File(TargetRuntime.resolveJavaHome(target.java.buildJdk as int), 'bin/javap')
        Map resolvedAbi = AbiVerifier.resolve(catalog, abi, target.id.toString(), classpathFile.text.trim(), javap)
        AbiVerifier.verify(catalog, abi, target.id.toString(), resolvedAbi)
        String after = sha256(production)
        if (before != after) {
            throw new IllegalStateException("${target.id}: production JAR changed during compatibility resolution")
        }
        runtime + [directory: harness, sha256: after, patchedClient: patchedClient]
    }

    static void verifyFabricClasspath(List<File> files, List<String> graph, Map runtime, File production) {
        requireComponent(graph, 'net.fabricmc:fabric-loader', runtime.loaderVersion)
        requireComponent(graph, 'net.fabricmc.fabric-api:fabric-api', runtime.apiVersion)
        if (runtime.standalone && graph.any { it.startsWith('maven.modrinth:') || it.startsWith('dev.isxander:') }) {
            throw new IllegalStateException('Optional dependency in standalone runtime')
        }
        List<String> games = []
        List<File> mods = []
        List<String> loaders = []
        List<String> apis = []
        files.findAll { it.name.endsWith('.jar') }.each { File jar ->
            new ZipFile(jar).withCloseable { zip ->
                def game = zip.getEntry('version.json')
                if (game) games.add(new JsonSlurper().parse(zip.getInputStream(game)).id)
                def entry = zip.getEntry('fabric.mod.json')
                if (!entry) return
                Map mod = new JsonSlurper().parse(zip.getInputStream(entry)) as Map
                ResolvedStack.rejectReferences([mod.id])
                switch (mod.id) {
                    case 'nclskins': mods.add(jar.canonicalFile); break
                    case 'fabricloader': loaders.add(mod.version); break
                    case 'fabric-api': apis.add(mod.version); break
                    default:
                        if (runtime.standalone && mod.id != 'mixinextras' && !mod.id.toString().startsWith('fabric-')) {
                            throw new IllegalStateException("Unexpected mod in standalone runtime: ${mod.id}")
                        }
                }
            }
        }
        if (games != [runtime.minecraftVersion] || mods != [production.canonicalFile] ||
                loaders != [runtime.loaderVersion] || apis != [runtime.apiVersion]) {
            throw new IllegalStateException("Resolved Fabric JARs differ from ${runtime.minecraftVersion}: " +
                    "game=${games}, production=${mods.size()}, loader=${loaders}, api=${apis}")
        }
    }

    static void requireComponent(List<String> graph, String module, String version) {
        List selected = graph.findAll { it.startsWith(module + ':') }
        if (selected != [module + ':' + version]) {
            throw new IllegalStateException("Expected ${module}:${version}, resolved ${selected}")
        }
    }

    private static List<File> verifyClientArtifacts(Map catalog, Map target, String minecraftVersion, File clientClasspathFile) {
        List<File> clientArtifacts = clientClasspathFile.text.trim()
                .split(java.util.regex.Pattern.quote(File.pathSeparator))
                .collect { new File(it) }
        Map sqlite = CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc')
        List<File> sqliteArtifacts = clientArtifacts.findAll { it.length() == (sqlite.size as long) }
        if (sqliteArtifacts.size() != 1) {
            throw new IllegalStateException(
                    "${target.id}: compatibility ${minecraftVersion} did not resolve exactly one SQLite artifact")
        }
        ExternalArtifactIntegrity.verify(sqliteArtifacts.first(), sqlite)
        if (clientArtifacts.size() != 2) throw new IllegalStateException("${target.id}: wrong client optional count")
        (sqliteArtifacts + (clientArtifacts - sqliteArtifacts)).collect { it.canonicalFile }
    }

    private static String settings(Map target) {
        String repositories = target.loader.id == 'fabric'
                ? "maven { url = 'https://maven.fabricmc.net/' }"
                : "maven { url = 'https://maven.neoforged.net/releases' }"
        """pluginManagement {
    repositories {
        ${repositories}
        gradlePluginPortal()
        mavenCentral()
    }
}
rootProject.name = 'nclskins-${target.id}-compatibility'
"""
    }

    static String buildFile(File root, Map catalog, Map target, Map runtime, File production) {
        String launchScript = new File(root, 'gradle/launch-classpaths.gradle').canonicalPath.replace('\\', '\\\\').replace("'", "\\'")
        String inventory = """['runClient', 'runClientLicensed', 'runServer'].each { name ->
            file(name + '-classpath.txt').text = nclskinsLaunchFiles('${target.loader.id}', name)*.canonicalPath.join('\\n')
        }"""
        String escapedJar = production.canonicalPath.replace('\\', '\\\\').replace("'", "\\'")
        String yaclVersion = runtime.standalone ? null : CatalogTools.optionalDependencyVersion(
                catalog, target, 'yet_another_config_lib_v3')
        Map sqlite = runtime.standalone ? null : CatalogTools.optionalDevelopmentArtifact(catalog, target, 'sqlite_jdbc')
        String optional = runtime.standalone ? '' : """add(nclskinsClientOptionalRuntime.name, 'dev.isxander:yet-another-config-lib:${yaclVersion}')
    add(nclskinsClientOptionalRuntime.name, '${sqlite.coordinate}')"""
        Map<String, String> runDirectories = [
                client: RunLayout.modDirectory(root, target, runtime.minecraftVersion.toString(), 'Client')
                        .canonicalPath,
                licensed: RunLayout.modDirectory(root, target, runtime.minecraftVersion.toString(), 'LicensedClient')
                        .canonicalPath,
                server: RunLayout.modDirectory(root, target, runtime.minecraftVersion.toString(), 'Server')
                        .canonicalPath
        ].collectEntries { String key, String value ->
            [(key): value.replace('\\', '\\\\').replace("'", "\\'")]
        }
        List<String> clientArguments = CatalogTools.clientArguments(catalog)
        String licensedProfile = CatalogTools.licensedClientProfile(
                catalog, target.loader.id.toString())
        if (target.loader.id == 'fabric') {
            String fabricLogging = new File(root, 'gradle/logging/fabric-dev-log4j.xml')
                    .canonicalPath.replace('\\', '\\\\').replace("'", "\\'")
            return """plugins {
    id 'net.fabricmc.fabric-loom' version '${catalog.plugins.loom}'
}
loom {
    accessWidenerPath = file('src/main/resources/${target.metadata.accessWidener}')
    if (providers.gradleProperty('nclskinsDevLogging').map { it == 'true' }.getOrElse(false)) {
        log4jConfigs.from(file('${fabricLogging}'))
    }
    runs {
        client {
            runDir '${runDirectories.client}'
            programArgs ${groovyStringList(clientArguments)}
        }
        clientLicensed {
            client()
            runDir '${runDirectories.licensed}'
            mainClass.set('net.covers1624.devlogin.DevLogin')
            property 'devlogin.launch_target', 'net.fabricmc.loader.impl.launch.knot.KnotClient'
            property 'devlogin.launch_profile', '${licensedProfile}'
            property 'devlogin.storage', new File(System.getProperty('user.home'),
                    '.devlogin/${licensedProfile}').absolutePath
        }
        server {
            runDir '${runDirectories.server}'
        }
    }
}
tasks.named('runServer', JavaExec) {
    standardInput = System.in
}
tasks.matching { it.name in ['runClient', 'runClientLicensed'] }.configureEach {
    doFirst {
        file('build/classes/java/main').mkdirs()
    }
}
repositories {
    maven { url = 'https://maven.covers1624.net/' }
    maven { url = 'https://maven.fabricmc.net/' }
    maven { url = 'https://maven.isxander.dev/releases' }
    maven { url = 'https://api.modrinth.com/maven' }
    mavenCentral()
}
def nclskinsClientOptionalRuntime = configurations.create('nclskinsClientOptionalRuntime') {
    canBeConsumed = false
    canBeResolved = true
    transitive = false
}
dependencies {
    minecraft 'com.mojang:minecraft:${runtime.minecraftVersion}'
    implementation 'net.fabricmc:fabric-loader:${runtime.loaderVersion}'
    implementation 'net.fabricmc.fabric-api:fabric-api:${runtime.apiVersion}'
    ${runtime.standalone ? '' : "localRuntime 'maven.modrinth:modmenu:${runtime.modMenuVersion ?: target.loader.modMenuVersion}'"}
    localRuntime 'net.covers1624:DevLogin:${catalog.plugins.devLogin}'
    ${optional}
    runtimeOnly files('${escapedJar}')
}
tasks.matching { it.name in ['runClient', 'runClientLicensed'] }.configureEach {
    systemProperty 'nclskins.devDataRoot', new File(System.getProperty('user.home'), 'Applications/nclskins').absolutePath
    classpath(nclskinsClientOptionalRuntime)
}
apply from: '${launchScript}'
tasks.register('resolveCompatibilityRuntime') {
    doLast {
        ${inventory}
        file('api-modules.txt').text = nclskinsFabricApiModules('${runtime.apiVersion}').join('\\n')
        configurations.runtimeClasspath.resolve()
        file('runtime-components.txt').text = configurations.runtimeClasspath.incoming.resolutionResult.allComponents
                .collect { it.moduleVersion?.toString() }.findAll().sort().join('\\n')
        file('runtime-classpath.txt').text = configurations.runtimeClasspath.asPath
        file('client-runtime-classpath.txt').text = nclskinsClientOptionalRuntime.asPath
        if (!file('${escapedJar}').isFile()) throw new GradleException('Missing production JAR')
    }
}
"""
        }
        """plugins {
    id 'java-library'
    id 'net.neoforged.moddev' version '${catalog.plugins.modDevGradle}'
}
repositories {
    maven { url = 'https://maven.neoforged.net/releases' }
    maven { url = 'https://maven.isxander.dev/releases' }
    maven { url = 'https://api.modrinth.com/maven' }
    mavenCentral()
}
def nclskinsClientOptionalRuntime = configurations.create('nclskinsClientOptionalRuntime') {
    canBeConsumed = false
    canBeResolved = true
    transitive = false
}
neoForge {
    accessTransformers.from('src/main/resources/${target.metadata.accessTransformer}')
    enable {
        version = '${runtime.loaderVersion}'
        disableRecompilation = true
    }
    runs {
        configureEach {
            if (providers.gradleProperty('nclskinsDevLogging').map { it == 'true' }.getOrElse(false)) {
                logLevel = org.slf4j.event.Level.DEBUG
                systemProperty 'forge.logging.console.level', 'debug'
                systemProperty 'forge.logging.file.level', 'debug'
            }
        }
        client {
            client()
            gameDirectory = file('${runDirectories.client}')
            ${clientArguments.collect { "programArgument '${it}'" }.join('\n            ')}
        }
        clientLicensed {
            client()
            gameDirectory = file('${runDirectories.licensed}')
            devLogin = true
            systemProperty 'devlogin.launch_profile', '${licensedProfile}'
            systemProperty 'devlogin.storage', new File(System.getProperty('user.home'),
                    '.devlogin/${licensedProfile}').absolutePath
        }
        server {
            server()
            gameDirectory = file('${runDirectories.server}')
            programArgument '--nogui'
            programArgument '--port'
            programArgument '${runtime.serverPort}'
        }
    }
}
tasks.named('runServer', JavaExec) {
    standardInput = System.in
}
dependencies {
    runtimeOnly files('${escapedJar}')
    ${optional}
}
tasks.matching { it.name in ['runClient', 'runClientLicensed'] }.configureEach {
    systemProperty 'nclskins.devDataRoot', new File(System.getProperty('user.home'), 'Applications/nclskins').absolutePath
    if (providers.gradleProperty('nclskinsPatchedClient').getOrElse('false') == 'true') {
        classpath(files('patched-client/sqlite.jar', 'patched-client/yacl.jar'))
    } else {
        classpath(nclskinsClientOptionalRuntime)
    }
}
apply from: '${launchScript}'
tasks.register('resolveCompatibilityRuntime') {
    dependsOn tasks.named('createMinecraftArtifacts')
    doLast {
        ${inventory}
        configurations.runtimeClasspath.resolve()
        file('runtime-components.txt').text = configurations.runtimeClasspath.incoming.resolutionResult.allComponents
                .collect { it.moduleVersion?.toString() }.findAll().sort().join('\\n')
        file('runtime-classpath.txt').text = configurations.runtimeClasspath.asPath
        file('client-runtime-classpath.txt').text = nclskinsClientOptionalRuntime.asPath
        if (!file('${escapedJar}').isFile()) throw new GradleException('Missing production JAR')
    }
}
"""
    }

    private static void extractAccessRules(File production, File harness, Map target) {
        String path = target.loader.id == 'fabric'
                ? target.metadata.accessWidener.toString()
                : target.metadata.accessTransformer.toString()
        File output = new File(harness, "src/main/resources/${path}")
        output.parentFile.mkdirs()
        new ZipFile(production).withCloseable { ZipFile archive ->
            def entry = archive.getEntry(path)
            if (entry == null) throw new IllegalStateException("${target.id}: production JAR lacks ${path}")
            output.bytes = archive.getInputStream(entry).bytes
        }
    }

    private static String groovyStringList(List<String> values) {
        values.collect { "'${it}'" }.join(', ')
    }

    private static String workspace(Map target, String minecraftVersion, String kind) {
        'harness-' + IdeaRunConfigurations.buildLogicWorkspace(target, minecraftVersion,
                kind == 'Verification' ? 'Client' : kind) +
                (kind == 'Verification' ? '-verification' : '')
    }

    private static File artifact(File root, Map target, String modVersion) {
        String name = target.artifact.file.toString().replace('{modVersion}', modVersion)
        new File(root, "${target.path}/build/libs/${name}")
    }

    private static String sha256(File file) {
        MessageDigest digest = MessageDigest.getInstance('SHA-256')
        file.withInputStream { input ->
            byte[] buffer = new byte[8192]
            int count
            while ((count = input.read(buffer)) >= 0) {
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        digest.digest().collect { String.format('%02x', it & 0xff) }.join()
    }

    private static void execute(List<String> command, File root, Map target, String label) {
        String javaHome = TargetRuntime.resolveJavaHome(target.java.buildJdk as int)
        ProcessBuilder builder = new ProcessBuilder(command).directory(root).inheritIO()
        TargetRuntime.configureEnvironment(builder, javaHome)
        Process process = builder.start()
        int exit = process.waitFor()
        if (exit != 0) throw new IllegalStateException("${target.id}: ${label} failed (${exit})")
    }

    private static void executeInteractive(
            List<String> command, File root, Map target, String label,
            ExecOperations execOperations) {
        String javaHome = TargetRuntime.resolveJavaHome(target.java.buildJdk as int)
        String path = new File(javaHome, 'bin').absolutePath + File.pathSeparator +
                (System.getenv('PATH') ?: '')
        ExecResult result = execOperations.exec {
            commandLine command
            workingDir root
            environment 'JAVA_HOME', javaHome
            environment 'PATH', path
            standardInput = System.in
            standardOutput = System.out
            errorOutput = System.err
            ignoreExitValue = true
        }
        int exit = result.exitValue
        if (exit != 0) throw new IllegalStateException("${target.id}: ${label} failed (${exit})")
    }
}
