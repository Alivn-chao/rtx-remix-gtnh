package com.nvidia.rtxremix.gtnh.terrain;

import com.gtnewhorizons.angelica.rendering.celeritas.AngelicaRenderSectionManager;
import com.gtnewhorizons.angelica.rendering.celeritas.BlockRenderLayer;
import com.nvidia.rtxremix.core.TerrainSection;
import org.embeddedt.embeddium.impl.render.chunk.compile.sorting.QuadPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.region.RenderRegion;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkMeshFormats;

import java.util.ArrayList;
import java.util.List;

public final class CeleritasTerrainCoverage {
    private CeleritasTerrainCoverage() {}

    public static boolean captures(TerrainRenderPass pass) {
        return pass.name().equals("solid") || pass.name().equals("cutout_mipped");
    }

    public static boolean covers(AngelicaRenderSectionManager manager, TerrainSection.OpaqueCoverage coverage) {
        var stages = manager.getRenderPassConfiguration().vanillaRenderStages();
        var passes = new ArrayList<>(stages.getOrDefault(BlockRenderLayer.SOLID, List.of()));
        passes.addAll(stages.getOrDefault(BlockRenderLayer.CUTOUT_MIPPED, List.of()));
        if (passes.isEmpty() || passes.stream().anyMatch(pass -> !captures(pass)
                || !(pass.primitiveType() instanceof QuadPrimitiveType)
                || (pass.vertexType() != ChunkMeshFormats.COMPACT && pass.vertexType() != ChunkMeshFormats.VANILLA_LIKE))) {
            return false;
        }

        boolean hasOpaque = false;
        var lists = manager.getRenderLists().iterator(false);
        while (lists.hasNext()) {
            var list = lists.next();
            var region = list.getRegion();
            var sections = list.getSectionsWithGeometry();
            for (int i = 0; i < list.getSectionsWithGeometryCount(); i++) {
                int index = Byte.toUnsignedInt(sections[i]);
                if (!hasOpaqueData(region, passes, index)) continue;
                var section = region.getSection(index);
                if (section == null || section.isDisposed() || !coverage.covers(section.getOriginX(),
                        section.getOriginY(), section.getOriginZ(), section, section.getLastBuiltFrame())) return false;
                hasOpaque = true;
            }
        }
        return hasOpaque;
    }

    private static boolean hasOpaqueData(RenderRegion region, List<TerrainRenderPass> passes, int index) {
        for (var pass : passes) {
            var storage = region.getStorage(pass);
            if (storage != null && storage.getSliceMask(index) != 0) return true;
        }
        return false;
    }
}
