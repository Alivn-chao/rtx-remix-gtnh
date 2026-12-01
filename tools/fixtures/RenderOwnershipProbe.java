package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import com.nvidia.rtxremix.minecraft.gl.GlInterop;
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
    private static final int WIDTH = 21;
    private static final float OPAQUE = 0.90f;
    private static final float WATER = 0.70f;
    private static final float GLASS = 0.60f;
    private static final float CLEAR = 0.50f;
    private static final int SHORE = 0xff7627;
    private static final int HOST_BACKGROUND = 0xf4f4f4;
    private static final int HOST_BLEND = 0xe83692;
    private static final int HOST_OVERLAY = 0xffee0c;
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
                var failures = new ArrayList<String>();
                verify(false, failures);
                verify(true, failures);
                verifyStableLowResolutionEdge();
                verifyWaterRayRecovery();
                verifyDirectTerrain();
                verifyScaledTerrain();
                verifyDeferredEntityDepthAndDiscard();
                verifyOffFrustumStateScopeRestoration(false);
                verifyUnresolvedSectionBounds();
                verifyChestDepthRelease(chestTexture);
                verifyHostColorCopy();
                require(failures.isEmpty(), String.join(System.lineSeparator(), failures));
            } finally {
                glfwDestroyWindow(window);
            }
            verifyCompatibilityProfileAlphaTestIsolation();
        } finally {
            glfwTerminate();
        }
    }

    private static void verifyDirectTerrain() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        glEnable(GL_DEPTH_TEST);
        glDepthMask(true);
        glDepthFunc(GL_LESS);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var host = new int[WIDTH];
            var output = new int[WIDTH];
            var before = new float[WIDTH];
            var traced = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(output, RTX);
            Arrays.fill(before, 1.0f);
            Arrays.fill(traced, OPAQUE);
            host[2] = HOST_OVERLAY;
            before[2] = 0.50f;
            traced[1] = 1.0f;
            traced[3] = 0.0f;
            colors(hostColor, host);
            colors(rtxColor, output);
            glTextureSubImage2D(rtxColor, 0, 4, 0, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0f, 1f, 0f, 0f));
            depths(hostDepth, before);
            depths(rtxDepth, traced);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(!composite.drawDirectTerrain(target, 0, rtxDepth, 0.05f, 256f),
                    "unavailable shared color cannot replace a layer");
            glEnable(GL_BLEND);
            require(!composite.drawDirectTerrain(target, rtxColor, rtxDepth, 0.05f, 256f),
                    "unsupported raster state keeps the host layer");
            glDisable(GL_BLEND);
            require(composite.drawDirectTerrain(target, rtxColor, rtxDepth, 0.05f, 256f),
                    "draw the RTX layer without any host terrain draw or snapshot");
            var rgba = stack.malloc(WIDTH * 4);
            var depth = stack.mallocFloat(WIDTH);
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            glReadPixels(0, 0, WIDTH, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            for (int x = 0; x < WIDTH; x++) {
                boolean drawn = x == 0 || x >= 5;
                int offset = x * 4;
                int rgb = Byte.toUnsignedInt(rgba.get(offset)) << 16
                        | Byte.toUnsignedInt(rgba.get(offset + 1)) << 8 | Byte.toUnsignedInt(rgba.get(offset + 2));
                require(rgb == (drawn ? RTX : host[x]) && depth.get(x) == (drawn ? OPAQUE : before[x]),
                        "direct terrain preserves sky, nearer host depth and unwritten texels at pixel " + x);
            }
            colors(hostColor, host);
            depths(hostDepth, before);
            glClearTexImage(rtxColor, 0, GL_RGBA, GL_FLOAT, stack.floats(0f, 1f, 0f, 0f));
            require(!composite.drawDirectTerrain(target, rtxColor, rtxDepth, 0.05f, 256f),
                    "an entirely unwritten shared color image requests same-frame host replay");
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            glReadPixels(0, 0, WIDTH, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            int returnedColor = Byte.toUnsignedInt(rgba.get(0)) << 16
                    | Byte.toUnsignedInt(rgba.get(1)) << 8 | Byte.toUnsignedInt(rgba.get(2));
            require(returnedColor == host[0] && depth.get(0) == before[0],
                    "rejected direct frame preserves host color and depth");
            colors(rtxColor, output);
            require(composite.drawDirectTerrain(target, rtxColor, rtxDepth, 0.05f, 256f),
                    "direct compositing can resume on a written frame");
            require(glIsEnabled(GL_DEPTH_TEST) && glGetBoolean(GL_DEPTH_WRITEMASK)
                    && glGetInteger(GL_DEPTH_FUNC) == GL_LESS, "restore depth state for later host passes");
            require(glGetError() == GL_NO_ERROR, "direct terrain OpenGL error");
            System.out.println("PASS direct RTX terrain color and depth without host terrain drawing");
        } finally {
            glDisable(GL_DEPTH_TEST);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth});
        }
    }

    private static void verifyScaledTerrain() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8, 2, 2);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F, 2, 2);
        int rtxColor = texture(GL_RGBA8, 2, 2);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, 2, 2);
        glEnable(GL_DEPTH_TEST);
        glDepthMask(true);
        glDepthFunc(GL_LEQUAL);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            glClearBufferfv(GL_COLOR, 0, stack.floats(1, 0, 0, 1));
            glTextureSubImage2D(hostDepth, 0, 0, 0, 2, 2, GL_DEPTH_COMPONENT, GL_FLOAT,
                    stack.floats(1.0f, 0.5f, 1.0f, 1.0f));
            // Shared RTX color is vertically flipped relative to the host framebuffer.
            glTextureSubImage2D(rtxColor, 0, 0, 0, 2, 2, GL_RGBA, GL_FLOAT,
                    stack.floats(0, 0, 1, 1, 0, 0, 1, 1, 0, 1, 0, 1, 0, 1, 0, 1));

            var target = TerrainComposite.currentTarget(framebuffer, 2, 2);
            require(!composite.drawScaledTerrain(target, 0, 0.05f, 256f, () -> {
                throw new AssertionError("Missing RTX color must keep Forge's original draw");
            }), "missing RTX color");
            require(composite.drawScaledTerrain(target, rtxColor, 0.05f, 256f, () -> {
                require(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != framebuffer
                        && glGetInteger(GL_DRAW_BUFFER0) == GL_NONE, "Forge draw writes depth only");
                glEnable(GL_SCISSOR_TEST);
                try {
                    glScissor(0, 0, 2, 1);
                    glClearBufferfv(GL_DEPTH, 0, stack.floats(OPAQUE));
                    glScissor(0, 1, 1, 1);
                    glClearBufferfv(GL_DEPTH, 0, stack.floats(WATER));
                } finally {
                    glDisable(GL_SCISSOR_TEST);
                }
            }), "publish full-size DLSS color with the exact Forge mask");
            require(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == framebuffer
                    && glGetInteger(GL_READ_FRAMEBUFFER_BINDING) == framebuffer
                    && glGetInteger(GL_DEPTH_FUNC) == GL_LEQUAL, "restore host framebuffer and depth state");
            var pixels = stack.malloc(16);
            var depth = stack.mallocFloat(4);
            glReadPixels(0, 0, 2, 2, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            glReadPixels(0, 0, 2, 2, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            require(pixels.getInt(0) == 0xFF00FF00 && depth.get(0) == OPAQUE, "bottom row uses RTX green");
            require(pixels.getInt(4) == 0xFF0000FF && depth.get(1) == 0.5f, "nearer host overlay survives");
            require(pixels.getInt(8) == 0xFFFF0000 && depth.get(2) == WATER, "top row uses RTX blue");
            require(pixels.getInt(12) == 0xFF0000FF && depth.get(3) == 1.0f, "host sky remains visible");
            glTextureSubImage2D(hostDepth, 0, 0, 0, 2, 2, GL_DEPTH_COMPONENT, GL_FLOAT,
                    stack.floats(1.0f, 0.5f, 1.0f, 1.0f));
            glClearTexImage(rtxColor, 0, GL_RGBA, GL_FLOAT, stack.floats(0f, 1f, 0f, 0f));
            require(!composite.drawRecordedScaledTerrain(target, rtxColor, 0.05f, 256f),
                    "recorded DLSS depth cannot make an unwritten color image ready");
            require(glGetError() == GL_NO_ERROR, "scaled direct terrain OpenGL error");
            System.out.println("PASS full-size DLSS terrain color with depth-only Forge draw");
        } finally {
            glDisable(GL_DEPTH_TEST);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor});
        }
    }

    private static void verifyDeferredEntityDepthAndDiscard() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8, 2, 2);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F, 2, 2);
        int rtxColor = texture(GL_RGBA8, 2, 2);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, 2, 2);
        glEnable(GL_DEPTH_TEST);
        glDepthMask(true);
        glDepthFunc(GL_LEQUAL);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            glClearBufferfv(GL_COLOR, 0, stack.floats(1, 0, 0, 1));
            glTextureSubImage2D(hostDepth, 0, 0, 0, 2, 2, GL_DEPTH_COMPONENT, GL_FLOAT,
                    stack.floats(1.0f, 1.0f, 1.0f, 1.0f));
            // Shared RTX color is vertically flipped: top row in host = bottom row in rtxColor.
            // (0,0) terrain green, (1,0) pig magenta, (0,1) sky untouched, (1,1) nearer host overlay survives.
            glTextureSubImage2D(rtxColor, 0, 0, 0, 2, 2, GL_RGBA, GL_FLOAT,
                    stack.floats(0, 0, 1, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 0, 1, 1));
            glTextureSubImage2D(hostDepth, 0, 1, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(0.4f));

            var target = TerrainComposite.currentTarget(framebuffer, 2, 2);
            // Pass 0 opaque terrain writes depth only into the shared Forge depth buffer.
            require(composite.recordForgeDepth(target, () -> {
                require(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != framebuffer
                        && glGetInteger(GL_DRAW_BUFFER0) == GL_NONE, "terrain depth pass writes depth only");
                glEnable(GL_SCISSOR_TEST);
                try {
                    glScissor(0, 0, 2, 1);
                    glClearBufferfv(GL_DEPTH, 0, stack.floats(OPAQUE));
                } finally {
                    glDisable(GL_SCISSOR_TEST);
                }
            }, true), "record Forge terrain depth");

            // Pass 0 entity appends closer pig depth at (1,0) without clearing terrain depth at (0,0).
            float entityDepth = 0.75f;
            require(composite.recordForgeDepth(target, () -> {
                require(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != framebuffer
                        && glGetInteger(GL_DRAW_BUFFER0) == GL_NONE, "entity depth pass writes depth only");
                glEnable(GL_SCISSOR_TEST);
                try {
                    glScissor(1, 0, 1, 1);
                    glClearBufferfv(GL_DEPTH, 0, stack.floats(entityDepth));
                } finally {
                    glDisable(GL_SCISSOR_TEST);
                }
            }, false), "append Forge entity depth");

            // Verify GL_RASTERIZER_DISCARD rejects direct composite while active and leaves host pixels untouched.
            glEnable(GL_RASTERIZER_DISCARD);
            try {
                require(!composite.drawRecordedScaledTerrain(target, rtxColor, 0.05f, 256f),
                        "direct terrain rejects rasterizer discard");
                int vao = glCreateVertexArrays();
                glBindVertexArray(vao);
                glDrawArrays(GL_TRIANGLES, 0, 3);
                glBindVertexArray(0);
                glDeleteVertexArrays(vao);
            } finally {
                glDisable(GL_RASTERIZER_DISCARD);
            }

            // Submit & composite after entities using the recorded terrain+entity depth.
            require(composite.drawRecordedScaledTerrain(target, rtxColor, 0.05f, 256f),
                    "composite deferred terrain + entity RTX color");
            var pixels = stack.malloc(16);
            var depth = stack.mallocFloat(4);
            glReadPixels(0, 0, 2, 2, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            glReadPixels(0, 0, 2, 2, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            require(pixels.getInt(0) == 0xFF00FF00 && depth.get(0) == OPAQUE, "terrain pixel uses RTX green");
            require(pixels.getInt(4) == 0xFFFF00FF && depth.get(1) == entityDepth, "entity pixel uses RTX magenta and closer depth");
            require(pixels.getInt(8) == 0xFF0000FF && depth.get(2) == 1.0f, "sky survives");
            require(pixels.getInt(12) == 0xFF0000FF && depth.get(3) == 0.4f, "nearer host overlay survives");
            require(glGetError() == GL_NO_ERROR, "deferred entity depth OpenGL error");
            System.out.println("PASS deferred Forge terrain + entity depth and GL_RASTERIZER_DISCARD");
        } finally {
            glDisable(GL_DEPTH_TEST);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor});
        }
    }

    private static void verifyOffFrustumStateScopeRestoration(boolean compat) {
        int tex0 = texture(GL_RGBA8, 2, 2);
        int tex1 = texture(GL_RGBA8, 2, 2);
        try (var stack = stackPush()) {
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_SRC_ALPHA, GL_ONE);
            glBlendEquationSeparate(GL_FUNC_SUBTRACT, GL_MAX);
            glEnable(GL_DEPTH_TEST);
            glDepthMask(false);
            glDepthFunc(GL_GREATER);
            glEnable(GL_CULL_FACE);
            glCullFace(GL_FRONT);
            glEnable(GL_SCISSOR_TEST);
            glColorMask(false, true, false, true);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, tex0);
            if (compat) {
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                pushTranslatedMatrix(GL11.GL_TEXTURE, 0.25f);
            }
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, tex1);
            if (compat) {
                GL11.glEnable(GL11.GL_TEXTURE_2D);
                GL11.glEnable(GL11.GL_ALPHA_TEST);
                GL11.glAlphaFunc(GL11.GL_NOTEQUAL, 0.25f);
                GL11.glColor4f(0.25f, 0.5f, 0.75f, 0.5f);
                pushTranslatedMatrix(GL11.GL_TEXTURE, 0.75f);
                pushTranslatedMatrix(GL11.GL_PROJECTION, 0.5f);
                pushTranslatedMatrix(GL11.GL_MODELVIEW, 3.0f);
            }
            int savedMvDepth = compat ? GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH) : 0;

            boolean caught = false;
            try (var scope = ForgeGlStateScope.openForOffFrustumSweep()) {
                scope.prepareEntityState();
                require(glIsEnabled(GL_RASTERIZER_DISCARD), "off-frustum sweep enables rasterizer discard");
                require(!glIsEnabled(GL_BLEND), "off-frustum sweep disables blend for entity capture");
                require(glGetBoolean(GL_DEPTH_WRITEMASK), "off-frustum sweep enables depth write");
                require(glGetInteger(GL_ACTIVE_TEXTURE) == GL_TEXTURE0, "off-frustum sweep binds texture unit 0");
                if (compat) {
                    GL11.glLoadIdentity();
                    scope.restoreMatrixStacks();
                    requireMatrixTranslation(GL11.GL_MODELVIEW_MATRIX, 3f);
                    scope.prepareEntityState();
                }

                // Simulate a misbehaving entity renderer dirtying GL state and throwing before cleanup.
                glDisable(GL_RASTERIZER_DISCARD);
                glEnable(GL_BLEND);
                glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE, GL_ZERO, GL_ZERO);
                glDisable(GL_DEPTH_TEST);
                glDepthMask(false);
                glDepthFunc(GL_ALWAYS);
                glDisable(GL_CULL_FACE);
                glColorMask(true, false, true, false);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_2D, 0);
                if (compat) {
                    GL11.glMatrixMode(GL11.GL_TEXTURE);
                    GL11.glLoadIdentity();
                }
                glActiveTexture(GL_TEXTURE1);
                glBindTexture(GL_TEXTURE_2D, 0);
                if (compat) {
                    GL11.glDisable(GL11.GL_ALPHA_TEST);
                    GL11.glColor4f(0.9f, 0.1f, 0.2f, 0.3f);
                    GL11.glMatrixMode(GL11.GL_TEXTURE);
                    GL11.glLoadIdentity();
                    GL11.glMatrixMode(GL11.GL_PROJECTION);
                    GL11.glLoadIdentity();
                    GL11.glMatrixMode(GL11.GL_MODELVIEW);
                    GL11.glLoadIdentity();
                    GL11.glPushMatrix();
                    GL11.glPushMatrix();
                }
                throw new RuntimeException("simulated entity renderer failure");
            } catch (RuntimeException expected) {
                caught = "simulated entity renderer failure".equals(expected.getMessage());
            }
            require(caught, "off-frustum scope preserves exception while restoring GL state");
            require(!glIsEnabled(GL_RASTERIZER_DISCARD), "rasterizer discard restored");
            require(glIsEnabled(GL_BLEND), "blend enable restored");
            require(glGetInteger(GL_BLEND_SRC_RGB) == GL_ONE
                    && glGetInteger(GL_BLEND_DST_RGB) == GL_ONE_MINUS_SRC_ALPHA
                    && glGetInteger(GL_BLEND_SRC_ALPHA) == GL_SRC_ALPHA
                    && glGetInteger(GL_BLEND_DST_ALPHA) == GL_ONE
                    && glGetInteger(GL_BLEND_EQUATION_RGB) == GL_FUNC_SUBTRACT
                    && glGetInteger(GL_BLEND_EQUATION_ALPHA) == GL_MAX, "blend func and equation restored");
            require(glIsEnabled(GL_DEPTH_TEST) && !glGetBoolean(GL_DEPTH_WRITEMASK)
                    && glGetInteger(GL_DEPTH_FUNC) == GL_GREATER, "depth state restored");
            require(glIsEnabled(GL_CULL_FACE) && glGetInteger(GL_CULL_FACE_MODE) == GL_FRONT, "cull state restored");
            require(glIsEnabled(GL_SCISSOR_TEST), "scissor state restored");
            var mask = stack.malloc(4);
            glGetBooleanv(GL_COLOR_WRITEMASK, mask);
            require(mask.get(0) == 0 && mask.get(1) != 0 && mask.get(2) == 0 && mask.get(3) != 0,
                    "color write mask restored");
            require(glGetInteger(GL_ACTIVE_TEXTURE) == GL_TEXTURE1, "active texture unit restored");
            glActiveTexture(GL_TEXTURE0);
            require(glGetInteger(GL_TEXTURE_BINDING_2D) == tex0, "texture unit 0 binding restored");
            if (compat) {
                require(!GL11.glIsEnabled(GL11.GL_TEXTURE_2D), "texture unit 0 enable restored");
                requireMatrixTranslation(GL11.GL_TEXTURE_MATRIX, 0.25f);
                GL11.glMatrixMode(GL11.GL_TEXTURE);
                GL11.glPopMatrix();
            }
            glActiveTexture(GL_TEXTURE1);
            require(glGetInteger(GL_TEXTURE_BINDING_2D) == tex1, "texture unit 1 binding restored");
            if (compat) {
                require(GL11.glIsEnabled(GL11.GL_TEXTURE_2D), "texture unit 1 enable restored");
                requireMatrixTranslation(GL11.GL_TEXTURE_MATRIX, 0.75f);
                requireMatrixTranslation(GL11.GL_PROJECTION_MATRIX, 0.5f);
                requireMatrixTranslation(GL11.GL_MODELVIEW_MATRIX, 3.0f);
                require(GL11.glIsEnabled(GL11.GL_ALPHA_TEST)
                        && GL11.glGetInteger(GL11.GL_ALPHA_TEST_FUNC) == GL11.GL_NOTEQUAL
                        && Math.abs(GL11.glGetFloat(GL11.GL_ALPHA_TEST_REF) - 0.25f) < 0.001f,
                        "compatibility alpha test restored");
                var restoredColor = stack.mallocFloat(4);
                GL11.glGetFloatv(GL11.GL_CURRENT_COLOR, restoredColor);
                require(Math.abs(restoredColor.get(0) - 0.25f) < 0.001f
                        && Math.abs(restoredColor.get(1) - 0.5f) < 0.001f
                        && Math.abs(restoredColor.get(2) - 0.75f) < 0.001f
                        && Math.abs(restoredColor.get(3) - 0.5f) < 0.001f, "current color restored");
                require(GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH) == savedMvDepth,
                        "modelview matrix stack depth restored after exception");
                GL11.glMatrixMode(GL11.GL_TEXTURE);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
            }
            require(glGetError() == GL_NO_ERROR, "off-frustum state scope OpenGL error");
            System.out.println("PASS off-frustum GL state scope restoration (" + (compat ? "compat" : "core") + ")");
        } finally {
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, 0);
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, 0);
            glActiveTexture(GL_TEXTURE0);
            glDisable(GL_BLEND);
            glDisable(GL_DEPTH_TEST);
            glDepthMask(true);
            glDepthFunc(GL_LESS);
            glDisable(GL_CULL_FACE);
            glCullFace(GL_BACK);
            glDisable(GL_SCISSOR_TEST);
            glColorMask(true, true, true, true);
            glDeleteTextures(new int[] {tex0, tex1});
        }
    }

    private static void pushTranslatedMatrix(int mode, float x) {
        GL11.glMatrixMode(mode);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glTranslatef(x, 0, 0);
    }

    private static void requireMatrixTranslation(int matrix, float expected) {
        try (var stack = stackPush()) {
            var values = stack.mallocFloat(16);
            GL11.glGetFloatv(matrix, values);
            require(values.get(12) == expected, "restore matrix translation for " + matrix);
        }
    }

    private static void verifyStableLowResolutionEdge() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F, 11);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var host = new int[WIDTH];
            var output = new int[WIDTH];
            var depth = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(output, RTX);
            Arrays.fill(depth, 0, 11, 0.70f);
            Arrays.fill(depth, 11, WIDTH, OPAQUE);
            colors(rtxColor, output);
            depths(hostDepth, depth);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            var tiny = new float[11];
            for (float jitteredHit : new float[]{0.70f, OPAQUE, OPAQUE, 0.70f}) {
                Arrays.fill(tiny, 0, 5, 0.70f);
                Arrays.fill(tiny, 5, tiny.length, OPAQUE);
                tiny[5] = jitteredHit;
                depths(rtxDepth, tiny);
                colors(hostColor, host);
                require(composite.checkpointLateRaster(target), "solid silhouette checkpoint");
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, true, null), "solid silhouette draw");
                var rgba = stack.malloc(WIDTH * 4);
                glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
                require(Byte.toUnsignedInt(rgba.get(10 * 4)) == RTX >> 16,
                        "solid foreground silhouette stays ray-traced without a vanilla border across jitter phases");
                require(Byte.toUnsignedInt(rgba.get(11 * 4)) == RTX >> 16,
                        "solid background silhouette stays ray-traced without a vanilla border across jitter phases");
                require(Byte.toUnsignedInt(rgba.get(4 * 4)) == RTX >> 16,
                        "the foreground away from the edge stays ray-traced");
                require(Byte.toUnsignedInt(rgba.get(16 * 4)) == RTX >> 16,
                        "the background away from the edge stays ray-traced");
            }
            // A 1-pixel thin cutout strand surrounded on both sides by background stays stably on host raster.
            Arrays.fill(depth, OPAQUE);
            depth[10] = 0.70f;
            depths(hostDepth, depth);
            for (float jitteredHit : new float[]{0.70f, OPAQUE, OPAQUE, 0.70f}) {
                Arrays.fill(tiny, OPAQUE);
                tiny[5] = jitteredHit;
                depths(rtxDepth, tiny);
                colors(hostColor, host);
                require(composite.checkpointLateRaster(target), "thin cutout strand checkpoint");
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, true, null), "thin cutout strand draw");
                var rgba = stack.malloc(WIDTH * 4);
                glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
                require(Byte.toUnsignedInt(rgba.get(10 * 4)) == HOST_BACKGROUND >> 16,
                        "the 1-pixel cutout strand remains stable across the jitter cycle");
                require(Byte.toUnsignedInt(rgba.get(4 * 4)) == RTX >> 16,
                        "background left of the thin strand stays ray-traced");
                require(Byte.toUnsignedInt(rgba.get(16 * 4)) == RTX >> 16,
                        "background right of the thin strand stays ray-traced");
            }
            float farDepth = 256f * (1f - 0.05f / 96f) / (256f - 0.05f);
            Arrays.fill(tiny, 1f);
            tiny[7] = farDepth;
            depths(rtxDepth, tiny);
            for (boolean connected : new boolean[]{true, false}) {
                Arrays.fill(depth, 1f);
                Arrays.fill(depth, 10, 16, farDepth);
                if (!connected) depth[12] = 1f;
                depths(hostDepth, depth);
                colors(hostColor, host);
                require(composite.checkpointLateRaster(target), "distant terrain checkpoint");
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, true, null), "distant terrain draw");
                var rgba = stack.malloc(WIDTH * 4);
                glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
                require(Byte.toUnsignedInt(rgba.get(10 * 4)) == (connected ? RTX : HOST_BACKGROUND) >> 16,
                        "distant RTX edge recovery requires an uninterrupted host depth match");
                require(Byte.toUnsignedInt(rgba.get(9 * 4)) == HOST_BACKGROUND >> 16,
                        "distant recovery cannot fill an actual sky pixel");
            }
            require(glGetError() == GL_NO_ERROR, "cutout edge OpenGL error");
            System.out.println("PASS low-resolution depth keeps solid silhouettes borderless and thin strands stable through four jitter phases");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth});
        }
    }

    private static void verifyCompatibilityProfileAlphaTestIsolation() throws ReflectiveOperationException {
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
                verifyHostColorCopy();
                verifyOffFrustumStateScopeRestoration(true);
            } finally {
                glDeleteBuffers(waterBuffer);
                glDeleteBuffers(glassBuffer);
            }
        } finally {
            glfwDestroyWindow(compatWindow);
        }
    }

    private static void verifyHostColorCopy() throws ReflectiveOperationException {
        var copy = GlInterop.class.getDeclaredMethod("copyHostColorFramebuffer",
                int.class, int.class, int.class, int.class, int.class, int.class);
        copy.setAccessible(true);
        var markUnwritten = GlInterop.class.getDeclaredMethod("clearColorAlpha", int.class);
        markUnwritten.setAccessible(true);
        int source = glCreateFramebuffers();
        int destination = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int sharedColor = texture(GL_RGBA8);
        try (var stack = stackPush()) {
            glNamedFramebufferTexture(source, GL_COLOR_ATTACHMENT0, hostColor, 0);
            glNamedFramebufferTexture(destination, GL_COLOR_ATTACHMENT0, sharedColor, 0);
            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 0.5f, 0f, 1f));
            glScissor(0, 0, 1, 1);
            glEnable(GL_SCISSOR_TEST);
            glEnable(GL_FRAMEBUFFER_SRGB);
            glColorMaski(0, true, false, true, false);
            glColorMaski(1, false, true, false, true);
            copy.invoke(null, source, WIDTH, 1, destination, WIDTH, 1);
            require(glIsEnabled(GL_SCISSOR_TEST) && glIsEnabled(GL_FRAMEBUFFER_SRGB),
                    "host framebuffer copy restores sRGB and scissor");
            var mask = stack.malloc(4);
            glGetBooleani_v(GL_COLOR_WRITEMASK, 0, mask);
            require(mask.get(0) != 0 && mask.get(1) == 0 && mask.get(2) != 0 && mask.get(3) == 0,
                    "host framebuffer copy restores draw buffer zero color mask");
            glGetBooleani_v(GL_COLOR_WRITEMASK, 1, mask);
            require(mask.get(0) == 0 && mask.get(1) != 0 && mask.get(2) == 0 && mask.get(3) != 0,
                    "host framebuffer copy leaves other draw buffer color masks intact");
            var host = stack.malloc(WIDTH * 4);
            var shared = stack.malloc(WIDTH * 4);
            glGetTextureImage(hostColor, 0, GL_RGBA, GL_UNSIGNED_BYTE, host);
            glGetTextureImage(sharedColor, 0, GL_RGBA, GL_UNSIGNED_BYTE, shared);
            for (int offset = 0; offset < WIDTH * 4; offset += 4) {
                require(shared.get(offset) == (byte) 255 && shared.get(offset + 1) == (byte) 128
                        && shared.get(offset + 2) == 0 && shared.get(offset + 3) == 0,
                        "host copy preserves RGB and marks the whole shared image");
                require(host.get(offset) == (byte) 255 && host.get(offset + 1) == (byte) 128
                        && host.get(offset + 2) == 0 && host.get(offset + 3) == (byte) 255,
                        "host source remains intact");
            }
            glClearTexImage(sharedColor, 0, GL_RGBA, GL_FLOAT, stack.floats(0f, 1f, 0f, 1f));
            markUnwritten.invoke(null, destination);
            glGetTextureImage(sharedColor, 0, GL_RGBA, GL_UNSIGNED_BYTE, shared);
            for (int offset = 0; offset < WIDTH * 4; offset += 4) {
                require(shared.get(offset) == 0 && shared.get(offset + 1) == (byte) 255
                        && shared.get(offset + 2) == 0 && shared.get(offset + 3) == 0,
                        "offscreen release clears shared alpha without touching RGB");
            }
            glGetBooleani_v(GL_COLOR_WRITEMASK, 0, mask);
            require(glIsEnabled(GL_SCISSOR_TEST) && glIsEnabled(GL_FRAMEBUFFER_SRGB)
                    && mask.get(0) != 0 && mask.get(1) == 0 && mask.get(2) != 0 && mask.get(3) == 0,
                    "offscreen alpha mark preserves host state");
            require(glGetError() == GL_NO_ERROR, "host copy OpenGL error");
            System.out.println("PASS Native Present copy and offscreen release preserve RGB and clear shared alpha");
        } finally {
            glColorMask(true, true, true, true);
            glDisable(GL_SCISSOR_TEST);
            glDisable(GL_FRAMEBUFFER_SRGB);
            glDeleteFramebuffers(new int[] {source, destination});
            glDeleteTextures(new int[] {hostColor, sharedColor});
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
                meshes.put(null, meshConstructor.newInstance(null, depth, 0));
                release.invoke(texture);
                require(meshes.isEmpty() && !glIsBuffer(depth), "chest close releases its depth buffer");
            } finally {
                glDeleteBuffers(depth);
            }
        }
        require(glGetError() == GL_NO_ERROR, "chest cleanup OpenGL error");
        System.out.println("PASS chest depth buffer release repeated without a stale handle");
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

    private static void verify(boolean writesDepth, List<String> failures) {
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
            opaqueColor[0] = SHORE;
            opaqueColor[15] = HOST_OVERLAY;
            colors(hostColor, opaqueColor);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "host framebuffer");
            composite.captureTerrainPreview(target);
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
            composite.captureDeferredTranslucency(target, false);

            float[] after = writesDepth
                    ? new float[] {0.40f, WATER, WATER, GLASS, WATER, 0.55f, WATER, 0.75f, OPAQUE, WATER, GLASS, OPAQUE,
                            OPAQUE, CLEAR, OPAQUE, CLEAR, CLEAR, GLASS, GLASS, WATER, GLASS}
                    : before;
            depths(hostDepth, after);
            int[] mixedHost = {SHORE, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    HOST_BLEND, HOST_BACKGROUND, HOST_BLEND, HOST_BLEND, HOST_OVERLAY, HOST_BACKGROUND,
                    HOST_BACKGROUND, HOST_BACKGROUND, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    HOST_BLEND, HOST_BLEND, HOST_BLEND};
            colors(hostColor, mixedHost);
            composite.captureDeferredTranslucency(target, true);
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
                    machines, 0, null, true, state), "world composite draw");
            var rgba = stack.malloc(WIDTH * 4);
            var depth = stack.mallocFloat(WIDTH);
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            glReadPixels(0, 0, WIDTH, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            int[] expected = {SHORE, RTX, RTX, RTX, RTX, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    RTX_SHADOW, HOST_OVERLAY, HOST_BLEND, HOST_OVERLAY, RTX, RTX, RTX, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    RTX, RTX, HOST_BLEND};
            String mode = writesDepth ? "depth-writing host" : "depth-write-disabled host";
            for (int x = 0; x < WIDTH; x++) {
                int offset = x * 4;
                int rgb = Byte.toUnsignedInt(rgba.get(offset)) << 16
                        | Byte.toUnsignedInt(rgba.get(offset + 1)) << 8 | Byte.toUnsignedInt(rgba.get(offset + 2));
                if (rgb != expected[x] || Math.abs(depth.get(x) - after[x]) > 0.000001f) {
                    failures.add("%s: %s expected %06x at depth %.4f, got %06x at %.4f"
                            .formatted(mode, CASES[x], expected[x], after[x], rgb, depth.get(x)));
                }
            }
            // Keep the previous RTX depths and put recognizable host color in the unwritten shared image.
            colors(hostColor, mixedHost);
            depths(hostDepth, after);
            glClearTexImage(rtxColor, 0, GL_RGBA, GL_FLOAT, stack.floats(0f, 1f, 0f, 0f));
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    machines, 0, null, true, state), "world composite draw with unwritten RTX output");
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            glReadPixels(0, 0, WIDTH, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            for (int x = 0; x < WIDTH; x++) {
                int offset = x * 4;
                int rgb = Byte.toUnsignedInt(rgba.get(offset)) << 16
                        | Byte.toUnsignedInt(rgba.get(offset + 1)) << 8 | Byte.toUnsignedInt(rgba.get(offset + 2));
                require(rgb == mixedHost[x] && Math.abs(depth.get(x) - after[x]) < 0.000001f,
                        mode + ": unwritten RTX output leaves host color and depth for " + CASES[x]);
            }
            require(glGetError() == GL_NO_ERROR, "OpenGL error");
            System.out.println(mode + ": " + Arrays.toString(CASES));
            System.out.println("PASS " + mode + ": host color and depth survive unwritten RTX output");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback, machines});
        }
    }

    private static void verifyWaterRayRecovery() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F, 11);
        int waterMask = texture(GL_R32F);
        int fallbackMask = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            int[] host = new int[WIDTH];
            int[] traced = new int[WIDTH];
            float[] opaque = new float[WIDTH];
            float[] water = new float[WIDTH];
            float[] fallback = new float[WIDTH];
            float[] rays = new float[11];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(traced, RTX);
            Arrays.fill(opaque, OPAQUE);
            Arrays.fill(water, WATER);
            Arrays.fill(fallback, 1f);
            Arrays.fill(rays, GLASS);
            // The only usable water hit is two ray cells from x=10. Its midpoint is x=12.
            rays[7] = WATER;
            opaque[9] = GLASS;
            fallback[11] = GLASS;
            depths(hostDepth, opaque);
            depths(rtxDepth, rays);
            depths(fallbackMask, fallback);
            colors(rtxColor, traced);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "water edge framebuffer");
            var state = new TerrainComposite.DeferredTranslucency(waterMask, fallbackMask, false, false, true,
                    new CameraInfoParameterizedEXT(), 0, 0);
            for (boolean connected : new boolean[]{true, false}) {
                water[12] = connected ? WATER : 1f;
                depths(waterMask, water);
                Arrays.fill(host, HOST_BACKGROUND);
                colors(hostColor, host);
                composite.captureTerrainPreview(target);
                require(composite.checkpointLateRaster(target), "water recovery checkpoint");
                composite.captureDeferredTranslucency(target, false);
                Arrays.fill(host, HOST_BLEND);
                host[9] = HOST_OVERLAY;
                colors(hostColor, host);
                composite.captureDeferredTranslucency(target, true);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, true, state), "low resolution water edge draw");
                var rgba = stack.malloc(WIDTH * 4);
                glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
                require(Byte.toUnsignedInt(rgba.get(10 * 4)) == (connected ? RTX : HOST_BLEND) >> 16,
                        connected ? "a second-ring water ray repairs the cutout edge"
                                  : "a tap across a gap cannot replace the host pixel");
                require(Byte.toUnsignedInt(rgba.get(9 * 4)) == HOST_OVERLAY >> 16,
                        "water recovery preserves foreground depth");
                require(Byte.toUnsignedInt(rgba.get(11 * 4)) == HOST_BLEND >> 16,
                        "water recovery preserves unresolved host transparency");
            }
            require(glGetError() == GL_NO_ERROR, "water recovery OpenGL error");
            System.out.println("PASS low-resolution water recovery respects geometry and host transparency");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, waterMask, fallbackMask});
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
            int format = internal == GL_DEPTH_COMPONENT32F ? GL_DEPTH_COMPONENT : GL_RED;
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
