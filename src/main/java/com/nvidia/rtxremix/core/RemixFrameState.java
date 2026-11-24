/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.RemixAPI;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Tracks the one pending native frame across the host's separate draw and presentation hooks. */
public final class RemixFrameState {
    @FunctionalInterface
    public interface Presenter {
        void present(boolean interopAcquired, boolean showWindow);
    }

    private enum Phase { IDLE, SUBMITTED, ACQUIRED, FAILED }

    private final Runnable submit;
    private final Supplier<InteropInfo> interopInfo;
    private final Consumer<InteropInfo> acquireInterop;
    private final Presenter presenter;
    private Phase phase = Phase.IDLE;

    public RemixFrameState(RemixAPI api, Consumer<InteropInfo> acquireInterop, Presenter presenter) {
        this(() -> api.submit(null), api::dxvkGetInteropInfo, acquireInterop, presenter);
    }

    RemixFrameState(Runnable submit, Supplier<InteropInfo> interopInfo, Consumer<InteropInfo> acquireInterop,
            Presenter presenter) {
        this.submit = submit;
        this.interopInfo = interopInfo;
        this.acquireInterop = acquireInterop;
        this.presenter = presenter;
    }

    public InteropInfo submitAndAcquire() {
        if (phase != Phase.IDLE) throw new IllegalStateException("Remix cannot submit another native frame");
        phase = Phase.FAILED;
        submit.run();
        phase = Phase.SUBMITTED;
        InteropInfo info = interopInfo.get();
        acquireInterop.accept(info);
        phase = Phase.ACQUIRED;
        return info;
    }

    public boolean isAcquired() { return phase == Phase.ACQUIRED; }

    public boolean isPending() { return phase == Phase.SUBMITTED || phase == Phase.ACQUIRED; }

    /** Presents to the window only after the host has copied its complete framebuffer. */
    public void transferAndPresent(BooleanSupplier copyHostFramebuffer) {
        boolean copied;
        try {
            if (!isPending()) submitAndAcquire();
            copied = isAcquired() && copyHostFramebuffer.getAsBoolean();
        } catch (RuntimeException | LinkageError error) {
            try {
                finish(false);
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        }
        finish(copied);
    }

    public void finish(boolean showWindow) {
        if (!isPending()) return;
        boolean acquired = isAcquired();
        // A failed native call can have taken effect. Do not present or signal it twice.
        phase = Phase.FAILED;
        presenter.present(acquired, acquired && showWindow);
        phase = Phase.IDLE;
    }
}
