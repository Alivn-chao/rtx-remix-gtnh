/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.HeldLightPolicy;
import com.nvidia.rtxremix.core.HeldTorchEffectMath;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.ParticleQuadWriter;
import com.nvidia.rtxremix.core.ParticleTintPolicy;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Emits procedural flickering flame and rising smoke billboards onto hand-held
 * lit torches in both first-person (mainhand + Backhand offhand) and third-person,
 * reusing {@link WorldParticleCapture}'s emissive particle atlas material.
 *
 * <p>Ported from upstream {@code HeldItemEffectsRenderer} ({@code bf4d871}).</p>
 */
@Lwjgl3Aware
final class HeldTorchEffectsPass implements AutoCloseable {
    private static final int MAX_CAPTURED_TORCHES = 64;
    private static final int FLAME_TILE_X = 0;
    private static final int FLAME_TILE_Y = 3;
    private static final int SMOKE_TILE_Y = 0;
    private static final float CELL_SIZE = 1.0f / 16.0f;
    private static final float TICKS_PER_SECOND = 20.0f;

    private static final int FLAME_COLOR = ParticleQuadWriter.packColor(1.0f, 1.0f, 1.0f, 1.0f);
    private static final int SMOKE_COLOR = ParticleQuadWriter.packColor(
            ParticleTintPolicy.SOOT_GREY,
            ParticleTintPolicy.SOOT_GREY,
            ParticleTintPolicy.SOOT_GREY,
            HeldTorchEffectMath.SMOKE_OPACITY);

    private static final int FLAME_BOUNDS_MIN = ParticleQuadWriter.packBoundsMin(
            FLAME_TILE_X * CELL_SIZE, FLAME_TILE_Y * CELL_SIZE,
            (FLAME_TILE_X + 1) * CELL_SIZE, (FLAME_TILE_Y + 1) * CELL_SIZE);
    private static final int FLAME_BOUNDS_MAX = ParticleQuadWriter.packBoundsMax(
            FLAME_TILE_X * CELL_SIZE, FLAME_TILE_Y * CELL_SIZE,
            (FLAME_TILE_X + 1) * CELL_SIZE, (FLAME_TILE_Y + 1) * CELL_SIZE);

    private static final int[] SMOKE_BOUNDS_MIN = new int[8];
    private static final int[] SMOKE_BOUNDS_MAX = new int[8];
    static {
        for (int col = 0; col < 8; col++) {
            float u0 = col * CELL_SIZE;
            float v0 = SMOKE_TILE_Y * CELL_SIZE;
            SMOKE_BOUNDS_MIN[col] = ParticleQuadWriter.packBoundsMin(u0, v0, u0 + CELL_SIZE, v0 + CELL_SIZE);
            SMOKE_BOUNDS_MAX[col] = ParticleQuadWriter.packBoundsMax(u0, v0, u0 + CELL_SIZE, v0 + CELL_SIZE);
        }
    }

    private final MeshUploader uploader;
    private final RendererScene scene;
    private final List<CapturedTorch> captured = new ArrayList<>(8);
    private int capturedCount;
    private int captureOriginX;
    private int captureOriginZ;
    private int firstPersonSeq;

    private final Quaternionf scratchFacing = new Quaternionf();
    private final Vector3f scratchEye = new Vector3f();
    private final Vector3f scratchAnchor = new Vector3f();
    private final Vector3f scratchScale = new Vector3f();
    private final Matrix4f scratchPose = new Matrix4f();
    private final Vector3f c0 = new Vector3f();
    private final Vector3f c1 = new Vector3f();
    private final Vector3f c2 = new Vector3f();
    private final Vector3f c3 = new Vector3f();
    private final HeldTorchEffectMath.Puff[] scratchPuffs = new HeldTorchEffectMath.Puff[HeldTorchEffectMath.SMOKE_SLOTS];
    private final Transform transform = new Transform();

    private ByteBuffer vertexScratch;
    private int vertexScratchQuads;
    private InstanceInfoBlendEXT particleBlend;
    private long particleBlendPtr;
    private Mesh firstPersonMesh;
    private Mesh shadowModelMesh;
    private Mesh thirdPersonMesh;
    private int lastFlameCount;
    private int lastFirstPersonFlames;
    private int lastShadowFlames;
    private int lastSmokeCount;
    private int lastFirstPersonQuads;
    private boolean loggedSubmission;

    HeldTorchEffectsPass(MeshUploader uploader, RendererScene scene) {
        this.uploader = uploader;
        this.scene = scene;
        for (int i = 0; i < scratchPuffs.length; i++) {
            scratchPuffs[i] = new HeldTorchEffectMath.Puff();
        }
        transform.setIdentity();
    }

    void beginFrame() {
        capturedCount = 0;
        firstPersonSeq = 0;
    }

    void recordHeldTorch(Object owner, Matrix4fc itemPose, float tipZ,
            boolean firstPerson, boolean hiddenShadowModel, SceneCamera camera) {
        if (capturedCount >= MAX_CAPTURED_TORCHES || itemPose == null || camera == null) return;
        if (capturedCount == 0) {
            captureOriginX = camera.originX();
            captureOriginZ = camera.originZ();
        }
        int bucket = firstPerson ? BUCKET_FIRST_PERSON : (hiddenShadowModel ? BUCKET_SHADOW_MODEL : BUCKET_THIRD_PERSON);
        int originDx = camera.originX() - captureOriginX;
        int originDz = camera.originZ() - captureOriginZ;
        itemPose.transformPosition(scratchAnchor.set(HeldTorchEffectMath.TIP_X, HeldTorchEffectMath.TIP_Y, tipZ));
        float tipX = scratchAnchor.x + originDx;
        float tipY = scratchAnchor.y;
        float tipZScene = scratchAnchor.z + originDz;
        // Deduplicate if both ItemRenderer2DMixin and AngelicaItem2DCacheMixin fire for the exact same draw.
        for (int i = 0; i < capturedCount; i++) {
            var existing = captured.get(i);
            if (existing.bucket != bucket) continue;
            float dx = existing.tipX - tipX;
            float dy = existing.tipY - tipY;
            float dz = existing.tipZScene - tipZScene;
            if (dx * dx + dy * dy + dz * dz < 1.0e-5f) return;
        }
        CapturedTorch entry;
        if (capturedCount < captured.size()) {
            entry = captured.get(capturedCount++);
        } else {
            entry = new CapturedTorch();
            captured.add(entry);
            capturedCount++;
        }
        entry.itemPose.set(itemPose);
        if (originDx != 0 || originDz != 0) {
            entry.itemPose.setTranslation(
                    entry.itemPose.m30() + originDx,
                    entry.itemPose.m31(),
                    entry.itemPose.m32() + originDz);
        }
        entry.tipZ = tipZ;
        entry.tipX = tipX;
        entry.tipY = tipY;
        entry.tipZScene = tipZScene;
        entry.bucket = bucket;
        entry.phase = firstPerson
                ? (firstPersonSeq++) * 1.0f
                : ((System.identityHashCode(owner) & 0x3F) + 2.0f);
    }

    private static final int BUCKET_FIRST_PERSON = 0;
    private static final int BUCKET_SHADOW_MODEL = 1;
    private static final int BUCKET_THIRD_PERSON = 2;

    int publish(World world, SceneCamera camera, float partialTicks, Material particleMaterial) {
        lastFlameCount = 0;
        lastFirstPersonFlames = 0;
        lastShadowFlames = 0;
        lastSmokeCount = 0;
        lastFirstPersonQuads = 0;
        int count = capturedCount;
        capturedCount = 0;
        firstPersonSeq = 0;

        if (count == 0 || world == null || camera == null || particleMaterial == null) {
            retireMeshes();
            return 0;
        }

        ensureBlend();
        var params = camera.parameters();
        HeldTorchEffectMath.facingRotation(
                params.right.x, params.right.y, params.right.z,
                params.up.x, params.up.y, params.up.z,
                params.forward.x, params.forward.y, params.forward.z,
                scratchFacing);
        float nx = -params.forward.x;
        float ny = -params.forward.y;
        float nz = -params.forward.z;
        scratchEye.set(
                (float) (camera.eyeX() - captureOriginX),
                (float) camera.eyeY(),
                (float) (camera.eyeZ() - captureOriginZ));

        double ticks = world.getTotalWorldTime() + (double) partialTicks;
        double seconds = ticks / TICKS_PER_SECOND;
        boolean firstPersonSmoke = HeldLightPolicy.isFirstPersonSmokeEnabled();

        int dx = captureOriginX - camera.originX();
        int dz = captureOriginZ - camera.originZ();
        transform.setIdentity();
        transform.matrix[3] = dx;
        transform.matrix[11] = dz;

        // Match upstream RemixEntitySubmitter.additionalCategoryFlagsForTexture(PARTICLE_ATLAS_ID):
        // always include InstanceCategoryBit.PARTICLE so Remix resolves flames and smoke in the
        // soft unordered transparency layer instead of opaque/stochastic primary depth hits.
        int fpQuads = submitBucket(BUCKET_FIRST_PERSON, count, ticks, seconds, firstPersonSmoke,
                nx, ny, nz, particleMaterial, InstanceCategoryBit.VIEW_MODEL | InstanceCategoryBit.PARTICLE);
        int shadowQuads = submitBucket(BUCKET_SHADOW_MODEL, count, ticks, seconds, firstPersonSmoke,
                nx, ny, nz, particleMaterial,
                InstanceCategoryBit.THIRD_PERSON_PLAYER_MODEL | InstanceCategoryBit.PARTICLE);
        int tpQuads = submitBucket(BUCKET_THIRD_PERSON, count, ticks, seconds, firstPersonSmoke,
                nx, ny, nz, particleMaterial, InstanceCategoryBit.PARTICLE);
        lastFirstPersonQuads = fpQuads;
        int total = fpQuads + shadowQuads + tpQuads;
        if (total > 0 && !loggedSubmission) {
            RemixClient.LOG.info("RTX Remix submitted held-torch effects (fpFlames={}, shadowFlames={}, smoke={}).",
                    lastFirstPersonFlames, lastShadowFlames, lastSmokeCount);
            loggedSubmission = true;
        }
        return total;
    }

    private int submitBucket(int bucket, int count, double ticks, double seconds,
            boolean firstPersonSmoke, float nx, float ny, float nz, Material particleMaterial, int category) {
        int torchesInBucket = 0;
        for (int i = 0; i < count; i++) {
            if (captured.get(i).bucket == bucket) torchesInBucket++;
        }
        if (torchesInBucket == 0) {
            retireMesh(bucket);
            return 0;
        }

        boolean firstPersonBucket = bucket == BUCKET_FIRST_PERSON;
        boolean emitSmoke = HeldTorchEffectMath.showsSmoke(firstPersonBucket, firstPersonSmoke);
        int quadsPerTorch = 1 + (emitSmoke ? HeldTorchEffectMath.SMOKE_SLOTS : 0);
        int totalQuads = torchesInBucket * quadsPerTorch;
        ensureVertexScratch(totalQuads);

        float displayScale = HeldTorchEffectMath.displayScale(firstPersonBucket);
        float cameraOffset = HeldTorchEffectMath.cameraOffset(firstPersonBucket);
        float depthFraction = HeldTorchEffectMath.depthFraction(firstPersonBucket);
        Quaternionfc frame = HeldTorchEffectMath.riseFrame(firstPersonBucket, scratchFacing);
        Vector3f eyeArg = firstPersonBucket ? scratchEye : null;

        int slot = 0;
        for (int i = 0; i < count; i++) {
            var torch = captured.get(i);
            if (torch.bucket != bucket) continue;

            float flicker = HeldTorchEffectMath.flicker(seconds, torch.phase);
            float bob = HeldTorchEffectMath.bob(seconds, torch.phase);
            HeldTorchEffectMath.composeFlamePose(
                    torch.itemPose, HeldTorchEffectMath.TIP_X, HeldTorchEffectMath.TIP_Y, torch.tipZ,
                    displayScale, scratchFacing, frame, flicker, bob, cameraOffset, eyeArg, depthFraction,
                    scratchAnchor, scratchScale, scratchPose);
            writeUnitQuad(slot++, scratchPose,
                    FLAME_TILE_X * CELL_SIZE, FLAME_TILE_Y * CELL_SIZE,
                    (FLAME_TILE_X + 1) * CELL_SIZE, (FLAME_TILE_Y + 1) * CELL_SIZE,
                    nx, ny, nz, FLAME_COLOR, FLAME_BOUNDS_MIN, FLAME_BOUNDS_MAX);
            lastFlameCount++;
            if (bucket == BUCKET_FIRST_PERSON) lastFirstPersonFlames++;
            else if (bucket == BUCKET_SHADOW_MODEL) lastShadowFlames++;

            if (emitSmoke) {
                HeldTorchEffectMath.evaluateSmoke(ticks, torch.phase, scratchPuffs);
                for (int s = 0; s < HeldTorchEffectMath.SMOKE_SLOTS; s++) {
                    var puff = scratchPuffs[s];
                    HeldTorchEffectMath.composeSmokePose(
                            torch.itemPose, HeldTorchEffectMath.TIP_X, HeldTorchEffectMath.TIP_Y, torch.tipZ,
                            displayScale, scratchFacing, frame, puff, cameraOffset, eyeArg, depthFraction,
                            scratchAnchor, scratchScale, scratchPose);
                    int col = HeldTorchEffectMath.smokeSpriteColumn(puff.age, puff.maxAge);
                    float u0 = col * CELL_SIZE;
                    float v0 = SMOKE_TILE_Y * CELL_SIZE;
                    writeUnitQuad(slot++, scratchPose, u0, v0, u0 + CELL_SIZE, v0 + CELL_SIZE,
                            nx, ny, nz, SMOKE_COLOR, SMOKE_BOUNDS_MIN[col], SMOKE_BOUNDS_MAX[col]);
                    if (puff.alive) lastSmokeCount++;
                }
            }
        }

        int vertexCount = slot * ParticleQuadWriter.VERTICES_PER_PARTICLE;
        int byteCount = slot * ParticleQuadWriter.VERTEX_BYTES_PER_PARTICLE;
        var source = new MeshUploader.Source(vertexCount, false, MeshUploader.Topology.QUADS, output -> {
            ByteBuffer src = vertexScratch.duplicate();
            src.position(0).limit(byteCount);
            output.put(src).flip();
            return new MeshUploader.WrittenSurface(vertexCount, particleMaterial, MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS);
        });
        Mesh next = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
        if (next == null) {
            retireMesh(bucket);
            return 0;
        }
        next.drawDoubleSided(transform, category, particleBlendPtr);
        replaceMesh(bucket, next);
        return slot;
    }

    private void writeUnitQuad(int slot, Matrix4f pose, float u0, float v0, float u1, float v1,
            float nx, float ny, float nz, int color, int boundsMin, int boundsMax) {
        pose.transformPosition(c0.set(-1.0f, -1.0f, 0.0f));
        pose.transformPosition(c1.set(1.0f, -1.0f, 0.0f));
        pose.transformPosition(c2.set(1.0f, 1.0f, 0.0f));
        pose.transformPosition(c3.set(-1.0f, 1.0f, 0.0f));
        ParticleQuadWriter.writeQuad(vertexScratch, slot,
                c0.x, c0.y, c0.z, u0, v1,
                c1.x, c1.y, c1.z, u1, v1,
                c2.x, c2.y, c2.z, u1, v0,
                c3.x, c3.y, c3.z, u0, v0,
                nx, ny, nz, color, boundsMin, boundsMax);
    }

    private void ensureVertexScratch(int quads) {
        if (vertexScratch != null && vertexScratchQuads >= quads) return;
        if (vertexScratch != null) MemoryUtil.memFree(vertexScratch);
        int cap = Math.max(16, Integer.highestOneBit(quads - 1) << 1);
        vertexScratch = MemoryUtil.memAlloc(cap * ParticleQuadWriter.VERTEX_BYTES_PER_PARTICLE)
                .order(ByteOrder.nativeOrder());
        vertexScratchQuads = cap;
    }

    private void ensureBlend() {
        if (particleBlendPtr != 0) return;
        particleBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(10);
        if (particleBlend.allocNative(0) == 0) {
            throw new IllegalStateException("Unable to allocate held-torch effect blend state");
        }
        particleBlendPtr = particleBlend.nativePtr;
    }

    private void replaceMesh(int bucket, Mesh next) {
        switch (bucket) {
            case BUCKET_FIRST_PERSON -> {
                if (firstPersonMesh != null) firstPersonMesh.retire();
                firstPersonMesh = next;
            }
            case BUCKET_SHADOW_MODEL -> {
                if (shadowModelMesh != null) shadowModelMesh.retire();
                shadowModelMesh = next;
            }
            default -> {
                if (thirdPersonMesh != null) thirdPersonMesh.retire();
                thirdPersonMesh = next;
            }
        }
    }

    private void retireMesh(int bucket) {
        replaceMesh(bucket, null);
    }

    private void retireMeshes() {
        retireMesh(BUCKET_FIRST_PERSON);
        retireMesh(BUCKET_SHADOW_MODEL);
        retireMesh(BUCKET_THIRD_PERSON);
    }

    int lastFlameCount() { return lastFlameCount; }
    int lastFirstPersonFlames() { return lastFirstPersonFlames; }
    int lastShadowFlames() { return lastShadowFlames; }
    int lastSmokeCount() { return lastSmokeCount; }
    int lastFirstPersonQuads() { return lastFirstPersonQuads; }

    void discardCapture() {
        capturedCount = 0;
        firstPersonSeq = 0;
    }

    void clearWorld() {
        capturedCount = 0;
        firstPersonSeq = 0;
        lastFlameCount = 0;
        lastFirstPersonFlames = 0;
        lastShadowFlames = 0;
        lastSmokeCount = 0;
        lastFirstPersonQuads = 0;
        retireMeshes();
    }

    void releaseTextures() {
        firstPersonMesh = null;
        shadowModelMesh = null;
        thirdPersonMesh = null;
    }

    @Override
    public void close() {
        clearWorld();
        if (vertexScratch != null) {
            MemoryUtil.memFree(vertexScratch);
            vertexScratch = null;
            vertexScratchQuads = 0;
        }
        if (particleBlend != null) {
            particleBlend.freeNative();
            particleBlend = null;
            particleBlendPtr = 0;
        }
    }

    private static final class CapturedTorch {
        final Matrix4f itemPose = new Matrix4f();
        float tipZ;
        float tipX, tipY, tipZScene;
        int bucket;
        float phase;
    }
}
