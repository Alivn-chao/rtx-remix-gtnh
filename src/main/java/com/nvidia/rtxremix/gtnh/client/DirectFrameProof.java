package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL45C.*;

/** Checks that the host only drew the covered terrain and that Remix wrote the whole frame. */
@Lwjgl3Aware
final class DirectFrameProof implements AutoCloseable {
    // A verified host-only pass has no physical surface texture. Its fallback geometry
    // is still a veto even where alpha test, depth test or identical RGB hid the draw.
    enum Optics {
        NONE(0), OWNED(0), WATER_WITH_CLEAR_GLASS(0), HOST_ONLY(1), MIXED(2);

        final int vetoMasks;
        Optics(int vetoMasks) { this.vetoMasks = vetoMasks; }
    }

    static final int WORKGROUP_SIZE = 16;
    private static final int TEXEL_BYTES = 2 * Integer.BYTES;
    static final int HEADER_TEXELS = 2;
    private static final int HEADER_BYTES = HEADER_TEXELS * TEXEL_BYTES;
    private static final String SHADER = """
            #version 430 core
            layout(local_size_x = %d, local_size_y = %d) in;
            layout(binding = 0) uniform sampler2D remixColor;
            layout(binding = 1) uniform sampler2D remixDepth;
            layout(binding = 2) uniform sampler2D rasterDepth;
            layout(binding = 3) uniform sampler2D beforeWaterDepth;
            layout(binding = 4) uniform sampler2D waterMask;
            layout(binding = 5) uniform sampler2D afterWaterDepth;
            layout(binding = 6) uniform sampler2D rasterColor;
            layout(binding = 7) uniform sampler2D shapeDepth;
            layout(binding = 9) uniform sampler2D handDepth;
            layout(binding = 10) uniform sampler2D beforeLateColor;
            layout(binding = 11) uniform sampler2D beforeLateDepth;
            layout(binding = 12) uniform sampler2D beforeWaterColor;
            layout(binding = 13) uniform sampler2D afterWaterColor;
            layout(binding = 14) uniform sampler2D fallbackDepth;
            layout(binding = 15) uniform sampler2D beforeHandColor;
            layout(binding = 16) uniform sampler2D terrainColor;
            layout(binding = 17) uniform sampler2D terrainDepth;
            layout(rgba8, binding = 0) writeonly uniform image2D changedColor;
            uniform sampler2D colorReference;
            uniform bool trackColor;
            uniform bool copyOnly;
            uniform bool compareHost;
            uniform bool allowReducedDepth;
            uniform bool compareBeforeHand;
            uniform bool isolateHand;
            uniform bool compareShapes;
            uniform bool allowShapeColorChange;
            uniform bool compareOptics;
            uniform int vetoMasks;
            uniform bool waterWithClear;
            uniform bool deferredWaterWritesDepth;
            uniform bool hostTranslucentDepthOnly;
            uniform vec2 clipPlanes;
            uniform ivec2 frameSize;
            uniform bool regional;
            // Two RG32UI header texels, followed by two tile flags per texel.
            // A bad RTX input vetoes every direct region but not the color snapshot.
            layout(std430, binding = 0) buffer FrameOutputProof {
                uint rejected;
                uint completedGroups;
                uint copiedGroups;
                uint padding;
                uint flags[];
            };
            const uint INVALID_FRAME = 0x80000000u;
            shared uint groupRejected;
            shared uint colorChanged;
            shared uint groupInvalid;
            shared ivec2 sharedDepthSize;
            shared uint sharedNativeDepth;

            bool surface(float d) {
                return d > 0.0 && d < 1.0;
            }

            float viewDepth(float d) {
                float n = clipPlanes.x, f = clipPlanes.y;
                return n * f / (f - d * (f - n));
            }

            bool submittedShapeAt(ivec2 pixel, float d) {
                float shape = texelFetch(shapeDepth, pixel, 0).r;
                float distance = viewDepth(d);
                return surface(shape) && abs(viewDepth(shape) - distance) <= max(0.008, 0.001 * distance);
            }

            bool sameWaterFront(float raster, float mask) {
                if (abs(raster - mask) <= 3.0 / 16777215.0) return true;
                float distance = viewDepth(mask);
                return abs(viewDepth(raster) - distance) <= max(0.006, distance * 0.0004);
            }

            // The native first-person projection can cross the world near plane.
            // Its negative z/w is never usable world depth. Only keep the failure
            // local when this frame's host hand covers the same sample footprint.
            bool handAt(ivec2 p) {
                float h = texelFetch(handDepth, p, 0).r;
                return h >= 0.0 && h < 1.0;
            }

            bool handFootprint(ivec2 pixel, ivec2 size, ivec2 depthSize) {
                if (handAt(pixel)) return true;
                // With reduced depth, adjacent output pixels can share a jittered ray.
                // Limit the search to one depth texel, at most two output pixels.
                ivec2 span = min((size + depthSize - 1) / depthSize, ivec2(2));
                ivec2 lo = max(pixel - span, ivec2(0)), hi = min(pixel + span, size - 1);
                for (int y = lo.y; y <= hi.y; ++y) {
                    for (int x = lo.x; x <= hi.x; ++x) {
                        if (handAt(ivec2(x, y))) return true;
                    }
                }
                return false;
            }

            bool crossesNearPlane(ivec2 ray, ivec2 size, ivec2 stepAxis) {
                if (any(lessThan(ray - stepAxis, ivec2(0))) || any(greaterThanEqual(ray + stepAxis, size))) {
                    return false;
                }
                float a = texelFetch(remixDepth, ray - stepAxis, 0).r;
                float b = texelFetch(remixDepth, ray + stepAxis, 0).r;
                return (a >= -1.0 && a < 0.0 && b > 0.0 && b < 1.0)
                        || (b >= -1.0 && b < 0.0 && a > 0.0 && a < 1.0);
            }

            uint rayRejection(ivec2 pixel, ivec2 size, ivec2 depthSize, bool nativeDepth) {
                ivec2 ray = ivec2(pixel.x, size.y - pixel.y - 1);
                if (texelFetch(remixColor, ray, 0).a != 1.0) return INVALID_FRAME;
                ivec2 depthRay = ray;
                if (!nativeDepth) {
                    ivec2 mapped = clamp(ivec2((vec2(pixel) + 0.5) * vec2(depthSize) / vec2(size)),
                            ivec2(0), depthSize - 1);
                    depthRay = ivec2(mapped.x, depthSize.y - mapped.y - 1);
                }
                float depth = texelFetch(remixDepth, depthRay, 0).r;
                if (depth > 0.0 && depth <= 1.0) return 0u;
                if (isolateHand && depth >= -1.0 && depth <= 0.0) {
                    if (depth < 0.0 && (nativeDepth ? handAt(pixel) : handFootprint(pixel, size, depthSize))) return 1u;
                    // A zero is ambiguous. Require actual hand coverage here, plus
                    // signed neighbors on opposite sides of the near plane.
                    if (depth == 0.0 && handAt(pixel)
                            && (crossesNearPlane(depthRay, depthSize, ivec2(1, 0))
                                    || crossesNearPlane(depthRay, depthSize, ivec2(0, 1)))) return 1u;
                }
                return INVALID_FRAME;
            }

            %s
            bool changedHostLayer(ivec2 pixel, vec3 cF) {
                float dF = texelFetch(rasterDepth, pixel, 0).r;
                float d0 = texelFetch(terrainDepth, pixel, 0).r;
                vec3 c0 = texelFetch(terrainColor, pixel, 0).rgb;
                // Compare visible RGB channels only: Minecraft's swapchain never displays framebuffer
                // alpha, while DH Pass 1 transparent copies can clear alpha to 0 on untouched sky pixels.
                // With regional output, check both sides of the late checkpoint. Even a host
                // layer that disappeared before the last snapshot vetoes its own tile.
                if (!regional && !compareShapes && !compareOptics) {
                    return dF != d0 || any(notEqual(cF, c0));
                }
                float d1 = texelFetch(beforeLateDepth, pixel, 0).r;
                vec3 c1 = texelFetch(beforeLateColor, pixel, 0).rgb;
                if (d1 != d0 || any(notEqual(c1, c0))) {
                    if (!compareShapes || !surface(d1) || d1 >= d0 || !submittedShapeAt(pixel, d1)
                            || (!allowShapeColorChange && any(notEqual(c1, c0)))) return true;
                }
                if (!compareOptics) {
                    return dF != d1 || any(notEqual(cF, c1));
                }
                float dW0 = texelFetch(beforeWaterDepth, pixel, 0).r;
                vec3 cW0 = texelFetch(beforeWaterColor, pixel, 0).rgb;
                float dW1 = texelFetch(afterWaterDepth, pixel, 0).r;
                vec3 cW1 = texelFetch(afterWaterColor, pixel, 0).rgb;
                if (d1 != dW0 || any(notEqual(c1, cW0)) || dF != dW1 || any(notEqual(cF, cW1))) return true;
                if (vetoMasks != 0) {
                    // A transparent texel can leave RGB and depth unchanged. Reject the entire
                    // workgroup for either mask, including hidden surfaces and nonfinite samples.
                    return dW1 != dW0 || any(notEqual(cW1, cW0))
                            || (vetoMasks == 2 && texelFetch(waterMask, pixel, 0).r != 1.0)
                            || texelFetch(fallbackDepth, pixel, 0).r != 1.0;
                }
                // Keep optics and their edge reconstruction on the hybrid path when
                // recovering a native hand frame, even if the physical surface is owned.
                if (isolateHand) {
                    return dW1 != dW0 || any(notEqual(cW1, cW0))
                            || (vetoMasks == 0 && texelFetch(waterMask, pixel, 0).r < dW0);
                }
                if (dW1 != dW0 || any(notEqual(cW1, cW0))) {
                    if (hostTranslucentDepthOnly && any(notEqual(cW1, cW0))) return true;
                    vec2 phys = texelFetch(waterMask, pixel, 0).rg;
                    if (waterWithClear) phys = waterClearFront(phys, dW0, dW1);
                    if (!surface(phys.r) || phys.g >= 1.5 || phys.r >= dW0) return true;
                    if (deferredWaterWritesDepth) {
                        if (!surface(dW1)) return true;
                        if (phys.g < 0.5) {
                            if (!sameWaterFront(dW1, phys.r)) return true;
                        } else if (!sameWaterFront(dW1, phys.r) && !(dW1 > phys.r && dW1 < dW0)) {
                            return true;
                        }
                    } else if (dW1 != dW0) {
                        return true;
                    }
                }
                return false;
            }

            void main() {
                ivec2 size = frameSize;
                if (gl_LocalInvocationIndex == 0u) {
                    groupRejected = 0u;
                    colorChanged = 0u;
                    ivec2 depthSize = textureSize(remixDepth, 0);
                    sharedDepthSize = depthSize;
                    bool nativeDepth = all(equal(size, depthSize));
                    sharedNativeDepth = nativeDepth ? 1u : 0u;
                    // Snapshot-only work cannot qualify any pixel for direct output. It skips
                    // the ray and layer tests but still compares every RGBA component below.
                    bool invalid = copyOnly || any(notEqual(size, textureSize(remixColor, 0)))
                            || any(lessThanEqual(depthSize, ivec2(0)))
                            || (!nativeDepth && !allowReducedDepth)
                            || (regional && uint(flags.length()) < gl_NumWorkGroups.x * gl_NumWorkGroups.y);
                    if (!invalid && compareHost) {
                        ivec2 hostColorSize = compareBeforeHand ? textureSize(beforeHandColor, 0) : textureSize(rasterColor, 0);
                        invalid = any(notEqual(size, textureSize(rasterDepth, 0)))
                                || any(notEqual(size, textureSize(terrainDepth, 0)))
                                || any(notEqual(size, textureSize(terrainColor, 0)))
                                || any(notEqual(size, hostColorSize))
                                || (isolateHand && any(notEqual(size, textureSize(handDepth, 0))));
                        if (!invalid && (regional || compareShapes || compareOptics)) {
                            invalid = any(notEqual(size, textureSize(beforeLateDepth, 0)))
                                    || any(notEqual(size, textureSize(beforeLateColor, 0)));
                        }
                        if (!invalid && compareShapes) {
                            invalid = any(notEqual(size, textureSize(shapeDepth, 0)));
                        }
                        if (!invalid && compareOptics) {
                            invalid = any(notEqual(size, textureSize(beforeWaterDepth, 0)))
                                    || any(notEqual(size, textureSize(afterWaterDepth, 0)))
                                    || any(notEqual(size, textureSize(beforeWaterColor, 0)))
                                    || any(notEqual(size, textureSize(afterWaterColor, 0)))
                                    || (vetoMasks != 1 && any(notEqual(size, textureSize(waterMask, 0))))
                                    || (vetoMasks != 0 && any(notEqual(size, textureSize(fallbackDepth, 0))));
                        }
                    }
                    groupInvalid = invalid ? 1u : 0u;
                }
                barrier();
                ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
                bool inside = all(lessThan(pixel, size));
                vec4 current = vec4(0.0);
                if (inside) {
                    // The snapshot must remain complete even if an invalid RTX ray
                    // rejects the entire frame. Compare all four channels, including
                    // alpha used by the hybrid sky and transparency paths.
                    // For hand frames the reference is the world just before the
                    // hand draw. Fetch it once for both the snapshot and ownership.
                    vec4 world = vec4(0.0);
                    if (compareHost && compareBeforeHand && groupInvalid == 0u) {
                        world = texelFetch(beforeHandColor, pixel, 0);
                    }
                    if (trackColor) {
                        current = texelFetch(rasterColor, pixel, 0);
                        vec4 reference = compareBeforeHand && groupInvalid == 0u
                                ? world : texelFetch(colorReference, pixel, 0);
                        if (any(notEqual(current, reference))) {
                            atomicOr(colorChanged, 1u);
                        }
                    } else if (compareHost && !compareBeforeHand && groupInvalid == 0u) {
                        current = texelFetch(rasterColor, pixel, 0);
                    }
                    if (groupInvalid == 0u) {
                        uint rejection = rayRejection(pixel, size, sharedDepthSize, sharedNativeDepth != 0u);
                        if (rejection != 0u) {
                            atomicOr(groupRejected, rejection);
                        } else if (compareHost && changedHostLayer(pixel, compareBeforeHand ? world.rgb : current.rgb)) {
                            atomicOr(groupRejected, 1u);
                        }
                    }
                }
                barrier();
                if (trackColor && inside && colorChanged != 0u) imageStore(changedColor, pixel, current);
                if (gl_LocalInvocationIndex == 0u) {
                    if (groupInvalid != 0u) groupRejected = INVALID_FRAME;
                    if (regional || trackColor) {
                        uint index = gl_WorkGroupID.y * gl_NumWorkGroups.x + gl_WorkGroupID.x;
                        // Color reuse is independent of whether direct output was accepted.
                        if (trackColor && colorChanged != 0u) atomicAdd(copiedGroups, 1u);
                        flags[index] = (groupRejected == 0u ? 1u : 0u)
                                | (trackColor && colorChanged == 0u ? 2u : 0u);
                    }
                    if (!copyOnly && groupRejected != 0u) {
                        if (!regional || (groupRejected & INVALID_FRAME) != 0u) atomicOr(rejected, INVALID_FRAME);
                        else atomicAdd(rejected, 1u);
                    }
                    atomicAdd(completedGroups, 1u);
                }
            }
            """.formatted(WORKGROUP_SIZE, WORKGROUP_SIZE, TerrainComposite.WATER_CLEAR_FRONT);

    private final int program = GlProgram.compute(SHADER);
    private final int trackColor = glGetUniformLocation(program, "trackColor");
    private final int copyOnly = glGetUniformLocation(program, "copyOnly");
    private final int colorReference = glGetUniformLocation(program, "colorReference");
    private final int compareHost = glGetUniformLocation(program, "compareHost");
    private final int allowReducedDepth = glGetUniformLocation(program, "allowReducedDepth");
    private final int compareBeforeHand = glGetUniformLocation(program, "compareBeforeHand");
    private final int isolateHand = glGetUniformLocation(program, "isolateHand");
    private final int compareShapes = glGetUniformLocation(program, "compareShapes");
    private final int allowShapeColorChange = glGetUniformLocation(program, "allowShapeColorChange");
    private final int compareOptics = glGetUniformLocation(program, "compareOptics");
    private final int waterWithClear = glGetUniformLocation(program, "waterWithClear");
    private final int vetoMasks = glGetUniformLocation(program, "vetoMasks");
    private final int deferredWaterWritesDepth = glGetUniformLocation(program, "deferredWaterWritesDepth");
    private final int hostTranslucentDepthOnly = glGetUniformLocation(program, "hostTranslucentDepthOnly");
    private final int clipPlanes = glGetUniformLocation(program, "clipPlanes");
    private final int frameSize = glGetUniformLocation(program, "frameSize");
    private final int regional = glGetUniformLocation(program, "regional");
    private final int result = glCreateBuffers();
    private final int maxResultTexels = glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE);
    private int allocatedBytes;
    private final int texture = glCreateTextures(GL_TEXTURE_BUFFER);

    // Snapshot only the header before the next dispatch overwrites them. Never
    // wait for the result or reuse an in-flight copy, even across a stats reset.
    private int snapshot, expectedGroups;
    private long fence;
    private FramePathStats.Proof sampledPath;
    private boolean sampledColor;
    private FramePathStats recipient;

    void sample(FramePathStats stats, FramePathStats.Proof path, int groups, boolean track) {
        stats.check(path);
        if (!stats.sampleDue()) return;
        if (fence != 0) {
            int state = glClientWaitSync(fence, 0, 0L);
            if (state != GL_ALREADY_SIGNALED && state != GL_CONDITION_SATISFIED) return;
            glDeleteSync(fence);
            fence = 0;
            if (recipient == stats) {
                try (var stack = MemoryStack.stackPush()) {
                    var words = stack.mallocInt(HEADER_BYTES / Integer.BYTES);
                    glGetNamedBufferSubData(snapshot, 0, words);
                    stats.proof(sampledPath, words.get(0), words.get(1), expectedGroups);
                    if (sampledPath == FramePathStats.Proof.HYBRID_COLOR) {
                        stats.hybridColorTiles(words.get(2), words.get(1), expectedGroups);
                    } else if (sampledColor) stats.colorTiles(words.get(2), words.get(1), expectedGroups);
                }
            }
        }
        if (snapshot == 0) {
            snapshot = glCreateBuffers();
            glNamedBufferStorage(snapshot, HEADER_BYTES, GL_CLIENT_STORAGE_BIT);
        }
        glCopyNamedBufferSubData(result, snapshot, 0, 0, HEADER_BYTES);
        fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        recipient = stats;
        sampledPath = path;
        expectedGroups = groups;
        sampledColor = track;
    }

    // Keep the buffer through camera motion and only grow on a larger target.
    // Every dispatched group writes its own word. No CPU-side map or mask clear.
    private void ensureResult(int texels) {
        // Reserve one RG32UI pair for the unsized SSBO tail even in whole-frame mode.
        int required = Math.max(HEADER_TEXELS + 1, texels) * TEXEL_BYTES;
        if (required <= allocatedBytes) return;
        glNamedBufferData(result, required, GL_DYNAMIC_DRAW);
        glTextureBuffer(texture, GL_RG32UI, result);
        allocatedBytes = required;
    }

    int check(int width, int height, boolean compareSnapshots, boolean reducedDepthAllowed, boolean beforeHand) {
        return check(width, height, compareSnapshots, reducedDepthAllowed, beforeHand, false,
                false, false, Optics.NONE, false, false, false, 0.05f, 256f, 0, 0, 0);
    }

    int check(int width, int height, boolean compareSnapshots, boolean reducedDepthAllowed, boolean beforeHand,
            boolean nativeHand, boolean shapes, boolean allowShapeColor, Optics optics, boolean writesDepth, boolean translucentDepthOnly,
            boolean allowRegions, float near, float far, int source, int destination, int referenceUnit) {
        return dispatch(width, height, compareSnapshots, reducedDepthAllowed, beforeHand, nativeHand,
                shapes, allowShapeColor, optics, writesDepth, translucentDepthOnly, allowRegions, near, far,
                source, destination, referenceUnit, false);
    }

    // Unit 15 contains this frame's complete pre-hand snapshot. The live attachment
    // is sampled on unit 6 while only the scratch image is writable by this dispatch.
    int copyChangedHandTiles(int width, int height, int source, int destination) {
        if (source == 0 || destination == 0) return 0;
        return dispatch(width, height, true, false, true, false, false, false, Optics.NONE,
                false, false, false, 0f, 0f, source, destination, 15, true);
    }

    private int dispatch(int width, int height, boolean compareSnapshots, boolean reducedDepthAllowed,
            boolean beforeHand, boolean nativeHand, boolean shapes, boolean allowShapeColor, Optics optics,
            boolean writesDepth, boolean translucentDepthOnly, boolean allowRegions, float near, float far,
            int source, int destination, int referenceUnit, boolean snapshotOnly) {
        int texels = HEADER_TEXELS + (groupCount(width, height) + 1) / 2;
        boolean useRegions = allowRegions && compareSnapshots && texels <= maxResultTexels;
        if (optics.vetoMasks != 0 && (!useRegions || shapes || !writesDepth || translucentDepthOnly)) return 0;
        boolean track = source != 0;
        if (!validColorReference(track, snapshotOnly, beforeHand, optics != Optics.NONE,
                source, destination, referenceUnit, texels, maxResultTexels, compareSnapshots)) return 0;
        ensureResult(useRegions || track ? texels : HEADER_TEXELS);
        var previousDestination = track ? ImageBinding.read(0) : null;
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        try (var binding = new Binding(); var stack = MemoryStack.stackPush()) {
            // Match INVALID_FRAME in the shader even if a caller accidentally treats this as a proof.
            glNamedBufferSubData(result, 0, stack.ints(snapshotOnly ? Integer.MIN_VALUE : 0, 0, 0, 0));
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, result);
            glUseProgram(program);
            if (track) {
                glBindImageTexture(0, destination, 0, false, 0, GL_WRITE_ONLY, GL_RGBA8);
                glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
            }
            glProgramUniform1i(program, copyOnly, snapshotOnly ? 1 : 0);
            glProgramUniform1i(program, trackColor, track ? 1 : 0);
            glProgramUniform1i(program, colorReference, referenceUnit);
            glProgramUniform1i(program, regional, useRegions ? 1 : 0);
            glProgramUniform1i(program, compareHost, compareSnapshots ? 1 : 0);
            glProgramUniform1i(program, allowReducedDepth, reducedDepthAllowed ? 1 : 0);
            glProgramUniform1i(program, compareBeforeHand, beforeHand ? 1 : 0);
            glProgramUniform1i(program, isolateHand, useRegions && beforeHand && nativeHand ? 1 : 0);
            glProgramUniform1i(program, compareShapes, shapes ? 1 : 0);
            glProgramUniform1i(program, allowShapeColorChange, allowShapeColor ? 1 : 0);
            glProgramUniform1i(program, compareOptics, optics != Optics.NONE ? 1 : 0);
            glProgramUniform1i(program, vetoMasks, optics.vetoMasks);
            glProgramUniform1i(program, waterWithClear, optics == Optics.WATER_WITH_CLEAR_GLASS ? 1 : 0);
            glProgramUniform1i(program, deferredWaterWritesDepth, writesDepth ? 1 : 0);
            glProgramUniform1i(program, hostTranslucentDepthOnly, translucentDepthOnly ? 1 : 0);
            glProgramUniform2f(program, clipPlanes, near, far);
            glProgramUniform2i(program, frameSize, width, height);
            glDispatchCompute(groups(width), groups(height), 1);
            glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT
                    | (track ? GL_TEXTURE_UPDATE_BARRIER_BIT : 0));
            return texture;
        } finally {
            if (track) previousDestination.restore(0);
            glUseProgram(previousProgram);
        }
    }

    static boolean validColorReference(boolean track, boolean snapshotOnly, boolean beforeHand,
            boolean compareOptics, int source, int destination, int referenceUnit,
            int texels, int maxResultTexels, boolean compareSnapshots) {
        if (!track) return true;
        if (destination == 0 || texels > maxResultTexels || !compareSnapshots || source == destination) {
            return false;
        }
        if (beforeHand || snapshotOnly) return referenceUnit == 15;
        return referenceUnit == (compareOptics ? 13 : 10);
    }

    static int groupCount(int width, int height) { return groups(width) * groups(height); }

    private static int groups(int pixels) { return (pixels + WORKGROUP_SIZE - 1) / WORKGROUP_SIZE; }

    @Lwjgl3Aware
    private static final class Binding implements AutoCloseable {
        private final int previousBuffer = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        private final int previousIndexed = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 0);
        private final long previousOffset = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, 0);
        private final long previousSize = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, 0);

        @Override public void close() {
            if (previousIndexed != 0 && previousSize > 0) {
                glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 0, previousIndexed, previousOffset, previousSize);
            } else {
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, previousIndexed);
            }
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, previousBuffer);
        }
    }

    @Override public void close() {
        if (fence != 0) glDeleteSync(fence);
        if (snapshot != 0) glDeleteBuffers(snapshot);
        glDeleteTextures(texture);
        glDeleteBuffers(result);
        glDeleteProgram(program);
    }
}
