package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.AutoPbrClassifier;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.FakeRendererScene;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class ItemAtlasPbrTest {
    private static final class Icon extends TextureAtlasSprite {
        Icon(String name, int x) {
            super(name);
            setIconWidth(4);
            setIconHeight(4);
            initSprite(8, 4, x, 0, false);
        }
    }

    @Test
    void generatedChannelsKeepToolAndHandleSeparateAndPreserveCutoutAndGlint() {
        var channels = new ArrayList<byte[]>();
        var fake = new FakeRendererScene(false, info -> {
            if (channels.isEmpty()) assertEquals(TexturePurpose.NORMAL_OTH, info.purpose);
            byte[] data = new byte[info.pixelData.remaining()];
            info.pixelData.duplicate().get(data);
            channels.add(data);
        });
        var rgba = ByteBuffer.allocateDirect(8 * 4 * 4);
        for (int i = 0; i < 32; i++) rgba.putInt(i * 4, (i % 4 == 0) ? 0x222222ff : 0xccccccff);
        try (var atlas = new AtlasMaterials(fake.scene.textures())) {
            atlas.loadItemSprites(List.of(new Icon("gregtech:materialicons/METALLIC/toolHeadWrench", 0),
                    new Icon("gregtech:iconsets/HANDLE_SWORD", 4)), 8, 4, new AtomicLong(1)::getAndIncrement,
                    rgba, true, null);
            assertEquals(3, channels.size());
            assertEquals(64, channels.get(0).length);
            assertEquals(255, channels.get(2)[0] & 255);
            assertEquals(0, channels.get(2)[4]);
            assertTrue((channels.get(1)[0] & 255) < (channels.get(1)[4] & 255));
            var material = atlas.describeItem(42, 99, new EntitySurface(16, false));
            assertEquals(99, material.albedoTexture);
            assertTrue(fake.liveTextures.contains(material.normalTexture));
            assertTrue(fake.liveTextures.contains(material.opaqueExt.roughnessTexture));
            assertTrue(fake.liveTextures.contains(material.opaqueExt.metallicTexture));
            assertEquals(16, material.opaqueExt.alphaReferenceValue);
            var glint = atlas.describeItem(43, 100, new EntitySurface(-1, true, EntitySurface.Mode.ENCHANT_GLINT));
            assertEquals(0, glint.normalTexture);
            assertEquals(0, glint.opaqueExt.metallicTexture);
            assertEquals(100, glint.emissiveTexture);
        }
        assertTrue(fake.liveTextures.isEmpty());
    }

    @Test
    void authoredSpecularWinsAndAutoNormalsOnlyFillMissingChannels() {
        var spec = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        spec.setRGB(0, 0, 0xffff0000);
        for (boolean auto : new boolean[] {true, false}) {
            var channels = new ArrayList<Integer>();
            var fake = new FakeRendererScene(false, info -> channels.add(info.pixelData.get(0) & 255));
            try (var atlas = new AtlasMaterials(fake.scene.textures())) {
                atlas.loadItemSprites(List.of(new Icon("minecraft:iron_sword", 0)), 8, 4,
                        new AtomicLong(1)::getAndIncrement, ByteBuffer.allocateDirect(128), auto,
                        (id, suffix) -> suffix.equals("_s") ? spec : null);
                assertEquals(auto, atlas.normal() != 0);
                assertEquals(auto ? 3 : 2, channels.size());
                assertEquals(0, channels.get(channels.size() - 2));
                assertEquals(0, channels.get(channels.size() - 1));
            }
        }
    }

    @Test
    void itemResourcesAndDisabledFallback() {
        assertEquals("textures/items/iron_sword_n.png", AtlasMaterials.sidecarPath("iron_sword", "_n", "items"));
        assertEquals("textures/items/tools/A_s.png", AtlasMaterials.sidecarPath("items/tools/A", "_s", "items"));
        assertTrue(AutoPbrClassifier.classifyItem("minecraft", "iron_pickaxe").metal());
        assertFalse(AutoPbrClassifier.classifyItem("minecraft", "diamond_sword").metal());
        var fake = new FakeRendererScene(false);
        try (var atlas = new AtlasMaterials(fake.scene.textures())) {
            atlas.loadItemSprites(List.of(new Icon("minecraft:iron_sword", 0)), 8, 4,
                    () -> 1L, ByteBuffer.allocateDirect(128), false, null);
            assertTrue(fake.liveTextures.isEmpty());
            assertEquals(0.70f, atlas.describeItem(1, 2, new EntitySurface(-1, false)).opaqueExt.roughnessConstant);
        }
    }
}
