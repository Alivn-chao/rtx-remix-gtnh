package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.TerrainSection.Build;
import com.nvidia.rtxremix.core.TerrainSection.TranslucentDraw;
import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;

/** Standalone JVM diagnostic. Includes list storage only, without Angelica iterators or GPU work. */
public final class TranslucentDrawAllocationProbe {
    private static final ThreadMXBean MEMORY = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final int ITERATIONS = 2_000;
    private final TranslucentDrawList planned = new TranslucentDrawList(error -> { throw new AssertionError(error); });
    private final Build[] entries;
    private final TranslucentDraw draw;

    private TranslucentDrawAllocationProbe(int size) {
        entries = new Build[size];
        for (int i = 0; i < size; i++) entries[i] = new Build(i * 16, 0, 0, new Object(), i);
        draw = visitor -> {
            for (var entry : entries) if (!visitor.test(entry)) return false;
            return true;
        };
    }

    private ArrayList<Build> collect() {
        var result = new ArrayList<Build>();
        for (var entry : entries) result.add(entry);
        return result;
    }

    private void baseline() {
        if (!collect().equals(collect())) throw new AssertionError();
    }

    private void reuse() {
        if (planned.capture(draw).size() != entries.length
                || planned.compare(draw) != TranslucentDrawList.Match.SAME) throw new AssertionError();
        planned.clear();
    }

    private static long allocated(Runnable pair) {
        long start = MEMORY.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < ITERATIONS; i++) pair.run();
        return (MEMORY.getCurrentThreadAllocatedBytes() - start) / ITERATIONS;
    }

    public static void main(String[] args) {
        if (MEMORY == null || !MEMORY.isThreadAllocatedMemorySupported()) {
            throw new UnsupportedOperationException("Requires JVM thread allocation counters");
        }
        if (!MEMORY.isThreadAllocatedMemoryEnabled()) MEMORY.setThreadAllocatedMemoryEnabled(true);
        for (int size : new int[]{128, 1024, 4096}) {
            var probe = new TranslucentDrawAllocationProbe(size);
            for (int i = 0; i < 1000; i++) {
                probe.baseline();
                probe.reuse();
            }
            System.out.printf("%d sections, bytes per pair: baseline %d, reused %d%n",
                    size, allocated(probe::baseline), allocated(probe::reuse));
        }
    }
}
