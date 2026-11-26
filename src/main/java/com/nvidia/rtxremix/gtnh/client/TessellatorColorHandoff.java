package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryStack;

import java.util.function.IntSupplier;

import static org.lwjgl.opengl.GL45C.*;

/** Speculative color handoff with an exact host framebuffer checkpoint for the opaque entity pass. */
@Lwjgl3Aware
final class TessellatorColorHandoff implements AutoCloseable {
    private static final String VALIDATE = """
            #version 430 core
            layout(local_size_x = 16, local_size_y = 16) in;
            layout(binding = 0) uniform sampler2D beforeDepth;
            layout(binding = 1) uniform sampler2D batchDepth;
            layout(binding = 2) uniform sampler2D finalDepth;
            layout(binding = 3) uniform sampler2D beforeColor;
            layout(binding = 4) uniform sampler2D finalColor;
            layout(binding = 5) uniform sampler2D remixDepth;
            layout(std430, binding = 0) buffer Coverage { uint changed; uint missing; } coverage;
            uniform vec2 clipPlanes;
            float viewDepth(float d) {
                float n = clipPlanes.x, f = clipPlanes.y;
                return n * f / (f - d * (f - n));
            }
            void main() {
                ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
                ivec2 size = textureSize(batchDepth, 0);
                if (any(greaterThanEqual(pixel, size))) return;
                float batch = texelFetch(batchDepth, pixel, 0).r;
                if (!(batch < texelFetch(beforeDepth, pixel, 0).r)) return;
                atomicAdd(coverage.changed, 1u);
                // A later draw may have depended on the withheld color. Replay if it touched this pixel.
                if (texelFetch(finalDepth, pixel, 0).r != batch
                        || any(notEqual(texelFetch(beforeColor, pixel, 0), texelFetch(finalColor, pixel, 0)))) {
                    atomicOr(coverage.missing, 1u);
                    return;
                }
                vec2 uv = (vec2(pixel) + 0.5) / vec2(size);
                ivec2 raySize = textureSize(remixDepth, 0);
                ivec2 rayPixel = clamp(ivec2(vec2(uv.x, 1.0 - uv.y) * vec2(raySize)), ivec2(0), raySize - 1);
                float traced = texelFetch(remixDepth, rayPixel, 0).r;
                float distance = viewDepth(batch);
                if (!(batch > 0.0 && traced > 0.0 && traced < 1.0)
                        || !(abs(viewDepth(traced) - distance) <= 0.8 * min(0.24, 0.035 + 0.004 * distance))) {
                    atomicOr(coverage.missing, 1u);
                }
            }
            """;

    private final int[] textures = new int[6];
    private final int[] samplers = new int[6];
    private int validateProgram;
    private int clipPlanes;
    private int counts;
    private int query;
    private int checkpoint;
    private int savedColor;
    private int savedDepth;
    private int beforeColor;
    private int beforeDepth;
    private int batchDepth;
    private int width;
    private int height;
    private CompositeDepthFrame.Target target;
    private int colorAttachment;
    private boolean attempted;
    private boolean published;
    private boolean committed;
    private int visibleSamples;

    void begin(CompositeDepthFrame.Target next) {
        if (next == null || (glGetInteger(GL_CONTEXT_PROFILE_MASK) & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) == 0
                || next.depthType() != GL_RENDERBUFFER
                || glGetNamedRenderbufferParameteri(next.depthName(), GL_RENDERBUFFER_INTERNAL_FORMAT) != GL_DEPTH_COMPONENT24
                || glGetNamedFramebufferAttachmentParameteri(next.framebuffer(), GL_STENCIL_ATTACHMENT,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_NONE
                || glGetInteger(GL_DRAW_BUFFER0) != GL_COLOR_ATTACHMENT0
                || glGetInteger(GL_DRAW_BUFFER1) != GL_NONE) return;
        int color = colorAttachment(next);
        if (color == 0 || glGetTextureLevelParameteri(color, 0, GL_TEXTURE_INTERNAL_FORMAT) != GL_RGBA8) return;
        if (glGetInteger(GL_READ_FRAMEBUFFER_BINDING) != next.framebuffer()
                || glGetInteger(GL_READ_BUFFER) != GL_COLOR_ATTACHMENT0) return;

        ensureStorage(next.width(), next.height());
        copyFrame(next.framebuffer(), checkpoint);
        target = next;
        colorAttachment = color;
        visibleSamples = 0;
    }

    boolean hasCandidateSlot() { return target != null && !attempted; }

    boolean canWithhold(CompositeDepthFrame.Target current) {
        if (!target.equals(current) || colorAttachment != colorAttachment(target)
                || glGetInteger(GL_DRAW_BUFFER0) != GL_COLOR_ATTACHMENT0
                || glGetInteger(GL_DRAW_BUFFER1) != GL_NONE
                || glGetInteger(GL_CURRENT_PROGRAM) != 0 || glIsEnabled(GL_STENCIL_TEST)
                || glIsEnabled(GL_COLOR_LOGIC_OP) || glGetQueryi(GL_SAMPLES_PASSED, GL_CURRENT_QUERY) != 0
                || glGetQueryi(GL_ANY_SAMPLES_PASSED, GL_CURRENT_QUERY) != 0
                || glGetQueryi(GL_ANY_SAMPLES_PASSED_CONSERVATIVE, GL_CURRENT_QUERY) != 0) return false;
        try (var stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocInt(4);
            glGetIntegerv(GL_VIEWPORT, viewport);
            return viewport.get(0) == 0 && viewport.get(1) == 0 && viewport.get(2) == width && viewport.get(3) == height
                    && writesAllColorChannels(stack);
        }
    }

    private static boolean writesAllColorChannels(MemoryStack stack) {
        var mask = stack.malloc(4);
        glGetBooleanv(GL_COLOR_WRITEMASK, mask);
        return mask.get(0) != 0 && mask.get(1) != 0 && mask.get(2) != 0 && mask.get(3) != 0;
    }

    int drawDepthOnly(IntSupplier draw) {
        copyTexture(beforeColor);
        copyTexture(beforeDepth);
        attempted = true;
        glBeginQuery(GL_SAMPLES_PASSED, query);
        glColorMask(false, false, false, false);
        int count;
        try {
            count = draw.getAsInt();
        } finally {
            glColorMask(true, true, true, true);
            glEndQuery(GL_SAMPLES_PASSED);
        }
        copyTexture(batchDepth);
        return count;
    }

    void markPublished() { published = true; }
    boolean attempted() { return attempted; }
    boolean needsRestore() { return attempted && !committed; }
    int beforeDepth() { return beforeDepth; }
    int batchDepth() { return batchDepth; }

    boolean validate(CompositeDepthFrame.Target current, int finalDepth, int finalColor, int remixDepth,
            float near, float far) {
        if (!attempted || !published || !target.equals(current) || colorAttachment != colorAttachment(target)
                || glGetInteger(GL_DRAW_BUFFER0) != GL_COLOR_ATTACHMENT0 || glGetInteger(GL_DRAW_BUFFER1) != GL_NONE
                || glIsEnabled(GL_RASTERIZER_DISCARD) || glIsEnabled(GL_COLOR_LOGIC_OP)) return false;
        try (var stack = MemoryStack.stackPush()) {
            if (!writesAllColorChannels(stack)) return false;
        }
        visibleSamples = glGetQueryObjectui(query, GL_QUERY_RESULT);
        int[] sources = {beforeDepth, batchDepth, finalDepth, beforeColor, finalColor, remixDepth};
        int previous = glGetInteger(GL_CURRENT_PROGRAM);
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        int oldIndexedBuffer = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 0);
        int oldBuffer = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        try (var stack = MemoryStack.stackPush()) {
            for (int i = 0; i < sources.length; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                textures[i] = glGetInteger(GL_TEXTURE_BINDING_2D);
                samplers[i] = glGetIntegeri(GL_SAMPLER_BINDING, i);
                glBindTexture(GL_TEXTURE_2D, sources[i]);
                glBindSampler(i, 0);
            }
            var result = stack.ints(0, 0);
            glNamedBufferSubData(counts, 0, result);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, counts);
            glUseProgram(validateProgram);
            glUniform2f(clipPlanes, near, far);
            glDispatchCompute((width + 15) / 16, (height + 15) / 16, 1);
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            glGetNamedBufferSubData(counts, 0, result);
            // Equal-depth writes and overlapping samples cannot be represented by a strict depth delta.
            return result.get(0) == visibleSamples && result.get(1) == 0;
        } finally {
            glUseProgram(previous);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, oldIndexedBuffer);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, oldBuffer);
            for (int i = 0; i < sources.length; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                glBindTexture(GL_TEXTURE_2D, textures[i]);
                glBindSampler(i, samplers[i]);
            }
            glActiveTexture(active);
        }
    }

    boolean commit() {
        committed = true;
        return visibleSamples != 0;
    }

    void restore() {
        if (!needsRestore()) return;
        if (!glIsFramebuffer(target.framebuffer()) || colorAttachment != colorAttachment(target)
                || glGetNamedFramebufferAttachmentParameteri(target.framebuffer(), GL_DEPTH_ATTACHMENT,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) != target.depthName()) {
            throw new IllegalStateException("Opaque entity pass replaced the framebuffer attachments during color handoff");
        }
        glNamedFramebufferDrawBuffer(target.framebuffer(), GL_COLOR_ATTACHMENT0);
        glNamedFramebufferReadBuffer(target.framebuffer(), GL_COLOR_ATTACHMENT0);
        copyFrame(checkpoint, target.framebuffer());
        glBindFramebuffer(GL_FRAMEBUFFER, target.framebuffer());
    }

    void end() {
        target = null;
        attempted = published = committed = false;
    }

    private static int colorAttachment(CompositeDepthFrame.Target target) {
        return glGetNamedFramebufferAttachmentParameteri(target.framebuffer(), GL_COLOR_ATTACHMENT0,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_TEXTURE ? 0
                : glGetNamedFramebufferAttachmentParameteri(target.framebuffer(), GL_COLOR_ATTACHMENT0,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
    }

    private void ensureStorage(int w, int h) {
        if (checkpoint != 0 && w == width && h == height) return;
        close();
        try {
            validateProgram = GlProgram.compute(VALIDATE);
            clipPlanes = glGetUniformLocation(validateProgram, "clipPlanes");
            counts = glCreateBuffers();
            glNamedBufferStorage(counts, 2L * Integer.BYTES, GL_DYNAMIC_STORAGE_BIT);
            query = glCreateQueries(GL_SAMPLES_PASSED);
            checkpoint = glCreateFramebuffers();
            savedColor = makeColor(w, h);
            savedDepth = TerrainComposite.makeDepthTexture(w, h);
            beforeColor = makeColor(w, h);
            beforeDepth = TerrainComposite.makeDepthTexture(w, h);
            batchDepth = TerrainComposite.makeDepthTexture(w, h);
            glNamedFramebufferTexture(checkpoint, GL_COLOR_ATTACHMENT0, savedColor, 0);
            glNamedFramebufferTexture(checkpoint, GL_DEPTH_ATTACHMENT, savedDepth, 0);
            glNamedFramebufferDrawBuffer(checkpoint, GL_COLOR_ATTACHMENT0);
            glNamedFramebufferReadBuffer(checkpoint, GL_COLOR_ATTACHMENT0);
            if (glCheckNamedFramebufferStatus(checkpoint, GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Incomplete opaque entity framebuffer checkpoint");
            }
            width = w;
            height = h;
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        }
    }

    private static int makeColor(int width, int height) {
        int name = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(name, 1, GL_RGBA8, width, height);
        glTextureParameteri(name, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(name, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        return name;
    }

    private void copyFrame(int source, int destination) {
        boolean scissor = glIsEnabled(GL_SCISSOR_TEST);
        if (scissor) glDisable(GL_SCISSOR_TEST);
        try {
            glBlitNamedFramebuffer(source, destination, 0, 0, width, height, 0, 0, width, height,
                    GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT, GL_NEAREST);
        } finally {
            if (scissor) glEnable(GL_SCISSOR_TEST);
        }
    }

    private void copyTexture(int texture) {
        int previous = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, target.framebuffer());
        try {
            glCopyTextureSubImage2D(texture, 0, 0, 0, 0, 0, width, height);
        } finally {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, previous);
        }
    }

    @Override public void close() {
        end();
        glDeleteFramebuffers(checkpoint);
        glDeleteTextures(new int[]{savedColor, savedDepth, beforeColor, beforeDepth, batchDepth});
        glDeleteProgram(validateProgram);
        glDeleteBuffers(counts);
        glDeleteQueries(query);
        checkpoint = savedColor = savedDepth = beforeColor = beforeDepth = batchDepth = 0;
        validateProgram = counts = query = 0;
    }
}
