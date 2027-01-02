package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL11.GL_QUADS;

class P0EWeatherBatchesTest {
    private static final ResourceLocation RAIN = new ResourceLocation("textures/environment/rain.png");
    private static final ResourceLocation SNOW = new ResourceLocation("textures/environment/snow.png");
    private static final ResourceLocation STONE = new ResourceLocation("textures/blocks/stone.png");
    private static final CompositeDepthFrame.Target TARGET = new CompositeDepthFrame.Target(1, 64, 64, 0, 0);
    private static final CompositeDepthFrame.Target OTHER_TARGET = new CompositeDepthFrame.Target(2, 64, 64, 0, 0);
    private static final WorldCamera CAMERA = new WorldCamera();

    @Test
    void validatesSingleInstancedRangesStrictly() {
        assertTrue(RemixWeather.isPrecipitationTexture(RAIN));
        assertTrue(RemixWeather.isPrecipitationTexture(SNOW));
        assertFalse(RemixWeather.isPrecipitationTexture(null));
        assertFalse(RemixWeather.isPrecipitationTexture(STONE));

        assertTrue(RemixWeather.isValidInstancedRange(1, 0, 1));
        assertFalse(RemixWeather.isValidInstancedRange(0, 0, 1));
        assertFalse(RemixWeather.isValidInstancedRange(-5, 0, 1));
        assertFalse(RemixWeather.isValidInstancedRange(1, -1, 1));
        assertFalse(RemixWeather.isValidInstancedRange(1, 0, 0));
        assertFalse(RemixWeather.isValidInstancedRange(1, 0, -3));
        assertFalse(RemixWeather.isValidInstancedRange(1, Integer.MAX_VALUE, 1));
    }

    @Test
    void validatesBatchArraysOffsetsOrderAndEmptyLayers() {
        assertEquals(2, RemixWeather.validateInstancedBatch(
                new ResourceLocation[]{RAIN, SNOW}, new int[]{0, 3}, 2, 7, 10));
        assertEquals(1, RemixWeather.validateInstancedBatch(
                new ResourceLocation[]{null, RAIN}, new int[]{0, 0}, 2, 4, 10));
        assertEquals(1, RemixWeather.validateInstancedBatch(
                new ResourceLocation[]{RAIN, STONE}, new int[]{0, 4}, 2, 4, 10));
        // Legal empty layers: start == end for all layers
        assertEquals(0, RemixWeather.validateInstancedBatch(
                new ResourceLocation[]{RAIN, SNOW}, new int[]{5, 5}, 2, 5, 10));
        assertEquals(0, RemixWeather.validateInstancedBatch(
                new ResourceLocation[]{RAIN}, new int[]{3}, 1, 3, 10));

        // Invalid cases return -1
        assertEquals(-1, RemixWeather.validateInstancedBatch(null, new int[]{0}, 1, 2, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, null, 1, 2, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, 0, 2, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, -1, 2, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, 1, 0, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, 1, -2, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, 1, 2, 0));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, 1, 2, -1));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0, 2}, 2, 4, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN, SNOW}, new int[]{0}, 2, 4, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{-1}, 1, 4, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{5}, 1, 4, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(
                new ResourceLocation[]{RAIN, SNOW, RAIN}, new int[]{0, 4, 2}, 3, 6, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(
                new ResourceLocation[]{RAIN, STONE}, new int[]{0, 2}, 2, 4, 10));
        assertEquals(-1, RemixWeather.validateInstancedBatch(
                new ResourceLocation[]{RAIN, null}, new int[]{0, 2}, 2, 4, 10));
    }

    @Test
    void singleAndBatchInvalidRequestsFallbackWithoutMutatingState() {
        var backend = new FakeBackend();
        var weather = new RemixWeather(backend);

        weather.capture(TARGET, CAMERA, () -> {
            assertFalse(weather.captureInstanced(null, 5, 0, 2));
            assertFalse(weather.captureInstanced(STONE, 5, 0, 2));
            assertFalse(weather.captureInstanced(RAIN, 0, 0, 2));
            assertFalse(weather.captureInstanced(RAIN, -1, 0, 2));
            assertFalse(weather.captureInstanced(RAIN, 5, -1, 2));
            assertFalse(weather.captureInstanced(RAIN, 5, 0, 0));
            assertFalse(weather.captureInstanced(RAIN, 5, 0, -3));
            assertFalse(weather.captureInstanced(RAIN, 5, Integer.MAX_VALUE, 1));

            assertEquals(-1, weather.captureInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, 2, 4, 5));
            assertEquals(-1, weather.captureInstancedBatch(
                    new ResourceLocation[]{RAIN, SNOW, RAIN}, new int[]{0, 3, 1}, 3, 4, 5));
            assertEquals(-1, weather.captureInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{6}, 1, 4, 5));
            assertEquals(-1, weather.captureInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{-1}, 1, 4, 5));
            assertEquals(-1, weather.captureInstancedBatch(
                    new ResourceLocation[]{RAIN, STONE}, new int[]{0, 2}, 2, 4, 5));
            assertEquals(-1, weather.captureInstancedBatch(
                    new ResourceLocation[]{RAIN, SNOW}, new int[]{0, 0}, 2, 0, 5));
        });

        assertEquals(0, backend.prepareCalls);
        assertEquals(0, backend.bindCalls);
        assertFalse(weather.hasPendingDraws());
        assertFalse(weather.needsSceneColor(TARGET));
        assertEquals(0, weather.lastInputBatches());
        assertEquals(0, weather.lastValidInstances());
        assertEquals(14, weather.lastRejectedRequests());
    }

    @Test
    void legalEmptyLayersProduceNoPendingDrawsOrSceneColorOrPrepare() {
        var backend = new FakeBackend();
        var weather = new RemixWeather(backend);

        weather.capture(TARGET, CAMERA, () -> {
            assertEquals(0, weather.captureInstancedBatch(
                    new ResourceLocation[]{RAIN, SNOW}, new int[]{4, 4}, 2, 4, 5));
        });

        assertEquals(0, backend.prepareCalls);
        assertEquals(0, backend.bindCalls);
        assertFalse(weather.hasPendingDraws());
        assertFalse(weather.needsSceneColor(TARGET));
        assertEquals(1, weather.lastEmptyRequests());
        assertEquals(0, weather.lastRejectedRequests());
        assertEquals(0, weather.lastValidInstances());
    }

    @Test
    void midBatchTextureFailureRollsBackUnit0AndCommitsNothing() {
        var backend = new FakeBackend();
        backend.unit0 = 99;
        backend.failTexture = SNOW;
        var weather = new RemixWeather(backend);

        weather.capture(TARGET, CAMERA, () -> {
            assertEquals(-1, weather.captureInstancedBatch(
                    new ResourceLocation[]{RAIN, SNOW}, new int[]{0, 2}, 2, 5, 10));
        });

        assertFalse(weather.hasPendingDraws());
        assertFalse(weather.needsSceneColor(TARGET));
        assertEquals(0, weather.lastInputBatches());
        assertEquals(0, weather.lastValidInstances());
        assertEquals(1, weather.lastRejectedRequests());
        assertEquals(99, backend.unit0);
        assertEquals(1, backend.restoreCalls);
    }

    @Test
    void midBatchExceptionRollsBackUnit0AndCommitsNothing() {
        var backend = new FakeBackend();
        backend.unit0 = 77;
        backend.throwOnTexture = SNOW;
        var weather = new RemixWeather(backend);

        weather.capture(TARGET, CAMERA, () -> {
            assertEquals(-1, weather.captureInstancedBatch(
                    new ResourceLocation[]{RAIN, SNOW}, new int[]{0, 2}, 2, 5, 10));
        });

        assertFalse(weather.hasPendingDraws());
        assertFalse(weather.needsSceneColor(TARGET));
        assertEquals(77, backend.unit0);
        assertEquals(1, backend.restoreCalls);
    }

    @Test
    void pureSnowDoesNotNeedSceneColorWhileMixedRainAndSnowDoes() {
        var backend = new FakeBackend();
        var weather = new RemixWeather(backend);

        weather.capture(TARGET, CAMERA, () -> {
            assertEquals(2, weather.captureInstancedBatch(
                    new ResourceLocation[]{SNOW, SNOW}, new int[]{0, 3}, 2, 5, 10));
        });
        assertTrue(weather.hasPendingDraws());
        assertFalse(weather.needsSceneColor(TARGET));
        assertEquals(5, weather.lastValidInstances());
        weather.reset();

        weather.capture(TARGET, CAMERA, () -> {
            assertEquals(2, weather.captureInstancedBatch(
                    new ResourceLocation[]{SNOW, RAIN}, new int[]{0, 3}, 2, 5, 10));
        });
        assertTrue(weather.hasPendingDraws());
        assertTrue(weather.needsSceneColor(TARGET));
        assertFalse(weather.needsSceneColor(OTHER_TARGET));
        assertEquals(2, weather.lastInputBatches());
        assertEquals(5, weather.lastValidInstances());
    }

    @Test
    void duplicateSameTargetAndTargetChangeAreGuardedAndResetRecovers() {
        var backend = new FakeBackend();
        var weather = new RemixWeather(backend);
        int[] runs = {0};

        weather.capture(TARGET, CAMERA, () -> {
            runs[0]++;
            assertTrue(weather.captureInstanced(SNOW, 10, 0, 2));
        });
        weather.capture(TARGET, CAMERA, () -> {
            runs[0]++;
            weather.captureInstanced(RAIN, 10, 2, 2);
        });
        weather.capture(OTHER_TARGET, CAMERA, () -> {
            runs[0]++;
            weather.captureInstanced(RAIN, 10, 0, 2);
        });

        assertEquals(1, runs[0]);
        assertTrue(weather.hasPendingDraws());
        assertFalse(weather.needsSceneColor(TARGET));
        assertFalse(weather.needsSceneColor(OTHER_TARGET));
        assertEquals(1, weather.lastRejectedRequests());

        weather.reset();
        assertFalse(weather.hasPendingDraws());

        weather.capture(OTHER_TARGET, CAMERA, () -> {
            assertTrue(weather.captureInstanced(RAIN, 10, 0, 3));
        });
        assertTrue(weather.hasPendingDraws());
        assertTrue(weather.needsSceneColor(OTHER_TARGET));
        assertEquals(3, weather.lastValidInstances());
    }

    @Test
    void tessellatorGuardsNegativeLengthUnboundTextureAndShortBuffer() {
        var backend = new FakeBackend();
        backend.unit0 = 0;
        var weather = new RemixWeather(backend);

        weather.capture(TARGET, CAMERA, () -> {
            assertEquals(-1, weather.captureTessellator(null));
            var neg = new FakeTessellator(-32, new int[32]);
            assertEquals(-1, weather.captureTessellator(neg));
            assertTrue(neg.drawing);

            var shortBuf = new FakeTessellator(32, new int[16]);
            assertEquals(-1, weather.captureTessellator(shortBuf));
            assertTrue(shortBuf.drawing);

            var unbound = new FakeTessellator(32, new int[32]);
            assertEquals(-1, weather.captureTessellator(unbound));
            assertTrue(unbound.drawing);

            backend.unit0 = backend.rainTex;
            backend.lightmap = 42;
            var valid = new FakeTessellator(32, new int[32]);
            assertEquals(32 * Integer.BYTES, weather.captureTessellator(valid));
            assertFalse(valid.drawing);
            assertTrue(valid.resetCalled);
        });
        assertTrue(weather.hasPendingDraws());
        assertTrue(weather.needsSceneColor(TARGET));
        assertEquals(1, weather.lastInputBatches());
        assertEquals(4, weather.lastRejectedRequests());
    }

    private static final class FakeBackend implements RemixWeather.WeatherBackend {
        int rainTex = 11, snowTex = 12, lightmap = 13, unit0 = 0, vaoId = 21;
        int prepareCalls, bindCalls, restoreCalls;
        ResourceLocation failTexture, throwOnTexture;
        RemixWeather.WeatherSnapshot currentParams = new RemixWeather.WeatherSnapshot(
                0f, 0f, 0f, 0.1f, 0f, 0f, 0f, 1f, 1f, 1f, 1f, 1f, 0.1f);
        final List<ResourceLocation> boundOrder = new ArrayList<>();

        @Override public boolean prepare(boolean instanced) { prepareCalls++; return true; }
        @Override public int vao() { return vaoId; }
        @Override public int bindTexture(ResourceLocation texture) {
            bindCalls++;
            boundOrder.add(texture);
            if (texture.equals(throwOnTexture)) throw new IllegalStateException("inject bind failure");
            if (texture.equals(failTexture)) return 0;
            unit0 = knownTexture(texture);
            return unit0;
        }
        @Override public int boundTexture(int unit) { return unit == 0 ? unit0 : unit == 1 ? lightmap : 0; }
        @Override public int knownTexture(ResourceLocation texture) {
            return RAIN.equals(texture) ? rainTex : SNOW.equals(texture) ? snowTex : 0;
        }
        @Override public RemixWeather.WeatherSnapshot snapshot() { return currentParams; }
        @Override public void restoreUnit0(int activeUnit, int previousTexture0) {
            restoreCalls++;
            unit0 = previousTexture0;
        }
    }

    private static final class FakeTessellator implements TessellatorAccessor {
        boolean drawing = true, resetCalled;
        final int used;
        final int[] vertices;

        FakeTessellator(int used, int[] vertices) {
            this.used = used;
            this.vertices = vertices;
        }

        @Override public int[] remixGtnh$vertices() { return vertices; }
        @Override public int remixGtnh$usedInts() { return used; }
        @Override public int remixGtnh$primitive() { return GL_QUADS; }
        @Override public boolean remixGtnh$isDrawing() { return drawing; }
        @Override public void remixGtnh$setDrawing(boolean value) { drawing = value; }
        @Override public boolean remixGtnh$hasTexture() { return true; }
        @Override public boolean remixGtnh$hasColor() { return true; }
        @Override public void remixGtnh$resetDraw() { resetCalled = true; }
        @Override public boolean remixGtnh$hasNormals() { return false; }
    }
}
