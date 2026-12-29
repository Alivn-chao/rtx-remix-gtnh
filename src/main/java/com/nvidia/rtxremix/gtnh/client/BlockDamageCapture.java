package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.mixin.RenderGlobalAccessor;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DestroyBlockProgress;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.IIcon;
import net.minecraft.world.World;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import static org.lwjgl.opengl.GL11.GL_QUADS;

/**
 * Captures 1.7.10 block-breaking crack overlays from {@link RenderGlobal#drawBlockDamageTexture}
 * and submits them natively into RTX as {@link InstanceCategoryBit#DECAL_STATIC} quads over the
 * block atlas, avoiding late-raster depth mismatch against refractive water and glass.
 */
@Lwjgl3Aware
final class BlockDamageCapture implements AutoCloseable {
    private static final int INTS_PER_VERTEX = 8;
    private static final int INTS_PER_QUAD = 32;
    private static final float CRACK_OPACITY = 0.85f;
    private static final int CRACK_COLOR = 0xFFFFFFFF;
    private static final long MATERIAL_HASH = (1L << 55) + 2L;
    private static final int MAX_CAPTURE_QUADS = 2048;

    private final MeshUploader uploader;
    private final RendererScene scene;
    private final LongSupplier blockAtlasAlbedoSupplier;
    private final Transform transform = new Transform();

    private ByteBuffer vertexBuffer;
    private int pendingQuads;
    private int captureOriginX;
    private int captureOriginZ;
    private long cachedAtlasAlbedo;
    private Material crackMaterial;
    private Mesh crackMesh;
    private int lastSubmittedQuads;

    BlockDamageCapture(MeshUploader uploader, RendererScene scene, LongSupplier blockAtlasAlbedoSupplier) {
        this.uploader = uploader;
        this.scene = scene;
        this.blockAtlasAlbedoSupplier = blockAtlasAlbedoSupplier;
    }

    void beginFrame() {
        pendingQuads = 0;
    }

    boolean capture(RenderGlobal renderGlobal, Tessellator tess, EntityLivingBase viewer,
            float partialTicks, SceneCamera camera) {
        pendingQuads = 0;
        var accessor = (RenderGlobalAccessor) renderGlobal;
        Map<?, ?> damagedBlocks = accessor.remixGtnh$damagedBlocks();
        if (damagedBlocks == null || damagedBlocks.isEmpty()) return false;
        IIcon[] icons = accessor.remixGtnh$destroyBlockIcons();
        var renderBlocks = accessor.remixGtnh$renderBlocksRg();
        World world = Minecraft.getMinecraft().theWorld;
        if (icons == null || icons.length == 0 || renderBlocks == null || world == null) return false;
        if (blockAtlasAlbedoSupplier.getAsLong() == 0L) return false;

        double vx = viewer.lastTickPosX + (viewer.posX - viewer.lastTickPosX) * partialTicks;
        double vy = viewer.lastTickPosY + (viewer.posY - viewer.lastTickPosY) * partialTicks;
        double vz = viewer.lastTickPosZ + (viewer.posZ - viewer.lastTickPosZ) * partialTicks;
        int originX = camera.originX();
        int originZ = camera.originZ();

        var tessAccessor = (TessellatorAccessor) tess;
        boolean started = false;
        try {
            tess.startDrawingQuads();
            started = true;
            tess.setTranslation(-originX, 0.0, -originZ);
            tess.disableColor();
            Iterator<?> it = damagedBlocks.values().iterator();
            while (it.hasNext()) {
                Object entry = it.next();
                if (!(entry instanceof DestroyBlockProgress progress)) continue;
                int bx = progress.getPartialBlockX();
                int by = progress.getPartialBlockY();
                int bz = progress.getPartialBlockZ();
                double dx = bx - vx;
                double dy = by - vy;
                double dz = bz - vz;
                if (dx * dx + dy * dy + dz * dz > 1024.0) {
                    it.remove();
                    continue;
                }
                Block block = world.getBlock(bx, by, bz);
                if (block == null || block.getMaterial() == net.minecraft.block.material.Material.air) continue;
                int stage = Math.max(0, Math.min(icons.length - 1, progress.getPartialBlockDamage()));
                IIcon icon = icons[stage];
                if (icon == null) continue;
                renderBlocks.renderBlockUsingTexture(block, bx, by, bz, icon);
            }
            int usedInts = tessAccessor.remixGtnh$usedInts();
            int primitive = tessAccessor.remixGtnh$primitive();
            boolean hasTexture = tessAccessor.remixGtnh$hasTexture();
            int[] raw = tessAccessor.remixGtnh$vertices();
            tess.setTranslation(0.0, 0.0, 0.0);
            tessAccessor.remixGtnh$setDrawing(false);
            tessAccessor.remixGtnh$resetDraw();
            started = false;

            if (usedInts == 0) return true; // Nothing visible in range; suppress empty host draw.
            if (primitive != GL_QUADS || !hasTexture || raw == null || usedInts % INTS_PER_QUAD != 0) {
                return false;
            }
            int quads = Math.min(MAX_CAPTURE_QUADS, usedInts / INTS_PER_QUAD);
            ensureBuffer(quads);
            vertexBuffer.clear();
            int written = writeQuads(raw, quads, vertexBuffer);
            if (written <= 0) return false;
            vertexBuffer.flip();
            pendingQuads = written;
            captureOriginX = originX;
            captureOriginZ = originZ;
            return true;
        } catch (RuntimeException | LinkageError error) {
            if (started) {
                try {
                    tess.setTranslation(0.0, 0.0, 0.0);
                    tessAccessor.remixGtnh$setDrawing(false);
                    tessAccessor.remixGtnh$resetDraw();
                } catch (RuntimeException ignored) {}
            }
            pendingQuads = 0;
            return false;
        }
    }

    static int writeQuads(int[] raw, int quadCount, ByteBuffer out) {
        int written = 0;
        for (int q = 0; q < quadCount; q++) {
            int base = q * INTS_PER_QUAD;
            float x0 = Float.intBitsToFloat(raw[base]);
            float y0 = Float.intBitsToFloat(raw[base + 1]);
            float z0 = Float.intBitsToFloat(raw[base + 2]);
            float x1 = Float.intBitsToFloat(raw[base + INTS_PER_VERTEX]);
            float y1 = Float.intBitsToFloat(raw[base + INTS_PER_VERTEX + 1]);
            float z1 = Float.intBitsToFloat(raw[base + INTS_PER_VERTEX + 2]);
            float x2 = Float.intBitsToFloat(raw[base + 2 * INTS_PER_VERTEX]);
            float y2 = Float.intBitsToFloat(raw[base + 2 * INTS_PER_VERTEX + 1]);
            float z2 = Float.intBitsToFloat(raw[base + 2 * INTS_PER_VERTEX + 2]);

            float ux = x1 - x0, uy = y1 - y0, uz = z1 - z0;
            float vx = x2 - x0, vy = y2 - y0, vz = z2 - z0;
            float nx = uy * vz - uz * vy;
            float ny = uz * vx - ux * vz;
            float nz = ux * vy - uy * vx;
            float lenSq = nx * nx + ny * ny + nz * nz;
            if (!(lenSq > 1e-12f)) continue;
            float invLen = (float) (1.0 / Math.sqrt(lenSq));
            nx *= invLen;
            ny *= invLen;
            nz *= invLen;

            for (int v = 0; v < 4; v++) {
                int vb = base + v * INTS_PER_VERTEX;
                float px = Float.intBitsToFloat(raw[vb]);
                float py = Float.intBitsToFloat(raw[vb + 1]);
                float pz = Float.intBitsToFloat(raw[vb + 2]);
                float u = Float.intBitsToFloat(raw[vb + 3]);
                float tv = Float.intBitsToFloat(raw[vb + 4]);
                int pos = out.position();
                out.putFloat(pos, px);
                out.putFloat(pos + 4, py);
                out.putFloat(pos + 8, pz);
                out.putFloat(pos + 12, nx);
                out.putFloat(pos + 16, ny);
                out.putFloat(pos + 20, nz);
                out.putFloat(pos + 24, u);
                out.putFloat(pos + 28, tv);
                out.putInt(pos + 32, CRACK_COLOR);
                out.putInt(pos + 36, 0);
                out.putInt(pos + 40, 0);
                out.putInt(pos + 44, 0);
                out.putInt(pos + 48, 0);
                out.putInt(pos + 52, 0);
                out.putInt(pos + 56, 0);
                out.putInt(pos + 60, 0);
                out.position(pos + HardcodedVertex.STRIDE);
            }
            written++;
        }
        return written;
    }

    int publish(int originX, int originZ) {
        lastSubmittedQuads = 0;
        int quads = pendingQuads;
        pendingQuads = 0;
        if (quads <= 0 || vertexBuffer == null) {
            retireMesh();
            return 0;
        }
        Material material = resolveMaterial();
        if (material == null) {
            retireMesh();
            return 0;
        }
        int vertexCount = quads * 4;
        int byteCount = vertexCount * HardcodedVertex.STRIDE;
        var source = new MeshUploader.Source(vertexCount, false, MeshUploader.Topology.QUADS, output -> {
            ByteBuffer src = vertexBuffer.duplicate();
            src.position(0).limit(byteCount);
            output.put(src).flip();
            return new MeshUploader.WrittenSurface(vertexCount, material);
        });
        Mesh next = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
        transform.setIdentity();
        transform.matrix[3] = captureOriginX - originX;
        transform.matrix[11] = captureOriginZ - originZ;
        next.drawDoubleSided(transform, InstanceCategoryBit.DECAL_STATIC, 0L);
        replaceMesh(next);
        lastSubmittedQuads = quads;
        return quads;
    }

    int lastSubmittedQuads() { return lastSubmittedQuads; }

    void discardCapture() {
        pendingQuads = 0;
    }

    void clearWorld() {
        pendingQuads = 0;
        lastSubmittedQuads = 0;
        retireMesh();
    }

    void releaseMaterials() {
        clearWorld();
        cachedAtlasAlbedo = 0L;
        if (crackMaterial != null) {
            crackMaterial.close();
            crackMaterial = null;
        }
    }

    @Override
    public void close() {
        releaseMaterials();
        if (vertexBuffer != null) {
            MemoryUtil.memFree(vertexBuffer);
            vertexBuffer = null;
        }
    }

    private Material resolveMaterial() {
        long albedo = blockAtlasAlbedoSupplier.getAsLong();
        if (albedo == 0L) return null;
        if (crackMaterial != null && cachedAtlasAlbedo == albedo) return crackMaterial;
        if (crackMaterial != null) {
            crackMaterial.close();
            crackMaterial = null;
        }
        var opaque = MaterialInfoOpaqueEXT.builder()
                .opacityConstant(CRACK_OPACITY)
                .roughnessConstant(1.0f)
                .metallicConstant(0.0f)
                .useDrawCallAlphaState(false)
                .blendEnabled(true)
                .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                .build();
        crackMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                .hash(MATERIAL_HASH)
                .albedoTexture(albedo)
                .filterMode(0)
                .opaqueExt(opaque)
                .build());
        cachedAtlasAlbedo = albedo;
        return crackMaterial;
    }

    private void ensureBuffer(int quads) {
        int needed = quads * 4 * HardcodedVertex.STRIDE;
        if (vertexBuffer != null && vertexBuffer.capacity() >= needed) return;
        if (vertexBuffer != null) MemoryUtil.memFree(vertexBuffer);
        int alloc = Math.max(needed, 64 * 4 * HardcodedVertex.STRIDE);
        vertexBuffer = MemoryUtil.memAlloc(alloc).order(ByteOrder.nativeOrder());
    }

    private void replaceMesh(Mesh next) {
        if (crackMesh != null && crackMesh != next) crackMesh.retire();
        crackMesh = next;
    }

    private void retireMesh() {
        if (crackMesh != null) {
            crackMesh.retire();
            crackMesh = null;
        }
    }
}
