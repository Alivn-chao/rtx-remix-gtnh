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
}
