package com.naocraftlab.skins.buildlogic

import groovy.json.JsonOutput
import groovy.json.JsonSlurper

import javax.imageio.ImageIO
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.regex.Pattern

final class CatalogTools {
    private static final java.util.regex.Pattern MINECRAFT_RUNTIME_VERSION =
            java.util.regex.Pattern.compile(
                    '^(?:0|[1-9][0-9]*)(?:\\.(?:0|[1-9][0-9]*)){1,2}$')
    static final Set<String> REQUIRED_CAPABILITIES = [
        'gui', 'guiCapeMaterial', 'textures', 'preview', 'appearance', 'loaderScreen', 'session',
        'clientExecutor', 'filePicker', 'bundledSkin', 'currentAppearance',
        'updateNotification', 'skinExtensionEnvironment',
        'serverSignal', 'serverSignalReceiver', 'serverProfileVerification',
        'serverProfileMutation', 'serverTracking', 'serverPlayerInfoPublication',
        'serverLoader'
    ] as Set
    static final Set<String> EXTERNAL_ABI_CAPABILITIES = ['updateNotification'] as Set
    static final Set<String> REQUIRED_TARGET_KEYS = [
        'id', 'path', 'minecraft', 'loader', 'java', 'development', 'gradleFamily',
        'sourceLayout', 'capabilities', 'metadata', 'artifact', 'epochProfile',
        'loaderProfile', 'integrationProfile', 'buildProfile', 'releaseEligible'
    ] as Set
    static final Set<String> TARGET_KEYS = REQUIRED_TARGET_KEYS + ['compatibility', 'compileOnlyOptionalReferences'] as Set
    private static final Set<String> FABRIC_REFERENCE_MODS = ['fancymenu', 'waveycapes'] as Set
    private static final Set<String> COMPILE_REFERENCE_MODS = FABRIC_REFERENCE_MODS + ['yet_another_config_lib_v3']
    static final Set<String> MOD_KEYS = [
            'id', 'name', 'group', 'license', 'localization', 'descriptions', 'contact', 'links', 'platforms',
            'authors', 'icon', 'iconBlur'
    ] as Set
    static final Pattern VERSION_PATTERN = Pattern.compile(
        '^(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)' +
        '(?:-(?:alpha|beta)\\.[1-9][0-9]*)?$')
    static final Pattern UUID_PATTERN = Pattern.compile(
            '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$')
    static final Pattern PARCHMENT_VERSION_PATTERN = Pattern.compile(
            '^[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}(?:-nightly-SNAPSHOT)?$')
    static final Pattern PARCHMENT_ARTIFACT_VERSION_PATTERN = Pattern.compile(
            '^[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}' +
                    '(?:-nightly-[0-9]{8}\\.[0-9]{6}-[1-9][0-9]*)?$')

    static Map loadCatalog(File repositoryRoot) {
        def value = new JsonSlurper().parse(new File(repositoryRoot, 'gradle/targets.json'))
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException('gradle/targets.json must contain an object')
        }
        materialize(value) as Map
    }

    static Map loadCatalog(Path repositoryRoot) {
        loadCatalog(repositoryRoot.toFile())
    }

    static Map loadJson(File file) {
        def value = new JsonSlurper().parse(file)
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("${file} must contain an object")
        }
        materialize(value) as Map
    }

    static Map loadJson(Path file) {
        loadJson(file.toFile())
    }

    static Object materialize(Object value) {
        if (value instanceof Map) {
            Map copy = new LinkedHashMap()
            (value as Map).each { Object key, Object entry -> copy[key] = materialize(entry) }
            return copy
        }
        if (value instanceof List) {
            return (value as List).collect { materialize(it) }
        }
        value
    }

    static String loadVersion(File repositoryRoot) {
        parseVersion(new File(repositoryRoot, 'gradle/version.properties'))
    }

    static String loadVersion(Path path) {
        File file = path.toFile()
        parseVersion(file.name == 'version.properties' ? file : new File(file, 'gradle/version.properties'))
    }

    private static String parseVersion(File file) {
        List<String> lines = file
            .readLines(StandardCharsets.UTF_8.name())
            .collect { it.trim() }
            .findAll { it && !it.startsWith('#') }
        if (lines.size() != 1 || !lines[0].startsWith('modVersion=')) {
            throw new IllegalArgumentException('gradle/version.properties must define exactly modVersion')
        }
        String version = lines[0].substring('modVersion='.length()).trim()
        if (!VERSION_PATTERN.matcher(version).matches()) {
            throw new IllegalArgumentException("unsupported modVersion: ${version}")
        }
        version
    }

    static Map selectTarget(Map catalog, String targetId) {
        List selected = (catalog.targets as List).findAll { it.id == targetId }
        if (selected.size() != 1) {
            throw new IllegalArgumentException("unknown target: ${targetId}")
        }
        selected[0] as Map
    }

    static String minecraftCompileVersion(Map target) {
        Object raw = (target.minecraft as Map).compileVersion
        raw == null ? target.minecraft.version.toString() : raw.toString()
    }

    static String minecraftExperimentalRuntimeVersion(String minecraft, String compileVersion) {
        def match = compileVersion =~ /${java.util.regex.Pattern.quote(minecraft)}-(snapshot|pre|rc)-([0-9]+)/
        if (!match.matches()) {
            return null
        }
        String phase = match.group(1) == 'snapshot' ? 'alpha' : match.group(1)
        "${minecraft}-${phase}.${match.group(2)}".toString()
    }

    static boolean stableMinecraftVersion(Object value) {
        value instanceof String && MINECRAFT_RUNTIME_VERSION.matcher(value).matches()
    }

    static List<String> stableGameVersions(Map target) {
        if (!(target.minecraft instanceof Map) ||
                !(target.loader instanceof Map) ||
                !(target.id instanceof String)) {
            throw new IllegalArgumentException('native target identity is malformed')
        }
        String baseline = (target.minecraft as Map).version?.toString()
        String expectedId = "${(target.loader as Map).id}-${baseline}".toString()
        if (!stableMinecraftVersion(target.minecraft.version) ||
                target.id != expectedId) {
            throw new IllegalArgumentException("${target.id}: native target identity is inconsistent")
        }
        if (target.containsKey('releaseStage') || target.minecraft.containsKey('compileVersion') ||
                target.minecraft.containsKey('runtimeVersion') || target.minecraft.containsKey('minimumRuntimeVersion')) {
            throw new IllegalArgumentException("${target.id}: experimental Minecraft cannot enter publication")
        }
        if (!target.containsKey('compatibility')) {
            return [baseline].asImmutable()
        }
        if (!(target.compatibility instanceof Map) ||
                !((target.compatibility as Map).minecraftVersions instanceof List)) {
            throw new IllegalArgumentException(
                    "${target.id}: native runtime compatibility is malformed")
        }
        List rawVersions = (target.compatibility as Map).minecraftVersions as List
        if (rawVersions.isEmpty() || rawVersions.any { !stableMinecraftVersion(it) }) {
            throw new IllegalArgumentException(
                    "${target.id}: native runtime versions must be exact Minecraft versions")
        }
        List<String> runtimeVersions = rawVersions.collect { it.toString() }
        if (runtimeVersions.size() != runtimeVersions.toSet().size()) {
            throw new IllegalArgumentException(
                    "${target.id}: native runtime versions must be unique")
        }
        if (runtimeVersions.first() != baseline) {
            throw new IllegalArgumentException(
                    "${target.id}: native runtime versions must start with ${baseline}")
        }
        if (runtimeVersions.drop(1).any { !familyPatch(baseline, it) }) {
            throw new IllegalArgumentException("${target.id}: native runtime version outside the patch family")
        }
        runtimeVersions.asImmutable()
    }

    static List<Map> historicalTargets(Map catalog) {
        (catalog.targets as List<Map>).findAll { Map target ->
            if (target.releaseEligible != true) return false
            stableGameVersions(target)
            validateOptionalCompileReferences(catalog, target)
            true
        }
    }

    static List<Map> releaseTargets(Map catalog, String version = null) {
        List<Map> targets = historicalTargets(catalog)
        targets.findAll { it.id == StandaloneBackfill.TARGET }.each { Map target ->
            Map refs = catalog.optionalDependencies
            String donor = 'neoforge-26.3'
            if (version == StandaloneBackfill.VERSION ? refs.cpm.versions[donor] != 'bl0g58z6' :
                    refs.cpm.versions[target.id] != 'XcwWaV93') {
                throw new IllegalArgumentException("${target.id}: unapproved CPM publication reference")
            }
            if (refs.fancymenu.versions[donor] != 'WZJI2jni' ||
                    refs.waveycapes.artifacts[donor].versionId != 'ypIJFpel' ||
                    refs.yet_another_config_lib_v3.versions[donor] != '3.9.7+26.3-neoforge') {
                throw new IllegalArgumentException("${target.id}: compile-only publication references changed")
            }
        }
        targets
    }

    static boolean nativeUpdateEndpoint(Map target, String version) {
        if (target.releaseEligible != true || target.containsKey('releaseStage') ||
                target.minecraft.containsKey('compileVersion')) return false
        stableGameVersions(target)
        true
    }

    static List<Map> unplannedReleaseTargets(Map catalog, String version) {
        releaseTargets(catalog, version).findAll { target ->
            version != StandaloneBackfill.VERSION || target.id != StandaloneBackfill.TARGET
        }
    }

    static String optionalCompileTargetId(Map catalog, Map target, String dependency) {
        Map references = validateOptionalCompileReferences(catalog, target)
        references[dependency] instanceof String ? references[dependency] : target.id.toString()
    }

    private static Map validateOptionalCompileReferences(Map catalog, Map target) {
        boolean finalized = target.id in ['fabric-26.4', 'neoforge-26.4'] && minecraftCompileVersion(target) == '26.4'
        if (finalized && (!(target.compileOnlyOptionalReferences instanceof Map) || target.compileOnlyOptionalReferences.keySet() !=
                (target.loader.id == 'fabric' ? FABRIC_REFERENCE_MODS : COMPILE_REFERENCE_MODS))) {
            throw new IllegalArgumentException("${target.id}: incomplete isolated compile references")
        }
        if (!target.containsKey('compileOnlyOptionalReferences')) return [:]
        Object raw = target.compileOnlyOptionalReferences
        boolean fabric = target.id == 'fabric-26.4' && target.loader?.id == 'fabric' &&
                (minecraftCompileVersion(target) == '26.4' || (target.releaseEligible == false &&
                        minecraftExperimentalRuntimeVersion('26.4', minecraftCompileVersion(target)) != null))
        boolean neoForge = target.id == 'neoforge-26.4' && target.loader?.id == 'neoforge' &&
                minecraftCompileVersion(target) == '26.4' && target.loader.version ==~ /26\.4\.0\.\d+-beta/ &&
                raw instanceof Map && raw.keySet() == COMPILE_REFERENCE_MODS
        if (!(raw instanceof Map) || !raw || !(fabric || neoForge) ||
                !(fabric ? FABRIC_REFERENCE_MODS : COMPILE_REFERENCE_MODS).containsAll(raw.keySet())) {
            throw new IllegalArgumentException("${target.id}: optional compile references require an admitted target and recognized mods")
        }
        Map optional = catalog.optionalDependencies as Map
        if (!optional.cpm?.versions?.get(target.id) ||
                !(optional.cpm?.artifacts?.get(target.id) instanceof Map) ||
                optional.cpm.artifacts[target.id].versionId != optional.cpm.versions[target.id]) {
            throw new IllegalArgumentException("${target.id}: exact CPM input required")
        }
        raw.each { String dependency, Object donorId ->
            Map pins = dependency == 'waveycapes' ? optional.waveycapes?.artifacts as Map
                    : optional[dependency]?.versions as Map
            if (finalized && dependency != 'waveycapes') {
                String exact = dependency == 'fancymenu' ? (fabric ? 'cLOj8Pui' : 'j0Hjzfa2') : '3.9.12+26.4-neoforge'
                if (donorId != [exact: exact] || pins?.get(target.id) != exact) {
                    throw new IllegalArgumentException("${target.id}: expected exact ${dependency} compile reference")
                }
            } else {
                if (!(donorId instanceof String) || donorId != "${target.loader.id}-26.3") {
                    throw new IllegalArgumentException("${target.id}: invalid ${dependency} compile reference donor")
                }
                Map donor = selectTarget(catalog, donorId.toString())
                if (donor.loader?.id != target.loader.id || donor.releaseEligible != true
                        || donor.containsKey('compileOnlyOptionalReferences') || !pins?.get(donorId)
                        || pins.containsKey(target.id)) {
                    throw new IllegalArgumentException("${target.id}: ambiguous or incompatible ${dependency} compile reference donor")
                }
            }
            if (dependency == 'fancymenu' &&
                    (optional.fancymenu?.runtimeArtifacts?.get(target.id) != [] ||
                    !optional.fancymenu?.runtimeUnavailableTargets?.contains(target.id))) {
                throw new IllegalArgumentException("${target.id}: FancyMenu compile reference cannot have runtime artifacts")
            }
        }
        raw as Map
    }

    static Map withCapabilityProbe(Map catalog, Map target, String rawOverride) {
        if (!(rawOverride instanceof String) || !rawOverride.contains('=')) {
            throw new IllegalArgumentException(
                    'nclskinsCapabilityProbe must use <capability>=<implementation>')
        }
        int separator = rawOverride.indexOf('=')
        String capability = rawOverride.substring(0, separator)
        String implementation = rawOverride.substring(separator + 1)
        if (!REQUIRED_CAPABILITIES.contains(capability) || implementation.isBlank()) {
            throw new IllegalArgumentException("invalid capability probe '${rawOverride}'")
        }
        Set<String> compatibleImplementations = (catalog.targets as List)
                .findAll { it instanceof Map }
                .collect { (it.capabilities as Map)[capability]?.toString() }
                .findAll { it != null }
                .toSet()
        if (!compatibleImplementations.contains(implementation)) {
            throw new IllegalArgumentException(
                    "${implementation} is not declared for capability ${capability}")
        }
        Map probed = materialize(target) as Map
        probed.capabilities[capability] = implementation
        probed
    }

    static Map catalogWithCapabilityProbe(Map catalog, String targetId, String rawOverride) {
        Map copy = materialize(catalog) as Map
        int index = (copy.targets as List).findIndexOf { it.id == targetId }
        if (index < 0) {
            throw new IllegalArgumentException("unknown target: ${targetId}")
        }
        (copy.targets as List)[index] = withCapabilityProbe(
                copy, (copy.targets as List)[index] as Map, rawOverride)
        copy
    }

    static List<String> clientArguments(Map catalog) {
        if (!(catalog.development instanceof Map) ||
                ((catalog.development as Map).keySet() as Set) !=
                ['clientUuid', 'licensedProfiles', 'loggingProfiles', 'operators'] as Set) {
            throw new IllegalArgumentException(
                    'development must define exactly clientUuid, licensedProfiles, loggingProfiles, and operators')
        }
        Map development = catalog.development as Map
        Object rawUuid = development.clientUuid
        if (!(rawUuid instanceof String) || !UUID_PATTERN.matcher(rawUuid as String).matches()) {
            throw new IllegalArgumentException('development.clientUuid must be a canonical lowercase UUID')
        }
        ['--uuid', rawUuid as String]
    }

    static List<Map> developmentOperators(Map catalog) {
        clientArguments(catalog)
        Object raw = (catalog.development as Map).operators
        if (!(raw instanceof List) || (raw as List).size() != 2) {
            throw new IllegalArgumentException('development.operators must define exactly two operators')
        }
        List<Map> operators = (raw as List).collect { Object entry ->
            if (!(entry instanceof Map) || ((entry as Map).keySet() as Set) !=
                    ['uuid', 'name', 'level', 'bypassesPlayerLimit'] as Set) {
                throw new IllegalArgumentException('development operator keys differ from schema')
            }
            Map operator = entry as Map
            if (!(operator.uuid instanceof String) ||
                    !UUID_PATTERN.matcher(operator.uuid.toString()).matches() ||
                    !(operator.name instanceof String) ||
                    !(operator.name.toString() ==~ /[A-Za-z0-9_]{3,16}/) ||
                    operator.level != 4 || operator.bypassesPlayerLimit != false) {
                throw new IllegalArgumentException('development operator is invalid')
            }
            operator
        }
        if (operators*.uuid.toSet().size() != operators.size() ||
                operators*.name.collect { it.toString().toLowerCase(Locale.ROOT) }.toSet().size() !=
                operators.size()) {
            throw new IllegalArgumentException('development operators must have unique UUIDs and names')
        }
        operators.asImmutable()
    }

    static String licensedClientProfile(Map catalog, Object rawLoader) {
        clientArguments(catalog)
        String loader = rawLoader.toString()
        Map profiles = (catalog.development as Map).licensedProfiles as Map
        if ((profiles.keySet() as Set) != ['fabric', 'forge', 'neoforge'] as Set ||
                profiles.any { Object key, Object value ->
                    !(value instanceof String) || !(value ==~ /[a-z][a-z0-9-]{2,63}/)
                }) {
            throw new IllegalArgumentException(
                    'development.licensedProfiles must map fabric, forge, and neoforge to safe profile labels')
        }
        if (profiles.fabric == profiles.forge || profiles.forge != profiles.neoforge) {
            throw new IllegalArgumentException(
                    'development.licensedProfiles must separate Fabric and share one Forge-family profile')
        }
        Object profile = profiles[loader]
        if (profile == null) {
            throw new IllegalArgumentException("unsupported licensed client loader: ${loader}")
        }
        profile.toString()
    }

    static void validateLoggingProfiles(Map catalog) {
        Map profiles = ((catalog.development as Map).loggingProfiles) as Map
        if ((profiles?.keySet() as Set) != ['loaders', 'serverKernels', 'proxies'] as Set ||
                ((profiles.loaders as Map)?.keySet() as Set) !=
                        ['fabric', 'forge', 'neoforge'] as Set ||
                ((profiles.serverKernels as Map)?.keySet() as Set) !=
                        ['craftbukkit', 'spigot', 'paper', 'purpur', 'folia', 'canvas'] as Set ||
                ((profiles.proxies as Map)?.keySet() as Set) !=
                        ['velocity', 'bungeecord'] as Set ||
                profiles.values().any { !(it instanceof Map) ||
                        (it as Map).values().any { value ->
                            !(value instanceof String) || !(value ==~ /[a-z][a-z0-9-]{2,63}/)
                        } }) {
            throw new IllegalArgumentException(
                    'development.loggingProfiles must exhaustively map loaders, server kernels, and proxies')
        }
    }

    static String repositoryRelative(File repositoryRoot, Object rawPath, String label) {
        if (!(rawPath instanceof String) || rawPath.isEmpty()) {
            throw new IllegalArgumentException("${label} must be a non-empty repository-relative path")
        }
        Path candidate = Path.of(rawPath as String)
        if (candidate.isAbsolute() || candidate.any { it.toString() == '..' }) {
            throw new IllegalArgumentException("${label} must be repository-relative without '..': ${rawPath}")
        }
        Path root = repositoryRoot.toPath().toRealPath()
        Path resolved = root.resolve(candidate).normalize()
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("${label} escapes the repository: ${rawPath}")
        }
        root.relativize(resolved).toString().replace(File.separatorChar, '/' as char)
    }

    static Map capabilityDeclaration(Map catalog, String implementationId) {
        Object raw = (catalog.capabilityImplementations as Map)[implementationId]
        if (!(raw instanceof Map) || (raw as Map).keySet() as Set != ['bundle', 'abiImplementation'] as Set) {
            throw new IllegalArgumentException("${implementationId}: invalid capability implementation declaration")
        }
        Map declaration = raw as Map
        if (!(declaration.bundle instanceof String) || !declaration.bundle ||
            !(declaration.abiImplementation instanceof String) || !declaration.abiImplementation) {
            throw new IllegalArgumentException("${implementationId}: capability declaration values must be non-empty")
        }
        declaration
    }

    static List<String> resolveBundleOrder(Map catalog, Collection<String> roots) {
        Map bundles = catalog.sourceBundles as Map
        List<String> resolved = []
        Set<String> visited = [] as Set
        List<String> visiting = []
        Closure<Void> visit
        visit = { String id ->
            if (visited.contains(id)) {
                return
            }
            if (visiting.contains(id)) {
                List<String> cycle = visiting.subList(visiting.indexOf(id), visiting.size()) + id
                throw new IllegalArgumentException('source bundle dependency cycle: ' + cycle.join(' -> '))
            }
            Object raw = bundles[id]
            if (!(raw instanceof Map)) {
                throw new IllegalArgumentException("missing source bundle '${id}'")
            }
            Map bundle = raw as Map
            if (!(bundle.side in ['common', 'client']) || !(bundle.requires instanceof List)) {
                throw new IllegalArgumentException("${id}: invalid source bundle side or requirements")
            }
            visiting.add(id)
            (bundle.requires as List).each { Object requiredRaw ->
                if (!(requiredRaw instanceof String) || !requiredRaw) {
                    throw new IllegalArgumentException("${id}: requires entries must be non-empty strings")
                }
                Object required = bundles[requiredRaw]
                if (!(required instanceof Map)) {
                    throw new IllegalArgumentException("${id}: missing required source bundle '${requiredRaw}'")
                }
                if (bundle.side == 'common' && (required as Map).side == 'client') {
                    throw new IllegalArgumentException("${id}: common bundle cannot require client bundle '${requiredRaw}'")
                }
                visit(requiredRaw as String)
            }
            visiting.remove(visiting.size() - 1)
            visited.add(id)
            resolved.add(id)
        }
        roots.each { visit(it) }
        resolved
    }

    static Map resolveTargetSources(File repositoryRoot, Map catalog, Map target) {
        List<String> roots = (catalog.baseBundles as List).collect { it.toString() }
        roots.add(accessBundle(catalog, target))
        roots.add(clientProviderBundle(catalog, target))
        (target.capabilities as Map).values().each {
            roots.add(capabilityDeclaration(catalog, it.toString()).bundle.toString())
        }
        List<String> order = resolveBundleOrder(catalog, roots)
        List<String> common = []
        List<String> client = []
        List<String> resources = []
        Map<String, String> owners = [:]
        order.each { String id ->
            Map bundle = (catalog.sourceBundles as Map)[id] as Map
            List<String> destination = bundle.side == 'common' ? common : client
            (bundle.java as List).eachWithIndex { Object raw, int index ->
                String path = repositoryRelative(repositoryRoot, raw, "${id}.java[${index}]")
                String previous = owners.putIfAbsent(path, bundle.side.toString())
                if (previous != null && previous != bundle.side) {
                    throw new IllegalArgumentException("Java source root '${path}' has conflicting sides")
                }
                if (!(path in common) && !(path in client)) {
                    destination.add(path)
                }
            }
            (bundle.resources as List).eachWithIndex { Object raw, int index ->
                String path = repositoryRelative(repositoryRoot, raw, "${id}.resources[${index}]")
                if (!(path in resources)) {
                    resources.add(path)
                }
            }
        }
        [bundles: order, commonJava: common, clientJava: client, java: (common + client).unique(), resources: resources]
    }

    static File blockbenchRoot(File repositoryRoot, Map catalog) {
        Map producers = catalog.resourceProducers instanceof Map ? catalog.resourceProducers as Map : [:]
        Object raw = producers.canonicalBlockbench
        if (!(raw instanceof String) || raw.isBlank()) {
            throw new IllegalArgumentException('catalog has no canonical Blockbench resource producer')
        }
        new File(repositoryRoot, repositoryRelative(repositoryRoot, raw, 'resourceProducers.canonicalBlockbench'))
    }

    static File blockbenchFile(File repositoryRoot, Map catalog, String resourcePath) {
        if (!(resourcePath ==~ '^[A-Za-z0-9._/-]+\\.png$') || resourcePath.contains('..')) {
            throw new IllegalArgumentException("unsafe Blockbench resource path: ${resourcePath}")
        }
        File root = blockbenchRoot(repositoryRoot, catalog)
        new File(root, resourcePath.substring(0, resourcePath.length() - '.png'.length()) + '.bbmodel')
    }

    static String accessBundle(Map catalog, Map target) {
        Map epochs = ((catalog.profiles as Map).epochs as Map)
        Map epoch = epochs[target.epochProfile] as Map
        Object bundle = (epoch.accessBundles as Map)[target.loader.id]
        if (!(bundle instanceof String) || bundle.isBlank() ||
                !((catalog.sourceBundles as Map).containsKey(bundle))) {
            throw new IllegalArgumentException(
                    "${target.id}: API profile has no declared access bundle for ${target.loader.id}")
        }
        bundle.toString()
    }

    static String clientProviderBundle(Map catalog, Map target) {
        Map epoch = ((catalog.profiles as Map).epochs as Map)[target.epochProfile] as Map
        Object bundle = epoch.clientProviderBundle
        if (!(bundle instanceof String) || bundle.isBlank() ||
                !((catalog.sourceBundles as Map).containsKey(bundle))) {
            throw new IllegalArgumentException(
                    "${target.id}: API profile has no declared client provider bundle")
        }
        bundle.toString()
    }

    static String optionalDependencyVersion(Map catalog, Map target, String dependencyId) {
        Map declaration = (catalog.optionalDependencies as Map)[dependencyId] as Map
        Map versions = declaration.versions instanceof Map ? declaration.versions as Map : [:]
        Object raw = versions[target.id]
        raw == null ? null : raw.toString()
    }

    static boolean yaclClientRunOnly(Map target) {
        target.id in ['neoforge-26.3', 'neoforge-26.4']
    }

    static boolean optionalDependencyDevelopmentRuntimeEnabled(
            Map catalog, Map target, String dependencyId) {
        Map declaration = (catalog.optionalDependencies as Map)[dependencyId] as Map
        List runtimeTargets = declaration.runtimeTargets instanceof List
                ? declaration.runtimeTargets as List : []
        runtimeTargets.collect { it.toString() }.contains(target.id.toString())
    }

    static Map optionalDevelopmentArtifact(Map catalog, Map target, String dependencyId) {
        Map dependencies = catalog.optionalDependencies instanceof Map
                ? catalog.optionalDependencies as Map : [:]
        if (!dependencies.containsKey(dependencyId)) {
            throw new IllegalArgumentException("unknown optional dependency: ${dependencyId}")
        }
        String targetId = target.id?.toString()
        if (!(catalog.targets instanceof List) ||
                !(catalog.targets as List).any { it.id?.toString() == targetId }) {
            throw new IllegalArgumentException("unknown target for optional dependency: ${targetId}")
        }
        Map declaration = dependencies[dependencyId] as Map
        Map versions = declaration.developmentVersions instanceof Map
                ? declaration.developmentVersions as Map : [:]
        Map artifacts = declaration.developmentArtifacts instanceof Map
                ? declaration.developmentArtifacts as Map : [:]
        Object versionId = versions[targetId]
        Object raw = versionId == null ? null : artifacts[versionId.toString()]
        raw == null ? null : raw as Map
    }

    static String parchmentVersion(Map catalog, Map target) {
        Map declaration = parchmentDeclaration(catalog, target)
        Object raw = declaration?.version
        raw == null ? null : raw.toString()
    }

    static String parchmentArtifactUrl(Map catalog, Map target) {
        Map declaration = parchmentDeclaration(catalog, target)
        if (declaration == null) return null
        String minecraftVersion = target.minecraft.version.toString()
        String version = declaration.version.toString()
        String artifactVersion = declaration.artifactVersion.toString()
        "https://maven.parchmentmc.org/org/parchmentmc/data/parchment-${minecraftVersion}/" +
                "${version}/parchment-${minecraftVersion}-${artifactVersion}.zip"
    }

    static String parchmentArtifactVersion(Map catalog, Map target) {
        Map declaration = parchmentDeclaration(catalog, target)
        Object raw = declaration?.artifactVersion
        raw == null ? null : raw.toString()
    }

    private static Map parchmentDeclaration(Map catalog, Map target) {
        Object mappings = catalog.mappings
        if (!(mappings instanceof Map) || !((mappings as Map).parchment instanceof Map)) {
            return null
        }
        Object raw = ((mappings as Map).parchment as Map)[target.minecraft.version]
        raw instanceof Map ? raw as Map : null
    }

    static String cpmVersion(Map catalog, Map target) {
        String file = catalog.optionalDependencies.cpm.artifacts[target.id].file
        file.substring(file.lastIndexOf('-') + 1, file.length() - 4)
    }

    static String fabricDependencyId(Map catalog, Map target, String dependencyId) {
        if (dependencyId != 'sqlite_jdbc') return dependencyId
        optionalDevelopmentArtifact(catalog, target, dependencyId).fabricModId
    }

    static String optionalDependencyPredicate(Map catalog, Map target, String dependencyId, String versionNumber = null) {
        if (target.compileOnlyOptionalReferences?.containsKey(dependencyId) &&
                !(target.id == StandaloneBackfill.TARGET && versionNumber == StandaloneBackfill.VERSION)) return null
        Map declaration = (catalog.optionalDependencies as Map)[dependencyId] as Map
        if (versionNumber != StandaloneBackfill.VERSION) {
            if (declaration.runtimeUnavailableTargets?.contains(target.id)) return null
            if (dependencyId == 'fancymenu') {
                String api = declaration.apiVersions[target.id]
                return target.loader.id == 'fabric' ? ">=${api}" : "[${api},)"
            }
            if (dependencyId == 'cpm' && target.loader.id != 'fabric') return "[${cpmVersion(catalog, target)},)"
        } else if (target.id == StandaloneBackfill.TARGET && dependencyId == 'yet_another_config_lib_v3') {
            return null
        }
        if (declaration.predicates instanceof Map) {
            Object raw = (declaration.predicates as Map)[target.loader.id]
            return raw == null ? null : raw.toString()
        }
        String version = optionalDependencyVersion(catalog, target, dependencyId)
        if (version == null) return null
        int qualifier = version.indexOf('+')
        String baseVersion = qualifier < 0 ? version : version.substring(0, qualifier)
        target.loader.id == 'fabric' ? ">=${baseVersion}" : "[${baseVersion},)"
    }

    static void validateMixinDeclarations(List declarations, String source, List<String> errors) {
        declarations.countBy { it.toString() }.each { String config, int count ->
            if (count > 1) errors.add("${source}: duplicate Mixin config ${config}")
        }
    }

    static void validate(File repositoryRoot, Map catalog) {
        List<String> errors = []
        Set expectedTop = [
                'schemaVersion', 'development', 'mod', 'plugins', 'mappings',
                'gradleFamilies', 'gsonCompatibility', 'resourceProducers',
                'profiles', 'baseBundles', 'sourceBundles', 'capabilityImplementations',
                'optionalDependencies', 'publicationDependencies',
                'serverPlugin', 'serverPluginRuntimes', 'serverPluginTopologies', 'targets'
        ] as Set
        if (catalog.schemaVersion != 25) {
            errors.add("unsupported schemaVersion: ${catalog.schemaVersion}")
        }
        if ((catalog.keySet() as Set) != expectedTop) {
            errors.add('catalog top-level keys differ from schema')
        }
        try {
            clientArguments(catalog)
            ['fabric', 'forge', 'neoforge'].each { licensedClientProfile(catalog, it) }
            validateLoggingProfiles(catalog)
            developmentOperators(catalog)
        } catch (IllegalArgumentException error) {
            errors.add(error.message)
        }
        Map mod = catalog.mod instanceof Map ? catalog.mod as Map : [:]
        if ((mod.keySet() as Set) != MOD_KEYS) {
            errors.add('mod identity keys differ from schema')
        }
        ['id', 'name', 'group', 'license'].each {
            if (!(mod[it] instanceof String) || !mod[it]) {
                errors.add("mod.${it} must be non-empty")
            }
        }
        if (mod.license != 'GPL-3.0-only') {
            errors.add('mod.license must be GPL-3.0-only')
        }
        LocalizationVerifier.validateDeclaration(catalog, errors)
        Map contact = mod.contact instanceof Map ? mod.contact as Map : [:]
        if ((contact.keySet() as Set) != ['homepage', 'sources', 'issues'] as Set ||
                contact.values().any { !(it instanceof String) || !(it ==~ /https:\/\/[^\s]+/) }) {
            errors.add('mod.contact must define HTTPS homepage, sources and issues URLs')
        }
        Map links = mod.links instanceof Map ? mod.links as Map : [:]
        if ((links.keySet() as Set) != ['youtube', 'telegramBot', 'x'] as Set ||
                links.values().any { !(it instanceof String) || !(it ==~ /https:\/\/[^\s]+/) }) {
            errors.add('mod.links must define HTTPS YouTube, Telegram Bot and X URLs')
        }
        Map platforms = mod.platforms instanceof Map ? mod.platforms as Map : [:]
        Map modrinthPlatform = platforms.modrinth instanceof Map ? platforms.modrinth as Map : [:]
        Map curseForgePlatform = platforms.curseforge instanceof Map ? platforms.curseforge as Map : [:]
        if ((platforms.keySet() as Set) != ['modrinth', 'curseforge'] as Set ||
                (modrinthPlatform.keySet() as Set) != ['projectId', 'slug'] as Set ||
                !(modrinthPlatform.projectId ==~ /[A-Za-z0-9]{8}/) ||
                !(modrinthPlatform.slug ==~ /[a-z0-9][a-z0-9_-]*/) ||
                (curseForgePlatform.keySet() as Set) != ['projectId', 'slug'] as Set ||
                !(curseForgePlatform.projectId instanceof Integer) ||
                (curseForgePlatform.projectId as int) <= 0 ||
                !(curseForgePlatform.slug ==~ /[a-z0-9][a-z0-9_-]*/)) {
            errors.add('mod.platforms must define exact Modrinth and CurseForge project IDs and slugs')
        }
        if (!(mod.authors instanceof List) || !(mod.authors as List) ||
            (mod.authors as List).any { !(it instanceof String) || !it }) {
            errors.add('mod.authors must be a non-empty string array')
        }
        if (!(mod.icon instanceof String) || !mod.icon.endsWith('.png') ||
            mod.icon.contains('\\') || mod.icon.contains('..')) {
            errors.add('mod.icon must be a safe JAR-relative PNG path')
        }
        if (!(mod.iconBlur instanceof Boolean)) {
            errors.add('mod.iconBlur must be a boolean')
        } else if (mod.iconBlur) {
            errors.add('mod.iconBlur must remain false for the crisp 128x128 pixel artwork')
        }
        Map fancy = catalog.optionalDependencies?.fancymenu instanceof Map ? catalog.optionalDependencies.fancymenu as Map : [:]
        Set fancyTargets = (catalog.targets as List).collect { it.id.toString() } as Set
        Map<String, Set<String>> referenceTargets = COMPILE_REFERENCE_MODS.collectEntries { [(it): [] as Set] }
        (catalog.targets as List).findAll { it instanceof Map }.each { Map target ->
            try {
                validateOptionalCompileReferences(catalog, target).each { String dependency, Object reference ->
                    if (reference instanceof String) referenceTargets[dependency].add(target.id.toString())
                }
            } catch (IllegalArgumentException error) {
                errors.add(error.message)
            }
        }
        if (fancy.side != 'client' || !(fancy.versions instanceof Map)
                || (fancy.versions.keySet() as Set) != (fancyTargets - referenceTargets.fancymenu)
                || !(fancy.runtimeArtifacts instanceof Map)
                || (fancy.runtimeArtifacts.keySet() as Set) != fancyTargets
                || !(fancy.runtimeUnavailableTargets instanceof List)
                || !validFancyInputs(fancy, fancyTargets)) {
            errors.add('FancyMenu must define a compile API and explicit runtime coverage for every target')
        }
        Map cpm = catalog.optionalDependencies?.cpm instanceof Map ? catalog.optionalDependencies.cpm as Map : [:]
        if ((cpm.keySet() as Set) != ['side', 'projectId', 'sourceCommit', 'versions', 'predicates', 'artifacts'] as Set
                || cpm.side != 'client' || cpm.projectId != 'h1E7sQNL'
                || !(cpm.sourceCommit?.toString() ==~ /[0-9a-f]{40}/)
                || !(cpm.versions instanceof Map) || (cpm.versions.keySet() as Set) != fancyTargets
                || !(cpm.artifacts instanceof Map) || (cpm.artifacts.keySet() as Set) != fancyTargets
                || cpm.artifacts.any { Object id, Object artifact ->
                    !(artifact instanceof Map)
                            || (artifact.keySet() as Set) != ['versionId', 'file', 'sha512'] as Set
                            || artifact.versionId != cpm.versions[id]
                            || !(artifact.versionId?.toString() ==~ /[A-Za-z0-9]{8}/)
                            || !(artifact.file?.toString() ==~ /CustomPlayerModels[A-Za-z0-9.\-]+\.jar/)
                            || !(artifact.sha512?.toString() ==~ /[0-9a-f]{128}/)
                }
                || cpm.predicates != [fabric: '*', forge: '[0,)', neoforge: '[0,)']) {
            errors.add('CPM must pin a client compile API and verified optional artifact for every target')
        }
        Map optionalDependencies = catalog.optionalDependencies instanceof Map
                ? catalog.optionalDependencies as Map : [:]
        if ((optionalDependencies.keySet() as Set) != ['sqlite_jdbc', 'yet_another_config_lib_v3', 'fancymenu', 'optifine', 'waveycapes', 'cpm'] as Set) {
            errors.add('optionalDependencies must declare sqlite_jdbc, yet_another_config_lib_v3, fancymenu, optifine, waveycapes and cpm')
        } else {
            Map optifine = optionalDependencies.optifine instanceof Map
                    ? optionalDependencies.optifine as Map : [:]
            if ((optifine.keySet() as Set) != ['targetId', 'version', 'jarSha256',
                    'minecraftClientSha256', 'forgeSrgSha256', 'patchedClasses'] as Set
                    || optifine.targetId != 'forge-1.20.1' || optifine.version != 'HD_U_I6'
                    || !(optifine.jarSha256?.toString() ==~ /[0-9a-f]{64}/)
                    || !(optifine.minecraftClientSha256?.toString() ==~ /[0-9a-f]{64}/)
                    || !(optifine.forgeSrgSha256?.toString() ==~ /[0-9a-f]{64}/)
                    || !(optifine.patchedClasses instanceof Map)
                    || (optifine.patchedClasses.keySet() as Set) != [
                            'net/minecraft/client/player/AbstractClientPlayer',
                            'net/minecraft/client/renderer/entity/layers/CapeLayer',
                            'net/minecraft/client/renderer/entity/layers/ElytraLayer'] as Set) {
                errors.add('OptiFine I6 must pin exact Forge target, source JAR and three patched classes')
            }
            Map wavey = optionalDependencies.waveycapes instanceof Map
                    ? optionalDependencies.waveycapes as Map : [:]
            Map waveyArtifacts = wavey.artifacts instanceof Map ? wavey.artifacts as Map : [:]
            Set waveyTargetIds = (catalog.targets as List).collect { it.id.toString() } as Set
            if ((wavey.keySet() as Set) != ['projectId', 'sourceCommit', 'artifacts'] as Set
                    || wavey.projectId != 'kYuIpRLv'
                    || wavey.sourceCommit != '46362c5bc2b0169dd8a658262b8194bdf0b0a11b'
                    || (waveyArtifacts.keySet() as Set) != (waveyTargetIds - referenceTargets.waveycapes)
                    || waveyArtifacts.any { Object id, Object raw ->
                        !(raw instanceof Map)
                                || ((raw as Map).keySet() as Set) != ['versionId', 'version', 'file', 'sha512', 'renderFactory', 'capeSource'] as Set
                                || !(raw.versionId?.toString() ==~ /[A-Za-z0-9]{8}/)
                                || raw.version != '1.11.3'
                                || !(raw.file?.toString() ==~ /waveycapes-(?:fabric|forge|neoforge)-[A-Za-z0-9.\-]+\.jar/)
                                || !(raw.sha512?.toString() ==~ /[0-9a-f]{128}/)
                                || !raw.renderFactory?.toString()?.startsWith('net/minecraft/')
                                || !raw.renderFactory?.toString()?.endsWith('(')
                                || !raw.capeSource?.toString()?.startsWith('net/minecraft/')
                                || !raw.capeSource?.toString()?.endsWith('(')
                    }) {
                errors.add('WaveyCapes must pin a verified public artifact for every target')
            }
            Map sqlite = optionalDependencies.sqlite_jdbc instanceof Map
                    ? optionalDependencies.sqlite_jdbc as Map : [:]
            Map sqlitePredicates = sqlite.predicates instanceof Map ? sqlite.predicates as Map : [:]
            Map sqliteVersions = sqlite.developmentVersions instanceof Map
                    ? sqlite.developmentVersions as Map : [:]
            Map sqliteDevelopment = sqlite.developmentArtifacts instanceof Map
                    ? sqlite.developmentArtifacts as Map : [:]
            Set targetIds = (catalog.targets as List).collect { it.id.toString() } as Set
            if ((sqlite.keySet() as Set) != [
                    'side', 'predicates', 'developmentVersions', 'developmentArtifacts'] as Set
                    || sqlite.side != 'client'
                    || (sqlitePredicates.keySet() as Set) != LoaderBackend.ids() as Set
                    || !(sqlitePredicates.fabric ==~ />=[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+/)
                    || !(sqlitePredicates.forge ==~ /\[[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+,\)/)
                    || !(sqlitePredicates.neoforge ==~ /\[[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+,\)/)) {
                errors.add('sqlite_jdbc must define explicit Fabric, Forge and NeoForge ranges')
            }
            if ((sqliteVersions.keySet() as Set) != targetIds ||
                    sqliteVersions.values().any { !(it instanceof String) } ||
                    (sqliteVersions.values() as Set) != (sqliteDevelopment.keySet() as Set)) {
                errors.add('sqlite_jdbc must map every target to one known development artifact')
            } else {
                sqliteDevelopment.each { Object versionId, Object rawArtifact ->
                    Map artifact = rawArtifact instanceof Map ? rawArtifact as Map : [:]
                    Set artifactKeys = [
                            'coordinate', 'projectId', 'versionId', 'version', 'fabricModId',
                            'file', 'size',
                            'sha1', 'sha512', 'declaredMinecraftMaximum'
                    ] as Set
                    String expectedCoordinate = artifact.projectId instanceof String &&
                            artifact.versionId instanceof String
                            ? "maven.modrinth:${artifact.projectId}:${artifact.versionId}" : null
                    if ((artifact.keySet() as Set) != artifactKeys ||
                            artifact.versionId != versionId ||
                            artifact.coordinate != expectedCoordinate ||
                            !(artifact.projectId ==~ /[A-Za-z0-9]{8}/) ||
                            !(artifact.versionId ==~ /[A-Za-z0-9]{8}/) ||
                            !(artifact.version ==~ /[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+\+[0-9]{4}-[0-9]{2}-[0-9]{2}/) ||
                            artifact.fabricModId != 'sqlite-jdbc' ||
                            artifact.file != "sqlite-jdbc-${artifact.version}-all.jar" ||
                            !(artifact.size instanceof Number) || (artifact.size as long) <= 0 ||
                            !(artifact.sha1 ==~ /[0-9a-f]{40}/) ||
                            !(artifact.sha512 ==~ /[0-9a-f]{128}/) ||
                            !(artifact.declaredMinecraftMaximum ==~ /[0-9]+\.[0-9]+(?:\.[0-9]+)?/)) {
                        errors.add("${versionId}: invalid sqlite_jdbc development artifact")
                    }
                }
            }
            Map yacl = optionalDependencies.yet_another_config_lib_v3 instanceof Map
                    ? optionalDependencies.yet_another_config_lib_v3 as Map : [:]
            Map versions = yacl.versions instanceof Map ? yacl.versions as Map : [:]
            List yaclRuntimeTargets = yacl.runtimeTargets instanceof List
                    ? yacl.runtimeTargets as List : []
            if ((yacl.keySet() as Set) != ['side', 'versions', 'runtimeTargets'] as Set
                    || yacl.side != 'client'
                    || (versions.keySet() as Set) != (targetIds - referenceTargets.yet_another_config_lib_v3)
                    || yaclRuntimeTargets.any { !(it instanceof String) }
                    || yaclRuntimeTargets.size() != (yaclRuntimeTargets as Set).size()
                    || (yaclRuntimeTargets as Set) != (targetIds - referenceTargets.yet_another_config_lib_v3)
                    || versions.values().any { Object version ->
                !(version instanceof String) || !(version ==~ /3\.[0-9]+\.[0-9]+\+[^\s]+/)
            }) {
                errors.add('yet_another_config_lib_v3 must cover every non-donor target with an exact compile version and development runtime')
            }
        }
        validatePublicationDependencies(catalog, errors)
        if (mod.icon instanceof String) {
            File icon = blockbenchFile(repositoryRoot, catalog, mod.icon.toString())
            try {
                def image = ImageIO.read(new ByteArrayInputStream(BlockbenchPng.decode(icon)))
                if (image == null || image.width != 128 || image.height != 128) {
                    errors.add('mod.icon must resolve to the canonical 128x128 PNG')
                }
            } catch (Exception error) {
                errors.add("cannot read mod.icon: ${error.message}")
            }
        }
        Map resourceProducers = catalog.resourceProducers instanceof Map ? catalog.resourceProducers as Map : [:]
        if ((resourceProducers.keySet() as Set) != ['canonicalBlockbench'] as Set) {
            errors.add('resourceProducers must define canonicalBlockbench')
        } else {
            try {
                if (!blockbenchRoot(repositoryRoot, catalog).isDirectory()) {
                    errors.add('canonical Blockbench source root is missing')
                }
            } catch (IllegalArgumentException error) {
                errors.add(error.message)
            }
        }
        LocalizationVerifier.validateRepository(repositoryRoot, catalog, errors)
        Map gson = catalog.gsonCompatibility instanceof Map ? catalog.gsonCompatibility as Map : [:]
        if ((gson.keySet() as Set) != ['minimum', 'maximum'] as Set || gson.values().any { !(it instanceof String) || it.isBlank() }) {
            errors.add('gsonCompatibility must define non-empty minimum and maximum versions')
        }
        Map mappings = catalog.mappings instanceof Map ? catalog.mappings as Map : [:]
        Map parchment = mappings.parchment instanceof Map ? mappings.parchment as Map : [:]
        Set parchmentMinecraftVersions = ['1.20.1', '1.21.1', '1.21.11'] as Set
        Set targetMinecraftVersions = (catalog.targets as List)
                .collect { (it.minecraft as Map).version.toString() } as Set
        if ((mappings.keySet() as Set) != ['parchment'] as Set ||
                (parchment.keySet() as Set) != parchmentMinecraftVersions ||
                !targetMinecraftVersions.containsAll(parchmentMinecraftVersions) ||
                parchment.values().any { Object raw ->
                    if (!(raw instanceof Map) ||
                            ((raw as Map).keySet() as Set) != ['version', 'artifactVersion'] as Set) {
                        return true
                    }
                    Map declaration = raw as Map
                    if (!(declaration.version instanceof String) ||
                            !(declaration.artifactVersion instanceof String) ||
                            !PARCHMENT_VERSION_PATTERN.matcher(declaration.version as String).matches() ||
                            !PARCHMENT_ARTIFACT_VERSION_PATTERN.matcher(
                                    declaration.artifactVersion as String).matches()) {
                        return true
                    }
                    boolean snapshot = (declaration.version as String).endsWith('-SNAPSHOT')
                    String version = declaration.version as String
                    String artifactVersion = declaration.artifactVersion as String
                    if (snapshot) {
                        String snapshotPrefix = version.substring(
                                0, version.length() - '-SNAPSHOT'.length())
                        return !artifactVersion.startsWith(snapshotPrefix)
                    }
                    artifactVersion != version
                }) {
            errors.add('mappings.parchment must pin exact supported releases or unique dated nightly artifacts')
        }
        Map families = validateBuildTools(repositoryRoot, catalog, errors)
        Map profiles = catalog.profiles instanceof Map ? catalog.profiles as Map : [:]
        Set<String> profileGroups = ['epochs', 'loaders', 'integrations', 'builds'] as Set
        if ((profiles.keySet() as Set) != profileGroups ||
                profiles.values().any { !(it instanceof Map) || (it as Map).isEmpty() }) {
            errors.add('profiles must define non-empty epochs, loaders, integrations and builds')
        }
        Map bundles = catalog.sourceBundles instanceof Map ? catalog.sourceBundles as Map : [:]
        bundles.each { Object idRaw, Object bundleRaw ->
            String id = idRaw.toString()
            if (!(bundleRaw instanceof Map) || ((bundleRaw as Map).keySet() as Set) != ['java', 'resources', 'side', 'requires'] as Set) {
                errors.add("${id}: invalid source bundle keys")
                return
            }
            Map bundle = bundleRaw as Map
            if (!(bundle.side in ['common', 'client'])) {
                errors.add("${id}: invalid source bundle side")
            }
            ['java', 'resources', 'requires'].each { String field ->
                if (!(bundle[field] instanceof List) || (bundle[field] as List).size() != (bundle[field] as List).toSet().size()) {
                    errors.add("${id}.${field} must be a unique array")
                }
            }
            ['java', 'resources'].each { String field ->
                if (bundle[field] instanceof List) {
                    (bundle[field] as List).eachWithIndex { Object raw, int index ->
                        try {
                            String path = repositoryRelative(repositoryRoot, raw, "${id}.${field}[${index}]")
                            if (!new File(repositoryRoot, path).isDirectory()) {
                                errors.add("${id}: missing ${field} directory ${path}")
                            }
                        } catch (IllegalArgumentException error) {
                            errors.add(error.message)
                        }
                    }
                }
            }
        }
        try {
            resolveBundleOrder(catalog, bundles.keySet().collect { it.toString() })
        } catch (IllegalArgumentException error) {
            errors.add(error.message)
        }
        if (!(catalog.baseBundles instanceof List) || !(catalog.baseBundles as List) || (catalog.baseBundles as List).size() != (catalog.baseBundles as List).toSet().size() || (catalog.baseBundles as List).any { !bundles.containsKey(it) }) {
            errors.add('baseBundles must be a unique non-empty array of declared bundles')
        }
        List targets = catalog.targets instanceof List ? catalog.targets as List : []
        if (!targets) {
            errors.add('targets must be a non-empty array')
        }
        Set selectedImplementations = [] as Set
        targets.findAll { it instanceof Map }.each { selectedImplementations.addAll(((it as Map).capabilities ?: [:]).values()) }
        Map declarations = catalog.capabilityImplementations instanceof Map ? catalog.capabilityImplementations as Map : [:]
        if ((declarations.keySet() as Set) != selectedImplementations) {
            errors.add('capabilityImplementations must exactly cover selected capability IDs')
        }
        declarations.each { Object id, Object ignored ->
            try {
                Map declaration = capabilityDeclaration(catalog, id.toString())
                if (!bundles.containsKey(declaration.bundle)) {
                    errors.add("${id}: missing source bundle '${declaration.bundle}'")
                }
            } catch (IllegalArgumentException error) {
                errors.add(error.message)
            }
        }
        List ids = []
        List paths = []
        List ports = []
        List artifacts = []
        List coordinates = []
        List modules = []
        targets.each { Object raw ->
            if (!(raw instanceof Map)) {
                errors.add('target must be an object')
                return
            }
            Map target = raw as Map
            Set targetKeys = target.keySet() as Set
            if (!targetKeys.containsAll(REQUIRED_TARGET_KEYS) || !TARGET_KEYS.containsAll(targetKeys)) {
                errors.add("${target.id}: target keys differ from schema")
            }
            String loader = target.loader instanceof Map ? target.loader.id?.toString() : null
            String minecraft = target.minecraft instanceof Map ? target.minecraft.version?.toString() : null
            String expectedId = loader && minecraft ? "${loader}-${minecraft}" : null
            String expectedPath = loader && minecraft ? "targets/${minecraft}/${loader}" : null
            if (target.id != expectedId || target.path != expectedPath) {
                errors.add("${target.id}: target identity/path differs from loader and Minecraft version")
            }
            Map minecraftDeclaration = target.minecraft instanceof Map ? target.minecraft as Map : [:]
            Set minecraftKeys = minecraftDeclaration.keySet() as Set
            if (!(minecraftKeys in [
                    ['version', 'predicate', 'epoch'] as Set,
                    ['version', 'compileVersion', 'runtimeVersion', 'minimumRuntimeVersion', 'predicate', 'epoch'] as Set
            ]) || minecraftDeclaration.values().any { !(it instanceof String) || it.isBlank() }) {
                errors.add("${target.id}: invalid Minecraft declaration")
            }
            if (!(target.releaseEligible instanceof Boolean)) {
                errors.add("${target.id}: releaseEligible must be a boolean")
            }
            if (target.releaseEligible == true && minecraftDeclaration.version instanceof String && loader) {
                try {
                    stableGameVersions(target)
                } catch (IllegalArgumentException error) {
                    errors.add(error.message)
                }
            }
            String compileVersion = minecraftDeclaration.compileVersion?.toString()
            if (compileVersion != null) {
                String runtimeVersion = minecraftDeclaration.runtimeVersion?.toString()
                String minimumRuntimeVersion = minecraftDeclaration.minimumRuntimeVersion?.toString()
                String expectedRuntimeVersion = minecraftExperimentalRuntimeVersion(minecraft, compileVersion)
                if (compileVersion == minecraft ||
                        expectedRuntimeVersion == null ||
                        runtimeVersion != expectedRuntimeVersion ||
                        minimumRuntimeVersion != expectedRuntimeVersion ||
                        minecraftDeclaration.predicate != ">=${minimumRuntimeVersion}" ||
                        minecraftDeclaration.predicate != ">=${expectedRuntimeVersion}") {
                    errors.add("${target.id}: experimental compileVersion must map to its current runtimeVersion and use that version as the explicit lower-only minimumRuntimeVersion predicate")
                }
                if (target.releaseEligible != false) {
                    errors.add("${target.id}: experimental compileVersion target must not be release eligible")
                }
            }
            Map loaderDeclaration = target.loader instanceof Map ? target.loader as Map : [:]
            if (!validLoaderDeclaration(loader, loaderDeclaration)) {
                errors.add("${target.id}: invalid loader declaration")
            }
            if (loader == 'fabric') {
                if (!(loaderDeclaration.version ==~ /[0-9]+\.[0-9]+\.[0-9]+/) || loaderDeclaration.predicate != ">=${loaderDeclaration.minimumVersion ?: loaderDeclaration.version}") errors.add("${target.id}: Fabric Loader must use an exact version and its declared lower-only floor")
                if (!validFabricApi(loaderDeclaration, minecraft)) errors.add("${target.id}: Fabric API version and lower-only floor must match the game family")
                if (!(loaderDeclaration.modMenuVersion instanceof String) || !(loaderDeclaration.modMenuVersion ==~ /[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?/)) errors.add("${target.id}: Fabric Mod Menu version must be explicit")
            } else {
                if (loaderDeclaration.apiVersion != null || loaderDeclaration.apiPredicate != null || loaderDeclaration.modMenuVersion != null) errors.add("${target.id}: non-Fabric target must not declare Fabric API or Mod Menu")
                if (loaderDeclaration.predicate != "[${loaderDeclaration.minimumVersion ?: loaderDeclaration.version},)") errors.add("${target.id}: loader predicate must contain only the declared lower bound")
            }
            if (compileVersion == null && loader in LoaderBackend.ids() &&
                    minecraftDeclaration.predicate != LoaderBackend.require(loader)
                    .minecraftPredicate(minecraftDeclaration.version.toString())) {
                errors.add("${target.id}: Minecraft predicate must contain only the target-version lower bound")
            }
            validateTargetProfiles(target, profiles, loader, minecraftDeclaration, errors)
            validateCompatibility(target, loader, minecraft, loaderDeclaration, errors)
            if (!(target.capabilities instanceof Map) || ((target.capabilities as Map).keySet() as Set) != REQUIRED_CAPABILITIES) {
                errors.add("${target.id}: capability map differs from schema")
            } else {
                (target.capabilities as Map).each { Object key, Object implementation ->
                    try {
                        capabilityDeclaration(catalog, implementation.toString())
                    } catch (IllegalArgumentException error) {
                        errors.add("${target.id}: ${error.message}")
                    }
                }
            }
            Map java = target.java instanceof Map ? target.java as Map : [:]
            if ((java.keySet() as Set) != ['release', 'classfileMajor', 'buildJdk'] as Set ||
                !(java.release instanceof Number) || !(java.classfileMajor instanceof Number) ||
                java.classfileMajor as int != (java.release as int) + 44) {
                errors.add("${target.id}: invalid Java declaration")
            }
            Map development = target.development instanceof Map ? target.development as Map : [:]
            Set<String> developmentKeys = ['serverPort'] as Set
            if ((development.keySet() as Set) != developmentKeys ||
                !(development.serverPort instanceof Integer) ||
                (development.serverPort as int) < 1 || (development.serverPort as int) > 65535) {
                errors.add("${target.id}: invalid development server port")
            }
            if (!families.containsKey(target.gradleFamily)) {
                errors.add("${target.id}: unknown Gradle family")
            }
            if (!(target.sourceLayout in ['single', 'fabricSplit']) ||
                (target.sourceLayout == 'fabricSplit' && loader != 'fabric')) {
                errors.add("${target.id}: invalid source layout")
            }
            Map metadata = target.metadata instanceof Map ? target.metadata as Map : [:]
            Set<String> expectedMetadataKeys = loader in LoaderBackend.ids()
                    ? LoaderBackend.require(loader).metadataKeys()
                    : [] as Set
            if ((metadata.keySet() as Set) != expectedMetadataKeys) {
                errors.add("${target.id}: metadata keys differ from loader schema")
            }
            if (loader != 'fabric') {
                String expectedBranding = loader == 'neoforge' &&
                        minecraftDeclaration.epoch in ['26.2', '26.3', '26.4']
                        ? 'icon-only' : 'legacy-logo'
                if (metadata.modListBranding != expectedBranding) {
                    errors.add("${target.id}: modListBranding must be ${expectedBranding}")
                }
            }
            if (loader != 'fabric' && !(metadata.loaderVersion ==~ /\[[1-9][0-9]*,\)/)) {
                errors.add("${target.id}: language loader range must contain only a major lower bound")
            }
            validateMixinDeclarations((metadata.serverMixins ?: []) + (metadata.mixins ?: []),
                    "${target.id}: catalog", errors)
            Map artifact = target.artifact instanceof Map ? target.artifact as Map : [:]
            if ((artifact.keySet() as Set) != ['file', 'remapJar', 'mavenArtifactId', 'automaticModuleName'] as Set) {
                errors.add("${target.id}: invalid artifact declaration")
            }
            if (!(artifact.file instanceof String) || !artifact.file.endsWith('.jar') || !artifact.file.contains('{modVersion}') || !(artifact.remapJar instanceof Boolean) || !(artifact.mavenArtifactId instanceof String) || artifact.mavenArtifactId.isBlank() || !(artifact.automaticModuleName instanceof String) || !(artifact.automaticModuleName ==~ /[A-Za-z][A-Za-z0-9_.]*/)) {
                errors.add("${target.id}: invalid artifact values")
            }
            File targetDir = target.path ? new File(repositoryRoot, target.path.toString()) : null
            if (targetDir == null || !targetDir.isDirectory()) {
                errors.add("${target.id}: target path does not exist")
            }
            try {
                Map resolvedSources = resolveTargetSources(repositoryRoot, catalog, target)
                Set<String> selectedMixinResources = [] as Set
                (resolvedSources.resources as List).each { String root ->
                    Path resourceRoot = new File(repositoryRoot, root).toPath()
                    Files.walk(resourceRoot).withCloseable { stream ->
                        stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith('.mixins.json') }
                                .forEach { Path resource ->
                                    selectedMixinResources.add(resourceRoot.relativize(resource)
                                            .toString()
                                            .replace(File.separatorChar, '/' as char))
                                }
                    }
                }
                Set<String> declaredMixinResources = ((metadata.serverMixins ?: [])
                        + (metadata.mixins ?: []))
                        .collect { it.toString() } as Set
                if (selectedMixinResources != declaredMixinResources) {
                    errors.add("${target.id}: selected Mixin resources "
                            + "${selectedMixinResources.sort()} differ from metadata "
                            + "${declaredMixinResources.sort()}")
                }
                Map<String, List<String>> classes = [:].withDefault { [] }
                (resolvedSources.java as List).each { String root ->
                    Path sourceRoot = new File(repositoryRoot, root).toPath()
                    Files.walk(sourceRoot).withCloseable { stream ->
                        stream.filter { Files.isRegularFile(it) && it.toString().endsWith('.java') }.forEach { Path source ->
                            String classPath = sourceRoot.relativize(source).toString().replace(File.separatorChar, '/' as char)
                            classes[classPath].add(root)
                        }
                    }
                }
                classes.findAll { String name, List<String> owners -> owners.size() > 1 }.each { String name, List<String> owners -> errors.add("${target.id}: duplicate class source ${name} in ${owners}") }
                String modVersion = loadVersion(repositoryRoot)
                MetadataRenderer.render(catalog, target, modVersion,
                        MetadataRenderer.configuredRequiredServerPluginVersion(
                                repositoryRoot, System.getenv('NCLSKINS_SERVER_PLUGIN_BASELINE')))
            } catch (IllegalArgumentException error) {
                errors.add("${target.id}: ${error.message}")
            } catch (Exception error) {
                errors.add("${target.id}: source or metadata validation failed: ${error.message}")
            }
            ids.add(target.id)
            paths.add(target.path)
            ports.addAll(targetRuntimeSpecs(target).collect { it.serverPort })
            artifacts.add(artifact.file)
            coordinates.add(artifact.mavenArtifactId)
            modules.add(artifact.automaticModuleName)
        }
        validateRunIdentities(targets, errors)
        [ids, paths, ports, artifacts, coordinates, modules].each { List values ->
            if (values.contains(null) || values.size() != values.toSet().size()) {
                errors.add("target uniqueness constraint failed: ${values}")
            }
        }
        validateServerPlugin(repositoryRoot, catalog, errors)
        validateAbi(repositoryRoot, catalog, errors)
        if (errors) {
            throw new IllegalArgumentException(errors.collect { "- ${it}" }.join('\n'))
        }
    }

    private static void validateServerPlugin(File repositoryRoot, Map catalog, List<String> errors) {
        Map plugin = catalog.serverPlugin instanceof Map ? catalog.serverPlugin as Map : [:]
        Set<String> pluginKeys = [
                'name', 'slug', 'artifact', 'sourcesArtifact', 'matrixId', 'javaRelease', 'packaging',
                'protocols', 'compatibility', 'developmentCompatibility', 'excluded',
                'productionInputs', 'platforms'
        ] as Set
        if ((plugin.keySet() as Set) != pluginKeys) {
            errors.add('serverPlugin keys differ from schema')
            return
        }
        if (plugin.name != 'NCL Skins Plugin' || plugin.slug != 'nclskins-plugin' ||
                plugin.artifact != 'nclskins-plugin-{pluginVersion}.jar' ||
                plugin.sourcesArtifact != 'nclskins-plugin-{pluginVersion}-sources.jar' ||
                plugin.matrixId != 'official-v1' || plugin.javaRelease != 17) {
            errors.add('serverPlugin identity, artifacts, matrix, and Java release must be exact')
        }
        if (plugin.protocols != ['appearance-refresh-v1', 'proxy-refresh-v1']) {
            errors.add('serverPlugin protocols must retain the ordered v1 compatibility set')
        }
        if (plugin.packaging != [
                buildJdk      : 25,
                gson          : '2.10',
                shadow        : '9.6.1',
                paperApi      : '1.20.1-R0.1-20230921.165944-178',
                velocityApi   : '4.0.0',
                bungeeApi     : '1.21-R0.4',
                gsonRelocation: 'com.naocraftlab.skins.server.lib.gson']) {
            errors.add('serverPlugin packaging dependencies and relocation must be exact')
        }
        Map expectedCompatibility = [
                '1.20.1' : ['craftbukkit', 'spigot', 'paper', 'purpur', 'folia'],
                '1.21.1' : ['paper', 'purpur'],
                '1.21.11': ['paper', 'purpur', 'folia', 'canvas'],
                '26.1.1' : ['paper'],
                '26.1.2' : ['paper', 'purpur', 'folia', 'canvas'],
                '26.2'   : ['paper', 'purpur', 'folia', 'canvas'],
                '26.3'   : ['paper', 'purpur', 'folia', 'canvas'],
                '26.4'   : ['paper', 'purpur', 'canvas'],
                '26.4.1' : ['paper', 'purpur', 'canvas']
        ]
        if (plugin.compatibility != expectedCompatibility ||
                plugin.excluded != ['waterfall', 'sponge', 'geyser']) {
            errors.add('serverPlugin compatibility and exclusions differ from the approved matrix')
        }
        Map expectedDevelopmentCompatibility = [:]
        if (plugin.developmentCompatibility != expectedDevelopmentCompatibility) {
            errors.add('serverPlugin development compatibility differs from the approved candidate matrix')
        }
        Map inputs = plugin.productionInputs instanceof Map ? plugin.productionInputs as Map : [:]
        if ((inputs.keySet() as Set) !=
                ['mod', 'server', 'shared', 'release-only', 'test-run'] as Set ||
                inputs.any { Object ignored, Object value ->
                    !(value instanceof List) || (value as List).isEmpty() ||
                            (value as List).size() != (value as List).toSet().size() ||
                            (value as List).any { !(it instanceof String) || !it }
                }) {
            errors.add('serverPlugin productionInputs must classify unique paths by ownership')
        } else {
            List<String> allInputs = inputs.values().flatten().collect { it.toString() }
            if (allInputs.size() != allInputs.toSet().size()) {
                errors.add('serverPlugin productionInputs cannot assign one path to multiple owners')
            }
            ['server', 'shared'].each { String owner ->
                (inputs[owner] as List).each { Object raw ->
                    if (!new File(repositoryRoot, raw.toString()).exists()) {
                        errors.add("serverPlugin ${owner} production input does not exist: ${raw}")
                    }
                }
            }
        }
        Map platforms = plugin.platforms instanceof Map ? plugin.platforms as Map : [:]
        Map modrinth = platforms.modrinth instanceof Map ? platforms.modrinth as Map : [:]
        Map curseforge = platforms.curseforge instanceof Map ? platforms.curseforge as Map : [:]
        boolean validModrinthId = modrinth.projectId == null ||
                modrinth.projectId ==~ /[A-Za-z0-9]{8}/
        boolean validCurseForgeId = curseforge.projectId == null ||
                (curseforge.projectId instanceof Integer && curseforge.projectId as int > 0)
        if ((platforms.keySet() as Set) != ['modrinth', 'curseforge'] as Set ||
                (modrinth.keySet() as Set) != ['projectId', 'slug'] as Set ||
                (curseforge.keySet() as Set) != ['projectId', 'slug'] as Set ||
                !validModrinthId || !validCurseForgeId ||
                modrinth.slug != 'nclskins-plugin' || curseforge.slug != 'nclskins-plugin') {
            errors.add('serverPlugin platforms must reserve nclskins-plugin with null or exact project IDs')
        }
        if ((modrinth.projectId != null &&
                modrinth.projectId == catalog.mod.platforms.modrinth.projectId) ||
                (curseforge.projectId != null &&
                        curseforge.projectId == catalog.mod.platforms.curseforge.projectId)) {
            errors.add('serverPlugin platform project IDs must differ from the mod projects')
        }

        List rawRuntimes = catalog.serverPluginRuntimes instanceof List
                ? catalog.serverPluginRuntimes as List : []
        List<Map> runtimes = rawRuntimes.findAll { it instanceof Map } as List<Map>
        Set<String> runtimeKeys = [
                'id', 'platform', 'version', 'build', 'channel', 'url', 'sha256', 'javaRelease'
        ] as Set
        Set runtimeIds = [] as Set
        if (runtimes.size() != 34 || runtimes.size() != rawRuntimes.size()) {
            errors.add('serverPluginRuntimes must contain exactly 34 entries')
        }
        runtimes.each { Map runtime ->
            if ((runtime.keySet() as Set) != runtimeKeys ||
                    !(runtime.id ==~ /[a-z0-9][a-z0-9.-]*/) ||
                    !runtimeIds.add(runtime.id) ||
                    !(runtime.platform in [
                            'paper', 'purpur', 'folia', 'canvas', 'velocity', 'bungeecord',
                            'bungeeguard', 'protocollib', 'buildtools']) ||
                    !(runtime.version instanceof String) || !runtime.version ||
                    !(runtime.build instanceof String) || !runtime.build ||
                    !(runtime.channel in ['STABLE', 'ALPHA', 'BETA']) ||
                    !(runtime.url ==~ /https:\/\/[^\s]+/) ||
                    !(runtime.sha256 ==~ /[0-9a-f]{64}/) ||
                    !(runtime.javaRelease in [17, 21, 25])) {
                errors.add("${runtime.id}: invalid immutable server runtime declaration")
            }
            if (runtime.platform in ['paper', 'folia', 'velocity'] &&
                    !runtime.url.toString().contains("/objects/${runtime.sha256}/")) {
                errors.add("${runtime.id}: Fill artifact URL must be content addressed")
            }
        }
        Set expectedBackendRuntimeIds = [] as Set
        expectedCompatibility.each { String minecraft, List<String> kernels ->
            kernels.findAll { it in ['paper', 'purpur', 'folia', 'canvas'] }.each { String kernel ->
                expectedBackendRuntimeIds.add("${kernel}-${minecraft}".toString())
            }
        }
        if (!runtimeIds.containsAll(expectedBackendRuntimeIds + [
                'velocity-4.2.0-30', 'bungeecord-2096', 'velocity-4.4.1-1',
                'bungeeguard-1.4.0',
                'protocollib-5.4.0', 'buildtools-200'] as Set) ||
                runtimes.find { it.id == 'paper-26.1.1' }?.channel != 'ALPHA' ||
                runtimes.find { it.id == 'paper-26.3' } != [
                        id: 'paper-26.3', platform: 'paper', version: '26.3',
                        build: '5', channel: 'ALPHA',
                        url: 'https://fill-data.papermc.io/v1/objects/' +
                                '7f98951a70ed7b3f28906b1c534e599f70d0dbbab1ef58bb2272f7d348bc0e51/' +
                                'paper-26.3-5.jar',
                        sha256: '7f98951a70ed7b3f28906b1c534e599f70d0dbbab1ef58bb2272f7d348bc0e51',
                        javaRelease: 25] ||
                runtimes.find { it.id == 'folia-1.20.1' }?.channel != 'ALPHA' ||
                runtimes.find { it.id == 'folia-26.2' }?.channel != 'BETA' ||
                runtimes.find { it.id == 'folia-26.3' }?.channel != 'STABLE') {
            errors.add('serverPluginRuntimes do not cover exact pins or Folia upstream channels')
        }

        List rawTopologies = catalog.serverPluginTopologies instanceof List
                ? catalog.serverPluginTopologies as List : []
        List<Map> topologies = rawTopologies.findAll { it instanceof Map } as List<Map>
        Set<String> topologyKeys = ['id', 'minecraft', 'kernel', 'mode', 'ports', 'dependencies'] as Set
        Set<String> developmentTopologyKeys = topologyKeys +
                ['developmentOnly', 'backendRuntime'] as Set
        Set<String> modes = ['standalone', 'velocity', 'bungeecord'] as Set
        Set topologyIds = [] as Set
        List<Integer> ports = []
        topologies.each { Map topology ->
            String mode = topology.mode?.toString()
            String minecraft = topology.minecraft?.toString()
            String kernel = topology.kernel?.toString()
            Map topologyPorts = topology.ports instanceof Map ? topology.ports as Map : [:]
            List dependencies = topology.dependencies instanceof List ? topology.dependencies as List : []
            boolean developmentOnly = topology.developmentOnly == true
            Set<String> expectedKeys = developmentOnly ? developmentTopologyKeys : topologyKeys
            if (mode in ['velocity', 'bungeecord']) expectedKeys = expectedKeys + 'proxyRuntime'
            Map compatibility = developmentOnly ? expectedDevelopmentCompatibility : expectedCompatibility
            boolean promoted = !developmentOnly
            if ((topology.keySet() as Set) != expectedKeys || !(mode in modes) ||
                    topology.id != "${minecraft}-${kernel}-${mode}" ||
                    !topologyIds.add(topology.id) || (promoted && (!compatibility.containsKey(minecraft) ||
                    !(kernel in compatibility[minecraft]))) ||
                    dependencies.size() != dependencies.toSet().size()) {
                errors.add("${topology.id}: invalid server plugin topology identity")
                return
            }
            if (developmentOnly && (mode != 'standalone' ||
                    !runtimeIds.contains(topology.backendRuntime))) {
                errors.add("${topology.id}: invalid development-only runtime routing")
            }
            Set expectedPortKeys = mode == 'standalone'
                    ? ['server'] as Set : ['proxy', 'lobby', 'target'] as Set
            if ((topologyPorts.keySet() as Set) != expectedPortKeys ||
                    topologyPorts.values().any { !(it instanceof Integer) }) {
                errors.add("${topology.id}: topology ports differ from mode schema")
            } else {
                ports.addAll(topologyPorts.values().collect { it as int })
            }
            if (mode == 'standalone' && dependencies != []) {
                errors.add("${topology.id}: standalone topology must not install proxy dependencies")
            }
            boolean deepFreeze = minecraft in ['26.4', '26.4.1']
            if (mode == 'velocity' &&
                    (kernel != 'paper' || dependencies != ['velocity'])) {
                errors.add("${topology.id}: invalid Velocity backend or dependency set")
            }
            if (mode in ['velocity', 'bungeecord']) {
                Map pins = deepFreeze
                        ? [velocity: 'velocity-4.4.1-1']
                        : [velocity: 'velocity-4.2.0-30', bungeecord: 'bungeecord-2096']
                if (topology.proxyRuntime != pins[mode] ||
                        !runtimes.any { it.id == topology.proxyRuntime && it.platform == mode }) {
                    errors.add("${topology.id}: missing or mismatched proxy runtime")
                }
            }
            if (mode == 'bungeecord') {
                if (deepFreeze || kernel != 'paper' || dependencies != ['bungeecord', 'bungeeguard']) {
                    errors.add("${topology.id}: invalid BungeeCord dependency set")
                }
            }
            if (kernel == 'craftbukkit' && mode != 'standalone') {
                errors.add("${topology.id}: CraftBukkit is standalone-only")
            }
            if (kernel == 'spigot' && !(minecraft == '1.20.1' && mode != 'velocity')) {
                errors.add("${topology.id}: Spigot is supported only on 1.20.1 outside Velocity")
            }
        }
        Set<String> expectedTopologies = expectedCompatibility.collectMany { version, kernels ->
            kernels.collect { kernel -> "${version}-${kernel}-standalone".toString() } +
                    ["${version}-paper-velocity".toString()] +
                    (version in ['26.4', '26.4.1'] ? [] : ["${version}-paper-bungeecord".toString()])
        } as Set<String>
        if (topologies.size() != rawTopologies.size() || topologyIds != expectedTopologies) {
            errors.add('serverPluginTopologies must cover each standalone backend and each approved Paper proxy network')
        }
        Set<Integer> modPorts = (catalog.targets as List).collectMany { Map target ->
            targetRuntimeSpecs(target).collect { (it.serverPort as Number).intValue() }
        } as Set<Integer>
        if (ports.any { !(it in 1..65535) } || ports.toSet().size() != ports.size() ||
                !ports.toSet().intersect(modPorts).isEmpty() || 25565 in (ports + modPorts)) {
            errors.add('managed ports must be unique across server and proxy roles and must not use LAN port 25565')
        }
    }

    static void validateTargetProfiles(
            Map target,
            Map profiles,
            String loader,
            Map minecraft,
            List<String> errors) {
        Map groups = [
                epochProfile      : profiles.epochs,
                loaderProfile     : profiles.loaders,
                integrationProfile: profiles.integrations,
                buildProfile      : profiles.builds
        ]
        Map selected = [:]
        groups.each { String targetKey, Object rawGroup ->
            Object id = target[targetKey]
            Object entry = rawGroup instanceof Map && id instanceof String
                    ? (rawGroup as Map)[id]
                    : null
            if (!(id instanceof String) || id.isBlank() || !(entry instanceof Map)) {
                errors.add("${target.id}: unknown ${targetKey} '${id}'")
            } else {
                selected[targetKey] = entry as Map
            }
        }

        Map epoch = selected.epochProfile instanceof Map ? selected.epochProfile as Map : [:]
        Set<String> epochCapabilities = REQUIRED_CAPABILITIES -
                ['loaderScreen', 'serverLoader', 'preview', 'guiCapeMaterial', 'updateNotification',
                'serverSignal', 'serverSignalReceiver', 'skinExtensionEnvironment'] as Set
        if ((epoch.keySet() as Set) != ['minecraftEpoch', 'javaRelease', 'clientProviderClass',
                'clientProviderBundle', 'accessBundles', 'previewCapabilities',
                'serverSignalCapabilities', 'serverSignalReceiverCapabilities',
                'capabilities'] as Set ||
                !(epoch.clientProviderClass instanceof String) ||
                !(epoch.clientProviderClass ==~ /[a-zA-Z_$][a-zA-Z0-9_$]*(\.[a-zA-Z_$][a-zA-Z0-9_$]*)+/) ||
                !(epoch.clientProviderBundle instanceof String) ||
                !(epoch.accessBundles instanceof Map) ||
                !(epoch.previewCapabilities instanceof Map) ||
                !(epoch.serverSignalCapabilities instanceof Map) ||
                !(epoch.serverSignalReceiverCapabilities instanceof Map) ||
                !(epoch.capabilities instanceof Map) ||
                ((epoch.capabilities as Map).keySet() as Set) != epochCapabilities) {
            errors.add("${target.id}: invalid epoch profile shape")
        } else {
            if (epoch.minecraftEpoch != minecraft.epoch || epoch.javaRelease != target.java?.release) {
                errors.add("${target.id}: epoch profile differs from Minecraft epoch or Java release")
            }
            (epoch.capabilities as Map).each { Object key, Object implementation ->
                if ((target.capabilities as Map)[key] != implementation) {
                    errors.add("${target.id}: ${key} differs from epoch profile")
                }
            }
            Object accessBundle = (epoch.accessBundles as Map)[loader]
            if (!(accessBundle instanceof String) || accessBundle.isBlank()) {
                errors.add("${target.id}: epoch profile has no access bundle for loader")
            }
            Object previewImplementation = (epoch.previewCapabilities as Map)[loader]
            if (!(previewImplementation instanceof String) || previewImplementation.isBlank()) {
                errors.add("${target.id}: epoch profile has no preview capability for loader")
            } else if ((target.capabilities as Map).preview != previewImplementation) {
                errors.add("${target.id}: preview differs from epoch/loader profile")
            }
            [serverSignal: 'serverSignalCapabilities',
             serverSignalReceiver: 'serverSignalReceiverCapabilities'].each {
                String capability, String profileKey ->
                Object implementation = (epoch[profileKey] as Map)[loader]
                if (!(implementation instanceof String) || implementation.isBlank()) {
                    errors.add("${target.id}: epoch profile has no ${capability} capability for loader")
                } else if ((target.capabilities as Map)[capability] != implementation) {
                    errors.add("${target.id}: ${capability} differs from epoch/loader profile")
                }
            }
        }

        Map loaderProfile = selected.loaderProfile instanceof Map ? selected.loaderProfile as Map : [:]
        if ((loaderProfile.keySet() as Set) !=
                ['loader', 'serverLoader', 'skinExtensionEnvironment'] as Set ||
                loaderProfile.loader != loader ||
                loaderProfile.serverLoader != (target.capabilities as Map).serverLoader ||
                loaderProfile.skinExtensionEnvironment !=
                        (target.capabilities as Map).skinExtensionEnvironment) {
            errors.add("${target.id}: loader profile differs from target loader/server capability")
        }

        Map integration = selected.integrationProfile instanceof Map ? selected.integrationProfile as Map : [:]
        if ((integration.keySet() as Set) != ['loader', 'loaderScreen'] as Set ||
                integration.loader != loader ||
                integration.loaderScreen != (target.capabilities as Map).loaderScreen) {
            errors.add("${target.id}: integration profile differs from loader-screen capability")
        }

        Map build = selected.buildProfile instanceof Map ? selected.buildProfile as Map : [:]
        if ((build.keySet() as Set) != ['loader', 'gradleFamily', 'sourceLayout'] as Set ||
                build.loader != loader ||
                build.gradleFamily != target.gradleFamily ||
                build.sourceLayout != target.sourceLayout) {
            errors.add("${target.id}: build profile differs from target build declaration")
        }
    }

    static Map validateBuildTools(File repositoryRoot, Map catalog, List<String> errors) {
        List plugins = ['loom', 'modDevGradle', 'forgeGradle', 'librarian', 'mixinGradle']
        Set keys = (plugins + ['mixinProcessor', 'mixinExtras', 'devLogin']) as Set
        if (!(catalog.plugins instanceof Map) || catalog.plugins.keySet() != keys ||
                catalog.plugins.values().any { !(it instanceof String) || !it } ||
                plugins.any { !(catalog.plugins[it] ==~ /[0-9]+\.[0-9]+\.[0-9]+/) }) {
            errors.add('plugins must pin every supported build plugin')
        }
        Map families = catalog.gradleFamilies instanceof Map ? catalog.gradleFamilies as Map : [:]
        if (families.keySet() != (['modern', 'forgeLegacy'] as Set)) errors.add('Both Gradle families are required')
        Set<Path> wrapperRoots = [] as Set
        families.each { id, family ->
            if (!(family instanceof Map) || family.keySet() != (['version', 'wrapperPath', 'distributionSha256Sum'] as Set)) {
                errors.add("${id}: invalid Gradle family")
                return
            }
            try {
                String relative = repositoryRelative(repositoryRoot, family.wrapperPath, "${id}.wrapperPath")
                File root = family.wrapperPath == '.' ? repositoryRoot : new File(repositoryRoot, relative)
                if (!wrapperRoots.add(root.toPath().toAbsolutePath().normalize())) errors.add("${id}: duplicate wrapperPath")
                ['gradlew', 'gradlew.bat', 'gradle/wrapper/gradle-wrapper.jar', 'gradle/wrapper/gradle-wrapper.properties'].each {
                    if (!new File(root, it).isFile()) errors.add("${id}: incomplete Gradle wrapper")
                }
                File properties = new File(root, 'gradle/wrapper/gradle-wrapper.properties')
                if (!properties.isFile()) return
                Properties wrapper = new Properties()
                properties.withInputStream { wrapper.load(it) }
                if (!(family.version instanceof String) || !(family.version ==~ /[0-9]+\.[0-9]+\.[0-9]+/) ||
                        wrapper.getProperty('distributionUrl') != "https://services.gradle.org/distributions/gradle-${family.version}-bin.zip") {
                    errors.add("${id}: wrapper distribution differs from catalog")
                }
                if (!(family.distributionSha256Sum instanceof String) || !(family.distributionSha256Sum ==~ /[0-9a-f]{64}/) ||
                        wrapper.getProperty('distributionSha256Sum') != family.distributionSha256Sum) {
                    errors.add("${id}: wrapper SHA-256 differs from catalog")
                }
            } catch (IllegalArgumentException error) {
                errors.add(error.message)
            }
        }
        families
    }

    static String runVersion(String minecraftVersion) {
        minecraftVersion.replaceFirst(/-(snapshot|pre|rc)-[1-9][0-9]*$/, '')
    }

    static void validateRunIdentities(List targets, List<String> errors) {
        Set<String> names = new HashSet<>()
        targets.each { Map target ->
            targetRuntimeSpecs(target).each { Map runtime ->
                String task = IdeaRunConfigurations.taskName(target, runtime.minecraftVersion, 'Client')
                if (!names.add(task)) errors.add("${target.id}: duplicate runtime task ${task}")
            }
        }
    }

    private static boolean familyPatch(String baseline, Object version) {
        stableMinecraftVersion(version) && version.tokenize('.').dropRight(1) == baseline.tokenize('.') &&
                version.tokenize('.').last() != '0' && version.tokenize('.').last().isInteger()
    }

    static boolean validFancyInputs(Map fancy, Set targets) {
        fancy.apiVersions instanceof Map && fancy.apiVersions.keySet() == fancy.versions.keySet() &&
                fancy.apiVersions.values().every { it instanceof String && it ==~ /\d+\.\d+\.\d+/ } &&
                fancy.versions.values().every { it instanceof String && it ==~ /[A-Za-z0-9]{8}/ } &&
                targets.containsAll(fancy.runtimeUnavailableTargets) &&
                fancy.runtimeUnavailableTargets.size() == fancy.runtimeUnavailableTargets.toSet().size() &&
                fancy.runtimeArtifacts.every { id, artifacts ->
                    artifacts instanceof List && (fancy.runtimeUnavailableTargets.contains(id) ? artifacts == [] :
                            artifacts.contains('maven.modrinth:Wq5SjeWM:' + fancy.versions[id]))
                }
    }

    static boolean validLoaderDeclaration(String loader, Map declaration) {
        Set required = ['id', 'version', 'predicate', 'apiVersion', 'apiPredicate', 'modMenuVersion',
                        'gsonVersion', 'mixinExtrasVersion'] as Set
        Set supported = required + (loader == 'fabric' ? ['minimumVersion', 'minimumApiVersion'] :
                loader == 'neoforge' ? ['minimumVersion'] : [])
        if (!declaration.keySet().containsAll(required) || !supported.containsAll(declaration.keySet()) ||
                !(loader in LoaderBackend.ids()) || !(declaration.gsonVersion instanceof String) ||
                !(declaration.gsonVersion ==~ /\d+\.\d+(?:\.\d+)?/) ||
                !(declaration.mixinExtrasVersion ==~ /\d+\.\d+\.\d+/) ||
                !exactLoader(loader, declaration.version) || !(declaration.predicate instanceof String) ||
                declaration.predicate.isBlank()) return false
        if (!declaration.containsKey('minimumVersion')) return true
        Object floor = declaration.minimumVersion
        if (!exactLoader(loader, floor)) return false
        if (loader == 'fabric') return fabricPin(declaration.version, floor, false)
        def build = declaration.version =~ /^(\d+\.\d+\.\d+)\.(\d+)(-beta)?$/
        def minimum = floor =~ /^(\d+\.\d+\.\d+)\.(\d+)(-beta)?$/
        build.matches() && minimum.matches() && build.group(1) == minimum.group(1) &&
                build.group(3) == minimum.group(3) && build.group(2).toBigInteger() >= minimum.group(2).toBigInteger()
    }

    static boolean validFabricApi(Map declaration, String minecraft) {
        Object floor = declaration.getOrDefault('minimumApiVersion', declaration.apiVersion)
        declaration.apiVersion instanceof String && floor instanceof String &&
                fabricPin(declaration.apiVersion, floor, true) && fabricPin(floor, floor, true) &&
                declaration.apiVersion.endsWith('+' + minecraft) && floor.endsWith('+' + minecraft) &&
                declaration.apiPredicate == '>=' + floor
    }

    private static boolean exactLoader(String loader, Object version) {
        version instanceof String && (loader == 'fabric' ? version ==~ /\d+\.\d+\.\d+/ :
                version ==~ /\d+(?:\.\d+){2,3}(?:-(?:beta|alpha|rc)(?:\.\d+)?)?/)
    }

    private static boolean fabricPin(Object version, Object minimum, boolean api) {
        if (!(version instanceof String) || !(minimum instanceof String)) return false
        if (api && !(version ==~ /\d+\.\d+\.\d+\+\d+\.\d+(?:\.\d+)?/)) return false
        String core = version.split('\\+', 2)[0]
        String floor = minimum.split('\\+', 2)[0]
        if (!exactLoader('fabric', core) || !exactLoader('fabric', floor)) return false
        List actual = core.tokenize('.')
        List required = floor.tokenize('.')
        for (int i = 0; i < actual.size(); i++) {
            int order = actual[i].toBigInteger() <=> required[i].toBigInteger()
            if (order != 0) return order > 0
        }
        true
    }

    static void validateCompatibility(
            Map target,
            String loader,
            String minecraft,
            Map loaderDeclaration,
            List<String> errors) {
        if (!target.containsKey('compatibility')) {
            return
        }
        Object raw = target.compatibility
        if (!(raw instanceof Map)) {
            errors.add("${target.id}: compatibility must be an object")
            return
        }
        Map compatibility = raw as Map
        if ((compatibility.keySet() - ['apiVersions', 'modMenuVersions', 'developmentRuntimes']) !=
                ['minecraftVersions', 'loaderVersions', 'serverPorts'] as Set ||
                !(compatibility.minecraftVersions instanceof List) ||
                !(compatibility.loaderVersions instanceof Map) ||
                !(compatibility.serverPorts instanceof Map)) {
            errors.add("${target.id}: invalid compatibility declaration")
            return
        }
        List versions = compatibility.minecraftVersions as List
        Map loaderVersions = compatibility.loaderVersions as Map
        Map serverPorts = compatibility.serverPorts as Map
        if (!versions || versions.any { !stableMinecraftVersion(it) } ||
                versions.drop(1).any { !familyPatch(minecraft, it) } ||
                versions.size() != versions.toSet().size()) {
            errors.add("${target.id}: compatibility Minecraft versions must be unique non-empty strings")
        }
        if (versions && versions.first() != minecraft) {
            errors.add("${target.id}: compatibility must start with the compile-baseline Minecraft version")
        }
        if ((loaderVersions.keySet() as List) != versions ||
                loaderVersions.values().any { !exactLoader(loader, it) ||
                        (loader == 'fabric' && !fabricPin(it, loaderDeclaration.version, false)) }) {
            errors.add("${target.id}: compatibility loader versions must exactly follow Minecraft versions")
        }
        if ((serverPorts.keySet() as List) != versions ||
                serverPorts.values().any { !(it instanceof Integer) ||
                    (it as int) < 1 || (it as int) > 65535 } ||
                serverPorts.values().size() != serverPorts.values().toSet().size()) {
            errors.add("${target.id}: compatibility server ports must exactly follow Minecraft versions")
        }
        if (loaderVersions[minecraft] != loaderDeclaration.version) {
            errors.add("${target.id}: compatibility baseline loader must equal the build dependency")
        }
        if (serverPorts[minecraft] != target.development.serverPort) {
            errors.add("${target.id}: compatibility baseline port must equal the development port")
        }
        if (!(loader in ['fabric', 'neoforge'])) {
            errors.add("${target.id}: compatibility is supported only for Fabric and NeoForge")
        }
        if (compatibility.containsKey('apiVersions') && (loader != 'fabric' ||
                !(compatibility.apiVersions instanceof Map) ||
                compatibility.apiVersions.keySet().toList() != versions ||
                compatibility.apiVersions[minecraft] != loaderDeclaration.apiVersion ||
                compatibility.apiVersions.values().any { !fabricPin(it, loaderDeclaration.apiVersion, true) })) {
            errors.add("${target.id}: compatibility API pins must cover the family and match the baseline")
        }
        if (compatibility.containsKey('modMenuVersions') && (loader != 'fabric' ||
                !(compatibility.modMenuVersions instanceof Map) ||
                compatibility.modMenuVersions.keySet().toList() != versions ||
                compatibility.modMenuVersions[minecraft] != loaderDeclaration.modMenuVersion ||
                compatibility.modMenuVersions.values().any { !(it instanceof String) || it.isBlank() })) {
            errors.add("${target.id}: compatibility Mod Menu pins must cover the family and match the baseline")
        }
        if (!compatibility.containsKey('developmentRuntimes')) return
        if (!(compatibility.developmentRuntimes instanceof List) || !compatibility.developmentRuntimes) {
            errors.add("${target.id}: invalid development runtime list")
            return
        }
        Set keys = ['minecraftVersion', 'runtimeVersion', 'loaderVersion', 'serverPort', 'standalone'] as Set
        if (loader == 'fabric') keys.add('apiVersion')
        Set ids = new HashSet<>()
        Set ports = new HashSet<>(serverPorts.values())
        compatibility.developmentRuntimes.each { row ->
            String id = row instanceof Map && row.minecraftVersion instanceof String ? row.minecraftVersion : ''
            String patch = runVersion(id)
            if (!(row instanceof Map) || row.keySet() != keys || !ids.add(patch) ||
                    !familyPatch(minecraft, patch) || patch in versions ||
                    !(id ==~ /[0-9.]+-(snapshot|pre|rc)-[1-9][0-9]*/) || !id.tokenize('-').last().isInteger() ||
                    row.runtimeVersion != minecraftExperimentalRuntimeVersion(patch, id) ||
                    !exactLoader(loader, row.loaderVersion) || (loader == 'fabric' &&
                    (!fabricPin(row.loaderVersion, loaderDeclaration.version, false) ||
                     !fabricPin(row.apiVersion, loaderDeclaration.apiVersion, true))) ||
                    !(row.serverPort instanceof Integer) || !(row.serverPort in 1..65535) ||
                    !ports.add(row.serverPort) || row.standalone != true) {
                errors.add("${target.id}: invalid development runtime ${id}")
            }
        }
    }

    static Map compatibilityRuntime(Map target, String minecraftVersion) {
        if (!(target.compatibility instanceof Map)) {
            throw new IllegalArgumentException("${target.id}: target has no runtime compatibility matrix")
        }
        Map runtime = targetRuntimeSpecs(target).find { it.minecraftVersion == minecraftVersion }
        if (!runtime) {
            throw new IllegalArgumentException(
                    "${target.id}: unsupported compatibility Minecraft version ${minecraftVersion}")
        }
        runtime.findAll { key, value -> key != 'target' }
    }

    static List<Map> targetRuntimeSpecs(Map target) {
        if (!(target.compatibility instanceof Map)) {
            return [[target: target,
                     minecraftVersion: target.minecraft.version.toString(),
                     loaderVersion: target.loader.version.toString(),
                     serverPort: (target.development.serverPort as Number).intValue(),
                     baseline: true]]
        }
        String baseline = target.minecraft.version.toString()
        List<String> errors = []
        validateCompatibility(target, target.loader.id, baseline, target.loader, errors)
        if (errors) throw new IllegalArgumentException(errors.join('; '))
        Map family = target.compatibility
        List<Map> stable = family.minecraftVersions.collect { String version ->
            [target: target, minecraftVersion: version, runtimeVersion: version,
             loaderVersion: family.loaderVersions[version], apiVersion: family.apiVersions?.get(version) ?: target.loader.apiVersion,
             serverPort: family.serverPorts[version], baseline: version == baseline,
             developmentOnly: false, standalone: false] +
                    (family.modMenuVersions == null ? [:] : [modMenuVersion: family.modMenuVersions[version]])
        }
        stable + (family.developmentRuntimes ?: []).collect { Map row ->
            row + [target: target, baseline: false, developmentOnly: true]
        }
    }

    static void validateAbi(File repositoryRoot, Map catalog, List<String> errors) {
        Map abi
        try {
            abi = loadJson(new File(repositoryRoot, 'gradle/abi-fingerprints.json'))
        } catch (Exception error) {
            errors.add("cannot read ABI fingerprints: ${error.message}")
            return
        }
        if (abi.schemaVersion != 5 || !(abi.implementations instanceof Map)) {
            errors.add('ABI fingerprint schemaVersion must be 5')
            return
        }
        Map<String, String> selected = [:]
        Map<String, Set<String>> epochs = [:].withDefault { [] as Set }
        (catalog.targets as List).each { Object raw ->
            Map target = raw as Map
            (target.capabilities as Map).each { Object kindRaw, Object implementationRaw ->
                if (EXTERNAL_ABI_CAPABILITIES.contains(kindRaw.toString())) return
                Map declaration = capabilityDeclaration(catalog, implementationRaw.toString())
                String implementation = declaration.abiImplementation.toString()
                String kind = kindRaw.toString()
                String previous = selected.putIfAbsent(implementation, kind)
                if (previous != null && previous != kind) {
                    errors.add("${implementation}: selected for conflicting ABI kinds")
                }
                epochs[implementation].add((target.minecraft as Map).epoch.toString())
            }
        }
        Map implementations = abi.implementations as Map
        if ((implementations.keySet() as Set) != (selected.keySet() as Set)) {
            errors.add('ABI baselines must exactly cover selected ABI implementations')
        }
        implementations.each { Object idRaw, Object entryRaw ->
            String id = idRaw.toString()
            if (!(entryRaw instanceof Map)) {
                errors.add("${id}: invalid ABI entry")
                return
            }
            Map entry = entryRaw as Map
            if (entry.kind != selected[id]) {
                errors.add("${id}: ABI kind differs from catalog")
            }
            if (!(entry.epochs instanceof List) || (entry.epochs as Set) != epochs[id]) {
                errors.add("${id}: ABI epochs differ from selecting targets")
            }
            if (!(entry.classes instanceof List) || !(entry.classes as List)) {
                errors.add("${id}: ABI classes must be non-empty")
            }
            if (!validAbiDeclarationHash(entry.baselineSha256)) {
                errors.add("${id}: invalid ABI declaration hash")
            }
        }
        Set<String> catalogProfiles = (catalog.targets as List).collect { it.epochProfile.toString() } as Set
        Map resolved = abi.resolvedByProfile instanceof Map ? abi.resolvedByProfile as Map : [:]
        if ((resolved.keySet() as Set) != catalogProfiles) {
            errors.add('resolved ABI baselines must exactly cover selected API profiles')
        }
        resolved.each { Object profile, Object rawProfiles ->
            if (!(rawProfiles instanceof Map)) {
                errors.add("${profile}: resolved ABI baseline must be an object")
                return
            }
            Set<String> profileEpochs = (catalog.targets as List)
                    .findAll { it.epochProfile.toString() == profile.toString() }
                    .collect { it.minecraft.epoch.toString() } as Set
            Set<String> required = epochs.findAll { String id, Set values -> !(values.intersect(profileEpochs)).isEmpty() }.keySet() as Set
            if ((rawProfiles.keySet() as Set) != required) {
                errors.add("${profile}: resolved ABI implementations differ from selected profile")
            }
            (rawProfiles as Map).each { Object implementation, Object rawClasses ->
                if (!(rawClasses instanceof Map) || (rawClasses as Map).any { Object name, Object digest -> !(digest instanceof String) || !(digest ==~ /[0-9a-f]{64}/) }) {
                    errors.add("${profile}/${implementation}: invalid resolved ABI class hashes")
                }
            }
        }
    }

    static boolean validAbiDeclarationHash(Object value) {
        value instanceof String && value ==~ /[0-9a-f]{64}/ && value != '0' * 64
    }

    static void validatePublicationDependencies(Map catalog, List<String> errors) {
        Map dependencies = catalog.publicationDependencies instanceof Map
                ? catalog.publicationDependencies as Map : [:]
        Set<String> expectedIds = [
                'fabric_api', 'yet_another_config_lib_v3', 'sqlite_jdbc', 'cpm_fabric', 'cpm_forge'
        ] as Set
        if ((dependencies.keySet() as Set) != expectedIds) {
            errors.add('publicationDependencies must declare Fabric API, YACL, SQLite JDBC, and loader-specific CPM projects')
            return
        }
        Set<String> loaderIds = LoaderBackend.ids()
        dependencies.each { Object idRaw, Object declarationRaw ->
            String id = idRaw.toString()
            if (!(declarationRaw instanceof Map)) {
                errors.add("${id}: publication dependency must be an object")
                return
            }
            Map declaration = declarationRaw as Map
            Map dependencyPlatforms = declaration.platforms instanceof Map
                    ? declaration.platforms as Map : [:]
            Map modrinth = dependencyPlatforms.modrinth instanceof Map
                    ? dependencyPlatforms.modrinth as Map : [:]
            Map curseforge = dependencyPlatforms.curseforge instanceof Map
                    ? dependencyPlatforms.curseforge as Map : [:]
            Set loaders = declaration.loaders instanceof List
                    ? (declaration.loaders as List).collect { it.toString() } as Set : [] as Set
            if ((declaration.keySet() as Set) != ['modId', 'loaders', 'type', 'platforms'] as Set ||
                    !(declaration.modId instanceof String) || declaration.modId.isBlank() ||
                    loaders.isEmpty() || !loaderIds.containsAll(loaders) ||
                    !(declaration.type in ['required', 'optional']) ||
                    (dependencyPlatforms.keySet() as Set) != ['modrinth', 'curseforge'] as Set ||
                    (modrinth.keySet() as Set) != ['projectId'] as Set ||
                    !(modrinth.projectId ==~ /[A-Za-z0-9]{8}/) ||
                    (curseforge.keySet() as Set) != ['projectId', 'slug'] as Set ||
                    !(curseforge.projectId instanceof Integer) ||
                    (curseforge.projectId as int) <= 0 ||
                    !(curseforge.slug ==~ /[a-z0-9][a-z0-9_-]*/)) {
                errors.add("${id}: invalid publication dependency declaration")
            }
        }
        Map fabric = dependencies.fabric_api as Map
        if (fabric.type != 'required' || (fabric.loaders as Set) != ['fabric'] as Set) {
            errors.add('Fabric API must be required only for Fabric')
        }
        Map<String, Set<String>> optionalLoaders = [
                yet_another_config_lib_v3: loaderIds,
                sqlite_jdbc: loaderIds,
                cpm_fabric: ['fabric'] as Set,
                cpm_forge: ['forge', 'neoforge'] as Set
        ]
        optionalLoaders.each { String id, Set<String> expectedLoaders ->
            Map declaration = dependencies[id] as Map
            if (declaration.type != 'optional' || (declaration.loaders as Set) != expectedLoaders) {
                errors.add("${id} must be optional for ${expectedLoaders}")
            }
        }
    }

    static Map<String, Set<String>> classifyAffected(
            File repositoryRoot,
            Map catalog,
            Collection<String> rawPaths,
            Collection<Map> historicalCatalogs = []) {
        Map<String, Set<String>> affected = [:].withDefault { [] as Set }
        List targets = catalog.targets as List
        Set<String> targetIds = targets.collect { it.id.toString() } as Set
        List<String> serverInputs = catalog.serverPlugin instanceof Map &&
                catalog.serverPlugin.productionInputs instanceof Map
                ? (catalog.serverPlugin.productionInputs.server as List).collect { it.toString() }
                : []
        Set<String> serverBuildFiles = serverInputs.findAll { it.endsWith('/src/main') }.collect {
            it.substring(0, it.length() - '/src/main'.length()) + '/build.gradle'
        } as Set<String>
        Map<String, Set<String>> sourceOwners = [:].withDefault { [] as Set }
        Map<String, Set<String>> historicalSourceOwners = [:].withDefault { [] as Set }
        Closure<Void> collectSourceOwners = { Map sourceCatalog, Map<String, Set<String>> owners ->
            (sourceCatalog.targets as List).each { Object raw ->
                Map target = raw as Map
                String targetId = target.id.toString()
                if (!targetIds.contains(targetId)) return
                Map sources = resolveTargetSources(repositoryRoot, sourceCatalog, target)
                (sources.java as List).each { String root -> owners[root].add(targetId) }
                (sources.resources as List).each { String root -> owners[root].add(targetId) }
                if (sourceCatalog.resourceProducers instanceof Map &&
                        sourceCatalog.resourceProducers.canonicalBlockbench instanceof String) {
                    String producer = repositoryRelative(repositoryRoot,
                            sourceCatalog.resourceProducers.canonicalBlockbench,
                            'resourceProducers.canonicalBlockbench')
                    owners[producer].add(targetId)
                }
            }
        }
        collectSourceOwners(catalog, sourceOwners)
        historicalCatalogs.each { Map historicalCatalog ->
            collectSourceOwners(historicalCatalog, historicalSourceOwners)
        }
        rawPaths.each { String raw ->
            String path = raw.startsWith('./') ? raw.substring(2) : raw
            boolean removedRootChangelog = !new File(repositoryRoot, path).exists() &&
                    path ==~ /[A-Z][A-Z0-9_]*_CHANGELOG\.md/
            if (path == 'gradle/version.properties') {
                targetIds.each { affected[it].add('version-promotion') }
                return
            }
            if (path in ['CHANGELOG.md', 'PLUGIN_CHANGELOG.md', 'README.md', '.gitignore'] ||
                removedRootChangelog ||
                path.startsWith('.github/') || path.startsWith('.idea/') || path.startsWith('pub/') ||
                path.contains('/src/test/') || path.contains('/src/testFixtures/')) {
                return
            }
            if (serverInputs.any { path == it || path.startsWith(it + '/') } ||
                    serverBuildFiles.contains(path)) {
                return
            }
            Map target = targets.find { path == it.path || path.startsWith(it.path.toString() + '/') } as Map
            if (target != null) {
                affected[target.id.toString()].add("target-local:${target.path}")
                return
            }
            Map relocatedTarget = targets.find {
                String previousPath = "targets/${it.loader.id}/${it.minecraft.version}"
                path == previousPath || path.startsWith(previousPath + '/')
            } as Map
            if (relocatedTarget != null) {
                affected[relocatedTarget.id.toString()].add("target-relocated:${relocatedTarget.path}")
                return
            }
            List matches = sourceOwners.findAll { String root, Set owners -> path == root || path.startsWith(root + '/') }.collectMany { it.value as List }
            if (matches) {
                matches.each { affected[it].add('source') }
                return
            }
            List historicalMatches = historicalSourceOwners.findAll { String root, Set owners ->
                path == root || path.startsWith(root + '/')
            }.collectMany { it.value as List }
            if (historicalMatches) {
                historicalMatches.each { affected[it].add('historical-source') }
                return
            }
            if (path.startsWith('compat/capabilities/') &&
                    !new File(repositoryRoot, path).exists()) {
                targetIds.each { affected[it].add('removed-capability-source') }
                return
            }
            if (path.endsWith('/build.gradle')) {
                String module = path.substring(0, path.length() - '/build.gradle'.length())
                Set<String> moduleOwners = sourceOwners.findAll { String root, Set owners ->
                    root == module || root.startsWith(module + '/')
                }.collectMany { it.value as List } as Set
                if (!moduleOwners.isEmpty()) {
                    moduleOwners.each { affected[it].add('module-build') }
                    return
                }
            }
            if (path.startsWith('gradle/') || path == 'build.gradle' || path == 'settings.gradle' || path in ['LICENSE', 'NOTICE']) {
                targetIds.each { affected[it].add('shared-build') }
                return
            }
            throw new IllegalArgumentException("cannot map changed production/build path to targets: ${path}")
        }
        affected
    }

    static Map affectedResult(
            File repositoryRoot,
            Map catalog,
            Collection<String> rawPaths,
            Collection<Map> historicalCatalogs = []) {
        Map<String, Set<String>> reasons = classifyAffected(
                repositoryRoot, catalog, rawPaths, historicalCatalogs)
        List<String> ids = (catalog.targets as List).collect { it.id.toString() }.findAll { reasons.containsKey(it) && !reasons[it].isEmpty() }
        [paths: rawPaths as List, targetIds: ids, reasons: reasons.collectEntries { String id, Set<String> values -> [id, values.sort()] }]
    }

    static String sha256(byte[] bytes) {
        MessageDigest.getInstance('SHA-256').digest(bytes).encodeHex().toString()
    }

    static String json(Object value) {
        JsonOutput.prettyPrint(JsonOutput.toJson(value)) + '\n'
    }
}
