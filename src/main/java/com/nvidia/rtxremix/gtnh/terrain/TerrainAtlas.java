package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.MaterialInfoOpaqueSubsurfaceEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.RemixMaterialStore;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixTextureStore;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

import static org.lwjgl.opengl.GL45C.*;

/** Owns the textures and animation state of one atlas and leases its scene materials. */
@Lwjgl3Aware
final class TerrainAtlas implements AutoCloseable {
    static final int CUTOUT_ALPHA_THRESHOLD = 26;
    private final TerrainOptics optics;
    private final RemixTextureStore textures;
    private final RemixMaterialStore materials;
    private final LongSupplier nextHash;
    private final int sourceTexture;
    final AtlasMaterials pbr;
    final AtlasAnimations animations;
    private long texture;
    private Material solid;
    private Material cutout;
    private Material decal;
    private Material foliage;
    private final Map<String, Material> glassMaterials = new HashMap<>();
    private final Map<DecorativeMaterial, Material> decorativeMaterials = new HashMap<>();
    private long foliageThickness;

    private TerrainAtlas(RemixAPI api, RendererScene scene, LongSupplier nextHash, int sourceTexture,
            TerrainOptics optics) {
        textures = scene.textures();
        materials = scene.materials();
        this.nextHash = nextHash;
        this.sourceTexture = sourceTexture;
        this.optics = optics;
        pbr = new AtlasMaterials(textures);
        animations = new AtlasAnimations(api);
    }

    static TerrainAtlas acquire(Minecraft game, RemixAPI api, RendererScene scene, LongSupplier nextHash,
            TerrainOptics optics) {
        int atlas = game.getTextureMapBlocks().getGlTextureId();
        if (!glIsTexture(atlas)) return null;
        int width = glGetTextureLevelParameteri(atlas, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(atlas, 0, GL_TEXTURE_HEIGHT);
        if (width == 0 || height == 0) return null;
        long size = (long) width * height * 4;
        if (width < 0 || height < 0 || size > 256L * 1024 * 1024) {
            throw new IllegalStateException("Unsupported terrain atlas size " + width + "x" + height);
        }

        var resource = new TerrainAtlas(api, scene, nextHash, atlas, optics);
        var pixels = MemoryUtil.memAlloc((int) size);
        try {
            readPixels(atlas, pixels);
            long atlasHash = nextHash.getAsLong();
            boolean angelica = RemixClient.angelicaLoaded();
            resource.pbr.load(game, width, height, nextHash, pixels, !angelica);
            // Match upstream's color-atlas upload for Angelica's stitched texture bytes.
            int albedoFormat = angelica ? TextureFormat.RGBA8_UNORM : TextureFormat.RGBA8_SRGB;
            resource.texture = resource.textures.createFromMemory(TextureFromMemoryInfo.builder().hash(atlasHash)
                    .size(width, height).format(albedoFormat).purpose(TexturePurpose.COLOR).pixelData(pixels).build());
            resource.solid = resource.createMaterial(false, false, null);
            resource.cutout = resource.createMaterial(true, false, null);
            resource.animations.bind(atlas, resource.texture, width, height, albedoFormat, resource.pbr);
            return resource;
        } catch (RuntimeException | LinkageError error) {
            try {
                resource.close();
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    long albedoFor(int hostTexture) { return hostTexture == sourceTexture ? texture : 0; }

    private static void readPixels(int atlas, ByteBuffer pixels) {
        try (var stack = MemoryStack.stackPush()) {
            int pbo = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
            var packState = stack.ints(GL_PACK_ALIGNMENT, GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS, GL_PACK_SKIP_PIXELS);
            var values = stack.mallocInt(packState.capacity());
            for (int i = 0; i < packState.capacity(); i++) values.put(i, glGetInteger(packState.get(i)));
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            try {
                glPixelStorei(GL_PACK_ALIGNMENT, 1);
                for (int i = 1; i < packState.capacity(); i++) glPixelStorei(packState.get(i), 0);
                glGetTextureImage(atlas, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            } finally {
                for (int i = 0; i < packState.capacity(); i++) glPixelStorei(packState.get(i), values.get(i));
                glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
            }
        }
    }

    Material material(TerrainScene.Layer layer, ModLampColors.Fixture emission) {
        if (emission != null) {
            var key = new DecorativeMaterial(layer != TerrainScene.Layer.SOLID, emission);
            return decorativeMaterials.computeIfAbsent(key,
                    material -> createMaterial(material.alphaTest(), false, null, material.emission()));
        }
        return switch (layer) {
            case SOLID -> solid;
            case CUTOUT, MACHINE, GRASS_BLOCK -> cutout;
            case DECAL -> decal == null ? (decal = createMaterial(true, true, null)) : decal;
            case FOLIAGE, TALL_GRASS, LEAVES -> foliageMaterial();
            // Both models have distinct entry and exit surfaces, so the native volume measures their actual thickness.
            case STAINED_GLASS, STAINED_GLASS_PANE, CLEAR_GLASS, CLEAR_GLASS_PANE, ICE,
                    IC2_REINFORCED_GLASS, BW_BOROSILICATE_GLASS, BW_HIGH_TIER_BOROSILICATE_GLASS,
                    BW_EXTRA_BOROSILICATE_GLASS, BW_TRANSPARENT_BOROSILICATE_GLASS ->
                    glassMaterials.computeIfAbsent(layer.profileId(), ignored -> createGlassMaterial(layer));
            case WATER, WATER_COLD, WATER_SWAMP -> throw new IllegalArgumentException("Water has its own materials");
            case TRANSLUCENT_FALLBACK, HOST_CUTOUT -> throw new IllegalArgumentException("Host-only terrain has no RTX material");
        };
    }

    private Material createGlassMaterial(TerrainScene.Layer layer) {
        var profile = optics.volumeProfile(layer);
        return materials.create(profile.toMaterialInfo(nextHash.getAsLong(), texture, pbr.normal(), pbr.emission(), 100f));
    }

    private Material foliageMaterial() {
        if (foliage != null) return foliage;
        try (var stack = MemoryStack.stackPush()) {
            // Upstream's default thin-material thickness also works with the legacy atlas.
            byte thickness = (byte) 191;
            foliageThickness = textures.createFromMemory(TextureFromMemoryInfo.builder().hash(nextHash.getAsLong())
                    .size(1, 1).format(TextureFormat.RGBA8_UNORM).purpose(TexturePurpose.DATA)
                    .pixelData(stack.bytes(thickness, thickness, thickness, (byte) 255)).build());
            var scattering = MaterialInfoOpaqueSubsurfaceEXT.builder()
                    .transmittanceTexture(texture).thicknessTexture(foliageThickness)
                    .singleScatteringAlbedo(0.5f, 0.5f, 0.5f).measurementDistance(0.75f)
                    .volumetricAnisotropy(0).build();
            foliage = createMaterial(true, true, scattering);
        } catch (RuntimeException | LinkageError error) {
            try {
                releaseThickness();
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix foliage scattering unavailable. Using foliage without scattering.", error);
            foliage = createMaterial(true, true, null);
            return foliage;
        }
        LogManager.getLogger("RTXRemixGTNH").info("RTX Remix enabled thin scattering for foliage.");
        return foliage;
    }

    private Material createMaterial(boolean alphaTest, boolean useDrawAlpha, MaterialInfoOpaqueSubsurfaceEXT scattering) {
        return createMaterial(alphaTest, useDrawAlpha, scattering, null);
    }

    private Material createMaterial(boolean alphaTest, boolean useDrawAlpha, MaterialInfoOpaqueSubsurfaceEXT scattering,
            ModLampColors.Fixture emission) {
        var description = MaterialInfo.builder().hash(nextHash.getAsLong()).albedoTexture(texture)
                .normalTexture(pbr.normal()).filterMode(0);
        if (emission == null) {
            description.emissiveTexture(pbr.emission()).emissiveIntensity(pbr.emission() == 0 ? 0f : 100f);
        } else {
            var color = emission.color();
            // A uniform emitter on each captured face uses the lamp's linear color and level.
            description.emissiveColorConstant(color.red(), color.green(), color.blue()).emissiveIntensity(emission.level());
        }
        return materials.create(description
                .opaqueExt(MaterialInfoOpaqueEXT.builder().albedoConstant(1f, 1f, 1f).roughnessConstant(0.9f)
                        .roughnessTexture(pbr.roughness()).metallicTexture(pbr.metallic())
                        .useDrawCallAlphaState(useDrawAlpha)
                        .alphaTestType(alphaTest ? 4 : 7)
                        .alphaReferenceValue(alphaTest ? CUTOUT_ALPHA_THRESHOLD : 0)
                        .subsurfaceExt(scattering).build()).build());
    }

    private record DecorativeMaterial(boolean alphaTest, ModLampColors.Fixture emission) {}

    private void releaseThickness() {
        if (foliageThickness != 0) { textures.destroy(foliageThickness); foliageThickness = 0; }
    }

    @Override
    public void close() {
        animations.invalidate();
        SceneCleanup.runAll(
                () -> { if (solid != null) { solid.close(); solid = null; } },
                () -> { if (cutout != null) { cutout.close(); cutout = null; } },
                () -> { if (decal != null) { decal.close(); decal = null; } },
                () -> { if (foliage != null) { foliage.close(); foliage = null; } },
                () -> {
                    SceneCleanup.runAll(glassMaterials.values().stream()
                            .map(material -> (Runnable) material::close).toArray(Runnable[]::new));
                    glassMaterials.clear();
                },
                () -> {
                    SceneCleanup.runAll(decorativeMaterials.values().stream()
                            .map(material -> (Runnable) material::close).toArray(Runnable[]::new));
                    decorativeMaterials.clear();
                });
        SceneCleanup.runAll(this::releaseThickness, pbr::close,
                () -> { if (texture != 0) { textures.destroy(texture); texture = 0; } });
    }
}
