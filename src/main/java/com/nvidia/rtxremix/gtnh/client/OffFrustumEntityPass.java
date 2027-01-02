package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.glsm.GLSMQueries;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.core.EntitySweepPlanner;
import com.nvidia.rtxremix.core.FirstPersonShadowModelPlacement;
import com.nvidia.rtxremix.core.FirstPersonShadowModelPlacement.Box;
import com.nvidia.rtxremix.core.FirstPersonShadowModelPlacement.LightConstraint;
import com.nvidia.rtxremix.core.FirstPersonShadowModelPlacement.Vec3d;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.mixin.TileEntityBeaconAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.EntityFX;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.EntityWeatherEffect;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityBeacon;
import net.minecraft.tileentity.TileEntityEnchantmentTable;
import net.minecraft.tileentity.TileEntityMobSpawner;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.world.World;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.client.MinecraftForgeClient;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_BLEND;
import static org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11.GL_CURRENT_BIT;
import static org.lwjgl.opengl.GL11.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11.GL_ENABLE_BIT;
import static org.lwjgl.opengl.GL11.GL_GREATER;
import static org.lwjgl.opengl.GL11.GL_LIGHTING_BIT;
import static org.lwjgl.opengl.GL11.GL_MODELVIEW;
import static org.lwjgl.opengl.GL11.GL_MODELVIEW_STACK_DEPTH;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_BIT;
import static org.lwjgl.opengl.GL30C.GL_RASTERIZER_DISCARD;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Sweeps nearby off-frustum entities, chests, and the hidden first-person local
 * player body into RTX Remix so shadows and reflections never vanish when
 * looking away, aligned with NVIDIA {@code RemixEntityPass#captureOffFrustum}
 * and {@code FirstPersonShadowModelPlacement} ({@code aca09afafe}).
 *
 * <p>1.7.10 entity renderers issue OpenGL commands directly; this pass executes
 * under hardware {@code GL_RASTERIZER_DISCARD} plus {@code captureOnly}
 * suppression in {@link RemixClient} so zero host framebuffer writes and zero
 * Angelica batch emissions occur.</p>
 */
@Lwjgl3Aware
final class OffFrustumEntityPass {
    static final int FIRST_PERSON_PLAYER_CATEGORIES =
            InstanceCategoryBit.THIRD_PERSON_PLAYER_MODEL | InstanceCategoryBit.THIRD_PERSON_PLAYER_BODY;

    static final int DEFAULT_ENTITY_BUDGET = Math.max(8, Math.min(EntitySweepPlanner.DEFAULT_MAX_ENTITIES,
            Integer.getInteger("rtxremix.gtnh.offFrustumEntityBudget", 64)));
    static final double DEFAULT_ENTITY_RANGE = Math.max(16.0, Math.min(128.0,
            Integer.getInteger("rtxremix.gtnh.offFrustumEntityRange", 64)));
    static final double DEFAULT_CHEST_RANGE = 48.0;
    static final int DEFAULT_CHEST_BUDGET = 64;
    static final double DEFAULT_BEACON_RANGE = 128.0;
    static final int DEFAULT_BEACON_BUDGET = 16;
    static final double DEFAULT_TESR_RANGE = 48.0;
    static final int DEFAULT_TESR_BUDGET = 24;

    private final EntitySweepPlanner<Entity> planner;
    private final EntitySweepPlanner<TileEntityBeacon> beaconPlanner = new EntitySweepPlanner<>(DEFAULT_BEACON_BUDGET);
    private final EntitySweepPlanner<TileEntity> tesrPlanner = new EntitySweepPlanner<>(DEFAULT_TESR_BUDGET);
    private final FirstPersonShadowModelPlacement shadowPlacement = new FirstPersonShadowModelPlacement();
    private final Set<Class<?>> quarantinedClasses = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ArrayList<Box> collisionScratch = new ArrayList<>(16);
    private final boolean captureEntities;
    private final boolean captureFirstPersonPlayer;
    private final double maxEntityRangeSq;
    private long lastFrameNanos;
    private int lastOffFrustumEntities;
    private int lastOffFrustumChests;
    private int lastOffFrustumBeacons;
    private int lastOffFrustumTesrs;
    private boolean lastFirstPersonPlayerCaptured;
    private boolean loggedSweep;
    private WeakReference<Object> lastSkinTexture;
    private int lastSkinId;
    private int lastEarlyEntityScans;
    private int lastEarlyTileScans;
    private int lastChestCaptureCalls;

    OffFrustumEntityPass(boolean captureEntities, boolean captureFirstPersonPlayer) {
        this(captureEntities, captureFirstPersonPlayer, DEFAULT_ENTITY_BUDGET, DEFAULT_ENTITY_RANGE);
    }

    OffFrustumEntityPass(boolean captureEntities, boolean captureFirstPersonPlayer, int budget, double rangeBlocks) {
        this.captureEntities = captureEntities;
        this.captureFirstPersonPlayer = captureFirstPersonPlayer;
        this.planner = new EntitySweepPlanner<>(Math.max(1, budget));
        this.maxEntityRangeSq = rangeBlocks * rangeBlocks;
    }

    void resetWorld() {
        shadowPlacement.clear();
        lastFrameNanos = 0L;
        lastOffFrustumEntities = 0;
        lastOffFrustumChests = 0;
        lastOffFrustumBeacons = 0;
        lastOffFrustumTesrs = 0;
        lastFirstPersonPlayerCaptured = false;
        lastSkinTexture = null;
        lastSkinId = 0;
        lastEarlyEntityScans = 0;
        lastEarlyTileScans = 0;
        lastChestCaptureCalls = 0;
    }

    /**
     * Pure eligibility check for the early player-only shadow stage.
     * Excludes hurt/death flash frames because MC 1.7.10 RendererLivingEntity.doRender
     * disables GL_TEXTURE_2D and renders mainModel a second time, which guarantees
     * EarlyPlayerShadow rejection and forces a same-frame late rescan.
     */
    static boolean isPlayerEligibleForEarlyShadow(boolean captureFirstPersonPlayer, boolean hasWorld,
            boolean sameWorld, boolean dead, boolean invisible, boolean sleeping, boolean hurtOrDying,
            int ticksExisted, boolean isViewEntity, int thirdPersonView, boolean managerMatches,
            boolean seenInFrustum, boolean quarantined, boolean hasRendererModel) {
        return captureFirstPersonPlayer && hasWorld && sameWorld && !dead && !invisible && !sleeping
                && !hurtOrDying && ticksExisted != 0 && isViewEntity && thirdPersonView == 0
                && managerMatches && !seenInFrustum && !quarantined && hasRendererModel;
    }

    // Invalidation and a new upload can both happen between two early passes.
    void invalidateShadowSkin(int textureId) {
        if (textureId != lastSkinId) return;
        lastSkinTexture = null;
        lastSkinId = 0;
    }

    /**
     * Guards against GL texture ID reuse when a skin texture object is replaced without
     * invalidating {@link WorldEntityCapture}'s GL-ID-keyed texture cache.
     */
    boolean acceptShadowSkinIdentity(Object textureObj, int skinId, boolean cachedInEntities) {
        if (textureObj == null || skinId <= 0 || !cachedInEntities) {
            lastSkinTexture = null;
            lastSkinId = 0;
            return false;
        }
        if (lastSkinId == skinId) {
            Object previous = lastSkinTexture == null ? null : lastSkinTexture.get();
            if (previous != textureObj) return false;
            return true;
        }
        lastSkinTexture = new WeakReference<>(textureObj);
        lastSkinId = skinId;
        return true;
    }

    /**
     * Run the existing hidden-player pass before Angelica rasterizes terrain. Only borrow a dispatcher
     * already initialized for this world and player. Reproduce RenderGlobal's current camera rather than
     * subtracting last frame's render origin from a moving player.
     */
    int stagePlayerShadow(Minecraft game, float partialTicks, SceneCamera camera,
            WorldEntityCapture entities, ChestScene chests, IntPredicate ownsEntityLight,
            List<LightConstraint> lights) {
        lastEarlyEntityScans = 0;
        lastEarlyTileScans = 0;
        lastChestCaptureCalls = 0;
        if (game == null || camera == null || entities == null
                || game.gameSettings == null || game.getTextureManager() == null) return 0;
        var player = game.thePlayer;
        var manager = RenderManager.instance;
        boolean hasWorld = game.theWorld != null;
        boolean managerMatches = manager != null && manager.worldObj == game.theWorld
                && manager.livingPlayer == player && manager.options == game.gameSettings
                && manager.renderEngine == game.getTextureManager()
                && manager.getFontRenderer() == game.fontRenderer;
        RenderPlayer renderer = player != null && managerMatches
                && manager.getEntityRenderObject(player) instanceof RenderPlayer r ? r : null;
        if (!isPlayerEligibleForEarlyShadow(captureFirstPersonPlayer, hasWorld,
                player != null && player.worldObj == game.theWorld,
                player != null && player.isDead,
                player != null && player.isInvisible(),
                player != null && player.isPlayerSleeping(),
                player != null && (player.hurtTime > 0 || player.deathTime > 0),
                player == null ? 0 : player.ticksExisted,
                player != null && game.renderViewEntity == player,
                game.gameSettings.thirdPersonView,
                managerMatches,
                player != null && entities.wasSeenInFrustum(player),
                player != null && quarantinedClasses.contains(player.getClass()),
                renderer != null && renderer.modelBipedMain != null)) return 0;
        var location = player.getLocationSkin();
        if (location == null || !(game.getTextureManager().getTexture(location) instanceof SimpleTexture skinTexture)) {
            return 0;
        }
        int skin = EarlyEntityProbe.texture(location);
        if (!acceptShadowSkinIdentity(skinTexture, skin, entities.hasShadowSkin(skin))) {
            return 0; // first upload, reload, or replaced texture under a reused GL ID uses the late path
        }

        var proof = new EarlyPlayerShadow(player, renderer.modelBipedMain, skin);
        int previousPass = MinecraftForgeClient.getRenderPass();
        double x = RenderManager.renderPosX, y = RenderManager.renderPosY, z = RenderManager.renderPosZ;
        double vx = manager.viewerPosX, vy = manager.viewerPosY, vz = manager.viewerPosZ;
        float yaw = manager.playerViewY, pitch = manager.playerViewX;
        var pointed = manager.field_147941_i;
        long prevFrameNanos = lastFrameNanos;
        boolean committed = false;
        try {
            manager.cacheActiveRenderInfo(game.theWorld, game.getTextureManager(), game.fontRenderer, player,
                    game.pointedEntity, game.gameSettings, partialTicks);
            if (manager.viewerPosX != camera.renderX() || manager.viewerPosY != camera.renderY()
                    || manager.viewerPosZ != camera.renderZ()) return 0;
            RenderManager.renderPosX = manager.viewerPosX;
            RenderManager.renderPosY = manager.viewerPosY;
            RenderManager.renderPosZ = manager.viewerPosZ;
            ForgeHooksClient.setRenderPass(0);
            entities.observeEarlyShadow(proof);
            sweep(game, partialTicks, camera, entities, chests, ownsEntityLight, lights);
            int staged = lastFirstPersonPlayerCaptured ? proof.expectedParts() : 0;
            if (staged > 0) {
                committed = true;
                return staged;
            }
            return 0;
        } finally {
            entities.observeEarlyShadow(null);
            RenderManager.renderPosX = x;
            RenderManager.renderPosY = y;
            RenderManager.renderPosZ = z;
            manager.viewerPosX = vx;
            manager.viewerPosY = vy;
            manager.viewerPosZ = vz;
            manager.playerViewY = yaw;
            manager.playerViewX = pitch;
            manager.field_147941_i = pointed;
            ForgeHooksClient.setRenderPass(previousPass);
            if (!committed) {
                lastFrameNanos = prevFrameNanos;
                lastFirstPersonPlayerCaptured = false;
                lastOffFrustumChests = 0;
            }
        }
    }

    void sweep(Minecraft game, float partialTicks, SceneCamera camera,
            WorldEntityCapture worldEntities, ChestScene chests,
            IntPredicate ownsEntityLight, List<LightConstraint> firstPersonLights) {
        lastOffFrustumEntities = 0;
        lastOffFrustumChests = 0;
        lastOffFrustumBeacons = 0;
        lastOffFrustumTesrs = 0;
        lastFirstPersonPlayerCaptured = false;
        lastEarlyEntityScans = 0;
        lastEarlyTileScans = 0;
        lastChestCaptureCalls = 0;

        World world = game.theWorld;
        if (world == null || worldEntities == null) return;

        boolean early = worldEntities.earlyShadow() != null;
        Entity localPlayer = game.thePlayer;
        boolean wantsLocalPlayer;
        int candidates = 0;
        int beaconCandidates = 0;
        int tesrCandidates = 0;
        if (early) {
            // Early player-only staging must not mutate chests or walk full planner heaps.
            // Short-circuit on the first off-frustum blocker and leave the entire frame for late sweep.
            if (RenderManager.instance == null || RenderManager.instance.renderEngine == null) return;
            wantsLocalPlayer = wantsLocalPlayer(game, localPlayer, worldEntities);
            if (!wantsLocalPlayer) {
                lastOffFrustumChests = 0;
                return;
            }
            if (captureEntities) {
                if (hasEarlyEntityBlocker(world, camera, localPlayer, game.gameSettings.thirdPersonView,
                        worldEntities, ownsEntityLight)
                        || hasEarlyTileBlocker(world, camera, worldEntities)) {
                    lastOffFrustumChests = 0;
                    return;
                }
                if (chests != null) {
                    lastChestCaptureCalls++;
                    lastOffFrustumChests = chests.captureOffFrustumChests(
                            world, camera, partialTicks, DEFAULT_CHEST_RANGE, DEFAULT_CHEST_BUDGET);
                    if (lastOffFrustumChests > 0) {
                        lastOffFrustumChests = 0;
                        return;
                    }
                }
            }
            if (!canStagePlayerOnly(wantsLocalPlayer, 0, lastOffFrustumChests, 0, 0)) {
                lastOffFrustumChests = 0;
                return;
            }
        } else {
            // Pure-math off-frustum chests need no OpenGL dispatch at all.
            if (captureEntities && chests != null) {
                lastChestCaptureCalls++;
                lastOffFrustumChests = chests.captureOffFrustumChests(
                        world, camera, partialTicks, DEFAULT_CHEST_RANGE, DEFAULT_CHEST_BUDGET);
            }

            // Guard against the very first frame after a server reconnect before RenderManager caches renderEngine.
            if (RenderManager.instance == null || RenderManager.instance.renderEngine == null) return;

            wantsLocalPlayer = wantsLocalPlayer(game, localPlayer, worldEntities);

            if (captureEntities && planner.begin(0)) {
                double eyeX = camera.eyeX();
                double eyeY = camera.eyeY();
                double eyeZ = camera.eyeZ();
                List<?> loaded = world.loadedEntityList;
                for (int i = 0, n = loaded.size(); i < n; i++) {
                    Object entry = loaded.get(i);
                    if (!(entry instanceof Entity entity)) continue;
                    if (entity == localPlayer && game.gameSettings.thirdPersonView == 0) continue;
                    if (!isSweepCandidate(entity, world, worldEntities)) continue;
                    double dx = entity.posX - eyeX;
                    double dy = entity.posY - eyeY;
                    double dz = entity.posZ - eyeZ;
                    double distSq = dx * dx + dy * dy + dz * dz;
                    boolean ownsLight = ownsEntityLight != null && ownsEntityLight.test(entity.getEntityId());
                    planner.offer(entity, distSq, maxEntityRangeSq, ownsLight);
                }
                candidates = planner.size();
            }

            if (captureEntities && beaconPlanner.begin(0) && tesrPlanner.begin(0)) {
                double eyeX = camera.eyeX();
                double eyeY = camera.eyeY();
                double eyeZ = camera.eyeZ();
                double maxBeaconRangeSq = DEFAULT_BEACON_RANGE * DEFAULT_BEACON_RANGE;
                double maxTesrRangeSq = DEFAULT_TESR_RANGE * DEFAULT_TESR_RANGE;
                List<?> loadedTiles = world.loadedTileEntityList;
                for (int i = 0, n = loadedTiles.size(); i < n; i++) {
                    Object entry = loadedTiles.get(i);
                    if (!(entry instanceof TileEntity tile) || tile.isInvalid() || tile.getWorldObj() != world) {
                        continue;
                    }
                    if (worldEntities.wasSeenInFrustum(tile)) continue;
                    if (quarantinedClasses.contains(tile.getClass())) continue;
                    if (tile instanceof TileEntityBeacon beacon) {
                        if (!((TileEntityBeaconAccessor) beacon).remixGtnh$isComplete()) continue;
                        double dx = (beacon.xCoord + 0.5) - eyeX;
                        double dz = (beacon.zCoord + 0.5) - eyeZ;
                        beaconPlanner.offer(beacon, dx * dx + dz * dz, maxBeaconRangeSq, true);
                    } else if (isHighValueOffFrustumTesr(tile)) {
                        double dx = (tile.xCoord + 0.5) - eyeX;
                        double dy = (tile.yCoord + 0.5) - eyeY;
                        double dz = (tile.zCoord + 0.5) - eyeZ;
                        tesrPlanner.offer(tile, dx * dx + dy * dy + dz * dz, maxTesrRangeSq, false);
                    }
                }
                beaconCandidates = beaconPlanner.size();
                tesrCandidates = tesrPlanner.size();
            }

            if (!wantsLocalPlayer && candidates == 0 && beaconCandidates == 0 && tesrCandidates == 0) {
                shadowPlacement.clear();
                planner.clear();
                beaconPlanner.clear();
                tesrPlanner.clear();
                return;
            }
        }

        long now = System.nanoTime();
        float dtSeconds = lastFrameNanos == 0L ? (1f / 60f) : (float) ((now - lastFrameNanos) * 1.0e-9);
        lastFrameNanos = now;

        Vec3d playerOffset = Vec3d.ZERO;
        if (wantsLocalPlayer) {
            playerOffset = resolveLocalPlayerOffset(world, camera, localPlayer, firstPersonLights, dtSeconds);
        } else {
            shadowPlacement.clear();
        }

        boolean prevRasterDiscard = glIsEnabled(GL_RASTERIZER_DISCARD);
        boolean rMask, gMask, bMask, aMask;
        try (var stack = MemoryStack.stackPush()) {
            var colorMask = stack.malloc(4);
            glGetBooleanv(GL_COLOR_WRITEMASK, colorMask);
            rMask = colorMask.get(0) != 0;
            gMask = colorMask.get(1) != 0;
            bMask = colorMask.get(2) != 0;
            aMask = colorMask.get(3) != 0;
        }

        GL11.glPushAttrib(GL_ENABLE_BIT | GL_COLOR_BUFFER_BIT | GL_CURRENT_BIT | GL_LIGHTING_BIT | GL_TEXTURE_BIT
                | (early ? GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_TRANSFORM_BIT | GL11.GL_POLYGON_BIT : 0));
        GL11.glMatrixMode(GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            // Hardware discard blocks all host framebuffer & depth writes while keeping
            // GL_DEPTH_WRITEMASK=true so WorldEntityCapture's surface check accepts opaque parts.
            glEnable(GL_RASTERIZER_DISCARD);
            GL11.glColorMask(false, false, false, false);
            GL11.glEnable(GL_TEXTURE_2D);
            GL11.glEnable(GL_DEPTH_TEST);
            if (early) {
                GL11.glDepthMask(true);
                GL11.glDepthFunc(GL11.GL_LEQUAL);
            }
            GL11.glDisable(GL_BLEND);
            GL11.glEnable(GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL_GREATER, 0.1f);
            GL11.glColor4f(1f, 1f, 1f, 1f);

            if (wantsLocalPlayer) {
                lastFirstPersonPlayerCaptured = dispatchCaptureOnly(
                        localPlayer, partialTicks,
                        playerOffset.x(), playerOffset.y(), playerOffset.z(),
                        FIRST_PERSON_PLAYER_CATEGORIES, worldEntities);
            }
            for (int i = 0; i < candidates; i++) {
                Entity entity = planner.get(i);
                if (dispatchCaptureOnly(entity, partialTicks, 0.0, 0.0, 0.0, 0, worldEntities)) {
                    lastOffFrustumEntities++;
                }
            }
            for (int i = 0; i < beaconCandidates; i++) {
                TileEntityBeacon beacon = beaconPlanner.get(i);
                if (dispatchTesrCaptureOnly(beacon, partialTicks, worldEntities)) {
                    lastOffFrustumBeacons++;
                }
            }
            for (int i = 0; i < tesrCandidates; i++) {
                TileEntity tile = tesrPlanner.get(i);
                if (dispatchTesrCaptureOnly(tile, partialTicks, worldEntities)) {
                    lastOffFrustumTesrs++;
                }
            }
        } finally {
            planner.clear();
            beaconPlanner.clear();
            tesrPlanner.clear();
            worldEntities.endOffFrustumCapture();
            GL11.glMatrixMode(GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glPopAttrib();
            GL11.glColorMask(rMask, gMask, bMask, aMask);
            if (!prevRasterDiscard) glDisable(GL_RASTERIZER_DISCARD);
        }

        if (!loggedSweep && (lastOffFrustumEntities > 0 || lastOffFrustumChests > 0
                || lastOffFrustumBeacons > 0 || lastFirstPersonPlayerCaptured)) {
            RemixClient.LOG.info("RTX Remix off-frustum sweep active (entities={}, chests={}, beacons={}, firstPersonShadow={}).",
                    lastOffFrustumEntities, lastOffFrustumChests, lastOffFrustumBeacons, lastFirstPersonPlayerCaptured);
            loggedSweep = true;
        }
    }

    static boolean canStagePlayerOnly(boolean player, int entities, int chests, int beacons, int tesrs) {
        return player && entities == 0 && chests == 0 && beacons == 0 && tesrs == 0;
    }

    private boolean wantsLocalPlayer(Minecraft game, Entity localPlayer, WorldEntityCapture worldEntities) {
        return captureFirstPersonPlayer
                && localPlayer != null
                && game.gameSettings != null
                && game.renderViewEntity == localPlayer
                && game.gameSettings.thirdPersonView == 0
                && !localPlayer.isDead
                && !localPlayer.isInvisible()
                && !worldEntities.wasSeenInFrustum(localPlayer)
                && !quarantinedClasses.contains(localPlayer.getClass());
    }

    private boolean hasEarlyEntityBlocker(World world, SceneCamera camera, Entity localPlayer,
            int thirdPersonView, WorldEntityCapture worldEntities, IntPredicate ownsEntityLight) {
        double eyeX = camera.eyeX();
        double eyeY = camera.eyeY();
        double eyeZ = camera.eyeZ();
        List<?> loaded = world.loadedEntityList;
        for (int i = 0, n = loaded.size(); i < n; i++) {
            lastEarlyEntityScans++;
            Object entry = loaded.get(i);
            if (!(entry instanceof Entity entity)) continue;
            if (entity == localPlayer && thirdPersonView == 0) continue;
            if (!isSweepCandidate(entity, world, worldEntities)) continue;
            double dx = entity.posX - eyeX;
            double dy = entity.posY - eyeY;
            double dz = entity.posZ - eyeZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            boolean ownsLight = ownsEntityLight != null && ownsEntityLight.test(entity.getEntityId());
            if (EntitySweepPlanner.admits(distSq, maxEntityRangeSq, ownsLight)) return true;
        }
        return false;
    }

    private boolean hasEarlyTileBlocker(World world, SceneCamera camera, WorldEntityCapture worldEntities) {
        double eyeX = camera.eyeX();
        double eyeY = camera.eyeY();
        double eyeZ = camera.eyeZ();
        double maxBeaconRangeSq = DEFAULT_BEACON_RANGE * DEFAULT_BEACON_RANGE;
        double maxTesrRangeSq = DEFAULT_TESR_RANGE * DEFAULT_TESR_RANGE;
        List<?> loadedTiles = world.loadedTileEntityList;
        for (int i = 0, n = loadedTiles.size(); i < n; i++) {
            lastEarlyTileScans++;
            Object entry = loadedTiles.get(i);
            if (!(entry instanceof TileEntity tile) || tile.isInvalid() || tile.getWorldObj() != world) continue;
            if (worldEntities.wasSeenInFrustum(tile)) continue;
            if (quarantinedClasses.contains(tile.getClass())) continue;
            if (tile instanceof TileEntityBeacon beacon) {
                if (!((TileEntityBeaconAccessor) beacon).remixGtnh$isComplete()) continue;
                double dx = (beacon.xCoord + 0.5) - eyeX;
                double dz = (beacon.zCoord + 0.5) - eyeZ;
                if (EntitySweepPlanner.admits(dx * dx + dz * dz, maxBeaconRangeSq, true)) return true;
            } else if (isHighValueOffFrustumTesr(tile)) {
                double dx = (tile.xCoord + 0.5) - eyeX;
                double dy = (tile.yCoord + 0.5) - eyeY;
                double dz = (tile.zCoord + 0.5) - eyeZ;
                if (EntitySweepPlanner.admits(dx * dx + dy * dy + dz * dz, maxTesrRangeSq, false)) return true;
            }
        }
        return false;
    }

    private Vec3d resolveLocalPlayerOffset(World world, SceneCamera camera, Entity player,
            List<LightConstraint> firstPersonLights, float dtSeconds) {
        List<LightConstraint> lights = firstPersonLights == null ? List.of() : firstPersonLights;
        Vec3d headCenter = new Vec3d(camera.eyeX(), camera.eyeY(), camera.eyeZ());
        AxisAlignedBB bb = player.boundingBox;
        Box bounds = bb == null ? null : new Box(bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
        return shadowPlacement.resolve(headCenter, player.rotationYaw, bounds, lights, dtSeconds, query -> {
            collisionScratch.clear();
            AxisAlignedBB aabb = AxisAlignedBB.getBoundingBox(
                    query.minX(), query.minY(), query.minZ(),
                    query.maxX(), query.maxY(), query.maxZ());
            @SuppressWarnings("unchecked")
            List<AxisAlignedBB> blocks = world.getCollidingBoundingBoxes(player, aabb);
            if (blocks != null) {
                for (int i = 0, n = blocks.size(); i < n; i++) {
                    AxisAlignedBB b = blocks.get(i);
                    if (b != null) collisionScratch.add(new Box(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ));
                }
            }
            return collisionScratch;
        });
    }

    private boolean isSweepCandidate(Entity entity, World world, WorldEntityCapture worldEntities) {
        if (entity == null || entity.isDead || entity.worldObj != world || entity.isInvisible()) return false;
        if (entity instanceof EntityFX || entity instanceof EntityWeatherEffect) return false;
        if (worldEntities.wasSeenInFrustum(entity)) return false;
        return !quarantinedClasses.contains(entity.getClass());
    }

    private boolean dispatchCaptureOnly(Entity entity, float partialTicks,
            double offsetX, double offsetY, double offsetZ,
            int category, WorldEntityCapture worldEntities) {
        Render render = RenderManager.instance.getEntityRenderObject(entity);
        if (render == null) return false;

        double interpX = entity.lastTickPosX + (entity.posX - entity.lastTickPosX) * partialTicks;
        double interpY = entity.lastTickPosY + (entity.posY - entity.lastTickPosY) * partialTicks;
        double interpZ = entity.lastTickPosZ + (entity.posZ - entity.lastTickPosZ) * partialTicks;
        float yaw = entity.prevRotationYaw + (entity.rotationYaw - entity.prevRotationYaw) * partialTicks;
        double relX = interpX + offsetX - RenderManager.renderPosX;
        double relY = interpY + offsetY - RenderManager.renderPosY;
        double relZ = interpZ + offsetZ - RenderManager.renderPosZ;

        int stackDepthBefore = modelViewStackDepth();
        GL11.glMatrixMode(GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glDisable(GL_BLEND);
        worldEntities.beginOffFrustumCapture(category);
        Object previousOwner = RemixClient.beginCaptureOnlyEntity(entity);
        try {
            render.doRender(entity, relX, relY, relZ, yaw, partialTicks);
            return true;
        } catch (Throwable failure) {
            if (failure instanceof Error err && !(err instanceof LinkageError)) throw err;
            if (worldEntities.earlyShadow() != null) {
                // A failure in the earlier render stage must not quarantine a working late renderer.
                throw new IllegalStateException("Early player shadow dispatch failed", failure);
            }
            quarantinedClasses.add(entity.getClass());
            RemixClient.LOG.warn("Quarantined entity {} from off-frustum RTX shadow/reflection capture.",
                    entity.getClass().getName(), failure);
            return false;
        } finally {
            RemixClient.endWorldEntityRender(previousOwner);
            worldEntities.endOffFrustumCapture();
            GL11.glMatrixMode(GL_MODELVIEW);
            int depthNow = modelViewStackDepth();
            while (depthNow > stackDepthBefore) {
                GL11.glPopMatrix();
                depthNow--;
            }
        }
    }

    static boolean isHighValueOffFrustumTesr(TileEntity tile) {
        if (tile instanceof TileEntityEnchantmentTable
                || tile instanceof TileEntityMobSpawner
                || tile instanceof TileEntitySign) {
            return true;
        }
        String name = tile.getClass().getName();
        return switch (name) {
            case "ganymedes01.etfuturum.tileentities.TileEntityBanner",
                    "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.TileEnergyStorageCore",
                    "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.reactor.TileReactorCore",
                    "vazkii.botania.common.block.tile.TilePylon",
                    "thaumcraft.common.tiles.TileInfusionMatrix" -> true;
            default -> false;
        };
    }

    private boolean dispatchTesrCaptureOnly(TileEntity tile, float partialTicks,
            WorldEntityCapture worldEntities) {
        TileEntitySpecialRenderer renderer = TileEntityRendererDispatcher.instance.getSpecialRenderer(tile);
        if (renderer == null) return false;
        double relX = tile.xCoord - RenderManager.renderPosX;
        double relY = tile.yCoord - RenderManager.renderPosY;
        double relZ = tile.zCoord - RenderManager.renderPosZ;

        int stackDepthBefore = modelViewStackDepth();
        GL11.glMatrixMode(GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glDisable(GL_BLEND);
        GL11.glEnable(GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL_GREATER, 0.1f);
        GL11.glDepthMask(true);
        worldEntities.beginOffFrustumCapture(0);
        Object previousOwner = RemixClient.beginCaptureOnlyEntity(tile);
        try {
            renderer.renderTileEntityAt(tile, relX, relY, relZ, partialTicks);
            return true;
        } catch (Throwable failure) {
            if (failure instanceof Error err && !(err instanceof LinkageError)) throw err;
            quarantinedClasses.add(tile.getClass());
            RemixClient.LOG.warn("Quarantined TESR {} from off-frustum RTX capture.",
                    tile.getClass().getName(), failure);
            return false;
        } finally {
            RemixClient.endWorldEntityRender(previousOwner);
            worldEntities.endOffFrustumCapture();
            GL11.glMatrixMode(GL_MODELVIEW);
            int depthNow = modelViewStackDepth();
            while (depthNow > stackDepthBefore) {
                GL11.glPopMatrix();
                depthNow--;
            }
        }
    }

    private static int modelViewStackDepth() {
        return RemixClient.angelicaLoaded()
                ? GLSMQueries.glGetInteger(GL_MODELVIEW_STACK_DEPTH)
                : glGetInteger(GL_MODELVIEW_STACK_DEPTH);
    }

    int lastOffFrustumEntities() { return lastOffFrustumEntities; }
    int lastOffFrustumChests() { return lastOffFrustumChests; }
    int lastOffFrustumBeacons() { return lastOffFrustumBeacons; }
    int lastOffFrustumTesrs() { return lastOffFrustumTesrs; }
    boolean lastFirstPersonPlayerCaptured() { return lastFirstPersonPlayerCaptured; }
    int quarantinedClassCount() { return quarantinedClasses.size(); }
    int lastEarlyEntityScans() { return lastEarlyEntityScans; }
    int lastEarlyTileScans() { return lastEarlyTileScans; }
    int lastChestCaptureCalls() { return lastChestCaptureCalls; }
}
