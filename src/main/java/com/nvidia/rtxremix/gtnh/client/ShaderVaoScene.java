/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizon.gtnhlib.client.renderer.vao.IVertexArrayObject;
import com.gtnewhorizon.gtnhlib.client.renderer.vao.IndexBuffer;
import com.gtnewhorizon.gtnhlib.client.renderer.vao.IndexedVAO;
import com.gtnewhorizon.gtnhlib.client.renderer.vbo.IVertexBuffer;
import com.gtnewhorizon.gtnhlib.client.renderer.vertex.VertexFormat;
import com.gtnewhorizons.angelica.glsm.GLSMEnable;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.core.ModEntitySurfaceCatalog;
import com.nvidia.rtxremix.core.ModEntitySurfaceCatalog.ShaderVaoStyle;
import com.nvidia.rtxremix.core.RemixMaterialStore;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.RetainedEntityPartRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.IntToLongFunction;

import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Universal native RTX capture for GregTech 5 / TecTech / TST / GTNL {@code ShaderHandle} +
 * GTNHLib {@code IVertexArrayObject} animated megastructures:
 * Eye of Harmony (3-layer star &amp; space shell), Forge of the Gods central star,
 * TST Miracle Top (rings, solar sails, forcefield barriers &amp; spheres),
 * GTNL Eternal GregTech Workshop, Nano Phagocytosis Plant, Real Artificial Star,
 * BallRenderer / Eye of Harmony Injector, and GregTech Wormhole / NanoForge.
 */
@Lwjgl3Aware
final class ShaderVaoScene implements AutoCloseable {
    private static final boolean ENABLED = !Boolean.getBoolean("rtxremix.gtnh.disableShaderVao");
    private static final int MAX_PARTS = 128;
    private static final int MAX_VERTICES = 1_500_000;
    private static final int MAX_CACHED_TEXTURES = 64;
    private static final float EMISSIVE_INTENSITY = 4.5f;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x9100L);

    private final MeshUploader meshUploader;
    private final RendererScene scene;
    private final Function<RemixMaterialStore, Material> blockAtlasMaterialFactory;
    private final IntToLongFunction blockAtlasAlbedoLookup;
    private final RetainedEntityPartRegistry<Object, RemixMeshStore.Instance> retained;
    private final Map<MeshKey, CachedVaoMesh> cachedMeshes = new HashMap<>();
    private final Map<Integer, Long> glTextures = new HashMap<>();
    private final Map<MaterialKey, Material> emissiveMaterials = new HashMap<>();
    private final IdentityHashMap<Object, Integer> frameSlots = new IdentityHashMap<>();
    private final ArrayList<CapturedPart> captured = new ArrayList<>();
    private final Transform nativeTransform = new Transform();

    private Material blockAtlasMaterial;
    private long whiteTexture;
    private InstanceInfoBlendEXT alphaEmissiveBlend;
    private long alphaEmissiveBlendPtr;

    private boolean loggedActive;
    private Method shaderProgramMethod;
    private Method shaderIdMethod;
    private Method shaderLayoutMethod;
    private boolean shaderMethodsChecked;

    ShaderVaoScene(MeshUploader meshUploader, RendererScene scene,
            Function<RemixMaterialStore, Material> blockAtlasMaterialFactory,
            IntToLongFunction blockAtlasAlbedoLookup) {
        this.meshUploader = meshUploader;
        this.scene = scene;
        this.blockAtlasMaterialFactory = blockAtlasMaterialFactory;
        this.blockAtlasAlbedoLookup = blockAtlasAlbedoLookup;
        this.retained = new RetainedEntityPartRegistry<>(RemixMeshStore.Instance::close);
    }

    boolean capture(Object owner, String mteClass, Object shaderHandle, Matrix4fc modelMatrix,
            Object vaoObj, SceneCamera camera) {
        if (!ENABLED || owner == null || modelMatrix == null || !(vaoObj instanceof IVertexArrayObject vao)
                || captured.size() >= MAX_PARTS) {
            return false;
        }
        String shaderId = readShaderId(shaderHandle);
        boolean angelica = RemixClient.angelicaLoaded();
        int glTex = angelica ? GLSMTextures.getBoundTextureForServerState(0) : glGetInteger(GL_TEXTURE_BINDING_2D);
        boolean blended = angelica ? GLSMEnable.glIsEnabled(GL_BLEND) : glIsEnabled(GL_BLEND);
        long blockAtlasAlbedo = glTex > 0 ? blockAtlasAlbedoLookup.applyAsLong(glTex) : 0L;
        boolean usesBlockAtlas = blockAtlasAlbedo != 0L;

        ShaderVaoStyle style = ModEntitySurfaceCatalog.classifyShaderVaoStyle(
                owner.getClass().getName(), mteClass, shaderId, usesBlockAtlas, blended);
        if (style == ShaderVaoStyle.SKIP) return false;

        int tintAbgr = readShaderTintAbgr(shaderHandle);
        Material material = resolveMaterial(style, glTex, blockAtlasAlbedo, tintAbgr);
        if (material == null) return false;

        CachedVaoMesh mesh = resolveVaoMesh(vao, shaderHandle, material, tintAbgr);
        if (mesh == null) return false;

        int slot = frameSlots.merge(owner, 1, Integer::sum) - 1;
        var pose = new Matrix4f(camera.worldRelativeToScene(modelMatrix));
        boolean doubleSided = style == ShaderVaoStyle.EMISSIVE_BLENDED || style == ShaderVaoStyle.EMISSIVE_OPAQUE;
        long blendPtr = style == ShaderVaoStyle.EMISSIVE_BLENDED ? ensureAlphaEmissiveBlend() : 0L;
        int category = style == ShaderVaoStyle.EMISSIVE_BLENDED ? InstanceCategoryBit.PARTICLE : 0;
        captured.add(new CapturedPart(owner, slot, mesh, pose, camera.originX(), camera.originZ(),
                doubleSided, category, blendPtr));
        return true;
    }

    int submit(World world, int originX, int originZ) {
        int parts = 0;
        retained.beginFrame();
        for (int i = 0, n = captured.size(); i < n; i++) {
            var part = captured.get(i);
            if (part.owner() instanceof TileEntity tile) {
                if (tile.getWorldObj() != world || tile.isInvalid()) continue;
            }
            if (!part.mesh().nativeMesh().available()) continue;
            writeTransform(part, originX, originZ);
            var instance = retained.retain(part.owner(), part.slot(), scene.entities()::newInstance);
            if (part.doubleSided()) {
                instance.showDoubleSided(part.mesh().nativeMesh(), nativeTransform, part.category(), part.blendPtr());
            } else {
                instance.show(part.mesh().nativeMesh(), nativeTransform, part.category(), part.blendPtr());
            }
            parts++;
        }
        retained.endFrame();
        captured.clear();
        frameSlots.clear();
        if (parts > 0 && !loggedActive) {
            RemixClient.LOG.info("RTX Remix captured {} GT5/TST/GTNL Shader-VAO animation part(s).", parts);
            loggedActive = true;
        }
        return parts;
    }

    void invalidateTexture(int glTexId) {
        Long old = glTextures.remove(glTexId);
        if (old != null && old != 0L) {
            try { scene.textures().destroy(old); } catch (RuntimeException ignored) {}
            emissiveMaterials.entrySet().removeIf(e -> e.getKey().glTex() == glTexId);
        }
    }

    void discardCapture() {
        captured.clear();
        frameSlots.clear();
    }

    void clearWorld() {
        discardCapture();
        retained.clear();
    }

    void releaseTextures() {
        discardCapture();
        cachedMeshes.clear();
        emissiveMaterials.clear();
        blockAtlasMaterial = null;
        for (long tex : glTextures.values()) {
            if (tex != 0L) {
                try { scene.textures().destroy(tex); } catch (RuntimeException ignored) {}
            }
        }
        glTextures.clear();
        if (whiteTexture != 0L) {
            long t = whiteTexture;
            whiteTexture = 0L;
            try { scene.textures().destroy(t); } catch (RuntimeException ignored) {}
        }
    }

    @Override
    public void close() {
        SceneCleanup.runAll(this::clearWorld, this::releaseTextures, () -> {
            if (alphaEmissiveBlend != null) {
                alphaEmissiveBlend.freeNative();
                alphaEmissiveBlend = null;
                alphaEmissiveBlendPtr = 0L;
            }
        });
    }

    private long ensureAlphaEmissiveBlend() {
        if (alphaEmissiveBlend == null) {
            alphaEmissiveBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(4);
            alphaEmissiveBlend.alphaTestEnabled = 0;
            alphaEmissiveBlend.alphaTestCompareOp = InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS;
            alphaEmissiveBlendPtr = alphaEmissiveBlend.allocNative(0);
        }
        return alphaEmissiveBlendPtr;
    }

    private Material resolveMaterial(ShaderVaoStyle style, int glTex, long blockAtlasAlbedo, int tintAbgr) {
        if (style == ShaderVaoStyle.BLOCK_ATLAS_PBR) {
            if (blockAtlasMaterial == null) {
                blockAtlasMaterial = blockAtlasMaterialFactory.apply(scene.entityMaterials());
            }
            return blockAtlasMaterial;
        }
        boolean blended = style == ShaderVaoStyle.EMISSIVE_BLENDED;
        long albedoHandle = blockAtlasAlbedo != 0L ? blockAtlasAlbedo : resolveGlTexture(glTex);
        if (albedoHandle == 0L) albedoHandle = ensureWhiteTexture();
        int matKeyTex = blockAtlasAlbedo != 0L ? -1 : glTex;
        // Quantize tint RGB slightly into material key so subtle pulse variations don't spam materials.
        int qTint = quantizeRgb(tintAbgr);
        var key = new MaterialKey(matKeyTex, blended, qTint);
        Material cached = emissiveMaterials.get(key);
        if (cached != null) return cached;

        float r = (qTint & 0xFF) / 255.0f;
        float g = ((qTint >>> 8) & 0xFF) / 255.0f;
        float b = ((qTint >>> 16) & 0xFF) / 255.0f;
        var opaqueBuilder = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(r, g, b)
                .roughnessConstant(0.30f)
                .metallicConstant(0.0f)
                .alphaTestType(InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS)
                .alphaReferenceValue(0);
        if (blended) {
            opaqueBuilder.blendEnabled(true)
                    .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA_EMISSIVE)
                    .useDrawCallAlphaState(true);
        }
        Material created = scene.entityMaterials().create(MaterialInfo.builder()
                .hash(NEXT_HASH.getAndIncrement())
                .albedoTexture(albedoHandle)
                .emissiveTexture(albedoHandle)
                .emissiveColorConstant(r, g, b)
                .emissiveIntensity(EMISSIVE_INTENSITY)
                .filterMode(1)
                .opaqueExt(opaqueBuilder.build())
                .build());
        emissiveMaterials.put(key, created);
        return created;
    }

    private long resolveGlTexture(int glTex) {
        if (glTex <= 0) return 0L;
        Long existing = glTextures.get(glTex);
        if (existing != null) return existing;
        if (glTextures.size() >= MAX_CACHED_TEXTURES || !glIsTexture(glTex)) return 0L;
        int w = glGetTextureLevelParameteri(glTex, 0, GL_TEXTURE_WIDTH);
        int h = glGetTextureLevelParameteri(glTex, 0, GL_TEXTURE_HEIGHT);
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return 0L;
        int bytes = w * h * 4;
        ByteBuffer pixels = MemoryUtil.memAlloc(bytes);
        try {
            glGetTextureImage(glTex, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            pixels.position(0).limit(bytes);
            long handle = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(w, h)
                    .format(TextureFormat.RGBA8_SRGB)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(pixels)
                    .build());
            glTextures.put(glTex, handle);
            return handle;
        } catch (RuntimeException | LinkageError ignored) {
            return 0L;
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    private long ensureWhiteTexture() {
        if (whiteTexture != 0L) return whiteTexture;
        ByteBuffer px = MemoryUtil.memAlloc(4);
        try {
            px.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).flip();
            whiteTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(1, 1)
                    .format(TextureFormat.RGBA8_UNORM)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(px)
                    .build());
            return whiteTexture;
        } finally {
            MemoryUtil.memFree(px);
        }
    }

    private CachedVaoMesh resolveVaoMesh(IVertexArrayObject vao, Object shaderHandle,
            Material material, int tintAbgr) {
        IVertexBuffer vbo = vao.getVBO();
        if (vbo == null) return null;
        int vboId = vbo.getId();
        int reportedCount = vbo.getVertexCount();
        if (vboId <= 0 || reportedCount <= 0 || reportedCount > MAX_VERTICES) return null;

        // Quantize alpha into cache key for translucent shells whose opacity is driven by u_Tint.a.
        int alphaBucket = ((tintAbgr >>> 24) & 0xFF) >>> 4;
        var key = new MeshKey(System.identityHashCode(vao), vboId, reportedCount,
                System.identityHashCode(material), alphaBucket);
        var cached = cachedMeshes.get(key);
        if (cached != null && cached.nativeMesh().available()) return cached;

        var layout = inspectLayout(vbo.getVertexFormat(), readShaderLayout(shaderHandle));
        if (layout == null || !glIsBuffer(vboId)) return null;
        int bufferBytes = glGetNamedBufferParameteri(vboId, GL_BUFFER_SIZE);
        if (bufferBytes <= 0 || bufferBytes > 64 * 1024 * 1024 || bufferBytes % layout.stride() != 0) return null;
        int vboVertices = bufferBytes / layout.stride();
        int drawMode = vbo.getDrawMode();

        boolean indexedQuads = vao instanceof IndexedVAO && drawMode == GL_TRIANGLES
                && vboVertices % 4 == 0 && (vboVertices / 4) * 6 == reportedCount;
        Topology topology;
        int uploadVertexCount;
        IndexBuffer generalEbo = null;
        if (indexedQuads) {
            topology = Topology.QUADS;
            uploadVertexCount = vboVertices;
        } else if (vao instanceof IndexedVAO indexed && drawMode == GL_TRIANGLES && reportedCount % 3 == 0) {
            generalEbo = indexed.getEBO();
            if (generalEbo == null || generalEbo.getId() <= 0 || !glIsBuffer(generalEbo.getId())) return null;
            topology = Topology.TRIANGLES;
            uploadVertexCount = reportedCount;
        } else {
            topology = drawMode == GL_QUADS ? Topology.QUADS : drawMode == GL_TRIANGLES ? Topology.TRIANGLES : null;
            uploadVertexCount = Math.min(reportedCount, vboVertices);
            if (topology == null || uploadVertexCount <= 0 || uploadVertexCount % topology.verticesPerFace() != 0) {
                return null;
            }
        }

        ByteBuffer raw = MemoryUtil.memAlloc(bufferBytes);
        ByteBuffer rawIndices = null;
        try {
            glGetNamedBufferSubData(vboId, 0, raw);
            raw.position(0).limit(bufferBytes);
            raw.order(ByteOrder.LITTLE_ENDIAN);
            int indexDataSize = 0;
            if (generalEbo != null) {
                indexDataSize = generalEbo.getDataSize();
                int indexBytes = reportedCount * indexDataSize;
                int eboSize = glGetNamedBufferParameteri(generalEbo.getId(), GL_BUFFER_SIZE);
                if (indexBytes <= 0 || indexBytes > eboSize || (indexDataSize != 2 && indexDataSize != 4)) return null;
                rawIndices = MemoryUtil.memAlloc(indexBytes);
                glGetNamedBufferSubData(generalEbo.getId(), 0, rawIndices);
                rawIndices.position(0).limit(indexBytes);
                rawIndices.order(ByteOrder.LITTLE_ENDIAN);
            }
            final ByteBuffer indices = rawIndices;
            final int elemSize = indexDataSize;
            final Topology finalTopo = topology;
            final int finalCount = uploadVertexCount;
            final int vertexColor = (tintAbgr & 0xFF000000) | 0x00FFFFFF;
            var source = new MeshUploader.Source(finalCount, false, finalTopo, out -> {
                if (indices != null) {
                    transcodeIndexed(raw, vboVertices, indices, finalCount, elemSize, layout, vertexColor, out);
                } else {
                    transcodeDirect(raw, finalCount, finalTopo, layout, vertexColor, out);
                }
                return new MeshUploader.WrittenSurface(finalCount, material);
            });
            Mesh nativeMesh = meshUploader.upload(scene.entities(), List.of(source),
                    MeshUploader.DepthWinding.REMIX, null).mesh();
            if (nativeMesh == null) return null;
            var entry = new CachedVaoMesh(nativeMesh);
            cachedMeshes.put(key, entry);
            return entry;
        } finally {
            if (rawIndices != null) MemoryUtil.memFree(rawIndices);
            MemoryUtil.memFree(raw);
        }
    }

    private static void transcodeDirect(ByteBuffer raw, int vertexCount, Topology topology,
            VaoLayout layout, int fallbackColor, ByteBuffer out) {
        int faceVerts = topology.verticesPerFace();
        for (int i = 0; i < vertexCount; i += faceVerts) {
            float fnx = 0f, fny = 1f, fnz = 0f;
            if (layout.normalOffset() < 0) {
                int p0 = i * layout.stride() + layout.posOffset();
                int p1 = (i + 1) * layout.stride() + layout.posOffset();
                int p2 = (i + 2) * layout.stride() + layout.posOffset();
                float x0 = raw.getFloat(p0), y0 = raw.getFloat(p0 + 4), z0 = raw.getFloat(p0 + 8);
                float ax = raw.getFloat(p1) - x0, ay = raw.getFloat(p1 + 4) - y0, az = raw.getFloat(p1 + 8) - z0;
                float bx = raw.getFloat(p2) - x0, by = raw.getFloat(p2 + 4) - y0, bz = raw.getFloat(p2 + 8) - z0;
                float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
                float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (len > 1e-6f) { fnx = nx / len; fny = ny / len; fnz = nz / len; }
            }
            for (int k = 0; k < faceVerts; k++) {
                writeVaoVertex(raw, (i + k) * layout.stride(), layout, fnx, fny, fnz, fallbackColor, out);
            }
        }
        out.flip();
    }

    private static void transcodeIndexed(ByteBuffer raw, int vboVertices, ByteBuffer indices,
            int indexCount, int elemSize, VaoLayout layout, int fallbackColor, ByteBuffer out) {
        for (int i = 0; i < indexCount; i += 3) {
            int i0 = Math.min(vboVertices - 1, readIndex(indices, i, elemSize));
            int i1 = Math.min(vboVertices - 1, readIndex(indices, i + 1, elemSize));
            int i2 = Math.min(vboVertices - 1, readIndex(indices, i + 2, elemSize));
            float fnx = 0f, fny = 1f, fnz = 0f;
            if (layout.normalOffset() < 0) {
                int p0 = i0 * layout.stride() + layout.posOffset();
                int p1 = i1 * layout.stride() + layout.posOffset();
                int p2 = i2 * layout.stride() + layout.posOffset();
                float x0 = raw.getFloat(p0), y0 = raw.getFloat(p0 + 4), z0 = raw.getFloat(p0 + 8);
                float ax = raw.getFloat(p1) - x0, ay = raw.getFloat(p1 + 4) - y0, az = raw.getFloat(p1 + 8) - z0;
                float bx = raw.getFloat(p2) - x0, by = raw.getFloat(p2 + 4) - y0, bz = raw.getFloat(p2 + 8) - z0;
                float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
                float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (len > 1e-6f) { fnx = nx / len; fny = ny / len; fnz = nz / len; }
            }
            writeVaoVertex(raw, i0 * layout.stride(), layout, fnx, fny, fnz, fallbackColor, out);
            writeVaoVertex(raw, i1 * layout.stride(), layout, fnx, fny, fnz, fallbackColor, out);
            writeVaoVertex(raw, i2 * layout.stride(), layout, fnx, fny, fnz, fallbackColor, out);
        }
        out.flip();
    }

    private static int readIndex(ByteBuffer buf, int idx, int elemSize) {
        return elemSize == 2 ? Short.toUnsignedInt(buf.getShort(idx * 2)) : buf.getInt(idx * 4);
    }

    private static void writeVaoVertex(ByteBuffer raw, int srcBase, VaoLayout layout,
            float fnx, float fny, float fnz, int fallbackColor, ByteBuffer out) {
        int po = srcBase + layout.posOffset();
        float x = raw.getFloat(po), y = raw.getFloat(po + 4), z = raw.getFloat(po + 8);
        float nx = fnx, ny = fny, nz = fnz;
        if (layout.normalOffset() >= 0) {
            int no = srcBase + layout.normalOffset();
            if (layout.normalFloat()) {
                nx = raw.getFloat(no); ny = raw.getFloat(no + 4); nz = raw.getFloat(no + 8);
            } else {
                nx = raw.get(no) / 127.0f; ny = raw.get(no + 1) / 127.0f; nz = raw.get(no + 2) / 127.0f;
            }
        }
        float u = 0.5f, v = 0.5f;
        if (layout.uvOffset() >= 0) {
            int uo = srcBase + layout.uvOffset();
            u = raw.getFloat(uo);
            v = raw.getFloat(uo + 4);
        }
        int color = layout.colorOffset() >= 0 ? raw.getInt(srcBase + layout.colorOffset()) : fallbackColor;
        int dst = out.position();
        out.putFloat(dst, x);
        out.putFloat(dst + 4, y);
        out.putFloat(dst + 8, z);
        out.putFloat(dst + 12, nx);
        out.putFloat(dst + 16, ny);
        out.putFloat(dst + 20, nz);
        out.putFloat(dst + 24, u);
        out.putFloat(dst + 28, v);
        out.putInt(dst + 32, color);
        out.putInt(dst + 36, 0);
        out.putInt(dst + 40, 0);
        out.putInt(dst + 44, 0);
        out.putInt(dst + 48, 0);
        out.putInt(dst + 52, 0);
        out.putInt(dst + 56, 0);
        out.putInt(dst + 60, 0);
        out.position(dst + HardcodedVertex.STRIDE);
    }

    private static VaoLayout inspectLayout(VertexFormat format, Object[] shaderAttrs) {
        if (format == null) return null;
        int stride = format.getVertexSize();
        if (stride < 12) return null;
        int offset = 0;
        int posOffset = -1, uvOffset = -1, colorOffset = -1, normalOffset = -1;
        boolean normalFloat = false;
        int attrCursor = 0;
        for (var el : format.getElements()) {
            String usage = el.getUsage() == null ? "" : el.getUsage().name();
            String type = el.getType() == null ? "" : el.getType().name();
            int count = el.getCount();
            int bytes = el.getByteSize();
            if ("PADDING".equals(usage)) {
                offset += bytes;
                continue;
            }
            // GregTech 5 ShaderRecipe constructs VertexFormatElements with Usage.GENERIC; map them
            // via ShaderHandle.layout() (VertexAttribute enum) or fallback to element writer/type.
            String semantic = usage;
            if ("GENERIC".equals(usage)) {
                if (shaderAttrs != null && attrCursor < shaderAttrs.length && shaderAttrs[attrCursor] != null) {
                    semantic = shaderAttrs[attrCursor].toString();
                } else {
                    String writer = el.getWriter() == null ? "" : el.getWriter().getClass().getSimpleName();
                    if (writer.contains("Position") || ("FLOAT".equals(type) && count == 3 && posOffset < 0)) {
                        semantic = "POSITION";
                    } else if (writer.contains("Color") || ("UBYTE".equals(type) && count == 4)) {
                        semantic = "COLOR";
                    } else if (writer.contains("Normal") || ("BYTE".equals(type) && count == 3)) {
                        semantic = "NORMAL";
                    } else if ("FLOAT".equals(type) && count == 2) {
                        semantic = "UV";
                    }
                }
            }
            attrCursor++;
            if ("POSITION".equals(semantic) && "FLOAT".equals(type) && count >= 3 && posOffset < 0) {
                posOffset = offset;
            } else if (("PRIMARY_UV".equals(semantic) || "UV".equals(semantic) || "TEXTURE".equals(semantic))
                    && "FLOAT".equals(type) && count >= 2 && uvOffset < 0) {
                uvOffset = offset;
            } else if ("COLOR".equals(semantic) && "UBYTE".equals(type) && count == 4 && colorOffset < 0) {
                colorOffset = offset;
            } else if ("NORMAL".equals(semantic) && count >= 3 && normalOffset < 0) {
                normalOffset = offset;
                normalFloat = "FLOAT".equals(type);
            }
            offset += bytes;
        }
        return posOffset >= 0 ? new VaoLayout(stride, posOffset, uvOffset, colorOffset, normalOffset, normalFloat) : null;
    }

    private Object[] readShaderLayout(Object shaderHandle) {
        if (shaderHandle == null) return null;
        ensureShaderMethods(shaderHandle.getClass());
        if (shaderLayoutMethod != null) {
            try {
                Object arr = shaderLayoutMethod.invoke(shaderHandle);
                if (arr instanceof Object[] attrs) return attrs;
            } catch (Exception ignored) {}
        }
        return null;
    }

    private String readShaderId(Object shaderHandle) {
        if (shaderHandle == null) return "";
        ensureShaderMethods(shaderHandle.getClass());
        if (shaderIdMethod != null) {
            try {
                Object id = shaderIdMethod.invoke(shaderHandle);
                if (id instanceof String s) return s;
            } catch (Exception ignored) {}
        }
        return "";
    }

    private int readShaderTintAbgr(Object shaderHandle) {
        if (shaderHandle == null) return 0xFFFFFFFF;
        ensureShaderMethods(shaderHandle.getClass());
        if (shaderProgramMethod == null) return 0xFFFFFFFF;
        try {
            Object progObj = shaderProgramMethod.invoke(shaderHandle);
            int prog = progObj instanceof Number n ? n.intValue() : 0;
            if (prog <= 0) return 0xFFFFFFFF;
            int loc = glGetUniformLocation(prog, "u_Tint");
            int components = 4;
            if (loc < 0) {
                loc = glGetUniformLocation(prog, "starColor");
                components = 3;
            }
            if (loc < 0) return 0xFFFFFFFF;
            try (var stack = MemoryStack.stackPush()) {
                FloatBuffer buf = stack.mallocFloat(4);
                buf.put(0, 1f).put(1, 1f).put(2, 1f).put(3, 1f);
                glGetUniformfv(prog, loc, buf);
                float r = clamp01(buf.get(0));
                float g = clamp01(buf.get(1));
                float b = clamp01(buf.get(2));
                float a = components == 4 ? clamp01(buf.get(3)) : 1f;
                if (r + g + b < 1e-3f) return 0xFFFFFFFF;
                return (Math.round(a * 255f) << 24)
                        | (Math.round(b * 255f) << 16)
                        | (Math.round(g * 255f) << 8)
                        | Math.round(r * 255f);
            }
        } catch (Exception ignored) {
            return 0xFFFFFFFF;
        }
    }

    private void ensureShaderMethods(Class<?> cls) {
        if (shaderMethodsChecked) return;
        shaderMethodsChecked = true;
        try {
            shaderProgramMethod = cls.getMethod("program");
            shaderProgramMethod.setAccessible(true);
        } catch (NoSuchMethodException ignored) {}
        try {
            shaderIdMethod = cls.getDeclaredMethod("id");
            shaderIdMethod.setAccessible(true);
        } catch (NoSuchMethodException ignored) {}
        try {
            shaderLayoutMethod = cls.getDeclaredMethod("layout");
            shaderLayoutMethod.setAccessible(true);
        } catch (NoSuchMethodException ignored) {}
    }

    private void writeTransform(CapturedPart part, int originX, int originZ) {
        var pose = part.transform();
        var m = nativeTransform.matrix;
        m[0] = pose.m00(); m[1] = pose.m10(); m[2] = pose.m20(); m[3] = pose.m30() + (part.originX() - originX);
        m[4] = pose.m01(); m[5] = pose.m11(); m[6] = pose.m21(); m[7] = pose.m31();
        m[8] = pose.m02(); m[9] = pose.m12(); m[10] = pose.m22(); m[11] = pose.m32() + (part.originZ() - originZ);
    }

    private static int quantizeRgb(int abgr) {
        int r = (abgr & 0xFF) & 0xF8;
        int g = ((abgr >>> 8) & 0xFF) & 0xF8;
        int b = ((abgr >>> 16) & 0xFF) & 0xF8;
        return (b << 16) | (g << 8) | r;
    }

    private static float clamp01(float v) {
        return !Float.isFinite(v) ? 1f : (v <= 0f ? 0f : Math.min(1f, v));
    }

    private record VaoLayout(int stride, int posOffset, int uvOffset, int colorOffset,
                             int normalOffset, boolean normalFloat) {}
    private record MeshKey(int vaoIdHash, int vboId, int count, int matHash, int alphaBucket) {}
    private record MaterialKey(int glTex, boolean blended, int rgbQuantized) {}
    private record CachedVaoMesh(Mesh nativeMesh) {}
    private record CapturedPart(Object owner, int slot, CachedVaoMesh mesh, Matrix4f transform,
                                int originX, int originZ, boolean doubleSided, int category, long blendPtr) {}
}
