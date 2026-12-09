package com.naocraftlab.skins.compat.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;

final class CapeGuiSubmission {
    static ScreenRectangle scissor(GuiGraphicsExtractor graphics) {
        return graphics.peekScissorStack();
    }

    static void submit(GuiGraphicsExtractor graphics, GuiElementRenderState state) {
        graphics.submitGuiElementRenderState(state);
    }

    private CapeGuiSubmission() {}
}