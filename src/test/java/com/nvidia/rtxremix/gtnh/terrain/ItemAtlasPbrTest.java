package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.AutoPbrClassifier;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.FakeRendererScene;
import com.nvidia.rtxremix.gtnh.mixin.TextureAtlasSpriteAccessor;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.data.AnimationMetadataSection;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class ItemAtlasPbrTest {
    @Test
    void eachAtlasEncoderUsingNativeMemoryCarriesItsOwnLwjgl3ifyExemption() throws Exception {
        // The host transformer reads the class file before loading it. The annotation type itself
        // is supplied by LWJGL3ify at launch and need not be on the unit-test runtime classpath.
        var classes = new ArrayList<Class<?>>();
        classes.add(AtlasMaterials.class);
        classes.add(AtlasAnimations.class);
        int checked = 0;
        for (int i = 0; i < classes.size(); i++) {
            var type = classes.get(i);
            classes.addAll(List.of(type.getDeclaredClasses()));
            String path = "/" + type.getName().replace('.', '/') + ".class";
            try (var bytes = type.getResourceAsStream(path)) {
                assertNotNull(bytes, path);
                String raw = new String(bytes.readAllBytes(), StandardCharsets.ISO_8859_1);
                if (!raw.contains("org/lwjgl/system/")) continue;
                checked++;
                assertTrue(raw.contains("Lme/eigenraven/lwjgl3ify/api/Lwjgl3Aware;"), path);
            }
        }
        assertTrue(checked > 0);
    }

    private static class Icon extends TextureAtlasSprite {
        Icon(String name, int x) {
            super(name);
            setIconWidth(4);
            setIconHeight(4);
            initSprite(8, 4, x, 0, false);
        }
    }

    private static final class Tool extends Icon implements TextureAtlasSpriteAccessor {
        int frame;
        Tool() { super("minecraft:iron_sword", 4); }
        @Override public int getFrameCount() { return 2; }
        @Override public int remixGtnh$frameCounter() { return frame; }
        @Override public int remixGtnh$tickCounter() { return 0; }
        @Override public AnimationMetadataSection remixGtnh$animationMetadata() { return null; }
    }

    @Test
    void animatedToolPatchesColorAndGeneratedChannelsTogetherAndDropsOldAtlas() throws InterruptedException {
        var tool = new Tool();
        var sprites = List.<TextureAtlasSprite>of(tool, new Icon("minecraft:stick", 0));
        var fake = new FakeRendererScene(false);
        var frame = new int[16];
        java.util.Arrays.fill(frame, 0x80123456);
        try (var atlas = new AtlasMaterials(fake.scene.textures())) {
            atlas.loadItemSprites(sprites, 8, 4, new AtomicLong(1)::getAndIncrement,
                    ByteBuffer.allocateDirect(128), true, null);
            var batches = new ArrayList<Long>();
            var anim = new AtlasAnimations(info -> {
                for (var entry : info.entries) {
                    batches.add(entry.handle);
                    assertEquals(1, entry.patches.length);
                    var patch = entry.patches[0];
                    assertEquals(4, patch.dstX);
                    assertEquals(4, patch.width);
                    if (entry.handle == 99) {
                        assertEquals(TextureFormat.RGBA8_UNORM, patch.format);
                        assertEquals(0x12, patch.pixelData.get(0) & 255);
                        assertEquals(0x80, patch.pixelData.get(3) & 255);
                    }
                    if (entry.handle == atlas.metallic()) assertEquals(255, patch.pixelData.get(0) & 255);
                }
            }, ByteBuffer::allocate, b -> {});
            anim.bindItems(7, 99, 8, 4, TextureFormat.RGBA8_UNORM, atlas, sprites);
            anim.recordChecked(frame, 4, 4, 0, 0); // static neighbor
            anim.recordChecked(frame, 2, 2, 4, 0); // foreign rectangle
            var worker = new Thread(() -> anim.recordChecked(frame, 4, 4, 4, 0));
            worker.start();
            worker.join();
            anim.flush();
            assertTrue(batches.isEmpty());
            anim.recordChecked(frame, 4, 4, 4, 0);
            frame[0] = 0;
            anim.flush();
            assertEquals(List.of(99L, atlas.normal(), atlas.roughness(), atlas.metallic()), batches);
            anim.recordChecked(frame, 4, 4, 4, 0);
            anim.invalidate();
            anim.flush();
            assertEquals(4, batches.size());
        }
        assertTrue(fake.liveTextures.isEmpty());
        assertEquals(0, fake.scene.blockAtlasTextures().slotCount());
        assertEquals(0, fake.scene.blockAtlasTextures().createdCount());
        assertEquals(0, fake.scene.blockAtlasTextures().overwrittenCount());
    }

    @Test
    void identicalAlbedoCanAdvanceAuthoredSpecularWithoutResamplingAtFlush() {
        var tool = new Tool();
        tool.frame = 1;
        var spec = new BufferedImage(4, 8, BufferedImage.TYPE_INT_ARGB);
        spec.setRGB(0, 0, 0xff000000);
        spec.setRGB(0, 4, 0xffffff00);
        var initial = new ArrayList<Integer>();
        var fake = new FakeRendererScene(false, info -> initial.add(info.pixelData.get(4) & 255));
        try (var atlas = new AtlasMaterials(fake.scene.textures())) {
            atlas.loadItemSprites(List.of(tool), 8, 4, new AtomicLong(1)::getAndIncrement,
                    ByteBuffer.allocateDirect(128), true, (id, suffix) -> suffix.equals("_s") ? spec : null);
            assertEquals(0, initial.get(1));
            assertEquals(255, initial.get(2));
            var metals = new ArrayList<Integer>();
            var anim = new AtlasAnimations(info -> {
                assertEquals(4, info.entries.length);
                assertEquals(atlas.normal(), info.entries[1].handle);
                assertEquals(atlas.metallic(), info.entries[3].handle);
                metals.add(info.entries[3].patches[0].pixelData.get(0) & 255);
            }, ByteBuffer::allocate, b -> {});
            anim.bindItems(1, 100, 8, 4, TextureFormat.RGBA8_SRGB, atlas, List.of(tool));
            var frame = new int[16];
            tool.frame = 0;
            anim.recordChecked(frame, 4, 4, 4, 0);
            tool.frame = 1; // Angelica dry tick without a color upload
            anim.flush();
            anim.recordChecked(frame, 4, 4, 4, 0);
            anim.flush();
            anim.recordChecked(frame, 4, 4, 4, 0);
            anim.flush();
            assertEquals(List.of(0, 255), metals);
            assertEquals(1, anim.skippedDuplicateUpdates());
            anim.invalidate();
        }
    }

    @Test
    void animatedColorSurvivesBothPbrSourcesBeingDisabled() {
        var colors = new ArrayList<Long>();
        var anim = new AtlasAnimations(info -> {
            assertEquals(1, info.entries.length);
            colors.add(info.entries[0].handle);
        }, ByteBuffer::allocate, b -> {});
        anim.bindItems(7, 88, 8, 4, TextureFormat.RGBA8_SRGB, null, List.of(new Tool()));
        anim.recordChecked(new int[16], 4, 4, 4, 0);
        anim.flush();
        assertEquals(List.of(88L), colors);
        anim.invalidate();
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
    void rectangularStandaloneToolUsesAllPixelsAndKeepsAlpha() {
        var model = AtlasMaterials.handSpriteId(new ResourceLocation("gregtech:textures/models/ToolHeadWrench.png"));
        assertEquals(new ResourceLocation("gregtech:models/ToolHeadWrench"), model);
        var rgba = ByteBuffer.allocateDirect(128);
        for (int i = 0; i < 32; i++) rgba.putInt(i * 4, i == 3 ? 0x10305000 : 0x203040ff);
        var channels = new ArrayList<byte[]>();
        var fake = new FakeRendererScene(false, info -> {
            var data = new byte[info.pixelData.remaining()];
            info.pixelData.duplicate().get(data);
            channels.add(data);
        });
        try (var maps = AtlasMaterials.buildHand(fake.scene.textures(), model, false, 8, 4,
                new AtomicLong(1)::getAndIncrement, rgba, true, null, null)) {
            assertEquals(3, channels.size());
            assertEquals(64, channels.get(0).length);
            assertEquals(32, channels.get(1).length);
            assertEquals(255, channels.get(2)[31] & 255);
            assertEquals(0x10305000, rgba.getInt(12));
            var desc = maps.describeItem(1, 18, new EntitySurface(32, false));
            assertEquals(18, desc.albedoTexture);
            assertEquals(32, desc.opaqueExt.alphaReferenceValue);
            assertTrue(fake.liveTextures.contains(desc.normalTexture));
        }
        assertTrue(fake.liveTextures.isEmpty());
        assertEquals(0, fake.scene.blockAtlasTextures().slotCount());
        assertEquals(0, fake.scene.blockAtlasTextures().createdCount());
    }

    @Test
    void skinIgnoresMetalInUsernameAndHonorsAuthoredChannels() {
        var name = new ResourceLocation("skins/iron_wrench");
        assertEquals(name, AtlasMaterials.handSpriteId(name));
        assertNull(AtlasMaterials.handSpriteId(new ResourceLocation("dynamic/map_1")));
        var rgba = ByteBuffer.allocateDirect(128);
        for (int i = 0; i < 32; i++) rgba.putInt(i * 4, 0x987654ff);
        var channels = new ArrayList<Integer>();
        var fake = new FakeRendererScene(false, info -> channels.add(info.pixelData.get(0) & 255));
        var hash = new AtomicLong(1);
        try (var skin = AtlasMaterials.buildHand(fake.scene.textures(), name, true, 8, 4,
                hash::getAndIncrement, rgba, true, null, null)) {
            assertNotNull(skin);
            assertEquals(0, channels.get(2));
        }
        channels.clear();
        var spec = new BufferedImage(8, 4, BufferedImage.TYPE_INT_ARGB);
        spec.setRGB(0, 0, 0xffffff00);
        try (var skin = AtlasMaterials.buildHand(fake.scene.textures(), name, true, 8, 4,
                hash::getAndIncrement, rgba, false, null, spec)) {
            assertEquals(0, skin.normal());
            assertEquals(List.of(0, 255), channels);
        }
        assertNull(AtlasMaterials.buildHand(fake.scene.textures(), name, true, 8, 4,
                hash::getAndIncrement, rgba, false, null, null));
        assertTrue(fake.liveTextures.isEmpty());
    }

    @Test
    void sharedPlayerAlbedoOutlivesSeparateViewModelChannels() {
        var fake = new FakeRendererScene(false);
        var store = fake.scene.textures();
        var materials = fake.scene.entityMaterials();
        long albedo = store.createFromFile("skin");
        var state = new EntitySurface(26, false);
        try (var shadow = materials.create(state.material(30, albedo))) {
            try (var skin = AtlasMaterials.buildHand(store, new ResourceLocation("skins/user"), true, 8, 4,
                    new AtomicLong(1)::getAndIncrement, ByteBuffer.allocateDirect(128), true, null, null);
                    var arm = materials.create(skin.describeItem(31, albedo, state))) {
                assertNotEquals(materials.handleOf(shadow), materials.handleOf(arm));
                assertThrows(IllegalStateException.class, () -> store.destroy(skin.normal()));
                assertThrows(IllegalStateException.class, () -> store.destroy(albedo));
            }
            assertEquals(java.util.Set.of(albedo), fake.liveTextures);
            assertThrows(IllegalStateException.class, () -> store.destroy(albedo));
        }
        store.destroy(albedo);
        assertTrue(fake.liveTextures.isEmpty());
    }

    @Test
    void failedHandMaterialUploadCannotLeakEarlierChannels() {
        var fake = new FakeRendererScene(false, info -> {
            if (info.purpose == TexturePurpose.DATA) throw new IllegalStateException("mock channel failure");
        });
        assertThrows(IllegalStateException.class, () -> AtlasMaterials.buildHand(fake.scene.textures(),
                new ResourceLocation("models/iron_pickaxe"), false, 8, 4, new AtomicLong(1)::getAndIncrement,
                ByteBuffer.allocateDirect(128), true, null, null));
        assertTrue(fake.liveTextures.isEmpty());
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

    @Test
    void paddedAnimatedItemUploadUpdatesAlbedoAndGeneratedPbrChannelsAtInnerCoords() {
        var tool = new TextureAtlasSprite("minecraft:iron_sword") {
            {
                setIconWidth(4);
                setIconHeight(4);
                initSprite(32, 32, 16, 16, false);
            }
            @Override public int getFrameCount() { return 2; }
        };
        var fake = new FakeRendererScene(false);
        var inner = new int[16];
        java.util.Arrays.fill(inner, 0xFF336699);
        int[] padded = VendingPanelTest.padClamped(inner, 4, 4, 4);
        try (var atlas = new AtlasMaterials(fake.scene.textures())) {
            atlas.loadItemSprites(List.of(tool), 32, 32, new AtomicLong(1)::getAndIncrement,
                    ByteBuffer.allocateDirect(32 * 32 * 4), true, null);
            var handles = new ArrayList<Long>();
            var anim = new AtlasAnimations(info -> {
                for (var entry : info.entries) {
                    handles.add(entry.handle);
                    var patch = entry.patches[0];
                    if (entry.handle == 99L) {
                        assertEquals(12, patch.dstX);
                        assertEquals(12, patch.dstY);
                        assertEquals(12, patch.width);
                        assertEquals(12, patch.height);
                    } else {
                        assertEquals(16, patch.dstX);
                        assertEquals(16, patch.dstY);
                        assertEquals(4, patch.width);
                        assertEquals(4, patch.height);
                    }
                }
            }, ByteBuffer::allocate, b -> {});
            anim.bindItems(7, 99L, 32, 32, TextureFormat.RGBA8_UNORM, atlas, List.of(tool));
            anim.recordChecked(padded, 12, 12, 12, 12);
            anim.flush();
            assertEquals(List.of(99L, atlas.normal(), atlas.roughness(), atlas.metallic()), handles);
            anim.invalidate();
        }
        assertTrue(fake.liveTextures.isEmpty());
    }
}
