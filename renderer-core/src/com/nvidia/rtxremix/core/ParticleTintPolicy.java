/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * Vertex tint policy for path-traced particles, aligned with upstream
 * NVIDIA {@code ParticleTintPolicy} ({@code aca09afafe}).
 *
 * <p>Vanilla's lightmap clamps at "fully lit", so smoke near torches can use a
 * 0..0.3 grey and still read dark. In RTX Remix the quad receives real nearby
 * point-light radiance, blowing 0.3 grey out to near white. Darkening soot to
 * display-space {@link #SOOT_GREY} (decoded with 2.2 gamma to ~0.001 albedo)
 * preserves dark smoke puffs beside torches and furnaces.</p>
 */
public final class ParticleTintPolicy {
    /** Display-space vertex grey of torch/fire smoke, matching upstream. */
    public static final float SOOT_GREY = 0.04f;

    private ParticleTintPolicy() {}
}
