package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL45C.*;

/** Checks that the host only drew the covered terrain and that Remix wrote the whole frame. */
@Lwjgl3Aware
final class DirectFrameProof implements AutoCloseable {
    private static final int WORKGROUP_SIZE = 16;
    private static final int RESULT_BYTES = 2 * Integer.BYTES;
    private static final int READBACK_SLOTS = 8;
    private static final String SHADER = """
            #version 430 core
            layout(local_size_x = %d, local_size_y = %d) in;
            layout(binding = 0) uniform sampler2D remixColor;
            layout(binding = 1) uniform sampler2D remixDepth;
            layout(binding = 2) uniform sampler2D rasterDepth;
            layout(binding = 6) uniform sampler2D rasterColor;
            layout(binding = 16) uniform sampler2D terrainColor;
            layout(binding = 17) uniform sampler2D terrainDepth;
            layout(std430, binding = 0) buffer FrameOutputProof { uint rejected; uint completedGroups; };
            shared uint groupRejected;

            bool pixelUncovered(ivec2 pixel, ivec2 size) {
                if (any(notEqual(size, textureSize(remixDepth, 0)))
                        || any(notEqual(size, textureSize(remixColor, 0)))) return true;
                ivec2 ray = ivec2(pixel.x, size.y - pixel.y - 1);
                float depth = texelFetch(remixDepth, ray, 0).r;
                if (!(depth > 0.0 && depth <= 1.0) || texelFetch(remixColor, ray, 0).a != 1.0) return true;
                return texelFetch(rasterDepth, pixel, 0).r != texelFetch(terrainDepth, pixel, 0).r
                        || any(notEqual(texelFetch(rasterColor, pixel, 0), texelFetch(terrainColor, pixel, 0)));
            }

            void main() {
                if (gl_LocalInvocationIndex == 0u) groupRejected = 0u;
                barrier();
                ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
                ivec2 size = textureSize(rasterDepth, 0);
                if (all(lessThan(pixel, size)) && pixelUncovered(pixel, size)) atomicOr(groupRejected, 1u);
                barrier();
                if (gl_LocalInvocationIndex == 0u) {
                    if (groupRejected != 0u) atomicOr(rejected, 1u);
                    atomicAdd(completedGroups, 1u);
                }
            }
            """.formatted(WORKGROUP_SIZE, WORKGROUP_SIZE);

    private final int program = GlProgram.compute(SHADER);
    private final int result = glCreateBuffers();
    private final int texture = glCreateTextures(GL_TEXTURE_BUFFER);
    private final int readback = glCreateBuffers();
    private final long[] fences = new long[READBACK_SLOTS];
    private final int[] expectedGroups = new int[READBACK_SLOTS];
    private int oldest;
    private int pending;
    private long direct;
    private long rejected;
    private long unmeasured;

    DirectFrameProof() {
        glNamedBufferStorage(result, RESULT_BYTES, GL_DYNAMIC_STORAGE_BIT);
        glNamedBufferStorage(readback, (long) READBACK_SLOTS * RESULT_BYTES, 0);
        glTextureBuffer(texture, GL_RG32UI, result);
    }

    int check(int width, int height) {
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        try (var binding = new Binding(); var stack = MemoryStack.stackPush()) {
            glNamedBufferSubData(result, 0, stack.ints(0, 0));
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, result);
            glUseProgram(program);
            glDispatchCompute(groups(width), groups(height), 1);
            glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT);
            return texture;
        } finally {
            glUseProgram(previousProgram);
        }
    }

    static int groupCount(int width, int height) { return groups(width) * groups(height); }

    private static int groups(int pixels) { return (pixels + WORKGROUP_SIZE - 1) / WORKGROUP_SIZE; }

    // Copy after the draw so a signaled fence covers the same result that the compositor consumed.
    void queueResult(int groups) {
        if (pending == READBACK_SLOTS) {
            unmeasured++;
            return;
        }
        int slot = (oldest + pending) % READBACK_SLOTS;
        glCopyNamedBufferSubData(result, readback, 0, (long) slot * RESULT_BYTES, RESULT_BYTES);
        long fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        if (fence == 0) {
            unmeasured++;
            return;
        }
        fences[slot] = fence;
        expectedGroups[slot] = groups;
        pending++;
    }

    void pollResults() {
        if (pending == 0) return;
        try (var stack = MemoryStack.stackPush()) {
            var values = stack.mallocInt(2);
            while (pending != 0) {
                long fence = fences[oldest];
                int status = glClientWaitSync(fence, 0, 0);
                if (status == GL_TIMEOUT_EXPIRED) return;
                if (status == GL_ALREADY_SIGNALED || status == GL_CONDITION_SATISFIED) {
                    glGetNamedBufferSubData(readback, (long) oldest * RESULT_BYTES, values);
                    if (values.get(0) == 0 && values.get(1) == expectedGroups[oldest]) direct++;
                    else rejected++;
                } else {
                    unmeasured++;
                }
                glDeleteSync(fence);
                fences[oldest] = 0;
                oldest = (oldest + 1) % READBACK_SLOTS;
                pending--;
            }
        }
    }

    long direct() { return direct; }
    long rejected() { return rejected; }
    int pending() { return pending; }
    long unmeasured() { return unmeasured; }

    void resetResults() {
        for (int i = 0; i < fences.length; i++) {
            if (fences[i] != 0) glDeleteSync(fences[i]);
            fences[i] = 0;
        }
        oldest = pending = 0;
        direct = rejected = unmeasured = 0;
    }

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
        resetResults();
        glDeleteTextures(texture);
        glDeleteBuffers(result);
        glDeleteBuffers(readback);
        glDeleteProgram(program);
    }
}
