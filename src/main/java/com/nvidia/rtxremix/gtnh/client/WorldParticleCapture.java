package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.ParticleQuadWriter;
import com.nvidia.rtxremix.core.ParticleTintPolicy;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixParticleBatch;
import com.nvidia.rtxremix.core.RemixParticleBatch.Sheet;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.mixin.EffectRendererAccessor;
import com.nvidia.rtxremix.gtnh.mixin.EntityFXAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.EffectRenderer;
import net.minecraft.client.particle.EntityFX;
import net.minecraft.client.particle.EntityRainFX;
import net.minecraft.client.particle.EntitySmokeFX;
import net.minecraft.client.renderer.ActiveRenderInfo;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.entity.Entity;
import net.minecraft.util.IIcon;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Captures vanilla and standard-quad 1.7.10 {@link EntityFX} particles from
 * {@link EffectRenderer} layers 0–2 into RTX Remix dynamic particle buckets while
 * preserving custom-rendered modded particles on the host raster path.
 */
@Lwjgl3Aware
final class WorldParticleCapture implements AutoCloseable {
    private static final ResourceLocation PARTICLE_TEXTURES = new ResourceLocation("textures/particle/particles.png");
    private static final double DEFAULT_MAX_DISTANCE = 96.0;
    private static final double MAX_DISTANCE_SQ = DEFAULT_MAX_DISTANCE * DEFAULT_MAX_DISTANCE;
    private static final float EMISSIVE_INTENSITY = 40.0f;
    private static final int PARTICLE_GRID = 16;
    private static final int FLAME_TILE_X = 0;
    private static final int FLAME_TILE_Y = 3;
    private static final int LAVA_TILE_X = 1;
    private static final int LAVA_TILE_Y = 3;
    private static final AtomicLong NEXT_HASH = new AtomicLong(1L << 53);

    private static final ClassValue<Boolean> STANDARD_RENDER_PARTICLE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return hasStandardRenderParticle(type);
        }
    };

    private final RendererScene scene;
    private final RemixParticleBatch batch;
    private final Supplier<Material> blockAtlasMaterialSupplier;
    private final LongSupplier itemAtlasAlbedoSupplier;
    private final ParticleQuadCollector collector = new ParticleQuadCollector();
    @SuppressWarnings("unchecked")
    private final List<EntityFX>[] hostFallbacks = new List[] {
            new ArrayList<>(32), new ArrayList<>(32), new ArrayList<>(32)
    };

    private long particleAlbedoTex;
    private long particleEmissiveTex;
    private Material particleMaterial;
    private Material terrainMaterial;
    private Material itemMaterial;
    private long cachedItemAlbedo;
    private boolean particleMaterialFailed;
    private boolean loggedSubmission;
    private boolean suppressRainSplashes;
    private int lastCapturedCount;
    private int lastHostFallbackCount;

    WorldParticleCapture(MeshUploader uploader, RendererScene scene,
            Supplier<Material> blockAtlasMaterialSupplier,
            LongSupplier itemAtlasAlbedoSupplier) {
        this.scene = scene;
        this.blockAtlasMaterialSupplier = blockAtlasMaterialSupplier;
        this.itemAtlasAlbedoSupplier = itemAtlasAlbedoSupplier;
        this.batch = new RemixParticleBatch(uploader, scene.entities(), MemoryUtil::memAlloc, MemoryUtil::memFree);
    }

    void setSuppressRainSplashes(boolean suppress) {
        this.suppressRainSplashes = suppress;
    }

    static boolean isCaptureEligible(EntityFX fx) {
        if (fx == null || fx.isDead) return false;
        return STANDARD_RENDER_PARTICLE.get(fx.getClass());
    }

    static boolean hasStandardRenderParticle(Class<?> type) {
        for (Class<?> current = type; current != null && EntityFX.class.isAssignableFrom(current);
                current = current.getSuperclass()) {
            Method method = findRenderParticle(current);
            if (method != null) {
                Package pkg = current.getPackage();
                return pkg != null && "net.minecraft.client.particle".equals(pkg.getName());
            }
        }
        return false;
    }

    private static Method findRenderParticle(Class<?> type) {
        try {
            return type.getDeclaredMethod("renderParticle",
                    Tessellator.class, float.class, float.class, float.class, float.class, float.class, float.class);
        } catch (NoSuchMethodException ignored) {
            try {
                return type.getDeclaredMethod("func_70539_a",
                        Tessellator.class, float.class, float.class, float.class, float.class, float.class, float.class);
            } catch (NoSuchMethodException ignoredSrg) {
                return null;
            }
        }
    }

    static boolean isGrayscaleSoot(EntityFX fx, float r, float g, float b) {
        if (!(fx instanceof EntitySmokeFX)) return false;
        return Math.abs(r - g) < 0.02f && Math.abs(g - b) < 0.02f;
    }

    void captureAndRenderHostFallback(EffectRenderer renderer, Entity viewer, float partialTicks,
            SceneCamera camera, Runnable runHost) {
        List[] layers = ((EffectRendererAccessor) renderer).remixGtnh$fxLayers();
        if (layers == null || layers.length < 3) {
            runHost.run();
            return;
        }
        boolean anyParticles = false;
        for (int i = 0; i < 3; i++) {
            if (layers[i] != null && !layers[i].isEmpty()) {
                anyParticles = true;
                break;
            }
        }
        if (!anyParticles) {
            batch.discardCapture();
            lastCapturedCount = 0;
            lastHostFallbackCount = 0;
            return;
        }

        double interpX = viewer.lastTickPosX + (viewer.posX - viewer.lastTickPosX) * partialTicks;
        double interpY = viewer.lastTickPosY + (viewer.posY - viewer.lastTickPosY) * partialTicks;
        double interpZ = viewer.lastTickPosZ + (viewer.posZ - viewer.lastTickPosZ) * partialTicks;
        EntityFX.interpPosX = interpX;
        EntityFX.interpPosY = interpY;
        EntityFX.interpPosZ = interpZ;

        float rotX = ActiveRenderInfo.rotationX;
        float rotZ = ActiveRenderInfo.rotationZ;
        float rotYZ = ActiveRenderInfo.rotationYZ;
        float rotXY = ActiveRenderInfo.rotationXY;
        float rotXZ = ActiveRenderInfo.rotationXZ;

        var params = camera.parameters();
        float nx = -params.forward.x;
        float ny = -params.forward.y;
        float nz = -params.forward.z;
        int originX = camera.originX();
        int originZ = camera.originZ();
        double offsetX = interpX - originX;
        double offsetY = interpY;
        double offsetZ = interpZ - originZ;

        batch.beginCapture(originX, originZ);
        int captured = 0;
        int fallbacks = 0;
        for (int layer = 0; layer < 3; layer++) {
            hostFallbacks[layer].clear();
            List<?> source = layers[layer];
            if (source == null || source.isEmpty()) continue;
            Sheet sheet = sheetForLayer(layer);
            boolean sheetReady = canUseSheet(sheet);
            for (int j = 0, n = source.size(); j < n; j++) {
                Object entry = source.get(j);
                if (!(entry instanceof EntityFX fx) || fx.isDead) continue;
                if (suppressRainSplashes && fx instanceof EntityRainFX) continue;
                if (!sheetReady || !isCaptureEligible(fx)) {
                    hostFallbacks[layer].add(fx);
                    fallbacks++;
                    continue;
                }
                double dx = fx.posX - interpX;
                double dy = fx.posY - interpY;
                double dz = fx.posZ - interpZ;
                if (dx * dx + dy * dy + dz * dz > MAX_DISTANCE_SQ) continue;

                collector.beginParticle();
                boolean failed = false;
                try {
                    fx.renderParticle(collector, partialTicks, rotX, rotXZ, rotZ, rotYZ, rotXY);
                } catch (RuntimeException | LinkageError error) {
                    failed = true;
                }
                if (failed || collector.aborted || collector.vertexCount % 4 != 0) {
                    hostFallbacks[layer].add(fx);
                    fallbacks++;
                    continue;
                }
                if (collector.vertexCount == 0) continue;

                int boundsMin = 0;
                int boundsMax = 0;
                IIcon icon = ((EntityFXAccessor) fx).remixGtnh$particleIcon();
                if (icon != null) {
                    boundsMin = ParticleQuadWriter.packBoundsMin(
                            icon.getMinU(), icon.getMinV(), icon.getMaxU(), icon.getMaxV());
                    boundsMax = ParticleQuadWriter.packBoundsMax(
                            icon.getMinU(), icon.getMinV(), icon.getMaxU(), icon.getMaxV());
                } else if (layer == 0) {
                    int tx = ((EntityFXAccessor) fx).remixGtnh$textureIndexX();
                    int ty = ((EntityFXAccessor) fx).remixGtnh$textureIndexY();
                    float u0 = tx / 16f;
                    float v0 = ty / 16f;
                    float u1 = (tx + 1) / 16f;
                    float v1 = (ty + 1) / 16f;
                    boundsMin = ParticleQuadWriter.packBoundsMin(u0, v0, u1, v1);
                    boundsMax = ParticleQuadWriter.packBoundsMax(u0, v0, u1, v1);
                }

                boolean soot = isGrayscaleSoot(fx, collector.lastR, collector.lastG, collector.lastB);
                int sootColor = soot ? ParticleQuadWriter.packColor(
                        ParticleTintPolicy.SOOT_GREY, ParticleTintPolicy.SOOT_GREY,
                        ParticleTintPolicy.SOOT_GREY, collector.lastA) : 0;

                boolean overflowed = false;
                for (int v = 0; v < collector.vertexCount; v += 4) {
                    int qBoundsMin = boundsMin;
                    int qBoundsMax = boundsMax;
                    if (qBoundsMin == 0 && qBoundsMax == 0) {
                        float minU = Math.min(Math.min(collector.u[v], collector.u[v + 1]),
                                Math.min(collector.u[v + 2], collector.u[v + 3]));
                        float maxU = Math.max(Math.max(collector.u[v], collector.u[v + 1]),
                                Math.max(collector.u[v + 2], collector.u[v + 3]));
                        float minV = Math.min(Math.min(collector.v[v], collector.v[v + 1]),
                                Math.min(collector.v[v + 2], collector.v[v + 3]));
                        float maxV = Math.max(Math.max(collector.v[v], collector.v[v + 1]),
                                Math.max(collector.v[v + 2], collector.v[v + 3]));
                        qBoundsMin = ParticleQuadWriter.packBoundsMin(minU, minV, maxU, maxV);
                        qBoundsMax = ParticleQuadWriter.packBoundsMax(minU, minV, maxU, maxV);
                    }
                    int color = soot ? sootColor : collector.color[v];
                    boolean added = batch.addQuad(
                            sheet,
                            collector.x[v] + offsetX, collector.y[v] + offsetY, collector.z[v] + offsetZ,
                            collector.u[v], collector.v[v],
                            collector.x[v + 1] + offsetX, collector.y[v + 1] + offsetY, collector.z[v + 1] + offsetZ,
                            collector.u[v + 1], collector.v[v + 1],
                            collector.x[v + 2] + offsetX, collector.y[v + 2] + offsetY, collector.z[v + 2] + offsetZ,
                            collector.u[v + 2], collector.v[v + 2],
                            collector.x[v + 3] + offsetX, collector.y[v + 3] + offsetY, collector.z[v + 3] + offsetZ,
                            collector.u[v + 3], collector.v[v + 3],
                            nx, ny, nz,
                            color, qBoundsMin, qBoundsMax);
                    if (!added) {
                        overflowed = true;
                        break;
                    }
                    captured++;
                }
                if (overflowed) {
                    hostFallbacks[layer].add(fx);
                    fallbacks++;
                }
            }
        }
        lastCapturedCount = captured;
        lastHostFallbackCount = fallbacks;

        if (fallbacks == 0) return;

        // Render only uncaptured custom mod particles via the original host path.
        List saved0 = layers[0], saved1 = layers[1], saved2 = layers[2];
        layers[0] = hostFallbacks[0];
        layers[1] = hostFallbacks[1];
        layers[2] = hostFallbacks[2];
        try {
            runHost.run();
        } finally {
            layers[0] = saved0;
            layers[1] = saved1;
            layers[2] = saved2;
            hostFallbacks[0].clear();
            hostFallbacks[1].clear();
            hostFallbacks[2].clear();
        }
    }

    int publish(int originX, int originZ) {
        int submitted = batch.publish(originX, originZ, this::resolveMaterial);
        if (submitted != 0 && !loggedSubmission) {
            RemixClient.LOG.info("RTX Remix submitted {} native particles ({} buckets).",
                    submitted, batch.lastSubmittedBuckets());
            loggedSubmission = true;
        }
        return submitted;
    }

    int lastCapturedCount() { return lastCapturedCount; }
    int lastHostFallbackCount() { return lastHostFallbackCount; }
    int lastSubmittedCount() { return batch.lastSubmittedQuads(); }
    Material particleMaterial() { return ensureParticleMaterial(); }

    void discardCapture() {
        batch.discardCapture();
        lastCapturedCount = 0;
        lastHostFallbackCount = 0;
    }

    void clearWorld() {
        batch.clearWorld();
        lastCapturedCount = 0;
        lastHostFallbackCount = 0;
    }

    void releaseTextures() {
        batch.forgetMeshes();
        particleMaterial = null;
        terrainMaterial = null;
        itemMaterial = null;
        cachedItemAlbedo = 0;
        particleMaterialFailed = false;
        long albedo = particleAlbedoTex;
        long emissive = particleEmissiveTex;
        particleAlbedoTex = 0;
        particleEmissiveTex = 0;
        SceneCleanup.runAll(
                () -> { if (albedo != 0) scene.textures().destroy(albedo); },
                () -> { if (emissive != 0) scene.textures().destroy(emissive); });
    }

    @Override
    public void close() {
        batch.close();
    }

    private static Sheet sheetForLayer(int layer) {
        return switch (layer) {
            case 1 -> Sheet.TERRAIN;
            case 2 -> Sheet.ITEM;
            default -> Sheet.PARTICLE;
        };
    }

    private boolean canUseSheet(Sheet sheet) {
        return resolveMaterial(sheet) != null;
    }

    private Material resolveMaterial(Sheet sheet) {
        return switch (sheet) {
            case PARTICLE -> ensureParticleMaterial();
            case TERRAIN -> {
                if (terrainMaterial == null) terrainMaterial = blockAtlasMaterialSupplier.get();
                yield terrainMaterial;
            }
            case ITEM -> ensureItemMaterial();
        };
    }

    private Material ensureItemMaterial() {
        long albedo = itemAtlasAlbedoSupplier.getAsLong();
        if (albedo == 0) return null;
        if (itemMaterial != null && cachedItemAlbedo == albedo) return itemMaterial;
        cachedItemAlbedo = albedo;
        var opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(1f, 1f, 1f)
                .roughnessConstant(0.75f)
                .metallicConstant(0f)
                .useDrawCallAlphaState(false)
                .alphaTestType(4)
                .alphaReferenceValue(128)
                .build();
        itemMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                .hash(NEXT_HASH.getAndIncrement())
                .albedoTexture(albedo)
                .filterMode(0)
                .opaqueExt(opaque)
                .build());
        return itemMaterial;
    }

    private Material ensureParticleMaterial() {
        if (particleMaterial != null) return particleMaterial;
        if (particleMaterialFailed) return null;
        try {
            var manager = Minecraft.getMinecraft().getTextureManager();
            var texObj = manager.getTexture(PARTICLE_TEXTURES);
            if (texObj == null) {
                manager.bindTexture(PARTICLE_TEXTURES);
                texObj = manager.getTexture(PARTICLE_TEXTURES);
            }
            if (texObj == null) return null;
            int glTex = texObj.getGlTextureId();
            if (!glIsTexture(glTex)) return null;
            int width = glGetTextureLevelParameteri(glTex, 0, GL_TEXTURE_WIDTH);
            int height = glGetTextureLevelParameteri(glTex, 0, GL_TEXTURE_HEIGHT);
            if (width <= 0 || height <= 0 || width > 4096 || height > 4096) return null;
            int bytes = width * height * 4;
            ByteBuffer pixels = MemoryUtil.memAlloc(bytes);
            ByteBuffer emissive = MemoryUtil.memAlloc(bytes);
            try {
                readGlTextureRgba(glTex, pixels);
                boolean hasEmissive = buildProceduralParticleEmission(pixels, emissive, width, height);
                int albedoFormat = RemixClient.angelicaLoaded() ? TextureFormat.RGBA8_UNORM : TextureFormat.RGBA8_SRGB;
                particleAlbedoTex = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                        .hash(NEXT_HASH.getAndIncrement())
                        .size(width, height)
                        .format(albedoFormat)
                        .purpose(TexturePurpose.COLOR)
                        .pixelData(pixels)
                        .build());
                if (hasEmissive) {
                    particleEmissiveTex = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                            .hash(NEXT_HASH.getAndIncrement())
                            .size(width, height)
                            .format(TextureFormat.RGBA8_UNORM)
                            .purpose(TexturePurpose.COLOR)
                            .pixelData(emissive)
                            .build());
                }
            } finally {
                MemoryUtil.memFree(pixels);
                MemoryUtil.memFree(emissive);
            }
            var opaque = MaterialInfoOpaqueEXT.builder()
                    .albedoConstant(1f, 1f, 1f)
                    .roughnessConstant(1.0f)
                    .metallicConstant(0f)
                    .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                    .useDrawCallAlphaState(false)
                    .alphaTestType(4)
                    .alphaReferenceValue(10)
                    .build();
            var builder = MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(particleAlbedoTex)
                    .filterMode(0)
                    .opaqueExt(opaque);
            if (particleEmissiveTex != 0) {
                builder.emissiveTexture(particleEmissiveTex).emissiveIntensity(EMISSIVE_INTENSITY);
            }
            particleMaterial = scene.entityMaterials().create(builder.build());
            RemixClient.LOG.info("RTX Remix uploaded particle sheet ({}x{}, emissive={}).",
                    width, height, particleEmissiveTex != 0);
            return particleMaterial;
        } catch (RuntimeException | LinkageError error) {
            particleMaterialFailed = true;
            RemixClient.LOG.warn("RTX Remix particle sheet upload unavailable. Keeping host particles.", error);
            return null;
        }
    }

    /**
     * Synthesizes an emissive atlas for the 16x16 particle grid on known fire/lava
     * cells ({@code index 48 = flame}, {@code index 49 = lava ember}) so flames and
     * lava pops glow in dark rooms and reflections without affecting smoke/water.
     */
    static boolean buildProceduralParticleEmission(ByteBuffer albedoRgba, ByteBuffer emissiveOut,
            int width, int height) {
        int bytes = width * height * 4;
        for (int i = 0; i < bytes; i++) emissiveOut.put(i, (byte) 0);
        if (width < PARTICLE_GRID || height < PARTICLE_GRID) return false;
        int cellW = width / PARTICLE_GRID;
        int cellH = height / PARTICLE_GRID;
        boolean wrote = fillEmissiveCell(albedoRgba, emissiveOut, width, FLAME_TILE_X * cellW, FLAME_TILE_Y * cellH, cellW, cellH);
        wrote |= fillEmissiveCell(albedoRgba, emissiveOut, width, LAVA_TILE_X * cellW, LAVA_TILE_Y * cellH, cellW, cellH);
        emissiveOut.position(0).limit(bytes);
        return wrote;
    }

    private static boolean fillEmissiveCell(ByteBuffer albedo, ByteBuffer emissive,
            int atlasWidth, int originX, int originY, int cellW, int cellH) {
        boolean wrote = false;
        for (int dy = 0; dy < cellH; dy++) {
            int row = (originY + dy) * atlasWidth;
            for (int dx = 0; dx < cellW; dx++) {
                int idx = (row + originX + dx) * 4;
                int a = albedo.get(idx + 3) & 0xFF;
                if (a <= 16) continue;
                int r = albedo.get(idx) & 0xFF;
                int g = albedo.get(idx + 1) & 0xFF;
                int b = albedo.get(idx + 2) & 0xFF;
                int peak = Math.max(r, Math.max(g, b));
                if (peak < 32) continue;
                emissive.put(idx, (byte) r);
                emissive.put(idx + 1, (byte) g);
                emissive.put(idx + 2, (byte) b);
                emissive.put(idx + 3, (byte) a);
                wrote = true;
            }
        }
        return wrote;
    }

    private static void readGlTextureRgba(int glTexture, ByteBuffer pixels) {
        int packBuffer = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        int alignment = glGetInteger(GL_PACK_ALIGNMENT);
        int rowLength = glGetInteger(GL_PACK_ROW_LENGTH);
        int skipRows = glGetInteger(GL_PACK_SKIP_ROWS);
        int skipPixels = glGetInteger(GL_PACK_SKIP_PIXELS);
        try {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            glPixelStorei(GL_PACK_ALIGNMENT, 1);
            glPixelStorei(GL_PACK_ROW_LENGTH, 0);
            glPixelStorei(GL_PACK_SKIP_ROWS, 0);
            glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
            glGetTextureImage(glTexture, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            pixels.position(0);
        } finally {
            glPixelStorei(GL_PACK_ALIGNMENT, alignment);
            glPixelStorei(GL_PACK_ROW_LENGTH, rowLength);
            glPixelStorei(GL_PACK_SKIP_ROWS, skipRows);
            glPixelStorei(GL_PACK_SKIP_PIXELS, skipPixels);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer);
        }
    }

    /**
     * Pure-CPU {@link Tessellator} subclass used solely to read vertices emitted by
     * standard {@link EntityFX#renderParticle} without touching OpenGL or the global
     * {@link Tessellator#instance}.
     */
    static final class ParticleQuadCollector extends Tessellator {
        private static final int MAX_VERTICES_PER_PARTICLE = 64;
        final double[] x = new double[MAX_VERTICES_PER_PARTICLE];
        final double[] y = new double[MAX_VERTICES_PER_PARTICLE];
        final double[] z = new double[MAX_VERTICES_PER_PARTICLE];
        final float[] u = new float[MAX_VERTICES_PER_PARTICLE];
        final float[] v = new float[MAX_VERTICES_PER_PARTICLE];
        final int[] color = new int[MAX_VERTICES_PER_PARTICLE];
        int vertexCount;
        boolean aborted;
        float lastR = 1f, lastG = 1f, lastB = 1f, lastA = 1f;
        private int currentColor = 0xFFFFFFFF;
        private float currentU, currentV;
        private double transX, transY, transZ;

        ParticleQuadCollector() {
            super();
        }

        void beginParticle() {
            vertexCount = 0;
            aborted = false;
            lastR = 1f;
            lastG = 1f;
            lastB = 1f;
            lastA = 1f;
            currentColor = 0xFFFFFFFF;
            currentU = 0f;
            currentV = 0f;
            transX = 0.0;
            transY = 0.0;
            transZ = 0.0;
        }

        @Override
        public void setTranslation(double x, double y, double z) {
            transX = x;
            transY = y;
            transZ = z;
        }

        @Override
        public void addTranslation(float x, float y, float z) {
            transX += x;
            transY += y;
            transZ += z;
        }

        @Override
        public void disableColor() {}

        @Override
        public void startDrawingQuads() {
            startDrawing(GL_QUADS);
        }

        @Override
        public void startDrawing(int mode) {
            if (mode != GL_QUADS) aborted = true;
        }

        @Override
        public int draw() {
            aborted = true;
            return 0;
        }

        @Override
        public void setBrightness(int brightness) {}

        @Override
        public void setNormal(float nx, float ny, float nz) {}

        @Override
        public void setTextureUV(double uCoord, double vCoord) {
            currentU = (float) uCoord;
            currentV = (float) vCoord;
        }

        @Override
        public void setColorOpaque_F(float r, float g, float b) {
            setColorRGBA_F(r, g, b, 1f);
        }

        @Override
        public void setColorRGBA_F(float r, float g, float b, float a) {
            lastR = clamp01(r);
            lastG = clamp01(g);
            lastB = clamp01(b);
            lastA = clamp01(a);
            currentColor = ParticleQuadWriter.packColor(lastR, lastG, lastB, lastA);
        }

        @Override
        public void setColorOpaque(int r, int g, int b) {
            setColorRGBA(r, g, b, 255);
        }

        @Override
        public void setColorRGBA(int r, int g, int b, int a) {
            setColorRGBA_F(r / 255f, g / 255f, b / 255f, a / 255f);
        }

        @Override
        public void setColorOpaque_I(int rgb) {
            setColorRGBA((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, 255);
        }

        @Override
        public void setColorRGBA_I(int rgb, int a) {
            setColorRGBA((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, a);
        }

        @Override
        public void addVertexWithUV(double vx, double vy, double vz, double uCoord, double vCoord) {
            currentU = (float) uCoord;
            currentV = (float) vCoord;
            addVertex(vx, vy, vz);
        }

        @Override
        public void addVertex(double vx, double vy, double vz) {
            if (aborted) return;
            if (vertexCount >= MAX_VERTICES_PER_PARTICLE
                    || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)
                    || !Float.isFinite(currentU) || !Float.isFinite(currentV)) {
                aborted = true;
                return;
            }
            int i = vertexCount++;
            x[i] = vx + transX;
            y[i] = vy + transY;
            z[i] = vz + transZ;
            u[i] = currentU;
            v[i] = currentV;
            color[i] = currentColor;
        }

        private static float clamp01(float value) {
            return Math.max(0f, Math.min(1f, value));
        }
    }
}
