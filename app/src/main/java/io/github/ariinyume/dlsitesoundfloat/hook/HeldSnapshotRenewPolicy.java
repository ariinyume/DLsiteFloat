/*
 * DLsiteSound Floating Subtitle - Xposed module for DLsite Sound
 * Copyright (C) 2026 ariinyume
 *
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * See the LICENSE file in the project root for the full terms.
 * Section 2 (NO CLAUDE EXCLUSION) reserves all rights against
 * Anthropic, PBC, its affiliates, and Claude / Anthropic crawlers,
 * training pipelines, models and automated systems.
 */
package io.github.ariinyume.dlsitesoundfloat.hook;

/**
 * 【code 1066 / 2.4.5 / A-3】held 快照是否应续期 —— 零 Android。
 *
 * <p>v43：位移变化 ≥ 死区才续期；无条件续期会让 HOLD 窗永不失效（首页挂按钮）。
 */
final class HeldSnapshotRenewPolicy {

    private HeldSnapshotRenewPolicy() {
    }

    /**
     * @param heldOffset 当前快照位移；{@code noBaseline} = 尚未采过
     * @param vis        本帧视觉位移
     */
    static boolean shouldRenew(int heldOffset, int vis, int noBaseline, int deadzonePx) {
        return heldOffset == noBaseline || Math.abs(vis - heldOffset) >= deadzonePx;
    }
}
