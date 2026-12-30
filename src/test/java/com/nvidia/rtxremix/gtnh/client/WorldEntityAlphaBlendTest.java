package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL11.GL_ONE;
import static org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_SRC_COLOR;
import static org.lwjgl.opengl.GL11.GL_ZERO;
import static org.lwjgl.opengl.GL14.GL_FUNC_ADD;
import static org.lwjgl.opengl.GL14.GL_FUNC_REVERSE_SUBTRACT;

class WorldEntityAlphaBlendTest {
    @Test
    void glintRequiresTheBoundLiveGlintTextureAndVanillaAdditiveState() {
        assertTrue(WorldEntityCapture.supportsAdditiveGlintBlend(GL_SRC_COLOR, GL_ONE, GL_FUNC_ADD, GL_FUNC_ADD, 7, 7));
        // A mod overlay, a stale name after reload, and missing textures must stay on the host path.
        assertFalse(WorldEntityCapture.supportsAdditiveGlintBlend(GL_SRC_COLOR, GL_ONE, GL_FUNC_ADD, GL_FUNC_ADD, 7, 8));
        assertFalse(WorldEntityCapture.supportsAdditiveGlintBlend(GL_SRC_COLOR, GL_ONE, GL_FUNC_ADD, GL_FUNC_ADD, 0, 0));
        assertFalse(WorldEntityCapture.supportsAdditiveGlintBlend(GL_ONE, GL_ONE, GL_FUNC_ADD, GL_FUNC_ADD, 7, 7));
        assertFalse(WorldEntityCapture.supportsAdditiveGlintBlend(GL_SRC_ALPHA, GL_ONE, GL_FUNC_ADD, GL_FUNC_ADD, 7, 7));
        assertFalse(WorldEntityCapture.supportsAdditiveGlintBlend(GL_SRC_COLOR, GL_ONE, GL_FUNC_ADD,
                GL_FUNC_REVERSE_SUBTRACT, 7, 7));
    }

    @Test
    void recognizesOnlyOrdinarySourceOverRgb() {
        assertTrue(WorldEntityCapture.supportsAlphaBlend(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA,
                GL_FUNC_ADD, GL_ONE, GL_ZERO, GL_FUNC_ADD));
        assertTrue(WorldEntityCapture.supportsAlphaBlend(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA,
                GL_FUNC_ADD, GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_FUNC_ADD));
        assertFalse(WorldEntityCapture.supportsAlphaBlend(GL_SRC_ALPHA, GL_ONE,
                GL_FUNC_ADD, GL_ONE, GL_ZERO, GL_FUNC_ADD));
        assertFalse(WorldEntityCapture.supportsAlphaBlend(GL_ONE, GL_ONE_MINUS_SRC_ALPHA,
                GL_FUNC_ADD, GL_ONE, GL_ZERO, GL_FUNC_ADD));
        assertFalse(WorldEntityCapture.supportsAlphaBlend(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA,
                GL_FUNC_REVERSE_SUBTRACT, GL_ONE, GL_ZERO, GL_FUNC_ADD));
    }
}
