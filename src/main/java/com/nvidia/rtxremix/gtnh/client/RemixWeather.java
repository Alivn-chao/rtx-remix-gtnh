package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizon.gtnhlib.client.renderer.vertex.VertexFormatElement;
import com.gtnewhorizons.angelica.glsm.ffp.InstancedGlslHelpers;
import com.gtnewhorizons.angelica.glsm.ffp.Instancing;
import com.gtnewhorizons.angelica.glsm.ffp.WeatherInstancedAttribs;
import com.gtnewhorizons.angelica.glsm.ffp.WeatherParams;
import com.gtnewhorizons.angelica.glsm.ffp.WeatherQuadMesh;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;
import org.joml.Matrix4f;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL45C.*;

/** Replays the host precipitation geometry over the current Remix frame. */
@Lwjgl3Aware
final class RemixWeather implements AutoCloseable {
    private static final ResourceLocation RAIN = new ResourceLocation("textures/environment/rain.png");
    private static final ResourceLocation SNOW = new ResourceLocation("textures/environment/snow.png");
    static final boolean MERGE_INSTANCED_BATCHES = Boolean.getBoolean("rtxremix.gtnh.mergeWeatherBatches");
    private static final String VERTEX_HEADER = """
            #version 330 core
            uniform mat4 ModelViewMat;
            uniform mat4 ProjMat;
            out vec2 texCoord;
            out vec4 vertexColor;
            out vec3 viewPosition;
            out vec2 lightmapUv;
            """;
    private static final String TRANSFORM = """
                viewPosition = (ModelViewMat * vertex).xyz;
                gl_Position = ProjMat * vec4(viewPosition, 1.0);
                texCoord = tex0.xy;
                lightmapUv = (tex1.xy + vec2(8.0)) / 256.0;
            }
            """;
    private static final String TESSELLATOR_VERTEX = VERTEX_HEADER + """
            layout(location = 0) in vec3 Position;
            layout(location = 1) in vec2 UV0;
            layout(location = 2) in vec4 Color;
            layout(location = 3) in vec2 UV2;
            void main() {
                vec4 vertex = vec4(Position, 1.0);
                vec4 tex0 = vec4(UV0, 0.0, 1.0);
                vec4 tex1 = vec4(UV2, 0.0, 1.0);
                vertexColor = Color;
            """ + TRANSFORM;

    private final Matrix4f model = new Matrix4f(), projection = new Matrix4f();
    private final float[] matrix = new float[16];
    private final ArrayList<Batch> batches = new ArrayList<>(2);
    private final WeatherBackend backend;
    private Program tessellatorProgram, instancedProgram;
    private InstancedWeatherLayout instancedLayout;
    private int vao, vertices, indices, quadCapacity;
    private CompositeDepthFrame.Target target;
    private boolean capturing, disabled;
    private boolean loggedDraw;
    private int lastInputBatches, lastBatchCount, lastValidInstances, lastDrawCalls;
    private int lastEmptyRequests, lastRejectedRequests, lastMergedCount;
    private boolean lastDrawNeededSceneColor;
    private boolean mergeInstancedBatches = MERGE_INSTANCED_BATCHES;

    RemixWeather() {
        this.backend = null;
    }

    RemixWeather(WeatherBackend backend) {
        this.backend = backend;
    }

    private boolean isBackendPrepare(boolean instanced) {
        return backend != null ? backend.prepare(instanced) : prepare(instanced);
    }

    private int backendVao() {
        return backend != null ? backend.vao() : WeatherQuadMesh.vao();
    }

    private int backendBindTexture(ResourceLocation texture) {
        if (backend != null) return backend.bindTexture(texture);
        Minecraft.getMinecraft().getTextureManager().bindTexture(texture);
        return boundTexture(0);
    }

    private int backendBoundTexture(int unit) {
        return backend != null ? backend.boundTexture(unit) : boundTexture(unit);
    }

    private int backendKnownTexture(ResourceLocation location) {
        if (backend != null) return backend.knownTexture(location);
        var texture = Minecraft.getMinecraft().getTextureManager().getTexture(location);
        return texture != null ? texture.getGlTextureId() : 0;
    }

    private WeatherSnapshot backendSnapshot() {
        return backend != null ? backend.snapshot() : WeatherSnapshot.capture(instancedLayout);
    }

    private int backendSaveActiveTexture() {
        return backend != null ? backend.activeTexture() : glGetInteger(GL_ACTIVE_TEXTURE);
    }

    private void backendRestoreUnit0(int activeUnit, int previousTexture0) {
        if (backend != null) {
            backend.restoreUnit0(activeUnit, previousTexture0);
            return;
        }
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, previousTexture0);
        glActiveTexture(activeUnit);
    }

    void capture(CompositeDepthFrame.Target current, WorldCamera camera, Runnable draw) {
        if (draw == null) return;
        // MCPatcher can repeat the standard pass. Only the same target is redundant.
        if (target != null && target.equals(current)) return;
        if (target != null || current == null || camera == null) {
            if (target != null) lastRejectedRequests++;
            // A nested draw for a different target must not append to the outer capture.
            boolean previous = capturing;
            capturing = false;
            try {
                draw.run();
            } finally {
                capturing = previous;
            }
            return;
        }
        target = current;
        lastInputBatches = 0;
        lastBatchCount = 0;
        lastValidInstances = 0;
        lastDrawCalls = 0;
        lastEmptyRequests = 0;
        lastRejectedRequests = 0;
        lastMergedCount = 0;
        lastDrawNeededSceneColor = false;
        try {
            if (backend == null) camera.captureMatrices(model, projection);
            capturing = !disabled;
            draw.run();
        } finally {
            capturing = false;
        }
    }

    int captureTessellator(TessellatorAccessor batch) {
        if (!capturing || target == null || batch == null
                || batch.remixGtnh$primitive() != GL_QUADS || !batch.remixGtnh$isDrawing()
                || !batch.remixGtnh$hasTexture() || !batch.remixGtnh$hasColor()) {
            if (capturing) lastRejectedRequests++;
            return -1;
        }
        int used = batch.remixGtnh$usedInts();
        int[] rawVertices = batch.remixGtnh$vertices();
        if (used <= 0 || used % 32 != 0 || rawVertices == null || rawVertices.length < used) {
            lastRejectedRequests++;
            return -1;
        }
        int texture = backendBoundTexture(0);
        if (texture <= 0) {
            lastRejectedRequests++;
            return -1;
        }
        int rain = backendKnownTexture(RAIN);
        int snow = backendKnownTexture(SNOW);
        boolean isSnow = snow > 0 && snow == texture;
        if (!isSnow && (rain <= 0 || rain != texture)) {
            lastRejectedRequests++;
            return -1;
        }
        if (!isBackendPrepare(false)) {
            lastRejectedRequests++;
            return -1;
        }
        int lightmapId = backendBoundTexture(1);
        batches.add(new Batch(texture, isSnow, Arrays.copyOf(rawVertices, used), 0, 0, 0, 0, lightmapId, null));
        lastInputBatches++;
        lastBatchCount = batches.size();
        batch.remixGtnh$setDrawing(false);
        batch.remixGtnh$resetDraw();
        return used * Integer.BYTES;
    }

    boolean captureInstanced(ResourceLocation texture, int buffer, int first, int count) {
        if (!capturing || target == null || !isPrecipitationTexture(texture)
                || !isValidInstancedRange(buffer, first, count)) {
            if (capturing) lastRejectedRequests++;
            return false;
        }
        if (!isBackendPrepare(true)) {
            lastRejectedRequests++;
            return false;
        }
        int vaoId = backendVao();
        if (vaoId <= 0) {
            lastRejectedRequests++;
            return false;
        }
        int active = backendSaveActiveTexture();
        int previousTexture0 = backendBoundTexture(0);
        boolean committed = false;
        try {
            int textureId = backendBindTexture(texture);
            if (textureId <= 0) {
                lastRejectedRequests++;
                return false;
            }
            int lightmapId = backendBoundTexture(1);
            var params = backendSnapshot();
            appendInstanced(new Batch(textureId, texture.equals(SNOW), null, vaoId, buffer, first, count, lightmapId, params));
            lastInputBatches++;
            lastValidInstances += count;
            lastBatchCount = batches.size();
            committed = true;
            return true;
        } catch (RuntimeException | LinkageError error) {
            lastRejectedRequests++;
            return false;
        } finally {
            if (!committed) backendRestoreUnit0(active, previousTexture0);
        }
    }

    int captureInstancedBatch(ResourceLocation[] textures, int[] firsts, int layers, int count, int buffer) {
        if (!capturing || target == null) return -1;
        int nonEmpty = validateInstancedBatch(textures, firsts, layers, count, buffer);
        if (nonEmpty < 0) {
            lastRejectedRequests++;
            return -1;
        }
        if (nonEmpty == 0) {
            lastEmptyRequests++;
            return 0;
        }
        if (!isBackendPrepare(true)) {
            lastRejectedRequests++;
            return -1;
        }
        int vaoId = backendVao();
        if (vaoId <= 0) {
            lastRejectedRequests++;
            return -1;
        }
        int active = backendSaveActiveTexture();
        int previousTexture0 = backendBoundTexture(0);
        boolean committed = false;
        try {
            int[] resolvedTextures = new int[nonEmpty];
            boolean[] resolvedSnow = new boolean[nonEmpty];
            int[] resolvedFirsts = new int[nonEmpty];
            int[] resolvedCounts = new int[nonEmpty];
            int index = 0;
            int totalInstances = 0;
            for (int layer = 0; layer < layers; layer++) {
                int first = firsts[layer];
                int end = layer + 1 < layers ? firsts[layer + 1] : count;
                if (end == first) continue;
                var texture = textures[layer];
                int textureId = backendBindTexture(texture);
                if (textureId <= 0) {
                    lastRejectedRequests++;
                    return -1;
                }
                resolvedTextures[index] = textureId;
                resolvedSnow[index] = texture.equals(SNOW);
                resolvedFirsts[index] = first;
                resolvedCounts[index] = end - first;
                totalInstances += end - first;
                index++;
            }
            int lightmapId = backendBoundTexture(1);
            var params = backendSnapshot();
            for (int i = 0; i < nonEmpty; i++) {
                appendInstanced(new Batch(resolvedTextures[i], resolvedSnow[i], null, vaoId, buffer,
                        resolvedFirsts[i], resolvedCounts[i], lightmapId, params));
            }
            lastInputBatches += nonEmpty;
            lastValidInstances += totalInstances;
            lastBatchCount = batches.size();
            committed = true;
            return nonEmpty;
        } catch (RuntimeException | LinkageError error) {
            lastRejectedRequests++;
            return -1;
        } finally {
            if (!committed) backendRestoreUnit0(active, previousTexture0);
        }
    }

    private void appendInstanced(Batch next) {
        if (mergeInstancedBatches && !batches.isEmpty()) {
            var previous = batches.get(batches.size() - 1);
            if (canMergeInstanced(previous, next)) {
                batches.set(batches.size() - 1, new Batch(previous.texture(), previous.snow(), null,
                        previous.vao(), previous.buffer(), previous.first(),
                        previous.count() + next.count(), previous.lightmap(), previous.params()));
                lastMergedCount++;
                return;
            }
        }
        batches.add(next);
    }

    static boolean canMergeInstanced(Batch previous, Batch next) {
        if (previous == null || next == null || previous.data() != null || next.data() != null) return false;
        if (previous.texture() <= 0 || previous.texture() != next.texture()) return false;
        if (previous.snow() != next.snow()) return false;
        if (previous.vao() <= 0 || previous.vao() != next.vao()) return false;
        if (previous.buffer() <= 0 || previous.buffer() != next.buffer()) return false;
        if (previous.lightmap() != next.lightmap()) return false;
        if (previous.params() == null || !previous.params().sameValues(next.params())) return false;
        long prevEnd = (long) previous.first() + previous.count();
        return previous.first() >= 0 && previous.count() > 0 && next.count() > 0
                && prevEnd == next.first()
                && (long) previous.count() + next.count() <= Integer.MAX_VALUE;
    }

    static boolean isPrecipitationTexture(ResourceLocation texture) {
        return texture != null && (texture.equals(RAIN) || texture.equals(SNOW));
    }

    static boolean isValidInstancedRange(int buffer, int first, int count) {
        return buffer > 0 && first >= 0 && count > 0 && (long) first + count <= Integer.MAX_VALUE;
    }

    static int validateInstancedBatch(ResourceLocation[] textures, int[] firsts, int layers, int count, int buffer) {
        if (buffer <= 0 || textures == null || firsts == null || layers <= 0 || count <= 0
                || layers > textures.length || layers > firsts.length) {
            return -1;
        }
        int nonEmpty = 0;
        for (int layer = 0; layer < layers; layer++) {
            int first = firsts[layer];
            int end = layer + 1 < layers ? firsts[layer + 1] : count;
            if (first < 0 || first > count || end < first || end > count) return -1;
            if (end == first) continue;
            if (!isPrecipitationTexture(textures[layer])) return -1;
            nonEmpty++;
        }
        return nonEmpty;
    }

    private boolean prepare(boolean instanced) {
        if (disabled) return false;
        if (instanced ? instancedProgram != null : tessellatorProgram != null) return true;
        try (var source = RemixWeather.class.getResourceAsStream("/assets/rtxremixgtnh/shaders/rain_refraction.fsh")) {
            if (source == null) throw new IOException("Missing rain_refraction.fsh");
            String fragment = new String(source.readAllBytes(), StandardCharsets.UTF_8);
            if (instanced) {
                instancedLayout = InstancedWeatherLayout.resolve(WeatherInstancedAttribs.class, WeatherParams.class);
                instancedProgram = new Program(instancedVertex(), fragment);
            } else {
                tessellatorProgram = new Program(TESSELLATOR_VERTEX, fragment);
                vao = glCreateVertexArrays();
                vertices = glCreateBuffers();
                indices = glCreateBuffers();
                glVertexArrayVertexBuffer(vao, 0, vertices, 0, 32);
                glVertexArrayElementBuffer(vao, indices);
                attribute(0, 3, GL_FLOAT, false, 0);
                attribute(1, 2, GL_FLOAT, false, 12);
                attribute(2, 4, GL_UNSIGNED_BYTE, true, 20);
                attribute(3, 2, GL_UNSIGNED_SHORT, false, 28);
            }
            return true;
        } catch (IOException | RuntimeException | LinkageError error) {
            disabled = true;
            RemixClient.LOG.warn("RTX weather shader unavailable. Keeping host precipitation.", error);
            return false;
        }
    }

    private static String instancedVertex() {
        int corner = VertexFormatElement.Usage.PRIMARY_UV.getAttributeLocation();
        return VERTEX_HEADER + "layout(location = " + corner + ") in vec2 Corner;\n"
                + String.join("\n", InstancedGlslHelpers.attributeDecls("a", Instancing.WEATHER)) + """

                    uniform vec4 WeatherParams0, WeatherParams1, WeatherParams2, WeatherParams3;
                    void main() {
                        vec4 vertex, tex0, tex1;
                    """ + InstancedGlslHelpers.weatherPrologue("", "a", "Corner", "vertex", "vertexColor",
                            "tex0", "tex1", "\n") + TRANSFORM;
    }

    private void attribute(int index, int size, int type, boolean normalized, int offset) {
        glEnableVertexArrayAttrib(vao, index);
        glVertexArrayAttribFormat(vao, index, size, type, normalized, offset);
        glVertexArrayAttribBinding(vao, index, 0);
    }

    private static int boundTexture(int unit) {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0 + unit);
        int texture = glGetInteger(GL_TEXTURE_BINDING_2D);
        glActiveTexture(active);
        return texture;
    }

    void draw(CompositeDepthFrame.Target current, int color, int depth, int hostDepth, int hostColor) {
        draw(current, color, depth, hostDepth, hostColor, false, false);
    }

    void draw(CompositeDepthFrame.Target current, int color, int depth, int hostDepth, int hostColor,
            boolean checkRemixAlpha, boolean hostColorIsComposite) {
        if (batches.isEmpty() || target == null || !target.equals(current)) {
            lastDrawCalls = 0;
            lastDrawNeededSceneColor = false;
            return;
        }
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int previousBuffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        int depthFunc = glGetInteger(GL_DEPTH_FUNC);
        boolean depthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
        boolean depthTest = glIsEnabled(GL_DEPTH_TEST), blend = glIsEnabled(GL_BLEND), cull = glIsEnabled(GL_CULL_FACE);
        boolean compatibility = (glGetInteger(GL_CONTEXT_PROFILE_MASK) & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0;
        boolean alphaTest = compatibility && glIsEnabled(GL_ALPHA_TEST);
        int srcRgb = glGetInteger(GL_BLEND_SRC_RGB), dstRgb = glGetInteger(GL_BLEND_DST_RGB);
        int srcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA), dstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);
        int eqRgb = glGetInteger(GL_BLEND_EQUATION_RGB), eqAlpha = glGetInteger(GL_BLEND_EQUATION_ALPHA);
        int[] textures = {0, color, depth, 0, hostDepth, hostColor};
        int[] previousTextures = new int[textures.length], previousSamplers = new int[textures.length];
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        int saved = 0;
        int precipitation = 0;
        int currentLightmap = 0;
        int draws = 0;
        lastDrawNeededSceneColor = needsSceneColor(current);
        try {
            // glBindTextureUnit(unit, 0) clears every target on that unit. Only touch
            // 2D bindings, including when a snow-only frame needs no host color.
            for (int i = 0; i < textures.length; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                previousTextures[i] = glGetInteger(GL_TEXTURE_BINDING_2D);
                previousSamplers[i] = glGetIntegeri(GL_SAMPLER_BINDING, i);
                saved++;
                if (i != 0 && i != 3 && textures[i] != previousTextures[i]) glBindTexture(GL_TEXTURE_2D, textures[i]);
                if (previousSamplers[i] != 0) glBindSampler(i, 0);
            }
            precipitation = previousTextures[0];
            currentLightmap = previousTextures[3];
            glActiveTexture(GL_TEXTURE0);
            glEnable(GL_DEPTH_TEST);
            glDepthFunc(GL_LEQUAL);
            glDepthMask(false);
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO);
            glBlendEquation(GL_FUNC_ADD);
            glDisable(GL_CULL_FACE);
            if (alphaTest) glDisable(GL_ALPHA_TEST);
            for (var batch : batches) {
                var program = batch.data() == null ? instancedProgram : tessellatorProgram;
                int id = program.id;
                glUseProgram(id);
                glProgramUniformMatrix4fv(id, program.model, false, model.get(matrix));
                glProgramUniformMatrix4fv(id, program.projection, false, projection.get(matrix));
                glProgramUniform2f(id, program.framebufferSize, current.width(), current.height());
                glProgramUniform1i(id, program.hasRemix, color != 0 && depth != 0 ? 1 : 0);
                glProgramUniform1i(id, program.checkRemixAlpha, checkRemixAlpha ? 1 : 0);
                glProgramUniform1i(id, program.hasHostDepth, hostDepth != 0 ? 1 : 0);
                glProgramUniform1i(id, program.hasLightmap, batch.lightmap() != 0 ? 1 : 0);
                glProgramUniform1i(id, program.hasHostColor, hostColor != 0 && hostDepth != 0 ? 1 : 0);
                glProgramUniform1i(id, program.hostColorIsComposite,
                        hostColorIsComposite && hostColor != 0 && hostDepth != 0 ? 1 : 0);
                glProgramUniform1i(id, program.snow, batch.snow() ? 1 : 0);
                if (batch.texture() != precipitation) {
                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_2D, batch.texture());
                    precipitation = batch.texture();
                }
                if (batch.lightmap() != currentLightmap) {
                    glActiveTexture(GL_TEXTURE3);
                    glBindTexture(GL_TEXTURE_2D, batch.lightmap());
                    currentLightmap = batch.lightmap();
                }
                if (batch.data() == null) drawInstanced(batch, program, instancedLayout);
                else drawQuads(batch.data());
                draws++;
            }
            if (!loggedDraw && color != 0 && depth != 0) {
                RemixClient.LOG.info("RTX Remix composited precipitation ({} batches).", batches.size());
                loggedDraw = true;
            }
        } finally {
            lastDrawCalls = draws;
            for (int i = 0; i < saved; i++) {
                boolean restoreTex = i == 0 ? precipitation != previousTextures[0]
                        : i == 3 ? currentLightmap != previousTextures[3]
                        : textures[i] != previousTextures[i];
                if (restoreTex) {
                    glActiveTexture(GL_TEXTURE0 + i);
                    glBindTexture(GL_TEXTURE_2D, previousTextures[i]);
                }
                if (previousSamplers[i] != 0) glBindSampler(i, previousSamplers[i]);
            }
            glActiveTexture(active);
            glUseProgram(previousProgram);
            glBindVertexArray(previousVao);
            glBindBuffer(GL_ARRAY_BUFFER, previousBuffer);
            glDepthMask(depthMask);
            glDepthFunc(depthFunc);
            glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            glBlendEquationSeparate(eqRgb, eqAlpha);
            if (!depthTest) glDisable(GL_DEPTH_TEST);
            if (!blend) glDisable(GL_BLEND);
            if (cull) glEnable(GL_CULL_FACE);
            if (alphaTest) glEnable(GL_ALPHA_TEST);
            batches.clear();
        }
    }

    private static void drawInstanced(Batch batch, Program program, InstancedWeatherLayout layout) {
        int id = program.id;
        var params = batch.params();
        if (params != null) {
            glProgramUniform4f(id, program.weather0, params.translateX(), params.translateY(),
                    params.translateZ(), params.invRadius());
            glProgramUniform4f(id, program.weather1, params.cameraFracX(), params.cameraFracZ(),
                    params.partialTicks(), params.age());
            glProgramUniform4f(id, program.weather2, params.param2X(), params.param2Y(),
                    params.rainStrength(), params.param2W());
            if (program.weather3 != -1) {
                glProgramUniform4f(id, program.weather3, params.param3X(), 0f, 0f, 0f);
            }
        } else {
            glProgramUniform4f(id, program.weather0, layout.read(layout.translateX), layout.read(layout.translateY),
                    layout.read(layout.translateZ), layout.read(layout.invRadius));
            glProgramUniform4f(id, program.weather1, layout.read(layout.cameraFracX), layout.read(layout.cameraFracZ),
                    layout.read(layout.partialTicks), layout.read(layout.age));
            glProgramUniform4f(id, program.weather2, layout.read(layout.param2X), layout.read(layout.param2Y),
                    layout.read(layout.rainStrength), layout.read(layout.param2W));
            if (program.weather3 != -1) {
                glProgramUniform4f(id, program.weather3, layout.read(layout.param3X), 0f, 0f, 0f);
            }
        }
        glBindVertexArray(batch.vao());
        glBindBuffer(GL_ARRAY_BUFFER, batch.buffer());
        long offset = (long) batch.first() * layout.stride;
        glVertexAttribPointer(layout.locColumnSpan, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetColumnSpan);
        glVertexAttribPointer(layout.locJitter, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetJitter);
        glVertexAttribPointer(layout.locParams, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetParams);
        if (layout.locColor >= 0 && layout.offsetColor >= 0) {
            glVertexAttribPointer(layout.locColor, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetColor);
        }
        if (layout.locLayer >= 0 && layout.offsetLayer >= 0) {
            glVertexAttribPointer(layout.locLayer, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetLayer);
        }
        glDrawArraysInstanced(GL_TRIANGLE_FAN, 0, WeatherQuadMesh.VERTEX_COUNT, batch.count());
    }

    private void drawQuads(int[] data) {
        int quads = data.length / 32;
        if (quads > quadCapacity) {
            quadCapacity = Math.max(quads, 2 * quadCapacity);
            int[] elements = new int[quadCapacity * 6];
            for (int quad = 0; quad < quadCapacity; quad++) {
                int i = quad * 6, v = quad * 4;
                elements[i] = v;
                elements[i + 1] = v + 1;
                elements[i + 2] = v + 2;
                elements[i + 3] = v;
                elements[i + 4] = v + 2;
                elements[i + 5] = v + 3;
            }
            glNamedBufferData(indices, elements, GL_STATIC_DRAW);
        }
        glNamedBufferData(vertices, data, GL_STREAM_DRAW);
        glBindVertexArray(vao);
        glDrawElements(GL_TRIANGLES, quads * 6, GL_UNSIGNED_INT, 0L);
    }

    void reset() {
        capturing = false;
        target = null;
        batches.clear();
    }

    boolean hasPendingDraws() { return !batches.isEmpty(); }

    // Only rain reaches sceneColor in rain_refraction.fsh. Inspect the actual
    // captured draws, including mixed biomes and instanced weather layers.
    boolean needsSceneColor(CompositeDepthFrame.Target current) {
        if (target == null || !target.equals(current)) return false;
        for (int i = 0; i < batches.size(); i++) {
            if (!batches.get(i).snow()) return true;
        }
        return false;
    }

    int lastInputBatches() { return lastInputBatches; }
    int lastBatchCount() { return lastBatchCount; }
    int lastValidInstances() { return lastValidInstances; }
    int lastDrawCalls() { return lastDrawCalls; }
    int lastEmptyRequests() { return lastEmptyRequests; }
    int lastRejectedRequests() { return lastRejectedRequests; }
    int lastMergedCount() { return lastMergedCount; }
    boolean lastDrawNeededSceneColor() { return lastDrawNeededSceneColor; }
    boolean isMergeInstancedBatches() { return mergeInstancedBatches; }
    void setMergeInstancedBatches(boolean enabled) { mergeInstancedBatches = enabled; }

    boolean prepareForTest(boolean instanced) { return prepare(instanced); }
    WeatherSnapshot currentWeatherSnapshot() { return WeatherSnapshot.capture(instancedLayout); }
    void setMatricesForTest(Matrix4f modelView, Matrix4f proj) {
        model.set(modelView);
        projection.set(proj);
    }

    @Override public void close() {
        reset();
        if (tessellatorProgram != null) {
            glDeleteProgram(tessellatorProgram.id);
            tessellatorProgram = null;
        }
        if (instancedProgram != null) {
            glDeleteProgram(instancedProgram.id);
            instancedProgram = null;
        }
        if (vao != 0) {
            glDeleteVertexArrays(vao);
            vao = 0;
        }
        if (vertices != 0) {
            glDeleteBuffers(vertices);
            vertices = 0;
        }
        if (indices != 0) {
            glDeleteBuffers(indices);
            indices = 0;
        }
        quadCapacity = 0;
        instancedLayout = null;
    }

    record Batch(int texture, boolean snow, int[] data, int vao, int buffer, int first, int count,
            int lightmap, WeatherSnapshot params) {}

    record WeatherSnapshot(float translateX, float translateY, float translateZ, float invRadius,
            float cameraFracX, float cameraFracZ, float partialTicks, float age,
            float param2X, float param2Y, float rainStrength, float param2W, float param3X) {
        static WeatherSnapshot capture(InstancedWeatherLayout layout) {
            return new WeatherSnapshot(
                    layout.read(layout.translateX), layout.read(layout.translateY),
                    layout.read(layout.translateZ), layout.read(layout.invRadius),
                    layout.read(layout.cameraFracX), layout.read(layout.cameraFracZ),
                    layout.read(layout.partialTicks), layout.read(layout.age),
                    layout.read(layout.param2X), layout.read(layout.param2Y),
                    layout.read(layout.rainStrength), layout.read(layout.param2W),
                    layout.read(layout.param3X));
        }

        boolean isFinite() {
            return Float.isFinite(translateX) && Float.isFinite(translateY) && Float.isFinite(translateZ)
                    && Float.isFinite(invRadius) && Float.isFinite(cameraFracX) && Float.isFinite(cameraFracZ)
                    && Float.isFinite(partialTicks) && Float.isFinite(age) && Float.isFinite(param2X)
                    && Float.isFinite(param2Y) && Float.isFinite(rainStrength) && Float.isFinite(param2W)
                    && Float.isFinite(param3X);
        }

        boolean sameValues(WeatherSnapshot other) {
            return other != null && isFinite() && other.isFinite()
                    && Float.floatToRawIntBits(translateX) == Float.floatToRawIntBits(other.translateX)
                    && Float.floatToRawIntBits(translateY) == Float.floatToRawIntBits(other.translateY)
                    && Float.floatToRawIntBits(translateZ) == Float.floatToRawIntBits(other.translateZ)
                    && Float.floatToRawIntBits(invRadius) == Float.floatToRawIntBits(other.invRadius)
                    && Float.floatToRawIntBits(cameraFracX) == Float.floatToRawIntBits(other.cameraFracX)
                    && Float.floatToRawIntBits(cameraFracZ) == Float.floatToRawIntBits(other.cameraFracZ)
                    && Float.floatToRawIntBits(partialTicks) == Float.floatToRawIntBits(other.partialTicks)
                    && Float.floatToRawIntBits(age) == Float.floatToRawIntBits(other.age)
                    && Float.floatToRawIntBits(param2X) == Float.floatToRawIntBits(other.param2X)
                    && Float.floatToRawIntBits(param2Y) == Float.floatToRawIntBits(other.param2Y)
                    && Float.floatToRawIntBits(rainStrength) == Float.floatToRawIntBits(other.rainStrength)
                    && Float.floatToRawIntBits(param2W) == Float.floatToRawIntBits(other.param2W)
                    && Float.floatToRawIntBits(param3X) == Float.floatToRawIntBits(other.param3X);
        }
    }

    interface WeatherBackend {
        boolean prepare(boolean instanced);
        int vao();
        int bindTexture(ResourceLocation texture);
        int boundTexture(int unit);
        int knownTexture(ResourceLocation texture);
        WeatherSnapshot snapshot();
        void restoreUnit0(int activeUnit, int previousTexture0);
        default int activeTexture() { return GL_TEXTURE0; }
    }

    /** Runtime-resolved Angelica WeatherInstancedAttribs & WeatherParams layout (2.2.43 and 2.2.46+). */
    static final class InstancedWeatherLayout {
        final int stride;
        final int locColumnSpan, offsetColumnSpan;
        final int locJitter, offsetJitter;
        final int locParams, offsetParams;
        final int locColor, offsetColor;
        final int locLayer, offsetLayer;
        final Field translateX, translateY, translateZ, invRadius;
        final Field cameraFracX, cameraFracZ, partialTicks, age;
        final Field param2X, param2Y, rainStrength, param2W, param3X;

        private InstancedWeatherLayout(int stride, int locColumnSpan, int offsetColumnSpan, int locJitter,
                int offsetJitter, int locParams, int offsetParams, int locColor, int offsetColor, int locLayer,
                int offsetLayer, Field translateX, Field translateY, Field translateZ, Field invRadius,
                Field cameraFracX, Field cameraFracZ, Field partialTicks, Field age, Field param2X, Field param2Y,
                Field rainStrength, Field param2W, Field param3X) {
            this.stride = stride;
            this.locColumnSpan = locColumnSpan;
            this.offsetColumnSpan = offsetColumnSpan;
            this.locJitter = locJitter;
            this.offsetJitter = offsetJitter;
            this.locParams = locParams;
            this.offsetParams = offsetParams;
            this.locColor = locColor;
            this.offsetColor = offsetColor;
            this.locLayer = locLayer;
            this.offsetLayer = offsetLayer;
            this.translateX = translateX;
            this.translateY = translateY;
            this.translateZ = translateZ;
            this.invRadius = invRadius;
            this.cameraFracX = cameraFracX;
            this.cameraFracZ = cameraFracZ;
            this.partialTicks = partialTicks;
            this.age = age;
            this.param2X = param2X;
            this.param2Y = param2Y;
            this.rainStrength = rainStrength;
            this.param2W = param2W;
            this.param3X = param3X;
        }

        static InstancedWeatherLayout resolve(Class<?> attribs, Class<?> params) {
            try {
                int stride = attribs.getField("STRIDE").getInt(null);
                int locColumnSpan = attribs.getField("LOC_COLUMN_SPAN").getInt(null);
                int offsetColumnSpan = attribs.getField("OFFSET_COLUMN_SPAN").getInt(null);
                int locJitter = attribs.getField("LOC_JITTER").getInt(null);
                int offsetJitter = attribs.getField("OFFSET_JITTER").getInt(null);
                int locParams = attribs.getField("LOC_PARAMS").getInt(null);
                int offsetParams = attribs.getField("OFFSET_PARAMS").getInt(null);
                int locColor = optionalInt(attribs, "LOC_COLOR");
                int offsetColor = optionalInt(attribs, "OFFSET_COLOR");
                int locLayer = optionalInt(attribs, "LOC_LAYER");
                int offsetLayer = optionalInt(attribs, "OFFSET_LAYER");
                Field vanillaTick = optionalField(params, "vanillaTick");
                Field param2X = vanillaTick != null ? vanillaTick : params.getField("rainScroll");
                Field param2Y = vanillaTick != null ? params.getField("providerTick") : params.getField("snowScroll");
                Field param2W = optionalField(params, "providerAge");
                Field param3X = optionalField(params, "providerInvRadius");
                return new InstancedWeatherLayout(stride, locColumnSpan, offsetColumnSpan, locJitter, offsetJitter,
                        locParams, offsetParams, locColor, offsetColor, locLayer, offsetLayer,
                        params.getField("translateX"), params.getField("translateY"), params.getField("translateZ"),
                        params.getField("invRadius"), params.getField("cameraFracX"), params.getField("cameraFracZ"),
                        params.getField("partialTicks"), params.getField("age"),
                        param2X, param2Y, params.getField("rainStrength"), param2W, param3X);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Unsupported Angelica weather instancing layout", error);
            }
        }

        float read(Field field) {
            if (field == null) return 0f;
            try {
                return field.getFloat(null);
            } catch (IllegalAccessException error) {
                throw new IllegalStateException("Unable to read Angelica WeatherParams." + field.getName(), error);
            }
        }

        private static int optionalInt(Class<?> owner, String name) throws IllegalAccessException {
            try {
                return owner.getField(name).getInt(null);
            } catch (NoSuchFieldException ignored) {
                return -1;
            }
        }

        private static Field optionalField(Class<?> owner, String name) {
            try {
                return owner.getField(name);
            } catch (NoSuchFieldException ignored) {
                return null;
            }
        }
    }

    @Lwjgl3Aware
    private static final class Program {
        final int id, model, projection, framebufferSize, hasRemix, hasHostDepth, hasLightmap, snow;
        final int weather0, weather1, weather2, weather3, hasHostColor, hostColorIsComposite, checkRemixAlpha;

        Program(String vertex, String fragment) {
            id = GlProgram.graphics(vertex, fragment);
            model = uniform("ModelViewMat");
            projection = uniform("ProjMat");
            framebufferSize = uniform("FramebufferSize");
            hasRemix = uniform("HasRemixImage");
            checkRemixAlpha = uniform("CheckRemixAlpha");
            hasHostDepth = uniform("HasHostDepth");
            hasLightmap = uniform("HasLightmap");
            hasHostColor = uniform("HasHostColor");
            hostColorIsComposite = uniform("HostColorIsComposite");
            snow = uniform("Snow");
            weather0 = uniform("WeatherParams0");
            weather1 = uniform("WeatherParams1");
            weather2 = uniform("WeatherParams2");
            weather3 = uniform("WeatherParams3");
            glProgramUniform1i(id, uniform("Sampler0"), 0);
            glProgramUniform1i(id, uniform("Sampler1"), 1);
            glProgramUniform1i(id, uniform("RemixDepth"), 2);
            glProgramUniform1i(id, uniform("Lightmap"), 3);
            glProgramUniform1i(id, uniform("HostDepth"), 4);
            glProgramUniform1i(id, uniform("HostColor"), 5);
        }

        private int uniform(String name) { return glGetUniformLocation(id, name); }
    }
}
