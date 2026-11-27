package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import org.joml.Vector3f;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

/**
 * First-batch GTNH 2.9.0 Applied Energistics 2 (AE2) capture qualification and Pass-0 cutout
 * classifier for ME Smart Cable ({@code PartCableSmart}) and ME Interface ({@code BlockInterface}
 * and {@code PartInterface}).
 *
 * <p>Reuses {@link TerrainScene.RawSurface}, {@link TerrainScene.Layer#MACHINE} (which triggers
 * {@link TerrainFaceLayers#separate(ByteBuffer, int)} for coplanar channel/status overlays), and
 * {@link TerrainScene.Layer#HOST_CUTOUT} (to preserve host rendering for unsupported parts,
 * facades, dynamic TESR buses, and unknown stacked overlays).
 */
public final class Ae2ModelCapture {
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

    private Ae2ModelCapture() {}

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
     * {@code TileCableBus} instance via reflection. Returns {@code null} on any mismatch so the
     * caller safely falls back to {@link CaptureDisposition#HOST_FALLBACK}.
     */
    static BusSnapshot snapshotFromTile(TileEntity tile) {
        if (tile == null) return null;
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
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Splits a Pass-0 {@link TerrainScene.Layer#CUTOUT} (or {@link TerrainScene.Layer#SOLID})
     * surface into:
     * <ul>
     *   <li>{@link TerrainScene.Layer#MACHINE} for verified first-batch AE2 blocks (enabling
     *       {@link TerrainFaceLayers#separate(ByteBuffer, int)} on coplanar cable/interface
     *       overlays under both Forge and Angelica/Celeritas),</li>
     *   <li>{@link TerrainScene.Layer#HOST_CUTOUT} for unsupported AE2 cable buses, facades,
     *       dynamic TESR buses, or blocks whose coplanar overlay stack exceeds
     *       {@link #MAX_KNOWN_COPLANAR_LAYERS}, and</li>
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
        var coplanarCounts = new HashMap<BlockFaceKey, Integer>();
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

            // Guard against unknown stacked overlays on a native AE2 block:
            // full-block ME Interface allows at most 1 layer per face; cable bus allows up to 3.
            int maxLayers = disposition == CaptureDisposition.NATIVE_OPAQUE_INTERFACE
                    ? 1 : MAX_KNOWN_COPLANAR_LAYERS;
            var faceKey = BlockFaceKey.of(owner, corners, normal);
            if (faceKey == null) {
                bucket[quad] = 2;
                fallbackOwners.set(owner);
                continue;
            }
            int stackDepth = coplanarCounts.merge(faceKey, 1, Integer::sum);
            if (stackDepth > maxLayers) {
                bucket[quad] = 2;
                fallbackOwners.set(owner);
            } else {
                bucket[quad] = 1;
            }
        }

        if (!sawAe2) return List.of(source);

        // Enforce atomic whole-block fallback if any quad in that block exceeded known overlay depth.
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
            result.add(new TerrainScene.RawSurface(format, targets[i], outBuffers[i]));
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
            TerrainFaceLayers.separate(remix, count);
        }
        return remix;
    }

    private static boolean insideSection(float value) {
        return value >= 0f && value < 16f;
    }

    private record BlockFaceKey(int owner, int direction, int plane, int minA, int minB, int maxA, int maxB) {
        private static BlockFaceKey of(int owner, Vector3f[] corners, Vector3f normal) {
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
                return new BlockFaceKey(owner, n > 0 ? axis + 1 : -(axis + 1),
                        grid(component(corners[0], axis)), minA, minB, maxA, maxB);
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
        private static volatile ReflectionBridge cached;
        private static volatile Class<?> cachedTileClass;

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
            if (cachedTileClass == tileClass) return cached;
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
                var bridge = new ReflectionBridge(getCableBus, isDynamic, getFacade, facadeEmpty, getPart, dirs);
                cached = bridge;
                cachedTileClass = tileClass;
                return bridge;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return null;
            }
        }
    }
}
