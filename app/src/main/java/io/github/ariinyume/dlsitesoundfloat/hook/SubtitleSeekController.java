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

import android.os.SystemClock;

import java.util.List;

import io.github.ariinyume.dlsitesoundfloat.config.RemoteConfig;
import io.github.ariinyume.dlsitesoundfloat.config.SubtitleConfig;
import io.github.ariinyume.dlsitesoundfloat.data.SubtitleCue;
import io.github.ariinyume.dlsitesoundfloat.data.SubtitleRepository;
import io.github.ariinyume.dlsitesoundfloat.data.SubtitleSeekPolicy;
import io.github.ariinyume.dlsitesoundfloat.util.LogGate;
import io.github.ariinyume.dlsitesoundfloat.util.XposedCompat;

/**
 * 全屏与悬浮窗共用的“点字幕行 → seek”入口。
 *
 * <p>原始点击位置由各界面自己换算成当前 cue 列表的一维下标；本类在真正写入前
 * 重新取一次列表 / 当前行 / 播放状态，过期的回调用旧下标不会污染新轨。
 */
public final class SubtitleSeekController {

    private static final String TAG = "[DLsiteSoundFloat:Seek]";
    /** 成功后用目标句压住显示多久；真实状态样本到位后由仓库提前释放。 */
    private static final long TARGET_ANCHOR_MS = 2500L;

    private SubtitleSeekController() {
    }

    /** 主线程调用；返回是否已向播放器发出 seek。 */
    public static boolean requestCue(int targetCueIndex) {
        SubtitleConfig cfg;
        try {
            cfg = RemoteConfig.get();
        } catch (Throwable t) {
            return false;
        }
        if (cfg == null || !cfg.experimentalEnabled || !cfg.subtitleClickSeekEnabled) {
            return false;
        }
        SubtitleRepository repo = SubtitleRepository.getInstance();
        List<SubtitleCue> cues = repo.getCues();
        int current = repo.findCurrentCueIndex();
        if (!SubtitleSeekPolicy.canSeek(true, repo.isSuspended(),
                repo.hasPlaybackPosition(), repo.getPlaybackState(),
                cues.size(), current, targetCueIndex)) {
            return false;
        }
        SubtitleCue cue = cues.get(targetCueIndex);
        long targetMs = SubtitleSeekPolicy.targetStartMs(cue);
        if (targetMs < 0L) {
            return false;
        }
        if (!PlayerSeekBridge.seekToMs(targetMs)) {
            return false;
        }
        // 先让下一帧显示目标句，再主动补采状态；看到真实样本进入目标区间就提前释放。
        repo.beginSeekAnchor(targetCueIndex, cue, SystemClock.uptimeMillis() + TARGET_ANCHOR_MS);
        PlayerPositionHook.requestFreshSamples();
        LogGate.debug(TAG, " seek accepted fromCue=" + current + " toCue=" + targetCueIndex
                + " targetMs=" + targetMs);
        return true;
    }
}
