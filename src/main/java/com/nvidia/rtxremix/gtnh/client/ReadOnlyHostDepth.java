package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.CompositeDepthFrame;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

import static org.lwjgl.opengl.GL45C.*;

/**
 * Draws to the same color image through a temporary color-only FBO. The depth image
 * is never attached to the draw FBO while sampled, even by neighboring fragments.
 * Host texture state, attachments and their lifetime remain with the host.
 */
@Lwjgl3Aware
final class ReadOnlyHostDepth implements AutoCloseable {
    private int framebuffer;
    private int nearest;
    private boolean attached;

    boolean begin(CompositeDepthFrame.Target target, int color, int copyFormat) {
        int depth = target.depthName();
        if (color == 0 || depth == color || depth == 0 || target.depthType() != GL_TEXTURE
                || glGetTextureParameteri(depth, GL_TEXTURE_TARGET) != GL_TEXTURE_2D
                || glGetTextureParameteri(color, GL_TEXTURE_TARGET) != GL_TEXTURE_2D
                || glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_WIDTH) != target.width()
                || glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_HEIGHT) != target.height()
                || glGetTextureParameteri(depth, GL_TEXTURE_BASE_LEVEL) != 0
                || glGetTextureParameteri(depth, GL_TEXTURE_SWIZZLE_R) != GL_RED) return false;
        int format = glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_INTERNAL_FORMAT);
        if (format == GL_DEPTH24_STENCIL8 || format == GL_DEPTH32F_STENCIL8) {
            if (glGetTextureParameteri(depth, GL_DEPTH_STENCIL_TEXTURE_MODE) != GL_DEPTH_COMPONENT) return false;
            format = format == GL_DEPTH24_STENCIL8 ? GL_DEPTH_COMPONENT24 : GL_DEPTH_COMPONENT32F;
        }
        if (format != copyFormat || (format != GL_DEPTH_COMPONENT24 && format != GL_DEPTH_COMPONENT32F)) return false;
        if (framebuffer == 0) framebuffer = glCreateFramebuffers();
        if (framebuffer == 0) return false;
        if (nearest == 0) {
            nearest = glCreateSamplers();
            if (nearest == 0) return false;
            glSamplerParameteri(nearest, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glSamplerParameteri(nearest, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glSamplerParameteri(nearest, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glSamplerParameteri(nearest, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        }
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, color, 0);
        attached = true;
        return glCheckNamedFramebufferStatus(framebuffer, GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    }

    int framebuffer() { return framebuffer; }
    int sampler() { return nearest; }

    void release() {
        if (attached) glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, 0, 0);
        attached = false;
    }

    @Override public void close() {
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        if (nearest != 0) glDeleteSamplers(nearest);
        framebuffer = nearest = 0;
        attached = false;
    }
}
