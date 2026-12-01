package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_FUNC;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_REF;
import static org.lwjgl.opengl.GL11.GL_CURRENT_COLOR;
import static org.lwjgl.opengl.GL11.GL_MATRIX_MODE;
import static org.lwjgl.opengl.GL11.GL_MODELVIEW;
import static org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX;
import static org.lwjgl.opengl.GL11.GL_MODELVIEW_STACK_DEPTH;
import static org.lwjgl.opengl.GL11.GL_PROJECTION;
import static org.lwjgl.opengl.GL11.GL_PROJECTION_MATRIX;
import static org.lwjgl.opengl.GL11.GL_PROJECTION_STACK_DEPTH;
import static org.lwjgl.opengl.GL11.GL_TEXTURE;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MATRIX;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_STACK_DEPTH;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Isolates OpenGL state mutated by arbitrary Forge entity renderers during off-frustum sweeps.
 * Works in both Core Profile (probes) and Compatibility Profile (Minecraft 1.7.10).
 */
@Lwjgl3Aware
final class ForgeGlStateScope implements AutoCloseable {
    private final boolean compatibilityProfile;
    private final int drawFramebuffer;
    private final int readFramebuffer;
    private final int[] viewport = new int[4];
    private final int currentProgram;
    private final int activeTexture;
    private final int texture0;
    private final int texture1;
    private final boolean rasterizerDiscard;
    private final boolean blend;
    private final int blendSrcRgb;
    private final int blendDstRgb;
    private final int blendSrcAlpha;
    private final int blendDstAlpha;
    private final int blendEqRgb;
    private final int blendEqAlpha;
    private final boolean depthTest;
    private final boolean depthMask;
    private final int depthFunc;
    private final boolean cullFace;
    private final int cullFaceMode;
    private final boolean scissorTest;
    private final boolean stencilTest;
    private final boolean polygonOffsetFill;
    private final boolean colorLogicOp;
    private final boolean sampleAlphaToCoverage;
    private final boolean colorMaskR;
    private final boolean colorMaskG;
    private final boolean colorMaskB;
    private final boolean colorMaskA;

    private final int matrixMode;
    private final MatrixStack modelviewMatrix;
    private final MatrixStack projectionMatrix;
    private final MatrixStack texture0Matrix;
    private final MatrixStack texture1Matrix;
    private final MatrixStack activeTextureMatrix;
    private final boolean alphaTest;
    private final int alphaFunc;
    private final float alphaRef;
    private final float colorR;
    private final float colorG;
    private final float colorB;
    private final float colorA;
    private final boolean tex2d0;
    private final boolean tex2d1;
    private boolean closed;

    static ForgeGlStateScope openForOffFrustumSweep() {
        return new ForgeGlStateScope();
    }

    private ForgeGlStateScope() {
        compatibilityProfile = (glGetInteger(GL_CONTEXT_PROFILE_MASK) & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0;
        drawFramebuffer = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        readFramebuffer = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        glGetIntegerv(GL_VIEWPORT, viewport);
        currentProgram = glGetInteger(GL_CURRENT_PROGRAM);
        activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        texture0 = glGetInteger(GL_TEXTURE_BINDING_2D);
        tex2d0 = compatibilityProfile && GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        texture0Matrix = compatibilityProfile ? saveTextureMatrix() : null;
        glActiveTexture(GL_TEXTURE1);
        texture1 = glGetInteger(GL_TEXTURE_BINDING_2D);
        tex2d1 = compatibilityProfile && GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        texture1Matrix = compatibilityProfile ? saveTextureMatrix() : null;
        glActiveTexture(activeTexture);
        activeTextureMatrix = compatibilityProfile && activeTexture != GL_TEXTURE0 && activeTexture != GL_TEXTURE1
                ? saveTextureMatrix() : null;

        rasterizerDiscard = glIsEnabled(GL_RASTERIZER_DISCARD);
        blend = glIsEnabled(GL_BLEND);
        blendSrcRgb = glGetInteger(GL_BLEND_SRC_RGB);
        blendDstRgb = glGetInteger(GL_BLEND_DST_RGB);
        blendSrcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA);
        blendDstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);
        blendEqRgb = glGetInteger(GL_BLEND_EQUATION_RGB);
        blendEqAlpha = glGetInteger(GL_BLEND_EQUATION_ALPHA);
        depthTest = glIsEnabled(GL_DEPTH_TEST);
        depthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
        depthFunc = glGetInteger(GL_DEPTH_FUNC);
        cullFace = glIsEnabled(GL_CULL_FACE);
        cullFaceMode = glGetInteger(GL_CULL_FACE_MODE);
        scissorTest = glIsEnabled(GL_SCISSOR_TEST);
        stencilTest = glIsEnabled(GL_STENCIL_TEST);
        polygonOffsetFill = glIsEnabled(GL_POLYGON_OFFSET_FILL);
        colorLogicOp = glIsEnabled(GL_COLOR_LOGIC_OP);
        sampleAlphaToCoverage = glIsEnabled(GL_SAMPLE_ALPHA_TO_COVERAGE);

        try (var stack = MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            glGetBooleanv(GL_COLOR_WRITEMASK, mask);
            colorMaskR = mask.get(0) != 0;
            colorMaskG = mask.get(1) != 0;
            colorMaskB = mask.get(2) != 0;
            colorMaskA = mask.get(3) != 0;
            if (compatibilityProfile) {
                var color = stack.mallocFloat(4);
                GL11.glGetFloatv(GL_CURRENT_COLOR, color);
                colorR = color.get(0);
                colorG = color.get(1);
                colorB = color.get(2);
                colorA = color.get(3);
            } else {
                colorR = colorG = colorB = colorA = 1.0f;
            }
        }

        if (compatibilityProfile) {
            matrixMode = GL11.glGetInteger(GL_MATRIX_MODE);
            modelviewMatrix = MatrixStack.save(GL_MODELVIEW, GL_MODELVIEW_STACK_DEPTH, GL_MODELVIEW_MATRIX);
            projectionMatrix = MatrixStack.save(GL_PROJECTION, GL_PROJECTION_STACK_DEPTH, GL_PROJECTION_MATRIX);
            alphaTest = GL11.glIsEnabled(GL_ALPHA_TEST);
            alphaFunc = GL11.glGetInteger(GL_ALPHA_TEST_FUNC);
            alphaRef = GL11.glGetFloat(GL_ALPHA_TEST_REF);
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        } else {
            matrixMode = 0;
            modelviewMatrix = null;
            projectionMatrix = null;
            alphaTest = false;
            alphaFunc = GL_ALWAYS;
            alphaRef = 0.0f;
        }
    }

    void prepareEntityState() {
        glUseProgram(0);
        glEnable(GL_RASTERIZER_DISCARD);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, readFramebuffer);
        glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        glActiveTexture(GL_TEXTURE0);
        glDisable(GL_BLEND);
        glEnable(GL_DEPTH_TEST);
        glDepthMask(true);
        glDepthFunc(GL_LEQUAL);
        glEnable(GL_CULL_FACE);
        glCullFace(GL_BACK);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_STENCIL_TEST);
        glDisable(GL_POLYGON_OFFSET_FILL);
        glDisable(GL_COLOR_LOGIC_OP);
        glDisable(GL_SAMPLE_ALPHA_TO_COVERAGE);
        glColorMask(true, true, true, true);
        if (compatibilityProfile) {
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
            GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
            GL11.glMatrixMode(GL_MODELVIEW);
        }
    }

    void restoreMatrixStacks() {
        if (!compatibilityProfile) return;
        modelviewMatrix.restore();
        projectionMatrix.restore();
        glActiveTexture(GL_TEXTURE0);
        texture0Matrix.restore();
        glActiveTexture(GL_TEXTURE1);
        texture1Matrix.restore();
        glActiveTexture(activeTexture);
        if (activeTextureMatrix != null) activeTextureMatrix.restore();
        GL11.glMatrixMode(matrixMode);
    }

    private static MatrixStack saveTextureMatrix() {
        return MatrixStack.save(GL_TEXTURE, GL_TEXTURE_STACK_DEPTH, GL_TEXTURE_MATRIX);
    }

    private record MatrixStack(int mode, int depthQuery, int depth, double[] top) {
        private static MatrixStack save(int mode, int depthQuery, int matrixQuery) {
            var top = new double[16];
            GL11.glGetDoublev(matrixQuery, top);
            return new MatrixStack(mode, depthQuery, GL11.glGetInteger(depthQuery), top);
        }

        private void restore() {
            GL11.glMatrixMode(mode);
            int current = GL11.glGetInteger(depthQuery);
            while (current > depth) {
                GL11.glPopMatrix();
                current--;
            }
            while (current < depth) {
                GL11.glPushMatrix();
                current++;
            }
            GL11.glLoadMatrixd(top);
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (compatibilityProfile) {
            restoreMatrixStacks();
            GL11.glPopAttrib();
        }
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, readFramebuffer);
        glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        glUseProgram(currentProgram);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, texture0);
        if (compatibilityProfile) setEnabled(GL11.GL_TEXTURE_2D, tex2d0);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, texture1);
        if (compatibilityProfile) setEnabled(GL11.GL_TEXTURE_2D, tex2d1);
        glActiveTexture(activeTexture);

        setEnabled(GL_RASTERIZER_DISCARD, rasterizerDiscard);
        setEnabled(GL_BLEND, blend);
        glBlendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
        glBlendEquationSeparate(blendEqRgb, blendEqAlpha);
        setEnabled(GL_DEPTH_TEST, depthTest);
        glDepthMask(depthMask);
        glDepthFunc(depthFunc);
        setEnabled(GL_CULL_FACE, cullFace);
        glCullFace(cullFaceMode);
        setEnabled(GL_SCISSOR_TEST, scissorTest);
        setEnabled(GL_STENCIL_TEST, stencilTest);
        setEnabled(GL_POLYGON_OFFSET_FILL, polygonOffsetFill);
        setEnabled(GL_COLOR_LOGIC_OP, colorLogicOp);
        setEnabled(GL_SAMPLE_ALPHA_TO_COVERAGE, sampleAlphaToCoverage);
        glColorMask(colorMaskR, colorMaskG, colorMaskB, colorMaskA);
        if (compatibilityProfile) {
            setEnabled(GL_ALPHA_TEST, alphaTest);
            GL11.glAlphaFunc(alphaFunc, alphaRef);
            GL11.glColor4f(colorR, colorG, colorB, colorA);
            GL11.glMatrixMode(matrixMode);
        }
    }

    private static void setEnabled(int capability, boolean enabled) {
        if (enabled) glEnable(capability);
        else glDisable(capability);
    }
}
