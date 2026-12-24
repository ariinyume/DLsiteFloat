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

import android.view.View;

import io.github.ariinyume.dlsitesoundfloat.data.SubtitleRepository;

/**
 * 【code 1054 / B3】已改名 {@link PlayerPageScanner}。
 *
 * <p>本类仅作**源码兼容壳**：历史文档 / 部分 {@code tools/archive/verify_*_src.py}
 * 仍按旧文件名探测；生产调用请一律改用 {@link PlayerPageScanner}。
 *
 * @deprecated 使用 {@link PlayerPageScanner}
 */
@Deprecated
public final class SubtitleViewHook {

    /** @deprecated 使用 {@link PlayerPageScanner#PAGE_UNKNOWN} */
    @Deprecated
    public static final int PAGE_UNKNOWN = PlayerPageScanner.PAGE_UNKNOWN;
    /** @deprecated 使用 {@link PlayerPageScanner#PAGE_PLAYER} */
    @Deprecated
    public static final int PAGE_PLAYER = PlayerPageScanner.PAGE_PLAYER;
    /** @deprecated 使用 {@link PlayerPageScanner#PAGE_OTHER} */
    @Deprecated
    public static final int PAGE_OTHER = PlayerPageScanner.PAGE_OTHER;

    private SubtitleViewHook() {
    }

    /** @deprecated 使用 {@link PlayerPageScanner#hook} */
    @Deprecated
    public static void hook(ClassLoader cl, SubtitleRepository repo) {
        PlayerPageScanner.hook(cl, repo);
    }

    /** @deprecated 使用 {@link PlayerPageScanner#scan} */
    @Deprecated
    public static PlayerPageScanner.ScanResult scan(View root, SubtitleRepository repo) {
        return PlayerPageScanner.scan(root, repo);
    }

    /** @deprecated 使用 {@link PlayerPageScanner#verdictName} */
    @Deprecated
    public static String verdictName(int verdict) {
        return PlayerPageScanner.verdictName(verdict);
    }

    /** @deprecated 使用 {@link PlayerPageScanner#isEffectivelyVisible} */
    @Deprecated
    public static boolean isEffectivelyVisible(View v) {
        return PlayerPageScanner.isEffectivelyVisible(v);
    }

    /** @deprecated 使用 {@link PlayerPageScanner#visibleAreaRatio} */
    @Deprecated
    public static float visibleAreaRatio(View v, int screenW, int screenH) {
        return PlayerPageScanner.visibleAreaRatio(v, screenW, screenH);
    }
}
