package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ShapeDepthRegionTest {
    private static final DepthBounds BOX = new DepthBounds(-1, -1, -1, 1, 1, 1);

    @Test void rejectUnboundedOrEyeCrossingShapes() {
        var region = new ShapeDepthRegion();
        var view = new Matrix4f().perspective(1.1f, 1.77f, 0.1f, 256f);
        assertFalse(region.project(2560, 1440, view, BOX));
        assertFalse(region.project(2560, 1440, view.translation(0, 0, Float.NaN), BOX));
        assertFalse(region.project(2560, 1440, new Matrix4f(), DepthBounds.UNBOUNDED));
        assertFalse(region.project(2560, 1440, new Matrix4f(), null));
        assertTrue(region.project(2560, 1440, new Matrix4f(), BOX));
        assertFalse(region.small(2560, 1440));
    }

    @Test void conservativeBoundsContainRotatedMirroredAndTranslatedVertices() {
        int width = 1707, height = 961, checked = 0;
        var rnd = new Random(0x136ce);
        var region = new ShapeDepthRegion();
        var vertex = new Vector4f();
        for (int i = 0; i < 2000; i++) {
            var m = new Matrix4f().perspective(1.1f, (float) width / height, 0.05f, 256)
                    .translate(rnd.nextFloat() * 10 - 5, rnd.nextFloat() * 6 - 3, -4 - rnd.nextFloat() * 12)
                    .rotateXYZ(rnd.nextFloat() * 6, rnd.nextFloat() * 6, rnd.nextFloat() * 6)
                    .scale((i & 1) == 0 ? -1 : 1, 0.7f, 1.3f);
            // Include near-cancelling translations at large coordinates.
            float offset = i % 3 == 0 ? 65536f : 0f;
            var box = new DepthBounds(-1 + offset, -1, -1, 1 + offset, 1, 1);
            m.translate(-offset, 0, 0);
            assertTrue(region.project(width, height, m, box));
            for (int j = 0; j < 16; j++) {
                float x = j < 8 ? ((j & 1) == 0 ? -1 : 1) : rnd.nextFloat() * 2 - 1;
                float y = j < 8 ? ((j & 2) == 0 ? -1 : 1) : rnd.nextFloat() * 2 - 1;
                float z = j < 8 ? ((j & 4) == 0 ? -1 : 1) : rnd.nextFloat() * 2 - 1;
                m.transform(vertex.set(x + offset, y, z, 1));
                float px = (vertex.x / vertex.w + 1) * width * 0.5f;
                float py = (vertex.y / vertex.w + 1) * height * 0.5f;
                if (px < 0 || px >= width || py < 0 || py >= height) continue;
                assertTrue(px >= region.left && px < region.right && py >= region.bottom && py < region.top);
                checked++;
            }
        }
        assertTrue(checked > 24000);
    }

    @Test void sectionOffsetAndForgeExpansionStayInsideTheRepairBounds() {
        var region = new ShapeDepthRegion();
        var projection = new Matrix4f().perspective(1.1f, 1.5f, 0.05f, 256f);
        var offset = new Vector3f(-65536, -8, -16);
        var bounds = new DepthBounds(65535, 7, 5, 65537, 9, 7);
        assertTrue(region.project(2560, 1440, projection, bounds, offset));
        for (float x : new float[]{65535, 65537}) for (float y : new float[]{7, 9}) for (float z : new float[]{5, 7}) {
            for (boolean forge : new boolean[]{false, true}) {
                var p = new Vector3f(x, y, z);
                if (forge) p.add(8, 8, 8).mul(1.000001f).sub(8, 8, 8);
                var clip = projection.transform(new Vector4f(p.add(offset), 1));
                float px = (clip.x / clip.w + 1) * 1280;
                float py = (clip.y / clip.w + 1) * 720;
                assertTrue(px >= region.left && px < region.right && py >= region.bottom && py < region.top);
            }
        }
        assertFalse(region.project(2560, 1440, projection, bounds, offset.set(-65536, -8, -6)));
        assertFalse(region.project(2560, 1440, projection, bounds, offset.set(0, Float.NaN, -16)));
    }

    @Test void halfOpenBoundsAndConservativeUnion() {
        var region = new ShapeDepthRegion();
        var scratch = new ShapeDepthRegion();
        region.reset(321, 137);
        assertFalse(region.small(321, 137));
        var model = new Matrix4f().translation(-0.7f, -0.5f, 0).scale(0.05f);
        assertTrue(scratch.project(321, 137, model, BOX));
        region.include(scratch);
        assertTrue(region.small(321, 137));
        assertTrue(region.overlaps(scratch));
        assertTrue(scratch.project(321, 137, model.setTranslation(0.7f, 0.5f, 0), BOX));
        assertFalse(region.overlaps(scratch));
        region.include(scratch);
        assertTrue(region.overlaps(scratch));
        assertFalse(region.small(321, 137));
    }

    @Test void splitDamageKeepsBothEndsAndFallsBackForUnboundedOrClassifiedRepairs() {
        var dirty = new ShapeDepthDamage();
        var scratch = new ShapeDepthRegion();
        for (boolean split : new boolean[]{true, false}) {
            dirty.reset(100, 100);
            scratch.left = 2; scratch.bottom = 2; scratch.right = 7; scratch.top = 7;
            dirty.include(scratch);
            scratch.left = 94; scratch.bottom = 94; scratch.right = 99; scratch.top = 99;
            dirty.include(scratch);
            assertEquals(split, dirty.finish(100, 100, split));
            if (split) {
                assertEquals(2, dirty.count());
                assertTrue(dirty.overlaps(scratch));
                scratch.left = 4; scratch.bottom = 4; scratch.right = 9; scratch.top = 9;
                assertTrue(dirty.overlaps(scratch));
                scratch.left = 44; scratch.bottom = 44; scratch.right = 55; scratch.top = 55;
                assertFalse(dirty.overlaps(scratch));
            }
        }
        dirty.reset(100, 100);
        for (int i = 0; i < 5; ++i) {
            scratch.left = scratch.bottom = i * 20;
            scratch.top = scratch.right = i * 20 + 1;
            dirty.include(scratch);
        }
        assertTrue(dirty.finish(100, 100, true));
        assertTrue(dirty.count() <= 4);
        long area = 0;
        for (int i = 0; i < dirty.count(); i++) area += dirty.get(i).area();
        assertTrue(area <= 100L * 100 / 4);
        assertTrue(area < dirty.bounds().area());
        assertFalse(dirty.finish(100, 100, false));
        assertEquals(1, dirty.count());

        dirty.reset(100, 100);
        for (int i = 0; i < 5; ++i) {
            scratch.left = scratch.bottom = i * 20;
            scratch.right = scratch.top = i * 20 + 19;
            dirty.include(scratch);
        }
        assertFalse(dirty.finish(100, 100, true));
    }
}
