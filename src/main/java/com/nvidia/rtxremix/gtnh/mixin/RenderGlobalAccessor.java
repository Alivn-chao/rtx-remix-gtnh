package com.nvidia.rtxremix.gtnh.mixin;

import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.util.IIcon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(RenderGlobal.class)
public interface RenderGlobalAccessor {
    @Accessor("damagedBlocks")
    Map<?, ?> remixGtnh$damagedBlocks();

    @Accessor("destroyBlockIcons")
    IIcon[] remixGtnh$destroyBlockIcons();

    @Accessor("renderBlocksRg")
    RenderBlocks remixGtnh$renderBlocksRg();
}
