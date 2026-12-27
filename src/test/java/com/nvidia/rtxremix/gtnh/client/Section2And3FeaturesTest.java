package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import net.minecraft.client.model.ModelBook;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.tileentity.TileEntityEnchantmentTable;
import net.minecraft.tileentity.TileEntityMobSpawner;
import net.minecraft.tileentity.TileEntitySign;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

final class Section2And3FeaturesTest {

    @Test
    void highPolyObjGeometryAbove4096VerticesIsAcceptedUpTo16384() {
        assertEquals(16384, CapturedEntityGeometry.MAX_VERTICES);
        // 6000 vertices (1500 quads) previously threw IllegalArgumentException when capped at 4096.
        ByteBuffer buf = ByteBuffer.allocate(6000 * 64).order(ByteOrder.nativeOrder());
        var geom = new CapturedEntityGeometry(buf, Topology.QUADS);
        assertEquals(6000, geom.vertexCount());
    }

    @Test
    void untexturedLaserTessellatorBatchDecodesWithFiniteUvs() {
        int[] raw = new int[4 * 8];
        float[][] pts = {{0f, 0f, 0f}, {1f, 0f, 0f}, {1f, 1f, 0f}, {0f, 1f, 0f}};
        for (int i = 0; i < 4; i++) {
            raw[i * 8] = Float.floatToRawIntBits(pts[i][0]);
            raw[i * 8 + 1] = Float.floatToRawIntBits(pts[i][1]);
            raw[i * 8 + 2] = Float.floatToRawIntBits(pts[i][2]);
            // Deliberately store NaN in UV words to verify untextured mode ignores stale UVs.
            raw[i * 8 + 3] = Float.floatToRawIntBits(Float.NaN);
            raw[i * 8 + 4] = Float.floatToRawIntBits(Float.NaN);
            raw[i * 8 + 5] = 0xFF00FFFF;
        }
        var cache = new LegacyEntityVertices.BatchCache();
        assertNull(cache.read(raw, raw.length, true, true, false, LegacyEntityVertices.Primitive.QUADS, -1, null));
        var untextured = cache.read(raw, raw.length, false, true, false, LegacyEntityVertices.Primitive.QUADS, -1, null);
        assertNotNull(untextured);
        assertEquals(4, untextured.vertexCount());
    }

    @Test
    void classifiesGlowingModdedTesrsAndSeparatesTilePoolBasinFromMana() {
        assertTrue(WorldEntityCapture.isGlowingModOwnerClass(
                "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.TileEnergyStorageCore",
                false, false));
        assertTrue(WorldEntityCapture.isGlowingModOwnerClass(
                "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.reactor.TileReactorCore",
                true, true));
        assertTrue(WorldEntityCapture.isGlowingModOwnerClass(
                "vazkii.botania.common.block.tile.TilePylon", true, false));
        assertTrue(WorldEntityCapture.isGlowingModOwnerClass(
                "gregtech.common.tileentities.render.RenderingTileEntityLaser", true, true));

        // TilePool stone basin (ModelRenderer -> isTessellator=false) stays matte; mana quad (isTessellator=true) glows!
        assertFalse(WorldEntityCapture.isGlowingModOwnerClass(
                "vazkii.botania.common.block.tile.mana.TilePool", true, false));
        assertTrue(WorldEntityCapture.isGlowingModOwnerClass(
                "vazkii.botania.common.block.tile.mana.TilePool", true, true));
    }

    @Test
    void zeroThicknessModelBookDropsDegenerateEdgeQuads() throws Exception {
        // ModelBook has 5 zero-thickness boxes (dz=0): each box has 6 quads, 4 of which are zero-area edges.
        // Without filtering, coverRight (1 box) produces 24 vertices; with zero-thickness fix, only 8 vertices (2 separated sheets).
        var book = new ModelBook();
        ModelRenderer coverRight = book.coverRight;
        assertNotNull(coverRight);
        Object box = coverRight.cubeList.get(0);
        java.lang.reflect.Field quadListField = null;
        for (var f : box.getClass().getDeclaredFields()) {
            if (f.getType() == net.minecraft.client.model.TexturedQuad[].class) {
                quadListField = f;
                break;
            }
        }
        assertNotNull(quadListField);
        quadListField.setAccessible(true);
        var quads = (net.minecraft.client.model.TexturedQuad[]) quadListField.get(box);
        CapturedEntityGeometry geom = WorldEntityCapture.readModelBoxes(java.util.Collections.singletonList(quads), 0.0625f);
        assertNotNull(geom);
        assertEquals(8, geom.vertexCount(),
                "Zero-thickness ModelBox should drop 4 degenerate edge quads and keep only 2 separated face quads");
    }

    @Test
    void offFrustumRecognizesHighValueTesrs() {
        assertTrue(OffFrustumEntityPass.isHighValueOffFrustumTesr(new TileEntityEnchantmentTable()));
        assertTrue(OffFrustumEntityPass.isHighValueOffFrustumTesr(new TileEntityMobSpawner()));
        assertTrue(OffFrustumEntityPass.isHighValueOffFrustumTesr(new TileEntitySign()));
    }

    @Test
    void modGlowEntitySurfaceCreatesEmissiveMaterial() {
        var surface = new EntitySurface(26, false, EntitySurface.Mode.MOD_GLOW);
        var mat = surface.material(12345L, 67890L);
        assertNotNull(mat);
        assertEquals(EntitySurface.MOD_GLOW_INTENSITY, mat.emissiveIntensity, 1e-4f);
    }

    @Test
    void item2DMeshBuilderInflatesCoplanarOverlayLayersOutward() {
        byte[] layer0 = Item2DMeshBuilder.buildBytes(1f, 0f, 0f, 1f, 16, 16, 0.0625f, 0);
        byte[] layer1 = Item2DMeshBuilder.buildBytes(1f, 0f, 0f, 1f, 16, 16, 0.0625f, 1);
        ByteBuffer b0 = ByteBuffer.wrap(layer0).order(ByteOrder.nativeOrder());
        ByteBuffer b1 = ByteBuffer.wrap(layer1).order(ByteOrder.nativeOrder());
        // Front face (+Z) moves strictly outward (+LAYER_OFFSET)
        assertEquals(0.0f, b0.getFloat(8), 1e-6f);
        assertEquals(Item2DMeshBuilder.LAYER_OFFSET, b1.getFloat(8), 1e-6f);
        // Back face (-Z) moves strictly outward (-LAYER_OFFSET)
        int backZOff = 4 * 64 + 8;
        assertEquals(-0.0625f, b0.getFloat(backZOff), 1e-6f);
        assertEquals(-0.0625f - Item2DMeshBuilder.LAYER_OFFSET, b1.getFloat(backZOff), 1e-6f);
    }

    @Test
    void legacyEntityVerticesSeparatesCoplanarTinkersQuadsAlongNormal() {
        // Simulate Tinkers FlexibleToolRenderer emitting 3 coplanar tool parts at z=0.03125 in one batch.
        int[] raw = new int[3 * 4 * 8];
        float[][] pts = {{0f, 0f, 0.03125f}, {1f, 0f, 0.03125f}, {1f, 1f, 0.03125f}, {0f, 1f, 0.03125f}};
        int packedNormalZ = (127 & 0xFF) << 16; // +Z normal
        for (int q = 0; q < 3; q++) {
            for (int v = 0; v < 4; v++) {
                int base = (q * 4 + v) * 8;
                raw[base] = Float.floatToRawIntBits(pts[v][0]);
                raw[base + 1] = Float.floatToRawIntBits(pts[v][1]);
                raw[base + 2] = Float.floatToRawIntBits(pts[v][2]);
                raw[base + 3] = Float.floatToRawIntBits(v == 1 || v == 2 ? 1f : 0f);
                raw[base + 4] = Float.floatToRawIntBits(v >= 2 ? 1f : 0f);
                raw[base + 5] = 0xFFFFFFFF;
                raw[base + 6] = packedNormalZ;
            }
        }
        ByteBuffer decoded = LegacyEntityVertices.decode(raw, raw.length, true, true, Topology.QUADS, -1);
        assertNotNull(decoded);
        float z0 = decoded.getFloat(8);
        float z1 = decoded.getFloat(4 * 64 + 8);
        float z2 = decoded.getFloat(8 * 64 + 8);
        assertEquals(0.03125f, z0, 1e-6f);
        assertEquals(0.03125f + LegacyEntityVertices.COPLANAR_LAYER_OFFSET, z1, 1e-6f);
        assertEquals(0.03125f + 2f * LegacyEntityVertices.COPLANAR_LAYER_OFFSET, z2, 1e-6f);
    }

    @Test
    void promotesItemAtlasToolsToOpaqueCutoutButPreservesTranslucentBlocks() {
        assertTrue(WorldEntityCapture.shouldPromoteItemAtlasToCutout(true, true, 26, true, false));
        // Held stained glass / ice (ItemBlock) stays alpha-blended!
        assertFalse(WorldEntityCapture.shouldPromoteItemAtlasToCutout(true, true, 26, true, true));
        // Non-item-atlas textures (beacons, custom translucent shields) stay alpha-blended!
        assertFalse(WorldEntityCapture.shouldPromoteItemAtlasToCutout(true, true, 26, false, false));
        // Depth-disabled effects stay alpha-blended!
        assertFalse(WorldEntityCapture.shouldPromoteItemAtlasToCutout(true, false, 26, true, false));
    }
}
