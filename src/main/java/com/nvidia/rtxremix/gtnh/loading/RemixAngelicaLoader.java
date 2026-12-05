package com.nvidia.rtxremix.gtnh.loading;

import com.gtnewhorizon.gtnhmixins.ILateMixinLoader;
import com.gtnewhorizon.gtnhmixins.LateMixin;
import cpw.mods.fml.relauncher.FMLLaunchHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@LateMixin
public final class RemixAngelicaLoader implements ILateMixinLoader {
    @Override
    public String getMixinConfig() { return "mixins.rtxremixgtnh.angelica.json"; }

    @Override
    public List<String> getMixins(Set<String> loadedMods) {
        if (!FMLLaunchHandler.side().isClient() || !loadedMods.contains("angelica")) return List.of();
        var mixins = new ArrayList<>(List.of("RenderRegionManagerMixin", "CeleritasTerrainDrawMixin",
                "CeleritasSectionVersionMixin", "AngelicaChestMeshMixin", "AngelicaModelPartMixin", "AngelicaTesrBatchMixin",
                "AngelicaWeatherMixin", "CeleritasTerrainRangeMixin", "CeleritasOcclusionCullerInvoker"));
        if (Boolean.getBoolean("rtxremix.gtnh.captureAe2") && loadedMods.contains("appliedenergistics2")) {
            mixins.addAll(List.of("CeleritasAe2BuildMixin", "CeleritasAe2MeshingMixin", "CeleritasAe2ThreadingMixin"));
        }
        boolean modFluids = (Boolean.getBoolean("rtxremix.gtnh.primaryScene")
                || Boolean.getBoolean("rtxremix.gtnh.primaryTerrain") || Boolean.getBoolean("rtxremix.gtnh.sameFrameScene"))
                && Boolean.getBoolean("rtxremix.gtnh.physicalGlass")
                && Boolean.getBoolean("rtxremix.gtnh.modFluids");
        if (Boolean.getBoolean("rtxremix.gtnh.celeritasTranslucentProvenance") || modFluids) {
            mixins.addAll(List.of("CeleritasTranslucentBuildMixin", "CeleritasTranslucentMeshingMixin",
                    "CeleritasTranslucentFaceBuffersMixin", "CeleritasTranslucentFaceEncoderMixin"));
        }
        if (Boolean.getBoolean("rtxremix.gtnh.celeritasOffFrustumTerrain")) {
            mixins.add("CeleritasOffFrustumMixin");
        }
        return mixins;
    }
}
