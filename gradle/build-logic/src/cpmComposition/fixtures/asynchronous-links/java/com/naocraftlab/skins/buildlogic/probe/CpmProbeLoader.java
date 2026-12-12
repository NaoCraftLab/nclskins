package com.naocraftlab.skins.buildlogic.probe;

import com.tom.cpm.shared.config.Player;
import com.tom.cpm.shared.config.ResourceLoader.ResourceEncoding;
import com.tom.cpm.shared.definition.Link;
import com.tom.cpm.shared.definition.ModelDefinition;
import com.tom.cpm.shared.definition.ModelDefinitionLoader;
import com.tom.cpm.shared.editor.Editor;
import com.tom.cpm.shared.editor.project.JsonMap;
import com.tom.cpm.shared.editor.project.ProjectFile;
import com.tom.cpm.shared.editor.project.ProjectIO;
import com.tom.cpm.shared.editor.project.ProjectReader;
import com.tom.cpm.shared.editor.template.EditorTemplate;
import com.tom.cpm.shared.parts.IModelPart;
import com.tom.cpm.shared.parts.IResolvedModelPart;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

abstract class CpmProbeLoader<P> extends ModelDefinitionLoader<P> {
    CpmProbeLoader(Function<P, Player<?>> player, Function<P, UUID> uuid, Function<P, String> name) {
        super(player, uuid, name);
    }

    abstract byte[] resource(Link link, ResourceEncoding encoding, ModelDefinition definition);

    @Override public final CompletableFuture<Link.ResolvedLink> load(Link link, ResourceEncoding encoding, ModelDefinition definition) {
        return CompletableFuture.completedFuture(new Link.ResolvedLink(resource(link, encoding, definition)));
    }

    static void read(Editor editor, ProjectFile file) throws Exception {
        var reader = new ProjectReader(file, Runnable::run);
        ProjectIO.loadProject(editor, reader);
        reader.loadFuture().get(5, TimeUnit.SECONDS);
    }

    static EditorTemplate template(Editor editor, JsonMap json) throws IOException {
        var result = EditorTemplate.load(editor, json);
        if (!result.isDone()) throw new AssertionError("Prepared template escaped invocation");
        return result.getNow(null);
    }

    static IResolvedModelPart resolve(IModelPart part) throws Exception {
        return part.resolve().get(5, TimeUnit.SECONDS);
    }
}
