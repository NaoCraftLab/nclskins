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
import com.tom.cpm.shared.editor.template.EditorTemplate;
import com.tom.cpm.shared.parts.IModelPart;
import com.tom.cpm.shared.parts.IResolvedModelPart;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.util.function.Function;

abstract class CpmProbeLoader<P> extends ModelDefinitionLoader<P> {
    CpmProbeLoader(Function<P, Player<?>> player, Function<P, UUID> uuid, Function<P, String> name) {
        super(player, uuid, name);
    }

    abstract byte[] resource(Link link, ResourceEncoding encoding, ModelDefinition definition);

    @Override public final InputStream load(Link link, ResourceEncoding encoding, ModelDefinition definition) {
        return new ByteArrayInputStream(resource(link, encoding, definition));
    }

    static void read(Editor editor, ProjectFile file) throws IOException {
        ProjectIO.loadProject(editor, file);
    }

    static EditorTemplate template(Editor editor, JsonMap json) throws IOException {
        return EditorTemplate.load(editor, json);
    }

    static IResolvedModelPart resolve(IModelPart part) throws IOException {
        return part.resolve();
    }
}
