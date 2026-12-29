package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.RemixMaterialStore;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixTextureStore;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import com.nvidia.rtxremix.core.TranslucentSurface;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;

@Lwjgl3Aware
final class WaterMaterial implements AutoCloseable {
    static final float NORMAL_TILE_SIZE = 10.0f;
    static final int NATIVE_FRAME_SIZE = 1024;
    static final int NATIVE_COLUMNS = 12;
    static final int NATIVE_ROWS = 10;
    static final int NATIVE_WIDTH = NATIVE_COLUMNS * NATIVE_FRAME_SIZE;
    static final int NATIVE_HEIGHT = NATIVE_ROWS * NATIVE_FRAME_SIZE;
    static final long NATIVE_SEED = 225L;
    private static final long HASH_BASE = 1L << 58;
    private static final boolean PREFER_NATIVE_WATER_NORMALS =
            RemixClient.booleanProperty("rtxremix.gtnh.nativeWaterNormals", true);

    private final RemixAPI api;
    private final RemixTextureStore textures;
    private final RemixMaterialStore materialStore;
    private long white;
    private long normal;
    private int normalRows = NATIVE_ROWS;
    private int normalColumns = NATIVE_COLUMNS;
    private boolean normalsReady;
    private String normalSource = "uninitialized";
    private Material cameraMedium;
    private final EnumMap<TerrainScene.Layer, Material> materials = new EnumMap<>(TerrainScene.Layer.class);
    private final EnumMap<TerrainScene.Layer, Material> stillMaterials = new EnumMap<>(TerrainScene.Layer.class);

    WaterMaterial(RemixAPI api, RendererScene scene) {
        this.api = api;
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

    /**
     * Returns the still-water surface material without animated wave normals,
     * used for contained water such as cauldrons (matching upstream {@code bf4d871}).
     */
    Material still(Path gameDirectory, TerrainScene.Layer layer) {
        ensureWhite();
        var effective = layer != null && layer.isWater() ? layer : TerrainScene.Layer.WATER;
        return stillMaterials.computeIfAbsent(effective, this::createStill);
    }

    String normalSource() { return normalSource; }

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
            case WATER, WATER_STILL -> new TranslucentSurface(ior, 0.60f, 0.90f, 0.89f, 1f, 0f, false);
            case WATER_COLD -> new TranslucentSurface(ior, 0.65f, 0.81f, 0.94f, 3.2f, 0f, false);
            case WATER_SWAMP -> new TranslucentSurface(ior, 0.76f, 0.80f, 0.70f, 2.1f, 0f, false);
            default -> throw new IllegalArgumentException("Not a water layer: " + layer);
        };
    }

    private Material create(TerrainScene.Layer layer) {
        var description = MaterialInfo.builder().hash(HASH_BASE + 16 + layer.ordinal())
                .albedoTexture(white).normalTexture(normal).filterMode(1).translucentExt(surface(layer).nativeExtension(0));
        if (normal != 0) {
            description.spriteSheetRow(normalRows).spriteSheetCol(normalColumns).spriteSheetFps(20);
        }
        Material material = materialStore.create(description.build());
        LogManager.getLogger("RTXRemixGTNH").info("RTX Remix water profile ready: {} (normals={})", layer, normalSource);
        return material;
    }

    private Material createStill(TerrainScene.Layer layer) {
        var description = MaterialInfo.builder().hash(HASH_BASE + 64 + layer.ordinal())
                .albedoTexture(white).filterMode(1).translucentExt(surface(layer).nativeExtension(0));
        Material material = materialStore.create(description.build());
        LogManager.getLogger("RTXRemixGTNH").info("RTX Remix still-water profile ready: {}", layer);
        return material;
    }

    private long createNormals(Path gameDirectory) {
        var logger = LogManager.getLogger("RTXRemixGTNH");
        if (PREFER_NATIVE_WATER_NORMALS && api != null) {
            long nativeNormal = tryGenerateNativeNormals(logger);
            if (nativeNormal != 0) return nativeNormal;
        }
        var waterNormals = gameDirectory.resolve("textures/water_normals_flipbook.dds").toAbsolutePath();
        if (Files.isRegularFile(waterNormals)) {
            try {
                long texture = textures.createFromFile(waterNormals.toString());
                normalRows = NATIVE_ROWS;
                normalColumns = NATIVE_COLUMNS;
                normalSource = "staged-dds";
                logger.info("RTX Remix loaded the staged NVIDIA water normal flipbook.");
                return texture;
            } catch (RuntimeException error) {
                logger.warn("Unable to load the staged water normal map. Trying procedural waves.", error);
            }
        }
        try {
            long texture = WaterWaveNormals.upload(textures, HASH_BASE + 2);
            normalRows = WaterWaveNormals.ROWS;
            normalColumns = WaterWaveNormals.COLUMNS;
            normalSource = "java-fallback";
            return texture;
        } catch (RuntimeException error) {
            logger.warn("Using flat water normals", error);
            normalSource = "flat";
            return 0;
        }
    }

    private long tryGenerateNativeNormals(org.apache.logging.log4j.Logger logger) {
        try {
            int bytes = api.waterNormalsTextureSize();
            int expectedBytes = Math.multiplyExact(Math.multiplyExact(NATIVE_WIDTH, NATIVE_HEIGHT), 2);
            if (bytes != expectedBytes) {
                throw new IllegalStateException(
                        "Native water-normal layout is " + bytes + " bytes; Java expects " + expectedBytes);
            }
            long started = System.nanoTime();
            ByteBuffer pixels = MemoryUtil.memAlloc(bytes);
            try {
                double generationSeconds = api.generateWaterNormals(pixels, NATIVE_SEED);
                pixels.position(0).limit(bytes);
                long texture = textures.createFromMemory(TextureFromMemoryInfo.builder()
                        .hash(HASH_BASE + 3)
                        .size(NATIVE_WIDTH, NATIVE_HEIGHT)
                        .format(TextureFormat.RG8_UNORM)
                        .purpose(TexturePurpose.NORMAL_OTH)
                        .pixelData(pixels)
                        .build());
                normalRows = NATIVE_ROWS;
                normalColumns = NATIVE_COLUMNS;
                normalSource = "native-0.19";
                double totalSeconds = (System.nanoTime() - started) / 1_000_000_000.0;
                logger.info("RTX Remix generated runtime native water normal flipbook in {} s ({} s total with upload, {} MiB).",
                        String.format(java.util.Locale.ROOT, "%.3f", generationSeconds),
                        String.format(java.util.Locale.ROOT, "%.3f", totalSeconds),
                        bytes >> 20);
                return texture;
            } finally {
                MemoryUtil.memFree(pixels);
            }
        } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            logger.warn("Runtime native water-normal generation unavailable ({}). Falling back.", error.getMessage());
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
                }, () -> {
                    SceneCleanup.runAll(stillMaterials.values().stream().map(material -> (Runnable) material::close)
                            .toArray(Runnable[]::new));
                    stillMaterials.clear();
                },
                () -> { if (normal != 0) { textures.destroy(normal); normal = 0; } },
                () -> { if (white != 0) { textures.destroy(white); white = 0; } },
                () -> { normalsReady = false; normalSource = "uninitialized"; });
    }
}
