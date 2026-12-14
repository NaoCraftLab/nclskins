package com.naocraftlab.skins.buildlogic

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.FileVisitResult
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.regex.Pattern

final class SemanticVerifier {
    private static List<Path> canonicalFiles(Path root, Path sourceRoot = root) {
        List<Path> files = []
        Files.walkFileTree(sourceRoot, new SimpleFileVisitor<Path>() {
            @Override
            FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                String name = directory.fileName.toString()
                Path relative = root.relativize(directory)
                List<String> segments = relative.collect { it.toString() }
                if (directory != root && (segments.first().startsWith('.')
                        || relative.toString() == 'runs'
                        || (name in ['build', '.gradle'] && !segments.contains('src')))) {
                    return FileVisitResult.SKIP_SUBTREE
                }
                FileVisitResult.CONTINUE
            }

            @Override
            FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile()) files.add(file)
                FileVisitResult.CONTINUE
            }
        })
        files
    }

    static final Set<String> REQUIRED_KEYS = [
            'gui', 'guiCapeMaterial', 'textures', 'preview', 'appearance', 'loaderScreen', 'session',
            'clientExecutor', 'filePicker', 'bundledSkin', 'currentAppearance',
            'updateNotification', 'skinExtensionEnvironment',
            'serverSignal', 'serverSignalReceiver',
        'serverProfileVerification', 'serverProfileMutation', 'serverTracking',
        'serverPlayerInfoPublication', 'serverLoader'
    ] as Set
    static final Set<String> TOP_LEVEL_KEYS = ['schemaVersion', 'capabilityKeys', 'sharedSuites', 'implementations'] as Set
    static final Set<String> IMPLEMENTATION_KEYS = ['capabilityKey', 'sharedSuite', 'leafSource'] as Set
    static final Set<String> SUITE_KEYS = ['tests', 'supportSources', 'semantics'] as Set
    static final Map<String, String> EXPECTED_SUITE_BY_KEY = [
            gui              : 'view-host-contract', guiCapeMaterial: 'cape-material-preview',
            textures: 'texture-ownership-and-normalization',
            preview: 'scoped-preview-contract', appearance: 'appearance-orchestration',
            loaderScreen     : 'client-loader-lifecycle',
        session: 'session-boundary', filePicker: 'picker-coordination',
            clientExecutor   : 'client-executor-contract',
            bundledSkin      : 'resource-pack-access-contract',
            currentAppearance: 'current-appearance-contract',
        updateNotification: 'update-notification-contract',
        skinExtensionEnvironment: 'skin-extension-environment',
        serverSignal: 'server-refresh-notification',
        serverSignalReceiver: 'server-refresh-reception',
        serverProfileVerification: 'official-server-profile',
        serverProfileMutation: 'vanilla-observer-republication',
        serverTracking: 'vanilla-observer-republication',
        serverPlayerInfoPublication: 'vanilla-observer-republication',
        serverLoader: 'server-loader-lifecycle'
    ]
    static final Map<String, List<String>> SUITE_MARKERS = [
            'cape-material-preview': ['equalCapePixelsSuppressThumbnailGlintWithoutMutatingProviderMaterial',
                                      'replacementKeepsInstalledFrameAndGlintTogetherUntilSuccessOrRetirement'],
            'view-host-contract'           : ['ViewSpecGoldenTest', 'selectAllOnFocusAcquire', 'ViewNavigationPolicyTest', 'VanillaListSurfaceTest', 'VanillaListSurface.Boundaries', 'compositeCardHovered', 'submitActionId'],
            'texture-ownership-and-normalization': ['TextureRegistryTck', 'PlayerSkinTextureNormalizer', 'NativePlayerSkinLifecycle', 'NativeTextureUploadTracker'],
            'scoped-preview-contract'            : ['PreviewIntent', 'EDITOR_DRAFT', 'EditorPreviewSession', 'EditorPreviewClock', 'ExactLocalPlayerScope', 'CenteredPipPreviewTransform', 'ScreenOwnedRenderTarget', 'PreviewSkinSourceTest'],
            'appearance-orchestration'           : ['AppearanceRefreshCoordinator', 'AppearanceReconnectTracker', 'AppearanceOverrideController', 'deferredReplacementRemainsActiveAndCanAttachWhenPlayerBecomesReady', 'SUPERSEDED', 'DEFERRED'],
            'client-loader-lifecycle'      : ['ClientProcessHost', 'afterReconnect', 'close'],
        'session-boundary': ['SessionValidationService', 'withSession', 'SECRET'],
            'client-executor-contract'     : ['ClientCapabilityContractsTest', 'ClientExecutor'],
        'picker-coordination': ['FilePickerCoordinator', 'concurrent'],
            'resource-pack-access-contract': ['ResourcePackSkinCatalog', 'CatalogGenerationTracker', 'selectedPackMenuRanks'],
        'current-appearance-contract'  : ['CurrentPlayerAppearanceSource', 'currentPlayerAppearance'],
        'update-notification-contract' : [
                'selectorFiltersByExactTargetBeforeChannelAndVersion',
                'redirectTimeoutAndMalformedJsonFailSilentWithoutRetry',
                'contentLengthAndStreamLimitsStopOversizedBodies'],
        'server-refresh-notification': ['ServerAppearanceRefreshNotifier', 'AppearanceRefreshSignalProtocol', 'RemoteAppearanceImpact', 'CONFIRMED_CHANGED', 'confirmedReconciliationStillNotifiesAfterGalleryCloses', 'postMutationLocalFailureStillNotifiesServerWithoutPublishingOutcomeData', 'confirmedPartialReconciliationSignalsExactlyOnce', 'disconnectedConfirmedSignalIsDroppedAndNeverReplayedAfterReconnect', 'readerOrConcurrentLoserWithoutOwnedOutcomeNeverSignals'],
        'server-refresh-reception': ['AppearanceRefreshSignalProtocolTest', 'signalIsVersionedDirectionBoundAndCarriesNoData', 'MinecraftServerAppearanceService', 'oneThousandDistinctSignalsAreAdmittedAndDrainWithoutLocalDrops', 'oneFiveTenAndFiftyChangesPerSecondAllConvergeAfterTheBurst'],
        'official-server-profile': ['OfficialSessionProfileClient', 'OfficialTextureAppearanceParser', 'timestampTransportAndSignatureChangesDoNotChangeTheSemanticKey', 'parsesRetryAfterDeltaAndHttpDateWithSafeFallback', 'mismatchedOfficialIdentityIsRejectedBeforePublication'],
        'vanilla-observer-republication': ['VanillaBatchAppearancePublisher', 'continuesAcrossTicksAndNeverExceedsDeliveryBudget', 'reportsTotalAndMaximumPlatformThreadTimeSeparatelyAcrossTicks', 'semanticCompletionResumesOnFollowingLogicalTickWithoutFreshSameTickBudget', 'retriesFailedRetrackBeforeCompletingAndRestoresExactPair', 'cancelledHeadRetainsRetrackBarrierUntilRecoveryBeforeNextInstall', 'sixtyFourActorBatchKeepsOneRecipientFanoutAcrossOneThousandPlayers', 'watcherChannelRetracksBeforeLargeTabOnlyTail', 'explicitSupersedeFencesAdmittedIntentAndDoesNotPoisonFutureIntent', 'concurrentIntentCannotEnterBetweenLatestCheckAndProfileInstall', 'visibilityPortPreventsProfileDisclosureToHiddenRecipient', 'oneThousandDistinctSignalsAreAdmittedAndDrainWithoutLocalDrops', 'oneFiveTenAndFiftyChangesPerSecondAllConvergeAfterTheBurst', 'reconciliationAttemptsAreBoundedToOnePerFollowingTick', 'successfulWatcherRetryRefreshesWorldPairAfterInitializeFailure'],
        'server-loader-lifecycle': ['eligibilityRequiresOnlineIdentityOrExplicitAttestedProxyOptIn', 'trustedProxyForwarding', 'defaultsMatchThePortableScaleContract', 'sameListenerRegistrationIsIdempotentAndIdentityBound', 'changedAssuranceRotatesGenerationAndSupersedesInFlightTrust', 'reconnectSupersedesOldGenerationAndLateDisconnectCannotRemoveNewBinding'],
        'skin-extension-environment': ['SkinExtensionResourceDetectorTest', 'synthetic failure', 'MALFORMED_EXPRESSIVE_DATA', 'SkinExtensionEnvironment'],
    ]
    static final Pattern PLATFORM_IMPORT = Pattern.compile('(?m)^\\s*import\\s+(?:com\\.mojang\\.authlib(?:\\.|;)|net\\.minecraft(?:\\.|;)|net\\.fabricmc(?:\\.|;)|net\\.neoforged(?:\\.|;)|net\\.minecraftforge(?:\\.|;)|org\\.bukkit(?:\\.|;)|org\\.spongepowered\\.asm(?:\\.|;))')
    static final Pattern VERSION_NAMED_PACKAGE = Pattern.compile(
            '(?m)^\\s*package\\s+[a-zA-Z0-9_.]*\\.(?:mc[0-9]+|v[0-9]+(?:_[0-9]+)+|(?:legacy|paper)[0-9]+)(?:\\.[a-zA-Z0-9_]+)*\\s*;')
    static final Pattern VERSION_NAMED_JAVA_IDENTIFIER = Pattern.compile(
            '\\b[A-Za-z_$][A-Za-z0-9_$]*(?:1201|1211|12111|261|262|263)[A-Za-z0-9_$]*\\b')
    static final Pattern VERSION_NAMED_CODE_ID = Pattern.compile(
            '(?:^|[._-])(?:mc)?(?:1[._-]?20(?:[._-]?1)?|1[._-]?21(?:[._-]?(?:1|11))?|26[._-]?[123]|1201|1211|12111|261|262|263)(?:$|[._-])')

    static List<String> verify(Path root, Map catalog, Map abi, Map coverage) {
        List<String> errors = []
        if (coverage.schemaVersion != 1) errors.add('capability semantic coverage schemaVersion must be 1')
        if ((coverage.keySet() as Set) != TOP_LEVEL_KEYS) errors.add("capability semantic coverage must contain exactly ${TOP_LEVEL_KEYS.sort()}")
        if (!(coverage.capabilityKeys instanceof List) || (coverage.capabilityKeys as Set) != REQUIRED_KEYS || coverage.capabilityKeys.size() != REQUIRED_KEYS.size()) errors.add("capabilityKeys must contain exactly ${REQUIRED_KEYS.sort()}")
        Map<String, String> selected = [:]
        Map<String, List<Map>> targetsByImplementation = [:].withDefault { [] }
        catalog.targets.each { Map target ->
            REQUIRED_KEYS.each { String key ->
                String implementation = target.capabilities[key]?.toString()
                if (implementation == null || implementation.isBlank()) {
                    errors.add("${target.id}: missing ${key} implementation")
                } else {
                    if (selected.containsKey(implementation) && selected[implementation] != key) errors.add("${implementation}: selected as both ${selected[implementation]} and ${key}")
                    selected.putIfAbsent(implementation, key)
                    targetsByImplementation[implementation].add(target)
                }
            }
        }
        Map implementations = coverage.implementations instanceof Map ? coverage.implementations as Map : [:]
        if ((implementations.keySet() as Set) != (selected.keySet() as Set)) errors.add("semantic manifest must exactly cover selected native implementation IDs; missing=${(selected.keySet() - implementations.keySet()).sort()}, unused=${(implementations.keySet() - selected.keySet()).sort()}")
        Map abiImplementations = abi.implementations instanceof Map ? abi.implementations as Map : [:]
        Map declarations = catalog.capabilityImplementations as Map
        Set<String> usedSuites = [] as Set
        Map<Path, Set<Path>> leafBundleRoots = [:]
        implementations.each { Object rawId, Object rawEntry ->
            String implementation = rawId.toString()
            if (!(rawEntry instanceof Map) || (rawEntry.keySet() as Set) != IMPLEMENTATION_KEYS) {
                errors.add("${implementation}: implementation must contain exactly ${IMPLEMENTATION_KEYS.sort()}")
                return
            }
            Map entry = rawEntry as Map
            String key = entry.capabilityKey?.toString()
            if (key != selected[implementation]) errors.add("${implementation}: manifest kind ${key} does not match catalog kind ${selected[implementation]}")
            Map declaration = declarations[implementation] instanceof Map ? declarations[implementation] as Map : [:]
            String abiId = declaration.abiImplementation?.toString()
            String abiKind = abiImplementations[abiId] instanceof Map ? abiImplementations[abiId].kind?.toString() : null
            if (key == 'updateNotification') {
                if (abiId != implementation || abiImplementations.containsKey(abiId)) {
                    errors.add("${implementation}: update ABI must be external and exact")
                }
            } else if (abiKind != selected[implementation]) {
                errors.add("${implementation}: ABI kind ${abiKind} does not match catalog kind ${selected[implementation]}")
            }
            String suite = entry.sharedSuite?.toString()
            if (suite == null || suite.isBlank()) errors.add("${implementation}: sharedSuite must be non-empty")
            else {
                usedSuites.add(suite)
                if (suite != EXPECTED_SUITE_BY_KEY[key]) errors.add("${implementation}: ${key} leaves must use ${EXPECTED_SUITE_BY_KEY[key]}, got ${suite}")
            }
            Path source = repositoryFile(root, entry.leafSource, "${implementation}.leafSource", errors)
            if (source == null) return
            String bundle = declaration.bundle?.toString()
            Set<Path> roots = bundleRoots(root, catalog.sourceBundles as Map, bundle)
            Set<Path> previousRoots = leafBundleRoots.putIfAbsent(source, roots)
            if (previousRoots != null && previousRoots.intersect(roots).isEmpty()) errors.add("${implementation}: shared leaf source ${root.relativize(source)} must be selected through one intentional common bundle")
            boolean buildOwnedNativeUpdate = implementation == 'native-static-catalog' &&
                    root.relativize(source).toString().replace('\\', '/') ==
                    'gradle/build-logic/src/main/groovy/com/naocraftlab/skins/buildlogic/MetadataRenderer.groovy'
            if (!buildOwnedNativeUpdate &&
                    (roots.isEmpty() || !roots.any { source.startsWith(it) })) {
                errors.add("${implementation}: leaf source ${root.relativize(source)} is outside its catalog-selected source bundle")
            }
            String leafText = Files.readString(source)
            if (key == 'gui') {
                leafText = guiHostSources(roots)
            }
            verifyLeaf(implementation, key, leafText, errors)
            if (key == 'textures' && implementation in ['identifier-texture-registry', 'identifier-provider-texture-registry']) {
                verifyIdentifierTextureBackend(implementation, roots, errors)
            }
            if (implementation == 'identifier-submission') {
                verifyIdentifierSubmissionGuiBundle(roots, errors)
            }
            if (key == 'preview') verifyPreviewBundle(implementation, roots, errors)
        }
        verifySuites(root, coverage.sharedSuites, usedSuites, errors)
        verifyCapeGuiMaterialResources(root, catalog, selected, errors)
        verifyCapeEntityMaterials(root, catalog, errors)
        verifyRuntimeBoundary(root, errors)
        verifyPublicationBoundary(root, errors)
        verifyBuiltInPackRegistration(root, errors)
        verifyMixinInjectionPolicy(root, errors)
        verifyCapeProjectionBindings(root, catalog, errors)
        verifyCompatibilityReflectionPolicy(root, errors)
        verifyVersionNamespaceScope(root, catalog, errors)
        verifyCatalogCodeIdentifiers(catalog, abi, errors)
        verifyResourceFileNames(root, errors)
        errors
    }

    static void verifyCapeGuiMaterialResources(Path root, Map catalog, Map<String, String> selected,
                                               List<String> errors) {
        Map declarations = catalog.capabilityImplementations as Map
        Map bundles = catalog.sourceBundles as Map
        selected.findAll { String implementation, String key -> key == 'guiCapeMaterial' }.each {
            String implementation, String key ->
                String bundleId = declarations[implementation]?.bundle?.toString()
                Map bundle = bundles[bundleId] instanceof Map ? bundles[bundleId] as Map : [:]
                List<String> resources = bundle.resources instanceof List ? bundle.resources as List<String> : []
                List<Path> fragments = resources.collect { String resource ->
                    root.resolve(resource).resolve('assets/nclskins/shaders/core/gui_cape_foil.fsh')
                }.findAll { Path candidate -> Files.isRegularFile(candidate) }
                if (fragments.size() != 1) {
                    errors.add("${implementation}: exactly one packaged cape GUI foil fragment shader is required")
                    return
                }
                String fragment = Files.readString(fragments.first()).replaceAll('\\s+', ' ')
                ['texture(Sampler0', 'texture(Sampler1', 'discard;', 'fragColor = vec4(', 'cape.a);'].each {
                    String marker ->
                        if (!fragment.contains(marker)) {
                            errors.add("${implementation}: cape GUI foil shader lacks alpha-masked marker '${marker}'")
                        }
                }
                if (!implementation.startsWith('cape-gui-foil-immediate')) {
                    boolean combined = implementation.startsWith('cape-gui-foil-extraction-combined')
                    String transforms = combined
                            ? 'layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; mat4 TextureMat; vec4 ColorModulator; vec3 ModelOffset; };'
                            : 'layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; vec3 ModelOffset; mat4 TextureMat; };'
                    String globals = combined
                            ? 'layout(std140) uniform Globals { ivec3 CameraBlockPos; float GlintAlpha; vec3 CameraOffset; float GameTime; vec2 ScreenSize; int MenuBlurRadius; int UseRgss; };'
                            : 'layout(std140) uniform Globals { ivec3 CameraBlockPos; vec3 CameraOffset; vec2 ScreenSize; float GlintAlpha; float GameTime; int MenuBlurRadius; int UseRgss; };'
                    if (!fragment.contains(transforms) || !fragment.contains(globals)) {
                        errors.add("${implementation}: cape GUI foil uniform layout differs from the selected native GUI shader ABI")
                    }
                    if (!fragment.contains('GameTime * vec2(180.0, -120.0)')) {
                        errors.add("${implementation}: cape GUI foil motion must convert normalized day time to the intended scroll rate")
                    }
                }
                if (implementation.startsWith('cape-gui-foil-immediate')) {
                    for (String extension : ['json', 'vsh']) {
                        Path stage = fragments.first().resolveSibling("gui_cape_foil.${extension}")
                        if (!Files.isRegularFile(stage)) {
                            errors.add("${implementation}: packaged classic cape GUI foil shader lacks ${extension} stage")
                        }
                    }
                    Path declaration = fragments.first().resolveSibling('gui_cape_foil.json')
                    if (Files.isRegularFile(declaration)) {
                        Map blend = CatalogTools.loadJson(declaration.toFile()).blend as Map
                        if (blend != [func: 'add', srcrgb: 'srcalpha', dstrgb: '1-srcalpha']) {
                            errors.add("${implementation}: classic cape GUI foil shader must preserve source-alpha blending")
                        }
                    }
                }
        }
    }

    static void verifyBuiltInPackRegistration(Path root, List<String> errors) {
        Path hooks = root.resolve(
                'client-contract/src/main/java/com/naocraftlab/skins/client/MinecraftClientHooks.java')
        String hookText = Files.readString(hooks)
        if (hookText.contains('afterScreenFrame') || hookText.contains(', F>')) {
            errors.add('MinecraftClientHooks must not expose an unconsumed frame callback')
        }

        Path descriptor = root.resolve(
                'client-contract/src/main/java/com/naocraftlab/skins/client/BuiltInClientPackDescriptor.java')
        String descriptorText = Files.readString(descriptor)
        ['"nclskins"', '"mojang_collections"', '"resourcepacks/mojang_collections"',
         '"pack.nclskins.mojang_collections.name"', '"cape_catalog_reload"',
         'Activation.DEFAULT_ENABLED', 'Position.BOTTOM'].each { String token ->
            if (!descriptorText.contains(token)) {
                errors.add("built-in pack descriptor is missing ${token}")
            }
        }

        List<String> registrations = [
                'loader/fabric/immediate/src/main/java/com/naocraftlab/skins/loader/fabric/FabricBuiltInPackRegistrar.java',
                'loader/fabric/submission/src/main/java/com/naocraftlab/skins/loader/fabric/FabricBuiltInPackRegistrar.java',
                'loader/fabric/extraction/src/main/java/com/naocraftlab/skins/loader/fabric/FabricBuiltInPackRegistrar.java',
                'loader/forge/client/src/main/java/com/naocraftlab/skins/loader/forge/client/NclSkinsForgeClientEvents.java',
                'loader/neoforge/immediate/src/main/java/com/naocraftlab/skins/loader/neoforge/NclSkinsNeoForgeClient.java',
                'loader/neoforge/extraction/src/main/java/com/naocraftlab/skins/loader/neoforge/NclSkinsNeoForgeClient.java'
        ]
        registrations.each { String relative ->
            String text = Files.readString(root.resolve(relative))
            if (!text.contains('BuiltInClientPackDescriptor.MOJANG_COLLECTIONS')) {
                errors.add("${relative}: built-in pack registration must use the common descriptor")
            }
            ['mojang_collections', 'pack.nclskins.mojang_collections.name',
             'cape_catalog_reload'].each { String duplicated ->
                if (text.contains('"' + duplicated + '"')) {
                    errors.add("${relative}: duplicated built-in pack value ${duplicated}")
                }
            }
        }

        canonicalFiles(root).stream().withCloseable { stream ->
            stream.filter { Path source ->
                String relative = root.relativize(source).toString().replace('\\', '/')
                Files.isRegularFile(source) && relative.contains('/src/main/java/')
                        && relative.endsWith('.java') && !relative.startsWith('build/')
                        && !relative.contains('/build/')
            }.forEach { Path source ->
                if (Files.readString(source).contains('afterScreenFrame')) {
                    errors.add("${root.relativize(source)}: unconsumed afterScreenFrame remains")
                }
            }
        }
    }

    static void verifyVersionNamespaceScope(Path root, Map catalog, List<String> errors) {
        canonicalFiles(root).stream().withCloseable { stream ->
            stream.filter { Path source ->
                String relative = root.relativize(source).toString().replace('\\', '/')
                !relative.startsWith('.') && Files.isRegularFile(source) && relative.contains('/src/main/java/') &&
                        relative.endsWith('.java') && !relative.startsWith('build/') &&
                        !relative.contains('/build/') && !relative.startsWith('runs/')
            }.forEach { Path source ->
                verifyVersionNamespace(
                        root.relativize(source).toString().replace('\\', '/'),
                        Files.readString(source),
                        [] as Set<String>,
                        errors)
            }
        }
        verifySourceModuleDirectoryNames(root, errors)
    }

    static void verifySourceModuleDirectoryNames(Path root, List<String> errors) {
        Set<String> moduleDirectories = [] as Set<String>
        [root.resolve('compat'), root.resolve('loader'), root.resolve('server-plugin-adapters')]
                .findAll(Files::isDirectory)
                .each { Path sourceRoot ->
                    canonicalFiles(root, sourceRoot).stream().withCloseable { stream ->
                        stream.filter(Files::isRegularFile).forEach { Path source ->
                            String relative = root.relativize(source).toString().replace('\\', '/')
                            int sourceMarker = relative.indexOf('/src/')
                            if (sourceMarker > 0 && !relative.contains('/build/')) {
                                moduleDirectories.add(relative.substring(0, sourceMarker))
                            }
                        }
                    }
                }
        moduleDirectories.sort().each { String relative ->
            verifySourceModuleDirectoryName(relative, errors)
        }
    }

    static void verifySourceModuleDirectoryName(String relative, List<String> errors) {
        verifyCodeIdentifier('source module directory', relative, errors)
    }

    static void verifyVersionNamespace(
            String relative, String text, Set<String> epochs, List<String> errors) {
        if (VERSION_NAMED_PACKAGE.matcher(text).find()) {
            errors.add("${relative}: version-named package is forbidden; use an API-semantic namespace")
        }
        String identifiers = text.replaceAll('(?m)^\\s*package\\s+[^;]+;', '')
        if (VERSION_NAMED_JAVA_IDENTIFIER.matcher(identifiers).find()) {
            errors.add("${relative}: version-named Java identifier is forbidden; use an API-semantic name")
        }
    }

    static void verifyCatalogCodeIdentifiers(Map catalog, Map abi, List<String> errors) {
        (catalog.sourceBundles as Map).keySet().each { Object rawId ->
            verifyCodeIdentifier('source bundle', rawId.toString(), errors)
        }
        (catalog.capabilityImplementations as Map).each { Object rawId, Object rawEntry ->
            verifyCodeIdentifier('capability implementation', rawId.toString(), errors)
            if (rawEntry instanceof Map) {
                verifyCodeIdentifier(
                        "${rawId}.abiImplementation",
                        rawEntry.abiImplementation?.toString(),
                        errors)
            }
        }
        (abi.implementations as Map).keySet().each { Object rawId ->
            verifyCodeIdentifier('ABI implementation', rawId.toString(), errors)
        }
        catalog.targets.each { Map target ->
            verifyCodeIdentifier(
                    "${target.id}.automaticModuleName",
                    target.artifact.automaticModuleName?.toString(),
                    errors)
            ((target.metadata.mixins ?: []) + (target.metadata.serverMixins ?: []))
                    .each { Object rawMixin ->
                        verifyCodeIdentifier("${target.id}.mixin", rawMixin.toString(), errors)
                    }
        }
    }

    static void verifyResourceFileNames(Path root, List<String> errors) {
        canonicalFiles(root).stream().withCloseable { stream ->
            stream.filter { Path resource ->
                String relative = root.relativize(resource).toString().replace('\\', '/')
                !relative.startsWith('.') && Files.isRegularFile(resource) && relative.contains('/src/main/resources/') &&
                        !relative.contains('/build/')
            }.forEach { Path resource ->
                verifyCodeIdentifier(
                        root.relativize(resource).toString().replace('\\', '/'),
                        resource.fileName.toString(),
                        errors)
            }
        }
    }

    static void verifyCodeIdentifier(String owner, String identifier, List<String> errors) {
        if (identifier != null && VERSION_NAMED_CODE_ID.matcher(identifier).find()) {
            errors.add("${owner}: Minecraft-version code identifier '${identifier}' is forbidden")
        }
    }

    static void verifyMixinInjectionPolicy(Path root, List<String> errors) {
        [root.resolve('compat'), root.resolve('loader'), root.resolve('targets')]
                .findAll(Files::isDirectory)
                .each { Path sourceRoot ->
                    Files.walk(sourceRoot).withCloseable { stream ->
                        stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith('Mixin.java') }
                                .forEach { Path source ->
                                    String text = Files.readString(source)
                                    String relative = root.relativize(source).toString().replace('\\', '/')
                                    if (text.contains('@Redirect')) {
                                        errors.add("${relative}: production @Redirect is forbidden; use a chainable MixinExtras wrapper")
                                    }
                                    if (text ==~ /(?s).*\bordinal\s*=.*/) {
                                        errors.add("${relative}: ordinal-based Mixin anchors are forbidden")
                                    }
                                    if (text ==~ /(?s).*\brequire\s*=\s*0\b.*/) {
                                        errors.add("${relative}: optional require=0 Mixin injection is forbidden")
                                    }
                                    int chainableWrappers = text.count('@WrapOperation') +
                                            text.count('@WrapMethod')
                                    int intentionalSuppression = optifineCapeSuppression(relative, text) ? 2 : 0
                                    if (chainableWrappers - intentionalSuppression > text.count('original.call(')) {
                                        errors.add("${relative}: every chainable wrapper must delegate through original.call")
                                    }
                                    if (text.contains('@ModifyReturnValue') &&
                                            !(text ==~ /(?s).*\boriginal\b.*/)) {
                                        errors.add("${relative}: return modifier must preserve an explicit original value")
                                    }
                                }
                    }
                }
    }

    static boolean optifineCapeSuppression(String relative, String text) {
        if (relative != 'compat/capabilities/appearance/optifine-cape/src/main/java/' +
                'com/naocraftlab/skins/compat/client/resourcelocation/optifine/mixin/OptifineCapeUtilsMixin.java') {
            return false
        }
        if (!text.contains('@Pseudo') ||
                !text.contains('@Mixin(targets = "net.optifine.player.CapeUtils", remap = false)') ||
                text.count('@WrapMethod') != 2 || text.contains('@WrapOperation') ||
                text.contains('original.call(')) {
            return false
        }
        String player = 'Lnet/minecraft/client/player/AbstractClientPlayer;'
        ['downloadCape', 'reloadCape'].every { String method ->
            String annotation = '@WrapMethod(method = "' + method + '(' + player + ')V", ' +
                    'remap = false, require = 1, expect = 1, allow = 1)'
            text.count(annotation) == 1 &&
                    Pattern.compile('(?s).*private static void nclskins\\$suppress' +
                            method.capitalize() +
                            '\\(AbstractClientPlayer player, Operation<Void> original\\)\\s*\\{\\s*\\}.*')
                            .matcher(text).matches()
        }
    }

    static void verifyCapeProjectionBindings(Path root, Map catalog, List<String> errors) {
        String optional = 'compat/capabilities/appearance/optifine-cape/src/main/'
        String packagePath = 'com/naocraftlab/skins/compat/client/resourcelocation/optifine/'
        Map<String, List<String>> required = [
                (optional + 'java/' + packagePath + 'mixin/OptifinePlayerCapeMixin.java'):
                        ['CapeProjection.resolve(', 'getCloakTextureLocation()', 'require = 3, expect = 3, allow = 3',
                         'getElytraTextureLocation()', 'require = 1, expect = 1, allow = 1',
                         'hasElytraCape()Z', 'remap = false'],
                (optional + 'java/' + packagePath + 'mixin/OptifineCapeUtilsMixin.java'):
                        ['downloadCape(', 'reloadCape(', 'require = 1, expect = 1, allow = 1'],
                (optional + 'java/' + packagePath + 'OptifineMixinPlugin.java'):
                        ['getResource(CAPE_UTILS)', 'shouldApplyMixin(', 'return loader != null'],
                (optional + 'resources/nclskins.optifine-cape.mixins.json'):
                        ['"required": true', '"plugin":', 'OptifineCapeUtilsMixin', 'OptifinePlayerCapeMixin'],
        ]
        [
                'player-info-cache': 'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/',
                'skin-lookup': 'com/naocraftlab/skins/compat/client/resourcelocation/skinlookup/mixin/',
                'local-player-skin': 'com/naocraftlab/skins/compat/client/identifier/mixin/'
        ].each { String bundle, String path ->
            required["compat/capabilities/appearance/${bundle}/src/main/java/${path}ClientPacketListenerCapeMixin.java".toString()] =
                    ['CapeProjection.playerInfoUpdated(', 'CapeProjection.untrackedPlayer(',
                     'CapeProjection.worldEntered()', 'at = @At("TAIL")']
        }
        required.each { String path, List<String> markers ->
            Path source = root.resolve(path)
            if (!Files.isRegularFile(source)) {
                errors.add("cape projection binding missing: ${path}")
                return
            }
            String body = Files.readString(source)
            markers.each { String marker ->
                if (!body.contains(marker)) errors.add("${path}: cape projection binding lacks ${marker}")
            }
        }
        Map forge = (catalog.targets as List).find { it.id == 'forge-1.20.1' } as Map
        List<String> forgeResources = forge?.metadata?.mixins as List ?: []
        if (!forgeResources.contains('nclskins.optifine-cape.mixins.json')) {
            errors.add('Forge I6 must package the optional OptiFine mixin config')
        }
        (catalog.targets as List).findAll { it.id != 'forge-1.20.1' }.each { Map target ->
            if ((target.metadata.mixins as List).contains('nclskins.optifine-cape.mixins.json')) {
                errors.add("${target.id}: OptiFine I6 mixin config must be Forge-only")
            }
        }
    }

    static void verifyCompatibilityReflectionPolicy(Path root, List<String> errors) {
        Set<String> classLoadingLeaves = [
                'client-runtime/src/main/java/com/naocraftlab/skins/runtime/SqliteSupport.java',
                'server-plugin-bukkit/src/main/java/com/naocraftlab/skins/server/plugin/bukkit/BukkitRuntimeDetector.java',
                'server-plugin-bukkit/src/main/java/com/naocraftlab/skins/server/plugin/bukkit/ExactAuthlibSignatureVerifier.java',
                'server-plugin-bukkit/src/main/java/com/naocraftlab/skins/server/plugin/bukkit/ExactLegacyPublicationBackend.java',
                'server-plugin-bukkit/src/main/java/com/naocraftlab/skins/server/plugin/bukkit/PaperPublicationBinding.java',
                'server-plugin-bukkit/src/main/java/com/naocraftlab/skins/server/plugin/bukkit/PaperProfileStateBinding.java',
                'server-plugin-bukkit/src/main/java/com/naocraftlab/skins/server/plugin/bukkit/PaperConnectionAssuranceBinding.java'
        ] as Set
        canonicalFiles(root).stream().withCloseable { stream ->
            stream.filter { Path source ->
                !root.relativize(source).toString().startsWith('.') &&
                        Files.isRegularFile(source) && source.toString().endsWith('.java') &&
                        source.toString().replace('\\', '/').contains('/src/main/') &&
                        !source.startsWith(root.resolve('gradle/build-logic'))
            }.forEach { Path source ->
                String text = Files.readString(source)
                String relative = root.relativize(source).toString().replace('\\', '/')
                if (relative.startsWith('.') || relative.startsWith('runs/') ||
                        relative.startsWith('build/')) return
                boolean publicActionPreflight = relative ==
                        'compat/fancymenu/src/main/java/com/naocraftlab/skins/compat/fancymenu/FancyMenuActions.java' &&
                        text.contains('Action.class.getMethods()') &&
                        text.contains('Modifier.isAbstract(method.getModifiers())') &&
                        !text.contains('getDeclared') && !text.contains('.invoke(') &&
                        !text.contains('getFields(') && !text.contains('setAccessible(')
                if (!publicActionPreflight && text ==~ /(?s).*\bget(?:Declared)?(?:Methods|Fields)\s*\(.*/) {
                    errors.add("${relative}: compatibility discovery by member enumeration is forbidden")
                }
                if (text.contains('Class.forName(') && !classLoadingLeaves.contains(relative)) {
                    errors.add("${relative}: Class.forName is allowed only in named exact binding factories, runtime detection, or SqliteSupport")
                }
            }
        }
    }

    static void verifyIdentifierSubmissionGuiBundle(Set<Path> roots, List<String> errors) {
        StringBuilder sources = new StringBuilder()
        roots.findAll(Files::isDirectory).each { Path sourceRoot ->
            Files.walk(sourceRoot).withCloseable { stream ->
                stream.filter { Files.isRegularFile(it) && it.toString().endsWith('.java') }
                        .forEach { sources.append(Files.readString(it)).append('\n') }
            }
        }
        String text = sources.toString().replaceAll('\\s+', ' ')
        [
                'int size = guiIcon.baseCanvas();',
                'icon.resourcePath()',
                'extends AbstractScrollArea',
                'super.mouseScrolled(mouseX, mouseY, 0.0, amount)',
                'protected double scrollRate() { return wheelStep;',
                'public int maxScrollAmount() { return maximum;',
                'PointerRouting.scrollSurface(current, x, y)',
                'runtime.nativeScrollPositionChanged(surface.id(), offset)',
                'synchronization.acceptedRuntimeOffset(offsetPixels)',
                'renderScrollbar(graphics, mouseX, mouseY)',
                'scrollController.render( graphics, OFFSCREEN_MOUSE_COORDINATE, OFFSCREEN_MOUSE_COORDINATE, partialTick)'
        ].each { String required ->
            if (!text.contains(required)) {
                errors.add("identifier-submission: native icon/scroll host lacks required marker '${required}'")
            }
        }
    }

    static String guiHostSources(Set<Path> roots) {
        StringBuilder sources = new StringBuilder()
        roots.findAll(Files::isDirectory).each { Path sourceRoot ->
            Files.walk(sourceRoot).withCloseable { stream ->
                stream.filter { Files.isRegularFile(it) && it.toString().endsWith('.java') }
                        .sorted().forEach { sources.append(Files.readString(it)).append('\n') }
            }
        }
        return sources.toString()
    }

    static void verifyPreviewBundle(
            String implementation, Set<Path> roots, List<String> errors) {
        StringBuilder sources = new StringBuilder()
        roots.findAll(Files::isDirectory).each { Path sourceRoot ->
            Files.walk(sourceRoot).withCloseable { stream ->
                stream.filter { Files.isRegularFile(it) && it.toString().endsWith('.java') }
                        .forEach { sources.append(Files.readString(it)).append('\n') }
            }
        }
        String text = sources.toString().replaceAll('\\s+', ' ')
        ['minecraft.player', 'EditorPreviewSession', 'ExactLocalPlayerScope',
         'extends RemotePlayer'].each { String required ->
            if (!text.contains(required)) {
                errors.add("${implementation}: live editor preview lacks required isolated-proxy marker (${required})")
            }
        }
        ['EditorPreviewClock', 'NativePlayerSkinLifecycle'].each { String required ->
            if (!text.contains(required)) {
                errors.add("${implementation}: editor preview lacks readiness/animation marker (${required})")
            }
        }
        if (implementation.startsWith('avatar-pip-submission-')) {
            ['submitEntityRenderState', 'submitSkinRenderState',
             'LivingEntityRendererPreviewMixin',
             'EntityRenderState state',
             'PlayerSkin.insecure', 'CenteredPlayerPreviewGeometry.centeredEntityTranslation(',
             'SimplePreviewRenderer', 'ItemStack.EMPTY',
             'BakedPreviewRenderState',
             'BakedPreviewSubmission', 'GuiGraphicsPreviewMixin',
             'LivePreviewRenderState',
             'LivePreviewSubmission',
             'LivePreviewRenderer',
             'CapeMaterialSnapshot.preview(', 'nclskins$setCapeMaterial(',
             'PreviewContext', 'PreviewScope',
             'state.previewContext().open(minecraft)', 'EditorPreviewLayerGuard.open(',
             'PreviewModelAnchors', 'ModelPartPreviewMixin',
             'renderPlayer.tickCount =', 'renderPlayer.avatarState().tick(',
             '.extractEntity(', '.submit(', 'renderAllFeatures()',
             'ScreenOwnedRenderTarget', 'standaloneEquipment',
             'PlayerCapeModel', 'ElytraModel', 'ELYTRA_ROT_X', 'ELYTRA_ROT_Z',
             'ElytraModel.createLayer().bakeRoot()', 'Model<?> attachmentModel',
             'state.elytraRotX = CenteredPipPreviewTransform.ELYTRA_ROT_X',
             'state.elytraRotY = CenteredPipPreviewTransform.ELYTRA_ROT_Y',
             'state.elytraRotZ = CenteredPipPreviewTransform.ELYTRA_ROT_Z',
             'CenteredPipPreviewTransform.modelPitchRadians(state.pitchDegrees())',
             'CenteredPipPreviewTransform.applyPlayerPose('].each { String required ->
                if (!text.contains(required)) {
                    errors.add("${implementation}: submission preview lacks required marker (${required})")
                }
            }
            if (text.contains('LivingEntityRenderState state')) {
                errors.add("${implementation}: layer redirect must match the erased EntityRenderState descriptor")
            }
        } else if (implementation.startsWith('avatar-pip-')) {
            ['AvatarPreviewContext', 'NclBakedPlayerRenderState',
             'NclBakedPlayerSubmission', 'GuiGraphicsExtractorPreviewMixin',
             'ScreenOwnedRenderTarget', 'NclBakedPlayerTarget',
             'standaloneEquipment', 'PlayerCapeModel', 'ElytraModel',
             'ELYTRA_ROT_X', 'ELYTRA_ROT_Z'].each { String required ->
                if (!text.contains(required)) {
                    errors.add("${implementation}: extraction preview lacks deferred/composite marker (${required})")
                }
            }
            List<String> pitchMarkers = [
                    'BakedPlayerPose.applyPitch(pose, state.pitchDegrees())',
                    'CenteredPlayerPreviewGeometry.centeredEntityTranslation(',
                    'CenteredPipPreviewTransform.modelPitchRadians(pitchDegrees)',
                    'return CenteredPipPreviewTransform.pitchRadians(pitchDegrees)'
            ]
            pitchMarkers.each { String required ->
                if (!text.contains(required)) {
                    errors.add("${implementation}: extraction preview lacks live/baked pitch split marker (${required})")
                }
            }
            if (text.contains('modelView.rotateX(')) {
                errors.add("${implementation}: extraction preview pitch must stay in the centered submitted pose")
            }
        } else {
            if (implementation in ['remote-player-preview', 'player-skin-preview']) {
                if (!text.contains('PreviewScope.open( minecraft, player, request.appearance())')
                        || !text.contains('minecraft.level != player.level()')
                        || text.contains('minecraft.player != player')) {
                    errors.add("${implementation}: inspection material must scope the rendered preview actor in the current world")
                }
            }
            ['tickCount', 'PreviewPlayer', 'PreviewScope.open'].each { String required ->
                if (!text.contains(required)) {
                    errors.add("${implementation}: legacy preview lacks isolated animation marker (${required})")
                }
            }
            ['bakeLayer(', 'getEntityModels()'].each { String forbidden ->
                if (text.contains(forbidden)) {
                    errors.add("${implementation}: static legacy preview must bypass intercepted model baking (${forbidden})")
                }
            }
        }
        if (implementation.startsWith('avatar-pip-')) {
            if (implementation.endsWith('-fabric')) {
                List<String> registrationMarkers = implementation.startsWith('avatar-pip-submission-')
                        ? ['GuiRendererMixin', '@ModifyExpressionValue', 'buildOrThrow',
                           'BakedPreviewRenderer(bufferSource)',
                           'LivePreviewRenderer(bufferSource)']
                        : ['PictureInPictureRendererRegistry.register',
                           'new NclBakedPlayerRenderer(']
                registrationMarkers.each { String required ->
                    if (!text.contains(required)) {
                        errors.add("${implementation}: Fabric preview lacks native registration marker (${required})")
                    }
                }
            } else if (implementation.endsWith('-neoforge')) {
                ['RegisterPictureInPictureRenderersEvent', 'event.register('].each { String required ->
                    if (!text.contains(required)) {
                        errors.add("${implementation}: NeoForge preview lacks native registration marker (${required})")
                    }
                }
                if (implementation.startsWith('avatar-pip-submission-')
                        && !text.contains('LivePreviewRenderer::new')) {
                    errors.add("${implementation}: NeoForge preview lacks native live registration")
                }
            } else {
                errors.add("${implementation}: PIP preview implementation must identify its loader")
            }
        }
        ['minecraft.player.set', 'minecraft.player.getInventory()',
         'minecraft.options.setModelPart'].each { String forbidden ->
            if (text.contains(forbidden)) {
                errors.add("${implementation}: preview must not mutate the real local player (${forbidden})")
            }
        }
    }

    static void verifySuites(Path root, Object rawSuites, Set<String> used, List<String> errors) {
        if (!(rawSuites instanceof Map)) { errors.add('sharedSuites must be an object'); return }
        Map suites = rawSuites as Map
        if ((suites.keySet() as Set) != used) errors.add("sharedSuites must exactly cover referenced suite IDs; missing=${(used - suites.keySet()).sort()}, unused=${(suites.keySet() - used).sort()}")
        suites.each { Object rawId, Object rawSuite ->
            String id = rawId.toString()
            if (!(rawSuite instanceof Map) || (rawSuite.keySet() as Set) != SUITE_KEYS) { errors.add("${id}: suite must contain exactly ${SUITE_KEYS.sort()}"); return }
            Map suite = rawSuite as Map
            List tests = suite.tests instanceof List ? suite.tests as List : []
            List support = suite.supportSources instanceof List ? suite.supportSources as List : []
            List semantics = suite.semantics instanceof List ? suite.semantics as List : []
            if (tests.isEmpty()) errors.add("${id}: tests must be a non-empty array")
            if (!(suite.supportSources instanceof List)) errors.add("${id}: supportSources must be an array")
            if (semantics.isEmpty() || semantics.any { !(it instanceof String) || it.isBlank() } || semantics.size() != (semantics as Set).size()) errors.add("${id}: semantics must be unique non-empty strings")
            if ((tests + support).size() != ((tests + support) as Set).size()) errors.add("${id}: test/support paths must be unique")
            StringBuilder sources = new StringBuilder()
            tests.eachWithIndex { Object path, int index ->
                Path source = repositoryFile(root, path, "${id}.tests[${index}]", errors)
                if (source != null) {
                    String normalized = source.toString().replace(File.separatorChar, '/' as char)
                    String text = Files.readString(source)
                    if (!normalized.contains('/src/test/') || !source.fileName.toString().endsWith('Test.java')) errors.add("${id}: behavioral test is not a *Test.java source: ${path}")
                    else if (!text.contains('@Test') && !(text =~ /\bimplements\s+\w*Tck\b/).find()) errors.add("${id}: test source declares no behavioral tests: ${path}")
                    sources.append(text).append('\n')
                }
            }
            support.eachWithIndex { Object path, int index ->
                Path source = repositoryFile(root, path, "${id}.supportSources[${index}]", errors)
                if (source != null) sources.append(Files.readString(source)).append('\n')
            }
            SUITE_MARKERS.getOrDefault(id, []).each { String marker -> if (!sources.toString().contains(marker)) errors.add("${id}: behavioral sources lack required marker '${marker}'") }
        }
    }

    static void verifyLeaf(String implementation, String key, String text, List<String> errors) {
        String compact = text.replaceAll('\\s+', ' ')
        Map<String, List<String>> markers = [
                gui              : ['ClientRuntime'],
                textures         : ['extends AbstractTextureRegistry'],
                preview          : ['implements PreviewRenderer'],
                appearance       : implementation.startsWith('cape-foil-')
                        ? ['class CapeLayerFoilMixin']
                        : ['implements PlayerAppearanceSink<AcknowledgedAppearanceAssets>'],
                guiCapeMaterial  : ['class CapeGuiFoilMaterial', 'void draw('],
                session          : ['implements GameSessionTokenSource'],
                clientExecutor   : ['implements ClientExecutor'],
            filePicker: ['implements FilePicker', 'FilePickerCoordinator', 'new FilePickerCoordinator(', 'COORDINATOR.choose'],
                bundledSkin      : ['implements SkinCatalogSource'],
                currentAppearance: ['implements CurrentPlayerAppearanceSource'],
            serverSignal: ['implements ServerAppearanceRefreshNotifier', 'activeConnectionGeneration()', 'requestOfficialProfileRefresh()', 'currentConnection()', 'AppearanceRefresh'],
            serverSignalReceiver: ['MinecraftAppearanceRefreshNetwork', 'MinecraftServerAppearanceService', '.request('],
            serverProfileVerification: ['implements OfficialTextureSignatureVerifier', 'getSecurePropertyValue(property)', 'OfficialTextureAppearanceParser', 'Optional.empty()'],
            serverProfileMutation: ['implements ProfilePropertyAccess', 'currentTextures(ServerPlayer player)', 'installTextures(', 'SignedTexturesProperty', 'CurrentProfileTextures'],
            serverTracking: ['implements ServerTrackingAccess', 'tracked.seenBy', 'tracked.removePlayer(observer)', 'tracked.updatePlayer(observer)', 'scheduleNextTick('],
            serverPlayerInfoPublication: ['implements NativePlayerInfoTransport', 'ClientboundPlayerInfoRemovePacket', 'ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(actors)', 'actors.stream().map(ServerPlayer::getUUID).toList()'],
            serverLoader: ['MinecraftServerLifecycle', 'MinecraftAppearanceRefreshNetwork']
        ]
        markers.getOrDefault(key, []).each { String marker -> if (!compact.contains(marker)) errors.add("${implementation}: ${key} leaf lacks required marker '${marker}'") }
        if (key == 'guiCapeMaterial') {
            String twoSamplerBinding = implementation.startsWith('cape-gui-foil-immediate')
                    ? 'RenderSystem.setShaderTexture(1, GLINT)'
                    : 'TextureSetup.doubleTexture('
            if (!compact.contains(twoSamplerBinding)) {
                errors.add("${implementation}: cape material lacks two-sampler binding '${twoSamplerBinding}'")
            }
        }
        if (implementation == 'modmenu-default-index') {
            if (!compact.contains('implements ModMenuApi') ||
                    !compact.contains('getModConfigScreenFactory()') ||
                    compact.contains('getUpdateChecker()')) {
                errors.add("${implementation}: legacy Mod Menu leaf must preserve only the default update index")
            }
        }
        if (implementation == 'modmenu-static-catalog') {
            ['implements ModMenuApi', 'getUpdateChecker()', 'UpdateCompositionRoot.create()',
             '.orElse(null)'].each { String marker ->
                if (!compact.contains(marker)) {
                    errors.add("${implementation}: modern Mod Menu leaf lacks '${marker}'")
                }
            }
            if (compact.contains('getUpdateMessage()')) {
                errors.add("${implementation}: modern Mod Menu leaf must preserve default update message ABI")
            }
        }
        if (implementation == 'native-static-catalog' &&
                (!compact.contains('nativeUpdatesUrl') ||
                        !compact.contains('updateJSONURL'))) {
            errors.add("${implementation}: native static catalog metadata leaf is incomplete")
        }
        if (key == 'serverProfileVerification') {
            String sessionServiceType = implementation == 'profile-verification-authlib-v10'
                    ? 'SessionService'
                    : 'MinecraftSessionService'
            if (!compact.contains(sessionServiceType)) {
                errors.add("${implementation}: ${key} leaf lacks required marker '${sessionServiceType}'")
            }
        }
        if (implementation == 'identifier-submission'
                && compact.contains('renderBackground(graphics, mouseX, mouseY, partialTick)')) {
            errors.add('identifier-submission: Screen renders its native background twice')
        }
        if (implementation == 'identifier-submission') {
            ['Map<String, SimplePreviewRenderer> bakedRenderers',
             'bakedRenderers.computeIfAbsent(', 'closeMissingBakedRenderers(',
             'SubmissionScrollController', 'NativeWidgetSignature',
             'NativeTabGroup', 'maskWidgetsOutsideClip('].each { String marker ->
                if (!compact.contains(marker)) {
                    errors.add("identifier-submission: native host lacks marker '${marker}'")
                }
            }
            if (compact.contains('ViewHostCoordinator')) {
                errors.add('identifier-submission: native host must not reuse the common UI coordinator')
            }
            if (compact.contains('setRectangle(')) {
                errors.add('identifier-submission: ambiguous 1.21.11 setRectangle argument order is forbidden')
            }
        }
        if (implementation == 'immediate-resource-location-player-info') {
            ['panel.style() == ViewSpec.Panel.Style.VANILLA_LIST',
             'graphics.fill(', '0x80000000'].each { String marker ->
                if (!compact.contains(marker)) {
                    errors.add("${implementation}: legacy gallery cards lack translucent black surface marker '${marker}'")
                }
            }
            if (compact.contains('ViewSpec.Panel.Style.VANILLA_LIST ? texture')) {
                errors.add("${implementation}: legacy gallery cards must not sample the dirt background")
            }
        }
        if (implementation in ['identifier-extraction-menu-tab-input-constants', 'identifier-extraction-context-input-constants']
                && (!compact.contains('event.shortcutKey() == InputConstants.KEYCODE_RETURN')
                        || !compact.contains('switch (event.shortcutKey())')
                        || compact.contains('isEnterKey(event.key())')
                        || compact.contains('switch (event.key())'))) {
            errors.add("${implementation}: product navigation must classify logical shortcutKey rather than physical scancode")
        }
        if ((implementation == 'identifier-submission'
                || implementation.startsWith('identifier-extraction-'))
                && !compact.contains('CatalogCardStyle.backgroundBehindContentColor(')) {
            errors.add("${implementation}: card hover/selection fill must render in the background pass")
        }
        if (implementation == 'identifier-submission'
                && !compact.contains('clipped(graphics, current, panel.id(), () ->')) {
            errors.add('identifier-submission: VANILLA_LIST panels must use the card viewport clip')
        }
        if ((implementation == 'identifier-submission'
                || implementation.startsWith('identifier-extraction-'))
                && !compact.contains('VanillaListSurface.boundaries(')) {
            errors.add("${implementation}: modern card workspace lacks target-native boundary geometry")
        }
        if (key == 'textures') {
            ['NativePlayerSkinLifecycle', 'OwnedSkinFile'].each { String marker ->
                if (!compact.contains(marker)) errors.add("${implementation}: texture lifecycle lacks required marker '${marker}'")
            }
            List<String> nativeMarkers = implementation in ['identifier-texture-registry', 'identifier-provider-texture-registry']
                    ? ['IdentifierNativeTextureBackend.download(', 'whenComplete', 'stagedFile.close()']
                    : ['HttpTexture', 'NativeTextureUploadTracker', 'closeStagedFile()']
            nativeMarkers.each { String marker ->
                if (!compact.contains(marker)) errors.add("${implementation}: native texture readiness lacks required marker '${marker}'")
            }
        }
        if ((key == 'serverSignal' || key == 'serverSignalReceiver')
                && (compact.contains('sendCommand(') || compact.contains('RegisterCommandsEvent')
                || compact.contains('CommandRegistrationCallback'))) {
            errors.add("${implementation}: appearance refresh transport must not expose commands")
        }
        if (implementation == 'fabric-server-v1') {
            if (!compact.contains('ServerLifecycleEvents.SERVER_STARTED.register')) errors.add("${implementation}: Fabric service must start after server setup")
            if (compact.contains('ServerLifecycleEvents.SERVER_STARTING.register')) errors.add("${implementation}: Fabric service must not read server services before setup")
            ['ServerPlayConnectionEvents.JOIN.register',
             'MinecraftServerLifecycle.connected(server, handler.player)',
             'ServerPlayConnectionEvents.DISCONNECT.register',
             'MinecraftServerLifecycle.disconnected(server, handler)'].each { String marker ->
                if (!compact.contains(marker)) {
                    errors.add("${implementation}: Fabric connection lifecycle lacks marker '${marker}'")
                }
            }
        }
        if (implementation == 'neoforge-server-v1') {
            ['ServerStartingEvent', 'ServerStoppedEvent',
             'PlayerEvent.PlayerLoggedInEvent',
             'MinecraftServerLifecycle.connected(player.level().getServer(), player)',
             'PlayerEvent.PlayerLoggedOutEvent',
             'MinecraftServerLifecycle.disconnected(player.level().getServer(), player)'].each { String marker ->
                if (!compact.contains(marker)) {
                    errors.add("${implementation}: NeoForge server lifecycle lacks marker '${marker}'")
                }
            }
            if (compact.contains('ServerAboutToStartEvent')) {
                errors.add("${implementation}: NeoForge service must not read the player list before level setup")
            }
        }
    }

    static void verifyRuntimeBoundary(Path root, List<String> errors) {
        ['client-runtime', 'server-contract', 'server-runtime', 'server-vanilla-publication'].each { String module ->
            Path sourceRoot = root.resolve("${module}/src/main/java")
            if (!Files.isDirectory(sourceRoot)) { errors.add("${module} main Java source directory is missing"); return }
            Files.walk(sourceRoot).withCloseable { stream -> stream.filter { Files.isRegularFile(it) && it.toString().endsWith('.java') }.forEach { Path source -> if (PLATFORM_IMPORT.matcher(Files.readString(source)).find()) errors.add("${root.relativize(source)} imports a native platform namespace") } }
        }
    }

    static void verifyPublicationBoundary(Path root, List<String> errors) {
        Map<String, List<String>> sources = [
            'compat/server-common/src/main/java/com/naocraftlab/skins/compat/server/MinecraftServerAppearancePublisher.java': ['new VanillaBatchAppearancePublisher(', 'MinecraftServerConnectionRegistry', 'MinecraftProfilePropertyAccess', 'MinecraftServerTrackingAccess', 'MinecraftPlayerInfoTransport'],
            'compat/capabilities/server/profile-mutation-authlib-v9/src/main/java/com/naocraftlab/skins/compat/server/MinecraftProfilePropertyAccess.java': ['new GameProfile(', 'PlayerGameProfileAccessor', 'nclskins$setGameProfile(replacementProfile)'],
            'compat/capabilities/server/profile-mutation-authlib-v9/src/main/java/com/naocraftlab/skins/compat/server/mixin/PlayerGameProfileAccessor.java': ['@Mixin(Player.class)', '@Accessor("gameProfile")', '@Mutable']
        ]
        sources.each { String path, List<String> markers ->
            Path file = root.resolve(path)
            if (!Files.isRegularFile(file)) { errors.add("required publication boundary source is missing: ${path}"); return }
            String text = Files.readString(file).replaceAll('\\s+', ' ')
            markers.each { String marker -> if (!text.contains(marker)) errors.add("${path} lacks narrow boundary marker '${marker}'") }
        }
    }

    static void verifyIdentifierTextureBackend(String implementation, Set<Path> roots, List<String> errors) {
        List<Path> backends = roots.collect {
            it.resolve('com/naocraftlab/skins/compat/client/identifier/IdentifierNativeTextureBackend.java')
        }.findAll(Files::isRegularFile)
        if (backends.size() != 1) {
            errors.add("${implementation}: expected exactly one selected native texture backend, got ${backends.size()}")
            return
        }
        String source = Files.readString(backends[0]).replaceAll('\\s+', ' ')
        List<String> markers = ['downloadAndRegisterSkin(location, staged, sentinel, true)',
                                'manager.release(location)']
        markers += implementation == 'identifier-provider-texture-registry'
                ? ['new FeatureSkinTextureDownloader(', 'TextureResources.from2dImage(',
                   'provider = new ExternalTextureProvider(texture)', 'manager.registerProvider(location, provider)',
                   'if (isRegistered(manager, location, provider)) manager.release(location)',
                   'access.ncl$getProvider() == provider', 'texture.close()', 'downloader::close']
                : ['new SkinTextureDownloader(', 'new DynamicTexture(', 'manager.register(location, texture)',
                   'nclskins$isRegistered(location, registered)', 'nclskins$textureRegistration(ownership)']
        markers.each { String marker ->
            if (!source.contains(marker)) errors.add("${implementation}: native texture backend lacks required marker '${marker}'")
        }
    }

    static Path repositoryFile(Path root, Object raw, String label, List<String> errors) {
        if (!(raw instanceof String) || raw.isBlank()) { errors.add("${label} must be a non-empty repository-relative path"); return null }
        Path candidate = root.resolve(raw).normalize()
        if (!candidate.startsWith(root)) { errors.add("${label} escapes the repository: ${raw}"); return null }
        if (!Files.isRegularFile(candidate)) { errors.add("${label} does not exist: ${raw}"); return null }
        candidate
    }

    static boolean scopedOrderedCapeFoil(String relative, String body) {
        String flat = body.replaceAll('\\s+', ' ')
        String base = 'compat/capabilities/appearance/cape-foil-pipeline/src/main/java/' +
                'com/naocraftlab/skins/compat/client/identifier/foil/'
        if (['ThreadLocal', 'Map<', 'CapeProjection', 'TextureRegistry', 'renderBuffers(',
             'endBatch(', 'flush(', 'getNamespace(', 'getPath(', 'getInstance('].any { body.contains(it) }) return false
        List<String> required
        if (relative == base + 'OrderedCapeFoil.java') {
            required = ['public static RenderType pass(TextureUseValidity validity)',
                    'CapturedCapePass.material(RenderTypes.entityGlint(), validity, true)',
                    'CapturedCapePass capture = CapturedCapePass.of(type);',
                    'return capture != null && capture.orderedFoil();']
        } else if (relative == base + 'pipeline/OrderedCapeFoilMixin.java') {
            required = ['@Mixin(SubmitNodeStorage.class)', '@Shadow public abstract SubmitNodeCollection order(int order);',
                    '@WrapOperation(', 'method = "submitCustomGeometry(',
                    'target = "Lnet/minecraft/client/renderer/SubmitNodeCollection;submitCustomGeometry(',
                    'require = 1, expect = 1, allow = 1', 'if (OrderedCapeFoil.owns(type))',
                    'original.call(order(1), pose, type, callback);',
                    'original.call(receiver, pose, type, callback);']
        } else return false
        required.every { flat.contains(it) } && body.count('RenderTypes.entityGlint(') ==
                (relative.endsWith('/OrderedCapeFoil.java') ? 1 : 0)
    }

    static void verifyCapeEntityMaterials(Path root, Map catalog, List<String> errors) {
        Set<Path> inspected = [] as Set
        catalog.targets.each { Map target ->
            String implementation = target.capabilities.appearance
            String bundle = catalog.capabilityImplementations[implementation].bundle
            Set<Path> roots = bundleRoots(root, catalog.sourceBundles as Map, bundle)
            Set<Path> previewRoots = bundleRoots(root, catalog.sourceBundles as Map,
                    catalog.capabilityImplementations[target.capabilities.preview].bundle.toString())
            (roots + previewRoots).each { Path directory ->
                if (!Files.isDirectory(directory)) return
                Files.walk(directory).withCloseable { paths ->
                    paths.filter { Files.isRegularFile(it) && it.toString().endsWith('.java') }.forEach { Path path ->
                        if (!inspected.add(path)) return
                        String body = Files.readString(path)
                        boolean nativeBuffer = path.fileName.toString() in ['CapeTranslucentFoilMaterial.java', 'CapeFoilBuffer.java']
                                && (path.toString().contains('cape-layer-translucent')
                                || path.toString().contains('cape-foil-buffer/'))
                        boolean nativeSubmit = path.toString().contains('cape-foil-pipeline/')
                                && path.fileName.toString() == 'CapeLayerFoilMixin.java'
                        boolean nativePreview = path.toString().contains('avatar-pip-submit-crumbling-overlay/')
                                && path.fileName.toString() == 'NclBakedPlayerRenderer.java'
                        boolean waveyEntity = root.relativize(path).toString().replace('\\', '/') ==
                                'compat/capabilities/appearance/wavey-capes-entity/src/main/java/com/naocraftlab/skins/compat/waveycapes/WaveyCapesSupport.java'
                                && body.contains('new CapePassMaterial(preview ? RenderType.entityGlintDirect() : RenderType.entityGlint(), validity)')
                                && body.contains('ExactLocalPlayerScope.capeValidity(actor, installed.toString())')
                                && body.contains('CapeProjection.captureCapeTexture(')
                                && !body.contains('renderBuffers(') && !body.contains('endBatch(')
                        boolean orderedCape = scopedOrderedCapeFoil(
                                root.relativize(path).toString().replace('\\', '/'), body)
                        if (path.fileName.toString() in ['OrderedCapeFoil.java', 'OrderedCapeFoilMixin.java'] && !orderedCape) {
                            errors.add("${root.relativize(path)}: own cape marker must preserve exact identity and ordered continuation")
                        }
                        if (body.contains('VertexMultiConsumer') && !nativeBuffer
                                || body.contains('RenderTypes.entityGlint(') && !nativeBuffer && !nativeSubmit && !nativePreview && !orderedCape
                                || body.contains('RenderType.entityGlintDirect(') && !nativeBuffer && !waveyEntity
                                || body.contains('collector.order(1)') && !nativeSubmit && !nativePreview) {
                            errors.add("${root.relativize(path)}: native cape foil must stay inside the scoped material adapter")
                        }
                        if (nativeBuffer && path.toString().contains('cape-layer-translucent')
                                && (!body.contains('direct ? RenderType.entityGlintDirect() : RenderType.entityGlint()')
                                || !body.contains('if (glint && inWorld()) return withFoil(buffers, () -> buffers.getBuffer(type), true);'))) {
                            errors.add('immediate preview foil must use the direct target while retaining world foil')
                        }
                        if (nativeBuffer && path.toString().contains('cape-layer-translucent')
                                && (!body.contains('Supplier<VertexConsumer> base')
                                || !body.contains('VertexConsumer foil = buffers.getBuffer(')
                                || !body.contains('return VertexMultiConsumer.create(foil, base.get());'))) {
                            errors.add('immediate cape foil must acquire the base last to preserve the native shared builder')
                        }
                        if (path.fileName.toString() == 'CapeLayerTransparencyMixin.java'
                                && path.toString().contains('cape-layer-translucent/')
                                && !body.replaceAll('\\s+', ' ').contains('withFoil(foilBuffers, () -> original.call(buffers, type), directFoil.get())')) {
                            errors.add('immediate cape foil must acquire the original base lazily after foil')
                        }
                        if (path.fileName.toString() == 'CapeLayerTransparencyMixin.java'
                                && path.toString().contains('cape-layer-translucent/')
                                && (!body.contains('if (!nativeFoil.get()) return original.call(buffers, type);')
                                || !body.replaceAll('\\s+', ' ').contains('MultiBufferSource foilBuffers = directFoil.get() ? Minecraft.getInstance().renderBuffers().bufferSource() : buffers;'))) {
                            errors.add('immediate preview foil must use the native GUI owner only for scoped direct foil')
                        }
                        if (nativeBuffer && !(body.contains('glint && inWorld()')
                                || body.contains('glint && CapeTranslucentFoilMaterial.inWorld()'))) {
                            errors.add("${root.relativize(path)}: native cape foil must retain worldless combined and world/source gating")
                        }
                        if (nativePreview && !body.contains('state.capeGlint() && CapeTranslucentFoilMaterial.inWorld()')) {
                            errors.add("${root.relativize(path)}: native baked cape foil must retain world/source gating")
                        }
                        if (nativeSubmit && (!body.contains('@Share("nativeFoil")')
                                || !body.contains('nativeFoil.set(CapeTranslucentFoilMaterial.inWorld())')
                                || !body.contains('if (nativeFoil.get())')
                                || !body.contains('original.call(collector, model, state, pose, type, light, overlay, outline, crumbling)'))) {
                            errors.add("${root.relativize(path)}: native cape foil submission must be invocation-scoped and chain the base draw")
                        }
                        if (path.fileName.toString() == 'CapeLayerFoilMixin.java') {
                            if (!body.contains('snapshot.textureLocation().equals(texture.toString())')
                                    || !body.contains('snapshot.capeGlint()')
                                    || !body.contains('CapeTranslucentFoilMaterial.forTexture(texture)')
                                    || !body.contains('return original.call(texture)')) {
                                errors.add("${implementation}: cape material must select the exact extracted texture and preserve original chaining")
                            }
                        }
                        if (path.fileName.toString() == 'CapeTranslucentFoilMaterial.java') {
                            String nativeFactory = path.toString().contains('cape-foil-combined/')
                                    ? 'RenderTypes.entitySolidGlint(texture)'
                                    : path.toString().contains('cape-layer-translucent/')
                                    ? 'RenderType.entityTranslucent(texture)' : 'RenderTypes.entityTranslucent(texture)'
                            if (!body.contains("if (inWorld) return ${nativeFactory};")
                                    || !body.contains('minecraft != null && minecraft.level != null')) {
                                errors.add("${root.relativize(path)}: native world material must preserve the worldless combined branch")
                            }

                            if (!body.contains('MAX_CACHED_TEXTURES = 256')
                                    || !body.contains('TYPES.get(') && !body.contains('TYPES.computeIfAbsent(')) {
                                errors.add("${implementation}: material descriptors must be bounded and reused")
                            }
                            if (path.toString().contains('cape-layer-translucent')
                                    && (!body.contains('new ShaderStateShard(() -> shader)')
                                    || !body.contains('if (shader == null) return RenderType.entityTranslucent(texture)')
                                    || !body.contains('RenderSystem.setShaderTexture(3, GLINT)')
                                    || !body.contains('DefaultVertexFormat.NEW_ENTITY'))) {
                                errors.add('immediate cape material must retain native entity format and reload shader supplier/readiness')
                            }
                            if (body.contains('release(') || body.contains('close(') || body.contains('registerTexture(')) {
                                errors.add("${implementation}: material cache must not own cape textures")
                            }
                        }
                    }
                }
            }
        }
        ['cape-layer-translucent', 'cape-foil-pipeline'].each { String bundle ->
            Path fragment = root.resolve("compat/capabilities/appearance/${bundle}/src/main/resources/assets/nclskins/shaders/core/cape_entity_foil.fsh")
            if (!Files.isRegularFile(fragment)) { errors.add("${bundle}: missing entity fragment shader"); return }
            String body = Files.readString(fragment)
            String foil = bundle == 'cape-layer-translucent' ? 'Sampler3' : 'GlintSampler'
            if (!body.contains('texture(Sampler0, texCoord0)') || !body.contains('discard;')
                    || !body.contains("texture(${foil},") || !body.contains('color.rgb += foil * foil;')
                    || (body =~ /color\.a\s*=/).find()) {
                errors.add("${bundle}: cape alpha must mask combined glint without replacing fractional alpha")
            }
            if (!body.contains('TextureMat * vec4(texCoord0, 0.0, 1.0)')
                    || body.count('TextureMat *') != 1
                    || !body.contains('vec3 foil = GlintAlpha * texture(')
                    || !body.contains('color.rgb += foil * foil;')
                    || !(bundle == 'cape-layer-translucent'
                            ? body.contains('uniform float GlintAlpha;')
                            : body.contains('#moj_import <minecraft:globals.glsl>'))) {
                errors.add("${bundle}: native glint UV/intensity contract is missing")
            }
            if (!body.contains('lightMapColor') || !body.contains('overlayColor') || !body.contains('_fog(')) {
                errors.add("${bundle}: entity material must retain native lighting, overlay and fog")
            }
        }
        ['cape-entity-shader-position-fog', 'cape-entity-shader-view-rotation'].each { String bundle ->
            Path descriptor = root.resolve("compat/capabilities/appearance/${bundle}/src/main/resources/assets/nclskins/shaders/core/cape_entity_foil.json")
            if (!Files.isRegularFile(descriptor)) { errors.add("${bundle}: missing GlintAlpha descriptor"); return }
            Map shader = new groovy.json.JsonSlurper().parse(descriptor.toFile()) as Map
            if (shader.uniforms.find { it.name == 'GlintAlpha' } != [name: 'GlintAlpha', type: 'float', count: 1, values: [1.0]]) {
                errors.add("${bundle}: native glint GlintAlpha descriptor is missing")
            }
        }
        Path combined = root.resolve('compat/capabilities/appearance/cape-foil-combined/src/main/resources/assets/nclskins/shaders/core/cape_entity_foil.fsh')
        if (!Files.isRegularFile(combined)) errors.add('combined/OIT cape shader is missing')
        else {
            String body = Files.readString(combined)
            if (!body.contains('texture(Sampler0, texCoord0)') || !body.contains('color.a <= 0.0')
                    || body.contains('color.a = max(color.a, GlintAlpha)')) {
                errors.add('combined/OIT cape shader must preserve current frame alpha')
            }
        }

    }

    static Set<Path> bundleRoots(Path root, Map bundles, String bundleId) {
        Set<Path> roots = [] as Set
        Set<String> visited = [] as Set
        Closure collect
        collect = { String id ->
            if (id == null || !visited.add(id)) return
            Map bundle = bundles[id] instanceof Map ? bundles[id] as Map : [:]
            (bundle.requires ?: []).each { collect(it.toString()) }
            (bundle.java ?: []).each { roots.add(root.resolve(it.toString()).normalize()) }
        }
        collect(bundleId)
        roots
    }

    private SemanticVerifier() {}
}
