package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockLightsTest {
    @Test
    void usesTheLampColorInNativeRadianceAndKeepsItsIdentityAcrossColorChanges() {
        var red = new BlockLights.Source(12, 65, 13, 15, BlockLights.Emitter.MULTIPART, 2, false,
                null, BlockLightColor.fromRgb555(31 << 10), 1);
        var blue = new BlockLights.Source(12, 65, 13, 15, BlockLights.Emitter.MULTIPART, 2, false,
                null, BlockLightColor.fromRgb555(31), 1);
        var sameCellDifferentPart = new BlockLights.Source(12, 65, 13, 15, BlockLights.Emitter.MULTIPART, 4, false,
                null, blue.color(), 2);
        assertEquals(red.key(), blue.key());
        assertNotEquals(red, blue);
        assertNotEquals(blue.key(), sameCellDifferentPart.key());
        var nativeLight = BlockLights.describe(blue, 12, 13);
        assertEquals(0f, nativeLight.radiance.x);
        assertEquals(0f, nativeLight.radiance.y);
        assertEquals(375f, nativeLight.radiance.z);
        assertEquals(0.3f, nativeLight.sphereExt.position.z);
    }

    @Test
    void usesTheAttestedLampColorsAndDistinguishesOffFromAnUnavailableProvider() {
        var lamp = new ProgrammableLamp();
        assertTrue(ModLampColors.read(ModLampColors.Kind.COMPUTRONICS, lamp, 0).isEmpty());
        lamp.color = 31 << 5;
        var green = ModLampColors.read(ModLampColors.Kind.COMPUTRONICS, lamp, 0).get(0);
        assertEquals(new BlockLightColor(0f, 1f, 0f), green.color());
        assertEquals(15, green.level());
        lamp.invalidate();
        assertNull(ModLampColors.read(ModLampColors.Kind.COMPUTRONICS, lamp, 0));
        assertTrue(ModLampColors.projectRed(14).red() > ModLampColors.projectRed(14).blue());
        assertTrue(ModLampColors.projectRed(11).blue() > ModLampColors.projectRed(11).red());
        assertTrue(ModLampColors.projectRed(15).red() < ModLampColors.projectRed(0).red());
        var thaumicBlue = ModLampColors.read(ModLampColors.Kind.THAUMIC_HORIZONS, null, 4).get(0);
        assertTrue(thaumicBlue.color().blue() > thaumicBlue.color().red());
    }

    @Test
    void selectsOnlyTheRequestedDecorativeBlocksAndUsesTheirDifferentLightLevels() {
        assertEquals(ModLampColors.Kind.GREEN_SCREEN, ModLampColors.decorativeKind("ExtraUtilities:greenscreen"));
        assertEquals(ModLampColors.Kind.COLORED_REDSTONE, ModLampColors.decorativeKind("extrautilities:color_redstoneLight"));
        assertEquals(ModLampColors.Kind.ANTI_BLOCK, ModLampColors.decorativeKind("chisel:antiBlock"));
        assertEquals(ModLampColors.Kind.OTHER, ModLampColors.decorativeKind("ExtraUtilities:color_wood"));

        var screen = ModLampColors.tintedBlock(5, 0xff0000);
        assertEquals(5, screen.level());
        assertEquals(BlockLightColor.fromSrgb(0xff0000), screen.color());
        var orangeLamp = ModLampColors.tintedBlock(15, 0xff7f00);
        assertEquals(15, orangeLamp.level());
        assertEquals(BlockLightColor.fromSrgb(0xff7f00), orangeLamp.color());
        assertNull(ModLampColors.tintedBlock(0, 0xff0000));
        assertNull(ModLampColors.tintedBlock(15, 0x000000));

        assertNull(ModLampColors.antiBlock(0, BlockLightColor.NEUTRAL));
        for (int meta = 1; meta < 16; meta++) assertEquals(4, ModLampColors.antiBlock(meta, null).level());
        var red = ModLampColors.antiBlock(1, null).color();
        assertTrue(red.red() > red.green() && red.red() > red.blue());
        var replacement = BlockLightColor.fromSrgb(0x6677ff);
        assertEquals(replacement, ModLampColors.antiBlock(1, replacement).color());
    }

    @Test
    void placesACeilingLightOutsideTheBlockAndKeepsItsIdentityAcrossFaceChanges() {
        var color = BlockLightColor.fromSrgb(0x0000ff);
        var down = new BlockLights.Source(0, 5, 0, 4, BlockLights.Emitter.DECORATIVE, ForgeDirection.DOWN.ordinal(),
                true, null, color, 0);
        var east = new BlockLights.Source(0, 5, 0, 4, BlockLights.Emitter.DECORATIVE, ForgeDirection.EAST.ordinal(),
                true, null, color, 0);
        assertEquals(down.key(), east.key());
        var ceiling = BlockLights.describe(down, 0, 0);
        assertEquals(4.94f, ceiling.sphereExt.position.y, 0.0001f);
        assertEquals(100f, ceiling.radiance.z);
        assertEquals(1.06f, BlockLights.describe(east, 0, 0).sphereExt.position.x, 0.0001f);
    }

    @Test
    void samplesTheBrightLampFaceWithoutTintingItWithTheDarkFrameOrTransparentPixels() {
        var pixels = ByteBuffer.allocate(4 * 5);
        pixels.putInt(0x292929ff).putInt(0x2060ffff).putInt(0x2560ffff).putInt(0xffff0000).putInt(0xff0000ff);
        var sample = BlockLightColor.sample(pixels, 5, 1, 0, 0, 4, 1);
        assertEquals(1f, sample.color().blue());
        assertTrue(sample.color().green() < 0.15f);
        assertTrue(sample.color().red() < sample.color().green());
        assertNull(BlockLightColor.sample(pixels, 5, 1, 3, 0, 1, 1));
        assertEquals(BlockLightColor.fromSrgb(0x11ff33), BlockLightColor.fromSrgb(0xffffff).tinted(0x11ff33));
    }

    public static final class ProgrammableLamp extends TileEntity {
        private int color;

        public int getLampColor() { return color; }
    }

    @Test
    void emitterIdentityIsIndependentOfLightLevelAndTorchOrientation() {
        var wallTorch = new BlockLights.Source(16, 65, 0, 14, BlockLights.Emitter.TORCH, 1, false);
        var floorTorch = new BlockLights.Source(16, 65, 0, 11, BlockLights.Emitter.TORCH, 5, false);
        var lava = new BlockLights.Source(16, 65, 0, 15, BlockLights.Emitter.LAVA, 0, false);
        assertEquals(wallTorch.key(), floorTorch.key());
        assertNotEquals(wallTorch.key(), lava.key());
    }

    @Test
    void reservesNearbyLightsWithoutCrowdingOutTheDistantScene() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        for (int i = 0; i < 80; i++) candidates.add(light(i % 16, 64, i / 16, i));
        for (int column = 0; column < 50; column++) {
            for (int i = 0; i < 10; i++) candidates.add(light(96 + column * 32 + i, 64, 0, 900 + column * 100 + i));
        }
        var selected = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(candidates, selected);

        assertEquals(256, selected.size());
        for (int i = 0; i < 64; i++) assertTrue(selected.contains(candidates.get(i).source()));
        for (int column = 0; column < 50; column++) {
            assertTrue(selected.contains(light(96 + column * 32, 64, 0, 0).source()));
            assertFalse(selected.contains(light(105 + column * 32, 64, 0, 0).source()));
        }
    }

    @Test
    void clearsUnloadedLightsEvenWhenNoLocalLightsRemain() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        var distant = light(-96, 64, 0, 9_216);
        var selected = new HashSet<BlockLights.Source>();
        candidates.add(distant);
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.contains(distant.source()));

        candidates.clear();
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.isEmpty());
    }

    private static BlockLights.Candidate light(int x, int y, int z, double distanceSquared) {
        return new BlockLights.Candidate(new BlockLights.Source(x, y, z, 14, BlockLights.Emitter.TORCH, 5, false),
                distanceSquared);
    }
}
