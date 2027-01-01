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
        MOD_GLOW,
        /** Additive self-lit modded TESR surface (beams, energy shields, aura nodes, arcane vortices, star coronas). */
        ADDITIVE_GLOW,
        /** Additive color-emissive enchantment glint overlay offset slightly off the base mesh. */
        ENCHANT_GLINT
    }

    public static final float EMISSIVE_SURFACE_INTENSITY = 100.0f;
    public static final float MOD_GLOW_INTENSITY = 6.0f;
    public static final float ENCHANT_GLINT_INTENSITY = 1.8f;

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
        return material(hash, texture, 0L, 0L, 0L);
    }

    public MaterialInfo material(long hash, long texture, long normal, long roughness, long metallic) {
        boolean shaded = mode == Mode.STANDARD || mode == Mode.DOUSED;
        boolean beaconEmissive = mode == Mode.EMISSIVE || mode == Mode.EMISSIVE_CUTOUT;
        boolean glint = mode == Mode.ENCHANT_GLINT;
        boolean additiveGlow = mode == Mode.ADDITIVE_GLOW;
        boolean emissiveSurface = beaconEmissive || mode == Mode.MOD_GLOW || additiveGlow || glint;
        int alphaOp = (mode == Mode.EMISSIVE || glint || additiveGlow)
                ? InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS : compareOp();
        int alphaRef = (mode == Mode.EMISSIVE || glint || additiveGlow) ? 0 : Math.max(0, alphaReference);
        var opaque = MaterialInfoOpaqueEXT.builder()
                .roughnessConstant(beaconEmissive ? 1.0f : glint ? 0.25f
                        : (mode == Mode.MOD_GLOW || additiveGlow) ? 0.35f : 0.70f)
                .alphaTestType(alphaOp)
                .alphaReferenceValue(alphaRef);
        if (shaded && roughness != 0) opaque.roughnessTexture(roughness).roughnessConstant(1f);
        if (shaded && metallic != 0) opaque.metallicTexture(metallic).metallicConstant(1f);
        if (glint || additiveGlow) {
            opaque.blendEnabled(true).blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_COLOR_EMISSIVE)
                    .useDrawCallAlphaState(true);
        } else if (mode == Mode.EMISSIVE) {
            opaque.blendEnabled(true).blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA_EMISSIVE);
        } else if (blended && mode != Mode.EMISSIVE_CUTOUT) {
            opaque.blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA);
        }
        var builder = MaterialInfo.builder()
                .hash(hash)
                .albedoTexture(texture)
                .normalTexture(shaded ? normal : 0L)
                .filterMode((glint || additiveGlow) ? 1 : 0);
        if (emissiveSurface && texture != 0) {
            float intensity = glint ? ENCHANT_GLINT_INTENSITY
                    : (mode == Mode.MOD_GLOW || additiveGlow) ? MOD_GLOW_INTENSITY : EMISSIVE_SURFACE_INTENSITY;
            builder.emissiveTexture(texture)
                    .emissiveIntensity(intensity);
        }
        return builder.opaqueExt(opaque.build()).build();
    }

    public InstanceInfoBlendEXT instanceBlend() {
        if (mode == Mode.ENCHANT_GLINT || mode == Mode.ADDITIVE_GLOW) {
            var ext = InstanceInfoBlendEXT.textureTimesVertexColor();
            ext.alphaBlendEnabled = 1;
            ext.srcColorBlendFactor = mode == Mode.ADDITIVE_GLOW
                    ? InstanceInfoBlendEXT.VK_BLEND_FACTOR_SRC_ALPHA
                    : InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            ext.dstColorBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            ext.srcAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ZERO;
            ext.dstAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            ext.alphaTestEnabled = 0;
            ext.alphaTestCompareOp = InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS;
            return ext;
        }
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
