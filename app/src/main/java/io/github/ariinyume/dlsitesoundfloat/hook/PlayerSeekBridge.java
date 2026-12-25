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

import android.os.Looper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import io.github.ariinyume.dlsitesoundfloat.util.LogGate;
import io.github.ariinyume.dlsitesoundfloat.util.XposedCompat;

/**
 * 把“跳到某毫秒”写进宿主当前活跃的 expo-audio 播放器。
 *
 * <p>宿主 JS 的 {@code AudioPlayer.seekTo(seconds)} 最终调用 ExoPlayer 包装对象的
 * 原生 seek 入口。这里复用同一条路径，不模拟进度条触摸：迷你播放器、其他页面和不同
 * 屏宽下都没有可依赖的滑条几何。
 *
 * <p>入口对象来自 {@link PlayerPositionHook} 已判定为“活跃”的那条状态 Map；
 * 不能从轮询列表里任取一个，宿主会同时保留幽灵 / 闲置播放器实例。
 */
public final class PlayerSeekBridge {

    private static final String TAG = "[DLsiteSoundFloat:Seek]";
    private static final int SEEK_CALL_UNUSED_INDEX = 5;

    private static volatile Object sActivePlayer;

    private PlayerSeekBridge() {
    }

    /** 只有通过权威门的播放器样本才可覆盖它。 */
    public static void onAuthoritativeSample(Object player) {
        if (player != null) {
            sActivePlayer = player;
        }
    }

    /**
     * 必须在主线程调用。返回 true 仅表示宿主的 seek 调用已成功发出，不表示播放器已到位；
     * 到位与画面更新由随后主动补采的状态 Map 确认。
     */
    public static boolean seekToMs(long targetMs) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            XposedCompat.log(TAG + " seek refused: not on main thread");
            return false;
        }
        Object player = sActivePlayer;
        if (player == null) {
            XposedCompat.log(TAG + " seek refused: no authoritative audio player");
            AdapterHealth.degraded(AdapterHealth.Item.SEEK, "no authoritative player");
            return false;
        }
        try {
            Object exo = unwrapPlayer(player);
            Method seek = findHostSeek(exo);
            if (seek == null) {
                XposedCompat.log(TAG + " seek unavailable: wrapper native seek missing");
                AdapterHealth.miss(AdapterHealth.Item.SEEK, "wrapper seek(int,long) missing");
                return false;
            }
            seek.invoke(exo, SEEK_CALL_UNUSED_INDEX, targetMs);
            AdapterHealth.hit(AdapterHealth.Item.SEEK, "ExoPlayer wrapper seek(int,long)");
            LogGate.debug(TAG, " seek request sent targetMs=" + targetMs
                    + " player=" + player.getClass().getName());
            return true;
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            XposedCompat.log(TAG + " seek FAILED: " + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage());
            AdapterHealth.miss(AdapterHealth.Item.SEEK, "invoke failed: "
                    + cause.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * AudioPlaylist / AudioPlayer → SharedRef 的 Object 字段（2.26.2 名叫 A）→ ExoPlayer。
     * 不硬编码字段名：在父类链上取唯一的 public Object 字段，避免宿主每次 R8 重命名就断。
     */
    private static Object unwrapPlayer(Object player) throws Exception {
        for (Class<?> c = player.getClass(); c != null; c = c.getSuperclass()) {
            Field[] fields = c.getDeclaredFields();
            for (Field f : fields) {
                int mod = f.getModifiers();
                if (Modifier.isStatic(mod) || !Modifier.isPublic(mod)
                        || f.getType() != Object.class) {
                    continue;
                }
                Object value = f.get(player);
                if (value != null) {
                    return value;
                }
            }
        }
        throw new IllegalStateException("no public Object ref field in player hierarchy");
    }

    private static Method findHostSeek(Object exo) {
        try {
            Method m = exo.getClass().getMethod("Z0", int.class, long.class);
            if (m.getReturnType() == Void.TYPE) {
                m.setAccessible(true);
                return m;
            }
        } catch (NoSuchMethodException ignored) {
        }
        return null;
    }
}
