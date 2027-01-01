/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.TexturePurpose;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Keeps named block-atlas textures alive across resource reloads so reloads overwrite existing
 * GPU images in place instead of recreating them and growing VRAM monotonically.
 *
 * <p>Ported from upstream NVIDIA RTX Remix for Minecraft PR #172 ({@code aca09af}) and adapted to
 * GTNH's per-scene {@link RemixTextureStore}, direct off-heap {@link ByteBuffer} uploads, and
 * explicit material reference tracking.
 */
public final class PersistentTextures {
    public static final String ATLAS_ALBEDO = "atlas_albedo";
    public static final String ATLAS_NORMAL = "atlas_normal";
    public static final String ATLAS_HEIGHT = "atlas_height";
    public static final String ATLAS_ROUGHNESS = "atlas_roughness";
    public static final String ATLAS_METALLIC = "atlas_metallic";
    public static final String ATLAS_EMISSIVE = "atlas_emissive";
    public static final String ATLAS_SSS = "atlas_sss";
    public static final String ATLAS_SSS_ALBEDO = "atlas_sss_albedo";

    /** Matches {@code kMaxDim} in {@code remixbridge.cpp}. */
    static final int MAX_PATCH_DIM = 65535;

    private static final BiConsumer<String, Throwable> NO_OP_WARNING = (message, cause) -> {};

    public interface Uploader {
        long create(String name, ByteBuffer pixels, int width, int height, long hash, int format, int purpose);

        void overwrite(long handle, ByteBuffer pixels, int width, int height, int format);

        void destroy(long handle);

        boolean isLive(long handle);

        int referenceCount(long handle);
    }

    private static final class Slot {
        final long handle;
        final int width;
        final int height;
        final int format;
        final int purpose;
        boolean claimed;
        boolean createdInCurrentReload;

        Slot(long handle, int width, int height, int format, int purpose, boolean claimed,
                boolean createdInCurrentReload) {
            this.handle = handle;
            this.width = width;
            this.height = height;
            this.format = format;
            this.purpose = purpose;
            this.claimed = claimed;
            this.createdInCurrentReload = createdInCurrentReload;
        }
    }

    private final Uploader uploader;
    private final Map<String, Slot> slots = new LinkedHashMap<>();
    private final Set<Long> retiredHandles = new LinkedHashSet<>();
    private BiConsumer<String, Throwable> warningListener = NO_OP_WARNING;
    private boolean inReload;
    private boolean uploadedSinceRelease;
    private long createdCount;
    private long overwrittenCount;
    private long fallbackCreateCount;
    private long overwriteFailureCount;
    private long refusedReferencedCount;
    private long destroyedCount;

    public static PersistentTextures forScene(RemixTextureStore textures, Consumer<TexturePatchInfo> patchUpdater) {
        return new PersistentTextures(new SceneUploader(textures, patchUpdater));
    }

    public PersistentTextures(Uploader uploader) {
        this.uploader = Objects.requireNonNull(uploader, "uploader");
    }

    public void setWarningListener(BiConsumer<String, Throwable> listener) {
        warningListener = listener == null ? NO_OP_WARNING : listener;
    }

    /**
     * Returns bytes per pixel for formats accepted by {@code remixapi_UpdateTextureFromMemory}, or
     * {@code 0} when the format cannot be patched in place.
     */
    public static int bytesPerPixel(int format) {
        return switch (format) {
            case TextureFormat.RGBA8_UNORM, TextureFormat.RGBA8_SRGB,
                    TextureFormat.BGRA8_UNORM, TextureFormat.BGRA8_SRGB -> 4;
            case TextureFormat.RG8_UNORM -> 2;
            case TextureFormat.R8_UNORM -> 1;
            case TextureFormat.RGBA16_SFLOAT -> 8;
            case TextureFormat.RGBA32_SFLOAT -> 16;
            default -> 0;
        };
    }

    /**
     * Starts a block-atlas reload transaction so interrupted builds can roll back newly allocated
     * slots via {@link #abortReload()} without leaving half-committed claims behind.
     */
    public void beginReload() {
        drainRetired();
        inReload = true;
        uploadedSinceRelease = false;
        for (Slot slot : slots.values()) {
            slot.claimed = false;
            slot.createdInCurrentReload = false;
        }
    }

    /**
     * Uploads a named block-atlas channel, overwriting the existing texture in place when the
     * handle is still live, has zero scene references, matches size/format/purpose, and is not a
     * runtime-converted normal format ({@code NORMAL_DX} / {@code NORMAL_OGL}). Otherwise falls
     * back cleanly to creating a new texture and retiring or destroying the superseded handle.
     */
    public long upload(String name, ByteBuffer pixels, int width, int height, long hash, int format, int purpose) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Persistent texture slot name must not be empty");
        }
        Objects.requireNonNull(pixels, "pixels");
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid texture dimensions for " + name + ": " + width + "x" + height);
        }
        drainRetired();
        uploadedSinceRelease = true;

        Slot existing = slots.get(name);
        boolean hadExisting = existing != null;
        if (existing != null && canOverwrite(existing, width, height, format, purpose)) {
            try {
                uploader.overwrite(existing.handle, pixels, width, height, format);
                existing.claimed = true;
                overwrittenCount++;
                return existing.handle;
            } catch (RuntimeException | LinkageError failure) {
                overwriteFailureCount++;
                warn("Could not overwrite persistent texture " + name + "; recreating it.", failure);
                slots.remove(name);
                releaseHandle(existing.handle);
                existing = null;
            }
        } else if (existing != null && uploader.isLive(existing.handle) && uploader.referenceCount(existing.handle) > 0) {
            refusedReferencedCount++;
            warn("Persistent texture " + name + " (handle=" + existing.handle + ") still has "
                    + uploader.referenceCount(existing.handle)
                    + " live reference(s); refusing in-place overwrite and retiring until released.", null);
        }

        long handle = uploader.create(name, pixels, width, height, hash, format, purpose);
        if (handle == 0L) {
            throw new IllegalStateException("Persistent texture upload returned null handle for " + name);
        }
        createdCount++;
        if (hadExisting) {
            fallbackCreateCount++;
        }
        slots.put(name, new Slot(handle, width, height, format, purpose, true, inReload));
        if (existing != null && existing.handle != handle) {
            releaseHandle(existing.handle);
        }
        return handle;
    }

    /**
     * Commits a reload after all block-atlas channels and initial materials succeed: destroys every
     * slot not uploaded since the previous call and resets claim marks on surviving slots. A call
     * with no upload since the previous call destroys no active slots.
     */
    public void releaseUnclaimed() {
        drainRetired();
        boolean active = uploadedSinceRelease;
        uploadedSinceRelease = false;
        inReload = false;
        if (!active) {
            return;
        }
        Iterator<Slot> remaining = slots.values().iterator();
        while (remaining.hasNext()) {
            Slot slot = remaining.next();
            if (slot.claimed) {
                slot.claimed = false;
                slot.createdInCurrentReload = false;
            } else {
                remaining.remove();
                releaseHandle(slot.handle);
            }
        }
    }

    /**
     * Aborts an interrupted block-atlas build: clears claim marks on pre-existing slots and
     * releases any brand-new slots created during the failed attempt so no partial channel set or
     * stale claim can survive into the next retry.
     */
    public void abortReload() {
        uploadedSinceRelease = false;
        inReload = false;
        Iterator<Slot> it = slots.values().iterator();
        while (it.hasNext()) {
            Slot slot = it.next();
            if (slot.createdInCurrentReload) {
                it.remove();
                releaseHandle(slot.handle);
            } else {
                slot.claimed = false;
            }
        }
        drainRetired();
    }

    /** Destroys any previously retired handles whose scene references have now dropped to zero. */
    public void drainRetired() {
        if (retiredHandles.isEmpty()) {
            return;
        }
        Iterator<Long> it = retiredHandles.iterator();
        while (it.hasNext()) {
            long handle = it.next();
            if (handle == 0L || !uploader.isLive(handle)) {
                it.remove();
            } else if (uploader.referenceCount(handle) == 0) {
                it.remove();
                destroyLiveHandle(handle);
            }
        }
    }

    /**
     * Releases every tracked and retired block-atlas handle that currently has zero live scene
     * references (for example when RTX Remix is explicitly suspended via {@code /rtxremix off}
     * while keeping the session and native device open). Any handle that still has live scene
     * references is not destroyed early; it is deferred to {@code retiredHandles} until its
     * references drop to zero.
     */
    public void releaseUnreferenced() {
        inReload = false;
        uploadedSinceRelease = false;
        drainRetired();
        if (slots.isEmpty()) {
            return;
        }
        List<Long> toDestroy = new ArrayList<>();
        Iterator<Map.Entry<String, Slot>> it = slots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Slot> entry = it.next();
            Slot slot = entry.getValue();
            slot.claimed = false;
            slot.createdInCurrentReload = false;
            it.remove();
            if (slot.handle == 0L || !uploader.isLive(slot.handle)) {
                continue;
            }
            int refs = uploader.referenceCount(slot.handle);
            if (refs > 0) {
                retiredHandles.add(slot.handle);
                warn("Persistent texture " + entry.getKey() + " (handle=" + slot.handle + ") still has "
                        + refs + " live reference(s) during suspend; deferring destruction until unreferenced.", null);
            } else {
                toDestroy.add(slot.handle);
            }
        }
        if (!toDestroy.isEmpty()) {
            SceneCleanup.runAll(toDestroy.stream()
                    .map(handle -> (Runnable) () -> destroyIfLive(handle))
                    .toArray(Runnable[]::new));
        }
    }

    /**
     * Destroys every tracked and retired texture handle once during final scene shutdown.
     * Safe to invoke multiple times; already-destroyed handles are skipped.
     */
    public void destroyAll() {
        Set<Long> handles = new LinkedHashSet<>();
        for (Slot slot : slots.values()) {
            if (slot.handle != 0L) {
                handles.add(slot.handle);
            }
        }
        handles.addAll(retiredHandles);
        slots.clear();
        retiredHandles.clear();
        inReload = false;
        uploadedSinceRelease = false;
        if (handles.isEmpty()) {
            return;
        }
        SceneCleanup.runAll(handles.stream()
                .map(handle -> (Runnable) () -> destroyIfLive(handle))
                .toArray(Runnable[]::new));
    }

    private boolean canOverwrite(Slot slot, int width, int height, int format, int purpose) {
        // The runtime converts DirectX/OpenGL normal maps on creation and refuses to patch them.
        return slot.handle != 0L
                && width <= MAX_PATCH_DIM
                && height <= MAX_PATCH_DIM
                && bytesPerPixel(format) > 0
                && slot.width == width
                && slot.height == height
                && slot.format == format
                && slot.purpose == purpose
                && purpose != TexturePurpose.NORMAL_DX
                && purpose != TexturePurpose.NORMAL_OGL
                && uploader.isLive(slot.handle)
                && uploader.referenceCount(slot.handle) == 0;
    }

    private void releaseHandle(long handle) {
        if (handle == 0L || !uploader.isLive(handle)) {
            return;
        }
        if (uploader.referenceCount(handle) > 0) {
            retiredHandles.add(handle);
            return;
        }
        destroyLiveHandle(handle);
    }

    private void destroyIfLive(long handle) {
        if (handle == 0L || !uploader.isLive(handle)) {
            return;
        }
        destroyLiveHandle(handle);
    }

    private void destroyLiveHandle(long handle) {
        try {
            uploader.destroy(handle);
            destroyedCount++;
        } catch (RuntimeException | LinkageError failure) {
            if (uploader.isLive(handle)) {
                retiredHandles.add(handle);
            }
            throw failure;
        }
    }

    private void warn(String message, Throwable cause) {
        warningListener.accept(message, cause);
    }

    public int slotCount() { return slots.size(); }
    public int retiredCount() { return retiredHandles.size(); }

    public long handleOf(String name) {
        Slot slot = slots.get(name);
        return slot == null ? 0L : slot.handle;
    }

    public long createdCount() { return createdCount; }
    public long overwrittenCount() { return overwrittenCount; }
    public long fallbackCreateCount() { return fallbackCreateCount; }
    public long overwriteFailureCount() { return overwriteFailureCount; }
    public long refusedReferencedCount() { return refusedReferencedCount; }
    public long destroyedCount() { return destroyedCount; }

    private static final class SceneUploader implements Uploader {
        private final RemixTextureStore textures;
        private final Consumer<TexturePatchInfo> patchUpdater;

        private SceneUploader(RemixTextureStore textures, Consumer<TexturePatchInfo> patchUpdater) {
            this.textures = Objects.requireNonNull(textures, "textures");
            this.patchUpdater = Objects.requireNonNull(patchUpdater, "patchUpdater");
        }

        @Override
        public long create(String name, ByteBuffer pixels, int width, int height, long hash, int format, int purpose) {
            ByteBuffer uploadBuffer = prepareDirectBuffer(pixels, width, height, format);
            return textures.createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(hash)
                    .size(width, height)
                    .format(format)
                    .purpose(purpose)
                    .pixelData(uploadBuffer)
                    .build());
        }

        @Override
        public void overwrite(long handle, ByteBuffer pixels, int width, int height, int format) {
            int bpp = bytesPerPixel(format);
            if (bpp == 0) {
                throw new IllegalArgumentException("Unsupported texture format for in-place overwrite: " + format);
            }
            if (width <= 0 || height <= 0 || width > MAX_PATCH_DIM || height > MAX_PATCH_DIM) {
                throw new IllegalArgumentException("Unsupported texture patch dimensions: " + width + "x" + height);
            }
            long rowPitch = (long) width * bpp;
            if (rowPitch > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Row pitch exceeds 32-bit range: " + rowPitch);
            }
            ByteBuffer uploadBuffer = prepareDirectBuffer(pixels, width, height, format);

            var patch = new TexturePatch();
            patch.dstX = 0;
            patch.dstY = 0;
            patch.width = width;
            patch.height = height;
            patch.pixelData = uploadBuffer;
            patch.rowPitch = (int) rowPitch;
            patch.format = format;

            var entry = new TextureBatchEntry();
            entry.handle = handle;
            entry.patches = new TexturePatch[]{patch};

            var info = new TexturePatchInfo();
            info.entries = new TextureBatchEntry[]{entry};
            patchUpdater.accept(info);
        }

        @Override
        public void destroy(long handle) {
            textures.destroy(handle);
        }

        @Override
        public boolean isLive(long handle) {
            return textures.isLive(handle);
        }

        @Override
        public int referenceCount(long handle) {
            return textures.referenceCount(handle);
        }

        private static ByteBuffer prepareDirectBuffer(ByteBuffer pixels, int width, int height, int format) {
            if (pixels == null || !pixels.isDirect()) {
                throw new IllegalArgumentException("Persistent texture pixelData must be a direct ByteBuffer");
            }
            int bpp = bytesPerPixel(format);
            if (bpp > 0) {
                long required = (long) width * height * bpp;
                if (pixels.remaining() < required) {
                    throw new IllegalArgumentException("Pixel buffer too small: remaining=" + pixels.remaining()
                            + ", required=" + required);
                }
            }
            return pixels.position() == 0 ? pixels : pixels.slice();
        }
    }
}
