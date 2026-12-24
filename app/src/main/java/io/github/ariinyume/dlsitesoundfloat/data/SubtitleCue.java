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
package io.github.ariinyume.dlsitesoundfloat.data;

import java.util.List;

public class SubtitleCue {
    public double startTime;
    public double endTime;
    public List<String> subtitles;

    public SubtitleCue(double startTime, double endTime, List<String> subtitles) {
        this.startTime = startTime;
        this.endTime = endTime;
        this.subtitles = subtitles;
    }
}
