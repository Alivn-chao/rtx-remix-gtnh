package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.core.RemixMaterialStore;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixTextureStore;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import com.nvidia.rtxremix.core.TranslucentSurface;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryStack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;

@Lwjgl3Aware
final class WaterMaterial implements AutoCloseable {
    static final float NORMAL_TILE_SIZE = 10.0f;
    private static final long HASH_BASE = 1L << 58;
    private final RemixTextureStore textures;
    private final RemixMaterialStore materialStore;
    private long white;
    private long normal;
    private boolean normalsReady;
    private Material cameraMedium;
    private final EnumMap<TerrainScene.Layer, Material> materials = new EnumMap<>(TerrainScene.Layer.class);

    WaterMaterial(RendererScene scene) {
        textures = scene.textures();
        materialStore = scene.materials();
    }

    Material get(Path gameDirectory, TerrainScene.Layer layer) {
        ensureWhite();
        if (!normalsReady) {
            normal = createNormals(gameDirectory);
            normalsReady = true;
        }
        return materials.computeIfAbsent(layer, this::create);
    }

    long cameraMedium() {
        if (cameraMedium == null) {
            ensureWhite();
            // NVIDIA separates neutral camera absorption from the colored water surface and fog.
            var medium = new TranslucentSurface(TranslucentMaterialProfile.WATER_IOR, 0.98f, 0.98f, 0.98f, 1f, 0f, false);
            cameraMedium = materialStore.create(MaterialInfo.builder().hash(HASH_BASE + 1)
                    .albedoTexture(white).filterMode(1).translucentExt(medium.nativeExtension(0)).build());
        }
        return materialStore.handleOf(cameraMedium);
    }

    private void ensureWhite() {
        if (white == 0) {
            try (var stack = MemoryStack.stackPush()) {
                white = textures.createFromMemory(TextureFromMemoryInfo.builder().hash(HASH_BASE)
                        .size(1, 1).pixelData(stack.bytes((byte) -1, (byte) -1, (byte) -1, (byte) -1)).build());
            }
            LogManager.getLogger("RTXRemixGTNH").info("RTX Remix initialized its refractive water material.");
        }
    }

    static TranslucentSurface surface(TerrainScene.Layer layer) {
        var ior = TranslucentMaterialProfile.WATER_IOR;
        return switch (layer) {
            case WATER -> new TranslucentSurface(ior, 0.60f, 0.90f, 0.89f, 1f, 0f, false);
            case WATER_COLD -> new TranslucentSurface(ior, 0.65f, 0.81f, 0.94f, 3.2f, 0f, false);
            case WATER_SWAMP -> new TranslucentSurface(ior, 0.76f, 0.80f, 0.70f, 2.1f, 0f, false);
            default -> throw new IllegalArgumentException("Not a water layer: " + layer);
        };
    }

    private Material create(TerrainScene.Layer layer) {
        var description = MaterialInfo.builder().hash(HASH_BASE + 16 + layer.ordinal())
                .albedoTexture(white).normalTexture(normal).filterMode(1).translucentExt(surface(layer).nativeExtension(0));
        if (normal != 0) {
            description.spriteSheetRow(WaterWaveNormals.ROWS).spriteSheetCol(WaterWaveNormals.COLUMNS).spriteSheetFps(20);
        }
        Material material = materialStore.create(description.build());
        LogManager.getLogger("RTXRemixGTNH").info("RTX Remix water profile ready: {}", layer);
        return material;
    }

    private long createNormals(Path gameDirectory) {
        var logger = LogManager.getLogger("RTXRemixGTNH");
        var waterNormals = gameDirectory.resolve("textures/water_normals_flipbook.dds").toAbsolutePath();
        if (Files.isRegularFile(waterNormals)) {
            try {
                long texture = textures.createFromFile(waterNormals.toString());
                logger.info("RTX Remix loaded the staged NVIDIA water normal flipbook.");
                return texture;
            } catch (RuntimeException error) {
                logger.warn("Unable to load the staged water normal map. Trying procedural waves.", error);
            }
        }
        try {
            return WaterWaveNormals.upload(textures, HASH_BASE + 2);
        } catch (RuntimeException error) {
            logger.warn("Using flat water normals", error);
            return 0;
        }
    }

    @Override
    public void close() {
        SceneCleanup.runAll(
                () -> {
                    if (cameraMedium != null) { cameraMedium.close(); cameraMedium = null; }
                }, () -> {
                    SceneCleanup.runAll(materials.values().stream().map(material -> (Runnable) material::close)
                            .toArray(Runnable[]::new));
                    materials.clear();
                },
                () -> { if (normal != 0) { textures.destroy(normal); normal = 0; } },
                () -> { if (white != 0) { textures.destroy(white); white = 0; } },
                () -> normalsReady = false);
    }
}
