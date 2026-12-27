package com.nvidia.rtxremix.gtnh.mixin;

import net.minecraft.tileentity.TileEntityBeacon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TileEntityBeacon.class)
public interface TileEntityBeaconAccessor {
    @Accessor("field_146015_k")
    boolean remixGtnh$isComplete();
}
