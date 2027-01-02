package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;

import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.IdentityHashMap;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_POLYGON_STIPPLE;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.system.MemoryUtil.memAddress;

@Lwjgl3Aware
final class GeometryDepthMask implements AutoCloseable {
    private static final int BOUNDS_PADDING = 2;
    // Leave room for the section uniforms within the minimum vertex uniform limit.
    private static final int MAX_SHAPE_INSTANCES = 32;
    private static final int MIN_SHAPE_INSTANCES = 3;
    private static final int MAX_SECTION_DRAWS = 96;
    private final boolean drawId = org.lwjgl.opengl.GL.getCapabilities().GL_ARB_shader_draw_parameters;
    private static final int MATRIX_FLOATS = 16;
    private static final int[] BOX_TRIANGLES = {
            0, 2, 3, 0, 3, 1, 4, 5, 7, 4, 7, 6,
            0, 4, 6, 0, 6, 2, 1, 3, 7, 1, 7, 5,
            0, 1, 5, 0, 5, 4, 2, 6, 7, 2, 7, 3
    };
    private final String vertex = """
            #version 330 core
            %s
            layout(location = 0) in vec3 position;
            uniform vec3 drawOffsets[%d];
            uniform int sectionBatch;
            uniform mat4 modelToClip;
            uniform mat4 shapeToClip[%d];
            uniform bool instancedShapes;
            uniform vec3 sectionOffset;
            uniform bool expandSection;
            void main() {
                // Match the slight expansion in Forge's chunk display lists.
                vec3 vertex = expandSection ? (position + 8.0) * 1.000001 - 8.0 : position;
                mat4 transform = instancedShapes ? shapeToClip[gl_InstanceID] : modelToClip;
                vec3 offset = sectionOffset;
                if (sectionBatch == 1) offset = drawOffsets[gl_InstanceID];
                %s
                gl_Position = transform * vec4(vertex + offset, 1.0);
            }
            """.formatted(drawId ? "#extension GL_ARB_shader_draw_parameters : require" : "",
                    MAX_SECTION_DRAWS, MAX_SHAPE_INSTANCES,
                    drawId ? "if (sectionBatch == 2) offset = drawOffsets[gl_DrawIDARB];" : "");
    private static final String FRAGMENT = """
            #version 330 core
            uniform float glassSurface;
            out vec2 surface;
            void main() {
                surface = vec2(gl_FragCoord.z, glassSurface);
            }
            """;
    private static final int[] STATES = {
            GL_DEPTH_TEST, GL_CULL_FACE, GL_STENCIL_TEST,
            GL_COLOR_LOGIC_OP, GL_POLYGON_OFFSET_FILL, GL_RASTERIZER_DISCARD, GL_SAMPLE_ALPHA_TO_COVERAGE
    };
    private final boolean[] enabled = new boolean[STATES.length];
    private final boolean compatibilityProfile =
            (glGetInteger(GL_CONTEXT_PROFILE_MASK) & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0;
    private final int clipDistances = glGetInteger(GL_MAX_CLIP_DISTANCES);
    private final int program = GlProgram.graphics(vertex, FRAGMENT);
    private final int matrix = glGetUniformLocation(program, "modelToClip");
    private final int shapeMatrices = glGetUniformLocation(program, "shapeToClip[0]");
    private final int instancedShapes = glGetUniformLocation(program, "instancedShapes");
    private final int sectionOffset = glGetUniformLocation(program, "sectionOffset");
    private final int sectionBatch = glGetUniformLocation(program, "sectionBatch");
    private final int drawOffsets = glGetUniformLocation(program, "drawOffsets[0]");
    private final IdentityHashMap<TerrainScene.DepthStorage, SectionDraws> buffers = new IdentityHashMap<>();
    private final ArrayList<SectionDraws> batches = new ArrayList<>();
    private final SectionDraws boxes = new SectionDraws();
    private long savedSectionDraws;

    long savedSectionDraws() { return savedSectionDraws; }
    private final int expandSection = glGetUniformLocation(program, "expandSection");
    private final int glassSurface = glGetUniformLocation(program, "glassSurface");
    private final int vao = glCreateVertexArrays();
    private final int framebuffer = glCreateFramebuffers();
    private final FrustumIntersection frustum = new FrustumIntersection();
    private final Vector3f rasterOffset = new Vector3f();
    private final Matrix4f distantWaterProjection = new Matrix4f();
    private final FloatBuffer matrixBuffer = ByteBuffer.allocateDirect(MATRIX_FLOATS * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final boolean batchShapeDraws;
    private FloatBuffer shapeMatrixBuffer;
    private int boundBuffer;
    private int depth;
    private int waterGlassSurfaces;
    private int attachedColorTexture;
    private int sectionBounds;
    private int width;
    private int height;
    private final ShapeBatch cachedShapes = new ShapeBatch();
    private final ShapeBatch partialShapes = new ShapeBatch();
    private final ShapeDepthDamage dirtyRegion = new ShapeDepthDamage();
    private final ShapeDepthRegion projected = new ShapeDepthRegion();
    private static final boolean PARTIAL_SHAPE_DEPTH = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.partialShapeDepth", "true"));
    private static final boolean MIXED_SHAPE_DEPTH_REPAIR =
            Boolean.getBoolean("rtxremix.gtnh.mixedShapeDepthRepair");
    private long partialShapeMasks, mixedShapeMasks, splitShapeMasks, skippedShapeParts, skippedMachineSections;
    private int lastSectionDrawCalls, lastShapeDrawCalls, lastSubmittedSections, lastQueuedShapeParts;
    private final List<TerrainScene.DepthGeometry> partialSections = new ArrayList<>();
    private final int[] changedSectionSlots = new int[16];
    private final int[] opticsSpans = new int[9];
    private final SectionMask cachedSections = new SectionMask();
    private static final boolean PARTIAL_OPTICS = Boolean.getBoolean("rtxremix.gtnh.partialOpticsDepth");
    private final List<TerrainScene.DepthGeometry> partialGlass = new ArrayList<>(), partialClear = new ArrayList<>();
    private long partialSectionMasks, skippedSectionMeshes;
    private long reusedTranslucentMasks;
    private long reusedDistantWaterMasks;
    private long distantWaterDraws;
    private long reusedShapeMasks;
    private long reusedSectionMasks;
    private static final boolean REUSE_SECTION_MASKS = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.reuseSectionDepthMasks", "true"));
    private long savedShapeDraws;
    private static final boolean REUSE_SHAPE_MASKS = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.reuseShapeDepthMasks", "true"));
    private final boolean reuseTranslucentMasks = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.reuseTranslucentMasks", "true"));

    GeometryDepthMask() {
        this(RemixClient.booleanProperty("rtxremix.gtnh.batchShapeDepthDraws", true));
    }

    GeometryDepthMask(boolean batchShapeDraws) {
        this.batchShapeDraws = batchShapeDraws;
        glEnableVertexArrayAttrib(vao, 0);
        glVertexArrayAttribFormat(vao, 0, 3, GL_FLOAT, false, 0);
        glVertexArrayAttribBinding(vao, 0, 0);
        glNamedFramebufferDrawBuffer(framebuffer, GL_NONE);
        glNamedFramebufferReadBuffer(framebuffer, GL_NONE);
    }

    int render(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean forgeExpansion) {
        return renderSections(frameWidth, frameHeight, camera, geometry, true, forgeExpansion, true);
    }

    int renderShapes(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> sections, boolean forgeExpansion, ShapeBatch models) {
        lastSectionDrawCalls = 0;
        lastShapeDrawCalls = 0;
        lastSubmittedSections = 0;
        lastQueuedShapeParts = 0;
        boolean hasSections = sections != null && !sections.isEmpty();
        var projection = hasSections ? camera.rasterProjection() : null;
        if (hasSections) {
            frustum.set(projection);
            hasSections = hasVisibleSection(camera, sections);
        }
        if (!hasSections && models.isEmpty()) return 0;
        if (batchShapeDraws && models.count >= MIN_SHAPE_INSTANCES) models.groupByGeometry();
        boolean sectionCandidate = hasSections && REUSE_SECTION_MASKS && (models.isEmpty() || REUSE_SHAPE_MASKS);
        // Forge expansion only affects visible section vertices. Model-only depth uses
        // identical geometry and clip matrices on both hosts, including after frustum culling.
        boolean modelCandidate = !hasSections && REUSE_SHAPE_MASKS;
        // Model transforms alone do not include the camera-relative offsets of terrain sections.
        boolean cacheSections = sectionCandidate && cacheSectionView(camera);
        boolean sameSize = width == frameWidth && height == frameHeight;
        boolean sameSections = cacheSections && sameSize
                && cachedSections.matchesLayer(camera, Layer.MACHINES, sections, forgeExpansion);
        boolean cacheModels = modelCandidate && standardSectionDepthState();
        boolean changedSections = !sameSections && PARTIAL_SHAPE_DEPTH && cacheSections && sameSize
                && cachedSections.layer == Layer.MACHINES && cachedSections.texture != 0
                && cachedSections.forgeExpansion == forgeExpansion && cachedSections.matchesView(camera);
        if (sameSections || changedSections || (cacheModels && sameSize && !cachedSections.hasView)) {
            int first = cachedShapes.commonPrefix(models);
            boolean sameModels = first == models.count && first == cachedShapes.count;
            if (!changedSections && sameModels) {
                if (sameSections) reusedSectionMasks++;
                else reusedShapeMasks++;
                return depth;
            }
            int commands = models.count + (hasSections ? sections.size() : 0);
            boolean mixedChange = changedSections && !sameModels;
            boolean canRepair = canRepairShapes(PARTIAL_SHAPE_DEPTH, MIXED_SHAPE_DEPTH_REPAIR,
                    REUSE_SHAPE_MASKS, changedSections, sameSections, sameModels, !cachedShapes.isEmpty());
            if (commands >= 32 && canRepair) {
                try {
                    dirtyRegion.reset(width, height);
                    if ((!changedSections || includeChanges(camera, cachedSections.primary, sections))
                            && models.collectPartial(cachedShapes, first, partialShapes, dirtyRegion, projected,
                                    width, height, commands)) {
                        int visible = hasSections ? collectPartialSections(camera, sections, partialSections) : 0;
                        int total = visible + models.count;
                        // Hidden sections must not make an expensive repair look cheap.
                        if (total >= 32 && partialSections.size() + partialShapes.count <= total / 2) {
                            int rendered = renderShapeLayer(camera, partialSections, forgeExpansion, partialShapes,
                                    dirtyRegion, width, height);
                            if (rendered != 0) {
                                if (changedSections) {
                                    recordSectionLayer(camera, Layer.MACHINES, sections, forgeExpansion, true);
                                }
                                if (!sameModels) {
                                    cachedShapes.replaceChanged(models, partialShapes);
                                }
                                partialShapeMasks++;
                                if (mixedChange) mixedShapeMasks++;
                                if (dirtyRegion.count() > 1) splitShapeMasks++;
                                skippedShapeParts += models.count - partialShapes.count;
                                skippedMachineSections += visible - partialSections.size();
                            } else invalidateCache();
                            return rendered;
                        }
                    }
                } catch (RuntimeException | Error failure) {
                    invalidateCache();
                    throw failure;
                } finally {
                    partialShapes.clear();
                    partialSections.clear();
                }
            }
        }
        int rendered = renderShapeLayer(camera, hasSections ? sections : List.of(), forgeExpansion, models,
                null, frameWidth, frameHeight);
        if (rendered != 0) {
            if (sectionCandidate) {
                recordSectionLayer(camera, Layer.MACHINES, sections, forgeExpansion, cacheSections);
            }
            if (cacheModels || cacheSections) cachedShapes.copyFrom(models);
        }
        return rendered;
    }

    static boolean canRepairShapes(boolean partialEnabled, boolean mixedEnabled, boolean reuseShapes,
            boolean changedSections, boolean sameSections, boolean sameModels, boolean hasCachedShapes) {
        if (!partialEnabled) return false;
        if (changedSections) {
            return sameModels || (mixedEnabled && reuseShapes);
        }
        return sameSections || hasCachedShapes;
    }

    // Reject any GL buffer name shared by distinct immutable entries unless both belong
    // to the same live paged DepthStorage (whose allocator guarantees disjoint ranges).
    static boolean recycledStandaloneBuffer(TerrainScene.DepthGeometry old, TerrainScene.DepthGeometry next) {
        return old != next && old.buffer() == next.buffer()
                && (old.storage() == null || old.storage() != next.storage());
    }

    // Removed geometry may uncover any unchanged occluder in the cleared area.
    // Retain unprojectable candidates and preserve each material's draw order.
    private int collectPartialSections(SceneCamera camera, List<TerrainScene.DepthGeometry> sections,
            List<TerrainScene.DepthGeometry> output) {
        if (sections == null) return 0;
        int visible = 0;
        for (var mesh : sections) {
            if (!visibleMesh(camera, mesh)) continue;
            visible++;
            if (projected.project(width, height, camera.rasterProjection(), mesh.bounds(), rasterOffset)
                    && !dirtyRegion.overlaps(projected)) continue;
            output.add(mesh);
        }
        return visible;
    }

    private int renderShapeLayer(SceneCamera camera, List<TerrainScene.DepthGeometry> sections, boolean forgeExpansion,
            ShapeBatch models, ShapeDepthDamage region, int frameWidth, int frameHeight) {
        boolean withSections = !sections.isEmpty();
        return render(frameWidth, frameHeight, withSections, withSections && forgeExpansion,
                SurfaceMode.DEPTH_ONLY, region, () -> {
            if (withSections) {
                setTransform(camera.rasterProjection());
                // Partial lists have already passed the same frustum and region checks.
                drawSections(camera, sections, region == null);
                if (!models.isEmpty()) {
                    glDisable(GL_CULL_FACE);
                    glUniform1i(expandSection, 0);
                    glUniform3f(sectionOffset, 0, 0, 0);
                }
            }
            drawShapeModels(models);
        });
    }

    long skippedMachineSections() { return skippedMachineSections; }
    long reusedShapeMasks() { return reusedShapeMasks; }
    long partialShapeMasks() { return partialShapeMasks; }
    long mixedShapeMasks() { return mixedShapeMasks; }
    long splitShapeMasks() { return splitShapeMasks; }
    long skippedShapeParts() { return skippedShapeParts; }
    long reusedSectionMasks() { return reusedSectionMasks; }
    int lastSectionDrawCalls() { return lastSectionDrawCalls; }
    int lastShapeDrawCalls() { return lastShapeDrawCalls; }
    int lastDrawCalls() { return lastSectionDrawCalls + lastShapeDrawCalls; }
    int lastSubmittedSections() { return lastSubmittedSections; }
    int lastQueuedShapeParts() { return lastQueuedShapeParts; }

    long savedShapeDraws() { return savedShapeDraws; }

    private void drawShapeModels(ShapeBatch models) {
        lastQueuedShapeParts += models.count;
        for (int first = 0; first < models.count;) {
            var shape = models.draws.get(first);
            int end = first + 1;
            if (batchShapeDraws) {
                int limit = Math.min(models.count, first + MAX_SHAPE_INSTANCES);
                while (end < limit && shape.sharesGeometry(models.draws.get(end))) end++;
            }
            int instances = end - first;
            if (instances < MIN_SHAPE_INSTANCES) {
                setTransform(shape.transform);
                draw(shape.buffer, shape.vertices);
                lastShapeDrawCalls++;
                end = first + 1;
            } else {
                if (shapeMatrixBuffer == null) {
                    shapeMatrixBuffer = ByteBuffer.allocateDirect(MAX_SHAPE_INSTANCES * MATRIX_FLOATS * Float.BYTES)
                            .order(ByteOrder.nativeOrder()).asFloatBuffer();
                }
                shapeMatrixBuffer.limit(instances * MATRIX_FLOATS);
                for (int index = first; index < end; index++) {
                    models.draws.get(index).transform.get((index - first) * MATRIX_FLOATS, shapeMatrixBuffer);
                }
                glUniformMatrix4fv(shapeMatrices, false, shapeMatrixBuffer);
                bindPositionBuffer(shape.buffer);
                glUniform1i(instancedShapes, 1);
                try {
                    glDrawArraysInstanced(GL_TRIANGLES, 0, shape.vertices, instances);
                    lastShapeDrawCalls++;
                } finally {
                    glUniform1i(instancedShapes, 0);
                }
                savedShapeDraws += instances - 1;
            }
            first = end;
        }
    }

    private boolean standardShapeDepthState() {
        if (glGetInteger(GL_CLIP_ORIGIN) != GL_LOWER_LEFT || glGetInteger(GL_CLIP_DEPTH_MODE) != GL_NEGATIVE_ONE_TO_ONE
                || glIsEnabled(GL_DEPTH_CLAMP) || (compatibilityProfile && glIsEnabled(GL_POLYGON_STIPPLE))) {
            return false;
        }
        try (var stack = MemoryStack.stackPush()) {
            var depthRange = stack.mallocDouble(2);
            var polygon = stack.callocInt(2);
            glGetDoublev(GL_DEPTH_RANGE, depthRange);
            // Core contexts expose a single polygon mode. Compatibility profiles can differ by face.
            nglGetIntegerv(GL_POLYGON_MODE, memAddress(polygon));
            return depthRange.get(0) == 0 && depthRange.get(1) == 1
                    && polygon.get(0) == GL_FILL && (!compatibilityProfile || polygon.get(1) == GL_FILL);
        }
    }

    private boolean standardSectionDepthState() {
        if (!standardShapeDepthState() || glIsEnabled(GL_POLYGON_SMOOTH)) return false;
        for (int i = 0; i < clipDistances; i++) {
            if (glIsEnabled(GL_CLIP_DISTANCE0 + i)) return false;
        }
        return true;
    }

    /** Ordered visible replay commands. Matrices are copied because callers reuse their scratch transforms. */
    static final class ShapeBatch {
        private final List<ShapeDraw> draws = new ArrayList<>();
        private int count;
        // Limit CPU work when a camera change moves the entire batch.
        private final int[] changed = new int[16];
        private int changes;

        boolean isEmpty() { return count == 0; }
        int count() { return count; }

        void clear() {
            for (int i = 0; i < count; i++) {
                var draw = draws.get(i);
                draw.mesh = null;
                draw.bounds = null;
            }
            count = 0;
        }

        void add(Object mesh, int buffer, int vertices, Matrix4fc transform) {
            add(mesh, buffer, vertices, transform, DepthBounds.UNBOUNDED);
        }

        int add(Object mesh, int buffer, int vertices, Matrix4fc transform, DepthBounds bounds) {
            if (count == draws.size()) draws.add(new ShapeDraw());
            draws.get(count++).set(mesh, buffer, vertices, transform, bounds);
            return count - 1;
        }

        boolean matches(int slot, Object mesh, Matrix4fc transform) {
            if (slot < 0 || slot >= count) return false;
            var draw = draws.get(slot);
            return draw.mesh == mesh && draw.transform.equals(transform);
        }

        void copyFrom(ShapeBatch source) {
            clear();
            for (int i = 0; i < source.count; i++) {
                var draw = source.draws.get(i);
                add(draw.mesh, draw.buffer, draw.vertices, draw.transform, draw.bounds);
            }
        }

        /** Groups interleaved entity/chest parts by (buffer, vertices) to maximize instanced draws. */
        void groupByGeometry() {
            // Skip sorting when already grouped (common fast path for single-mesh batches).
            boolean needsGroup = false;
            for (int i = 1; i < count; i++) {
                var current = draws.get(i);
                var prev = draws.get(i - 1);
                if (current.buffer < prev.buffer
                        || (current.buffer == prev.buffer && current.vertices < prev.vertices)) {
                    needsGroup = true;
                    break;
                }
            }
            if (!needsGroup) return;
            if (count > 64) {
                draws.subList(0, count).sort(ShapeDraw::compareGeometry);
                return;
            }
            // Insertion sort is zero-allocation and O(n) for small or nearly-sorted batches.
            for (int i = 1; i < count; i++) {
                var key = draws.get(i);
                int j = i - 1;
                while (j >= 0) {
                    var other = draws.get(j);
                    if (other.buffer < key.buffer
                            || (other.buffer == key.buffer && other.vertices <= key.vertices)) break;
                    draws.set(j + 1, other);
                    j--;
                }
                draws.set(j + 1, key);
            }
        }

        int commonPrefix(ShapeBatch other) {
            int i = 0, limit = Math.min(count, other.count);
            while (i < limit && draws.get(i).same(other.draws.get(i))) i++;
            return i;
        }

        void replaceChanged(ShapeBatch source, ShapeBatch replay) {
            if (count != source.count) {
                copyFrom(source);
                return;
            }
            // Unchanged commands retain their projected bounds across animations.
            for (int slot = 0; slot < replay.changes; slot++) {
                int i = replay.changed[slot];
                var draw = source.draws.get(i);
                draws.get(i).set(draw.mesh, draw.buffer, draw.vertices, draw.transform, draw.bounds);
            }
        }

        // Scratch state is caller-owned. Only a small, well-bounded change can repair an
        // existing depth texture. Additions and removals may shift an unchanged suffix.
        boolean collectPartial(ShapeBatch old, int first, ShapeBatch replay, ShapeDepthDamage dirty,
                ShapeDepthRegion scratch, int width, int height, int commands) {
            int end = count, oldEnd = old.count;
            while (end > first && oldEnd > first && draws.get(end - 1).same(old.draws.get(oldEnd - 1))) {
                end--;
                oldEnd--;
            }
            boolean shifted = count != old.count;
            replay.changes = 0;
            if (shifted) {
                if (Math.max(end, oldEnd) - first > Math.min(commands / 4, replay.changed.length)) return false;
                for (int i = first; i < oldEnd; i++) {
                    var previous = old.draws.get(i);
                    for (int j = first; j < end; j++) {
                        if (previous.recycledBuffer(draws.get(j))) return false;
                    }
                }
            } else {
                // Sorting by geometry separates the lid and knob of a single animated chest.
                for (int i = first; i < end; i++) {
                    var current = draws.get(i);
                    var previous = old.draws.get(i);
                    if (current.same(previous)) continue;
                    if (replay.changes >= Math.min(commands / 4, replay.changed.length)) return false;
                    replay.changed[replay.changes++] = i;
                }
                for (int a = 0; a < replay.changes; a++) {
                    var previous = old.draws.get(replay.changed[a]);
                    for (int b = 0; b < replay.changes; b++) {
                        if (previous.recycledBuffer(draws.get(replay.changed[b]))) return false;
                    }
                }
            }
            // The caller may already have included changed machine sections.
            for (int j = 0; j < (shifted ? oldEnd - first : replay.changes); j++) {
                int i = shifted ? first + j : replay.changed[j];
                if (!old.draws.get(i).project(scratch, width, height)) return false;
                dirty.include(scratch);
            }
            for (int j = 0; j < (shifted ? end - first : replay.changes); j++) {
                int i = shifted ? first + j : replay.changed[j];
                if (!draws.get(i).project(scratch, width, height)) return false;
                dirty.include(scratch);
            }
            if (!dirty.finish(width, height, true)) return false;
            // A departing part can uncover an unchanged part. Replay every possible occluder
            // in the dirty rectangle, preserving the original order and the instancing path.
            int slot = 0;
            for (int i = 0; i < count; i++) {
                var draw = draws.get(i);
                boolean modified = shifted ? i >= first && i < end
                        : slot < replay.changes && i == replay.changed[slot];
                if (modified) {
                    slot++;
                } else {
                    int previous = i < first ? i : i + oldEnd - end;
                    if (old.draws.get(previous).outside(dirty, width, height)) continue;
                }
                if (replay.count >= commands / 2) return false;
                replay.add(draw.mesh, draw.buffer, draw.vertices, draw.transform, draw.bounds);
            }
            return true;
        }

        private static final class ShapeDraw {
            private final Matrix4f transform = new Matrix4f();
            private Object mesh;
            private int buffer;
            private int vertices;

            private DepthBounds bounds;
            private ShapeDepthRegion projection;
            private boolean projected;

            void set(Object mesh, int buffer, int vertices, Matrix4fc transform, DepthBounds bounds) {
                this.mesh = mesh;
                this.buffer = buffer;
                this.vertices = vertices;
                this.bounds = bounds;
                this.transform.set(transform);
                projected = false;
            }

            // Called only on matching cached commands at the same viewport dimensions.
            boolean outside(ShapeDepthDamage dirty, int width, int height) {
                if (!projected) {
                    if (projection == null) projection = new ShapeDepthRegion();
                    projected = project(projection, width, height);
                }
                return projected && !dirty.overlaps(projection);
            }

            private boolean same(ShapeDraw other) {
                return mesh == other.mesh && sharesGeometry(other) && transform.equals(other.transform)
                        && (bounds == other.bounds || (bounds != null && bounds.equals(other.bounds)));
            }

            private boolean recycledBuffer(ShapeDraw other) {
                return mesh != other.mesh && buffer == other.buffer;
            }

            private boolean project(ShapeDepthRegion region, int width, int height) {
                return region.project(width, height, transform, bounds);
            }

            private boolean sharesGeometry(ShapeDraw other) {
                return buffer == other.buffer && vertices == other.vertices;
            }

            private static int compareGeometry(ShapeDraw a, ShapeDraw b) {
                int cmp = Integer.compare(a.buffer, b.buffer);
                return cmp != 0 ? cmp : Integer.compare(a.vertices, b.vertices);
            }
        }
    }

    int renderWater(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean forgeExpansion) {
        if (geometry == null || geometry.isEmpty()) return 0;
        boolean cacheable = reuseTranslucentMasks && stableSectionView(frameWidth, frameHeight, camera);
        if (cacheable && cachedSections.matches(camera, geometry, List.of(), List.of(), forgeExpansion, SurfaceMode.DEPTH_ONLY, 0f)) {
            return reusedTranslucentMask();
        }
        int mask = cacheable ? repairSections(camera, Layer.OPTICS, forgeExpansion, SurfaceMode.DEPTH_ONLY,
                geometry, null, null) : 0;
        if (mask == 0) mask = render(frameWidth, frameHeight, camera, geometry, forgeExpansion);
        if (mask != 0 && reuseTranslucentMasks) {
            cachedSections.recordView(camera);
            if (cacheable || (width == frameWidth && height == frameHeight && standardSectionDepthState())) {
                cachedSections.save(mask, geometry, List.of(), List.of(), forgeExpansion, SurfaceMode.DEPTH_ONLY, 0f);
            }
        }
        return mask;
    }

    int renderPhysicalTranslucency(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> water, List<TerrainScene.DepthGeometry> glass,
            List<TerrainScene.DepthGeometry> clearGlass, int previewDepth, boolean forgeExpansion) {
        // TerrainComposite reads terrainPreviewDepth live on texture unit 17, so the RG32F
        // depth/classification mask is purely geometric and can be reused even with clear glass.
        var activeClearGlass = previewDepth != 0 && clearGlass != null ? clearGlass : List.<TerrainScene.DepthGeometry>of();
        boolean cacheable = reuseTranslucentMasks && stableSectionView(frameWidth, frameHeight, camera);
        if (cacheable && cachedSections.matches(camera, water, glass, activeClearGlass, forgeExpansion, SurfaceMode.WATER_GLASS, 0f)) {
            return reusedTranslucentMask();
        }
        var projection = camera.rasterProjection();
        frustum.set(projection);
        boolean hasWater = hasVisibleSection(camera, water);
        boolean hasGlass = hasVisibleSection(camera, glass);
        boolean hasClearGlass = !activeClearGlass.isEmpty() && hasVisibleSection(camera, activeClearGlass);
        if (!hasWater && !hasGlass && !hasClearGlass) return 0;
        int mask = cacheable && PARTIAL_OPTICS ? repairSections(camera, Layer.OPTICS, forgeExpansion,
                SurfaceMode.WATER_GLASS, water, glass, activeClearGlass) : 0;
        if (mask == 0) {
            mask = render(frameWidth, frameHeight, true, forgeExpansion, SurfaceMode.WATER_GLASS,
                    () -> drawSectionLayers(camera, hasWater ? water : null, hasGlass ? glass : null,
                            hasClearGlass ? activeClearGlass : null, true));
        }
        if (reuseTranslucentMasks) {
            cachedSections.recordView(camera);
            if (mask != 0 && (cacheable || (width == frameWidth && height == frameHeight && standardSectionDepthState()))) {
                cachedSections.save(mask, water, glass, activeClearGlass, forgeExpansion, SurfaceMode.WATER_GLASS, 0f);
            }
        }
        return mask;
    }

    private void drawSectionLayers(SceneCamera camera, List<TerrainScene.DepthGeometry> primary,
            List<TerrainScene.DepthGeometry> glass, List<TerrainScene.DepthGeometry> clear, boolean cull) {
        setTransform(camera.rasterProjection());
        // GL_LESS resolves ties in this exact order for full and partial replays.
        if (sizeOf(primary) > 0) drawSections(camera, primary, cull);
        if (sizeOf(glass) > 0) {
            glUniform1f(glassSurface, 1f);
            drawSections(camera, glass, cull);
        }
        if (sizeOf(clear) > 0) {
            glUniform1f(glassSurface, 2f);
            drawSections(camera, clear, cull);
        }
    }

    String sectionRepairStats() {
        return partialSectionMasks + " repairs / " + skippedSectionMeshes + " visible meshes skipped";
    }

    // Only called after a complete-mask miss at the same size and with standard
    // raster state. No view, storage or material transition may reuse old pixels.
    private int repairSections(SceneCamera camera, Layer layer, boolean expanded, SurfaceMode mode,
            List<TerrainScene.DepthGeometry> primary, List<TerrainScene.DepthGeometry> glass,
            List<TerrainScene.DepthGeometry> clear) {
        if (!PARTIAL_SHAPE_DEPTH || cachedSections.layer != layer || !cachedSections.matchesView(camera)
                || cachedSections.texture == 0 || cachedSections.mode != mode || cachedSections.farPlane != 0f
                || cachedSections.forgeExpansion != expanded) return 0;
        int size = sizeOf(primary) + sizeOf(glass) + sizeOf(clear);
        if (size < 32) return 0;
        frustum.set(camera.rasterProjection());
        dirtyRegion.reset(width, height);
        if (!includeChanges(camera, cachedSections.primary, primary, 0)
                || !includeChanges(camera, cachedSections.glass, glass, 3)
                || !includeChanges(camera, cachedSections.clearGlass, clear, 6)
                || hasCrossLayerRecycledBuffer(cachedSections.primary, primary, 0, cachedSections.glass, glass, 3)
                || hasCrossLayerRecycledBuffer(cachedSections.primary, primary, 0, cachedSections.clearGlass, clear, 6)
                || hasCrossLayerRecycledBuffer(cachedSections.glass, glass, 3, cachedSections.clearGlass, clear, 6)
                || !dirtyRegion.finish(width, height, mode == SurfaceMode.DEPTH_ONLY)) return 0;
        try {
            int visible = collectPartialSections(camera, primary, partialSections)
                    + collectPartialSections(camera, glass, partialGlass)
                    + collectPartialSections(camera, clear, partialClear);
            int replay = partialSections.size() + partialGlass.size() + partialClear.size();
            if (visible < 32 || replay > visible / 2) return 0;
            // The caller publishes all current mesh identities only after drawing.
            cachedSections.texture = 0;
            int result = render(width, height, layer != Layer.FALLBACK, expanded, mode, dirtyRegion,
                    () -> drawSectionLayers(camera, partialSections, partialGlass, partialClear, false));
            if (result != 0) {
                partialSectionMasks++;
                skippedSectionMeshes += visible - replay;
            }
            return result;
        } catch (RuntimeException | Error failure) {
            invalidateCache();
            throw failure;
        } finally {
            partialSections.clear();
            partialGlass.clear();
            partialClear.clear();
        }
    }

    private static int sizeOf(List<?> items) { return items == null ? 0 : items.size(); }

    private boolean includeChanges(SceneCamera camera, List<TerrainScene.DepthGeometry> old,
            List<TerrainScene.DepthGeometry> next) {
        return includeChanges(camera, old, next, -1);
    }

    // Match immutable mesh identities, never recycled GL names or page offsets.
    // A shifted middle span is deliberately treated as entirely changed.
    private boolean includeChanges(SceneCamera camera, List<TerrainScene.DepthGeometry> old,
            List<TerrainScene.DepthGeometry> next, int spanSlot) {
        int first = 0, a = old.size(), b = sizeOf(next);
        while (first < a && first < b && old.get(first) == next.get(first)) first++;
        while (a > first && b > first && old.get(a - 1) == next.get(b - 1)) {
            a--;
            b--;
        }
        int end = Math.max(a, b);
        if (a != b && end - first > 16) return false;
        int changes = 0;
        for (int i = first; i < end; i++) {
            if (a == b && old.get(i) == next.get(i)) continue;
            if (changes >= changedSectionSlots.length) return false;
            changedSectionSlots[changes++] = i;
            if (i < a && !includeSection(camera, old.get(i))) return false;
            if (i < b && !includeSection(camera, next.get(i))) return false;
        }
        if (a == b) {
            for (int x = 0; x < changes; x++) {
                var removed = old.get(changedSectionSlots[x]);
                for (int y = 0; y < changes; y++) {
                    if (recycledStandaloneBuffer(removed, next.get(changedSectionSlots[y]))) return false;
                }
            }
        } else {
            for (int i = first; i < a; i++) {
                var removed = old.get(i);
                for (int j = first; j < b; j++) {
                    if (recycledStandaloneBuffer(removed, next.get(j))) return false;
                }
            }
        }
        if (spanSlot >= 0) {
            opticsSpans[spanSlot] = first;
            opticsSpans[spanSlot + 1] = a;
            opticsSpans[spanSlot + 2] = b;
        }
        return true;
    }

    private boolean hasCrossLayerRecycledBuffer(
            List<TerrainScene.DepthGeometry> oldA, List<TerrainScene.DepthGeometry> nextA, int slotA,
            List<TerrainScene.DepthGeometry> oldB, List<TerrainScene.DepthGeometry> nextB, int slotB) {
        return recycledBetween(oldA, nextA, slotA, oldB, nextB, slotB)
                || recycledBetween(oldB, nextB, slotB, oldA, nextA, slotA);
    }

    private boolean recycledBetween(
            List<TerrainScene.DepthGeometry> oldRemoved, List<TerrainScene.DepthGeometry> nextRemoved, int slotRemoved,
            List<TerrainScene.DepthGeometry> oldAdded, List<TerrainScene.DepthGeometry> nextAdded, int slotAdded) {
        return hasRecycledBufferBetween(
                oldRemoved, nextRemoved, opticsSpans[slotRemoved], opticsSpans[slotRemoved + 1], opticsSpans[slotRemoved + 2],
                oldAdded, nextAdded, opticsSpans[slotAdded], opticsSpans[slotAdded + 1], opticsSpans[slotAdded + 2]);
    }

    static boolean hasRecycledBufferBetween(
            List<TerrainScene.DepthGeometry> oldRemoved, List<TerrainScene.DepthGeometry> nextRemoved,
            int rFirst, int rOld, int rNew,
            List<TerrainScene.DepthGeometry> oldAdded, List<TerrainScene.DepthGeometry> nextAdded,
            int aFirst, int aOld, int aNew) {
        if (rFirst >= rOld || aFirst >= aNew) return false;
        boolean rShifted = rOld != rNew;
        boolean aShifted = aOld != aNew;
        for (int i = rFirst; i < rOld; i++) {
            var removed = oldRemoved.get(i);
            if (!rShifted && removed == nextRemoved.get(i)) continue;
            for (int j = aFirst; j < aNew; j++) {
                var added = nextAdded.get(j);
                if (!aShifted && oldAdded.get(j) == added) continue;
                if (recycledStandaloneBuffer(removed, added)) return true;
            }
        }
        return false;
    }

    private boolean includeSection(SceneCamera camera, TerrainScene.DepthGeometry mesh) {
        if (!visibleMesh(camera, mesh)) return true;
        if (!projected.project(width, height, camera.rasterProjection(), mesh.bounds(), rasterOffset)) return false;
        dirtyRegion.include(projected);
        return true;
    }

    private boolean stableSectionView(int frameWidth, int frameHeight, SceneCamera camera) {
        // Avoid GL state queries and geometry snapshots while the camera is moving.
        return width == frameWidth && height == frameHeight
                && cachedSections.matchesView(camera)
                && standardSectionDepthState();
    }

    private int reusedTranslucentMask() {
        reusedTranslucentMasks++;
        return cachedSections.texture;
    }

    long reusedTranslucentMasks() { return reusedTranslucentMasks; }
    long reusedDistantWaterMasks() { return reusedDistantWaterMasks; }
    long distantWaterDraws() { return distantWaterDraws; }

    void invalidateCache() {
        cachedShapes.clear();
        cachedSections.clear();
    }

    private enum Layer { OPTICS, FALLBACK, LEAVES, MACHINES }

    private final class SectionMask {
        private final Matrix4f projection = new Matrix4f();
        private final List<TerrainScene.DepthGeometry> primary = new ArrayList<>();
        private final List<TerrainScene.DepthGeometry> glass = new ArrayList<>();
        private final List<TerrainScene.DepthGeometry> clearGlass = new ArrayList<>();
        private double x, y, z;
        private boolean hasView;
        private boolean forgeExpansion;
        private Layer layer = Layer.OPTICS;
        private int[] boxOrigins;
        private int boxCount;
        private SurfaceMode mode;
        private float farPlane;
        private int texture;

        void clear() {
            texture = 0;
            hasView = false;
            layer = Layer.OPTICS;
            boxCount = 0;
            farPlane = 0f;
            primary.clear();
            glass.clear();
            clearGlass.clear();
        }

        void recordView(SceneCamera camera) {
            projection.set(camera.rasterProjection());
            x = camera.renderX();
            y = camera.renderY();
            z = camera.renderZ();
            hasView = true;
        }

        void save(int texture, List<TerrainScene.DepthGeometry> primary, List<TerrainScene.DepthGeometry> glass,
                List<TerrainScene.DepthGeometry> clearGlass, boolean forgeExpansion, SurfaceMode mode, float farPlane) {
            this.forgeExpansion = forgeExpansion;
            this.mode = mode;
            this.farPlane = farPlane;
            this.primary.clear();
            this.glass.clear();
            this.clearGlass.clear();
            if (primary != null) for (var mesh : primary) this.primary.add(mesh);
            if (glass != null) for (var mesh : glass) this.glass.add(mesh);
            if (clearGlass != null) for (var mesh : clearGlass) this.clearGlass.add(mesh);
            this.texture = texture;
        }

        boolean matchesView(SceneCamera camera) {
            return hasView && x == camera.renderX() && y == camera.renderY() && z == camera.renderZ()
                    && projection.equals(camera.rasterProjection());
        }

        boolean matches(SceneCamera cullingCamera, List<TerrainScene.DepthGeometry> primary,
                List<TerrainScene.DepthGeometry> glass,
                List<TerrainScene.DepthGeometry> clearGlass, boolean forgeExpansion, SurfaceMode mode, float farPlane) {
            return layer == Layer.OPTICS && texture != 0 && this.mode == mode && this.forgeExpansion == forgeExpansion
                    && Float.floatToRawIntBits(this.farPlane) == Float.floatToRawIntBits(farPlane)
                    && sameMeshes(cullingCamera, this.primary, primary) && sameMeshes(cullingCamera, this.glass, glass)
                    && sameMeshes(cullingCamera, this.clearGlass, clearGlass);
        }

        // drawSectionBounds consumes only the ordered integer origins, never the owner or version.
        // Copy the coordinates because the host reuses its list. Avoid retaining chunk owners.
        void saveBounds(List<TerrainSection.Build> boxes) {
            int count = boxes == null ? 0 : boxes.size();
            if (count == 0) return;
            if (boxOrigins == null || count > boxOrigins.length / 3) {
                boxOrigins = new int[Math.multiplyExact(3, count)];
            }
            for (int i = 0; i < count; i++) {
                var box = boxes.get(i);
                boxOrigins[3 * i] = box.x();
                boxOrigins[3 * i + 1] = box.y();
                boxOrigins[3 * i + 2] = box.z();
            }
            boxCount = count;
        }

        boolean matchesBounds(SceneCamera camera, List<TerrainSection.Build> boxes) {
            int count = boxes == null ? 0 : boxes.size();
            int i = 0, j = 0;
            boolean testing = false;
            while (i < boxCount || j < count) {
                var box = j < count ? boxes.get(j) : null;
                if (i < boxCount && box != null && boxOrigins[3 * i] == box.x()
                        && boxOrigins[3 * i + 1] == box.y() && boxOrigins[3 * i + 2] == box.z()) {
                    i++;
                    j++;
                    continue;
                }
                if (!testing) {
                    frustum.set(projection);
                    testing = true;
                }
                if (i < boxCount && !visibleBox(camera, boxOrigins[3 * i], boxOrigins[3 * i + 1], boxOrigins[3 * i + 2])) i++;
                else if (box != null && !visibleBox(camera, box.x(), box.y(), box.z())) j++;
                else return false;
            }
            return true;
        }

        boolean matchesLayer(SceneCamera camera, Layer expected, List<TerrainScene.DepthGeometry> meshes, boolean expanded) {
            return layer == expected && texture != 0 && forgeExpansion == expanded && sameMeshes(camera, primary, meshes);
        }

        // Compare ordered draw inputs, skipping only entries the exact same raster
        // frustum would discard. A replaced visible mesh is different even if GL
        // recycled its name. DH draws without section culling and passes null.
        private boolean sameMeshes(SceneCamera camera, List<TerrainScene.DepthGeometry> previous,
                List<TerrainScene.DepthGeometry> current) {
            int n = previous.size(), m = current == null ? 0 : current.size();
            int i = 0, j = 0;
            boolean testing = false;
            while (i < n || j < m) {
                var old = i < n ? previous.get(i) : null;
                var next = j < m ? current.get(j) : null;
                if (old == next) {
                    i++;
                    j++;
                    continue;
                }
                if (camera == null) return false;
                if (!testing) {
                    frustum.set(projection);
                    testing = true;
                }
                if (old != null && !visibleMesh(camera, old)) i++;
                else if (next != null && !visibleMesh(camera, next)) j++;
                else return false;
            }
            return true;
        }
    }

    private boolean visibleMesh(SceneCamera camera, TerrainScene.DepthGeometry mesh) {
        camera.rasterOffset(mesh.x(), mesh.y(), mesh.z(), rasterOffset);
        return meshInFrustum(frustum, mesh, rasterOffset.x, rasterOffset.y, rasterOffset.z);
    }

    private boolean visibleBox(SceneCamera camera, int x, int y, int z) {
        camera.rasterOffset(x, y, z, rasterOffset);
        return sectionInFrustum(frustum, rasterOffset.x, rasterOffset.y, rasterOffset.z);
    }

    int renderTranslucentFallback(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, List<TerrainSection.Build> unresolved, boolean forgeExpansion) {
        if ((geometry == null || geometry.isEmpty()) && (unresolved == null || unresolved.isEmpty())) return 0;
        boolean cache = reuseTranslucentMasks && cacheSectionView(camera);
        if (cache && width == frameWidth && height == frameHeight
                && cachedSections.matchesLayer(camera, Layer.FALLBACK, geometry, forgeExpansion)
                && cachedSections.matchesBounds(camera, unresolved)) return reusedTranslucentMask();
        var projection = camera.rasterProjection();
        frustum.set(projection);
        boolean hasGeometry = hasVisibleSection(camera, geometry);
        boolean hasUnresolved = hasVisibleBounds(camera, unresolved);
        if (!hasGeometry && !hasUnresolved) return 0;
        int mask = cache && width == frameWidth && height == frameHeight
                && (unresolved == null || unresolved.isEmpty()) && cachedSections.boxCount == 0
                ? repairSections(camera, Layer.FALLBACK, forgeExpansion, SurfaceMode.DEPTH_ONLY, geometry, null, null) : 0;
        if (mask == 0) {
            mask = render(frameWidth, frameHeight, false, forgeExpansion, SurfaceMode.DEPTH_ONLY, () -> {
                setTransform(projection);
                if (hasGeometry) drawSections(camera, geometry, true);
                if (hasUnresolved) drawSectionBounds(camera, unresolved);
            });
        }
        if (reuseTranslucentMasks && mask != 0) {
            recordSectionLayer(camera, Layer.FALLBACK, geometry, forgeExpansion, cache);
            if (cache) cachedSections.saveBounds(unresolved);
        }
        return mask;
    }

    static boolean nearSectionBounds(SceneCamera camera, TerrainSection.Build section) {
        int margin = BOUNDS_PADDING + 1;
        return within(camera.eyeX(), section.x(), margin) && within(camera.eyeY(), section.y(), margin)
                && within(camera.eyeZ(), section.z(), margin);
    }

    private static boolean within(double eye, int start, int margin) {
        return eye >= start - margin && eye <= start + 16 + margin;
    }

    private void drawSectionBounds(SceneCamera camera, List<TerrainSection.Build> unresolved) {
        if (sectionBounds == 0) {
            try (var stack = MemoryStack.stackPush()) {
                var vertices = stack.mallocFloat(BOX_TRIANGLES.length * 3);
                for (int corner : BOX_TRIANGLES) {
                    for (int axis = 0; axis < 3; axis++) {
                        vertices.put((corner & 1 << axis) == 0 ? -BOUNDS_PADDING : 16 + BOUNDS_PADDING);
                    }
                }
                int buffer = glCreateBuffers();
                if (buffer == 0) throw new IllegalStateException("Unable to allocate translucent section bounds");
                glNamedBufferStorage(buffer, vertices.flip(), 0);
                sectionBounds = buffer;
            }
        }
        glUniform1i(expandSection, 0);
        glUniform1i(sectionBatch, 1);
        bindPositionBuffer(sectionBounds);
        boxes.reset(sectionBounds);
        for (var section : unresolved) {
            if (!visibleBox(camera, section.x(), section.y(), section.z())) continue;
            boxes.add(0, BOX_TRIANGLES.length, rasterOffset);
            if (boxes.count() == MAX_SECTION_DRAWS) flush(boxes, true);
        }
        flush(boxes, true);
        glUniform1i(sectionBatch, 0);
    }

    static boolean boxInClipFrustum(Matrix4fc modelToClip, DepthBounds bounds) {
        if (bounds == null || !bounds.valid()) return true;
        return boxInClipFrustum(modelToClip, bounds.minX(), bounds.minY(), bounds.minZ(),
                bounds.maxX(), bounds.maxY(), bounds.maxZ());
    }

    static boolean boxInClipFrustum(Matrix4fc m, float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ) {
        float m00 = m.m00(), m01 = m.m01(), m02 = m.m02(), m03 = m.m03();
        float m10 = m.m10(), m11 = m.m11(), m12 = m.m12(), m13 = m.m13();
        float m20 = m.m20(), m21 = m.m21(), m22 = m.m22(), m23 = m.m23();
        float m30 = m.m30(), m31 = m.m31(), m32 = m.m32(), m33 = m.m33();
        boolean allLeft = true, allRight = true, allBottom = true, allTop = true, allNear = true, allFar = true;
        for (int corner = 0; corner < 8; corner++) {
            float cx = (corner & 1) == 0 ? minX : maxX;
            float cy = (corner & 2) == 0 ? minY : maxY;
            float cz = (corner & 4) == 0 ? minZ : maxZ;
            float x = m00 * cx + m10 * cy + m20 * cz + m30;
            float y = m01 * cx + m11 * cy + m21 * cz + m31;
            float z = m02 * cx + m12 * cy + m22 * cz + m32;
            float w = m03 * cx + m13 * cy + m23 * cz + m33;
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z) || !Float.isFinite(w)) return true;
            allLeft &= x < -w;
            allRight &= x > w;
            allBottom &= y < -w;
            allTop &= y > w;
            allNear &= z < -w;
            allFar &= z > w;
            if (!(allLeft | allRight | allBottom | allTop | allNear | allFar)) return true;
        }
        return false;
    }

    static boolean sectionInFrustum(FrustumIntersection frustum, float x, float y, float z) {
        return frustum.testAab(x - BOUNDS_PADDING, y - BOUNDS_PADDING, z - BOUNDS_PADDING,
                x + 16 + BOUNDS_PADDING, y + 16 + BOUNDS_PADDING, z + 16 + BOUNDS_PADDING);
    }

    static boolean meshInFrustum(FrustumIntersection frustum, TerrainScene.DepthGeometry mesh, float x, float y, float z) {
        var b = mesh.bounds();
        if (b == null) return sectionInFrustum(frustum, x, y, z);
        if (b == DepthBounds.UNBOUNDED) return true;
        // Extra margin covers Forge's expansion and floating-point camera offsets.
        float pad = 1f / 64f;
        return frustum.testAab(x + b.minX() - pad, y + b.minY() - pad, z + b.minZ() - pad,
                x + b.maxX() + pad, y + b.maxY() + pad, z + b.maxZ() + pad);
    }

    // Only a positive culling result can remove the cutout layer. A failed mask draw
    // or an unknown bound is not evidence that the material is absent.
    boolean outsideView(SceneCamera camera, List<TerrainScene.DepthGeometry> geometry) {
        var projection = camera.rasterProjection();
        if (geometry == null || geometry.isEmpty() || !projection.isFinite()) return false;
        frustum.set(projection);
        for (var mesh : geometry) {
            if (mesh.bounds() == null || !mesh.bounds().valid()
                    || visibleMesh(camera, mesh) || !rasterOffset.isFinite()) return false;
        }
        return true;
    }

    private boolean hasVisibleSection(SceneCamera camera, List<TerrainScene.DepthGeometry> geometry) {
        if (geometry == null || geometry.isEmpty()) return false;
        for (var mesh : geometry) {
            if (visibleMesh(camera, mesh)) return true;
        }
        return false;
    }

    private boolean hasVisibleBounds(SceneCamera camera, List<TerrainSection.Build> unresolved) {
        if (unresolved == null || unresolved.isEmpty()) return false;
        for (var section : unresolved) {
            if (visibleBox(camera, section.x(), section.y(), section.z())) return true;
        }
        return false;
    }

    int renderLeaves(int frameWidth, int frameHeight, SceneCamera camera, List<TerrainScene.DepthGeometry> geometry) {
        if (geometry == null || geometry.isEmpty()) return 0;
        boolean cache = REUSE_SECTION_MASKS && cacheSectionView(camera);
        if (cache && width == frameWidth && height == frameHeight
                && cachedSections.matchesLayer(camera, Layer.LEAVES, geometry, true)) {
            reusedSectionMasks++;
            return depth;
        }
        int rendered = cache && width == frameWidth && height == frameHeight
                ? repairSections(camera, Layer.LEAVES, true, SurfaceMode.DEPTH_ONLY, geometry, null, null) : 0;
        if (rendered == 0) rendered = renderSections(frameWidth, frameHeight, camera, geometry, true, true, true);
        if (rendered != 0 && REUSE_SECTION_MASKS) recordSectionLayer(camera, Layer.LEAVES, geometry, true, cache);
        return rendered;
    }

    // A moving view only needs a new projection and eye. Skip GL queries and snapshot copies until it settles.
    private boolean cacheSectionView(SceneCamera camera) {
        return (!cachedSections.hasView || cachedSections.matchesView(camera)) && standardSectionDepthState();
    }

    private void recordSectionLayer(SceneCamera camera, Layer layer, List<TerrainScene.DepthGeometry> geometry,
            boolean expanded, boolean cache) {
        cachedSections.recordView(camera);
        if (cache) {
            cachedSections.save(depth, geometry, null, null, expanded, SurfaceMode.DEPTH_ONLY, 0f);
            cachedSections.layer = layer;
        }
    }

    private int renderSections(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean cullSections, boolean forgeExpansion, boolean cullBackFaces) {
        if (geometry == null || geometry.isEmpty()) return 0;
        var projection = camera.rasterProjection();
        if (cullSections) {
            frustum.set(projection);
            if (!hasVisibleSection(camera, geometry)) return 0;
        }
        return render(frameWidth, frameHeight, cullBackFaces, forgeExpansion, SurfaceMode.DEPTH_ONLY, () -> {
            setTransform(projection);
            drawSections(camera, geometry, cullSections);
        });
    }

    int renderDistantWater(int frameWidth, int frameHeight, SceneCamera camera, List<TerrainScene.DepthGeometry> water) {
        if (water == null || water.isEmpty()) return 0;
        float far = camera.parameters().farPlane;
        boolean cacheable = reuseTranslucentMasks && stableSectionView(frameWidth, frameHeight, camera);
        if (cacheable && cachedSections.matches(null, water, List.of(), List.of(), false, SurfaceMode.DEPTH_ONLY, far)) {
            reusedDistantWaterMasks++;
            return reusedTranslucentMask();
        }
        // Preserve raster X/Y/W. A 1-block near plane keeps 24-bit depth precise out to the Remix far plane.
        float a = (far + 1f) / (far - 1f);
        distantWaterProjection.set(camera.rasterProjection());
        distantWaterProjection.m02(a * distantWaterProjection.m03())
                .m12(a * distantWaterProjection.m13())
                .m22(a * distantWaterProjection.m23())
                .m32(a * distantWaterProjection.m33() - 2f * far / (far - 1f));
        distantWaterDraws++;
        int mask = render(frameWidth, frameHeight, false, () -> {
            setTransform(distantWaterProjection);
            drawSections(camera, water, false);
        });
        if (mask != 0 && reuseTranslucentMasks) {
            cachedSections.recordView(camera);
            if (cacheable || (width == frameWidth && height == frameHeight && standardSectionDepthState())) {
                cachedSections.save(mask, water, List.of(), List.of(), false, SurfaceMode.DEPTH_ONLY, far);
            }
        }
        return mask;
    }

    private static final class SectionDraws {
        private final ByteBuffer bytes = ByteBuffer.allocateDirect(MAX_SECTION_DRAWS * 20).order(ByteOrder.nativeOrder());
        private final IntBuffer first = bytes.slice(0, MAX_SECTION_DRAWS * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
        private final IntBuffer vertices = bytes.slice(MAX_SECTION_DRAWS * 4, MAX_SECTION_DRAWS * 4)
                .order(ByteOrder.nativeOrder()).asIntBuffer();
        private final FloatBuffer offsets = bytes.slice(MAX_SECTION_DRAWS * 8, MAX_SECTION_DRAWS * 12)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        private int buffer;

        void reset(int buffer) {
            this.buffer = buffer;
            first.clear();
            vertices.clear();
            offsets.clear();
        }

        int count() { return first.position(); }

        void add(int start, int count, Vector3f offset) {
            first.put(start);
            vertices.put(count);
            offsets.put(offset.x).put(offset.y).put(offset.z);
        }
    }

    private void flush(SectionDraws draws, boolean bounds) {
        int count = draws.count();
        if (count == 0) return;
        bindPositionBuffer(draws.buffer);
        glUniform3fv(drawOffsets, draws.offsets.flip());
        if (bounds) glDrawArraysInstanced(GL_TRIANGLES, 0, BOX_TRIANGLES.length, count);
        else {
            glMultiDrawArrays(GL_TRIANGLES, draws.first.flip(), draws.vertices.flip());
            lastSectionDrawCalls++;
        }
        savedSectionDraws += count - 1;
        draws.reset(draws.buffer);
    }

    private void drawSections(SceneCamera camera, List<TerrainScene.DepthGeometry> geometry, boolean cullSections) {
        // Group only within one depth class. Equal-depth water/colored glass/clear glass retain
        // their original pass order. Offset arithmetic stays identical to the scalar draw.
        boolean batch = drawId && geometry.size() >= 3;
        int used = 0;
        boolean multi = false;
        try {
            for (var mesh : geometry) {
                if (cullSections) {
                    if (!visibleMesh(camera, mesh)) continue;
                } else {
                    camera.rasterOffset(mesh.x(), mesh.y(), mesh.z(), rasterOffset);
                }
                lastSubmittedSections++;
                if (!batch || mesh.storage() == null) {
                    if (multi) {
                        glUniform1i(sectionBatch, 0);
                        multi = false;
                    }
                    glUniform3f(sectionOffset, rasterOffset.x, rasterOffset.y, rasterOffset.z);
                    bindPositionBuffer(mesh.buffer());
                    glDrawArrays(GL_TRIANGLES, mesh.first(), mesh.vertices());
                    lastSectionDrawCalls++;
                    continue;
                }
                var draws = buffers.get(mesh.storage());
                if (draws == null) {
                    if (used == batches.size()) batches.add(new SectionDraws());
                    draws = batches.get(used++);
                    draws.reset(mesh.buffer());
                    buffers.put(mesh.storage(), draws);
                }
                draws.add(mesh.first(), mesh.vertices(), rasterOffset);
                if (draws.count() == MAX_SECTION_DRAWS) {
                    if (!multi) glUniform1i(sectionBatch, 2);
                    multi = true;
                    flush(draws, false);
                }
            }
            if (used != 0) {
                glUniform1i(sectionBatch, 2);
                for (int i = 0; i < used; i++) flush(batches.get(i), false);
                glUniform1i(sectionBatch, 0);
            }
        } finally {
            buffers.clear();
        }
    }

    private enum SurfaceMode { DEPTH_ONLY, WATER_GLASS }

    int render(int frameWidth, int frameHeight, boolean chunkGeometry, Runnable drawGeometry) {
        return render(frameWidth, frameHeight, chunkGeometry, chunkGeometry, SurfaceMode.DEPTH_ONLY, drawGeometry);
    }

    private int makeSurfaceTexture(int internalFormat, int textureWidth, int textureHeight) {
        int texture = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(texture, 1, internalFormat, textureWidth, textureHeight);
        glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return texture;
    }

    private int render(int frameWidth, int frameHeight, boolean chunkGeometry, boolean forgeExpansion,
            SurfaceMode mode, Runnable drawGeometry) {
        return render(frameWidth, frameHeight, chunkGeometry, forgeExpansion, mode, null, drawGeometry);
    }

    private int render(int frameWidth, int frameHeight, boolean chunkGeometry, boolean forgeExpansion,
            SurfaceMode mode, ShapeDepthDamage region, Runnable drawGeometry) {
        // A partial update keeps the unchanged cache entries. Its caller invalidates on failure.
        if (region == null) invalidateCache();
        boolean classify = mode != SurfaceMode.DEPTH_ONLY;
        if (depth == 0 || frameWidth != width || frameHeight != height) {
            if (depth != 0) glDeleteTextures(depth);
            if (waterGlassSurfaces != 0) {
                glDeleteTextures(waterGlassSurfaces);
                waterGlassSurfaces = 0;
            }
            glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, 0, 0);
            glNamedFramebufferDrawBuffer(framebuffer, GL_NONE);
            attachedColorTexture = 0;
            depth = TerrainComposite.makeDepthTexture(frameWidth, frameHeight);
            glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, depth, 0);
            if (glCheckNamedFramebufferStatus(framebuffer, GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Geometry mask framebuffer is incomplete");
            }
            width = frameWidth;
            height = frameHeight;
        }
        int targetColorTexture = 0;
        boolean validateFramebuffer = false;
        if (mode == SurfaceMode.WATER_GLASS) {
            if (waterGlassSurfaces == 0) {
                waterGlassSurfaces = makeSurfaceTexture(GL_RG32F, width, height);
                validateFramebuffer = true;
            }
            targetColorTexture = waterGlassSurfaces;
        }

        int oldDraw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int oldDepthFunction = glGetInteger(GL_DEPTH_FUNC);
        int oldFrontFace = glGetInteger(GL_FRONT_FACE);
        int oldCull = glGetInteger(GL_CULL_FACE_MODE);
        boolean oldDepthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
        boolean oldAlphaTest = compatibilityProfile && glIsEnabled(GL_ALPHA_TEST);
        for (int i = 0; i < STATES.length; i++) enabled[i] = glIsEnabled(STATES[i]);

        try (var stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocInt(4);
            glGetIntegerv(GL_VIEWPORT, viewport);
            boolean scissor = glIsEnabledi(GL_SCISSOR_TEST, 0);
            var oldBox = region == null ? null : stack.mallocInt(4);
            if (oldBox != null) nglGetIntegeri_v(GL_SCISSOR_BOX, 0, memAddress(oldBox));
            var colorMask = classify ? stack.malloc(4) : null;
            boolean blend = classify && glIsEnabledi(GL_BLEND, 0);
            // Angelica 2.2.43 redirects the buffer overload through a scalar query.
            if (classify) nglGetBooleani_v(GL_COLOR_WRITEMASK, 0, memAddress(colorMask));
            try {
                if (attachedColorTexture != targetColorTexture) {
                    glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, targetColorTexture, 0);
                    glNamedFramebufferDrawBuffer(framebuffer, targetColorTexture != 0 ? GL_COLOR_ATTACHMENT0 : GL_NONE);
                    attachedColorTexture = targetColorTexture;
                    if (validateFramebuffer
                            && glCheckNamedFramebufferStatus(framebuffer, GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                        throw new IllegalStateException("Physical transparency mask framebuffer is incomplete");
                    }
                }
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                glViewport(0, 0, width, height);
                glEnable(GL_DEPTH_TEST);
                if (chunkGeometry) glEnable(GL_CULL_FACE);
                else glDisable(GL_CULL_FACE);
                glDisable(GL_STENCIL_TEST);
                if (region != null) {
                    glEnablei(GL_SCISSOR_TEST, 0);
                    // Classified layers use one rectangle for both attachments.
                    scissorTo(region.get(0));
                } else if (scissor) glDisablei(GL_SCISSOR_TEST, 0);
                glDisable(GL_COLOR_LOGIC_OP);
                glDisable(GL_POLYGON_OFFSET_FILL);
                glDisable(GL_RASTERIZER_DISCARD);
                glDisable(GL_SAMPLE_ALPHA_TO_COVERAGE);
                if (compatibilityProfile) glDisable(GL_ALPHA_TEST);
                glCullFace(GL_BACK);
                glFrontFace(GL_CCW);
                glDepthMask(true);
                glDepthFunc(GL_LESS);
                if (classify) {
                    if (blend) glDisablei(GL_BLEND, 0);
                    glColorMaski(0, true, true, true, true);
                    glClearNamedFramebufferfv(framebuffer, GL_COLOR, 0, stack.floats(1f, 0f, 0f, 0f));
                }
                var farDepth = stack.floats(1f);
                if (region == null) {
                    glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, farDepth);
                } else {
                    // Only depth-only masks use multiple clears.
                    // Every modified footprint lies inside a clear. In
                    // the gaps GL_LESS cannot lower the cached nearest depth with
                    // the same unchanged occluders. Replay each occluder just once.
                    for (int i = 0; i < region.count(); i++) {
                        if (i != 0) scissorTo(region.get(i));
                        glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, farDepth);
                    }
                    if (region.count() > 1) scissorTo(region.bounds());
                }
                glUseProgram(program);
                glUniform1f(glassSurface, 0f);
                glUniform1i(sectionBatch, 0);
                glUniform1i(expandSection, forgeExpansion ? 1 : 0);
                glUniform3f(sectionOffset, 0, 0, 0);
                glBindVertexArray(vao);
                boundBuffer = 0;
                drawGeometry.run();
            } finally {
                boundBuffer = 0;
                glVertexArrayVertexBuffer(vao, 0, 0, 0, 3 * Float.BYTES);
                glBindVertexArray(oldVao);
                glUseProgram(oldProgram);
                glDepthFunc(oldDepthFunction);
                glDepthMask(oldDepthMask);
                glFrontFace(oldFrontFace);
                glCullFace(oldCull);
                if (classify) {
                    glColorMaski(0, colorMask.get(0) != 0, colorMask.get(1) != 0,
                            colorMask.get(2) != 0, colorMask.get(3) != 0);
                    if (blend) glEnablei(GL_BLEND, 0);
                }
                for (int i = 0; i < STATES.length; i++) {
                    if (enabled[i]) glEnable(STATES[i]);
                    else glDisable(STATES[i]);
                }
                if (oldAlphaTest) glEnable(GL_ALPHA_TEST);
                if (oldBox != null) glScissorIndexed(0, oldBox.get(0), oldBox.get(1), oldBox.get(2), oldBox.get(3));
                if (scissor) glEnablei(GL_SCISSOR_TEST, 0);
                else if (region != null) glDisablei(GL_SCISSOR_TEST, 0);
                glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, oldDraw);
            }
        }
        return classify ? targetColorTexture : depth;
    }

    private static void scissorTo(ShapeDepthRegion box) {
        glScissorIndexed(0, box.left, box.bottom, box.width(), box.height());
    }

    void setTransform(Matrix4fc modelToClip) {
        glUniformMatrix4fv(matrix, false, modelToClip.get(matrixBuffer));
    }

    void draw(int buffer, int vertices) {
        bindPositionBuffer(buffer);
        glDrawArrays(GL_TRIANGLES, 0, vertices);
    }

    private void bindPositionBuffer(int buffer) {
        if (boundBuffer != buffer) {
            glVertexArrayVertexBuffer(vao, 0, buffer, 0, 3 * Float.BYTES);
            boundBuffer = buffer;
        }
    }

    @Override
    public void close() {
        glDeleteVertexArrays(vao);
        glDeleteFramebuffers(framebuffer);
        glDeleteProgram(program);
        if (depth != 0) glDeleteTextures(depth);
        if (waterGlassSurfaces != 0) glDeleteTextures(waterGlassSurfaces);
        if (sectionBounds != 0) glDeleteBuffers(sectionBounds);
    }
}
