package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.DimensionSkyProfile;
import com.nvidia.rtxremix.core.Meteors;
import com.nvidia.rtxremix.core.RoundSun;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;
import org.joml.Quaternionf;
import org.lwjgl.system.MemoryUtil;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Port of NVIDIA upstream {@code SkyRenderer} 3D celestial SKY meshes: sun quad,
 * 8-phase moon quads, and Minecraft's 1,500-star sphere rendered with additive
 * {@link InstanceCategoryBit#SKY} blending so celestial bodies appear in both primary
 * sky rays and water/glass reflections.
 */
@Lwjgl3Aware
final class SkyCelestials implements AutoCloseable {
    private static final ResourceLocation SUN_TEXTURE = new ResourceLocation("textures/environment/sun.png");
    private static final ResourceLocation MOON_TEXTURE = new ResourceLocation("textures/environment/moon_phases.png");
    private static final float CELESTIAL_DISTANCE = 100.0f;
    private static final float SUN_HALF_SIZE = 30.0f;
    private static final float MOON_HALF_SIZE = 20.0f;
    private static final float SUN_RADIANCE = 8.0f;
    private static final float MOON_RADIANCE = 0.2f;
    private static final float STAR_RADIANCE = 1.0f;
    private static final float STAR_DISTANCE_SCALE = 1.1f;
    private static final float CELESTIAL_HORIZON_FADE_MIN_HEIGHT = -(float) Math.sin(Math.toRadians(4.0));
    private static final float OPACITY_UPDATE_DELTA = 1.0f / 255.0f;
    private static final AtomicLong HASH_ALLOCATOR = new AtomicLong(0x534B594300000001L);

    private final RemixAPI api;
    private final InstanceInfoBlendEXT blend = createCelestialBlend();
    private final Transform sunTransform = new Transform();
    private final Transform moonTransform = new Transform();
    private final Transform starTransform = new Transform();
    private final Transform meteorTransform = new Transform();
    private final Transform earthTransform = new Transform();
    private final Transform auroraTransform = new Transform();
    private final Meteors meteors = new Meteors();
    private final float[] uploadedRoundSunColor = {-1f, -1f, -1f};
    private ByteBuffer roundSunScratch;
    private long blendPNext;
    private long sunTexture;
    private long roundSunTexture;
    private long moonTexture;
    private long meteorTexture;
    private long earthTexture;
    private long auroraTexture;
    private long sunMaterial;
    private long roundSunMaterial;
    private long moonMaterial;
    private long starMaterial;
    private long meteorMaterial;
    private long earthMaterial;
    private long auroraMaterial;
    private long sunMesh;
    private long roundSunMesh;
    private final long[] moonMeshes = new long[8];
    private long starMesh;
    private long meteorMesh;
    private long earthMesh;
    private long auroraMesh;
    private float[] starPositions;
    private float lastSunOpacity = -1.0f;
    private float lastRoundSunOpacity = -1.0f;
    private float lastMoonOpacity = -1.0f;
    private float lastStarOpacity = -1.0f;
    private float lastMeteorBrightness = -1.0f;
    private boolean failed;

    SkyCelestials(RemixAPI api) {
        this.api = api;
    }

    void draw(Minecraft game, double eyeX, double eyeY, double eyeZ, int originX, int originZ,
            float skyAngle, float sunX, float sunY, float sunZ, int moonPhase, float starBrightness,
            float weatherOpacity, float sunCloudTransmittance, float moonCloudTransmittance) {
        draw(game, eyeX, eyeY, eyeZ, originX, originZ, skyAngle, sunX, sunY, sunZ, moonPhase,
                starBrightness, weatherOpacity, sunCloudTransmittance, moonCloudTransmittance,
                false, false, 1f, 1f, 1f, 1f, 0L, 1f, System.nanoTime(), true);
    }

    void draw(Minecraft game, double eyeX, double eyeY, double eyeZ, int originX, int originZ,
            float skyAngle, float sunX, float sunY, float sunZ, int moonPhase, float starBrightness,
            float weatherOpacity, float sunCloudTransmittance, float moonCloudTransmittance,
            boolean roundSunEnabled, boolean meteorsEnabled,
            float sunTintR, float sunTintG, float sunTintB, float solarSizeScale,
            long worldDay, float meteorFrequencyScale, long nowNanos, boolean drawMoon) {
        draw(game, eyeX, eyeY, eyeZ, originX, originZ, skyAngle, sunX, sunY, sunZ, moonPhase,
                starBrightness, weatherOpacity, sunCloudTransmittance, moonCloudTransmittance,
                roundSunEnabled, meteorsEnabled, sunTintR, sunTintG, sunTintB, solarSizeScale,
                worldDay, meteorFrequencyScale, nowNanos, drawMoon, false, false);
    }

    void draw(Minecraft game, double eyeX, double eyeY, double eyeZ, int originX, int originZ,
            float skyAngle, float sunX, float sunY, float sunZ, int moonPhase, float starBrightness,
            float weatherOpacity, float sunCloudTransmittance, float moonCloudTransmittance,
            boolean roundSunEnabled, boolean meteorsEnabled,
            float sunTintR, float sunTintG, float sunTintB, float solarSizeScale,
            long worldDay, float meteorFrequencyScale, long nowNanos, boolean drawMoon,
            boolean drawEarthDisc, boolean drawAurora) {
        if (failed || !ensureInitialized(game)) return;
        float camX = (float) (eyeX - originX);
        float camY = (float) eyeY;
        float camZ = (float) (eyeZ - originZ);

        float weatherVisibility = Math.max(0.0f, 1.0f - UpstreamSkyLights.clamp01(weatherOpacity));
        float starsOpacity = UpstreamSkyLights.clamp01(starBrightness) * weatherVisibility;
        float sunOpacity = celestialBodyOpacity(sunY) * weatherVisibility
                * UpstreamSkyLights.clamp01(sunCloudTransmittance);
        float moonOpacity = drawMoon
                ? celestialBodyOpacity(-sunY) * weatherVisibility * UpstreamSkyLights.clamp01(moonCloudTransmittance)
                : 0.0f;
        float sizeScale = Math.max(0.25f, Math.min(4.0f, solarSizeScale));

        try {
            if (starsOpacity > 0.0f) {
                ensureStarOpacity(starsOpacity);
                updateStarTransform(starTransform, camX, camY, camZ, skyAngle);
                api.drawInstance(starMesh, starTransform.matrix, InstanceCategoryBit.SKY, 1, blendPNext);
            }
            if (meteorsEnabled && starsOpacity >= Meteors.MIN_VISIBILITY) {
                drawMeteor(camX, camY, camZ, starsOpacity, worldDay, meteorFrequencyScale, nowNanos);
            }
            if (drawAurora) {
                drawAuroraCurtain(camX, camY, camZ, nowNanos);
            }
            if (drawEarthDisc) {
                drawEarth(camX, camY, camZ);
            }
            if (sunOpacity > 0.0f) {
                if (roundSunEnabled) {
                    ensureRoundSun(sunOpacity, sunTintR, sunTintG, sunTintB);
                    updateCelestialTransform(sunTransform, camX, camY, camZ, sunX, sunY, sunZ,
                            RoundSun.HALF_SIZE * sizeScale);
                    api.drawInstance(roundSunMesh, sunTransform.matrix, InstanceCategoryBit.SKY, 1, blendPNext);
                } else {
                    ensureSunOpacity(sunOpacity);
                    updateCelestialTransform(sunTransform, camX, camY, camZ, sunX, sunY, sunZ,
                            SUN_HALF_SIZE * sizeScale);
                    api.drawInstance(sunMesh, sunTransform.matrix, InstanceCategoryBit.SKY, 1, blendPNext);
                }
            }
            if (moonOpacity > 0.0f) {
                ensureMoonOpacity(moonOpacity);
                int phase = moonPhase & 7;
                updateCelestialTransform(moonTransform, camX, camY, camZ, -sunX, -sunY, -sunZ, MOON_HALF_SIZE);
                api.drawInstance(moonMeshes[phase], moonTransform.matrix, InstanceCategoryBit.SKY, 1, blendPNext);
            }
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            RemixClient.LOG.warn("RTX Remix 3D celestial sky meshes unavailable.", error);
            releaseAssets();
        }
    }

    void reloadResources() {
        releaseAssets();
        failed = false;
    }

    @Override
    public void close() {
        releaseAssets();
    }

    private boolean ensureInitialized(Minecraft game) {
        if (blendPNext != 0 && sunTexture != 0 && moonTexture != 0) return true;
        releaseAssets();
        try {
            sunTexture = loadTexture(game, SUN_TEXTURE);
            moonTexture = loadTexture(game, MOON_TEXTURE);
            if (starPositions == null) starPositions = buildVanillaStarPositions();
            blendPNext = blend.allocNative(0);
            ensureSunOpacity(1.0f);
            ensureMoonOpacity(1.0f);
            ensureStarOpacity(1.0f);
            RemixClient.LOG.info("RTX Remix initialized upstream 3D sun, 8-phase moon, and star sphere SKY meshes.");
            return true;
        } catch (IOException | RuntimeException | LinkageError error) {
            failed = true;
            RemixClient.LOG.warn("Unable to initialize RTX Remix 3D celestial SKY meshes.", error);
            releaseAssets();
            return false;
        }
    }

    private void ensureSunOpacity(float opacity) {
        if (sunMesh != 0 && Math.abs(opacity - lastSunOpacity) <= OPACITY_UPDATE_DELTA) return;
        destroyMesh(sunMesh);
        sunMesh = 0;
        destroyMaterial(sunMaterial);
        sunMaterial = 0;
        sunMaterial = api.createMaterial(createCelestialMaterialInfo(sunTexture, SUN_RADIANCE, opacity, 0));
        sunMesh = createQuadMesh(sunMaterial, 0f, 0f, 1f, 1f);
        lastSunOpacity = opacity;
    }

    private void ensureRoundSun(float opacity, float red, float green, float blue) {
        float maxC = Math.max(red, Math.max(green, blue));
        float nr = maxC > 1.0e-4f ? red / maxC : 1.0f;
        float ng = maxC > 1.0e-4f ? green / maxC : 1.0f;
        float nb = maxC > 1.0e-4f ? blue / maxC : 1.0f;
        if (roundSunTexture == 0) {
            int bytes = RoundSun.TEXTURE_SIZE * RoundSun.TEXTURE_SIZE * 4;
            if (roundSunScratch == null) roundSunScratch = MemoryUtil.memAlloc(bytes);
            RoundSun.fillTexture(roundSunScratch, nr, ng, nb);
            roundSunTexture = api.createTextureFromMemory(TextureFromMemoryInfo.builder()
                    .hash(HASH_ALLOCATOR.getAndIncrement())
                    .format(TextureFormat.RGBA8_SRGB)
                    .purpose(TexturePurpose.COLOR)
                    .size(RoundSun.TEXTURE_SIZE, RoundSun.TEXTURE_SIZE)
                    .pixelData(roundSunScratch)
                    .build());
            uploadedRoundSunColor[0] = nr;
            uploadedRoundSunColor[1] = ng;
            uploadedRoundSunColor[2] = nb;
        } else if (RoundSun.colorChanged(uploadedRoundSunColor, nr, ng, nb)) {
            RoundSun.fillTexture(roundSunScratch, nr, ng, nb);
            var patch = new TexturePatch();
            patch.dstX = 0;
            patch.dstY = 0;
            patch.width = RoundSun.TEXTURE_SIZE;
            patch.height = RoundSun.TEXTURE_SIZE;
            patch.format = TextureFormat.RGBA8_SRGB;
            patch.rowPitch = RoundSun.TEXTURE_SIZE * 4;
            patch.pixelData = roundSunScratch;
            var entry = new TextureBatchEntry();
            entry.handle = roundSunTexture;
            entry.patches = new TexturePatch[]{patch};
            var info = new TexturePatchInfo();
            info.entries = new TextureBatchEntry[]{entry};
            api.updateTextureFromMemory(info);
            uploadedRoundSunColor[0] = nr;
            uploadedRoundSunColor[1] = ng;
            uploadedRoundSunColor[2] = nb;
        }
        float effectiveOpacity = UpstreamSkyLights.clamp01(opacity * Math.max(0.15f, maxC));
        if (roundSunMesh != 0 && Math.abs(effectiveOpacity - lastRoundSunOpacity) <= OPACITY_UPDATE_DELTA) return;
        destroyMesh(roundSunMesh);
        roundSunMesh = 0;
        destroyMaterial(roundSunMaterial);
        roundSunMaterial = 0;
        roundSunMaterial = api.createMaterial(
                createCelestialMaterialInfo(roundSunTexture, RoundSun.DISC_RADIANCE, effectiveOpacity, 1));
        roundSunMesh = createQuadMesh(roundSunMaterial, 0f, 0f, 1f, 1f);
        lastRoundSunOpacity = effectiveOpacity;
    }

    private void drawMeteor(float camX, float camY, float camZ, float visibility, long worldDay,
            float frequencyScale, long nowNanos) {
        if (!meteors.update(nowNanos, visibility, worldDay, frequencyScale)) return;
        if (meteorTexture == 0) {
            byte[] data = Meteors.buildStreakTexture();
            ByteBuffer pixels = MemoryUtil.memAlloc(data.length);
            try {
                pixels.put(data).flip();
                meteorTexture = api.createTextureFromMemory(TextureFromMemoryInfo.builder()
                        .hash(HASH_ALLOCATOR.getAndIncrement())
                        .format(TextureFormat.RGBA8_UNORM)
                        .purpose(TexturePurpose.COLOR)
                        .size(Meteors.TEXTURE_WIDTH, Meteors.TEXTURE_HEIGHT)
                        .pixelData(pixels)
                        .build());
            } finally {
                MemoryUtil.memFree(pixels);
            }
        }
        float brightness = UpstreamSkyLights.clamp01(meteors.brightness());
        if (meteorMesh == 0 || Math.abs(brightness - lastMeteorBrightness) > OPACITY_UPDATE_DELTA) {
            destroyMesh(meteorMesh);
            meteorMesh = 0;
            destroyMaterial(meteorMaterial);
            meteorMaterial = 0;
            meteorMaterial = api.createMaterial(
                    createCelestialMaterialInfo(meteorTexture, Meteors.METEOR_RADIANCE, brightness, 1));
            meteorMesh = createMeteorQuadMesh(meteorMaterial);
            lastMeteorBrightness = brightness;
        }
        meteors.writeTransform(camX, camY, camZ, meteorTransform.matrix);
        api.drawInstance(meteorMesh, meteorTransform.matrix, InstanceCategoryBit.SKY, 1, blendPNext);
    }

    private void drawEarth(float camX, float camY, float camZ) {
        if (earthMesh == 0) {
            byte[] data = DimensionSkyProfile.buildEarthDiscTexture();
            ByteBuffer pixels = MemoryUtil.memAlloc(data.length);
            try {
                pixels.put(data).flip();
                earthTexture = api.createTextureFromMemory(TextureFromMemoryInfo.builder()
                        .hash(HASH_ALLOCATOR.getAndIncrement())
                        .format(TextureFormat.RGBA8_SRGB)
                        .purpose(TexturePurpose.COLOR)
                        .size(DimensionSkyProfile.EARTH_SIZE, DimensionSkyProfile.EARTH_SIZE)
                        .pixelData(pixels)
                        .build());
            } finally {
                MemoryUtil.memFree(pixels);
            }
            earthMaterial = api.createMaterial(
                    createCelestialMaterialInfo(earthTexture, DimensionSkyProfile.EARTH_RADIANCE, 1.0f, 1));
            earthMesh = createQuadMesh(earthMaterial, 0f, 0f, 1f, 1f);
        }
        updateCelestialTransform(earthTransform, camX, camY, camZ,
                0.32f, 0.72f, -0.61f, DimensionSkyProfile.EARTH_HALF_SIZE);
        api.drawInstance(earthMesh, earthTransform.matrix, InstanceCategoryBit.SKY, 1, blendPNext);
    }

    private void drawAuroraCurtain(float camX, float camY, float camZ, long nowNanos) {
        if (auroraMesh == 0) {
            byte[] data = DimensionSkyProfile.buildAuroraTexture();
            ByteBuffer pixels = MemoryUtil.memAlloc(data.length);
            try {
                pixels.put(data).flip();
                auroraTexture = api.createTextureFromMemory(TextureFromMemoryInfo.builder()
                        .hash(HASH_ALLOCATOR.getAndIncrement())
                        .format(TextureFormat.RGBA8_UNORM)
                        .purpose(TexturePurpose.COLOR)
                        .size(DimensionSkyProfile.AURORA_WIDTH, DimensionSkyProfile.AURORA_HEIGHT)
                        .pixelData(pixels)
                        .build());
            } finally {
                MemoryUtil.memFree(pixels);
            }
            var opaque = MaterialInfoOpaqueEXT.builder()
                    .albedoConstant(1f, 1f, 1f)
                    .opacityConstant(0.85f)
                    .roughnessConstant(1.0f)
                    .metallicConstant(0.0f)
                    .useDrawCallAlphaState(true)
                    .build();
            auroraMaterial = api.createMaterial(MaterialInfo.builder()
                    .hash(HASH_ALLOCATOR.getAndIncrement())
                    .albedoTexture(auroraTexture)
                    .emissiveTexture(auroraTexture)
                    .emissiveIntensity(DimensionSkyProfile.AURORA_RADIANCE)
                    .filterMode(1)
                    .wrapMode(MaterialInfo.WRAP_MODE_REPEAT, MaterialInfo.WRAP_MODE_CLAMP)
                    .opaqueExt(opaque)
                    .build());
            auroraMesh = createAuroraRingMesh(auroraMaterial);
        }
        float driftRadians = (float) ((nowNanos * 1.0e-9) * 0.015 % (Math.PI * 2.0));
        Quaternionf rot = new Quaternionf().rotateY(driftRadians);
        Transform tr = Transform.fromTRS(camX, camY, camZ, rot, 1.0f);
        System.arraycopy(tr.matrix, 0, auroraTransform.matrix, 0, tr.matrix.length);
        api.drawInstance(auroraMesh, auroraTransform.matrix, InstanceCategoryBit.SKY, 1, blendPNext);
    }

    private long createAuroraRingMesh(long materialHandle) {
        final int segments = 48;
        final float radius = 92.0f;
        final float yBottom = 26.0f;
        final float yTop = 64.0f;
        int vertexCount = (segments + 1) * 2;
        int indexCount = segments * 6;
        ByteBuffer vertices = MemoryUtil.memAlloc(vertexCount * HardcodedVertex.STRIDE);
        ByteBuffer indices = MemoryUtil.memAlloc(indexCount * Integer.BYTES);
        try {
            vertices.order(ByteOrder.nativeOrder());
            indices.order(ByteOrder.nativeOrder());
            for (int i = 0; i <= segments; i++) {
                float u = i / (float) segments;
                double theta = u * Math.PI * 2.0;
                float wave = 6.0f * (float) Math.sin(theta * 3.0) + 3.0f * (float) Math.cos(theta * 5.0);
                float r = radius + wave;
                float x = (float) Math.cos(theta) * r;
                float z = (float) Math.sin(theta) * r;
                float nx = -(float) Math.cos(theta);
                float nz = -(float) Math.sin(theta);
                HardcodedVertex.create(x, yBottom, z, nx, -0.25f, nz, u * 2.0f, 0.0f, 0xFFFFFFFF).writeTo(vertices);
                HardcodedVertex.create(x * 0.88f, yTop, z * 0.88f, nx, -0.35f, nz, u * 2.0f, 1.0f, 0xFFFFFFFF).writeTo(vertices);
            }
            finishVertices(vertices, vertexCount);
            for (int i = 0; i < segments; i++) {
                int a = i * 2;
                indices.putInt(a).putInt(a + 2).putInt(a + 3)
                        .putInt(a).putInt(a + 3).putInt(a + 1);
            }
            indices.flip();
            var surface = new MeshInfoSurfaceTriangles();
            surface.vertexBuffer = vertices;
            surface.vertexCount = vertexCount;
            surface.indexBuffer = indices;
            surface.indexCount = indexCount;
            surface.material = materialHandle;
            var mesh = new MeshInfo();
            mesh.hash = HASH_ALLOCATOR.getAndIncrement();
            mesh.surfaces = new MeshInfoSurfaceTriangles[]{surface};
            return api.createMesh(mesh);
        } finally {
            MemoryUtil.memFree(vertices);
            MemoryUtil.memFree(indices);
        }
    }

    private long createMeteorQuadMesh(long materialHandle) {
        ByteBuffer vertices = MemoryUtil.memAlloc(4 * HardcodedVertex.STRIDE);
        ByteBuffer indices = MemoryUtil.memAlloc(6 * Integer.BYTES);
        try {
            vertices.order(ByteOrder.nativeOrder());
            indices.order(ByteOrder.nativeOrder());
            HardcodedVertex.create(0, -0.5f, 0, 0, 0, -1, 0, 0, 0xFFFFFFFF).writeTo(vertices);
            HardcodedVertex.create(1, -0.5f, 0, 0, 0, -1, 1, 0, 0xFFFFFFFF).writeTo(vertices);
            HardcodedVertex.create(1,  0.5f, 0, 0, 0, -1, 1, 1, 0xFFFFFFFF).writeTo(vertices);
            HardcodedVertex.create(0,  0.5f, 0, 0, 0, -1, 0, 1, 0xFFFFFFFF).writeTo(vertices);
            finishVertices(vertices, 4);
            indices.putInt(0).putInt(1).putInt(2).putInt(0).putInt(2).putInt(3).flip();

            var surface = new MeshInfoSurfaceTriangles();
            surface.vertexBuffer = vertices;
            surface.vertexCount = 4;
            surface.indexBuffer = indices;
            surface.indexCount = 6;
            surface.material = materialHandle;

            var mesh = new MeshInfo();
            mesh.hash = HASH_ALLOCATOR.getAndIncrement();
            mesh.surfaces = new MeshInfoSurfaceTriangles[]{surface};
            return api.createMesh(mesh);
        } finally {
            MemoryUtil.memFree(vertices);
            MemoryUtil.memFree(indices);
        }
    }

    private void ensureMoonOpacity(float opacity) {
        if (moonMeshes[0] != 0 && Math.abs(opacity - lastMoonOpacity) <= OPACITY_UPDATE_DELTA) return;
        for (int i = 0; i < moonMeshes.length; i++) {
            destroyMesh(moonMeshes[i]);
            moonMeshes[i] = 0;
        }
        destroyMaterial(moonMaterial);
        moonMaterial = 0;
        moonMaterial = api.createMaterial(createCelestialMaterialInfo(moonTexture, MOON_RADIANCE, opacity, 0));
        for (int phase = 0; phase < moonMeshes.length; phase++) {
            int col = phase % 4;
            int row = phase / 4;
            moonMeshes[phase] = createQuadMesh(moonMaterial,
                    col / 4.0f, row / 2.0f, (col + 1) / 4.0f, (row + 1) / 2.0f);
        }
        lastMoonOpacity = opacity;
    }

    private void ensureStarOpacity(float opacity) {
        if (starMesh != 0 && Math.abs(opacity - lastStarOpacity) <= OPACITY_UPDATE_DELTA) return;
        destroyMesh(starMesh);
        starMesh = 0;
        destroyMaterial(starMaterial);
        starMaterial = 0;
        starMaterial = api.createMaterial(createStarMaterialInfo(opacity));
        starMesh = createStarMesh(starMaterial, starPositions);
        lastStarOpacity = opacity;
    }

    private long loadTexture(Minecraft game, ResourceLocation location) throws IOException {
        try (var stream = game.getResourceManager().getResource(location).getInputStream()) {
            BufferedImage image = ImageIO.read(stream);
            if (image == null) throw new IOException("Unreadable texture " + location);
            int width = image.getWidth();
            int height = image.getHeight();
            int[] argb = new int[width * height];
            image.getRGB(0, 0, width, height, argb, 0, width);
            ByteBuffer pixels = MemoryUtil.memAlloc(width * height * 4);
            try {
                for (int px : argb) {
                    pixels.put((byte) ((px >>> 16) & 0xFF));
                    pixels.put((byte) ((px >>> 8) & 0xFF));
                    pixels.put((byte) (px & 0xFF));
                    pixels.put((byte) ((px >>> 24) & 0xFF));
                }
                pixels.flip();
                return api.createTextureFromMemory(TextureFromMemoryInfo.builder()
                        .hash(HASH_ALLOCATOR.getAndIncrement())
                        .format(TextureFormat.RGBA8_SRGB)
                        .purpose(TexturePurpose.COLOR)
                        .size(width, height)
                        .pixelData(pixels)
                        .build());
            } finally {
                MemoryUtil.memFree(pixels);
            }
        }
    }

    private static MaterialInfo createCelestialMaterialInfo(long textureHandle, float radiance, float opacity,
            int filterMode) {
        var opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(opacity, opacity, opacity)
                .opacityConstant(opacity)
                .roughnessConstant(1.0f)
                .metallicConstant(0.0f)
                .useDrawCallAlphaState(true)
                .build();
        return MaterialInfo.builder()
                .hash(HASH_ALLOCATOR.getAndIncrement())
                .albedoTexture(textureHandle)
                .emissiveTexture(textureHandle)
                .emissiveIntensity(radiance * opacity)
                .filterMode(filterMode)
                .wrapMode(MaterialInfo.WRAP_MODE_CLAMP, MaterialInfo.WRAP_MODE_CLAMP)
                .opaqueExt(opaque)
                .build();
    }

    private static MaterialInfo createStarMaterialInfo(float opacity) {
        var opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(opacity, opacity, opacity)
                .opacityConstant(opacity)
                .roughnessConstant(1.0f)
                .metallicConstant(0.0f)
                .useDrawCallAlphaState(true)
                .build();
        return MaterialInfo.builder()
                .hash(HASH_ALLOCATOR.getAndIncrement())
                .emissiveColorConstant(1.0f, 1.0f, 1.0f)
                .emissiveIntensity(STAR_RADIANCE * opacity)
                .opaqueExt(opaque)
                .build();
    }

    private long createQuadMesh(long materialHandle, float minU, float minV, float maxU, float maxV) {
        ByteBuffer vertices = MemoryUtil.memAlloc(4 * HardcodedVertex.STRIDE);
        ByteBuffer indices = MemoryUtil.memAlloc(6 * Integer.BYTES);
        try {
            vertices.order(ByteOrder.nativeOrder());
            indices.order(ByteOrder.nativeOrder());
            writeQuadVertices(vertices, minU, minV, maxU, maxV);
            indices.putInt(0).putInt(1).putInt(2).putInt(0).putInt(2).putInt(3).flip();

            var surface = new MeshInfoSurfaceTriangles();
            surface.vertexBuffer = vertices;
            surface.vertexCount = 4;
            surface.indexBuffer = indices;
            surface.indexCount = 6;
            surface.material = materialHandle;

            var mesh = new MeshInfo();
            mesh.hash = HASH_ALLOCATOR.getAndIncrement();
            mesh.surfaces = new MeshInfoSurfaceTriangles[]{surface};
            return api.createMesh(mesh);
        } finally {
            MemoryUtil.memFree(vertices);
            MemoryUtil.memFree(indices);
        }
    }

    private long createStarMesh(long materialHandle, float[] positions) {
        int vertexCount = positions.length / 3;
        int quadCount = vertexCount / 4;
        ByteBuffer vertices = MemoryUtil.memAlloc(vertexCount * HardcodedVertex.STRIDE);
        ByteBuffer indices = MemoryUtil.memAlloc(quadCount * 6 * Integer.BYTES);
        try {
            vertices.order(ByteOrder.nativeOrder());
            indices.order(ByteOrder.nativeOrder());
            writeStarVertices(vertices, positions);
            for (int q = 0; q < quadCount; q++) {
                int base = q * 4;
                indices.putInt(base).putInt(base + 1).putInt(base + 2)
                        .putInt(base).putInt(base + 2).putInt(base + 3);
            }
            indices.flip();

            var surface = new MeshInfoSurfaceTriangles();
            surface.vertexBuffer = vertices;
            surface.vertexCount = vertexCount;
            surface.indexBuffer = indices;
            surface.indexCount = quadCount * 6;
            surface.material = materialHandle;

            var mesh = new MeshInfo();
            mesh.hash = HASH_ALLOCATOR.getAndIncrement();
            mesh.surfaces = new MeshInfoSurfaceTriangles[]{surface};
            return api.createMesh(mesh);
        } finally {
            MemoryUtil.memFree(vertices);
            MemoryUtil.memFree(indices);
        }
    }

    static void writeQuadVertices(ByteBuffer vertices, float minU, float minV, float maxU, float maxV) {
        HardcodedVertex.create(-1, -1, 0, 0, 0, -1, minU, maxV, 0xFFFFFFFF).writeTo(vertices);
        HardcodedVertex.create( 1, -1, 0, 0, 0, -1, maxU, maxV, 0xFFFFFFFF).writeTo(vertices);
        HardcodedVertex.create( 1,  1, 0, 0, 0, -1, maxU, minV, 0xFFFFFFFF).writeTo(vertices);
        HardcodedVertex.create(-1,  1, 0, 0, 0, -1, minU, minV, 0xFFFFFFFF).writeTo(vertices);
        finishVertices(vertices, 4);
    }

    static void writeStarVertices(ByteBuffer vertices, float[] positions) {
        if (positions.length == 0 || positions.length % 12 != 0) {
            throw new IllegalArgumentException("Expected complete star quads");
        }
        // Preserve the facade's defaults without allocating three arrays per star corner during fades.
        var vertex = HardcodedVertex.create(0, 0, 0);
        for (int p = 0; p < positions.length; p += 3) {
            System.arraycopy(positions, p, vertex.position, 0, 3);
            vertex.writeTo(vertices);
        }
        finishVertices(vertices, positions.length / 3);
    }

    private static void finishVertices(ByteBuffer vertices, int count) {
        // JNI reads count complete remixapi_HardcodedVertex records from the base address.
        if (vertices.position() != count * HardcodedVertex.STRIDE) {
            throw new IllegalStateException("Incomplete celestial vertex buffer");
        }
        vertices.flip();
    }

    /** Generates Minecraft's canonical 1,500-star sphere matching {@code RenderGlobal.renderStars()}. */
    static float[] buildVanillaStarPositions() {
        Random random = new Random(10842L);
        float[] tmp = new float[1500 * 4 * 3];
        int out = 0;
        for (int i = 0; i < 1500; i++) {
            double rx = random.nextFloat() * 2.0f - 1.0f;
            double ry = random.nextFloat() * 2.0f - 1.0f;
            double rz = random.nextFloat() * 2.0f - 1.0f;
            double size = 0.15f + random.nextFloat() * 0.1f;
            double lenSq = rx * rx + ry * ry + rz * rz;
            if (lenSq >= 1.0 || lenSq <= 0.01) continue;
            double invLen = 1.0 / Math.sqrt(lenSq);
            rx *= invLen;
            ry *= invLen;
            rz *= invLen;
            double sx = rx * 100.0;
            double sy = ry * 100.0;
            double sz = rz * 100.0;
            double yaw = Math.atan2(rx, rz);
            double sinYaw = Math.sin(yaw);
            double cosYaw = Math.cos(yaw);
            double pitch = Math.atan2(Math.sqrt(rx * rx + rz * rz), ry);
            double sinPitch = Math.sin(pitch);
            double cosPitch = Math.cos(pitch);
            double roll = random.nextDouble() * Math.PI * 2.0;
            double sinRoll = Math.sin(roll);
            double cosRoll = Math.cos(roll);
            for (int corner = 0; corner < 4; corner++) {
                double u = ((corner & 2) - 1) * size;
                double v = (((corner + 1) & 2) - 1) * size;
                double ru = u * cosRoll - v * sinRoll;
                double rv = v * cosRoll + u * sinRoll;
                double dy = ru * sinPitch;
                double dHoriz = -ru * cosPitch;
                double dx = dHoriz * sinYaw - rv * cosYaw;
                double dz = rv * sinYaw + dHoriz * cosYaw;
                tmp[out++] = (float) (sx + dx);
                tmp[out++] = (float) (sy + dy);
                tmp[out++] = (float) (sz + dz);
            }
        }
        float[] result = new float[out];
        System.arraycopy(tmp, 0, result, 0, out);
        return result;
    }

    static float celestialBodyOpacity(float verticalDirection) {
        float t = UpstreamSkyLights.clamp01(
                (verticalDirection - CELESTIAL_HORIZON_FADE_MIN_HEIGHT) / (0.0f - CELESTIAL_HORIZON_FADE_MIN_HEIGHT));
        return t * t * (3.0f - 2.0f * t);
    }

    static void updateCelestialTransform(Transform transform, float camX, float camY, float camZ,
            float dx, float dy, float dz, float halfSize) {
        float invLen = 1.0f / (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        dx *= invLen;
        dy *= invLen;
        dz *= invLen;
        float rx = dz;
        float rz = -dx;
        float rLenSq = rx * rx + rz * rz;
        if (rLenSq < 1.0e-8f) {
            rx = 1.0f;
            rz = 0.0f;
        } else {
            float invR = 1.0f / (float) Math.sqrt(rLenSq);
            rx *= invR;
            rz *= invR;
        }
        float ux = dy * rz;
        float uy = dz * rx - dx * rz;
        float uz = -dy * rx;

        transform.matrix[0] = rx * halfSize;
        transform.matrix[1] = ux * halfSize;
        transform.matrix[2] = dx;
        transform.matrix[3] = camX + dx * CELESTIAL_DISTANCE;
        transform.matrix[4] = 0.0f;
        transform.matrix[5] = uy * halfSize;
        transform.matrix[6] = dy;
        transform.matrix[7] = camY + dy * CELESTIAL_DISTANCE;
        transform.matrix[8] = rz * halfSize;
        transform.matrix[9] = uz * halfSize;
        transform.matrix[10] = dz;
        transform.matrix[11] = camZ + dz * CELESTIAL_DISTANCE;
    }

    static void updateStarTransform(Transform transform, float camX, float camY, float camZ, float skyAngle) {
        Quaternionf rotation = new Quaternionf()
                .rotateX((float) UpstreamSkyLights.SUN_PATH_ROTATION_RAD)
                .rotateY(-(float) Math.PI / 2.0f)
                .rotateX(skyAngle * (float) (Math.PI * 2.0));
        Transform rotated = Transform.fromTRS(camX, camY, camZ, rotation, STAR_DISTANCE_SCALE);
        System.arraycopy(rotated.matrix, 0, transform.matrix, 0, transform.matrix.length);
    }

    private static InstanceInfoBlendEXT createCelestialBlend() {
        InstanceInfoBlendEXT ext = InstanceInfoBlendEXT.textureTimesVertexColorAlphaTest(1);
        ext.alphaBlendEnabled = 1;
        ext.srcColorBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
        ext.dstColorBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
        ext.srcAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ZERO;
        ext.dstAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
        return ext;
    }

    private void releaseAssets() {
        if (blendPNext != 0) {
            blend.freeNative();
            blendPNext = 0;
        }
        destroyMesh(sunMesh);
        sunMesh = 0;
        destroyMesh(roundSunMesh);
        roundSunMesh = 0;
        destroyMesh(meteorMesh);
        meteorMesh = 0;
        destroyMesh(earthMesh);
        earthMesh = 0;
        destroyMesh(auroraMesh);
        auroraMesh = 0;
        for (int i = 0; i < moonMeshes.length; i++) {
            destroyMesh(moonMeshes[i]);
            moonMeshes[i] = 0;
        }
        destroyMesh(starMesh);
        starMesh = 0;
        destroyMaterial(sunMaterial);
        sunMaterial = 0;
        destroyMaterial(roundSunMaterial);
        roundSunMaterial = 0;
        destroyMaterial(meteorMaterial);
        meteorMaterial = 0;
        destroyMaterial(earthMaterial);
        earthMaterial = 0;
        destroyMaterial(auroraMaterial);
        auroraMaterial = 0;
        destroyMaterial(moonMaterial);
        moonMaterial = 0;
        destroyMaterial(starMaterial);
        starMaterial = 0;
        destroyTexture(sunTexture);
        sunTexture = 0;
        destroyTexture(roundSunTexture);
        roundSunTexture = 0;
        destroyTexture(meteorTexture);
        meteorTexture = 0;
        destroyTexture(earthTexture);
        earthTexture = 0;
        destroyTexture(auroraTexture);
        auroraTexture = 0;
        destroyTexture(moonTexture);
        moonTexture = 0;
        if (roundSunScratch != null) {
            MemoryUtil.memFree(roundSunScratch);
            roundSunScratch = null;
        }
        uploadedRoundSunColor[0] = uploadedRoundSunColor[1] = uploadedRoundSunColor[2] = -1f;
        lastSunOpacity = -1.0f;
        lastRoundSunOpacity = -1.0f;
        lastMoonOpacity = -1.0f;
        lastStarOpacity = -1.0f;
        lastMeteorBrightness = -1.0f;
        meteors.reset();
    }

    private void destroyMesh(long handle) {
        if (handle == 0) return;
        try { api.destroyMesh(handle); } catch (RuntimeException ignored) {}
    }

    private void destroyMaterial(long handle) {
        if (handle == 0) return;
        try { api.destroyMaterial(handle); } catch (RuntimeException ignored) {}
    }

    private void destroyTexture(long handle) {
        if (handle == 0) return;
        try { api.destroyTexture(handle); } catch (RuntimeException ignored) {}
    }
}
