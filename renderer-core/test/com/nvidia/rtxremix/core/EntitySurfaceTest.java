package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static com.nvidia.rtxremix.InstanceInfoBlendEXT.*;
import static org.junit.jupiter.api.Assertions.*;

class EntitySurfaceTest {
    @Test
    void nativeAlphaBlendUsesTextureAndVertexOpacityWithOptionalCutout() {
        var surface = new EntitySurface(-1, true);
        var material = surface.material(3, 9);
        var instance = surface.instanceBlend();
        assertEquals(9, material.albedoTexture);
        assertEquals(1, material.opaqueExt.blendType_hasvalue);
        assertEquals(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA, material.opaqueExt.blendType_value);
        assertEquals(VK_COMPARE_OP_ALWAYS, material.opaqueExt.alphaTestType);
        assertEquals(0, instance.alphaTestEnabled);
        assertEquals(1, instance.alphaBlendEnabled);
        assertEquals(VK_BLEND_FACTOR_SRC_ALPHA, instance.srcColorBlendFactor);
        assertEquals(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, instance.dstColorBlendFactor);
        assertEquals(RT_TEXTURE_ARG_TEXTURE, instance.textureAlphaArg1Source);
        assertEquals(RT_TEXTURE_ARG_VERTEX_COLOR, instance.textureAlphaArg2Source);
        assertEquals(RT_TEX_OP_MODULATE, instance.textureAlphaOperation);

        var blendedCutout = new EntitySurface(25, true);
        assertEquals(1, blendedCutout.instanceBlend().alphaTestEnabled);
        assertEquals(25, blendedCutout.instanceBlend().alphaTestReferenceValue);
        var cutout = new EntitySurface(25, false);
        assertEquals(0, cutout.material(4, 9).opaqueExt.blendType_hasvalue);
        assertEquals(0, cutout.instanceBlend().alphaBlendEnabled);
    }

    @Test
    void applyingModelTintKeepsTheStoredGeometryImmutable() {
        var layout = MeshUploader.Topology.TRIANGLES;
        var bytes = ByteBuffer.allocate(3 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        var original = new CapturedEntityGeometry(bytes, layout);
        var tinted = original.withUniformColor(0x44805510);
        assertEquals(layout, tinted.topology());
        assertEquals(tinted, original.withUniformColor(0x44805510));
        assertNotEquals(tinted, original);
        tinted.write(bytes);
        assertEquals(0x44805510, bytes.getInt(32));
        assertEquals(0x44805510, bytes.getInt(2 * HardcodedVertex.STRIDE + 32));
        bytes.clear();
        original.write(bytes);
        assertEquals(0, bytes.getInt(32));
    }
}
