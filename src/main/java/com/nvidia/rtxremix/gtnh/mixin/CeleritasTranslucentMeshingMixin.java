package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.rendering.celeritas.world.WorldSlice;
import com.gtnewhorizon.gtnhlib.client.renderer.TessellatorManager;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentBuild;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentProvenance;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentProvenance.SectionSnapshot;
import net.minecraft.block.Block;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.world.ChunkCache;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildOutput;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.celeritas.AngelicaChunkBuilderMeshingTask", remap = false)
public abstract class CeleritasTranslucentMeshingMixin {
    @Shadow @Final protected int buildTime;

    @Unique private final CeleritasTranslucentProvenance.SectionSnapshotBuilder remixGtnh$translucent =
            SectionSnapshot.builder();
    @Unique private boolean remixGtnh$observedPass1Draw;

    @WrapMethod(method = "drawBlock", require = 0)
    private void remixGtnh$recordTranslucentProvenance(Block block, int x, int y, int z, int pass,
            Tessellator tessellator, RenderBlocks renderer, Operation<Void> draw) {
        if (pass != 1) {
            draw.call(block, x, y, z, pass, tessellator, renderer);
            return;
        }
        var beforeAccess = renderer.blockAccess;
        // Angelica's synchronous builder uses ChunkCache; its threaded builder uses WorldSlice.
        boolean buildAccess = beforeAccess instanceof WorldSlice
                || (beforeAccess instanceof ChunkCache && TessellatorManager.isOnMainThread());
        Block beforeBlock = buildAccess ? beforeAccess.getBlock(x, y, z) : null;
        int beforeMeta = buildAccess ? beforeAccess.getBlockMetadata(x, y, z) : -1;
        boolean beforeOverride = renderer.hasOverrideBlockTexture();
        draw.call(block, x, y, z, pass, tessellator, renderer);
        if (tessellator instanceof TessellatorAccessor buffer && buffer.remixGtnh$usedInts() > 0) {
            remixGtnh$observedPass1Draw = true;
            boolean sameAccess = buildAccess && beforeAccess == renderer.blockAccess;
            Block afterBlock = sameAccess ? beforeAccess.getBlock(x, y, z) : null;
            int afterMeta = sameAccess ? beforeAccess.getBlockMetadata(x, y, z) : -1;
            boolean afterOverride = renderer.hasOverrideBlockTexture();
            if (beforeBlock != block) beforeBlock = null;
            if (afterBlock != block) afterBlock = null;
            if (beforeBlock != null && afterBlock != null && beforeMeta == afterMeta
                    && !beforeOverride && !afterOverride) {
                remixGtnh$translucent.captureNeighborhood(beforeAccess, x & ~15, y & ~15, z & ~15);
            }
            remixGtnh$translucent.recordPass1Draw(x & 15, y & 15, z & 15,
                    beforeBlock, beforeMeta, beforeOverride,
                    afterBlock, afterMeta, afterOverride);
        }
    }

    @Inject(method = "finalizeSection", at = @At("RETURN"), require = 0)
    private void remixGtnh$attachTranslucentProvenance(CallbackInfoReturnable<ChunkBuildOutput> cir) {
        if (remixGtnh$observedPass1Draw && cir.getReturnValue() instanceof CeleritasTranslucentBuild build) {
            build.remixGtnh$setTranslucentProvenance(remixGtnh$translucent.build(buildTime));
        }
    }
}
