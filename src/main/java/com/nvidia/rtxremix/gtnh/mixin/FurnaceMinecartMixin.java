package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.terrain.FurnaceMinecartPower;
import net.minecraft.entity.item.EntityMinecart;
import net.minecraft.entity.item.EntityMinecartFurnace;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(EntityMinecartFurnace.class)
public abstract class FurnaceMinecartMixin extends EntityMinecart implements FurnaceMinecartPower {
    @Unique private boolean rtxremix$updatingLocally;
    @Unique private boolean rtxremix$receivedPower;

    protected FurnaceMinecartMixin(World world) { super(world); }

    @Shadow protected abstract boolean isMinecartPowered();

    @WrapMethod(method = "onUpdate")
    private void rtxremix$trackReplicatedPower(Operation<Void> original) {
        // The vanilla client tick also writes the watcher from its unsynchronized fuel counter.
        rtxremix$updatingLocally = true;
        try {
            original.call();
        } finally {
            rtxremix$updatingLocally = false;
        }
    }

    @Override
    public void func_145781_i(int watcher) {
        super.func_145781_i(watcher);
        if (watcher == 16 && worldObj.isRemote && !rtxremix$updatingLocally) {
            rtxremix$receivedPower = isMinecartPowered();
        }
    }

    @Override
    public boolean rtxremix$isPowered() { return rtxremix$receivedPower; }
}
