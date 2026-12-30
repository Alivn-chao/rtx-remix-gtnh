package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurfaceReliefTest {
    @Test
    void derivesASlopeFromOpaqueDetail() {
        var albedo = ByteBuffer.allocate(12);
        setGray(albedo, 0, 160, 255);
        setGray(albedo, 1, 130, 255);
        setGray(albedo, 2, 100, 255);
        var normal = ByteBuffer.allocate(4);

        SurfaceRelief.MACHINE.writeNormal(normal, 0, albedo, 3, 1, 0, 0, 0, 3, 1);

        assertTrue(Byte.toUnsignedInt(normal.get(0)) > 128);
        assertEquals(128, Byte.toUnsignedInt(normal.get(1)));
        assertTrue(Byte.toUnsignedInt(normal.get(2)) < 255);
        assertEquals(255, Byte.toUnsignedInt(normal.get(3)));
    }

    @Test
    void ignoresOtherSpritesAndTransparentTexels() {
        var albedo = ByteBuffer.allocate(12);
        setGray(albedo, 0, 255, 255);
        setGray(albedo, 1, 150, 255);
        setGray(albedo, 2, 0, 0);
        var normal = ByteBuffer.allocate(4);

        SurfaceRelief.STONE.writeNormal(normal, 0, albedo, 3, 1, 0, 1, 0, 3, 1);

        assertEquals(128, Byte.toUnsignedInt(normal.get(0)));
        assertEquals(128, Byte.toUnsignedInt(normal.get(1)));
        assertEquals(255, Byte.toUnsignedInt(normal.get(2)));
    }

    @Test
    void preservesDirectXNormalOrientationAndAuthoredSmoothness() {
        var normal = ByteBuffer.allocate(4);
        SurfaceRelief.writeAuthoredNormal(normal, 0, 0xff80bf00);
        assertEquals(128, Byte.toUnsignedInt(normal.get(0)));
        assertEquals(191, Byte.toUnsignedInt(normal.get(1)));
        assertEquals(221, Byte.toUnsignedInt(normal.get(2)));
        assertEquals(255, Byte.toUnsignedInt(normal.get(3)));
        assertEquals(0, Byte.toUnsignedInt(SurfaceRelief.authoredRoughness(0xffff0000)));
        assertEquals(63, Byte.toUnsignedInt(SurfaceRelief.authoredRoughness(0xff800000)));
    }

    @Test
    void padsEmptyLeafPixelsWithoutChangingOpacityOrAuthoredColor() {
        var albedo = ByteBuffer.allocate(16);
        setGray(albedo, 0, 100, 255);
        setGray(albedo, 2, 112, 0);
        assertEquals(1, AtlasMaterials.padTransparentLeafColors(albedo, 4, 0, 0, 3, 1));
        assertEquals(0x4e4e4e00, albedo.getInt(4));
        assertEquals(0x70707000, albedo.getInt(8));
        assertEquals(0, albedo.getInt(12));
    }

    @Test
    void animatedMaterialFollowsInitialAtlasOwnershipIndependentlyOfEmissionTint() {
        var sidecar = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        assertFalse(AtlasMaterials.needsAutoPbrMaterial(sidecar, true));
        assertTrue(AtlasMaterials.needsAutoPbrMaterial(sidecar, false));
        assertTrue(AtlasMaterials.needsAutoPbrMaterial(null, true));
        assertTrue(AtlasMaterials.needsAutoPbrMaterial(null, false));
    }

    @Test
    void readsAuthoredLabPbrIndependentOfProceduralReliefAndSamplesFirstFrameOfAnimatedStrips() {
        assertTrue(AtlasMaterials.shouldReadNormal(true, null));
        assertTrue(AtlasMaterials.shouldReadSpecular(true, "minecraft"));
        assertFalse(AtlasMaterials.shouldReadNormal(false, null));
        assertTrue(AtlasMaterials.shouldReadNormal(false, GlassFinish.BUBBLE));
        assertTrue(AtlasMaterials.shouldReadSpecular(false, "appliedenergistics2"));
        assertEquals(255, Byte.toUnsignedInt(AtlasMaterials.authoredMetallic(0xff00e600)));
        assertEquals(0, Byte.toUnsignedInt(AtlasMaterials.authoredMetallic(0xff00e500)));

        var strip = new BufferedImage(2, 4, BufferedImage.TYPE_INT_ARGB);
        strip.setRGB(0, 0, 0xff112233);
        strip.setRGB(0, 1, 0xff445566);
        strip.setRGB(0, 2, 0xff99aabb);
        strip.setRGB(0, 3, 0xffccddee);
        assertEquals(0xff112233, AtlasMaterials.sampleSidecar(strip, 0, 0, 2, 2, 2));
        assertEquals(0xff445566, AtlasMaterials.sampleSidecar(strip, 0, 1, 2, 2, 2));
    }

    @Test
    void decodesLabPbrSssHeightAoAndFullResolutionAtlasSettings() {
        assertEquals(0, Byte.toUnsignedInt(SurfaceRelief.authoredSss(0xff000000)));
        assertEquals(0, Byte.toUnsignedInt(SurfaceRelief.authoredSss(0xff000040)));
        assertEquals(0, Byte.toUnsignedInt(SurfaceRelief.authoredSss(0xff000041)));
        assertEquals(127, Byte.toUnsignedInt(SurfaceRelief.authoredSss(0xff0000a0)));
        assertEquals(255, Byte.toUnsignedInt(SurfaceRelief.authoredSss(0xff0000ff)));

        var albedo = ByteBuffer.allocate(4);
        albedo.put((byte) 200).put((byte) 100).put((byte) 50).put((byte) 180);
        SurfaceRelief.applyAuthoredAo(albedo, 0, 128);
        assertEquals(100, Byte.toUnsignedInt(albedo.get(0)));
        assertEquals(50, Byte.toUnsignedInt(albedo.get(1)));
        assertEquals(25, Byte.toUnsignedInt(albedo.get(2)));
        assertEquals(180, Byte.toUnsignedInt(albedo.get(3)));

        var flatNormal = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        var zeroAlphaNormal = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        var heightNormal = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                flatNormal.setRGB(x, y, 0xff8080ff);
                zeroAlphaNormal.setRGB(x, y, 0x00808000);
                heightNormal.setRGB(x, y, 0xff8080ff);
            }
        }
        heightNormal.setRGB(1, 1, 0xd08080c0);
        assertFalse(AtlasMaterials.hasAuthoredHeight(flatNormal));
        assertFalse(AtlasMaterials.hasAuthoredHeight(zeroAlphaNormal));
        assertTrue(AtlasMaterials.hasAuthoredHeight(heightNormal));
        assertFalse(AtlasMaterials.hasAuthoredAo(flatNormal));
        assertFalse(AtlasMaterials.hasAuthoredAo(zeroAlphaNormal));
        assertTrue(AtlasMaterials.hasAuthoredAo(heightNormal));

        var porosityOnly = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        var sssSpec = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                porosityOnly.setRGB(x, y, 0xff401040);
                sssSpec.setRGB(x, y, 0xff401000);
            }
        }
        sssSpec.setRGB(0, 1, 0xff4010c0);
        assertFalse(AtlasMaterials.hasAuthoredSss(porosityOnly));
        assertTrue(AtlasMaterials.hasAuthoredSss(sssSpec));

        assertEquals(8192, AtlasMaterials.pbrAtlasSide(8192));
        assertEquals(AtlasMaterials.DEFAULT_POM_DISPLACE_IN, AtlasMaterials.parsePomDisplaceIn(null));
        assertEquals(0.0f, AtlasMaterials.parsePomDisplaceIn("0"));
        assertEquals(0.35f, AtlasMaterials.parsePomDisplaceIn("0.35"));
        assertEquals(AtlasMaterials.DEFAULT_POM_DISPLACE_IN, AtlasMaterials.parsePomDisplaceIn("bad"));
        assertEquals(128f / 16384f, AtlasMaterials.spriteUvScale(128, 128, 16384, 16384), 1e-7f);
        assertEquals(0.25f * (128f / 16384f),
                AtlasMaterials.atlasPomDisplaceIn(0.25f, AtlasMaterials.spriteUvScale(128, 128, 16384, 16384)), 1e-7f);
        assertEquals(0.0f, AtlasMaterials.atlasPomDisplaceIn(0.25f, 0f));
        assertFalse(AtlasMaterials.supportsPomHeight(16, 16));
        assertTrue(AtlasMaterials.supportsPomHeight(32, 32));
        assertTrue(AtlasMaterials.supportsPomHeight(128, 128));
        assertFalse(AtlasMaterials.supportsPomHeight(512, 512));
        assertEquals(255, Byte.toUnsignedInt(AtlasMaterials.scaleHeightDepth(255, 0.25f)));
        assertEquals(241, Byte.toUnsignedInt(AtlasMaterials.scaleHeightDepth(200, 0.25f)));
        assertEquals(200, Byte.toUnsignedInt(AtlasMaterials.scaleHeightDepth(200, 1.0f)));
    }

    @Test
    void buildsUpstreamAlignedSubsurfaceExtensionsAndSplitsSssQuads() {
        var solid = TerrainAtlas.buildSubsurface(true, 11L, 22L, 0L);
        assertEquals(11L, solid.subsurfaceTransmittanceTexture);
        assertEquals(1, solid.subsurfaceDiffusionProfile);
        assertEquals(22L, solid.subsurfaceRadiusTexture);
        assertEquals(AtlasMaterials.DIFFUSION_SSS_RADIUS_SCALE, solid.subsurfaceRadiusScale);
        assertEquals(AtlasMaterials.DIFFUSION_SSS_MAX_SAMPLE_RADIUS, solid.subsurfaceMaxSampleRadius);

        var cutoutFallback = TerrainAtlas.buildSubsurface(false, 11L, 22L, 0L);
        assertEquals(0, cutoutFallback.subsurfaceDiffusionProfile);
        assertEquals(22L, cutoutFallback.subsurfaceThicknessTexture);
        assertEquals(11L, cutoutFallback.subsurfaceSingleScatteringAlbedoTexture);
        assertEquals(AtlasMaterials.THIN_SSS_MEASUREMENT_DISTANCE, cutoutFallback.subsurfaceMeasurementDistance);

        var cutoutExplicit = TerrainAtlas.buildSubsurface(false, 11L, 22L, 33L);
        assertEquals(33L, cutoutExplicit.subsurfaceSingleScatteringAlbedoTexture);

        byte[] twoQuads = new byte[2 * 4 * HardcodedVertex.STRIDE];
        var buf = ByteBuffer.wrap(twoQuads).order(ByteOrder.nativeOrder());
        writeQuadUv(buf, 0, 0.1f, 0.1f);
        writeQuadUv(buf, 1, 0.8f, 0.8f);
        var mixed = new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.SOLID, twoQuads, true, null);
        var decal = new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.DECAL, twoQuads, true, null);

        var split = TerrainScene.splitSubsurfaceLayers(List.of(mixed, decal), (u, v) -> u > 0.5f);
        assertEquals(3, split.size());
        assertFalse(split.get(0).subsurface());
        assertEquals(4, split.get(0).vertexCount());
        assertTrue(split.get(1).subsurface());
        assertEquals(4, split.get(1).vertexCount());
        assertSame(decal, split.get(2));
        assertFalse(split.get(2).subsurface());
    }

    private static void writeQuadUv(ByteBuffer buf, int quad, float u, float v) {
        int base = quad * 4 * HardcodedVertex.STRIDE;
        for (int vertex = 0; vertex < 4; vertex++) {
            int offset = base + vertex * HardcodedVertex.STRIDE;
            buf.putFloat(offset + 24, u).putFloat(offset + 28, v);
        }
    }

    private static void setGray(ByteBuffer image, int pixel, int gray, int alpha) {
        int offset = pixel * 4;
        image.put(offset, (byte) gray).put(offset + 1, (byte) gray).put(offset + 2, (byte) gray);
        image.put(offset + 3, (byte) alpha);
    }
}
