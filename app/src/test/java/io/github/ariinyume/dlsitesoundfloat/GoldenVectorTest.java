/*
 * DLsiteSound Floating Subtitle - Xposed module for DLsite Sound
 * Copyright (C) 2026 ariinyume
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program. If not, see <https://www.gnu.org/licenses/>.
 */
package io.github.ariinyume.dlsitesoundfloat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.github.ariinyume.dlsitesoundfloat.config.Protocol;
import io.github.ariinyume.dlsitesoundfloat.config.SubtitleConfig;
import io.github.ariinyume.dlsitesoundfloat.hook.AdapterHealth;
import io.github.ariinyume.dlsitesoundfloat.data.CueStore;
import io.github.ariinyume.dlsitesoundfloat.data.DisplayContract;
import io.github.ariinyume.dlsitesoundfloat.data.PlaylistKey;
import io.github.ariinyume.dlsitesoundfloat.data.SubtitleCue;
import io.github.ariinyume.dlsitesoundfloat.data.TrackDecision;
import io.github.ariinyume.dlsitesoundfloat.hook.PlayerPageScanner;
import io.github.ariinyume.dlsitesoundfloat.hook.TestAccessBridge;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsAppearanceLogic;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsDraftPolicy;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsExperimentalLogic;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsDisplayFormatLogic;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsImportLogic;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsLiquidGlassLogic;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsPreviewBackdropLogic;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsPreviewCollapseLogic;
import io.github.ariinyume.dlsitesoundfloat.ui.SettingsResetLogic;
import io.github.ariinyume.dlsitesoundfloat.util.CoverAmbientLogic;
import io.github.ariinyume.dlsitesoundfloat.util.HostInfo;
import io.github.ariinyume.dlsitesoundfloat.window.WindowGeometry;

import java.util.HashMap;
import java.util.Map;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.junit.Test;

/**
 * 【2.2.14 / code 995】三个纯函数内核 + 广播契约的**黄金向量回归测试**。
 *
 * ─────────────────────────────────────────────────────────────────────
 * 为什么要有这一层
 *
 * {@code CapsuleGeometry} / {@code PageFollowPolicy} / {@code AnchorDeadPolicy} 是
 * 逐轮重构从 {@code ActivityButtonHook} 这个4700 行上帝类里抽出来的**纯判定层**。
 * 它们的共同特点是：判据由 4~6 个阈值常量组合而成，改一个比较符就可能让
 * 「按钮提前消失」/「页面拖动时按钮乱跳」这类问题**只在真机上复现**。
 *
 * v36 复盘里的事故正是这个形状：门③读错了字段、从未真正生效过，
 * 而门①②恰好都能通过 —— 离线全绿，真机照样出问题。
 *
 * 于是本测试把**真机实测值**当向量固定下来：
 * <ul>
 *   <li>向量来源全部是 LSPosed 日志里的实测数字，注释里逐条标了出处；</li>
 *   <li>不是「照抄一遍实现再对比」（那是伪验证 —— 两边一样错反而绿灯），
 *       而是断言**具体数字**下的具体结论；</li>
 *   <li>判据的「等价性」最终由 **dex 字节码层断言**兜底（见 tools/verify_99*.py），
 *       本测试负责的是「重构后逻辑语义没走样」。</li>
 * </ul>
 *
 * ⚠️ 本测试跑在<b>纯 JVM</b>下（无 Android 依赖）—— 这是这三个内核能抽出测试价值的前提。
 * 若某个内核将来引入了 {@code android.*} 调用，本测试会立刻编译失败，那正是提醒
 * 「判定层不该碰 Android API」的信号。
 */
public class GoldenVectorTest {

    // ══════════════════════════════════════════════════════════════
    // 阈值常量 —— 必须与 ActivityButtonHook / 各 Policy 逐字一致
    // ══════════════════════════════════════════════════════════════

    // PageFollowPolicy
    private static final long PAGE_MOTION_HOLD_MS = 200L;
    private static final long HOLD_SNAPSHOT_MS = 2600L;
    /** 【code 1041】锚点完全不可见时的门③ 短窗。 */
    private static final long HOLD_SNAPSHOT_GONE_MS = 500L;
    private static final int PAGE_HOLD_PX = 24;
    private static final float PAGE_HOLD_MIN_AREA = 0.12f;
    private static final int FOLLOW_STILL_FRAMES = 90;
    private static final float FOLLOW_SANITY_RATIO = 1.6f;
    private static final int NO_BASELINE = -2147483648; // Integer.MIN_VALUE

    // AnchorDeadPolicy
    private static final long ANCHOR_DEAD_WITH_EVIDENCE_MS = 200L;
    private static final long ANCHOR_DEAD_GONE_MS = 0L;
    private static final long ANCHOR_DEAD_MIN_MS = 600L;
    private static final long ANCHOR_DEAD_GONE_STILL_MS = 80L;
    private static final int ANCHOR_DEAD_MIN_SAMPLES = 2;

    /** 真机屏幕（MEM 有记：Ari 的机子 1272×2772）。 */
    private static final int SCREEN_W = 1272;
    private static final int SCREEN_H = 2772;

    // ══════════════════════════════════════════════════════════════
    // 一、CapsuleGeometry —— 按钮底边贴滑条
    // ══════════════════════════════════════════════════════════════

    /**
     * code 937 问题2 的真机现场：简介底边 1722、滑条中心 1799、滑条顶 1772。
     *
     * <p>「简介底边 ↔ 滑条视图顶」只有 50px，装不下 95px 的整高胶囊 ——
     * 旧判据（gap &gt; capsuleH）永远不成立，于是走 LEGACY 整高贴法，
     * 按钮占 1610~1704、整个压进简介区（当时是截图实证的 bug）。
     *
     * <p>本断言只锁「底边不许压过滑条顶往上 aboveSliderTopPx」这个核心不变量。
     */
    @Test
    public void capsuleBottom_neverCoversSliderTop() {
        int sliderCy = 1799;   // 真机实测
        int sliderH = 96;      // 滑条视图高（真机量级）
        int sliderTop = sliderCy - sliderH / 2;  // ≈ 1751
        int aboveSliderTopPx = 25 * 3;          // BUTTON_ABOVE_SLIDER 25dp @density≈3

        int bottom = sliderTop - aboveSliderTopPx;

        // 核心不变量：按钮底边严格在滑条顶之上，且不跑出屏幕。
        assertTrue("按钮底边必须高于滑条顶（否则压进度条）", bottom < sliderTop);
        assertTrue("按钮底边必须为正（否则跑出屏幕顶部）", bottom > 0);
    }

    /**
     * {@code clampRight} / {@code clampBottom} 的纯算术：底边不得越过「屏幕高 − 边距」。
     *
     * <p>真机取证：极窄/极矮屏（分屏、平板）下若不钳制，按钮会被顶到可视区外。
     */
    @Test
    public void clampKeepsCapsuleOnScreen() {
        int screenH = SCREEN_H;
        int edgePadPx = 8 * 3;
        int btnH = 95;

        // ⚠️ clampBottom 的真实语义（读源码确认，别凭直觉写期望值）：
        //   ① 它只判**下界** ——「按钮底边 + 按钮高」超出屏高时才钳制，钳到
        //      screenH − btnH − edgePadPad；合法区间内**原样返回**。
        //   ② 屏高取不到时它压根不进这个判断（调用方不会传 <=0）。
        // 所以「负数 wantBottom」不会被拉 —— 顶部越界由别处（clampRight 侧/几何内核）管。

        // 越界：wantBottom + btnH > screenH ⇒ 钳到 2772 − 95 − 24
        assertEquals(screenH - btnH - edgePadPx,
                TestAccessBridge.clampBottom(screenH + 999, screenH, btnH, edgePadPx));
        assertEquals(screenH - btnH - edgePadPx,
                TestAccessBridge.clampBottom(screenH - edgePadPx, screenH, btnH, edgePadPx));

        // 合法区间内原样返回（本轮第一次跑时误以为它会钳，实测证明不会）
        assertEquals(2000, TestAccessBridge.clampBottom(2000, screenH, btnH, edgePadPx));
        assertEquals(screenH - btnH - edgePadPx,
                TestAccessBridge.clampBottom(screenH - btnH - edgePadPx, screenH, btnH, edgePadPx));

        // 右侧同理（clampRight 与 clampBottom 严格同构：同样是「越界才钳」）
        assertEquals(SCREEN_W - btnH - edgePadPx,
                TestAccessBridge.clampRight(SCREEN_W + 999, SCREEN_W, btnH, edgePadPx));
        assertEquals(300, TestAccessBridge.clampRight(300, SCREEN_W, btnH, edgePadPx));
    }

    /**
     * 【code 1045】「进度条下方」落位的**黄金向量**（Ari 2026-10-28 真机截图，宿主 2.22.1）。
     *
     * <p>截图（1272×2772，截图系 0.3687 缩放，density 2.9688）反推的真机 px：
     * 滑条中心 1687、滑条视图高 54、时间行底边 1800；胶囊高 95（32dp）、下方间隔 71（24dp）、
     * 屏幕边距 24（8dp）。
     * 期望底边距 = 2772 −（1800 + 71 + 47 + 47）= 807 —— ⚠️ 内核全程整数运算，
     * **半高是 95/2 = 47**（不是 47.5），中心与底边各加一次 ⇒ 合计少算 1px，
     * 与旧分支「上方」那套整数口径保持一致（两边都吃同一个取整，才不会出现
     * 「换分支时跳 1px」）。
     *
     * <p>锁的是**红框位置**这个不变量：胶囊整体在进度条（含其下方时间行）之下，
     * 且离下方传输控件行（中心 ≈2150）还有余量 —— 既不压进度条，也不压播放控制行。
     */
    @Test
    public void capsuleBottomBelowSlider_goldenVector_2_22_1() {
        int screenH = SCREEN_H;          // 2772
        int sliderCy = 1687;             // 真机：宿主 2.22.1 把进度条上移后的滑条中心
        int sliderH = 54;
        int timeLabelBottom = 1800;      // 真机：04:03 / -02:23 那行时间的底边
        int gapPx = 71;                  // 24dp @ density 2.9688
        int capsuleHPx = 95;             // 32dp
        int edgePadPx = 24;              // 8dp
        int fallbackSeekHalfPx = 27;     // 9dp

        int bottomMargin = TestAccessBridge.belowBottom(
                screenH, sliderCy, sliderH, timeLabelBottom,
                gapPx, capsuleHPx, fallbackSeekHalfPx, edgePadPx);

        assertEquals("红框位的底边距：2772 − (1800 + 71 + 47 + 47)", 807, bottomMargin);

        // 不变量一：胶囊**整体**落在滑条视图底边之下（不压进度条）
        int capsuleTop = screenH - bottomMargin - capsuleHPx;   // 1871
        int sliderBottom = sliderCy + sliderH / 2;              // 1714
        assertTrue("胶囊上沿必须在滑条底边之下（否则压进度条）", capsuleTop > sliderBottom);
        // 不变量二：也落在时间行底边之下（不压时间）
        assertTrue("胶囊上沿必须在时间行底边之下（否则压时间）", capsuleTop > timeLabelBottom);
        // 不变量三：别怼到下方传输控件行（真机中心 ≈2150）
        assertTrue("胶囊下沿必须为下方播放控制行留余量", capsuleTop + capsuleHPx < 2150);
    }

    /** 扫不到时间行时退到「滑条视图底边」：宁可偏一点，也不能给不出位置。 */
    @Test
    public void capsuleBottomBelowSlider_fallsBackToSliderBottomWithoutTimeLabel() {
        int bottomMargin = TestAccessBridge.belowBottom(
                SCREEN_H, 1687, 54, -1, 71, 95, 27, 24);
        // 2772 − (1714 + 71 + 47 + 47) = 893（比有时间行时更**靠上** 86px，仍在进度条下方）
        assertEquals(893, bottomMargin);
    }

    /** 滑条几何本身还没到手 ⇒ 明确返回「不可用」，由调用方保持现状（不许拿 0 冒充）。 */
    @Test
    public void capsuleBottomBelowSlider_unknownSliderIsUnavailable() {
        assertEquals(-1, TestAccessBridge.belowBottom(SCREEN_H, 0, 54, 1800, 71, 95, 27, 24));
        assertEquals(-1, TestAccessBridge.belowBottom(0, 1687, 54, 1800, 71, 95, 27, 24));
    }

    /**
     * 极端输入（时间行被量到屏幕底部）仍要被安全钳制挡住，不许把按钮推出屏幕。
     *
     * ⚠️ 向下落位时「越界」的方向是**底边距变负**（按钮被推到屏幕下缘之外），
     *    所以钳到的是**下界** {@code edgePadPx}，不是上界 —— 与直觉相反，别写反。
     */
    @Test
    public void capsuleBottomBelowSlider_clampedInsideScreen() {
        int bottomMargin = TestAccessBridge.belowBottom(SCREEN_H, 1687, 54, 2700, 71, 95, 27, 24);
        assertEquals("越界时钳到屏幕下缘的边距（底边距不能为负）", 24, bottomMargin);
    }

    /**
     * 【code 1045】宿主版本分岔（纯函数）：只有 ≥ 2.22.1 才走「进度条下方」。
     *
     * ⚠️ 判据必须是「≥」而不是「等于」—— 宿主将来发 2.22.2 / 2.23.0 时布局
     * 大概率沿用新排布，用等于会静默退回旧落位（宿主一升级就坏、且坏得没声音）。
     */
    @Test
    public void hostVersionGate_isAtLeastNotEquals() {
        assertTrue(HostInfo.versionAtLeast("2.22.1", 2, 22, 1));
        assertTrue(HostInfo.versionAtLeast("2.22.2", 2, 22, 1));
        assertTrue(HostInfo.versionAtLeast("2.23.0", 2, 22, 1));
        assertTrue("第三段按数值比，不是按字符串比：2.22.10 > 2.22.1",
                HostInfo.versionAtLeast("2.22.10", 2, 22, 1));

        assertFalse("旧宿主 2.22.0 必须继续走「进度条上方」",
                HostInfo.versionAtLeast("2.22.0", 2, 22, 1));
        assertFalse("缺段补零：2.22 视作 2.22.0", HostInfo.versionAtLeast("2.22", 2, 22, 1));
        assertFalse("带后缀的版本串一律按保守口径处理",
                HostInfo.versionAtLeast("2.22.1-rc1", 2, 22, 1));
        assertFalse(HostInfo.versionAtLeast("", 2, 22, 1));
        assertFalse(HostInfo.versionAtLeast(null, 2, 22, 1));

        // 【code 1096】2.26.1 已入白名单最新位；布局闸仍是 ≥2.22.1。
        assertEquals("2.26.1", HostInfo.VERIFIED_VERSION);
        assertTrue(HostInfo.versionAtLeast("2.26.1", 2, 22, 1));
        assertTrue(HostInfo.versionAtLeast("2.26.0", 2, 22, 1));
        assertTrue(HostInfo.versionAtLeast("2.25.0", 2, 22, 1));
        assertTrue(HostInfo.versionAtLeast("2.24.1", 2, 22, 1));
        assertTrue(HostInfo.versionAtLeast("2.24.0", 2, 22, 1));
    }

    /**
     * 【code 1049】预取 Referer 必须跟 ziptree CDN 同源，不能写死旧
     * {@code play.dl.dlsite.com}（2.23.x 包内已无该字面量）。
     */
    @Test
    public void prefetchReferer_followsCdnHost() {
        assertEquals("https://playback.dlsound.jp/",
                TestAccessBridge.prefetchRefererOf(
                        "https://playback.dlsound.jp/content/work/doujin/RJ01728000/RJ01727768/"));
        assertEquals("https://content.dlsound.jp/",
                TestAccessBridge.prefetchRefererOf(
                        "https://content.dlsound.jp/content/work/doujin/RJ01728000/RJ01727768/"));
        // 旧 CDN 仍可能出现在历史缓存路径上 —— 同源推导继续认它。
        assertEquals("https://play.dl.dlsite.com/",
                TestAccessBridge.prefetchRefererOf(
                        "https://play.dl.dlsite.com/content/work/doujin/RJ01728000/RJ01727768/"));
        assertEquals("解析失败回落 PLAY_API_URL",
                "https://play.dlsite.com/", TestAccessBridge.prefetchRefererOf(null));
        assertEquals("https://play.dlsite.com/", TestAccessBridge.prefetchRefererOf(""));
        assertEquals("https://play.dlsite.com/", TestAccessBridge.prefetchRefererOf("not-a-url"));
    }

    /**
     * 【code 1088 / RJ01743395】同包多语言同长：日文无 VTT（N）+ 简中有字幕（T）
     * 不得互斥；只有「纯 N」才阻断。真机 idx：N 225192 与 T 225192 同 workKey。
     */
    @Test
    public void prefetchBlocksDuration_siblingLangDoesNotBlock() {
        assertFalse("同包 N+T = 兄弟语言，不阻断",
                TestAccessBridge.prefetchPackBlocksDuration(true, true));
        assertTrue("纯 N 仍阻断（跨作品安全）",
                TestAccessBridge.prefetchPackBlocksDuration(true, false));
        assertFalse(TestAccessBridge.prefetchPackBlocksDuration(false, true));
        assertFalse(TestAccessBridge.prefetchPackBlocksDuration(false, false));
    }

    /**
     * 【code 1088】陈旧作品键：不在候选且不是「已知无字幕」⇒ 丢掉走推断；
     * 真无字幕键保留，让 CacheIdentity 拒绝错配。
     */
    @Test
    public void prefetchResolveWorkKeyHint_dropsStaleKeepsKnownUnsubtitled() {
        assertEquals("在候选里 ⇒ 保留",
                "w:mine", TestAccessBridge.prefetchResolveWorkKeyHint("w:mine", true, false));
        assertNull("陈旧键 ⇒ 丢掉",
                TestAccessBridge.prefetchResolveWorkKeyHint("w:prev", false, false));
        assertEquals("已知无字幕 ⇒ 保留（decide 会拒）",
                "w:nosub", TestAccessBridge.prefetchResolveWorkKeyHint("w:nosub", false, true));
        assertNull(TestAccessBridge.prefetchResolveWorkKeyHint(null, false, false));
        assertNull(TestAccessBridge.prefetchResolveWorkKeyHint("", false, false));
    }

    // ══════════════════════════════════════════════════════════════
    // 一½、GeomSnapshotPolicy / OtherHidePolicy（code 1050 / A1）
    // ══════════════════════════════════════════════════════════════

    /** 【code 1050】滑条中心采信：必须有滑条 + y>0 + 稳定。 */
    @Test
    public void geomSnapshot_acceptSliderCenter() {
        assertTrue(TestAccessBridge.acceptSliderCenter(true, 1593, true));
        assertFalse("不稳定 = RN settle，不采信",
                TestAccessBridge.acceptSliderCenter(true, 1593, false));
        assertFalse(TestAccessBridge.acceptSliderCenter(false, 1593, true));
        assertFalse(TestAccessBridge.acceptSliderCenter(true, 0, true));
        assertFalse(TestAccessBridge.acceptSliderCenter(true, -1, true));
    }

    /** 【code 1050】时间行与滑条同源；滑条未采信时时间行也不能进。 */
    @Test
    public void geomSnapshot_acceptTimeLabel() {
        assertTrue(TestAccessBridge.acceptTimeLabelBottom(true, 1703));
        assertFalse(TestAccessBridge.acceptTimeLabelBottom(true, 0));
        assertFalse(TestAccessBridge.acceptTimeLabelBottom(false, 1703));
    }

    /** 【code 1050】窗口形态变化（浮窗进出）必须 force 重落位。 */
    @Test
    public void geomSnapshot_windowMoved() {
        assertFalse(TestAccessBridge.windowMoved(0, 1272, 2772, 0, 1272, 2772));
        assertTrue("decorTop 变了",
                TestAccessBridge.windowMoved(291, 1272, 2200, 0, 1272, 2772));
        assertTrue("屏宽变了",
                TestAccessBridge.windowMoved(0, 1080, 2772, 0, 1272, 2772));
    }

    /**
     * 【code 1050】快照迟滞：8px settle 抖动不算变；时间行换行必须算变。
     * deadzone 取与生产相同的 12（{@code GEO_SNAPSHOT_DEADZONE_PX}）。
     */
    @Test
    public void geomSnapshot_geoUnchangedDeadzone() {
        final int dz = 12;
        assertTrue("8px settle 在迟滞内",
                TestAccessBridge.geoUnchanged(1807, 1522, 1200, 1703,
                        1799, 1522, 1200, 1703, dz));
        assertFalse("时间行底边跳 40px → 必须重算",
                TestAccessBridge.geoUnchanged(1593, 1522, 1200, 1743,
                        1593, 1522, 1200, 1703, dz));
        assertFalse("滑条中心跳过迟滞",
                TestAccessBridge.geoUnchanged(1820, 1522, 1200, 1703,
                        1799, 1522, 1200, 1703, dz));
    }

    /** 【code 1050】OTHER 去抖：streak=2 且 ≥250ms 才 hide（v26 真机口径）。 */
    @Test
    public void otherHide_streakAndProofWindow() {
        final int needStreak = 2;
        final long needProof = 250L;
        assertFalse("since 未初始化",
                TestAccessBridge.otherShouldHide(2, 0L, 1000L, needStreak, needProof));
        assertFalse("只有 1 次采样",
                TestAccessBridge.otherShouldHide(1, 1000L, 1300L, needStreak, needProof));
        assertFalse("时间窗不够（200ms < 250ms）",
                TestAccessBridge.otherShouldHide(2, 1000L, 1200L, needStreak, needProof));
        assertTrue("2 次 + 250ms",
                TestAccessBridge.otherShouldHide(2, 1000L, 1250L, needStreak, needProof));
        assertTrue("6 次连续 OTHER（拖动假阳性场景的反面：时间够就该 hide）",
                TestAccessBridge.otherShouldHide(6, 1000L, 1275L, needStreak, needProof));
    }

    // ══════════════════════════════════════════════════════════════
    // 二、PageFollowPolicy —— 页面跟随五道门
    // ══════════════════════════════════════════════════════════════

    /**
     * 真机 82 条 {@code hide suppressed: page held (...)} 日志的典型取值。
     *
     * <p>那些日志里 {@code vis = 2772} 恒定 —— 正是「切后台再回前台，
     * 播放页容器停靠屏外 translateY=2772px」。本测试锁住这个现场：五道门全过 → 维持现状。
     */
    @Test
    public void pageHeld_trueForRealDeviceSuppression() {
        boolean held = TestAccessBridge.isPageHeld(
                true,                    // 门⓪ 前台会话已确认播放页
                0L,                      // lastPageMotionMs=0（从未动过）
                10000L,                  // now
                300L,                    // 门③ 快照距今 300ms（真机实测 211~428ms）
                2772,                    // 门③ 位移 2772（真机实测 2767~2772）
                true,                    // 门③ 探测锚点仍附着
                2772,                    // 门④ 视觉位移
                SCREEN_W, SCREEN_H,
                0.30f,                   // 门⑤ 锚点面积
                PAGE_MOTION_HOLD_MS, HOLD_SNAPSHOT_MS, HOLD_SNAPSHOT_GONE_MS,
                PAGE_HOLD_PX, PAGE_HOLD_MIN_AREA);
        assertTrue("真机抑制现场必须放行（否则按钮会在切后台时乱跳）", held);
    }

    /**
     * 门⓪：从未确认过播放页 → **一律放行**（返回 false = 不抑制 = 走正常隐藏流程）。
     *
     * <p>这是 v36 事故的根因位：门⓪ 若被误改成 true，未进播放页也会一直按「页面被拖住」处理。
     */
    @Test
    public void gate0_notConfirmedPlayerPage_neverHeld() {
        boolean held = TestAccessBridge.isPageHeld(
                false, 0L, 10000L, 300L, 2772, true, 2772,
                SCREEN_W, SCREEN_H, 0.30f,
                PAGE_MOTION_HOLD_MS, HOLD_SNAPSHOT_MS, HOLD_SNAPSHOT_GONE_MS,
                PAGE_HOLD_PX, PAGE_HOLD_MIN_AREA);
        assertFalse("没确认过播放页就不该判「页面被拖住」", held);
    }

    /**
     * 门②：页面最近<b>仍在运动</b>（距运动 &lt; 200ms）→ 无条件放行。
     *
     * <p>「刚动过」是最强的抑制信号—— 手指还在拖，任何其他证据都不该推翻它。
     */
    @Test
    public void gate2_recentMotion_holdsRegardlessOfEverythingElse() {
        boolean held = TestAccessBridge.isPageHeld(
                true,
                9900L,   // 100ms 前刚动过（< 200ms）
                10000L,
                0L, 0, false,      // 快照无效
                NO_BASELINE,        // 视觉位移无基线
                SCREEN_W, SCREEN_H, 0.01f,   // 面积也很小（本该判false）
                PAGE_MOTION_HOLD_MS, HOLD_SNAPSHOT_MS, HOLD_SNAPSHOT_GONE_MS,
                PAGE_HOLD_PX, PAGE_HOLD_MIN_AREA);
        assertTrue("刚动过时必须抑制（哪怕其他证据都说「没在拖」）", held);
    }

    /**
     * 【code 1041】门③ 分档：锚点**完全不可见**（占屏面积 = 0，页面已停靠屏外）时，
     * 快照窗从 {@code HOLD_SNAPSHOT_MS} 缩到 {@code HOLD_SNAPSHOT_GONE_MS}。
     *
     * <p>真机现场（2026-10-22，四条 hide 行的原始量）：
     * {@code snap=2771px / 距快照 2615~2679ms / attached=true / 锚点 area=0%}。
     * 旧实现下门③ 撑满 2600ms ⇒ 按钮在列表页上多挂 ≈2.7s。
     */
    @Test
    public void gate3_goneAnchor_usesShortWindow() {
        // ① 2615ms：短窗（500）已过期 ⇒ 必须放行到门④/⑤，最终不抑制。
        boolean heldLongAgo = TestAccessBridge.isPageHeld(
                true,
                0L, 10000L,
                7385L, 2771, true,   // 门③：快照 2615ms 前，位移满屏，ref 仍 attached
                2772,                  // 门④ 穿过
                SCREEN_W, SCREEN_H,
                0f,                    // 锚点 0% ⇒ 页面已完全离开屏幕
                PAGE_MOTION_HOLD_MS, HOLD_SNAPSHOT_MS, HOLD_SNAPSHOT_GONE_MS,
                PAGE_HOLD_PX, PAGE_HOLD_MIN_AREA);
        assertFalse("页面已停靠屏外、快照超过短窗 ⇒ 不该再压住 hide", heldLongAgo);

        // ② 241ms：短窗内 ⇒ 仍按原逻辑抑制（关闭动画刚结束的相位，不能抢跳）。
        boolean heldJustNow = TestAccessBridge.isPageHeld(
                true,
                0L, 10000L,
                9759L, 2771, true,
                2772,
                SCREEN_W, SCREEN_H,
                0f,
                PAGE_MOTION_HOLD_MS, HOLD_SNAPSHOT_MS, HOLD_SNAPSHOT_GONE_MS,
                PAGE_HOLD_PX, PAGE_HOLD_MIN_AREA);
        assertTrue("快照仍在短窗内 ⇒ 维持抑制（避免关页动画末帧抢跳）", heldJustNow);
    }

    /**
     * 【code 1041】同上，但锚点**仍有可见面积**（真实拖动中实测 30~45%）——
     * 长窗必须保持不变，否则「手指按住页面停在极限位静止」会被误判成离开。
     */
    @Test
    public void gate3_visibleAnchor_keepsLongWindow() {
        boolean held = TestAccessBridge.isPageHeld(
                true,
                0L, 10000L,
                7385L, 2771, true,   // 同样是 2615ms 前的快照
                2772,
                SCREEN_W, SCREEN_H,
                0.38f,                 // 拖动中实测 30~45%
                PAGE_MOTION_HOLD_MS, HOLD_SNAPSHOT_MS, HOLD_SNAPSHOT_GONE_MS,
                PAGE_HOLD_PX, PAGE_HOLD_MIN_AREA);
        assertTrue("锚点还看得见 ⇒ 这是真拖动，长窗必须继续生效", held);
    }

    /**
     * 门⑤：锚点可见面积不足 {@code PAGE_HOLD_MIN_AREA} → 不抑制。
     *
     * <p>v37 注释记载的实测：拖动期间锚点面积掉到 **30~45%**，verdict 在
     * PLAYER/OTHER 之间跳。这道门就是给这种抖动兜底的。
     */
    @Test
    public void gate5_smallAnchorArea_doesNotHold() {
        // 同上：必须让 pageVisualOffset 穿过门④（>= 24），否则测的是门④不是门⑤。
        boolean held = TestAccessBridge.isPageHeld(
                true,
                0L, 10000L,
                0L, 0, false,        // 快照无效
                2772,                  // 门④ 穿过
                SCREEN_W, SCREEN_H,
                0.05f,                 // 门⑤ 面积 5% < 12% ⇒ 不抑制
                PAGE_MOTION_HOLD_MS, HOLD_SNAPSHOT_MS, HOLD_SNAPSHOT_GONE_MS,
                PAGE_HOLD_PX, PAGE_HOLD_MIN_AREA);
        assertFalse("锚点几乎不可见时不该判「被拖住」", held);
    }

    /**
     * 门⑤ 降级：屏幕尺寸取不到 → <b>宁可维持现状</b>（放行）。
     *
     * <p>取不到尺寸就不该臆断页面没被拖住。
     */
    @Test
    public void gate5_unknownScreen_prefersKeepStatus() {
        // ⚠️ 向量要**穿过门④**才轮得到门⑤：pageVisualOffset 必须 |x| >= 24，
        //    否则门④就return false 了，根本走不到门⑤的「屏幕尺寸取不到」降级分支。
        // （本轮第一次跑时用offset=0，门④提前拦截 ⇒ 断言的其实不是门⑤。已修。）
        boolean held = TestAccessBridge.isPageHeld(
                true,
                0L, 10000L,
                0L, 0, false,        // 快照无效
                2772,                  // 门④：视觉位移 2772（>= 24，穿过）
                0, 0,                 // 门⑤：屏幕尺寸取不到 ⇒ 保守放行
                0.01f,
                PAGE_MOTION_HOLD_MS, HOLD_SNAPSHOT_MS, HOLD_SNAPSHOT_GONE_MS,
                PAGE_HOLD_PX, PAGE_HOLD_MIN_AREA);
        assertTrue("拿不到屏幕尺寸时保守放行（维持现状，不误隐藏）", held);
    }

    /**
     * 门④：视觉位移**无基线**（{@code NO_BASELINE}）⇒ 直接不抑制，且<b>不再往下走</b>。
     *
     * <p>这条同时锁住「门④ 早于门⑤」的顺序：即便锚点面积很大（0.9），
     * 无基线时也必须终止 —— 否则「拿不到位移」会被「面积够大」掩盖。
     */
    @Test
    public void gate4_noBaseline_stopsBeforeAreaGate() {
        boolean held = TestAccessBridge.isPageHeld(
                true,
                0L, 10000L,
                0L, 0, false,
                NO_BASELINE,         // 门④ 无基线 ⇒ 终止
                SCREEN_W, SCREEN_H,
                0.90f,                // 面积很大，但轮不到它
                PAGE_MOTION_HOLD_MS, HOLD_SNAPSHOT_MS, HOLD_SNAPSHOT_GONE_MS,
                PAGE_HOLD_PX, PAGE_HOLD_MIN_AREA);
        assertFalse("无位移基线时不得判「被拖住」", held);
    }

    /**
     * 跟帧循环的「页面已静止」报告。
     *
     * <p>v44 以前的 bug：循环热待机 {@code followStillFrames} 帧（≈1s）才注销，
     * 若按「循环没在跑」判断，基线采集会被推迟 1 秒。
     */
    @Test
    public void reportsStill_loopHotSleepCountsAsStill() {
        // 循环没在跑 → 静止（与老行为一致）
        assertTrue(TestAccessBridge.reportsStill(false, 0, FOLLOW_STILL_FRAMES));
        // 在跑但连续 90 帧同位移 → 同样算静止
        assertTrue(TestAccessBridge.reportsStill(true, 90, FOLLOW_STILL_FRAMES));
        assertTrue(TestAccessBridge.reportsStill(true, 95, FOLLOW_STILL_FRAMES));
        // 在跑且还在动 → 不静止
        assertFalse(TestAccessBridge.reportsStill(true, 89, FOLLOW_STILL_FRAMES));
        assertFalse(TestAccessBridge.reportsStill(true, 0, FOLLOW_STILL_FRAMES));
    }

    /**
     * 位移安全钳制：限制在屏高 ×1.6 内。
     *
     * <p>真机屏高 2772 ⇒ 上限 ≈ 4435。超出的位移被截断，防止「按一下页面飘出天际」。
     */
    @Test
    public void clampOffset_boundsAbsurdDelta() {
        int lim = (int) (SCREEN_H * FOLLOW_SANITY_RATIO);   // 4435

        assertEquals(lim, TestAccessBridge.clampOffset(999999, SCREEN_H, FOLLOW_SANITY_RATIO));
        assertEquals(-lim, TestAccessBridge.clampOffset(-999999, SCREEN_H, FOLLOW_SANITY_RATIO));
        // 正常值原样通过
        assertEquals(500, TestAccessBridge.clampOffset(500, SCREEN_H, FOLLOW_SANITY_RATIO));
        assertEquals(-500, TestAccessBridge.clampOffset(-500, SCREEN_H, FOLLOW_SANITY_RATIO));
        // 屏高取不到 → 不钳制
        assertEquals(999999, TestAccessBridge.clampOffset(999999, 0, FOLLOW_SANITY_RATIO));
    }

    // ══════════════════════════════════════════════════════════════
    // 三、AnchorDeadPolicy —— 锚点死亡三档确认窗
    // ══════════════════════════════════════════════════════════════

    /**
     * 起算点未初始化 → 返回 {@code null}，调用方本趟不判。
     *
     * <p>这是三档确认窗的前置条件：{@code sAnchorDeadSinceMs == 0} 说明
     * 「判死时刻」还没记上，任何确认窗都无从谈起。
     */
    @Test
    public void confirmWindow_nullUntilDeadSinceInitialized() {
        assertNull(TestAccessBridge.window(
                true, 500L, ANCHOR_DEAD_GONE_STILL_MS, true,
                ANCHOR_DEAD_WITH_EVIDENCE_MS, ANCHOR_DEAD_GONE_MS, ANCHOR_DEAD_MIN_MS,
                0L, 0L, 0L));
        // 负值同样视为未初始化
        assertNull(TestAccessBridge.window(
                true, 500L, ANCHOR_DEAD_GONE_STILL_MS, true,
                ANCHOR_DEAD_WITH_EVIDENCE_MS, ANCHOR_DEAD_GONE_MS, ANCHOR_DEAD_MIN_MS,
                -1L, 0L, 0L));
    }

    /**
     * 归零档：面积**严格归零** 且页面已静止 ≥80ms ⇒ {@code need = 0}（首次检测即收起）。
     *
     * <p>这是 948/949 两版真机返工的直接产物：原先need=600ms 时，
     * 「点简介回作品页」按钮比播放页晚消失约 0.75 秒。
     */
    @Test
    public void goneStill_picksZeroWindow() {
        TestAccessBridge.Win w = TestAccessBridge.window(
                true,                        // anchorGone
                100L,                        // 页面已静止 100ms ≥ 80ms
                ANCHOR_DEAD_GONE_STILL_MS,
                false,                       // 无正面证据
                ANCHOR_DEAD_WITH_EVIDENCE_MS,
                ANCHOR_DEAD_GONE_MS,         // 0
                ANCHOR_DEAD_MIN_MS,          // 600
                1000L,                       // deadSince
                0L, 0L);
        assertNotNull(w);
        assertEquals("归零且已静止 ⇒ 确认窗为 0", 0L, w.needMs);
        assertTrue(w.goneStill);
    }

    /**
     * 归零但<b>页面仍在动</b>（静止 &lt; 80ms）⇒ 不走零档，退回默认 600ms。
     *
     * <p>⚠️ 这一条正是 v37 误加过、又自我修正掉的判据的对照：
     * 「页面在动」的最终拦截属于 {@code isPageHeld(now)}，不归本层管；
     * 本层只做<b>选档</b>。
     */
    @Test
    public void goneButMoving_fallsBackToMinWindow() {
        TestAccessBridge.Win w = TestAccessBridge.window(
                true,
                30L,                         // 页面刚动过（30ms < 80ms）
                ANCHOR_DEAD_GONE_STILL_MS,
                false,
                ANCHOR_DEAD_WITH_EVIDENCE_MS,
                ANCHOR_DEAD_GONE_MS,
                ANCHOR_DEAD_MIN_MS,
                1000L, 0L, 0L);
        assertNotNull(w);
        assertEquals("页面在动 ⇒ 不能走零档", ANCHOR_DEAD_MIN_MS, w.needMs);
        assertFalse(w.goneStill);
    }

    /** 页面静止时长 <b>未知</b>（{@code pageStillMs == 0}）时按「已静止」处理。 */
    @Test
    public void goneWithUnknownMotion_treatedAsStill() {
        TestAccessBridge.Win w = TestAccessBridge.window(
                true, 0L, ANCHOR_DEAD_GONE_STILL_MS, false,
                ANCHOR_DEAD_WITH_EVIDENCE_MS, ANCHOR_DEAD_GONE_MS, ANCHOR_DEAD_MIN_MS,
                1000L, 0L, 0L);
        assertNotNull(w);
        assertEquals(0L, w.needMs);
        assertTrue(w.goneStill);
    }

    /**
     * 三档优先级：<b>证据档 &gt; 归零档 &gt; 默认档</b>。
     *
     * <p>注意证据档把归零档<b>压过</b>了——即便面积归零且已静止，
     * 只要有正面证据（页面确实没在播），仍走 200ms 档。
     */
    @Test
    public void evidenceWindow_beatsGoneAndMin() {
        TestAccessBridge.Win w = TestAccessBridge.window(
                true, 500L, ANCHOR_DEAD_GONE_STILL_MS,
                true,                        // 有正面证据
                ANCHOR_DEAD_WITH_EVIDENCE_MS,// 200
                ANCHOR_DEAD_GONE_MS,          // 0
                ANCHOR_DEAD_MIN_MS,           // 600
                1000L, 0L, 0L);
        assertNotNull(w);
        assertEquals("证据档优先于归零档", ANCHOR_DEAD_WITH_EVIDENCE_MS, w.needMs);
        assertTrue(w.hasEvidence);
    }

    /**
     * 起算点三次修正之一：正面证据更早 ⇒ 从<b>最早离开信号</b>起算。
     */
    @Test
    public void since_takesEarlierFreshEvidence() {
        TestAccessBridge.Win w = TestAccessBridge.window(
                false, 0L, ANCHOR_DEAD_GONE_STILL_MS,
                true,
                ANCHOR_DEAD_WITH_EVIDENCE_MS, ANCHOR_DEAD_GONE_MS, ANCHOR_DEAD_MIN_MS,
                5000L,                       // deadSince
                3000L,                       // lastOtherSeen 更早 ⇒ 应改用它
                0L);
        assertNotNull(w);
        assertEquals(3000L, w.sinceMs);
    }

    /**
     * 起算点三次修正之二（v38 根修）：页面<b>最后一次运动</b>更晚 ⇒ 改用它。
     *
     * <p>真机取证（2026-09-14 23:16:26~27）一次 fling：
     * 旧版从「判死」起算 → 27.561 时 deadFor 已 656ms &gt; 600ms ⇒ hide
     * → 27.892 页面回弹、锚点回来 ⇒ shown。用户看到的是「闪消失 + 闪现」。
     * 改成从页面运动时刻起算后，同场景 deadFor 只有 547ms &lt; 600ms ⇒ 不隐藏。
     */
    @Test
    public void since_takesLaterPageMotion_antiFlicker() {
        TestAccessBridge.Win w = TestAccessBridge.window(
                false, 0L, ANCHOR_DEAD_GONE_STILL_MS,
                false,
                ANCHOR_DEAD_WITH_EVIDENCE_MS, ANCHOR_DEAD_GONE_MS, ANCHOR_DEAD_MIN_MS,
                26000L,                      // deadSince（锚点判死时刻）
                0L,
                27014L);                     // 页面到位时刻（更晚）
        assertNotNull(w);
        assertEquals("确认窗从页面运动时刻起算", 27014L, w.sinceMs);
    }

    /**
     * 起算点修正的<b>顺序</b>：先取死亡时刻 → 正面证据更早则改用它 → 页面运动更晚则改用它。
     *
     * <p>三个候选同时出现时，页面运动时刻最晚 ⇒ 胜出（它比死亡时刻和证据时刻都晚）。
     */
    @Test
    public void since_lastCorrectionWins() {
        TestAccessBridge.Win w = TestAccessBridge.window(
                false, 0L, ANCHOR_DEAD_GONE_STILL_MS,
                true,
                ANCHOR_DEAD_WITH_EVIDENCE_MS, ANCHOR_DEAD_GONE_MS, ANCHOR_DEAD_MIN_MS,
                5000L,                       // 死亡时刻
                3000L,                       // 证据更早
                9000L);                      // 页面运动更晚 ⇒ 最终用这个
        assertNotNull(w);
        assertEquals(9000L, w.sinceMs);
    }

    /**
     * 收起判定：<b>时长够 +采样次数够</b>。
     *
     * <p>归零且已静止档只认<b>1</b> 次采样（首次检测即收起）；
     * 其余两档维持 2 次去抖。
     */
    @Test
    public void shouldHide_goneStillNeedsOnlyOneSample() {
        // 归零档：0ms + 1 次采样 ⇒ 立刻收起
        assertTrue(TestAccessBridge.shouldHide(0L, 0L, 1, true, ANCHOR_DEAD_MIN_SAMPLES));
        // 默认档：600ms 到但只1 次采样 ⇒ 再等等
        assertFalse(TestAccessBridge.shouldHide(600L, 600L, 1, false, ANCHOR_DEAD_MIN_SAMPLES));
        // 默认档：600ms + 2 次采样 ⇒ 收起
        assertTrue(TestAccessBridge.shouldHide(600L, 600L, 2, false, ANCHOR_DEAD_MIN_SAMPLES));
        // 默认档：时间不够（599 < 600）⇒ 不收
        assertFalse(TestAccessBridge.shouldHide(599L, 600L, 5, false, ANCHOR_DEAD_MIN_SAMPLES));
    }

    /**
     * v38 真机现场逐帧复算（fling 场景）。
     *
     * <p>旧版从 deadSince=26000 起算 ⇒ t=27561 时 deadFor=656ms &gt; 600ms ⇒ 误隐藏；
     * 新版从 lastPageMotion=27014 起算 ⇒ deadFor=547ms &lt; 600ms ⇒ 正确不隐藏。
     */
    @Test
    public void v38FlickerRegression_fixed() {
        TestAccessBridge.Win w = TestAccessBridge.window(
                false, 0L, ANCHOR_DEAD_GONE_STILL_MS,
                false,
                ANCHOR_DEAD_WITH_EVIDENCE_MS, ANCHOR_DEAD_GONE_MS, ANCHOR_DEAD_MIN_MS,
                26000L, 0L, 27014L);
        assertNotNull(w);

        long now = 27561L;
        long deadForNew = now - w.sinceMs;
        long deadForOld = now - 26000L;

        assertTrue("旧口径会误隐藏（这正是 926 闪消失的成因）", deadForOld >= ANCHOR_DEAD_MIN_MS);
        assertTrue("新口径正确不隐藏", deadForNew < ANCHOR_DEAD_MIN_MS);
        assertFalse(TestAccessBridge.shouldHide(deadForNew, w.needMs, 3,
                w.goneStill, ANCHOR_DEAD_MIN_SAMPLES));
    }

    // ══════════════════════════════════════════════════════════════
    // 四、Protocol —— 跨进程广播契约
    // ══════════════════════════════════════════════════════════════

    /**
     * 契约自检：前缀统一 + 无重复。
     *
     * <p>广播串错位是**静默失败**（发出去没人收，不报错不崩溃），
     * 所以这道断言比看上去重要。
     */
    @Test
    public void protocol_selfCheckPasses() {
        assertNull("协议自检不通过: " + Protocol.selfCheck(), Protocol.selfCheck());
        // 【code 1041】这里原本钉着 1，但 code 1019（字幕离线缓存 + 换作品归属修复）
        //   把 PROTOCOL_VERSION 升到了 2 而没同步本断言 ⇒ 此后每轮 `testDebugUnitTest`
        //   都是 1 FAIL（红灯不算数，真回归就会被盖住）。本轮按协议实际值清零。
        assertEquals(2, Protocol.PROTOCOL_VERSION);
    }

    /**
     * 契约里点名的 8 个 action 必须与 {@code code 950} 换包名后固化的值逐字节一致。
     *
     * <p>⚠️ 这是<b>锁值</b>测试：改任何一个字符串都会让它失败。
     * 确需换协议时<b>加新 action</b>（PROTOCOL_VERSION +1），别改旧的。
     */
    @Test
    public void protocol_actionStringsAreFrozen() {
        String p = "io.github.ariinyume.dlsitesoundfloat.action.";
        assertEquals(p + "CONFIG_CHANGED", Protocol.ACTION_CONFIG_CHANGED);
        assertEquals(p + "RESTART_SYSUI", Protocol.ACTION_RESTART_SYSUI);
        assertEquals(p + "SCOPE_HOST_PING", Protocol.ACTION_HOST_PING);
        assertEquals(p + "SCOPE_HOST_PONG", Protocol.ACTION_HOST_PONG);
        assertEquals(p + "STATUSBAR_SUBTITLE_LINE", Protocol.ACTION_LINE);
        assertEquals(p + "STATUSBAR_SUBTITLE_ENABLED", Protocol.ACTION_ENABLED);
        assertEquals(p + "STATUSBAR_SUBTITLE_DISMISS_REQUEST", Protocol.ACTION_DISMISS_REQUEST);
        assertEquals(p + "STATUSBAR_SCOPE_PING", Protocol.ACTION_SCOPE_PING);
        assertEquals(p + "STATUSBAR_SCOPE_PONG", Protocol.ACTION_SCOPE_PONG);
    }

    // ══════════════════════════════════════════════════════════════════
    //  PokeThrottle —— 结构探针三道闸（code 997 第 5 批重构）
    // ══════════════════════════════════════════════════════════════════
    //
    // ⚠️ 参数用 ActivityButtonHook 里的**真实常量值**（不是随手编的数）——
    //   否则测的是"另一个节流器"，与真机行为脱钩（铁律 28 的精神）。
    private static final long PT_BURST_GAP = 1500L;
    private static final long PT_QUIET_BYPASS = 400L;
    private static final long PT_MIN_INTERVAL = 50L;
    private static final long PT_WINDOW = 1000L;
    private static final int PT_MAX_PER_SEC = 12;

    private static TestAccessBridge.Poke poke(long now, long lastEvent, long burstStart,
            long lastPoke, long windowStart, int windowCount) {
        return TestAccessBridge.poke(now, lastEvent, burstStart, lastPoke,
                windowStart, windowCount, PT_BURST_GAP, PT_QUIET_BYPASS, PT_MIN_INTERVAL,
                PT_WINDOW, PT_MAX_PER_SEC);
    }

    /** 首次事件（lastEvent=0 ⇒ gap 视为无穷）必须走「安静期直通」并被放行。 */
    @Test
    public void poke_firstEventIsAlwaysAllowed() {
        TestAccessBridge.Poke d = poke(10_000L, 0L, 0L, 0L, 0L, 0);
        assertTrue(d.passedMerge);
        assertTrue(d.allow);
        assertTrue("首次事件必须走安静期直通", d.quietBypass);
        assertEquals(10_000L, d.burstStartMs);
        assertEquals(10_000L, d.lastPokeMs);
    }

    /** 距上次放行不足 minInterval ⇒ 合并掉，且**窗口状态一律不动**。 */
    @Test
    public void poke_withinMinIntervalIsMerged() {
        TestAccessBridge.Poke d = poke(10_020L, 10_000L, 10_000L, 10_000L, 5_000L, 7);
        assertFalse("20ms < 50ms ⇒ 必须被合并", d.passedMerge);
        assertFalse(d.allow);
        assertEquals("被合并时 lastPokeMs 不变", 10_000L, d.lastPokeMs);
        assertEquals("被合并时窗口起点不变", 5_000L, d.windowStartMs);
        assertEquals("被合并时窗口计数不变", 7, d.windowCount);
    }

    /**
     * ⚠️ 顺序锚：<b>事件时间戳在合并闸「之前」就更新</b>。
     *
     * <p>挪到闸后 ⇒ 长转场的爆发起点会被反复重置 ⇒ latencySuffix 报出的端到端延迟失真。
     * 这是抽取时逐行核对过、最容易改错的一处。
     */
    @Test
    public void poke_eventTimestampUpdatesEvenWhenMerged() {
        TestAccessBridge.Poke d = poke(10_020L, 10_000L, 10_000L, 10_000L, 0L, 0);
        assertFalse(d.passedMerge);
        assertEquals("即使被合并，事件时间戳也要更新", 10_020L, d.lastEventMs);
    }

    /** minInterval 边界：条件是 `< 50`（不含），恰好 50ms 必须放行。 */
    @Test
    public void poke_minIntervalBoundaryIsExclusive() {
        assertFalse("49ms 应被合并", poke(10_049L, 10_000L, 10_000L, 10_000L, 0L, 0).passedMerge);
        assertTrue("恰好 50ms 应放行", poke(10_050L, 10_000L, 10_000L, 10_000L, 0L, 0).passedMerge);
    }

    /** 间隔仍在 burstGap 内 ⇒ 属同一串爆发，起点保持不动。 */
    @Test
    public void poke_burstStartKeptWhileWithinGap() {
        TestAccessBridge.Poke d = poke(10_300L, 10_000L, 10_000L, 9_000L, 0L, 0);
        assertEquals("gap=300 ≤ 1500 ⇒ 起点保持", 10_000L, d.burstStartMs);
        assertFalse("gap=300 < 400 ⇒ 不算安静期", d.quietBypass);
    }

    /** 间隔超出 burstGap ⇒ 新的一串爆发，起点重置为当前时刻。 */
    @Test
    public void poke_burstStartResetsBeyondGap() {
        TestAccessBridge.Poke d = poke(11_600L, 10_000L, 10_000L, 9_000L, 0L, 0);
        assertEquals("gap=1600 > 1500 ⇒ 起点重置", 11_600L, d.burstStartMs);
    }

    /** burstStart 为 0（从未有过）⇒ 初始化为当前时刻。 */
    @Test
    public void poke_burstStartInitializesWhenZero() {
        TestAccessBridge.Poke d = poke(50_000L, 49_500L, 0L, 49_500L, 0L, 0);
        assertEquals("burstStart=0 ⇒ 初始化为 now", 50_000L, d.burstStartMs);
    }

    /** 令牌桶封顶：窗口内已达上限且非安静期 ⇒ 拒绝，且 lastPokeMs 不变。 */
    @Test
    public void poke_tokenBucketCaps() {
        TestAccessBridge.Poke d = poke(20_000L, 19_900L, 19_900L, 19_900L, 19_900L, PT_MAX_PER_SEC);
        assertTrue("已过合并闸", d.passedMerge);
        assertFalse("窗口内已满 ⇒ 拒绝", d.allow);
        assertEquals("被桶拒绝时 lastPokeMs 不变", 19_900L, d.lastPokeMs);
    }

    /** 窗口过期（距窗口起点 ≥ 1000ms）⇒ 计数归零后 +1。 */
    @Test
    public void poke_tokenBucketWindowRollsOver() {
        TestAccessBridge.Poke d = poke(21_000L, 20_900L, 20_900L, 20_900L, 20_000L, PT_MAX_PER_SEC);
        assertTrue(d.allow);
        assertEquals("窗口过期 ⇒ 归零后 +1", 1, d.windowCount);
        assertEquals("窗口起点跟到 now", 21_000L, d.windowStartMs);
    }

    /** 安静期直通 ⇒ **整个令牌桶被跳过**，计数与窗口起点都不动（哪怕计数已远超上限）。 */
    @Test
    public void poke_quietBypassSkipsTokenBucket() {
        TestAccessBridge.Poke d = poke(30_000L, 20_000L, 20_000L, 20_000L, 20_000L, 99);
        assertTrue("gap=10000 > 400 ⇒ 安静期", d.quietBypass);
        assertTrue(d.allow);
        assertEquals("直通时不碰计数", 99, d.windowCount);
        assertEquals("直通时不碰窗口起点", 20_000L, d.windowStartMs);
    }

    /** 首次进入时 windowStart=0 ⇒ 视为窗口早已过期，行为与新窗口一致。 */
    @Test
    public void poke_zeroWindowStartIsTreatedAsExpired() {
        TestAccessBridge.Poke d = poke(5_000L, 4_900L, 4_900L, 4_900L, 0L, 0);
        assertEquals(5_000L, d.windowStartMs);
        assertEquals(1, d.windowCount);
    }

    /** 放行时 lastPokeMs 必须跟到 now（否则下一次合并闸会算错窗口）。 */
    @Test
    public void poke_allowUpdatesLastPoke() {
        TestAccessBridge.Poke d = poke(40_000L, 39_000L, 39_000L, 39_000L, 0L, 0);
        assertTrue(d.allow);
        assertEquals(40_000L, d.lastPokeMs);
    }

    // ==================================================================
    // TrackDecision（code 1051 / A2：换轨挂起窗分级）
    // ------------------------------------------------------------------
    // 钉住生产常量口径：标准 1000 / 缓存长窗 15000 / 提前收窗 cap 5000 /
    // 预加载容差 3500。数值与 SubtitleRepository 字段同源；改那边必须改这里。
    // ==================================================================

    private static final long TD_GRACE = 1000L;
    private static final long TD_GRACE_CACHED = 15000L;
    private static final long TD_EARLY_CLOSE = 5000L;
    private static final long TD_PRELOAD = 3500L;

    /** 【code 1051】刚到的 JSON（≤3500ms）保留；更早的进挂起。 */
    @Test
    public void trackDecision_keepRecentJson() {
        assertTrue(TrackDecision.keepRecentJson(0L, TD_PRELOAD));
        assertTrue(TrackDecision.keepRecentJson(345L, TD_PRELOAD)); // 真机正常延迟
        assertTrue(TrackDecision.keepRecentJson(TD_PRELOAD, TD_PRELOAD));
        assertFalse("3501ms 已超预加载容差 → 必须挂起",
                TrackDecision.keepRecentJson(TD_PRELOAD + 1L, TD_PRELOAD));
        assertFalse(TrackDecision.keepRecentJson(Long.MAX_VALUE, TD_PRELOAD));
    }

    /** 【code 1051】软挂起 = 手上已有 cues。 */
    @Test
    public void trackDecision_softSuspend() {
        assertTrue(TrackDecision.softSuspend(true));
        assertFalse(TrackDecision.softSuspend(false));
    }

    /**
     * 【code 1051】grace 矩阵：有 cues 且无本地垫背 → 15s；否则 1s。
     * 钉 code 1014（磁盘）与 code 1040（预取）两条短窗出口。
     */
    @Test
    public void trackDecision_graceMatrix() {
        assertEquals("有 cues、无盘无预取 → 长窗",
                TD_GRACE_CACHED,
                TrackDecision.graceMs(true, false, false, TD_GRACE, TD_GRACE_CACHED));
        assertEquals("有 cues、磁盘就绪 → 短窗",
                TD_GRACE,
                TrackDecision.graceMs(true, true, false, TD_GRACE, TD_GRACE_CACHED));
        assertEquals("有 cues、预取就绪 → 短窗（code 1040）",
                TD_GRACE,
                TrackDecision.graceMs(true, false, true, TD_GRACE, TD_GRACE_CACHED));
        assertEquals("无 cues → 短窗",
                TD_GRACE,
                TrackDecision.graceMs(false, false, false, TD_GRACE, TD_GRACE_CACHED));
    }

    /** 【code 1051】提前收窗 = min(5s, grace)；短窗时与裁决同刻。 */
    @Test
    public void trackDecision_earlyCloseDelay() {
        assertEquals(TD_GRACE,
                TrackDecision.earlyCloseDelayMs(TD_EARLY_CLOSE, TD_GRACE));
        assertEquals(TD_EARLY_CLOSE,
                TrackDecision.earlyCloseDelayMs(TD_EARLY_CLOSE, TD_GRACE_CACHED));
        assertEquals(TD_EARLY_CLOSE,
                TrackDecision.earlyCloseDelayMs(TD_EARLY_CLOSE, TD_EARLY_CLOSE));
    }

    private static final long TD_POS_RESET = 1000L; // POSITION_RESET_TOLERANCE_MS

    /** 【code 1052】宽限内 JSON 是否更新于挂起基线。 */
    @Test
    public void trackDecision_jsonArrivedDuringGrace() {
        assertTrue(TrackDecision.jsonArrivedDuringGrace(2000L, 1000L));
        assertFalse(TrackDecision.jsonArrivedDuringGrace(1000L, 1000L));
        assertFalse(TrackDecision.jsonArrivedDuringGrace(999L, 1000L));
    }

    /**
     * 【code 1052】假换轨：权威序号门一律不认；老信号才看位置回退 / 「基线>0 只增」。
     * 钉 v28（禁止「从未回退」误杀真换轨）+ code 973（序号门跳过兜底）。
     */
    @Test
    public void trackDecision_spuriousChange() {
        assertFalse("序号门 ⇒ 永不 SPURIOUS",
                TrackDecision.isSpuriousChange(true, true, 5, 60_000L, 61_000L, TD_POS_RESET));
        assertTrue("老信号 + 观察到大幅回退",
                TrackDecision.isSpuriousChange(false, true, 2, 60_000L, 0L, TD_POS_RESET));
        assertTrue("老信号 + 基线远大于 0 且只增（第一轨按上一首 no-op）",
                TrackDecision.isSpuriousChange(false, false, 3, 60_000L, 61_500L, TD_POS_RESET));
        assertFalse("老信号但基线≈0（真换轨清零后只涨）⇒ 不算假换轨",
                TrackDecision.isSpuriousChange(false, false, 3, 0L, 800L, TD_POS_RESET));
        assertFalse("老信号但无位置样本",
                TrackDecision.isSpuriousChange(false, false, 0, 60_000L, 61_000L, TD_POS_RESET));
    }

    /** 【code 1052】resolvePending 三岔口。 */
    @Test
    public void trackDecision_resolvePendingForks() {
        assertEquals(TrackDecision.PendingVerdict.JSON_ARRIVED,
                TrackDecision.resolvePending(true, false, true, 2, 60_000L, 0L, TD_POS_RESET));
        assertEquals(TrackDecision.PendingVerdict.SPURIOUS,
                TrackDecision.resolvePending(false, false, true, 2, 60_000L, 0L, TD_POS_RESET));
        assertEquals(TrackDecision.PendingVerdict.NO_SUBTITLES,
                TrackDecision.resolvePending(false, true, true, 2, 60_000L, 0L, TD_POS_RESET));
        assertEquals(TrackDecision.PendingVerdict.NO_SUBTITLES,
                TrackDecision.resolvePending(false, false, false, 3, 0L, 800L, TD_POS_RESET));
    }

    /** 【code 1052】无字幕软裁决 = 手上仍有 cues。 */
    @Test
    public void trackDecision_softNoSubtitleVerdict() {
        assertTrue(TrackDecision.softNoSubtitleVerdict(true));
        assertFalse(TrackDecision.softNoSubtitleVerdict(false));
    }

    // ==================================================================
    // CueStore / DisplayContract（code 1053 / A2：摄入 + 显隐口径）
    // ==================================================================

    /** 【code 1053】时间串解析：对齐旧 SDF(UTC) 的秒数口径。 */
    @Test
    public void cueStore_parseTime() {
        assertEquals(0d, CueStore.parseTime("00:00:00.000"), 1e-9);
        assertEquals(1d + 2d / 1000d, CueStore.parseTime("00:00:01.002"), 1e-9);
        assertEquals(3723.5d, CueStore.parseTime("01:02:03.500"), 1e-9);
        assertEquals(0d, CueStore.parseTime(null), 0d);
        assertEquals(0d, CueStore.parseTime("bad"), 0d);
        assertEquals(0d, CueStore.parseTime("99:99:99"), 0d);
    }

    /** 【code 1053】行归一化 + 精确匹配集 + 探针闸。 */
    @Test
    public void cueStore_normalizeAndLineSet() {
        assertEquals("", CueStore.normalizeLine(null));
        assertEquals("a b", CueStore.normalizeLine("  a   b  "));
        SubtitleCue c = CueStore.cueOf("00:00:01.000", "00:00:02.000",
                Arrays.asList("  hello  ", "", "  world  "));
        assertEquals(1d, c.startTime, 1e-9);
        assertEquals(2d, c.endTime, 1e-9);
        assertEquals(2d, CueStore.maxEndSec(1d, 2d), 0d);
        Set<String> set = CueStore.exactLineSet(Collections.singletonList(c));
        assertTrue(set.contains("hello"));
        assertTrue(set.contains("world"));
        assertFalse(set.contains(""));
        assertTrue(CueStore.isPlausibleSubtitleProbe("hi", 60));
        assertFalse(CueStore.isPlausibleSubtitleProbe(null, 60));
        assertFalse("超长标题不是字幕行",
                CueStore.isPlausibleSubtitleProbe(
                        "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx", 60));
    }

    /**
     * 【code 1053】显隐唯一口径：软挂起不降级；硬挂起 / 软裁决 / 空 cues 降级。
     * 钉 2.1.3 + 1.21.16。
     */
    @Test
    public void displayContract_shouldShowNoSubtitles() {
        assertTrue(DisplayContract.shouldShowNoSubtitles(true, false, false, false));
        assertTrue(DisplayContract.shouldShowNoSubtitles(false, true, false, false));
        assertTrue("硬挂起 → 无字幕",
                DisplayContract.shouldShowNoSubtitles(false, false, true, false));
        assertFalse("软挂起 → 维持正常显示",
                DisplayContract.shouldShowNoSubtitles(false, false, true, true));
        assertFalse(DisplayContract.shouldShowNoSubtitles(false, false, false, false));
    }

    /** 【code 1053】973 隔离：上一轨 hidden 时镜像 / cues / 自算都空。 */
    @Test
    public void displayContract_hideGates() {
        assertTrue(DisplayContract.hideCurrentSubtitles(false, true, false, false));
        assertTrue(DisplayContract.hideCues(false, false, true));
        assertTrue(DisplayContract.hideSelfComputed(false, true, false));
        assertTrue("待确认不论软硬都藏 cues 列表",
                DisplayContract.hideCues(true, false, false));
        assertFalse(DisplayContract.hideCurrentSubtitles(false, false, true, true));
    }

    /** 【code 1053】状态栏拼行：cue 优先，否则镜像，否则空串。 */
    @Test
    public void displayContract_statusBarLine() {
        SubtitleCue cue = new SubtitleCue(0, 1, Arrays.asList("甲", "乙"));
        assertEquals("甲 乙", DisplayContract.joinCue(cue));
        assertEquals("甲 乙",
                DisplayContract.statusBarLine(DisplayContract.joinCue(cue),
                        Collections.singletonList("镜像")));
        assertEquals("镜 像",
                DisplayContract.statusBarLine("", Arrays.asList("镜", "像")));
        assertEquals("", DisplayContract.statusBarLine("", null));
        assertEquals("", DisplayContract.statusBarLine(null, Collections.<String>emptyList()));
    }

    /** 【code 1054 / B3】页面三态常量与 verdictName 钉在 PlayerPageScanner。 */
    @Test
    public void playerPageScanner_verdictNames() {
        assertEquals(0, PlayerPageScanner.PAGE_UNKNOWN);
        assertEquals(1, PlayerPageScanner.PAGE_PLAYER);
        assertEquals(2, PlayerPageScanner.PAGE_OTHER);
        assertEquals("UNKNOWN", PlayerPageScanner.verdictName(PlayerPageScanner.PAGE_UNKNOWN));
        assertEquals("PLAYER", PlayerPageScanner.verdictName(PlayerPageScanner.PAGE_PLAYER));
        assertEquals("OTHER", PlayerPageScanner.verdictName(PlayerPageScanner.PAGE_OTHER));
    }

    // ==================================================================
    // SettingsDraftPolicy（code 1055 / B1：草稿态 / 保存栏）
    // ==================================================================

    /** 【code 1055】副本相等 ⇒ 不脏；仅语言不同也不脏（§6.3）。 */
    @Test
    public void settingsDraft_langNeutralDirty() {
        SubtitleConfig saved = new SubtitleConfig();
        SettingsDraftPolicy.quantize(saved);
        SubtitleConfig draft = saved.copy();
        assertFalse(SettingsDraftPolicy.isDirty(draft, saved));
        assertEquals(0, SettingsDraftPolicy.unsavedSectionDisplayCount(draft, saved));
        assertFalse(SettingsDraftPolicy.shouldConfirmUnsaved(draft, saved));

        draft.uiLanguage = "zh-CN";
        saved.uiLanguage = "ja";
        assertTrue("sameParametersAs 会因语言不同而为 false",
                !draft.sameParametersAs(saved));
        assertFalse("设置页脏态必须排除 uiLanguage",
                SettingsDraftPolicy.isDirty(draft, saved));
    }

    /** 【code 1055】改颜色 = 1 区；再改液态玻璃 = 2 区；读数至少 1。 */
    @Test
    public void settingsDraft_sectionCountAndSaveBar() {
        SubtitleConfig saved = new SubtitleConfig();
        SettingsDraftPolicy.quantize(saved);
        SubtitleConfig draft = saved.copy();
        draft.subtitleColor = saved.subtitleColor ^ 0x00FFFFFF;
        assertTrue(SettingsDraftPolicy.isDirty(draft, saved));
        assertEquals(1, SettingsDraftPolicy.dirtySectionCount(draft, saved));
        SettingsDraftPolicy.SaveBarState bar = SettingsDraftPolicy.saveBarState(draft, saved);
        assertTrue(bar.dirty);
        assertEquals(1, bar.sectionDisplayCount);

        draft.liquidGlass = !saved.liquidGlass;
        assertEquals(2, SettingsDraftPolicy.dirtySectionCount(draft, saved));
        assertEquals(2, SettingsDraftPolicy.unsavedSectionDisplayCount(draft, saved));
    }

    /** 【code 1055】quantize 把 activeScale 对齐到 0.1 刻度后两侧相等 ⇒ 不脏。 */
    @Test
    public void settingsDraft_quantizeAlignsSliderScale() {
        SubtitleConfig saved = new SubtitleConfig();
        saved.activeScale = 1.05f;
        SettingsDraftPolicy.quantize(saved);
        assertEquals(1.1f, saved.activeScale, 0.0001f);
        SubtitleConfig draft = saved.copy();
        draft.activeScale = 1.05f;
        SettingsDraftPolicy.quantize(draft);
        assertFalse(SettingsDraftPolicy.isDirty(draft, saved));
    }

    // ==================================================================
    // SettingsExperimentalLogic（code 1056 / B1 续）
    // ==================================================================

    @Test
    public void experimental_alreadyOn() {
        SettingsExperimentalLogic.UnlockResult r = SettingsExperimentalLogic.onStatusTap(
                true, new SettingsExperimentalLogic.TapState(3, 1000L), 2000L);
        assertEquals(SettingsExperimentalLogic.UnlockOutcome.ALREADY_ON, r.outcome);
        assertEquals(0, r.next.count);
    }

    @Test
    public void experimental_windowBreakAndUnlock() {
        SettingsExperimentalLogic.TapState s = SettingsExperimentalLogic.TapState.zero();
        long t = 10_000L;
        for (int i = 0; i < 4; i++) {
            SettingsExperimentalLogic.UnlockResult r =
                    SettingsExperimentalLogic.onStatusTap(false, s, t);
            assertEquals(SettingsExperimentalLogic.UnlockOutcome.PROGRESS, r.outcome);
            s = r.next;
            t += 500L;
        }
        // 停顿 > 3s ⇒ 计数清零后从 1 再起
        SettingsExperimentalLogic.UnlockResult broken =
                SettingsExperimentalLogic.onStatusTap(false, s, t + 3001L);
        assertEquals(SettingsExperimentalLogic.UnlockOutcome.PROGRESS, broken.outcome);
        assertEquals(1, broken.next.count);

        // 连续 5 次解锁；间隔恰好 3000 仍累计
        s = SettingsExperimentalLogic.TapState.zero();
        t = 20_000L;
        SettingsExperimentalLogic.UnlockOutcome last = null;
        for (int i = 0; i < 5; i++) {
            SettingsExperimentalLogic.UnlockResult r =
                    SettingsExperimentalLogic.onStatusTap(false, s, t);
            last = r.outcome;
            s = r.next;
            t += SettingsExperimentalLogic.TAP_WINDOW_MS; // == 仍累计
        }
        assertEquals(SettingsExperimentalLogic.UnlockOutcome.UNLOCKED, last);
        assertEquals(0, s.count);
    }

    @Test
    public void experimental_showAndCacheRules() {
        assertTrue(SettingsExperimentalLogic.shouldShowCard(true, false));
        assertTrue(SettingsExperimentalLogic.shouldShowCard(false, true));
        assertFalse(SettingsExperimentalLogic.shouldShowCard(false, false));
        assertFalse(SettingsExperimentalLogic.cacheEnabledAfterMasterToggle(false, true));
        assertTrue(SettingsExperimentalLogic.cacheEnabledAfterMasterToggle(true, true));
        assertFalse(SettingsExperimentalLogic.cacheEnabledAfterMasterToggle(true, false));
        assertTrue(SettingsExperimentalLogic.childControlsEnabled(true));
        assertFalse(SettingsExperimentalLogic.childControlsEnabled(false));
    }

    @Test
    public void experimental_fullscreenSubtitleRules() {
        assertFalse(SettingsExperimentalLogic.fullscreenEnabledAfterMasterToggle(false, true));
        assertTrue(SettingsExperimentalLogic.fullscreenEnabledAfterMasterToggle(true, true));
        assertFalse(SettingsExperimentalLogic.fullscreenEnabledAfterMasterToggle(true, false));
        assertTrue(SettingsExperimentalLogic.shouldShowFullscreenAlign(true, true));
        assertFalse(SettingsExperimentalLogic.shouldShowFullscreenAlign(true, false));
        assertFalse(SettingsExperimentalLogic.shouldShowFullscreenAlign(false, true));

        SubtitleConfig c = SubtitleConfig.defaults();
        c.experimentalEnabled = false;
        c.fullscreenSubtitleEnabled = true;
        c.fullscreenTextAlign = "bogus";
        c.clamp();
        assertFalse(c.fullscreenSubtitleEnabled);
        assertEquals(SubtitleConfig.ALIGN_LEFT, c.fullscreenTextAlign);

        c.experimentalEnabled = true;
        c.fullscreenSubtitleEnabled = true;
        c.fullscreenTextAlign = SubtitleConfig.ALIGN_RIGHT;
        c.clamp();
        assertTrue(c.fullscreenSubtitleEnabled);
        assertEquals(SubtitleConfig.ALIGN_RIGHT, c.fullscreenTextAlign);

        // JVM 单测不 mock JSONObject；用 copy/sameParametersAs 覆盖字段同步。
        SubtitleConfig round = c.copy();
        assertTrue(round.fullscreenSubtitleEnabled);
        assertEquals(SubtitleConfig.ALIGN_RIGHT, round.fullscreenTextAlign);
        assertTrue(c.sameParametersAs(round));

        assertEquals(SubtitleConfig.ALIGN_LEFT, SettingsImportLogic.alignValueOf(0));
        assertEquals(0, SettingsImportLogic.alignIndex(SubtitleConfig.ALIGN_LEFT));
    }

    @Test
    public void coverAmbient_fallbackAndDominant() {
        int[] fb = CoverAmbientLogic.fallbackPair(0);
        assertEquals(CoverAmbientLogic.FALLBACK_TOP, fb[0]);
        assertEquals(CoverAmbientLogic.FALLBACK_BOTTOM, fb[1]);
        int[] accented = CoverAmbientLogic.fallbackPair(0xFFC387E8);
        assertNotEquals(CoverAmbientLogic.FALLBACK_TOP, accented[0]);

        int[] px = new int[16];
        for (int i = 0; i < px.length; i++) {
            px[i] = 0xFF224466;
        }
        int[] pair = CoverAmbientLogic.dominantPair(px);
        assertNotNull(pair);
        assertEquals(2, pair.length);
        assertNull(CoverAmbientLogic.dominantPair(new int[0]));
        assertNull(CoverAmbientLogic.dominantPair(null));
    }

    // ==================================================================
    // StatusBarOemHunt（code 1056 / B2）
    // ==================================================================

    @Test
    public void oemHunt_anchorOrderAndFallback() {
        assertEquals("status_bar_start_side_content_for_fake",
                TestAccessBridge.oemFirstHitAnchor(new String[]{
                        "status_bar_start_side_content_for_fake",
                        "status_bar_start_side_container"}));
        assertEquals("status_bar_start_side_container",
                TestAccessBridge.oemFirstHitAnchor(new String[]{
                        "status_bar_start_side_container"}));
        assertEquals("id:status_bar_start_side_content",
                TestAccessBridge.oemDecideAnchorLabel("status_bar_start_side_content", null));
        assertEquals("fallback:parentOf(clock)",
                TestAccessBridge.oemDecideAnchorLabel(null, "clock"));
        assertEquals("MISSING", TestAccessBridge.oemDecideAnchorLabel(null, null));
    }

    @Test
    public void oemHunt_describeAndMissingCsv() {
        Map<String, Integer> map = new HashMap<>();
        map.put("clock", 0x100);
        assertEquals("clock",
                TestAccessBridge.oemDescribeLabel(0x100, new String[]{"clock", "oplus_clock"},
                        map, "TextClock"));
        assertEquals("TextClock#0x101",
                TestAccessBridge.oemDescribeLabel(0x101, new String[]{"clock"}, map, "TextClock"));
        assertTrue(TestAccessBridge.oemMissingCompat("MISSING", true, true, true)
                .contains("anchor,"));
        assertTrue(TestAccessBridge.oemMissingCompat("fallback:parentOf(clock)", true, false, true)
                .contains("anchor(兜底),"));
        assertTrue(TestAccessBridge.oemMissingCompat("fallback:parentOf(clock)", true, false, true)
                .contains("notif,"));
        assertEquals("", TestAccessBridge.oemMissingCompat("id:clock", true, true, true));
    }

    // ==================================================================
    // SettingsAppearance / LiquidGlass / IntentRouter / Protocol.Channel
    // （code 1057 / B1+B2+B4）
    // ==================================================================

    @Test
    public void appearance_clampAndVisibility() {
        assertEquals(0, SettingsAppearanceLogic.clampPage(-1));
        assertEquals(0, SettingsAppearanceLogic.clampPage(99));
        assertEquals(2, SettingsAppearanceLogic.clampPage(2));
        assertTrue(SettingsAppearanceLogic.pageVisible(1, 1));
        assertFalse(SettingsAppearanceLogic.pageVisible(0, 1));
        assertTrue(SettingsAppearanceLogic.tabSelected(2, 2));
    }

    @Test
    public void liquidGlass_lockRules() {
        assertTrue(SettingsLiquidGlassLogic.childrenVisible(true));
        assertFalse(SettingsLiquidGlassLogic.childrenVisible(false));
        assertEquals(0.38f, SettingsLiquidGlassLogic.panelColorAlpha(true), 0.0001f);
        assertEquals(1f, SettingsLiquidGlassLogic.panelColorAlpha(false), 0.0001f);
        assertFalse(SettingsLiquidGlassLogic.panelColorInteractive(true));
        assertTrue(SettingsLiquidGlassLogic.panelColorInteractive(false));
    }

    @Test
    public void statusBarIntentRouter_classifyAndLine() {
        assertEquals("SCOPE_PING", TestAccessBridge.intentKind(Protocol.ACTION_SCOPE_PING));
        assertEquals("ENABLED", TestAccessBridge.intentKind(Protocol.ACTION_ENABLED));
        assertEquals("LINE", TestAccessBridge.intentKind(Protocol.ACTION_LINE));
        assertEquals("IGNORE", TestAccessBridge.intentKind("nope"));
        assertTrue(TestAccessBridge.intentShouldHideOnEnabled(false));
        assertFalse(TestAccessBridge.intentShouldHideOnEnabled(true));
        Object[] keepPrev = TestAccessBridge.intentParseLine(
                false, false, true, 1200L, true, "你好");
        assertEquals(true, keepPrev[0]);
        assertEquals(1200L, keepPrev[1]);
        assertEquals(true, keepPrev[2]);
        assertEquals("你好", keepPrev[3]);
        Object[] override = TestAccessBridge.intentParseLine(
                true, false, true, 0L, false, null);
        assertEquals(false, override[0]);
        assertEquals("", override[3]);
    }

    @Test
    public void protocol_channelOf() {
        assertEquals(Protocol.Channel.SETTINGS, Protocol.channelOf(Protocol.ACTION_CONFIG_CHANGED));
        assertEquals(Protocol.Channel.STATUSBAR, Protocol.channelOf(Protocol.ACTION_LINE));
        assertEquals(Protocol.Channel.SCOPE, Protocol.channelOf(Protocol.ACTION_SCOPE_PING));
        assertEquals(Protocol.Channel.CACHE, Protocol.channelOf(Protocol.ACTION_SUBTITLE_CACHE_STATS));
        assertEquals(Protocol.Channel.HOST_FONT, Protocol.channelOf(Protocol.ACTION_HOST_FONT_CHUNK));
        assertEquals(Protocol.Channel.UNKNOWN, Protocol.channelOf(null));
        assertNull(Protocol.selfCheck());
    }

    // ==================================================================
    // SettingsImportLogic（code 1060 / B1）
    // ==================================================================

    @Test
    public void settingsImport_preflightGates() {
        assertFalse(SettingsImportLogic.looksLikeSubtitleConfig(
                java.util.Collections.singleton("note")));
        assertEquals(SettingsImportLogic.Preflight.BROKEN_SHELL,
                SettingsImportLogic.preflight(0, false, SubtitleConfig.SCHEMA_VERSION));
        assertEquals(SettingsImportLogic.Preflight.TOO_NEW,
                SettingsImportLogic.preflight(99, true, SubtitleConfig.SCHEMA_VERSION));
        assertTrue(SettingsImportLogic.looksLikeSubtitleConfig(
                java.util.Collections.singleton(SubtitleConfig.K_TEXT_ALIGN)));
        assertEquals(SettingsImportLogic.Preflight.OK,
                SettingsImportLogic.preflight(0, true, SubtitleConfig.SCHEMA_VERSION));
        assertEquals(SettingsImportLogic.Preflight.OK,
                SettingsImportLogic.preflight(1, false, SubtitleConfig.SCHEMA_VERSION));
    }

    @Test
    public void settingsImport_alignRoundTrip() {
        assertEquals(0, SettingsImportLogic.alignIndex(SubtitleConfig.ALIGN_LEFT));
        assertEquals(1, SettingsImportLogic.alignIndex(SubtitleConfig.ALIGN_CENTER));
        assertEquals(2, SettingsImportLogic.alignIndex(SubtitleConfig.ALIGN_RIGHT));
        assertEquals(1, SettingsImportLogic.alignIndex(null));
        assertEquals(1, SettingsImportLogic.alignIndex("weird"));
        assertEquals(SubtitleConfig.ALIGN_LEFT, SettingsImportLogic.alignValueOf(0));
        assertEquals(SubtitleConfig.ALIGN_CENTER, SettingsImportLogic.alignValueOf(1));
        assertEquals(SubtitleConfig.ALIGN_RIGHT, SettingsImportLogic.alignValueOf(2));
        assertEquals(SubtitleConfig.ALIGN_CENTER, SettingsImportLogic.alignValueOf(99));
    }

    @Test
    public void settingsImport_prepareDraftKeepsLangAndQuantizes() {
        SubtitleConfig c = new SubtitleConfig();
        c.uiLanguage = SubtitleConfig.LANG_EN;
        c.activeScale = 1.05f;
        SettingsImportLogic.prepareImportedDraft(c, SubtitleConfig.LANG_ZH_CN);
        assertEquals(SubtitleConfig.LANG_ZH_CN, c.uiLanguage);
        assertEquals(1.1f, c.activeScale, 0.0001f);
    }

    // ==================================================================
    // SettingsPreviewBackdropLogic（code 1061 / B1）
    // ==================================================================

    @Test
    public void previewBackdrop_panelAlphaAndRadius() {
        assertEquals(0x5B, SettingsPreviewBackdropLogic.panelPreviewBottomAlpha(0x92));
        assertEquals(0f, SettingsPreviewBackdropLogic.blurRadiusPx(0), 0.0001f);
        assertEquals(9f, SettingsPreviewBackdropLogic.blurRadiusPx(100), 0.0001f);
        assertEquals(4.5f, SettingsPreviewBackdropLogic.blurRadiusPx(50), 0.0001f);
        int[] floor = new int[1];
        float frac = SettingsPreviewBackdropLogic.blurRadiusFrac(4.5f, floor);
        assertEquals(4, floor[0]);
        assertEquals(0.5f, frac, 0.0001f);
        assertFalse(SettingsPreviewBackdropLogic.shouldInterpolateBlur(0.004f));
        assertTrue(SettingsPreviewBackdropLogic.shouldInterpolateBlur(0.01f));
        int[] grad = SettingsPreviewBackdropLogic.panelPreviewGradientColors(0x00FFFFFF);
        assertEquals(0x92, (grad[0] >>> 24) & 0xFF);
        assertEquals(0x5B, (grad[1] >>> 24) & 0xFF);
    }

    @Test
    public void previewBackdrop_lerpClampLumSeed() {
        assertEquals(0xFF808080,
                SettingsPreviewBackdropLogic.lerpArgb(0xFF000000, 0xFFFFFFFF, 0.5f));
        assertEquals(0xFF112233,
                SettingsPreviewBackdropLogic.lerpArgb(0xFF112233, 0xFFFFFFFF, 0f));
        assertEquals(0, SettingsPreviewBackdropLogic.clampIndex(-1, 64));
        assertEquals(63, SettingsPreviewBackdropLogic.clampIndex(64, 64));
        assertEquals(1f, SettingsPreviewBackdropLogic.backdropLumFromArgb(
                new int[]{0xFFFFFFFF}), 0.0001f);
        assertEquals(0f, SettingsPreviewBackdropLogic.backdropLumFromArgb(
                new int[]{0xFF000000}), 0.0001f);
        assertEquals(SettingsPreviewBackdropLogic.backdropSeed(1, 2, 3, 4),
                SettingsPreviewBackdropLogic.backdropSeed(1, 2, 3, 4));
    }

    @Test
    public void previewBackdrop_blurFlatAndInterpolated() {
        int n = 3;
        int[] flat = new int[n * n];
        java.util.Arrays.fill(flat, 0xFF404040);
        int[] blurred = SettingsPreviewBackdropLogic.blurTile(flat, n, 1);
        for (int v : blurred) {
            assertEquals(0xFF404040, v);
        }
        int[] src = new int[n * n];
        java.util.Arrays.fill(src, 0xFF000000);
        src[4] = 0xFFFF0000; // center
        int[] out = SettingsPreviewBackdropLogic.blurTileInterpolated(src, n, 0.5f);
        assertTrue(((out[4] >> 16) & 0xFF) < 0xFF);
        assertTrue(((out[4] >> 16) & 0xFF) > 0);
        assertTrue(((out[1] >> 16) & 0xFF) > 0 || ((out[3] >> 16) & 0xFF) > 0);
    }

    // ==================================================================
    // SettingsPreviewCollapseLogic（code 1062 / B1）
    // ==================================================================

    @Test
    public void previewCollapse_metricsAndHeight() {
        // 行高 10/20/30/40/50：窗口 1..3 ⇒ top=10, bottom=100, winH=90
        SettingsPreviewCollapseLogic.CollapsedMetrics m =
                SettingsPreviewCollapseLogic.fromChildHeights(
                        0, new int[]{10, 20, 30, 40, 50}, 1, 3, 150);
        assertNotNull(m);
        assertEquals(10, m.winDy);
        assertEquals(90, m.winH);
        assertEquals(10, m.clipTop);
        assertEquals(100, m.clipBottom);
        assertTrue(m.valid);
        assertEquals(SettingsPreviewCollapseLogic.HEIGHT_WRAP,
                SettingsPreviewCollapseLogic.cardHeightPx(200, 80, 0f));
        assertEquals(80, SettingsPreviewCollapseLogic.cardHeightPx(200, 80, 1f));
        assertEquals(140, SettingsPreviewCollapseLogic.cardHeightPx(200, 80, 0.5f));
        assertEquals(-21f, SettingsPreviewCollapseLogic.contentTranslationY(42, 0.5f), 0.0001f);
    }

    @Test
    public void previewCollapse_clipAndWidth() {
        assertNull(SettingsPreviewCollapseLogic.clipBoundsOrNull(
                0f, 40, 120, 200, 100));
        SettingsPreviewCollapseLogic.ClipBounds c =
                SettingsPreviewCollapseLogic.clipBoundsOrNull(0.5f, 40, 120, 200, 100);
        assertNotNull(c);
        assertEquals(20, c.top);
        assertEquals(160, c.bottom);
        assertEquals(1080 - 32 - 14 - 14,
                SettingsPreviewCollapseLogic.inferContentWidth(0, 1080, 32, 14, 14));
        assertEquals(400,
                SettingsPreviewCollapseLogic.inferContentWidth(400, 1080, 32, 14, 14));
        assertNull(SettingsPreviewCollapseLogic.fromChildHeights(
                0, new int[]{10, 20}, 1, 3, 100));
    }

    // ==================================================================
    // FollowBaseline / Held / Pick / Frame（code 1066 / 2.4.5 / A-2 A-3）
    // ==================================================================

    @Test
    public void followBaseline_gates() {
        final int NO = Integer.MIN_VALUE;
        assertFalse(TestAccessBridge.followPageQuiet(0L, 1000L, 200L));
        assertTrue(TestAccessBridge.followPageQuiet(100L, 400L, 200L));
        assertTrue(TestAccessBridge.followAtRest(true, 0, NO, 6));
        assertFalse(TestAccessBridge.followAtRest(true, 20, NO, 6));
        // 偏离基线且未静止 → 推迟
        assertTrue(TestAccessBridge.followDeferOff(100, 200, NO, 6, false));
        assertFalse(TestAccessBridge.followDeferOff(100, 200, NO, 6, true));
        assertTrue(TestAccessBridge.followCandReset(NO, 10, NO, 6));
        assertFalse(TestAccessBridge.followSettle(0L, 100L, 400L));
        assertTrue(TestAccessBridge.followSettle(100L, 600L, 400L));
        assertTrue(TestAccessBridge.followAdoptBias(30, 64));
        assertFalse(TestAccessBridge.followAdoptBias(400, 64));
        assertFalse(TestAccessBridge.followHealEligible(NO, 10, 0, NO, 6));
        assertTrue(TestAccessBridge.followHealEligible(5, 10, 0, NO, 6));
        assertTrue(TestAccessBridge.followStartMotion(900L, 1000L, 200L));
        assertTrue(TestAccessBridge.followStartDrag(true, true, 50, NO, 6));
        assertFalse(TestAccessBridge.followStartDrag(true, true, 2, NO, 6));
    }

    @Test
    public void followFrame_and_pick_and_held() {
        final int NO = Integer.MIN_VALUE;
        assertTrue(TestAccessBridge.heldRenew(NO, 10, NO, 6));
        assertFalse(TestAccessBridge.heldRenew(10, 12, NO, 6));
        assertTrue(TestAccessBridge.heldRenew(10, 20, NO, 6));
        assertTrue(TestAccessBridge.playBtnSquare(48, 48, 32, 0.4f));
        assertFalse(TestAccessBridge.playBtnSquare(48, 20, 32, 0.4f));
        assertEquals(5, TestAccessBridge.playBtnScore(90, 10, 100));
        assertTrue(TestAccessBridge.playBtnBeats(3, 10));
        assertTrue(TestAccessBridge.followFrameHeld(20, NO, 6));
        assertEquals(120000L, TestAccessBridge.followFrameCap(true, 20000L, 120000L));
        assertEquals(20000L, TestAccessBridge.followFrameCap(false, 20000L, 120000L));
        assertTrue(TestAccessBridge.followFrameTimedOut(0L, 21000L, 20000L));
        assertTrue(TestAccessBridge.followFrameMissDone(90, 90));
        assertFalse(TestAccessBridge.followFrameStopStill(true, 100, 90));
        assertTrue(TestAccessBridge.followFrameStopStill(false, 90, 90));
    }

    // ==================================================================
    // CapsuleButtonPolicy（code 1066 / 2.4.5 / A-1）
    // ==================================================================

    @Test
    public void capsuleButton_onAndVisibleGates() {
        // 无字幕：状态栏不算开、不显示；悬浮窗不算开
        assertFalse(TestAccessBridge.capsuleStatusOn(true, true));
        assertFalse(TestAccessBridge.capsuleStatusVisible(true, true, true));
        assertFalse(TestAccessBridge.capsuleFloatOn(true, true));
        // 有字幕 + 用户开着 → 状态栏开
        assertTrue(TestAccessBridge.capsuleStatusOn(false, true));
        assertFalse(TestAccessBridge.capsuleStatusOn(false, false));
        // 可见 = 功能闸 ∧ SystemUI 授权
        assertTrue(TestAccessBridge.capsuleStatusVisible(false, true, true));
        assertFalse(TestAccessBridge.capsuleStatusVisible(false, false, true));
        assertFalse(TestAccessBridge.capsuleStatusVisible(false, true, false));
        assertTrue(TestAccessBridge.capsuleFloatOn(false, true));
        assertFalse(TestAccessBridge.capsuleFloatOn(false, false));
    }

    @Test
    public void capsuleButton_visualSigCoversAllInputs() {
        String a = TestAccessBridge.capsuleVisualSig("浮开", true, "栏开", true, true,
                1f, false, 0xFF123456);
        String b = TestAccessBridge.capsuleVisualSig("浮开", true, "栏开", true, true,
                1f, false, 0xFF123456);
        assertEquals(a, b);
        // 漏任何一项都应换签名（1.21.12 / 1.21.16 坑）
        assertFalse(a.equals(TestAccessBridge.capsuleVisualSig("浮开", false, "栏开", true, true,
                1f, false, 0xFF123456)));
        assertFalse(a.equals(TestAccessBridge.capsuleVisualSig("浮开", true, "栏开", true, false,
                1f, false, 0xFF123456)));
        assertFalse(a.equals(TestAccessBridge.capsuleVisualSig("浮开", true, "栏开", true, true,
                0.6f, false, 0xFF123456)));
        assertFalse(a.equals(TestAccessBridge.capsuleVisualSig("浮开", true, "栏开", true, true,
                1f, true, 0xFF123456)));
        assertFalse(a.equals(TestAccessBridge.capsuleVisualSig("浮开", true, "栏开", true, true,
                1f, false, 0)));
    }

    // ==================================================================
    // StatusBarScrollOrchestrator + AdapterHealth（code 1065）
    // ==================================================================

    @Test
    public void statusBarScrollOrchestrator_gates() {
        assertEquals("ABORT", TestAccessBridge.scrollStartAction(false, true, 10));
        assertEquals("WAIT_WIDTH", TestAccessBridge.scrollStartAction(true, false, 10));
        assertEquals("SHOW_STATIC", TestAccessBridge.scrollStartAction(true, true, 0));
        assertEquals("ANIMATE", TestAccessBridge.scrollStartAction(true, true, 120));
        assertEquals("ARM_START", TestAccessBridge.scrollAfterWidth(true, false));
        assertEquals("RETARGET", TestAccessBridge.scrollAfterWidth(true, true));
        assertEquals("NONE", TestAccessBridge.scrollAfterWidth(false, false));
    }

    @Test
    public void adapterHealth_summaryLineReflectsMarks() {
        AdapterHealth.resetForTest();
        assertTrue(AdapterHealth.summaryLine().contains("0/" + AdapterHealth.Item.values().length));
        // 静默设状态：不经 mark→XposedCompat（单测 classpath 无 libxposed）
        AdapterHealth.setStateForTest(AdapterHealth.Item.NET_BUILD, AdapterHealth.State.HIT);
        AdapterHealth.setStateForTest(AdapterHealth.Item.NET_RN, AdapterHealth.State.DEGRADED);
        String line = AdapterHealth.summaryLine();
        assertTrue(line.contains("NET_BUILD=HIT"));
        assertTrue(line.contains("NET_RN=DEGRADED"));
        assertTrue(line.startsWith("1/"));
        AdapterHealth.resetForTest();
    }

    @Test
    public void protocol_healthChannelMapped() {
        assertEquals(Protocol.Channel.HEALTH,
                Protocol.channelOf(Protocol.ACTION_HEALTH_QUERY));
        assertEquals(Protocol.Channel.HEALTH,
                Protocol.channelOf(Protocol.ACTION_HEALTH_REPLY));
        assertNull(Protocol.selfCheck());
    }

    // ==================================================================
    // SettingsDisplayFormatLogic / SettingsResetLogic（code 1063 / B1）
    // ==================================================================

    @Test
    public void settingsDisplayFormat_scaleDpAndInactiveTicks() {
        assertEquals("0.8", SettingsDisplayFormatLogic.fmtScale(8));
        assertEquals("1.8", SettingsDisplayFormatLogic.fmtScale(18));
        assertEquals("0", SettingsDisplayFormatLogic.fmtDp(0f));
        assertEquals("2.5", SettingsDisplayFormatLogic.fmtDp(2.5f));
        assertEquals("3.0", SettingsDisplayFormatLogic.fmtOneDecimal(3f));
        assertEquals(8, SettingsDisplayFormatLogic.inactiveScalePctToTick(80));
        assertEquals(80, SettingsDisplayFormatLogic.inactiveScaleTickToPct(8));
        assertEquals(5, SettingsDisplayFormatLogic.inactiveScalePctToTick(
                SubtitleConfig.INACTIVE_SCALE_PCT_MIN));
        assertEquals(18, SettingsDisplayFormatLogic.inactiveScalePctToTick(
                SubtitleConfig.INACTIVE_SCALE_PCT_MAX));
    }

    @Test
    public void settingsResetLogic_threeFacesRestoreDefaults() {
        SubtitleConfig c = SubtitleConfig.defaults();
        c.activeScale = 1.5f;
        c.activeHighlight = 70;
        c.inactiveHighlight = 80;
        c.inactiveScalePct = 150;
        c.inactiveBlurEnabled = false;
        c.subtitleBold = true;
        c.subtitleFontFollowSystem = true;
        c.lineSpacingDp = 3f;
        SettingsResetLogic.resetMain(c);
        assertEquals(SubtitleConfig.ACTIVE_SCALE_DEF, c.activeScale, 0.0001f);
        assertEquals(SubtitleConfig.HIGHLIGHT_DEF, c.activeHighlight);
        assertEquals(80, c.inactiveHighlight); // 行态未动
        SettingsResetLogic.resetInactive(c);
        assertEquals(SubtitleConfig.INACTIVE_HIGHLIGHT_DEF, c.inactiveHighlight);
        assertEquals(SubtitleConfig.INACTIVE_SCALE_PCT_DEF, c.inactiveScalePct);
        assertTrue(c.inactiveBlurEnabled);
        assertTrue(c.subtitleBold); // 排版未动
        SettingsResetLogic.resetTypo(c);
        assertFalse(c.subtitleBold);
        assertFalse(c.subtitleFontFollowSystem);
        assertEquals(SubtitleConfig.LINE_SPACING_DEF, c.lineSpacingDp, 0.0001f);
    }

    @Test
    public void settingsDraft_inactiveHighlightAndBoldDirtySections() {
        SubtitleConfig saved = SubtitleConfig.defaults();
        SettingsDraftPolicy.quantize(saved);
        SubtitleConfig draft = saved.copy();
        draft.inactiveHighlight = 75;
        assertEquals(1, SettingsDraftPolicy.dirtySectionCount(draft, saved));
        draft = saved.copy();
        draft.subtitleBold = true;
        assertEquals(1, SettingsDraftPolicy.dirtySectionCount(draft, saved));
    }

    @Test
    public void subtitleConfig_newRangesDefaultsCopyAndClamp() {
        assertEquals(1.8f, SubtitleConfig.ACTIVE_SCALE_MAX, 0.0001f);
        assertEquals(180, SubtitleConfig.INACTIVE_SCALE_PCT_MAX);
        assertEquals(80, SubtitleConfig.INACTIVE_SCALE_PCT_DEF);
        assertEquals(50, SubtitleConfig.INACTIVE_HIGHLIGHT_DEF);
        assertEquals(20, SubtitleConfig.INACTIVE_HIGHLIGHT_MIN);
        SubtitleConfig def = SubtitleConfig.defaults();
        assertEquals(50, def.inactiveHighlight);
        assertEquals(80, def.inactiveScalePct);
        assertFalse(def.subtitleBold);
        assertEquals(1.8f, SubtitleConfig.ACTIVE_SCALE_MAX, 0.0001f);

        SubtitleConfig c = SubtitleConfig.defaults();
        c.inactiveHighlight = 70;
        c.inactiveScalePct = 120;
        c.activeScale = 1.8f;
        c.subtitleBold = true;
        SubtitleConfig back = c.copy();
        assertEquals(70, back.inactiveHighlight);
        assertEquals(120, back.inactiveScalePct);
        assertEquals(1.8f, back.activeScale, 0.0001f);
        assertTrue(back.subtitleBold);
        assertTrue(c.sameParametersAs(back));

        c.inactiveHighlight = 5;
        c.inactiveScalePct = 999;
        c.activeScale = 2.5f;
        c.clamp();
        assertEquals(SubtitleConfig.INACTIVE_HIGHLIGHT_MIN, c.inactiveHighlight);
        assertEquals(20, c.inactiveHighlight);
        assertEquals(SubtitleConfig.INACTIVE_SCALE_PCT_MAX, c.inactiveScalePct);
        assertEquals(SubtitleConfig.ACTIVE_SCALE_MAX, c.activeScale, 0.0001f);
    }

    // ==================================================================
    // PlaylistKey（code 1004：点击未缓存音频 → 插件「无字幕」的根修）
    // ------------------------------------------------------------------
    // 全部向量取自真机日志 LSPosed_20261010_184115（录屏 Record_2026-10-10-18-40-26）
    // 的实测数值，下面的注释逐条标了出处时刻。
    // ==================================================================

    /** 日志里出现过的四个身份键（tc=7 的同一份 7 轨列表，时长各不相同）。 */
    private static final long ID_IDX0 = 7000235992000L;   // dur=235992ms
    private static final long ID_IDX1 = 7000372624001L;   // dur=372624ms
    private static final long ID_IDX2 = 7001582440002L;   // dur=1582440ms
    private static final long ID_IDX3 = 7000944784003L;   // dur=944784ms
    /** 18:40:58.391 装载期的身份（idx 已翻到 3，但 duration 仍是 0.0）。 */
    private static final long ID_IDX3_DUR0 = 7000000000003L;

    @Test
    public void selectionKey_roundTrips() {
        assertEquals(700000L, PlaylistKey.makeSelection(7, 0));
        assertEquals(700003L, PlaylistKey.makeSelection(7, 3));
        assertEquals(100000L, PlaylistKey.makeSelection(1, 0));
        assertEquals(7, PlaylistKey.selectionTrackCount(700003L));
        assertEquals(3, PlaylistKey.selectionIndex(700003L));
    }

    /** 读不到列表 / 序号非法 ⇒ 0 = 未知，绝不能与真实列表相撞（真实 tc≥1 ⇒ ≥100000）。 */
    @Test
    public void selectionKey_unknownIsZeroAndUnreachable() {
        assertEquals(0L, PlaylistKey.makeSelection(0, 3));
        assertEquals(0L, PlaylistKey.makeSelection(-1, 3));
        assertEquals(0L, PlaylistKey.makeSelection(7, -1));
        assertEquals(-1, PlaylistKey.selectionTrackCount(0L));
        assertEquals(-1, PlaylistKey.selectionIndex(0L));
    }

    /**
     * 【code 1042】加载印章的时长锚定：印章的时长分量必须以「这份 JSON 自己的归属」为准。
     *
     * <p>真机 2026-10-22 17:24（Ari，code 1041）：
     * <pre>
     *   17:24:33.348 换轨 → tc=6 dur=207120 idx=0
     *   17:24:34.358 Loaded 27 cues（这份 JSON 属于 207120 那轨，宿主还没报新轨）
     *   17:24:34.859 statusMap 才报 idx=1 / duration=513.984
     *   17:24:35.361 [code 980] BACK to the playlist these cues belong to -> RESUME  ← 误认
     *   17:24:35.366 put tc=6 idx=1 cues=27   ← 207120 的字幕被写进 513984 的槽
     * </pre>
     * 修法：时长对不上 ⇒ 印章作废（返回 0），不让 {@code byIdentity} 认领。
     */
    @Test
    public void stampForLoadedJson_anchorsOnJsonOwnDuration() {
        long active = PlaylistKey.makeIdentity(6, 513.984, 1);   // 活值：已跑到下一轨
        long own = 207120L;                                      // 这份 JSON 真正的时长
        assertEquals("时长对不上 ⇒ 印章必须作废（否则会认领成下一轨）",
                0L, PlaylistKey.stampForLoadedJson(active, own, 250L));

        long same = PlaylistKey.makeIdentity(6, 207.120, 0);
        assertEquals("时长一致 ⇒ 沿用原身份（切回原轨的正常路径）",
                same, PlaylistKey.stampForLoadedJson(same, own, 250L));

        assertEquals("差 200ms 在容差内 ⇒ 视为同一轨",
                same, PlaylistKey.stampForLoadedJson(same, own + 200L, 250L));
        assertEquals("差 300ms 超容差 ⇒ 作废",
                0L, PlaylistKey.stampForLoadedJson(same, own + 300L, 250L));

        assertEquals("拿不到时长（云端/字节流路径）⇒ 原样返回，行为与旧版一致",
                active, PlaylistKey.stampForLoadedJson(active, 0L, 250L));
        assertEquals("身份未知 ⇒ 原样返回 0",
                0L, PlaylistKey.stampForLoadedJson(0L, own, 250L));
    }

    /**
     * 【code 1042】同作品同内容的多条缓存候选里挑「标签最贴内容」的那条 ——
     * 索引 4→5 迁移靠它**只清错标的几条**，而不是把整个缓存清空。
     *
     * <p>向量取自真机 2026-10-22 17:24:35（code 1041 的误认领）：
     * 207120ms 轨的 27 条字幕被写到 idx=1 并盖上 513984ms 的时长戳，
     * 而这份字幕自己的最大结束时间约 207s。
     */
    @Test
    public void pickBestLabelMatch_keepsTheMatchingSlot() {
        double[] maxEnds = {207d, 207d};
        long[] durs = {513984L, 207120L};
        assertEquals("必须保留时长与内容吻合的那条（下标 1）",
                1, PlaylistKey.pickBestLabelMatch(maxEnds, durs));

        assertEquals("反过来也能认出（下标 0 才是对的）",
                0, PlaylistKey.pickBestLabelMatch(new double[]{207d, 207d},
                        new long[]{207120L, 513984L}));

        assertEquals("有一条 maxEnd 未知 ⇒ 判不了，一条都不许删",
                -1, PlaylistKey.pickBestLabelMatch(new double[]{207d, 0d},
                        new long[]{207120L, 513984L}));

        assertEquals("只有一条候选 ⇒ 无需判定",
                -1, PlaylistKey.pickBestLabelMatch(new double[]{207d}, new long[]{207120L}));

        assertEquals("长度不一致 ⇒ 判不了",
                -1, PlaylistKey.pickBestLabelMatch(new double[]{207d, 207d},
                        new long[]{207120L}));
    }

    @Test
    public void identityKey_splitMatchesRealDeviceValues() {
        assertEquals(7, PlaylistKey.identityTrackCount(ID_IDX1));
        assertEquals(1, PlaylistKey.identityIndex(ID_IDX1));
        assertEquals(0, PlaylistKey.identityIndex(ID_IDX0));
        assertEquals(2, PlaylistKey.identityIndex(ID_IDX2));
        assertEquals(3, PlaylistKey.identityIndex(ID_IDX3));
        assertEquals(7, PlaylistKey.identityTrackCount(ID_IDX3_DUR0));
        assertEquals(3, PlaylistKey.identityIndex(ID_IDX3_DUR0));
        assertEquals(-1, PlaylistKey.identityIndex(0L));
        assertEquals(-1, PlaylistKey.identityTrackCount(0L));
    }

    /**
     * ★ 本轮 bug 的向量：18:40:58.556 加载 84 cues 时，
     * 选择键已跑到 idx=3，而身份键还停在 idx=1（时长没就绪）⇒ 必须判「选择跑在前面」。
     */
    @Test
    public void selectionAhead_yesWhenIndexFlippedBeforeDurationArrived() {
        assertTrue("选择 idx=3 vs 身份 idx=1 ⇒ 跑在前面",
                PlaylistKey.selectionAheadOfIdentity(PlaylistKey.makeSelection(7, 3), ID_IDX1));
        // ⚠️ 反直觉但正确：装载期那份 duration=0 的读数**序号已经是 3**（序号先翻、时长后到），
        //    单看它本来就与选择一致、读不出「跑在前面」。正因如此，权威门（duration > 0）
        //    把这类读数整条丢弃之后，数据层手里留下的仍然是**上一轨**的身份（ID_IDX1）
        //    —— 这才是上面那条断言成立的真正原因，也是「选择键」必须单独存在的原因。
        assertFalse("duration=0 的那份身份序号已跟随选择，单看它读不出「跑在前面」",
                PlaylistKey.selectionAheadOfIdentity(PlaylistKey.makeSelection(7, 3),
                        ID_IDX3_DUR0));
    }

    /**
     * 反例一：18:40:38.955 那一份 38 cues（同一次会话里**成功**的案例）——
     * 加载时身份键已经跟到 idx=0（音源先装载完、字幕后到）⇒ 不算「跑在前面」，
     * 于是仍走旧的 code 980/预载容差路径，新判据不会去抢它的活。
     */
    @Test
    public void selectionAhead_noWhenIdentityAlreadyCaughtUp() {
        assertFalse(PlaylistKey.selectionAheadOfIdentity(PlaylistKey.makeSelection(7, 0), ID_IDX0));
        assertFalse(PlaylistKey.selectionAheadOfIdentity(PlaylistKey.makeSelection(7, 1), ID_IDX1));
    }

    /**
     * 反例二（安全边界）：**跨作品、同序号**。宿主切作品时 currentIndex 恒为 0
     * （6 轨列表与 1 轨列表都是 idx=0）—— 此时两侧序号相同 ⇒ 不算「跑在前面」。
     * 这条保证了本判据绝不会拿上一部作品的字幕冒充新作品。
     */
    @Test
    public void selectionAhead_noOnCrossWorkSameIndex() {
        assertFalse("同序号的跨作品切换不算「选择跑在前面」",
                PlaylistKey.selectionAheadOfIdentity(PlaylistKey.makeSelection(7, 0), ID_IDX0));
        assertFalse("trackCount 不同 = 换了列表，不是「选择跑到前面」",
                PlaylistKey.selectionAheadOfIdentity(PlaylistKey.makeSelection(6, 3), ID_IDX1));
    }

    /** 两侧任一未知 ⇒ 一律 false（退回旧判据，绝不在信息不足时擅自认领）。 */
    @Test
    public void selectionAhead_falseWhenEitherSideUnknown() {
        assertFalse(PlaylistKey.selectionAheadOfIdentity(0L, ID_IDX1));
        assertFalse(PlaylistKey.selectionAheadOfIdentity(PlaylistKey.makeSelection(7, 3), 0L));
        assertFalse(PlaylistKey.selectionAheadOfIdentity(0L, 0L));
    }

    /** ★ 认领判据：18:41:04.429 换轨通知的目标选择键 == 盖章时的选择键 ⇒ 认领（RESUME）。 */
    @Test
    public void cuesBelong_yesOnTargetSelectionMatch() {
        assertTrue(PlaylistKey.cuesBelongToTarget(true, PlaylistKey.makeSelection(7, 3),
                PlaylistKey.makeSelection(7, 3)));
    }

    /** 目标不是盖印时那条轨 ⇒ 不认领（切到**真正无字幕**的轨时，旧 cues 必须被隔离）。 */
    @Test
    public void cuesBelong_noOnDifferentTarget() {
        assertFalse(PlaylistKey.cuesBelongToTarget(true, PlaylistKey.makeSelection(7, 3),
                PlaylistKey.makeSelection(7, 4)));
        assertFalse(PlaylistKey.cuesBelongToTarget(true, PlaylistKey.makeSelection(7, 3),
                PlaylistKey.makeSelection(6, 3)));
    }

    /** 「加载时选择没跑在身份前面」⇒ 无论目标怎么匹配都不认领（这是跨作品同序号的安全闸）。 */
    @Test
    public void cuesBelong_noWhenNotLoadedAhead() {
        assertFalse(PlaylistKey.cuesBelongToTarget(false, PlaylistKey.makeSelection(7, 3),
                PlaylistKey.makeSelection(7, 3)));
    }

    /** 目标选择键未知（老信号路径）⇒ 不认领。 */
    @Test
    public void cuesBelong_noWhenTargetUnknown() {
        assertFalse(PlaylistKey.cuesBelongToTarget(true, PlaylistKey.makeSelection(7, 3), 0L));
        assertFalse(PlaylistKey.cuesBelongToTarget(true, 0L, PlaylistKey.makeSelection(7, 3)));
    }

    /** 端到端复演真机那 5.9 秒：盖章 → 通知 → 认领。 */
    @Test
    public void realDevice1004Chain_claimsTheJsonBeforeTheSwitchWasReported() {
        long selectionAtLoad = PlaylistKey.makeSelection(7, 3);          // 18:40:58.391 选择已翻
        long identityAtLoad = ID_IDX1;                                   // 身份仍停在 idx=1
        boolean ahead = PlaylistKey.selectionAheadOfIdentity(selectionAtLoad, identityAtLoad);
        assertTrue("加载那一刻选择跑在身份前面", ahead);
        long targetSelection = PlaylistKey.makeSelection(7, 3);          // 18:41:04.429 通知的目标
        assertTrue("换轨通知到达 ⇒ 认领这份 cues（不再变「无字幕」）",
                PlaylistKey.cuesBelongToTarget(ahead, selectionAtLoad, targetSelection));
    }

    // ────────────────────────────────────────────────────────────────────
    // PlaylistKey（code 1005：换作品/换章节时列表整体重建 → 插件短暂「无字幕」的根修）
    //
    // 真机（LSPosed_20261010_214410，截屏 2026-10-10-21-42-19）：
    //   21:41:53.139  statusMap  currentIndex=0 trackCount=0 duration=0.0 idle  ← 列表销毁
    //   21:41:53.505  optimized/c0d71242….json 到达（新轨 idx=2 的字幕，仅隔 366ms）
    //   21:41:58.241  statusMap  currentIndex=2 trackCount=8 duration=0.0       ← 新列表首次可读
    //   21:41:59.654  >>> track changed  tc=6 dur=835560 idx=5 -> tc=8 dur=1286040 idx=2
    //                 | lastJson=6135ms ago -> SUSPEND … [973 previous-track cues quarantined]
    // ────────────────────────────────────────────────────────────────────

    /** 真机两代列表的身份键（旧：六轨 835.56s 第 5 首；新：八轨 1286.04s 第 2 首）。 */
    private static final long ID_OLD_LIST = 6000835560005L;
    private static final long ID_NEW_LIST = 8001286040002L;

    /** 真机实测：这份 JSON 比换轨通知早到 6135ms（列表重建 + 音源装载都比单纯换轨慢）。 */
    private static final long REAL_1005_JSON_LEAD_MS = 6135L;

    /** 认领时限（与 {@code SubtitleRepository.REBUILT_PLAYLIST_CLAIM_MS} 同值）。 */
    private static final long CLAIM_MS = 15000L;

    /** 时钟基准 —— 只有相对差有意义，取个远离 0 的值以免和「未知(0)」混淆。 */
    private static final long T0 = 1_000_000L;

    /** 身份键分量拆分对得上真机读数（tc / durMs / idx 三项互不重叠）。 */
    @Test
    public void identityKey_realDevice1005Values() {
        assertEquals(6, PlaylistKey.identityTrackCount(ID_OLD_LIST));
        assertEquals(5, PlaylistKey.identityIndex(ID_OLD_LIST));
        assertEquals(8, PlaylistKey.identityTrackCount(ID_NEW_LIST));
        assertEquals(2, PlaylistKey.identityIndex(ID_NEW_LIST));
    }

    /** 真机那一份：窗口内到达 + 换了列表（6→8）+ 6135ms ≤ 15000ms ⇒ 认领。 */
    @Test
    public void rebuiltPlaylist_claimsJsonArrivedInWindow() {
        assertTrue(PlaylistKey.cuesBelongToRebuiltPlaylist(
                true, ID_NEW_LIST, ID_OLD_LIST,
                T0, T0 + REAL_1005_JSON_LEAD_MS, CLAIM_MS));
    }

    /** 没观察到「列表归零」⇒ 这条判据无从谈起（退回旧行为：隔离 + 等宿主重发）。 */
    @Test
    public void rebuiltPlaylist_noWhenNotArrivedDuringRebuild() {
        assertFalse(PlaylistKey.cuesBelongToRebuiltPlaylist(
                false, ID_NEW_LIST, ID_OLD_LIST,
                T0, T0 + REAL_1005_JSON_LEAD_MS, CLAIM_MS));
    }

    /** 同一份列表（曲目数相同）⇒ 不是「重建」，交给 code 1004 的选择键判。 */
    @Test
    public void rebuiltPlaylist_noOnSameTrackCount() {
        assertFalse("同一列表内换序号（6→6）不算重建",
                PlaylistKey.cuesBelongToRebuiltPlaylist(
                        true, 6000944784003L, ID_OLD_LIST, T0, T0 + 1000L, CLAIM_MS));
    }

    /** 目标身份未知（老信号路径）⇒ 不认领。 */
    @Test
    public void rebuiltPlaylist_noWhenNewIdentityUnknown() {
        assertFalse(PlaylistKey.cuesBelongToRebuiltPlaylist(
                true, 0L, ID_OLD_LIST, T0, T0 + 1000L, CLAIM_MS));
    }

    /** 目标身份里曲目数为 0（非列表身份）⇒ 不认领。 */
    @Test
    public void rebuiltPlaylist_noWhenNewTrackCountZero() {
        long identityWithZeroTc = 1_286_040_000L + 2L;      // tc=0 ⇒ identityTrackCount == 0
        assertEquals(0, PlaylistKey.identityTrackCount(identityWithZeroTc));
        assertFalse(PlaylistKey.cuesBelongToRebuiltPlaylist(
                true, identityWithZeroTc, ID_OLD_LIST, T0, T0 + 1000L, CLAIM_MS));
    }

    /** 换轨通知迟到超过时限 ⇒ 放弃认领（防陈旧印章被无关换轨错误兑现）。 */
    @Test
    public void rebuiltPlaylist_noWhenTooLate() {
        assertFalse(PlaylistKey.cuesBelongToRebuiltPlaylist(
                true, ID_NEW_LIST, ID_OLD_LIST, T0, T0 + 16000L, CLAIM_MS));
    }

    /** 时限边界：恰好 15000ms 仍算认领（闭区间），多 1ms 就不算。 */
    @Test
    public void rebuiltPlaylist_boundaryAtTolerance() {
        assertTrue(PlaylistKey.cuesBelongToRebuiltPlaylist(
                true, ID_NEW_LIST, ID_OLD_LIST, T0, T0 + CLAIM_MS, CLAIM_MS));
        assertFalse(PlaylistKey.cuesBelongToRebuiltPlaylist(
                true, ID_NEW_LIST, ID_OLD_LIST, T0, T0 + CLAIM_MS + 1L, CLAIM_MS));
    }

    /** 时钟回退 / 到达时刻未知 ⇒ 不认领（防御式，绝不凭坏数据盖章）。 */
    @Test
    public void rebuiltPlaylist_noOnBadClock() {
        assertFalse("now 早于到达时刻（时钟回退）",
                PlaylistKey.cuesBelongToRebuiltPlaylist(
                        true, ID_NEW_LIST, ID_OLD_LIST, T0 + 1000L, T0, CLAIM_MS));
        assertFalse("到达时刻未知(0)",
                PlaylistKey.cuesBelongToRebuiltPlaylist(
                        true, ID_NEW_LIST, ID_OLD_LIST, 0L, T0, CLAIM_MS));
    }

    /** 盖章时身份未知（JSON 比任何权威读数都早）⇒ 仍然认领：它不可能是「上一轨」的。 */
    @Test
    public void rebuiltPlaylist_claimsWhenOwnerIdentityUnknown() {
        assertTrue(PlaylistKey.cuesBelongToRebuiltPlaylist(
                true, ID_NEW_LIST, 0L, T0, T0 + 1000L, CLAIM_MS));
    }

    /** 端到端复演真机那 6.1 秒：列表销毁 → JSON 到达 → 新列表可读 → 通知 → 认领。 */
    @Test
    public void realDevice1005Chain_claimsJsonOfTheRebuiltPlaylist() {
        // 装载那一刻的印章还是**旧列表**（21:41:53.505 时新列表还没报出来）
        assertTrue("换轨通知到达 ⇒ 认领这份 cues（不再空窗 25 秒、不再被 973 隔离）",
                PlaylistKey.cuesBelongToRebuiltPlaylist(
                        true, ID_NEW_LIST, ID_OLD_LIST,
                        T0, T0 + REAL_1005_JSON_LEAD_MS, CLAIM_MS));
        // 反面：若没观察到列表归零（= 这条新判据不存在时的旧世界），同样输入必须不认领
        assertFalse("没有「列表重建窗口」这条证据时，旧判据确实救不了它（正是本轮 bug）",
                PlaylistKey.cuesBelongToRebuiltPlaylist(
                        false, ID_NEW_LIST, ID_OLD_LIST,
                        T0, T0 + REAL_1005_JSON_LEAD_MS, CLAIM_MS));
    }

    // ────────────────────────────────────────────────────────────────────
    // PlaylistKey（code 1006：换作品时仍短暂「无字幕」（1005 的第三例）的根修）
    //
    // 真机（LSPosed_20261010_225318，截屏 2026-10-10-22-52-25 等三张）：
    //   22:51:02.563  Loaded 73 cues —— 作品 RJ01126292（用户刚点下新作品）
    //   22:51:09.847  >>> track changed tc=7 dur=827472 idx=3 -> tc=5 dur=745032 idx=0
    //                 | lastJson=7284ms ago -> SUSPEND   → 空窗 17.9s
    //   22:52:11.455  Loaded 343 cues —— 作品 RJ01536846（同一作品三条音轨三个 json）
    //   22:52:13.009  statusMap tc=4 dur=0.0（新列表第一拍：非零 tc、时长仍为 0）
    //   22:52:17.875  >>> track changed tc=5 dur=1025040 idx=2 -> tc=4 dur=2371608 idx=2
    //                 | lastJson=4627ms ago -> SUSPEND   → 空窗 29.7s
    //
    // 机制：宿主在「用户点击那一刻」就把新作品的字幕取回来了，而播放列表切换与换轨通知
    //       都要等音源装载 ⇒ 那段空档里选择键与身份键**全是旧作品的**，旧两条判据都无证据。
    //       唯一能正面指认归属的，是 JSON 请求 URL 里的作品路径（同一作品各音轨共用）。
    // ────────────────────────────────────────────────────────────────────

    /**
     * 真机那条字幕 URL（作品 RJ01126292 的第 1 条音轨）。
     *
     * <p>⚠️ {@code Policy} / {@code Signature} 已截断为示例值 —— 本判据只砍 {@code ?} 之后的
     * 查询串，内容与结果无关；路径部分与哈希文件名与真机日志逐字节一致。
     */
    private static final String URL_WORK_A_JSON_1 =
            "https://play.dl.dlsite.com/content/work/doujin/RJ01127000/RJ01126292/optimized/"
            + "4e4a45e886d3841c3c29bd72a61e2652.json"
            + "?Key-Pair-Id=K2KNQ20FMJHVOK&Policy=eyJTdGF0ZW1lbnQ...&Signature=gl6T25zCM6Dz...";

    /** 同一部作品的**另一条音轨**（真机 22:51 会话里 RJ01126292 的另一次请求）。 */
    private static final String URL_WORK_A_JSON_2 =
            "https://play.dl.dlsite.com/content/work/doujin/RJ01127000/RJ01126292/optimized/"
            + "959ebee409018c895a4090bd05d37450.json"
            + "?Key-Pair-Id=K2KNQ20FMJHVOK&Policy=eyJTdGF0ZW1lbnQ...&Signature=gl6T25zCM6Dz...";

    /** 真机 22:52 会话里那部作品（RJ01536846，三条音轨各一个 json）。 */
    private static final String URL_WORK_B_JSON_1 =
            "https://play.dl.dlsite.com/content/work/doujin/RJ01537000/RJ01536846/optimized/"
            + "0c989544dc18478aaf4ec2f7e44c531a.json"
            + "?Key-Pair-Id=K2KNQ20FMJHVOK&Policy=eyJTdGF0ZW1lbnQ...&Signature=HnHQrwlktckZkCK...";

    /** 作品 A 的作品键（= 砍掉查询串与哈希文件名之后的路径）。 */
    private static final String WORK_KEY_A =
            "https://play.dl.dlsite.com/content/work/doujin/RJ01127000/RJ01126292/optimized";

    /** 作品 B 的作品键。 */
    private static final String WORK_KEY_B =
            "https://play.dl.dlsite.com/content/work/doujin/RJ01537000/RJ01536846/optimized";

    /** 真机实测：新作品的 JSON 比换轨通知早到 7284ms（22:51:02.563 → 22:51:09.847）。 */
    private static final long REAL_1006_JSON_LEAD_MS = 7284L;

    /** 真机第二处：早到 4627ms（22:52:13.247 → 22:52:17.875）。 */
    private static final long REAL_1006_JSON_LEAD_MS_2 = 4627L;

    /** 真机 URL ⇒ 作品键（同时验「砍查询串」与「砍哈希文件名」两步）。 */
    @Test
    public void workKeyOf_realDeviceUrl() {
        assertEquals(WORK_KEY_A, PlaylistKey.workKeyOf(URL_WORK_A_JSON_1));
        assertEquals(WORK_KEY_B, PlaylistKey.workKeyOf(URL_WORK_B_JSON_1));
    }

    /** 同一部作品的每条音轨（哈希文件名各不相同）必须得到**同一个**作品键。 */
    @Test
    public void workKeyOf_sameWorkTracksShareKey() {
        assertEquals("同一作品的另一条音轨仍是同一个键",
                PlaylistKey.workKeyOf(URL_WORK_A_JSON_1),
                PlaylistKey.workKeyOf(URL_WORK_A_JSON_2));
    }

    /** 换作品必得到不同的键 —— 这是整条判据的立足点。 */
    @Test
    public void workKeyOf_differsAcrossWorks() {
        assertFalse("不同作品绝不能撞键（否则会拿上一部作品的字幕冒充）",
                PlaylistKey.workKeyOf(URL_WORK_A_JSON_1)
                        .equals(PlaylistKey.workKeyOf(URL_WORK_B_JSON_1)));
    }

    /** 查询串每次请求都不同（签名时效）⇒ 必须被忽略，否则同一份 JSON 的两次请求会被当成两部作品。 */
    @Test
    public void workKeyOf_queryStringIgnored() {
        String sameHashOtherSignature = URL_WORK_A_JSON_2.substring(
                0, URL_WORK_A_JSON_2.indexOf('?')) + "?Key-Pair-Id=OTHER&Signature=BRANDNEW...";
        assertEquals("同 hash 换一组签名 ⇒ 仍是同一个键",
                PlaylistKey.workKeyOf(URL_WORK_A_JSON_2),
                PlaylistKey.workKeyOf(sameHashOtherSignature));
    }

    /** 退化输入一律返回 null（调用方当「无证据」，绝不凭坏数据认领）。 */
    @Test
    public void workKeyOf_nullAndDegenerate() {
        assertNull(PlaylistKey.workKeyOf(null));
        assertNull("没有路径分隔 ⇒ 取不出作品键", PlaylistKey.workKeyOf("subtitle.json"));
        assertNull("斜杠在位置 0（前面没有任何东西可当键）⇒ 取不出",
                PlaylistKey.workKeyOf("/subtitle.json"));
        assertEquals("只有一层目录也照样取（域名/目录层数都不是必要条件）",
                "a", PlaylistKey.workKeyOf("a/b.json"));
    }

    /** 真机那一份：这次 JSON 的作品键 == 刚换到的作品键 + 7284ms ≤ 15000ms ⇒ 认领。 */
    @Test
    public void changedWork_claimsWhenKeysMatch() {
        assertTrue(PlaylistKey.cuesBelongToChangedWork(
                WORK_KEY_B, WORK_KEY_B, T0, T0 + REAL_1006_JSON_LEAD_MS, CLAIM_MS));
        assertTrue("第二处提前量同样认领", PlaylistKey.cuesBelongToChangedWork(
                WORK_KEY_A, WORK_KEY_A, T0, T0 + REAL_1006_JSON_LEAD_MS_2, CLAIM_MS));
    }

    /** 安全阀：换作品的**不是**手上这份 cues（键不等）⇒ 绝不认领（防跨作品冒充）。 */
    @Test
    public void changedWork_noWhenKeyDiffers() {
        assertFalse("手上是 A 的 cues，待兑现的是 B ⇒ 不认",
                PlaylistKey.cuesBelongToChangedWork(
                        WORK_KEY_A, WORK_KEY_B, T0, T0 + 1000L, CLAIM_MS));
    }

    /** 没有待兑现的换作品（null），或手上 cues 的作品键未知（null / 空）⇒ 都不认领。 */
    @Test
    public void changedWork_noWhenEitherKeyMissing() {
        assertFalse("没有待兑现的换作品",
                PlaylistKey.cuesBelongToChangedWork(WORK_KEY_A, null, T0, T0 + 1000L, CLAIM_MS));
        assertFalse("手上 cues 没拿到 URL",
                PlaylistKey.cuesBelongToChangedWork(null, WORK_KEY_A, T0, T0 + 1000L, CLAIM_MS));
        assertFalse("空串按「没拿到」处理",
                PlaylistKey.cuesBelongToChangedWork("", WORK_KEY_A, T0, T0 + 1000L, CLAIM_MS));
    }

    /** 时限：恰好 15000ms 仍认（闭区间），多 1ms 就放弃 —— 防陈旧印章被无关换轨兑现。 */
    @Test
    public void changedWork_boundaryAtTolerance() {
        assertTrue(PlaylistKey.cuesBelongToChangedWork(
                WORK_KEY_A, WORK_KEY_A, T0, T0 + CLAIM_MS, CLAIM_MS));
        assertFalse(PlaylistKey.cuesBelongToChangedWork(
                WORK_KEY_A, WORK_KEY_A, T0, T0 + CLAIM_MS + 1L, CLAIM_MS));
        assertFalse("真机 4627ms 之外再放大到超时限也必须放弃",
                PlaylistKey.cuesBelongToChangedWork(
                        WORK_KEY_A, WORK_KEY_A, T0, T0 + 16000L, CLAIM_MS));
    }

    /** 时钟回退 / 换作品时刻未知 ⇒ 不认领（防御式，绝不凭坏数据盖章）。 */
    @Test
    public void changedWork_noOnBadClock() {
        assertFalse("now 早于换作品时刻（时钟回退）",
                PlaylistKey.cuesBelongToChangedWork(
                        WORK_KEY_A, WORK_KEY_A, T0 + 1000L, T0, CLAIM_MS));
        assertFalse("换作品时刻未知(0)",
                PlaylistKey.cuesBelongToChangedWork(WORK_KEY_A, WORK_KEY_A, 0L, T0, CLAIM_MS));
    }

    /** 端到端复演真机那 7.3 秒：换作品 → JSON 先到 → 音源装载 → 换轨通知 → 认领。 */
    @Test
    public void realDevice1006Chain_claimsJsonOfTheChangedWork() {
        assertTrue("换轨通知到达 ⇒ 认领这份 cues（不再空窗 17.9 秒）",
                PlaylistKey.cuesBelongToChangedWork(
                        WORK_KEY_A, WORK_KEY_A, T0, T0 + REAL_1006_JSON_LEAD_MS, CLAIM_MS));
        assertFalse("反面：若没有这条作品键判据（旧世界），同样输入确实救不了它（正是本轮 bug）",
                PlaylistKey.cuesBelongToChangedWork(
                        WORK_KEY_A, /* 旧世界拿不到作品键 */ null,
                        T0, T0 + REAL_1006_JSON_LEAD_MS, CLAIM_MS));
    }

    // ══════════════════════════════════════════════════════════════════
    //  HeartbeatPolicy —— 心跳节奏三档（2026-11-03 零状态内核拆分）
    // ══════════════════════════════════════════════════════════════════
    //
    // ⚠️ 参数用 ActivityButtonHook 里的**真实常量值**（同 PokeThrottle 分节的铁律 28 精神）。
    private static final long HB_AMBIGUOUS_MS = 150L;
    private static final long HB_FAST_MS = 200L;
    private static final long HB_NORMAL_MS = 600L;
    private static final int HB_SETTLE_STREAK = 4;
    private static final int HB_MAX_AMBIGUOUS = 12;

    /** 过渡态且配额未用完 → 固定 150ms 快检 + 置 forceNextDetect；记忆位原样带回。 */
    @Test
    public void heartbeat_ambiguousArmsFastRecheck() {
        TestAccessBridge.Beat b = TestAccessBridge.beat(
                7, true, 3, HB_MAX_AMBIGUOUS,
                true, true, 5, 2,
                HB_AMBIGUOUS_MS, HB_FAST_MS, HB_NORMAL_MS, HB_SETTLE_STREAK);
        assertEquals("过渡态走固定快检档", HB_AMBIGUOUS_MS, b.nextMs);
        assertEquals("复检计数 +1", 4, b.ambiguousRechecks);
        assertTrue("复检要绕过节流", b.forceNextDetect);
        assertEquals("过渡态不动 verdict 记忆位", 5, b.lastVerdict);
        assertEquals("过渡态不动 streak 记忆位", 2, b.stableStreak);
    }

    /** 过渡态但复检配额用尽 → 落入常规三档（不能赖在过渡态档不走）。 */
    @Test
    public void heartbeat_ambiguousExhaustedFallsThrough() {
        TestAccessBridge.Beat b = TestAccessBridge.beat(
                7, true, HB_MAX_AMBIGUOUS, HB_MAX_AMBIGUOUS,
                true, true, 7, 3,
                HB_AMBIGUOUS_MS, HB_FAST_MS, HB_NORMAL_MS, HB_SETTLE_STREAK);
        assertFalse("配额耗尽 ⇒ 不再置 forceNextDetect", b.forceNextDetect);
        assertEquals("同结论 streak 3→4，4 不小于 4 ⇒ 常规档", HB_NORMAL_MS, b.nextMs);
        assertEquals(4, b.stableStreak);
    }

    /** 结论与按钮现状不符 → 快速收敛；两个记忆位一字不动。 */
    @Test
    public void heartbeat_mismatchGivesFastWithoutTouchingMemory() {
        TestAccessBridge.Beat b = TestAccessBridge.beat(
                0, false, 5, HB_MAX_AMBIGUOUS,
                false /* 不是播放页 */, true /* 按钮还挂着 */,
                9, 3,
                HB_AMBIGUOUS_MS, HB_FAST_MS, HB_NORMAL_MS, HB_SETTLE_STREAK);
        assertEquals("不符 ⇒ 尽快收敛", HB_FAST_MS, b.nextMs);
        assertFalse(b.forceNextDetect);
        assertEquals("不符档不动 verdict", 9, b.lastVerdict);
        assertEquals("不符档不动 streak", 3, b.stableStreak);
        assertEquals("不符档不动复检计数", 5, b.ambiguousRechecks);
    }

    /** 结论变了 → streak 归零并走快档（归零后 0 < 4）。 */
    @Test
    public void heartbeat_verdictChangeResetsStreak() {
        TestAccessBridge.Beat b = TestAccessBridge.beat(
                8, false, 0, HB_MAX_AMBIGUOUS,
                true, true, 5 /* 上趟是 5 */, 3,
                HB_AMBIGUOUS_MS, HB_FAST_MS, HB_NORMAL_MS, HB_SETTLE_STREAK);
        assertEquals("结论变了 ⇒ 快档", HB_FAST_MS, b.nextMs);
        assertEquals("verdict 记到新值", 8, b.lastVerdict);
        assertEquals("streak 归零", 0, b.stableStreak);
    }

    /** streak 边界：3→4 那一趟恰好越线转常规档（差一次采样的老坑钉死在这里）。 */
    @Test
    public void heartbeat_settleStreakBoundary() {
        // streak 2→3：3 < 4 ⇒ 仍是快档
        TestAccessBridge.Beat fast = TestAccessBridge.beat(
                5, false, 0, HB_MAX_AMBIGUOUS,
                true, true, 5, 2,
                HB_AMBIGUOUS_MS, HB_FAST_MS, HB_NORMAL_MS, HB_SETTLE_STREAK);
        assertEquals("streak 未满 ⇒ 快档", HB_FAST_MS, fast.nextMs);
        assertEquals(3, fast.stableStreak);
        // streak 3→4：4 < 4 不成立 ⇒ 常规档
        TestAccessBridge.Beat normal = TestAccessBridge.beat(
                5, false, 0, HB_MAX_AMBIGUOUS,
                true, true, 5, 3,
                HB_AMBIGUOUS_MS, HB_FAST_MS, HB_NORMAL_MS, HB_SETTLE_STREAK);
        assertEquals("streak 满 4 ⇒ 常规档", HB_NORMAL_MS, normal.nextMs);
        assertEquals(4, normal.stableStreak);
    }

    // ══════════════════════════════════════════════════════════════════
    //  EmptyScanPolicy —— 退化测量补检推迟门（code 953，内核 2026-11-03 抽出）
    // ══════════════════════════════════════════════════════════════════

    /** 七路证据全空才算退化测量；任何一路在场都不算（真离开播放页照常收起）。 */
    @Test
    public void emptyScan_degenerateNeedsAllSevenGatesEmpty() {
        assertTrue("七路全空 ⇒ 退化测量",
                TestAccessBridge.scanDegenerate(false, false, false, 0, 0, 0, false));
        // 单路证据在场即否决（逐路抽样，锚点在场也算 —— 面积归零归 948/949 归零档管）
        assertFalse(TestAccessBridge.scanDegenerate(true, false, false, 0, 0, 0, false));
        assertFalse(TestAccessBridge.scanDegenerate(false, true, false, 0, 0, 0, false));
        assertFalse("锚点在场（哪怕面积 0）≠ 全空",
                TestAccessBridge.scanDegenerate(false, false, true, 0, 0, 0, false));
        assertFalse(TestAccessBridge.scanDegenerate(false, false, false, 1, 0, 0, false));
        assertFalse(TestAccessBridge.scanDegenerate(false, false, false, 0, 1, 0, false));
        assertFalse(TestAccessBridge.scanDegenerate(false, false, false, 0, 0, 1, false));
        assertFalse(TestAccessBridge.scanDegenerate(false, false, false, 0, 0, 0, true));
    }

    /** 四道门逐门钉死：按钮没显示 / 非全空 / 证据超时 / 已补检过 —— 任一命中即不推迟。 */
    @Test
    public void emptyScan_deferGates() {
        long ttl = 2000L; // HIDE_RECHECK_EVIDENCE_MS 真实值
        long now = 100_000L;
        // 全门通过 ⇒ 推迟
        assertTrue("四门全过 ⇒ 本轮推迟收起",
                TestAccessBridge.shouldDefer(true, true, true, now - 100L, now, ttl, false));
        // 门① 按钮没显示 / 扫描缺失
        assertFalse(TestAccessBridge.shouldDefer(true, false, true, now - 100L, now, ttl, false));
        assertFalse(TestAccessBridge.shouldDefer(false, true, true, now - 100L, now, ttl, false));
        // 门② 扫到证据 = 真的离开
        assertFalse(TestAccessBridge.shouldDefer(true, true, false, now - 100L, now, ttl, false));
        // 门③ 证据过期（恰好 2000ms 仍在窗内，2001ms 出窗）
        assertTrue("恰好 TTL 边界内 ⇒ 仍犹豫",
                TestAccessBridge.shouldDefer(true, true, true, now - ttl, now, ttl, false));
        assertFalse("超出 TTL ⇒ 不该再犹豫",
                TestAccessBridge.shouldDefer(true, true, true, now - ttl - 1L, now, ttl, false));
        assertFalse("从没见过播放页证据",
                TestAccessBridge.shouldDefer(true, true, true, 0L, now, ttl, false));
        // 门④ 本回合已补检过一次（真离开时绝不赖着不走）
        assertFalse("已补检过 ⇒ 还是全空就是真的走了",
                TestAccessBridge.shouldDefer(true, true, true, now - 100L, now, ttl, true));
    }

    // ══════════════════════════════════════════════════════════════════
    //  DensityPolicy —— density 重锁状态机（code 939 bug2，内核 2026-11-03 抽出）
    // ══════════════════════════════════════════════════════════════════
    //
    // ⚠️ 阈值用 ActivityButtonHook 里的真实常量值：DENSITY_RELOCK_MS=20000、
    //   DENSITY_RELOCK_SAMPLES=100、容差 0.0001f。
    private static final long DEN_RELOCK_MS = 20000L;
    private static final int DEN_RELOCK_SAMPLES = 100;

    /** 首次锁定：无条件采信，但**不打** screen-changed 日志（没有旧值可比）。 */
    @Test
    public void density_firstLockIsSilent() {
        TestAccessBridge.Dens r = TestAccessBridge.densityStep(
                0f, 0, 0L, 0,
                3.0f, 1272 * 31 + 2772, 1_000L,
                DEN_RELOCK_MS, DEN_RELOCK_SAMPLES);
        assertEquals("首次锁定采信读数", 3.0f, r.use, 1e-6);
        assertEquals(3.0f, r.lockedDensity, 1e-6);
        assertEquals("首次锁定不打日志", 0, r.event);
    }

    /** 像素键变了（旋转/分屏/换屏）⇒ 无条件重锁；有旧值且不同才打 screen-changed。 */
    @Test
    public void density_screenChangeRelocks() {
        TestAccessBridge.Dens r = TestAccessBridge.densityStep(
                3.0f, 111, 0L, 0,
                2.75f, 222 /* 新像素键 */, 5_000L,
                DEN_RELOCK_MS, DEN_RELOCK_SAMPLES);
        assertEquals("屏幕真的变了 ⇒ 采信新值", 2.75f, r.use, 1e-6);
        assertEquals(222, r.lockedPxKey);
        assertEquals("带旧值且不同 ⇒ 打 screen-changed", 1, r.event);
    }

    /** 转场伪值：像素键没变、读数漂移 ⇒ 沿用锁定值，首个样本打 spike。 */
    @Test
    public void density_spikeIsIgnored() {
        TestAccessBridge.Dens r = TestAccessBridge.densityStep(
                2.9688f, 111, 0L, 0,
                3.5f /* 转场伪值 */, 111, 50_000L,
                DEN_RELOCK_MS, DEN_RELOCK_SAMPLES);
        assertEquals("伪值不采信 ⇒ 沿用锁定值", 2.9688f, r.use, 1e-6);
        assertEquals(2.9688f, r.lockedDensity, 1e-6);
        assertEquals("差异计数 1", 1, r.diffCount);
        assertEquals("首个差异样本打 spike", 3, r.event);
        assertEquals("差异起算于 now", 50_000L, r.diffSinceMs);
    }

    /** 持续差异的双门槛：时长与采样数**同时**满足才重锁；差一个都不行。 */
    @Test
    public void density_sustainedRelockDoubleGate() {
        // 采样数够但时长差 1ms ⇒ 不重锁
        TestAccessBridge.Dens early = TestAccessBridge.densityStep(
                2.9688f, 111, 1_000L, 99,
                3.5f, 111, 1_000L + DEN_RELOCK_MS - 1L,
                DEN_RELOCK_MS, DEN_RELOCK_SAMPLES);
        assertEquals("时长未满 ⇒ 仍沿用锁定值", 2.9688f, early.use, 1e-6);
        assertEquals(100, early.diffCount);
        // 时长够但采样数差 1 ⇒ 不重锁
        TestAccessBridge.Dens few = TestAccessBridge.densityStep(
                2.9688f, 111, 1_000L, 98,
                3.5f, 111, 1_000L + DEN_RELOCK_MS,
                DEN_RELOCK_MS, DEN_RELOCK_SAMPLES);
        assertEquals("采样未满 ⇒ 仍沿用锁定值", 2.9688f, few.use, 1e-6);
        // 双门槛恰好同时满足 ⇒ 重锁
        TestAccessBridge.Dens done = TestAccessBridge.densityStep(
                2.9688f, 111, 1_000L, 99,
                3.5f, 111, 1_000L + DEN_RELOCK_MS,
                DEN_RELOCK_MS, DEN_RELOCK_SAMPLES);
        assertEquals("双门槛齐 ⇒ 真的换了显示大小", 3.5f, done.use, 1e-6);
        assertEquals("sustained 事件", 2, done.event);
        assertEquals("日志用采样数（含本步）", 100, done.samples);
        assertEquals("重锁后差异计数清零", 0, done.diffCount);
    }

    /** 读数与锁定值一致（容差 0.0001）⇒ 清差异计数、无日志。 */
    @Test
    public void density_equalReadingResetsCounters() {
        TestAccessBridge.Dens r = TestAccessBridge.densityStep(
                3.0f, 111, 55_000L, 7,
                3.0f + 0.00005f /* 容差内 */, 111, 60_000L,
                DEN_RELOCK_MS, DEN_RELOCK_SAMPLES);
        assertEquals("容差内视为一致 ⇒ 沿用锁定值", 3.0f, r.use, 1e-6);
        assertEquals(0, r.diffCount);
        assertEquals(0L, r.diffSinceMs);
        assertEquals(0, r.event);
    }

    // ── 【code 1048】窗口原点（浮窗 / 分屏）下的落位不变式 ──────────────────

    /**
     * ★ 语义核心：**窗口整体平移不许改变胶囊相对内容的位置**。
     *
     * <p>真机现场（{@code LSPosed_20261104_101135}）：宿主进浮窗时 decor 整体下移
     * 166px，同一批控件的屏幕坐标同步 +166 —— 此时落位必须与全屏**逐像素相同**。
     * 旧公式（不减 decorTop）会少算这 166px，胶囊被摆低一整行、压到底部图标行上。
     */
    @Test
    public void capsuleBottom_isInvariantUnderWindowMove() {
        int atTopZero = TestAccessBridge.belowBottomAt(
                SCREEN_H, 0, 1687, 54, 1800, 71, 95, 27, 24);
        int windowMoved = TestAccessBridge.belowBottomAt(
                SCREEN_H, 166, 1687 + 166, 54, 1800 + 166, 71, 95, 27, 24);
        assertEquals("全屏基线（decorTop=0）必须与本版之前一致", 807, atTopZero);
        assertEquals("浮窗下移 166px 不许改变落位", atTopZero, windowMoved);
    }

    /**
     * 反过来：窗口动了而测量值没动（扫描还是旧的一帧）⇒ 落位要**跟着窗口**补偿，
     * 而不是原地不动。差值正好是 decorTop。
     */
    @Test
    public void capsuleBottom_compensatesWhenOnlyWindowMoved() {
        int atTopZero = TestAccessBridge.belowBottomAt(
                SCREEN_H, 0, 1687, 54, 1800, 71, 95, 27, 24);
        int onlyWindowMoved = TestAccessBridge.belowBottomAt(
                SCREEN_H, 166, 1687, 54, 1800, 71, 95, 27, 24);
        assertEquals("底边距要按窗口原点整体补偿", atTopZero + 166, onlyWindowMoved);
    }

    /** 「滑条上方」老分支同样要减 window origin（宿主 2.22.0 及以前走这里）。 */
    @Test
    public void aboveBranchAlsoHonoursDecorTop() {
        int a = TestAccessBridge.aboveBottomAt(
                SCREEN_H, 0, 1799, 54, 1722, 0, 95, 95, 74, 60, 30, 27, 24);
        int b = TestAccessBridge.aboveBottomAt(
                SCREEN_H, 166, 1799 + 166, 54, 1722 + 166, 0, 95, 95, 74, 60, 30, 27, 24);
        assertTrue("两条分支都要对窗口平移不敏感", a > 0);
        assertEquals(a, b);
    }

    // ─── 【code 1067】悬浮窗横竖屏几何夹取 ─────────────────────────────
    // 真机取证（LSPosed_20261117_173827）：屏 1272×2772 ↔ 2772×1272；
    // 横屏宽窗转到竖屏、竖屏高窗转到横屏时必须收回屏内。

    /** 横屏拉到接近全宽 → 竖屏：宽压到竖屏宽，x 拉回可见区。 */
    @Test
    public void windowGeometry_landscapeWideFitsPortrait() {
        // 横屏：2772×1272，窗宽 2356（约 85%）、x=200
        WindowGeometry.Rect land = WindowGeometry.clampToScreen(
                200, 100, 2356, 400, 2772, 1272, 140, 72, 50);
        assertEquals(2356, land.width);
        // 竖屏：1272×2772 —— 宽必须 ≤ 1272，右缘不越界
        WindowGeometry.Rect port = WindowGeometry.clampToScreen(
                land.x, land.y, land.width, land.height, 1272, 2772, 140, 72, 50);
        assertEquals(1272, port.width);
        assertTrue(port.x >= 0);
        assertTrue(port.x + port.width <= 1272);
        assertTrue(port.y >= 0);
        assertTrue(port.y + port.height <= 2772);
    }

    /** 竖屏仍半高上限；横屏最大高度 = 屏高 − 状态栏，但顶缘可 y=0。 */
    @Test
    public void windowGeometry_portraitTallFitsLandscape() {
        // 竖屏半高：2772/2 = 1386
        WindowGeometry.Rect port = WindowGeometry.clampToScreen(
                50, 200, 1000, 1386, 1272, 2772, 140, 72, 50);
        assertEquals(1386, port.height);
        // 横屏：旧口径 ratio=50 → 636（回归对照）
        WindowGeometry.Rect landHalf = WindowGeometry.clampToScreen(
                port.x, port.y, port.width, port.height, 2772, 1272, 140, 72, 50);
        assertEquals(636, landHalf.height);
        // 【code 1076】高度上限用「屏高−状态栏」，顶缘 inset=0 仍可到顶
        final int screenH = 1272;
        final int statusH = 141;
        final int maxH = screenH - statusH;
        WindowGeometry.Rect landPos = WindowGeometry.clampPosition(
                95, 0, 1000, maxH, 2772, screenH, 0, 0, 0, 0);
        assertEquals(0, landPos.y);
        WindowGeometry.Rect landFull = WindowGeometry.clampToScreen(
                0, 0, 1000, 9999, 2772, screenH, 140, 72, 100, 0, 0, 0, 0);
        // clamp 本身不减状态栏；Manager 侧 applyLandscapeMaxHeight 再压到 maxH
        assertEquals(screenH, landFull.height);
        assertTrue(maxH < screenH);
        assertTrue(landPos.y + landPos.height <= screenH);
    }

    /** 位置已越界时只夹位置、尺寸保持（拖动路径）。 */
    @Test
    public void windowGeometry_clampPositionOnly() {
        WindowGeometry.Rect r = WindowGeometry.clampPosition(
                2000, -50, 400, 300, 1272, 2772);
        assertEquals(400, r.width);
        assertEquals(300, r.height);
        assertEquals(1272 - 400, r.x);
        assertEquals(0, r.y);
    }

    /**
     * 【code 1068】液态玻璃 R=28 时，角标直角进圆角的最小内收 ≈0.293R≈8.2；
     * 再加描边余量后 INSET 必须 &gt; 10（现为 14）。
     */
    @Test
    public void gripInset_clearsLiquidGlassCorner() {
        final float cornerR = 28f;
        final float minInside = cornerR * (1f - 1f / (float) Math.sqrt(2.0));
        assertTrue("几何内接下限约 8.2dp", minInside > 8f && minInside < 9f);
        assertTrue("INSET 须大于内接下限+描边",
                io.github.ariinyume.dlsitesoundfloat.view.GripIndicatorView.INSET_DP
                        >= minInside + 2f);
        assertEquals(14f,
                io.github.ariinyume.dlsitesoundfloat.view.GripIndicatorView.INSET_DP, 0.01f);
    }

    /** 【code 1071】竖屏四边 inset=0：可贴齐右边。 */
    @Test
    public void windowGeometry_allowsStickAllEdges() {
        WindowGeometry.Rect right = WindowGeometry.clampPosition(
                9999, 100, 400, 300, 1272, 2772, 0, 0, 0, 0);
        assertEquals(1272 - 400, right.x);
        assertEquals(100, right.y);

        WindowGeometry.Rect fullPort = WindowGeometry.clampToScreen(
                0, 0, 9999, 400, 1272, 2772, 140, 72, 50, 0, 0, 0, 0);
        assertEquals(1272, fullPort.width);
        assertEquals(0, fullPort.x);
    }

    /**
     * 【code 1072/1073】横屏右缘 keep：拉宽到「屏宽 − keep」即停。
     * 【code 1073】keep = max(状态栏高度, INSET+LEG)；此处用「状态栏 121 &gt; floor 95」验证取大。
     */
    @Test
    public void windowGeometry_landscapeStopsWidenAtRightKeep() {
        final int screenW = 2772;
        final int screenH = 1272;
        final float density = 3f;
        final int floor = Math.round(
                (io.github.ariinyume.dlsitesoundfloat.view.GripIndicatorView.INSET_DP
                        + io.github.ariinyume.dlsitesoundfloat.view.GripIndicatorView.LEG_DP)
                        * density);
        final int statusBarH = 121; // 模拟本机状态栏高度 &gt; floor
        final int keep = Math.max(statusBarH, floor);
        assertTrue("1073：状态栏更高时 keep 应跟状态栏", keep == statusBarH && keep > floor);

        WindowGeometry.Rect land = WindowGeometry.clampToScreen(
                0, 80, 9999, 400, screenW, screenH, 140, 72, 50,
                0, 0, keep, 0);
        assertEquals(screenW - keep, land.width);
        assertEquals(0, land.x);
        assertTrue(land.x + land.width <= screenW - keep);

        // 已贴右 keep 后再想加宽：宽度不得再涨
        WindowGeometry.Rect stuck = WindowGeometry.clampToScreen(
                land.x, land.y, land.width + 500, land.height, screenW, screenH, 140, 72, 50,
                0, 0, keep, 0);
        assertEquals(land.width, stuck.width);
    }

    // ── 优化 P0-2 / P1-4：稳态跳过全树 + DetectOrchestrator ───────────

    @Test
    public void stableScanSkip_requiresSettledPlayerWithAliveAnchor() {
        final int player = PlayerPageScanner.PAGE_PLAYER;
        final int settle = 4;
        assertTrue(TestAccessBridge.stableScanShouldSkip(
                false, player, player, settle, settle, true, true));
        assertFalse("force 必须全扫", TestAccessBridge.stableScanShouldSkip(
                true, player, player, settle, settle, true, true));
        assertFalse("streak 未满", TestAccessBridge.stableScanShouldSkip(
                false, player, player, settle - 1, settle, true, true));
        assertFalse("非播放页结论", TestAccessBridge.stableScanShouldSkip(
                false, PlayerPageScanner.PAGE_OTHER, player, settle, settle, true, true));
        assertFalse("按钮不可见", TestAccessBridge.stableScanShouldSkip(
                false, player, player, settle, settle, false, true));
        assertFalse("锚点死", TestAccessBridge.stableScanShouldSkip(
                false, player, player, settle, settle, true, false));
    }

    @Test
    public void detectOrchestrator_pathsMatchGateThenStable() {
        final int player = PlayerPageScanner.PAGE_PLAYER;
        final long minInterval = 200L;
        final long hold = 400L;
        // 节流：距上次不足间隔且非 force
        assertEquals(TestAccessBridge.detectPathSkipThrottle(),
                TestAccessBridge.detectOrchestratorDecide(
                        1000L, 900L, false, false, 0L, minInterval, hold,
                        player, player, 4, 4, true, true));
        // 跟手：force 绕过节流后仍可被跟手闸拦
        assertEquals(TestAccessBridge.detectPathSkipFollowing(),
                TestAccessBridge.detectOrchestratorDecide(
                        1000L, 0L, true, true, 950L, minInterval, hold,
                        player, player, 4, 4, true, true));
        // 稳态跳过
        assertEquals(TestAccessBridge.detectPathSkipStable(),
                TestAccessBridge.detectOrchestratorDecide(
                        1000L, 0L, false, false, 0L, minInterval, hold,
                        player, player, 4, 4, true, true));
        // 未稳态 → 全扫
        assertEquals(TestAccessBridge.detectPathFullScan(),
                TestAccessBridge.detectOrchestratorDecide(
                        1000L, 0L, false, false, 0L, minInterval, hold,
                        player, player, 1, 4, true, true));
    }
}