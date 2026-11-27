package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.CompositeDepthFrame;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.IntSupplier;

import static org.lwjgl.opengl.GL45C.*;

/** Speculative color handoff with an exact host framebuffer checkpoint for the opaque entity pass. */
@Lwjgl3Aware
final class TessellatorColorHandoff implements AutoCloseable {
    private static final int BATCH_LIMIT = 4;
    private static final String VALIDATE = """
            #version 430 core
            layout(local_size_x = 16, local_size_y = 16) in;
            layout(binding = 0) uniform sampler2D beforeDepth;
            layout(binding = 1) uniform sampler2D batchDepth;
            layout(binding = 2) uniform sampler2D finalDepth;
            layout(binding = 3) uniform sampler2D beforeColor;
            layout(binding = 4) uniform sampler2D finalColor;
            layout(binding = 5) uniform sampler2D remixDepth;
            layout(r32f, binding = 0) uniform image2D ownedDepth;
            layout(rgba8, binding = 1) uniform image2D ownedColor;
            layout(std430, binding = 0) buffer Coverage { uint changed[%d]; uint missing; } coverage;
            uniform int batchIndex;
            uniform vec2 clipPlanes;
            float viewDepth(float d) {
                float n = clipPlanes.x, f = clipPlanes.y;
                return n * f / (f - d * (f - n));
            }
            void main() {
                ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
                ivec2 size = imageSize(ownedDepth);
                if (any(greaterThanEqual(pixel, size))) return;
                float owned = imageLoad(ownedDepth, pixel).r;
                if (batchIndex >= 0) {
                    float before = texelFetch(beforeDepth, pixel, 0).r;
                    float batch = texelFetch(batchDepth, pixel, 0).r;
                    if (!(batch < before)) return;
                    atomicAdd(coverage.changed[batchIndex], 1u);
                    vec4 original = texelFetch(beforeColor, pixel, 0);
                    // A nearer candidate can replace another owner's pixel if nothing touched it between draws.
                    if (!(batch > 0.0) || (owned > 0.0 && (before != owned
                            || any(notEqual(original, imageLoad(ownedColor, pixel)))))) {
                        atomicOr(coverage.missing, 1u);
                        return;
                    }
                    imageStore(ownedDepth, pixel, vec4(batch));
                    imageStore(ownedColor, pixel, original);
                    return;
                }
                if (!(owned > 0.0)) return;
                // A later draw may have depended on the withheld color. Replay if it touched this pixel.
                if (texelFetch(finalDepth, pixel, 0).r != owned
                        || any(notEqual(imageLoad(ownedColor, pixel), texelFetch(finalColor, pixel, 0)))) {
                    atomicOr(coverage.missing, 1u);
                    return;
                }
                vec2 uv = (vec2(pixel) + 0.5) / vec2(size);
                ivec2 raySize = textureSize(remixDepth, 0);
                ivec2 rayPixel = clamp(ivec2(vec2(uv.x, 1.0 - uv.y) * vec2(raySize)), ivec2(0), raySize - 1);
                float traced = texelFetch(remixDepth, rayPixel, 0).r;
                float distance = viewDepth(owned);
                if (!(traced > 0.0 && traced < 1.0)
                        || !(abs(viewDepth(traced) - distance) <= 0.8 * min(0.24, 0.035 + 0.004 * distance))) {
                    atomicOr(coverage.missing, 1u);
                }
            }
            """.formatted(BATCH_LIMIT);

    private final int[] textures = new int[6];
    private final int[] samplers = new int[6];
    private final int[] queries = new int[BATCH_LIMIT];
    private int validateProgram;
    private int clipPlanes;
    private int batchIndex;
    private int counts;
    private int checkpoint;
    private int savedColor;
    private int savedDepth;
    private int beforeColor;
    private int beforeDepth;
    private int batchDepth;
    private int ownedColor;
    private int ownedDepth;
    private int width;
    private int height;
    private CompositeDepthFrame.Target target;
    private int colorAttachment;
    private int attempted;
    private int published;
    private boolean committed;
    private int visibleBatches;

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
        visibleBatches = 0;
    }

    boolean hasCandidateSlot() { return target != null && attempted < BATCH_LIMIT; }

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
        if (attempted == 0) {
            try (var stack = MemoryStack.stackPush()) {
                glNamedBufferSubData(counts, 0, stack.callocInt(BATCH_LIMIT + 1));
            }
            glClearTexImage(ownedDepth, 0, GL_RED, GL_FLOAT, (ByteBuffer) null);
        }
        copyTexture(beforeColor);
        copyTexture(beforeDepth);
        int slot = attempted++;
        glBeginQuery(GL_SAMPLES_PASSED, queries[slot]);
        glColorMask(false, false, false, false);
        int count;
        try {
            count = draw.getAsInt();
        } finally {
            glColorMask(true, true, true, true);
            glEndQuery(GL_SAMPLES_PASSED);
        }
        copyTexture(batchDepth);
        checkPixels(new int[]{beforeDepth, batchDepth, 0, beforeColor}, slot, 0f, 0f);
        return count;
    }

    Runnable publicationReceipt() {
        int bit = 1 << attempted;
        return () -> published |= bit;
    }

    boolean attempted() { return attempted != 0; }
    boolean needsRestore() { return attempted() && !committed; }
    int ownedDepth() { return ownedDepth; }

    boolean validate(CompositeDepthFrame.Target current, int finalDepth, int finalColor, int remixDepth,
            float near, float far) {
        if (!attempted() || published != (1 << attempted) - 1 || !target.equals(current)
                || colorAttachment != colorAttachment(target)
                || glGetInteger(GL_DRAW_BUFFER0) != GL_COLOR_ATTACHMENT0 || glGetInteger(GL_DRAW_BUFFER1) != GL_NONE
                || glIsEnabled(GL_RASTERIZER_DISCARD) || glIsEnabled(GL_COLOR_LOGIC_OP)) return false;
        try (var stack = MemoryStack.stackPush()) {
            if (!writesAllColorChannels(stack)) return false;
        }
        checkPixels(new int[]{0, 0, finalDepth, 0, finalColor, remixDepth}, -1, near, far);
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocInt(BATCH_LIMIT + 1);
            glGetNamedBufferSubData(counts, 0, result);
            if (result.get(BATCH_LIMIT) != 0) return false;
            for (int i = 0; i < attempted; i++) {
                int samples = glGetQueryObjectui(queries[i], GL_QUERY_RESULT);
                // Equal-depth writes and overlapping samples cannot be represented by a strict depth delta.
                if (result.get(i) != samples) return false;
                if (samples != 0) visibleBatches++;
            }
            return true;
        }
    }

    private void checkPixels(int[] sources, int slot, float near, float far) {
        int previous = glGetInteger(GL_CURRENT_PROGRAM);
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        int oldIndexedBuffer = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 0);
        long oldBufferOffset = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, 0);
        long oldBufferSize = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, 0);
        int oldBuffer = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        var oldDepth = ImageBinding.read(0);
        var oldColor = ImageBinding.read(1);
        try {
            for (int i = 0; i < sources.length; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                textures[i] = glGetInteger(GL_TEXTURE_BINDING_2D);
                samplers[i] = glGetIntegeri(GL_SAMPLER_BINDING, i);
                glBindTexture(GL_TEXTURE_2D, sources[i]);
                glBindSampler(i, 0);
            }
            glBindImageTexture(0, ownedDepth, 0, false, 0, GL_READ_WRITE, GL_R32F);
            glBindImageTexture(1, ownedColor, 0, false, 0, GL_READ_WRITE, GL_RGBA8);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, counts);
            glUseProgram(validateProgram);
            glUniform1i(batchIndex, slot);
            glUniform2f(clipPlanes, near, far);
            glDispatchCompute((width + 15) / 16, (height + 15) / 16, 1);
            glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT
                    | GL_TEXTURE_FETCH_BARRIER_BIT | GL_TEXTURE_UPDATE_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT);
        } finally {
            glUseProgram(previous);
            oldDepth.restore(0);
            oldColor.restore(1);
            if (oldIndexedBuffer != 0 && oldBufferSize > 0) {
                glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 0, oldIndexedBuffer, oldBufferOffset, oldBufferSize);
            } else {
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, oldIndexedBuffer);
            }
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, oldBuffer);
            for (int i = 0; i < sources.length; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                glBindTexture(GL_TEXTURE_2D, textures[i]);
                glBindSampler(i, samplers[i]);
            }
            glActiveTexture(active);
        }
    }

    int commit() {
        committed = true;
        return visibleBatches;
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
        attempted = published = 0;
        committed = false;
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
            batchIndex = glGetUniformLocation(validateProgram, "batchIndex");
            counts = glCreateBuffers();
            glNamedBufferStorage(counts, (BATCH_LIMIT + 1L) * Integer.BYTES, GL_DYNAMIC_STORAGE_BIT);
            glCreateQueries(GL_SAMPLES_PASSED, queries);
            checkpoint = glCreateFramebuffers();
            savedColor = makeColor(w, h);
            savedDepth = TerrainComposite.makeDepthTexture(w, h);
            beforeColor = makeColor(w, h);
            beforeDepth = TerrainComposite.makeDepthTexture(w, h);
            batchDepth = TerrainComposite.makeDepthTexture(w, h);
            ownedColor = makeColor(w, h);
            ownedDepth = makeTexture(GL_R32F, w, h);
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
        return makeTexture(GL_RGBA8, width, height);
    }

    private static int makeTexture(int format, int width, int height) {
        int name = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(name, 1, format, width, height);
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
        glDeleteTextures(new int[]{savedColor, savedDepth, beforeColor, beforeDepth, batchDepth, ownedColor, ownedDepth});
        glDeleteProgram(validateProgram);
        glDeleteBuffers(counts);
        glDeleteQueries(queries);
        Arrays.fill(queries, 0);
        checkpoint = savedColor = savedDepth = beforeColor = beforeDepth = batchDepth = 0;
        ownedColor = ownedDepth = validateProgram = counts = 0;
    }

    @Lwjgl3Aware
    private record ImageBinding(int texture, int level, boolean layered, int layer, int access, int format) {
        static ImageBinding read(int unit) {
            return new ImageBinding(glGetIntegeri(GL_IMAGE_BINDING_NAME, unit),
                    glGetIntegeri(GL_IMAGE_BINDING_LEVEL, unit), glGetIntegeri(GL_IMAGE_BINDING_LAYERED, unit) != 0,
                    glGetIntegeri(GL_IMAGE_BINDING_LAYER, unit), glGetIntegeri(GL_IMAGE_BINDING_ACCESS, unit),
                    glGetIntegeri(GL_IMAGE_BINDING_FORMAT, unit));
        }

        void restore(int unit) {
            if (texture == 0) glBindImageTexture(unit, 0, 0, false, 0, GL_READ_ONLY, GL_R8);
            else glBindImageTexture(unit, texture, level, layered, layer, access, format);
        }
    }
}
