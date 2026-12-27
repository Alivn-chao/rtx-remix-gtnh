/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Category;
import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import net.minecraft.tileentity.TileEntityBeacon;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class Tier1GtnhFeaturesTest {
    @Test
    void heldTorchOptionsAreLocalLightOptionsWithValidDefaults() {
        assertEquals(Category.LIGHT, Option.UNDERWATER_TORCHES.category());
        assertEquals(Category.LIGHT, Option.FIRST_PERSON_SMOKE.category());
        assertTrue(Option.UNDERWATER_TORCHES.local());
        assertTrue(Option.FIRST_PERSON_SMOKE.local());
        assertEquals("False", Option.UNDERWATER_TORCHES.defaultValue);
        assertEquals("True", Option.FIRST_PERSON_SMOKE.defaultValue);
        assertEquals("True", Option.UNDERWATER_TORCHES.validValue("true"));
        assertEquals("False", Option.FIRST_PERSON_SMOKE.validValue("false"));
        assertNull(Option.UNDERWATER_TORCHES.validValue("invalid"));
        // Verify placement after VOLUME_CLOUDS so GuiRemixGraphics renders On/Off captions cleanly.
        assertTrue(Option.UNDERWATER_TORCHES.ordinal() >= Option.VOLUME_CLOUDS.ordinal());
        assertTrue(Option.FIRST_PERSON_SMOKE.ordinal() >= Option.VOLUME_CLOUDS.ordinal());
    }

    @Test
    void worldEntityCaptureClassifiesBeaconBeamAndDousedTorchModes() {
        var beacon = new TileEntityBeacon();
        assertEquals(EntitySurface.Mode.EMISSIVE_CUTOUT,
                WorldEntityCapture.classifySurfaceMode(beacon, false, false));
        assertEquals(EntitySurface.Mode.EMISSIVE,
                WorldEntityCapture.classifySurfaceMode(beacon, true, false));
        assertEquals(EntitySurface.Mode.DOUSED,
                WorldEntityCapture.classifySurfaceMode(new Object(), false, true));
        assertEquals(EntitySurface.Mode.STANDARD,
                WorldEntityCapture.classifySurfaceMode(new Object(), false, false));
    }

    @Test
    void endPortalLayoutHashDetectsBlockChangesDeterministically() {
        int[] x1 = {0, 1, 2};
        int[] y1 = {64, 64, 64};
        int[] z1 = {0, 0, 0};
        int[] x2 = {0, 1, 3};
        long h1a = EndPortalPass.computeLayoutHash(x1, y1, z1, 3);
        long h1b = EndPortalPass.computeLayoutHash(x1, y1, z1, 3);
        long h2 = EndPortalPass.computeLayoutHash(x2, y1, z1, 3);
        assertEquals(h1a, h1b);
        assertNotEquals(h1a, h2);
    }

    @Test
    void unrestrictiveStencilAcceptsDisabledAndAlwaysButRejectsClippingFuncs() {
        final int GL_ALWAYS = 0x0207;
        final int GL_EQUAL = 0x0202;
        assertTrue(WorldEntityCapture.unrestrictiveStencil(false, GL_EQUAL, GL_EQUAL));
        assertTrue(WorldEntityCapture.unrestrictiveStencil(true, GL_ALWAYS, GL_ALWAYS));
        assertFalse(WorldEntityCapture.unrestrictiveStencil(true, GL_EQUAL, GL_ALWAYS));
        assertFalse(WorldEntityCapture.unrestrictiveStencil(true, GL_ALWAYS, GL_EQUAL));
    }
}
