package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.client.BlockEntityCandidates.Kind;
import com.nvidia.rtxremix.gtnh.client.BlockEntityCandidates.Stop;
import net.minecraft.client.renderer.tileentity.TileEntityChestRenderer;
import net.minecraft.client.renderer.tileentity.TileEntityEnderChestRenderer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityEnderChest;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.world.World;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task H diagnostic matrix and regression tests executing EarlyEntityProbe.classifyTile
 * and BlockEntityCandidates.collect directly without mocking global singletons.
 */
class P0HTileBackgroundMatrixTest {

    private static final class StubWorld extends World {
        StubWorld() {
            super(null, (String) null, (net.minecraft.world.WorldProvider) null, (net.minecraft.world.WorldSettings) null, null);
        }

        @Override
        protected net.minecraft.world.chunk.IChunkProvider createChunkProvider() {
            return null;
        }

        @Override
        protected int func_152379_p() {
            return 0;
        }

        @Override
        public net.minecraft.entity.Entity getEntityByID(int id) {
            return null;
        }
    }

    private static final Object CHEST_RENDERER = allocateWithoutInit(TileEntityChestRenderer.class);
    private static final Object ENDER_CHEST_RENDERER = allocateWithoutInit(TileEntityEnderChestRenderer.class);
    private static final World WORLD = allocateWithoutInit(StubWorld.class);
    private static final World OTHER_WORLD = allocateWithoutInit(StubWorld.class);

    private static <T> T allocateWithoutInit(Class<T> type) {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            sun.misc.Unsafe unsafe = (sun.misc.Unsafe) f.get(null);
            return type.cast(unsafe.allocateInstance(type));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Unable to allocate test stub for " + type.getName(), e);
        }
    }

    private static final class StubTile extends TileEntity {
        final String label;
        final double distSq;
        final double maxDistSq;

        StubTile(String label, World world, int x, int y, int z, double distSq, double maxDistSq) {
            this.label = label;
            setWorldObj(world);
            this.xCoord = x;
            this.yCoord = y;
            this.zCoord = z;
            this.distSq = distSq;
            this.maxDistSq = maxDistSq;
        }

        @Override
        public double getDistanceFrom(double x, double y, double z) {
            return distSq;
        }

        @Override
        public double getMaxRenderDistanceSquared() {
            return maxDistSq;
        }
    }

    private static final class CustomChest extends TileEntityChest {
        CustomChest(World world, int x, int y, int z) {
            setWorldObj(world);
            this.xCoord = x;
            this.yCoord = y;
            this.zCoord = z;
        }
    }

    private static final class FakeHost implements EarlyEntityProbe.TileClassifierHost {
        final Set<TileEntity> sectionBuilt = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<TileEntity> terrainOnlyMachines = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<TileEntity> stockChests = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<TileEntity> stockSigns = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<TileEntity> outsideStatic = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<TileEntity> replaced = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Object> tesrProviders = Collections.newSetFromMap(new IdentityHashMap<>());
        final IdentityHashMap<TileEntity, Object> renderers = new IdentityHashMap<>();
        int rendererCalls;
        int stockChestCalls;
        int machineCalls;

        @Override
        public boolean isSectionBuilt(TileEntity tile) {
            return sectionBuilt.contains(tile);
        }

        @Override
        public Object specialRenderer(TileEntity tile) {
            rendererCalls++;
            if (renderers.containsKey(tile)) return renderers.get(tile);
            if (tile.getClass() == TileEntityChest.class) return CHEST_RENDERER;
            if (tile.getClass() == TileEntityEnderChest.class) return ENDER_CHEST_RENDERER;
            return null;
        }

        @Override
        public boolean isTesrMeshProvider(Object renderer) {
            return renderer != null && tesrProviders.contains(renderer);
        }

        @Override
        public boolean isStockChest(World world, TileEntity tile) {
            stockChestCalls++;
            return world == WORLD && !replaced.contains(tile) && stockChests.contains(tile);
        }

        @Override
        public boolean isStockSign(World world, TileEntity tile) {
            return world == WORLD && !replaced.contains(tile) && stockSigns.contains(tile);
        }

        @Override
        public boolean isTerrainOnlyMachine(World world, TileEntity tile, boolean backgroundOnly) {
            machineCalls++;
            return world == WORLD && !replaced.contains(tile) && terrainOnlyMachines.contains(tile);
        }

        @Override
        public boolean isOutsideStaticBounds(TileEntity tile) {
            return outsideStatic.contains(tile);
        }

        @Override
        public boolean isTileInWorld(World world, TileEntity tile) {
            return world == WORLD && !replaced.contains(tile);
        }

        @Override
        public boolean isValidDoubleChest(TileEntityChest c, World world) {
            if (world != WORLD || replaced.contains(c) || c.isInvalid() || c.getWorldObj() != world) return false;
            int dx = c.adjacentChestXNeg != null ? -1 : c.adjacentChestXPos != null ? 1 : 0;
            int dz = c.adjacentChestZNeg != null ? -1 : c.adjacentChestZPos != null ? 1 : 0;
            TileEntityChest other = dx < 0 ? c.adjacentChestXNeg : dx > 0 ? c.adjacentChestXPos
                    : dz < 0 ? c.adjacentChestZNeg : c.adjacentChestZPos;
            if (other == null || other.getClass() != TileEntityChest.class || !other.adjacentChestChecked
                    || neighborCount(other) != 1 || other.isInvalid() || other.getWorldObj() != world
                    || replaced.contains(other) || other.xCoord != c.xCoord + dx || other.yCoord != c.yCoord
                    || other.zCoord != c.zCoord + dz) return false;
            return dx != 0 ? (dx < 0 ? other.adjacentChestXPos == c : other.adjacentChestXNeg == c)
                    : (dz < 0 ? other.adjacentChestZPos == c : other.adjacentChestZNeg == c);
        }

        private static int neighborCount(TileEntityChest c) {
            return (c.adjacentChestXNeg == null ? 0 : 1) + (c.adjacentChestXPos == null ? 0 : 1)
                    + (c.adjacentChestZNeg == null ? 0 : 1) + (c.adjacentChestZPos == null ? 0 : 1);
        }
    }

    private static TileEntityChest chest(FakeHost host, int x, int y, int z, boolean stock) {
        var c = new TileEntityChest();
        c.setWorldObj(WORLD);
        c.xCoord = x;
        c.yCoord = y;
        c.zCoord = z;
        c.adjacentChestChecked = true;
        if (stock) host.stockChests.add(c);
        return c;
    }

    private static TileEntityChest[] doubleChest(FakeHost host, int x, int y, int z, boolean stock) {
        var owner = chest(host, x, y, z, stock);
        var secondary = chest(host, x + 1, y, z, stock);
        owner.adjacentChestXPos = secondary;
        secondary.adjacentChestXNeg = owner;
        return new TileEntityChest[]{owner, secondary};
    }

    private static TileEntitySign sign(FakeHost host, int x, int y, int z) {
        var s = new TileEntitySign();
        s.setWorldObj(WORLD);
        s.xCoord = x;
        s.yCoord = y;
        s.zCoord = z;
        host.stockSigns.add(s);
        return s;
    }

    private record ScanResult(
            BlockEntityCandidates<TileEntity> tiles,
            EarlyEntityProbe.TileScanCounters counters,
            int rendererCalls,
            int stockChestCalls) {}

    private static ScanResult runScan(
            List<TileEntity> input,
            FakeHost host,
            int modelLimit,
            boolean classifyBackground,
            boolean allowCachedChest,
            boolean chestCacheEnabled,
            boolean cullStaticChests,
            boolean dedupeDoubleChests) {
        var tiles = new BlockEntityCandidates<TileEntity>();
        var deduped = new IdentityHashMap<TileEntityChest, TileEntityChest>();
        var counters = new EarlyEntityProbe.TileScanCounters();
        host.rendererCalls = 0;
        host.stockChestCalls = 0;
        tiles.collect(visit -> {
            for (var te : input) {
                if (!visit.test(te)) return;
            }
        }, modelLimit, EarlyEntityProbe.MAX_INSPECT, te -> EarlyEntityProbe.classifyTile(
                te, WORLD, 0, 64, 0, modelLimit, classifyBackground, allowCachedChest,
                chestCacheEnabled, true, cullStaticChests, dedupeDoubleChests,
                host, deduped, counters));
        counters.verifyOwners(tiles, deduped);
        return new ScanResult(tiles, counters, host.rendererCalls, host.stockChestCalls);
    }

    @Test
    void incrementalDiagnosticMatrixRecordsExactBackgroundTransitionTriggers() {
        var host = new FakeHost();
        List<TileEntity> base = new ArrayList<>();
        // Start with pure 606-machine room (idle + active basic machines, no IMTERenderer).
        for (int i = 0; i < 606; i++) {
            var m = new StubTile("basic_machine_" + i, WORLD, i & 15, 64, i >> 4, 16, 4096);
            host.terrainOnlyMachines.add(m);
            base.add(m);
        }

        // 1. Pure machine room -> DEPTH_ONLY
        var pure = runScan(base, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        assertTrue(pure.tiles.complete());
        assertTrue(pure.tiles.machines());
        assertFalse(pure.tiles.needsBackground());
        assertEquals(Stop.NONE, pure.tiles.stop());

        // 2. + active basic machine (still no IMTERenderer) -> DEPTH_ONLY
        var withActive = new ArrayList<>(base);
        var activeNoTesr = new StubTile("active_basic_machine", WORLD, 1, 64, 1, 16, 4096);
        host.terrainOnlyMachines.add(activeNoTesr);
        withActive.add(activeNoTesr);
        var activeRes = runScan(withActive, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        assertFalse(activeRes.tiles.needsBackground());

        // 3. + cached single chest -> DEPTH_ONLY terrain + opaque chest model color
        var withSingle = new ArrayList<>(withActive);
        withSingle.add(chest(host, 2, 64, 2, true));
        var singleRes = runScan(withSingle, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        assertTrue(singleRes.tiles.complete());
        assertFalse(singleRes.tiles.needsBackground());
        assertEquals(1, singleRes.tiles.opaqueModels());
        assertEquals(1, singleRes.tiles.models().size());

        // 4. + cached double chest -> stays DEPTH_ONLY; dedupe halves opaque/model count
        var withDouble = new ArrayList<>(withSingle);
        var pair = doubleChest(host, 4, 64, 4, true);
        withDouble.add(pair[0]);
        withDouble.add(pair[1]);
        var doubleOff = runScan(withDouble, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        var doubleOn = runScan(withDouble, host, EarlyEntityProbe.LIMIT, true, true, true, false, true);
        assertFalse(doubleOff.tiles.needsBackground());
        assertFalse(doubleOn.tiles.needsBackground());
        assertEquals(3, doubleOff.tiles.opaqueModels());
        assertEquals(2, doubleOn.tiles.opaqueModels());
        assertEquals(3, doubleOff.tiles.models().size());
        assertEquals(2, doubleOn.tiles.models().size());
        assertEquals(1, doubleOn.counters.dedupedDoubleChestHalves);

        // 5. + uncached chest -> TILE_BACKGROUND (full color)
        var withUncached = new ArrayList<>(withDouble);
        var uncachedRes = runScan(withUncached, host, EarlyEntityProbe.LIMIT, true, false, false, false, false);
        assertTrue(uncachedRes.tiles.needsBackground());

        // 6. + vanilla sign -> DEPTH_ONLY terrain, lateOnly=true, hostOpaque=1
        var withSign = new ArrayList<>(withDouble);
        withSign.add(sign(host, 6, 64, 6));
        var signRes = runScan(withSign, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        assertTrue(signRes.tiles.complete());
        assertFalse(signRes.tiles.needsBackground());
        assertFalse(signRes.tiles.stageable());
        assertEquals(1, signRes.tiles.hostOpaque());

        // 7. + transparent container (custom chest subclass) -> UNKNOWN, TILE_BACKGROUND
        var withCrystal = new ArrayList<>(withDouble);
        withCrystal.add(new CustomChest(WORLD, 8, 64, 8));
        var crystalRes = runScan(withCrystal, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        assertFalse(crystalRes.tiles.complete());
        assertTrue(crystalRes.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, crystalRes.tiles.stop());
        assertEquals(CustomChest.class, crystalRes.tiles.blocker());

        // 8. + unknown TESR (GT IMTERenderer / modded block) -> UNKNOWN, TILE_BACKGROUND
        var withUnknownTesr = new ArrayList<>(withDouble);
        withUnknownTesr.add(new StubTile("unknown_tesr", WORLD, 9, 64, 9, 16, 4096));
        var unknownRes = runScan(withUnknownTesr, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        assertTrue(unknownRes.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, unknownRes.tiles.stop());
        assertEquals(StubTile.class, unknownRes.tiles.blocker());

        // 9. + chunk built-in renderer (SectionBuiltBlockEntity) -> UNKNOWN, TILE_BACKGROUND
        var withBuilt = new ArrayList<>(withDouble);
        var built = new StubTile("section_built", WORLD, 10, 64, 10, 16, 4096);
        host.sectionBuilt.add(built);
        withBuilt.add(built);
        var builtRes = runScan(withBuilt, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        assertTrue(builtRes.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, builtRes.tiles.stop());

        // 10. + out-of-range object -> CULLED, stays DEPTH_ONLY
        var withFar = new ArrayList<>(withDouble);
        withFar.add(new StubTile("far_unknown", WORLD, 200, 64, 200, 4096, 4096));
        var farRes = runScan(withFar, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        assertTrue(farRes.tiles.complete());
        assertFalse(farRes.tiles.needsBackground());

        // 11. + missing / wrong world object -> UNKNOWN, TILE_BACKGROUND
        var withWrongWorld = new ArrayList<>(withDouble);
        withWrongWorld.add(new StubTile("wrong_world", OTHER_WORLD, 11, 64, 11, 16, 4096));
        var wrongWorldRes = runScan(withWrongWorld, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        assertTrue(wrongWorldRes.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, wrongWorldRes.tiles.stop());

        // 12. + replaced stock chest (world.getTileEntity != tile) -> UNKNOWN, TILE_BACKGROUND
        var withReplaced = new ArrayList<>(withDouble);
        var staleChest = chest(host, 12, 64, 12, true);
        host.replaced.add(staleChest);
        withReplaced.add(staleChest);
        var replacedRes = runScan(withReplaced, host, EarlyEntityProbe.LIMIT, true, true, true, false, true);
        assertTrue(replacedRes.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, replacedRes.tiles.stop());
        assertEquals(TileEntityChest.class, replacedRes.tiles.blocker());

        // 13. + null world -> UNKNOWN
        var deduped = new IdentityHashMap<TileEntityChest, TileEntityChest>();
        var counters = new EarlyEntityProbe.TileScanCounters();
        assertEquals(Kind.UNKNOWN, EarlyEntityProbe.classifyTile(
                staleChest, null, 0, 0, 0, 0, true, true, true, true, true, true, host, deduped, counters));
    }

    @Test
    void offFrustumGlobalStaticChestEliminatesFalseBackgroundAndLookupsOnlyWhenOptedIn() {
        var host = new FakeHost();
        var borderChest = chest(host, 15, 64, 0, true);
        host.outsideStatic.add(borderChest);

        // Uncached (or non-viewer entity present): baseline forces TILE_BACKGROUND; opt-in culls.
        var uncachedOff = runScan(List.of(borderChest), host, EarlyEntityProbe.LIMIT, false, false, true, false, false);
        var uncachedOn = runScan(List.of(borderChest), host, EarlyEntityProbe.LIMIT, false, false, true, true, false);
        assertTrue(uncachedOff.tiles.needsBackground());
        assertEquals(1, uncachedOff.rendererCalls);
        assertFalse(uncachedOn.tiles.needsBackground());
        assertEquals(0, uncachedOn.rendererCalls);
        assertEquals(0, uncachedOn.stockChestCalls);
        assertEquals(1, uncachedOn.counters.culledStaticChests);

        // Cached: baseline consumes opaqueModels/models/lookups; opt-in culls completely.
        var cachedOff = runScan(List.of(borderChest), host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        var cachedOn = runScan(List.of(borderChest), host, EarlyEntityProbe.LIMIT, true, true, true, true, false);
        assertEquals(1, cachedOff.tiles.opaqueModels());
        assertEquals(1, cachedOff.tiles.models().size());
        assertEquals(1, cachedOff.rendererCalls);
        assertEquals(1, cachedOff.stockChestCalls);
        assertEquals(0, cachedOn.tiles.opaqueModels());
        assertEquals(0, cachedOn.tiles.models().size());
        assertEquals(0, cachedOn.rendererCalls);
        assertEquals(0, cachedOn.stockChestCalls);
        assertEquals(1, cachedOn.counters.culledStaticChests);

        // In-frustum global chest must NEVER be culled.
        host.outsideStatic.clear();
        var visible = runScan(List.of(borderChest), host, EarlyEntityProbe.LIMIT, true, true, true, true, false);
        assertEquals(1, visible.tiles.opaqueModels());
        assertEquals(0, visible.counters.culledStaticChests);
    }

    @Test
    void doubleChestDedupeKeepsPass0BudgetAndStillCatchesTailUnknownAndInspectLimit() {
        var host = new FakeHost();
        List<TileEntity> chests65 = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            var p = doubleChest(host, (i % 10) * 3, 64, (i / 10) * 3, true);
            chests65.add(p[0]);
            chests65.add(p[1]);
        }

        // 65 double chests = 130 entries (> LIMIT 128) without dedupe, 65 models (<= LIMIT 128) with dedupe.
        var off = runScan(chests65, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        var on = runScan(chests65, host, EarlyEntityProbe.LIMIT, true, true, true, false, true);
        assertEquals(130, off.tiles.opaqueModels());
        assertFalse(off.tiles.stageable());
        assertTrue(off.tiles.models().isEmpty());
        assertEquals(65, on.tiles.opaqueModels());
        assertTrue(on.tiles.stageable());
        assertEquals(65, on.tiles.models().size());
        assertEquals(65, on.counters.dedupedDoubleChestHalves);

        // Unknown TESR at the tail after 65 double chests MUST still stop and force full color.
        var withTail = new ArrayList<>(chests65);
        withTail.add(new StubTile("tail_unknown", WORLD, 30, 64, 30, 16, 4096));
        var tailOff = runScan(withTail, host, EarlyEntityProbe.LIMIT, true, true, true, false, false);
        var tailOn = runScan(withTail, host, EarlyEntityProbe.LIMIT, true, true, true, false, true);
        assertFalse(tailOff.tiles.complete());
        assertTrue(tailOff.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, tailOff.tiles.stop());
        assertFalse(tailOn.tiles.complete());
        assertTrue(tailOn.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, tailOn.tiles.stop());
        assertEquals(StubTile.class, tailOn.tiles.blocker());

        // Duplicate secondary half in malformed list must return UNKNOWN.
        var dupPair = doubleChest(host, 16, 64, 16, true);
        var dupRes = runScan(List.of(dupPair[1], dupPair[1], dupPair[0]),
                host, EarlyEntityProbe.LIMIT, true, true, true, false, true);
        assertFalse(dupRes.tiles.complete());
        assertTrue(dupRes.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, dupRes.tiles.stop());

        // Unchecked or broken reciprocal link must NOT dedupe.
        var unchecked = doubleChest(host, 18, 64, 18, true);
        unchecked[1].adjacentChestChecked = false;
        var uncheckedRes = runScan(List.of(unchecked[0], unchecked[1]),
                host, EarlyEntityProbe.LIMIT, true, true, true, false, true);
        assertEquals(0, uncheckedRes.counters.dedupedDoubleChestHalves);
        assertEquals(2, uncheckedRes.tiles.opaqueModels());

        var broken = doubleChest(host, 20, 64, 20, true);
        broken[0].adjacentChestXPos = null;
        var brokenRes = runScan(List.of(broken[0], broken[1]),
                host, EarlyEntityProbe.LIMIT, true, true, true, false, true);
        assertEquals(0, brokenRes.counters.dedupedDoubleChestHalves);

        // 512 double chests (1024 entries) + 1 unknown at #1025 must hit INSPECT_LIMIT, never pass.
        List<TileEntity> overCap = new ArrayList<>();
        for (int i = 0; i < 512; i++) {
            var p = doubleChest(host, (i % 32) * 3, 64, (i / 32) * 3, true);
            overCap.add(p[0]);
            overCap.add(p[1]);
        }
        overCap.add(new StubTile("beyond_cap", WORLD, 1, 64, 1, 16, 4096));
        var capRes = runScan(overCap, host, EarlyEntityProbe.LIMIT, true, true, true, false, true);
        assertFalse(capRes.tiles.complete());
        assertTrue(capRes.tiles.needsBackground());
        assertEquals(Stop.INSPECT_LIMIT, capRes.tiles.stop());
    }

    @Test
    void unseenOrCulledDoubleChestOwnerCannotAuthorizeTheOtherHalf() {
        var host = new FakeHost();
        var pair = doubleChest(host, 15, 64, 0, true);
        var unrelated = chest(host, 8, 64, 0, true);
        // The owning half exists in the world, but is absent from this frame's dispatch.
        var missing = runScan(List.of(unrelated, pair[1]), host, EarlyEntityProbe.LIMIT,
                true, true, true, false, true);
        assertFalse(missing.tiles.complete());
        assertTrue(missing.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, missing.tiles.stop());
        var background = runScan(List.of(unrelated, pair[1]), host, 0, true, true, true, false, true);
        assertFalse(background.tiles.complete());
        assertTrue(background.tiles.needsBackground());
        var duplicate = runScan(List.of(pair[0], pair[1], pair[0]), host, 0, true, true, true, false, true);
        assertFalse(duplicate.tiles.complete());
        var both = runScan(List.of(pair[1], pair[0]), host, 0, true, true, true, false, true);
        assertTrue(both.tiles.complete());
        assertFalse(both.tiles.needsBackground());
        host.outsideStatic.add(pair[0]);
        var culled = runScan(List.of(pair[1], unrelated, pair[0]), host, EarlyEntityProbe.LIMIT,
                true, true, true, true, true);
        assertFalse(culled.tiles.complete());
        assertTrue(culled.tiles.needsBackground());

        host.outsideStatic.clear();
        var reversed = runScan(List.of(pair[1], unrelated, pair[0]), host, EarlyEntityProbe.LIMIT,
                true, true, true, true, true);
        assertTrue(reversed.tiles.complete());
        assertEquals(2, reversed.tiles.opaqueModels());
        assertEquals(1, reversed.counters.dedupedDoubleChestHalves);
    }

    @Test
    void doubleChestHalfMatcherHandlesBothOrdersDedupedOwnersAndDuplicates() {
        var host = new FakeHost();
        var pair = doubleChest(host, 0, 64, 0, true);
        var owner = pair[0];
        var secondary = pair[1];
        var halves = new IdentityHashMap<TileEntityChest, Boolean>();
        var deduped = new IdentityHashMap<TileEntityChest, TileEntityChest>();
        var matched = new IdentityHashMap<TileEntityChest, Boolean>();

        // Standard order [owner, secondary] without dedupe.
        assertTrue(EarlyEntityProbe.matchDoubleChestHalf(owner, secondary, false, halves, deduped, matched));
        assertTrue(EarlyEntityProbe.matchDoubleChestHalf(secondary, null, true, halves, deduped, matched));
        assertTrue(halves.isEmpty());

        // Reverse order [secondary, owner] without dedupe.
        assertTrue(EarlyEntityProbe.matchDoubleChestHalf(secondary, null, true, halves, deduped, matched));
        assertTrue(EarlyEntityProbe.matchDoubleChestHalf(owner, secondary, false, halves, deduped, matched));
        assertTrue(halves.isEmpty());

        // Deduped secondary: owner matches once without waiting on halves, duplicate owner fails.
        deduped.put(secondary, owner);
        assertTrue(EarlyEntityProbe.matchDoubleChestHalf(owner, secondary, false, halves, deduped, matched));
        assertTrue(halves.isEmpty());
        assertFalse(EarlyEntityProbe.matchDoubleChestHalf(owner, secondary, false, halves, deduped, matched));

        // Dangling owner with no deduped secondary leaves halves non-empty.
        deduped.clear();
        matched.clear();
        assertTrue(EarlyEntityProbe.matchDoubleChestHalf(owner, secondary, false, halves, deduped, matched));
        assertFalse(halves.isEmpty());
    }

    @Test
    void customChestRendererOrTesrProviderOrManyChestsBeforeUnknownAlwaysFallback() {
        var host = new FakeHost();
        var customRendererChest = chest(host, 1, 64, 1, true);
        host.renderers.put(customRendererChest, new Object());
        var customRes = runScan(List.of(customRendererChest), host, EarlyEntityProbe.LIMIT, true, true, true, true, true);
        assertTrue(customRes.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, customRes.tiles.stop());

        var providerChest = chest(host, 2, 64, 2, true);
        host.tesrProviders.add(CHEST_RENDERER);
        var providerRes = runScan(List.of(providerChest), host, EarlyEntityProbe.LIMIT, true, true, true, true, true);
        assertTrue(providerRes.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, providerRes.tiles.stop());
        host.tesrProviders.clear();

        // 200 cached single chests followed by 1 unknown TESR at index 200.
        List<TileEntity> manyChests = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            manyChests.add(chest(host, i & 15, 64, i >> 4, true));
        }
        manyChests.add(new StubTile("tail_tesr", WORLD, 0, 65, 0, 16, 4096));
        var tailRes = runScan(manyChests, host, EarlyEntityProbe.LIMIT, true, true, true, true, true);
        assertFalse(tailRes.tiles.complete());
        assertTrue(tailRes.tiles.needsBackground());
        assertEquals(Stop.UNKNOWN, tailRes.tiles.stop());
        assertEquals(StubTile.class, tailRes.tiles.blocker());
    }
}
