package com.naocraftlab.skins.compat.client.identifier.submission;

import com.naocraftlab.skins.runtime.CapeProjection;
import com.naocraftlab.skins.client.PreviewAccessories;

import com.mojang.authlib.GameProfile;
import com.naocraftlab.skins.client.CenteredPipPreviewTransform;
import com.naocraftlab.skins.client.CenteredPlayerPreviewGeometry;
import com.naocraftlab.skins.client.EditorPreviewSession;
import com.naocraftlab.skins.client.EditorPreviewTickGate;
import com.naocraftlab.skins.client.EditorPreviewClock;
import com.naocraftlab.skins.client.NativePlayerSkinLifecycle;
import com.naocraftlab.skins.client.OuterLayerPart;
import com.naocraftlab.skins.client.PreviewRenderer;
import com.naocraftlab.skins.client.PreviewStageGeometry;
import com.naocraftlab.skins.client.SkinModel;
import com.naocraftlab.skins.diagnostics.DiagnosticDetails;
import com.naocraftlab.skins.diagnostics.DiagnosticEvent;
import com.naocraftlab.skins.diagnostics.DiagnosticSink;
import com.naocraftlab.skins.client.TextureRegistry.TextureHandle;
import com.naocraftlab.skins.compat.client.identifier.CapeMaterialSnapshot;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;


public final class SubmissionPreviewRenderer
        implements PreviewRenderer<GuiGraphics>, AutoCloseable {
    private static final AtomicInteger NEXT_ENTITY_ID = new AtomicInteger(-1);
    private static final float MODEL_HEIGHT = 2.125F;
    private NativeFit nativeFit;

    @Override public boolean modelFitApplicable() {
        var client = Minecraft.getInstance();
        return !closed && client.level != null && client.player != null;
    }

    @Override public void suppressModelFit(String source) { session.suppressFit(source); }

    @Override public java.util.Optional<ModelFitPreparation> prepareModelFit(String source, PreviewAppearance appearance) {
        if (!modelFitApplicable()) return java.util.Optional.empty();
        if (nativeFit != null && nativeFit.source.equals(source) && nativeFit.appearance.skin().equals(appearance.skin())
                && nativeFit.appearance.model() == appearance.model() && nativeFit.ownerCurrent())
            return java.util.Optional.of(nativeFit);
        var owner = session;
        var previous = nativeFit;
        nativeFit = null;
        if (previous != null) previous.close();
        if (closed || session != owner || nativeFit != null) return java.util.Optional.empty();
        var admission = owner.prepareFit();
        if (closed || session != owner || nativeFit != null) return java.util.Optional.empty();
        nativeFit = new NativeFit(source, appearance, owner, admission);
        return java.util.Optional.of(nativeFit);
    }

    private final class NativeFit implements ModelFitPreparation {
        private final String source;
        private final PreviewAppearance appearance;
        private final EditorPreviewSession owner;
        private final EditorPreviewSession.FitPreparation admission;
        private final Minecraft client = Minecraft.getInstance();
        private final Object world = client.level, local = client.player;
        private final java.util.Optional<NativePlayerSkinLifecycle.Registration> texture;
        private final java.util.concurrent.CompletableFuture<ModelFitMeasurement> result = new java.util.concurrent.CompletableFuture<>();
        private final com.naocraftlab.skins.client.ScreenOwnedRenderTarget target = new com.naocraftlab.skins.client.ScreenOwnedRenderTarget();
        private volatile boolean retired, requested;
        private boolean queued, eligible, custom;
        private com.naocraftlab.skins.compat.client.identifier.measurement.WardEarsFitMode.EarsBody ears;
        private volatile com.naocraftlab.skins.runtime.EffectiveSkinSource selectedSource;
        private com.naocraftlab.skins.client.PreviewModelFrames.Body cpmBody;
        private com.naocraftlab.skins.client.PreviewModelFrames.NeutralBody neutral;
        private ModelFitMeasurement reference;
        private com.naocraftlab.skins.client.PreviewModelNormalization.Fit fit;
        private com.naocraftlab.skins.compat.client.identifier.measurement.AvatarBodyCapture capture;

        private NativeFit(String source, PreviewAppearance appearance, EditorPreviewSession owner, EditorPreviewSession.FitPreparation admission) {
            this.source = source; this.appearance = appearance; this.owner = owner; this.admission = admission;
            texture = NativePlayerSkinLifecycle.registration(appearance.skin().location());
        }

        @Override public boolean ownerCurrent() {
            if (retired || closed || !admission.ownerCurrent()) return false;
            var slot = gallerySlots.get(owner);
            boolean owned = owner == session ? nativeFit == this && (gallery == null || slot != null && slot.session() == owner)
                    : gallery != null && slot != null && slot.session() == owner && slot.fit() == this && gallery.displays(owner);
            return owned
                    && client.level == world && client.player == local
                    && NativePlayerSkinLifecycle.registration(appearance.skin().location()).equals(texture)
                    && (selectedSource == null || selectedSource.active());
        }

        @Override public boolean current() {
            return !retired && !closed && admission.current() && client.level == world && client.player == local
                    && NativePlayerSkinLifecycle.registration(appearance.skin().location()).equals(texture)
                    && texture.map(value -> value.state() != NativePlayerSkinLifecycle.State.FAILED
                            && value.state() != NativePlayerSkinLifecycle.State.RETIRED).orElse(true)
                    && (selectedSource == null || selectedSource.active())
                    && (cpmBody == null || cpmBody.current().getAsBoolean())
                    && (ears == null || ears.current());
        }

        @Override public java.util.concurrent.CompletableFuture<ModelFitMeasurement> measure() { requested = true; return result; }

        @Override public void complete(ModelFitMeasurement value) {
            if (!current()) return;
            reference = Objects.requireNonNull(value); fit = value.fit();
            if (eligible) {
                admission.complete(); target.close();
                if (neutral != null) { neutral.close(); neutral = null; }
            }
        }

        @Override public void close() {
            if (!closed && fit != null && gallery != null && gallery.displays(owner)) return;
            if (retired) return;
            retired = true; admission.close(); target.close();
            if (neutral != null) neutral.close();
            result.complete(null);
        }

        private boolean matches(PreviewRequest request) {
            return owner == session && appearance.skin().equals(request.appearance().skin())
                    && appearance.model() == request.appearance().model();
        }
    }

    private EditorPreviewSession session = new EditorPreviewSession();
    private EditorPreviewSession.Gallery gallery;
    private final java.util.Map<EditorPreviewSession, NativeSlot> gallerySlots = new java.util.LinkedHashMap<>();
    private EditorPreviewSession activeGallerySource;
    private java.util.function.Consumer<BodyStatus> bodyObserver = value -> {};
    private com.naocraftlab.skins.client.ScreenOwnedRenderTarget liveTarget = new com.naocraftlab.skins.client.ScreenOwnedRenderTarget();

    private record NativeSlot(EditorPreviewSession session, GameProfile profile, PreviewPlayer player,
            ClientLevel level, EditorPreviewClock clock, EditorPreviewTickGate tickGate, SimplePreviewRenderer baked,
            com.naocraftlab.skins.client.ScreenOwnedRenderTarget target, NativeFit fit) {}

    private void saveGallerySlot() {
        if (activeGallerySource != null && gallerySlots.containsKey(activeGallerySource)) gallerySlots.put(activeGallerySource,
                new NativeSlot(session, profile, previewPlayer, previewLevel, previewClock, previewTickGate, baked, liveTarget, nativeFit));
    }

    private void selectGallerySession(EditorPreviewSession candidate) {
        gallerySlots.computeIfAbsent(candidate, ignored -> new NativeSlot(candidate,
                new GameProfile(UUID.randomUUID(), "NCLSkinPreview"), null, null, new EditorPreviewClock(),
                new EditorPreviewTickGate(), new SimplePreviewRenderer(), new com.naocraftlab.skins.client.ScreenOwnedRenderTarget(), null));
        selectGallerySlot(candidate);
    }

    private void selectGallerySlot(EditorPreviewSession source) {
        saveGallerySlot();
        var slot = gallerySlots.get(source);
        if (slot == null) throw new IllegalStateException("Retired Gallery source");
        activeGallerySource = source;
        session = slot.session(); profile = slot.profile(); previewPlayer = slot.player(); previewLevel = slot.level();
        previewClock = slot.clock(); previewTickGate = slot.tickGate(); baked = slot.baked(); liveTarget = slot.target(); nativeFit = slot.fit();
    }

    private void retireGallerySlots() {
        saveGallerySlot();
        gallerySlots.entrySet().removeIf(entry -> {
            var slot = entry.getValue();
            if (gallery.retains(slot.session())) return false;
            if (slot.fit() != null) slot.fit().close();
            CapeProjection.retireSkin(slot.profile().id());
            try { slot.baked().close(); } finally { slot.target().close(); }
            return true;
        });
    }

    @Override public boolean prepareGalleryBody(String source, boolean cpm, java.util.function.BooleanSupplier candidateCurrent) {
        return prepareGalleryBody(source, source, cpm, candidateCurrent);
    }

    @Override public boolean prepareGalleryBody(String source, String demand, boolean cpm, java.util.function.BooleanSupplier candidateCurrent) {
        if (closed || !candidateCurrent.getAsBoolean() || closed) return false;
        if (gallery == null) {
            session.invalidateDisplayedBody();
            if (closed) return false;
            baked.close(); liveTarget.close(); CapeProjection.retireSkin(profile.id());
            if (nativeFit != null) nativeFit.close();
            nativeFit = null;
            gallery = new EditorPreviewSession.Gallery();
            gallery.observeBody(status -> { retireGallerySlots(); bodyObserver.accept(status); });
        }
        var client = Minecraft.getInstance();
        var candidate = gallery.prepare(source, demand, cpm, client.level != null && client.player != null, candidateCurrent);
        if (candidate == null || closed || gallery == null || !gallery.retains(candidate)) return false;
        saveGallerySlot();
        retireGallerySlots();
        selectGallerySession(candidate); retireGallerySlots();
        accessoryPreparation = candidate;
        return true;
    }

    @Override public boolean prepareGalleryImage(String source, boolean cpm, java.util.function.BooleanSupplier candidateCurrent) {
        if (!prepareGalleryBody(source, cpm, candidateCurrent)) return false;
        if (!session.imageTracked()) session.beginImage(source);
        return true;
    }

    @Override public boolean prepareGalleryImage(String source, boolean cpm, java.util.function.BooleanSupplier candidateCurrent,
            java.util.function.BooleanSupplier lifetime) {
        if (!prepareGalleryImage(source, cpm, candidateCurrent)) return false;
        gallery.lifetime(source, lifetime);
        return true;
    }

    @Override public boolean prepareGalleryImage(String source, String demand, boolean cpm,
            java.util.function.BooleanSupplier candidateCurrent, java.util.function.BooleanSupplier lifetime) {
        if (!prepareGalleryBody(source, demand, cpm, candidateCurrent)) return false;
        if (!session.imageTracked()) session.beginImage(source);
        gallery.lifetime(source, lifetime);
        return true;
    }

    @Override public void confirmGalleryBody(String source) {
        if (closed || gallery == null) return;
        gallery.confirm(source);
        if (!closed && gallery != null) retireGallerySlots();
    }

    @Override public java.util.Set<com.naocraftlab.skins.client.TextureRegistry.TextureHandle> retainedTextures() {
        return closed || gallery == null ? java.util.Set.of() : gallery.retainedTextures();
    }

    @Override public void transformRetained(String source, float yawDegrees, float pitchDegrees, float scale) {
        if (!closed && gallery != null) gallery.transformRetained(source, yawDegrees, pitchDegrees, scale);
    }

    @Override public void renderRetained(GuiGraphics graphics, String source) {
        if (closed || gallery == null) return;
        var previous = gallery.retainedSource();
        if (previous == null) return;
        var request = gallery.retainedImage(previous);
        if (request == null) return;
        selectGallerySlot(gallery.retainedSession());
        try { render(graphics, request); }
        finally { saveGallerySlot(); if (!closed && gallerySlots.containsKey(gallery.session(source))) selectGallerySlot(gallery.session(source)); }
    }

    @Override public void renderGallery(GuiGraphics graphics, String source, PreviewRequest request) {
        if (closed || gallery == null || !gallerySlots.containsKey(gallery.session(source))) return;
        renderRetained(graphics, source);
        if (closed || gallery == null || !gallerySlots.containsKey(gallery.session(source))) return;
        var client = Minecraft.getInstance();
        var world = client.level;
        var local = client.player;
        var registration = NativePlayerSkinLifecycle.registration(request.appearance().skin().location());
        if (gallery != null) gallery.image(source, request, () -> !closed && client.level == world && client.player == local
                && NativePlayerSkinLifecycle.registration(request.appearance().skin().location()).equals(registration));
        selectGallerySlot(gallery.session(source));
        render(graphics, request);
        saveGallerySlot();
    }

    @Override public PreviewAccessories galleryAccessories(String source, PreviewRequest request, java.util.function.BooleanSupplier inputCurrent) {
        if (closed || !inputCurrent.getAsBoolean() || closed)
            return PreviewAccessories.unavailable(LiveReason.LIVE_UNAVAILABLE);
        saveGallerySlot();
        var slot = gallerySlots.get(gallery.session(source));
        if (closed || slot == null || gallery == null)
            return PreviewAccessories.unavailable(LiveReason.LIVE_UNAVAILABLE);
        var owner = gallery;
        var client = Minecraft.getInstance();
        var reason = slot.session().liveReason(request.intent(), client.level != null && client.player != null,
                NativePlayerSkinLifecycle.isReady(request.appearance().skin().location()), slot.player() != null && slot.level() == client.level);
        var value = CapeProjection.previewAccessories(slot.profile().id(), request.appearance().skin().location(), request.appearance().model(), reason);
        return inputCurrent.getAsBoolean() && !closed && gallery == owner && gallerySlots.get(gallery.session(source)) == slot
                ? value : PreviewAccessories.unavailable(LiveReason.LIVE_UNAVAILABLE);
    }
    private java.util.function.Consumer<PreviewAccessories> accessoryObserver = value -> {};
    private EditorPreviewSession accessoryObserverSession;
    private EditorPreviewSession accessoryPreparation;
    private boolean closed;

    @Override
    public void observeAccessories(java.util.function.Consumer<PreviewAccessories> observer) {
        accessoryObserver = Objects.requireNonNull(observer);
        accessoryObserverSession = accessoryPreparation == null ? session : accessoryPreparation;
    }

    @Override
    public PreviewAccessories accessories(PreviewRequest request) {
        Minecraft client = Minecraft.getInstance();
        LiveReason reason = closed ? LiveReason.LIVE_UNAVAILABLE : session.liveReason(request.intent(),
                client.level != null && client.player != null,
                NativePlayerSkinLifecycle.isReady(request.appearance().skin().location()),
                previewPlayer != null && previewLevel == client.level);
        return CapeProjection.previewAccessories(profile.id(), request.appearance().skin().location(),
                request.appearance().model(), reason);
    }

    private java.util.function.Consumer<PreviewAccessories> accessoryObserverFor(EditorPreviewSession source) {
        var observer = accessoryObserver;
        var owner = accessoryObserverSession;
        return value -> {
            if (!closed && source == owner && accessoryObserverSession == owner && accessoryObserver == observer)
                observer.accept(value);
        };
    }

    private void clearAccessoryInspection() {
        accessoryObserverFor(session).accept(PreviewAccessories.unavailable(LiveReason.LIVE_UNAVAILABLE));
    }

    private final DiagnosticSink diagnostics;
    private EditorPreviewClock previewClock = new EditorPreviewClock();
    private EditorPreviewTickGate previewTickGate = new EditorPreviewTickGate();
    private SimplePreviewRenderer baked =
            new SimplePreviewRenderer();
    private GameProfile profile = new GameProfile(UUID.randomUUID(), "NCLSkinPreview");
    private boolean layerFailureLogged;
    private PreviewPlayer previewPlayer;
    private ClientLevel previewLevel;

    public SubmissionPreviewRenderer(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    @Override public com.naocraftlab.skins.client.PreviewModelFrames.Body body() { return gallery == null ? session.body() : gallery.body(); }

    @Override public void observeBody(java.util.function.Consumer<BodyStatus> observer) {
        bodyObserver = Objects.requireNonNull(observer);
        if (gallery == null) session.observeBody(observer);
    }

    @Override public void retireBody() {
        if (closed) return;
        if (gallery != null) {
            gallery.close();
            retireGallerySlots();
            gallery = null;
            activeGallerySource = null;
        }
        session.retireBody();
        if (nativeFit != null) nativeFit.close();
        nativeFit = null;
        CapeProjection.retireSkin(profile.id());
        baked.close();
        liveTarget.close();
        session = new EditorPreviewSession();
        session.observeBody(bodyObserver);
        profile = new GameProfile(UUID.randomUUID(), "NCLSkinPreview");
        previewPlayer = null;
        previewLevel = null;
        previewClock = new EditorPreviewClock();
        previewTickGate = new EditorPreviewTickGate();
        baked = new SimplePreviewRenderer();
        liveTarget = new com.naocraftlab.skins.client.ScreenOwnedRenderTarget();
        accessoryObserverSession = null;
        accessoryPreparation = null;
    }

    @Override public void prepareBody(String source, boolean cpm) {
        prepareBody(source, source, cpm);
    }

    @Override public void prepareBody(String source, String demand, boolean cpm) {
        if (closed) return;
        if (gallery != null) {
            gallery.close(); retireGallerySlots(); gallery = null; activeGallerySource = null;
            if (closed) return;
            nativeFit = null;
            session = new EditorPreviewSession(); session.observeBody(bodyObserver);
            profile = new GameProfile(UUID.randomUUID(), "NCLSkinPreview"); previewPlayer = null; previewLevel = null;
            previewClock = new EditorPreviewClock(); previewTickGate = new EditorPreviewTickGate();
            baked = new SimplePreviewRenderer(); liveTarget = new com.naocraftlab.skins.client.ScreenOwnedRenderTarget();
        }
        var client = Minecraft.getInstance();
        accessoryObserverSession = null;
        accessoryPreparation = session;
        session.beginBody(source, demand, cpm, !closed && client.level != null && client.player != null);
    }

    @Override
    public void render(GuiGraphics graphics, PreviewRequest request) {
        var image = session;
        if (closed) { image.invalidateDisplayedBody(); return; }
        var authorityClient = Minecraft.getInstance();
        image.displayAuthority(java.util.Arrays.asList(request.appearance().skin(), request.appearance().model(),
                request.intent(), NativePlayerSkinLifecycle.registration(request.appearance().skin().location())),
                authorityClient.level, authorityClient.player);
        if (!image.imageTracked()) { renderPrepared(graphics, request); return; }
        if (image.imageSpinner()) {
            var frame = com.naocraftlab.skins.client.PreviewLoading.frame((long) image.imageFrame() * 100_000_000L,
                    request.left(), request.top(), request.width(), request.height(), 32);
            graphics.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, Identifier.parse(frame.resource()),
                    frame.left(), frame.top(), (float) frame.u(), (float) frame.v(), frame.size(), frame.size(),
                    frame.width(), frame.height(), frame.textureWidth(), frame.textureHeight(), -1);
        }
        if (!image.imageVisible() && !image.imagePreparing()) return;
        renderPrepared(graphics, image.imageVisible() ? request : request.hidden());
    }

    @Override public void prepareImage(Object source, long startedNanos, boolean inputsReady) {
        if (closed) return;
        prepareImage(source, startedNanos);
        session.imagePrerequisite(inputsReady, startedNanos);
    }

    @Override public void prepareImage(Object source, long startedNanos, boolean inputsReady, boolean indicator) {
        if (closed) return;
        if (gallery != null) {
            saveGallerySlot();
            var candidate = gallery.prepareImage(source, startedNanos, inputsReady, indicator);
            if (candidate == null) return;
            selectGallerySession(candidate);
            accessoryPreparation = candidate;
            retireGallerySlots();
        } else {
            session.imageIndicator(indicator);
            prepareImage(source, startedNanos, inputsReady);
        }
    }

    @Override public void prepareImage(Object source, long startedNanos) {
        if (!closed) session.beginImage(source, startedNanos);
    }

    private void renderPrepared(GuiGraphics graphics, PreviewRequest request) {
        var session = this.session;
        var frameGallery = gallery;
        var frameTarget = liveTarget;
        var frameAccessoryObserver = accessoryObserverFor(session);
        Objects.requireNonNull(graphics, "graphics");
        Objects.requireNonNull(request, "request");
        if (session.waitsForBody() && session.bodyStatus() != BodyStatus.READY) {
            if (session.bodyStatus() != BodyStatus.PENDING) { renderFallback(graphics, request); return; }
            if (!NativePlayerSkinLifecycle.isReady(request.appearance().skin().location())) return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (session.path(request.intent(), minecraft.level != null && minecraft.player != null)
                        == EditorPreviewSession.Path.BAKED
                || !NativePlayerSkinLifecycle.isReady(request.appearance().skin().location())) {
            accessoryObserverFor(session).accept(accessories(request));
            renderFallback(graphics, request);
            return;
        }
        try {
            PreviewAppearance appearance = request.appearance();
            PlayerSkin skin = playerSkin(appearance);
            ItemStack chestEquipment = appearance.capeMode() == CapeMode.ELYTRA
                    ? new ItemStack(Items.ELYTRA)
                    : ItemStack.EMPTY;
            PreviewPlayer renderPlayer = previewPlayer(
                    minecraft, appearance, skin, chestEquipment);
            if (renderPlayer == null) {
                accessoryObserverFor(session).accept(accessories(request));
                renderFallback(graphics, request);
                return;
            }
            var fitting = nativeFit;
            normalization: if (fitting != null && fitting.matches(request) && fitting.current()
                    && (fitting.requested || fitting.fit != null)) {
                fitting.selectedSource = CapeProjection.skinSource(profile.id());
                var requirements = CapeProjection.previewBodyRequirements(profile.id());
                fitting.eligible = false;
                if (fitting.selectedSource != CapeProjection.skinSource(profile.id())
                        || fitting.selectedSource != null && !fitting.selectedSource.active()) return;
                fitting.custom = requirements.cpm() == com.naocraftlab.skins.client.PreviewModelFrames.Requirement.REQUIRED;
                if (!requirements.admitted()) {
                    fitting.result.complete(null); session.declineFit(); break normalization;
                }
                if (fitting.custom) {
                    var body = com.naocraftlab.skins.client.PreviewModelFrames.prepare(profile, appearance);
                    if (body.status() == BodyStatus.PENDING) { if (session.waitsForBody()) return; break normalization; }
                    if (body.status() != BodyStatus.READY || !body.current().getAsBoolean()) {
                        fitting.result.complete(null); session.declineFit(); break normalization;
                    }
                    fitting.cpmBody = body;
                    if (fitting.fit == null) {
                        if (fitting.neutral == null) fitting.neutral = com.naocraftlab.skins.client.PreviewModelFrames.neutral(profile, appearance);
                        if (fitting.neutral == null || fitting.neutral.body().status() == BodyStatus.PENDING) {
                            if (session.waitsForBody()) return; break normalization;
                        }
                        if (fitting.neutral.body().status() != BodyStatus.READY || !fitting.neutral.body().current().getAsBoolean()) {
                            fitting.result.complete(null); session.declineFit(); break normalization;
                        }
                    }
                }
                if (requirements.ears() == com.naocraftlab.skins.client.PreviewModelFrames.Requirement.REQUIRED) {
                    if (!com.naocraftlab.skins.compat.client.identifier.measurement.WardEarsFitMode.earsAvailable()) {
                        fitting.result.complete(null); session.declineFit(); break normalization;
                    }
                    if (fitting.ears == null) fitting.ears = com.naocraftlab.skins.compat.client.identifier.measurement.WardEarsFitMode.ears(fitting.selectedSource);
                    if (fitting.ears == null) { if (session.waitsForBody()) return; break normalization; }
                }
                fitting.eligible = true;
                if (fitting.fit != null) fitting.admission.complete();
            }
            if (fitting != null && fitting.matches(request) && fitting.current() && fitting.eligible
                    && fitting.requested && !fitting.result.isDone() && !fitting.queued) {
                fitting.queued = true;
                var neutralAppearance = new PreviewAppearance(appearance.skin(), appearance.model(), java.util.Optional.empty(),
                        CapeMode.OFF, com.naocraftlab.skins.client.OuterLayerVisibility.allVisible(), false, false);
                var neutralRequest = new PreviewRequest(neutralAppearance, -128, -256, 64, 128, 0, 0, 1, request.intent());
                var captureContext = new PreviewContext(minecraft.player, neutralAppearance, playerSkin(neutralAppearance),
                        ItemStack.EMPTY, fitting::current, ignored -> {});
                boolean referencePass = (fitting.custom || fitting.ears != null) && fitting.reference == null;
                captureContext.measurement(state -> {
                    var neutralScope = fitting.neutral == null ? null : fitting.neutral.open(referencePass);
                    com.naocraftlab.skins.client.PreviewModelFrames.Lease earsScope;
                    try { earsScope = fitting.ears == null ? null : fitting.ears.open(state, referencePass); }
                    catch (RuntimeException | Error failure) { try (neutralScope) { throw failure; } }
                    try {
                        fitting.capture = new com.naocraftlab.skins.compat.client.identifier.measurement.AvatarBodyCapture(state, fitting::current);
                        return () -> { try (neutralScope; earsScope) { fitting.capture.close(); } };
                    } catch (RuntimeException | Error failure) {
                        try (neutralScope; earsScope) { throw failure; }
                    }
                }, success -> {
                    var measured = success && fitting.capture != null ? fitting.capture.ordinary() : null;
                    if (measured == null) fitting.result.complete(null);
                    else if (referencePass) { fitting.reference = measured; fitting.queued = false; }
                    else if (fitting.custom || fitting.ears != null) {
                        var value = measured.fit();
                        fitting.result.complete(new ModelFitMeasurement(fitting.reference.referenceHeight(),
                                fitting.reference.referenceCenterX(), fitting.reference.referenceCenterY(), fitting.reference.referenceCenterZ(),
                                com.naocraftlab.skins.client.PreviewModelNormalization.full(fitting.reference.referenceHeight(),
                                        value.bodyHeight(), value.centerX(), value.centerY(), value.centerZ(), value.halfWidth(), value.halfDepth())));
                    } else fitting.result.complete(measured);
                });
                submit(graphics, new LivePreviewRenderState(renderPlayer, captureContext, neutralRequest, previewClock.ageTicks(renderPlayer.tickCount),
                        new Vector3f(), new Quaternionf().rotateZ((float) Math.PI), new Quaternionf(), 64,
                        failure -> fitting.result.complete(null), failure -> fitting.result.complete(null), null, fitting.target));
                return;
            }
            if (session.waitsForBody()) {
                session.body(com.naocraftlab.skins.client.PreviewModelFrames.prepare(profile, request.appearance()));
                if (session.bodyStatus() == BodyStatus.PENDING) return;
                if (session.bodyStatus() != BodyStatus.READY) { renderFallback(graphics, request); return; }
            }
            var frameCurrent = session.frame();
            var frameWorld = minecraft.level;
            var frameTexture = NativePlayerSkinLifecycle.registration(appearance.skin().location());
            var framePlayer = minecraft.player;
            boolean ordinaryFit = session.fitSuppressed() || fitting != null && fitting.matches(request)
                    && (!fitting.current() || !fitting.eligible || fitting.fit == null);
            boolean measuredFrame = fitting != null && fitting.matches(request) && fitting.current()
                    && fitting.eligible && fitting.fit != null;
            var displayed = ordinaryFit ? session.ordinaryDisplay(() -> true) : session.displayBody(() -> true);
            PreviewContext context = new PreviewContext(minecraft.player, appearance, skin, chestEquipment,
                    () -> !closed && minecraft.level == frameWorld && minecraft.player == framePlayer
                            && (frameGallery == null ? previewPlayer == renderPlayer && previewLevel == frameWorld : frameGallery.retains(session))
                            && NativePlayerSkinLifecycle.isReady(appearance.skin().location())
                            && NativePlayerSkinLifecycle.registration(appearance.skin().location()).equals(frameTexture)
                            && frameCurrent.getAsBoolean()
                            && (!measuredFrame || fitting.current() && fitting.ownerCurrent()),
                    com.naocraftlab.skins.client.PreviewModelFrames.mapStatus(displayed,
                            status -> ordinaryFit && status == BodyStatus.READY ? BodyStatus.ORDINARY : status));
            float previewAge = previewClock.ageTicks(renderPlayer.tickCount);
            applySettling(renderPlayer, previewAge, session.capeSettling(
                    request.intent(), true, appearance.capeMode(),
                    appearance.cape().isPresent(), previewAge));
            float pitch = (float) Math.toRadians(request.pitchDegrees());
            Quaternionf cameraPitch = new Quaternionf().rotateX(pitch);
            Quaternionf modelRotation = new Quaternionf().rotateZ((float) Math.PI).mul(cameraPitch);
            var centered = CenteredPlayerPreviewGeometry.centeredEntityTranslation(
                    CenteredPlayerPreviewGeometry.STANDING_PLAYER_HEIGHT, pitch);
            var fullFit = fitting != null && fitting.matches(request) && fitting.current() && fitting.eligible ? fitting.fit : null;
            float scale = 0.97F * request.height() / MODEL_HEIGHT * request.scale()
                    * (float) (fullFit == null ? 1 : fullFit.normalization());
            Vector3f translation = new Vector3f(
                    PreviewStageGeometry.modelOffsetX(request, scale),
                    centered.y() + PreviewStageGeometry.modelOffsetY(request, scale),
                    centered.z());

            if (fullFit != null) {
                float measuredDepth = (float) (scale * (Math.abs(-fullFit.centerX() * Math.sin(Math.toRadians(request.yawDegrees()))
                        + fullFit.centerZ() * Math.cos(Math.toRadians(request.yawDegrees())))
                        + (Math.abs(fullFit.centerY()) + fullFit.bodyHeight() * 0.5) * Math.abs(Math.sin(pitch))
                        + Math.hypot(fullFit.halfWidth(), fullFit.halfDepth()) * Math.abs(Math.cos(pitch))));
                context.depthExtent(Math.min(com.naocraftlab.skins.client.PreviewDepthEnvelope.MAXIMUM,
                        com.naocraftlab.skins.client.PreviewDepthEnvelope.forRequest(
                                request.intent(), scale, request.pitchDegrees(), appearance.capeMode()) + measuredDepth));
            }
            LivePreviewRenderState state =
                    new LivePreviewRenderState(
                            renderPlayer,
                            context,
                            request,
                            previewAge,
                            translation,
                            modelRotation,
                            cameraPitch,
                            scale,
                            failure -> onLiveRenderFailure(session, frameAccessoryObserver, failure),
                            this::onLiveLayerFailure,
                            null,
                            frameTarget);
            try (LivePreviewSubmission submission =
                    LivePreviewSubmission.open(graphics, state)) {
                graphics.submitEntityRenderState(
                        new AvatarRenderState(),
                        scale,
                        translation,
                        modelRotation,
                        cameraPitch,
                        request.stageLeft(),
                        request.stageTop(),
                        request.stageLeft() + request.stageWidth(),
                        request.stageTop() + request.stageHeight());
                submission.requireConsumed();
            }
        } catch (RuntimeException failure) {
            onLiveRenderFailure(session, frameAccessoryObserver, failure);
            accessoryObserverFor(session).accept(accessories(request));
            renderFallback(graphics, request);
        }
    }

    private void renderFallback(GuiGraphics graphics, PreviewRequest request) {
        var session = this.session;
        var frameGallery = gallery;
        var client = Minecraft.getInstance();
        var world = client.level;
        var local = client.player;
        var texture = NativePlayerSkinLifecycle.registration(request.appearance().skin().location());
        baked.render(graphics, request, session.ordinaryDisplay(() -> !closed && client.level == world && client.player == local
                && gallery == frameGallery && (frameGallery == null ? this.session == session : frameGallery.retains(session))
                && NativePlayerSkinLifecycle.isReady(request.appearance().skin().location())
                && NativePlayerSkinLifecycle.registration(request.appearance().skin().location()).equals(texture)));
    }

    private static void submit(GuiGraphics graphics, LivePreviewRenderState state) {
        var request = state.request();
        try (LivePreviewSubmission submission = LivePreviewSubmission.open(graphics, state)) {
            graphics.submitEntityRenderState(new AvatarRenderState(), state.scale(), state.translation(), state.rotation(),
                    state.overrideCameraAngle(), request.stageLeft(), request.stageTop(),
                    request.stageLeft() + request.stageWidth(), request.stageTop() + request.stageHeight());
            submission.requireConsumed();
        }
    }

    private PreviewPlayer previewPlayer(
            Minecraft minecraft,
            PreviewAppearance appearance,
            PlayerSkin skin,
            ItemStack chestEquipment) {
        if (minecraft.level == null || minecraft.player == null) {
            previewPlayer = null;
            previewLevel = null;
            return null;
        }
        CapeProjection.effectiveSkin(profile.id(), minecraft.player.getUUID(),
                appearance.skin().location(), appearance.model(), true);
        if (previewPlayer == null || previewLevel != minecraft.level) {
            previewPlayer = new PreviewPlayer(minecraft.level, profile);
            int id = NEXT_ENTITY_ID.getAndDecrement();
            previewPlayer.setId(id == 0 ? NEXT_ENTITY_ID.getAndDecrement() : id);
            previewLevel = minecraft.level;
        }
        previewPlayer.skin = skin;
        previewPlayer.setModelParts(modelParts(appearance));
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            previewPlayer.setItemSlot(slot, ItemStack.EMPTY);
        }
        previewPlayer.setItemSlot(EquipmentSlot.CHEST, chestEquipment.copy());
        previewPlayer.setPos(minecraft.player.position());
        previewPlayer.setYRot(0.0F);
        previewPlayer.yRotO = 0.0F;
        previewPlayer.setXRot(0.0F);
        previewPlayer.xRotO = 0.0F;
        previewPlayer.yBodyRot = 0.0F;
        previewPlayer.yBodyRotO = 0.0F;
        previewPlayer.yHeadRot = 0.0F;
        previewPlayer.yHeadRotO = 0.0F;
        previewPlayer.setOldPosAndRot();
        previewPlayer.setOnGround(true);
        previewPlayer.setPose(Pose.STANDING);
        previewPlayer.setInvisible(false);
        return previewPlayer;
    }

    private void applySettling(
            PreviewPlayer player, float previewAge,
            EditorPreviewSession.SettlingMotion motion) {
        double baseX = player.getX();
        double baseY = player.getY();
        double baseZ = player.getZ();
        player.setPos(baseX, baseY + motion.currentYOffset(), baseZ);
        player.xo = baseX;
        player.yo = baseY + motion.previousYOffset();
        player.zo = baseZ;
        player.avatarState().tick(player.position(), Vec3.ZERO);
        player.tickCount = Math.max(0, (int) Math.floor(previewAge));
        if (previewTickGate.shouldTick(previewAge, motion.active())) {
            player.tick();
            player.tickCount = Math.max(0, (int) Math.floor(previewAge));
        }
    }

    private void onLiveRenderFailure(EditorPreviewSession session,
            java.util.function.Consumer<PreviewAccessories> observer, RuntimeException failure) {
        boolean firstFailure = session.disableLive(failure);
        observer.accept(PreviewAccessories.unavailable(LiveReason.LIVE_UNAVAILABLE));
        if (firstFailure) {
            diagnostics.report(
                    DiagnosticEvent.CLIENT_PREVIEW_LIVE_DISABLED,
                    () -> DiagnosticDetails.failure(failure));
        }
    }

    private void onLiveLayerFailure(RuntimeException failure) {
        if (!layerFailureLogged) {
            layerFailureLogged = true;
            diagnostics.report(
                    DiagnosticEvent.CLIENT_PREVIEW_LAYER_SKIPPED,
                    () -> DiagnosticDetails.failure(failure));
        }
    }

    static void configure(AvatarRenderState state, PreviewRequest request) {
        PreviewAppearance appearance = request.appearance();
        state.skin = playerSkin(appearance);
        ((CapeMaterialSnapshot.Carrier) state).nclskins$setCapeMaterial(
                CapeMaterialSnapshot.preview(
                        state.skin.cape() == null ? null : state.skin.cape().texturePath().toString(),
                        appearance.cape().map(TextureHandle::location).orElse(null),
                        appearance.capeMode() == CapeMode.CAPE, appearance.capeGlint(), appearance.capeValidity()));
        state.bodyRot = 180.0F - request.yawDegrees();
        state.yRot = 0.0F;
        state.xRot = 0.0F;
        state.scale = 1.0F;
        state.ageScale = 1.0F;
        state.distanceToCameraSq = 0.0;
        state.shadowPieces.clear();
        state.outlineColor = 0;
        state.nameTag = null;
        state.scoreText = null;
        state.displayFireAnimation = false;
        state.isInvisible = false;
        state.isInvisibleToPlayer = false;
        state.isSpectator = false;
        state.isUpsideDown = false;
        state.isFullyFrozen = false;
        state.hasRedOverlay = false;
        state.isBaby = false;
        state.pose = Pose.STANDING;
        state.walkAnimationPos = 0.0F;
        state.walkAnimationSpeed = 0.0F;
        state.swimAmount = 0.0F;
        state.isCrouching = false;
        state.isFallFlying = false;
        state.isVisuallySwimming = false;
        state.isPassenger = false;
        state.isUsingItem = false;
        state.elytraRotX = CenteredPipPreviewTransform.ELYTRA_ROT_X;
        state.elytraRotY = CenteredPipPreviewTransform.ELYTRA_ROT_Y;
        state.elytraRotZ = CenteredPipPreviewTransform.ELYTRA_ROT_Z;
        state.showHat = appearance.outerLayerVisibility().visible(OuterLayerPart.HEAD);
        state.showJacket = appearance.outerLayerVisibility().visible(OuterLayerPart.BODY);
        state.showLeftPants = appearance.outerLayerVisibility().visible(OuterLayerPart.LEFT_LEG);
        state.showRightPants = appearance.outerLayerVisibility().visible(OuterLayerPart.RIGHT_LEG);
        state.showLeftSleeve = appearance.outerLayerVisibility().visible(OuterLayerPart.LEFT_ARM);
        state.showRightSleeve = appearance.outerLayerVisibility().visible(OuterLayerPart.RIGHT_ARM);
        state.showCape = appearance.capeMode() == CapeMode.CAPE;
        state.headEquipment = ItemStack.EMPTY;
        state.chestEquipment = appearance.capeMode() == CapeMode.ELYTRA
                ? new ItemStack(Items.ELYTRA)
                : ItemStack.EMPTY;
        state.legsEquipment = ItemStack.EMPTY;
        state.feetEquipment = ItemStack.EMPTY;
        state.headItem.clear();
    }

    private static byte modelParts(PreviewAppearance appearance) {
        int mask = 0;
        for (PlayerModelPart part : PlayerModelPart.values()) {
            boolean visible = switch (part) {
                case CAPE -> appearance.capeMode() == CapeMode.CAPE;
                case HAT -> appearance.outerLayerVisibility().visible(OuterLayerPart.HEAD);
                case JACKET -> appearance.outerLayerVisibility().visible(OuterLayerPart.BODY);
                case LEFT_SLEEVE -> appearance.outerLayerVisibility().visible(OuterLayerPart.LEFT_ARM);
                case RIGHT_SLEEVE -> appearance.outerLayerVisibility().visible(OuterLayerPart.RIGHT_ARM);
                case LEFT_PANTS_LEG -> appearance.outerLayerVisibility().visible(OuterLayerPart.LEFT_LEG);
                case RIGHT_PANTS_LEG -> appearance.outerLayerVisibility().visible(OuterLayerPart.RIGHT_LEG);
            };
            if (visible) {
                mask |= part.getMask();
            }
        }
        return (byte) mask;
    }

    private static PlayerSkin playerSkin(PreviewAppearance appearance) {
        ClientAsset.Texture body = texture(appearance.skin());
        ClientAsset.Texture selectedCape = appearance.cape()
                .map(SubmissionPreviewRenderer::texture).orElse(null);
        return PlayerSkin.insecure(
                body,
                appearance.capeMode() == CapeMode.CAPE ? selectedCape : null,
                appearance.capeMode() == CapeMode.ELYTRA && appearance.capeHasElytra() ? selectedCape : null,
                appearance.model() == SkinModel.SLIM ? PlayerModelType.SLIM : PlayerModelType.WIDE);
    }

    private static ClientAsset.Texture texture(TextureHandle handle) {
        Identifier id = Identifier.parse(handle.location());
        return new ClientAsset.ResourceTexture(id, id);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        session.invalidateDisplayedBody();
        if (nativeFit != null) nativeFit.close();
        if (gallery != null) { gallery.close(); retireGallerySlots(); activeGallerySource = null; }
        clearAccessoryInspection();
        accessoryObserver = value -> {};
        CapeProjection.retireSkin(profile.id());
        baked.close();
        liveTarget.close();
        previewPlayer = null;
        previewLevel = null;
    }

    static final class PreviewPlayer extends RemotePlayer {
        private PlayerSkin skin;

        private PreviewPlayer(ClientLevel level, GameProfile profile) {
            super(level, profile);
        }

        @Override
        public PlayerSkin getSkin() {
            return Objects.requireNonNull(skin, "skin");
        }

        private void setModelParts(byte value) {
            getEntityData().set(DATA_PLAYER_MODE_CUSTOMISATION, value);
        }
    }
}
