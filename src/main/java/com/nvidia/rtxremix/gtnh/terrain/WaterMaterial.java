package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoTranslucentEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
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
    private final RemixAPI api;
    private long white;
    private long normal;
    private final EnumMap<TerrainScene.Layer, Long> materials = new EnumMap<>(TerrainScene.Layer.class);

    WaterMaterial(RemixAPI api) {
        this.api = api;
    }

    long get(Path gameDirectory, TerrainScene.Layer layer) {
        if (white == 0) {
            try (var stack = MemoryStack.stackPush()) {
                normal = createNormals(gameDirectory);
                white = api.createTextureFromMemory(TextureFromMemoryInfo.builder().hash(HASH_BASE)
                        .size(1, 1).pixelData(stack.bytes((byte) -1, (byte) -1, (byte) -1, (byte) -1)).build());
            }
            LogManager.getLogger("RTXRemixGTNH").info("RTX Remix initialized its refractive water material.");
        }
        return materials.computeIfAbsent(layer, this::create);
    }

    private long create(TerrainScene.Layer layer) {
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
        long handle = api.createMaterial(description.build());
        LogManager.getLogger("RTXRemixGTNH").info("RTX Remix water profile ready: {}", layer);
        return handle;
    }

    private long createNormals(Path gameDirectory) {
        var logger = LogManager.getLogger("RTXRemixGTNH");
        try {
            long generated = WaterWaveNormals.upload(api, HASH_BASE + 2);
            logger.info("RTX Remix uploaded the procedural water waves.");
            return generated;
        } catch (RuntimeException error) {
            logger.warn("Unable to upload procedural water waves. Trying the staged normal map.", error);
        }
        var waterNormals = gameDirectory.resolve("textures/water_normals_flipbook.dds").toAbsolutePath();
        if (Files.isRegularFile(waterNormals)) {
            try {
                return api.createTextureFromFile(waterNormals.toString());
            } catch (RuntimeException error) {
                logger.warn("Using flat water normals", error);
            }
        }
        return 0;
    }

    @Override
    public void close() {
        for (long material : materials.values()) api.destroyMaterial(material);
        materials.clear();
        if (normal != 0) { api.destroyTexture(normal); normal = 0; }
        if (white != 0) { api.destroyTexture(white); white = 0; }
    }
}
