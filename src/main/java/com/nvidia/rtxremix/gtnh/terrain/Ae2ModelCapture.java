package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import cpw.mods.fml.common.Loader;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import org.joml.Vector3f;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * First-batch GTNH 2.9.0 Applied Energistics 2 (AE2) capture qualification and Pass-0 cutout
 * classifier for ME Smart Cable ({@code PartCableSmart}) and ME Interface ({@code BlockInterface}
 * and {@code PartInterface}).
 *
 * <p>Reuses {@link TerrainScene.RawSurface}, {@link TerrainScene.Layer#MACHINE} (which triggers
 * {@link TerrainFaceLayers#separate(ByteBuffer, int)} for coplanar channel/status overlays), and
 * {@link TerrainScene.Layer#HOST_CUTOUT} (to preserve host rendering for unsupported parts,
 * facades, dynamic TESR buses, and unknown or partially overlapping coplanar overlays).
 */
public final class Ae2ModelCapture {
    private static final boolean ENABLED = Boolean.getBoolean("rtxremix.gtnh.captureAe2");
    public static final String BLOCK_CABLE_BUS_ID = "appliedenergistics2:tile.BlockCableBus";
    public static final String BLOCK_INTERFACE_ID = "appliedenergistics2:tile.BlockInterface";
    public static final String PART_CABLE_SMART_CLASS = "appeng.parts.networking.PartCableSmart";
    public static final String PART_INTERFACE_CLASS = "appeng.parts.misc.PartInterface";

    /**
     * Maximum known coplanar quad layers emitted by first-batch AE2 Pass-0 models on a single face:
     * {@code PartCableSmart} emits 3 layers (base smart cable + dark channel bars + lit channel bars);
     * {@code PartInterface} emits 2 layers on its status sides (base + status lights);
     * {@code BlockInterface} emits 1 layer per face.
     */
    public static final int MAX_KNOWN_COPLANAR_LAYERS = 3;

    private static final Set<String> SUPPORTED_BUS_PART_CLASSES = Set.of(
            PART_CABLE_SMART_CLASS,
            PART_INTERFACE_CLASS);
    private static final float INWARD = 1f / 256f;

    public enum CaptureDisposition {
        /** Not an AE2 first-batch block; leave untouched in the surrounding terrain layer. */
        NOT_AE2,
        /** Full-block ME Interface ({@code BlockInterface}): Pass 0 opaque ISBRH, no TESR. */
        NATIVE_OPAQUE_INTERFACE,
        /** Cable bus containing only supported Pass-0 parts (ME Smart Cable / Part ME Interface). */
        NATIVE_CABLE_BUS_PASS0,
        /** Empty cable bus (all parts removed): emits no quads and does not taint Pass 0 or Pass 1. */
        EMPTY_BUS,
        /** Unsupported part, facade, dynamic TESR bus, or unknown overlay: keep host rendering. */
        HOST_FALLBACK;

        public boolean isNativeCapturable() {
            return this == NATIVE_OPAQUE_INTERFACE || this == NATIVE_CABLE_BUS_PASS0;
        }

        /**
         * Returns {@code true} when {@code BlockCableBus.canRenderInPass(1)} is guaranteed to emit
         * zero Pass-1 vertices even with {@code AEFeature.AlphaPass=true}, so Forge Pass 1 does not
         * need to invalidate {@code translucentSupported}.
         */
        public boolean isPass1NoOp() {
            return this == NATIVE_CABLE_BUS_PASS0 || this == EMPTY_BUS;
        }

        public boolean coversEmptyForgePass(boolean translucent, boolean drew, int start, int end) {
            if (start != end) return false;
            // AE2 counts attempted draws before culling opaque faces.
            return translucent ? isPass1NoOp() && !drew : isNativeCapturable() || this == EMPTY_BUS;
        }
    }

    /**
     * Immutable snapshot of an AE2 {@code CableBusContainer} state for deterministic qualification
     * and offline testing without live AE2 tile instances.
     */
    public record BusSnapshot(List<String> occupiedPartClassNames, boolean hasFacade, boolean requiresDynamicRender) {
        public BusSnapshot {
            occupiedPartClassNames = occupiedPartClassNames == null ? List.of() : List.copyOf(occupiedPartClassNames);
        }

        public static BusSnapshot empty() {
            return new BusSnapshot(List.of(), false, false);
        }

        public boolean isEmpty() {
            return occupiedPartClassNames.isEmpty() && !hasFacade;
        }
    }

    /** Per-cell disposition lookup inside a 16x16x16 terrain section. */
    @FunctionalInterface
    public interface BlockDispositionAt {
        CaptureDisposition at(int localX, int localY, int localZ);
    }

    /**
     * Build-version-bound sparse snapshot of AE2 block dispositions recorded during chunk meshing
     * (e.g. inside {@code AngelicaChunkBuilderMeshingTask.drawBlock} and attached to
     * {@code ChunkBuildOutput} at {@code finalizeSection}).
     */
    public static final class SectionSnapshot {
        private final int buildTime;
        private final Map<Integer, CaptureDisposition> dispositions;

        SectionSnapshot(int buildTime, Map<Integer, CaptureDisposition> dispositions) {
            this.buildTime = buildTime;
            this.dispositions = dispositions.isEmpty()
                    ? Map.of() : Collections.unmodifiableMap(new HashMap<>(dispositions));
        }

        public int buildTime() {
            return buildTime;
        }

        public boolean isEmpty() {
            return dispositions.isEmpty();
        }

        public boolean coversOpaque(int meshBuildTime) {
            return buildTime == meshBuildTime && !dispositions.containsValue(CaptureDisposition.HOST_FALLBACK);
        }

        public CaptureDisposition at(int localX, int localY, int localZ) {
            if ((localX | localY | localZ) < 0 || localX >= 16 || localY >= 16 || localZ >= 16) {
                return CaptureDisposition.NOT_AE2;
            }
            return dispositions.getOrDefault(cellKey(localX, localY, localZ), CaptureDisposition.NOT_AE2);
        }

        public static SectionSnapshotBuilder builder() {
            return new SectionSnapshotBuilder();
        }

        private static int cellKey(int localX, int localY, int localZ) {
            return (localX & 15) | ((localY & 15) << 4) | ((localZ & 15) << 8);
        }
    }

    /**
     * Accumulates per-cell AE2 dispositions while a section is being meshed. Uses a SeqLock-style
     * before/after check so concurrent main-thread mutations on {@code TileCableBus} (such as a
     * player removing a facade while a worker thread is drawing) conservatively downgrade to
     * {@link CaptureDisposition#HOST_FALLBACK}.
     */
    public static final class SectionSnapshotBuilder {
        private final Map<Integer, CaptureDisposition> dispositions = new HashMap<>();

        SectionSnapshotBuilder() {}

        public void recordBlock(int localX, int localY, int localZ,
                CaptureDisposition beforeDraw, CaptureDisposition afterDraw) {
            if (beforeDraw == null || beforeDraw == CaptureDisposition.NOT_AE2) {
                if (afterDraw == null || afterDraw == CaptureDisposition.NOT_AE2) return;
            }
            CaptureDisposition resolved = (beforeDraw != afterDraw || beforeDraw == null)
                    ? CaptureDisposition.HOST_FALLBACK : beforeDraw;
            int key = SectionSnapshot.cellKey(localX, localY, localZ);
            dispositions.merge(key, resolved, (prev, next) ->
                    (prev == CaptureDisposition.HOST_FALLBACK || next == CaptureDisposition.HOST_FALLBACK || prev != next)
                            ? CaptureDisposition.HOST_FALLBACK : next);
        }

        public SectionSnapshot build(int buildTime) {
            return new SectionSnapshot(buildTime, dispositions);
        }
    }

    private Ae2ModelCapture() {}

    public static boolean enabled() { return ENABLED && Loader.isModLoaded("appliedenergistics2"); }

    public static boolean isCableBus(Block block) {
        return BLOCK_CABLE_BUS_ID.equalsIgnoreCase(Block.blockRegistry.getNameForObject(block));
    }

    public static CaptureDisposition inspectBlock(Block block, IBlockAccess blocks, int x, int y, int z) {
        String id = Block.blockRegistry.getNameForObject(block);
        return BLOCK_CABLE_BUS_ID.equalsIgnoreCase(id)
                ? classifyBus(snapshotFromTile(blocks.getTileEntity(x, y, z))) : classify(id, null);
    }

    public static CaptureDisposition inspectCeleritasCableBus(TileEntity meshedTile, TileEntity currentTile) {
        if (meshedTile != currentTile) return CaptureDisposition.HOST_FALLBACK;
        return classifyBus(snapshotFromTile(meshedTile));
    }

    /** Validates the quads emitted by a single Forge block before declaring the section complete. */
    public static boolean coversForgeBlock(int[] raw, int start, int end, int x, int y, int z,
            CaptureDisposition disposition) {
        if (!disposition.isNativeCapturable() || raw == null || start < 0 || end <= start || end > raw.length
                || start % 32 != 0 || end % 32 != 0 || (end - start) > TerrainScene.MAX_MESH_BYTES / Integer.BYTES) {
            return false;
        }
        var bytes = ByteBuffer.allocate((end - start) * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bytes.asIntBuffer().put(raw, start, end - start);
        var source = new TerrainScene.RawSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.CUTOUT, bytes);
        var classified = splitPass0Surface(source, (qx, qy, qz) -> qx == x && qy == y && qz == z
                ? disposition : CaptureDisposition.NOT_AE2);
        return classified.size() == 1 && classified.get(0).layer() == TerrainScene.Layer.MACHINE;
    }

    public static List<TerrainScene.RawSurface> captureCeleritasCutout(TerrainScene.RawSurface source,
            int buildTime, SectionSnapshot snapshot) {
        // A missing snapshot cannot even tell whether a bus still occupies the cell in the live world.
        if (snapshot == null || snapshot.buildTime() != buildTime) {
            return List.of(new TerrainScene.RawSurface(source.format(), TerrainScene.Layer.HOST_CUTOUT, source.vertices()));
        }
        return snapshot.isEmpty() ? List.of(source) : splitPass0SurfaceVersioned(source, buildTime, snapshot, null);
    }

    /** Qualifies a block registry ID and optional bus snapshot against first-batch AE2 rules. */
    public static CaptureDisposition classify(String registryId, BusSnapshot bus) {
        if (registryId == null) return CaptureDisposition.NOT_AE2;
        if (BLOCK_INTERFACE_ID.equalsIgnoreCase(registryId)) {
            return CaptureDisposition.NATIVE_OPAQUE_INTERFACE;
        }
        if (BLOCK_CABLE_BUS_ID.equalsIgnoreCase(registryId)) {
            return classifyBus(bus);
        }
        return CaptureDisposition.NOT_AE2;
    }

    /** Qualifies an AE2 {@code BlockCableBus} container snapshot. */
    public static CaptureDisposition classifyBus(BusSnapshot bus) {
        if (bus == null) return CaptureDisposition.HOST_FALLBACK;
        if (bus.hasFacade() || bus.requiresDynamicRender()) return CaptureDisposition.HOST_FALLBACK;
        if (bus.occupiedPartClassNames().isEmpty()) return CaptureDisposition.EMPTY_BUS;
        for (String partClass : bus.occupiedPartClassNames()) {
            if (partClass == null || !SUPPORTED_BUS_PART_CLASSES.contains(partClass)) {
                return CaptureDisposition.HOST_FALLBACK;
            }
        }
        return CaptureDisposition.NATIVE_CABLE_BUS_PASS0;
    }

    /**
     * Qualifies a live Minecraft {@link Block} and {@link TileEntity} using safe reflection so the
     * GTNH mod has no hard compile-time dependency on AE2 internals.
     */
    public static CaptureDisposition inspectBlock(Block block, TileEntity tile) {
        if (block == null) return CaptureDisposition.NOT_AE2;
        String id = Block.blockRegistry.getNameForObject(block);
        if (BLOCK_INTERFACE_ID.equalsIgnoreCase(id)) {
            return CaptureDisposition.NATIVE_OPAQUE_INTERFACE;
        }
        if (!BLOCK_CABLE_BUS_ID.equalsIgnoreCase(id)) {
            return CaptureDisposition.NOT_AE2;
        }
        return classifyBus(snapshotFromTile(tile));
    }

    /**
     * Reads occupied part class names, facade presence, and dynamic-TESR flag from an AE2
     * {@code TileCableBus} (or {@code TileCableBusTESR}) instance via reflection. Returns
     * {@code null} on any mismatch so the caller safely falls back to
     * {@link CaptureDisposition#HOST_FALLBACK}.
     */
    public static BusSnapshot snapshotFromTile(TileEntity tile) {
        if (tile == null || tile.isInvalid()) return null;
        try {
            var bridge = ReflectionBridge.forTile(tile.getClass());
            if (bridge == null) return null;
            Object container = bridge.getCableBus.invoke(tile);
            if (container == null) return null;
            boolean requiresDynamic = Boolean.TRUE.equals(bridge.isRequiresDynamicRender.invoke(container));
            Object facades = bridge.getFacadeContainer.invoke(container);
            boolean hasFacade = facades == null || !Boolean.TRUE.equals(bridge.facadeIsEmpty.invoke(facades));
            var parts = new ArrayList<String>(7);
            for (Object dir : bridge.forgeDirections) {
                Object part = bridge.getPart.invoke(container, dir);
                if (part != null) parts.add(part.getClass().getName());
            }
            return new BusSnapshot(parts, hasFacade, requiresDynamic);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /**
     * Version-checked entry point for Angelica / Celeritas {@code uploadMeshes}.
     *
     * <p>When {@code buildSnapshot} matches {@code meshBuildTime}, every cell uses the exact
     * build-time disposition recorded while that mesh was generated (preventing stale facade or
     * unsupported-part quads from leaking into {@code MACHINE} if the player modified the bus
     * before upload). When no version-matched snapshot is available, any cable bus cell observed
     * in {@code liveWorldFallback} is conservatively downgraded to
     * {@link CaptureDisposition#HOST_FALLBACK}; only stateless full-block
     * {@link CaptureDisposition#NATIVE_OPAQUE_INTERFACE} may still enter {@code MACHINE}.
     */
    public static List<TerrainScene.RawSurface> splitPass0SurfaceVersioned(
            TerrainScene.RawSurface source, int meshBuildTime,
            SectionSnapshot buildSnapshot, BlockDispositionAt liveWorldFallback) {
        if (buildSnapshot != null && buildSnapshot.buildTime() == meshBuildTime) {
            return splitPass0Surface(source, buildSnapshot::at);
        }
        if (liveWorldFallback == null) return source == null ? List.of() : List.of(source);
        return splitPass0Surface(source, (x, y, z) -> {
            var live = liveWorldFallback.at(x, y, z);
            if (live == null || live == CaptureDisposition.NOT_AE2
                    || live == CaptureDisposition.NATIVE_OPAQUE_INTERFACE) {
                return live;
            }
            return CaptureDisposition.HOST_FALLBACK;
        });
    }

    /**
     * Splits a Pass-0 {@link TerrainScene.Layer#CUTOUT} (or {@link TerrainScene.Layer#SOLID})
     * surface into:
     * <ul>
     *   <li>{@link TerrainScene.Layer#MACHINE} for verified first-batch AE2 blocks (enabling
     *       {@link TerrainFaceLayers#separate(ByteBuffer, int)} on coplanar cable/interface
     *       overlays under both Forge and Angelica/Celeritas),</li>
     *   <li>{@link TerrainScene.Layer#HOST_CUTOUT} for unsupported AE2 cable buses, facades,
     *       dynamic TESR buses, blocks whose coplanar overlay stack exceeds
     *       {@link #MAX_KNOWN_COPLANAR_LAYERS}, or blocks with any partially overlapping
     *       different-sized coplanar overlay, and</li>
     *   <li>the original {@code source.layer()} for all non-AE2 terrain quads.</li>
     * </ul>
     */
    public static List<TerrainScene.RawSurface> splitPass0Surface(
            TerrainScene.RawSurface source, BlockDispositionAt dispositionAt) {
        if (source == null || dispositionAt == null) return source == null ? List.of() : List.of(source);
        var bytes = source.vertices().slice().order(ByteOrder.LITTLE_ENDIAN);
        var format = source.format();
        int quadBytes = 4 * format.stride;
        if (bytes.remaining() == 0 || bytes.remaining() > TerrainScene.MAX_MESH_BYTES
                || bytes.remaining() % quadBytes != 0) {
            return List.of(source);
        }

        int quadCount = bytes.remaining() / quadBytes;
        // 0 = keep in source.layer(), 1 = MACHINE (native AE2), 2 = HOST_CUTOUT (host fallback)
        byte[] bucket = new byte[quadCount];
        int[] owners = new int[quadCount];
        var fallbackOwners = new BitSet();
        var planes = new HashMap<PlaneKey, List<FaceRect>>();
        var corners = new Vector3f[] {new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f()};
        var normal = new Vector3f();
        var diagonal = new Vector3f();
        var center = new Vector3f();

        boolean sawAe2 = false;
        for (int quad = 0; quad < quadCount; quad++) {
            int offset = quad * quadBytes;
            for (int v = 0; v < 4; v++) {
                format.readPosition(bytes, offset + v * format.stride, corners[v]);
            }
            corners[2].sub(corners[0], normal);
            corners[3].sub(corners[1], diagonal);
            normal.cross(diagonal);
            if (!(normal.lengthSquared() > 1e-12f)) continue;
            normal.normalize();
            center.set(corners[0]).add(corners[1]).add(corners[2]).add(corners[3]).mul(0.25f)
                    .fma(-INWARD, normal);
            if (!insideSection(center.x) || !insideSection(center.y) || !insideSection(center.z)) continue;
            int x = (int) center.x, y = (int) center.y, z = (int) center.z;
            var disposition = dispositionAt.at(x, y, z);
            if (disposition == null || disposition == CaptureDisposition.NOT_AE2) continue;

            sawAe2 = true;
            int owner = 1 + (x | (y << 4) | (z << 8));
            owners[quad] = owner;

            if (!disposition.isNativeCapturable()) {
                bucket[quad] = 2;
                fallbackOwners.set(owner);
                continue;
            }

            // Guard against unknown stacked or partially overlapping coplanar overlays:
            // full-block ME Interface allows at most 1 layer per face; cable bus allows up to 3
            // identical-bounds layers per face, and rejects any different-sized interior overlap
            // (which TerrainFaceLayers.separate cannot separate).
            int maxLayers = disposition == CaptureDisposition.NATIVE_OPAQUE_INTERFACE
                    ? 1 : MAX_KNOWN_COPLANAR_LAYERS;
            var face = PlaneFace.of(owner, corners, normal);
            if (face == null || !recordPlaneFace(planes, face.plane(), face.rect(), maxLayers)) {
                bucket[quad] = 2;
                fallbackOwners.set(owner);
            } else {
                bucket[quad] = 1;
            }
        }

        if (!sawAe2) return List.of(source);

        // Enforce atomic whole-block fallback if any quad in that block failed overlay validation.
        if (!fallbackOwners.isEmpty()) {
            for (int quad = 0; quad < quadCount; quad++) {
                if (owners[quad] != 0 && fallbackOwners.get(owners[quad])) {
                    bucket[quad] = 2;
                }
            }
        }

        int[] counts = new int[3];
        for (byte b : bucket) counts[b]++;
        if (counts[1] == 0 && counts[2] == 0) return List.of(source);

        var targets = new TerrainScene.Layer[] {source.layer(), TerrainScene.Layer.MACHINE, TerrainScene.Layer.HOST_CUTOUT};
        var outBuffers = new ByteBuffer[3];
        var result = new ArrayList<TerrainScene.RawSurface>(3);
        for (int i = 0; i < 3; i++) {
            if (counts[i] == 0) continue;
            outBuffers[i] = ByteBuffer.allocate(counts[i] * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            result.add(TerrainScene.RawSurface.owned(format, targets[i], outBuffers[i]));
        }
        for (int quad = 0; quad < quadCount; quad++) {
            var target = outBuffers[bucket[quad]];
            int write = target.position();
            target.put(write, bytes, quad * quadBytes, quadBytes).position(write + quadBytes);
        }
        for (var surface : result) surface.vertices().flip();
        return result;
    }

    /**
     * Validates a new coplanar rectangle against existing rectangles on the same block plane.
     *
     * @return {@code true} if the rectangle is either disjoint in 2D interior area from all
     *         existing rectangles (e.g. edge-touching cable hub + arms on the same plane) or an
     *         exact-bounds layer within {@code maxLayers}; {@code false} on any partial/smaller
     *         interior overlap or stack depth exceeding {@code maxLayers}.
     */
    private static boolean recordPlaneFace(Map<PlaneKey, List<FaceRect>> planes,
            PlaneKey key, FaceRect rect, int maxLayers) {
        var existing = planes.computeIfAbsent(key, ignored -> new ArrayList<>(4));
        int identicalCount = 1;
        for (var other : existing) {
            if (other.equals(rect)) {
                identicalCount++;
            } else if (other.overlapsInterior(rect)) {
                return false;
            }
        }
        existing.add(rect);
        return identicalCount <= maxLayers;
    }

    /**
     * Transcodes a {@link TerrainScene.RawSurface} into Remix {@link HardcodedVertex} layout and
     * applies {@link TerrainFaceLayers#separate(ByteBuffer, int)} when the layer is
     * {@link TerrainScene.Layer#MACHINE}, mirroring {@code TerrainScene.prepareSurface}.
     */
    public static ByteBuffer prepareMachineVertices(TerrainScene.RawSurface surface) {
        var view = surface.vertices().slice().order(ByteOrder.LITTLE_ENDIAN);
        int count = view.remaining() / surface.format().stride;
        var remix = ByteBuffer.allocate(count * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        surface.format().transcode(view, remix);
        if (surface.layer() == TerrainScene.Layer.MACHINE) {
            TerrainFaceLayers.separate(remix, TerrainFaceLayers.removeIdenticalQuads(remix, count));
        }
        return remix;
    }

    private static boolean insideSection(float value) {
        return value >= 0f && value < 16f;
    }

    private record PlaneKey(int owner, int direction, int plane) {}

    private record FaceRect(int minA, int minB, int maxA, int maxB) {
        boolean overlapsInterior(FaceRect other) {
            return minA < other.maxA && other.minA < maxA
                    && minB < other.maxB && other.minB < maxB;
        }
    }

    private record PlaneFace(PlaneKey plane, FaceRect rect) {
        private static PlaneFace of(int owner, Vector3f[] corners, Vector3f normal) {
            for (int axis = 0; axis < 3; axis++) {
                float n = axis == 0 ? normal.x : axis == 1 ? normal.y : normal.z;
                if (Math.abs(n) < 0.999f) continue;
                int a = (axis + 1) % 3;
                int b = (axis + 2) % 3;
                int minA = Integer.MAX_VALUE, minB = Integer.MAX_VALUE;
                int maxA = Integer.MIN_VALUE, maxB = Integer.MIN_VALUE;
                for (var corner : corners) {
                    int ca = grid(component(corner, a));
                    int cb = grid(component(corner, b));
                    minA = Math.min(minA, ca);
                    maxA = Math.max(maxA, ca);
                    minB = Math.min(minB, cb);
                    maxB = Math.max(maxB, cb);
                }
                if (minA >= maxA || minB >= maxB) return null;
                return new PlaneFace(
                        new PlaneKey(owner, n > 0 ? axis + 1 : -(axis + 1), grid(component(corners[0], axis))),
                        new FaceRect(minA, minB, maxA, maxB));
            }
            return null;
        }

        private static float component(Vector3f v, int axis) {
            return axis == 0 ? v.x : axis == 1 ? v.y : v.z;
        }

        private static int grid(float position) {
            return Math.round(position * 4096f);
        }
    }

    private static final class ReflectionBridge {
        private static final ClassValue<ReflectionBridge> CACHE = new ClassValue<>() {
            @Override
            protected ReflectionBridge computeValue(Class<?> tileClass) {
                return resolve(tileClass);
            }
        };

        final Method getCableBus;
        final Method isRequiresDynamicRender;
        final Method getFacadeContainer;
        final Method facadeIsEmpty;
        final Method getPart;
        final Object[] forgeDirections;

        private ReflectionBridge(Method getCableBus, Method isRequiresDynamicRender, Method getFacadeContainer,
                Method facadeIsEmpty, Method getPart, Object[] forgeDirections) {
            this.getCableBus = getCableBus;
            this.isRequiresDynamicRender = isRequiresDynamicRender;
            this.getFacadeContainer = getFacadeContainer;
            this.facadeIsEmpty = facadeIsEmpty;
            this.getPart = getPart;
            this.forgeDirections = forgeDirections;
        }

        static ReflectionBridge forTile(Class<?> tileClass) {
            return CACHE.get(tileClass);
        }

        private static ReflectionBridge resolve(Class<?> tileClass) {
            try {
                Method getCableBus = tileClass.getMethod("getCableBus");
                Class<?> containerClass = getCableBus.getReturnType();
                Method isDynamic = containerClass.getMethod("isRequiresDynamicRender");
                Method getFacade = containerClass.getMethod("getFacadeContainer");
                Method facadeEmpty = getFacade.getReturnType().getMethod("isEmpty");
                Class<?> dirClass = Class.forName("net.minecraftforge.common.util.ForgeDirection", false,
                        tileClass.getClassLoader());
                Method getPart = containerClass.getMethod("getPart", dirClass);
                Object[] dirs = (Object[]) dirClass.getMethod("values").invoke(null);
                return new ReflectionBridge(getCableBus, isDynamic, getFacade, facadeEmpty, getPart, dirs);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return null;
            }
        }
    }
}
