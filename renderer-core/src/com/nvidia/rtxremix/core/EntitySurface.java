package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;

import java.util.Objects;

/** Alpha and surface-emission state shared by entity material creation and native instance placement. */
public record EntitySurface(int alphaReference, boolean blended, Mode mode) {
    /** Matches upstream {@code EntitySurfaceMode} extensions for doused torches and emissive beacon beams. */
    public enum Mode {
        STANDARD,
        /** Held light source whose open flame is doused (underwater or toggled off): zero emissive glow. */
        DOUSED,
        /** Blended self-lit surface (beacon outer glow sheath). */
        EMISSIVE,
        /** Alpha-tested unblended self-lit surface (beacon inner core; stays solid behind stained glass). */
        EMISSIVE_CUTOUT,
        /** Calibrated self-lit modded TESR surface (Draconic cores, Botania pylons/mana, GT lasers). */
        MOD_GLOW
    }

    public static final float EMISSIVE_SURFACE_INTENSITY = 100.0f;
    public static final float MOD_GLOW_INTENSITY = 6.0f;

    public EntitySurface(int alphaReference, boolean blended) {
        this(alphaReference, blended, Mode.STANDARD);
    }

    public EntitySurface {
        if (alphaReference < -1 || alphaReference > 255) {
            throw new IllegalArgumentException("Entity alpha reference must be unset or an unsigned byte");
        }
        Objects.requireNonNull(mode, "Entity surface mode must not be null");
    }

    public MaterialInfo material(long hash, long texture) {
        boolean beaconEmissive = mode == Mode.EMISSIVE || mode == Mode.EMISSIVE_CUTOUT;
        boolean emissiveSurface = beaconEmissive || mode == Mode.MOD_GLOW;
        int alphaOp = mode == Mode.EMISSIVE ? InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS : compareOp();
        int alphaRef = mode == Mode.EMISSIVE ? 0 : Math.max(0, alphaReference);
        var opaque = MaterialInfoOpaqueEXT.builder()
                .roughnessConstant(beaconEmissive ? 1.0f : mode == Mode.MOD_GLOW ? 0.35f : 0.70f)
                .alphaTestType(alphaOp)
                .alphaReferenceValue(alphaRef);
        if (mode == Mode.EMISSIVE) {
            opaque.blendEnabled(true).blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA_EMISSIVE);
        } else if (blended && mode != Mode.EMISSIVE_CUTOUT) {
            opaque.blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA);
        }
        var builder = MaterialInfo.builder()
                .hash(hash)
                .albedoTexture(texture)
                .filterMode(0);
        if (emissiveSurface && texture != 0) {
            builder.emissiveTexture(texture)
                    .emissiveIntensity(mode == Mode.MOD_GLOW ? MOD_GLOW_INTENSITY : EMISSIVE_SURFACE_INTENSITY);
        }
        return builder.opaqueExt(opaque.build()).build();
    }

    public InstanceInfoBlendEXT instanceBlend() {
        boolean useBlend = blended && mode != Mode.EMISSIVE_CUTOUT;
        if (!useBlend && alphaReference < 0) return InstanceInfoBlendEXT.textureTimesVertexColor();
        if (!useBlend) return InstanceInfoBlendEXT.textureTimesVertexColorAlphaTest(alphaReference);

        int effectiveAlphaRef = mode == Mode.EMISSIVE ? -1 : alphaReference;
        var blend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(Math.max(0, effectiveAlphaRef));
        blend.alphaTestEnabled = effectiveAlphaRef < 0 ? 0 : 1;
        blend.alphaTestCompareOp = effectiveAlphaRef < 0 ? InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS : compareOp();
        return blend;
    }

    private int compareOp() {
        return alphaReference < 0 ? InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS : InstanceInfoBlendEXT.VK_COMPARE_OP_GREATER;
    }
}
