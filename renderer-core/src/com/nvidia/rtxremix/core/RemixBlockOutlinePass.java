/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Captures the targeted block's outline and submits it to Remix as thin
 * camera-facing ribbon quads under {@link InstanceCategoryBit#WORLD_UI}.
 */
public final class RemixBlockOutlinePass implements AutoCloseable {
    // Matches Minecraft's VIEW_OFFSET_Z_LAYERING transform to prevent coplanar z-fighting.
    public static final float VANILLA_VIEW_OFFSET_SCALE = 0.99975586F;
    private static final float OUTLINE_OPACITY = 0.9F;
    private static final double MIN_VECTOR_LENGTH_SQUARED = 1.0E-12;
    private static final double MIN_HALF_WIDTH_WORLD_UNITS = 0.0005;
    private static final int VERTICES_PER_EDGE = 4;
    private static final int WHITE_VERTEX_COLOR = 0xFFFFFFFF;
    private static final long MATERIAL_HASH = (1L << 55) + 1L;

    public record OutlineEdge(
            double startX, double startY, double startZ,
            double endX, double endY, double endZ) {}

    private final MeshUploader uploader;
    private final RemixMeshStore meshStore;
    private final RemixMaterialStore materialStore;
    private final Transform transform = new Transform();

    private BlockOutlineSnapshot pendingOutline;
    private Mesh outlineMesh;
    private Material outlineMaterial;
    private int lastSubmittedEdges;

    public RemixBlockOutlinePass(MeshUploader uploader, RemixMeshStore meshStore, RemixMaterialStore materialStore) {
        this.uploader = uploader;
        this.meshStore = meshStore;
        this.materialStore = materialStore;
    }

    public static List<OutlineEdge> edgesForBox(
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ) {
        var edges = new ArrayList<OutlineEdge>(12);
        // Bottom face (4 edges)
        edges.add(new OutlineEdge(minX, minY, minZ, maxX, minY, minZ));
        edges.add(new OutlineEdge(maxX, minY, minZ, maxX, minY, maxZ));
        edges.add(new OutlineEdge(maxX, minY, maxZ, minX, minY, maxZ));
        edges.add(new OutlineEdge(minX, minY, maxZ, minX, minY, minZ));
        // Top face (4 edges)
        edges.add(new OutlineEdge(minX, maxY, minZ, maxX, maxY, minZ));
        edges.add(new OutlineEdge(maxX, maxY, minZ, maxX, maxY, maxZ));
        edges.add(new OutlineEdge(maxX, maxY, maxZ, minX, maxY, maxZ));
        edges.add(new OutlineEdge(minX, maxY, maxZ, minX, maxY, minZ));
        // Vertical pillars (4 edges)
        edges.add(new OutlineEdge(minX, minY, minZ, minX, maxY, minZ));
        edges.add(new OutlineEdge(maxX, minY, minZ, maxX, maxY, minZ));
        edges.add(new OutlineEdge(maxX, minY, maxZ, maxX, maxY, maxZ));
        edges.add(new OutlineEdge(minX, minY, maxZ, minX, maxY, maxZ));
        return edges;
    }

    public void beginFrame() {
        pendingOutline = null;
    }

    public void capture(
            Object world,
            double cameraX, double cameraY, double cameraZ,
            double tanHalfFov,
            double lineWidthPixels,
            int framebufferHeight,
            List<OutlineEdge> edges) {
        if (world == null || edges == null || edges.isEmpty() || framebufferHeight <= 0) {
            pendingOutline = null;
            return;
        }
        pendingOutline = new BlockOutlineSnapshot(
                world, cameraX, cameraY, cameraZ, tanHalfFov, lineWidthPixels, framebufferHeight, edges);
    }

    public boolean hasPendingCapture() {
        return pendingOutline != null;
    }

    public void discardCapture() {
        pendingOutline = null;
    }

    public int publish(Object currentWorld, int originX, int originZ) {
        lastSubmittedEdges = 0;
        BlockOutlineSnapshot outline = pendingOutline;
        pendingOutline = null;
        if (outline == null || currentWorld != outline.world()) {
            retireMesh();
            return 0;
        }
        int maxEdges = outline.edges().size();
        if (maxEdges == 0) {
            retireMesh();
            return 0;
        }
        Material material = getOrCreateMaterial();
        int[] emittedCounter = new int[1];
        var source = new MeshUploader.Source(maxEdges * VERTICES_PER_EDGE, false, MeshUploader.Topology.QUADS, output -> {
            int emitted = 0;
            for (int i = 0; i < maxEdges; i++) {
                if (writeEdgeRibbon(outline.edges().get(i), outline, output)) {
                    emitted++;
                }
            }
            emittedCounter[0] = emitted;
            output.flip();
            return new MeshUploader.WrittenSurface(emitted * VERTICES_PER_EDGE, material);
        });
        Mesh next = uploader.upload(meshStore, List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
        int emitted = emittedCounter[0];
        if (emitted == 0 || next == null) {
            if (next != null) next.discard();
            retireMesh();
            return 0;
        }
        transform.setIdentity();
        transform.matrix[3] = (float) (outline.cameraX() - originX);
        transform.matrix[7] = (float) outline.cameraY();
        transform.matrix[11] = (float) (outline.cameraZ() - originZ);
        next.drawDoubleSided(transform, InstanceCategoryBit.WORLD_UI, 0L);
        replaceMesh(next);
        lastSubmittedEdges = emitted;
        return emitted;
    }

    public int lastSubmittedEdges() {
        return lastSubmittedEdges;
    }

    static boolean writeEdgeRibbon(OutlineEdge source, BlockOutlineSnapshot outline, ByteBuffer output) {
        double startX = source.startX() * VANILLA_VIEW_OFFSET_SCALE;
        double startY = source.startY() * VANILLA_VIEW_OFFSET_SCALE;
        double startZ = source.startZ() * VANILLA_VIEW_OFFSET_SCALE;
        double endX = source.endX() * VANILLA_VIEW_OFFSET_SCALE;
        double endY = source.endY() * VANILLA_VIEW_OFFSET_SCALE;
        double endZ = source.endZ() * VANILLA_VIEW_OFFSET_SCALE;

        double edgeX = endX - startX;
        double edgeY = endY - startY;
        double edgeZ = endZ - startZ;
        double edgeLengthSquared = edgeX * edgeX + edgeY * edgeY + edgeZ * edgeZ;
        if (edgeLengthSquared < MIN_VECTOR_LENGTH_SQUARED) return false;
        double invEdgeLen = 1.0 / Math.sqrt(edgeLengthSquared);
        edgeX *= invEdgeLen;
        edgeY *= invEdgeLen;
        edgeZ *= invEdgeLen;

        double midX = (startX + endX) * 0.5;
        double midY = (startY + endY) * 0.5;
        double midZ = (startZ + endZ) * 0.5;
        double distance = Math.sqrt(midX * midX + midY * midY + midZ * midZ);
        double halfWidth = Math.max(
                MIN_HALF_WIDTH_WORLD_UNITS,
                distance * outline.tanHalfFov() * outline.lineWidthPixels() / outline.framebufferHeight());

        double viewX = -midX;
        double viewY = -midY;
        double viewZ = -midZ;

        double sideX = edgeY * viewZ - edgeZ * viewY;
        double sideY = edgeZ * viewX - edgeX * viewZ;
        double sideZ = edgeX * viewY - edgeY * viewX;
        double sideLenSq = sideX * sideX + sideY * sideY + sideZ * sideZ;
        if (sideLenSq < MIN_VECTOR_LENGTH_SQUARED) {
            if (Math.abs(edgeX) < 0.9) {
                sideX = 0.0;
                sideY = edgeZ;
                sideZ = -edgeY;
            } else {
                sideX = -edgeZ;
                sideY = 0.0;
                sideZ = edgeX;
            }
            sideLenSq = sideX * sideX + sideY * sideY + sideZ * sideZ;
        }
        double invSideLen = 1.0 / Math.sqrt(sideLenSq);
        sideX *= invSideLen;
        sideY *= invSideLen;
        sideZ *= invSideLen;

        float nx = (float) (sideY * edgeZ - sideZ * edgeY);
        float ny = (float) (sideZ * edgeX - sideX * edgeZ);
        float nz = (float) (sideX * edgeY - sideY * edgeX);

        startX -= edgeX * halfWidth;
        startY -= edgeY * halfWidth;
        startZ -= edgeZ * halfWidth;
        endX += edgeX * halfWidth;
        endY += edgeY * halfWidth;
        endZ += edgeZ * halfWidth;

        double wx = sideX * halfWidth;
        double wy = sideY * halfWidth;
        double wz = sideZ * halfWidth;

        writeVertex(output, startX + wx, startY + wy, startZ + wz, nx, ny, nz);
        writeVertex(output, startX - wx, startY - wy, startZ - wz, nx, ny, nz);
        writeVertex(output, endX - wx, endY - wy, endZ - wz, nx, ny, nz);
        writeVertex(output, endX + wx, endY + wy, endZ + wz, nx, ny, nz);
        return true;
    }

    private static void writeVertex(ByteBuffer out, double x, double y, double z, float nx, float ny, float nz) {
        int base = out.position();
        out.putFloat(base, (float) x);
        out.putFloat(base + 4, (float) y);
        out.putFloat(base + 8, (float) z);
        out.putFloat(base + 12, nx);
        out.putFloat(base + 16, ny);
        out.putFloat(base + 20, nz);
        out.putFloat(base + 24, 0.0F);
        out.putFloat(base + 28, 0.0F);
        out.putInt(base + 32, WHITE_VERTEX_COLOR);
        out.putInt(base + 36, 0);
        out.putInt(base + 40, 0);
        out.putInt(base + 44, 0);
        out.putInt(base + 48, 0);
        out.putInt(base + 52, 0);
        out.putInt(base + 56, 0);
        out.putInt(base + 60, 0);
        out.position(base + HardcodedVertex.STRIDE);
    }

    private Material getOrCreateMaterial() {
        if (outlineMaterial != null) return outlineMaterial;
        MaterialInfoOpaqueEXT opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(0.0F, 0.0F, 0.0F)
                .opacityConstant(OUTLINE_OPACITY)
                .roughnessConstant(1.0F)
                .metallicConstant(0.0F)
                .useDrawCallAlphaState(false)
                .blendEnabled(true)
                .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                .build();
        outlineMaterial = materialStore.create(MaterialInfo.builder()
                .hash(MATERIAL_HASH)
                .opaqueExt(opaque)
                .build());
        return outlineMaterial;
    }

    private void replaceMesh(Mesh next) {
        if (outlineMesh != null && outlineMesh != next) outlineMesh.retire();
        outlineMesh = next;
    }

    private void retireMesh() {
        if (outlineMesh != null) {
            outlineMesh.retire();
            outlineMesh = null;
        }
    }

    public void clearWorld() {
        pendingOutline = null;
        lastSubmittedEdges = 0;
        retireMesh();
    }

    public void releaseMaterials() {
        clearWorld();
        if (outlineMaterial != null) {
            outlineMaterial.close();
            outlineMaterial = null;
        }
    }

    @Override
    public void close() {
        releaseMaterials();
    }

    record BlockOutlineSnapshot(
            Object world,
            double cameraX, double cameraY, double cameraZ,
            double tanHalfFov,
            double lineWidthPixels,
            int framebufferHeight,
            List<OutlineEdge> edges) {}
}
