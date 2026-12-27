package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class EntitySweepPlannerTest {
    @Test
    void selectsClosestEntitiesWithinBudgetAndTracksOverflow() {
        var planner = new EntitySweepPlanner<String>(5);
        assertTrue(planner.begin(2)); // remaining budget = 3
        planner.offer("far", 100.0, 200.0, false);
        planner.offer("tooFar", 250.0, 200.0, false);
        planner.offer("near", 4.0, 200.0, false);
        planner.offer("mid", 25.0, 200.0, false);
        planner.offer("closest", 1.0, 200.0, false);

        assertEquals(3, planner.size());
        assertEquals(1, planner.overflowCount());
        Set<String> chosen = new HashSet<>();
        for (int i = 0; i < planner.size(); i++) chosen.add(planner.get(i));
        assertEquals(Set.of("closest", "near", "mid"), chosen);
    }

    @Test
    void lightOwnersBypassDistanceCullAndBeatOrdinaryEntities() {
        var planner = new EntitySweepPlanner<String>(2);
        assertTrue(planner.begin(0));
        planner.offer("nearNormal", 1.0, 100.0, false);
        planner.offer("nearNormal2", 2.0, 100.0, false);
        planner.offer("farTorchMob", 900.0, 100.0, true);

        assertEquals(2, planner.size());
        Set<String> chosen = new HashSet<>();
        for (int i = 0; i < planner.size(); i++) chosen.add(planner.get(i));
        assertTrue(chosen.contains("farTorchMob"));
        assertTrue(chosen.contains("nearNormal"));
        assertFalse(chosen.contains("nearNormal2"));
    }

    @Test
    void rejectsWhenVisibleCapturesAlreadySaturateBudget() {
        var planner = new EntitySweepPlanner<String>(4);
        assertFalse(planner.begin(4));
        planner.offer("any", 1.0, 100.0, true);
        assertEquals(0, planner.size());
    }
}
