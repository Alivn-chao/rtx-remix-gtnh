package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HandTextureSourceTest {
    @Test
    void recognizesHeldModelsWithoutClassifyingMapsEffectsOrPlayerNames() {
        for (String path : new String[] {"items/wrench", "tools/hammer", "models/item/gt.tool", "model/pickaxe"}) {
            assertTrue(HandTextureSource.modelPath(new ResourceLocation("gregtech:textures/" + path + ".png")));
        }
        for (String path : new String[] {"textures/misc/enchanted_item_glint.png", "textures/map/map_background.png",
                "dynamic/map_5", "skins/steel_", "textures/gui/widgets.png", "textures/entity/steve.png",
                "textures/atlas/items.png", "textures/items/item.png.mcmeta"}) {
            assertFalse(HandTextureSource.modelPath(new ResourceLocation(path)));
        }
    }
}
