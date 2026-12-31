package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.client.FramePathStats.Early;
import net.minecraft.client.model.ModelBiped;
import net.minecraft.client.model.ModelRenderer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EarlyPlayerShadowTest {
    private final Object owner = new Object();
    private final ModelBiped body = new ModelBiped();
    private final ModelRenderer[] parts = {body.bipedHead, body.bipedBody, body.bipedLeftArm,
            body.bipedRightArm, body.bipedLeftLeg, body.bipedRightLeg};
    private static final int CATEGORY = OffFrustumEntityPass.FIRST_PERSON_PLAYER_CATEGORIES;

    @Test
    void playerExperimentCannotBypassVisibleHandOrOpenScreen() {
        assertNull(RemixSession.firstPersonBlocker(true, true, true, false, false, true, true));
        assertEquals(Early.PLAYER_SHADOW, RemixSession.firstPersonBlocker(true, true, true, false, false, true, false));
        assertEquals(Early.HAND, RemixSession.firstPersonBlocker(true, false, true, false, false, true, true));
        assertEquals(Early.HAND, RemixSession.firstPersonBlocker(true, true, false, false, false, true, true));
        assertEquals(Early.HAND, RemixSession.firstPersonBlocker(true, true, true, true, false, true, true));
        assertEquals(Early.HAND, RemixSession.firstPersonBlocker(true, true, true, false, true, true, true));
    }

    private EarlyPlayerShadow capture(int skip) {
        var proof = new EarlyPlayerShadow(owner, body, 9);
        for (int i = 0; i < parts.length; i++) {
            if (i == skip) continue;
            proof.record(owner, CATEGORY, true);
            proof.model(parts[i], 9, true);
        }
        return proof;
    }

    @Test
    void onlySixDistinctBasePartsCanProveThePlayer() {
        for (int skip = 0; skip < parts.length; skip++) {
            var missing = capture(skip);
            missing.record(owner, CATEGORY, true);
            missing.model(body.bipedHeadwear, 9, true);
            assertEquals(0, missing.expectedParts());
            var wrongSkin = capture(skip);
            wrongSkin.record(owner, CATEGORY, true);
            wrongSkin.model(parts[skip], 12, true);
            assertEquals(0, wrongSkin.expectedParts());
            var overlay = capture(skip);
            overlay.record(owner, CATEGORY, true);
            overlay.model(parts[skip], 9, false);
            assertEquals(0, overlay.expectedParts());
        }
        var all = capture(-1);
        assertEquals(6, all.expectedParts());
        all.record(owner, CATEGORY, true);
        all.model(body.bipedHeadwear, 9, true);
        assertEquals(7, all.expectedParts());
        all.record(owner, CATEGORY, true);
        all.model(body.bipedBody, 9, true);
        assertEquals(0, all.expectedParts());
    }

    @Test
    void foreignRejectedAndNonShadowPartsInvalidateStaging() {
        var foreign = capture(-1);
        foreign.record(new Object(), CATEGORY, true);
        assertEquals(0, foreign.expectedParts());
        var rejected = capture(-1);
        rejected.record(owner, CATEGORY, false);
        assertEquals(0, rejected.expectedParts());
        var visible = capture(-1);
        visible.record(owner, 0, true);
        assertEquals(0, visible.expectedParts());
        var error = capture(-1);
        error.reject();
        assertEquals(0, error.expectedParts());
        assertEquals(6, capture(-1).expectedParts(), "a failed frame does not poison the next capture");
    }

    @Test
    void extraDrawMustProduceAReceiptOrProveAnEmptyCutout() {
        var accepted = capture(-1);
        int before = accepted.checkpoint();
        accepted.verifiedEmpty();
        accepted.verifyDraw(before);
        assertEquals(6, accepted.expectedParts());
        before = accepted.checkpoint();
        accepted.record(owner, CATEGORY, true);
        accepted.verifyDraw(before);
        assertEquals(7, accepted.expectedParts());
        accepted.verifyDraw(accepted.checkpoint());
        assertEquals(0, accepted.expectedParts(), "an unsupported item must keep late capture");
        var missing = capture(1);
        missing.verifiedEmpty();
        assertEquals(0, missing.expectedParts(), "transparent armor cannot replace the torso");
    }

    @Test
    void hiddenPlayerCannotReplaceAnUnsubmittedAnimalOrChest() {
        assertEquals(0, EarlyPlayerShadow.visibleParts(7, 7, 7));
        assertEquals(-1, EarlyPlayerShadow.visibleParts(7, 6, 13));
        assertEquals(-1, EarlyPlayerShadow.visibleParts(7, 8, 13));
        assertEquals(-1, EarlyPlayerShadow.visibleParts(7, 7, 6));
        assertEquals(-1, EarlyPlayerShadow.visibleParts(0, 0, 6));
        assertTrue(EarlyEntityProbe.completePublication(6, 1, EarlyPlayerShadow.visibleParts(7, 7, 13), 3));
        assertFalse(EarlyEntityProbe.completePublication(6, 1, EarlyPlayerShadow.visibleParts(7, 7, 12), 3));
        assertFalse(EarlyEntityProbe.completePublication(6, 1, EarlyPlayerShadow.visibleParts(7, 7, 13), 2));
    }

    @Test
    void offScreenObjectsKeepLateTraversalAndStatsDistinguishReceiptsFromAttempts() {
        assertTrue(OffFrustumEntityPass.canStagePlayerOnly(true, 0, 0, 0, 0));
        assertFalse(OffFrustumEntityPass.canStagePlayerOnly(false, 0, 0, 0, 0));
        assertFalse(OffFrustumEntityPass.canStagePlayerOnly(true, 1, 0, 0, 0));
        assertFalse(OffFrustumEntityPass.canStagePlayerOnly(true, 0, 1, 0, 0));
        assertFalse(OffFrustumEntityPass.canStagePlayerOnly(true, 0, 0, 1, 0));
        assertFalse(OffFrustumEntityPass.canStagePlayerOnly(true, 0, 0, 0, 1));
        var stats = new FramePathStats();
        stats.shadowStaged();
        stats.shadowStaged();
        stats.shadowPublished();
        assertTrue(stats.status().contains("shadowPublished=1/2"));
    }
}
