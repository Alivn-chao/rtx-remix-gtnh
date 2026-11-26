package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.joml.FrustumIntersection;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;

import java.util.List;

import static org.lwjgl.opengl.GL45C.*;

@Lwjgl3Aware
final class GeometryDepthMask implements AutoCloseable {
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
            void main() {}
            """;
    private static final int[] STATES = {GL_DEPTH_TEST, GL_CULL_FACE, GL_STENCIL_TEST, GL_SCISSOR_TEST};
    private final boolean[] enabled = new boolean[STATES.length];
    private final int program = GlProgram.graphics(VERTEX, FRAGMENT);
    private final int matrix = glGetUniformLocation(program, "modelToClip");
    private final int sectionOffset = glGetUniformLocation(program, "sectionOffset");
    private final int expandSection = glGetUniformLocation(program, "expandSection");
    private final int vao = glCreateVertexArrays();
    private final int framebuffer = glCreateFramebuffers();
    private final FrustumIntersection frustum = new FrustumIntersection();
    private final Vector3f rasterOffset = new Vector3f();
    private int depth;
    private int width;
    private int height;

    GeometryDepthMask() {
        glEnableVertexArrayAttrib(vao, 0);
        glVertexArrayAttribFormat(vao, 0, 3, GL_FLOAT, false, 0);
        glVertexArrayAttribBinding(vao, 0, 0);
        glNamedFramebufferDrawBuffer(framebuffer, GL_NONE);
        glNamedFramebufferReadBuffer(framebuffer, GL_NONE);
    }

    int render(int frameWidth, int frameHeight, SceneCamera camera, List<TerrainScene.DepthGeometry> geometry) {
        return renderSections(frameWidth, frameHeight, camera, geometry, false, true, true);
    }

    int renderWater(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean forgeExpansion) {
        return renderSections(frameWidth, frameHeight, camera, geometry, false, forgeExpansion, true);
    }

    int renderTranslucentFallback(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean forgeExpansion) {
        return renderSections(frameWidth, frameHeight, camera, geometry, false, forgeExpansion, false);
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
            for (var mesh : geometry) {
                camera.rasterOffset(mesh.x(), mesh.y(), mesh.z(), rasterOffset);
                float x = rasterOffset.x;
                float y = rasterOffset.y;
                float z = rasterOffset.z;
                if (cullSections && !frustum.testAab(x - 2, y - 2, z - 2, x + 18, y + 18, z + 18)) continue;
                glUniform3f(sectionOffset, x, y, z);
                draw(mesh.buffer(), mesh.vertices());
            }
        });
    }

    int render(int frameWidth, int frameHeight, boolean chunkGeometry, Runnable drawGeometry) {
        return render(frameWidth, frameHeight, chunkGeometry, chunkGeometry, drawGeometry);
    }

    private int render(int frameWidth, int frameHeight, boolean chunkGeometry, boolean forgeExpansion,
            Runnable drawGeometry) {
        if (depth == 0 || frameWidth != width || frameHeight != height) {
            if (depth != 0) glDeleteTextures(depth);
            depth = TerrainComposite.makeDepthTexture(frameWidth, frameHeight);
            glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, depth, 0);
            if (glCheckNamedFramebufferStatus(framebuffer, GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Geometry mask framebuffer is incomplete");
            }
            width = frameWidth;
            height = frameHeight;
        }

        int oldDraw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int oldDepthFunction = glGetInteger(GL_DEPTH_FUNC);
        int oldFrontFace = glGetInteger(GL_FRONT_FACE);
        int oldCull = glGetInteger(GL_CULL_FACE_MODE);
        boolean oldDepthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
        for (int i = 0; i < STATES.length; i++) enabled[i] = glIsEnabled(STATES[i]);

        try (var stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocInt(4);
            glGetIntegerv(GL_VIEWPORT, viewport);
            try {
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                glViewport(0, 0, width, height);
                glEnable(GL_DEPTH_TEST);
                if (chunkGeometry) glEnable(GL_CULL_FACE);
                else glDisable(GL_CULL_FACE);
                glDisable(GL_STENCIL_TEST);
                glDisable(GL_SCISSOR_TEST);
                glCullFace(GL_BACK);
                glFrontFace(GL_CCW);
                glDepthMask(true);
                glDepthFunc(GL_LESS);
                glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, stack.floats(1f));
                glUseProgram(program);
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
                for (int i = 0; i < STATES.length; i++) {
                    if (enabled[i]) glEnable(STATES[i]);
                    else glDisable(STATES[i]);
                }
                glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, oldDraw);
            }
        }
        return depth;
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
    }
}
