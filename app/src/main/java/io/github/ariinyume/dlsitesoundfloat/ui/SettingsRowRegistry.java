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

import java.util.HashMap;
import java.util.Map;

/**
 * 【code 1066 / 2.4.5 / B-0】设置页行引用登记表。
 *
 * <p>语言切换会 {@code removeAllViews} 整卡重建；Fragment / Host 经本表登记
 * 最新控件，避免散落字段在重建后指到已摘除的 View。现有 {@code mRow*} 仍可并存，
 * 新路径优先 {@link #put}/{@link #get}。
 */
public final class SettingsRowRegistry {

    public static final String APPEARANCE_PAGE = "appearance_page";

    private final Map<String, Object> m = new HashMap<>();

    public void clear() {
        m.clear();
    }

    public void put(String key, Object value) {
        if (key == null) {
            return;
        }
        if (value == null) {
            m.remove(key);
        } else {
            m.put(key, value);
        }
    }

    @SuppressWarnings("unchecked")
    public <T> T get(String key) {
        return (T) m.get(key);
    }

    public boolean contains(String key) {
        return m.containsKey(key);
    }
}
