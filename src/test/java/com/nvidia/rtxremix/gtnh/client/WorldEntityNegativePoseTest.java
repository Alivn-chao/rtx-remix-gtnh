package com.nvidia.rtxremix.gtnh.client;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL11.GL_BACK;
import static org.lwjgl.opengl.GL11.GL_CCW;
import static org.lwjgl.opengl.GL11.GL_CW;
import static org.lwjgl.opengl.GL11.GL_FRONT;

class WorldEntityNegativePoseTest {
    @Test
    void distinguishesBackhandMirroredStateFromStorageDrawerGuiState() {
        // Backhand 1st-person offhand: GL_CCW + GL_FRONT cull
        assertTrue(WorldEntityCapture.isFrontFaceInverted(GL_CCW, GL_FRONT));
        // Backhand 3rd-person offhand: GL_CW + GL_BACK cull
        assertTrue(WorldEntityCapture.isFrontFaceInverted(GL_CW, GL_BACK));
        // Storage Drawers renderFastItem: standard GL_CCW + GL_BACK cull
        assertFalse(WorldEntityCapture.isFrontFaceInverted(GL_CCW, GL_BACK));
        // Double inversion cancels back to standard CCW
        assertFalse(WorldEntityCapture.isFrontFaceInverted(GL_CW, GL_FRONT));
    }

    @Test
    void selectsExactPowerOfTwoScaleForFlattenedStorageDrawerPoses() {
        // 1-slot drawer: 0.03125 x 0.03125 x -0.0001
        var drawer1 = new Matrix4f().scale(0.03125f, 0.03125f, -0.0001f);
        assertEquals(2, WorldEntityCapture.shortestPoseAxis(drawer1));
        float scale1 = WorldEntityCapture.reconditionColumnScale(drawer1, 2);
        assertEquals(-256.0f, scale1);
        WorldEntityCapture.scalePoseColumn(drawer1, 2, scale1);
        assertTrue(drawer1.determinant3x3() > 1.0e-5f);

        // 4-slot drawer: 0.015625 x 0.015625 x -0.0001
        var drawer4 = new Matrix4f().scale(0.015625f, 0.015625f, -0.0001f);
        assertEquals(2, WorldEntityCapture.shortestPoseAxis(drawer4));
        float scale4 = WorldEntityCapture.reconditionColumnScale(drawer4, 2);
        assertEquals(-128.0f, scale4);
        WorldEntityCapture.scalePoseColumn(drawer4, 2, scale4);
        assertTrue(drawer4.determinant3x3() > 1.0e-6f);

        // Non-flattened unit reflection
        var unit = new Matrix4f().scale(1f, 1f, -1f);
        assertEquals(-1.0f, WorldEntityCapture.reconditionColumnScale(unit, 2));
    }
}
