/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.EndPortalSurfaceBaker;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.tileentity.TileEntityEndPortal;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;

import static org.lwjgl.opengl.GL45C.*;

/**
 * Native RTX End Portal pass: asynchronously bakes the 15-layer seamless
 * starfield tile from the active resource pack's {@code end_sky.png} and
 * {@code end_portal.png}, uploads it as a pure-emissive dark surface
 * (matching upstream commit {@code 0dcc57a}), submits all visible End Portal
 * top faces with world-projected continuous UVs, and supplies instanced depth
 * geometry so {@link TerrainComposite} grants RTX 100% pixel ownership.
 */
@Lwjgl3Aware
final class EndPortalPass implements AutoCloseable {
    private static final ResourceLocation SKY_TEXTURE =
            new ResourceLocation("textures/environment/end_sky.png");
    private static final ResourceLocation PORTAL_TEXTURE =
            new ResourceLocation("textures/entity/end_portal.png");
    private static final float PORTAL_SURFACE_Y = 0.75f;
    private static final int WHITE_COLOR = 0xFFFFFFFF;
    private static final int MAX_PORTAL_BLOCKS = 1024;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x2000L);
    private static final DepthBounds UNIT_PORTAL_BOUNDS =
            new DepthBounds(0f, PORTAL_SURFACE_Y, 0f, 1f, PORTAL_SURFACE_Y, 1f);

    private final MeshUploader uploader;
    private final RendererScene scene;
    private final Transform transform = new Transform();
    private final Matrix4f depthModel = new Matrix4f();
    private final Matrix4f depthClip = new Matrix4f();

    private final int[] pendingX = new int[MAX_PORTAL_BLOCKS];
    private final int[] pendingY = new int[MAX_PORTAL_BLOCKS];
    private final int[] pendingZ = new int[MAX_PORTAL_BLOCKS];
    private int pendingCount;

    private final int[] submittedX = new int[MAX_PORTAL_BLOCKS];
    private final int[] submittedY = new int[MAX_PORTAL_BLOCKS];
    private final int[] submittedZ = new int[MAX_PORTAL_BLOCKS];
    private int submittedCount;
    private int meshAnchorX;
    private int meshAnchorZ;

    private CompletableFuture<byte[]> bakeTask;
    private long albedoTexture;
    private long emissiveTexture;
    private Material portalMaterial;
    private boolean bakeFailed;
    private Mesh cachedMesh;
    private long cachedLayoutHash;
    private int cachedBlockCount;
    private int depthVbo;
    private int lastSubmittedQuads;
    private boolean loggedSubmission;

    EndPortalPass(MeshUploader uploader, RendererScene scene) {
        this.uploader = uploader;
        this.scene = scene;
        transform.setIdentity();
    }

    void beginFrame() {
        pendingCount = 0;
    }

    /**
     * Records a visible {@link TileEntityEndPortal}. Returns {@code true} when
     * the baked native RTX material is ready and the host {@code RenderEndPortal}
     * draw should be suppressed; returns {@code false} while baking asynchronously
     * so host rendering provides an automatic fallback.
     */
    boolean capture(TileEntityEndPortal tile) {
        if (tile == null || bakeFailed) return false;
        if (!ensureMaterialReady()) return false;
        if (pendingCount >= MAX_PORTAL_BLOCKS) return false;
        int x = tile.xCoord;
        int y = tile.yCoord;
        int z = tile.zCoord;
        for (int i = 0; i < pendingCount; i++) {
            if (pendingX[i] == x && pendingY[i] == y && pendingZ[i] == z) return true;
        }
        pendingX[pendingCount] = x;
        pendingY[pendingCount] = y;
        pendingZ[pendingCount] = z;
        pendingCount++;
        return true;
    }

    int publish(World world, int originX, int originZ) {
        lastSubmittedQuads = 0;
        submittedCount = 0;
        int count = pendingCount;
        pendingCount = 0;
        if (count == 0 || world == null || portalMaterial == null) {
            retireMesh();
            return 0;
        }

        System.arraycopy(pendingX, 0, submittedX, 0, count);
        System.arraycopy(pendingY, 0, submittedY, 0, count);
        System.arraycopy(pendingZ, 0, submittedZ, 0, count);
        submittedCount = count;

        long layoutHash = computeLayoutHash(submittedX, submittedY, submittedZ, count);
        if (cachedMesh == null || !cachedMesh.available()
                || cachedBlockCount != count || cachedLayoutHash != layoutHash) {
            meshAnchorX = submittedX[0];
            meshAnchorZ = submittedZ[0];
            Mesh next = buildPortalMesh(count, meshAnchorX, meshAnchorZ);
            if (next == null) {
                submittedCount = 0;
                retireMesh();
                return 0;
            }
            retireMesh();
            cachedMesh = next;
            cachedLayoutHash = layoutHash;
            cachedBlockCount = count;
        }

        transform.setIdentity();
        transform.matrix[3] = (float) (meshAnchorX - originX);
        transform.matrix[11] = (float) (meshAnchorZ - originZ);
        cachedMesh.drawDoubleSided(transform, 0, 0L);
        lastSubmittedQuads = count;
        if (!loggedSubmission) {
            RemixClient.LOG.info("RTX Remix submitted native baked End Portal starfield ({} portal blocks).", count);
            loggedSubmission = true;
        }
        return count;
    }

    void collectSubmittedDepth(GeometryDepthMask.ShapeBatch shapes, SceneCamera camera) {
        if (submittedCount == 0 || camera == null) return;
        int vbo = ensureDepthVbo();
        if (vbo == 0) return;
        int originX = camera.originX();
        int originZ = camera.originZ();
        for (int i = 0; i < submittedCount; i++) {
            depthModel.translation(submittedX[i] - originX, submittedY[i], submittedZ[i] - originZ);
            camera.modelToRaster(depthModel, originX, originZ, depthClip);
            if (GeometryDepthMask.boxInClipFrustum(depthClip, UNIT_PORTAL_BOUNDS)) {
                shapes.add(this, vbo, 6, depthClip);
            }
        }
    }

    private Mesh buildPortalMesh(int count, int anchorX, int anchorZ) {
        int vertices = count * 4;
        var source = new MeshUploader.Source(vertices, false, MeshUploader.Topology.QUADS, output -> {
            for (int i = 0; i < count; i++) {
                int bx = submittedX[i];
                int by = submittedY[i];
                int bz = submittedZ[i];
                float x0 = bx - anchorX;
                float x1 = x0 + 1.0f;
                float y = by + PORTAL_SURFACE_Y;
                float z0 = bz - anchorZ;
                float z1 = z0 + 1.0f;
                float u0 = EndPortalSurfaceBaker.blockUvStart(bx);
                float u1 = u0 + EndPortalSurfaceBaker.UV_PER_BLOCK;
                float v0 = EndPortalSurfaceBaker.blockUvStart(bz);
                float v1 = v0 + EndPortalSurfaceBaker.UV_PER_BLOCK;

                // Top face (+Y normal), CCW when viewed from above (+Y).
                writeVertex(output, x0, y, z0, u0, v0);
                writeVertex(output, x0, y, z1, u0, v1);
                writeVertex(output, x1, y, z1, u1, v1);
                writeVertex(output, x1, y, z0, u1, v0);
            }
            output.flip();
            return new MeshUploader.WrittenSurface(vertices, portalMaterial);
        });
        return uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
    }

    private static void writeVertex(ByteBuffer out, float x, float y, float z, float u, float v) {
        int base = out.position();
        out.putFloat(base, x);
        out.putFloat(base + 4, y);
        out.putFloat(base + 8, z);
        out.putFloat(base + 12, 0.0f);
        out.putFloat(base + 16, 1.0f);
        out.putFloat(base + 20, 0.0f);
        out.putFloat(base + 24, u);
        out.putFloat(base + 28, v);
        out.putInt(base + 32, WHITE_COLOR);
        out.putInt(base + 36, 0);
        out.putInt(base + 40, 0);
        out.putInt(base + 44, 0);
        out.putInt(base + 48, 0);
        out.putInt(base + 52, 0);
        out.putInt(base + 56, 0);
        out.putInt(base + 60, 0);
        out.position(base + HardcodedVertex.STRIDE);
    }

    private boolean ensureMaterialReady() {
        if (portalMaterial != null) return true;
        if (bakeFailed) return false;
        if (bakeTask == null) {
            IResourceManager resources = Minecraft.getMinecraft().getResourceManager();
            if (resources == null) return false;
            try {
                // Read the tiny pack PNGs on the render thread (thread-safe with 1.7.10 ResourceManager),
                // then bake the 2048x2048 15-layer tile asynchronously off-thread.
                var sky = readResourceImage(resources, SKY_TEXTURE);
                var portal = readResourceImage(resources, PORTAL_TEXTURE);
                RemixClient.LOG.info("RTX Remix started async End Portal starfield bake (sky={}x{}, portal={}x{}).",
                        sky.width(), sky.height(), portal.width(), portal.height());
                bakeTask = CompletableFuture.supplyAsync(() -> EndPortalSurfaceBaker.bakeDesaturated(
                        sky, portal, EndPortalSurfaceBaker.PORTAL_LAYERS, EndPortalSurfaceBaker.TILE_SIZE));
            } catch (RuntimeException error) {
                bakeFailed = true;
                RemixClient.LOG.warn("RTX Remix could not read End Portal textures. Keeping host renderer.", error);
            }
            return false;
        }
        if (!bakeTask.isDone()) return false;
        byte[] rgba;
        try {
            rgba = bakeTask.get();
        } catch (ExecutionException | CompletionException error) {
            bakeFailed = true;
            bakeTask = null;
            RemixClient.LOG.warn("RTX Remix failed to bake End Portal starfield. Keeping host renderer.", error.getCause());
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
        bakeTask = null;
        if (rgba == null || rgba.length != EndPortalSurfaceBaker.TILE_SIZE * EndPortalSurfaceBaker.TILE_SIZE * 4) {
            bakeFailed = true;
            return false;
        }

        ByteBuffer blackPixel = MemoryUtil.memAlloc(4);
        ByteBuffer emissivePixels = MemoryUtil.memAlloc(rgba.length);
        try {
            blackPixel.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0xFF).flip();
            emissivePixels.put(rgba).flip();
            albedoTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(1, 1)
                    .format(TextureFormat.RGBA8_UNORM)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(blackPixel)
                    .build());
            emissiveTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(EndPortalSurfaceBaker.TILE_SIZE, EndPortalSurfaceBaker.TILE_SIZE)
                    .format(TextureFormat.RGBA8_UNORM)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(emissivePixels)
                    .build());
            var opaque = MaterialInfoOpaqueEXT.builder()
                    .albedoConstant(1f, 1f, 1f)
                    .roughnessConstant(1.0f)
                    .metallicConstant(1.0f)
                    .useDrawCallAlphaState(false)
                    .build();
            portalMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(albedoTexture)
                    .emissiveTexture(emissiveTexture)
                    .emissiveIntensity(EndPortalSurfaceBaker.EMISSIVE_INTENSITY)
                    .filterMode(0)
                    .opaqueExt(opaque)
                    .build());
            RemixClient.LOG.info("RTX Remix baked {}x{} 15-layer End Portal starfield texture.",
                    EndPortalSurfaceBaker.TILE_SIZE, EndPortalSurfaceBaker.TILE_SIZE);
            return true;
        } catch (RuntimeException | LinkageError error) {
            bakeFailed = true;
            releaseTextureHandles();
            RemixClient.LOG.warn("RTX Remix could not upload End Portal starfield material.", error);
            return false;
        } finally {
            MemoryUtil.memFree(blackPixel);
            MemoryUtil.memFree(emissivePixels);
        }
    }

    private static EndPortalSurfaceBaker.Image readResourceImage(IResourceManager resources, ResourceLocation id) {
        try (InputStream stream = resources.getResource(id).getInputStream()) {
            BufferedImage image = ImageIO.read(stream);
            if (image == null) throw new IllegalStateException("Unsupported image format for " + id);
            int width = image.getWidth();
            int height = image.getHeight();
            int[] argb = image.getRGB(0, 0, width, height, null, 0, width);
            for (int i = 0; i < argb.length; i++) {
                argb[i] &= 0x00FFFFFF;
            }
            return new EndPortalSurfaceBaker.Image(argb, width, height);
        } catch (IOException error) {
            throw new IllegalStateException("Could not read " + id, error);
        }
    }

    private int ensureDepthVbo() {
        if (depthVbo != 0) return depthVbo;
        int buffer = glCreateBuffers();
        if (buffer == 0) return 0;
        float[] tris = {
                0f, PORTAL_SURFACE_Y, 0f,
                0f, PORTAL_SURFACE_Y, 1f,
                1f, PORTAL_SURFACE_Y, 1f,
                0f, PORTAL_SURFACE_Y, 0f,
                1f, PORTAL_SURFACE_Y, 1f,
                1f, PORTAL_SURFACE_Y, 0f
        };
        FloatBuffer data = MemoryUtil.memAllocFloat(tris.length);
        try {
            data.put(tris).flip();
            glNamedBufferData(buffer, data, GL_STATIC_DRAW);
            depthVbo = buffer;
            return depthVbo;
        } catch (RuntimeException | LinkageError error) {
            glDeleteBuffers(buffer);
            throw error;
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    static long computeLayoutHash(int[] xs, int[] ys, int[] zs, int count) {
        long hash = 0x9E3779B97F4A7C15L ^ count;
        for (int i = 0; i < count; i++) {
            long packed = ((long) xs[i] * 73856093L) ^ ((long) ys[i] * 19349663L) ^ ((long) zs[i] * 83492791L);
            hash = Long.rotateLeft(hash ^ packed, 13) * 0xBF58476D1CE4E5B9L;
        }
        return hash;
    }

    private void retireMesh() {
        if (cachedMesh != null) {
            cachedMesh.retire();
            cachedMesh = null;
        }
        cachedLayoutHash = 0L;
        cachedBlockCount = 0;
    }

    private void releaseTextureHandles() {
        long albedo = albedoTexture;
        long emissive = emissiveTexture;
        albedoTexture = 0;
        emissiveTexture = 0;
        portalMaterial = null;
        SceneCleanup.runAll(
                () -> { if (albedo != 0) scene.textures().destroy(albedo); },
                () -> { if (emissive != 0) scene.textures().destroy(emissive); });
    }

    int lastSubmittedQuads() { return lastSubmittedQuads; }
    boolean materialReady() { return portalMaterial != null; }

    void discardCapture() {
        pendingCount = 0;
    }

    void clearWorld() {
        pendingCount = 0;
        submittedCount = 0;
        lastSubmittedQuads = 0;
        retireMesh();
    }

    void releaseTextures() {
        if (bakeTask != null) {
            bakeTask.cancel(true);
            bakeTask = null;
        }
        bakeFailed = false;
        cachedMesh = null;
        cachedLayoutHash = 0L;
        cachedBlockCount = 0;
        submittedCount = 0;
        releaseTextureHandles();
    }

    @Override
    public void close() {
        clearWorld();
        if (bakeTask != null) {
            bakeTask.cancel(true);
            bakeTask = null;
        }
        if (depthVbo != 0) {
            int buffer = depthVbo;
            depthVbo = 0;
            glDeleteBuffers(buffer);
        }
    }
}
