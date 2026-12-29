package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.CameraType;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** Consistent world-to-scene and raster transforms for one captured host camera. */
public final class SceneCamera {
    private static final int ORIGIN_STEP = 1024;
    private static final int ORIGIN_RADIUS = 768;
    private static final float VIEW_MODEL_SCALE = 0.1f;
    private final Matrix4f inverseView = new Matrix4f();
    private final Matrix4f rasterProjection = new Matrix4f();
    private final Matrix4f modelInScene = new Matrix4f();
    private final CameraInfo info = new CameraInfo();
    private final CameraInfo viewModelInfo = new CameraInfo();
    private final CameraInfoParameterizedEXT parameters = new CameraInfoParameterizedEXT();
    private double renderX;
    private double renderY;
    private double renderZ;
    private double eyeX;
    private double eyeY;
    private double eyeZ;
    private int originX;
    private int originZ;
    private boolean lockedOrigin;
    private float projectionX;
    private float projectionY;

    public SceneCamera() {
        info.type = CameraType.WORLD;
        info.parameterizedExt = parameters;
        viewModelInfo.type = CameraType.VIEW_MODEL;
        // The pose is corrected for the hand FOV before submission, so both native cameras use the same projection.
        viewModelInfo.parameterizedExt = parameters;
    }

    public CameraInfo update(Matrix4fc modelView, Matrix4fc projection, double renderX, double renderY, double renderZ) {
        modelView.invert(inverseView);
        projection.mul(modelView, rasterProjection);
        projectionX = projection.m00();
        projectionY = projection.m11();
        this.renderX = renderX;
        this.renderY = renderY;
        this.renderZ = renderZ;
        eyeX = renderX + inverseView.m30();
        eyeY = renderY + inverseView.m31();
        eyeZ = renderZ + inverseView.m32();
        // Rebase the native float coordinates and leave room past the midpoint so the origin is stable.
        if (!lockedOrigin) {
            if (Math.abs(eyeX - originX) > ORIGIN_RADIUS) originX = nearestOrigin(eyeX);
            if (Math.abs(eyeZ - originZ) > ORIGIN_RADIUS) originZ = nearestOrigin(eyeZ);
        }
        parameters.position.x = (float) (eyeX - originX);
        parameters.position.y = (float) eyeY;
        parameters.position.z = (float) (eyeZ - originZ);
        parameters.forward.x = -inverseView.m20();
        parameters.forward.y = -inverseView.m21();
        parameters.forward.z = -inverseView.m22();
        parameters.up.x = inverseView.m10();
        parameters.up.y = inverseView.m11();
        parameters.up.z = inverseView.m12();
        parameters.right.x = inverseView.m00();
        parameters.right.y = inverseView.m01();
        parameters.right.z = inverseView.m02();
        parameters.fovYInDegrees = (float) Math.toDegrees(2 * Math.atan(1 / projection.m11()));
        parameters.aspect = projection.m11() / projection.m00();
        parameters.nearPlane = projection.perspectiveNear();
        parameters.farPlane = projection.perspectiveFar();
        return info;
    }

    public CameraInfoParameterizedEXT parameters() { return parameters; }
    public CameraInfo viewModelInfo() { return viewModelInfo; }
    public double eyeX() { return eyeX; }
    public double eyeY() { return eyeY; }
    public double eyeZ() { return eyeZ; }
    public double renderX() { return renderX; }
    public double renderY() { return renderY; }
    public double renderZ() { return renderZ; }
    public int originX() { return originX; }
    public int originZ() { return originZ; }
    public Matrix4fc rasterProjection() { return rasterProjection; }

    public void bindOrigin(int originX, int originZ) {
        this.originX = originX;
        this.originZ = originZ;
        this.lockedOrigin = true;
    }

    public void resetOrigin() {
        originX = 0;
        originZ = 0;
        lockedOrigin = false;
    }

    public void rasterOffset(int x, int y, int z, Vector3f target) {
        target.set((float) (x - renderX), (float) (y - renderY), (float) (z - renderZ));
    }

    /** Returns a borrowed transform in this capture's rebased scene coordinates. */
    public Matrix4f modelToScene(Matrix4fc modelView) {
        inverseView.mul(modelView, modelInScene);
        return translateModelToScene();
    }

    /** Converts a camera-relative world matrix (offset from renderX/Y/Z) directly into rebased scene coordinates. */
    public Matrix4f worldRelativeToScene(Matrix4fc modelRelativeToRender) {
        modelInScene.set(modelRelativeToRender);
        return translateModelToScene();
    }

    /** Converts the stock hand's eye-space transform to the scene's camera and projection. */
    public Matrix4fc viewModelToScene(Matrix4fc handModelView, float handProjectionX, float handProjectionY) {
        inverseView.scale(VIEW_MODEL_SCALE * handProjectionX / projectionX,
                VIEW_MODEL_SCALE * handProjectionY / projectionY, VIEW_MODEL_SCALE, modelInScene).mul(handModelView);
        return translateModelToScene();
    }

    private Matrix4f translateModelToScene() {
        return modelInScene.setTranslation(
                (float) (modelInScene.m30() + (renderX - originX)),
                (float) (modelInScene.m31() + renderY),
                (float) (modelInScene.m32() + (renderZ - originZ)));
    }

    public Matrix4f modelToRaster(Matrix4fc model, int modelOriginX, int modelOriginZ, Matrix4f target) {
        target.set(model).setTranslation((float) (model.m30() - (renderX - modelOriginX)),
                (float) (model.m31() - renderY), (float) (model.m32() - (renderZ - modelOriginZ)));
        return rasterProjection.mul(target, target);
    }

    private static int nearestOrigin(double position) {
        return Math.floorDiv((int) Math.floor(position) + ORIGIN_STEP / 2, ORIGIN_STEP) * ORIGIN_STEP;
    }
}
