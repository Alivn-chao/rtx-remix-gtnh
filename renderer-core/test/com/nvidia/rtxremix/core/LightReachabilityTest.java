package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.core.light.TerrainLightReach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LightReachabilityTest {
    @Test void unknownSeedMissingNeighborAndPendingUploadsFailOpen() {
        var reach = new LightReachability();
        assertFalse(reach.ensureReachabilityOnce(-1, 4, 3, false));
        var left = corridor(-16, false);
        reach.replace(null, left);
        assertTrue(reach.ensureReachabilityOnce(-1, 4, 3, false), "gather local candidates on first boundary");
        assertFalse(reach.complete());
        assertTrue(reach.reachable(4, 4, 8));
        assertTrue(reach.reachable(-2, 4, 8));
        assertFalse(reach.ensureReachabilityOnce(-1, 4, 3, false));
        assertTrue(reach.reachable(-2, 4, 8), "air connected to a section face stays lit");
        var right = corridor(0, false);
        reach.replace(null, right);
        assertTrue(reach.ensureReachabilityOnce(-1, 4, 3, false));
        assertTrue(reach.complete());
        assertTrue(reach.reachable(4, 4, 3));
        assertFalse(reach.reachable(4, 4, 8));
        assertFalse(reach.ensureReachabilityOnce(4, 4, 3, false));
        assertFalse(reach.ensureReachabilityOnce(4, 4, 3, true));
        assertFalse(reach.reachable(4, 4, 8));
        var door = corridor(0, true);
        reach.replace(right, door);
        assertTrue(reach.ensureReachabilityOnce(4, 4, 3, true));
        assertTrue(reach.reachable(4, 4, 8));
        reach.replace(door, right);
        assertTrue(reach.ensureReachabilityOnce(4, 4, 3, false));
        reach.replace(left, null);
        assertTrue(reach.ensureReachabilityOnce(4, 4, 3, false));
        assertFalse(reach.complete());
        assertTrue(reach.reachable(4, 4, 8));
    }

    @Test void unchangedOpacityReusesFloodAndOpeningOrMovingThroughPartitionReseeds() {
        var reach = new LightReachability();
        var left = corridor(-16, false);
        var right = corridor(0, false);
        reach.replace(null, left);
        reach.replace(null, right);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, false));
        assertFalse(reach.reachable(-5, 4, 8));
        reach.replace(right, corridor(0, false));
        assertFalse(reach.ensureReachabilityOnce(1, 4, 3, false));
        assertTrue(reach.ensureReachabilityOnce(1, 4, 8, false));
        assertFalse(reach.reachable(1, 4, 3));
        var open = corridor(0, true);
        reach.replace(right, open);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 8, false));
        assertTrue(reach.reachable(-5, 4, 3));
        reach.replace(open, right);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 8, false));
        assertFalse(reach.reachable(-5, 4, 3));
        assertTrue(reach.ensureReachabilityOnce(1, 4, 5, false));
        assertTrue(reach.reachable(-5, 4, 3));
        reach.clear();
        assertFalse(reach.ensureReachabilityOnce(1, 4, 8, false));
    }

    @Test void editsBehindTheWallDoNotInvalidateAClosedRoomDuringUploads() {
        var reach = new LightReachability();
        var right = corridor(0, false);
        reach.replace(null, corridor(-16, false));
        reach.replace(null, right);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, false));
        assertFalse(reach.reachable(2, 4, 8));
        String room = reach.status();

        var changed = corridor(0, false);
        changed.markSolid(7, 4, 12);
        reach.replace(right, changed);
        assertFalse(reach.ensureReachabilityOnce(2, 4, 3, true));
        assertEquals(room, reach.status());
        assertFalse(reach.reachable(2, 4, 8));
        assertFalse(reach.ensureReachabilityOnce(2, 4, 3, false));

        // The solid face at z=5 was touched, even though no air beyond it was visited.
        reach.replace(changed, corridor(0, true));
        assertFalse(reach.complete());
        assertTrue(reach.reachable(2, 4, 8));
        assertTrue(reach.ensureReachabilityOnce(2, 4, 3, true));
        assertTrue(reach.ensureReachabilityOnce(2, 4, 3, false));
        assertTrue(reach.reachable(2, 4, 8));
    }

    @Test void closingAnAirCellAndMovingIntoASolidSeedNeverReuseTheFlood() {
        var reach = new LightReachability();
        var right = corridor(0, true);
        reach.replace(null, corridor(-16, false));
        reach.replace(null, right);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, false));
        reach.replace(right, corridor(0, false));
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, false));
        assertFalse(reach.reachable(1, 4, 8));
        assertTrue(reach.ensureReachabilityOnce(1, 4, 5, false));
        assertEquals("blocked-seed", reach.status());
        assertTrue(reach.reachable(1, 4, 8));
    }

    @Test void changingAQueriedEmissionPointRefreshesTheSelectionButKeepsTheClosedFlood() {
        var reach = new LightReachability();
        reach.replace(null, corridor(-16, false));
        reach.replace(null, corridor(0, false));
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, false));
        String room = reach.status();
        assertTrue(reach.reachable(33, 4, 8)); // missing section
        var remote = new LightReachability.Section(32, 0, 0);
        reach.replace(null, remote);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, true));
        assertFalse(reach.reachable(33, 4, 8));
        assertFalse(reach.ensureReachabilityOnce(1, 4, 3, true));
        var changed = new LightReachability.Section(32, 0, 0);
        changed.markSolid(2, 4, 8);
        reach.replace(remote, changed);
        assertFalse(reach.ensureReachabilityOnce(1, 4, 3, true));
        var blocked = new LightReachability.Section(32, 0, 0);
        blocked.markSolid(1, 4, 8);
        reach.replace(changed, blocked);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, true));
        assertTrue(reach.reachable(33, 4, 8)); // blocked emitting position stays conservative
        reach.replace(blocked, remote);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, true));
        assertFalse(reach.reachable(33, 4, 8));
        reach.replace(remote, null);
        assertTrue(reach.ensureReachabilityOnce(1, 4, 3, true));
        assertTrue(reach.reachable(33, 4, 8));
        assertEquals(room, reach.status());
    }

    @Test void incrementalRoomEditsAndSeedChangesMatchAnIndependentFlood() {
        var random = new java.util.Random(423871);
        var reach = new LightReachability();
        LightReachability.Section previous = null;
        boolean[] solid = new boolean[256];
        for (int i = 0; i < solid.length; i++) {
            int x = i % 16, z = i / 16;
            solid[i] = x == 0 || z == 0 || x == 15 || z == 15 || x == 8 || z == 6;
        }
        int seed = 3 * 16 + 5;
        int[] emitters = {35, 43, 163, 175, 119, 94, 98};
        boolean[] retained = new boolean[emitters.length];
        for (int step = 0; step < 400; step++) {
            int cell = 16 * (1 + random.nextInt(14)) + 1 + random.nextInt(14);
            if ((step & 3) == 0) cell = (step & 4) == 0 ? 56 : 98;
            solid[cell] = !solid[cell];
            if (step % 9 == 0) seed = 16 * (1 + random.nextInt(14)) + 1 + random.nextInt(14);
            var next = new LightReachability.Section(-16, 0, -16);
            for (int i = 0; i < solid.length; i++) {
                next.markSolid(i % 16, 3, i / 16);
                next.markSolid(i % 16, 5, i / 16);
                if (solid[i]) next.markSolid(i % 16, 4, i / 16);
            }
            reach.replace(previous, next);
            previous = next;
            boolean refresh = reach.ensureReachabilityOnce(seed % 16 - 16, 4, seed / 16 - 16, false);
            assertEquals(!solid[seed], reach.complete(), "seed at step " + step);
            boolean[] seen = new boolean[256];
            var pending = new java.util.ArrayDeque<Integer>();
            if (!solid[seed]) pending.add(seed);
            while (!pending.isEmpty()) {
                int i = pending.remove();
                if (seen[i] || solid[i]) continue;
                seen[i] = true;
                pending.add(i + 1);
                pending.add(i - 1);
                pending.add(i + 16);
                pending.add(i - 16);
            }
            for (int k = 0; k < emitters.length; k++) {
                int i = emitters[k];
                if (refresh || step == 0) retained[k] = reach.reachable(i % 16 - 16, 4, i / 16 - 16);
                assertEquals(solid[seed] || solid[i] || seen[i], retained[k], "step " + step + " at " + i);
            }
        }
    }

    @Test void partiallyBuiltFloodNeverRejectsAndSubsequentFramesFinish() {
        var reach = new LightReachability();
        for (int y = 0; y < 64; y += 16) {
            var section = new LightReachability.Section(0, y, 0);
            for (int j = 0; j < 16; j++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                if (j + y == 0 || j + y == 62 || x == 0 || z == 0 || x == 15 || z == 15) {
                    section.markSolid(x, j, z);
                }
            }
            reach.replace(null, section);
        }
        assertFalse(reach.ensureReachabilityOnce(4, 1, 4, false));
        assertTrue(reach.reachable(4, 63, 4));
        assertTrue(reach.ensureReachabilityOnce(4, 1, 4, false));
        assertTrue(reach.reachable(4, 61, 4));
        assertFalse(reach.reachable(4, 63, 4));
    }

    @Test void openCameraOnlyExcludesAirEnclosedEntirelyInsideOnePublishedSection() {
        var reach = new LightReachability();
        var cells = machineRoom(-16, false);
        reach.replace(null, cells);
        reach.ensureReachabilityOnce(-16, 2, 0, false);
        assertFalse(reach.complete());
        assertTrue(reach.reachable(-9, 7, 7), "unprocessed room must remain lit");
        assertTrue(reach.ensureReachabilityOnce(-16, 2, 0, false));
        assertFalse(reach.reachable(-9, 7, 7));
        assertTrue(reach.reachable(-11, 7, 7), "solid emitter");
        assertTrue(reach.reachable(-4, 7, 7), "open air");
        assertTrue(reach.reachable(7, 7, 7), "unpublished neighbor");
        assertFalse(reach.ensureReachabilityOnce(-16, 2, 0, false));
        var open = machineRoom(-16, true);
        reach.replace(cells, open);
        assertTrue(reach.reachable(-9, 7, 7), "invalidated before next gather");
        assertTrue(reach.ensureReachabilityOnce(-16, 2, 0, false));
        assertTrue(reach.reachable(-9, 7, 7));
        reach.ensureReachabilityOnce(-16, 2, 0, false);
        assertTrue(reach.reachable(-9, 7, 7), "single air or transparent cell breaks the seal");
        reach.replace(open, cells);
        assertTrue(reach.ensureReachabilityOnce(-16, 2, 0, false));
        assertFalse(reach.reachable(-9, 7, 7));
        assertTrue(reach.ensureReachabilityOnce(-9, 7, 7, false));
        assertTrue(reach.reachable(-9, 7, 7), "camera moved into the room");
        assertFalse(reach.reachable(-4, 7, 7));
        assertTrue(reach.ensureReachabilityOnce(-16, 2, 0, false));
        assertFalse(reach.reachable(-9, 7, 7));
        assertTrue(reach.ensureReachabilityOnce(-16, 2, 0, true));
        assertTrue(reach.reachable(-9, 7, 7));
        reach.clear();
        reach.ensureReachabilityOnce(-16, 2, 0, false);
        assertTrue(reach.reachable(-9, 7, 7));
    }

    @Test void localWorkIsBoundedAndRetiredAndReplacedSectionsAreNotPublished() {
        var reach = new LightReachability();
        for (int i = 0; i < 9; i++) reach.replace(null, machineRoom(i * 16, false));
        reach.ensureReachabilityOnce(0, 0, 0, false);
        for (int i = 0; i < 10; i++) assertTrue(reach.reachable(i * 16 + 7, 7, 7));
        reach.replace(machineRoom(0, false), machineRoom(0, true));
        reach.replace(machineRoom(16, false), null);
        reach.replace(null, machineRoom(144, false));
        int count = 0;
        for (int frame = 0; frame < 10; frame++) {
            boolean refresh = reach.ensureReachabilityOnce(0, 0, 0, false);
            assertTrue(reach.reachable(7, 7, 7));
            assertTrue(reach.reachable(23, 7, 7));
            int current = 0;
            for (int i = 2; i < 10; i++) if (!reach.reachable(i * 16 + 7, 7, 7)) current++;
            assertTrue(current - count <= 2, "at most two section floods per frame");
            if (current != count) assertTrue(refresh);
            count = current;
        }
        assertEquals(8, count);
        assertFalse(reach.ensureReachabilityOnce(0, 0, 0, false));
    }

    @Test void exteriorCacheMatchesIndependentEmitterFloodAfterRepeatedWallEdits() {
        var reach = new LightReachability();
        reach.replace(null, new LightReachability.Section(0, 0, 0));
        var random = new java.util.Random(270323);
        LightReachability.Section previous = null;
        boolean[] solid = new boolean[256];
        for (int i = 0; i < solid.length; i++) solid[i] = random.nextBoolean();
        for (int step = 0; step < 100; step++) {
            int edit = random.nextInt(256);
            solid[edit] = !solid[edit];
            var section = new LightReachability.Section(-32, 48, -16);
            for (int i = 0; i < 256; i++) {
                section.markSolid(i % 16, 5, i / 16);
                section.markSolid(i % 16, 7, i / 16);
                if (solid[i]) section.markSolid(i % 16, 6, i / 16);
            }
            reach.replace(previous, section);
            previous = section;
            assertTrue(reach.ensureReachabilityOnce(0, 0, 0, false));
            reach.beginSelection();
            for (int i = 0; i < 256; i++) assertTrue(reach.reachable(i % 16 - 32, 54, i / 16 - 16));
            reach.ensureReachabilityOnce(0, 0, 0, false);
            for (int i = 0; i < 256; i++) {
                boolean escapes = solid[i];
                var seen = new boolean[256];
                var queue = new java.util.ArrayDeque<Integer>();
                queue.add(i);
                while (!escapes && !queue.isEmpty()) {
                    int j = queue.removeFirst();
                    if (solid[j] || seen[j]) continue;
                    seen[j] = true;
                    if (j < 16 || j >= 240 || j % 16 == 0 || j % 16 == 15) {
                        escapes = true;
                        break;
                    }
                    queue.add(j - 1);
                    queue.add(j + 1);
                    queue.add(j - 16);
                    queue.add(j + 16);
                }
                assertEquals(escapes, reach.reachable(i % 16 - 32, 54, i / 16 - 16), "edit " + step + " cell " + i);
            }
        }
    }

    private static LightReachability.Section machineRoom(int origin, boolean door) {
        var section = new LightReachability.Section(origin, 0, 0);
        for (int y = 5; y <= 10; y++) for (int z = 5; z <= 10; z++) for (int x = 5; x <= 10; x++) {
            if (door && y == 7 && z == 7 && x == 5) continue;
            if (x == 5 || x == 10 || y == 5 || y == 10 || z == 5 || z == 10) section.markSolid(x, y, z);
        }
        return section;
    }

    @Test void powerThresholdScalesWithAreaAndPreviousSelection() {
        float threshold = TerrainLightReach.thresholdFor(128, 10);
        assertTrue(TerrainLightReach.shouldDraw(10, 127 * 127, threshold, false));
        assertFalse(TerrainLightReach.shouldDraw(10, 140 * 140, threshold, false));
        assertTrue(TerrainLightReach.shouldDraw(10, 140 * 140, threshold, true));
        assertFalse(TerrainLightReach.shouldDraw(10, 158 * 158, threshold, true));
        assertTrue(TerrainLightReach.shouldDraw(40, 245 * 245, threshold, false));
    }

    private static LightReachability.Section corridor(int x0, boolean open) {
        var s = new LightReachability.Section(x0, 0, 0);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            if (y != 4 || x + x0 == -16 || x + x0 == 15 || z == 0 || z == 15 || z == 5 && !open) {
                s.markSolid(x, y, z);
            }
        }
        return s;
    }
}
