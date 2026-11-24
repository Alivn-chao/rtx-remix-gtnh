package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.glsm.GLSMMatrices;
import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.CameraType;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.entity.EntityLivingBase;
import org.joml.Matrix4f;

import static org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX;
import static org.lwjgl.opengl.GL11.GL_PROJECTION_MATRIX;
import static org.lwjgl.opengl.GL11C.glGetFloatv;

@Lwjgl3Aware
final class WorldCamera {
    private static final int ORIGIN_STEP = 1024;
    private static final int ORIGIN_RADIUS = 768;
    private final Matrix4f inverse = new Matrix4f();
    private final Matrix4f modelView = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private final Matrix4f rasterProjection = new Matrix4f();
    private final Matrix4f capturedModel = new Matrix4f();
    private final float[] glMatrix = new float[16];
    private final CameraInfo info = new CameraInfo();
    final CameraInfoParameterizedEXT parameters = new CameraInfoParameterizedEXT();
    double renderX;
    double renderY;
    double renderZ;
    double eyeX;
    double eyeY;
    double eyeZ;
    int originX;
    int originZ;

    WorldCamera() {
        info.type = CameraType.WORLD;
        info.parameterizedExt = parameters;
    }

    CameraInfo capture(EntityLivingBase viewer, float partialTicks) {
        if (RemixClient.angelicaLoaded()) {
            modelView.set(GLSMMatrices.getModelViewMatrix());
            projection.set(GLSMMatrices.getProjectionMatrix());
        } else {
            glGetFloatv(GL_MODELVIEW_MATRIX, glMatrix);
            modelView.set(glMatrix);
            glGetFloatv(GL_PROJECTION_MATRIX, glMatrix);
            projection.set(glMatrix);
        }

        modelView.invert(inverse);
        renderX = viewer.lastTickPosX + (viewer.posX - viewer.lastTickPosX) * partialTicks;
        renderY = viewer.lastTickPosY + (viewer.posY - viewer.lastTickPosY) * partialTicks;
        renderZ = viewer.lastTickPosZ + (viewer.posZ - viewer.lastTickPosZ) * partialTicks;
        eyeX = renderX + inverse.m30();
        eyeY = renderY + inverse.m31();
        eyeZ = renderZ + inverse.m32();
        // Keep Remix's float transforms near zero while Forge keeps its world coordinates.
        // Leave room past the grid midpoint so the origin stays stable during normal movement.
        if (Math.abs(eyeX - originX) > ORIGIN_RADIUS) originX = nearestOrigin(eyeX);
        if (Math.abs(eyeZ - originZ) > ORIGIN_RADIUS) originZ = nearestOrigin(eyeZ);
        parameters.position.x = (float) (eyeX - originX);
        parameters.position.y = (float) eyeY;
        parameters.position.z = (float) (eyeZ - originZ);
        parameters.forward.x = -inverse.m20();
        parameters.forward.y = -inverse.m21();
        parameters.forward.z = -inverse.m22();
        parameters.up.x = inverse.m10();
        parameters.up.y = inverse.m11();
        parameters.up.z = inverse.m12();
        parameters.right.x = inverse.m00();
        parameters.right.y = inverse.m01();
        parameters.right.z = inverse.m02();
        parameters.fovYInDegrees = (float) Math.toDegrees(2 * Math.atan(1 / projection.m11()));
        parameters.aspect = projection.m11() / projection.m00();
        parameters.nearPlane = projection.perspectiveNear();
        parameters.farPlane = projection.perspectiveFar();
        return info;
    }

    Matrix4f rasterProjection() {
        return projection.mul(modelView, rasterProjection);
    }

    private static int nearestOrigin(double position) {
        return Math.floorDiv((int) Math.floor(position) + ORIGIN_STEP / 2, ORIGIN_STEP) * ORIGIN_STEP;
    }

    Matrix4f currentModelToScene() {
        if (RemixClient.angelicaLoaded()) {
            capturedModel.set(GLSMMatrices.getModelViewMatrix());
        } else {
            glGetFloatv(GL_MODELVIEW_MATRIX, glMatrix);
            capturedModel.set(glMatrix);
        }
        inverse.mul(capturedModel, capturedModel);
        return capturedModel.setTranslation(
                (float) (capturedModel.m30() + (renderX - originX)),
                (float) (capturedModel.m31() + renderY),
                (float) (capturedModel.m32() + (renderZ - originZ)));
    }
}
