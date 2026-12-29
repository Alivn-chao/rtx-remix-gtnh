/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.CameraNames;
import com.nvidia.rtxremix.core.CameraPath;
import com.nvidia.rtxremix.core.CameraPath.Sample;
import com.nvidia.rtxremix.core.CameraPath.Waypoint;
import com.nvidia.rtxremix.core.CameraPathCodec;
import com.nvidia.rtxremix.core.PlaybackClock;
import com.nvidia.rtxremix.core.StillShot;
import com.nvidia.rtxremix.core.StillShotCodec;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.WorldServer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 1.7.10 client camera director for PCHIP {@link CameraPath} recording/playback
 * and named {@link StillShot} bookmarks, with zero-jitter per-frame pose override
 * and integrated-server tick marshaling.
 */
public final class CameraDirector {
    private static final Logger LOG = LogManager.getLogger("RTXRemixGTNH");
    private static final double AUTO_RECORD_INTERVAL_SEC = 0.5;
    private static final double AUTO_RECORD_MIN_DIST_SQ = 0.35 * 0.35;
    private static final double AUTO_RECORD_MIN_ANGLE_DEG = 4.0;

    private static final ConcurrentLinkedQueue<Runnable> SERVER_TASKS = new ConcurrentLinkedQueue<>();

    private static boolean recording;
    private static String recordingName;
    private static long recordingStartNanos;
    private static double lastAutoSampleSec;
    private static final List<Waypoint> draftWaypoints = new ArrayList<>();

    private static CameraPath activePath;
    private static String activePathName;
    private static PlaybackClock activeClock;
    private static double playbackSpeed = 1.0;
    private static float savedFov = -1f;
    private static boolean savedFovValid;
    private static boolean pendingScreenshot;
    private static String pendingScreenshotName;

    private CameraDirector() {}

    public static boolean isControllingView() {
        return activePath != null && activeClock != null;
    }

    public static boolean isRecording() {
        return recording;
    }

    public static void onWorldChanged() {
        stopPlaybackInternal(false);
        recording = false;
        recordingName = null;
        draftWaypoints.clear();
        SERVER_TASKS.clear();
        pendingScreenshot = false;
    }

    public static void onFrameStart(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            if (activePath != null) stopPlaybackInternal(false);
            return;
        }
        if (activePath != null && activeClock != null) {
            double elapsed = activeClock.advance(System.nanoTime(), playbackSpeed);
            Sample sample = activePath.sample(elapsed);
            applyPose(mc, sample.x(), sample.y(), sample.z(),
                    (float) sample.yaw(), (float) sample.pitch(),
                    Math.round(sample.timeOfDay()), sample.fov());
            if (!activeClock.isPaused() && elapsed >= activePath.durationSeconds()) {
                String finished = activePathName;
                stopPlaybackInternal(true);
                LOG.info("RTX Remix camera path '{}' playback finished.", finished);
            }
        } else if (recording) {
            long now = System.nanoTime();
            double elapsed = Math.max(0.0, (now - recordingStartNanos) * 1.0e-9);
            if (elapsed - lastAutoSampleSec >= AUTO_RECORD_INTERVAL_SEC) {
                Waypoint current = captureCurrentWaypoint(mc, elapsed);
                if (draftWaypoints.isEmpty() || movedEnough(draftWaypoints.get(draftWaypoints.size() - 1), current)) {
                    draftWaypoints.add(current);
                    lastAutoSampleSec = elapsed;
                }
            }
        }
        if (pendingScreenshot) {
            pendingScreenshot = false;
            try {
                Path dir = worldDirectory(mc);
                Files.createDirectories(dir);
                String fileName = (pendingScreenshotName != null ? pendingScreenshotName : "shot") + ".png";
                ScreenShotHelper.saveScreenshot(dir.toFile(), fileName, mc.displayWidth, mc.displayHeight,
                        mc.getFramebuffer());
            } catch (Exception error) {
                LOG.warn("Unable to save StillShot screenshot.", error);
            }
        }
    }

    public static void drainServerTasks() {
        Runnable task;
        while ((task = SERVER_TASKS.poll()) != null) {
            try {
                task.run();
            } catch (RuntimeException error) {
                LOG.debug("Deferred camera server task skipped.", error);
            }
        }
    }

    public static String handleCamCommand(String[] args) {
        if (args.length < 2) {
            return "Usage: /rtxremix cam <record <name>|add [sec]|save [name]|play <name> [time|fixed-60] [speed]|pause|resume|seek <sec>|stop|list|delete <name>|status>";
        }
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            return "RTX Remix camera: join a world first.";
        }
        return switch (args[1].toLowerCase(Locale.ROOT)) {
            case "record", "start" -> startRecording(mc, args.length >= 3 ? args[2] : "default");
            case "add" -> addWaypoint(mc, args.length >= 3 ? args[2] : null);
            case "save" -> saveDraft(mc, args.length >= 3 ? args[2] : recordingName);
            case "play" -> startPlayback(mc, args);
            case "pause" -> pausePlayback();
            case "resume" -> resumePlayback();
            case "seek" -> args.length >= 3 ? seekPlayback(mc, args[2]) : "Usage: /rtxremix cam seek <seconds>";
            case "stop" -> stopAny(mc);
            case "list" -> listPaths(mc);
            case "delete", "remove" -> args.length >= 3 ? deletePath(mc, args[2]) : "Usage: /rtxremix cam delete <name>";
            case "status" -> statusSummary();
            default -> "Usage: /rtxremix cam <record|add|save|play|pause|resume|seek|stop|list|delete|status>";
        };
    }

    public static String handleShotCommand(String[] args) {
        if (args.length < 2) {
            return "Usage: /rtxremix shot <mark <name>|goto <name>|snap <name>|list|remove <name>>";
        }
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            return "RTX Remix shot: join a world first.";
        }
        return switch (args[1].toLowerCase(Locale.ROOT)) {
            case "mark", "save" -> args.length >= 3 ? markShot(mc, args[2]) : "Usage: /rtxremix shot mark <name>";
            case "goto", "go" -> args.length >= 3 ? gotoShot(mc, args[2], false) : "Usage: /rtxremix shot goto <name>";
            case "snap" -> args.length >= 3 ? gotoShot(mc, args[2], true) : "Usage: /rtxremix shot snap <name>";
            case "list" -> listShots(mc);
            case "remove", "delete" -> args.length >= 3 ? removeShot(mc, args[2]) : "Usage: /rtxremix shot remove <name>";
            default -> "Usage: /rtxremix shot <mark|goto|snap|list|remove>";
        };
    }

    public static String startPlaybackForTest(Minecraft mc, String name, CameraPath path,
            PlaybackClock.Mode mode, double speed) {
        stopPlaybackInternal(false);
        activePath = path;
        activePathName = name;
        playbackSpeed = Math.max(0.05, Math.min(10.0, speed));
        activeClock = mode == PlaybackClock.Mode.FIXED_60
                ? new PlaybackClock.Fixed60()
                : new PlaybackClock.Presentation(System.nanoTime());
        if (mc != null && mc.gameSettings != null) {
            savedFov = mc.gameSettings.fovSetting;
            savedFovValid = true;
        }
        return "Playing camera path '" + name + "' (" + String.format(Locale.ROOT, "%.2fs", path.durationSeconds()) + ").";
    }

    public static void stopPlayback() {
        stopPlaybackInternal(true);
    }

    private static String startRecording(Minecraft mc, String rawName) {
        try {
            String name = CameraNames.requireValid(rawName);
            stopPlaybackInternal(true);
            draftWaypoints.clear();
            recordingName = name;
            recordingStartNanos = System.nanoTime();
            lastAutoSampleSec = 0.0;
            draftWaypoints.add(captureCurrentWaypoint(mc, 0.0));
            recording = true;
            return "RTX Remix camera: recording '" + name + "' (waypoint #1 captured). Move around and run /rtxremix cam stop to save.";
        } catch (IllegalArgumentException error) {
            return "RTX Remix camera: " + error.getMessage();
        }
    }

    private static String addWaypoint(Minecraft mc, String rawSeconds) {
        double t;
        if (rawSeconds != null) {
            try {
                t = Double.parseDouble(rawSeconds);
            } catch (NumberFormatException error) {
                return "RTX Remix camera: invalid timestamp '" + rawSeconds + "'.";
            }
        } else if (recording) {
            t = Math.max(0.01, (System.nanoTime() - recordingStartNanos) * 1.0e-9);
        } else {
            t = draftWaypoints.isEmpty() ? 0.0 : draftWaypoints.get(draftWaypoints.size() - 1).timeSeconds() + 2.0;
        }
        if (!draftWaypoints.isEmpty() && t <= draftWaypoints.get(draftWaypoints.size() - 1).timeSeconds()) {
            t = draftWaypoints.get(draftWaypoints.size() - 1).timeSeconds() + 0.1;
        }
        draftWaypoints.add(captureCurrentWaypoint(mc, t));
        return String.format(Locale.ROOT, "RTX Remix camera: added waypoint #%d at t=%.2fs.", draftWaypoints.size(), t);
    }

    private static String saveDraft(Minecraft mc, String rawName) {
        String target = (rawName == null || rawName.isBlank()) ? "default" : rawName;
        try {
            String name = CameraNames.requireValid(target);
            if (recording) {
                double elapsed = Math.max(0.05, (System.nanoTime() - recordingStartNanos) * 1.0e-9);
                if (draftWaypoints.isEmpty() || elapsed > draftWaypoints.get(draftWaypoints.size() - 1).timeSeconds() + 0.05) {
                    draftWaypoints.add(captureCurrentWaypoint(mc, elapsed));
                }
                recording = false;
            }
            if (draftWaypoints.size() < 2) {
                return "RTX Remix camera: need at least 2 waypoints before saving (current: " + draftWaypoints.size() + ").";
            }
            CameraPath path = new CameraPath(draftWaypoints);
            Path file = pathFile(mc, name);
            CameraPathCodec.write(file, path);
            int count = draftWaypoints.size();
            draftWaypoints.clear();
            recordingName = null;
            return String.format(Locale.ROOT, "RTX Remix camera: saved '%s' (%d waypoints, %.2fs).",
                    name, count, path.durationSeconds());
        } catch (IllegalArgumentException | IOException error) {
            return "RTX Remix camera: unable to save path (" + error.getMessage() + ").";
        }
    }

    private static String startPlayback(Minecraft mc, String[] args) {
        if (args.length < 3) return "Usage: /rtxremix cam play <name> [time|fixed-60] [speed]";
        try {
            String name = CameraNames.requireValid(args[2]);
            Path file = pathFile(mc, name);
            if (!Files.isRegularFile(file)) {
                return "RTX Remix camera: path '" + name + "' not found.";
            }
            CameraPath path = CameraPathCodec.read(file);
            PlaybackClock.Mode mode = PlaybackClock.Mode.TIME;
            double speed = 1.0;
            for (int i = 3; i < args.length; i++) {
                String tok = args[i].toLowerCase(Locale.ROOT);
                if (tok.equals("fixed-60") || tok.equals("fixed60") || tok.equals("60")) {
                    mode = PlaybackClock.Mode.FIXED_60;
                } else if (tok.equals("time") || tok.equals("realtime")) {
                    mode = PlaybackClock.Mode.TIME;
                } else {
                    try {
                        speed = Double.parseDouble(tok);
                    } catch (NumberFormatException ignored) {}
                }
            }
            recording = false;
            return startPlaybackForTest(mc, name, path, mode, speed);
        } catch (IllegalArgumentException | IOException error) {
            return "RTX Remix camera: unable to load path (" + error.getMessage() + ").";
        }
    }

    private static String pausePlayback() {
        if (activeClock == null) return "RTX Remix camera: not currently playing.";
        activeClock.pause();
        return String.format(Locale.ROOT, "RTX Remix camera: paused '%s' at %.2fs.",
                activePathName, activeClock.positionSeconds());
    }

    private static String resumePlayback() {
        if (activeClock == null) return "RTX Remix camera: not currently playing.";
        activeClock.resume(System.nanoTime());
        return String.format(Locale.ROOT, "RTX Remix camera: resumed '%s' at %.2fs.",
                activePathName, activeClock.positionSeconds());
    }

    private static String seekPlayback(Minecraft mc, String rawSeconds) {
        if (activePath == null || activeClock == null) return "RTX Remix camera: not currently playing.";
        try {
            double sec = Math.max(0.0, Math.min(activePath.durationSeconds(), Double.parseDouble(rawSeconds)));
            activeClock.seek(sec, System.nanoTime());
            Sample s = activePath.sample(sec);
            applyPose(mc, s.x(), s.y(), s.z(), (float) s.yaw(), (float) s.pitch(),
                    Math.round(s.timeOfDay()), s.fov());
            return String.format(Locale.ROOT, "RTX Remix camera: seeked '%s' to %.2fs.", activePathName, sec);
        } catch (NumberFormatException error) {
            return "RTX Remix camera: invalid seek time '" + rawSeconds + "'.";
        }
    }

    private static String stopAny(Minecraft mc) {
        if (recording) {
            return saveDraft(mc, recordingName);
        }
        if (activePath != null) {
            String name = activePathName;
            stopPlaybackInternal(true);
            return "RTX Remix camera: stopped playback of '" + name + "'.";
        }
        return "RTX Remix camera: idle.";
    }

    private static String listPaths(Minecraft mc) {
        Path dir = worldDirectory(mc);
        if (!Files.isDirectory(dir)) return "RTX Remix camera: no saved paths for this world.";
        List<String> names = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".json") && !n.equals("still-shots.json"))
                    .map(n -> n.substring(0, n.length() - 5))
                    .sorted(Comparator.naturalOrder())
                    .forEach(names::add);
        } catch (IOException error) {
            return "RTX Remix camera: unable to list paths (" + error.getMessage() + ").";
        }
        return names.isEmpty()
                ? "RTX Remix camera: no saved paths for this world."
                : "RTX Remix camera paths (" + names.size() + "): " + String.join(", ", names);
    }

    private static String deletePath(Minecraft mc, String rawName) {
        try {
            String name = CameraNames.requireValid(rawName);
            Path file = pathFile(mc, name);
            if (!Files.deleteIfExists(file)) return "RTX Remix camera: path '" + name + "' does not exist.";
            return "RTX Remix camera: deleted path '" + name + "'.";
        } catch (IllegalArgumentException | IOException error) {
            return "RTX Remix camera: unable to delete path (" + error.getMessage() + ").";
        }
    }

    private static String statusSummary() {
        if (activePath != null && activeClock != null) {
            return String.format(Locale.ROOT, "RTX Remix camera: playing '%s' (%s, %.2f/%.2fs, speed=%.2fx%s).",
                    activePathName, activeClock.mode(), activeClock.positionSeconds(),
                    activePath.durationSeconds(), playbackSpeed,
                    activeClock.isPaused() ? ", paused" : "");
        }
        if (recording) {
            return "RTX Remix camera: recording '" + recordingName + "' (" + draftWaypoints.size() + " waypoints).";
        }
        return "RTX Remix camera: idle (" + draftWaypoints.size() + " staged waypoints).";
    }

    private static String markShot(Minecraft mc, String rawName) {
        try {
            String name = CameraNames.requireValid(rawName);
            var player = mc.thePlayer;
            double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
            int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
            long tod = Math.floorMod(mc.theWorld.getWorldTime(), 24000L);
            StillShot shot = new StillShot(name, dim, player.posX, feetY, player.posZ,
                    player.rotationYaw, player.rotationPitch, tod, mc.gameSettings.fovSetting);
            Path file = shotsFile(mc);
            Map<String, StillShot> all = StillShotCodec.load(file);
            all.put(name, shot);
            StillShotCodec.save(file, all);
            return String.format(Locale.ROOT, "RTX Remix shot: saved '%s' at (%.2f, %.2f, %.2f) yaw=%.1f pitch=%.1f dim=%d.",
                    name, shot.x(), shot.y(), shot.z(), shot.yaw(), shot.pitch(), shot.dimensionId());
        } catch (IllegalArgumentException | IOException error) {
            return "RTX Remix shot: unable to save (" + error.getMessage() + ").";
        }
    }

    private static String gotoShot(Minecraft mc, String rawName, boolean snap) {
        try {
            String name = CameraNames.requireValid(rawName);
            Path file = shotsFile(mc);
            Map<String, StillShot> all = StillShotCodec.load(file);
            StillShot shot = all.get(name);
            if (shot == null) return "RTX Remix shot: '" + name + "' not found.";
            int currentDim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
            if (shot.dimensionId() != currentDim) {
                return "RTX Remix shot: '" + name + "' is in dimension " + shot.dimensionId()
                        + " (current: " + currentDim + ").";
            }
            stopPlaybackInternal(false);
            applyPose(mc, shot.x(), shot.y(), shot.z(), shot.yaw(), shot.pitch(), shot.timeOfDay(), (double) shot.fov());
            if (snap) {
                pendingScreenshot = true;
                pendingScreenshotName = name;
            }
            return "RTX Remix shot: moved to '" + name + "'" + (snap ? " (screenshot queued)." : ".");
        } catch (IllegalArgumentException | IOException error) {
            return "RTX Remix shot: unable to load (" + error.getMessage() + ").";
        }
    }

    private static String listShots(Minecraft mc) {
        try {
            Map<String, StillShot> all = StillShotCodec.load(shotsFile(mc));
            if (all.isEmpty()) return "RTX Remix shots: none saved for this world.";
            return "RTX Remix shots (" + all.size() + "): " + String.join(", ", all.keySet());
        } catch (IOException error) {
            return "RTX Remix shots: unable to list (" + error.getMessage() + ").";
        }
    }

    private static String removeShot(Minecraft mc, String rawName) {
        try {
            String name = CameraNames.requireValid(rawName);
            Path file = shotsFile(mc);
            Map<String, StillShot> all = StillShotCodec.load(file);
            if (all.remove(name) == null) return "RTX Remix shot: '" + name + "' not found.";
            StillShotCodec.save(file, all);
            return "RTX Remix shot: removed '" + name + "'.";
        } catch (IllegalArgumentException | IOException error) {
            return "RTX Remix shot: unable to remove (" + error.getMessage() + ").";
        }
    }

    private static void stopPlaybackInternal(boolean restoreState) {
        activePath = null;
        activePathName = null;
        activeClock = null;
        if (restoreState && savedFovValid) {
            var mc = Minecraft.getMinecraft();
            if (mc != null && mc.gameSettings != null) {
                mc.gameSettings.fovSetting = savedFov;
            }
        }
        savedFovValid = false;
    }

    private static Waypoint captureCurrentWaypoint(Minecraft mc, double elapsedSeconds) {
        var player = mc.thePlayer;
        double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
        long tod = Math.floorMod(mc.theWorld.getWorldTime(), 24000L);
        return new Waypoint(elapsedSeconds, player.posX, feetY, player.posZ,
                player.rotationYaw, player.rotationPitch, tod, (double) mc.gameSettings.fovSetting);
    }

    private static boolean movedEnough(Waypoint prev, Waypoint curr) {
        double dx = curr.x() - prev.x();
        double dy = curr.y() - prev.y();
        double dz = curr.z() - prev.z();
        if (dx * dx + dy * dy + dz * dz >= AUTO_RECORD_MIN_DIST_SQ) return true;
        double dYaw = Math.abs(curr.yaw() - prev.yaw()) % 360.0;
        if (dYaw > 180.0) dYaw = 360.0 - dYaw;
        return dYaw >= AUTO_RECORD_MIN_ANGLE_DEG || Math.abs(curr.pitch() - prev.pitch()) >= AUTO_RECORD_MIN_ANGLE_DEG;
    }

    private static void applyPose(Minecraft mc, double x, double feetY, double z,
            float yaw, float pitch, long timeOfDay, Double fov) {
        var player = mc.thePlayer;
        double posY = feetY + player.yOffset;
        player.setPosition(x, posY, z);
        player.prevPosX = player.lastTickPosX = player.posX;
        player.prevPosY = player.lastTickPosY = player.posY;
        player.prevPosZ = player.lastTickPosZ = player.posZ;
        player.rotationYaw = player.prevRotationYaw = player.rotationYawHead = player.prevRotationYawHead = yaw;
        player.rotationPitch = player.prevRotationPitch = pitch;
        player.motionX = player.motionY = player.motionZ = 0.0;
        player.cameraYaw = player.prevCameraYaw = 0.0f;
        player.cameraPitch = player.prevCameraPitch = 0.0f;
        if (fov != null && mc.gameSettings != null) {
            mc.gameSettings.fovSetting = fov.floatValue();
        }
        if (mc.theWorld != null) {
            mc.theWorld.setWorldTime(timeOfDay);
        }
        String playerName = player.getCommandSenderName();
        int dimId = mc.theWorld != null && mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        SERVER_TASKS.add(() -> {
            MinecraftServer server = MinecraftServer.getServer();
            if (server == null) return;
            WorldServer ws = server.worldServerForDimension(dimId);
            if (ws != null) ws.setWorldTime(timeOfDay);
            EntityPlayerMP mp = server.getConfigurationManager().func_152612_a(playerName);
            if (mp != null) {
                mp.rotationYaw = mp.prevRotationYaw = yaw;
                mp.rotationPitch = mp.prevRotationPitch = pitch;
                mp.setPositionAndUpdate(x, feetY, z);
            }
        });
    }

    private static Path worldDirectory(Minecraft mc) {
        String key = "default";
        if (mc.isSingleplayer() && mc.getIntegratedServer() != null) {
            key = CameraNames.sanitizeWorldKey(mc.getIntegratedServer().getFolderName());
        } else if (mc.func_147104_D() != null && mc.func_147104_D().serverIP != null) {
            key = CameraNames.sanitizeWorldKey(mc.func_147104_D().serverIP);
        }
        return mc.mcDataDir.toPath().resolve("camera-paths").resolve(key);
    }

    private static Path pathFile(Minecraft mc, String name) {
        return worldDirectory(mc).resolve(name + ".json");
    }

    private static Path shotsFile(Minecraft mc) {
        return worldDirectory(mc).resolve("still-shots.json");
    }
}
