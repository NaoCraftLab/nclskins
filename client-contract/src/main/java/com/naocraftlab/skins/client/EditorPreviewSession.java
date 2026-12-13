package com.naocraftlab.skins.client;

import java.util.Objects;

public final class EditorPreviewSession {
    public static final class Gallery implements AutoCloseable {
        private final java.util.function.LongSupplier clock;
        private Slot desired;
        private Slot displayed;
        private boolean closed;
        private java.util.function.Consumer<PreviewRenderer.BodyStatus> observer = value -> {};

        private static final class Slot {
            private final String source;
            private final EditorPreviewSession session;
            private java.util.function.BooleanSupplier current;
            private java.util.function.BooleanSupplier lifetime = () -> true;
            private PreviewRenderer.PreviewRequest image;
            private java.util.function.BooleanSupplier imageLifetime;
            private boolean inheritedLiveBody;
            private Slot(String source, EditorPreviewSession session, java.util.function.BooleanSupplier current) {
                this.source = source; this.session = session; this.current = current;
            }
            String source() { return source; }
            EditorPreviewSession session() { return session; }
            java.util.function.BooleanSupplier current() { return current; }
        }

        public Gallery() { this(System::nanoTime); }
        public Gallery(java.util.function.LongSupplier clock) { this.clock = Objects.requireNonNull(clock); }

        public EditorPreviewSession prepareImmediate(String source, String demand, boolean cpm, boolean world,
                java.util.function.BooleanSupplier candidateCurrent) {
            if (closed || cpm || !world) return prepare(source, demand, cpm, world, candidateCurrent);
            var previous = displayed;
            var selected = desired;
            var existing = selected != null && selected.source().equals(source) ? selected
                    : previous != null && previous.source().equals(source) ? previous : null;
            boolean inherit = existing != null && existing.inheritedLiveBody
                    && Objects.equals(existing.session().bodyDemand, demand);
            if (existing == null && previous != null && previous.image != null && previous.session().bodyWorld
                    && Objects.equals(previous.session().bodyDemand, demand)) {
                inherit = previous.lifetime.getAsBoolean() && previous.imageLifetime.getAsBoolean()
                        && previous.session().body().status() == PreviewRenderer.BodyStatus.READY;
                if (closed || displayed != previous || desired != selected) return null;
            }
            var candidate = prepare(source, demand, inherit, true, candidateCurrent);
            if (candidate != null) desired.inheritedLiveBody = inherit;
            return candidate;
        }

        public EditorPreviewSession prepare(String source, boolean cpm, boolean world,
                java.util.function.BooleanSupplier candidateCurrent) {
            return prepare(source, source, cpm, world, candidateCurrent);
        }

        public EditorPreviewSession prepare(String source, String demand, boolean cpm, boolean world,
                java.util.function.BooleanSupplier candidateCurrent) {
            Objects.requireNonNull(candidateCurrent);
            if (closed || !candidateCurrent.getAsBoolean() || closed) return null;
            if (desired == null || !desired.source().equals(source)) {
                if (desired != null && desired != displayed) desired.session().retireBody();
                if (closed || !candidateCurrent.getAsBoolean() || closed) return null;
                var next = displayed != null && displayed.source().equals(source) && displayed.lifetime.getAsBoolean()
                        && Objects.equals(displayed.session().bodyDemand, demand)
                        && displayed.session().bodyWorld == world && displayed.session().bodyExpected == (cpm && world)
                        ? displayed : new Slot(Objects.requireNonNull(source), new EditorPreviewSession(clock), candidateCurrent);
                if (next != displayed && desired != null && Objects.equals(desired.session().bodyDemand, demand)) {
                    next.session().bodyDemand = demand;
                    next.session().bodyStarted = desired.session().bodyStarted;
                }
                desired = next;
                next.session().observeBody(status -> {
                    if (closed || desired != next || !next.current().getAsBoolean() || closed || desired != next) return;
                    observer.accept(status);
                });
            }
            var selected = desired;
            selected.current = candidateCurrent;
            selected.session().beginBody(source, demand, cpm, world);
            return !closed && desired == selected && candidateCurrent.getAsBoolean() && !closed && desired == selected
                    ? selected.session() : null;
        }

        public EditorPreviewSession session(String source) {
            return !closed && desired != null && desired.source().equals(source) ? desired.session() : null;
        }

        public EditorPreviewSession retainedSession() {
            return retainedSource() == null ? null : displayed.session();
        }

        public EditorPreviewSession prepareImage(Object identity, long startedNanos, boolean inputsReady, boolean indicator) {
            if (closed || desired == null) return null;
            var selected = desired;
            boolean displayedReady = selected == displayed && selected.image != null && selected.session().imageVisible();
            if (closed || desired != selected) return null;
            if (displayedReady && (!Objects.equals(selected.session().imageIdentity, identity) || !inputsReady)) {
                var next = new Slot(selected.source(), new EditorPreviewSession(clock), selected.current());
                next.lifetime = selected.lifetime;
                next.inheritedLiveBody = selected.inheritedLiveBody;
                next.session().bodyDemand = selected.session().bodyDemand;
                next.session().bodyStarted = selected.session().bodyStarted;
                next.session().beginBody(next.source(), selected.session().bodyDemand,
                        selected.session().bodyExpected, selected.session().bodyWorld);
                desired = next;
                next.session().observeBody(status -> {
                    if (!closed && desired == next && next.current().getAsBoolean() && !closed && desired == next) observer.accept(status);
                });
                selected = next;
            }
            if (closed || desired != selected) return null;
            var session = selected.session();
            session.imageIndicator(indicator);
            session.beginImage(identity, startedNanos);
            if (!closed && desired == selected) session.imagePrerequisite(inputsReady, startedNanos);
            if (closed || desired != selected) {
                if (closed) session.invalidateDisplayedBody();
                return null;
            }
            return session;
        }

        public void lifetime(String source, java.util.function.BooleanSupplier lifetime) {
            if (!closed && desired != null && desired.source().equals(source)) desired.lifetime = Objects.requireNonNull(lifetime);
        }

        public void image(String source, PreviewRenderer.PreviewRequest request,
                java.util.function.BooleanSupplier lifetime) {
            var selected = desired;
            if (closed || selected == null || !selected.source().equals(source) || request.stageLeft() < 0
                    || !selected.session().imageVisible()) return;
            selected.image = Objects.requireNonNull(request);
            selected.imageLifetime = Objects.requireNonNull(lifetime);
        }

        public java.util.Set<TextureRegistry.TextureHandle> retainedTextures() {
            var previous = displayed;
            if (closed || previous == null || previous.image == null || !previous.lifetime.getAsBoolean()
                    || !previous.imageLifetime.getAsBoolean() || closed || displayed != previous) return java.util.Set.of();
            var appearance = previous.image.appearance();
            var textures = new java.util.HashSet<TextureRegistry.TextureHandle>();
            textures.add(appearance.skin());
            appearance.cape().ifPresent(textures::add);
            return java.util.Set.copyOf(textures);
        }

        public String retainedSource() {
            var previous = displayed;
            var next = desired;
            if (closed || previous == null || previous == next || next == null || previous.image == null
                    || !next.current().getAsBoolean() || !next.lifetime.getAsBoolean()
                    || !next.session().imagePreparing() || next.session().imageVisible() || next.session().imageSpinner()
                    || !previous.lifetime.getAsBoolean() || !previous.imageLifetime.getAsBoolean() || !previous.session().body().current().getAsBoolean()
                    || closed || displayed != previous || desired != next) return null;
            return previous.source();
        }

        public PreviewRenderer.PreviewRequest retainedImage(String source) {
            return Objects.equals(source, retainedSource()) ? displayed.image : null;
        }

        public void transformRetained(String source, float yawDegrees, float pitchDegrees, float scale) {
            var selected = desired;
            var previous = displayed;
            if (closed || selected == null || !selected.source().equals(source) || retainedSource() == null
                    || closed || desired != selected || displayed != previous) return;
            var image = previous.image;
            if (image.yawDegrees() == yawDegrees && image.pitchDegrees() == pitchDegrees && image.scale() == scale) return;
            previous.image = new PreviewRenderer.PreviewRequest(image.appearance(), image.left(), image.top(),
                    image.width(), image.height(), yawDegrees, pitchDegrees, scale, image.intent(),
                    image.stageLeft(), image.stageTop(), image.stageWidth(), image.stageHeight());
        }

        public void confirm(String source) {
            var selected = desired;
            if (closed || selected == null || !selected.source().equals(source) || !selected.current().getAsBoolean()) return;
            var body = selected.session().body();
            if (!body.current().getAsBoolean() || closed || desired != selected || !selected.current().getAsBoolean()
                    || closed || desired != selected) return;
            var previous = displayed;
            displayed = selected;
            if (previous != null && previous != selected) previous.session().retireBody();
        }

        public void observeBody(java.util.function.Consumer<PreviewRenderer.BodyStatus> observer) {
            this.observer = Objects.requireNonNull(observer);
        }

        public PreviewModelFrames.Body body() {
            var selected = desired;
            if (!closed && selected != null && selected.current().getAsBoolean() && !closed && desired == selected) {
                var body = selected.session().body();
                if (!closed && desired == selected) return body;
            }
            return new PreviewModelFrames.Body(PreviewRenderer.BodyStatus.ORDINARY, () -> false);
        }

        public boolean retains(EditorPreviewSession session) {
            if (closed) return false;
            if (displayed != null && displayed.session() == session) return displayed.lifetime.getAsBoolean() && !closed;
            var selected = desired;
            return selected != null && selected.session() == session && selected.current().getAsBoolean()
                    && !closed && desired == selected;
        }

        public boolean displays(EditorPreviewSession session) {
            return !closed && displayed != null && displayed.session() == session;
        }

        @Override public void close() {
            closed = true;
            var oldDesired = desired;
            var oldDisplayed = displayed;
            desired = null;
            displayed = null;
            if (oldDesired != null) oldDesired.session().retireBody();
            if (oldDisplayed != null && oldDisplayed != oldDesired) oldDisplayed.session().retireBody();
        }
    }

    public static final int SETTLING_TICKS = 6;
    private static final float SETTLING_HEIGHT = 0.35F;

    private boolean liveDisabled;
    private float settlingStartAge = Float.NaN;
    private float greatestAge;
    private final java.util.function.LongSupplier nanoTime;
    private String bodySource;
    private String bodyDemand;
    private long bodyStarted;
    private long bodyGeneration;
    private PreviewRenderer.BodyStatus bodyStatus = PreviewRenderer.BodyStatus.ORDINARY;
    private PreviewModelFrames.Body readyBody;
    private PreviewModelFrames.Body displayedBody;
    private Object displayedWitness;
    private long displayGeneration;
    private boolean bodyExpected;
    private boolean bodyWorld;
    private Object displayAuthority;
    private Object displayWorld;
    private Object displayPlayer;
    private PreviewModelFrames.Completion ordinaryCompletion;
    private java.util.function.Consumer<PreviewRenderer.BodyStatus> bodyObserver = value -> {};

    private Object imageIdentity;
    private long imageGeneration;
    private long imageStarted;
    private boolean imagePending;
    private boolean imageIndicator = true;
    private boolean imageInputsReady = true;
    private PreviewModelFrames.Body imageMaterial;

    public EditorPreviewSession nextImageSession() { return new EditorPreviewSession(nanoTime); }

    public void beginImage(Object identity) { beginImage(identity, nanoTime.getAsLong()); }

    public void beginImage(Object identity, long startedNanos) {
        Objects.requireNonNull(identity);
        if (Objects.equals(imageIdentity, identity)) {
            long generation = imageGeneration;
            if (imageMaterial == null || imageVisible() || generation != imageGeneration) return;
        }
        imageIdentity = identity;
        imageGeneration++;
        imageStarted = startedNanos;
        imageInputsReady = true;
        imagePending = true;
        imageMaterial = null;
    }

    public void imagePrerequisite(boolean ready, long startedNanos) {
        if (imageInputsReady == ready) return;
        if (imageVisible()) imageStarted = startedNanos;
        imageInputsReady = ready;
        imageGeneration++;
        imageMaterial = null;
        imagePending = true;
    }

    public boolean imageVisible() {
        long generation = imageGeneration;
        var material = imageMaterial;
        if (material == null) return false;
        boolean current = material.current().getAsBoolean();
        return generation == imageGeneration && imageMaterial == material && current;
    }

    public boolean imagePreparing() { return imagePending; }

    public boolean imageTracked() { return imageIdentity != null; }

    public void imageIndicator(boolean enabled) { imageIndicator = enabled; }

    public boolean imageSpinner() {
        return imageIndicator && !imageVisible() && imagePending && PreviewLoading.delayed(imageStarted, nanoTime.getAsLong());
    }

    public int imageFrame() {
        return PreviewLoading.phase(nanoTime.getAsLong());
    }

    public PreviewModelFrames.Completion imagePreparation(java.util.function.BooleanSupplier current) {
        Objects.requireNonNull(current);
        long generation = imageGeneration;
        return new PreviewModelFrames.Completion() {
            public boolean requiresConsumption() { return true; }
            public boolean current() {
                return imageIdentity != null && generation == imageGeneration && current.getAsBoolean()
                        && generation == imageGeneration;
            }
            public void accept(PreviewModelFrames.Body body) {
                Objects.requireNonNull(body);
                if (!current() || body.status() == PreviewRenderer.BodyStatus.PENDING
                        || !imageInputsReady && (body.status() == PreviewRenderer.BodyStatus.ORDINARY || body.status() == PreviewRenderer.BodyStatus.READY)) return;
                boolean success = body.status() == PreviewRenderer.BodyStatus.ORDINARY
                        || body.status() == PreviewRenderer.BodyStatus.READY;
                if (success && !body.current().getAsBoolean()) return;
                if (!current()) return;
                imageMaterial = success ? new PreviewModelFrames.Body(body.status(),
                        () -> current() && body.current().getAsBoolean() && current()) : null;
                imagePending = false;
            }
        };
    }

    public EditorPreviewSession() { this(System::nanoTime); }
    public EditorPreviewSession(java.util.function.LongSupplier nanoTime) { this.nanoTime = Objects.requireNonNull(nanoTime); }

    private FitPreparation fitPreparation;
    private boolean fitSuppressed;
    private long fitOwnerGeneration;

    public void suppressFit(String source) {
        if (!Objects.equals(bodySource, source) || fitSuppressed) return;
        fitSuppressed = true;
        declineFit();
        if (displayedBody != null) invalidateDisplayedBody(false);
    }

    public boolean fitSuppressed() { return fitSuppressed; }

    public final class FitPreparation implements AutoCloseable {
        private final java.util.concurrent.atomic.AtomicBoolean active = new java.util.concurrent.atomic.AtomicBoolean(true);
        private final long generation = fitOwnerGeneration;
        private final long started = bodyStarted;
        private final boolean bounded = bodyExpected;
        private volatile boolean joined;
        private boolean ready;

        public boolean ownerCurrent() { return generation == fitOwnerGeneration; }

        public boolean current() {
            if (bounded && !joined && nanoTime.getAsLong() - started >= java.time.Duration.ofSeconds(60).toNanos())
                active.set(false);
            return active.get();
        }

        public void complete() {
            expireBody();
            if (fitPreparation != this || !current() || terminalBody()) return;
            ready = true;
            if (readyBody != null) body(readyBody);
        }

        @Override public void close() { active.set(false); }
    }

    public FitPreparation prepareFit() {
        if (fitPreparation == null) {
            fitPreparation = new FitPreparation();
            if (bodyExpected && bodyStatus == PreviewRenderer.BodyStatus.READY) {
                bodyStatus = PreviewRenderer.BodyStatus.PENDING;
                if (displayedBody != null) invalidateDisplayedBody(false);
            }
        }
        return fitPreparation;
    }

    public void declineFit() {
        if (fitPreparation == null) return;
        fitPreparation.close();
        fitPreparation = null;
        if (readyBody != null) body(readyBody);
    }

    public void observeBody(java.util.function.Consumer<PreviewRenderer.BodyStatus> observer) {
        bodyObserver = Objects.requireNonNull(observer);
    }

    public void beginBody(String source, boolean expected, boolean world) {
        beginBody(source, source, expected, world);
    }

    public void beginBody(String source, String demand, boolean expected, boolean world) {
        boolean sourceChanged = !Objects.equals(bodySource, source) || !Objects.equals(bodyDemand, demand);
        boolean scopeChanged = sourceChanged || bodyWorld != world || bodyExpected != (expected && world);
        if (scopeChanged) fitOwnerGeneration++;
        if (scopeChanged && fitPreparation != null) {
            fitPreparation.close();
            fitPreparation = null;
        }
        var previous = bodyStatus;
        bodyWorld = world;
        if (sourceChanged) {
            fitSuppressed = false;
            bodySource = Objects.requireNonNull(source);
            if (!Objects.equals(bodyDemand, demand)) {
                bodyDemand = Objects.requireNonNull(demand);
                bodyStarted = nanoTime.getAsLong();
            }
            bodyGeneration++;
            readyBody = null;
            bodyStatus = PreviewRenderer.BodyStatus.ORDINARY;
        }
        bodyExpected = expected && world;
        if (!bodyExpected) {
            readyBody = null;
            bodyStatus = PreviewRenderer.BodyStatus.ORDINARY;
        } else if (liveDisabled) bodyStatus = PreviewRenderer.BodyStatus.FAILED;
        else if (bodyStatus == PreviewRenderer.BodyStatus.ORDINARY) bodyStatus = PreviewRenderer.BodyStatus.PENDING;
        if (scopeChanged) invalidateDisplayedBody();
        expireBody();
        if (scopeChanged || previous != bodyStatus) bodyObserver.accept(bodyStatus);
    }

    public PreviewRenderer.BodyStatus bodyStatus() { expireBody(); return bodyStatus; }

    public boolean waitsForBody() { return bodyExpected; }

    public PreviewModelFrames.Body body() {
        expireBody();
        var selected = displayedBody;
        long generation = displayGeneration;
        boolean valid = selected != null && selected.current().getAsBoolean();
        if (!valid && displayedBody == selected && generation == displayGeneration && selected != null) invalidateDisplayedBody();
        return valid && generation == displayGeneration && displayedBody == selected ? selected
                : new PreviewModelFrames.Body(PreviewRenderer.BodyStatus.ORDINARY, () -> false);
    }

    public void displayAuthority(Object authority, Object world, Object player) {
        if (Objects.equals(displayAuthority, authority) && displayWorld == world && displayPlayer == player) return;
        boolean firstAuthority = displayAuthority == null;
        displayAuthority = Objects.requireNonNull(authority);
        displayWorld = world;
        displayPlayer = player;
        if (!firstAuthority && imageIdentity != null) {
            imageGeneration++;
            if (imageMaterial != null) {
                imagePending = true;
                imageStarted = nanoTime.getAsLong();
            }
            imageMaterial = null;
        }
        invalidateDisplayedBody(false);
    }

    public PreviewModelFrames.Completion ordinaryDisplay(
            java.util.function.BooleanSupplier current) {
        Objects.requireNonNull(current);
        if (imageIdentity != null && !imageVisible()) return imagePreparation(current);
        if (ordinaryCompletion == null) {
            long generation = displayGeneration;
            var completed = completion(current, () -> true, true);
            ordinaryCompletion = new PreviewModelFrames.Completion() {
                public boolean requiresConsumption() { return imageIdentity != null; }
                public boolean current() { return generation == displayGeneration && current.getAsBoolean()
                        && generation == displayGeneration; }
                public void accept(PreviewModelFrames.Body body) { completed.accept(body); }
            };
        }
        return ordinaryCompletion;
    }

    public java.util.function.Consumer<PreviewModelFrames.Body> displayBody(java.util.function.BooleanSupplier current) {
        if (imageIdentity != null && !imageVisible()) return imagePreparation(current);
        var displayed = completion(current, frame(), false);
        if (imageIdentity == null) return displayed;
        long generation = displayGeneration;
        return new PreviewModelFrames.Completion() {
            public boolean requiresConsumption() { return true; }
            public boolean current() { return generation == displayGeneration && current.getAsBoolean()
                    && generation == displayGeneration; }
            public void accept(PreviewModelFrames.Body body) { displayed.accept(body); }
        };
    }

    private java.util.function.Consumer<PreviewModelFrames.Body> completion(
            java.util.function.BooleanSupplier current, java.util.function.BooleanSupplier frameCurrent,
            boolean ordinaryOnly) {
        Objects.requireNonNull(current);
        long generation = displayGeneration;
        long preparedGeneration = bodyGeneration;
        var preparedBody = readyBody;
        return result -> {
            Objects.requireNonNull(result);
            Object previousWitness = displayedWitness;
            if (generation != displayGeneration || !frameCurrent.getAsBoolean() || !current.getAsBoolean()
                    || !displayCurrent(generation, preparedGeneration, preparedBody, ordinaryOnly)
                    || displayedWitness != previousWitness) return;
            boolean success = result.status() == PreviewRenderer.BodyStatus.ORDINARY
                    || !ordinaryOnly && result.status() == PreviewRenderer.BodyStatus.READY;
            boolean valid = success && result.current().getAsBoolean();
            if (generation != displayGeneration || !frameCurrent.getAsBoolean() || !current.getAsBoolean()
                    || !displayCurrent(generation, preparedGeneration, preparedBody, ordinaryOnly)
                    || displayedWitness != previousWitness) return;
            Object witness = valid ? new Object() : null;
            setDisplayedBody(valid
                    ? new PreviewModelFrames.Body(result.status(),
                            () -> generation == displayGeneration && displayedWitness == witness && frameCurrent.getAsBoolean()
                                    && current.getAsBoolean() && result.current().getAsBoolean()
                                    && displayCurrent(generation, preparedGeneration, preparedBody, ordinaryOnly)
                                    && displayedWitness == witness) : null, witness);
        };
    }

    private boolean displayCurrent(long display, long prepared, PreviewModelFrames.Body selected, boolean ordinaryOnly) {
        return display == displayGeneration && (ordinaryOnly || frameCurrent(prepared, display, selected));
    }

    public void retireBody() {
        fitOwnerGeneration++;
        if (fitPreparation != null) fitPreparation.close();
        invalidateDisplayedBody();
    }

    public void invalidateDisplayedBody() { invalidateDisplayedBody(true); }

    private void invalidateDisplayedBody(boolean invalidateImage) {
        if (invalidateImage) {
            imageIdentity = null;
            imageGeneration++;
            imagePending = false;
            imageMaterial = null;
        }
        displayGeneration++;
        ordinaryCompletion = null;
        setDisplayedBody(null, null);
    }

    private void setDisplayedBody(PreviewModelFrames.Body result, Object witness) {
        boolean changed = displayedBody == null ? result != null
                : result == null || displayedBody.status() != result.status();
        displayedBody = result;
        displayedWitness = witness;
        if (changed) bodyObserver.accept(bodyStatus);
    }

    public void body(PreviewModelFrames.Body result) {
        expireBody();
        if (!bodyExpected || terminalBody() || !result.current().getAsBoolean()) return;
        bodyStatus = result.status() == PreviewRenderer.BodyStatus.ORDINARY
                ? PreviewRenderer.BodyStatus.FAILED : result.status();
        readyBody = bodyStatus == PreviewRenderer.BodyStatus.READY
                ? readyBody != null && readyBody.current().getAsBoolean() ? readyBody : result : null;
        if (bodyStatus == PreviewRenderer.BodyStatus.READY && fitPreparation != null) {
            if (!fitPreparation.ready || !fitPreparation.current()) bodyStatus = PreviewRenderer.BodyStatus.PENDING;
            else fitPreparation.joined = true;
        }
        if (terminalBody()) {
            if (fitPreparation != null) fitPreparation.close();
            invalidateDisplayedBody(false);
        }
        bodyObserver.accept(bodyStatus);
    }

    public java.util.function.BooleanSupplier frame() {
        long generation = bodyGeneration;
        long display = displayGeneration;
        PreviewModelFrames.Body selected = readyBody;
        return () -> frameCurrent(generation, display, selected)
                && (!bodyExpected || selected.current().getAsBoolean())
                && frameCurrent(generation, display, selected);
    }

    private boolean frameCurrent(long generation, long display, PreviewModelFrames.Body selected) {
        return generation == bodyGeneration && display == displayGeneration && !liveDisabled && (!bodyExpected
                || bodyStatus == PreviewRenderer.BodyStatus.READY && readyBody == selected && selected != null);
    }

    private boolean terminalBody() {
        return bodyStatus == PreviewRenderer.BodyStatus.FAILED || bodyStatus == PreviewRenderer.BodyStatus.BLOCKED
                || bodyStatus == PreviewRenderer.BodyStatus.TIMED_OUT;
    }

    private void expireBody() {
        if (bodyExpected && bodyStatus == PreviewRenderer.BodyStatus.PENDING
                && nanoTime.getAsLong() - bodyStarted >= java.time.Duration.ofSeconds(60).toNanos()) {
            bodyStatus = PreviewRenderer.BodyStatus.TIMED_OUT;
            if (fitPreparation != null) fitPreparation.close();
            invalidateDisplayedBody(false);
            readyBody = null;
            bodyObserver.accept(bodyStatus);
        }
    }

    public PreviewRenderer.LiveReason liveReason(PreviewRenderer.PreviewIntent intent,
            boolean world, boolean textureReady, boolean proxyReady) {
        if (intent != PreviewRenderer.PreviewIntent.EDITOR_DRAFT || liveDisabled)
            return PreviewRenderer.LiveReason.LIVE_UNAVAILABLE;
        if (!world) return PreviewRenderer.LiveReason.WORLD_REQUIRED;
        if (!textureReady) return PreviewRenderer.LiveReason.LOADING;
        return proxyReady ? PreviewRenderer.LiveReason.AVAILABLE : PreviewRenderer.LiveReason.LIVE_UNAVAILABLE;
    }

    public Path path(
            PreviewRenderer.PreviewIntent intent,
            boolean hasWorldAndLocalPlayer) {
        Objects.requireNonNull(intent, "intent");
        return intent == PreviewRenderer.PreviewIntent.EDITOR_DRAFT
                && hasWorldAndLocalPlayer
                && !liveDisabled
                ? Path.LIVE
                : Path.BAKED;
    }

    public boolean disableLive(RuntimeException failure) {
        Objects.requireNonNull(failure, "failure");
        if (liveDisabled) {
            return false;
        }
        liveDisabled = true;
        if (fitPreparation != null) fitPreparation.close();
        if (bodyExpected) {
            bodyStatus = PreviewRenderer.BodyStatus.FAILED;
            readyBody = null;
        }
        invalidateDisplayedBody(false);
        if (bodyExpected) bodyObserver.accept(bodyStatus);
        return true;
    }

    public SettlingMotion capeSettling(
            PreviewRenderer.PreviewIntent intent,
            boolean hasWorldAndLocalPlayer,
            PreviewRenderer.CapeMode capeMode,
            boolean capeRenderable,
            float ageTicks) {
        Objects.requireNonNull(intent, "intent");
        Objects.requireNonNull(capeMode, "capeMode");
        if (!Float.isFinite(ageTicks) || ageTicks < 0.0F) {
            throw new IllegalArgumentException("Preview age must be finite and non-negative");
        }
        if (path(intent, hasWorldAndLocalPlayer) != Path.LIVE
                || capeMode == PreviewRenderer.CapeMode.OFF
                || !capeRenderable) {
            return SettlingMotion.NONE;
        }
        greatestAge = Math.max(greatestAge, ageTicks);
        if (Float.isNaN(settlingStartAge)) {
            settlingStartAge = greatestAge;
        }
        float elapsed = Math.min(SETTLING_TICKS, greatestAge - settlingStartAge);
        if (elapsed >= SETTLING_TICKS) {
            return SettlingMotion.NONE;
        }
        float current = offset(elapsed);
        float previous = offset(Math.max(0.0F, elapsed - 1.0F));
        return new SettlingMotion(current, previous, true);
    }

    private static float offset(float elapsed) {
        float remaining = 1.0F - elapsed / SETTLING_TICKS;
        return SETTLING_HEIGHT * remaining * remaining;
    }

    public enum Path {
        BAKED,
        LIVE
    }

    public record SettlingMotion(float currentYOffset, float previousYOffset, boolean active) {
        public static final SettlingMotion NONE = new SettlingMotion(0.0F, 0.0F, false);

        public SettlingMotion {
            if (!Float.isFinite(currentYOffset) || !Float.isFinite(previousYOffset)) {
                throw new IllegalArgumentException("Settling offsets must be finite");
            }
        }
    }
}
