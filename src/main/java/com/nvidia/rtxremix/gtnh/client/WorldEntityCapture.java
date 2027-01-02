package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.mixin.TextureMapAccessor;
import com.nvidia.rtxremix.gtnh.terrain.AtlasAnimations;
import com.nvidia.rtxremix.gtnh.terrain.AtlasMaterials;

import com.gtnewhorizons.angelica.glsm.GLStateManager;
import com.gtnewhorizons.angelica.glsm.GLSMEnable;
import com.gtnewhorizons.angelica.glsm.GLSMQueries;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.gtnewhorizon.gtnhlib.client.renderer.TessellatorManager;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.CapturedEntityGeometry.CutoutCoverage;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.core.ModEntitySurfaceCatalog;
import com.nvidia.rtxremix.gtnh.client.LegacyEntityVertices.Primitive;
import com.nvidia.rtxremix.core.RemixEntitySubmitter;
import com.nvidia.rtxremix.core.RemixEntitySubmitter.SurfaceBinding;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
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
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityBeacon;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntToLongFunction;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_FUNC;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_REF;
import static org.lwjgl.opengl.GL11.GL_CULL_FACE_MODE;
import static org.lwjgl.opengl.GL11.GL_CURRENT_COLOR;
import static org.lwjgl.opengl.GL11.GL_CW;
import static org.lwjgl.opengl.GL11.GL_FRONT;
import static org.lwjgl.opengl.GL11.GL_FRONT_FACE;
import static org.lwjgl.opengl.GL11.GL_LIST_INDEX;
import static org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_FILL;
import static org.lwjgl.opengl.GL11.GL_STENCIL_TEST;
import static org.lwjgl.opengl.GL45C.*;

/** Adapts ordinary Minecraft model draws to the shared entity scene. */
@Lwjgl3Aware
final class WorldEntityCapture {
    enum BatchCapture { NONE, DEPTH_WRITING, BLENDED }

    @FunctionalInterface
    interface BlockAtlasMaterialFactory {
        com.nvidia.rtxremix.MaterialInfo describe(int hostTexture, long hash, EntitySurface state);
    }

    private static final ResourceLocation ITEM_GLINT = new ResourceLocation("textures/misc/enchanted_item_glint.png");
    private static final int MAX_TEXTURES = 256;
    private static final int MAX_MATERIALS = 512;
    private static final int MAX_TEXTURE_BYTES = 64 * 1024 * 1024;
    private static final int MAX_ITEM_ATLAS_BYTES = 64 * 1024 * 1024;
    private static final int WHITE_TEXTURE_ID = -1;
    private static final float ZERO_THICKNESS_EPSILON = 1.0e-5f;
    private static final float ZERO_THICKNESS_SEPARATION = 0.0004f;
    private static final float COPLANAR_ITEM_QUAD_SEPARATION = 0.0004f;
    private static final int MAX_COPLANAR_ITEM_QUAD_LAYER = 8;
    private static final AtomicLong NEXT_HASH = new AtomicLong(1L << 54);
    private final RendererScene scene;
    private final EarlyEntityProbe earlyProbe;
    private final boolean captureBlended;
    private final IntToLongFunction blockAtlasAlbedo;
    private final BlockAtlasMaterialFactory blockAtlasMaterialFactory;
    private final RemixEntitySubmitter<Surface> submitter;
    private final EntityDepthMeshes depthMeshes = new EntityDepthMeshes();
    private final LegacyEntityVertices.BatchCache batches = new LegacyEntityVertices.BatchCache();
    private final Item2DMeshBuilder item2DMeshes = new Item2DMeshBuilder();
    private final Map<ModelRenderer, ModelGeometry> models = new WeakHashMap<>();
    private final Map<Integer, Texture> textures = new HashMap<>();
    private final Map<Surface, SurfaceBinding> materials = new HashMap<>();
    private final Map<EntitySurface, InstanceInfoBlendEXT> blends = new HashMap<>();
    private final Map<Item2DLayerKey, Integer> item2DLayers = new HashMap<>();
    private final Map<CoplanarQuadKey, Integer> coplanarItemQuads = new HashMap<>();
    private final Matrix4f partToClip = new Matrix4f();
    private final Matrix4f adjustedPose = new Matrix4f();
    private final float[] quadNormalScratch = new float[3];
    private int textureBytes;
    private int itemAtlasSource;
    private long itemAtlas;
    private CutoutCoverage itemAtlasCoverage;
    private AtlasMaterials itemPbr;
    final AtlasAnimations itemAnimations;
    private long whiteTexture;
    private int blendedParts;
    private int cachedTesrParts;
    private int instancedTemplateParts;
    private final Object viewModelOwner = new Object();
    private final java.util.Set<Object> seenInFrustum = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private int viewModelParts;
    private int pendingViewModelParts;
    private boolean firstPersonFallbackRequired;
    private String lastFirstPersonReject = "none";
    private int offFrustumParts;
    private EarlyPlayerShadow earlyShadow;
    private boolean offFrustumActive;
    private int offFrustumCategory;
    private boolean loggedSubmission;
    private final Runnable countCachedTesrPart = () -> cachedTesrParts++;
    private final Runnable countInstancedTemplatePart = () -> instancedTemplateParts++;

    WorldEntityCapture(MeshUploader uploader, RendererScene scene, boolean captureBlended, IntToLongFunction blockAtlasAlbedo,
            BlockAtlasMaterialFactory blockAtlasMaterialFactory, EarlyEntityProbe earlyProbe, AtlasAnimations itemAnimations) {
        this.itemAnimations = itemAnimations;
        this.earlyProbe = earlyProbe;
        this.scene = scene;
        this.captureBlended = captureBlended;
        this.blockAtlasAlbedo = blockAtlasAlbedo;
        this.blockAtlasMaterialFactory = blockAtlasMaterialFactory;
        submitter = scene.attachEntities(uploader, new RemixEntitySubmitter.DepthHost<>() {
            @Override
            public boolean includeInDepth(Surface surface) {
                return !surface.state().blended();
            }

            @Override
            public Object uploadDepth(FloatBuffer positions) {
                return depthMeshes.retain(positions);
            }

            @Override
            public void releaseDepth(Object depth) {
                depthMeshes.release(depth);
            }
        });
    }

    boolean captureModel(Object owner, ModelRenderer model, float scale, WorldCamera source, SceneCamera camera,
            boolean allowDepthOnly) {
        if (model.cubeList.isEmpty() || !submitter.hasCaptureRoom()) {
            if (owner == viewModelOwner) lastFirstPersonReject = model.cubeList.isEmpty() ? "model-empty" : "model-no-room";
            return false;
        }
        boolean angelica = RemixClient.angelicaLoaded();
        if (angelica ? GLStateManager.isRecordingDisplayList() : glGetInteger(GL_LIST_INDEX) != 0) {
            if (owner == viewModelOwner) lastFirstPersonReject = "model-recording";
            return false;
        }
        var surface = currentSurface(owner);
        if (surface == null) {
            if (owner == viewModelOwner) lastFirstPersonReject = "model-surface(" + diagnoseSurface() + ")";
            return false;
        }
        var modelGeom = cachedModelGeometry(model, scale);
        if (modelGeom.geometry == null) {
            if (owner == viewModelOwner) lastFirstPersonReject = "model-geom-null";
            return false;
        }
        int color = currentColor(angelica);
        var vertices = modelGeom.tinted(color);
        if (angelica) {
            var matrix = GLSMTextures.getTextures().getTextureUnitMatrix(0);
            if (matrix != null && (matrix.properties() & Matrix4fc.PROPERTY_IDENTITY) == 0) {
                vertices = vertices.withTextureTransform(matrix);
                if (vertices == null) {
                    if (owner == viewModelOwner) lastFirstPersonReject = "model-texmat-null";
                    return false;
                }
            }
        }
        if (!capturePart(owner, surface, vertices, source, camera, null)) {
            if (owner == viewModelOwner) lastFirstPersonReject = "model-capture-false";
            return false;
        }
        if (earlyShadow != null) earlyShadow.model(model, surface.texture(),
                !surface.state().blended() && surface.state().mode() == EntitySurface.Mode.STANDARD);
        return allowDepthOnly && angelica && canDepthOnlyModelPart(owner, surface, vertices);
    }

    boolean captureSkinLayer(Object owner, CapturedEntityGeometry geometry, WorldCamera source, SceneCamera camera) {
        if (geometry == null || !submitter.hasCaptureRoom(geometry.vertexCount())) return false;
        boolean angelica = RemixClient.angelicaLoaded();
        if (angelica ? GLStateManager.isRecordingDisplayList() : glGetInteger(GL_LIST_INDEX) != 0) return false;
        if (integerState(angelica, GL_ACTIVE_TEXTURE) != GL_TEXTURE0) return false;
        boolean depthTest = angelica ? GLSMEnable.glIsEnabled(GL_DEPTH_TEST) : glIsEnabled(GL_DEPTH_TEST);
        int depthFunc = integerState(angelica, GL_DEPTH_FUNC);
        if (!depthTest || (depthFunc != GL_LESS && depthFunc != GL_LEQUAL)) return false;
        int texture = angelica ? GLSMTextures.getBoundTextureForServerState(0) : glGetInteger(GL_TEXTURE_BINDING_2D);
        if (texture <= 0 && angelica) texture = glGetInteger(GL_TEXTURE_BINDING_2D);
        if (texture <= 0) return false;
        int color = currentColor(angelica);
        var vertices = color == -1 ? geometry : geometry.withUniformColor(color);
        if (angelica) {
            var matrix = GLSMTextures.getTextures().getTextureUnitMatrix(0);
            if (matrix != null && (matrix.properties() & Matrix4fc.PROPERTY_IDENTITY) == 0) {
                vertices = vertices.withTextureTransform(matrix);
                if (vertices == null) return false;
            }
        }
        // SimpleSkinBackport enables GL_BLEND around its extruded voxel display list, but the mesh
        // consists solely of solid extruded opaque texels and writes depth. Submit as opaque cutout
        // so the 3D hair/sleeves write into shapeDepth and receive full RTX lighting and shadows.
        var surface = new Surface(texture, null, new EntitySurface(26, false));
        return capturePart(owner, surface, vertices, source, camera, null);
    }

    boolean captureItemIn2D(Object owner, float u1, float v1, float u2, float v2,
            int iconWidth, int iconHeight, float thickness, WorldCamera source, SceneCamera camera) {
        if (!submitter.hasCaptureRoom()) {
            if (owner == viewModelOwner) lastFirstPersonReject = "item2d-no-room";
            return false;
        }
        boolean angelica = RemixClient.angelicaLoaded();
        if (angelica ? (GLStateManager.isRecordingDisplayList() || TessellatorManager.isCurrentlyCapturing())
                : glGetInteger(GL_LIST_INDEX) != 0) {
            if (owner == viewModelOwner) lastFirstPersonReject = "item2d-recording";
            return false;
        }
        var surface = currentSurface(owner);
        if (surface == null) {
            if (owner == viewModelOwner && isUncapturedFirstPersonDraw(angelica)) {
                lastFirstPersonReject = "item2d-surface(" + diagnoseSurface() + ")";
                firstPersonFallbackRequired = true;
            }
            return false;
        }
        var pose = owner == viewModelOwner ? source.currentViewModelToScene(camera) : source.currentModelToScene(camera);
        int layerIndex = nextItem2DLayer(owner, pose);
        var base = item2DMeshes.getOrBuild(u1, v1, u2, v2, iconWidth, iconHeight, thickness, layerIndex);
        if (base == null) {
            if (owner == viewModelOwner) lastFirstPersonReject = "item2d-geom-null";
            return false;
        }
        int color = currentColor(angelica);
        var vertices = color == -1 ? base : base.withUniformColor(color);
        if (angelica) {
            var matrix = GLSMTextures.getTextures().getTextureUnitMatrix(0);
            if (matrix != null && (matrix.properties() & Matrix4fc.PROPERTY_IDENTITY) == 0) {
                vertices = vertices.withTextureTransform(matrix);
                if (vertices == null) {
                    if (owner == viewModelOwner) lastFirstPersonReject = "item2d-texmat-null";
                    return false;
                }
            }
        }
        boolean ok = capturePart(owner, surface, vertices, source, camera, null);
        if (!ok && owner == viewModelOwner) lastFirstPersonReject = "item2d-capture-false";
        return ok;
    }

    private boolean canDepthOnlyModelPart(Object owner, Surface surface, CapturedEntityGeometry vertices) {
        if (!isOwnedDepthOnly(owner, surface, vertices)) return false;
        if (!unrestrictiveStencil(true) || GLSMEnable.glIsEnabled(GL_POLYGON_OFFSET_FILL)) return false;
        Matrix4fc texMatrix = GLSMTextures.getTextures().getTextureUnitMatrix(0);
        if (texMatrix != null && (texMatrix.properties() & Matrix4fc.PROPERTY_IDENTITY) == 0) return false;
        int alphaRef = surface.state().alphaReference();
        if (alphaRef >= 0 && Math.abs(GLSMQueries.glGetFloat(GL_ALPHA_TEST_REF) - 0.1f) >= 1.0e-4f) return false;
        return true;
    }

    BatchCapture captureTessellator(Object owner, TessellatorAccessor batch, WorldCamera source, SceneCamera camera,
            Runnable onPublished) {
        boolean hasTexture = batch.remixGtnh$hasTexture();
        boolean untexturedAllowed = !hasTexture && isUntexturedEmissiveOwner(owner);
        if (!submitter.hasCaptureRoom() || !batch.remixGtnh$isDrawing()
                || (!hasTexture && !untexturedAllowed)
                || batch.remixGtnh$usedInts() == 0) return BatchCapture.NONE;
        var primitive = Primitive.of(batch.remixGtnh$primitive());
        if (primitive == null) return BatchCapture.NONE;
        // Building a display list or GTNHLib template can call draw without emitting a host draw.
        boolean angelica = RemixClient.angelicaLoaded();
        boolean recording = angelica ? GLStateManager.isRecordingDisplayList()
                || TessellatorManager.shouldInterceptDraw((Tessellator) batch) : glGetInteger(GL_LIST_INDEX) != 0;
        if (recording) return BatchCapture.NONE;
        var surface = currentSurface(owner, true, untexturedAllowed);
        if (surface == null) {
            if (owner == viewModelOwner) {
                lastFirstPersonReject = "tess-surface(" + diagnoseSurface() + ")";
                if (isUncapturedFirstPersonDraw(angelica)) firstPersonFallbackRequired = true;
            }
            return BatchCapture.NONE;
        }
        boolean blended = surface.state().blended();
        boolean hasColor = batch.remixGtnh$hasColor();
        int currentColor = hasColor ? -1 : currentColor(angelica);
        Matrix4fc matrix = hasTexture && angelica ? GLSMTextures.getTextures().getTextureUnitMatrix(0) : null;
        if (matrix != null && (matrix.properties() & Matrix4fc.PROPERTY_IDENTITY) != 0) matrix = null;
        var vertices = batches.read(batch.remixGtnh$vertices(), batch.remixGtnh$usedInts(),
                hasTexture, hasColor, batch.remixGtnh$hasNormals(), primitive, currentColor, matrix);
        if (vertices == null || !capturePart(owner, surface, vertices, source, camera,
                blended ? null : onPublished)) {
            if (owner == viewModelOwner) {
                lastFirstPersonReject = vertices == null ? "tess-vertices-null" : "tess-capture-false";
                firstPersonFallbackRequired = true;
            }
            return BatchCapture.NONE;
        }
        return blended ? BatchCapture.BLENDED : BatchCapture.DEPTH_WRITING;
    }

    private boolean isUncapturedFirstPersonDraw(boolean angelica) {
        // Enchantment glint uses GL_DEPTH_FUNC == GL_EQUAL with additive blending; ignore glint overlays
        // so enchanted tools still render natively in RTX rather than dropping the entire hand back to host.
        int depthFunc = integerState(angelica, GL_DEPTH_FUNC);
        if (depthFunc == GL_EQUAL) return false;
        boolean writesDepth = angelica ? GLSMQueries.glGetBoolean(GL_DEPTH_WRITEMASK) : glGetBoolean(GL_DEPTH_WRITEMASK);
        boolean blended = angelica ? GLSMEnable.glIsEnabled(GL_BLEND) : glIsEnabled(GL_BLEND);
        return writesDepth || blended;
    }

    private boolean capturePart(Object owner, Surface surface, CapturedEntityGeometry geometry, WorldCamera source,
            SceneCamera camera, Runnable onPublished) {
        boolean viewModel = owner == viewModelOwner;
        boolean offFrustum = offFrustumActive && !viewModel;
        boolean blended = surface.state().blended();
        Matrix4fc pose = viewModel ? source.currentViewModelToScene(camera) : source.currentModelToScene(camera);
        var effectiveGeometry = geometry;
        Matrix4fc effectivePose = pose;
        boolean negativePose = pose.determinant3x3() < 0f;
        if (negativePose) {
            boolean angelica = RemixClient.angelicaLoaded();
            if (isFrontFaceInverted(angelica)) {
                // Mirrored 3D poses (e.g. Backhand offhand with glScalef(-1,1,1) + GL_FRONT / GL_CW):
                // L^-T * n already points outward, while world triangle winding is inverted.
                effectiveGeometry = effectiveGeometry.withFlippedWinding();
            } else {
                // Left-handed flat GUI-in-world poses (e.g. Storage Drawers glScalef(0.0625, 0.0625, -0.0001)
                // keeping standard GL_CCW / GL_BACK): world winding is already outward, while L^-T * n
                // points inward and det(L) can be near-singular (~-1e-7). Recondition the shortest column
                // into a right-handed positive-determinant pose and align normals with outward winding.
                int axis = shortestPoseAxis(pose);
                float columnScale = reconditionColumnScale(pose, axis);
                if (columnScale < 0f) {
                    adjustedPose.set(pose);
                    scalePoseColumn(adjustedPose, axis, columnScale);
                    effectivePose = adjustedPose;
                    effectiveGeometry = effectiveGeometry.withAxisReconditioned(axis, columnScale);
                }
            }
        }
        // Vanilla 1.7.10 TileEntityBeaconRenderer disables GL_CULL_FACE and emits Pass 2 (outer glow)
        // with inward-facing CW winding; flip Pass 2 winding so both core and glow face outward in RTX.
        if (owner instanceof TileEntityBeacon && blended) {
            effectiveGeometry = effectiveGeometry.withFlippedWinding();
        }
        // Enchantment glint draws at GL_EQUAL on the exact base tool/armor triangles; shift outward
        // slightly along vertex normals so the additive glint shell floats cleanly without BVH Z-fighting.
        if (surface.state().mode() == EntitySurface.Mode.ENCHANT_GLINT) {
            effectiveGeometry = effectiveGeometry.withNormalOffset(viewModel ? 0.0018f : 0.0025f);
        }
        // Multi-pass 2D item-atlas quads (e.g. GregTech items with overlays on Storage Drawers) emit
        // separate Tessellator batches at the exact same plane; nudge subsequent layers outward along
        // the world face normal to avoid BVH coplanar Z-fighting while preserving shared BLAS meshes.
        if (effectiveGeometry.vertexCount() == 4 && isItemAtlasTexture(surface.texture())) {
            int layer = nextCoplanarItemQuadLayer(owner, effectivePose, effectiveGeometry.singleQuadPlaneKey());
            if (layer > 0 && effectiveGeometry.firstFaceWorldNormal(effectivePose, quadNormalScratch)) {
                if (effectivePose != adjustedPose) {
                    adjustedPose.set(effectivePose);
                    effectivePose = adjustedPose;
                }
                float shift = Math.min(layer, MAX_COPLANAR_ITEM_QUAD_LAYER) * COPLANAR_ITEM_QUAD_SEPARATION;
                adjustedPose.m30(adjustedPose.m30() + quadNormalScratch[0] * shift);
                adjustedPose.m31(adjustedPose.m31() + quadNormalScratch[1] * shift);
                adjustedPose.m32(adjustedPose.m32() + quadNormalScratch[2] * shift);
            }
        }
        if (!offFrustum) {
            seenInFrustum.add(owner);
            if (earlyProbe != null) earlyProbe.observe(owner, effectivePose, effectiveGeometry, surface.texture(), surface.state());
        }
        int category = viewModel ? InstanceCategoryBit.VIEW_MODEL : (offFrustum ? offFrustumCategory : 0);
        if (earlyShadow != null && surface.state().alphaReference() >= 0
                && surface.state().mode() == EntitySurface.Mode.STANDARD) {
            // The submitter intentionally drops fully transparent outer skins. Do not count a draw
            // which cannot produce a receipt, and never let an empty base limb prove the body.
            var cached = textures.get(surface.texture());
            if (cached != null && cached.coverage() != null && cached.coverage().empty(effectiveGeometry)) {
                earlyShadow.verifiedEmpty();
                return false;
            }
        }
        boolean includeInDepth = !viewModel && !offFrustum;
        Runnable receipt = viewModel || blended || offFrustum ? () -> {
            if (viewModel) viewModelParts++;
            if (offFrustum) offFrustumParts++;
            if (blended) blendedParts++;
            if (onPublished != null) onPublished.run();
        } : onPublished;
        // View models can share a GL albedo with a previously published entity (notably the player shadow).
        // Keep standalone hand materials separate, while atlases retain the shared terrain/item mesh keys.
        if (viewModel && (surface.state().mode() == EntitySurface.Mode.STANDARD
                || surface.state().mode() == EntitySurface.Mode.DOUSED)
                && surface.texture() != WHITE_TEXTURE_ID && !isItemAtlasTexture(surface.texture())
                && (surface.texture() == 0 || blockAtlasAlbedo.applyAsLong(surface.texture()) == 0)
                && !TextureMap.locationItemsTexture.equals(surface.name())
                && !TextureMap.locationBlocksTexture.equals(surface.name())) {
            surface = new Surface(surface.texture(), surface.name(), surface.state(), true);
        }
        boolean captured = submitter.capture(owner, surface, effectiveGeometry, effectivePose, camera.originX(), camera.originZ(),
                category, includeInDepth, receipt);
        if (earlyShadow != null) earlyShadow.record(owner, category, captured);
        if (captured && viewModel) pendingViewModelParts++;
        return captured;
    }

    private static boolean isFrontFaceInverted(boolean angelica) {
        return isFrontFaceInverted(integerState(angelica, GL_FRONT_FACE), integerState(angelica, GL_CULL_FACE_MODE));
    }

    static boolean isFrontFaceInverted(int frontFace, int cullFaceMode) {
        return (frontFace == GL_CW) ^ (cullFaceMode == GL_FRONT);
    }

    static int shortestPoseAxis(Matrix4fc pose) {
        float l0 = pose.m00() * pose.m00() + pose.m01() * pose.m01() + pose.m02() * pose.m02();
        float l1 = pose.m10() * pose.m10() + pose.m11() * pose.m11() + pose.m12() * pose.m12();
        float l2 = pose.m20() * pose.m20() + pose.m21() * pose.m21() + pose.m22() * pose.m22();
        if (l2 <= l0 && l2 <= l1) return 2;
        return l0 <= l1 ? 0 : 1;
    }

    static float reconditionColumnScale(Matrix4fc pose, int axis) {
        float s0 = (float) Math.sqrt(pose.m00() * pose.m00() + pose.m01() * pose.m01() + pose.m02() * pose.m02());
        float s1 = (float) Math.sqrt(pose.m10() * pose.m10() + pose.m11() * pose.m11() + pose.m12() * pose.m12());
        float s2 = (float) Math.sqrt(pose.m20() * pose.m20() + pose.m21() * pose.m21() + pose.m22() * pose.m22());
        float sAxis = axis == 0 ? s0 : (axis == 1 ? s1 : s2);
        float sTarget = axis == 0 ? (float) Math.sqrt((double) s1 * s2)
                : (axis == 1 ? (float) Math.sqrt((double) s0 * s2) : (float) Math.sqrt((double) s0 * s1));
        if (!(sAxis > 1.0e-12f) || !Float.isFinite(sTarget) || !(sTarget > 0f)) return 0f;
        float ratio = sTarget / sAxis;
        if (!Float.isFinite(ratio) || !(ratio > 0f)) return 0f;
        int exp = Math.max(0, Math.min(20, Math.getExponent(ratio)));
        return -Math.scalb(1.0f, exp);
    }

    static void scalePoseColumn(Matrix4f pose, int axis, float scale) {
        switch (axis) {
            case 0 -> { pose.m00(pose.m00() * scale); pose.m01(pose.m01() * scale); pose.m02(pose.m02() * scale); }
            case 1 -> { pose.m10(pose.m10() * scale); pose.m11(pose.m11() * scale); pose.m12(pose.m12() * scale); }
            case 2 -> { pose.m20(pose.m20() * scale); pose.m21(pose.m21() * scale); pose.m22(pose.m22() * scale); }
            default -> throw new IllegalArgumentException("Invalid pose axis: " + axis);
        }
    }

    private int nextCoplanarItemQuadLayer(Object owner, Matrix4fc pose, long planeKey) {
        var key = new CoplanarQuadKey(System.identityHashCode(owner), poseHash(pose), planeKey);
        int next = coplanarItemQuads.getOrDefault(key, 0);
        coplanarItemQuads.put(key, next + 1);
        return next;
    }

    boolean captureEarlyPart(Object owner, int texture, CapturedEntityGeometry geometry, Matrix4fc pose,
            SceneCamera camera) {
        seenInFrustum.add(owner);
        // Pass 0 either owns the frame or runs the original host draws. Neither
        // path replays the late per-model depth mask.
        return submitter.capture(owner, new Surface(texture, null, new EntitySurface(26, false)), geometry,
                pose, camera.originX(), camera.originZ(), 0, false, null);
    }

    boolean acceptsTemplate(boolean blended) {
        return (!blended || captureBlended) && submitter.hasCaptureRoom();
    }

    private boolean lastTemplateCaptured;

    boolean captureTemplate(Object owner, ResourceLocation texture, EntitySurface state,
            CapturedEntityGeometry geometry, WorldCamera source, SceneCamera camera, boolean tesr,
            boolean allowDepthOnly) {
        var surface = new Surface(0, texture, state);
        lastTemplateCaptured = capturePart(owner, surface, geometry, source, camera,
                tesr ? countCachedTesrPart : countInstancedTemplatePart);
        if (!lastTemplateCaptured) return false;
        return allowDepthOnly && isOwnedDepthOnly(owner, surface, geometry);
    }

    boolean lastTemplateCaptured() { return lastTemplateCaptured; }

    boolean canDepthOnlyTemplate(Object owner, ResourceLocation texture, EntitySurface state,
            CapturedEntityGeometry geometry) {
        var surface = new Surface(0, texture, state);
        return submitter.hasCaptureRoom(geometry.vertexCount()) && isOwnedDepthOnly(owner, surface, geometry);
    }

    private boolean isOwnedDepthOnly(Object owner, Surface surface, CapturedEntityGeometry geometry) {
        return owner != viewModelOwner && !surface.state().blended()
                && isPresent(owner, Minecraft.getMinecraft().theWorld)
                && submitter.hasResidentDepthMesh(surface, geometry);
    }

    private Surface currentSurface(Object owner) {
        return currentSurface(owner, false, false);
    }

    private Surface currentSurface(Object owner, boolean isTessellator, boolean allowUntextured) {
        boolean angelica = RemixClient.angelicaLoaded();
        int activeTexture = integerState(angelica, GL_ACTIVE_TEXTURE);
        if (activeTexture != GL_TEXTURE0) return null;
        boolean textured = angelica ? GLSMEnable.glIsEnabled(GL_TEXTURE_2D) : glIsEnabled(GL_TEXTURE_2D);
        int texture;
        if (!textured) {
            if (!allowUntextured) return null;
            texture = WHITE_TEXTURE_ID;
        } else {
            texture = angelica ? GLSMTextures.getBoundTextureForServerState(0) : glGetInteger(GL_TEXTURE_BINDING_2D);
            if (texture <= 0) {
                if (!allowUntextured) return null;
                texture = WHITE_TEXTURE_ID;
            }
        }
        boolean blended = angelica ? GLSMEnable.glIsEnabled(GL_BLEND) : glIsEnabled(GL_BLEND);
        boolean depthTest = angelica ? GLSMEnable.glIsEnabled(GL_DEPTH_TEST) : glIsEnabled(GL_DEPTH_TEST);
        boolean writesDepth = angelica ? GLSMQueries.glGetBoolean(GL_DEPTH_WRITEMASK) : glGetBoolean(GL_DEPTH_WRITEMASK);
        int depthFunc = integerState(angelica, GL_DEPTH_FUNC);
        boolean equalDepthOverlay = depthFunc == GL_EQUAL && blended;
        if (!depthTest || (depthFunc != GL_LESS && depthFunc != GL_LEQUAL && !equalDepthOverlay)) return null;
        boolean enchantGlint = false;
        boolean additiveModGlow = false;
        if (blended) {
            if (!captureBlended || !unrestrictiveStencil(angelica)) return null;
            int srcRgb = integerState(angelica, GL_BLEND_SRC_RGB);
            int dstRgb = integerState(angelica, GL_BLEND_DST_RGB);
            int rgbEq = integerState(angelica, GL_BLEND_EQUATION_RGB);
            int srcAlpha = integerState(angelica, GL_BLEND_SRC_ALPHA);
            int dstAlpha = integerState(angelica, GL_BLEND_DST_ALPHA);
            int alphaEq = integerState(angelica, GL_BLEND_EQUATION_ALPHA);
            if (equalDepthOverlay && supportsAdditiveGlintBlend(srcRgb, dstRgb, rgbEq, alphaEq,
                    texture, glintTextureId())) {
                enchantGlint = true;
            } else if (supportsAdditiveModGlowBlend(srcRgb, dstRgb, rgbEq, alphaEq)
                    && isAdditiveGlowOwner(owner)) {
                additiveModGlow = true;
            } else if (!supportsAlphaBlend(srcRgb, dstRgb, rgbEq, srcAlpha, dstAlpha, alphaEq)) {
                return null;
            }
        } else if (!writesDepth) {
            return null;
        }
        if (enchantGlint) {
            return new Surface(texture, null, new EntitySurface(-1, true, EntitySurface.Mode.ENCHANT_GLINT));
        }
        if (additiveModGlow) {
            return new Surface(texture, null, new EntitySurface(-1, true, EntitySurface.Mode.ADDITIVE_GLOW));
        }
        boolean alphaTest = angelica ? GLSMEnable.glIsEnabled(GL_ALPHA_TEST) : glIsEnabled(GL_ALPHA_TEST);
        int function = alphaTest ? integerState(angelica, GL_ALPHA_TEST_FUNC) : GL_ALWAYS;
        if (function != GL_ALWAYS && function != GL_GREATER) return null;
        int alphaRef = function == GL_ALWAYS ? -1
                : Math.round((angelica ? GLSMQueries.glGetFloat(GL_ALPHA_TEST_REF) : glGetFloat(GL_ALPHA_TEST_REF)) * 255);
        // Modded 2D tools (Tinkers' FlexibleToolRenderer, GT MetaGeneratedToolRenderer / GeneratedItemRenderer)
        // enable GL_BLEND on pixel-art item-atlas sprites while still writing depth and alpha-testing.
        // Promote them to hardware opaque alpha-cutout so 64-128 extruded slices never exhaust translucent
        // bounce limits or skip coplanar layers via ray self-intersection offsets.
        boolean effectiveBlended = shouldPromoteItemAtlasToCutout(
                blended, writesDepth, alphaRef, isItemAtlasTexture(texture), RemixClient.isCurrentHeldItemBlock())
                ? false : blended;
        EntitySurface.Mode mode = classifySurfaceMode(owner, effectiveBlended,
                RemixClient.isCurrentHeldItemDoused(), isTessellator);
        return new Surface(texture, null, new EntitySurface(alphaRef, effectiveBlended, mode));
    }

    static boolean shouldPromoteItemAtlasToCutout(boolean blended, boolean writesDepth, int alphaRef,
            boolean itemAtlasTexture, boolean heldItemBlock) {
        return blended && writesDepth && alphaRef >= 16 && itemAtlasTexture && !heldItemBlock;
    }

    private boolean isItemAtlasTexture(int glTexture) {
        if (glTexture <= 0) return false;
        if (itemAtlasSource != 0) return glTexture == itemAtlasSource;
        var game = Minecraft.getMinecraft();
        if (game == null || game.getTextureManager() == null) return false;
        var hostItemAtlas = game.getTextureManager().getTexture(TextureMap.locationItemsTexture);
        return hostItemAtlas != null && hostItemAtlas.getGlTextureId() == glTexture;
    }

    private int nextItem2DLayer(Object owner, Matrix4fc pose) {
        var key = new Item2DLayerKey(System.identityHashCode(owner), poseHash(pose));
        int next = item2DLayers.getOrDefault(key, 0);
        item2DLayers.put(key, next + 1);
        return next;
    }

    private static long poseHash(Matrix4fc m) {
        long h = 1469598103934665603L;
        h = mixPose(h, m.m00()); h = mixPose(h, m.m01()); h = mixPose(h, m.m02());
        h = mixPose(h, m.m10()); h = mixPose(h, m.m11()); h = mixPose(h, m.m12());
        h = mixPose(h, m.m20()); h = mixPose(h, m.m21()); h = mixPose(h, m.m22());
        h = mixPose(h, m.m30()); h = mixPose(h, m.m31()); h = mixPose(h, m.m32());
        return h;
    }

    private static long mixPose(long h, float v) {
        return (h ^ Math.round(v * 2048.0f)) * 1099511628211L;
    }

    private static volatile Class<?> cachedBaseMteClass;
    private static volatile Method cachedGetMetaTileEntity;

    static String extractGtMetaTileClass(Object owner) {
        if (owner == null) return null;
        Class<?> cls = owner.getClass();
        if (!cls.getName().endsWith(".BaseMetaTileEntity")) return null;
        try {
            Method m = cachedGetMetaTileEntity;
            if (m == null || cachedBaseMteClass != cls) {
                m = cls.getMethod("getMetaTileEntity");
                cachedBaseMteClass = cls;
                cachedGetMetaTileEntity = m;
            }
            Object mte = m.invoke(owner);
            return mte == null ? null : mte.getClass().getName();
        } catch (Exception ignored) {
            return null;
        }
    }

    static EntitySurface.Mode classifySurfaceMode(Object owner, boolean blended, boolean heldItemDoused) {
        return classifySurfaceMode(owner, blended, heldItemDoused, false);
    }

    static EntitySurface.Mode classifySurfaceMode(Object owner, boolean blended, boolean heldItemDoused,
            boolean isTessellator) {
        if (owner instanceof TileEntityBeacon) {
            return blended ? EntitySurface.Mode.EMISSIVE : EntitySurface.Mode.EMISSIVE_CUTOUT;
        }
        if (owner != null && ModEntitySurfaceCatalog.isGlowingModOwner(
                owner.getClass().getName(), extractGtMetaTileClass(owner), blended, isTessellator)) {
            return EntitySurface.Mode.MOD_GLOW;
        }
        if (heldItemDoused) {
            return EntitySurface.Mode.DOUSED;
        }
        return EntitySurface.Mode.STANDARD;
    }

    static boolean isUntexturedEmissiveOwner(Object owner) {
        if (owner == null) return false;
        return ModEntitySurfaceCatalog.isUntexturedEmissiveOwner(
                owner.getClass().getName(), extractGtMetaTileClass(owner));
    }

    static boolean isAdditiveGlowOwner(Object owner) {
        if (owner == null) return false;
        return ModEntitySurfaceCatalog.allowsAdditiveGlow(
                owner.getClass().getName(), extractGtMetaTileClass(owner));
    }

    static boolean isGlowingModOwnerClass(String className, boolean blended, boolean isTessellator) {
        return ModEntitySurfaceCatalog.isGlowingModOwner(className, null, blended, isTessellator);
    }

    private String diagnoseSurface() {
        boolean angelica = RemixClient.angelicaLoaded();
        int activeTexture = integerState(angelica, GL_ACTIVE_TEXTURE);
        if (activeTexture != GL_TEXTURE0) return "activeTex=0x" + Integer.toHexString(activeTexture);
        int texture = angelica ? GLSMTextures.getBoundTextureForServerState(0) : glGetInteger(GL_TEXTURE_BINDING_2D);
        if (texture <= 0) return "tex=" + texture;
        boolean textured = angelica ? GLSMEnable.glIsEnabled(GL_TEXTURE_2D) : glIsEnabled(GL_TEXTURE_2D);
        boolean blended = angelica ? GLSMEnable.glIsEnabled(GL_BLEND) : glIsEnabled(GL_BLEND);
        boolean depthTest = angelica ? GLSMEnable.glIsEnabled(GL_DEPTH_TEST) : glIsEnabled(GL_DEPTH_TEST);
        boolean writesDepth = angelica ? GLSMQueries.glGetBoolean(GL_DEPTH_WRITEMASK) : glGetBoolean(GL_DEPTH_WRITEMASK);
        int depthFunc = integerState(angelica, GL_DEPTH_FUNC);
        if (!textured) return "tex2d=false";
        if (!depthTest) return "depthTest=false";
        if (depthFunc != GL_LESS && depthFunc != GL_LEQUAL) return "depthFunc=0x" + Integer.toHexString(depthFunc);
        if (blended) {
            if (!captureBlended) return "blend-disabled";
            if (!unrestrictiveStencil(angelica)) return "blend-stencil";
            return "blend(" + integerState(angelica, GL_BLEND_SRC_RGB) + "," + integerState(angelica, GL_BLEND_DST_RGB)
                    + "," + integerState(angelica, GL_BLEND_SRC_ALPHA) + "," + integerState(angelica, GL_BLEND_DST_ALPHA) + ")";
        }
        if (!writesDepth) return "depthWrite=false";
        boolean alphaTest = angelica ? GLSMEnable.glIsEnabled(GL_ALPHA_TEST) : glIsEnabled(GL_ALPHA_TEST);
        int function = alphaTest ? integerState(angelica, GL_ALPHA_TEST_FUNC) : GL_ALWAYS;
        return "alphaFunc=0x" + Integer.toHexString(function);
    }

    static boolean unrestrictiveStencil(boolean angelica) {
        boolean enabled = angelica ? GLSMEnable.glIsEnabled(GL_STENCIL_TEST) : glIsEnabled(GL_STENCIL_TEST);
        return !enabled || unrestrictiveStencil(true, integerState(angelica, GL_STENCIL_FUNC),
                integerState(angelica, GL_STENCIL_BACK_FUNC));
    }

    static boolean unrestrictiveStencil(boolean enabled, int frontFunc, int backFunc) {
        return !enabled || (frontFunc == GL_ALWAYS && backFunc == GL_ALWAYS);
    }

    static boolean supportsAlphaBlend(int srcRgb, int dstRgb, int rgbEquation,
            int srcAlpha, int dstAlpha, int alphaEquation) {
        if (srcRgb != GL_SRC_ALPHA || dstRgb != GL_ONE_MINUS_SRC_ALPHA
                || rgbEquation != GL_FUNC_ADD || alphaEquation != GL_FUNC_ADD) return false;
        return (srcAlpha == GL_SRC_ALPHA && dstAlpha == GL_ONE_MINUS_SRC_ALPHA)
                || (srcAlpha == GL_ONE && (dstAlpha == GL_ZERO || dstAlpha == GL_ONE_MINUS_SRC_ALPHA));
    }

    // Mod overlays can use the same depth and blend state. Only the live glint texture
    // warrants an emissive shell. Do not bind a texture or retain its GL name across reloads.
    private static int glintTextureId() {
        var game = Minecraft.getMinecraft();
        if (game == null || game.getTextureManager() == null) return 0;
        var glint = game.getTextureManager().getTexture(ITEM_GLINT);
        return glint == null || glint == TextureUtil.missingTexture ? 0 : glint.getGlTextureId();
    }

    static boolean supportsAdditiveGlintBlend(int srcRgb, int dstRgb, int rgbEquation, int alphaEquation,
            int boundTexture, int glintTexture) {
        return boundTexture > 0 && boundTexture == glintTexture && srcRgb == GL_SRC_COLOR && dstRgb == GL_ONE
                && rgbEquation == GL_FUNC_ADD && alphaEquation == GL_FUNC_ADD;
    }

    static boolean supportsAdditiveModGlowBlend(int srcRgb, int dstRgb, int rgbEquation, int alphaEquation) {
        return (srcRgb == GL_SRC_ALPHA || srcRgb == GL_ONE) && dstRgb == GL_ONE
                && rgbEquation == GL_FUNC_ADD && alphaEquation == GL_FUNC_ADD;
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

    static int currentColorAbgr(boolean angelica) {
        try (var stack = MemoryStack.stackPush()) {
            var color = stack.mallocFloat(4);
            if (angelica) GLSMQueries.glGetFloat(GL_CURRENT_COLOR, color);
            else glGetFloatv(GL_CURRENT_COLOR, color);
            return colorByte(color.get(3)) << 24 | colorByte(color.get(2)) << 16
                    | colorByte(color.get(1)) << 8 | colorByte(color.get(0));
        }
    }

    static int colorByte(float value) {
        return Math.round(255f * Math.max(0f, Math.min(1f, value)));
    }

    CapturedEntityGeometry modelGeometry(ModelRenderer model, float scale) {
        return cachedModelGeometry(model, scale).geometry;
    }

    private ModelGeometry cachedModelGeometry(ModelRenderer model, float scale) {
        var geometry = models.get(model);
        if (geometry == null || !geometry.matches(model, scale)) {
            geometry = new ModelGeometry(model, scale, readModel(model, scale));
            models.put(model, geometry);
        }
        return geometry;
    }

    static CapturedEntityGeometry readModel(ModelRenderer model, float scale) {
        int boxes = model.cubeList.size();
        if (boxes > CapturedEntityGeometry.MAX_VERTICES / 24) return null;
        var boxQuads = new java.util.ArrayList<net.minecraft.client.model.TexturedQuad[]>(boxes);
        for (Object item : model.cubeList) {
            // Custom ModelBox subclasses can emit different geometry than their inherited quads.
            if (item == null || item.getClass() != ModelBox.class) return null;
            var quads = ((ModelBoxAccessor) item).remixGtnh$quads();
            if (quads == null) return null;
            boxQuads.add(quads);
        }
        return readModelBoxes(boxQuads, scale);
    }

    static CapturedEntityGeometry readModelBoxes(java.util.List<net.minecraft.client.model.TexturedQuad[]> boxQuads,
            float scale) {
        int boxes = boxQuads.size();
        if (boxes > CapturedEntityGeometry.MAX_VERTICES / 24) return null;
        var input = ByteBuffer.allocate(boxes * 24 * 32).order(ByteOrder.LITTLE_ENDIAN);
        for (var quads : boxQuads) {
            if (quads == null) return null;
            boolean flatBox = isZeroThicknessBox(quads, scale);
            for (var quad : quads) {
                if (quad.vertexPositions.length != 4 || input.remaining() < 4 * 32) return null;
                float x0 = (float) quad.vertexPositions[0].vector3D.xCoord * scale;
                float y0 = (float) quad.vertexPositions[0].vector3D.yCoord * scale;
                float z0 = (float) quad.vertexPositions[0].vector3D.zCoord * scale;
                float x1 = (float) quad.vertexPositions[1].vector3D.xCoord * scale;
                float y1 = (float) quad.vertexPositions[1].vector3D.yCoord * scale;
                float z1 = (float) quad.vertexPositions[1].vector3D.zCoord * scale;
                float x2 = (float) quad.vertexPositions[2].vector3D.xCoord * scale;
                float y2 = (float) quad.vertexPositions[2].vector3D.yCoord * scale;
                float z2 = (float) quad.vertexPositions[2].vector3D.zCoord * scale;
                float x3 = (float) quad.vertexPositions[3].vector3D.xCoord * scale;
                float y3 = (float) quad.vertexPositions[3].vector3D.yCoord * scale;
                float z3 = (float) quad.vertexPositions[3].vector3D.zCoord * scale;
                // Compute face normal from diagonals; skip zero-area degenerate edge quads on flat boxes (e.g. ModelBook).
                float ax = x2 - x0, ay = y2 - y0, az = z2 - z0;
                float bx = x3 - x1, by = y3 - y1, bz = z3 - z1;
                float nx = ay * bz - az * by;
                float ny = az * bx - ax * bz;
                float nz = ax * by - ay * bx;
                float lenSq = nx * nx + ny * ny + nz * nz;
                if (flatBox && lenSq < 1.0e-12f) continue;
                float ox = 0f, oy = 0f, oz = 0f;
                if (flatBox && lenSq >= 1.0e-12f) {
                    // Separate coplanar opposite-facing sheets on zero-thickness boxes to eliminate BVH Z-fighting.
                    float inv = ZERO_THICKNESS_SEPARATION / (float) Math.sqrt(lenSq);
                    ox = nx * inv;
                    oy = ny * inv;
                    oz = nz * inv;
                }
                input.putFloat(x0 + ox).putFloat(y0 + oy).putFloat(z0 + oz)
                        .putFloat(quad.vertexPositions[0].texturePositionX).putFloat(quad.vertexPositions[0].texturePositionY)
                        .putInt(-1).putLong(0);
                input.putFloat(x1 + ox).putFloat(y1 + oy).putFloat(z1 + oz)
                        .putFloat(quad.vertexPositions[1].texturePositionX).putFloat(quad.vertexPositions[1].texturePositionY)
                        .putInt(-1).putLong(0);
                input.putFloat(x2 + ox).putFloat(y2 + oy).putFloat(z2 + oz)
                        .putFloat(quad.vertexPositions[2].texturePositionX).putFloat(quad.vertexPositions[2].texturePositionY)
                        .putInt(-1).putLong(0);
                input.putFloat(x3 + ox).putFloat(y3 + oy).putFloat(z3 + oz)
                        .putFloat(quad.vertexPositions[3].texturePositionX).putFloat(quad.vertexPositions[3].texturePositionY)
                        .putInt(-1).putLong(0);
            }
        }
        if (input.position() == 0) return null;
        byte[] outputBytes = new byte[input.position() / 32 * HardcodedVertex.STRIDE];
        var output = ByteBuffer.wrap(outputBytes).order(ByteOrder.nativeOrder());
        TerrainVertexFormat.FORGE.transcode(input.flip(), output);
        return CapturedEntityGeometry.adopt(outputBytes, Topology.QUADS);
    }

    private static boolean isZeroThicknessBox(net.minecraft.client.model.TexturedQuad[] quads, float scale) {
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (var quad : quads) {
            if (quad == null || quad.vertexPositions == null) continue;
            for (var v : quad.vertexPositions) {
                float x = (float) v.vector3D.xCoord * scale;
                float y = (float) v.vector3D.yCoord * scale;
                float z = (float) v.vector3D.zCoord * scale;
                if (x < minX) minX = x; if (x > maxX) maxX = x;
                if (y < minY) minY = y; if (y > maxY) maxY = y;
                if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
            }
        }
        return (maxX - minX) < ZERO_THICKNESS_EPSILON
                || (maxY - minY) < ZERO_THICKNESS_EPSILON
                || (maxZ - minZ) < ZERO_THICKNESS_EPSILON;
    }

    int publish(World world, SceneCamera camera) {
        resetPartCounts();
        int parts = submitter.publish(owner -> owner == viewModelOwner || isPresent(owner, world), this::bindSurface,
                camera.originX(), camera.originZ());
        if (parts != 0 && !loggedSubmission) {
            RemixClient.LOG.info("RTX Remix submitted {} world entity parts ({} depth parts).",
                    parts, submitter.submittedDepth().size());
            loggedSubmission = true;
        }
        return parts;
    }

    String depthUploadStats() {
        return submitter.deferredDepthMeshes() + " deferred entity depth uploads, "
                + submitter.promotedDepthMeshes() + " later required, " + depthMeshes.stats();
    }

    void collectSubmittedDepth(GeometryDepthMask.ShapeBatch shapes, SceneCamera camera) {
        var parts = submitter.submittedDepth();
        for (int i = 0, count = parts.size(); i < count; i++) {
            var part = parts.get(i);
            camera.modelToRaster(part.pose(), part.originX(), part.originZ(), partToClip);
            depthMeshes.collect(shapes, (EntityDepthMeshes.Mesh) part.geometry(), partToClip);
        }
    }

    void beginFrame() {
        seenInFrustum.clear();
        item2DLayers.clear();
        coplanarItemQuads.clear();
        offFrustumActive = false;
        offFrustumCategory = 0;
    }

    void markSeenInFrustum(Object owner) {
        if (owner != null && owner != viewModelOwner) seenInFrustum.add(owner);
    }

    boolean wasSeenInFrustum(Object owner) {
        return seenInFrustum.contains(owner);
    }

    int seenInFrustumCount() {
        return seenInFrustum.size();
    }

    void beginOffFrustumCapture(int category) {
        offFrustumActive = true;
        offFrustumCategory = category;
    }

    void endOffFrustumCapture() {
        offFrustumActive = false;
        offFrustumCategory = 0;
    }

    boolean isOffFrustumActive() { return offFrustumActive; }
    int offFrustumCategory() { return offFrustumCategory; }

    boolean hasShadowSkin(int id) { return id > 0 && textures.containsKey(id); }
    EarlyPlayerShadow earlyShadow() { return earlyShadow; }
    void observeEarlyShadow(EarlyPlayerShadow proof) { earlyShadow = proof; }

    void beginFirstPersonCapture(boolean forceHostFallback) {
        item2DLayers.clear();
        coplanarItemQuads.clear();
        pendingViewModelParts = 0;
        firstPersonFallbackRequired = forceHostFallback;
        lastFirstPersonReject = "none";
    }

    void markFirstPersonFallback() {
        firstPersonFallbackRequired = true;
    }

    boolean canOwnFirstPersonHand() {
        return pendingViewModelParts > 0 && !firstPersonFallbackRequired;
    }

    int pendingViewModelParts() { return pendingViewModelParts; }
    boolean isFirstPersonFallbackRequired() { return firstPersonFallbackRequired; }
    String lastFirstPersonReject() { return lastFirstPersonReject; }

    int blendedParts() { return blendedParts; }
    int cachedTesrParts() { return cachedTesrParts; }
    int instancedTemplateParts() { return instancedTemplateParts; }
    int viewModelParts() { return viewModelParts; }
    int offFrustumParts() { return offFrustumParts; }
    Object viewModelOwner() { return viewModelOwner; }

    private static boolean isPresent(Object owner, World world) {
        if (owner instanceof Entity entity) {
            return entity.worldObj == world && !entity.isDead
                    && (entity == Minecraft.getMinecraft().thePlayer
                            || world.getEntityByID(entity.getEntityId()) == entity);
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
        if (textureId == WHITE_TEXTURE_ID) {
            var resolved = new Surface(WHITE_TEXTURE_ID, null, surface.state());
            var existing = materials.get(resolved);
            if (existing != null) return existing;
            if (materials.size() >= MAX_MATERIALS) return null;
            long albedo = ensureWhiteTexture();
            if (albedo == 0) return null;
            var blend = blends.computeIfAbsent(surface.state(), WorldEntityCapture::allocateBlend);
            var material = scene.entityMaterials().create(surface.state().material(NEXT_HASH.getAndIncrement(), albedo));
            var binding = new SurfaceBinding(material, blend.nativePtr);
            materials.put(resolved, binding);
            return binding;
        }
        if (!glIsTexture(textureId)) return null;
        var resolved = new Surface(textureId, null, surface.state(), surface.hand());
        var existing = materials.get(resolved);
        if (existing != null) return existing;
        if (materials.size() >= MAX_MATERIALS) return null;
        long albedo = blockAtlasAlbedo.applyAsLong(textureId);
        CutoutCoverage coverage = null;
        AtlasMaterials handPbr = null;
        if (albedo == 0) {
            // The block atlas is uploaded and updated by terrain even when an entity is its first user this frame.
            var game = Minecraft.getMinecraft();
            if (game.getTextureMapBlocks().getGlTextureId() == textureId) return null;
            var hostItemAtlas = game.getTextureManager().getTexture(TextureMap.locationItemsTexture);
            if (hostItemAtlas != null && hostItemAtlas.getGlTextureId() == textureId) {
                albedo = itemAtlasAlbedo(textureId);
                if (albedo != 0 && surface.state().alphaReference() >= 0
                        && surface.state().mode() == EntitySurface.Mode.STANDARD) {
                    coverage = itemAtlasCoverage;
                }
            } else {
                var texture = standaloneTexture(textureId, surface.hand());
                if (texture != null) {
                    albedo = texture.handle();
                    if (surface.hand()) handPbr = texture.handPbr();
                    if (surface.state().alphaReference() >= 0 && surface.state().mode() == EntitySurface.Mode.STANDARD) {
                        coverage = texture.coverage();
                    }
                }
            }
            if (albedo == 0) return null;
        }
        var blend = blends.computeIfAbsent(surface.state(), WorldEntityCapture::allocateBlend);
        long matHash = NEXT_HASH.getAndIncrement();
        var blockMatInfo = blockAtlasMaterialFactory != null && blockAtlasAlbedo.applyAsLong(textureId) != 0
                ? blockAtlasMaterialFactory.describe(textureId, matHash, surface.state()) : null;
        var description = blockMatInfo;
        if (description == null && textureId == itemAtlasSource && itemPbr != null) {
            description = itemPbr.describeItem(matHash, albedo, surface.state());
        }
        if (description == null && handPbr != null) {
            description = handPbr.describeItem(matHash, albedo, surface.state());
        }
        var material = scene.entityMaterials().create(
                description != null ? description : surface.state().material(matHash, albedo));
        var binding = new SurfaceBinding(material, blend.nativePtr, coverage, surface.state().alphaReference());
        materials.put(resolved, binding);
        return binding;
    }

    private static InstanceInfoBlendEXT allocateBlend(EntitySurface state) {
        var blend = state.instanceBlend();
        if (blend.allocNative(0) == 0) throw new IllegalStateException("Unable to allocate entity surface state");
        return blend;
    }

    private long ensureWhiteTexture() {
        if (whiteTexture != 0) return whiteTexture;
        ByteBuffer px = MemoryUtil.memAlloc(4);
        try {
            px.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255).flip();
            whiteTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(1, 1)
                    .format(TextureFormat.RGBA8_SRGB)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(px)
                    .build());
        } finally {
            MemoryUtil.memFree(px);
        }
        return whiteTexture;
    }

    /** Evicts cached RTX texture and materials when a dynamic GL texture ID (e.g. Et Futurum banners) is replaced or deleted. */
    void invalidateTexture(int glTextureId) {
        if (glTextureId <= 0 || glTextureId == itemAtlasSource) return;
        if (blockAtlasAlbedo.applyAsLong(glTextureId) != 0) return;
        Texture removed = textures.remove(glTextureId);
        if (removed == null) return;
        textureBytes -= removed.bytes();
        var replaced = new HashSet<Material>();
        materials.entrySet().removeIf(entry -> {
            if (entry.getKey().texture() != glTextureId) return false;
            replaced.add(entry.getValue().material());
            return true;
        });
        submitter.invalidateMaterials(replaced, () -> releaseTexture(removed));
    }

    private void releaseTexture(Texture texture) {
        SceneCleanup.runAll(() -> { if (texture.handPbr() != null) texture.handPbr().close(); },
                () -> scene.textures().destroy(texture.handle()));
    }

    private Texture standaloneTexture(int glTexture, boolean hand) {
        var existing = textures.get(glTexture);
        if (existing != null && (!hand || existing.handChecked())) return existing;
        int width = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_HEIGHT);
        if (width <= 0 || height <= 0 || width > 2048 || height > 2048) return null;
        int bytes = width * height * 4;
        if (existing == null && (textures.size() >= MAX_TEXTURES || bytes > MAX_TEXTURE_BYTES - textureBytes)) return null;
        HandTextureSource source = null;
        // Allow for RG8 normals plus two R8 maps. An exhausted budget must still allow the original albedo.
        if (hand && AtlasMaterials.wantsHandMaps(RemixClient.wantsAutoPbr())
                && bytes <= MAX_TEXTURE_BYTES - textureBytes - (existing == null ? bytes : 0)) {
            try {
                source = HandTextureSource.find(Minecraft.getMinecraft(), glTexture);
            } catch (RuntimeException | LinkageError unavailable) {
                RemixClient.LOG.debug("Unable to identify a standalone hand texture.", unavailable);
            }
        }
        Texture texture;
        if (existing != null && source == null) {
            texture = new Texture(existing.handle(), existing.bytes(), existing.coverage(), true, null);
        } else {
            texture = uploadTexture(glTexture, width, height, hand ? TextureUse.HAND : TextureUse.WORLD, source, existing);
        }
        textureBytes += texture.bytes() - (existing == null ? 0 : existing.bytes());
        textures.put(glTexture, texture);
        return texture;
    }

    private long itemAtlasAlbedo(int glTexture) {
        if (itemAtlasSource != 0) return itemAtlasSource == glTexture ? itemAtlas : 0;
        itemAtlasSource = glTexture;
        int width = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_HEIGHT);
        int bytes = itemAtlasBytes(width, height);
        if (bytes == 0) return 0;
        try {
            var uploaded = uploadTexture(glTexture, width, height, TextureUse.ITEM_ATLAS, null, null);
            itemAtlas = uploaded.handle();
            itemAtlasCoverage = uploaded.coverage();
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

    long ensureItemAtlasAlbedo() {
        var hostItemAtlas = Minecraft.getMinecraft().getTextureManager().getTexture(TextureMap.locationItemsTexture);
        if (hostItemAtlas == null) return 0;
        int glTex = hostItemAtlas.getGlTextureId();
        if (!glIsTexture(glTex)) return 0;
        return itemAtlasAlbedo(glTex);
    }

    private static void includeItemFrames(CutoutCoverage coverage, TextureMapAccessor atlas) {
        for (var sprite : atlas.remixGtnh$sprites().values()) {
            if (sprite == null || sprite.getFrameCount() < 2) continue;
            int x = sprite.getOriginX(), y = sprite.getOriginY();
            int w = sprite.getIconWidth(), h = sprite.getIconHeight();
            for (int i = 0; i < sprite.getFrameCount(); i++) {
                int[] frame = null;
                try {
                    int[][] levels = sprite.getFrameTextureData(i);
                    if (levels != null && levels.length > 0) frame = levels[0];
                } catch (RuntimeException | LinkageError ignored) {
                    // Some animated sprites do not retain CPU copies of every frame.
                }
                coverage.includeFrame(x, y, w, h, frame);
                if (frame == null) break;
            }
        }
    }

    private enum TextureUse { ITEM_ATLAS, WORLD, HAND }

    /** Isolate texture readback from pixel packing left by the current TESR. */
    static void readRgba(int glTexture, ByteBuffer pixels) {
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
        } finally {
            glPixelStorei(GL_PACK_ALIGNMENT, alignment);
            glPixelStorei(GL_PACK_ROW_LENGTH, rowLength);
            glPixelStorei(GL_PACK_SKIP_ROWS, skipRows);
            glPixelStorei(GL_PACK_SKIP_PIXELS, skipPixels);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer);
        }
    }

    private Texture uploadTexture(int glTexture, int width, int height, TextureUse use,
            HandTextureSource source, Texture existing) {
        int bytes = width * height * 4;
        var pixels = MemoryUtil.memAlloc(bytes);
        try {
            readRgba(glTexture, pixels);
            var coverage = existing != null ? existing.coverage()
                    : new CutoutCoverage(pixels, width, height);
            int albedoFormat = RemixClient.angelicaLoaded() ? TextureFormat.RGBA8_UNORM : TextureFormat.RGBA8_SRGB;
            long handle = existing != null ? existing.handle()
                    : scene.textures().createFromMemory(TextureFromMemoryInfo.builder().hash(NEXT_HASH.getAndIncrement())
                            .size(width, height).format(albedoFormat).purpose(TexturePurpose.COLOR).pixelData(pixels).build());
            if (use == TextureUse.ITEM_ATLAS && handle != 0) {
                var game = Minecraft.getMinecraft();
                var atlas = game.getTextureManager().getTexture(TextureMap.locationItemsTexture);
                if (atlas instanceof TextureMapAccessor accessor) {
                    try {
                        itemPbr = AtlasMaterials.loadItems(game, accessor, scene.textures(), width, height,
                                NEXT_HASH::getAndIncrement, pixels, RemixClient.wantsAutoPbr());
                    } catch (RuntimeException | LinkageError error) {
                        RemixClient.LOG.warn("RTX Remix item PBR unavailable, retaining the original item colors.", error);
                    }
                    try {
                        itemAnimations.bindItems(glTexture, handle, width, height, albedoFormat,
                                itemPbr, accessor.remixGtnh$sprites().values());
                    includeItemFrames(coverage, accessor);
                    } catch (RuntimeException | LinkageError error) {
                        itemAnimations.invalidate();
                        RemixClient.LOG.warn("RTX Remix item animation unavailable, retaining the initial frame.", error);
                    }
                }
            }
            AtlasMaterials pbr = null;
            if (source != null && handle != 0) {
                try {
                    pbr = AtlasMaterials.loadHand(Minecraft.getMinecraft(), scene.textures(), source.location(),
                            source.skin(), width, height, NEXT_HASH::getAndIncrement, pixels, RemixClient.wantsAutoPbr());
                } catch (RuntimeException | LinkageError error) {
                    RemixClient.LOG.warn("RTX Remix hand PBR unavailable, retaining the original albedo.", error);
                }
            }
            return new Texture(handle, pbr == null ? bytes : bytes * 2, coverage, use == TextureUse.HAND, pbr);
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    void discardCapture() {
        seenInFrustum.clear();
        item2DLayers.clear();
        coplanarItemQuads.clear();
        offFrustumActive = false;
        offFrustumCategory = 0;
        pendingViewModelParts = 0;
        firstPersonFallbackRequired = false;
        submitter.discardCapture();
    }
    void clearWorld() {
        seenInFrustum.clear();
        item2DLayers.clear();
        coplanarItemQuads.clear();
        offFrustumActive = false;
        offFrustumCategory = 0;
        pendingViewModelParts = 0;
        firstPersonFallbackRequired = false;
        resetPartCounts();
        submitter.clearWorld();
    }

    private void resetPartCounts() {
        blendedParts = 0;
        cachedTesrParts = 0;
        instancedTemplateParts = 0;
        viewModelParts = 0;
        offFrustumParts = 0;
    }

    void releaseTextures() {
        materials.clear();
        models.clear();
        batches.clear();
        item2DMeshes.clear();
        var releases = textures.entrySet().stream().map(entry -> (Runnable) () -> {
            releaseTexture(entry.getValue());
            textureBytes -= entry.getValue().bytes();
            textures.remove(entry.getKey());
        }).toArray(Runnable[]::new);
        SceneCleanup.runAll(itemAnimations::invalidate, () -> SceneCleanup.runAll(releases), () -> {
            if (itemPbr != null) itemPbr.close();
            itemPbr = null;
        }, () -> {
            if (itemAtlas != 0) scene.textures().destroy(itemAtlas);
            itemAtlas = 0;
            itemAtlasSource = 0;
            itemAtlasCoverage = null;
            if (whiteTexture != 0) scene.textures().destroy(whiteTexture);
            whiteTexture = 0;
        }, () -> {
            blends.values().forEach(InstanceInfoBlendEXT::freeNative);
            blends.clear();
        });
    }

    private record Surface(int texture, ResourceLocation name, EntitySurface state, boolean hand) {
        Surface(int texture, ResourceLocation name, EntitySurface state) { this(texture, name, state, false); }
    }
    private record Item2DLayerKey(int ownerIdentity, long poseHash) {}
    private record CoplanarQuadKey(int ownerIdentity, long poseHash, long planeKey) {}
    private record Texture(long handle, int bytes, CutoutCoverage coverage, boolean handChecked, AtlasMaterials handPbr) {}
    private static final class ModelGeometry {
        final float scale;
        final CapturedEntityGeometry geometry;
        private int lastTintColor = -1;
        private CapturedEntityGeometry lastTinted;

        private final Object[] boxes;

        ModelGeometry(ModelRenderer model, float scale, CapturedEntityGeometry geometry) {
            this.scale = scale;
            this.geometry = geometry;
            boxes = geometry == null ? null : model.cubeList.toArray();
        }

        boolean matches(ModelRenderer model, float scale) {
            if (boxes == null || this.scale != scale || boxes.length != model.cubeList.size()) return false;
            // Equipment renderers can replace a box without changing the ModelRenderer or scale.
            for (int i = 0; i < boxes.length; i++) if (model.cubeList.get(i) != boxes[i]) return false;
            return true;
        }

        CapturedEntityGeometry tinted(int color) {
            if (color == -1) return geometry;
            if (lastTinted != null && lastTintColor == color) return lastTinted;
            lastTintColor = color;
            lastTinted = geometry.withUniformColor(color);
            return lastTinted;
        }
    }
}
