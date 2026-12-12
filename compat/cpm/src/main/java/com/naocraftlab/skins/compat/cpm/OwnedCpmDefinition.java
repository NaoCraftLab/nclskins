package com.naocraftlab.skins.compat.cpm;

import com.naocraftlab.skins.runtime.EffectiveSkinSource;
import com.tom.cpm.shared.MinecraftClientAccess;
import com.tom.cpm.shared.config.Player;
import com.tom.cpm.shared.definition.ModelDefinition;
import com.tom.cpm.shared.definition.ModelDefinitionLoader;

public final class OwnedCpmDefinition extends ModelDefinition {
    private final com.naocraftlab.skins.client.EditorPreviewClock animationClock = new com.naocraftlab.skins.client.EditorPreviewClock();
    private final EffectiveSkinSource source;
    private volatile boolean retired;
    private boolean scheduled;
    private boolean entered;
    private boolean returned;
    private boolean awaitingTerminal;
    private boolean finished;
    private volatile ModelLoadingState publishedState;
    private volatile Throwable failure;
    private volatile Thread cleanupThread;
    private boolean freed;
    private int users = 1;
    private AutoCloseable retirement;

    public OwnedCpmDefinition(ModelDefinitionLoader<?> loader, Player<?> player, EffectiveSkinSource source) {
        super(loader, player);
        this.source = source;
        retirement = source.onRetirement(this::cleanup);
    }

    @SuppressWarnings("deprecation")
    public boolean selfResources() {
        if (retired || failure != null || !source.active() || !source.preview()
                || CpmIntegration.source(getPlayerObj()) != source) return false;
        Player<?> current = MinecraftClientAccess.get().getCurrentClientPlayer();
        return current != null && source.subject().equals(current.getUUID());
    }

    private boolean selfResourceKey(com.tom.cpm.shared.config.PlayerSpecificConfigKey<?> key) {
        return (key == com.tom.cpm.shared.config.ConfigKeys.MAX_CUBE_COUNT
                || key == com.tom.cpm.shared.config.ConfigKeys.MAX_TEX_SHEET_SIZE
                || key == com.tom.cpm.shared.config.ConfigKeys.MAX_LINK_SIZE) && selfResources();
    }

    @Override public <V> void check(com.tom.cpm.shared.config.PlayerSpecificConfigKey<V> key,
            java.util.function.Predicate<V> check, com.tom.cpm.shared.definition.SafetyException.BlockReason reason)
            throws com.tom.cpm.shared.definition.SafetyException {
        if (!selfResourceKey(key)) super.check(key, check, reason);
    }

    @Override public <V> void check(com.tom.cpm.shared.config.PlayerSpecificConfigKey<V> key,
            V value, com.tom.cpm.shared.definition.SafetyException.BlockReason reason)
            throws com.tom.cpm.shared.definition.SafetyException {
        if (!selfResourceKey(key)) super.check(key, value, reason);
    }

    public void decoded() { release(); }

    public long animationTime(long worldTime) {
        return source.preview() && doRender() && CpmFrame.accepts(this)
                ? (long) (animationClock.ageTicks(0) * 50) : worldTime;
    }

    public EffectiveSkinSource source() { return source; }

    @Override public void startResolve() {
        startResolve(ModelDefinitionLoader.THREAD_POOL);
    }

    void startResolve(java.util.concurrent.Executor executor) {
        synchronized (this) {
            if (scheduled || retired || failure != null || !source.active()) return;
            scheduled = true;
            users++;
            resolveState = ModelLoadingState.RESOLVING;
            publishedState = ModelLoadingState.RESOLVING;
        }
        try {
            executor.execute(() -> {
                synchronized (this) { entered = true; }
                try {
                    if (!retired && source.active()) super.resolveAll();
                } catch (Exception failure) { setError(failure); }
                catch (Error failure) { setError(failure); throw failure; }
                finally { finishResolution(true); }
            });
        } catch (RuntimeException | Error rejected) {
            synchronized (this) {
                if (entered) throw rejected;
            }
            cleanup();
            finishResolution(true);
            throw rejected;
        }
    }

    public void retainResolution(java.util.concurrent.CompletableFuture<?> terminal) {
        synchronized (this) {
            if (!entered || returned) return;
            awaitingTerminal = true;
        }
        terminal.whenComplete((ignored, error) -> {
            try {
                if (error != null) setError(error);
            } finally { finishResolution(false); }
        });
    }

    private void finishResolution(boolean caller) {
        synchronized (this) {
            if (caller) returned = true;
            else awaitingTerminal = false;
            if (!returned || awaitingTerminal || finished) return;
            finished = true;
            if (!retired && source.active()) publishedState = failure == null ? super.getResolveState() : errorState();
        }
        release();
    }

    private ModelLoadingState errorState() {
        return failure instanceof com.tom.cpm.shared.definition.SafetyException
                ? ModelLoadingState.SAFETY_BLOCKED : ModelLoadingState.ERRORRED;
    }

    @Override public ModelLoadingState getResolveState() {
        if (retired || !source.active()) return ModelLoadingState.CLEANED_UP;
        ModelLoadingState published = publishedState;
        return published == null ? super.getResolveState() : published;
    }
    @Override public Throwable getError() { return failure == null ? super.getError() : failure; }
    @Override public void setError(Throwable error) {
        while ((error instanceof java.util.concurrent.ExecutionException
                || error instanceof java.util.concurrent.CompletionException
                || error instanceof com.google.common.util.concurrent.UncheckedExecutionException)
                && error.getCause() != null) error = error.getCause();
        synchronized (this) {
            if (failure == null) failure = error;
            if (!scheduled || finished) publishedState = errorState();
        }
        freeIfUnused();
    }
    @Override public boolean doRender() { return !retired && failure == null && source.active() && getResolveState() == ModelLoadingState.LOADED && super.doRender(); }

    public synchronized com.naocraftlab.skins.client.PreviewModelFrames.Lease acquire() {
        if (retired || failure != null || !source.active()) return null;
        users++;
        return new com.naocraftlab.skins.client.PreviewModelFrames.Lease() {
            private boolean closed;
            @Override public synchronized void close() {
                if (!closed) { closed = true; release(); }
            }
        };
    }

    @Override public void cleanup() {
        if (cleanupThread == Thread.currentThread()) { super.cleanup(); return; }
        synchronized (this) { retired = true; }
        freeIfUnused();
    }

    private void release() {
        synchronized (this) { users--; }
        freeIfUnused();
    }

    private void freeIfUnused() {
        synchronized (this) {
            if ((!retired && failure == null) || users != 0 || freed) return;
            freed = true;
        }
        try { if (retirement != null) retirement.close(); }
        catch (Exception failure) { throw new IllegalStateException("CPM retirement registration failed", failure); }
        MinecraftClientAccess.get().executeOnGameThread(() -> {
            cleanupThread = Thread.currentThread();
            try {
                Throwable error = failure;
                if (error == null) super.cleanup(); else super.setError(error);
            } finally { cleanupThread = null; }
        });
    }
}
