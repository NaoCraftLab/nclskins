package com.naocraftlab.skins.buildlogic.probe;

import com.naocraftlab.skins.compat.client.identifier.measurement.AvatarBodyCapture;
import com.naocraftlab.skins.compat.cpm.CpmIntegration;
import com.naocraftlab.skins.compat.cpm.CpmNeutralBody;
import com.tom.cpm.shared.config.Player;
import org.joml.Matrix4f;

public final class CpmDirectBodyCapture {
    public static void install() {
        CpmExtractionBodyProbe.measurement = avatar -> {
            if (!AvatarBodyCapture.excludes(avatar)) return false;
            var player = (Player<?>) CpmExtractionBodyProbe.measurementPlayers.get(CpmExtractionBodyProbe.AccessoryProjection.profile);
            if (player == null) throw new AssertionError("missing owned measurement player");
            var source = CpmIntegration.source(player);
            if (source == null || !source.active() || !source.location().equals(avatar.appearance.skin().location())
                    || source.model() != avatar.appearance.model()) throw new AssertionError("foreign measurement source");
            var live = player.getModelDefinition0();
            var selected = CpmNeutralBody.select(player, live);
            if (live == null || selected == live || selected != null && !CpmNeutralBody.neutral(player, selected))
                throw new AssertionError("measurement must select reference or independent neutral definition");
            AvatarBodyCapture.root(avatar, new Matrix4f());
            CpmNeutralGeometryProbe.capture(selected, AvatarBodyCapture::vertex);
            return true;
        };
    }
}
