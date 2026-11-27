package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizon.gtnhlib.client.renderer.TessellatorManager;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCapture;
import com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCapture.CaptureDisposition;
import com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCapture.SectionSnapshot;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasAe2Build;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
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
public abstract class CeleritasAe2MeshingMixin {
    @Shadow @Final protected int buildTime;

    @Unique private final Ae2ModelCapture.SectionSnapshotBuilder remixGtnh$ae2 = SectionSnapshot.builder();
    @Unique private boolean remixGtnh$observedBlockDraw;

    @WrapMethod(method = "drawBlock", require = 0)
    private void remixGtnh$recordCableBus(Block block, int x, int y, int z, int pass, Tessellator tessellator,
            RenderBlocks renderer, Operation<Void> draw) {
        remixGtnh$observedBlockDraw = true;
        if (pass != 0 || !Ae2ModelCapture.isCableBus(block)) {
            draw.call(block, x, y, z, pass, tessellator, renderer);
            return;
        }
        var before = remixGtnh$inspectCableBus(renderer, x, y, z);
        draw.call(block, x, y, z, pass, tessellator, renderer);
        var after = remixGtnh$inspectCableBus(renderer, x, y, z);
        remixGtnh$ae2.recordBlock(x & 15, y & 15, z & 15, before, after);
    }

    @Unique
    private static CaptureDisposition remixGtnh$inspectCableBus(RenderBlocks renderer, int x, int y, int z) {
        if (!TessellatorManager.isOnMainThread() || renderer.hasOverrideBlockTexture()) return CaptureDisposition.HOST_FALLBACK;
        var world = Minecraft.getMinecraft().theWorld;
        if (world == null) return CaptureDisposition.HOST_FALLBACK;
        // WorldSlice can retain a tile that AE2 replaced when changing the bus to or from a TESR.
        return Ae2ModelCapture.inspectCeleritasCableBus(renderer.blockAccess.getTileEntity(x, y, z), world.getTileEntity(x, y, z));
    }

    @Inject(method = "finalizeSection", at = @At("RETURN"), require = 0)
    private void remixGtnh$attachAe2Snapshot(CallbackInfoReturnable<ChunkBuildOutput> cir) {
        if (remixGtnh$observedBlockDraw && cir.getReturnValue() instanceof CeleritasAe2Build build) {
            build.remixGtnh$setAe2Snapshot(remixGtnh$ae2.build(buildTime));
        }
    }
}
