package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Instance;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** Publishes captured entity parts into the native world scene. */
public final class RemixEntitySubmitter<T> {
    public record SurfaceBinding(Material material, long blend) {}

    private static final int MAX_PARTS = 768;
    private static final int MAX_CAPTURE_VERTICES = 96 * 1024;
    private static final int MAX_MESHES = 1024;
    private static final long MAX_MESH_VERTICES = 192 * 1024;
    private final MeshUploader uploader;
    private final RemixMeshStore store;
    private final RetainedEntityPartRegistry<Object, Instance> instances = new RetainedEntityPartRegistry<>(Instance::close);
    private final IdentityHashMap<Object, Integer> slots = new IdentityHashMap<>();
    private final List<Part<T>> captured = new ArrayList<>();
    private final Map<MeshKey<T>, Resident> meshes = new HashMap<>();
    private final Transform nativePose = new Transform();
    private int capturedVertices;
    private int meshVertices;
    private long frame;

    RemixEntitySubmitter(MeshUploader uploader, RemixMeshStore store) {
        this.uploader = uploader;
        this.store = store;
    }

    public boolean hasCaptureRoom() { return captured.size() < MAX_PARTS && capturedVertices < MAX_CAPTURE_VERTICES; }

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
        return publish(isPresent, resolveSurface, originX, originZ, null);
    }

    public int publish(Predicate<Object> isPresent, Function<T, SurfaceBinding> resolveSurface, int originX, int originZ,
            Consumer<Object> onDropped) {
        frame++;
        instances.beginFrame();
        int submitted = 0;
        try {
            var resolved = new ArrayList<ResolvedPart<T>>(captured.size());
            IdentityHashMap<Object, Boolean> failedOwners = null;
            for (var part : captured) {
                var owner = part.owner();
                if (!isPresent.test(owner)) continue;
                if (failedOwners != null && failedOwners.containsKey(owner)) continue;
                var resident = mesh(part.key(), resolveSurface);
                if (resident == null) {
                    if (failedOwners == null) failedOwners = new IdentityHashMap<>();
                    if (failedOwners.put(owner, Boolean.TRUE) == null && onDropped != null) {
                        onDropped.accept(owner);
                    }
                    continue;
                }
                resolved.add(new ResolvedPart<>(part, resident));
            }
            for (var entry : resolved) {
                var part = entry.part();
                if (failedOwners != null && failedOwners.containsKey(part.owner())) continue;
                var resident = entry.resident();
                writePose(part, originX, originZ, nativePose.matrix);
                instances.retain(part.owner(), part.slot(), store::newInstance)
                        .show(resident.mesh, nativePose, part.category(), resident.blend);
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

    private Resident mesh(MeshKey<T> key, Function<T, SurfaceBinding> resolveSurface) {
        var existing = meshes.get(key);
        if (existing != null) return existing;
        var geometry = key.geometry();
        int vertices = geometry.vertexCount();
        if (meshes.size() >= MAX_MESHES || meshVertices + vertices > MAX_MESH_VERTICES) return null;
        var surface = resolveSurface.apply(key.material());
        if (surface == null) return null;
        var source = new MeshUploader.Source(vertices, false, geometry.topology(), output -> {
            geometry.write(output);
            return new MeshUploader.WrittenSurface(vertices, surface.material());
        });
        var mesh = uploader.upload(store, List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
        var resident = new Resident(mesh, surface.blend(), frame);
        meshes.put(key, resident);
        meshVertices += vertices;
        return resident;
    }

    private void releaseUnusedMeshes() {
        var iterator = meshes.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (frame - entry.getValue().frame < 2) continue;
            entry.getValue().mesh.retire();
            meshVertices -= entry.getKey().geometry().vertexCount();
            iterator.remove();
        }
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

    public void discardOwner(Object owner) {
        if (owner == null || !slots.containsKey(owner)) return;
        slots.remove(owner);
        int write = 0;
        for (int read = 0; read < captured.size(); read++) {
            var part = captured.get(read);
            if (part.owner() == owner) {
                capturedVertices -= part.key().geometry().vertexCount();
            } else {
                if (write != read) captured.set(write, part);
                write++;
            }
        }
        if (write < captured.size()) captured.subList(write, captured.size()).clear();
    }

    public void discardCapture() {
        slots.clear();
        captured.clear();
        capturedVertices = 0;
    }

    public void clearWorld() {
        discardCapture();
        instances.clear();
    }

    /** Called after the shared mesh store has released its assets during a resource reload. */
    void forgetMeshes() {
        meshes.clear();
        meshVertices = 0;
    }

    private record MeshKey<T>(T material, CapturedEntityGeometry geometry) {}
    private record Part<T>(Object owner, int slot, MeshKey<T> key, Matrix4f pose, int originX, int originZ, int category,
                           Runnable onPublished) {}
    private record ResolvedPart<T>(Part<T> part, Resident resident) {}

    private static final class Resident {
        final Mesh mesh;
        final long blend;
        long frame;

        Resident(Mesh mesh, long blend, long frame) {
            this.mesh = mesh;
            this.blend = blend;
            this.frame = frame;
        }
    }
}
