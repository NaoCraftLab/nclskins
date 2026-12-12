package com.naocraftlab.skins.compat.cpm.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.naocraftlab.skins.compat.cpm.OwnedCpmDefinition;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.tom.cpm.shared.definition.ModelDefinition", remap = false)
abstract class CpmResolutionMixin {
    @WrapOperation(method = "resolveAll()V",
            at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;exceptionally(Ljava/util/function/Function;)Ljava/util/concurrent/CompletableFuture;"),
            require = 1, expect = 1, allow = 1)
    private CompletableFuture<?> nclskins$resolution(CompletableFuture<?> chain, Function<?, ?> handler,
            Operation<CompletableFuture<?>> original) {
        var terminal = original.call(chain, handler);
        if ((Object) this instanceof OwnedCpmDefinition owned) owned.retainResolution(terminal);
        return terminal;
    }
}
