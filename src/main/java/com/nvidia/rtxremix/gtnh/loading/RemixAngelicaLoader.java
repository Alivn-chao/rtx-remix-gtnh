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
        if (!FMLLaunchHandler.side().isClient()) return List.of();
        var mixins = new ArrayList<String>();
        if (hasClass("tectech/thing/block/RenderForgeOfGods.class")) {
            mixins.add("GodforgeRenderMixin");
        }
        if (!loadedMods.contains("angelica")) return mixins;
        String weatherMixin = hasWeatherBatchClass() ? "AngelicaWeatherBatchMixin" : "AngelicaWeatherMixin";
        mixins.addAll(List.of("RenderRegionManagerMixin", "CeleritasTerrainDrawMixin",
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
        if (Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.celeritasTranslucentProvenance", "true")) || modFluids) {
            mixins.addAll(List.of("CeleritasTranslucentBuildMixin", "CeleritasTranslucentMeshingMixin",
                    "CeleritasTranslucentFaceBuffersMixin", "CeleritasTranslucentFaceEncoderMixin"));
        }
        if (Boolean.getBoolean("rtxremix.gtnh.celeritasOffFrustumTerrain")) {
            mixins.add("CeleritasOffFrustumMixin");
        }
        return mixins;
    }

    private static boolean hasClass(String resource) {
        var loader = RemixAngelicaLoader.class.getClassLoader();
        return loader != null && loader.getResource(resource) != null;
    }

    private static boolean hasWeatherBatchClass() {
        return hasClass("com/gtnewhorizons/angelica/render/WeatherRenderer$WeatherBatch.class");
    }

    private static boolean hasDynamicLightsClass() {
        return hasClass("com/gtnewhorizons/angelica/dynamiclights/DynamicLights.class");
    }
}
