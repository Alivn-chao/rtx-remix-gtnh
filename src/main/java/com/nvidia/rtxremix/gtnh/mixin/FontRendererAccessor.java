package com.nvidia.rtxremix.gtnh.mixin;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(FontRenderer.class)
public interface FontRendererAccessor {
    @Accessor("charWidth")
    int[] remixGtnh$charWidth();

    @Accessor("glyphWidth")
    byte[] remixGtnh$glyphWidth();

    @Accessor("colorCode")
    int[] remixGtnh$colorCode();

    @Accessor("locationFontTexture")
    ResourceLocation remixGtnh$locationFontTexture();

    @Accessor("unicodeFlag")
    boolean remixGtnh$unicodeFlag();

    @Invoker("getUnicodePageLocation")
    ResourceLocation remixGtnh$getUnicodePageLocation(int page);
}
