package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.world.Explosion;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Explosion.class)
public abstract class ExplosionMixin {
    @Shadow private World worldObj;
    @Shadow public double explosionX;
    @Shadow public double explosionY;
    @Shadow public double explosionZ;
    @Shadow public float explosionSize;

    @Inject(method = "doExplosionB", at = @At("HEAD"))
    private void rtxremix$recordFlash(boolean spawnParticles, CallbackInfo ci) {
        if (worldObj.isRemote) {
            RemixClient.recordExplosion(worldObj, explosionX, explosionY, explosionZ, explosionSize);
        }
    }
}
