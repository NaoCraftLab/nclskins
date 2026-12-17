package com.naocraftlab.skins.compat.client.identifier.mixin;

import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureHandle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ExternalTextureProvider.class)
public interface ExternalSkinProviderAccessor {
    @Accessor("handle")
    TextureHandle ncl$getHandle();
}
