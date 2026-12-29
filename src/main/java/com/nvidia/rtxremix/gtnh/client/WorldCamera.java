package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.glsm.GLSMMatrices;
import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.core.SceneCamera;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.entity.EntityLivingBase;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import static org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX;
import static org.lwjgl.opengl.GL11.GL_PROJECTION_MATRIX;
import static org.lwjgl.opengl.GL11C.glGetFloatv;

@Lwjgl3Aware
final class WorldCamera {
    private final Matrix4f modelView = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private final float[] glMatrix = new float[16];
    private float handProjectionX;
    private float handProjectionY;

    CameraInfo capture(SceneCamera camera, EntityLivingBase viewer, float partialTicks) {
        readModelView();
        readProjection();
        double x = viewer.lastTickPosX + (viewer.posX - viewer.lastTickPosX) * partialTicks;
        double y = viewer.lastTickPosY + (viewer.posY - viewer.lastTickPosY) * partialTicks;
        double z = viewer.lastTickPosZ + (viewer.posZ - viewer.lastTickPosZ) * partialTicks;
        return camera.update(modelView, projection, x, y, z);
    }

    void captureMatrices(Matrix4f model, Matrix4f projection) {
        readModelView();
        readProjection();
        model.set(modelView);
        projection.set(this.projection);
    }

    boolean captureHandProjection() {
        readProjection();
        handProjectionX = projection.m00();
        handProjectionY = projection.m11();
        return Float.isFinite(handProjectionX) && handProjectionX > 0f
                && Float.isFinite(handProjectionY) && handProjectionY > 0f && projection.m23() == -1f
                && projection.m20() == 0f && projection.m21() == 0f
                && projection.m30() == 0f && projection.m31() == 0f;
    }

    String diagnoseProjection() {
        return String.format(java.util.Locale.ROOT,
                "m00=%.3f,m11=%.3f,m23=%.3f,m20=%.3f,m21=%.3f,m30=%.3f,m31=%.3f",
                projection.m00(), projection.m11(), projection.m23(),
                projection.m20(), projection.m21(), projection.m30(), projection.m31());
    }

    private void readProjection() {
        if (RemixClient.angelicaLoaded()) {
            projection.set(GLSMMatrices.getProjectionMatrix());
        } else {
            glGetFloatv(GL_PROJECTION_MATRIX, glMatrix);
            projection.set(glMatrix);
        }
    }

    Matrix4f currentModelToScene(SceneCamera camera) {
        readModelView();
        return camera.modelToScene(modelView);
    }

    Matrix4fc currentViewModelToScene(SceneCamera camera) {
        readModelView();
        return camera.viewModelToScene(modelView, handProjectionX, handProjectionY);
    }

    private void readModelView() {
        if (RemixClient.angelicaLoaded()) {
            modelView.set(GLSMMatrices.getModelViewMatrix());
        } else {
            glGetFloatv(GL_MODELVIEW_MATRIX, glMatrix);
            modelView.set(glMatrix);
        }
    }
}
