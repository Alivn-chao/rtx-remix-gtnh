package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoTranslucentEXT;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.core.RemixMaterialStore;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixTextureStore;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCleanup;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryStack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;

@Lwjgl3Aware
final class WaterMaterial implements AutoCloseable {
    static final float NORMAL_TILE_SIZE = 9.0f;
    private static final long HASH_BASE = 1L << 58;
    private final RemixTextureStore textures;
    private final RemixMaterialStore materialStore;
    private long white;
    private long normal;
    private final EnumMap<TerrainScene.Layer, Material> materials = new EnumMap<>(TerrainScene.Layer.class);

    WaterMaterial(RendererScene scene) {
        textures = scene.textures();
        materialStore = scene.materials();
    }

    Material get(Path gameDirectory, TerrainScene.Layer layer) {
        if (white == 0) {
            try (var stack = MemoryStack.stackPush()) {
                normal = createNormals(gameDirectory);
                white = textures.createFromMemory(TextureFromMemoryInfo.builder().hash(HASH_BASE)
                        .size(1, 1).pixelData(stack.bytes((byte) -1, (byte) -1, (byte) -1, (byte) -1)).build());
            }
            LogManager.getLogger("RTXRemixGTNH").info("RTX Remix initialized its refractive water material.");
        }
        return materials.computeIfAbsent(layer, this::create);
    }

    private Material create(TerrainScene.Layer layer) {
        var optics = MaterialInfoTranslucentEXT.builder().refractiveIndex(1.33f);
        switch (layer) {
            case WATER -> optics.transmittanceColor(0.71f, 0.86f, 0.94f).transmittanceMeasurementDistance(3.5f);
            case WATER_COLD -> optics.transmittanceColor(0.65f, 0.81f, 0.94f).transmittanceMeasurementDistance(3.2f);
            case WATER_SWAMP -> optics.transmittanceColor(0.76f, 0.80f, 0.70f).transmittanceMeasurementDistance(2.1f);
            default -> throw new IllegalArgumentException("Not a water layer: " + layer);
        }
        var description = MaterialInfo.builder().hash(HASH_BASE + 16 + layer.ordinal())
                .albedoTexture(white).normalTexture(normal).filterMode(1).translucentExt(optics.build());
        if (normal != 0) {
            description.spriteSheetRow(WaterWaveNormals.ROWS).spriteSheetCol(WaterWaveNormals.COLUMNS).spriteSheetFps(20);
        }
        Material material = materialStore.create(description.build());
        LogManager.getLogger("RTXRemixGTNH").info("RTX Remix water profile ready: {}", layer);
        return material;
    }

    private long createNormals(Path gameDirectory) {
        var logger = LogManager.getLogger("RTXRemixGTNH");
        try {
            long generated = WaterWaveNormals.upload(textures, HASH_BASE + 2);
            logger.info("RTX Remix uploaded the procedural water waves.");
            return generated;
        } catch (RuntimeException error) {
            logger.warn("Unable to upload procedural water waves. Trying the staged normal map.", error);
        }
        var waterNormals = gameDirectory.resolve("textures/water_normals_flipbook.dds").toAbsolutePath();
        if (Files.isRegularFile(waterNormals)) {
            try {
                return textures.createFromFile(waterNormals.toString());
            } catch (RuntimeException error) {
                logger.warn("Using flat water normals", error);
            }
        }
        return 0;
    }

    @Override
    public void close() {
        SceneCleanup.runAll(materials.values().stream().map(material -> (Runnable) material::close)
                .toArray(Runnable[]::new));
        materials.clear();
        SceneCleanup.runAll(
                () -> { if (normal != 0) { textures.destroy(normal); normal = 0; } },
                () -> { if (white != 0) { textures.destroy(white); white = 0; } });
    }
}
