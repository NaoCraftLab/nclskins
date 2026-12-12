package com.naocraftlab.skins.compat.cpm.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.naocraftlab.skins.compat.cpm.CpmProjectImportScope;
import com.tom.cpm.shared.config.ResourceLoader.ResourceEncoding;
import com.tom.cpm.shared.definition.Link;
import com.tom.cpm.shared.editor.Editor;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.tom.cpm.shared.editor.template.EditorTemplate", remap = false)
abstract class CpmProjectAsyncTemplateMixin implements CpmProjectImportScope.TemplateAccess {
    @WrapOperation(method = "load(Lcom/tom/cpm/shared/editor/Editor;Lcom/tom/cpm/shared/editor/project/JsonMap;)Ljava/util/concurrent/CompletableFuture;",
            at = @At(value = "INVOKE", target = "Lcom/tom/cpm/shared/editor/template/EditorTemplate;getLink(Lcom/tom/cpm/shared/definition/Link;)Ljava/util/concurrent/CompletableFuture;"),
            require = 1, expect = 1, allow = 1)
    private static CompletableFuture<Link.ResolvedLink> nclskins$projectTemplate(Link link,
            Operation<CompletableFuture<Link.ResolvedLink>> original, Editor editor) throws IOException {
        if (!CpmProjectImportScope.owns(editor)) return original.call(link);
        try (var input = CpmProjectImportScope.template(editor, link, ResourceEncoding.NO_ENCODING, null)) {
            return CompletableFuture.completedFuture(new Link.ResolvedLink(input.readAllBytes()));
        }
    }
}
