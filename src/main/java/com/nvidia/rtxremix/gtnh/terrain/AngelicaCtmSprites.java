package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.block.Block;
import net.minecraft.util.IIcon;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.StampedLock;

/**
 * Queries Angelica's MCPatcherForge CTM registry (when present) for the exact atlas sprites
 * legitimately registered to a block/metadata pair, so CTM-connected glass remains eligible
 * for physical RTX capture while unknown/unsupported sprites still fall back to the host.
 */
final class AngelicaCtmSprites {
    private static final int CTM_TRANSLUCENT_PASS = 3;
    private static volatile boolean initialized;
    private static volatile boolean available;
    private static Field overridesField;
    private static Field lockField;
    private static Method getBlockMethod;
    private static Method getTileMethod;
    private static Method matcherMatchMethod;
    private static Method matcherDataMethod;
    private static Method overrideDisabledMethod;
    private static Method overrideRenderPassMethod;
    private static Field overrideIconsField;

    private AngelicaCtmSprites() {}

    static List<IIcon> collect(Block block, int meta, Collection<IIcon> baseIcons, boolean translucent) {
        if (block == null || !isAvailable()) return List.of();
        try {
            if (!(lockField.get(null) instanceof StampedLock lock)) return List.of();
            long stamp = lock.readLock();
            try {
                Object overrides = overridesField.get(null);
                if (overrides == null) return List.of();
                @SuppressWarnings("unchecked")
                var blockMap = (Map<Block, List<Object>>) getBlockMethod.invoke(overrides);
                @SuppressWarnings("unchecked")
                var tileMap = (Map<String, List<Object>>) getTileMethod.invoke(overrides);

                var seenOverrides = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
                var pendingOverrides = new ArrayDeque<Object>();
                var seenTileNames = new HashSet<String>();
                var pendingTileNames = new ArrayDeque<String>();

                if (blockMap != null) {
                    var matchers = blockMap.get(block);
                    if (matchers != null) {
                        for (Object matcher : matchers) {
                            if (matcher == null) continue;
                            if (Boolean.TRUE.equals(matcherMatchMethod.invoke(matcher, block, meta))) {
                                Object override = matcherDataMethod.invoke(matcher);
                                enqueueOverride(override, seenOverrides, pendingOverrides);
                            }
                        }
                    }
                }
                for (IIcon icon : baseIcons) {
                    enqueueTileName(icon, seenTileNames, pendingTileNames);
                }

                var collected = new ArrayList<IIcon>();
                while (!pendingTileNames.isEmpty() || !pendingOverrides.isEmpty()) {
                    while (!pendingTileNames.isEmpty()) {
                        String tileName = pendingTileNames.poll();
                        if (tileMap == null) continue;
                        var tileOverrides = tileMap.get(tileName);
                        if (tileOverrides == null) continue;
                        for (Object override : tileOverrides) {
                            enqueueOverride(override, seenOverrides, pendingOverrides);
                        }
                    }
                    while (!pendingOverrides.isEmpty()) {
                        Object override = pendingOverrides.poll();
                        if (Boolean.TRUE.equals(overrideDisabledMethod.invoke(override))) continue;
                        int pass = (int) overrideRenderPassMethod.invoke(override);
                        if (!appliesToBasePass(pass, translucent)) continue;
                        Object rawIcons = overrideIconsField.get(override);
                        if (!(rawIcons instanceof IIcon[] icons)) continue;
                        for (IIcon icon : icons) {
                            if (icon == null) continue;
                            collected.add(icon);
                            enqueueTileName(icon, seenTileNames, pendingTileNames);
                        }
                    }
                }
                return collected;
            } finally {
                lock.unlockRead(stamp);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return List.of();
        }
    }

    static boolean appliesToBasePass(int pass, boolean translucent) {
        // Default CTM can replace the base sprite. Extra backface or overlay passes have their own geometry.
        return pass == -1 || (translucent ? pass == CTM_TRANSLUCENT_PASS : pass >= 0 && pass < CTM_TRANSLUCENT_PASS);
    }

    private static void enqueueOverride(Object override, java.util.Set<Object> seen, ArrayDeque<Object> pending) {
        if (override != null && seen.add(override)) pending.add(override);
    }

    private static void enqueueTileName(IIcon icon, HashSet<String> seen, ArrayDeque<String> pending) {
        if (icon == null) return;
        String name = icon.getIconName();
        if (name != null && !name.isEmpty() && seen.add(name)) pending.add(name);
    }

    private static boolean isAvailable() {
        if (initialized) return available;
        synchronized (AngelicaCtmSprites.class) {
            if (initialized) return available;
            try {
                if (!RemixClient.angelicaLoaded()) {
                    available = false;
                    initialized = true;
                    return false;
                }
                var ctmUtils = Class.forName("com.prupe.mcpatcher.ctm.CTMUtils");
                var overridesClass = Class.forName("com.prupe.mcpatcher.ctm.CTMUtils$Overrides");
                var matcherClass = Class.forName("com.prupe.mcpatcher.mal.block.BlockStateMatcher");
                var overrideClass = Class.forName("com.prupe.mcpatcher.ctm.TileOverride");

                overridesField = ctmUtils.getDeclaredField("overrides");
                overridesField.setAccessible(true);
                lockField = ctmUtils.getDeclaredField("lock");
                lockField.setAccessible(true);
                getBlockMethod = overridesClass.getMethod("getBlock");
                getTileMethod = overridesClass.getMethod("getTile");
                matcherMatchMethod = matcherClass.getMethod("match", Block.class, int.class);
                matcherDataMethod = matcherClass.getMethod("getData");
                overrideDisabledMethod = overrideClass.getMethod("isDisabled");
                overrideRenderPassMethod = overrideClass.getMethod("getRenderPass");
                overrideIconsField = overrideClass.getDeclaredField("icons");
                overrideIconsField.setAccessible(true);
                available = true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                available = false;
            }
            initialized = true;
            return available;
        }
    }
}
