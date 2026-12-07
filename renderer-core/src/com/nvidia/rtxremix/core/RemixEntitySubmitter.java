package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Instance;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/** Publishes captured entity parts into the native world scene. */
public final class RemixEntitySubmitter<T> {
    public record SurfaceBinding(Material material, long blend) {}

    public interface DepthHost<T> {
        boolean includeInDepth(T surface);
        Object uploadDepth(FloatBuffer positions);
        void releaseDepth(Object depth);
    }

    public record DepthPart(Object geometry, Matrix4fc pose, int originX, int originZ) {}

    private static final int MAX_PARTS = 2048;
    private static final int MAX_CAPTURE_VERTICES = 256 * 1024;
    private static final int MAX_MESHES = 2048;
    private static final long MAX_MESH_VERTICES = 384 * 1024;
    private final MeshUploader uploader;
    private final RemixMeshStore store;
    private final DepthHost<T> depthHost;
    private final RetainedEntityPartRegistry<Object, Instance> instances = new RetainedEntityPartRegistry<>(Instance::close);
    private final IdentityHashMap<Object, Integer> slots = new IdentityHashMap<>();
    private final List<Part<T>> captured = new ArrayList<>();
    private final List<DepthPart> submittedDepth = new ArrayList<>();
    private final Map<MeshKey<T>, Resident> meshes = new HashMap<>();
    private final Transform nativePose = new Transform();
    private int capturedVertices;
    private int meshVertices;
    private long frame;

    RemixEntitySubmitter(MeshUploader uploader, RemixMeshStore store) {
        this(uploader, store, null);
    }

    RemixEntitySubmitter(MeshUploader uploader, RemixMeshStore store, DepthHost<T> depthHost) {
        this.uploader = uploader;
        this.store = store;
        this.depthHost = depthHost;
    }

    public boolean hasCaptureRoom() { return captured.size() < MAX_PARTS && capturedVertices < MAX_CAPTURE_VERTICES; }

    public boolean hasCaptureRoom(int vertexCount) {
        return hasCaptureRoom() && capturedVertices + vertexCount <= MAX_CAPTURE_VERTICES;
    }

    public boolean hasResidentDepthMesh(T material, CapturedEntityGeometry geometry) {
        var resident = meshes.get(new MeshKey<>(material, geometry));
        return resident != null && resident.depth != null;
    }

    public boolean capture(Object owner, T material, CapturedEntityGeometry geometry, Matrix4fc modelToScene,
            int originX, int originZ) {
        return capture(owner, material, geometry, modelToScene, originX, originZ, null);
    }

    /** The optional acknowledgement runs only after the exact captured part has entered the native scene. */
    public boolean capture(Object owner, T material, CapturedEntityGeometry geometry, Matrix4fc modelToScene,
            int originX, int originZ, Runnable onPublished) {
        return capture(owner, material, geometry, modelToScene, originX, originZ, 0, onPublished);
    }

    public boolean capture(Object owner, T material, CapturedEntityGeometry geometry, Matrix4fc modelToScene,
            int originX, int originZ, int category, Runnable onPublished) {
        if (!hasCaptureRoom() || capturedVertices + geometry.vertexCount() > MAX_CAPTURE_VERTICES) return false;
        int slot = slots.merge(owner, 1, Integer::sum) - 1;
        captured.add(new Part<>(owner, slot, new MeshKey<>(material, geometry),
                new Matrix4f(modelToScene), originX, originZ, category, onPublished));
        capturedVertices += geometry.vertexCount();
        return true;
    }

    public int publish(Predicate<Object> isPresent, Function<T, SurfaceBinding> resolveSurface, int originX, int originZ) {
        frame++;
        submittedDepth.clear();
        instances.beginFrame();
        int submitted = 0;
        try {
            for (var part : captured) {
                if (!isPresent.test(part.owner())) continue;
                var resident = mesh(part.key(), resolveSurface);
                if (resident == null) continue;
                writePose(part, originX, originZ, nativePose.matrix);
                instances.retain(part.owner(), part.slot(), store::newInstance)
                        .show(resident.mesh, nativePose, part.category(), resident.blend);
                if (part.category() == 0 && resident.depth != null) {
                    submittedDepth.add(new DepthPart(resident.depth, part.pose(), part.originX(), part.originZ()));
                }
                if (part.onPublished() != null) part.onPublished().run();
                resident.frame = frame;
                submitted++;
            }
            instances.endFrame();
            releaseUnusedMeshes();
            return submitted;
        } finally {
            discardCapture();
        }
    }

    public List<DepthPart> submittedDepth() { return Collections.unmodifiableList(submittedDepth); }

    private Resident mesh(MeshKey<T> key, Function<T, SurfaceBinding> resolveSurface) {
        var existing = meshes.get(key);
        if (existing != null) return existing;
        var geometry = key.geometry();
        int vertices = geometry.vertexCount();
        if (meshes.size() >= MAX_MESHES || meshVertices + vertices > MAX_MESH_VERTICES) return null;
        var surface = resolveSurface.apply(key.material());
        if (surface == null) return null;
        boolean includeDepth = depthHost != null && depthHost.includeInDepth(key.material());
        var source = new MeshUploader.Source(vertices, includeDepth, geometry.topology(), output -> {
            geometry.write(output);
            return new MeshUploader.WrittenSurface(vertices, surface.material());
        });
        var upload = uploader.upload(store, List.of(source), MeshUploader.DepthWinding.REMIX,
                includeDepth ? depthHost::uploadDepth : null);
        var resident = new Resident(upload.mesh(), surface.blend(), upload.depthGeometry(), frame);
        meshes.put(key, resident);
        meshVertices += vertices;
        return resident;
    }

    private void releaseUnusedMeshes() {
        var iterator = meshes.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (frame - entry.getValue().frame < 2) continue;
            var resident = entry.getValue();
            meshVertices -= entry.getKey().geometry().vertexCount();
            iterator.remove();
            SceneCleanup.runAll(resident.mesh::retire, () -> releaseDepth(resident.depth));
        }
    }

    private void releaseDepth(Object depth) {
        if (depth != null && depthHost != null) depthHost.releaseDepth(depth);
    }

    private static void writePose(Part<?> part, int originX, int originZ, float[] matrix) {
        var pose = part.pose();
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

    public void discardCapture() {
        slots.clear();
        captured.clear();
        capturedVertices = 0;
    }

    public void clearWorld() {
        discardCapture();
        submittedDepth.clear();
        instances.clear();
    }

    /** Called after the shared mesh store has released its assets during a resource reload. */
    void forgetMeshes() {
        submittedDepth.clear();
        var depths = meshes.values().stream()
                .map(resident -> resident.depth)
                .filter(depth -> depth != null)
                .toList();
        meshes.clear();
        meshVertices = 0;
        if (!depths.isEmpty() && depthHost != null) {
            SceneCleanup.runAll(depths.stream().map(depth -> (Runnable) () -> depthHost.releaseDepth(depth))
                    .toArray(Runnable[]::new));
        }
    }

    private record MeshKey<T>(T material, CapturedEntityGeometry geometry) {}
    private record Part<T>(Object owner, int slot, MeshKey<T> key, Matrix4f pose, int originX, int originZ, int category,
                           Runnable onPublished) {}

    private static final class Resident {
        final Mesh mesh;
        final long blend;
        final Object depth;
        long frame;

        Resident(Mesh mesh, long blend, Object depth, long frame) {
            this.mesh = mesh;
            this.blend = blend;
            this.depth = depth;
            this.frame = frame;
        }
    }
}
