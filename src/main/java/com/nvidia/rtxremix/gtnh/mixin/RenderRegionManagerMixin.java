package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import com.nvidia.rtxremix.gtnh.terrain.TerrainVertexFormat;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildOutput;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkTaskOutput;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkJobResult;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkMeshFormats;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;
import java.util.ArrayList;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.region.RenderRegionManager", remap = false)
public abstract class RenderRegionManagerMixin {
    @Inject(method = "uploadMeshes", at = @At("HEAD"), require = 0)
    private void remixGtnh$captureMeshes(CommandList commandList,
            Collection<ChunkJobResult.Success<? extends ChunkTaskOutput>> results,
            Runnable graphUpdateTrigger, CallbackInfo ci) {
        RemixClient.markTerrainHook();
        if (!RemixClient.wantsTerrainCapture()) return;
        for (var result : results) {
            if (result.output() instanceof ChunkBuildOutput build && !build.render.isDisposed()) {
                var buffers = new ArrayList<TerrainScene.RawSurface>(2);
                for (var entry : build.meshes.entrySet()) {
                    var pass = entry.getKey();
                    if (!pass.name().equals("solid") && !pass.name().equals("cutout_mipped")) continue;
                    var vertices = entry.getValue().vertexBuffer();
                    if (vertices == null) continue;
                    TerrainVertexFormat format;
                    if (pass.vertexType() == ChunkMeshFormats.COMPACT) format = TerrainVertexFormat.COMPACT;
                    else if (pass.vertexType() == ChunkMeshFormats.VANILLA_LIKE) format = TerrainVertexFormat.VANILLA_LIKE;
                    else continue;
                    var layer = pass.supportsFragmentDiscard() ? TerrainScene.Layer.CUTOUT : TerrainScene.Layer.SOLID;
                    buffers.add(new TerrainScene.RawSurface(format, layer, vertices.getDirectBuffer()));
                }
                var section = build.render;
                RemixClient.capture(new TerrainScene.Section(section.getOriginX(), section.getOriginY(),
                        section.getOriginZ(), section, section::isDisposed), build.buildTime, buffers);
            }
        }
    }
}
