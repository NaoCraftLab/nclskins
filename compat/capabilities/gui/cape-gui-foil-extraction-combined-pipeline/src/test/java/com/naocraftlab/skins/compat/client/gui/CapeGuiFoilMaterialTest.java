package com.naocraftlab.skins.compat.client.gui;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import org.joml.Matrix3x2f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CapeGuiFoilMaterialTest {
    @Test
    void submittedBlitKeepsClipPoseTextureAndSourceRegion() {
        var pose = new Matrix3x2f().translate(2, 3);
        var clip = new ScreenRectangle(9, 11, 4, 5);
        var texture = TextureSetup.noTexture();
        var blit = CapeGuiFoilMaterial.blit(texture, pose, clip, 4, 5, 10, 16,
                8, 4, 24, 12, 64, 32);
        pose.identity();
        assertSame(texture, blit.textureSetup());
        assertSame(clip, blit.scissorArea());
        assertEquals(clip, blit.bounds());
        assertEquals(2f, blit.pose().m20());
        assertEquals(3f, blit.pose().m21());
        assertEquals(4, blit.x0());
        assertEquals(5, blit.y0());
        assertEquals(14, blit.x1());
        assertEquals(21, blit.y1());
        assertEquals(.125f, blit.u0());
        assertEquals(.5f, blit.u1());
        assertEquals(.125f, blit.v0());
        assertEquals(.5f, blit.v1());
        assertEquals(-1, blit.color());
        assertNotNull(blit.pipeline());
    }
}
