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

/**
 * 字幕行点击跳转的零状态判定。
 *
 * <p>只看输入，不碰 Android 视图 / 播放器 —— UI 两套入口和控制器必须共用这份口径，
 * 也方便用 JVM 单测钉住边界条件。
 */
public final class SubtitleSeekPolicy {

    /** 与 PlayerPositionHook / SubtitleRepository 的 media3 口径一致。 */
    private static final int PSTATE_READY = 3;

    private SubtitleSeekPolicy() {
    }

    /**
     * 这一下点击能否发起跳转。
     *
     * <p>只在 READY（含暂停）时允许：IDLE / BUFFERING / ENDED 下播放器可能尚未装载或已结束，
     * 不能把“高亮变了”误当成“已经跳转”。
     */
    public static boolean canSeek(boolean clickSeekEnabled, boolean suspended,
            boolean hasPlaybackPosition, int playbackState, int cueCount,
            int currentCueIndex, int targetCueIndex) {
        if (!clickSeekEnabled || suspended || !hasPlaybackPosition) {
            return false;
        }
        if (playbackState != PSTATE_READY) {
            return false;
        }
        if (cueCount <= 0 || currentCueIndex < 0 || currentCueIndex >= cueCount) {
            return false;
        }
        return targetCueIndex >= 0
                && targetCueIndex < cueCount
                && targetCueIndex != currentCueIndex;
    }

    /**
     * cue 起点（秒）→ 播放器 seek 用的毫秒。
     *
     * <p>向上取整，保证落点不早于句子起点；非法 / 非有限值返回 -1（调用方不发起跳转）。
     */
    public static long targetStartMs(SubtitleCue cue) {
        if (cue == null) {
            return -1L;
        }
        double sec = cue.startTime;
        if (!(sec >= 0.0d) || Double.isInfinite(sec)) {
            return -1L;
        }
        double ms = Math.ceil(sec * 1000.0d);
        if (ms > (double) Long.MAX_VALUE) {
            return -1L;
        }
        return (long) ms;
    }
}
