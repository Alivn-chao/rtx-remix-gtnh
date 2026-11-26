package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.QuadIndexBuffer;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.RetainedEntityPartRegistry;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.mixin.ModelBoxAccessor;
import com.nvidia.rtxremix.gtnh.terrain.SurfaceRelief;
import com.nvidia.rtxremix.gtnh.terrain.TerrainVertexFormat;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityEnderChest;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.opengl.GL45C.*;

/** Uses the geometry, bound texture and pose of the game's chest renderers. */
@Lwjgl3Aware
final class ChestScene implements AutoCloseable {
    private static final float SCALE = 1f / 16;
    private static final int MAX_PARTS = 384;
    private static final int MAX_TEXTURES = 24;
    private final QuadIndexBuffer quadIndices;
    private final RendererScene scene;
    private final RetainedEntityPartRegistry<TileEntity, RemixMeshStore.Instance> retained;
    private final Map<Integer, ChestTexture> textures = new HashMap<>();
    private final ArrayList<Part> captured = new ArrayList<>();
    private final Matrix4f partMatrix = new Matrix4f();
    private final Matrix4f worldToClip = new Matrix4f();
    private final Matrix4f partToClip = new Matrix4f();
    private final Transform nativeTransform = new Transform();
    private long nextHash = 1L << 55;
    private boolean logged;

    ChestScene(QuadIndexBuffer quadIndices, RendererScene scene) {
        this.quadIndices = quadIndices;
        this.scene = scene;
        retained = Boolean.getBoolean("rtxremix.gtnh.retainedChests")
                ? new RetainedEntityPartRegistry<>(RemixMeshStore.Instance::close) : null;
    }

    void capture(TileEntity chest, ModelChest model, int textureId, Matrix4f modelToScene, int originX, int originZ) {
        if (chest.isInvalid() || captured.size() > MAX_PARTS - 3) return;
        var texture = textures.computeIfAbsent(textureId, id -> uploadTexture(id, relief(chest)));
        if (texture == null) return;
        addPart(chest, 0, model.chestLid, texture, modelToScene, model.chestLid.rotateAngleX, originX, originZ);
        addPart(chest, 1, model.chestKnob, texture, modelToScene, model.chestLid.rotateAngleX, originX, originZ);
        addPart(chest, 2, model.chestBelow, texture, modelToScene, model.chestBelow.rotateAngleX, originX, originZ);
    }

    private void addPart(TileEntity chest, int slot, ModelRenderer model, ChestTexture texture,
            Matrix4f modelToScene, float rotationX, int originX, int originZ) {
        if (model.isHidden || !model.showModel || model.cubeList.isEmpty()) return;
        var mesh = texture.meshes.computeIfAbsent(model, part -> uploadMesh(part, texture.material));
        if (mesh == null) return;
        var transform = new Matrix4f(modelToScene).translate(model.offsetX + model.rotationPointX * SCALE,
                model.offsetY + model.rotationPointY * SCALE, model.offsetZ + model.rotationPointZ * SCALE)
                .rotateZ(model.rotateAngleZ).rotateY(model.rotateAngleY).rotateX(rotationX);
        captured.add(new Part(chest, slot, mesh, transform, originX, originZ));
    }

    int submit(World world, int originX, int originZ) {
        int parts = 0;
        if (retained != null) retained.beginFrame();
        for (var part : captured) {
            var chest = part.chest();
            if (chest.getWorldObj() != world || chest.isInvalid()
                    || world.getTileEntity(chest.xCoord, chest.yCoord, chest.zCoord) != chest) continue;
            writeTransform(part, originX, originZ);
            var mesh = part.mesh().nativeMesh();
            if (retained == null) {
                mesh.draw(nativeTransform, 0, 0);
            } else {
                retained.retain(chest, part.slot(), scene.entities()::newInstance).show(mesh, nativeTransform, 0, 0);
            }
            parts++;
        }
        if (retained != null) retained.endFrame();
        captured.clear();
        if (parts != 0 && !logged) {
            RemixClient.LOG.info("RTX Remix submitted {} chest model parts.", parts);
            logged = true;
        }
        return parts;
    }

    private void writeTransform(Part part, int originX, int originZ) {
        var pose = part.transform();
        var matrix = nativeTransform.matrix;
        matrix[0] = pose.m00();
        matrix[1] = pose.m10();
        matrix[2] = pose.m20();
        matrix[3] = pose.m30() + (part.originX() - originX);
        matrix[4] = pose.m01();
        matrix[5] = pose.m11();
        matrix[6] = pose.m21();
        matrix[7] = pose.m31();
        matrix[8] = pose.m02();
        matrix[9] = pose.m12();
        matrix[10] = pose.m22();
        matrix[11] = pose.m32() + (part.originZ() - originZ);
    }

    void discardCapture() { captured.clear(); }

    void clearWorld() {
        discardCapture();
        if (retained != null) retained.clear();
    }

    int drawDepth(GeometryDepthMask mask, WorldCamera camera, int width, int height) {
        if (captured.isEmpty()) return 0;
        worldToClip.set(camera.rasterProjection());
        return mask.render(width, height, false, () -> {
            for (var part : captured) {
                var relative = partMatrix.set(part.transform());
                relative.setTranslation((float) (relative.m30() - (camera.renderX - camera.originX)),
                        (float) (relative.m31() - camera.renderY),
                        (float) (relative.m32() - (camera.renderZ - camera.originZ)));
                mask.setTransform(worldToClip.mul(relative, partToClip));
                mask.draw(part.mesh().depthBuffer(), part.mesh().depthVertices());
            }
        });
    }

    private static SurfaceRelief relief(TileEntity chest) {
        if (chest instanceof TileEntityChest) return SurfaceRelief.WOOD;
        if (chest instanceof TileEntityEnderChest) return SurfaceRelief.ENDER_CHEST;
        return switch (chest.getClass().getSimpleName()) {
            case "TileEntityCopperChest", "TileEntityDarkSteelChest", "TileEntityGoldChest", "TileEntityIronChest",
                    "TileEntityNetheriteChest", "TileEntitySilverChest", "TileEntitySteelChest" -> SurfaceRelief.METAL_CHEST;
            default -> SurfaceRelief.STONE;
        };
    }

    private ChestTexture uploadTexture(int textureId, SurfaceRelief relief) {
        if (!glIsTexture(textureId)) return null;
        int width = glGetTextureLevelParameteri(textureId, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(textureId, 0, GL_TEXTURE_HEIGHT);
        if (width <= 0 || height <= 0 || width > 2048 || height > 2048 || textures.size() >= MAX_TEXTURES) return null;
        var pixels = MemoryUtil.memAlloc(width * height * 4);
        int packBuffer = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        int rowLength = glGetInteger(GL_PACK_ROW_LENGTH);
        int skipRows = glGetInteger(GL_PACK_SKIP_ROWS);
        int skipPixels = glGetInteger(GL_PACK_SKIP_PIXELS);
        long texture = 0;
        long normal = 0;
        try {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            glPixelStorei(GL_PACK_ROW_LENGTH, 0);
            glPixelStorei(GL_PACK_SKIP_ROWS, 0);
            glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
            glGetTextureImage(textureId, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            texture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder().hash(nextHash++)
                    .size(width, height).pixelData(pixels).build());
            var normals = MemoryUtil.memAlloc(pixels.capacity());
            try {
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        relief.writeNormal(normals, (y * width + x) * 4, pixels, width, x, y, 0, 0, width, height);
                    }
                }
                normal = scene.textures().createFromMemory(TextureFromMemoryInfo.builder().hash(nextHash++)
                        .size(width, height).format(TextureFormat.RGBA8_UNORM).purpose(TexturePurpose.NORMAL_DX)
                        .pixelData(normals).build());
            } finally {
                MemoryUtil.memFree(normals);
            }
            var material = scene.entityMaterials().create(MaterialInfo.builder().hash(nextHash++).albedoTexture(texture)
                    .normalTexture(normal).filterMode(0)
                    .opaqueExt(MaterialInfoOpaqueEXT.builder().roughnessConstant(relief.roughness())
                            .alphaTestType(4).alphaReferenceValue(26).build()).build());
            return new ChestTexture(texture, normal, material);
        } catch (RuntimeException | LinkageError error) {
            long failedNormal = normal;
            long failedColor = texture;
            try {
                SceneCleanup.runAll(() -> scene.textures().destroy(failedNormal),
                        () -> scene.textures().destroy(failedColor));
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        } finally {
            glPixelStorei(GL_PACK_ROW_LENGTH, rowLength);
            glPixelStorei(GL_PACK_SKIP_ROWS, skipRows);
            glPixelStorei(GL_PACK_SKIP_PIXELS, skipPixels);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer);
            MemoryUtil.memFree(pixels);
        }
    }

    private ChestMesh uploadMesh(ModelRenderer model, Material material) {
        int maximumQuads = model.cubeList.size() * 6;
        var raw = ByteBuffer.allocate(maximumQuads * 4 * 32).order(ByteOrder.LITTLE_ENDIAN);
        for (Object item : model.cubeList) {
            var box = (ModelBox) item;
            for (var quad : ((ModelBoxAccessor) box).remixGtnh$quads()) {
                if (quad.vertexPositions.length != 4) continue;
                for (var vertex : quad.vertexPositions) {
                    var position = vertex.vector3D;
                    raw.putFloat((float) position.xCoord * SCALE);
                    raw.putFloat((float) position.yCoord * SCALE);
                    raw.putFloat((float) position.zCoord * SCALE);
                    raw.putFloat(vertex.texturePositionX).putFloat(vertex.texturePositionY);
                    raw.putInt(-1).putLong(0);
                }
            }
        }
        raw.flip();
        int vertices = raw.remaining() / 32;
        if (vertices == 0) return null;
        quadIndices.reserve(vertices);
        var surface = new MeshInfoSurfaceTriangles();
        surface.vertexCount = vertices;
        surface.indexCount = QuadIndexBuffer.indexCount(vertices);
        surface.indexBuffer = quadIndices.prefix(vertices);
        surface.vertexBuffer = MemoryUtil.memAlloc(vertices * HardcodedVertex.STRIDE);
        try {
            TerrainVertexFormat.FORGE.transcode(raw, surface.vertexBuffer);
            var mesh = new MeshInfo();
            mesh.surfaces = new MeshInfoSurfaceTriangles[]{surface};
            var positions = MemoryUtil.memAllocFloat(surface.indexCount * 3);
            int depthBuffer = 0;
            try {
                var indices = surface.indexBuffer.asIntBuffer();
                for (int i = 0; i < surface.indexCount; i++) {
                    int offset = indices.get(i) * 32;
                    positions.put(raw.getFloat(offset)).put(raw.getFloat(offset + 4)).put(raw.getFloat(offset + 8));
                }
                depthBuffer = glCreateBuffers();
                glNamedBufferData(depthBuffer, positions.flip(), GL_STATIC_DRAW);
                long meshBytes = (long) surface.vertexBuffer.remaining() + surface.indexBuffer.remaining();
                var nativeMesh = scene.entities().create(mesh, List.of(material), meshBytes);
                return new ChestMesh(nativeMesh, depthBuffer, surface.indexCount);
            } catch (RuntimeException | LinkageError error) {
                if (depthBuffer != 0) glDeleteBuffers(depthBuffer);
                throw error;
            } finally {
                MemoryUtil.memFree(positions);
            }
        } finally {
            MemoryUtil.memFree(surface.vertexBuffer);
        }
    }

    @Override
    public void close() {
        clearWorld();
        scene.closeEntities(this::releaseTextures);
    }

    private void releaseTextures() {
        var releases = textures.entrySet().stream().map(entry -> (Runnable) () -> {
            entry.getValue().release();
            textures.remove(entry.getKey());
        }).toArray(Runnable[]::new);
        SceneCleanup.runAll(releases);
    }

    private final class ChestTexture {
        private long color;
        private long normal;
        private final Material material;
        private final Map<ModelRenderer, ChestMesh> meshes = new IdentityHashMap<>();

        ChestTexture(long color, long normal, Material material) {
            this.color = color;
            this.normal = normal;
            this.material = material;
        }

        void release() {
            var iterator = meshes.values().iterator();
            while (iterator.hasNext()) {
                glDeleteBuffers(iterator.next().depthBuffer());
                iterator.remove();
            }
            SceneCleanup.runAll(
                    () -> { if (normal != 0) { scene.textures().destroy(normal); normal = 0; } },
                    () -> { if (color != 0) { scene.textures().destroy(color); color = 0; } });
        }
    }

    private record ChestMesh(RemixMeshStore.Mesh nativeMesh, int depthBuffer, int depthVertices) {}
    private record Part(TileEntity chest, int slot, ChestMesh mesh, Matrix4f transform, int originX, int originZ) {}
}
