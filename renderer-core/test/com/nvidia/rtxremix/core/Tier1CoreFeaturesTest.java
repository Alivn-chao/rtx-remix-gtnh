/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.ErrorCode;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class Tier1CoreFeaturesTest {
    private static final float EPS = 1.0e-4f;

    @Test
    void renderOriginSnapsTo512GridAndOnlyMovesPastBoundary() {
        List<double[]> calls = new ArrayList<>();
        var origin = new RenderOrigin((x, y, z) -> {
            calls.add(new double[] {x, y, z});
            return ErrorCode.SUCCESS;
        }, true);

        Object worldA = new Object();
        assertEquals(0, RenderOrigin.snap(0.0));
        assertEquals(0, RenderOrigin.snap(255.9));
        assertEquals(512, RenderOrigin.snap(256.0));
        assertEquals(1024, RenderOrigin.snap(1200.0));
        assertEquals(-512, RenderOrigin.snap(-256.1));

        // Near (0,0) in worldA: no move needed (already at 0,0).
        assertFalse(origin.update(worldA, 100.0, 0.0, -200.0));
        assertEquals(0, origin.moveCount());
        assertTrue(calls.isEmpty());

        // Still within 512 blocks of (0,0): no move.
        assertFalse(origin.update(worldA, 511.9, 0.0, 511.9));
        assertEquals(0, origin.moveCount());

        // Cross 512 boundary: snaps to (1024, 0, 1024).
        assertTrue(origin.update(worldA, 1200.0, 0.0, 1200.0));
        assertEquals(1, origin.moveCount());
        assertEquals(1024, origin.x());
        assertEquals(0, origin.y());
        assertEquals(1024, origin.z());
        assertEquals(1, calls.size());
        assertArrayEquals(new double[] {1024.0, 0.0, 1024.0}, calls.get(0));

        // Staying near (1024, 1024) produces zero moves (hysteresis).
        assertFalse(origin.update(worldA, 700.0, 0.0, 1400.0));
        assertEquals(1, origin.moveCount());

        // Resetting world and joining a new world near (0,0) rebases back to (0,0).
        origin.reset();
        Object worldB = new Object();
        assertTrue(origin.update(worldB, 10.0, 0.0, -20.0));
        assertEquals(2, origin.moveCount());
        assertEquals(0, origin.x());
        assertEquals(0, origin.z());
    }

    @Test
    void renderOriginLatchesDisabledOnRuntimeRefusal() {
        var origin = new RenderOrigin((x, y, z) -> ErrorCode.NOT_SUPPORTED, true);
        Object world = new Object();
        assertFalse(origin.update(world, 1200.0, 0.0, 1200.0));
        assertTrue(origin.refused());
        assertFalse(origin.enabled());
        assertEquals(0, origin.moveCount());
        assertEquals(0, origin.x());
        // Subsequent updates stay no-ops.
        assertFalse(origin.update(world, 2400.0, 0.0, 2400.0));
    }

    @Test
    void sceneCameraBindOriginLocksAndResetUnlocks() {
        var camera = new SceneCamera();
        camera.bindOrigin(1024, -512);
        var modelView = new Matrix4f().identity();
        var proj = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 256f);
        camera.update(modelView, proj, 1100.0, 64.0, -400.0);
        assertEquals(1024, camera.originX());
        assertEquals(-512, camera.originZ());
        assertEquals(76.0f, camera.parameters().position.x, EPS);
        assertEquals(112.0f, camera.parameters().position.z, EPS);

        camera.resetOrigin();
        assertEquals(0, camera.originX());
        assertEquals(0, camera.originZ());
        camera.update(modelView, proj, 2200.0, 64.0, 0.0);
        assertEquals(2048, camera.originX());
    }

    @Test
    void heldLightPolicyTruthTableMatchesUpstream() {
        // Default: everything burns.
        assertTrue(HeldLightPolicy.isLit(true, false, true, false, false));
        assertTrue(HeldLightPolicy.isLit(true, false, false, true, false));
        assertTrue(HeldLightPolicy.isLit(false, false, true, false, false));

        // Local toggle puts out only local player's held lights (both flame and glowstone).
        assertFalse(HeldLightPolicy.isLit(true, true, true, false, false));
        assertFalse(HeldLightPolicy.isLit(true, true, false, false, false));
        assertTrue(HeldLightPolicy.isLit(false, true, true, false, false));

        // Underwater puts out open flames for everyone unless underwater flames are enabled.
        assertFalse(HeldLightPolicy.isLit(true, false, true, true, false));
        assertFalse(HeldLightPolicy.isLit(false, false, true, true, false));
        assertTrue(HeldLightPolicy.isLit(true, false, true, true, true));
        assertTrue(HeldLightPolicy.isLit(false, false, true, true, true));
        // Even with underwater flames enabled, local player's toggle still extinguishes.
        assertFalse(HeldLightPolicy.isLit(true, true, true, true, true));
    }

    @Test
    void heldTorchFlameFlickerBobAndSmokePhysicsStayBoundedAndDeterministic() {
        for (int i = 0; i < 200; i++) {
            double sec = i * 0.037;
            float flicker = HeldTorchEffectMath.flicker(sec, 0.0f);
            float bob = HeldTorchEffectMath.bob(sec, 1.0f);
            assertTrue(flicker >= 1.0f - HeldTorchEffectMath.FLICKER_AMPLITUDE - EPS
                    && flicker <= 1.0f + HeldTorchEffectMath.FLICKER_AMPLITUDE + EPS);
            assertTrue(Math.abs(bob) <= HeldTorchEffectMath.BOB_AMPLITUDE + EPS);
        }

        var puffsA = new HeldTorchEffectMath.Puff[HeldTorchEffectMath.SMOKE_SLOTS];
        var puffsB = new HeldTorchEffectMath.Puff[HeldTorchEffectMath.SMOKE_SLOTS];
        for (int i = 0; i < HeldTorchEffectMath.SMOKE_SLOTS; i++) {
            puffsA[i] = new HeldTorchEffectMath.Puff();
            puffsB[i] = new HeldTorchEffectMath.Puff();
        }
        int liveA = HeldTorchEffectMath.evaluateSmoke(123.4, 0.0f, puffsA);
        int liveB = HeldTorchEffectMath.evaluateSmoke(123.4, 0.0f, puffsB);
        assertEquals(liveA, liveB);
        assertTrue(liveA >= 1 && liveA <= HeldTorchEffectMath.SMOKE_SLOTS);
        for (int i = 0; i < HeldTorchEffectMath.SMOKE_SLOTS; i++) {
            assertEquals(puffsA[i].alive, puffsB[i].alive);
            assertEquals(puffsA[i].y, puffsB[i].y, EPS);
            if (puffsA[i].alive) {
                assertTrue(puffsA[i].y > 0.0f);
                assertTrue(puffsA[i].halfExtent > HeldTorchEffectMath.SMOKE_DORMANT_HALF_EXTENT);
                int col = HeldTorchEffectMath.smokeSpriteColumn(puffsA[i].age, puffsA[i].maxAge);
                assertTrue(col >= 0 && col <= 7);
            } else {
                assertEquals(HeldTorchEffectMath.SMOKE_DORMANT_HALF_EXTENT, puffsA[i].halfExtent, EPS);
            }
        }
    }

    @Test
    void heldTorchComposePoseAnchorsAtTipAndRisesAlongWorldUpInThirdPerson() {
        Matrix4f itemPose = new Matrix4f().translation(2.0f, 3.0f, 4.0f)
                .rotateZ((float) Math.toRadians(-90))
                .scale(HeldTorchEffectMath.DISPLAY_SCALE_THIRD_PERSON);
        Quaternionf facing = HeldTorchEffectMath.facingRotation(1, 0, 0, 0, 1, 0, 0, 0, -1, new Quaternionf());
        var puff = new HeldTorchEffectMath.Puff();
        puff.alive = true;
        puff.y = 0.4f;
        puff.halfExtent = 0.1f;

        Vector3f expectedTip = itemPose.transformPosition(
                new Vector3f(HeldTorchEffectMath.TIP_X, HeldTorchEffectMath.TIP_Y, HeldTorchEffectMath.TIP_Z_ITEM2D));

        Matrix4f smokePose = HeldTorchEffectMath.composeSmokePose(
                itemPose, HeldTorchEffectMath.TIP_X, HeldTorchEffectMath.TIP_Y, HeldTorchEffectMath.TIP_Z_ITEM2D,
                HeldTorchEffectMath.DISPLAY_SCALE_THIRD_PERSON,
                facing, HeldTorchEffectMath.riseFrame(false, facing),
                puff, 0.0f, null, 1.0f,
                new Vector3f(), new Vector3f(), new Matrix4f());

        Vector3f center = smokePose.transformPosition(new Vector3f(0, 0, 0));
        assertEquals(expectedTip.x, center.x, EPS);
        assertEquals(expectedTip.y + HeldTorchEffectMath.FLAME_RISE + 0.4f, center.y, EPS);
        assertEquals(expectedTip.z, center.z, EPS);
    }

    @Test
    void entitySurfaceModesConfigureBeaconEmissiveAndDousedCorrectly() {
        // Default 2-arg constructor preserves STANDARD mode.
        var std = new EntitySurface(26, false);
        assertEquals(EntitySurface.Mode.STANDARD, std.mode());

        // Beacon inner core: EMISSIVE_CUTOUT -> unblended, emissive=albedo, intensity=100, roughness=1.
        var core = new EntitySurface(26, false, EntitySurface.Mode.EMISSIVE_CUTOUT);
        MaterialInfo coreMat = core.material(100L, 42L);
        assertEquals(42L, coreMat.albedoTexture);
        assertEquals(42L, coreMat.emissiveTexture);
        assertEquals(EntitySurface.EMISSIVE_SURFACE_INTENSITY, coreMat.emissiveIntensity, EPS);
        assertEquals(1.0f, coreMat.opaqueExt.roughnessConstant, EPS);
        assertEquals(0, coreMat.opaqueExt.blendType_hasvalue);

        // Beacon outer glow: EMISSIVE -> BLEND_TYPE_ALPHA_EMISSIVE, emissive=albedo, no cutout alpha clip.
        var glow = new EntitySurface(26, true, EntitySurface.Mode.EMISSIVE);
        MaterialInfo glowMat = glow.material(101L, 42L);
        assertEquals(42L, glowMat.emissiveTexture);
        assertEquals(1, glowMat.opaqueExt.blendType_hasvalue);
        assertEquals(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA_EMISSIVE, glowMat.opaqueExt.blendType_value);
        assertEquals(com.nvidia.rtxremix.InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS, glowMat.opaqueExt.alphaTestType);
        assertEquals(0, glowMat.opaqueExt.alphaReferenceValue);
        assertEquals(0, glow.instanceBlend().alphaTestEnabled);

        // Doused torch head: distinct key from STANDARD, zero emission on fallback material.
        var doused = new EntitySurface(26, false, EntitySurface.Mode.DOUSED);
        assertNotEquals(std, doused);
        MaterialInfo dousedMat = doused.material(102L, 42L);
        assertEquals(0L, dousedMat.emissiveTexture);
    }

    @Test
    void endPortalSurfaceBakerIsSeamlessAndDesaturatesTowardLuma() {
        // Lattice steps must be non-zero integers across all 15 layers.
        for (int layer = 1; layer <= EndPortalSurfaceBaker.PORTAL_LAYERS; layer++) {
            int[] step = EndPortalSurfaceBaker.layerLattice(layer);
            assertEquals(2, step.length);
            assertTrue(step[0] != 0 || step[1] != 0);
        }

        // Synthetic sky + portal textures to test periodic wrapping & desaturation cleanly.
        int[] skyPixels = new int[16 * 16];
        int[] portalPixels = new int[16 * 16];
        for (int i = 0; i < 256; i++) {
            skyPixels[i] = 0x102030;
            portalPixels[i] = ((i * 37) & 0xFF) << 16 | ((i * 73) & 0xFF) << 8 | ((i * 19) & 0xFF);
        }
        var sky = new EndPortalSurfaceBaker.Image(skyPixels, 16, 16);
        var portal = new EndPortalSurfaceBaker.Image(portalPixels, 16, 16);

        // Exact periodicity across integer tile wrap (0.25 vs 1.25 vs -0.75).
        int c0 = EndPortalSurfaceBaker.shade(sky, portal, EndPortalSurfaceBaker.PORTAL_LAYERS, 0.25, 0.625);
        int c1 = EndPortalSurfaceBaker.shade(sky, portal, EndPortalSurfaceBaker.PORTAL_LAYERS, 1.25, 2.625);
        int cNeg = EndPortalSurfaceBaker.shade(sky, portal, EndPortalSurfaceBaker.PORTAL_LAYERS, -0.75, -0.375);
        assertEquals(c0, c1);
        assertEquals(c0, cNeg);

        // Bake + desaturate produces full-alpha RGBA and pulls chroma toward grey.
        byte[] raw = EndPortalSurfaceBaker.bake(sky, portal, EndPortalSurfaceBaker.PORTAL_LAYERS, 32);
        assertEquals(32 * 32 * 4, raw.length);
        for (int o = 3; o < raw.length; o += 4) {
            assertEquals((byte) 0xFF, raw[o]);
        }
        byte[] pureCyan = {(byte) 0, (byte) 200, (byte) 255, (byte) 0xFF};
        EndPortalSurfaceBaker.desaturate(pureCyan, EndPortalSurfaceBaker.DESATURATION);
        assertTrue((pureCyan[0] & 0xFF) > 0, "Red channel should rise toward luma");
        assertTrue((pureCyan[2] & 0xFF) < 255, "Blue channel should drop toward luma");
        assertEquals((byte) 0xFF, pureCyan[3]);

        // Block UV mapping wraps seamlessly at TILE_BLOCKS boundary (including negative coords).
        assertEquals(0.0f, EndPortalSurfaceBaker.blockUvStart(0), EPS);
        assertEquals(0.0f, EndPortalSurfaceBaker.blockUvStart(48), EPS);
        assertEquals(47.0f / 48.0f, EndPortalSurfaceBaker.blockUvStart(-1), EPS);
        assertEquals(1.0f, EndPortalSurfaceBaker.blockUvStart(-1) + EndPortalSurfaceBaker.UV_PER_BLOCK, EPS);
    }
}
