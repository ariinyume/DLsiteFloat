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

import android.widget.LinearLayout;

/**
 * 【code 1066 / 2.4.5 / B-0】设置页宿主契约 —— Fragment 只经此面访问行工厂与壳协调。
 *
 * <p>壳（AppBar / 预览 / 保存栏 / 状态卡 / 广播）仍在 {@link SettingsActivity}；
 * 四卡 Fragment 挂到已有 {@code group_*}，不改 XML 外壳。
 */
public interface SettingsHost {

    SettingsRowRegistry rowRegistry();

    /** 【优化 P1-5】外观卡三面行 Ops（Fragment + {@link SettingsAppearanceRows}）。 */
    SettingsAppearanceRows.Ops appearanceRowOps();

    void buildMainGroup(LinearLayout parent);

    void buildInactiveGroup(LinearLayout parent);

    void buildTypoGroup(LinearLayout parent);

    void buildAppearanceTabs();

    void selectAppearancePage(int page);

    /**
     * 【优化 P1-5】液态玻璃卡行工厂 Ops —— Fragment 经 {@link SettingsLiquidGlassRows}
     * 编排建行，不再经 Host 的整卡 {@code build*} 入口。
     */
    SettingsLiquidGlassRows.Ops liquidGlassRowOps();

    void buildMiscGroup(LinearLayout parent);

    void buildExperimentalGroup(LinearLayout parent);

    void applyStatusbarSwitchEnabled(boolean systemUiAuthorized);

    void applyExperimentalVisibility();
}
