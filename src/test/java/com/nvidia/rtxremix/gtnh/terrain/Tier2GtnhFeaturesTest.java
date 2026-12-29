package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class Tier2GtnhFeaturesTest {

    @AfterEach
    void resetBlockLights() {
        BlockLightIntensityControls.resetDefaults();
    }

    @Test
    void labPbrSidecarFilterStripsSidecarsAndKeepsAliasesAndOrphans() {
        var sprites = new LinkedHashMap<String, Object>();
        sprites.put("minecraft:stone", new Object());
        sprites.put("minecraft:stone_n", new Object());
        sprites.put("minecraft:stone_s", new Object());
        sprites.put("minecraft:stone_sss", new Object());
        sprites.put("mod:panel", new Object());
        sprites.put("mod:panel_n", new Object()); // color alias without backing _n file
        sprites.put("mod:orphan_s", new Object()); // no base "mod:orphan" in atlas

        Set<String> backedFiles = Set.of("minecraft:stone_n", "minecraft:stone_s", "minecraft:stone_sss", "mod:orphan_s");
        int removed = LabPBRSidecarFilter.filterRegisteredSprites(sprites, backedFiles::contains);

        assertEquals(3, removed);
        assertTrue(sprites.containsKey("minecraft:stone"));
        assertFalse(sprites.containsKey("minecraft:stone_n"));
        assertFalse(sprites.containsKey("minecraft:stone_s"));
        assertFalse(sprites.containsKey("minecraft:stone_sss"));
        assertTrue(sprites.containsKey("mod:panel_n"), "Color alias without backing sidecar file must stay");
        assertTrue(sprites.containsKey("mod:orphan_s"), "Suffixed texture without base sprite must stay");
    }

    @Test
    void blockLightIntensityControlsClampPersistAndScaleRadiance(@TempDir Path tempDir) throws Exception {
        BlockLightIntensityControls.load(tempDir);
        long gen0 = BlockLightIntensityControls.generation();

        var torch = new BlockLights.Source(4, 65, -2, 14, BlockLights.Emitter.TORCH, 0, false);
        var baseline = BlockLights.describe(torch, 0, 0);

        BlockLightIntensityControls.set(BlockLightIntensityControls.Category.TORCH, 2.5f);
        assertTrue(BlockLightIntensityControls.generation() > gen0);
        var boosted = BlockLights.describe(torch, 0, 0);
        assertEquals(baseline.radiance.x * 2.5f, boosted.radiance.x, 1e-2f);
        assertEquals(baseline.radiance.y * 2.5f, boosted.radiance.y, 1e-2f);

        BlockLightIntensityControls.set(BlockLightIntensityControls.Category.LAVA, 99.0f);
        assertEquals(BlockLightIntensityControls.MAX_MULTIPLIER,
                BlockLightIntensityControls.get(BlockLightIntensityControls.Category.LAVA), 1e-6f);
        BlockLightIntensityControls.set(BlockLightIntensityControls.Category.FURNACE, -5.0f);
        assertEquals(0.0f, BlockLightIntensityControls.get(BlockLightIntensityControls.Category.FURNACE), 1e-6f);

        BlockLightIntensityControls.save(BlockLightIntensityControls.snapshot());
        BlockLightIntensityControls.resetDefaults();
        assertEquals(1.0f, BlockLightIntensityControls.get(BlockLightIntensityControls.Category.TORCH), 1e-6f);

        BlockLightIntensityControls.load(tempDir);
        assertEquals(2.5f, BlockLightIntensityControls.get(BlockLightIntensityControls.Category.TORCH), 1e-4f);
        assertEquals(5.0f, BlockLightIntensityControls.get(BlockLightIntensityControls.Category.LAVA), 1e-4f);
        assertEquals(0.0f, BlockLightIntensityControls.get(BlockLightIntensityControls.Category.FURNACE), 1e-4f);
    }

    @Test
    void stillWaterLayerUsesOpenWaterOpticsWithoutTranslucentPassGroup() {
        assertTrue(TerrainScene.Layer.WATER_STILL.isStillWater());
        assertFalse(TerrainScene.Layer.WATER_STILL.isWater());
        assertFalse(TerrainScene.Layer.WATER_STILL.isTranslucent());

        var open = WaterMaterial.surface(TerrainScene.Layer.WATER);
        var still = WaterMaterial.surface(TerrainScene.Layer.WATER_STILL);
        assertEquals(open, still);
    }

    @Test
    void everyBlockLightEmitterMapsToIntensityCategory() {
        for (var emitter : BlockLights.Emitter.values()) {
            assertNotNull(BlockLightIntensityControls.categoryFor(emitter));
        }
        assertEquals(BlockLightIntensityControls.Category.TORCH,
                BlockLightIntensityControls.categoryFor(BlockLights.Emitter.TORCH));
        assertEquals(BlockLightIntensityControls.Category.FURNACE,
                BlockLightIntensityControls.categoryFor(BlockLights.Emitter.FURNACE_FACE));
        assertEquals(BlockLightIntensityControls.Category.LAVA,
                BlockLightIntensityControls.categoryFor(BlockLights.Emitter.LAVA_FACE));
        assertEquals(BlockLightIntensityControls.Category.GLOWSTONE,
                BlockLightIntensityControls.categoryFor(BlockLights.Emitter.GLOWSTONE_FACE));
        assertEquals(BlockLightIntensityControls.Category.MICROBLOCK,
                BlockLightIntensityControls.categoryFor(BlockLights.Emitter.MICROBLOCK_FACE));
    }
}
