package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.rendering.celeritas.AngelicaRenderSectionManager;
import com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainCoverage;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainRange;
import org.embeddedt.embeddium.impl.render.chunk.ChunkRenderMatrices;
import org.embeddedt.embeddium.impl.render.chunk.occlusion.OcclusionCuller;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.viewport.CameraTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer", remap = false)
public abstract class CeleritasTerrainDrawMixin {
    @WrapOperation(method = "drawChunkLayer", at = @At(value = "INVOKE",
            target = "Lcom/gtnewhorizons/angelica/rendering/celeritas/AngelicaRenderSectionManager;renderLayer(Lorg/embeddedt/embeddium/impl/render/chunk/ChunkRenderMatrices;Lorg/embeddedt/embeddium/impl/render/chunk/terrain/TerrainRenderPass;Lorg/embeddedt/embeddium/impl/render/viewport/CameraTransform;Lorg/embeddedt/embeddium/impl/render/viewport/CameraTransform;)V"),
            require = 0)
    private void remixGtnh$drawTerrain(AngelicaRenderSectionManager manager, ChunkRenderMatrices matrices,
            TerrainRenderPass pass, CameraTransform occlusionCamera, CameraTransform camera, Operation<Void> original) {
        if (manager.isInShadowPass()) {
            original.call(manager, matrices, pass, occlusionCamera, camera);
            return;
        }
        if (CeleritasTerrainCoverage.captures(pass)) {
            var viewport = ((CeleritasWorldRenderer) (Object) this).getLastViewport();
            float distance = manager instanceof CeleritasTerrainRange range
                    ? range.remixGtnh$searchDistance() : Float.POSITIVE_INFINITY;
            RemixClient.renderAngelicaOpaqueTerrain(
                    coverage -> CeleritasTerrainCoverage.covers(manager, coverage, true),
                    coverage -> CeleritasTerrainCoverage.covers(manager, coverage, false),
                    section -> {
                        int x = section.x() >> 4;
                        int y = section.y() >> 4;
                        int z = section.z() >> 4;
                        // In view, the published host visibility wins even while the mesh is resident.
                        return manager.isSectionVisible(x, y, z)
                                || (!OcclusionCuller.isWithinFrustum(viewport, x, y, z)
                                        && CeleritasOcclusionCullerInvoker.remixGtnh$isWithinRenderDistance(
                                                occlusionCamera, x, y, z, distance));
                    },
                    () -> original.call(manager, matrices, pass, occlusionCamera, camera));
            return;
        }
        RemixClient.renderCapturedTranslucent(() -> CeleritasTerrainCoverage.translucentDraw(manager, pass),
                () -> original.call(manager, matrices, pass, occlusionCamera, camera));
    }
}
