package com.nvidia.rtxremix.gtnh.loading;

import com.gtnewhorizon.gtnhmixins.ILateMixinLoader;
import com.gtnewhorizon.gtnhmixins.LateMixin;
import cpw.mods.fml.relauncher.FMLLaunchHandler;

import java.util.List;
import java.util.Set;

@LateMixin
public final class RemixAngelicaLoader implements ILateMixinLoader {
    @Override
    public String getMixinConfig() { return "mixins.rtxremixgtnh.angelica.json"; }

    @Override
    public List<String> getMixins(Set<String> loadedMods) {
        return FMLLaunchHandler.side().isClient() && loadedMods.contains("angelica")
                ? List.of("RenderRegionManagerMixin", "CeleritasTerrainDrawMixin", "CeleritasSectionVersionMixin", "AngelicaChestMeshMixin",
                        "AngelicaModelPartMixin", "AngelicaTesrBatchMixin")
                : List.of();
    }
}
