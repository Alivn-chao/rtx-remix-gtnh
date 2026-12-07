package com.nvidia.rtxremix.gtnh.client;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeometryDepthMaskTest {
    private static FrustumIntersection forwardFrustum() {
        var projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 256f);
        var view = new Matrix4f().lookAt(0f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f);
        return new FrustumIntersection(projection.mul(view));
    }

    @Test
    void sectionInFrustumKeepsVisibleAndPaddedEdgeSectionsAndRejectsBehindCamera() {
        var frustum = forwardFrustum();
        assertTrue(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, -32f),
                "section directly in front of camera must stay visible");
        assertTrue(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, -17f),
                "section within 2-block BOUNDS_PADDING of near plane must stay visible");
        assertFalse(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, 16f),
                "section completely behind camera must be frustum-culled");
        assertFalse(GeometryDepthMask.sectionInFrustum(frustum, 128f, -8f, -32f),
                "section far outside the right frustum plane must be culled");
        assertFalse(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, -320f),
                "section beyond the far plane must be culled");
    }
}
