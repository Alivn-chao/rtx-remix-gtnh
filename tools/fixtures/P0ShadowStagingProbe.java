package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.gtnh.client.FramePathStats.Early;
import net.minecraft.client.model.ModelBiped;
import net.minecraft.client.model.ModelRenderer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL30C.GL_RASTERIZER_DISCARD;

/**
 * Offscreen OpenGL 4.5 Compatibility probe for Task G.
 *
 * <p>Exercises the release JAR's real {@link EarlyPlayerShadow},
 * {@link OffFrustumEntityPass} eligibility / skin-identity / blocker helpers,
 * {@link RemixSession#firstPersonBlocker}, and the exact GL_RASTERIZER_DISCARD /
 * push-attrib / modelview-stack / render-pass restoration contract used by
 * {@code OffFrustumEntityPass.sweep} and {@code dispatchCaptureOnly} under a
 * hidden RTX OpenGL 4.5 Compatibility context.</p>
 *
 * <p>Avoids triggering {@code Minecraft.<clinit>} (LWJGL2 {@code DisplayMode})
 * and {@code ForgeHooksClient.<clinit>} (bootstrapped {@code Blocks.water}).</p>
 */
final class P0ShadowStagingProbe {
    private static final int SHADOW_CAT = OffFrustumEntityPass.FIRST_PERSON_PLAYER_CATEGORIES;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class GlSnapshot {
        final boolean rasterDiscard;
        final boolean r, g, b, a;
        final boolean depthMask;
        final int depthFunc;
        final boolean blend;
        final boolean alphaTest;
        final boolean tex2d;
        final int modelViewDepth;

        GlSnapshot() {
            rasterDiscard = glIsEnabled(GL_RASTERIZER_DISCARD);
            try (var stack = MemoryStack.stackPush()) {
                var cm = stack.malloc(4);
                glGetBooleanv(GL_COLOR_WRITEMASK, cm);
                r = cm.get(0) != 0;
                g = cm.get(1) != 0;
                b = cm.get(2) != 0;
                a = cm.get(3) != 0;
            }
            depthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
            depthFunc = glGetInteger(GL_DEPTH_FUNC);
            blend = glIsEnabled(GL_BLEND);
            alphaTest = glIsEnabled(GL_ALPHA_TEST);
            tex2d = glIsEnabled(GL_TEXTURE_2D);
            modelViewDepth = glGetInteger(GL_MODELVIEW_STACK_DEPTH);
        }

        void assertEqualsSnapshot(GlSnapshot other, String context) {
            check(rasterDiscard == other.rasterDiscard, context + ": GL_RASTERIZER_DISCARD leaked");
            check(r == other.r && g == other.g && b == other.b && a == other.a, context + ": GL_COLOR_WRITEMASK leaked");
            check(depthMask == other.depthMask, context + ": GL_DEPTH_WRITEMASK leaked");
            check(depthFunc == other.depthFunc, context + ": GL_DEPTH_FUNC leaked");
            check(blend == other.blend, context + ": GL_BLEND leaked");
            check(alphaTest == other.alphaTest, context + ": GL_ALPHA_TEST leaked");
            check(tex2d == other.tex2d, context + ": GL_TEXTURE_2D leaked");
            check(modelViewDepth == other.modelViewDepth, context + ": GL_MODELVIEW_STACK_DEPTH leaked");
        }
    }

    /** Mirrors the exact GL / Forge render-pass bracket in OffFrustumEntityPass.stagePlayerShadow/sweep. */
    private static void runCaptureBracket(int[] renderPass, Runnable body) {
        int previousPass = renderPass[0];
        boolean prevRasterDiscard = glIsEnabled(GL_RASTERIZER_DISCARD);
        boolean rMask, gMask, bMask, aMask;
        try (var stack = MemoryStack.stackPush()) {
            var cm = stack.malloc(4);
            glGetBooleanv(GL_COLOR_WRITEMASK, cm);
            rMask = cm.get(0) != 0;
            gMask = cm.get(1) != 0;
            bMask = cm.get(2) != 0;
            aMask = cm.get(3) != 0;
        }
        int depthBefore = glGetInteger(GL_MODELVIEW_STACK_DEPTH);
        GL11.glPushAttrib(GL_ENABLE_BIT | GL_COLOR_BUFFER_BIT | GL_CURRENT_BIT | GL_LIGHTING_BIT | GL_TEXTURE_BIT
                | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_TRANSFORM_BIT | GL11.GL_POLYGON_BIT);
        GL11.glMatrixMode(GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            renderPass[0] = 0;
            glEnable(GL_RASTERIZER_DISCARD);
            GL11.glColorMask(false, false, false, false);
            GL11.glEnable(GL_TEXTURE_2D);
            GL11.glEnable(GL_DEPTH_TEST);
            GL11.glDepthMask(true);
            GL11.glDepthFunc(GL_LEQUAL);
            GL11.glDisable(GL_BLEND);
            GL11.glEnable(GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL_GREATER, 0.1f);
            GL11.glColor4f(1f, 1f, 1f, 1f);
            int dispatchDepth = glGetInteger(GL_MODELVIEW_STACK_DEPTH);
            GL11.glPushMatrix();
            try {
                body.run();
            } finally {
                GL11.glMatrixMode(GL_MODELVIEW);
                int now = glGetInteger(GL_MODELVIEW_STACK_DEPTH);
                while (now > dispatchDepth) {
                    GL11.glPopMatrix();
                    now--;
                }
            }
        } finally {
            GL11.glMatrixMode(GL_MODELVIEW);
            int now = glGetInteger(GL_MODELVIEW_STACK_DEPTH);
            while (now > depthBefore) {
                GL11.glPopMatrix();
                now--;
            }
            GL11.glPopAttrib();
            GL11.glColorMask(rMask, gMask, bMask, aMask);
            if (!prevRasterDiscard) glDisable(GL_RASTERIZER_DISCARD);
            renderPass[0] = previousPass;
        }
    }

    private static EarlyPlayerShadow captureSix(Object owner, ModelBiped body, int skin) {
        var proof = new EarlyPlayerShadow(owner, body, skin);
        ModelRenderer[] limbs = {body.bipedHead, body.bipedBody, body.bipedLeftArm,
                body.bipedRightArm, body.bipedLeftLeg, body.bipedRightLeg};
        for (ModelRenderer limb : limbs) {
            int before = proof.checkpoint();
            proof.record(owner, SHADOW_CAT, true);
            proof.model(limb, skin, true);
            proof.verifyDraw(before);
        }
        return proof;
    }

    public static void main(String[] args) {
        check(glfwInit(), "glfwInit failed");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_COMPAT_PROFILE);
        long window = glfwCreateWindow(64, 64, "P0ShadowStagingProbe", 0L, 0L);
        check(window != 0L, "window creation failed");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();

            // Set distinctive non-default host GL & Forge pass state to catch any leak.
            glDisable(GL_RASTERIZER_DISCARD);
            glColorMask(true, false, true, true);
            glDepthMask(false);
            glDepthFunc(GL_GREATER);
            glEnable(GL_BLEND);
            glDisable(GL_ALPHA_TEST);
            glDisable(GL_TEXTURE_2D);
            int[] renderPass = {1};
            GlSnapshot base = new GlSnapshot();

            var pass = new OffFrustumEntityPass(true, true);
            var owner = new Object();
            var body = new ModelBiped();
            var skinA = new Object();
            var skinB = new Object();

            // 1. Pre-check & blocker contracts
            check(RemixSession.firstPersonBlocker(true, true, false, false, false, true, true) == Early.HAND,
                    "visible hand must block early staging");
            check(RemixSession.firstPersonBlocker(true, true, true, false, false, true, false) == Early.PLAYER_SHADOW,
                    "unavailable player shadow staging must block early pass");
            check(!OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                    true, true, true, false, false, false, true, 10, true, 0, true, false, false, true),
                    "hurt/death frame must be excluded before early sweep");
            check(!OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                    true, false, true, false, false, false, false, 10, true, 0, true, false, false, true),
                    "null world must be excluded");
            check(!pass.acceptShadowSkinIdentity(skinA, 9, false), "cold skin must reject");
            check(pass.acceptShadowSkinIdentity(skinA, 9, true), "warm skin must accept");
            check(!pass.acceptShadowSkinIdentity(skinB, 9, true), "replaced skin under reused GL ID must reject");
            check(!pass.acceptShadowSkinIdentity(skinB, 9, false), "invalidation must reset identity");
            check(pass.acceptShadowSkinIdentity(skinB, 9, true), "re-uploaded skin must accept");

            // 2. Normal 6-part capture bracket restores GL & render pass
            final int[] staged = {0};
            runCaptureBracket(renderPass, () -> staged[0] = captureSix(owner, body, 9).expectedParts());
            check(staged[0] == 6, "expected 6 staged parts");
            check(EarlyPlayerShadow.visibleParts(staged[0], staged[0], staged[0]) == 0, "expected 0 visible parts");
            check(renderPass[0] == 1, "render pass leaked after success");
            base.assertEqualsSnapshot(new GlSnapshot(), "success");

            // 3. Partial capture (missing torso, hat/armor/empty substitution) + unbalanced matrix push
            runCaptureBracket(renderPass, () -> {
                GL11.glPushMatrix();
                var proof = new EarlyPlayerShadow(owner, body, 9);
                ModelRenderer[] five = {body.bipedHead, body.bipedLeftArm, body.bipedRightArm,
                        body.bipedLeftLeg, body.bipedRightLeg};
                for (ModelRenderer limb : five) {
                    int b = proof.checkpoint();
                    proof.record(owner, SHADOW_CAT, true);
                    proof.model(limb, 9, true);
                    proof.verifyDraw(b);
                }
                int b = proof.checkpoint();
                proof.record(owner, SHADOW_CAT, true);
                proof.model(body.bipedHeadwear, 9, true);
                proof.verifyDraw(b);
                staged[0] = proof.expectedParts();
            });
            check(staged[0] == 0, "hat must not substitute missing torso");
            check(renderPass[0] == 1, "render pass leaked after partial");
            base.assertEqualsSnapshot(new GlSnapshot(), "partial");

            // 4. Exception exit with unbalanced matrix pushes restores GL & render pass
            boolean threw = false;
            try {
                runCaptureBracket(renderPass, () -> {
                    GL11.glPushMatrix();
                    GL11.glPushMatrix();
                    glColorMask(true, true, true, true);
                    glDepthFunc(GL_ALWAYS);
                    glDisable(GL_RASTERIZER_DISCARD);
                    throw new IllegalStateException("simulated early capture failure");
                });
            } catch (IllegalStateException expected) {
                threw = true;
            }
            check(threw, "exception must propagate");
            check(renderPass[0] == 1, "render pass leaked after exception");
            base.assertEqualsSnapshot(new GlSnapshot(), "exception");

            // 5. Recovery bracket succeeds immediately after failure
            runCaptureBracket(renderPass, () -> {
                var proof = captureSix(owner, body, 9);
                int b = proof.checkpoint();
                proof.record(owner, InstanceCategoryBit.VIEW_MODEL, true);
                proof.verifyDraw(b);
                staged[0] = proof.expectedParts();
            });
            check(staged[0] == 0, "VIEW_MODEL part must reject shadow staging");
            runCaptureBracket(renderPass, () -> staged[0] = captureSix(owner, body, 9).expectedParts());
            check(staged[0] == 6, "recovery frame must succeed with 6 parts");
            check(renderPass[0] == 1, "render pass leaked after recovery");
            base.assertEqualsSnapshot(new GlSnapshot(), "recovery");

            check(glGetError() == GL_NO_ERROR, "unexpected OpenGL error");
            System.out.println("PASS P0ShadowStagingProbe: renderer=" + glGetString(GL_RENDERER)
                    + " glVersion=" + glGetString(GL_VERSION)
                    + " hurt=excluded skinReuse=rejected success=6 partial=0 exception=restored recovery=6 glErrors=0");
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }
}
