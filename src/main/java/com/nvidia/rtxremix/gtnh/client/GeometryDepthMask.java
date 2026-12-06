package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.joml.FrustumIntersection;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;

import java.util.List;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.system.MemoryUtil.memAddress;

@Lwjgl3Aware
final class GeometryDepthMask implements AutoCloseable {
    private static final int BOUNDS_PADDING = 2;
    private static final int[] BOX_TRIANGLES = {
            0, 2, 3, 0, 3, 1, 4, 5, 7, 4, 7, 6,
            0, 4, 6, 0, 6, 2, 1, 3, 7, 1, 7, 5,
            0, 1, 5, 0, 5, 4, 2, 6, 7, 2, 7, 3
    };
    private static final String VERTEX = """
            #version 330 core
            layout(location = 0) in vec3 position;
            uniform mat4 modelToClip;
            uniform vec3 sectionOffset;
            uniform bool expandSection;
            void main() {
                // Match the slight expansion in Forge's chunk display lists.
                vec3 vertex = expandSection ? (position + 8.0) * 1.000001 - 8.0 : position;
                gl_Position = modelToClip * vec4(vertex + sectionOffset, 1.0);
            }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            uniform float glassSurface;
            uniform sampler2D terrainPreview;
            out vec4 surface;
            void main() {
                float previewDepth = glassSurface > 1.5 ? texelFetch(terrainPreview, ivec2(gl_FragCoord.xy), 0).r : 1.0;
                surface = vec4(gl_FragCoord.z, glassSurface, previewDepth, 1.0);
            }
            """;
    private static final int[] STATES = {
            GL_DEPTH_TEST, GL_CULL_FACE, GL_STENCIL_TEST, GL_SCISSOR_TEST,
            GL_COLOR_LOGIC_OP, GL_POLYGON_OFFSET_FILL, GL_RASTERIZER_DISCARD, GL_SAMPLE_ALPHA_TO_COVERAGE
    };
    private final boolean[] enabled = new boolean[STATES.length];
    private final boolean compatibilityProfile =
            (glGetInteger(GL_CONTEXT_PROFILE_MASK) & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0;
    private final int program = GlProgram.graphics(VERTEX, FRAGMENT);
    private final int matrix = glGetUniformLocation(program, "modelToClip");
    private final int sectionOffset = glGetUniformLocation(program, "sectionOffset");
    private final int expandSection = glGetUniformLocation(program, "expandSection");
    private final int glassSurface = glGetUniformLocation(program, "glassSurface");
    private final int vao = glCreateVertexArrays();
    private final int framebuffer = glCreateFramebuffers();
    private final FrustumIntersection frustum = new FrustumIntersection();
    private final Vector3f rasterOffset = new Vector3f();
    private int depth;
    private int physicalSurfaces;
    private int sectionBounds;
    private int width;
    private int height;

    GeometryDepthMask() {
        glEnableVertexArrayAttrib(vao, 0);
        glVertexArrayAttribFormat(vao, 0, 3, GL_FLOAT, false, 0);
        glVertexArrayAttribBinding(vao, 0, 0);
        glNamedFramebufferDrawBuffer(framebuffer, GL_NONE);
        glNamedFramebufferReadBuffer(framebuffer, GL_NONE);
    }

    int render(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean forgeExpansion) {
        return renderSections(frameWidth, frameHeight, camera, geometry, false, forgeExpansion, true);
    }

    int renderShapes(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> sections, boolean forgeExpansion, Runnable drawModels) {
        boolean hasSections = sections != null && !sections.isEmpty();
        return render(frameWidth, frameHeight, hasSections, hasSections && forgeExpansion, () -> {
            if (hasSections) {
                setTransform(camera.rasterProjection());
                drawSections(camera, sections, false);
                if (drawModels != null) {
                    glDisable(GL_CULL_FACE);
                    glUniform1i(expandSection, 0);
                    glUniform3f(sectionOffset, 0, 0, 0);
                }
            }
            if (drawModels != null) drawModels.run();
        });
    }

    int renderWater(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean forgeExpansion) {
        return render(frameWidth, frameHeight, camera, geometry, forgeExpansion);
    }

    int renderPhysicalTranslucency(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> water, List<TerrainScene.DepthGeometry> glass,
            List<TerrainScene.DepthGeometry> clearGlass, int previewDepth, boolean forgeExpansion) {
        return render(frameWidth, frameHeight, true, forgeExpansion, true, () -> {
            setTransform(camera.rasterProjection());
            glUniform1f(glassSurface, 0f);
            drawSections(camera, water, false);
            glUniform1f(glassSurface, 1f);
            drawSections(camera, glass, false);
            if (previewDepth != 0 && !clearGlass.isEmpty()) drawClearGlass(camera, clearGlass, previewDepth);
        });
    }

    private void drawClearGlass(SceneCamera camera, List<TerrainScene.DepthGeometry> geometry, int previewDepth) {
        int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int previousTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
        int previousSampler = glGetIntegeri(GL_SAMPLER_BINDING, 0);
        try {
            glBindSampler(0, 0);
            glBindTexture(GL_TEXTURE_2D, previewDepth);
            glUniform1f(glassSurface, 2f);
            drawSections(camera, geometry, false);
        } finally {
            glBindTexture(GL_TEXTURE_2D, previousTexture);
            glBindSampler(0, previousSampler);
            glActiveTexture(activeTexture);
        }
    }

    int renderTranslucentFallback(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, List<TerrainSection.Build> unresolved, boolean forgeExpansion) {
        return render(frameWidth, frameHeight, false, forgeExpansion, () -> {
            setTransform(camera.rasterProjection());
            drawSections(camera, geometry, false);
            if (!unresolved.isEmpty()) drawSectionBounds(camera, unresolved);
        });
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
        for (var section : unresolved) {
            camera.rasterOffset(section.x(), section.y(), section.z(), rasterOffset);
            glUniform3f(sectionOffset, rasterOffset.x, rasterOffset.y, rasterOffset.z);
            draw(sectionBounds, BOX_TRIANGLES.length);
        }
    }

    int renderLeaves(int frameWidth, int frameHeight, SceneCamera camera, List<TerrainScene.DepthGeometry> geometry) {
        return renderSections(frameWidth, frameHeight, camera, geometry, true, true, true);
    }

    private int renderSections(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean cullSections, boolean forgeExpansion, boolean cullBackFaces) {
        return render(frameWidth, frameHeight, cullBackFaces, forgeExpansion, () -> {
            var projection = camera.rasterProjection();
            setTransform(projection);
            if (cullSections) frustum.set(projection);
            drawSections(camera, geometry, cullSections);
        });
    }

    private void drawSections(SceneCamera camera, List<TerrainScene.DepthGeometry> geometry, boolean cullSections) {
        for (var mesh : geometry) {
            camera.rasterOffset(mesh.x(), mesh.y(), mesh.z(), rasterOffset);
            float x = rasterOffset.x;
            float y = rasterOffset.y;
            float z = rasterOffset.z;
            if (cullSections && !frustum.testAab(x - 2, y - 2, z - 2, x + 18, y + 18, z + 18)) continue;
            glUniform3f(sectionOffset, x, y, z);
            draw(mesh.buffer(), mesh.vertices());
        }
    }

    int render(int frameWidth, int frameHeight, boolean chunkGeometry, Runnable drawGeometry) {
        return render(frameWidth, frameHeight, chunkGeometry, chunkGeometry, drawGeometry);
    }

    private int render(int frameWidth, int frameHeight, boolean chunkGeometry, boolean forgeExpansion,
            Runnable drawGeometry) {
        return render(frameWidth, frameHeight, chunkGeometry, forgeExpansion, false, drawGeometry);
    }

    private int render(int frameWidth, int frameHeight, boolean chunkGeometry, boolean forgeExpansion,
            boolean classify, Runnable drawGeometry) {
        if (depth == 0 || frameWidth != width || frameHeight != height) {
            if (depth != 0) glDeleteTextures(depth);
            if (physicalSurfaces != 0) {
                glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, 0, 0);
                glDeleteTextures(physicalSurfaces);
                physicalSurfaces = 0;
            }
            glNamedFramebufferDrawBuffer(framebuffer, GL_NONE);
            depth = TerrainComposite.makeDepthTexture(frameWidth, frameHeight);
            glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, depth, 0);
            if (glCheckNamedFramebufferStatus(framebuffer, GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Geometry mask framebuffer is incomplete");
            }
            width = frameWidth;
            height = frameHeight;
        }
        if (classify && physicalSurfaces == 0) {
            physicalSurfaces = glCreateTextures(GL_TEXTURE_2D);
            glTextureStorage2D(physicalSurfaces, 1, GL_RGBA32F, width, height);
            glTextureParameteri(physicalSurfaces, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTextureParameteri(physicalSurfaces, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTextureParameteri(physicalSurfaces, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTextureParameteri(physicalSurfaces, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, physicalSurfaces, 0);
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
            var colorMask = classify ? stack.malloc(4) : null;
            boolean blend = classify && glIsEnabledi(GL_BLEND, 0);
            // Angelica 2.2.43 redirects the buffer overload through a scalar query.
            if (classify) nglGetBooleani_v(GL_COLOR_WRITEMASK, 0, memAddress(colorMask));
            try {
                glNamedFramebufferDrawBuffer(framebuffer, classify ? GL_COLOR_ATTACHMENT0 : GL_NONE);
                if (classify && glCheckNamedFramebufferStatus(framebuffer, GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                    throw new IllegalStateException("Physical transparency mask framebuffer is incomplete");
                }
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                glViewport(0, 0, width, height);
                glEnable(GL_DEPTH_TEST);
                if (chunkGeometry) glEnable(GL_CULL_FACE);
                else glDisable(GL_CULL_FACE);
                glDisable(GL_STENCIL_TEST);
                glDisable(GL_SCISSOR_TEST);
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
                glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, stack.floats(1f));
                glUseProgram(program);
                glUniform1f(glassSurface, 0f);
                glUniform1i(expandSection, forgeExpansion ? 1 : 0);
                glUniform3f(sectionOffset, 0, 0, 0);
                glBindVertexArray(vao);
                drawGeometry.run();
            } finally {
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
                glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, oldDraw);
            }
        }
        return classify ? physicalSurfaces : depth;
    }

    void setTransform(Matrix4fc modelToClip) {
        try (var stack = MemoryStack.stackPush()) {
            glUniformMatrix4fv(matrix, false, modelToClip.get(stack.mallocFloat(16)));
        }
    }

    void draw(int buffer, int vertices) {
        glVertexArrayVertexBuffer(vao, 0, buffer, 0, 3 * Float.BYTES);
        glDrawArrays(GL_TRIANGLES, 0, vertices);
    }

    @Override
    public void close() {
        glDeleteVertexArrays(vao);
        glDeleteFramebuffers(framebuffer);
        glDeleteProgram(program);
        if (depth != 0) glDeleteTextures(depth);
        if (physicalSurfaces != 0) glDeleteTextures(physicalSurfaces);
        if (sectionBounds != 0) glDeleteBuffers(sectionBounds);
    }
}
