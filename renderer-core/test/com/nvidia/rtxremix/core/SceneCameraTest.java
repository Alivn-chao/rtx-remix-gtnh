package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.CameraType;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class SceneCameraTest {
    @Test
    void preservesHandScreenPositionAfterFovCorrectionAndOriginRebase() {
        var camera = new SceneCamera();
        var worldView = new Matrix4f().rotateY(0.5f).translate(0f, -1.6f, 0f);
        var worldProjection = new Matrix4f().perspective(1.3f, 2f, 0.05f, 100f);
        var world = camera.update(worldView, worldProjection, 2030.25, 70.0, -1050.5);
        var handView = new Matrix4f().translate(0.25f, -0.5f, -2.0f).rotateX(0.2f);
        var handProjection = new Matrix4f().perspective(1.0f, 1.8f, 0.05f, 100f);
        var vertex = new Vector3f(0.25f, 0.5f, 0.0f);

        var pose = camera.viewModelToScene(handView, handProjection.m00(), handProjection.m11());
        var rasterPose = camera.modelToRaster(pose, camera.originX(), camera.originZ(), new Matrix4f());
        var projected = rasterPose.transformProject(vertex, new Vector3f());
        var expected = handProjection.mul(handView, new Matrix4f()).transformProject(vertex, new Vector3f());

        assertEquals(2048, camera.originX());
        assertEquals(-1024, camera.originZ());
        assertEquals(expected.x, projected.x, 0.0001f);
        assertEquals(expected.y, projected.y, 0.0001f);
        assertEquals(CameraType.VIEW_MODEL, camera.viewModelInfo().type);
        assertSame(world.parameterizedExt, camera.viewModelInfo().parameterizedExt);
    }

    @Test
    void worldRelativeToSceneMatchesHostViewProjectionRoundTrip() {
        var camera = new SceneCamera();
        var worldView = new Matrix4f().rotateX(0.25f).rotateY(0.75f).translate(0f, -1.62f, 0f);
        var worldProjection = new Matrix4f().perspective(1.22f, 16f / 9f, 0.05f, 256f);
        camera.update(worldView, worldProjection, 2030.25, 72.5, -1050.5);

        // Matches RenderForgeOfGods#renderRing's camera-relative world matrix.
        var ringMatrix = new Matrix4f()
                .translation(12.5f, 4.5f, -38.5f)
                .rotate(0.4f, 0f, 1f, 0f)
                .rotate(1.1f, 1f, 0f, 0f)
                .translate(0f, -3.5f, 0f);
        var scenePose = new Matrix4f(camera.worldRelativeToScene(ringMatrix));
        var rasterPose = camera.modelToRaster(scenePose, camera.originX(), camera.originZ(), new Matrix4f());

        var localPoint = new Vector3f(14f, -2f, 9f);
        var actual = rasterPose.transformProject(localPoint, new Vector3f());
        var expected = worldProjection.mul(worldView, new Matrix4f()).mul(ringMatrix)
                .transformProject(localPoint, new Vector3f());

        assertEquals(expected.x, actual.x, 1e-4f);
        assertEquals(expected.y, actual.y, 1e-4f);
        assertEquals(expected.z, actual.z, 1e-4f);
    }
}
