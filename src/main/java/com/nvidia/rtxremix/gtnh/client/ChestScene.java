package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.RetainedEntityPartRegistry;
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
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

import static org.lwjgl.opengl.GL45C.*;

/** Uses the geometry, bound texture and pose of the game's chest renderers. */
@Lwjgl3Aware
final class ChestScene implements AutoCloseable {
    private static final float SCALE = 1f / 16;
    private static final int MAX_PARTS = 384;
    private static final int MAX_TEXTURES = 24;
    private final RemixAPI api;
    private final RetainedEntityPartRegistry<TileEntity, RetainedPart> retained;
    private final Map<Integer, ChestTexture> textures = new HashMap<>();
    private final ArrayList<Part> captured = new ArrayList<>();
    private final Matrix4f partMatrix = new Matrix4f();
    private final Matrix4f worldToClip = new Matrix4f();
    private final Matrix4f partToClip = new Matrix4f();
    private final float[] nativeTransform = new float[12];
    private long nextHash = 1L << 57;
    private boolean logged;

    ChestScene(RemixAPI api) {
        this.api = api;
        retained = Boolean.getBoolean("rtxremix.gtnh.retainedChests")
                ? new RetainedEntityPartRegistry<>(RetainedPart::remove) : null;
    }

    void capture(TileEntity chest, ModelChest model, Matrix4f modelToScene, int originX, int originZ) {
        if (chest.isInvalid() || captured.size() > MAX_PARTS - 3) return;
        int textureId = glGetInteger(GL_TEXTURE_BINDING_2D);
        if (textureId == 0) return;
        var texture = textures.computeIfAbsent(textureId, id -> uploadTexture(id, relief(chest)));
        if (texture == null) return;
        addPart(chest, 0, model.chestLid, texture, modelToScene, model.chestLid.rotateAngleX, originX, originZ);
        addPart(chest, 1, model.chestKnob, texture, modelToScene, model.chestLid.rotateAngleX, originX, originZ);
        addPart(chest, 2, model.chestBelow, texture, modelToScene, model.chestBelow.rotateAngleX, originX, originZ);
    }

    private void addPart(TileEntity chest, int slot, ModelRenderer model, ChestTexture texture,
            Matrix4f modelToScene, float rotationX, int originX, int originZ) {
        if (model.isHidden || !model.showModel || model.cubeList.isEmpty()) return;
        var mesh = texture.meshes().computeIfAbsent(model, part -> uploadMesh(part, texture.material()));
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
            if (retained == null) {
                api.drawInstance(part.mesh().nativeMesh(), nativeTransform, 0, 0, 0);
            } else {
                retained.retain(chest, part.slot(), RetainedPart::new).submit(part.mesh().nativeMesh());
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
        nativeTransform[0] = pose.m00();
        nativeTransform[1] = pose.m10();
        nativeTransform[2] = pose.m20();
        nativeTransform[3] = pose.m30() + (part.originX() - originX);
        nativeTransform[4] = pose.m01();
        nativeTransform[5] = pose.m11();
        nativeTransform[6] = pose.m21();
        nativeTransform[7] = pose.m31();
        nativeTransform[8] = pose.m02();
        nativeTransform[9] = pose.m12();
        nativeTransform[10] = pose.m22();
        nativeTransform[11] = pose.m32() + (part.originZ() - originZ);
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
            texture = api.createTextureFromMemory(TextureFromMemoryInfo.builder().hash(nextHash++)
                    .size(width, height).pixelData(pixels).build());
            var normals = MemoryUtil.memAlloc(pixels.capacity());
            try {
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        relief.writeNormal(normals, (y * width + x) * 4, pixels, width, x, y, 0, 0, width, height);
                    }
                }
                normal = api.createTextureFromMemory(TextureFromMemoryInfo.builder().hash(nextHash++)
                        .size(width, height).format(TextureFormat.RGBA8_UNORM).purpose(TexturePurpose.NORMAL_DX)
                        .pixelData(normals).build());
            } finally {
                MemoryUtil.memFree(normals);
            }
            long material = api.createMaterial(MaterialInfo.builder().hash(nextHash++).albedoTexture(texture)
                    .normalTexture(normal).filterMode(0)
                    .opaqueExt(MaterialInfoOpaqueEXT.builder().roughnessConstant(relief.roughness())
                            .alphaTestType(4).alphaReferenceValue(26).build()).build());
            return new ChestTexture(texture, normal, material, new IdentityHashMap<>());
        } catch (RuntimeException | LinkageError error) {
            if (normal != 0) api.destroyTexture(normal);
            if (texture != 0) api.destroyTexture(texture);
            throw error;
        } finally {
            glPixelStorei(GL_PACK_ROW_LENGTH, rowLength);
            glPixelStorei(GL_PACK_SKIP_ROWS, skipRows);
            glPixelStorei(GL_PACK_SKIP_PIXELS, skipPixels);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer);
            MemoryUtil.memFree(pixels);
        }
    }

    private ChestMesh uploadMesh(ModelRenderer model, long material) {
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
        var surface = new MeshInfoSurfaceTriangles();
        surface.vertexCount = vertices;
        surface.indexCount = vertices / 4 * 6;
        surface.material = material;
        surface.vertexBuffer = MemoryUtil.memAlloc(vertices * HardcodedVertex.STRIDE);
        surface.indexBuffer = MemoryUtil.memAlloc(surface.indexCount * Integer.BYTES);
        try {
            TerrainVertexFormat.FORGE.transcode(raw, surface.vertexBuffer);
            for (int vertex = 0; vertex < vertices; vertex += 4) {
                surface.indexBuffer.putInt(vertex).putInt(vertex + 2).putInt(vertex + 1)
                        .putInt(vertex + 2).putInt(vertex).putInt(vertex + 3);
            }
            surface.indexBuffer.flip();
            var mesh = new MeshInfo(nextHash++);
            mesh.surfaces = new MeshInfoSurfaceTriangles[]{surface};
            long nativeMesh = api.createMesh(mesh);
            if (nativeMesh == 0) return null;
            var positions = MemoryUtil.memAllocFloat(surface.indexCount * 3);
            int depthBuffer = glCreateBuffers();
            try {
                var indices = surface.indexBuffer.asIntBuffer();
                for (int i = 0; i < surface.indexCount; i++) {
                    int offset = indices.get(i) * 32;
                    positions.put(raw.getFloat(offset)).put(raw.getFloat(offset + 4)).put(raw.getFloat(offset + 8));
                }
                glNamedBufferData(depthBuffer, positions.flip(), GL_STATIC_DRAW);
                return new ChestMesh(nativeMesh, depthBuffer, surface.indexCount);
            } catch (RuntimeException | LinkageError error) {
                glDeleteBuffers(depthBuffer);
                api.destroyMesh(nativeMesh);
                throw error;
            } finally {
                MemoryUtil.memFree(positions);
            }
        } finally {
            MemoryUtil.memFree(surface.vertexBuffer);
            MemoryUtil.memFree(surface.indexBuffer);
        }
    }

    @Override
    public void close() {
        clearWorld();
        for (var texture : textures.values()) {
            for (var mesh : texture.meshes().values()) {
                glDeleteBuffers(mesh.depthBuffer());
                api.destroyMesh(mesh.nativeMesh());
            }
            api.destroyMaterial(texture.material());
            if (texture.normal() != 0) api.destroyTexture(texture.normal());
            api.destroyTexture(texture.texture());
        }
        textures.clear();
    }

    private record ChestTexture(long texture, long normal, long material, Map<ModelRenderer, ChestMesh> meshes) {}
    private record ChestMesh(long nativeMesh, int depthBuffer, int depthVertices) {}
    private record Part(TileEntity chest, int slot, ChestMesh mesh, Matrix4f transform, int originX, int originZ) {}

    private final class RetainedPart {
        private long instance;
        private long mesh;
        private final float[] transform = new float[nativeTransform.length];

        void submit(long nextMesh) {
            if (instance != 0 && mesh != nextMesh) remove();
            if (instance == 0) {
                instance = api.sceneInstanceAdd(nextMesh, nativeTransform, 0, 0, 0);
            } else if (!Arrays.equals(transform, nativeTransform)) {
                api.sceneInstanceUpdate(instance, nextMesh, nativeTransform, 0, 0, 0);
            } else {
                return;
            }
            mesh = nextMesh;
            System.arraycopy(nativeTransform, 0, transform, 0, transform.length);
        }

        void remove() {
            if (instance == 0) return;
            api.sceneInstanceRemove(instance);
            instance = 0;
        }
    }
}
