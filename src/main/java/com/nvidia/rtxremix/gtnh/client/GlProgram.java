package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

import static org.lwjgl.opengl.GL45C.*;

@Lwjgl3Aware
final class GlProgram {
    private static final String FULLSCREEN_VERTEX = """
            #version 330 core
            out vec2 uv;
            void main() {
                uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    private GlProgram() {}

    static int fullscreen(String fragment) {
        return graphics(FULLSCREEN_VERTEX, fragment);
    }

    static int graphics(String vertex, String fragment) {
        return link(new int[]{GL_VERTEX_SHADER, GL_FRAGMENT_SHADER}, new String[]{vertex, fragment});
    }

    static int compute(String source) {
        return link(new int[]{GL_COMPUTE_SHADER}, new String[]{source});
    }

    private static int link(int[] types, String[] sources) {
        int program = glCreateProgram();
        int[] stages = new int[types.length];
        boolean linked = false;
        try {
            for (int i = 0; i < types.length; i++) {
                int shader = stages[i] = glCreateShader(types[i]);
                glShaderSource(shader, sources[i]);
                glCompileShader(shader);
                if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
                    throw new IllegalStateException(glGetShaderInfoLog(shader));
                }
                glAttachShader(program, shader);
            }
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) {
                throw new IllegalStateException(glGetProgramInfoLog(program));
            }
            linked = true;
            return program;
        } finally {
            for (int shader : stages) if (shader != 0) glDeleteShader(shader);
            if (!linked) glDeleteProgram(program);
        }
    }
}
