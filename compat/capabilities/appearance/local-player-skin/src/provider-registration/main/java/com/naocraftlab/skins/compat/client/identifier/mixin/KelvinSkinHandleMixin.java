package com.naocraftlab.skins.compat.client.identifier.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.NativeImage;
import com.naocraftlab.skins.compat.client.identifier.KelvinSkinRegistration;
import java.util.function.Supplier;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureResources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "diy.y2k.five.kelvin.EarsHandle", remap = false)
abstract class KelvinSkinHandleMixin {
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/TextureResources;from2dImage(Ljava/util/function/Supplier;Lcom/mojang/blaze3d/platform/NativeImage;)Lnet/minecraft/client/renderer/texture/TextureResources;"),
            remap = false, require = 1, expect = 1, allow = 1)
    private TextureResources ncl$uploadSkin(Supplier<String> name, NativeImage image, Operation<TextureResources> original) {
        var registration = KelvinSkinRegistration.pending(image);
        if (registration == null) return original.call(name, image);
        registration.admit();
        TextureResources resources = original.call(name, image);
        registration.capture((TextureHandle) (Object) this, resources);
        return resources;
    }
}
