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

    @Test
    void mapsChiselStainedGlassPanesAndDerivesReliefNormalsFromTexture() {
        var registry = TranslucentMaterialRegistry.defaults();
        assertEquals(8, ChiselGlass.PANE_BLOCKS.size());
        for (int family = 0; family < ChiselGlass.PANE_BLOCKS.size(); family++) {
            String blockId = ChiselGlass.PANE_BLOCKS.get(family);
            for (int meta = 0; meta < 16; meta++) {
                var rule = registry.resolve(blockId, meta);
                if (ChiselGlass.isValidPaneMeta(meta)) {
                    assertNotNull(rule, blockId + "@" + meta);
                    assertEquals("gtnh:chisel_stained_glass_pane", rule.profile().id());
                    assertEquals(TranslucentMaterialRegistry.GeometryKind.CONNECTED_PANE, rule.geometryKind());
                    assertEquals(1, rule.expectedRenderPass());
                    assertEquals(family * 2 + (meta >= 8 ? 1 : 0), ChiselGlass.paneDye(family, meta));
                } else {
                    assertNull(rule, "Unused pane meta should remain uncaptured: " + blockId + "@" + meta);
                }
            }
        }

        // Verify distinct media IDs per dye and no collision with Ztones/Chisel cube IDs.
        for (int dye = 0; dye < 16; dye++) {
            int id = TerrainMediaSnapshot.mediumId(Layer.CHISEL_STAINED_GLASS_PANE, dye);
            assertTrue(id >= 186 && id <= 201);
            assertNotEquals(TerrainMediaSnapshot.mediumId(Layer.ZTONES_GLASS, dye), id);
        }

        // Verify GlassFinish sprite classification for Chisel stained glass panes & cubes.
        assertEquals(GlassFinish.BUBBLE, GlassFinish.sprite(new net.minecraft.util.ResourceLocation("chisel:glasspanedyed/blue-bubble-side")));
        assertEquals(GlassFinish.RELIEF, GlassFinish.sprite(new net.minecraft.util.ResourceLocation("chisel:glasspanedyed/blue-panel-side")));
        assertEquals(GlassFinish.RELIEF, GlassFinish.sprite(new net.minecraft.util.ResourceLocation("chisel:glasspanedyed/blue-panel-fancy-side")));
        assertEquals(GlassFinish.RELIEF, GlassFinish.sprite(new net.minecraft.util.ResourceLocation("chisel:glasspanedyed/blue-quad-side")));
        assertEquals(GlassFinish.RELIEF, GlassFinish.sprite(new net.minecraft.util.ResourceLocation("chisel:glasspanedyed/blue-quad-fancy-side")));
        assertEquals(GlassFinish.SMOOTH, GlassFinish.sprite(new net.minecraft.util.ResourceLocation("chisel:glasspanedyed/blue-transparent-side")));
        assertEquals(GlassFinish.SMOOTH, GlassFinish.sprite(new net.minecraft.util.ResourceLocation("chisel:glasspanedyed/blue-quad-top")));
        assertEquals(GlassFinish.RELIEF, GlassFinish.sprite(new net.minecraft.util.ResourceLocation("chisel:glassdyed/blue-panel-fancy")));

        // Flat center produces neutral normal (128, 128); beveled border edge tilts the normal from texture height.
        var atlas = ByteBuffer.allocate(4 * 4 * 4);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                boolean border = x == 0;
                int off = (y * 4 + x) * 4;
                atlas.put(off, (byte) (border ? 220 : 60));
                atlas.put(off + 1, (byte) (border ? 220 : 80));
                atlas.put(off + 2, (byte) (border ? 240 : 180));
                atlas.put(off + 3, (byte) (border ? 230 : 140));
            }
        }
        var normals = ByteBuffer.allocate(8);
        GlassFinish.RELIEF.writeTexturedNormal(normals, 0, atlas, 4, 2, 2, 0, 0, 4, 4);
        GlassFinish.RELIEF.writeTexturedNormal(normals, 4, atlas, 4, 1, 2, 0, 0, 4, 4);
        assertEquals(128, Byte.toUnsignedInt(normals.get(0)));
        assertEquals(128, Byte.toUnsignedInt(normals.get(1)));
        assertTrue(Byte.toUnsignedInt(normals.get(4)) > 128, "Bevel gradient should tilt X normal away from raised border");
    }
}
