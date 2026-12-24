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
 * 【优化 P1-5】外观卡三面行编排 —— 由 {@link SettingsAppearanceFragment} 拥有调用顺序；
 * 具体行仍经 {@link Ops} 回 Host（颜色/滑条/开关工厂尚未整块搬出 Activity）。
 */
public final class SettingsAppearanceRows {

    private SettingsAppearanceRows() {
    }

    public interface Ops {
        void buildMain(LinearLayout parent);

        void buildInactive(LinearLayout parent);

        void buildTypo(LinearLayout parent);

        void buildTabs();

        void selectPage(int page);

        void rememberPage(int page);
    }

    public static void rebuild(LinearLayout main, LinearLayout inactive, LinearLayout typo,
            int page, Ops ops) {
        if (ops == null || main == null || inactive == null || typo == null) {
            return;
        }
        main.removeAllViews();
        ops.buildMain(main);
        inactive.removeAllViews();
        ops.buildInactive(inactive);
        typo.removeAllViews();
        ops.buildTypo(typo);
        ops.buildTabs();
        ops.selectPage(page);
        ops.rememberPage(page);
    }
}
