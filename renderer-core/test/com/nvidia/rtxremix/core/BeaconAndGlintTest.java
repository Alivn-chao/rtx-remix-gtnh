/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class BeaconAndGlintTest {
    @Test
    void beaconGlassColorBlendingAndLights() {
        float[] rgb = {1f, 1f, 1f};
        // First stained glass (Red = 14) replaces white directly.
        BeaconBeamLights.blendGlassDyeRgb(rgb, 14, true);
        assertTrue(rgb[0] > 0.8f && rgb[1] < 0.25f && rgb[2] < 0.25f);

        // Second stained glass (Blue = 11) averages 50/50 into purple.
        BeaconBeamLights.blendGlassDyeRgb(rgb, 11, false);
        assertTrue(rgb[0] > 0.45f && rgb[2] > 0.45f && rgb[1] < 0.35f);

        var spot = BeaconBeamLights.buildUpwardSpotlight(10.5f, 65.0f, -4.5f, rgb[0], rgb[1], rgb[2], 4, 1.0f);
        assertNotNull(spot.diskExt);
        assertTrue(spot.diskExt.shaping_hasvalue);
        assertEquals(1.0f, spot.diskExt.direction.y, 1e-4f);
        assertEquals(BeaconBeamLights.SPOT_CONE_ANGLE_DEGREES, spot.diskExt.shaping_coneAngleDegrees, 1e-4f);
        assertTrue(spot.radiance.x > 500f);

        var shaft = BeaconBeamLights.buildShaftGlow(10.5f, 65.0f, -4.5f, rgb[0], rgb[1], rgb[2], 4, 1.0f);
        assertNotNull(shaft.cylinderExt);
        assertEquals(1.0f, shaft.cylinderExt.axis.y, 1e-4f);
        assertEquals(40.0f, shaft.cylinderExt.axisLength, 1e-4f);
    }

    @Test
    void enchantGlintMaterialAndNormalOffset() {
        var surface = new EntitySurface(-1, true, EntitySurface.Mode.ENCHANT_GLINT);
        var mat = surface.material(12345L, 99L);
        assertEquals(MaterialInfoOpaqueEXT.BLEND_TYPE_COLOR_EMISSIVE, mat.opaqueExt.blendType_value);
        assertEquals(1, mat.opaqueExt.blendType_hasvalue);
        assertEquals(EntitySurface.ENCHANT_GLINT_INTENSITY, mat.emissiveIntensity, 1e-4f);
        assertEquals(1, mat.filterMode);

        var blend = surface.instanceBlend();
        assertEquals(1, blend.alphaBlendEnabled);
        assertEquals(0, blend.alphaTestEnabled);

        ByteBuffer buf = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        HardcodedVertex.create(0, 0, 0, 0, 0, 1, 0, 0, 0xFFFFFFFF).writeTo(buf);
        HardcodedVertex.create(1, 0, 0, 0, 0, 1, 1, 0, 0xFFFFFFFF).writeTo(buf);
        HardcodedVertex.create(1, 1, 0, 0, 0, 1, 1, 1, 0xFFFFFFFF).writeTo(buf);
        HardcodedVertex.create(0, 1, 0, 0, 0, 1, 0, 1, 0xFFFFFFFF).writeTo(buf);
        buf.flip();
        var geom = new CapturedEntityGeometry(buf, MeshUploader.Topology.QUADS);
        var shifted = geom.withNormalOffset(0.0025f);
        assertNotEquals(geom, shifted);
        ByteBuffer out = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        shifted.write(out);
        assertEquals(0.0025f, out.getFloat(8), 1e-5f);
    }
}
