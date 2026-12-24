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
package io.github.ariinyume.dlsitesoundfloat.ui;

/**
 * 【code 1057 / 架构优化 B1】液态玻璃卡的**零状态门控**。
 *
 * <p>总开关以下子行显隐、悬浮窗颜色行置灰系数与是否可点。不改
 * {@code floatWindowColor} 键值（与 PRD §FR-07 同口径）。
 */
public final class SettingsLiquidGlassLogic {

    /** 液态玻璃开启时「悬浮窗颜色」行的置灰 alpha。 */
    public static final float PANEL_COLOR_LOCKED_ALPHA = 0.38f;
    public static final float PANEL_COLOR_OPEN_ALPHA = 1f;

    private SettingsLiquidGlassLogic() {
    }

    /** 总开关以下子行是否可见（= 液态玻璃开）。 */
    public static boolean childrenVisible(boolean liquidGlassOn) {
        return liquidGlassOn;
    }

    /** 悬浮窗颜色是否被锁（液态玻璃开 ⇒ 不可调）。 */
    public static boolean panelColorLocked(boolean liquidGlassOn) {
        return liquidGlassOn;
    }

    public static float panelColorAlpha(boolean liquidGlassOn) {
        return panelColorLocked(liquidGlassOn)
                ? PANEL_COLOR_LOCKED_ALPHA : PANEL_COLOR_OPEN_ALPHA;
    }

    /** 色板是否可交互（= 未锁定）。 */
    public static boolean panelColorInteractive(boolean liquidGlassOn) {
        return !panelColorLocked(liquidGlassOn);
    }
}
