package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;

/** Alpha state shared by entity material creation and native instance placement. */
public record EntitySurface(int alphaReference, boolean blended) {
    public EntitySurface {
        if (alphaReference < -1 || alphaReference > 255) {
            throw new IllegalArgumentException("Entity alpha reference must be unset or an unsigned byte");
        }
    }

    public MaterialInfo material(long hash, long texture) {
        var opaque = MaterialInfoOpaqueEXT.builder().roughnessConstant(0.85f)
                .alphaTestType(compareOp()).alphaReferenceValue(Math.max(0, alphaReference));
        if (blended) opaque.blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA);
        return MaterialInfo.builder().hash(hash).albedoTexture(texture).filterMode(0).opaqueExt(opaque.build()).build();
    }

    public InstanceInfoBlendEXT instanceBlend() {
        if (!blended && alphaReference < 0) return InstanceInfoBlendEXT.textureTimesVertexColor();
        if (!blended) return InstanceInfoBlendEXT.textureTimesVertexColorAlphaTest(alphaReference);

        var blend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(Math.max(0, alphaReference));
        blend.alphaTestEnabled = alphaReference < 0 ? 0 : 1;
        blend.alphaTestCompareOp = compareOp();
        return blend;
    }

    private int compareOp() {
        return alphaReference < 0 ? InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS : InstanceInfoBlendEXT.VK_COMPARE_OP_GREATER;
    }
}
