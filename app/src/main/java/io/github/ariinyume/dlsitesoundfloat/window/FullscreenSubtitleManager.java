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
package io.github.ariinyume.dlsitesoundfloat.window;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import io.github.ariinyume.dlsitesoundfloat.config.RemoteConfig;
import io.github.ariinyume.dlsitesoundfloat.data.SubtitleRepository;
import io.github.ariinyume.dlsitesoundfloat.hook.ActivityButtonHook;
import io.github.ariinyume.dlsitesoundfloat.util.XposedCompat;
import io.github.ariinyume.dlsitesoundfloat.view.FullscreenSubtitleView;

/**
 * 全屏字幕：挂进宿主 Activity decor（非系统 overlay），
 * 以便系统返回/上划桌面/最近任务与宿主同窗缩放。
 *
 * <p>【code 1089】切后台不再清 {@code fullscreenOpen}；无字幕改 5 秒后再关。
 */
public class FullscreenSubtitleManager {

    private static final String TAG = "[DLsiteSoundFloat:Fullscreen]";
    private static final long MIN_RETRY_INTERVAL_MS = 400L;
    /** 检测到无字幕后，延迟多久再自动关闭全屏（用户需求：5 秒）。 */
    private static final long NO_SUBTITLE_CLOSE_DELAY_MS = 5000L;

    private static FullscreenSubtitleManager sInstance;

    private Context appContext;
    private FullscreenSubtitleView view;
    private ViewGroup hostDecor;
    private boolean showing = false;
    private long lastFailMs = 0L;
    /** 无字幕关闭定时器是否已排队（避免 sync 反复重置 5 秒）。 */
    private boolean noSubClosePending = false;
    private final Object lock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable noSubClose = () -> {
        noSubClosePending = false;
        SubtitleRepository repo = SubtitleRepository.getInstance();
        if (!repo.isFullscreenOpen()) {
            return;
        }
        if (!repo.shouldShowNoSubtitles()) {
            return;
        }
        XposedCompat.log(TAG + " auto-close after " + NO_SUBTITLE_CLOSE_DELAY_MS
                + "ms no-subtitles");
        repo.setFullscreenOpen(false);
    };

    public static synchronized FullscreenSubtitleManager getInstance() {
        if (sInstance == null) {
            sInstance = new FullscreenSubtitleManager();
        }
        return sInstance;
    }

    public void sync(Context ctx) {
        if (ctx != null) {
            this.appContext = ctx.getApplicationContext() != null
                    ? ctx.getApplicationContext() : ctx;
        }
        SubtitleRepository repo = SubtitleRepository.getInstance();
        boolean featureOn = false;
        try {
            featureOn = RemoteConfig.get().experimentalEnabled
                    && RemoteConfig.get().fullscreenSubtitleEnabled;
        } catch (Throwable ignored) {
        }
        boolean wantOpen = featureOn && repo.isFullscreenOpen();
        if (!featureOn && repo.isFullscreenOpen()) {
            cancelNoSubClose();
            repo.setFullscreenOpen(false);
            wantOpen = false;
        }

        // 【code 1089】无字幕：不立刻关，排队 5 秒；字幕回来则取消。
        if (wantOpen && repo.shouldShowNoSubtitles()) {
            scheduleNoSubClose();
        } else {
            cancelNoSubClose();
        }

        Activity a = ActivityButtonHook.currentPlayerActivity();
        // 【code 1089】onPause 会把 sActivity 置 null，但 decor 上的全屏层还在。
        // 旧口径把「activity == null」当成销毁 ⇒ 清 fullscreenOpen ⇒ 回前台全屏没了。
        // 现：只有真正 finishing/destroyed 才清标志；null 时保持现状（已在显示就别拆）。
        if (wantOpen && a != null && (a.isFinishing() || a.isDestroyed())) {
            cancelNoSubClose();
            repo.setFullscreenOpen(false);
            wantOpen = false;
        }

        final boolean open = wantOpen;
        synchronized (lock) {
            if (open) {
                boolean needShow = !showing;
                // Activity 重建后旧 decor 上的壳会丢；父节点对不上就重挂。
                if (showing && a != null) {
                    try {
                        ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
                        if (view == null || view.getParent() != decor) {
                            hide();
                            needShow = true;
                        }
                    } catch (Throwable t) {
                        hide();
                        needShow = true;
                    }
                }
                if (needShow) {
                    if (a == null) {
                        // 还在后台，等 onResume 后再挂；标志保留。
                        return;
                    }
                    show();
                }
            } else if (showing) {
                cancelNoSubClose();
                hide();
            }
            if (showing && view != null) {
                ActivityButtonHook.hideCapsulesForFullscreen();
                // 【code 1090】回前台后宿主顶栏可能晚到：多拍置顶，避免点到信息页
                view.scheduleKeepFront();
                // 无字幕等待期内仍刷新（可能已回到有字幕）；关闭由 delay 负责
                view.updateFromRepository();
            }
        }
    }

    private void scheduleNoSubClose() {
        if (noSubClosePending) {
            return;
        }
        noSubClosePending = true;
        main.postDelayed(noSubClose, NO_SUBTITLE_CLOSE_DELAY_MS);
    }

    private void cancelNoSubClose() {
        noSubClosePending = false;
        main.removeCallbacks(noSubClose);
    }

    private void show() {
        Activity a = ActivityButtonHook.currentPlayerActivity();
        if (a == null || a.isFinishing() || a.isDestroyed()) {
            XposedCompat.log(TAG + " show deferred: no activity (keep open flag)");
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastFailMs < MIN_RETRY_INTERVAL_MS) {
            return;
        }
        try {
            ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
            // 先采封面再盖层，避免采到自己的氛围 View
            ActivityButtonHook.hideCapsulesForFullscreen();
            view = new FullscreenSubtitleView(a);
            view.prepareCoverBeforeAttach();
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            decor.addView(view, lp);
            hostDecor = decor;
            showing = true;
            view.bringShellToFront();
            view.updateFromRepository();
            XposedCompat.log(TAG + " fullscreen shown (decor inject)");
        } catch (Throwable e) {
            lastFailMs = SystemClock.uptimeMillis();
            XposedCompat.log(TAG + " decor addView FAILED: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
            showing = false;
            view = null;
            hostDecor = null;
            cancelNoSubClose();
            // 挂载失败才清标志；短暂无 Activity 不走这里
            SubtitleRepository.getInstance().setFullscreenOpen(false);
        }
    }

    private void hide() {
        // 注意：remount 也会走 hide，勿在此 cancelNoSubClose，否则 5s 计时被打断。
        try {
            if (hostDecor != null && view != null) {
                hostDecor.removeView(view);
            }
        } catch (Throwable ignored) {
        }
        view = null;
        hostDecor = null;
        showing = false;
        XposedCompat.log(TAG + " fullscreen hidden");
    }

    public boolean isShowing() {
        synchronized (lock) {
            return showing;
        }
    }
}
