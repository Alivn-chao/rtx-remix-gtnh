package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Shader draw resources. Collect only after retained instances have detached from stale meshes. */
public final class ShaderMeshCache {
    public record MeshKey(Object vertexArray, int vertexBuffer, int indexBuffer, int count,
            Material material, int alphaBucket) {}
    public record MaterialKey(long texture, boolean blended, int rgb) {}
    private record Texture(long handle, int bytes) {}

    private static final class Entry {
        final Mesh mesh;
        long lastUse;
        Entry(Mesh mesh, long frame) {
            this.mesh = mesh;
            this.lastUse = frame;
        }
    }

    private final RemixTextureStore textures;
    private final Map<MeshKey, Entry> meshes = new HashMap<>();
    private final Map<MaterialKey, Material> materials = new HashMap<>();
    private final Map<Integer, Texture> imports = new HashMap<>();
    private final Set<Texture> replaced = new HashSet<>();
    private final Set<Material> used = new HashSet<>();
    private long frame;
    private long vertices;
    private long textureBytes;

    public ShaderMeshCache(RemixTextureStore textures) {
        this.textures = textures;
    }

    public Mesh find(MeshKey key) {
        Entry entry = meshes.get(key);
        if (entry == null) return null;
        entry.lastUse = frame;
        return entry.mesh;
    }

    public boolean fits(int count) {
        return count > 0 && count <= 3_000_000L - vertices && meshes.size() < 512;
    }

    public void store(MeshKey key, Mesh mesh) {
        if (meshes.putIfAbsent(key, new Entry(mesh, frame)) != null) {
            throw new IllegalStateException("Shader mesh already cached");
        }
        vertices += key.count();
    }

    public Material find(MaterialKey key) { return materials.get(key); }
    public void store(MaterialKey key, Material material) { materials.put(key, material); }

    public long imported(int id) {
        var texture = imports.get(id);
        return texture == null ? 0 : texture.handle();
    }

    public boolean fitsTexture(int bytes) {
        return bytes > 0 && bytes <= 128L * 1024 * 1024 - textureBytes && imports.size() + replaced.size() < 64;
    }

    public void imported(int id, long handle, int bytes) {
        if (handle == 0) return;
        invalidate(id);
        imports.put(id, new Texture(handle, bytes));
        textureBytes += bytes;
    }

    public void invalidate(int id) {
        // GL may immediately recycle the name. Materials are keyed by the Remix
        // texture handle, so this frame can still finish using the original import.
        var texture = imports.remove(id);
        if (texture != null) replaced.add(texture);
    }

    public void endFrame() {
        frame++;
        collect(false);
    }

    public void clear() {
        collect(true);
    }

    private void collect(boolean all) {
        if (meshes.isEmpty() && materials.isEmpty() && imports.isEmpty() && replaced.isEmpty()) return;
        used.clear();
        var it = meshes.entrySet().iterator();
        while (it.hasNext()) {
            var next = it.next();
            var entry = next.getValue();
            if (!all && frame - entry.lastUse < 2) {
                used.add(next.getKey().material());
                continue;
            }
            entry.mesh.retire();
            vertices -= next.getKey().count();
            it.remove();
        }
        materials.values().removeIf(material -> {
            if (used.contains(material)) return false;
            material.close();
            return true;
        });
        used.clear();
        imports.values().removeIf(this::releaseIfUnused);
        replaced.removeIf(this::releaseIfUnused);
    }

    private boolean releaseIfUnused(Texture texture) {
        if (textures.referenceCount(texture.handle()) != 0) return false;
        textures.destroy(texture.handle());
        textureBytes -= texture.bytes();
        return true;
    }
}
