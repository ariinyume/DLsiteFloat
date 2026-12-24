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
 * 【code 1066 / 2.4.5 / B-2】实验卡 Fragment。
 * title/card 显隐仍由 Host {@link SettingsHost#applyExperimentalVisibility()} 协调。
 */
public final class SettingsExperimentalFragment extends Fragment {

    public static final String TAG = "settings_experimental";

    private LinearLayout mGroup;

    public void bindContainer(LinearLayout group) {
        mGroup = group;
    }

    public void rebuild(SettingsHost host) {
        if (host == null || mGroup == null) {
            return;
        }
        mGroup.removeAllViews();
        host.buildExperimentalGroup(mGroup);
    }
}
