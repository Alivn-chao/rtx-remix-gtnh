package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.QuadMeshUploader;
import com.nvidia.rtxremix.core.RemixMeshStore;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.core.SectionCapture;
import com.nvidia.rtxremix.core.SectionCapture.Snapshot;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TerrainSectionStore;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.BiomeDictionary;
import org.apache.logging.log4j.LogManager;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;


import static org.lwjgl.opengl.GL45C.*;

@Lwjgl3Aware
public final class TerrainScene {
    static final int MAX_MESH_BYTES = 4 * 1024 * 1024;

    private final RemixAPI api;
    private final RendererScene rendererScene;
    private final RemixMeshStore terrainMeshes;
    private final QuadMeshUploader meshUploader;
    private final BlockLights lights;
    private final WaterMaterial waterMaterial;
    private final SectionCapture<TerrainSurface> capture;
    private final Transform sectionTransform = new Transform();
    private final InstanceInfoBlendEXT terrainBlend =
            InstanceInfoBlendEXT.textureTimesVertexColorAlphaTest(TerrainAtlas.CUTOUT_ALPHA_THRESHOLD);
    private final InstanceInfoBlendEXT distantLeafBlend = InstanceInfoBlendEXT.textureTimesVertexColor();
    private final TerrainSectionStore<Mesh> sections;
    private final List<DepthGeometry> visibleWater = new ArrayList<>();
    private final List<DepthGeometry> visibleMachines = new ArrayList<>();
    private final List<DepthGeometry> distantLeaves = new ArrayList<>();
    private long nextHash = 1024;
    private TerrainAtlas atlas;
    private boolean waterUploadFailed;
    private long rejectedSections;
    private int submittedDistance;

    public TerrainScene(RemixAPI api, QuadMeshUploader meshUploader, RendererScene rendererScene) {
        this.api = api;
        this.meshUploader = meshUploader;
        this.rendererScene = rendererScene;
        terrainMeshes = rendererScene.terrain();
        lights = new BlockLights(rendererScene.terrainLights());
        sections = new TerrainSectionStore<>(mesh -> releaseLayers(mesh, false), mesh -> releaseLayers(mesh, true),
                TerrainScene::freeDepthGeometry, this::updateSectionLights);
        waterMaterial = new WaterMaterial(rendererScene);
        distantLeafBlend.textureAlphaArg1Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_VERTEX_COLOR;
        distantLeafBlend.textureAlphaOperation = InstanceInfoBlendEXT.RT_TEX_OP_SELECT_ARG1;
        if (terrainBlend.allocNative(0) == 0 || distantLeafBlend.allocNative(0) == 0) {
            terrainBlend.freeNative();
            throw new IllegalStateException("Unable to allocate the terrain blend states");
        }
        capture = new SectionCapture<>(Boolean.getBoolean("rtxremix.gtnh.asyncTerrain"), TerrainSurface::prepare);
    }

    public void accept(TerrainSection section, int buildTime, List<RawSurface> sources) {
        if (!sections.accepts(section, buildTime) || capture.hasNewerBuild(section, buildTime)) return;

        long bytes = 0;
        long preparedBytes = 0;
        for (RawSurface source : sources) {
            int length = source.vertices().remaining();
            if (validSurface(source, length)) {
                bytes += length;
                preparedBytes += (long) (length / source.format().stride) * HardcodedVertex.STRIDE;
            } else {
                rejectedSections++;
            }
        }
        capture.accept(section, buildTime, bytes, preparedBytes, () -> copySurfaces(sources));
    }

    private static List<TerrainSurface> copySurfaces(List<RawSurface> sources) {
        var surfaces = new ArrayList<TerrainSurface>(2);
        for (RawSurface source : sources) {
            int length = source.vertices().remaining();
            if (!validSurface(source, length)) continue;
            byte[] data = new byte[length];
            source.vertices().duplicate().get(data);
            surfaces.add(new TerrainSurface(source.format(), source.layer(), data));
        }
        return surfaces;
    }

    private static boolean validSurface(RawSurface source, int length) {
        return length > 0 && length <= MAX_MESH_BYTES && length % (source.format().stride * 4) == 0;
    }

    public int updateAndDraw(Minecraft game, double cameraX, double cameraY, double cameraZ,
            int originX, int originZ, boolean drawWater, boolean solidDistantLeaves) {
        terrainMeshes.releaseReady();
        capture.pruneDisposed();
        sections.pruneDisposed();
        if (capture.pendingCount() != 0) {
            if (atlas == null) atlas = TerrainAtlas.acquire(game, api, rendererScene, () -> nextHash++);
            if (atlas != null) {
                capture.upload(cameraX, cameraY, cameraZ, terrainMeshes::hasUploadBudget,
                        this::splitCeleritasFoliage, (snapshot, surfaces) -> publish(game, snapshot, surfaces));
            }
        }
        capture.drainRecaptures(terrainMeshes.hasUploadBudget(),
                section -> game.renderGlobal.markBlocksForUpdate(section.x(), section.y(), section.z(),
                        section.x() + 15, section.y() + 15, section.z() + 15));
        int drawn = 0;
        double farthestSquared = 0;
        visibleWater.clear();
        visibleMachines.clear();
        distantLeaves.clear();
        if (atlas != null) atlas.animations.beginFrame();
        boolean gatherLights = lights.beginFrame(cameraX, cameraY, cameraZ, originX, originZ);
        for (var resident : sections.residents()) {
            var mesh = resident.assets();
            boolean waterVisible = drawWater && !waterUploadFailed && mesh.water().available();
            boolean hasOpaque = mesh.opaque().available();
            var leaf = mesh.leaves();
            var section = resident.section();
            sectionTransform.setTranslation(section.x() - originX, section.y(), section.z() - originZ);
            if (hasOpaque) {
                // Grass and foliage keep their biome tint in the vertex color.
                submit(mesh.opaque(), 0, terrainBlend.nativePtr, originX, originZ);
                if (mesh.opaque().geometry() != null) visibleMachines.add(mesh.opaque().geometry());
                drawn++;
            }
            boolean hasLeaves = leaf != null && leaf.layer.available();
            if (hasLeaves) {
                leaf.solid = solidDistantLeaves && isDistant(section, cameraX, cameraY, cameraZ, leaf.solid);
                long blend = leaf.solid ? distantLeafBlend.nativePtr : terrainBlend.nativePtr;
                submit(leaf.layer, 0, blend, originX, originZ);
                if (leaf.solid) distantLeaves.add(leaf.layer.geometry());
                drawn++;
            }
            if (hasOpaque || hasLeaves) {
                atlas.animations.use(mesh.atlasCells());
            }
            if (waterVisible) {
                submit(mesh.water(), InstanceCategoryBit.ANIMATED_WATER, 0, originX, originZ);
                drawn++;
                visibleWater.add(mesh.water().geometry());
            } else if (mesh.water().available()) {
                mesh.water().nativeMesh.hide();
            }
            if (hasOpaque || hasLeaves || waterVisible) {
                double dx = section.x() + 8 - cameraX;
                double dz = section.z() + 8 - cameraZ;
                farthestSquared = Math.max(farthestSquared, dx * dx + dz * dz);
            }
            if (gatherLights) lights.gather(mesh.lightSources());
        }
        lights.draw();
        if (atlas != null) atlas.animations.flush();
        submittedDistance = (int) Math.sqrt(farthestSquared);
        return drawn;
    }

    private void submit(UploadedLayer layer, int category, long blend, int originX, int originZ) {
        layer.nativeMesh.show(sectionTransform, category, blend, originX, originZ);
    }

    public List<DepthGeometry> visibleWater() { return visibleWater; }
    public List<DepthGeometry> visibleMachines() { return visibleMachines; }
    public List<DepthGeometry> distantLeaves() { return distantLeaves; }

    private void publish(Minecraft game, Snapshot<TerrainSurface> snapshot, List<TerrainSurface> surfaces) {
        var section = snapshot.section();
        sections.publish(section, snapshot.buildTime(),
                () -> upload(game, section, surfaces, BlockLights.read(game.theWorld, section)));
    }

    private void updateSectionLights(Mesh previous, Mesh replacement) {
        var previousLights = previous == null ? List.of() : previous.lightSources();
        var newLights = replacement == null ? List.of() : replacement.lightSources();
        if (!newLights.equals(previousLights)) lights.invalidate();
    }

    private Mesh upload(Minecraft game, TerrainSection section, List<TerrainSurface> surfaces,
            List<BlockLights.Source> sources) {
        var atlasCells = new BitSet();
        var meshLights = new ArrayList<>(sources);
        var opaque = uploadLayer(section, surfaces, DrawGroup.OPAQUE, game, atlasCells, meshLights);
        UploadedLayer leaves;
        try {
            leaves = uploadLayer(section, surfaces, DrawGroup.LEAVES, game, atlasCells, meshLights);
        } catch (RuntimeException | LinkageError error) {
            discardAfterFailure(error, () -> releaseLayer(opaque, true));
            throw error;
        }
        UploadedLayer water = UploadedLayer.EMPTY;
        if (!waterUploadFailed && surfaces.stream().anyMatch(surface -> surface.layer().isWater())) {
            try {
                water = uploadLayer(section, surfaces, DrawGroup.WATER, game, atlasCells, meshLights);
            } catch (RuntimeException | LinkageError error) {
                waterUploadFailed = true;
                LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix water mesh upload failed. Keeping rasterized water.", error);
            }
        }
        return new Mesh(opaque, water, leaves.available() ? new LeafMesh(leaves) : null, meshLights, atlasCells);
    }

    private List<TerrainSurface> splitCeleritasFoliage(List<TerrainSurface> sources) {
        var surfaces = new ArrayList<TerrainSurface>(sources.size());
        for (var source : sources) {
            if (source.format() == TerrainVertexFormat.FORGE || source.layer() != Layer.CUTOUT) {
                surfaces.add(source);
                continue;
            }
            var format = source.format();
            int quadBytes = format.stride * 4;
            var input = ByteBuffer.wrap(source.data()).order(ByteOrder.LITTLE_ENDIAN);
            var layers = new Layer[]{Layer.CUTOUT, Layer.TALL_GRASS, Layer.LEAVES};
            int[] counts = new int[layers.length];
            byte[] groups = new byte[input.limit() / quadBytes];
            for (int quad = 0; quad < groups.length; quad++) {
                int first = quad * quadBytes;
                int opposite = first + 2 * format.stride;
                float u = (format.readUv(input, first, 0) + format.readUv(input, opposite, 0)) * 0.5f;
                float v = (format.readUv(input, first, 1) + format.readUv(input, opposite, 1)) * 0.5f;
                Layer layer = atlas.pbr.foliageAt(u, v);
                int group = layer == Layer.TALL_GRASS ? 1 : layer == Layer.LEAVES ? 2 : 0;
                groups[quad] = (byte) group;
                counts[group]++;
            }
            if (counts[0] == groups.length) {
                surfaces.add(source);
                continue;
            }
            var data = new byte[layers.length][];
            int[] offsets = new int[layers.length];
            for (int i = 0; i < layers.length; i++) {
                data[i] = new byte[counts[i] * quadBytes];
            }
            for (int quad = 0; quad < groups.length; quad++) {
                int group = groups[quad];
                System.arraycopy(source.data(), quad * quadBytes, data[group], offsets[group], quadBytes);
                offsets[group] += quadBytes;
            }
            for (int i = 0; i < layers.length; i++) {
                if (counts[i] != 0) surfaces.add(new TerrainSurface(format, layers[i], data[i]));
            }
        }
        return surfaces;
    }

    private UploadedLayer uploadLayer(TerrainSection section, List<TerrainSurface> sources, DrawGroup group, Minecraft game,
            BitSet atlasCells, List<BlockLights.Source> meshLights) {
        var surfaces = new ArrayList<QuadMeshUploader.Source>();
        for (var source : sources) {
            if (source.layer().group() != group) continue;
            boolean includeInDepth = group != DrawGroup.OPAQUE || source.layer() == Layer.MACHINE;
            surfaces.add(new QuadMeshUploader.Source(source.vertexCount(), includeInDepth,
                    vertices -> prepareSurface(vertices, section, source, game, atlasCells, meshLights)));
        }
        if (surfaces.isEmpty()) return UploadedLayer.EMPTY;
        // The terrain depth masks use OpenGL winding, inverse of the Remix mesh.
        var upload = meshUploader.upload(terrainMeshes, surfaces, QuadMeshUploader.DepthWinding.REVERSED,
                positions -> createDepthGeometry(section, positions));
        return new UploadedLayer(upload.mesh(), upload.depthGeometry());
    }

    private QuadMeshUploader.WrittenSurface prepareSurface(ByteBuffer vertices, TerrainSection section,
            TerrainSurface source, Minecraft game, BitSet atlasCells, List<BlockLights.Source> meshLights) {
        int count = source.vertexCount();
        source.writeRemixVertices(vertices);
        var layer = source.layer();
        if (layer.isWater()) {
            applyWaterTexcoords(vertices, count, section);
            return new QuadMeshUploader.WrittenSurface(count, waterMaterial.get(game.mcDataDir.toPath(), layer));
        }
        if (layer == Layer.MACHINE || layer == Layer.GRASS_BLOCK) {
            TerrainFaceLayers.separate(vertices, count);
        }
        if (layer == Layer.TALL_GRASS) {
            if (source.format() != TerrainVertexFormat.FORGE) {
                TerrainFaceLayers.restoreGrassTint(vertices, count, section, game.theWorld);
            }
            // Remix already renders both sides of the crossed planes.
            count = TerrainFaceLayers.removeMirroredBackfaces(vertices);
        }
        if (layer == Layer.MACHINE || layer == Layer.CUTOUT) {
            TerrainFaceLayers.collectLamps(vertices, count, atlas.pbr, section, meshLights);
        }
        atlas.animations.collectCells(vertices, count, atlasCells);
        return new QuadMeshUploader.WrittenSurface(count, atlas.material(layer));
    }

    private static DepthGeometry createDepthGeometry(TerrainSection section, FloatBuffer positions) {
        int buffer = glCreateBuffers();
        if (buffer == 0) throw new IllegalStateException("Unable to allocate terrain depth geometry");
        try {
            glNamedBufferStorage(buffer, positions, 0);
            return new DepthGeometry(buffer, positions.remaining() / 3, section.x(), section.y(), section.z());
        } catch (RuntimeException | LinkageError error) {
            try {
                glDeleteBuffers(buffer);
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    private static void applyWaterTexcoords(ByteBuffer vertices, int count, TerrainSection section) {
        for (int index = 0; index < count; index++) {
            int offset = index * HardcodedVertex.STRIDE;
            float x = vertices.getFloat(offset) + section.x();
            float y = vertices.getFloat(offset + 4) + section.y();
            float z = vertices.getFloat(offset + 8) + section.z();
            float nx = Math.abs(vertices.getFloat(offset + 12));
            float ny = Math.abs(vertices.getFloat(offset + 16));
            float nz = Math.abs(vertices.getFloat(offset + 20));
            float u = nx > ny && nx > nz ? z : x;
            float v = ny >= nx && ny >= nz ? z : y;
            vertices.putFloat(offset + 24, u / WaterMaterial.NORMAL_TILE_SIZE)
                    .putFloat(offset + 28, v / WaterMaterial.NORMAL_TILE_SIZE);
            vertices.putInt(offset + 32, -1);
        }
    }

    public void recordAtlasUpload(int[] argb, int width, int height, int x, int y) {
        if (atlas != null) atlas.animations.record(argb, width, height, x, y);
    }

    public void discardCapture() { capture.clear(); }

    public void clearHostResources() {
        SceneCleanup.runAll(this::clearHostMeshes, lights::reset);
    }

    public void closeHostResources() {
        SceneCleanup.runAll(capture::close, this::clearHostResources,
                terrainBlend::freeNative, distantLeafBlend::freeNative);
    }

    public String status() {
        return (terrainMeshes.retained() ? "retained terrain, " : "immediate terrain, ")
                + sections.size() + " uploaded sections, " + capture.pendingCount() + " queued ("
                + (capture.pendingBytes() >> 20) + " MiB), "
                + (capture.async() ? capture.preparingCount() + " async sections, "
                        + capture.deferredCount() + " deferred captures, " : "")
                + (atlas == null && capture.pendingCount() != 0 ? "waiting for block atlas, " : "")
                + (terrainMeshes.retained() ? terrainMeshes.retirementCount() + " retiring meshes, " : "")
                + submittedDistance + " blocks to farthest submitted section, "
                + rejectedSections + " skipped buffers, " + lights.activeCount() + " block lights, "
                + lights.indicatorCount() + " machine lamps, "
                + (atlas == null ? 0 : atlas.animations.updatedRegions()) + " animated atlas updates, "
                + distantLeaves.size() + " solid leaf sections";
    }

    public int indicatorCount() { return lights.indicatorCount(); }

    private void clearHostMeshes() {
        visibleWater.clear();
        visibleMachines.clear();
        distantLeaves.clear();
        submittedDistance = 0;
        sections.clearHostResources();
    }

    private static void freeDepthGeometry(Mesh mesh) {
        SceneCleanup.runAll(() -> freeDepthGeometry(mesh.opaque()), () -> freeDepthGeometry(mesh.water()),
                () -> { if (mesh.leaves() != null) freeDepthGeometry(mesh.leaves().layer); });
    }

    private static void releaseLayers(Mesh mesh, boolean discard) {
        SceneCleanup.runAll(() -> releaseLayer(mesh.opaque(), discard), () -> releaseLayer(mesh.water(), discard),
                () -> { if (mesh.leaves() != null) releaseLayer(mesh.leaves().layer, discard); });
    }

    private static void releaseLayer(UploadedLayer layer, boolean discard) {
        if (layer.nativeMesh == null) return;
        if (discard) {
            SceneCleanup.runAll(layer.nativeMesh::discard, () -> freeDepthGeometry(layer));
        } else {
            layer.nativeMesh.retire();
            freeDepthGeometry(layer);
        }
    }

    private static void discardAfterFailure(Throwable failure, Runnable discard) {
        try {
            discard.run();
        } catch (RuntimeException | LinkageError cleanup) {
            if (cleanup != failure) failure.addSuppressed(cleanup);
        }
    }

    private static void freeDepthGeometry(UploadedLayer layer) {
        if (layer.geometry != null) {
            glDeleteBuffers(layer.geometry.buffer());
            layer.geometry = null;
        }
    }

    public void releaseAtlas() {
        if (atlas != null) {
            atlas.close();
            atlas = null;
        }
    }

    public void releaseWaterMaterials() { waterMaterial.close(); }

    private record Mesh(UploadedLayer opaque, UploadedLayer water, LeafMesh leaves,
                        List<BlockLights.Source> lightSources, BitSet atlasCells) {}
    private static final class UploadedLayer {
        private static final UploadedLayer EMPTY = new UploadedLayer(null, null);
        private final RemixMeshStore.Mesh nativeMesh;
        private DepthGeometry geometry;

        private UploadedLayer(RemixMeshStore.Mesh nativeMesh, DepthGeometry geometry) {
            this.nativeMesh = nativeMesh;
            this.geometry = geometry;
        }

        boolean available() { return nativeMesh != null && nativeMesh.available(); }
        DepthGeometry geometry() { return geometry; }
    }

    public static Layer waterLayer(BiomeGenBase biome) {
        if (BiomeDictionary.isBiomeOfType(biome, BiomeDictionary.Type.SWAMP)) return Layer.WATER_SWAMP;
        if (BiomeDictionary.isBiomeOfType(biome, BiomeDictionary.Type.COLD)) return Layer.WATER_COLD;
        return Layer.WATER;
    }

    public enum Layer {
        SOLID, CUTOUT, MACHINE, GRASS_BLOCK, FOLIAGE, TALL_GRASS, LEAVES, WATER, WATER_COLD, WATER_SWAMP;

        public boolean isWater() { return this == WATER || this == WATER_COLD || this == WATER_SWAMP; }

        private DrawGroup group() {
            if (this == LEAVES) return DrawGroup.LEAVES;
            return isWater() ? DrawGroup.WATER : DrawGroup.OPAQUE;
        }
    }

    private enum DrawGroup { OPAQUE, LEAVES, WATER }

    private static final class LeafMesh {
        private final UploadedLayer layer;
        private boolean solid;

        private LeafMesh(UploadedLayer layer) { this.layer = layer; }
    }

    static boolean isDistant(TerrainSection section, double x, double y, double z, boolean previouslySolid) {
        double dx = Math.max(0, Math.abs(x - section.x() - 8) - 8);
        double dy = Math.max(0, Math.abs(y - section.y() - 8) - 8);
        double dz = Math.max(0, Math.abs(z - section.z() - 8) - 8);
        // Separate entry and exit distances avoid toggling while the camera hovers at the boundary.
        int limit = previouslySolid ? 64 : 72;
        return dx * dx + dy * dy + dz * dz >= limit * limit;
    }

    public record DepthGeometry(int buffer, int vertices, int x, int y, int z) {}

    public record RawSurface(TerrainVertexFormat format, Layer layer, ByteBuffer vertices) {}
}
