package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.client.LegacyMaterialsPack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IResourcePack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.io.File;
import java.util.List;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Shadow private List<IResourcePack> defaultResourcePacks;

    @Inject(method = "addDefaultResourcePack", at = @At("RETURN"))
    private void remixGtnh$addMaterialPack(CallbackInfo ci) {
        var game = (Minecraft) (Object) this;
        var archive = new File(game.mcDataDir, "rtx-materials.zip");
        if (archive.isFile()) defaultResourcePacks.add(new LegacyMaterialsPack(archive));
    }

    @Inject(method = "shutdownMinecraftApplet", at = @At("HEAD"), require = 0)
    private void remixGtnh$closeBeforeDisplay(CallbackInfo ci) {
        RemixClient.shutdown();
    }

    @Inject(method = "runGameLoop", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;func_147120_f()V"), require = 0)
    private void remixGtnh$presentFrame(CallbackInfo ci) {
        RemixClient.presentFrame((Minecraft) (Object) this);
    }
}
