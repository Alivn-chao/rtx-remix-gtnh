package com.nvidia.rtxremix.minecraft.cloud;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.minecraft.community.clouds.CloudField;
import com.nvidia.rtxremix.minecraft.community.clouds.CloudNoise;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryUtil;

import java.util.List;

@Lwjgl3Aware
public final class CloudShadows implements AutoCloseable {
    private static final int CATEGORY = InstanceCategoryBit.THIRD_PERSON_PLAYER_MODEL | InstanceCategoryBit.IGNORE_BAKED_LIGHTING;
    private static final long MATERIAL_HASH = 1L << 57;
    public static final float MIN_SUN_HEIGHT = 0.14f;
    private final RendererScene scene;
    private final VolumetricCloudTiles tiles = new VolumetricCloudTiles(this::createMesh);
    private final Transform transform = new Transform();
    private Material material;
    private boolean active;
    private int submitted;

    public CloudShadows(RendererScene scene) {
        this.scene = scene;
    }

    public void draw(double x, double y, double z, int originX, int originZ,
            float sunX, float sunY, float sunZ, double ticks,
            CloudField.Params weather, int viewChunks) {
        var noise = CloudNoise.sharedIfReady();
        if (noise == null) return;
        double windX = ticks * CloudField.WIND_X_PER_TICK;
        double windZ = ticks * CloudField.WIND_Z_PER_TICK;
        // Cover the rays between the loaded terrain and the cloud field in the sun's direction.
        double sunward = Math.max(0f, weather.base() + 144f - y) / sunY;
        double fieldX = x + sunX * sunward - windX;
        double fieldZ = z + sunZ * sunward - windZ;
        int radius = Math.min(640, 224 + viewChunks * 16);
        active = true;
        var error = tiles.update(noise, fieldX, fieldZ, weather.quantized(), radius);
        if (error != null) throw error;

        submitted = 0;
        for (var tile : tiles.tiles()) {
            if (tile.mesh == null) continue;
            transform.setTranslation((float) (tile.key.x() * (double) VolumetricCloudTiles.TILE_SIZE + windX - originX),
                    tile.params.base(), (float) (tile.key.z() * (double) VolumetricCloudTiles.TILE_SIZE + windZ - originZ));
            tile.mesh.draw(transform, CATEGORY, 0);
            submitted++;
        }
    }

    public int submittedTiles() { return submitted; }

    public void clear() {
        if (!active) return;
        discardTiles();
        scene.clearClouds();
        active = false;
    }

    private void discardTiles() {
        submitted = 0;
        tiles.discard();
    }

    private Mesh createMesh(float[] packed, int[] indices) {
        if (material == null) {
            var cloud = MaterialInfoOpaqueEXT.builder()
                    .albedoConstant(0.95f, 0.96f, 0.98f).roughnessConstant(1).alphaTestType(7).build();
            material = scene.cloudMaterials().create(MaterialInfo.builder().hash(MATERIAL_HASH).opaqueExt(cloud).build());
        }
        var surface = new MeshInfoSurfaceTriangles();
        surface.vertexCount = packed.length / 6;
        surface.indexCount = indices.length;
        try {
            surface.vertexBuffer = MemoryUtil.memAlloc(surface.vertexCount * HardcodedVertex.STRIDE);
            surface.indexBuffer = MemoryUtil.memAlloc(indices.length * Integer.BYTES);
            var vertex = new HardcodedVertex();
            vertex.color = -1;
            for (int offset = 0; offset < packed.length; offset += 6) {
                System.arraycopy(packed, offset, vertex.position, 0, 3);
                System.arraycopy(packed, offset + 3, vertex.normal, 0, 3);
                vertex.writeTo(surface.vertexBuffer);
            }
            surface.vertexBuffer.flip();
            for (int index : indices) surface.indexBuffer.putInt(index);
            surface.indexBuffer.flip();
            long meshBytes = (long) surface.vertexBuffer.remaining() + surface.indexBuffer.remaining();
            return scene.clouds().create(MeshInfo.builder().surfaces(surface).build(), List.of(material), meshBytes);
        } finally {
            MemoryUtil.memFree(surface.vertexBuffer);
            MemoryUtil.memFree(surface.indexBuffer);
        }
    }

    @Override public void close() {
        if (active) discardTiles();
        scene.closeClouds();
        active = false;
        material = null;
    }
}
