package com.naocraftlab.skins.compat.client.identifier;

import com.mojang.blaze3d.platform.NativeImage;
import com.naocraftlab.skins.compat.client.identifier.mixin.ExternalSkinProviderAccessor;
import com.naocraftlab.skins.compat.client.identifier.mixin.TextureManagerEntryProviderAccessor;
import com.naocraftlab.skins.compat.client.identifier.mixin.TextureManagerProviderAccessor;
import com.naocraftlab.skins.runtime.CapeProjection;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;

public final class KelvinSkinRegistration {
    private static final Map<NativeImage, KelvinSkinRegistration> PENDING = new IdentityHashMap<>();
    private final FeatureSkinTextureDownloader owner;
    private final TextureManager manager;
    private final Identifier location;
    private TextureHandle handle;
    private TextureResources resources;
    private TextureProvider<?, ?> provider;

    private KelvinSkinRegistration(FeatureSkinTextureDownloader owner, TextureManager manager, Identifier location) {
        this.owner = owner;
        this.manager = manager;
        this.location = location;
    }

    public static synchronized KelvinSkinRegistration bind(NativeImage image, FeatureSkinTextureDownloader owner,
            TextureManager manager, Identifier location) {
        var registration = new KelvinSkinRegistration(owner, manager, location);
        if (PENDING.putIfAbsent(image, registration) != null) throw new IllegalStateException("Skin image already bound");
        return registration;
    }

    public static synchronized KelvinSkinRegistration pending(NativeImage image) {
        return PENDING.get(image);
    }

    public static synchronized void handOffToVanilla(NativeImage image) {
        PENDING.remove(image);
    }

    public void finishImage(NativeImage image) {
        synchronized (KelvinSkinRegistration.class) {
            if (!PENDING.remove(image, this)) return;
        }
        image.close();
    }

    public void admit() {
        if (handle != null || !owner.mayPublish(location)) throw new CancellationException();
    }

    public void capture(TextureHandle handle, TextureResources resources) {
        this.handle = handle;
        this.resources = resources;
        owner.onExternalClose(this::release);
    }

    public CompletableFuture<ClientAsset.Texture> track(NativeImage image, CompletableFuture<ClientAsset.Texture> result,
            Executor client) {
        return result.whenComplete((texture, failure) -> finishImage(image)).thenCompose(texture -> {
            if (handle == null) return CompletableFuture.completedFuture(texture);
            return CompletableFuture.supplyAsync(() -> {
                provider = installed();
                if (provider == null || !location.equals(texture.texturePath()) || !owner.mayPublish(location)) {
                    throw new CancellationException();
                }
                int[] pixels = ((SneakyUnmodifiedSkinPixels) (Object) image).nclskins$takeUnmodifiedSkinPixels();
                if (pixels != null) CapeProjection.skinTextureReady(location.toString(), pixels, provider);
                return texture;
            }, client);
        });
    }

    private TextureProvider<?, ?> installed() {
        Object entry = ((TextureManagerProviderAccessor) manager).ncl$getEntries().get(location);
        if (!(entry instanceof TextureManagerEntryProviderAccessor access)) return null;
        var candidate = access.ncl$getProvider();
        return candidate instanceof ExternalSkinProviderAccessor external && external.ncl$getHandle() == handle
                ? candidate : null;
    }

    private void release() {
        try {
            var current = installed();
            if (current != null && (provider == null || provider == current)) manager.release(location);
        } finally {
            resources.close();
        }
    }
}
