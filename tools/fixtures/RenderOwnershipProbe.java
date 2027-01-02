package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;

import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.system.MemoryStack.stackPush;

/** Runs the release JAR's real compositor in a hidden OpenGL 4.5 context. */
final class RenderOwnershipProbe {
    private static final TerrainComposite.RasterAccess LIVE = TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH;
    private static final int WIDTH = 21;
    private static final float OPAQUE = 0.90f;
    private static final float WATER = 0.70f;
    private static final float GLASS = 0.60f;
    private static final float CLEAR = 0.50f;
    private static final int SHORE = 0xff7627;
    private static final int HOST_BACKGROUND = 0xf4f4f4;
    private static final int HOST_BLEND = 0xe83692;
    private static final int HOST_OVERLAY = 0xffee0c;
    private static final boolean REUSE_SHAPES = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.reuseShapeDepthMasks", "true"));
    private static final boolean BORROW_DEPTH = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.borrowHostDepth", "true"));
    private static final int RTX = 0x17dc64;
    private static final int RTX_SHADOW = 0x14171a;
    private static final String[] CASES = {"unmatched opaque shore", "water over glass at shore", "water over glass",
            "stained glass over water", "clear glass over water", "foreground fallback", "background fallback",
            "uncovered host transparency", "shadowed machine", "late overlay over clear glass", "foreground RTX hit",
            "color-only entity before late checkpoint", "unchanged covered opaque terrain",
            "ic2 clear glass opaque frame", "ic2 clear glass transparent pane", "ic2 clear glass host cutout fallback",
            "ic2 early color-only overlay", "bartworks early color-only overlay",
            "stained glass TIR sky reflection over opaque", "water sky reflection over opaque",
            "untraced physical glass warmup"};

    public static void main(String[] args) throws ReflectiveOperationException {
        var chestTexture = Class.forName("com.nvidia.rtxremix.gtnh.client.ChestScene$ChestTexture", false,
                RenderOwnershipProbe.class.getClassLoader());
        require(chestTexture.isAnnotationPresent(Lwjgl3Aware.class), "chest texture cleanup must use LWJGL 3");
        var stoneTexture = Class.forName("com.nvidia.rtxremix.gtnh.terrain.StoneSpriteTexture", false,
                RenderOwnershipProbe.class.getClassLoader());
        require(stoneTexture.isAnnotationPresent(Lwjgl3Aware.class), "stone sprite upload must use LWJGL 3");
        var waterHost = Class.forName("com.nvidia.rtxremix.gtnh.client.DistantScene$TerrainWaterHost", false,
                RenderOwnershipProbe.class.getClassLoader());
        require(waterHost.isAnnotationPresent(Lwjgl3Aware.class), "DH water allocator must use LWJGL 3");
        require(glfwInit(), "GLFW initialization");
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            long window = glfwCreateWindow(WIDTH, 1, "RTX color ownership", 0, 0);
            require(window != 0, "hidden OpenGL window");
            try {
                glfwMakeContextCurrent(window);
                GL.createCapabilities();
                System.out.println(glGetString(GL_RENDERER) + " / " + glGetString(GL_VERSION));
                if (args.length == 1 && "--time-opaque".equals(args[0])) {
                    timeOpaqueRegions();
                    return;
                }
                verifyDistantShaders();
                var failures = new ArrayList<String>();
                verify(false, false, false, failures);
                verify(true, false, false, failures);
                verify(false, true, false, failures);
                verify(true, true, false, failures);
                verify(false, false, true, failures);
                verify(true, false, true, failures);
                verify(false, true, true, failures);
                verify(true, true, true, failures);
                verify(true, true, false, true, failures);
                verify(true, true, true, true, failures);
                verifyDepthOnlyAdversarialCases(false, false, failures);
                verifyDepthOnlyAdversarialCases(true, false, failures);
                verifyDepthOnlyAdversarialCases(false, true, failures);
                verifyDepthOnlyAdversarialCases(true, true, failures);
                verifyReducedPhysicalEdges(false, false);
                verifyReducedPhysicalEdges(true, false);
                verifyReducedPhysicalEdges(true, true);
                verifyGrazingWater(40, 20, false);
                verifyGrazingWater(41, 24, true);
                verifyGrazingWater(41, 24, true, true);
                for (boolean glass : new boolean[]{false, true}) {
                    verifyPassDepth(GL_DEPTH_COMPONENT24, glass);
                    verifyPassDepth(GL_DEPTH_COMPONENT32F, glass);
                    if (!glass) {
                        verifyWaterAndClearGlass(GL_DEPTH_COMPONENT24);
                        verifyWaterAndClearGlass(GL_DEPTH_COMPONENT32F);
                    }
                }
                verifyGrazingWater(40, 40, false);
                verifyCutoutFrameOverOptics(true);
                verifyCutoutFrameOverOptics(false);
                verifyTerrainColorOwnership();
                verifyRemixDepthHandoff();
                verifyHandOwnership();
                verifyHandDepthRegions();
                verifyDirectFrameOutput();
                verifyDirectFrameModelsAndOptics();
                verifyOpaqueRegions();
                verifyMixedOpticsRegions();
                verifyHostOnlyForeground();
                verifyDirectRegionsAfterResize();
                verifyHostColorTiles();
                verifyLocalHostSignFallback();
                verifyEarlyPass0Fallback();
                verifySharedOpaqueDepth(GL_DEPTH_COMPONENT24);
                verifySharedOpaqueDepth(GL_DEPTH_COMPONENT32F);
                verifyTranslucentMaskReuse();
                verifyDistantWaterMaskReuse();
                verifySectionMaskReuse();
                verifyMovingShapeDepth(false);
                verifyMovingShapeDepth(true);
                verifyMovingShapeOverSections(false);
                verifyMovingShapeOverSections(true);
                verifyMixedSectionAndModelDepthRepair(false);
                verifyMixedSectionAndModelDepthRepair(true);
                verifyPendingBoundsReuse();
                verifyShapeMaskReuse();
                verifyBatchedShapeDepth();
                verifyReconstructedEdge();
                verifyPartialTerrainColorOwnership();
                verifyClearGlassWithPendingTerrain();
                verifyClearCenterPass1GlassOverGlass(false, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                verifyClearCenterPass1GlassOverGlass(true, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                verifyClearCenterPass1GlassOverGlass(true, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
                verifyReusedRg32fClearGlassLivePreviewDepth();
                verifyDarkNightWaterAlphaDelta();
                verifyEntityOwnershipShading();
                verifyWeatherRefraction();
                verifyUnresolvedSectionBounds();
                verifyChestDepthRelease(chestTexture);
                require(failures.isEmpty(), String.join(System.lineSeparator(), failures));
            } finally {
                glfwDestroyWindow(window);
            }
            verifyCompatibilityProfileAlphaTestIsolation();
        } finally {
            glfwTerminate();
        }
    }

    private static void verifyCompatibilityProfileAlphaTestIsolation() {
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_COMPAT_PROFILE);
        long compatWindow = glfwCreateWindow(64, 32, "RTX compat alpha-test isolation", 0, 0);
        require(compatWindow != 0, "hidden compatibility OpenGL window");
        try {
            glfwMakeContextCurrent(compatWindow);
            GL.createCapabilities();
            verifyBatchedShapeDepth();
            verifyTranslucentMaskReuse();
            verifyDistantWaterMaskReuse();
            verifySectionMaskReuse();
            verifyMovingShapeDepth(false);
            verifyMovingShapeDepth(true);
            verifyMovingShapeOverSections(false);
            verifyMovingShapeOverSections(true);
            verifyMixedSectionAndModelDepthRepair(false);
            verifyMixedSectionAndModelDepthRepair(true);
            verifyPendingBoundsReuse();
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
            glEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            glColorMask(false, true, false, true);
            glDisablei(GL_BLEND, 1);
            glColorMaski(1, true, false, true, false);
            var camera = new SceneCamera();
            camera.update(new Matrix4f(), new Matrix4f().ortho(-16, 16, -8, 8, 1, 64), 0, 0, 0);
            int waterBuffer = glCreateBuffers();
            int glassBuffer = glCreateBuffers();
            try (var stack = stackPush(); var mask = new GeometryDepthMask()) {
                glNamedBufferStorage(waterBuffer, stack.floats(
                        -12f, -4f, -20f, 0f, -4f, -20f, 0f, 4f, -20f,
                        -12f, -4f, -20f, 0f, 4f, -20f, -12f, 4f, -20f), 0);
                glNamedBufferStorage(glassBuffer, stack.floats(
                        2f, -4f, -12f, 12f, -4f, -12f, 12f, 4f, -12f,
                        2f, -4f, -12f, 12f, 4f, -12f, 2f, 4f, -12f), 0);
                var water = List.of(new TerrainScene.DepthGeometry(waterBuffer, 6, 0, 0, 0));
                var glass = List.of(new TerrainScene.DepthGeometry(glassBuffer, 6, 0, 0, 0));
                int physical = mask.renderPhysicalTranslucency(64, 32, camera, water, glass, List.of(), 0, true);
                var wSample = stack.mallocFloat(4);
                var gSample = stack.mallocFloat(4);
                glGetTextureSubImage(physical, 0, 20, 16, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, wSample);
                glGetTextureSubImage(physical, 0, 46, 16, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, gSample);
                require(wSample.get(0) > 0f && wSample.get(0) < 1f && wSample.get(1) < 0.5f && wSample.get(3) == 1f,
                        "water mask writes all RGBA channels when GL_ALPHA_TEST, GL_BLEND, and color mask are active");
                require(gSample.get(0) > 0f && gSample.get(0) < 1f && gSample.get(1) > 0.5f && gSample.get(1) < 1.5f
                        && gSample.get(3) == 1f,
                        "stained glass mask writes all RGBA channels when GL_ALPHA_TEST, GL_BLEND, and color mask are active");
                require(GL11.glIsEnabled(GL11.GL_ALPHA_TEST), "GL_ALPHA_TEST state is restored after mask draw");
                require(glIsEnabled(GL_BLEND), "GL_BLEND state is restored after mask draw");
                var restoredMask = stack.malloc(4);
                glGetBooleanv(GL_COLOR_WRITEMASK, restoredMask);
                require(restoredMask.get(0) == 0 && restoredMask.get(1) != 0
                        && restoredMask.get(2) == 0 && restoredMask.get(3) != 0,
                        "draw buffer zero's color mask is restored after mask draw");
                glGetBooleani_v(GL_COLOR_WRITEMASK, 1, restoredMask);
                require(restoredMask.get(0) != 0 && restoredMask.get(1) == 0
                        && restoredMask.get(2) != 0 && restoredMask.get(3) == 0,
                        "mask generation keeps the other draw buffer's color mask");
                require(!glIsEnabledi(GL_BLEND, 1), "mask generation keeps the other draw buffer's blend state");

                int fbDepth = mask.renderTranslucentFallback(64, 32, camera, water, List.of(), true);
                var fbSample = stack.mallocFloat(1);
                glGetTextureSubImage(fbDepth, 0, 20, 16, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, fbSample);
                require(fbSample.get(0) > 0f && fbSample.get(0) < 1f,
                        "fallback mask writes depth when GL_ALPHA_TEST is enabled");
                require(GL11.glIsEnabled(GL11.GL_ALPHA_TEST), "GL_ALPHA_TEST state is restored after fallback draw");
                require(glIsEnabled(GL_BLEND), "GL_BLEND state is restored after fallback draw");
                glColorMask(true, true, true, true);
                glDisable(GL_BLEND);
                require(glGetError() == GL_NO_ERROR, "compatibility-profile mask OpenGL error");
                System.out.println("PASS compatibility-profile alpha test and per-draw-buffer state isolation");
            } finally {
                glDeleteBuffers(waterBuffer);
                glDeleteBuffers(glassBuffer);
            }
        } finally {
            glfwDestroyWindow(compatWindow);
        }
    }

    private static void verifyChestDepthRelease(Class<?> chestTexture) throws ReflectiveOperationException {
        var textureConstructor = chestTexture.getDeclaredConstructors()[0];
        textureConstructor.setAccessible(true);
        var texture = textureConstructor.newInstance(null, 0L, 0L, null);
        var chestMesh = Class.forName("com.nvidia.rtxremix.gtnh.client.ChestScene$ChestMesh");
        var meshConstructor = chestMesh.getDeclaredConstructors()[0];
        meshConstructor.setAccessible(true);
        var meshesField = chestTexture.getDeclaredField("meshes");
        meshesField.setAccessible(true);
        @SuppressWarnings("unchecked")
        var meshes = (Map<Object, Object>) meshesField.get(texture);
        var release = chestTexture.getDeclaredMethod("release");
        release.setAccessible(true);
        for (int cycle = 0; cycle < 2; cycle++) {
            int depth = glCreateBuffers();
            try {
                require(glIsBuffer(depth), "chest depth buffer allocated");
                meshes.put(null, meshConstructor.newInstance(null, depth, 0, DepthBounds.UNBOUNDED));
                release.invoke(texture);
                require(meshes.isEmpty() && !glIsBuffer(depth), "chest close releases its depth buffer");
            } finally {
                glDeleteBuffers(depth);
            }
        }
        require(glGetError() == GL_NO_ERROR, "chest cleanup OpenGL error");
        System.out.println("PASS chest depth buffer release repeated without a stale handle");
    }

    private static void verifyPendingBoundsReuse() {
        int width = 269, height = 139;
        var view = new Matrix4f();
        var projection = new Matrix4f().ortho(-134, 135, -69, 70, 1, 128);
        var camera = new SceneCamera();
        camera.update(view, projection, 0, 0, 0);
        var pending = new ArrayList<TerrainSection.Build>();
        for (int i = 0; i < 128; i++) {
            pending.add(new TerrainSection.Build((i % 16 - 8) * 16, (i / 16 - 4) * 16, -48, new Object(), i));
        }
        var expected = new float[width * height];
        var actual = new float[expected.length];
        int buffer = glCreateBuffers();
        glNamedBufferStorage(buffer, new float[]{1, 1, 0, 13, 1, 0, 1, 13, 0}, 0);
        var meshes = new ArrayList<TerrainScene.DepthGeometry>();
        try (var mask = new GeometryDepthMask()) {
            java.util.function.IntSupplier draw =
                    () -> mask.renderTranslucentFallback(width, height, camera, meshes, pending, false);
            int first = countPrimitives(draw, 128 * 12, "initial pending bounds");
            glGetTextureImage(first, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
            for (int i = 0; i < 30; i++) {
                // Owner changes without geometry changes still describe the same padded box.
                var old = pending.get(i);
                pending.set(i, new TerrainSection.Build(old.x(), old.y(), old.z(), new Object(), -i));
                int next = countPrimitives(draw, 0, "unchanged pending bounds");
                glGetTextureImage(next, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
                require(Arrays.equals(expected, actual), "pending bounds depth unchanged");
            }
            pending.add(3, new TerrainSection.Build(4000, 0, -48, new Object(), 0));
            countPrimitives(draw, 0, "added hidden pending box");
            pending.set(3, new TerrainSection.Build(-4000, 0, -48, new Object(), 1));
            meshes.add(new TerrainScene.DepthGeometry(buffer, 3, 5000, 0, -16));
            int unchanged = countPrimitives(draw, 0, "pending and fallback changes outside frustum");
            glGetTextureImage(unchanged, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(Arrays.equals(expected, actual), "offscreen edits preserve visible pending depth");
            pending.remove(3);
            meshes.clear();
            int center = 8 + 4 * 16;
            pending.set(center, new TerrainSection.Build(0, 0, -32, new Object(), 1));
            int replaced = countPrimitives(draw, 128 * 12, "moved pending box in reused list");
            glGetTextureImage(replaced, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            int probe = 76 * width + 141;
            require(actual[probe] < expected[probe], "changed box comes forward");
            pending.remove(center);
            int removed = countPrimitives(draw, 127 * 12, "one pending box resolved");
            glGetTextureImage(removed, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(actual[probe] == 1f, "resolved box leaves no stale depth");
            meshes.add(new TerrainScene.DepthGeometry(buffer, 3, 0, 0, -32));
            countPrimitives(draw, 127 * 12 + 1, "fallback mesh added");
            countPrimitives(draw, 0, "stable fallback mesh and pending bounds");
            meshes.set(0, new TerrainScene.DepthGeometry(buffer, 3, 0, 0, -32));
            countPrimitives(draw, 127 * 12 + 1, "new fallback geometry with a recycled name");
            camera.update(view, projection, 1, 0, 0);
            countPrimitives(draw, 127 * 12 + 1, "camera moved over pending geometry");
            mask.invalidateCache();
            countPrimitives(draw, 127 * 12 + 1, "reload pending geometry");
            pending.clear();
            countPrimitives(draw, 1, "no pending geometry");
            countPrimitives(draw, 0, "stable mesh after pending clears");
            require(mask.reusedTranslucentMasks() == 34, "pending fallback mask hits");
            require(glGetError() == GL_NO_ERROR, "pending bounds GL state");
        } finally {
            glDeleteBuffers(buffer);
        }
        System.out.println("PASS pending box cache, changed, resolved, mesh replacement, motion and reset");
    }

    private static void verifyUnresolvedSectionBounds() {
        var camera = new SceneCamera();
        camera.update(new Matrix4f(), new Matrix4f().ortho(-64, 64, -32, 32, 1, 128), 0, 0, 0);
        var section = new TerrainSection.Build(0, 0, -32, new Object(), 1);
        require(!GeometryDepthMask.nearSectionBounds(camera, section), "remote section is safe to mask");
        require(GeometryDepthMask.nearSectionBounds(camera, new TerrainSection.Build(-16, -16, -16, new Object(), 1)),
                "unresolved geometry around the camera forces host fallback");
        try (var stack = stackPush(); var mask = new GeometryDepthMask()) {
            int depth = mask.renderTranslucentFallback(64, 32, camera, List.of(), List.of(section), true);
            var inside = stack.mallocFloat(1);
            var outside = stack.mallocFloat(1);
            glGetTextureSubImage(depth, 0, 36, 20, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, inside);
            glGetTextureSubImage(depth, 0, 20, 20, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, outside);
            require(Math.abs(inside.get(0) - 13f / 127f) < 0.0001f, "mask records the unresolved section's front depth");
            require(outside.get(0) == 1f, "unrelated water pixels are available for RTX");
            require(glGetError() == GL_NO_ERROR, "section bounds OpenGL error");
            System.out.println("PASS unresolved section masks its projection without blocking adjacent pixels");
        }
    }

    private static void verifyDistantShaders() {
        var root = "/assets/distanthorizons/shaders/terrain/gl/";
        try (var vertex = RenderOwnershipProbe.class.getResourceAsStream(root + "vert.vert");
                var fragment = RenderOwnershipProbe.class.getResourceAsStream(root + "frag.frag")) {
            if (vertex == null && fragment == null) return;
            require(vertex != null && fragment != null, "incomplete DH terrain shader pair");
            var lighting = new DistantLighting();
            int program = glCreateProgram();
            try {
                for (var input : List.of(vertex, fragment)) {
                    int shader = glCreateShader(input == vertex ? GL_VERTEX_SHADER : GL_FRAGMENT_SHADER);
                    try {
                        glShaderSource(shader, lighting.patch(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
                        glCompileShader(shader);
                        require(glGetShaderi(shader, GL_COMPILE_STATUS) == GL_TRUE, glGetShaderInfoLog(shader));
                        glAttachShader(program, shader);
                    } finally {
                        glDeleteShader(shader);
                    }
                }
                glLinkProgram(program);
                require(glGetProgrami(program, GL_LINK_STATUS) == GL_TRUE, glGetProgramInfoLog(program));
                for (String name : List.of("remixSun", "remixSky", "remixWaves", "remixRange",
                        "remixDome", "remixHasDome", "uLightMap", "uBlockAtlas")) {
                    require(glGetUniformLocation(program, name) >= 0, "missing DH uniform " + name);
                }
                System.out.println("PASS Distant Horizons terrain shader pair with material and sky lighting");
            } finally {
                glDeleteProgram(program);
            }
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private static void verify(boolean writesDepth, boolean requireTerrainCoverage, boolean depthOnly, List<String> failures) {
        verify(writesDepth, requireTerrainCoverage, depthOnly, false, failures);
    }

    private static void verify(boolean writesDepth, boolean requireTerrainCoverage, boolean depthOnly,
            boolean distant, List<String> failures) {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RGBA32F);
        int fallback = texture(GL_R32F);
        int machines = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            float[] before = {0.40f, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE,
                    OPAQUE, OPAQUE, CLEAR, OPAQUE, CLEAR, CLEAR, OPAQUE, OPAQUE, OPAQUE, OPAQUE};
            depths(hostDepth, before);
            int[] opaqueColor = new int[WIDTH];
            Arrays.fill(opaqueColor, HOST_BACKGROUND);
            if (!depthOnly) {
                opaqueColor[0] = SHORE;
                opaqueColor[15] = HOST_OVERLAY;
            }
            colors(hostColor, opaqueColor);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "host framebuffer");
            if (distant) {
                // Initial allocation / resize invalidates all checkpoints. Exercise the next stable frame.
                composite.captureTerrainPreview(target, depthOnly);
                composite.discardTerrainPreview();
                composite.markDistantTerrain(target);
                composite.distantFade(112f, 142f);
            }
            composite.captureTerrainPreview(target, depthOnly);
            // The main host layer wrote no color in depth-only mode. These colors
            // belong to separate host draws and arrive after the terrain checkpoint.
            opaqueColor[0] = SHORE;
            opaqueColor[15] = HOST_OVERLAY;
            opaqueColor[11] = HOST_OVERLAY;
            opaqueColor[16] = HOST_OVERLAY;
            opaqueColor[17] = HOST_OVERLAY;
            colors(hostColor, opaqueColor);
            require(composite.checkpointLateRaster(target), "late raster checkpoint");
            require(composite.canCaptureLateRaster(target), "translucent capture target");
            glEnable(GL_STENCIL_TEST);
            glEnable(GL_DEPTH_TEST);
            glDepthMask(true);
            glStencilFunc(GL_ALWAYS, 0, -1);
            require(composite.canCaptureDeferredRaster(target), "an unrestrictive stencil allows the host snapshot");
            require(composite.supportsPrimaryTerrain(target), "an unrestrictive stencil allows primary terrain");
            glStencilFuncSeparate(GL_BACK, GL_EQUAL, 0, -1);
            require(!composite.canCaptureDeferredRaster(target), "a stencil that clips back faces still uses host fallback");
            require(!composite.supportsPrimaryTerrain(target), "a stencil that clips back faces blocks primary terrain");
            glStencilFunc(GL_ALWAYS, 0, -1);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_STENCIL_TEST);
            composite.captureDeferredTranslucency(target, false, false);

            float[] after = writesDepth
                    ? new float[] {0.40f, WATER, WATER, GLASS, WATER, 0.55f, WATER, 0.75f, OPAQUE, WATER, GLASS, OPAQUE,
                            OPAQUE, CLEAR, OPAQUE, CLEAR, CLEAR, GLASS, GLASS, WATER, GLASS}
                    : before;
            depths(hostDepth, after);
            int[] mixedHost = {SHORE, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    HOST_BLEND, HOST_BACKGROUND, HOST_BLEND, HOST_BLEND, HOST_OVERLAY, HOST_BACKGROUND,
                    HOST_BACKGROUND, HOST_BACKGROUND, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    HOST_BLEND, HOST_BLEND, HOST_BLEND};
            if (writesDepth) mixedHost[3] = HOST_BACKGROUND; // Clear connected-glass texel still wrote depth.
            colors(hostColor, mixedHost);
            composite.captureDeferredTranslucency(target, true, false);
            mixedHost[9] = HOST_OVERLAY;
            colors(hostColor, mixedHost);

            colors(rtxColor, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX_SHADOW, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX,
                    RTX, RTX, RTX);
            depths(rtxDepth, 1, 0.84f, 0.84f, 0.84f, 0.84f, 0.84f, 0.84f, 0.84f, OPAQUE, 0.84f, 0.30f, OPAQUE, OPAQUE,
                    CLEAR, OPAQUE, OPAQUE, CLEAR, 0.84f, 1.0f, 1.0f, 0.0f);
            depths(fallback, 1, 1, 1, 1, 1, 0.55f, 0.80f, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
            depths(machines, 1, 1, 1, 1, 1, 1, 1, 1, OPAQUE, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, stack.floats(
                    1, 0, 1, 1, WATER, 0, 1, 1, WATER, 0, 1, 1, GLASS, 1, 1, 1, CLEAR, 2, OPAQUE, 1,
                    WATER, 0, 1, 1, WATER, 0, 1, 1, 1, 0, 1, 1, 1, 0, 1, 1, CLEAR, 2, OPAQUE, 1, GLASS, 1, 1, 1,
                    1, 0, 1, 1, 1, 0, 1, 1, CLEAR, 2, CLEAR, 1, CLEAR, 2, OPAQUE, 1, 1, 0, 1, 1,
                    CLEAR, 2, CLEAR, 1, GLASS, 1, 1, 1,
                    GLASS, 1, 1, 1, WATER, 0, 1, 1, GLASS, 1, 1, 1));
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, writesDepth, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    machines, 0, null, true, requireTerrainCoverage, state, false), "world composite draw");
            var rgba = stack.malloc(WIDTH * 4);
            var depth = stack.mallocFloat(WIDTH);
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            glReadPixels(0, 0, WIDTH, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            int[] expected = {SHORE, RTX, RTX, RTX, RTX, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    RTX_SHADOW, HOST_OVERLAY, HOST_BLEND, HOST_OVERLAY, RTX, RTX, RTX, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    RTX, RTX, HOST_BLEND};
            String mode = writesDepth ? "depth-writing host" : "depth-write-disabled host";
            if (distant) mode += ", DH active";
            if (requireTerrainCoverage) mode += ", verified terrain only";
            if (depthOnly) mode += ", depth-only terrain";
            for (int x = 0; x < WIDTH; x++) {
                int offset = x * 4;
                int rgb = Byte.toUnsignedInt(rgba.get(offset)) << 16
                        | Byte.toUnsignedInt(rgba.get(offset + 1)) << 8 | Byte.toUnsignedInt(rgba.get(offset + 2));
                if (rgb != expected[x] || Math.abs(depth.get(x) - after[x]) > 0.000001f) {
                    failures.add("%s: %s expected %06x at depth %.4f, got %06x at %.4f"
                            .formatted(mode, CASES[x], expected[x], after[x], rgb, depth.get(x)));
                }
            }
            if (distant) {
                if (!depthOnly) {
                    // Move the fade interval in front of this miniature water surface.
                    composite.distantFade(0.06f, 0.12f);
                    colors(hostColor, mixedHost);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            machines, 0, null, true, true, state, false), "DH far water");
                    require(readColor(1) == HOST_BLEND && readColor(9) == HOST_OVERLAY
                            && Math.abs(readDepth(1) - WATER) < 1e-6f, "DH water %06x overlay %06x depth %f".formatted(readColor(1), readColor(9), readDepth(1)));
                }
                int farColor = texture(GL_RGBA8), farDepth = texture(GL_R32F);
                try {
                    int[] tint = new int[WIDTH];
                    Arrays.fill(tint, HOST_BLEND);
                    colors(farColor, tint);
                    float[] lod = new float[WIDTH];
                    lod[1] = 0.5f; // 1/6 unit from the camera, matching WATER.
                    lod[2] = 0.2f; // Unrelated surface behind the adjacent pixel.
                    depths(farDepth, lod);
                    composite.markDistantTerrain(target);
                    composite.distantDepth(farDepth, 0f, 1f / 12f, true);
                    composite.distantColor(farColor);
                    composite.distantLayers(CameraInfoParameterizedEXT.builder().forward(0,-0.28f,0.96f)
                            .right(1,0,0).up(0,0.96f,0.28f).build(), 0.16f, 0, 1, 0, 1);
                    composite.distantRtx(0f, 0f, 0f, 0L, 0L);
                    colors(hostColor, mixedHost);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            machines, 0, null, true, true, state, false), "DH fallback water transition");
                    require(readColor(1) != RTX && readColor(1) != HOST_BLEND && readColor(2) == RTX
                            && readColor(9) == HOST_OVERLAY && Math.abs(readDepth(1) - WATER) < 1e-6f,
                            "DH fallback blend must preserve unmatched water, overlay and host depth");
                    composite.distantRtx(0.16f, 0f, 0f, -1L, 1L);
                    colors(hostColor, mixedHost);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            machines, 0, null, true, true, state, false) && readColor(1) != RTX
                            && readColor(2) == RTX && readColor(9) == HOST_OVERLAY,
                            "land and unrelated water sectors do not disable local water fallback");
                    composite.distantRtx(0.16f, 0f, 0f, 0L, -1L);
                    colors(hostColor, mixedHost);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            machines, 0, null, true, true, state, false), "DH RTX water seam");
                    require(readColor(1) == RTX && readColor(2) == RTX
                            && readColor(9) == HOST_OVERLAY && Math.abs(readDepth(1) - WATER) < 1e-6f,
                            "DH RTX water must stay pure RTX without raster band");
                } finally {
                    glDeleteTextures(new int[]{farColor, farDepth});
                }
            }
            colors(hostColor, mixedHost);
            depths(rtxDepth, new float[WIDTH]);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    machines, 0, null, true, requireTerrainCoverage, state, false), "physical warmup draw");
            for (int x = 0; x < WIDTH; x++) {
                if (readColor(x) != mixedHost[x]) {
                    failures.add("%s: unwritten warmup must preserve color for %s".formatted(mode, CASES[x]));
                }
            }
            require(glGetError() == GL_NO_ERROR, "OpenGL error");
            System.out.println(mode + ": " + Arrays.toString(CASES));
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback, machines});
        }
    }

    private static void verifyClearGlassWithPendingTerrain() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F), physical = texture(GL_RGBA32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "partial clear glass target");
            var host = new int[WIDTH];
            var rtx = new int[WIDTH];
            var opaque = new float[WIDTH];
            var hits = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(opaque, OPAQUE);
            Arrays.fill(hits, 0.95f);
            hits[2] = 0.2f;
            hits[3] = 0f;
            colors(hostColor, host);
            colors(rtxColor, rtx);
            depths(hostDepth, opaque);
            depths(rtxDepth, hits);
            var mask = stack.mallocFloat(WIDTH * 4);
            for (int x = 0; x < WIDTH; x++) mask.put(CLEAR).put(2f).put(OPAQUE).put(1f);
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask.flip());
            var camera = new CameraInfoParameterizedEXT();
            var sections = new SectionColorCoverage();
            sections.reset(0d, 0d);
            sections.mark(0, 0, 0, true);
            sections.mark(16, 0, 0, false);
            composite.captureTerrainPreview(target, false);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.checkpointLateRaster(target), "partial clear glass raster checkpoint");
            host[1] = HOST_OVERLAY;
            colors(hostColor, host);
            var state = new TerrainComposite.DeferredTranslucency(physical, 0, true, true, false, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false), "partial clear glass composite");
            require(readColor(0) == RTX, "verified clear glass refracts through to a different RTX depth");
            require(readColor(1) == HOST_OVERLAY, "partial clear glass preserves a late raster overlay");
            require(readColor(2) == HOST_BACKGROUND, "partial clear glass rejects a nearer RTX hit");
            require(readColor(3) == HOST_BACKGROUND, "partial clear glass rejects unwritten RTX depth");
            require(glGetError() == GL_NO_ERROR, "partial clear glass OpenGL error");
            System.out.println("PASS clear glass in a ready section with pending terrain");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, physical});
        }
    }

    private static void verifyClearCenterPass1GlassOverGlass(boolean translucentDepthOnly,
            TerrainComposite.TerrainPreview preview) {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RG32F), fallback = texture(GL_R32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "stacked Pass 1 glass target");
            float[] before = new float[WIDTH];
            Arrays.fill(before, OPAQUE);
            before[1] = 1f;
            int[] opaque = new int[WIDTH];
            Arrays.fill(opaque, HOST_BACKGROUND);
            colors(hostColor, opaque);
            depths(hostDepth, before);
            composite.captureTerrainPreview(target, preview);
            require(composite.hasCoveredTerrainPreview(target), "covered preview is active for " + preview);
            require(!composite.canSuppressHostColor(), "preview alone must keep host color during warmup");
            require(composite.checkpointLateRaster(target), "stacked Pass 1 glass checkpoint");
            composite.captureDeferredTranslucency(target, false, false);

            // Pixel 0: clear-center Pass 1 glass (0.60) over stained glass (0.75) over opaque.
            // Pixel 1: clear-center Pass 1 glass (0.60) over stained glass (0.75) over sky.
            // Pixel 2: closer untracked Pass 1 depth (0.45) in front of glass (0.60).
            // Pixel 3: fallback Pass 1 surface (0.75) behind clear-center glass (0.60).
            // Pixel 4: late raster overlay after Pass 1 over stacked glasses.
            // Pixel 5: nearer RTX foreground hit (0.30) in front of stacked glasses.
            // Pixel 6: water (0.70) with deeper mismatched host depth (0.80) must still reject.
            // Pixel 7: second draw changes only depth after a successful first capture.
            float[] after = before.clone();
            after[0] = 0.75f;
            after[1] = 0.75f;
            after[2] = 0.45f;
            after[3] = 0.75f;
            after[4] = 0.75f;
            after[5] = 0.75f;
            after[6] = 0.80f;
            after[7] = 0.75f;
            depths(hostDepth, after);
            int hostAfterPass = translucentDepthOnly ? HOST_BACKGROUND : HOST_BLEND;
            int[] mixed = opaque.clone();
            for (int x = 0; x <= 7; x++) mixed[x] = hostAfterPass;
            colors(hostColor, mixed);
            composite.captureDeferredTranslucency(target, true, translucentDepthOnly);
            mixed[4] = HOST_OVERLAY;
            colors(hostColor, mixed);
            after[7] = 0.45f;
            depths(hostDepth, after);

            int[] rtx = new int[WIDTH];
            Arrays.fill(rtx, RTX);
            colors(rtxColor, rtx);
            float[] hits = new float[WIDTH];
            Arrays.fill(hits, 0.84f);
            hits[1] = 1f;
            hits[5] = 0.30f;
            depths(rtxDepth, hits);
            float[] fallbackDepth = new float[WIDTH];
            Arrays.fill(fallbackDepth, 1f);
            fallbackDepth[3] = 0.75f;
            depths(fallback, fallbackDepth);
            var mask = stack.mallocFloat(WIDTH * 2);
            for (int x = 0; x < WIDTH; x++) {
                if (x <= 5 || x == 7) mask.put(GLASS).put(1f);
                else if (x == 6) mask.put(WATER).put(0f);
                else mask.put(1f).put(0f);
            }
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RG, GL_FLOAT, mask.flip());
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, true, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0, translucentDepthOnly);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false), "stacked Pass 1 glass composite");
            require(readColor(0) == RTX, "clear-center Pass 1 glass over stained glass keeps RTX (" + preview + ", " + translucentDepthOnly + ")");
            require(readColor(1) == RTX, "clear-center Pass 1 glass over stained glass against sky keeps RTX (" + preview + ", " + translucentDepthOnly + ")");
            require(readColor(2) == hostAfterPass, "closer host Pass 1 depth in front of glass still preserves host");
            require(readColor(3) == hostAfterPass, "fallback Pass 1 block behind clear-center glass still preserves host");
            require(readColor(4) == HOST_OVERLAY, "late overlay over stacked Pass 1 glasses still preserves host");
            require(readColor(5) == hostAfterPass, "foreground RTX hit before stacked Pass 1 glasses still preserves host");
            require(readColor(6) == hostAfterPass, "water keeps strict host depth match");
            require(readColor(7) == hostAfterPass && Math.abs(readDepth(7) - 0.45f) < 1e-6f,
                    "a later depth-only draw wins over the first optical capture");
            require(glGetError() == GL_NO_ERROR, "stacked Pass 1 glass OpenGL error");
            System.out.println("PASS clear-center Pass 1 glass over stained glass (preview=" + preview
                    + ", depthOnly=" + translucentDepthOnly + ")");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback});
        }
    }

    private static void verifyReusedRg32fClearGlassLivePreviewDepth() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RG32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "rg32f clear glass target");
            var mask = stack.mallocFloat(WIDTH * 2);
            for (int x = 0; x < WIDTH; x++) mask.put(CLEAR).put(2f);
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RG, GL_FLOAT, mask.flip());
            var camera = new CameraInfoParameterizedEXT();
            int[] host = new int[WIDTH];
            int[] rtx = new int[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            colors(rtxColor, rtx);
            float[] hits = new float[WIDTH];
            Arrays.fill(hits, 0.92f);
            depths(rtxDepth, hits);

            // Frame 1: clear glass in front of opaque wall at 0.90 -> RTX refracts cleanly using live terrainPreviewDepth.
            float[] depthFrame1 = new float[WIDTH];
            Arrays.fill(depthFrame1, OPAQUE);
            colors(hostColor, host);
            depths(hostDepth, depthFrame1);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(composite.checkpointLateRaster(target), "rg32f frame1 checkpoint");
            var state = new TerrainComposite.DeferredTranslucency(physical, 0, true, true, false, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false), "rg32f frame1 draw");
            require(readColor(0) == RTX, "reused RG32F clear glass composite displays RTX on frame 1");

            // Frame 2: same unchanged RG32F mask, but host terrain preview depth changes on pixel 0 and an entity
            // replaces depth on pixel 1 -> live terrainPreviewDepth detects the entity while keeping pixel 0 RTX.
            float[] depthFrame2 = new float[WIDTH];
            Arrays.fill(depthFrame2, 0.85f);
            colors(hostColor, host);
            depths(hostDepth, depthFrame2);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            depthFrame2[1] = 0.65f; // uncaptured entity behind clear glass (0.50) and in front of terrain (0.85)
            host[1] = HOST_OVERLAY;
            depths(hostDepth, depthFrame2);
            colors(hostColor, host);
            require(composite.checkpointLateRaster(target), "rg32f frame2 checkpoint");
            var stats = new FramePathStats();
            composite.frameStats(stats);
            int oldSampler = glGetIntegeri(GL_SAMPLER_BINDING, 2);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false, TerrainComposite.WorldOutput.HYBRID, true), "rg32f frame2 draw");
            require(stats.status().contains(BORROW_DEPTH ? "borrowedDepth=1" : "finalDepthCopies=1"), "mixed glass uses current depth without a final copy");
            require(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == framebuffer && glGetIntegeri(GL_SAMPLER_BINDING, 2) == oldSampler,
                    "read-only host depth restores draw and sampler state");
            require(readColor(0) == RTX, "reused RG32F clear glass follows updated live terrainPreviewDepth");
            require(readColor(1) == HOST_OVERLAY, "reused RG32F clear glass preserves uncaptured entity behind glass");
            int shapes = texture(GL_R32F);
            try {
                Arrays.fill(depthFrame2, 0.85f);
                depths(hostDepth, depthFrame2);
                colors(hostColor, host);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                Arrays.fill(depthFrame2, 0.65f);
                depths(hostDepth, depthFrame2);
                depthFrame2[1] = 0.81f;
                depths(shapes, depthFrame2);
                Arrays.fill(host, HOST_OVERLAY);
                colors(hostColor, host);
                require(composite.checkpointLateRaster(target), "owned chest checkpoint");
                host[2] = HOST_BACKGROUND;
                colors(hostColor, host);
                hits[3] = 0.2f;
                depths(rtxDepth, hits);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        shapes, 0, null, true, true, state, false), "owned chest behind glass");
                require(readColor(0) == RTX, "submitted chest permits refracted hit");
                require(readColor(1) == HOST_OVERLAY, "mismatched shape keeps model color");
                require(readColor(2) == HOST_BACKGROUND, "late overlay survives submitted shape");
                require(readColor(3) == HOST_OVERLAY, "foreground hit cannot prove glass coverage");
            } finally {
                glDeleteTextures(shapes);
            }
            require(glGetError() == GL_NO_ERROR, "rg32f clear glass OpenGL error");
            System.out.println("PASS reused RG32F clear glass reads live terrainPreviewDepth");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, physical});
        }
    }

    private static void verifyDarkNightWaterAlphaDelta() {
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RGBA32F), fallback = texture(GL_R32F);
        int fbo = glCreateFramebuffers();
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>()); var stack = stackPush()) {
            composite.setProjection(70, WIDTH);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            float[] before = new float[WIDTH];
            Arrays.fill(before, OPAQUE);
            int[] black = new int[WIDTH];
            depths(hostDepth, before);
            colors(hostColor, black); // (0,0,0,255) pitch-black seabed at midnight
            composite.captureTerrainPreview(target, true);
            require(composite.checkpointLateRaster(target), "dark night water checkpoint");
            composite.captureDeferredTranslucency(target, false, false);

            // Pixel 0: host night water keeps RGB=(0,0,0) while changing alpha 255->180 and writing water depth.
            // Pixel 1: same, plus DH Pass 1 later clears rasterColor alpha to 0 while keeping RGB=(0,0,0).
            float[] after = before.clone();
            after[0] = WATER;
            after[1] = WATER;
            depths(hostDepth, after);
            var waterPixel = stack.bytes((byte) 0, (byte) 0, (byte) 0, (byte) 180);
            glTextureSubImage2D(hostColor, 0, 0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, waterPixel);
            glTextureSubImage2D(hostColor, 0, 1, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, waterPixel);
            composite.captureDeferredTranslucency(target, true, false);
            var dhZeroAlpha = stack.bytes((byte) 0, (byte) 0, (byte) 0, (byte) 0);
            glTextureSubImage2D(hostColor, 0, 1, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, dhZeroAlpha);

            int[] rtx = new int[WIDTH];
            Arrays.fill(rtx, RTX);
            colors(rtxColor, rtx);
            float[] traced = new float[WIDTH];
            Arrays.fill(traced, OPAQUE);
            traced[0] = 0.84f;
            traced[1] = 0.84f;
            depths(rtxDepth, traced);
            float[] fb = new float[WIDTH];
            Arrays.fill(fb, 1f);
            depths(fallback, fb);
            var mask = stack.mallocFloat(WIDTH * 4);
            for (int x = 0; x < WIDTH; x++) {
                boolean isWater = x == 0 || x == 1;
                mask.put(isWater ? WATER : 1f).put(0f).put(1f).put(1f);
            }
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask.flip());
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, true, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false), "dark night water composite draw");
            var rgba = stack.malloc(WIDTH * 4);
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            for (int px = 0; px <= 1; px++) {
                int off = px * 4;
                int rgb = Byte.toUnsignedInt(rgba.get(off)) << 16
                        | Byte.toUnsignedInt(rgba.get(off + 1)) << 8 | Byte.toUnsignedInt(rgba.get(off + 2));
                require(rgb == RTX, "dark night water pixel " + px + " expected RTX, got " + Integer.toHexString(rgb));
            }
            System.out.println("PASS dark night water with RGB=(0,0,0) and alpha delta retains RTX reflection");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback});
        }
    }

    private static void verifyEntityOwnershipShading() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F);
        int entityShape = texture(GL_R32F), physical = texture(GL_RGBA32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "entity ownership target");
            float[] terrain = new float[WIDTH];
            Arrays.fill(terrain, OPAQUE);
            int[] host = new int[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            colors(hostColor, host);
            depths(hostDepth, terrain);
            composite.captureTerrainPreview(target, true);

            // Entity & chest pass writes foreground depths before checkpointLateRaster.
            float entity = 0.55f;
            float[] afterEntities = terrain.clone();
            afterEntities[0] = entity;      // Captured entity/chest over terrain -> RTX
            afterEntities[1] = entity;      // Uncaptured modded entity -> preserve host
            afterEntities[2] = OPAQUE;      // Cutout entity transparent hole over terrain -> RTX terrain
            afterEntities[3] = 0.72f;       // Cutout entity hole over uncaptured modded entity -> preserve host
            afterEntities[4] = entity;      // Captured entity with late overlay after Pass 1 -> preserve overlay
            afterEntities[5] = entity;      // Captured entity with missed/warmup RTX depth -> preserve host
            afterEntities[6] = 0.65f;       // Captured entity behind Pass 1 stained glass -> RTX glass+entity
            afterEntities[7] = 0.45f;       // Captured entity in front of Pass 1 water -> RTX entity
            depths(hostDepth, afterEntities);
            host[1] = HOST_OVERLAY;
            host[3] = HOST_OVERLAY;
            colors(hostColor, host);
            require(composite.checkpointLateRaster(target), "entity ownership late checkpoint");
            composite.captureDeferredTranslucency(target, false, false);

            // Pass 1 translucency: glass at 0.45 covers entity at 0.65 on pixel 6; water at 0.70 is behind entity at 0.45 on pixel 7.
            float[] afterPass1 = afterEntities.clone();
            afterPass1[6] = 0.45f;
            depths(hostDepth, afterPass1);
            int[] afterPass1Color = host.clone();
            afterPass1Color[6] = HOST_BLEND;
            colors(hostColor, afterPass1Color);
            composite.captureDeferredTranslucency(target, true, false);
            afterPass1Color[4] = HOST_OVERLAY; // Late particle/nametag after Pass 1.
            colors(hostColor, afterPass1Color);

            float[] shapes = new float[WIDTH];
            Arrays.fill(shapes, 1f);
            shapes[0] = entity;
            shapes[2] = entity;
            shapes[3] = entity;
            shapes[4] = entity;
            shapes[5] = entity;
            shapes[6] = 0.65f;
            shapes[7] = 0.45f;
            depths(entityShape, shapes);

            int[] rtx = new int[WIDTH];
            Arrays.fill(rtx, RTX);
            colors(rtxColor, rtx);
            float[] hits = new float[WIDTH];
            Arrays.fill(hits, OPAQUE);
            hits[0] = entity;
            hits[1] = entity;
            hits[2] = OPAQUE;
            hits[3] = 0.72f;
            hits[4] = entity;
            hits[5] = 0.0f; // Warmup / missed RTX trace
            hits[6] = 0.65f;
            hits[7] = 0.45f;
            depths(rtxDepth, hits);

            var mask = stack.mallocFloat(WIDTH * 4);
            for (int x = 0; x < WIDTH; x++) {
                if (x == 6) mask.put(0.45f).put(1f).put(1f).put(1f);
                else if (x == 7) mask.put(WATER).put(0f).put(1f).put(1f);
                else mask.put(1f).put(0f).put(1f).put(1f);
            }
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask.flip());
            var state = new TerrainComposite.DeferredTranslucency(physical, 0, true, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    entityShape, 0, null, true, true, state, false), "entity ownership composite");
            require(readColor(0) == RTX, "captured entity/chest gets RTX shading under requireTerrainCoverage");
            require(readColor(1) == HOST_OVERLAY, "uncaptured modded entity preserves host color");
            require(readColor(2) == RTX, "cutout entity transparent hole over terrain keeps RTX terrain");
            require(readColor(3) == HOST_OVERLAY, "cutout entity transparent hole over uncaptured entity preserves host");
            require(readColor(4) == HOST_OVERLAY, "late overlay over captured entity preserves host overlay");
            require(readColor(5) == HOST_BACKGROUND, "captured entity without matching RTX depth preserves host");
            require(readColor(6) == RTX, "captured entity behind Pass 1 stained glass gets RTX glass refraction");
            require(readColor(7) == RTX, "captured entity in front of Pass 1 water occludes water with RTX color");
            require(glGetError() == GL_NO_ERROR, "entity ownership OpenGL error");
            System.out.println("PASS entity and chest ownership shading under Angelica requireTerrainCoverage");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, entityShape, physical});
        }
    }

    /** Reproduces missing-chunk background fill, foreground RTX hits on glass/water, and IC2 host cutout protection. */
    private static void verifyDepthOnlyAdversarialCases(boolean writesDepth, boolean requireTerrainCoverage,
            List<String> failures) {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RGBA32F);
        int fallback = texture(GL_R32F);
        int machines = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        String[] adversarialCases = {
                "host-only opaque depth versus unrelated RTX background", "water over glass at shore", "water over glass",
                "stained glass over water", "clear glass with visibly nearer RTX hit", "foreground fallback",
                "background fallback", "uncovered host transparency", "shadowed machine", "late overlay over clear glass",
                "foreground RTX hit", "color-only entity before late checkpoint", "unchanged covered opaque terrain",
                "ic2 clear glass opaque frame", "ic2 clear glass transparent pane", "ic2 clear glass host cutout fallback",
                "ic2 early color-only overlay", "bartworks early color-only overlay",
                "stained glass TIR sky reflection over opaque", "water with foreground RTX hit",
                "untraced physical glass warmup"
        };
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            float[] before = {0.40f, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE,
                    OPAQUE, OPAQUE, CLEAR, OPAQUE, CLEAR, CLEAR, OPAQUE, OPAQUE, OPAQUE, OPAQUE};
            var terrainPreview = before.clone();
            terrainPreview[0] = 1f; // Host-only foreground will arrive after the covered draw.
            depths(hostDepth, terrainPreview);
            int[] opaqueColor = new int[WIDTH];
            Arrays.fill(opaqueColor, HOST_BACKGROUND);
            colors(hostColor, opaqueColor);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "host framebuffer");
            composite.captureTerrainPreview(target, true);
            depths(hostDepth, before);
            opaqueColor[15] = HOST_OVERLAY;
            opaqueColor[11] = HOST_OVERLAY;
            opaqueColor[16] = HOST_OVERLAY;
            opaqueColor[17] = HOST_OVERLAY;
            colors(hostColor, opaqueColor);
            require(composite.checkpointLateRaster(target), "late raster checkpoint");
            composite.captureDeferredTranslucency(target, false, false);

            float[] after = writesDepth
                    ? new float[] {0.40f, WATER, WATER, GLASS, WATER, 0.55f, WATER, 0.75f, OPAQUE, WATER, GLASS, OPAQUE,
                            OPAQUE, CLEAR, OPAQUE, CLEAR, CLEAR, GLASS, GLASS, WATER, GLASS}
                    : before;
            depths(hostDepth, after);
            int[] mixedHost = {HOST_BACKGROUND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    HOST_BLEND, HOST_BACKGROUND, HOST_BLEND, HOST_BLEND, HOST_OVERLAY, HOST_BACKGROUND,
                    HOST_BACKGROUND, HOST_BACKGROUND, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    HOST_BLEND, HOST_BLEND, HOST_BLEND};
            colors(hostColor, mixedHost);
            composite.captureDeferredTranslucency(target, true, false);
            mixedHost[9] = HOST_OVERLAY;
            colors(hostColor, mixedHost);

            colors(rtxColor, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX_SHADOW, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX,
                    RTX, RTX, RTX);
            depths(rtxDepth, 0.90f, 0.84f, 0.84f, 0.84f, 0.01f, 0.84f, 0.84f, 0.84f, OPAQUE, 0.84f, 0.30f, OPAQUE, OPAQUE,
                    CLEAR, OPAQUE, OPAQUE, CLEAR, 0.84f, 1.0f, 0.30f, 0.0f);
            depths(fallback, 1, 1, 1, 1, 1, 0.55f, 0.80f, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
            depths(machines, 1, 1, 1, 1, 1, 1, 1, 1, OPAQUE, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, stack.floats(
                    1, 0, 1, 1, WATER, 0, 1, 1, WATER, 0, 1, 1, GLASS, 1, 1, 1, CLEAR, 2, OPAQUE, 1,
                    WATER, 0, 1, 1, WATER, 0, 1, 1, 1, 0, 1, 1, 1, 0, 1, 1, CLEAR, 2, OPAQUE, 1, GLASS, 1, 1, 1,
                    1, 0, 1, 1, 1, 0, 1, 1, CLEAR, 2, CLEAR, 1, CLEAR, 2, OPAQUE, 1, 1, 0, 1, 1,
                    CLEAR, 2, CLEAR, 1, GLASS, 1, 1, 1,
                    GLASS, 1, 1, 1, WATER, 0, 1, 1, GLASS, 1, 1, 1));
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, writesDepth, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    machines, 0, null, true, requireTerrainCoverage, state, false), "adversarial depth-only composite draw");
            var rgba = stack.malloc(WIDTH * 4);
            var depth = stack.mallocFloat(WIDTH);
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            glReadPixels(0, 0, WIDTH, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            int[] expected = {HOST_BACKGROUND, RTX, RTX, RTX, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    RTX_SHADOW, HOST_OVERLAY, HOST_BLEND, HOST_OVERLAY, RTX, RTX, RTX, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    RTX, HOST_BLEND, HOST_BLEND};
            String mode = "adversarial depth-only (" + (writesDepth ? "depth-writing" : "depth-write-disabled")
                    + (requireTerrainCoverage ? ", verified terrain only" : "") + ")";
            for (int x = 0; x < WIDTH; x++) {
                int offset = x * 4;
                int rgb = Byte.toUnsignedInt(rgba.get(offset)) << 16
                        | Byte.toUnsignedInt(rgba.get(offset + 1)) << 8 | Byte.toUnsignedInt(rgba.get(offset + 2));
                if (rgb != expected[x] || Math.abs(depth.get(x) - after[x]) > 0.000001f) {
                    failures.add("%s: %s expected %06x at depth %.4f, got %06x at %.4f"
                            .formatted(mode, adversarialCases[x], expected[x], after[x], rgb, depth.get(x)));
                }
            }
            require(glGetError() == GL_NO_ERROR, "adversarial depth-only OpenGL error");
            System.out.println("PASS " + mode);
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback, machines});
        }
    }

    // A narrow crop of a flat river in perspective. Window depth is affine on the
    // plane, but at this angle half a screen pixel corresponds to several blocks.
    private static float riverDepth(float y) {
        return 0.99952f + 0.000012f * (y - 20f);
    }

    private static void verifyWaterAndClearGlass(int format) {
        int fbo = glCreateFramebuffers();
        int color = texture(GL_RGBA8), depth = texture(format);
        int rays = texture(GL_RGBA8), traced = texture(GL_R32F), mask = texture(GL_RG32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, color, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            var camera = CameraInfoParameterizedEXT.builder().forward(0, -1, 0).right(1, 0, 0).up(0, 0, 1).build();
            int[] host = new int[WIDTH], ray = new int[WIDTH], reference = new int[WIDTH];
            float[] before = new float[WIDTH], clear = new float[WIDTH], water = new float[WIDTH];
            float[] referenceDepth = new float[WIDTH];
            Arrays.fill(ray, RTX);
            colors(rays, ray);
            Arrays.fill(before, OPAQUE);
            Arrays.fill(clear, 1f);
            Arrays.fill(water, 1f);
            Arrays.fill(water, 6, 15, 0.75f);
            before[6] = 0.45f; // opaque foreground
            before[10] = 1f; // no bottom, scattering identifies the winning class
            clear[2] = 0.55f;
            clear[7] = 0.55f;
            clear[8] = 0.875f;
            clear[10] = water[10]; // tie goes to water (GL_LESS, drawn first)
            float[] after = before.clone();
            for (int x = 0; x < WIDTH; x++) after[x] = Math.min(before[x], water[x]);
            depths(traced, after);
            for (var output : new TerrainComposite.WorldOutput[] {
                    TerrainComposite.WorldOutput.CHECK_ALPHA, TerrainComposite.WorldOutput.DIRECT_IF_COVERED}) {
                for (boolean split : new boolean[] {false, true}) {
                    Arrays.fill(host, HOST_BACKGROUND);
                    colors(color, host);
                    depths(depth, before);
                    composite.captureTerrainPreview(target, true);
                    require(composite.checkpointLateRaster(target), "split late");
                    composite.captureDeferredTranslucency(target, false, false);
                    depths(depth, after);
                    composite.captureDeferredTranslucency(target, true, true);
                    int captured = composite.translucentPassDepth(target);
                    require(captured != 0, "split depth pair");
                    float[] surfaces = new float[2 * WIDTH];
                    for (int x = 0; x < WIDTH; x++) {
                        boolean cutout = clear[x] < 1f && (split || clear[x] < water[x]);
                        surfaces[2*x] = cutout ? clear[x] : split ? 1f : water[x];
                        surfaces[2*x + 1] = cutout ? 2f : 0f;
                    }
                    glTextureSubImage2D(mask, 0, 0, 0, WIDTH, 1, GL_RG, GL_FLOAT, surfaces);
                    host[12] = HOST_OVERLAY;
                    colors(color, host);
                    var state = new TerrainComposite.DeferredTranslucency(mask, 0, true, true, true,
                            camera, 1, 1, true, false, split ? captured : 0);
                    require(composite.drawTerrain(target, rays, traced, 0.05f, 256f, false, 0, 0, null,
                            true, true, state, false, output, LIVE, false), "split draw");
                    for (int x = 0; x < WIDTH; x++) {
                        if (!split) {
                            reference[x] = readColor(x);
                            referenceDepth[x] = readDepth(x);
                        } else {
                            require(readColor(x) == reference[x] && readDepth(x) == referenceDepth[x],
                                    "split colour/depth " + format + " " + output + " x=" + x);
                        }
                    }
                    require(readColor(12) == HOST_OVERLAY && readColor(10) != HOST_BACKGROUND
                            && readColor(10) != RTX, "split overlay and water tie");
                    if (split) {
                        composite.captureDeferredTranslucency(target, true, true);
                        require(!composite.drawTerrain(target, rays, traced, 0.05f, 256f, false, 0, 0, null,
                                true, true, state, false, output, LIVE, false), "unpaired split rejected");
                    }
                }
            }
            require(glGetError() == GL_NO_ERROR, "split GL error");
            System.out.println("PASS water pass depth and independent clear cutouts match combined replay " + format);
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {color, depth, rays, traced, mask});
        }
    }

    private static void verifyPassDepth(int format, boolean glass) {
        int fbo = glCreateFramebuffers();
        int color = texture(GL_RGBA8), depth = texture(format);
        int rays = texture(GL_RGBA8), traced = texture(GL_R32F), replay = texture(glass ? GL_RG32F : GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, color, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            var camera = CameraInfoParameterizedEXT.builder().forward(0, -1, 0).right(1, 0, 0).up(0, 0, 1).build();
            int[] host = new int[WIDTH], tracedColor = new int[WIDTH], reference = new int[WIDTH];
            float[] before = new float[WIDTH], mask = new float[WIDTH], referenceDepth = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(tracedColor, RTX);
            Arrays.fill(before, OPAQUE);
            Arrays.fill(mask, 1f);
            Arrays.fill(mask, 6, 15, WATER);
            // Dry pixel and a surface hidden behind a foreground block.
            before[5] = before[6] = 0.45f;
            before[10] = 1f; // No bottom: water scatters daylight here, but glass must not.
            var after = before.clone();
            for (int x = 0; x < WIDTH; x++) after[x] = Math.min(before[x], mask[x]);
            colors(rays, tracedColor);
            depths(traced, after);
            if (glass) {
                try (var stack = stackPush()) {
                    var surfaces = stack.mallocFloat(2 * WIDTH);
                    for (float d : mask) surfaces.put(d).put(d < 1f ? 1f : 0f);
                    glTextureSubImage2D(replay, 0, 0, 0, WIDTH, 1, GL_RG, GL_FLOAT, surfaces.flip());
                }
            } else depths(replay, mask);
            for (int trial = 0; trial < 2; trial++) {
                host[12] = HOST_BACKGROUND;
                colors(color, host);
                depths(depth, before);
                composite.captureTerrainPreview(target, true);
                require(composite.checkpointLateRaster(target), "Pass 1 depth checkpoint");
                require(composite.translucentPassDepth(target) == 0, "no stale mask");
                composite.captureDeferredTranslucency(target, false, false);
                require(composite.translucentPassDepth(target) == 0, "no unfinished mask");
                depths(depth, after);
                composite.captureDeferredTranslucency(target, true, true);
                int captured = composite.translucentPassDepth(target);
                require(captured != 0, "paired Pass 1 depths");
                glEnable(GL_SCISSOR_TEST);
                try {
                    require(composite.translucentPassDepth(target) == 0, "reject clipped target");
                } finally {
                    glDisable(GL_SCISSOR_TEST);
                }
                host[12] = HOST_OVERLAY;
                colors(color, host);
                var state = new TerrainComposite.DeferredTranslucency(trial == 0 ? replay : captured,
                        0, true, glass, true, camera, 1, 1, true);
                require(composite.drawTerrain(target, rays, traced, 0.05f, 256f, false, 0, 0, null,
                        true, true, state, false), "Pass 1 composite");
                for (int x = 0; x < WIDTH; x++) {
                    if (trial == 0) {
                        reference[x] = readColor(x);
                        referenceDepth[x] = readDepth(x);
                    } else {
                        require(readColor(x) == reference[x] && readDepth(x) == referenceDepth[x],
                                "Pass 1 color/depth parity at " + x);
                    }
                }
                require(readColor(12) == HOST_OVERLAY && readColor(9) != HOST_BACKGROUND, "late overlay and optical surface retained");
                require(readColor(10) != HOST_BACKGROUND && (readColor(10) == RTX) == glass,
                        "glass must not inherit water scattering or lose its surface class");
            }
            composite.captureDeferredTranslucency(target, true, true);
            require(composite.translucentPassDepth(target) == 0, "unpaired end");
            composite.captureDeferredTranslucency(target, false, false);
            composite.captureDeferredTranslucency(target, true, false);
            require(composite.translucentPassDepth(target) == 0, "color pass cannot supply mask");
            require(glGetError() == GL_NO_ERROR, "Pass 1 mask OpenGL error");
            System.out.println("PASS paired " + (glass ? "glass" : "water") + " depth matches replay " + format);
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {color, depth, rays, traced, replay});
        }
    }

    private static void verifyGrazingWater(int height, int rayHeight, boolean depthOnly) {
        verifyGrazingWater(height, rayHeight, depthOnly, false);
    }

    private static void verifyGrazingWater(int height, int rayHeight, boolean depthOnly, boolean reuse) {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8, 1, height);
        int hostDepth = texture(GL_DEPTH_COMPONENT24, 1, height);
        int rtxColor = texture(GL_RGBA8, 1, height);
        int rtxDepth = texture(GL_R32F, 1, rayHeight);
        int physical = texture(GL_RG32F, 1, height);
        int fallback = texture(GL_R32F, 1, height);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, 1, height);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            composite.reconstruction(true);
            var target = TerrainComposite.currentTarget(fbo, 1, height);
            var camera = CameraInfoParameterizedEXT.builder().forward(0, -0.05f, 0.99875f)
                    .right(1, 0, 0).up(0, 0.99875f, 0.05f).build();
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, true, false, true,
                    camera, 0, 0, depthOnly);
            var mask = stack.mallocFloat(height * 2);
            var depth = stack.mallocFloat(height);
            var rgba = stack.malloc(height * 4);
            var rays = stack.mallocFloat(rayHeight);
            for (int y = 0; y < height; y++) {
                float water = riverDepth(y + 0.5f);
                mask.put(water).put(0);
                depth.put(water);
                // Y-flipped, full-resolution color identifies any neighboring-row substitution.
                rgba.put((byte) (height - y)).put((byte) 0xe4).put((byte) 0xbe).put((byte) 255);
            }
            glTextureSubImage2D(rtxColor, 0, 0, 0, 1, height, GL_RGBA, GL_UNSIGNED_BYTE, rgba.flip());
            glTextureSubImage2D(physical, 0, 0, 0, 1, height, GL_RG, GL_FLOAT, mask.flip());
            glClearTexImage(fallback, 0, GL_RED, GL_FLOAT, stack.floats(1f));
            glClearTexImage(hostDepth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(1f));
            var background = stack.bytes((byte) 11, (byte) 16, (byte) 20, (byte) 255);
            var blue = stack.bytes((byte) 80, (byte) 94, (byte) 215, (byte) 255);
            glClearTexImage(hostColor, 0, GL_RGBA, GL_UNSIGNED_BYTE, background);
            composite.captureTerrainPreview(target, true);
            require(composite.checkpointLateRaster(target), "river checkpoint");
            composite.captureDeferredTranslucency(target, false, false);
            glTextureSubImage2D(hostDepth, 0, 0, 0, 1, height, GL_DEPTH_COMPONENT, GL_FLOAT, depth.flip());
            if (!depthOnly) glClearTexImage(hostColor, 0, GL_RGBA, GL_UNSIGNED_BYTE, blue);
            composite.captureDeferredTranslucency(target, true, depthOnly);
            if (reuse) {
                int pass = composite.translucentPassDepth(target);
                require(pass != 0 && depthOnly, "river depth mask");
                state = new TerrainComposite.DeferredTranslucency(pass, 0, true, false, true, camera, 0, 0, true);
            }
            int host = depthOnly ? 0x0b1014 : 0x505ed7;
            String[] cases = {"plane", "foreground", "sky", "outside footprint", "negative jitter", "positive jitter"};
            for (int trial = 0; trial < (rayHeight < height ? cases.length : 4); trial++) {
                float jitter = trial == 3 ? -1.3f : trial == 4 ? -0.4f : trial == 5 ? 0.35f : 0f;
                for (int y = 0; y < rayHeight; y++) {
                    float center = height - (y + 0.5f - jitter) * height / rayHeight;
                    rays.put(y, trial == 1 ? 0.998f : trial == 2 ? 1f : riverDepth(center));
                }
                glTextureSubImage2D(rtxDepth, 0, 0, 0, 1, rayHeight, GL_RED, GL_FLOAT, rays);
                glClearTexImage(hostColor, 0, GL_RGBA, GL_UNSIGNED_BYTE, depthOnly ? background : blue);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, state, false), "river composite");
                int missed = 0, shifted = 0;
                for (int y = 3; y < height - 3; y++) {
                    int actual = readColor(0, y);
                    boolean blocked = trial == 1 || trial == 3;
                    if (actual == host && !blocked) missed++;
                    else if (actual != (blocked ? host : (y + 1) << 16 | 0xe4be)) shifted++;
                }
                require(missed + shifted == 0, "grazing water " + height + "/" + rayHeight
                        + " " + cases[trial] + " host rows=" + missed + " incorrect rows=" + shifted);
                if (trial == 0 && height == 2 * rayHeight) {
                    // Row 15 shares a nearer ray with 14. No slope can be inferred
                    // across host-only transparency or a late change on that row.
                    for (int i = 0; i < 3; i++) {
                        glClearTexImage(hostColor, 0, GL_RGBA, GL_UNSIGNED_BYTE, blue);
                        glClearTexImage(fallback, 0, GL_RED, GL_FLOAT, stack.floats(1f));
                        if (i == 0) glTextureSubImage2D(fallback, 0, 0, 14, 1, 1, GL_RED, GL_FLOAT, stack.floats(0.5f));
                        if (i == 1) glTextureSubImage2D(hostColor, 0, 0, 14, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, background);
                        if (i == 2) glTextureSubImage2D(physical, 0, 0, 14, 1, 1, GL_RG, GL_FLOAT, stack.floats(1f, 0f));
                        require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                                0, 0, null, true, true, state, false), "river edge composite");
                        require(readColor(0, 15) == host, "no river plane across a coverage break " + i);
                    }
                    glTextureSubImage2D(physical, 0, 0, 0, 1, height, GL_RG, GL_FLOAT, mask);
                }
            }
            require(glGetError() == GL_NO_ERROR, "river OpenGL error");
            System.out.println("PASS grazing water " + height + "/" + rayHeight + " preserves full-resolution reflections");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback});
        }
    }

    private static void verifyReducedPhysicalEdges(boolean writesDepth, boolean translucentDepthOnly) {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rayWidth = (WIDTH + 1) / 2;
        int rtxDepth = texture(GL_R32F, rayWidth);
        int physical = texture(GL_RGBA32F);
        int fallback = texture(GL_R32F);
        int pixel = 10, neighbor = 12;
        float foreground = 0.20f;
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            int[] opaque = new int[WIDTH];
            Arrays.fill(opaque, HOST_BACKGROUND);
            float[] before = new float[WIDTH];
            Arrays.fill(before, OPAQUE);
            before[pixel - 1] = foreground;
            int[] traceColor = new int[WIDTH];
            Arrays.fill(traceColor, RTX_SHADOW);
            traceColor[neighbor] = RTX;
            colors(rtxColor, traceColor);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, writesDepth, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0, translucentDepthOnly);
            for (int material = 0; material <= 2; material++) {
                float depth = material == 0 ? WATER : material == 1 ? GLASS : CLEAR;
                var host = opaque.clone();
                var after = before.clone();
                if (material != 2) {
                    if (!translucentDepthOnly) host[pixel] = host[neighbor] = HOST_BLEND;
                    if (writesDepth) after[pixel] = after[neighbor] = depth;
                }
                colors(hostColor, opaque);
                depths(hostDepth, before);
                composite.captureTerrainPreview(target, true);
                require(composite.hasDepthOnlyTerrainPreview(target), "covered terrain depth-only checkpoint");
                require(composite.checkpointLateRaster(target), "optical edge checkpoint");
                composite.captureDeferredTranslucency(target, false, false);
                colors(hostColor, host);
                depths(hostDepth, after);
                // The owned pass can finish with only a readable depth attachment.
                if (translucentDepthOnly) glNamedFramebufferReadBuffer(fbo, GL_NONE);
                try {
                    composite.captureDeferredTranslucency(target, true, translucentDepthOnly);
                } finally {
                    if (translucentDepthOnly) glNamedFramebufferReadBuffer(fbo, GL_COLOR_ATTACHMENT0);
                }
                float[] rays = new float[rayWidth];
                Arrays.fill(rays, foreground);
                float[] fallbackDepth = new float[WIDTH];
                var mask = stack.mallocFloat(WIDTH * 4);
                for (int x = 0; x < WIDTH; x++) {
                    boolean optics = x == pixel || x == neighbor;
                    mask.put(optics ? depth : 1f).put(optics ? material : 0).put(OPAQUE).put(1f);
                }
                mask.flip();
                String[] cases = {"foreground rays only", "valid neighboring ray", "different transparent layer",
                        "unknown transparency at neighbor", "unknown transparency at center",
                        "late color at neighbor", "late color at center"};
                for (int trial = 0; trial < cases.length; trial++) {
                    if (trial > 0) rays[6] = 0.84f;
                    mask.put(neighbor * 4 + 1, trial == 2 ? (material == 0 ? 1 : 0) : material);
                    Arrays.fill(fallbackDepth, 1f);
                    if (trial == 3) fallbackDepth[neighbor] = foreground;
                    if (trial == 4) fallbackDepth[pixel] = foreground;
                    depths(fallback, fallbackDepth);
                    depths(rtxDepth, rays);
                    int[] current = host.clone();
                    if (trial == 5) current[neighbor] = HOST_OVERLAY;
                    if (trial == 6) current[pixel] = HOST_OVERLAY;
                    colors(hostColor, current);
                    glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            0, 0, null, true, true, state, false), "reduced-resolution optical edge composite");
                    int expected = trial == 1 ? RTX : current[pixel];
                    require(readColor(pixel) == expected, "optical edge material " + material + ": " + cases[trial]);
                }
                if (writesDepth && material < 2) {
                    // Celeritas drops a fully transparent glass texel before it can affect depth or color.
                    colors(hostColor, opaque);
                    depths(hostDepth, before);
                    composite.captureDeferredTranslucency(target, true, translucentDepthOnly);
                    rays[pixel / 2] = 0.84f;
                    depths(rtxDepth, rays);
                    for (int trial = 0; trial < 3; trial++) {
                        int[] current = opaque.clone();
                        if (trial == 1) current[pixel] = HOST_OVERLAY;
                        if (trial == 2) fallbackDepth[pixel] = foreground;
                        colors(hostColor, current);
                        depths(fallback, fallbackDepth);
                        require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                                0, 0, null, true, true, state, false), "clear texel composite");
                        int expected = material == 1 && trial == 0 ? RTX_SHADOW : current[pixel];
                        require(readColor(pixel) == expected, "clear texel material " + material + ", trial " + trial);
                    }
                }
            }
            require(glGetError() == GL_NO_ERROR, "reduced optical edge OpenGL error");
            System.out.println("PASS reduced-depth water, stained and clear glass reject foreground and host overlays"
                    + (translucentDepthOnly ? " with host translucent color disabled" : ""));
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback});
        }
    }

    private static void verifyCutoutFrameOverOptics(boolean depthOnly) {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rayWidth = 10;
        int rtxDepth = texture(GL_R32F, rayWidth);
        int physical = texture(GL_RGBA32F);
        int fallback = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            int[] opaque = new int[WIDTH];
            Arrays.fill(opaque, HOST_BACKGROUND);
            int[] traceColor = new int[WIDTH];
            Arrays.fill(traceColor, RTX);
            colors(rtxColor, traceColor);
            float[] before = new float[WIDTH];
            Arrays.fill(before, OPAQUE);
            // Leaves enclose a one-pixel hole at 10. At 4 the leaf itself is visible.
            before[5] = 1f;
            float[] fallbackDepth = new float[WIDTH];
            Arrays.fill(fallbackDepth, 1f);
            depths(fallback, fallbackDepth);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, true, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0, depthOnly);
            for (int material = 0; material <= (depthOnly ? 2 : 0); material++) {
                // Water case at ~10 blocks, leaves at ~2.5, bed at ~42.
                float depth = material == 0 ? 0.995f : material == 1 ? GLASS : CLEAR;
                float frameBar = material == 0 ? 0.98f : 0.40f;
                before[9] = before[11] = before[3] = before[4] = frameBar;
                before[10] = material == 0 ? 0.999f : OPAQUE;
                float[] after = before.clone();
                if (material != 2) after[10] = depth;
                colors(hostColor, opaque);
                depths(hostDepth, before);
                composite.captureTerrainPreview(target, true);
                require(composite.checkpointLateRaster(target), "cutout over optics checkpoint");
                composite.captureDeferredTranslucency(target, false, false);
                int[] host = opaque.clone();
                if (!depthOnly) host[10] = HOST_BLEND;
                colors(hostColor, host);
                depths(hostDepth, after);
                if (depthOnly) glNamedFramebufferReadBuffer(fbo, GL_NONE);
                try {
                    composite.captureDeferredTranslucency(target, true, depthOnly);
                } finally {
                    glNamedFramebufferReadBuffer(fbo, GL_COLOR_ATTACHMENT0);
                }
                var mask = stack.mallocFloat(WIDTH * 4);
                for (int x = 0; x < WIDTH; x++) {
                    boolean behindFrame = x >= 3 && x <= 12;
                    mask.put(behindFrame ? depth : 1f).put(behindFrame ? material : 0).put(before[x]).put(1f);
                }
                glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask.flip());
                float[] rays = new float[rayWidth];
                Arrays.fill(rays, frameBar);
                // Pixel 4 (ray 2) misses into sky while adjacent ray 1 hits the frame.
                rays[2] = 1f;
                rays[1] = frameBar;
                depths(rtxDepth, rays);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, state, false), "cutout frame over optics draw");
                require(readColor(10) == RTX,
                        "enclosed cutout hole keeps RTX (material=" + material + ", depthOnly=" + depthOnly + ")");
                require(readColor(4) == RTX,
                        "foreground cutout bar recovers neighbor bar ray (material=" + material + ")");

                if (material == 0) {
                    // An unrelated closer hit does not match the surrounding leaves.
                    Arrays.fill(rays, 0.20f);
                    depths(rtxDepth, rays);
                    colors(hostColor, host);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            0, 0, null, true, true, state, false), "unmatched foreground draw");
                    require(readColor(10) == host[10], "unmatched foreground must not claim water");
                    Arrays.fill(rays, frameBar);
                    depths(rtxDepth, rays);
                }

                // A late host overlay over the enclosed cutout hole must still stay visible.
                int[] withOverlay = host.clone();
                withOverlay[10] = HOST_OVERLAY;
                colors(hostColor, withOverlay);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, state, false), "cutout hole late overlay draw");
                require(readColor(10) == HOST_OVERLAY,
                        "late overlay over enclosed cutout stays preserved (material=" + material + ")");
            }
            require(glGetError() == GL_NO_ERROR, "cutout frame over glass OpenGL error");
            System.out.println("PASS enclosed cutout over " + (depthOnly ? "depth-only water and glass" : "host-blended water"));
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback});
        }
    }


    private static void verifyRemixDepthHandoff() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8);
        int rayDepth = texture(GL_R32F);
        int reducedDepth = texture(GL_R32F, 11);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "native depth handoff framebuffer");
            glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, 0, 0);
            require(TerrainComposite.currentTarget(fbo, WIDTH, 1) == null, "detached depth is rejected");
            glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);

            int[] rasterColor = new int[WIDTH];
            int[] tracedColor = new int[WIDTH];
            float[] raster = new float[WIDTH];
            float[] traced = new float[WIDTH];
            Arrays.fill(rasterColor, HOST_BACKGROUND);
            Arrays.fill(tracedColor, RTX);
            Arrays.fill(raster, OPAQUE);
            float rayHit = OPAQUE - 0.001f;
            Arrays.fill(traced, rayHit);
            traced[2] = 0f;
            traced[3] = OPAQUE + 0.001f;
            colors(hostColor, rasterColor);
            colors(rayColor, tracedColor);
            depths(hostDepth, raster);
            depths(rayDepth, traced);
            composite.captureTerrainPreview(target, true);
            rasterColor[1] = HOST_OVERLAY;
            raster[1] = GLASS;
            colors(hostColor, rasterColor);
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "checkpoint before native depth handoff");

            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f,
                    false, 0, 0, null, true, true, null, false), "reference draw without depth handoff");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - OPAQUE) < 1e-6f, "default depth stays host-owned");

            colors(hostColor, rasterColor);
            glEnable(GL_DEPTH_TEST);
            glDepthMask(false);
            glDepthFunc(GL_GREATER);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f,
                    false, 0, 0, null, true, true, null, true), "native depth handoff");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - rayHit) < 1e-6f, "owned RTX depth is written");
            require(readColor(1) == HOST_OVERLAY && Math.abs(readDepth(1) - GLASS) < 1e-6f, "host foreground stays intact");
            require(readColor(2) == HOST_BACKGROUND && Math.abs(readDepth(2) - OPAQUE) < 1e-6f, "invalid RTX pixel stays host-owned");
            require(Math.abs(readDepth(3) - OPAQUE) < 1e-6f, "RTX depth cannot weaken existing occlusion");
            require(glIsEnabled(GL_DEPTH_TEST) && !glGetBoolean(GL_DEPTH_WRITEMASK)
                    && glGetInteger(GL_DEPTH_FUNC) == GL_GREATER, "depth state is restored after handoff");

            colors(hostColor, rasterColor);
            depths(hostDepth, raster);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f,
                    true, 0, 0, null, false, true, null, true), "early pass with downstream host depth reads");
            require(Math.abs(readDepth(0) - OPAQUE) < 1e-6f, "early handoff leaves downstream host depth intact");

            float[] reduced = new float[11];
            Arrays.fill(reduced, rayHit);
            depths(reducedDepth, reduced);
            colors(hostColor, rasterColor);
            depths(hostDepth, raster);
            require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f,
                    false, 0, 0, null, true, true, null, true), "reduced depth compatibility draw");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - OPAQUE) < 1e-6f,
                    "reduced resolution retains host depth");
            require(glGetError() == GL_NO_ERROR, "depth handoff OpenGL errors");
        } finally {
            glDepthFunc(GL_LESS);
            glDepthMask(true);
            glDisable(GL_DEPTH_TEST);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rayColor, rayDepth, reducedDepth});
        }
        System.out.println("RTX depth handoff: owned hit, host fallback, reduced resolution, and GL state verified");
    }

    private static float readDepth(int pixel) {
        try (var stack = stackPush()) {
            var depth = stack.mallocFloat(1);
            glReadPixels(pixel, 0, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            return depth.get(0);
        }
    }

    private static void verifyHandDepthRegions() {
        int fbo = glCreateFramebuffers();
        int host = texture(GL_RGBA8), depth = texture(GL_DEPTH_COMPONENT32F);
        int rays = texture(GL_RGBA8), shapes = texture(GL_R32F);
        int nativeZ = texture(GL_R32F), lowZ = texture(GL_R32F, 11);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, host, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            int[] background = new int[WIDTH], chest = new int[WIDTH], traced = new int[WIDTH];
            float[] terrain = new float[WIDTH], shape = new float[WIDTH], hand = new float[WIDTH];
            Arrays.fill(background, HOST_BACKGROUND);
            Arrays.fill(chest, HOST_OVERLAY);
            Arrays.fill(traced, RTX);
            Arrays.fill(terrain, OPAQUE);
            Arrays.fill(shape, 0.55f);
            depths(shapes, shape);
            // A mismatched shape must retain the host chest even in a verified region.
            // Read the asynchronous proof separately from checking final colors.
            for (boolean reduced : new boolean[]{false, true}) {
                int world = reduced ? lowZ : nativeZ;
                float[] z = new float[reduced ? 11 : WIDTH];
                float[] tests = {-0.08f, 0f, Float.NaN, -0.08f, -0.08f, -0.08f, -1.2f,
                        Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, 1.1f, -0.08f, -0.08f, -0.08f, -0.08f};
                for (int trial = 0; trial < tests.length; trial++) {
                    boolean owned = trial != 3;
                    boolean live = (trial & 1) == 0;
                    int x = live ? 0 : WIDTH - 1;
                    int other = WIDTH - 1 - x;
                    String label = "hand depth trial=" + trial + ", reduced=" + reduced;
                    Arrays.fill(z, OPAQUE);
                    z[live ? 0 : z.length - 1] = tests[trial];
                    if (trial == 10) z[z.length / 2] = -0.08f;
                    if (trial >= 12) {
                        // A hand hit crossing the near plane can land exactly on zero.
                        z[live ? 1 : z.length - 2] = 0f;
                        z[live ? 2 : z.length - 3] = 0.08f;
                    }
                    depths(world, z);
                    colors(rays, traced);
                    if (trial == 4) glTextureSubImage2D(rays, 0, x, 0, 1, 1,
                            GL_RGBA, GL_FLOAT, stack.floats(1f, 0f, 0f, 0f));
                    colors(host, background);
                    depths(depth, terrain);
                    composite.captureTerrainPreview(target, true);
                    colors(host, chest);
                    depths(depth, shape);
                    require(composite.checkpointLateRaster(target), label);
                    require(composite.checkpointBeforeHand(target), label);
                    Arrays.fill(hand, 1f);
                    if (trial != 5) hand[x] = 0.25f;
                    if (trial == 12) Arrays.fill(hand, 0, 4, 0.25f);
                    depths(depth, hand);
                    composite.markHandDrawn();
                    composite.setNativeHandOwned(owned);
                    var proof = new FramePathStats(1);
                    composite.frameStats(proof);
                    for (int draw = 0; draw < 2; draw++) {
                        colors(host, chest);
                        require(composite.drawTerrain(target, rays, world, 0.05f, 256f, false,
                                shapes, 0, null, true, true, null, false, TerrainComposite.WorldOutput.DIRECT_IF_COVERED,
                                live ? LIVE : TerrainComposite.RasterAccess.COPIES, true), label);
                        glFinish(); // test only: the second draw collects the previous proof
                    }
                    boolean local = TerrainComposite.NATIVE_HAND_REGIONS && (trial == 0 || trial == 11 || trial == 12);
                    require(readColor(other) == HOST_OVERLAY, "preserve unmatched shape " + label);
                    String result = !owned || !TerrainComposite.NATIVE_HAND_REGIONS ? " lateReject=1 "
                            : local ? " handVerifiedGroups=1 " : " handInvalid=1 ";
                    require(proof.status().contains(result), label + " " + proof.status());
                    require(readColor(live ? 4 : WIDTH - 4) == HOST_OVERLAY, "hand group " + label);
                    require(readDepth(x) == hand[x] && readDepth(other) == 1f, "hand depth unchanged " + label);
                    if (local) require(readColor(x) == RTX, "owned hand retained " + label);
                }
            }
            require(glGetError() == GL_NO_ERROR, "hand regions GL error");
            System.out.println("PASS native hand depth regions, fail-closed rays and alpha, enabled="
                    + TerrainComposite.NATIVE_HAND_REGIONS);
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {host, depth, rays, shapes, nativeZ, lowZ});
        }
    }

    private static void verifyHandOwnership() {
        int fbo = glCreateFramebuffers();
        int host = texture(GL_RGBA8), depth = texture(GL_DEPTH_COMPONENT32F);
        int rays = texture(GL_RGBA8), reduced = texture(GL_R32F, 11);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, host, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "hand framebuffer");
            int[] background = new int[WIDTH], ray = new int[WIDTH];
            float[] worldDepth = new float[WIDTH], handDepth = new float[WIDTH], low = new float[11];
            Arrays.fill(ray, RTX);
            Arrays.fill(worldDepth, OPAQUE);
            Arrays.fill(handDepth, 1f);
            handDepth[2] = 0.25f;
            // The second tile has no RGBA changes. A depth-only hand in that
            // tile still wins, independently of the colour-only hand in tile 0.
            handDepth[WIDTH - 2] = 0.5f;
            Arrays.fill(low, 0.4f);
            depths(reduced, low);
            for (int trial = 0; trial < 16; trial++) {
                boolean invalid = (trial & 1) != 0;
                boolean nativeHand = (trial & 2) != 0;
                boolean live = (trial & 4) != 0;
                boolean direct = (trial & 8) != 0;
                var output = direct ? TerrainComposite.WorldOutput.DIRECT_IF_COVERED : TerrainComposite.WorldOutput.CHECK_ALPHA;
                var access = live ? LIVE : TerrainComposite.RasterAccess.COPIES;
                String label = output + " " + access + " native=" + nativeHand + " invalid=" + invalid;
                // Prime the second tile with a different color in the preceding full copy.
                // Sparse frames must compare this unchanged tile against the current reference.
                Arrays.fill(background, HOST_BACKGROUND);
                if (!live) background[WIDTH - 1] = HOST_BLEND;
                colors(host, background);
                depths(depth, worldDepth);
                colors(rays, ray);
                if (invalid) glTextureSubImage2D(rays, 0, 1, 0, 1, 1, GL_RGBA, GL_FLOAT, new float[] {1, 0, 0, 0});
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "late checkpoint " + label);
                require(!composite.isNativeHandOwned(), "stale hand ownership " + label);
                require(composite.checkpointBeforeHand(target), "hand checkpoint " + label);
                background[1] = HOST_OVERLAY;
                colors(host, background);
                depths(depth, handDepth);
                composite.markHandDrawn();
                composite.setNativeHandOwned(nativeHand);
                var stats = new FramePathStats(1);
                composite.frameStats(stats);
                require(composite.drawTerrain(target, rays, reduced, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, output, access, false), "draw " + label);
                require(readColor(1) == (nativeHand && !invalid ? RTX : HOST_OVERLAY), "color-only hand " + label);
                require(readColor(2) == (nativeHand ? RTX : HOST_BACKGROUND), "depth-only hand " + label);
                require(Math.abs(readDepth(2) - 0.25f) < 1e-5f, "hand depth " + label);
                require(readColor(WIDTH - 2) == (nativeHand ? RTX : HOST_BACKGROUND), "same-color tile " + label);
                require(readColor(WIDTH - 1) == RTX, "unchanged world mistaken for hand " + label);
                boolean isolated = direct && nativeHand && TerrainComposite.NATIVE_HAND_REGIONS;
                require(stats.status().contains(" handChecks=" + (isolated ? 1 : 0) + " "), label + stats.status());
                require(stats.status().contains("borrowedHandDepth=" + (live && BORROW_DEPTH ? 1 : 0)), stats.status());
                require(glGetError() == GL_NO_ERROR, "hand GL error " + label);
            }
            System.out.println("PASS hand ownership, stale tiles, reduced depth and invalid alpha (16 cases)");
            // No shape or optics mask. Only the hand experiment may localise
            // a negative ray, and an unrelated late colour must still veto its tile.
            Arrays.fill(background, HOST_BACKGROUND);
            Arrays.fill(handDepth, 1f);
            handDepth[0] = 0.25f;
            low[0] = -0.08f;
            colors(rays, ray);
            for (int trial = 0; trial < 3; trial++) {
                low[low.length - 1] = trial == 2 ? -0.08f : 0.4f;
                depths(reduced, low);
                colors(host, background);
                depths(depth, worldDepth);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                if (trial == 1) {
                    background[WIDTH - 1] = HOST_OVERLAY;
                    colors(host, background);
                    background[WIDTH - 1] = HOST_BACKGROUND;
                }
                require(composite.checkpointLateRaster(target), "plain late");
                colors(host, background);
                require(composite.checkpointBeforeHand(target), "plain hand");
                depths(depth, handDepth);
                composite.markHandDrawn();
                composite.setNativeHandOwned(true);
                var stats = new FramePathStats(1);
                composite.frameStats(stats);
                for (int draw = 0; draw < 2; draw++) {
                    colors(host, background);
                    require(composite.drawTerrain(target, rays, reduced, 0.05f, 256f, false, 0, 0, null,
                            true, true, null, false, TerrainComposite.WorldOutput.DIRECT_IF_COVERED,
                            LIVE, false), "plain hand draw");
                    glFinish(); // Read the preceding proof only in this fixture.
                }
                String expected = !TerrainComposite.NATIVE_HAND_REGIONS ? " lateReject=1 "
                        : trial == 2 ? " handInvalid=1 " : " handVerifiedGroups=" + (1 - trial) + " ";
                require(stats.status().contains(expected), "plain hand " + trial + " " + stats.status());
                require(readColor(0) == RTX && readDepth(0) == 0.25f, "plain hand output");
                require(readColor(WIDTH - 1) == (trial == 0 ? RTX : HOST_BACKGROUND),
                        "plain hand late/invalid " + trial);
            }
            require(glGetError() == GL_NO_ERROR, "plain hand proof GL error");
            System.out.println("PASS plain native hand, missing shape mask, late colour and unmatched negative depth");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {host, depth, rays, reduced});
        }
    }

    private static void verifyDirectFrameOutput() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8);
        int rayDepth = texture(GL_R32F);
        int reducedDepth = texture(GL_R32F, 11);
        int sky = texture(GL_RGBA8);
        int indexed = glCreateBuffers();
        int generic = glCreateBuffers();
        glNamedBufferStorage(indexed, 256, 0);
        glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 0, indexed, 128, 64);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, generic);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>()); var stack = stackPush()) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "whole-frame output framebuffer");
            int[] host = new int[WIDTH];
            int[] rtx = new int[WIDTH];
            float[] raster = new float[WIDTH];
            float[] traced = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(raster, OPAQUE);
            Arrays.fill(traced, 0.4f);
            colors(hostColor, host);
            depths(hostDepth, raster);
            colors(rayColor, rtx);
            depths(rayDepth, traced);
            composite.captureTerrainPreview(target);
            require(composite.checkpointLateRaster(target), "direct frame checkpoint");

            var direct = TerrainComposite.WorldOutput.DIRECT_IF_COVERED;
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "whole-frame compositor draw");
            require(readColor(0) == RTX && readColor(WIDTH - 1) == RTX && Math.abs(readDepth(0) - 0.4f) < 1e-6f,
                    "whole-frame output copies native RGB and depth even across raster depth differences");
            require(glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING) == generic
                    && glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 0) == indexed
                    && glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, 0) == 128
                    && glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, 0) == 64, "proof restores the host buffer range");

            for (var preview : new TerrainComposite.TerrainPreview[] {
                    TerrainComposite.TerrainPreview.COVERED_WITH_COLOR, TerrainComposite.TerrainPreview.DEPTH_ONLY}) {
                colors(hostColor, host);
                depths(hostDepth, raster);
                traced[0] = 1f;
                depths(rayDepth, traced);
                composite.discardTerrainPreview();
                composite.markDistantTerrain(target);
                composite.captureTerrainPreview(target, preview);
                require(composite.checkpointLateRaster(target), "miss checkpoint");
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, null, false, direct), "host solid, ray sky");
                require(Math.abs(readDepth(0) - OPAQUE) < 1e-6f && readColor(1) == RTX
                        && readColor(0) == (preview == TerrainComposite.TerrainPreview.DEPTH_ONLY ? RTX : HOST_BACKGROUND),
                        "sky miss preserves wall depth and available host color " + preview);
            }
            composite.discardTerrainPreview();
            traced[0] = 0.4f;
            depths(rayDepth, traced);
            colors(hostColor, host);
            depths(hostDepth, raster);
            composite.captureTerrainPreview(target);
            require(composite.checkpointLateRaster(target), "restore direct checkpoint");
            // The same distant opaque surface must keep its fog when switching output modes.
            glClearTexImage(sky, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
            float near = 0.05f, far = 256f;
            float distant = (far - far * near / 96f) / (far - near);
            Arrays.fill(raster, distant);
            Arrays.fill(traced, distant);
            depths(hostDepth, raster);
            depths(rayDepth, traced);
            colors(hostColor, host);
            composite.captureTerrainPreview(target);
            composite.setProjection(70f, 1f);
            composite.setAerialPerspective(com.nvidia.rtxremix.CameraInfoParameterizedEXT.builder()
                    .forward(0, 0, 1).right(1, 0, 0).up(0, 1, 0).build(), sky, 0.025f);
            require(composite.checkpointLateRaster(target), "fog checkpoint");
            require(composite.drawTerrain(target, rayColor, rayDepth, near, far, false, 0, 0, null,
                    true, true, null, false, direct), "fog direct");
            int directFog = readColor(WIDTH / 2);
            colors(hostColor, host);
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "fog hybrid checkpoint");
            require(composite.drawTerrain(target, rayColor, rayDepth, near, far, false, 0, 0, null,
                    true, true, null, false, TerrainComposite.WorldOutput.CHECK_ALPHA), "fog hybrid");
            require(directFog != RTX && directFog != HOST_BACKGROUND && directFog == readColor(WIDTH / 2),
                    "direct and hybrid produce the same fogged color");
            composite.setAerialPerspective(null, 0, 0f);
            Arrays.fill(raster, OPAQUE);
            Arrays.fill(traced, 0.4f);
            depths(hostDepth, raster);
            depths(rayDepth, traced);
            colors(hostColor, host);
            composite.captureTerrainPreview(target);

            host[1] = HOST_OVERLAY;
            colors(hostColor, host);
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "checkpoint including a color-only entity");
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "color overlay fallback draw");
            require(readColor(1) == HOST_OVERLAY && readColor(0) == HOST_BACKGROUND,
                    "a color-only host overlay prevents full output across the whole frame");

            host[1] = HOST_BACKGROUND;
            raster[1] = GLASS;
            colors(hostColor, host);
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "checkpoint including unowned depth");
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "depth-only overlay fallback draw");
            require(Math.abs(readDepth(1) - GLASS) < 1e-6f && readColor(0) == HOST_BACKGROUND,
                    "unowned depth also prevents whole-frame output");

            raster[1] = OPAQUE;
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "checkpoint with covered terrain again");
            glClearTexSubImage(rayColor, 0, 1, 0, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(1f, 0f, 0f, 0f));
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "unwritten native output fallback draw");
            require(readColor(0) == HOST_BACKGROUND && readColor(1) == HOST_BACKGROUND,
                    "an unwritten pixel rejects direct output and preserves the host pixel");

            colors(rayColor, rtx);
            float[] reduced = new float[11];
            Arrays.fill(reduced, 0.4f);
            depths(reducedDepth, reduced);
            require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "unmatched-size fallback draw");
            require(readColor(0) == HOST_BACKGROUND && Math.abs(readDepth(0) - OPAQUE) < 1e-6f,
                    "lower-resolution primary depth is never broadcast to the whole frame");

            // Verified DEPTH_ONLY terrain under DLSS (reduced-resolution primary depth, full-res RTX color):
            // outputs full-res RTX color while keeping full-res host depth and preserving held first-person hand.
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(raster, OPAQUE);
            raster[WIDTH - 1] = 1.0f; // Sky pixel
            colors(hostColor, host);
            depths(hostDepth, raster);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            require(composite.checkpointLateRaster(target), "DLSS direct checkpoint");
            require(composite.checkpointBeforeHand(target), "DLSS hand checkpoint");
            // Minecraft clears the depth buffer before rendering the first-person hand.
            Arrays.fill(raster, 1.0f);
            host[1] = HOST_OVERLAY; // Held sword pixel drawn after before-hand checkpoint
            raster[1] = 0.25f;
            colors(hostColor, host);
            depths(hostDepth, raster);
            composite.markHandDrawn();
            reduced[10] = 1.0f; // Sky miss on reduced depth
            depths(reducedDepth, reduced);
            // Pixel 2 has the background color. Only the actual hand depth can protect it.
            raster[2] = 0.2f;
            depths(hostDepth, raster);
            var handStats = new FramePathStats();
            composite.frameStats(handStats);
            int previousSampler = glGetIntegeri(GL_SAMPLER_BINDING, 9);
            int hostSampler = glCreateSamplers();
            try {
                glSamplerParameteri(hostSampler, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_REF_TO_TEXTURE);
                glSamplerParameteri(hostSampler, GL_TEXTURE_COMPARE_FUNC, GL_NEVER);
                glBindSampler(9, hostSampler);
                require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, direct, true), "DLSS direct output with held hand");
                require(glGetIntegeri(GL_SAMPLER_BINDING, 9) == hostSampler
                        && glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == fbo, "restore original hand sampler and FBO");
            } finally {
                glBindSampler(9, previousSampler);
                glDeleteSamplers(hostSampler);
            }
            require(handStats.status().contains(BORROW_DEPTH ? "handDepthCopies=0 borrowedHandDepth=1"
                    : "handDepthCopies=1 borrowedHandDepth=0"), "hand depth source: " + handStats.status());
            require(readColor(2) == HOST_BACKGROUND && Math.abs(readDepth(2) - 0.2f) < 1e-6f,
                    "hand depth protects pixels with unchanged RGB");
            require(composite.weatherWorldDepth() != hostDepth
                    && Math.abs(readMaskDepth(composite.weatherWorldDepth()) - OPAQUE) < 1e-6f,
                    "hand clear cannot replace the weather or proof world depth");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - 1.0f) < 1e-6f,
                    "DLSS direct output writes full-res RTX color without overwriting host depth");
            require(readColor(1) == HOST_OVERLAY && Math.abs(readDepth(1) - 0.25f) < 1e-6f,
                    "DLSS direct output preserves the held first-person hand");
            require(readColor(WIDTH - 1) == HOST_BACKGROUND,
                    "DLSS direct output preserves host sky pixels");
            int fallbackWeather = composite.weatherHostColor();
            require(fallbackWeather != 0 && readTextureColor(fallbackWeather, WIDTH - 1) == HOST_BACKGROUND,
                    "rain retains the host sky on the fallback path");
            composite.setNativeRtxSky(true);
            try {
                colors(hostColor, host);
                depths(hostDepth, raster);
                require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, direct), "native sky with DLSS and a late hand");
                require(handStats.status().contains(BORROW_DEPTH ? "handDepthCopies=1 borrowedHandDepth=1"
                        : "handDepthCopies=2 borrowedHandDepth=0"), "explicitly disabled hand borrowing falls back");
                require(readColor(2) == HOST_BACKGROUND, "copied hand depth also protects unchanged RGB");
                require(readColor(WIDTH - 1) == RTX && readDepth(WIDTH - 1) == 1f,
                        "native sky uses full-resolution color and far depth on a reduced-depth miss");
                int nativeWeather = composite.weatherHostColor();
                require(nativeWeather != 0 && readTextureColor(nativeWeather, WIDTH - 1) == RTX
                        && readTextureColor(nativeWeather, 1) == HOST_OVERLAY,
                        "native sky rain samples the completed composite instead of the old raster sky");
                require(readColor(1) == HOST_OVERLAY && Math.abs(readDepth(1) - 0.25f) < 1e-6f,
                        "native sky preserves the first-person hand");
            } finally {
                composite.setNativeRtxSky(false);
                composite.frameStats(null);
            }
            composite.discardLateRasterCheckpoint();

            // Also verify DLSS direct output without hand keeps exact full-res terrain depth untouched.
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(raster, OPAQUE);
            raster[WIDTH - 1] = 1.0f;
            colors(hostColor, host);
            depths(hostDepth, raster);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            require(composite.checkpointLateRaster(target), "DLSS direct no-hand checkpoint");
            require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "DLSS direct output without hand");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - OPAQUE) < 1e-6f,
                    "DLSS direct output writes full-res RTX color and keeps full-res terrain depth");
            require(readColor(WIDTH - 1) == HOST_BACKGROUND,
                    "DLSS direct output preserves host sky without hand");

            String key = "rtxremix.gtnh.experimentalUpstreamColor";
            String previous = System.setProperty(key, "true");
            try {
                colors(hostColor, host);
                depths(hostDepth, raster);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "upstream overlay checkpoint");
                require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, direct), "upstream overlay draw");
                require(readColor(WIDTH - 1) == RTX && readDepth(WIDTH - 1) == 1.0f,
                        "upstream overlay includes dome color while retaining host sky depth");
            } finally {
                if (previous == null) System.clearProperty(key);
                else System.setProperty(key, previous);
            }

            // Extended Remix far plane (2048m vs host 256m) must trace distant DH mountains at 600m
            // without breaking near host terrain depth matching or overwriting host depth.
            int dhColor = texture(GL_RGBA8), dhDepth = texture(GL_R32F);
            try {
                float dhNear = 0.05f, hostFar = 256f, remixFar = 2048f;
                float nearHostDepth = (hostFar - hostFar * dhNear / 40f) / (hostFar - dhNear);
                float nearRemixDepth = (remixFar - remixFar * dhNear / 40f) / (remixFar - dhNear);
                float mountainRemixDepth = (remixFar - remixFar * dhNear / 600f) / (remixFar - dhNear);
                Arrays.fill(host, HOST_BACKGROUND);
                Arrays.fill(raster, nearHostDepth);
                raster[WIDTH - 3] = 1.0f; // Distant DH mountain at 600m (beyond host 256m far plane)
                raster[WIDTH - 1] = 1.0f; // Open sky
                colors(hostColor, host);
                depths(hostDepth, raster);
                composite.markDistantTerrain(target);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "extended far DH checkpoint");
                int[] lodTint = new int[WIDTH];
                Arrays.fill(lodTint, HOST_BLEND);
                colors(dhColor, lodTint);
                float[] lodD = new float[WIDTH];
                lodD[WIDTH - 3] = 1f / 600f; // lodViewDepth = 1.0 / (1/600 + 0) = 600m
                depths(dhDepth, lodD);
                composite.distantDepth(dhDepth, 0f, 1f, true);
                composite.distantColor(dhColor);
                composite.distantLayers(CameraInfoParameterizedEXT.builder().forward(0, 0, 1)
                        .right(1, 0, 0).up(0, 1, 0).build(), 160f, 0, -0.5f, 1, 0);
                composite.distantRtx(160f, 0f, 0f, -1L, -1L);
                composite.setRemixFarPlane(remixFar);
                Arrays.fill(reduced, nearRemixDepth);
                reduced[9] = mountainRemixDepth; // Maps to pixel WIDTH - 3 (18.5/21 * 11 = 9.69)
                reduced[10] = 1.0f;              // Maps to pixel WIDTH - 1 (sky)
                depths(reducedDepth, reduced);
                require(composite.drawTerrain(target, rayColor, reducedDepth, dhNear, hostFar, false, 0, 0, null,
                        true, true, null, false, direct), "extended Remix far plane DH direct output");
                require(readColor(0) == RTX && Math.abs(readDepth(0) - nearHostDepth) < 1e-6f,
                        "extended Remix far plane keeps near terrain RTX and exact host depth");
                require(readColor(WIDTH - 3) == RTX,
                        "distant DH mountain at 600m beyond host far plane stays RTX-lit");
                require(readColor(WIDTH - 1) == HOST_BACKGROUND,
                        "open sky stays host sky under extended Remix far plane");
                int wetMask = texture(GL_R32F);
                try {
                    composite.setNativeRtxSky(true);
                    colors(hostColor, host);
                    depths(hostDepth, raster);
                    // Simulate DH Pass 1 transparent copy clearing sky alpha to 0 while keeping RGB identical.
                    try (var alphaStack = stackPush()) {
                        var skyZeroAlpha = alphaStack.bytes((byte) ((HOST_BACKGROUND >> 16) & 0xFF),
                                (byte) ((HOST_BACKGROUND >> 8) & 0xFF), (byte) (HOST_BACKGROUND & 0xFF), (byte) 0);
                        glTextureSubImage2D(hostColor, 0, WIDTH - 1, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, skyZeroAlpha);
                    }
                    require(composite.drawTerrain(target, rayColor, reducedDepth, dhNear, hostFar, false, 0, 0, null,
                                    true, true, null, false, direct)
                                    && readColor(WIDTH - 1) == RTX && readDepth(WIDTH - 1) == 1f
                                    && readColor(WIDTH - 3) == RTX && readColor(0) == RTX,
                            "native sky and DH terrain retain their own depths under DLSS even when DH clears sky alpha");
                    int dhWeather = composite.weatherHostColor();
                    require(dhWeather != 0 && readTextureColor(dhWeather, WIDTH - 1) == RTX
                            && readTextureColor(dhWeather, WIDTH - 3) == RTX,
                            "DH rain refraction samples the completed composited sky and DH terrain");
                    float[] wetDepth = new float[WIDTH];
                    Arrays.fill(wetDepth, 1f);
                    wetDepth[WIDTH - 3] = (remixFar - remixFar / 600f) / (remixFar - 1f);
                    depths(wetMask, wetDepth);
                    composite.distantWater(wetMask, CameraInfoParameterizedEXT.builder().forward(0,-0.6f,0.8f)
                            .right(1,0,0).up(0,0.8f,0.6f).build(), 0f, 1f);
                    for (int frame = 0; frame < 12; frame++) {
                        composite.setNativeRtxSky(frame >= 6);
                        reduced[9] = frame % 2 == 0 ? 1f : (remixFar - remixFar * dhNear / 640f) / (remixFar - dhNear);
                        depths(reducedDepth, reduced);
                        colors(hostColor, host);
                        depths(hostDepth, raster);
                        require(composite.drawTerrain(target, rayColor, reducedDepth, dhNear, hostFar, false, 0, 0, null,
                                true, true, null, false, direct) && readColor(WIDTH - 3) == RTX
                                && readDepth(WIDTH - 3) == 1f, "DH water keeps RTX across sky and riverbed rays");
                    }
                    composite.distantWater(0, CameraInfoParameterizedEXT.builder().build(), 0f, 0f);
                } finally {
                    composite.setNativeRtxSky(false);
                    glDeleteTextures(wetMask);
                }
                Arrays.fill(raster, nearHostDepth);
                float[] nativeHits = new float[WIDTH];
                Arrays.fill(nativeHits, nearRemixDepth);
                nativeHits[0] = mountainRemixDepth;
                depths(rayDepth, nativeHits);
                Arrays.fill(lodD, 1f / 40f);
                depths(dhDepth, lodD);
                composite.distantLayers(CameraInfoParameterizedEXT.builder().forward(0, 0, 1)
                        .right(1, 0, 0).up(0, 1, 0).build(), 40f, 0, -1, 0, 0);
                for (long land : new long[]{1L, -1L}) {
                    colors(hostColor, host);
                    depths(hostDepth, raster);
                    composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
                    require(composite.checkpointLateRaster(target), "native rim checkpoint");
                    composite.distantRtx(40f, 0f, 0f, land, -1L);
                    require(composite.drawTerrain(target, rayColor, rayDepth, dhNear, hostFar, false, 0, 0, null,
                            true, true, null, false, direct), "native land seam");
                    require(readColor(0) == HOST_BACKGROUND && Math.abs(readDepth(0) - nearHostDepth) < 1e-6f,
                            "beyond-far ray must not clear host wall");
                    require(readColor(WIDTH / 2) == (land == -1L ? RTX : HOST_BLEND),
                            "direct land transition follows local geometry independently of water");
                }
                depths(rayDepth, traced);
            } finally {
                glDeleteTextures(new int[]{dhColor, dhDepth});
            }
            composite.discardTerrainPreview();
            composite.discardLateRasterCheckpoint();
            Arrays.fill(raster, OPAQUE);
            Arrays.fill(reduced, 0.4f);
            depths(reducedDepth, reduced);

            // Native resolution. Toggle a color-only animation that rejects the whole-frame proof.
            for (int frame = 0; frame < 32; frame++) {
                host[1] = HOST_BACKGROUND;
                colors(hostColor, host);
                depths(hostDepth, raster);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
                boolean overlay = (frame & 1) != 0;
                if (overlay) {
                    host[1] = HOST_OVERLAY;
                    colors(hostColor, host);
                }
                require(composite.checkpointLateRaster(target), "animation checkpoint");
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, direct), "native animation draw");
                require(readColor(0) == RTX && readColor(1) == (overlay ? HOST_OVERLAY : RTX),
                        "only the animated pixel changes when direct output falls back");
                require(Math.abs(readDepth(0) - (overlay ? OPAQUE : 0.4f)) < 1e-6f,
                        "the whole-frame proof still controls depth writes");
            }
            require(glGetError() == GL_NO_ERROR, "whole-frame compositor OpenGL state");
        } finally {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, 0);
            glDeleteBuffers(indexed);
            glDeleteBuffers(generic);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rayColor, rayDepth, reducedDepth, sky});
        }
        System.out.println("PASS whole-frame RTX color/depth, fog parity, same-frame fallbacks and asynchronous output counts");
    }

    private static void verifyHostColorTiles() throws ReflectiveOperationException {
        int width = 35, height = 19; // Six tiles with partial groups on both axes.
        int fbo = glCreateFramebuffers();
        int host = texture(GL_RGBA8, width, height), depth = texture(GL_DEPTH_COMPONENT32F, width, height);
        int rays = texture(GL_RGBA8, width, height), traced = texture(GL_R32F, 18, 10);
        int foreign = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, host, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, width, height);
        var previous = ImageBinding.read(0);
        glBindImageTexture(0, foreign, 0, false, 0, GL_READ_WRITE, GL_R32F);
        var binding = ImageBinding.read(0);
        boolean sparse = TerrainComposite.SPARSE_HOST_COLOR && BORROW_DEPTH;
        var field = TerrainComposite.class.getDeclaredField("rasterColor");
        field.setAccessible(true);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, width, height);
            var stats = new FramePathStats(1);
            composite.frameStats(stats);
            glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexImage(traced, 0, GL_RED, GL_FLOAT, stack.floats(OPAQUE));
            var red = stack.floats(1f, 0f, 0f, 1f);
            var blue = stack.floats(0f, 0f, 1f, 1f);
            var green = stack.floats(0f, 1f, 0f, 1f);
            glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, red);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            require(composite.checkpointLateRaster(target), "tile color checkpoint");
            for (int trial = 0; trial < 6; trial++) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, red);
                glClearTexImage(rays, 0, GL_RGBA, GL_FLOAT, green);
                if (trial >= 1 && trial <= 3) {
                    glTextureSubImage2D(host, 0, 16, 0, 1, 1, GL_RGBA, GL_FLOAT, blue);
                    if (trial == 2) glTextureSubImage2D(host, 0, 34, 18, 1, 1, GL_RGBA, GL_FLOAT,
                            stack.floats(1f, 0f, 0f, 0.5f));
                    if (trial == 3) glTextureSubImage2D(rays, 0, 0, height - 1, 1, 1, GL_RGBA, GL_FLOAT,
                            stack.floats(0f, 1f, 0f, 0f));
                }
                if (trial == 5) glTextureParameteri(host, GL_TEXTURE_SWIZZLE_R, GL_BLUE);
                if (trial > 0) glClearTexImage(field.getInt(composite), 0, GL_RGBA, GL_FLOAT, green);
                require(composite.drawTerrain(target, rays, traced, 0.05f, 256f, false, 0, 0, null, true, true,
                        null, false, TerrainComposite.WorldOutput.DIRECT_IF_COVERED,
                        trial == 4 ? TerrainComposite.RasterAccess.COPIES : LIVE, false), "tile draw");
                require(binding.equals(ImageBinding.read(0)), "foreign image unit restored");
                if (trial <= 3 && trial > 0) {
                    require(readColor(16) == 0x0000ff, "late overlay at group boundary " + trial);
                    if (trial == 3) require(readColor(0) == 0xff0000, "unwritten ray preserves unrelated tile");
                } else {
                    require(readColor(0) == 0x00ff00, "full direct without overlays " + trial);
                }
                if (trial == 0) continue;
                int saved = field.getInt(composite);
                var data = stack.malloc(width * height * 4);
                glGetTextureImage(saved, 0, GL_RGBA, GL_UNSIGNED_BYTE, data);
                int stored = 0;
                for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                    boolean changed = x >= 16 && x < 32 && y < 16 && trial <= 3;
                    boolean alpha = x >= 32 && y >= 16 && trial == 2;
                    boolean written = !sparse || trial >= 4 || changed || alpha;
                    int pos = (y * width + x) * 4;
                    boolean wasGreen = data.get(pos + 1) == (byte) 255;
                    if (!wasGreen) stored++;
                    require(written != wasGreen, "unexpected color write or stale tile " + trial);
                    if (alpha && x == 34 && y == 18) require((data.get(pos + 3) & 255) == 128, "alpha-only change");
                }
                if (trial == 1) require(stored == (sparse ? 256 : width * height), "single changed tile");
                if (trial == 2) require(stored == (sparse ? 265 : width * height), "partial alpha-only tile");
                if (trial == 4) require(composite.weatherHostColor() == saved, "weather has full host snapshot");
            }
            if (sparse) require(stats.status().contains("finalColorCopies=2 tiledColorFrames=4"), stats.status());
            require(glGetError() == GL_NO_ERROR, "sparse host color OpenGL error");
            System.out.println("PASS color tiles, late overlay, alpha, invalid ray, image state and weather sparse=" + sparse);
        } finally {
            previous.restore(0);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {host, depth, rays, traced, foreign});
        }
    }

    private static void verifyDirectRegionsAfterResize() {
        int fbo = glCreateFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        int read = glCreateFramebuffers(), sentinel = texture(GL_RGBA8, 2, 2);
        int[] scissor = new int[4];
        glGetIntegerv(GL_SCISSOR_BOX, scissor);
        boolean scissorTest = glIsEnabled(GL_SCISSOR_TEST);
        try {
            glNamedFramebufferTexture(read, GL_COLOR_ATTACHMENT0, sentinel, 0);
            glClearTexImage(sentinel, 0, GL_RGBA, GL_FLOAT, new float[]{0f, 0f, 1f, 1f});
            verifyResizeSequence(fbo, fbo, new int[][]{{17, 17}, {33, 33}, {49, 17}, {17, 17}});
            // Recreate the compositor on the same host FBO, then resize only one axis
            // at a time with another mod's read FBO and a non-default viewport.
            verifyResizeSequence(fbo, read, new int[][]{{17, 17}, {17, 38}, {52, 38}, {52, 17}, {17, 17}});
            require(readColor(1, 1) == 0x0000ff, "foreign read framebuffer untouched");
            require(glGetError() == GL_NO_ERROR, "regional proof resize state");
        } finally {
            glScissor(scissor[0], scissor[1], scissor[2], scissor[3]);
            if (scissorTest) glEnable(GL_SCISSOR_TEST); else glDisable(GL_SCISSOR_TEST);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteFramebuffers(read);
            glDeleteTextures(sentinel);
            glViewport(0, 0, WIDTH, 1);
        }
        System.out.println("PASS partial 16x16 groups across odd dimensions, growth and shrink");
        System.out.println("PASS compositor reload, single-axis resize, split read/draw FBO, scissor and viewport");
    }

    private static void verifyResizeSequence(int fbo, int read, int[][] sizes) {
        boolean regional = Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.regionalDirect", "true"));
        glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            for (int[] size : sizes) {
                int width = size[0], height = size[1];
                glDisable(GL_SCISSOR_TEST);
                int host = texture(GL_RGBA8, width, height);
                int depth = texture(GL_DEPTH_COMPONENT32F, width, height);
                int rayColor = texture(GL_RGBA8, width, height);
                int rayDepth = texture(GL_R32F, width, height);
                int shape = texture(GL_R32F, width, height);
                try {
                    glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, host, 0);
                    glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
                    glViewport(0, 0, width, height);
                    var target = TerrainComposite.currentTarget(fbo, width, height);
                    glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, new float[]{1f, 0f, 0f, 1f});
                    glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, new float[]{OPAQUE});
                    glClearTexImage(rayColor, 0, GL_RGBA, GL_FLOAT, new float[]{0f, 1f, 0f, 1f});
                    glClearTexImage(rayDepth, 0, GL_RED, GL_FLOAT, new float[]{OPAQUE});
                    composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                    glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, new float[]{0.55f});
                    glClearTexImage(shape, 0, GL_RED, GL_FLOAT, new float[]{0.55f});
                    glTextureSubImage2D(shape, 0, width - 1, height - 1, 1, 1, GL_RED, GL_FLOAT, new float[]{1f});
                    require(composite.checkpointLateRaster(target), "resized regional checkpoint");
                    if (read != fbo) {
                        glViewport(2, 1, 11, 13);
                        glScissor(3, 4, 8, 9);
                        glEnable(GL_SCISSOR_TEST);
                    }
                    require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                            shape, 0, null, true, true, null, false,
                            TerrainComposite.WorldOutput.DIRECT_IF_COVERED, LIVE, false), "resized region draw");
                    require(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == fbo
                            && glGetInteger(GL_READ_FRAMEBUFFER_BINDING) == read, "resized host FBO bindings " + width);
                    if (read != fbo) {
                        int[] box = new int[4];
                        glGetIntegerv(GL_VIEWPORT, box);
                        require(Arrays.equals(box, new int[]{2, 1, 11, 13}), "restored host viewport");
                        glGetIntegerv(GL_SCISSOR_BOX, box);
                        require(glIsEnabled(GL_SCISSOR_TEST) && Arrays.equals(box, new int[]{3, 4, 8, 9}),
                                "restored host scissor");
                    }
                    require(glGetNamedFramebufferAttachmentParameteri(fbo, GL_COLOR_ATTACHMENT0,
                            GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) == host
                            && glGetNamedFramebufferAttachmentParameteri(fbo, GL_DEPTH_ATTACHMENT,
                            GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) == depth, "resized host attachments " + width);
                    // One uncovered pixel invalidates its entire final (possibly partial) group.
                    int lastX = (width - 1) & ~15, lastY = (height - 1) & ~15;
                    try (var stack = stackPush()) {
                        var rgba = stack.malloc(width * height * 4);
                        if (read == fbo) glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
                        else glGetTextureImage(host, 0, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
                        for (int i = 0; i < width * height; i++) {
                            boolean unowned = i % width >= lastX && i / width >= lastY;
                            int expected = !regional || unowned ? 0xff0000 : 0x00ff00;
                            int rgb = Byte.toUnsignedInt(rgba.get(i * 4)) << 16
                                    | Byte.toUnsignedInt(rgba.get(i * 4 + 1)) << 8
                                    | Byte.toUnsignedInt(rgba.get(i * 4 + 2));
                            if (rgb != expected) throw new AssertionError("resize " + width + "x" + height + " at ("
                                    + (i % width) + "," + (i / width) + ") expected=" + Integer.toHexString(expected)
                                    + " actual=" + Integer.toHexString(rgb));
                        }
                    }
                } finally {
                    composite.discardTerrainPreview();
                    composite.discardLateRasterCheckpoint();
                    glDeleteTextures(new int[]{host, depth, rayColor, rayDepth, shape});
                }
            }
        }
    }

    /** Opt-in timing of the late draw only. Both snapshots are prepared outside each GL_TIME_ELAPSED query. */
    private static void timeOpaqueRegions() {
        int width = 2560, height = 1440, samples = 257;
        int fbo = glCreateFramebuffers();
        int host = texture(GL_RGBA8, width, height), depth = texture(GL_DEPTH_COMPONENT32F, width, height);
        int rays = texture(GL_RGBA8, width, height), traced = texture(GL_R32F, 1707, 960);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, host, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, width, height);
        float[] base = {0.6f, 0.2f, 0.5f, 1}, overlay = {0.9f, 0.8f, 0.7f, 1};
        glClearTexImage(rays, 0, GL_RGBA, GL_FLOAT, new float[]{0.1f, 0.95f, 0.5f, 1});
        glClearTexImage(traced, 0, GL_RED, GL_FLOAT, new float[]{0.4f});
        glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, new float[]{OPAQUE});
        int[] queries = new int[samples];
        glGenQueries(queries);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, width, height);
            require(target != null, "opaque timing framebuffer");
            for (int w : new int[]{0, 96, 512, 1280, 2304, width, 0, 96}) {
                int h = w >= 1280 ? height : w;
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, base);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                if (w > 0) glClearTexSubImage(host, 0, 0, 0, 0, w, h, 1, GL_RGBA, GL_FLOAT, overlay);
                require(composite.checkpointLateRaster(target), "opaque timing checkpoint");
                for (int i = -80; i < samples; i++) {
                    glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, base);
                    if (w > 0) glClearTexSubImage(host, 0, 0, 0, 0, w, h, 1, GL_RGBA, GL_FLOAT, overlay);
                    if (i >= 0) glBeginQuery(GL_TIME_ELAPSED, queries[i]);
                    boolean drawn;
                    try {
                        drawn = composite.drawTerrain(target, rays, traced, 0.05f, 256f, false,
                                0, 0, null, true, true, null, false,
                                TerrainComposite.WorldOutput.DIRECT_IF_COVERED, LIVE, false);
                    } finally {
                        if (i >= 0) glEndQuery(GL_TIME_ELAPSED);
                    }
                    require(drawn, "opaque timing draw");
                }
                long[] ns = new long[samples];
                for (int i = 0; i < samples; i++) ns[i] = glGetQueryObjectui64(queries[i], GL_QUERY_RESULT);
                Arrays.sort(ns);
                require(glGetError() == GL_NO_ERROR, "opaque timing GL state");
                System.out.printf("opaqueRegions=%b overlay=%dx%d n=%d p50/p95/p99 ns=%d/%d/%d%n",
                        TerrainComposite.OPAQUE_TERRAIN_REGIONS, w, h, samples, ns[128], ns[244], ns[254]);
            }
        } finally {
            glDeleteQueries(queries);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{host, depth, rays, traced});
        }
    }

    private static void verifyOpaqueRegions() {
        enum Trial { OVERLAY, DEPTH, TEMPORARY, BOTH, INVALID_ALPHA, INVALID_DEPTH, NATIVE, COLOR_PREVIEW, CLEAN }
        int fbo = glCreateFramebuffers();
        int host = texture(GL_RGBA8), depth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8), reduced = texture(GL_R32F, 11), full = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, host, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            int[] terrain = new int[WIDTH], rays = new int[WIDTH];
            float[] base = new float[WIDTH], traced = new float[WIDTH];
            Arrays.fill(terrain, HOST_BACKGROUND);
            Arrays.fill(rays, RTX);
            Arrays.fill(base, OPAQUE);
            Arrays.fill(traced, 0.4f);
            depths(full, traced);
            int left = 2, right = WIDTH - 2;
            for (var trial : Trial.values()) {
                colors(host, terrain);
                depths(depth, base);
                colors(rayColor, rays);
                float[] low = Arrays.copyOf(traced, 11);
                if (trial == Trial.INVALID_ALPHA) {
                    glTextureSubImage2D(rayColor, 0, 0, 0, 1, 1, GL_RGBA, GL_FLOAT, new float[]{1, 0, 0, 0});
                }
                if (trial == Trial.INVALID_DEPTH) low[0] = Float.NaN;
                depths(reduced, low);
                composite.captureTerrainPreview(target, trial == Trial.COLOR_PREVIEW
                        ? TerrainComposite.TerrainPreview.COVERED_WITH_COLOR : TerrainComposite.TerrainPreview.DEPTH_ONLY);
                int[] latest = terrain.clone();
                float[] finalDepth = base.clone();
                if (trial == Trial.DEPTH) finalDepth[left] = 0.66f;
                else if (trial != Trial.CLEAN) latest[left] = HOST_OVERLAY;
                colors(host, latest);
                depths(depth, finalDepth);
                require(composite.checkpointLateRaster(target), "opaque checkpoint " + trial);
                if (trial == Trial.TEMPORARY) latest[left] = HOST_BACKGROUND;
                if (trial == Trial.BOTH) latest[right] = HOST_BLEND;
                var stats = new FramePathStats(1);
                composite.frameStats(stats);
                for (int pass = 0; pass < 2; pass++) {
                    colors(host, latest);
                    depths(depth, finalDepth);
                    // Consume CLEAN's pending sample on a different path to check attribution.
                    boolean nativeDraw = trial == Trial.NATIVE || (trial == Trial.CLEAN && pass == 1);
                    require(composite.drawTerrain(target, rayColor, nativeDraw ? full : reduced,
                            0.05f, 256f, false, 0, 0, null, true, true, null, false,
                            TerrainComposite.WorldOutput.DIRECT_IF_COVERED, LIVE, false), "opaque draw " + trial);
                    if (latest[left] == HOST_OVERLAY) require(readColor(left) == HOST_OVERLAY, "overlay " + trial);
                    if (trial == Trial.BOTH) require(readColor(right) == HOST_BLEND, "second overlay");
                    boolean nativeWritten = nativeDraw && trial == Trial.CLEAN;
                    require(Math.abs(readDepth(left) - (nativeWritten ? 0.4f : finalDepth[left])) < 1e-6f,
                            "host depth " + trial);
                    require(Math.abs(readDepth(right) - (nativeWritten ? 0.4f : OPAQUE)) < 1e-6f,
                            "neighbor depth " + trial);
                    if (trial == Trial.OVERLAY || trial == Trial.DEPTH || trial == Trial.CLEAN) {
                        require(readColor(right) == RTX, "clean neighbor " + trial);
                    }
                }
                boolean regions = TerrainComposite.OPAQUE_TERRAIN_REGIONS;
                boolean partial = regions && (trial == Trial.OVERLAY || trial == Trial.DEPTH || trial == Trial.TEMPORARY);
                boolean clean = trial == Trial.CLEAN || (!regions && trial == Trial.TEMPORARY);
                String expected = partial ? "regionalSamples=1 directGroups=1 regionalGroups=2"
                        : clean ? "gpuProofLatePass=1 lateReject=0 regionalSamples=0"
                        : "gpuProofLatePass=0 lateReject=1 regionalSamples=0";
                require(stats.status().contains(expected), "opaque " + trial + " " + stats.status());
                boolean counted = trial != Trial.NATIVE && trial != Trial.COLOR_PREVIEW;
                String plain = "terrainChecks=" + (counted ? trial == Trial.CLEAN ? 1 : 2 : 0)
                        + " terrainFull=" + (clean ? 1 : 0) + " terrainPartial=" + (partial ? 1 : 0)
                        + " terrainReject=" + (counted && !clean && !partial ? 1 : 0)
                        + " terrainDirectGroups=" + (clean ? 2 : partial ? 1 : 0)
                        + " terrainGroups=" + (counted ? 2 : 0);
                require(stats.status().contains(plain), "opaque attribution " + trial + " " + stats.status());
            }
            require(glGetError() == GL_NO_ERROR, "opaque proof GL state");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{host, depth, rayColor, reduced, full});
        }
        System.out.println("PASS opaque DLSS regions, transient host changes and whole-frame invalidation");
    }

    private static void verifyMixedOpticsRegions() {
        int fbo = glCreateFramebuffers();
        int host = texture(GL_RGBA8), depth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8), rayDepth = texture(GL_R32F);
        int physical = texture(GL_RG32F), fallback = texture(GL_R32F), wider = texture(GL_R32F, WIDTH + 1, 1);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, host, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>()); var stack = stackPush()) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            int[] terrain = new int[WIDTH], rays = new int[WIDTH];
            Arrays.fill(terrain, HOST_BACKGROUND);
            Arrays.fill(rays, RTX);
            float[] baseDepth = new float[WIDTH], mask = new float[WIDTH];
            Arrays.fill(baseDepth, OPAQUE);
            depths(rayDepth, baseDepth);
            glClearTexImage(wider, 0, GL_RED, GL_FLOAT, new float[]{1f});
            var physicalMask = stack.mallocFloat(WIDTH * 2);
            int right = WIDTH - 2;
            String[] trials = {"covered right", "silent fallback", "silent glass", "invalid RTX",
                    "wrong mask extent", "late color", "late depth", "temporary entity", "no capture",
                    "legacy candidate", "unchanged host", "no fallback mask", "failed physical mask"};
            for (int step = 0; step < 2 * trials.length; step++) {
                // Alternate on the same compositor so a previous glass texture or proof cannot leak.
                int trial = step / 2;
                boolean onlyHost = (step & 1) != 0;
                if (onlyHost && (trial == 8 || trial >= 11)) continue;
                colors(host, terrain);
                depths(depth, baseDepth);
                colors(rayColor, rays);
                if (trial == 3) glTextureSubImage2D(rayColor, 0, 0, 0, 1, 1, GL_RGBA, GL_FLOAT,
                        new float[]{0f, 1f, 0f, 0f});
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                if (trial == 7) {
                    int[] temporary = terrain.clone();
                    temporary[right] = HOST_OVERLAY;
                    colors(host, temporary);
                }
                require(composite.checkpointLateRaster(target), "mixed optics checkpoint");
                colors(host, terrain);
                composite.captureDeferredTranslucency(target, false, false);
                int[] after = terrain.clone();
                float[] afterDepth = baseDepth.clone();
                after[2] = HOST_BLEND;
                afterDepth[2] = 0.55f;
                colors(host, after);
                depths(depth, afterDepth);
                composite.captureDeferredTranslucency(target, true, false);
                if (trial == 5) after[right] = HOST_OVERLAY;
                if (trial == 6) afterDepth[right] = 0.42f;
                Arrays.fill(mask, 1f);
                mask[2] = 0.55f;
                if (trial == 1) mask[right] = 0.91f;
                depths(fallback, mask);
                physicalMask.clear();
                for (int x = 0; x < WIDTH; x++) {
                    physicalMask.put(x == 4 || (trial == 2 && x == right) ? GLASS : 1f).put(1f);
                }
                glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RG, GL_FLOAT, physicalMask.flip());
                int fallbackMask = trial == 4 ? wider : trial == 11 ? 0 : fallback;
                var state = onlyHost ? TerrainComposite.DeferredTranslucency.hostRegions(fallbackMask)
                        : new TerrainComposite.DeferredTranslucency(trial == 12 ? 0 : physical,
                        fallbackMask, true, true, trial != 8,
                        new CameraInfoParameterizedEXT(), 0f, 0f, false);
                var mode = trial == 9 ? TerrainComposite.WorldOutput.DIRECT_IF_COVERED
                        : trial == 10 ? TerrainComposite.WorldOutput.DIRECT_UNCHANGED_HOST
                        : TerrainComposite.WorldOutput.DIRECT_OPAQUE_REGIONS;
                var stats = new FramePathStats(1);
                composite.frameStats(stats);
                for (int pass = 0; pass < 2; pass++) {
                    colors(host, after);
                    depths(depth, afterDepth);
                    require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                            0, 0, null, true, true, state, false, mode, LIVE, false), trials[trial]);
                    require(readColor(2) == HOST_BLEND && Math.abs(readDepth(2) - 0.55f) < 1e-6f,
                            "protected translucent pixel " + trials[trial]);
                    if (trial == 0) require(readColor(right) == RTX, "opaque neighbor keeps RTX");
                    if (trial == 5) require(readColor(right) == HOST_OVERLAY, "late right overlay survives");
                    if (trial == 6) require(Math.abs(readDepth(right) - 0.42f) < 1e-6f, "late right depth survives");
                }
                boolean checked = TerrainComposite.MIXED_OPTICS_REGIONS && trial < 8;
                boolean rightDirect = trial == 0 || (onlyHost && trial == 2);
                String expected = !checked ? "gpuProofLatePass=0 lateReject=0 regionalSamples=0"
                        : rightDirect ? "regionalSamples=1 directGroups=1 regionalGroups=2"
                        : "gpuProofLatePass=0 lateReject=1 regionalSamples=0";
                require(stats.status().contains(expected), "mixed optics " + trials[trial] + " " + stats.status());
                String key = onlyHost ? "hostOnly" : "mixed";
                String checks = key + "Checks=" + (checked ? 2 : 0) + " " + key + "Samples=" + (checked ? 1 : 0);
                require(stats.status().contains(checks), "mixed checks " + trials[trial] + " " + stats.status());
                if (checked) {
                    String groups = trial == 3 || trial == 4 ? "mixedInvalid=1 mixedDirectGroups=0 mixedTotalGroups=0"
                            : rightDirect ? "mixedInvalid=0 mixedDirectGroups=1 mixedTotalGroups=2"
                            : "mixedInvalid=0 mixedDirectGroups=0 mixedTotalGroups=2";
                    require(stats.status().contains(groups.replace("mixed", key)), "mixed groups " + trials[trial] + " " + stats.status());
                }
            }
            require(glGetError() == GL_NO_ERROR, "mixed optics regions GL state");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{host, depth, rayColor, rayDepth, physical, fallback, wider});
        }
        System.out.println("PASS mixed and host-only optics protected regions (" + TerrainComposite.MIXED_OPTICS_REGIONS + ")");
    }

    private static void verifyHostOnlyForeground() {
        int fbo = glCreateFramebuffers();
        int host = texture(GL_RGBA8), depth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8), rayDepth = texture(GL_R32F), fallback = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, host, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            int[] terrain = new int[WIDTH], rays = new int[WIDTH];
            float[] opaque = new float[WIDTH], mask = new float[WIDTH];
            Arrays.fill(terrain, HOST_BACKGROUND);
            Arrays.fill(rays, RTX);
            Arrays.fill(opaque, OPAQUE);
            Arrays.fill(mask, 1f);
            mask[2] = 0.54f;
            colors(rayColor, rays);
            depths(rayDepth, opaque);
            depths(fallback, mask);
            int[] calls = {0};
            boolean[] maskReady = {true};
            composite.hostRegionMask(request -> {
                require(target.equals(request), "host-only mask received the wrong target");
                calls[0]++;
                return maskReady[0] ? fallback : 0;
            });
            var stats = new FramePathStats(1);
            composite.frameStats(stats);
            String[] cases = {"hand", "no hand", "hand again", "no mask", "keep depth", "seed depth",
                    "clip control", "alpha only", "missing physical", "retry"};
            for (int frame = 0; frame < cases.length; frame++) {
                if (frame == 3) composite.frameStats(null);
                colors(host, terrain);
                depths(depth, opaque);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                int[] current = terrain.clone();
                float[] z = opaque.clone();
                current[3] = 0x3b2a14; // Opaque board and host glyph in front of the terrain.
                z[3] = 0.51f;
                colors(host, current);
                depths(depth, z);
                require(composite.checkpointLateRaster(target), "host-only sign checkpoint");
                composite.captureDeferredTranslucency(target, false, false);
                current[2] = HOST_BLEND;
                z[2] = mask[2];
                colors(host, current);
                depths(depth, z);
                composite.captureDeferredTranslucency(target, true, false);
                boolean hand = frame == 0 || frame == 2;
                if (hand) {
                    require(composite.checkpointBeforeHand(target), "host-only hand checkpoint");
                    Arrays.fill(z, 1f);
                    z[18] = 0.2f;               // Same RGB, depth only.
                    current[19] = HOST_OVERLAY; // Color only, no depth write.
                    colors(host, current);
                    depths(depth, z);
                    composite.markHandDrawn();
                }
                int before = calls[0];
                maskReady[0] = frame != 3;
                var output = frame == 7 ? TerrainComposite.WorldOutput.CHECK_ALPHA
                        : TerrainComposite.WorldOutput.DIRECT_HOST_REGIONS;
                var state = frame == 8 ? new TerrainComposite.DeferredTranslucency(
                        0, fallback, true, false, true, null, 0, 0) : null;
                if (frame == 6) glClipControl(GL_LOWER_LEFT, GL_ZERO_TO_ONE);
                try {
                    require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, frame == 4,
                            0, 0, null, true, true, state, frame == 5, output, LIVE, false),
                            "host-only foreground " + cases[frame]);
                } finally {
                    if (frame == 6) glClipControl(GL_LOWER_LEFT, GL_NEGATIVE_ONE_TO_ONE);
                }
                boolean requested = TerrainComposite.MIXED_OPTICS_REGIONS && (frame < 4 || frame == 9);
                require(calls[0] - before == (requested ? 1 : 0), "host mask replay count " + cases[frame]);
                require(readColor(2) == HOST_BLEND && readColor(3) == 0x3b2a14, "host optics and sign preserved");
                require(readColor(17) == RTX, "unaffected opaque neighbor");
                require(readColor(18) == (hand ? HOST_BACKGROUND : RTX), "same-color hand survives and clears");
                require(readColor(19) == (hand ? HOST_OVERLAY : RTX), "color-only hand survives and clears");
                require(Math.abs(readDepth(18) - z[18]) < 1e-6f, "host depth attachment stays authoritative");
                composite.discardLateRasterCheckpoint();
            }
            if (TerrainComposite.MIXED_OPTICS_REGIONS) {
                require(stats.status().contains("hostOnlyChecks=3 hostOnlySamples=2 hostOnlyInvalid=0 hostOnlyDirectGroups=2 hostOnlyTotalGroups=4"),
                        "unaffected regions can still pass with foreground draws " + stats.status());
            }
            require(glGetError() == GL_NO_ERROR, "host-only foreground GL state");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{host, depth, rayColor, rayDepth, fallback});
        }
        System.out.println("PASS host-only optics, sign and entering/leaving hand preserve host depth and color");
        System.out.println("PASS host-only replay skipped on veto, zero mask falls back, next valid frame retries");
    }

    private static void verifyDirectFrameModelsAndOptics() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8), rayDepth = texture(GL_R32F);
        int shapes = texture(GL_R32F), physical = texture(GL_RG32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        var direct = TerrainComposite.WorldOutput.DIRECT_IF_COVERED;
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "direct models/optics target");
            composite.setProjection(70f, 1f);
            int[] host = new int[WIDTH], rtx = new int[WIDTH];
            float[] terrain = new float[WIDTH], traced = new float[WIDTH], shape = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(terrain, OPAQUE);
            Arrays.fill(traced, OPAQUE);
            Arrays.fill(shape, 1f);
            colors(rayColor, rtx);
            depths(rayDepth, traced);

            // 1. Direct output with owned chest depth-only (allowShapeColor=false) keeps borrowedDepth active.
            var stats = new FramePathStats(1);
            composite.frameStats(stats);
            colors(hostColor, host);
            depths(hostDepth, terrain);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            float[] afterChest = terrain.clone();
            afterChest[2] = 0.55f;
            shape[2] = 0.55f;
            depths(hostDepth, afterChest);
            depths(shapes, shape);
            require(composite.checkpointLateRaster(target), "direct chest depth-only checkpoint");
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                    shapes, 0, null, true, true, null, false, direct, LIVE, false), "direct chest depth-only draw");
            require(readColor(2) == RTX && Math.abs(readDepth(2) - 0.55f) < 1e-6f,
                    "direct output accepts submitted depth-only chest without overwriting host depth");
            require(stats.status().contains(BORROW_DEPTH ? "borrowedDepth=1" : "finalDepthCopies=1"), "direct output with models borrows live host depth");

            // 2. Color-changing chest fails when allowShapeColor=false, succeeds when allowShapeColor=true.
            colors(hostColor, host);
            depths(hostDepth, terrain);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            int[] chestColor = host.clone();
            chestColor[2] = HOST_OVERLAY;
            colors(hostColor, chestColor);
            depths(hostDepth, afterChest);
            require(composite.checkpointLateRaster(target), "direct chest color checkpoint");
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                    shapes, 0, null, true, true, null, false, direct, LIVE, false), "direct chest color rejected");
            require(readColor(2) == HOST_OVERLAY && readColor(0) == RTX,
                    "disallowed chest color change rejects direct output and preserves host color");
            colors(hostColor, chestColor);
            depths(hostDepth, afterChest);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                    shapes, 0, null, true, true, null, false, direct, LIVE, true), "direct chest color accepted");
            require(readColor(2) == RTX && Math.abs(readDepth(2) - 0.55f) < 1e-6f,
                    "allowShapeColor accepts submitted chest color over depth-only terrain");

            boolean regions = Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.regionalDirect", "true"));
            String expected = regions ? "gpuProofLatePass=1 lateReject=0 regionalSamples=1 directGroups=1 regionalGroups=2"
                    : "gpuProofLatePass=1 lateReject=1 regionalSamples=0";
            require(stats.status().contains(expected),
                    "delayed GPU proof distinguishes the first two candidates: " + stats.status());

            // The exact same submitted shape must not vouch for an overlapping
            // local sign at matching depth, even if shape color is otherwise allowed.
            colors(hostColor, chestColor);
            depths(hostDepth, afterChest);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                    shapes, 0, null, true, true, null, false,
                    TerrainComposite.WorldOutput.DIRECT_UNCHANGED_HOST, LIVE, true), "host overlap at shape depth");
            require(readColor(2) == HOST_OVERLAY && Math.abs(readDepth(2) - 0.55f) < 1e-6f,
                    "a matching shape cannot overwrite a protected host overlay");

            // 3. Mismatched chest depth rejects direct output and preserves uncaptured entity color.
            colors(hostColor, host);
            depths(hostDepth, terrain);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            afterChest[3] = 0.55f;
            chestColor[3] = HOST_OVERLAY;
            colors(hostColor, chestColor);
            depths(hostDepth, afterChest);
            require(composite.checkpointLateRaster(target), "direct mismatched chest checkpoint");
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                    shapes, 0, null, true, true, null, false, direct, LIVE, true), "direct mismatched chest draw");
            require(readColor(3) == HOST_OVERLAY && readColor(0) == RTX,
                    "mismatched entity depth rejects direct output and preserves host entity");

            // Move a single unknown fragment across the workgroup boundary. The
            // neighbors have a validated model but a deliberately different RTX
            // ray depth, so hybrid and direct write visibly different colors.
            for (int bad : new int[]{0, WIDTH - 1, 0}) {
                colors(hostColor, host);
                depths(hostDepth, terrain);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                Arrays.fill(afterChest, 0.55f);
                Arrays.fill(shape, 0.55f);
                shape[bad] = 1f;
                Arrays.fill(chestColor, HOST_OVERLAY);
                depths(hostDepth, afterChest);
                depths(shapes, shape);
                colors(hostColor, chestColor);
                require(composite.checkpointLateRaster(target), "regional ownership checkpoint");
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                        shapes, 0, null, true, true, null, false, direct, LIVE, true), "regional model draw");
                int adjacent = bad == 0 ? 1 : WIDTH - 2;
                int other = bad == 0 ? WIDTH - 1 : 0;
                require(readColor(bad) == HOST_OVERLAY && readColor(adjacent) == HOST_OVERLAY,
                        "unverified group keeps host model color");
                require(readColor(other) == (regions ? RTX : HOST_OVERLAY),
                        "only the independently verified group uses direct color");
                require(Math.abs(readDepth(other) - 0.55f) < 1e-6f, "regional color preserves host depth");

                glTextureSubImage2D(rayColor, 0, bad, 0, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0f, 0f, 0f, 0f));
                colors(hostColor, chestColor);
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                        shapes, 0, null, true, true, null, false, direct, LIVE, true), "invalid alpha draw");
                require(readColor(other) == HOST_OVERLAY, "one unwritten RTX texel vetoes every region");
                colors(rayColor, rtx);
                traced[bad] = Float.NaN;
                depths(rayDepth, traced);
                colors(hostColor, chestColor);
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                        shapes, 0, null, true, true, null, false, direct, LIVE, true), "invalid depth draw");
                require(readColor(other) == HOST_OVERLAY, "one invalid RTX depth vetoes every region");
                traced[bad] = OPAQUE;
                depths(rayDepth, traced);
            }

            // 4. Direct output with owned Pass 1 water + stained glass + clear glass over sky.
            for (boolean depthOnlyPass1 : new boolean[]{false, true}) {
                Arrays.fill(terrain, OPAQUE);
                terrain[10] = 1f; // Open sky behind clear glass
                colors(hostColor, host);
                depths(hostDepth, terrain);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "direct optics checkpoint");
                composite.captureDeferredTranslucency(target, false, false);

                float[] afterPass1 = terrain.clone();
                afterPass1[4] = WATER;
                afterPass1[5] = GLASS;
                depths(hostDepth, afterPass1);
                int[] pass1Color = host.clone();
                if (!depthOnlyPass1) {
                    pass1Color[4] = HOST_BLEND;
                    pass1Color[5] = HOST_BLEND;
                }
                colors(hostColor, pass1Color);
                composite.captureDeferredTranslucency(target, true, depthOnlyPass1);

                var mask = stack.mallocFloat(WIDTH * 2);
                for (int x = 0; x < WIDTH; x++) {
                    if (x == 4) mask.put(WATER).put(0f);
                    else if (x == 5) mask.put(GLASS).put(1f);
                    else if (x == 10) mask.put(CLEAR).put(2f);
                    else mask.put(1f).put(0f);
                }
                glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RG, GL_FLOAT, mask.flip());
                var opticsState = new TerrainComposite.DeferredTranslucency(physical, 0, true, true, true,
                        CameraInfoParameterizedEXT.builder().forward(0, -0.5f, 0.866f).right(1, 0, 0).up(0, 0.866f, 0.5f).build(),
                        1f, 1f, depthOnlyPass1);
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, opticsState, false, direct, LIVE, false),
                        "direct optics draw depthOnly=" + depthOnlyPass1);
                require(readColor(4) != RTX && readColor(4) != HOST_BLEND && Math.abs(readDepth(4) - WATER) < 1e-6f,
                        "direct water applies scattering and preserves host water depth (got color=%06x depth=%.5f)"
                                .formatted(readColor(4), readDepth(4)));
                require(readColor(5) == RTX && Math.abs(readDepth(5) - GLASS) < 1e-6f,
                        "direct stained glass keeps RTX color and host depth");
                require(readColor(10) == RTX && readDepth(10) == 1f,
                        "direct clear glass over open sky keeps RTX instead of discarding to sky");

                // Closer unowned Pass 1 depth rejects direct proof.
                float[] badPass1 = afterPass1.clone();
                badPass1[5] = 0.25f;
                int[] badPass1Color = pass1Color.clone();
                badPass1Color[5] = HOST_OVERLAY;
                colors(hostColor, host);
                depths(hostDepth, terrain);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "direct bad pass1 checkpoint");
                composite.captureDeferredTranslucency(target, false, false);
                depths(hostDepth, badPass1);
                colors(hostColor, badPass1Color);
                composite.captureDeferredTranslucency(target, true, false);
                var badState = new TerrainComposite.DeferredTranslucency(physical, 0, true, true, true,
                        new CameraInfoParameterizedEXT(), 0f, 0f, false);
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, badState, false, direct, LIVE, false), "direct bad pass1 draw");
                require(readColor(5) == HOST_OVERLAY && Math.abs(readDepth(5) - 0.25f) < 1e-6f,
                        "closer unowned Pass 1 depth rejects direct output and preserves host");

                // Late particle/overlay after Pass 1 rejects direct proof and preserves overlay.
                colors(hostColor, host);
                depths(hostDepth, terrain);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "direct late overlay checkpoint");
                composite.captureDeferredTranslucency(target, false, false);
                depths(hostDepth, afterPass1);
                colors(hostColor, pass1Color);
                composite.captureDeferredTranslucency(target, true, depthOnlyPass1);
                int[] lateOverlay = pass1Color.clone();
                lateOverlay[4] = HOST_OVERLAY;
                colors(hostColor, lateOverlay);
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, opticsState, false, direct, LIVE, false), "direct late overlay draw");
                require(readColor(4) == HOST_OVERLAY,
                        "late particle/overlay after Pass 1 rejects direct output and preserves overlay");
            }
            require(stats.status().contains("borrowedDepth="), "borrowedDepth tracked across direct optics draws");
            require(glGetError() == GL_NO_ERROR, "direct models/optics OpenGL error");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rayColor, rayDepth, shapes, physical});
        }
        System.out.println("PASS direct whole-frame output with submitted models, owned optics, water scattering and live borrowed depth");
    }

    private static void verifyLocalHostSignFallback() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8), rayDepth = texture(GL_R32F);
        int shapes = texture(GL_R32F), physical = texture(GL_RG32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            int[] host = new int[WIDTH], rtx = new int[WIDTH];
            float[] terrain = new float[WIDTH], traced = new float[WIDTH], shape = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(terrain, OPAQUE);
            Arrays.fill(traced, 0.85f);
            Arrays.fill(shape, 1f);
            // Pixel 0: depth-only terrain -> RTX.
            // Pixel 1: submitted chest behind clear glass -> RTX (no gray-white block).
            // Pixel 2: unsubmitted host sign board + text -> host color & depth preserved.
            shape[1] = 0.75f;
            traced[0] = OPAQUE;
            traced[1] = 0.75f;
            traced[2] = 0.55f;
            colors(rayColor, rtx);
            depths(rayDepth, traced);
            depths(shapes, shape);
            colors(hostColor, host);
            depths(hostDepth, terrain);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);

            int[] afterTiles = host.clone();
            afterTiles[1] = HOST_OVERLAY; // Host chest color kept for rejected glass fallback
            afterTiles[2] = 0x3b2a14;     // Sign board + text drawn locally over depth-only terrain
            float[] tileDepth = terrain.clone();
            tileDepth[1] = 0.75f;
            tileDepth[2] = 0.55f;
            colors(hostColor, afterTiles);
            depths(hostDepth, tileDepth);
            require(composite.checkpointLateRaster(target), "local sign fallback checkpoint");

            var mask = stack.mallocFloat(WIDTH * 2);
            for (int x = 0; x < WIDTH; x++) {
                if (x == 1) mask.put(CLEAR).put(2f);
                else mask.put(1f).put(0f);
            }
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RG, GL_FLOAT, mask.flip());
            var state = new TerrainComposite.DeferredTranslucency(physical, 0, true, true, false,
                    new CameraInfoParameterizedEXT(), 0f, 0f, false);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                    shapes, 0, null, true, true, state, false), "local sign hybrid composite");
            require(readColor(0) == RTX, "depth-only terrain stays RTX when a sign is present");
            require(readColor(1) == RTX, "submitted chest behind clear glass stays RTX with no gray-white block");
            require(readColor(2) == 0x3b2a14 && Math.abs(readDepth(2) - 0.55f) < 1e-6f,
                    "unsubmitted host sign board and text stay intact over depth-only terrain");
            var stats = new FramePathStats(1);
            composite.frameStats(stats);
            for (int pass = 0; pass < 2; pass++) {
                colors(hostColor, afterTiles);
                depths(hostDepth, tileDepth);
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                        shapes, 0, null, true, true, state, false,
                        TerrainComposite.WorldOutput.DIRECT_UNCHANGED_HOST, LIVE, true), "protected sign composite");
                require(readColor(1) == RTX && readColor(2) == 0x3b2a14, "sign stays over the glass and model");
                require(Math.abs(readDepth(2) - 0.55f) < 1e-6f, "sign preserves authoritative host depth");
            }
            String regional = TerrainComposite.REGIONAL_DIRECT
                    ? "regionalSamples=1 directGroups=1 regionalGroups=2" : "regionalSamples=0";
            require(stats.status().contains(regional), "protected sign group: " + stats.status());
            require(glGetError() == GL_NO_ERROR, "local sign fallback OpenGL error");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rayColor, rayDepth, shapes, physical});
        }
        System.out.println("PASS local host fallback keeps sign text intact and chest behind glass RTX");
    }

    // Blocking queries and pixel checks belong only in the offscreen test.
    private static int countPrimitives(java.util.function.IntSupplier draw, int expected, String label) {
        int query = glGenQueries();
        try {
            int result;
            glBeginQuery(GL_PRIMITIVES_GENERATED, query);
            try {
                result = draw.getAsInt();
            } finally {
                glEndQuery(GL_PRIMITIVES_GENERATED);
            }
            int count = glGetQueryObjecti(query, GL_QUERY_RESULT);
            require(count == expected, label + " expected " + expected + " primitives, got " + count);
            return result;
        } finally {
            glDeleteQueries(query);
        }
    }

    private static float[] sectionDepth(int texture) {
        float[] pixels = new float[32 * 32];
        glGetTextureImage(texture, 0, GL_DEPTH_COMPONENT, GL_FLOAT, pixels);
        return pixels;
    }

    private static void verifyMovingShapeDepth(boolean forgeExpansion) {
        boolean partial = REUSE_SHAPES && Boolean.parseBoolean(
                System.getProperty("rtxremix.gtnh.partialShapeDepth", "true"));
        int width = 321, height = 137;
        int buffer = glCreateBuffers();
        glNamedBufferStorage(buffer, new float[]{-1, -1, 0, 1, -1, 0, 0, 1, 0}, 0);
        var bounds = new DepthBounds(-1, -1, 0, 1, 1, 0);
        var mesh = new Object();
        var models = new GeometryDepthMask.ShapeBatch();
        var actual = new float[width * height];
        var expected = new float[actual.length];
        int[] scissor = new int[4];
        glGetIntegeri_v(GL_SCISSOR_BOX, 0, scissor);
        boolean enabled = glIsEnabledi(GL_SCISSOR_TEST, 0);
        try (var mask = new GeometryDepthMask(); var reference = new GeometryDepthMask()) {
            glEnablei(GL_SCISSOR_TEST, 0);
            glScissorIndexed(0, 5, 4, 7, 8);
            for (int frame = 0; frame < 34; frame++) {
                models.clear();
                for (int i = 0; i < 128; i++) {
                    float x = -0.9375f + 0.125f * (i % 16);
                    float y = -0.875f + 0.25f * (i / 16);
                    var pose = new Matrix4f().translation(x, y, 0).scale(0.04f, 0.085f, 1);
                    models.add(mesh, buffer, 3, pose, bounds);
                }
                // Cross the first row twice, remove the foreground object, then reinsert it.
                if (frame != 31) {
                    int cell = frame < 16 ? frame : frame < 31 ? 30 - frame : 7;
                    var pose = new Matrix4f().translation(-0.9375f + 0.125f * cell, -0.875f, -0.6f)
                            .scale(0.04f, 0.085f, 1);
                    models.add(mesh, buffer, 3, pose, bounds);
                }
                int full = frame == 31 ? 128 : 129;
                reference.invalidateCache();
                int control = countPrimitives(() -> reference.renderShapes(width, height, null, List.of(), forgeExpansion, models),
                        full, "reference shape replay");
                glGetTextureImage(control, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
                int narrowed = frame == 0 ? 129 : frame == 31 ? 1 : frame == 32 ? 2 : frame == 33 ? 0 : 3;
                int count = frame == 33 && REUSE_SHAPES ? 0 : partial ? narrowed : full;
                int depth = countPrimitives(() -> mask.renderShapes(width, height, null, List.of(), forgeExpansion, models),
                        count, "moving part frame " + frame);
                glGetTextureImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
                require(Arrays.equals(expected, actual), "full and partial depth differ at frame " + frame);
                int[] restored = new int[4];
                glGetIntegeri_v(GL_SCISSOR_BOX, 0, restored);
                require(glIsEnabledi(GL_SCISSOR_TEST, 0) && Arrays.equals(restored, new int[]{5, 4, 7, 8}),
                        "restore host scissor after depth repair");
                if (frame == 1) {
                    require(Math.abs(actual[8 * width + 10] - 0.5f) < 1e-5f, "uncovered part restored");
                    require(Math.abs(actual[8 * width + 30] - 0.2f) < 1e-5f, "moving part occludes next part");
                }
            }
            require(mask.partialShapeMasks() == (partial ? 32 : 0)
                    && mask.skippedShapeParts() == (partial ? 4034 : 0), "partial replay stats");
            glDisablei(GL_SCISSOR_TEST, 0);
            // This small addition fits in the gap between the four central parts.
            models.add(mesh, buffer, 3, new Matrix4f().scale(0.005f), bounds);
            countPrimitives(() -> mask.renderShapes(width, height, null, List.of(), forgeExpansion, models),
                    partial ? 1 : 130, "new independent shape");
            require(!glIsEnabledi(GL_SCISSOR_TEST, 0), "restore disabled scissor");
            models.add(mesh, buffer, 3, new Matrix4f(), DepthBounds.UNBOUNDED);
            countPrimitives(() -> mask.renderShapes(width, height, null, List.of(), forgeExpansion, models),
                    131, "unknown changed bounds force full depth replay");
            mask.invalidateCache();
            countPrimitives(() -> mask.renderShapes(width, height, null, List.of(), forgeExpansion, models),
                    131, "reload invalidates partial depth");
            // A chest's lid and knob can be far apart in the sorted list while touching the same pixels.
            for (int frame = 0; frame < 3; frame++) {
                models.clear();
                for (int i = 0; i < 128; i++) {
                    float x = -0.9375f + 0.125f * (i % 16);
                    float y = -0.875f + 0.25f * (i / 16);
                    if (i == 1 || i == 126) {
                        x = -0.9375f + frame * 0.125f;
                        y = i == 1 ? -0.875f : -0.625f;
                    }
                    var pose = new Matrix4f().translation(x, y, i == 1 || i == 126 ? -0.5f : 0)
                            .scale(0.04f, 0.085f, 1);
                    models.add(mesh, buffer, 3, pose, bounds);
                }
                if (frame == 0) mask.invalidateCache();
                reference.invalidateCache();
                int control = reference.renderShapes(width, height, null, List.of(), forgeExpansion, models);
                glGetTextureImage(control, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
                int next = countPrimitives(() -> mask.renderShapes(width, height, null, List.of(), forgeExpansion, models),
                        partial && frame > 0 ? 5 : 128, "separated animated parts");
                glGetTextureImage(next, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
                require(Arrays.equals(expected, actual), "sparse animation depth matches at " + frame);
            }
            require(glGetError() == GL_NO_ERROR, "partial shape depth GL state");
        } finally {
            glScissorIndexed(0, scissor[0], scissor[1], scissor[2], scissor[3]);
            if (enabled) glEnablei(GL_SCISSOR_TEST, 0); else glDisablei(GL_SCISSOR_TEST, 0);
            glDeleteBuffers(buffer);
        }
        System.out.println("PASS partial depth for moving, departing and overlapping parts, partial=" + partial + " Forge=" + forgeExpansion);
    }

    private static void verifyMovingShapeOverSections(boolean forgeExpansion) {
        boolean reuse = REUSE_SHAPES && Boolean.parseBoolean(
                System.getProperty("rtxremix.gtnh.reuseSectionDepthMasks", "true"));
        boolean partial = reuse && Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.partialShapeDepth", "true"));
        int width = 321, height = 137;
        int section = glCreateBuffers(), part = glCreateBuffers();
        glNamedBufferStorage(section, new float[]{3, 3, 6, 13, 3, 6, 13, 13, 6,
                3, 3, 6, 13, 13, 6, 3, 13, 6}, 0);
        glNamedBufferStorage(part, new float[]{-1, -1, 0, 1, -1, 0, 0, 1, 0}, 0);
        var sections = new ArrayList<TerrainScene.DepthGeometry>();
        var bounds = new DepthBounds(3, 3, 6, 13, 13, 6);
        for (int i = 0; i < 32; i++) {
            // One section with unknown bounds must always replay under the scissor.
            sections.add(new TerrainScene.DepthGeometry(section, 6, 16 * (i % 8), 16 * (i / 8),
                    -16, 0, null, i == 31 ? DepthBounds.UNBOUNDED : bounds));
        }
        var models = new GeometryDepthMask.ShapeBatch();
        var mesh = new Object();
        var camera = new SceneCamera();
        var view = new Matrix4f();
        var projection = new Matrix4f().ortho(-64, 64, -32, 32, 1, 32);
        camera.update(view, projection, 64, 32, 0);
        float[] actual = new float[width * height], expected = new float[actual.length];
        try (var mask = new GeometryDepthMask(); var reference = new GeometryDepthMask()) {
            int[] cells = {0, 1, 1, -1, 2, 3, 4, 5, 6};
            for (int frame = 0; frame < cells.length; frame++) {
                models.clear();
                if (cells[frame] >= 0) {
                    var pose = new Matrix4f().translation(-0.875f + 0.25f * cells[frame], -0.75f, -0.8f)
                            .scale(0.055f, 0.12f, 1);
                    models.add(mesh, part, 3, pose, new DepthBounds(-1, -1, 0, 1, 1, 0));
                }
                if (frame == 5) { // Identity changes must veto a repair, even with the same GL name.
                    sections.set(0, new TerrainScene.DepthGeometry(section, 6, 0, 0, -16, 0, null, bounds));
                }
                if (frame == 7) camera.update(view, projection, 64.25, 32, 0);
                reference.invalidateCache();
                int full = cells[frame] < 0 ? 64 : 65;
                int control = countPrimitives(() -> reference.renderShapes(width, height, camera, sections,
                        forgeExpansion, models), full, "complete machine and model mask");
                glGetTextureImage(control, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
                int count = switch (frame) {
                    case 1, 6 -> partial ? 7 : full;
                    case 2 -> reuse ? 0 : full;
                    case 3 -> partial ? 4 : full;
                    case 4 -> partial ? 5 : full;
                    default -> full;
                };
                int result = countPrimitives(() -> mask.renderShapes(width, height, camera, sections,
                        forgeExpansion, models), count, "moving model over sections " + frame);
                glGetTextureImage(result, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
                require(Arrays.equals(expected, actual), "mixed depth differs at " + frame);
                if (frame == 1) {
                    require(actual[17 * width + 20] > 0.2f && actual[17 * width + 20] < 1f,
                            "moving part exposes machine depth");
                    require(actual[17 * width + 60] < 0.2f, "moving part occludes next machine");
                }
            }
            require(mask.partialShapeMasks() == (partial ? 4 : 0), "mixed partial update count");
            require(mask.skippedMachineSections() == (partial ? 118 : 0), "skipped machine section count");
            require(glGetError() == GL_NO_ERROR, "mixed shape depth GL state");
        } finally {
            glDeleteBuffers(section);
            glDeleteBuffers(part);
        }
        System.out.println("PASS moving, removed and returning model over 32 sections, partial=" + partial
                + " Forge=" + forgeExpansion);
    }

    private static void verifyMixedSectionAndModelDepthRepair(boolean forgeExpansion) {
        boolean reuseSections = Boolean.parseBoolean(
                System.getProperty("rtxremix.gtnh.reuseSectionDepthMasks", "true"));
        boolean reuse = REUSE_SHAPES && reuseSections;
        boolean partial = reuse && Boolean.parseBoolean(
                System.getProperty("rtxremix.gtnh.partialShapeDepth", "true"));
        boolean mixed = partial && Boolean.getBoolean("rtxremix.gtnh.mixedShapeDepthRepair");
        int width = 321, height = 137;
        int original = glCreateBuffers(), near = glCreateBuffers(), far = glCreateBuffers();
        int paged = glCreateBuffers(), part = glCreateBuffers(), partAlt = glCreateBuffers();
        float[] z6 = {3, 3, 6, 13, 3, 6, 13, 13, 6, 3, 3, 6, 13, 13, 6, 3, 13, 6};
        float[] z9 = {3, 3, 9, 13, 3, 9, 13, 13, 9, 3, 3, 9, 13, 13, 9, 3, 13, 9};
        float[] z3 = {3, 3, 3, 13, 3, 3, 13, 13, 3, 3, 3, 3, 13, 13, 3, 3, 13, 3};
        glNamedBufferStorage(original, z6, 0);
        glNamedBufferStorage(near, z9, 0);
        glNamedBufferStorage(far, z3, 0);
        float[] pagedData = new float[z6.length + z9.length];
        System.arraycopy(z6, 0, pagedData, 0, z6.length);
        System.arraycopy(z9, 0, pagedData, z6.length, z9.length);
        glNamedBufferStorage(paged, pagedData, 0);
        glNamedBufferStorage(part, new float[]{-1, -1, 0, 1, -1, 0, 0, 1, 0}, 0);
        glNamedBufferStorage(partAlt, new float[]{-1, -1, 0, 1, -1, 0, 0, 1, 0}, 0);

        var unit = new DepthBounds(-1, -1, 0, 1, 1, 0);
        var b6 = new DepthBounds(3, 3, 6, 13, 13, 6);
        var b9 = new DepthBounds(3, 3, 9, 13, 13, 9);
        var b3 = new DepthBounds(3, 3, 3, 13, 13, 3);
        var camera = new SceneCamera();
        var view = new Matrix4f();
        var projection = new Matrix4f().ortho(-64, 64, -32, 32, 1, 32);
        camera.update(view, projection, 64, 32, 0);
        var expected = new float[width * height];
        var actual = new float[width * height];
        var models = new GeometryDepthMask.ShapeBatch();
        var mesh = new Object();
        var meshSpan = new Object();
        var meshAlt = new Object();
        int[] savedScissor = new int[4];
        glGetIntegeri_v(GL_SCISSOR_BOX, 0, savedScissor);
        boolean savedScissorEnabled = glIsEnabledi(GL_SCISSOR_TEST, 0);

        try (var mask = new GeometryDepthMask(); var reference = new GeometryDepthMask()) {
            glEnablei(GL_SCISSOR_TEST, 0);
            glScissorIndexed(0, 3, 5, 11, 9);

            // Phase A: Disjoint + overlapping simultaneous section and model changes, each followed by a stationary frame.
            var sections = new ArrayList<TerrainScene.DepthGeometry>();
            for (int i = 0; i < 32; i++) {
                sections.add(new TerrainScene.DepthGeometry(original, 6, 16 * (i % 8), 16 * (i / 8), -16, 0, null,
                        i == 31 ? DepthBounds.UNBOUNDED : b6));
            }
            int[] cells = {0, 1, 1, 2, 2, 3, 3, 4, 4};
            int apartDraws = -1, overlapDraws = -1;
            for (int frame = 0; frame < cells.length; frame++) {
                models.clear();
                var pose = new Matrix4f().translation(-0.875f + 0.25f * cells[frame], -0.75f, -0.8f)
                        .scale(0.055f, 0.12f, 1f);
                models.add(mesh, part, 3, pose, unit);
                if (frame == 2) sections.set(22, new TerrainScene.DepthGeometry(near, 6, 16 * 6, 16 * 2, -16, 0, null, b9));
                if (frame == 3) sections.set(22, new TerrainScene.DepthGeometry(far, 6, 16 * 6, 16 * 2, -16, 0, null, b3));
                if (frame == 5) sections.set(2, new TerrainScene.DepthGeometry(near, 6, 16 * 2, 0, -16, 0, null, b9));
                reference.invalidateCache();
                int control = countPrimitives(() -> reference.renderShapes(width, height, camera, sections,
                        forgeExpansion, models), 65, "mixed reference frame " + frame);
                glGetTextureImage(control, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
                int expectedPrims = switch (frame) {
                    case 1, 7 -> partial ? 7 : 65;
                    case 2 -> partial ? 4 : 65;
                    case 3 -> mixed ? 9 : 65; // section 22 + cell 1 + cell 2 + unbounded 31 + 1 model
                    case 5 -> mixed ? 7 : 65; // section 2 + cell 3 + unbounded 31 + 1 model
                    case 4, 6, 8 -> reuse ? 0 : 65;
                    default -> 65;
                };
                int out = countPrimitives(() -> mask.renderShapes(width, height, camera, sections,
                        forgeExpansion, models), expectedPrims, "mixed phase A frame " + frame);
                glGetTextureImage(out, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
                require(Arrays.equals(expected, actual), "mixed phase A pixel mismatch at frame " + frame);
                int[] restored = new int[4];
                glGetIntegeri_v(GL_SCISSOR_BOX, 0, restored);
                require(glIsEnabledi(GL_SCISSOR_TEST, 0) && Arrays.equals(restored, new int[]{3, 5, 11, 9}),
                        "restore host scissor after mixed repair");
                if (frame == 3) {
                    apartDraws = mask.lastDrawCalls();
                    require(apartDraws == (mixed ? 5 : 33), "mixed-apart GL draw calls: " + apartDraws);
                    require(mask.lastSubmittedSections() == (mixed ? 4 : 32) && mask.lastQueuedShapeParts() == 1,
                            "mixed-apart queued counts");
                } else if (frame == 5) {
                    overlapDraws = mask.lastDrawCalls();
                    require(overlapDraws == (mixed ? 4 : 33), "mixed-overlap GL draw calls: " + overlapDraws);
                    require(mask.lastSubmittedSections() == (mixed ? 3 : 32) && mask.lastQueuedShapeParts() == 1,
                            "mixed-overlap queued counts");
                } else if (frame == 4 || frame == 6 || frame == 8) {
                    require(mask.lastDrawCalls() == (reuse ? 0 : 33), "stationary after mixed must emit 0 draws");
                }
            }
            require(mask.mixedShapeMasks() == (mixed ? 2 : 0), "mixed update counter");
            require(mask.splitShapeMasks() == (mixed ? 1 : 0), "split multi-region counter on mixed-apart");

            // Phase B1: Remove foreground section 22 (uncovering stationary same-mesh model behind it)
            // + move a second copy of the same mesh (same shape, different pose) + unchanged spanning model replayed ONCE.
            mask.invalidateCache();
            sections.clear();
            for (int i = 0; i < 32; i++) {
                sections.add(new TerrainScene.DepthGeometry(i == 22 ? near : original, 6, 16 * (i % 8), 16 * (i / 8),
                        -16, 0, null, i == 31 ? DepthBounds.UNBOUNDED : (i == 22 ? b9 : b6)));
            }
            // Stationary model behind section 22 (z in NDC = 0.0 -> depth 0.5 vs section near z=9 -> ~0.226).
            var behindSec22 = new Matrix4f().translation(0.625f, 0.25f, 0.0f).scale(0.055f, 0.12f, 1f);
            // Wide stationary model spanning BOTH bottom-left (cell 0..1) and cell 22; must be submitted ONCE.
            var spanningPose = new Matrix4f().translation(-0.1f, -0.25f, 0.4f).scale(0.85f, 0.65f, 1f);
            var moving0 = new Matrix4f().translation(-0.875f, -0.75f, -0.8f).scale(0.055f, 0.12f, 1f);
            var moving1 = new Matrix4f().translation(-0.625f, -0.75f, -0.8f).scale(0.055f, 0.12f, 1f);
            models.clear();
            models.add(mesh, part, 3, behindSec22, unit);
            models.add(meshSpan, partAlt, 3, spanningPose, unit);
            models.add(mesh, part, 3, moving0, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    67, "phase B1 warm");

            // Remove section 22 AND move moving0 -> moving1 simultaneously!
            sections.remove(22);
            models.clear();
            models.add(mesh, part, 3, behindSec22, unit);
            models.add(meshSpan, partAlt, 3, spanningPose, unit);
            models.add(mesh, part, 3, moving1, unit);
            reference.invalidateCache();
            int b1Ctrl = countPrimitives(() -> reference.renderShapes(width, height, camera, sections,
                    forgeExpansion, models), 65, "phase B1 ref");
            glGetTextureImage(b1Ctrl, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
            int b1Out = countPrimitives(() -> mask.renderShapes(width, height, camera, sections,
                    forgeExpansion, models), mixed ? 9 : 65, "phase B1 remove occluder + move same-mesh");
            glGetTextureImage(b1Out, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(Arrays.equals(expected, actual), "phase B1 uncovered model + spanning model must match");
            if (mixed) {
                // Spanning model spans 2 disjoint rects yet must be queued exactly once (3 models total, not 4!).
                require(mask.lastQueuedShapeParts() == 3 && mask.lastSubmittedSections() == 3,
                        "phase B1 no duplicate replay for spanning model");
            }
            // Subsequent stationary frame must reuse cleanly with zero primitives.
            int b1Stable = countPrimitives(() -> mask.renderShapes(width, height, camera, sections,
                    forgeExpansion, models), reuse ? 0 : 65, "phase B1 stationary");
            glGetTextureImage(b1Stable, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(Arrays.equals(expected, actual), "phase B1 stationary match");

            // Phase B2: Re-insert section 22 + shift model indices (insert at index 0, remove at tail).
            sections.add(22, new TerrainScene.DepthGeometry(near, 6, 16 * 6, 16 * 2, -16, 0, null, b9));
            var insertedPose = new Matrix4f().translation(-0.375f, -0.75f, -0.8f).scale(0.055f, 0.12f, 1f);
            models.clear();
            models.add(meshAlt, partAlt, 3, insertedPose, unit);
            models.add(mesh, part, 3, behindSec22, unit);
            models.add(meshSpan, partAlt, 3, spanningPose, unit);
            reference.invalidateCache();
            int b2Ctrl = reference.renderShapes(width, height, camera, sections, forgeExpansion, models);
            glGetTextureImage(b2Ctrl, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
            int b2Out = mask.renderShapes(width, height, camera, sections, forgeExpansion, models);
            glGetTextureImage(b2Out, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(Arrays.equals(expected, actual), "phase B2 shifted models + inserted section must match");
            int b2Stable = countPrimitives(() -> mask.renderShapes(width, height, camera, sections,
                    forgeExpansion, models), reuse ? 0 : 67, "phase B2 stationary after index shift");
            glGetTextureImage(b2Stable, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(Arrays.equals(expected, actual), "phase B2 stationary match");

            // Phase B3: 1 -> 0 model removal + section change, then 0 -> 1 model addition + section change.
            mask.invalidateCache();
            models.clear();
            models.add(mesh, part, 3, moving0, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase B3 warm");
            sections.set(22, new TerrainScene.DepthGeometry(far, 6, 16 * 6, 16 * 2, -16, 0, null, b3));
            models.clear(); // 1 -> 0
            reference.invalidateCache();
            glGetTextureImage(reference.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
            int b3Drop = countPrimitives(() -> mask.renderShapes(width, height, camera, sections,
                    forgeExpansion, models), mixed ? 6 : 64, "phase B3 1->0 model + section change");
            glGetTextureImage(b3Drop, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(Arrays.equals(expected, actual), "phase B3 1->0 match");
            // With no models left the section mask can be reused independently of the shape switch.
            int b3Stable = countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    reuseSections ? 0 : 64, "phase B3 0-model stationary");
            glGetTextureImage(b3Stable, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(Arrays.equals(expected, actual), "phase B3 stationary section-only depth");
            sections.set(22, new TerrainScene.DepthGeometry(near, 6, 16 * 6, 16 * 2, -16, 0, null, b9));
            models.add(mesh, part, 3, moving1, unit); // 0 -> 1
            reference.invalidateCache();
            glGetTextureImage(reference.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
            int b3Add = countPrimitives(() -> mask.renderShapes(width, height, camera, sections,
                    forgeExpansion, models), mixed ? 7 : 65, "phase B3 0->1 model + section change");
            glGetTextureImage(b3Add, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(Arrays.equals(expected, actual), "phase B3 0->1 match");
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    reuse ? 0 : 65, "phase B3 1-model stationary");

            // Phase C1: Recycled standalone section GL buffer name + moving model -> conservative full redraw.
            sections.set(5, new TerrainScene.DepthGeometry(original, 6, 16 * 5, 0, -16, 0, null, b6));
            models.clear();
            models.add(mesh, part, 3, moving0, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase C1 recycled standalone section GL buffer falls back to full");

            // Phase C2: Recycled model GL buffer name (new mesh object, same buffer) + section change -> full redraw.
            sections.set(22, new TerrainScene.DepthGeometry(far, 6, 16 * 6, 16 * 2, -16, 0, null, b3));
            models.clear();
            models.add(new Object(), part, 3, moving1, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase C2 recycled model GL buffer falls back to full");

            // Phase C3: Paged DepthStorage section replacement + moving model repairs cleanly (multi-draw path).
            mask.invalidateCache();
            TerrainScene.DepthStorage page = (first, count) -> {};
            var pagedSections = new ArrayList<TerrainScene.DepthGeometry>();
            for (int i = 0; i < 32; i++) {
                pagedSections.add(new TerrainScene.DepthGeometry(paged, 6, 16 * (i % 8), 16 * (i / 8), -16, 0, page,
                        i == 31 ? DepthBounds.UNBOUNDED : b6));
            }
            models.clear();
            models.add(mesh, part, 3, moving0, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, pagedSections, forgeExpansion, models),
                    65, "phase C3 paged warm");
            pagedSections.set(22, new TerrainScene.DepthGeometry(paged, 6, 16 * 6, 16 * 2, -16, 6, page, b9));
            models.clear();
            models.add(mesh, part, 3, moving1, unit);
            reference.invalidateCache();
            glGetTextureImage(reference.renderShapes(width, height, camera, pagedSections, forgeExpansion, models),
                    0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
            int c3Out = countPrimitives(() -> mask.renderShapes(width, height, camera, pagedSections,
                    forgeExpansion, models), mixed ? 9 : 65, "phase C3 paged mixed repair");
            glGetTextureImage(c3Out, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
            require(Arrays.equals(expected, actual), "phase C3 paged mixed depth match");
            if (mixed) {
                require(mask.lastSubmittedSections() == 4 && mask.lastQueuedShapeParts() == 1
                        && mask.lastDrawCalls() == 2,
                        "phase C3 paged submitted counts and multi-draw call count");
            }
            countPrimitives(() -> mask.renderShapes(width, height, camera, pagedSections, forgeExpansion, models),
                    reuse ? 0 : 65, "phase C3 paged stationary");

            // Phase C4: Changed unbounded section or NaN/unbounded model forces conservative full redraw.
            sections.set(10, new TerrainScene.DepthGeometry(near, 6, 16 * 2, 16, -16, 0, null, DepthBounds.UNBOUNDED));
            models.clear();
            models.add(mesh, part, 3, moving0, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase C4 warm");
            sections.set(11, new TerrainScene.DepthGeometry(near, 6, 16 * 3, 16, -16, 0, null, DepthBounds.UNBOUNDED));
            models.clear();
            models.add(mesh, part, 3, moving1, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase C4 changed unbounded section forces full redraw");
            sections.set(22, new TerrainScene.DepthGeometry(near, 6, 16 * 6, 16 * 2, -16, 0, null, b9));
            models.clear();
            models.add(mesh, part, 3, moving0, DepthBounds.UNBOUNDED);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase C4 changed unbounded model forces full redraw");
            models.clear();
            models.add(mesh, part, 3, moving0, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase C4 restore bounded warm");
            sections.set(22, new TerrainScene.DepthGeometry(far, 6, 16 * 6, 16 * 2, -16, 0, null, b3));
            models.clear();
            models.add(mesh, part, 3, new Matrix4f(moving1).m30(Float.NaN), unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase C4 non-finite changed model matrix forces full redraw");

            // Phase C5: Non-standard GL state (GL_DEPTH_CLAMP) forces full redraw and never caches.
            models.clear();
            models.add(mesh, part, 3, moving0, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase C5 warm");
            glEnable(GL_DEPTH_CLAMP);
            try {
                sections.set(22, new TerrainScene.DepthGeometry(near, 6, 16 * 6, 16 * 2, -16, 0, null, b9));
                models.clear();
                models.add(mesh, part, 3, moving1, unit);
                countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                        65, "phase C5 nonstandard GL_DEPTH_CLAMP forces full redraw");
            } finally {
                glDisable(GL_DEPTH_CLAMP);
            }

            // Phase C6: Mid-mixed-repair exception invalidates both snapshots; next frame recovers with full redraw.
            mask.invalidateCache();
            sections.clear();
            for (int i = 0; i < 32; i++) {
                sections.add(new TerrainScene.DepthGeometry(original, 6, 16 * (i % 8), 16 * (i / 8), -16, 0, null,
                        i == 31 ? DepthBounds.UNBOUNDED : b6));
            }
            models.clear();
            models.add(mesh, part, 3, moving0, unit);
            countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                    65, "phase C6 warm");
            sections.set(22, new TerrainScene.DepthGeometry(near, 6, 16 * 6, 16 * 2, -16, 0, null, b9));
            models.clear();
            models.add(mesh, part, 3, moving1, unit);
            int[] iterCalls = {0};
            var failingSections = new java.util.AbstractList<TerrainScene.DepthGeometry>() {
                @Override public TerrainScene.DepthGeometry get(int index) { return sections.get(index); }
                @Override public int size() { return sections.size(); }
                @Override public java.util.Iterator<TerrainScene.DepthGeometry> iterator() {
                    int call = ++iterCalls[0];
                    var base = sections.iterator();
                    // Call 1: hasVisibleSection, Call 2: collectPartialSections, Call 3: recordSectionLayer (post-draw!).
                    if (mixed && call == 3) {
                        return new java.util.Iterator<>() {
                            int seen;
                            @Override public boolean hasNext() { return base.hasNext(); }
                            @Override public TerrainScene.DepthGeometry next() {
                                if (++seen == 5) throw new IllegalStateException("Injected post-draw snapshot failure");
                                return base.next();
                            }
                        };
                    }
                    return base;
                }
            };
            if (mixed) {
                boolean threw = false;
                try {
                    mask.renderShapes(width, height, camera, failingSections, forgeExpansion, models);
                } catch (IllegalStateException expectedFailure) {
                    threw = expectedFailure.getMessage().contains("Injected post-draw snapshot failure");
                }
                require(threw, "phase C6 must propagate snapshot failure");
                // Half-updated cache must be invalidated: next frame MUST perform a full 65-primitive redraw!
                reference.invalidateCache();
                glGetTextureImage(reference.renderShapes(width, height, camera, sections, forgeExpansion, models),
                        0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
                int recovered = countPrimitives(() -> mask.renderShapes(width, height, camera, sections,
                        forgeExpansion, models), 65, "phase C6 full recovery after failure");
                glGetTextureImage(recovered, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
                require(Arrays.equals(expected, actual), "phase C6 recovered depth must match");
                // Subsequent stationary + mixed frames must work normally again.
                countPrimitives(() -> mask.renderShapes(width, height, camera, sections, forgeExpansion, models),
                        reuse ? 0 : 65, "phase C6 stationary after recovery");
                sections.set(22, new TerrainScene.DepthGeometry(far, 6, 16 * 6, 16 * 2, -16, 0, null, b3));
                models.clear();
                models.add(mesh, part, 3, moving0, unit);
                reference.invalidateCache();
                glGetTextureImage(reference.renderShapes(width, height, camera, sections, forgeExpansion, models),
                        0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
                int postRecover = countPrimitives(() -> mask.renderShapes(width, height, camera, sections,
                        forgeExpansion, models), 9, "phase C6 mixed repair resumed after recovery");
                glGetTextureImage(postRecover, 0, GL_DEPTH_COMPONENT, GL_FLOAT, actual);
                require(Arrays.equals(expected, actual), "phase C6 post-recovery mixed depth match");
            }
            require(glGetError() == GL_NO_ERROR, "mixed section+model depth repair GL state");
            System.out.println("PASS mixed section+model depth repair (mixed=" + mixed + ", partial=" + partial
                    + ", Forge=" + forgeExpansion + ", apartCalls=" + apartDraws + ", overlapCalls=" + overlapDraws + ")");
        } finally {
            glScissorIndexed(0, savedScissor[0], savedScissor[1], savedScissor[2], savedScissor[3]);
            if (savedScissorEnabled) glEnablei(GL_SCISSOR_TEST, 0); else glDisablei(GL_SCISSOR_TEST, 0);
            for (int b : new int[]{original, near, far, paged, part, partAlt}) glDeleteBuffers(b);
        }
    }

    private static void verifySectionMaskReuse() {
        boolean reuse = Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.reuseSectionDepthMasks", "true"));
        int buffer = glCreateBuffers(), part = glCreateBuffers();
        glNamedBufferStorage(buffer, new float[] {
                2, 2, 6, 14, 2, 6, 14, 14, 6, 2, 2, 6, 14, 14, 6, 2, 14, 6
        }, 0);
        glNamedBufferStorage(part, new float[] {-1, -1, 0, 1, -1, 0, 0, 1, 0}, 0);
        try (var mask = new GeometryDepthMask()) {
            var camera = new SceneCamera();
            var view = new Matrix4f();
            var projection = new Matrix4f().ortho(-8, 8, -8, 8, 1, 32);
            camera.update(view, projection, 8, 8, 0);
            var sections = new ArrayList<>(List.of(new TerrainScene.DepthGeometry(buffer, 6, 0, 0, -16)));
            var models = new GeometryDepthMask.ShapeBatch();
            java.util.function.IntSupplier leaves = () -> mask.renderLeaves(32, 32, camera, sections);
            java.util.function.IntSupplier machines = () -> mask.renderShapes(32, 32, camera, sections, true, models);
            int center = 16 * 32 + 16;
            float[] initial = sectionDepth(countPrimitives(leaves, 2, "initial leaf mask"));
            require(initial[center] < 1 && initial[0] == 1, "leaf coverage");
            for (int i = 0; i < 30; i++) {
                int next = countPrimitives(leaves, reuse ? 0 : 2, "stationary leaves");
                require(Arrays.equals(initial, sectionDepth(next)), "leaf depth unchanged");
            }
            var outside = new TerrainScene.DepthGeometry(buffer, 6, 4096, 0, -16);
            sections.add(0, outside);
            countPrimitives(leaves, reuse ? 0 : 2, "new culled mesh before visible leaves");
            sections.set(0, new TerrainScene.DepthGeometry(buffer, 6, -4096, 0, -16));
            int identical = countPrimitives(leaves, reuse ? 0 : 2, "culled mesh replaced");
            require(Arrays.equals(initial, sectionDepth(identical)), "hidden leaf edits preserve every depth sample");
            sections.set(0, new TerrainScene.DepthGeometry(buffer, 6, 4096, 0, -16, 0, null, DepthBounds.UNBOUNDED));
            countPrimitives(leaves, 4, "unbounded mesh cannot be ignored");
            sections.remove(0);
            countPrimitives(leaves, 2, "removed visible mesh");
            sections.set(0, new TerrainScene.DepthGeometry(buffer, 6, 0, 0, -16));
            countPrimitives(leaves, 2, "new mesh with recycled buffer name");
            countPrimitives(leaves, reuse ? 0 : 2, "stable replacement");
            camera.update(view, projection, 15, 8, 0);
            int moved = countPrimitives(leaves, 2, "camera translation");
            require(sectionDepth(moved)[center] == 1, "no stale silhouette after translation");
            camera.update(view, projection, 8, 8, 0);
            countPrimitives(leaves, 2, "camera return");
            camera.update(view, projection.scale(0.9f), 8, 8, 0);
            countPrimitives(leaves, 2, "projection changed");
            glEnable(GL_DEPTH_CLAMP);
            try {
                countPrimitives(leaves, 2, "nonstandard depth state");
                countPrimitives(leaves, 2, "nonstandard state never reused");
            } finally {
                glDisable(GL_DEPTH_CLAMP);
            }
            countPrimitives(leaves, 2, "standard state restored");
            countPrimitives(() -> mask.renderLeaves(16, 16, camera, sections), 2, "resized");
            countPrimitives(leaves, 2, "size restored");
            mask.invalidateCache();
            countPrimitives(leaves, 2, "resource reload");
            if ((glGetInteger(GL_CONTEXT_PROFILE_MASK) & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0) {
                GL11.glEnable(GL11.GL_POLYGON_STIPPLE);
                try {
                    countPrimitives(leaves, 2, "compatibility polygon stipple");
                } finally {
                    GL11.glDisable(GL11.GL_POLYGON_STIPPLE);
                }
                countPrimitives(leaves, 2, "stippled mask never reused");
            }
            mask.invalidateCache();
            countPrimitives(machines, 2, "machines only");
            countPrimitives(machines, reuse ? 0 : 2, "stationary machines");
            sections.add(outside);
            countPrimitives(machines, reuse ? 0 : 2, "machine update behind camera");
            sections.remove(1);
            countPrimitives(() -> mask.renderShapes(32, 32, camera, sections, false, models),
                    2, "Forge expansion disabled");
            countPrimitives(machines, 2, "Forge expansion restored");
            var mesh = new Object();
            models.add(mesh, part, 3, new Matrix4f().translation(0, 0, -0.9f));
            float[] mixed = sectionDepth(countPrimitives(machines, 3, "machine plus animated part"));
            require(Math.abs(mixed[center] - 0.05f) < 1e-5f, "near model over machine");
            for (int i = 0; i < 30; i++) {
                int next = countPrimitives(machines, reuse && REUSE_SHAPES ? 0 : 3, "stationary mixed scene");
                require(Arrays.equals(mixed, sectionDepth(next)), "mixed machine and model depth unchanged");
            }
            models.clear();
            models.add(mesh, part, 3, new Matrix4f().translation(2, 0, -0.9f));
            float exposed = sectionDepth(countPrimitives(machines, 3, "part moved"))[center];
            require(exposed > 0.1f && exposed < 1, "moving model exposes machine");
            countPrimitives(leaves, 2, "leaves never inherit models");
            countPrimitives(machines, 3, "mixed mask restored");
            int isolated = countPrimitives(() -> mask.renderShapes(32, 32, camera, List.of(), false, models),
                    1, "model only after removing sections");
            require(sectionDepth(isolated)[center] == 1, "discard removed machine depth");
            countPrimitives(machines, 3, "machine returns");
            models.clear();
            countPrimitives(machines, 2, "model removed");
            sections.clear();
            require(countPrimitives(machines, 0, "empty scene") == 0, "no retained empty mask");
            require(mask.reusedSectionMasks() == (reuse ? 35 + (REUSE_SHAPES ? 30 : 0) : 0),
                    "leaf and machine mask counters");
            require(mask.reusedTranslucentMasks() == 0 && mask.reusedShapeMasks() == 0,
                    "section cache never credited as optical or model-only reuse");
            models.add(mesh, part, 3, new Matrix4f().translation(0, 0, -0.9f));
            countPrimitives(machines, 1, "Forge model without sections");
            sections.add(new TerrainScene.DepthGeometry(buffer, 6, 1000, 0, -16));
            countPrimitives(machines, REUSE_SHAPES ? 0 : 1, "culled Forge sections do not affect models");
            sections.set(0, new TerrainScene.DepthGeometry(buffer, 6, 0, 0, -16));
            countPrimitives(machines, 3, "section enters the frustum");
            sections.clear();
            countPrimitives(machines, 1, "visible section leaves the frustum");
            System.out.println("PASS section mask draws, depth and reset, static section reuses="
                    + mask.reusedSectionMasks());
        } finally {
            glDeleteBuffers(part);
            glDeleteBuffers(buffer);
        }
    }

    private static void verifyShapeMaskReuse() {
        long hits = REUSE_SHAPES ? 1 : 0;
        int buffer = glCreateBuffers();
        glNamedBufferStorage(buffer, new float[] {-1f, -1f, 0f, 1f, -1f, 0f, 0f, 1f, 0f}, 0);
        var commands = new GeometryDepthMask.ShapeBatch();
        var mesh = new Object();
        var matrix = new Matrix4f();
        try (var mask = new GeometryDepthMask()) {
            commands.add(mesh, buffer, 3, matrix);
            int depth = mask.renderShapes(WIDTH, 1, null, List.of(), false, commands);
            require(depth != 0 && mask.reusedShapeMasks() == 0, "initial entity mask replay");
            require(Math.abs(readMaskDepth(depth) - 0.5f) < 1e-6f, "entity depth covers the center pixel");
            matrix.translation(2, 0, 0);
            require(mask.renderShapes(WIDTH, 1, null, List.of(), false, commands) == depth
                    && mask.reusedShapeMasks() == hits, "identical recorded part reuses depth mask");

            commands.clear();
            commands.add(mesh, buffer, 3, matrix);
            require(mask.renderShapes(WIDTH, 1, null, List.of(), false, commands) == depth
                    && mask.reusedShapeMasks() == hits, "moving the part replays its mask");
            require(readMaskDepth(depth) == 1f, "moving the part clears the previous silhouette");
            commands.clear();
            commands.add(new Object(), buffer, 3, matrix);
            mask.renderShapes(WIDTH, 1, null, List.of(), false, commands);
            require(mask.reusedShapeMasks() == hits, "new mesh using the same GL buffer name replays its mask");
            mask.renderShapes(WIDTH, 2, null, List.of(), false, commands);
            require(mask.reusedShapeMasks() == hits, "resized framebuffer replays the mask");
            commands.clear();
            require(mask.renderShapes(WIDTH, 2, null, List.of(), false, commands) == 0, "empty replay skips the mask");
            require(glGetError() == GL_NO_ERROR, "shape mask OpenGL errors");
        } finally {
            glDeleteBuffers(buffer);
        }
        System.out.println("Shape mask reuse: static, moved, replaced, resized, and empty draws verified");
    }

    private static void verifyEarlyPass0Fallback() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int replacementColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8);
        int rayDepth = texture(GL_R32F);
        int vao = glCreateVertexArrays();
        int hostProgram = GlProgram.fullscreen("""
                #version 330 core
                out vec4 color;
                void main() {
                    color = vec4(1.0, 0.0, 0.0, 1.0);
                    gl_FragDepth = 0.2;
                }
                """);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        glEnable(GL_DEPTH_TEST);
        glDepthMask(true);
        glDepthFunc(GL_ALWAYS);
        glUseProgram(hostProgram);
        glBindVertexArray(vao);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>()); var stack = stackPush()) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            int[] host = new int[WIDTH], ray = new int[WIDTH];
            float[] traced = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(ray, RTX);
            Arrays.fill(traced, OPAQUE);
            colors(hostColor, host);
            colors(rayColor, ray);
            depths(rayDepth, traced);
            var raster = (Runnable) () -> glDrawArrays(GL_TRIANGLES, 0, 3);
            var sampled = new FramePathStats(2);
            composite.frameStats(sampled);

            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "schedule RTX before Pass 0");
            require(composite.drawPass0Fallback(target, raster), "conditional solid draw");
            require(composite.drawPass0Fallback(target, raster), "conditional cutout draw");
            require(composite.drawPass0Fallback(target, raster), "conditional Pass 1 translucent draw");
            require(composite.pass0WrittenForTest(target), "entity ownership requires the same accepted frame");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - OPAQUE) < 1e-6f,
                    "opaque and Pass 1 translucent draws skip when RTX writes color and depth");
            int reduced = texture(GL_R32F, 11);
            try {
                float[] cells = new float[11];
                Arrays.fill(cells, 0.81f);
                cells[10] = 0.63f;
                depths(reduced, cells);
                colors(hostColor, host);
                require(composite.drawPass0(target, rayColor, reduced, 0.05f, 256f), "DLSS Pass 0");
                require(composite.drawPass0Fallback(target, raster) && composite.pass0WrittenForTest(target),
                        "DLSS suppresses the fallback only with complete GPU coverage");
                require(readColor(0) == RTX && Math.abs(readDepth(WIDTH - 1) - 0.63f) < 1e-5f,
                        "odd-sized reduced depth maps to the final ray");
                cells[10] = Float.NaN;
                depths(reduced, cells);
                colors(hostColor, host);
                require(composite.drawPass0(target, rayColor, reduced, 0.05f, 256f), "invalid reduced ray");
                require(!composite.pass0WrittenForTest(target) && composite.drawPass0Fallback(target, raster)
                        && readColor(0) == 0xff0000, "single invalid DLSS ray restores the entire host draw");
            } finally {
                glDeleteTextures(reduced);
            }
            host[1] = 0x101820;
            ray[1] = 0xffffff;
            traced[1] = 1f;
            colors(hostColor, host);
            colors(rayColor, ray);
            depths(rayDepth, traced);
            glClearTexImage(hostDepth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(1f));
            composite.markDistantTerrain(target);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "daytime DH Pass 0");
            require(readColor(0) == RTX && readColor(1) == host[1] && readDepth(1) == 1f,
                    "DH color survives daytime dome misses without occluding near terrain");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, replacementColor, 0);
            colors(replacementColor, host);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "DH attachment replacement");
            require(readColor(1) == ray[1], "a replacement attachment cannot inherit DH");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
            composite.discardTerrainPreview();
            colors(hostColor, host);
            composite.markNightSky(target);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "night Pass 0");
            require(composite.drawPass0Fallback(target, raster), "conditional night cutout draw");
            require(readColor(0) == RTX && readColor(1) == host[1] && readDepth(1) == 1f,
                    "a white dome behind a leaf must leave the visible night sky and far depth intact");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, replacementColor, 0);
            colors(replacementColor, host);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "replacement color target");
            require(readColor(1) == ray[1], "a different color attachment has no visible night sky to preserve");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
            composite.discardTerrainPreview();
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "next frame without night sky");
            require(readColor(1) == ray[1], "night sky ownership expires with the frame");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, replacementColor, 0);
            require(!composite.drawPass0Fallback(target, raster), "replaced host color must draw normally");
            require(!composite.pass0WrittenForTest(target), "replacement attachment cannot inherit model ownership");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);

            Arrays.fill(traced, 1f);
            depths(rayDepth, traced);
            composite.markNightSky(target);
            colors(hostColor, host);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "all sky night frame");
            require(composite.drawPass0Fallback(target, raster) && readColor(0) == 0xff0000,
                    "a sky-only frame cannot authorize skipping host terrain");
            composite.discardTerrainPreview();
            Arrays.fill(traced, OPAQUE);
            depths(rayDepth, traced);

            glClearTexSubImage(rayColor, 0, 1, 0, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0f, 0f, 0f, 0f));
            colors(hostColor, host);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "schedule unwritten RTX image");
            require(readColor(0) == HOST_BACKGROUND, "incomplete RTX output leaves the whole host target intact");
            require(composite.drawPass0Fallback(target, raster), "conditional fallback draw");
            require(!composite.pass0WrittenForTest(target), "failed Pass 0 must draw the host models too");
            require(readColor(0) == 0xff0000 && Math.abs(readDepth(0) - 0.2f) < 1e-6f,
                    "current-frame fallback writes host color and depth even after a previous accepted frame");
            require(!sampled.status().contains("pass0WrittenSamples=0 "), "earlier accepted draw was sampled");
            var reset = new FramePathStats(1);
            composite.frameStats(reset);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "repeat rejected frame");
            require(!composite.pass0WrittenForTest(target), "unwritten frame stays rejected");
            require(reset.status().contains("pass0WrittenSamples=0 pass0FallbackSamples=0"),
                    "old query does not cross a statistics reset");
            colors(rayColor, ray);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "recover after rejected image");
            require(composite.pass0WrittenForTest(target), "complete frame reclaims Pass 0");
            require(reset.status().contains("pass0WrittenSamples=0 pass0FallbackSamples=1"),
                    "the previous failed draw is counted separately");
            require(glGetError() == GL_NO_ERROR, "conditional Pass 0 OpenGL state");
        } finally {
            glUseProgram(0);
            glBindVertexArray(0);
            glDepthFunc(GL_LESS);
            glDisable(GL_DEPTH_TEST);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteProgram(hostProgram);
            glDeleteVertexArrays(vao);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, replacementColor, hostDepth, rayColor, rayDepth});
        }
        System.out.println("PASS Angelica Pass 0 early RTX output and same-frame GPU conditional fallback");
    }

    private static float readMaskDepth(int texture) {
        try (var stack = stackPush()) {
            var depth = stack.mallocFloat(1);
            glGetTextureSubImage(texture, 0, WIDTH / 2, 0, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            return depth.get(0);
        }
    }

    private static void verifyHostSnapshot(int texture) {
        try (var stack = stackPush()) {
            var rgba = stack.malloc(4);
            glGetTextureSubImage(texture, 0, WIDTH / 2, 0, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            require(rgba.getInt(0) == -1, "standalone draws must leave the white host snapshot intact");
        }
    }

    private static void verifySharedOpaqueDepth(int format) throws ReflectiveOperationException {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(format);
        int rayColor = texture(GL_RGBA8), rayDepth = texture(GL_R32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        var frame = new CompositeDepthFrame<CompositeDepthFrame.Target>();
        try (var composite = new TerrainComposite(frame)) {
            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[] {1f, 1f, 1f, 1f});
            glClearTexImage(rayColor, 0, GL_RGBA, GL_FLOAT, new float[] {0f, 1f, 0f, 1f});
            glClearTexImage(rayDepth, 0, GL_RED, GL_FLOAT, new float[] {OPAQUE});
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {OPAQUE});
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, true, 0, 0, null,
                    false, true, null, false), "capture opaque terrain for late draws");
            int opaque = composite.weatherWorldDepth();
            require(glGetTextureLevelParameteri(opaque, 0, GL_TEXTURE_INTERNAL_FORMAT) == format,
                    "opaque snapshot preserves host depth precision");
            require(Math.abs(readMaskDepth(opaque) - OPAQUE) < 1e-6f, "weather sees original opaque depth");

            // Simulate the coordinator publishing a successful opaque pass.
            var publish = CompositeDepthFrame.class.getDeclaredMethod("opaqueCaptured", Object.class);
            publish.setAccessible(true);
            publish.invoke(frame, target);
            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[] {1f, 0f, 0f, 1f});
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {GLASS});
            glClearTexImage(rayDepth, 0, GL_RED, GL_FLOAT, new float[] {GLASS});
            composite.drawChest(target, rayColor, rayDepth, 0.05f, 256f, opaque);
            require(readColor(WIDTH / 2) == 0xff0000, "occluded chest keeps host color");
            composite.drawChest(target, rayColor, rayDepth, 0.05f, 256f, rayDepth);
            require(readColor(WIDTH / 2) == 0x00ff00, "visible chest uses RTX color");
            verifyHostSnapshot(composite.weatherHostColor());

            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[] {1f, 0f, 0f, 1f});
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {OPAQUE});
            // A foreground entity covers only the first water pixel.
            glTextureSubImage2D(hostDepth, 0, 0, 0, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, new float[] {GLASS});
            var capture = composite.captureBeforeTranslucent(target);
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {WATER});
            composite.captureAfterTranslucent(capture);
            glClearTexImage(rayDepth, 0, GL_RED, GL_FLOAT, new float[] {WATER});
            require(composite.drawWater(target, rayColor, rayDepth, rayDepth, new CameraInfoParameterizedEXT(), 1f, 0f),
                    "standalone water capture");
            require(readColor(0) == 0xff0000, "occluded water keeps host color");
            require(readColor(WIDTH / 2) == 0x00ff00, "visible water uses RTX color");
            verifyHostSnapshot(composite.weatherHostColor());
            System.out.println("PASS standalone chest and water preserve opaque host color");
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {GLASS});
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    false, true, null, false), "capture later depth into the scratch texture");
            require(Math.abs(readMaskDepth(composite.weatherWorldDepth()) - GLASS) < 1e-6f,
                    "the scratch snapshot holds the updated depth");
            require(Math.abs(readMaskDepth(opaque) - OPAQUE) < 1e-6f,
                    "later depth capture leaves the shared opaque snapshot intact");
            require(glGetError() == GL_NO_ERROR, "opaque snapshot supports the host depth format");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[] {hostColor, hostDepth, rayColor, rayDepth});
        }
        System.out.println("PASS shared opaque depth snapshot, hex format " + Integer.toHexString(format));
    }

    private static void verifySectionDraws() {
        int buffer = glCreateBuffers();
        float[] triangles = {
                0f,0f,0f, 8f,0f,0f, 8f,8f,0f,
                0f,0f,0f, 8f,8f,0f, 0f,8f,0f
        };
        float[] page = new float[triangles.length*2];
        System.arraycopy(triangles,0,page,triangles.length,triangles.length);
        glNamedBufferStorage(buffer,page,0);
        try (var mask = new GeometryDepthMask()) {
            var camera = new SceneCamera();
            camera.update(new Matrix4f(),new Matrix4f().ortho(-24,24,-6,12,1,80),0.5,0.75,0.25);
            TerrainScene.DepthStorage storage = (start,count) -> {};
            var expected = new float[96*36*2];
            var actual = new float[expected.length];
            for (int count : new int[]{1,101}) {
                var glass = new java.util.ArrayList<TerrainScene.DepthGeometry>();
                for (int i=0; i<3; i++) for (int j=0; j<count; j++) {
                    glass.add(new TerrainScene.DepthGeometry(buffer,6,16*(i-1),0,-16-i*4,6,count == 1 ? null : storage));
                }
                int label = mask.renderPhysicalTranslucency(96,36,camera,List.of(),glass,List.of(),0,false);
                glGetTextureImage(label,0,GL_RG,GL_FLOAT,count == 1 ? expected : actual);
            }
            require(expected[2*(14*96+54)] < 1f && Arrays.equals(expected,actual), "page offsets and scalar depths agree");
            require(mask.savedSectionDraws() >= 299, "multi-draw crosses uniform batches");
            var unresolved = new java.util.ArrayList<TerrainSection.Build>();
            for (int i=0; i<200; i++) unresolved.add(new TerrainSection.Build(-16,0,-32,new Object(),i));
            int pending = mask.renderTranslucentFallback(96,36,camera,List.of(),unresolved,false);
            var marked = new float[96*36];
            glGetTextureImage(pending,0,GL_DEPTH_COMPONENT,GL_FLOAT,marked);
            require(marked[14*96+30] < 1f && marked[14*96+87] == 1f, "instanced bounds preserve adjacent pixels");
            require(glGetError() == GL_NO_ERROR, "section batching GL errors");
            System.out.println("PASS multi-draw terrain masks, instanced unresolved bounds and subrange offsets");
        } finally {
            glDeleteBuffers(buffer);
        }
    }

    private static void verifyTranslucentMaskReuse() {
        verifySectionDraws();
        int buffer = glCreateBuffers(), preview = glCreateTextures(GL_TEXTURE_2D);
        float[] triangles = {
                -8f, -5f, -20f, 8f, -5f, -20f, 8f, 5f, -20f,
                -8f, -5f, -20f, 8f, 5f, -20f, -8f, 5f, -20f
        };
        glNamedBufferStorage(buffer, triangles, GL_DYNAMIC_STORAGE_BIT);
        glTextureStorage2D(preview, 1, GL_DEPTH_COMPONENT32F, 64, 32);
        try (var mask = new GeometryDepthMask()) {
            var camera = new SceneCamera();
            var view = new Matrix4f();
            var projection = new Matrix4f().ortho(-16, 16, -8, 8, 1, 64);
            camera.update(view, projection, 0, 0, 0);
            var glass = List.of(new TerrainScene.DepthGeometry(buffer, 6, 0, 0, 0));
            var expected = new float[64 * 32 * 2];
            var actual = new float[expected.length];

            int physical = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            glGetTextureImage(physical, 0, GL_RG, GL_FLOAT, expected);
            mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            int reused = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            glGetTextureImage(reused, 0, GL_RG, GL_FLOAT, actual);
            int center = (16 * 64 + 32) * 2;
            require(reused == physical && mask.reusedTranslucentMasks() == 2 && Arrays.equals(expected, actual),
                    "static physical mask reuses all depth and classification pixels from frame 2 onward");
            require(expected[center] < 1f && expected[center + 1] == 1f, "center starts with stained glass");

            glDepthRange(0, 0.5);
            try {
                mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
                glGetTextureImage(physical, 0, GL_RG, GL_FLOAT, actual);
                require(mask.reusedTranslucentMasks() == 2 && Math.abs(actual[center] * 2f - expected[center]) < 1e-6f,
                        "changed depth range redraws the physical mask");
            } finally {
                glDepthRange(0, 1);
            }
            mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            for (int i = 2; i < triangles.length; i += 3) triangles[i] = -12f;
            glNamedBufferSubData(buffer, 0, triangles);
            glass = List.of(new TerrainScene.DepthGeometry(buffer, 6, 0, 0, 0));
            mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            glGetTextureImage(physical, 0, GL_RG, GL_FLOAT, actual);
            require(mask.reusedTranslucentMasks() == 2 && actual[center] < expected[center],
                    "replacement geometry with the same buffer name redraws the mask");
            float movedMeshDepth = actual[center];

            camera.update(view, projection, 0, 0, 2);
            mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            glGetTextureImage(physical, 0, GL_RG, GL_FLOAT, actual);
            require(mask.reusedTranslucentMasks() == 2 && actual[center] > movedMeshDepth,
                    "camera translation redraws even when its projection matrix is unchanged");

            try (var stack = stackPush()) {
                var rg = stack.mallocFloat(2);
                int firstClear = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), List.of(), glass, preview, false);
                require(glGetTextureLevelParameteri(firstClear, 0, GL_TEXTURE_INTERNAL_FORMAT) == GL_RG32F,
                        "clear glass uses the 64-bit RG32F surface mask");
                glGetTextureSubImage(firstClear, 0, 32, 16, 0, 1, 1, 1, GL_RG, GL_FLOAT, rg);
                require(rg.get(0) < 1f && rg.get(1) == 2f && mask.reusedTranslucentMasks() == 2,
                        "clear glass writes depth and surface class 2.0");
                int reusedClear = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), List.of(), glass, preview, false);
                require(reusedClear == firstClear && mask.reusedTranslucentMasks() == 3,
                        "stationary clear glass reuses the RG32F mask while TerrainComposite reads live preview depth");
                int noClear = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), List.of(), glass, 0, false);
                require(noClear == 0 && mask.reusedTranslucentMasks() == 3,
                        "disabling preview depth skips clear glass instead of returning the cached clear-glass mask");
            }
            int water = mask.renderWater(64, 32, camera, glass, true);
            for (int i = 0; i < 2; i++) require(mask.renderWater(64, 32, camera, glass, true) == water,
                    "stationary water reuses the depth-only texture");
            require(mask.reusedTranslucentMasks() == 5, "water-only mask also reuses immediately on stationary frames");
            int resized = mask.renderWater(32, 16, camera, glass, true);
            require(glGetTextureLevelParameteri(resized, 0, GL_TEXTURE_WIDTH) == 32
                    && mask.reusedTranslucentMasks() == 5, "viewport resize invalidates the cache");
            int fallback = mask.renderTranslucentFallback(32, 16, camera, glass, List.of(), true);
            require(fallback != 0 && mask.reusedTranslucentMasks() == 5, "backface modes cannot share a water texture");
            require(mask.renderTranslucentFallback(32, 16, camera, glass, List.of(), true) == fallback
                    && mask.reusedTranslucentMasks() == 6, "stationary fallback masks reuse identical geometry");
            mask.renderTranslucentFallback(32, 16, camera, glass,
                    List.of(new TerrainSection.Build(0, 0, -16, new Object(), 1)), true);
            require(mask.reusedTranslucentMasks() == 6, "pending sections invalidate fallback depth");
            var visible = glass;
            var hidden = new TerrainScene.DepthGeometry(glass.get(0).buffer(), 6, 8192, 0, -16);
            var mixed = new ArrayList<>(glass);
            mixed.add(hidden);
            int wet = mask.renderWater(32, 16, camera, mixed, true);
            countPrimitives(() -> mask.renderWater(32, 16, camera, visible, true), 0, "dropped hidden water mesh");
            require(wet != 0 && mask.reusedTranslucentMasks() == 7, "water mask reuse after offscreen removal");
            int optics = mask.renderPhysicalTranslucency(32, 16, camera, glass, List.of(), List.of(), 0, true);
            countPrimitives(() -> mask.renderPhysicalTranslucency(32, 16, camera, visible,
                    List.of(hidden), List.of(), 0, true), 0, "added hidden tinted glass");
            require(optics != 0 && mask.reusedTranslucentMasks() == 8, "glass culling respects material groups");
            require(glGetError() == GL_NO_ERROR, "translucent mask cache OpenGL state");
        } finally {
            glDeleteTextures(preview);
            glDeleteBuffers(buffer);
        }
        System.out.println("PASS translucent mask reuse (including RG32F clear glass), geometry and camera invalidation");
    }

    private static void verifyDistantWaterMaskReuse() {
        int buffer = glCreateBuffers();
        // Horizontal water quad at y=63.87 covering negative world coordinates (-256..-64, -320..-128).
        float[] triangles = {
                0f, 63.87f, 0f, 192f, 63.87f, 0f, 192f, 63.87f, 192f,
                0f, 63.87f, 0f, 192f, 63.87f, 192f, 0f, 63.87f, 192f
        };
        glNamedBufferStorage(buffer, triangles, 0);
        try (var mask = new GeometryDepthMask()) {
            var projection = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 256f);
            var view = new Matrix4f().lookAt(0f, 0f, 0f, -160f, -116f, -224f, 0f, 1f, 0f);
            var camera = new SceneCamera();
            camera.update(view, projection, 0.0, 180.0, 0.0);
            camera.parameters().farPlane = 2048f;
            var tileA = new TerrainScene.DepthGeometry(buffer, 6, -256, 0, -320);
            var listA = List.of(tileA);

            int first = mask.renderDistantWater(64, 36, camera, listA);
            require(first != 0 && mask.distantWaterDraws() == 1 && mask.reusedDistantWaterMasks() == 0,
                    "first distant water mask renders and caches immediately");
            var expected = new float[64 * 36];
            glGetTextureImage(first, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
            boolean hitWater = false;
            for (float d : expected) if (d > 0f && d < 1f) { hitWater = true; break; }
            require(hitWater, "negative-coordinate distant water tile rasterizes into depth mask");

            // Frame 2: identical camera, farPlane, and object identity -> reuse hit without redrawing.
            int reused = mask.renderDistantWater(64, 36, camera, listA);
            require(reused == first && mask.distantWaterDraws() == 1 && mask.reusedDistantWaterMasks() == 1,
                    "static distant water mask reuses cached depth texture");

            // Invalidation 1: farPlane change with identical rasterProjection must redraw.
            camera.parameters().farPlane = 4096f;
            int afterFar = mask.renderDistantWater(64, 36, camera, listA);
            require(afterFar != 0 && mask.distantWaterDraws() == 2 && mask.reusedDistantWaterMasks() == 1,
                    "farPlane change invalidates distant water mask cache");
            var farDepths = new float[64 * 36];
            glGetTextureImage(afterFar, 0, GL_DEPTH_COMPONENT, GL_FLOAT, farDepths);
            require(!Arrays.equals(expected, farDepths), "farPlane change produces distinct depth encoding");

            // Invalidation 2: camera translation invalidates cache.
            camera.update(view, projection, 1.0, 180.0, 0.0);
            camera.parameters().farPlane = 4096f;
            mask.renderDistantWater(64, 36, camera, listA);
            require(mask.distantWaterDraws() == 3, "camera move invalidates distant water mask cache");

            // Invalidation 3: replaced DepthGeometry object with SAME GL buffer ID and list size must invalidate.
            var tileB = new TerrainScene.DepthGeometry(buffer, 6, -256, 0, -320);
            mask.renderDistantWater(64, 36, camera, List.of(tileB));
            require(mask.distantWaterDraws() == 4, "replaced DepthGeometry identity invalidates cache");

            // Invalidation 4: target resize invalidates cache.
            mask.renderDistantWater(60, 36, camera, List.of(tileB));
            require(mask.distantWaterDraws() == 5, "target resize invalidates cache");

            // Invalidation 5: non-standard depth range invalidates cache.
            glDepthRange(0.1, 0.9);
            try {
                mask.renderDistantWater(60, 36, camera, List.of(tileB));
                require(mask.distantWaterDraws() == 6, "non-standard GL depth range invalidates cache");
            } finally {
                glDepthRange(0.0, 1.0);
            }

            // Invalidation 6: explicit invalidateCache() (world reset / reload) forces redraw.
            mask.renderDistantWater(60, 36, camera, List.of(tileB)); // fresh standard-state cache entry (draw 7)
            mask.renderDistantWater(60, 36, camera, List.of(tileB)); // reuse hit (reuse 2)
            require(mask.distantWaterDraws() == 7 && mask.reusedDistantWaterMasks() == 2,
                    "standard state restores distant water mask reuse");
            mask.invalidateCache();
            mask.renderDistantWater(60, 36, camera, List.of(tileB));
            require(mask.distantWaterDraws() == 8, "explicit world/reload cache invalidation forces redraw");
            require(glGetError() == GL_NO_ERROR, "distant water mask reuse OpenGL errors");
        } finally {
            glDeleteBuffers(buffer);
        }
        System.out.println("PASS distant water mask reuse, farPlane/camera/identity/resize/state/reload invalidation");
    }

    private static void verifyBatchedShapeDepth() {
        int buffer = glCreateBuffers();
        glNamedBufferStorage(buffer, new float[] {
                -0.20f, -1f, 0f, 0.20f, -1f, 0f, 0f, 1f, 0f,
                -1f, -1f, 0f, -0.5f, -1f, 0f, -0.75f, 1f, 0f
        }, 0);
        var commands = new GeometryDepthMask.ShapeBatch();
        var mesh = new Object();
        var matrix = new Matrix4f();
        for (int i = 0; i < 65; i++) {
            float x = (i % 11 - 5) * 0.16f;
            commands.add(mesh, buffer, 3, matrix.translation(x, 0, 0.7f - i * 0.014f));
        }
        // Same VBO, different range. This draw must keep its own transform and vertex count.
        commands.add(mesh, buffer, 6, matrix.translation(0, 0, -0.62f));
        for (int i = 0; i < 4; i++) {
            commands.add(mesh, buffer, 3, matrix.translation(0.80f, 0, -0.32f - i * 0.08f));
        }
        try (var reference = new GeometryDepthMask(false); var batched = new GeometryDepthMask(true)) {
            int plainDepth = reference.renderShapes(WIDTH, 1, null, List.of(), false, commands);
            int batchedDepth = batched.renderShapes(WIDTH, 1, null, List.of(), false, commands);
            var plain = new float[WIDTH];
            var result = new float[WIDTH];
            glGetTextureImage(plainDepth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, plain);
            glGetTextureImage(batchedDepth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, result);
            require(Arrays.equals(plain, result), "batched shape depth equals individual draws");
            require(plain[WIDTH / 2] < 0.3f && plain[2] < 0.2f, "fixture covers separate depths and the six-vertex draw");
            require(reference.savedShapeDraws() == 0 && batched.savedShapeDraws() == 66,
                    "70 interleaved shapes are grouped and drawn in four calls (32 + 32 + 5 + 1)");
            require(glGetError() == GL_NO_ERROR, "batched shape mask OpenGL errors");

            // Also verify heavily interleaved multi-part models ([A, B, C] x 10 = 30 draws -> 3 instanced calls).
            int bufferB = glCreateBuffers();
            int bufferC = glCreateBuffers();
            try {
                glNamedBufferStorage(bufferB, new float[] {
                        -0.18f, -1f, 0f, 0.18f, -1f, 0f, 0f, 1f, 0f
                }, 0);
                glNamedBufferStorage(bufferC, new float[] {
                        -0.15f, -1f, 0f, 0.15f, -1f, 0f, 0f, 1f, 0f
                }, 0);
                var interleaved = new GeometryDepthMask.ShapeBatch();
                for (int i = 0; i < 10; i++) {
                    float x = (i - 4.5f) * 0.18f;
                    interleaved.add(mesh, bufferC, 3, matrix.translation(x, 0, 0.6f - i * 0.05f));
                    interleaved.add(mesh, buffer, 3, matrix.translation(x + 0.02f, 0, 0.55f - i * 0.05f));
                    interleaved.add(mesh, bufferB, 3, matrix.translation(x - 0.02f, 0, 0.50f - i * 0.05f));
                }
                long beforeSaved = batched.savedShapeDraws();
                int plainInterleaved = reference.renderShapes(WIDTH, 1, null, List.of(), false, interleaved);
                int groupedInterleaved = batched.renderShapes(WIDTH, 1, null, List.of(), false, interleaved);
                glGetTextureImage(plainInterleaved, 0, GL_DEPTH_COMPONENT, GL_FLOAT, plain);
                glGetTextureImage(groupedInterleaved, 0, GL_DEPTH_COMPONENT, GL_FLOAT, result);
                require(Arrays.equals(plain, result), "grouped multi-buffer shape depth equals individual draws");
                require(batched.savedShapeDraws() - beforeSaved == 27,
                        "30 interleaved 3-part shapes collapse into 3 instanced calls (saving 27 draws)");
            } finally {
                glDeleteBuffers(bufferB);
                glDeleteBuffers(bufferC);
            }
        } finally {
            glDeleteBuffers(buffer);
        }
        System.out.println("Batched shape masks: exact depth match with grouped instancing (4/70 and 3/30 draw calls)");
    }

    private static void verifyTerrainColorOwnership() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F);
        int rayWidth = 11;
        int lowResolutionDepth = texture(GL_R32F, rayWidth);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            int[] host = new int[WIDTH];
            int[] rtx = new int[WIDTH];
            float[] rasterDepth = new float[WIDTH];
            float[] tracedDepth = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(rasterDepth, OPAQUE);
            Arrays.fill(tracedDepth, 0.907f); // Valid correspondence with a fractional legacy confidence.
            colors(hostColor, host);
            colors(rtxColor, rtx);
            depths(hostDepth, rasterDepth);
            depths(rtxDepth, tracedDepth);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "terrain ownership framebuffer");

            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, false, null, false), "legacy compatibility draw");
            int legacyColor = readColor(0);
            require(!composite.matchedTerrain(), "a submitted query alone is not proof");
            glFinish(); // fixture only: readback of color need not publish the occlusion query on NVIDIA
            composite.prepareTerrainTarget(target);
            require(composite.matchedTerrain(), "first ready terrain query collected before the next host draw");
            require(legacyColor != HOST_BACKGROUND && legacyColor != RTX, "fixture exercises legacy color mixing");

            colors(hostColor, host);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "uncovered terrain draw");
            require(readColor(0) == HOST_BACKGROUND, "compatible depth alone keeps host color without terrain coverage");

            require(!composite.canSuppressHostColor(), "RTX pixels alone cannot replace an uncovered host");
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(composite.canSuppressHostColor(), "confirmed RTX and covered preview allow depth only");
            int replacement = texture(GL_DEPTH_COMPONENT32F);
            try {
                glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, replacement, 0);
                var changed = TerrainComposite.currentTarget(fbo, WIDTH, 1);
                require(changed != null && !changed.equals(target), "same-size replacement depth target");
                composite.prepareTerrainTarget(changed);
                require(!composite.matchedTerrain() && !composite.canSuppressHostColor(),
                        "same-size attachment change revokes the old coverage");
                composite.discardTerrainPreview();
                depths(replacement, rasterDepth);
                colors(hostColor, host);
                require(composite.drawTerrain(changed, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, false, null, false), "pending replacement query");
            } finally {
                glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
                glDeleteTextures(replacement);
            }
            glFinish();
            composite.prepareTerrainTarget(target);
            require(!composite.matchedTerrain(), "do not adopt the pending replacement query after switching back");
            Arrays.fill(tracedDepth, 1f);
            depths(rtxDepth, tracedDepth);
            colors(hostColor, host);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, false, null, false), "unwritten warmup frame");
            glFinish();
            composite.prepareTerrainTarget(target);
            require(!composite.matchedTerrain(), "empty trace keeps host color");
            Arrays.fill(tracedDepth, 0.907f);
            depths(rtxDepth, tracedDepth);
            colors(hostColor, host);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, false, null, false), "warmup recovery");
            glFinish();
            composite.prepareTerrainTarget(target);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(composite.canSuppressHostColor(), "first retry confirms the restored trace");
            composite.resetCoverage();
            require(!composite.canSuppressHostColor(), "reset revokes the old world's coverage");
            composite.discardTerrainPreview();
            colors(hostColor, host);
            System.out.println("PASS terrain query re-entry, replaced depth and pending query invalidation");

            composite.captureTerrainPreview(target);
            host[1] = HOST_OVERLAY;
            host[2] = HOST_OVERLAY;
            rasterDepth[2] = GLASS;
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "covered terrain draw");
            require(readColor(0) == RTX, "covered terrain uses only RTX color with fractional confidence");
            require(readColor(1) == HOST_OVERLAY, "same-depth host overlays stay visible");
            require(readColor(2) == HOST_OVERLAY, "host depth changes stay visible");

            colors(hostColor, host);
            Arrays.fill(tracedDepth, 1f);
            depths(rtxDepth, tracedDepth);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "covered terrain with missing RTX depth");
            require(readColor(0) == HOST_BACKGROUND, "missing RTX depth preserves the host frame");
            Arrays.fill(host, HOST_BACKGROUND);
            for (int x = 0; x < WIDTH; x++) rasterDepth[x] = 0.993f + x * 0.00035f;
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            composite.captureTerrainPreview(target);
            float[] grazingDepth = new float[rayWidth];
            Arrays.fill(grazingDepth, 1f);
            grazingDepth[5] = rasterDepth[10] + 0.00024f;
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "covered grazing plane draw");
            require(readColor(10) == RTX, "same-plane jitter at half resolution keeps RTX color");

            colors(hostColor, host);
            grazingDepth[5] = rasterDepth[10] - 0.001f;
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "foreign grazing depth draw");
            require(readColor(10) == HOST_BACKGROUND, "depth outside the projected plane footprint keeps host color");

            // An unproven terrain draw still needs depth correspondence, even at reduced resolution.
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rasterDepth, 0.40f);
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            composite.captureTerrainPreview(target);
            Arrays.fill(grazingDepth, 0.99f); // Unrelated distant RTX background behind missing chunk.
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "unproven foreground chunk draw");
            require(readColor(0) == HOST_BACKGROUND && readColor(10) == HOST_BACKGROUND,
                    "missing foreground chunk must stay empty instead of borrowing distant RTX background");

            // Covered depth-only terrain trusts RTX color where an entire ray footprint
            // disagrees with host depth, including nearly edge-on cutout surfaces.
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rasterDepth, OPAQUE);
            rasterDepth[12] = 0.99f; // 1px cutout hole showing background wall flanked by OPAQUE leaf pixels.
            // Host cutout missed RTX terrain at 16-17. Both renderers miss at 18.
            rasterDepth[16] = rasterDepth[17] = rasterDepth[18] = 1f;
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            composite.captureTerrainPreview(target, true);
            host[1] = HOST_OVERLAY;
            host[2] = HOST_OVERLAY;
            host[17] = HOST_OVERLAY;
            rasterDepth[2] = GLASS;
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            Arrays.fill(grazingDepth, 0.99f);
            grazingDepth[9] = 1f;
            grazingDepth[10] = 1f;
            grazingDepth[3] = 0.25f;
            grazingDepth[4] = 0.25f;
            grazingDepth[5] = 0.25f;
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false, TerrainComposite.WorldOutput.CHECK_ALPHA),
                    "depth-only reduced-resolution cutout draw with marked RTX output");
            require(readColor(0) == RTX, "covered edge with no matching nearby ray uses reconstructed RTX color");
            require(readColor(20) == RTX, "covered edge with a sky ray uses reconstructed RTX color");
            require(readColor(8) == RTX, "covered edge with a nearer ray uses reconstructed RTX color");
            require(readColor(16) == RTX, "RTX covers a cutout gap where the host wrote no depth");
            require(readColor(17) == HOST_OVERLAY, "a color-only host overlay on an RTX hit over sky stays visible");
            require(readColor(18) == HOST_BACKGROUND, "the host still draws the sky where both renderers miss");
            try (var stack = stackPush()) {
                var depth = stack.mallocFloat(1);
                glReadPixels(16, 0, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
                require(depth.get(0) == 1f, "RTX cutout color over sky leaves host depth available to later draws");
            }
            require(readColor(1) == HOST_OVERLAY, "depth-only terrain still preserves same-depth host overlays");
            require(readColor(2) == HOST_OVERLAY, "depth-only terrain still preserves foreground host entities");

            colors(hostColor, host);
            glClearTexImage(rtxColor, 0, GL_RGBA, GL_FLOAT,
                    new float[] {0x17 / 255f, 0xdc / 255f, 0x64 / 255f, 0f});
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false, TerrainComposite.WorldOutput.CHECK_ALPHA),
                    "depth-only reduced-resolution draw with unwritten RTX output");
            require(readColor(16) == HOST_BACKGROUND && readColor(17) == HOST_OVERLAY,
                    "unwritten RTX output cannot fill the sky or overwrite host overlays");
            colors(rtxColor, rtx);

            colors(hostColor, host);
            Arrays.fill(tracedDepth, 1f);
            tracedDepth[16] = tracedDepth[17] = 0.99f;
            depths(rtxDepth, tracedDepth);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "depth-only native-resolution cutout draw");
            require(readColor(0) == RTX && readColor(1) == HOST_OVERLAY && readColor(2) == HOST_OVERLAY,
                    "native-resolution terrain uses RTX color and preserves host overlays");
            require(readColor(16) == RTX && readColor(17) == HOST_OVERLAY && readColor(18) == HOST_BACKGROUND,
                    "native-resolution cutout gap uses RTX color while preserving the overlay and sky");

            composite.markNightSky(target);
            colors(hostColor, host);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "night cutout draw");
            require(readColor(0) == HOST_BACKGROUND && readColor(16) == RTX && readColor(17) == HOST_OVERLAY,
                    "night sky replaces dome misses only, preserving traced hits and overlays");
            colors(hostColor, host);
            Arrays.fill(tracedDepth, 0f);
            depths(rtxDepth, tracedDepth);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "depth-only unwritten RTX warmup draw");
            require(readColor(0) == HOST_BACKGROUND && readColor(16) == HOST_BACKGROUND,
                    "unwritten RTX depth still skips both covered host surfaces and cutout gaps");
            composite.discardTerrainPreview();
            composite.setProjection(70f, 1f);
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rasterDepth, 0.9998f);
            rasterDepth[9] = 0.9f;
            rasterDepth[10] = (256f - 0.05f * 256f / 96f) / (256f - 0.05f);
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            depths(rtxDepth, rasterDepth);
            composite.markDistantTerrain(target);
            composite.distantFade(64f, 128f);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "DH transition");
            require(readColor(9) == RTX && readColor(11) == HOST_BACKGROUND
                    && Math.abs((readColor(10) >> 16) - 134) <= 2, "near RTX, midpoint blend and distant DH");
            require(Math.abs(readDepth(10) - rasterDepth[10]) < 1e-6f, "DH fade preserves opaque depth");
            colors(hostColor, host);
            Arrays.fill(grazingDepth, 0.9998f);
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "DH reduced-resolution transition");
            require(readColor(9) == RTX && readColor(11) == HOST_BACKGROUND
                    && Math.abs((readColor(10) >> 16) - 134) <= 2, "DH follows output depth at reduced resolution");
            composite.distantDepth(rtxDepth, -(256f + 0.05f) / (256f - 0.05f), -25.6f / (256f - 0.05f), false);
            composite.distantRtx(100f, 0f, 0f, -1L, -1L);
            colors(hostColor, host);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false) && readColor(10) == RTX && readColor(11) == RTX,
                    "DH mesh submission keeps near RTX at the transition");
            composite.discardTerrainPreview();
            Arrays.fill(rasterDepth, 1f);
            depths(hostDepth, rasterDepth);
            colors(hostColor, host);
            composite.markDistantTerrain(target);
            composite.distantDepth(rtxDepth, -(256f + 0.05f) / (256f - 0.05f), -25.6f / (256f - 0.05f), false);
            composite.distantRtx(100f, 0f, 0f, -1L, -1L);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            host[12] = HOST_OVERLAY;
            colors(hostColor, host);
            composite.distantDepth(rtxDepth, -1.0f, -0.01f, false);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false) && readColor(11) == HOST_BACKGROUND,
                    "DH surface in front rejects an unrelated far ray");
            composite.distantDepth(rtxDepth, -(256f + 0.05f) / (256f - 0.05f), -25.6f / (256f - 0.05f), false);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false) && readColor(11) == RTX && readColor(12) == HOST_OVERLAY
                    && readDepth(11) == 1f, "DH far hits keep host overlays and depth");
            // Forge17 preview8 uses a reversed projection even with default GL clip control.
            float viewZ = 0.05f * 256f / (256f - 0.9998f * (256f - 0.05f));
            for (boolean zeroToOne : new boolean[] {false, true}) {
                float ndc = 7.539045f / viewZ - 0.0052059665f;
                Arrays.fill(grazingDepth, zeroToOne ? ndc : ndc * 0.5f + 0.5f);
                depths(lowResolutionDepth, grazingDepth);
                colors(hostColor, host);
                composite.distantDepth(lowResolutionDepth, 0.0052059665f, 7.539045f, zeroToOne);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false) && readColor(11) == RTX,
                        "DH reverse depth matches for clip control zeroToOne=" + zeroToOne);
            }
            int lodColor = texture(GL_RGBA8);
            try {
                int[] lod = new int[WIDTH];
                Arrays.fill(lod, HOST_BLEND);
                colors(lodColor, lod);
                composite.distantColor(lodColor);
                composite.distantLayers(CameraInfoParameterizedEXT.builder()
                        .forward(0, 0, 1).right(1, 0, 0).up(0, 1, 0).build(), 112f, 0f, 1f, 0f, 1f);
                colors(hostColor, host);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "independent DH color");
                require(readColor(11) == RTX
                        && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                        "traced DH land uses full RTX lighting while preserving overlays and depth");
                composite.distantLayers(CameraInfoParameterizedEXT.builder()
                        .forward(0, 0, 1).right(1, 0, 0).up(0, 1, 0).build(), 48f, 0f, 1f, 0f, 1f);
                colors(hostColor, host);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false) && readColor(11) == RTX
                        && readColor(12) == HOST_OVERLAY, "traced far DH land retains full RTX color");
                Arrays.fill(grazingDepth, 7.539045f / 85f - 0.0052059665f);
                depths(lowResolutionDepth, grazingDepth);
                colors(hostColor, host);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false) && readColor(11) == HOST_BLEND
                        && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                        "closer DH surface supplies its own color when the traced mesh is incomplete");
                composite.reconstruction(true);
                for (boolean complete : new boolean[] {false, true, false}) {
                    composite.distantRtx(70f, 0f, 0f, -1L, -1L, complete);
                    colors(hostColor, host);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            0, 0, null, false, true, null, false)
                            && readColor(11) == (complete ? RTX : HOST_BLEND)
                            && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                            "a mismatched ray needs current, complete DH submission outside the clipped rim");
                }
                composite.distantRtx(100f, 0f, 0f, -1L, -1L, true);
                colors(hostColor, host);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false) && readColor(11) == HOST_BLEND,
                        "full submission does not cover clipped inner terrain");
                composite.distantRtx(100f, 0f, 0f, -1L, -1L);
                composite.reconstruction(false);
                int fullLod = texture(GL_R32F);
                try {
                    float[] samples = new float[WIDTH];
                    composite.distantDepth(fullLod, 0.0052059665f, 7.539045f, true);
                    Arrays.fill(grazingDepth, 0.9998f);
                    depths(lowResolutionDepth, grazingDepth);
                    for (int depth : new int[]{rtxDepth, lowResolutionDepth}) {
                        for (int neighbor : new int[]{10, 12}) {
                            Arrays.fill(samples, 7.539045f / 85f - 0.0052059665f);
                            samples[neighbor] = 7.539045f / viewZ - 0.0052059665f;
                            depths(fullLod, samples);
                            colors(hostColor, host);
                            require(composite.drawTerrain(target, rtxColor, depth, 0.05f, 256f, false,
                                    0, 0, null, false, true, null, false) && readColor(11) == HOST_BLEND
                                    && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                                    "one adjacent far hit cannot overwrite a foreground DH silhouette");
                        }
                    }
                    // The jittered hit can also agree with the foreground. A reduced
                    // ray must use the same layer in both phases of the jitter.
                    Arrays.fill(samples, 7.539045f / viewZ - 0.0052059665f);
                    samples[10] = 1f;
                    depths(fullLod, samples);
                    for (int depth : new int[]{lowResolutionDepth, rtxDepth}) {
                        colors(hostColor, host);
                        require(composite.drawTerrain(target, rtxColor, depth, 0.05f, 256f, false,
                                0, 0, null, false, true, null, false)
                                && readColor(11) == (depth == rtxDepth ? RTX : HOST_BLEND)
                                && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                                "reduced DH silhouette is stable while native land keeps RTX lighting");
                    }
                    composite.reconstruction(true);
                    for (float hit : new float[]{0.9998f, 1f}) {
                        grazingDepth[6] = hit;
                        depths(lowResolutionDepth, grazingDepth);
                        colors(hostColor, host);
                        require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                                0, 0, null, false, true, null, false) && readColor(11) == RTX,
                                "DH retains reconstructed color with neighboring support");
                    }
                    composite.reconstruction(false);
                    grazingDepth[6] = 0.9998f;
                    depths(lowResolutionDepth, grazingDepth);
                    samples[11] = 1f;
                    depths(fullLod, samples);
                    colors(hostColor, host);
                    require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                            0, 0, null, false, true, null, false) && readColor(11) == HOST_BACKGROUND
                            && readDepth(11) == 1f, "sky beside DH foliage rejects a jittered far hit");
                    // Ray 6 of 11 falls 10/11 of a DH pixel to the right of pixel 11 of 21.
                    for (int i = 0; i < WIDTH; i++)
                        samples[i] = 7.539045f / (viewZ - 3f + (i - 11) * 3.3f) - 0.0052059665f;
                    depths(fullLod, samples);
                    colors(hostColor, host);
                    require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                            0, 0, null, false, true, null, false) && readColor(11) == RTX,
                            "reduced ray still owns continuous sloped DH land");
                    int wetMask = texture(GL_R32F);
                    try {
                        Arrays.fill(samples, 7.539045f / 85f - 0.0052059665f);
                        samples[9] = 7.539045f / 45f - 0.0052059665f;
                        depths(fullLod, samples);
                        Arrays.fill(samples, (256f - 256f / 85f) / 255f);
                        samples[10] = 1f;
                        depths(wetMask, samples);
                        composite.distantWater(wetMask, CameraInfoParameterizedEXT.builder().forward(0,-0.6f,0.8f)
                                .right(1,0,0).up(0,0.8f,0.6f).build(), 0f, 1f);
                        colors(hostColor, host);
                        require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                                0, 0, null, false, true, null, false) && readColor(11) == RTX
                                && readColor(10) != RTX && readColor(9) != RTX && readColor(12) == HOST_OVERLAY,
                                "DH hybrid transmission is confined to water and respects bank and overlay");
                    } finally {
                        glDeleteTextures(wetMask);
                    }
                } finally {
                    glDeleteTextures(fullLod);
                }
            } finally {
                glDeleteTextures(lodColor);
            }
            Arrays.fill(rasterDepth, 0.9998f);
            depths(hostDepth, rasterDepth);
            composite.discardTerrainPreview();
            colors(hostColor, host);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false) && readColor(11) == RTX, "DH fade expires next frame");
            require(glGetError() == GL_NO_ERROR, "terrain ownership OpenGL error");
            System.out.println("Verified terrain ownership: direct RTX color on covered cutouts, host overlays, sky and unwritten frames");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, lowResolutionDepth});
        }
    }

    private static void verifyReconstructedEdge() {
        int framebuffer = glCreateFramebuffers();
        int host = glCreateTextures(GL_TEXTURE_2D), depth = glCreateTextures(GL_TEXTURE_2D);
        int color = glCreateTextures(GL_TEXTURE_2D), rays = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(host, 1, GL_RGBA8, 9, 9);
        glTextureStorage2D(depth, 1, GL_DEPTH_COMPONENT32F, 9, 9);
        glTextureStorage2D(color, 1, GL_RGBA8, 9, 9);
        glTextureStorage2D(rays, 1, GL_R32F, 5, 5);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, host, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, 9, 9);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>()); var stack = stackPush()) {
            var target = TerrainComposite.currentTarget(framebuffer, 9, 9);
            require(target != null, "reconstruction framebuffer");
            composite.setProjection(90f, 1f);
            composite.reconstruction(true);
            glClearTexImage(color, 0, GL_RGBA, GL_UNSIGNED_BYTE, stack.bytes((byte)23, (byte)220, (byte)100, (byte)255));
            for (int shape : new int[]{0, depth}) for (float hit : new float[]{OPAQUE, 1f}) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
                glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(1f));
                glClearTexSubImage(depth, 0, 0, 0, 0, 5, 9, 1, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
                glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(hit));
                composite.captureTerrainPreview(target, true);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        shape, 0, null, false, true, null, false), "reconstructed terrain composite");
                require(readColor(4, 4) == RTX, "raster edge retains reconstructed foreground at " + hit);
                require(readColor(5, 4) == 0xffffff, "raster edge retains sky at " + hit);
            }
            glTextureParameteri(rays, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTextureParameteri(rays, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            // A reconstructed spike on either side of loaded terrain must not form a white outline.
            composite.setNativeRtxSky(true);
            for (int edge : new int[]{4, 5}) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(0.2f,0.3f,0.4f,1f));
                glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(OPAQUE));
                glClearTexImage(color, 0, GL_RGBA, GL_FLOAT, stack.floats(0.3f,0.4f,0.5f,1f));
                glClearTexSubImage(color, 0, 5, 0, 0, 4, 9, 1, GL_RGBA, GL_FLOAT, stack.floats(0.52f,0.63f,0.71f,1f));
                glClearTexSubImage(color, 0, edge, 0, 0, 1, 9, 1, GL_RGBA, GL_FLOAT, stack.floats(0.81f,0.88f,0.91f,1f));
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "native sky edge composite");
                require(readColor(edge,4) == readColor(7,4), "remove both sides of a neutral sky spike");
            }
            composite.setNativeRtxSky(false);
            glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexImage(color, 0, GL_RGBA, GL_FLOAT, stack.floats(0.8f,0.8f,0.8f,1f));
            var coverage = new SectionColorCoverage();
            var camera = new CameraInfoParameterizedEXT();
            camera.position.x = 12f;
            camera.position.y = 8f;
            camera.position.z = 8f;
            camera.forward.z = 1f;
            camera.right.x = camera.up.y = 1f;
            int last = 0;
            for (int i = 0; i < 4; i++) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(0f,0f,0f,1f));
                coverage.reset(12, 8, true);
                coverage.mark(0, 0, 0, true);
                coverage.mark(16, 0, 0, i != 0);
                composite.captureTerrainPreview(target, false);
                composite.setSectionColorCoverage(coverage,camera,0,0);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "streaming terrain");
                int now = readColor(4,4) & 255;
                require(now > last, "the transition must brighten monotonically through the handoff " + i);
                last = now;
            }
            require(last == 204, "settled surface uses full RTX radiance");
            // The raster sees a second leaf instead of sky on the right.
            glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(0.96f));
            glClearTexSubImage(depth, 0, 0, 0, 0, 5, 9, 1, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexImage(color, 0, GL_RGBA, GL_FLOAT, stack.floats(0f, 0f, 0f, 1f));
            glClearTexSubImage(color, 0, 6, 6, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.3f, 0.5f, 0.7f, 1f));
            glClearTexSubImage(color, 0, 4, 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.15f, 0.25f, 0.35f, 1f));
            glClearTexSubImage(color, 0, 4, 3, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0f, 0f, 1f, 1f));
            for (boolean miss : new boolean[]{false, true}) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
                glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(OPAQUE));
                if (miss) glClearTexSubImage(rays, 0, 3, 3, 0, 1, 1, 1, GL_RED, GL_FLOAT, stack.floats(1f));
                composite.captureTerrainPreview(target, true);
                composite.markNightSky(target);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "layered night canopy");
                require((readColor(4, 4) == 0) == miss, "only correct a mixture with a diagonal sky miss " + miss + " rgb=" + Integer.toHexString(readColor(4, 4)));
                require(readColor(4, 5) == 0x0000ff, "retain unrelated saturated blue material");
            }
            // A flat raster depth can still be a layered cutout. Moving the one
            // sky ray must not toggle between a star and the foreground.
            glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexSubImage(color, 0, 3, 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.6f, 0.4f, 0.2f, 1f));
            glClearTexSubImage(color, 0, 5, 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.2f, 0.4f, 0.1f, 1f));
            glClearTexSubImage(color, 0, 2, 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
            for (int phase : new int[]{2, 4, 0, -1}) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
                glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(OPAQUE));
                if (phase >= 0) glClearTexSubImage(rays, 0, phase, phase, 0, 1, 1, 1, GL_RED, GL_FLOAT, stack.floats(1f));
                composite.captureTerrainPreview(target, true);
                composite.markNightSky(target);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "night cutout with flat host depth");
                require((readColor(4, 4) == 0) == (phase >= 0), "use only the current frame's sky coverage");
                require(readColor(3, 4) == 0x996633 && (readColor(5, 4) >> 8) == 0x3366
                        && readColor(2, 4) == 0xffffff, "retain torchlit surfaces, leaves and white emitters");
            }
            // Lit cherry/lavender foliage (B >= R > G), moonlit grey stone, and lit cyan surfaces
            // must not be crushed to black shadows when adjacent to dark twigs or deeper unlit layers.
            glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexImage(color, 0, GL_RGBA, GL_FLOAT, stack.floats(0f, 0f, 0f, 1f));
            glClearTexSubImage(color, 0, 6, 6, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.30f, 0.50f, 0.70f, 1f));
            glClearTexSubImage(color, 0, 4, 4, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE,
                    stack.bytes((byte)121, (byte)110, (byte)126, (byte)255));
            glClearTexSubImage(color, 0, 3, 4, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE,
                    stack.bytes((byte)90, (byte)82, (byte)97, (byte)255));
            glClearTexSubImage(color, 0, 5, 4, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE,
                    stack.bytes((byte)100, (byte)102, (byte)108, (byte)255));
            glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
            glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexSubImage(rays, 0, 2, 2, 0, 1, 1, 1, GL_RED, GL_FLOAT, stack.floats(1f));
            composite.captureTerrainPreview(target, true);
            composite.markNightSky(target);
            require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "cherry and grey night canopy");
            require(readColor(4, 4) == 0x796e7e, "retain lit cherry/lavender leaves next to sky and dark twigs: "
                    + Integer.toHexString(readColor(4, 4)));
            require(readColor(3, 4) == 0x5a5261, "retain darker lavender leaves: "
                    + Integer.toHexString(readColor(3, 4)));
            require(readColor(5, 4) == 0x64666c, "retain moonlit neutral-cool grey surface: "
                    + Integer.toHexString(readColor(5, 4)));
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{host, depth, color, rays});
        }
    }

    private static void verifyPartialTerrainColorOwnership() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F, 11);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "partial ownership framebuffer");
            int[] background = new int[WIDTH];
            Arrays.fill(background, HOST_BACKGROUND);
            int[] rtx = new int[WIDTH];
            Arrays.fill(rtx, RTX);
            float[] raster = new float[WIDTH];
            Arrays.fill(raster, OPAQUE);
            raster[2] = raster[16] = 1f;
            float[] rays = new float[11];
            Arrays.fill(rays, 0.99f);
            rays[0] = 0f;
            rays[3] = 1f;
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.setProjection(90f, 1f);
            var camera = new CameraInfoParameterizedEXT();
            camera.position.y = 8f;
            camera.forward.z = 1f;
            camera.right.x = 1f;
            camera.up.y = 1f;
            var sections = new SectionColorCoverage();
            // A rebased camera is on the boundary of two columns. Only the left column is current.
            sections.reset(1024d, -1024d);
            sections.mark(1008, 0, -1024, true);
            sections.mark(1024, 0, -1024, false);
            composite.captureTerrainPreview(target, false);
            require(composite.setSectionColorCoverage(sections, camera, 0, 0), "initial section buffer upload");
            require(!composite.setSectionColorCoverage(sections, camera, 1024, -1024),
                    "rebasing updates uniforms without resending identical section bits");
            background[4] = HOST_OVERLAY;
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "partial terrain composite");
            require(readColor(0) == HOST_BACKGROUND, "an unwritten ray leaves the host background");
            require(readColor(2) == RTX, "an RTX cutout hit uses the ready section when the host sees sky");
            require(readColor(4) == HOST_OVERLAY, "partial coverage preserves a host overlay");
            require(readColor(6) == RTX, "a sky ray over a ready host section uses the RTX image");
            require(readColor(9) == RTX, "a ready section keeps RTX color next to an unresolved section");
            require(readColor(15) == HOST_BACKGROUND, "a missing foreground section leaves the host background");
            require(readColor(16) == HOST_BACKGROUND, "an RTX-only ray cannot opt in an unverified section");

            // A remote rebuild must not toggle an unchanged cutout between raster and RTX color.
            background[4] = HOST_BACKGROUND;
            colors(hostColor, background);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(!composite.hasDepthOnlyTerrainPreview(target), "fallback color remains available to entities");
            background[4] = HOST_OVERLAY;
            colors(hostColor, background);
            require(composite.checkpointLateRaster(target), "animated color-only overlay checkpoint");
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, null, false, TerrainComposite.WorldOutput.CHECK_ALPHA),
                    "verified terrain with host color retained");
            require(readColor(4) == HOST_OVERLAY && readColor(0) == HOST_BACKGROUND,
                    "animated overlay and unwritten background remain host-owned");
            require(readColor(6) == RTX && readColor(9) == RTX,
                    "ready background must not flash when a remote section becomes ready");

            // A fresh checkpoint must not reuse the previous frame's grid.
            colors(hostColor, background);
            composite.captureTerrainPreview(target, false);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "fresh unverified checkpoint");
            require(readColor(6) == HOST_BACKGROUND && readColor(9) == HOST_BACKGROUND,
                    "unverified terrain has no stale section ownership");

            // Coarse/jittered RTX depth bleeding from a solid silhouette onto host sky must keep host sky.
            Arrays.fill(background, HOST_BACKGROUND);
            Arrays.fill(raster, 1f);
            raster[4] = OPAQUE; // Pixel 4 is solid, pixel 5 is sky inside the same 2x1 coarse ray texel (ray 2).
            raster[11] = OPAQUE; // Pixel 11 is solid (ray 5), pixel 12 is sky (ray 6) with jittered hit onto OPAQUE, ray 7 is open sky.
            Arrays.fill(rays, 1f);
            rays[2] = OPAQUE;
            rays[5] = OPAQUE;
            rays[6] = OPAQUE;
            colors(hostColor, background);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, true);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "sky silhouette bleed guard");
            require(readColor(4) == RTX && readColor(11) == RTX, "solid silhouette pixels keep RTX color");
            require(readColor(5) == HOST_BACKGROUND, "coarse ray texel shared with solid edge must not overwrite host sky");
            require(readColor(12) == HOST_BACKGROUND, "jittered ray hitting adjacent solid edge next to open sky must keep host sky");

            Arrays.fill(raster, OPAQUE);
            raster[5] = 1f;
            Arrays.fill(rays, OPAQUE);
            colors(hostColor, background);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, true);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "interior cutout draw");
            require(readColor(5) == RTX, "shared depth texel must not suppress an interior cutout without open sky");

            // A valid foreground depth can still carry the reconstructed dome at a cutout.
            Arrays.fill(raster, 1f);
            Arrays.fill(rays, 1f);
            raster[2] = raster[3] = raster[4] = raster[5] = OPAQUE;
            rays[1] = rays[2] = OPAQUE;
            Arrays.fill(rtx, 0x30506e);
            rtx[2] = rtx[3] = 0x030a02;
            rtx[4] = 0x223649;
            rtx[5] = 0x0066ff;
            rays[7] = OPAQUE;
            rtx[13] = 0x223649;
            rtx[14] = 0x0066ff;
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, true);
            composite.markNightSky(target);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "night reconstructed cutout");
            require(readColor(4) == rtx[2] && readColor(5) == rtx[5] && readColor(7) == HOST_BACKGROUND,
                    "dome mixture resolves to foreground without recoloring blue material or sky");
            require(readColor(13) == HOST_BACKGROUND && readColor(14) == rtx[14],
                    "a dome-colored ray over host sky keeps the stars but a blue RTX-only hit survives");
            Arrays.fill(rtx, 0xffffff);
            rtx[2] = rtx[3] = 0x080808;
            rtx[4] = 0x888888;
            colors(hostColor, background);
            colors(rtxColor, rtx);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "white dome on a dark frame");
            require(readColor(4) == rtx[2], "neutral dome contamination on a frame is removed");
            rays[1] = 0.99f;
            depths(rtxDepth, rays);
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "different depth behind frame");
            require(readColor(4) == rtx[4], "a distant dark object cannot recolor a foreground frame");
            composite.discardTerrainPreview();
            Arrays.fill(rtx, RTX);
            Arrays.fill(raster, 1f);
            raster[2] = raster[3] = raster[4] = OPAQUE;
            Arrays.fill(rays, 1f);
            rays[1] = OPAQUE;
            rtx[4] = SHORE; // The upscaled horizon color on the solid side of the silhouette.
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, true);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "inner silhouette draw");
            require(readColor(4) == RTX, "inner silhouette uses a neighboring ray on the same foreground");
            colors(hostColor, background);
            rays[1] = 1f;
            depths(rtxDepth, rays);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "inner silhouette without a foreground ray");
            require(readColor(4) == HOST_BACKGROUND, "inner silhouette must not use dome color without a matching ray");

            // A DLSS pixel can alternate between a sky miss and a hit on a steep ceiling.
            // Screen-space depth is affine, even when adjacent view depths differ by metres.
            Arrays.fill(raster, 1f);
            for (int x = 0; x <= 4; x++) raster[x] = 0.99970f - (4 - x) * 0.00003f;
            Arrays.fill(rays, 1f);
            rays[1] = raster[2];
            Arrays.fill(rtx, RTX_SHADOW);
            rtx[4] = 0x7d7e7f;
            background[4] = 0x7d7e7f;
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            colors(hostColor, background);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            for (float edge : new float[]{1f, raster[4]}) {
                rays[2] = edge;
                depths(rtxDepth, rays);
                colors(hostColor, background);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "distant ceiling edge");
                require(readColor(4) == RTX_SHADOW && readColor(5) == HOST_BACKGROUND,
                        "a jittered ceiling edge stays shaded without extending into sky");
            }
            rays[1] = OPAQUE;
            rays[2] = 1f;
            depths(rtxDepth, rays);
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "unrelated foreground at ceiling edge");
            require(readColor(4) == background[4], "a nearer machine cannot supply the ceiling color");

            rays[1] = raster[2];
            rays[2] = raster[4];
            depths(rtxDepth, rays);
            background[2] = HOST_OVERLAY;
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "animated skyline neighbor");
            require(readColor(2) == HOST_OVERLAY && readColor(4) == rtx[4],
                    "a machine overlay cannot be used to shade the skyline");
            background[2] = HOST_BACKGROUND;
            colors(hostColor, background);
            composite.captureTerrainPreview(target, false);
            sections.reset(0d, 0d);
            sections.mark(-64, 0, 96, true);
            sections.mark(-80, 0, 80, false);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "pending skyline neighbor");
            require(readColor(4) == rtx[4], "a pending section cannot supply skyline color");
            sections.reset(0d, 0d);
            sections.mark(-64, 0, 96, true);
            sections.mark(-80, 0, 80, true);
            colors(hostColor, background);
            require(composite.setSectionColorCoverage(sections, camera, 0, 0),
                    "a pending-to-ready transition updates the in-place grid");
            require(!composite.setSectionColorCoverage(sections, camera, 0, 0),
                    "stationary scene reuses the updated section buffer");
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "ready skyline neighbor");
            require(readColor(4) == RTX_SHADOW, "a confirmed neighbor restores plane recovery");

            // Reconstructed wall interiors can have isolated primary-depth misses, too.
            Arrays.fill(raster, 0.99970f);
            Arrays.fill(rays, raster[0]);
            Arrays.fill(background, 0xcacbcc);
            Arrays.fill(rtx, RTX_SHADOW);
            rays[5] = 1f;
            rtx[10] = 0xffffff;
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            composite.markNightSky(target);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "night wall with a missing ray");
            require(readColor(10) == RTX_SHADOW, "a plane-confirmed wall miss cannot reveal white raster color");
            composite.discardTerrainPreview();

            // Verified host geometry and extra RTX rays into open sky have distinct ownership.
            raster[15] = raster[16] = raster[17] = 1f;
            Arrays.fill(rays, raster[0]);
            Arrays.fill(rtx, RTX);
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            sections.reset(0d, 0d);
            sections.mark(-64, 0, 96, true);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "verified terrain and restricted sky");
            require(readColor(10) == RTX && readColor(16) == background[16],
                    "the visibility grid only restricts extra rays when the entire raster layer was verified");

            // Distant section boundary with 24-bit depth quantization landing slightly short of Z=160 still resolves its section.
            float near = 0.05f, far = 256f;
            float quantizedZ = 159.95f; // 5cm short of the Z=160 section boundary due to 24-bit depth quantization at 160m.
            float distantDepth = far * (quantizedZ - near) / (quantizedZ * (far - near));
            Arrays.fill(background, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(raster, distantDepth);
            Arrays.fill(rays, distantDepth);
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            camera.position.x = 8f;
            camera.position.y = 8f;
            camera.position.z = 0f;
            sections.reset(8d, 0d);
            sections.mark(0, 0, 160, true);
            composite.captureTerrainPreview(target, false);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "distant section boundary draw");
            require(readColor(10) == RTX, "distant section boundary with 24-bit quantization keeps RTX color");
            require(readColor(11) == HOST_BACKGROUND, "matching depth alone does not grant an unmarked section ownership");

            sections.mark(0, 0, 144, false);
            colors(hostColor, background);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "pending foreground at a section boundary");
            require(readColor(10) == HOST_BACKGROUND,
                    "the ready section behind a pending foreground must not supply its color");

            sections.reset(8d, 0d);
            sections.mark(0, 0, 160, true);
            colors(hostColor, background);
            Arrays.fill(rays, 1f);
            depths(rtxDepth, rays);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "unconfirmed section boundary");
            require(readColor(10) == HOST_BACKGROUND, "an ambiguous boundary without a matching RTX hit stays empty");

            // An interior wall miss right on the quantized boundary needs a verified adjacent hit.
            camera.right.x = 0.1f;
            rays[4] = rays[6] = distantDepth;
            depths(rtxDepth, rays);
            composite.markNightSky(target);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "night wall on a section boundary");
            require(readColor(10) == RTX, "matching wall samples confirm the ready section despite a central miss");
            sections.mark(0, 0, 144, false);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "pending night wall boundary");
            require(readColor(10) == HOST_BACKGROUND, "plane recovery cannot override a pending foreground");
            camera.right.x = 1f;

            // Quantization at a horizontal section boundary can put a grazing ray just over the ground.
            camera.position.y = 64.03f;
            Arrays.fill(rays, distantDepth);
            depths(rtxDepth, rays);
            sections.reset(8d, 0d);
            sections.mark(0, 48, 144, true);
            sections.mark(0, 48, 160, true);
            colors(hostColor, background);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "grazing horizontal section boundary");
            require(readColor(10) == RTX, "matching ray recovers the ready ground below Y=64");
            sections.mark(0, 64, 144, false);
            colors(hostColor, background);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "pending foreground at a horizontal boundary");
            require(readColor(10) == HOST_BACKGROUND, "pending geometry at Y=64 cannot borrow the ground below");

            require(glGetError() == GL_NO_ERROR, "partial coverage OpenGL error");
            System.out.println("PASS ready terrain keeps its color while an adjacent section is unresolved");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth});
        }
    }

    private static void verifyWeatherRefraction() {
        String fragment;
        try (var source = RenderOwnershipProbe.class.getResourceAsStream("/assets/rtxremixgtnh/shaders/rain_refraction.fsh")) {
            require(source != null, "rain shader resource");
            fragment = new String(source.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
        int program = GlProgram.graphics("""
                #version 330 core
                out vec2 texCoord;
                out vec4 vertexColor;
                out vec3 viewPosition;
                out vec2 lightmapUv;
                void main() {
                    texCoord = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                    vec2 position = texCoord * 2.0 - 1.0;
                    viewPosition = vec3(position, -2.0);
                    vertexColor = vec4(1.0);
                    lightmapUv = texCoord;
                    gl_Position = vec4(position, 0.0, 1.0);
                }
                """, fragment);
        int[] inputs = {texture(GL_RGBA8), texture(GL_RGBA8), texture(GL_R32F),
                texture(GL_RGBA8), texture(GL_R32F), texture(GL_RGBA8)};
        int color = texture(GL_RGBA8);
        int framebuffer = glCreateFramebuffers(), vao = glCreateVertexArrays();
        try {
            glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, color, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            glBindVertexArray(vao);
            glViewport(0, 0, WIDTH, 1);
            glDisable(GL_BLEND);
            glDisable(GL_DEPTH_TEST);
            glUseProgram(program);
            String[] names = {"Sampler0", "Sampler1", "RemixDepth", "Lightmap", "HostDepth", "HostColor"};
            for (int i = 0; i < inputs.length; i++) {
                glBindTextureUnit(i, inputs[i]);
                glProgramUniform1i(program, glGetUniformLocation(program, names[i]), i);
            }
            glUniformMatrix4fv(glGetUniformLocation(program, "ProjMat"), false,
                    new org.joml.Matrix4f().get(new float[16]));
            glUniform2f(glGetUniformLocation(program, "FramebufferSize"), WIDTH, 1);
            for (String flag : new String[] {"HasRemixImage", "HasHostDepth", "HasHostColor"}) {
                glUniform1i(glGetUniformLocation(program, flag), 1);
            }
            glClearTexImage(inputs[0], 0, GL_RGBA, GL_FLOAT, new float[] {1, 1, 1, 1});
            glClearTexImage(inputs[1], 0, GL_RGBA, GL_FLOAT, new float[] {1, 1, 1, 1});
            glClearTexImage(inputs[2], 0, GL_RED, GL_FLOAT, new float[] {1});
            glClearTexImage(inputs[4], 0, GL_RED, GL_FLOAT, new float[] {1});
            glClearTexImage(inputs[5], 0, GL_RGBA, GL_FLOAT, new float[] {0.08f, 0.1f, 0.12f, 1});
            glClearColor(0, 0, 0, 1);
            glClear(GL_COLOR_BUFFER_BIT);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            int sky = readColor(10);
            require(sky != 0 && (sky & 0xff) < 60, "rain refracts visible host sky without exposing the bright dome");

            // Distant DH mountain behind rain (RemixDepth=0.9 > rain z=0.5): composite mode samples
            // the aerial-perspectived HostColor instead of raw pre-composite Sampler1.
            glClear(GL_COLOR_BUFFER_BIT);
            glClearTexImage(inputs[2], 0, GL_RED, GL_FLOAT, new float[] {0.9f});
            glUniform1i(glGetUniformLocation(program, "HostColorIsComposite"), 1);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            int distantMtn = readColor(10);
            require(distantMtn != 0 && (distantMtn & 0xff) < 60,
                    "composite rain refracts aerial-perspectived DH mountain instead of raw Sampler1");
            glUniform1i(glGetUniformLocation(program, "HostColorIsComposite"), 0);

            glClear(GL_COLOR_BUFFER_BIT);
            glClearTexImage(inputs[2], 0, GL_RED, GL_FLOAT, new float[] {0.3f});
            glDrawArrays(GL_TRIANGLES, 0, 3);
            require(readColor(10) == 0, "RTX foreground occludes rain");
            glUniform1i(glGetUniformLocation(program, "Snow"), 1);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            require(readColor(10) == 0, "RTX foreground occludes snow");
            glClearTexImage(inputs[2], 0, GL_RED, GL_FLOAT, new float[] {1});
            glDrawArrays(GL_TRIANGLES, 0, 3);
            require(readColor(10) == 0xffffff, "foreground snow draws its own texture");

            glClear(GL_COLOR_BUFFER_BIT);
            glUniform1i(glGetUniformLocation(program, "Snow"), 0);
            glClearTexImage(inputs[1], 0, GL_RGBA, GL_FLOAT, new float[] {1, 1, 1, 0});
            glDrawArrays(GL_TRIANGLES, 0, 3);
            require(readColor(10) == 0, "rain leaves an unwritten RTX frame alone");
            require(glGetError() == GL_NO_ERROR, "weather OpenGL error");
            System.out.println("PASS weather refraction uses visible sky, occludes rain and snow, and skips unwritten frames");
        } finally {
            glUseProgram(0);
            glBindVertexArray(0);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteVertexArrays(vao);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(color);
            glDeleteTextures(inputs);
            glDeleteProgram(program);
        }
    }

    private static int readColor(int x) {
        return readColor(x, 0);
    }

    private static int readColor(int x, int y) {
        try (var stack = stackPush()) {
            var rgba = stack.malloc(4);
            glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            return Byte.toUnsignedInt(rgba.get(0)) << 16 | Byte.toUnsignedInt(rgba.get(1)) << 8
                    | Byte.toUnsignedInt(rgba.get(2));
        }
    }

    private static int readTextureColor(int texture, int x) {
        try (var stack = stackPush()) {
            var rgba = stack.malloc(4);
            glGetTextureSubImage(texture, 0, x, 0, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            return Byte.toUnsignedInt(rgba.get(0)) << 16 | Byte.toUnsignedInt(rgba.get(1)) << 8
                    | Byte.toUnsignedInt(rgba.get(2));
        }
    }

    private static int texture(int format) {
        return texture(format, WIDTH);
    }

    private static int texture(int format, int width) {
        return texture(format, width, 1);
    }

    private static int texture(int format, int width, int height) {
        int texture = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(texture, 1, format, width, height);
        glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return texture;
    }

    private static void depths(int texture, float... values) {
        try (var stack = stackPush()) {
            int internal = glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_INTERNAL_FORMAT);
            int format = internal == GL_DEPTH_COMPONENT32F || internal == GL_DEPTH_COMPONENT24
                    ? GL_DEPTH_COMPONENT : GL_RED;
            glTextureSubImage2D(texture, 0, 0, 0, values.length, 1, format, GL_FLOAT, stack.floats(values));
        }
    }

    private static void colors(int texture, int... values) {
        try (var stack = stackPush()) {
            var rgba = stack.malloc(values.length * 4);
            for (int rgb : values) rgba.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb).put((byte) 255);
            glTextureSubImage2D(texture, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba.flip());
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
