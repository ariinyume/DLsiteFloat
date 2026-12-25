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
package io.github.ariinyume.dlsitesoundfloat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import io.github.ariinyume.dlsitesoundfloat.config.SubtitleConfig;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsDraftPolicy;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsExperimentalLogic;

import org.junit.Test;

/** 点击跳转开关：默认关、受实验总闸约束、进入草稿脏检查。 */
public class SubtitleClickSeekConfigTest {

    @Test public void defaultsOffAndCopies() {
        SubtitleConfig a = new SubtitleConfig();
        assertFalse(a.subtitleClickSeekEnabled);
        a.experimentalEnabled = true;
        a.subtitleClickSeekEnabled = true;
        SubtitleConfig b = a.copy();
        assertTrue(b.subtitleClickSeekEnabled);
        assertTrue(a.sameParametersAs(b));
    }

    @Test public void masterOffClampsClickSeekOff() {
        SubtitleConfig c = new SubtitleConfig();
        c.subtitleClickSeekEnabled = true;
        c.clamp();
        assertFalse(c.subtitleClickSeekEnabled);
        c.experimentalEnabled = true;
        c.subtitleClickSeekEnabled = true;
        c.clamp();
        assertTrue(c.subtitleClickSeekEnabled);
    }

    @Test public void toggleParticipatesInDirtyCheckAndMasterReset() {
        SubtitleConfig saved = new SubtitleConfig();
        SubtitleConfig draft = saved.copy();
        draft.experimentalEnabled = true;
        saved.experimentalEnabled = true;
        draft.subtitleClickSeekEnabled = true;
        assertTrue(SettingsDraftPolicy.isDirty(draft, saved));
        assertTrue(SettingsExperimentalLogic.clickSeekEnabledAfterMasterToggle(true, true));
        assertFalse(SettingsExperimentalLogic.clickSeekEnabledAfterMasterToggle(false, true));
    }
}
