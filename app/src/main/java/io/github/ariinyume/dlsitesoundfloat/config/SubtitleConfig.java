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

import android.content.SharedPreferences;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 【M1】字幕外观**标准配置**的数据模型 —— PRD §十「配置键表 · 单一事实源」的代码化身。
 *
 * ─────────────────────────────────────────────────────────────────────
 * 设计口径（改本文件前必读）
 *
 * ① **键名冻结**（PRD §FR-09 规则 4）：新增键只增不改名；废弃键保留解析兼容。
 *    所有键名字符串都定义在 {@code K_*} 常量里，读/写两边一律引用常量，禁止再写裸字符串。
 *
 * ② **范围一律夹紧，不抛异常**（PRD §9.2「校验范围值(越界夹紧)」）：
 *    外部数据（恢复导入的文件 / 旧版本配置 / 被手改坏的配置）进到本类后必须调用
 *    {@link #clamp()}，任何越界值都被拉回 [{@code MIN}, {@code MAX}]，非法枚举回落默认值。
 *
 * ③ **缺失键回落默认值**：JSON 与 SharedPreferences 两条通道都用「读不到就用默认」，
 *    这样新增键对旧配置天然兼容（读旧配置不丢字段、不炸）。
 *
 * ④ **两个存储通道共用同一份字段**：
 *    · {@link #toJson()}/{@link #fromJson(JSONObject)} —— 标准配置文件（PRD §FR-09，备份/恢复口径）；
 *    · {@link #writeTo(SharedPreferences.Editor)}/{@link #fromPrefs(SharedPreferences)}
 *      —— 平铺键值的 SharedPreferences 镜像，供 hook 侧经
 *      {@code XposedInterface#getRemotePreferences} 跨进程读取（PRD §5.3 方案 A1）。
 *    两者必须同时更新——**新增配置键时三处一起改**（字段 + 两个映射）。
 * ─────────────────────────────────────────────────────────────────────
 */
public final class SubtitleConfig {

    // ==================================================================
    // schema / 存储位置
    // ==================================================================

    /** 配置 schema 版本（PRD §FR-09：本版 = 1）。 */
    public static final int SCHEMA_VERSION = 1;

    /**
     * SharedPreferences 名 —— 同时是 hook 侧
     * {@code XposedInterface#getRemotePreferences(group)} 的 group 名。
     * ⚠️ 改名等于断开与既有安装的兼容，不要改。
     */
    public static final String PREFS_NAME = "dlsitefloat_config";

    /** 标准配置 JSON 文件名（置于模块 {@code filesDir} 下；PRD §13.1 指定的落点）。 */
    public static final String FILE_NAME = "dlsitefloat_config.json";

    // ==================================================================
    // 键名（PRD §十 键表，逐条对应，禁止改名）
    // ==================================================================

    public static final String K_SCHEMA_VERSION = "schema_version";
    public static final String K_SAVED_AT = "saved_at";
    public static final String K_UI_LANGUAGE = "ui_language";
    public static final String K_SUBTITLE_COLOR = "subtitle_color";
    public static final String K_SHADOW_COLOR = "shadow_color";
    public static final String K_SHADOW_STRENGTH = "shadow_strength";
    public static final String K_SHADOW_RADIUS = "shadow_radius";
    public static final String K_ACTIVE_HIGHLIGHT = "active_highlight";
    public static final String K_ACTIVE_SCALE = "active_scale";
    public static final String K_INACTIVE_BLUR_ENABLED = "inactive_blur_enabled";
    public static final String K_INACTIVE_BLUR_STEPS = "inactive_blur_steps";
    /**
     * 【code 1063/1064】非活动行不透明度（20–100%，步长 5，默认 50%）。
     * 键名冻结；旧配置缺键回落默认。
     */
    public static final String K_INACTIVE_HIGHLIGHT = "inactive_highlight";
    public static final String K_INACTIVE_SCALE_ENABLED = "inactive_scale_enabled";
    public static final String K_INACTIVE_SCALE_PCT = "inactive_scale_pct";
    public static final String K_FONT_WEIGHT = "font_weight";
    public static final String K_TEXT_ALIGN = "text_align";
    public static final String K_LINE_SPACING_DP = "line_spacing_dp";
    public static final String K_WRAP_EXTRA_SPACING_DP = "wrap_extra_spacing_dp";
    public static final String K_STATUSBAR_SUBTITLE_ENABLED = "statusbar_subtitle_enabled";
    public static final String K_KEEP_SCREEN_ON = "keep_screen_on";
    public static final String K_HOT_RELOAD = "hot_reload";
    /**
     * 【2.2.7 / code 979】「调试日志」开关（默认**关**）。
     *
     * 口径：开启后被注入进程会输出**诊断级**日志 —— 状态 Map 全量转储
     * （{@code statusMap via=…}）、兜底轮询自证（{@code poll tick}）、换轨闸门的
     * 抑制/忽略行等。这些是排查「换轨残留」类问题的唯一证据来源，但频率高
     * （状态 Map 转储按「来源+实例」约 2.5s 一条，宿主多实例时会成倍）⇒ 长时间开着
     * 会淹没有用日志。关闭（默认）时只保留里程碑日志：钩子挂载、种基线、真正的换轨
     * 上报（{@code >>> track changed}）与所有 WARN。
     *
     * ⚠️ 键名冻结（PRD §FR-09 规则 4）：本键为新增键，旧配置读不到时回落默认值（关），天然兼容。
     */
    public static final String K_DEBUG_LOG = "debug_log";
    /**
     * 【2.3.0】悬浮窗底色（面板渐变基色）。
     *
     * 口径：存的是**基色**（{@code #AARRGGBB}，默认不透明深蓝黑 {@link #FLOAT_WINDOW_COLOR_DEF}），
     * 面板顶部/底部两档 alpha 由 {@code SubtitleStyle} 换算，用户只挑「什么颜色」，不挑透明度。
     *
     * ⚠️ 键名冻结（PRD §FR-09 规则 4）：本键为新增键，旧配置读不到时回落默认值，天然兼容。
     */
    public static final String K_FLOAT_WINDOW_COLOR = "float_window_color";
    /**
     * 【2.2.9】「液态玻璃」开关（默认**关**）。
     *
     * 口径：开启后，**播放页的两个字幕开关胶囊**与**悬浮窗面板背景**改由
     * {@code view.LiquidGlassDrawable} 自渲染成「液态玻璃」（圆角折射边光 + 顶部高光 +
     * 内侧焦散 + 底部内阴影的多层叠加，模仿 ColorOS17 的观感）；同时设置页里
     * 「悬浮窗颜色」整行**置灰不可调**（液态玻璃不走 {@link #floatWindowColor}）。
     *
     * ⚠️ 为什么不做「真·背后折射」：见工作区根目录
     * {@code ColorOS17_液态玻璃_悬浮窗可行性分析.md} —— 系统那套是系统应用内的 GPU 着色器，
     * 无对外 API；AOSP 跨窗模糊在 ColorOS 上对 overlay 会糊整屏；要真折射必须走
     * 「自己采背景 + 自己渲染」的第三条路（成本高、且被判定为高风险）。
     * 本实现是其中的「纯自绘制（无背景采集）」档：**观感模仿**，零权限、零跨进程。
     *
     * ⚠️ 键名冻结（PRD §FR-09 规则 4）：本键为新增键，旧配置读不到时回落默认值（关），天然兼容。
     */
    public static final String K_LIQUID_GLASS = "liquid_glass";
    /**
     * 【2.2.11b】「模糊强度」（范围与步长见 {@link #LIQUID_GLASS_BLUR_PCT_MIN}
     * ／{@link #LIQUID_GLASS_BLUR_PCT_MAX}／{@link #LIQUID_GLASS_BLUR_PCT_STEP}，默认 60；
     *  【2.2.14】由 0–100/1 收窄为 50–100/5）。
     *
     * 口径（只在「液态玻璃」开启时出现在设置页）：
     *   · **有真实背景时**（浮窗压在宿主 App 页面上，能就地取到画面）=
     *     对背景施加的**模糊半径**：0% 完全不糊（画面清晰透出）、100% 糊到只剩色块；
     *   · **没有真实背景时**（浮窗在其他 App / 桌面上，取不到画面）=
     *     作用在玻璃**自身**的柔化程度：强度越高，顶部受光与边光越柔、霜化颗粒越细越淡，
     *     观感越接近"磨砂"；0% 时边光与受光最锐利。
     *
     * ⚠️ 键名冻结（PRD §FR-09 规则 4）：新增键，旧配置读不到时回落默认值，天然兼容。
     */
    public static final String K_LIQUID_GLASS_BLUR_PCT = "liquid_glass_blur_pct";

    /**
     * 【code 1000】**明暗度**（0–100，默认 50）—— 玻璃面板最终落在多亮。
     *
     * <p>映射（【code 1003】分段点随默认值移到 50）：
     * {@code pct ≤ 50 ⇒ 0.20 + pct × 0.0044}、{@code pct > 50 ⇒ 0.42 + (pct − 50) × 0.0036}；
     * 0 → **0.20** 最暗、**50 → 0.42**（与历史标定值一致）、100 → **0.60** 最亮。
     * 这是**自适应霜面的目标落点**：面板会被压/抬向这个亮度。
     *
     * <p>⚠️ 键名冻结（PRD §FR-09 规则 4）：新增键，旧配置读不到时回落默认值，天然兼容。
     */
    public static final String K_LIQUID_GLASS_PANEL_LUM = "liquid_glass_panel_lum";

    /**
     * 【code 1000】**通透度**（0–100，默认 50）—— 背后能透出多少。
     *
     * <p>50 = 与历史观感一致（背景透出约 72%）；0 = 最实（约 30%）；100 = 最透（约 91%）。
     * ⚠️ **它同时决定「明暗稳不稳」**：透出越多，面板越跟着背后的页面走 ——
     * 可压上限 L_max = TARGET_LUM / 透出率，超过上限的亮页会压不到目标而跟着变。
     *
     * <p>⚠️ 键名冻结（PRD §FR-09 规则 4）：新增键，旧配置读不到时回落默认值，天然兼容。
     */
    public static final String K_LIQUID_GLASS_TRANSPARENCY = "liquid_glass_transparency";

    /**
     * 【code 1002 / 1003】**环境背景亮度**（0–100，默认 50）—— 自适应霜面的**唯一**亮度输入。
     *
     * <p>映射：{@code L = pct / 100}（0 → 纯黑页 · 40 → 0.40 · 50 → 0.50 · 100 → 纯白页）。
     * 面板照旧按「明暗度」的目标落点反解霜色，只是那个"背景有多亮"由用户直接给出。
     *
     * <p>🔴 【code 1003】删除了「背景亮度自动采样」那套（含开关与本键的自动档）——
     * 亮度**恒定**由本键给出，不再读宿主窗口。旧配置里残留的那个布尔键（code 1002 引入）
     * 直接忽略（本类不再解析它）。
     *
     * <p>⚠️ 键名冻结（PRD §FR-09 规则 4）：新增键，旧配置读不到时回落默认值，天然兼容。
     */
    public static final String K_LIQUID_GLASS_BACKDROP_LUM = "liquid_glass_backdrop_lum";

    /**
     * 【code 1007】「字幕缓存」开关（默认**开**）—— 设置页「其他」卡片里的那一行。
     *
     * <p>口径：开启后，**在线抓到的字幕会落盘到宿主 App 的私有目录**，断网时同一音轨
     * 可以读回本地那份（播放页右侧另有一个**会话级**的「本地缓存字幕」按钮控制「本次是否
     * 真的用本地字幕」，本键只管「要不要缓存」这一层）。
     * 关掉后：新抓到的字幕不再落盘（已有缓存保留，可用设置页的「清除所有字幕缓存」清掉）。
     *
     * <p>⚠️ 键名冻结（PRD §FR-09 规则 4）：本键为新增键，旧配置读不到时回落默认值（开），天然兼容。
     */
    public static final String K_SUBTITLE_CACHE_ENABLED = "subtitle_cache_enabled";

    /**
     * 【code 1015 / 2.3.2】「实验性功能」总闸（默认**关**）。
     *
     * <p>口径：设置页「实验性功能」卡片的显隐总开关，**界面上没有直接入口** ——
     * 解锁方式是「在状态卡上连续点击五次」（见 {@code SettingsActivity}），
     * 免得日常用户误入尚未定型的半成品功能。开启后写进本键并随配置持久化，
     * **覆盖安装升级后依旧保持**，直到用户自己把总闸关掉。
     *
     * <p>不变式（见 {@link #clamp()}）：总闸关 ⇒ 卡内子功能一律关
     * （{@link #subtitleCacheEnabled}、{@link #fullscreenSubtitleEnabled}）。这样即便配置文件被手工编辑、
     * 或由旧版本导入，也不会出现「卡片已关、子功能却还开着」的错位。
     *
     * <p>⚠️ 键名冻结（PRD §FR-09 规则 4）：本键为新增键，旧配置读不到时回落默认值（关），天然兼容。
     */
    public static final String K_EXPERIMENTAL_ENABLED = "experimental_enabled";

    /**
     * 「全屏字幕显示」实验性子开关（默认**关**）。
     *
     * <p>不变式（见 {@link #clamp()}）：总闸关 ⇒ 本键强制关。
     * 开启后，播放页悬浮窗胶囊可长按进入全屏字幕叠加层。
     */
    public static final String K_FULLSCREEN_SUBTITLE_ENABLED = "fullscreen_subtitle_enabled";

    /** 「点击字幕行跳转播放进度」实验性子开关（默认关）。 */
    public static final String K_SUBTITLE_CLICK_SEEK_ENABLED = "subtitle_click_seek_enabled";

    /**
     * 「全屏字幕对齐」（仅全屏壳；取值同 {@link #ALIGN_LEFT}/{@link #ALIGN_CENTER}/{@link #ALIGN_RIGHT}）。
     * 默认左对齐；不改写悬浮窗的 {@link #K_TEXT_ALIGN}。
     */
    public static final String K_FULLSCREEN_TEXT_ALIGN = "fullscreen_text_align";

    /**
     * 【code 1044 / 2.4.3】「字幕字体跟随系统设定」开关（默认**关**）。
     *
     * <p>口径：只管**悬浮窗里的字幕文字**用哪套字体 ——
     * <ul>
     *   <li>开 = 用**手机系统字体**（设置页里那套系统字体，含中文回退链）；</li>
     *   <li>关（默认）= 跟随**宿主 App** 当前用的字体（装了全局改字体模块时就是那套）。</li>
     * </ul>
     * ⚠️ **播放页那三个胶囊按钮**（状态栏 / 悬浮窗 / 无字幕）**不受本键影响**，
     *    恒随宿主字体 —— 它们是宿主 UI 的一部分，跟着宿主变才是对的。
     *
     * <p>⚠️ 键名冻结（PRD §FR-09 规则 4）：本键为新增键，旧配置读不到时回落默认值（关），天然兼容。
     */
    public static final String K_SUBTITLE_FONT_FOLLOW_SYSTEM = "subtitle_font_follow_system";
    /**
     * 【code 1063】「字体加粗」开关（默认**关**）。
     *
     * <p>开 = 活动行与非活动行一并加粗；关 = 两行皆常规。渲染侧以此为准；
     * {@link #K_FONT_WEIGHT} 仍读写以兼容旧配置导出，但界面不再暴露字重枚举。
     *
     * <p>⚠️ 键名冻结（PRD §FR-09 规则 4）：缺键回落默认（关）。
     */
    public static final String K_SUBTITLE_BOLD = "subtitle_bold";

    // ==================================================================
    // 枚举取值（PRD §十「范围/枚举」列）
    // ==================================================================

    // —— ui_language ——
    public static final String LANG_SYSTEM = "system";
    public static final String LANG_ZH_CN = "zh-CN";
    public static final String LANG_ZH_TW = "zh-TW";
    public static final String LANG_EN = "en";

    // —— font_weight（PRD §14.2 DK-01：按 4 段实现）——
    public static final String WEIGHT_SYSTEM = "system";
    public static final String WEIGHT_REGULAR = "regular";
    public static final String WEIGHT_MEDIUM = "medium";
    public static final String WEIGHT_BOLD = "bold";

    // —— text_align ——
    public static final String ALIGN_LEFT = "left";
    public static final String ALIGN_CENTER = "center";
    public static final String ALIGN_RIGHT = "right";

    // ==================================================================
    // 范围与默认值（PRD §十 键表；界面也是从这里取值，保证「小字说明」= 真实默认）
    // ==================================================================

    public static final int SHADOW_STRENGTH_MIN = 0;
    public static final int SHADOW_STRENGTH_MAX = 100;
    /**
     * 【2.3.0】默认阴影强度 80 → 50。
     *
     * 真机观感：80 档在浅色封面上糊出一圈灰边（Ari 2026-10 反馈），50 档与 PRD §十
     * 「默认 50%」的口径一致，也是设置页滑块刻度的中点，用户上下都还有余量。
     */
    public static final int SHADOW_STRENGTH_DEF = 50;

    public static final int SHADOW_RADIUS_MIN = 5;
    public static final int SHADOW_RADIUS_MAX = 20;
    public static final int SHADOW_RADIUS_DEF = 10;

    public static final int HIGHLIGHT_MIN = 50;
    public static final int HIGHLIGHT_MAX = 100;
    public static final int HIGHLIGHT_DEF = 100;

    /** 放大倍数：×0.8–×1.8，步长 0.1，默认 ×1.0（【code 1063】上限 1.5 → 1.8）。 */
    public static final float ACTIVE_SCALE_MIN = 0.8f;
    public static final float ACTIVE_SCALE_MAX = 1.8f;
    public static final float ACTIVE_SCALE_STEP = 0.1f;
    public static final float ACTIVE_SCALE_DEF = 1.0f;

    /** 模糊半径档位：0–16，每档 0.5px（0–8px）。【2.3.0】默认 8 档（4px）→ 6 档（3px）。 */
    public static final int BLUR_STEPS_MIN = 0;
    public static final int BLUR_STEPS_MAX = 16;
    public static final int BLUR_STEPS_DEF = 6;

    /** 【code 1063/1064】非活动行不透明度：20–100%，步长 5，默认 50%。 */
    public static final int INACTIVE_HIGHLIGHT_MIN = 20;
    public static final int INACTIVE_HIGHLIGHT_MAX = 100;
    public static final int INACTIVE_HIGHLIGHT_DEF = 50;

    /**
     * 非活动行缩放：存「比例 ×100」（50=×0.5 … 180=×1.8），步长 10，默认 80（×0.8）。
     * 【code 1063】由「50–100%、默认 90%」改为倍率刻度；键名 {@link #K_INACTIVE_SCALE_PCT} 冻结。
     */
    public static final int INACTIVE_SCALE_PCT_MIN = 50;
    public static final int INACTIVE_SCALE_PCT_MAX = 180;
    public static final int INACTIVE_SCALE_PCT_DEF = 80;

    /**
     * 字幕间行距：-5.0 – 5 dp，默认 0（PRD §14.2 DK-02）。
     *
     * 【2.3.0】上限 10 → 5：实测 5dp 以上行与行已经散成两屏，滑条右半段没有可用观感。
     */
    public static final float LINE_SPACING_MIN = -5.0f;
    public static final float LINE_SPACING_MAX = 5.0f;
    public static final float LINE_SPACING_DEF = 0f;

    /** 长字幕内换行额外行距：0 – 5 dp，默认 0。 */
    public static final float WRAP_SPACING_MIN = 0f;
    public static final float WRAP_SPACING_MAX = 5f;
    public static final float WRAP_SPACING_DEF = 0f;

    public static final int SUBTITLE_COLOR_DEF = 0xFFFFFFFF;
    public static final int SHADOW_COLOR_DEF = 0xFF000000;

    /** 【2.3.0】悬浮窗面板渐变基色（深蓝黑）；两档 alpha 由 {@code SubtitleStyle} 叠加。 */
    public static final int FLOAT_WINDOW_COLOR_DEF = 0xFF0E1420;

    /**
     * 【2.2.11b / code 1003】「模糊强度」范围与默认值。
     *
     * 【2.2.14】曾由 0–100 / 步长 1 收窄为 **50–100 / 步长 5**。
     * 【code 1003】按 Ari 的调整项表**放开回 0–100 / 步长 5、默认 50** ——
     * 于是「模糊强度 0% = 完全透明」这条语义在 UI 上重新可达（渲染层本来就支持 0）。
     */
    public static final int LIQUID_GLASS_BLUR_PCT_MIN = 0;
    public static final int LIQUID_GLASS_BLUR_PCT_MAX = 100;
    public static final int LIQUID_GLASS_BLUR_PCT_STEP = 5;
    public static final int LIQUID_GLASS_BLUR_PCT_DEF = 50;

    /** 【code 1000/1003】明暗度（0–100，默认 50）。语义见 {@link #K_LIQUID_GLASS_PANEL_LUM}。 */
    public static final int LIQUID_GLASS_PANEL_LUM_MIN = 0;
    public static final int LIQUID_GLASS_PANEL_LUM_MAX = 100;
    public static final int LIQUID_GLASS_PANEL_LUM_STEP = 5;
    public static final int LIQUID_GLASS_PANEL_LUM_DEF = 50;

    /** 【code 1000】通透度（0–100，默认 50）。语义见 {@link #K_LIQUID_GLASS_TRANSPARENCY}。 */
    public static final int LIQUID_GLASS_TRANSPARENCY_MIN = 0;
    public static final int LIQUID_GLASS_TRANSPARENCY_MAX = 100;
    public static final int LIQUID_GLASS_TRANSPARENCY_STEP = 5;
    public static final int LIQUID_GLASS_TRANSPARENCY_DEF = 50;

    /** 【code 1002/1003】环境背景亮度（0–100，默认 50）。语义见 {@link #K_LIQUID_GLASS_BACKDROP_LUM}。 */
    public static final int LIQUID_GLASS_BACKDROP_LUM_MIN = 0;
    public static final int LIQUID_GLASS_BACKDROP_LUM_MAX = 100;
    public static final int LIQUID_GLASS_BACKDROP_LUM_STEP = 5;
    public static final int LIQUID_GLASS_BACKDROP_LUM_DEF = 50;

    // ==================================================================
    // 字段（默认值即 PRD §十「默认值」列）
    // ==================================================================

    public int schemaVersion = SCHEMA_VERSION;
    /** 最后一次保存时间（ISO 8601）；只读展示用，不影响渲染。 */
    public String savedAt = "";

    public String uiLanguage = LANG_SYSTEM;

    public int subtitleColor = SUBTITLE_COLOR_DEF;
    public int shadowColor = SHADOW_COLOR_DEF;
    public int shadowStrength = SHADOW_STRENGTH_DEF;
    public int shadowRadius = SHADOW_RADIUS_DEF;
    public int activeHighlight = HIGHLIGHT_DEF;
    public float activeScale = ACTIVE_SCALE_DEF;

    public boolean inactiveBlurEnabled = true;
    public int inactiveBlurSteps = BLUR_STEPS_DEF;
    /** 【code 1063】非活动行不透明度（%）。 */
    public int inactiveHighlight = INACTIVE_HIGHLIGHT_DEF;
    public boolean inactiveScaleEnabled = true;
    public int inactiveScalePct = INACTIVE_SCALE_PCT_DEF;

    public String fontWeight = WEIGHT_SYSTEM;
    public String textAlign = ALIGN_CENTER;
    public float lineSpacingDp = LINE_SPACING_DEF;
    public float wrapExtraSpacingDp = WRAP_SPACING_DEF;

    /** 【2.3.0】悬浮窗面板渐变基色（RGB 生效，alpha 由 {@code SubtitleStyle} 换算）。 */
    public int floatWindowColor = FLOAT_WINDOW_COLOR_DEF;

    /**
     * 【2.2.9】液态玻璃开关（默认关）。
     * 开 = 悬浮窗面板与播放页两个字幕胶囊改用自渲染液态玻璃；
     * 此时 {@link #floatWindowColor} 不参与渲染（设置页该行置灰），但仍会被本字段原样保存。
     */
    public boolean liquidGlass = false;

    /** 【2.2.11b】模糊强度（0–100，默认 60）。语义见 {@link #K_LIQUID_GLASS_BLUR_PCT}。 */
    public int liquidGlassBlurPct = LIQUID_GLASS_BLUR_PCT_DEF;

    /** 【code 1000/1003】明暗度（0–100，默认 50）。语义见 {@link #K_LIQUID_GLASS_PANEL_LUM}。 */
    public int liquidGlassPanelLum = LIQUID_GLASS_PANEL_LUM_DEF;

    /** 【code 1000】通透度（0–100，默认 50）。语义见 {@link #K_LIQUID_GLASS_TRANSPARENCY}。 */
    public int liquidGlassTransparency = LIQUID_GLASS_TRANSPARENCY_DEF;

    /** 【code 1002/1003】环境背景亮度（0–100，默认 50）。语义见 {@link #K_LIQUID_GLASS_BACKDROP_LUM}。 */
    public int liquidGlassBackdropLum = LIQUID_GLASS_BACKDROP_LUM_DEF;

    /** PRD §FR-07：SystemUI 未授权时**只置灰 UI、不写这个键**，避免把「未授权」记成「用户主动关」。 */
    public boolean statusbarSubtitleEnabled = true;
    public boolean keepScreenOn = true;
    /** PRD §5.3 A1：热重载开关（界面不展示）；关掉即退化成 A2「保存后需手动重启 SystemUI」。 */
    public boolean hotReload = true;
    /** 【2.2.7 / code 979】诊断日志开关（界面展示于「其他」卡片）：默认关，仅排查时打开。 */
    public boolean debugLog = false;

    /**
     * 【code 1007】「字幕缓存」总闸（默认开）。语义见 {@link #K_SUBTITLE_CACHE_ENABLED}。
     *
     * <p>关 = 新抓到的字幕不落盘；开 = 落盘（断网可读回）。与播放页那个「本地缓存字幕」
     * **会话级**按钮是两层：本字段决定「存不存」，那个按钮决定「本次用不用」。
     */
    public boolean subtitleCacheEnabled = true;

    /**
     * 【code 1015 / 2.3.2】「实验性功能」总闸（卡片显隐 + 卡内子功能可用性），默认**关**。
     *
     * <p>为什么默认关：卡内放的是尚未定型的实验功能（当前是「字幕缓存」），
     * 给普通用户一个显式入口只会徒增困惑；解锁方式是**连续点击状态卡五次**。
     *
     * <p>持久化：随配置一起写进标准 JSON 与本地偏好（见 {@code toJson / writeToPrefs}），
     * 因此**覆盖安装升级后仍然保持**（键名冻结，配置库不清）。
     */
    public boolean experimentalEnabled = false;

    /**
     * 「全屏字幕显示」实验性子开关（默认关）。语义见 {@link #K_FULLSCREEN_SUBTITLE_ENABLED}。
     */
    public boolean fullscreenSubtitleEnabled = false;

    /** 点非当前字幕行跳到该 cue 起点（实验性，默认关）。 */
    public boolean subtitleClickSeekEnabled = false;

    /**
     * 全屏字幕对齐（默认左对齐）。语义见 {@link #K_FULLSCREEN_TEXT_ALIGN}。
     */
    public String fullscreenTextAlign = ALIGN_LEFT;

    /**
     * 【code 1044 / 2.4.3】「字幕字体跟随系统设定」（默认**关**）。
     * 语义见 {@link #K_SUBTITLE_FONT_FOLLOW_SYSTEM}；渲染侧换算见 {@code SubtitleStyle}。
     */
    public boolean subtitleFontFollowSystem = false;

    /** 【code 1063】字体加粗（默认关）。 */
    public boolean subtitleBold = false;

    public SubtitleConfig() {
    }

    // ==================================================================
    // 默认值 / 复制
    // ==================================================================

    /** 一份全新的默认配置（PRD §9.1 状态机里「恢复默认」的取值来源）。 */
    public static SubtitleConfig defaults() {
        return new SubtitleConfig();
    }

    public SubtitleConfig copy() {
        SubtitleConfig c = new SubtitleConfig();
        c.schemaVersion = schemaVersion;
        c.savedAt = savedAt;
        c.uiLanguage = uiLanguage;
        c.subtitleColor = subtitleColor;
        c.shadowColor = shadowColor;
        c.shadowStrength = shadowStrength;
        c.shadowRadius = shadowRadius;
        c.activeHighlight = activeHighlight;
        c.activeScale = activeScale;
        c.inactiveBlurEnabled = inactiveBlurEnabled;
        c.inactiveBlurSteps = inactiveBlurSteps;
        c.inactiveHighlight = inactiveHighlight;
        c.inactiveScaleEnabled = inactiveScaleEnabled;
        c.inactiveScalePct = inactiveScalePct;
        c.fontWeight = fontWeight;
        c.textAlign = textAlign;
        c.lineSpacingDp = lineSpacingDp;
        c.wrapExtraSpacingDp = wrapExtraSpacingDp;
        c.floatWindowColor = floatWindowColor;
        c.liquidGlass = liquidGlass;
        c.liquidGlassBlurPct = liquidGlassBlurPct;
        c.liquidGlassPanelLum = liquidGlassPanelLum;
        c.liquidGlassTransparency = liquidGlassTransparency;
        c.liquidGlassBackdropLum = liquidGlassBackdropLum;
        c.statusbarSubtitleEnabled = statusbarSubtitleEnabled;
        c.keepScreenOn = keepScreenOn;
        c.hotReload = hotReload;
        c.debugLog = debugLog;
        c.subtitleCacheEnabled = subtitleCacheEnabled;
        c.experimentalEnabled = experimentalEnabled;
        c.fullscreenSubtitleEnabled = fullscreenSubtitleEnabled;
        c.subtitleClickSeekEnabled = subtitleClickSeekEnabled;
        c.fullscreenTextAlign = fullscreenTextAlign;
        c.subtitleFontFollowSystem = subtitleFontFollowSystem;
        c.subtitleBold = subtitleBold;
        return c;
    }

    /** 只比较**参数**，不含 {@link #savedAt} / {@link #schemaVersion}（用于「配置无变化」判定）。 */
    public boolean sameParametersAs(SubtitleConfig o) {
        if (o == null) {
            return false;
        }
        return subtitleColor == o.subtitleColor
                && shadowColor == o.shadowColor
                && shadowStrength == o.shadowStrength
                && shadowRadius == o.shadowRadius
                && activeHighlight == o.activeHighlight
                && Float.compare(activeScale, o.activeScale) == 0
                && inactiveBlurEnabled == o.inactiveBlurEnabled
                && inactiveBlurSteps == o.inactiveBlurSteps
                && inactiveHighlight == o.inactiveHighlight
                && inactiveScaleEnabled == o.inactiveScaleEnabled
                && inactiveScalePct == o.inactiveScalePct
                && eq(fontWeight, o.fontWeight)
                && eq(textAlign, o.textAlign)
                && Float.compare(lineSpacingDp, o.lineSpacingDp) == 0
                && Float.compare(wrapExtraSpacingDp, o.wrapExtraSpacingDp) == 0
                && floatWindowColor == o.floatWindowColor
                && liquidGlass == o.liquidGlass
                && liquidGlassBlurPct == o.liquidGlassBlurPct
                && liquidGlassPanelLum == o.liquidGlassPanelLum
                && liquidGlassTransparency == o.liquidGlassTransparency
                && liquidGlassBackdropLum == o.liquidGlassBackdropLum
                && statusbarSubtitleEnabled == o.statusbarSubtitleEnabled
                && keepScreenOn == o.keepScreenOn
                && hotReload == o.hotReload
                && debugLog == o.debugLog
                && subtitleCacheEnabled == o.subtitleCacheEnabled
                && experimentalEnabled == o.experimentalEnabled
                && fullscreenSubtitleEnabled == o.fullscreenSubtitleEnabled
                && subtitleClickSeekEnabled == o.subtitleClickSeekEnabled
                && eq(fullscreenTextAlign, o.fullscreenTextAlign)
                && subtitleFontFollowSystem == o.subtitleFontFollowSystem
                && subtitleBold == o.subtitleBold
                && eq(uiLanguage, o.uiLanguage);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    // ==================================================================
    // 校验与夹紧（PRD §9.2）
    // ==================================================================

    /** 把所有字段拉回合法范围；非法枚举回落默认值。**原地修改**。 */
    public void clamp() {
        if (schemaVersion <= 0) {
            schemaVersion = SCHEMA_VERSION;
        }
        uiLanguage = normalizeEnum(uiLanguage, LANG_SYSTEM,
                LANG_SYSTEM, LANG_ZH_CN, LANG_ZH_TW, LANG_EN);
        fontWeight = normalizeEnum(fontWeight, WEIGHT_SYSTEM,
                WEIGHT_SYSTEM, WEIGHT_REGULAR, WEIGHT_MEDIUM, WEIGHT_BOLD);
        textAlign = normalizeEnum(textAlign, ALIGN_CENTER,
                ALIGN_LEFT, ALIGN_CENTER, ALIGN_RIGHT);
        fullscreenTextAlign = normalizeEnum(fullscreenTextAlign, ALIGN_LEFT,
                ALIGN_LEFT, ALIGN_CENTER, ALIGN_RIGHT);

        shadowStrength = clampInt(shadowStrength, SHADOW_STRENGTH_MIN, SHADOW_STRENGTH_MAX);
        shadowRadius = clampInt(shadowRadius, SHADOW_RADIUS_MIN, SHADOW_RADIUS_MAX);
        activeHighlight = clampInt(activeHighlight, HIGHLIGHT_MIN, HIGHLIGHT_MAX);
        inactiveBlurSteps = clampInt(inactiveBlurSteps, BLUR_STEPS_MIN, BLUR_STEPS_MAX);
        inactiveHighlight = clampInt(inactiveHighlight, INACTIVE_HIGHLIGHT_MIN, INACTIVE_HIGHLIGHT_MAX);
        inactiveScalePct = clampInt(inactiveScalePct, INACTIVE_SCALE_PCT_MIN, INACTIVE_SCALE_PCT_MAX);
        liquidGlassBlurPct = clampInt(liquidGlassBlurPct,
                LIQUID_GLASS_BLUR_PCT_MIN, LIQUID_GLASS_BLUR_PCT_MAX);
        liquidGlassPanelLum = clampInt(liquidGlassPanelLum,
                LIQUID_GLASS_PANEL_LUM_MIN, LIQUID_GLASS_PANEL_LUM_MAX);
        liquidGlassTransparency = clampInt(liquidGlassTransparency,
                LIQUID_GLASS_TRANSPARENCY_MIN, LIQUID_GLASS_TRANSPARENCY_MAX);
        liquidGlassBackdropLum = clampInt(liquidGlassBackdropLum,
                LIQUID_GLASS_BACKDROP_LUM_MIN, LIQUID_GLASS_BACKDROP_LUM_MAX);

        activeScale = clampFloat(activeScale, ACTIVE_SCALE_MIN, ACTIVE_SCALE_MAX);
        lineSpacingDp = clampFloat(lineSpacingDp, LINE_SPACING_MIN, LINE_SPACING_MAX);
        wrapExtraSpacingDp = clampFloat(wrapExtraSpacingDp, WRAP_SPACING_MIN, WRAP_SPACING_MAX);

        // 【code 1015 / 2.3.2】不变式：实验性功能总闸关闭 ⇒ 卡内子功能一律关。
        //   卡内：字幕缓存、全屏字幕。放在 clamp 里而不是只放在设置页的点击回调里，
        //   是为了让**任何**读配置的路径都遵守同一条规则 —— 包括手工编辑过的配置 JSON、
        //   旧版本导出的配置，以及宿主进程自己读配置的那一侧（它也该少做一份无用功）。
        if (!experimentalEnabled) {
            subtitleCacheEnabled = false;
            fullscreenSubtitleEnabled = false;
            subtitleClickSeekEnabled = false;
        }
    }

    public static int clampInt(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    public static float clampFloat(float v, float min, float max) {
        if (Float.isNaN(v)) {
            return min;
        }
        return v < min ? min : (v > max ? max : v);
    }

    private static String normalizeEnum(String v, String def, String... allowed) {
        if (v != null) {
            for (String a : allowed) {
                if (a.equals(v)) {
                    return v;
                }
            }
        }
        return def;
    }

    // ==================================================================
    // JSON（标准配置文件通道，PRD §FR-09）
    // ==================================================================

    /** 序列化为标准配置 JSON（含 {@code schema_version} 与 {@code saved_at}）。 */
    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put(K_SCHEMA_VERSION, SCHEMA_VERSION);
            o.put(K_SAVED_AT, savedAt == null ? "" : savedAt);
            o.put(K_UI_LANGUAGE, uiLanguage);
            o.put(K_SUBTITLE_COLOR, argbToHex(subtitleColor));
            o.put(K_SHADOW_COLOR, argbToHex(shadowColor));
            o.put(K_SHADOW_STRENGTH, shadowStrength);
            o.put(K_SHADOW_RADIUS, shadowRadius);
            o.put(K_ACTIVE_HIGHLIGHT, activeHighlight);
            o.put(K_ACTIVE_SCALE, round1(activeScale));
            o.put(K_INACTIVE_BLUR_ENABLED, inactiveBlurEnabled);
            o.put(K_INACTIVE_BLUR_STEPS, inactiveBlurSteps);
            o.put(K_INACTIVE_HIGHLIGHT, inactiveHighlight);
            o.put(K_INACTIVE_SCALE_ENABLED, inactiveScaleEnabled);
            o.put(K_INACTIVE_SCALE_PCT, inactiveScalePct);
            o.put(K_FONT_WEIGHT, fontWeight);
            o.put(K_TEXT_ALIGN, textAlign);
            o.put(K_LINE_SPACING_DP, round1(lineSpacingDp));
            o.put(K_WRAP_EXTRA_SPACING_DP, round1(wrapExtraSpacingDp));
            o.put(K_FLOAT_WINDOW_COLOR, argbToHex(floatWindowColor));
            o.put(K_LIQUID_GLASS, liquidGlass);
            o.put(K_LIQUID_GLASS_BLUR_PCT, liquidGlassBlurPct);
            o.put(K_LIQUID_GLASS_PANEL_LUM, liquidGlassPanelLum);
            o.put(K_LIQUID_GLASS_TRANSPARENCY, liquidGlassTransparency);
            o.put(K_LIQUID_GLASS_BACKDROP_LUM, liquidGlassBackdropLum);
            o.put(K_STATUSBAR_SUBTITLE_ENABLED, statusbarSubtitleEnabled);
            o.put(K_KEEP_SCREEN_ON, keepScreenOn);
            o.put(K_HOT_RELOAD, hotReload);
            o.put(K_DEBUG_LOG, debugLog);
            o.put(K_SUBTITLE_CACHE_ENABLED, subtitleCacheEnabled);
            o.put(K_EXPERIMENTAL_ENABLED, experimentalEnabled);
            o.put(K_FULLSCREEN_SUBTITLE_ENABLED, fullscreenSubtitleEnabled);
            o.put(K_SUBTITLE_CLICK_SEEK_ENABLED, subtitleClickSeekEnabled);
            o.put(K_FULLSCREEN_TEXT_ALIGN, fullscreenTextAlign);
            o.put(K_SUBTITLE_FONT_FOLLOW_SYSTEM, subtitleFontFollowSystem);
            o.put(K_SUBTITLE_BOLD, subtitleBold);
        } catch (Throwable ignored) {
            // JSONObject.put 只在传 null 键时抛，本方法不传 null
        }
        return o;
    }

    /**
     * 从标准配置 JSON 反序列化。**缺失键回落默认值**，任何解析异常都吞掉并回落默认，
     * 最后统一 {@link #clamp()}（PRD §FR-09 规则 3：读取失败/半套参数一律整体回退默认值）。
     */
    public static SubtitleConfig fromJson(JSONObject o) {
        SubtitleConfig c = new SubtitleConfig();
        if (o == null) {
            return c;
        }
        int fileVersion = o.optInt(K_SCHEMA_VERSION, SCHEMA_VERSION);
        // 过新的 schema：不认识的键一律忽略，只按本版能懂的键读（PRD §9.3 的版本闸在导入侧拦）
        c.schemaVersion = fileVersion;
        c.savedAt = o.optString(K_SAVED_AT, "");
        c.uiLanguage = o.optString(K_UI_LANGUAGE, c.uiLanguage);
        c.subtitleColor = hexToArgb(o.optString(K_SUBTITLE_COLOR, null), c.subtitleColor);
        c.shadowColor = hexToArgb(o.optString(K_SHADOW_COLOR, null), c.shadowColor);
        c.shadowStrength = o.optInt(K_SHADOW_STRENGTH, c.shadowStrength);
        c.shadowRadius = o.optInt(K_SHADOW_RADIUS, c.shadowRadius);
        c.activeHighlight = o.optInt(K_ACTIVE_HIGHLIGHT, c.activeHighlight);
        c.activeScale = (float) o.optDouble(K_ACTIVE_SCALE, c.activeScale);
        c.inactiveBlurEnabled = o.optBoolean(K_INACTIVE_BLUR_ENABLED, c.inactiveBlurEnabled);
        c.inactiveBlurSteps = o.optInt(K_INACTIVE_BLUR_STEPS, c.inactiveBlurSteps);
        c.inactiveHighlight = o.optInt(K_INACTIVE_HIGHLIGHT, c.inactiveHighlight);
        c.inactiveScaleEnabled = o.optBoolean(K_INACTIVE_SCALE_ENABLED, c.inactiveScaleEnabled);
        c.inactiveScalePct = o.optInt(K_INACTIVE_SCALE_PCT, c.inactiveScalePct);
        c.fontWeight = o.optString(K_FONT_WEIGHT, c.fontWeight);
        c.textAlign = o.optString(K_TEXT_ALIGN, c.textAlign);
        c.lineSpacingDp = (float) o.optDouble(K_LINE_SPACING_DP, c.lineSpacingDp);
        c.wrapExtraSpacingDp = (float) o.optDouble(K_WRAP_EXTRA_SPACING_DP, c.wrapExtraSpacingDp);
        c.floatWindowColor = hexToArgb(o.optString(K_FLOAT_WINDOW_COLOR, null), c.floatWindowColor);
        c.liquidGlass = o.optBoolean(K_LIQUID_GLASS, c.liquidGlass);
        c.liquidGlassBlurPct = o.optInt(K_LIQUID_GLASS_BLUR_PCT, c.liquidGlassBlurPct);
        c.liquidGlassPanelLum = o.optInt(K_LIQUID_GLASS_PANEL_LUM, c.liquidGlassPanelLum);
        c.liquidGlassTransparency = o.optInt(K_LIQUID_GLASS_TRANSPARENCY,
                c.liquidGlassTransparency);
        c.liquidGlassBackdropLum = o.optInt(K_LIQUID_GLASS_BACKDROP_LUM,
                c.liquidGlassBackdropLum);
        c.statusbarSubtitleEnabled = o.optBoolean(K_STATUSBAR_SUBTITLE_ENABLED, c.statusbarSubtitleEnabled);
        c.keepScreenOn = o.optBoolean(K_KEEP_SCREEN_ON, c.keepScreenOn);
        c.hotReload = o.optBoolean(K_HOT_RELOAD, c.hotReload);
        c.debugLog = o.optBoolean(K_DEBUG_LOG, c.debugLog);
        c.subtitleCacheEnabled = o.optBoolean(K_SUBTITLE_CACHE_ENABLED, c.subtitleCacheEnabled);
        c.experimentalEnabled = o.optBoolean(K_EXPERIMENTAL_ENABLED, c.experimentalEnabled);
        c.fullscreenSubtitleEnabled = o.optBoolean(K_FULLSCREEN_SUBTITLE_ENABLED,
                c.fullscreenSubtitleEnabled);
        c.subtitleClickSeekEnabled = o.optBoolean(K_SUBTITLE_CLICK_SEEK_ENABLED,
                c.subtitleClickSeekEnabled);
        c.fullscreenTextAlign = o.optString(K_FULLSCREEN_TEXT_ALIGN, c.fullscreenTextAlign);
        c.subtitleFontFollowSystem = o.optBoolean(K_SUBTITLE_FONT_FOLLOW_SYSTEM,
                c.subtitleFontFollowSystem);
        c.subtitleBold = o.optBoolean(K_SUBTITLE_BOLD, c.subtitleBold);
        c.clamp();
        return c;
    }

    // ==================================================================
    // SharedPreferences（跨进程读取通道，PRD §5.3 A1）
    // ==================================================================

    /** 把所有键平铺写入 SharedPreferences（hook 侧经 getRemotePreferences 读的就是这份）。 */
    public void writeTo(SharedPreferences.Editor e) {
        e.putInt(K_SCHEMA_VERSION, SCHEMA_VERSION);
        e.putString(K_SAVED_AT, savedAt == null ? "" : savedAt);
        e.putString(K_UI_LANGUAGE, uiLanguage);
        e.putInt(K_SUBTITLE_COLOR, subtitleColor);
        e.putInt(K_SHADOW_COLOR, shadowColor);
        e.putInt(K_SHADOW_STRENGTH, shadowStrength);
        e.putInt(K_SHADOW_RADIUS, shadowRadius);
        e.putInt(K_ACTIVE_HIGHLIGHT, activeHighlight);
        e.putFloat(K_ACTIVE_SCALE, activeScale);
        e.putBoolean(K_INACTIVE_BLUR_ENABLED, inactiveBlurEnabled);
        e.putInt(K_INACTIVE_BLUR_STEPS, inactiveBlurSteps);
        e.putInt(K_INACTIVE_HIGHLIGHT, inactiveHighlight);
        e.putBoolean(K_INACTIVE_SCALE_ENABLED, inactiveScaleEnabled);
        e.putInt(K_INACTIVE_SCALE_PCT, inactiveScalePct);
        e.putString(K_FONT_WEIGHT, fontWeight);
        e.putString(K_TEXT_ALIGN, textAlign);
        e.putFloat(K_LINE_SPACING_DP, lineSpacingDp);
        e.putFloat(K_WRAP_EXTRA_SPACING_DP, wrapExtraSpacingDp);
        e.putInt(K_FLOAT_WINDOW_COLOR, floatWindowColor);
        e.putBoolean(K_LIQUID_GLASS, liquidGlass);
        e.putInt(K_LIQUID_GLASS_BLUR_PCT, liquidGlassBlurPct);
        e.putInt(K_LIQUID_GLASS_PANEL_LUM, liquidGlassPanelLum);
        e.putInt(K_LIQUID_GLASS_TRANSPARENCY, liquidGlassTransparency);
        e.putInt(K_LIQUID_GLASS_BACKDROP_LUM, liquidGlassBackdropLum);
        e.putBoolean(K_STATUSBAR_SUBTITLE_ENABLED, statusbarSubtitleEnabled);
        e.putBoolean(K_KEEP_SCREEN_ON, keepScreenOn);
        e.putBoolean(K_HOT_RELOAD, hotReload);
        e.putBoolean(K_DEBUG_LOG, debugLog);
        e.putBoolean(K_SUBTITLE_CACHE_ENABLED, subtitleCacheEnabled);
        e.putBoolean(K_EXPERIMENTAL_ENABLED, experimentalEnabled);
        e.putBoolean(K_FULLSCREEN_SUBTITLE_ENABLED, fullscreenSubtitleEnabled);
        e.putBoolean(K_SUBTITLE_CLICK_SEEK_ENABLED, subtitleClickSeekEnabled);
        e.putString(K_FULLSCREEN_TEXT_ALIGN, fullscreenTextAlign);
        e.putBoolean(K_SUBTITLE_FONT_FOLLOW_SYSTEM, subtitleFontFollowSystem);
        e.putBoolean(K_SUBTITLE_BOLD, subtitleBold);
    }

    /** 从 SharedPreferences 读；未写过的键（{@code contains == false}）保留默认值。 */
    public static SubtitleConfig fromPrefs(SharedPreferences p) {
        SubtitleConfig c = new SubtitleConfig();
        if (p == null) {
            return c;
        }
        c.schemaVersion = p.getInt(K_SCHEMA_VERSION, c.schemaVersion);
        c.savedAt = p.getString(K_SAVED_AT, c.savedAt);
        c.uiLanguage = p.getString(K_UI_LANGUAGE, c.uiLanguage);
        c.subtitleColor = p.getInt(K_SUBTITLE_COLOR, c.subtitleColor);
        c.shadowColor = p.getInt(K_SHADOW_COLOR, c.shadowColor);
        c.shadowStrength = p.getInt(K_SHADOW_STRENGTH, c.shadowStrength);
        c.shadowRadius = p.getInt(K_SHADOW_RADIUS, c.shadowRadius);
        c.activeHighlight = p.getInt(K_ACTIVE_HIGHLIGHT, c.activeHighlight);
        c.activeScale = p.getFloat(K_ACTIVE_SCALE, c.activeScale);
        c.inactiveBlurEnabled = p.getBoolean(K_INACTIVE_BLUR_ENABLED, c.inactiveBlurEnabled);
        c.inactiveBlurSteps = p.getInt(K_INACTIVE_BLUR_STEPS, c.inactiveBlurSteps);
        c.inactiveHighlight = p.getInt(K_INACTIVE_HIGHLIGHT, c.inactiveHighlight);
        c.inactiveScaleEnabled = p.getBoolean(K_INACTIVE_SCALE_ENABLED, c.inactiveScaleEnabled);
        c.inactiveScalePct = p.getInt(K_INACTIVE_SCALE_PCT, c.inactiveScalePct);
        c.fontWeight = p.getString(K_FONT_WEIGHT, c.fontWeight);
        c.textAlign = p.getString(K_TEXT_ALIGN, c.textAlign);
        c.lineSpacingDp = p.getFloat(K_LINE_SPACING_DP, c.lineSpacingDp);
        c.wrapExtraSpacingDp = p.getFloat(K_WRAP_EXTRA_SPACING_DP, c.wrapExtraSpacingDp);
        c.floatWindowColor = p.getInt(K_FLOAT_WINDOW_COLOR, c.floatWindowColor);
        c.liquidGlass = p.getBoolean(K_LIQUID_GLASS, c.liquidGlass);
        c.liquidGlassBlurPct = p.getInt(K_LIQUID_GLASS_BLUR_PCT, c.liquidGlassBlurPct);
        c.liquidGlassPanelLum = p.getInt(K_LIQUID_GLASS_PANEL_LUM, c.liquidGlassPanelLum);
        c.liquidGlassTransparency = p.getInt(K_LIQUID_GLASS_TRANSPARENCY,
                c.liquidGlassTransparency);
        c.liquidGlassBackdropLum = p.getInt(K_LIQUID_GLASS_BACKDROP_LUM,
                c.liquidGlassBackdropLum);
        c.statusbarSubtitleEnabled = p.getBoolean(K_STATUSBAR_SUBTITLE_ENABLED, c.statusbarSubtitleEnabled);
        c.keepScreenOn = p.getBoolean(K_KEEP_SCREEN_ON, c.keepScreenOn);
        c.hotReload = p.getBoolean(K_HOT_RELOAD, c.hotReload);
        c.debugLog = p.getBoolean(K_DEBUG_LOG, c.debugLog);
        c.subtitleCacheEnabled = p.getBoolean(K_SUBTITLE_CACHE_ENABLED, c.subtitleCacheEnabled);
        c.experimentalEnabled = p.getBoolean(K_EXPERIMENTAL_ENABLED, c.experimentalEnabled);
        c.fullscreenSubtitleEnabled = p.getBoolean(K_FULLSCREEN_SUBTITLE_ENABLED,
                c.fullscreenSubtitleEnabled);
        c.subtitleClickSeekEnabled = p.getBoolean(K_SUBTITLE_CLICK_SEEK_ENABLED,
                c.subtitleClickSeekEnabled);
        c.fullscreenTextAlign = p.getString(K_FULLSCREEN_TEXT_ALIGN, c.fullscreenTextAlign);
        c.subtitleFontFollowSystem = p.getBoolean(K_SUBTITLE_FONT_FOLLOW_SYSTEM,
                c.subtitleFontFollowSystem);
        c.subtitleBold = p.getBoolean(K_SUBTITLE_BOLD, c.subtitleBold);
        c.clamp();
        return c;
    }

    // ==================================================================
    // 工具
    // ==================================================================

    /** 当前时间的 ISO 8601 字符串（用于 {@code saved_at}）。 */
    public static String nowIso8601() {
        try {
            return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ROOT).format(new Date());
        } catch (Throwable t) {
            return String.valueOf(System.currentTimeMillis());
        }
    }

    /** ARGB int → {@code #AARRGGBB}（PRD §十 用 {@code #FFFFFFFF} 这种写法）。 */
    public static String argbToHex(int argb) {
        return String.format(Locale.ROOT, "#%08X", argb);
    }

    /**
     * {@code #RRGGBB} / {@code #AARRGGBB} → ARGB int；解析失败返回 {@code fallback}。
     * 与设置页取色面板的 HEX 输入共用同一套口径（PRD §FR-04）。
     */
    public static int hexToArgb(String hex, int fallback) {
        if (hex == null) {
            return fallback;
        }
        String s = hex.trim();
        if (s.startsWith("#")) {
            s = s.substring(1);
        }
        try {
            if (s.length() == 6) {
                return 0xFF000000 | (int) Long.parseLong(s, 16);
            }
            if (s.length() == 8) {
                return (int) Long.parseLong(s, 16);
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static double round1(float v) {
        return Math.round(v * 10d) / 10d;
    }

    /** 一行日志摘要（排查「hook 侧到底读到哪份配置」时看它）。 */
    public String summary() {
        return "lang=" + uiLanguage
                + " color=" + argbToHex(subtitleColor)
                + " shadow=" + argbToHex(shadowColor) + "/" + shadowStrength + "%/" + shadowRadius + "%"
                + " highlight=" + activeHighlight + "% scale=" + round1(activeScale)
                + " inactive[blur=" + (inactiveBlurEnabled ? inactiveBlurSteps : "off")
                + ", alpha=" + inactiveHighlight + "%"
                + ", scale=" + (inactiveScaleEnabled ? ("x" + round1(inactiveScalePct / 100f)) : "off")
                + "]"
                + " weight=" + fontWeight + " align=" + textAlign
                + " spacing=" + round1(lineSpacingDp) + "/" + round1(wrapExtraSpacingDp)
                + " floatWindow=" + argbToHex(floatWindowColor)
                + " liquidGlass=" + liquidGlass + "/" + liquidGlassBlurPct + "%"
                + " lum=" + liquidGlassPanelLum + " transp=" + liquidGlassTransparency
                + " bdLum=" + liquidGlassBackdropLum
                + " debugLog=" + debugLog
                + " subtitleCache=" + subtitleCacheEnabled
                // 【code 1044】新字段插在 experimental **之前**：历史验证脚本把
                //   `+ " experimental=" + experimentalEnabled;` 当作「配置键七处同步」的锚，
                //   它带行尾分号 ⇒ 任何追加都只能接在这行前面，否则那条锚会静默失效。
                + " fontFollowSystem=" + subtitleFontFollowSystem
                + " bold=" + subtitleBold
                + " fullscreen=" + fullscreenSubtitleEnabled
                + " clickSeek=" + subtitleClickSeekEnabled
                + "/" + fullscreenTextAlign
                + " experimental=" + experimentalEnabled;
    }

    @Override
    public String toString() {
        return "SubtitleConfig{" + summary() + "}";
    }
}
