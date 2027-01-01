/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.BeaconBeamLights;
import com.nvidia.rtxremix.core.GtnhModLightCatalog;
import com.nvidia.rtxremix.core.GtnhModLightCatalog.Kind;
import com.nvidia.rtxremix.core.GtnhModLightCatalog.LightProfile;
import com.nvidia.rtxremix.core.GtnhModLightCatalog.OrbPalette;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixLightStore;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.mixin.TileEntityBeaconAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityBeacon;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Emits calibrated native RTX sphere lights (and glowing native RTX emissive orbs for
 * depth-less Thaumcraft aura nodes / Nitor / Chaos Shards) for verified GTNH 2.9.3
 * multiblocks and mod TileEntities without compile-time mod dependencies.
 */
@Lwjgl3Aware
final class GtnhModTileLights {
    private static final boolean ENABLED = !Boolean.getBoolean("rtxremix.gtnh.disableModTileLights");
    private static final int MAX_MOD_LIGHTS = 32;
    private static final int MAX_BEACON_LIGHTS = 12;
    private static final int MAX_ORBS = 24;
    private static final long RESCAN_INTERVAL_TICKS = 20L;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x5200L);
    private static final Comparator<Candidate> NEAREST = Comparator.comparingDouble(Candidate::distanceSquared)
            .thenComparingInt(c -> c.key().x())
            .thenComparingInt(c -> c.key().y())
            .thenComparingInt(c -> c.key().z());

    private static final ClassValue<TileInspector> INSPECTORS = new ClassValue<>() {
        @Override
        protected TileInspector computeValue(Class<?> type) {
            return TileInspector.inspect(type);
        }
    };

    private final RendererScene rendererScene;
    private final MeshUploader meshUploader;
    private final RetainedLightRegistry<Key, Placement> active;
    private final RetainedLightRegistry<BeaconKey, BeaconPlacement> activeBeacons;
    private final Map<Key, Placement> selected = new HashMap<>();
    private final Map<BeaconKey, BeaconPlacement> selectedBeacons = new HashMap<>();
    private final List<Candidate> candidates = new ArrayList<>();
    private final List<BeaconCandidate> beaconCandidates = new ArrayList<>();
    private final List<OrbInstance> orbs = new ArrayList<>();
    private final List<TileEntity> trackedLuminous = new ArrayList<>();
    private final List<TileEntityBeacon> trackedBeacons = new ArrayList<>();
    private final float[] beaconRgbScratch = new float[3];
    private final Transform orbTransform = new Transform();

    private World trackedWorld;
    private int trackedLoadedSize = -1;
    private long lastScanWorldTime = Long.MIN_VALUE;

    private final Map<OrbPalette, Mesh> orbMeshes = new EnumMap<>(OrbPalette.class);
    private final Map<OrbPalette, Material> orbMaterials = new EnumMap<>(OrbPalette.class);
    private final List<Long> orbTextures = new ArrayList<>();
    private boolean orbUploadFailed;
    private int lastSubmittedOrbs;

    GtnhModTileLights(RemixLightStore lights, RendererScene rendererScene, MeshUploader meshUploader) {
        this.rendererScene = rendererScene;
        this.meshUploader = meshUploader;
        this.active = lights == null ? null : lights.registry(Placement::describe);
        this.activeBeacons = lights == null ? null : lights.registry(BeaconPlacement::describe);
    }

    void draw(Minecraft game, SceneCamera camera, float partialTicks) {
        selected.clear();
        selectedBeacons.clear();
        candidates.clear();
        beaconCandidates.clear();
        orbs.clear();
        lastSubmittedOrbs = 0;
        if (!ENABLED || game == null || game.theWorld == null) {
            if (active != null && active.size() > 0) {
                active.reconcile(selected);
                active.drawAll();
            }
            if (activeBeacons != null && activeBeacons.size() > 0) {
                activeBeacons.reconcile(selectedBeacons);
                activeBeacons.drawAll();
            }
            return;
        }
        float scale = BlockLightIntensityControls.get(BlockLightIntensityControls.Category.DECORATIVE);
        World world = game.theWorld;
        long worldTime = world.getTotalWorldTime();
        List<?> loaded = world.loadedTileEntityList;
        if (loaded != null && scale > 0f) {
            refreshTrackedTiles(world, loaded, worldTime);
            for (int i = 0, n = trackedBeacons.size(); i < n; i++) {
                TileEntityBeacon beacon = trackedBeacons.get(i);
                if (beacon.isInvalid() || beacon.getWorldObj() != world) continue;
                collectBeaconLight(world, beacon, camera, scale);
            }
            for (int i = 0, n = trackedLuminous.size(); i < n; i++) {
                TileEntity tile = trackedLuminous.get(i);
                if (tile.isInvalid() || tile.getWorldObj() != world) continue;
                TileInspector inspector = INSPECTORS.get(tile.getClass());
                if (inspector.kind == Kind.NONE) continue;
                LightProfile profile = inspector.evaluate(tile, worldTime);
                if (profile == null) continue;
                double wx = tile.xCoord + profile.offsetX();
                double wy = tile.yCoord + profile.offsetY();
                double wz = tile.zCoord + profile.offsetZ();
                double dx = wx - camera.eyeX();
                double dy = wy - camera.eyeY();
                double dz = wz - camera.eyeZ();
                double distSq = dx * dx + dy * dy + dz * dz;
                double maxRange = profile.maxRange();
                if (distSq > maxRange * maxRange) continue;
                var key = new Key(tile.xCoord, tile.yCoord, tile.zCoord, inspector.kind);
                var placement = new Placement(
                        (float) (wx - camera.originX()),
                        (float) wy,
                        (float) (wz - camera.originZ()),
                        profile.r(), profile.g(), profile.b(),
                        profile.radius(),
                        profile.radiance() * scale,
                        profile.volumetricScale());
                candidates.add(new Candidate(key, placement, distSq, profile.orbPalette(), profile.orbRadius()));
            }
        }

        if (candidates.size() > MAX_MOD_LIGHTS) candidates.sort(NEAREST);
        int limit = Math.min(MAX_MOD_LIGHTS, candidates.size());
        for (int i = 0; i < limit; i++) {
            Candidate c = candidates.get(i);
            selected.put(c.key(), c.placement());
            if (c.orbPalette() != OrbPalette.NONE && orbs.size() < MAX_ORBS) {
                orbs.add(new OrbInstance(c.placement().x(), c.placement().y(), c.placement().z(),
                        c.orbPalette(), c.orbRadius()));
            }
        }

        if (active != null && (!selected.isEmpty() || active.size() > 0)) {
            active.reconcile(selected);
            active.drawAll();
        }
        if (beaconCandidates.size() > MAX_BEACON_LIGHTS) {
            beaconCandidates.sort(Comparator.comparingDouble(BeaconCandidate::distanceSquared));
        }
        int beaconLimit = Math.min(MAX_BEACON_LIGHTS, beaconCandidates.size());
        for (int i = 0; i < beaconLimit; i++) {
            BeaconCandidate bc = beaconCandidates.get(i);
            selectedBeacons.put(new BeaconKey(bc.x(), bc.y(), bc.z(), false), bc.spot());
            selectedBeacons.put(new BeaconKey(bc.x(), bc.y(), bc.z(), true), bc.shaft());
        }
        if (activeBeacons != null && (!selectedBeacons.isEmpty() || activeBeacons.size() > 0)) {
            activeBeacons.reconcile(selectedBeacons);
            activeBeacons.drawAll();
        }
        submitOrbs(worldTime + partialTicks);
    }

    private void refreshTrackedTiles(World world, List<?> loaded, long worldTime) {
        int size = loaded.size();
        if (trackedWorld == world && trackedLoadedSize == size
                && lastScanWorldTime != Long.MIN_VALUE
                && Math.abs(worldTime - lastScanWorldTime) < RESCAN_INTERVAL_TICKS) {
            return;
        }
        trackedWorld = world;
        trackedLoadedSize = size;
        lastScanWorldTime = worldTime;
        trackedBeacons.clear();
        trackedLuminous.clear();
        for (int i = 0; i < size; i++) {
            Object entry = loaded.get(i);
            if (!(entry instanceof TileEntity tile) || tile.isInvalid() || tile.getWorldObj() != world) continue;
            if (tile instanceof TileEntityBeacon beacon) {
                trackedBeacons.add(beacon);
            } else if (INSPECTORS.get(tile.getClass()).kind != Kind.NONE) {
                trackedLuminous.add(tile);
            }
        }
    }

    int trackedTileCount() {
        return trackedBeacons.size() + trackedLuminous.size();
    }

    private void collectBeaconLight(World world, TileEntityBeacon beacon, SceneCamera camera, float scale) {
        int levels = beacon.getLevels();
        if (levels <= 0 || !((TileEntityBeaconAccessor) beacon).remixGtnh$isComplete()) return;
        double wx = beacon.xCoord + 0.5;
        double wy = beacon.yCoord + 1.0;
        double wz = beacon.zCoord + 0.5;
        double dx = wx - camera.eyeX();
        double dy = wy - camera.eyeY();
        double dz = wz - camera.eyeZ();
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq > BeaconBeamLights.MAX_RANGE * BeaconBeamLights.MAX_RANGE) return;

        beaconRgbScratch[0] = 1.0f;
        beaconRgbScratch[1] = 1.0f;
        beaconRgbScratch[2] = 1.0f;
        boolean firstGlass = true;
        int maxY = Math.min(world.getHeight() - 1, beacon.yCoord + BeaconBeamLights.MAX_GLASS_SCAN_HEIGHT);
        for (int y = beacon.yCoord + 1; y <= maxY; y++) {
            Block block = world.getBlock(beacon.xCoord, y, beacon.zCoord);
            if (block == Blocks.stained_glass || block == Blocks.stained_glass_pane) {
                BeaconBeamLights.blendGlassDyeRgb(beaconRgbScratch,
                        world.getBlockMetadata(beacon.xCoord, y, beacon.zCoord), firstGlass);
                firstGlass = false;
            }
        }
        float relX = (float) (wx - camera.originX());
        float topY = (float) wy;
        float relZ = (float) (wz - camera.originZ());
        var spot = new BeaconPlacement(relX, topY, relZ, beaconRgbScratch[0], beaconRgbScratch[1], beaconRgbScratch[2],
                levels, scale, false);
        var shaft = new BeaconPlacement(relX, topY, relZ, beaconRgbScratch[0], beaconRgbScratch[1], beaconRgbScratch[2],
                levels, scale, true);
        beaconCandidates.add(new BeaconCandidate(beacon.xCoord, beacon.yCoord, beacon.zCoord, distSq, spot, shaft));
    }

    private void submitOrbs(double animTime) {
        if (orbs.isEmpty() || rendererScene == null || meshUploader == null || orbUploadFailed) return;
        if (!ensureOrbResources()) return;
        float angle = (float) (animTime * 0.045);
        float cos = (float) Math.cos(angle);
        float sin = (float) Math.sin(angle);
        for (int i = 0; i < orbs.size(); i++) {
            OrbInstance orb = orbs.get(i);
            Mesh mesh = orbMeshes.get(orb.palette());
            if (mesh == null) continue;
            float pulse = 1.0f + 0.08f * (float) Math.sin(animTime * 0.14 + i * 1.7);
            float s = orb.radius() * pulse;
            orbTransform.matrix[0] = s * cos;  orbTransform.matrix[1] = 0f; orbTransform.matrix[2] = s * sin;  orbTransform.matrix[3] = orb.x();
            orbTransform.matrix[4] = 0f;       orbTransform.matrix[5] = s;  orbTransform.matrix[6] = 0f;       orbTransform.matrix[7] = orb.y();
            orbTransform.matrix[8] = -s * sin; orbTransform.matrix[9] = 0f; orbTransform.matrix[10] = s * cos; orbTransform.matrix[11] = orb.z();
            mesh.drawDoubleSided(orbTransform, 0, 0L);
            lastSubmittedOrbs++;
        }
    }

    private boolean ensureOrbResources() {
        if (!orbMeshes.isEmpty()) return true;
        try {
            createOrbPalette(OrbPalette.ARCANE_CYAN, 0xFFB8ECFF, 3.6f);
            createOrbPalette(OrbPalette.ENERGIZED_VIOLET, 0xFFE2B8FF, 4.8f);
            createOrbPalette(OrbPalette.NITOR_GOLD, 0xFFFFD868, 4.2f);
            createOrbPalette(OrbPalette.CHAOS_CRIMSON, 0xFFD645FF, 4.5f);
            return !orbMeshes.isEmpty();
        } catch (RuntimeException | LinkageError error) {
            orbUploadFailed = true;
            return false;
        }
    }

    private void createOrbPalette(OrbPalette palette, int argb, float emissiveIntensity) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        ByteBuffer px = MemoryUtil.memAlloc(4);
        long texHandle;
        try {
            px.put((byte) r).put((byte) g).put((byte) b).put((byte) 255).flip();
            texHandle = rendererScene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(1, 1)
                    .format(TextureFormat.RGBA8_SRGB)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(px)
                    .build());
        } finally {
            MemoryUtil.memFree(px);
        }
        orbTextures.add(texHandle);
        var opaqueExt = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(1f, 1f, 1f)
                .roughnessConstant(0.25f)
                .metallicConstant(0.0f)
                .useDrawCallAlphaState(false)
                .build();
        var info = MaterialInfo.builder()
                .hash(NEXT_HASH.getAndIncrement())
                .albedoTexture(texHandle)
                .emissiveTexture(texHandle)
                .emissiveIntensity(emissiveIntensity)
                .opaqueExt(opaqueExt)
                .build();
        Material material = rendererScene.entityMaterials().create(info);
        orbMaterials.put(palette, material);
        orbMeshes.put(palette, buildOctahedronMesh(material));
    }

    private Mesh buildOctahedronMesh(Material material) {
        final float[][] v = {
                {0f, 1f, 0f}, {0f, -1f, 0f},
                {1f, 0f, 0f}, {-1f, 0f, 0f},
                {0f, 0f, 1f}, {0f, 0f, -1f}
        };
        final int[][] faces = {
                {0, 4, 2}, {0, 2, 5}, {0, 5, 3}, {0, 3, 4},
                {1, 2, 4}, {1, 5, 2}, {1, 3, 5}, {1, 4, 3}
        };
        int vertexCount = faces.length * 3;
        var source = new MeshUploader.Source(vertexCount, false, MeshUploader.Topology.TRIANGLES, output -> {
            for (int[] f : faces) {
                float[] a = v[f[0]], b = v[f[1]], c = v[f[2]];
                float nx = (a[0] + b[0] + c[0]) * 0.57735f;
                float ny = (a[1] + b[1] + c[1]) * 0.57735f;
                float nz = (a[2] + b[2] + c[2]) * 0.57735f;
                writeVertex(output, a[0], a[1], a[2], nx, ny, nz);
                writeVertex(output, b[0], b[1], b[2], nx, ny, nz);
                writeVertex(output, c[0], c[1], c[2], nx, ny, nz);
            }
            output.flip();
            return new MeshUploader.WrittenSurface(vertexCount, material);
        });
        return meshUploader.upload(rendererScene.entities(), List.of(source),
                MeshUploader.DepthWinding.REMIX, null).mesh();
    }

    private static void writeVertex(ByteBuffer out, float x, float y, float z, float nx, float ny, float nz) {
        int base = out.position();
        out.putFloat(base, x);
        out.putFloat(base + 4, y);
        out.putFloat(base + 8, z);
        out.putFloat(base + 12, nx);
        out.putFloat(base + 16, ny);
        out.putFloat(base + 20, nz);
        out.putFloat(base + 24, 0.5f);
        out.putFloat(base + 28, 0.5f);
        out.putInt(base + 32, 0xFFFFFFFF);
        out.putInt(base + 36, 0);
        out.putInt(base + 40, 0);
        out.putInt(base + 44, 0);
        out.putInt(base + 48, 0);
        out.putInt(base + 52, 0);
        out.putInt(base + 56, 0);
        out.putInt(base + 60, 0);
        out.position(base + HardcodedVertex.STRIDE);
    }

    int activeCount() {
        int base = active == null ? selected.size() : active.size();
        int beacons = activeBeacons == null ? selectedBeacons.size() : activeBeacons.size();
        return base + beacons;
    }
    int lastSubmittedOrbs() { return lastSubmittedOrbs; }

    void reset() {
        selected.clear();
        selectedBeacons.clear();
        candidates.clear();
        beaconCandidates.clear();
        orbs.clear();
        trackedLuminous.clear();
        trackedBeacons.clear();
        trackedWorld = null;
        trackedLoadedSize = -1;
        lastScanWorldTime = Long.MIN_VALUE;
        lastSubmittedOrbs = 0;
        orbMeshes.clear();
        orbMaterials.clear();
        orbTextures.clear();
        orbUploadFailed = false;
    }

    void close() {
        if (rendererScene != null) {
            for (long tex : orbTextures) {
                try { rendererScene.textures().destroy(tex); } catch (RuntimeException ignored) {}
            }
        }
        reset();
    }

    private record Key(int x, int y, int z, Kind kind) {}
    private record BeaconKey(int x, int y, int z, boolean shaft) {}
    private record BeaconCandidate(int x, int y, int z, double distanceSquared,
                                   BeaconPlacement spot, BeaconPlacement shaft) {}
    private record BeaconPlacement(float relX, float topY, float relZ, float r, float g, float b,
                                   int levels, float scale, boolean shaft) {
        LightInfo describe() {
            return shaft
                    ? BeaconBeamLights.buildShaftGlow(relX, topY, relZ, r, g, b, levels, scale)
                    : BeaconBeamLights.buildUpwardSpotlight(relX, topY, relZ, r, g, b, levels, scale);
        }
    }
    private record Candidate(Key key, Placement placement, double distanceSquared,
                             OrbPalette orbPalette, float orbRadius) {}
    private record OrbInstance(float x, float y, float z, OrbPalette palette, float radius) {}

    private record Placement(float x, float y, float z, float r, float g, float b,
                             float radius, float radiance, float volumetricScale) {
        LightInfo describe() {
            return LightInfo.builder()
                    .radiance(r * radiance, g * radiance, b * radiance)
                    .sphereExt(LightInfoSphereEXT.builder()
                            .position(x, y, z)
                            .radius(radius)
                            .volumetricRadianceScale(volumetricScale)
                            .build())
                    .build();
        }
    }

    /** Cached reflection accessor per TileEntity class; zero reflection overhead on non-matching tiles. */
    static final class TileInspector {
        final Kind kind;
        final Method isOnlineMethod;
        final Field isOnlineField;
        final Field tierField;
        final Field reactorStateField;
        final Field activeField;
        final Method getCurrentMana;
        final Field manaCapField;
        final Field ticksOpenField;
        final Method getMetaTileEntity;
        final Method isActiveMethod;
        final Method getFrontFacing;
        final Field laserRedField;
        final Field laserGreenField;
        final Field laserBlueField;
        final Field nodeColorField;
        final Field jarAspectField;
        final Field jarAmountField;
        final Field heatField;
        final Field furnaceBurnTimeField;
        final Method getCurrentBlood;
        final Method isAltarActive;
        final Field ritualRunningField;
        final Method isOvenMaster;
        final Method isOvenBurning;
        final Method hasLavaMethod;
        final Method getStarSizeMethod;
        final Method getPowerTierMethod;
        final Method getRedMethod;
        final Method getGreenMethod;
        final Method getBlueMethod;
        final Field starSizeField;
        final Field nanoRadiusField;
        final Field nanoColorField;

        TileInspector(Kind kind, Class<?> type) {
            this.kind = kind;
            if (kind == Kind.NONE) {
                isOnlineMethod = null; isOnlineField = null; tierField = null; reactorStateField = null;
                activeField = null; getCurrentMana = null; manaCapField = null; ticksOpenField = null;
                getMetaTileEntity = null; isActiveMethod = null; getFrontFacing = null;
                laserRedField = null; laserGreenField = null; laserBlueField = null;
                nodeColorField = null; jarAspectField = null; jarAmountField = null;
                heatField = null; furnaceBurnTimeField = null; getCurrentBlood = null;
                isAltarActive = null; ritualRunningField = null; isOvenMaster = null;
                isOvenBurning = null; hasLavaMethod = null;
                getStarSizeMethod = null; getPowerTierMethod = null;
                getRedMethod = null; getGreenMethod = null; getBlueMethod = null;
                starSizeField = null; nanoRadiusField = null; nanoColorField = null;
                return;
            }
            isOnlineMethod = findMethod(type, "isOnline");
            isOnlineField = findField(type, "online", "isOnline");
            tierField = findField(type, "tier");
            reactorStateField = findField(type, "reactorState");
            activeField = findField(type, "active");
            getCurrentMana = findMethod(type, "getCurrentMana");
            manaCapField = findField(type, "manaCap", "MAX_MANA");
            ticksOpenField = findField(type, "ticksOpen");
            getMetaTileEntity = findMethod(type, "getMetaTileEntity");
            isActiveMethod = findMethod(type, "isActive");
            getFrontFacing = findMethod(type, "getFrontFacing");
            laserRedField = findField(type, "red", "r");
            laserGreenField = findField(type, "green", "g");
            laserBlueField = findField(type, "blue", "b");
            nodeColorField = findField(type, "color");
            jarAspectField = findField(type, "aspect");
            jarAmountField = findField(type, "amount");
            heatField = findField(type, "heat");
            furnaceBurnTimeField = findField(type, "furnaceBurnTime", "burnTime");
            getCurrentBlood = findMethod(type, "getCurrentBlood");
            isAltarActive = findMethod(type, "isActive");
            ritualRunningField = findField(type, "isRunning");
            boolean oven = kind == Kind.RAILCRAFT_COKE_OVEN || kind == Kind.RAILCRAFT_BLAST_FURNACE;
            isOvenMaster = oven ? findMethod(type, "isMaster") : null;
            isOvenBurning = oven ? findMethod(type, "isBurning") : null;
            hasLavaMethod = findMethod(type, "hasLava");
            getStarSizeMethod = findMethod(type, "getStarSize");
            getPowerTierMethod = findMethod(type, "getPowerTier");
            getRedMethod = findMethod(type, "getRed");
            getGreenMethod = findMethod(type, "getGreen");
            getBlueMethod = findMethod(type, "getBlue");
            starSizeField = findField(type, "size");
            nanoRadiusField = findField(type, "radius");
            nanoColorField = findField(type, "currentColor");
        }

        static TileInspector inspect(Class<?> type) {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                Kind k = GtnhModLightCatalog.classifyTileEntity(c.getName());
                if (k != Kind.NONE) return new TileInspector(k, type);
            }
            return new TileInspector(Kind.NONE, type);
        }

        LightProfile evaluate(TileEntity tile, long worldTime) {
            try {
                if (kind == Kind.GT_MACHINE_CONTROLLER) {
                    if (getMetaTileEntity == null || isActiveMethod == null || getFrontFacing == null) return null;
                    if (!Boolean.TRUE.equals(isActiveMethod.invoke(tile))) return null;
                    Object mte = getMetaTileEntity.invoke(tile);
                    if (mte == null) return null;
                    Object facingObj = getFrontFacing.invoke(tile);
                    ForgeDirection facing = facingObj instanceof ForgeDirection d ? d : ForgeDirection.NORTH;
                    return GtnhModLightCatalog.gtActiveControllerProfile(
                            mte.getClass().getName(), facing.offsetX, facing.offsetY, facing.offsetZ);
                }
                int meta = tile.getBlockMetadata();
                boolean active = true;
                float level = 0f;
                int rgbTint = -1;
                switch (kind) {
                    case DE_ENERGY_STORAGE_CORE -> {
                        active = readBool(tile, isOnlineMethod, isOnlineField, true);
                        level = readInt(tile, tierField, 1);
                    }
                    case DE_REACTOR_CORE -> {
                        int state = readInt(tile, reactorStateField, 2);
                        active = state >= 2;
                    }
                    case TC_NODE, TC_NODE_ENERGIZED, TC_JAR_NODE -> rgbTint = readAwtColorRgb(tile);
                    case TC_ESSENTIA_JAR -> {
                        int amount = readInt(tile, jarAmountField, 0);
                        level = amount <= 0 ? 0f : Math.min(1f, amount / 64.0f);
                        if (amount > 0) rgbTint = readAspectColorRgb(tile);
                    }
                    case TC_CRUCIBLE -> active = readInt(tile, heatField, 0) > 150;
                    // TileAlchemyFurnaceAdvancedRenderer switches the fire texture only above 100 heat.
                    case TC_ALCHEMY_FURNACE -> active = furnaceBurnTimeField != null
                            ? readInt(tile, furnaceBurnTimeField, 0) > 0
                            : readInt(tile, heatField, 0) > 100;
                    case TC_INFUSION_MATRIX -> active = readBool(tile, null, activeField, false);
                    case BLOOD_ALTAR -> {
                        active = readBool(tile, isAltarActive, null, false);
                        int blood = readInt(tile, getCurrentBlood, 0);
                        level = blood <= 0 ? 0f : Math.min(1f, blood / 10000.0f);
                    }
                    case BLOOD_MASTER_STONE -> active = readBool(tile, null, ritualRunningField, false);
                    // All casing tiles delegate isBurning() to the same controller.
                    case RAILCRAFT_COKE_OVEN, RAILCRAFT_BLAST_FURNACE ->
                            active = readBool(tile, isOvenMaster, null, false)
                                    && readBool(tile, isOvenBurning, null, false);
                    case BOTANIA_POOL, BOTANIA_SPREADER, BOTANIA_TERRA_PLATE -> {
                        int mana = readInt(tile, getCurrentMana, 0);
                        int defaultCap = kind == Kind.BOTANIA_POOL ? 1_000_000
                                : kind == Kind.BOTANIA_TERRA_PLATE ? 500_000 : 1000;
                        int cap = Math.max(1000, readInt(tile, manaCapField, defaultCap));
                        level = mana <= 0 ? 0f : Math.min(1f, mana / (float) cap);
                    }
                    case BOTANIA_APOTHECARY -> active = readBool(tile, hasLavaMethod, null, false);
                    case BOTANIA_ALF_PORTAL -> active = readInt(tile, ticksOpenField, 0) > 0;
                    case GT_LASER -> rgbTint = readLaserRgb(tile);
                    case DE_ENERGY_CRYSTAL -> level = readInt(tile, getPowerTierMethod, 0);
                    case EOH_CORE -> level = readFloat(tile, getStarSizeMethod, null, 3.0f);
                    case GTNL_ARTIFICIAL_STAR -> level = readFloat(tile, null, starSizeField, 2.5f);
                    case GTNL_NANO_PHAGOCYTOSIS -> {
                        level = readFloat(tile, null, nanoRadiusField, 3.0f);
                        int col = readInt(tile, nanoColorField, -1);
                        if (col > 0) rgbTint = col & 0xFFFFFF;
                    }
                    case TST_LASER_BEACON, GTNL_LASER_BEACON -> rgbTint = readBeaconMethodRgb(tile);
                    default -> {}
                }
                return GtnhModLightCatalog.resolveTileProfile(kind, meta, active, level, rgbTint, worldTime);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return null;
            }
        }

        private int readAwtColorRgb(TileEntity tile) {
            if (nodeColorField == null) return -1;
            try {
                Object c = nodeColorField.get(tile);
                if (c instanceof java.awt.Color awt) return awt.getRGB() & 0xFFFFFF;
            } catch (Exception ignored) {}
            return -1;
        }

        private int readAspectColorRgb(TileEntity tile) {
            if (jarAspectField == null) return -1;
            try {
                Object aspect = jarAspectField.get(tile);
                if (aspect == null) return -1;
                Method getColor = aspect.getClass().getMethod("getColor");
                Object rgb = getColor.invoke(aspect);
                return rgb instanceof Number n ? (n.intValue() & 0xFFFFFF) : -1;
            } catch (Exception ignored) {}
            return -1;
        }

        private int readBeaconMethodRgb(TileEntity tile) {
            if (getRedMethod == null || getGreenMethod == null || getBlueMethod == null) return -1;
            try {
                float r = ((Number) getRedMethod.invoke(tile)).floatValue();
                float g = ((Number) getGreenMethod.invoke(tile)).floatValue();
                float b = ((Number) getBlueMethod.invoke(tile)).floatValue();
                if (r <= 1.0f && g <= 1.0f && b <= 1.0f) {
                    r *= 255f; g *= 255f; b *= 255f;
                }
                int ri = Math.max(0, Math.min(255, Math.round(r)));
                int gi = Math.max(0, Math.min(255, Math.round(g)));
                int bi = Math.max(0, Math.min(255, Math.round(b)));
                return (ri << 16) | (gi << 8) | bi;
            } catch (Exception ignored) {
                return -1;
            }
        }

        private static float readFloat(Object target, Method method, Field field, float fallback) {
            try {
                Object val = method != null ? method.invoke(target) : (field != null ? field.get(target) : null);
                return val instanceof Number n ? n.floatValue() : fallback;
            } catch (Exception ignored) {
                return fallback;
            }
        }

        private int readLaserRgb(TileEntity tile) {
            if (laserRedField == null || laserGreenField == null || laserBlueField == null) return -1;
            try {
                float r = ((Number) laserRedField.get(tile)).floatValue();
                float g = ((Number) laserGreenField.get(tile)).floatValue();
                float b = ((Number) laserBlueField.get(tile)).floatValue();
                if (r <= 1.0f && g <= 1.0f && b <= 1.0f) {
                    r *= 255f; g *= 255f; b *= 255f;
                }
                int ri = Math.max(0, Math.min(255, Math.round(r)));
                int gi = Math.max(0, Math.min(255, Math.round(g)));
                int bi = Math.max(0, Math.min(255, Math.round(b)));
                return (ri << 16) | (gi << 8) | bi;
            } catch (Exception ignored) {
                return -1;
            }
        }

        private static boolean readBool(Object target, Method method, Field field, boolean fallback) {
            try {
                if (method != null) return Boolean.TRUE.equals(method.invoke(target));
                if (field != null) return field.getBoolean(target);
            } catch (Exception ignored) {}
            return fallback;
        }

        private static int readInt(Object target, Field field, int fallback) {
            if (field == null) return fallback;
            try {
                Object val = field.get(target);
                return val instanceof Number n ? n.intValue() : fallback;
            } catch (Exception ignored) {
                return fallback;
            }
        }

        private static int readInt(Object target, Method method, int fallback) {
            if (method == null) return fallback;
            try {
                Object val = method.invoke(target);
                return val instanceof Number n ? n.intValue() : fallback;
            } catch (Exception ignored) {
                return fallback;
            }
        }

        private static Method findMethod(Class<?> type, String name) {
            try {
                Method m = type.getMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                return null;
            }
        }

        private static Field findField(Class<?> type, String... names) {
            for (String name : names) {
                for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        Field f = c.getDeclaredField(name);
                        f.setAccessible(true);
                        return f;
                    } catch (NoSuchFieldException ignored) {}
                }
            }
            return null;
        }
    }
}
