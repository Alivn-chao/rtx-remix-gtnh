package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.glsm.GLStateManager;
import com.gtnewhorizons.angelica.glsm.GLSMEnable;
import com.gtnewhorizons.angelica.glsm.GLSMQueries;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.core.RemixEntitySubmitter;
import com.nvidia.rtxremix.core.RemixEntitySubmitter.SurfaceBinding;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.mixin.ModelBoxAccessor;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import com.nvidia.rtxremix.gtnh.terrain.TerrainVertexFormat;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_FUNC;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_REF;
import static org.lwjgl.opengl.GL11.GL_LIST_INDEX;
import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL45C.*;

/** Adapts ordinary Minecraft model draws to the shared entity scene. */
@Lwjgl3Aware
final class WorldEntityCapture {
    private static final int MAX_TEXTURES = 128;
    private static final int MAX_MATERIALS = 256;
    private static final int MAX_TEXTURE_BYTES = 32 * 1024 * 1024;
    private static final AtomicLong NEXT_HASH = new AtomicLong(1L << 54);
    private final RendererScene scene;
    private final RemixEntitySubmitter<Surface> submitter;
    private final Map<ModelRenderer, ModelGeometry> models = new WeakHashMap<>();
    private final Map<Integer, Texture> textures = new HashMap<>();
    private final Map<Surface, SurfaceBinding> materials = new HashMap<>();
    private final Map<Integer, InstanceInfoBlendEXT> blends = new HashMap<>();
    private int textureBytes;

    WorldEntityCapture(MeshUploader uploader, RendererScene scene) {
        this.scene = scene;
        submitter = new RemixEntitySubmitter<>(uploader, scene.entities());
    }

    void captureModel(Object owner, ModelRenderer model, float scale, WorldCamera source, SceneCamera camera) {
        if (model.cubeList.isEmpty() || !submitter.hasCaptureRoom()) return;
        var surface = currentSurface();
        if (surface == null) return;
        var geometry = models.get(model);
        if (geometry == null || geometry.scale() != scale) {
            geometry = new ModelGeometry(scale, readModel(model, scale));
            models.put(model, geometry);
        }
        if (geometry.geometry() != null) capture(owner, surface, geometry.geometry(), source, camera);
    }

    boolean captureTessellator(Object owner, TessellatorAccessor batch, WorldCamera source, SceneCamera camera,
            Runnable onPublished) {
        if (!submitter.hasCaptureRoom() || !batch.remixGtnh$isDrawing() || !batch.remixGtnh$hasTexture()
                || batch.remixGtnh$usedInts() == 0) return false;
        var topology = switch (batch.remixGtnh$primitive()) {
            case GL_QUADS -> Topology.QUADS;
            case GL_TRIANGLES -> Topology.TRIANGLES;
            default -> null;
        };
        if (topology == null) return false;
        // Display list compilation also evaluates Tessellator vertices, but only replay draws the model.
        boolean recording = RemixClient.angelicaLoaded() ? GLStateManager.isRecordingDisplayList()
                : glGetInteger(GL_LIST_INDEX) != 0;
        if (recording) return false;
        var surface = currentSurface();
        if (surface == null) return false;
        var vertices = LegacyEntityVertices.decode(batch.remixGtnh$vertices(), batch.remixGtnh$usedInts(),
                batch.remixGtnh$hasColor(), batch.remixGtnh$hasNormals(), topology);
        return vertices != null && submitter.capture(owner, surface, new CapturedEntityGeometry(vertices, topology),
                source.currentModelToScene(camera), camera.originX(), camera.originZ(), onPublished);
    }

    private void capture(Object owner, Surface surface, CapturedEntityGeometry geometry, WorldCamera source,
            SceneCamera camera) {
        submitter.capture(owner, surface, geometry, source.currentModelToScene(camera), camera.originX(), camera.originZ());
    }

    private static Surface currentSurface() {
        boolean angelica = RemixClient.angelicaLoaded();
        int activeTexture = angelica ? GLSMQueries.glGetInteger(GL_ACTIVE_TEXTURE) : glGetInteger(GL_ACTIVE_TEXTURE);
        if (activeTexture != GL_TEXTURE0) return null;
        int texture = angelica ? GLSMTextures.getBoundTextureForServerState(0) : glGetInteger(GL_TEXTURE_BINDING_2D);
        if (texture <= 0) return null;
        boolean textured = angelica ? GLSMEnable.glIsEnabled(GL_TEXTURE_2D) : glIsEnabled(GL_TEXTURE_2D);
        boolean blended = angelica ? GLSMEnable.glIsEnabled(GL_BLEND) : glIsEnabled(GL_BLEND);
        boolean depthTest = angelica ? GLSMEnable.glIsEnabled(GL_DEPTH_TEST) : glIsEnabled(GL_DEPTH_TEST);
        boolean writesDepth = angelica ? GLSMQueries.glGetBoolean(GL_DEPTH_WRITEMASK) : glGetBoolean(GL_DEPTH_WRITEMASK);
        int depthFunc = angelica ? GLSMQueries.glGetInteger(GL_DEPTH_FUNC) : glGetInteger(GL_DEPTH_FUNC);
        if (!textured || blended || !depthTest || !writesDepth || (depthFunc != GL_LESS && depthFunc != GL_LEQUAL)) return null;
        boolean alphaTest = angelica ? GLSMEnable.glIsEnabled(GL_ALPHA_TEST) : glIsEnabled(GL_ALPHA_TEST);
        if (!alphaTest) return new Surface(texture, -1);
        int function = angelica ? GLSMQueries.glGetInteger(GL_ALPHA_TEST_FUNC) : glGetInteger(GL_ALPHA_TEST_FUNC);
        if (function == GL_ALWAYS) return new Surface(texture, -1);
        if (function != GL_GREATER) return null;
        float reference = angelica ? GLSMQueries.glGetFloat(GL_ALPHA_TEST_REF) : glGetFloat(GL_ALPHA_TEST_REF);
        return new Surface(texture, Math.round(reference * 255));
    }

    private static CapturedEntityGeometry readModel(ModelRenderer model, float scale) {
        int boxes = model.cubeList.size();
        if (boxes > CapturedEntityGeometry.MAX_VERTICES / 24) return null;
        var input = ByteBuffer.allocate(boxes * 24 * 32).order(ByteOrder.LITTLE_ENDIAN);
        for (Object item : model.cubeList) {
            // Custom ModelBox subclasses can emit different geometry than their inherited quads.
            if (item == null || item.getClass() != ModelBox.class) return null;
            for (var quad : ((ModelBoxAccessor) item).remixGtnh$quads()) {
                if (quad.vertexPositions.length != 4 || input.remaining() < 4 * 32) return null;
                for (var vertex : quad.vertexPositions) {
                    var pos = vertex.vector3D;
                    input.putFloat((float) pos.xCoord * scale).putFloat((float) pos.yCoord * scale)
                            .putFloat((float) pos.zCoord * scale);
                    input.putFloat(vertex.texturePositionX).putFloat(vertex.texturePositionY).putInt(-1).putLong(0);
                }
            }
        }
        if (input.position() == 0) return null;
        var output = ByteBuffer.allocate(input.position() / 32 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        TerrainVertexFormat.FORGE.transcode(input.flip(), output);
        return new CapturedEntityGeometry(output);
    }

    int publish(World world, SceneCamera camera) {
        return submitter.publish(owner -> isPresent(owner, world), this::bindSurface, camera.originX(), camera.originZ());
    }

    private static boolean isPresent(Object owner, World world) {
        if (owner instanceof Entity entity) {
            return entity.worldObj == world && !entity.isDead && world.getEntityByID(entity.getEntityId()) == entity;
        }
        if (owner instanceof TileEntity tile) {
            return tile.getWorldObj() == world && !tile.isInvalid() && world.blockExists(tile.xCoord, tile.yCoord, tile.zCoord)
                    && world.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) == tile;
        }
        return false;
    }

    private SurfaceBinding bindSurface(Surface surface) {
        if (!glIsTexture(surface.texture())) return null;
        var existing = materials.get(surface);
        if (existing != null) return existing;
        if (materials.size() >= MAX_MATERIALS) return null;
        var texture = textures.computeIfAbsent(surface.texture(), this::uploadTexture);
        if (texture == null) return null;
        var blend = blends.computeIfAbsent(surface.alphaReference(), WorldEntityCapture::allocateBlend);
        var material = scene.entityMaterials().create(MaterialInfo.builder().hash(NEXT_HASH.getAndIncrement())
                .albedoTexture(texture.handle()).filterMode(0)
                .opaqueExt(MaterialInfoOpaqueEXT.builder().roughnessConstant(0.85f)
                        .alphaTestType(surface.alphaReference() < 0 ? 7 : 4)
                        .alphaReferenceValue(Math.max(0, surface.alphaReference())).build()).build());
        var binding = new SurfaceBinding(material, blend.nativePtr);
        materials.put(surface, binding);
        return binding;
    }

    private static InstanceInfoBlendEXT allocateBlend(int alphaReference) {
        var blend = alphaReference < 0 ? InstanceInfoBlendEXT.textureTimesVertexColor()
                : InstanceInfoBlendEXT.textureTimesVertexColorAlphaTest(alphaReference);
        if (blend.allocNative(0) == 0) throw new IllegalStateException("Unable to allocate entity surface state");
        return blend;
    }

    private Texture uploadTexture(int glTexture) {
        int width = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_HEIGHT);
        if (width <= 0 || height <= 0 || width > 2048 || height > 2048 || textures.size() >= MAX_TEXTURES) return null;
        int bytes = width * height * 4;
        if (bytes > MAX_TEXTURE_BYTES - textureBytes) return null;
        int packBuffer = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        int alignment = glGetInteger(GL_PACK_ALIGNMENT);
        int rowLength = glGetInteger(GL_PACK_ROW_LENGTH);
        int skipRows = glGetInteger(GL_PACK_SKIP_ROWS);
        int skipPixels = glGetInteger(GL_PACK_SKIP_PIXELS);
        var pixels = MemoryUtil.memAlloc(bytes);
        try {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            glPixelStorei(GL_PACK_ALIGNMENT, 1);
            glPixelStorei(GL_PACK_ROW_LENGTH, 0);
            glPixelStorei(GL_PACK_SKIP_ROWS, 0);
            glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
            glGetTextureImage(glTexture, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            long handle = scene.textures().createFromMemory(TextureFromMemoryInfo.builder().hash(NEXT_HASH.getAndIncrement())
                    .size(width, height).pixelData(pixels).build());
            textureBytes += bytes;
            return new Texture(handle, bytes);
        } finally {
            glPixelStorei(GL_PACK_ALIGNMENT, alignment);
            glPixelStorei(GL_PACK_ROW_LENGTH, rowLength);
            glPixelStorei(GL_PACK_SKIP_ROWS, skipRows);
            glPixelStorei(GL_PACK_SKIP_PIXELS, skipPixels);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer);
            MemoryUtil.memFree(pixels);
        }
    }

    void discardCapture() { submitter.discardCapture(); }
    void clearWorld() { submitter.clearWorld(); }

    void releaseTextures() {
        submitter.forgetMeshes();
        materials.clear();
        models.clear();
        var releases = textures.entrySet().stream().map(entry -> (Runnable) () -> {
            scene.textures().destroy(entry.getValue().handle());
            textureBytes -= entry.getValue().bytes();
            textures.remove(entry.getKey());
        }).toArray(Runnable[]::new);
        SceneCleanup.runAll(() -> SceneCleanup.runAll(releases), () -> {
            blends.values().forEach(InstanceInfoBlendEXT::freeNative);
            blends.clear();
        });
    }

    private record Surface(int texture, int alphaReference) {}
    private record Texture(long handle, int bytes) {}
    private record ModelGeometry(float scale, CapturedEntityGeometry geometry) {}
}
