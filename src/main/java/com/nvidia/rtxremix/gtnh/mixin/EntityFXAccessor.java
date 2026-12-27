package com.nvidia.rtxremix.gtnh.mixin;

import net.minecraft.client.particle.EntityFX;
import net.minecraft.util.IIcon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(EntityFX.class)
public interface EntityFXAccessor {
    @Accessor("particleTextureIndexX")
    int remixGtnh$textureIndexX();

    @Accessor("particleTextureIndexY")
    int remixGtnh$textureIndexY();

    @Accessor("particleIcon")
    IIcon remixGtnh$particleIcon();
}
