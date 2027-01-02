package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.client.FramePathStats.Early;
import com.nvidia.rtxremix.gtnh.client.FramePathStats.Opaque;

import com.gtnewhorizons.angelica.glsm.GLSMBlend;
import com.gtnewhorizons.angelica.glsm.GLSMEnable;
import com.gtnewhorizons.angelica.glsm.GLSMQueries;
import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.ErrorCode;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoDistantEXT;
import com.nvidia.rtxremix.LightInfoRectEXT;
import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.PresentInfo;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.StartupInfo;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.core.CameraEffectsSettings;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.ChunkManager;
import com.nvidia.rtxremix.core.CrashReportTags;
import com.nvidia.rtxremix.core.DimensionSkyProfile;
import com.nvidia.rtxremix.core.FrameGenPacing;
import com.nvidia.rtxremix.core.GtswnBatchCommitter;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.BatchKind;
import com.nvidia.rtxremix.core.HeldLightPolicy;
import com.nvidia.rtxremix.core.JoinBurstHold;
import com.nvidia.rtxremix.core.PresentWaitPolicy;
import com.nvidia.rtxremix.core.VolumetricQualitySettings;
import com.nvidia.rtxremix.core.WetSurfaceMath;
import com.nvidia.rtxremix.core.RemixBlockOutlinePass;
import com.nvidia.rtxremix.core.RemixDomeLight;
import com.nvidia.rtxremix.core.RemixDomeLight.ImageLayout;
import com.nvidia.rtxremix.core.RenderOrigin;
import com.nvidia.rtxremix.core.RendererFrameCoordinator;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.core.RendererFrameCoordinator.LatePass;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.QuadIndexBuffer;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.core.SunShafts;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.UnfocusedFrameratePolicy;
import com.nvidia.rtxremix.gtnh.RemixGtnhMod;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import com.nvidia.rtxremix.gtnh.terrain.AtlasAnimations;
import com.nvidia.rtxremix.minecraft.cloud.CloudShadows;
import com.nvidia.rtxremix.minecraft.gl.GlInterop;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;
import me.eigenraven.lwjgl3ify.core.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.block.material.Material;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.ResourceLocation;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityEndPortal;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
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
    private static final double OVERWORLD_SUN_PATH_TILT = UpstreamSkyLights.SUN_PATH_ROTATION_RAD;
    static final float ATMOSPHERE_DOME_EXPOSURE = 1.0f;
    static final float DEFAULT_DAY_AMBIENT_BOOST = 0.0f;
    static final float DEFAULT_NIGHT_AMBIENT_BOOST = 2.5f;
    static final double SKY_AMBIENT_RECT_Y = 325.0;
    static final float SKY_AMBIENT_RECT_SIZE = 8000.0f;
    static final double SKY_AMBIENT_GRID = 256.0;
    private static final boolean NATIVE_RTX_SKY = RemixClient.booleanProperty("rtxremix.gtnh.nativeRtxSky", true);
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
    private final GodforgeScene godforge;
    private final ShaderVaoScene shaderVaos;
    private final WorldEntityCapture worldEntities;
    private final WorldParticleCapture worldParticles;
    private final HeldTorchEffectsPass heldTorchEffects;
    private final EndPortalPass endPortals;
    private final GtswnWirelessPass gtswnWireless;
    private final GtnhModEffectsPass modEffects;
    private final RainSurfacePass rainSurfaces;
    private final ShoreFoamPass shoreFoam;
    private final NativeWeatherPass nativeWeather;
    private final VolumetricQualitySettings volumetricQuality;
    private final CameraEffectsSettings cameraEffects;
    private final JoinBurstHold joinBurstHold = new JoinBurstHold();
    private final BenchmarkSession benchmark = new BenchmarkSession();
    private boolean rainSurfacesFailed;
    private boolean shoreFoamFailed;
    private boolean nativeWeatherFailed;
    private int nativeWeatherParticles;
    private int reapplyPostPresetFrames;
    private float lightningFlashLevel;
    private boolean lightningOvercastActive;
    private long lastLightningUpdateNanos;
    private final OffFrustumEntityPass offFrustumEntities;
    private final RenderOrigin renderOrigin;
    private final RemixBlockOutlinePass blockOutline;
    private final BlockDamageCapture blockDamage;
    private final WorldNameplatePass worldNameplates;
    private final WaterRapidParticleSpawner waterRapids = new WaterRapidParticleSpawner();
    private static final boolean DIRECT_ENTITIES = RemixClient.booleanProperty("rtxremix.gtnh.pass0Entities", true);
    private static final boolean REDUCED_PASS0 = RemixClient.booleanProperty("rtxremix.gtnh.pass0ReducedDepth", true);
    private static final boolean PROBE_EARLY_ENTITIES = Boolean.getBoolean("rtxremix.gtnh.probeEarlyEntities");
    private static final boolean TILE_BACKGROUND_CHECK = RemixClient.booleanProperty(
            "rtxremix.gtnh.opaqueTileBackground", true);
    private final EarlyEntityProbe earlyProbe = RemixClient.angelicaLoaded() && (DIRECT_ENTITIES || PROBE_EARLY_ENTITIES)
            ? new EarlyEntityProbe() : null;
    private final TessellatorColorHandoff tessellatorColor;
    private final boolean nativePresent;
    private boolean deferNativeShutdown;
    private final boolean directOutputExperiment;
    private boolean directOutputFailed;
    private final OffscreenResizeWindow resizeWindow;
    private final WorldCamera cameraCapture = new WorldCamera();
    private final SceneCamera camera = new SceneCamera();
    private final SceneCamera skyCamera = new SceneCamera();
    private SceneCamera horizonCamera = camera;
    private final PresentInfo present = new PresentInfo();
    final RocketTexturePreload rocketTextures = new RocketTexturePreload();
    private final Runnable presentCall;
    private final NativePresentTiming presentTiming;
    private final FrameGenPacing frameGenPacing = new FrameGenPacing();
    private final PresentWaitPolicy presentWaitPolicy = new PresentWaitPolicy(
            RemixClient.booleanProperty("rtxremix.gtnh.pipelinedPresent", true));
    private final byte[] fgProbeBuf = new byte[8];
    private int fgProbeCountdown;
    private boolean cachedFgEnabled;
    private FramePathStats pathStats = Boolean.getBoolean("rtxremix.gtnh.frameStats") ? new FramePathStats() : null;
    private final QuadIndexBuffer quadIndices = new QuadIndexBuffer(MemoryUtil::memAlloc, MemoryUtil::memFree);
    private final TerrainUploadArena uploadArena = new TerrainUploadArena(4 << 20, MemoryUtil::memAlloc, MemoryUtil::memFree);
    private final RendererFrameCoordinator<CompositeDepthFrame.Target> worldFrame;
    private int sunStep = Integer.MIN_VALUE;
    private int rainStep = Integer.MIN_VALUE;
    private int thunderStep = Integer.MIN_VALUE;
    private float sunX;
    private float sunY;
    private float sunZ;
    private float lastSkyAngle;
    private float lastWeatherOpacity;
    private float lastWeatherIntensity;
    private SkyAtmosphere atmosphere;
    private final SkyCelestials skyCelestials;
    private final OvercastDome overcastDome;
    private final UpstreamProfileDriver profileDriver;
    private final CloudShadows cloudShadows;
    private boolean cloudShadowsFailed;
    private boolean atmosphereFailed;
    private long atmosphereTick = Long.MIN_VALUE;
    private int atmosphereSunStep = Integer.MIN_VALUE;
    private int atmosphereRainStep = Integer.MIN_VALUE;
    private float atmosphereSunY = Float.NaN;
    private float pendingAtmosphereSunY = Float.NaN;
    private Boolean uploadedDomeDay;
    private boolean pendingDomeDay;
    private boolean sunLightActive;
    private boolean moonLightActive;
    private boolean overcastDomeActive;
    private boolean skyAmbientActive;
    private float skyAmbientX = Float.NaN;
    private float skyAmbientZ = Float.NaN;
    private float skyAmbientR = Float.NaN;
    private float skyAmbientG = Float.NaN;
    private float skyAmbientB = Float.NaN;
    private float skyAmbientVolumetricScale = Float.NaN;
    private float lastSunTintR = 1.0f;
    private float lastSunTintG = 1.0f;
    private float lastSunTintB = 1.0f;
    private SkyCloudDome.Frame lastCloudFrame;
    private final RetainedLightRegistry<DirectionalLight, LightInfo> directionalLights;
    private final RemixDomeLight skyDome;
    private final Map<Option, String> localGraphics = new EnumMap<>(Option.class);
    private boolean atmosphereCloudLighting;
    private long compositedFrames;
    private PrimaryRayQuery primaryRayQuery;
    private final ResolvedUpscaler upscaler;
    private final Path gameDirectory;
    private long primaryTerrainFrames;
    private long directOutputCandidates;
    private long directOutputHostFallbacks;
    private long pass0OutputCandidates, reducedPass0Candidates;
    private long pass0OpticsCandidates, pass0TranslucentFallbacks;
    private boolean pass0Attempted;
    private boolean submittingPass0;
    private boolean stagedEntities;
    private int stagedPlayerShadowParts;
    private boolean earlyShadowFailed;
    private boolean earlyEntityFailed;
    private long machineCandidates, conditionalLayers;
    private CompositeDepthFrame.Target pass0Target;
    private boolean pass0OwnedOptics;
    private boolean requireHostTileProof;
    private final TranslucentDrawList pass0Translucency = new TranslucentDrawList(this::warnTranslucentList);
    private List<TerrainSection.Build> pass0TranslucentBuilds = List.of();
    private boolean pass0TranslucentChecked;
    private boolean warnedTranslucentList;
    private boolean assessWaterAllowed, assessGlassAllowed;
    private boolean primaryTerrainHasOwnedOptics, primaryTerrainHasHostOptics;
    private final DistantScene distantScene;
    private boolean distantTerrain;
    private float hostFarPlane;
    private static final float DISTANT_REMIX_FAR = Math.max(512f, Math.min(8192f,
            Integer.getInteger("rtxremix.gtnh.dhFarPlane", 2048)));
    private float visibleSkyOpacity;
    private float primaryTerrainTicks = Float.NaN;
    private boolean primaryTerrainAttempted;
    private boolean primaryTerrainCovered;
    private boolean partialTerrainVisible;
    private long skippedEmptyTranslucentDraws;
    private long underwaterDepthOnlyDraws;
    private CompositeDepthFrame.Target angelicaDepthOnlyTarget;
    private boolean retainedTerrainColorForDirectOutput;
    private boolean keepBlockEntityBackground;
    private boolean keepTileModelColor;
    private boolean primaryTerrainHasOptics;
    private Predicate<TerrainSection.OpaqueCoverage> angelicaTerrainCoverage;
    private Predicate<TerrainSection.OpaqueCoverage> directTerrainCoverage;
    private Predicate<TerrainSection> angelicaTerrainRange;
    private final SectionColorCoverage sectionColorCoverage = new SectionColorCoverage();
    private long lastPartialCoverageLogNanos;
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
    private final RemixWeather weather = new RemixWeather();
    private WeatherLook weatherLook;
    private final UnderwaterLook underwaterLook;
    private boolean cameraUnderwater;
    private boolean underwaterComposited;
    private boolean chestCaptureReady;
    private boolean chestFailed;
    private int chestParts;
    private boolean godforgeCaptureReady;
    private boolean godforgeFailed;
    private int godforgeRingParts;
    private boolean shaderVaoCaptureReady;
    private boolean shaderVaoFailed;
    private int shaderVaoParts;
    private boolean modEffectsFailed;
    private int modEffectsQuads;
    private boolean entityCaptureReady;
    private boolean entityCaptureFailed;
    private boolean templateCaptureFailed;
    private AngelicaTemplateCapture angelicaTemplates;
    private int entityParts;
    private boolean particleCaptureFailed;
    private int particleParts;
    private boolean blockOutlineFailed;
    private int outlineEdges;
    private boolean blockDamageFailed;
    private int damageQuads;
    private boolean nameplateFailed;
    private int nameplateCount;
    private boolean heldTorchEffectsFailed;
    private int heldTorchEffectQuads;
    private boolean endPortalFailed;
    private int endPortalQuads;
    private int gtswnWirelessQuads;
    private boolean gtswnPass0CandidateThisFrame;
    private boolean gtswnCompositedThisFrame;
    private boolean gtswnRenderLastReached;
    private boolean gtswnReplayingHostFallback;
    private int entityDepthOnlyParts;
    private long entityDepthOnlyFrames;
    private long sameFrameComposites;
    private long lateRasterComposites;
    private long tessellatorHandoffs;
    private long tessellatorReplays;
    private boolean tessellatorHandoffFailed;
    private boolean lateRasterCheckpointFailed;
    private boolean handCheckpointFailed;
    private boolean lastNativeHandOwned;
    private String firstPersonState = "not-reached";
    private GeometryDepthMask specialMask;
    private GeometryDepthMask fallbackTranslucencyMask;
    private final List<TerrainScene.DepthGeometry> deferredWaterGeometry = new ArrayList<>();
    private final List<TerrainScene.DepthGeometry> deferredGlassGeometry = new ArrayList<>();
    private final List<TerrainScene.DepthGeometry> deferredFallbackGeometry = new ArrayList<>();
    private final List<TerrainSection.Build> unresolvedTranslucency = new ArrayList<>();
    private int checkedTranslucentSections;
    private int unresolvedTranslucentSections;
    private List<TerrainSection.Build> deferredTranslucentBuilds = List.of();
    private final TranslucentDrawList lateTranslucency = new TranslucentDrawList(this::warnTranslucentList);
    private final DeferredTranslucentPass deferredPass = new DeferredTranslucentPass();
    private boolean translucentDepthOnly;
    private String translucentPassStatus = "pass not reached";
    private long deferredWaterFrames;
    private long translucentDepthOnlyFrames;
    private long skippedTranslucentSorts;
    private long skippedOpaqueTerrainDraws;
    private long deferredGlassFrames;
    private long clearGlassFrames;
    private boolean coveredHostTranslucency;
    private boolean submittingLateScene;
    private boolean deferredTranslucencyFailed;
    private boolean hostRegionsFailed;
    private boolean clearGlassPreviewFailed;
    private boolean clearGlassCaptureFailed;
    private GeometryDepthMask machineMask;
    private final GeometryDepthMask.ShapeBatch submittedShapes = new GeometryDepthMask.ShapeBatch();
    private GeometryDepthMask leafMask;
    private GeometryDepthMask distantWaterMask;
    private boolean distantWaterFailed;
    private boolean leafMaskFailed;
    private String[] roomBloomBaseline;
    private static final boolean DIAGNOSTICS = Boolean.getBoolean("rtxremix.gtnh.diagnostics");
    private static final boolean PRIMARY_SCENE = RemixClient.primarySceneEnabled();
    private static final boolean ANGELICA_CHESTS = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.angelicaChests", PRIMARY_SCENE ? "true" : "false"));
    private static final boolean REUSE_WATER_DEPTH = Boolean.getBoolean("rtxremix.gtnh.reuseWaterPassDepth");
    private static final boolean REUSE_WATER_WITH_CLEAR_GLASS = REUSE_WATER_DEPTH
            && Boolean.getBoolean("rtxremix.gtnh.reuseWaterWithClearGlass");
    private static final boolean REUSE_GLASS_DEPTH = Boolean.getBoolean("rtxremix.gtnh.reuseGlassPassDepth");
    private static final P0FOpticsDepthPolicy.Flags OPTICS_DEPTH_FLAGS = new P0FOpticsDepthPolicy.Flags(
            REUSE_WATER_DEPTH, REUSE_WATER_WITH_CLEAR_GLASS, REUSE_GLASS_DEPTH);
    private static final boolean ANGELICA_TRANSLUCENT_DEPTH_ONLY =
            PRIMARY_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.angelicaTranslucentDepthOnly", true);
    private static final boolean ANGELICA_ENTITY_DEPTH_ONLY =
            PRIMARY_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.angelicaEntityDepthOnly", true);
    private static final boolean SKIP_TRANSLUCENT_SORT =
            PRIMARY_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.skipTranslucentSort", true);
    private static final boolean EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW =
            PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.experimentalSkipAngelicaOpaqueDraw");
    private static final boolean SEED_REMIX_DEPTH =
            PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.seedRemixDepth");
    private static final boolean DIRECT_RTX_OUTPUT =
            PRIMARY_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.directRtxOutput", true);
    private static final boolean ANGELICA_PASS0_HANDOFF = DIRECT_RTX_OUTPUT
            && RemixClient.booleanProperty("rtxremix.gtnh.angelicaPass0Handoff", true);
    private static final boolean PASS0_OWNED_OPTICS = DIRECT_RTX_OUTPUT
            && RemixClient.booleanProperty("rtxremix.gtnh.pass0OwnedOptics", true);
    private static final boolean DIRECT_OWNED_OPTICS = DIRECT_RTX_OUTPUT
            && RemixClient.booleanProperty("rtxremix.gtnh.directOwnedOptics", true);
    private static final boolean CAPTURE_FIRST_PERSON = PRIMARY_SCENE
            && RemixClient.booleanProperty("rtxremix.gtnh.captureFirstPerson", true);
    private static final boolean PASS0_HIDDEN_HAND = Boolean.getBoolean("rtxremix.gtnh.pass0HiddenHand");
    private static final boolean PASS0_PLAYER_SHADOW = PASS0_HIDDEN_HAND && CAPTURE_FIRST_PERSON
            && Boolean.getBoolean("rtxremix.gtnh.pass0PlayerShadow");
    private static final boolean NATIVE_FIRST_PERSON_HAND = CAPTURE_FIRST_PERSON
            && RemixClient.booleanProperty("rtxremix.gtnh.nativeFirstPersonHand", true);
    private static final boolean TESSELLATOR_RTX_COLOR = !PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.tessellatorRtxColor");
    private static final boolean SAME_FRAME_SCENE = TESSELLATOR_RTX_COLOR || PRIMARY_SCENE;
    private static final boolean CAPTURE_WORLD_ENTITIES = SAME_FRAME_SCENE || Boolean.getBoolean("rtxremix.gtnh.captureEntities");
    private static final boolean OFF_FRUSTUM_ENTITIES = PRIMARY_SCENE && CAPTURE_WORLD_ENTITIES
            && RemixClient.booleanProperty("rtxremix.gtnh.offFrustumEntities", true);
    private static final boolean FIRST_PERSON_PLAYER_SHADOW = PRIMARY_SCENE && CAPTURE_WORLD_ENTITIES
            && RemixClient.booleanProperty("rtxremix.gtnh.firstPersonPlayerShadow", true);
    private static final boolean NATIVE_PARTICLES = PRIMARY_SCENE
            && RemixClient.booleanProperty("rtxremix.gtnh.nativeParticles", true);
    private static final boolean NATIVE_BLOCK_OUTLINE = PRIMARY_SCENE
            && RemixClient.booleanProperty("rtxremix.gtnh.nativeBlockOutline", true);
    private static final boolean NATIVE_BLOCK_DAMAGE = PRIMARY_SCENE
            && RemixClient.booleanProperty("rtxremix.gtnh.nativeBlockDamage", true);
    private static final boolean NATIVE_NAMEPLATES = PRIMARY_SCENE
            && RemixClient.booleanProperty("rtxremix.gtnh.nativeNameplates", true);
    private static final boolean NATIVE_HELD_TORCH_EFFECTS = PRIMARY_SCENE
            && RemixClient.booleanProperty("rtxremix.gtnh.heldTorchEffects", true);
    private static final boolean NATIVE_END_PORTAL = PRIMARY_SCENE
            && RemixClient.booleanProperty("rtxremix.gtnh.nativeEndPortal", true);
    private static final boolean GODFORGE_RTX = SAME_FRAME_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.godforgeRtx", true);
    static final String DEFAULT_MIN_NVIDIA_DRIVER = "535.00";
    static final String MIN_NVIDIA_DRIVER_PROPERTY = "rtxremix.gtnh.minNvidiaDriver";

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
        RuntimeCompatibility.VerifiedRuntime verifiedRuntime = RuntimeCompatibility.verifyRuntimeDirectory(runtime);
        RemixClient.LOG.info(
                "Verified RTX Remix runtime (C API {}): dir={} d3d9='{}' d3d9Sha256={} bridgeSha256={}",
                RuntimeCompatibility.EXPECTED_CAPI_VERSION,
                verifiedRuntime.runtimeDirectory(),
                verifiedRuntime.d3d9ProductName(),
                verifiedRuntime.d3d9Sha256(),
                verifiedRuntime.bridgeSha256());
        ensureDxvkDriverOverride(gameDirectory, System.getProperty(MIN_NVIDIA_DRIVER_PROPERTY));
        String dll = verifiedRuntime.d3d9Dll().toString();
        RemixAPI.redactCommandLineOptions(dll,
                List.of("--username", "--accessToken", "--uuid", "--xuid", "--clientId", "--userProperties"));
        RemixAPI api = RemixAPI.load(dll);
        String nativePresentProp = System.getProperty("rtxremix.gtnh.nativePresent");
        boolean requestedNativePresent = shouldRequestNativePresent(nativePresentProp);
        boolean nativePresent = shouldUseNativePresent(nativePresentProp, presentHookSeen,
                Config.WINDOW_BORDERLESS_REPLACES_FULLSCREEN);
        if (requestedNativePresent && !nativePresent) {
            if (nativePresentProp != null && !nativePresentProp.isBlank()) {
                RemixClient.LOG.warn("Native Remix presentation needs the game-loop hook and LWJGL3ify borderless fullscreen.");
            } else {
                RemixClient.LOG.info("Using OpenGL window presentation (enable LWJGL3ify borderless fullscreen for Vulkan Native Present and DLSS Frame Generation).");
            }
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
            try {
                String loaderId = RemixClient.angelicaLoaded() ? "forge-angelica" : "forge";
                String tags = CrashReportTags.optionValue(RemixGtnhMod.VERSION, "1.7.10", loaderId);
                api.setConfigVariable(CrashReportTags.OPTION, tags);
                RemixClient.LOG.info("Configured RTX Remix crash report tags: {}", tags);
            } catch (RuntimeException | LinkageError ignored) {
                RemixClient.LOG.debug("Unable to set crash report tags before startup.", ignored);
            }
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

    static void ensureDxvkDriverOverride(Path gameDirectory, String configuredProperty) {
        boolean explicit = configuredProperty != null && !configuredProperty.isBlank();
        String target = explicit ? configuredProperty.trim() : DEFAULT_MIN_NVIDIA_DRIVER;
        if ("default".equalsIgnoreCase(target) || "strict".equalsIgnoreCase(target)) return;
        try {
            float parsed = Float.parseFloat(target);
            if (!Float.isFinite(parsed) || parsed < 0f) {
                RemixClient.LOG.warn("Ignoring invalid {} value '{}'.", MIN_NVIDIA_DRIVER_PROPERTY, target);
                return;
            }
        } catch (NumberFormatException error) {
            RemixClient.LOG.warn("Ignoring invalid {} value '{}'.", MIN_NVIDIA_DRIVER_PROPERTY, target);
            return;
        }
        Path dxvkConf = gameDirectory.resolve("dxvk.conf");
        try {
            if (!Files.exists(dxvkConf)) {
                Files.createDirectories(gameDirectory);
                String content = "# Managed by RTX Remix for GTNH to allow testing on older NVIDIA drivers." + System.lineSeparator()
                        + "# Override with -D" + MIN_NVIDIA_DRIVER_PROPERTY + "=<ver> (e.g. 535.00, 0.00, or default)." + System.lineSeparator()
                        + "dxvk.nvidiaMinDriver = " + target + System.lineSeparator();
                Files.writeString(dxvkConf, content, StandardCharsets.UTF_8);
                RemixClient.LOG.info("Configured dxvk.nvidiaMinDriver = {} in {}.", target, dxvkConf);
                return;
            }
            var lines = new ArrayList<>(Files.readAllLines(dxvkConf, StandardCharsets.UTF_8));
            int existingIndex = -1;
            for (int i = 0; i < lines.size(); i++) {
                String trimmed = lines.get(i).trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int eq = trimmed.indexOf('=');
                if (eq > 0 && "dxvk.nvidiaMinDriver".equals(trimmed.substring(0, eq).trim())) {
                    existingIndex = i;
                    break;
                }
            }
            if (existingIndex >= 0) {
                if (!explicit) return;
                String updated = "dxvk.nvidiaMinDriver = " + target;
                if (updated.equals(lines.get(existingIndex).trim())) return;
                lines.set(existingIndex, updated);
            } else {
                lines.add("dxvk.nvidiaMinDriver = " + target);
            }
            Files.write(dxvkConf, lines, StandardCharsets.UTF_8);
            RemixClient.LOG.info("Configured dxvk.nvidiaMinDriver = {} in {}.", target, dxvkConf);
        } catch (IOException error) {
            RemixClient.LOG.warn("Unable to write dxvk.nvidiaMinDriver override to {}.", dxvkConf, error);
        }
    }

    private RemixSession(RemixAPI api, GlInterop interop, TerrainComposite composite,
            CompositeDepthFrame<CompositeDepthFrame.Target> frameDepth, boolean nativePresent,
            OffscreenResizeWindow resizeWindow, Path gameDirectory) {
        this.api = api;
        this.gameDirectory = gameDirectory;
        primaryRayQuery = PrimaryRayQuery.create(gameDirectory,
                System.getProperty("rtxremix.gtnh.rayQueryRayGen"), System::getenv);
        this.interop = interop;
        this.composite = composite;
        if (TerrainComposite.MIXED_OPTICS_REGIONS && DIRECT_OWNED_OPTICS) composite.hostRegionMask(this::renderHostRegionMask);
        upscaler = new ResolvedUpscaler(api::getConfigVariableResolved);
        composite.reconstruction(upscaler.reconstructed());
        underwaterLook = new UnderwaterLook(api, gameDirectory);
        this.nativePresent = nativePresent;
        presentCall = () -> api.present(present);
        presentTiming = nativePresent && Boolean.getBoolean("rtxremix.gtnh.presentTiming")
                ? new NativePresentTiming(presentCall, System::nanoTime) : null;
        directOutputExperiment = DIRECT_RTX_OUTPUT && RemixClient.angelicaLoaded()
                && !EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW;
        this.resizeWindow = resizeWindow;
        scene = new RendererScene(api, RemixClient.booleanProperty("rtxremix.gtnh.retainedTerrain", true));
        directionalLights = scene.skyLights().registry(Function.identity());
        worldFrame = new RendererFrameCoordinator<>(api, nativePresent, this::acquireInterop, this::presentNativeFrame,
                frameDepth, scene.terrain());
        skyDome = scene.skyDome();
        var meshes = new MeshUploader(quadIndices, MemoryUtil::memAlloc, MemoryUtil::memFree);
        chests = new ChestScene(meshes, scene);
        var terrainUploader = new MeshUploader(quadIndices, uploadArena::reserve, uploadArena::release);
        terrain = new TerrainScene(api, terrainUploader, scene, gameDirectory, RemixClient.wantsPhysicalGlass(),
                RemixClient.wantsModFluids(), section ->
                        sectionColorCoverage.waiting(section.x(), section.y(), section.z()));
        distantScene = new DistantScene(scene, meshes, terrain);
        godforge = GODFORGE_RTX ? new GodforgeScene(meshes, scene, terrain::createBlockAtlasEntityMaterial) : null;
        shaderVaos = GODFORGE_RTX ? new ShaderVaoScene(meshes, scene,
                terrain::createBlockAtlasEntityMaterial, terrain::blockAtlasAlbedo) : null;
        worldEntities = CAPTURE_WORLD_ENTITIES
                ? new WorldEntityCapture(meshes, scene, SAME_FRAME_SCENE, terrain::blockAtlasAlbedo,
                        terrain::blockAtlasEntityMaterialInfo, earlyProbe, new AtlasAnimations(api)) : null;
        offFrustumEntities = (OFF_FRUSTUM_ENTITIES || FIRST_PERSON_PLAYER_SHADOW) && worldEntities != null
                ? new OffFrustumEntityPass(OFF_FRUSTUM_ENTITIES, FIRST_PERSON_PLAYER_SHADOW) : null;
        worldParticles = NATIVE_PARTICLES
                ? new WorldParticleCapture(meshes, scene,
                        () -> terrain.createBlockAtlasEntityMaterial(scene.entityMaterials()),
                        worldEntities == null ? () -> 0L : worldEntities::ensureItemAtlasAlbedo)
                : null;
        blockOutline = NATIVE_BLOCK_OUTLINE
                ? new RemixBlockOutlinePass(meshes, scene.entities(), scene.entityMaterials()) : null;
        blockDamage = NATIVE_BLOCK_DAMAGE
                ? new BlockDamageCapture(meshes, scene, () -> {
                    var map = Minecraft.getMinecraft().getTextureMapBlocks();
                    return map == null ? 0L : terrain.blockAtlasAlbedo(map.getGlTextureId());
                }) : null;
        worldNameplates = NATIVE_NAMEPLATES ? new WorldNameplatePass(meshes, scene) : null;
        heldTorchEffects = NATIVE_HELD_TORCH_EFFECTS && worldParticles != null && worldEntities != null
                ? new HeldTorchEffectsPass(meshes, scene) : null;
        endPortals = NATIVE_END_PORTAL ? new EndPortalPass(meshes, scene) : null;
        gtswnWireless = PRIMARY_SCENE ? new GtswnWirelessPass(api, meshes, scene) : null;
        modEffects = PRIMARY_SCENE ? new GtnhModEffectsPass(api, meshes, scene) : null;
        rainSurfaces = PRIMARY_SCENE ? new RainSurfacePass(api, meshes, scene) : null;
        shoreFoam = PRIMARY_SCENE ? new ShoreFoamPass(meshes, scene) : null;
        nativeWeather = PRIMARY_SCENE ? new NativeWeatherPass(meshes, scene) : null;
        volumetricQuality = new VolumetricQualitySettings(api::setConfigVariable);
        cameraEffects = new CameraEffectsSettings(api::setConfigVariable, api::getConfigVariableResolved);
        renderOrigin = new RenderOrigin(this::moveRemixWorldOrigin);
        tessellatorColor = TESSELLATOR_RTX_COLOR && !PRIMARY_SCENE && !RemixClient.angelicaLoaded()
                ? new TessellatorColorHandoff() : null;
        cloudShadows = new CloudShadows(scene);
        skyCelestials = new SkyCelestials(api);
        overcastDome = new OvercastDome(scene.textures(), gameDirectory);
        profileDriver = new UpstreamProfileDriver(api, gameDirectory);
    }

    private int moveRemixWorldOrigin(double x, double y, double z) {
        try {
            api.setWorldOrigin(x, y, z);
            return ErrorCode.SUCCESS;
        } catch (RemixException error) {
            return error.getErrorCode();
        }
    }

    // Do not compete with visible uploads on a turn or a section reload.
    private int quietTerrainFrames;

    boolean hasTerrainHeadroom() {
        return !joinBurstHold.isHolding() && quietTerrainFrames >= 3 && composite.matchedTerrain();
    }

    void beginWorldFrame() {
        boolean burstHolding = joinBurstHold.update(System.nanoTime());
        terrain.setBurstHold(burstHolding);
        if (reapplyPostPresetFrames > 0 && --reapplyPostPresetFrames == 0) {
            volumetricQuality.reapply();
            cameraEffects.reapply();
        }
        var mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null && mc.renderViewEntity != null) {
            var viewer = mc.renderViewEntity;
            boolean wasRefused = renderOrigin.refused();
            if (renderOrigin.update(mc.theWorld, viewer.posX, 0.0, viewer.posZ)) {
                RemixClient.LOG.info("RTX Remix moved world origin to ({}, {}) [moves={}].",
                        renderOrigin.x(), renderOrigin.z(), renderOrigin.moveCount());
            } else if (!wasRefused && renderOrigin.refused()) {
                camera.resetOrigin();
                RemixClient.LOG.warn("RTX Remix runtime refused setWorldOrigin; falling back to local camera rebasing.");
            }
            if (renderOrigin.enabled()) {
                camera.bindOrigin(renderOrigin.x(), renderOrigin.z());
            }
        }
        worldFrame.beginWorld();
        distantScene.begin();
        terrain.beginFrame();
        var pressure = terrain.captureStatus();
        if (pathStats != null) {
            pathStats.begin(pressure);
            composite.frameStats(pathStats);
        }
        quietTerrainFrames = pressure.pending() == 0 && pressure.deferred() == 0 && pressure.preparing() == 0
                ? Math.min(3, quietTerrainFrames + 1) : 0;
        weather.reset();
        composite.discardTerrainPreview();
        composite.setNativeRtxSky(false);
        visibleSkyOpacity = 0f;
        angelicaTerrainCoverage = null;
        partialTerrainVisible = false;
        directTerrainCoverage = null;
        pass0Attempted = false;
        stagedEntities = false;
        stagedPlayerShadowParts = 0;
        if (earlyProbe != null) earlyProbe.reset();
        pass0Target = null;
        pass0OwnedOptics = false;
        requireHostTileProof = false;
        clearPass0Translucency();
        primaryTerrainHasOwnedOptics = false;
        primaryTerrainHasHostOptics = false;
        retainedTerrainColorForDirectOutput = false;
        keepTileModelColor = false;
        angelicaTerrainRange = null;
        primaryTerrainCovered = false;
        cameraUnderwater = false;
        underwaterComposited = false;
        waterComposited = false;
        deferredPass.reset();
        translucentPassStatus = "pass not reached";
        clearDeferredTranslucency();
        chestCaptureReady = false;
        chestParts = 0;
        if (!godforgeCaptureReady && godforge != null) godforge.discardCapture();
        godforgeCaptureReady = false;
        godforgeRingParts = 0;
        if (!shaderVaoCaptureReady && shaderVaos != null) shaderVaos.discardCapture();
        shaderVaoCaptureReady = false;
        shaderVaoParts = 0;
        modEffectsQuads = 0;
        if (worldEntities != null) {
            if (!entityCaptureReady) worldEntities.discardCapture();
            else worldEntities.beginFrame();
        }
        entityCaptureReady = false;
        entityParts = 0;
        entityDepthOnlyParts = 0;
        if (worldParticles != null) worldParticles.discardCapture();
        particleParts = 0;
        if (blockOutline != null) blockOutline.beginFrame();
        outlineEdges = 0;
        if (blockDamage != null) blockDamage.beginFrame();
        damageQuads = 0;
        if (worldNameplates != null) worldNameplates.beginFrame();
        nameplateCount = 0;
        if (heldTorchEffects != null) heldTorchEffects.beginFrame();
        heldTorchEffectQuads = 0;
        if (endPortals != null) endPortals.beginFrame();
        endPortalQuads = 0;
        if (gtswnWireless != null) gtswnWireless.beginFrame();
        gtswnWirelessQuads = 0;
        gtswnPass0CandidateThisFrame = false;
        gtswnCompositedThisFrame = false;
        gtswnRenderLastReached = false;
        lastNativeHandOwned = false;
        firstPersonState = "not-reached";
    }

    private boolean hasGtswnNativeRemnants() {
        return gtswnWireless != null && gtswnWireless.hasUnremovedNativeInstances();
    }

    void render(Minecraft minecraft, float partialTicks, boolean translucentHookSeen) {
        if (hasGtswnNativeRemnants()) return;
        var frame = new OpaqueInput(minecraft, partialTicks, translucentHookSeen, SAME_FRAME_SCENE);
        if (frame.sameFrame()) worldFrame.beginOpaqueCapture(this, frame);
        else worldFrame.renderOpaque(this, frame);
    }

    boolean shadingDistantTerrain() {
        return Float.isFinite(primaryTerrainTicks) && visibleSkyOpacity > 0f && atmosphere != null;
    }

    int lightDistantTerrain(int sun, int sky, int waves, int range) {
        var world = Minecraft.getMinecraft().theWorld;
        glUniform1f(range, cameraUnderwater || unknownDhProjection ? 0f : lodChunks(Minecraft.getMinecraft()) * 16f);
        float rain = world.getRainStrength(primaryTerrainTicks);
        glUniform4f(sun, sunX, sunY, sunZ, 1f - 0.8f * rain);
        atmosphere.uploadHorizon(skyCamera.parameters(), sky);
        // Keep the phase continuous at large coordinates without uploading the full camera position.
        float time = ((world.getTotalWorldTime() & 4095L) + primaryTerrainTicks) / 4096f;
        glUniform3f(waves, (float) (skyCamera.eyeX() % 256), (float) (skyCamera.eyeZ() % 256), time);
        return atmosphere.lightingTexture();
    }

    private static int lodChunks(Minecraft game) {
        // Angelica CameraUniforms.getRenderDistanceInBlocks, default Celeritas tracking.
        return Math.max(1, game.gameSettings.renderDistanceChunks - 1);
    }

    boolean separateDistantLayers() {
        return distantTerrain && composite.hasDistantDepth() && !cameraUnderwater;
    }

    boolean stableDistantDepth() {
        // DH binds the terrain shader before it publishes this frame's depth.
        // Only opt in after observing the optional depth hook on this session.
        return dhProjection != null && !unknownDhProjection && !cameraUnderwater;
    }

    boolean preserveDistantTranslucency() {
        // DH's second fullscreen fade would modify the color after the verified Celeritas pass.
        return distantTerrain && worldFrame.hasLateOpaqueCapture() && !deferredTranslucentBuilds.isEmpty();
    }

    void distantBuffer(byte[] data, int x, int y, int z) {
        if (Float.isFinite(primaryTerrainTicks) && !primaryTerrainAttempted) distantScene.capture(data,x,y,z);
    }

    // DH is optional. Read the actual matrix because RenderUtil may clamp the near plane
    // independently of DhApiRenderParam.nearClipPlane.
    private java.lang.reflect.Field dhProjection, dh22, dh23;
    private boolean unknownDhProjection;

    void distantDepth(int texture, int color, Object param) {
        if (unknownDhProjection || !distantTerrain || primaryTerrainAttempted || param == null || texture <= 0) return;
        try {
            if (dhProjection == null) {
                dhProjection = param.getClass().getField("dhProjectionMatrix");
                dh22 = dhProjection.getType().getField("m22");
                dh23 = dhProjection.getType().getField("m23");
                RemixClient.LOG.info("Using Distant Horizons depth texture {} for LOD visibility", texture);
            }
            Object matrix = dhProjection.get(param);
            // Sample the live GL clip control before DH restores host state. Forge17
            // can use a reversed projection with the default [-1,1] clip range.
            if (matrix != null) {
                composite.distantColor(color);
                composite.distantDepth(texture, dh22.getFloat(matrix), dh23.getFloat(matrix),
                        glGetInteger(GL_CLIP_DEPTH_MODE) == GL_ZERO_TO_ONE);
            }
        } catch (ReflectiveOperationException | IllegalArgumentException error) {
            unknownDhProjection = true;
            RemixClient.LOG.warn("Unknown DH projection, retaining raster LODs", error);
        }
    }

    void distantTerrainApplied() {
        if (Float.isFinite(primaryTerrainTicks) && !primaryTerrainAttempted) distantTerrain = true;
    }

    void distantTerrainFaded(float start, float end) {
        if (distantTerrain && Float.isFinite(primaryTerrainTicks) && pass0Target == null) {
            composite.distantFade(start, end);
        }
    }

    int renderHostOpaqueTerrain(Minecraft game, float partialTicks, IntSupplier draw) {
        distantTerrain = false;
        if (PRIMARY_SCENE) primaryTerrainTicks = partialTicks;
        primaryTerrainAttempted = false;
        keepBlockEntityBackground = false;
        primaryTerrainHasOptics = false;
        primaryTerrainHasOwnedOptics = false;
        primaryTerrainHasHostOptics = false;
        pass0OwnedOptics = false;
        requireHostTileProof = false;
        clearPass0Translucency();
        primaryTerrainCovered = false;
        angelicaDepthOnlyTarget = null;
        try {
            int rendered = RemixClient.angelicaLoaded() ? draw.getAsInt() : renderHorizonFog(game, partialTicks, draw);
            if (!primaryTerrainAttempted && distantTerrain && beginTerrainAssessment(game)) {
                var target = prepareTarget(new OpaqueInput(game, primaryTerrainTicks, false, true));
                if (composite.supportsPrimaryTerrain(target)) angelicaDepthOnlyTarget = target;
            }
            if (pass0Target == null && (primaryTerrainCovered || angelicaDepthOnlyTarget != null)) {
                checkpointPrimaryTerrain(game);
            }
            return rendered;
        } finally {
            primaryTerrainTicks = Float.NaN;
            angelicaDepthOnlyTarget = null;
        }
    }

    void assessPrimaryTerrain(Minecraft game, Predicate<TerrainSection.OpaqueCoverage> covered) {
        assessPrimaryTerrain(game, () -> covered.test(terrain::coversOpaque));
    }

    private void assessPrimaryTerrain(Minecraft game, BooleanSupplier covered) {
        if (!beginTerrainAssessment(game)) return;
        var input = new OpaqueInput(game, primaryTerrainTicks, false, true);
        primaryTerrainCovered = worldFrame.beginPrimaryTerrainCapture(this, input, covered);
    }

    private boolean assessAngelicaSection(int x, int y, int z, Object owner, int buildTime) {
        var ownership = terrain.sectionOwnership(x, y, z, owner, buildTime, assessWaterAllowed, assessGlassAllowed);
        if (ownership == ChunkManager.SectionOwnership.OWNED_OPTICS) {
            primaryTerrainHasOptics = true;
            primaryTerrainHasOwnedOptics = true;
        } else if (ownership == ChunkManager.SectionOwnership.HOST_OPTICS
                || ownership == ChunkManager.SectionOwnership.MASKED_HOST_OPTICS) {
            primaryTerrainHasOptics = true;
            primaryTerrainHasHostOptics = true;
        }
        return ownership != ChunkManager.SectionOwnership.INCOMPLETE;
    }

    static boolean useSectionBackground(boolean direct, boolean underwater, boolean nativeDepth,
            BooleanSupplier blockEntityDraws) {
        return direct && !underwater && !nativeDepth && blockEntityDraws.getAsBoolean();
    }

    static boolean onlyViewer(List<?> entities, Object viewer) {
        return viewer != null && entities.size() == 1 && entities.get(0) == viewer;
    }

    void assessAngelicaTerrain(Minecraft game, Predicate<TerrainSection.OpaqueCoverage> covered,
            Predicate<TerrainSection.OpaqueCoverage> collectCoverage, Predicate<TerrainSection> withinRange,
            BooleanSupplier blockEntityDraws, boolean reloadPending) {
        angelicaTerrainRange = withinRange;
        if (!reloadPending) {
            assessWaterAllowed = waterAllowed(game);
            assessGlassAllowed = glassAllowed(game);
            // Blending a block entity needs raster color, but does not invalidate verified terrain.
            assessPrimaryTerrain(game, () -> {
                keepBlockEntityBackground = useSectionBackground(directOutputExperiment && !directOutputFailed,
                        cameraUnderwater, previousImagesMatchTarget(angelicaDepthOnlyTarget), blockEntityDraws);
                return covered.test(this::assessAngelicaSection);
            });
            if (directOutputExperiment && !directOutputFailed && primaryTerrainCovered) directTerrainCoverage = covered;
            if ((!primaryTerrainCovered || keepBlockEntityBackground || sectionColorCoverage.needsPreview())
                    && angelicaDepthOnlyTarget != null) {
                angelicaTerrainCoverage = collectCoverage;
            }
            return;
        }
        if (!beginTerrainAssessment(game)) return;
        // The previous atlas cannot be used during a reload, but the frame still belongs to RTX.
        var target = prepareTarget(new OpaqueInput(game, primaryTerrainTicks, false, true));
        if (composite.supportsPrimaryTerrain(target)) angelicaDepthOnlyTarget = target;
    }

    private boolean beginTerrainAssessment(Minecraft game) {
        if (!Float.isFinite(primaryTerrainTicks) || primaryTerrainAttempted || hasGtswnNativeRemnants()) return false;
        primaryTerrainAttempted = true;
        if (distantTerrain) composite.markDistantTerrain(currentCompositeTarget(game.getFramebuffer()));
        return RemixClient.canCheckpointWorldRaster()
                && (underwaterEnabled() || !game.renderViewEntity.isInsideOfMaterial(Material.water))
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava);
    }

    // First failing condition only. In particular, do not walk translucent lists for diagnostics.
    private void warnTranslucentList(Throwable error) {
        if (warnedTranslucentList) return;
        warnedTranslucentList = true;
        RemixClient.LOG.warn("Cannot verify the Celeritas translucent list. Keeping the host draw.", error);
    }

    private void clearPass0Translucency() {
        pass0Translucency.clear();
        pass0TranslucentBuilds = List.of();
        pass0TranslucentChecked = false;
    }

    // EntityRenderer.renderHand omits the stock item and bare arm under F1.
    // A missing checkpoint, empty inventory slot or failed capture proves nothing.
    static Early firstPersonBlocker(boolean capture, boolean hiddenHandPass0, boolean hideGui,
            boolean screenOpen, boolean anaglyph, boolean playerShadow) {
        return firstPersonBlocker(capture, hiddenHandPass0, hideGui, screenOpen, anaglyph, playerShadow, false);
    }

    static Early firstPersonBlocker(boolean capture, boolean hiddenHandPass0, boolean hideGui,
            boolean screenOpen, boolean anaglyph, boolean playerShadow, boolean canStageShadow) {
        if (!capture) return null; // Existing explicit no-hand experiment.
        if (!hiddenHandPass0 || !hideGui || screenOpen || anaglyph) return Early.HAND;
        // F1 does not suppress the local player's off-frustum shadow pass.
        return playerShadow && !canStageShadow ? Early.PLAYER_SHADOW : null;
    }

    private Early earlyBlocker(Minecraft game, TerrainSection.TranslucentDraw translucentDraws) {
        pass0OwnedOptics = false;
        requireHostTileProof = false;
        clearPass0Translucency();
        if (primaryTerrainHasHostOptics) return Early.OPTICS;
        if (primaryTerrainHasOwnedOptics && (!PASS0_OWNED_OPTICS || distantTerrain || sunY < -0.04f)) {
            return Early.OPTICS;
        }
        if (!composite.matchedTerrain() || directOutputFailed || directTerrainCoverage == null
                || !worldFrame.hasOpaqueCapture() || !interop.colorOutputMarked() || !composite.canTryPass0()
                || !pass0Images(angelicaDepthOnlyTarget, outputWidth, outputHeight, traceWidth, traceHeight)) {
            return Early.COVERAGE;
        }
        if (cameraUnderwater || game.gameSettings.thirdPersonView != 0
                || game.renderViewEntity != game.thePlayer || !supportsAtmosphere(game)
                || !(game.theWorld.getRainStrength(primaryTerrainTicks) <= 0f)) return Early.VIEW;
        var pending = firstPersonBlocker(CAPTURE_FIRST_PERSON, PASS0_HIDDEN_HAND, game.gameSettings.hideGUI,
                game.currentScreen != null, game.gameSettings.anaglyph, FIRST_PERSON_PLAYER_SHADOW,
                PASS0_PLAYER_SHADOW && !earlyShadowFailed && entityCaptureReady && chestCaptureReady
                        && offFrustumEntities != null);
        if (pending != null) return pending;
        if (game.theWorld.loadedEntityList.size() - 1 > EarlyEntityProbe.LIMIT) return Early.ENTITIES;
        var builds = pass0Translucency.capture(translucentDraws);
        if (builds == null) return Early.TRANSLUCENT;
        if (!builds.isEmpty()) {
            if (!PASS0_OWNED_OPTICS || distantTerrain || sunY < -0.04f || deferredTranslucencyFailed) {
                return Early.TRANSLUCENT;
            }
            boolean water = waterAllowed(game), glass = glassAllowed(game);
            if ((!water && !glass)
                    || terrain.translucentCoverage(builds, water, glass) != ChunkManager.TranslucentCoverage.OWNED) {
                return Early.TRANSLUCENT;
            }
            pass0TranslucentBuilds = builds;
            pass0OwnedOptics = true;
        }
        if (primaryTerrainHasOwnedOptics) pass0OwnedOptics = true;
        pass0TranslucentChecked = true;
        return null;
    }

    private void countEarly(Early decision) {
        if (pathStats != null) pathStats.early(decision);
    }

    void tryAngelicaPass0(Minecraft game, TerrainSection.TranslucentDraw translucentDraws,
            BooleanSupplier blockEntityDraws, Consumer<Predicate<TileEntity>> blockEntities) {
        if (!ANGELICA_PASS0_HANDOFF || !directOutputExperiment || pass0Attempted
                || !Float.isFinite(primaryTerrainTicks) || sectionColorCoverage.needsPreview()) return;
        // The solid and cutout callbacks share one opportunity to run before host terrain rasterization.
        // Early draws bypass the coverage query that enables the visible sky.
        pass0Attempted = true;
        Early blocked = earlyBlocker(game, translucentDraws);
        boolean pass0Eligible = blocked == null;
        if (!pass0Eligible) countEarly(blocked);
        // Angelica's render lists include both visible-section and global TESRs. The loaded-world list
        // also includes unrelated chunks, and can lag the renderer when a tile has just been replaced.
        boolean checkBackground = keepBlockEntityBackground && checkEntityLayers() && primaryTerrainCovered
                && !directOutputFailed && interop.colorOutputMarked() && !cameraUnderwater
                && (!distantTerrain || separateDistantLayers())
                && game.gameSettings.thirdPersonView == 0 && game.renderViewEntity == game.thePlayer;
        if (!pass0Eligible && !checkBackground && !PROBE_EARLY_ENTITIES) return;
        boolean inspect = earlyProbe != null && !earlyEntityFailed && entityCaptureReady && worldFrame.hasOpaqueCapture();
        boolean listed = keepBlockEntityBackground || blockEntityDraws.getAsBoolean();
        if (inspect) {
            try {
                Consumer<Predicate<TileEntity>> candidates = listed ? blockEntities : ignored -> {};
                int modelLimit = (pass0Eligible || PROBE_EARLY_ENTITIES) ? EarlyEntityProbe.LIMIT : 0;
                // A tile-only proof cannot release the background for an unknown entity layer.
                boolean classifyBackground = checkBackground && TILE_BACKGROUND_CHECK
                        && onlyViewer(game.theWorld.loadedEntityList, game.renderViewEntity);
                if (!earlyProbe.inspectTiles(game.theWorld, camera, candidates, modelLimit,
                        classifyBackground, classifyBackground && chestCaptureReady,
                        checkBackground ? pathStats : null)) {
                    if (pass0Eligible) countEarly(Early.TILES);
                    return;
                }
                if (checkBackground && !earlyProbe.needsBlockEntityBackground()) {
                    // Rejected glass pixels and non-blending host TESRs (e.g. signs) need their
                    // own color over depth-only terrain without forcing full-color terrain redraws.
                    keepTileModelColor = earlyProbe.hasOpaqueTileModels() || earlyProbe.hasHostOpaqueTiles();
                    keepBlockEntityBackground = false;
                    angelicaTerrainCoverage = null;
                }
                requireHostTileProof = earlyProbe.requiresHostTileProof();
            } catch (RuntimeException | LinkageError error) {
                if (pass0Eligible) countEarly(Early.FAILED);
                disableEarlyEntities(error);
                return;
            }
        }
        if (inspect && !earlyProbe.canStageTiles()) {
            if (pass0Eligible) countEarly(Early.TILES);
            return;
        }
        if (inspect && (PROBE_EARLY_ENTITIES || pass0Eligible)) {
            try {
                earlyProbe.capture(game.theWorld, game.renderViewEntity, camera, primaryTerrainTicks, worldEntities);
            } catch (RuntimeException | LinkageError error) {
                if (pass0Eligible) countEarly(Early.FAILED);
                disableEarlyEntities(error);
                return;
            }
        }
        if (!pass0Eligible) return;
        boolean populated = listed || (!inspect && !game.theWorld.loadedTileEntityList.isEmpty());
        for (Object entity : game.theWorld.loadedEntityList) {
            if (entity != game.renderViewEntity) {
                populated = true;
                break;
            }
        }
        if (populated && (!checkEntityLayers() || !entityCaptureReady || !chestCaptureReady)) {
            countEarly(Early.NOT_READY);
            return;
        }
        // Empty reduced-depth scenes already have a verified late direct path with exact host depth,
        // except when owned optics unlock Pass 0 to skip host Pass 1 and full-screen copies.
        if (!populated && !pass0OwnedOptics && !previousImagesMatchTarget(angelicaDepthOnlyTarget)) {
            countEarly(Early.COVERAGE);
            return;
        }
        if (populated) {
            try {
                if (!earlyProbe.stage(worldEntities, chests, camera)) {
                    countEarly(Early.STAGING);
                    return;
                }
            } catch (RuntimeException | LinkageError error) {
                if (pass0Eligible) countEarly(Early.FAILED);
                disableEarlyEntities(error);
                return;
            }
            stagedEntities = true;
        }
        if (PASS0_PLAYER_SHADOW && FIRST_PERSON_PLAYER_SHADOW && !stagePlayerShadow(game)) {
            countEarly(Early.PLAYER_SHADOW);
            return;
        }
        submittingPass0 = true;
        try {
            worldFrame.submitCapturedOpaque();
        } finally {
            submittingPass0 = false;
            // Submission consumes the late capture even if no GPU fallback query could be armed.
            // In that case both host terrain passes must still write color and depth.
            countEarly(pass0Target == null ? Early.FAILED : Early.CANDIDATE);
            if (pass0Target == null) angelicaDepthOnlyTarget = null;
        }
    }

    private boolean stagePlayerShadow(Minecraft game) {
        try {
            stagedPlayerShadowParts = offFrustumEntities.stagePlayerShadow(game, primaryTerrainTicks, camera,
                    worldEntities, chests, terrain::ownsEntityLight, terrain.firstPersonLightConstraints());
            if (stagedPlayerShadowParts > 0) {
                if (pathStats != null) pathStats.shadowStaged();
                return true;
            }
        } catch (RuntimeException | LinkageError failure) {
            earlyShadowFailed = true;
            RemixClient.LOG.warn("Early player capture unavailable. Retaining normal entity traversal.", failure);
        }
        // Nothing has been submitted. Drop the whole speculative set, so normal traversal can capture
        // the real player, machines and chests exactly once without inheriting any staged owner.
        stagedEntities = false;
        stagedPlayerShadowParts = 0;
        worldEntities.discardCapture();
        chests.discardCapture();
        if (heldTorchEffects != null) heldTorchEffects.discardCapture();
        return false;
    }

    void drawAngelicaOpaqueTerrain(Runnable draw) {
        if (pass0Target != null && pass0Target.equals(currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer()))
                && composite.drawPass0Fallback(pass0Target, draw)) {
            if (pathStats != null) pathStats.opaque(Opaque.QUERY);
            return;
        }
        Opaque mode = opaqueMode();
        if (pathStats != null) pathStats.opaque(mode);
        switch (mode) {
            case SKIPPED -> skippedOpaqueTerrainDraws++;
            case DEPTH_ONLY -> {
                if (cameraUnderwater) underwaterDepthOnlyDraws++;
                drawAngelicaDepthOnly(draw);
            }
            default -> {
                if (mode != Opaque.UNAVAILABLE) retainedTerrainColorForDirectOutput = true;
                draw.run();
            }
        }
    }

    private Opaque opaqueMode() {
        if (pass0Target != null || angelicaDepthOnlyTarget == null) return Opaque.UNAVAILABLE;
        if (!composite.matchedTerrain()) return Opaque.COVERAGE;
        // Vanilla DH fades the host color until both layers are ready.
        if (distantTerrain && !separateDistantLayers() && !cameraUnderwater) return Opaque.DISTANT;
        if (angelicaTerrainCoverage != null && sectionColorCoverage.needsPreview()) return Opaque.PREVIEW;
        if (directOutputExperiment && !directOutputFailed) {
            if (keepBlockEntityBackground) return Opaque.TILE_BACKGROUND;
            if (!primaryTerrainCovered) return Opaque.COVERAGE;
            if (!interop.colorOutputMarked()) return Opaque.ALPHA;
            if (!cameraUnderwater && previousImagesMatchTarget(angelicaDepthOnlyTarget)) return Opaque.NATIVE;
        }
        if (EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW && primaryTerrainCovered && !cameraUnderwater) return Opaque.SKIPPED;
        return Opaque.DEPTH_ONLY;
    }

    boolean shouldSkipTranslucentSort(Minecraft game, int x, int y, int z, Object owner, int buildTime) {
        if (!SKIP_TRANSLUCENT_SORT || deferredTranslucencyFailed || game.renderViewEntity == null
                || !composite.matchedTerrain()) return false;
        boolean water = waterAllowed(game);
        boolean glass = glassAllowed(game);
        if (!water && !glass) return false;
        if (!terrain.ownsTranslucentSection(x, y, z, owner, buildTime, water, glass)) return false;
        skippedTranslucentSorts++;
        return true;
    }

    static int drawAngelicaDepthOnly(IntSupplier draw) {
        var mask = GLSMBlend.getColorMask();
        boolean red = mask.red, green = mask.green, blue = mask.blue, alpha = mask.alpha;
        if (!red && !green && !blue && !alpha) return draw.getAsInt();
        GLSMBlend.glColorMask(false, false, false, false);
        try {
            return draw.getAsInt();
        } finally {
            GLSMBlend.glColorMask(red, green, blue, alpha);
        }
    }

    static void drawAngelicaDepthOnly(Runnable draw) {
        var mask = GLSMBlend.getColorMask();
        boolean red = mask.red, green = mask.green, blue = mask.blue, alpha = mask.alpha;
        if (!red && !green && !blue && !alpha) {
            draw.run();
            return;
        }
        GLSMBlend.glColorMask(false, false, false, false);
        try {
            draw.run();
        } finally {
            GLSMBlend.glColorMask(red, green, blue, alpha);
        }
    }

    boolean drawAngelicaDepthOnly(BooleanSupplier draw) {
        var mask = GLSMBlend.getColorMask();
        boolean red = mask.red, green = mask.green, blue = mask.blue, alpha = mask.alpha;
        if (!red && !green && !blue && !alpha) return draw.getAsBoolean();
        GLSMBlend.glColorMask(false, false, false, false);
        try {
            boolean queued = draw.getAsBoolean();
            if (queued) entityDepthOnlyParts++;
            return queued;
        } finally {
            GLSMBlend.glColorMask(red, green, blue, alpha);
        }
    }

    private boolean wantsAngelicaEntityDepthOnly() {
        if (stagedEntities || keepTileModelColor || !ANGELICA_ENTITY_DEPTH_ONLY || !RemixClient.angelicaLoaded()
                || !composite.canSuppressHostColor()) return false;
        var target = currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer());
        return target != null && composite.hasCoveredTerrainPreview(target);
    }

    private void checkpointPrimaryTerrain(Minecraft game) {
        if (clearGlassPreviewFailed) return;
        try {
            var target = currentCompositeTarget(game.getFramebuffer());
            if (target != null && (target.equals(angelicaDepthOnlyTarget) || worldFrame.hasOpaqueCapture(target))) {
                // Keeping raster color for direct-output fallback does not revoke RTX terrain coverage.
                var preview = TerrainComposite.TerrainPreview.UNVERIFIED;
                if (primaryTerrainCovered && target.equals(angelicaDepthOnlyTarget)) {
                    preview = retainedTerrainColorForDirectOutput ? TerrainComposite.TerrainPreview.COVERED_WITH_COLOR
                            : TerrainComposite.TerrainPreview.DEPTH_ONLY;
                }
                composite.captureTerrainPreview(target, preview);
            }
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
        composite.prepareTerrainTarget(target);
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
        if (primaryRayQuery != null) configurePrimaryRayQuery();
        applyGraphicsSettings();
        var view = cameraCapture.capture(camera, frame.minecraft().renderViewEntity, frame.partialTicks());
        hostFarPlane = camera.parameters().farPlane;
        boolean submerged = underwaterEnabled() && terrain.optics().isWaterAtCamera(frame.minecraft().theWorld,
                camera.eyeX(), camera.eyeY(), camera.eyeZ());
        if (submerged && weatherLook != null) weatherLook.restore();
        underwaterLook.update(submerged, terrain::waterCameraMedium);
        cameraUnderwater = underwaterLook.active();
        if (distantTerrain && composite.hasDistantDepth() && supportsAtmosphere(frame.minecraft())
                && !cameraUnderwater && !unknownDhProjection) {
            camera.parameters().farPlane = Math.max(hostFarPlane, DISTANT_REMIX_FAR);
        }
        horizonCamera = camera;
        chestCaptureReady = !chestFailed && (!RemixClient.angelicaLoaded() || ANGELICA_CHESTS);
        godforgeCaptureReady = godforge != null && !godforgeFailed;
        shaderVaoCaptureReady = shaderVaos != null && !shaderVaoFailed;
        entityCaptureReady = worldEntities != null && !entityCaptureFailed;
        var params = camera.parameters();
        composite.setProjection(params.fovYInDegrees, params.aspect);
        composite.setRemixFarPlane(params.farPlane);
        return view;
    }

    @Override
    public int publishTerrain(OpaqueInput frame, CompositeDepthFrame.Target target, boolean capturedTranslucency) {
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
        boolean deferredGlass = (coveredHostTranslucency && !deferredGlassGeometry.isEmpty())
                || (submittingPass0 && pass0OwnedOptics && canUseGlass);
        boolean terrainPreview = composite.terrainPreviewDepth(target) != 0;
        boolean partialAngelica = terrainPreview && angelicaTerrainCoverage != null;
        if (partialAngelica) collectSectionColorCoverage();
        else sectionColorCoverage.clear();
        boolean clearGlass = canUseGlass && !deferredTranslucencyFailed
                && ((submittingPass0 && pass0OwnedOptics)
                        || (submittingLateScene && terrainPreview
                                && (partialAngelica || (primaryTerrainCovered
                                        && (RemixClient.angelicaLoaded() || coveredHostTranslucency
                                                || unresolvedTranslucency.isEmpty())))));
        boolean enableWater = deferredWater
                || (submittingPass0 && pass0OwnedOptics && canUseWater)
                || (canUseWater && !frame.sameFrame() && frame.translucentHookSeen());
        // The outer chunk ring can lack renderable neighbors. Let the LOD fill uncovered rays there.
        int lodChunks = lodChunks(minecraft);
        boolean distantDrawn = false;
        if (distantTerrain && composite.hasDistantDepth() && supportsAtmosphere(minecraft) && !cameraUnderwater
                && !unknownDhProjection) {
            float sunlight = Math.min(1f, Math.max(0f, sunY * 4f))
                    * (1f - minecraft.theWorld.getRainStrength(frame.partialTicks()));
            composite.distantLayers(camera.parameters(), lodChunks * 16f, sunX, sunY, sunZ, sunlight);
            if (distantScene.draw(camera, lodChunks, minecraft.theWorld)) {
                var rim = distantScene.rim();
                composite.distantRtx(lodChunks * 16f, (float)(rim.cx - camera.eyeX()),
                        (float)(rim.cz - camera.eyeZ()), rim.land, rim.water, distantScene.submittedAll());
                distantDrawn = true;
            }
        } else {
            distantScene.hideAll();
        }
        int drawn = terrain.drawPrepared(camera.eyeX(), camera.eyeY(), camera.eyeZ(), camera.originX(), camera.originZ(), enableWater,
                deferredGlass, clearGlass,
                enabled(Option.SOLID_LEAVES) && !RemixClient.angelicaLoaded() && !leafMaskFailed, angelicaTerrainRange,
                partialAngelica && !primaryTerrainCovered
                        ? section -> sectionColorCoverage.keepResidentGlass(section.x(), section.y(), section.z()) : null);
        return drawn == 0 && distantDrawn ? 1 : drawn;
    }

    private void collectSectionColorCoverage() {
        var queue = terrain.captureStatus();
        sectionColorCoverage.reset(camera.eyeX(), camera.eyeZ(), queue.pending() != 0 || queue.deferred() != 0);
        int[] counts = new int[2]; // [0]=ready, [1]=pending
        StringBuilder samples = null;
        long now = System.nanoTime();
        long interval = DIAGNOSTICS ? 2_000_000_000L : 30_000_000_000L;
        boolean logSample = now - lastPartialCoverageLogNanos >= interval;
        if (logSample) samples = new StringBuilder();
        final StringBuilder sampleOut = samples;
        boolean recognized = angelicaTerrainCoverage.test((x, y, z, owner, buildTime) -> {
            boolean ready = terrain.hasLiveOpaque(x, y, z, owner, buildTime);
            sectionColorCoverage.mark(x, y, z, ready);
            if (ready) {
                counts[0]++;
            } else {
                counts[1]++;
                if (sampleOut != null && counts[1] <= 4) {
                    if (sampleOut.length() > 0) sampleOut.append(", ");
                    double dx = x + 8 - camera.eyeX();
                    double dz = z + 8 - camera.eyeZ();
                    int dist = (int) Math.round(Math.hypot(dx, dz));
                    sampleOut.append('(');
                    if (DIAGNOSTICS) sampleOut.append(x >> 4).append(',').append(y >> 4).append(',').append(z >> 4);
                    sampleOut.append(" d=").append(dist).append("m ")
                            .append(terrain.diagnoseOpaque(x, y, z, owner, buildTime)).append(')');
                }
            }
            return ready;
        });
        partialTerrainVisible = recognized && counts[0] > 0;
        if (!recognized) sectionColorCoverage.clear();
        if (logSample) {
            lastPartialCoverageLogNanos = now;
            if (!DIAGNOSTICS) {
                if (!recognized || counts[1] != 0) {
                    RemixClient.LOG.info("RTX terrain coverage: recognized={}, ready={}, pending={}, samples=[{}]",
                            recognized, counts[0], counts[1], sampleOut);
                }
                return;
            }
            RemixClient.LOG.info("RTX partial terrain coverage: recognized={}, ready={}, pending={}, eye=({}, {}, {}), samples=[{}]",
                    recognized, counts[0], counts[1],
                    Math.round(camera.eyeX()), Math.round(camera.eyeY()), Math.round(camera.eyeZ()),
                    sampleOut);
        }
    }

    private boolean waterAllowed(Minecraft game) {
        return enabled(Option.REFRACTIVE_WATER) && !waterFailed && RemixClient.supportsWater()
                && (cameraUnderwater || !game.renderViewEntity.isInsideOfMaterial(Material.water))
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava);
    }

    private boolean glassAllowed(Minecraft game) {
        return RemixClient.wantsPhysicalGlass() && (cameraUnderwater || !game.renderViewEntity.isInsideOfMaterial(Material.water))
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava);
    }

    private boolean underwaterEnabled() {
        return PRIMARY_SCENE && enabled(Option.REFRACTIVE_WATER) && !waterFailed
                && RemixClient.supportsWater() && underwaterLook.available();
    }

    boolean drewUnderwater() { return underwaterComposited; }

    @Override
    public boolean prepareTerrainCoverage(OpaqueInput frame, CompositeDepthFrame.Target target) {
        if (!composite.supportsPrimaryTerrain(target)) return false;
        if (!cameraUnderwater && frame.minecraft().renderViewEntity.isInsideOfMaterial(Material.water)) return false;
        // Retain the host depths even if part of the current terrain generation is still being built.
        if (RemixClient.angelicaLoaded()) angelicaDepthOnlyTarget = target;
        return terrain.prepare(frame.minecraft(), camera.eyeX(), camera.eyeY(), camera.eyeZ());
    }

    @Override
    public int publishEntities(OpaqueInput frame) {
        if (worldEntities != null) worldEntities.itemAnimations.flush();
        if (earlyProbe != null && !stagedEntities) earlyProbe.finish();
        chestParts = submitChestParts(frame.minecraft());
        godforgeRingParts = submitGodforgeParts(frame.minecraft());
        shaderVaoParts = submitShaderVaoParts(frame.minecraft());
        if (worldEntities != null) {
            if (entityCaptureReady) {
                try {
                    entityParts = worldEntities.publish(frame.minecraft().theWorld, camera);
                } catch (RuntimeException | LinkageError error) {
                    disableWorldEntityCapture(error);
                }
            }
            if (!entityCaptureReady || entityCaptureFailed) worldEntities.clearWorld();
        }
        if (heldTorchEffects != null && !heldTorchEffectsFailed && worldParticles != null && !particleCaptureFailed) {
            try {
                heldTorchEffectQuads = heldTorchEffects.publish(frame.minecraft().theWorld, camera,
                        frame.partialTicks(), worldParticles.particleMaterial());
            } catch (RuntimeException | LinkageError error) {
                heldTorchEffectsFailed = true;
                heldTorchEffects.clearWorld();
                RemixClient.LOG.warn("RTX Remix held-torch effects unavailable.", error);
            }
        }
        if ((worldEntities != null && worldEntities.viewModelParts() > 0)
                || (heldTorchEffects != null && heldTorchEffects.lastFirstPersonQuads() > 0)) {
            api.setupCamera(camera.viewModelInfo());
        }
        if (endPortals != null && !endPortalFailed) {
            try {
                endPortalQuads = endPortals.publish(frame.minecraft().theWorld, camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                endPortalFailed = true;
                endPortals.clearWorld();
                RemixClient.LOG.warn("RTX Remix native End Portal unavailable. Keeping host renderer.", error);
            }
        }
        if (gtswnWireless != null) {
            gtswnWirelessQuads = gtswnWireless.publish(frame.minecraft(), camera, frame.partialTicks(),
                    !gtswnRenderLastReached);
            if (gtswnWireless.hasUnremovedNativeInstances()) {
                worldFrame.invalidate();
                composite.resetCoverage();
                return 0;
            }
        }
        if (modEffects != null && !modEffectsFailed) {
            try {
                modEffectsQuads = modEffects.publish(frame.minecraft(), camera, frame.partialTicks());
            } catch (RuntimeException | LinkageError error) {
                modEffectsFailed = true;
                modEffects.clearWorld();
                RemixClient.LOG.warn("RTX Remix GTNH mod effects pass unavailable. Keeping host effects.", error);
            }
        }
        if (rainSurfaces != null && !rainSurfacesFailed) {
            try {
                var world = frame.minecraft().theWorld;
                rainSurfaces.updateAndDraw(world, camera.eyeX(), camera.eyeY(), camera.eyeZ(),
                        camera.originX(), camera.originZ(),
                        world.getRainStrength(frame.partialTicks()), enabled(Option.RAIN_WET_SURFACES));
                if (worldParticles != null) worldParticles.setSuppressRainSplashes(rainSurfaces.ripplesActive());
            } catch (RuntimeException | LinkageError error) {
                rainSurfacesFailed = true;
                rainSurfaces.clearWorld();
                if (worldParticles != null) worldParticles.setSuppressRainSplashes(false);
                RemixClient.LOG.warn("RTX Remix rain wetness/ripples unavailable.", error);
            }
        }
        if (shoreFoam != null && !shoreFoamFailed) {
            try {
                shoreFoam.updateAndDraw(frame.minecraft().theWorld, camera.eyeX(), camera.eyeY(), camera.eyeZ(),
                        camera.originX(), camera.originZ(), enabled(Option.SHORE_FOAM));
            } catch (RuntimeException | LinkageError error) {
                shoreFoamFailed = true;
                shoreFoam.clearWorld();
                RemixClient.LOG.warn("RTX Remix water shore foam unavailable.", error);
            }
        }
        nativeWeatherParticles = 0;
        if (nativeWeather != null && !nativeWeatherFailed) {
            try {
                nativeWeatherParticles = nativeWeather.updateAndDraw(frame.minecraft().theWorld, camera,
                        frame.partialTicks(), enabled(Option.NATIVE_WEATHER) && !frame.minecraft().gameSettings.anaglyph);
            } catch (RuntimeException | LinkageError error) {
                nativeWeatherFailed = true;
                nativeWeather.clearWorld();
                RemixClient.LOG.warn("RTX Remix native lit weather unavailable.", error);
            }
        }
        if (worldParticles != null && !particleCaptureFailed) {
            try {
                particleParts = worldParticles.publish(camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                particleCaptureFailed = true;
                worldParticles.clearWorld();
                RemixClient.LOG.warn("RTX Remix native particles unavailable. Keeping host particles.", error);
            }
        }
        if (blockOutline != null && !blockOutlineFailed) {
            try {
                outlineEdges = blockOutline.publish(frame.minecraft().theWorld, camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                blockOutlineFailed = true;
                blockOutline.clearWorld();
                RemixClient.LOG.warn("RTX Remix native block outline unavailable. Keeping host outline.", error);
            }
        }
        if (blockDamage != null && !blockDamageFailed) {
            try {
                damageQuads = blockDamage.publish(camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                blockDamageFailed = true;
                blockDamage.clearWorld();
                RemixClient.LOG.warn("RTX Remix native block damage unavailable. Keeping host cracks.", error);
            }
        }
        if (worldNameplates != null && !nameplateFailed) {
            try {
                nameplateCount = worldNameplates.publish(camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                nameplateFailed = true;
                worldNameplates.clearWorld();
                RemixClient.LOG.warn("RTX Remix native nameplates unavailable. Keeping host nameplates.", error);
            }
        }
        return chestParts + godforgeRingParts + shaderVaoParts + entityParts + particleParts + outlineEdges
                + damageQuads + nameplateCount + heldTorchEffectQuads + endPortalQuads + gtswnWirelessQuads
                + modEffectsQuads + nativeWeatherParticles;
    }

    @Override
    public void prepareEnvironment(OpaqueInput frame, CompositeDepthFrame.Target target) {
        var game = frame.minecraft();
        var world = game.theWorld;
        long nowNanos = System.nanoTime();
        if (game.renderViewEntity != null) {
            var viewer = game.renderViewEntity;
            cameraEffects.setFrameGeneration(nativePresent && cachedFgEnabled);
            cameraEffects.onFrame(nowNanos, viewer.rotationYaw, viewer.rotationPitch,
                    camera.parameters().fovYInDegrees, target.width());
        }
        boolean atmospheric = supportsAtmosphere(game) && !atmosphereFailed;
        var dimSky = atmospheric ? DimensionSkyProfile.OVERWORLD : DimensionSkyAdapter.inspect(world);
        if (pendingGraphics.isEmpty()) {
            profileDriver.setWorldRoot(resolveSinglePlayerWorldDir(game));
            profileDriver.update(atmospheric, world.provider.dimensionId, dimSky.confChannel(),
                    camera.eyeX(), camera.eyeY(), camera.eyeZ(),
                    world.getWorldTime(),
                    world.getRainStrength(frame.partialTicks()), world.getWeightedThunderStrength(frame.partialTicks()),
                    cameraUnderwater, isInCave(game), currentBiomeName(game),
                    game.gameSettings.renderDistanceChunks, distantTerrain, nowNanos);
            if (!profileDriver.active() && !cameraUnderwater) {
                if (weatherLook == null) weatherLook = new WeatherLook(api);
                weatherLook.update(world.getRainStrength(frame.partialTicks()),
                        world.getWeightedThunderStrength(frame.partialTicks()));
            }
        }
        if (resizeWindow != null) {
            try {
                offscreenResizePending |= resizeWindow.resize(target.width(), target.height());
            } catch (RuntimeException | LinkageError error) {
                RemixClient.LOG.warn("Unable to resize the RTX Remix target to {}×{}.",
                        target.width(), target.height(), error);
            }
        }
        terrain.drawEntityLights(frame.minecraft(), camera, frame.partialTicks());
        submitSky(frame.minecraft(), frame.partialTicks());
        prepareAerialPerspective(frame.minecraft(), frame.partialTicks());
        updateMachineBloom(frame.minecraft());

        // These masks use only host geometry and the camera already published for this frame.
        // Record all masks needed for hybrid output before the GL wait on Vulkan.
        // A host-only region check is optional and waits for the final ownership decision.
        if (submittingLateScene && !submittingPass0) {
            preparedShapeDepth = prepareShapeDepth(target, PRIMARY_SCENE && RemixClient.angelicaLoaded());
            preparedDeferred = prepareDeferredTranslucentComposite(target, composite.terrainPreviewDepth(target));
            preparedMaskTarget = target;
        }
    }

    private CompositeDepthFrame.Target preparedMaskTarget;
    private int preparedShapeDepth;
    private TerrainComposite.DeferredTranslucency preparedDeferred;

    private int prepareShapeDepth(CompositeDepthFrame.Target target, boolean requireTerrainCoverage) {
        var machines = requireTerrainCoverage ? List.<TerrainScene.DepthGeometry>of() : terrain.visibleMachines();
        submittedShapes.clear();
        chests.collectSubmittedDepth(submittedShapes, camera);
        if (godforge != null) godforge.collectSubmittedDepth(submittedShapes, camera);
        if (worldEntities != null) worldEntities.collectSubmittedDepth(submittedShapes, camera);
        if (endPortals != null) endPortals.collectSubmittedDepth(submittedShapes, camera);
        int shapeDepth = 0;
        if (!machines.isEmpty() || !submittedShapes.isEmpty()) {
            if (machineMask == null) machineMask = new GeometryDepthMask();
            shapeDepth = machineMask.renderShapes(target.width(), target.height(), camera, machines,
                    !RemixClient.angelicaLoaded(), submittedShapes);
        }
        return shapeDepth;
    }

    static boolean needsLegacyWaterDepth(boolean submittingPass0, boolean pass0OwnedOptics, boolean hasVisibleWater) {
        return !(submittingPass0 && pass0OwnedOptics) && hasVisibleWater;
    }

    @Override
    public boolean hasTranslucentGeometry() {
        return needsLegacyWaterDepth(submittingPass0, pass0OwnedOptics, !terrain.visibleWater().isEmpty());
    }

    @Override
    public boolean compositeOpaque(CompositeDepthFrame.Target target, InteropInfo images, int terrainSections,
            boolean keepHostDepth, boolean preserveLaterRaster) {
        boolean directOutputAvailable = directOutputExperiment && !directOutputFailed;
        boolean verifyNativeOutput = directOutputAvailable && (submittingPass0 || retainedTerrainColorForDirectOutput);
        boolean checkNativeAlpha = directOutputAvailable && interop.colorOutputMarked();
        if (interop.getTexture() == 0 || interop.getDepthTexture() == 0) {
            if (verifyNativeOutput) directOutputHostFallbacks++;
            return false;
        }
        if (verifyNativeOutput && !checkNativeAlpha) {
            directOutputHostFallbacks++;
            if (godforge != null) godforge.drawDeferredOverlays();
            return false;
        }
        float hostFar = hostFarPlane > 0f ? hostFarPlane : camera.parameters().farPlane;
        if (submittingPass0) {
            var params = camera.parameters();
            int visibleParts = entityParts;
            if (stagedPlayerShadowParts != 0) {
                if (!entityCaptureReady) return false;
                visibleParts = EarlyPlayerShadow.visibleParts(stagedPlayerShadowParts,
                        worldEntities.offFrustumParts(), entityParts);
                if (visibleParts < 0) return false;
                if (!stagedEntities && (visibleParts != 0 || chestParts != 0)) return false;
            }
            if (stagedEntities && !earlyProbe.published(visibleParts, chestParts)) return false;
            boolean waterOk = waterAllowed(Minecraft.getMinecraft());
            boolean glassOk = glassAllowed(Minecraft.getMinecraft());
            boolean coverageOk = pass0OwnedOptics
                    ? directTerrainCoverage.test((x, y, z, owner, buildTime) -> {
                        var o = terrain.sectionOwnership(x, y, z, owner, buildTime, waterOk, glassOk);
                        return o == ChunkManager.SectionOwnership.OPAQUE_ONLY
                                || o == ChunkManager.SectionOwnership.OWNED_OPTICS;
                    }) && (pass0TranslucentBuilds.isEmpty()
                            || terrain.translucentCoverage(pass0TranslucentBuilds, waterOk, glassOk)
                                    == ChunkManager.TranslucentCoverage.OWNED)
                    : directTerrainCoverage.test(terrain::coversOpaqueWithoutOptics);
            if (terrainSections == 0 || keepHostDepth || preserveLaterRaster
                    || !pass0Images(target, images.width, images.height, images.depthWidth, images.depthHeight)
                    || (!stagedEntities && !pass0OwnedOptics
                            && (images.depthWidth != target.width() || images.depthHeight != target.height()))
                    || !coverageOk
                    || !composite.drawPass0(target, interop.getTexture(), interop.getDepthTexture(),
                            params.nearPlane, hostFar)) return false;
            // A rejected entity publication, stale coverage or failed Pass 0 draw never published a shadow.
            if (pathStats != null && stagedPlayerShadowParts != 0) pathStats.shadowPublished();
            if (stagedEntities && earlyProbe.machineScene()) machineCandidates++;
            if (pass0OwnedOptics) {
                pass0OpticsCandidates++;
                if (pathStats != null) pathStats.pass0Optics();
            }
            pass0Target = target;
            pass0OutputCandidates++;
            if (images.depthWidth != target.width() || images.depthHeight != target.height()) reducedPass0Candidates++;
            compositedFrames++;
            gtswnPass0CandidateThisFrame = true;
            return true;
        }
        if (DIAGNOSTICS && compositedFrames == 30) logFrame(images);
        boolean requireTerrainCoverage = PRIMARY_SCENE && RemixClient.angelicaLoaded();
        int shapeDepth = preparedMaskTarget == target ? preparedShapeDepth : prepareShapeDepth(target, requireTerrainCoverage);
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
        int previewDepth = composite.terrainPreviewDepth(target);
        if (angelicaTerrainCoverage != null && previewDepth != 0) {
            composite.setSectionColorCoverage(sectionColorCoverage, params, camera.originX(), camera.originZ());
        }
        var handoff = tessellatorColor != null && tessellatorColor.attempted() ? tessellatorColor : null;
        var deferred = !preserveLaterRaster ? null : preparedMaskTarget == target
                ? preparedDeferred : prepareDeferredTranslucentComposite(target, previewDepth);
        boolean seedNativeDepth = SEED_REMIX_DEPTH && requireTerrainCoverage && preserveLaterRaster
                && !EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW
                && images.depthWidth == target.width() && images.depthHeight == target.height();
        var output = checkNativeAlpha ? TerrainComposite.WorldOutput.CHECK_ALPHA : TerrainComposite.WorldOutput.HYBRID;
        boolean allowShapeColor = false;
        if (directOutputAvailable && checkNativeAlpha) {
            boolean needsHost = directTerrainCoverage == null || !preserveLaterRaster || keepHostDepth
                    || previewDepth == 0 || terrainSections == 0;
            boolean hasHostOptics = cameraUnderwater
                    || deferredTranslucencyFailed || !deferredPass.permitsDirect()
                    || primaryTerrainHasHostOptics
                    || (deferred != null && deferred.fallbackMask() != 0)
                    || !deferredFallbackGeometry.isEmpty()
                    || !unresolvedTranslucency.isEmpty()
                    || (coveredHostTranslucency && deferred == null);
            boolean hasOwnedOptics = !hasHostOptics && (coveredHostTranslucency || deferred != null
                    || !terrain.visibleClearGlass().isEmpty() || primaryTerrainHasOwnedOptics);
            if (pathStats != null) {
                pathStats.late(hasHostOptics || hasOwnedOptics, shapeDepth != 0, needsHost, weather.hasPendingDraws());
                pathStats.lateOwnedOptics(hasOwnedOptics, hasHostOptics);
            }
            boolean protectHost = requireHostTileProof && TerrainComposite.REGIONAL_DIRECT && DIRECT_OWNED_OPTICS && !seedNativeDepth;
            boolean mixed = TerrainComposite.MIXED_OPTICS_REGIONS && DIRECT_OWNED_OPTICS && !needsHost && !seedNativeDepth
                    && !weather.hasPendingDraws() && composite.hasDepthOnlyTerrainPreview(target)
                    && canCheckMixedOptics(deferred);
            boolean directEligible = !needsHost && (!requireHostTileProof || protectHost) && !weather.hasPendingDraws()
                    && (!hasHostOptics || mixed) && (DIRECT_OWNED_OPTICS || (!hasOwnedOptics && shapeDepth == 0));
            if (directEligible && imagesColorMatchesTarget(images, target) && supportsAtmosphere(Minecraft.getMinecraft())
                    && directTerrainCoverage.test(!mixed ? terrain::coversOpaque
                            : deferred == null ? this::coversHostMaskedTerrain : this::coversMixedTerrain)) {
                output = mixed && deferred == null ? TerrainComposite.WorldOutput.DIRECT_HOST_REGIONS
                        : mixed ? TerrainComposite.WorldOutput.DIRECT_OPAQUE_REGIONS
                        : protectHost ? TerrainComposite.WorldOutput.DIRECT_UNCHANGED_HOST
                        : TerrainComposite.WorldOutput.DIRECT_IF_COVERED;
                var game = Minecraft.getMinecraft();
                allowShapeColor = !mixed && !protectHost && keepTileModelColor && !keepBlockEntityBackground
                        && onlyViewer(game.theWorld.loadedEntityList, game.renderViewEntity);
                directOutputCandidates++;
            }
        }
        if (!distantWaterFailed && !distantScene.waterMasks().isEmpty()) {
            try {
                if (distantWaterMask == null) distantWaterMask = new GeometryDepthMask();
                int front = distantWaterMask.renderDistantWater(target.width(), target.height(), camera, distantScene.waterMasks());
                composite.distantWater(front, params, waterDaylight(Minecraft.getMinecraft()), number(Option.WATER_SCATTERING) / 100f);
            } catch (RuntimeException | LinkageError error) {
                distantWaterFailed = true;
                RemixClient.LOG.warn("RTX distant water mask unavailable, retaining DH fallback", error);
            }
        }
        composite.setViewModelEffects(heldTorchEffects != null && heldTorchEffects.lastFirstPersonQuads() > 0);
        if (!composite.drawTerrain(target, interop.getTexture(), interop.getDepthTexture(), params.nearPlane,
                hostFar, keepHostDepth, shapeDepth, leafDepth, handoff, preserveLaterRaster,
                requireTerrainCoverage, deferred, seedNativeDepth, output,
                weather.hasPendingDraws() ? TerrainComposite.RasterAccess.WEATHER
                        : TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, allowShapeColor)) {
            if (verifyNativeOutput) directOutputHostFallbacks++;
            if (godforge != null) godforge.drawDeferredOverlays();
            return false;
        }
        // A pending distant section must not switch the full-screen water overlay back on.
        underwaterComposited = UnderwaterLook.ownsOverlay(underwaterLook.active(), previewDepth, terrainSections,
                composite.matchedTerrain(), primaryTerrainCovered, partialTerrainVisible);
        if (weather.hasPendingDraws()) {
            int weatherColor = weather.needsSceneColor(target) ? composite.weatherHostColor() : 0;
            weather.draw(target, interop.getTexture(), interop.getDepthTexture(),
                    composite.weatherWorldDepth(), weatherColor, checkNativeAlpha,
                    weatherColor != 0 && composite.weatherColorIsComposite());
        }
        if (godforge != null) godforge.drawDeferredOverlays();
        if (deferred != null) {
            if (deferred.hostDepthOnly() && deferred.hostDrawCaptured()) translucentDepthOnlyFrames++;
            if (!deferredWaterGeometry.isEmpty()) deferredWaterFrames++;
            if (!deferredGlassGeometry.isEmpty()) deferredGlassFrames++;
            if (!terrain.visibleClearGlass().isEmpty()) clearGlassFrames++;
        }
        if (handoff != null) tessellatorHandoffs += handoff.commit();
        if (entityDepthOnlyParts > 0) entityDepthOnlyFrames++;
        if (primaryTerrainCovered && previewDepth != 0) primaryTerrainFrames++;
        if (++compositedFrames == 1) {
            RemixClient.LOG.info("RTX Remix submitted its first terrain frame ({} sections).", terrainSections);
        }
        gtswnCompositedThisFrame = true;
        return true;
    }

    private void configurePrimaryRayQuery() {
        try {
            var result = primaryRayQuery.advance(compositedFrames, !pendingGraphics.isEmpty(),
                    api::getConfigVariableResolved, api::setConfigVariable);
            if (result == PrimaryRayQuery.Result.WAIT) return;
            if (result == PrimaryRayQuery.Result.APPLIED) {
                RemixClient.LOG.info("Verified RTX G-buffer Ray Query (RGS) after preset application.");
            } else if (result == PrimaryRayQuery.Result.NOT_APPLIED) {
                RemixClient.LOG.warn("RTX G-buffer mode did not resolve to RGS. Retaining Runtime choice.");
            }
        } catch (RuntimeException | LinkageError ex) {
            RemixClient.LOG.warn("Keeping the Runtime's G-buffer execution mode.", ex);
        }
        primaryRayQuery = null;
    }

    static boolean shouldRequestNativePresent(String configuredProperty) {
        if (configuredProperty == null || configuredProperty.isBlank()) return true;
        return Boolean.parseBoolean(configuredProperty.trim());
    }

    static boolean shouldUseNativePresent(String configuredProperty, boolean presentHookSeen, boolean borderlessFullscreen) {
        return shouldRequestNativePresent(configuredProperty) && presentHookSeen && borderlessFullscreen;
    }

    private static boolean imagesColorMatchesTarget(InteropInfo images, CompositeDepthFrame.Target target) {
        return images.width == target.width() && images.height == target.height()
                && images.depthWidth > 0 && images.depthHeight > 0;
    }

    private boolean pass0Images(CompositeDepthFrame.Target target, int width, int height, int dw, int dh) {
        return target != null && width == target.width() && height == target.height()
                && pass0Resolution(width, height, dw, dh, REDUCED_PASS0 && !distantTerrain);
    }

    static boolean pass0Resolution(int width, int height, int dw, int dh, boolean reduced) {
        if (dw <= 0 || dh <= 0 || dw > width || dh > height) return false;
        if (dw == width && dh == height) return true;
        // Restrict the experimental depth handoff to proportional scales of at least 1/2.
        return reduced && dw * 2L >= width && dh * 2L >= height
                && Math.abs((long) dw * height - (long) dh * width) <= Math.max(width, height);
    }

    private boolean previousImagesMatchTarget(CompositeDepthFrame.Target target) {
        return target != null && outputWidth == target.width() && outputHeight == target.height()
                && traceWidth == target.width() && traceHeight == target.height();
    }

    private boolean canCheckMixedOptics(TerrainComposite.DeferredTranslucency deferred) {
        // Only a verified host-only draw can defer its mask. A missing physical mask
        // after a failed or empty draw must never be reclassified as host-only.
        if (!deferredPass.capturedMixed() || deferredTranslucencyFailed || distantTerrain || cameraUnderwater
                || !primaryTerrainCovered || !coveredHostTranslucency || deferredFallbackGeometry.isEmpty()
                || !unresolvedTranslucency.isEmpty()) return false;
        boolean physical = deferred != null;
        if (physical) {
            if (!deferred.hostDrawCaptured() || !deferred.writesDepth() || deferred.hostDepthOnly()
                    || deferred.fallbackMask() == 0 || deferred.mask() == 0) return false;
        } else if (hostRegionsFailed || translucentDepthOnly || !RemixClient.angelicaLoaded()
                || !deferredWaterGeometry.isEmpty() || !deferredGlassGeometry.isEmpty()
                || !terrain.visibleClearGlass().isEmpty()) return false;
        return assessWaterAllowed == waterAllowed(Minecraft.getMinecraft())
                && assessGlassAllowed == glassAllowed(Minecraft.getMinecraft())
                && terrain.canMaskHostTranslucency(deferredTranslucentBuilds,
                        physical && assessWaterAllowed, physical && assessGlassAllowed);
    }

    private boolean coversHostMaskedTerrain(int x, int y, int z, Object owner, int version) {
        // With no physical mask, even a live section with native optics must veto direct output.
        return switch (terrain.sectionOwnership(x, y, z, owner, version, false, false)) {
            case OPAQUE_ONLY, MASKED_HOST_OPTICS -> true;
            default -> false;
        };
    }

    private boolean coversMixedTerrain(int x, int y, int z, Object owner, int version) {
        return switch (terrain.sectionOwnership(x, y, z, owner, version, assessWaterAllowed, assessGlassAllowed)) {
            case OPAQUE_ONLY, OWNED_OPTICS, MASKED_HOST_OPTICS -> true;
            default -> false;
        };
    }

    private TerrainComposite.DeferredTranslucency prepareDeferredTranslucentComposite(CompositeDepthFrame.Target target,
            int previewDepth) {
        boolean clearGlass = previewDepth != 0 && !terrain.visibleClearGlass().isEmpty();
        boolean waterDrawn = !deferredWaterGeometry.isEmpty();
        boolean glassDrawn = !deferredGlassGeometry.isEmpty();
        boolean glass = clearGlass || glassDrawn;
        if (!glass && !waterDrawn) return null;
        try {
            boolean celeritas = RemixClient.angelicaLoaded();
            int mask = 0;
            int waterPass = 0;
            var context = new P0FOpticsDepthPolicy.Context(
                    celeritas, cameraUnderwater, distantTerrain, deferredTranslucencyFailed,
                    primaryTerrainCovered, previewDepth != 0, translucentDepthOnly, coveredHostTranslucency,
                    waterDrawn, glassDrawn, clearGlass,
                    !deferredFallbackGeometry.isEmpty(), !unresolvedTranslucency.isEmpty());
            var decision = P0FOpticsDepthPolicy.decide(deferredPass, OPTICS_DEPTH_FLAGS, context,
                    () -> {
                        if (specialMask == null) specialMask = new GeometryDepthMask();
                        return specialMask.outsideView(camera, terrain.visibleClearGlass());
                    },
                    () -> composite.translucentPassDepth(target));
            var fallbackReason = decision.fallbackReason();
            if (decision.reusesPassDepth()) {
                int captured = decision.capturedDepth();
                if (decision.source() == DeferredTranslucentPass.DepthSource.WATER_WITH_CLEAR_GLASS) {
                    // Keep clear cutouts separate. A missing mask must fall back
                    // to the combined geometry pass, never a water-only result.
                    if (specialMask == null) specialMask = new GeometryDepthMask();
                    mask = specialMask.renderPhysicalTranslucency(target.width(), target.height(), camera,
                            List.of(), List.of(), terrain.visibleClearGlass(), previewDepth, false);
                    if (mask != 0) waterPass = captured;
                    else fallbackReason = P0FOpticsDepthPolicy.FallbackReason.CLEAR_GLASS_MASK_FAILED;
                } else {
                    mask = captured;
                }
                if (mask != 0) {
                    glass = decision.classifyAsGlass();
                    if (pathStats != null) {
                        pathStats.passDepthReused(decision.source());
                        if (decision.cutoutsOutside()) pathStats.offscreenCutouts();
                    }
                }
            }
            if (mask == 0) {
                if (specialMask == null) specialMask = new GeometryDepthMask();
                // The geometry fallback may hit a cached mask or find no visible sections.
                int beforeDraws = specialMask.lastSectionDrawCalls();
                long beforeHits = specialMask.reusedTranslucentMasks();
                mask = glass ? specialMask.renderPhysicalTranslucency(target.width(), target.height(), camera,
                        deferredWaterGeometry, deferredGlassGeometry, terrain.visibleClearGlass(), previewDepth, !celeritas)
                        : specialMask.renderWater(target.width(), target.height(), camera, deferredWaterGeometry, !celeritas);
                if (pathStats != null) {
                    pathStats.passDepthFallback(fallbackReason, specialMask.lastSectionDrawCalls() - beforeDraws,
                            specialMask.reusedTranslucentMasks() != beforeHits);
                }
            }
            if (mask == 0) return null;
            int fallback = 0;
            if (!deferredFallbackGeometry.isEmpty() || !unresolvedTranslucency.isEmpty()) {
                fallback = renderFallbackMask(target, !celeritas);
            }
            return new TerrainComposite.DeferredTranslucency(mask, fallback, celeritas, glass, coveredHostTranslucency,
                    camera.parameters(),
                    waterDaylight(Minecraft.getMinecraft()), number(Option.WATER_SCATTERING) / 100f, translucentDepthOnly,
                    false, waterPass);
        } catch (RuntimeException | LinkageError error) {
            failDeferredTranslucency(error);
            return null;
        }
    }

    private int renderHostRegionMask(CompositeDepthFrame.Target target) {
        try {
            return renderFallbackMask(target, false);
        } catch (RuntimeException | LinkageError error) {
            hostRegionsFailed = true;
            if (fallbackTranslucencyMask != null) fallbackTranslucencyMask.invalidateCache();
            RemixClient.LOG.warn("RTX host-only region check unavailable. Keeping the full host draw.", error);
            return 0;
        }
    }

    private int renderFallbackMask(CompositeDepthFrame.Target target, boolean forgeExpansion) {
        if (fallbackTranslucencyMask == null) fallbackTranslucencyMask = new GeometryDepthMask();
        return fallbackTranslucencyMask.renderTranslucentFallback(target.width(), target.height(), camera,
                deferredFallbackGeometry, unresolvedTranslucency, forgeExpansion);
    }

    boolean wantsChestCapture() { return chestCaptureReady; }

    boolean wantsGodforgeCapture() { return godforgeCaptureReady; }

    boolean canDeferGodforgeOverlays() {
        return godforgeCaptureReady && godforge != null && PRIMARY_SCENE;
    }

    void deferGodforgeOverlay(Runnable draw) {
        if (!canDeferGodforgeOverlays()) return;
        godforge.deferOverlay(draw);
    }

    boolean wantsWorldEntityCapture() { return entityCaptureReady; }

    void captureGodforgeRing(TileEntity owner, Object ringVao, Matrix4fc ringMatrix) {
        if (!godforgeCaptureReady || godforge == null) return;
        try {
            godforge.captureRing(owner, ringVao, ringMatrix, camera);
        } catch (RuntimeException | LinkageError error) {
            disableGodforge(error);
        }
    }

    void captureGodforgeStarLight(TileEntity owner) {
        if (!godforgeCaptureReady || godforge == null) return;
        try {
            godforge.captureStarLight(owner);
        } catch (RuntimeException | LinkageError error) {
            disableGodforge(error);
        }
    }

    private int submitGodforgeParts(Minecraft game) {
        if (godforge == null) return 0;
        if (godforgeCaptureReady) {
            try {
                return godforge.submit(game.theWorld, camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                disableGodforge(error);
            }
        }
        godforge.clearWorld();
        return 0;
    }

    private void disableGodforge(Throwable error) {
        godforgeFailed = true;
        godforgeCaptureReady = false;
        if (godforge != null) godforge.discardCapture();
        RemixClient.LOG.warn("RTX Remix Forge of the Gods capture unavailable. Using the mod renderer.", error);
    }

    void captureShaderVao(Object owner, Object shaderHandle, Matrix4fc modelMatrix, Object vao) {
        if (!shaderVaoCaptureReady || shaderVaos == null || isCaptureOnlyActive()) return;
        try {
            String mteClass = WorldEntityCapture.extractGtMetaTileClass(owner);
            shaderVaos.capture(owner, mteClass, shaderHandle, modelMatrix, vao, camera);
        } catch (RuntimeException | LinkageError error) {
            disableShaderVao(error);
        }
    }

    private int submitShaderVaoParts(Minecraft game) {
        if (shaderVaos == null) return 0;
        if (shaderVaoCaptureReady) {
            try {
                return shaderVaos.submit(game.theWorld, camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                disableShaderVao(error);
            }
        }
        shaderVaos.clearWorld();
        return 0;
    }

    private void disableShaderVao(Throwable error) {
        shaderVaoFailed = true;
        shaderVaoCaptureReady = false;
        if (shaderVaos != null) shaderVaos.discardCapture();
        RemixClient.LOG.warn("RTX Remix GT5/TST/GTNL Shader-VAO capture unavailable. Using the mod renderer.", error);
    }

    boolean captureWorldModel(Object owner, ModelRenderer model, float scale, boolean allowDepthOnly) {
        var proof = worldEntities.earlyShadow();
        int before = proof == null || model.cubeList.isEmpty() ? -1 : proof.checkpoint();
        try {
            // Keep the full-color fallback layer during EarlyEntityProbe learning frames so
            // VerifiedEntityLayer approves the exact layer that queuePass0Fallback submits later.
            boolean depthOnly = allowDepthOnly && wantsAngelicaEntityDepthOnly()
                    && (stagedEntities || earlyProbe == null || !earlyProbe.owns(owner));
            return worldEntities.captureModel(owner, model, scale, cameraCapture, camera, depthOnly);
        } catch (RuntimeException | LinkageError error) {
            disableWorldEntityCapture(error);
            return false;
        } finally {
            if (before >= 0) proof.verifyDraw(before);
        }
    }

    boolean captureSimpleSkinLayer(Object owner, CapturedEntityGeometry geometry) {
        var proof = worldEntities.earlyShadow();
        int before = proof == null ? -1 : proof.checkpoint();
        try {
            return worldEntities.captureSkinLayer(owner, geometry, cameraCapture, camera);
        } catch (RuntimeException | LinkageError error) {
            disableWorldEntityCapture(error);
            return false;
        } finally {
            if (proof != null) proof.verifyDraw(before);
        }
    }

    boolean captureWorldItemIn2D(Object owner, float u1, float v1, float u2, float v2,
            int iconWidth, int iconHeight, float thickness) {
        var proof = worldEntities.earlyShadow();
        int before = proof == null ? -1 : proof.checkpoint();
        try {
            return worldEntities.captureItemIn2D(owner, u1, v1, u2, v2, iconWidth, iconHeight, thickness,
                    cameraCapture, camera);
        } catch (RuntimeException | LinkageError error) {
            disableWorldEntityCapture(error);
            return false;
        } finally {
            if (proof != null) proof.verifyDraw(before);
        }
    }

    void recordHeldTorch(Object owner, float thickness) {
        if (heldTorchEffects == null || heldTorchEffectsFailed || worldEntities == null || !entityCaptureReady) return;
        boolean angelica = RemixClient.angelicaLoaded();
        int depthFunc = angelica ? GLSMQueries.glGetInteger(GL_DEPTH_FUNC) : glGetInteger(GL_DEPTH_FUNC);
        if (depthFunc == GL_EQUAL) return;
        boolean firstPerson = isFirstPersonOwner(owner);
        boolean hiddenShadowModel = !firstPerson && worldEntities.isOffFrustumActive()
                && worldEntities.offFrustumCategory() == OffFrustumEntityPass.FIRST_PERSON_PLAYER_CATEGORIES;
        var pose = firstPerson
                ? cameraCapture.currentViewModelToScene(camera)
                : cameraCapture.currentModelToScene(camera);
        heldTorchEffects.recordHeldTorch(owner, pose, -thickness * 0.5f, firstPerson, hiddenShadowModel, camera);
    }

    boolean captureEndPortal(TileEntityEndPortal tile) {
        if (endPortals == null || endPortalFailed || !entityCaptureReady || isCaptureOnlyActive()) return false;
        try {
            return endPortals.capture(tile);
        } catch (RuntimeException | LinkageError error) {
            endPortalFailed = true;
            endPortals.clearWorld();
            RemixClient.LOG.warn("RTX Remix native End Portal capture failed. Keeping host renderer.", error);
            return false;
        }
    }

    void renderGtswnLinkNodeVisuals(Minecraft game, RenderWorldLastEvent event, Runnable hostDraw) {
        renderGtswnBatch(game, event, BatchKind.LINK_NODES, hostDraw);
    }

    void renderGtswnQuantumParticles(Minecraft game, RenderWorldLastEvent event, Runnable hostDraw) {
        renderGtswnBatch(game, event, BatchKind.QUANTUM_PARTICLES, hostDraw);
    }

    private void renderGtswnBatch(Minecraft game, RenderWorldLastEvent event, BatchKind kind, Runnable hostDraw) {
        if (gtswnWireless == null || game == null || game.theWorld == null) {
            hostDraw.run();
            return;
        }
        gtswnWireless.markMixinObserved(kind);
        boolean submitted = gtswnWireless.hasSubmittedThisFrame();
        boolean batchSubmitted = submitted && gtswnWireless.ownsSubmittedBatch(kind, game.theWorld);
        boolean hasLateCapture = !submitted && worldFrame.hasLateOpaqueCapture();
        var target = currentCompositeTarget(game.getFramebuffer());
        // When RenderWorldLastEvent runs before final late submission, the stock first-person hand
        // pass (checkpointBeforeHand -> EntityRenderer.renderHand -> glClear(GL_DEPTH_BUFFER_BIT))
        // clears host world depth before afterFirstPersonItem submits, so a deferred replay cannot
        // be guaranteed across all failure exits. Keep lateRecoveryGuaranteed=false so the host
        // draws immediately with valid world depth while native geometry is disabled for this batch.
        GtswnBatchCommitter.executeHostCallback(
                gtswnReplayingHostFallback, isCaptureOnlyActive(),
                submitted, gtswnPass0CandidateThisFrame, gtswnCompositedThisFrame, batchSubmitted,
                hasLateCapture, false, false,
                draw -> pass0Target != null && pass0Target.equals(target)
                        && runUnderPass0Fallback(pass0Target, draw),
                () -> gtswnWireless.forceHostFallbackForFrame(kind),
                () -> runGtswnHostFallback(hostDraw));
    }

    private boolean runUnderPass0Fallback(CompositeDepthFrame.Target target, Runnable hostDraw) {
        gtswnReplayingHostFallback = true;
        try {
            return composite.drawPass0Fallback(target, hostDraw);
        } finally {
            gtswnReplayingHostFallback = false;
        }
    }

    private void runGtswnHostFallback(Runnable hostDraw) {
        gtswnReplayingHostFallback = true;
        try {
            hostDraw.run();
        } finally {
            gtswnReplayingHostFallback = false;
        }
    }

    Object chestDepthOnlyMaterial(Object material) {
        return wantsAngelicaEntityDepthOnly() ? AngelicaTemplateCapture.toDepthOnlyMaterial(material) : material;
    }

    Object prepareInstancedTemplateMaterial(Object owner, Object template, ResourceLocation texture, Object material) {
        if (templateCaptureFailed || !wantsAngelicaEntityDepthOnly()) return material;
        try {
            if (!RemixClient.canCheckpointWorldRaster()) return material;
            if (angelicaTemplates == null) angelicaTemplates = new AngelicaTemplateCapture(worldEntities, cameraCapture, camera);
            return angelicaTemplates.prepareDepthOnlyMaterial(owner, template, texture, material);
        } catch (RuntimeException | LinkageError error) {
            templateCaptureFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot import Angelica's cached geometry.", error);
            return material;
        }
    }

    Object captureAngelicaTemplate(Object owner, Object template, ResourceLocation texture, Object material,
            boolean usesTextureMatrix, boolean tesr, boolean depthOnlyQueued) {
        var proof = worldEntities.earlyShadow();
        int before = proof == null ? -1 : proof.checkpoint();
        try {
            if (templateCaptureFailed || !RemixClient.canCheckpointWorldRaster()) return material;
            if (angelicaTemplates == null) angelicaTemplates = new AngelicaTemplateCapture(worldEntities, cameraCapture, camera);
            boolean allowDepthOnly = tesr && wantsAngelicaEntityDepthOnly() && !isCaptureOnlyActive();
            var effective = angelicaTemplates.capture(owner, template, texture, material, usesTextureMatrix, tesr,
                    allowDepthOnly);
            if ((tesr && effective != material) || (!tesr && depthOnlyQueued)) entityDepthOnlyParts++;
            return effective;
        } catch (RuntimeException | LinkageError error) {
            if (proof != null) {
                proof.reject();
                return material;
            }
            templateCaptureFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot import Angelica's cached geometry.", error);
            return material;
        } finally {
            if (proof != null) proof.verifyDraw(before);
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

    void markEntitySeenInFrustum(Object owner) {
        if (worldEntities != null && !worldEntities.isOffFrustumActive()) {
            worldEntities.markSeenInFrustum(owner);
        }
    }

    boolean isCaptureOnlyActive() {
        return worldEntities != null && worldEntities.isOffFrustumActive();
    }

    void captureOffFrustumEntities(Minecraft game, float partialTicks) {
        if (stagedPlayerShadowParts != 0) return; // the early sweep has already run and consumed this frame
        if (offFrustumEntities == null || !entityCaptureReady || entityCaptureFailed || worldEntities == null) return;
        offFrustumEntities.sweep(game, partialTicks, camera, worldEntities, chestCaptureReady ? chests : null,
                terrain::ownsEntityLight, terrain.firstPersonLightConstraints());
    }

    int drawWorldTessellator(Object owner, TessellatorAccessor batch, IntSupplier draw) {
        if (worldEntities != null && worldEntities.isOffFrustumActive()) {
            var proof = worldEntities.earlyShadow();
            int before = proof == null || batch.remixGtnh$usedInts() == 0 ? -1 : proof.checkpoint();
            captureWorldTessellator(owner, batch, null);
            if (before >= 0) proof.verifyDraw(before);
            batch.remixGtnh$setDrawing(false);
            batch.remixGtnh$resetDraw();
            return 0;
        }
        boolean candidate = tessellatorColor != null && tessellatorColor.hasCandidateSlot()
                && batch.getClass().equals(Tessellator.class)
                && batch.remixGtnh$primitive() == GL_QUADS
                && tessellatorColor.canWithhold(
                        currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer()));
        var captured = captureWorldTessellator(owner, batch, candidate ? tessellatorColor.publicationReceipt() : null);
        if (owner instanceof net.minecraft.tileentity.TileEntityBeacon
                && captured == WorldEntityCapture.BatchCapture.BLENDED) {
            // Skip host Pass 2 (blended outer glow sheath) once captured into RTX so it does not
            // stain rasterColor around the core and punch a dark ring through the RTX bloom halo.
            batch.remixGtnh$setDrawing(false);
            batch.remixGtnh$resetDraw();
            return 0;
        }
        if (candidate && captured == WorldEntityCapture.BatchCapture.DEPTH_WRITING) {
            return tessellatorColor.drawDepthOnly(draw);
        }
        return draw.getAsInt();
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
                afterEntities(game);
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
        if (worldEntities.earlyShadow() != null) {
            worldEntities.earlyShadow().reject();
            return;
        }
        entityCaptureReady = false;
        entityCaptureFailed = true;
        worldEntities.discardCapture();
        RemixClient.LOG.warn("RTX Remix world entity capture unavailable. Using the game's entity renderer.", error);
    }

    private void disableEarlyEntities(Throwable error) {
        earlyEntityFailed = true;
        earlyProbe.invalidate();
        earlyProbe.reset();
        RemixClient.LOG.warn("Pass 0 entity experiment unavailable. Keeping host model draws.", error);
    }

    boolean separateAnimal(Object owner) {
        return checkEntityLayers() && earlyProbe.separateAnimal(owner);
    }

    boolean checkEntityLayers() {
        return DIRECT_ENTITIES && earlyProbe != null && !earlyEntityFailed;
    }

    boolean drawEntityFallback(ResourceLocation texture, Object layer, Runnable draw) {
        var proof = earlyProbe.layerFor(texture, layer, stagedEntities);
        if (!stagedEntities || proof == null || !proof.accepts(layer) || pass0Target == null
                || !pass0Target.equals(currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer()))) return false;
        if (!composite.drawPass0Fallback(pass0Target, draw)) return false;
        proof.handled();
        conditionalLayers++;
        return true;
    }

    // Angelica queues a batch here. Keep its fallback commands but do not capture the model twice.
    boolean queuePass0Fallback(Object owner) {
        if (!stagedEntities || !earlyProbe.owns(owner)) return false;
        if (pass0Target != null) earlyProbe.arm(owner);
        return true;
    }

    void observeChestDispatch(TileEntity tile) {
        if (earlyProbe != null) earlyProbe.dispatched(tile);
    }

    boolean captureChest(TileEntity chest, ModelChest model, ResourceLocation textureLocation) {
        int textureId;
        if (textureLocation != null) {
            // Cached TESRs can queue draws for a named texture before it is bound.
            var texture = Minecraft.getMinecraft().getTextureManager().getTexture(textureLocation);
            if (texture == null) {
                if (earlyProbe != null) earlyProbe.unresolved(chest);
                return false;
            }
            textureId = texture.getGlTextureId();
        } else {
            textureId = RemixClient.angelicaLoaded() ? GLSMTextures.getBoundTextureForServerState()
                    : glGetInteger(GL_TEXTURE_BINDING_2D);
        }
        if (textureId <= 0) return false;
        var pose = cameraCapture.currentModelToScene(camera);
        if (earlyProbe != null) earlyProbe.observeChest(chest, pose, model, worldEntities, textureId);
        boolean captured = chests.capture(chest, model, textureId, pose,
                camera.originX(), camera.originZ());
        if (!captured || !wantsAngelicaEntityDepthOnly()) return false;
        if (!stagedEntities && earlyProbe != null && earlyProbe.owns(chest)) return false;
        var world = Minecraft.getMinecraft().theWorld;
        if (world == null || chest.getWorldObj() != world
                || world.getTileEntity(chest.xCoord, chest.yCoord, chest.zCoord) != chest) return false;
        if (textureLocation == null && (GLSMEnable.glIsEnabled(GL_BLEND)
                || !GLSMEnable.glIsEnabled(GL_DEPTH_TEST) || !GLSMQueries.glGetBoolean(GL_DEPTH_WRITEMASK))) {
            return false;
        }
        entityDepthOnlyParts++;
        return true;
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

    void afterEntities(Minecraft game) {
        if (SAME_FRAME_SCENE) {
            if (tessellatorColor == null && !game.gameSettings.anaglyph
                    && !lateRasterCheckpointFailed && (chestCaptureReady || godforgeCaptureReady
                            || shaderVaoCaptureReady || entityCaptureReady
                            || (worldParticles != null && !particleCaptureFailed)
                            || waterAllowed(game) || glassAllowed(game))) {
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
                        interop.getDepthTexture(), params.nearPlane, hostFarPlane > 0f ? hostFarPlane : params.farPlane, depth);
            } catch (RuntimeException | LinkageError error) {
                disableChests(error);
            }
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

    boolean wantsNativeParticles() {
        return worldParticles != null && !particleCaptureFailed && worldFrame.hasLateOpaqueCapture();
    }

    boolean captureBlockOutline(Minecraft game, EntityPlayer player, MovingObjectPosition hit, int subID) {
        if (blockOutline == null || blockOutlineFailed || !worldFrame.hasLateOpaqueCapture()) return false;
        try {
            return BlockOutlineCapture.capture(blockOutline, game, camera, player, hit, subID);
        } catch (RuntimeException | LinkageError error) {
            blockOutlineFailed = true;
            blockOutline.clearWorld();
            RemixClient.LOG.warn("RTX Remix native block outline capture failed. Keeping host outline.", error);
            return false;
        }
    }

    boolean captureBlockDamage(RenderGlobal renderGlobal, Tessellator tess, EntityLivingBase viewer, float partialTicks) {
        if (blockDamage == null || blockDamageFailed || !worldFrame.hasLateOpaqueCapture()) return false;
        try {
            return blockDamage.capture(renderGlobal, tess, viewer, partialTicks, camera);
        } catch (RuntimeException | LinkageError error) {
            blockDamageFailed = true;
            blockDamage.clearWorld();
            RemixClient.LOG.warn("RTX Remix native block damage capture failed. Keeping host cracks.", error);
            return false;
        }
    }

    boolean captureEntityNameplate(RenderManager renderManager, FontRenderer fontRenderer, Entity entity,
            String label, double x, double y, double z, int maxDistance) {
        if (worldNameplates == null || nameplateFailed || !entityCaptureReady || isCaptureOnlyActive()) return false;
        try {
            return worldNameplates.capture(renderManager, fontRenderer, entity, label, x, y, z, maxDistance, camera);
        } catch (RuntimeException | LinkageError error) {
            nameplateFailed = true;
            worldNameplates.clearWorld();
            RemixClient.LOG.warn("RTX Remix native nameplate capture failed. Keeping host nameplates.", error);
            return false;
        }
    }

    boolean wantsNativeSignText() {
        return worldNameplates != null && !nameplateFailed && entityCaptureReady;
    }

    void captureSignText(FontRenderer fontRenderer, TileEntitySign sign, double x, double y, double z) {
        if (worldNameplates == null || nameplateFailed || !entityCaptureReady) return;
        try {
            worldNameplates.captureSignText(fontRenderer, sign, x, y, z, camera);
        } catch (RuntimeException | LinkageError error) {
            RemixClient.LOG.debug("RTX Remix sign text capture skipped.", error);
        }
    }

    void invalidateEntityTexture(int textureId) {
        if (worldEntities != null) {
            worldEntities.invalidateTexture(textureId);
            if (offFrustumEntities != null && !worldEntities.hasShadowSkin(textureId)) {
                offFrustumEntities.invalidateShadowSkin(textureId);
            }
        }
        if (shaderVaos != null) {
            shaderVaos.invalidateTexture(textureId);
        }
    }

    void tickWaterRapids(Minecraft game) {
        boolean rapidsEnabled = enabled(Option.WATER_RAPIDS) && worldParticles != null && !particleCaptureFailed;
        waterRapids.tick(game, rapidsEnabled);
    }

    void captureWorldParticles(net.minecraft.client.particle.EffectRenderer renderer,
            net.minecraft.entity.Entity viewer, float partialTicks, Runnable draw) {
        if (!wantsNativeParticles()) {
            draw.run();
            return;
        }
        try {
            worldParticles.captureAndRenderHostFallback(renderer, viewer, partialTicks, camera, draw);
        } catch (RuntimeException | LinkageError error) {
            particleCaptureFailed = true;
            worldParticles.clearWorld();
            RemixClient.LOG.warn("RTX Remix native particle capture failed. Falling back to host particles.", error);
            draw.run();
        }
    }

    void beforeRenderLast(Minecraft game, boolean stockHandCamera) {
        if (worldFrame.hasLateOpaqueCapture() && (!stockHandCamera || !wantsStockHand(game))) {
            firstPersonState = "beforeRenderLast(cam=" + stockHandCamera + "," + diagnoseWantsStockHand(game) + ")";
            submitCapturedScene(true);
        }
        gtswnRenderLastReached = true;
    }

    private boolean wantsStockHand(Minecraft game) {
        return CAPTURE_FIRST_PERSON && !handCheckpointFailed && entityCaptureReady
                && game.thePlayer != null && game.renderViewEntity == game.thePlayer
                && game.gameSettings.thirdPersonView == 0 && !game.gameSettings.hideGUI && !game.gameSettings.anaglyph
                && !game.thePlayer.isPlayerSleeping() && game.playerController != null
                && !game.playerController.enableEverythingIsScrewedUpMode() && RemixClient.canCheckpointWorldRaster();
    }

    private String diagnoseWantsStockHand(Minecraft game) {
        if (!CAPTURE_FIRST_PERSON) return "flag-off";
        if (handCheckpointFailed) return "checkpoint-failed";
        if (!entityCaptureReady) return "entityCaptureReady=false";
        if (game.thePlayer == null) return "no-player";
        if (game.renderViewEntity != game.thePlayer) return "viewEntity!=player";
        if (game.gameSettings.thirdPersonView != 0) return "3p=" + game.gameSettings.thirdPersonView;
        if (game.gameSettings.hideGUI) return "hideGUI";
        if (game.gameSettings.anaglyph) return "anaglyph";
        if (game.thePlayer.isPlayerSleeping()) return "sleeping";
        if (game.playerController == null) return "no-controller";
        if (game.playerController.enableEverythingIsScrewedUpMode()) return "screwedUpMode";
        if (!RemixClient.canCheckpointWorldRaster()) return "no-world-raster";
        return "ok";
    }

    void afterForgeHand(Minecraft game, boolean handled) {
        if (!worldFrame.hasLateOpaqueCapture()) return;
        if (!handled && wantsStockHand(game)) {
            try {
                var target = currentCompositeTarget(game.getFramebuffer());
                if (composite.checkpointBeforeHand(target)) {
                    firstPersonState = "checkpoint-ok";
                    return;
                }
                firstPersonState = "checkpoint-reject(" + composite.diagnoseLateRaster(target) + ")";
            } catch (RuntimeException | LinkageError error) {
                handCheckpointFailed = true;
                firstPersonState = "checkpoint-ex(" + error.getClass().getSimpleName() + ")";
                RemixClient.LOG.warn("RTX Remix cannot preserve the stock hand framebuffer.", error);
            }
        } else {
            firstPersonState = handled ? "forge-handled" : "afterForgeHand(" + diagnoseWantsStockHand(game) + ")";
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
        composite.setNativeHandOwned(false);
        try {
            if (!entityCaptureReady) {
                firstPersonState = "begin-no-entityCapture";
                return null;
            }
            if (!cameraCapture.captureHandProjection()) {
                firstPersonState = "bad-proj(" + cameraCapture.diagnoseProjection() + ")";
                return null;
            }
            boolean forceFallback = holdsDynamicMap(Minecraft.getMinecraft());
            worldEntities.beginFirstPersonCapture(forceFallback);
            firstPersonState = "capturing(map=" + forceFallback + ")";
            return worldEntities.viewModelOwner();
        } catch (RuntimeException | LinkageError error) {
            handCheckpointFailed = true;
            firstPersonState = "proj-ex(" + error.getClass().getSimpleName() + ")";
            RemixClient.LOG.warn("RTX Remix cannot read the first-person projection.", error);
            return null;
        }
    }

    private static boolean holdsDynamicMap(Minecraft game) {
        if (game == null || game.thePlayer == null) return false;
        var held = game.thePlayer.getHeldItem();
        if (held != null && held.getItem() instanceof net.minecraft.item.ItemMap) return true;
        var offhand = TerrainScene.readPlayerOffhand(game.thePlayer);
        return offhand != null && offhand.getItem() instanceof net.minecraft.item.ItemMap;
    }

    void afterFirstPersonItem() {
        boolean ownHand = NATIVE_FIRST_PERSON_HAND && worldEntities != null && worldEntities.canOwnFirstPersonHand();
        lastNativeHandOwned = ownHand;
        composite.setNativeHandOwned(ownHand);
        if (worldEntities != null) {
            firstPersonState = (ownHand ? "native" : "fallback")
                    + "(pending=" + worldEntities.pendingViewModelParts()
                    + ",fb=" + worldEntities.isFirstPersonFallbackRequired()
                    + ",rej=" + worldEntities.lastFirstPersonReject() + ")";
        }
        if (worldFrame.hasLateOpaqueCapture()) submitCapturedScene(true);
    }

    boolean lastNativeHandOwned() { return lastNativeHandOwned; }

    String firstPersonState() { return firstPersonState; }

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
            preparedMaskTarget = null;
            preparedDeferred = null;
            composite.discardLateRasterCheckpoint();
            clearDeferredTranslucency();
            chestCaptureReady = false;
            entityCaptureReady = false;
        }
    }

    int captureDeferredTranslucency(Minecraft game, IntSupplier draw, IntFunction<List<TerrainSection.Build>> builds) {
        return captureDeferredTranslucency(game, draw, builds, null);
    }

    void drawAngelicaTranslucency(Minecraft game, Runnable draw, TerrainSection.TranslucentDraw builds) {
        if (pass0Target != null && pass0TranslucentChecked
                && pass0Target.equals(currentCompositeTarget(game.getFramebuffer()))) {
            var match = pass0Translucency.compare(builds);
            if (match == TranslucentDrawList.Match.EMPTY) {
                translucentPassStatus = "pass0 empty translucency";
                skippedEmptyTranslucentDraws++;
                return;
            }
            if (match == TranslucentDrawList.Match.SAME && composite.drawPass0Fallback(pass0Target, draw)) {
                translucentPassStatus = "pass0 conditional fallback";
                pass0TranslucentFallbacks++;
                if (pathStats != null) pathStats.pass0Translucent();
                return;
            }
        }
        if (!worldFrame.hasLateOpaqueCapture() || deferredTranslucencyFailed) {
            translucentPassStatus = deferredTranslucencyFailed ? "capture disabled after error" : "no late scene capture";
            draw.run();
            return;
        }
        if (!waterAllowed(game) && !glassAllowed(game)) {
            deferredPass.requireHost();
            translucentPassStatus = "optics disabled for current view";
            draw.run();
            return;
        }
        if (!deferredPass.untouched()) {
            // Never overwrite the snapshot borrowed by the first draw. An extra empty pass writes nothing.
            if (lateTranslucency.emptyPass(builds)) {
                skippedEmptyTranslucentDraws++;
                return;
            }
            deferredPass.requireHost();
            translucentPassStatus = "multiple terrain draws";
            draw.run();
            return;
        }
        var planned = lateTranslucency.capture(builds);
        if (planned == null || planned.isEmpty()) {
            // Only a recognized, empty Celeritas pass can be omitted. Unknown lists still draw.
            if (planned == null) {
                deferredPass.requireHost();
                translucentPassStatus = "draw list mismatch";
                draw.run();
            } else {
                translucentPassStatus = "no transparent sections";
                skippedEmptyTranslucentDraws++;
            }
            return;
        }
        captureDeferredTranslucency(game, () -> {
            draw.run();
            return 1;
        }, ignored -> planned, ANGELICA_TRANSLUCENT_DEPTH_ONLY ? planned : null);
    }

    private int captureDeferredTranslucency(Minecraft game, IntSupplier draw,
            IntFunction<List<TerrainSection.Build>> builds, List<TerrainSection.Build> beforeDraw) {
        if (!worldFrame.hasLateOpaqueCapture() || deferredTranslucencyFailed) {
            translucentPassStatus = deferredTranslucencyFailed ? "capture disabled after error" : "no late scene capture";
            return draw.getAsInt();
        }
        boolean water = waterAllowed(game);
        boolean glass = glassAllowed(game);
        if (!water && !glass) {
            deferredPass.requireHost();
            translucentPassStatus = "optics disabled for current view";
            return draw.getAsInt();
        }
        if (!deferredPass.begin()) {
            // Retain the first depth-only draw for hybrid pixels whose later RGB and depth still match.
            translucentPassStatus = "multiple terrain draws";
            return draw.getAsInt();
        }
        CompositeDepthFrame.Capture<CompositeDepthFrame.Target> capture = null;
        List<TerrainSection.Build> ownedBuilds = null;
        String capturedStatus = "captured";
        try {
            var target = currentCompositeTarget(game.getFramebuffer());
            translucentPassStatus = "before-draw framebuffer unavailable (" + composite.diagnoseLateRaster(target) + ")";
            if (composite.canCaptureDeferredRaster(target)) {
                capture = worldFrame.beginDeferredTranslucent(target, () -> composite.captureDeferredTranslucency(target, false, false));
                translucentPassStatus = "frame target mismatch";
                if (capture != null && beforeDraw != null) {
                    if (!composite.matchedTerrain()) {
                        capturedStatus = "captured with host color (waiting for RTX terrain)";
                    } else if (composite.hasCoveredTerrainPreview(target) && (!distantTerrain || separateDistantLayers())) {
                        var coverage = terrain.translucentCoverage(beforeDraw, water, glass);
                        if (pathStats != null) pathStats.translucent(coverage);
                        if (coverage == ChunkManager.TranslucentCoverage.OWNED) {
                            ownedBuilds = beforeDraw;
                            capturedStatus = "captured depth-only";
                        } else {
                            capturedStatus = "captured with host color (translucent layer incomplete)";
                        }
                    } else {
                        capturedStatus = composite.hasCoveredTerrainPreview(target)
                                ? "captured with host color (distant fade active)"
                                : "captured with host color (primary terrain not ready)";
                    }
                }
            }
        } catch (RuntimeException | LinkageError error) {
            failDeferredTranslucency(error);
        }
        if (deferredTranslucencyFailed) ownedBuilds = null;
        int rendered = ownedBuilds == null ? draw.getAsInt() : drawAngelicaDepthOnly(draw);
        if (capture == null || deferredTranslucencyFailed || !deferredPass.capturing()) return rendered;
        try {
            var drawn = ownedBuilds == null ? builds.apply(rendered) : ownedBuilds;
            if (drawn == null || drawn.isEmpty()) {
                translucentPassStatus = drawn == null ? "draw list mismatch" : "no transparent sections";
                return rendered;
            }
            var target = currentCompositeTarget(game.getFramebuffer());
            translucentPassStatus = "after-draw framebuffer unavailable";
            boolean depthOnly = ownedBuilds != null;
            if (composite.canCaptureDeferredRaster(target) && worldFrame.finishDeferredTranslucent(capture, target,
                    () -> composite.captureDeferredTranslucency(target, true, depthOnly))) {
                deferredTranslucentBuilds = drawn;
                translucentDepthOnly = depthOnly;
                deferredPass.finish(terrain.translucentCoverage(drawn, water, glass));
                translucentPassStatus = capturedStatus;
            }
        } catch (RuntimeException | LinkageError error) {
            failDeferredTranslucency(error);
        }
        return rendered;
    }

    private void clearDeferredTranslucency() {
        coveredHostTranslucency = false;
        translucentDepthOnly = false;
        deferredTranslucentBuilds = List.of();
        lateTranslucency.clear();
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
        if (cameraUnderwater || game.theWorld.provider.hasNoSky) return 0f;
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
        if (atmosphere == null || !supportsAtmosphere(game) || cameraUnderwater || viewer.isInsideOfMaterial(Material.water)
                || viewer.isInsideOfMaterial(Material.lava)) {
            composite.setAerialPerspective(camera.parameters(), 0, 0f, 1f);
            return;
        }
        float skylight = cameraSkylight(game);
        float rain = game.theWorld.getRainStrength(partialTicks);
        float distanceScale = (float) Math.sqrt(12.0 / Math.max(4, game.gameSettings.renderDistanceChunks));
        float density = (0.0028f + 0.0028f * rain) * distanceScale * skylight * skylight * number(Option.FOG) / 100f;
        float effectiveSunY = Float.isFinite(atmosphereSunY) ? atmosphereSunY : sunY;
        composite.setAerialPerspective(camera.parameters(), atmosphere.lightingTexture(), density,
                SkyAtmosphere.displayToneScale(effectiveSunY));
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
        deferredPass.requireHost();
        RemixClient.LOG.warn("RTX Remix cannot composite the physical translucent terrain this session.", error);
    }

    private void acquireInterop(InteropInfo frame) {
        // A same-size allocation can still replace the underlying Vulkan images.
        if (interop.recreateImagesIf(frame)) composite.resetCoverage();
        interop.waitForVk(frame);
        boolean resized = outputWidth != frame.width || outputHeight != frame.height
                || traceWidth != frame.depthWidth || traceHeight != frame.depthHeight;
        composite.reconstruction(upscaler.onImage(resized));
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

    void captureWeather(Minecraft game, float partialTicks, Runnable draw) {
        if (worldFrame.hasLateOpaqueCapture() && game.theWorld != null && !game.gameSettings.anaglyph
                && game.theWorld.provider.getWeatherRenderer() == null && game.theWorld.getRainStrength(partialTicks) > 0) {
            var target = currentCompositeTarget(game.getFramebuffer());
            if (target != null) {
                weather.capture(target, cameraCapture, draw);
                return;
            }
        }
        draw.run();
    }

    int captureWeatherTessellator(TessellatorAccessor batch) { return weather.captureTessellator(batch); }

    boolean captureInstancedWeather(ResourceLocation texture, int buffer, int first, int count) {
        return weather.captureInstanced(texture, buffer, first, count);
    }

    int captureInstancedWeatherBatch(ResourceLocation[] textures, int[] firsts, int layers, int count, int buffer) {
        return weather.captureInstancedBatch(textures, firsts, layers, count, buffer);
    }

    void finishWorldFrame(boolean completed) {
        try {
            if (completed && hasHandBackground()) submitCapturedScene(true);
            if (completed && weather.hasPendingDraws()) {
                var target = currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer());
                if (target != null) weather.draw(target, 0, 0, 0, 0);
            }
        } finally {
            weather.reset();
            clearPass0Translucency();
            chestCaptureReady = false;
            if (gtswnWireless != null) gtswnWireless.endFrame(completed, gtswnRenderLastReached);
            if (SAME_FRAME_SCENE) {
                composite.discardLateRasterCheckpoint();
                clearDeferredTranslucency();
                entityCaptureReady = false;
                shaderVaoCaptureReady = false;
                chests.discardCapture();
                if (shaderVaos != null) shaderVaos.discardCapture();
                worldEntities.discardCapture();
                if (heldTorchEffects != null) heldTorchEffects.discardCapture();
                if (endPortals != null) endPortals.discardCapture();
            }
            worldFrame.endWorld();
        }
    }

    void beforeWindowChange() {
        if (presentWaitPolicy.lastPresentPipelined() && SDL_GL_GetCurrentWindow() != 0) {
            glFinish();
        }
        presentWaitPolicy.discontinuity();
        frameGenPacing.reset();
        pass0Target = null;
        pass0OwnedOptics = false;
        requireHostTileProof = false;
        clearPass0Translucency();
        directTerrainCoverage = null;
        retainedTerrainColorForDirectOutput = false;
        keepTileModelColor = false;
        stagedEntities = false;
        gtswnPass0CandidateThisFrame = false;
        gtswnCompositedThisFrame = false;
        gtswnRenderLastReached = false;
        if (gtswnWireless != null) gtswnWireless.beginFrame();
        outputWidth = outputHeight = traceWidth = traceHeight = 0;
        composite.discardTerrainPreview();
        visibleSkyOpacity = 0f;
        if (SAME_FRAME_SCENE) {
            worldFrame.invalidate();
            clearDeferredTranslucency();
            composite.discardLateRasterCheckpoint();
        }
        if (worldFrame.hasPendingNativeFrame() && SDL_GL_GetCurrentWindow() != 0) {
            if (DIAGNOSTICS) RemixClient.LOG.info("RTX Remix released the pending frame before changing the window.");
            worldFrame.discardPendingFrame();
        }
    }

    void presentFrame(Minecraft game) {
        benchmark.onFrame(System.nanoTime());
        if (!nativePresent) {
            frameGenPacing.afterPresent(false);
            return;
        }
        var framebuffer = game.getFramebuffer();
        worldFrame.presentWindow(canPresent(game), () -> interop.copyFromFramebuffer(framebuffer.framebufferObject,
                framebuffer.framebufferWidth, framebuffer.framebufferHeight));
        boolean focused = isWindowFocused();
        boolean fgActive = focused && !Boolean.getBoolean("rtxfeatureqa.enabled")
                && game.theWorld != null && pollFrameGenerationEnabled();
        // Run adaptive park+spin pacing on the client render thread, never on the SDL/Win32 main thread.
        frameGenPacing.afterPresent(fgActive);
    }

    boolean shouldRunVanillaFrameLimiter(int vanillaLimit) {
        int cap = vanillaLimit >= UnfocusedFrameratePolicy.UNLIMITED ? 0 : vanillaLimit;
        return frameGenPacing.shouldRunVanillaLimiter(cap);
    }

    private boolean isWindowFocused() {
        return RemixClient.isWindowFocused();
    }

    private boolean pollFrameGenerationEnabled() {
        if (!nativePresent) return false;
        if (--fgProbeCountdown <= 0) {
            fgProbeCountdown = 120;
            try {
                int len = api.getConfigVariableResolved(GraphicsSettings.DLFG_ENABLE, fgProbeBuf);
                cachedFgEnabled = parseTruthyAscii(fgProbeBuf, len);
            } catch (RuntimeException | LinkageError ignored) {
                cachedFgEnabled = false;
            }
        }
        return cachedFgEnabled;
    }

    static boolean parseTruthyAscii(byte[] buf, int len) {
        if (buf == null || len <= 0) return false;
        int start = 0;
        int end = Math.min(len, buf.length);
        while (start < end && (buf[start] == ' ' || buf[start] == '\t' || buf[start] == '\r' || buf[start] == '\n')) {
            start++;
        }
        while (end > start && (buf[end - 1] == 0 || buf[end - 1] == ' ' || buf[end - 1] == '\t'
                || buf[end - 1] == '\r' || buf[end - 1] == '\n')) {
            end--;
        }
        int n = end - start;
        if (n == 1) return buf[start] == '1';
        if (n == 4) {
            return (buf[start] == 't' || buf[start] == 'T')
                    && (buf[start + 1] == 'r' || buf[start + 1] == 'R')
                    && (buf[start + 2] == 'u' || buf[start + 2] == 'U')
                    && (buf[start + 3] == 'e' || buf[start + 3] == 'E');
        }
        return false;
    }

    private void presentNativeFrame(boolean interopAcquired, boolean showWindow) {
        if (interopAcquired) {
            if (directOutputExperiment && !directOutputFailed) {
                try {
                    interop.markColorOutputUnwritten();
                } catch (RuntimeException | LinkageError error) {
                    directOutputFailed = true;
                    RemixClient.LOG.warn("RTX direct output cannot mark the shared image. Using hybrid output.", error);
                }
            }
            interop.signalDone();
        }
        boolean swapchain = interopAcquired && (showWindow || offscreenResizePending);
        present.skipVulkanSwapchain = swapchain ? 0 : 1;
        present.interopFlipY = showWindow ? 1 : 0;
        present.clientDoneSemaphore_ValueToWait = interopAcquired ? interop.getClientDoneSemaphoreValue() : 0;
        var game = Minecraft.getMinecraft();
        boolean pipelined = nativePresent && swapchain && showWindow
                && presentWaitPolicy.evaluate(game != null && game.theWorld != null, false,
                        game != null && game.currentScreen != null) == PresentWaitPolicy.Mode.PIPELINED;
        present.disableCpuWaitForExternalSemaphores = pipelined ? 1 : 0;
        // Remix's Vulkan child and SDL's parent must process window changes on the same thread.
        try {
            if (!nativePresent) presentCall.run();
            else if (presentTiming != null && showWindow && interopAcquired) presentTiming.measure(MainThreadExec::runOnMainThread);
            else MainThreadExec.runOnMainThread(presentCall);
        } catch (RuntimeException | LinkageError error) {
            if (pipelined && presentWaitPolicy.recordFailure()) {
                RemixClient.LOG.warn("Disabling pipelined Vulkan present after repeated failures.", error);
            }
            throw error;
        }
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
        if (!supportsAtmosphere(game) || !composite.matchedTerrain()
                || game.renderViewEntity.isInsideOfMaterial(Material.water)
                || game.renderViewEntity.isInsideOfMaterial(Material.lava)) return;
        prepareSky(game, partialTicks, DimensionSkyAdapter.inspect(game.theWorld));
        if (atmosphere == null || !atmosphere.canDraw()) return;
        boolean clouds = atmosphere.showingClouds();
        float opacity = clouds ? 1 : 1 - game.theWorld.getRainStrength(partialTicks);
        if (opacity <= 0f) return;
        cameraCapture.capture(skyCamera, game.renderViewEntity, partialTicks);
        horizonCamera = skyCamera;
        atmosphere.draw(skyCamera.parameters(), sunX, sunY, sunZ, opacity, game.theWorld.getMoonPhase() / 8f);
        visibleSkyOpacity = opacity;
        if (sunY < -0.04f) composite.markNightSky(currentCompositeTarget(game.getFramebuffer()));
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
        boolean atmospheric = supportsAtmosphere(game) && !atmosphereFailed;
        var dimSky = atmospheric
                ? DimensionSkyProfile.OVERWORLD : DimensionSkyAdapter.inspect(game.theWorld);
        if (game.theWorld.provider.hasNoSky && !dimSky.isCustomRtxSky()) {
            composite.setNativeRtxSky(false);
            return;
        }
        prepareSky(game, partialTicks, dimSky);
        atmospheric = supportsAtmosphere(game) && !atmosphereFailed;
        boolean customDimSky = !atmospheric && dimSky.isCustomRtxSky();
        composite.setNativeRtxSky(NATIVE_RTX_SKY && ((atmospheric && atmosphere != null && atmosphere.canDraw())
                || customDimSky));
        if (sunLightActive) directionalLights.draw(DirectionalLight.SUN);
        if (moonLightActive) directionalLights.draw(DirectionalLight.MOON);
        skyDome.draw();
        if (overcastDomeActive) directionalLights.draw(DirectionalLight.OVERCAST_DOME);
        if (skyAmbientActive) directionalLights.draw(DirectionalLight.SKY_AMBIENT);
        if (NATIVE_RTX_SKY && (atmospheric || customDimSky)) {
            float sunCloudT = atmospheric && atmosphere != null ? atmosphere.sunDiscTransmittance() : 1f;
            float moonCloudT = atmospheric && atmosphere != null ? atmosphere.moonDiscTransmittance() : 1f;
            long worldDay = Math.floorDiv(game.theWorld.getWorldTime(), 24000L);
            float stars = dimSky.kind() == DimensionSkyProfile.Kind.NETHER
                    ? 0f
                    : customDimSky
                            ? Math.max(dimSky.starBrightnessFloor(), game.theWorld.getStarBrightness(partialTicks))
                            : game.theWorld.getStarBrightness(partialTicks);
            boolean allowMeteors = enabled(Option.METEORS) && dimSky.meteorFrequencyScale() > 0f;
            float weatherOp = atmospheric ? lastWeatherOpacity : 0f;
            skyCelestials.draw(game, camera.eyeX(), camera.eyeY(), camera.eyeZ(), camera.originX(), camera.originZ(),
                    lastSkyAngle, sunX, sunY, sunZ, game.theWorld.getMoonPhase(),
                    stars, weatherOp, sunCloudT, moonCloudT,
                    enabled(Option.ROUND_SUN), allowMeteors,
                    lastSunTintR, lastSunTintG, lastSunTintB, dimSky.solarSizeScale(),
                    worldDay, dimSky.meteorFrequencyScale(), System.nanoTime(),
                    dimSky.drawMoon(), dimSky.drawEarthDisc(), dimSky.drawAurora());
        }
        submitCloudShadows(game, partialTicks);
    }

    private void submitCloudShadows(Minecraft game, float partialTicks) {
        if (cloudShadowsFailed) return;
        try {
            if (!enabled(Option.CLOUD_SHADOWS) || sunY < CloudShadows.MIN_SUN_HEIGHT
                    || atmosphere == null || !atmosphere.showingClouds()
                    || lastCloudFrame == null || !supportsAtmosphere(game)) {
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

    private void prepareSky(Minecraft game, float partialTicks, DimensionSkyProfile.Profile dimSky) {
        var world = game.theWorld;
        boolean atmospheric = supportsAtmosphere(game) && !atmosphereFailed;
        boolean customDimSky = !atmospheric && dimSky.isCustomRtxSky();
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
        float liveSkyAngle = world.provider.calculateCelestialAngle(dayTicks, 0);
        lastSkyAngle = world.provider.calculateCelestialAngle(dayTicks, partialTicks);
        float[] liveSunDir = UpstreamSkyLights.computeSunDirection(liveSkyAngle, atmospheric);
        float liveSunY = liveSunDir[1];
        int directInterval = directLightInterval(atmospheric, liveSunY);
        float rainStrength = UpstreamSkyLights.clamp01(world.getRainStrength(partialTicks));
        float thunderStrength = UpstreamSkyLights.clamp01(world.getWeightedThunderStrength(partialTicks));
        int rain = Math.round(rainStrength * 20);
        int thunder = Math.round(thunderStrength * 20);
        float clear = 1f - 0.8f * rain / 20f;
        boolean changed = (!sunLightActive && !moonLightActive && sunStep == Integer.MIN_VALUE)
                || rainStep != rain || thunderStep != thunder
                || shouldAdvanceSkyStep(sunStep, dayTicks, directInterval);
        if (changed) {
            int step = dayTicks;
            float stepSkyAngle = world.provider.calculateCelestialAngle(step, 0);
            float sunStrengthScale = number(Option.SUN_STRENGTH) / 100f;
            if (customDimSky) {
                applyCustomDimensionLighting(dimSky, stepSkyAngle, sunStrengthScale);
            } else {
                var eval = UpstreamSkyLights.evaluate(stepSkyAngle, atmospheric, rainStrength, thunderStrength,
                        sunStrengthScale);
                sunX = eval.sunX();
                sunY = eval.sunY();
                sunZ = eval.sunZ();
                lastSunTintR = eval.sunTransmittanceR();
                lastSunTintG = eval.sunTransmittanceG();
                lastSunTintB = eval.sunTransmittanceB();
                lastWeatherOpacity = atmospheric ? eval.weatherOpacity() : 0f;
                lastWeatherIntensity = atmospheric ? eval.weatherIntensity() : 0f;

                if (eval.hasSunDirect()) {
                    float sunDiameter = atmospheric ? number(Option.SUN_SOFTNESS) : UpstreamSkyLights.SUN_ANGULAR_DIAMETER_DEGREES;
                    float sunVolScale = atmospheric
                            ? SunShafts.sunVolumetricScale(sunY, rainStrength, thunderStrength,
                                    eval.sunWeatherScale(), enabled(Option.SUN_SHAFTS))
                            : 1.0f;
                    directionalLights.update(DirectionalLight.SUN,
                            UpstreamSkyLights.buildDistantLight(sunX, sunY, sunZ, sunDiameter,
                                    eval.sunR(), eval.sunG(), eval.sunB(), sunVolScale));
                    sunLightActive = true;
                } else if (sunLightActive) {
                    directionalLights.remove(DirectionalLight.SUN);
                    sunLightActive = false;
                }

                if (eval.hasMoonDirect()) {
                    directionalLights.update(DirectionalLight.MOON,
                            UpstreamSkyLights.buildDistantLight(-sunX, -sunY, -sunZ,
                                    UpstreamSkyLights.MOON_ANGULAR_DIAMETER_DEGREES,
                                    eval.moonR(), eval.moonG(), eval.moonB()));
                    moonLightActive = true;
                } else if (moonLightActive) {
                    directionalLights.remove(DirectionalLight.MOON);
                    moonLightActive = false;
                }
            }

            if (atmospheric) {
                var overcastLight = overcastDome.prepare(lastWeatherOpacity, lastWeatherIntensity);
                if (overcastLight != null) {
                    directionalLights.update(DirectionalLight.OVERCAST_DOME, overcastLight);
                } else if (!overcastDome.active() && overcastDomeActive) {
                    directionalLights.remove(DirectionalLight.OVERCAST_DOME);
                }
                overcastDomeActive = overcastDome.active();
            } else {
                if (overcastDomeActive) {
                    directionalLights.remove(DirectionalLight.OVERCAST_DOME);
                    overcastDomeActive = false;
                    lightningFlashLevel = 0f;
                    lightningOvercastActive = false;
                    lastLightningUpdateNanos = 0L;
                }
                overcastDome.resetLightState();
            }

            sunStep = step;
            rainStep = rain;
            thunderStep = thunder;
        }
        if (atmospheric) updateAtmosphere(game, partialTicks, clear, dayTicks, liveSunY);
        else if (customDimSky && (changed || refreshFallbackDome)) refreshCustomDimensionDome(dimSky);
        else if (changed || refreshFallbackDome) refreshSkyDome(game, partialTicks);
        updateLightningFlash(world, atmospheric);
        updateSkyAmbient(atmospheric, dimSky);
    }

    private void applyCustomDimensionLighting(DimensionSkyProfile.Profile dimSky, float skyAngle,
            float sunStrengthScale) {
        lastWeatherOpacity = 0f;
        lastWeatherIntensity = 0f;
        if (!dimSky.hasDirectionalStarLight()) {
            sunX = 0f;
            sunY = -1f;
            sunZ = 0f;
            lastSunTintR = dimSky.skyTintR();
            lastSunTintG = dimSky.skyTintG();
            lastSunTintB = dimSky.skyTintB();
            if (sunLightActive) {
                directionalLights.remove(DirectionalLight.SUN);
                sunLightActive = false;
            }
            if (moonLightActive) {
                directionalLights.remove(DirectionalLight.MOON);
                moonLightActive = false;
            }
            return;
        }
        if (dimSky.kind() == DimensionSkyProfile.Kind.TWILIGHT_FOREST) {
            sunX = -0.68f;
            sunY = 0.24f;
            sunZ = 0.69f;
            lastSunTintR = 0.88f;
            lastSunTintG = 0.68f;
            lastSunTintB = 0.92f;
            float lum = UpstreamSkyLights.BASE_SUN_LUMINANCE * dimSky.sunLuminanceScale()
                    * Math.max(0.1f, sunStrengthScale);
            float volScale = enabled(Option.SUN_SHAFTS) ? 2.4f : 1.0f;
            directionalLights.update(DirectionalLight.SUN,
                    UpstreamSkyLights.buildDistantLight(sunX, sunY, sunZ, dimSky.sunAngularDiameter(),
                            lum * lastSunTintR, lum * lastSunTintG, lum * lastSunTintB, volScale));
            sunLightActive = true;
            if (moonLightActive) {
                directionalLights.remove(DirectionalLight.MOON);
                moonLightActive = false;
            }
            return;
        }
        float[] dir = UpstreamSkyLights.computeSunDirection(skyAngle, false);
        sunX = dir[0];
        sunY = dir[1];
        sunZ = dir[2];
        boolean airless = dimSky.kind() == DimensionSkyProfile.Kind.SPACE_AIRLESS;
        if (airless) {
            lastSunTintR = 1.0f;
            lastSunTintG = 0.99f;
            lastSunTintB = 0.97f;
        } else {
            lastSunTintR = 0.72f + 0.28f * dimSky.skyTintR();
            lastSunTintG = 0.68f + 0.32f * dimSky.skyTintG();
            lastSunTintB = 0.62f + 0.38f * dimSky.skyTintB();
        }
        if (sunY > -0.02f) {
            float horizonFade = UpstreamSkyLights.clamp01((sunY + 0.02f) / 0.08f);
            float lum = UpstreamSkyLights.BASE_SUN_LUMINANCE * dimSky.sunLuminanceScale()
                    * Math.max(0.1f, sunStrengthScale) * horizonFade;
            float volScale = airless ? 0.05f : (enabled(Option.SUN_SHAFTS) ? 1.8f : 1.0f);
            directionalLights.update(DirectionalLight.SUN,
                    UpstreamSkyLights.buildDistantLight(sunX, sunY, sunZ, dimSky.sunAngularDiameter(),
                            lum * lastSunTintR, lum * lastSunTintG, lum * lastSunTintB, volScale));
            sunLightActive = true;
        } else if (sunLightActive) {
            directionalLights.remove(DirectionalLight.SUN);
            sunLightActive = false;
        }
        if (moonLightActive) {
            directionalLights.remove(DirectionalLight.MOON);
            moonLightActive = false;
        }
    }

    private void updateLightningFlash(net.minecraft.world.World world, boolean atmospheric) {
        long now = System.nanoTime();
        float dt = lastLightningUpdateNanos == 0L ? 0.016f : (now - lastLightningUpdateNanos) * 1e-9f;
        lastLightningUpdateNanos = now;
        if (!atmospheric || !enabled(Option.LIGHTNING_FLASH)) {
            lightningFlashLevel = 0f;
            if (lightningOvercastActive) {
                lightningOvercastActive = false;
                var restored = overcastDome.prepare(lastWeatherOpacity, lastWeatherIntensity);
                if (restored != null) directionalLights.update(DirectionalLight.OVERCAST_DOME, restored);
            }
            return;
        }
        int lightningTicks = world.lastLightningBolt;
        if (lightningTicks <= 0 && !world.weatherEffects.isEmpty()) {
            for (Object entry : world.weatherEffects) {
                if (entry instanceof net.minecraft.entity.effect.EntityLightningBolt bolt && !bolt.isDead
                        && ((com.nvidia.rtxremix.gtnh.mixin.LightningBoltAccessor) bolt).rtxremix$getLightningState() >= 0) {
                    lightningTicks = 1;
                    break;
                }
            }
        }
        float next = WetSurfaceMath.advanceLightning(lightningFlashLevel, lightningTicks, dt);
        lightningFlashLevel = next;
        if (next > 0f && overcastDomeActive) {
            float boosted = lastWeatherIntensity * WetSurfaceMath.overcastFlashScale(next);
            var flashDome = overcastDome.prepare(lastWeatherOpacity, boosted);
            if (flashDome != null) directionalLights.update(DirectionalLight.OVERCAST_DOME, flashDome);
            lightningOvercastActive = true;
        } else if (lightningOvercastActive) {
            lightningOvercastActive = false;
            var restored = overcastDome.prepare(lastWeatherOpacity, lastWeatherIntensity);
            if (restored != null) directionalLights.update(DirectionalLight.OVERCAST_DOME, restored);
        }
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

    static float skyAmbientMultiplier(float sunY, float skyFillPercent) {
        // Matches upstream SkyRenderer.skyAmbientMultiplier + SkySettings defaults:
        // keep daytime sky at natural 1.0 dome exposure without an overhead rect light
        // that blows out specular water/glass reflections, and apply ambient fill at dusk/night.
        float visibility = twilightFade(sunY + 0.15f, 0.20f);
        float nightFactor = 1.0f - visibility;
        float fillScale = Math.max(0f, skyFillPercent / 300f);
        return (DEFAULT_DAY_AMBIENT_BOOST * visibility + DEFAULT_NIGHT_AMBIENT_BOOST * nightFactor) * fillScale;
    }

    static double snapSkyAmbientCoord(double coord) {
        return Math.round(coord / SKY_AMBIENT_GRID) * SKY_AMBIENT_GRID;
    }

    static LightInfo buildSkyAmbientRect(double eyeX, double eyeZ, int originX, int originZ,
            float r, float g, float b) {
        return buildSkyAmbientRect(eyeX, eyeZ, originX, originZ, r, g, b, 1f);
    }

    static LightInfo buildSkyAmbientRect(double eyeX, double eyeZ, int originX, int originZ,
            float r, float g, float b, float volumetricRadianceScale) {
        float relX = (float) (snapSkyAmbientCoord(eyeX) - originX);
        float relZ = (float) (snapSkyAmbientCoord(eyeZ) - originZ);
        var rect = LightInfoRectEXT.builder()
                .position(relX, (float) SKY_AMBIENT_RECT_Y, relZ)
                .xAxis(1f, 0f, 0f)
                .xSize(SKY_AMBIENT_RECT_SIZE)
                .yAxis(0f, 0f, 1f)
                .ySize(SKY_AMBIENT_RECT_SIZE)
                .direction(0f, -1f, 0f)
                .volumetricRadianceScale(Math.max(0f, volumetricRadianceScale))
                .build();
        return LightInfo.builder().radiance(r, g, b).rectExt(rect).build();
    }

    private static float twilightFade(float elevation, float range) {
        float t = Math.max(0f, Math.min(1f, elevation / range));
        return t * t * (3f - 2f * t);
    }

    private static boolean supportsAtmosphere(Minecraft game) {
        var provider = game.theWorld.provider;
        return atmosphereDimension(provider.dimensionId, provider.getClass().getName())
                && !provider.hasNoSky && provider.isSurfaceWorld()
                && provider.getSkyRenderer() == null;
    }

    // Personal Space allocates a dimension per player. Custom sky handlers still own their skies.
    static boolean atmosphereDimension(int id, String providerName) {
        return id == 0 || providerName.equals("me.eigenraven.personalspace.world.PersonalWorldProvider");
    }

    private void updateAtmosphere(Minecraft game, float partialTicks, float clear, int dayTicks, float liveSunY) {
        var world = game.theWorld;
        float coverage = number(Option.CLOUD_COVERAGE) / 100f;
        boolean clouds = enabled(Option.VOLUME_CLOUDS) && coverage > 0f
                && Float.isFinite(world.provider.getCloudHeight())
                && world.provider.getCloudRenderer() == null;
        // Cloud motion uses elapsed world time. When cloud shadows are off, moving cloud texels
        // stay in the visible sky and cannot change the dome used for lighting.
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
        boolean refreshClouds = clouds && (lastCloudFrame == null || coverage != lastCloudFrame.coverage()
                || tick != atmosphereTick || moved
                || atmosphere == null || atmosphere.cloudNoiseReadyForFirstDome() || lightingChanged);
        if (!lightingChanged && !refreshClouds && clouds == (lastCloudFrame != null)) return;
        try {
            if (atmosphere == null) atmosphere = new SkyAtmosphere();
            var frame = !clouds ? null : refreshClouds
                    ? new SkyCloudDome.Frame(viewer.posX, viewer.posY, viewer.posZ, tick * CLOUD_DOME_TICKS,
                            world.getRainStrength(partialTicks), world.getWeightedThunderStrength(partialTicks), coverage)
                    : lastCloudFrame;
            int effectiveStep = lightingChanged ? lightingStep
                    : (atmosphereSunStep >= 0 && atmosphereSunStep < 24000 ? atmosphereSunStep : lightingStep);
            float skyAngle = world.provider.calculateCelestialAngle(effectiveStep, 0);
            float[] domeSunDir = UpstreamSkyLights.computeSunDirection(skyAngle, true);
            float domeSunY = domeSunDir[1];
            boolean refreshLighting = lightingChanged || (refreshClouds && cloudsLightScene);
            // Match upstream 1:1 sun/sky scattering radiance (30.0 sun, 0.06 moon);
            // when the HDR overcast dome is unavailable, fall back to clear-sky rain dimming.
            float rainDim = overcastDome.isAvailable() ? 1.0f : clear;
            float skySunRadiance = UpstreamSkyLights.BASE_SUN_LUMINANCE * (number(Option.SUN_STRENGTH) / 100f) * rainDim;
            float skyMoonRadiance = UpstreamSkyLights.BASE_MOON_LUMINANCE * rainDim;
            if (atmosphere.generate(domeSunDir[0], domeSunY, domeSunDir[2],
                    skySunRadiance, skyMoonRadiance, frame,
                    refreshClouds, cloudsLightScene, refreshLighting, ATMOSPHERE_DOME_EXPOSURE)) {
                atmosphereTick = tick;
                if (lightingChanged || atmosphereSunStep < 0) {
                    atmosphereSunStep = effectiveStep;
                }
                if (refreshLighting) {
                    pendingDomeDay = domeSunY >= -0.05f;
                    pendingAtmosphereSunY = domeSunY;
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
        boolean dayTransition = uploadedDomeDay != null && uploadedDomeDay != pendingDomeDay;
        if (dayTransition) {
            skyDome.replace(ATMOSPHERE_DOME, ATMOSPHERE_DOME_EXPOSURE, data);
        } else if (skyDome.upload(ATMOSPHERE_DOME, ATMOSPHERE_DOME_EXPOSURE, data)) {
            RemixClient.LOG.info("RTX Remix initialized atmospheric sky and environment lighting.");
        }
        uploadedDomeDay = pendingDomeDay;
        atmosphereSunY = pendingAtmosphereSunY;
    }

    private void updateSkyAmbient(boolean atmospheric, DimensionSkyProfile.Profile dimSky) {
        if (!atmospheric && dimSky != null && dimSky.isCustomRtxSky()) {
            float fill = dimSky.ambientFillScale() * Math.max(0f, number(Option.SKY_FILL) / 300f);
            float r = dimSky.skyTintR() * fill;
            float g = dimSky.skyTintG() * fill;
            float b = dimSky.skyTintB() * fill;
            if (r <= 1.0e-5f && g <= 1.0e-5f && b <= 1.0e-5f) {
                clearSkyAmbient();
                return;
            }
            float relX = (float) (snapSkyAmbientCoord(camera.eyeX()) - camera.originX());
            float relZ = (float) (snapSkyAmbientCoord(camera.eyeZ()) - camera.originZ());
            float ambVol = dimSky.kind() == DimensionSkyProfile.Kind.SPACE_AIRLESS ? 0.02f : 0.75f;
            if (!skyAmbientActive || Float.compare(relX, skyAmbientX) != 0 || Float.compare(relZ, skyAmbientZ) != 0
                    || Float.compare(r, skyAmbientR) != 0 || Float.compare(g, skyAmbientG) != 0
                    || Float.compare(b, skyAmbientB) != 0 || Float.compare(ambVol, skyAmbientVolumetricScale) != 0) {
                directionalLights.update(DirectionalLight.SKY_AMBIENT,
                        buildSkyAmbientRect(camera.eyeX(), camera.eyeZ(), camera.originX(), camera.originZ(),
                                r, g, b, ambVol));
                skyAmbientX = relX; skyAmbientZ = relZ;
                skyAmbientR = r; skyAmbientG = g; skyAmbientB = b;
                skyAmbientVolumetricScale = ambVol;
                skyAmbientActive = true;
            }
            return;
        }
        if (!atmospheric || atmosphere == null || !atmosphere.hasUpperMean()) {
            clearSkyAmbient();
            return;
        }
        float effectiveSunY = Float.isFinite(atmosphereSunY) ? atmosphereSunY : sunY;
        float multiplier = skyAmbientMultiplier(effectiveSunY, number(Option.SKY_FILL));
        float weatherBlend = overcastDomeActive ? lastWeatherOpacity : 0f;
        float meanR = UpstreamSkyLights.lerp(atmosphere.meanRed(),
                UpstreamSkyLights.OVERCAST_MEAN_R * lastWeatherIntensity, weatherBlend);
        float meanG = UpstreamSkyLights.lerp(atmosphere.meanGreen(),
                UpstreamSkyLights.OVERCAST_MEAN_G * lastWeatherIntensity, weatherBlend);
        float meanB = UpstreamSkyLights.lerp(atmosphere.meanBlue(),
                UpstreamSkyLights.OVERCAST_MEAN_B * lastWeatherIntensity, weatherBlend);
        float flashBoost = lightningFlashLevel > 0f
                ? WetSurfaceMath.skyAmbientBoost(lightningFlashLevel, Math.max(lastWeatherOpacity, 0.35f)) : 0f;
        float r = meanR * multiplier + WetSurfaceMath.BOLT_TINT_R * flashBoost;
        float g = meanG * multiplier + WetSurfaceMath.BOLT_TINT_G * flashBoost;
        float b = meanB * multiplier + WetSurfaceMath.BOLT_TINT_B * flashBoost;
        if ((multiplier <= 0f && flashBoost <= 0f) || (r <= 0f && g <= 0f && b <= 0f)) {
            clearSkyAmbient();
            return;
        }
        float relX = (float) (snapSkyAmbientCoord(camera.eyeX()) - camera.originX());
        float relZ = (float) (snapSkyAmbientCoord(camera.eyeZ()) - camera.originZ());
        float ambVolScale = SunShafts.ambientVolumetricScale(effectiveSunY, lastWeatherOpacity, enabled(Option.SUN_SHAFTS));
        if (!skyAmbientActive
                || Float.compare(relX, skyAmbientX) != 0
                || Float.compare(relZ, skyAmbientZ) != 0
                || Float.compare(r, skyAmbientR) != 0
                || Float.compare(g, skyAmbientG) != 0
                || Float.compare(b, skyAmbientB) != 0
                || Float.compare(ambVolScale, skyAmbientVolumetricScale) != 0) {
            directionalLights.update(DirectionalLight.SKY_AMBIENT,
                    buildSkyAmbientRect(camera.eyeX(), camera.eyeZ(), camera.originX(), camera.originZ(),
                            r, g, b, ambVolScale));
            skyAmbientX = relX;
            skyAmbientZ = relZ;
            skyAmbientR = r;
            skyAmbientG = g;
            skyAmbientB = b;
            skyAmbientVolumetricScale = ambVolScale;
            skyAmbientActive = true;
        }
    }

    private void clearSkyAmbient() {
        if (skyAmbientActive) {
            directionalLights.remove(DirectionalLight.SKY_AMBIENT);
            skyAmbientActive = false;
        }
        skyAmbientX = skyAmbientZ = skyAmbientR = skyAmbientG = skyAmbientB = skyAmbientVolumetricScale = Float.NaN;
    }

    private void failAtmosphere(Throwable error) {
        atmosphereFailed = true;
        clearSkyAmbient();
        if (atmosphere != null) atmosphere.close();
        atmosphere = null;
        RemixClient.LOG.warn("RTX Remix atmosphere unavailable. Using dimension sky lighting.", error);
    }

    private void refreshCustomDimensionDome(DimensionSkyProfile.Profile dimSky) {
        int width = DIMENSION_DOME.width(), height = DIMENSION_DOME.height();
        try (var stack = MemoryStack.stackPush()) {
            var image = stack.malloc(width * height * 4 * Float.BYTES);
            boolean twilight = dimSky.kind() == DimensionSkyProfile.Kind.TWILIGHT_FOREST;
            boolean airless = dimSky.kind() == DimensionSkyProfile.Kind.SPACE_AIRLESS;
            boolean nether = dimSky.kind() == DimensionSkyProfile.Kind.NETHER;
            boolean theEnd = dimSky.kind() == DimensionSkyProfile.Kind.THE_END;
            for (int y = 0; y < height; y++) {
                float v = (y + 0.5f) / height;
                float horizon = (float) Math.exp(-Math.pow((v - 0.5) * 6.0, 2.0));
                float upper = v < 0.5f ? 1.0f : 0.12f;
                for (int x = 0; x < width; x++) {
                    float r, g, b;
                    if (nether) {
                        float magmaGlow = (v > 0.45f ? 0.55f : 0.25f) + 0.75f * horizon;
                        r = dimSky.skyTintR() * magmaGlow * 1.45f;
                        g = dimSky.skyTintG() * magmaGlow * 1.15f;
                        b = dimSky.skyTintB() * magmaGlow * 0.90f;
                    } else if (theEnd) {
                        float nebula = 0.22f + 0.40f * upper + 0.85f * horizon;
                        r = dimSky.skyTintR() * nebula * 1.10f;
                        g = dimSky.skyTintG() * nebula * 1.05f;
                        b = dimSky.skyTintB() * nebula * 1.35f;
                    } else if (airless) {
                        r = dimSky.skyTintR() * upper;
                        g = dimSky.skyTintG() * upper;
                        b = dimSky.skyTintB() * upper;
                    } else if (twilight) {
                        r = (dimSky.skyTintR() * upper + 0.24f * horizon) * 0.65f;
                        g = (dimSky.skyTintG() * upper + 0.18f * horizon) * 0.65f;
                        b = (dimSky.skyTintB() * upper + 0.36f * horizon) * 0.65f;
                    } else {
                        float grad = 0.25f + 0.75f * upper + 0.35f * horizon;
                        r = dimSky.skyTintR() * grad * 0.55f;
                        g = dimSky.skyTintG() * grad * 0.55f;
                        b = dimSky.skyTintB() * grad * 0.55f;
                    }
                    image.putFloat(r).putFloat(g).putFloat(b).putFloat(1f);
                }
            }
            image.flip();
            skyDome.upload(DIMENSION_DOME, 1f, image);
        }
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

    private enum DirectionalLight { SUN, MOON, SKY_AMBIENT, OVERCAST_DOME }

    private static Path resolveSinglePlayerWorldDir(Minecraft game) {
        if (game == null || !game.isSingleplayer()) return null;
        var server = game.getIntegratedServer();
        if (server == null || server.getFolderName() == null || server.getFolderName().isEmpty()) return null;
        return game.mcDataDir.toPath().resolve("saves").resolve(server.getFolderName());
    }

    String reloadConfigLayers() {
        var game = Minecraft.getMinecraft();
        profileDriver.setWorldRoot(resolveSinglePlayerWorldDir(game));
        return profileDriver.reload()
                ? "RTX Remix reloaded " + profileDriver.acquiredCount() + " config option-layers."
                : "RTX Remix: config option-layers are unavailable on this runtime.";
    }

    String configLayerStatus() {
        return profileDriver.statusSummary();
    }

    String defineZone(String[] args, int offset) {
        var game = Minecraft.getMinecraft();
        profileDriver.setWorldRoot(resolveSinglePlayerWorldDir(game));
        double px = game != null && game.thePlayer != null ? game.thePlayer.posX : camera.eyeX();
        double py = game != null && game.thePlayer != null ? game.thePlayer.posY : camera.eyeY();
        double pz = game != null && game.thePlayer != null ? game.thePlayer.posZ : camera.eyeZ();
        int dim = game != null && game.theWorld != null ? game.theWorld.provider.dimensionId : 0;
        return profileDriver.defineZone(args, offset, px, py, pz, dim);
    }

    String defineQuickZone(String name, String preset, double radius) {
        var game = Minecraft.getMinecraft();
        profileDriver.setWorldRoot(resolveSinglePlayerWorldDir(game));
        double px = game != null && game.thePlayer != null ? game.thePlayer.posX : camera.eyeX();
        double py = game != null && game.thePlayer != null ? game.thePlayer.posY : camera.eyeY();
        double pz = game != null && game.thePlayer != null ? game.thePlayer.posZ : camera.eyeZ();
        int dim = game != null && game.theWorld != null ? game.theWorld.provider.dimensionId : 0;
        return profileDriver.defineQuickZone(name, preset, radius, px, py, pz, dim);
    }

    String handleBenchCommand(String[] args) {
        if (args.length < 2) {
            return "Usage: /rtxremix bench <start [seconds]|stop|status|path <name>>";
        }
        return switch (args[1]) {
            case "start" -> {
                double seconds = 15.0;
                if (args.length >= 3) {
                    try {
                        seconds = Double.parseDouble(args[2]);
                    } catch (NumberFormatException ignored) {
                        yield "RTX Remix bench error: invalid duration '" + args[2] + "'.";
                    }
                }
                yield benchmark.startTimed(seconds);
            }
            case "stop" -> benchmark.stop();
            case "status" -> benchmark.status();
            case "path" -> args.length >= 3
                    ? benchmark.startCameraPath(args[2])
                    : "Usage: /rtxremix bench path <name>";
            default -> "Usage: /rtxremix bench <start [seconds]|stop|status|path <name>>";
        };
    }

    String removeZone(String name) {
        var game = Minecraft.getMinecraft();
        profileDriver.setWorldRoot(resolveSinglePlayerWorldDir(game));
        return profileDriver.removeZone(name);
    }

    String listZones() {
        var game = Minecraft.getMinecraft();
        profileDriver.setWorldRoot(resolveSinglePlayerWorldDir(game));
        return profileDriver.listZones();
    }

    private static boolean isInCave(Minecraft game) {
        var viewer = game.renderViewEntity;
        var world = game.theWorld;
        int x = MathHelper.floor_double(viewer.posX);
        int y = MathHelper.floor_double(viewer.posY + viewer.getEyeHeight());
        int z = MathHelper.floor_double(viewer.posZ);
        if (y < 0 || y >= 58) return false;
        return world.getSavedLightValue(EnumSkyBlock.Sky, x, y, z) == 0 && !world.canBlockSeeTheSky(x, y, z);
    }

    private static String currentBiomeName(Minecraft game) {
        var viewer = game.renderViewEntity;
        var biome = game.theWorld.getBiomeGenForCoords(
                MathHelper.floor_double(viewer.posX), MathHelper.floor_double(viewer.posZ));
        return biome == null || biome.biomeName == null ? null
                : biome.biomeName.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
    }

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
    public void clearSpecialEntityPlacements() {
        gtswnPass0CandidateThisFrame = false;
        gtswnCompositedThisFrame = false;
        SceneCleanup.runAll(chests::clearWorld,
                () -> { if (godforge != null) godforge.clearWorld(); },
                () -> { if (shaderVaos != null) shaderVaos.clearWorld(); },
                () -> { if (worldParticles != null) worldParticles.clearWorld(); },
                () -> { if (blockOutline != null) blockOutline.clearWorld(); },
                () -> { if (blockDamage != null) blockDamage.clearWorld(); },
                () -> { if (worldNameplates != null) worldNameplates.clearWorld(); },
                () -> { if (heldTorchEffects != null) heldTorchEffects.clearWorld(); },
                () -> { if (endPortals != null) endPortals.clearWorld(); },
                () -> { if (gtswnWireless != null) gtswnWireless.clearWorld(); },
                () -> { if (modEffects != null) modEffects.clearWorld(); },
                () -> { if (rainSurfaces != null) rainSurfaces.clearWorld(); },
                () -> { if (shoreFoam != null) shoreFoam.clearWorld(); },
                () -> { if (nativeWeather != null) nativeWeather.clearWorld(); });
    }

    @Override
    public void releaseEntityTextures() {
        angelicaTemplates = null;
        gtswnPass0CandidateThisFrame = false;
        gtswnCompositedThisFrame = false;
        SceneCleanup.runAll(chests::releaseTextures,
                () -> { if (godforge != null) godforge.releaseTextures(); },
                () -> { if (shaderVaos != null) shaderVaos.releaseTextures(); },
                () -> { if (worldParticles != null) worldParticles.releaseTextures(); },
                () -> { if (blockOutline != null) blockOutline.releaseMaterials(); },
                () -> { if (blockDamage != null) blockDamage.releaseMaterials(); },
                () -> { if (worldNameplates != null) worldNameplates.releaseTextures(); },
                () -> { if (heldTorchEffects != null) heldTorchEffects.releaseTextures(); },
                () -> { if (endPortals != null) endPortals.releaseTextures(); },
                () -> { if (gtswnWireless != null) gtswnWireless.releaseTextures(); },
                () -> { if (modEffects != null) modEffects.releaseTextures(); },
                () -> { if (rainSurfaces != null) rainSurfaces.releaseTextures(); },
                () -> { if (shoreFoam != null) shoreFoam.releaseTextures(); },
                () -> {
                    if (nativeWeather != null) nativeWeather.releaseTextures();
                    nativeWeatherFailed = false;
                },
                () -> { if (worldEntities != null) worldEntities.releaseTextures(); });
    }
    @Override public void resetTerrainState() {
        hostRegionsFailed = false;
        rocketTextures.reset();
        distantScene.reset();
        submittedShapes.clear();
        if (machineMask != null) machineMask.invalidateCache();
        if (leafMask != null) leafMask.invalidateCache();
        if (specialMask != null) specialMask.invalidateCache();
        if (fallbackTranslucencyMask != null) fallbackTranslucencyMask.invalidateCache();
        if (distantWaterMask != null) distantWaterMask.invalidateCache();
        terrain.resetHostState();
    }
    @Override public void releaseBlockAtlas() { terrain.releaseAtlas(); }
    @Override public void releaseWaterMaterials() {
        underwaterLook.clear();
        terrain.releaseWaterMaterials();
    }
    @Override public void closeTerrainHostResources() { terrain.closeHostResources(); }
    @Override public void clearCloudShadows() { cloudShadows.clear(); }
    @Override public void closeCloudShadows() { cloudShadows.close(); }

    @Override
    public void resetSkyLightState() {
        sunLightActive = false;
        moonLightActive = false;
        overcastDomeActive = false;
        lightningFlashLevel = 0f;
        lightningOvercastActive = false;
        lastLightningUpdateNanos = 0L;
        // RendererScene has released all sky light references before calling this hook.
        overcastDome.close();
        uploadedDomeDay = null;
        atmosphereSunY = Float.NaN;
        pendingAtmosphereSunY = Float.NaN;
        lastWeatherOpacity = 0f;
        lastWeatherIntensity = 0f;
        skyAmbientActive = false;
        skyAmbientX = skyAmbientZ = skyAmbientR = skyAmbientG = skyAmbientB = Float.NaN;
    }

    @Override
    public void resetWorldState() {
        renderOrigin.reset();
        camera.resetOrigin();
        skyCamera.resetOrigin();
        horizonCamera = camera;
        lastCloudFrame = null;
        atmosphereTick = Long.MIN_VALUE;
        atmosphereCloudLighting = false;
        atmosphereSunStep = Integer.MIN_VALUE;
        atmosphereRainStep = Integer.MIN_VALUE;
        sunStep = Integer.MIN_VALUE;
        rainStep = Integer.MIN_VALUE;
        thunderStep = Integer.MIN_VALUE;
        sunX = sunY = sunZ = 0;
        profileDriver.clearWorld();
        waterRapids.resetWorld();
        joinBurstHold.begin(System.nanoTime());
        terrain.setBurstHold(true);
        if (offFrustumEntities != null) offFrustumEntities.resetWorld();
        earlyShadowFailed = false;
        SceneCleanup.runAll(this::restoreMachineBloom,
                () -> { if (atmosphere != null) atmosphere.resetDome(); }, this::resetWorldCoverage);
    }

    @Override
    public void resetWorldCoverage() {
        weather.reset();
        if (weatherLook != null) weatherLook.restore();
        underwaterLook.clear();
        cameraUnderwater = false;
        underwaterComposited = false;
        compositedFrames = 0;
        primaryTerrainFrames = 0;
        if (pathStats != null) pathStats = new FramePathStats();
        directOutputCandidates = 0;
        directOutputHostFallbacks = 0;
        pass0OutputCandidates = reducedPass0Candidates = machineCandidates = conditionalLayers = 0;
        pass0OpticsCandidates = pass0TranslucentFallbacks = 0;
        if (earlyProbe != null) {
            earlyProbe.reset();
            earlyProbe.invalidate();
            earlyProbe.clearLayers();
        }
        sameFrameComposites = 0;
        deferredWaterFrames = 0;
        translucentDepthOnlyFrames = 0;
        skippedTranslucentSorts = 0;
        skippedOpaqueTerrainDraws = 0;
        deferredGlassFrames = 0;
        clearGlassFrames = 0;
        checkedTranslucentSections = 0;
        unresolvedTranslucentSections = 0;
        composite.discardTerrainPreview();
        visibleSkyOpacity = 0f;
        lateRasterComposites = 0;
        tessellatorHandoffs = tessellatorReplays = 0;
        waterComposited = false;
        chestCaptureReady = false;
        chestParts = 0;
        godforgeCaptureReady = false;
        godforgeRingParts = 0;
        shaderVaoCaptureReady = false;
        shaderVaoParts = 0;
        modEffectsQuads = 0;
        entityCaptureReady = false;
        entityParts = 0;
        particleParts = 0;
        outlineEdges = 0;
        damageQuads = 0;
        nameplateCount = 0;
        heldTorchEffectQuads = 0;
        endPortalQuads = 0;
        nativeWeatherParticles = 0;
        entityDepthOnlyParts = 0;
        entityDepthOnlyFrames = 0;
        frameGenPacing.reset();
        presentWaitPolicy.discontinuity();
        composite.resetCoverage();
    }

    void atlasRestitched() {
        if (earlyProbe != null) {
            earlyProbe.reset();
            earlyProbe.invalidate();
            earlyProbe.clearLayers();
        }
        skyCelestials.reloadResources();
        scene.reloadResources(this);
    }

    void recordItemAtlasUpload(int[] argb, int width, int height, int x, int y) {
        if (worldEntities != null) worldEntities.itemAnimations.record(argb, width, height, x, y);
    }

    void itemAtlasRestitched() {
        if (worldEntities == null || !worldEntities.usesItemAtlas()) return;
        scene.reloadEntityResources(this);
        chestCaptureReady = entityCaptureReady = false;
        chestParts = entityParts = 0;
    }

    void setGraphicsPreset(int preset) {
        api.setConfigVariable("rtx.graphicsPreset", Integer.toString(preset));
        upscaler.settingsChanged();
        reapplyPostPresetFrames = 2;
    }

    void invalidateBlockLights() {
        terrain.invalidateBlockLights();
    }

    void queueGraphicsSettings(Map<GraphicsSettings.Option, String> values) {
        var updated = new EnumMap<GraphicsSettings.Option, String>(GraphicsSettings.Option.class);
        updated.putAll(values);
        boolean reloadAtlas = false;
        for (var option : Option.values()) {
            if (!option.local()) continue;
            boolean explicit = updated.containsKey(option);
            String previous = localGraphics.getOrDefault(option, option.defaultValue);
            String value = updated.getOrDefault(option, option.defaultValue);
            updated.remove(option);
            if (option == Option.BLOCK_LIGHT_LIMIT) {
                if (explicit || System.getProperty("rtxremix.gtnh.maxBlockLights") == null) {
                    terrain.setMaxBlockLights(Integer.parseInt(value));
                }
            } else if (option == Option.UNFOCUSED_FPS) {
                UnfocusedFrameratePolicy.set(Integer.parseInt(value));
            } else if (option == Option.UNDERWATER_TORCHES) {
                HeldLightPolicy.setFlamesAllowedUnderwater(Boolean.parseBoolean(value));
            } else if (option == Option.FIRST_PERSON_SMOKE) {
                HeldLightPolicy.setFirstPersonSmokeEnabled(Boolean.parseBoolean(value));
            } else if (option == Option.FG_FRAME_PACING) {
                frameGenPacing.setEnabled(Boolean.parseBoolean(value));
            } else if (option == Option.AUTO_PBR) {
                boolean nextAutoPbr = Boolean.parseBoolean(value);
                boolean wasEnabled = RemixClient.wantsAutoPbr();
                RemixClient.setAutoPbrEnabled(nextAutoPbr);
                reloadAtlas |= wasEnabled != RemixClient.wantsAutoPbr();
            } else if (option == Option.AUTO_SSS) {
                boolean nextAutoSss = Boolean.parseBoolean(value);
                boolean wasEnabled = RemixClient.wantsAutoSss();
                RemixClient.setAutoSssEnabled(nextAutoSss);
                reloadAtlas |= wasEnabled != RemixClient.wantsAutoSss();
            } else if (option == Option.NATIVE_NETHER_PORTAL) {
                boolean nextPortal = Boolean.parseBoolean(value);
                if (nextPortal != RemixClient.wantsNativeNetherPortal()) {
                    RemixClient.setNativeNetherPortalEnabled(nextPortal);
                    if (!previous.equals(value)) terrain.resetHostState();
                }
            } else if (option == Option.VOLUMETRIC_QUALITY) {
                volumetricQuality.setQuality(Integer.parseInt(value));
            } else if (option == Option.MOTION_BLUR) {
                cameraEffects.setQuality(Integer.parseInt(value));
            }
            if (!previous.equals(value)) {
                localGraphics.put(option, value);
                if (option == Option.SUN_STRENGTH) {
                    sunStep = Integer.MIN_VALUE;
                    atmosphereSunStep = Integer.MIN_VALUE;
                } else if (option == Option.SUN_SOFTNESS || option == Option.SUN_SHAFTS) {
                    sunStep = Integer.MIN_VALUE;
                }
            }
        }
        if (reloadAtlas) atlasRestitched();
        // Let upstream rtx.conf (shadows=1.4) + rain/thunder option-layers own SHADOW_TONE
        // when the player has not explicitly customized it; default LOW_LIGHT_EV and SATURATION still apply.
        for (var option : List.of(GraphicsSettings.Option.LOW_LIGHT_EV, GraphicsSettings.Option.SATURATION)) {
            updated.putIfAbsent(option, option.defaultValue);
        }
        if (pendingGraphics.equals(updated)) return;
        pendingGraphics = Map.copyOf(updated);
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
        if (weatherLook != null) weatherLook.restore();
        var presetOption = GraphicsSettings.Option.PRESET;
        var frameGeneration = GraphicsSettings.Option.FRAME_GENERATION;
        var pathBounces = GraphicsSettings.Option.INDIRECT_BOUNCES;
        String preset = pendingGraphics.get(presetOption);
        try {
            if (preset != null && framesWaitingForPreset == 0 && !preset.equals(graphicsValue(presetOption))) {
                api.setConfigVariable(presetOption.key, preset);
                upscaler.settingsChanged();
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
            if (bounceLimit != null || "4".equals(preset)) {
                String effectiveMax = bounceLimit != null ? bounceLimit : graphicsValue(pathBounces);
                api.setConfigVariable(GraphicsSettings.MIN_INDIRECT_BOUNCES,
                        GraphicsSettings.minIndirectBounces(effectiveMax));
            }
            if (nativePresent) {
                if ("0".equals(multiplier)) {
                    suspendFrameGeneration();
                } else {
                    api.setConfigVariable(GraphicsSettings.DLFG_INTERPOLATED_FRAMES, interpolatedFrames(multiplier));
                    api.setConfigVariable(GraphicsSettings.DLFG_ENABLE, "True");
                }
                fgProbeCountdown = 0;
            }
        } catch (RuntimeException | LinkageError error) {
            // Earlier options in the sequence may already have been accepted by the Runtime.
            RemixClient.LOG.warn("Unable to apply saved RTX Remix graphics settings.", error);
        }
        if (preset != null || pendingGraphics.containsKey(Option.UPSCALER)) upscaler.settingsChanged();
        if (preset != null) {
            reapplyPostPresetFrames = 2;
        } else {
            volumetricQuality.reapply();
            cameraEffects.reapply();
        }
        pendingGraphics = Map.of();
    }

    private boolean awaitBounceLimit(String limit) {
        var option = GraphicsSettings.Option.INDIRECT_BOUNCES;
        if (framesWaitingForBounceLimit++ == 0) {
            api.setConfigVariable(GraphicsSettings.MIN_INDIRECT_BOUNCES, GraphicsSettings.minIndirectBounces(limit));
            api.setConfigVariable(option.key, limit);
        }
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
        var sampling = new RuntimeSampling(api::getConfigVariableResolved);
        RemixClient.LOG.info("RTX resolved settings (output {}x{}, primary depth {}x{}): {}",
                outputWidth, outputHeight, traceWidth, traceHeight, sampling.resolved());
        RemixClient.LOG.info("RTX sparse reference (dxvk-remix 98b84ec8, dispatch unknown): {}",
                SparseSamplingReference.describe(sampling, traceWidth, traceHeight));
        RemixClient.LOG.info("RTX configuration declarations (queued={}, compositorUpscaler={}): {}",
                !pendingGraphics.isEmpty(), upscaler.mode(),
                sampling.declarations(gameDirectory, RemixClient.graphicsSettings().values(), System::getenv));
        return "Graphics preset " + switch (sampling.value("rtx.graphicsPreset")) {
            case "0" -> "ultra";
            case "1" -> "high";
            case "2" -> "medium";
            case "3" -> "low";
            case "4" -> "custom";
            case "5" -> "auto";
            default -> "unknown";
        } + ", " + switch (sampling.value("rtx.upscalerType")) {
            case "0" -> "native resolution";
            case "1" -> switch (sampling.value(GraphicsSettings.Option.DLSS_MODE.key)) {
                case "0" -> "DLSS ultra performance";
                case "1" -> "DLSS performance";
                case "2" -> "DLSS balanced";
                case "3" -> "DLSS quality";
                case "5" -> "DLAA";
                case "4" -> "DLSS auto";
                default -> "DLSS quality unknown";
            };
            case "2" -> "NIS";
            case "3" -> "TAA-U";
            case "4" -> "XeSS";
            default -> "upscaler unknown";
        } + ", G-buffer " + PrimaryRayQuery.describe(sampling::value)
                + (nativePresent ? ", Vulkan presentation" : "");
    }

    private String directOutputStatus() {
        if (!directOutputExperiment) return "";
        return directOutputCandidates + " direct output candidates, "
                + (ANGELICA_PASS0_HANDOFF ? pass0OutputCandidates + " early pass-0 candidates, reduced=" + reducedPass0Candidates
                        + (pass0OpticsCandidates == 0 ? "" : ", pass0Optics=" + pass0OpticsCandidates)
                        + (pass0TranslucentFallbacks == 0 ? "" : ", pass0Trans=" + pass0TranslucentFallbacks) + ", " : "")
                + (DIRECT_ENTITIES ? "machineCandidates=" + machineCandidates + " gpuLayers=" + conditionalLayers + ", " : "")
                + directOutputHostFallbacks + " host-only direct output fallbacks, "
                + (directOutputFailed ? "direct output disabled after error, " : "");
    }

    String status() {
        return terrain.status() + ", " + compositedFrames + " submitted frames, "
                + (PRIMARY_SCENE ? primaryTerrainFrames + " RTX primary terrain frames, " : "")
                + directOutputStatus()
                + (pathStats == null ? "" : pathStats.status() + terrain.lightSelectionStatus() + ", ")
                + (presentTiming == null ? "" : presentTiming.status())
                + (frameGenPacing.isEngaged() ? frameGenPacing.status() + ", " : "")
                + (composite.matchedTerrain() ? "ray-traced terrain visible" : "waiting for matching terrain pixels")
                + (waterComposited && !waterFailed ? ", refractive water visible" : "")
                + (underwaterLook.active() ? ", RTX underwater medium" : "")
                + (underwaterDepthOnlyDraws == 0 ? "" : ", " + underwaterDepthOnlyDraws + " underwater depth-only terrain draws")
                + (skippedEmptyTranslucentDraws == 0 ? "" : ", " + skippedEmptyTranslucentDraws + " empty translucent draws skipped")
                + (cloudShadows.submittedTiles() > 0 ? ", " + cloudShadows.submittedTiles() + " cloud shadow tiles" : "")
                + (chestParts == 0 ? "" : composite.matchedChest() ? ", ray-traced chest visible"
                        : ", " + chestParts + " chest model parts submitted")
                + (godforge == null || (godforgeRingParts == 0 && godforge.activeStarLightCount() == 0) ? ""
                        : ", " + godforgeRingParts + " Godforge ring parts ("
                                + godforge.activeStarLightCount() + " star lights)")
                + (shaderVaoParts == 0 ? "" : ", " + shaderVaoParts + " Shader-VAO parts")
                + (worldEntities == null ? "" : entityCaptureFailed ? ", world entity capture unavailable"
                        : ", " + entityParts + " world entity parts submitted"
                                + (RemixClient.angelicaLoaded() && entityParts > 0 ? ", "
                                        + worldEntities.cachedTesrParts() + " cached TESR parts, "
                                        + worldEntities.instancedTemplateParts() + " instanced template parts" : "")
                                + (SAME_FRAME_SCENE && entityParts > 0 ? ", " + worldEntities.blendedParts()
                                        + " blended entity parts" : "")
                                + (ANGELICA_ENTITY_DEPTH_ONLY && RemixClient.angelicaLoaded()
                                        ? ", " + entityDepthOnlyParts + " depth-only entity/chest parts ("
                                                + entityDepthOnlyFrames + " frames)" : "")
                                + (CAPTURE_FIRST_PERSON ? ", " + worldEntities.viewModelParts() + " first-person parts"
                                        + (NATIVE_FIRST_PERSON_HAND
                                                ? (lastNativeHandOwned ? " (native RTX hand)" : " (host hand: " + firstPersonState + ")")
                                                : " (host color)") : "")
                                + (offFrustumEntities == null ? "" : ", " + worldEntities.offFrustumParts()
                                        + " off-frustum parts (" + offFrustumEntities.lastOffFrustumEntities() + " entities, "
                                        + offFrustumEntities.lastOffFrustumChests() + " chests"
                                        + (offFrustumEntities.lastOffFrustumBeacons() == 0 ? "" : ", " + offFrustumEntities.lastOffFrustumBeacons() + " beacons")
                                        + (offFrustumEntities.lastOffFrustumTesrs() == 0 ? "" : ", " + offFrustumEntities.lastOffFrustumTesrs() + " TESRs")
                                        + (offFrustumEntities.lastFirstPersonPlayerCaptured() ? ", 1p shadow" : "") + ")"))
                + (worldParticles == null ? "" : particleCaptureFailed ? ", native particles unavailable"
                        : ", " + particleParts + " native particles"
                                + (worldParticles.lastHostFallbackCount() > 0
                                        ? " (" + worldParticles.lastHostFallbackCount() + " host fallback)" : ""))
                + (heldTorchEffects == null || heldTorchEffects.lastFlameCount() == 0 ? ""
                        : ", " + heldTorchEffects.lastFirstPersonFlames() + " fp / "
                                + heldTorchEffects.lastFlameCount() + " total held torch flames ("
                                + heldTorchEffects.lastSmokeCount() + " smoke)")
                + (endPortalQuads == 0 ? "" : ", " + endPortalQuads + " End Portal quads")
                + (gtswnWireless == null || (gtswnWireless.lastNodeCount() == 0 && gtswnWireless.lastCubeCount() == 0)
                        ? ""
                        : ", gtswn=" + gtswnWireless.lastNodeCount() + " nodes / " + gtswnWireless.lastCubeCount()
                                + " cubes / " + gtswnWireless.lastLightCount() + " lights")
                + (modEffects == null || (modEffects.lastQuadCount() == 0 && modEffects.lastLightCount() == 0)
                        ? ""
                        : ", modFx=" + modEffects.lastQuadCount() + " quads / " + modEffects.lastLightCount() + " lights")
                + (rainSurfaces == null || (rainSurfaces.wetnessLevel() == 0 && !rainSurfaces.ripplesActive()) ? ""
                        : ", rainWet=" + rainSurfaces.wetnessLevel() + "/" + WetSurfaceMath.LEVELS
                                + " (puddles=" + rainSurfaces.puddleQuadCount()
                                + ", ripples=" + rainSurfaces.rippleQuadCount() + ")")
                + (shoreFoam == null || shoreFoam.stripCount() == 0 ? ""
                        : ", shoreFoam=" + shoreFoam.stripCount())
                + (nativeWeatherParticles == 0 ? "" : ", litWeather=" + nativeWeatherParticles)
                + ", origin=(" + camera.originX() + "," + camera.originZ() + ") originMoves=" + renderOrigin.moveCount()
                + (waterRapids.totalSpawned() == 0 ? "" : ", " + waterRapids.totalSpawned() + " rapid foam particles")
                + (outlineEdges == 0 ? "" : ", " + outlineEdges + " outline edges")
                + (damageQuads == 0 ? "" : ", " + damageQuads + " block damage quads")
                + (nameplateCount == 0 ? "" : ", " + nameplateCount + " native nameplates")
                + ", waterNormals=" + terrain.waterNormalsSource()
                + (SAME_FRAME_SCENE ? ", " + sameFrameComposites + " same-frame scene composites, "
                        + lateRasterComposites + " late raster composites, "
                        + deferredWaterFrames + " deferred water composites"
                        + (!ANGELICA_TRANSLUCENT_DEPTH_ONLY ? "" : ", " + translucentDepthOnlyFrames
                                + " depth-only translucent composites (" + translucentPassStatus + ")")
                        + (!SKIP_TRANSLUCENT_SORT ? "" : ", " + skippedTranslucentSorts + " translucent sorts skipped")
                        + (!EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW ? ""
                                : ", " + skippedOpaqueTerrainDraws + " opaque terrain draws skipped (experimental)")
                        + (checkedTranslucentSections == 0 ? ", translucent pass " + translucentPassStatus : ", " + unresolvedTranslucentSections
                                + "/" + checkedTranslucentSections + " translucent sections pending or host-only")
                        + (RemixClient.wantsPhysicalGlass() ? ", " + deferredGlassFrames + " stained glass/ice composites, "
                                + clearGlassFrames + " clear glass composites" : "") : "")
                + (machineMask == null ? "" : ", " + machineMask.reusedShapeMasks() + " entity/chest depth mask reuses, "
                        + machineMask.savedShapeDraws() + " batched depth draws avoided, "
                        + machineMask.reusedSectionMasks() + " machine section mask reuses, "
                        + machineMask.partialShapeMasks() + " partial depth updates, "
                        + (machineMask.mixedShapeMasks() == 0 ? ""
                                : machineMask.mixedShapeMasks() + " mixed section+model depth updates, ")
                        + machineMask.splitShapeMasks() + " multi-region depth updates, "
                        + machineMask.skippedShapeParts() + " unchanged depth parts skipped, "
                        + machineMask.skippedMachineSections() + " unaffected machine sections skipped")
                + (leafMask == null ? "" : ", " + leafMask.reusedSectionMasks() + " leaf section mask reuses")
                + (specialMask == null ? "" : ", " + specialMask.reusedTranslucentMasks() + " translucent terrain mask reuses")
                + (fallbackTranslucencyMask == null ? "" : ", " + fallbackTranslucencyMask.reusedTranslucentMasks()
                        + " fallback terrain mask reuses")
                + (pathStats == null ? "" : ", " + ((specialMask == null ? 0 : specialMask.savedSectionDraws())
                        + (fallbackTranslucencyMask == null ? 0 : fallbackTranslucencyMask.savedSectionDraws()))
                        + " section draws batched"
                        + (worldEntities == null ? "" : ", " + worldEntities.depthUploadStats())
                        + (specialMask == null ? "" : ", optics " + specialMask.sectionRepairStats())
                        + (leafMask == null ? "" : ", leaves " + leafMask.sectionRepairStats())
                        + (fallbackTranslucencyMask == null ? "" : ", fallback " + fallbackTranslucencyMask.sectionRepairStats()))
                + (tessellatorColor == null ? "" : ", " + tessellatorHandoffs + " Tessellator color handoffs, "
                        + tessellatorReplays + " raster replays")
                + (compositedFrames == 0 ? "" : ", RTX color " + outputWidth + "x" + outputHeight
                        + ", primary depth " + traceWidth + "x" + traceHeight);
    }

    @Override
    public void close() {
        scene.close(this);
    }

    Runnable deferNativeShutdown() {
        if (!nativePresent) return null;
        deferNativeShutdown = true;
        return this::shutdownNative;
    }

    private void shutdownNative() {
        MainThreadExec.runOnMainThread(api::shutdown);
    }

    @Override
    public void closeHostResources() {
        SceneCleanup.runAll(quadIndices::close, uploadArena::close, this::restoreMachineBloom,
                () -> { if (tessellatorColor != null) tessellatorColor.close(); },
                () -> { if (specialMask != null) specialMask.close(); },
                () -> { if (fallbackTranslucencyMask != null) fallbackTranslucencyMask.close(); },
                () -> { if (machineMask != null) machineMask.close(); },
                () -> { if (leafMask != null) leafMask.close(); },
                distantScene::reset, () -> { if (distantWaterMask != null) distantWaterMask.close(); },
                () -> { if (atmosphere != null) atmosphere.close(); },
                skyCelestials::close, profileDriver::close,
                weather::close,
                () -> { if (worldParticles != null) worldParticles.close(); },
                () -> { if (blockOutline != null) blockOutline.close(); },
                () -> { if (blockDamage != null) blockDamage.close(); },
                () -> { if (worldNameplates != null) worldNameplates.close(); },
                () -> { if (heldTorchEffects != null) heldTorchEffects.close(); },
                () -> { if (endPortals != null) endPortals.close(); },
                () -> { if (gtswnWireless != null) gtswnWireless.close(); },
                () -> { if (modEffects != null) modEffects.close(); },
                () -> { if (shaderVaos != null) shaderVaos.close(); },
                () -> { if (rainSurfaces != null) rainSurfaces.close(); },
                () -> { if (shoreFoam != null) shoreFoam.close(); },
                () -> { if (nativeWeather != null) nativeWeather.close(); },
                benchmark::reset, joinBurstHold::reset,
                underwaterLook::close, () -> { if (weatherLook != null) weatherLook.restore(); },
                composite::close, interop::destroy,
                // Offscreen runtime shutdown can block; its hidden window follows the process lifetime.
                () -> { if (nativePresent && !deferNativeShutdown) shutdownNative(); });
    }
}
