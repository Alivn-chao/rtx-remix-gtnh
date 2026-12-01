package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.glsm.GLStateManager;
import com.gtnewhorizons.angelica.glsm.GLSMEnable;
import com.gtnewhorizons.angelica.glsm.GLSMQueries;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.gtnewhorizon.gtnhlib.client.renderer.TessellatorManager;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.EntitySurface;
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
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.IntToLongFunction;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_FUNC;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_REF;
import static org.lwjgl.opengl.GL11.GL_CURRENT_COLOR;
import static org.lwjgl.opengl.GL11.GL_LIST_INDEX;
import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL45C.*;

/** Adapts ordinary Minecraft model draws to the shared entity scene. */
@Lwjgl3Aware
final class WorldEntityCapture {
    enum BatchCapture {
        NONE(false, false, false),
        OVER_BUDGET(false, false, false),
        EMPTY(true, true, false),
        DEPTH_WRITING(true, true, true),
        BLENDED_DEPTH_WRITING(true, true, true),
        BLENDED(true, false, true);

        private final boolean handled;
        private final boolean writesDepth;
        private final boolean emittedGeometry;

        BatchCapture(boolean handled, boolean writesDepth, boolean emittedGeometry) {
            this.handled = handled;
            this.writesDepth = writesDepth;
            this.emittedGeometry = emittedGeometry;
        }

        boolean handled() { return handled; }
        boolean writesDepth() { return writesDepth; }
        boolean emittedGeometry() { return emittedGeometry; }
    }

    private static final int MAX_TEXTURES = 128;
    private static final int MAX_MATERIALS = 256;
    private static final int MAX_TEXTURE_BYTES = 32 * 1024 * 1024;
    private static final int MAX_ITEM_ATLAS_BYTES = 64 * 1024 * 1024;
    private static final AtomicLong NEXT_HASH = new AtomicLong(1L << 54);
    private final RendererScene scene;
    private final boolean captureBlended;
    private final IntToLongFunction blockAtlasAlbedo;
    private final RemixEntitySubmitter<Surface> submitter;
    private final Map<ModelRenderer, ModelGeometry> models = new WeakHashMap<>();
    private final Map<Integer, Texture> textures = new HashMap<>();
    private final Map<Surface, SurfaceBinding> materials = new HashMap<>();
    private final Map<EntitySurface, InstanceInfoBlendEXT> blends = new HashMap<>();
    private int textureBytes;
    private int itemAtlasSource;
    private long itemAtlas;
    private int blendedParts;
    private int cachedTesrParts;
    private int instancedTemplateParts;
    private final Object viewModelOwner = new Object();
    private int viewModelParts;
    private final Runnable countCachedTesrPart = () -> cachedTesrParts++;
    private final Runnable countInstancedTemplatePart = () -> instancedTemplateParts++;

    WorldEntityCapture(MeshUploader uploader, RendererScene scene, boolean captureBlended, IntToLongFunction blockAtlasAlbedo) {
        this.scene = scene;
        this.captureBlended = captureBlended;
        this.blockAtlasAlbedo = blockAtlasAlbedo;
        submitter = scene.attachEntities(uploader);
    }

    BatchCapture captureModel(Object owner, ModelRenderer model, float scale, WorldCamera source, SceneCamera camera) {
        if (model.cubeList.isEmpty()) return BatchCapture.EMPTY;
        if (!submitter.hasCaptureRoom()) return BatchCapture.OVER_BUDGET;
        var surface = currentSurface();
        if (surface == null) return BatchCapture.NONE;
        var geometry = models.get(model);
        if (geometry == null || geometry.scale() != scale) {
            geometry = new ModelGeometry(scale, readModel(model, scale));
            models.put(model, geometry);
        }
        var vertices = geometry.geometry();
        if (vertices == null) return BatchCapture.NONE;
        int color = currentColor(RemixClient.angelicaLoaded());
        if (color != -1) vertices = vertices.withUniformColor(color);
        if (!capturePart(owner, surface.surface(), vertices, source, camera, null)) return BatchCapture.OVER_BUDGET;
        return captureKind(surface);
    }

    BatchCapture captureTessellator(Object owner, TessellatorAccessor batch, WorldCamera source, SceneCamera camera,
            Runnable onPublished) {
        if (!batch.remixGtnh$isDrawing() || batch.remixGtnh$usedInts() == 0) return BatchCapture.EMPTY;
        // Building a display list or GTNHLib template can call draw without emitting a host draw.
        boolean angelica = RemixClient.angelicaLoaded();
        boolean recording = angelica ? GLStateManager.isRecordingDisplayList()
                || TessellatorManager.shouldInterceptDraw((Tessellator) batch) : glGetInteger(GL_LIST_INDEX) != 0;
        if (recording) return BatchCapture.EMPTY;
        if (!batch.remixGtnh$hasTexture()) return BatchCapture.NONE;
        if (!submitter.hasCaptureRoom()) return BatchCapture.OVER_BUDGET;
        var topology = topology(batch.remixGtnh$primitive());
        if (topology == null) return BatchCapture.NONE;
        var surface = currentSurface();
        if (surface == null) return BatchCapture.NONE;
        boolean blended = surface.surface().state().blended();
        boolean hasColor = batch.remixGtnh$hasColor();
        int currentColor = hasColor ? -1 : currentColor(angelica);
        var vertices = LegacyEntityVertices.decode(batch.remixGtnh$vertices(), batch.remixGtnh$usedInts(),
                hasColor, batch.remixGtnh$hasNormals(), topology, currentColor);
        if (vertices == null) return BatchCapture.NONE;
        if (!capturePart(owner, surface.surface(), new CapturedEntityGeometry(vertices, topology),
                source, camera, blended ? null : onPublished)) return BatchCapture.OVER_BUDGET;
        return captureKind(surface);
    }

    private static BatchCapture captureKind(CapturedSurface surface) {
        if (!surface.surface().state().blended()) return BatchCapture.DEPTH_WRITING;
        return surface.writesDepth() ? BatchCapture.BLENDED_DEPTH_WRITING : BatchCapture.BLENDED;
    }

    private boolean capturePart(Object owner, Surface surface, CapturedEntityGeometry geometry, WorldCamera source,
            SceneCamera camera, Runnable onPublished) {
        boolean viewModel = owner == viewModelOwner;
        boolean blended = surface.state().blended();
        var pose = viewModel ? source.currentViewModelToScene(camera) : source.currentModelToScene(camera);
        Runnable receipt = viewModel || blended ? () -> {
            if (viewModel) viewModelParts++;
            if (blended) blendedParts++;
            if (onPublished != null) onPublished.run();
        } : onPublished;
        return submitter.capture(owner, surface, geometry, pose, camera.originX(), camera.originZ(),
                viewModel ? InstanceCategoryBit.VIEW_MODEL : 0, receipt);
    }

    boolean acceptsTemplate(boolean blended) {
        return (!blended || captureBlended) && submitter.hasCaptureRoom();
    }

    void captureTemplate(Object owner, ResourceLocation texture, EntitySurface state,
            CapturedEntityGeometry geometry, WorldCamera source, SceneCamera camera, boolean tesr) {
        capturePart(owner, new Surface(0, texture, state), geometry, source, camera,
                tesr ? countCachedTesrPart : countInstancedTemplatePart);
    }

    static Topology topology(int drawMode) {
        return switch (drawMode) {
            case GL_QUADS -> Topology.QUADS;
            case GL_TRIANGLES -> Topology.TRIANGLES;
            default -> null;
        };
    }

    private CapturedSurface currentSurface() {
        boolean angelica = RemixClient.angelicaLoaded();
        int activeTexture = integerState(angelica, GL_ACTIVE_TEXTURE);
        if (activeTexture != GL_TEXTURE0) return null;
        int texture = angelica ? GLSMTextures.getBoundTextureForServerState(0) : glGetInteger(GL_TEXTURE_BINDING_2D);
        if (texture <= 0) return null;
        boolean textured = angelica ? GLSMEnable.glIsEnabled(GL_TEXTURE_2D) : glIsEnabled(GL_TEXTURE_2D);
        boolean blended = angelica ? GLSMEnable.glIsEnabled(GL_BLEND) : glIsEnabled(GL_BLEND);
        boolean depthTest = angelica ? GLSMEnable.glIsEnabled(GL_DEPTH_TEST) : glIsEnabled(GL_DEPTH_TEST);
        boolean writesDepth = angelica ? GLSMQueries.glGetBoolean(GL_DEPTH_WRITEMASK) : glGetBoolean(GL_DEPTH_WRITEMASK);
        int depthFunc = integerState(angelica, GL_DEPTH_FUNC);
        if (!textured || !depthTest || (depthFunc != GL_LESS && depthFunc != GL_LEQUAL)) return null;
        if (blended) {
            if (!captureBlended || (angelica ? GLSMEnable.glIsEnabled(GL_STENCIL_TEST) : glIsEnabled(GL_STENCIL_TEST))
                    || !supportsAlphaBlend(integerState(angelica, GL_BLEND_SRC_RGB), integerState(angelica, GL_BLEND_DST_RGB),
                            integerState(angelica, GL_BLEND_EQUATION_RGB), integerState(angelica, GL_BLEND_SRC_ALPHA),
                            integerState(angelica, GL_BLEND_DST_ALPHA), integerState(angelica, GL_BLEND_EQUATION_ALPHA))) return null;
        } else if (!writesDepth) {
            return null;
        }
        boolean alphaTest = angelica ? GLSMEnable.glIsEnabled(GL_ALPHA_TEST) : glIsEnabled(GL_ALPHA_TEST);
        int function = alphaTest ? integerState(angelica, GL_ALPHA_TEST_FUNC) : GL_ALWAYS;
        if (function == GL_ALWAYS) return new CapturedSurface(new Surface(texture, null, new EntitySurface(-1, blended)), writesDepth);
        if (function != GL_GREATER) return null;
        float reference = angelica ? GLSMQueries.glGetFloat(GL_ALPHA_TEST_REF) : glGetFloat(GL_ALPHA_TEST_REF);
        return new CapturedSurface(new Surface(texture, null, new EntitySurface(Math.round(reference * 255), blended)), writesDepth);
    }

    static boolean supportsAlphaBlend(int srcRgb, int dstRgb, int rgbEquation,
            int srcAlpha, int dstAlpha, int alphaEquation) {
        if (srcRgb != GL_SRC_ALPHA || dstRgb != GL_ONE_MINUS_SRC_ALPHA
                || rgbEquation != GL_FUNC_ADD || alphaEquation != GL_FUNC_ADD) return false;
        return (srcAlpha == GL_SRC_ALPHA && dstAlpha == GL_ONE_MINUS_SRC_ALPHA)
                || (srcAlpha == GL_ONE && (dstAlpha == GL_ZERO || dstAlpha == GL_ONE_MINUS_SRC_ALPHA));
    }

    private static int integerState(boolean angelica, int name) {
        return angelica ? GLSMQueries.glGetInteger(name) : glGetInteger(name);
    }

    static int currentColor(boolean angelica) {
        try (var stack = MemoryStack.stackPush()) {
            var color = stack.mallocFloat(4);
            if (angelica) GLSMQueries.glGetFloat(GL_CURRENT_COLOR, color);
            else glGetFloatv(GL_CURRENT_COLOR, color);
            return colorByte(color.get(3)) << 24 | colorByte(color.get(0)) << 16
                    | colorByte(color.get(1)) << 8 | colorByte(color.get(2));
        }
    }

    static int colorByte(float value) {
        return Math.round(255f * Math.max(0f, Math.min(1f, value)));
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
        return publish(world, camera, null);
    }

    int publish(World world, SceneCamera camera, Consumer<Object> onDropped) {
        resetPartCounts();
        return submitter.publish(owner -> owner == viewModelOwner || isPresent(owner, world), this::bindSurface,
                camera.originX(), camera.originZ(), onDropped);
    }

    int blendedParts() { return blendedParts; }
    int cachedTesrParts() { return cachedTesrParts; }
    int instancedTemplateParts() { return instancedTemplateParts; }
    int viewModelParts() { return viewModelParts; }
    Object viewModelOwner() { return viewModelOwner; }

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
        int textureId = surface.texture();
        if (surface.name() != null) {
            // Angelica may first load the named texture when the queued layer is flushed.
            var hostTexture = Minecraft.getMinecraft().getTextureManager().getTexture(surface.name());
            if (hostTexture == null) return null;
            textureId = hostTexture.getGlTextureId();
        }
        if (!glIsTexture(textureId)) return null;
        var resolved = new Surface(textureId, null, surface.state());
        var existing = materials.get(resolved);
        if (existing != null) return existing;
        if (materials.size() >= MAX_MATERIALS) return null;
        long albedo = blockAtlasAlbedo.applyAsLong(textureId);
        if (albedo == 0) {
            // The block atlas is uploaded and updated by terrain even when an entity is its first user this frame.
            var game = Minecraft.getMinecraft();
            if (game.getTextureMapBlocks().getGlTextureId() == textureId) return null;
            var hostItemAtlas = game.getTextureManager().getTexture(TextureMap.locationItemsTexture);
            if (hostItemAtlas != null && hostItemAtlas.getGlTextureId() == textureId) {
                albedo = itemAtlasAlbedo(textureId);
            } else {
                var texture = textures.computeIfAbsent(textureId, this::uploadTexture);
                if (texture != null) albedo = texture.handle();
            }
            if (albedo == 0) return null;
        }
        var blend = blends.computeIfAbsent(surface.state(), WorldEntityCapture::allocateBlend);
        var material = scene.entityMaterials().create(surface.state().material(NEXT_HASH.getAndIncrement(), albedo));
        var binding = new SurfaceBinding(material, blend.nativePtr);
        materials.put(resolved, binding);
        return binding;
    }

    private static InstanceInfoBlendEXT allocateBlend(EntitySurface state) {
        var blend = state.instanceBlend();
        if (blend.allocNative(0) == 0) throw new IllegalStateException("Unable to allocate entity surface state");
        return blend;
    }

    private Texture uploadTexture(int glTexture) {
        int width = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_HEIGHT);
        if (width <= 0 || height <= 0 || width > 2048 || height > 2048 || textures.size() >= MAX_TEXTURES) return null;
        int bytes = width * height * 4;
        if (bytes > MAX_TEXTURE_BYTES - textureBytes) return null;
        long handle = uploadTexture(glTexture, width, height, bytes);
        textureBytes += bytes;
        return new Texture(handle, bytes);
    }

    private long itemAtlasAlbedo(int glTexture) {
        if (itemAtlasSource != 0) return itemAtlasSource == glTexture ? itemAtlas : 0;
        itemAtlasSource = glTexture;
        int width = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_HEIGHT);
        int bytes = itemAtlasBytes(width, height);
        if (bytes == 0) return 0;
        try {
            itemAtlas = uploadTexture(glTexture, width, height, bytes);
        } catch (RuntimeException | LinkageError error) {
            RemixClient.LOG.warn("RTX Remix cannot import the item atlas ({}×{}).", width, height, error);
        }
        return itemAtlas;
    }

    static int itemAtlasBytes(int width, int height) {
        if (width <= 0 || height <= 0 || width > MAX_ITEM_ATLAS_BYTES / 4 / height) return 0;
        return width * height * 4;
    }

    boolean usesItemAtlas() { return itemAtlasSource != 0; }

    private long uploadTexture(int glTexture, int width, int height, int bytes) {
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
            return scene.textures().createFromMemory(TextureFromMemoryInfo.builder().hash(NEXT_HASH.getAndIncrement())
                    .size(width, height).pixelData(pixels).build());
        } finally {
            glPixelStorei(GL_PACK_ALIGNMENT, alignment);
            glPixelStorei(GL_PACK_ROW_LENGTH, rowLength);
            glPixelStorei(GL_PACK_SKIP_ROWS, skipRows);
            glPixelStorei(GL_PACK_SKIP_PIXELS, skipPixels);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer);
            MemoryUtil.memFree(pixels);
        }
    }

    void discardOwner(Object owner) { submitter.discardOwner(owner); }
    void discardCapture() { submitter.discardCapture(); }
    void clearWorld() {
        resetPartCounts();
        submitter.clearWorld();
    }

    private void resetPartCounts() {
        blendedParts = 0;
        cachedTesrParts = 0;
        instancedTemplateParts = 0;
        viewModelParts = 0;
    }

    void releaseTextures() {
        materials.clear();
        models.clear();
        var releases = textures.entrySet().stream().map(entry -> (Runnable) () -> {
            scene.textures().destroy(entry.getValue().handle());
            textureBytes -= entry.getValue().bytes();
            textures.remove(entry.getKey());
        }).toArray(Runnable[]::new);
        SceneCleanup.runAll(() -> SceneCleanup.runAll(releases), () -> {
            if (itemAtlas != 0) scene.textures().destroy(itemAtlas);
            itemAtlas = 0;
            itemAtlasSource = 0;
        }, () -> {
            blends.values().forEach(InstanceInfoBlendEXT::freeNative);
            blends.clear();
        });
    }

    private record CapturedSurface(Surface surface, boolean writesDepth) {}
    private record Surface(int texture, ResourceLocation name, EntitySurface state) {}
    private record Texture(long handle, int bytes) {}
    private record ModelGeometry(float scale, CapturedEntityGeometry geometry) {}
}
