package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.SceneCamera;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Offscreen GL 4.5 probe for Task B: entity depth non-adjacent dedup, near-budget hits,
 * lifecycle/reload/failure recovery, and 1/32/256/1024 duplicate vs unique scaling benchmarks.
 */
public final class P0EntityDepthProbe {
    private static final int WIDTH = 97;
    private static final int HEIGHT = 63;
    private static final int MAX_SHAPE_INSTANCES = 32;
    private static final int MIN_SHAPE_INSTANCES = 3;

    private static final float[] TRI_A = {
            -0.15f, -0.6f, 0f,
             0.15f, -0.6f, 0f,
             0.0f,   0.6f, 0f
    };
    private static final float[] TRI_B = {
            -0.25f, -0.4f, -0.1f,
             0.25f, -0.4f, -0.1f,
             0.0f,   0.4f, -0.1f
    };

    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }

    private static FloatBuffer directBuffer(float[] data) {
        FloatBuffer buf = BufferUtils.createFloatBuffer(data.length);
        buf.put(data).flip();
        return buf;
    }

    // Mirrors GeometryDepthMask.drawShapeModels grouping for a single mesh.
    private static int expectedGlDrawCalls(int queued) {
        if (queued <= 0) return 0;
        int fullChunks = queued / MAX_SHAPE_INSTANCES;
        int rem = queued % MAX_SHAPE_INSTANCES;
        return fullChunks + (rem >= MIN_SHAPE_INSTANCES ? 1 : rem);
    }

    private static int measure(GeometryDepthMask mask, GeometryDepthMask.ShapeBatch batch, float[] out) {
        // Invalidate the mask's own cross-frame cache so GL_PRIMITIVES_GENERATED reflects this batch alone.
        mask.invalidateCache();
        int q = glGenQueries();
        int depth;
        int primitives;
        glBeginQuery(GL_PRIMITIVES_GENERATED, q);
        try {
            depth = mask.renderShapes(WIDTH, HEIGHT, new SceneCamera(), List.of(), false, batch);
        } finally {
            glEndQuery(GL_PRIMITIVES_GENERATED);
        }
        primitives = glGetQueryObjecti(q, GL_QUERY_RESULT);
        glDeleteQueries(q);
        check(depth != 0, "no depth texture");
        glGetTextureImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, out);
        check(glGetError() == GL_NO_ERROR, "GL error while measuring shape depth");
        return primitives;
    }

    private static int countMismatch(float[] a, float[] b) {
        int mismatches = 0;
        for (int i = 0; i < a.length; i++) {
            if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i])) mismatches++;
        }
        return mismatches;
    }

    private static void verifyEdgeCases(GeometryDepthMask mask) {
        boolean enabled = Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.reuseEntityDepth", "true"));
        var store = new EntityDepthMeshes();
        var posA = directBuffer(TRI_A);
        var posB = directBuffer(TRI_B);
        var a = store.retain(posA);
        var same = store.retain(posA);
        var b = store.retain(posB);
        check(enabled ? same == a : same != a, "unexpected firstHit for reuse=" + enabled);
        check(b != a, "distinct cutout/geometry streams must never share a mesh");

        float[] gold = new float[WIDTH * HEIGHT];
        float[] out = new float[gold.length];
        var left = new Matrix4f().translation(-0.5f, 0f, 0f);
        var right = new Matrix4f().translation(0.5f, 0f, 0f);
        var batch = new GeometryDepthMask.ShapeBatch();

        store.collect(batch, a, left);
        store.collect(batch, a, right);
        int ab = measure(mask, batch, gold);
        check(ab == 2, "AB primitives expected 2, got " + ab);

        batch.clear();
        store.collect(batch, a, left);
        store.collect(batch, a, right);
        store.collect(batch, a, left);
        int aba = measure(mask, batch, out);
        check(countMismatch(gold, out) == 0, "ABA depth mismatch");
        check(enabled ? aba == 2 : aba == 3, "ABA primitives mismatch for reuse=" + enabled + ": " + aba);

        // Cutout difference: same pose, distinct position stream (solid vs cutout).
        var goldCutout = new float[gold.length];
        batch.clear();
        store.collect(batch, a, left);
        store.collect(batch, b, left);
        int cutoutPrims = measure(mask, batch, goldCutout);
        check(cutoutPrims == 2, "solid + cutout at same pose must emit 2 primitives, got " + cutoutPrims);

        // Near-budget existing-key hit without enlarging 4 MiB cap.
        int padFloats = ((((4 << 20) / Float.BYTES) - 18) / 9) * 9;
        var pad = store.retain(BufferUtils.createFloatBuffer(padFloats));
        long bytesBefore = store.retainedBytes();
        var hot = store.retain(posA);
        check(enabled ? hot == a : hot != a, "near-limit hit mismatch for reuse=" + enabled);
        check(store.retainedBytes() == bytesBefore && store.retainedBytes() <= (4L << 20),
                "retainedBytes exceeded cap: " + store.retainedBytes());

        // Cross-frame transform change after clear.
        var shifted = new Matrix4f().translation(-0.3f, 0.1f, 0f);
        batch.clear();
        store.collect(batch, hot, shifted);
        store.collect(batch, hot, right);
        int crossFrame = measure(mask, batch, out);
        check(crossFrame == 2 && !Arrays.equals(out, gold), "cross-frame transform failed");

        // Release old references & pad; remaining hot reference still renders exact depth.
        store.release(same);
        store.release(a);
        store.release(pad);
        store.release(b);
        batch.clear();
        store.collect(batch, hot, left);
        store.collect(batch, hot, right);
        int afterRelease = measure(mask, batch, out);
        check(afterRelease == 2 && countMismatch(gold, out) == 0, "remaining reference invalid");
        store.release(hot);
        check(store.retainedBytes() == 0 && store.retainedMeshes() == 0, "reload/release did not empty store");

        // Real GL mid-upload failure recovery: existing live mesh remains intact and drawable.
        var failFlag = new boolean[] { false };
        var guardedStore = new EntityDepthMeshes(enabled, EntityDepthMeshes.MAX_COMPONENTS,
                new EntityDepthMeshes.BufferOps() {
                    @Override public int create() { return glCreateBuffers(); }
                    @Override public void upload(int buffer, FloatBuffer positions) {
                        if (failFlag[0]) throw new IllegalStateException("injected GL upload failure");
                        glNamedBufferData(buffer, positions, GL_STATIC_DRAW);
                    }
                    @Override public void delete(int buffer) { glDeleteBuffers(buffer); }
                });
        var liveMesh = guardedStore.retain(posA);
        failFlag[0] = true;
        boolean threw = false;
        try {
            guardedStore.retain(posB);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "expected mid-upload failure");
        failFlag[0] = false;
        batch.clear();
        guardedStore.collect(batch, liveMesh, left);
        guardedStore.collect(batch, liveMesh, right);
        int afterFail = measure(mask, batch, out);
        check(afterFail == 2 && countMismatch(gold, out) == 0, "live mesh corrupted after mid-upload failure");
        guardedStore.release(liveMesh);
        check(glGetError() == GL_NO_ERROR, "GL error in edge case verification");
        System.out.printf("edgeCases reuse=%s AB=%d ABA=%d sameKeyNearLimit=%s cutoutPrims=%d afterFail=%d PASS%n",
                enabled, ab, aba, hot == a, cutoutPrims, afterFail);
    }

    private static void benchCase(GeometryDepthMask mask, String label, int count, boolean duplicate,
            boolean interleavedTwo) {
        boolean enabled = Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.reuseEntityDepth", "true"));
        var store = new EntityDepthMeshes();
        var refStore = new EntityDepthMeshes(false, EntityDepthMeshes.MAX_COMPONENTS,
                new EntityDepthMeshes.BufferOps() {
                    @Override public int create() { return glCreateBuffers(); }
                    @Override public void upload(int buffer, FloatBuffer positions) {
                        glNamedBufferData(buffer, positions, GL_STATIC_DRAW);
                    }
                    @Override public void delete(int buffer) { glDeleteBuffers(buffer); }
                });
        var pos = directBuffer(TRI_A);
        var mesh = store.retain(pos);
        var refMesh = refStore.retain(pos);

        var poses = new Matrix4f[count];
        var a = new Matrix4f().translation(-0.4f, 0f, 0f);
        var b = new Matrix4f().translation(0.4f, 0f, 0f);
        for (int i = 0; i < count; i++) {
            if (duplicate) poses[i] = new Matrix4f(a);
            else if (interleavedTwo) poses[i] = new Matrix4f((i & 1) == 0 ? a : b);
            else poses[i] = new Matrix4f().translation((i / Math.max(1f, count - 1f)) * 1.2f - 0.6f, 0f, 0f);
        }

        var batch = new GeometryDepthMask.ShapeBatch();
        var refBatch = new GeometryDepthMask.ShapeBatch();
        for (var p : poses) {
            store.collect(batch, mesh, p);
            refStore.collect(refBatch, refMesh, p);
        }
        float[] out = new float[WIDTH * HEIGHT];
        float[] refOut = new float[WIDTH * HEIGHT];
        int prims = measure(mask, batch, out);
        int refPrims = measure(mask, refBatch, refOut);
        int mismatch = countMismatch(out, refOut);
        check(mismatch == 0, label + " depth mismatch: " + mismatch);

        int queued = (int) (count - store.duplicateDraws());
        int refQueued = count;
        int glDraws = expectedGlDrawCalls(queued);
        int refGlDraws = expectedGlDrawCalls(refQueued);

        System.out.printf("bench reuse=%s mode=%-14s n=%4d keyBytes=%d actualUploads=%d sharedUploads=%d "
                + "queued=%4d dupOmitted=%4d hwPrims=%4d refPrims=%4d instances=%4d glDrawCalls=%2d refGlDrawCalls=%2d mismatch=%d%n",
                enabled, label, count, store.retainedBytes(), store.actualUploads(), store.sharedUploads(),
                queued, store.duplicateDraws(), prims, refPrims, queued, glDraws, refGlDraws, mismatch);

        store.release(mesh);
        refStore.release(refMesh);
    }

    public static void main(String[] args) {
        check(glfwInit(), "GLFW init");
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            long window = glfwCreateWindow(64, 32, "P0B entity depth probe", 0, 0);
            check(window != 0, "GL context");
            try {
                glfwMakeContextCurrent(window);
                GL.createCapabilities();
                System.out.println(glGetString(GL_RENDERER) + " / " + glGetString(GL_VERSION));
                try (var mask = new GeometryDepthMask()) {
                    verifyEdgeCases(mask);
                    for (int n : new int[] { 1, 32, 256, 1024 }) {
                        benchCase(mask, "duplicate", n, true, false);
                        benchCase(mask, "interleavedAB", n, false, true);
                        benchCase(mask, "unique", n, false, false);
                    }
                }
            } finally {
                glfwDestroyWindow(window);
            }
        } finally {
            glfwTerminate();
        }
    }
}
