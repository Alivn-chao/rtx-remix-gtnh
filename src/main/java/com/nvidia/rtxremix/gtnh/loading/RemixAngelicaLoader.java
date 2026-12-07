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
        String weatherMixin = hasWeatherBatchClass() ? "AngelicaWeatherBatchMixin" : "AngelicaWeatherMixin";
        var mixins = new ArrayList<>(List.of("RenderRegionManagerMixin", "CeleritasTerrainDrawMixin",
                "CeleritasSectionVersionMixin", "CeleritasTranslucentSortMixin", "AngelicaChestMeshMixin",
                weatherMixin, "CeleritasTerrainRangeMixin", "CeleritasOcclusionCullerInvoker"));
        if (hasDynamicLightsClass()) {
            mixins.add("AngelicaDynamicLightsMixin");
        }
        if (Boolean.getBoolean("rtxremix.gtnh.captureAe2") && loadedMods.contains("appliedenergistics2")) {
            mixins.addAll(List.of("CeleritasAe2BuildMixin", "CeleritasAe2MeshingMixin", "CeleritasAe2ThreadingMixin"));
        }
        boolean primaryScene = Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.primaryScene", "true"))
                || Boolean.getBoolean("rtxremix.gtnh.primaryTerrain")
                || Boolean.getBoolean("rtxremix.gtnh.sameFrameScene");
        boolean modFluids = primaryScene
                && Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.physicalGlass", "true"))
                && Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.modFluids", "true"));
        if (Boolean.getBoolean("rtxremix.gtnh.celeritasTranslucentProvenance") || modFluids) {
            mixins.addAll(List.of("CeleritasTranslucentBuildMixin", "CeleritasTranslucentMeshingMixin",
                    "CeleritasTranslucentFaceBuffersMixin", "CeleritasTranslucentFaceEncoderMixin"));
        }
        if (Boolean.getBoolean("rtxremix.gtnh.celeritasOffFrustumTerrain")) {
            mixins.add("CeleritasOffFrustumMixin");
        }
        return mixins;
    }

    private static boolean hasWeatherBatchClass() {
        var loader = RemixAngelicaLoader.class.getClassLoader();
        return loader != null
                && loader.getResource("com/gtnewhorizons/angelica/render/WeatherRenderer$WeatherBatch.class") != null;
    }

    private static boolean hasDynamicLightsClass() {
        var loader = RemixAngelicaLoader.class.getClassLoader();
        return loader != null
                && loader.getResource("com/gtnewhorizons/angelica/dynamiclights/DynamicLights.class") != null;
    }
}
