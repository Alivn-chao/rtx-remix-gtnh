package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.api.tesr.TesrMeshProvider;
import com.gtnewhorizons.angelica.config.AngelicaConfig;
import com.gtnewhorizons.angelica.mixins.interfaces.ITileEntityBoundingBoxCache;
import com.gtnewhorizons.angelica.rendering.TileEntityRenderBoundsRegistry;
import com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer;
import com.gtnewhorizons.angelica.rendering.tesr.SectionBuiltBlockEntity;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.mixin.AbstractTextureAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelChicken;
import net.minecraft.client.model.ModelCow;
import net.minecraft.client.model.ModelLargeChest;
import net.minecraft.client.model.ModelPig;
import net.minecraft.client.model.ModelQuadruped;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.model.ModelSheep2;
import net.minecraft.client.renderer.entity.RenderChicken;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.entity.RenderSheep;
import net.minecraft.client.renderer.tileentity.TileEntityChestRenderer;
import net.minecraft.client.renderer.tileentity.TileEntityEnderChestRenderer;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySignRenderer;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.entity.passive.EntityChicken;
import net.minecraft.entity.passive.EntityCow;
import net.minecraft.entity.passive.EntityPig;
import net.minecraft.entity.passive.EntitySheep;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityEnderChest;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Predict current poses, but learn ownership only from a matching ordinary Angelica draw. */
final class EarlyEntityProbe {
    private static final float SCALE = 1f / 16;
    private static final float EPSILON = 0.001f;
    static final int LIMIT = 128;
    // The 606-machine fixture exceeds the old walk limit even with no model draws.
    // Bound the scan separately from the much smaller verified-model budget.
    static final int MAX_INSPECT = 1024;
    private static final boolean EXTENDED = Boolean.getBoolean("rtxremix.gtnh.pass0ExtendedOwners");
    private static final boolean HOST_OPAQUE_BACKGROUND =
            RemixClient.booleanProperty("rtxremix.gtnh.hostOpaqueTileBackground", true);
    // Opt-in experiments (default OFF): keep baseline 2890643 classification unchanged unless enabled.
    private static final boolean CULL_OFF_FRUSTUM_STATIC_CHESTS =
            Boolean.getBoolean("rtxremix.gtnh.cullOffFrustumStaticChests");
    private static final boolean DEDUPE_DOUBLE_CHESTS =
            Boolean.getBoolean("rtxremix.gtnh.dedupeDoubleChestHalves");

    private static final class Batch {
        final ResourceLocation texture;
        final VerifiedEntityLayer layer = new VerifiedEntityLayer();
        final ModelBase model;
        final ModelRenderer[] parts;
        int count, armed, id;

        Batch(String path, ModelBase model, ModelRenderer... parts) {
            texture = new ResourceLocation("textures/entity/" + path + ".png");
            this.model = model;
            this.parts = parts;
        }

        static Batch quadruped(String path, ModelQuadruped m) {
            return new Batch(path, m, m.head, m.body, m.leg1, m.leg2, m.leg3, m.leg4);
        }

        static Batch chicken(ModelChicken m) {
            return new Batch("chicken", m, m.head, m.bill, m.chin, m.body,
                    m.rightLeg, m.leftLeg, m.rightWing, m.leftWing);
        }
    }

    private static final class Entry {
        final Matrix4f root = new Matrix4f();
        Matrix4f[] poses = new Matrix4f[0];
        CapturedEntityGeometry[] meshes = new CapturedEntityGeometry[0];
        ModelChest chest;
        TileEntityChest partner;
        Batch batch;
        int draws, matches;
        boolean material, armed;
        float lid;
        void prepare(Batch batch) {
            this.batch = batch;
            chest = null;
            partner = null;
            int size = batch.model == null ? 3 : batch.parts.length;
            if (meshes.length >= size) return;
            poses = new Matrix4f[size];
            meshes = new CapturedEntityGeometry[size];
            for (int i = 0; i < poses.length; i++) poses[i] = new Matrix4f();
        }
    }

    private final Batch pigs = Batch.quadruped("pig/pig", new ModelPig());
    private final Batch cows = Batch.quadruped("cow/cow", new ModelCow());
    private final Batch normal = new Batch("chest/normal", null);
    private final Batch trapped = new Batch("chest/trapped", null);
    private final Batch ender = new Batch("chest/ender", null);
    private final Batch sheep = EXTENDED ? Batch.quadruped("sheep/sheep", new ModelSheep2()) : null;
    private final Batch chickens = EXTENDED ? Batch.chicken(new ModelChicken()) : null;
    private final Batch largeNormal = new Batch("chest/normal_double", null);
    private final Batch largeTrapped = new Batch("chest/trapped_double", null);
    private final Batch[] batches = EXTENDED
            ? new Batch[] {pigs, cows, normal, trapped, ender, sheep, chickens, largeNormal, largeTrapped}
            : new Batch[] {pigs, cows, normal, trapped, ender};
    private final ModelChest largeBox = EXTENDED ? new ModelLargeChest() : null;
    private final ModelChest box = new ModelChest();
    private final ArrayList<Entry> pool = new ArrayList<>();
    private final IdentityHashMap<Object, Entry> owners = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Batch> verified = new IdentityHashMap<>();
    private final IdentityHashMap<TileEntityChest, TileEntityChest> verifiedPartners = new IdentityHashMap<>();
    private final IdentityHashMap<TileEntityChest, Boolean> halves = new IdentityHashMap<>();
    private final TileScanCounters scanCounters = new TileScanCounters();
    private final IdentityHashMap<TileEntityChest, TileEntityChest> dedupedSecondaries = new IdentityHashMap<>();
    private final IdentityHashMap<TileEntityChest, Boolean> matchedDedupedOwners = new IdentityHashMap<>();
    private final BlockEntityCandidates<TileEntity> tiles = new BlockEntityCandidates<>();
    private final BasicMachinePass machines = RemixClient.booleanProperty("rtxremix.gtnh.pass0BasicMachines", true)
            ? new BasicMachinePass(EXTENDED) : null;
    private boolean complete;
    private boolean unexpectedCallback;
    private int animals, expectedParts, boxes, frames, dispatched, unresolved;
    private int culledStaticChests, dedupedDoubleChestHalves, specialRendererLookups;
    private final Samples animalSamples = new Samples(), chestSamples = new Samples();

    boolean separateAnimal(Object owner) {
        var e = owners.get(owner);
        return e != null && e.batch.model != null;
    }

    void arm(Object owner) {
        var e = owners.get(owner);
        if (e != null && !e.armed) {
            e.armed = true;
            if (++e.batch.armed == e.batch.count) e.batch.layer.arm();
        }
    }

    VerifiedEntityLayer layerFor(ResourceLocation name, Object layer, boolean staged) {
        for (Batch b : batches) {
            if (b.count == 0 || !b.texture.equals(name)) continue;
            if (!staged) b.layer.observe(layer);
            return b.layer;
        }
        return null;
    }

    static final class Samples {
        int visible, culled, unexpected, missing, mismatch, cold, material, matched;

        void record(boolean expected, int callbacks, boolean geometry, boolean ready, boolean surface) {
            if (!expected) {
                culled++;
                if (callbacks > 0) unexpected++;
                return;
            }
            visible++;
            if (callbacks == 0) missing++;
            else if (!geometry) mismatch++;
            else if (!ready) cold++;
            else if (!surface) material++;
            else matched++;
        }

        @Override
        public String toString() {
            return matched + "/" + visible + " missing=" + missing + " geometry=" + mismatch + " cold=" + cold
                    + " material=" + material + " culled=" + culled + " unexpected=" + unexpected;
        }
    }

    // AbstractTexture.getGlTextureId can allocate a GL name. Never warm a texture from the probe.
    static int texture(ResourceLocation name) {
        var texture = Minecraft.getMinecraft().getTextureManager().getTexture(name);
        return texture instanceof AbstractTextureAccessor access ? access.remixGtnh$textureId() : -1;
    }

    private static boolean inView(CeleritasWorldRenderer renderer, AxisAlignedBB box) {
        var viewport = renderer.getLastViewport();
        return viewport != null && box != null && viewport.isBoxVisible(
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    void dispatched(Object tile) { if (owners.containsKey(tile)) dispatched++; }
    void unresolved(Object tile) { if (owners.containsKey(tile)) unresolved++; }

    void reset() {
        // Pooled entries outlive the world. Only the verification map may retain a partner between frames.
        for (Entry entry : owners.values()) entry.partner = null;
        owners.clear();
        tiles.reset();
        halves.clear();
        dedupedSecondaries.clear();
        matchedDedupedOwners.clear();
        scanCounters.reset();
        complete = false;
        unexpectedCallback = false;
        animals = expectedParts = boxes = 0;
        culledStaticChests = dedupedDoubleChestHalves = specialRendererLookups = 0;
        for (Batch b : batches) {
            b.count = b.armed = 0;
            b.layer.beginFrame();
        }
    }

    private Entry add(Object owner, Batch b) {
        int index = owners.size();
        if (index == pool.size()) pool.add(new Entry());
        Entry e = pool.get(index);
        e.prepare(b);
        e.material = true;
        e.armed = false;
        e.draws = e.matches = 0;
        if (b.count++ == 0) {
            int id = texture(b.texture);
            if (id != b.id) b.layer.approve(false);
            b.id = id;
        }
        owners.put(owner, e);
        return e;
    }

    private static boolean vanillaRenderer(EntityAnimal animal, Class<?> type) {
        var renderer = RenderManager.instance.getEntityRenderObject(animal);
        return renderer != null && renderer.getClass() == type;
    }

    // RenderChicken.handleRotationFloat supplies the wing angle instead of age.
    private static float animationTime(EntityAnimal animal, float tick) {
        if (!(animal instanceof EntityChicken c)) return animal.ticksExisted + tick;
        float phase = c.field_70888_h + (c.field_70886_e - c.field_70888_h) * tick;
        float amplitude = c.field_70884_g + (c.destPos - c.field_70884_g) * tick;
        return (MathHelper.sin(phase) + 1) * amplitude;
    }

    /** Minimal host seam so JVM matrix tests execute the exact same tile classification logic. */
    interface TileClassifierHost {
        boolean isSectionBuilt(TileEntity tile);
        Object specialRenderer(TileEntity tile);
        boolean isTesrMeshProvider(Object renderer);
        boolean isStockChest(World world, TileEntity tile);
        boolean isStockSign(World world, TileEntity tile);
        boolean isTerrainOnlyMachine(World world, TileEntity tile, boolean backgroundOnly);
        boolean isOutsideStaticBounds(TileEntity tile);
        boolean isTileInWorld(World world, TileEntity tile);
        boolean isValidDoubleChest(TileEntityChest chest, World world);
    }

    static final class TileScanCounters {
        int culledStaticChests;
        int dedupedDoubleChestHalves;
        int specialRendererLookups;
        int worldTileLookups;
        private IdentityHashMap<TileEntityChest, TileEntityChest> dispatchedOwners;

        boolean recordOwner(TileEntityChest secondary, TileEntityChest owner) {
            if (dispatchedOwners == null) dispatchedOwners = new IdentityHashMap<>();
            return dispatchedOwners.put(secondary, owner) == null;
        }

        // A linked neighbour in the world may be missing from this frame's dispatch list or culled.
        // Require the matching primary even when the model budget forced a background-only scan.
        void verifyOwners(BlockEntityCandidates<TileEntity> tiles,
                IdentityHashMap<TileEntityChest, TileEntityChest> secondaries) {
            if (!tiles.complete() || secondaries.isEmpty()) return;
            for (var pair : secondaries.entrySet()) {
                if (dispatchedOwners == null || dispatchedOwners.get(pair.getKey()) != pair.getValue()) {
                    tiles.rejectUnverified(pair.getKey());
                    return;
                }
            }
        }

        void reset() {
            if (dispatchedOwners != null) dispatchedOwners.clear();
            culledStaticChests = dedupedDoubleChestHalves = specialRendererLookups = worldTileLookups = 0;
        }
    }

    private static TileEntityChest negativeHalf(TileEntityChest c) {
        return c.adjacentChestXNeg != null ? c.adjacentChestXNeg : c.adjacentChestZNeg;
    }

    static BlockEntityCandidates.Kind classifyTile(
            TileEntity tile,
            World world,
            double camX,
            double camY,
            double camZ,
            int modelLimit,
            boolean classifyBackground,
            boolean allowCachedChest,
            boolean chestCacheEnabled,
            boolean hostOpaqueEnabled,
            boolean cullOffFrustumStaticChests,
            boolean dedupeDoubleChests,
            TileClassifierHost host,
            IdentityHashMap<TileEntityChest, TileEntityChest> dedupedSecondaries,
            TileScanCounters counters) {
        if (world == null || tile.isInvalid() || tile.getWorldObj() != world) return BlockEntityCandidates.Kind.UNKNOWN;
        double distance = tile.getDistanceFrom(camX, camY, camZ);
        if (BlockEntityCandidates.outsideDispatchRange(distance, tile.getMaxRenderDistanceSquared())) {
            return BlockEntityCandidates.Kind.CULLED;
        }
        if (host.isSectionBuilt(tile)) return BlockEntityCandidates.Kind.UNKNOWN;
        Class<?> tileClass = tile.getClass();
        if (tileClass == TileEntityChest.class || tileClass == TileEntityEnderChest.class) {
            if (cullOffFrustumStaticChests && host.isOutsideStaticBounds(tile)) {
                counters.culledStaticChests++;
                return BlockEntityCandidates.Kind.CULLED;
            }
            counters.specialRendererLookups++;
            var actual = host.specialRenderer(tile);
            var expected = tileClass == TileEntityChest.class
                    ? TileEntityChestRenderer.class : TileEntityEnderChestRenderer.class;
            if (actual == null || actual.getClass() != expected || host.isTesrMeshProvider(actual)) {
                return BlockEntityCandidates.Kind.UNKNOWN;
            }
            boolean checkedStock = false;
            boolean isStock = false;
            if (dedupeDoubleChests && tileClass == TileEntityChest.class) {
                TileEntityChest chest = (TileEntityChest) tile;
                boolean paired = chest.adjacentChestChecked && neighborCount(chest) == 1;
                TileEntityChest partner = paired ? positiveHalf(chest) : null;
                if (partner != null) {
                    if (!counters.recordOwner(partner, chest)) return BlockEntityCandidates.Kind.UNKNOWN;
                } else if (paired) {
                    if (dedupedSecondaries.containsKey(chest)) {
                        return BlockEntityCandidates.Kind.UNKNOWN;
                    }
                    counters.worldTileLookups++;
                    if (host.isValidDoubleChest(chest, world)) {
                        counters.worldTileLookups++;
                        checkedStock = true;
                        isStock = host.isStockChest(world, chest);
                        if (isStock) {
                            TileEntityChest owner = negativeHalf(chest);
                            if (owner != null) {
                                dedupedSecondaries.put(chest, owner);
                                counters.dedupedDoubleChestHalves++;
                                return BlockEntityCandidates.Kind.CULLED;
                            }
                        }
                    }
                }
            }
            if (allowCachedChest && chestCacheEnabled) {
                if (!checkedStock) {
                    counters.worldTileLookups++;
                    isStock = host.isStockChest(world, tile);
                }
                if (isStock) {
                    // VanillaModelMeshes only uses WHITE (OPAQUE, depth writes) for the base,
                    // lid and knob. The normal dispatcher still captures and draws each part.
                    return BlockEntityCandidates.Kind.OPAQUE_MODEL;
                }
                if (!host.isTileInWorld(world, tile)) {
                    return BlockEntityCandidates.Kind.UNKNOWN;
                }
            }
            return BlockEntityCandidates.Kind.MODEL;
        }
        if (host.isTerrainOnlyMachine(world, tile, classifyBackground && modelLimit == 0)) {
            return BlockEntityCandidates.Kind.TERRAIN_ONLY;
        }
        if (hostOpaqueEnabled && classifyBackground && tileClass == TileEntitySign.class
                && host.isStockSign(world, tile)) {
            return BlockEntityCandidates.Kind.HOST_OPAQUE;
        }
        return host.isOutsideStaticBounds(tile) ? BlockEntityCandidates.Kind.CULLED : BlockEntityCandidates.Kind.UNKNOWN;
    }

    boolean inspectTiles(World world, SceneCamera camera, Consumer<Predicate<TileEntity>> candidates, int modelLimit,
            boolean classifyBackground, boolean allowCachedChest, FramePathStats stats) {
        var renderer = CeleritasWorldRenderer.getInstanceOrNull();
        if (renderer == null || renderer.getWorld() != world) return false;
        dedupedSecondaries.clear();
        matchedDedupedOwners.clear();
        scanCounters.reset();
        culledStaticChests = dedupedDoubleChestHalves = specialRendererLookups = 0;
        final TileScanCounters counters = scanCounters;
        final TileClassifierHost host = new TileClassifierHost() {
            @Override
            public boolean isSectionBuilt(TileEntity tile) {
                return tile instanceof SectionBuiltBlockEntity;
            }

            @Override
            public Object specialRenderer(TileEntity tile) {
                return TileEntityRendererDispatcher.instance.getSpecialRenderer(tile);
            }

            @Override
            public boolean isTesrMeshProvider(Object tesr) {
                return tesr instanceof TesrMeshProvider;
            }

            @Override
            public boolean isStockChest(World w, TileEntity tile) {
                return stockChest(w, tile);
            }

            @Override
            public boolean isStockSign(World w, TileEntity tile) {
                return stockSign(w, tile);
            }

            @Override
            public boolean isTerrainOnlyMachine(World w, TileEntity tile, boolean backgroundOnly) {
                return machines != null && machines.terrainOnly(w, tile, backgroundOnly);
            }

            @Override
            public boolean isOutsideStaticBounds(TileEntity tile) {
                return outsideStaticBounds(renderer, tile);
            }

            @Override
            public boolean isTileInWorld(World w, TileEntity tile) {
                return w.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) == tile;
            }

            @Override
            public boolean isValidDoubleChest(TileEntityChest chest, World w) {
                return validDoubleChest(chest, w);
            }
        };
        double camX = camera.renderX(), camY = camera.renderY(), camZ = camera.renderZ();
        boolean chestCacheEnabled = AngelicaConfig.enableTESRChestCache;
        tiles.collect(candidates, modelLimit, MAX_INSPECT, tile -> classifyTile(
                tile, world, camX, camY, camZ, modelLimit, classifyBackground, allowCachedChest,
                chestCacheEnabled, HOST_OPAQUE_BACKGROUND, CULL_OFF_FRUSTUM_STATIC_CHESTS, DEDUPE_DOUBLE_CHESTS,
                host, dedupedSecondaries, counters));
        counters.verifyOwners(tiles, dedupedSecondaries);
        culledStaticChests = counters.culledStaticChests;
        dedupedDoubleChestHalves = counters.dedupedDoubleChestHalves;
        specialRendererLookups = counters.specialRendererLookups;
        if (stats != null) stats.tiles(tiles);
        return tiles.complete();
    }

    private static boolean stockSign(World world, TileEntity tile) {
        if (world.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) != tile) return false;
        var block = world.getBlock(tile.xCoord, tile.yCoord, tile.zCoord);
        if (block != tile.getBlockType() || (block != Blocks.standing_sign && block != Blocks.wall_sign)) return false;
        var actual = TileEntityRendererDispatcher.instance.getSpecialRenderer(tile);
        return actual != null && actual.getClass() == TileEntitySignRenderer.class && !(actual instanceof TesrMeshProvider);
    }

    private static boolean stockChest(World world, TileEntity tile) {
        if (world.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) != tile) return false;
        var block = world.getBlock(tile.xCoord, tile.yCoord, tile.zCoord);
        if (block != tile.getBlockType()) return false;
        return tile.getClass() == TileEntityChest.class ? block == Blocks.chest || block == Blocks.trapped_chest
                : tile.getClass() == TileEntityEnderChest.class && block == Blocks.ender_chest;
    }

    // Section-gated Angelica can accept the whole section without testing individual boxes.
    // Global entries instead use the cached AABB. Require rejection by both paths.
    private static boolean outsideStaticBounds(CeleritasWorldRenderer renderer, TileEntity tile) {
        var view = renderer.getLastViewport();
        if (view == null || !(tile instanceof ITileEntityBoundingBoxCache cache)
                || cache.angelica$boundsClass() != TileEntityRenderBoundsRegistry.STATIC) return false;
        // Viewport's int overload takes a center and half extents. Use the double min/max overload.
        double x = tile.xCoord & ~15, y = tile.yCoord & ~15, z = tile.zCoord & ~15;
        if (view.isBoxVisible(x, y, z, x + 16, y + 16, z + 16)) return false;
        var box = cache.angelica$getCachedRenderBoundingBox();
        return !TileEntityRenderBoundsRegistry.isInfiniteExtentsBox(box)
                && box.minX <= box.maxX && box.minY <= box.maxY && box.minZ <= box.maxZ
                && !inView(renderer, box);
    }

    int culledStaticChests() { return culledStaticChests; }
    int dedupedDoubleChestHalves() { return dedupedDoubleChestHalves; }
    int specialRendererLookups() { return specialRendererLookups; }
    boolean hasOpaqueTileModels() { return tiles.opaqueModels() != 0; }
    boolean hasHostOpaqueTiles() { return tiles.hostOpaque() != 0; }
    // Large lists may exceed the later capture budget as well. Even a submitted
    // model with matching depth cannot certify the color of an untracked neighbor.
    boolean requiresHostTileProof() { return hasHostOpaqueTiles() || tiles.opaqueModels() > LIMIT; }
    boolean canStageTiles() { return tiles.stageable(); }
    boolean needsBlockEntityBackground() { return tiles.needsBackground(); }

    void capture(World world, Object viewer, SceneCamera camera, float tick, WorldEntityCapture cache) {
        var renderer = CeleritasWorldRenderer.getInstanceOrNull();
        if (renderer == null || !tiles.stageable() || world.loadedEntityList.size() - 1 > LIMIT) return;
        for (Object owner : world.loadedEntityList) {
            if (owner == viewer) continue;
            Batch batch;
            // GTNH can wrap these renderers. Require the actual model, texture and layer proof below.
            if (owner.getClass() == EntityPig.class && !((EntityPig) owner).getSaddled()) batch = pigs;
            else if (owner.getClass() == EntityCow.class) batch = cows;
            else if (EXTENDED && owner.getClass() == EntitySheep.class && ((EntitySheep) owner).getSheared()
                    && vanillaRenderer((EntitySheep) owner, RenderSheep.class)) batch = sheep;
            else if (EXTENDED && owner.getClass() == EntityChicken.class
                    && vanillaRenderer((EntityChicken) owner, RenderChicken.class)) batch = chickens;
            else return;
            EntityAnimal p = (EntityAnimal) owner;
            if (p.isChild() || p.getLeashed() || p.getArrowCountInEntity() != 0 || p.isRiding()
                    || p.riddenByEntity != null || p.isInvisible() || p.isDead
                    || p.deathTime != 0 || p.hasCustomNameTag() || p.hurtTime != 0 || p.isBurning()
                    || !p.getActivePotionEffects().isEmpty() || p.ticksExisted == 0 || p.worldObj != world
                    || !p.isInRangeToRender3d(camera.renderX(), camera.renderY(), camera.renderZ())
                    || !renderer.isEntityVisible(p) || (!p.ignoreFrustumCheck && !inView(renderer, p.boundingBox))) return;
            Entry e = add(owner, batch);
            animals++;
            var model = batch.model;
            var parts = batch.parts;
            expectedParts += parts.length;
            float body = yaw(p.prevRenderYawOffset, p.renderYawOffset, tick);
            float head = yaw(p.prevRotationYawHead, p.rotationYawHead, tick);
            float swing = p.limbSwing - p.limbSwingAmount * (1 - tick);
            float amount = p.prevLimbSwingAmount + (p.limbSwingAmount - p.prevLimbSwingAmount) * tick;
            float pitch = p.prevRotationPitch + (p.rotationPitch - p.prevRotationPitch) * tick;
            amount = Math.min(1, amount);
            model.isChild = false;
            model.setLivingAnimations(p, swing, amount, tick);
            model.setRotationAngles(swing, amount, animationTime(p, tick), head - body, pitch, SCALE, p);
            var root = e.root.translation(
                    (float) (p.lastTickPosX + (p.posX - p.lastTickPosX) * tick - camera.originX()),
                    (float) (p.lastTickPosY + (p.posY - p.lastTickPosY) * tick),
                    (float) (p.lastTickPosZ + (p.posZ - p.lastTickPosZ) * tick - camera.originZ()))
                    .rotateY((float) Math.toRadians(180 - body)).scale(-1, -1, 1).translate(0, -1.5078125f, 0);
            for (int i = 0; i < parts.length; i++) {
                var part = parts[i];
                e.meshes[i] = cache.modelGeometry(part, SCALE);
                e.poses[i].set(root).translate(part.rotationPointX * SCALE, part.rotationPointY * SCALE,
                        part.rotationPointZ * SCALE).rotateZYX(part.rotateAngleZ, part.rotateAngleY, part.rotateAngleX);
            }
        }
        for (TileEntity owner : tiles.models()) {
            Batch batch;
            float lid;
            TileEntityChest partner = null;
            if (owner.getClass() == TileEntityChest.class) {
                TileEntityChest c = (TileEntityChest) owner;
                if (!c.adjacentChestChecked) return;
                int neighbors = neighborCount(c);
                if (neighbors != 0) {
                    if (!EXTENDED || neighbors != 1 || !validDoubleChest(c, world)) return;
                    // Only the negative-axis owner draws. Match both halves by identity in either list order.
                    boolean secondary = c.adjacentChestXNeg != null || c.adjacentChestZNeg != null;
                    partner = positiveHalf(c);
                    if (!matchDoubleChestHalf(c, partner, secondary, halves, dedupedSecondaries,
                            matchedDedupedOwners)) return;
                    if (secondary) continue;
                }
                if (c.getBlockType() == Blocks.chest) batch = neighbors == 0 ? normal : largeNormal;
                else if (c.getBlockType() == Blocks.trapped_chest) batch = neighbors == 0 ? trapped : largeTrapped;
                else return;
                lid = lidRotation(c.prevLidAngle, c.lidAngle, tick);
            } else if (owner.getClass() == TileEntityEnderChest.class) {
                TileEntityEnderChest c = (TileEntityEnderChest) owner;
                if (c.getBlockType() != Blocks.ender_chest) return;
                batch = ender;
                lid = lidRotation(c.field_145975_i, c.field_145972_a, tick);
            } else return;
            TileEntity c = owner;
            if (c.isInvalid() || c.getWorldObj() != world || world.getTileEntity(c.xCoord, c.yCoord, c.zCoord) != c) return;
            int facing = c.getBlockMetadata();
            if (facing < 2 || facing > 5) return;
            boolean visible = inView(renderer, c.getRenderBoundingBox())
                    || (partner != null && inView(renderer, partner.getRenderBoundingBox()));
            if (!visible) continue;
            Entry e = add(c, batch);
            boxes++;
            e.lid = lid;
            int angle = switch (facing) { case 2 -> 180; case 3 -> 0; case 4 -> 90; default -> -90; };
            e.root.translation(c.xCoord - camera.originX() + 0.5f, c.yCoord + 0.5f, c.zCoord - camera.originZ() + 0.5f)
                    .scale(1, -1, -1);
            boolean large = batch == largeNormal || batch == largeTrapped;
            if (large && facing == 2) e.root.translate(1, 0, 0);
            if (large && facing == 5) e.root.translate(0, 0, -1);
            e.root.rotateY((float) Math.toRadians(angle)).translate(-0.5f, -0.5f, -0.5f);
            e.chest = large ? largeBox : box;
            if (large) e.partner = partner;
            e.meshes[0] = cache.modelGeometry(e.chest.chestBelow, SCALE);
            e.meshes[1] = cache.modelGeometry(e.chest.chestLid, SCALE);
            e.meshes[2] = cache.modelGeometry(e.chest.chestKnob, SCALE);
        }
        complete = halves.isEmpty() && matchedDedupedOwners.size() == dedupedSecondaries.size()
                && owners.size() == animals + boxes && (tiles.machines() || !owners.isEmpty());
    }

    static boolean matchDoubleChestHalf(
            TileEntityChest c,
            TileEntityChest positivePartner,
            boolean secondary,
            IdentityHashMap<TileEntityChest, Boolean> halves,
            IdentityHashMap<TileEntityChest, TileEntityChest> dedupedSecondaries,
            IdentityHashMap<TileEntityChest, Boolean> matchedDedupedOwners) {
        TileEntityChest key = secondary ? c : positivePartner;
        if (!secondary && dedupedSecondaries.get(key) == c) {
            return !halves.containsKey(key) && matchedDedupedOwners.put(c, Boolean.TRUE) == null;
        }
        Boolean previous = halves.remove(key);
        if (previous == null) {
            halves.put(key, secondary);
            return true;
        }
        return previous != secondary;
    }

    private static int neighborCount(TileEntityChest c) {
        return (c.adjacentChestXNeg == null ? 0 : 1) + (c.adjacentChestXPos == null ? 0 : 1)
                + (c.adjacentChestZNeg == null ? 0 : 1) + (c.adjacentChestZPos == null ? 0 : 1);
    }

    static boolean validDoubleChest(TileEntityChest c, World world) {
        int dx = c.adjacentChestXNeg != null ? -1 : c.adjacentChestXPos != null ? 1 : 0;
        int dz = c.adjacentChestZNeg != null ? -1 : c.adjacentChestZPos != null ? 1 : 0;
        TileEntityChest other = dx < 0 ? c.adjacentChestXNeg : dx > 0 ? c.adjacentChestXPos
                : dz < 0 ? c.adjacentChestZNeg : c.adjacentChestZPos;
        if (other == null || other.getClass() != TileEntityChest.class || !other.adjacentChestChecked
                || neighborCount(other) != 1 || c.isInvalid() || other.isInvalid()
                || c.getWorldObj() != world || other.getWorldObj() != world
                || world.getTileEntity(c.xCoord, c.yCoord, c.zCoord) != c
                || world.getTileEntity(c.xCoord + dx, c.yCoord, c.zCoord + dz) != other
                || other.getBlockType() != c.getBlockType() || other.getBlockMetadata() != c.getBlockMetadata()) return false;
        int facing = c.getBlockMetadata();
        if (dx != 0) return (facing == 2 || facing == 3)
                && (dx < 0 ? other.adjacentChestXPos : other.adjacentChestXNeg) == c;
        return (facing == 4 || facing == 5) && (dz < 0 ? other.adjacentChestZPos : other.adjacentChestZNeg) == c;
    }

    static boolean canStageSubset(boolean complete, boolean unexpectedCallback) {
        return complete && !unexpectedCallback;
    }

    static boolean finishValid(boolean unexpectedCallback, boolean allEntriesVerified) {
        return !unexpectedCallback && allEntriesVerified;
    }

    boolean stage(WorldEntityCapture entities, ChestScene chests, SceneCamera camera) {
        if (!canStageSubset(complete, unexpectedCallback)) return false;
        for (var item : owners.entrySet()) {
            var b = item.getValue().batch;
            if (verifiedPartners.get(item.getKey()) != item.getValue().partner) return false;
            if (verified.get(item.getKey()) != b || !b.layer.ready() || b.id <= 0) return false;
        }
        boolean success = false;
        try {
            for (var item : owners.entrySet()) {
                var owner = item.getKey();
                var e = item.getValue();
                if (e.batch.model != null) {
                    for (int i = 0; i < e.batch.parts.length; i++) {
                        if (e.meshes[i] == null || !entities.captureEarlyPart(owner, e.batch.id, e.meshes[i],
                                e.poses[i], camera)) return false;
                    }
                } else {
                    e.chest.chestLid.rotateAngleX = e.lid;
                    if (!chests.capture((TileEntity) owner, e.chest, e.batch.id, e.root, camera.originX(), camera.originZ())) return false;
                }
            }
            success = true;
            return true;
        } finally {
            if (!success) {
                entities.discardCapture();
                chests.discardCapture();
            }
        }
    }

    boolean machineScene() { return tiles.machines(); }
    boolean published(int entityParts, int chestParts) {
        return completePublication(expectedParts, boxes, entityParts, chestParts);
    }

    static boolean completePublication(int expectedParts, int boxes, int entityParts, int chestParts) {
        return entityParts == expectedParts && chestParts == boxes * 3;
    }

    boolean owns(Object owner) { return owners.containsKey(owner); }
    void clearLayers() { for (Batch b : batches) b.layer.approve(false); }
    void invalidate() {
        verified.clear();
        verifiedPartners.clear();
    }

    private static TileEntityChest positiveHalf(TileEntityChest c) {
        return c.adjacentChestXPos != null ? c.adjacentChestXPos : c.adjacentChestZPos;
    }

    static float yaw(float previous, float current, float tick) {
        return previous + MathHelper.wrapAngleTo180_float(current - previous) * tick;
    }

    static float lidRotation(float previous, float current, float tick) {
        float closed = 1 - (previous + (current - previous) * tick);
        return -(1 - closed * closed * closed) * (float) Math.PI / 2;
    }

    void observe(Object owner, Matrix4fc pose, CapturedEntityGeometry geometry, int id, EntitySurface state) {
        Entry e = owners.get(owner);
        if (e == null) {
            if (complete) unexpectedCallback = true;
            return;
        }
        if (e.batch.model == null) return;
        e.draws++;
        e.material &= id == e.batch.id && !state.blended() && state.alphaReference() == 26;
        for (int i = 0; i < e.batch.parts.length; i++) {
            if ((e.matches & (1 << i)) == 0 && geometry.equals(e.meshes[i]) && e.poses[i].equals(pose, EPSILON)) {
                e.matches |= 1 << i;
                return;
            }
        }
    }

    void observeChest(Object owner, Matrix4fc pose, ModelChest actual, WorldEntityCapture cache, int id) {
        Entry e = owners.get(owner);
        if (e == null) {
            if (complete) unexpectedCallback = true;
            return;
        }
        if (e.batch.model != null) return;
        e.draws++;
        e.material &= id == e.batch.id;
        if (e.root.equals(pose, EPSILON) && Math.abs(actual.chestLid.rotateAngleX - e.lid) <= EPSILON
                && e.meshes[0] != null && e.meshes[0].equals(cache.modelGeometry(actual.chestBelow, SCALE))
                && e.meshes[1] != null && e.meshes[1].equals(cache.modelGeometry(actual.chestLid, SCALE))
                && e.meshes[2] != null && e.meshes[2].equals(cache.modelGeometry(actual.chestKnob, SCALE))) e.matches++;
    }

    void finish() {
        invalidate();
        clearLayers();
        if (!complete) {
            reset();
            return;
        }
        boolean valid = finishValid(unexpectedCallback, true);
        if (unexpectedCallback) chestSamples.unexpected++;
        for (var item : owners.entrySet()) {
            Entry e = item.getValue();
            boolean animal = e.batch.model != null;
            int parts = e.batch.parts.length;
            boolean exact = animal ? e.draws == parts && e.matches == (1 << parts) - 1
                    : e.draws == 1 && e.matches == 1;
            (animal ? animalSamples : chestSamples).record(true, e.draws, exact, e.batch.id > 0, e.material);
            if (exact && e.material && e.batch.id > 0) {
                verified.put(item.getKey(), e.batch);
                if (e.partner != null) verifiedPartners.put((TileEntityChest) item.getKey(), e.partner);
            } else valid = false;
        }
        if (!valid) invalidate();
        for (Batch b : batches) b.layer.approve(valid && b.count != 0);
        if (++frames % 120 == 0) {
            RemixClient.LOG.info("Early pose probe animals={} chests={} dispatched={} unresolved={}",
                    animalSamples, chestSamples, dispatched, unresolved);
        }
        reset();
    }
}
