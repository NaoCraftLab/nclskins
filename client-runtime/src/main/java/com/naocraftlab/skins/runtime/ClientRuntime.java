package com.naocraftlab.skins.runtime;

import com.naocraftlab.skins.runtime.PreviewAssets.NumericFitResult;
import com.naocraftlab.skins.runtime.PreviewAssets.NumericFitStatus;

import com.naocraftlab.skins.client.ClientExecutor;
import com.naocraftlab.skins.client.CurrentPlayerAppearanceSource;
import com.naocraftlab.skins.client.FilePicker;
import com.naocraftlab.skins.client.GameSessionTokenSource;
import com.naocraftlab.skins.client.OuterLayerVisibilityController;
import com.naocraftlab.skins.client.PersonalSkinCatalog;
import com.naocraftlab.skins.client.PreviewRenderer;
import com.naocraftlab.skins.client.ScreenDestination;
import com.naocraftlab.skins.client.ServerAppearanceRefreshNotifier;
import com.naocraftlab.skins.client.SkinCatalogSource;
import com.naocraftlab.skins.client.SkinExtensionEnvironmentSource;
import com.naocraftlab.skins.client.SkinModel;
import com.naocraftlab.skins.client.TextureRegistry;
import com.naocraftlab.skins.core.api.ApiFailureKind;
import com.naocraftlab.skins.core.api.PublicSkinImportException;
import com.naocraftlab.skins.core.compatibility.SkinConsumer;
import com.naocraftlab.skins.core.compatibility.SkinConsumerState;
import com.naocraftlab.skins.core.compatibility.SkinExtensionEnvironment;
import com.naocraftlab.skins.core.compatibility.SkinFeatureEvidence;
import com.naocraftlab.skins.core.config.ClientConfiguration;
import com.naocraftlab.skins.core.importing.ExternalImportProbe;
import com.naocraftlab.skins.core.importing.ExternalImportSource;
import com.naocraftlab.skins.core.model.AccountState;
import com.naocraftlab.skins.core.model.AccountUiPreferences;
import com.naocraftlab.skins.core.model.AddSourceTab;
import com.naocraftlab.skins.core.model.AppearancePreset;
import com.naocraftlab.skins.core.model.AppearanceSyncStatus;
import com.naocraftlab.skins.core.model.EditorTab;
import com.naocraftlab.skins.core.model.LocalCapeReference;
import com.naocraftlab.skins.core.model.MutationResult;
import com.naocraftlab.skins.core.model.OwnedCapeInventory;
import com.naocraftlab.skins.core.model.RemoteProfile;
import com.naocraftlab.skins.core.model.SkinAsset;
import com.naocraftlab.skins.core.model.SkinReference;
import com.naocraftlab.skins.core.model.SkinVariant;
import com.naocraftlab.skins.core.png.NormalizedSkin;
import com.naocraftlab.skins.core.png.PngValidationException;
import com.naocraftlab.skins.core.png.PngValidator;
import com.naocraftlab.skins.core.provider.AppearanceProviders;
import com.naocraftlab.skins.core.provider.BuiltinProvider;
import com.naocraftlab.skins.core.provider.ProviderCape;
import com.naocraftlab.skins.core.provider.ProviderObservation;
import com.naocraftlab.skins.core.provider.ProviderSkin;
import com.naocraftlab.skins.core.reconciliation.ReconciliationPolicy.Trigger;
import com.naocraftlab.skins.core.service.AppliedAppearance;
import com.naocraftlab.skins.core.service.LibraryOperationException;
import com.naocraftlab.skins.core.service.PresetApplicationOutcome;
import com.naocraftlab.skins.core.service.RecoveryAction;
import com.naocraftlab.skins.core.service.SessionValidation;
import com.naocraftlab.skins.diagnostics.DiagnosticDetails;
import com.naocraftlab.skins.diagnostics.DiagnosticEvent;
import com.naocraftlab.skins.diagnostics.DiagnosticSink;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public final class ClientRuntime implements AutoCloseable {
    private ScreenOperationTicket beginScreenOperation() {
        state.busy = true;
        return new ScreenOperationTicket(++state.generation);
    }

    private void editorSaved(EditorFlow.SaveCompletion completion) {
        var saved = completion.saved();
        UUID previousActivePresetId = state.activePresetId;
        state.account = saved.account();
        AppearancePreset preset = findPreset(saved.presetId());
        galleryFlow.acceptSavedPreset(preset, saved.presetId());
        state.selectedCapeId = preset == null ? null : preset.capeId();
        catalogImportFlow.leaveForSavedPreset();
        state.status = completion.hadOfflineCape()
                && preset != null && preset.offlineCape() == null
                ? UiMessage.info("nclskins.capes.deleted_reference") : UiMessage.success("nclskins.status.saved");
        saved.reappliedAppearance().ifPresent(appearance -> {
            state.activePresetId = appearance.activePresetId().orElse(null);
            state.providers = appearance.providers();
            state.intentRevision = appearance.intentRevision();
            state.syncStatus = appearance.syncStatus();
            CompletableFuture<AppearanceRefresh.Result> localRebind =
                    refreshLocalAppearance(appearance.localAppearance());
            appearance.outerLayerVisibility()
                    .ifPresent(this::applyDurableOuterLayerVisibility);
            if (automaticCheckpointEligible(appearance.syncStatus())) {
                reconcileAfterLocalRebind(
                        localRebind,
                        appearance.reconciliationKey(),
                        Trigger.LOCAL_INTENT);
            }
        });
        centerGalleryIfActiveChanged(previousActivePresetId);
        if (addSourceRoot()) closeScreenOnClient();
        else returnFromEditor();
    }

    private void capeImported(CapeImportResult result) {
        result.account().ifPresent(account -> state.account = account);
        var entries = new java.util.ArrayList<>(state.account.personalCapes());
        var entry = result.entry();
        if (result.account().isEmpty() && entries.stream().noneMatch(value ->
                value.texture().entryId().equals(entry.texture().entryId()))) {
            entries.add(entry);
            state.account = state.account.withPersonalCapes(entries);
        }
    }

    private void presetUsed(LibraryEditorPort.PresetUse use) {
        presetUsed(use, true);
    }

    private CompletableFuture<AppearanceRefresh.Result> presetUsed(LibraryEditorPort.PresetUse use, boolean reconcile) {
        state.account = use.account();
        state.session = use.session();
        state.activePresetId = use.activePresetId();
        state.providers = use.providers();
        state.intentRevision = use.intentRevision();
        state.syncStatus = use.syncStatus();
        CompletableFuture<AppearanceRefresh.Result> localRebind =
                refreshLocalAppearance(use.localAppearance());
        use.outerLayerVisibility().ifPresent(this::applyDurableOuterLayerVisibility);
        if (use.remoteResult().isPresent()) {
            acceptRemoteResult(
                    use.remoteResult().orElseThrow(),
                    use.activePresetId());
        } else {
            state.remoteProfile = use.session().profile();
            state.rateLimited = state.providers.minecraftEnabled() && operations.rateLimited();
            state.status = UiMessage.info("nclskins.status.local_only");
            if (reconcile && use.selectionAssignment() && (automaticCheckpointEligible(use.syncStatus()) || use.syncStatus() == AppearanceSyncStatus.UNKNOWN || use.syncStatus() == AppearanceSyncStatus.PARTIAL)) {
                reconcileAfterLocalRebind(
                        localRebind,
                        use.syncStatus() == AppearanceSyncStatus.UNKNOWN || use.syncStatus() == AppearanceSyncStatus.PARTIAL
                                ? Trigger.EXPLICIT_RETRY : Trigger.LOCAL_INTENT);
            }
        }
        return localRebind;
    }

    private void presetDeletionCompleted(UUID presetId, LibraryEditorPort.PresetDelete deletion) {
        var current = state.account;
        state.account = new AccountState(current.schemaVersion(), current.accountId(), current.skinAssets(),
                current.personalSkins(), current.presets().stream().filter(p -> !presetId.equals(p.id())).toList(),
                deletion.account().updatedAt(), current.personalCapes());
        if (state.account.presets().stream().anyMatch(preset -> preset.id().equals(presetId))) return;
        deletion.appearance().ifPresent(appearance -> {
            if (appearance.intentRevision() < state.intentRevision) return;
            state.activePresetId = appearance.activePresetId().orElse(null);
            state.providers = appearance.providers();
            state.intentRevision = appearance.intentRevision();
            state.syncStatus = appearance.syncStatus();
            CompletableFuture<AppearanceRefresh.Result> localRebind =
                    refreshLocalAppearance(appearance.localAppearance());
            appearance.outerLayerVisibility()
                    .ifPresent(this::applyDurableOuterLayerVisibility);
            if (automaticCheckpointEligible(appearance.syncStatus())) {
                reconcileAfterLocalRebind(
                        localRebind,
                        Trigger.LOCAL_INTENT);
            }
        });
    }

    private void editProvider(ProviderFlow.EditRequest request) {
        state.providersOpen = false;
        clearRuntimeFocus("providers");
        if (request.component() == AppearanceProviders.Component.CAPE && request.provider() != BuiltinProvider.CPM) {
            openEditor(state.activePresetId);
            state.editorReturnsToProviders = editorFlow.editor() != null;
            editorFlow.inspectProviderCape(request.provider());
        } else {
            galleryFlow.discardDraft();
            galleryFlow.resetGalleryScroll();
            galleryFlow.prepareDraft();
            galleryFlow.centerGalleryOnActive();
            state.galleryReturnsToProviders = true;
        }
    }

    private static final double WHEEL_SCROLL_PIXELS = 32.0;
    private static final int SESSION_RETRY_FEEDBACK_TICKS = 6;

    private final GalleryFlow galleryFlow = new GalleryFlow(new GalleryFlow.Context() {
        public PreviewAssets previewAssets() { return previewAssets; }
        public Optional<PreviewAssets.CapeComparison> prepareCapeComparison(String capeId) {
            return ClientRuntime.this.prepareGalleryCapeComparison(capeId);
        }
        public CompletableFuture<Optional<byte[]>> loadSkinPreview(SkinReference skin) { return ClientRuntime.this.loadSkinPreview(skin); }
        public void onClient(Runnable action) { ClientRuntime.this.onClient(action); }
        public Optional<OuterLayerVisibilityController> outerLayerVisibilityController() { return outerLayerVisibilityController; }
        public PreviewRenderer.DisplayKind currentDisplayKind() { return ClientRuntime.this.currentDisplayKind(); }
        public Optional<ViewSpec.BodySource> previewSource(String revision, SkinVariant variant, Optional<UUID> presetId, long draftGeneration) {
            if (!galleryMainOpen() || state.account == null || importIdentity == null
                    || !state.account.accountId().equals(importIdentity.profileId())) return Optional.empty();
            try { if (!importIdentity.equals(operations.sessionIdentity())) return Optional.empty(); }
            catch (RuntimeException unavailable) { return Optional.empty(); }
            return Optional.of(new ViewSpec.BodySource(ViewSpec.BodyRole.GALLERY_MAIN, state.account.accountId(),
                    importAccountEpoch, importWorldEpoch, importResourceEpoch, state.galleryScreenGeneration, presetId,
                    revision, variant, draftGeneration, Optional.empty(), skinExtensionEnvironment.cpmPresent()
                            && snapshot.account().stream().flatMap(a -> a.presets().stream())
                                    .filter(p -> presetId.filter(p.id()::equals).isPresent())
                                    .map(snapshot::compatibilityFor).anyMatch(c -> c.supportedFeatures().contains(
                                            com.naocraftlab.skins.core.compatibility.SkinFeature.CUSTOMIZABLE_PLAYER_MODELS))));
        }
        public boolean galleryReady() { return state.lifecycle == ClientSnapshot.Lifecycle.READY && state.readyData; }
        public AccountUiPreferences uiPreferences() { return state.uiPreferences; }
        public void submitSections(UiPreferencesPort.GallerySectionsUpdate update, InteractionOrigin origin) {
            submitGalleryMetadata(update.scope(), () -> operations.updateGallerySections(update), preferences -> {
                if (state.uiPreferences != null) state.uiPreferences = state.uiPreferences.withGallerySections(
                        update.collapsed().keySet().stream().collect(java.util.stream.Collectors.toMap(
                                Function.identity(), preferences.collapsedGallerySections()::contains)));
            }, (success, currentDraft) -> {
                if (success) galleryFlow.sectionsConfirmed(update.collapsed().keySet(), origin, currentDraft);
            }, () -> galleryFlow.sectionsSettled(update));
        }
        public Optional<LibraryEditorPort.GalleryScope> captureGalleryMetadataScope() { return ClientRuntime.this.captureGalleryMetadataScope(); }
        public void submitDelete(LibraryEditorPort.GalleryScope scope, UUID presetId,
                java.util.function.BiConsumer<LibraryEditorPort.PresetDelete, Boolean> completion) {
            ClientRuntime.this.submitGalleryDelete(scope, presetId, completion);
        }
        public void submitFavorite(LibraryEditorPort.PresetFavoriteUpdate update, InteractionOrigin origin) {
            submitGalleryMetadata(update.scope(), () -> operations.setPresetFavorite(update), account -> {
                var favorite = account.presets().stream().filter(p -> p.id().equals(update.presetId()))
                        .findFirst().orElseThrow().favorite();
                var current = state.account;
                state.account = new AccountState(current.schemaVersion(), current.accountId(), current.skinAssets(),
                        current.personalSkins(), current.presets().stream().map(p -> p.id().equals(update.presetId())
                                ? p.withFavorite(favorite) : p).toList(), current.updatedAt(), current.personalCapes());
            }, (success, currentDraft) -> {
                if (success && currentDraft) galleryFlow.favoriteConfirmed(update.presetId(), origin);
            }, () -> galleryFlow.favoriteSettled(update));
        }
        public Optional<LibraryEditorPort.GalleryScope> captureGalleryScope(long generation) { return ClientRuntime.this.captureGalleryScope(generation); }
        public void submitGalleryApply(LibraryEditorPort.GalleryApplyRequest request) { ClientRuntime.this.submitGalleryApply(request); }
        public void resetGalleryDraft(LibraryEditorPort.GalleryScope scope) { ClientRuntime.this.resetGalleryDraft(scope); }
        public void acceptDraft(EditorDraftTransfer transfer) { catalogImportFlow.leaveForDuplicate(); editorFlow.acceptDraft(transfer); galleryFlow.acceptDraftSelection(transfer.selectedPresetId()); }
        public ClientSnapshot snapshot() { return snapshot; }
        public boolean busy() { return state.busy; }
        public AccountState account() { return state.account; }
        public TextResolver textResolver() { return textResolver; }
        public UUID activePresetId() { return state.activePresetId; }
        public int viewportHeight() { return viewportHeight; }
        public PreviewRenderer.CapeMode preferredCapeMode() { return preferredCapeMode; }
        public void galleryPreviewModeChanged(PreviewRenderer.CapeMode mode) { acceptCapePreviewMode(mode); }
        public LibraryEditorPort libraryEditorPort() { return operations; }
        public ClientSessionView clientSessionView() { return operations; }
        public AppearanceSyncStatus syncStatus() { return state.syncStatus; }
        public int viewportWidth() { return viewportWidth; }
        public boolean galleryReturnsToProviders() { return state.galleryReturnsToProviders; }
        public void closeScreen() { ClientRuntime.this.closeScreen(); }
        public void doneGallery() { ClientRuntime.this.doneGallery(); }
        public void armRateLimitRecovery() { ClientRuntime.this.armRateLimitRecovery(); }
        public void requestRuntimeFocus(String screenId, String widgetId) { ClientRuntime.this.requestRuntimeFocus(screenId, widgetId); }
        public void diagnose(DiagnosticEvent event, Throwable failure) { ClientRuntime.this.diagnose(event, failure); }
        public void openAddSource() { ClientRuntime.this.openAddSource(); }
        public void openAddSource(AddSourceTab override) { ClientRuntime.this.openAddSource(override); }
        public Optional<com.naocraftlab.skins.core.model.RemoteProfile> editorProfile() { return ClientRuntime.this.editorProfile(); }
        public List<com.naocraftlab.skins.core.model.OwnedCapeEntry> editorOwnedCapes() { return ClientRuntime.this.editorOwnedCapes(); }
        public void openEditor(UUID presetId) { ClientRuntime.this.openEditor(presetId); }
        public void closeToProviders() { ClientRuntime.this.closeToProviders(); }
        public void retrySelectedCape() { ClientRuntime.this.retrySelectedCape(); }
        public void retrySession() { ClientRuntime.this.retrySession(); }
        public <T> void submit(
            UiMessage progress, ThrowingSupplier<T> operation, Consumer<T> completion) { ClientRuntime.this.submit(progress, operation, completion); }
        public <T> void submitRemote(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Function<T, Optional<PresetApplicationOutcome>> completedOutcome) { ClientRuntime.this.submitRemote(progress, operation, completion, completedOutcome); }
        public <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion) { ClientRuntime.this.submit(progress, operation, completion, failureCompletion); }
        public <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion,
            Function<T, Optional<PresetApplicationOutcome>> completedOutcome) { ClientRuntime.this.submit(progress, operation, completion, failureCompletion, completedOutcome); }
        public void publish() { ClientRuntime.this.publish(); }
        public SkinVariant currentPlayerVariant() { return ClientRuntime.this.currentPlayerVariant(); }
        public SkinVariant preferredSkinVariant() { return ClientRuntime.this.preferredSkinVariant(); }
        public AppearancePreset findPreset(UUID id) { return ClientRuntime.this.findPreset(id); }
        public void showFeedback(UiMessage message) { state.status = message; }
        public void presetUsed(LibraryEditorPort.PresetUse use) { ClientRuntime.this.presetUsed(use); }
    });
    private final EditorFlow editorFlow = new EditorFlow(new EditorFlow.Context() {

        public void editorPngReplaced() { catalogImportFlow.editorPngReplaced(); }
        public void retireEditorSaveScope() { importEditLifetime++; }
        public void editorSaveRetired() {
            observeImportIdentity();
            catalogImportFlow.closeScreens();
        }
        public PreviewAssets previewAssets() { return previewAssets; }
        public SkinExtensionEnvironment skinEnvironment() { return skinExtensionEnvironment; }
        public PreviewRenderer.DisplayKind currentDisplayKind() { return ClientRuntime.this.currentDisplayKind(); }
        public AccountState account() { return state.account; }
        public AccountUiPreferences uiPreferences() { return state.uiPreferences; }
        public UiPreferencesPort uiPreferencesPort() { return operations; }
        public LibraryEditorPort libraryEditorPort() { return operations; }
        public CatalogRead catalogRead() { return operations; }
        public CatalogMaterialization catalogMaterialization() { return operations; }
        public Executor worker() { return worker; }
        public ClientExecutor clientExecutor() { return clientExecutor; }
        public AppearanceProviders providers() { return state.providers; }
        public RemoteProfile remoteProfile() { return state.remoteProfile; }
        public OwnedCapeInventory ownedCapes() { return state.ownedCapes; }
        public UUID activePresetId() { return state.activePresetId; }
        public TextResolver textResolver() { return textResolver; }
        public int viewportHeight() { return viewportHeight; }
        public PreviewRenderer.CapeMode preferredCapeMode() { return preferredCapeMode; }
        public int viewportWidth() { return viewportWidth; }
        public ViewChromeMetrics viewChromeMetrics() { return viewChromeMetrics; }
        public FilePicker filePicker() { return filePicker; }
        public boolean disposed() { return disposed; }
        public ClientSnapshot snapshot() { return snapshot; }
        public ViewSpec view(int width, int height, int mouseX, int mouseY) { return ClientRuntime.this.view(width, height, mouseX, mouseY); }
        public ViewSpec view(
            int width,
            int height,
            int mouseX,
            int mouseY,
            ViewChromeMetrics chromeMetrics) { return ClientRuntime.this.view(width, height, mouseX, mouseY, chromeMetrics); }
        public ViewSpec withRuntimeFocus(ViewSpec view) { return ClientRuntime.this.withRuntimeFocus(view); }
        public void requestRuntimeFocus(String screenId, String widgetId) { ClientRuntime.this.requestRuntimeFocus(screenId, widgetId); }
        public void clearRuntimeFocus(String screenId) { ClientRuntime.this.clearRuntimeFocus(screenId); }
        public void applyNavigationScroll(ViewSpec.NavigationNode node, double offsetPixels) { ClientRuntime.this.applyNavigationScroll(node, offsetPixels); }
        public CompletableFuture<Optional<byte[]>> loadSkinPreview(SkinReference reference) { return ClientRuntime.this.loadSkinPreview(reference); }
        public CompletableFuture<Optional<byte[]>> loadSkinPreview(ViewSpec.Preview preview) { return ClientRuntime.this.loadSkinPreview(preview); }
        public SkinFeatureEvidence analyzeImportedSkinFeatureEvidence(byte[] pngBytes)
            throws PngValidationException { return ClientRuntime.analyzeImportedSkinFeatureEvidence(pngBytes); }
        public SkinFeatureEvidence analyzeStoredSkinFeatureEvidence(byte[] pngBytes)
            throws PngValidationException { return ClientRuntime.analyzeStoredSkinFeatureEvidence(pngBytes); }
        public void diagnose(DiagnosticEvent event, Throwable failure) { ClientRuntime.this.diagnose(event, failure); }
        public void retainKeyboardFocus(
            InteractionOrigin origin, String screenId, String widgetId) { ClientRuntime.this.retainKeyboardFocus(origin, screenId, widgetId); }
        public void returnFromEditor() { ClientRuntime.this.returnFromEditor(); }
        public void installWarmedCapePreviews(UUID accountId, boolean replaceResources) { ClientRuntime.this.installWarmedCapePreviews(accountId, replaceResources); }
        public void rememberPreferredSkinVariant(SkinVariant variant) { ClientRuntime.this.rememberPreferredSkinVariant(variant); }
        public <T> void submit(
            UiMessage progress, ThrowingSupplier<T> operation, Consumer<T> completion) { ClientRuntime.this.submit(progress, operation, completion); }
        public <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion) { ClientRuntime.this.submit(progress, operation, completion, failureCompletion); }
        public <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion,
            Function<T, Optional<PresetApplicationOutcome>> completedOutcome) { ClientRuntime.this.submit(progress, operation, completion, failureCompletion, completedOutcome); }
        public boolean current(ScreenOperationTicket ticket) { return ClientRuntime.this.current(ticket.generation()); }
        public void publish() { ClientRuntime.this.publish(); }
        public void onClient(Runnable action) { ClientRuntime.this.onClient(action); }
        public SkinVariant preferredSkinVariant() { return ClientRuntime.this.preferredSkinVariant(); }
        public UiMessage fileImportFailure(Throwable failure) { return ClientRuntime.fileImportFailure(failure); }
        public NormalizedSkin readPng(Path path) { return ClientRuntime.this.readPng(path); }
        public Throwable unwrap(Throwable failure) { return ClientRuntime.unwrap(failure); }
        public ScreenOperationTicket beginScreenOperation() { return ClientRuntime.this.beginScreenOperation(); }
        public ScreenOperationTicket captureScreenOperation() { return new ScreenOperationTicket(state.generation); }
        public void finishScreenOperation(ScreenOperationTicket ticket) { if (ClientRuntime.this.current(ticket.generation())) state.busy = false; }
        public void showFeedback(UiMessage message) { state.status = message; }
        public void editorTabSelected(EditorTab tab) { state.uiPreferences = (state.uiPreferences == null ? AccountUiPreferences.defaults(state.account.accountId()) : state.uiPreferences).withSelectedEditorTab(tab); }
        public void capeDisclosureChanged(Set<String> collapsed) { state.uiPreferences = state.uiPreferences.withCollapsedCapeCollections(collapsed); }
        public void editorPreviewModeChanged(PreviewRenderer.CapeMode mode) { acceptCapePreviewMode(mode); }
        public void editorSaved(EditorFlow.SaveCompletion completion) { ClientRuntime.this.editorSaved(completion); }
        public void capeRenamed(AccountState account) { state.account = account; }
        public void capeDeleted(LibraryEditorPort.CapeDeletion result) {
            previewAssets.invalidateProviderPosters();
            state.account = result.account();
            acceptProviderChange(result.appearance());
        }
        public void capeCatalogLoaded(CatalogRead.CapeEditorData data) {
            state.account = data.account();
            installWarmedCapePreviews(data.account().accountId(), true);
            if (!operations.capeCatalogCapacityIncomplete()) cancelCapeCatalogCapacityNotice();
        }
        public void capeImported(CapeImportResult result) { ClientRuntime.this.capeImported(result); }
        public SkinFeatureEvidence cachedAssetEvidence(UUID assetId) { return state.assetEvidence.get(assetId); }
        public boolean acceptAssetEvidence(UUID assetId, SkinFeatureEvidence evidence) { return !evidence.equals(state.assetEvidence.put(assetId, evidence)); }
    });
    private final CatalogImportFlow catalogImportFlow = new CatalogImportFlow(new CatalogImportFlow.Context() {
        public CompletableFuture<com.naocraftlab.skins.client.CpmModelPublication.Result> publishCpmModel(
                com.naocraftlab.skins.client.CpmModelPublication.Request request, boolean consent) {
            return ClientRuntime.this.publishCpmModel(request, consent);
        }

        public LibraryEditorPort.EditorSaveScope captureEditorSaveScope(CatalogImportFlow.ImportScope scope) { return ClientRuntime.this.captureEditorSaveScope(scope); }
        public CatalogImportFlow.ImportScope captureImportScope() { return ClientRuntime.this.captureImportScope(); }
        public boolean currentImportScope(CatalogImportFlow.ImportScope scope) { return ClientRuntime.this.currentImportScope(scope); }
        public boolean currentPublicationScope(CatalogImportFlow.ImportScope scope) { return ClientRuntime.this.currentPublicationScope(scope); }
        public boolean cpmPresent() { return skinExtensionEnvironment.cpmPresent(); }
        public Optional<com.naocraftlab.skins.client.CpmModelFileConversion> modelFileConversion() {
            return skinExtensionEnvironmentSource.modelFileConversion();
        }
        public void acceptDraft(EditorDraftTransfer transfer) { editorFlow.acceptDraft(transfer); galleryFlow.acceptDraftSelection(transfer.selectedPresetId()); }
        public boolean busy() { return state.busy; }
        public UiMessage status() { return state.status; }
        public AccountUiPreferences uiPreferences() { return state.uiPreferences; }
        public AccountState account() { return state.account; }
        public UiPreferencesPort uiPreferencesPort() { return operations; }
        public CatalogMaterialization catalogMaterialization() { return operations; }
        public ImportOperations importOperations() { return operations; }
        public LibraryEditorPort libraryEditorPort() { return operations; }
        public Executor worker() { return worker; }
        public boolean disposed() { return disposed; }
        public String pendingPresetName() { return editorFlow.pendingPresetName(); }
        public TextResolver textResolver() { return textResolver; }
        public PresetEditorModel editor() { return editorFlow.editor(); }
        public int viewportHeight() { return viewportHeight; }
        public PreviewRenderer.CapeMode preferredCapeMode() { return preferredCapeMode; }
        public FilePicker filePicker() { return filePicker; }
        public int viewportWidth() { return viewportWidth; }
        public PreviewAssets previewAssets() { return previewAssets; }
        public ViewChromeMetrics viewChromeMetrics() { return viewChromeMetrics; }
        public ClientSnapshot snapshot() { return snapshot; }
        public boolean addSourceRoot() { return ClientRuntime.this.addSourceRoot(); }
        public void closeScreenOnClient() { ClientRuntime.this.closeScreenOnClient(); }
        public ViewSpec withRuntimeFocus(ViewSpec view) { return ClientRuntime.this.withRuntimeFocus(view); }
        public void requestRuntimeFocus(String screenId, String widgetId) { ClientRuntime.this.requestRuntimeFocus(screenId, widgetId); }
        public void clearRuntimeFocus(String screenId) { ClientRuntime.this.clearRuntimeFocus(screenId); }
        public void diagnose(DiagnosticEvent event, Throwable failure) { ClientRuntime.this.diagnose(event, failure); }
        public void retainKeyboardFocus(
            InteractionOrigin origin, String screenId, String widgetId) { ClientRuntime.this.retainKeyboardFocus(origin, screenId, widgetId); }
        public void openExternalImport(ExternalImportModel.Category category) { ClientRuntime.this.openExternalImport(category); }
        public void persistUiPreference(ThrowingSupplier<Void> operation) { ClientRuntime.this.persistUiPreference(operation); }
        public Optional<com.naocraftlab.skins.core.model.RemoteProfile> editorProfile() { return ClientRuntime.this.editorProfile(); }
        public List<com.naocraftlab.skins.core.model.OwnedCapeEntry> editorOwnedCapes() { return ClientRuntime.this.editorOwnedCapes(); }
        public PresetEditorModel createEditor(UUID presetId) { return ClientRuntime.this.createEditor(presetId); }
        public PresetEditorModel applyPendingPresetName(PresetEditorModel editor) { return ClientRuntime.this.applyPendingPresetName(editor); }
        public void rememberPreferredSkinVariant(SkinVariant variant) { ClientRuntime.this.rememberPreferredSkinVariant(variant); }
        public <T> void submit(
            UiMessage progress, ThrowingSupplier<T> operation, Consumer<T> completion) { ClientRuntime.this.submit(progress, operation, completion); }
        public <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion) { ClientRuntime.this.submit(progress, operation, completion, failureCompletion); }
        public <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion,
            Function<T, Optional<PresetApplicationOutcome>> completedOutcome) { ClientRuntime.this.submit(progress, operation, completion, failureCompletion, completedOutcome); }
        public boolean current(ScreenOperationTicket ticket) { return ClientRuntime.this.current(ticket.generation()); }
        public void publish() { ClientRuntime.this.publish(); }
        public void onClient(Runnable action) { ClientRuntime.this.onClient(action); }
        public UiMessage fileImportFailure(Throwable failure) { return ClientRuntime.fileImportFailure(failure); }
        public NormalizedSkin readPng(Path path) { return ClientRuntime.this.readPng(path); }
        public String publicImportFailureKey(Throwable failure, boolean player) { return ClientRuntime.publicImportFailureKey(failure, player); }
        public Throwable unwrap(Throwable failure) { return ClientRuntime.unwrap(failure); }
        public Optional<PersonalCatalogAction> personalCatalogAction(
            String widgetId, String prefix) { return ClientRuntime.personalCatalogAction(widgetId, prefix); }
        public ScreenOperationTicket beginScreenOperation() { return ClientRuntime.this.beginScreenOperation(); }
        public ScreenOperationTicket captureScreenOperation() { return new ScreenOperationTicket(state.generation); }
        public void finishScreenOperation(ScreenOperationTicket ticket) { if (ClientRuntime.this.current(ticket.generation())) state.busy = false; }
        public void cancelScreenOperation() { state.generation++; state.busy = false; }
        public void showFeedback(UiMessage message) { state.status = message; }
        public void addSourceTabSelected(AddSourceTab tab) { state.uiPreferences = state.uiPreferences.withSelectedAddSourceTab(tab); }
        public void catalogCollectionDisclosureChanged(String id, boolean collapsed) { state.uiPreferences = state.uiPreferences.withCollectionCollapsed(id, collapsed); }
        public void catalogDisclosureChanged(Set<String> collapsed) { if (state.uiPreferences != null && collapsed != null) state.uiPreferences = state.uiPreferences.withCollapsedCollectionIds(collapsed); }
        public void externalImportCompleted(ImportOperations.ExternalImportResult result) { state.account = result.account(); galleryFlow.acceptExternalImport(); previewAssets.invalidateCatalogPreviews(); }
        public void submitPersonalSkinRename(String hash, String name, Consumer<Optional<String>> completion) {
            ClientRuntime.this.submitPersonalSkinRename(hash, name, completion);
        }
        public void personalSkinDeleted(AccountState account) { state.account = account; }
    });
    private final ProviderRefreshUseCases providerRefresh;
    private volatile PendingProviderRefresh pendingProviderRefresh;
    private volatile ProviderRefreshToken providerRefreshTicket;
    private long providerRefreshSerial;
    private boolean providerRefreshInitialPending;
    private boolean publishedProviderRefreshPending;
    private GameSessionTokenSource.SessionIdentity providerRefreshIdentity;
    private java.util.Set<BuiltinProvider> providerPublicationSources;
    private boolean providerCandidateCheckpoint;

    private final ProviderFlow providerFlow = new ProviderFlow(new ProviderFlow.Context() {
        public AccountState account() { return state.account; }
        public ClientSnapshot.Lifecycle lifecycle() { return state.lifecycle; }
        public boolean providersOpen() { return state.providersOpen; }
        public PreviewRenderer.DisplayKind currentDisplayKind() { return ClientRuntime.this.currentDisplayKind(); }
        public boolean providerScreenVisible() { return !destinationLoading()
                && (state.providersOpen || !state.providers.galleryAvailable()); }
        public AppearanceProviders providers() { return state.providers; }
        public PresetEditorModel editor() { return editorFlow.editor(); }
        public AccountUiPreferences uiPreferences() { return state.uiPreferences; }
        public UiPreferencesPort uiPreferencesPort() { return operations; }
        public ProviderOperations providerOperations() { return operations; }
        public ProviderRefreshUseCases providerRefresh() { return providerRefresh; }
        public boolean initialProviderRefreshPending() { return providerRefreshInitialPending; }
        public void submitProviderRefresh(UiMessage progress, java.util.function.Supplier<CompletableFuture<ProviderRefreshResult>> operation) {
            ClientRuntime.this.submitProviderRefresh(progress, operation);
        }
        public ClientSessionView clientSessionView() { return operations; }
        public int viewportWidth() { return viewportWidth; }
        public int viewportHeight() { return viewportHeight; }
        public PreviewRenderer.CapeMode preferredCapeMode() { return preferredCapeMode; }
        public ScreenDestination rootDestination() { return state.rootDestination; }
        public boolean busy() { return state.busy; }
        public CapeObservationPort capeObservations() { return capeObservations; }
        public boolean disposed() { return disposed; }
        public long intentRevision() { return state.intentRevision; }
        public Executor worker() { return worker; }
        public Optional<ServerAppearanceReadiness> serverAppearanceReadiness() { return serverAppearanceReadiness; }
        public Optional<OuterLayerVisibilityController> outerLayerVisibilityController() { return outerLayerVisibilityController; }
        public ClientSnapshot snapshot() { return snapshot; }
        public TextResolver textResolver() { return textResolver; }
        public void closeScreenOnClient() { ClientRuntime.this.closeScreenOnClient(); }
        public ViewSpec withRuntimeFocus(ViewSpec view) { return ClientRuntime.this.withRuntimeFocus(view); }
        public void requestRuntimeFocus(String screenId, String widgetId) { ClientRuntime.this.requestRuntimeFocus(screenId, widgetId); }
        public void diagnose(DiagnosticEvent event, Throwable failure) { ClientRuntime.this.diagnose(event, failure); }
        public boolean currentSessionOwns(ClientOperations.InitialData data) { return ClientRuntime.this.currentSessionOwns(data); }
        public void persistUiPreference(ThrowingSupplier<Void> operation) { ClientRuntime.this.persistUiPreference(operation); }
        public void reconcileAfterLocalRebind(
            CompletableFuture<AppearanceRefresh.Result> localRebind,
            Trigger trigger) { ClientRuntime.this.reconcileAfterLocalRebind(localRebind, trigger); }
        public boolean currentSessionOwns(ClientOperations.DurableAppearance appearance) { return ClientRuntime.this.currentSessionOwns(appearance); }
        public void reconcileAfterLocalRebind(
            CompletableFuture<AppearanceRefresh.Result> localRebind,
            ClientOperations.ReconciliationKey key,
            Trigger trigger) { ClientRuntime.this.reconcileAfterLocalRebind(localRebind, key, trigger); }
        public <T> void submit(
            UiMessage progress, ThrowingSupplier<T> operation, Consumer<T> completion) { ClientRuntime.this.submit(progress, operation, completion); }
        public <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion) { ClientRuntime.this.submit(progress, operation, completion, failureCompletion); }
        public <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion,
            Function<T, Optional<PresetApplicationOutcome>> completedOutcome) { ClientRuntime.this.submit(progress, operation, completion, failureCompletion, completedOutcome); }
        public void publish() { ClientRuntime.this.publish(); }
        public void onClient(Runnable action) { ClientRuntime.this.onClient(action); }
        public SkinVariant currentPlayerVariant() { return ClientRuntime.this.currentPlayerVariant(); }
        public UiMessage operationFailure(Throwable failure) { return ClientRuntime.operationFailure(failure); }
        public void showFeedback(UiMessage message) { state.status = message; }
        public void providersTabSelected(AppearanceProviders.Component tab) { state.uiPreferences = state.uiPreferences.withSelectedProvidersTab(tab); sessionActivityBaselineGeneration = -1; }
        public void providerPreviewModeChanged(PreviewRenderer.CapeMode mode) { acceptCapePreviewMode(mode); }
        public void showProviders() { if (!state.providersOpen) galleryFlow.discardDraft(); state.providersOpen = true; }
        public void returnToGallery() { state.providersOpen = false; galleryFlow.prepareDraft(); }
        public void editProvider(ProviderFlow.EditRequest request) { ClientRuntime.this.editProvider(request); }
        public void acceptProviderSnapshot(ClientOperations.DurableAppearance appearance) { ClientRuntime.this.acceptProviderSnapshot(appearance); }
        public CompletableFuture<AppearanceRefresh.Result> acceptProviderChange(ClientOperations.DurableAppearance appearance) { return ClientRuntime.this.acceptProviderChange(appearance); }
    });

    private final ClientOperations operations;
    private final CapeObservationPort capeObservations;
    private final DiagnosticSink diagnostics;

    private final ClientExecutor clientExecutor;
    private final FilePicker filePicker;
    private final Executor worker;
    private final ExecutorService ownedWorker;
    private final ExecutorService ownedReconciliationWorker;
    private final Executor sessionWorker;
    private final ExecutorService ownedSessionWorker;

    private SelfCapeInputs publishedSelfCapeInputs;
    private final TextResolver textResolver;
    private final Optional<CurrentPlayerAppearanceSource> currentAppearanceSource;
    private final Optional<? extends AppearanceRefresh> appearanceRefresh;
    private final Optional<OuterLayerVisibilityController> outerLayerVisibilityController;
    private final Optional<ServerAppearanceReadiness> serverAppearanceReadiness;

    private final CopyOnWriteArrayList<Consumer<ClientSnapshot>> listeners = new CopyOnWriteArrayList<>();
    private final PreviewAssets previewAssets;
    private final AccountReconciliation reconciliation;
    private final State state = new State();
    private Supplier<ClientConfiguration> configurationSource = ClientConfiguration::defaults;
    private SkinExtensionEnvironmentSource skinExtensionEnvironmentSource =
            SkinExtensionEnvironmentSource.unknown();
    private SkinExtensionEnvironmentSource.Subscription environmentSubscription = () -> {};
    private SkinExtensionEnvironment skinExtensionEnvironment =
            SkinExtensionEnvironment.unknown(0);
    private boolean skinExtensionEnvironmentInitialized;
    private long sessionRetryTicket = -1L;
    private long sessionActivitySequence;
    private long sessionActivityTicket = -1L;
    private long sessionActivityBaselineGeneration = -1L;
    private UUID sessionActivityAccountId;
    private boolean sessionRetryFeedbackRendered;
    private int sessionRetryFeedbackTicksRemaining;
    private SessionRetrySettlement pendingSessionRetrySettlement;
    private boolean rateLimitRecoveryArmed;
    private boolean rateLimitRecoveryExplicit;
    private UUID rateLimitRecoveryAccountId;
    private volatile DoneRecovery doneRecovery;
    private boolean doneCooldownSuppressed;
    private Duration rateLimitTotal;

    private volatile ClientSnapshot snapshot = ClientSnapshot.initial();
    private volatile boolean disposed;

    private boolean startupWarmupStarted;
    private int viewportWidth = 320;
    private int viewportHeight = 240;
    private ViewChromeMetrics viewChromeMetrics = ViewChromeMetrics.STANDARD;

    private long runtimeFocusToken;
    private String runtimeFocusScreenId;
    private String runtimeFocusWidgetId;
    private int runtimeFocusTabOrder = -1;
    private String acknowledgedGalleryCapeFocus;
    private String galleryCapeFocusScope;

    private PreviewRenderer.CapeMode preferredCapeMode = PreviewRenderer.CapeMode.CAPE;
    private UUID preferredCapeAccount;
    private boolean explicitCapeChoice;
    private long capeChoiceSequence;
    private boolean capeCatalogWarmupRunning;
    private boolean capeCatalogReloadPending;
    private CatalogRead.CapacityWatch capeCatalogCapacityNotice;

    public ClientRuntime(
            RuntimeServices services,
            ClientOperations operations,
            ClientExecutor clientExecutor,
            FilePicker filePicker,
            Executor worker,
            TextResolver textResolver,
            Optional<? extends AppearanceRefresh> appearanceRefresh,
            DiagnosticSink diagnostics) {
        this(
                services,
                operations,
                clientExecutor,
                filePicker,
                worker,
                null,
                worker,
                null,
                worker,
                null,
                textResolver,
                Optional.empty(),
                appearanceRefresh,
                Optional.empty(),
                Optional.empty(),
                diagnostics);
    }

    public ClientRuntime(
            RuntimeServices services,
            ClientOperations operations,
            ClientExecutor clientExecutor,
            FilePicker filePicker,
            Executor worker,
            TextResolver textResolver,
            Optional<? extends AppearanceRefresh> appearanceRefresh,
            Optional<ServerAppearanceRefreshNotifier> serverAppearanceRefreshNotifier,
            DiagnosticSink diagnostics) {
        this(
                services,
                operations,
                clientExecutor,
                filePicker,
                worker,
                null,
                worker,
                null,
                worker,
                null,
                textResolver,
                Optional.empty(),
                appearanceRefresh,
                Optional.empty(),
                serverAppearanceRefreshNotifier,
                diagnostics);
    }

    ClientRuntime(
            RuntimeServices services,
            ClientOperations operations,
            ClientExecutor clientExecutor,
            FilePicker filePicker,
            Executor worker,
            Executor reconciliationWorker,
            TextResolver textResolver,
            Optional<? extends AppearanceRefresh> appearanceRefresh,
            Optional<ServerAppearanceRefreshNotifier> serverAppearanceRefreshNotifier,
            DiagnosticSink diagnostics) {
        this(
                services,
                operations,
                clientExecutor,
                filePicker,
                worker,
                null,
                reconciliationWorker,
                null,
                reconciliationWorker,
                null,
                textResolver,
                Optional.empty(),
                appearanceRefresh,
                Optional.empty(),
                serverAppearanceRefreshNotifier,
                diagnostics);
    }

    ClientRuntime(
            RuntimeServices services,
            ClientOperations operations,
            ClientExecutor clientExecutor,
            FilePicker filePicker,
            Executor worker,
            Executor reconciliationWorker,
            Executor sessionWorker,
            TextResolver textResolver,
            Optional<? extends AppearanceRefresh> appearanceRefresh,
            Optional<ServerAppearanceRefreshNotifier> serverAppearanceRefreshNotifier,
            DiagnosticSink diagnostics) {
        this(
                services,
                operations,
                clientExecutor,
                filePicker,
                worker,
                null,
                reconciliationWorker,
                null,
                sessionWorker,
                null,
                textResolver,
                Optional.empty(),
                appearanceRefresh,
                Optional.empty(),
                serverAppearanceRefreshNotifier,
                diagnostics);
    }

    ClientRuntime(
            RuntimeServices services,
            ClientOperations operations,
            ClientExecutor clientExecutor,
            FilePicker filePicker,
            Executor worker,
            TextResolver textResolver,
            Optional<? extends AppearanceRefresh> appearanceRefresh,
            Optional<OuterLayerVisibilityController> outerLayerVisibilityController,
            Optional<ServerAppearanceRefreshNotifier> serverAppearanceRefreshNotifier,
            DiagnosticSink diagnostics) {
        this(services, operations, clientExecutor, filePicker, worker, textResolver, Optional.empty(),
                appearanceRefresh, outerLayerVisibilityController, serverAppearanceRefreshNotifier,
                diagnostics);
    }

    ClientRuntime(
            RuntimeServices services,
            ClientOperations operations,
            ClientExecutor clientExecutor,
            FilePicker filePicker,
            Executor worker,
            TextResolver textResolver,
            Optional<CurrentPlayerAppearanceSource> currentAppearanceSource,
            Optional<? extends AppearanceRefresh> appearanceRefresh,
            Optional<OuterLayerVisibilityController> outerLayerVisibilityController,
            Optional<ServerAppearanceRefreshNotifier> serverAppearanceRefreshNotifier,
            DiagnosticSink diagnostics) {
        this(
                services,
                operations,
                clientExecutor,
                filePicker,
                worker,
                null,
                worker,
                null,
                worker,
                null,
                textResolver,
                currentAppearanceSource,
                appearanceRefresh,
                outerLayerVisibilityController,
                serverAppearanceRefreshNotifier,
                diagnostics);
    }

    public ClientRuntime(
            RuntimeServices services,
            ClientOperations operations,
            ClientExecutor clientExecutor,
            FilePicker filePicker,
            Executor worker,
            ExecutorService ownedWorker,
            Executor reconciliationWorker,
            ExecutorService ownedReconciliationWorker,
            Executor sessionWorker,
            ExecutorService ownedSessionWorker,
            TextResolver textResolver,
            Optional<CurrentPlayerAppearanceSource> currentAppearanceSource,
            Optional<? extends AppearanceRefresh> appearanceRefresh,
            Optional<OuterLayerVisibilityController> outerLayerVisibilityController,
            Optional<ServerAppearanceRefreshNotifier> serverAppearanceRefreshNotifier,
            DiagnosticSink diagnostics) {
        this.operations = Objects.requireNonNull(operations, "operations");
        this.capeObservations = operations;
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.clientExecutor = Objects.requireNonNull(clientExecutor, "clientExecutor");
        this.filePicker = Objects.requireNonNull(filePicker, "filePicker");
        this.worker = Objects.requireNonNull(worker, "worker");
        this.previewAssets = services.previewAssets(clientExecutor, worker, diagnostics);
        this.ownedWorker = ownedWorker;
        this.ownedReconciliationWorker = ownedReconciliationWorker;
        this.reconciliation = services.reconciliation(operations, reconciliationWorker,
                this::onClient, this::acceptAppearanceReconciliation,
                this::finishAppearanceReconciliation, this::diagnose);
        this.sessionWorker = Objects.requireNonNull(sessionWorker, "sessionWorker");
        this.ownedSessionWorker = ownedSessionWorker;
        this.textResolver = Objects.requireNonNull(textResolver, "textResolver");
        this.currentAppearanceSource = Objects.requireNonNull(
                currentAppearanceSource, "currentAppearanceSource");
        this.appearanceRefresh = Objects.requireNonNull(appearanceRefresh, "appearanceRefresh");
        this.outerLayerVisibilityController = Objects.requireNonNull(
                outerLayerVisibilityController, "outerLayerVisibilityController");
        this.serverAppearanceReadiness = Objects.requireNonNull(
                        serverAppearanceRefreshNotifier, "serverAppearanceRefreshNotifier")
                .map(services::readiness);
        this.providerRefresh = Objects.requireNonNull(services.providerRefresh(operations, worker, this::onClient, () -> state.providers, serverAppearanceReadiness), "providerRefresh");
        capeObservations.onCapeObservation(observation -> onClient(() -> {
            switch (observation.provider()) {
                case OPTIFINE -> acceptOptiFineObservation(observation);
                case SKINMC -> acceptSkinMcObservation(observation);
                case MINECRAFTCAPES -> acceptMinecraftCapesObservation(observation);
                case SNEAKY -> acceptSneakyObservation(observation);
                default -> throw new IllegalArgumentException("Not a read-only cape provider");
            }
        }));
    }

    private void acceptOptiFineObservation(CapeObservationPort.Observation observation) {
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED || state.account == null
                || !state.account.accountId().equals(observation.accountId())
                || !state.providers.cape().enabled(BuiltinProvider.OPTIFINE)
                || state.providers.cape().configurationRevision() != observation.capeConfigurationRevision()) return;
        try {
            var current = operations.sessionIdentity();
            if (!current.profileId().equals(observation.accountId())
                    || !current.profileName().equals(observation.canonicalName())) return;
        } catch (RuntimeException unavailable) {
            return;
        }
        state.providers = new AppearanceProviders(state.providers.skin(),
                state.providers.cape().observeOptifine(observation.cape()));
        publish();
    }

    private void acceptSkinMcObservation(CapeObservationPort.Observation observation) {
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED || state.account == null
                || !state.account.accountId().equals(observation.accountId())
                || !state.providers.cape().enabled(BuiltinProvider.SKINMC)
                || state.providers.cape().configurationRevision() != observation.capeConfigurationRevision()) return;
        try {
            var current = operations.sessionIdentity();
            if (!current.profileId().equals(observation.accountId())
                    || !current.profileName().equals(observation.canonicalName())) return;
        } catch (RuntimeException unavailable) {
            return;
        }
        state.providers = new AppearanceProviders(state.providers.skin(),
                state.providers.cape().observeSkinmc(observation.cape()));
        publish();
    }

    private void acceptMinecraftCapesObservation(CapeObservationPort.Observation observation) {
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED || state.account == null
                || !state.account.accountId().equals(observation.accountId())
                || !state.providers.cape().enabled(BuiltinProvider.MINECRAFTCAPES)
                || state.providers.cape().configurationRevision() != observation.capeConfigurationRevision()) return;
        try {
            var current = operations.sessionIdentity();
            if (!current.profileId().equals(observation.accountId())
                    || !current.profileName().equals(observation.canonicalName())) return;
        } catch (RuntimeException unavailable) {
            return;
        }
        state.providers = new AppearanceProviders(state.providers.skin(),
                state.providers.cape().observeMinecraftcapes(observation.cape()));
        publish();
    }

    private void acceptSneakyObservation(CapeObservationPort.Observation observation) {
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED || state.account == null
                || !state.account.accountId().equals(observation.accountId())
                || !state.providers.cape().enabled(BuiltinProvider.SNEAKY)
                || state.providers.cape().configurationRevision() != observation.capeConfigurationRevision()
                || !Objects.equals(state.providers.skin().resolve()
                        .map(resolved -> resolved.value().sha256()).orElse(null), observation.skinSha256())) return;
        try {
            var current = operations.sessionIdentity();
            if (!current.profileId().equals(observation.accountId())
                    || !current.profileName().equals(observation.canonicalName())) return;
        } catch (RuntimeException unavailable) {
            return;
        }
        state.providers = new AppearanceProviders(state.providers.skin(),
                state.providers.cape().withSneakyObservation(observation.observation()));
        publish();
    }

    public ClientRuntime useOptiFineAccountLink(OptiFineAccountLinkUseCases link) {
        providerFlow.useOptiFineAccountLink(link);
        return this;
    }

    public Optional<URI> consumeReadyOptiFineAccountLink() {
        return providerFlow.consumeReadyOptiFineAccountLink();
    }

    public Optional<URI> currentOptiFineAccountLink() {
        return providerFlow.currentOptiFineAccountLink();
    }

    public void finishOptiFineAccountLink() {
        providerFlow.finishOptiFineAccountLink();
    }

    public Optional<URI> consumeReadySkinMcAccountLink() {
        return providerFlow.consumeReadySkinMcAccountLink();
    }

    public Optional<URI> currentSkinMcAccountLink() {
        return providerFlow.currentSkinMcAccountLink();
    }

    public void finishSkinMcAccountLink() {
        providerFlow.finishSkinMcAccountLink();
    }

    public Optional<URI> consumeReadyFixedAccountLink(BuiltinProvider provider) {
        return providerFlow.consumeReadyFixedAccountLink(provider);
    }

    public Optional<URI> currentFixedAccountLink(BuiltinProvider provider) {
        return providerFlow.currentFixedAccountLink(provider);
    }

    public void finishFixedAccountLink(BuiltinProvider provider) {
        providerFlow.finishFixedAccountLink(provider);
    }

    public Optional<URI> consumeReadySneakyEditorLink() {
        return providerFlow.consumeReadySneakyEditorLink();
    }

    public Optional<URI> currentSneakyEditorLink() {
        return providerFlow.currentSneakyEditorLink();
    }

    public void finishSneakyEditorLink() {
        providerFlow.finishSneakyEditorLink();
    }

    public void expireOptiFineAccountLink() {
        providerFlow.expireOptiFineAccountLink();
    }

    private void cancelOptiFineAccountLink() {
        providerFlow.cancelOptiFineAccountLink();
    }

    private void cancelSkinMcAccountLink() {
        providerFlow.cancelFixedAccountLink();
    }

    private void cancelSneakyEditorLink() {
        providerFlow.cancelSneakyEditorLink();
    }

    private boolean liveSneakyEditorLinkView() {
        return providerFlow.liveSneakyEditorLinkView();
    }

    private boolean liveSkinMcLinkView() {
        return providerFlow.liveFixedAccountLinkView(BuiltinProvider.SKINMC)
                || providerFlow.liveFixedAccountLinkView(BuiltinProvider.MINECRAFTCAPES);
    }

    private boolean liveOptiFineLinkView() {
        return providerFlow.liveOptiFineLinkView();
    }

    private NumericFitOperation numericFitOperation;

    public void observePreviewModelFitDemand(ViewSpec.Preview preview, PreviewRenderer<?> renderer) {
        if (!clientExecutor.isClientThread()) throw new IllegalStateException("numeric demand requires client executor");
        observeImportIdentity();
        if (importIdentity == null || !numericPreviewCurrent(preview)) return;
        if (numericFitOperation != null && numericFitOperation.foreground
                && numericFitOperation.demand.equals(numericFitDemand(preview))) return;
        var previous = numericFitOperation;
        var operation = new NumericFitOperation(preview, previewBodySource(preview), null, true);
        operation.awaitingTexture = true;
        numericFitOperation = operation;
        if (previous != null) previous.retire();
        if (!renderer.modelFitApplicable())
            finishNumericFit(operation, new NumericFitResult(NumericFitStatus.UNAVAILABLE, null));
    }

    public CompletableFuture<NumericFitResult> preparePreviewModelFit(ViewSpec.Preview preview,
            PreviewRenderer<?> renderer, PreviewRenderer.PreviewAppearance appearance) {
        if (!clientExecutor.isClientThread()) throw new IllegalStateException("numeric preparation requires client executor");
        observeImportIdentity();
        if (importIdentity == null || !numericPreviewCurrent(preview))
            return CompletableFuture.completedFuture(new NumericFitResult(NumericFitStatus.UNAVAILABLE, null));
        String source = previewBodySource(preview);
        if (numericFitOperation != null && numericFitOperation.foreground
                && numericFitOperation.demand.equals(numericFitDemand(preview))
                && (numericFitOperation.demandClosed
                    || !numericFitOperation.scopeCurrent()
                    || !numericFitOperation.awaitingTexture && numericFitOperation.source.equals(source))) {
            var operation = numericFitOperation;
            var settled = operation.result.getNow(null);
            if (operation.active.get() && operation.scopeCurrent() && settled != null && settled.value() != null) {
                if (!source.equals(operation.boundSource) || !operation.boundAttempted
                        || operation.boundPreparation != null && !operation.boundPreparation.ownerCurrent()) {
                    long binding = ++operation.bindingGeneration;
                    operation.boundSource = source;
                    operation.boundPreparation = null;
                    operation.boundAttempted = true;
                    operation.bindingPending = true;
                    var rebound = renderer.prepareModelFit(source, appearance);
                    if (operation.bindingGeneration == binding && numericFitOperation == operation && operation.active.get() && operation.scopeCurrent()
                            && operation.demand.equals(numericFitDemand(preview)) && numericPreviewCurrent(preview)
                            && source.equals(previewBodySource(preview))) {
                        operation.boundSource = source;
                        operation.boundPreparation = rebound.orElse(null);
                        operation.bindingPending = false;
                        var value = settled.value();
                        rebound.ifPresent(prepared -> prepared.complete(new PreviewRenderer.ModelFitMeasurement(
                                value.referenceHeight(), value.referenceCenterX(), value.referenceCenterY(), value.referenceCenterZ(), value.fit())));
                        if (rebound.isEmpty()) renderer.suppressModelFit(source);
                    } else rebound.filter(prepared -> prepared != operation.boundPreparation).ifPresent(PreviewRenderer.ModelFitPreparation::close);
                } else if (!operation.bindingPending && (operation.boundPreparation == null || !operation.boundPreparation.current())) renderer.suppressModelFit(source);
            } else if (!operation.active.get() || !operation.scopeCurrent() || !operation.source.equals(source)
                    || settled != null && settled.value() == null)
                renderer.suppressModelFit(source);
            return operation.result;
        }
        var preparation = renderer.prepareModelFit(source, appearance);
        if (!numericPreviewCurrent(preview) || !source.equals(previewBodySource(preview))) {
            preparation.ifPresent(PreviewRenderer.ModelFitPreparation::close);
            return CompletableFuture.completedFuture(new NumericFitResult(NumericFitStatus.RETIRED, null));
        }
        if (preparation.isPresent()) {
            var value = preparation.orElseThrow();
            return preparePreviewModelFit(preview, () -> value.measure().thenApply(measured -> measured == null ? null
                    : new PreviewModelFitStore.Value(measured.referenceHeight(), measured.referenceCenterX(), measured.referenceCenterY(), measured.referenceCenterZ(), measured.fit())), value, true);
        }
        var previous = numericFitOperation;
        var operation = new NumericFitOperation(preview, source, null, true);
        numericFitOperation = operation;
        if (previous != null) previous.retire();
        finishNumericFit(operation, new NumericFitResult(NumericFitStatus.UNAVAILABLE, null));
        if (numericFitOperation == operation && operation.demand.equals(numericFitDemand(preview)))
            renderer.suppressModelFit(source);
        return operation.result;
    }

    public CompletableFuture<NumericFitResult> preparePreviewModelFit(ViewSpec.Preview preview,
            PreviewRenderer.ModelFitPreparation preparation) {
        Objects.requireNonNull(preparation, "preparation");
        return preparePreviewModelFit(preview, () -> preparation.measure()
                .thenApply(value -> value == null ? null : new PreviewModelFitStore.Value(value.referenceHeight(), value.referenceCenterX(), value.referenceCenterY(), value.referenceCenterZ(), value.fit())), preparation, false);
    }

    public CompletableFuture<NumericFitResult> preparePreviewModelFit(ViewSpec.Preview preview,
            Supplier<CompletableFuture<PreviewModelFitStore.Value>> measurement) {
        return preparePreviewModelFit(preview, measurement, null, false);
    }

    private CompletableFuture<NumericFitResult> preparePreviewModelFit(ViewSpec.Preview preview,
            Supplier<CompletableFuture<PreviewModelFitStore.Value>> measurement,
            PreviewRenderer.ModelFitPreparation preparation, boolean foreground) {
        if (!clientExecutor.isClientThread()) throw new IllegalStateException("numeric preparation requires client executor");
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(measurement, "measurement");
        observeImportIdentity();
        if (importIdentity == null || !numericPreviewCurrent(preview)) {
            return CompletableFuture.completedFuture(new NumericFitResult(NumericFitStatus.UNAVAILABLE, null));
        }
        String source = previewBodySource(preview);
        if (numericFitOperation != null && !numericFitOperation.awaitingTexture && numericFitOperation.source.equals(source)
                && numericFitOperation.current()) return numericFitOperation.result;
        var previous = numericFitOperation;
        var operation = new NumericFitOperation(preview, source, preparation, foreground);
        numericFitOperation = operation;
        if (previous != null) previous.retire();
        if (!operation.current()) { retireNumericFit(operation); return operation.result; }
        loadSkinPreview(preview).whenComplete((bytes, failure) -> onClient(() -> {
            if (!numericFitCurrent(operation)) { retireNumericFit(operation); return; }
            if (failure != null || bytes == null || bytes.isEmpty()) {
                finishNumericFit(operation, new NumericFitResult(NumericFitStatus.UNAVAILABLE, null));
                return;
            }
            previewAssets.prepareModelFit(operation.identity.profileId(), preview.variant(), bytes.orElseThrow(),
                    operation::current, () -> {
                        if (!numericFitCurrent(operation)) return CompletableFuture.completedFuture(null);
                        return measurement.get();
                    }).whenComplete((result, preparationFailure) -> onClient(() -> finishNumericFit(operation,
                            preparationFailure == null ? result : new NumericFitResult(NumericFitStatus.UNAVAILABLE, null))));
        }));
        return operation.result;
    }


    private boolean numericPreviewCurrent(ViewSpec.Preview preview) {
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.NEW || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED
                || destinationLoading() || state.account == null || importIdentity == null
                || !state.account.accountId().equals(importIdentity.profileId())) return false;
        if (galleryMainOpen()) return galleryFlow.previewStillCurrent(preview);
        if (state.providersOpen || !state.providers.galleryAvailable()) {
            return preview.id().equals("editor.preview") && !providerFlow.providerAdding() && providerFlow.previewStillCurrent(preview);
        }
        return preview.id().equals("editor.preview") && editorFlow.editorPreviewStillCurrent(preview);
    }

    private boolean numericFitCurrent(NumericFitOperation operation) {
        observeImportIdentity();
        return operation == numericFitOperation && operation.current()
                && operation.source.equals(previewBodySource(operation.preview)) && numericPreviewCurrent(operation.preview);
    }

    private void finishNumericFit(NumericFitOperation operation, NumericFitResult result) {
        if (!numericFitCurrent(operation)) { retireNumericFit(operation); return; }
        if (operation.result.isDone()) return;
        if (operation.preparation != null && result.value() != null) {
            var value = result.value();
            operation.preparation.complete(new PreviewRenderer.ModelFitMeasurement(value.referenceHeight(),
                    value.referenceCenterX(), value.referenceCenterY(), value.referenceCenterZ(), value.fit()));
            if (!numericFitCurrent(operation)) { retireNumericFit(operation); return; }
        }
        operation.demandClosed = true;
        operation.result.complete(result);
    }

    private void retireNumericFit(NumericFitOperation operation) {
        boolean retain = operation.foreground;
        if (!operation.scopeCurrent() || numericPreviewCurrent(operation.preview)
                && (operation.preparation == null || operation.preparation.ownerCurrent())) operation.demandClosed = true;
        if (numericFitOperation == operation && !retain) numericFitOperation = null;
        operation.retire();
    }

    private void reconcileNumericFit() {
        var operation = numericFitOperation;
        if (operation != null && operation.foreground && operation.active.get() && operation.scopeCurrent()
                && operation.result.isDone() && operation.result.getNow(null).value() != null
                && operation.demand.equals(numericFitDemand(operation.preview))) return;
        if (operation != null && !numericFitCurrent(operation)) retireNumericFit(operation);
    }

    private void retirePreviewScope() {
        retirePreviewScope(() -> {});
    }

    private void retirePreviewScope(Runnable retireSources) {
        var operation = numericFitOperation;
        if (operation == null || !operation.foreground) numericFitOperation = null;
        if (operation != null) {
            operation.demandClosed = true;
            operation.active.set(false);
        }
        var retiredBody = detachPreviewBody();
        retireBoth(() -> retireBoth(retireSources,
                () -> retireBoth(galleryFlow::clearBody, () -> { if (retiredBody != null) retiredBody.run(); })),
                () -> { if (operation != null) operation.retire(); });
    }

    private static void retireBoth(Runnable first, Runnable second) {
        Throwable failure = null;
        try { first.run(); }
        catch (RuntimeException | Error problem) { failure = problem; }
        try { second.run(); }
        catch (RuntimeException | Error problem) {
            if (failure == null) failure = problem;
            else if (failure != problem) failure.addSuppressed(problem);
        }
        if (failure instanceof RuntimeException problem) throw problem;
        if (failure instanceof Error problem) throw problem;
    }

    private NumericFitDemand numericFitDemand(ViewSpec.Preview preview) {
        boolean gallery = galleryMainOpen();
        return new NumericFitDemand(state.galleryScreenGeneration, galleryFlow.openingGeneration(),
                gallery ? galleryFlow.skinSelectionGeneration() : 0,
                gallery ? "gallery" : state.providersOpen || !state.providers.galleryAvailable() ? "providers" : "editor",
                gallery ? 0 : importEditLifetime, preview.imageRevision(), preview.skin(), preview.variant());
    }

    private record NumericFitDemand(long screen, long opening, long selection, String surface,
            long editorLifetime, String revision, SkinReference skin, SkinVariant variant) {}

    private final class NumericFitOperation {
        final ViewSpec.Preview preview;
        final String source;
        final NumericFitDemand demand;
        final GameSessionTokenSource.SessionIdentity identity = importIdentity;
        final long account = importAccountEpoch, world = importWorldEpoch, resource = importResourceEpoch;
        final java.util.concurrent.atomic.AtomicBoolean active = new java.util.concurrent.atomic.AtomicBoolean(true);
        final CompletableFuture<NumericFitResult> result = new CompletableFuture<>();
        final PreviewRenderer.ModelFitPreparation preparation;
        String boundSource;
        PreviewRenderer.ModelFitPreparation boundPreparation;
        boolean boundAttempted;
        long bindingGeneration;
        boolean bindingPending;
        final boolean foreground;
        boolean awaitingTexture;
        boolean demandClosed;
        boolean preparationClosed;

        NumericFitOperation(ViewSpec.Preview preview, String source, PreviewRenderer.ModelFitPreparation preparation, boolean foreground) {
            this.preview = preview; this.source = source; this.preparation = preparation; this.foreground = foreground;
            boundSource = source; boundPreparation = preparation;
            boundAttempted = preparation != null;
            demand = numericFitDemand(preview);
        }

        boolean scopeCurrent() {
            boolean current = !disposed && account == importAccountEpoch && world == importWorldEpoch
                    && resource == importResourceEpoch && identity.equals(importIdentity);
            try { current &= identity.equals(operations.sessionIdentity()); }
            catch (RuntimeException unavailable) { current = false; }
            return current;
        }

        boolean current() {
            if (!active.get()) return false;
            boolean current = scopeCurrent() && (preparation == null || preparation.current());
            if (!current) active.set(false);
            return current;
        }

        void retire() {
            active.set(false);
            var bound = boundPreparation;
            boundPreparation = null;
            var original = preparationClosed ? null : preparation;
            preparationClosed = true;
            retireBoth(() -> retireBoth(
                    () -> { if (bound != null && bound != preparation) bound.close(); },
                    () -> { if (original != null) original.close(); }),
                    () -> result.complete(new NumericFitResult(NumericFitStatus.RETIRED, null)));
        }
    }

    public ClientSnapshot snapshot() {
        return snapshot;
    }

    public ClientRuntime useConfigurationSource(Supplier<ClientConfiguration> source) {
        if (state.lifecycle != ClientSnapshot.Lifecycle.NEW) {
            throw new IllegalStateException("configuration source must be installed before initialization");
        }
        configurationSource = Objects.requireNonNull(source, "source");
        return this;
    }

    public ClientRuntime useSkinExtensionEnvironmentSource(
            SkinExtensionEnvironmentSource source) {
        if (state.lifecycle != ClientSnapshot.Lifecycle.NEW) {
            throw new IllegalStateException("environment source must be installed before initialization");
        }
        environmentSubscription.close();
        skinExtensionEnvironmentSource = Objects.requireNonNull(source, "source");
        environmentSubscription = source.subscribe(() -> onClient(() -> {
            if (!disposed && skinExtensionEnvironmentSource == source
                    && state.lifecycle != ClientSnapshot.Lifecycle.NEW
                    && refreshSkinExtensionEnvironment()) publish();
        }));
        return this;
    }

    public DiagnosticSink diagnostics() {
        return diagnostics;
    }

    public boolean closed() {
        return disposed;
    }

    public Subscription subscribe(Consumer<ClientSnapshot> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.add(listener);
        onClient(() -> listener.accept(snapshot));
        return () -> listeners.remove(listener);
    }

    public void initialize() {
        onClient(this::initializeOnClient);
    }

    public void verifyStorageAccess() {
        ensureNotDisposed();
        try {
            operations.verifyStorageAccess();
            state.providers = operations.loadProviders();
            publish();
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException(
                    "NCL Skins (nclskins) could not initialize its per-user state directory.",
                    failure);
        }
    }

    public void warmSession() {
        onClient(() -> {
            ensureNotDisposed();
            if (startupWarmupStarted) {
                return;
            }
            startupWarmupStarted = true;
            CompletableFuture.supplyAsync(() -> {
                        try {
                            operations.warmSession();
                            return operations.warmedOuterLayerVisibility();
                        } catch (Exception failure) {
                            diagnostics.report(
                                    DiagnosticEvent.CLIENT_SESSION_WARMUP_FAILED,
                                    () -> DiagnosticDetails.failure(failure));
                            throw new CompletionException(failure);
                        }
                    }, worker)
                    .whenComplete((visibility, failure) -> onClient(() -> {
                        if (!disposed && failure != null) {
                            startupWarmupStarted = false;
                        } else if (!disposed && visibility != null) {
                            Optional<ClientOperations.DurableAppearance> warmed =
                                    operations.warmedDurableAppearance();
                            if (warmed.filter(this::currentSessionOwns).isEmpty()
                                    && warmed.isPresent()) {
                                return;
                            }
                            warmed.ifPresent(this::acceptProviderSnapshot);
                            if (warmed.isPresent()) capeObservations.startOptiFineCapes();
                            visibility.ifPresent(this::applyDurableOuterLayerVisibility);
                            CompletableFuture<AppearanceRefresh.Result> localRebind =
                                    refreshLocalAppearance(warmed
                                            .flatMap(ClientOperations.DurableAppearance::localAppearance));
                            if (operations.warmedReconciliationRecommended() && warmed.isPresent()) {
                                reconcileAfterLocalRebind(
                                        localRebind,
                                        reconciliationKey(warmed.orElseThrow()),
                                        Trigger.PROCESS_START);
                            }
                        }
                    }));
        });
    }

    public void reopen() {
        reopen(ScreenDestination.GALLERY);
    }

    public void reopen(ScreenDestination destination) {
        Objects.requireNonNull(destination, "destination");
        onClient(() -> {
            ensureNotDisposed();
            if (state.lifecycle == ClientSnapshot.Lifecycle.CLOSED) {
                state.resetForReopen();
                if (state.readyData) centerGalleryOnActive();
            }
            if (state.lifecycle == ClientSnapshot.Lifecycle.NEW) {
                state.requestedDestination = destination;
            }
            initializeOnClient();
        });
    }

    private void resolveRequestedDestination() {
        ScreenDestination destination = state.requestedDestination;
        state.requestedDestination = null;
        if (destination == null || state.account == null) return;
        state.rootDestination = !state.providers.galleryAvailable()
                ? ScreenDestination.PROVIDERS : destination;
        switch (state.rootDestination) {
            case PROVIDERS -> state.providersOpen = true;
            case GALLERY -> { }
            case ACTIVE_EDITOR -> {
                if (state.activePresetId != null && state.account.presets().stream()
                        .anyMatch(preset -> preset.id().equals(state.activePresetId))) {
                    openEditor(state.activePresetId);
                } else {
                    state.rootDestination = ScreenDestination.SKIN_IMPORT;
                    openAddSource(AddSourceTab.FILE);
                }
            }
            case SKIN_CATALOG -> openAddSource(AddSourceTab.CATALOG);
            case SKIN_IMPORT -> openAddSource(AddSourceTab.FILE);
        }
    }

    private boolean destinationLoading() {
        return (state.requestedDestination != null && state.requestedDestination != ScreenDestination.GALLERY)
                || (state.busy && !state.providersOpen && editorFlow.editor() == null && catalogImportFlow.addSource() == null
                        && (state.rootDestination == ScreenDestination.ACTIVE_EDITOR || addSourceRoot()));
    }

    private boolean addSourceRoot() {
        return state.rootDestination == ScreenDestination.SKIN_CATALOG
                || state.rootDestination == ScreenDestination.SKIN_IMPORT;
    }

    private void selectProvidersTab(AppearanceProviders.Component tab) {
        providerFlow.selectProvidersTab(tab);
    }

    public void closeScreen() {
        onClient(this::closeScreenOnClient);
    }

    public void trackedCapePlayer(UUID profileId, String canonicalName) {
        capeObservations.trackedCapePlayer(profileId, canonicalName);
    }

    public void untrackedCapePlayer(UUID profileId) {
        capeObservations.untrackedCapePlayer(profileId);
    }

    public void capeWorldChanged() {
        onClient(() -> {
            if (disposed) return;
            capeObservations.capeWorldChanged();
            editorFlow.invalidateSneaky();
            publish();
        });
    }

    public void escapePressed() {
        onClient(() -> {
            if (destinationLoading()) {
                closeScreenOnClient();
                return;
            }
            if (disposed
                    || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED
                    || state.busy && catalogImportFlow.externalImport() == null
                    && !catalogImportFlow.canCancelPendingBase()) {
                return;
            }
            if (state.providersOpen || !state.providers.galleryAvailable()) {
                dispatchProviderWidget("providers.back");
                return;
            }
            if (state.galleryReturnsToProviders) {
                closeToProviders();
                return;
            }
            if (galleryFlow.pendingPresetDeleteId() != null) {
                cancelPresetDeletion(galleryFlow.pendingPresetDeleteId(), InteractionOrigin.PROGRAMMATIC);
                return;
            }
            if (catalogImportFlow.personalRenameHash() != null) {
                cancelPersonalSkinRename();
                return;
            }
            if (catalogImportFlow.addSource() != null
                    && catalogImportFlow.addSource().personalSkinDeletion().isPresent()) {
                cancelPersonalSkinDeletion(InteractionOrigin.PROGRAMMATIC);
                return;
            }
            if (catalogImportFlow.closePersonalCatalogMenu()) return;
            if (editorFlow.cancelCapeCardMode(InteractionOrigin.KEYBOARD)) return;
            if (editorFlow.editor() != null) {
                cancelEditor();
                return;
            }
            if (catalogImportFlow.externalImport() != null) {
                cancelExternalImport();
                return;
            }
            if (catalogImportFlow.addSource() != null) {
                cancelAddSource();
                return;
            }
            closeScreenOnClient();
        });
    }

    private void closeScreenOnClient() {
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED) {
            return;
        }
        cancelOptiFineAccountLink();
        cancelSkinMcAccountLink();
        cancelSneakyEditorLink();
        providerFlow.clearAccountLinkFeedback();
        state.lifecycle = ClientSnapshot.Lifecycle.CLOSED;
        long closingGeneration = ++state.generation;
        state.galleryScreenGeneration++;
        retireBoth(this::retirePreviewScope, () -> {
            if (disposed || state.generation != closingGeneration) return;
            clearPreviewAccessories();
            editorFlow.acceptAccessories(com.naocraftlab.skins.client.PreviewAccessories.unavailable(PreviewRenderer.LiveReason.LIVE_UNAVAILABLE));
            providerFlow.acceptAccessories(com.naocraftlab.skins.client.PreviewAccessories.unavailable(PreviewRenderer.LiveReason.LIVE_UNAVAILABLE));
            galleryFlow.discardDraft();
            clearProviderRefresh();
            state.editorReturnsToProviders = false;
            state.galleryReturnsToProviders = false;
            providerFlow.clearPreviewSources();
            state.providersOpen = false;
            providerFlow.leaveChooser();
            state.busy = false;
            state.sessionActivity = ClientSnapshot.SessionActivity.NONE;
            galleryFlow.dismissDeletion();
            galleryFlow.discardDraft();
            clearRuntimeFocus("gallery");
            clearSessionRetryFeedback();
            editorFlow.closeDraft();
            catalogImportFlow.closeScreens();
            galleryFlow.stopScrolling();
            providerFlow.releaseScrollbar();
            editorFlow.releaseScrollbar();
            catalogImportFlow.releaseScrollbar();
            catalogImportFlow.resetClosedScroll();
            publish();
        });
    }

    private com.naocraftlab.skins.client.CpmModelPublication cpmPublication;

    public void useCpmModelPublication(com.naocraftlab.skins.client.CpmModelPublication publication) {
        cpmPublication = Objects.requireNonNull(publication);
    }

    public CompletableFuture<com.naocraftlab.skins.client.CpmModelPublication.Result> publishCpmModel(
            com.naocraftlab.skins.client.CpmModelPublication.Request request, boolean consent) {
        if (cpmPublication == null) return CompletableFuture.completedFuture(
                com.naocraftlab.skins.client.CpmModelPublication.Result.stopped(
                        com.naocraftlab.skins.client.CpmModelPublication.Reason.PROTOCOL));
        return catalogImportFlow.publishCpmModel(cpmPublication, request, consent);
    }

    public void cancelCpmPublication() { catalogImportFlow.cancelCpmPublication(); }

    void importClock(java.util.function.LongSupplier clock) { catalogImportFlow.clock(clock); }

    private volatile GameSessionTokenSource.SessionIdentity importIdentity;
    private volatile long importAccountEpoch;
    private volatile long importEditLifetime;
    private volatile long importResourceEpoch;
    private volatile long importWorldEpoch;

    private Optional<LibraryEditorPort.GalleryScope> captureGalleryMetadataScope() {
        observeImportIdentity();
        var identity = importIdentity;
        if (disposed || state.busy || !state.readyData || state.lifecycle != ClientSnapshot.Lifecycle.READY
                || state.account == null || state.providersOpen || editorFlow.editor() != null
                || catalogImportFlow.addSource() != null || identity == null
                || !state.account.accountId().equals(identity.profileId())) return Optional.empty();
        long epoch = importAccountEpoch;
        var retired = new java.util.concurrent.atomic.AtomicBoolean();
        return Optional.of(new LibraryEditorPort.GalleryScope(identity.profileId(), epoch, () -> {
            if (retired.get()) return false;
            boolean current = !disposed && epoch == importAccountEpoch && identity.equals(importIdentity);
            try { current &= identity.equals(operations.sessionIdentity()); }
            catch (RuntimeException unavailable) { current = false; }
            if (!current) retired.set(true);
            return current;
        }));
    }

    private void submitPersonalSkinRename(String hash, String name, Consumer<Optional<String>> completion) {
        var identity = importIdentity;
        long accountEpoch = importAccountEpoch;
        var before = state.account;
        if (before == null || identity == null || !before.accountId().equals(identity.profileId())) {
            completion.accept(Optional.empty());
            return;
        }
        UUID accountId = before.accountId();
        try {
            CompletableFuture.supplyAsync(() -> {
                try {
                    if (disposed || accountEpoch != importAccountEpoch || !identity.equals(importIdentity)
                            || !identity.equals(operations.sessionIdentity())) return null;
                    return operations.renamePersonalSkin(accountId, hash, name);
                } catch (Exception failure) {
                    throw new CompletionException(failure);
                }
            }, worker).whenComplete((confirmed, failure) -> onClient(() -> {
                observeImportIdentity();
                if (disposed || accountEpoch != importAccountEpoch || !identity.equals(importIdentity)) return;
                if (failure != null) diagnose(DiagnosticEvent.CLIENT_ASYNC_OPERATION_FAILED, failure);
                completion.accept(mergePersonalSkinName(accountId, hash, confirmed));
            }));
        } catch (java.util.concurrent.RejectedExecutionException failure) {
            diagnose(DiagnosticEvent.CLIENT_ASYNC_OPERATION_FAILED, failure);
            completion.accept(Optional.empty());
        }
    }

    private Optional<String> mergePersonalSkinName(UUID accountId, String hash, AccountState confirmed) {
        var account = state.account;
        if (confirmed == null || account == null || !accountId.equals(account.accountId())
                || !accountId.equals(confirmed.accountId())) return Optional.empty();
        var named = confirmed.personalSkins().stream().filter(entry -> entry.sha256().equals(hash)).findFirst().orElse(null);
        if (named == null) return Optional.empty();
        var entries = account.personalSkins().stream().map(entry -> entry.sha256().equals(hash)
                && entry.addedAt().equals(named.addedAt()) && !entry.updatedAt().isAfter(named.updatedAt())
                ? entry.renamed(named.displayName(), named.updatedAt()) : entry).toList();
        state.account = new AccountState(account.schemaVersion(), accountId, account.skinAssets(), entries,
                account.presets(), account.updatedAt().isAfter(confirmed.updatedAt()) ? account.updatedAt() : confirmed.updatedAt(),
                account.personalCapes());
        return entries.stream().filter(entry -> entry.sha256().equals(hash) && entry.visible())
                .map(com.naocraftlab.skins.core.model.PersonalSkinEntry::displayName).findFirst();
    }

    private final java.util.Map<UUID, LibraryEditorPort.GalleryScope> pendingGalleryDeletes = new java.util.HashMap<>();

    private void submitGalleryDelete(LibraryEditorPort.GalleryScope scope, UUID presetId,
            java.util.function.BiConsumer<LibraryEditorPort.PresetDelete, Boolean> completion) {
        var previous = pendingGalleryDeletes.get(presetId);
        if (previous != null && previous.initiatingAccountId().equals(scope.initiatingAccountId())
                && previous.accountEpoch() == scope.accountEpoch()) return;
        pendingGalleryDeletes.put(presetId, scope);
        var deletion = new java.util.concurrent.atomic.AtomicReference<LibraryEditorPort.PresetDelete>();
        submitGalleryMetadata(scope, () -> operations.deletePreset(scope, presetId), result -> {
            deletion.set(result);
            presetDeletionCompleted(presetId, result);
        }, (success, currentIntent) -> {
            if (success) completion.accept(deletion.get(), currentIntent);
        }, () -> pendingGalleryDeletes.remove(presetId, scope));
        publish();
    }

    private <T> void submitGalleryMetadata(LibraryEditorPort.GalleryScope scope, ThrowingSupplier<T> operation,
            Consumer<T> confirmed, java.util.function.BiConsumer<Boolean, Boolean> screenCompletion,
            Runnable settled) {
        long screen = state.galleryScreenGeneration;
        long opening = galleryFlow.openingGeneration();
        long draft = galleryFlow.draftGeneration();
        long uiIntent = galleryFlow.uiIntent();
        var pending = new CompletableFuture<Void>();
        var predecessor = uiPreferenceWrite;
        uiPreferenceWrite = pending;
        predecessor.handle((ignored, failure) -> null).thenRunAsync(() -> {
            try {
                scope.requireCurrent(scope.initiatingAccountId(), scope.accountEpoch());
                T result = operation.get();
                onClient(() -> {
                    settled.run();
                    observeImportIdentity();
                    if (!scope.stillCurrent().getAsBoolean() || state.account == null
                            || !state.account.accountId().equals(scope.initiatingAccountId())
                            || state.lifecycle != ClientSnapshot.Lifecycle.READY || !state.readyData) return;
                    confirmed.accept(result);
                    if (screen == state.galleryScreenGeneration && opening == galleryFlow.openingGeneration() && galleryMainOpen())
                        screenCompletion.accept(true, draft == galleryFlow.draftGeneration() && uiIntent == galleryFlow.uiIntent());
                    publish();
                });
            } catch (Exception failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                diagnose(DiagnosticEvent.CLIENT_ASYNC_OPERATION_FAILED, failure);
                onClient(() -> {
                    settled.run();
                    observeImportIdentity();
                    if (scope.stillCurrent().getAsBoolean() && screen == state.galleryScreenGeneration
                            && opening == galleryFlow.openingGeneration()
                            && galleryMainOpen()) {
                        screenCompletion.accept(false, draft == galleryFlow.draftGeneration() && uiIntent == galleryFlow.uiIntent());
                        state.status = operationFailure(failure);
                        publish();
                    }
                });
            } finally { pending.complete(null); }
        }, worker).whenComplete((ignored, rejection) -> {
            if (rejection == null) return;
            pending.complete(null);
            onClient(() -> {
                settled.run();
                if (screen == state.galleryScreenGeneration && opening == galleryFlow.openingGeneration()
                        && galleryMainOpen()) {
                    state.status = operationFailure(rejection);
                    publish();
                }
            });
        });
    }

    private Optional<LibraryEditorPort.GalleryScope> captureGalleryScope(long draftGeneration) {
        observeImportIdentity();
        var identity = importIdentity;
        if (disposed || state.busy || !state.readyData || state.lifecycle != ClientSnapshot.Lifecycle.READY || state.account == null
                || state.providersOpen || editorFlow.editor() != null || catalogImportFlow.addSource() != null
                || identity == null || !state.account.accountId().equals(identity.profileId())) return Optional.empty();
        long epoch = importAccountEpoch;
        var retired = new java.util.concurrent.atomic.AtomicBoolean();
        return Optional.of(new LibraryEditorPort.GalleryScope(identity.profileId(), epoch, () -> {
            if (retired.get()) return false;
            boolean current = !disposed && epoch == importAccountEpoch && identity.equals(importIdentity)
                    && draftGeneration == galleryFlow.draftGeneration();
            try { current &= identity.equals(operations.sessionIdentity()); }
            catch (RuntimeException unavailable) { current = false; }
            if (!current) retired.set(true);
            return current;
        }));
    }

    private void submitGalleryApply(LibraryEditorPort.GalleryApplyRequest request) {
        submit(UiMessage.info("nclskins.status.applying"), () -> operations.applyGalleryDraft(request), use -> {
            if (!request.scope().stillCurrent().getAsBoolean()) { observeImportIdentity(); return; }
            CompletableFuture<AppearanceRefresh.Result> localRebind = presetUsed(use, false);
            var key = new ClientOperations.ReconciliationKey(use.account().accountId(), use.intentRevision(),
                    use.providers().skin().minecraftDelivery().activation(), use.providers().cape().minecraftDelivery().activation());
            if (state.galleryReturnsToProviders) closeToProviders(); else closeScreenOnClient();
            if (use.selectionAssignment() && (automaticCheckpointEligible(use.syncStatus())
                    || use.syncStatus() == AppearanceSyncStatus.UNKNOWN || use.syncStatus() == AppearanceSyncStatus.PARTIAL))
                reconcileAfterLocalRebind(localRebind, key, use.syncStatus() == AppearanceSyncStatus.UNKNOWN
                        || use.syncStatus() == AppearanceSyncStatus.PARTIAL ? Trigger.EXPLICIT_RETRY : Trigger.LOCAL_INTENT);
        });
    }

    private void resetGalleryDraft(LibraryEditorPort.GalleryScope scope) {
        submit(UiMessage.info("nclskins.status.loading"), () -> {
            scope.requireCurrent(scope.initiatingAccountId(), scope.accountEpoch());
            var account = operations.reloadEditorAccount(scope.initiatingAccountId()).orElseThrow();
            var appearance = operations.durableAppearance().filter(a -> a.accountId().equals(scope.initiatingAccountId()));
            scope.requireCurrent(scope.initiatingAccountId(), scope.accountEpoch());
            return new java.util.AbstractMap.SimpleImmutableEntry<>(account, appearance);
        }, latest -> {
            if (!scope.stillCurrent().getAsBoolean()) { observeImportIdentity(); return; }
            state.account = latest.getKey();
            state.activePresetId = latest.getValue().flatMap(ClientOperations.DurableAppearance::activePresetId).orElse(null);
            latest.getValue().ifPresent(a -> { state.intentRevision = a.intentRevision(); state.providers = a.providers(); state.syncStatus = a.syncStatus(); });
            galleryFlow.resetToActive();
        });
    }

    private void doneGallery() {
        var scope = captureGalleryMetadataScope();
        var key = currentReconciliationKey();
        long skinConfiguration = state.providers.skin().configurationRevision();
        long capeConfiguration = state.providers.cape().configurationRevision();
        if (state.galleryReturnsToProviders) closeToProviders(); else closeScreenOnClient();
        if (scope.isEmpty() || key.isEmpty()) return;
        DoneRecovery previous = doneRecovery;
        if (previous != null && previous.key.equals(key.orElseThrow())
                && previous.skinConfiguration == skinConfiguration && previous.capeConfiguration == capeConfiguration
                && previous.clientCurrent()) return;
        if (previous != null) previous.retired.set(true);
        DoneRecovery authorization = new DoneRecovery(scope.orElseThrow(), key.orElseThrow(),
                skinConfiguration, capeConfiguration, state.generation);
        doneRecovery = authorization;
        doneCooldownSuppressed = true;
        if (!rateLimitRecoveryExplicit) {
            rateLimitRecoveryArmed = false;
            rateLimitRecoveryAccountId = null;
        }
        scheduleDoneRecovery(authorization);
    }

    private void scheduleDoneRecovery(DoneRecovery authorization) {
        CompletableFuture.runAsync(() -> {
            boolean waiting = false;
            boolean requested = false;
            try {
                if (!authorization.workerCurrent()) return;
                if (operations.durableAppearance().filter(ClientRuntime::unresolvedDoneAppearance).isEmpty()) return;
                waiting = operations.rateLimitRemaining().isPresent();
                if (!waiting && authorization.workerCurrent()) {
                    reconciliation.request(authorization.request);
                    requested = true;
                }
            } catch (Exception failure) {
                diagnose(DiagnosticEvent.CLIENT_RECONCILIATION_FAILED, failure);
            } finally {
                boolean cooldown = waiting;
                boolean dispatched = requested;
                onClient(() -> {
                    if (doneRecovery != authorization || disposed) return;
                    if (cooldown && authorization.clientCurrent()) {
                        doneCooldownSuppressed = true;
                        if (!authorization.continuationUsed) authorization.waiting = true;
                        else doneRecovery = null;
                    } else if (!dispatched) {
                        doneRecovery = null;
                    }
                });
            }
        }, worker);
    }

    private void serviceDoneRecovery() {
        DoneRecovery authorization = doneRecovery;
        if (authorization == null || !authorization.waiting) return;
        if (!authorization.clientCurrent()) {
            authorization.retired.set(true);
            authorization.waiting = false;
            return;
        }
        if (operations.rateLimitRemaining().isPresent()) return;
        authorization.waiting = false;
        authorization.continuationUsed = true;
        scheduleDoneRecovery(authorization);
    }

    private final class DoneRecovery {
        private final LibraryEditorPort.GalleryScope scope;
        private final ClientOperations.ReconciliationKey key;
        private final long skinConfiguration;
        private final long capeConfiguration;
        private final java.util.concurrent.atomic.AtomicBoolean retired = new java.util.concurrent.atomic.AtomicBoolean();
        private final AccountReconciliation.Request request;
        private boolean waiting;
        private boolean continuationUsed;

        private DoneRecovery(LibraryEditorPort.GalleryScope scope, ClientOperations.ReconciliationKey key,
                long skinConfiguration, long capeConfiguration, long publicationGeneration) {
            this.scope = scope;
            this.key = key;
            this.skinConfiguration = skinConfiguration;
            this.capeConfiguration = capeConfiguration;
            this.request = new AccountReconciliation.Request(key, Trigger.EXPLICIT_RETRY, this::workerCurrent,
                    () -> clientCurrent() && state.generation == publicationGeneration);
        }

        private boolean clientCurrent() {
            if (retired.get()) return false;
            boolean current = scope.stillCurrent().getAsBoolean()
                    && currentReconciliationKey().filter(key::equals).isPresent()
                    && state.providers.skin().configurationRevision() == skinConfiguration
                    && state.providers.cape().configurationRevision() == capeConfiguration;
            if (!current) retired.set(true);
            return current;
        }

        private boolean workerCurrent() {
            if (retired.get()) return false;
            boolean current = scope.stillCurrent().getAsBoolean();
            if (!current) { retired.set(true); return false; }
            try {
                current &= operations.durableAppearance().filter(a -> a.reconciliationKey().equals(key)
                        && a.providers().skin().configurationRevision() == skinConfiguration
                        && a.providers().cape().configurationRevision() == capeConfiguration).isPresent();
            } catch (Exception unavailable) { current = false; }
            if (!current) retired.set(true);
            return current;
        }
    }

    private static boolean unresolvedDoneAppearance(ClientOperations.DurableAppearance appearance) {
        if (appearance.intentRevision() == 0 || appearance.syncStatus() == AppearanceSyncStatus.OFFICIAL) return false;
        return unresolvedDoneChannel(appearance.providers().skin()) || unresolvedDoneChannel(appearance.providers().cape());
    }

    private static boolean unresolvedDoneChannel(com.naocraftlab.skins.core.provider.ProviderChannel<?> channel) {
        var delivery = channel.minecraftDelivery();
        return channel.enabled(BuiltinProvider.MINECRAFT) && delivery.intentRevision() > 0
                && (delivery.status() == com.naocraftlab.skins.core.provider.ProviderDelivery.Status.PENDING
                    || delivery.status() == com.naocraftlab.skins.core.provider.ProviderDelivery.Status.ATTEMPTING
                    || delivery.status() == com.naocraftlab.skins.core.provider.ProviderDelivery.Status.UNKNOWN);
    }

    private boolean currentPublicationScope(CatalogImportFlow.ImportScope scope) {
        if (disposed || scope == null || scope.accountId() == null || importIdentity == null
                || scope.accountEpoch() != importAccountEpoch || scope.resourceEpoch() != importResourceEpoch
                || scope.worldEpoch() != importWorldEpoch) return false;
        try { return scope.accountId().equals(importIdentity.profileId()) && importIdentity.equals(operations.sessionIdentity()); }
        catch (RuntimeException unavailable) { return false; }
    }

    private void observeImportIdentity() {
        GameSessionTokenSource.SessionIdentity observed;
        try { observed = operations.sessionIdentity(); }
        catch (RuntimeException unavailable) { observed = null; }
        if (!Objects.equals(importIdentity, observed)) {
            editorFlow.clearLayerControlContinuity();
            boolean retireSources = importIdentity != null;
            importIdentity = observed;
            long accountEpoch = ++importAccountEpoch;
            long generation = state.generation;
            retirePreviewScope(() -> { if (retireSources) CapeProjection.retirePreviewSkins(); });
            if (disposed || importAccountEpoch != accountEpoch || state.generation != generation) return;
            if (catalogImportFlow.hasImportScope() || editorFlow.hasSaveScope()) {
                state.generation++;
                state.busy = false;
                editorFlow.closeDraft();
                catalogImportFlow.closeScreens();
                publish();
            }
            refreshGalleryAdmission();
        }
    }

    private CatalogImportFlow.ImportScope captureImportScope() {
        observeImportIdentity();
        return new CatalogImportFlow.ImportScope(importIdentity == null ? null : importIdentity.profileId(),
                importAccountEpoch, importResourceEpoch, importWorldEpoch);
    }

    private LibraryEditorPort.EditorSaveScope captureEditorSaveScope(CatalogImportFlow.ImportScope scope) {
        observeImportIdentity();
        if (scope == null || scope.accountId() == null || importIdentity == null || scope.accountEpoch() != importAccountEpoch
                || !scope.accountId().equals(importIdentity.profileId())) throw new IllegalStateException("Import account retired");
        long lifetime = ++importEditLifetime;
        return new LibraryEditorPort.EditorSaveScope(scope.accountId(), scope.accountEpoch(), () -> {
            if (disposed || importAccountEpoch != scope.accountEpoch() || importEditLifetime != lifetime) return false;
            try { return scope.accountId().equals(operations.sessionIdentity().profileId()); }
            catch (RuntimeException unavailable) { return false; }
        });
    }

    private boolean currentImportScope(CatalogImportFlow.ImportScope scope) {
        observeImportIdentity();
        return scope != null && scope.accountId() != null && importIdentity != null && scope.accountId().equals(importIdentity.profileId())
                && scope.accountEpoch() == importAccountEpoch && scope.resourceEpoch() == importResourceEpoch
                && scope.worldEpoch() == importWorldEpoch;
    }

    public void tick() {
        onClient(() -> {
            if (disposed) {
                return;
            }
            observeImportIdentity();
            drainProviderRefreshCompletion();
            catalogImportFlow.servicePublicationDeadline();
            if (providerRefreshIdentity != null) {
                try {
                    if (!providerRefreshIdentity.equals(operations.sessionIdentity())) {
                        providerRefresh.invalidate();
                        clearProviderRefresh();
                        providerRefreshIdentity = null;
                    }
                } catch (RuntimeException unavailable) {
                    providerRefresh.invalidate();
                    clearProviderRefresh();
                    providerRefreshIdentity = null;
                }
            }
            if (providerFlow.expireAccountLink()) {
                publish();
            }
            serviceDoneRecovery();
            boolean rateLimitChanged = observeRateLimit();
            boolean capeCooldownChanged = observeCapeProviderCooldowns();
            boolean refreshChanged = publishedProviderRefreshPending != providerFlow.refreshPending();
            if (state.lifecycle == ClientSnapshot.Lifecycle.CLOSED) {
                if (rateLimitChanged || capeCooldownChanged || refreshChanged) {
                    publish();
                }
                return;
            }
            advanceSessionRetryFeedback();
            boolean scrollChanged = clampGalleryScroll();
            if (editorFlow.editor() != null) {
                scrollChanged |= clampEditorScroll();
            }
            if (catalogImportFlow.addSource() != null
                    && (catalogImportFlow.addSource().selectedTab() == AddSourceTab.CATALOG
                        || catalogImportFlow.addSource().importContext().canCancelPending())) {
                double beforePosition = catalogImportFlow.addSourceScrollPosition();
                double beforeTarget = catalogImportFlow.addSourceScrollTarget();
                int beforeOffset = catalogImportFlow.addSource().scrollOffset();
                clampAddSourceScroll();
                scrollChanged |= Math.abs(beforePosition - catalogImportFlow.addSourceScrollPosition()) > 0.001
                        || Math.abs(beforeTarget - catalogImportFlow.addSourceScrollTarget()) > 0.001
                        || beforeOffset != catalogImportFlow.addSource().scrollOffset();
            }
            if (rateLimitChanged || capeCooldownChanged || scrollChanged || refreshChanged) {
                publish();
            }
        });
    }

    void importWorldChanged() {
        onClient(() -> {
            if (disposed) return;
            editorFlow.clearLayerControlContinuity();
            long worldEpoch = ++importWorldEpoch;
            long generation = state.generation;
            retirePreviewScope(CapeProjection::retirePreviewSkins);
            if (disposed || importWorldEpoch != worldEpoch || state.generation != generation) return;
            catalogImportFlow.invalidatePendingScope(com.naocraftlab.skins.client.CpmModelFileConversion.Reason.STALE_WORLD);
            editorFlow.invalidateSneaky();
            publish();
        });
    }

    public void resourcesReloaded() {
        onClient(() -> {
            if (disposed) {
                return;
            }
            editorFlow.clearLayerControlContinuity();
            long resourceEpoch = ++importResourceEpoch;
            long generation = state.generation;
            boolean bodyChanged = displayedBodyKind != PreviewRenderer.DisplayKind.UNCONFIRMED;
            retirePreviewScope();
            if (disposed || importResourceEpoch != resourceEpoch || state.generation != generation) return;
            catalogImportFlow.invalidatePendingScope(com.naocraftlab.skins.client.CpmModelFileConversion.Reason.STALE_RESOURCES);
            boolean environmentChanged = refreshSkinExtensionEnvironment();
            editorFlow.invalidateSneaky();
            capeCatalogReloadPending = true;
            warmReloadedCapeCatalog();
            if (environmentChanged || bodyChanged) {
                publish();
            }
        });
    }

    private void warmReloadedCapeCatalog() {
        if (capeCatalogWarmupRunning || !capeCatalogReloadPending) {
            return;
        }
        cancelCapeCatalogCapacityNotice();
        capeCatalogReloadPending = false;
        UUID accountId = state.account == null ? null : state.account.accountId();
        final long generation;
        try {
            generation = operations.capeCatalogGeneration();
        } catch (RuntimeException failure) {
            diagnose(DiagnosticEvent.CLIENT_CAPE_CACHE_FAILED, failure);
            return;
        }
        if (generation == Long.MIN_VALUE) {
            return;
        }
        capeCatalogWarmupRunning = true;
        CompletableFuture.runAsync(() -> {
            try {
                if (accountId == null) operations.warmResourceCapeCatalog(generation);
                else operations.warmCapeCatalog(accountId, generation);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CompletionException(interrupted);
            } catch (Exception failure) {
                throw new CompletionException(failure);
            }
        }, worker).whenComplete((ignored, failure) -> onClient(() -> {
            capeCatalogWarmupRunning = false;
            if (disposed) {
                return;
            }
            boolean incomplete = failure == null && operations.capeCatalogCapacityIncomplete();
            if (failure != null) {
                diagnose(DiagnosticEvent.CLIENT_CAPE_CACHE_FAILED, failure);
            } else if (!incomplete && accountId != null && state.account != null
                    && accountId.equals(state.account.accountId())) {
                installWarmedCapePreviews(accountId, true);
                if (editorFlow.hasRetainedDraft()) {
                    reloadEditorCatalog();
                }
            }
            if (!capeCatalogReloadPending && incomplete
                    && generation == operations.capeCatalogGeneration()
                    && Objects.equals(accountId,
                            state.account == null ? null : state.account.accountId())) {
                awaitCapeCatalogCapacity(generation, accountId);
            }
            warmReloadedCapeCatalog();
        }));
    }

    private void awaitCapeCatalogCapacity(long generation, UUID accountId) {
        if (capeCatalogCapacityNotice != null) return;
        var notice = operations.capeCatalogCapacityWatch(fired -> onClient(() -> {
            if (capeCatalogCapacityNotice != fired) return;
            capeCatalogCapacityNotice = null;
            fired.close();
            if (disposed || generation != operations.capeCatalogGeneration()
                    || !Objects.equals(accountId,
                            state.account == null ? null : state.account.accountId())) return;
            capeCatalogReloadPending = true;
            warmReloadedCapeCatalog();
        }));
        capeCatalogCapacityNotice = notice;
        notice.arm();
    }

    private void cancelCapeCatalogCapacityNotice() {
        var notice = capeCatalogCapacityNotice;
        capeCatalogCapacityNotice = null;
        if (notice != null) notice.close();
    }

    private boolean observeRateLimit() {
        Optional<Duration> remaining = state.providers.minecraftEnabled() ? operations.rateLimitRemaining() : Optional.empty();
        boolean limited = remaining.isPresent();
        boolean changed = state.rateLimited != limited;
        state.rateLimited = limited;
        if (limited) {
            Duration current = remaining.orElseThrow();
            if (rateLimitTotal == null || current.compareTo(rateLimitTotal) > 0) {
                rateLimitTotal = current;
            }
            double fraction = Math.min(1.0, Math.max(0.0,
                    (double) current.toNanos() / (double) rateLimitTotal.toNanos()));
            ClientSnapshot.RateLimitProgress progress =
                    new ClientSnapshot.RateLimitProgress(current, rateLimitTotal, fraction);
            changed |= !Optional.of(progress).equals(state.rateLimitProgress);
            state.rateLimitProgress = Optional.of(progress);
            if (!doneCooldownSuppressed) armRateLimitRecovery(false);
            return changed;
        }

        changed |= state.rateLimitProgress.isPresent();
        state.rateLimitProgress = Optional.empty();
        rateLimitTotal = null;
        doneCooldownSuppressed = false;
        if (!rateLimitRecoveryArmed) {
            return changed;
        }
        UUID accountId = state.providers.minecraftEnabled() ? rateLimitRecoveryAccountId : null;
        rateLimitRecoveryArmed = false;
        rateLimitRecoveryExplicit = false;
        rateLimitRecoveryAccountId = null;
        if (accountId != null && accountId.equals(currentSessionAccountId())) {
            currentReconciliationKey()
                    .filter(key -> key.accountId().equals(accountId))
                    .ifPresent(key -> requestAppearanceReconciliation(
                            key, Trigger.RATE_LIMIT_EXPIRED));
        }
        return true;
    }

    private boolean observeCapeProviderCooldowns() {
        Map<BuiltinProvider, Duration> next = new EnumMap<>(BuiltinProvider.class);
        if (state.lifecycle == ClientSnapshot.Lifecycle.READY && state.account != null
                && state.account.accountId().equals(currentSessionAccountId())) {
            for (BuiltinProvider provider : List.of(BuiltinProvider.OPTIFINE,
                    BuiltinProvider.SKINMC, BuiltinProvider.MINECRAFTCAPES)) {
                if (!state.providers.cape().enabled(provider)) continue;
                capeObservations.capeProviderCooldown(provider).ifPresent(remaining -> {
                    if (remaining.isNegative() || remaining.isZero()) return;
                    Duration bounded = remaining.compareTo(Duration.ofHours(24)) > 0
                            ? Duration.ofHours(24) : remaining;
                    next.put(provider, Duration.ofSeconds(bounded.getSeconds()
                            + (bounded.getNano() > 0 ? 1 : 0)));
                });
            }
        }
        if (state.capeProviderCooldowns.equals(next)) return false;
        state.capeProviderCooldowns = Map.copyOf(next);
        return true;
    }

    private void armRateLimitRecovery() {
        armRateLimitRecovery(true);
    }

    private void armRateLimitRecovery(boolean explicit) {
        UUID currentAccountId = currentSessionAccountId();
        if (currentAccountId == null
                || state.account == null
                || !state.account.accountId().equals(currentAccountId)) {
            rateLimitRecoveryArmed = false;
            rateLimitRecoveryExplicit = false;
            rateLimitRecoveryAccountId = null;
            return;
        }
        rateLimitRecoveryArmed = true;
        rateLimitRecoveryExplicit |= explicit;
        rateLimitRecoveryAccountId = currentAccountId;
    }

    private UUID currentSessionAccountId() {
        try {
            return operations.sessionIdentity().profileId();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    public CompletableFuture<AppearanceRefresh.Result> afterReconnect() {
        CompletableFuture<AppearanceRefresh.Result> publication = new CompletableFuture<>();
        onClient(() -> {
            if (disposed) {
                publication.complete(AppearanceRefresh.Result.NOT_APPLICABLE);
                return;
            }
            CompletableFuture.supplyAsync(() -> {
                        try {
                            return operations.durableAppearance();
                        } catch (Exception failure) {
                            throw new CompletionException(failure);
                        }
                    }, worker)
                    .whenComplete((durable, failure) -> onClient(() -> {
                        if (disposed) {
                            publication.complete(AppearanceRefresh.Result.NOT_APPLICABLE);
                            return;
                        }
                        if (failure != null || durable == null) {
                            diagnose(DiagnosticEvent.CLIENT_RECONNECT_FAILED, failure);
                            publication.complete(AppearanceRefresh.Result.DEFERRED);
                            return;
                        }
                        if (durable.isPresent()
                                && durable.filter(this::currentSessionOwns).isEmpty()) {
                            publication.complete(AppearanceRefresh.Result.DEFERRED);
                            return;
                        }
                        durable.ifPresent(this::acceptProviderSnapshot);
                        boolean checkpoint = durable
                                .filter(appearance -> automaticCheckpointEligible(
                                        appearance.syncStatus()))
                                .isPresent();
                        durable.flatMap(ClientOperations.DurableAppearance::outerLayerVisibility)
                                .ifPresent(this::applyDurableOuterLayerVisibility);
                        Optional<AppliedAppearance> local = durable
                                .flatMap(ClientOperations.DurableAppearance::localAppearance);
                        CompletableFuture<AppearanceRefresh.Result> localRebind =
                                appearanceRefresh.isPresent() && local.isPresent()
                                        ? appearanceRefresh.orElseThrow()
                                                .afterReconnect(local.orElseThrow(), ignored -> {})
                                        : CompletableFuture.completedFuture(
                                                AppearanceRefresh.Result.NOT_APPLICABLE);
                        localRebind.whenComplete((result, refreshFailure) -> onClient(() -> {
                                    if (disposed) {
                                        publication.complete(
                                                AppearanceRefresh.Result.NOT_APPLICABLE);
                                        return;
                                    }
                                    if (checkpoint) {
                                        requestAppearanceReconciliation(
                                                reconciliationKey(durable.orElseThrow()),
                                                Trigger.RECONNECT);
                                    }
                                    if (refreshFailure == null && result != null) {
                                        publication.complete(result);
                                    } else {
                                        diagnose(
                                                DiagnosticEvent.CLIENT_RECONNECT_FAILED,
                                                refreshFailure);
                                        publication.complete(
                                                AppearanceRefresh.Result.DEFERRED);
                                    }
                                }));
                    }));
        });
        return publication;
    }

    private ViewSpec.Preview accessoryPreview;
    private boolean galleryMainOpen() {
        return !disposed && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED && !destinationLoading()
                && !state.providersOpen && state.providers.galleryAvailable() && editorFlow.editor() == null
                && catalogImportFlow.externalImport() == null && catalogImportFlow.addSource() == null;
    }

    private boolean galleryPreview(ViewSpec.Preview preview) {
        return galleryMainOpen() && galleryFlow.previewStillCurrent(preview);
    }

    private boolean previewObserverAdmitted(ViewSpec.Preview preview) {
        if (preview.bodySource().filter(source -> source.role() == ViewSpec.BodyRole.GALLERY_MAIN).isPresent()
                || galleryMainOpen()) return galleryPreview(preview);
        return preview.intent() == PreviewRenderer.PreviewIntent.EDITOR_DRAFT;
    }

    public boolean waitsForCpmBody(ViewSpec.Preview preview) {
        return !state.providersOpen && state.providers.galleryAvailable() && skinExtensionEnvironment.cpmPresent()
                && (galleryMainOpen() ? galleryFlow.expectedCpmBody(preview) : editorFlow.expectedCpmBody(preview));
    }

    public Optional<ViewSpec.Preview> galleryPreviewCandidate() {
        var candidate = galleryMainOpen() ? galleryFlow.candidatePreview() : Optional.<ViewSpec.Preview>empty();
        galleryAdmissionSource = candidate.filter(p -> p.bodySource().isPresent()).map(this::previewBodySource).orElse(null);
        return candidate;
    }

    private String galleryAdmissionSource;
    private String galleryAccessoryInput;

    private void refreshGalleryAdmission() {
        galleryAccessoryInput = galleryMainOpen() && clientExecutor.isClientThread() ? galleryFlow.accessoryInput() : null;
        galleryAdmissionSource = galleryMainOpen() && clientExecutor.isClientThread()
                ? galleryFlow.admissionPreview().filter(p -> p.bodySource().isPresent()).map(this::previewBodySource).orElse(null)
                : null;
    }

    public boolean galleryPreviewFrameCurrent(ViewSpec.Preview preview) {
        var source = preview.bodySource().orElse(null);
        return source != null && source.role() == ViewSpec.BodyRole.GALLERY_MAIN && !disposed
                && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED && !state.providersOpen
                && editorFlow.editor() == null && catalogImportFlow.addSource() == null
                && source.accountEpoch() == importAccountEpoch && source.worldEpoch() == importWorldEpoch
                && source.resourceEpoch() == importResourceEpoch && source.screenGeneration() == state.galleryScreenGeneration
                && state.account != null && source.accountId().equals(state.account.accountId());
    }

    public java.util.function.BooleanSupplier galleryPreviewAdmission(ViewSpec.Preview preview) {
        String source = previewBodySource(preview);
        long draft = galleryFlow.draftGeneration(), opening = galleryFlow.openingGeneration();
        long account = importAccountEpoch, world = importWorldEpoch, resource = importResourceEpoch;
        long screen = state.galleryScreenGeneration;
        Object registration = bodyRegistration;
        var identity = importIdentity;
        return () -> !disposed && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED
                && !state.providersOpen && editorFlow.editor() == null && catalogImportFlow.addSource() == null
                && account == importAccountEpoch && world == importWorldEpoch && resource == importResourceEpoch
                && screen == state.galleryScreenGeneration && opening == galleryFlow.openingGeneration()
                && draft == galleryFlow.draftGeneration() && Objects.equals(identity, importIdentity)
                && registration == bodyRegistration && source.equals(galleryAdmissionSource);
    }

    public java.util.function.BooleanSupplier galleryAccessoryAdmission(ViewSpec.Preview preview) {
        String input = galleryFlow.accessoryStillCurrent(preview) ? galleryFlow.accessoryInput() : null;
        long draft = galleryFlow.draftGeneration(), opening = galleryFlow.openingGeneration();
        long account = importAccountEpoch, world = importWorldEpoch, resource = importResourceEpoch;
        long screen = state.galleryScreenGeneration;
        var identity = importIdentity;
        return () -> input != null && !disposed && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED
                && !state.providersOpen && editorFlow.editor() == null && catalogImportFlow.addSource() == null
                && account == importAccountEpoch && world == importWorldEpoch && resource == importResourceEpoch
                && screen == state.galleryScreenGeneration && opening == galleryFlow.openingGeneration()
                && draft == galleryFlow.draftGeneration() && Objects.equals(identity, importIdentity)
                && skinExtensionEnvironment.cpmPresent() && input.equals(galleryAccessoryInput);
    }

    public java.util.function.BooleanSupplier previewBodyAdmission(ViewSpec.Preview preview) {
        Object registration = bodyRegistration;
        String source = previewBodySource(preview);
        return () -> registration != null && registration == bodyRegistration && source.equals(bodySource)
                && bodyContextCurrent() && registration == bodyRegistration;
    }

    public java.util.function.BooleanSupplier previewBodyLifetime(ViewSpec.Preview preview) {
        long account = importAccountEpoch, world = importWorldEpoch, resource = importResourceEpoch;
        boolean providers = state.providersOpen || !state.providers.galleryAvailable();
        boolean gallery = galleryMainOpen();
        long generation = previewScreenGeneration(gallery, providers);
        var identity = importIdentity;
        return () -> !disposed && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED
                && account == importAccountEpoch && world == importWorldEpoch && resource == importResourceEpoch
                && generation == previewScreenGeneration(gallery, providers)
                && providers == (state.providersOpen || !state.providers.galleryAvailable()) && gallery == galleryMainOpen()
                && Objects.equals(identity, importIdentity);
    }

    public String previewBodyDemand(ViewSpec.Preview preview) {
        return numericFitDemand(preview).toString();
    }

    public String previewBodySource(ViewSpec.Preview preview) {
        if (preview.bodySource().filter(source -> source.role() == ViewSpec.BodyRole.GALLERY_MAIN).isPresent())
            return "gallery:" + preview.bodySource().orElseThrow()
                    + ":" + preview.skin() + ":" + preview.outerLayerVisibility() + ":" + preview.capeId()
                    + ":" + preview.capeHasElytra() + ":" + preview.nativeAccessories() + ":" + preview.capeMode()
                    + ":" + preview.variant() + ":" + preview.requiresLoadedSkin() + ":" + preview.ownedPng()
                    + ":" + preview.intent();
        boolean providers = state.providersOpen || !state.providers.galleryAvailable();
        return (providers ? "providers:" : "editor:")
                + previewScreenGeneration(false, providers) + ":" + importAccountEpoch + ":" + importWorldEpoch + ":" + importResourceEpoch
                + ":" + importEditLifetime + ":" + preview.imageRevision() + ":" + preview.variant()
                + ":" + preview.skin() + ":" + preview.capeId() + ":" + preview.capeMode()
                + ":" + preview.outerLayerVisibility() + ":" + preview.nativeAccessories() + ":" + preview.capeHasElytra();
    }

    private long previewScreenGeneration(boolean gallery, boolean providers) {

        if (gallery) return state.galleryScreenGeneration;
        return providers ? state.generation : editorFlow.editorPreviewLifetime();
    }

    private ViewSpec.Preview bodyPreview;
    private java.util.function.Supplier<PreviewRenderer.DisplayKind> bodyCapability;
    private java.util.function.Consumer<PreviewRenderer.BodyStatus> bodyCallback;
    private Object bodyRegistration;
    private Runnable bodyAccepted;
    private Runnable bodyRetired;
    private java.util.function.BooleanSupplier bodyLifetime;
    private String bodySource;
    private long bodyGeneration;
    private boolean bodyProviders;
    private boolean bodyGallery;
    private PreviewRenderer.DisplayKind displayedBodyKind = PreviewRenderer.DisplayKind.UNCONFIRMED;
    private GameSessionTokenSource.SessionIdentity bodyIdentity;

    public java.util.function.Consumer<PreviewRenderer.BodyStatus> observePreviewBody(ViewSpec.Preview preview,
            java.util.function.Supplier<PreviewRenderer.DisplayKind> capability) {
        return observePreviewBody(preview, capability, () -> {});
    }

    public java.util.function.Consumer<PreviewRenderer.BodyStatus> observePreviewBody(ViewSpec.Preview preview,
            java.util.function.Supplier<PreviewRenderer.DisplayKind> capability, Runnable accepted) {
        return observePreviewBody(preview, capability, accepted, () -> {});
    }

    public java.util.function.Consumer<PreviewRenderer.BodyStatus> observePreviewBody(ViewSpec.Preview preview,
            java.util.function.Supplier<PreviewRenderer.DisplayKind> capability, Runnable accepted, Runnable retired) {
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(capability, "capability");
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED) return ignored -> {};
        long generation = state.generation;
        long galleryGeneration = state.galleryScreenGeneration;
        Object previousRegistration = bodyRegistration;
        observeImportIdentity();
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED || state.generation != generation
                || state.galleryScreenGeneration != galleryGeneration
                || bodyRegistration != null && bodyRegistration != previousRegistration) return ignored -> {};
        String source = previewBodySource(preview);
        if (bodyCapability == capability && source.equals(bodySource) && bodyPreviewCurrent()) return bodyCallback;
        if (!previewObserverAdmitted(preview)) return ignored -> {};
        Object registration = new Object();
        bodyRegistration = registration;
        bodyPreview = preview;
        bodyCapability = capability;
        bodyAccepted = Objects.requireNonNull(accepted);
        bodyRetired = Objects.requireNonNull(retired);
        bodySource = source;
        bodyProviders = state.providersOpen || !state.providers.galleryAvailable();
        bodyGallery = galleryMainOpen();
        bodyGeneration = previewScreenGeneration(bodyGallery, bodyProviders);
        bodyLifetime = previewBodyLifetime(preview);
        try { bodyIdentity = operations.sessionIdentity(); }
        catch (RuntimeException unavailable) { bodyIdentity = null; }
        displayedBodyKind = PreviewRenderer.DisplayKind.UNCONFIRMED;
        if (bodyGallery) galleryFlow.acceptBody(preview, PreviewRenderer.DisplayKind.UNCONFIRMED);
        bodyCallback = value -> onClient(() -> {
            if (bodyRegistration != registration) return;
            if (!bodyPreviewCurrent()) {
                if (bodyGallery && retainedBodyContextCurrent()) return;
                retireInvalidPreviewBody(registration);
                return;
            }
            if (bodyRegistration != registration) return;
            boolean changed = reconcilePreviewBody();
            if (bodyRegistration != registration) return;
            if (!bodyProviders && !bodyGallery) changed |= editorFlow.acceptBody(preview, value);
            if (changed) publish();
        });
        return bodyCallback;
    }

    public void reconcilePreviewBody(java.util.function.Consumer<PreviewRenderer.BodyStatus> registration) {
        onClient(() -> {
            if (registration != null && registration == bodyCallback && reconcilePreviewBody()) publish();
        });
    }

    public void invalidatePreviewBody(java.util.function.Consumer<PreviewRenderer.BodyStatus> registration) {
        if (registration == null || registration != bodyCallback) return;
        boolean changed = displayedBodyKind != PreviewRenderer.DisplayKind.UNCONFIRMED;
        clearPreviewBody();
        if (changed && !disposed && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED) publish();
    }

    private void clearPreviewBody() {
        var retired = detachPreviewBody();
        retireBoth(galleryFlow::clearBody, () -> { if (retired != null) retired.run(); });
    }

    private void retireInvalidPreviewBody(Object registration) {
        if (registration != bodyRegistration) return;
        boolean retain = !bodyGallery && retainedBodyContextCurrent();
        if (registration != bodyRegistration) return;
        if (!retain) {
            clearPreviewBody();
            return;
        }
        bodyRegistration = null;
        bodyCapability = null;
        bodyAccepted = null;
        displayedBodyKind = PreviewRenderer.DisplayKind.UNCONFIRMED;
    }

    private Runnable detachPreviewBody() {
        var retired = bodyRetired;
        bodyRetired = null;
        bodyLifetime = null;
        bodyRegistration = null;
        bodyCallback = null;
        bodyCapability = null;
        bodyAccepted = null;
        bodyPreview = null;
        bodySource = null;
        bodyIdentity = null;
        displayedBodyKind = PreviewRenderer.DisplayKind.UNCONFIRMED;
        return retired;
    }

    private boolean bodyPreviewCurrent() {
        Object registration = bodyRegistration;
        var identity = bodyIdentity;
        if (!bodyContextCurrent()) return false;
        try {
            var currentIdentity = operations.sessionIdentity();
            return registration == bodyRegistration && Objects.equals(identity, currentIdentity) && bodyContextCurrent();
        } catch (RuntimeException unavailable) { return false; }
    }

    private boolean bodyContextCurrent() {
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED || destinationLoading()
                || bodyGeneration != previewScreenGeneration(bodyGallery, bodyProviders) || bodyPreview == null
                || !Objects.equals(bodySource, previewBodySource(bodyPreview))
                || bodyProviders != (state.providersOpen || !state.providers.galleryAvailable())
                || bodyGallery != galleryMainOpen()
                || (bodyProviders ? providerFlow.providerAdding() || !providerFlow.previewStillCurrent(bodyPreview)
                        : bodyGallery ? !galleryPreview(bodyPreview) : !editorFlow.editorBodyStillCurrent(bodyPreview))) return false;
        return true;
    }

    private PreviewRenderer.DisplayKind currentDisplayKind() {
        Object registration = bodyRegistration;
        var capability = bodyCapability;
        if (capability == null) return PreviewRenderer.DisplayKind.UNCONFIRMED;
        if (!bodyPreviewCurrent()) {
            if (!bodyGallery || !retainedBodyContextCurrent()) retireInvalidPreviewBody(registration);
            return PreviewRenderer.DisplayKind.UNCONFIRMED;
        }
        if (registration != bodyRegistration) return PreviewRenderer.DisplayKind.UNCONFIRMED;
        PreviewRenderer.DisplayKind displayed;
        try { displayed = capability.get(); }
        catch (RuntimeException unavailable) {
            if (registration == bodyRegistration) clearPreviewBody();
            return PreviewRenderer.DisplayKind.UNCONFIRMED;
        }
        if (registration != bodyRegistration) return PreviewRenderer.DisplayKind.UNCONFIRMED;
        if (!bodyPreviewCurrent()) {
            retireInvalidPreviewBody(registration);
            return PreviewRenderer.DisplayKind.UNCONFIRMED;
        }
        return registration == bodyRegistration && displayed != null ? displayed : PreviewRenderer.DisplayKind.UNCONFIRMED;
    }

    private boolean retainedBodyContextCurrent() {
        if (bodyPreview == null || bodyLifetime == null || !bodyLifetime.getAsBoolean()) return false;
        if (bodyGallery) {
            if (!galleryMainOpen() || bodyGeneration != state.galleryScreenGeneration
                    || !Objects.equals(bodySource, previewBodySource(bodyPreview))) return false;
            var source = bodyPreview.bodySource().orElse(null);
            if (source == null || source.accountEpoch() != importAccountEpoch
                    || source.worldEpoch() != importWorldEpoch || source.resourceEpoch() != importResourceEpoch
                    || source.screenGeneration() != state.galleryScreenGeneration || state.account == null
                    || !source.accountId().equals(state.account.accountId())) return false;
        } else if (!bodyProviders && editorFlow.editor() == null) return false;
        try { return Objects.equals(bodyIdentity, operations.sessionIdentity()); }
        catch (RuntimeException unavailable) { return false; }
    }

    private boolean reconcilePreviewBody() {
        Object registration = bodyRegistration;
        var previous = displayedBodyKind;
        var next = currentDisplayKind();
        if (bodyRegistration != null && registration != bodyRegistration) return false;
        if (next != PreviewRenderer.DisplayKind.UNCONFIRMED && bodyAccepted != null) {
            bodyAccepted.run();
            if (registration != bodyRegistration || !bodyPreviewCurrent() || registration != bodyRegistration) return false;
        }
        displayedBodyKind = next;
        boolean changed = previous != next;
        if (bodyGallery && bodyPreview != null) changed |= galleryFlow.acceptBody(bodyPreview, next);
        return changed;
    }
    private java.util.function.Supplier<com.naocraftlab.skins.client.PreviewAccessories> accessoryCapability;
    private java.util.function.Consumer<com.naocraftlab.skins.client.PreviewAccessories> accessoryCallback;
    private Object accessoryRegistration;
    private String accessorySource;
    private GameSessionTokenSource.SessionIdentity accessoryIdentity;
    private long accessoryGeneration;
    private boolean accessoryProviders;
    private boolean accessoryGallery;
    private boolean accessoryAwaitingProviderFrame;

    public java.util.function.Consumer<com.naocraftlab.skins.client.PreviewAccessories> observePreviewAccessories(
            ViewSpec.Preview preview,
            java.util.function.Supplier<com.naocraftlab.skins.client.PreviewAccessories> capability) {
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(capability, "capability");
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED) return ignored -> {};
        long generation = state.generation;
        long galleryGeneration = state.galleryScreenGeneration;
        Object previousRegistration = accessoryRegistration;
        observeImportIdentity();
        if (disposed || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED || state.generation != generation
                || state.galleryScreenGeneration != galleryGeneration
                || accessoryRegistration != null && accessoryRegistration != previousRegistration) return ignored -> {};
        boolean gallerySource = preview.bodySource().filter(s -> s.role() == ViewSpec.BodyRole.GALLERY_MAIN).isPresent();
        boolean providers = state.providersOpen || !state.providers.galleryAvailable();
        String source = previewAccessorySource(preview, gallerySource, providers);
        if (accessoryCapability == capability && Objects.equals(source, accessorySource) && accessoryPreviewCurrent()) return accessoryCallback;
        if (gallerySource ? !galleryMainOpen() || !galleryFlow.accessoryStillCurrent(preview)
                : !previewObserverAdmitted(preview)) return ignored -> {};
        boolean sameEditorInput = !gallerySource && !providers && !accessoryGallery && !accessoryProviders
                && Objects.equals(source, accessorySource) && accessoryContextCurrent();
        boolean providerRecomposition = providers && preview.nativeAccessories() && !Objects.equals(source, accessorySource);
        Object replaced = accessoryRegistration;
        boolean sameProviderInput = providers && (providerRecomposition || providerFlow.nativeAccessoryHandoffPending())
                && accessoryProviders && !accessoryGallery && accessoryPreview != null
                && numericFitDemand(preview).equals(numericFitDemand(accessoryPreview)) && accessoryPreviewCurrent();
        if (replaced != accessoryRegistration) return ignored -> {};
        boolean nativeRecomposition = sameProviderInput && providerRecomposition;
        Object registration = new Object();
        accessoryRegistration = registration;
        accessoryPreview = preview;
        accessoryCapability = capability;
        accessorySource = source;
        accessoryGeneration = previewScreenGeneration(galleryMainOpen(), providers);
        accessoryProviders = providers;
        accessoryGallery = galleryMainOpen();
        java.util.function.Consumer<com.naocraftlab.skins.client.PreviewAccessories> callback = value -> onClient(() -> {
            if (accessoryRegistration == registration) {
                accessoryAwaitingProviderFrame = false;
                reconcilePreviewAccessories();
            }
        });
        GameSessionTokenSource.SessionIdentity identity;
        try { identity = operations.sessionIdentity(); }
        catch (RuntimeException unavailable) { identity = null; }
        if (registration != accessoryRegistration) return callback;
        accessoryIdentity = identity;
        accessoryCallback = callback;
        if (providers) {
            boolean changed = nativeRecomposition && providerFlow.beginNativeAccessoryHandoff();
            if (!sameProviderInput && providerFlow.nativeAccessoryHandoffPending()) {
                changed |= providerFlow.acceptAccessories(com.naocraftlab.skins.client.PreviewAccessories.unavailable(
                        PreviewRenderer.LiveReason.LOADING));
            }
            accessoryAwaitingProviderFrame = (nativeRecomposition || sameProviderInput && accessoryAwaitingProviderFrame)
                    && providerFlow.nativeAccessoryHandoffPending();
            if (changed) publish();
            if (accessoryAwaitingProviderFrame || accessoryRegistration != registration) return callback;
        }
        reconcilePreviewAccessories(sameEditorInput);
        return callback;
    }

    private String previewAccessorySource(ViewSpec.Preview preview, boolean gallery, boolean providers) {
        if (gallery) return galleryFlow.accessoryInput();
        if (providers) return previewBodySource(preview);
        return "editor-accessories:" + editorFlow.editorPreviewLifetime() + ":" + importAccountEpoch + ":" + importWorldEpoch
                + ":" + importResourceEpoch + ":" + importEditLifetime + ":" + preview.imageRevision()
                + ":" + preview.skin() + ":" + preview.variant();
    }

    public void invalidatePreviewAccessories(
            java.util.function.Consumer<com.naocraftlab.skins.client.PreviewAccessories> registration) {
        onClient(() -> {
            if (registration == null || registration != accessoryCallback) return;
            boolean gallery = accessoryGallery;
            boolean hadGalleryAccessories = gallery && accessoryPreview != null;
            clearPreviewAccessories();
            var unavailable = com.naocraftlab.skins.client.PreviewAccessories.unavailable(
                    PreviewRenderer.LiveReason.LIVE_UNAVAILABLE);
            boolean changed = hadGalleryAccessories;
            if (!gallery) {
                changed |= providerFlow.acceptAccessories(unavailable);
                changed |= editorFlow.acceptAccessories(unavailable);
            }
            if (changed && !disposed && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED) publish();
        });
    }

    private void clearPreviewAccessories() {
        clearPreviewAccessories(false);
    }

    private void clearPreviewAccessories(boolean preserveGalleryKnowledge) {
        if (preserveGalleryKnowledge) galleryFlow.clearAccessoryObservation();
        else galleryFlow.clearAccessories();
        accessoryRegistration = null;
        accessoryCallback = null;
        accessoryCapability = null;
        accessoryPreview = null;
        accessorySource = null;
        accessoryIdentity = null;
        accessoryAwaitingProviderFrame = false;
    }

    private boolean accessoryPreviewCurrent() {
        Object registration = accessoryRegistration;
        var identity = accessoryIdentity;
        if (!accessoryContextCurrent()) return false;
        try {
            var currentIdentity = operations.sessionIdentity();
            return registration == accessoryRegistration && Objects.equals(identity, currentIdentity) && accessoryContextCurrent();
        } catch (RuntimeException unavailable) { return false; }
    }

    private boolean accessoryContextCurrent() {
        return !disposed && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED && !destinationLoading()
                && accessoryGeneration == previewScreenGeneration(accessoryGallery, accessoryProviders) && accessoryPreview != null
                && Objects.equals(accessorySource, previewAccessorySource(accessoryPreview, accessoryGallery, accessoryProviders))
                && accessoryProviders == (state.providersOpen || !state.providers.galleryAvailable())
                && accessoryGallery == galleryMainOpen()
                && (accessoryProviders ? !providerFlow.providerAdding() && providerFlow.previewStillCurrent(accessoryPreview)
                        : accessoryGallery ? galleryMainOpen() && galleryFlow.accessoryStillCurrent(accessoryPreview)
                                : editorFlow.editorPreviewStillCurrent(accessoryPreview));
    }

    private void reconcilePreviewAccessories() {
        reconcilePreviewAccessories(true);
    }

    private void reconcilePreviewAccessories(boolean sameEditorInput) {
        Object registration = accessoryRegistration;
        var capability = accessoryCapability;
        if (capability == null) return;
        boolean providers = accessoryProviders;
        boolean gallery = accessoryGallery;
        var preview = accessoryPreview;
        var value = com.naocraftlab.skins.client.PreviewAccessories.unavailable(PreviewRenderer.LiveReason.LOADING);
        boolean current = accessoryPreviewCurrent();
        if (registration != accessoryRegistration) return;
        if (current && accessoryAwaitingProviderFrame && skinExtensionEnvironment.cpmPresent()) return;
        if (current && skinExtensionEnvironment.cpmPresent()) {
            try { value = Objects.requireNonNull(capability.get()); }
            catch (RuntimeException unavailable) { current = false; }
            if (registration != accessoryRegistration) return;
            current &= accessoryPreviewCurrent();
            if (registration != accessoryRegistration) return;
        }
        if (!current) {
            clearPreviewAccessories(gallery);
            value = com.naocraftlab.skins.client.PreviewAccessories.unavailable(PreviewRenderer.LiveReason.LOADING);
        }
        boolean retiredKnowledge = gallery && !skinExtensionEnvironment.cpmPresent() && galleryFlow.clearAccessoryKnowledge();
        boolean changed = gallery ? current && galleryFlow.acceptAccessories(preview, value)
                : providers ? providerFlow.acceptAccessories(value, current && preview.nativeAccessories()
                        && skinExtensionEnvironment.cpmPresent())
                        : editorFlow.acceptAccessories(value, current && skinExtensionEnvironment.cpmPresent() && sameEditorInput);
        changed |= retiredKnowledge;
        if (changed && !disposed) publish();
    }

    public ViewSpec view(int width, int height, int mouseX, int mouseY) {
        return viewInternal(width, height, mouseX, mouseY);
    }

    public ViewSpec view(
            int width,
            int height,
            int mouseX,
            int mouseY,
            ViewChromeMetrics chromeMetrics) {
        viewChromeMetrics = Objects.requireNonNull(chromeMetrics, "chromeMetrics");
        return viewInternal(width, height, mouseX, mouseY);
    }

    private ViewSpec viewInternal(int width, int height, int mouseX, int mouseY) {
        ensureNotDisposed();
        if (clientExecutor.isClientThread()) catalogImportFlow.servicePublicationDeadline();
        viewportWidth = width;
        viewportHeight = height;
        reconcilePreviewBody();
        reconcilePreviewAccessories();
        if (destinationLoading()) {
            return new ViewSpec("loading", UiMessage.info("nclskins.title"), width, height,
                    List.of(), List.of(new ViewSpec.Text("destination.loading",
                            new Bounds(8, Math.max(0, height / 2 - 5), Math.max(1, width - 16), 10),
                            UiMessage.info("nclskins.status.loading"), ViewSpec.Text.Alignment.CENTER)),
                    List.of(), List.of(), Optional.empty());
        }
        if (state.providersOpen || !state.providers.galleryAvailable()) return withPreferenceFeedback(presentProvider(width, height));
        if (editorFlow.editor() != null) return presentEditor(width, height);
        if (catalogImportFlow.externalImport() != null || catalogImportFlow.addSource() != null) return presentCatalogImport(width, height);
        return withPreferenceFeedback(withRuntimeFocus(galleryView(width, height, mouseX, mouseY)));
    }

    private ViewSpec withPreferenceFeedback(ViewSpec view) {
        return state.status.equals(UiMessage.error("nclskins.error.save"))
                ? PlayerAppearanceStage.withError(view, state.status, textResolver) : view;
    }

    private ViewSpec withRuntimeFocus(ViewSpec view) {
        if ("gallery".equals(view.screenId()) && Objects.equals(galleryCapeFocusScope, galleryFlow.capeFocusScope())) {
            String previous = "gallery".equals(runtimeFocusScreenId) ? runtimeFocusWidgetId : acknowledgedGalleryCapeFocus;
            if (previous != null && view.navigationNode(previous).isEmpty()) {
                var replacement = galleryFlow.capeFocusTarget(previous).filter(id -> !id.equals(previous))
                        .flatMap(view::navigationNode).filter(ViewSpec.NavigationNode::enabled);
                if (replacement.isPresent()) {
                    var node = replacement.orElseThrow();
                    requestRuntimeFocus("gallery", node.id());
                    runtimeFocusTabOrder = node.tabOrder();
                    var offset = ViewNavigationPolicy.ensureVisibleOffset(view, node);
                    if (offset.isPresent()) {
                        applyNavigationScroll(node, offset.orElseThrow());
                        return viewInternal(view.width(), view.height(), 0, 0);
                    }
                }
            }
        }
        if ("gallery".equals(view.screenId()) && view.screenId().equals(runtimeFocusScreenId)
                && runtimeFocusWidgetId != null && runtimeFocusTabOrder >= 0
                && view.navigationNode(runtimeFocusWidgetId).filter(ViewSpec.NavigationNode::enabled).isEmpty()) {
            int previousOrder = runtimeFocusTabOrder;
            var nearest = view.navigationNodes().stream().filter(ViewSpec.NavigationNode::enabled)
                    .filter(node -> node.tabOrder() >= 0)
                    .min(java.util.Comparator.comparingInt((ViewSpec.NavigationNode node) -> Math.abs(node.tabOrder() - previousOrder))
                            .thenComparingInt(ViewSpec.NavigationNode::documentOrder));
            if (nearest.isEmpty()) clearRuntimeFocus(view.screenId());
            else {
                var node = nearest.orElseThrow();
                requestRuntimeFocus(view.screenId(), node.id());
                runtimeFocusTabOrder = node.tabOrder();
                var offset = ViewNavigationPolicy.ensureVisibleOffset(view, node);
                if (offset.isPresent()) {
                    applyNavigationScroll(node, offset.orElseThrow());
                    return viewInternal(view.width(), view.height(), 0, 0);
                }
            }
        }
        if (runtimeFocusWidgetId != null
                && (runtimeFocusWidgetId.startsWith("editor.cape_item.CPM.")
                    || runtimeFocusWidgetId.equals("editor.cape_header.EMBEDDED")
                    || runtimeFocusWidgetId.startsWith("providers.") && runtimeFocusWidgetId.endsWith(".CPM"))
                && view.widget(runtimeFocusWidgetId).isEmpty() && view.navigationNode(runtimeFocusWidgetId).isEmpty())
            clearRuntimeFocus(view.screenId());
        if (!view.screenId().equals(runtimeFocusScreenId) || runtimeFocusWidgetId == null) {
            return view;
        }
        return view.withFocusRequest(Optional.of(
                new ViewSpec.FocusRequest(runtimeFocusWidgetId, runtimeFocusToken)));
    }

    public void acknowledgeViewRendered(ViewSpec renderedView) {
        Objects.requireNonNull(renderedView, "renderedView");
        if (disposed
                || !"gallery".equals(renderedView.screenId())
                || renderedView.texts().stream().noneMatch(text ->
                text.id().equals("gallery.offline")
                        && text.message().equals(
                        UiMessage.info("nclskins.session.connecting")))) {
            return;
        }
        onClient(this::acknowledgeSessionRetryFeedbackRendered);
    }

    public void acknowledgeFocusApplied(
            String screenId, ViewSpec.FocusRequest appliedRequest) {
        Objects.requireNonNull(screenId, "screenId");
        Objects.requireNonNull(appliedRequest, "appliedRequest");
        if (!disposed
                && screenId.equals(runtimeFocusScreenId)
                && appliedRequest.token() == runtimeFocusToken
                && appliedRequest.widgetId().equals(runtimeFocusWidgetId)) {
            acknowledgedGalleryCapeFocus = screenId.equals("gallery") && appliedRequest.widgetId().startsWith("gallery.inspect.")
                    ? appliedRequest.widgetId() : null;
            runtimeFocusScreenId = null;
            runtimeFocusWidgetId = null;
        }
    }

    public Optional<CurrentPlayerAppearanceSource.PlayerAppearance> previewPlayerAppearance(ViewSpec.Preview preview) {
        if (preview.imageRevision().equals("provider:default")) {
            return currentAppearanceSource.map(CurrentPlayerAppearanceSource::defaultPlayerAppearance);
        }
        return currentPlayerAppearance();
    }

    public boolean previewCapeGlint(ViewSpec.Preview preview) {
        Objects.requireNonNull(preview, "preview");
        if (!state.providersOpen || preview.capeId().isEmpty()) return false;
        String capeId = preview.capeId().orElseThrow();
        BuiltinProvider selected = providerFlow.inspectedCapeSource().orElseGet(() ->
                state.providers.cape().resolve().map(com.naocraftlab.skins.core.provider.ProviderChannel.Resolved::provider)
                        .orElse(null));
        ProviderCape cape = state.providers.cape().minecraftcapes().value();
        return selected == BuiltinProvider.MINECRAFTCAPES && cape != null && cape.capeGlint()
                && cape.textureCacheKey() != null
                && capeId.equals("provider:cape:" + cape.textureCacheKey());
    }

    public String previewCapeSurfaceKey(ViewSpec.Preview preview) {
        Objects.requireNonNull(preview, "preview");
        UUID accountId = state.account == null ? currentSessionAccountId() : state.account.accountId();
        String key = ViewHostPolicy.playerCapeKey(preview,
                Objects.requireNonNull(accountId, "preview account"));
        return preview.id().equals("gallery.preview") && preview.capeId().isPresent()
                ? key + ":" + preview.capeId().orElseThrow() : key;
    }

    public String previewDecorationCapeSurfaceKey(ViewSpec.IconDecoration decoration) {
        Objects.requireNonNull(decoration, "decoration");
        UUID accountId = state.account == null ? currentSessionAccountId() : state.account.accountId();
        return ViewHostPolicy.decorationCapeKey(decoration,
                Objects.requireNonNull(accountId, "preview account"));
    }

    public Optional<CurrentPlayerAppearanceSource.PlayerAppearance> currentPlayerAppearance() {
        ensureNotDisposed();
        if (!clientExecutor.isClientThread()) {
            throw new IllegalStateException("Current player appearance is client-thread-only");
        }
        try {
            return currentAppearanceSource.map(CurrentPlayerAppearanceSource::currentPlayerAppearance);
        } catch (RuntimeException unavailableAppearance) {
            diagnose(DiagnosticEvent.CLIENT_CURRENT_APPEARANCE_FAILED, unavailableAppearance);
            return Optional.empty();
        }
    }

    public Optional<PreviewRenderer.PreviewAppearance> menuPreviewAppearance() {
        Optional<CurrentPlayerAppearanceSource.PlayerAppearance> current = currentPlayerAppearance();
        if (current.isEmpty() || outerLayerVisibilityController.isEmpty()) {
            return Optional.empty();
        }
        try {
            var appearance = current.orElseThrow();
            Optional<TextureRegistry.TextureHandle> cape = appearance.cape();
            boolean hasElytra = true;
            boolean capeGlint = false;
            boolean nativeAccessories = false;
            boolean nativeCape = false;
            com.naocraftlab.skins.client.CapeAssetOwner capeAssetOwner = null;
            try {
                var identity = operations.sessionIdentity();
                var resolved = CapeProjection.resolveSelf(identity.profileId(), identity.profileName());
                if (resolved.isPresent()) {
                    var result = resolved.orElseThrow();
                    cape = Optional.ofNullable(result.capeLocation())
                            .map(location -> new TextureRegistry.TextureHandle(location, 64, 32));
                    hasElytra = result.hasElytra();
                    capeGlint = result.capeGlint();
                    nativeAccessories = result.nativeCape() || result.nativeElytra();
                    nativeCape = result.nativeCape();
                    capeAssetOwner = result.capeAssetOwner();
                }
            } catch (RuntimeException unavailableIdentity) {
                diagnose(DiagnosticEvent.CLIENT_CURRENT_APPEARANCE_FAILED, unavailableIdentity);
            }
            return Optional.of(new PreviewRenderer.PreviewAppearance(
                    appearance.skin(),
                    appearance.model(),
                    cape,
                    cape.isPresent() || nativeCape ? PreviewRenderer.CapeMode.CAPE
                            : nativeAccessories ? PreviewRenderer.CapeMode.ELYTRA : PreviewRenderer.CapeMode.OFF,
                    outerLayerVisibilityController.orElseThrow().current(), hasElytra,
                    capeGlint, nativeAccessories,
                    com.naocraftlab.skins.client.TextureUseValidity.INVALID, capeAssetOwner));
        } catch (RuntimeException unavailableAppearance) {
            diagnose(DiagnosticEvent.CLIENT_CURRENT_APPEARANCE_FAILED, unavailableAppearance);
            return Optional.empty();
        }
    }

    public void dispatchWidget(String widgetId) {
        dispatchWidget(widgetId, false, InteractionOrigin.PROGRAMMATIC);
    }

    public void dispatchWidget(String widgetId, boolean reverse) {
        dispatchWidget(widgetId, reverse, InteractionOrigin.PROGRAMMATIC);
    }

    public void dispatchWidget(
            String widgetId, boolean reverse, InteractionOrigin origin) {
        Objects.requireNonNull(widgetId, "widgetId");
        Objects.requireNonNull(origin, "origin");
        onClient(() -> dispatchWidgetOnClient(widgetId, reverse, origin));
    }

    public boolean dispatchNavigation(
            ViewSpec.NavigationCommand command, String focusedWidgetId) {
        Objects.requireNonNull(command, "command");
        ensureNotDisposed();
        if (!clientExecutor.isClientThread()) {
            throw new IllegalStateException("UI navigation is client-thread-only");
        }
        clearFileImportError();
        ViewSpec current = view(viewportWidth, viewportHeight, 0, 0);
        if (command == ViewSpec.NavigationCommand.ACTIVATE) {
            Optional<String> action = ViewNavigationPolicy.activationAction(
                    current, focusedWidgetId);
            if (action.isEmpty()) {
                return false;
            }
            dispatchWidgetOnClient(
                    action.orElseThrow(), false, InteractionOrigin.KEYBOARD);
            return true;
        }
        Optional<ViewSpec.NavigationNode> target = command == ViewSpec.NavigationCommand.TAB_FORWARD
                && "editor.cape_disclosure".equals(focusedWidgetId)
                ? visibleCapeEntryTarget(current).or(() -> ViewNavigationPolicy.target(current, focusedWidgetId, command))
                : ViewNavigationPolicy.target(current, focusedWidgetId, command);
        if (target.isEmpty()) {
            return false;
        }
        ViewSpec.NavigationNode node = target.orElseThrow();

        ViewSpec.NavigationNode focusTarget = node;
        if ("gallery".equals(current.screenId())) galleryFlow.uiIntentChanged();
        if ("gallery".equals(current.screenId())
                && node.pattern() == ViewSpec.NavigationPattern.GRID) {
            galleryFlow.focusCard(node.id());
        }
        boolean tab = command == ViewSpec.NavigationCommand.TAB_FORWARD || command == ViewSpec.NavigationCommand.TAB_BACKWARD;
        if (!tab || !ViewNavigationPolicy.viewportTab(node)) {
            ViewNavigationPolicy.ensureVisibleOffset(current, node)
                    .ifPresent(offset -> applyNavigationScroll(focusTarget, offset));
        }
        requestRuntimeFocus(current.screenId(), node.id());
        runtimeFocusTabOrder = node.tabOrder();
        publish();
        return true;
    }

    private static Optional<ViewSpec.NavigationNode> visibleCapeEntryTarget(ViewSpec view) {
        return view.scrollSurface("editor.capes").flatMap(surface -> view.navigationNodes().stream()
                .filter(ViewSpec.NavigationNode::enabled)
                .filter(node -> node.surfaceId().filter(surface.id()::equals).isPresent())
                .filter(node -> node.pattern() == ViewSpec.NavigationPattern.GRID)
                .filter(node -> node.bounds().bottom() > surface.viewport().y()
                        && node.bounds().y() < surface.viewport().bottom())
                .min(java.util.Comparator.comparingInt(ViewSpec.NavigationNode::tabOrder)));
    }

    private void requestRuntimeFocus(String screenId, String widgetId) {
        acknowledgedGalleryCapeFocus = null;
        galleryCapeFocusScope = "gallery".equals(screenId) && widgetId.startsWith("gallery.inspect.")
                ? galleryFlow.capeFocusScope() : null;
        if ("add_source".equals(screenId) && catalogImportFlow.rememberChooserFocus(widgetId)) {
            clearRuntimeFocus(screenId);
            return;
        }
        runtimeFocusToken = Math.max(1, runtimeFocusToken + 1);
        runtimeFocusScreenId = Objects.requireNonNull(screenId, "screenId");
        runtimeFocusWidgetId = Objects.requireNonNull(widgetId, "widgetId");
        runtimeFocusTabOrder = -1;
    }

    private void clearRuntimeFocus(String screenId) {
        if (screenId.equals("gallery")) {
            acknowledgedGalleryCapeFocus = null;
            galleryCapeFocusScope = null;
        }
        if (Objects.equals(runtimeFocusScreenId, screenId)) {
            runtimeFocusScreenId = null;
            runtimeFocusWidgetId = null;
        }
    }

    private void applyNavigationScroll(ViewSpec.NavigationNode node, double offsetPixels) {
        String surfaceId = node.surfaceId().orElse(null);
        if ("gallery.cards".equals(surfaceId)) {
            double bounded = Math.max(0.0, Math.min(galleryMaximum(), offsetPixels));
            galleryFlow.navigateToOffset(bounded);
        } else if ("gallery.stage".equals(surfaceId) && galleryMainOpen()) {
            galleryFlow.scrollStageTo(galleryView(viewportWidth, viewportHeight, 0, 0), offsetPixels);
        } else if (("add.catalog".equals(surfaceId) || "add.import".equals(surfaceId))
                && catalogImportFlow.addSource() != null) {
            catalogImportFlow.addSourceSurface().filter(surface -> surface.id().equals(surfaceId))
                    .ifPresent(surface -> catalogImportFlow.navigateToOffset((int) Math.max(0,
                            Math.min(surface.maximumPixels(), Math.round(offsetPixels)))));
        } else if ("providers.chooser".equals(surfaceId) && providerFlow.providerAdding()) {
            providerFlow.scrollChooserTo(Math.max(0, offsetPixels));
        } else if ("providers.rows".equals(surfaceId) && !providerFlow.providerAdding()) {
            providerFlow.scrollRowsTo(Math.max(0, offsetPixels));
        } else if ("external.review".equals(surfaceId)
                && catalogImportFlow.externalImport() != null
                && catalogImportFlow.externalImport().review().isPresent()) {
            catalogImportFlow.scrollReviewTo(Math.max(0, (int) Math.round(offsetPixels)));
        } else if ("editor.models".equals(surfaceId) && editorFlow.editor() != null) {
            editorFlow.navigateModelsTo(offsetPixels);
        } else if ("editor.capes".equals(surfaceId) && editorFlow.editor() != null) {
            editorFlow.navigateCapesTo(offsetPixels);
        }
    }

    public void dispatchText(String widgetId, String value) {
        Objects.requireNonNull(widgetId, "widgetId");
        Objects.requireNonNull(value, "value");
        onClient(() -> {
            clearFileImportError();
            if ("gallery.search".equals(widgetId)
                    && editorFlow.editor() == null
                    && catalogImportFlow.addSource() == null) {
                if (galleryFlow.galleryQuery().equals(value)) {
                    return;
                }
                galleryFlow.search(value);
                publish();
            } else if ("editor.cape_search".equals(widgetId)
                    && editorFlow.editor() != null && editorFlow.editor().capeCatalog() != null) {
                updateEditor(editor -> editor.withCapeCatalog(editor.capeCatalog().withQuery(value)));
                editorFlow.resetCapeSearchScroll();
            } else if ("editor.cape_action.name".equals(widgetId)
                    && editorFlow.editor() != null && editorFlow.editor().capeCatalog() != null) {
                updateEditor(editor -> editor.withCapeCatalog(editor.capeCatalog().rename(value)));
            } else if ("editor.name".equals(widgetId) && editorFlow.editor() != null) {
                if (editorFlow.editor().name().equals(value)) {
                    return;
                }
                editorFlow.renameDraft(value);
                publish();
            } else if ("add.catalog.search".equals(widgetId)
                    && catalogImportFlow.addSource() != null) {
                if (catalogImportFlow.addSource().query().equals(value)) {
                    return;
                }
                catalogImportFlow.searchCatalog(value);
                resetAddSourceScroll();
                publish();
            } else if ("add.catalog.rename.name".equals(widgetId)
                    && catalogImportFlow.personalRenameHash() != null) {
                if (catalogImportFlow.personalRenameValue().equals(value)) {
                    return;
                }
                catalogImportFlow.editPersonalSkinName(value);
                publish();
            } else if ("add.player.input".equals(widgetId) && catalogImportFlow.addSource() != null) {
                if (catalogImportFlow.addSource().playerInput().equals(value)) {
                    return;
                }
                catalogImportFlow.editPlayerInput(value);
                publish();
            } else if ("add.url.input".equals(widgetId) && catalogImportFlow.addSource() != null) {
                if (catalogImportFlow.addSource().urlInput().equals(value)) {
                    return;
                }
                catalogImportFlow.editUrlInput(value);
                publish();
            }
        });
    }

    public void pointerFocusChanged() {
        onClient(() -> {
            if (!disposed) clearRuntimeFocus("gallery");
        });
    }

    public void pointerPressed(double mouseX, double mouseY, int button) {
        onClient(() -> {
            clearRuntimeFocus("gallery");
            clearFileImportError();
            if (editorFlow.editor() != null && editorFlow.editor().capeCatalog() != null && editorFlow.editor().capeCatalog().importError() != null) {
                editorFlow.clearCapeImportError();
                publish();
            }
            if (button != 0 || state.busy) {
                return;
            }
            if (state.providersOpen || !state.providers.galleryAvailable()) {
                if (providerFlow.providerAdding()) return;
                ViewSpec providerView = viewInternal(viewportWidth, viewportHeight, (int) mouseX, (int) mouseY);
                Optional<ViewSpec.Scrollbar> rowsScrollbar = providerView.scrollbar()
                        .filter(scrollbar -> scrollbar.track().contains(mouseX, mouseY));
                if (rowsScrollbar.isPresent()) {
                    ViewSpec.Scrollbar scrollbar = rowsScrollbar.orElseThrow();
                    providerFlow.grabScrollbar(scrollbar, mouseX, mouseY);
                    setProviderRowsFromScrollbar(scrollbar, mouseY - providerFlow.providerRowsScrollbarGrabOffset());
                    return;
                }
                providerFlow.beginPreviewRotation(mouseX, mouseY);
                publish();
                return;
            }
            if (editorFlow.editor() != null) {
                ViewSpec editorView = editorFlow.editor().present(
                        viewportWidth, viewportHeight, editorFlow.editorCapeScrollPosition(), editorFlow.editorModelScrollPosition(),
                        viewChromeMetrics);
                Optional<ViewSpec.Scrollbar> capeScrollbar = editorView.scrollbar()
                        .filter(scrollbar -> scrollbar.orientation()
                                == ViewSpec.Scrollbar.Orientation.VERTICAL)
                        .filter(scrollbar -> scrollbar.track().contains(mouseX, mouseY));
                if (capeScrollbar.isPresent()) {
                    ViewSpec.Scrollbar scrollbar = capeScrollbar.orElseThrow();
                    editorFlow.grabScrollbar(scrollbar, mouseX, mouseY);
                    setEditorContentPosition(editorPositionFromScrollbar(
                            viewportWidth,
                            viewportHeight,
                            mouseY - editorFlow.editorScrollbarGrabOffset()));
                    return;
                }
                Bounds previewBounds = editorView
                        .previews()
                        .get(0)
                        .anchorBounds();
                editorFlow.beginPreviewRotation(previewBounds, mouseX, mouseY);
                publish();
                return;
            }
            if (catalogImportFlow.addSource() != null) {
                ViewSpec addSource = catalogImportFlow.presentCatalogImport(viewportWidth, viewportHeight);
                addSource.scrollbar().ifPresent(scrollbar -> {
                    if (scrollbar.orientation() != ViewSpec.Scrollbar.Orientation.VERTICAL
                            || !scrollbar.track().contains(mouseX, mouseY)) {
                        return;
                    }
                    catalogImportFlow.grabScrollbar(scrollbar, mouseX, mouseY);
                    catalogImportFlow.setAddSourceFromScrollbar(scrollbar,
                            mouseY - catalogImportFlow.addSourceScrollbarGrabOffset());
                });
                return;
            }
            ViewSpec gallery = galleryView(
                    viewportWidth, viewportHeight, (int) mouseX, (int) mouseY);
            galleryFlow.beginPreviewRotation(gallery, mouseX, mouseY);
            var stageBar=ViewHostPolicy.scrollbar(gallery,"gallery.stage").filter(bar -> bar.track().contains(mouseX,mouseY));
            if (stageBar.isPresent()) {
                galleryFlow.grabStageScrollbar(gallery,stageBar.orElseThrow(),mouseX,mouseY);
                return;
            }
            gallery.scrollbar().ifPresent(scrollbar -> {
                if (!scrollbar.track().contains(mouseX, mouseY)) {
                    return;
                }
                boolean grabbedThumb = galleryFlow.grabScrollbar(scrollbar, mouseX, mouseY);
                if (!grabbedThumb) {
                    setGalleryPosition(galleryFlow.positionFromScrollbar(
                            mouseY - galleryFlow.galleryScrollbarGrabOffset()));
                }
            });
        });
    }

    public void pointerDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        onClient(() -> {
            if (button != 0) {
                return;
            }
            if (galleryMainOpen() && galleryFlow.dragPreview(deltaX, deltaY)) {
                publish();
                return;
            }
            if (providerFlow.draggingProviderRowsScrollbar()) {
                viewInternal(viewportWidth, viewportHeight, (int) mouseX, (int) mouseY).scrollbar()
                        .ifPresent(scrollbar -> setProviderRowsFromScrollbar(scrollbar,
                                mouseY - providerFlow.providerRowsScrollbarGrabOffset()));
            } else if (providerFlow.providerPreview().rotating()) {
                providerFlow.dragPreview(deltaX, deltaY);
                publish();
            } else if (editorFlow.draggingEditorScrollbar() && editorFlow.editor() != null) {
                setEditorContentPosition(editorPositionFromScrollbar(
                        viewportWidth,
                        viewportHeight,
                        mouseY - editorFlow.editorScrollbarGrabOffset()));
            } else if (editorFlow.editor() != null && editorFlow.editor().preview().rotating()) {
                editorFlow.dragPreview(deltaX, deltaY);
                publish();
            } else if (catalogImportFlow.draggingAddSourceScrollbar()
                    && catalogImportFlow.addSource() != null) {
                catalogImportFlow.presentCatalogImport(viewportWidth, viewportHeight).scrollbar()
                        .ifPresent(scrollbar -> catalogImportFlow.setAddSourceFromScrollbar(scrollbar,
                                mouseY - catalogImportFlow.addSourceScrollbarGrabOffset()));
            } else if (galleryFlow.draggingGalleryScrollbar()) {
                galleryFlow.dragScrollbar(galleryView(viewportWidth,viewportHeight,(int)mouseX,(int)mouseY),mouseY);
            }
        });
    }

    public void pointerReleased(int button) {
        pointerReleased(Double.NaN, Double.NaN, button);
    }

    public void pointerReleased(double mouseX, double mouseY, int button) {
        onClient(() -> {
            if (button != 0) {
                return;
            }
            providerFlow.endPreviewRotation();
            providerFlow.releaseScrollbar();
            galleryFlow.releaseScrollbar();
            galleryFlow.endPreviewRotation();
            editorFlow.releaseScrollbar();
            catalogImportFlow.releaseScrollbar();
            if (editorFlow.editor() != null && editorFlow.editor().preview().rotating()) {
                editorFlow.endPreviewRotation();
                publish();
            }
        });
    }

    public void pointerScrolled(
            double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        onClient(() -> {
            if (state.providersOpen || !state.providers.galleryAvailable()) {
                if (providerFlow.providerAdding()) return;
                ViewSpec providerView = viewInternal(viewportWidth, viewportHeight, (int) mouseX, (int) mouseY);
                ViewSpec.ScrollSurface rows = providerView.scrollSurface("providers.rows").orElse(null);
                double amount = dominantScrollAmount(horizontalAmount, verticalAmount);
                if (rows != null && rows.viewport().contains(mouseX, mouseY) && amount != 0.0) {
                    providerFlow.scrollRowsTo(Math.max(0, Math.min(rows.maximumPixels(),
                            rows.offsetPixels() - amount * WHEEL_SCROLL_PIXELS)));
                    publish();
                    return;
                }
                providerFlow.scrollPreview(mouseX, mouseY, verticalAmount);
                publish();
                return;
            }
            if (editorFlow.editor() != null) {
                ViewSpec editorView = editorFlow.editor().present(
                        viewportWidth, viewportHeight, editorFlow.editorCapeScrollPosition(), editorFlow.editorModelScrollPosition(),
                        viewChromeMetrics);
                boolean editorGallery = editorView.clipRegions().stream()
                        .filter(region -> region.id().equals("editor.capes") || region.id().equals("editor.models"))
                        .map(ViewSpec.ClipRegion::bounds)
                        .anyMatch(bounds -> bounds.contains(mouseX, mouseY));
                double amount = dominantScrollAmount(horizontalAmount, verticalAmount);
                if (editorGallery && amount != 0.0) {
                    queueEditorContentScroll(-amount * WHEEL_SCROLL_PIXELS);
                    return;
                }
                if (!PointerRouting.interactivePreview(editorView, mouseX, mouseY)) return;
                Bounds previewBounds = editorView
                        .previews()
                        .get(0)
                        .anchorBounds();
                PreviewInteractionModel changed = editorFlow.editor().preview()
                        .scroll(previewBounds, mouseX, mouseY, verticalAmount);
                if (changed != editorFlow.editor().preview()) {
                    editorFlow.acceptScrolledPreview(changed);
                    publish();
                }
                return;
            }
            if (catalogImportFlow.externalImport() != null && catalogImportFlow.externalImport().review().isPresent()) {
                ViewSpec reviewView = view(
                        viewportWidth, viewportHeight, (int) mouseX, (int) mouseY);
                double amount = dominantScrollAmount(horizontalAmount, verticalAmount);
                if (amount != 0.0
                        && PointerRouting.clipRegion(
                        reviewView,
                        "external.review.viewport",
                        mouseX,
                        mouseY)) {
                    ExternalImportModel.ReviewState review =
                            catalogImportFlow.externalImport().review().orElseThrow();
                    catalogImportFlow.scrollReviewTo(Math.max(0, review.scrollOffset() - (int) Math.round(amount * 32.0)));
                    publish();
                }
                return;
            }
            if (catalogImportFlow.addSource() != null) {
                ViewSpec addSourceView = view(
                        viewportWidth, viewportHeight, (int) mouseX, (int) mouseY);
                if (addSourceView.scrollSurfaces().stream()
                        .filter(surface -> surface.id().equals("add.catalog") || surface.id().equals("add.import"))
                        .anyMatch(surface -> surface.viewport().contains(mouseX, mouseY))
                        && (verticalAmount != 0.0 || horizontalAmount != 0.0)) {
                    double amount = verticalAmount != 0.0 ? verticalAmount : horizontalAmount;
                    queueAddSourceScroll(-amount * 32.0);
                }
                return;
            }
            if (!galleryMainOpen() || state.busy) return;
            var gallery = galleryView(viewportWidth, viewportHeight, (int) mouseX, (int) mouseY);
            double amount = dominantScrollAmount(horizontalAmount, verticalAmount);
            if (gallery.scrollSurface("gallery.stage").orElseThrow().viewport().contains(mouseX, mouseY)
                    || PointerRouting.interactivePreview(gallery,mouseX,mouseY)) {
                galleryFlow.scrollPreview(gallery, mouseX, mouseY, verticalAmount, -amount * WHEEL_SCROLL_PIXELS);
            } else if (gallery.scrollSurface("gallery.cards").orElseThrow().viewport().contains(mouseX, mouseY) && amount != 0.0) {
                queueGalleryScroll(-amount * WHEEL_SCROLL_PIXELS);
            }
        });
    }

    public void nativeScrollPositionChanged(String surfaceId, double offsetPixels) {
        Objects.requireNonNull(surfaceId, "surfaceId");
        if (!Double.isFinite(offsetPixels)) {
            throw new IllegalArgumentException("native scroll position must be finite");
        }
        onClient(() -> {
            switch (surfaceId) {
                case "gallery.stage" -> {
                    if (!galleryMainOpen() || state.busy) return;
                    galleryFlow.scrollStageTo(galleryView(viewportWidth, viewportHeight, 0, 0), offsetPixels);
                }
                case "gallery.cards" -> {
                    if (editorFlow.editor() != null || catalogImportFlow.addSource() != null) {
                        return;
                    }
                    setGalleryPosition(offsetPixels);
                }
                case "add.catalog", "add.import" -> {
                    if (editorFlow.editor() != null || catalogImportFlow.addSource() == null) {
                        return;
                    }
                    catalogImportFlow.addSourceSurface().filter(surface -> surface.id().equals(surfaceId))
                            .ifPresent(surface -> setAddSourceOffset((int) Math.max(0,
                                    Math.min(surface.maximumPixels(), Math.round(offsetPixels)))));
                }
                case "providers.chooser" -> {
                    if (!providerFlow.providerAdding()) return;
                    providerFlow.scrollChooserTo(offsetPixels);
                    publish();
                }
                case "providers.rows" -> {
                    if (providerFlow.providerAdding() || !(state.providersOpen || !state.providers.galleryAvailable())) return;
                    providerFlow.scrollRowsTo(Math.max(0, offsetPixels));
                    publish();
                }
                case "external.review" -> {
                    if (catalogImportFlow.externalImport() == null || catalogImportFlow.externalImport().review().isEmpty()) {
                        return;
                    }
                    catalogImportFlow.scrollReviewTo(Math.max(0, (int) Math.round(offsetPixels)));
                    publish();
                }
                case "editor.models" -> {
                    if (editorFlow.editor() == null || editorFlow.editor().selectedEditorTab() != EditorTab.APPEARANCE) {
                        return;
                    }
                    setEditorContentPosition(offsetPixels);
                }
                case "editor.capes" -> {
                    if (editorFlow.editor() == null || editorFlow.editor().selectedEditorTab() != EditorTab.CAPE) {
                        return;
                    }
                    setEditorContentPosition(offsetPixels);
                }
                default -> {

                }
            }
        });
    }

    private void setProviderRowsFromScrollbar(ViewSpec.Scrollbar scrollbar, double thumbY) {
        providerFlow.setProviderRowsFromScrollbar(scrollbar, thumbY);
    }

    public CompletableFuture<Optional<byte[]>> loadSkinPreview(SkinReference reference) {
        Objects.requireNonNull(reference, "reference");
        if (reference.optionalAssetId().isEmpty()) {
            return previewAssets.publishPreview(Optional.empty());
        }
        UUID skinId = reference.assetId();
        return previewAssets.requestPreview(
                "skin:" + skinId,
                () -> Optional.of(operations.loadSkinPreview(skinId)));
    }

    public CompletableFuture<Optional<byte[]>> loadSkinPreview(ViewSpec.Preview preview) {
        Objects.requireNonNull(preview, "preview");
        if (preview.imageRevision().startsWith("provider:skin:")) {
            return loadProviderTexture(new ViewSpec.ProviderTexture(preview.imageRevision().substring(14), true, false));
        }
        PresetEditorModel editor = editorFlow.editor();
        if (preview.ownedPng() && (disposed || editor == null || editor.png().isEmpty()
                || !editorPreviewStillCurrent(preview))) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        if ("editor.preview".equals(preview.id()) && editor != null && editor.png().isPresent()) {
            CompletableFuture<Optional<byte[]>> loaded =
                    previewAssets.publishPreview(Optional.of(editor.png().orElseThrow().bytes()));
            observeSkinPreview(preview, loaded, false);
            return loaded;
        }
        if (preview.catalogImage().isPresent()) {
            ViewSpec.CatalogImage image = preview.catalogImage().orElseThrow();
            SkinModel model = preview.variant() == SkinVariant.SLIM
                    ? SkinModel.SLIM
                    : SkinModel.CLASSIC;
            CompletableFuture<Optional<byte[]>> loaded = previewAssets.requestPreview(
                    "catalog:"
                            + previewAssets.catalogEpoch()
                            + ":"
                            + image.collectionId()
                            + ":"
                            + image.skinId()
                            + ":"
                            + model.name(),
                    () -> Optional.of(operations.loadCatalogSkin(
                            image.collectionId(), image.skinId(), model)));
            observeSkinPreview(preview, loaded, false);
            return loaded;
        }
        if (preview.externalImage().isPresent()) {
            String candidateId = preview.externalImage().orElseThrow().candidateId();
            Optional<ImportOperations.ExternalImportCandidate> candidate = catalogImportFlow.externalImport() == null
                    ? Optional.empty()
                    : catalogImportFlow.externalImport().candidate(candidateId);
            CompletableFuture<Optional<byte[]>> loaded = previewAssets.publishPreview(
                    candidate.map(ImportOperations.ExternalImportCandidate::normalizedPng));
            observeSkinPreview(preview, loaded, false);
            return loaded;
        }
        CompletableFuture<Optional<byte[]>> loaded = loadSkinPreview(preview.skin());
        observeSkinPreview(preview, loaded, preview.skin().optionalAssetId().isPresent());
        return loaded;
    }

    public Optional<ProviderRefreshUseCases.ImagePreparation> providerImagePreparation(ViewSpec.IconDecoration decoration) {
        if (!state.providersOpen || decoration.providerTexture().isEmpty()) return Optional.empty();
        String owner = decoration.ownerWidgetId();
        if (owner.startsWith("providers.row.")) return providerFlow.imagePreparation(decoration.providerTexture().orElseThrow().skin()
                        ? AppearanceProviders.Component.SKIN : AppearanceProviders.Component.CAPE,
                BuiltinProvider.valueOf(owner.substring("providers.row.".length())));
        if (owner.startsWith("providers.tab.")) {
            var component = AppearanceProviders.Component.valueOf(owner.substring("providers.tab.".length()));
            var source = component == AppearanceProviders.Component.SKIN ? state.providers.skin().resolve().map(com.naocraftlab.skins.core.provider.ProviderChannel.Resolved::provider)
                    : state.providers.cape().resolve().map(com.naocraftlab.skins.core.provider.ProviderChannel.Resolved::provider);
            return source.flatMap(value -> providerFlow.imagePreparation(component, value));
        }
        return Optional.empty();
    }

    public Optional<ProviderRefreshUseCases.ImagePreparation> providerImagePreparation(ViewSpec.Preview preview) {
        if (!state.providersOpen || !providerFlow.previewStillCurrent(preview)) return Optional.empty();
        var skin = providerFlow.previewSource(AppearanceProviders.Component.SKIN)
                .flatMap(source -> providerFlow.imagePreparation(AppearanceProviders.Component.SKIN, source));
        var cape = preview.capeMode() == PreviewRenderer.CapeMode.OFF ? Optional.<ProviderRefreshUseCases.ImagePreparation>empty()
                : providerFlow.previewSource(AppearanceProviders.Component.CAPE)
                        .flatMap(source -> providerFlow.imagePreparation(AppearanceProviders.Component.CAPE, source));
        return skin.isEmpty() ? cape : cape.isEmpty() ? skin
                : skin.orElseThrow().startedNanos() - cape.orElseThrow().startedNanos() <= 0 ? skin : cape;
    }

    public CompletableFuture<Optional<byte[]>> loadProviderTexture(ViewSpec.ProviderTexture texture) {
        return previewAssets.requestPreview(texture.requestKey(), () -> operations.loadProviderTexture(texture.cacheKey(), texture.skin()));
    }

    public CompletableFuture<Optional<ProviderCapePoster>> loadProviderThumbnail(
            ViewSpec.ProviderTexture texture) {
        if (texture.skin()) return CompletableFuture.completedFuture(Optional.empty());
        return previewAssets.requestProviderPoster(texture.cacheKey(),
                () -> operations.loadProviderPoster(texture.cacheKey()));
    }

    public void invalidateProviderThumbnail(ViewSpec.ProviderTexture texture) {
        previewAssets.invalidateProviderPoster(texture.cacheKey());
    }

    public CompletableFuture<Optional<CapePreviewSource>> openPreparedCapePreview(String capeId) {
        return openPreparedCapePreview(capeId, false);
    }

    public CompletableFuture<Optional<CapePreviewSource>> openPreparedCapePreview(String capeId,
            boolean thumbnail) {
        Objects.requireNonNull(capeId, "capeId");
        if (capeId.startsWith("sneaky:preview:")) return CompletableFuture.completedFuture(Optional.empty());
        CompletableFuture<Optional<CapePreviewSource>> publication = new CompletableFuture<>();
        if (disposed) {
            publication.complete(Optional.empty());
            return publication;
        }
        UUID expectedAccount = state.account == null ? null : state.account.accountId();
        Optional<CatalogRead.ResourceCapeSelection> resource = Optional.empty();
        if (capeId.startsWith("resource:cape:") && editorFlow.editor() != null
                && editorFlow.editor().capeCatalog() != null && expectedAccount != null) {
            resource = editorFlow.editor().capeCatalog().cards().stream()
                    .filter(card -> card.texture().filter(capeId::equals).isPresent())
                    .map(CapeCatalogModel.Card::resource)
                    .filter(Objects::nonNull)
                    .findFirst();
        }
        Optional<CatalogRead.ResourceCapeSelection> selectedResource = resource;
        if (galleryComparisonSessionCurrent() && galleryFlow.captureCapeIdentityScope(capeId).isPresent())
            requestGalleryCapeMetadata(capeId);
        try {
            worker.execute(() -> {
                CapePreviewSource preview = null;
                try {
                    preview = operations.openPreparedCapePreview(expectedAccount, selectedResource,
                            capeId, worker, clientExecutor, thumbnail).orElse(null);
                    CapePreviewSource ready = preview;
                    onClient(() -> {
                        if (disposed || !Objects.equals(expectedAccount,
                                state.account == null ? null : state.account.accountId())) {
                            closePreparedPreview(ready);
                            publication.complete(Optional.empty());
                        } else {
                            publication.complete(Optional.ofNullable(ready));
                        }
                    });
                } catch (Exception failure) {
                    closePreparedPreview(preview);
                    diagnose(DiagnosticEvent.CLIENT_PREVIEW_SOURCE_FAILED, failure);
                    publication.completeExceptionally(failure);
                }
            });
        } catch (RuntimeException rejected) {
            publication.complete(Optional.empty());
        }
        return publication;
    }

    private void closePreparedPreview(CapePreviewSource preview) {
        if (preview == null) return;
        try { preview.close(); }
        catch (IOException failure) { diagnose(DiagnosticEvent.UNEXPECTED_CLEANUP_FAILED, failure); }
    }

    private boolean galleryComparisonSessionCurrent() {
        if (disposed || !galleryMainOpen() || state.account == null || importIdentity == null
                || !state.account.accountId().equals(importIdentity.profileId())) return false;
        try { return importIdentity.equals(operations.sessionIdentity()); }
        catch (RuntimeException unavailable) { return false; }
    }

    private Optional<PreviewAssets.CapeComparison> prepareGalleryCapeComparison(String capeId) {
        if (!galleryComparisonSessionCurrent()) return Optional.empty();
        String key = capeId.startsWith("provider:cape:") ? capeId : "cape:" + capeId;
        var cached = previewAssets.cachedCapeComparison(key);
        if (cached.isPresent()) return cached;
        var scope = galleryFlow.captureCapeIdentityScope(capeId);
        if (scope.isEmpty()) return Optional.empty();
        if (!galleryFlow.beginCapeComparison(capeId, scope.orElseThrow())) return Optional.empty();
        requestGalleryCapeMetadata(capeId);
        return previewAssets.cachedCapeComparison(key);
    }

    private void requestGalleryCapeMetadata(String capeId) {
        var scope = galleryFlow.captureCapeIdentityScope(capeId);
        if (scope.isEmpty() || !galleryComparisonSessionCurrent()) return;
        String key = capeId.startsWith("provider:cape:") ? capeId : "cape:" + capeId;
        var loaded = previewAssets.requestCapePreview(key, new PreviewAssets.CapeSource() {
            public Optional<PreviewAssets.CapeResult> get() throws Exception {
                return operations.loadCapePreviewResult(capeId);
            }
            public CompletableFuture<Optional<PreviewAssets.CapeResult>> getAsync(Executor executor) {
                return operations.loadCapePreviewResult(capeId, executor);
            }
        });
        loaded.whenComplete((result, failure) -> onClient(() -> {
            if (!galleryComparisonSessionCurrent()) return;
            Optional<String> comparison = result == null ? Optional.empty()
                    : result.flatMap(value -> value.comparison().key());
            if (galleryFlow.acceptCapeIdentity(capeId, scope.orElseThrow(), comparison)) publish();
        }));
    }

    public void reconcileCapePreviewIdentity(String capeId, Optional<String> preparedIdentity) {
        Objects.requireNonNull(capeId, "capeId");
        Objects.requireNonNull(preparedIdentity, "preparedIdentity");
        if (disposed || !galleryMainOpen() || state.account == null || importIdentity == null
                || !state.account.accountId().equals(importIdentity.profileId())) return;
        try { if (!importIdentity.equals(operations.sessionIdentity())) return; }
        catch (RuntimeException unavailable) { return; }
        galleryFlow.captureCapeIdentityScope(capeId).ifPresent(scope -> {
            String key = capeId.startsWith("provider:cape:") ? capeId : "cape:" + capeId;
            Optional<String> identity = preparedIdentity.or(() -> previewAssets.cachedCapeComparison(key).flatMap(PreviewAssets.CapeComparison::key));
            if (identity.isEmpty()) return;
            previewAssets.rememberCapeComparison(key, new PreviewAssets.CapeComparison(identity));
            if (galleryFlow.acceptCapeIdentity(capeId, scope, identity)) publish();
        });
    }

    public CompletableFuture<Optional<byte[]>> loadCapePreview(String capeId) {
        Objects.requireNonNull(capeId, "capeId");
        if (capeId.startsWith("sneaky:preview:")) return previewAssets.publishPreview(
                capeId.startsWith("sneaky:preview:gallery:") ? galleryFlow.sneakyPreview(capeId) : editorFlow.sneakyPreview(capeId));

        if (capeId.startsWith("resource:cape:") && editorFlow.editor() != null
                && editorFlow.editor().capeCatalog() != null && state.account != null) {
            Optional<CatalogRead.ResourceCapeSelection> selection =
                    editorFlow.editor().capeCatalog().cards().stream()
                            .filter(card -> card.texture().filter(capeId::equals).isPresent())
                            .map(CapeCatalogModel.Card::resource)
                            .filter(Objects::nonNull)
                            .findFirst();
            if (selection.isPresent()) {
                UUID accountId = state.account.accountId();
                return previewAssets.requestPreview(capeId, () -> operations.loadResourceCapePreview(
                        accountId, selection.orElseThrow()));
            }
            return previewAssets.publishPreview(Optional.empty());
        }
        String previewKey = capeId.startsWith("provider:cape:") ? capeId : "cape:" + capeId;
        requestGalleryCapeMetadata(capeId);
        return previewAssets.requestPreview(previewKey, () -> operations.loadCapePreview(capeId));
    }

    public CompletableFuture<Optional<byte[]>> loadCapePreview(ViewSpec.Preview preview) {
        Objects.requireNonNull(preview, "preview");
        String capeId = preview.capeId().orElseThrow(
                () -> new IllegalArgumentException("preview does not request a cape"));
        CompletableFuture<Optional<byte[]>> loaded = loadCapePreview(capeId);
        loaded.whenComplete((bytes, failure) -> {
            if (failure != null || bytes == null || bytes.isEmpty()) {
                reportCapePreviewFailure(preview);
            } else {
                clearEditorPreviewFailure(preview, "nclskins.error.cape_preview", true);
            }
        });
        return loaded;
    }

    public void reportSkinPreviewFailure(ViewSpec.Preview preview) {
        reportEditorPreviewFailure(preview, "nclskins.error.preview", false);
    }

    public void reportCapePreviewFailure(ViewSpec.Preview preview) {
        reportEditorPreviewFailure(preview, "nclskins.error.cape_preview", true);
    }

    private void observeSkinPreview(
            ViewSpec.Preview preview,
            CompletableFuture<Optional<byte[]>> loaded,
            boolean reportLoadFailure) {
        long draftRevision = editorFlow.draftRevision();
        loaded.whenComplete((bytes, failure) -> {
            if (failure != null || bytes == null || bytes.isEmpty()) {
                if (reportLoadFailure) {
                    reportSkinPreviewFailure(preview);
                }
            } else {
                try {
                    SkinFeatureEvidence evidence = previewUsesStoredSkin(preview)
                            ? analyzeStoredSkinFeatureEvidence(bytes.orElseThrow())
                            : analyzeImportedSkinFeatureEvidence(bytes.orElseThrow());
                    onClient(() -> {
                        boolean changed = false;
                        if ("editor.preview".equals(preview.id())
                                && draftRevision == editorFlow.draftRevision()
                                && editorPreviewStillCurrent(preview)) {
                            changed = editorFlow.acceptPreviewEvidence(evidence);
                        }
                        Optional<UUID> assetId = preview.skin().optionalAssetId();
                        if (assetId.isPresent()
                                && preview.imageRevision().equals(
                                        "asset:" + assetId.orElseThrow())) {
                            changed |= !evidence.equals(state.assetEvidence.put(
                                    assetId.orElseThrow(), evidence));
                        }
                        Optional<ViewSpec.CatalogImage> catalogImage = preview.catalogImage();
                        if (catalogImage.isPresent()) {
                            ViewSpec.CatalogImage image = catalogImage.orElseThrow();
                            changed |= catalogImportFlow.acceptPreviewEvidence(image, preview.variant(), evidence);
                        }
                        if (changed && !disposed) {
                            publish();
                        }
                    });
                } catch (PngValidationException ignored) {
                }
                clearEditorPreviewFailure(preview, "nclskins.error.preview", false);
            }
        });
    }

    private boolean editorPreviewStillCurrent(ViewSpec.Preview preview) {
        return editorFlow.editorPreviewStillCurrent(preview);
    }

    private static boolean previewUsesStoredSkin(ViewSpec.Preview preview) {
        return preview.skin().optionalAssetId().isPresent()
                || preview.catalogImage()
                        .map(image -> PersonalSkinCatalog.isCollection(image.collectionId()))
                        .orElse(false);
    }

    private static SkinFeatureEvidence analyzeImportedSkinFeatureEvidence(byte[] pngBytes)
            throws PngValidationException {
        return new PngValidator().projectImport(pngBytes).featureEvidence();
    }

    private static SkinFeatureEvidence analyzeStoredSkinFeatureEvidence(byte[] pngBytes)
            throws PngValidationException {
        return new PngValidator().projectStoredRender(pngBytes).featureEvidence();
    }

    public void importSkin(String name, SkinVariant variant, byte[] pngBytes) {
        Objects.requireNonNull(variant, "variant");
        byte[] supplied = Objects.requireNonNull(pngBytes, "pngBytes");
        byte[] owned = supplied.length > PngValidator.DEFAULT_MAX_BYTES ? null : supplied.clone();
        submit(
                UiMessage.info("nclskins.status.saving"),
                () -> {
                    if (owned == null) {
                        throw new PngValidationException(PngValidationException.Reason.OVERSIZED,
                                "Skin exceeds the encoded texture limit");
                    }
                    return operations.importSkin(name, variant, new PngValidator().normalizeSkin(owned));
                },
                account -> {
                    Set<UUID> previous = state.account == null
                            ? Set.of()
                            : ids(state.account.skinAssets());
                    state.account = account;
                    galleryFlow.skinImported(account, previous);
                    state.status = UiMessage.success("nclskins.status.saved");
                });
    }

    public void renameSkin(UUID skinId, String name) {
        submitLocal(
                () -> operations.renameSkin(skinId, name),
                UiMessage.success("nclskins.status.saved"));
    }

    public void toggleSkinVariant(UUID skinId) {
        onClient(() -> {
            SkinAsset skin = findSkin(skinId);
            if (skin == null) {
                return;
            }
            SkinVariant next = skin.variant() == SkinVariant.CLASSIC ? SkinVariant.SLIM : SkinVariant.CLASSIC;
            submitLocal(
                    () -> operations.changeSkinVariant(skinId, next),
                    UiMessage.success("nclskins.status.saved"));
        });
    }

    public void duplicateSkin(UUID skinId, String name) {
        submitLocal(
                () -> operations.duplicateSkin(skinId, name),
                UiMessage.success("nclskins.status.saved"));
    }

    public void deleteSkin(UUID skinId) {
        submit(
                UiMessage.info("nclskins.status.deleting"),
                () -> operations.deleteSkin(skinId),
                account -> {
                    state.account = account;
                    galleryFlow.skinDeleted(skinId);
                    state.status = UiMessage.success("nclskins.status.deleted");
                });
    }

    public void resetLibrary() {
        submit(
                UiMessage.info("nclskins.status.loading"),
                operations::resetLibrary,
                data -> {
                    CompletableFuture<AppearanceRefresh.Result> localRebind =
                            acceptInitialData(data, false);
                    if (operations.reconciliationRecommended(data)) {
                        reconcileAfterLocalRebind(
                                localRebind,
                                Trigger.LOCAL_INTENT);
                    }
                });
    }

    @Deprecated
    public void activateCape(String capeId) {
        Objects.requireNonNull(capeId, "capeId");
    }

    @Deprecated
    public void hideCape() {}

    @Override
    public void close() {
        onClient(() -> {
            if (disposed) {
                return;
            }
            disposed = true;
            state.generation++;
            state.lifecycle = ClientSnapshot.Lifecycle.CLOSED;
            retireBoth(this::retirePreviewScope, () -> {
                cancelOptiFineAccountLink();
                cancelSkinMcAccountLink();
                cancelSneakyEditorLink();
                clearPreviewAccessories();
                providerFlow.clearPreviewSources();
                environmentSubscription.close();
                cancelCapeCatalogCapacityNotice();
                state.editorReturnsToProviders = false;
                state.busy = false;
                clearSessionRetryFeedback();
                editorFlow.closeDraft();
                catalogImportFlow.leaveForSavedPreset();
                appearanceRefresh.ifPresent(AppearanceRefresh::close);
                serverAppearanceReadiness.ifPresent(ServerAppearanceReadiness::close);
                providerRefresh.close();
                clearProviderRefresh();
                capeObservations.closeOptiFineCapes();
                operations.close();
                previewAssets.close();

                listeners.clear();
                publish();
                if (ownedWorker != null) {
                    ownedWorker.shutdownNow();
                }
                if (ownedReconciliationWorker != null) {
                    ownedReconciliationWorker.shutdownNow();
                }
                if (ownedSessionWorker != null) {
                    ownedSessionWorker.shutdownNow();
                }
                reconciliation.close();
                diagnostics.close();
            });
        });
    }

    private void diagnose(DiagnosticEvent event, Throwable failure) {
        if (failure == null) {
            diagnostics.report(event, DiagnosticDetails::none);
        } else {
            diagnostics.report(event, () -> DiagnosticDetails.failure(failure));
        }
    }

    private void initializeOnClient() {
        ensureNotDisposed();
        if (state.lifecycle == ClientSnapshot.Lifecycle.INITIALIZING
                || state.lifecycle == ClientSnapshot.Lifecycle.READY
                || state.busy) {
            return;
        }
        if (!skinExtensionEnvironmentInitialized) {
            refreshSkinExtensionEnvironment();
        }
        if (!state.readyData && state.account == null) {
            operations.warmedInitialData()
                    .filter(this::currentSessionOwns)
                    .ifPresent(this::installInitialSeed);
        }
        if (state.account != null) {
            centerGalleryOnActive();
        }
        state.lifecycle = ClientSnapshot.Lifecycle.INITIALIZING;
        submit(
                UiMessage.info("nclskins.status.loading"),
                operations::initializeForRuntime,
                data -> {
                    if (!currentSessionOwns(data)) {
                        data.providerPosters().values().forEach(ProviderCapePoster::close);
                        closeScreenOnClient();
                        return;
                    }
                    acceptInitialData(data, true);
                    resolveRequestedDestination();
                });
    }

    private CompletableFuture<AppearanceRefresh.Result> acceptSessionActivityData(
            ClientOperations.InitialData data, long baselineGeneration) {
        if (state.generation == baselineGeneration && !sameLocalInitialData(data)) {
            return acceptInitialData(data, false);
        }
        data.providerPosters().values().forEach(ProviderCapePoster::close);
        state.session = data.session();
        state.remoteProfile = data.session().profile();
        state.rateLimited = state.providers.minecraftEnabled() && operations.rateLimited();
        state.selectedCapeId = data.session().optionalProfile()
                .flatMap(RemoteProfile::activeCape)
                .map(cape -> cape.id())
                .orElse(null);
        if (!data.session().valid()) {
            state.status = sessionMessage(data.session());
        }
        return CompletableFuture.completedFuture(
                AppearanceRefresh.Result.NOT_APPLICABLE);
    }

    private boolean sameLocalInitialData(ClientOperations.InitialData data) {
        return Objects.equals(state.account, data.account())
                && Objects.equals(
                        state.currentOfficialSkinId,
                        data.currentOfficialSkinId().orElse(null))
                && Objects.equals(state.activePresetId, data.activePresetId().orElse(null))
                && state.intentRevision == data.intentRevision()
                && state.syncStatus == data.syncStatus()
                && Objects.equals(state.providers, data.providers())
                && Objects.equals(
                        state.localAppearance,
                        data.localAppearance().orElse(null))
                && Objects.equals(state.uiPreferences, data.uiPreferences())
                && Objects.equals(state.ownedCapes, data.ownedCapes());
    }

    private CompletableFuture<AppearanceRefresh.Result> acceptInitialData(
            ClientOperations.InitialData data, boolean initialized) {
        boolean restoreOuterLayers = !state.readyData || state.account == null
                || !state.account.accountId().equals(data.account().accountId())
                || !Objects.equals(state.activePresetId, data.activePresetId().orElse(null))
                || state.intentRevision != data.intentRevision();
        boolean gameChanged = !state.readyData || state.account == null
                || !state.account.accountId().equals(data.account().accountId())
                || !Objects.equals(state.localAppearance, data.localAppearance().orElse(null))
                || providerChainChanged(state.providers.skin(), data.providers().skin())
                || providerChainChanged(state.providers.cape(), data.providers().cape());
        if (state.account != null && !state.account.accountId().equals(data.account().accountId())) {
            cancelOptiFineAccountLink();
            cancelSkinMcAccountLink();
            cancelSneakyEditorLink();
            providerFlow.clearAccountLinkFeedback();
        }
        UUID previousActivePresetId = state.activePresetId;
        boolean sameGalleryAnchor = sameGalleryAnchor(data);
        invalidatePreviewAccount(data.account().accountId());
        state.lifecycle = ClientSnapshot.Lifecycle.READY;
        state.account = data.account();
        state.session = data.session();
        state.remoteProfile = data.session().profile();
        state.currentOfficialSkinId = data.currentOfficialSkinId().orElse(null);
        state.activePresetId = data.activePresetId().orElse(null);
        if ((initialized && !sameGalleryAnchor)
                || (!initialized && !Objects.equals(previousActivePresetId, state.activePresetId))) {
            centerGalleryOnActive();
        }
        state.providers = data.providers();
        previewAssets.invalidateProviderPosters();
        previewAssets.installWarmedProviderPosters(data.providerPosters());
        previewAssets.installWarmed(data.savedSkinPreviews(), false);
        warmSavedSkinTextures(data.providers());
        capeObservations.startOptiFineCapes();
        adoptSharedCapeObservation(data.providers());
        state.intentRevision = data.intentRevision();
        state.syncStatus = data.syncStatus();
        acceptUiPreferences(data.uiPreferences());
        providerFlow.restoreTab(data.uiPreferences().selectedProvidersTab());
        state.ownedCapes = data.ownedCapes();
        installWarmedCapePreviews(state.account.accountId(), false);
        state.readyData = true;
        if (initialized && operations.supportsStartupResourceCapeWarmup()) {
            capeCatalogReloadPending = true;
            warmReloadedCapeCatalog();
        }
        if (operations.supportsAssetFeatureEvidence()) {
            refreshAssetFeatureEvidence(state.generation, state.account.accountId());
        }
        state.rateLimited = state.providers.minecraftEnabled() && operations.rateLimited();
        state.selectedCapeId = data.session().optionalProfile()
                .flatMap(RemoteProfile::activeCape)
                .map(cape -> cape.id())
                .orElse(null);
        if (!data.storageWarnings().isEmpty()) {
            state.status = UiMessage.literal(data.storageWarnings().get(0), UiMessage.Severity.ERROR);
        } else if (data.session().valid()) {
            state.status = initialized
                    ? UiMessage.success("nclskins.status.profile_loaded")
                    : UiMessage.success("nclskins.session.message.valid");
        } else {
            state.status = sessionMessage(data.session());
        }
        CompletableFuture<AppearanceRefresh.Result> localRebind =
                gameChanged ? refreshLocalAppearance(data.localAppearance())
                        : CompletableFuture.completedFuture(
                                AppearanceRefresh.Result.NOT_APPLICABLE);
        if (restoreOuterLayers) data.outerLayerVisibility().ifPresent(this::applyDurableOuterLayerVisibility);
        if (initialized || data.ownedCapes().capes().isEmpty()) {
            return localRebind;
        }
        long capeWarmupGeneration = state.generation;
                CompletableFuture.runAsync(() -> {
                    try {
                        operations.warmOwnedCapeCache();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        diagnose(DiagnosticEvent.CLIENT_CAPE_CACHE_FAILED, interrupted);
                    } catch (Exception failure) {
                        diagnose(DiagnosticEvent.CLIENT_CAPE_CACHE_FAILED, failure);
                    }
                }, worker)
                .thenRunAsync(() -> {
                    try {
                        Optional<OwnedCapeInventory> warmed = operations.ownedCapeInventory();
                        onClient(() -> {
                            if (!disposed && state.generation == capeWarmupGeneration) {
                                warmed.ifPresent(value -> {
                                    state.ownedCapes = value;
                                    editorFlow.ownedCapesLoaded(value);
                                });
                                installWarmedCapePreviews(state.account.accountId(), false);
                                publish();
                            }
                        });
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        diagnose(DiagnosticEvent.CLIENT_CAPE_CACHE_FAILED, interrupted);
                    } catch (Exception failure) {
                        diagnose(DiagnosticEvent.CLIENT_CAPE_CACHE_FAILED, failure);
                    }
                }, worker);
        return localRebind;
    }

    private void refreshAssetFeatureEvidence(long generation, UUID accountId) {
        CompletableFuture.supplyAsync(() -> {
                    try {
                        return operations.assetFeatureEvidence();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return Map.<UUID, SkinFeatureEvidence>of();
                    } catch (Exception unavailable) {
                        return Map.<UUID, SkinFeatureEvidence>of();
                    }
                }, worker)
                .thenAccept(evidence -> onClient(() -> {
                    if (disposed
                            || state.generation != generation
                            || state.account == null
                            || !state.account.accountId().equals(accountId)) {
                        return;
                    }
                    if (!state.assetEvidence.equals(evidence)) {
                        state.assetEvidence.clear();
                        state.assetEvidence.putAll(evidence);
                        publish();
                    }
                }));
    }

    private boolean currentSessionOwns(ClientOperations.InitialData data) {
        return data.account().accountId().equals(operations.sessionIdentity().profileId());
    }

    private void invalidatePreviewAccount(UUID next) {
        if (state.account != null && !state.account.accountId().equals(next)) {
            editorFlow.resetSession();
            previewAssets.invalidateSneaky();
        }
    }

    private void installInitialSeed(ClientOperations.InitialData data) {
        invalidatePreviewAccount(data.account().accountId());
        state.account = data.account();
        state.session = data.session();
        state.remoteProfile = data.session().profile();
        state.currentOfficialSkinId = data.currentOfficialSkinId().orElse(null);
        state.activePresetId = data.activePresetId().orElse(null);
        state.providers = data.providers();
        state.intentRevision = data.intentRevision();
        state.syncStatus = data.syncStatus();
        acceptUiPreferences(data.uiPreferences());
        providerFlow.restoreTab(data.uiPreferences().selectedProvidersTab());
        state.ownedCapes = data.ownedCapes();
        state.selectedCapeId = data.session().optionalProfile()
                .flatMap(RemoteProfile::activeCape)
                .map(cape -> cape.id())
                .orElse(null);
    }

    private boolean sameGalleryAnchor(ClientOperations.InitialData data) {
        return state.account != null
                && state.account.presets().equals(data.account().presets())
                && Objects.equals(state.activePresetId, data.activePresetId().orElse(null));
    }

    private void dispatchProviderWidget(String id) {
        providerFlow.dispatchProviderWidget(id);
    }

    private void dispatchProviderWidget(String id, InteractionOrigin origin) {
        providerFlow.dispatchProviderWidget(id, origin);
    }

    private void prepareOptiFineAccountLink() {
        providerFlow.prepareOptiFineAccountLink();
    }

    private void submitProviderConfiguration(ThrowingSupplier<ClientOperations.DurableAppearance> operation,
            Consumer<ClientOperations.DurableAppearance> completion) {
        providerFlow.submitProviderConfiguration(operation, completion);
    }

    private void acceptProviderSnapshot(ClientOperations.DurableAppearance appearance) {
        if (!currentSessionOwns(appearance)
                || appearance.providers().skin().configurationRevision() < state.providers.skin().configurationRevision()
                || appearance.providers().cape().configurationRevision() < state.providers.cape().configurationRevision()
                || appearance.intentRevision() < state.intentRevision) return;
        var previous = state.providers;
        state.providers = appearance.providers();
        editorFlow.providersChanged(previous);
        adoptSharedCapeObservation(state.providers);
        publish();
    }

    private CompletableFuture<AppearanceRefresh.Result> acceptProviderChange(
            ClientOperations.DurableAppearance appearance) {
        if (!currentSessionOwns(appearance)) return CompletableFuture.completedFuture(
                AppearanceRefresh.Result.NOT_APPLICABLE);
        boolean gameChanged = providerFlow.providerChainChanged(state.providers.skin(), appearance.providers().skin())
                || providerFlow.providerChainChanged(state.providers.cape(), appearance.providers().cape());
        boolean localChanged = !Objects.equals(state.localAppearance,
                appearance.localAppearance().orElse(null));
        if (!appearance.providers().cape().enabled(BuiltinProvider.OPTIFINE)) providerFlow.cancelOptiFineAccountLink();
        if (!appearance.providers().cape().enabled(BuiltinProvider.SKINMC)
                && !appearance.providers().cape().enabled(BuiltinProvider.MINECRAFTCAPES))
            providerFlow.cancelFixedAccountLink();
        if (!appearance.providers().cape().enabled(BuiltinProvider.SNEAKY)) providerFlow.cancelSneakyEditorLink();
        var previous = state.providers;
        state.providers = appearance.providers();
        editorFlow.providersChanged(previous);
        state.intentRevision = appearance.intentRevision();
        state.syncStatus = appearance.syncStatus();
        CompletableFuture<AppearanceRefresh.Result> rebind = gameChanged || localChanged
                ? refreshLocalAppearance(appearance.localAppearance())
                : CompletableFuture.completedFuture(AppearanceRefresh.Result.NOT_APPLICABLE);
        observeRateLimit();
        publish();
        return rebind;
    }

    private boolean providerChainChanged(
            com.naocraftlab.skins.core.provider.ProviderChannel<?> before,
            com.naocraftlab.skins.core.provider.ProviderChannel<?> after) {
        return providerFlow.providerChainChanged(before, after);
    }

    private void adoptSharedCapeObservation(AppearanceProviders providers) {
        providerFlow.adoptSharedCapeObservation(providers);
    }

    private void dispatchWidgetOnClient(
            String widgetId, boolean reverse, InteractionOrigin origin) {
        ensureNotDisposed();
        if (origin == InteractionOrigin.POINTER) clearRuntimeFocus("gallery");
        observeImportIdentity();
        clearFileImportError();
        if (state.lifecycle == ClientSnapshot.Lifecycle.CLOSED) {
            return;
        }
        reconcilePreviewAccessories();
        var currentWidget = viewInternal(viewportWidth, viewportHeight, 0, 0).widget(widgetId);
        boolean capeModeToggle = widgetId.equals("gallery.preview_mode") || widgetId.equals("editor.preview_mode")
                || widgetId.equals("providers.preview_mode");
        if (capeModeToggle && (state.busy || !state.readyData || state.lifecycle != ClientSnapshot.Lifecycle.READY
                || state.account == null || importIdentity == null
                || !state.account.accountId().equals(importIdentity.profileId())
                || currentWidget.filter(ViewSpec.Widget::visible).filter(ViewSpec.Widget::enabled)
                        .filter(ViewSpec.Widget::activationEnabled).isEmpty())) return;
        boolean galleryMetadata = widgetId.equals("gallery.sections") || widgetId.equals("gallery.favorites")
                || widgetId.equals("gallery.your_appearances")
                || widgetId.startsWith("gallery.preset.") && widgetId.endsWith(".favorite");
        if (galleryMetadata && (currentWidget.isEmpty() || !currentWidget.orElseThrow().enabled())) return;
        if (widgetId.equals("providers.edit.CPM") && currentWidget.filter(ViewSpec.Widget::visible)
                .filter(ViewSpec.Widget::enabled).filter(ViewSpec.Widget::activationEnabled).isEmpty()) return;
        boolean programmaticCardSelection = origin == InteractionOrigin.PROGRAMMATIC
                && (widgetId.startsWith("gallery.card.") || widgetId.startsWith("add.catalog.skin:"))
                && currentWidget.filter(widget -> widget.kind() == ViewSpec.WidgetKind.CATALOG_CARD).isPresent();
        if (!programmaticCardSelection && currentWidget.filter(ViewSpec.Widget::enabled)
                .filter(widget -> !widget.activationEnabled()).isPresent()) return;
        if (galleryMainOpen() && currentWidget.filter(ViewSpec.Widget::enabled).filter(ViewSpec.Widget::visible).isPresent()) galleryFlow.uiIntentChanged();
        if (dispatchProviderAction(widgetId, reverse, origin)) return;
        if (dispatchGalleryAction(widgetId, reverse, origin)) return;
        if (dispatchCatalogImportAction(widgetId, reverse, origin)) return;
        dispatchEditorAction(widgetId, reverse, origin);
    }

    private void cycleEditorOuterLayer(String action, boolean reverse) {
        editorFlow.cycleEditorOuterLayer(action, reverse);
    }

    private void retainKeyboardFocus(
            InteractionOrigin origin, String screenId, String widgetId) {
        if (!origin.keyboard()) {
            return;
        }
        ViewSpec updated = viewInternal(viewportWidth, viewportHeight, 0, 0);
        if (updated.screenId().equals(screenId) && updated.widget(widgetId).isPresent()) {
            requestRuntimeFocus(screenId, widgetId);
            publish();
        }
    }

    private void openAddSource() {
        openAddSource(null);
    }

    private void openAddSource(AddSourceTab override) {
        if (state.busy || state.account == null) {
            return;
        }
        galleryFlow.dismissDeletion();
        galleryFlow.discardDraft();
        clearRuntimeFocus("gallery");
        editorFlow.prepareNewPresetName(galleryFlow.suggestedPresetName());
        previewAssets.invalidateCatalogPreviews();
        AccountUiPreferences cachedPreferences = state.uiPreferences == null
                ? AccountUiPreferences.defaults(state.account.accountId())
                : state.uiPreferences;
        UUID accountId = state.account.accountId();

        SkinVariant fallbackVariant = currentPlayerVariant();
        SkinExtensionEnvironment catalogEnvironment = skinExtensionEnvironment;
        boolean hideIncompatibleCatalogSkins = snapshot.hideIncompatibleCatalogSkins();
        submit(
                UiMessage.info("nclskins.status.loading"),
                () -> {
                    AccountUiPreferences latest = cachedPreferences;
                    try {
                        latest = operations.loadUiPreferences()
                                .filter(preferences -> preferences.accountId().equals(accountId))
                                .orElse(cachedPreferences);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        diagnose(DiagnosticEvent.CLIENT_PREFERENCES_LOAD_FAILED, interrupted);
                    } catch (Exception failure) {
                        diagnose(DiagnosticEvent.CLIENT_PREFERENCES_LOAD_FAILED, failure);
                    }
                    List<SkinCatalogSource.CollectionDescriptor> collections =
                            operations.catalogCollections();
                    return new AddSourceData(
                            latest, collections, operations.catalogFeatureEvidence());
                },
                data -> {
                    if (!accountId.equals(operations.sessionIdentity().profileId())) {
                        closeScreenOnClient();
                        return;
                    }
                    acceptUiPreferences(data.preferences());
                    catalogImportFlow.openCatalog(data, fallbackVariant, catalogEnvironment, hideIncompatibleCatalogSkins);
                    galleryFlow.acceptDraftSelection(null);
                    state.status = UiMessage.info("nclskins.external_import.choose_source");
                    if (override != null) selectAddSourceTab(override);
                },
                failure -> {
                    if (!accountId.equals(operations.sessionIdentity().profileId())) {
                        closeScreenOnClient();
                        return;
                    }
                    catalogImportFlow.openEmptyCatalog(cachedPreferences, fallbackVariant, catalogEnvironment, hideIncompatibleCatalogSkins);
                    galleryFlow.acceptDraftSelection(null);
                    state.status = UiMessage.info("nclskins.external_import.choose_source");
                    if (override != null) selectAddSourceTab(override);
                });
    }

    private void selectAddSourceTab(AddSourceTab tab) {
        catalogImportFlow.selectAddSourceTab(tab);
    }

    private void cycleCatalogFilter(boolean reverse) {
        catalogImportFlow.cycleCatalogFilter(reverse);
    }

    private void toggleCatalogCollection(String collectionId) {
        catalogImportFlow.toggleCatalogCollection(collectionId);
    }

    private void toggleAllCatalogCollections(
            InteractionOrigin origin, String widgetId) {
        catalogImportFlow.toggleAllCatalogCollections(origin, widgetId);
    }

    private void selectCatalogSkin(String encodedId) {
        catalogImportFlow.selectCatalogSkin(encodedId);
    }

    private CatalogSelection loadCatalogSelection(
            SkinCatalogSource.CollectionDescriptor collection,
            SkinCatalogSource.SkinDescriptor skin,
            SkinVariant initialVariant) throws Exception{
        return catalogImportFlow.loadCatalogSelection(collection, skin, initialVariant);
    }

    private Optional<String> resolvedCatalogText(
            Optional<com.naocraftlab.skins.client.CatalogText> value) {
        return catalogImportFlow.resolvedCatalogText(value);
    }

    private void chooseAddSourcePng() {
        catalogImportFlow.chooseAddSourcePng();
    }

    private void openExternalImport(ExternalImportModel.Category category) {
        if (!catalogImportFlow.externalImportsAllowed() || state.busy
                || catalogImportFlow.addSource() == null
                || catalogImportFlow.addSource().selectedTab() != AddSourceTab.FILE) {
            return;
        }
        catalogImportFlow.openExternalCategory(category);
        ExternalImportModel owner = catalogImportFlow.externalImport();
        submit(
                UiMessage.info("nclskins.external_import.searching"),
                () -> {
                    EnumMap<ExternalImportSource, ExternalImportProbe> probes =
                            new EnumMap<>(ExternalImportSource.class);
                    for (ExternalImportSource source : category.sources()) {
                        if (!catalogImportFlow.externalOperationCurrent(owner))
                            throw new IOException("External import scope expired");
                        ExternalImportProbe available;
                        try {
                            available = operations.probeExternalSource(source, Optional.empty());
                        } catch (Exception ignored) {
                            available = ExternalImportProbe.UNAVAILABLE;
                        }
                        probes.put(source, available);
                    }
                    return Map.copyOf(probes);
                },
                probes -> {
                    if (catalogImportFlow.externalImport() != null
                            && catalogImportFlow.externalImport().category() == category) {
                        catalogImportFlow.acceptAutomaticProbes(probes);
                        state.status = UiMessage.info("nclskins.external_import.choose_source");
                    }
                },
                failure -> state.status = UiMessage.error("nclskins.external_import.probe_failed"));
    }

    private void prepareExternalImport(ExternalImportSource source) {
        catalogImportFlow.prepareExternalImport(source);
    }

    private void chooseExternalImportFolder(ExternalImportSource source) {
        catalogImportFlow.chooseExternalImportFolder(source);
    }

    private void toggleExternalCandidate(String candidateId) {
        catalogImportFlow.toggleExternalCandidate(candidateId);
    }

    private void toggleExternalCollection(boolean duplicates) {
        catalogImportFlow.toggleExternalCollection(duplicates);
    }

    private void toggleAllExternalCollections() {
        catalogImportFlow.toggleAllExternalCollections();
    }

    private void toggleAllExternalCandidates() {
        catalogImportFlow.toggleAllExternalCandidates();
    }

    private void commitExternalImport() {
        catalogImportFlow.commitExternalImport();
    }

    private void finishExternalImport(ImportOperations.ExternalImportResult result) {
        catalogImportFlow.finishExternalImport(result);
    }

    private void failExternalPreparation(ExternalImportSource source, Throwable failure) {
        catalogImportFlow.failExternalPreparation(source, failure);
    }

    private String invalidFolderKey(ExternalImportSource source) {
        return catalogImportFlow.invalidFolderKey(source);
    }

    private void cancelExternalReview() {
        catalogImportFlow.cancelExternalReview();
    }

    private void cancelExternalImport() {
        catalogImportFlow.cancelExternalImport();
    }

    private void loadRemoteImport(boolean player) {
        catalogImportFlow.loadRemoteImport(player);
    }

    private boolean openImportedDraft(
            ImportOperations.ImportDraft draft,
            String sourceName,
            boolean useSuggestedPresetName) {
        return catalogImportFlow.openImportedDraft(draft, sourceName, useSuggestedPresetName);
    }

    private void requestPersonalSkinDeletion(
            String collectionId, String sha256, InteractionOrigin origin) {
        catalogImportFlow.requestPersonalSkinDeletion(collectionId, sha256, origin);
    }

    private void requestPersonalSkinRename(String collectionId, String sha256) {
        catalogImportFlow.requestPersonalSkinRename(collectionId, sha256);
    }

    private void cancelPersonalSkinRename() {
        catalogImportFlow.cancelPersonalSkinRename();
    }

    private void savePersonalSkinRename() {
        catalogImportFlow.savePersonalSkinRename();
    }

    private void cancelPersonalSkinDeletion(InteractionOrigin origin) {
        catalogImportFlow.cancelPersonalSkinDeletion(origin);
    }

    private void confirmPersonalSkinDeletion(InteractionOrigin origin) {
        catalogImportFlow.confirmPersonalSkinDeletion(origin);
    }

    private void cancelAddSource() {
        catalogImportFlow.cancelAddSource();
    }

    private boolean personalCatalogInteractionBelongsTo(String collectionId) {
        return catalogImportFlow.personalCatalogInteractionBelongsTo(collectionId);
    }

    private void resetPersonalCatalogInteraction() {
        catalogImportFlow.resetPersonalCatalogInteraction();
    }

    private void acceptUiPreferences(AccountUiPreferences preferences) {
        if (!preferences.accountId().equals(preferredCapeAccount)) {
            preferredCapeAccount = preferences.accountId();
            explicitCapeChoice = false;
        }
        if (!explicitCapeChoice) {
            preferredCapeMode = PreviewRenderer.CapeMode.valueOf(preferences.preferredCapeMode().name());
            galleryFlow.acceptPreviewMode(preferredCapeMode);
            editorFlow.acceptPreviewMode(preferredCapeMode);
            providerFlow.acceptPreviewMode(preferredCapeMode);
        }
        state.uiPreferences = preferences.withPreferredCapeMode(
                com.naocraftlab.skins.core.model.CapePreviewMode.valueOf(preferredCapeMode.name()));
    }

    private void acceptCapePreviewMode(PreviewRenderer.CapeMode mode) {
        if (mode == PreviewRenderer.CapeMode.OFF || mode == preferredCapeMode || disposed
                || state.account == null || state.lifecycle != ClientSnapshot.Lifecycle.READY || !state.readyData) return;
        observeImportIdentity();
        var identity = importIdentity;
        if (identity == null || !state.account.accountId().equals(identity.profileId())) return;
        long epoch = importAccountEpoch;
        var retired = new java.util.concurrent.atomic.AtomicBoolean();
        var scope = new LibraryEditorPort.GalleryScope(identity.profileId(), epoch, () -> {
            if (retired.get()) return false;
            boolean current = !disposed && epoch == importAccountEpoch && identity.equals(importIdentity);
            try { current &= identity.equals(operations.sessionIdentity()); }
            catch (RuntimeException unavailable) { current = false; }
            if (!current) retired.set(true);
            return current;
        });
        preferredCapeAccount = identity.profileId();
        preferredCapeMode = mode;
        explicitCapeChoice = true;
        var desired = com.naocraftlab.skins.core.model.CapePreviewMode.valueOf(mode.name());
        state.uiPreferences = state.uiPreferences.withPreferredCapeMode(desired);
        galleryFlow.acceptPreviewMode(mode);
        editorFlow.acceptPreviewMode(mode);
        providerFlow.acceptPreviewMode(mode);
        long sequence = ++capeChoiceSequence;
        long generation = state.generation;
        long screenGeneration = state.galleryScreenGeneration;
        String screen = previewPreferenceScreen();
        UiMessage feedback = state.status;
        var editorFeedback = editorFlow.editor() == null ? Optional.<UiMessage>empty() : editorFlow.editor().status();
        persistUiPreference(() -> {
            operations.updatePreferredCapeMode(new UiPreferencesPort.CapeModeUpdate(scope, desired));
            return null;
        }, failure -> {
            if (!scope.stillCurrent().getAsBoolean() || sequence != capeChoiceSequence
                    || generation != state.generation || screenGeneration != state.galleryScreenGeneration
                    || state.lifecycle != ClientSnapshot.Lifecycle.READY || !Objects.equals(feedback, state.status)
                    || !screen.equals(previewPreferenceScreen())) return;
            var message = UiMessage.error("nclskins.error.save");
            if (editorFlow.editor() != null) {
                if (!editorFeedback.equals(editorFlow.editor().status())) return;
                editorFlow.previewPreferenceFailed(message);
            } else state.status = message;
            publish();
        });
    }

    private String previewPreferenceScreen() {
        if (state.providersOpen || !state.providers.galleryAvailable()) return "providers";
        return editorFlow.editor() == null ? "gallery" : "preset_editor";
    }

    private CompletableFuture<Void> uiPreferenceWrite = CompletableFuture.completedFuture(null);

    private void persistUiPreference(ThrowingSupplier<Void> operation) {
        persistUiPreference(operation, failure -> {});
    }

    private void persistUiPreference(ThrowingSupplier<Void> operation, Consumer<Throwable> failed) {
        var pending = new CompletableFuture<Void>();
        var predecessor = uiPreferenceWrite;
        uiPreferenceWrite = pending;
        predecessor.handle((ignored, failure) -> null).thenRunAsync(() -> {
            try {
                operation.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                diagnose(DiagnosticEvent.CLIENT_PREFERENCES_SAVE_FAILED, interrupted);
                onClient(() -> failed.accept(interrupted));
            } catch (Exception failure) {
                diagnose(DiagnosticEvent.CLIENT_PREFERENCES_SAVE_FAILED, failure);
                onClient(() -> failed.accept(failure));
            } finally {
                pending.complete(null);
            }
        }, worker).whenComplete((ignored, rejection) -> {
            if (rejection == null) return;
            pending.complete(null);
            diagnose(DiagnosticEvent.CLIENT_PREFERENCES_SAVE_FAILED, rejection);
            onClient(() -> failed.accept(rejection));
        });
    }

    private void selectEditorTab(EditorTab tab) {
        editorFlow.selectEditorTab(tab);
    }

    private Optional<com.naocraftlab.skins.core.model.RemoteProfile> editorProfile() {
        return editorFlow.editorProfile();
    }

    private List<com.naocraftlab.skins.core.model.OwnedCapeEntry> editorOwnedCapes() {
        return editorFlow.editorOwnedCapes();
    }

    private void openEditor(UUID presetId) {
        if (state.busy || state.account == null) {
            return;
        }
        galleryFlow.dismissDeletion();
        galleryFlow.discardDraft();
        clearRuntimeFocus("gallery");
        PresetEditorModel editor = createEditor(presetId);
        if (editor == null) {
            state.status = UiMessage.error("nclskins.gallery.prepare_failed");
            publish();
            return;
        }
        catalogImportFlow.leaveForSavedPreset();
        state.editorReturnsToProviders = false;
        LocalCapeReference offlineSeed = state.account.presets().stream()
                .filter(preset -> preset.id().equals(presetId))
                .findFirst()
                .map(AppearancePreset::offlineCape)
                .orElse(null);
        editorFlow.acceptDraft(new EditorDraftTransfer(editor, offlineSeed, Optional.empty(), presetId));
        galleryFlow.acceptDraftSelection(presetId);
        publish();
    }

    private PresetEditorModel createEditor(UUID presetId) {
        return editorFlow.createEditor(presetId);
    }

    private boolean dispatchCapeCatalog(String id, boolean reverse, InteractionOrigin origin) {
        return editorFlow.dispatchCapeCatalog(id, reverse, origin);
    }

    private void persistCapeDisclosure(Set<String> before, Set<String> after) {
        editorFlow.persistCapeDisclosure(before, after);
    }

    private void reloadEditorCatalog() {
        editorFlow.reloadEditorCatalog();
    }

    private void refreshCapeCatalog(com.naocraftlab.skins.core.model.LocalCapeReference local, Optional<String> owned) {
        editorFlow.refreshCapeCatalog(local, owned);
    }

    private void chooseCapePng() {
        editorFlow.chooseCapePng();
    }


    private void saveEditor() {
        editorFlow.saveEditor();
    }

    private void cancelEditor() {
        editorFlow.cancelEditor();
    }

    private void returnFromEditor() {
        catalogImportFlow.returnFromEditor();
        if (state.rootDestination == ScreenDestination.ACTIVE_EDITOR) {
            closeScreenOnClient();
            return;
        }
        if (state.editorReturnsToProviders) {
            state.providersOpen = true;
            providerFlow.leaveChooser();
            selectProvidersTab(AppearanceProviders.Component.CAPE);
            providerFlow.invalidateCapePreview();
        }
        state.editorReturnsToProviders = false;
    }

    private void closeToProviders() {
        galleryFlow.discardDraft();
        state.galleryReturnsToProviders = false;
        galleryFlow.dismissDeletion();
        galleryFlow.clearFocusedCard();
        clearRuntimeFocus("gallery");
        state.providersOpen = true;
        providerFlow.leaveChooser();
        providerFlow.restoreTab(state.uiPreferences == null ? AppearanceProviders.Component.SKIN
                : state.uiPreferences.selectedProvidersTab());
        providerFlow.invalidateSkinPreview();
        publish();
    }

    private PresetEditorModel applyPendingPresetName(PresetEditorModel editor) {
        return editorFlow.applyPendingPresetName(editor);
    }

    private void cancelPresetDeletion(UUID presetId, InteractionOrigin origin) {
        galleryFlow.cancelPresetDeletion(presetId, origin);
    }

    private static boolean automaticCheckpointEligible(AppearanceSyncStatus status) {
        return status == AppearanceSyncStatus.PENDING
                || status == AppearanceSyncStatus.ATTEMPTING;
    }

    private CompletableFuture<AppearanceRefresh.Result> refreshLocalAppearance(
            Optional<AppliedAppearance> appearance) {
        state.localAppearance = appearance.orElse(null);
        if (appearanceRefresh.isEmpty() || appearance.isEmpty()) {
            return CompletableFuture.completedFuture(
                    AppearanceRefresh.Result.NOT_APPLICABLE);
        }
        return appearanceRefresh.orElseThrow()
                .afterReconnect(appearance.orElseThrow(), ignored -> {});
    }

    private void refreshLocalAppearance(AppliedAppearance appearance) {
        refreshLocalAppearance(Optional.of(Objects.requireNonNull(appearance, "appearance")));
    }

    private void reconcileAfterLocalRebind(
            CompletableFuture<AppearanceRefresh.Result> localRebind,
            Trigger trigger) {
        currentReconciliationKey().ifPresent(key ->
                reconcileAfterLocalRebind(localRebind, key, trigger));
    }

    private Optional<ClientOperations.ReconciliationKey> currentReconciliationKey() {
        if (state.account == null) {
            return Optional.empty();
        }
        return Optional.of(new ClientOperations.ReconciliationKey(
                state.account.accountId(), state.intentRevision,
                state.providers.skin().minecraftDelivery().activation(),
                state.providers.cape().minecraftDelivery().activation()));
    }

    private ClientOperations.ReconciliationKey reconciliationKey(
            ClientOperations.DurableAppearance appearance) {
        return appearance.reconciliationKey();
    }

    private boolean currentSessionOwns(ClientOperations.DurableAppearance appearance) {
        return appearance.accountId().equals(operations.sessionIdentity().profileId());
    }

    private void reconcileAfterLocalRebind(
            CompletableFuture<AppearanceRefresh.Result> localRebind,
            ClientOperations.ReconciliationKey key,
            Trigger trigger) {
        Objects.requireNonNull(localRebind, "localRebind").whenComplete(
                (ignored, failure) -> onClient(() -> {
                    if (state.providers.minecraftEnabled() && operations.rateLimitRemaining().isPresent()) {
                        armRateLimitRecovery();
                        publish();
                        return;
                    }
                    requestAppearanceReconciliation(key, trigger);
                }));
    }

    private void requestAppearanceReconciliation(
            Trigger trigger) {
        currentReconciliationKey().ifPresent(key ->
                requestAppearanceReconciliation(key, trigger));
    }

    private void requestAppearanceReconciliation(
            ClientOperations.ReconciliationKey key,
            Trigger trigger) {
        if (disposed) return;
        state.syncInProgress = true;
        publish();
        reconciliation.request(key, trigger);
    }

    private void acceptAppearanceReconciliation(
            AccountReconciliation.Request request,
            Optional<ClientOperations.ReconciliationResult> result,
            Optional<ClientOperations.DurableAppearance> durableAfterFailure,
            Throwable failure) {
        DoneRecovery authorization = doneRecovery;
        if (authorization != null && authorization.request == request) {
            boolean cooldown = operations.rateLimitRemaining().isPresent();
            if (cooldown) doneCooldownSuppressed = true;
            if (authorization.clientCurrent() && !authorization.continuationUsed && cooldown) {
                authorization.waiting = true;
            } else if (!authorization.waiting) {
                doneRecovery = null;
            }
        }
        if (!request.publicationCurrent().getAsBoolean()) return;
        UUID currentUserId;
        try {
            currentUserId = operations.sessionIdentity().profileId();
        } catch (RuntimeException unavailableUser) {
            currentUserId = null;
        }
        boolean currentExactAccount = request.key().accountId().equals(currentUserId)
                && (state.account == null || state.account.accountId().equals(currentUserId));
        boolean exactAccountResult = result
                .map(ClientOperations.ReconciliationResult::account)
                .map(AccountState::accountId)
                .filter(request.key().accountId()::equals)
                .isPresent();
        boolean confirmedRemoteChange = failure == null
                ? result.flatMap(ClientOperations.ReconciliationResult::outcome)
                        .map(outcome -> outcome.remoteAppearanceImpact()
                                == com.naocraftlab.skins.core.service.RemoteAppearanceImpact.CONFIRMED_CHANGED)
                        .orElse(false)
                : remoteAppearanceMayHaveChanged(failure);
        if (currentExactAccount
                && state.providers.minecraftEnabled()
                && confirmedRemoteChange
                && (failure != null || exactAccountResult)) {
            serverAppearanceReadiness.ifPresent(coordinator -> {
                try {
                    coordinator.start();
                } catch (RuntimeException readinessFailure) {
                    diagnose(DiagnosticEvent.CLIENT_READINESS_FAILED, readinessFailure);
                }
            });
        }
        if (disposed) {
            return;
        }
        if (result.isEmpty()) {
            durableAfterFailure.ifPresent(appearance ->
                    acceptDurableAfterReconciliationFailure(
                            request, appearance, currentExactAccount));
            return;
        }
        ClientOperations.ReconciliationResult reconciled = result.orElseThrow();
        ClientOperations.DurableAppearance appearance = reconciled.appearance();
        if (!currentExactAccount
                || !exactAccountResult
                || appearance.providers().skin().configurationRevision() < state.providers.skin().configurationRevision()
                || appearance.providers().cape().configurationRevision() < state.providers.cape().configurationRevision()
                || appearance.intentRevision() < request.key().intentRevision()
                || state.account != null
                        && (!state.account.accountId().equals(reconciled.account().accountId())
                                || state.intentRevision > appearance.intentRevision())) {
            return;
        }
        UUID previousActivePresetId = state.activePresetId;
        state.account = reconciled.account();
        state.session = reconciled.session();
        state.remoteProfile = reconciled.session().profile();
        state.currentOfficialSkinId = reconciled.currentOfficialSkinId().orElse(null);
        state.activePresetId = appearance.activePresetId().orElse(null);
        state.providers = appearance.providers();
        state.intentRevision = appearance.intentRevision();
        state.syncStatus = appearance.syncStatus();
        adoptSharedCapeObservation(state.providers);
        appearance.localAppearance().ifPresent(this::refreshLocalAppearance);
        reconciled.outcome().ifPresent(outcome -> {
            PresetApplicationOutcome visible = withoutLegacyRestore(outcome);
            state.lastMutation = visible;
            state.status = mutationMessage(visible, operations.rateLimited());
        });
        if (reconciled.outcome().isEmpty()
                && appearance.syncStatus() == AppearanceSyncStatus.PENDING
                && state.lifecycle != ClientSnapshot.Lifecycle.INITIALIZING) {
            state.status = UiMessage.info("nclskins.status.local_only");
        }
        centerGalleryIfActiveChanged(previousActivePresetId);
        publish();
    }

    private void acceptDurableAfterReconciliationFailure(
            AccountReconciliation.Request request,
            ClientOperations.DurableAppearance appearance,
            boolean currentExactAccount) {
        if (!currentExactAccount
                || !appearance.accountId().equals(request.key().accountId())
                || appearance.providers().skin().configurationRevision() < state.providers.skin().configurationRevision()
                || appearance.providers().cape().configurationRevision() < state.providers.cape().configurationRevision()
                || appearance.intentRevision() < request.key().intentRevision()
                || state.account != null
                        && (state.account.accountId().equals(appearance.accountId())
                                && state.intentRevision > appearance.intentRevision())) {
            return;
        }
        UUID previousActivePresetId = state.activePresetId;
        state.activePresetId = appearance.activePresetId().orElse(null);
        state.providers = appearance.providers();
        state.intentRevision = appearance.intentRevision();
        state.syncStatus = appearance.syncStatus();
        adoptSharedCapeObservation(state.providers);
        appearance.localAppearance().ifPresent(this::refreshLocalAppearance);
        centerGalleryIfActiveChanged(previousActivePresetId);
        publish();
    }

    private void finishAppearanceReconciliation() {
        if (disposed) {
            return;
        }
        if (reconciliation.busy()) return;
        state.syncInProgress = false;
        publish();
    }

    private void applyDurableOuterLayerVisibility(
            com.naocraftlab.skins.client.OuterLayerVisibility visibility) {
        outerLayerVisibilityController.ifPresent(controller -> controller.applyDurable(visibility));
    }

    private void retrySelectedCape() {
        if (!state.busy) {
            if (operations.rateLimitRemaining().isPresent()) {
                armRateLimitRecovery();
                publish();
                return;
            }
            requestAppearanceReconciliation(
                    Trigger.EXPLICIT_RETRY);
        }
    }

    private void retrySession() {
        if (!canRetrySession()) {
            return;
        }
        if (operations.rateLimitRemaining().isPresent()) {
            armRateLimitRecovery();
            publish();
            return;
        }
        long ticket = ++sessionActivitySequence;
        sessionActivityTicket = ticket;
        sessionActivityBaselineGeneration = state.generation;
        sessionActivityAccountId = state.account.accountId();
        state.sessionActivity = ClientSnapshot.SessionActivity.RECONNECTING;
        state.status = UiMessage.info("nclskins.status.checking_session");
        sessionRetryTicket = ticket;
        sessionRetryFeedbackRendered = false;
        sessionRetryFeedbackTicksRemaining = SESSION_RETRY_FEEDBACK_TICKS;
        pendingSessionRetrySettlement = null;
        publish();
        CompletableFuture.supplyAsync(() -> {
                    try {
                        return operations.retrySession();
                    } catch (Exception failure) {
                        throw new CompletionException(failure);
                    }
                }, sessionWorker)
                .whenComplete((result, failure) -> onClient(() ->
                        stageSessionRetrySettlement(ticket, result, failure)));
    }

    private boolean canRetrySession() {
        if (disposed
                || state.busy
                || state.sessionActivity != ClientSnapshot.SessionActivity.NONE
                || state.syncInProgress
                || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED
                || state.account == null
                || (state.session != null && state.session.restartRequired())) {
            return false;
        }
        return snapshot.gallerySessionPresentation()
                == ClientSnapshot.GallerySessionPresentation.OFFLINE_RETRY;
    }

    private void stageSessionRetrySettlement(
            long ticket, ClientOperations.InitialData result, Throwable failure) {
        if (!currentSessionActivity(ticket)) {
            clearSessionRetryFeedback(ticket);
            return;
        }
        SessionRetrySettlement settlement = failure == null
                ? SessionRetrySettlement.success(ticket, Objects.requireNonNull(
                result, "session retry result"))
                : SessionRetrySettlement.failure(ticket, failure);
        if (!sessionRetryFeedbackRendered || sessionRetryFeedbackTicksRemaining > 0) {
            pendingSessionRetrySettlement = settlement;
            return;
        }
        applySessionRetrySettlement(settlement);
    }

    private void acknowledgeSessionRetryFeedbackRendered() {
        if (disposed
                || sessionRetryTicket < 0
                || state.sessionActivity != ClientSnapshot.SessionActivity.RECONNECTING) {
            return;
        }
        sessionRetryFeedbackRendered = true;
    }

    private void advanceSessionRetryFeedback() {
        if (sessionRetryTicket < 0
                || !sessionRetryFeedbackRendered
                || sessionRetryFeedbackTicksRemaining <= 0) {
            return;
        }
        sessionRetryFeedbackTicksRemaining--;
        if (sessionRetryFeedbackTicksRemaining == 0
                && pendingSessionRetrySettlement != null) {
            SessionRetrySettlement settlement = pendingSessionRetrySettlement;
            pendingSessionRetrySettlement = null;
            applySessionRetrySettlement(settlement);
        }
    }

    private void applySessionRetrySettlement(SessionRetrySettlement settlement) {
        if (!currentSessionActivity(settlement.ticket())) {
            clearSessionRetryFeedback(settlement.ticket());
            return;
        }
        long baselineGeneration = sessionActivityBaselineGeneration;
        state.sessionActivity = ClientSnapshot.SessionActivity.NONE;
        if (settlement.failure() != null) {
            state.lifecycle = state.lifecycle == ClientSnapshot.Lifecycle.INITIALIZING
                    ? ClientSnapshot.Lifecycle.READY
                    : state.lifecycle;
            state.rateLimited = state.providers.minecraftEnabled() && operations.rateLimited();
            state.status = operationFailure(settlement.failure());
        } else {
            CompletableFuture<AppearanceRefresh.Result> localRebind =
                    acceptSessionActivityData(settlement.result(), baselineGeneration);
            if (settlement.result().session().valid()) {
                reconcileAfterLocalRebind(
                        localRebind,
                        Trigger.SESSION_REFRESHED);
            }
        }
        clearSessionRetryFeedback(settlement.ticket());
        publish();
    }

    private void clearSessionRetryFeedback(long ticket) {
        if (sessionRetryTicket != ticket) {
            return;
        }
        clearSessionActivity(ticket);
        sessionRetryTicket = -1L;
        sessionRetryFeedbackRendered = false;
        sessionRetryFeedbackTicksRemaining = 0;
        pendingSessionRetrySettlement = null;
    }

    private void clearSessionRetryFeedback() {
        clearSessionActivity(sessionActivityTicket);
        sessionRetryTicket = -1L;
        sessionRetryFeedbackRendered = false;
        sessionRetryFeedbackTicksRemaining = 0;
        pendingSessionRetrySettlement = null;
    }

    private boolean currentSessionActivity(long ticket) {
        if (disposed
                || ticket < 0
                || ticket != sessionActivityTicket
                || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED
                || sessionActivityAccountId == null) {
            return false;
        }
        try {
            return sessionActivityAccountId.equals(operations.sessionIdentity().profileId());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void clearSessionActivity(long ticket) {
        if (ticket != sessionActivityTicket) {
            return;
        }
        sessionActivityTicket = -1L;
        sessionActivityBaselineGeneration = -1L;
        sessionActivityAccountId = null;
        state.sessionActivity = ClientSnapshot.SessionActivity.NONE;
    }

    private void acceptRemoteResult(
            ClientOperations.RemoteResult result, UUID presetToActivate) {
        PresetApplicationOutcome outcome = withoutLegacyRestore(result.outcome());
        state.lastMutation = outcome;
        state.account = result.account();
        state.session = result.session();
        state.remoteProfile = outcome.afterProfile() == null
                ? outcome.beforeProfile()
                : outcome.afterProfile();
        state.currentOfficialSkinId = result.currentOfficialSkinId().orElse(null);
        state.rateLimited = state.providers.minecraftEnabled() && operations.rateLimited();
        UiMessage outcomeStatus = mutationMessage(outcome, state.rateLimited);
        state.status = outcomeStatus;
        if (outcome.result() == MutationResult.APPLIED) {
            if (presetToActivate != null) {
                state.activePresetId = presetToActivate;
            } else {
                clearActivePreset();
            }
        } else if (outcome.result() == MutationResult.PARTIAL
                || outcome.result() == MutationResult.UNKNOWN) {
            clearActivePreset();
        }
        appearanceRefresh.ifPresent(refresh -> refresh.afterMutation(outcome, refreshResult -> {
            if (refreshResult == AppearanceRefresh.Result.DEFERRED
                    && state.lastMutation == outcome
                    && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED
                    && !state.status.literal()) {
                state.status = UiMessage.literal(
                        textResolver.resolve(outcomeStatus)
                                + " "
                                + textResolver.resolve(UiMessage.info(
                                        "nclskins.status.reconnect_refresh")),
                        outcomeStatus.severity());
                publish();
            }
        }));
    }

    private void reportEditorPreviewFailure(
            ViewSpec.Preview failed, String translationKey, boolean capeFailure) {
        editorFlow.reportEditorPreviewFailure(failed, translationKey, capeFailure);
    }

    private void clearEditorPreviewFailure(
            ViewSpec.Preview loaded, String translationKey, boolean capeFailure) {
        editorFlow.clearEditorPreviewFailure(loaded, translationKey, capeFailure);
    }

    private void clearActivePreset() {
        state.activePresetId = null;
    }

    private static PresetApplicationOutcome withoutLegacyRestore(
            PresetApplicationOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        if (!outcome.recoveryActions().contains(RecoveryAction.RESTORE_PREVIOUS_APPEARANCE)) {
            return outcome;
        }
        Set<RecoveryAction> recoveryActions = new HashSet<>(outcome.recoveryActions());
        recoveryActions.remove(RecoveryAction.RESTORE_PREVIOUS_APPEARANCE);
        return new PresetApplicationOutcome(
                outcome.result(),
                outcome.phase(),
                outcome.beforeProfile(),
                outcome.afterProfile(),
                outcome.appliedAppearance(),
                outcome.failureKind(),
                recoveryActions,
                outcome.remoteAppearanceImpact(),
                outcome.userMessage());
    }

    private void queueGalleryScroll(double pixelDelta) {
        galleryFlow.queueGalleryScroll(pixelDelta);
    }

    private void setGalleryPosition(double position) {
        galleryFlow.setGalleryPosition(position);
    }

    private void resetGalleryScroll() {
        galleryFlow.resetGalleryScroll();
    }

    private void centerGalleryIfActiveChanged(UUID previousActivePresetId) {
        galleryFlow.centerGalleryIfActiveChanged(previousActivePresetId);
    }

    private void centerGalleryOnActive() {
        galleryFlow.centerGalleryOnActive();
    }

    private ViewSpec galleryView(
            int width, int height, int mouseX, int mouseY) {
        observeImportIdentity();
        return galleryFlow.galleryView(width, height, mouseX, mouseY);
    }

    private int galleryMaximum() {
        return galleryFlow.galleryMaximum();
    }

    private void queueEditorContentScroll(double pixelDelta) {
        editorFlow.queueEditorContentScroll(pixelDelta);
    }

    private double editorPositionFromScrollbar(int width, int height, double top) {
        return editorFlow.editorPositionFromScrollbar(width, height, top);
    }

    private void setEditorContentPosition(double position) {
        editorFlow.setEditorContentPosition(position);
    }

    private void resetEditorScroll() {
        editorFlow.resetEditorScroll();
    }

    private void initializeEditorCapeCatalog(LocalCapeReference offlineSeed) {
        editorFlow.initializeEditorCapeCatalog(offlineSeed);
    }

    private void installWarmedCapePreviews(UUID accountId, boolean replaceResources) {
        Map<String, byte[]> warmed = operations.warmedCapePreviews(accountId);
        previewAssets.installWarmed(warmed, replaceResources);
    }

    private void warmSavedSkinTextures(AppearanceProviders providers) {
        for (BuiltinProvider provider : BuiltinProvider.values()) {
            if (providers.skin().enabled(provider)) {
                Object skin = providers.skin().observation(provider).value();
                if (skin instanceof ProviderSkin savedSkin) {
                    loadProviderTexture(new ViewSpec.ProviderTexture(savedSkin.sha256(), true, false));
                }
            }
        }
    }

    private boolean clampGalleryScroll() {
        return galleryFlow.clampGalleryScroll();
    }

    private boolean clampEditorScroll() {
        return editorFlow.clampEditorScroll();
    }

    private static double dominantScrollAmount(double horizontalAmount, double verticalAmount) {
        if (!Double.isFinite(horizontalAmount) || !Double.isFinite(verticalAmount)) {
            return 0.0;
        }
        return Math.abs(horizontalAmount) > Math.abs(verticalAmount)
                ? horizontalAmount
                : verticalAmount;
    }

    private void setAddSourceOffset(int offset) {
        catalogImportFlow.setAddSourceOffset(offset);
    }

    private void queueAddSourceScroll(double delta) {
        catalogImportFlow.queueAddSourceScroll(delta);
    }

    private void resetAddSourceScroll() {
        catalogImportFlow.resetAddSourceScroll();
    }

    private void clampAddSourceScroll() {
        catalogImportFlow.clampAddSourceScroll();
    }

    private void updateEditor(java.util.function.UnaryOperator<PresetEditorModel> update) {
        editorFlow.updateEditor(update);
    }

    private void selectEditorVariant(SkinVariant variant) {
        editorFlow.selectEditorVariant(variant);
    }

    private void prepareEditorEvidence(PresetEditorModel editor) {
        editorFlow.prepareEditorEvidence(editor);
    }

    private boolean editorEvidenceStillCurrent(String revision, SkinVariant variant) {
        return editorFlow.editorEvidenceStillCurrent(revision, variant);
    }

    private String editorEvidenceRevision(PresetEditorModel editor) {
        return editorFlow.editorEvidenceRevision(editor);
    }

    private void rememberPreferredSkinVariant(SkinVariant variant) {
        if (state.account == null) {
            return;
        }
        AccountUiPreferences preferences = state.uiPreferences == null
                ? AccountUiPreferences.defaults(state.account.accountId())
                : state.uiPreferences;
        state.uiPreferences = preferences.withPreferredSkinVariant(variant);
        if (catalogImportFlow.addSource() != null) {
            catalogImportFlow.preferredVariantChanged(variant);
        }
        persistUiPreference(() -> {
            operations.setPreferredSkinVariant(variant);
            return null;
        });
    }

    private void submitLocal(ThrowingSupplier<AccountState> operation, UiMessage success) {
        submit(
                UiMessage.info("nclskins.status.saving"),
                operation,
                account -> {
                    state.account = account;
                    state.status = success;
                });
    }

    private void submitProviderRefresh(UiMessage progress,
            java.util.function.Supplier<CompletableFuture<ProviderRefreshResult>> operation) {
        if (disposed || state.busy || providerRefreshInitialPending || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED) return;
        GameSessionTokenSource.SessionIdentity identity;
        try { identity = operations.sessionIdentity(); }
        catch (RuntimeException unavailable) {
            state.status = operationFailure(unavailable);
            publish();
            return;
        }
        ProviderRefreshToken ticket = new ProviderRefreshToken(++providerRefreshSerial, state.generation, identity);
        synchronized (this) {
            providerRefreshTicket = ticket;
            pendingProviderRefresh = null;
            providerRefreshInitialPending = true;
        }
        providerRefreshIdentity = identity;
        state.status = progress;
        publish();
        try {
            operation.get().whenComplete((result, failure) -> {
                if (result == null) {
                    try { onClient(() -> {
                        boolean current = currentProviderRefresh(ticket);
                        clearProviderRefresh(ticket);
                        if (current) {
                            state.status = operationFailure(failure);
                            publish();
                        }
                    }); } catch (RuntimeException rejected) {
                        deferProviderRefresh(new PendingProviderRefresh(ticket, null));
                    }
                    return;
                }
                try { onClient(() -> completeProviderRefresh(ticket, result)); }
                catch (RuntimeException rejected) {
                    providerRefresh.publicationRejected(result);
                    deferProviderRefresh(new PendingProviderRefresh(ticket,
                            ProviderRefreshResult.terminal(result.scope(), ProviderRefreshResult.Status.FAILED)));
                }
            });
        } catch (RuntimeException unavailable) {
            boolean current = currentProviderRefresh(ticket);
            clearProviderRefresh(ticket);
            if (current) {
                state.status = operationFailure(unavailable);
                publish();
            }
        }
    }

    private void drainProviderRefreshCompletion() {
        PendingProviderRefresh pending;
        synchronized (this) {
            pending = pendingProviderRefresh;
            pendingProviderRefresh = null;
        }
        if (pending == null) return;
        if (pending.result() != null) completeProviderRefresh(pending.ticket(), pending.result());
        else {
            boolean current = currentProviderRefresh(pending.ticket());
            clearProviderRefresh(pending.ticket());
            if (current) {
                state.status = UiMessage.error("nclskins.error.save");
                publish();
            }
        }
    }

    private void completeProviderRefresh(ProviderRefreshToken ticket, ProviderRefreshResult result) {
        if (disposed) return;
        boolean current = currentProviderRefresh(ticket);
        clearProviderRefresh(ticket);
        if (current) {
            boolean sameAccount;
            try { sameAccount = state.account != null && state.account.accountId().equals(result.scope().identity().profileId())
                    && result.scope().identity().equals(operations.sessionIdentity()); }
            catch (RuntimeException unavailable) { sameAccount = false; }
            providerPublicationSources = result.scope().request().component() == AppearanceProviders.Component.CAPE
                    ? java.util.Set.copyOf(result.scope().providers()) : java.util.Set.of();
            providerCandidateCheckpoint = sameAccount && !result.superseded()
                    && result.scope().configurationMatches(state.providers) && !providerPublicationSources.isEmpty();
            try {
                if (sameAccount) result.merge(state.providers, Optional.ofNullable(state.localAppearance)).ifPresent(this::acceptProviderChange);
                if (result.outcomes().values().stream().anyMatch(value -> value.status() == ProviderRefreshResult.Status.FAILED))
                    state.status = UiMessage.error("nclskins.error.save");
                observeRateLimit();
                publish();
            } finally { providerPublicationSources = null; providerCandidateCheckpoint = false; }
        }
        providerRefresh.initialPublished(result);
    }

    private boolean currentProviderRefresh(ProviderRefreshToken ticket) {
        if (!ticket.equals(providerRefreshTicket) || !current(ticket.generation())) return false;
        try { return ticket.identity().equals(operations.sessionIdentity()); }
        catch (RuntimeException unavailable) { return false; }
    }

    private synchronized void deferProviderRefresh(PendingProviderRefresh pending) {
        if (!disposed && pending.ticket().equals(providerRefreshTicket)) pendingProviderRefresh = pending;
    }

    private synchronized void clearProviderRefresh(ProviderRefreshToken ticket) {
        if (ticket.equals(providerRefreshTicket)) clearProviderRefresh();
    }

    private synchronized void clearProviderRefresh() {
        providerRefreshTicket = null;
        pendingProviderRefresh = null;
        providerRefreshInitialPending = false;
    }

    private record ProviderRefreshToken(long serial, long generation, GameSessionTokenSource.SessionIdentity identity) {}
    private record PendingProviderRefresh(ProviderRefreshToken ticket, ProviderRefreshResult result) {}

    private <T> void submit(
            UiMessage progress, ThrowingSupplier<T> operation, Consumer<T> completion) {
        submit(progress, operation, completion, ignored -> {});
    }

    private <T> void submitRemote(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Function<T, Optional<PresetApplicationOutcome>> completedOutcome) {
        submit(
                progress,
                operation,
                completion,
                ignored -> {},
                Objects.requireNonNull(completedOutcome, "completedOutcome"));
    }

    private <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion) {
        submit(
                progress,
                operation,
                completion,
                failureCompletion,
                ignored -> Optional.empty());
    }

    private <T> void submit(
            UiMessage progress,
            ThrowingSupplier<T> operation,
            Consumer<T> completion,
            Consumer<Throwable> failureCompletion,
            Function<T, Optional<PresetApplicationOutcome>> completedOutcome) {
        if (disposed || state.busy || state.lifecycle == ClientSnapshot.Lifecycle.CLOSED) {
            return;
        }
        long ticket = ++state.generation;
        state.busy = true;
        state.status = Objects.requireNonNull(progress, "progress");
        publish();
        CompletableFuture.supplyAsync(() -> {
                    try {
                        return operation.get();
                    } catch (Exception failure) {
                        throw new CompletionException(failure);
                    }
                }, worker)
                .whenComplete((result, failure) -> onClient(() -> {
                    boolean refreshServer = failure == null
                            ? remoteAppearanceMayHaveChanged(Objects.requireNonNull(
                                    completedOutcome.apply(result), "completed remote outcome"))
                            : remoteAppearanceMayHaveChanged(failure);
                    if (refreshServer && state.providers.minecraftEnabled()) {
                        serverAppearanceReadiness.ifPresent(coordinator -> {
                            try {
                                coordinator.start();
                            } catch (RuntimeException readinessFailure) {
                                diagnose(
                                        DiagnosticEvent.CLIENT_READINESS_FAILED,
                                        readinessFailure);
                            }
                        });
                    }
                    if (!current(ticket)) {
                        if (result instanceof ClientOperations.InitialData abandoned) abandoned.close();
                        return;
                    }
                    state.busy = false;
                    if (failure != null) {
                        diagnose(DiagnosticEvent.CLIENT_ASYNC_OPERATION_FAILED, failure);
                        state.lifecycle = state.lifecycle == ClientSnapshot.Lifecycle.INITIALIZING
                                ? ClientSnapshot.Lifecycle.READY
                                : state.lifecycle;
                        state.status = operationFailure(failure);
                        failureCompletion.accept(failure);
                    } else {
                        completion.accept(result);
                    }
                    publish();
                }));
    }

    private static boolean remoteAppearanceMayHaveChanged(
            Optional<PresetApplicationOutcome> outcome) {
        return outcome.isPresent()
                && outcome.orElseThrow().remoteAppearanceImpact()
                        == com.naocraftlab.skins.core.service.RemoteAppearanceImpact.CONFIRMED_CHANGED;
    }

    private static boolean remoteAppearanceMayHaveChanged(Throwable failure) {
        Throwable cause = unwrap(failure);
        return cause instanceof RemoteMutationSettlementException settlement
                && settlement.remoteAppearanceImpact()
                        == com.naocraftlab.skins.core.service.RemoteAppearanceImpact.CONFIRMED_CHANGED;
    }

    private boolean current(long ticket) {
        return !disposed
                && ticket == state.generation
                && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED;
    }

    private void publish() {
        galleryAdmissionSource = null;
        if (state.account != null && state.lifecycle != ClientSnapshot.Lifecycle.CLOSED
                && !state.providersOpen && editorFlow.editor() == null && catalogImportFlow.addSource() == null)
            galleryFlow.prepareDraft();
        if (editorFlow.editor() == null
                && (!galleryMainOpen() || snapshot.editor().isPresent() || snapshot.addSource().isPresent())
                && (!state.providersOpen || snapshot.editor().isPresent())) {
            CapeProjection.retirePreviewSkins();
        }
        publishedProviderRefreshPending = providerFlow.refreshPending();
        observeCapeProviderCooldowns();
        notifySelfCapeInputs();
        appearanceRefresh.ifPresent(coordinator -> coordinator.providerVisibility(
                new com.naocraftlab.skins.client.ProviderVisibility(
                        state.providers.skin().order().contains(BuiltinProvider.MINECRAFT),
                        state.providers.cape().order().contains(BuiltinProvider.MINECRAFT))));
        ClientConfiguration configuration;
        try {
            configuration = Objects.requireNonNull(
                    configurationSource.get(), "configuration source result");
        } catch (RuntimeException unavailable) {
            configuration = ClientConfiguration.defaults();
        }
        snapshot = new ClientSnapshot(
                state.lifecycle,
                Optional.ofNullable(state.account),
                Optional.ofNullable(state.session),
                Optional.ofNullable(state.remoteProfile),
                Optional.ofNullable(state.lastMutation),
                Optional.ofNullable(galleryFlow.selectedSkinId()),
                Optional.ofNullable(galleryFlow.selectedPresetId()),
                Optional.ofNullable(state.selectedCapeId),
                Optional.ofNullable(state.currentOfficialSkinId),
                Optional.ofNullable(state.activePresetId),
                Optional.ofNullable(editorFlow.editor()),
                Optional.ofNullable(catalogImportFlow.addSource()),
                state.status,
                state.busy,
                state.rateLimited,
                state.rateLimitProgress,
                state.capeProviderCooldowns,
                galleryFlow.galleryOffset(),
                state.generation,
                state.intentRevision,
                state.syncStatus,
                state.syncInProgress,
                state.sessionActivity,
                skinExtensionEnvironment,
                state.assetEvidence,
                catalogImportFlow.catalogEvidence(),
                configuration.compatibility().hideIncompatibleCatalogSkins(),
                configuration.compatibility().hideIncompatibleGalleryLooks(), state.providers);
        refreshGalleryAdmission();
        reconcileNumericFit();
        ClientSnapshot published = snapshot;
        listeners.forEach(listener -> listener.accept(published));
    }

    private void notifySelfCapeInputs() {
        if (state.account == null) return;
        GameSessionTokenSource.SessionIdentity identity;
        try {
            identity = operations.sessionIdentity();
        } catch (RuntimeException unavailable) {
            return;
        }
        if (!state.account.accountId().equals(identity.profileId())) return;
        Map<BuiltinProvider, SelfCapeSourceInput> inputs = new java.util.EnumMap<>(BuiltinProvider.class);
        for (BuiltinProvider source : BuiltinProvider.values()) {
            if (source.supportsCape() && ProviderRefreshBehavior.of(source, AppearanceProviders.Component.CAPE).sharedPreparation())
                inputs.put(source, new SelfCapeSourceInput(state.providers.cape().enabled(source), state.providers.cape().observation(source)));
        }
        SelfCapeInputs next = new SelfCapeInputs(identity.profileId(), identity.profileName(), Map.copyOf(inputs));
        boolean checkpoint = providerCandidateCheckpoint;
        providerCandidateCheckpoint = false;
        if (next.equals(publishedSelfCapeInputs) && !checkpoint) return;
        publishedSelfCapeInputs = next;
        if (providerPublicationSources == null) capeObservations.selfCapeCandidatesChanged(
                identity.profileId(), identity.profileName(), state.providers);
        else capeObservations.selfCapeCandidatesChanged(identity.profileId(), identity.profileName(),
                state.providers, providerPublicationSources);
    }

    private record SelfCapeInputs(UUID accountId, String canonicalName, Map<BuiltinProvider, SelfCapeSourceInput> sources) {}
    private record SelfCapeSourceInput(boolean enabled, ProviderObservation<ProviderCape> observation) {}

    private boolean refreshSkinExtensionEnvironment() {
        skinExtensionEnvironmentInitialized = true;
        SkinExtensionEnvironment refreshed;
        try {
            SkinExtensionEnvironmentSource.Snapshot source = Objects.requireNonNull(
                    skinExtensionEnvironmentSource.snapshot(), "environment snapshot");
            EnumMap<SkinConsumer, SkinConsumerState> states = new EnumMap<>(SkinConsumer.class);
            for (SkinExtensionEnvironmentSource.Consumer consumer
                    : SkinExtensionEnvironmentSource.Consumer.values()) {
                states.put(
                        SkinConsumer.valueOf(consumer.name()),
                        SkinConsumerState.valueOf(source.consumers().get(consumer).name()));
            }
            refreshed = new SkinExtensionEnvironment(source.generation(), states, source.cpmPresent());
        } catch (RuntimeException unavailable) {
            refreshed = SkinExtensionEnvironment.unknown(0);
        }
        if (refreshed.equals(skinExtensionEnvironment)) {
            return false;
        }
        skinExtensionEnvironment = refreshed;
        return true;
    }

    private void onClient(Runnable action) {
        if (clientExecutor.isClientThread()) {
            action.run();
        } else {
            clientExecutor.execute(action);
        }
    }

    private void ensureNotDisposed() {
        if (disposed) {
            throw new IllegalStateException("Client runtime is closed");
        }
    }

    private SkinVariant currentPlayerVariant() {
        return currentPlayerAppearance()
                .map(CurrentPlayerAppearanceSource.PlayerAppearance::model)
                .map(model -> model == com.naocraftlab.skins.client.SkinModel.SLIM
                        ? SkinVariant.SLIM
                        : SkinVariant.CLASSIC)
                .orElse(SkinVariant.CLASSIC);
    }

    private SkinVariant preferredSkinVariant() {
        return Optional.ofNullable(state.uiPreferences)
                .flatMap(AccountUiPreferences::preferredSkinVariant)
                .orElseGet(this::currentPlayerVariant);
    }

    private AppearancePreset findPreset(UUID id) {
        if (id == null || state.account == null) {
            return null;
        }
        return state.account.presets().stream().filter(preset -> preset.id().equals(id)).findFirst().orElse(null);
    }

    private SkinAsset findSkin(UUID id) {
        if (id == null || state.account == null) {
            return null;
        }
        return state.account.skinAssets().stream().filter(skin -> skin.id().equals(id)).findFirst().orElse(null);
    }

    private static UiMessage fileImportFailure(Throwable failure) {
        return UiMessage.error(unwrap(failure) instanceof PngValidationException
                ? "nclskins.error.png" : "nclskins.add_source.file_io_error");
    }

    private void clearFileImportError() {
        boolean typedFailure = catalogImportFlow.clearImportFailure();
        if (catalogImportFlow.addSource() != null && (typedFailure || state.status.key().equals("nclskins.error.png")
                || state.status.key().equals("nclskins.add_source.file_io_error"))) {
            state.status = UiMessage.info("nclskins.add_source.title");
            clampAddSourceScroll();
            publish();
        }
    }

    private NormalizedSkin readPng(Path path) {
        try {
            return operations.loadLocalSkin(path);
        } catch (IOException | PngValidationException failure) {
            throw new CompletionException(failure);
        }
    }

    private static UiMessage sessionMessage(SessionValidation validation) {
        String key = switch (validation.status()) {
            case UNCHECKED -> "nclskins.status.library_loaded";
            case VALID -> "nclskins.session.message.valid";
            case EXPIRED -> "nclskins.session.message.expired";
            case OFFLINE_OR_INVALID -> offlineMessageKey(validation.failureKind());
            case UUID_MISMATCH -> "nclskins.session.message.uuid_mismatch";
            case NOT_ENTITLED -> "nclskins.session.message.not_entitled";
            case PROFILE_RESTRICTED -> "nclskins.session.message.restricted";
        };
        return switch (validation.status()) {
            case UNCHECKED -> UiMessage.info(key);
            case VALID -> UiMessage.success(key);
            default -> UiMessage.error(key);
        };
    }

    private static String offlineMessageKey(ApiFailureKind failureKind) {
        if (failureKind == null) {
            return "nclskins.session.message.check_failed";
        }
        return switch (failureKind) {
            case TOKEN_UNAVAILABLE -> "nclskins.session.message.offline";
            case INVALID_SESSION -> "nclskins.session.message.offline";
            case NETWORK, SERVER_ERROR -> "nclskins.session.message.service_unavailable";
            case RATE_LIMITED -> "nclskins.session.message.rate_limited";
            case INVALID_RESPONSE, REDIRECT_REJECTED -> "nclskins.session.message.invalid_response";
            case SESSION_EXPIRED -> "nclskins.session.message.expired";
            case FORBIDDEN, NOT_FOUND -> "nclskins.session.message.check_failed";
        };
    }

    private static UiMessage mutationMessage(PresetApplicationOutcome outcome, boolean rateLimited) {
        if (rateLimited || outcome.optionalFailureKind().filter(ApiFailureKind.RATE_LIMITED::equals).isPresent()) {
            return UiMessage.error("nclskins.session.message.rate_limited");
        }
        String key = switch (outcome.result()) {
            case APPLIED -> "nclskins.mutation.applied";
            case PARTIAL -> "nclskins.mutation.partial";
            case UNKNOWN -> "nclskins.mutation.unknown";
            case FAILED -> "nclskins.mutation.failed";
            case SESSION_EXPIRED -> "nclskins.session.message.expired";
        };
        return outcome.result() == MutationResult.APPLIED ? UiMessage.success(key) : UiMessage.error(key);
    }

    private static UiMessage operationFailure(Throwable failure) {
        Throwable cause = unwrap(failure);
        if (cause instanceof LibraryOperationException libraryFailure
                && libraryFailure.code() == LibraryOperationException.Code.SKIN_IN_USE) {
            return UiMessage.literal(
                    "Delete dependent presets first, then delete this skin.",
                    UiMessage.Severity.ERROR);
        }
        return UiMessage.error("nclskins.error.save");
    }

    private static String publicImportFailureKey(Throwable failure, boolean player) {
        Throwable cause = unwrap(failure);
        if (!(cause instanceof PublicSkinImportException importFailure)) {
            return player
                    ? "nclskins.add_source.player_failed"
                    : "nclskins.add_source.url_failed";
        }
        if (player) {
            return switch (importFailure.code()) {
                case INVALID_IDENTIFIER -> "nclskins.add_source.player_invalid_identifier";
                case PROFILE_NOT_FOUND -> "nclskins.add_source.player_not_found";
                case RATE_LIMITED -> "nclskins.add_source.player_rate_limited";
                case SERVICE_UNAVAILABLE, NETWORK_FAILURE -> "nclskins.add_source.player_service_unavailable";
                case PROFILE_REJECTED -> "nclskins.add_source.player_rejected";
                case OVERSIZED -> "nclskins.add_source.player_oversized";
                default -> "nclskins.add_source.player_failed";
            };
        }
        return switch (importFailure.code()) {
            case UNSAFE_URL -> "nclskins.add_source.url_unsafe";
            case REDIRECT_REJECTED -> "nclskins.add_source.url_redirect_rejected";
            case SITE_BLOCKED -> "nclskins.add_source.url_site_blocked";
            case RATE_LIMITED -> "nclskins.add_source.url_rate_limited";
            case NETWORK_FAILURE, SERVICE_UNAVAILABLE -> "nclskins.add_source.url_network_failure";
            case OVERSIZED -> "nclskins.add_source.url_oversized";
            case INVALID_PNG -> "nclskins.add_source.url_invalid_file";
            default -> "nclskins.add_source.url_failed";
        };
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static Set<UUID> ids(List<? extends Object> values) {
        Set<UUID> ids = new HashSet<>();
        for (Object value : values) {
            if (value instanceof SkinAsset skin) {
                ids.add(skin.id());
            } else if (value instanceof AppearancePreset preset) {
                ids.add(preset.id());
            }
        }
        return Set.copyOf(ids);
    }

    @FunctionalInterface
    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    private static Optional<PersonalCatalogAction> personalCatalogAction(
            String widgetId, String prefix) {
        String value = widgetId.substring(prefix.length());
        int separator = value.indexOf(':');
        if (separator <= 0 || separator == value.length() - 1) {
            return Optional.empty();
        }
        String collectionId = value.substring(0, separator);
        String sha256 = value.substring(separator + 1);
        return sha256.matches("[0-9a-f]{64}")
                ? Optional.of(new PersonalCatalogAction(collectionId, sha256))
                : Optional.empty();
    }

    private record SessionRetrySettlement(
            long ticket, ClientOperations.InitialData result, Throwable failure) {
        private SessionRetrySettlement {
            if (ticket < 0 || (result == null) == (failure == null)) {
                throw new IllegalArgumentException("session retry settlement must have one outcome");
            }
        }

        private static SessionRetrySettlement success(
                long ticket, ClientOperations.InitialData result) {
            return new SessionRetrySettlement(
                    ticket, Objects.requireNonNull(result, "result"), null);
        }

        private static SessionRetrySettlement failure(long ticket, Throwable failure) {
            return new SessionRetrySettlement(
                    ticket, null, Objects.requireNonNull(failure, "failure"));
        }
    }

    private final class State {
        private AppearanceProviders providers =
                AppearanceProviders.initial();
        private ClientSnapshot.Lifecycle lifecycle = ClientSnapshot.Lifecycle.NEW;
        private AccountState account;
        private SessionValidation session;
        private RemoteProfile remoteProfile;
        private PresetApplicationOutcome lastMutation;

        private String selectedCapeId;
        private UUID currentOfficialSkinId;
        private UUID activePresetId;

        private AccountUiPreferences uiPreferences;
        private OwnedCapeInventory ownedCapes;
        private UiMessage status = UiMessage.info("nclskins.status.loading");
        private boolean busy;
        private boolean rateLimited;
        private Optional<ClientSnapshot.RateLimitProgress> rateLimitProgress = Optional.empty();
        private Map<BuiltinProvider, Duration> capeProviderCooldowns = Map.of();
        private long intentRevision;
        private AppearanceSyncStatus syncStatus = AppearanceSyncStatus.LOCAL_ONLY;
        private AppliedAppearance localAppearance;
        private boolean syncInProgress;
        private ClientSnapshot.SessionActivity sessionActivity =
                ClientSnapshot.SessionActivity.NONE;

        private boolean providersOpen;
        private boolean editorReturnsToProviders;
        private boolean galleryReturnsToProviders;

        private long generation;
        private long galleryScreenGeneration;
        private boolean readyData;
        private final Map<UUID, SkinFeatureEvidence> assetEvidence = new LinkedHashMap<>();

        private ScreenDestination requestedDestination;
        private ScreenDestination rootDestination = ScreenDestination.GALLERY;

        private void resetForReopen() {
            requestedDestination = null;
            rootDestination = ScreenDestination.GALLERY;
            boolean retainReadyData = readyData && account != null;
            readyData = retainReadyData;
            generation++;
            lifecycle = ClientSnapshot.Lifecycle.NEW;
            galleryScreenGeneration++;
            if (!retainReadyData) {
                account = null;
                session = null;
                remoteProfile = null;
                selectedCapeId = null;
                currentOfficialSkinId = null;
                activePresetId = null;
                uiPreferences = null;
                ownedCapes = null;
                providers = AppearanceProviders.initial();
                intentRevision = 0;
                syncStatus = AppearanceSyncStatus.LOCAL_ONLY;
                localAppearance = null;
            }
            lastMutation = null;
            status = UiMessage.info("nclskins.status.loading");
            busy = false;
            rateLimited = false;
            rateLimitProgress = Optional.empty();
            capeProviderCooldowns = Map.of();
            syncInProgress = false;
            sessionActivity = ClientSnapshot.SessionActivity.NONE;
            providersOpen = false;
            editorReturnsToProviders = false;
            galleryReturnsToProviders = false;
            if (!retainReadyData) {
                assetEvidence.clear();
            }
            galleryFlow.resetSession();
            editorFlow.resetSession();
            catalogImportFlow.resetSession();
            providerFlow.resetSession();
        }
    }
    private boolean dispatchGalleryAction(String widgetId, boolean reverse, InteractionOrigin origin) {
        return galleryFlow.dispatchGalleryAction(widgetId, reverse, origin);
    }

    private boolean dispatchEditorAction(String widgetId, boolean reverse, InteractionOrigin origin) {
        return editorFlow.dispatchEditorAction(widgetId, reverse, origin);
    }

    private boolean dispatchCatalogImportAction(String widgetId, boolean reverse, InteractionOrigin origin) {
        return catalogImportFlow.dispatchCatalogImportAction(widgetId, reverse, origin);
    }

    private boolean dispatchProviderAction(String widgetId, boolean reverse, InteractionOrigin origin) {
        return providerFlow.dispatchProviderAction(widgetId, reverse, origin);
    }

    private ViewSpec presentProvider(int width, int height) {
        return providerFlow.presentProvider(width, height);
    }

    private ViewSpec presentEditor(int width, int height) {
        return editorFlow.presentEditor(width, height);
    }

    private ViewSpec presentCatalogImport(int width, int height) {
        return catalogImportFlow.presentCatalogImport(width, height);
    }
}
