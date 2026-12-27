package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.CameraType;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FirstPersonViewModelTest {
    @Test
    void viewModelCameraSharesWorldProjectionForIdentityMotionCorrection() {
        var camera = new SceneCamera();
        var modelView = new Matrix4f().identity();
        var projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 512f);

        var world = camera.update(modelView, projection, 100.0, 65.0, -40.0);

        assertEquals(CameraType.VIEW_MODEL, camera.viewModelInfo().type);
        assertSame(world.parameterizedExt, camera.viewModelInfo().parameterizedExt);
    }

    @Test
    void mirroredOffhandViewModelPoseHasNegativeDeterminant() {
        var camera = new SceneCamera();
        var modelView = new Matrix4f().identity();
        var projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 512f);
        camera.update(modelView, projection, 0.0, 64.0, 0.0);

        var mainHand = new Matrix4f().translate(0.56f, -0.52f, -0.72f);
        var offHandMirrored = new Matrix4f().scale(-1f, 1f, 1f).translate(0.56f, -0.52f, -0.72f);

        assertTrue(camera.viewModelToScene(mainHand, projection.m00(), projection.m11()).determinant3x3() > 0f);
        assertTrue(camera.viewModelToScene(offHandMirrored, projection.m00(), projection.m11()).determinant3x3() < 0f);
    }
}
