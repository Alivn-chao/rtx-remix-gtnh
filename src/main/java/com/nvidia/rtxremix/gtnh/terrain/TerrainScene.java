package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.MaterialInfoOpaqueSubsurfaceEXT;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.SceneCleanup;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;


import static org.lwjgl.opengl.GL45C.*;

@Lwjgl3Aware
public final class TerrainScene {
    private static final int MAX_MESH_BYTES = 4 * 1024 * 1024;
    private static final int MAX_UPLOADS_PER_FRAME = 4;
    private static final int CUTOUT_ALPHA_THRESHOLD = 26;

    private final RemixAPI api;
    private final AtlasMaterials pbr;
    private final AtlasAnimations animatedAtlas;
    private final BlockLights lights;
    private final WaterMaterial waterMaterial;
    private final boolean retainedTerrain = Boolean.getBoolean("rtxremix.gtnh.retainedTerrain");
    private final TerrainSectionPreparer preparation;
    private final TerrainCapturePressure capturePressure;
    private final TerrainMeshRetirement retirement;
    private final Transform sectionTransform = new Transform();
    private final InstanceInfoBlendEXT terrainBlend =
            InstanceInfoBlendEXT.textureTimesVertexColorAlphaTest(CUTOUT_ALPHA_THRESHOLD);
    private final InstanceInfoBlendEXT distantLeafBlend = InstanceInfoBlendEXT.textureTimesVertexColor();
    private final Map<Long, Snapshot> pending = new HashMap<>();
    private final Map<Long, Mesh> meshes = new HashMap<>();
    private final List<DepthGeometry> visibleWater = new ArrayList<>();
    private final List<DepthGeometry> visibleMachines = new ArrayList<>();
    private final List<DepthGeometry> distantLeaves = new ArrayList<>();
    private long pendingBytes;
    private long nextHash = 1024;
    private long texture;
    private long solid;
    private long cutout;
    private long foliage;
    private long foliageThickness;
    private boolean atlasChanged;
    private boolean waterUploadFailed;
    private long rejectedSections;
    private int submittedDistance;

    public TerrainScene(RemixAPI api) {
        this.api = api;
        pbr = new AtlasMaterials(api);
        animatedAtlas = new AtlasAnimations(api);
        lights = new BlockLights(api);
        waterMaterial = new WaterMaterial(api);
        distantLeafBlend.textureAlphaArg1Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_VERTEX_COLOR;
        distantLeafBlend.textureAlphaOperation = InstanceInfoBlendEXT.RT_TEX_OP_SELECT_ARG1;
        if (terrainBlend.allocNative(0) == 0 || distantLeafBlend.allocNative(0) == 0) {
            terrainBlend.freeNative();
            throw new IllegalStateException("Unable to allocate the terrain blend states");
        }
        preparation = Boolean.getBoolean("rtxremix.gtnh.asyncTerrain") ? new TerrainSectionPreparer() : null;
        capturePressure = preparation == null ? null : new TerrainCapturePressure();
        retirement = retainedTerrain ? new TerrainMeshRetirement(api::destroyMesh) : null;
    }

    public void accept(Section section, int buildTime, List<RawSurface> sources) {
        long key = section.key();
        Snapshot previous = pending.get(key);
        if (previous != null && previous.section().owner() == section.owner() && previous.buildTime() > buildTime) return;
        Mesh current = meshes.get(key);
        if (current != null && current.section().owner() == section.owner() && current.buildTime() > buildTime) return;
        if (capturePressure != null && capturePressure.hasNewerBuild(section, buildTime)) return;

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
        if (previous != null) {
            pending.remove(key);
            pendingBytes -= previous.bytes();
            if (preparation != null) preparation.cancel(key);
        }
        if (capturePressure != null && !capturePressure.fits(pending.size() + 1, pendingBytes + bytes)) {
            capturePressure.defer(section, buildTime);
            return;
        }

        var surfaces = new ArrayList<TerrainSurface>(2);
        for (RawSurface source : sources) {
            int length = source.vertices().remaining();
            if (!validSurface(source, length)) continue;
            byte[] data = new byte[length];
            source.vertices().duplicate().get(data);
            surfaces.add(new TerrainSurface(source.format(), source.layer(), data));
        }
        pending.put(key, new Snapshot(section, buildTime, surfaces, bytes, preparedBytes));
        pendingBytes += bytes;
        if (capturePressure != null) capturePressure.accepted(key);
    }

    private static boolean validSurface(RawSurface source, int length) {
        return length > 0 && length <= MAX_MESH_BYTES && length % (source.format().stride * 4) == 0;
    }

    public int updateAndDraw(Minecraft game, double cameraX, double cameraY, double cameraZ,
            int originX, int originZ, boolean drawWater, boolean solidDistantLeaves) {
        if (atlasChanged) {
            clearMeshes();
            releaseAtlas();
            atlasChanged = false;
        }
        if (retirement != null) retirement.releaseReady();
        for (Iterator<Snapshot> it = pending.values().iterator(); it.hasNext();) {
            Snapshot snapshot = it.next();
            if (snapshot.section().isDisposed()) {
                if (preparation != null) preparation.cancel(snapshot.section().key());
                pendingBytes -= snapshot.bytes();
                it.remove();
            }
        }
        for (Iterator<Mesh> it = meshes.values().iterator(); it.hasNext();) {
            Mesh mesh = it.next();
            if (mesh.section().isDisposed()) {
                if (!mesh.lightSources().isEmpty()) lights.invalidate();
                retire(mesh);
                it.remove();
            }
        }
        if (!pending.isEmpty()) {
            if (texture == 0) acquireAtlas(game);
            uploadNearby(game, cameraX, cameraY, cameraZ);
            if (preparation != null) queueNearby(cameraX, cameraY, cameraZ);
        }
        if (capturePressure != null) {
            capturePressure.drain(pending.size(), pendingBytes, retirement == null || retirement.hasUploadBudget(),
                    section -> game.renderGlobal.markBlocksForUpdate(section.x(), section.y(), section.z(),
                            section.x() + 15, section.y() + 15, section.z() + 15));
        }
        int drawn = 0;
        double farthestSquared = 0;
        visibleWater.clear();
        visibleMachines.clear();
        distantLeaves.clear();
        animatedAtlas.beginFrame();
        boolean gatherLights = lights.beginFrame(cameraX, cameraY, cameraZ, originX, originZ);
        for (Mesh mesh : meshes.values()) {
            boolean waterVisible = drawWater && !waterUploadFailed && mesh.water().handle() != 0;
            boolean hasOpaque = mesh.opaque().handle() != 0;
            var leaf = mesh.leaves();
            var section = mesh.section();
            sectionTransform.setTranslation(section.x() - originX, section.y(), section.z() - originZ);
            if (hasOpaque) {
                // Grass and foliage keep their biome tint in the vertex color.
                submit(mesh.opaque(), 0, terrainBlend.nativePtr, originX, originZ);
                if (mesh.opaque().geometry() != null) visibleMachines.add(mesh.opaque().geometry());
                drawn++;
            }
            if (leaf != null) {
                leaf.solid = solidDistantLeaves && isDistant(mesh.section(), cameraX, cameraY, cameraZ, leaf.solid);
                long blend = leaf.solid ? distantLeafBlend.nativePtr : terrainBlend.nativePtr;
                submit(leaf.layer, 0, blend, originX, originZ);
                if (leaf.solid) distantLeaves.add(leaf.layer.geometry());
                drawn++;
            }
            if (hasOpaque || leaf != null) {
                animatedAtlas.use(mesh.atlasCells());
            }
            if (waterVisible) {
                submit(mesh.water(), InstanceCategoryBit.ANIMATED_WATER, 0, originX, originZ);
                drawn++;
                visibleWater.add(mesh.water().geometry());
            } else if (mesh.water().instance() != null) {
                mesh.water().instance().hide(api);
            }
            if (hasOpaque || leaf != null || waterVisible) {
                double dx = mesh.section().x() + 8 - cameraX;
                double dz = mesh.section().z() + 8 - cameraZ;
                farthestSquared = Math.max(farthestSquared, dx * dx + dz * dz);
            }
            if (gatherLights) lights.gather(mesh.lightSources());
        }
        lights.draw();
        animatedAtlas.flush();
        submittedDistance = (int) Math.sqrt(farthestSquared);
        return drawn;
    }

    private void submit(UploadedLayer layer, int category, long blend, int originX, int originZ) {
        if (layer.instance() == null) {
            api.drawInstance(layer.handle(), sectionTransform.matrix, category, 0, blend);
        } else {
            layer.instance().show(api, layer.handle(), sectionTransform, category, blend, originX, originZ);
        }
    }

    public List<DepthGeometry> visibleWater() { return visibleWater; }
    public List<DepthGeometry> visibleMachines() { return visibleMachines; }
    public List<DepthGeometry> distantLeaves() { return distantLeaves; }

    public void framePresented() {
        if (retirement != null) retirement.framePresented();
    }

    public boolean needsRetirementFrame() { return retirement != null && retirement.needsFrame(); }

    private void uploadNearby(Minecraft game, double x, double y, double z) {
        for (int i = 0; i < MAX_UPLOADS_PER_FRAME; i++) {
            if (retirement != null && !retirement.hasUploadBudget()) return;
            Snapshot nearest = nearestPending(x, y, z, false);
            if (nearest == null) return;
            long key = nearest.section().key();
            var surfaces = preparation == null ? splitCeleritasFoliage(nearest.surfaces()) : preparation.take(key);
            Mesh replacement = upload(game, nearest, surfaces, BlockLights.read(game.theWorld, nearest.section()));
            Mesh old = meshes.get(key);
            if (old != null) {
                try {
                    retire(old);
                } catch (RuntimeException | LinkageError error) {
                    try {
                        destroy(replacement);
                    } catch (RuntimeException | LinkageError cleanup) {
                        error.addSuppressed(cleanup);
                    }
                    throw error;
                }
            }
            meshes.put(key, replacement);
            var oldLights = old == null ? List.of() : old.lightSources();
            if (!replacement.lightSources().equals(oldLights)) lights.invalidate();
            pending.remove(key);
            pendingBytes -= nearest.bytes();
        }
    }

    private void queueNearby(double x, double y, double z) {
        for (int i = 0; i < MAX_UPLOADS_PER_FRAME; i++) {
            if (!preparation.canQueue(0)) return;
            Snapshot nearest = nearestPending(x, y, z, true);
            if (nearest == null || !preparation.canQueue(nearest.preparedBytes())) return;
            preparation.queue(nearest.section().key(), nearest.preparedBytes(),
                    splitCeleritasFoliage(nearest.surfaces()));
        }
    }

    private Snapshot nearestPending(double x, double y, double z, boolean forPreparation) {
        Snapshot nearest = null;
        double closest = Double.POSITIVE_INFINITY;
        for (var entry : pending.entrySet()) {
            var snapshot = entry.getValue();
            if (preparation != null) {
                if (forPreparation) {
                    if (preparation.contains(entry.getKey())) continue;
                } else if (!preparation.isReady(entry.getKey())) continue;
            }
            double distance = distanceSquared(snapshot.section(), x, y, z);
            if (distance <= closest) {
                nearest = snapshot;
                closest = distance;
            }
        }
        return nearest;
    }

    private Mesh upload(Minecraft game, Snapshot snapshot, List<TerrainSurface> surfaces,
            List<BlockLights.Source> sources) {
        var atlasCells = new BitSet();
        var meshLights = new ArrayList<>(sources);
        var section = snapshot.section();
        var opaque = uploadLayer(section, surfaces, DrawGroup.OPAQUE, game, atlasCells, meshLights);
        UploadedLayer leaves;
        try {
            leaves = uploadLayer(section, surfaces, DrawGroup.LEAVES, game, atlasCells, meshLights);
        } catch (RuntimeException | LinkageError error) {
            destroy(opaque);
            throw error;
        }
        UploadedLayer water = UploadedLayer.EMPTY;
        if (!waterUploadFailed && surfaces.stream().anyMatch(surface -> surface.layer().isWater())) {
            try {
                water = uploadLayer(section, surfaces, DrawGroup.WATER, game, atlasCells, meshLights);
            } catch (RuntimeException | LinkageError error) {
                waterUploadFailed = true;
                LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix water mesh upload failed. Using Forge water.", error);
            }
        }
        return new Mesh(snapshot.section(), snapshot.buildTime(), opaque, water,
                leaves.handle() == 0 ? null : new LeafMesh(leaves), meshLights, atlasCells);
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
                Layer layer = pbr.foliageAt(u, v);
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

    private UploadedLayer uploadLayer(Section section, List<TerrainSurface> sources, DrawGroup group, Minecraft game,
            BitSet atlasCells, List<BlockLights.Source> meshLights) {
        List<MeshInfoSurfaceTriangles> surfaces = new ArrayList<>(sources.size());
        var geometry = new ArrayList<MeshInfoSurfaceTriangles>();
        long meshBytes = 0;
        try {
            for (TerrainSurface source : sources) {
                if (source.layer().group() != group) continue;
                var surface = new MeshInfoSurfaceTriangles();
                surfaces.add(surface);
                if (group != DrawGroup.OPAQUE || source.layer() == Layer.MACHINE) geometry.add(surface);
                int vertices = source.vertexCount();
                surface.vertexBuffer = MemoryUtil.memAlloc(vertices * HardcodedVertex.STRIDE);
                source.writeRemixVertices(surface.vertexBuffer);
                if (group == DrawGroup.WATER) {
                    applyWaterTexcoords(surface.vertexBuffer, vertices, section);
                } else {
                    if (source.layer() == Layer.MACHINE || source.layer() == Layer.GRASS_BLOCK) {
                        TerrainFaceLayers.separate(surface.vertexBuffer, vertices);
                    }
                    if (source.layer() == Layer.TALL_GRASS) {
                        if (source.format() != TerrainVertexFormat.FORGE) {
                            TerrainFaceLayers.restoreGrassTint(surface.vertexBuffer, vertices, section, game.theWorld);
                        }
                        // Remix already renders both sides of the crossed planes.
                        vertices = TerrainFaceLayers.removeMirroredBackfaces(surface.vertexBuffer);
                    }
                    if (source.layer() == Layer.MACHINE || source.layer() == Layer.CUTOUT) {
                        TerrainFaceLayers.collectLamps(surface.vertexBuffer, vertices, pbr, section, meshLights);
                    }
                    animatedAtlas.collectCells(surface.vertexBuffer, vertices, atlasCells);
                }
                surface.vertexCount = vertices;
                surface.indexCount = vertices / 4 * 6;
                surface.indexBuffer = MemoryUtil.memAlloc(surface.indexCount * Integer.BYTES);
                for (int base = 0; base < vertices; base += 4) {
                    // Remix's mesh API uses clockwise front faces. Minecraft emits GL quads
                    // counter-clockwise. Keep the decoded outward normals and reverse the indices.
                    surface.indexBuffer.putInt(base).putInt(base + 2).putInt(base + 1)
                            .putInt(base + 2).putInt(base).putInt(base + 3);
                }
                surface.indexBuffer.flip();
                meshBytes += (long) surface.vertexBuffer.remaining() + surface.indexBuffer.remaining();
                surface.material = switch (source.layer()) {
                    case SOLID -> solid;
                    case CUTOUT, MACHINE, GRASS_BLOCK -> cutout;
                    case FOLIAGE, TALL_GRASS, LEAVES -> foliageMaterial();
                    case WATER, WATER_COLD, WATER_SWAMP -> waterMaterial.get(game.mcDataDir.toPath(), source.layer());
                };
            }
            if (surfaces.isEmpty()) return UploadedLayer.EMPTY;
            var description = new MeshInfo(nextHash++);
            description.surfaces = surfaces.toArray(MeshInfoSurfaceTriangles[]::new);
            long handle = api.createMesh(description);
            try {
                return new UploadedLayer(handle, geometry.isEmpty() ? null : createDepthGeometry(section, geometry),
                        retainedTerrain ? new RetainedTerrainInstance() : null, meshBytes);
            } catch (RuntimeException | LinkageError error) {
                api.destroyMesh(handle);
                throw error;
            }
        } finally {
            for (var surface : surfaces) {
                MemoryUtil.memFree(surface.vertexBuffer);
                MemoryUtil.memFree(surface.indexBuffer);
            }
        }
    }

    private static DepthGeometry createDepthGeometry(Section section, List<MeshInfoSurfaceTriangles> surfaces) {
        int count = 0;
        for (var surface : surfaces) count += surface.indexCount;
        var positions = MemoryUtil.memAllocFloat(count * 3);
        int buffer = glCreateBuffers();
        try {
            int[] order = {0, 2, 1};
            for (var surface : surfaces) {
                var indices = surface.indexBuffer.asIntBuffer();
                for (int triangle = 0; triangle < surface.indexCount; triangle += 3) {
                    // The depth mask uses OpenGL winding, the inverse of the Remix mesh.
                    for (int index : order) {
                        int vertex = indices.get(triangle + index);
                        int offset = vertex * HardcodedVertex.STRIDE;
                        positions.put(surface.vertexBuffer.getFloat(offset));
                        positions.put(surface.vertexBuffer.getFloat(offset + 4));
                        positions.put(surface.vertexBuffer.getFloat(offset + 8));
                    }
                }
            }
            glNamedBufferStorage(buffer, positions.flip(), 0);
            return new DepthGeometry(buffer, count, section.x(), section.y(), section.z());
        } catch (RuntimeException | LinkageError error) {
            glDeleteBuffers(buffer);
            throw error;
        } finally {
            MemoryUtil.memFree(positions);
        }
    }

    private static void applyWaterTexcoords(ByteBuffer vertices, int count, Section section) {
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

    private void acquireAtlas(Minecraft game) {
        int atlas = game.getTextureMapBlocks().getGlTextureId();
        int width = glGetTextureLevelParameteri(atlas, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(atlas, 0, GL_TEXTURE_HEIGHT);
        long size = (long) width * height * 4;
        if (width <= 0 || height <= 0 || size > 256L * 1024 * 1024) {
            throw new IllegalStateException("Unsupported terrain atlas size " + width + "x" + height);
        }
        var pixels = MemoryUtil.memAlloc((int) size);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int pbo = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
            var packState = stack.ints(GL_PACK_ALIGNMENT, GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS, GL_PACK_SKIP_PIXELS);
            var values = stack.mallocInt(packState.capacity());
            for (int i = 0; i < packState.capacity(); i++) values.put(i, glGetInteger(packState.get(i)));
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            try {
                glPixelStorei(GL_PACK_ALIGNMENT, 1);
                for (int i = 1; i < packState.capacity(); i++) glPixelStorei(packState.get(i), 0);
                glGetTextureImage(atlas, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            } finally {
                for (int i = 0; i < packState.capacity(); i++) glPixelStorei(packState.get(i), values.get(i));
                glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
            }
            long atlasHash = nextHash++;
            pbr.load(game, width, height, nextHash, pixels);
            texture = api.createTextureFromMemory(TextureFromMemoryInfo.builder().hash(atlasHash)
                    .size(width, height).pixelData(pixels).build());
            animatedAtlas.bind(atlas, texture, width, height, pbr);
            nextHash += 4;
        } finally {
            MemoryUtil.memFree(pixels);
        }
        solid = createMaterial(false, false, null);
        cutout = createMaterial(true, false, null);
    }

    private long foliageMaterial() {
        if (foliage != 0) return foliage;
        try (var stack = MemoryStack.stackPush()) {
            // Upstream's default thin-material thickness. A uniform map works with
            // the original textures even when the player has no LabPBR pack.
            byte thickness = (byte) 191;
            foliageThickness = api.createTextureFromMemory(TextureFromMemoryInfo.builder().hash(nextHash++)
                    .size(1, 1).format(TextureFormat.RGBA8_UNORM).purpose(TexturePurpose.DATA)
                    .pixelData(stack.bytes(thickness, thickness, thickness, (byte) 255)).build());
            var scattering = MaterialInfoOpaqueSubsurfaceEXT.builder()
                    .transmittanceTexture(texture).thicknessTexture(foliageThickness)
                    .singleScatteringAlbedo(0.5f, 0.5f, 0.5f).measurementDistance(0.75f)
                    .volumetricAnisotropy(0).build();
            foliage = createMaterial(true, true, scattering);
            LogManager.getLogger("RTXRemixGTNH").info("RTX Remix enabled thin scattering for foliage.");
            return foliage;
        } catch (RuntimeException | LinkageError error) {
            LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix foliage scattering unavailable. Using foliage without scattering.", error);
            foliage = createMaterial(true, true, null);
            return foliage;
        }
    }

    private long createMaterial(boolean alphaTest, boolean useDrawAlpha, MaterialInfoOpaqueSubsurfaceEXT scattering) {
        return api.createMaterial(MaterialInfo.builder().hash(nextHash++).albedoTexture(texture)
                .emissiveTexture(pbr.emission()).emissiveIntensity(pbr.emission() == 0 ? 0f : 100f)
                .normalTexture(pbr.normal()).filterMode(0)
                .opaqueExt(MaterialInfoOpaqueEXT.builder().albedoConstant(1f, 1f, 1f).roughnessConstant(0.9f)
                        .roughnessTexture(pbr.roughness()).metallicTexture(pbr.metallic())
                        .useDrawCallAlphaState(useDrawAlpha)
                        .alphaTestType(alphaTest ? 4 : 7)
                        .alphaReferenceValue(alphaTest ? CUTOUT_ALPHA_THRESHOLD : 0)
                        .subsurfaceExt(scattering).build()).build());
    }

    public void atlasChanged() {
        clearPending();
        animatedAtlas.invalidate();
        atlasChanged = true;
    }

    public void recordAtlasUpload(int[] argb, int width, int height, int x, int y) {
        animatedAtlas.record(argb, width, height, x, y);
    }

    public void clearWorld() {
        clearPending();
        SceneCleanup.runAll(this::clearMeshes, lights::close);
    }

    public void close() {
        try {
            clearWorld();
            releaseAtlas();
            waterMaterial.close();
        } finally {
            if (preparation != null) preparation.close();
            terrainBlend.freeNative();
            distantLeafBlend.freeNative();
        }
    }

    public String status() {
        return (retainedTerrain ? "retained terrain, " : "immediate terrain, ")
                + meshes.size() + " uploaded sections, " + pending.size() + " queued (" + (pendingBytes >> 20)
                + " MiB), " + (preparation == null ? "" : preparation.size() + " async sections, "
                        + capturePressure.size() + " deferred captures, ")
                + (retirement == null ? "" : retirement.size() + " retiring meshes, ")
                + submittedDistance + " blocks to farthest submitted section, "
                + rejectedSections + " skipped buffers, " + lights.activeCount() + " block lights, "
                + lights.indicatorCount() + " machine lamps, "
                + animatedAtlas.updatedRegions() + " animated atlas updates, " + distantLeaves.size() + " solid leaf sections";
    }

    public int indicatorCount() { return lights.indicatorCount(); }

    private void clearPending() {
        if (preparation != null) preparation.clear();
        if (capturePressure != null) capturePressure.clear();
        pending.clear();
        pendingBytes = 0;
    }

    private void clearMeshes() {
        visibleWater.clear();
        visibleMachines.clear();
        distantLeaves.clear();
        for (Mesh mesh : meshes.values()) retire(mesh);
        meshes.clear();
        if (retirement != null) retirement.releaseAll();
        lights.invalidate();
        submittedDistance = 0;
    }

    private void destroy(Mesh mesh) {
        destroy(mesh.opaque());
        destroy(mesh.water());
        if (mesh.leaves() != null) destroy(mesh.leaves().layer);
    }

    private void retire(Mesh mesh) {
        if (retirement == null) {
            destroy(mesh);
            return;
        }
        retire(mesh.opaque());
        retire(mesh.water());
        if (mesh.leaves() != null) retire(mesh.leaves().layer);
    }

    private void retire(UploadedLayer layer) {
        if (layer.handle == 0) return;
        layer.instance().hide(api);
        retirement.retire(layer.handle, layer.meshBytes);
        layer.handle = 0;
        freeDepthGeometry(layer);
    }

    private void destroy(UploadedLayer layer) {
        if (layer.instance() != null) layer.instance().hide(api);
        if (layer.handle != 0) {
            api.destroyMesh(layer.handle);
            layer.handle = 0;
        }
        freeDepthGeometry(layer);
    }

    private static void freeDepthGeometry(UploadedLayer layer) {
        if (layer.geometry != null) {
            glDeleteBuffers(layer.geometry.buffer());
            layer.geometry = null;
        }
    }

    private void releaseAtlas() {
        animatedAtlas.invalidate();
        if (solid != 0) { api.destroyMaterial(solid); solid = 0; }
        if (cutout != 0) { api.destroyMaterial(cutout); cutout = 0; }
        if (foliage != 0) { api.destroyMaterial(foliage); foliage = 0; }
        if (foliageThickness != 0) { api.destroyTexture(foliageThickness); foliageThickness = 0; }
        pbr.close();
        if (texture != 0) { api.destroyTexture(texture); texture = 0; }
    }

    private static double distanceSquared(Section section, double x, double y, double z) {
        double dx = section.x() + 8 - x;
        double dy = section.y() + 8 - y;
        double dz = section.z() + 8 - z;
        return dx * dx + dy * dy + dz * dz;
    }

    private record Snapshot(Section section, int buildTime, List<TerrainSurface> surfaces, long bytes,
                            long preparedBytes) {}
    private record Mesh(Section section, int buildTime, UploadedLayer opaque, UploadedLayer water, LeafMesh leaves,
                        List<BlockLights.Source> lightSources, BitSet atlasCells) {}
    private static final class UploadedLayer {
        private static final UploadedLayer EMPTY = new UploadedLayer(0, null, null, 0);
        private long handle;
        private DepthGeometry geometry;
        private final RetainedTerrainInstance instance;
        private final long meshBytes;

        private UploadedLayer(long handle, DepthGeometry geometry, RetainedTerrainInstance instance, long meshBytes) {
            this.handle = handle;
            this.geometry = geometry;
            this.instance = instance;
            this.meshBytes = meshBytes;
        }

        long handle() { return handle; }
        DepthGeometry geometry() { return geometry; }
        RetainedTerrainInstance instance() { return instance; }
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

    static boolean isDistant(Section section, double x, double y, double z, boolean previouslySolid) {
        double dx = Math.max(0, Math.abs(x - section.x() - 8) - 8);
        double dy = Math.max(0, Math.abs(y - section.y() - 8) - 8);
        double dz = Math.max(0, Math.abs(z - section.z() - 8) - 8);
        // Separate entry and exit distances avoid toggling while the camera hovers at the boundary.
        int limit = previouslySolid ? 64 : 72;
        return dx * dx + dy * dy + dz * dz >= limit * limit;
    }

    public record DepthGeometry(int buffer, int vertices, int x, int y, int z) {}

    public record RawSurface(TerrainVertexFormat format, Layer layer, ByteBuffer vertices) {}
    public record Section(int x, int y, int z, Object owner, BooleanSupplier discarded) {
        long key() {
            return ((long) x & 0x3ffffffL) << 38 | ((long) z & 0x3ffffffL) << 12 | (y & 0xfffL);
        }

        boolean isDisposed() {
            return discarded.getAsBoolean();
        }
    }
}
