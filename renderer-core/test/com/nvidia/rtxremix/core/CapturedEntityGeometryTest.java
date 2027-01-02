package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class CapturedEntityGeometryTest {
    private static CapturedEntityGeometry makeDrawerQuad(float z, float nx, float ny, float nz) {
        var buf = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        float[][] pts = {{0f, 16f, z}, {16f, 16f, z}, {16f, 0f, z}, {0f, 0f, z}};
        for (float[] p : pts) {
            HardcodedVertex.create(p[0], p[1], p[2], nx, ny, nz, 0f, 0f, 0xFFFF6400).writeTo(buf);
        }
        buf.flip();
        return new CapturedEntityGeometry(buf, Topology.QUADS);
    }

    private static ByteBuffer readVertices(CapturedEntityGeometry geom) {
        var out = ByteBuffer.allocate(geom.vertexCount() * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        geom.write(out);
        return out;
    }

    @Test
    void reconditionsStorageDrawerPosePreservingPositionsAndAligningOutwardNormals() {
        // Exact TileEntityDrawersRenderer alignRendering(WEST) + moveRendering(0.5, ..., depth)
        var origPose = new Matrix4f()
                .translate(6f, 4f, -4f)
                .translate(0.5f, 0.5f, 0.5f)
                .rotate((float) Math.toRadians(180.0), 0f, 0f, 1f)
                .rotate((float) Math.toRadians(270.0), 0f, 1f, 0f)
                .translate(-0.5f, -0.5f, -0.5f)
                .translate(0f, 0f, 0.0575f)
                .scale(0.0625f, 0.0625f, -0.0001f)
                .scale(0.5f, 0.5f, 1f);
        assertTrue(origPose.determinant3x3() < 0f);

        // GT item quad at z = 0.001, normal = (0, 0, -1)
        var gtQuad = makeDrawerQuad(0.001f, 0f, 0f, -1f);
        float columnScale = -256.0f;
        var recondPose = new Matrix4f(origPose);
        recondPose.m20(recondPose.m20() * columnScale);
        recondPose.m21(recondPose.m21() * columnScale);
        recondPose.m22(recondPose.m22() * columnScale);
        assertTrue(recondPose.determinant3x3() > 1.0e-5f);

        var recondGeom = gtQuad.withAxisReconditioned(2, columnScale);
        var origData = readVertices(gtQuad);
        var newData = readVertices(recondGeom);
        for (int v = 0; v < 4; v++) {
            int off = v * HardcodedVertex.STRIDE;
            var pOrig = new Vector3f(origData.getFloat(off), origData.getFloat(off + 4), origData.getFloat(off + 8));
            var pNew = new Vector3f(newData.getFloat(off), newData.getFloat(off + 4), newData.getFloat(off + 8));
            origPose.transformPosition(pOrig);
            recondPose.transformPosition(pNew);
            assertEquals(pOrig.x, pNew.x, 1e-6f);
            assertEquals(pOrig.y, pNew.y, 1e-6f);
            assertEquals(pOrig.z, pNew.z, 1e-6f);
        }

        // World geometric normal AND world vertex normal (L')^-T * n' must BOTH face outward (-1, 0, 0)!
        float[] worldGeomNormal = new float[3];
        assertTrue(recondGeom.firstFaceWorldNormal(recondPose, worldGeomNormal));
        assertEquals(-1f, worldGeomNormal[0], 1e-5f);
        assertEquals(0f, worldGeomNormal[1], 1e-5f);
        assertEquals(0f, worldGeomNormal[2], 1e-5f);

        var normalMat = new Matrix3f();
        recondPose.normal(normalMat);
        var worldVertexNormal = new Vector3f(newData.getFloat(12), newData.getFloat(16), newData.getFloat(20))
                .mul(normalMat).normalize();
        assertEquals(-1f, worldVertexNormal.x, 1e-5f);
        assertEquals(0f, worldVertexNormal.y, 1e-5f);
        assertEquals(0f, worldVertexNormal.z, 1e-5f);
    }

    @Test
    void vanillaZeroZDrawerQuadReusesOriginalGeometryInstance() {
        var vanillaQuad = makeDrawerQuad(0.0f, 0f, 0f, -1f);
        assertSame(vanillaQuad, vanillaQuad.withAxisReconditioned(2, -256.0f));
    }

    @Test
    void tiltedNormalMatchesNegatedInverseTransposeUnderArbitraryNegativeMatrix() {
        var origPose = new Matrix4f()
                .m00(0.8f).m01(0.2f).m02(-0.1f)
                .m10(-0.1f).m11(0.9f).m12(0.15f)
                .m20(0.02f).m21(-0.01f).m22(-0.05f);
        assertTrue(origPose.determinant3x3() < 0f);

        var nLocal = new Vector3f(0.4f, -0.3f, -0.8660254f).normalize();
        var geom = makeDrawerQuad(0.5f, nLocal.x, nLocal.y, nLocal.z);
        float columnScale = -16.0f;
        var recondPose = new Matrix4f(origPose);
        recondPose.m20(recondPose.m20() * columnScale);
        recondPose.m21(recondPose.m21() * columnScale);
        recondPose.m22(recondPose.m22() * columnScale);

        var recondGeom = geom.withAxisReconditioned(2, columnScale);
        var newData = readVertices(recondGeom);
        var expected = new Vector3f(nLocal).mul(origPose.normal(new Matrix3f())).negate().normalize();
        var actual = new Vector3f(newData.getFloat(12), newData.getFloat(16), newData.getFloat(20))
                .mul(recondPose.normal(new Matrix3f())).normalize();
        assertEquals(expected.x, actual.x, 1e-5f);
        assertEquals(expected.y, actual.y, 1e-5f);
        assertEquals(expected.z, actual.z, 1e-5f);
    }

    private static CapturedEntityGeometry makeUvQuad(float u0, float v0, float u1, float v1) {
        var buf = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        HardcodedVertex.create(0f, 0f, 0f, 0f, 0f, 1f, u0, v0, -1).writeTo(buf);
        HardcodedVertex.create(1f, 0f, 0f, 0f, 0f, 1f, u1, v0, -1).writeTo(buf);
        HardcodedVertex.create(1f, 1f, 0f, 0f, 0f, 1f, u1, v1, -1).writeTo(buf);
        HardcodedVertex.create(0f, 1f, 0f, 0f, 0f, 1f, u0, v1, -1).writeTo(buf);
        buf.flip();
        return new CapturedEntityGeometry(buf, Topology.QUADS);
    }

    @Test
    void partialAlphaCutoutBuildsGreedyOpaqueDepthSubQuadsLeavingHolesOpen() {
        // 8x8 texture: left columns [0..2) and right columns [6..8) opaque (alpha=255),
        // middle columns [2..6) transparent (alpha=0) — mirrors Zombie Pigman bipedHeadwear face.
        int w = 8, h = 8;
        var rgba = ByteBuffer.allocate(w * h * 4);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int idx = (y * w + x) * 4;
                rgba.put(idx + 3, (x < 2 || x >= 6) ? (byte) 255 : (byte) 0);
            }
        }
        var coverage = new CapturedEntityGeometry.CutoutCoverage(rgba, w, h);
        var fullFace = makeUvQuad(0f, 0f, 1f, 1f);
        var opaqueStripOnly = makeUvQuad(0f, 0f, 0.25f, 1f);

        assertFalse(coverage.empty(fullFace, 26));
        assertTrue(coverage.hasTransparentHoles(fullFace, 26));
        assertFalse(coverage.hasTransparentHoles(opaqueStripOnly, 26));

        float[] positions = coverage.buildOpaqueDepthPositions(fullFace, 26);
        assertNotNull(positions);
        // Greedy merge produces exactly 2 vertical strips (2 quads = 4 triangles = 36 floats).
        assertEquals(36, positions.length);
        // No vertex may fall strictly inside the transparent cheek hole x in (0.25, 0.75).
        for (int i = 0; i < positions.length; i += 3) {
            float x = positions[i];
            assertTrue(x <= 0.2501f || x >= 0.7499f, "Unexpected vertex in transparent hole at x=" + x);
        }
    }

    @Test
    void oversizedTextureWithTransparentHolesReturnsNullCustomDepthPositions() {
        int w = 512, h = 512;
        var rgba = ByteBuffer.allocate(w * h * 4);
        // Half opaque, half transparent.
        for (int i = 0; i < w * h / 2; i++) rgba.put(i * 4 + 3, (byte) 255);
        var coverage = new CapturedEntityGeometry.CutoutCoverage(rgba, w, h);
        var face = makeUvQuad(0f, 0f, 1f, 1f);
        assertTrue(coverage.hasTransparentHoles(face, 26));
        assertNull(coverage.buildOpaqueDepthPositions(face, 26));
    }

    @Test
    void largeItemAtlasCutoutCutsOut16x16SpriteFaceAnd1DExtrudedSideSlices() {
        // Simulate a 512x512 item atlas with a 16x16 sprite at tile (0,0) whose top-left 8x8 quadrant is opaque
        // and the remaining 3 quadrants are transparent (like a sword/tool sprite).
        int w = 512, h = 512;
        var rgba = ByteBuffer.allocate(w * h * 4);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) rgba.put((y * w + x) * 4 + 3, (byte) 255);
        }
        var coverage = new CapturedEntityGeometry.CutoutCoverage(rgba, w, h);
        float spriteU = 16f / w, spriteV = 16f / h;

        // 1) Front 2D face of the 16x16 sprite
        var frontFace = makeUvQuad(0f, 0f, spriteU, spriteV);
        assertTrue(coverage.hasTransparentHoles(frontFace, 26));
        float[] frontPos = coverage.buildOpaqueDepthPositions(frontFace, 26);
        assertNotNull(frontPos);
        assertEquals(18, frontPos.length); // 1 merged 8x8 quad = 2 triangles = 18 floats
        for (int i = 0; i < frontPos.length; i += 3) {
            assertTrue(frontPos[i] <= 0.5001f && frontPos[i + 1] <= 0.5001f,
                    "Front depth leaked into transparent area: (" + frontPos[i] + "," + frontPos[i + 1] + ")");
        }

        // 2) 1D constant-U vertical side slice at column 4 (opaque in y=0..7, transparent in y=8..15)
        var sliceBuf = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        float sliceU = 4.5f / w;
        HardcodedVertex.create(0.25f, 0f, -0.0625f, -1f, 0f, 0f, sliceU, spriteV, -1).writeTo(sliceBuf);
        HardcodedVertex.create(0.25f, 0f, 0f, -1f, 0f, 0f, sliceU, spriteV, -1).writeTo(sliceBuf);
        HardcodedVertex.create(0.25f, 1f, 0f, -1f, 0f, 0f, sliceU, 0f, -1).writeTo(sliceBuf);
        HardcodedVertex.create(0.25f, 1f, -0.0625f, -1f, 0f, 0f, sliceU, 0f, -1).writeTo(sliceBuf);
        sliceBuf.flip();
        var sideSlice = new CapturedEntityGeometry(sliceBuf, Topology.QUADS);
        assertTrue(coverage.hasTransparentHoles(sideSlice, 26));
        float[] slicePos = coverage.buildOpaqueDepthPositions(sideSlice, 26);
        assertNotNull(slicePos);
        assertEquals(18, slicePos.length);
        // v=0..8/512 maps to top half y in [0.5..1.0]; lower transparent half y < 0.5 must stay open!
        for (int i = 0; i < slicePos.length; i += 3) {
            assertTrue(slicePos[i + 1] >= 0.4999f, "Side slice depth leaked into transparent half y=" + slicePos[i + 1]);
        }
    }

    @Test
    void largeAtlasUsesTheActualAlphaReferenceForCoverageAndShapeDepth() {
        int width = 512;
        var pixels = ByteBuffer.allocate(width * 4);
        pixels.put(3, (byte) 90).put(7, (byte) 15).put(11, (byte) 255);
        var coverage = new CapturedEntityGeometry.CutoutCoverage(pixels, width, 1);
        var first = makeUvQuad(0, 0, 1f / width, 1);
        assertTrue(coverage.empty(first, 90));
        assertFalse(coverage.empty(first, 89));
        assertTrue(coverage.hasTransparentHoles(first, 127));
        assertFalse(coverage.hasTransparentHoles(first, 26));
        var second = makeUvQuad(1f / width, 0, 2f / width, 1);
        assertTrue(coverage.empty(second, 16));
        assertFalse(coverage.empty(second, 14));
        assertTrue(coverage.hasTransparentHoles(second, 16));
        var entire = makeUvQuad(0, 0, 3f / width, 1);
        var depth = coverage.buildOpaqueDepthPositions(entire, 127);
        assertEquals(18, depth.length);
        for (int i = 0; i < depth.length; i += 3) assertTrue(depth[i] >= 0.6666f);
    }

    @Test
    void animatedSpritesPreserveAllVisibleFramesAndOnlyOccludeAtStablePixels() {
        var pixels = ByteBuffer.allocate(4 * 4);
        pixels.put(7, (byte) 255).put(11, (byte) 255).put(15, (byte) 255);
        var coverage = new CapturedEntityGeometry.CutoutCoverage(pixels, 4, 1);
        var left = makeUvQuad(0, 0, 0.25f, 1);
        var middle = makeUvQuad(0.25f, 0, 0.5f, 1);
        assertTrue(coverage.empty(left, 26));
        coverage.includeFrame(0, 0, 3, 1, new int[]{0xffffffff, 0, 0xffffffff});
        assertFalse(coverage.empty(left, 26));
        assertFalse(coverage.empty(middle, 26));
        assertTrue(coverage.hasTransparentHoles(middle, 26));
        var depth = coverage.buildOpaqueDepthPositions(makeUvQuad(0, 0, 1, 1), 26);
        assertEquals(18, depth.length);
        for (int i = 0; i < depth.length; i += 3) assertTrue(depth[i] >= 0.5f);
        coverage.includeFrame(2, 0, 1, 1, null);
        assertFalse(coverage.empty(makeUvQuad(0.5f, 0, 0.75f, 1), 26));
        assertTrue(coverage.hasTransparentHoles(makeUvQuad(0.5f, 0, 0.75f, 1), 26));
        assertFalse(coverage.hasTransparentHoles(makeUvQuad(0.75f, 0, 1, 1), 26));
    }
}
