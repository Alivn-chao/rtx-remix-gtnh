package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.CameraInfo;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoDistantEXT;
import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.PresentInfo;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.StartupInfo;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.core.RemixDomeLight;
import com.nvidia.rtxremix.core.RemixDomeLight.ImageLayout;
import com.nvidia.rtxremix.core.RendererFrameCoordinator;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.core.RendererFrameCoordinator.LatePass;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.QuadIndexBuffer;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import com.nvidia.rtxremix.minecraft.cloud.CloudShadows;
import com.nvidia.rtxremix.minecraft.gl.GlInterop;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;
import me.eigenraven.lwjgl3ify.core.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.block.material.Material;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Vec3;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.sdl.SDLProperties.SDL_GetPointerProperty;
import static org.lwjgl.sdl.SDLVideo.*;

@Lwjgl3Aware
final class RemixSession implements AutoCloseable, RendererScene.HostResources,
        RendererFrameCoordinator.PrimaryTerrainHost<RemixSession.OpaqueInput, CompositeDepthFrame.Target> {
    private static final float SUN_RADIANCE = 30f;
    static final int TWILIGHT_DIRECT_TICKS = 2;
    static final int GOLDEN_HOUR_DIRECT_TICKS = 8;
    static final int DAY_DIRECT_TICKS = 40;
    static final int TWILIGHT_CLEAR_DOME_TICKS = 6;
    static final int DAY_CLEAR_DOME_TICKS = 40;
    static final float TWILIGHT_SUN_Y_LIMIT = 0.10f;
    static final float GOLDEN_HOUR_SUN_Y_LIMIT = 0.30f;
    private static final int CLOUD_DOME_TICKS = 40;
    private static final double OVERWORLD_SUN_PATH_TILT = Math.toRadians(35);
    private static final float ATMOSPHERE_DOME_RADIANCE_SCALE = 1.7f;
    private static final float DAY_DOME_STRENGTH = 16f;
    private static final float NIGHT_DOME_STRENGTH = 70f;
    private static final ImageLayout ATMOSPHERE_DOME = new ImageLayout(SkyAtmosphere.WIDTH, SkyAtmosphere.HEIGHT,
            TextureFormat.RGBA16_SFLOAT, SkyAtmosphere.WIDTH * SkyAtmosphere.BYTES_PER_PIXEL);
    private static final ImageLayout DIMENSION_DOME = new ImageLayout(32, 16, TextureFormat.RGBA32_SFLOAT,
            32 * 4 * Float.BYTES);
    final TerrainScene terrain;
    private final RendererScene scene;
    private final RemixAPI api;
    private final GlInterop interop;
    private final TerrainComposite composite;
    private final ChestScene chests;
    private final WorldEntityCapture worldEntities;
    private final TessellatorColorHandoff tessellatorColor;
    private final boolean nativePresent;
    private final OffscreenResizeWindow resizeWindow;
    private final WorldCamera cameraCapture = new WorldCamera();
    private final SceneCamera camera = new SceneCamera();
    private final SceneCamera skyCamera = new SceneCamera();
    private SceneCamera horizonCamera = camera;
    private final PresentInfo present = new PresentInfo();
    private final QuadIndexBuffer quadIndices = new QuadIndexBuffer(MemoryUtil::memAlloc, MemoryUtil::memFree);
    private final RendererFrameCoordinator<CompositeDepthFrame.Target> worldFrame;
    private int sunStep = Integer.MIN_VALUE;
    private int rainStep = Integer.MIN_VALUE;
    private float sunX;
    private float sunY;
    private float sunZ;
    private SkyAtmosphere atmosphere;
    private final CloudShadows cloudShadows;
    private boolean cloudShadowsFailed;
    private boolean atmosphereFailed;
    private boolean drewClouds;
    private long atmosphereTick = Long.MIN_VALUE;
    private int atmosphereSunStep = Integer.MIN_VALUE;
    private int atmosphereRainStep = Integer.MIN_VALUE;
    private SkyCloudDome.Frame lastCloudFrame;
    private final RetainedLightRegistry<DirectionalLight, LightInfo> directionalLights;
    private DirectionalLight directLight;
    private final RemixDomeLight skyDome;
    private final Map<Option, String> localGraphics = new EnumMap<>(Option.class);
    private boolean atmosphereCloudLighting;
    private long compositedFrames;
    private long primaryTerrainFrames;
    private float primaryTerrainTicks = Float.NaN;
    private boolean primaryTerrainAttempted;
    private boolean primaryTerrainCovered;
    private final ForgeDirectEntityPolicy forgeDirectEntities = new ForgeDirectEntityPolicy();
    private boolean forgeDirectEntitiesPassEnabled;
    private boolean forgeDirectWorldActive;
    private boolean forgeDirectHasHostDepth;
    private boolean forgeDirectAborted;
    private String forgeDirectAbortReason;
    private boolean submittingForgeDirectWorld;
    private CompositeDepthFrame.Target forgeDirectTarget;
    private Runnable forgeDirectTerrainReplay;
    private float forgeDirectTerrainPartialTicks;
    private int forgeDirectTerrainAlphaFunc = GL11.GL_GREATER;
    private float forgeDirectTerrainAlphaRef = 0.1f;
    private int forgeDirectTerrainShadeModel = GL11.GL_FLAT;
    private Entity activeDirectEntity;
    private int activeDirectEntityCapturedParts;
    private int activeDirectEntityUncapturedDraws;
    private boolean activeDirectEntityOverBudget;
    private boolean capturingOffFrustumEntity;
    private int graphicsTransitionFrames;
    private long forgeDirectSameFrameFallbacks;
    private int maxNativeSubmitsPerWorldFrame;
    private boolean forgeOpaqueColorDrawn;
    private boolean forgeOpaqueColorFailed;
    private long forgeOpaqueColorFrames;
    private String forgeOpaqueColorStatus = "waiting for opaque pass";
    private int outputWidth;
    private int outputHeight;
    private int traceWidth;
    private int traceHeight;
    private Map<GraphicsSettings.Option, String> pendingGraphics = Map.of();
    private int framesWaitingForPreset;
    private int framesWaitingForFrameGeneration;
    private int framesWaitingForBounceLimit;
    private boolean offscreenResizePending;
    private boolean waterFailed;
    private boolean loggedTranslucent;
    private boolean loggedUnavailableFrame;
    private boolean waterComposited;
    private boolean chestCaptureReady;
    private boolean chestFailed;
    private int chestParts;
    private boolean entityCaptureReady;
    private boolean entityCaptureFailed;
    private boolean templateCaptureFailed;
    private AngelicaTemplateCapture angelicaTemplates;
    private int entityParts;
    private long sameFrameComposites;
    private long lateRasterComposites;
    private long tessellatorHandoffs;
    private long tessellatorReplays;
    private boolean tessellatorHandoffFailed;
    private boolean lateRasterCheckpointFailed;
    private boolean handCheckpointFailed;
    private GeometryDepthMask specialMask;
    private GeometryDepthMask fallbackTranslucencyMask;
    private final List<TerrainScene.DepthGeometry> deferredWaterGeometry = new ArrayList<>();
    private final List<TerrainScene.DepthGeometry> deferredGlassGeometry = new ArrayList<>();
    private final List<TerrainScene.DepthGeometry> deferredFallbackGeometry = new ArrayList<>();
    private final List<TerrainSection.Build> unresolvedTranslucency = new ArrayList<>();
    private int checkedTranslucentSections;
    private int unresolvedTranslucentSections;
    private List<TerrainSection.Build> deferredTranslucentBuilds = List.of();
    private boolean deferredTranslucencyAttempted;
    private String translucentPassStatus = "pass not reached";
    private long deferredWaterFrames;
    private long deferredGlassFrames;
    private long clearGlassFrames;
    private boolean coveredHostTranslucency;
    private boolean submittingLateScene;
    private boolean deferredTranslucencyFailed;
    private boolean clearGlassPreviewFailed;
    private boolean clearGlassCaptureFailed;
    private GeometryDepthMask machineMask;
    private GeometryDepthMask leafMask;
    private boolean leafMaskFailed;
    private String[] roomBloomBaseline;
    private static final boolean DIAGNOSTICS = Boolean.getBoolean("rtxremix.gtnh.diagnostics");
    private static final boolean ANGELICA_CHESTS = Boolean.getBoolean("rtxremix.gtnh.angelicaChests");
    private static final boolean PRIMARY_SCENE = RemixClient.primarySceneEnabled();
    private static final boolean FORGE_OPAQUE_COLOR = PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.forgeOpaqueColor");
    private static final boolean CAPTURE_FIRST_PERSON = PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.captureFirstPerson");
    private static final boolean TESSELLATOR_RTX_COLOR = !PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.tessellatorRtxColor");
    private static final boolean SAME_FRAME_SCENE = TESSELLATOR_RTX_COLOR || PRIMARY_SCENE;
    private static final boolean CAPTURE_WORLD_ENTITIES = SAME_FRAME_SCENE || Boolean.getBoolean("rtxremix.gtnh.captureEntities");

    static RemixSession open(Path gameDirectory, boolean presentHookSeen) {
        if (!System.getProperty("os.name").startsWith("Windows")
                || !System.getProperty("os.arch").toLowerCase(Locale.ROOT).matches("amd64|x86_64")) {
            throw new IllegalStateException("Windows x64 is required");
        }
        var capabilities = GL.getCapabilities();
        if (!capabilities.OpenGL45 || !capabilities.GL_EXT_memory_object_win32
                || !capabilities.GL_EXT_semaphore_win32 || !capabilities.GL_NV_timeline_semaphore) {
            throw new IllegalStateException("OpenGL 4.5 and NVIDIA Win32 external-memory/timeline semaphore support are required");
        }
        long window = SDL_GL_GetCurrentWindow();
        if (window == 0) throw new IllegalStateException("No active LWJGL3ify SDL window");
        long hwnd = SDL_GetPointerProperty(SDL_GetWindowProperties(window), SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0);
        if (hwnd == 0) throw new IllegalStateException("LWJGL3ify did not expose a Win32 window");

        Path runtime = gameDirectory.resolve("remix-sdk").toAbsolutePath();
        if (!Files.isRegularFile(runtime.resolve("remixbridge.dll"))
                || !Files.isRegularFile(runtime.resolve("d3d9.dll"))) {
            throw new IllegalStateException("Run tools/Stage-RemixRuntime.ps1 for this game directory");
        }
        String dll = runtime.resolve("d3d9.dll").toString();
        RemixAPI.redactCommandLineOptions(dll,
                List.of("--username", "--accessToken", "--uuid", "--xuid", "--clientId", "--userProperties"));
        RemixAPI api = RemixAPI.load(dll);
        boolean requestedNativePresent = Boolean.getBoolean("rtxremix.gtnh.nativePresent");
        boolean nativePresent = requestedNativePresent && presentHookSeen && Config.WINDOW_BORDERLESS_REPLACES_FULLSCREEN;
        if (requestedNativePresent && !nativePresent) {
            RemixClient.LOG.warn("Native Remix presentation needs the game-loop hook and LWJGL3ify borderless fullscreen.");
        }
        OffscreenResizeWindow resizeWindow = null;
        if (!nativePresent) {
            var framebuffer = Minecraft.getMinecraft().getFramebuffer();
            try {
                resizeWindow = OffscreenResizeWindow.create(framebuffer.framebufferWidth, framebuffer.framebufferHeight);
                hwnd = resizeWindow.hwnd;
            } catch (RuntimeException | LinkageError error) {
                RemixClient.LOG.warn("Unable to create RTX Remix resize target. Using Minecraft's window size at startup.", error);
            }
        }
        boolean started = false;
        GlInterop interop = null;
        TerrainComposite composite = null;
        try {
            var startup = StartupInfo.builder().hwnd(hwnd).interopImage(true)
                    .forceNoVkSwapchain(!nativePresent).useRemixOwnedChildWindow(nativePresent).build();
            if (nativePresent) MainThreadExec.runOnMainThread(() -> api.startup(startup));
            else api.startup(startup);
            started = true;
            api.setConfigVariable("rtx.viewDistance.distanceMode", "0");
            api.setConfigVariable("rtx.playerModel.enableInPrimarySpace", "False");
            api.setConfigVariable("rtx.playerModel.enablePrimaryShadows", "True");
            if (nativePresent) {
                api.setConfigVariable(GraphicsSettings.DLFG_INTERPOLATED_FRAMES, "1");
                api.setConfigVariable(GraphicsSettings.DLFG_ENABLE, "False");
            }
            interop = new GlInterop(api.dxvkGetInteropInfo());
            var frameDepth = new CompositeDepthFrame<CompositeDepthFrame.Target>();
            composite = new TerrainComposite(frameDepth);
            if (nativePresent) RemixClient.LOG.info("RTX Remix native window presentation enabled.");
            return new RemixSession(api, interop, composite, frameDepth, nativePresent, resizeWindow, gameDirectory);
        } catch (RuntimeException | LinkageError error) {
            try {
                if (composite != null) composite.close();
                if (interop != null) interop.destroy();
                if (nativePresent && started) MainThreadExec.runOnMainThread(api::shutdown);
                if (resizeWindow != null && !started) resizeWindow.destroy();
            } catch (RuntimeException | LinkageError cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    private RemixSession(RemixAPI api, GlInterop interop, TerrainComposite composite,
            CompositeDepthFrame<CompositeDepthFrame.Target> frameDepth, boolean nativePresent,
            OffscreenResizeWindow resizeWindow, Path gameDirectory) {
        this.api = api;
        this.interop = interop;
        this.composite = composite;
        this.nativePresent = nativePresent;
        this.resizeWindow = resizeWindow;
        scene = new RendererScene(api, Boolean.getBoolean("rtxremix.gtnh.retainedTerrain"));
        directionalLights = scene.skyLights().registry(Function.identity());
        worldFrame = new RendererFrameCoordinator<>(api, nativePresent, this::acquireInterop, this::presentNativeFrame,
                frameDepth, scene.terrain());
        skyDome = scene.skyDome();
        var meshes = new MeshUploader(quadIndices, MemoryUtil::memAlloc, MemoryUtil::memFree);
        chests = new ChestScene(meshes, scene);
        terrain = new TerrainScene(api, meshes, scene, gameDirectory, RemixClient.wantsPhysicalGlass());
        worldEntities = CAPTURE_WORLD_ENTITIES
                ? new WorldEntityCapture(meshes, scene, SAME_FRAME_SCENE, terrain::blockAtlasAlbedo) : null;
        tessellatorColor = TESSELLATOR_RTX_COLOR && !PRIMARY_SCENE && !RemixClient.angelicaLoaded()
                ? new TessellatorColorHandoff() : null;
        cloudShadows = new CloudShadows(scene);
    }

    void beginWorldFrame() {
        worldFrame.beginWorld();
        composite.discardTerrainPreview();
        forgeDirectEntities.beginFrame();
        resetForgeDirectWorld();
        if (pendingGraphics.isEmpty() && graphicsTransitionFrames > 0) graphicsTransitionFrames--;
        primaryTerrainCovered = false;
        waterComposited = false;
        deferredTranslucencyAttempted = false;
        translucentPassStatus = "pass not reached";
        clearDeferredTranslucency();
        chestCaptureReady = false;
        chestParts = 0;
        if (!entityCaptureReady && worldEntities != null) worldEntities.discardCapture();
        entityCaptureReady = false;
        entityParts = 0;
    }

    private void resetForgeDirectWorld() {
        forgeDirectEntitiesPassEnabled = false;
        forgeDirectWorldActive = false;
        forgeDirectHasHostDepth = false;
        forgeDirectAborted = false;
        forgeDirectAbortReason = null;
        submittingForgeDirectWorld = false;
        forgeDirectTarget = null;
        forgeDirectTerrainReplay = null;
        forgeDirectTerrainPartialTicks = 0f;
        forgeDirectTerrainAlphaFunc = GL11.GL_GREATER;
        forgeDirectTerrainAlphaRef = 0.1f;
        forgeDirectTerrainShadeModel = GL11.GL_FLAT;
        activeDirectEntity = null;
        activeDirectEntityCapturedParts = 0;
        activeDirectEntityUncapturedDraws = 0;
        activeDirectEntityOverBudget = false;
        capturingOffFrustumEntity = false;
    }

    private void abortForgeDirectWorld(String reason) {
        forgeDirectAborted = true;
        if (forgeDirectAbortReason == null) forgeDirectAbortReason = reason;
    }

    void render(Minecraft minecraft, float partialTicks, boolean translucentHookSeen) {
        var frame = new OpaqueInput(minecraft, partialTicks, translucentHookSeen, SAME_FRAME_SCENE);
        if (frame.sameFrame()) worldFrame.beginOpaqueCapture(this, frame);
        else worldFrame.renderOpaque(this, frame);
    }

    int renderHostOpaqueTerrain(Minecraft game, float partialTicks, boolean entitiesPassEnabled, IntSupplier draw) {
        if (PRIMARY_SCENE) primaryTerrainTicks = partialTicks;
        forgeDirectEntitiesPassEnabled = entitiesPassEnabled;
        primaryTerrainAttempted = false;
        primaryTerrainCovered = false;
        try {
            int rendered = RemixClient.angelicaLoaded() ? draw.getAsInt() : renderHorizonFog(game, partialTicks, draw);
            if (primaryTerrainCovered && !forgeDirectWorldActive && !clearGlassPreviewFailed) checkpointPrimaryTerrain(game);
            return rendered;
        } finally {
            primaryTerrainTicks = Float.NaN;
        }
    }

    void assessPrimaryTerrain(Minecraft game, Predicate<TerrainSection.OpaqueCoverage> covered) {
        if (!Float.isFinite(primaryTerrainTicks) || primaryTerrainAttempted) return;
        primaryTerrainAttempted = true;
        if (!RemixClient.canCheckpointWorldRaster() || game.renderViewEntity.isInsideOfMaterial(Material.water)
                || game.renderViewEntity.isInsideOfMaterial(Material.lava)) return;
        var input = new OpaqueInput(game, primaryTerrainTicks, false, true);
        primaryTerrainCovered = worldFrame.beginPrimaryTerrainCapture(this, input, () -> covered.test(terrain::coversOpaque));
    }

    boolean replaceForgeOpaqueLayer(Minecraft game, boolean entitiesPassReady, Runnable hostOpaqueDraw) {
        if (!FORGE_OPAQUE_COLOR || forgeOpaqueColorFailed || forgeDirectWorldActive) return false;
        if (nativePresent) return keepForgeOpaqueLayer("native presentation");
        if (CAPTURE_FIRST_PERSON) return keepForgeOpaqueLayer("first-person capture");
        if (!primaryTerrainCovered) return keepForgeOpaqueLayer("terrain coverage pending");
        if (!composite.matchedTerrain()) return keepForgeOpaqueLayer("RTX output warming up");
        if (game.gameSettings.thirdPersonView != 0 || game.renderViewEntity != game.thePlayer) {
            return keepForgeOpaqueLayer("third-person camera");
        }
        if (!forgeDirectEntitiesPassEnabled || !entitiesPassReady) return keepForgeOpaqueLayer("entity pass inactive");
        var target = currentCompositeTarget(game.getFramebuffer());
        if (!worldFrame.hasOpaqueCapture(target)) return keepForgeOpaqueLayer("framebuffer changed");
        if (interop.getTexture() == 0 || interop.getDepthTexture() == 0) return keepForgeOpaqueLayer("RTX output unavailable");
        if (!hasFullSizeTerrainColor(target)) return keepForgeOpaqueLayer("RTX output size");
        var rejection = composite.directTerrainRejection(target);
        if (rejection != null) return keepForgeOpaqueLayer(rejection);
        if (terrain.hasPhysicalTerrain()) return keepForgeOpaqueLayer("physical transparency");
        if (!game.renderGlobal.tileEntities.isEmpty()) return keepForgeOpaqueLayer("block entities");
        if (!game.theWorld.weatherEffects.isEmpty()) return keepForgeOpaqueLayer("weather entities");
        if (worldEntities == null || !entityCaptureReady) return keepForgeOpaqueLayer("entity capture unavailable");
        if (!forgeDirectEntities.supportsAllWorldEntities(game.theWorld.loadedEntityList, game.thePlayer,
                RenderManager.instance)) {
            return keepForgeOpaqueLayer("unsupported entity");
        }
        boolean needsHostDepth = traceWidth != target.width() || traceHeight != target.height()
                || !pendingGraphics.isEmpty() || graphicsTransitionFrames > 0;
        int alphaFunc = GL11.glGetInteger(GL11.GL_ALPHA_TEST_FUNC);
        float alphaRef = GL11.glGetFloat(GL11.GL_ALPHA_TEST_REF);
        int shadeModel = GL11.glGetInteger(GL11.GL_SHADE_MODEL);
        if (needsHostDepth) {
            try {
                if (!composite.recordForgeDepth(target, hostOpaqueDraw, true)) {
                    return keepForgeOpaqueLayer("host depth draw failed");
                }
            } catch (RuntimeException | LinkageError error) {
                forgeOpaqueColorFailed = true;
                forgeOpaqueColorStatus = "takeover error";
                RemixClient.LOG.warn("RTX Remix could not record Forge opaque occlusion depth.", error);
                return false;
            }
        }
        // Defer the single RTX submission until after renderEntities so terrain and entities share one scene.
        forgeDirectWorldActive = true;
        forgeDirectHasHostDepth = needsHostDepth;
        forgeDirectAborted = false;
        forgeDirectAbortReason = null;
        forgeDirectTarget = target;
        forgeDirectTerrainReplay = hostOpaqueDraw;
        forgeDirectTerrainPartialTicks = Float.isFinite(primaryTerrainTicks) ? primaryTerrainTicks : 0f;
        forgeDirectTerrainAlphaFunc = alphaFunc;
        forgeDirectTerrainAlphaRef = alphaRef;
        forgeDirectTerrainShadeModel = shadeModel;
        return true;
    }

    private boolean keepForgeOpaqueLayer(String reason) {
        forgeOpaqueColorStatus = reason;
        return false;
    }

    private boolean hasFullSizeTerrainColor(CompositeDepthFrame.Target target) {
        return target != null && outputWidth == target.width() && outputHeight == target.height();
    }

    private void checkpointPrimaryTerrain(Minecraft game) {
        try {
            var target = currentCompositeTarget(game.getFramebuffer());
            if (target != null && worldFrame.hasOpaqueCapture(target)) composite.captureTerrainPreview(target);
        } catch (RuntimeException | LinkageError error) {
            clearGlassPreviewFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot checkpoint the host terrain depth. Keeping the host clear-glass layer.", error);
        }
    }

    record OpaqueInput(Minecraft minecraft, float partialTicks, boolean translucentHookSeen, boolean sameFrame) {}

    @Override
    public CompositeDepthFrame.Target prepareTarget(OpaqueInput frame) {
        var minecraft = frame.minecraft();
        var framebuffer = minecraft.getFramebuffer();
        var target = canPresent(minecraft) ? currentCompositeTarget(framebuffer) : null;
        if (target == null) {
            if (DIAGNOSTICS && !loggedUnavailableFrame) {
                RemixClient.LOG.info("RTX frame unavailable: missing or incompatible draw framebuffer={}",
                        framebuffer == null ? 0 : framebuffer.framebufferObject);
                loggedUnavailableFrame = true;
            }
            return null;
        }
        loggedUnavailableFrame = false;
        return target;
    }

    @Override
    public CameraInfo captureCamera(OpaqueInput frame) {
        applyGraphicsSettings();
        var view = cameraCapture.capture(camera, frame.minecraft().renderViewEntity, frame.partialTicks());
        horizonCamera = camera;
        chestCaptureReady = !chestFailed && (!RemixClient.angelicaLoaded() || ANGELICA_CHESTS);
        entityCaptureReady = worldEntities != null && !entityCaptureFailed;
        var params = camera.parameters();
        composite.setProjection(params.fovYInDegrees, params.aspect);
        return view;
    }

    @Override
    public int publishTerrain(OpaqueInput frame, boolean capturedTranslucency) {
        var minecraft = frame.minecraft();
        if (!terrain.prepare(minecraft, camera.eyeX(), camera.eyeY(), camera.eyeZ())) return 0;
        boolean canUseWater = waterAllowed(minecraft);
        boolean canUseGlass = glassAllowed(minecraft);
        coveredHostTranslucency = !deferredTranslucencyFailed && (canUseWater || canUseGlass) && frame.sameFrame()
                && capturedTranslucency && terrain.collectTranslucentGeometry(deferredTranslucentBuilds,
                        canUseWater ? deferredWaterGeometry : deferredFallbackGeometry,
                        canUseGlass ? deferredGlassGeometry : deferredFallbackGeometry, deferredFallbackGeometry,
                        unresolvedTranslucency);
        checkedTranslucentSections = deferredTranslucentBuilds.size();
        unresolvedTranslucentSections = unresolvedTranslucency.size();
        // With the camera too close, an unresolved box may be clipped before it can mask host geometry.
        boolean nearUnresolved = unresolvedTranslucency.stream().anyMatch(section -> GeometryDepthMask.nearSectionBounds(camera, section));
        if (nearUnresolved) {
            coveredHostTranslucency = false;
            deferredWaterGeometry.clear();
            deferredGlassGeometry.clear();
        }
        boolean deferredWater = coveredHostTranslucency && !deferredWaterGeometry.isEmpty();
        boolean deferredGlass = coveredHostTranslucency && !deferredGlassGeometry.isEmpty();
        boolean clearGlass = canUseGlass && primaryTerrainCovered && submittingLateScene
                && composite.terrainPreviewDepth(currentCompositeTarget(minecraft.getFramebuffer())) != 0
                && !deferredTranslucencyFailed && (coveredHostTranslucency || unresolvedTranslucency.isEmpty());
        boolean enableWater = deferredWater || (canUseWater && !frame.sameFrame() && frame.translucentHookSeen());
        return terrain.drawPrepared(camera.eyeX(), camera.eyeY(), camera.eyeZ(), camera.originX(), camera.originZ(), enableWater,
                deferredGlass, clearGlass,
                enabled(Option.SOLID_LEAVES) && !submittingForgeDirectWorld
                        && !RemixClient.angelicaLoaded() && !leafMaskFailed);
    }

    private boolean waterAllowed(Minecraft game) {
        return enabled(Option.REFRACTIVE_WATER) && !waterFailed && RemixClient.supportsWater()
                && !game.renderViewEntity.isInsideOfMaterial(Material.water)
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava);
    }

    private boolean glassAllowed(Minecraft game) {
        return RemixClient.wantsPhysicalGlass() && !game.renderViewEntity.isInsideOfMaterial(Material.water)
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava);
    }

    @Override
    public boolean prepareTerrainCoverage(OpaqueInput frame, CompositeDepthFrame.Target target) {
        return composite.supportsPrimaryTerrain(target)
                && terrain.prepare(frame.minecraft(), camera.eyeX(), camera.eyeY(), camera.eyeZ());
    }

    @Override
    public int publishEntities(OpaqueInput frame) {
        chestParts = submitChestParts(frame.minecraft());
        if (worldEntities != null) {
            if (entityCaptureReady) {
                try {
                    entityParts = worldEntities.publish(frame.minecraft().theWorld, camera, dropped -> {
                        forgeDirectEntities.markSurfaceBindFailed(dropped);
                        if (submittingForgeDirectWorld) {
                            abortForgeDirectWorld("entity texture unavailable");
                        }
                    });
                    if (worldEntities.viewModelParts() > 0) api.setupCamera(camera.viewModelInfo());
                } catch (RuntimeException | LinkageError error) {
                    if (submittingForgeDirectWorld) abortForgeDirectWorld("entity capture failed");
                    disableWorldEntityCapture(error);
                }
            }
            if (entityCaptureFailed) worldEntities.clearWorld();
        }
        if (submittingForgeDirectWorld && (forgeDirectAborted || entityCaptureFailed)) {
            worldFrame.invalidate();
            return 0;
        }
        if (!submittingForgeDirectWorld && entityCaptureReady) {
            forgeDirectEntities.finishRecoveryFrame();
        }
        return chestParts + entityParts;
    }

    @Override
    public void prepareEnvironment(OpaqueInput frame, CompositeDepthFrame.Target target) {
        if (resizeWindow != null) {
            try {
                offscreenResizePending |= resizeWindow.resize(target.width(), target.height());
            } catch (RuntimeException | LinkageError error) {
                RemixClient.LOG.warn("Unable to resize the RTX Remix target to {}×{}.",
                        target.width(), target.height(), error);
            }
        }
        submitSky(frame.minecraft(), frame.partialTicks());
        prepareAerialPerspective(frame.minecraft(), frame.partialTicks());
        updateMachineBloom(frame.minecraft());
    }

    @Override
    public boolean hasTranslucentGeometry() { return !terrain.visibleWater().isEmpty(); }

    @Override
    public boolean compositeOpaque(CompositeDepthFrame.Target target, InteropInfo images, int terrainSections,
            boolean keepHostDepth, boolean preserveLaterRaster) {
        if (interop.getTexture() == 0 || interop.getDepthTexture() == 0) {
            if (submittingForgeDirectWorld) abortForgeDirectWorld("RTX output unavailable");
            return false;
        }
        if (submittingForgeDirectWorld) {
            if (forgeDirectAborted) return false;
            // The submitted frame can change resolution after the initial eligibility check.
            if (!hasFullSizeTerrainColor(target) || !target.equals(currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer()))) {
                abortForgeDirectWorld("RTX output size");
                return false;
            }
            var params = camera.parameters();
            boolean scaledDepth = traceWidth != target.width() || traceHeight != target.height();
            if (scaledDepth && !forgeDirectHasHostDepth) {
                abortForgeDirectWorld("scaled depth unavailable");
                return false;
            }
            boolean useHostDepth = scaledDepth;
            forgeOpaqueColorDrawn = useHostDepth
                    ? composite.drawRecordedScaledTerrain(target, interop.getTexture(), params.nearPlane, params.farPlane)
                    : composite.drawDirectTerrain(target, interop.getTexture(), interop.getDepthTexture(),
                            params.nearPlane, params.farPlane);
            if (forgeOpaqueColorDrawn) {
                forgeOpaqueColorFrames++;
                forgeOpaqueColorStatus = useHostDepth ? "active, RTX color with host depth" : "active";
                primaryTerrainFrames++;
                compositedFrames++;
            } else {
                abortForgeDirectWorld("RTX composite rejected");
            }
            return forgeOpaqueColorDrawn;
        }
        if (DIAGNOSTICS && compositedFrames == 30) logFrame(images);
        int machineDepth = 0;
        if (!terrain.visibleMachines().isEmpty()) {
            if (machineMask == null) machineMask = new GeometryDepthMask();
            machineDepth = machineMask.render(target.width(), target.height(), camera, terrain.visibleMachines(),
                    !RemixClient.angelicaLoaded());
        }
        int leafDepth = 0;
        if (!composite.hasHandBackground() && !terrain.distantLeaves().isEmpty() && !leafMaskFailed) {
            try {
                if (leafMask == null) leafMask = new GeometryDepthMask();
                leafDepth = leafMask.renderLeaves(target.width(), target.height(), camera, terrain.distantLeaves());
            } catch (RuntimeException | LinkageError error) {
                leafMaskFailed = true;
                RemixClient.LOG.warn("RTX Remix distant leaf mask unavailable. Using cutout foliage.", error);
            }
        }
        var params = camera.parameters();
        var handoff = tessellatorColor != null && tessellatorColor.attempted() ? tessellatorColor : null;
        var deferred = preserveLaterRaster ? prepareDeferredTranslucentComposite(target) : null;
        if (!composite.drawTerrain(target, interop.getTexture(), interop.getDepthTexture(), params.nearPlane,
                params.farPlane, keepHostDepth, machineDepth, leafDepth, handoff, preserveLaterRaster,
                deferred)) return false;
        if (deferred != null) {
            if (!deferredWaterGeometry.isEmpty()) deferredWaterFrames++;
            if (!deferredGlassGeometry.isEmpty()) deferredGlassFrames++;
            if (!terrain.visibleClearGlass().isEmpty()) clearGlassFrames++;
        }
        if (handoff != null) tessellatorHandoffs += handoff.commit();
        if (primaryTerrainCovered && composite.terrainPreviewDepth(target) != 0) primaryTerrainFrames++;
        if (++compositedFrames == 1) {
            RemixClient.LOG.info("RTX Remix submitted its first terrain frame ({} sections).", terrainSections);
        }
        return true;
    }

    private TerrainComposite.DeferredTranslucency prepareDeferredTranslucentComposite(CompositeDepthFrame.Target target) {
        int previewDepth = composite.terrainPreviewDepth(target);
        boolean clearGlass = previewDepth != 0 && !terrain.visibleClearGlass().isEmpty();
        boolean glass = clearGlass || !deferredGlassGeometry.isEmpty();
        if (!glass && deferredWaterGeometry.isEmpty()) return null;
        try {
            boolean celeritas = RemixClient.angelicaLoaded();
            if (specialMask == null) specialMask = new GeometryDepthMask();
            int mask = glass ? specialMask.renderPhysicalTranslucency(target.width(), target.height(), camera,
                    deferredWaterGeometry, deferredGlassGeometry, terrain.visibleClearGlass(), previewDepth, !celeritas)
                    : specialMask.renderWater(target.width(), target.height(), camera, deferredWaterGeometry, !celeritas);
            int fallback = 0;
            if (!deferredFallbackGeometry.isEmpty() || !unresolvedTranslucency.isEmpty()) {
                if (fallbackTranslucencyMask == null) fallbackTranslucencyMask = new GeometryDepthMask();
                fallback = fallbackTranslucencyMask.renderTranslucentFallback(target.width(), target.height(), camera,
                        deferredFallbackGeometry, unresolvedTranslucency, !celeritas);
            }
            return new TerrainComposite.DeferredTranslucency(mask, fallback, celeritas, glass, coveredHostTranslucency,
                    camera.parameters(),
                    waterDaylight(Minecraft.getMinecraft()), number(Option.WATER_SCATTERING) / 100f);
        } catch (RuntimeException | LinkageError error) {
            failDeferredTranslucency(error);
            return null;
        }
    }

    boolean wantsChestCapture() { return chestCaptureReady; }

    boolean wantsWorldEntityCapture() { return entityCaptureReady; }

    void captureWorldModel(Object owner, ModelRenderer model, float scale) {
        try {
            var result = worldEntities.captureModel(owner, model, scale, cameraCapture, camera);
            recordDirectEntityBatch(owner, result);
        } catch (RuntimeException | LinkageError error) {
            if (activeDirectEntity != null && owner == activeDirectEntity) activeDirectEntityUncapturedDraws++;
            disableWorldEntityCapture(error);
        }
    }

    void captureAngelicaTemplate(Object owner, Object template, ResourceLocation texture, Object material,
            boolean usesTextureMatrix, boolean tesr) {
        if (templateCaptureFailed) return;
        try {
            if (!RemixClient.canCheckpointWorldRaster()) return;
            if (angelicaTemplates == null) angelicaTemplates = new AngelicaTemplateCapture(worldEntities, cameraCapture, camera);
            angelicaTemplates.capture(owner, template, texture, material, usesTextureMatrix, tesr);
        } catch (RuntimeException | LinkageError error) {
            templateCaptureFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot import Angelica's cached geometry.", error);
        }
    }

    private WorldEntityCapture.BatchCapture captureWorldTessellator(Object owner, TessellatorAccessor batch,
            Runnable onPublished) {
        try {
            return worldEntities.captureTessellator(owner, batch, cameraCapture, camera, onPublished);
        } catch (RuntimeException | LinkageError error) {
            disableWorldEntityCapture(error);
            return WorldEntityCapture.BatchCapture.NONE;
        }
    }

    int drawWorldTessellator(Object owner, TessellatorAccessor batch, IntSupplier draw) {
        boolean candidate = tessellatorColor != null && tessellatorColor.hasCandidateSlot()
                && batch.getClass().equals(Tessellator.class)
                && batch.remixGtnh$primitive() == GL_QUADS
                && tessellatorColor.canWithhold(
                        currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer()));
        var captured = captureWorldTessellator(owner, batch, candidate ? tessellatorColor.publicationReceipt() : null);
        recordDirectEntityBatch(owner, captured);
        if (candidate && captured == WorldEntityCapture.BatchCapture.DEPTH_WRITING) {
            return tessellatorColor.drawDepthOnly(draw);
        }
        return draw.getAsInt();
    }

    private void recordDirectEntityBatch(Object owner, WorldEntityCapture.BatchCapture result) {
        if (activeDirectEntity == null || owner != activeDirectEntity) return;
        boolean requireDepthWrite = forgeDirectWorldActive && forgeDirectHasHostDepth && !capturingOffFrustumEntity;
        if (result == WorldEntityCapture.BatchCapture.OVER_BUDGET) {
            activeDirectEntityOverBudget = true;
        } else if (!ForgeDirectEntityPolicy.acceptsDirectBatch(result, requireDepthWrite)) {
            activeDirectEntityUncapturedDraws++;
        } else if (result.emittedGeometry()) {
            activeDirectEntityCapturedParts++;
        }
    }

    private void beginDirectEntityCapture(Entity entity) {
        activeDirectEntity = entity;
        activeDirectEntityCapturedParts = 0;
        activeDirectEntityUncapturedDraws = 0;
        activeDirectEntityOverBudget = false;
    }

    private ForgeDirectEntityPolicy.CaptureOutcome directEntityCaptureOutcome(boolean drawOk) {
        return ForgeDirectEntityPolicy.captureOutcome(drawOk, activeDirectEntityCapturedParts,
                activeDirectEntityUncapturedDraws, activeDirectEntityOverBudget);
    }

    void renderWorldEntity(Entity entity, Runnable draw) {
        if (capturingOffFrustumEntity) {
            draw.run();
            return;
        }
        forgeDirectEntities.recordInPlace(entity.getEntityId());
        if (!forgeDirectWorldActive) {
            if (entityCaptureReady && worldEntities != null && activeDirectEntity == null
                    && forgeDirectEntities.isPendingRecovery(entity)) {
                beginDirectEntityCapture(entity);
                boolean drawOk = false;
                try {
                    draw.run();
                    drawOk = true;
                } finally {
                    boolean complete = directEntityCaptureOutcome(drawOk) == ForgeDirectEntityPolicy.CaptureOutcome.COMPLETE;
                    activeDirectEntity = null;
                    forgeDirectEntities.recordRecoveryCapture(entity, complete);
                }
                return;
            }
            draw.run();
            return;
        }
        if (activeDirectEntity != null) {
            draw.run();
            return;
        }
        if (forgeDirectAborted) {
            // Same-frame fallback will replay complete host terrain and renderEntities in order at afterEntities.
            return;
        }
        if (!entityCaptureReady || worldEntities == null
                || !forgeDirectEntities.supportsDirectEntity(entity, RenderManager.instance.getEntityRenderObject(entity))) {
            forgeDirectEntities.markUnsupported(entity);
            abortForgeDirectWorld("unsupported entity");
            return;
        }
        beginDirectEntityCapture(entity);
        boolean drawOk = false;
        try {
            if (forgeDirectHasHostDepth) {
                drawOk = composite.recordForgeDepth(forgeDirectTarget, draw, false);
            } else {
                boolean wasDiscarded = glIsEnabled(GL_RASTERIZER_DISCARD);
                glEnable(GL_RASTERIZER_DISCARD);
                try {
                    draw.run();
                    drawOk = true;
                } finally {
                    if (!wasDiscarded) glDisable(GL_RASTERIZER_DISCARD);
                }
            }
        } finally {
            activeDirectEntity = null;
        }
        var outcome = directEntityCaptureOutcome(drawOk);
        if (outcome == ForgeDirectEntityPolicy.CaptureOutcome.COMPLETE) {
            forgeDirectEntities.markDirectOwned(entity.getEntityId());
            return;
        }
        // Abort direct ownership cleanly so afterEntities replays complete host terrain and entities on this frame.
        worldEntities.discardOwner(entity);
        if (outcome == ForgeDirectEntityPolicy.CaptureOutcome.INCOMPLETE) {
            forgeDirectEntities.markUnsupported(entity);
        }
        abortForgeDirectWorld(outcome == ForgeDirectEntityPolicy.CaptureOutcome.OVER_BUDGET
                ? "entity capture budget exceeded" : "incomplete entity capture");
    }

    boolean suppressEntityShadowAndFire(Entity entity) {
        return capturingOffFrustumEntity
                || (forgeDirectWorldActive && (forgeDirectAborted || forgeDirectEntities.isDirectOwned(entity.getEntityId())));
    }

    void captureOffFrustumEntities(Minecraft game, World world, EntityLivingBase viewer, float partialTicks) {
        if (!SAME_FRAME_SCENE || world == null || worldEntities == null || !entityCaptureReady
                || capturingOffFrustumEntity || activeDirectEntity != null) return;
        if (forgeDirectWorldActive && forgeDirectAborted) return;
        boolean allowRecoveryProbe = !forgeDirectWorldActive;
        var candidates = new ArrayList<Entity>();
        for (Object entry : world.loadedEntityList) {
            if (!(entry instanceof Entity entity) || entity == game.thePlayer) continue;
            if (!forgeDirectEntities.supportsOffFrustumEntity(entity, viewer,
                    RenderManager.instance.getEntityRenderObject(entity), allowRecoveryProbe)) continue;
            if (!world.blockExists(MathHelper.floor_double(entity.posX), 0, MathHelper.floor_double(entity.posZ))) continue;
            candidates.add(entity);
        }
        if (candidates.isEmpty()) return;
        double eyeX = camera.eyeX();
        double eyeY = camera.eyeY();
        double eyeZ = camera.eyeZ();
        var selected = ForgeDirectEntityPolicy.selectClosest(candidates, entity -> {
            double dx = entity.posX - eyeX;
            double dy = entity.posY - eyeY;
            double dz = entity.posZ - eyeZ;
            return dx * dx + dy * dy + dz * dz;
        }, ForgeDirectEntityPolicy.OFF_FRUSTUM_CULL_DIST_SQ, ForgeDirectEntityPolicy.MAX_OFF_FRUSTUM_ENTITIES);
        if (selected.isEmpty()) return;
        float previousBrightnessX = OpenGlHelper.lastBrightnessX;
        float previousBrightnessY = OpenGlHelper.lastBrightnessY;
        capturingOffFrustumEntity = true;
        try (var scope = ForgeGlStateScope.openForOffFrustumSweep()) {
            for (Entity entity : selected) {
                if (!entityCaptureReady || (forgeDirectWorldActive && forgeDirectAborted)) break;
                scope.prepareEntityState();
                beginDirectEntityCapture(entity);
                boolean drawOk = false;
                try {
                    RenderManager.instance.renderEntityStatic(entity, partialTicks, true);
                    drawOk = true;
                } catch (RuntimeException | LinkageError error) {
                    RemixClient.LOG.warn("RTX Remix off-frustum capture failed for {}.", entity.getClass().getName(), error);
                } finally {
                    activeDirectEntity = null;
                    scope.restoreMatrixStacks();
                }
                var outcome = directEntityCaptureOutcome(drawOk);
                if (outcome != ForgeDirectEntityPolicy.CaptureOutcome.COMPLETE) {
                    worldEntities.discardOwner(entity);
                    if (forgeDirectEntities.isPendingRecovery(entity)) {
                        forgeDirectEntities.recordRecoveryCapture(entity, false);
                    } else if (outcome == ForgeDirectEntityPolicy.CaptureOutcome.INCOMPLETE) {
                        forgeDirectEntities.markUnsupported(entity);
                    }
                    if (forgeDirectWorldActive) {
                        abortForgeDirectWorld(outcome == ForgeDirectEntityPolicy.CaptureOutcome.OVER_BUDGET
                                ? "entity capture budget exceeded" : "off-frustum entity capture incomplete");
                    }
                } else if (forgeDirectEntities.isPendingRecovery(entity)) {
                    forgeDirectEntities.recordRecoveryCapture(entity, true);
                }
            }
        } finally {
            OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, previousBrightnessX, previousBrightnessY);
            capturingOffFrustumEntity = false;
            activeDirectEntity = null;
        }
    }

    boolean hasTessellatorColorHandoff() {
        return tessellatorColor != null && !tessellatorHandoffFailed && entityCaptureReady && worldFrame.hasOpaqueCapture();
    }

    void renderOpaqueEntities(Minecraft game, Runnable draw, Consumer<Throwable> onFailure) {
        try {
            tessellatorColor.begin(currentCompositeTarget(game.getFramebuffer()));
        } catch (RuntimeException | LinkageError error) {
            tessellatorHandoffFailed = true;
            RemixClient.LOG.warn("RTX Remix Tessellator color handoff is unavailable.", error);
        }
        Throwable submissionFailure = null;
        boolean drawn = false;
        try {
            draw.run();
            drawn = true;
            try {
                afterEntities(game, null);
            } catch (RuntimeException | LinkageError error) {
                submissionFailure = error;
            }
        } finally {
            boolean replay = tessellatorColor.needsRestore() && drawn;
            try {
                tessellatorColor.restore();
            } finally {
                tessellatorColor.end();
            }
            if (replay) {
                tessellatorReplays++;
                draw.run();
            }
        }
        if (submissionFailure != null) onFailure.accept(submissionFailure);
    }

    private void disableWorldEntityCapture(Throwable error) {
        entityCaptureReady = false;
        entityCaptureFailed = true;
        worldEntities.discardCapture();
        RemixClient.LOG.warn("RTX Remix world entity capture unavailable. Using the game's entity renderer.", error);
    }

    void captureChest(TileEntity chest, ModelChest model, ResourceLocation textureLocation) {
        int textureId;
        if (textureLocation != null) {
            // Cached TESRs can queue draws for a named texture before it is bound.
            var texture = Minecraft.getMinecraft().getTextureManager().getTexture(textureLocation);
            if (texture == null) return;
            textureId = texture.getGlTextureId();
        } else {
            textureId = RemixClient.angelicaLoaded() ? GLSMTextures.getBoundTextureForServerState()
                    : glGetInteger(GL_TEXTURE_BINDING_2D);
        }
        if (textureId > 0) {
            chests.capture(chest, model, textureId, cameraCapture.currentModelToScene(camera),
                    camera.originX(), camera.originZ());
        }
    }

    private int submitChestParts(Minecraft game) {
        if (chestCaptureReady) {
            try {
                return chests.submit(game.theWorld, camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                disableChests(error);
            }
        }
        chests.clearWorld();
        return 0;
    }

    void disableChests(Throwable error) {
        chestFailed = true;
        chestCaptureReady = false;
        chests.discardCapture();
        RemixClient.LOG.warn("RTX Remix chest capture unavailable. Using the game's chest renderer.", error);
    }

    void afterEntities(Minecraft game, Runnable entitiesReplay) {
        if (forgeDirectWorldActive) {
            submitForgeDirectWorld(game, entitiesReplay);
            return;
        }
        if (SAME_FRAME_SCENE) {
            if (tessellatorColor == null && !game.gameSettings.anaglyph
                    && !lateRasterCheckpointFailed && (chestCaptureReady || entityCaptureReady || waterAllowed(game)
                            || glassAllowed(game))) {
                if (worldFrame.deferOpaqueCapture(() -> checkpointLateRaster(game))) return;
            }
            if (!worldFrame.hasLateOpaqueCapture()) submitCapturedScene(false);
            return;
        }
        chestCaptureReady = false;
        var reader = worldFrame.openReader(LatePass.ENTITIES);
        if (reader == null) return;
        try (reader) {
            try {
                var target = currentCompositeTarget(game.getFramebuffer());
                if (!worldFrame.hasHostDepth(target)) return;
                if (specialMask == null) specialMask = new GeometryDepthMask();
                int depth = chests.drawDepth(specialMask, camera, target.width(), target.height());
                var params = camera.parameters();
                composite.drawChest(target, interop.getTexture(),
                        interop.getDepthTexture(), params.nearPlane, params.farPlane, depth);
            } catch (RuntimeException | LinkageError error) {
                disableChests(error);
            }
        }
    }

    private void submitForgeDirectWorld(Minecraft game, Runnable entitiesReplay) {
        var terrainReplay = forgeDirectTerrainReplay;
        float terrainTicks = forgeDirectTerrainPartialTicks;
        int terrainAlphaFunc = forgeDirectTerrainAlphaFunc;
        float terrainAlphaRef = forgeDirectTerrainAlphaRef;
        int terrainShadeModel = forgeDirectTerrainShadeModel;
        boolean compositeSucceeded = false;
        String failureReason = forgeDirectAbortReason;
        submittingForgeDirectWorld = true;
        forgeOpaqueColorDrawn = false;
        try {
            if (forgeDirectAborted) {
                worldFrame.invalidate();
                failureReason = forgeDirectAbortReason != null ? forgeDirectAbortReason : "entity capture incomplete";
            } else if (worldFrame.submitCapturedOpaque()) {
                compositeSucceeded = true;
            } else {
                failureReason = forgeDirectAbortReason != null ? forgeDirectAbortReason : "RTX output unavailable";
            }
        } catch (RuntimeException | LinkageError error) {
            forgeOpaqueColorFailed = true;
            failureReason = "takeover error";
            RemixClient.LOG.warn("RTX Remix could not replace the Forge opaque layer.", error);
        } finally {
            resetForgeDirectWorld();
            primaryTerrainCovered = false;
            chestCaptureReady = false;
            entityCaptureReady = false;
            if (!compositeSucceeded && worldEntities != null) worldEntities.discardCapture();
        }
        if (!compositeSucceeded) {
            forgeOpaqueColorStatus = failureReason;
            forgeDirectSameFrameFallbacks++;
            replayForgeDirectHostWorld(game, terrainReplay, terrainTicks, terrainAlphaFunc, terrainAlphaRef,
                    terrainShadeModel, entitiesReplay);
        }
    }

    private void replayForgeDirectHostWorld(Minecraft game, Runnable terrainReplay, float terrainTicks,
            int terrainAlphaFunc, float terrainAlphaRef, int terrainShadeModel, Runnable entitiesReplay) {
        if (terrainReplay != null) {
            float previousBrightnessX = OpenGlHelper.lastBrightnessX;
            float previousBrightnessY = OpenGlHelper.lastBrightnessY;
            try (var scope = ForgeGlStateScope.openForOffFrustumSweep()) {
                glUseProgram(0);
                glDisable(GL_RASTERIZER_DISCARD);
                glActiveTexture(GL_TEXTURE0);
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPushMatrix();
                try {
                    RenderHelper.disableStandardItemLighting();
                    GL11.glEnable(GL11.GL_FOG);
                    GL11.glEnable(GL11.GL_TEXTURE_2D);
                    GL11.glDisable(GL11.GL_BLEND);
                    GL11.glEnable(GL11.GL_DEPTH_TEST);
                    GL11.glDepthMask(true);
                    GL11.glDepthFunc(GL11.GL_LEQUAL);
                    GL11.glEnable(GL11.GL_CULL_FACE);
                    GL11.glCullFace(GL11.GL_BACK);
                    GL11.glEnable(GL11.GL_ALPHA_TEST);
                    GL11.glAlphaFunc(terrainAlphaFunc, terrainAlphaRef);
                    GL11.glShadeModel(terrainShadeModel);
                    GL11.glColorMask(true, true, true, true);
                    GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
                    game.getTextureManager().bindTexture(TextureMap.locationBlocksTexture);
                    renderHorizonFog(game, terrainTicks, () -> {
                        terrainReplay.run();
                        return 0;
                    });
                } finally {
                    scope.restoreMatrixStacks();
                }
            } finally {
                OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, previousBrightnessX, previousBrightnessY);
            }
        }
        if (entitiesReplay != null) {
            RenderHelper.enableStandardItemLighting();
            GL11.glShadeModel(GL11.GL_FLAT);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.1F);
            entitiesReplay.run();
        }
    }

    private boolean checkpointLateRaster(Minecraft game) {
        try {
            return RemixClient.canCheckpointWorldRaster()
                    && composite.checkpointLateRaster(currentCompositeTarget(game.getFramebuffer()));
        } catch (RuntimeException | LinkageError error) {
            lateRasterCheckpointFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot preserve late raster passes. Submitting after the first entity pass.",
                    error);
            return false;
        }
    }

    void beforeRenderLast(Minecraft game, boolean stockHandCamera) {
        if (worldFrame.hasLateOpaqueCapture() && (!stockHandCamera || !wantsStockHand(game))) {
            submitCapturedScene(true);
        }
    }

    private boolean wantsStockHand(Minecraft game) {
        return CAPTURE_FIRST_PERSON && !handCheckpointFailed && entityCaptureReady
                && game.thePlayer != null && game.renderViewEntity == game.thePlayer
                && game.gameSettings.thirdPersonView == 0 && !game.gameSettings.hideGUI && !game.gameSettings.anaglyph
                && !game.thePlayer.isPlayerSleeping() && game.playerController != null
                && !game.playerController.enableEverythingIsScrewedUpMode() && RemixClient.canCheckpointWorldRaster();
    }

    void afterForgeHand(Minecraft game, boolean handled) {
        if (!worldFrame.hasLateOpaqueCapture()) return;
        if (!handled && wantsStockHand(game)) {
            try {
                if (composite.checkpointBeforeHand(currentCompositeTarget(game.getFramebuffer()))) return;
            } catch (RuntimeException | LinkageError error) {
                handCheckpointFailed = true;
                RemixClient.LOG.warn("RTX Remix cannot preserve the stock hand framebuffer.", error);
            }
        }
        submitCapturedScene(true);
    }

    boolean hasHandBackground() {
        return worldFrame.hasLateOpaqueCapture() && composite.hasHandBackground();
    }

    boolean isFirstPersonOwner(Object owner) {
        return worldEntities != null && owner == worldEntities.viewModelOwner();
    }

    Object beginFirstPersonItem() {
        composite.markHandDrawn();
        try {
            return entityCaptureReady && cameraCapture.captureHandProjection() ? worldEntities.viewModelOwner() : null;
        } catch (RuntimeException | LinkageError error) {
            handCheckpointFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot read the first-person projection.", error);
            return null;
        }
    }

    void afterFirstPersonItem() {
        if (worldFrame.hasLateOpaqueCapture()) submitCapturedScene(true);
    }

    private void submitCapturedScene(boolean late) {
        long before = compositedFrames;
        submittingLateScene = late;
        try {
            if (!late) worldFrame.submitCapturedOpaque();
            else if (RemixClient.canCheckpointWorldRaster()) worldFrame.submitLateCapturedOpaque();
            else worldFrame.invalidate();
            if (compositedFrames != before) {
                sameFrameComposites++;
                if (late) lateRasterComposites++;
            }
        } finally {
            submittingLateScene = false;
            composite.discardLateRasterCheckpoint();
            clearDeferredTranslucency();
            chestCaptureReady = false;
            entityCaptureReady = false;
        }
    }

    int captureDeferredTranslucency(Minecraft game, IntSupplier draw, IntFunction<List<TerrainSection.Build>> builds) {
        if (!worldFrame.hasLateOpaqueCapture() || deferredTranslucencyFailed) {
            translucentPassStatus = deferredTranslucencyFailed ? "capture disabled after error" : "no late scene capture";
            return draw.getAsInt();
        }
        if (!waterAllowed(game) && !glassAllowed(game)) {
            translucentPassStatus = "optics disabled for current view";
            return draw.getAsInt();
        }
        if (deferredTranslucencyAttempted) {
            // The capture represents exactly one complete host terrain draw.
            translucentPassStatus = "multiple terrain draws";
            clearDeferredTranslucency();
            return draw.getAsInt();
        }
        deferredTranslucencyAttempted = true;
        CompositeDepthFrame.Capture<CompositeDepthFrame.Target> capture = null;
        try {
            var target = currentCompositeTarget(game.getFramebuffer());
            translucentPassStatus = "before-draw framebuffer unavailable";
            if (composite.canCaptureDeferredRaster(target)) {
                capture = worldFrame.beginDeferredTranslucent(target, () -> composite.captureDeferredTranslucency(target, false));
                translucentPassStatus = "frame target mismatch";
            }
        } catch (RuntimeException | LinkageError error) {
            failDeferredTranslucency(error);
        }
        int rendered = draw.getAsInt();
        if (capture == null || deferredTranslucencyFailed) return rendered;
        try {
            var drawn = builds.apply(rendered);
            if (drawn == null || drawn.isEmpty()) {
                translucentPassStatus = drawn == null ? "draw list mismatch" : "no transparent sections";
                return rendered;
            }
            var target = currentCompositeTarget(game.getFramebuffer());
            translucentPassStatus = "after-draw framebuffer unavailable";
            if (composite.canCaptureDeferredRaster(target) && worldFrame.finishDeferredTranslucent(capture, target,
                    () -> composite.captureDeferredTranslucency(target, true))) {
                deferredTranslucentBuilds = drawn;
                translucentPassStatus = "captured";
            }
        } catch (RuntimeException | LinkageError error) {
            failDeferredTranslucency(error);
        }
        return rendered;
    }

    private void clearDeferredTranslucency() {
        coveredHostTranslucency = false;
        deferredTranslucentBuilds = List.of();
        deferredWaterGeometry.clear();
        deferredGlassGeometry.clear();
        deferredFallbackGeometry.clear();
        unresolvedTranslucency.clear();
    }

    int renderTranslucent(Minecraft game, IntSupplier draw) {
        var reader = worldFrame.openReader(LatePass.TRANSLUCENT);
        if (reader == null) return draw.getAsInt();
        try (reader) {
            return !waterFailed ? renderWater(game, draw) : draw.getAsInt();
        }
    }

    private int renderWater(Minecraft game, IntSupplier draw) {
        var framebuffer = game.getFramebuffer();
        if (DIAGNOSTICS && !loggedTranslucent) {
            RemixClient.LOG.info("RTX water hook: draw framebuffer={}, game framebuffer={}, stencil={}, front={}, back={}",
                    glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), framebuffer == null ? 0 : framebuffer.framebufferObject,
                    glIsEnabled(GL_STENCIL_TEST), glGetInteger(GL_STENCIL_FUNC), glGetInteger(GL_STENCIL_BACK_FUNC));
            loggedTranslucent = true;
        }
        CompositeDepthFrame.Target target = null;
        TranslucentDepthReplay.Pass capture = null;
        CompositeDepthFrame.Capture<CompositeDepthFrame.Target> captureHostDepth = null;
        boolean celeritas = RemixClient.angelicaLoaded();
        int mask = 0;
        try {
            target = currentCompositeTarget(framebuffer);
            boolean stencilCompatible = !glIsEnabled(GL_STENCIL_TEST) || (glGetInteger(GL_STENCIL_FUNC) == GL_ALWAYS
                    && glGetInteger(GL_STENCIL_BACK_FUNC) == GL_ALWAYS);
            if (worldFrame.hasHostDepth(target) && stencilCompatible) {
                if (specialMask == null) specialMask = new GeometryDepthMask();
                mask = specialMask.renderWater(target.width(), target.height(), camera, terrain.visibleWater(), !celeritas);
                if (mask != 0) {
                    if (celeritas) captureHostDepth = composite.captureBeforeTranslucent(target);
                    else capture = composite.beginTranslucentDepth(target);
                }
            }
        } catch (RuntimeException | LinkageError error) {
            failWater(error);
        }
        boolean captured = capture != null && TranslucentDepthReplay.capture(capture, draw::getAsInt, this::failWater);
        int count = draw.getAsInt();
        if (!captured && captureHostDepth == null) return count;
        try {
            if (target.equals(currentCompositeTarget(game.getFramebuffer()))) {
                if (captureHostDepth != null) composite.captureAfterTranslucent(captureHostDepth);
                waterComposited = composite.drawWater(target, interop.getTexture(), interop.getDepthTexture(),
                        mask, camera.parameters(), waterDaylight(game), number(Option.WATER_SCATTERING) / 100f)
                        && composite.matchedWater();
            }
        } catch (RuntimeException | LinkageError error) {
            failWater(error);
        }
        return count;
    }

    private float waterDaylight(Minecraft game) {
        if (game.theWorld.provider.hasNoSky) return 0f;
        return Math.min(1f, Math.max(0f, sunY) * 2f) * cameraSkylight(game)
                * (1f - 0.45f * game.theWorld.getRainStrength(1f));
    }

    private float cameraSkylight(Minecraft game) {
        return game.theWorld.getSavedLightValue(EnumSkyBlock.Sky, MathHelper.floor_double(camera.eyeX()),
                MathHelper.floor_double(camera.eyeY()), MathHelper.floor_double(camera.eyeZ())) / 15f;
    }

    private void updateMachineBloom(Minecraft game) {
        boolean lowLight = terrain.indicatorCount() != 0 && Math.max(0f, sunY) * cameraSkylight(game) < 0.14f;
        if (lowLight && roomBloomBaseline == null) {
            roomBloomBaseline = new String[] {
                    api.getConfigVariableResolved("rtx.bloom.luminanceThreshold"),
                    api.getConfigVariableResolved("rtx.bloom.burnIntensity"),
                    api.getConfigVariableResolved("rtx.bloom.steps")
            };
            api.setConfigVariable("rtx.bloom.luminanceThreshold", "4.0");
            api.setConfigVariable("rtx.bloom.burnIntensity", "0.34");
            api.setConfigVariable("rtx.bloom.steps", "5");
        } else if (!lowLight) restoreMachineBloom();
    }

    private void restoreMachineBloom() {
        var baseline = roomBloomBaseline;
        if (baseline == null) return;
        SceneCleanup.runAll(
                () -> api.setConfigVariable("rtx.bloom.luminanceThreshold", baseline[0]),
                () -> api.setConfigVariable("rtx.bloom.burnIntensity", baseline[1]),
                () -> api.setConfigVariable("rtx.bloom.steps", baseline[2]));
        roomBloomBaseline = null;
    }

    private void prepareAerialPerspective(Minecraft game, float partialTicks) {
        var viewer = game.renderViewEntity;
        if (atmosphere == null || !supportsAtmosphere(game) || viewer.isInsideOfMaterial(Material.water)
                || viewer.isInsideOfMaterial(Material.lava)) {
            composite.setAerialPerspective(camera.parameters(), 0, 0f);
            return;
        }
        float skylight = cameraSkylight(game);
        float rain = game.theWorld.getRainStrength(partialTicks);
        float distanceScale = (float) Math.sqrt(12.0 / Math.max(4, game.gameSettings.renderDistanceChunks));
        float density = (0.0028f + 0.0028f * rain) * distanceScale * skylight * skylight * number(Option.FOG) / 100f;
        composite.setAerialPerspective(camera.parameters(), atmosphere.lightingTexture(), density);
    }

    boolean acceptsWaterCapture() { return !waterFailed; }

    boolean acceptsDeferredTranslucency() { return !deferredTranslucencyFailed; }

    boolean acceptsClearGlassCapture() { return !clearGlassCaptureFailed; }

    void failClearGlassCapture(Throwable error) {
        clearGlassCaptureFailed = true;
        RemixClient.LOG.warn("RTX Remix cannot classify Angelica clear glass. Keeping the captured cutout geometry.", error);
    }

    void failWater(Throwable error) {
        waterFailed = true;
        RemixClient.LOG.warn("RTX Remix translucency unavailable. Keeping rasterized water.", error);
    }

    void failDeferredTranslucency(Throwable error) {
        deferredTranslucencyFailed = true;
        RemixClient.LOG.warn("RTX Remix cannot composite the physical translucent terrain this session.", error);
    }

    private void acquireInterop(InteropInfo frame) {
        interop.recreateImagesIf(frame);
        interop.waitForVk(frame);
        outputWidth = frame.width;
        outputHeight = frame.height;
        traceWidth = frame.depthWidth;
        traceHeight = frame.depthHeight;
    }

    private static boolean canPresent(Minecraft game) {
        var framebuffer = game.getFramebuffer();
        long window = SDL_GL_GetCurrentWindow();
        return framebuffer != null && framebuffer.framebufferObject > 0
                && framebuffer.framebufferWidth > 0 && framebuffer.framebufferHeight > 0
                && window != 0 && (SDL_GetWindowFlags(window) & (SDL_WINDOW_MINIMIZED | SDL_WINDOW_HIDDEN)) == 0;
    }

    private static CompositeDepthFrame.Target currentCompositeTarget(Framebuffer framebuffer) {
        return framebuffer == null ? null : TerrainComposite.currentTarget(framebuffer.framebufferObject,
                framebuffer.framebufferWidth, framebuffer.framebufferHeight);
    }

    void finishWorldFrame(boolean completed) {
        try {
            if (completed && hasHandBackground()) submitCapturedScene(true);
        } finally {
            maxNativeSubmitsPerWorldFrame = Math.max(maxNativeSubmitsPerWorldFrame, worldFrame.nativeSubmitsThisWorldFrame());
            resetForgeDirectWorld();
            chestCaptureReady = false;
            if (SAME_FRAME_SCENE) {
                composite.discardLateRasterCheckpoint();
                clearDeferredTranslucency();
                entityCaptureReady = false;
                chests.discardCapture();
                worldEntities.discardCapture();
            }
            worldFrame.endWorld();
        }
    }

    void beforeWindowChange() {
        if (forgeDirectWorldActive) {
            abortForgeDirectWorld("window changed");
        } else {
            resetForgeDirectWorld();
        }
        graphicsTransitionFrames = Math.max(graphicsTransitionFrames, 6);
        composite.discardTerrainPreview();
        if (SAME_FRAME_SCENE) {
            worldFrame.invalidate();
            composite.discardLateRasterCheckpoint();
        }
        if (worldFrame.hasPendingNativeFrame() && SDL_GL_GetCurrentWindow() != 0) {
            if (DIAGNOSTICS) RemixClient.LOG.info("RTX Remix released the pending frame before changing the window.");
            worldFrame.discardPendingFrame();
        }
    }

    void presentFrame(Minecraft game) {
        if (!nativePresent) return;
        var framebuffer = game.getFramebuffer();
        worldFrame.presentWindow(canPresent(game), () -> interop.copyFromFramebuffer(framebuffer.framebufferObject,
                framebuffer.framebufferWidth, framebuffer.framebufferHeight));
    }

    private void presentNativeFrame(boolean interopAcquired, boolean showWindow) {
        if (interopAcquired) {
            if (FORGE_OPAQUE_COLOR && !nativePresent && !forgeOpaqueColorFailed && !RemixClient.angelicaLoaded()) {
                try {
                    interop.markColorUnwritten();
                } catch (RuntimeException | LinkageError error) {
                    forgeOpaqueColorFailed = true;
                    RemixClient.LOG.warn("RTX Remix could not mark Forge's previous shared frame. Keeping the host terrain.", error);
                }
            }
            interop.signalDone();
        }
        boolean swapchain = interopAcquired && (showWindow || offscreenResizePending);
        present.skipVulkanSwapchain = swapchain ? 0 : 1;
        present.interopFlipY = showWindow ? 1 : 0;
        present.clientDoneSemaphore_ValueToWait = interopAcquired ? interop.getClientDoneSemaphoreValue() : 0;
        // Remix's Vulkan child and SDL's parent must process window changes on the same thread.
        if (nativePresent) MainThreadExec.runOnMainThread(() -> api.present(present));
        else api.present(present);
        if (swapchain) offscreenResizePending = false;
    }

    private void logFrame(InteropInfo frame) {
        var params = camera.parameters();
        try (var stack = MemoryStack.stackPush()) {
            var depth = stack.mallocFloat(3);
            for (int i = 0; i < depth.capacity(); i++) {
                var value = stack.mallocFloat(1);
                glGetTextureSubImage(interop.getDepthTexture(), 0, (i + 1) * frame.depthWidth / 4,
                        frame.depthHeight / 2, 0, 1, 1, 1, GL_RED, GL_FLOAT, value);
                depth.put(i, value.get(0));
            }
            RemixClient.LOG.info("RTX diagnostic: tracing={} timeline={} depth=[{},{},{}]",
                    api.getConfigVariableResolved("rtx.enableRaytracing"), frame.dxvkDoneSemaphore_ValueToWait,
                    depth.get(0), depth.get(1), depth.get(2));
            RemixClient.LOG.info("RTX diagnostic: camera=({},{},{}) forward=({},{},{}) fov/aspect={}/{} clip={}/{}",
                    params.position.x, params.position.y, params.position.z, params.forward.x, params.forward.y,
                    params.forward.z, params.fovYInDegrees, params.aspect, params.nearPlane, params.farPlane);
        }
    }

    void renderSky(Minecraft game, float partialTicks) {
        drewClouds = false;
        if (!supportsAtmosphere(game) || !composite.matchedTerrain()
                || game.renderViewEntity.isInsideOfMaterial(Material.water)
                || game.renderViewEntity.isInsideOfMaterial(Material.lava)) return;
        prepareSky(game, partialTicks);
        if (atmosphere == null || !atmosphere.canDraw()) return;
        boolean clouds = atmosphere.showingClouds();
        float opacity = clouds ? 1 : 1 - game.theWorld.getRainStrength(partialTicks);
        if (opacity <= 0f) return;
        cameraCapture.capture(skyCamera, game.renderViewEntity, partialTicks);
        horizonCamera = skyCamera;
        atmosphere.draw(skyCamera.parameters(), sunX, sunY, sunZ, opacity, game.theWorld.getMoonPhase() / 8f);
        drewClouds = clouds;
    }

    Vec3 cloudColor(Minecraft game, Vec3 color, float partialTicks) {
        if (atmosphere == null || !composite.matchedTerrain() || !supportsAtmosphere(game)) return color;
        float elevation = Math.max(0, Math.min(1, sunY));
        float sunset = Math.min(1, elevation / 0.12f) * Math.max(0, 1 - elevation / 0.60f);
        sunset *= 1 - game.theWorld.getRainStrength(partialTicks);
        if (sunset <= 0f) return color;
        return Vec3.createVectorHelper(
                Math.min(1, color.xCoord * (1 + 0.48f * sunset)),
                Math.min(1, color.yCoord * (1 + 0.26f * sunset)),
                color.zCoord * (1 - 0.12f * sunset));
    }

    void renderClouds(Minecraft game, float partialTicks, Runnable draw) {
        if (drewClouds && supportsAtmosphere(game)) return;
        if (game.theWorld.provider.getCloudRenderer() != null) {
            draw.run();
            return;
        }
        renderHorizonFog(game, partialTicks, () -> {
            draw.run();
            return 0;
        });
    }

    int renderHorizonFog(Minecraft game, float partialTicks, IntSupplier draw) {
        float opacity = skyOpacity(game, partialTicks);
        if (atmosphere != null && composite.matchedTerrain() && supportsAtmosphere(game) && opacity > 0f
                && !game.renderViewEntity.isInsideOfMaterial(Material.water)
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava)) {
            return atmosphere.withHorizonFog(horizonCamera.parameters(), opacity, draw);
        }
        return draw.getAsInt();
    }

    private float skyOpacity(Minecraft game, float partialTicks) {
        float daylight = Math.max(0, Math.min(1, (sunY + 0.07f) / 0.15f));
        return daylight * (1 - game.theWorld.getRainStrength(partialTicks));
    }

    private void submitSky(Minecraft game, float partialTicks) {
        if (game.theWorld.provider.hasNoSky) return;
        prepareSky(game, partialTicks);
        directionalLights.draw(directLight);
        skyDome.draw();
        submitCloudShadows(game, partialTicks);
    }

    private void submitCloudShadows(Minecraft game, float partialTicks) {
        if (cloudShadowsFailed) return;
        try {
            if (!enabled(Option.CLOUD_SHADOWS) || sunY < CloudShadows.MIN_SUN_HEIGHT
                    || atmosphere == null || !atmosphere.showingClouds()
                    || lastCloudFrame == null || !game.gameSettings.shouldRenderClouds() || !supportsAtmosphere(game)) {
                cloudShadows.clear();
                return;
            }
            cloudShadows.draw(camera.eyeX(), camera.eyeY(), camera.eyeZ(), camera.originX(), camera.originZ(),
                    sunX, sunY, sunZ, game.theWorld.getTotalWorldTime() + (double) partialTicks,
                    lastCloudFrame.weather(sunY), game.gameSettings.renderDistanceChunks);
        } catch (RuntimeException | LinkageError error) {
            cloudShadowsFailed = true;
            try {
                cloudShadows.close();
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            RemixClient.LOG.warn("RTX Remix cloud shadow meshes unavailable. Keeping sky clouds enabled.", error);
        }
    }

    private void prepareSky(Minecraft game, float partialTicks) {
        var world = game.theWorld;
        boolean atmospheric = supportsAtmosphere(game) && !atmosphereFailed;
        boolean refreshFallbackDome = false;
        if (atmospheric && atmosphere != null) {
            try {
                var data = atmosphere.pollDome();
                if (data != null) {
                    uploadAtmosphere(data);
                }
            } catch (RuntimeException | LinkageError error) {
                failAtmosphere(error);
                atmospheric = false;
                refreshFallbackDome = true;
            }
        }
        int dayTicks = Math.floorMod(world.getWorldTime(), 24000);
        double liveAngle = world.provider.calculateCelestialAngle(dayTicks, 0) * 2 * Math.PI;
        double tilt = atmospheric ? OVERWORLD_SUN_PATH_TILT : 0;
        float liveSunY = (float) (Math.cos(liveAngle) * Math.cos(tilt));
        int directInterval = directLightInterval(atmospheric, liveSunY);
        int rain = Math.round(world.getRainStrength(partialTicks) * 20);
        float clear = 1f - 0.8f * rain / 20f;
        boolean changed = directLight == null || rainStep != rain
                || shouldAdvanceSkyStep(sunStep, dayTicks, directInterval);
        if (changed) {
            int step = dayTicks;
            double angle = world.provider.calculateCelestialAngle(step, 0) * 2 * Math.PI;
            double altitude = Math.cos(angle);
            sunX = -(float) Math.sin(angle);
            sunY = (float) (altitude * Math.cos(tilt));
            sunZ = (float) (altitude * Math.sin(tilt));
            boolean day = sunY >= 0f;
            var direction = new LightInfoDistantEXT();
            direction.direction.x = day ? -sunX : sunX;
            direction.direction.y = -Math.abs(sunY);
            direction.direction.z = day ? -sunZ : sunZ;
            direction.angularDiameterDegrees = atmospheric && day ? number(Option.SUN_SOFTNESS) : 0.53f;
            var light = LightInfo.builder().distantExt(direction);
            if (day) {
                // Apply the same direct-light transmittance as the upstream sky renderer.
                double zenith = Math.toDegrees(Math.acos(Math.min(1, sunY)));
                double airMass = 1 / (sunY + 0.15 * Math.pow(93.885 - zenith, -1.253));
                float radiance = SUN_RADIANCE * clear * number(Option.SUN_STRENGTH) / 100f;
                if (atmospheric) radiance *= twilightFade(sunY, 0.04f);
                float red = (float) (radiance * Math.exp(-0.225 * airMass));
                float green = (float) (radiance * Math.exp(-0.420 * airMass));
                float blue = (float) (radiance * Math.exp(-0.660 * airMass));
                // White balance the high sun while retaining warm light near the horizon.
                // Preserve photometric luminance so exposure and highlight detail stay stable.
                float highSun = Math.max(0f, Math.min(1f, (sunY - 0.28f) / 0.46f));
                float balance = 0.62f * highSun * highSun * (3f - 2f * highSun);
                float neutral = 0.2126f * red + 0.7152f * green + 0.0722f * blue;
                light.radiance(red + (neutral - red) * balance, green + (neutral - green) * balance,
                        blue + (neutral - blue) * balance);
            } else {
                float moon = atmospheric ? clear * twilightFade(-sunY, 0.08f) : clear;
                light.radiance(0.12f * moon, 0.108f * moon, 0.132f * moon);
            }
            directionalLights.update(DirectionalLight.CELESTIAL, light.build());
            directLight = DirectionalLight.CELESTIAL;
            sunStep = step;
            rainStep = rain;
        }
        if (atmospheric) updateAtmosphere(game, partialTicks, clear, dayTicks, liveSunY);
        else if (changed || refreshFallbackDome) refreshSkyDome(game, partialTicks);
    }

    static int directLightInterval(boolean atmospheric, float sunY) {
        if (!atmospheric) return CLOUD_DOME_TICKS;
        float absY = Math.abs(sunY);
        if (absY < TWILIGHT_SUN_Y_LIMIT) return TWILIGHT_DIRECT_TICKS;
        if (absY < GOLDEN_HOUR_SUN_Y_LIMIT) return GOLDEN_HOUR_DIRECT_TICKS;
        return DAY_DIRECT_TICKS;
    }

    static int clearDomeInterval(float sunY) {
        return Math.abs(sunY) < TWILIGHT_SUN_Y_LIMIT ? TWILIGHT_CLEAR_DOME_TICKS : DAY_CLEAR_DOME_TICKS;
    }

    static boolean shouldAdvanceSkyStep(int previousStep, int dayTicks, int interval) {
        if (previousStep < 0 || previousStep >= 24000) return true;
        int forward = Math.floorMod(dayTicks - previousStep, 24000);
        return forward >= interval;
    }

    static float atmosphereDomeStrength(float sunY, float skyFillPercent) {
        // The visible sky keeps its own exposure. SKY_FILL adjusts only the environment
        // texture used for lighting, retaining the base sky when additional fill is off.
        float dusk = twilightFade(-sunY, 0.15f);
        float strength = DAY_DOME_STRENGTH + (NIGHT_DOME_STRENGTH - DAY_DOME_STRENGTH) * dusk;
        return ATMOSPHERE_DOME_RADIANCE_SCALE
                + (strength - ATMOSPHERE_DOME_RADIANCE_SCALE) * (skyFillPercent / 300f);
    }

    private static float twilightFade(float elevation, float range) {
        float t = Math.max(0f, Math.min(1f, elevation / range));
        return t * t * (3f - 2f * t);
    }

    private static boolean supportsAtmosphere(Minecraft game) {
        var provider = game.theWorld.provider;
        return provider.dimensionId == 0 && !provider.hasNoSky && provider.isSurfaceWorld()
                && provider.getSkyRenderer() == null;
    }

    private void updateAtmosphere(Minecraft game, float partialTicks, float clear, int dayTicks, float liveSunY) {
        var world = game.theWorld;
        boolean clouds = enabled(Option.VOLUME_CLOUDS) && game.gameSettings.shouldRenderClouds()
                && world.provider.getCloudRenderer() == null;
        // Cloud motion uses elapsed world time. When cloud shadows are off, moving cloud texels
        // stay in the visible sky and cannot change the dome or the upper-hemisphere fill used for lighting.
        boolean cloudsLightScene = clouds && enabled(Option.CLOUD_SHADOWS);
        int interval = cloudsLightScene ? CLOUD_DOME_TICKS : clearDomeInterval(liveSunY);
        int lightingStep = dayTicks;
        long tick = Math.floorDiv(world.getTotalWorldTime(), CLOUD_DOME_TICKS);
        var viewer = game.renderViewEntity;
        boolean moved = lastCloudFrame != null && (Math.abs(lastCloudFrame.x() - viewer.posX) >= 32
                || Math.abs(lastCloudFrame.z() - viewer.posZ) >= 32 || Math.abs(lastCloudFrame.y() - viewer.posY) >= 32);
        boolean lightingChanged = atmosphereRainStep != rainStep
                || atmosphere == null || !atmosphere.canDraw() || cloudsLightScene != atmosphereCloudLighting
                || shouldAdvanceSkyStep(atmosphereSunStep, dayTicks, interval);
        boolean refreshClouds = clouds && (lastCloudFrame == null || tick != atmosphereTick || moved
                || atmosphere == null || atmosphere.cloudNoiseReadyForFirstDome() || (cloudsLightScene && lightingChanged));
        if (!lightingChanged && !refreshClouds && clouds == (lastCloudFrame != null)) return;
        try {
            if (atmosphere == null) atmosphere = new SkyAtmosphere();
            var frame = !clouds ? null : refreshClouds
                    ? new SkyCloudDome.Frame(viewer.posX, viewer.posY, viewer.posZ, tick * CLOUD_DOME_TICKS,
                            world.getRainStrength(partialTicks), world.getWeightedThunderStrength(partialTicks))
                    : lastCloudFrame;
            int effectiveStep = lightingChanged ? lightingStep
                    : (atmosphereSunStep >= 0 && atmosphereSunStep < 24000 ? atmosphereSunStep : lightingStep);
            double angle = world.provider.calculateCelestialAngle(effectiveStep, 0) * 2 * Math.PI;
            double altitude = Math.cos(angle);
            float domeSunY = (float) (altitude * Math.cos(OVERWORLD_SUN_PATH_TILT));
            if (atmosphere.generate(-(float) Math.sin(angle), domeSunY,
                    (float) (altitude * Math.sin(OVERWORLD_SUN_PATH_TILT)), 18f * clear, 0.16f * clear, frame,
                    refreshClouds, cloudsLightScene, lightingChanged || (refreshClouds && cloudsLightScene),
                    atmosphereDomeStrength(domeSunY, number(Option.SKY_FILL)) / ATMOSPHERE_DOME_RADIANCE_SCALE)) {
                atmosphereTick = tick;
                if (lightingChanged || atmosphereSunStep < 0) {
                    atmosphereSunStep = effectiveStep;
                }
                atmosphereRainStep = rainStep;
                atmosphereCloudLighting = cloudsLightScene;
                lastCloudFrame = frame;
            }
        } catch (RuntimeException | LinkageError error) {
            failAtmosphere(error);
            refreshSkyDome(game, partialTicks);
        }
    }

    private void uploadAtmosphere(ByteBuffer data) {
        if (skyDome.upload(ATMOSPHERE_DOME, ATMOSPHERE_DOME_RADIANCE_SCALE, data)) {
            RemixClient.LOG.info("RTX Remix initialized atmospheric sky and environment lighting.");
        }
    }

    private void failAtmosphere(Throwable error) {
        atmosphereFailed = true;
        if (atmosphere != null) atmosphere.close();
        atmosphere = null;
        RemixClient.LOG.warn("RTX Remix atmosphere unavailable. Using dimension sky lighting.", error);
    }

    private void refreshSkyDome(Minecraft game, float partialTicks) {
        var color = game.theWorld.getSkyColor(game.renderViewEntity, partialTicks);
        int width = DIMENSION_DOME.width(), height = DIMENSION_DOME.height();
        try (var stack = MemoryStack.stackPush()) {
            var image = stack.malloc(width * height * 4 * Float.BYTES);
            for (int y = 0; y < height; y++) {
                float hemisphere = (float) Math.max(0.08, 0.25 + 0.75 * Math.cos(Math.PI * (y + 0.5) / height));
                for (int x = 0; x < width; x++) {
                    image.putFloat((float) Math.pow(color.xCoord, 2.2) * hemisphere * 0.7f);
                    image.putFloat((float) Math.pow(color.yCoord, 2.2) * hemisphere * 0.7f);
                    image.putFloat((float) Math.pow(color.zCoord, 2.2) * hemisphere * 0.7f);
                    image.putFloat(1f);
                }
            }
            image.flip();
            skyDome.upload(DIMENSION_DOME, 1f, image);
        }
    }

    private enum DirectionalLight { CELESTIAL }

    void clearWorld() {
        scene.clearWorld(this, false);
    }

    void suspend() {
        suspendFrameGeneration();
        scene.clearWorld(this, true);
    }

    @Override
    public void finishPendingFrame() {
        worldFrame.discardPendingFrame();
    }

    @Override
    public void clearSpecialEntityPlacements() { chests.clearWorld(); }

    @Override
    public void releaseEntityTextures() {
        angelicaTemplates = null;
        SceneCleanup.runAll(chests::releaseTextures, () -> { if (worldEntities != null) worldEntities.releaseTextures(); });
    }
    @Override public void resetTerrainState() { terrain.resetHostState(); }
    @Override public void releaseBlockAtlas() { terrain.releaseAtlas(); }
    @Override public void releaseWaterMaterials() { terrain.releaseWaterMaterials(); }
    @Override public void closeTerrainHostResources() { terrain.closeHostResources(); }
    @Override public void clearCloudShadows() { cloudShadows.clear(); }
    @Override public void closeCloudShadows() { cloudShadows.close(); }

    @Override
    public void resetSkyLightState() {
        directLight = null;
    }

    @Override
    public void resetWorldState() {
        forgeDirectEntities.resetUnsupported();
        camera.resetOrigin();
        skyCamera.resetOrigin();
        horizonCamera = camera;
        drewClouds = false;
        lastCloudFrame = null;
        atmosphereTick = Long.MIN_VALUE;
        atmosphereCloudLighting = false;
        atmosphereSunStep = Integer.MIN_VALUE;
        atmosphereRainStep = Integer.MIN_VALUE;
        sunStep = Integer.MIN_VALUE;
        sunX = sunY = sunZ = 0;
        SceneCleanup.runAll(this::restoreMachineBloom,
                () -> { if (atmosphere != null) atmosphere.resetDome(); }, this::resetWorldCoverage);
    }

    @Override
    public void resetWorldCoverage() {
        compositedFrames = 0;
        primaryTerrainFrames = 0;
        forgeOpaqueColorFrames = 0;
        forgeDirectSameFrameFallbacks = 0;
        maxNativeSubmitsPerWorldFrame = 0;
        forgeOpaqueColorStatus = "waiting for opaque pass";
        sameFrameComposites = 0;
        deferredWaterFrames = 0;
        deferredGlassFrames = 0;
        clearGlassFrames = 0;
        checkedTranslucentSections = 0;
        unresolvedTranslucentSections = 0;
        composite.discardTerrainPreview();
        lateRasterComposites = 0;
        tessellatorHandoffs = tessellatorReplays = 0;
        waterComposited = false;
        chestCaptureReady = false;
        chestParts = 0;
        entityCaptureReady = false;
        entityParts = 0;
        composite.resetCoverage();
    }

    void atlasRestitched() {
        forgeDirectEntities.resetUnsupported();
        scene.reloadResources(this);
    }

    void itemAtlasRestitched() {
        forgeDirectEntities.resetUnsupported();
        if (worldEntities == null || !worldEntities.usesItemAtlas()) return;
        scene.reloadEntityResources(this);
        chestCaptureReady = entityCaptureReady = false;
        chestParts = entityParts = 0;
    }

    void setGraphicsPreset(int preset) {
        graphicsTransitionFrames = Math.max(graphicsTransitionFrames, 6);
        api.setConfigVariable("rtx.graphicsPreset", Integer.toString(preset));
    }

    void queueGraphicsSettings(Map<GraphicsSettings.Option, String> values) {
        var updated = new EnumMap<GraphicsSettings.Option, String>(GraphicsSettings.Option.class);
        updated.putAll(values);
        for (var option : Option.values()) {
            if (!option.local()) continue;
            String previous = localGraphics.getOrDefault(option, option.defaultValue);
            String value = updated.getOrDefault(option, option.defaultValue);
            updated.remove(option);
            if (!previous.equals(value)) {
                localGraphics.put(option, value);
                if (option == Option.SKY_FILL) atmosphereSunStep = Integer.MIN_VALUE;
                if (option == Option.SUN_STRENGTH || option == Option.SUN_SOFTNESS) sunStep = Integer.MIN_VALUE;
            }
        }
        for (var option : List.of(GraphicsSettings.Option.LOW_LIGHT_EV, GraphicsSettings.Option.SATURATION,
                GraphicsSettings.Option.SHADOW_TONE)) {
            updated.putIfAbsent(option, option.defaultValue);
        }
        if (pendingGraphics.equals(updated)) return;
        pendingGraphics = Map.copyOf(updated);
        graphicsTransitionFrames = Math.max(graphicsTransitionFrames, 6);
        framesWaitingForPreset = 0;
        framesWaitingForFrameGeneration = 0;
        framesWaitingForBounceLimit = 0;
    }

    boolean usesNativePresentation() {
        return nativePresent;
    }

    private void suspendFrameGeneration() {
        if (nativePresent) api.setConfigVariable(GraphicsSettings.DLFG_ENABLE, "False");
    }

    private void applyGraphicsSettings() {
        if (pendingGraphics.isEmpty()) return;
        var presetOption = GraphicsSettings.Option.PRESET;
        var frameGeneration = GraphicsSettings.Option.FRAME_GENERATION;
        var pathBounces = GraphicsSettings.Option.INDIRECT_BOUNCES;
        String preset = pendingGraphics.get(presetOption);
        try {
            if (preset != null && framesWaitingForPreset == 0 && !preset.equals(graphicsValue(presetOption))) {
                api.setConfigVariable(presetOption.key, preset);
                framesWaitingForPreset++;
                return;
            }
            if ("4".equals(preset) && !preset.equals(graphicsValue(presetOption))) {
                framesWaitingForPreset++;
                if (framesWaitingForPreset >= 120) {
                    throw new IllegalStateException("RTX Remix did not enter the custom graphics preset");
                }
                return;
            }
            String multiplier = "4".equals(preset)
                    ? pendingGraphics.getOrDefault(frameGeneration, frameGeneration.defaultValue)
                    : frameGeneration.defaultValue;
            if (!canApplyFrameGeneration(multiplier)) return;
            String bounceLimit = pendingGraphics.get(pathBounces);
            if (bounceLimit != null && !awaitBounceLimit(bounceLimit)) return;
            if ("4".equals(preset)) api.setConfigVariable("rtx.dlssPreset", "2");
            for (var option : GraphicsSettings.Option.values()) {
                String value = pendingGraphics.get(option);
                if (option != presetOption && option != frameGeneration && option != pathBounces && value != null) {
                    api.setConfigVariable(option.key, value);
                    if (option == GraphicsSettings.Option.SATURATION) {
                        api.setConfigVariable("rtx.tonemap.colorGradingEnabled", value.equals("1") ? "False" : "True");
                    }
                }
            }
            if (bounceLimit != null) api.setConfigVariable(GraphicsSettings.MIN_INDIRECT_BOUNCES, "3");
            if (nativePresent) {
                if ("0".equals(multiplier)) {
                    suspendFrameGeneration();
                } else {
                    api.setConfigVariable(GraphicsSettings.DLFG_INTERPOLATED_FRAMES, interpolatedFrames(multiplier));
                    api.setConfigVariable(GraphicsSettings.DLFG_ENABLE, "True");
                }
            }
            pendingGraphics = Map.of();
        } catch (RuntimeException | LinkageError error) {
            pendingGraphics = Map.of();
            RemixClient.LOG.warn("Unable to apply saved RTX Remix graphics settings.", error);
        }
    }

    private boolean awaitBounceLimit(String limit) {
        var option = GraphicsSettings.Option.INDIRECT_BOUNCES;
        if (framesWaitingForBounceLimit++ == 0) api.setConfigVariable(option.key, limit);
        // Remix constrains the minimum to the resolved maximum, which updates at a frame boundary.
        if (limit.equals(graphicsValue(option))) return true;
        if (framesWaitingForBounceLimit >= 120) {
            throw new IllegalStateException("RTX Remix did not apply the indirect bounce limit");
        }
        return false;
    }

    private boolean canApplyFrameGeneration(String multiplier) {
        if (!nativePresent || "0".equals(multiplier) || !frameGenerationEnabled()
                || interpolatedFrames(multiplier).equals(api.getConfigVariableResolved(GraphicsSettings.DLFG_INTERPOLATED_FRAMES))) {
            return true;
        }
        // Let the runtime retire its existing presentation queue before changing its size.
        if (++framesWaitingForFrameGeneration == 1) suspendFrameGeneration();
        if (framesWaitingForFrameGeneration >= 120) {
            throw new IllegalStateException("RTX Remix did not suspend frame generation before switching modes");
        }
        return false;
    }

    private boolean frameGenerationEnabled() {
        return Boolean.parseBoolean(api.getConfigVariableResolved(GraphicsSettings.DLFG_ENABLE));
    }

    private static String interpolatedFrames(String multiplier) {
        return Integer.toString(Integer.parseInt(multiplier) - 1);
    }

    private boolean enabled(Option option) { return Boolean.parseBoolean(localGraphics.getOrDefault(option, option.defaultValue)); }

    private float number(Option option) { return Float.parseFloat(localGraphics.getOrDefault(option, option.defaultValue)); }

    String graphicsValue(GraphicsSettings.Option option) {
        if (option.local()) return localGraphics.getOrDefault(option, option.defaultValue);
        if (option == GraphicsSettings.Option.FRAME_GENERATION) {
            return nativePresent && frameGenerationEnabled()
                    ? Integer.toString(1 + Integer.parseInt(api.getConfigVariableResolved(GraphicsSettings.DLFG_INTERPOLATED_FRAMES)))
                    : "0";
        }
        return api.getConfigVariableResolved(option.key);
    }

    String graphicsResolution(int gameWidth, int gameHeight) {
        String gameSize = "MC " + gameWidth + "×" + gameHeight;
        if (outputWidth <= 0) return gameSize;
        String sizes = "RTX " + traceWidth + "×" + traceHeight + " → " + outputWidth + "×" + outputHeight;
        return outputWidth == gameWidth && outputHeight == gameHeight ? sizes : sizes + " → " + gameSize;
    }

    String graphicsStatus() {
        return "Graphics preset " + switch (api.getConfigVariableResolved("rtx.graphicsPreset")) {
            case "0" -> "ultra";
            case "1" -> "high";
            case "2" -> "medium";
            case "3" -> "low";
            case "4" -> "custom";
            default -> "auto";
        } + ", " + switch (api.getConfigVariableResolved("rtx.upscalerType")) {
            case "1" -> switch (graphicsValue(GraphicsSettings.Option.DLSS_MODE)) {
                case "0" -> "DLSS ultra performance";
                case "1" -> "DLSS performance";
                case "2" -> "DLSS balanced";
                case "3" -> "DLSS quality";
                case "5" -> "DLAA";
                default -> "DLSS auto";
            };
            case "2" -> "NIS";
            case "3" -> "TAA-U";
            case "4" -> "XeSS";
            default -> "native resolution";
        } + (nativePresent ? ", Vulkan presentation" : "");
    }

    String status() {
        return terrain.status() + ", " + compositedFrames + " submitted frames, "
                + (PRIMARY_SCENE ? primaryTerrainFrames + " RTX primary terrain frames, " : "")
                + (FORGE_OPAQUE_COLOR ? forgeOpaqueColorFrames + " Forge opaque layer skips (" + forgeOpaqueColorStatus + "), " : "")
                + (composite.matchedTerrain() ? "ray-traced terrain visible" : "waiting for matching terrain pixels")
                + (waterComposited && !waterFailed ? ", refractive water visible" : "")
                + (cloudShadows.submittedTiles() > 0 ? ", " + cloudShadows.submittedTiles() + " cloud shadow tiles" : "")
                + (chestParts == 0 ? "" : composite.matchedChest() ? ", ray-traced chest visible"
                        : ", " + chestParts + " chest model parts submitted")
                + (worldEntities == null ? "" : entityCaptureFailed ? ", world entity capture unavailable"
                        : ", " + entityParts + " world entity parts submitted"
                                + (RemixClient.angelicaLoaded() && entityParts > 0 ? ", "
                                        + worldEntities.cachedTesrParts() + " cached TESR parts, "
                                        + worldEntities.instancedTemplateParts() + " instanced template parts" : "")
                                + (SAME_FRAME_SCENE && entityParts > 0 ? ", " + worldEntities.blendedParts()
                                        + " blended entity parts" : "")
                                + (CAPTURE_FIRST_PERSON ? ", " + worldEntities.viewModelParts() + " first-person parts" : ""))
                + (SAME_FRAME_SCENE ? ", " + sameFrameComposites + " same-frame scene composites, "
                        + lateRasterComposites + " late raster composites, "
                        + deferredWaterFrames + " deferred water composites"
                        + (checkedTranslucentSections == 0 ? ", translucent pass " + translucentPassStatus : ", " + unresolvedTranslucentSections
                                + "/" + checkedTranslucentSections + " translucent sections pending or host-only")
                        + (RemixClient.wantsPhysicalGlass() ? ", " + deferredGlassFrames + " stained glass/ice composites, "
                                + clearGlassFrames + " clear glass composites" : "") : "")
                + (tessellatorColor == null ? "" : ", " + tessellatorHandoffs + " Tessellator color handoffs, "
                        + tessellatorReplays + " raster replays")
                + (compositedFrames == 0 ? "" : ", RTX color " + outputWidth + "x" + outputHeight
                        + ", primary depth " + traceWidth + "x" + traceHeight);
    }

    @Override
    public void close() {
        scene.close(this);
    }

    @Override
    public void closeHostResources() {
        SceneCleanup.runAll(quadIndices::close, this::restoreMachineBloom,
                () -> { if (tessellatorColor != null) tessellatorColor.close(); },
                () -> { if (specialMask != null) specialMask.close(); },
                () -> { if (fallbackTranslucencyMask != null) fallbackTranslucencyMask.close(); },
                () -> { if (machineMask != null) machineMask.close(); },
                () -> { if (leafMask != null) leafMask.close(); },
                () -> { if (atmosphere != null) atmosphere.close(); },
                composite::close, interop::destroy,
                // Offscreen runtime shutdown can block; its hidden window follows the process lifetime.
                () -> { if (nativePresent) MainThreadExec.runOnMainThread(api::shutdown); });
    }
}
