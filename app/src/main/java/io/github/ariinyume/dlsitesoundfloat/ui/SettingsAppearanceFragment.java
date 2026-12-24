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

import androidx.fragment.app.Fragment;

/**
 * 【code 1066 / 2.4.5 / B-1】外观卡 Fragment —— 持有页签下标；三面行经 {@link SettingsHost}。
 */
public final class SettingsAppearanceFragment extends Fragment {

    public static final String TAG = "settings_appearance";

    private LinearLayout mMain;
    private LinearLayout mInactive;
    private LinearLayout mTypo;
    private int mPage;

    public void bindContainers(LinearLayout main, LinearLayout inactive, LinearLayout typo) {
        mMain = main;
        mInactive = inactive;
        mTypo = typo;
    }

    public int page() {
        return mPage;
    }

    public void setPage(int page) {
        mPage = SettingsAppearanceLogic.clampPage(page);
    }

    public void rebuild(SettingsHost host) {
        if (host == null || mMain == null || mInactive == null || mTypo == null) {
            return;
        }
        // 【优化 P1-5】三面编排收口到 SettingsAppearanceRows；行工厂仍经 Host Ops。
        SettingsAppearanceRows.rebuild(mMain, mInactive, mTypo, mPage, host.appearanceRowOps());
    }
}
