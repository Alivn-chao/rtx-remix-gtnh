package com.nvidia.rtxremix.gtnh;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.event.FMLInitializationEvent;

@Mod(modid = "rtxremixgtnh", name = "RTX Remix for GTNH", version = RemixGtnhMod.VERSION,
        acceptedMinecraftVersions = "[1.7.10]", acceptableRemoteVersions = "*")
public final class RemixGtnhMod {
    public static final String VERSION = "0.1.0-alpha.1";
    @Mod.EventHandler
    public void initialize(FMLInitializationEvent event) {
        if (event.getSide().isClient() && Loader.isModLoaded("lwjgl3ify")) {
            RemixClient.register();
        }
    }
}
