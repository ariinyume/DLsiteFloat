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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import io.github.ariinyume.dlsitesoundfloat.data.SubtitleCue;
import io.github.ariinyume.dlsitesoundfloat.data.SubtitleSeekPolicy;

import org.junit.Test;

import java.util.Collections;

/** 点击字幕跳转的纯判定：只在可定位、非当前、READY 的 cue 上成立。 */
public class SubtitleSeekPolicyTest {

    @Test public void allowsOnlyNonCurrentReadyCue() {
        assertTrue(SubtitleSeekPolicy.canSeek(true, false, true, 3, 5, 2, 3));
        assertTrue(SubtitleSeekPolicy.canSeek(true, false, true, 3, 5, 2, 0));
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, true, 3, 5, 2, 2));
    }

    @Test public void rejectsUnavailableStates() {
        assertFalse(SubtitleSeekPolicy.canSeek(false, false, true, 3, 5, 2, 3));
        assertFalse(SubtitleSeekPolicy.canSeek(true, true, true, 3, 5, 2, 3));
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, false, 3, 5, 2, 3));
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, true, 1, 5, 2, 3));
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, true, 2, 5, 2, 3));
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, true, 4, 5, 2, 3));
    }

    @Test public void rejectsBadIndices() {
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, true, 3, 0, 0, 0));
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, true, 3, 3, -1, 1));
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, true, 3, 3, 3, 1));
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, true, 3, 3, 1, -1));
        assertFalse(SubtitleSeekPolicy.canSeek(true, false, true, 3, 3, 1, 3));
    }

    @Test public void cueStartRoundsUpToAvoidLandingBeforeLine() {
        SubtitleCue c = new SubtitleCue(12.0001d, 14.0d, Collections.singletonList("x"));
        assertEquals(12001L, SubtitleSeekPolicy.targetStartMs(c));
        c.startTime = 12.0d;
        assertEquals(12000L, SubtitleSeekPolicy.targetStartMs(c));
    }

    @Test public void rejectsInvalidTimestamp() {
        SubtitleCue c = new SubtitleCue(-1.0d, 0.0d, Collections.singletonList("x"));
        assertEquals(-1L, SubtitleSeekPolicy.targetStartMs(c));
        c.startTime = Double.NaN;
        assertEquals(-1L, SubtitleSeekPolicy.targetStartMs(c));
        c.startTime = Double.POSITIVE_INFINITY;
        assertEquals(-1L, SubtitleSeekPolicy.targetStartMs(c));
        assertEquals(-1L, SubtitleSeekPolicy.targetStartMs(null));
    }
}
