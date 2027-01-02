package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizon.gtnhlib.client.renderer.vertex.VertexFormatElement;
import com.gtnewhorizons.angelica.glsm.ffp.WeatherInstancedAttribs;
import com.gtnewhorizons.angelica.glsm.ffp.WeatherParams;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import net.minecraft.util.ResourceLocation;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * Offscreen OpenGL probe for Task E (RemixWeather validation, empty work,
 * snow depth occlusion, rain refraction, GL state restoration, and optional
 * adjacent instanced range coalescing).
 */
public final class P0WeatherBatchesProbe {
    private static final int WIDTH = 128;
    private static final int HEIGHT = 128;
    private static final ResourceLocation RAIN = new ResourceLocation("textures/environment/rain.png");
    private static final ResourceLocation SNOW = new ResourceLocation("textures/environment/snow.png");
    private static final ResourceLocation STONE = new ResourceLocation("textures/blocks/stone.png");

    public static void main(String[] args) throws Exception {
        if (!glfwInit()) throw new IllegalStateException("glfwInit failed");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_COMPAT_PROFILE);
        long window = glfwCreateWindow(WIDTH, HEIGHT, "P0WeatherBatchesProbe", NULL, NULL);
        if (window == NULL) throw new IllegalStateException("glfwCreateWindow failed");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();

        int fbo = glCreateFramebuffers();
        int outColor = makeColorTexture(WIDTH, HEIGHT, GL_RGBA8);
        int outDepth = makeDepthTexture(WIDTH, HEIGHT);
        int remixColor = makeColorTexture(WIDTH, HEIGHT, GL_RGBA8);
        int remixDepth = makeColorTexture(WIDTH, HEIGHT, GL_R32F);
        int hostDepth = makeColorTexture(WIDTH, HEIGHT, GL_R32F);
        int hostColor = makeColorTexture(WIDTH, HEIGHT, GL_RGBA8);
        int rainTex = makeSolidTexture(180, 210, 255, 220);
        int snowTex = makeSolidTexture(255, 255, 255, 255);
        int lightBright = makeSolidTexture(255, 255, 255, 255);
        int lightDim = makeSolidTexture(96, 96, 96, 255);
        int samplerA = glCreateSamplers();
        int samplerB = glCreateSamplers();
        int dummyTex = makeSolidTexture(12, 34, 56, 255);
        int dummyVao = glCreateVertexArrays();
        int dummyVbo = glCreateBuffers();
        int weatherVbo = makeWeatherInstanceBuffer();
        int primQuery = glCreateQueries(GL_PRIMITIVES_GENERATED);

        var target = new CompositeDepthFrame.Target(fbo, WIDTH, HEIGHT, GL_TEXTURE_2D, outDepth);
        var otherTarget = new CompositeDepthFrame.Target(fbo + 1, WIDTH, HEIGHT, GL_TEXTURE_2D, outDepth);
        var camera = new WorldCamera();

        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, outColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, outDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, HEIGHT);
        require(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE, "incomplete FBO");

        // Identity-aligned perspective looking down -Z so columns at x=0, z=-2..-4 fill center pixels.
        var proj = new Matrix4f().perspective((float) Math.toRadians(90.0), 1f, 0.05f, 100f);
        float[] projArr = proj.get(new float[16]);
        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
        org.lwjgl.opengl.GL11.glLoadMatrixf(projArr);
        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
        org.lwjgl.opengl.GL11.glLoadIdentity();

        WeatherParams.set(0f, 0f, 0f, 0.05f, 0.5f, 0.5f, 0f, 1f, 1, 1f, 1, 1f, 0.05f);

        int framesNeedingColor = 0;
        int actualCopyCount = 0; // Mirrors RemixSession: only called when weather.needsSceneColor(target).

        // Probe backend delegates shader/program/state directly to real OpenGL and Angelica's
        // weather layout/params, creating the equivalent 4-corner WeatherQuadMesh VAO without
        // triggering GLStateManager.<clinit> (fastutil is absent from the minimal probe classpath).
        int[] quadHandles = createWeatherQuadVao();
        var holder = new RemixWeather[1];
        var backend = new ProbeBackend(rainTex, snowTex, quadHandles[0], holder);

        try (var weather = new RemixWeather(backend)) {
            holder[0] = weather;
            weather.setMatricesForTest(new Matrix4f(), proj);
            System.out.println("mergeFlagDefault=" + Boolean.getBoolean("rtxremix.gtnh.mergeWeatherBatches"));
            checkNoGlError("after-setup");

            // 1. No weather
            weather.reset();
            require(!weather.hasPendingDraws(), "no-weather pending");
            require(!weather.needsSceneColor(target), "no-weather needsSceneColor");
            report("no-weather", 0, 0, 0, 0, false, 0);

            // 2. Empty rain & invalid requests (single + batch)
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            setLightmap(lightBright);
            weather.capture(target, camera, () -> {
                require(!weather.captureInstanced(RAIN, weatherVbo, 0, 0), "single count=0 rejected");
                require(!weather.captureInstanced(RAIN, weatherVbo, 0, -2), "single count=-2 rejected");
                require(!weather.captureInstanced(null, weatherVbo, 0, 1), "single null tex rejected");
                require(!weather.captureInstanced(STONE, weatherVbo, 0, 1), "single stone tex rejected");
                require(!weather.captureInstanced(RAIN, weatherVbo, -1, 1), "single neg first rejected");
                require(!weather.captureInstanced(RAIN, 0, 0, 1), "single zero buffer rejected");
                require(!weather.captureInstanced(RAIN, -1, 0, 1), "single neg buffer rejected");

                require(weather.captureInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, 2, 3, weatherVbo) == -1,
                        "batch length mismatch rejected");
                require(weather.captureInstancedBatch(new ResourceLocation[]{RAIN, SNOW, RAIN}, new int[]{0, 2, 1}, 3, 3, weatherVbo) == -1,
                        "batch out-of-order rejected");
                require(weather.captureInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{5}, 1, 3, weatherVbo) == -1,
                        "batch oob first rejected");
                require(weather.captureInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{-1}, 1, 3, weatherVbo) == -1,
                        "batch neg first rejected");
                require(weather.captureInstancedBatch(new ResourceLocation[]{RAIN, STONE}, new int[]{0, 1}, 2, 3, weatherVbo) == -1,
                        "batch invalid tex rejected");
                require(weather.captureInstancedBatch(new ResourceLocation[]{RAIN, SNOW}, new int[]{4, 4}, 2, 4, weatherVbo) == 0,
                        "batch legal empty returns 0");
            });
            require(!weather.hasPendingDraws(), "empty-rain hasPendingDraws");
            require(!weather.needsSceneColor(target), "empty-rain needsSceneColor");
            weather.draw(target, remixColor, remixDepth, hostDepth, hostColor, false, false);
            require(weather.lastDrawCalls() == 0, "empty-rain 0 GL draws");
            require(weather.lastEmptyRequests() == 1, "empty-rain empty counter");
            require(weather.lastRejectedRequests() == 12, "empty-rain rejected counter");
            report("empty-rain-and-invalid", weather.lastInputBatches(), weather.lastValidInstances(),
                    weather.lastDrawCalls(), 0, false, 0);
            weather.reset();

            // 3. Pure snow: zero scene color copy, depth occlusion by RTX and host depth
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            setLightmap(lightBright);
            weather.capture(target, camera, () ->
                    require(weather.captureInstancedBatch(new ResourceLocation[]{SNOW}, new int[]{0}, 1, 1, weatherVbo) == 1,
                            "pure-snow return"));
            boolean snowNeedsColor = weather.needsSceneColor(target);
            require(weather.hasPendingDraws(), "pure-snow pending");
            require(!snowNeedsColor, "pure-snow must NOT need scene color");
            int snowPrims = drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, 0, false, false);
            int[] snowCenter = readRgba(WIDTH / 2, HEIGHT / 2);
            require(snowCenter[0] > 200 && snowCenter[1] > 200 && snowCenter[2] > 200,
                    "pure-snow visible on sky, got=" + java.util.Arrays.toString(snowCenter));
            report("pure-snow-sky", weather.lastInputBatches(), weather.lastValidInstances(),
                    weather.lastDrawCalls(), snowPrims, snowNeedsColor, 0);
            checkNoGlError("after-pure-snow");
            weather.reset();

            // 3b. Pure snow occluded by RTX foreground depth (0.2)
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            glClearTexImage(remixDepth, 0, GL_RED, GL_FLOAT, new float[]{0.2f});
            setLightmap(lightBright);
            weather.capture(target, camera, () ->
                    require(weather.captureInstancedBatch(new ResourceLocation[]{SNOW}, new int[]{0}, 1, 1, weatherVbo) == 1,
                            "pure-snow-occl return"));
            require(!weather.needsSceneColor(target), "pure-snow-occl no scene color");
            drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, 0, false, false);
            require(readRgba(WIDTH / 2, HEIGHT / 2)[0] == 0, "RTX foreground occludes snow");
            weather.reset();

            // 4. Held item / glass in front (HostDepth = 0.2) vs behind (HostDepth = 1.0)
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            glClearTexImage(hostDepth, 0, GL_RED, GL_FLOAT, new float[]{0.2f});
            setLightmap(lightBright);
            weather.capture(target, camera, () ->
                    require(weather.captureInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, 1, 1, weatherVbo) == 1,
                            "held-item rain return"));
            boolean heldNeedsColor = weather.needsSceneColor(target);
            require(heldNeedsColor, "held-item rain still needs scene color");
            framesNeedingColor++; actualCopyCount++;
            drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, hostColor, false, true);
            require(readRgba(WIDTH / 2, HEIGHT / 2)[0] == 0, "held item / front glass occludes rain");
            weather.reset();

            // 4b. Glass / DH surface behind rain (HostDepth = 0.9999, RemixDepth = 0.9999)
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            glClearTexImage(hostDepth, 0, GL_RED, GL_FLOAT, new float[]{0.9999f});
            glClearTexImage(remixDepth, 0, GL_RED, GL_FLOAT, new float[]{0.9999f});
            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[]{0.1f, 0.2f, 0.6f, 1f});
            setLightmap(lightBright);
            weather.capture(target, camera, () ->
                    require(weather.captureInstancedBatch(new ResourceLocation[]{RAIN}, new int[]{0}, 1, 1, weatherVbo) == 1,
                            "behind-glass rain return"));
            require(weather.needsSceneColor(target), "behind-glass rain needs scene color");
            framesNeedingColor++; actualCopyCount++;
            drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, hostColor, false, true);
            int[] behindGlass = readRgba(WIDTH / 2, HEIGHT / 2);
            require(behindGlass[2] > behindGlass[0],
                    "rain refracts visible composite color behind it, got=" + java.util.Arrays.toString(behindGlass));
            weather.reset();

            // 5. Interleaved rain + snow + rain (must NOT merge across snow, preserves blend order)
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[]{0.08f, 0.12f, 0.22f, 1f});
            setLightmap(lightBright);
            weather.capture(target, camera, () -> {
                int r = weather.captureInstancedBatch(
                        new ResourceLocation[]{RAIN, SNOW, RAIN}, new int[]{0, 1, 2}, 3, 3, weatherVbo);
                require(r == 3, "interleaved return");
            });
            require(weather.needsSceneColor(target), "interleaved needs scene color");
            framesNeedingColor++; actualCopyCount++;
            int interleavedPrims = drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, hostColor, false, true);
            require(weather.lastDrawCalls() == 3, "interleaved MUST stay 3 GL draws");
            int[] interleavedPx = readRgba(WIDTH / 2, HEIGHT / 2);
            require(interleavedPx[2] > 0, "interleaved rain/snow rendered");
            report("interleaved-rain-snow-rain", weather.lastInputBatches(), weather.lastValidInstances(),
                    weather.lastDrawCalls(), interleavedPrims, true, 1);
            weather.reset();

            // 6. Adjacent equivalent contiguous ranges: RAIN[0,1), RAIN[1,2), SNOW[2,3)
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[]{0.08f, 0.12f, 0.22f, 1f});
            setLightmap(lightBright);
            boolean savedMerge = weather.isMergeInstancedBatches();
            weather.setMergeInstancedBatches(false);
            weather.capture(target, camera, () ->
                    require(weather.captureInstancedBatch(
                            new ResourceLocation[]{RAIN, RAIN, SNOW}, new int[]{0, 1, 2}, 3, 3, weatherVbo) == 3,
                            "adjacent-off return"));
            int adjOffPrims = drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, hostColor, false, true);
            int adjOffDraws = weather.lastDrawCalls();
            byte[] adjOffFrame = readFrame();
            require(adjOffDraws == 3, "merge OFF must issue 3 GL draws");
            report("adjacent-rain-rain-snow-off", weather.lastInputBatches(), weather.lastValidInstances(),
                    adjOffDraws, adjOffPrims, true, 1);
            weather.reset();

            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[]{0.08f, 0.12f, 0.22f, 1f});
            setLightmap(lightBright);
            weather.setMergeInstancedBatches(true);
            weather.capture(target, camera, () ->
                    require(weather.captureInstancedBatch(
                            new ResourceLocation[]{RAIN, RAIN, SNOW}, new int[]{0, 1, 2}, 3, 3, weatherVbo) == 3,
                            "adjacent-on return must preserve caller count 3"));
            int adjOnPrims = drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, hostColor, false, true);
            int adjOnDraws = weather.lastDrawCalls();
            byte[] adjOnFrame = readFrame();
            require(adjOnDraws == 2, "merge ON must coalesce adjacent rain into 2 GL draws");
            require(adjOnPrims == adjOffPrims, "merge ON must preserve exact HW primitive count");
            require(pixelDiffCount(adjOffFrame, adjOnFrame) == 0, "merge ON must be pixel-identical to merge OFF");
            report("adjacent-rain-rain-snow-on", weather.lastInputBatches(), weather.lastValidInstances(),
                    adjOnDraws, adjOnPrims, true, 1);
            weather.reset();

            // 7. Overlapping transparent overlays must NEVER merge
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            setLightmap(lightBright);
            weather.capture(target, camera, () -> {
                require(weather.captureInstanced(RAIN, weatherVbo, 0, 2), "overlap 1");
                require(weather.captureInstanced(RAIN, weatherVbo, 1, 2), "overlap 2");
            });
            int overlapPrims = drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, hostColor, false, true);
            require(weather.lastDrawCalls() == 2, "overlapping calls must NOT merge");
            report("overlap-kept-separate", weather.lastInputBatches(), weather.lastValidInstances(),
                    weather.lastDrawCalls(), overlapPrims, true, 1);
            weather.reset();

            // 8. Different lightmap / different WeatherParams must NEVER merge & draw with per-batch lightmap
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            weather.capture(target, camera, () -> {
                setLightmap(lightDim);
                require(weather.captureInstanced(SNOW, weatherVbo, 0, 1), "dim snow");
                setLightmap(lightBright);
                require(weather.captureInstanced(SNOW, weatherVbo, 1, 1), "bright snow");
            });
            require(!weather.needsSceneColor(target), "dual-lightmap snow no scene color");
            drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, 0, false, false);
            require(weather.lastDrawCalls() == 2, "different lightmaps must NOT merge");
            weather.reset();

            // 8b. Verify per-batch lightmap is actually applied per draw (dim vs bright)
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            weather.capture(target, camera, () -> {
                setLightmap(lightDim);
                require(weather.captureInstanced(SNOW, weatherVbo, 0, 1), "dim snow only");
            });
            drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, 0, false, false);
            int[] dimSnow = readRgba(WIDTH / 2, HEIGHT / 2);
            require(dimSnow[0] > 50 && dimSnow[0] < 130,
                    "dim lightmap snow brightness applied, got=" + java.util.Arrays.toString(dimSnow));
            weather.reset();

            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            setLightmap(lightBright);
            weather.capture(target, camera, () -> {
                WeatherParams.set(0f, 0f, 0f, 0.05f, 0.5f, 0.5f, 0f, 1f, 1, 1f, 1, 1f, 0.05f);
                require(weather.captureInstanced(SNOW, weatherVbo, 0, 1), "param A");
                WeatherParams.set(0f, 0f, 0f, 0.05f, 0.5f, 0.5f, 0.25f, 2f, 2, 0.5f, 2, 2f, 0.05f);
                require(weather.captureInstanced(SNOW, weatherVbo, 1, 1), "param B");
            });
            drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, 0, false, false);
            require(weather.lastDrawCalls() == 2, "different WeatherParams must NOT merge");
            WeatherParams.set(0f, 0f, 0f, 0.05f, 0.5f, 0.5f, 0f, 1f, 1, 1f, 1, 1f, 0.05f);
            weather.setMergeInstancedBatches(savedMerge);
            weather.reset();

            // 9. Post-failure rollback (mid-batch invalid texture) & next-frame recovery
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            setLightmap(lightBright);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, dummyTex);
            backend.failBindSnow = true;
            weather.capture(target, camera, () -> {
                int r = weather.captureInstancedBatch(new ResourceLocation[]{RAIN, SNOW}, new int[]{0, 1}, 2, 2, weatherVbo);
                require(r == -1, "mid-batch zero textureId fails");
            });
            backend.failBindSnow = false;
            require(!weather.hasPendingDraws(), "failed batch leaves no pending draws");
            require(!weather.needsSceneColor(target), "failed batch needs no scene color");
            require(glGetInteger(GL_TEXTURE_BINDING_2D) == dummyTex, "failed batch restored unit 0");
            weather.reset();

            // Next-frame recovery
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            setLightmap(lightBright);
            weather.capture(target, camera, () ->
                    require(weather.captureInstancedBatch(new ResourceLocation[]{SNOW}, new int[]{0}, 1, 1, weatherVbo) == 1,
                            "recovery capture"));
            drawMeasured(weather, primQuery, target, remixColor, remixDepth, hostDepth, 0, false, false);
            require(weather.lastDrawCalls() == 1 && readRgba(WIDTH / 2, HEIGHT / 2)[0] > 200, "next-frame recovery works");
            weather.reset();

            // 10. Repeated same-target callback & target mismatch
            int[] calls = {0};
            weather.capture(target, camera, () -> {
                calls[0]++;
                weather.captureInstanced(SNOW, weatherVbo, 0, 1);
            });
            weather.capture(target, camera, () -> {
                calls[0]++;
                weather.captureInstanced(RAIN, weatherVbo, 1, 1);
            });
            require(calls[0] == 1, "duplicate same-target capture skipped");
            weather.capture(otherTarget, camera, () -> {
                calls[0]++;
                require(!weather.captureInstanced(RAIN, weatherVbo, 0, 1), "other target escaped host fallback");
            });
            require(calls[0] == 2, "the host must draw for a different target");
            require(!weather.needsSceneColor(otherTarget), "mismatched target needsSceneColor false");
            weather.draw(otherTarget, remixColor, remixDepth, hostDepth, hostColor, false, false);
            require(weather.lastDrawCalls() == 0, "mismatched target draw skipped");
            weather.reset();

            // 11. Strict GL state restoration check (units 0..5, samplers, depth, blend, VAO, buffer, program)
            checkNoGlError("before-case-11");
            clearInputs(remixColor, remixDepth, hostDepth, hostColor);
            weather.capture(target, camera, () -> {
                setLightmap(lightDim);
                require(weather.captureInstanced(RAIN, weatherVbo, 0, 1), "state-restore rain");
                setLightmap(lightBright);
                require(weather.captureInstanced(SNOW, weatherVbo, 1, 1), "state-restore snow");
            });
            for (int u = 0; u < 6; u++) {
                glActiveTexture(GL_TEXTURE0 + u);
                glBindTexture(GL_TEXTURE_2D, dummyTex);
                glBindSampler(u, (u & 1) == 0 ? samplerA : samplerB);
            }
            glActiveTexture(GL_TEXTURE4);
            glBindVertexArray(dummyVao);
            glBindBuffer(GL_ARRAY_BUFFER, dummyVbo);
            glDepthFunc(GL_GREATER);
            glDepthMask(true);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_BLEND);
            glEnable(GL_CULL_FACE);
            glBlendFuncSeparate(GL_ONE, GL_ONE, GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            glBlendEquationSeparate(GL_MAX, GL_MIN);
            checkNoGlError("before-state-restore-draw");

            weather.draw(target, remixColor, remixDepth, hostDepth, hostColor, false, true);

            checkNoGlError("after-state-restore-draw");

            require(glGetInteger(GL_ACTIVE_TEXTURE) == GL_TEXTURE4, "active texture restored");
            for (int u = 0; u < 6; u++) {
                glActiveTexture(GL_TEXTURE0 + u);
                require(glGetInteger(GL_TEXTURE_BINDING_2D) == dummyTex, "unit " + u + " texture restored");
                require(glGetIntegeri(GL_SAMPLER_BINDING, u) == ((u & 1) == 0 ? samplerA : samplerB),
                        "unit " + u + " sampler restored");
            }
            require(glGetInteger(GL_VERTEX_ARRAY_BINDING) == dummyVao, "VAO restored");
            require(glGetInteger(GL_ARRAY_BUFFER_BINDING) == dummyVbo, "ARRAY_BUFFER restored");
            require(glGetInteger(GL_DEPTH_FUNC) == GL_GREATER, "depth func restored");
            require(glGetBoolean(GL_DEPTH_WRITEMASK), "depth mask restored");
            require(!glIsEnabled(GL_DEPTH_TEST), "depth test restored");
            require(!glIsEnabled(GL_BLEND), "blend enable restored");
            require(glIsEnabled(GL_CULL_FACE), "cull enable restored");
            require(glGetInteger(GL_BLEND_SRC_RGB) == GL_ONE && glGetInteger(GL_BLEND_DST_RGB) == GL_ONE, "blend rgb restored");
            require(glGetInteger(GL_BLEND_SRC_ALPHA) == GL_SRC_ALPHA && glGetInteger(GL_BLEND_DST_ALPHA) == GL_ONE_MINUS_SRC_ALPHA,
                    "blend alpha restored");
            require(glGetInteger(GL_BLEND_EQUATION_RGB) == GL_MAX && glGetInteger(GL_BLEND_EQUATION_ALPHA) == GL_MIN,
                    "blend equation restored");
            require(glGetError() == GL_NO_ERROR, "final OpenGL error");

            // Idempotent close check
            weather.close();

            System.out.println("SUMMARY framesNeedingSceneColor=" + framesNeedingColor
                    + " simulatedWeatherColorCopies=" + actualCopyCount
                    + " note=real-composite-copy-lives-in-TerrainComposite.weatherHostColor");
            System.out.println("PASS P0WeatherBatchesProbe");
        } finally {
            glDeleteBuffers(quadHandles[1]);
            glDeleteVertexArrays(quadHandles[0]);
            glDeleteQueries(primQuery);
            glDeleteBuffers(weatherVbo);
            glDeleteBuffers(dummyVbo);
            glDeleteVertexArrays(dummyVao);
            glDeleteSamplers(samplerA);
            glDeleteSamplers(samplerB);
            glDeleteTextures(new int[]{outColor, outDepth, remixColor, remixDepth, hostDepth, hostColor,
                    rainTex, snowTex, lightBright, lightDim, dummyTex});
            glDeleteFramebuffers(fbo);
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static int[] createWeatherQuadVao() {
        float[] corners = {0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f};
        ByteBuffer data = ByteBuffer.allocateDirect(corners.length * Float.BYTES).order(ByteOrder.nativeOrder());
        for (float c : corners) data.putFloat(c);
        data.flip();
        int vao = glCreateVertexArrays();
        int vbo = glCreateBuffers();
        glNamedBufferData(vbo, data, GL_STATIC_DRAW);
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        int cornerLoc = VertexFormatElement.Usage.PRIMARY_UV.getAttributeLocation();
        glEnableVertexAttribArray(cornerLoc);
        glVertexAttribPointer(cornerLoc, 2, GL_FLOAT, false, 2 * Float.BYTES, 0L);
        for (int loc : new int[]{WeatherInstancedAttribs.LOC_COLUMN_SPAN, WeatherInstancedAttribs.LOC_JITTER,
                WeatherInstancedAttribs.LOC_PARAMS, WeatherInstancedAttribs.LOC_COLOR,
                WeatherInstancedAttribs.LOC_LAYER}) {
            glEnableVertexAttribArray(loc);
            glVertexAttribDivisor(loc, 1);
        }
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        return new int[]{vao, vbo};
    }

    private static final class ProbeBackend implements RemixWeather.WeatherBackend {
        final int rainTex, snowTex, weatherVao;
        final RemixWeather[] holder;
        boolean failBindSnow;

        ProbeBackend(int rainTex, int snowTex, int weatherVao, RemixWeather[] holder) {
            this.rainTex = rainTex;
            this.snowTex = snowTex;
            this.weatherVao = weatherVao;
            this.holder = holder;
        }

        @Override public boolean prepare(boolean instanced) { return holder[0].prepareForTest(instanced); }
        @Override public int vao() { return weatherVao; }
        @Override public int bindTexture(ResourceLocation texture) {
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            glActiveTexture(GL_TEXTURE0);
            int id = RAIN.equals(texture) ? rainTex : (SNOW.equals(texture) && !failBindSnow) ? snowTex : 0;
            glBindTexture(GL_TEXTURE_2D, id);
            glActiveTexture(active);
            return id;
        }
        @Override public int boundTexture(int unit) {
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            glActiveTexture(GL_TEXTURE0 + unit);
            int tex = glGetInteger(GL_TEXTURE_BINDING_2D);
            glActiveTexture(active);
            return tex;
        }
        @Override public int knownTexture(ResourceLocation texture) {
            return RAIN.equals(texture) ? rainTex : SNOW.equals(texture) ? snowTex : 0;
        }
        @Override public RemixWeather.WeatherSnapshot snapshot() {
            return holder[0].currentWeatherSnapshot();
        }
        @Override public int activeTexture() { return glGetInteger(GL_ACTIVE_TEXTURE); }
        @Override public void restoreUnit0(int activeUnit, int previousTexture0) {
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, previousTexture0);
            glActiveTexture(activeUnit);
        }
    }

    private static int drawMeasured(RemixWeather weather, int query, CompositeDepthFrame.Target target,
            int remixColor, int remixDepth, int hostDepth, int hostColor,
            boolean checkAlpha, boolean composite) {
        glBeginQuery(GL_PRIMITIVES_GENERATED, query);
        weather.draw(target, remixColor, remixDepth, hostDepth, hostColor, checkAlpha, composite);
        glEndQuery(GL_PRIMITIVES_GENERATED);
        int result = glGetQueryObjecti(query, GL_QUERY_RESULT);
        require(glGetError() == GL_NO_ERROR, "GL error in drawMeasured");
        return result;
    }

    private static void report(String label, int inputBatches, int validInstances, int drawCalls,
            int hwPrims, boolean needsSceneColor, int simulatedCopies) {
        System.out.println("CASE " + label
                + " inputBatches=" + inputBatches
                + " validInstances=" + validInstances
                + " glDrawCalls=" + drawCalls
                + " hwPrimitives=" + hwPrims
                + " needsSceneColor=" + needsSceneColor
                + " simulatedCopies=" + simulatedCopies);
    }

    private static void setLightmap(int tex) {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, tex);
        glActiveTexture(active);
    }

    private static void clearInputs(int remixColor, int remixDepth, int hostDepth, int hostColor) {
        glClearTexImage(remixColor, 0, GL_RGBA, GL_FLOAT, new float[]{0.5f, 0.5f, 0.5f, 1f});
        glClearTexImage(remixDepth, 0, GL_RED, GL_FLOAT, new float[]{1f});
        glClearTexImage(hostDepth, 0, GL_RED, GL_FLOAT, new float[]{1f});
        glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[]{0.1f, 0.1f, 0.1f, 1f});
        glClearColor(0f, 0f, 0f, 1f);
        glClearDepth(1.0);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    }

    private static int[] readRgba(int x, int y) {
        try (var stack = MemoryStack.stackPush()) {
            ByteBuffer px = stack.malloc(4);
            glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, px);
            return new int[]{Byte.toUnsignedInt(px.get(0)), Byte.toUnsignedInt(px.get(1)),
                    Byte.toUnsignedInt(px.get(2)), Byte.toUnsignedInt(px.get(3))};
        }
    }

    private static byte[] readFrame() {
        ByteBuffer px = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4);
        glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, px);
        byte[] out = new byte[WIDTH * HEIGHT * 4];
        px.get(out);
        return out;
    }

    private static int pixelDiffCount(byte[] a, byte[] b) {
        int diff = 0;
        for (int i = 0; i < a.length; i += 4) {
            if (a[i] != b[i] || a[i + 1] != b[i + 1] || a[i + 2] != b[i + 2] || a[i + 3] != b[i + 3]) diff++;
        }
        return diff;
    }

    private static int makeColorTexture(int w, int h, int format) {
        int tex = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(tex, 1, format, w, h);
        glTextureParameteri(tex, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(tex, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(tex, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(tex, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return tex;
    }

    private static int makeDepthTexture(int w, int h) {
        int tex = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(tex, 1, GL_DEPTH_COMPONENT32F, w, h);
        return tex;
    }

    private static int makeSolidTexture(int r, int g, int b, int a) {
        int tex = makeColorTexture(1, 1, GL_RGBA8);
        ByteBuffer px = ByteBuffer.allocateDirect(4);
        px.put((byte) r).put((byte) g).put((byte) b).put((byte) a).flip();
        glTextureSubImage2D(tex, 0, 0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, px);
        return tex;
    }

    private static int makeWeatherInstanceBuffer() {
        ByteBuffer data = ByteBuffer.allocateDirect(4 * WeatherInstancedAttribs.STRIDE).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 4; i++) {
            WeatherInstancedAttribs.putColumn(data, i, -0.5f, -2f - 0.1f * i, -2f, 2f,
                    0f, 0f, 0f, 0f, 0x00F000F0, 0, 1f, WeatherInstancedAttribs.SOURCE_VANILLA,
                    1f, 1f, 1f, 0.9f, WeatherInstancedAttribs.RAIN_PERIOD, 0f, 0f, WeatherInstancedAttribs.RAIN_FADE);
        }
        int buf = glCreateBuffers();
        glNamedBufferData(buf, data, GL_STATIC_DRAW);
        return buf;
    }

    private static void checkNoGlError(String step) {
        int err = glGetError();
        require(err == GL_NO_ERROR, "GL error at " + step + ": 0x" + Integer.toHexString(err));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError("FAIL: " + message);
    }
}
