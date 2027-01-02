package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.client.model.ModelBiped;
import net.minecraft.client.model.ModelRenderer;

/** One capture-only player dispatch. A hand, armor or hat draw cannot replace a missing body part. */
final class EarlyPlayerShadow {
    private static final int BODY = 0x3f;
    private final Object owner;
    private final ModelBiped body;
    private final int skin;
    private int seen;
    private int parts;
    private int emptyDraws;
    private boolean incomplete;

    EarlyPlayerShadow(Object owner, ModelBiped body, int skin) {
        this.owner = owner;
        this.body = body;
        this.skin = skin;
        if (owner == null || body == null || skin <= 0) {
            incomplete = true;
        }
    }

    void model(ModelRenderer part, int texture, boolean standard) {
        if (body == null) {
            incomplete = true;
            return;
        }
        if (part == null) return;
        int bit = part == body.bipedHead ? 1 : part == body.bipedBody ? 2
                : part == body.bipedLeftArm ? 4 : part == body.bipedRightArm ? 8
                : part == body.bipedLeftLeg ? 16 : part == body.bipedRightLeg ? 32 : 0;
        if (bit == 0) return;
        if (texture != skin || !standard || (seen & bit) != 0) incomplete = true;
        seen |= bit;
    }

    void record(Object partOwner, int category, boolean captured) {
        if (partOwner != owner || category != OffFrustumEntityPass.FIRST_PERSON_PLAYER_CATEGORIES || !captured) {
            incomplete = true;
        } else {
            parts++;
        }
    }

    // Capture hooks can return "keep host draw" even on success. Require one real capture or a
    // proven empty cutout for each nonempty draw, including equipment after the six base parts.
    int checkpoint() { return parts + emptyDraws; }
    void verifiedEmpty() { emptyDraws++; }
    void verifyDraw(int before) {
        if (before < 0 || checkpoint() != before + 1) reject();
    }
    void reject() { incomplete = true; }
    boolean isIncomplete() { return incomplete; }

    int expectedParts() {
        return !incomplete && seen == BODY && parts >= Integer.bitCount(BODY) ? parts : 0;
    }

    /** Receipts come from RemixEntitySubmitter after native instance publication, never from draw attempts. */
    static int visibleParts(int expected, int offFrustumParts, int totalParts) {
        return expected >= Integer.bitCount(BODY) && expected == offFrustumParts && totalParts >= expected
                ? totalParts - offFrustumParts : -1;
    }
}
