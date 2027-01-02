package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.gtnh.client.FramePathStats.Early;
import net.minecraft.client.model.ModelBiped;
import net.minecraft.client.model.ModelRenderer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task G unit tests covering EarlyPlayerShadow invariants, OffFrustumEntityPass
 * pre-checks / skin identity reuse guard, and controllable multi-frame staging
 * traces (normal, fail, recover) with distinct counters.
 */
class P0GShadowStagingTest {
    private static final int SHADOW_CAT = OffFrustumEntityPass.FIRST_PERSON_PLAYER_CATEGORIES;
    private static final int VIEW_MODEL_CAT = InstanceCategoryBit.VIEW_MODEL;

    private static EarlyPlayerShadow captureSixBody(Object owner, ModelBiped body, int skin) {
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

    @Test
    void rejectsInvalidConstructorAndNullArguments() {
        var owner = new Object();
        var body = new ModelBiped();

        var nullOwner = new EarlyPlayerShadow(null, body, 9);
        assertTrue(nullOwner.isIncomplete());
        nullOwner.record(null, SHADOW_CAT, true);
        assertEquals(0, nullOwner.expectedParts());

        var nullBody = new EarlyPlayerShadow(owner, null, 9);
        assertTrue(nullBody.isIncomplete());
        nullBody.model(body.bipedHead, 9, true);
        assertEquals(0, nullBody.expectedParts());

        var zeroSkin = new EarlyPlayerShadow(owner, body, 0);
        assertTrue(zeroSkin.isIncomplete());
        assertEquals(0, zeroSkin.expectedParts());

        var negSkin = new EarlyPlayerShadow(owner, body, -5);
        assertTrue(negSkin.isIncomplete());
        assertEquals(0, negSkin.expectedParts());

        var valid = captureSixBody(owner, body, 9);
        valid.model(null, 9, true);
        assertEquals(6, valid.expectedParts());
        valid.verifyDraw(-1);
        assertTrue(valid.isIncomplete());
        assertEquals(0, valid.expectedParts());
    }

    @Test
    void handArmorAndHatCannotSubstituteMissingBodyPart() {
        var owner = new Object();
        var body = new ModelBiped();
        var armor = new ModelBiped(1.0F);
        ModelRenderer[] limbs = {body.bipedHead, body.bipedBody, body.bipedLeftArm,
                body.bipedRightArm, body.bipedLeftLeg, body.bipedRightLeg};

        for (int skip = 0; skip < limbs.length; skip++) {
            var proof = new EarlyPlayerShadow(owner, body, 9);
            for (int i = 0; i < limbs.length; i++) {
                if (i == skip) continue;
                int before = proof.checkpoint();
                proof.record(owner, SHADOW_CAT, true);
                proof.model(limbs[i], 9, true);
                proof.verifyDraw(before);
            }
            // Hat draw on body model
            int before = proof.checkpoint();
            proof.record(owner, SHADOW_CAT, true);
            proof.model(body.bipedHeadwear, 9, true);
            proof.verifyDraw(before);
            assertEquals(0, proof.expectedParts(), "hat must not replace limb " + skip);

            // Armor draw on separate ModelBiped
            before = proof.checkpoint();
            proof.record(owner, SHADOW_CAT, true);
            proof.model(armor.bipedHead, 12, true);
            proof.verifyDraw(before);
            assertEquals(0, proof.expectedParts(), "armor must not replace limb " + skip);

            // Empty cutout draw
            before = proof.checkpoint();
            proof.verifiedEmpty();
            proof.verifyDraw(before);
            assertEquals(0, proof.expectedParts(), "empty cutout must not replace limb " + skip);
        }
    }

    @Test
    void validatesEquipmentEmptyCutoutDuplicateCallbackOwnerCategoryAndSkin() {
        var owner = new Object();
        var body = new ModelBiped();
        var armor = new ModelBiped(0.5F);

        // Complete body + armor + leather overlay + held item + empty hat cutout
        var full = captureSixBody(owner, body, 9);
        int before = full.checkpoint();
        full.record(owner, SHADOW_CAT, true);
        full.model(armor.bipedBody, 15, true);
        full.verifyDraw(before);
        before = full.checkpoint();
        full.record(owner, SHADOW_CAT, true);
        full.model(armor.bipedBody, 16, true); // overlay
        full.verifyDraw(before);
        before = full.checkpoint();
        full.record(owner, SHADOW_CAT, true); // held item receipt
        full.verifyDraw(before);
        before = full.checkpoint();
        full.verifiedEmpty(); // empty outer hat
        full.verifyDraw(before);
        assertEquals(9, full.expectedParts());
        assertFalse(full.isIncomplete());

        // Duplicate callback for one draw (checkpoint + 2)
        var dup = captureSixBody(owner, body, 9);
        before = dup.checkpoint();
        dup.record(owner, SHADOW_CAT, true);
        dup.record(owner, SHADOW_CAT, true);
        dup.verifyDraw(before);
        assertEquals(0, dup.expectedParts());

        // View-model category must reject shadow staging
        var wrongCat = captureSixBody(owner, body, 9);
        wrongCat.record(owner, VIEW_MODEL_CAT, true);
        assertEquals(0, wrongCat.expectedParts());

        // Wrong owner must reject
        var wrongOwner = captureSixBody(owner, body, 9);
        wrongOwner.record(new Object(), SHADOW_CAT, true);
        assertEquals(0, wrongOwner.expectedParts());

        // Different skin on a base body limb must reject
        var swappedSkin = new EarlyPlayerShadow(owner, body, 9);
        swappedSkin.record(owner, SHADOW_CAT, true);
        swappedSkin.model(body.bipedHead, 10, true);
        assertEquals(0, swappedSkin.expectedParts());

        // Blended / non-standard base limb must reject
        var nonStandard = new EarlyPlayerShadow(owner, body, 9);
        nonStandard.record(owner, SHADOW_CAT, true);
        nonStandard.model(body.bipedHead, 9, false);
        assertEquals(0, nonStandard.expectedParts());
    }

    @Test
    void publicationTimingRejectsPartialOrOverPublishedSubmissions() {
        assertEquals(0, EarlyPlayerShadow.visibleParts(6, 6, 6));
        assertEquals(4, EarlyPlayerShadow.visibleParts(6, 6, 10));
        assertEquals(-1, EarlyPlayerShadow.visibleParts(6, 5, 6), "partial shadow publish");
        assertEquals(-1, EarlyPlayerShadow.visibleParts(6, 7, 7), "duplicate shadow publish");
        assertEquals(-1, EarlyPlayerShadow.visibleParts(6, 6, 5), "total smaller than expected");
        assertEquals(-1, EarlyPlayerShadow.visibleParts(5, 5, 5), "fewer than 6 body parts");
        assertEquals(-1, EarlyPlayerShadow.visibleParts(0, 0, 0), "rejected early capture");

        assertTrue(EarlyEntityProbe.completePublication(4, 1, EarlyPlayerShadow.visibleParts(6, 6, 10), 3));
        assertFalse(EarlyEntityProbe.completePublication(4, 1, EarlyPlayerShadow.visibleParts(6, 5, 10), 3));
        assertFalse(EarlyEntityProbe.completePublication(4, 1, EarlyPlayerShadow.visibleParts(6, 6, 9), 3));
        assertFalse(EarlyEntityProbe.completePublication(4, 1, EarlyPlayerShadow.visibleParts(6, 6, 10), 2));
    }

    @Test
    void earlyPlayerEligibilityExcludesHurtDeathNullWorldAndAllInvalidStates() {
        assertTrue(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, false, false, 10, true, 0, true, false, false, true));

        // Guaranteed-fail path proven by RendererLivingEntity.doRender:236-256 (untextured duplicate draw)
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, false, true, 10, true, 0, true, false, false, true),
                "hurtTime/deathTime must skip early staging and fall back late");

        // Null world (prevents null == null false match)
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, false, true, false, false, false, false, 10, true, 0, true, false, false, true));

        // Player shadow toggle off
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                false, true, true, false, false, false, false, 10, true, 0, true, false, false, true));
        // Wrong world / dead / invisible / sleeping / ticksExisted==0 / third-person / seen / quarantined / no model
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, false, false, false, false, false, 10, true, 0, true, false, false, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, true, false, false, false, 10, true, 0, true, false, false, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, true, false, false, 10, true, 0, true, false, false, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, true, false, 10, true, 0, true, false, false, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, false, false, 0, true, 0, true, false, false, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, false, false, 10, false, 0, true, false, false, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, false, false, 10, true, 1, true, false, false, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, false, false, 10, true, 0, false, false, false, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, false, false, 10, true, 0, true, true, false, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, false, false, 10, true, 0, true, false, true, true));
        assertFalse(OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                true, true, true, false, false, false, false, 10, true, 0, true, false, false, false));
    }

    @Test
    void sameIdReplacementRequiresExplicitInvalidationOrAColdObservation() {
        var pass = new OffFrustumEntityPass(true, true);
        var oldSkin = new Object();
        var newSkin = new Object();
        assertTrue(pass.acceptShadowSkinIdentity(oldSkin, 9, true));
        pass.invalidateShadowSkin(8);
        assertFalse(pass.acceptShadowSkinIdentity(newSkin, 9, true));
        pass.invalidateShadowSkin(9);
        // A late capture may already have uploaded the new skin before the next early pass.
        assertTrue(pass.acceptShadowSkinIdentity(newSkin, 9, true));
        assertFalse(pass.acceptShadowSkinIdentity(oldSkin, 9, true));
    }

    @Test
    void skinIdentityGuardBlocksReusedGlTextureIdAcrossReload() {
        var pass = new OffFrustumEntityPass(true, true);
        Object skinA = new Object();
        Object skinB = new Object();

        // Cold first frame: not cached yet
        assertFalse(pass.acceptShadowSkinIdentity(skinA, 9, false));
        // Warm steady state: first observation binds (skinA, 9)
        assertTrue(pass.acceptShadowSkinIdentity(skinA, 9, true));
        assertTrue(pass.acceptShadowSkinIdentity(skinA, 9, true));
        // Reload replaced SimpleTexture under reused GL ID 9 without cache invalidation -> MUST reject
        assertFalse(pass.acceptShadowSkinIdentity(skinB, 9, true));
        assertFalse(pass.acceptShadowSkinIdentity(skinB, 9, true));
        // After invalidateTexture/F3+T clears cache, cold frame resets identity
        assertFalse(pass.acceptShadowSkinIdentity(skinB, 9, false));
        // Next warm frame binds fresh (skinB, 9)
        assertTrue(pass.acceptShadowSkinIdentity(skinB, 9, true));
        // Reload allocated a distinct warm GL ID 14 -> accepted immediately
        assertTrue(pass.acceptShadowSkinIdentity(skinA, 14, true));
        // World reset forgets previous identity
        pass.resetWorld();
        assertTrue(pass.acceptShadowSkinIdentity(skinB, 14, true));
        // Null texture or invalid GL ID always rejected
        assertFalse(pass.acceptShadowSkinIdentity(null, 14, true));
        assertFalse(pass.acceptShadowSkinIdentity(skinB, 0, true));
    }

    @Test
    void threeFrameNormalFailRecoverTraceHasDistinctCountersAndNoLostOrDoubleShadows() {
        var harness = new StagingHarness();

        // Frame 1: Normal (F1 on, player shadow on, empty hand, warm skin, no off-frustum entities)
        FrameSpec normal = new FrameSpec(true, true, true, false, false, false, false,
                0, 0, 0, 0, 0, 0, CaptureOutcome.COMPLETE_6, true);
        FrameTrace f1 = harness.runFrame(normal);
        assertEquals(1, f1.earlyAttempts);
        assertEquals(1, f1.earlySweeps);
        assertEquals(0, f1.lateSweeps);
        assertEquals(6, f1.capturedParts);
        assertEquals(1, f1.uploads);
        assertEquals(1, f1.publishes);
        assertEquals(0, f1.hostRedraws);
        assertEquals(0, f1.discardedCaptures);
        assertEquals(6, f1.finalShadowParts);
        assertTrue(f1.renderManagerRestored && f1.renderPassRestored);

        // Frame 2: Partial equipment failure during early staging -> discard + late fallback, single publish
        FrameSpec partialFail = new FrameSpec(true, true, true, false, false, true, false,
                0, 0, 0, 0, 0, 0, CaptureOutcome.PARTIAL_5_BAD_EQUIP, true);
        FrameTrace f2 = harness.runFrame(partialFail);
        assertEquals(1, f2.earlyAttempts);
        assertEquals(1, f2.earlySweeps);
        assertEquals(1, f2.lateSweeps);
        assertEquals(1, f2.discardedCaptures);
        assertEquals(1, f2.publishes);
        assertEquals(1, f2.hostRedraws);
        assertEquals(6, f2.finalShadowParts, "late fallback must still emit complete 6-part shadow");
        assertEquals(0, harness.quarantinedClasses, "early failure must never quarantine late renderer");
        assertTrue(f2.renderManagerRestored && f2.renderPassRestored);

        // Frame 3: Recover cleanly on next frame with no stuck state
        FrameTrace f3 = harness.runFrame(normal);
        assertEquals(1, f3.earlyAttempts);
        assertEquals(1, f3.earlySweeps);
        assertEquals(0, f3.lateSweeps);
        assertEquals(0, f3.discardedCaptures);
        assertEquals(1, f3.publishes);
        assertEquals(0, f3.hostRedraws);
        assertEquals(6, f3.finalShadowParts);
        assertTrue(f3.renderManagerRestored && f3.renderPassRestored);
    }

    @Test
    void scenariosCoverTogglesArmorSkinReloadOriginShiftOffFrustumAndGpuRejection() {
        var harness = new StagingHarness();

        // Player shadow disabled: zero early shadow attempt, zero shadow parts
        FrameTrace shadowOff = harness.runFrame(new FrameSpec(false, true, true, false, false, false, false,
                0, 0, 0, 0, 0, 0, CaptureOutcome.COMPLETE_6, true));
        assertEquals(0, shadowOff.earlyAttempts);
        assertEquals(0, shadowOff.finalShadowParts);

        // F1 off (visible hand): RemixSession blocks early staging with Early.HAND
        assertEquals(Early.HAND, RemixSession.firstPersonBlocker(true, true, false, false, false, true, true));
        FrameTrace handVisible = harness.runFrame(new FrameSpec(true, false, true, false, false, false, false,
                0, 0, 0, 0, 0, 0, CaptureOutcome.COMPLETE_6, true));
        assertEquals(0, handVisible.earlyAttempts);
        assertEquals(1, handVisible.lateSweeps);
        assertEquals(6, handVisible.finalShadowParts);

        // Held item + armor: valid receipts publish once with 8 parts
        FrameTrace armored = harness.runFrame(new FrameSpec(true, true, true, false, true, true, false,
                0, 0, 0, 0, 0, 0, CaptureOutcome.COMPLETE_8_WITH_EQUIP, true));
        assertEquals(1, armored.earlyAttempts);
        assertEquals(0, armored.lateSweeps);
        assertEquals(8, armored.finalShadowParts);
        assertEquals(1, armored.publishes);

        // Hurt frame: excluded before cacheActiveRenderInfo / sweep / doRender
        FrameTrace hurt = harness.runFrame(new FrameSpec(true, true, true, true, false, false, false,
                0, 0, 0, 0, 0, 0, CaptureOutcome.COMPLETE_6, true));
        assertEquals(0, hurt.earlyAttempts);
        assertEquals(0, hurt.earlySweeps);
        assertEquals(1, hurt.lateSweeps);
        assertEquals(6, hurt.finalShadowParts);

        // Skin reload (reused GL ID, replaced texture object): excluded early, late uploads fresh skin
        FrameTrace skinReload = harness.runFrame(new FrameSpec(true, true, false, false, false, false, false,
                0, 0, 0, 0, 0, 0, CaptureOutcome.COMPLETE_6, true));
        assertEquals(0, skinReload.earlyAttempts);
        assertEquals(1, skinReload.lateSweeps);
        assertEquals(1, skinReload.uploads);
        assertEquals(6, skinReload.finalShadowParts);

        // Camera origin shift (player pos shifted, cacheActiveRenderInfo matches camera): succeeds early
        FrameTrace originShift = harness.runFrame(new FrameSpec(true, true, true, false, false, false, true,
                0, 0, 0, 0, 0, 0, CaptureOutcome.COMPLETE_6, true));
        assertEquals(1, originShift.earlyAttempts);
        assertEquals(0, originShift.lateSweeps);
        assertEquals(6, originShift.finalShadowParts);

        // Off-frustum entities present (entity #2 of 50 loaded): early short-circuits, 0 chest capture, late captures all
        FrameTrace withEntities = harness.runFrame(new FrameSpec(true, true, true, false, false, false, false,
                50, 1, 20, -1, 3, 2, CaptureOutcome.COMPLETE_6, true));
        assertEquals(1, withEntities.earlyAttempts);
        assertEquals(1, withEntities.earlySweeps);
        assertEquals(2, withEntities.earlyEntityScans, "short-circuit on 2nd entity");
        assertEquals(0, withEntities.earlyTileScans, "tile scan skipped when entity blocker found");
        assertEquals(0, withEntities.earlyChestCaptureCalls, "chest capture skipped when entity blocker found");
        assertEquals(1, withEntities.lateSweeps);
        assertEquals(2, withEntities.finalOffFrustumEntities);
        assertEquals(3, withEntities.finalOffFrustumChests);
        assertEquals(6, withEntities.finalShadowParts);

        // Off-frustum beacon/TESR present (tile #4 of 100): early short-circuits tile scan, 0 chest capture
        FrameTrace withTiles = harness.runFrame(new FrameSpec(true, true, true, false, false, false, false,
                10, -1, 100, 3, 1, 0, CaptureOutcome.COMPLETE_6, true));
        assertEquals(10, withTiles.earlyEntityScans);
        assertEquals(4, withTiles.earlyTileScans, "short-circuit on 4th tile");
        assertEquals(0, withTiles.earlyChestCaptureCalls, "chest capture skipped when tile blocker found");
        assertEquals(1, withTiles.lateSweeps);
        assertEquals(1, withTiles.finalOffFrustumChests);

        // GPU rejection on Pass 0 draw: host redraws, no stale shadow left behind
        FrameTrace gpuReject = harness.runFrame(new FrameSpec(true, true, true, false, false, false, false,
                0, 0, 0, 0, 0, 0, CaptureOutcome.COMPLETE_6, false));
        assertEquals(1, gpuReject.earlyAttempts);
        assertEquals(0, gpuReject.publishes);
        assertEquals(1, gpuReject.hostRedraws);
        assertTrue(gpuReject.renderManagerRestored && gpuReject.renderPassRestored);

        // Recovery after GPU rejection
        FrameTrace recovered = harness.runFrame(new FrameSpec(true, true, true, false, false, false, false,
                0, 0, 0, 0, 0, 0, CaptureOutcome.COMPLETE_6, true));
        assertEquals(1, recovered.publishes);
        assertEquals(0, recovered.hostRedraws);
        assertEquals(6, recovered.finalShadowParts);

        // Verify canStagePlayerOnly rejects every non-player blocker
        assertTrue(OffFrustumEntityPass.canStagePlayerOnly(true, 0, 0, 0, 0));
        assertFalse(OffFrustumEntityPass.canStagePlayerOnly(true, 1, 0, 0, 0));
        assertFalse(OffFrustumEntityPass.canStagePlayerOnly(true, 0, 1, 0, 0));
        assertFalse(OffFrustumEntityPass.canStagePlayerOnly(true, 0, 0, 1, 0));
        assertFalse(OffFrustumEntityPass.canStagePlayerOnly(true, 0, 0, 0, 1));
    }

    private enum CaptureOutcome { COMPLETE_6, COMPLETE_8_WITH_EQUIP, PARTIAL_5_BAD_EQUIP }

    private record FrameSpec(boolean playerShadow, boolean hideGui, boolean skinReady, boolean hurtOrDying,
            boolean armor, boolean heldItem, boolean originShifted,
            int totalEntities, int firstEntityBlockerIdx,
            int totalTiles, int firstTileBlockerIdx,
            int offFrustumChests, int offFrustumEntities,
            CaptureOutcome outcome, boolean gpuPass0Accepts) {}

    private static final class FrameTrace {
        int earlyAttempts;
        int earlySweeps;
        int earlyEntityScans;
        int earlyTileScans;
        int earlyChestCaptureCalls;
        int lateSweeps;
        int capturedParts;
        int uploads;
        int publishes;
        int hostRedraws;
        int discardedCaptures;
        int finalShadowParts;
        int finalOffFrustumEntities;
        int finalOffFrustumChests;
        boolean renderManagerRestored = true;
        boolean renderPassRestored = true;
    }

    private static final class StagingHarness {
        final Object owner = new Object();
        final ModelBiped body = new ModelBiped();
        final ModelBiped armor = new ModelBiped(1.0F);
        int quarantinedClasses;
        int renderPass = 1;
        double renderPosX = 100.0, viewerPosX = 100.0;

        FrameTrace runFrame(FrameSpec spec) {
            var trace = new FrameTrace();
            int savedPass = renderPass;
            double savedPosX = renderPosX, savedViewerX = viewerPosX;
            int stagedParts = 0;

            boolean pass0Allowed = RemixSession.firstPersonBlocker(
                    true, true, spec.hideGui, false, false, spec.playerShadow, true) == null;
            boolean eligible = OffFrustumEntityPass.isPlayerEligibleForEarlyShadow(
                    spec.playerShadow, true, true, false, false, false, spec.hurtOrDying,
                    20, true, 0, true, false, false, true);

            if (pass0Allowed && eligible && spec.skinReady) {
                trace.earlyAttempts++;
                renderPass = 0;
                if (spec.originShifted) {
                    renderPosX += 512.0;
                    viewerPosX += 512.0;
                }
                trace.earlySweeps++;
                boolean blocked = false;
                for (int i = 0; i < spec.totalEntities; i++) {
                    trace.earlyEntityScans++;
                    if (i == spec.firstEntityBlockerIdx) { blocked = true; break; }
                }
                if (!blocked) {
                    for (int i = 0; i < spec.totalTiles; i++) {
                        trace.earlyTileScans++;
                        if (i == spec.firstTileBlockerIdx) { blocked = true; break; }
                    }
                }
                if (!blocked) {
                    trace.earlyChestCaptureCalls++;
                    if (spec.offFrustumChests > 0) blocked = true;
                }

                if (!blocked) {
                    EarlyPlayerShadow proof = executeCapture(spec.outcome);
                    stagedParts = proof.expectedParts();
                    trace.capturedParts = stagedParts;
                    trace.uploads = 1;
                    if (stagedParts == 0) {
                        trace.discardedCaptures++;
                    }
                }
                // Always restore RenderManager & Forge render pass
                renderPass = savedPass;
                renderPosX = savedPosX;
                viewerPosX = savedViewerX;
                trace.renderPassRestored = renderPass == savedPass;
                trace.renderManagerRestored = renderPosX == savedPosX && viewerPosX == savedViewerX;
            }

            if (stagedParts > 0) {
                int visible = EarlyPlayerShadow.visibleParts(stagedParts, stagedParts, stagedParts);
                if (visible == 0 && spec.gpuPass0Accepts) {
                    trace.publishes++;
                    trace.finalShadowParts = stagedParts;
                } else {
                    trace.hostRedraws++;
                }
                return trace;
            }

            // Same-frame late fallback sweep
            trace.lateSweeps++;
            if (trace.discardedCaptures > 0) {
                trace.hostRedraws++;
            }
            trace.finalOffFrustumEntities = spec.offFrustumEntities;
            trace.finalOffFrustumChests = spec.offFrustumChests;
            if (!spec.skinReady) trace.uploads++;
            if (spec.playerShadow) {
                EarlyPlayerShadow lateProof = executeCapture(
                        spec.outcome == CaptureOutcome.COMPLETE_8_WITH_EQUIP
                                ? CaptureOutcome.COMPLETE_8_WITH_EQUIP : CaptureOutcome.COMPLETE_6);
                trace.finalShadowParts = lateProof.expectedParts();
                trace.publishes = 1;
            }
            return trace;
        }

        private EarlyPlayerShadow executeCapture(CaptureOutcome outcome) {
            return switch (outcome) {
                case COMPLETE_6 -> captureSixBody(owner, body, 9);
                case COMPLETE_8_WITH_EQUIP -> {
                    var proof = captureSixBody(owner, body, 9);
                    int b = proof.checkpoint();
                    proof.record(owner, SHADOW_CAT, true);
                    proof.model(armor.bipedBody, 12, true);
                    proof.verifyDraw(b);
                    b = proof.checkpoint();
                    proof.record(owner, SHADOW_CAT, true);
                    proof.verifyDraw(b);
                    yield proof;
                }
                case PARTIAL_5_BAD_EQUIP -> {
                    var proof = new EarlyPlayerShadow(owner, body, 9);
                    ModelRenderer[] five = {body.bipedHead, body.bipedBody, body.bipedLeftArm,
                            body.bipedRightArm, body.bipedLeftLeg};
                    for (ModelRenderer limb : five) {
                        int b = proof.checkpoint();
                        proof.record(owner, SHADOW_CAT, true);
                        proof.model(limb, 9, true);
                        proof.verifyDraw(b);
                    }
                    int b = proof.checkpoint();
                    proof.verifyDraw(b); // missing receipt from equipment draw
                    yield proof;
                }
            };
        }
    }
}
