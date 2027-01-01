/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoRectEXT;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.GtswnWirelessVisualMath;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.terrain.BlockLightIntensityControls;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Native RTX Remix pass for GT-Simple-Wireless-Network ({@code gtswn}):
 * converts {@code LinkNodeVisualHandler}'s animated hexagonal energy/dynamo link panels,
 * 3D extruded honeycomb relief walls, floating energy cubes, and
 * {@code QuantumVoxelParticleHandler}'s quantum voxel cubes from late OpenGL overlays into
 * ray-traced emissive RTX geometry with real colored {@link LightInfoRectEXT} area lights
 * and {@link LightInfoSphereEXT} quantum node lights.
 *
 * <p>Uses a zero-dependency lazy reflection bridge so the mod loads cleanly when
 * {@code gtswn} is absent and automatically falls back to {@code gtswn}'s host OpenGL
 * renderer if disabled or if upstream internals change.</p>
 */
@Lwjgl3Aware
final class GtswnWirelessPass implements AutoCloseable {
    private static final boolean ENABLED = !Boolean.getBoolean("rtxremix.gtnh.disableGtswnVisuals");
    private static final int MAX_VISIBLE_NODES = 128;
    private static final int MAX_NODE_LIGHTS = 24;
    private static final int MAX_QUANTUM_LIGHTS = 12;
    private static final int MAX_CUBES = 512;
    private static final int MAX_VARIANTS = 24;
    private static final double TEXTURE_UPDATE_MIN_DT = 1.0 / 60.0;
    private static final double RELIEF_UPDATE_MIN_DT = 1.0 / 20.0;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x7400L);

    private static final Comparator<NodeEntry> NEAREST_NODE =
            Comparator.comparingDouble(NodeEntry::distSq)
                    .thenComparingInt(NodeEntry::x)
                    .thenComparingInt(NodeEntry::y)
                    .thenComparingInt(NodeEntry::z)
                    .thenComparingInt(NodeEntry::side);

    private final RemixAPI api;
    private final MeshUploader uploader;
    private final RendererScene scene;
    private final Transform transform = new Transform();

    private final RetainedLightRegistry<NodeLightKey, NodeLightPlacement> nodeLights;
    private final RetainedLightRegistry<QuantumLightKey, QuantumLightPlacement> quantumLights;
    private final Map<NodeLightKey, NodeLightPlacement> selectedNodeLights = new HashMap<>();
    private final Map<QuantumLightKey, QuantumLightPlacement> selectedQuantumLights = new HashMap<>();

    private Bridge bridge;
    private boolean bridgeChecked;
    private boolean failed;
    private boolean loggedActive;

    // Cached static geometry derived from LinkNodeVisuals$Geometry whenever (depth, relief) changes.
    private double cachedDepth = Double.NaN;
    private double cachedRelief = Double.NaN;
    private float[][][] capCoords;    // [side 0..5][cellIdx][24]
    private float[][][][] wallCoords; // [side 0..5][cellIdx][edge 0..5][12] (x0,y0,z0 .. x3,y3,z3)
    private double[] cellDepths;
    private double[][] cellLightScratch;

    // Shared 1x1 white emissive materials & blends.
    private long whiteTexture;
    private Material reliefMaterial;
    private Material cubeCoreMaterial;
    private Material cubeHaloMaterial;
    private InstanceInfoBlendEXT alphaEmissiveBlend;
    private InstanceInfoBlendEXT additiveHaloBlend;
    private long alphaEmissiveBlendPtr;
    private long additiveHaloBlendPtr;

    // Per-variant animated 64x64 hex cap textures & materials.
    private final Map<Integer, VariantAsset> variants = new HashMap<>();
    private final int[] baseArgbScratch = new int[GtswnWirelessVisualMath.HEX_TEX_PIXELS];
    private final int[] glowArgbScratch = new int[GtswnWirelessVisualMath.HEX_TEX_PIXELS];
    private final float[] lightRgbScratch = new float[3];

    // Per-frame dynamic meshes (floating cubes) retired cleanly on next frame or world unload.
    private final List<Mesh> activeMeshes = new ArrayList<>();
    // Cached resident relief-wall mesh rebuilt only on layout change or throttled brightness step.
    private Mesh cachedReliefMesh;
    private long cachedReliefSig;
    private int cachedReliefQuads;
    private double lastReliefTime = Double.NaN;
    private final List<NodeEntry> frameNodes = new ArrayList<>();
    private final Map<Integer, List<NodeEntry>> nodesByVariant = new HashMap<>();
    private final List<CubeEntry> frameCubes = new ArrayList<>();

    private int lastNodeCount;
    private int lastCubeCount;
    private int lastLightCount;

    GtswnWirelessPass(RemixAPI api, MeshUploader uploader, RendererScene scene) {
        this.api = api;
        this.uploader = uploader;
        this.scene = scene;
        this.nodeLights = scene.terrainLights().registry(NodeLightPlacement::describe);
        this.quantumLights = scene.terrainLights().registry(QuantumLightPlacement::describe);
        transform.setIdentity();
    }

    boolean ownsLinkNodeVisuals(Minecraft game) {
        if (!ENABLED || failed || game == null || game.theWorld == null) return false;
        Bridge b = ensureBridge();
        if (b == null || !b.linkReady) return false;
        try {
            String material = b.tapMaterial();
            if (!b.usesEffects(material)) return false;
            return b.linkWorld() == game.theWorld;
        } catch (RuntimeException | LinkageError error) {
            failPass(error);
            return false;
        }
    }

    boolean ownsQuantumParticles(Minecraft game) {
        if (!ENABLED || failed || game == null || game.theWorld == null) return false;
        Bridge b = ensureBridge();
        if (b == null || !b.quantumReady) return false;
        try {
            return b.quantumWorld() == game.theWorld;
        } catch (RuntimeException | LinkageError error) {
            failPass(error);
            return false;
        }
    }

    int lastNodeCount() { return lastNodeCount; }
    int lastCubeCount() { return lastCubeCount; }
    int lastLightCount() { return lastLightCount; }

    int publish(Minecraft game, SceneCamera camera, float partialTicks) {
        retireFrameMeshes();
        lastNodeCount = 0;
        lastCubeCount = 0;
        lastLightCount = 0;
        if (!ENABLED || failed || game == null || game.theWorld == null || camera == null) {
            retireStaticNodeMeshes();
            clearLights();
            return 0;
        }
        Bridge b = ensureBridge();
        if (b == null) {
            retireStaticNodeMeshes();
            clearLights();
            return 0;
        }

        try {
            World world = game.theWorld;
            double eyeX = camera.eyeX();
            double eyeY = camera.eyeY();
            double eyeZ = camera.eyeZ();
            int originX = camera.originX();
            int originZ = camera.originZ();
            double timeSeconds = ((float) world.getTotalWorldTime() + partialTicks) / 20.0;

            frameNodes.clear();
            for (var list : nodesByVariant.values()) list.clear();
            frameCubes.clear();
            selectedNodeLights.clear();
            selectedQuantumLights.clear();

            int totalQuads = 0;
            boolean highMode = false;
            float linkOpacity = 1.0f;
            int voltagePercent = 75;
            boolean voltageColors = true;

            if (b.linkReady && b.linkWorld() == world) {
                String tapMaterial = b.tapMaterial();
                if (b.usesEffects(tapMaterial)) {
                    highMode = "high".equals(tapMaterial);
                    linkOpacity = Math.max(0.05f, Math.min(1.0f, b.linkNodeOpacity()));
                    voltageColors = b.tapVoltageColorsEnabled();
                    voltagePercent = b.tapVoltageColorPercent();
                    int renderDist = Math.max(8, Math.min(128, b.tapRenderDistance()));
                    double maxDistSq = (double) renderDist * renderDist;

                    if (highMode) {
                        ensureGeometry(b, b.linkNodeDepth(), b.linkNodeRelief());
                        b.fillBrightness(timeSeconds, cellLightScratch);
                    }

                    collectLinkNodes(b, world, partialTicks, eyeX, eyeY, eyeZ, maxDistSq,
                            tapMaterial, highMode, voltageColors, voltagePercent);

                    if (b.tapParticleDensity() > 0.0 && game.gameSettings.particleSetting < 2) {
                        collectLinkParticles(b, partialTicks, eyeX, eyeY, eyeZ, maxDistSq,
                                highMode, voltageColors, voltagePercent);
                    }
                }
            }

            if (b.quantumReady && b.quantumWorld() == world) {
                if (b.quantumParticleDensity() > 0.0 && game.gameSettings.particleSetting < 2) {
                    collectQuantumParticles(b, partialTicks, eyeX, eyeY, eyeZ);
                }
                collectQuantumLights(b, world, eyeX, eyeY, eyeZ, originX, originZ);
            }

            if (!frameNodes.isEmpty() || !frameCubes.isEmpty()) {
                ensureSharedMaterials();
                transform.setIdentity();
                if (highMode && !frameNodes.isEmpty()) {
                    totalQuads += submitHexCaps(b, timeSeconds, linkOpacity, originX, originZ);
                    totalQuads += submitReliefWalls(timeSeconds, linkOpacity, voltagePercent, originX, originZ);
                } else {
                    retireStaticNodeMeshes();
                }
                if (!frameCubes.isEmpty()) {
                    totalQuads += submitGlowingCubes(originX, originZ);
                }
            } else {
                retireStaticNodeMeshes();
            }

            updateNodeLights(originX, originZ, voltagePercent);
            reconcileLights();

            lastNodeCount = frameNodes.size();
            lastCubeCount = frameCubes.size();
            lastLightCount = selectedNodeLights.size() + selectedQuantumLights.size();
            if (!loggedActive && (lastNodeCount > 0 || lastCubeCount > 0)) {
                RemixClient.LOG.info("RTX Remix native GTSWN wireless visuals active (nodes={}, cubes={}, lights={}).",
                        lastNodeCount, lastCubeCount, lastLightCount);
                loggedActive = true;
            }
            return totalQuads;
        } catch (RuntimeException | LinkageError error) {
            failPass(error);
            return 0;
        }
    }

    private void collectLinkNodes(Bridge b, World world, float partialTicks,
            double eyeX, double eyeY, double eyeZ, double maxDistSq,
            String tapMaterial, boolean highMode, boolean voltageColors, int voltagePercent) {
        List<?> visible = b.visibleSources();
        if (visible == null || visible.isEmpty()) return;
        long worldTime = world.getTotalWorldTime();

        for (int i = 0, n = visible.size(); i < n; i++) {
            Object src = visible.get(i);
            if (src == null) continue;
            TileEntity host = b.sourceHost(src);
            if (host == null || host.isInvalid() || host.getWorldObj() != world) continue;
            double dx = (host.xCoord + 0.5) - eyeX;
            double dy = (host.yCoord + 0.5) - eyeY;
            double dz = (host.zCoord + 0.5) - eyeZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > maxDistSq) continue;
            if (!b.sourceValid(src)) continue;

            int side = b.sourceSide(src);
            if (side < 0 || side >= 6) continue;
            boolean energy = b.sourceEnergy(src);
            int machineRgb = b.sourceMachineRgb(src);
            int voltageRgb = b.voltageRgb(tapMaterial, voltageColors, machineRgb);
            int rings = voltageRgb < 0 ? 3 : b.voltageRings(voltagePercent);
            int variantKey = (voltageRgb << 3) | ((rings - 1) << 1) | (energy ? 0 : 1);

            double elapsed = b.installElapsed(src, worldTime, partialTicks);
            float a0 = (float) b.installAlpha(0, elapsed);
            float a1 = (float) b.installAlpha(1, elapsed);
            float a2 = (float) b.installAlpha(2, elapsed);
            float a3 = (float) b.installAlpha(3, elapsed);
            if (a0 <= 0.001f && a1 <= 0.001f && a2 <= 0.001f && a3 <= 0.001f) continue;

            var entry = new NodeEntry(host.xCoord, host.yCoord, host.zCoord, side,
                    energy, voltageRgb, rings, variantKey, distSq, a0, a1, a2, a3);
            frameNodes.add(entry);
        }

        if (frameNodes.size() > MAX_VISIBLE_NODES) {
            frameNodes.sort(NEAREST_NODE);
            while (frameNodes.size() > MAX_VISIBLE_NODES) {
                frameNodes.remove(frameNodes.size() - 1);
            }
        }
        if (highMode) {
            for (int i = 0, n = frameNodes.size(); i < n; i++) {
                var node = frameNodes.get(i);
                nodesByVariant.computeIfAbsent(node.variantKey(), k -> new ArrayList<>()).add(node);
            }
        }
    }

    private void collectLinkParticles(Bridge b, float partialTicks,
            double eyeX, double eyeY, double eyeZ, double maxDistSq,
            boolean highMode, boolean voltageColors, int voltagePercent) {
        List<?> particles = b.linkParticles();
        if (particles == null || particles.isEmpty()) return;
        int effectivePercent = (highMode && voltageColors) ? voltagePercent : 0;
        double depth = b.linkNodeDepth();
        double relief = b.linkNodeRelief();
        float radius = (float) (0.0357 * b.tapParticleSizePercent() / 100.0);
        if (radius <= 0.001f) return;

        for (int i = 0, n = particles.size(); i < n && frameCubes.size() < MAX_CUBES; i++) {
            Object p = particles.get(i);
            if (p == null) continue;
            Object src = b.particleSource(p);
            if (src == null) continue;
            TileEntity host = b.sourceHost(src);
            if (host == null || host.isInvalid()) continue;
            int life = b.particleLife(p);
            if (life <= 0) continue;
            double ageF = b.particleAge(p) + (double) partialTicks;
            double progress = ageF / life;
            if (progress < 0.0 || progress > 1.0) continue;

            double u = b.particleU(p);
            double v = b.particleV(p);
            Object cell = highMode ? b.ensureParticleCell(p, u, v) : null;
            boolean energy = b.sourceEnergy(src);
            int side = b.sourceSide(src);
            double pDepth = b.particleDepth(cell, depth, relief, energy, progress);
            double wx = host.xCoord + b.pointCoordinate(side, 0, u, v, pDepth);
            double wy = host.yCoord + b.pointCoordinate(side, 1, u, v, pDepth);
            double wz = host.zCoord + b.pointCoordinate(side, 2, u, v, pDepth);

            double dx = wx - eyeX;
            double dy = wy - eyeY;
            double dz = wz - eyeZ;
            if (dx * dx + dy * dy + dz * dz > maxDistSq) continue;

            b.ensureParticleColor(p, effectivePercent);
            float r = b.particleRed(p);
            float g = b.particleGreen(p);
            float bl = b.particleBlue(p);
            float bodyA = (float) b.particleOpacity(ageF, life, false);
            float glowA = (float) b.particleOpacity(ageF, life, true);
            if (bodyA <= 0.01f && glowA <= 0.01f) continue;

            frameCubes.add(new CubeEntry(wx, wy, wz, radius, r, g, bl, bodyA, glowA));
        }
    }

    private void collectQuantumParticles(Bridge b, float partialTicks, double eyeX, double eyeY, double eyeZ) {
        List<?> particles = b.quantumParticles();
        if (particles == null || particles.isEmpty()) return;
        int dist = Math.max(8, Math.min(128, b.quantumRenderDistance()));
        double maxDistSq = (double) dist * dist;
        double sizeMult = b.quantumSizeMultiplier(b.quantumParticleSizePercent());

        for (int i = 0, n = particles.size(); i < n && frameCubes.size() < MAX_CUBES; i++) {
            Object p = particles.get(i);
            if (p == null || !b.qParticleTickValid(p)) continue;
            int life = b.qParticleLifetime(p);
            if (life <= 0) continue;
            double wx = b.qParticlePrevX(p) + (b.qParticleX(p) - b.qParticlePrevX(p)) * partialTicks;
            double wy = b.qParticlePrevY(p) + (b.qParticleY(p) - b.qParticlePrevY(p)) * partialTicks;
            double wz = b.qParticlePrevZ(p) + (b.qParticleZ(p) - b.qParticlePrevZ(p)) * partialTicks;
            double dx = wx - eyeX;
            double dy = wy - eyeY;
            double dz = wz - eyeZ;
            if (dx * dx + dy * dy + dz * dz > maxDistSq) continue;

            float ageF = b.qParticleAge(p) + partialTicks;
            double lifeFrac = ageF / (double) life;
            float baseA = (float) (Math.min(1.0f, (ageF + 1.0f) / 3.0f) * Math.max(0.0, 1.0 - lifeFrac));
            float bodyA = baseA * 0.72f;
            float glowA = baseA * 0.20f;
            if (bodyA <= 0.01f && glowA <= 0.01f) continue;

            float radius = (float) (b.qParticleRadius(p) * sizeMult);
            if (radius <= 0.001f) continue;
            frameCubes.add(new CubeEntry(wx, wy, wz, radius,
                    b.qParticleRed(p), b.qParticleGreen(p), b.qParticleBlue(p), bodyA, glowA));
        }
    }

    private void collectQuantumLights(Bridge b, World world, double eyeX, double eyeY, double eyeZ,
            int originX, int originZ) {
        Set<?> nodes = b.quantumNodes();
        if (nodes == null || nodes.isEmpty()) return;
        float userScale = BlockLightIntensityControls.get(BlockLightIntensityControls.Category.DECORATIVE);
        if (userScale <= 0f) return;

        var candidates = new ArrayList<QuantumLightCandidate>(Math.min(nodes.size(), 32));
        for (Object obj : nodes) {
            if (!(obj instanceof TileEntity tile) || tile.isInvalid() || tile.getWorldObj() != world) continue;
            double wx = tile.xCoord + 0.5;
            double wy = tile.yCoord + 0.5;
            double wz = tile.zCoord + 0.5;
            double dx = wx - eyeX;
            double dy = wy - eyeY;
            double dz = wz - eyeZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > 48.0 * 48.0) continue;
            candidates.add(new QuantumLightCandidate(tile.xCoord, tile.yCoord, tile.zCoord, distSq));
        }
        if (candidates.size() > MAX_QUANTUM_LIGHTS) {
            candidates.sort(Comparator.comparingDouble(QuantumLightCandidate::distSq));
        }
        int limit = Math.min(MAX_QUANTUM_LIGHTS, candidates.size());
        for (int i = 0; i < limit; i++) {
            var c = candidates.get(i);
            selectedQuantumLights.put(new QuantumLightKey(c.x(), c.y(), c.z()),
                    new QuantumLightPlacement(
                            (float) (c.x() + 0.5 - originX),
                            (float) (c.y() + 0.5),
                            (float) (c.z() + 0.5 - originZ),
                            0.38f, 0.88f, 1.0f,
                            0.22f, 145.0f * userScale));
        }
    }

    private int submitHexCaps(Bridge b, double timeSeconds, float opacity, int originX, int originZ) {
        var patchEntries = new ArrayList<TextureBatchEntry>();
        int totalQuads = 0;
        int cellCount = b.cellCount;

        for (var entry : variants.entrySet()) {
            List<NodeEntry> activeNodes = nodesByVariant.get(entry.getKey());
            if (activeNodes == null || activeNodes.isEmpty()) {
                entry.getValue().retireCachedCap();
            }
        }

        for (var mapEntry : nodesByVariant.entrySet()) {
            List<NodeEntry> nodes = mapEntry.getValue();
            if (nodes.isEmpty()) continue;
            NodeEntry sample = nodes.get(0);
            VariantAsset asset = ensureVariant(mapEntry.getKey(), sample.energy(), sample.voltageRgb(), sample.rings());
            if (asset == null) continue;

            if (Double.isNaN(asset.lastTime) || Math.abs(timeSeconds - asset.lastTime) >= TEXTURE_UPDATE_MIN_DT
                    || Math.abs(opacity - asset.lastOpacity) >= 0.01f) {
                b.writeFrame(timeSeconds, sample.energy(), sample.voltageRgb(), sample.rings() * 25,
                        baseArgbScratch, glowArgbScratch);
                asset.pulseAvg = GtswnWirelessVisualMath.packCombinedHexFrame(
                        baseArgbScratch, glowArgbScratch, opacity, asset.albedoScratch, asset.emissiveScratch);
                asset.lastTime = timeSeconds;
                asset.lastOpacity = opacity;
                patchEntries.add(singlePatchEntry(asset.albedoTex, asset.albedoFormat, asset.albedoScratch));
                patchEntries.add(singlePatchEntry(asset.emissiveTex, TextureFormat.RGBA8_UNORM, asset.emissiveScratch));
            }

            long layoutSig = computeNodesSignature(nodes, originX, originZ);
            if (asset.cachedCapMesh != null && asset.cachedCapSig == layoutSig
                    && asset.cachedCapCount == nodes.size()) {
                asset.cachedCapMesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, alphaEmissiveBlendPtr);
                totalQuads += asset.cachedCapQuads;
                continue;
            }
            asset.retireCachedCap();

            int quadCount = 0;
            for (int n = 0; n < nodes.size(); n++) {
                NodeEntry node = nodes.get(n);
                for (int c = 0; c < cellCount; c++) {
                    if (node.ringAlpha(b.cellRing[c]) > 0.001f) quadCount += 2;
                }
            }
            if (quadCount == 0) continue;

            int vertexCount = quadCount * 4;
            int[] rings = b.cellRing;
            float[][] texU = b.cellTexU;
            float[][] texV = b.cellTexV;
            var source = new MeshUploader.Source(vertexCount, false, MeshUploader.Topology.QUADS, out -> {
                for (int n = 0; n < nodes.size(); n++) {
                    NodeEntry node = nodes.get(n);
                    float bx = node.x() - originX;
                    float by = node.y();
                    float bz = node.z() - originZ;
                    int side = node.side();
                    float[] axes = GtswnWirelessVisualMath.faceAxes(side);
                    float nx = axes[0], ny = axes[1], nz = axes[2];
                    float[][] sideCaps = capCoords[side];

                    for (int c = 0; c < cellCount; c++) {
                        float ringA = node.ringAlpha(rings[c]);
                        if (ringA <= 0.001f) continue;
                        int abgr = GtswnWirelessVisualMath.packAbgr(1.0f, 1.0f, 1.0f, ringA);
                        float[] pts = sideCaps[c];
                        float[] uArr = texU[c];
                        float[] vArr = texV[c];
                        // Quad 1: corners 1, 2, 3, 4
                        for (int k = 1; k <= 4; k++) {
                            int p = k * 3;
                            GtswnWirelessVisualMath.writeVertex(out,
                                    bx + pts[p], by + pts[p + 1], bz + pts[p + 2],
                                    nx, ny, nz, uArr[k], vArr[k], abgr);
                        }
                        // Quad 2: corners 4, 5, 6, 7
                        for (int k = 4; k <= 7; k++) {
                            int p = k * 3;
                            GtswnWirelessVisualMath.writeVertex(out,
                                    bx + pts[p], by + pts[p + 1], bz + pts[p + 2],
                                    nx, ny, nz, uArr[k], vArr[k], abgr);
                        }
                    }
                }
                out.flip();
                return new MeshUploader.WrittenSurface(vertexCount, asset.material);
            });

            Mesh mesh = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
            if (mesh != null) {
                asset.cachedCapMesh = mesh;
                asset.cachedCapSig = layoutSig;
                asset.cachedCapCount = nodes.size();
                asset.cachedCapQuads = quadCount;
                mesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, alphaEmissiveBlendPtr);
                totalQuads += quadCount;
            }
        }

        if (!patchEntries.isEmpty()) {
            var patchInfo = new TexturePatchInfo();
            patchInfo.entries = patchEntries.toArray(new TextureBatchEntry[0]);
            api.updateTextureFromMemory(patchInfo);
        }
        return totalQuads;
    }

    private int submitReliefWalls(double timeSeconds, float opacity, int voltagePercent, int originX, int originZ) {
        long sig = computeNodesSignature(frameNodes, originX, originZ);
        sig = sig * 31L + voltagePercent;
        sig = sig * 31L + Math.round(opacity * 100f);
        if (cachedReliefMesh != null && cachedReliefSig == sig && !Double.isNaN(lastReliefTime)
                && Math.abs(timeSeconds - lastReliefTime) < RELIEF_UPDATE_MIN_DT) {
            cachedReliefMesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, alphaEmissiveBlendPtr);
            return cachedReliefQuads;
        }
        retireCachedRelief();

        int cellCount = bridge.cellCount;
        int[] rings = bridge.cellRing;
        int quadCount = 0;
        for (int n = 0; n < frameNodes.size(); n++) {
            NodeEntry node = frameNodes.get(n);
            for (int c = 0; c < cellCount; c++) {
                if (node.ringAlpha(rings[c]) > 0.001f) quadCount += 6;
            }
        }
        if (quadCount == 0) return 0;

        int vertexCount = quadCount * 4;
        var source = new MeshUploader.Source(vertexCount, false, MeshUploader.Topology.QUADS, out -> {
            for (int n = 0; n < frameNodes.size(); n++) {
                NodeEntry node = frameNodes.get(n);
                float bx = node.x() - originX;
                float by = node.y();
                float bz = node.z() - originZ;
                int side = node.side();
                float[] axes = GtswnWirelessVisualMath.faceAxes(side);
                float nx = axes[0], ny = axes[1], nz = axes[2];
                double[] lights = cellLightScratch[node.energy() ? 0 : 1];
                float[][][] sideWalls = wallCoords[side];

                for (int c = 0; c < cellCount; c++) {
                    int ring = rings[c];
                    float ringA = node.ringAlpha(ring);
                    if (ringA <= 0.001f) continue;

                    boolean isVolt = bridge.voltageCell(ring, node.voltageRgb(), voltagePercent);
                    float r, g, b;
                    if (isVolt) {
                        int rgb = bridge.cellRgb(ring, node.energy(), node.voltageRgb(), voltagePercent);
                        r = ((rgb >>> 16) & 0xFF) * (1.0f / 255.0f);
                        g = ((rgb >>> 8) & 0xFF) * (1.0f / 255.0f);
                        b = (rgb & 0xFF) * (1.0f / 255.0f);
                    } else if (node.energy()) {
                        r = 1.0f;
                        g = 0.70f;
                        b = 0.14f;
                    } else {
                        r = 0.87f;
                        g = 0.30f;
                        b = 1.0f;
                    }
                    float alpha = (float) (opacity * (0.25 + 0.60 * lights[c]) * ringA);
                    int abgr = GtswnWirelessVisualMath.packAbgr(r, g, b, alpha);
                    float[][] cellWalls = sideWalls[c];
                    for (int e = 0; e < 6; e++) {
                        float[] w = cellWalls[e];
                        GtswnWirelessVisualMath.writeQuad(out,
                                bx + w[0], by + w[1], bz + w[2],
                                bx + w[3], by + w[4], bz + w[5],
                                bx + w[6], by + w[7], bz + w[8],
                                bx + w[9], by + w[10], bz + w[11],
                                nx, ny, nz, abgr);
                    }
                }
            }
            out.flip();
            return new MeshUploader.WrittenSurface(vertexCount, reliefMaterial);
        });

        Mesh mesh = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
        if (mesh == null) return 0;
        cachedReliefMesh = mesh;
        cachedReliefSig = sig;
        cachedReliefQuads = quadCount;
        lastReliefTime = timeSeconds;
        mesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, alphaEmissiveBlendPtr);
        return quadCount;
    }

    private static long computeNodesSignature(List<NodeEntry> nodes, int originX, int originZ) {
        long h = 0x9E3779B97F4A7C15L;
        h = h * 31L + originX;
        h = h * 31L + originZ;
        h = h * 31L + nodes.size();
        for (int i = 0, n = nodes.size(); i < n; i++) {
            NodeEntry e = nodes.get(i);
            h = h * 31L + e.x();
            h = h * 31L + e.y();
            h = h * 31L + e.z();
            h = h * 31L + (e.side() << 1 | (e.energy() ? 1 : 0));
            h = h * 31L + e.voltageRgb();
            int qa = (Math.round(e.a0() * 255f) & 0xFF)
                    | ((Math.round(e.a1() * 255f) & 0xFF) << 8)
                    | ((Math.round(e.a2() * 255f) & 0xFF) << 16)
                    | ((Math.round(e.a3() * 255f) & 0xFF) << 24);
            h = h * 31L + qa;
        }
        return h;
    }

    private int submitGlowingCubes(int originX, int originZ) {
        int count = frameCubes.size();
        if (count == 0) return 0;
        int quadsPerBatch = count * 6;
        int verticesPerBatch = quadsPerBatch * 4;
        int totalQuads = 0;

        // 1) Crisp glowing inner cube bodies
        var coreSource = new MeshUploader.Source(verticesPerBatch, false, MeshUploader.Topology.QUADS, out -> {
            for (int i = 0; i < count; i++) {
                CubeEntry c = frameCubes.get(i);
                GtswnWirelessVisualMath.writeCubeQuads(out,
                        (float) (c.x() - originX), (float) c.y(), (float) (c.z() - originZ),
                        c.radius(), c.r(), c.g(), c.b(), c.bodyAlpha(),
                        GtswnWirelessVisualMath.DEFAULT_CUBE_SHADE);
            }
            out.flip();
            return new MeshUploader.WrittenSurface(verticesPerBatch, cubeCoreMaterial);
        });
        Mesh coreMesh = uploader.upload(scene.entities(), List.of(coreSource), MeshUploader.DepthWinding.REMIX, null).mesh();
        if (coreMesh != null) {
            activeMeshes.add(coreMesh);
            coreMesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, alphaEmissiveBlendPtr);
            totalQuads += quadsPerBatch;
        }

        // 2) Soft additive outer neon halo shells
        var haloSource = new MeshUploader.Source(verticesPerBatch, false, MeshUploader.Topology.QUADS, out -> {
            for (int i = 0; i < count; i++) {
                CubeEntry c = frameCubes.get(i);
                float ga = c.glowAlpha();
                GtswnWirelessVisualMath.writeCubeQuads(out,
                        (float) (c.x() - originX), (float) c.y(), (float) (c.z() - originZ),
                        c.radius() * GtswnWirelessVisualMath.PARTICLE_HALO_SCALE,
                        c.r() * ga, c.g() * ga, c.b() * ga, 1.0f,
                        GtswnWirelessVisualMath.DEFAULT_CUBE_SHADE);
            }
            out.flip();
            return new MeshUploader.WrittenSurface(verticesPerBatch, cubeHaloMaterial);
        });
        Mesh haloMesh = uploader.upload(scene.entities(), List.of(haloSource), MeshUploader.DepthWinding.REMIX, null).mesh();
        if (haloMesh != null) {
            activeMeshes.add(haloMesh);
            haloMesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, additiveHaloBlendPtr);
            totalQuads += quadsPerBatch;
        }
        return totalQuads;
    }

    private void updateNodeLights(int originX, int originZ, int voltagePercent) {
        if (frameNodes.isEmpty()) return;
        float userScale = BlockLightIntensityControls.get(BlockLightIntensityControls.Category.DECORATIVE);
        if (userScale <= 0f) return;

        if (frameNodes.size() > MAX_NODE_LIGHTS) frameNodes.sort(NEAREST_NODE);
        int limit = Math.min(MAX_NODE_LIGHTS, frameNodes.size());
        for (int i = 0; i < limit; i++) {
            NodeEntry node = frameNodes.get(i);
            float avgInstall = (node.a0() + node.a1() + node.a2() + node.a3()) * 0.25f;
            if (avgInstall <= 0.05f) continue;

            GtswnWirelessVisualMath.computeNodeLightColor(node.energy(), node.voltageRgb(), voltagePercent, lightRgbScratch);
            VariantAsset asset = variants.get(node.variantKey());
            float pulseBoost = asset != null ? (0.85f + 0.35f * asset.pulseAvg) : 1.0f;
            float radiance = GtswnWirelessVisualMath.NODE_LIGHT_BASE_RADIANCE * userScale * avgInstall * pulseBoost;

            float[] axes = GtswnWirelessVisualMath.faceAxes(node.side());
            float px = (node.x() + 0.5f + axes[0] * GtswnWirelessVisualMath.NODE_LIGHT_NORMAL_OFFSET) - originX;
            float py = node.y() + 0.5f + axes[1] * GtswnWirelessVisualMath.NODE_LIGHT_NORMAL_OFFSET;
            float pz = (node.z() + 0.5f + axes[2] * GtswnWirelessVisualMath.NODE_LIGHT_NORMAL_OFFSET) - originZ;

            // Quantize radiance slightly to keep RetainedLightRegistry updates smooth without thrashing.
            float qRad = Math.round(radiance * 2.0f) * 0.5f;
            selectedNodeLights.put(
                    new NodeLightKey(node.x(), node.y(), node.z(), node.side()),
                    new NodeLightPlacement(
                            px, py, pz,
                            axes[0], axes[1], axes[2],
                            axes[3], axes[4], axes[5],
                            axes[6], axes[7], axes[8],
                            lightRgbScratch[0] * qRad,
                            lightRgbScratch[1] * qRad,
                            lightRgbScratch[2] * qRad));
        }
    }

    private void reconcileLights() {
        if (!selectedNodeLights.isEmpty() || nodeLights.size() > 0) {
            nodeLights.reconcile(selectedNodeLights);
            nodeLights.drawAll();
        }
        if (!selectedQuantumLights.isEmpty() || quantumLights.size() > 0) {
            quantumLights.reconcile(selectedQuantumLights);
            quantumLights.drawAll();
        }
    }

    private void clearLights() {
        selectedNodeLights.clear();
        selectedQuantumLights.clear();
        if (nodeLights.size() > 0) {
            nodeLights.reconcile(selectedNodeLights);
            nodeLights.drawAll();
        }
        if (quantumLights.size() > 0) {
            quantumLights.reconcile(selectedQuantumLights);
            quantumLights.drawAll();
        }
    }

    private void ensureGeometry(Bridge b, double depth, double relief) {
        if (capCoords != null && Double.compare(cachedDepth, depth) == 0 && Double.compare(cachedRelief, relief) == 0) {
            return;
        }
        Object geom = b.newGeometry(depth, relief);
        int cellCount = b.cellCount;
        capCoords = new float[6][cellCount][24];
        wallCoords = new float[6][cellCount][6][12];
        cellDepths = new double[cellCount];
        if (cellLightScratch == null || cellLightScratch[0].length != cellCount) {
            cellLightScratch = new double[2][cellCount];
        }
        for (int c = 0; c < cellCount; c++) {
            double d1 = b.geometryDepth(geom, c);
            cellDepths[c] = d1;
            for (int side = 0; side < 6; side++) {
                double[] surf = b.geometrySurface(geom, side, c);
                float[] dstCap = capCoords[side][c];
                for (int i = 0; i < 24; i++) dstCap[i] = (float) surf[i];

                for (int e = 0; e < 6; e++) {
                    double u0 = b.cellWallU[c][e];
                    double v0 = b.cellWallV[c][e];
                    double u1 = b.cellWallU[c][e + 1];
                    double v1 = b.cellWallV[c][e + 1];
                    float[] w = wallCoords[side][c][e];
                    w[0] = (float) b.pointCoordinate(side, 0, u0, v0, 0.001);
                    w[1] = (float) b.pointCoordinate(side, 1, u0, v0, 0.001);
                    w[2] = (float) b.pointCoordinate(side, 2, u0, v0, 0.001);
                    w[3] = (float) b.pointCoordinate(side, 0, u1, v1, 0.001);
                    w[4] = (float) b.pointCoordinate(side, 1, u1, v1, 0.001);
                    w[5] = (float) b.pointCoordinate(side, 2, u1, v1, 0.001);
                    w[6] = (float) b.pointCoordinate(side, 0, u1, v1, d1);
                    w[7] = (float) b.pointCoordinate(side, 1, u1, v1, d1);
                    w[8] = (float) b.pointCoordinate(side, 2, u1, v1, d1);
                    w[9] = (float) b.pointCoordinate(side, 0, u0, v0, d1);
                    w[10] = (float) b.pointCoordinate(side, 1, u0, v0, d1);
                    w[11] = (float) b.pointCoordinate(side, 2, u0, v0, d1);
                }
            }
        }
        cachedDepth = depth;
        cachedRelief = relief;
        retireStaticNodeMeshes();
    }

    private void ensureSharedMaterials() {
        if (alphaEmissiveBlend == null) {
            alphaEmissiveBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(6);
            alphaEmissiveBlend.alphaTestEnabled = 1;
            alphaEmissiveBlend.alphaTestCompareOp = InstanceInfoBlendEXT.VK_COMPARE_OP_GREATER;
            alphaEmissiveBlendPtr = alphaEmissiveBlend.allocNative(0);
        }
        if (additiveHaloBlend == null) {
            additiveHaloBlend = InstanceInfoBlendEXT.textureTimesVertexColor();
            additiveHaloBlend.alphaBlendEnabled = 1;
            additiveHaloBlend.srcColorBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            additiveHaloBlend.dstColorBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            additiveHaloBlend.srcAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ZERO;
            additiveHaloBlend.dstAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            additiveHaloBlend.alphaTestEnabled = 0;
            additiveHaloBlend.alphaTestCompareOp = InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS;
            additiveHaloBlendPtr = additiveHaloBlend.allocNative(0);
        }
        if (whiteTexture == 0) {
            ByteBuffer px = MemoryUtil.memAlloc(4);
            try {
                px.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).flip();
                whiteTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                        .hash(NEXT_HASH.getAndIncrement())
                        .size(1, 1)
                        .format(TextureFormat.RGBA8_UNORM)
                        .purpose(TexturePurpose.COLOR)
                        .pixelData(px)
                        .build());
            } finally {
                MemoryUtil.memFree(px);
            }
        }
        if (reliefMaterial == null) {
            reliefMaterial = createAlphaEmissiveMaterial(whiteTexture, whiteTexture,
                    GtswnWirelessVisualMath.RELIEF_WALL_EMISSIVE_INTENSITY, 0);
        }
        if (cubeCoreMaterial == null) {
            cubeCoreMaterial = createAlphaEmissiveMaterial(whiteTexture, whiteTexture,
                    GtswnWirelessVisualMath.PARTICLE_CORE_EMISSIVE_INTENSITY, 0);
        }
        if (cubeHaloMaterial == null) {
            var opaque = MaterialInfoOpaqueEXT.builder()
                    .albedoConstant(1f, 1f, 1f)
                    .roughnessConstant(1f)
                    .metallicConstant(0f)
                    .blendEnabled(true)
                    .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_COLOR_EMISSIVE)
                    .useDrawCallAlphaState(true)
                    .alphaTestType(InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS)
                    .alphaReferenceValue(0)
                    .build();
            cubeHaloMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(whiteTexture)
                    .emissiveTexture(whiteTexture)
                    .emissiveIntensity(GtswnWirelessVisualMath.PARTICLE_HALO_EMISSIVE_INTENSITY)
                    .filterMode(0)
                    .opaqueExt(opaque)
                    .build());
        }
    }

    private VariantAsset ensureVariant(int key, boolean energy, int voltageRgb, int rings) {
        VariantAsset existing = variants.get(key);
        if (existing != null) return existing;
        if (variants.size() >= MAX_VARIANTS) return null;

        int albedoFormat = RemixClient.angelicaLoaded() ? TextureFormat.RGBA8_UNORM : TextureFormat.RGBA8_SRGB;
        ByteBuffer albedoScratch = MemoryUtil.memCalloc(GtswnWirelessVisualMath.HEX_TEX_PIXELS * 4);
        ByteBuffer emissiveScratch = MemoryUtil.memCalloc(GtswnWirelessVisualMath.HEX_TEX_PIXELS * 4);
        long albedoTex = 0;
        long emissiveTex = 0;
        try {
            albedoTex = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(GtswnWirelessVisualMath.HEX_TEX_SIZE, GtswnWirelessVisualMath.HEX_TEX_SIZE)
                    .format(albedoFormat)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(albedoScratch)
                    .build());
            emissiveTex = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(GtswnWirelessVisualMath.HEX_TEX_SIZE, GtswnWirelessVisualMath.HEX_TEX_SIZE)
                    .format(TextureFormat.RGBA8_UNORM)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(emissiveScratch)
                    .build());
            Material mat = createAlphaEmissiveMaterial(albedoTex, emissiveTex,
                    GtswnWirelessVisualMath.HEX_CAP_EMISSIVE_INTENSITY, 1);
            var asset = new VariantAsset(albedoTex, emissiveTex, albedoFormat, mat, albedoScratch, emissiveScratch);
            variants.put(key, asset);
            return asset;
        } catch (RuntimeException | LinkageError error) {
            if (albedoTex != 0) try { scene.textures().destroy(albedoTex); } catch (RuntimeException ignored) {}
            if (emissiveTex != 0) try { scene.textures().destroy(emissiveTex); } catch (RuntimeException ignored) {}
            MemoryUtil.memFree(albedoScratch);
            MemoryUtil.memFree(emissiveScratch);
            throw error;
        }
    }

    private Material createAlphaEmissiveMaterial(long albedoTex, long emissiveTex, float intensity, int filterMode) {
        var opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(1f, 1f, 1f)
                .roughnessConstant(0.25f)
                .metallicConstant(0f)
                .blendEnabled(true)
                .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA_EMISSIVE)
                .useDrawCallAlphaState(true)
                .alphaTestType(InstanceInfoBlendEXT.VK_COMPARE_OP_GREATER)
                .alphaReferenceValue(6)
                .build();
        return scene.entityMaterials().create(MaterialInfo.builder()
                .hash(NEXT_HASH.getAndIncrement())
                .albedoTexture(albedoTex)
                .emissiveTexture(emissiveTex)
                .emissiveIntensity(intensity)
                .filterMode(filterMode)
                .opaqueExt(opaque)
                .build());
    }

    private static TextureBatchEntry singlePatchEntry(long handle, int format, ByteBuffer data) {
        var patch = new TexturePatch();
        patch.dstX = 0;
        patch.dstY = 0;
        patch.width = GtswnWirelessVisualMath.HEX_TEX_SIZE;
        patch.height = GtswnWirelessVisualMath.HEX_TEX_SIZE;
        patch.rowPitch = GtswnWirelessVisualMath.HEX_TEX_SIZE * 4;
        patch.format = format;
        patch.pixelData = data;
        var entry = new TextureBatchEntry();
        entry.handle = handle;
        entry.patches = new TexturePatch[]{patch};
        return entry;
    }

    private void retireFrameMeshes() {
        for (int i = 0, n = activeMeshes.size(); i < n; i++) {
            activeMeshes.get(i).retire();
        }
        activeMeshes.clear();
    }

    private void retireCachedRelief() {
        if (cachedReliefMesh != null) {
            cachedReliefMesh.retire();
            cachedReliefMesh = null;
        }
        cachedReliefQuads = 0;
        lastReliefTime = Double.NaN;
    }

    private void retireStaticNodeMeshes() {
        retireCachedRelief();
        for (var asset : variants.values()) {
            asset.retireCachedCap();
        }
    }

    void clearWorld() {
        retireFrameMeshes();
        retireStaticNodeMeshes();
        clearLights();
        frameNodes.clear();
        for (var list : nodesByVariant.values()) list.clear();
        frameCubes.clear();
        lastNodeCount = 0;
        lastCubeCount = 0;
        lastLightCount = 0;
    }

    void releaseTextures() {
        retireFrameMeshes();
        retireStaticNodeMeshes();
        reliefMaterial = null;
        cubeCoreMaterial = null;
        cubeHaloMaterial = null;
        for (var asset : variants.values()) {
            asset.release(scene);
        }
        variants.clear();
        if (whiteTexture != 0) {
            long tex = whiteTexture;
            whiteTexture = 0;
            try { scene.textures().destroy(tex); } catch (RuntimeException ignored) {}
        }
    }

    @Override
    public void close() {
        SceneCleanup.runAll(this::clearWorld, this::releaseTextures, () -> {
            if (alphaEmissiveBlend != null) {
                alphaEmissiveBlend.freeNative();
                alphaEmissiveBlend = null;
                alphaEmissiveBlendPtr = 0;
            }
            if (additiveHaloBlend != null) {
                additiveHaloBlend.freeNative();
                additiveHaloBlend = null;
                additiveHaloBlendPtr = 0;
            }
        });
    }

    private void failPass(Throwable error) {
        if (!failed) {
            failed = true;
            RemixClient.LOG.warn("RTX Remix GTSWN wireless pass unavailable; falling back to host renderer.", error);
        }
        clearWorld();
    }

    private Bridge ensureBridge() {
        if (bridgeChecked) return bridge;
        bridgeChecked = true;
        bridge = Bridge.tryLoad();
        return bridge;
    }

    @Lwjgl3Aware
    private static final class VariantAsset {
        final long albedoTex;
        final long emissiveTex;
        final int albedoFormat;
        final Material material;
        final ByteBuffer albedoScratch;
        final ByteBuffer emissiveScratch;
        double lastTime = Double.NaN;
        float lastOpacity = -1f;
        float pulseAvg;
        Mesh cachedCapMesh;
        long cachedCapSig;
        int cachedCapCount;
        int cachedCapQuads;

        VariantAsset(long albedoTex, long emissiveTex, int albedoFormat, Material material,
                ByteBuffer albedoScratch, ByteBuffer emissiveScratch) {
            this.albedoTex = albedoTex;
            this.emissiveTex = emissiveTex;
            this.albedoFormat = albedoFormat;
            this.material = material;
            this.albedoScratch = albedoScratch;
            this.emissiveScratch = emissiveScratch;
        }

        void retireCachedCap() {
            if (cachedCapMesh != null) {
                cachedCapMesh.retire();
                cachedCapMesh = null;
            }
            cachedCapCount = 0;
            cachedCapQuads = 0;
        }

        void release(RendererScene scene) {
            retireCachedCap();
            if (albedoTex != 0) try { scene.textures().destroy(albedoTex); } catch (RuntimeException ignored) {}
            if (emissiveTex != 0) try { scene.textures().destroy(emissiveTex); } catch (RuntimeException ignored) {}
            MemoryUtil.memFree(albedoScratch);
            MemoryUtil.memFree(emissiveScratch);
        }
    }

    private record NodeEntry(int x, int y, int z, int side, boolean energy, int voltageRgb, int rings,
                             int variantKey, double distSq, float a0, float a1, float a2, float a3) {
        float ringAlpha(int ring) {
            return switch (ring) {
                case 0 -> a0;
                case 1 -> a1;
                case 2 -> a2;
                case 3 -> a3;
                default -> 0f;
            };
        }
    }

    private record CubeEntry(double x, double y, double z, float radius,
                             float r, float g, float b, float bodyAlpha, float glowAlpha) {}

    private record NodeLightKey(int x, int y, int z, int side) {}

    private record NodeLightPlacement(
            float px, float py, float pz,
            float nx, float ny, float nz,
            float ux, float uy, float uz,
            float vx, float vy, float vz,
            float radR, float radG, float radB) {
        LightInfo describe() {
            var rect = LightInfoRectEXT.builder()
                    .position(px, py, pz)
                    .xAxis(ux, uy, uz).xSize(GtswnWirelessVisualMath.NODE_LIGHT_SIZE)
                    .yAxis(vx, vy, vz).ySize(GtswnWirelessVisualMath.NODE_LIGHT_SIZE)
                    .direction(nx, ny, nz)
                    .volumetricRadianceScale(GtswnWirelessVisualMath.NODE_LIGHT_VOLUMETRIC_SCALE)
                    .build();
            return LightInfo.builder()
                    .radiance(radR, radG, radB)
                    .rectExt(rect)
                    .build();
        }
    }

    private record QuantumLightCandidate(int x, int y, int z, double distSq) {}

    private record QuantumLightKey(int x, int y, int z) {}

    private record QuantumLightPlacement(float x, float y, float z,
                                         float r, float g, float b, float radius, float radiance) {
        LightInfo describe() {
            var sphere = LightInfoSphereEXT.builder()
                    .position(x, y, z)
                    .radius(radius)
                    .volumetricRadianceScale(0.35f)
                    .build();
            return LightInfo.builder()
                    .radiance(r * radiance, g * radiance, b * radiance)
                    .sphereExt(sphere)
                    .build();
        }
    }

    /** Zero-compile-dependency reflection bridge for verified gtswn 2.2.x client classes. */
    private static final class Bridge {
        final boolean linkReady;
        final boolean quantumReady;

        // Config
        private final Field cfgTapMaterial;
        private final Field cfgVoltageEnabled;
        private final Field cfgVoltagePercent;
        private final Field cfgOpacity;
        private final Field cfgDepth;
        private final Field cfgRelief;
        private final Field cfgTapRenderDist;
        private final Field cfgTapParticleSize;
        private final Method cfgTapParticleDensity;
        private final Method cfgQuantumParticleDensity;
        private final Field cfgQuantumParticleSize;
        private final Field cfgQuantumRenderDist;

        // LinkNodeVisualHandler
        private final Object linkInstance;
        private final Field linkWorldField;
        private final Field linkVisibleField;
        private final Field linkParticlesField;
        private final Field linkInstallationsField;

        // LinkNodeVisualHandler$Source
        private final Field srcHostField;
        private final Field srcSideField;
        private final Field srcEnergyField;
        private final Field srcMachineRgbField;
        private final Field srcEmitterField;
        private final Field srcInstallKeyField;
        private final Method srcValidMethod;

        // LinkNodeVisualHandler$Particle
        private final Field pSourceField;
        private final Field pUField;
        private final Field pVField;
        private final Field pLifeField;
        private final Field pCellField;
        private final Field pAgeField;
        private final Field pTintPercentField;
        private final Field pRedField;
        private final Field pGreenField;
        private final Field pBlueField;
        private final Method pUpdateColorMethod;

        // LinkNodeVisuals & Geometry & InstallAnimation
        private final Method visUsesEffects;
        private final Method visVoltageRgb;
        private final Method visVoltageRings;
        private final Method visCellRgb;
        private final Method visVoltageCell;
        private final Method visFillBrightness;
        private final Method visWriteFrame;
        private final Method visNearestCell;
        private final Method visParticleDepth;
        private final Method visPointCoordinate;
        private final Method visParticleOpacity;
        private final Constructor<?> geomCtor;
        private final Method geomDepth;
        private final Method geomSurface;
        private final Method installElapsedMethod;
        private final Method installAlphaMethod;

        // Extracted constant cell layout
        final int cellCount;
        final int[] cellRing;
        final float[][] cellTexU;
        final float[][] cellTexV;
        final double[][] cellWallU;
        final double[][] cellWallV;

        // QuantumVoxelParticleHandler
        private final Object quantumInstance;
        private final Field qWorldField;
        private final Field qParticlesField;
        private final Field qNodesField;
        private final Method qSizeMultiplierMethod;
        private final Field qpPrevX, qpPrevY, qpPrevZ, qpX, qpY, qpZ, qpRadius;
        private final Field qpAge, qpLifetime, qpTickValid, qpRed, qpGreen, qpBlue;

        static Bridge tryLoad() {
            ClassLoader cl = GtswnWirelessPass.class.getClassLoader();
            try {
                Class<?> cfgCls = Class.forName("com.miaokatze.gtswn.config.Config", false, cl);
                Class<?> linkCls = Class.forName("com.miaokatze.gtswn.client.LinkNodeVisualHandler", false, cl);
                Class<?> srcCls = Class.forName("com.miaokatze.gtswn.client.LinkNodeVisualHandler$Source", false, cl);
                Class<?> pCls = Class.forName("com.miaokatze.gtswn.client.LinkNodeVisualHandler$Particle", false, cl);
                Class<?> visCls = Class.forName("com.miaokatze.gtswn.client.render.LinkNodeVisuals", false, cl);
                Class<?> cellCls = Class.forName("com.miaokatze.gtswn.client.render.LinkNodeVisuals$Cell", false, cl);
                Class<?> geomCls = Class.forName("com.miaokatze.gtswn.client.render.LinkNodeVisuals$Geometry", false, cl);
                Class<?> instCls = Class.forName("com.miaokatze.gtswn.client.render.LinkNodeInstallAnimation", false, cl);

                Class<?> qCls = null;
                Class<?> qpCls = null;
                try {
                    qCls = Class.forName("com.miaokatze.gtswn.client.QuantumVoxelParticleHandler", false, cl);
                    qpCls = Class.forName("com.miaokatze.gtswn.client.QuantumVoxelParticleHandler$Particle", false, cl);
                } catch (ClassNotFoundException ignored) {}

                return new Bridge(cfgCls, linkCls, srcCls, pCls, visCls, cellCls, geomCls, instCls, qCls, qpCls);
            } catch (ClassNotFoundException ignored) {
                return null;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                RemixClient.LOG.warn("RTX Remix could not bind GTSWN visual bridge.", error);
                return null;
            }
        }

        private Bridge(Class<?> cfgCls, Class<?> linkCls, Class<?> srcCls, Class<?> pCls,
                Class<?> visCls, Class<?> cellCls, Class<?> geomCls, Class<?> instCls,
                Class<?> qCls, Class<?> qpCls) throws ReflectiveOperationException {
            this.cfgTapMaterial = field(cfgCls, "tapMaterial");
            this.cfgVoltageEnabled = field(cfgCls, "tapVoltageColorsEnabled");
            this.cfgVoltagePercent = field(cfgCls, "tapVoltageColorPercent");
            this.cfgOpacity = field(cfgCls, "linkNodeOpacity");
            this.cfgDepth = field(cfgCls, "linkNodeDepth");
            this.cfgRelief = field(cfgCls, "linkNodeRelief");
            this.cfgTapRenderDist = field(cfgCls, "tapRenderDistance");
            this.cfgTapParticleSize = field(cfgCls, "tapParticleSizePercent");
            this.cfgTapParticleDensity = method(cfgCls, "tapParticleDensity");
            this.cfgQuantumParticleDensity = method(cfgCls, "quantumParticleDensity");
            this.cfgQuantumParticleSize = field(cfgCls, "quantumParticleSizePercent");
            this.cfgQuantumRenderDist = field(cfgCls, "quantumRenderDistance");

            this.linkInstance = field(linkCls, "INSTANCE").get(null);
            this.linkWorldField = field(linkCls, "world");
            this.linkVisibleField = field(linkCls, "visible");
            this.linkParticlesField = field(linkCls, "particles");
            this.linkInstallationsField = field(linkCls, "installations");

            this.srcHostField = field(srcCls, "host");
            this.srcSideField = field(srcCls, "side");
            this.srcEnergyField = field(srcCls, "energy");
            this.srcMachineRgbField = field(srcCls, "machineRgb");
            this.srcEmitterField = field(srcCls, "emitter");
            this.srcInstallKeyField = field(srcCls, "installationKey");
            this.srcValidMethod = method(srcCls, "valid");

            this.pSourceField = field(pCls, "source");
            this.pUField = field(pCls, "u");
            this.pVField = field(pCls, "v");
            this.pLifeField = field(pCls, "life");
            this.pCellField = field(pCls, "cell");
            this.pAgeField = field(pCls, "age");
            this.pTintPercentField = field(pCls, "tintPercent");
            this.pRedField = field(pCls, "red");
            this.pGreenField = field(pCls, "green");
            this.pBlueField = field(pCls, "blue");
            this.pUpdateColorMethod = method(pCls, "updateColor", int.class);

            this.visUsesEffects = method(visCls, "usesEffects", String.class);
            this.visVoltageRgb = method(visCls, "voltageRgb", String.class, boolean.class, int.class);
            this.visVoltageRings = method(visCls, "voltageRings", int.class);
            this.visCellRgb = method(visCls, "cellRgb", int.class, boolean.class, int.class, int.class);
            this.visVoltageCell = method(visCls, "voltageCell", int.class, int.class, int.class);
            this.visFillBrightness = method(visCls, "fillBrightness", double.class, double[][].class);
            this.visWriteFrame = method(visCls, "writeFrame",
                    double.class, boolean.class, int.class, int.class, int[].class, int[].class);
            this.visNearestCell = method(visCls, "nearestCell", double.class, double.class);
            this.visParticleDepth = method(visCls, "particleDepth",
                    cellCls, double.class, double.class, boolean.class, double.class);
            this.visPointCoordinate = method(visCls, "pointCoordinate",
                    int.class, int.class, double.class, double.class, double.class);
            this.visParticleOpacity = method(visCls, "particleOpacity",
                    double.class, double.class, boolean.class);
            this.geomCtor = geomCls.getDeclaredConstructor(double.class, double.class);
            this.geomCtor.setAccessible(true);
            this.geomDepth = method(geomCls, "depth", int.class);
            this.geomSurface = method(geomCls, "surface", int.class, int.class);
            this.installElapsedMethod = method(instCls, "elapsed", String.class, Object.class, long.class, float.class);
            this.installAlphaMethod = method(instCls, "alpha", int.class, double.class);

            List<?> cells = (List<?>) field(visCls, "CELLS").get(null);
            this.cellCount = cells.size();
            this.cellRing = new int[cellCount];
            this.cellTexU = new float[cellCount][8];
            this.cellTexV = new float[cellCount][8];
            this.cellWallU = new double[cellCount][7];
            this.cellWallV = new double[cellCount][7];
            Field fRing = field(cellCls, "ring");
            Method mTexU = method(cellCls, "textureU", int.class);
            Method mTexV = method(cellCls, "textureV", int.class);
            Method mWallU = method(cellCls, "wallU", int.class);
            Method mWallV = method(cellCls, "wallV", int.class);
            for (int i = 0; i < cellCount; i++) {
                Object cell = cells.get(i);
                cellRing[i] = fRing.getInt(cell);
                for (int k = 0; k < 8; k++) {
                    cellTexU[i][k] = ((Number) mTexU.invoke(cell, k)).floatValue();
                    cellTexV[i][k] = ((Number) mTexV.invoke(cell, k)).floatValue();
                }
                for (int k = 0; k < 7; k++) {
                    cellWallU[i][k] = ((Number) mWallU.invoke(cell, k)).doubleValue();
                    cellWallV[i][k] = ((Number) mWallV.invoke(cell, k)).doubleValue();
                }
            }
            this.linkReady = linkInstance != null && cellCount > 0;

            Object qInst = null;
            Field qw = null, qp = null, qn = null;
            Method qsm = null;
            Field px = null, py = null, pz = null, cx = null, cy = null, cz = null, cr = null;
            Field pa = null, pl = null, ptv = null, pr = null, pg = null, pb = null;
            boolean qOk = false;
            if (qCls != null && qpCls != null) {
                try {
                    qInst = field(qCls, "INSTANCE").get(null);
                    qw = field(qCls, "currentWorld");
                    qp = field(qCls, "particles");
                    qn = field(qCls, "nodes");
                    qsm = method(qCls, "particleSizeMultiplier", int.class);
                    px = field(qpCls, "previousX");
                    py = field(qpCls, "previousY");
                    pz = field(qpCls, "previousZ");
                    cx = field(qpCls, "x");
                    cy = field(qpCls, "y");
                    cz = field(qpCls, "z");
                    cr = field(qpCls, "radius");
                    pa = field(qpCls, "age");
                    pl = field(qpCls, "lifetime");
                    ptv = field(qpCls, "tickValid");
                    pr = field(qpCls, "red");
                    pg = field(qpCls, "green");
                    pb = field(qpCls, "blue");
                    qOk = qInst != null;
                } catch (ReflectiveOperationException ignored) {}
            }
            this.quantumReady = qOk;
            this.quantumInstance = qInst;
            this.qWorldField = qw;
            this.qParticlesField = qp;
            this.qNodesField = qn;
            this.qSizeMultiplierMethod = qsm;
            this.qpPrevX = px;
            this.qpPrevY = py;
            this.qpPrevZ = pz;
            this.qpX = cx;
            this.qpY = cy;
            this.qpZ = cz;
            this.qpRadius = cr;
            this.qpAge = pa;
            this.qpLifetime = pl;
            this.qpTickValid = ptv;
            this.qpRed = pr;
            this.qpGreen = pg;
            this.qpBlue = pb;
        }

        private static Field field(Class<?> cls, String name) throws NoSuchFieldException {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        }

        private static Method method(Class<?> cls, String name, Class<?>... params) throws NoSuchMethodException {
            Method m = cls.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        }

        String tapMaterial() { return (String) getStatic(cfgTapMaterial); }
        boolean tapVoltageColorsEnabled() { return getStaticBool(cfgVoltageEnabled); }
        int tapVoltageColorPercent() { return getStaticInt(cfgVoltagePercent); }
        float linkNodeOpacity() { return getStaticFloat(cfgOpacity); }
        double linkNodeDepth() { return getStaticDouble(cfgDepth); }
        double linkNodeRelief() { return getStaticDouble(cfgRelief); }
        int tapRenderDistance() { return getStaticInt(cfgTapRenderDist); }
        int tapParticleSizePercent() { return getStaticInt(cfgTapParticleSize); }
        double tapParticleDensity() { return ((Number) invoke(cfgTapParticleDensity, null)).doubleValue(); }
        double quantumParticleDensity() { return ((Number) invoke(cfgQuantumParticleDensity, null)).doubleValue(); }
        int quantumParticleSizePercent() { return getStaticInt(cfgQuantumParticleSize); }
        int quantumRenderDistance() { return getStaticInt(cfgQuantumRenderDist); }

        World linkWorld() { return (World) getObj(linkWorldField, linkInstance); }
        List<?> visibleSources() { return (List<?>) getObj(linkVisibleField, linkInstance); }
        List<?> linkParticles() { return (List<?>) getObj(linkParticlesField, linkInstance); }

        TileEntity sourceHost(Object src) { return (TileEntity) getObj(srcHostField, src); }
        int sourceSide(Object src) { return getInt(srcSideField, src); }
        boolean sourceEnergy(Object src) { return getBool(srcEnergyField, src); }
        int sourceMachineRgb(Object src) { return getInt(srcMachineRgbField, src); }
        boolean sourceValid(Object src) { return (Boolean) invoke(srcValidMethod, src); }

        double installElapsed(Object src, long worldTime, float partialTicks) {
            Object inst = getObj(linkInstallationsField, linkInstance);
            String key = (String) getObj(srcInstallKeyField, src);
            Object emitter = getObj(srcEmitterField, src);
            return ((Number) invoke(installElapsedMethod, inst, key, emitter, worldTime, partialTicks)).doubleValue();
        }

        double installAlpha(int ring, double elapsed) {
            return ((Number) invoke(installAlphaMethod, null, ring, elapsed)).doubleValue();
        }

        boolean usesEffects(String mat) { return (Boolean) invoke(visUsesEffects, null, mat); }
        int voltageRgb(String mat, boolean enabled, int rgb) {
            return ((Number) invoke(visVoltageRgb, null, mat, enabled, rgb)).intValue();
        }
        int voltageRings(int pct) { return ((Number) invoke(visVoltageRings, null, pct)).intValue(); }
        int cellRgb(int ring, boolean energy, int voltRgb, int pct) {
            return ((Number) invoke(visCellRgb, null, ring, energy, voltRgb, pct)).intValue();
        }
        boolean voltageCell(int ring, int voltRgb, int pct) {
            return (Boolean) invoke(visVoltageCell, null, ring, voltRgb, pct);
        }
        void fillBrightness(double timeSeconds, double[][] out) { invoke(visFillBrightness, null, timeSeconds, out); }
        void writeFrame(double timeSeconds, boolean energy, int voltRgb, int pct, int[] base, int[] glow) {
            invoke(visWriteFrame, null, timeSeconds, energy, voltRgb, pct, base, glow);
        }
        double particleDepth(Object cell, double depth, double relief, boolean energy, double progress) {
            return ((Number) invoke(visParticleDepth, null, cell, depth, relief, energy, progress)).doubleValue();
        }
        double pointCoordinate(int side, int axis, double u, double v, double d) {
            return ((Number) invoke(visPointCoordinate, null, side, axis, u, v, d)).doubleValue();
        }
        double particleOpacity(double ageF, double life, boolean glow) {
            return ((Number) invoke(visParticleOpacity, null, ageF, life, glow)).doubleValue();
        }

        Object newGeometry(double depth, double relief) {
            try { return geomCtor.newInstance(depth, relief); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
        double geometryDepth(Object geom, int idx) { return ((Number) invoke(geomDepth, geom, idx)).doubleValue(); }
        double[] geometrySurface(Object geom, int side, int idx) { return (double[]) invoke(geomSurface, geom, side, idx); }

        Object particleSource(Object p) { return getObj(pSourceField, p); }
        double particleU(Object p) { return getDouble(pUField, p); }
        double particleV(Object p) { return getDouble(pVField, p); }
        int particleLife(Object p) { return getInt(pLifeField, p); }
        int particleAge(Object p) { return getInt(pAgeField, p); }
        float particleRed(Object p) { return getFloat(pRedField, p); }
        float particleGreen(Object p) { return getFloat(pGreenField, p); }
        float particleBlue(Object p) { return getFloat(pBlueField, p); }

        Object ensureParticleCell(Object p, double u, double v) {
            Object cell = getObj(pCellField, p);
            if (cell == null) {
                cell = invoke(visNearestCell, null, u, v);
                try { pCellField.set(p, cell); } catch (IllegalAccessException ignored) {}
            }
            return cell;
        }

        void ensureParticleColor(Object p, int effectivePercent) {
            if (getInt(pTintPercentField, p) != effectivePercent) {
                invoke(pUpdateColorMethod, p, effectivePercent);
            }
        }

        World quantumWorld() { return (World) getObj(qWorldField, quantumInstance); }
        List<?> quantumParticles() { return (List<?>) getObj(qParticlesField, quantumInstance); }
        Set<?> quantumNodes() { return (Set<?>) getObj(qNodesField, quantumInstance); }
        double quantumSizeMultiplier(int pct) { return ((Number) invoke(qSizeMultiplierMethod, null, pct)).doubleValue(); }
        boolean qParticleTickValid(Object p) { return getBool(qpTickValid, p); }
        double qParticlePrevX(Object p) { return getDouble(qpPrevX, p); }
        double qParticlePrevY(Object p) { return getDouble(qpPrevY, p); }
        double qParticlePrevZ(Object p) { return getDouble(qpPrevZ, p); }
        double qParticleX(Object p) { return getDouble(qpX, p); }
        double qParticleY(Object p) { return getDouble(qpY, p); }
        double qParticleZ(Object p) { return getDouble(qpZ, p); }
        double qParticleRadius(Object p) { return getDouble(qpRadius, p); }
        int qParticleAge(Object p) { return getInt(qpAge, p); }
        int qParticleLifetime(Object p) { return getInt(qpLifetime, p); }
        float qParticleRed(Object p) { return getFloat(qpRed, p); }
        float qParticleGreen(Object p) { return getFloat(qpGreen, p); }
        float qParticleBlue(Object p) { return getFloat(qpBlue, p); }

        private static Object getStatic(Field f) {
            try { return f.get(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static boolean getStaticBool(Field f) {
            try { return f.getBoolean(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static int getStaticInt(Field f) {
            try { return f.getInt(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static float getStaticFloat(Field f) {
            try { return f.getFloat(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static double getStaticDouble(Field f) {
            try { return f.getDouble(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static Object getObj(Field f, Object target) {
            try { return f.get(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static boolean getBool(Field f, Object target) {
            try { return f.getBoolean(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static int getInt(Field f, Object target) {
            try { return f.getInt(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static float getFloat(Field f, Object target) {
            try { return f.getFloat(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static double getDouble(Field f, Object target) {
            try { return f.getDouble(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static Object invoke(Method m, Object target, Object... args) {
            try { return m.invoke(target, args); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
    }
}
