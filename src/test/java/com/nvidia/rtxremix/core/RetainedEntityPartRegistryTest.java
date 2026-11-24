package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RetainedEntityPartRegistryTest {
    @Test
    void keepsVisibleSlotsAndRetiresSlotsAbsentFromTheNextFrame() {
        var retired = new ArrayList<String>();
        var registry = new RetainedEntityPartRegistry<Object, String>(retired::add);
        var owner = new Object();

        registry.beginFrame();
        registry.retain(owner, 0, () -> "lid");
        registry.retain(owner, 1, () -> "latch");
        registry.endFrame();

        registry.beginFrame();
        assertEquals("lid", registry.retain(owner, 0, () -> fail("visible part was recreated")));
        registry.endFrame();
        assertEquals(List.of("latch"), retired);

        registry.clear();
        registry.clear();
        assertEquals(List.of("latch", "lid"), retired);
    }

    @Test
    void aReplacementOwnerAtTheSamePositionCannotReuseTheOldNativePart() {
        record Owner(int x) {}
        var retired = new ArrayList<String>();
        var registry = new RetainedEntityPartRegistry<Owner, String>(retired::add);
        var oldOwner = new Owner(1);
        var replacement = new Owner(1);

        registry.beginFrame();
        registry.retain(oldOwner, 0, () -> "old");
        registry.endFrame();

        registry.beginFrame();
        assertEquals("replacement", registry.retain(replacement, 0, () -> "replacement"));
        registry.endFrame();
        assertEquals(List.of("old"), retired);
    }
}
