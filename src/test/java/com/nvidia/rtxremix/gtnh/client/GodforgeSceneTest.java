package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class GodforgeSceneTest {
    @Test
    void transcodesQuadVboWithByteNormalsAndRgbaColorsIntoRemixLayout() {
        // Layout: pos(0..12), color(12..16 RGBA), uv(16..24), light(24..28), normal(28..31 byte3 + 1 pad) = 32 bytes
        var layout = new GodforgeScene.VertexLayout(32, 0, 16, 12, 28, false);
        var raw = ByteBuffer.allocate(4 * 32).order(ByteOrder.LITTLE_ENDIAN);
        float[][] coords = {
                {0f, 0f, 0f},
                {1f, 0f, 0f},
                {1f, 1f, 0f},
                {0f, 1f, 0f}
        };
        float[][] uvs = {
                {0.125f, 0.25f},
                {0.25f, 0.25f},
                {0.25f, 0.375f},
                {0.125f, 0.375f}
        };
        // Little-endian RGBA: R=0x40, G=0x80, B=0xC0, A=0x7F -> expected Remix ARGB: 0xFF4080C0
        int rgba = 0x7FC08040;
        for (int i = 0; i < 4; i++) {
            raw.putFloat(coords[i][0]).putFloat(coords[i][1]).putFloat(coords[i][2]);
            raw.putInt(rgba);
            raw.putFloat(uvs[i][0]).putFloat(uvs[i][1]);
            raw.putInt(0);
            raw.put((byte) 0).put((byte) 0).put((byte) 127).put((byte) 0);
        }
        raw.flip();

        var output = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        GodforgeScene.transcodeVbo(raw, 4, Topology.QUADS, layout, output);

        assertEquals(4 * HardcodedVertex.STRIDE, output.remaining());
        assertEquals(1f, output.getFloat(HardcodedVertex.STRIDE), 1e-6f);
        assertEquals(0f, output.getFloat(12), 1e-5f);
        assertEquals(0f, output.getFloat(16), 1e-5f);
        assertEquals(1f, output.getFloat(20), 1e-5f);
        assertEquals(0.125f, output.getFloat(24), 1e-6f);
        assertEquals(0.25f, output.getFloat(28), 1e-6f);
        assertEquals(0xFF4080C0, output.getInt(32));
    }

    @Test
    void computesFaceNormalsAndDefaultsToWhiteWhenVboOmitsNormalsAndColor() {
        // Layout: pos(0..12), uv(12..20) = 20 bytes
        var layout = new GodforgeScene.VertexLayout(20, 0, 12, -1, -1, false);
        var raw = ByteBuffer.allocate(3 * 20).order(ByteOrder.LITTLE_ENDIAN);
        raw.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f);
        raw.putFloat(2f).putFloat(0f).putFloat(0f).putFloat(1f).putFloat(0f);
        raw.putFloat(0f).putFloat(2f).putFloat(0f).putFloat(0f).putFloat(1f);
        raw.flip();

        var output = ByteBuffer.allocate(3 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        GodforgeScene.transcodeVbo(raw, 3, Topology.TRIANGLES, layout, output);

        assertEquals(3 * HardcodedVertex.STRIDE, output.remaining());
        assertEquals(0f, output.getFloat(12), 1e-5f);
        assertEquals(0f, output.getFloat(16), 1e-5f);
        assertEquals(1f, output.getFloat(20), 1e-5f);
        assertEquals(-1, output.getInt(32));
    }

    @Test
    void describesStarSphereLightWithOriginRebaseAndLinearColorConversion() {
        var light = new GodforgeScene.StarLight(1050.5, 90.5, -990.5, 8.5f, 18.0f, 9.0f, 3.6f);
        var info = GodforgeScene.describeStarLight(new GodforgeScene.StarPlacement(light, 1024, -1024));
        assertNotNull(info.sphereExt);
        assertNull(info.rectExt);
        assertEquals(26.5f, info.sphereExt.position.x, 1e-5f);
        assertEquals(90.5f, info.sphereExt.position.y, 1e-5f);
        assertEquals(33.5f, info.sphereExt.position.z, 1e-5f);
        assertEquals(8.5f, info.sphereExt.radius, 1e-5f);
        assertEquals(18.0f, info.radiance.x, 1e-5f);
        assertEquals(9.0f, info.radiance.y, 1e-5f);
        assertEquals(3.6f, info.radiance.z, 1e-5f);

        assertEquals(0f, GodforgeScene.srgbToLinear(-0.5f));
        assertEquals(0f, GodforgeScene.srgbToLinear(Float.NaN));
        assertEquals(1f, GodforgeScene.srgbToLinear(1.5f));
        assertEquals((float) Math.pow(0.5, 2.2), GodforgeScene.srgbToLinear(0.5f), 1e-5f);
    }

    @Test
    void expandsIndexedTrianglesFromShortEbo() {
        var layout = new GodforgeScene.VertexLayout(20, 0, 12, -1, -1, false);
        var raw = ByteBuffer.allocate(4 * 20).order(ByteOrder.LITTLE_ENDIAN);
        raw.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f);
        raw.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(1f).putFloat(0f);
        raw.putFloat(1f).putFloat(1f).putFloat(0f).putFloat(1f).putFloat(1f);
        raw.putFloat(0f).putFloat(1f).putFloat(0f).putFloat(0f).putFloat(1f);
        raw.flip();
        var indices = ByteBuffer.allocate(6 * 2).order(ByteOrder.LITTLE_ENDIAN);
        indices.putShort((short) 0).putShort((short) 1).putShort((short) 2)
                .putShort((short) 2).putShort((short) 3).putShort((short) 0).flip();

        var output = ByteBuffer.allocate(6 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        GodforgeScene.transcodeIndexedTriangles(raw, 4, indices, 6, 2, layout, output);

        assertEquals(6 * HardcodedVertex.STRIDE, output.remaining());
        assertEquals(1f, output.getFloat(2 * HardcodedVertex.STRIDE), 1e-6f);
        assertEquals(1f, output.getFloat(2 * HardcodedVertex.STRIDE + 4), 1e-6f);
        assertEquals(1f, output.getFloat(4 * HardcodedVertex.STRIDE + 4), 1e-6f);
        assertEquals(1f, output.getFloat(20), 1e-5f);
    }

    @Test
    void inspectsGenericShaderVertexFormatUsedByGregTechShaderRecipe() {
        var layout = GodforgeScene.inspectLayout(20, List.of(
                new GodforgeScene.ElementSpec("GENERIC", "FLOAT", "PositionVertexAttributeWriter", 3, 0, 12),
                new GodforgeScene.ElementSpec("GENERIC", "FLOAT", "TextureVertexAttributeWriter", 2, 1, 8)));

        assertNotNull(layout);
        assertEquals(20, layout.stride());
        assertEquals(0, layout.posOffset());
        assertEquals(12, layout.uvOffset());
        assertEquals(-1, layout.colorOffset());
        assertEquals(-1, layout.normalOffset());
    }
}
