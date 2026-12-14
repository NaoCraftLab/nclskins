package com.naocraftlab.skins.buildlogic

import groovy.json.JsonSlurper
import org.objectweb.asm.*

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.regex.Pattern
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

final class ArtifactVerifier {
    static final List<String> FORBIDDEN_PREFIXES = [
            'com/microsoft/aad', 'com/nimbusds/', 'com/sun/jna/',
            'com/fasterxml/jackson/', 'com/google/gson/', 'org/sqlite/',
            'org/apache/logging/log4j/', 'org/apache/log4j/', 'org/slf4j/',
            'ch/qos/logback/', 'org/apache/logging/log4j/core/',
            'META-INF/services/org.slf4j.', 'META-INF/services/org.apache.logging.']
    static final List<String> FORBIDDEN_DEV_RUNTIME_PREFIXES = [
            'com/terraformersmc/modmenu/',
            'de/keksuccino/fancymenu/',
            'com/tom/cpm/',
            'com/tom/cpl/',
            'de/keksuccino/konkrete/',
            'de/keksuccino/melody/',
            'META-INF/jars/modmenu',
            'net/covers1624/devlogin/',
            'META-INF/jars/DevLogin',
            'dev/tr7zw/'
    ]
    static final Pattern FORBIDDEN_CONTENT = Pattern.compile('login' + '\\.microsoftonline\\.com|refresh' + '_token|launcher' + '_accounts\\.json|accounts\\.json')
    static final Pattern FORBIDDEN_MIXIN = Pattern.compile('(?:User|Session|Authlib).*Mixin\\.class$')
    static final Pattern TOKEN = Pattern.compile('Bearer\\s+[A-Za-z0-9._~+/=-]{20,}|eyJ[A-Za-z0-9_-]{20,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}')
    static final String COLLECTIONS = 'resourcepacks/mojang_collections/'
    static final String GUI_ICONS = 'assets/nclskins/textures/gui/icons/'
    static final Set<String> REQUIRED_GUI_ICONS = ([
        'action/edit.png', 'action/open_account.png', 'action/duplicate.png', 'action/delete.png', 'action/select_folder.png',
        'provider/cape/cpm.png', 'action/collapse_all.png', 'action/expand_all.png', 'action/add_provider.png', 'action/add_cape.png',
        'action/rename.png', 'action/remove.png', 'provider/skin/no_value.png', 'provider/cape/no_value.png', 'action/refresh.png',
        'action/providers.png', 'action/add_look.png', 'editor/tab/appearance.png', 'editor/tab/cape.png',
        'appearance/model/classic.png', 'appearance/model/slim.png', 'appearance/back/cape.png',
        'appearance/back/elytra.png', 'appearance/cape/none.png', 'appearance/outer_layer/head/on.png',
        'appearance/outer_layer/head/off.png', 'appearance/outer_layer/body/all_on.png',
        'appearance/outer_layer/body/all_off.png', 'appearance/outer_layer/body/both_arms_off.png',
        'appearance/outer_layer/body/left_arm_off.png', 'appearance/outer_layer/body/right_arm_off.png',
        'appearance/outer_layer/body/only_arms_on.png', 'appearance/outer_layer/body/only_left_arm.png',
        'appearance/outer_layer/body/only_right_arm.png', 'appearance/outer_layer/legs/all_on.png',
        'appearance/outer_layer/legs/all_off.png', 'appearance/outer_layer/legs/left_off.png',
        'appearance/outer_layer/legs/right_off.png', 'status/compatibility/extended.png',
        'status/compatibility/incompatible.png', 'status/provider_capability/write.png',
        'status/provider_capability/limited_write.png', 'status/provider_capability/distribution.png',
        'status/provider_capability/hd.png', 'status/provider_capability/animation.png'
    ] as Set).asImmutable()
    static final Map<String, Map> FORGE_REFMAPS = [
        'forge-1.20.1': [
            path: 'nclskins.resourcelocation-playerinfo.refmap.json',
            mappings: [
                'com/naocraftlab/skins/compat/keybindings/mixin/KeyboardScreenKeybindingMixin': [
                    'keyPress(JIIII)V': 'Lnet/minecraft/client/KeyboardHandler;m_90893_(JIIII)V'
                ],
                'com/naocraftlab/skins/compat/keybindings/mixin/MouseScreenKeybindingMixin': [
                    'onPress(JIII)V': 'Lnet/minecraft/client/MouseHandler;m_91530_(JIII)V'
                ],
                'com/naocraftlab/skins/compat/client/cape/mixin/RenderTypeFlagsMixin': [
                    sortOnUpload: 'f_110393_:Z'
                ],
                'com/naocraftlab/skins/compat/client/cape/mixin/CapeLayerTransparencyMixin': [
                    'Lnet/minecraft/client/renderer/MultiBufferSource;getBuffer(Lnet/minecraft/client/renderer/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;': 'Lnet/minecraft/client/renderer/MultiBufferSource;m_6299_(Lnet/minecraft/client/renderer/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;',
                    'render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;FFFFFF)V': 'Lnet/minecraft/client/renderer/entity/layers/CapeLayer;m_6494_(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;FFFFFF)V',
                    'Lnet/minecraft/client/renderer/RenderType;entitySolid(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/RenderType;': 'Lnet/minecraft/client/renderer/RenderType;m_110446_(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/RenderType;',
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/AccessibilityOptionsScreenMixin': [
                    options: 'Lnet/minecraft/client/gui/screens/AccessibilityOptionsScreen;m_232690_(Lnet/minecraft/client/Options;)[Lnet/minecraft/client/OptionInstance;'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/AbstractClientPlayerPreviewMixin': [
                        getCloakTextureLocation : 'Lnet/minecraft/client/player/AbstractClientPlayer;m_108561_()Lnet/minecraft/resources/ResourceLocation;',
                        isCapeLoaded            : 'Lnet/minecraft/client/player/AbstractClientPlayer;m_108555_()Z',
                        getSkinTextureLocation  : 'Lnet/minecraft/client/player/AbstractClientPlayer;m_108560_()Lnet/minecraft/resources/ResourceLocation;',
                        isElytraLoaded          : 'Lnet/minecraft/client/player/AbstractClientPlayer;m_108562_()Z',
                        isSkinLoaded            : 'Lnet/minecraft/client/player/AbstractClientPlayer;m_108559_()Z',
                        getModelName            : 'Lnet/minecraft/client/player/AbstractClientPlayer;m_108564_()Ljava/lang/String;',
                        getElytraTextureLocation: 'Lnet/minecraft/client/player/AbstractClientPlayer;m_108563_()Lnet/minecraft/resources/ResourceLocation;'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/HttpTextureUploadMixin'          : [
                        'upload(Lcom/mojang/blaze3d/platform/NativeImage;)V': 'Lnet/minecraft/client/renderer/texture/HttpTexture;m_118020_(Lcom/mojang/blaze3d/platform/NativeImage;)V'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/HttpTextureSneakyMixin': [
                    'processLegacySkin(Lcom/mojang/blaze3d/platform/NativeImage;)Lcom/mojang/blaze3d/platform/NativeImage;': 'Lnet/minecraft/client/renderer/texture/HttpTexture;m_118032_(Lcom/mojang/blaze3d/platform/NativeImage;)Lcom/mojang/blaze3d/platform/NativeImage;'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/LivingEntityRendererPreviewMixin': [
                        render                                                                                                                                                                                              : 'Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;m_7392_(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V',
                        'Lnet/minecraft/client/renderer/entity/layers/RenderLayer;render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/Entity;FFFFFF)V': 'Lnet/minecraft/client/renderer/entity/layers/RenderLayer;m_6494_(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/Entity;FFFFFF)V'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/ModelPartPreviewMixin'           : [
                        getRandomCube: 'Lnet/minecraft/client/model/geom/ModelPart;m_233558_(Lnet/minecraft/util/RandomSource;)Lnet/minecraft/client/model/geom/ModelPart$Cube;'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/OptionsScreenMixin': [
                    init: 'Lnet/minecraft/client/gui/screens/OptionsScreen;m_7856_()V',
                    'Lnet/minecraft/client/gui/screens/OptionsScreen;openScreenButton(Lnet/minecraft/network/chat/Component;Ljava/util/function/Supplier;)Lnet/minecraft/client/gui/components/Button;': 'Lnet/minecraft/client/gui/screens/OptionsScreen;m_260993_(Lnet/minecraft/network/chat/Component;Ljava/util/function/Supplier;)Lnet/minecraft/client/gui/components/Button;'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/SkinManagerProviderMixin': [
                    'Lnet/minecraft/client/renderer/texture/TextureManager;register(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/renderer/texture/AbstractTexture;)V': 'Lnet/minecraft/client/renderer/texture/TextureManager;m_118495_(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/renderer/texture/AbstractTexture;)V',
                    'registerTexture(Lcom/mojang/authlib/minecraft/MinecraftProfileTexture;Lcom/mojang/authlib/minecraft/MinecraftProfileTexture$Type;Lnet/minecraft/client/resources/SkinManager$SkinTextureCallback;)Lnet/minecraft/resources/ResourceLocation;': 'Lnet/minecraft/client/resources/SkinManager;m_118828_(Lcom/mojang/authlib/minecraft/MinecraftProfileTexture;Lcom/mojang/authlib/minecraft/MinecraftProfileTexture$Type;Lnet/minecraft/client/resources/SkinManager$SkinTextureCallback;)Lnet/minecraft/resources/ResourceLocation;'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/PlayerInfoProviderMixin': [
                    'Lnet/minecraft/client/resources/SkinManager;registerSkins(Lcom/mojang/authlib/GameProfile;Lnet/minecraft/client/resources/SkinManager$SkinTextureCallback;Z)V': 'Lnet/minecraft/client/resources/SkinManager;m_118817_(Lcom/mojang/authlib/GameProfile;Lnet/minecraft/client/resources/SkinManager$SkinTextureCallback;Z)V',
                    registerTextures: 'Lnet/minecraft/client/multiplayer/PlayerInfo;m_105341_()V',
                    'Lnet/minecraft/client/multiplayer/PlayerInfo;registerTextures()V': 'Lnet/minecraft/client/multiplayer/PlayerInfo;m_105341_()V',
                    getCapeLocation: 'Lnet/minecraft/client/multiplayer/PlayerInfo;m_105338_()Lnet/minecraft/resources/ResourceLocation;',
                    getModelName: 'Lnet/minecraft/client/multiplayer/PlayerInfo;m_105336_()Ljava/lang/String;',
                    getSkinLocation: 'Lnet/minecraft/client/multiplayer/PlayerInfo;m_105337_()Lnet/minecraft/resources/ResourceLocation;',
                    getElytraLocation: 'Lnet/minecraft/client/multiplayer/PlayerInfo;m_105339_()Lnet/minecraft/resources/ResourceLocation;'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/PlayerPreviewMixin'              : [
                        isModelPartShown: 'Lnet/minecraft/world/entity/player/Player;m_36170_(Lnet/minecraft/world/entity/player/PlayerModelPart;)Z',
                        getItemBySlot   : 'Lnet/minecraft/world/entity/player/Player;m_6844_(Lnet/minecraft/world/entity/EquipmentSlot;)Lnet/minecraft/world/item/ItemStack;'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/ScreenRenderablesAccessor': [
                    renderables: 'f_169369_:Ljava/util/List;'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/mixin/ClientPacketListenerCapeMixin': [
                    'handlePlayerInfoUpdate(Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket;)V': 'Lnet/minecraft/client/multiplayer/ClientPacketListener;m_214045_(Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket;)V',
                    'handlePlayerInfoRemove(Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoRemovePacket;)V': 'Lnet/minecraft/client/multiplayer/ClientPacketListener;m_213565_(Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoRemovePacket;)V',
                    'handleRespawn(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V': 'Lnet/minecraft/client/multiplayer/ClientPacketListener;m_7992_(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V',
                    'handleLogin(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V': 'Lnet/minecraft/client/multiplayer/ClientPacketListener;m_5998_(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V'
                ],
                'com/naocraftlab/skins/compat/client/resourcelocation/optifine/mixin/OptifinePlayerCapeMixin': [
                    'getCloakTextureLocation()Lnet/minecraft/resources/ResourceLocation;': 'Lnet/minecraft/client/player/AbstractClientPlayer;m_108561_()Lnet/minecraft/resources/ResourceLocation;',
                    'getElytraTextureLocation()Lnet/minecraft/resources/ResourceLocation;': 'Lnet/minecraft/client/player/AbstractClientPlayer;m_108563_()Lnet/minecraft/resources/ResourceLocation;'
                ]
            ]
        ]
    ]

    static void verify(File root, Map catalog, Map target, String version, List<String> errors) {
        String filename = target.artifact.file.toString().replace('{modVersion}', version)
        File artifact = new File(root, "${target.path}/build/libs/${filename}")
        if (!artifact.isFile()) { errors.add("${target.id}: missing production artifact ${artifact}"); return }
        MetadataRenderer.verifyServerCompatibility(artifact, catalog, MetadataRenderer.configuredRequiredServerPluginVersion(
                root, System.getenv('NCLSKINS_SERVER_PLUGIN_BASELINE')), errors)
        ZipFile zip
        try { zip = new ZipFile(artifact) } catch (Exception error) { errors.add("${target.id}: invalid JAR: ${error.message}"); return }
        zip.withCloseable { archive ->
            List<String> names = archive.entries().collect { it.name }
            if (names.size() != (names as Set).size()) errors.add("${target.id}: artifact contains duplicate ZIP entries")
            if (names.any { containsFinderMetadata(it) }) {
                errors.add("${target.id}: artifact contains Finder metadata")
            }
            if (names.any { String name -> FORBIDDEN_PREFIXES.any { name.startsWith(it) } }) errors.add("${target.id}: artifact embeds a forbidden auth/native/JSON dependency")
            if (names.any { String name -> forbiddenLoggingPayload(name) }) {
                errors.add("${target.id}: artifact embeds a logging implementation, provider, or configuration")
            }
            ['FancyMenuIntegration', 'FancyMenuActions'].each { String type ->
                if (!names.contains("com/naocraftlab/skins/compat/fancymenu/${type}.class".toString())) {
                    errors.add("${target.id}: missing optional FancyMenu adapter ${type}")
                }
            }
            ['com/naocraftlab/skins/client/ScreenKeybinding.class',
             'com/naocraftlab/skins/runtime/ScreenKeybindingDispatcher.class',
             'com/naocraftlab/skins/compat/keybindings/ScreenKeybindings.class',
             'com/naocraftlab/skins/compat/keybindings/ScreenKeyMapping.class',
             'com/naocraftlab/skins/compat/keybindings/mixin/KeyboardScreenKeybindingMixin.class',
             'com/naocraftlab/skins/compat/keybindings/mixin/MouseScreenKeybindingMixin.class'].each { String entry ->
                if (!names.contains(entry)) {
                    errors.add("${target.id}: missing screen keybinding class ${entry}")
                } else {
                    String bytecode = new String(read(archive, entry), StandardCharsets.ISO_8859_1)
                    if (bytecode.contains('fancymenu') || bytecode.contains('FancyMenu')) {
                        errors.add("${target.id}: keybinding path depends on optional FancyMenu ${entry}")
                    }
                }
            }
            if (names.any { String name -> FORBIDDEN_DEV_RUNTIME_PREFIXES.any { name.startsWith(it) } }) errors.add("${target.id}: artifact embeds an optional integration dependency")
            if (names.any { FORBIDDEN_MIXIN.matcher(it).find() }) errors.add("${target.id}: artifact contains a forbidden session/auth mixin candidate")
            verifyContentClosure(root, archive, catalog, target, names, errors)
            verifyClassfiles(archive, target, names, errors)
            verifyGeneratedBindings(archive, catalog, target, names, errors)
            verifyLegal(root, archive, target, errors)
            verifyMetadata(archive, catalog, target, version, errors)
            verifyUpdateNotification(archive, target, version, names, errors)
            verifyResources(root, archive, catalog, target, names, errors)
            verifyManifest(archive, target, errors)
            verifyForgeRefmap(archive, target, names, errors)
            verifyCapeProjectionArtifact(target, names, errors)
            verifyWaveyCapesArtifact(target, names, errors)
            verifyMixinHelperPackages(archive, target, names, errors)
            verifyLegacySkinRegistrationSeam(archive, target, names, errors)
            verifyPreAlphaSkinCapture(archive, target, names, errors)
            verifyCapeEntityResources(archive, target, names, errors)
            verifyMixinExtrasPayload(archive, catalog, target, names, errors)
            verifyMenuPreviewCompatibility(archive, target, errors)
            verifyPreviewRegistration(archive, target, names, errors)
            names.findAll { !it.endsWith('/') }.each { String name ->
                byte[] bytes = read(archive, name)
                String content = new String(bytes, StandardCharsets.ISO_8859_1)
                if (FORBIDDEN_CONTENT.matcher(content).find()) errors.add("${target.id}:${name}: forbidden OAuth/launcher reference")
                if (TOKEN.matcher(content).find()) errors.add("${target.id}:${name}: credential-like value found")
            }
        }
    }

    private static boolean forbiddenLoggingPayload(String name) {
        String lower = name.toLowerCase(Locale.ROOT)
        name.endsWith('/JndiLookup.class') || name.endsWith('/JndiManager.class') ||
                lower.endsWith('log4j2.xml') || lower.endsWith('log4j2.json') ||
                lower.endsWith('log4j2.yaml') || lower.endsWith('logback.xml')
    }

    static boolean containsFinderMetadata(String name) {
        List<String> segments = name.split('/') as List<String>
        segments.contains('.DS_Store') || segments.contains('__MACOSX')
    }

    static void verifyPreviewRegistration(
            ZipFile archive, Map target, List<String> names, List<String> errors) {
        if (!target.capabilities.preview.toString().startsWith('avatar-pip-')) return
        String constructorMixin = 'com/naocraftlab/skins/compat/client/identifier/submission/mixin/GuiRendererMixin.class'
        String fabricRegistration = 'com/naocraftlab/skins/loader/fabric/FabricPipRendererRegistration.class'
        String neoForgeRegistration = 'com/naocraftlab/skins/loader/neoforge/NeoForgePipRendererRegistration.class'
        List<String> registrations = [constructorMixin, fabricRegistration, neoForgeRegistration]
                .findAll { names.contains(it) }
        String expected = target.id == 'fabric-1.21.11'
                ? constructorMixin
                : target.loader.id == 'fabric' ? fabricRegistration : neoForgeRegistration
        if (registrations != [expected]) {
            errors.add("${target.id}: expected exactly one native PIP registration ${expected}, found ${registrations}")
            return
        }
        String registrationBytecode = new String(read(archive, expected), StandardCharsets.ISO_8859_1)
        ['java/lang/reflect', 'getDeclaredMethod', 'getDeclaredConstructor'].each { String forbidden ->
            if (registrationBytecode.contains(forbidden)) {
                errors.add("${target.id}:${expected}: PIP registration contains reflection (${forbidden})")
            }
        }
        boolean hasSubmissionConstructorMixin = names.contains('nclskins.identifier-submission-fabric.mixins.json')
        if (hasSubmissionConstructorMixin != (target.id == 'fabric-1.21.11')) {
            errors.add("${target.id}: Fabric 1.21.11 constructor mixin presence is incorrect")
        }
        List<String> removedPreviewClasses = [
                'com/naocraftlab/skins/compat/client/identifier/submission/NclPreviewState.class',
                'com/naocraftlab/skins/compat/client/identifier/submission/mixin/AvatarRenderStateMixin.class',
                'com/naocraftlab/skins/compat/client/identifier/submission/mixin/GuiEntityRendererMixin.class'
        ]
        removedPreviewClasses.findAll { names.contains(it) }.each { String name ->
            errors.add("${target.id}: artifact retains removed global preview hook ${name}")
        }
        if (target.minecraft.epoch == '1.21.11') {
            [
                    'com/naocraftlab/skins/compat/client/identifier/submission/BakedPreviewRenderer.class',
                    'com/naocraftlab/skins/compat/client/identifier/submission/LivePreviewRenderer.class'
            ].findAll { !names.contains(it) }.each { String name ->
                errors.add("${target.id}: artifact lacks required dedicated PIP renderer ${name}")
            }
        }
        ['com/unascribed/ears', 'traben/entity_model_features',
         'traben/entity_texture_features'].each { String forbidden ->
            names.findAll { it.endsWith('.class') }.each { String name ->
                if (new String(read(archive, name), StandardCharsets.ISO_8859_1)
                        .contains(forbidden)) {
                    errors.add("${target.id}:${name}: preview compatibility references ${forbidden}")
                }
            }
        }
    }

    static void verifyContentClosure(
            File root,
            ZipFile archive,
            Map catalog,
            Map target,
            List<String> names,
            List<String> errors) {
        Set<String> actualClasses = names.findAll { it.endsWith('.class') } as Set
        File classDirectory = new File(root, "${target.path}/build/classes/java")
        List<String> productionSourceSets = ['main']
        if (target.sourceLayout == 'fabricSplit') productionSourceSets.add('client')
        Set<String> expectedClasses = [] as Set
        productionSourceSets.each { String sourceSet ->
            expectedClasses.addAll(relativeFiles(
                    new File(classDirectory, sourceSet), errors, target,
                    "compiled ${sourceSet} class"))
        }
        verifyExactEntrySet(target, 'classfile', actualClasses, expectedClasses, errors)

        Map resolved = CatalogTools.resolveTargetSources(root, catalog, target)
        Set<String> sourceStems = [] as Set
        (resolved.java as List).each { Object rawRoot ->
            File sourceRoot = new File(root, rawRoot.toString())
            relativeFiles(sourceRoot, errors, target, 'Java source')
                    .findAll { it.endsWith('.java') }
                    .each { sourceStems.add(it.substring(0, it.length() - '.java'.length())) }
        }
        Set<String> generatedClasses = [
                'com/naocraftlab/skins/generated/TargetClientBindings.class',
                'com/naocraftlab/skins/generated/TargetServerBindings.class'
        ] as Set
        Set<String> foreignClasses = actualClasses.findAll { String entry ->
            !generatedClasses.contains(entry) && !sourceStems.any { String stem ->
                entry == "${stem}.class" || entry.startsWith("${stem}\$")
            }
        } as Set
        if (!foreignClasses.isEmpty()) {
            errors.add("${target.id}: classfiles are not owned by selected source bundles: ${sample(foreignClasses)}")
        }

        Set<String> actualResources = names.findAll {
            !it.endsWith('/') && !it.endsWith('.class')
        } as Set
        File resourceDirectory = new File(root, "${target.path}/build/resources/main")
        Set<String> processedResources = relativeFiles(
                resourceDirectory, errors, target, 'processed resource')
        Set<String> toolchainTransformedResources = [] as Set
        if (target.artifact.remapJar && target.metadata.accessWidener) {
            toolchainTransformedResources.add(target.metadata.accessWidener.toString())
        }
        processedResources.findAll {
            actualResources.contains(it) && !toolchainTransformedResources.contains(it)
        }.each { String entry ->
            File processed = new File(resourceDirectory, entry)
            if (!MessageDigest.isEqual(processed.bytes, read(archive, entry))) {
                errors.add("${target.id}: resource differs from processed target output: ${entry}")
            }
        }
        Set<String> expectedResources = new LinkedHashSet<>(processedResources)
        expectedResources.addAll(['META-INF/MANIFEST.MF', 'META-INF/LICENSE', 'META-INF/NOTICE'])
        Map forgeRefmap = FORGE_REFMAPS[target.id.toString()]
        if (forgeRefmap != null) expectedResources.add(forgeRefmap.path.toString())
        expectedResources.addAll(mixinExtrasResources(catalog, target))
        verifyExactEntrySet(target, 'resource', actualResources, expectedResources, errors)

        Set<String> selectedResources = [] as Set
        (resolved.resources as List).each { Object rawRoot ->
            selectedResources.addAll(relativeFiles(
                    new File(root, rawRoot.toString()), errors, target, 'resource source'))
        }
        selectedResources.removeIf { it.endsWith('.pixel.json') }
        Map producers = catalog.resourceProducers instanceof Map ? catalog.resourceProducers as Map : [:]
        if (producers.canonicalBlockbench instanceof String) {
            File blockbench = CatalogTools.blockbenchRoot(root, catalog)
            Files.walk(blockbench.toPath()).withCloseable { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith('.bbmodel') }.forEach { Path source ->
                    String relative = blockbench.toPath().relativize(source).toString().replace('\\', '/')
                    selectedResources.add(relative.substring(0, relative.length() - '.bbmodel'.length()) + '.png')
                }
            }
            selectedResources.add(COLLECTIONS + 'pack.png')
        }
        selectedResources.addAll(target.metadata.files as List)
        selectedResources.add('nclskins-server-compatibility.json')
        LocalizationVerifier.aliases(catalog).keySet().each { String alias ->
            selectedResources.add("assets/nclskins/lang/${alias}.json".toString())
            selectedResources.add((COLLECTIONS + "assets/nclskins/lang/${alias}.json").toString())
        }
        selectedResources.addAll(['META-INF/MANIFEST.MF', 'META-INF/LICENSE', 'META-INF/NOTICE'])
        if (forgeRefmap != null) selectedResources.add(forgeRefmap.path.toString())
        selectedResources.addAll(mixinExtrasResources(catalog, target))
        Set<String> foreignResources = actualResources - selectedResources
        if (!foreignResources.isEmpty()) {
            errors.add("${target.id}: resources are not owned by selected source bundles or generated target metadata: ${sample(foreignResources)}")
        }
    }

    private static Set<String> mixinExtrasResources(Map catalog, Map target) {
        if (target.loader.id != 'forge') return [] as Set
        String version = catalog.plugins.mixinExtras.toString()
        return [
                'META-INF/jarjar/metadata.json',
                "META-INF/jarjar/mixinextras-forge-${version}.jar"
        ] as Set
    }

    private static void verifyMixinExtrasPayload(
            ZipFile archive,
            Map catalog,
            Map target,
            List<String> names,
            List<String> errors) {
        if (target.loader.id != 'forge') return
        String version = catalog.plugins.mixinExtras.toString()
        String payload = "META-INF/jarjar/mixinextras-forge-${version}.jar"
        if (!names.contains(payload)) {
            errors.add("${target.id}: missing official MixinExtras Forge JarJar payload ${payload}")
            return
        }
        String metadata = new String(read(archive, 'META-INF/jarjar/metadata.json'), StandardCharsets.UTF_8)
        def jars = new groovy.json.JsonSlurper().parseText(metadata).jars
        if (!(jars instanceof List) || jars.size() != 1 || jars[0].path != payload ||
                jars[0].identifier != [group: 'io.github.llamalad7', artifact: 'mixinextras-forge'] ||
                jars[0].version?.artifactVersion != version || jars[0].version?.range != "[${version},)") {
            errors.add("${target.id}: MixinExtras JarJar metadata does not pin ${version}")
        }
    }

    static void verifyExactEntrySet(
            Map target,
            String kind,
            Collection<String> actual,
            Collection<String> expected,
            List<String> errors) {
        Set<String> unexpected = (actual as Set) - (expected as Set)
        Set<String> missing = (expected as Set) - (actual as Set)
        if (!unexpected.isEmpty()) {
            errors.add("${target.id}: unexpected ${kind} entries: ${sample(unexpected)}")
        }
        if (!missing.isEmpty()) {
            errors.add("${target.id}: missing ${kind} entries from target build outputs: ${sample(missing)}")
        }
    }

    private static Set<String> relativeFiles(
            File directory,
            List<String> errors,
            Map target,
            String label) {
        if (!directory.isDirectory()) {
            errors.add("${target.id}: missing ${label} directory ${directory}")
            return [] as Set
        }
        Set<String> result = [] as Set
        Files.walk(directory.toPath()).withCloseable { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { path ->
                def relative = directory.toPath().relativize(path)
                result.add(relative.toString().replace(File.separatorChar, '/' as char))
            }
        }
        result
    }

    private static String sample(Collection<String> entries) {
        List<String> sorted = entries.toList().sort()
        String suffix = sorted.size() > 8 ? " (+${sorted.size() - 8} more)" : ''
        sorted.take(8).join(', ') + suffix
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
        String name = target.artifact.file.toString().replace('{modVersion}', version)
        File artifact = new File(root, "${target.path}/build/libs/${name}")
        String digest = sha256(artifact)
        List expectedRuntimes = (target.compatibility.minecraftVersions as List).collect { Object mc ->
            [minecraftVersion: mc, loaderVersion: target.compatibility.loaderVersions[mc]]
        }
        List bindings = expectedRuntimes.collect { Map runtime ->
            [runtimeVersion: runtime.minecraftVersion, sha256: digest,
             apiVersion: target.compatibility.apiVersions?.get(runtime.minecraftVersion) ?: target.loader?.apiVersion]
        }
        if (!digest || report.schemaVersion != 2 || report.bindings != bindings ||
                report.target != target.id || report.artifact != artifact.canonicalPath ||
                report.sha256 != digest || report.runtimes != expectedRuntimes) {
            errors.add("${target.id}: runtime compatibility report differs from the current production JAR or catalog")
        }
    }

    private static String sha256(File file) {
        if (!file.isFile()) return ''
        sha256(file.bytes)
    }

    private static String sha256(byte[] bytes) {
        MessageDigest digest = MessageDigest.getInstance('SHA-256')
        digest.update(bytes)
        digest.digest().collect { String.format('%02x', it & 0xff) }.join()
    }

    static void verifyClassfiles(ZipFile archive, Map target, List<String> names, List<String> errors) {
        List<String> classes = names.findAll { it.endsWith('.class') }
        if (classes.isEmpty()) { errors.add("${target.id}: artifact contains no classfiles"); return }
        int expected = target.java.classfileMajor as int
        classes.each { String name ->
            byte[] bytes = read(archive, name)
            if (bytes.length < 8 || bytes[0..3] as byte[] != [0xCA, 0xFE, 0xBA, 0xBE] as byte[]) { errors.add("${target.id}:${name}: invalid classfile header"); return }
            int major = ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff)
            if (major != expected) errors.add("${target.id}:${name}: expected classfile major ${expected}, got ${major}")
        }
    }

    static void verifyGeneratedBindings(
            ZipFile archive,
            Map catalog,
            Map target,
            List<String> names,
            List<String> errors) {
        List<String> bindings = [
                'com/naocraftlab/skins/generated/TargetClientBindings.class',
                'com/naocraftlab/skins/generated/TargetServerBindings.class'
        ]
        bindings.each { String path ->
            if (!names.contains(path)) {
                errors.add("${target.id}: missing generated binding ${path}")
            }
        }
        if (bindings.any { !names.contains(it) }) return
        String constants = bindings.collect { String path ->
            new String(read(archive, path), StandardCharsets.ISO_8859_1)
        }.join('\n')
        [target.id, target.epochProfile, target.loaderProfile,
         target.integrationProfile, target.buildProfile].each { Object value ->
            if (!constants.contains(value.toString())) {
                errors.add("${target.id}: generated bindings omit profile ${value}")
            }
        }
        String providerClass = catalog.profiles.epochs[target.epochProfile]
                .clientProviderClass.toString()
        if (providerClass != null) {
            String providerPath = providerClass.replace('.', '/') + '.class'
            if (!names.contains(providerPath) || !constants.contains(providerClass.replace('.', '/'))) {
                errors.add("${target.id}: generated client provider is not artifact-reachable: ${providerClass}")
            }
        }
        (target.capabilities as Map).each { Object role, Object implementation ->
            if (!constants.contains(role.toString()) || !constants.contains(implementation.toString())) {
                errors.add("${target.id}: generated bindings cannot reach ${role}=${implementation}")
            }
        }
    }

    static void verifyLegal(File root, ZipFile archive, Map target, List<String> errors) {
        ['LICENSE', 'NOTICE'].each { String name ->
            String entry = "META-INF/${name}"
            ZipEntry zipEntry = archive.getEntry(entry)
            if (zipEntry == null) { errors.add("${target.id}: missing ${entry}"); return }
            byte[] expected = new File(root, name).bytes
            if (!MessageDigest.isEqual(expected, read(archive, entry))) errors.add("${target.id}: ${entry} differs from repository ${name}")
        }
    }

    static void verifyMetadata(ZipFile archive, Map catalog, Map target, String version, List<String> errors) {
        String loader = target.loader.id.toString()
        if (loader == 'fabric') {
            Map metadata = json(archive, 'fabric.mod.json', target, errors)
            if (metadata == null) return
            Map expected = [schemaVersion: 1, id: catalog.mod.id, version: version, name: catalog.mod.name, description: catalog.mod.descriptions.en_us, authors: catalog.mod.authors, contact: catalog.mod.contact, license: catalog.mod.license, icon: catalog.mod.icon]
            expected.each { key, value -> if (metadata[key] != value) errors.add("${target.id}: Fabric ${key} differs from catalog") }
            if (metadata.environment != '*') errors.add("${target.id}: Fabric environment must be universal")
            if (metadata.entrypoints != [main: [target.metadata.serverEntrypoint], client: [target.metadata.entrypoint], modmenu: [target.metadata.modMenuEntrypoint]]) errors.add("${target.id}: Fabric entrypoints differ from catalog")
            if (metadata.depends != ['fabricloader': target.loader.predicate, 'fabric-api': target.loader.apiPredicate, minecraft: target.minecraft.predicate, java: ">=${target.java.release}"]) errors.add("${target.id}: Fabric dependencies differ from catalog")
            Map expectedSuggestions = [modmenu: ">=${target.loader.modMenuVersion}".toString()]
            (catalog.optionalDependencies as Map).each { Object dependencyId, Object ignored ->
                String predicate = CatalogTools.optionalDependencyPredicate(catalog, target, dependencyId.toString())
                if (predicate != null) expectedSuggestions[CatalogTools.fabricDependencyId(catalog, target, dependencyId.toString())] = predicate
            }
            if (metadata.suggests != expectedSuggestions) errors.add("${target.id}: Fabric suggestions differ from catalog")
            if (metadata.custom != [modmenu: [links: MetadataRenderer.modMenuLinks(catalog.mod as Map), update_checker: true]]) errors.add("${target.id}: Fabric Mod Menu card metadata differs from catalog")
            if (metadata.accessWidener != target.metadata.accessWidener) errors.add("${target.id}: Fabric access widener differs from catalog")
            CatalogTools.validateMixinDeclarations((metadata.mixins ?: []).collect {
                it instanceof Map ? it.config : it
            }, "${target.id}: fabric.mod.json", errors)
            List expectedMixins = (target.metadata.serverMixins ?: []).collect { [config: it] } + (target.metadata.mixins ?: []).collect { [config: it, environment: 'client'] }
            if ((metadata.mixins ?: []) != expectedMixins) errors.add("${target.id}: Fabric mixin list differs from catalog")
            verifyBytecodeMarker(archive, target.metadata.serverEntrypoint.toString().replace('.', '/') + '.class', target, ['net/fabricmc/api/ModInitializer'], ['net/minecraft/client'], errors)
        } else {
            String path = loader == 'forge' ? 'META-INF/mods.toml' : 'META-INF/neoforge.mods.toml'
            ZipEntry entry = archive.getEntry(path)
            if (entry == null) { errors.add("${target.id}: missing ${path}"); return }
            String text = new String(read(archive, path), StandardCharsets.UTF_8)
            String expectedText = LoaderBackend.require(loader).metadata(catalog, target, version)[path]
            if (text != expectedText) errors.add("${target.id}: ${path} differs from catalog-generated metadata")
            if (loader == 'neoforge') {
                CatalogTools.validateMixinDeclarations(
                        (text =~ /(?m)^config\s*=\s*"([^"]+)"\s*$/).collect { it[1] },
                        "${target.id}: ${path}", errors)
                ((target.metadata.serverMixins ?: []) + (target.metadata.mixins ?: [])).each { String mixin -> if (!text.contains("config=\"${mixin}\"")) errors.add("${target.id}: ${path} lacks Mixin config ${mixin}") }
            }
            if (loader == 'forge') {
                if (!text.readLines().contains('displayTest="IGNORE_SERVER_VERSION"')) errors.add("${target.id}: Forge metadata must allow vanilla clients")
                verifyBytecodeMarker(archive, target.metadata.entrypointClass.toString(), target, [], ['net/minecraft/client'], errors)
                verifyBytecodeMarker(archive, target.metadata.clientEntrypointClass.toString(), target, ['net/minecraftforge/api/distmarker/Dist', 'CLIENT'], [], errors)
            } else {
                verifyBytecodeMarker(archive, target.metadata.entrypointClass.toString(), target, ['Lnet/neoforged/fml/common/Mod;'], ['net/minecraft/client'], errors)
                verifyBytecodeMarker(archive, target.metadata.clientEntrypointClass.toString(), target, ['net/neoforged/api/distmarker/Dist', 'CLIENT'], [], errors)
            }
        }
        if ((target.metadata.files as List).contains('pack.mcmeta')) {
            Map pack = json(archive, 'pack.mcmeta', target, errors)
            if (pack != null && pack != [pack: [description: 'NCL Skins resources', pack_format: target.metadata.packFormat]]) errors.add("${target.id}: pack.mcmeta differs from catalog")
        }
    }

    static void verifyUpdateNotification(
            ZipFile archive, Map target, String version, List<String> names, List<String> errors) {
        String implementation = target.capabilities.updateNotification?.toString()
        String loader = target.loader.id.toString()
        if (loader == 'fabric') {
            String expected = target.id == 'fabric-1.20.1'
                    ? 'modmenu-default-index' : 'modmenu-static-catalog'
            if (implementation != expected) {
                errors.add("${target.id}: unexpected update notification capability ${implementation}")
                return
            }
            String entrypoint = target.metadata.modMenuEntrypoint.toString()
                    .replace('.', '/') + '.class'
            if (!names.contains(entrypoint)) {
                errors.add("${target.id}: missing Mod Menu entrypoint ${entrypoint}")
                return
            }
            String bytecode = new String(read(archive, entrypoint), StandardCharsets.ISO_8859_1)
            List<String> modernReferences = [
                    'com/terraformersmc/modmenu/api/UpdateChecker',
                    'com/terraformersmc/modmenu/api/UpdateInfo',
                    'com/terraformersmc/modmenu/api/UpdateChannel',
                    'com/naocraftlab/skins/runtime/update/UpdateCatalogClient',
                    target.id.toString()
            ]
            if (implementation == 'modmenu-default-index') {
                modernReferences.findAll { bytecode.contains(it) }.each { String reference ->
                    errors.add("${target.id}: legacy Mod Menu entrypoint references ${reference}")
                }
            } else {
                modernReferences.findAll { !bytecode.contains(it) }.each { String reference ->
                    errors.add("${target.id}: modern Mod Menu entrypoint lacks ${reference}")
                }
            }
            return
        }

        if (implementation != 'native-static-catalog') {
            errors.add("${target.id}: Forge-family target lacks native static update capability")
        }
        String modMenuEntrypoint =
                'com/naocraftlab/skins/loader/fabric/NclSkinsModMenuApi.class'
        if (names.contains(modMenuEntrypoint)) {
            errors.add("${target.id}: native target contains Fabric Mod Menu entrypoint")
        }
        names.findAll { it.endsWith('.class') }.each { String name ->
            String bytecode = new String(read(archive, name), StandardCharsets.ISO_8859_1)
            if (bytecode.contains('com/terraformersmc/modmenu/')) {
                errors.add("${target.id}:${name}: native target references Mod Menu")
            }
        }
        String metadataPath = loader == 'forge'
                ? 'META-INF/mods.toml' : 'META-INF/neoforge.mods.toml'
        if (names.contains(metadataPath)) {
            String metadata = new String(read(archive, metadataPath), StandardCharsets.UTF_8)
            String expectedUrl = MetadataRenderer.nativeUpdatesUrl(target)
            if (loader == 'neoforge' && !CatalogTools.nativeUpdateEndpoint(target, version)) {
                if (metadata.contains('updateJSONURL=')) errors.add("${target.id}: local metadata advertises an unpublished update endpoint")
            } else if (!metadata.contains("updateJSONURL=\"${expectedUrl}\"")) {
                errors.add("${target.id}: native metadata lacks exact update endpoint")
            }
        }
    }

    static void verifyResources(File root, ZipFile archive, Map catalog, Map target, List<String> names, List<String> errors) {
        List<String> locales = LocalizationVerifier.artifactLocales(catalog)
        Set<String> expected = [catalog.mod.icon, COLLECTIONS + 'NOTICE-MOJANG.md', COLLECTIONS + 'pack.mcmeta'] as Set
        expected.addAll(locales.collect { "assets/nclskins/lang/${it}.json".toString() })
        expected.addAll(locales.collect {
            (COLLECTIONS + "assets/nclskins/lang/${it}.json").toString()
        })
        if (target.metadata.accessWidener) expected.add(target.metadata.accessWidener.toString())
        if (target.metadata.accessTransformer) expected.add(target.metadata.accessTransformer.toString())
        expected.addAll(target.metadata.serverMixins ?: [])
        expected.addAll(target.metadata.mixins ?: [])
        expected.findAll { !names.contains(it) }.each { errors.add("${target.id}: missing required resource ${it}") }
        Set<String> expectedCanonicalLanguages = locales.collect {
            "assets/nclskins/lang/${it}.json".toString()
        } as Set
        Set<String> actualCanonicalLanguages = names.findAll {
            it.startsWith('assets/nclskins/lang/') && it.endsWith('.json')
        } as Set
        if (actualCanonicalLanguages != expectedCanonicalLanguages) {
            errors.add("${target.id}: canonical locale inventory differs")
        }
        Set<String> expectedCollectionLanguages = locales.collect {
            (COLLECTIONS + "assets/nclskins/lang/${it}.json").toString()
        } as Set
        Set<String> actualCollectionLanguages = names.findAll {
            it.startsWith(COLLECTIONS + 'assets/nclskins/lang/') && it.endsWith('.json')
        } as Set
        if (actualCollectionLanguages != expectedCollectionLanguages) {
            errors.add("${target.id}: Mojang collection locale inventory differs")
        }
        if (names.contains(COLLECTIONS + 'assets/nclskins/collections.json')) {
            errors.add("${target.id}: Mojang collections must be derived from resource paths")
        }

        Map english = json(archive, 'assets/nclskins/lang/en_us.json', target, errors)
        locales.each { String locale ->
            String source = LocalizationVerifier.sourceLocale(catalog, locale)
            Map language = json(archive, "assets/nclskins/lang/${locale}.json", target, errors)
            if (language != null) {
                String description = catalog.mod.descriptions[source].toString()
                LocalizationVerifier.DESCRIPTION_KEYS.each { String key ->
                    if (language[key] != description) errors.add("${target.id}: ${locale} ${key} differs from catalog")
                }
                if (english != null) {
                    LocalizationVerifier.validateLanguage(locale, language, english, false, errors)
                }
                if (language.values().any { it.toString().contains('@NCLSKINS_DESCRIPTION@') }) {
                    errors.add("${target.id}: ${locale} retains a raw description token")
                }
            }
            Map collection = json(archive,
                    COLLECTIONS + "assets/nclskins/lang/${locale}.json", target, errors)
            if (collection != null && collection.keySet() != LocalizationVerifier.collectionKeys(root)) {
                errors.add("${target.id}: ${locale} Mojang collection key manifest differs")
            }
        }
        LocalizationVerifier.aliases(catalog).each { String alias, String source ->
            ['assets/nclskins/lang/', COLLECTIONS + 'assets/nclskins/lang/'].each { String prefix ->
                String aliasPath = prefix + alias + '.json'
                String sourcePath = prefix + source + '.json'
                if (archive.getEntry(aliasPath) != null && archive.getEntry(sourcePath) != null &&
                        !MessageDigest.isEqual(read(archive, aliasPath), read(archive, sourcePath))) {
                    errors.add("${target.id}: ${aliasPath} differs from processed ${sourcePath}")
                }
            }
        }
        if (names.any { it.endsWith('.pixel.json') }) errors.add("${target.id}: artifact contains pixel-grid agent data")
        if (target.loader.id == 'neoforge') {
            List<String> forbiddenModListApis = [
                    'net/neoforged/neoforge/client/gui/modlist/ModDisplayInfo',
                    'net/neoforged/neoforge/client/gui/modlist/DefaultModDisplayInfo'
            ]
            names.findAll { it.startsWith('com/naocraftlab/skins/') && it.endsWith('.class') }.each { String classEntry ->
                String bytecode = new String(read(archive, classEntry), StandardCharsets.ISO_8859_1)
                forbiddenModListApis.findAll { bytecode.contains(it) }.each { String forbiddenApi ->
                    errors.add("${target.id}: ${classEntry} contains forbidden code-driven mod-list metadata API ${forbiddenApi}")
                }
            }
        }
        List<String> archiveIcons = names.findAll { it.startsWith(GUI_ICONS) && it.endsWith('.png') }.sort()
        File canonicalBlockbench = CatalogTools.blockbenchRoot(root, catalog)
        Path sourceIconRoot = new File(canonicalBlockbench,
                GUI_ICONS.substring(0, GUI_ICONS.length() - 1)).toPath()
        Map<String, File> sourceIcons = [:]
        Files.walk(sourceIconRoot).withCloseable { stream ->
            stream.filter { Files.isRegularFile(it) && it.toString().endsWith('.bbmodel') }.forEach { Path source ->
                String relative = sourceIconRoot.relativize(source).toString().replace('\\', '/')
                sourceIcons[relative.substring(0, relative.length() - '.bbmodel'.length()) + '.png'] = source.toFile()
            }
        }
        Set<String> expectedIcons = sourceIcons.keySet().collect { GUI_ICONS + it } as Set
        if (!sourceIcons.keySet().containsAll(REQUIRED_GUI_ICONS)) errors.add("${target.id}: source GUI icon manifest misses required resources")
        if ((archiveIcons as Set) != expectedIcons) errors.add("${target.id}: GUI icon manifest differs")
        sourceIcons.each { String relative, File source ->
            compareGeneratedResource(archive, GUI_ICONS + relative, BlockbenchPng.decode(source), target, errors)
        }
        compareResource(archive, catalog.mod.icon.toString(), BlockbenchPng.decode(
                CatalogTools.blockbenchFile(root, catalog, catalog.mod.icon.toString())), target, 128, 128, errors)
        verifyNestedPackIcon(root, archive, catalog, target, errors)
        File collections = new File(root, 'compat/resources/mojang-collections/src/main/resources/resourcepacks/mojang_collections')
        List<File> skins = []
        List<File> capes = []
        Files.walk(collections.toPath()).withCloseable { stream ->
            stream.filter {
                def relative = collections.toPath().relativize(it)
                Files.isRegularFile(it) && it.toString().endsWith('.png') &&
                        relative.nameCount > 0 && relative.getName(0).toString() == 'assets'
            }.forEach { Path path ->
                String relative = collections.toPath().relativize(path).toString()
                if (relative.contains('/textures/entity/cape/') ||
                        relative.contains('\\textures\\entity\\cape\\')) {
                    capes.add(path.toFile())
                } else {
                    skins.add(path.toFile())
                }
            }
        }
        Set<String> expectedSkins = skins.collect { COLLECTIONS + collections.toPath().relativize(it.toPath()).toString().replace(File.separatorChar, '/' as char) } as Set
        Set<String> actualSkins = names.findAll {
            it.startsWith(COLLECTIONS + 'assets/') &&
                    it.contains('/textures/entity/player/') && it.endsWith('.png')
        } as Set
        if (actualSkins != expectedSkins) errors.add("${target.id}: Mojang collection skin manifest differs")
        skins.each { File source -> compareResource(archive, COLLECTIONS + collections.toPath().relativize(source.toPath()).toString().replace(File.separatorChar, '/' as char), source, target, 64, 64, errors) }
        Set<String> expectedCapes = capes.collect { COLLECTIONS + collections.toPath().relativize(it.toPath()).toString().replace(File.separatorChar, '/' as char) } as Set
        Set<String> actualCapes = names.findAll {
            it.startsWith(COLLECTIONS + 'assets/') &&
                    it.contains('/textures/entity/cape/') && it.endsWith('.png')
        } as Set
        if (actualCapes != expectedCapes) errors.add("${target.id}: Mojang collection cape manifest differs")
        if (names.any { String name ->
            name.startsWith(COLLECTIONS + 'assets/') &&
                    (name.contains('/textures/entity/cape/') && name.endsWith('.mcmeta') ||
                            name.contains('/textures/entity/elytra/'))
        }) {
            errors.add("${target.id}: Mojang capes must not contain animation or separate elytra resources")
        }
        capes.each { File source -> compareResource(archive, COLLECTIONS + collections.toPath().relativize(source.toPath()).toString().replace(File.separatorChar, '/' as char), source, target, 64, 32, errors) }
        Set<String> collectionsIds = (skins + capes).collect { File texture -> collections.toPath().relativize(texture.toPath()).getName(1).toString() } as Set
        collectionsIds.each { String id -> if (!names.contains(COLLECTIONS + "assets/${id}/notice-mojang.md")) errors.add("${target.id}: missing collection provenance notice for ${id}") }
        if (names.any { it.endsWith('/cape-provenance.json') || it.endsWith('/mojang-capes.json') }) {
            errors.add("${target.id}: build-only Mojang cape provenance leaked into production")
        }
        verifyMojangCollectionProvenance(root, collections, archive, target, names, errors)
    }

    static void verifyMojangCollectionProvenance(
            File root, File collections, ZipFile archive, Map target, List<String> names, List<String> errors) {
        File provenanceFile = new File(root, 'gradle/asset-provenance/mojang-capes.json')
        if (!provenanceFile.isFile()) return
        File legacyIndex = new File(collections, 'assets/nclskins/collections.json')
        if (legacyIndex.exists()) {
            errors.add("${target.id}: source Mojang collection index must be absent")
        }
        Set<String> collectionIds = []
        Files.walk(new File(collections, 'assets').toPath()).withCloseable { stream ->
            stream.filter { Path path ->
                Files.isRegularFile(path) && path.toString().endsWith('.png') &&
                        (path.toString().replace('\\', '/').contains('/textures/entity/player/') ||
                                path.toString().replace('\\', '/').contains('/textures/entity/cape/'))
            }.forEach { Path path -> collectionIds.add(
                    collections.toPath().relativize(path).getName(1).toString()) }
        }
        Map provenance = new JsonSlurper().parse(provenanceFile) as Map
        if (collectionIds.size() != 15) {
            errors.add("${target.id}: Mojang resource paths must define 15 unique collections")
        }
        Map<String, String> campOutHashes = [
                'assets/mojang_the_camp_out/textures/entity/player/slim/big_foot.png':
                        '72d5dcde3bb9fc775b4ed72911564b760c2865be383c8ded6d38e258b85efb39',
                'assets/mojang_the_camp_out/textures/entity/player/wide/mushroom_forager.png':
                        'd34d94e146925c8a79e319279df2b31407e853eaf475a4e51d044b093fbf0852'
        ]
        Set<String> campOutSourcePaths = []
        Path campOut = new File(collections, 'assets/mojang_the_camp_out').toPath()
        if (Files.isDirectory(campOut)) {
            Files.walk(campOut).withCloseable { stream ->
                stream.filter { Files.isRegularFile(it) && it.toString().endsWith('.png') }.forEach {
                    campOutSourcePaths.add(collections.toPath().relativize(it).toString().replace('\\', '/'))
                }
            }
        }
        Set<String> campOutArchivePaths = names.findAll {
            it.startsWith(COLLECTIONS + 'assets/mojang_the_camp_out/') && it.endsWith('.png')
        }.collect { it.substring(COLLECTIONS.length()) } as Set
        if (campOutSourcePaths != campOutHashes.keySet() || campOutArchivePaths != campOutHashes.keySet()) {
            errors.add("${target.id}: Camp Out original path inventory differs")
        }
        String campOutNotice = new File(collections, 'assets/mojang_the_camp_out/notice-mojang.md')
                .with { it.isFile() ? it.getText('UTF-8') : '' }
        campOutHashes.each { String path, String hash ->
            File source = new File(collections, path)
            if (!source.isFile() || sha256(source) != hash) {
                errors.add("${target.id}: Camp Out original source hash differs for ${path}")
            }
            String archivePath = COLLECTIONS + path
            if (archive.getEntry(archivePath) == null ||
                    HexFormat.of().formatHex(MessageDigest.getInstance('SHA-256').digest(read(archive, archivePath))) != hash) {
                errors.add("${target.id}: Camp Out original artifact hash differs for ${path}")
            }
            if (!campOutNotice.contains(path.substring('assets/mojang_the_camp_out/'.length())) ||
                    !campOutNotice.contains(hash)) {
                errors.add("${target.id}: Camp Out notice differs from original identity for ${path}")
            }
        }
        verifyDungeonsSkinOriginals(root, collections, archive, target, names, errors)
        if (provenance.schemaVersion != 1 || provenance.releaseApproved != false ||
                provenance.approvedAssetSetSha256 != null ||
                !(provenance.entries instanceof List) || provenance.entries.isEmpty()) {
            errors.add("${target.id}: Mojang cape provenance header differs")
            return
        }
        Set<String> entryPaths = []
        provenance.entries.each { Object raw ->
            Map entry = raw as Map
            String collectionId = entry.collectionId?.toString()
            String capeId = entry.capeId?.toString()
            String texturePath = entry.texturePath?.toString()
            File texture = new File(collections, texturePath ?: '')
            if (!collectionIds.contains(collectionId) ||
                    texturePath != "assets/${collectionId}/textures/entity/cape/${capeId}.png" ||
                    entry.width != 64 || entry.height != 32 ||
                    entry.owner != 'Mojang Studios' || entry.releaseApproved != false ||
                    !(entry.sourceKind in ['minecraft_texture_cdn', 'archival_exact_copy']) ||
                    entry.provenanceStatus == null || entry.sourceUrl == null ||
                    entry.rightsNote == null || !entryPaths.add(texturePath)) {
                errors.add("${target.id}: invalid Mojang cape provenance entry ${collectionId}/${capeId}")
                return
            }
            if (!texture.isFile() || sha256(texture) != entry.sha256) {
                errors.add("${target.id}: Mojang cape hash differs for ${texturePath}")
            }
            if (entry.sourceKind == 'archival_exact_copy' && entry.officialUrlFound != false) {
                errors.add("${target.id}: archival cape must record missing official URL for ${capeId}")
            }
            File notice = new File(collections, "assets/${collectionId}/notice-mojang.md")
            String noticeText = notice.isFile() ? notice.getText('UTF-8') : ''
            String relativePath = "textures/entity/cape/${capeId}.png"
            if (!noticeText.contains(relativePath) || !noticeText.contains(entry.sha256.toString())) {
                errors.add("${target.id}: Mojang notice differs from provenance for ${collectionId}/${capeId}")
            }
        }
        Set<String> sourceCapePaths = []
        Files.walk(new File(collections, 'assets').toPath()).withCloseable { stream ->
            stream.filter { Path path ->
                Files.isRegularFile(path) && path.toString().endsWith('.png') &&
                        path.toString().replace('\\', '/').contains('/textures/entity/cape/')
            }.forEach { Path path -> sourceCapePaths.add(
                    collections.toPath().relativize(path).toString().replace('\\', '/')) }
        }
        verifyMojangCapeInventory(entryPaths, sourceCapePaths, target.id.toString(), errors)
        Set<String> expectedNotices = collectionIds.collect {
            COLLECTIONS + "assets/${it}/notice-mojang.md"
        } as Set
        Set<String> actualNotices = names.findAll {
            it.startsWith(COLLECTIONS + 'assets/') && it.endsWith('/notice-mojang.md')
        } as Set
        if (actualNotices != expectedNotices) {
            errors.add("${target.id}: Mojang collection notice inventory differs")
        }
        List<File> exactMetadata = [new File(collections, 'NOTICE-MOJANG.md')]
        exactMetadata.addAll(collectionIds.collect {
            new File(collections, "assets/${it}/notice-mojang.md")
        })
        exactMetadata.each { File source ->
            String archivePath = COLLECTIONS + collections.toPath().relativize(source.toPath())
                    .toString().replace('\\', '/')
            if (archive.getEntry(archivePath) != null &&
                    !MessageDigest.isEqual(source.bytes, read(archive, archivePath))) {
                errors.add("${target.id}: resource hash differs for ${archivePath}")
            }
        }
    }

    private static void verifyDungeonsSkinOriginals(
            File root, File collections, ZipFile archive, Map target, List<String> names, List<String> errors) {
        File index = new File(root, 'gradle/asset-provenance/mojang-dungeons-skins.json')
        if (!index.isFile()) {
            errors.add("${target.id}: missing Dungeons skin provenance")
            return
        }
        Map<String, String> hashes = new JsonSlurper().parse(index) as Map<String, String>
        Map<String, Integer> rosters = [mojang_minecraft_dungeons: 13, mojang_minecraft_dungeons_ii: 21]
        if (hashes.size() != 34 || names.any { it.endsWith('/mojang-dungeons-skins.json') }) {
            errors.add("${target.id}: Dungeons skin provenance inventory differs")
        }
        rosters.each { String namespace, Integer count ->
            String prefix = "assets/${namespace}/"
            Map<String, String> expected = hashes.findAll { String path, String hash -> path.startsWith(prefix) }
            File collection = new File(collections, prefix)
            Set<String> sourcePaths = collection.isDirectory() ? Files.walk(collection.toPath()).withCloseable { stream ->
                stream.filter { Files.isRegularFile(it) && it.toString().endsWith('.png') }.map {
                    collections.toPath().relativize(it).toString().replace('\\', '/')
                }.toList() as Set<String>
            } : [] as Set<String>
            Set<String> archivedPaths = names.findAll {
                it.startsWith(COLLECTIONS + prefix) && it.endsWith('.png')
            }.collect { it.substring(COLLECTIONS.length()) } as Set<String>
            if (expected.size() != count || expected.keySet() != sourcePaths || expected.keySet() != archivedPaths) {
                errors.add("${target.id}: Dungeons original path inventory differs for ${namespace}")
            }
            List<String> notice = new File(collection, 'notice-mojang.md')
                    .with { it.isFile() ? it.readLines('UTF-8') : [] }
            Set<String> ids = [] as Set<String>
            expected.each { String path, String hash ->
                String relative = path.substring(prefix.length())
                if (!(relative ==~ /textures\/entity\/player\/(wide|slim)\/[a-z0-9_]+\.png/) ||
                        !ids.add(relative.substring(relative.lastIndexOf('/') + 1))) {
                    errors.add("${target.id}: invalid or duplicate Dungeons skin model path ${path}")
                    return
                }
                File source = new File(collections, path)
                String archivePath = COLLECTIONS + path
                if (!source.isFile() || sha256(source) != hash || archive.getEntry(archivePath) == null ||
                        HexFormat.of().formatHex(MessageDigest.getInstance('SHA-256').digest(read(archive, archivePath))) != hash ||
                        !notice.any { it.contains("`${relative}`") && it.contains("`${hash}`") }) {
                    errors.add("${target.id}: Dungeons original identity differs for ${path}")
                }
            }
        }
    }

    static void verifyMojangCapeInventory(
            Set<String> entryPaths,
            Set<String> sourceCapePaths,
            String targetId,
            List<String> errors) {
        if (entryPaths != sourceCapePaths) {
            errors.add("${targetId}: Mojang cape provenance inventory differs")
        }
    }

    static void verifyNestedPackIcon(
            File root, ZipFile archive, Map catalog, Map target, List<String> errors) {
        String path = COLLECTIONS + 'pack.png'
        if (archive.getEntry(path) == null) {
            errors.add("${target.id}: missing required resource ${path}")
            return
        }
        compareResource(archive, path, BlockbenchPng.decode(
                CatalogTools.blockbenchFile(root, catalog, catalog.mod.icon.toString())), target, 128, 128, errors)
    }

    static void compareResource(ZipFile archive, String path, File source, Map target, int width, int height, List<String> errors) {
        if (!source.isFile() || archive.getEntry(path) == null) return
        compareResource(archive, path, source.bytes, target, width, height, errors)
    }

    static void compareResource(ZipFile archive, String path, byte[] expected, Map target, int width, int height, List<String> errors) {
        if (archive.getEntry(path) == null) return
        byte[] actual = read(archive, path)
        if (!MessageDigest.isEqual(expected, actual)) errors.add("${target.id}: resource hash differs for ${path}")
        if (actual.length < 24 || !MessageDigest.isEqual(actual[0..7] as byte[], [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a] as byte[]) || new String(actual, 12, 4, StandardCharsets.ISO_8859_1) != 'IHDR') { errors.add("${target.id}: invalid PNG ${path}"); return }
        int actualWidth = readInt(actual, 16)
        int actualHeight = readInt(actual, 20)
        if (actualWidth != width || actualHeight != height) errors.add("${target.id}: ${path} must be ${width}x${height}")
    }

    private static void compareGeneratedResource(ZipFile archive, String path, byte[] expected, Map target, List<String> errors) {
        if (archive.getEntry(path) == null) {
            errors.add("${target.id}: missing generated resource ${path}")
        } else if (!MessageDigest.isEqual(expected, read(archive, path))) {
            errors.add("${target.id}: generated resource differs from its Blockbench source ${path}")
        }
    }

    static void verifyManifest(ZipFile archive, Map target, List<String> errors) {
        ZipEntry entry = archive.getEntry('META-INF/MANIFEST.MF')
        if (entry == null) { errors.add("${target.id}: missing manifest"); return }
        String text = new String(read(archive, entry.name), StandardCharsets.UTF_8).replaceAll('\\r?\\n ', '')
        Map attributes = [:]
        text.readLines().each { String line -> int split = line.indexOf(':'); if (split > 0) attributes[line.substring(0, split).trim()] = line.substring(split + 1).trim() }
        if (attributes['Automatic-Module-Name'] != target.artifact.automaticModuleName) errors.add("${target.id}: Automatic-Module-Name differs from catalog")
        if (target.loader.id == 'forge') {
            CatalogTools.validateMixinDeclarations(
                    (attributes['MixinConfigs'] ?: '').split(',').collect { it.trim() },
                    "${target.id}: manifest", errors)
            String mixins = ((target.metadata.serverMixins ?: []) + (target.metadata.mixins ?: [])).join(',')
            if ((attributes['MixinConfigs'] ?: '') != mixins) errors.add("${target.id}: MixinConfigs differs from catalog")
        }
    }

    static void verifyForgeRefmap(ZipFile archive, Map target, List<String> names, List<String> errors) {
        if (target.loader.id != 'forge') return
        Map baseline = FORGE_REFMAPS[target.id.toString()]
        List<String> configs = (target.metadata.serverMixins ?: []) + (target.metadata.mixins ?: [])
        if (!configs.isEmpty() && baseline == null) { errors.add("${target.id}: no Forge Mixin refmap baseline"); return }
        if (baseline == null) return
        Set<String> declared = [] as Set
        configs.each { String path ->
            Map config = json(archive, path, target, errors)
            if (config == null) return
            if (config.refmap != baseline.path) errors.add("${target.id}: ${path} must declare refmap ${baseline.path}")
            String packageName = config.package?.toString()
            if (packageName == null) { errors.add("${target.id}: ${path} lacks Mixin package"); return }
            ((config.mixins ?: []) + (config.client ?: [])).each { declared.add(packageName.replace('.', '/') + '/' + it) }
        }
        Set<String> refmapEntries = names.findAll { it.endsWith('.refmap.json') } as Set
        if (refmapEntries != [baseline.path] as Set) errors.add("${target.id}: Forge Mixin refmap resource set differs")
        Map refmap = json(archive, baseline.path.toString(), target, errors)
        if (refmap == null) return
        declared.remove('com/naocraftlab/skins/compat/client/resourcelocation/optifine/mixin/OptifineCapeUtilsMixin')
        ['AnimationEngineMixin', 'PlayerMixin', 'PlayerProfileMixin', 'ModelDefinitionLoaderMixin',
         'ModelRenderManagerMixin', 'RenderManagerMixin', 'RedirectRendererMixin',
         'CapeBranchBoundPlayerMixin', 'CapeBranchRenderStateMixin',
         'CpmModelDefinitionPartsAccessor', 'CpmModelSkinTextureAccessor', 'CpmModelTextureAccessor', 'CpmModelFileBackupAccessor',
         'CpmProjectExporterInvoker', 'CpmProjectExporterMixin', 'CpmProjectTemplateMixin', 'CpmProjectTextureMixin',
         'CpmAnimatedTextureMixin', 'CpmDefinitionResourceMixin', 'CpmResolutionMixin', 'CpmProjectAsyncTemplateMixin'].each { String name ->
            String mixin = 'com/naocraftlab/skins/compat/cpm/mixin/' + name
            if (declared.remove(mixin) && !unmappedMixin(read(archive, mixin + '.class'))) {
                errors.add("${target.id}: CPM upstream binding ${name} must explicitly disable Minecraft remapping")
            }
        }
        if (declared != (baseline.mappings as Map).keySet() as Set) errors.add("${target.id}: Forge Mixin declarations differ from refmap baseline")
        if (refmap.mappings != baseline.mappings) errors.add("${target.id}: Forge Mixin production mapping baseline differs")
        if (!(refmap.data instanceof Map) || refmap.data.searge != baseline.mappings) errors.add("${target.id}: Forge Mixin searge mapping baseline differs")
    }

    static boolean unmappedMixin(byte[] bytes) {
        boolean[] unmapped = [false] as boolean[]
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (descriptor != 'Lorg/spongepowered/asm/mixin/Mixin;') return null
                return new AnnotationVisitor(Opcodes.ASM9) {
                    @Override void visit(String name, Object value) {
                        if (name == 'remap' && value == false) unmapped[0] = true
                    }
                }
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
        unmapped[0]
    }

    static void verifyCapeProjectionArtifact(Map target, List<String> names, List<String> errors) {
        if (names.any { it.startsWith('net/optifine/') }) {
            errors.add("${target.id}: production artifact must not vendor OptiFine")
        }
        boolean forgeI6 = target.id == 'forge-1.20.1'
        String optional = 'com/naocraftlab/skins/compat/client/resourcelocation/optifine/'
        List<String> forgeOnly = [
                'nclskins.optifine-cape.mixins.json',
                optional + 'OptifineMixinPlugin.class',
                optional + 'mixin/OptifineCapeUtilsMixin.class',
                optional + 'mixin/OptifinePlayerCapeMixin.class'
        ]
        forgeOnly.each { String path ->
            if (names.contains(path) != forgeI6) {
                errors.add("${target.id}: OptiFine I6 optional artifact ownership differs for ${path}")
            }
        }
        if (!names.contains('com/naocraftlab/skins/runtime/CapeProjection.class')) {
            errors.add("${target.id}: missing common cape projection")
        }
    }

    static void verifyWaveyCapesArtifact(Map target, List<String> names, List<String> errors) {
        List<String> required = [
                'com/naocraftlab/skins/compat/waveycapes/WaveyCapesIntegration.class',
                'com/naocraftlab/skins/compat/waveycapes/CapeRenderThread.class',
                'com/naocraftlab/skins/compat/waveycapes/WaveyCapesSupport.class',
                'com/naocraftlab/skins/client/TextureUseValidity.class']
        String implementation = target.capabilities.appearance
        boolean immediate = implementation in ['player-info-cache', 'skin-lookup']
        boolean prepared = implementation in ['cape-foil-pipeline-bind-groups', 'cape-foil-combined',
                                                'cape-foil-combined-stage-selector']
        if (immediate) {
            required += ['com/naocraftlab/skins/compat/client/cape/CapePassMaterial.class',
                    'com/naocraftlab/skins/compat/client/cape/CapturedCapePass.class',
                    'nclskins.cape-pass-immediate.mixins.json']
        } else {
            required += ['com/naocraftlab/skins/compat/waveycapes/WaveyCapePasses.class',
                    'com/naocraftlab/skins/compat/client/identifier/foil/CapturedCapePass.class',
                    prepared ? 'nclskins.cape-pass-prepared.mixins.json' : 'nclskins.cape-pass-buffered.mixins.json']
        }
        required.each { entry ->
            if (!names.contains(entry)) errors.add("${target.id}: missing scoped WaveyCapes adapter ${entry}")
        }
        if (names.any { entry ->
            String lower = entry.toLowerCase(Locale.ROOT)
            entry.startsWith('dev/tr7zw/') || entry.tokenize('/').contains('.agents')
                    || entry.startsWith('com/naocraftlab/skins/buildlogic/')
                    || entry == 'META-INF/services/net.neoforged.neoforgespi.transformation.ClassProcessorProvider'
                    || entry.startsWith('com/naocraftlab/skins/probe/')
                    || lower.endsWith('.jar') && ['waveycapes', 'transition', 'trender'].any {
                        lower.tokenize('/').last().startsWith(it)
                    }
        }) errors.add("${target.id}: forbidden WaveyCapes dependency or research payload")
    }

    static void verifyMixinHelperPackages(ZipFile archive, Map target, List<String> names, List<String> errors) {
        Map<String, String> reserved = [:]
        Set<String> mixins = []
        names.findAll { it.startsWith('nclskins.') && it.endsWith('.mixins.json') }.each { String path ->
            Map config = json(archive, path, target, errors)
            if (config == null) return
            String packageName = config.package?.toString()
            if (packageName == null || packageName.isBlank()) {
                errors.add("${target.id}: missing mixin package in ${path}")
                return
            }
            String prefix = packageName.replace('.', '/') + '/'
            reserved.putIfAbsent(prefix, path)
            ['mixins', 'client', 'server'].each { String group ->
                if (config[group] instanceof List) {
                    config[group].each { mixin -> mixins.add(prefix + mixin.toString().replace('.', '/')) }
                }
            }
        }
        names.findAll { it.endsWith('.class') }.each { String entry ->
            String owner = reserved.find { String prefix, String path -> entry.startsWith(prefix) }?.value
            if (owner != null && !mixins.any { String mixin -> entry == mixin + '.class'
                    || entry.startsWith(mixin + '$') }) {
                errors.add("${target.id}: ordinary helper in configured mixin package ${owner}: ${entry}")
            }
        }
        String epoch = target.minecraft.epoch.toString()
        String base = 'com/naocraftlab/skins/compat/client/'
        String ordinary = epoch in ['1.20.1', '1.21.1']
                ? base + 'resourcelocation/' + (epoch == '1.20.1' ? 'playerinfo/' : 'skinlookup/')
                : base + 'identifier/'
        List<String> helpers = epoch in ['1.20.1', '1.21.1']
                ? ['RegisteredSkinTexture.class']
                : ['SneakyUnmodifiedSkinPixels.class']
        helpers.each { String helper ->
            if (!names.contains(ordinary + helper)) {
                errors.add("${target.id}: missing ordinary mixin helper ${ordinary + helper}")
            }
            if (names.contains(ordinary + 'mixin/' + helper)) {
                errors.add("${target.id}: helper remains in configured mixin package ${ordinary + 'mixin/' + helper}")
            }
        }
        String modernBase = base + 'identifier/'
        ['OfficialCapeCaptureBridge.class',
         'mixin/SkinManagerOfficialCapeMixin.class',
         'mixin/SkinManagerOfficialOwnerMixin.class',
         'mixin/SkinManagerOfficialScopeMixin.class'].each { String forbidden ->
            if (names.contains(modernBase + forbidden)) {
                errors.add("${target.id}: original Sneaky interoperability class remains ${modernBase + forbidden}")
            }
        }
    }

    static void verifyLegacySkinRegistrationSeam(ZipFile archive, Map target, List<String> names, List<String> errors) {
        String epoch = target.minecraft.epoch.toString()
        if (!(epoch in ['1.20.1', '1.21.1'])) return
        String leaf = epoch == '1.20.1' ? 'playerinfo' : 'skinlookup'
        String base = "com/naocraftlab/skins/compat/client/resourcelocation/${leaf}/mixin/"
        String registration = base + (epoch == '1.20.1' ? 'SkinManagerProviderMixin.class' : 'SkinTextureRegistrationMixin.class')
        String texture = base + 'HttpTextureSneakyMixin.class'
        if (!names.contains(registration) || !names.contains(texture)) {
            errors.add("${target.id}: missing registered skin texture seam")
            return
        }
        if (!LegacySkinRegistrationSeamVerifier.bindsRegisteredLocationBeforeTextureRegistration(read(archive, registration))) {
            errors.add("${target.id}: skin upload must bind TextureManager registered location before register")
        }
        if (!LegacySkinRegistrationSeamVerifier.uploadsOnlyRegisteredLocation(read(archive, texture))) {
            errors.add("${target.id}: skin upload identity must originate only from registered texture location")
        }
    }

    static boolean capeShaderSupplierReadsCurrentProgram(byte[] bytecode) {
        boolean current = false
        new ClassReader(bytecode).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if (!name.startsWith('lambda$create$')) return null
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    void visitFieldInsn(int opcode, String owner, String field, String type) {
                        if (opcode == Opcodes.GETSTATIC && field == 'shader'
                                && owner.endsWith('/cape/CapeTranslucentFoilMaterial')) current = true
                    }
                }
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
        current
    }

    static void verifyCapeEntityResources(ZipFile archive, Map target, List<String> names, List<String> errors) {
        String implementation = target.capabilities.appearance
        String helper = implementation.startsWith('cape-foil-')
                ? 'com/naocraftlab/skins/compat/client/identifier/foil/CapeTranslucentFoilMaterial.class'
                : 'com/naocraftlab/skins/compat/client/cape/CapeTranslucentFoilMaterial.class'
        if (!names.contains(helper)) errors.add("${target.id}: missing selected cape entity material")
        else if (!implementation.startsWith('cape-foil-')) {
            byte[] bytecode = archive.getInputStream(archive.getEntry(helper)).withCloseable { it.readAllBytes() }
            if (!capeShaderSupplierReadsCurrentProgram(bytecode)) {
                errors.add("${target.id}: cached cape material must read the current reload shader")
            }
        }
        String fragment = 'assets/nclskins/shaders/core/cape_entity_foil.fsh'
        if (!names.contains(fragment)) { errors.add("${target.id}: missing cape entity shader"); return }
        String body = archive.getInputStream(archive.getEntry(fragment)).withCloseable { it.getText('UTF-8') }
        if (implementation in ['cape-foil-combined', 'cape-foil-combined-stage-selector']) {
            if (!body.contains('color.a <= 0.0') || body.contains('color.a = max(color.a, GlintAlpha)')
                    || !body.contains('texture(GlintSampler, texCoordGlint)')) {
                errors.add("${target.id}: combined/OIT cape shader must preserve current frame alpha")
            }
            return
        }
        if (!body.contains('texture(Sampler0, texCoord0)') || !body.contains('discard;')
                || !body.contains('color.rgb += foil * foil;')
                || !body.contains('vec3 foil = GlintAlpha * texture(')
                || !body.contains('TextureMat * vec4(texCoord0, 0.0, 1.0)') || (body =~ /color\.a\s*=/).find()) {
            errors.add("${target.id}: packaged cape shader loses alpha-aware composition")
        }
        if (!implementation.startsWith('cape-foil-')) {
            String descriptor = 'assets/nclskins/shaders/core/cape_entity_foil.json'
            if (!names.contains(descriptor)) { errors.add("${target.id}: missing entity ShaderInstance descriptor"); return }
            Map shader = new JsonSlurper().parse(archive.getInputStream(archive.getEntry(descriptor))) as Map
            if (shader.vertex != 'rendertype_entity_translucent' || shader.fragment != 'nclskins:cape_entity_foil'
                    || !(shader.samplers*.name as Set).containsAll(['Sampler0', 'Sampler1', 'Sampler2', 'Sampler3'])
                    || !(shader.uniforms*.name as Set).containsAll(['TextureMat', 'GlintAlpha'])) {
                errors.add("${target.id}: cape shader must use native entity vertices and all four samplers")
            }
        }
    }

    static void verifyPreAlphaSkinCapture(ZipFile archive, Map target, List<String> names, List<String> errors) {
        String epoch = target.minecraft.epoch.toString()
        boolean fabric = target.loader.id == 'fabric'
        if (epoch in ['1.20.1', '1.21.1']) {
            String leaf = epoch == '1.20.1' ? 'playerinfo' : 'skinlookup'
            String path = "com/naocraftlab/skins/compat/client/resourcelocation/${leaf}/mixin/HttpTextureSneakyMixin.class"
            String targetMethod = fabric ? 'method_22798' : 'processLegacySkin'
            if (!names.contains(path) || !PreAlphaSkinCaptureVerifier.wrappedBeforeOriginal(
                    read(archive, path), targetMethod, 'nclskins$capture')) {
                errors.add("${target.id}: legacy Sneaky pixels must be captured before original processLegacySkin")
            }
            return
        }
        String base = 'com/naocraftlab/skins/compat/client/identifier/mixin/'
        String duck = 'com/naocraftlab/skins/compat/client/identifier/SneakyUnmodifiedSkinPixels.class'
        if (!names.contains(duck) || !PreAlphaSkinCaptureVerifier.publicDuckLinks(read(archive, duck))) {
            errors.add("${target.id}: NativeImage Sneaky duck interface must link across packages")
        }
        String path = base + 'SkinTextureDownloaderProviderMixin.class'
        String carrier = base + 'NativeImageSneakyPixelsMixin.class'
        if (!names.contains(path) || !names.contains(carrier)) {
            errors.add("${target.id}: missing modern Sneaky pre-alpha image carrier")
            return
        }
        byte[] bytes = read(archive, path)
        if (target.capabilities?.textures == 'identifier-provider-texture-registry') {
            String configName = 'nclskins.player-skin-providers.mixins.json'
            List<String> mixins = ['SkinTextureDownloaderProviderMixin', 'NativeImageSneakyPixelsMixin',
                                   'TextureManagerProviderAccessor', 'TextureManagerEntryProviderAccessor']
            if (!names.contains(configName) || mixins.any { !names.contains(base + it + '.class') }) {
                errors.add("${target.id}: missing Sneaky texture provider registration mixins")
            } else {
                Map config = json(archive, configName, target, errors)
                if (config?.package != base[0..-2].replace('/', '.') || config.required != true
                        || !(config.client instanceof List) || mixins.any { config.client.count(it) != 1 }
                        || !PreAlphaSkinCaptureVerifier.providerRegistrationStages(bytes)) {
                    errors.add("${target.id}: invalid Sneaky texture provider registration mixins")
                }
            }
            return
        }
        boolean intermediary = fabric && epoch == '1.21.11'
        String manager = base + 'TextureManagerRegistrationMixin.class'
        List<String> requiredStages = [path, carrier, manager, base + 'DynamicTextureRegistrationMixin.class']
        String configName = 'nclskins.player-skin-providers.mixins.json'
        Map config = names.contains(configName) ? json(archive, configName, target, errors) : null
        Map<String, byte[]> stages = [:]
        requiredStages.findAll { names.count(it) == 1 }.each {
            stages[it] = read(archive, it)
        }
        if (names.count(configName) != 1 || config?.package != base[0..-2].replace('/', '.') || config.required != true
                || !(config.client instanceof List) || requiredStages.any {
                    config.client.count(it.substring(base.length(), it.length() - '.class'.length())) != 1
                } || !PreAlphaSkinCaptureVerifier.modernStages(stages, intermediary)) {
            errors.add("${target.id}: modern Sneaky pixels must be copied before native alpha forcing and published with registered texture identity")
        }
    }

    static void verifyMenuPreviewCompatibility(ZipFile archive, Map target, List<String> errors) {
        if (target.minecraft.epoch != '1.20.1') return
        String layoutElement = target.loader.id == 'fabric'
                ? 'net/minecraft/class_8021'
                : 'net/minecraft/client/gui/layouts/LayoutElement'
        verifyBytecodeMarker(
                archive,
                'com/naocraftlab/skins/compat/client/resourcelocation/playerinfo/NclSkinsMenuPreview.class',
                target,
                [layoutElement],
                [],
                errors)
    }

    static Map json(ZipFile archive, String path, Map target, List<String> errors) {
        ZipEntry entry = archive.getEntry(path)
        if (entry == null) { errors.add("${target.id}: missing ${path}"); return null }
        try { new JsonSlurper().parseText(new String(read(archive, path), StandardCharsets.UTF_8)) as Map }
        catch (Exception error) { errors.add("${target.id}: invalid ${path}: ${error.message}"); null }
    }
    static void verifyBytecodeMarker(ZipFile archive, String path, Map target, List<String> required, List<String> forbidden, List<String> errors) {
        ZipEntry entry = archive.getEntry(path)
        if (entry == null) { errors.add("${target.id}: missing entrypoint ${path}"); return }
        String bytes = new String(read(archive, path), StandardCharsets.ISO_8859_1)
        required.each { if (!bytes.contains(it)) errors.add("${target.id}:${path}: missing bytecode marker ${it}") }
        forbidden.each { if (bytes.contains(it)) errors.add("${target.id}:${path}: forbidden bytecode marker ${it}") }
    }
    static byte[] read(ZipFile archive, String name) { archive.getInputStream(archive.getEntry(name)).withCloseable { it.readAllBytes() } }
    static int readInt(byte[] bytes, int offset) { ((bytes[offset] & 0xff) << 24) | ((bytes[offset + 1] & 0xff) << 16) | ((bytes[offset + 2] & 0xff) << 8) | (bytes[offset + 3] & 0xff) }
    private ArtifactVerifier() {}
}
