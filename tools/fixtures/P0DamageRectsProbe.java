package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Offscreen GL probe for Task C (bounded 4-rect damage merging).
 * Compares actual cleared rect count, cleared area, replayed parts/sections,
 * GL_PRIMITIVES_GENERATED, actual GL draw calls, and pixel-exact depth
 * against a freshly invalidated full reference render.
 */
public final class P0DamageRectsProbe {
    private static final int W = 321;
    private static final int H = 137;
    private static final long FRAME_AREA = (long) W * H;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static int makePatch(int z) {
        int b = glCreateBuffers();
        glNamedBufferStorage(b, new float[]{3, 3, z, 13, 3, z, 13, 13, z, 3, 3, z, 13, 13, z, 3, 13, z}, 0);
        return b;
    }

    private static TerrainScene.DepthGeometry section(int i, int buf, int z, boolean unbounded) {
        return new TerrainScene.DepthGeometry(buf, 6, 16 * (i % 8), 16 * (i / 8), -16, 0, null,
                unbounded ? DepthBounds.UNBOUNDED : new DepthBounds(3, 3, z, 13, 13, z));
    }

    private static ShapeDepthDamage getDirtyRegion(GeometryDepthMask mask) throws ReflectiveOperationException {
        Field f = GeometryDepthMask.class.getDeclaredField("dirtyRegion");
        f.setAccessible(true);
        return (ShapeDepthDamage) f.get(mask);
    }

    private static int measurePrimitives(int[] outTex, Runnable render) {
        int q = glGenQueries();
        glBeginQuery(GL_PRIMITIVES_GENERATED, q);
        try {
            render.run();
        } finally {
            glEndQuery(GL_PRIMITIVES_GENERATED);
        }
        int prims = glGetQueryObjecti(q, GL_QUERY_RESULT);
        glDeleteQueries(q);
        return prims;
    }

    private static long rectSum(ShapeDepthDamage d) {
        long s = 0;
        for (int i = 0; i < d.count(); i++) s += d.get(i).area();
        return s;
    }

    private static void verifyStep(String label, GeometryDepthMask mask, GeometryDepthMask full,
            SceneCamera camera, List<TerrainScene.DepthGeometry> sections, boolean expansion,
            GeometryDepthMask.ShapeBatch models, int totalVisibleSections, int totalModels,
            float[] refBuf, float[] testBuf, boolean expectPartial, boolean expectStable,
            boolean expectSplit) throws ReflectiveOperationException {
        full.invalidateCache();
        int refTex = full.renderShapes(W, H, camera, sections, expansion, models);
        check(refTex != 0, label + " reference texture");
        glGetTextureImage(refTex, 0, GL_DEPTH_COMPONENT, GL_FLOAT, refBuf);

        long prevPartial = mask.partialShapeMasks();
        long prevSplit = mask.splitShapeMasks();
        long prevSkipParts = mask.skippedShapeParts();
        long prevSkipSec = mask.skippedMachineSections();
        long prevReuseSec = mask.reusedSectionMasks();
        long prevReuseShape = mask.reusedShapeMasks();
        long prevSavedSec = mask.savedSectionDraws();
        long prevSavedShape = mask.savedShapeDraws();

        int[] result = {0};
        int prims = measurePrimitives(result, () ->
                result[0] = mask.renderShapes(W, H, camera, sections, expansion, models));
        check(result[0] != 0, label + " test texture");
        glGetTextureImage(result[0], 0, GL_DEPTH_COMPONENT, GL_FLOAT, testBuf);
        int mismatch = Arrays.mismatch(refBuf, testBuf);
        check(mismatch == -1, label + " depth mismatch at " + mismatch);
        check(glGetError() == GL_NO_ERROR, label + " GL error");

        long partialDelta = mask.partialShapeMasks() - prevPartial;
        long splitDelta = mask.splitShapeMasks() - prevSplit;
        long skipPartsDelta = mask.skippedShapeParts() - prevSkipParts;
        long skipSecDelta = mask.skippedMachineSections() - prevSkipSec;
        long reuseDelta = (mask.reusedSectionMasks() - prevReuseSec) + (mask.reusedShapeMasks() - prevReuseShape);
        long savedSecDelta = mask.savedSectionDraws() - prevSavedSec;
        long savedShapeDelta = mask.savedShapeDraws() - prevSavedShape;

        ShapeDepthDamage dirty = getDirtyRegion(mask);
        int clearedRects;
        long clearedArea;
        long bboxArea;
        int replayedSec;
        int replayedParts;
        String mode;
        if (reuseDelta > 0) {
            mode = "REUSE";
            clearedRects = 0;
            clearedArea = 0;
            bboxArea = 0;
            replayedSec = 0;
            replayedParts = 0;
        } else if (partialDelta > 0) {
            mode = splitDelta > 0 ? "PARTIAL_SPLIT" : "PARTIAL_SINGLE";
            clearedRects = dirty.count();
            clearedArea = rectSum(dirty);
            bboxArea = dirty.bounds().area();
            replayedSec = totalVisibleSections - (int) skipSecDelta;
            replayedParts = totalModels - (int) skipPartsDelta;
        } else {
            mode = "FULL";
            clearedRects = 1;
            clearedArea = FRAME_AREA;
            bboxArea = FRAME_AREA;
            replayedSec = totalVisibleSections;
            replayedParts = totalModels;
        }

        int drawCalls = (replayedSec - (int) savedSecDelta) + (replayedParts - (int) savedShapeDelta);

        System.out.printf(
                "Forge=%-5s %-22s mode=%-14s prims=%2d clearedRects=%d clearedArea=%5d/%5d (bbox=%5d) replayedSec=%2d/%2d replayedParts=%d/%d draws=%2d mismatch=%d%n",
                expansion, label, mode, prims, clearedRects, clearedArea, FRAME_AREA, bboxArea,
                replayedSec, totalVisibleSections, replayedParts, totalModels, drawCalls, mismatch);

        if (expectStable) {
            check(reuseDelta > 0 && prims == 0 && clearedRects == 0, label + " expected zero-draw reuse");
        } else if (expectPartial) {
            check(partialDelta == 1, label + " expected partial repair, got mode=" + mode);
            check(clearedRects >= 1 && clearedRects <= ShapeDepthDamage.MAX_RECTS,
                    label + " rect count out of bounds: " + clearedRects);
            check(clearedArea <= FRAME_AREA / 4, label + " cleared area > 1/4 frame: " + clearedArea);
            check(clearedArea <= bboxArea, label + " cleared area > bbox area");
            if (expectSplit) check(splitDelta == 1 && clearedRects > 1, label + " expected split clears");
        } else {
            check(partialDelta == 0 && reuseDelta == 0, label + " expected full fallback, got mode=" + mode);
        }
    }

    private static Matrix4f cellPose(int id, float sx, float sy, float z) {
        return new Matrix4f()
                .translation(-0.875f + 0.25f * (id % 8), -0.75f + 0.5f * (id / 8), z)
                .scale(sx, sy, 1f);
    }

    private static void verifySixAndEightRegions(boolean expansion) throws ReflectiveOperationException {
        int original = makePatch(6);
        int part = glCreateBuffers();
        glNamedBufferStorage(part, new float[]{-1, -1, 0, 1, -1, 0, 0, 1, 0}, 0);
        int crossBuf = glCreateBuffers();
        // Horizontal static bar spanning across bottom row (x in [-0.95, 0.95], y in [-0.80, -0.70]).
        glNamedBufferStorage(crossBuf, new float[]{
                -0.95f, -0.80f, 0, 0.95f, -0.80f, 0, 0.95f, -0.70f, 0,
                -0.95f, -0.80f, 0, 0.95f, -0.70f, 0, -0.95f, -0.70f, 0
        }, 0);

        var sections = new ArrayList<TerrainScene.DepthGeometry>();
        for (int i = 0; i < 32; i++) sections.add(section(i, original, 6, i == 31));
        var camera = new SceneCamera();
        camera.update(new Matrix4f(), new Matrix4f().ortho(-64, 64, -32, 32, 1, 32), 64, 32, 0);
        var models = new GeometryDepthMask.ShapeBatch();
        var mesh = new Object();
        var crossMesh = new Object();
        var ref = new float[W * H];
        var test = new float[W * H];
        var barPose = new Matrix4f().translation(0, 0, -0.80f);
        var barBounds = new DepthBounds(-0.95f, -0.80f, 0, 0.95f, -0.70f, 0);
        var partBounds = new DepthBounds(-1, -1, 0, 1, 1, 0);

        // 1. Exact P0RectBaseline 6-region move (3 moving parts -> 6 disjoint footprints)
        try (var mask = new GeometryDepthMask(); var full = new GeometryDepthMask()) {
            int[][] cells = {{0, 7, 24}, {1, 6, 25}, {1, 6, 25}, {0, 7, 24}, {0, 7, 24}};
            String[] labels = {"6r-warm", "6r-move", "6r-stable", "6r-return", "6r-stable2"};
            for (int i = 0; i < cells.length; i++) {
                models.clear();
                for (int id : cells[i]) models.add(mesh, part, 3, cellPose(id, 0.04f, 0.09f, -0.95f), partBounds);
                verifyStep(labels[i], mask, full, camera, sections, expansion, models, 32, cells[i].length,
                        ref, test, i == 1 || i == 3, i == 2 || i == 4, i == 1 || i == 3);
            }
            // Camera move invalidation -> full fallback -> re-warm settled view -> zero-draw reuse
            var movedCam = new SceneCamera();
            movedCam.update(new Matrix4f(), new Matrix4f().ortho(-63, 65, -32, 32, 1, 32), 64, 32, 0);
            verifyStep("cam-move-fallback", mask, full, movedCam, sections, expansion, models, 32, 3,
                    ref, test, false, false, false);
            verifyStep("cam-moved-rewarm", mask, full, movedCam, sections, expansion, models, 32, 3,
                    ref, test, false, false, false);
            verifyStep("cam-moved-stable", mask, full, movedCam, sections, expansion, models, 32, 3,
                    ref, test, false, true, false);
        }

        // 2. Six-region move with cross-rect static occluder + 8-region move + oversized fallback
        try (var mask = new GeometryDepthMask(); var full = new GeometryDepthMask()) {
            // Static cross-rect bar sits behind moving parts (z = -0.80 vs -0.95) and in front of sections.
            int[][] cells8 = {{0, 7, 24, 31}, {1, 6, 25, 30}, {1, 6, 25, 30}, {0, 7, 24, 31}};
            String[] labels8 = {"8r-warm", "8r-move", "8r-stable", "8r-return"};
            for (int i = 0; i < cells8.length; i++) {
                models.clear();
                models.add(crossMesh, crossBuf, 6, barPose, barBounds);
                for (int id : cells8[i]) models.add(mesh, part, 3, cellPose(id, 0.03f, 0.07f, -0.95f), partBounds);
                verifyStep(labels8[i], mask, full, camera, sections, expansion, models, 32, cells8[i].length + 1,
                        ref, test, i == 1 || i == 3, i == 2, i == 1 || i == 3);
            }
            // Oversized moving parts (>1/4 frame) must still fall back to FULL.
            models.clear();
            models.add(crossMesh, crossBuf, 6, barPose, barBounds);
            models.add(mesh, part, 3, new Matrix4f().translation(-0.4f, 0f, -0.95f).scale(0.5f, 0.8f, 1f), partBounds);
            models.add(mesh, part, 3, new Matrix4f().translation(0.4f, 0f, -0.95f).scale(0.5f, 0.8f, 1f), partBounds);
            verifyStep("oversized-fallback", mask, full, camera, sections, expansion, models, 32, 3,
                    ref, test, false, false, false);
        }

        // 3. Classified path (WATER_GLASS) must keep color + depth on a single rect (allowSplit=false).
        try (var mask = new GeometryDepthMask(); var full = new GeometryDepthMask()) {
            var waterA = new ArrayList<TerrainScene.DepthGeometry>();
            var waterB = new ArrayList<TerrainScene.DepthGeometry>();
            for (int i = 0; i < 32; i++) {
                var base = section(i, original, 6, false);
                waterA.add(base);
                waterB.add(i == 0 ? section(i, makePatch(9), 9, false) : base);
            }
            int nearPatch = waterB.get(0).buffer();
            try {
                int cRef = full.renderPhysicalTranslucency(W, H, camera, waterB, List.of(), List.of(), 0, expansion);
                int cTest = mask.renderPhysicalTranslucency(W, H, camera, waterA, List.of(), List.of(), 0, expansion);
                check(cRef != 0 && cTest != 0, "classified textures");
                cTest = mask.renderPhysicalTranslucency(W, H, camera, waterB, List.of(), List.of(), 0, expansion);
                var refColor = new float[W * H * 2];
                var testColor = new float[W * H * 2];
                glGetTextureImage(cRef, 0, GL_RG, GL_FLOAT, refColor);
                glGetTextureImage(cTest, 0, GL_RG, GL_FLOAT, testColor);
                int colorMismatch = Arrays.mismatch(refColor, testColor);
                System.out.printf("Forge=%-5s classified-water       mismatch=%d%n", expansion, colorMismatch);
                check(colorMismatch == -1, "classified color/depth mismatch at " + colorMismatch);
                check(getDirtyRegion(mask).count() <= 1, "classified path must never split");
            } finally {
                glDeleteBuffers(nearPatch);
            }
        }

        glDeleteBuffers(original);
        glDeleteBuffers(part);
        glDeleteBuffers(crossBuf);
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        check(glfwInit(), "GLFW init");
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            long window = glfwCreateWindow(64, 32, "P0DamageRectsProbe", 0, 0);
            check(window != 0, "GL context");
            try {
                glfwMakeContextCurrent(window);
                GL.createCapabilities();
                System.out.println(glGetString(GL_RENDERER) + " / " + glGetString(GL_VERSION));
                verifySixAndEightRegions(false);
                verifySixAndEightRegions(true);
                System.out.println("PASS P0DamageRectsProbe");
            } finally {
                glfwDestroyWindow(window);
            }
        } finally {
            glfwTerminate();
        }
    }
}
