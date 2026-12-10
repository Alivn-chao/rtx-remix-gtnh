package com.nvidia.rtxremix.gtnh.mixin;

import net.minecraft.entity.effect.EntityLightningBolt;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(EntityLightningBolt.class)
public interface LightningBoltAccessor {
    @Accessor("lightningState")
    int rtxremix$getLightningState();
}
