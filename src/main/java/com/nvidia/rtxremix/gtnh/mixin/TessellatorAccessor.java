package com.nvidia.rtxremix.gtnh.mixin;

import net.minecraft.client.renderer.Tessellator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Tessellator.class)
public interface TessellatorAccessor {
    @Accessor("rawBuffer") int[] remixGtnh$vertices();
    @Accessor("rawBufferIndex") int remixGtnh$usedInts();
    @Accessor("drawMode") int remixGtnh$primitive();
    @Accessor("hasColor") boolean remixGtnh$hasColor();
    @Accessor("hasTexture") boolean remixGtnh$hasTexture();
    @Accessor("hasNormals") boolean remixGtnh$hasNormals();
    @Accessor("isDrawing") boolean remixGtnh$isDrawing();
    @Accessor("isDrawing") void remixGtnh$setDrawing(boolean drawing);
    @Invoker("reset") void remixGtnh$resetDraw();
}
