/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.LightInfo;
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
import com.nvidia.rtxremix.core.GtnhModEffectsMath;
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
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import org.joml.Vector3d;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Native RTX geometry and area-light pass for GTNH 2.9.3 + GTNL visual effects that bypass
 * {@code Tessellator} or benefit from dedicated analytic RTX lights:
 * <ul>
 *   <li>SGCraft Stargate rippling blue Event Horizon, engaged orange Chevrons, and twin blue hall area lights</li>
 *   <li>Draconic Evolution energy crystal/pylon beams and reactor stabilizer beams</li>
 *   <li>Botania flying {@code EntityManaBurst} glowing orbs with moving colored dynamic RTX sphere lights</li>
 *   <li>Thaumcraft 4 active Infusion Matrix Essentia streams</li>
 *   <li>OpenComputers &amp; IC2 Nuclear Control glowing monitor {@code LightInfoRectEXT} area lights</li>
 *   <li>GTNL KuangBiao Giant Nuclear Fusion Reactor counter-rotating plasma rings &amp; 14 radial beams</li>
 * </ul>
 *
 * <p>Uses zero compile-time mod dependencies via lazy reflection so absent or updated mods fail soft.</p>
 */
@Lwjgl3Aware
final class GtnhModEffectsPass implements AutoCloseable {
    private static final boolean ENABLED = !Boolean.getBoolean("rtxremix.gtnh.disableModEffectsPass");
    private static final long RESCAN_INTERVAL_TICKS = 20L;
    private static final int SG_TEX_SIZE = 64;
    private static final double SG_TEX_MIN_DT = 1.0 / 30.0;
    private static final double MAX_RANGE_SQ = 128.0 * 128.0;
    private static final int MAX_BEAMS = 192;
    private static final int MAX_BURSTS = 24;
    private static final int MAX_SCREEN_LIGHTS = 16;
    private static final int MAX_STARGATES = 8;
    private static final int MAX_KUANGBIAO = 4;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x9A00L);

    private final RemixAPI api;
    private final MeshUploader uploader;
    private final RendererScene scene;
    private final Transform transform = new Transform();

    private final RetainedLightRegistry<LightKey, LightInfo> rectLights;
    private final RetainedLightRegistry<LightKey, LightInfo> sphereLights;
    private final Map<LightKey, LightInfo> selectedRectLights = new HashMap<>();
    private final Map<LightKey, LightInfo> selectedSphereLights = new HashMap<>();

    // Incrementally tracked special TileEntities (rescanned only on world/size change or every 20 ticks).
    private World trackedWorld;
    private int trackedLoadedSize = -1;
    private long lastScanWorldTime = Long.MIN_VALUE;
    private final List<TileEntity> stargates = new ArrayList<>();
    private final List<TileEntity> deEnergyNodes = new ArrayList<>();
    private final List<TileEntity> deStabilizers = new ArrayList<>();
    private final List<TileEntity> infusionMatrices = new ArrayList<>();
    private final List<TileEntity> ocScreens = new ArrayList<>();
    private final List<TileEntity> ncPanels = new ArrayList<>();
    private final List<TileEntity> kuangBiaoTiles = new ArrayList<>();

    // Per-frame scratch geometry records
    private final List<StargateRender> frameStargates = new ArrayList<>();
    private final List<BeamSegment> frameBeams = new ArrayList<>();
    private final List<ManaBurstOrb> frameBursts = new ArrayList<>();
    private final List<KuangBiaoRender> frameKuangBiao = new ArrayList<>();
    private final List<Mesh> activeMeshes = new ArrayList<>();

    // Shared textures, materials & blends
    private long whiteTexture;
    private long sgRippleTexture;
    private ByteBuffer sgRippleScratch;
    private double lastSgTexTime = Double.NaN;
    private Material sgHorizonMaterial;
    private Material chevronMaterial;
    private Material additiveBeamMaterial;
    private InstanceInfoBlendEXT alphaEmissiveBlend;
    private InstanceInfoBlendEXT additiveBlend;
    private long alphaEmissiveBlendPtr;
    private long additiveBlendPtr;

    private int lastQuadCount;
    private int lastLightCount;

    GtnhModEffectsPass(RemixAPI api, MeshUploader uploader, RendererScene scene) {
        this.api = api;
        this.uploader = uploader;
        this.scene = scene;
        this.rectLights = scene.terrainLights().registry(info -> info);
        this.sphereLights = scene.terrainLights().registry(info -> info);
        transform.setIdentity();
    }

    int lastQuadCount() { return lastQuadCount; }
    int lastLightCount() { return lastLightCount; }

    int publish(Minecraft game, SceneCamera camera, float partialTicks) {
        retireMeshes();
        lastQuadCount = 0;
        lastLightCount = 0;
        if (!ENABLED || game == null || game.theWorld == null || camera == null) {
            clearLights();
            return 0;
        }
        World world = game.theWorld;
        long worldTime = world.getTotalWorldTime();
        double timeSec = (worldTime + (double) partialTicks) / 20.0;
        int originX = camera.originX();
        int originZ = camera.originZ();
        double eyeX = camera.eyeX(), eyeY = camera.eyeY(), eyeZ = camera.eyeZ();
        float lightScale = BlockLightIntensityControls.get(BlockLightIntensityControls.Category.DECORATIVE);

        refreshTrackedTiles(world, worldTime);
        frameStargates.clear();
        frameBeams.clear();
        frameBursts.clear();
        frameKuangBiao.clear();
        selectedRectLights.clear();
        selectedSphereLights.clear();

        collectStargates(world, eyeX, eyeY, eyeZ, originX, originZ, partialTicks, lightScale);
        collectDeEnergyBeams(world, eyeX, eyeY, eyeZ, originX, originZ);
        collectDeReactorBeams(world, eyeX, eyeY, eyeZ, originX, originZ);
        collectInfusionBeams(world, eyeX, eyeY, eyeZ, originX, originZ);
        collectBotaniaManaBursts(world, eyeX, eyeY, eyeZ, originX, originZ, partialTicks, lightScale);
        collectScreenLights(world, eyeX, eyeY, eyeZ, originX, originZ, lightScale);
        collectKuangBiao(world, eyeX, eyeY, eyeZ, originX, originZ, partialTicks, lightScale);

        int quads = 0;
        if (!frameStargates.isEmpty() || !frameBeams.isEmpty() || !frameBursts.isEmpty() || !frameKuangBiao.isEmpty()) {
            ensureResources();
            transform.setIdentity();
            quads += submitStargates(timeSec);
            quads += submitAdditiveBeamsAndRings(timeSec);
        }

        reconcileLights();
        lastQuadCount = quads;
        lastLightCount = selectedRectLights.size() + selectedSphereLights.size();
        return quads;
    }

    private void refreshTrackedTiles(World world, long worldTime) {
        List<?> loaded = world.loadedTileEntityList;
        if (loaded == null) return;
        int size = loaded.size();
        if (trackedWorld == world && trackedLoadedSize == size
                && lastScanWorldTime != Long.MIN_VALUE
                && Math.abs(worldTime - lastScanWorldTime) < RESCAN_INTERVAL_TICKS) {
            return;
        }
        trackedWorld = world;
        trackedLoadedSize = size;
        lastScanWorldTime = worldTime;
        stargates.clear();
        deEnergyNodes.clear();
        deStabilizers.clear();
        infusionMatrices.clear();
        ocScreens.clear();
        ncPanels.clear();
        kuangBiaoTiles.clear();

        for (int i = 0; i < size; i++) {
            Object obj = loaded.get(i);
            if (!(obj instanceof TileEntity tile) || tile.isInvalid() || tile.getWorldObj() != world) continue;
            String cls = tile.getClass().getName();
            if ("gcewing.sg.tileentities.SGBaseTE".equals(cls)) {
                stargates.add(tile);
            } else if ("com.brandon3055.draconicevolution.common.tileentities.energynet.TileEnergyRelay".equals(cls)
                    || "com.brandon3055.draconicevolution.common.tileentities.energynet.TileEnergyTransceiver".equals(cls)
                    || "com.brandon3055.draconicevolution.common.tileentities.energynet.TileWirelessEnergyTransceiver".equals(cls)) {
                deEnergyNodes.add(tile);
            } else if ("com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.reactor.TileReactorStabilizer".equals(cls)) {
                deStabilizers.add(tile);
            } else if ("thaumcraft.common.tiles.TileInfusionMatrix".equals(cls)) {
                infusionMatrices.add(tile);
            } else if ("li.cil.oc.common.tileentity.Screen".equals(cls)) {
                ocScreens.add(tile);
            } else if ("shedar.mods.ic2.nuclearcontrol.tileentities.TileEntityInfoPanel".equals(cls)
                    || "shedar.mods.ic2.nuclearcontrol.tileentities.TileEntityAdvancedInfoPanel".equals(cls)) {
                ncPanels.add(tile);
            } else if (cls.endsWith(".BaseMetaTileEntity")) {
                if (GtAccess.isKuangBiao(tile)) kuangBiaoTiles.add(tile);
            }
        }
    }

    private void collectStargates(World world, double eyeX, double eyeY, double eyeZ,
            int originX, int originZ, float partialTicks, float lightScale) {
        if (stargates.isEmpty()) return;
        for (int i = 0, n = stargates.size(); i < n && frameStargates.size() < MAX_STARGATES; i++) {
            TileEntity tile = stargates.get(i);
            if (tile.isInvalid() || tile.getWorldObj() != world) continue;
            if (distSq(tile.xCoord + 0.5, tile.yCoord + 2.5, tile.zCoord + 0.5, eyeX, eyeY, eyeZ) > MAX_RANGE_SQ) {
                continue;
            }
            SgAccess.Snapshot snap = SgAccess.read(tile, partialTicks);
            if (snap == null || !snap.merged) continue;
            if (!snap.connected && snap.engagedChevronMask == 0) continue;

            double cx = snap.centerX - originX;
            double cy = snap.centerY;
            double cz = snap.centerZ - originZ;
            frameStargates.add(new StargateRender(cx, cy, cz, snap.rot, snap.ehGrid,
                    snap.connected, snap.maxRadius, snap.numChevrons, snap.chevronAngleStep, snap.engagedChevronMask));

            if (lightScale > 0f) {
                if (snap.connected) {
                    float boost = snap.transientState ? 1.55f : 1.0f;
                    selectedRectLights.put(new LightKey(1, tile.xCoord, tile.yCoord, tile.zCoord, 0),
                            GtnhModEffectsMath.buildStargateAreaLight((float) cx, (float) cy, (float) cz,
                                    snap.rot, true, lightScale * boost));
                    selectedRectLights.put(new LightKey(1, tile.xCoord, tile.yCoord, tile.zCoord, 1),
                            GtnhModEffectsMath.buildStargateAreaLight((float) cx, (float) cy, (float) cz,
                                    snap.rot, false, lightScale * boost));
                } else if (snap.engagedChevronMask != 0) {
                    int litCount = Integer.bitCount(snap.engagedChevronMask);
                    selectedSphereLights.put(new LightKey(2, tile.xCoord, tile.yCoord, tile.zCoord, 0),
                            GtnhModEffectsMath.buildSphereLight((float) cx, (float) cy, (float) cz,
                                    1.0f, 0.52f, 0.14f, 1.0f, (12f + litCount * 3.5f) * lightScale, 0.30f));
                }
            }
        }
    }

    private void collectDeEnergyBeams(World world, double eyeX, double eyeY, double eyeZ, int originX, int originZ) {
        if (deEnergyNodes.isEmpty()) return;
        for (int i = 0, n = deEnergyNodes.size(); i < n && frameBeams.size() < MAX_BEAMS; i++) {
            TileEntity tile = deEnergyNodes.get(i);
            if (tile.isInvalid() || tile.getWorldObj() != world) continue;
            if (distSq(tile.xCoord + 0.5, tile.yCoord + 0.5, tile.zCoord + 0.5, eyeX, eyeY, eyeZ) > MAX_RANGE_SQ) {
                continue;
            }
            DeAccess.collectEnergyBeams(tile, world, originX, originZ, frameBeams, MAX_BEAMS);
        }
    }

    private void collectDeReactorBeams(World world, double eyeX, double eyeY, double eyeZ, int originX, int originZ) {
        if (deStabilizers.isEmpty()) return;
        for (int i = 0, n = deStabilizers.size(); i < n && frameBeams.size() < MAX_BEAMS; i++) {
            TileEntity tile = deStabilizers.get(i);
            if (tile.isInvalid() || tile.getWorldObj() != world) continue;
            if (distSq(tile.xCoord + 0.5, tile.yCoord + 0.5, tile.zCoord + 0.5, eyeX, eyeY, eyeZ) > MAX_RANGE_SQ) {
                continue;
            }
            DeAccess.collectStabilizerBeam(tile, originX, originZ, frameBeams);
        }
    }

    private void collectInfusionBeams(World world, double eyeX, double eyeY, double eyeZ, int originX, int originZ) {
        if (infusionMatrices.isEmpty()) return;
        for (int i = 0, n = infusionMatrices.size(); i < n && frameBeams.size() < MAX_BEAMS; i++) {
            TileEntity tile = infusionMatrices.get(i);
            if (tile.isInvalid() || tile.getWorldObj() != world) continue;
            if (distSq(tile.xCoord + 0.5, tile.yCoord + 0.5, tile.zCoord + 0.5, eyeX, eyeY, eyeZ) > MAX_RANGE_SQ) {
                continue;
            }
            TcAccess.collectInfusionBeams(tile, originX, originZ, frameBeams, MAX_BEAMS);
        }
    }

    private void collectBotaniaManaBursts(World world, double eyeX, double eyeY, double eyeZ,
            int originX, int originZ, float partialTicks, float lightScale) {
        List<?> entities = world.loadedEntityList;
        if (entities == null || entities.isEmpty()) return;
        for (int i = 0, n = entities.size(); i < n && frameBursts.size() < MAX_BURSTS; i++) {
            Object obj = entities.get(i);
            if (!(obj instanceof Entity e) || e.isDead) continue;
            if (!"vazkii.botania.common.entity.EntityManaBurst".equals(e.getClass().getName())) continue;
            double wx = e.lastTickPosX + (e.posX - e.lastTickPosX) * partialTicks;
            double wy = e.lastTickPosY + (e.posY - e.lastTickPosY) * partialTicks;
            double wz = e.lastTickPosZ + (e.posZ - e.lastTickPosZ) * partialTicks;
            if (distSq(wx, wy, wz, eyeX, eyeY, eyeZ) > 64.0 * 64.0) continue;
            int rgb = BotaniaAccess.readBurstColor(e);
            float r = ((rgb >>> 16) & 0xFF) / 255.0f;
            float g = ((rgb >>> 8) & 0xFF) / 255.0f;
            float b = (rgb & 0xFF) / 255.0f;
            float sx = (float) (wx - originX);
            float sy = (float) wy;
            float sz = (float) (wz - originZ);
            frameBursts.add(new ManaBurstOrb(sx, sy, sz, r, g, b));
            if (lightScale > 0f) {
                selectedSphereLights.put(new LightKey(3, e.getEntityId(), 0, 0, 0),
                        GtnhModEffectsMath.buildSphereLight(sx, sy, sz, r, g, b, 0.14f, 165f * lightScale, 0.45f));
            }
        }
    }

    private void collectScreenLights(World world, double eyeX, double eyeY, double eyeZ,
            int originX, int originZ, float lightScale) {
        if (lightScale <= 0f) return;
        int added = 0;
        for (int i = 0, n = ocScreens.size(); i < n && added < MAX_SCREEN_LIGHTS; i++) {
            TileEntity tile = ocScreens.get(i);
            if (tile.isInvalid() || tile.getWorldObj() != world) continue;
            if (distSq(tile.xCoord + 0.5, tile.yCoord + 0.5, tile.zCoord + 0.5, eyeX, eyeY, eyeZ) > 48.0 * 48.0) {
                continue;
            }
            LightInfo light = ScreenAccess.readOcScreenLight(tile, originX, originZ, lightScale);
            if (light != null) {
                selectedRectLights.put(new LightKey(4, tile.xCoord, tile.yCoord, tile.zCoord, 0), light);
                added++;
            }
        }
        for (int i = 0, n = ncPanels.size(); i < n && added < MAX_SCREEN_LIGHTS; i++) {
            TileEntity tile = ncPanels.get(i);
            if (tile.isInvalid() || tile.getWorldObj() != world) continue;
            if (distSq(tile.xCoord + 0.5, tile.yCoord + 0.5, tile.zCoord + 0.5, eyeX, eyeY, eyeZ) > 48.0 * 48.0) {
                continue;
            }
            LightInfo light = ScreenAccess.readNcPanelLight(tile, originX, originZ, lightScale);
            if (light != null) {
                selectedRectLights.put(new LightKey(5, tile.xCoord, tile.yCoord, tile.zCoord, 0), light);
                added++;
            }
        }
    }

    private void collectKuangBiao(World world, double eyeX, double eyeY, double eyeZ,
            int originX, int originZ, float partialTicks, float lightScale) {
        if (kuangBiaoTiles.isEmpty()) return;
        for (int i = 0, n = kuangBiaoTiles.size(); i < n && frameKuangBiao.size() < MAX_KUANGBIAO; i++) {
            TileEntity tile = kuangBiaoTiles.get(i);
            if (tile.isInvalid() || tile.getWorldObj() != world) continue;
            GtAccess.KuangBiaoSnap snap = GtAccess.readKuangBiao(tile, partialTicks);
            if (snap == null || !snap.active) continue;
            if (distSq(snap.centerX, snap.centerY, snap.centerZ, eyeX, eyeY, eyeZ) > 224.0 * 224.0) continue;
            float cx = (float) (snap.centerX - originX);
            float cy = (float) snap.centerY;
            float cz = (float) (snap.centerZ - originZ);
            frameKuangBiao.add(new KuangBiaoRender(cx, cy, cz, snap.rotationDeg));
            if (lightScale > 0f) {
                selectedSphereLights.put(new LightKey(6, tile.xCoord, tile.yCoord, tile.zCoord, 0),
                        GtnhModEffectsMath.buildSphereLight(cx, cy, cz, 0.36f, 0.78f, 1.0f,
                                2.2f, 22f * lightScale, 0.50f));
            }
        }
    }

    private int submitStargates(double timeSec) {
        if (frameStargates.isEmpty()) return 0;
        int totalQuads = 0;

        // Update animated 64x64 blue water-ripple texture at 30 Hz.
        if (Double.isNaN(lastSgTexTime) || Math.abs(timeSec - lastSgTexTime) >= SG_TEX_MIN_DT) {
            GtnhModEffectsMath.fillStargateRippleTexture(sgRippleScratch, SG_TEX_SIZE, timeSec);
            var patch = new TexturePatch();
            patch.dstX = 0; patch.dstY = 0;
            patch.width = SG_TEX_SIZE; patch.height = SG_TEX_SIZE;
            patch.rowPitch = SG_TEX_SIZE * 4;
            patch.format = TextureFormat.RGBA8_SRGB;
            patch.pixelData = sgRippleScratch;
            var entry = new TextureBatchEntry();
            entry.handle = sgRippleTexture;
            entry.patches = new TexturePatch[]{patch};
            var info = new TexturePatchInfo();
            info.entries = new TextureBatchEntry[]{entry};
            api.updateTextureFromMemory(info);
            lastSgTexTime = timeSec;
        }

        int ehCount = 0;
        int chevronQuads = 0;
        for (int i = 0; i < frameStargates.size(); i++) {
            var sg = frameStargates.get(i);
            if (sg.connected()) ehCount++;
            chevronQuads += Integer.bitCount(sg.engagedMask()) * 2;
        }

        if (ehCount > 0) {
            int ehQuads = ehCount * (GtnhModEffectsMath.SG_RADIAL_BANDS * GtnhModEffectsMath.SG_POLAR_SEGMENTS);
            int verts = ehQuads * 4;
            int ehColor = GtnhModEffectsMath.packAbgr(0.88f, 0.96f, 1.0f, 0.92f);
            var source = new MeshUploader.Source(verts, false, MeshUploader.Topology.QUADS, out -> {
                for (int i = 0; i < frameStargates.size(); i++) {
                    var sg = frameStargates.get(i);
                    if (!sg.connected()) continue;
                    GtnhModEffectsMath.writeStargateEventHorizonQuads(out, sg.ehGrid(),
                            sg.cx(), sg.cy(), sg.cz(), sg.rot(), sg.maxRadius(), timeSec, ehColor);
                }
                out.flip();
                return new MeshUploader.WrittenSurface(verts, sgHorizonMaterial);
            });
            Mesh mesh = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
            if (mesh != null) {
                activeMeshes.add(mesh);
                mesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, alphaEmissiveBlendPtr);
                totalQuads += ehQuads;
            }
        }

        if (chevronQuads > 0) {
            int verts = chevronQuads * 4;
            int chevColor = GtnhModEffectsMath.packAbgr(1.0f, 0.56f, 0.10f, 0.98f);
            var source = new MeshUploader.Source(verts, false, MeshUploader.Topology.QUADS, out -> {
                for (int i = 0; i < frameStargates.size(); i++) {
                    var sg = frameStargates.get(i);
                    int mask = sg.engagedMask();
                    for (int c = 0; c < sg.numChevrons(); c++) {
                        if ((mask & (1 << c)) == 0) continue;
                        float angle = c * sg.chevronAngleStep();
                        GtnhModEffectsMath.writeStargateChevronQuads(out, angle,
                                sg.cx(), sg.cy(), sg.cz(), sg.rot(), chevColor);
                    }
                }
                out.flip();
                return new MeshUploader.WrittenSurface(verts, chevronMaterial);
            });
            Mesh mesh = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
            if (mesh != null) {
                activeMeshes.add(mesh);
                mesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, alphaEmissiveBlendPtr);
                totalQuads += chevronQuads;
            }
        }
        return totalQuads;
    }

    private int submitAdditiveBeamsAndRings(double timeSec) {
        int beamQuads = frameBeams.size() * 2;
        int burstQuads = frameBursts.size() * 12; // inner core + outer halo (6 + 6 quads)
        int kbQuads = frameKuangBiao.size() * (2 * 24 * 8 + 14 * 2); // 2 torus rings (24x8) + 14 radial beams
        int totalQuads = beamQuads + burstQuads + kbQuads;
        if (totalQuads == 0) return 0;

        int verts = totalQuads * 4;
        var source = new MeshUploader.Source(verts, false, MeshUploader.Topology.QUADS, out -> {
            int writtenQuads = 0;
            for (int i = 0; i < frameBeams.size(); i++) {
                BeamSegment b = frameBeams.get(i);
                writtenQuads += GtnhModEffectsMath.writeCrossedBeamQuads(out,
                        b.x0(), b.y0(), b.z0(), b.x1(), b.y1(), b.z1(), b.halfWidth(), b.abgr());
            }
            for (int i = 0; i < frameBursts.size(); i++) {
                ManaBurstOrb orb = frameBursts.get(i);
                int coreAbgr = GtnhModEffectsMath.packAbgr(orb.r(), orb.g(), orb.b(), 0.95f);
                int haloAbgr = GtnhModEffectsMath.packAbgr(orb.r() * 0.45f, orb.g() * 0.45f, orb.b() * 0.45f, 1.0f);
                writtenQuads += GtnhModEffectsMath.writeGlowingCubeQuads(out, orb.x(), orb.y(), orb.z(), 0.08f, coreAbgr);
                writtenQuads += GtnhModEffectsMath.writeGlowingCubeQuads(out, orb.x(), orb.y(), orb.z(), 0.16f, haloAbgr);
            }
            for (int i = 0; i < frameKuangBiao.size(); i++) {
                KuangBiaoRender kb = frameKuangBiao.get(i);
                float rotRad = (float) Math.toRadians(kb.rotationDeg());
                int ring1Col = GtnhModEffectsMath.packAbgr(0.32f, 0.76f, 1.0f, 0.72f);
                int ring2Col = GtnhModEffectsMath.packAbgr(0.68f, 0.36f, 1.0f, 0.68f);
                writtenQuads += GtnhModEffectsMath.writeTorusQuads(out, kb.cx(), kb.cy(), kb.cz(),
                        GtnhModEffectsMath.KUANGBIAO_RING_RADIUS, 0.85f, rotRad, 0.08f, 24, 8, ring1Col);
                writtenQuads += GtnhModEffectsMath.writeTorusQuads(out, kb.cx(), kb.cy(), kb.cz(),
                        GtnhModEffectsMath.KUANGBIAO_RING_RADIUS, 0.65f, -rotRad, -0.10f, 24, 8, ring2Col);
                // 8 outer radial plasma beams (length 9.5) + 6 inner beams (length 6.5)
                int beamCol1 = GtnhModEffectsMath.packAbgr(0.42f, 0.86f, 1.0f, 0.65f);
                for (int k = 0; k < 8; k++) {
                    double a = rotRad + (2.0 * Math.PI * k) / 8.0;
                    float ex = kb.cx() + (float) (Math.cos(a) * 9.5);
                    float ez = kb.cz() + (float) (Math.sin(a) * 9.5);
                    writtenQuads += GtnhModEffectsMath.writeCrossedBeamQuads(out,
                            kb.cx(), kb.cy(), kb.cz(), ex, kb.cy(), ez, 0.18f, beamCol1);
                }
                int beamCol2 = GtnhModEffectsMath.packAbgr(0.76f, 0.42f, 1.0f, 0.60f);
                for (int k = 0; k < 6; k++) {
                    double a = -rotRad + (2.0 * Math.PI * k) / 6.0;
                    float ex = kb.cx() + (float) (Math.cos(a) * 6.5);
                    float ez = kb.cz() + (float) (Math.sin(a) * 6.5);
                    writtenQuads += GtnhModEffectsMath.writeCrossedBeamQuads(out,
                            kb.cx(), kb.cy(), kb.cz(), ex, kb.cy(), ez, 0.12f, beamCol2);
                }
            }
            out.flip();
            return new MeshUploader.WrittenSurface(writtenQuads * 4, additiveBeamMaterial);
        });
        Mesh mesh = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
        if (mesh == null) return 0;
        activeMeshes.add(mesh);
        mesh.drawDoubleSided(transform, InstanceCategoryBit.PARTICLE, additiveBlendPtr);
        return totalQuads;
    }

    private void ensureResources() {
        if (alphaEmissiveBlend == null) {
            alphaEmissiveBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(6);
            alphaEmissiveBlend.alphaTestEnabled = 0;
            alphaEmissiveBlend.alphaTestCompareOp = InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS;
            alphaEmissiveBlendPtr = alphaEmissiveBlend.allocNative(0);
        }
        if (additiveBlend == null) {
            additiveBlend = InstanceInfoBlendEXT.textureTimesVertexColor();
            additiveBlend.alphaBlendEnabled = 1;
            additiveBlend.srcColorBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            additiveBlend.dstColorBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            additiveBlend.srcAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ZERO;
            additiveBlend.dstAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            additiveBlend.alphaTestEnabled = 0;
            additiveBlend.alphaTestCompareOp = InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS;
            additiveBlendPtr = additiveBlend.allocNative(0);
        }
        if (whiteTexture == 0L) {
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
        if (sgRippleTexture == 0L) {
            sgRippleScratch = MemoryUtil.memCalloc(SG_TEX_SIZE * SG_TEX_SIZE * 4);
            GtnhModEffectsMath.fillStargateRippleTexture(sgRippleScratch, SG_TEX_SIZE, 0.0);
            sgRippleTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(SG_TEX_SIZE, SG_TEX_SIZE)
                    .format(TextureFormat.RGBA8_SRGB)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(sgRippleScratch)
                    .build());
        }
        if (sgHorizonMaterial == null) {
            var opaque = MaterialInfoOpaqueEXT.builder()
                    .albedoConstant(1f, 1f, 1f)
                    .roughnessConstant(0.12f)
                    .metallicConstant(0.0f)
                    .blendEnabled(true)
                    .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA_EMISSIVE)
                    .useDrawCallAlphaState(true)
                    .alphaTestType(InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS)
                    .alphaReferenceValue(0)
                    .build();
            sgHorizonMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(sgRippleTexture)
                    .emissiveTexture(sgRippleTexture)
                    .emissiveIntensity(GtnhModEffectsMath.SG_EVENT_HORIZON_EMISSIVE)
                    .filterMode(1)
                    .opaqueExt(opaque)
                    .build());
        }
        if (chevronMaterial == null) {
            var opaque = MaterialInfoOpaqueEXT.builder()
                    .albedoConstant(1f, 1f, 1f)
                    .roughnessConstant(0.25f)
                    .metallicConstant(0.0f)
                    .blendEnabled(true)
                    .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA_EMISSIVE)
                    .useDrawCallAlphaState(true)
                    .alphaTestType(InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS)
                    .alphaReferenceValue(0)
                    .build();
            chevronMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(whiteTexture)
                    .emissiveTexture(whiteTexture)
                    .emissiveIntensity(GtnhModEffectsMath.SG_CHEVRON_EMISSIVE)
                    .filterMode(0)
                    .opaqueExt(opaque)
                    .build());
        }
        if (additiveBeamMaterial == null) {
            var opaque = MaterialInfoOpaqueEXT.builder()
                    .albedoConstant(1f, 1f, 1f)
                    .roughnessConstant(1.0f)
                    .metallicConstant(0.0f)
                    .blendEnabled(true)
                    .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_COLOR_EMISSIVE)
                    .useDrawCallAlphaState(true)
                    .alphaTestType(InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS)
                    .alphaReferenceValue(0)
                    .build();
            additiveBeamMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(whiteTexture)
                    .emissiveTexture(whiteTexture)
                    .emissiveIntensity(GtnhModEffectsMath.BEAM_EMISSIVE_INTENSITY)
                    .filterMode(0)
                    .opaqueExt(opaque)
                    .build());
        }
    }

    private void reconcileLights() {
        if (!selectedRectLights.isEmpty() || rectLights.size() > 0) {
            rectLights.reconcile(selectedRectLights);
            rectLights.drawAll();
        }
        if (!selectedSphereLights.isEmpty() || sphereLights.size() > 0) {
            sphereLights.reconcile(selectedSphereLights);
            sphereLights.drawAll();
        }
    }

    private void clearLights() {
        selectedRectLights.clear();
        selectedSphereLights.clear();
        if (rectLights.size() > 0) {
            rectLights.reconcile(selectedRectLights);
            rectLights.drawAll();
        }
        if (sphereLights.size() > 0) {
            sphereLights.reconcile(selectedSphereLights);
            sphereLights.drawAll();
        }
    }

    private void retireMeshes() {
        for (int i = 0, n = activeMeshes.size(); i < n; i++) {
            activeMeshes.get(i).retire();
        }
        activeMeshes.clear();
    }

    void clearWorld() {
        retireMeshes();
        clearLights();
        trackedWorld = null;
        trackedLoadedSize = -1;
        lastScanWorldTime = Long.MIN_VALUE;
        stargates.clear();
        deEnergyNodes.clear();
        deStabilizers.clear();
        infusionMatrices.clear();
        ocScreens.clear();
        ncPanels.clear();
        kuangBiaoTiles.clear();
        lastQuadCount = 0;
        lastLightCount = 0;
    }

    void releaseTextures() {
        retireMeshes();
        sgHorizonMaterial = null;
        chevronMaterial = null;
        additiveBeamMaterial = null;
        lastSgTexTime = Double.NaN;
        SceneCleanup.runAll(() -> {
            if (whiteTexture != 0L) {
                long t = whiteTexture;
                whiteTexture = 0L;
                scene.textures().destroy(t);
            }
        }, () -> {
            if (sgRippleTexture != 0L) {
                long t = sgRippleTexture;
                sgRippleTexture = 0L;
                scene.textures().destroy(t);
            }
        }, () -> {
            if (sgRippleScratch != null) {
                MemoryUtil.memFree(sgRippleScratch);
                sgRippleScratch = null;
            }
        });
    }

    @Override
    public void close() {
        SceneCleanup.runAll(this::clearWorld, this::releaseTextures, () -> {
            if (alphaEmissiveBlend != null) {
                alphaEmissiveBlend.freeNative();
                alphaEmissiveBlend = null;
                alphaEmissiveBlendPtr = 0L;
            }
            if (additiveBlend != null) {
                additiveBlend.freeNative();
                additiveBlend = null;
                additiveBlendPtr = 0L;
            }
        });
    }

    private static double distSq(double x0, double y0, double z0, double x1, double y1, double z1) {
        double dx = x0 - x1, dy = y0 - y1, dz = z0 - z1;
        return dx * dx + dy * dy + dz * dz;
    }

    private record LightKey(int kind, int x, int y, int z, int sub) {}
    private record StargateRender(double cx, double cy, double cz, double[] rot, double[][] ehGrid,
                                  boolean connected, double maxRadius, int numChevrons,
                                  float chevronAngleStep, int engagedMask) {}
    private record BeamSegment(float x0, float y0, float z0, float x1, float y1, float z1,
                               float halfWidth, int abgr) {}
    private record ManaBurstOrb(float x, float y, float z, float r, float g, float b) {}
    private record KuangBiaoRender(float cx, float cy, float cz, float rotationDeg) {}

    // ---- Zero-dependency lazy reflection bridges ----

    private static final class SgAccess {
        private static boolean checked;
        private static Field fIsMerged, fState, fTransOffset;
        private static Method mIsConnected, mGetEhGrid, mIrisClosed, mIrisAperture, mNumChevrons,
                mChevronEngaged, mAngleBetweenChevrons, mLocalToGlobal, mTransV;
        private static final Vector3d UNIT_X = new Vector3d(1, 0, 0);
        private static final Vector3d UNIT_Y = new Vector3d(0, 1, 0);
        private static final Vector3d UNIT_Z = new Vector3d(0, 0, 1);

        record Snapshot(boolean merged, boolean connected, boolean transientState,
                        double centerX, double centerY, double centerZ, double[] rot,
                        double[][] ehGrid, double maxRadius, int numChevrons,
                        float chevronAngleStep, int engagedChevronMask) {}

        static Snapshot read(TileEntity tile, float partialTicks) {
            if (!checked) init(tile.getClass());
            if (fIsMerged == null || mLocalToGlobal == null || mTransV == null) return null;
            try {
                boolean merged = fIsMerged.getBoolean(tile);
                if (!merged) return null;
                boolean connected = Boolean.TRUE.equals(mIsConnected.invoke(tile));
                Object stateObj = fState != null ? fState.get(tile) : null;
                boolean transientState = stateObj != null && "Transient".equals(stateObj.toString());
                int numChev = mNumChevrons != null ? ((Number) mNumChevrons.invoke(tile)).intValue() : 9;
                float stepDeg = mAngleBetweenChevrons != null
                        ? ((Number) mAngleBetweenChevrons.invoke(tile)).floatValue() : 40f;
                int mask = 0;
                if (mChevronEngaged != null) {
                    for (int i = 0; i < Math.min(numChev, 16); i++) {
                        if (Boolean.TRUE.equals(mChevronEngaged.invoke(tile, i))) mask |= (1 << i);
                    }
                }
                if (!connected && mask == 0) return null;
                Object trans = mLocalToGlobal.invoke(tile);
                if (trans == null) return null;
                Vector3d offset = (Vector3d) fTransOffset.get(trans);
                Vector3d vx = (Vector3d) mTransV.invoke(trans, UNIT_X);
                Vector3d vy = (Vector3d) mTransV.invoke(trans, UNIT_Y);
                Vector3d vz = (Vector3d) mTransV.invoke(trans, UNIT_Z);
                double[] rot = {
                        vx.x, vy.x, vz.x,
                        vx.y, vy.y, vz.y,
                        vx.z, vy.z, vz.z
                };
                double[][] eh = null;
                if (connected && mGetEhGrid != null) {
                    double[][][] grid = (double[][][]) mGetEhGrid.invoke(tile);
                    if (grid != null && grid.length > 0) eh = grid[0];
                }
                double maxRadius = 2.5;
                if (mIrisClosed != null && Boolean.TRUE.equals(mIrisClosed.invoke(tile)) && mIrisAperture != null) {
                    maxRadius *= ((Number) mIrisAperture.invoke(tile, (double) partialTicks)).doubleValue();
                }
                return new Snapshot(true, connected, transientState,
                        offset.x, offset.y, offset.z, rot, eh, maxRadius, numChev, stepDeg, mask);
            } catch (Exception ignored) {
                return null;
            }
        }

        private static void init(Class<?> cls) {
            checked = true;
            try {
                fIsMerged = cls.getField("isMerged");
                fState = cls.getField("state");
                mIsConnected = cls.getMethod("isConnected");
                mGetEhGrid = cls.getMethod("getEventHorizonGrid");
                mIrisClosed = cls.getMethod("irisIsClosed");
                mIrisAperture = cls.getMethod("getIrisAperture", double.class);
                mNumChevrons = cls.getMethod("getNumChevrons");
                mChevronEngaged = cls.getMethod("chevronIsEngaged", int.class);
                mAngleBetweenChevrons = cls.getMethod("angleBetweenChevrons");
                mLocalToGlobal = cls.getMethod("localToGlobalTransformation");
                Class<?> transCls = mLocalToGlobal.getReturnType();
                fTransOffset = transCls.getField("offset");
                mTransV = transCls.getMethod("v", Vector3d.class);
            } catch (Exception ignored) {}
        }
    }

    private static final class DeAccess {
        private static boolean energyChecked, stabChecked;
        private static Field fLinkedDevices, fDevX, fDevY, fDevZ;
        private static Method mPowerTier, mBeamX, mBeamY, mBeamZ;
        private static Field fStabValid;
        private static Method mStabMaster;

        static void collectEnergyBeams(TileEntity tile, World world, int originX, int originZ,
                List<BeamSegment> out, int limit) {
            if (!energyChecked) initEnergy(tile.getClass());
            if (fLinkedDevices == null || mBeamX == null) return;
            try {
                List<?> linked = (List<?>) fLinkedDevices.get(tile);
                if (linked == null || linked.isEmpty()) return;
                int tier = mPowerTier != null ? ((Number) mPowerTier.invoke(tile)).intValue() : 0;
                int color = tier >= 1
                        ? GtnhModEffectsMath.packAbgr(1.0f, 0.56f, 0.12f, 0.72f)
                        : GtnhModEffectsMath.packAbgr(0.22f, 0.85f, 1.0f, 0.72f);
                float x0 = (float) (((Number) mBeamX.invoke(tile)).doubleValue() - originX);
                float y0 = ((Number) mBeamY.invoke(tile)).floatValue();
                float z0 = (float) (((Number) mBeamZ.invoke(tile)).doubleValue() - originZ);
                for (int i = 0, n = linked.size(); i < n && out.size() < limit; i++) {
                    Object dev = linked.get(i);
                    if (dev == null) continue;
                    if (fDevX == null) {
                        fDevX = dev.getClass().getField("xCoord");
                        fDevY = dev.getClass().getField("yCoord");
                        fDevZ = dev.getClass().getField("zCoord");
                    }
                    int tx = fDevX.getInt(dev), ty = fDevY.getInt(dev), tz = fDevZ.getInt(dev);
                    // Avoid emitting duplicate bidirectional beams by ordering coordinates.
                    if (tile.xCoord > tx || (tile.xCoord == tx && (tile.yCoord > ty
                            || (tile.yCoord == ty && tile.zCoord > tz)))) {
                        continue;
                    }
                    float x1 = (tx + 0.5f) - originX, y1 = ty + 0.5f, z1 = (tz + 0.5f) - originZ;
                    TileEntity target = world.getTileEntity(tx, ty, tz);
                    if (target != null && mBeamX.getDeclaringClass().isInstance(target)) {
                        x1 = (float) (((Number) mBeamX.invoke(target)).doubleValue() - originX);
                        y1 = ((Number) mBeamY.invoke(target)).floatValue();
                        z1 = (float) (((Number) mBeamZ.invoke(target)).doubleValue() - originZ);
                    }
                    out.add(new BeamSegment(x0, y0, z0, x1, y1, z1, 0.055f, color));
                }
            } catch (Exception ignored) {}
        }

        static void collectStabilizerBeam(TileEntity stab, int originX, int originZ, List<BeamSegment> out) {
            if (!stabChecked) initStab(stab.getClass());
            if (fStabValid == null || mStabMaster == null) return;
            try {
                if (!fStabValid.getBoolean(stab)) return;
                Object master = mStabMaster.invoke(stab);
                if (!(master instanceof TileEntity core) || core.isInvalid()) return;
                int color = GtnhModEffectsMath.packAbgr(0.32f, 0.88f, 1.0f, 0.78f);
                out.add(new BeamSegment(
                        (stab.xCoord + 0.5f) - originX, stab.yCoord + 0.5f, (stab.zCoord + 0.5f) - originZ,
                        (core.xCoord + 0.5f) - originX, core.yCoord + 0.5f, (core.zCoord + 0.5f) - originZ,
                        0.12f, color));
            } catch (Exception ignored) {}
        }

        private static void initEnergy(Class<?> cls) {
            energyChecked = true;
            try {
                fLinkedDevices = cls.getField("linkedDevices");
                mPowerTier = cls.getMethod("getPowerTier");
                mBeamX = cls.getMethod("getBeamX");
                mBeamY = cls.getMethod("getBeamY");
                mBeamZ = cls.getMethod("getBeamZ");
            } catch (Exception ignored) {}
        }

        private static void initStab(Class<?> cls) {
            stabChecked = true;
            try {
                fStabValid = cls.getField("isValid");
                mStabMaster = cls.getMethod("getMaster");
            } catch (Exception ignored) {}
        }
    }

    private static final class TcAccess {
        private static boolean checked;
        private static Field fCrafting, fSourceFX, fLoc, fColor;

        static void collectInfusionBeams(TileEntity matrix, int originX, int originZ,
                List<BeamSegment> out, int limit) {
            if (!checked) init(matrix.getClass());
            if (fCrafting == null || fSourceFX == null) return;
            try {
                if (!fCrafting.getBoolean(matrix)) return;
                Map<?, ?> map = (Map<?, ?>) fSourceFX.get(matrix);
                if (map == null || map.isEmpty()) return;
                float mx = (matrix.xCoord + 0.5f) - originX;
                float my = matrix.yCoord + 0.5f;
                float mz = (matrix.zCoord + 0.5f) - originZ;
                for (Object fx : map.values()) {
                    if (fx == null || out.size() >= limit) break;
                    if (fLoc == null) {
                        fLoc = fx.getClass().getField("loc");
                        fColor = fx.getClass().getField("color");
                    }
                    ChunkCoordinates cc = (ChunkCoordinates) fLoc.get(fx);
                    if (cc == null) continue;
                    int rgb = fColor.getInt(fx);
                    float r = ((rgb >>> 16) & 0xFF) / 255.0f;
                    float g = ((rgb >>> 8) & 0xFF) / 255.0f;
                    float b = (rgb & 0xFF) / 255.0f;
                    int abgr = GtnhModEffectsMath.packAbgr(Math.max(0.25f, r), Math.max(0.25f, g), Math.max(0.25f, b), 0.80f);
                    out.add(new BeamSegment(
                            (cc.posX + 0.5f) - originX, cc.posY + 0.8f, (cc.posZ + 0.5f) - originZ,
                            mx, my, mz, 0.055f, abgr));
                }
            } catch (Exception ignored) {}
        }

        private static void init(Class<?> cls) {
            checked = true;
            try {
                fCrafting = cls.getField("crafting");
                fSourceFX = cls.getField("sourceFX");
            } catch (Exception ignored) {}
        }
    }

    private static final class BotaniaAccess {
        private static boolean checked;
        private static Method mGetColor;

        static int readBurstColor(Entity burst) {
            if (!checked) {
                checked = true;
                try { mGetColor = burst.getClass().getMethod("getColor"); } catch (Exception ignored) {}
            }
            if (mGetColor != null) {
                try {
                    return ((Number) mGetColor.invoke(burst)).intValue() & 0xFFFFFF;
                } catch (Exception ignored) {}
            }
            return 0x20FF40;
        }
    }

    private static final class ScreenAccess {
        private static boolean ocChecked, ncChecked;
        private static Method mOcOrigin, mOcWidth, mOcHeight, mOcFacing, mOcBuffer, mOcPower;
        private static Method mNcPowered, mNcFacing, mNcColorBg;

        static LightInfo readOcScreenLight(TileEntity screen, int originX, int originZ, float scale) {
            if (!ocChecked) {
                ocChecked = true;
                try {
                    Class<?> cls = screen.getClass();
                    mOcOrigin = cls.getMethod("origin");
                    mOcWidth = cls.getMethod("width");
                    mOcHeight = cls.getMethod("height");
                    mOcFacing = cls.getMethod("facing");
                    mOcBuffer = cls.getMethod("buffer");
                } catch (Exception ignored) {}
            }
            if (mOcOrigin == null || mOcFacing == null) return null;
            try {
                if (mOcOrigin.invoke(screen) != screen) return null;
                Object buf = mOcBuffer != null ? mOcBuffer.invoke(screen) : null;
                if (buf != null) {
                    if (mOcPower == null) {
                        try { mOcPower = buf.getClass().getMethod("getPowerState"); } catch (Exception ignored) {}
                    }
                    if (mOcPower != null && !Boolean.TRUE.equals(mOcPower.invoke(buf))) return null;
                }
                ForgeDirection f = (ForgeDirection) mOcFacing.invoke(screen);
                if (f == null || f == ForgeDirection.UNKNOWN) return null;
                int w = mOcWidth != null ? Math.max(1, ((Number) mOcWidth.invoke(screen)).intValue()) : 1;
                int h = mOcHeight != null ? Math.max(1, ((Number) mOcHeight.invoke(screen)).intValue()) : 1;
                float sw = Math.min(8, w) * 0.9f;
                float sh = Math.min(6, h) * 0.9f;
                float rad = (18f / (float) Math.sqrt(Math.max(1f, sw * sh))) * scale;
                return buildPanelRect(screen.xCoord, screen.yCoord, screen.zCoord, f,
                        sw, sh, 0.45f, 0.85f, 1.0f, rad, originX, originZ);
            } catch (Exception ignored) {
                return null;
            }
        }

        static LightInfo readNcPanelLight(TileEntity panel, int originX, int originZ, float scale) {
            if (!ncChecked) {
                ncChecked = true;
                try {
                    Class<?> cls = panel.getClass();
                    mNcPowered = cls.getMethod("getPowered");
                    mNcFacing = cls.getMethod("getFacing");
                    mNcColorBg = cls.getMethod("getColorBackground");
                } catch (Exception ignored) {}
            }
            if (mNcPowered == null || mNcFacing == null) return null;
            try {
                if (!Boolean.TRUE.equals(mNcPowered.invoke(panel))) return null;
                int facingIdx = ((Number) mNcFacing.invoke(panel)).intValue();
                ForgeDirection f = ForgeDirection.getOrientation(facingIdx);
                if (f == ForgeDirection.UNKNOWN) return null;
                int bgIdx = mNcColorBg != null ? ((Number) mNcColorBg.invoke(panel)).intValue() : 0;
                // Default Nuclear Control green CRT glow unless color background is customized.
                float r = bgIdx == 1 ? 0.95f : bgIdx == 4 ? 0.25f : 0.28f;
                float g = bgIdx == 1 ? 0.30f : bgIdx == 4 ? 0.68f : 0.95f;
                float b = bgIdx == 1 ? 0.25f : bgIdx == 4 ? 1.00f : 0.42f;
                return buildPanelRect(panel.xCoord, panel.yCoord, panel.zCoord, f,
                        0.85f, 0.85f, r, g, b, 20f * scale, originX, originZ);
            } catch (Exception ignored) {
                return null;
            }
        }

        private static LightInfo buildPanelRect(int bx, int by, int bz, ForgeDirection f,
                float width, float height, float r, float g, float b, float radiance,
                int originX, int originZ) {
            float nx = f.offsetX, ny = f.offsetY, nz = f.offsetZ;
            float ux, uy, uz, vx, vy, vz;
            if (ny != 0f) {
                ux = 1f; uy = 0f; uz = 0f;
                vx = 0f; vy = 0f; vz = 1f;
            } else {
                ux = -nz; uy = 0f; uz = nx;
                vx = 0f; vy = 1f; vz = 0f;
            }
            float cx = (bx + 0.5f + nx * 0.54f) - originX;
            float cy = by + 0.5f + ny * 0.54f;
            float cz = (bz + 0.5f + nz * 0.54f) - originZ;
            return GtnhModEffectsMath.buildScreenAreaLight(cx, cy, cz, nx, ny, nz,
                    ux, uy, uz, width, vx, vy, vz, height, r, g, b, radiance);
        }
    }

    private static final class GtAccess {
        private static boolean checked, kbChecked;
        private static Method mGetMte, mIsActive;
        private static Method mGetExtFacing, mRelBack, mRelUp;
        private static Field fRotation, fPrevRotation;

        record KuangBiaoSnap(boolean active, double centerX, double centerY, double centerZ, float rotationDeg) {}

        static boolean isKuangBiao(TileEntity baseTile) {
            Object mte = readMte(baseTile);
            return mte != null && mte.getClass().getName().contains("KuangBiaoOneGiantNuclearFusionReactor");
        }

        static KuangBiaoSnap readKuangBiao(TileEntity baseTile, float partialTicks) {
            Object mte = readMte(baseTile);
            if (mte == null) return null;
            try {
                if (mIsActive != null && !Boolean.TRUE.equals(mIsActive.invoke(baseTile))) return null;
                if (!kbChecked) {
                    kbChecked = true;
                    Class<?> cls = mte.getClass();
                    mGetExtFacing = cls.getMethod("getExtendedFacing");
                    Class<?> efCls = mGetExtFacing.getReturnType();
                    mRelBack = efCls.getMethod("getRelativeBackInWorld");
                    mRelUp = efCls.getMethod("getRelativeUpInWorld");
                    fRotation = findField(cls, "rotation");
                    fPrevRotation = findField(cls, "prevRotation");
                }
                if (mGetExtFacing == null || mRelBack == null || mRelUp == null) return null;
                Object ef = mGetExtFacing.invoke(mte);
                ForgeDirection back = (ForgeDirection) mRelBack.invoke(ef);
                ForgeDirection up = (ForgeDirection) mRelUp.invoke(ef);
                double cx = baseTile.xCoord + 0.5 + 19.0 * back.offsetX + 6.0 * up.offsetX;
                double cy = baseTile.yCoord + 0.5 + 19.0 * back.offsetY + 6.0 * up.offsetY;
                double cz = baseTile.zCoord + 0.5 + 19.0 * back.offsetZ + 6.0 * up.offsetZ;
                float rot = 0f;
                if (fRotation != null && fPrevRotation != null) {
                    float prev = fPrevRotation.getFloat(mte);
                    float cur = fRotation.getFloat(mte);
                    rot = prev + (cur - prev) * partialTicks;
                }
                return new KuangBiaoSnap(true, cx, cy, cz, rot);
            } catch (Exception ignored) {
                return null;
            }
        }

        private static Object readMte(TileEntity baseTile) {
            if (!checked) {
                checked = true;
                try {
                    mGetMte = baseTile.getClass().getMethod("getMetaTileEntity");
                    mIsActive = baseTile.getClass().getMethod("isActive");
                } catch (Exception ignored) {}
            }
            if (mGetMte == null) return null;
            try { return mGetMte.invoke(baseTile); } catch (Exception ignored) { return null; }
        }

        private static Field findField(Class<?> cls, String name) {
            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException ignored) {}
            }
            return null;
        }
    }
}
