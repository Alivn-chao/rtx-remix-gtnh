package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class CameraPathAndShotTest {

    @Test
    void validatesAndSanitizesCameraNames() {
        assertTrue(CameraNames.isValid("flythrough_01-day"));
        assertFalse(CameraNames.isValid(""));
        assertFalse(CameraNames.isValid("../escape"));
        assertFalse(CameraNames.isValid("space name"));
        assertThrows(IllegalArgumentException.class, () -> CameraNames.requireValid("bad/path"));
        assertEquals("My_World_2_9_3", CameraNames.sanitizeWorldKey("My World 2.9.3"));
    }

    @Test
    void pchipInterpolationPreservesMonotonicityAndUnwrapsYawAndTimeOfDay() {
        var path = new CameraPath(List.of(
                new CameraPath.Waypoint(0.0, 0.0, 64.0, 0.0, 170.0, 0.0, 23500.0, 70.0),
                new CameraPath.Waypoint(2.0, 10.0, 68.0, 5.0, -170.0, 10.0, 500.0, 80.0),
                new CameraPath.Waypoint(4.0, 10.0, 68.0, 20.0, -160.0, 10.0, 1500.0, 90.0)
        ));
        assertEquals(4.0, path.durationSeconds(), 1e-9);

        // Midpoint of first segment: yaw must cross 180 deg smoothly (never swinging backwards through 0!).
        var mid1 = path.sample(1.0);
        double wrappedYaw = ((mid1.yaw() % 360.0) + 360.0) % 360.0;
        assertTrue(wrappedYaw > 175.0 && wrappedYaw < 185.0,
                "Expected shortest-arc yaw crossing ~180 deg, got " + wrappedYaw);
        // Time of day must cross midnight smoothly (~0 or ~24000, never swinging through 12000!).
        assertTrue(mid1.timeOfDay() < 500.0 || mid1.timeOfDay() > 23500.0,
                "Expected shortest-arc midnight crossing, got " + mid1.timeOfDay());
        assertNotNull(mid1.fov());
        assertTrue(mid1.fov() >= 70.0 && mid1.fov() <= 80.0);

        // Flat segment [2..4] on X=10, Y=68 must have zero PCHIP overshoot!
        for (double t = 2.0; t <= 4.0; t += 0.1) {
            var s = path.sample(t);
            assertEquals(10.0, s.x(), 1e-6);
            assertEquals(68.0, s.y(), 1e-6);
            assertTrue(s.z() >= 5.0 - 1e-6 && s.z() <= 20.0 + 1e-6);
        }
    }

    @Test
    void codecRoundTripsCameraPathAndStillShots(@TempDir Path tempDir) throws Exception {
        var original = new CameraPath(List.of(
                new CameraPath.Waypoint(0.0, 1.5, 65.0, -3.25, 45.0, -12.5, 6000.0, 75.0),
                new CameraPath.Waypoint(3.5, 12.0, 72.5, 8.75, 135.0, 5.0, 12500.0, 65.0)
        ));
        Path pathFile = tempDir.resolve("orbit.json");
        CameraPathCodec.write(pathFile, original);
        CameraPath decoded = CameraPathCodec.read(pathFile);
        assertEquals(original.waypoints().size(), decoded.waypoints().size());
        assertEquals(original.durationSeconds(), decoded.durationSeconds(), 1e-5);
        assertEquals(original.sample(1.75).x(), decoded.sample(1.75).x(), 1e-4);

        Map<String, StillShot> shots = new LinkedHashMap<>();
        shots.put("spawn_vista", new StillShot("spawn_vista", 0, 10.5, 70.0, -4.5, 90f, -15f, 1000L, 70f));
        shots.put("nether_gate", new StillShot("nether_gate", -1, -20.0, 64.0, 12.0, -45f, 5f, 18000L, 85f));
        Path shotsFile = tempDir.resolve("still-shots.json");
        StillShotCodec.save(shotsFile, shots);
        Map<String, StillShot> loaded = StillShotCodec.load(shotsFile);
        assertEquals(2, loaded.size());
        assertEquals(-1, loaded.get("nether_gate").dimensionId());
        assertEquals(85f, loaded.get("nether_gate").fov(), 1e-3f);
    }

    @Test
    void presentationAndFixed60ClocksHandleStallsAndPauses() {
        var rt = new PlaybackClock.Presentation(1_000_000_000L);
        // Normal 16ms frame
        assertEquals(0.016, rt.advance(1_016_000_000L, 1.0), 1e-6);
        // 300ms stall clamped to 50ms advance + banked lag
        double afterStall = rt.advance(1_316_000_000L, 1.0);
        assertEquals(0.066, afterStall, 1e-6);
        // Next normal 20ms frame catches up at 1.25x = 25ms
        assertEquals(0.091, rt.advance(1_336_000_000L, 1.0), 1e-6);
        // Hard 2-second gap drops lag and advances 0
        assertEquals(0.091, rt.advance(3_336_000_000L, 1.0), 1e-6);

        var fixed = new PlaybackClock.Fixed60();
        assertEquals(0.0, fixed.advance(0L, 1.0), 1e-9);
        assertEquals(1.0 / 60.0, fixed.advance(0L, 1.0), 1e-9);
        fixed.pause();
        assertEquals(1.0 / 60.0, fixed.advance(0L, 1.0), 1e-9);
        fixed.resume(0L);
        assertEquals(2.0 / 60.0, fixed.advance(0L, 1.0), 1e-9);
    }
}
