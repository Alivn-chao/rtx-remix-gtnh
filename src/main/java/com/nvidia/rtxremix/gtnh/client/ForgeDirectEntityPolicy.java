package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToDoubleFunction;

/** Tracks Forge entities eligible for direct full-layer RTX world ownership and off-frustum sweeps. */
final class ForgeDirectEntityPolicy {
    // Matches NVIDIA upstream RemixEntityPass.DEFAULT_ENTITY_CULL_CHUNKS (7 chunks = 112 blocks).
    static final double OFF_FRUSTUM_CULL_BLOCKS = 7.0 * 16.0;
    static final double OFF_FRUSTUM_CULL_DIST_SQ = OFF_FRUSTUM_CULL_BLOCKS * OFF_FRUSTUM_CULL_BLOCKS;
    static final int MAX_OFF_FRUSTUM_ENTITIES = 64;

    private final Set<Class<?>> unsupportedClasses = new HashSet<>();
    private final Set<Item> unsupportedItems = new HashSet<>();
    private final Set<Class<?>> transientUnsupportedClasses = new HashSet<>();
    private final Set<Item> transientUnsupportedItems = new HashSet<>();
    private final Set<Class<?>> recoverySucceededClasses = new HashSet<>();
    private final Set<Class<?>> recoveryFailedClasses = new HashSet<>();
    private final Set<Item> recoverySucceededItems = new HashSet<>();
    private final Set<Item> recoveryFailedItems = new HashSet<>();
    private final Set<Integer> inPlaceEntityIds = new HashSet<>();
    private final Set<Integer> directOwnedEntityIds = new HashSet<>();

    void beginFrame() {
        inPlaceEntityIds.clear();
        directOwnedEntityIds.clear();
        recoverySucceededClasses.clear();
        recoveryFailedClasses.clear();
        recoverySucceededItems.clear();
        recoveryFailedItems.clear();
    }

    void resetUnsupported() {
        unsupportedClasses.clear();
        unsupportedItems.clear();
        transientUnsupportedClasses.clear();
        transientUnsupportedItems.clear();
        recoverySucceededClasses.clear();
        recoveryFailedClasses.clear();
        recoverySucceededItems.clear();
        recoveryFailedItems.clear();
    }

    void recordInPlace(int entityId) {
        inPlaceEntityIds.add(entityId);
    }

    boolean wasCapturedInPlace(int entityId) {
        return inPlaceEntityIds.contains(entityId);
    }

    void markDirectOwned(int entityId) {
        directOwnedEntityIds.add(entityId);
    }

    boolean isDirectOwned(int entityId) {
        return directOwnedEntityIds.contains(entityId);
    }

    void markUnsupported(Object owner) {
        if (owner instanceof EntityItem item) {
            ItemStack stack = item.getEntityItem();
            if (stack != null && stack.getItem() != null) {
                unsupportedItems.add(stack.getItem());
                transientUnsupportedItems.remove(stack.getItem());
                recoveryFailedItems.add(stack.getItem());
            }
            return;
        }
        if (owner instanceof Entity entity) {
            unsupportedClasses.add(entity.getClass());
            transientUnsupportedClasses.remove(entity.getClass());
            recoveryFailedClasses.add(entity.getClass());
        }
    }

    void markSurfaceBindFailed(Object owner) {
        if (owner instanceof EntityItem item) {
            ItemStack stack = item.getEntityItem();
            if (stack != null && stack.getItem() != null) {
                markSurfaceBindFailedItem(stack.getItem());
            }
            return;
        }
        if (owner instanceof Entity entity) {
            markSurfaceBindFailedClass(entity.getClass());
        }
    }

    void markSurfaceBindFailedClass(Class<?> type) {
        if (type == null || unsupportedClasses.contains(type)) return;
        transientUnsupportedClasses.add(type);
        recoveryFailedClasses.add(type);
    }

    void markSurfaceBindFailedItem(Item item) {
        if (item == null || unsupportedItems.contains(item)) return;
        transientUnsupportedItems.add(item);
        recoveryFailedItems.add(item);
    }

    boolean isPendingRecovery(Entity entity) {
        if (entity instanceof EntityItem item) {
            ItemStack stack = item.getEntityItem();
            return stack != null && stack.getItem() != null
                    && transientUnsupportedItems.contains(stack.getItem());
        }
        return entity != null && transientUnsupportedClasses.contains(entity.getClass());
    }

    void recordRecoveryCapture(Entity entity, boolean complete) {
        if (entity instanceof EntityItem item) {
            ItemStack stack = item.getEntityItem();
            if (stack != null && stack.getItem() != null) {
                recordRecoveryItem(stack.getItem(), complete);
            }
            return;
        }
        if (entity != null) {
            recordRecoveryClass(entity.getClass(), complete);
        }
    }

    void recordRecoveryClass(Class<?> type, boolean complete) {
        if (type == null || !transientUnsupportedClasses.contains(type)) return;
        if (complete) recoverySucceededClasses.add(type);
        else recoveryFailedClasses.add(type);
    }

    void recordRecoveryItem(Item item, boolean complete) {
        if (item == null || !transientUnsupportedItems.contains(item)) return;
        if (complete) recoverySucceededItems.add(item);
        else recoveryFailedItems.add(item);
    }

    void finishRecoveryFrame() {
        for (Class<?> type : recoverySucceededClasses) {
            if (!recoveryFailedClasses.contains(type)) {
                transientUnsupportedClasses.remove(type);
            }
        }
        for (Item item : recoverySucceededItems) {
            if (!recoveryFailedItems.contains(item)) {
                transientUnsupportedItems.remove(item);
            }
        }
        recoverySucceededClasses.clear();
        recoveryFailedClasses.clear();
        recoverySucceededItems.clear();
        recoveryFailedItems.clear();
    }

    boolean isClassUnsupported(Class<?> type) {
        return unsupportedClasses.contains(type) || transientUnsupportedClasses.contains(type);
    }

    boolean isItemUnsupported(Item item) {
        return unsupportedItems.contains(item) || transientUnsupportedItems.contains(item);
    }

    boolean supportsDirectEntity(Entity entity, Render renderer) {
        return supportsEntityShape(entity, renderer, true);
    }

    private boolean supportsEntityShape(Entity entity, Render renderer, boolean checkTransient) {
        if (entity == null || entity.isDead || renderer == null || renderer.isStaticEntity()) return false;
        if (entity.shouldRenderInPass(1) || entity.canRenderOnFire() || entity.isInvisible()) return false;
        if (entity instanceof EntityLiving living) {
            if (unsupportedClasses.contains(living.getClass())) return false;
            if (checkTransient && transientUnsupportedClasses.contains(living.getClass())) return false;
            if (living.hurtTime > 0 || living.deathTime > 0 || living.getLeashed()
                    || living.hasCustomNameTag() || living.getAlwaysRenderNameTagForRender()) {
                return false;
            }
            for (int slot = 0; slot < 5; slot++) {
                ItemStack equipped = living.getEquipmentInSlot(slot);
                if (equipped != null && equipped.getItem() != null) {
                    Item item = equipped.getItem();
                    if (unsupportedItems.contains(item)
                            || (checkTransient && transientUnsupportedItems.contains(item))
                            || hasEnchantmentEffect(equipped)) {
                        return false;
                    }
                }
            }
            return true;
        }
        if (entity instanceof EntityItem item) {
            ItemStack stack = item.getEntityItem();
            if (stack == null || stack.getItem() == null) return false;
            Item stackItem = stack.getItem();
            if (unsupportedItems.contains(stackItem)) return false;
            if (checkTransient && transientUnsupportedItems.contains(stackItem)) return false;
            return !hasEnchantmentEffect(stack);
        }
        return false;
    }

    boolean supportsAllWorldEntities(List<?> loadedEntities, Entity localPlayer, RenderManager renderManager) {
        for (Object entry : loadedEntities) {
            if (!(entry instanceof Entity entity) || entity == localPlayer) continue;
            if (!supportsDirectEntity(entity, renderManager.getEntityRenderObject(entity))) return false;
        }
        return true;
    }

    boolean supportsOffFrustumEntity(Entity entity, Entity viewer, Render renderer, boolean allowRecoveryProbe) {
        return entity != null && entity != viewer && !inPlaceEntityIds.contains(entity.getEntityId())
                && entity.shouldRenderInPass(0)
                && supportsEntityShape(entity, renderer, !allowRecoveryProbe);
    }

    enum CaptureOutcome { COMPLETE, INCOMPLETE, OVER_BUDGET }

    static CaptureOutcome captureOutcome(boolean drawOk, int capturedParts, int uncapturedDraws, boolean overBudget) {
        if (overBudget) return CaptureOutcome.OVER_BUDGET;
        return drawOk && uncapturedDraws == 0 && capturedParts > 0 ? CaptureOutcome.COMPLETE : CaptureOutcome.INCOMPLETE;
    }

    static boolean acceptsDirectBatch(WorldEntityCapture.BatchCapture capture, boolean requireDepthWrite) {
        if (!capture.handled()) return false;
        return !capture.emittedGeometry() || !requireDepthWrite || capture.writesDepth();
    }

    static <T> List<T> selectClosest(List<T> candidates, ToDoubleFunction<T> distanceSquared,
            double maxDistanceSquared, int limit) {
        if (candidates.isEmpty() || limit <= 0) return List.of();
        var inRange = new ArrayList<T>();
        for (T candidate : candidates) {
            double distSq = distanceSquared.applyAsDouble(candidate);
            if (Double.isFinite(distSq) && distSq <= maxDistanceSquared) inRange.add(candidate);
        }
        if (inRange.size() <= limit) return inRange;
        inRange.sort(Comparator.comparingDouble(distanceSquared));
        return inRange.subList(0, limit);
    }

    private static boolean hasEnchantmentEffect(ItemStack stack) {
        Item item = stack.getItem();
        int passes = item.requiresMultipleRenderPasses() ? Math.max(1, item.getRenderPasses(stack.getItemDamage())) : 1;
        for (int pass = 0; pass < passes; pass++) {
            if (stack.hasEffect(pass)) return true;
        }
        return false;
    }
}
