package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.rendering.celeritas.iris.BlockRenderContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentFaces;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.embeddedt.embeddium.impl.model.quad.properties.ModelQuadFacing;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildBuffers;
import org.embeddedt.embeddium.impl.render.chunk.compile.sorting.QuadPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.terrain.material.Material;
import org.embeddedt.embeddium.impl.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexEncoder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.celeritas.AngelicaChunkBuildContext", remap = false)
public abstract class CeleritasTranslucentFaceEncoderMixin {
    @Shadow @Final private BlockRenderContext blockRenderContext;

    @WrapOperation(method = "copyRawBuffer", at = @At(value = "INVOKE", target =
            "Lorg/embeddedt/embeddium/impl/render/chunk/vertex/builder/ChunkMeshBufferBuilder;push([Lorg/embeddedt/embeddium/impl/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;Lorg/embeddedt/embeddium/impl/render/chunk/terrain/material/Material;)V"),
            require = 0)
    private void remixGtnh$recordTranslucentFace(ChunkMeshBufferBuilder buffer, ChunkVertexEncoder.Vertex[] vertices,
            Material material, Operation<Void> push, @Local(argsOnly = true) ChunkBuildBuffers buffers,
            @Local TextureAtlasSprite sprite, @Local ModelQuadFacing facing) {
        int firstVertex = buffer.count();
        push.call(buffer, vertices, material);
        var pass = material.pass;
        if (pass.primitiveType() == QuadPrimitiveType.TRIANGULATED && pass.name().equals("translucent")
                && buffer.count() == firstVertex + 4
                && (Object) buffers instanceof CeleritasTranslucentFaces.Carrier carrier) {
            int bucket = (pass.isSorted() ? ModelQuadFacing.UNASSIGNED : facing).ordinal();
            carrier.remixGtnh$translucentFaces().record(bucket, firstVertex, blockRenderContext.localPosX,
                    blockRenderContext.localPosY, blockRenderContext.localPosZ, sprite);
        }
    }
}
