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

    @Test void returningFromSolidOrUnloadedCameraCellsRebuildsAnUnchangedRoom() {
        for (int invalid : new int[]{15, 16}) {
            var reach = new LightReachability();
            reach.replace(null, corridor(-16, false));
            reach.replace(null, corridor(0, false));
            assertTrue(reach.ensureReachabilityOnce(1, 4, 3, false));
            assertFalse(reach.reachable(-5, 4, 8));
            assertTrue(reach.ensureReachabilityOnce(invalid, 4, 3, false));
            assertEquals(invalid == 15 ? "blocked-seed" : "no-seed", reach.status());
            assertFalse(reach.canFilter());
            assertTrue(reach.reachable(-5, 4, 8));
            assertFalse(reach.ensureReachabilityOnce(invalid, 4, 3, false));

            // No terrain publication or light edit occurs while crossing back.
            assertTrue(reach.ensureReachabilityOnce(-1, 4, 3, false));
            assertTrue(reach.complete());
            assertFalse(reach.reachable(-5, 4, 8));
            assertTrue(reach.reachable(1, 4, 3));
            assertFalse(reach.ensureReachabilityOnce(1, 4, 3, false));
        }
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
        compareExteriorToFlood(16);
    }

    @Test void pairCacheMatchesIndependentEmitterFloodAfterRepeatedWallEdits() {
        compareExteriorToFlood(32);
    }

    private static void compareExteriorToFlood(int width) {
        var reach = new LightReachability();
        reach.replace(null, new LightReachability.Section(0, 0, 0));
        var random = new java.util.Random(270323);
        var previous = new LightReachability.Section[width / 16];
        boolean[] solid = new boolean[width * 16];
        for (int i = 0; i < solid.length; i++) solid[i] = random.nextBoolean();
        for (int step = 0; step < 100; step++) {
            int edit = random.nextInt(solid.length);
            solid[edit] = !solid[edit];
            int changed = edit % width / 16;
            for (int side = 0; side < previous.length; side++) {
                if (step > 0 && changed != side) continue;
                var section = new LightReachability.Section(-32 + side * 16, 48, -16);
                for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    section.markSolid(x, 5, z);
                    section.markSolid(x, 7, z);
                    if (solid[z * width + side * 16 + x]) section.markSolid(x, 6, z);
                }
                reach.replace(previous[side], section);
                previous[side] = section;
            }
            assertTrue(reach.ensureReachabilityOnce(0, 0, 0, false));
            reach.beginSelection();
            for (int i = 0; i < solid.length; i++) {
                boolean open = reach.reachable(i % width - 32, 54, i / width - 16);
                if (step == 0 || i % width / 16 == changed) assertTrue(open);
            }
            reach.ensureReachabilityOnce(0, 0, 0, false);
            if (width == 32) {
                // Drain both scheduling orders, including the reciprocal entry.
                for (int frame = 0; frame < 2; frame++) reach.ensureReachabilityOnce(0, 0, 0, false);
            }
            for (int i = 0; i < solid.length; i++) {
                boolean escapes = solid[i];
                var seen = new boolean[solid.length];
                var queue = new java.util.ArrayDeque<Integer>();
                queue.add(i);
                while (!escapes && !queue.isEmpty()) {
                    int j = queue.removeFirst();
                    if (solid[j] || seen[j]) continue;
                    seen[j] = true;
                    if (j < width || j >= solid.length - width || j % width == 0 || j % width == width - 1) {
                        escapes = true;
                        break;
                    }
                    queue.add(j - 1);
                    queue.add(j + 1);
                    queue.add(j - width);
                    queue.add(j + width);
                }
                assertEquals(escapes, reach.reachable(i % width - 32, 54, i / width - 16),
                        "edit " + step + " cell " + i);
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

    // Corridor crosses the shared plane at 0. The door is on the far wall,
    // not in the same section as the only emitting cell.
    private static LightReachability.Section half(int axis, boolean positive, boolean door) {
        int origin = positive ? 0 : -16;
        var section = new LightReachability.Section(axis == 0 ? origin : 0,
                axis == 1 ? origin + 64 : 64, axis == 2 ? origin : 0);
        for (int a = positive ? 0 : -5; a <= (positive ? 4 : -1); a++) {
            for (int b = 3; b <= 9; b++) for (int c = 3; c <= 9; c++) {
                if (a != -5 && a != 4 && b != 3 && b != 9 && c != 3 && c != 9) continue;
                if (door && a == 4 && b == 6 && c == 6) continue;
                section.markSolid(axis == 0 ? a : b, axis == 1 ? a : c, axis == 2 ? a : axis == 0 ? b : c);
            }
        }
        return section;
    }

    @Test void outdoorCameraCanRejectASealedRoomAcrossAnySectionFaceAndReopenItsFarWall() {
        for (int axis = 0; axis < 3; axis++) {
            var reach = new LightReachability();
            var left = half(axis, false, false);
            var right = half(axis, true, false);
            reach.replace(null, left);
            reach.replace(null, right);
            int x = axis == 0 ? -2 : 6, y = axis == 1 ? 62 : 70, z = axis == 2 ? -2 : 6;
            reach.ensureReachabilityOnce(0, 64, 0, false);
            assertTrue(reach.reachable(x, y, z));
            boolean refreshed = false;
            for (int i = 0; i < 3; i++) refreshed |= reach.ensureReachabilityOnce(0, 64, 0, false);
            assertTrue(refreshed, "new sealed proof must trigger selection on axis " + axis);
            assertFalse(reach.reachable(x, y, z));
            assertTrue(reach.reachable(0, 64, 0));
            assertFalse(reach.ensureReachabilityOnce(0, 64, 0, false));
            var open = half(axis, true, true);
            reach.replace(right, open);
            assertTrue(reach.reachable(x, y, z));
            assertTrue(reach.ensureReachabilityOnce(0, 64, 0, false));
            for (int i = 0; i < 4; i++) {
                assertTrue(reach.reachable(x, y, z), "opening in a different section");
                reach.ensureReachabilityOnce(0, 64, 0, false);
            }
            reach.replace(open, right);
            for (int i = 0; i < 4; i++) {
                reach.ensureReachabilityOnce(0, 64, 0, false);
                reach.reachable(x, y, z);
            }
            assertFalse(reach.reachable(x, y, z));
            reach.replace(right, null);
            assertTrue(reach.ensureReachabilityOnce(axis == 0 ? -1 : 0, axis == 1 ? 63 : 64,
                    axis == 2 ? -1 : 0, false));
            assertTrue(reach.reachable(x, y, z), "removed section cannot close a wall");
        }
    }

    @Test void exactSharedAirCellsHandleOffsetHolesAndIgnoreUnrelatedNeighborChanges() {
        var reach = new LightReachability();
        var left = half(0, false, false);
        var offset = half(0, true, true);
        var aligned = half(0, true, true);
        for (int y = 4; y <= 8; y++) for (int z = 4; z <= 8; z++) {
            if (y != 6 || z != 6) {
                left.markSolid(15, y, z);
                aligned.markSolid(0, y, z);
            }
            if (y != 6 || z != 7) offset.markSolid(0, y, z);
        }
        reach.replace(null, left);
        reach.replace(null, offset);
        var unrelated = new LightReachability.Section(-16, 64, -16);
        unrelated.markSolid(3, 3, 3);
        reach.replace(null, unrelated);
        reach.ensureReachabilityOnce(-10, 64, 0, false);
        assertTrue(reach.reachable(-2, 70, 6));
        assertTrue(reach.reachable(2, 70, 6));
        for (int i = 0; i < 6; i++) reach.ensureReachabilityOnce(-10, 64, 0, false);
        assertFalse(reach.reachable(-2, 70, 6));
        assertTrue(reach.reachable(2, 70, 6), "door on opposite side is open");
        reach.replace(unrelated, null);
        assertFalse(reach.ensureReachabilityOnce(-10, 64, 0, false));
        assertFalse(reach.reachable(-2, 70, 6));
        reach.replace(offset, aligned);
        assertTrue(reach.ensureReachabilityOnce(-10, 64, 0, false));
        for (int i = 0; i < 4; i++) {
            assertTrue(reach.reachable(-2, 70, 6));
            reach.ensureReachabilityOnce(-10, 64, 0, false);
        }
    }

    @Test void onlyTheQueriedComponentsSoleExitCanNeedAPairFlood() {
        var reach = new LightReachability();
        reach.replace(null, new LightReachability.Section(-64, 64, 0)); // open camera
        reach.replace(null, half(0, false, false));
        reach.replace(null, half(0, true, false));
        for (int[] offset : new int[][]{{-16, 0, 0}, {0, -16, 0}, {0, 16, 0}, {0, 0, -16}, {0, 0, 16}}) {
            var neighbor = new LightReachability.Section(-16 + offset[0], 64 + offset[1], offset[2]);
            neighbor.markSolid(8, 8, 8);
            reach.replace(null, neighbor);
        }
        reach.ensureReachabilityOnce(-64, 64, 0, false);
        // The outdoor light can exit on multiple faces. No pair could enclose it.
        for (int frame = 0; frame < 10; frame++) {
            assertTrue(reach.reachable(-10, 66, 2));
            assertFalse(reach.ensureReachabilityOnce(-64, 64, 0, false));
        }
        assertTrue(reach.status().contains("pairFloods=0 pairPending=0"), reach.status());

        // Change the queried lights without rebuilding the section. Only +X can seal this one.
        reach.beginSelection();
        assertTrue(reach.reachable(-2, 70, 6));
        assertTrue(reach.ensureReachabilityOnce(-64, 64, 0, false));
        assertFalse(reach.reachable(-2, 70, 6));
        assertTrue(reach.reachable(-10, 66, 2));
        assertTrue(reach.status().contains("pairFloods=1 pairPending=0"), reach.status());
    }

    @Test void pairProofIsBoundedAndNeverComposedAcrossAThirdSection() {
        var reach = new LightReachability();
        // A tunnel carries light to an unknown neighbor through two section boundaries.
        for (int k = -1; k <= 1; k++) {
            var s = new LightReachability.Section(k * 16, 64, 0);
            for (int x = 0; x < 16; x++) for (int y = 3; y <= 9; y++) for (int z = 3; z <= 9; z++) {
                if (k == -1 && x == 0 || y == 3 || y == 9 || z == 3 || z == 9) s.markSolid(x, y, z);
            }
            reach.replace(null, s);
        }
        reach.ensureReachabilityOnce(0, 64, 0, false);
        for (int k = -1; k <= 1; k++) assertTrue(reach.reachable(k * 16 + 8, 70, 6));
        for (int frame = 0; frame < 9; frame++) {
            assertFalse(reach.ensureReachabilityOnce(0, 64, 0, false));
            for (int k = -1; k <= 1; k++) assertTrue(reach.reachable(k * 16 + 8, 70, 6));
        }
        // Only the capped left segment can possibly be sealed by a single neighbor.
        assertTrue(reach.status().contains("pairFloods=1 pairPending=0"), reach.status());
        reach.clear();
        assertTrue(reach.reachable(8, 70, 6));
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
