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
package io.github.ariinyume.dlsitesoundfloat.config;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 【code 1089】全屏字幕页专用 UI —— 只影响全屏壳，不改悬浮窗。
 *
 * <p>与 {@link SubtitleConfig} 拆开存：宿主进程私有 prefs，设置页保存不会覆盖。
 * 首次进入默认：主字幕 ×1.5、非活动行 ×1.2；对齐从既有
 * {@link SubtitleConfig#fullscreenTextAlign} 种子一次（缺省左对齐）。
 */
public final class FullscreenScalePrefs {

    private static final String PREFS = "dlsitefloat_fullscreen_ui";
    private static final String K_ACTIVE = "fullscreen_active_scale";
    private static final String K_INACTIVE_PCT = "fullscreen_inactive_scale_pct";
    private static final String K_ALIGN = "fullscreen_text_align";

    /** 首次进入全屏：主字幕放大倍数。 */
    public static final float ACTIVE_DEF = 1.5f;
    /** 首次进入全屏：非活动行缩放比例（%）。 */
    public static final int INACTIVE_PCT_DEF = 120;

    private FullscreenScalePrefs() {
    }

    private static SharedPreferences sp(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (app == null) {
            app = ctx;
        }
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static float activeScale(Context ctx) {
        if (ctx == null) {
            return ACTIVE_DEF;
        }
        try {
            float v = sp(ctx).getFloat(K_ACTIVE, ACTIVE_DEF);
            return SubtitleConfig.clampFloat(v,
                    SubtitleConfig.ACTIVE_SCALE_MIN, SubtitleConfig.ACTIVE_SCALE_MAX);
        } catch (Throwable t) {
            return ACTIVE_DEF;
        }
    }

    public static int inactiveScalePct(Context ctx) {
        if (ctx == null) {
            return INACTIVE_PCT_DEF;
        }
        try {
            int v = sp(ctx).getInt(K_INACTIVE_PCT, INACTIVE_PCT_DEF);
            return SubtitleConfig.clampInt(v,
                    SubtitleConfig.INACTIVE_SCALE_PCT_MIN, SubtitleConfig.INACTIVE_SCALE_PCT_MAX);
        } catch (Throwable t) {
            return INACTIVE_PCT_DEF;
        }
    }

    public static void setActiveScale(Context ctx, float scale) {
        if (ctx == null) {
            return;
        }
        float v = SubtitleConfig.clampFloat(scale,
                SubtitleConfig.ACTIVE_SCALE_MIN, SubtitleConfig.ACTIVE_SCALE_MAX);
        // 与设置页同口径：一位小数
        v = Math.round(v * 10f) / 10f;
        try {
            sp(ctx).edit().putFloat(K_ACTIVE, v).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void setInactiveScalePct(Context ctx, int pct) {
        if (ctx == null) {
            return;
        }
        int v = SubtitleConfig.clampInt(pct,
                SubtitleConfig.INACTIVE_SCALE_PCT_MIN, SubtitleConfig.INACTIVE_SCALE_PCT_MAX);
        try {
            sp(ctx).edit().putInt(K_INACTIVE_PCT, v).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 【code 1094】全屏对齐；未落盘时从 RemoteConfig / 默认左对齐种子一次。 */
    public static String textAlign(Context ctx) {
        if (ctx == null) {
            return SubtitleConfig.ALIGN_LEFT;
        }
        try {
            SharedPreferences p = sp(ctx);
            if (!p.contains(K_ALIGN)) {
                String seed = SubtitleConfig.ALIGN_LEFT;
                try {
                    seed = RemoteConfig.get().fullscreenTextAlign;
                } catch (Throwable ignored) {
                }
                seed = normalizeAlign(seed);
                p.edit().putString(K_ALIGN, seed).apply();
                return seed;
            }
            return normalizeAlign(p.getString(K_ALIGN, SubtitleConfig.ALIGN_LEFT));
        } catch (Throwable t) {
            return SubtitleConfig.ALIGN_LEFT;
        }
    }

    public static void setTextAlign(Context ctx, String align) {
        if (ctx == null) {
            return;
        }
        try {
            sp(ctx).edit().putString(K_ALIGN, normalizeAlign(align)).apply();
        } catch (Throwable ignored) {
        }
    }

    private static String normalizeAlign(String v) {
        if (SubtitleConfig.ALIGN_CENTER.equals(v) || SubtitleConfig.ALIGN_RIGHT.equals(v)) {
            return v;
        }
        return SubtitleConfig.ALIGN_LEFT;
    }
}
