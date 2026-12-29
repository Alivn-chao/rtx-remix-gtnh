package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.CapturedEntityGeometry.CutoutCoverage;
import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelSkeletonHead;
import net.minecraft.client.model.TexturedQuad;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldEntityTextureTest {
    @Test
    void placedZombieHeadKeepsTheBaseAndOnlyDropsACompletelyEmptyOuterSkin() throws Exception {
        // Et Futurum ModelHead(64) draws both boxes, even for textures with no hat.
        var base = headBox(0, 0);
        var hat = headBox(32, 0.5f);
        for (int scale : new int[] {1, 2}) {
            int size = 64 * scale;
            var pixels = ByteBuffer.allocate(size * size * 4 + 8).position(8);
            for (int y = 0; y < 16 * scale; y++) {
                for (int x = 0; x < 32 * scale; x++) pixels.put(8 + 4 * (y * size + x) + 3, (byte) 255);
            }
            var skin = new CutoutCoverage(pixels, size, size);
            assertEquals(8, pixels.position());
            assertFalse(skin.empty(base));
            assertTrue(skin.empty(hat));
            assertFalse(skin.empty(hat.withTextureTransform(new Matrix4f().translation(-0.5f, 0, 0))));
            assertFalse(skin.empty(hat.withTextureTransform(new Matrix4f().translation(1, 0, 0))));
            // Resource reload: one nonzero alpha texel at the outer edge is enough.
            pixels.put(8 + 4 * (16 * scale * size - 1) + 3, (byte) 1);
            assertFalse(new CutoutCoverage(pixels, size, size).empty(hat));
            assertTrue(skin.empty(hat));
        }
    }

    private static CapturedEntityGeometry headBox(int u, float expansion) throws Exception {
        var model = new ModelSkeletonHead(0, 0, 64, 64);
        var box = new ModelBox(model.skeletonHead, u, 0, -4, -8, -4, 8, 8, 8, expansion);
        var field = ModelBox.class.getDeclaredField("quadList");
        field.setAccessible(true);
        return WorldEntityCapture.readModelBoxes(Collections.singletonList((TexturedQuad[]) field.get(box)), 1f / 16);
    }

    @Test
    void itemAtlasFitsTheGtnhDimensionsAndRejectsUnsupportedImages() {
        assertEquals(64 * 1024 * 1024, WorldEntityCapture.itemAtlasBytes(4096, 4096));
        assertEquals(16 * 1024 * 1024, WorldEntityCapture.itemAtlasBytes(4096, 1024));
        assertEquals(0, WorldEntityCapture.itemAtlasBytes(4096, 4097));
        assertEquals(0, WorldEntityCapture.itemAtlasBytes(Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertEquals(0, WorldEntityCapture.itemAtlasBytes(1024, 0));
    }
}
