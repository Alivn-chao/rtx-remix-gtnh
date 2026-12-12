package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VerifiedEntityLayerTest {
    @Test
    void requiresAnExactLayerAndAnOwnerCallbackEveryFrame() {
        var proof = new VerifiedEntityLayer();
        var layer = new Object();
        proof.observe(layer);
        proof.approve(true);
        proof.beginFrame();
        assertTrue(proof.ready());
        assertFalse(proof.accepts(layer));
        proof.arm();
        assertFalse(proof.accepts(new Object()));
        assertTrue(proof.accepts(layer));
        proof.handled();
        proof.beginFrame();
        assertFalse(proof.accepts(layer));
        proof.arm();
        proof.beginFrame();
        assertFalse(proof.ready());
    }

    @Test
    void refusesMissingAmbiguousOrUnverifiedLayers() {
        var proof = new VerifiedEntityLayer();
        proof.approve(true);
        assertFalse(proof.ready());
        proof.observe(new Object());
        proof.observe(new Object());
        proof.approve(true);
        assertFalse(proof.ready());
        proof.beginFrame();
        proof.observe(new Object());
        proof.approve(false);
        assertFalse(proof.ready());
    }
}
