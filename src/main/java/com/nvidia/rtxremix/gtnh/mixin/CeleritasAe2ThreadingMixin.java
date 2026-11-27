package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCapture;
import net.minecraft.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.celeritas.threading.ThreadedAngelicaChunkBuilderMeshingTask", remap = false)
public abstract class CeleritasAe2ThreadingMixin {
    @Inject(method = "canRenderOffThread", at = @At("HEAD"), cancellable = true, require = 0)
    private void remixGtnh$deferCableBus(Block block, CallbackInfoReturnable<Boolean> cir) {
        // WorldSlice retains live tile references. Mesh and inspect buses in Angelica's main-thread handoff.
        if (Ae2ModelCapture.isCableBus(block)) cir.setReturnValue(false);
    }
}
