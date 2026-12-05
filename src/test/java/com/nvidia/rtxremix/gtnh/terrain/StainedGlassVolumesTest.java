package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MaterialInfoTranslucentEXT;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class StainedGlassVolumesTest {
    @Test
    void bindsTheDyeAsLinearVolumeAbsorptionWhileKeepingTheAtlasTexture() {
        // The vanilla red center has RGB 153/51/51 and coverage 102. A transparent texel adds no dye.
        var pixels = ByteBuffer.wrap(new byte[]{(byte) 153, 51, 51, 102, -1, -1, -1, 0});
        var tint = StainedGlassVolumes.sample(pixels, 2, 1, 0, 0, 2, 1);
        assertNotNull(tint);
        var material = MaterialInfoTranslucentEXT.builder().transmittanceTexture(123L)
                .transmittanceColor(0.97f, 0.97f, 0.97f).transmittanceMeasurementDistance(1.40f).build();
        tint.apply(material);

        assertEquals(0.3090f, material.transmittanceColor.x, 0.0001f);
        assertEquals(0.0321f, material.transmittanceColor.y, 0.0001f);
        assertEquals(material.transmittanceColor.y, material.transmittanceColor.z);
        assertEquals(123L, material.transmittanceTexture);
        assertEquals(1.40f, material.transmittanceMeasurementDistance);
        assertNull(StainedGlassVolumes.sample(pixels, 2, 1, 1, 0, 1, 1));
    }

    @Test
    void keepsDyesAndUnidentifiedFacesInSeparateMaterialBatches() {
        var section = new TerrainSection(32, 0, 0, new Object(), () -> false, true);
        for (var layer : new Layer[]{Layer.STAINED_GLASS, Layer.STAINED_GLASS_PANE, Layer.FUTURE_GLASS,
                Layer.TINKERS_STAINED_GLASS}) {
            var media = TerrainMediaSnapshot.capture(section, (x, y, z) -> {
                if (y != 0 || z != 0) return 0;
                return switch (x) {
                    case 32 -> TerrainMediaSnapshot.mediumId(layer, 14);
                    case 33 -> TerrainMediaSnapshot.mediumId(layer, 11);
                    default -> 0;
                };
            });
            var vertices = ByteBuffer.allocate(12 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
            for (int quad = 0; quad < 3; quad++) {
                for (int corner = 0; corner < 4; corner++) {
                    int offset = (quad * 4 + corner) * HardcodedVertex.STRIDE;
                    vertices.putFloat(offset, quad + (layer == Layer.STAINED_GLASS_PANE ? 0.5625f : 1f))
                            .putFloat(offset + 4, corner % 2).putFloat(offset + 8, corner / 2)
                            .putFloat(offset + 12, 1f);
                }
            }
            var source = new TerrainSurface(TerrainVertexFormat.FORGE, layer, vertices.array(), true, media);
            var batches = StainedGlassVolumes.split(source);
            assertEquals(3, batches.size());
            assertEquals(11, batches.get(0).dye());
            assertEquals(14, batches.get(1).dye());
            assertEquals(-1, batches.get(2).dye());
            for (var batch : batches) {
                assertEquals(4, batch.surface().vertexCount());
                assertSame(media, batch.surface().media());
            }
        }
    }

    @Test
    void translucentTexelsDriveTheFrostAndTintWhileOpaquePrintingKeepsItsTexture() {
        var pixels = ByteBuffer.wrap(new byte[]{0, (byte) 170, (byte) 229, (byte) 140, 35, 51, 56, (byte) 251});
        var tint = StainedGlassVolumes.sample(pixels, 2, 1, 0, 0, 2, 1, 224);
        assertNotNull(tint);
        assertEquals(0f, tint.red());
        var softened = GlassFinish.volumeTint(tint, 0.36f);
        assertTrue(softened.blue() > softened.green() && softened.green() > softened.red());
        assertTrue(softened.red() > 0.79f);
        var normals = ByteBuffer.allocate(8);
        GlassFinish.SATIN.writeNormal(normals, 0, 3, 2, 255, 0, 0);
        GlassFinish.SATIN.writeNormal(normals, 4, 3, 2, 140, 0, 0);
        assertEquals(128, Byte.toUnsignedInt(normals.get(0)));
        assertEquals(128, Byte.toUnsignedInt(normals.get(1)));
        assertNotEquals(normals.getInt(0), normals.getInt(4));
    }
}
