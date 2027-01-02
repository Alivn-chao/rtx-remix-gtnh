package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Targeted offscreen OpenGL 4.5 probe for Task A mixed-depth and buffer-reuse guards.
 * Uses real GeometryDepthMask and hardware GL_PRIMITIVES_GENERATED queries.
 */
public final class P0MixedGuardsProbe {
    private static final int WIDTH = 321;
    private static final int HEIGHT = 137;
    private static final boolean MIXED = Boolean.getBoolean("rtxremix.gtnh.mixedShapeDepthRepair");
    private static final boolean PARTIAL_OPTICS = Boolean.getBoolean("rtxremix.gtnh.partialOpticsDepth");

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static int makePatch(int z) {
        int b = glCreateBuffers();
        glNamedBufferStorage(b, new float[]{
                3, 3, z, 13, 3, z, 13, 13, z,
                3, 3, z, 13, 13, z, 3, 13, z
        }, 0);
        return b;
    }

    private static int makeShiftedPatch(int z) {
        int b = glCreateBuffers();
        glNamedBufferStorage(b, new float[]{
                1, 1, z, 15, 1, z, 15, 15, z,
                1, 1, z, 15, 15, z, 1, 15, z
        }, 0);
        return b;
    }

    private static TerrainScene.DepthGeometry section(int i, int buf, int first, TerrainScene.DepthStorage page, int z) {
        var bounds = i == 31 ? DepthBounds.UNBOUNDED : new DepthBounds(3, 3, z, 13, 13, z);
        return new TerrainScene.DepthGeometry(buf, 6, 16 * (i % 8), 16 * (i / 8), -16, first, page, bounds);
    }

    private static TerrainScene.DepthGeometry shiftedSection(int i, int buf, int z) {
        var bounds = i == 31 ? DepthBounds.UNBOUNDED : new DepthBounds(1, 1, z, 15, 15, z);
        return new TerrainScene.DepthGeometry(buf, 6, 16 * (i % 8), 16 * (i / 8), -16, 0, null, bounds);
    }

    private static int drawPrims(Runnable action, int[] texOut) {
        int q = glGenQueries();
        glBeginQuery(GL_PRIMITIVES_GENERATED, q);
        try {
            action.run();
        } finally {
            glEndQuery(GL_PRIMITIVES_GENERATED);
        }
        int prims = glGetQueryObjecti(q, GL_QUERY_RESULT);
        glDeleteQueries(q);
        check(texOut[0] != 0, "mask texture handle is 0");
        return prims;
    }

    private static void verifySameDepth(int refTex, int testTex, float[] expected, float[] actual, String label) {
        glGetTextureImage(refTex, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
        glGetTextureImage(testTex, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
        int mismatch = Arrays.mismatch(expected, actual);
        check(mismatch == -1, label + " depth mismatch at pixel " + mismatch);
    }

    private static void verifySameColorRg32f(int refTex, int testTex, float[] expected, float[] actual, String label) {
        glGetTextureImage(refTex, 0, GL_RG, GL_FLOAT, expected);
        glGetTextureImage(testTex, 0, GL_RG, GL_FLOAT, actual);
        int mismatch = Arrays.mismatch(expected, actual);
        check(mismatch == -1, label + " RG32F mismatch at element " + mismatch);
    }

    private static void runSuite(boolean forgeExpansion) {
        int orig = makePatch(6);
        int far = makePatch(3);
        int altDataSameNameSim = makeShiftedPatch(9);
        int pagedBuf = glCreateBuffers();
        float[] z6 = {3, 3, 6, 13, 3, 6, 13, 13, 6, 3, 3, 6, 13, 13, 6, 3, 13, 6};
        float[] z9 = {3, 3, 9, 13, 3, 9, 13, 13, 9, 3, 3, 9, 13, 13, 9, 3, 13, 9};
        float[] pagedData = new float[z6.length + z9.length];
        System.arraycopy(z6, 0, pagedData, 0, z6.length);
        System.arraycopy(z9, 0, pagedData, z6.length, z9.length);
        glNamedBufferStorage(pagedBuf, pagedData, 0);

        int part = glCreateBuffers();
        glNamedBufferStorage(part, new float[]{-1, -1, 0, 1, -1, 0, 0, 1, 0}, 0);
        var unit = new DepthBounds(-1, -1, 0, 1, 1, 0);
        var camera = new SceneCamera();
        camera.update(new Matrix4f(), new Matrix4f().ortho(-64, 64, -32, 32, 1, 32), 64, 32, 0);

        TerrainScene.DepthStorage pageA = (f, c) -> {};
        TerrainScene.DepthStorage pageB = (f, c) -> {};
        float[] refDepth = new float[WIDTH * HEIGHT];
        float[] outDepth = new float[WIDTH * HEIGHT];
        float[] refRg = new float[WIDTH * HEIGHT * 2];
        float[] outRg = new float[WIDTH * HEIGHT * 2];
        int[] refTex = new int[1], outTex = new int[1];

        try (var mask = new GeometryDepthMask(); var ref = new GeometryDepthMask()) {
            // 1. Cross-page & paged-to-standalone recycled GL buffer name fallback (single-source section change)
            var sections = new ArrayList<TerrainScene.DepthGeometry>();
            for (int i = 0; i < 32; i++) sections.add(section(i, pagedBuf, 0, pageA, 6));
            var models = new GeometryDepthMask.ShapeBatch();
            var mesh = new Object();
            var pose0 = new Matrix4f().translation(-0.875f, -0.75f, -0.8f).scale(0.055f, 0.12f, 1f);
            models.add(mesh, part, 3, pose0, unit);
            check(drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex) == 65,
                    "warm paged");

            // Same live pageA sub-range replacement: MUST repair partially (4 prims: sec 22 + unbounded 31)
            sections.set(22, section(22, pagedBuf, 6, pageA, 9));
            ref.invalidateCache();
            refTex[0] = ref.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models);
            int samePagePrims = drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex);
            check(samePagePrims == 4, "same live pageA sub-range expected 4 prims, got " + samePagePrims);
            verifySameDepth(refTex[0], outTex[0], refDepth, outDepth, "same-page-replace");

            // Different pageB sharing same GL buffer name: MUST fall back to full 65 prims!
            sections.set(22, section(22, pagedBuf, 0, pageB, 6));
            ref.invalidateCache();
            refTex[0] = ref.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models);
            int crossPagePrims = drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex);
            check(crossPagePrims == 65, "cross-page same GL buffer name expected 65 prims, got " + crossPagePrims);
            verifySameDepth(refTex[0], outTex[0], refDepth, outDepth, "cross-page-guard");

            // Paged replaced by standalone sharing same GL buffer name: MUST fall back to full 65 prims!
            sections.set(22, new TerrainScene.DepthGeometry(pagedBuf, 6, 16 * 6, 16 * 2, -16, 0, null,
                    new DepthBounds(3, 3, 6, 13, 13, 6)));
            ref.invalidateCache();
            refTex[0] = ref.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models);
            int pagedToStandalonePrims = drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex);
            check(pagedToStandalonePrims == 65, "paged-to-standalone same GL buffer name expected 65 prims, got " + pagedToStandalonePrims);
            verifySameDepth(refTex[0], outTex[0], refDepth, outDepth, "paged-to-standalone-guard");

            // 2. Hard invalidation + >16 changes cap + recovery
            mask.invalidateCache();
            sections.clear();
            for (int i = 0; i < 32; i++) sections.add(section(i, orig, 0, null, 6));
            check(drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex) == 65,
                    "post-invalidate warm");
            for (int i = 0; i < 17; i++) sections.set(i, section(i, far, 0, null, 3));
            ref.invalidateCache();
            refTex[0] = ref.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models);
            int tooManyPrims = drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex);
            check(tooManyPrims == 65, ">16 section changes expected 65 prims, got " + tooManyPrims);
            verifySameDepth(refTex[0], outTex[0], refDepth, outDepth, "change-cap-fallback");
            // Recover on next single-section change (accurate [1..15] bounds for shifted patch)
            sections.set(22, shiftedSection(22, altDataSameNameSim, 9));
            ref.invalidateCache();
            refTex[0] = ref.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models);
            int recoverPrims = drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex);
            check(recoverPrims == 4, "recovery after >16 fallback expected 4 prims, got " + recoverPrims);
            verifySameDepth(refTex[0], outTex[0], refDepth, outDepth, "recovery-after-cap");

            // 3. Cross-slot model GL buffer recycle + bounds change to UNBOUNDED
            mask.invalidateCache();
            models.clear();
            models.add(mesh, part, 3, pose0, unit);
            var pose1 = new Matrix4f().translation(-0.5f, -0.75f, -0.8f).scale(0.055f, 0.12f, 1f);
            models.add(new Object(), far, 6, pose1, unit);
            int twoWarm = drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex);
            check(twoWarm == 67, "two-model warm expected 67 prims, got " + twoWarm);
            models.clear();
            models.add(new Object(), far, 6, pose0, unit); // recycled buffer name far moved across slot 1 -> slot 0
            models.add(new Object(), orig, 6, pose1, unit);
            ref.invalidateCache();
            refTex[0] = ref.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models);
            int crossSlotPrims = drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex);
            check(crossSlotPrims == 68, "cross-slot recycled model buffer expected 68 prims, got " + crossSlotPrims);
            verifySameDepth(refTex[0], outTex[0], refDepth, outDepth, "cross-slot-model-guard");

            // Model bounds change to UNBOUNDED forces full redraw
            mask.invalidateCache();
            var modelA = new Object();
            models.clear();
            models.add(modelA, part, 3, pose0, unit);
            check(drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex) == 65,
                    "bounds-warm");
            models.clear();
            models.add(modelA, part, 3, pose0, DepthBounds.UNBOUNDED);
            ref.invalidateCache();
            refTex[0] = ref.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models);
            int unboundedModelPrims = drawPrims(() -> outTex[0] = mask.renderShapes(WIDTH, HEIGHT, camera, sections, forgeExpansion, models), outTex);
            check(unboundedModelPrims == 65, "model bounds->UNBOUNDED expected 65 prims, got " + unboundedModelPrims);
            verifySameDepth(refTex[0], outTex[0], refDepth, outDepth, "model-unbounded-bounds");

            // 4. Classified optics mask (WATER_GLASS): cross-layer standalone GL buffer recycle (water -> glass)
            mask.invalidateCache();
            var water = new ArrayList<TerrainScene.DepthGeometry>();
            var glass = new ArrayList<TerrainScene.DepthGeometry>();
            for (int i = 0; i < 32; i++) water.add(section(i, orig, 0, null, 6));
            glass.add(section(0, far, 0, null, 3));
            // Use fake previewDepth=1 only to keep water+glass (activeClearGlass stays empty since clearGlass is empty)
            int warmOptics = drawPrims(() -> outTex[0] = mask.renderPhysicalTranslucency(
                    WIDTH, HEIGHT, camera, water, glass, List.of(), 0, forgeExpansion), outTex);
            check(warmOptics == 66, "optics warm expected 66 prims, got " + warmOptics);
            // Replace water[22] with a new buffer and recycle orig into glass[0]
            water.set(22, shiftedSection(22, altDataSameNameSim, 9));
            glass.set(0, section(0, orig, 0, null, 6));
            ref.invalidateCache();
            refTex[0] = ref.renderPhysicalTranslucency(WIDTH, HEIGHT, camera, water, glass, List.of(), 0, forgeExpansion);
            int opticsCrossPrims = drawPrims(() -> outTex[0] = mask.renderPhysicalTranslucency(
                    WIDTH, HEIGHT, camera, water, glass, List.of(), 0, forgeExpansion), outTex);
            check(opticsCrossPrims == 66, "optics cross-layer recycle expected 66 prims, got " + opticsCrossPrims);
            verifySameColorRg32f(refTex[0], outTex[0], refRg, outRg, "optics-cross-layer-guard");

            check(glGetError() == GL_NO_ERROR, "unexpected GL error");
            System.out.printf("PASS P0MixedGuardsProbe forge=%s mixed=%s partialOptics=%s samePage=%d crossPage=%d pagedToStandalone=%d cap=%d recover=%d crossSlot=%d opticsCross=%d%n",
                    forgeExpansion, MIXED, PARTIAL_OPTICS, samePagePrims, crossPagePrims, pagedToStandalonePrims,
                    tooManyPrims, recoverPrims, crossSlotPrims, opticsCrossPrims);
        } finally {
            for (int b : new int[]{orig, far, altDataSameNameSim, pagedBuf, part}) glDeleteBuffers(b);
        }
    }

    public static void main(String[] args) {
        check(glfwInit(), "GLFW init");
        try {
            for (int profile : new int[]{GLFW_OPENGL_CORE_PROFILE, GLFW_OPENGL_COMPAT_PROFILE}) {
                glfwDefaultWindowHints();
                glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
                glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
                glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
                glfwWindowHint(GLFW_OPENGL_PROFILE, profile);
                long win = glfwCreateWindow(64, 32, "P0MixedGuardsProbe", 0, 0);
                check(win != 0, "GL context");
                try {
                    glfwMakeContextCurrent(win);
                    GL.createCapabilities();
                    System.out.println(glGetString(GL_RENDERER) + " / " + glGetString(GL_VERSION) + " profile=" + profile);
                    runSuite(false);
                    runSuite(true);
                } finally {
                    glfwDestroyWindow(win);
                }
            }
        } finally {
            glfwTerminate();
        }
    }
}
