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

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import io.github.ariinyume.dlsitesoundfloat.config.RemoteConfig;
import io.github.ariinyume.dlsitesoundfloat.config.SubtitleConfig;
import io.github.ariinyume.dlsitesoundfloat.hook.AdapterHealth;
import io.github.ariinyume.dlsitesoundfloat.util.LineSource;
import io.github.ariinyume.dlsitesoundfloat.util.XposedCompat;
import io.github.ariinyume.dlsitesoundfloat.util.LogGate;

public class SubtitleRepository implements LineSource {
    private static SubtitleRepository instance;

    /** 音轨切换时：距上次成功加载字幕 JSON 多久以内，视为「新音轨预加载的字幕」而保留。 */
    private static final long PRELOAD_TOLERANCE_MS = 3500L;
    /**
     * 音轨切换后等多久仍没等到字幕 JSON，就判定「该音轨没有字幕」（无缓存字幕时）。
     *
     * <p>【code 1021】3000 → 1000（Ari 指令）：这个窗口就是「没收到官方字幕之后多久去取本地字幕」
     * 的等待时长 —— 换轨后先挂起、等宿主自己取回的云端 JSON，等到窗口到点还没等到，才由
     * {@link #resolvePendingTrack} 兜底回退本地磁盘缓存（见那里的 `tryResumeFromDisk`）。
     *
     * <p>为什么 1 秒够：真机实测「换轨 → 字幕 JSON 到达」的正常延迟是 115ms 与 345ms，
     * 缓存命中时 ~0.2s ⇒ 1 秒足够把「其实有字幕」的轨整个滤掉，剩下的就地取本地，
     * 把白等的 2 秒还给用户。
     *
     * <p>⚠️ 两处联动约束仍然成立（改值前已复核）：① {@code PlayerSourceHook#INDEX_SUPPRESS_MS}
     * （20000ms）必须**大于**本窗口，否则「上报 → 作废 → 上报」的死循环会复现 —— 20000 ≫ 1000，
     * 余量反而更大；② 提前收窗取 {@code min(NO_SUBTITLE_EARLY_CLOSE_MS, grace)}，本值变小后它与
     * 裁决同时到点，由裁决先行、提前收窗在「已裁决」时直接空转（见 {@link #provisionalEarlyClose}
     * 的卫语句）。
     *
     * <p>⚠️ 盘上没有本轨缓存的另一条分支走的是 {@link #NO_SUBTITLE_GRACE_MS_CACHED}（15000ms）
     * 长窗，**不受本值影响** —— 那条路上没有本地可退，多等是对的。
     */
    private static final long NO_SUBTITLE_GRACE_MS = 1000L;
    /**
     * 【1.21.15 问题 1】进入待确认时**已有缓存 cues** 的情况下，给字幕 JSON 的宽限时间。
     *
     * 原窗口固定 3000ms，而实测新音轨的字幕 JSON 到达延迟跨度极大：缓存命中时 ~0.2s，
     * 冷请求（长时间空闲后首次切轨、要重新发网络请求）可达 11~15.6s。于是
     * 「3s 没等到 JSON ⇒ 该音轨无字幕」这条推断频繁**假阴性** —— 日志实证：
     *   18:20:25.879 判无字幕（cues were 55）→ 18:20:31.355 Loaded 105 cues（同一音轨，5.5s 后到）
     *   17:35:02.521 判无字幕（cues were 81）→ 17:35:07.812 Loaded 152 cues（5.3s 后到）
     *   17:22:02.745 判无字幕（cues were 81）→ 17:22:16.824 Loaded 81 cues（11.1s 后到）
     * 而「进入待确认时已有 cues」本身就说明**这部作品是有字幕的**，值得多等一会儿；
     * cues 本来就是空（用户一直待在无字幕音轨上）则维持**标准窗口**结案，零代价
     * （该标准窗口【code 1021】由 3000ms 收到 1000ms，见 {@link #NO_SUBTITLE_GRACE_MS}）。
     *
     * 【2.1.3 问题 1】10s → 15s：冷请求实测尾部到 15.6s
     * （2026-09-29 日志 `FALSE NEGATIVE ... 1311ms after the verdict` 之外，
     *   历史 11.1s / 15.6s 均 ≥ 10s），10s 仍会漏掉尾部长请求。
     * 既然手上有 cues、本作品已证明有字幕，多等 5s 的代价只是「结论晚一点」，
     * 远小于误报「无字幕」的代价。
     */
    private static final long NO_SUBTITLE_GRACE_MS_CACHED = 15000L;
    /**
     * 【code 942】「提前收窗」：进入待确认后等这么久还没等到字幕 JSON，就先把悬浮窗关掉
     * （provisional —— 只关窗，不裁决）。
     *
     * 动机（2026-09-22 实测）：从有字幕音轨切到无字幕音轨时，裁决窗长达 10s
     * （NO_SUBTITLE_GRACE_MS_CACHED），期间悬浮窗一直挂着显示「无字幕」占位
     * （录屏 21:29:51 至 21:30:00 整 10 秒），被当成「没有自动关闭」。
     * 不能靠缩短裁决窗：实测有字幕轨的 JSON 到达延迟双峰（小于 0.7s 或约 5.5s，历史 12s+），
     * 缩窗会误杀慢 JSON 的真字幕轨。所以把「关窗」从「裁决」里拆出来：
     * 5s 无 JSON 就先关窗（code 942 原为 2s，code 943 放宽到 6s，code 944 收到 4s，
     * 【code 954】Ari 2026-09-26 指令定为 **5s**）；之后 JSON 到了，loadFromJsonArrayInternal
     * 里现成的 autoClosedForNoSubtitle 恢复路径会把窗口开回来。裁决（数据侧）仍按原 grace 走。
     */
    private static final long NO_SUBTITLE_EARLY_CLOSE_MS = 5000L;
    /** 【1.21.15】判「无字幕」后若在这么久内又来字幕 JSON，就把它当假阴性记一笔。 */
    private static final long FALSE_NEGATIVE_REPORT_MS = 60000L;
    /**
     * 播放位置比「待确认开始时的位置」回退这么多毫秒以上，就认为确实重开了一轨
     * （新音轨总是从 0 附近开始播）。
     *
     * v27：用来识别**假换轨** —— 例如在第一轨按「上一首」时 App 是 no-op、音频继续播，
     * 播放位置只增不减。此时不该判定「本音轨无字幕」并关窗。
     */
    private static final long POSITION_RESET_TOLERANCE_MS = 1000L;
    /**
     * 待确认窗口内至少收到这么多次播放位置回调，才敢用「位置没回退」去否定换轨。
     * 否则（暂停中 / 位置不可知）保持旧行为，避免误留上一轨的字幕。
     */
    private static final int PENDING_MIN_POS_SAMPLES = 2;
    /**
     * 屏上文本超过这个长度，就不可能是「一条字幕行」（字幕行都很短）。
     * v18 关键修正：曲目列表页的作品标题形如
     * 「Tr2_【独占欲失控】你不是叫其他人吧？以猫咪的本能与你十指紧…」，
     * 旧版 isKnownSubtitleText() 用**包含匹配**（nl.contains(t) || t.contains(nl)），
     * 于是列表页的长标题会命中字幕库里的短行 → liveLines=1 → 列表页被误判成播放页
     * （这正是「切回前台后非播放页仍显示按钮」的根因）。现在改成**精确相等** + 长度上限。
     */
    private static final int MAX_SUBTITLE_LINE_LEN = 60;

    private final Object lock = new Object();
    private Context appContext;
    private ClassLoader appClassLoader;

    private List<SubtitleCue> cues = new ArrayList<>();
    /** 字幕行的**精确**匹配集合（cue 行 normalize 后的去重集），字幕加载时重建。 */
    private final java.util.Set<String> subtitleLineSet = new java.util.HashSet<>();
    private List<String> currentSubtitles = new ArrayList<>();
    private boolean subtitlesVisible = false;
    private boolean floatingWindowOpen = false;
    /** 会话级：全屏字幕叠加层是否打开（不持久化）。 */
    private boolean fullscreenOpen = false;
    private boolean playerPageVisible = false;

    /** 最近一次成功加载字幕 JSON 的时刻（uptimeMillis）。 */
    private volatile long lastLoadJsonMs = 0L;

    // ---- 音轨切换 / 字幕可用性判定（v17）----
    /** 是否处于「刚换轨、还不知道新音轨有没有字幕」的待确认状态。 */
    private boolean pendingTrackDecision = false;
    /** 待确认开始时的 lastLoadJsonMs 基线；期间若刷新，说明新音轨的字幕到了。 */
    private long pendingBaselineLoadMs = 0L;
    /** 判定令牌：换轨 / 新字幕到达都会自增，使已排队的旧判定作废。 */
    private long pendingToken = 0L;
    /** 悬浮窗是否是被「本音轨无字幕」判定**自动关掉**的（用于字幕晚到后自动恢复）。 */
    private boolean autoClosedForNoSubtitle = false;
    /**
     * 【1.21.16 问题 1】**软裁决**：本音轨判「无字幕」，但**没有销毁 cues**。
     *
     * ── 为什么需要它（1.21.15 的假阴性根因）──
     *
     * 1.21.15 的裁决在「等待期内没有新的字幕 JSON」时，会**清空 cues** 并把它当作
     * 不可逆事实（`cues = new ArrayList<>()`）。实测（2026-09-18 日志）这条推断有两个反例：
     *
     *   - R4（11:17:04.732 换轨）：cues=225 在手，10s 窗到点 JSON 仍未来 → 清 cues + 判无字幕；
     *   - R6（11:32:37.793 换轨）：cues=49 在手（**同一部作品 3.5 秒前刚加载过**），
     *     10s 窗到点 JSON 仍未来 → 清 cues + 判无字幕 → 用户点按钮被
     *     `createButton()` 的 `!hasSubtitles()` 早退吞掉，按钮一直挂「无字幕」。
     *
     * 但「N 秒内没收到 JSON」**不是「不存在」的证据**。实测同一部作品的 JSON 到达延迟
     * 跨度是 **711ms ~ 11973ms**（R1 711ms / R3 5893ms / R2 **11973ms**，已超过 10s 窗）。
     * 既然手上有 cues 就说明**这部作品有字幕资源**，那这次裁决最多只能"降级显示"，
     * 不能销毁数据 —— 否则 JSON 真的来了也没有读者了。
     *
     * 这正是本仓库铁律里那条：**「N 秒超时」不是「不存在」的证据 —— 量不到就只降级显示、
     * 不销毁数据。** 与 1.21.15 修掉的「推断无权改写用户显式表达的状态」是同一类错误。
     *
     * 语义：
     *   - `true`  → 显示层按「无字幕」处理（按钮文字/底色、悬浮窗、状态栏都降级），
     *               但 `cues` / `subtitleLineSet` 原样保留；
     *   - 任何一次新的 `loadFromJson` 成功都会把它清掉（见 loadFromJsonArrayInternal），
     *     于是显示层自动恢复 —— 不需要用户重新进页面。
     */
    private volatile boolean softNoSubtitles = false;
    /** 待确认开始时的播放位置（-1 = 未知）；用于识别「其实没有真的换轨」。 */
    private long pendingStartPosMs = -1L;
    /** 待确认窗口内是否观察到播放位置**回退**（= 确实重开了一轨）。 */
    private boolean pendingSawPositionReset = false;
    /** 待确认窗口内收到的播放位置回调次数。 */
    private int pendingPosSamples = 0;
    /**
     * 【973】本次换轨通知是否来自<b>权威序号门</b>（状态 Map 的 {@code currentIndex} 确实变了）。
     *
     * 为 true 时 {@link #resolvePendingTrack} 不再走「位置回退 / 位置一直往前走 ⇒ 疑似假换轨」那条兜底：
     * 兜底是给<b>老信号路径</b>（按方法名挂换轨方法，信号本身不保证真的换了轨）准备的；
     * 序号门不一样 —— 序号变了就是播放列表的当前项变了。若仍走兜底，真换轨会被撤销，
     * 于是旧 cue 继续渲染 = 用户 2026-10-07 报的「切到无字幕音轨仍显示历史音轨字幕」。
     * ⚠️ 真机实测（2026-10-07 两份日志）SPURIOUS 从未触发，说明这条兜底在序号门上本就不该参与。
     */
    private boolean pendingIndexVerified = false;
    /**
     * 【973】**上一音轨的 cue 不再参与渲染**（数据一个都不删）。
     *
     * ── 为什么光靠清显示层不够（用户 2026-10-07 报的现象）──
     * 换轨瞬间清空 `currentSubtitles` 只能挡住裁决窗那一段（{@code pendingTrackDecision} 期间
     * {@link #getCues()} 返回空）。裁决窗到点、新 JSON 仍没到时，旧实现会把
     * {@code pendingTrackDecision} 放开 —— 于是<b>旧的 cue 列表又开始渲染</b>：
     * 新音轨从 0 秒起播、走到几秒时 {@code computeIndexAtSecondLocked()} 拿旧列表匹配，
     * 就把上一轨的字幕画了出来（截图：`00:04` 显示上一轨的 cue 1）。
     *
     * ── 本标志把「数据保留」与「可否渲染」彻底分开 ──
     *   · {@code cues} / {@code subtitleLineSet} <b>原样保留</b>（防假阴性：JSON 只是晚到，
     *     一到达就能立刻恢复，不需要用户重进页面）；
     *   · 但只要本标志为 true，{@link #getCues()} / {@link #findCurrentCueIndex()} /
     *     {@link #getCurrentSubtitles()} 一律按「空」返回 ⇒ 显示层不可能再画出上一轨的字幕；
     *   · 任何一次新的 {@code loadFromJson} 成功都会清掉它（新 JSON = 新音轨的字幕）；
     *   · 裁决为「假换轨」（SPURIOUS，仅老信号路径）时也清掉（同一轨，本来就没换）。
     *
     * ⚠️ 与 {@link #softNoSubtitles} 的区别：本标志<b>不</b>驱动 {@link #shouldShowNoSubtitles()}，
     * 即<b>不</b>把三处 UI 降级成「无字幕」（那是 2.1.3 明令避免的假阴性观感），只掐掉渲染。
     */
    private boolean previousTrackCuesHidden = false;
    /**
     * 【2.1.3 问题 1】进入待确认时手上**已有** cues（= 本作品此前已证明有字幕）。
     *
     * 真机日志（2.1.2 / code 954）实证两处假阴性：
     *   20:18:40.926 SUSPEND (cues=107, lastJson=1313913ms ago)
     *   20:18:41.427 capsule state: noSub=true                ← 挂起 501ms 后 UI 就变「无字幕」
     *   20:18:50.926 NO subtitles for this track (cues were 107)
     *   20:18:52.237 FALSE NEGATIVE: json arrived 1311ms after the verdict
     *   20:37:30.966 SUSPEND (cues=46, lastJson=**5166ms** ago)  ← 字幕 5.1s 前刚加载过
     *   20:37:31.485 capsule state: noSub=true
     *   20:37:40.968 NO subtitles for this track (cues were 46)
     *
     * 语义：`true` = 本次挂起是「软挂起」——手上数据完好，只是新轨 JSON 还没确认，
     * 显示层**不该**因此降级成「无字幕」。
     * 与 {@link #softNoSubtitles}（裁决后才置位）互补：本字段覆盖**裁决前**的等待期。
     *
     * 【code 960】「不降级」≠「继续显示上一轨的字幕」：2.1.3 的实现是冻结显示，
     *   于是切到**真正无字幕**的轨时旧字幕一直挂着（用例 7.2）。现在改为
     *   **显示层清空、数据保留**（cues / subtitleLineSet 一个都不动），
     *   但**窗口先留着**：实测假阴性是 1311ms / 5.5s / 11.1s，都在裁决窗内，
     *   提前收窗只会给这些「其实有字幕」的轨凭空加一次窗口闪（2.1.3 换来的收益不能丢）。
     *   收窗交给裁决窗到点的 {@code resolvePendingTrack}（软硬一律关），
     *   JSON 晚到时 loadFromJsonArrayInternal 仍会把显示与窗口一起恢复回来。
     */
    private boolean pendingSoftSuspend = false;
    /**
     * 【1.21.15 问题 1】最近一次判「本音轨无字幕」的时刻（uptimeMillis）；0 = 从未。
     * 只用于事后取证：若判完没多久字幕 JSON 又到了，说明这次裁决是**假阴性**，
     * 直接在日志里点名（见 {@link #loadFromJsonArrayInternal}），不用再靠人肉对时间线。
     */
    private volatile long lastNoSubtitleVerdictMs = 0L;
    /**
     * 【980】**宿主当前活跃播放列表的身份**（{@code PlayerSourceHook#makeIdentity} 的三元组打包；
     * 0 = 未知）。由 {@code PlayerSourceHook.onPlaylistStateFromStatusMap} 在每次读到
     * **活跃列表**时推送（幽灵列表 / 闲置 AudioPlayer 已被权威门挡在外面）。
     *
     * <p>只用于给「刚加载的 cues」盖主人印章（见 {@link #cuesOwnerIdentity}），
     * <b>本身不触发任何状态变更</b> —— 避免把宿主的多实例交替读数变成 UI 抖动源。
     */
    private volatile long observedPlaylistIdentity = 0L;
    /**
     * 【980】**手上这份 cues 属于哪份播放列表**（身份同上；0 = 未知 / cues 已销毁）。
     *
     * <p>── 为什么需要它（Ari 2026-10-07 报的「反向切轨残留」）──
     * 宿主对**同一轨**的字幕响应是有缓存的：切走再切回来时它**不会重新发请求**，
     * 于是模块永远等不到新的字幕 JSON。旧实现把「新 JSON 到达」当成唯一恢复路径
     * （{@link #loadFromJsonArrayInternal}），反向切回时就必然卡住：
     * <pre>
     *   22:23:18.215 Loaded 39 cues                    ← 这份 cues 属于轨 tc=7 dur=278.64s idx=0
     *   22:23:38.481 track changed 7→1 → 软挂起，softNoSubtitles=true（三处 UI 变「无字幕」✅ 正确）
     *   22:23:53.483 soft verdict（cues=39 kept，不再渲染）
     *   22:23:58.746 track changed 1→7 → **又是**软挂起 ❌（本轨字幕其实就在手上）
     *   此后宿主复用缓存、不再发 JSON ⇒ **永久**停在「无字幕」
     * </pre>
     * 有了本字段就能识别「这次换轨的目标正是手上 cues 的主人」⇒ 直接恢复渲染
     * （见 {@link #tryResumeFromCache}），完全不必等宿主重发 JSON。
     *
     * <p>写入时机只有两处：① 一次成功的 JSON 加载（盖章）；② 硬裁决销毁 cues（清章）。
     * 换轨时**不动它** —— cues 没变，主人就没变。
     */
    private volatile long cuesOwnerIdentity = 0L;
    /**
     * 【code 1004】宿主**当前选择**的「选择键」{@code (trackCount, currentIndex)}（0 = 未知）。
     *
     * <p>── 为什么比 {@link #observedPlaylistIdentity} 更早可读（本轮 bug 的根修）──
     * 身份键 {@code (trackCount, durationMs, currentIndex)} 里的**时长**要等新音源装载完才有值；
     * 而宿主在切音轨那一瞬间就把 {@code currentIndex} 翻了。真机日志（{@code LSPosed_20261010_184115}）：
     * <pre>
     *   18:40:58.391  currentIndex=1→3  duration=0.0   ← 选择已翻，时长还未知
     *   18:40:58.556  Loaded 84 cues    （= 新轨 idx=3 的字幕，比换轨通知早 5.9s）
     *   18:41:04.430  duration=944.784  ← 时长这才就绪，身份键第一次变化 ⇒ 通知才发出去
     * </pre>
     * ⇒ 时间差里的这份 JSON 盖的是**上一轨**的印章，随后被当成「上一轨的旧数据」隔离
     * ⇒ 永久「无字幕」（宿主不会重发）。选择键补上这段空档：它在 18:40:58.391 就有值了。
     *
     * <p>由 {@code PlayerPositionHook#consume} 在**每一条**活跃列表读数上推送
     * （**含** {@code duration == 0} 的装载期读数 —— 那正是本键存在的意义），
     * 与 {@link #observedPlaylistIdentity} 一样<b>只写一个 volatile 字段、不触发任何状态变更</b>。
     */
    private volatile long observedPlaylistSelection = 0L;
    /**
     * 【code 1048】当前播放列表的**时长指纹**：本列表里各轨已经观测到的时长（{@code idx → durMs}）。
     *
     * <p>唯一用途：当预取池只能靠「时长」推断作品时，用它当<b>反证据</b>
     * （见 {@link CacheIdentity#decide} 的第二道闸）。判据是「候选包必须至少握有本列表
     * 另一条轨的时长」—— 真正属于这个列表的包必然握得住，被 LRU 淘汰后顶替上来的
     * 陌生人则几乎不可能。
     *
     * <p>写入口只有 {@link #noteObservedPlaylistIdentity}（宿主每次读到活跃列表都会推）。
     * {@code idx == 0} 的时长变了就整体重置 —— 那是「换了一部作品但曲目数恰好相同」
     * 的最早可读信号，比 {@code trackCount} 更灵敏。
     */
    private final java.util.Map<Integer, Long> observedDurByIdx = new java.util.HashMap<>();
    /** 指纹当前归属的 {@code trackCount}；{@code -1} = 还没建立。 */
    private volatile int observedFingerprintTc = -1;
    /**
     * 【code 1004】手上这份 cues 在**加载那一刻**宿主选择的是哪条轨（选择键；0 = 未知）。
     *
     * <p>与 {@link #cuesOwnerIdentity} 同生共死（同一次加载盖章、硬裁决一起清），
     * 但**取值时机不同**：身份键在时长就绪前拿到的是旧值，选择键不会。
     */
    private volatile long cuesOwnerSelection = 0L;
    /**
     * 【code 1004】这份 cues 加载时「宿主的选择已跑在身份前面」——见
     * {@link PlaylistKey#selectionAheadOfIdentity}。
     *
     * <p>为 true 且换轨目标的选择键与 {@link #cuesOwnerSelection} 相同 ⇒ 这份 cues **就是新轨的**
     * （宿主早已为新轨取回字幕），直接恢复渲染，不必等它重发（见 {@link PlaylistKey#cuesBelongToTarget}）。
     * 只在**同一列表内换序号**时为 true；跨作品（序号相同）一律 false，避免拿上一部作品的字幕冒充。
     */
    private volatile boolean cuesLoadedAheadOfIdentity = false;
    /**
     * 【code 1005】**列表重建窗口**的起点 —— 最近一次观察到宿主把播放列表整个销毁
     * （{@code trackCount == 0}）的时刻（{@code uptimeMillis}；0 = 不在窗口内）。
     *
     * <p>── 为什么需要它（Ari 2026-10-10 21:42 的第二例「无字幕」）──
     * 上一次（code 1004）修的是**同一列表内换序号**；这一次是**换作品/章节**：
     * <pre>
     *   21:41:53.139  statusMap: currentIndex=0 trackCount=0 duration=0.0 idle   ← 列表已销毁
     *   21:41:53.505  optimized/c0d71242….json 到达（新轨 idx=2 的字幕，仅隔 366ms）
     *   21:41:58.241  statusMap: currentIndex=2 trackCount=8 duration=0.0        ← 新列表第一次可读
     *   21:41:59.654  >>> track changed tc=6 dur=835560 idx=5 -> tc=8 dur=1286040 idx=2
     *                 | lastJson=6135ms ago -> SUSPEND … [973 previous-track cues quarantined]
     * </pre>
     * {@code trackCount == 0} ⇒ 选择键只能取到 0（未知，见 {@link PlaylistKey#makeSelection}），
     * 连 code 1004 那条路都没有证据可用；而新旧列表 {@code trackCount} 不同（6→8）
     * ⇒ {@code selectionAheadOfIdentity} 必然 false（那是防跨作品冒充的安全阀，不能拆）。
     * ⇒ 这份**新轨**字幕被判「上一轨旧数据」隔离 ⇒ 空窗 25s。
     *
     * <p>── 窗口的定义与关闭 ──
     * 起点 = 观察到**某个播放列表实例自己**从非零 {@code trackCount} 掉到 0（{@link #notePlaylistRebuilt}）；
     * 终点 = 活跃列表给出一次**带时长**的完整读数（{@link #notePlaylistLoaded}）。
     * 这段窗口里宿主**旧列表已经不存在了**，此刻返回的字幕 JSON 只可能属于**重建后的新列表**。
     *
     * <p>⚠️【code 1006】两处口径都在本轮改过，原因见 {@link #notePlaylistLoaded}：
     * ① 起点必须是「真边沿」—— {@code trackCount == 0} 是宿主**持续**报的（已结束的幽灵列表
     * 永远这么报，真机 222 条/会话），由 {@code PlayerSourceHook} 按「实例自己掉到 0」去重；
     * ② 终点不能是「非零 trackCount 出现」—— 新列表**第一拍**就报非零，而新作品的字幕 JSON
     * 还在它之后 238ms 才到（真机 22:52:13.009 → 22:52:13.247）。
     */
    private volatile long playlistRebuiltAtMs = 0L;
    /**
     * 【code 1005】手上这份 cues 是否在「列表重建窗口」内到达（见 {@link #playlistRebuiltAtMs}）。
     *
     * <p>为 true ⇒ 换轨通知到达时可以直接认领给新列表，不必等宿主重发（它不会重发）。
     * 与 {@link #cuesOwnerIdentity} 同生共死（同一次加载盖章、硬裁决一起清）。
     */
    private volatile boolean cuesArrivedDuringRebuild = false;
    /**
     * 【code 1005】手上这份 cues 的到达时刻（{@code uptimeMillis}），给重建认领加一道**时间上限**
     * （见 {@link PlaylistKey#cuesBelongToRebuiltPlaylist}）—— 防止陈旧印章被后来的无关换轨错误兑现。
     */
    private volatile long cuesLoadedAtMs = 0L;
    /**
     * 【code 1005】重建窗口内到达的 cues 的最长认领时限：真机实测这份 JSON 比换轨通知早到
     * <b>6135ms</b>（列表重建 + 音源装载都比单纯换轨慢）。取 15s 与软挂起窗
     * （{@code NO_SUBTITLE_GRACE_MS_CACHED}）同量级 —— 超过它，等下去也不会有结果。
     */
    private static final long REBUILT_PLAYLIST_CLAIM_MS = 15000L;
    /**
     * 【code 1006】手上这份 cues 是**哪一部作品**的 —— 由字幕 JSON 的请求 URL 推出的**作品键**
     * （见 {@link PlaylistKey#workKeyOf}；{@code null}/空 = 这次加载没拿到 URL）。
     *
     * <p>── 为什么需要它（Ari 2026-10-10 22:53 的第三例「无字幕」）──
     * 宿主取字幕的时机是**用户点击那一刻**，而播放列表切换与换轨通知都要等音源装载 ——
     * 真机实测这份 JSON 比换轨通知早 <b>4627 / 6419 / 7284ms</b>
     * （{@code LSPosed_20261010_225318}）。这段空档里宿主报的选择键与身份键**全都还是旧作品的**
     * ⇒ code 1004（选择键）与 code 1005（重建窗口）都只能看见「旧作品」，判不对归属；
     * 而窗口本身还会被「已结束的幽灵列表」反复误开（真机 22:50:46~22:53:23 共 222 条）。</p>
     *
     * <p>URL 是唯一能在这段空档里**正面指认**归属的证据：同一部作品的所有音轨共用同一个
     * 作品路径（{@code …/RJ01126292/optimized}），换作品必变。
     * 写入与销毁都与 {@link #cuesOwnerIdentity} 同生共死（同一次加载盖章、硬裁决一起清）。</p>
     */
    private volatile String cuesWorkKey = null;
    /**
     * 【code 1006】上一次拿到作品键的那份 JSON 属于哪一部作品 —— 用来判「这次换作品了没」。
     *
     * <p>与 {@link #cuesWorkKey} 不同：本字段**不随硬裁决清空**（它是历史基线，不是印章），
     * 且只在真的拿到 URL 时更新（拿不到 URL 的加载路径不写入，免得把基线冲成 null
     * 而让下一次加载误判成「换了作品」）。
     */
    private volatile String lastSeenWorkKey = null;
    /**
     * 【code 1006】最近一次「换了作品」的作品键（= 带来这次换作品的那份 cues 的作品键）。
     *
     * <p>只在 {@code 本次加载的作品键 != lastSeenWorkKey} 时写下（见
     * {@link #loadFromJsonArrayInternal}）——那正是「宿主的取字幕动作跨到了另一部作品」。
     * 三处清空：① 一次成功认领（{@link #tryResumeFromCache}）；② 「刚加载过 JSON ⇒ 保留」
     * 那条平静路径（{@link #onTrackChanged}）；③ 硬裁决销毁数据。{@code null} = 没有待兑现的换作品。
     */
    private volatile String workChangeKey = null;
    /** 【code 1006】写下 {@link #workChangeKey} 的时刻（{@code uptimeMillis}；0 = 无）。 */
    private volatile long workChangeAtMs = 0L;
    /**
     * 【code 1006】换作品之后这份 cues 的最长认领时限。与重建窗口
     * （{@link #REBUILT_PLAYLIST_CLAIM_MS}）同量级 —— 真机实测换作品的提前量 4.6~7.3s。
     */
    private static final long WORK_CHANGE_CLAIM_MS = 15000L;

    /**
     * 【code 1042】「这份 JSON 的时长」与「当前活跃列表身份里的时长」相差多少仍算同一轨（ms）。
     *
     * <p>两者同源：预取的时长来自作品文件树 {@code audio.optimized.duration}（秒两位小数），
     * 宿主状态 Map 的 {@code duration} 也是同一个数字（真机 7/7 完全相等，见
     * {@code tryResumeFromPrefetch} 的注释）。留 250ms 只吸收秒→毫秒的取整误差，
     * 而同一作品内两轨的真实时长差远大于它。
     */
    private static final long STAMP_DUR_TOLERANCE_MS = 250L;

    // ---- 【code 1007 / 1012】字幕磁盘缓存（云端优先、本地兜底）----
    /**
     * 【code 1012】待落盘的**云端字幕原文**（及其权威轨标签的暂存位）。
     *
     * <p>为什么不再「加载即落盘」：宿主取字幕的时机是**用户点击那一刻**，比
     * {@code currentIndex} 更新更早（见 {@link PlaylistKey} 类注释）⇒ 加载那一刻读到的
     * 选择键往往还是**上一轨**的，直接拿它当缓存键会把字幕整批标错轨
     * （真机实证：盘上条目的 idx 与 duration 整体错位）。现在改成先暂存，等**权威轨标签**
     * （换轨通知的目标选择键 / 兜底定时器）到了再落盘，见 {@link #flushStagedCache}。
     */
    private volatile String stagedCacheJson = null;
    /** 暂存字幕的作品键（{@code null} = 这条加载路径拿不到 URL）。 */
    private volatile String stagedCacheWorkKey = null;
    /** 暂存字幕的 cue 条数（仅统计/日志）。 */
    private volatile int stagedCacheCues = 0;
    /** 暂存字幕的最大结束时间（秒）—— 落盘后供时长补盖的时间轴交叉校验。 */
    private volatile double stagedCacheMaxEnd = 0d;
    /** 暂存代数：每次新暂存自增，使上一轮的兜底定时器失效（= 天然幂等）。 */
    private volatile long stagedCacheToken = 0L;
    /** 【code 1013】暂存那份 JSON **自己的**轨标签（到达那刻盖的选择键印章）。
     *  <p>兑现时必须用它，而不是兑现时刻的 {@code observedPlaylistSelection} —— 后者在
     *  「暂存后 2.5s 内又换到别的轨」时会变成**另一轨**，把本轨字幕错标到别人头上。
     *  判据见 {@link #onTrackChanged} 的说明：切轨时序号**立刻**翻、新轨 JSON 约 165ms
     *  后才到，所以**到达时刻**的选择键才是权威值。0 = 未知（退回兑现时刻的读数）。 */
    private volatile long stagedCacheSelection = 0L;
    /**
     * 【code 1019】上面那枚印章**是否已知陈旧** —— 在 **JSON 到达那一刻**冻结
     * （{@code stageCacheToDisk}），兑现时**不重读**那几个可变旗标。
     *
     * <p>为真 = 这份 JSON 到达时，手上已经挂着「宿主为**别的作品**取回了字幕」
     * （{@code workChangeKey}）或「播放列表正在重建」（{@code cuesArrivedDuringRebuild}）——
     * 两者都说明**宿主的这次切换还没被报出来**，那一刻读到的选择键必然是旧轨/旧作品的。
     *
     * <p>真机 2026-10-14 15:03:26.718 / 15:04:12.577 实测：JSON 到手时选择键还是旧作品的，
     * 82 毫秒后新列表才报出来。兑现时若照旧用印章，就会把这份字幕标到旧轨上
     * —— 同一份 13086 字节的字幕被写到 tc=4 / tc=9 / tc=6 三个槽位，
     * 之后断网读回 tc=9 那轨放的就是**别的作品的台词**（16:18:19 实测命中）。
     *
     * <p>为假时行为与本版之前**逐字节一致**：一律以到达印章为准（1013 定的规则）。
     * 两条规则不冲突 —— 靠这枚**到达时刻冻结**的证据旗标分流，而不是靠时间先后猜。
     */
    private volatile boolean stagedCacheStampStale = false;
    /** 本轨是否有可用的本地缓存 —— **诊断用**（落盘/换轨后刷新一次，只在翻转时打日志）。 */
    private volatile boolean localCacheAvailable = false;
    /**
     * 【code 1014】本次换轨的**目标键**（身份 + 选择），裁决兜底读盘时用它。
     *
     * <p>为什么不用全局观测值：{@code observedPlaylistIdentity / …Selection} 是宿主最近一次
     * 报出的读数 —— 列表重建、连续快切时它们可能已经指向**别的轨**，兜底就会查不到本轨缓存
     * 而空手而归（真机 2026-10-14 10:25:22 那两次切轨即在此列）。换轨通知的入参才是这次切换的
     * 目标。0 = 该入口给不出（兜底退回观测值）。
     */
    private volatile long pendingTrackIdentity = 0L;
    private volatile long pendingTrackSelection = 0L;
    /**
     * 【code 1007 / Phase 3·URI 通道】最近一次拿到作品键的时刻。
     *
     * <p>只用来判「手上这个作品键还算不算**正证据**」（见 {@link #freshWorkKey()}）：
     * 断网后它是陈旧值、不能拿来否定一次本地命中，否则正常命中会被误拒。
     */
    private volatile long lastSeenWorkKeyAtMs = 0L;
    /** 作品键的新鲜窗口：这段内拿到的作品键才用于「拒绝跨作品命中」（防误伤的边界，见 freshWorkKey）。 */
    private static final long WORK_KEY_FRESH_MS = 3 * 60 * 1000L;
    /**
     * 【code 1012】暂存字幕的**兜底落盘延时**：这么久还没等到权威换轨通知，就用当前观察到的
     * 选择键落盘（那时 selection 早已稳定）。覆盖「首次加载 / 同轨重播」这类没有换轨通知的场景。
     */
    private static final long CACHE_FLUSH_FALLBACK_MS = 2500L;
    /**
     * 【code 1007】最近一次从 {@code loadFromJson(String,...)} 进来的**字幕 JSON 原文**。
     *
     * <p>为什么留一份原文：磁盘缓存要存的是「服务端下发的字节本身」（而不是重新序列化后的
     * 结构），这样断网读回时与在线那份**逐字节一致**。{@link #loadFromJsonArray(JSONArray, String)}
     * 那条入口没有原文（调用方直接给数组）⇒ 值为 null ⇒ 本次不落盘（少存一份，不影响功能）。
     */
    private volatile String lastCacheableJson = null;

    // ---- 播放结束 → 自动关窗（v29）----
    /** Media3 {@code Player} 的播放状态取值（与 App 内部常量对齐）。 */
    private static final int PSTATE_IDLE = 1;
    private static final int PSTATE_BUFFERING = 2;
    private static final int PSTATE_READY = 3;
    private static final int PSTATE_ENDED = 4;
    /** 最近一次收到的播放状态；-1 = 尚未拿到。 */
    private volatile int lastPlaybackState = -1;
    /** 悬浮窗是否是被「播放结束」**自动关掉**的（用于重新开播后自动恢复）。 */
    private boolean autoClosedForPlaybackEnded = false;
    /**
     * 「播放结束」的确认延迟。
     * 自动连播时播放器可能短暂进入 ENDED 后立刻开始下一首，此刻立即关窗会让窗口"闪一下"；
     * 等这段时间过去再复查一次状态，仍是 ENDED 才算真的结束。
     */
    private static final long PLAYBACK_END_CONFIRM_MS = 400L;

    // ---- 播放进度（由 PlayerPositionHook 供数）----
    /** 最近一次播放位置（毫秒）。-1 表示尚未拿到。 */
    private volatile long playbackPositionMs = -1L;
    /** 最近一次被 hook 喂进来的原始值，用于快速去重（无锁快路径）。 */
    private volatile long lastFedMs = -1L;
    /** 按时间轴命中的当前 cue 索引；-1 表示未命中。间隙时保持上一次的值不抖动。 */
    private int currentCueIndex = -1;
    /** 上次做时间轴查找时所在的「秒」，同秒内不重复计算。 */
    private int lastScannedSecond = Integer.MIN_VALUE;
    /**
     * 点击 seek 成功后的短时目标锚：宿主在整秒边界 / 重叠 cue 上可能仍按旧规则选出
     * 另一句，这里先让用户点到的那一句成为当前行，直到真实样本进入它或锚过期。
     * 持有 cue 引用，列表被换掉时天然失配。
     */
    private int seekAnchorIndex = -1;
    private SubtitleCue seekAnchorCue;
    private long seekAnchorUntilMs;

    private final List<Runnable> observers = new ArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /**
     * 【优化 P0-1】同帧 coalesce：多次 {@link #notifyObservers()} 只投递一条主线程任务。
     * {@link #dispatchObservers} 跑完后清掉；与 {@link #observers} 同锁保护。
     */
    private boolean notifyPending;
    private final Runnable notifyDispatch = this::dispatchObservers;
    /**
     * 【code 1007】磁盘缓存的**串行写线程**。
     *
     * <p>为什么单线程：索引文件是「读改写」的，并发写会互相覆盖（且 {@link SubtitleCache}
     * 内部虽有锁，但把它放到调用线程上会让重排/主线程承担 I/O）。单线程串行 = 天然互斥，
     * 且调用方（可能是播放器的高频回调线程）零阻塞。
     */
    private final java.util.concurrent.ExecutorService cacheIo =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "dlfloat-cache-io");
                t.setDaemon(true);
                return t;
            });

    private SubtitleRepository() {
    }

    public static synchronized SubtitleRepository getInstance() {
        if (instance == null) {
            instance = new SubtitleRepository();
        }
        return instance;
    }

    public void init(Context ctx, ClassLoader cl) {
        synchronized (lock) {
            // 【M1 隐患修复】这里只兜底设 appContext —— 只有当 attach 还没把真实宿主
            // Application Context 塞进来时才用传入的 ctx（systemCtx）垫底。
            // 正常时序是 Application#attach → setAppContext(真实宿主 Context) 先于
            // onPackageReady → init(systemCtx)。若这里无条件覆盖，会把真实宿主 Context
            // 又覆盖回 systemCtx，导致 getAppContext() 返回 system 的 Context（悬浮窗/状态栏
            // 桥都会用错 context 类型）。只在空时兜底即可两全：attach 已设则保留，未设则垫底。
            if (this.appContext == null) {
                this.appContext = ctx;
            }
            this.appClassLoader = cl;
        }
    }

    public void setAppContext(Context ctx) {
        synchronized (lock) {
            this.appContext = ctx;
        }
    }

    public Context getAppContext() {
        synchronized (lock) {
            return appContext;
        }
    }

    public ClassLoader getAppClassLoader() {
        synchronized (lock) {
            return appClassLoader;
        }
    }

    // ======================================================================
    // 播放进度 → 当前 cue
    // ======================================================================

    /**
     * 由播放器 Hook 高频调用（可能每秒几十次）。
     * 无锁快路径：值没变直接返回；只在「跨秒」时才做一次区间查找，并仅在命中索引变化时通知观察者。
     */
    public void setPlaybackPositionMs(long ms) {
        if (ms < 0 || ms == lastFedMs) {
            return;
        }
        lastFedMs = ms;
        playbackPositionMs = ms;

        boolean changed = false;
        synchronized (lock) {
            if (pendingTrackDecision) {
                // 待确认期间不参与字幕定位，但要记录「位置是否回退」——
                // 真换轨时新音轨从 0 开始，位置必然大幅回退；假换轨（如第一轨按上一首）
                // 音频照常播，位置只增不减。这条信息给 resolvePendingTrack 当判据。
                pendingPosSamples++;
                if (pendingStartPosMs >= 0 && ms < pendingStartPosMs - POSITION_RESET_TOLERANCE_MS) {
                    pendingSawPositionReset = true;
                }
                return; // 换轨待确认期间不参与定位（避免用旧字幕匹配新音轨的 0 秒）
            }
            int sec = (int) Math.floor(ms / 1000.0);
            if (sec == lastScannedSecond && currentCueIndex >= 0 && seekAnchorCue == null) {
                return; // 同一秒内且已有命中，无需重算
            }
            lastScannedSecond = sec;
            int idx = computeIndexAtSecondLocked(sec);
            // 落在 cue 之间的空隙时不改动索引，保持画面稳定（避免闪烁成「无字幕」）
            if (idx >= 0 && idx != currentCueIndex) {
                currentCueIndex = idx;
                changed = true;
            }
            if (seekAnchorCue != null && idx == seekAnchorIndex) {
                clearSeekAnchorLocked();
            }
        }
        if (changed) {
            notifyObservers();
        }
    }

    public boolean hasPlaybackPosition() {
        return playbackPositionMs >= 0;
    }

    public long getPlaybackPositionMs() {
        return playbackPositionMs;
    }

    /** 最近一次采集到的播放状态（media3 口径）；-1 = 尚未拿到。 */
    public int getPlaybackState() {
        return lastPlaybackState;
    }

    /**
     * 点击 seek 已发出、等待新播放样本期间，用目标 cue 作为显示当前行。
     * 只在 cue 仍是当前列表中的同一个对象时生效，换轨 / 清字幕 / 换列表都会失配。
     */
    public void beginSeekAnchor(int cueIdx, SubtitleCue cue, long untilUptimeMs) {
        boolean started = false;
        synchronized (lock) {
            if (cue != null && cueIdx >= 0 && cueIdx < cues.size()
                    && cues.get(cueIdx) == cue) {
                seekAnchorIndex = cueIdx;
                seekAnchorCue = cue;
                seekAnchorUntilMs = untilUptimeMs;
                started = true;
            }
        }
        if (started) {
            notifyObservers();
        }
    }

    /** 是否有仍在有效期内的点击 seek 目标锚。 */
    public boolean hasActiveSeekAnchor() {
        synchronized (lock) {
            if (!isSeekAnchorAllowedLocked() || !isSeekAnchorValidLocked()) {
                clearSeekAnchorLocked();
                return false;
            }
            return SystemClock.uptimeMillis() < seekAnchorUntilMs;
        }
    }

    private void clearSeekAnchorLocked() {
        seekAnchorIndex = -1;
        seekAnchorCue = null;
        seekAnchorUntilMs = 0L;
    }

    private boolean isSeekAnchorAllowedLocked() {
        try {
            SubtitleConfig c = RemoteConfig.get();
            return c.experimentalEnabled && c.subtitleClickSeekEnabled;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isSeekAnchorValidLocked() {
        return seekAnchorCue != null && seekAnchorIndex >= 0 && seekAnchorIndex < cues.size()
                && cues.get(seekAnchorIndex) == seekAnchorCue;
    }

    /** 必须在持有 lock 的情况下调用。 */
    private int computeIndexAtSecondLocked(int sec) {
        for (int i = 0; i < cues.size(); i++) {
            SubtitleCue c = cues.get(i);
            int s = (int) Math.floor(c.startTime);
            int e = (int) Math.floor(c.endTime);
            if (sec >= s && sec <= e) {
                return i;
            }
        }
        return -1;
    }

    // ======================================================================
    // 加载字幕
    // ======================================================================

    public void loadFromJson(String json) {
        loadFromJson(json, null);
    }

    /**
     * 【code 1006】带「作品键」的入口 —— 归属判定的正证据（见 {@link PlaylistKey#workKeyOf}）。
     *
     * @param workKey 这份 JSON 的请求 URL 推出的作品键；{@code null} = 这条加载路径拿不到 URL
     *                （字节流通道）⇒ 不更新历史基线，也不参与「换作品」判定。
     */
    public void loadFromJson(String json, String workKey) {
        loadFromJson(json, workKey, false, 0L);
    }

    /**
     * 【code 1007】带「来源」的入口 —— 磁盘缓存命中时 {@code fromDisk=true}。
     *
     * <p>{@code fromDisk} 的唯一作用：**跳过回写缓存**（这份内容本来就是从缓存读出来的，
     * 再写一遍既无意义、也会把 {@code used} 时间刷新成「刚用过」而干扰 LRU）。
     *
     * @param workKey 这份 JSON 的请求 URL 推出的作品键；{@code null} = 这条加载路径拿不到 URL
     *                （字节流通道 / 磁盘缓存路径）⇒ 不更新历史基线，也不参与「换作品」判定。
     */
    public void loadFromJson(String json, String workKey, boolean fromDisk) {
        loadFromJson(json, workKey, fromDisk, 0L);
    }

    /**
     * 【code 1042】带「这份 JSON 属于哪一轨的时长」的入口 —— 供两条兜底路径锚定印章。
     *
     * <p>预取池与磁盘缓存都**按时长**取文件，所以它们说得准；云端 / 字节流路径拿不到，
     * 仍走上一个重载（{@code durMsHint = 0} ⇒ 印章行为与旧版一致）。
     * 判据与真机取证见 {@link #stampIdentityForLoadedJson}。
     *
     * @param durMsHint 这份 JSON 所属音轨的时长（毫秒）；{@code <= 0} = 不知道
     */
    public void loadFromJson(String json, String workKey, boolean fromDisk, long durMsHint) {
        try {
            JSONObject root = new JSONObject(json);
            JSONObject data = root.optJSONObject("data");
            if (data == null) {
                data = root;
            }
            JSONArray webvtt = data.optJSONArray("webvtt");
            if (webvtt == null) {
                webvtt = data.optJSONArray("subtitles");
            }
            if (webvtt == null) {
                webvtt = data.optJSONArray("cues");
            }
            if (webvtt == null) {
                webvtt = data.optJSONArray("tracks");
            }
            if (webvtt == null) {
                // 有些接口直接返回数组
                try {
                    JSONArray direct = new JSONArray(json);
                    if (direct.length() > 0 && direct.optJSONObject(0) != null) {
                        webvtt = direct;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (webvtt == null) {
                XposedCompat.log("[DLsiteSoundFloat] loadFromJson: no subtitle array found");
                return;
            }
            if (!fromDisk) {
                lastCacheableJson = json;      // 【code 1007】磁盘缓存要存的是原文
            }
            loadFromJsonArrayInternal(webvtt, workKey, fromDisk, durMsHint);
            XposedCompat.log("[DLsiteSoundFloat] Loaded " + getCues().size() + " cues from JSON"
                    + (fromDisk ? " (local disk cache)"
                            : (workKey != null ? "" : " (no work key on this path)")));
        } catch (Throwable e) {
            XposedCompat.log("[DLsiteSoundFloat] loadFromJson error: " + e.getMessage());
        }
    }

    public void loadFromJsonArray(JSONArray webvtt) {
        loadFromJsonArray(webvtt, null);
    }

    public void loadFromJsonArray(JSONArray webvtt, String workKey) {
        try {
            loadFromJsonArrayInternal(webvtt, workKey, false, 0L);
        } catch (Throwable e) {
            XposedCompat.log("[DLsiteSoundFloat] loadFromJsonArray error: " + e.getMessage());
        }
    }

    /**
     * @param durMsHint 【code 1042】这份 JSON **自己所属音轨**的时长（毫秒；0 = 不知道）。
     *                  预取池与磁盘缓存两条兜底路径都按时长取文件 ⇒ 它们说得准；
     *                  云端 / 字节流路径拿不到 ⇒ 传 0，行为与旧版一致。
     */
    private void loadFromJsonArrayInternal(JSONArray webvtt, String workKey, boolean fromDisk,
                                           long durMsHint)
            throws Exception {
        List<SubtitleCue> newCues = new ArrayList<>();
        // 【1.21.15 问题 1】假阴性取证用的暂存（-1 = 本次没有）
        long falseNegativeLagMs = -1L;
        int falseNegativeCueCount = 0;
        // 【code 1007】字幕最大结束时间（秒）—— 磁盘缓存做「时长补盖」时的时间轴交叉校验用。
        double maxEndSec = 0d;
        // 【code 1053 / A2】时间解析 / cue 装配 → {@link CueStore}。
        for (int i = 0; i < webvtt.length(); i++) {
            JSONObject cue = webvtt.getJSONObject(i);
            String start = cue.optString("start_time", "00:00:00.000");
            String end = cue.optString("end_time", "00:00:00.000");
            JSONArray lines = cue.optJSONArray("subtitles");
            List<String> lineList = new ArrayList<>();
            if (lines != null) {
                for (int j = 0; j < lines.length(); j++) {
                    lineList.add(lines.getString(j));
                }
            }
            SubtitleCue parsed = CueStore.cueOf(start, end, lineList);
            maxEndSec = CueStore.maxEndSec(maxEndSec, parsed.endTime);
            newCues.add(parsed);
        }
        boolean reopened = false;
        // 【1.21.16 问题 1】本次是否撤销了「软裁决」降级显示
        boolean softNoSubtitlesCleared = false;
        // 【973】本次是否撤销了「上一轨 cue 禁止渲染」
        boolean quarantineLifted = false;
        synchronized (lock) {
            cues = newCues;
            // 【980】给这份 cues 盖「主人」印章 = 当前活跃播放列表的身份。
            //   宿主对同一轨的响应有缓存（切走再切回不会重发 JSON），
            //   有了印章才能在切回时直接恢复渲染，见 tryResumeFromCache。
            // 【code 1042】印章的分量要**以这份 JSON 自己为准**（见 stampIdentityForLoadedJson）：
            //   observedPlaylistIdentity 是宿主状态 Map 的活值，会跑在异步到达的 JSON 前面。
            cuesOwnerIdentity = stampIdentityForLoadedJson(observedPlaylistIdentity, durMsHint);
            // 【code 1004】同一时刻再盖一枚**选择键**印章，并记下「盖印时选择是否已跑在身份前面」。
            //   宿主切音轨时 currentIndex 立刻翻，而带时长的身份键要等新音源装载完才更新
            //   （真机实测 18:40:58.391 翻序号 → 18:41:04.430 才有 duration），
            //   而新轨的字幕 JSON 恰恰落在中间（18:40:58.556 到达）。
            //   ⇒ 只看身份键会把这份 JSON 误认成上一轨的旧数据（永久「无字幕」）；
            //     选择键在装载期就有值，能把归属判对（见 PlaylistKey 的说明）。
            cuesOwnerSelection = observedPlaylistSelection;
            cuesLoadedAheadOfIdentity = PlaylistKey.selectionAheadOfIdentity(
                    observedPlaylistSelection, observedPlaylistIdentity);
            // 【code 1006】第三枚印章：这份 JSON 属于**哪一部作品**（URL 里的作品路径）。
            //   宿主取字幕的时机是「用户点击那一刻」，而播放列表切换/换轨通知都要等音源装载
            //   （真机实测提前量 4627 / 6419 / 7284ms）—— 那段空档里宿主报的选择键与身份键
            //   **全是旧作品的**，code 1004/1005 都判不出归属，只有 URL 能正面指认。
            //   「本次作品键 ≠ 上一次的作品键」只有一个解释：宿主的取字幕动作跨到了另一部作品
            //   ⇒ 记下待兑现的换作品（见 ownsCuesForChangedWork 与 PlaylistKey#cuesBelongToChangedWork）。
            if (workKey != null && !workKey.isEmpty()) {
                if (lastSeenWorkKey != null && !lastSeenWorkKey.equals(workKey)) {
                    workChangeKey = workKey;
                    workChangeAtMs = SystemClock.uptimeMillis();
                    XposedCompat.log("[DLsiteSoundFloat] [code 1006] subtitle json came from ANOTHER"
                            + " work -> work change pending (a track change now is that work's)");
                }
                lastSeenWorkKey = workKey;
                cuesWorkKey = workKey;
                // 【code 1007】记下时刻：只有「刚拿到」的作品键才当正证据用于拒绝跨作品命中
                //   （见 freshWorkKey）；断网后它是陈旧值，不能拿来否定一次正常命中。
                lastSeenWorkKeyAtMs = SystemClock.uptimeMillis();
            }
            // 【code 1005】再记两件事，供「换作品（列表整体重建）」场景下的归属判定：
            //   ① 到达时刻 —— 给认领加时间上限，防陈旧印章被后来的无关换轨错误兑现；
            //   ② 到达时「列表重建窗口」是否还开着（宿主报过 trackCount==0 且新列表尚未报出）。
            //      窗口内到达 ⇒ 旧列表已经不存在 ⇒ 这份 JSON 只可能属于**重建后的新列表**。
            //      真机 21:41:53.139（trackCount=0）→ 21:41:53.505（这份 JSON）→ 21:41:58.241
            //      才报出新列表；若没有这条判据，6.1s 后的换轨通知会把它当「上一轨旧数据」隔离。
            cuesLoadedAtMs = SystemClock.uptimeMillis();
            cuesArrivedDuringRebuild = playlistRebuiltAtMs != 0L;
            // v18：重建「字幕行精确匹配集」，供 isKnownSubtitleText() 做 O(1) 精确判定
            // 【code 1053 / A2】匹配集装配 → {@link CueStore#exactLineSet}。
            subtitleLineSet.clear();
            subtitleLineSet.addAll(CueStore.exactLineSet(newCues));
            // 换曲后旧的索引/秒缓存作废；若当前播放位置已知，立刻重算一次
            currentCueIndex = -1;
            lastScannedSecond = Integer.MIN_VALUE;
            // 新字幕到达 → 结束「换轨待确认」，并作废已排队的判定
            pendingTrackDecision = false;
            pendingSoftSuspend = false; // 【2.1.3 问题 1】与挂起同生命周期
            // 【973】新 JSON = 新音轨的字幕 ⇒ 撤销「上一轨 cue 禁止渲染」。
            //   数据从来没删（就是同一份 cues 被换了内容），所以这一步就足够让显示层立刻恢复。
            quarantineLifted = previousTrackCuesHidden;
            previousTrackCuesHidden = false;
            pendingIndexVerified = false;
            pendingToken++;
            pendingStartPosMs = -1L;
            pendingSawPositionReset = false;
            pendingPosSamples = 0;
            if (playbackPositionMs >= 0) {
                int sec = (int) Math.floor(playbackPositionMs / 1000.0);
                lastScannedSecond = sec;
                int idx = computeIndexAtSecondLocked(sec);
                if (idx >= 0) {
                    currentCueIndex = idx;
                }
            }
            // 记录加载时刻，供「换轨是否为新音轨预加载」判断
            lastLoadJsonMs = SystemClock.uptimeMillis();
            // 【1.21.15 问题 1】假阴性取证：刚判完「本音轨无字幕」，字幕 JSON 就来了 ——
            // 说明那次裁决是错的。直接把结论写进日志，省掉事后肉眼对时间线。
            if (lastNoSubtitleVerdictMs > 0L) {
                long verdictLag = lastLoadJsonMs - lastNoSubtitleVerdictMs;
                if (verdictLag >= 0L && verdictLag <= FALSE_NEGATIVE_REPORT_MS) {
                    falseNegativeLagMs = verdictLag;
                    falseNegativeCueCount = newCues.size();
                }
                lastNoSubtitleVerdictMs = 0L;
            }
            // 之前被**自动**关掉的窗口（「疑似无字幕」或 v29 的「播放结束」），
            // 新音轨的字幕其实到了 → 恢复回来（用户手动关的不在此列）
            if (autoClosedForNoSubtitle || autoClosedForPlaybackEnded) {
                autoClosedForNoSubtitle = false;
                autoClosedForPlaybackEnded = false;
                floatingWindowOpen = true;
                reopened = true;
            }
            // 【1.21.16 问题 1】软裁决的解除：字幕到了 = 本音轨确实有字幕 →
            // 撤销降级显示。cues 从未被销毁，所以这一步就足够让按钮/悬浮窗/状态栏全部恢复。
            if (softNoSubtitles) {
                softNoSubtitles = false;
                // 位置可能是旧的（硬裁决路径会清 -1L，软裁决不清）→ 强制重扫当前秒，
                // 让恢复后的第一帧立刻落到正确的那条字幕行上。
                lastScannedSecond = Integer.MIN_VALUE;
                softNoSubtitlesCleared = true;
            }
        }
        if (reopened) {
            XposedCompat.log("[DLsiteSoundFloat] subtitles arrived -> reopen floating window"
                    + " (auto-closed earlier)");
        }
        if (quarantineLifted) {
            XposedCompat.log("[DLsiteSoundFloat] [973] previous-track cues released"
                    + " -> new json arrived, rendering restored");
        }
        // 【1.21.15 问题 1】把假阴性结论点出来：打出这行就说明刚才那次「本音轨无字幕」
        // 是误判 —— 该音轨其实有字幕，只是 JSON 比裁决窗来得更晚。裁决窗时长照这些数据调。
        if (falseNegativeLagMs >= 0L) {
            LogGate.debug("[DLsiteSoundFloat] track decision was a FALSE NEGATIVE:"
                    + " subtitle json arrived " + falseNegativeLagMs
                    + "ms after the \"no subtitles\" verdict"
                    + " -> cues=" + falseNegativeCueCount + " (this track does have subtitles)");
        }
        // 【1.21.16 问题 1】软裁决被撤销：数据从未销毁，显示层就此恢复。
        if (softNoSubtitlesCleared) {
            XposedCompat.log("[DLsiteSoundFloat] soft \"no subtitles\" verdict revoked"
                    + " -> subtitles arrived, cues were kept all along; restoring UI");
        }
        // 【code 1007】落盘缓存（异步）：把这份「已在线抓到」的字幕原文持久化，断网时同轨可读回。
        //   fromDisk=true（这份本来就从缓存读出来的）不回写 —— 既无意义，也会把 LRU 的
        //   lastUsed 刷成「刚用过」而干扰淘汰。
        if (!fromDisk) {
            // 【code 1012】不再立刻落盘：先暂存，等权威轨标签到了再写（见 stageCacheToDisk）。
            stageCacheToDisk(workKey, newCues.size(), maxEndSec);
        }
        notifyObservers();
        // 【code 1078】SUB_TEXT 实时 HIT：浮窗/状态栏走 cue 库时宿主 TextView 常 liveLines=0，
        //   旧口径（扫屏 text∈cues）与仅 HEALTH 查询时的代理都点不亮。cue 成功入库即证明
        //   字幕语义链路可用（同 STATUSBAR 推 LINE / PREFETCH 索引加载的记账方式）。
        if (!newCues.isEmpty()) {
            try {
                AdapterHealth.hit(AdapterHealth.Item.SUB_TEXT,
                        "cues loaded (" + newCues.size()
                                + (fromDisk ? ", disk)" : ")"));
            } catch (Throwable ignored) {
            }
        }
    }

    // ======================================================================
    // 音轨切换 → 字幕可用性判定
    // ======================================================================

    /**
     * 由 PlayerSourceHook 在「切音轨 / 换曲 / 播放列表换项」时调用。
     *
     * 目标：切到没有字幕的音轨时，绝不继续显示上一音轨的缓存字幕。
     *
     * 判定过程（不依赖抓屏、不依赖 App 内部私有状态）：
     *  1) 若刚刚（≤ {@link #PRELOAD_TOLERANCE_MS}）成功加载过字幕 JSON →
     *     基本可认定是新音轨预加载的字幕 → 保留 cues，只重置索引，按新进度重算；
     *  2) 否则进入「待确认」：**立即挂起字幕显示**（cues 不再参与渲染，悬浮窗显示「无字幕」），
     *     避免新音轨从 0 秒开始播上一音轨的字幕。等 {@link #NO_SUBTITLE_GRACE_MS}：
     *       - 期间有新 JSON 到达 → 新音轨有字幕，自动解除挂起并正常显示；
     *       - 期间没有任何 JSON → 判定新音轨无字幕：清空 cues，并**自动关闭悬浮窗**，
     *         播放页按钮随 hasSubtitles()==false 显示「无字幕」。
     *
     * 若窗口是本次判定自动关掉的，之后字幕 JSON 一旦到达会自动把窗口恢复回来
     * （只恢复"自动关掉"的；用户手动关掉的不会被重新打开）。
     *
     * ── v27：**假换轨保护** ──
     * 上面的流程有个前提：调用方只在**真的换轨**时才喊我们。但 `AudioPlaylist.previous()`
     * 这类方法在第一轨上按「上一首」时是 no-op（音频继续播、不跳转），却照样被调用。
     * 于是 3 秒后必然判定「无字幕」→ 清空 cues + 关窗。
     * 除了在 {@link PlayerSourceHook} 侧加「曲目序号二次确认」之外，这里再加一道与
     * App 内部结构无关的兜底：真换轨时新音轨从 0 开始播，**播放位置必然大幅回退**；
     * 若整个待确认窗口内位置只增不减（且确实收到了位置回调），说明没换轨 →
     * 撤销判定、保留 cues、按当前进度重算当前字幕行（日志 `SPURIOUS track change`）。
     */
    public void onTrackChanged(String where) {
        onTrackChanged(where, false, 0L);
    }

    /**
     * 【973】带「换轨来源是否权威」的入口。
     *
     * @param indexVerified true = 来自权威序号门（状态 Map 的 {@code currentIndex} 变了），
     *                      数据层据此跳过「疑似假换轨」的旧兜底，见 {@link #pendingIndexVerified}。
     */
    public void onTrackChanged(String where, boolean indexVerified) {
        onTrackChanged(where, indexVerified, 0L);
    }

    /**
     * 【980】带「目标播放列表身份」的入口 —— 反向切轨残留修复的落点。
     *
     * @param newIdentity 本次换轨<b>目标</b>的播放列表身份（{@code PlayerSourceHook#makeIdentity}）。
     *                    0 = 老信号路径给不出身份，此时行为与本版之前完全一致。
     */
    public void onTrackChanged(String where, boolean indexVerified, long newIdentity) {
        onTrackChanged(where, indexVerified, newIdentity, 0L);
    }

    /**
     * 【code 1004】再带上「目标选择键」的入口 —— 「宿主早已为新轨取回字幕」修复的落点。
     *
     * <p>为什么单靠 {@code newIdentity} 不够（本轮 bug 的根因）：宿主切音轨时
     * {@code currentIndex} 立刻翻，而身份键里的**时长**要等新音源装载完才有值 ——
     * 新轨的字幕 JSON 恰恰落在中间（真机实测 165ms 之后就到了），于是盖印时身份还是旧的。
     * 5.9s 后换轨通知才到，模块就把这份**新轨**的 JSON 当「上一轨的旧数据」隔离掉 ⇒ 永久「无字幕」。
     *
     * @param newSelection 本次换轨<b>目标</b>的选择键
     *                     （{@code PlayerSourceHook#makeSelection}；0 = 老信号路径给不出）。
     */
    public void onTrackChanged(String where, boolean indexVerified, long newIdentity,
                               long newSelection) {
        // 【980 / code 1004】先看这份 cues 是不是「切回的原轨」或「宿主早已为新轨取回的」
        // —— 是就直接恢复渲染，不进挂起/软裁决。
        // 【code 1013】哪怕是「宿主复用自己 JSON 直接恢复」这条早退路径，也要先把待落盘的
        //   字幕兑现掉 —— 否则那条暂存必被下一次暂存的代数令牌作废，永远丢一条缓存。
        boolean resumedFromCache = tryResumeFromCache(where, newIdentity, newSelection);
        // 【code 1012】权威换轨通知到达 —— 把暂存的云端字幕落盘
        //   （轨标签口径见 {@link #flushStagedCache}，code 1013 起以到达印章为准）。
        if (newSelection > 0L) {
            flushStagedCache(newSelection);
        }
        if (resumedFromCache) {
            return;
        }
        // 【code 1012】云端优先：在线时**不**主动读本地 —— 交给下面原流程等宿主的云端 JSON，
        //   只有等不到（见 resolvePendingTrack 的兜底）才回退本地。仅当**已确认离线**时直接读，
        //   免得飞行模式下干等一整个裁决窗（3~15s）才出字幕。
        //   【code 1023】离线时多一条兜底：磁盘缓存没命中就读「作品文件树预取池」
        //   （下载/进作品时已经把整部作品的字幕抓到本地，见 {@code ZiptreePrefetch}）。
        if (isOffline() && (tryResumeFromDisk(where, newIdentity, newSelection)
                || tryResumeFromPrefetch(where, newIdentity, newSelection))) {
            return;
        }
        // 【code 1014】本轨盘上是否已有可用缓存 —— 决定「云端优先」等多久（见下面的 grace 分级）。
        //   有本地垫背就不必为云端苦等长窗。纯内存索引查询，无磁盘 IO。
        final boolean diskFallbackReady = hasDiskCacheFor(newIdentity, newSelection);
        // 【code 1040】预取池里是否已有本轨 JSON —— 同样决定 grace 分级。
        //   原来只看 diskFallbackReady：预取池明明就绪，只要上一轨有 cues 仍要等满 15s
        //   （真机 11:46:55.153 换轨 → 11:47:10.155 才 prefetch HIT，差 15.002s）。
        //   hasCandidate 只查内存索引 + 文件存在性，不读正文，可放在换轨主路径。
        final boolean prefetchFallbackReady =
                io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch.hasCandidate(
                        PlaylistKey.identityDurationMs(newIdentity), freshWorkKey());
        long now = SystemClock.uptimeMillis();
        long token;
        boolean suspended;
        boolean reopenedByTrack = false;
        long ago;
        int cueCount;
        // 【1.21.15 问题 1】本次待确认窗口等多久 —— 有缓存字幕时给慢请求更长时间
        long grace = NO_SUBTITLE_GRACE_MS;
        synchronized (lock) {
            ago = lastLoadJsonMs > 0 ? (now - lastLoadJsonMs) : Long.MAX_VALUE;
            cueCount = cues.size();
            pendingToken++;                 // 作废上一次排队的判定
            token = pendingToken;
            // 【code 1014】记下本次换轨的**目标键**：裁决兜底读盘要用它，而不是全局观测值
            //   （宿主重建列表 / 连续快切时观测值可能已指向别的轨）。
            pendingTrackIdentity = newIdentity;
            pendingTrackSelection = newSelection;
            pendingIndexVerified = indexVerified;   // 【973】本次判定的来源
            lastScannedSecond = Integer.MIN_VALUE;
            // v29：窗口若是被「播放结束」自动关掉的，换轨说明又有新内容要播 → 恢复窗口
            if (autoClosedForPlaybackEnded) {
                autoClosedForPlaybackEnded = false;
                floatingWindowOpen = true;
                reopenedByTrack = true;
            }
            // 【code 1051 / A2】保留 / 挂起 / 软硬 / grace 分级 → {@link TrackDecision}。
            if (TrackDecision.keepRecentJson(ago, PRELOAD_TOLERANCE_MS)) {
                // 刚加载过字幕 JSON：大概率就是新音轨的 → 保留
                pendingTrackDecision = false;
                pendingSoftSuspend = false;
                pendingStartPosMs = -1L;
                pendingSawPositionReset = false;
                pendingPosSamples = 0;
                // 【code 1006】这份 cues 就是刚换到的那一轨的 ⇒ 待兑现的「换作品」已经兑现
                //   （无论它是不是靠作品键认出来的）。落下它，免得被后面的无关换轨重复兑现。
                workChangeKey = null;
                workChangeAtMs = 0L;
                suspended = false;
            } else {
                // 无法确认新音轨是否有字幕 → 挂起显示，稍后判定
                pendingTrackDecision = true;
                pendingBaselineLoadMs = lastLoadJsonMs;
                // 【2.1.3 问题 1】手上已有 cues ⇒ 本作品**已证明有字幕**，本次挂起是软挂起：
                //   不丢抓屏镜像、不让显示层降级成「无字幕」。原实现对两者都无条件执行，
                //   导致挂起瞬间（实测 501ms 后）UI 就从正常跳到「无字幕」并关窗，
                //   而 JSON 往往几百毫秒~十几秒后才到（日志实证 1.3s / 5.5s / 11.1s）。
                //   手上没有 cues 时才按旧口径清镜像（真无字幕作品）。
                pendingSoftSuspend = TrackDecision.softSuspend(cueCount > 0);
                // 【code 960】**两种挂起都清掉抓屏镜像**。
                //   原实现只在硬挂起（手上没 cues）时清，软挂起留着「继续显示」——
                //   于是切到**真正无字幕**的音轨时，上一轨的字幕会一直挂在悬浮窗/状态栏上
                //   （用例 7.2），最长能挂满整个 15s 裁决窗。
                //   现在显示层一律清空：cues / subtitleLineSet **一个都不动**（防假阴性的初衷
                //   原样保留），JSON 晚到时 loadFromJsonArrayInternal 照旧能恢复显示。
                currentSubtitles = new ArrayList<>();
                // 【973】上一轨的 cue 从此**不再参与渲染**（数据一个都不删，见字段说明）。
                //   只清 currentSubtitles 挡不住裁决窗之后 —— 那时 pendingTrackDecision 会被放开，
                //   旧 cues 又变成可渲染的 ⇒ 新轨 0 秒起播会按旧列表匹配出上一轨的字幕。
                previousTrackCuesHidden = true;
                // 【code 975】Ari 2026-10-07 晚真机复测：「从有字幕音轨切换到无字幕音轨时，
                //   原先音轨的字幕还是会保留，**并没有切换到无音轨状态并关掉悬浮窗**」。
                //   ⇒ 换轨瞬间就**立刻**把本音轨按「无字幕」呈现：
                //     ① softNoSubtitles 置位 ⇒ 胶囊/状态卡/悬浮窗三处口径统一变成「无字幕」；
                //     ② 上面的 previousTrackCuesHidden 保证旧 cue 一行都渲染不出来；
                //     ③ 下面（见本方法末尾）软挂起也**排提前收窗**，5 秒内没有新 JSON 就关窗。
                //   ⚠️ 这不是「永久结论」：任何一次字幕 JSON 到达都会由
                //     loadFromJsonArrayInternal 自动清掉 softNoSubtitles 并把窗口开回来，
                //     所以真机上 JSON 晚到 5.5s / 11.1s 的那些轨只表现为「先空后自动恢复」，
                //     不会再出现「旧轨字幕一直挂着」这种**错误内容**。
                softNoSubtitles = true;
                // 记录裁决用的位置基线：真换轨时位置会回退到 0 附近
                pendingStartPosMs = playbackPositionMs;
                pendingSawPositionReset = false;
                pendingPosSamples = 0;
                suspended = true;
                // 【1.21.15 问题 1】窗口分级：手上有缓存 cues = 这部作品有字幕，
                // 大概率只是新音轨的 JSON 还在路上（冷请求实测能拖到 15s），多等一会儿。
                // 【code 1014】**但盘上已有本轨缓存时不必苦等**：云端拿不到还有本地兜底
                //   （见 resolvePendingTrack 末尾），等一个标准窗口就够。
                //   真机实证（2026-10-14 10:25:22，关代理后切轨）：手上握着上一轨的 148 条 cues
                //   ⇒ 走 15000ms 长窗 ⇒ 盘上明明有本轨缓存却干等 15s，Ari 体感「本地字幕用不了」。
                // 【code 1040】预取池已就绪时同样不必苦等：JSON 是本地现成的，云端 1s 内
                //   没来就先用预取，晚到的云端 JSON 仍会覆盖（loadFromJson 自愈路径不变）。
                grace = TrackDecision.graceMs(cueCount > 0, diskFallbackReady,
                        prefetchFallbackReady, NO_SUBTITLE_GRACE_MS, NO_SUBTITLE_GRACE_MS_CACHED);
            }
        }
        XposedCompat.log("[DLsiteSoundFloat] track changed via " + where
                + (indexVerified ? " [index-gate]" : " [legacy-signal]")
                + " | lastJson=" + (ago == Long.MAX_VALUE ? "never" : ago + "ms ago")
                + " | cues=" + cueCount
                + " | pos=" + (playbackPositionMs < 0 ? "?" : playbackPositionMs + "ms")
                + (suspended
                        ? " -> SUSPEND subtitles, wait " + grace + "ms"
                                + (grace > NO_SUBTITLE_GRACE_MS ? " (had cues)" : "")
                                + (pendingSoftSuspend ? " [soft: display cleared, data kept]" : "")
                                + " [973 previous-track cues quarantined]"
                        : " -> recent json, keep cues"));
        if (reopenedByTrack) {
            XposedCompat.log("[DLsiteSoundFloat] new track after playback end -> reopen floating window");
        }
        // 【code 1007】换轨后刷新「本轨有无本地缓存」（按钮据此显隐）。
        refreshLocalCacheAvailability(newIdentity);
        notifyObservers();
        if (suspended) {
            mainHandler.postDelayed(() -> resolvePendingTrack(token), grace);
            // 【code 942】提前收窗：比裁决窗更早把悬浮窗关掉（字幕 JSON 晚到会自动开回来）。
            //
            // 【2.1.3 问题 1 / code 960 折中】软挂起（手上有 cues）**不排**这个任务：
            //   实测假阴性的 JSON 延迟是 1311ms / 5.5s / 11.1s，全部落在 15s 裁决窗内 ——
            //   5s 就关窗只会给这些**其实有字幕**的轨凭空加一次「关窗 → 自动开回」的窗口闪，
            //   而用例 7.2 要的是「立刻不再显示上一轨的字幕」，这点**显示层清空**已经做到了
            //   （见上面 currentSubtitles），根本不需要动窗口。
            //   于是最终时序：换轨 → 立刻清内容 → 窗口留着 → JSON 在裁决窗内到达就原地恢复
            //   （无闪，2.1.3 的收益保住）→ 裁决窗到点仍无 JSON 才由 resolvePendingTrack 收窗。
            //   硬挂起（手上一片空白、真可能无字幕）保留 code 942 的 5s 提前收窗，行为不变。
            // 【code 975】软挂起**也**排提前收窗。
            //   2.1.3 / code 960 的原设计是「软挂起不关窗」，理由是「关窗 = 字幕凭空消失」——
            //   但那个前提在 960 里已经被自己推翻了：**挂起瞬间显示层就已清空**
            //   （currentSubtitles = new ArrayList() + previousTrackCuesHidden），
            //   窗口里本来就是空的，留着它只是「一块空白浮着」。
            //   Ari 2026-10-07 晚明确要求「切换到无音轨状态**并关掉悬浮窗**」⇒ 两种挂起一视同仁。
            //   代价：JSON 在 5s 之后才到（实测 5.5s / 11.1s）的那些轨会「先关窗、JSON 到了再自动开回」，
            //   表现为一次轻微的窗口闪 —— 这是「错误内容一直挂着」与「偶尔闪一下」之间的取舍，
            //   本轮按 Ari 的指令选后者。
            long earlyClose = TrackDecision.earlyCloseDelayMs(NO_SUBTITLE_EARLY_CLOSE_MS, grace);
            mainHandler.postDelayed(() -> provisionalEarlyClose(token), earlyClose);
            if (pendingSoftSuspend) {
                LogGate.debug("[DLsiteSoundFloat] [code 975] soft suspend -> display cleared,"
                        + " window closes in " + earlyClose
                        + "ms unless json arrives (cues=" + cueCount + " kept)");
            }
        }
    }

    /**
     * 【code 1042】给「刚加载的这份 cues」算印章 —— **时长分量以 JSON 自己的归属为准**。
     *
     * <h3>真机现场（Ari 2026-10-22，2.4.1 / code 1041）</h3>
     * <pre>
     *   17:24:33.348 换轨 tc=14 dur=772536 → tc=6 dur=207120 idx=0
     *   17:24:34.357 prefetch HIT dur=207120ms → 32a71c16…json (4957 B)   ← 这份 JSON 属于 207120 那轨
     *   17:24:34.358 Loaded 27 cues from JSON                             ← 印章在此刻盖下
     *   17:24:34.859 statusMap 才报 currentIndex=1 trackCount=6 duration=513.984   ← 晚 500ms
     *   17:24:35.361 track changed tc=6 dur=207120 → tc=6 dur=513984
     *   17:24:35.361 [code 980] BACK to the playlist these cues belong to | cues=27 -> RESUME
     *   17:24:35.366 put tc=6 idx=1 cues=27 bytes=4957                    ← 207120 的字幕写进 513984 的槽
     *   17:24:35.719 stamp duration tc=6 idx=1 dur=513984ms               ← 还盖上了新轨的时长戳
     * </pre>
     * 结果：513984ms 那轨放的是 207120ms 那轨的台词（Ari 截图 17:24:50），而且**写进了缓存**，
     * 此后每次回到这轨都命中这份错的内容。
     *
     * <h3>为什么旧写法会错</h3>
     * 印章取的是 {@link #observedPlaylistIdentity} —— 宿主状态 Map 的**活值**。
     * 而这份 JSON 是异步取回的（预取 / 磁盘 / 云端都一样），到达时宿主可能已经翻到了**下一轨**：
     * 此时印章记下的身份「属于下一轨」，{@code tryResumeFromCache} 的
     * {@code newIdentity == cuesOwnerIdentity} 就必然成立 ⇒ 「切回原轨」被误判 ⇒ 采纳错内容。
     * 也就是说**判据本身没写错，是喂给它的印章脏了**。
     *
     * <h3>本方法的判据</h3>
     * 预取池与磁盘缓存都**按时长**取文件 ⇒ 它们知道这份 JSON 属于哪一轨，{@code durMsHint}
     * 就是那个时长。若它与「当前活跃列表身份里的时长」不一致，说明活值已经跑到别的轨上：
     * <ul>
     *   <li>相差 ≤ {@link #STAMP_DUR_TOLERANCE_MS} ⇒ 同一轨（宿主与预取的时长同源，
     *       真机实测 7/7 完全相等）⇒ 沿用原身份；</li>
     *   <li>相差超出容差 ⇒ <b>印章作废（返回 0）</b>，而不是「拿它重建一个身份」——
     *       {@code trackCount} / {@code currentIndex} 两个分量同样来自那个已经跑偏的活值，
     *       拼出来的身份只是「看着像」，认领时照样会把错的内容放上去。
     *       作废后 {@code tryResumeFromCache} 的 {@code byIdentity} 恒假，交回
     *       {@code bySelection / byRebuild / byWorkChange} 三条**有独立证据**的路径。</li>
     * </ul>
     * 取不到时长（{@code durMsHint <= 0}，云端 / 字节流路径）⇒ 原样返回，行为与本版之前一致。
     */
    private long stampIdentityForLoadedJson(long baseIdentity, long durMsHint) {
        long stamped = PlaylistKey.stampForLoadedJson(baseIdentity, durMsHint,
                STAMP_DUR_TOLERANCE_MS);
        if (stamped == 0L && baseIdentity != 0L) {
            XposedCompat.log("[DLsiteSoundFloat] [code 1042] stamp VOIDED: json belongs to "
                    + durMsHint + "ms but the active playlist identity says "
                    + PlaylistKey.identityDurationMs(baseIdentity)
                    + "ms (host advanced past this json) -> cues will not claim a wrong track");
        }
        return stamped;
    }

    /**
     * 【code 1048】累积/重置「当前播放列表的时长指纹」（{@code idx → durMs}）。
     *
     * <p>三条纪律：
     * <ul>
     *   <li><b>只记带时长的读数</b>：装载期 {@code duration == 0} 的读数会把指纹毒成 0，
     *       而 0 对任何包都「匹配」；</li>
     *   <li><b>{@code trackCount} 变了就整体重置</b>：换列表了，旧指纹不能留；</li>
     *   <li><b>{@code idx == 0} 的时长变了也重置</b>：换了一部作品但曲目数恰好相同 ——
     *       这时 {@code trackCount} 看不出差别，而第 1 轨的时长一定不同（真机这一例：
     *       176231ms vs 1909823ms）。</li>
     * </ul>
     *
     * <p>不触发任何状态变更、不落日志（高频路径）。
     */
    private void noteFingerprint(long identity) {
        if (identity <= 0L) {
            return;
        }
        int tc = PlaylistKey.identityTrackCount(identity);
        int idx = PlaylistKey.identityIndex(identity);
        long dur = PlaylistKey.identityDurationMs(identity);
        if (tc <= 0 || idx < 0 || dur <= 0L) {
            return;
        }
        synchronized (observedDurByIdx) {
            if (tc != observedFingerprintTc) {
                observedDurByIdx.clear();
                observedFingerprintTc = tc;
            }
            Long prevFirst = observedDurByIdx.get(0);
            if (idx == 0 && prevFirst != null && Math.abs(prevFirst - dur) > 250L) {
                observedDurByIdx.clear();     // 同曲目数、不同作品
            }
            observedDurByIdx.put(idx, dur);
        }
    }

    /** 【code 1048】本列表里**除了 {@code idx} 之外**已观测到的时长（指纹判据的入参）。 */
    private long[] otherObservedDurs(int idx) {
        synchronized (observedDurByIdx) {
            if (observedDurByIdx.size() <= 1) {
                return new long[0];
            }
            long[] out = new long[observedDurByIdx.size() - 1];
            int n = 0;
            for (java.util.Map.Entry<Integer, Long> e : observedDurByIdx.entrySet()) {
                if (e.getKey() == null || e.getKey() == idx || e.getValue() == null) {
                    continue;
                }
                if (n < out.length) {
                    out[n++] = e.getValue();
                }
            }
            if (n == out.length) {
                return out;
            }
            long[] trimmed = new long[n];
            System.arraycopy(out, 0, trimmed, 0, n);
            return trimmed;
        }
    }

    /**
     * 【980】由 {@code PlayerSourceHook} 在每次读到<b>活跃播放列表</b>时推送其身份。
     *
     * <p>只用于给新加载的 cues 盖「主人」印章（见 {@link #cuesOwnerIdentity}），
     * <b>不触发任何状态变更</b> —— 宿主会交替读到多个列表实例，若拿它直接驱动 UI，
     * 就会把「多实例读数」变成字幕窗口的抖动源。
     *
     * @param identity 播放列表身份（{@code PlayerSourceHook#makeIdentity}）
     */
    public void noteObservedPlaylistIdentity(long identity) {
        observedPlaylistIdentity = identity;
        // 【code 1048】顺手累积「本列表的时长指纹」—— 它是离线推断作品时的唯一反证据。
        noteFingerprint(identity);
        // 【code 1007】权威读数带时长 ⇒ 给「等待中的缓存条目」补盖身份（副键 → 主键），
        //   它才可能被命中。补盖自带时间轴交叉校验（见 SubtitleCache#stampDuration）。
        if (identity != 0L) {
            long sel = PlaylistKey.makeSelection(
                    PlaylistKey.identityTrackCount(identity), PlaylistKey.identityIndex(identity));
            if (sel != 0L) {
                try {
                    SubtitleCache.get().stampDuration(identity, sel);
                } catch (Throwable t) {
                    // 缓存失败绝不影响主流程
                }
            }
        }
        // 【code 1007】顺带刷新「本轨有无本地缓存」（只在真的翻转时通知观察者）。
        refreshLocalCacheAvailability(identity);
    }

    /**
     * 【980】该身份是不是「手上这份 cues 的主人」—— 是的话，切回它可以直接恢复渲染。
     *
     * <p>无锁读（{@link #cuesOwnerIdentity} 是 volatile）：本方法会被
     * {@code PlayerSourceHook} 的去抖闸门高频调用，不能有任何锁竞争。
     */
    public boolean ownsCuesFor(long identity) {
        return identity != 0L && identity == cuesOwnerIdentity;
    }

    /**
     * 【code 1004】由 {@code PlayerPositionHook} 推送「宿主当前选择」的选择键
     * （{@code PlayerSourceHook#makeSelection}；0 = 未知）。
     *
     * <p>与 {@link #noteObservedPlaylistIdentity} 一样<b>只写一个 volatile 字段</b>，
     * 不触发任何状态变更 —— 它只是给「加载那一刻」留个证据，真正的判定在
     * {@link #loadFromJsonArrayInternal} 与 {@link #tryResumeFromCache} 里。
     *
     * <p>⚠️ 必须在 {@code duration == 0} 的装载期读数上也调用（这正是它的价值所在）：
     * 宿主切音轨时 {@code currentIndex} 先翻、时长后到，新轨字幕 JSON 就落在中间。
     */
    public void noteObservedPlaylistSelection(long selection) {
        if (selection <= 0L) {
            // 非零 trackCount 才会得到非 0 的选择键；真收到 0 就当作「无信息」，不改窗口。
            return;
        }
        observedPlaylistSelection = selection;
        // 【code 1006】这里**不再**关「列表重建窗口」 —— 关窗的职责移给了
        //   {@link #notePlaylistLoaded}（只认带时长的**权威**读数）。
        //   真机铁证（LSPosed_20261010_225318）：宿主每换一次播放列表都会**立刻**报一条
        //   「新列表 tc=4 / duration=0.0」的装载期读数，而新作品的字幕 JSON 还在它之后
        //   （22:52:13.009 报 tc=4 → 22:52:13.247 才 Loaded 343 cues）——
        //   旧写法在这里就把窗口关掉了，于是 2.8 秒后的换轨通知把这份新作品字幕当成
        //   「上一轨旧数据」隔离掉，空了 29.7 秒。
    }

    /**
     * 【code 1006】活跃播放列表给出了一次**带时长**（{@code duration > 0}）的完整读数
     * ⇒ 新列表已经装载完成 ⇒ 关闭「列表重建窗口」（见 {@link #playlistRebuiltAtMs}）。
     *
     * <p>为什么必须用它、而不能用「出现非零 trackCount」：宿主换列表时**第一拍**就报非零
     * {@code trackCount}，但 {@code duration} 仍是 0（音源还没装载），而新作品的字幕 JSON
     * 恰恰落在「报出非零 trackCount」之后（真机 22:52:13.009 → 22:52:13.247）。
     * 只认权威读数，窗口才能盖住这段空档。
     *
     * <p>无锁写（volatile）：由 {@code PlayerSourceHook} 的权威通道调用。
     */
    public void notePlaylistLoaded() {
        if (playlistRebuiltAtMs != 0L) {
            playlistRebuiltAtMs = 0L;
        }
    }

    /**
     * 【code 1005】由 {@code PlayerSourceHook} 在读到宿主把播放列表**整个销毁**
     * （{@code trackCount == 0}）时调用 —— 打开「列表重建窗口」（见 {@link #playlistRebuiltAtMs}）。
     *
     * <p>这不是状态变更，只是记一个时刻：宿主切作品/章节时列表会被销毁重建，
     * 重建期任何键都读不到，而新轨的字幕 JSON 恰恰落在这一段（真机 21:41:53.139 → 21:41:53.505，
     * 只隔 366ms）。窗口内到达的 JSON 只可能属于重建后的新列表。
     *
     * <p>无锁写（volatile）：会被 {@code PlayerPositionHook} 的 statusMap 路径高频调用。
     */
    public void notePlaylistRebuilt(String where) {
        if (playlistRebuiltAtMs != 0L) {
            return;                     // 窗口已开，保留首次时刻
        }
        playlistRebuiltAtMs = SystemClock.uptimeMillis();
        XposedCompat.log("[DLsiteSoundFloat] [code 1005] playlist destroyed (trackCount=0) via "
                + where + " -> rebuild window OPEN (a json arriving now belongs to the NEXT playlist)");
    }

    /**
     * 【code 1005】该身份是不是「列表重建窗口内到达的那份 cues」的兑现对象
     * （= 列表重建后新轨的身份）—— 供去抖闸门与 {@link #tryResumeFromCache} 共用。
     *
     * <p>无锁读（三个字段都是 volatile）：会被 {@code PlayerSourceHook} 的去抖闸门高频调用。
     */
    public boolean ownsCuesForRebuiltPlaylist(long newIdentity, long nowMs) {
        return PlaylistKey.cuesBelongToRebuiltPlaylist(
                cuesArrivedDuringRebuild, newIdentity, cuesOwnerIdentity,
                cuesLoadedAtMs, nowMs, REBUILT_PLAYLIST_CLAIM_MS);
    }

    /**
     * 【code 1006】手上的 cues 是不是**刚换到的那部作品**的字幕 —— 第三条认领路径的判据。
     *
     * <p>无锁读（两个 volatile 字段 + 一次字符串比较）：会被 {@code PlayerSourceHook} 的去抖闸门
     * 高频调用，不能有任何锁竞争。
     *
     * <p>⚠️ 与另外三条的分工（四条互不替代）：
     * <ul>
     *   <li>{@link #ownsCuesFor}：切回**同一条**轨（身份键全同）；</li>
     *   <li>{@link #ownsCuesForSelection}：**同一列表内**换序号，且盖章时选择已跑在身份前面；</li>
     *   <li>{@link #ownsCuesForRebuiltPlaylist}：**列表被销毁重建**期间到达的 JSON；</li>
     *   <li>本方法：**换了作品**——宿主在用户点击那一刻就取回了新作品的字幕，此时选择键与身份键
     *       都还是旧作品的，只有 URL 里的作品键能证明「这次取字幕跨了作品」。</li>
     * </ul>
     */
    public boolean ownsCuesForChangedWork(long nowMs) {
        return PlaylistKey.cuesBelongToChangedWork(
                cuesWorkKey, workChangeKey, workChangeAtMs, nowMs, WORK_CHANGE_CLAIM_MS);
    }

    /**
     * 【code 1004】该选择键是不是「手上这份 cues 的主人」—— 且盖章时宿主的选择**确实已经
     * 跑在身份前面**（= 这份 cues 是宿主为新轨提前取回的，不是上一轨的残留）。
     *
     * <p>无锁读（两个字段都是 volatile）：本方法会被 {@code PlayerSourceHook} 的去抖闸门
     * 高频调用，不能有任何锁竞争。
     *
     * <p>⚠️ 与 {@link #ownsCuesFor} 的分工：那个认「切回**同一条**轨」，本方法认
     * 「cues 其实**已经是新轨**的了」——两者互不替代（见 code 980 / code 1004 两段注释）。
     */
    public boolean ownsCuesForSelection(long selection) {
        return PlaylistKey.cuesBelongToTarget(
                cuesLoadedAheadOfIdentity, cuesOwnerSelection, selection);
    }

    /**
     * 【980】**反向切轨残留的根修**：切回的正是「手上 cues 的主人」时，直接恢复渲染。
     *
     * <p>── 旧实现错在哪 ──
     * 恢复路径只有一条：{@link #loadFromJsonArrayInternal}（宿主重发 JSON）。
     * 但宿主对**同一轨**的响应有缓存 —— 切走再切回来**不会重新发请求**，
     * 于是「切到无字幕轨 → 切回有字幕轨」必然卡在「无字幕」：
     * <pre>
     *   软挂起 ⇒ softNoSubtitles=true（三处 UI 变「无字幕」）
     *   ⇒ 15s 软裁决定案（cues 保留但 previousTrackCuesHidden 挡住渲染）
     *   ⇒ 无新 JSON ⇒ **永久**停在「无字幕」，而数据其实一直在 cues 里
     * </pre>
     * 真机日志 {@code LSPosed_20261007_222354}（22:23:18 加载 39 cues → 22:23:38 切走 →
     * 22:23:58.746 切回，仍是软挂起）。
     *
     * <p>── 本方法的判据为什么安全 ──
     * {@link #cuesOwnerIdentity} 只在**一次成功的 JSON 加载**时盖章，所以
     * 「身份一致」= 这份 cue 列表就是这条轨的字幕，渲染它不可能画错内容。
     * 身份由 {@code (trackCount, durationMs, currentIndex)} 三元组打包，
     * 跨轨 / 跨作品必变；三者全同才是同一条轨。
     *
     * @return true = 已按缓存恢复（调用方不必再走挂起 / 裁决流程）
     */
    private boolean tryResumeFromCache(String where, long newIdentity, long newSelection) {
        boolean byIdentity = newIdentity != 0L && newIdentity == cuesOwnerIdentity;
        // 【code 1004】第二条认领路径：这份 cues 加载时宿主的选择**已经跑在身份前面**，
        //   而本次换轨的目标恰好就是那个选择 ⇒ 它是**新轨**的字幕（宿主早已取回，不会重发）。
        //   真机 2026-10-10 18:41:04.429 就是这条：84 cues 在 18:40:58.556 到手（身份印章还是 idx=1），
        //   换轨通知 5.9s 后才到（idx=3）——旧判据只会把它隔离成「上一轨的旧数据」⇒ 永久「无字幕」。
        boolean bySelection = ownsCuesForSelection(newSelection);
        // 【code 1005】第三条认领路径：**换作品/换章节**时宿主把整个播放列表销毁重建，
        //   重建期报 trackCount==0 ⇒ 选择键无从取值（只能取到 0），code 1004 那条路没证据可用；
        //   而新旧列表的 trackCount 不同，selectionAheadOfIdentity 也必然 false。
        //   真机 21:41:53.139（trackCount=0）→ 21:41:53.505 新轨 JSON 到达 → 21:41:58.241 新列表才可读
        //   → 21:41:59.654 换轨通知，lastJson=6135ms 远超 PRELOAD_TOLERANCE_MS(3500) ⇒ 被判「上一轨旧数据」。
        //   窗口判据：这份 cues 到达时「列表重建窗口」还开着 ⇒ 旧列表已不存在 ⇒ 它属于新列表。
        boolean byRebuild = ownsCuesForRebuiltPlaylist(newIdentity, SystemClock.uptimeMillis());
        // 【code 1006】第四条认领路径：**换作品**。宿主在用户点击那一刻就把新作品的字幕取回来了，
        //   而播放列表切换与换轨通知都要等音源装载（真机提前量 7284ms）—— 那段空档里
        //   选择键与身份键**全是旧作品的**，code 1004/1005 都拿不到证据；
        //   而这条 73 cues 的 JSON 明明就摆在手上。唯一的正证据是它 URL 里的作品键：
        //   与上一份 JSON 的作品键不同 ⇒ 宿主的取字幕动作跨了作品 ⇒ 它就是新作品的
        //   （真机 22:51:02.563 Loaded 73 cues → 22:51:09.847 换轨通知，lastJson=7284ms）。
        boolean byWorkChange = ownsCuesForChangedWork(SystemClock.uptimeMillis());
        if (!byIdentity && !bySelection && !byRebuild && !byWorkChange) {
            return false;
        }
        final String code = byIdentity ? "[code 980]" : bySelection ? "[code 1004]"
                : byRebuild ? "[code 1005]" : "[code 1006]";
        final String why = byIdentity
                ? " -> BACK to the playlist these cues belong to"
                : bySelection
                ? " -> cues were already the NEW track's (selection ran ahead of identity)"
                : byRebuild
                ? " -> the playlist was rebuilt (trackCount went to 0) and this json arrived"
                        + " inside that window, so it belongs to the NEW playlist"
                : " -> this json came from a DIFFERENT work than the previous json,"
                        + " so it is the newly selected work's";
        final String how = byIdentity
                ? "host reuses its own json, no need to wait"
                : bySelection
                ? "json arrived before the switch was reported, no need to wait"
                : byRebuild
                ? "json arrived while the playlist was being rebuilt, no need to wait"
                : "json was fetched for another work at click time, no need to wait";
        int cueCount;
        long posNow;
        boolean reopened = false;
        boolean wasBlocked;
        // 【code 1019】本次认领是否顺手改签了暂存标签（仅诊断）。
        boolean labelRewritten = false;
        synchronized (lock) {
            cueCount = cues.size();
            if (cueCount == 0) {
                // 印章与数据应当同生同灭；真碰上不一致就放弃快路径，交回旧流程。
                return false;
            }
            wasBlocked = previousTrackCuesHidden || softNoSubtitles || pendingTrackDecision;
            // 撤销「挂起 / 软裁决 / 上一轨隔离」：数据一直是好的，只是被挡在渲染之外。
            pendingTrackDecision = false;
            pendingSoftSuspend = false;
            softNoSubtitles = false;
            previousTrackCuesHidden = false;
            pendingIndexVerified = false;
            pendingToken++;                 // 作废已排队的「裁决 / 提前收窗」任务
            pendingStartPosMs = -1L;
            pendingSawPositionReset = false;
            pendingPosSamples = 0;
            lastScannedSecond = Integer.MIN_VALUE;
            currentCueIndex = -1;
            posNow = playbackPositionMs;
            if (posNow >= 0) {
                int sec = (int) Math.floor(posNow / 1000.0);
                lastScannedSecond = sec;
                int idx = computeIndexAtSecondLocked(sec);
                if (idx >= 0) {
                    currentCueIndex = idx;
                }
            }
            // 屏上镜像清掉：本轨内容由 cue 路径负责，下一帧就是正确的行
            currentSubtitles = new ArrayList<>();
            // 【code 1005】重建窗口的认领是**一次性**的：兑现后就把旗标落下，
            //   否则同一份印章会在后续某次无关换轨上被再次兑现（渲染出不属于那轨的内容）。
            cuesArrivedDuringRebuild = false;
            // 【code 1006】换作品同样是一次性的：这次换轨已经兑现了它，落下免得被后面的
            //   无关换轨重复兑现（那时手上的 cues 可能已经是别的内容了）。
            workChangeKey = null;
            workChangeAtMs = 0L;
            if (autoClosedForNoSubtitle) {
                autoClosedForNoSubtitle = false;
                floatingWindowOpen = true;
                reopened = true;
            }
            // 【code 1019】认领即**改签**：这条路已经证明「手上的 cues 就是本次换轨目标那一轨的」
            //   （四条认领判据之一成立）⇒ 到达那一刻盖的印章（`cuesOwnerSelection`）已被**证伪**，
            //   必须改成认领到的目标键。
            //   🔴 不改的后果（真机 2026-10-14 15:03:27 / 15:04:13 两例）：暂存落盘仍按**旧轨**
            //      的标签写 —— 同一份 13086 字节的字幕被写到 tc=4 idx=0 / tc=9 idx=0 /
            //      tc=6 idx=0 三个槽位；其中 tc=9 那个槽把**别的作品**的字幕写成了这一轨的，
            //      16:18:19 断网读回就是别人家的台词。
            //   ⚠️ 与 1013 的规则不冲突：1013 说「到达印章才是权威」，那是为了防「暂存之后又被
            //      换轨带偏」；而本分支的结论是**正证据**（身份 / 选择 / 重建窗口 / 作品键四条
            //      判据之一成立），比到达印章更硬 —— 是印章被证伪，不是推翻那条规则。
            if (newSelection > 0L) {
                cuesOwnerSelection = newSelection;
                if (stagedCacheJson != null) {
                    stagedCacheSelection = newSelection;
                    stagedCacheStampStale = false;
                    labelRewritten = true;
                }
            }
        }
        XposedCompat.log("[DLsiteSoundFloat] " + code + " track changed via " + where
                + why
                + " | cues=" + cueCount
                + " | pos=" + (posNow < 0 ? "?" : posNow + "ms")
                + " -> RESUME from cache (" + how + ")"
                + (wasBlocked ? " [suspend/soft-verdict/quarantine revoked]" : "")
                + (labelRewritten ? " [cache label re-signed -> selection="
                        + newSelection + "]" : ""));
        if (reopened) {
            XposedCompat.log("[DLsiteSoundFloat] " + code + " return to cached track"
                    + " -> reopen floating window (auto-closed earlier)");
        }
        notifyObservers();
        return true;
    }

    // ======================================================================
    // 【code 1007 / 1012】字幕磁盘缓存 —— 云端优先、本地兜底（自动，无手动开关）
    // ======================================================================

    /** 缓存写/读的公共前置：只看配置里「字幕缓存」总闸（【code 1012】不再有会话级手动开关）。 */
    private boolean cacheUsable() {
        try {
            return RemoteConfig.get().subtitleCacheEnabled;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【code 1012】当前是否**没有可用网络** —— 「云端优先」策略的分支依据。
     *
     * <p>为什么需要它：离线（飞行模式）时宿主根本取不到云端字幕，若还照旧「挂起 → 等满
     * 裁决窗」，用户要干等 3~15s 才看到本地字幕。明确离线时直接读盘，体验与在线一致。
     *
     * <p>宁可信「有网」：读不到状态（无 Context / 权限异常）一律返回 {@code false}
     * ⇒ 走云端优先路径，行为与改动前一致，不会比现在更差。
     */
    private boolean isOffline() {
        try {
            Context ctx = appContext;
            if (ctx == null) {
                return false;
            }
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            Network n = cm.getActiveNetwork();
            if (n == null) {
                return true;                    // 没有任何活动网络 ⇒ 离线
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            return caps == null
                    || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【Phase 3·URI 通道】手上这个作品键还算不算**正证据**。
     *
     * <p>只有「刚刚拿到过」的作品键才能用来**拒绝**一次本地命中 —— 它证明「本次会话已经
     * 在线加载过别的作品的字幕」。断网一段时间后它是陈旧值，此时若拿它去否定命中，只会把
     * 正常命中误拒（宁可少一层保护，也不要假阴性）。窗口见 {@link #WORK_KEY_FRESH_MS}。
     */
    private String freshWorkKey() {
        String k = lastSeenWorkKey;
        long at = lastSeenWorkKeyAtMs;
        if (k == null || at <= 0L) {
            return null;
        }
        return (SystemClock.uptimeMillis() - at) <= WORK_KEY_FRESH_MS ? k : null;
    }

    /**
     * 【code 1012】把这份「刚在线抓到」的字幕原文**暂存**起来，等**权威轨标签**到了再落盘。
     *
     * <h3>── 为什么不能像 code 1007 那样立刻落盘 ──</h3>
     * code 1007 用「加载 JSON 那一刻」的 {@code observedPlaylistSelection} 当轨标签，但宿主
     * **取字幕的时机是用户点击那一刻**（见 {@link PlaylistKey} 类注释），比 {@code currentIndex}
     * 更新更早 ⇒ 那一刻读到的选择键往往还是**上一轨**的。
     * 真机实证（2026-10-13 20:28 会话）：宿主自己的时长读数按序号是
     * {@code [1252560, 353256, 1252560, 1103664, 658536]}ms，而盘上条目按序号记的是
     * {@code [658536, 1103664, 1252560, 1698768]}ms —— 整体错位
     * ⇒ 断网读回的是**别的音轨**的字幕。
     *
     * <p>权威标签有两个来源（谁先到用谁）：换轨通知的目标选择键（{@link #flushStagedCache}），
     * 以及 {@link #CACHE_FLUSH_FALLBACK_MS} 后的兜底（那时 selection 早已稳定）。
     */
    private void stageCacheToDisk(String workKey, int cues, double maxEndSec) {
        try {
            if (!RemoteConfig.get().subtitleCacheEnabled) {
                return;                     // 设置页「字幕缓存」总闸关 ⇒ 不写盘
            }
            final String text = lastCacheableJson;
            if (text == null || text.isEmpty()) {
                return;                     // 这次加载不是从 JSON 文本进来的（如数组入口）⇒ 无原文可存
            }
            stagedCacheJson = text;
            stagedCacheWorkKey = workKey;
            stagedCacheCues = cues;
            stagedCacheMaxEnd = maxEndSec;
            // 【code 1013】这份 JSON 到达那刻盖的印章 —— 兑现时的唯一权威轨标签。
            stagedCacheSelection = cuesOwnerSelection;
            // 【code 1019】与印章**同时**冻结「印章是否已知陈旧」：
            //   到达这一刻的 `workChangeKey` / `cuesArrivedDuringRebuild` 就是「宿主的这次
            //   切换还没被报出来」的两个正证据（它们都在本次 loadFromJsonArrayInternal 的
            //   加锁段里刚写过，同一线程顺序可见）。
            //   ⚠️ 刻意**不**在兑现时重读这两个旗标 ——「消费时读到的状态 ≠ 事件那一刻的状态」
            //      （兑现前它们可能已被认领或平静加载清掉，读出来是另一回事）。
            stagedCacheStampStale = workChangeKey != null || cuesArrivedDuringRebuild;
            final long myToken = ++stagedCacheToken;
            mainHandler.postDelayed(() -> {
                // 代数变了（又抓到新的字幕）⇒ 本轮兜底作废，写盘交给新一轮。
                if (stagedCacheToken == myToken && stagedCacheJson != null) {
                    flushStagedCache(observedPlaylistSelection);
                }
            }, CACHE_FLUSH_FALLBACK_MS);
        } catch (Throwable t) {
            // 静默降级
        }
    }

    /**
     * 【code 1012】用**权威轨标签**把暂存的云端字幕落盘（幂等：兑现一次即清暂存）。
     *
     * @param authoritativeSelection 权威选择键（换轨通知的目标选择键；{@code <= 0} 时退回当前观察值）
     */
    private void flushStagedCache(long authoritativeSelection) {
        try {
            final String text = stagedCacheJson;
            if (text == null || text.isEmpty()) {
                return;                     // 没有待落盘的字幕（已兑现 / 压根没有）
            }
            // 【code 1013】以「这份 JSON 到达那刻的印章」为准；只有它未知才退回当前读数。
            //   否则「暂存后 2.5s 内又换轨」会让兑现用上**另一轨**的标签（错配复发）。
            // 【code 1019】印章**已知陈旧**时不能再用它：那时「到达时刻的读数」恰恰是错的
            //   （见 stagedCacheStampStale），权威目标键 / 兑现时刻的读数才是对的。
            //   印章可信时仍走 1013 的老规则（防「暂存后 2.5 秒内又换轨」把标签带偏）。
            long sel;
            if (stagedCacheStampStale) {
                sel = authoritativeSelection > 0L
                        ? authoritativeSelection : observedPlaylistSelection;
            } else {
                sel = stagedCacheSelection > 0L
                        ? stagedCacheSelection
                        : (authoritativeSelection > 0L
                                ? authoritativeSelection : observedPlaylistSelection);
            }
            if (sel <= 0L) {
                return;                     // 拿不到轨标签 ⇒ 先留着，等下一次权威读数
            }
            if (stagedCacheStampStale) {
                XposedCompat.log("[DLsiteSoundFloat] [code 1019] staged label was STALE at"
                        + " arrival (work change / playlist rebuild was pending) ->"
                        + " flush with selection=" + sel + " instead of the arrival stamp");
            }
            int tc = PlaylistKey.selectionTrackCount(sel);
            int idx = PlaylistKey.selectionIndex(sel);
            if (tc < 0 || idx < 0) {
                return;
            }
            final String wk = stagedCacheWorkKey;
            final int fTc = tc;
            final int fIdx = idx;
            final int fCues = stagedCacheCues;
            final double fMaxEnd = stagedCacheMaxEnd;
            stagedCacheJson = null;         // 幂等：兑现一次即清
            stagedCacheWorkKey = null;
            stagedCacheCues = 0;
            stagedCacheMaxEnd = 0d;
            stagedCacheSelection = 0L;      // 【code 1013】与上面四件一起清
            stagedCacheStampStale = false;  // 【code 1019】同上
            cacheIo.execute(() -> {
                try {
                    SubtitleCache.get().put(wk, fTc, fIdx, 0L, text, fCues, fMaxEnd);
                } catch (Throwable t) {
                    // 缓存失败绝不影响播放
                }
            });
            // 落盘是异步的 ⇒ 稍后再刷新一次「本轨有无本地缓存」（诊断）。
            mainHandler.postDelayed(() -> refreshLocalCacheAvailability(observedPlaylistIdentity), 400L);
        } catch (Throwable t) {
            // 静默降级
        }
    }

    /**
     * 【code 1014】本轨盘上是否已有可用缓存（**纯内存索引查询**，不做磁盘 IO）。
     *
     * <p>用于换轨时决定「云端优先」等多久：有本地垫背 ⇒ 只等一个标准窗口。命中口径与
     * {@link #tryResumeFromDisk} 一致（identity 主键 → selection 副键，见
     * {@code SubtitleCache#has}）。任何异常一律按「没有」处理，绝不影响主流程。
     */
    private boolean hasDiskCacheFor(long identity, long selection) {
        try {
            if (!cacheUsable()) {
                return false;
            }
            // 【code 1042】与 {@link #tryResumeFromDisk} 同一把尺子：歧义时长不算「有垫背」，
            //   否则 grace 会按「有本地」缩窗、随后又因闸门拒绝而空白，属于自相矛盾。
            if (!io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch
                    .cacheGateAllows(PlaylistKey.identityDurationMs(identity))) {
                return false;
            }
            long sel = selection != 0L ? selection : observedPlaylistSelection;
            return SubtitleCache.get().has(identity, sel);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 磁盘缓存的**读**接入 —— 排在 {@link #tryResumeFromCache}（内存版）之后。
     *
     * <p>命中就直接走 {@code loadFromJson(..., fromDisk=true)}：现有那套复位 / 撤销挂起 /
     * 隔离上一轨的语义全部白嫖（见 {@code loadFromJsonArrayInternal}）。未命中则一字不改地
     * 走原流程（挂起 → 等在线 JSON → 裁决），这正是需求「抓不到则显示无字幕」。
     */
    private boolean tryResumeFromDisk(String where, long newIdentity, long newSelection) {
        if (!cacheUsable()) {
            return false;
        }
        // 【code 1042】时长歧义闸门 —— 与预取池**同一把尺子**。
        //   真机 2026-10-22 17:22：预取池正确拒绝（等长无字幕轨），下一秒缓存却从
        //   另一部作品的同长轨命中（RJ01643778 的 113999ms 被用在 RJ01513147 的 113999ms 轨上，
        //   屏上放的是别人的台词）。根因是缓存只比身份键、离线时作品键为空 ⇒ 唯一候选直接放行。
        long durMs = PlaylistKey.identityDurationMs(newIdentity);
        if (!io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch.cacheGateAllows(durMs)) {
            XposedCompat.log("[DLsiteSoundFloat] [code 1042] disk cache SKIPPED: dur=" + durMs
                    + "ms is not uniquely identifiable in the prefetch pool"
                    + " -> blank rather than another work's lines");
            return false;
        }
        String text;
        try {
            text = SubtitleCache.get().lookup(newIdentity, newSelection, freshWorkKey());
        } catch (Throwable t) {
            return false;
        }
        if (text == null) {
            return false;
        }
        XposedCompat.log("[DLsiteSoundFloat] [code 1007] disk cache HIT on track change via " + where
                + " | identity=" + newIdentity + " selection=" + newSelection
                + " -> resume from LOCAL subtitle");
        loadFromJson(text, null, true, durMs);
        return true;
    }

    /**
     * 【code 1023 / P0-4 落地】【code 1038 收紧】离线兜底第二级：从「作品文件树预取池」取一份。
     *
     * <h3>── 为什么它必须排在 {@link #tryResumeFromDisk} 之后 ──</h3>
     * 磁盘缓存用的是**强身份键**（{@code tc×10^12 + durMs×10^3 + idx}），是最硬的证据；
     * 预取池只用**毫秒级时长**匹配（预取时拿不到宿主的 {@code trackCount}，见
     * {@link io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch} 类头）。
     * 两者都可能命中时，永远让强键先说话。
     *
     * <h3>── 为什么这里敢只凭时长认轨 ──</h3>
     * 预取的时长来自作品文件树里 {@code audio.optimized.duration}（秒，两位小数），
     * 而当前身份键里的时长来自宿主状态 Map 的 {@code duration}——真机实测两者是同一个数字
     * （278.64 → 278640ms，7/7 全中）。跨轨误配还要求「同一部作品内两轨时长差 &lt; 250ms」，
     * 而同一作品里时长相同的那几条恰恰是**不同语言版本的同一条轨**（真机 RJ01353000：
     * 5471/14079/16859 各出现两次），取哪一份都是这条轨的字幕。
     *
     * <h3>── 【code 1038】新增约束 ──</h3>
     * 预取池现在要求必须传入非空的 {@code workKeyHint}，且命中轨的 {@link Track#workKey}
     * 必须与之相等；没有作品键证据时不再做「唯一候选」兜底。 bonus 轨道的子目录也纳入
     * 作品键计算，避免主轨与特典轨的作品键对不上。同一作品若存在「等长但无字幕」的轨，
     * 预取池会直接放弃命中，防止无字幕轨加载到别的轨的字幕。
     *
     * <p>取到后走 {@link #loadFromJson(String, String, boolean)} 的正常加载路径
     * （{@code fromDisk=false}）⇒ 它会自己 stage 落盘、自己刷 UI 观测者，
     * 下一次换回本轨就走强键命中，不必再扫预取池。
     */
    private boolean tryResumeFromPrefetch(String where, long newIdentity, long newSelection) {
        long durMs = PlaylistKey.identityDurationMs(newIdentity);
        if (durMs <= 0L) {
            return false;
        }
        io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch.Hit hit;
        // 【code 1048】先判「这份到底能不能算这一轨的」—— 判据全部收在 CacheIdentity（纯函数）。
        //   1042 只给**磁盘**装了时长歧义闸门，预取池这边还留着 1039 的「全池唯一即采信」，
        //   于是「磁盘拒绝 → 预取放行」成了必然顺序，而预取的「唯一」只是「这个 16 部容量的
        //   池子里唯一」。真机 2026-11-04 10:07:57 就是这么把别人的台词放上屏的。
        String decisionKey;
        try {
            java.util.Map<String, long[]> cand =
                    io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch
                            .durationCandidates(durMs);
            java.util.Set<String> diskKeys = cacheUsable()
                    ? SubtitleCache.get().workKeysForDuration(durMs)
                    : java.util.Collections.<String>emptySet();
            // 【code 1088】freshWorkKey 可能是上一部作品留下的（3 分钟窗内切到新作品、
            //   且离线拿不到新 JSON）。hint 不在候选里时：若该键此时长「已知无字幕」
            //   就保留（decide 会拒，防错配）；否则当陈旧丢掉，走推断。
            //   真机 09:41 RJ01743395：hint=RJ01539698 →「作品键不在预取池里」假拒。
            String rawHint = freshWorkKey();
            boolean hintIn = rawHint != null && cand.containsKey(rawHint);
            boolean hintNoSub = !hintIn && rawHint != null
                    && io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch
                            .isKnownUnsubtitled(rawHint, durMs);
            String hint = io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch
                    .resolveWorkKeyHint(rawHint, hintIn, hintNoSub);
            if (rawHint != null && hint == null) {
                XposedCompat.log("[DLsiteSoundFloat] [code 1088] stale work-key hint dropped"
                        + " (not in candidates, not known-unsubtitled) dur=" + durMs + "ms");
            }
            CacheIdentity.Decision d = CacheIdentity.decide(durMs, hint, cand,
                    diskKeys, otherObservedDurs(PlaylistKey.identityIndex(newIdentity)));
            if (!d.hit()) {
                if (!cand.isEmpty()) {
                    // 有候选却被拒 ⇒ 一定值得留痕（否则「为什么这轨没字幕」无从查证）
                    XposedCompat.log("[DLsiteSoundFloat] [code 1048] prefetch REFUSE (" + d.reason
                            + ") dur=" + durMs + "ms identity=" + newIdentity
                            + " -> blank rather than another work's lines");
                }
                return false;
            }
            decisionKey = d.workKey;
            if (d.inferred) {
                XposedCompat.log("[DLsiteSoundFloat] [code 1048] prefetch INFER (" + d.reason
                        + ") dur=" + durMs + "ms -> work=" + d.workKey
                        + " (no work-key evidence; corroborated by disk/fingerprint)");
            }
        } catch (Throwable t) {
            return false;
        }
        try {
            // 判定出的作品键**原样传回去**：take(durMs, key) 走的是严格匹配（作品键+时长），
            //   不再触发池内推断 —— 判据只有这一处，池子只负责取文件。
            hit = io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch.take(
                    durMs, decisionKey);
        } catch (Throwable t) {
            return false;
        }
        if (hit == null) {
            return false;
        }
        XposedCompat.log("[DLsiteSoundFloat] [code 1023] prefetch HIT on track change via " + where
                + " | identity=" + newIdentity + " selection=" + newSelection
                + " | dur=" + durMs + "ms -> " + hit.name
                + " (work=" + hit.workKey + ") -> resume from PREFETCH");
        loadFromJson(hit.text, hit.workKey, false, durMs);
        return true;
    }

    /**
     * 【code 1019】进程冷启动后「第一个作品的第一个音轨」的**只取缓存**入口。
     *
     * <h3>── 为什么必须有它 ──</h3>
     * {@code PlayerSourceHook} 在「本进程首次观测到播放列表身份」时**刻意不发换轨通知**
     * （只种基线，见那段注释），而数据层读缓存的三条路全挂在 {@code onTrackChanged} 之下
     * ⇒ 重启 App 后打开的第一个作品的第一个音轨，只要云端那份 JSON 没到手，盘上就算有缓存
     * 也永远没人去取（真机 2026-10-14 16:14:38
     * {@code local cache availability -> true}，20 秒后仍 {@code lastJson=never | cues=0}）。
     *
     * <h3>── 为什么它比换轨路径更宽松 ──</h3>
     * 换轨路径「在线不主动读本地」是为了**等云端**：先挂起、再裁决，读早了会把本地那份顶掉
     * 云端。本入口没有等待决策 —— **不挂起、不裁决、不关窗、不动任何状态机**，只是把盘上那份
     * 喂给渲染；云端 JSON 到达时 {@code loadFromJson} 照旧整份替换 cues ⇒ 读盘只可能让首轨
     * 「早一点有字幕」，不可能让云端字幕「不出现」。
     *
     * <p>拿不到（总闸关 / 索引没就绪 / 盘上没这份 / 任何异常）一律静默返回、什么都不改 ——
     * 与改动前的行为逐字节一致。
     */
    public void onSeededTrack(int idx, long identity, long selection, String where) {
        try {
            if (!cacheUsable()) {
                return;
            }
            if (tryResumeFromDisk(where + " [seeded idx=" + idx + "]", identity, selection)
                    || tryResumeFromPrefetch(where + " [seeded idx=" + idx + "]",
                            identity, selection)) {
                XposedCompat.log("[DLsiteSoundFloat] [code 1019] seeded first track ->"
                        + " resumed from LOCAL cache (idx=" + idx
                        + " selection=" + selection + ")");
            }
        } catch (Throwable t) {
            // 缓存失败绝不影响播放
        }
    }

    /** 刷新「本轨有无本地缓存」（仅在真的翻转时通知观察者，避免把高频身份读数变成抖动源）。 */
    private void refreshLocalCacheAvailability(long identity) {
        boolean avail;
        try {
            long sel = identity != 0L
                    ? PlaylistKey.makeSelection(PlaylistKey.identityTrackCount(identity),
                            PlaylistKey.identityIndex(identity))
                    : observedPlaylistSelection;
            // 【code 1042】歧义时长 ⇒ 读不到（闸门会拒），所以状态卡也不能说「有」（同上）。
            avail = SubtitleCache.get().has(identity, sel)
                    && io.github.ariinyume.dlsitesoundfloat.hook.ZiptreePrefetch
                            .cacheGateAllows(PlaylistKey.identityDurationMs(identity));
        } catch (Throwable t) {
            avail = false;
        }
        if (avail != localCacheAvailable) {
            localCacheAvailable = avail;
            XposedCompat.log("[DLsiteSoundFloat] [code 1008] local cache availability -> " + avail
                    + " (identity=" + identity + ")");
            notifyObservers();
        }
    }

    /**
     * 【code 942】提前收窗：待确认期间 NO_SUBTITLE_EARLY_CLOSE_MS 内没有字幕 JSON 到达，
     * 就先把悬浮窗关掉 —— 不下「无字幕」结论、不动 cues，只关窗。
     *
     * 关窗后：JSON 到了 -> autoClosedForNoSubtitle 让 loadFromJsonArrayInternal 自动开回窗口；
     * 等到裁决窗到点 -> resolvePendingTrack 正常裁决（窗口已关，裁决只补数据侧结论）；
     * 裁决发现是假换轨 -> SPURIOUS 分支负责开回窗口（见 resolvePendingTrack）。
     * 用户在窗口期内手动动过窗口（setFloatingWindowOpen 会清 autoClosedForNoSubtitle），
     * 且 floatingWindowOpen 已变 -> 本方法卫语句下安全 no-op。
     */
    private void provisionalEarlyClose(long token) {
        boolean closed = false;
        synchronized (lock) {
            if (token != pendingToken || !pendingTrackDecision || !floatingWindowOpen) {
                return; // 已裁决 / 又换轨 / 字幕已到 / 窗口已不在
            }
            floatingWindowOpen = false;
            autoClosedForNoSubtitle = true;
            closed = true;
        }
        if (closed) {
            LogGate.debug("[DLsiteSoundFloat] no subtitle json yet"
                    + " -> auto-closed floating window early (will reopen if json arrives)");
            notifyObservers();
        }
    }

    /** 待确认窗口到点：判定新音轨到底有没有字幕。 */
    private void resolvePendingTrack(long token) {
        boolean noSubtitles = false;
        boolean spurious = false;
        boolean closed = false;
        boolean reopenedAfterSpurious = false; // 【code 942】假换轨回收提前收窗
        // 【2.1.3 问题 1】本次软裁决是否「忍住没降级」—— 仅用于日志取证
        boolean heldSoftVerdict = false;
        int cueCount = 0;
        int subCount = 0;
        int samples = 0;
        long startPos = -1L;
        long curPos = -1L;
        boolean sawReset = false;
        synchronized (lock) {
            if (token != pendingToken || !pendingTrackDecision) {
                return; // 期间又换轨、或新字幕已到达（都已作废本次判定）
            }
            pendingTrackDecision = false;
            // 【973】本次判定的来源：权威序号门 ⇒ 不做假换轨兜底（见 pendingIndexVerified）
            final boolean indexVerified = pendingIndexVerified;
            pendingIndexVerified = false;
            pendingSoftSuspend = false; // 【2.1.3 问题 1】与挂起同生命周期
            cueCount = cues.size();
            samples = pendingPosSamples;
            startPos = pendingStartPosMs;
            curPos = playbackPositionMs;
            sawReset = pendingSawPositionReset;
            pendingStartPosMs = -1L;
            pendingSawPositionReset = false;
            pendingPosSamples = 0;
            // 【code 1052 / A2】三岔口纯裁决 → {@link TrackDecision#resolvePending}。
            // 必须用上面拷出来的样本（sawReset/samples/startPos/curPos），不能读已清零字段。
            // 权威序号门 / 位置回退 / 「基线>0 且只增」口径见 TrackDecision 注释（v28+973）。
            TrackDecision.PendingVerdict verdict = TrackDecision.resolvePending(
                    TrackDecision.jsonArrivedDuringGrace(lastLoadJsonMs, pendingBaselineLoadMs),
                    indexVerified, sawReset, samples, startPos, curPos,
                    POSITION_RESET_TOLERANCE_MS);
            if (verdict == TrackDecision.PendingVerdict.JSON_ARRIVED) {
                subCount = cues.size();
            } else if (verdict == TrackDecision.PendingVerdict.SPURIOUS) {
                spurious = true;
                // 撤销挂起。**不**用 playbackPositionMs 重算字幕行 ——
                // 那个值在换轨瞬间会被清零/残留旧值，据其重算会跳回已播过的字幕（问题 1）。
                // 保留原有 currentCueIndex，交给后续正常的位置回调推进。
                lastScannedSecond = Integer.MIN_VALUE;
                previousTrackCuesHidden = false;   // 【973】没换轨 ⇒ 旧 cues 仍是本轨的
            } else {
                // 等待期内没有任何新的字幕 JSON → 该音轨没有字幕
                // 【1.21.16 问题 1】这里原来无条件 `cues = new ArrayList<>()`，
                // 把「10s 内没等到 JSON」当成「该音轨无字幕」的**永久**结论。
                // 实测 JSON 延迟能到 11973ms，且 R6 是「同一作品 3.5s 前刚有 49 cues」，
                // 所以有 cues 在手时**绝不能销毁数据** —— 改成软裁决：只让显示层降级。
                noSubtitles = true;
                // 【1.21.15 问题 1】留个时间戳：这次裁决若被后来的 JSON 打脸，
                // 加载字幕时会把「假阴性」直接写进日志。
                lastNoSubtitleVerdictMs = SystemClock.uptimeMillis();
                if (TrackDecision.softNoSubtitleVerdict(cueCount > 0)) {
                    // **软裁决**：保留 cues / subtitleLineSet，只标记「本音轨按无字幕显示」。
                    // 晚到的 JSON 一到就自动解除（见 loadFromJsonArrayInternal）。
                    //
                    // 【2.1.3 问题 1】软裁决也**不再**置 softNoSubtitles：
                    //   本次挂起是「手上有 cues」的软挂起 —— 本作品已被证明有字幕，
                    //   「没等到 JSON」不足以推翻这一点（实测冷请求可超 15s）。
                    //   置位会让三处 UI 一起变「无字幕」，正是用户报的现象。
                    //   现在降级为「保持数据 + 留时间戳取证」：JSON 到了
                    //   loadFromJsonArrayInternal 会正常刷新，超时也不误报。
                    //   （真判无字幕只在**手上没有 cues** 的硬裁决路径发生。）
                    //
                    // 【code 960】显示层**保持已清空**：进入软挂起时 currentSubtitles
                    //   就已经清了（用例 7.2 —— 切到真正无字幕的轨时不留上一轨的字幕），
                    //   这里再清一次只为口径明确（期间不会有新的抓屏镜像写入：
                    //   setCurrentSubtitles 在待确认期间直接 return）。
                    currentSubtitles = new ArrayList<>();
                    currentCueIndex = -1;
                    lastScannedSecond = Integer.MIN_VALUE;
                    // 注意：**不**清 playbackPositionMs / lastFedMs —— 位置是位置，
                    // 与「有没有字幕」无关；清了反而会让恢复后的首帧字幕落错行。
                    // cues / subtitleLineSet 同样一个都不动（防假阴性）。
                    heldSoftVerdict = true;
                } else {
                    // 手上本来就没有任何 cues（这部作品压根没加载过字幕）→ 硬裁决，
                    // 行为与旧版一致：清空 + 关窗。
                    cues = new ArrayList<>();
                    subtitleLineSet.clear();
                    // 【980】数据真被销毁了 ⇒ 撤销「主人」印章（否则会拿空 cues 去「恢复」）
                    cuesOwnerIdentity = 0L;
                    // 【code 1004】选择键印章与「选择跑在身份前面」同生共死：数据没了就没有归属可谈。
                    cuesOwnerSelection = 0L;
                    cuesLoadedAheadOfIdentity = false;
                    // 【code 1005】重建窗口的印章同样与数据同生共死（数据没了就没有归属可谈）。
                    cuesArrivedDuringRebuild = false;
                    cuesLoadedAtMs = 0L;
                    // 【code 1006】作品键印章同样与数据同生共死。
                    cuesWorkKey = null;
                    workChangeKey = null;
                    workChangeAtMs = 0L;
                    currentSubtitles = new ArrayList<>();
                    currentCueIndex = -1;
                    lastScannedSecond = Integer.MIN_VALUE;
                    playbackPositionMs = -1L;
                    lastFedMs = -1L;
                }
                if (floatingWindowOpen) {
                    // 【2.1.3 问题 1】曾让软挂起（手上有 cues）**留着窗口不关**：
                    //   那时软挂起仍在显示上一轨字幕，关窗 = 字幕凭空消失。
                    // 【code 960 折中】前提已变：显示层在挂起瞬间就清空了，
                    //   等满整个裁决窗仍无 JSON，窗口里已经空了这么久 —— 这时收窗是净收益。
                    //   所以软硬一律关窗（软挂起先不排 5s 提前收窗，就是为了不在
                    //   JSON 5.5s/11.1s 到达的那些轨上闪一下，见 onTrackChanged 的注释）。
                    //   autoClosedForNoSubtitle 照旧置位：万一 JSON 在裁决窗之后才到，
                    //   loadFromJsonArrayInternal 的自动开回路径仍然接得住。
                    floatingWindowOpen = false;
                    autoClosedForNoSubtitle = true;
                    closed = true;
                }
            }
            // 【code 942】提前收窗收错了（其实没换轨）-> 立刻开回来，并撤销这份记忆：
            // 否则窗口会被错杀到下一次字幕加载，且那时可能把用户已手动关掉的窗口擅自打开。
            // 安全性：setFloatingWindowOpen 手动开关会清 autoClosedForNoSubtitle，
            // 故此处为 true 当且仅当「是本模块自动关的」（提前收窗或旧裁决路径）。
            if (spurious && autoClosedForNoSubtitle) {
                autoClosedForNoSubtitle = false;
                floatingWindowOpen = true;
                reopenedAfterSpurious = true;
            }
        }
        // 【code 1012】云端一直没给字幕 ⇒ 回退**本地磁盘缓存**（需求：云端优先、本地兜底）。
        //   放在锁外执行：loadFromJson 会重入 lock 并重建 cues / 清软裁决 / 自动开窗，
        //   语义与「云端 JSON 晚到」完全一致（正是它被设计成能自愈的那条路）。
        //   【code 1014】优先用**本次换轨的目标键**：全局观测值在列表重建 / 连续快切时可能
        //   已指向别的轨，拿它查盘会空手而归（这正是 Ari 10:25:22 那两次切轨的情形）。
        if (noSubtitles && !spurious) {
            long fallbackIdentity = pendingTrackIdentity != 0L ? pendingTrackIdentity
                    : observedPlaylistIdentity;
            long fallbackSelection = pendingTrackSelection != 0L ? pendingTrackSelection
                    : observedPlaylistSelection;
            if (tryResumeFromDisk("no json in grace -> local fallback",
                    fallbackIdentity, fallbackSelection)) {
                XposedCompat.log("[DLsiteSoundFloat] [code 1012] cloud gave no subtitle within grace"
                        + " -> resumed from LOCAL disk cache (cloud-first, local fallback)");
                notifyObservers();
                return;
            }
            // 【code 1039】代理断开但 Wi-Fi 还在 ⇒ isOffline() 为 false，onTrackChanged 不会
            //   提前读预取池；宿主的字幕 JSON 也永远不来。这里在裁决窗到点后再兜一层预取池，
            //   否则「已预取的新作品」在关代理后永远判无字幕（真机 RJ01560108 即此）。
            if (tryResumeFromPrefetch("no json in grace -> prefetch fallback",
                    fallbackIdentity, fallbackSelection)) {
                XposedCompat.log("[DLsiteSoundFloat] [code 1039] cloud gave no subtitle within grace"
                        + " -> resumed from PREFETCH (cloud-first, local fallback)");
                notifyObservers();
                return;
            }
        }
        if (spurious) {
            LogGate.debug("[DLsiteSoundFloat] track decision: SPURIOUS track change"
                    + " (sawPositionReset=" + sawReset + ", samples=" + samples
                    + ", startPos=" + startPos + ", curPos=" + curPos
                    + ") -> keep cues=" + cueCount);
        } else if (noSubtitles) {
            if (heldSoftVerdict) {
                // 【2.1.3 问题 1 + code 960 折中】软裁决仍**不下**「本音轨无字幕」的结论
                // （cues 保留、UI 不降级、不产生假阴性误报），但显示层早已清空、窗口里
                // 空了整整一个裁决窗 —— 这时收窗。JSON 若晚到（>15s）仍会自动开回来。
                LogGate.debug("[DLsiteSoundFloat] [code 960] soft verdict -> no json within grace,"
                        + " display stays cleared (cues=" + cueCount + " kept,"
                        + " no false \"no subtitles\")"
                        + " [973 prev-track cues quarantined, not renderable]"
                        + (closed ? " -> auto-closed floating window" : ""));
            } else {
                XposedCompat.log("[DLsiteSoundFloat] track decision: NO subtitles for this track"
                        + " (cues were " + cueCount + ")"
                        + (closed ? " -> auto-closed floating window" : ""));
            }
        } else {
            XposedCompat.log("[DLsiteSoundFloat] track decision: subtitle json arrived"
                    + " -> keep cues=" + subCount);
        }
        if (reopenedAfterSpurious) {
            LogGate.debug("[DLsiteSoundFloat] track change was spurious"
                    + " -> reopen floating window (early-closed earlier)");
        }
        notifyObservers();
    }

    // ======================================================================
    // 播放结束 → 自动关窗（v29）
    // ======================================================================

    /**
     * 由 {@link io.github.ariinyume.dlsitesoundfloat.hook.PlayerPositionHook} 采集到的 ExoPlayer 播放状态。
     *
     * 需求：**音频播放结束后，悬浮窗要自动关闭**。
     *
     * 旧版完全没有「播放结束」这个概念 —— 窗口打开后只会因三种原因关闭：
     * 用户点 ✕ / 用户点按钮切换 / 判定「本音轨无字幕」。所以一曲（或一整个播放列表）
     * 播完停在末尾时，窗口会一直挂着并显示最后一行字幕。
     *
     * 现在的行为：
     *   - 状态进入 {@link #PSTATE_ENDED} → 自动关窗，并记住「是自动关的」；
     *   - 之后状态回到 {@link #PSTATE_BUFFERING} / {@link #PSTATE_READY}（= 重新开播：
     *     重播本曲、或自动连播下一曲）→ 自动把窗口恢复回来；
     *   - 用户显式开关过窗口 → 撤销这份记忆，绝不擅自打开（见 {@link #setFloatingWindowOpen}）。
     *
     * 不处理 {@link #PSTATE_IDLE}：加载新内容时也会短暂 IDLE，据此关窗会误伤。
     */
    public void setPlaybackState(int state) {
        if (state == lastPlaybackState) {
            return;
        }
        int prev = lastPlaybackState;
        lastPlaybackState = state;
        if (state == PSTATE_ENDED) {
            onPlaybackEnded(prev);
        } else if (autoClosedForPlaybackEnded
                && (state == PSTATE_BUFFERING || state == PSTATE_READY)) {
            boolean reopened = false;
            synchronized (lock) {
                if (autoClosedForPlaybackEnded) {
                    autoClosedForPlaybackEnded = false;
                    floatingWindowOpen = true;
                    reopened = true;
                }
            }
            if (reopened) {
                LogGate.debug("[DLsiteSoundFloat] playback resumed (state " + prev + "->" + state
                        + ") -> reopen floating window (auto-closed on playback end)");
                notifyObservers();
            }
        }
    }

    // ======================================================================
    // 播放 / 暂停（v45：暂停 → 状态栏字幕消失并还原原始状态栏）
    // ======================================================================

    /**
     * 播放意愿三态：0 = 已暂停，1 = 播放中，-1 = 未知。
     *
     * 为什么要三态而不是 boolean：{@code getPlaybackState()} 只有 IDLE/BUFFERING/READY/ENDED，
     * **READY 同时覆盖「正在播」和「已暂停」**，只有 {@code getPlayWhenReady()} 能区分。
     * 而真机上 hook 有可能全挂（ROM 改类名 / expo-audio 换实现）——那时宁可当成「在播」
     * 继续显示字幕，也不要因为读不到状态把功能整个弄没。
     */
    private volatile int playingState = -1;

    /** 由 {@link io.github.ariinyume.dlsitesoundfloat.hook.PlayerPositionHook} 采集到的播放意愿。 */
    public void setPlaying(boolean playing) {
        int v = playing ? 1 : 0;
        if (v == playingState) {
            return;
        }
        int prev = playingState;
        playingState = v;
        LogGate.debug("[DLsiteSoundFloat] playback " + (playing ? "resumed" : "paused")
                + " (playing " + prev + "->" + v + ")"
                + (playing ? "" : " -> status bar subtitle will hide"));
        notifyObservers();
    }

    /** true = 在播或状态未知（未知时按「在播」处理，保持宽容）。 */
    @Override
    public boolean isPlayingOrUnknown() {
        return playingState != 0;
    }

    /** 最近一次已知的播放意愿原始值（-1 = 未知）。仅用于日志/排查。 */
    public int getPlayingState() {
        return playingState;
    }

    /**
     * 当前字幕行的播放时长（毫秒）；0 = 未知。
     *
     * 状态栏字幕的「单程滚动」用它当动画时长 —— 需求是「根据字幕的播放时长，缓慢而逐渐地
     * 从左播到右」，所以这里取的是 cue 的 endTime-startTime，而不是某个固定速度。
     */
    @Override
    public long getCurrentCueDurationMs() {
        int idx;
        try {
            idx = findCurrentCueIndex();
        } catch (Throwable t) {
            return 0L;
        }
        synchronized (lock) {
            if (idx >= 0 && idx < cues.size()) {
                SubtitleCue c = cues.get(idx);
                double d = c.endTime - c.startTime;
                if (d > 0) {
                    return (long) (d * 1000.0);
                }
            }
        }
        return 0L;
    }

    private void onPlaybackEnded(int prevState) {
        final int from = prevState;
        mainHandler.postDelayed(() -> confirmPlaybackEnded(from), PLAYBACK_END_CONFIRM_MS);
    }

    /** 「播放结束」的延迟确认：这段时间内若已经又开始播（自动连播 / 重播），本次作废。 */
    private void confirmPlaybackEnded(int prevState) {
        if (lastPlaybackState != PSTATE_ENDED) {
            LogGate.debug("[DLsiteSoundFloat] playback end not confirmed (state came back to "
                    + lastPlaybackState + ") -> keep floating window");
            return;
        }
        boolean closed = false;
        synchronized (lock) {
            if (pendingTrackDecision) {
                // 正在判「新音轨到底有没有字幕」，交给那套流程（它自己会决定关不关窗），别抢
                return;
            }
            if (floatingWindowOpen) {
                floatingWindowOpen = false;
                autoClosedForPlaybackEnded = true;
                closed = true;
            }
        }
        LogGate.debug("[DLsiteSoundFloat] playback ended (state " + prevState + "->" + PSTATE_ENDED + ")"
                + (closed ? " -> auto-closed floating window" : " (window already closed)"));
        if (closed) {
            notifyObservers();
        }
    }

    // ======================================================================
    // 屏上文本镜像（降级通道）
    // ======================================================================

    public void setCurrentSubtitles(List<String> lines) {
        synchronized (lock) {
            if (pendingTrackDecision) {
                return; // 待确认期间不接受抓屏镜像
            }
            boolean changed = !lines.equals(currentSubtitles);
            if (!changed) {
                return;
            }
            currentSubtitles = new ArrayList<>(lines);
        }
        notifyObservers();
    }

    public void setSubtitlesVisible(boolean visible) {
        synchronized (lock) {
            if (subtitlesVisible == visible) {
                return;
            }
            subtitlesVisible = visible;
        }
        notifyObservers();
    }

    public boolean isSubtitlesVisible() {
        synchronized (lock) {
            return subtitlesVisible;
        }
    }

    /** 待确认（刚换轨、尚不知新音轨有无字幕）期间，字幕一律不显示。 */
    public boolean isSuspended() {
        synchronized (lock) {
            return pendingTrackDecision;
        }
    }

    /**
     * 【1.21.16 问题 1】本音轨判了「无字幕」但 cues 还在（软裁决）。
     * 显示层据此降级，数据层据此保住缓存等字幕晚到后自愈。
     */
    public boolean isSoftNoSubtitles() {
        return softNoSubtitles;
    }

    /**
     * 当前是否应当按「无字幕」显示 —— **唯一口径**。
     *
     * 四个来源：
     *   - 手上根本没 cues（真无字幕）；
     *   - 换轨待确认中（`isSuspended`，新音轨的字幕还没到）—— **但软挂起例外**；
     *   - 软裁决已下（本音轨 10s 内没等到 JSON，但 cues 保留着）；
     *   - 挂起期「硬」（手上无 cues）。
     *
     * 【2.1.3 问题 1】`pendingSoftSuspend` 除外：手上已有 cues = 本作品已证明有字幕，
     * 此时的挂起只是「新轨 JSON 在路上」，**不应**让三处 UI 一起降级成「无字幕」。
     * 原实现把 `pendingTrackDecision` 无条件算作无字幕，导致挂起瞬间 UI 就跳变
     * （实测挂起后 501ms 即 `noSub=true`），而 JSON 往往几百毫秒到十几秒后才到 ——
     * 这就是「App 有字幕、插件显示无字幕」的直接原因。
     *
     * ⚠️ 显示层（按钮 / 悬浮窗 / 状态栏）必须**全部**走这个函数，
     * 不要再各自拼 `!hasSubtitles() || isSuspended()` —— 那正是 1.21.16 之前
     * 「三处 UI 口径不一」和「底色提前 9.5 秒变暗」的来源。
     */
    @Override
    public boolean shouldShowNoSubtitles() {
        synchronized (lock) {
            // 【code 1053 / A2】显隐口径 → {@link DisplayContract#shouldShowNoSubtitles}。
            return DisplayContract.shouldShowNoSubtitles(
                    cues.isEmpty(), softNoSubtitles, pendingTrackDecision, pendingSoftSuspend);
        }
    }

    public List<String> getCurrentSubtitles() {
        synchronized (lock) {
            // 【973】previousTrackCuesHidden 也按「空」返回：上一轨的 cue 一律不参与渲染
            // 【code 1053 / A2】→ {@link DisplayContract#hideCurrentSubtitles}。
            return DisplayContract.hideCurrentSubtitles(
                    softNoSubtitles, previousTrackCuesHidden,
                    pendingTrackDecision, pendingSoftSuspend)
                    ? new ArrayList<>() : new ArrayList<>(currentSubtitles);
        }
    }

    /**
     * 【code 1018 / 架构审查 2.3】当前该显示的字幕行（状态栏桥的数据源）。
     *
     * <p>逐行搬自 {@code StatusBarSubtitleBridge.computeCurrentLine}（含它的 {@code join}）——
     * 那座桥不再直连数据层，改由本类实现 {@link LineSource}。
     *
     * <p><b>锁粒度与原来完全相同</b>：本方法自身<b>不加锁</b>，只是依次调用三个各自
     * 加锁的读方法（与桥里原来的调用序列逐一对应，没有把三次读合成一把锁）。
     * 本类的线程模型见 {@code docs/字段可见性约定.md}。
     */
    @Override
    public String statusBarLine() {
        List<SubtitleCue> cues = getCues();
        int idx = findCurrentCueIndex();
        String joined = "";
        if (cues != null && !cues.isEmpty() && idx >= 0 && idx < cues.size()) {
            joined = DisplayContract.joinCue(cues.get(idx));
        }
        // 【code 1053 / A2】拼行优先级 → {@link DisplayContract#statusBarLine}。
        return DisplayContract.statusBarLine(joined, getCurrentSubtitles());
    }

    /** 把一条 cue 的多条字幕用空格合并成单行（与 FloatingSubtitleView.joinSubtitles 等价）。 */
    private static String joinCue(SubtitleCue cue) {
        return DisplayContract.joinCue(cue);
    }

    public List<SubtitleCue> getCues() {
        synchronized (lock) {
            // 【973】previousTrackCuesHidden：数据保留，但一律按「空」返回（不参与渲染）
            // 【code 1053 / A2】→ {@link DisplayContract#hideCues}。
            return DisplayContract.hideCues(
                    pendingTrackDecision, softNoSubtitles, previousTrackCuesHidden)
                    ? new ArrayList<>() : new ArrayList<>(cues);
        }
    }

    /** 是否「当前有字幕可用」。注意：不把待确认当作无字幕，避免按钮文案闪烁。 */
    public boolean hasSubtitles() {
        synchronized (lock) {
            return !cues.isEmpty();
        }
    }

    /**
     * 文本是否命中已加载的字幕库（用于把抓屏结果里的界面文案过滤掉）。
     *
     * v18：由**包含匹配**改为**精确相等**。包含匹配会把曲目列表页的长标题
     * （如「Tr2_【独占欲失控】你不是叫其他人吧？…」）判成字幕行，
     * 使非播放页也满足「屏上有真字幕」而显示按钮。字幕行在屏幕上是独立 Text，
     * 与 cue 行完全一致，用 equals 既准又快（走 HashSet）。
     */
    public boolean isKnownSubtitleText(String text) {
        // 【code 1053 / A2】探针闸 → {@link CueStore#isPlausibleSubtitleProbe}。
        if (!CueStore.isPlausibleSubtitleProbe(text, MAX_SUBTITLE_LINE_LEN)) {
            return false;   // null / 空 / 超长（标题 / 简介 / 列表项文案）
        }
        String t = CueStore.normalizeLine(text);
        synchronized (lock) {
            if (pendingTrackDecision) {
                return false;
            }
            return subtitleLineSet.contains(t);
        }
    }

    public void setPlayerPageVisible(boolean visible) {
        synchronized (lock) {
            if (playerPageVisible == visible) {
                return;
            }
            playerPageVisible = visible;
        }
        notifyObservers();
    }

    public boolean isPlayerPageVisible() {
        synchronized (lock) {
            return playerPageVisible;
        }
    }

    private static String normalizeLine(String s) {
        return CueStore.normalizeLine(s);
    }

    /**
     * 【code 1025 / P1-5 判据修正】**纯自算**的当前行 —— 只读，绝不参与渲染。
     *
     * <h3>── 为什么不能直接用 {@link #getCurrentSubtitles()} ──</h3>
     * 那个方法是**屏上镜像**（{@code ActivityButtonHook} 每次扫描后
     * {@code setCurrentSubtitles(scan.liveLines)} 写进去的宿主上屏行）。
     * 拿它当「自算行」去和「宿主行」比对 ⇒ **两边同源**，得到的永远是
     * 「连续两帧上屏内容相同率」，而不是「我们算得对不对」。
     * 真机 code 1024 读数 {@code 408/416} 就是这么来的（判据循环）。
     *
     * <h3>── 为什么不用 {@link #findCurrentCueIndex()} ──</h3>
     * 它含一条**镜像回退**（按文本反查 cue）。那同样是宿主证据，
     * 一旦回退就污染了「自算」这一侧。此处只认 {@link #currentCueIndex} ——
     * 它**只由 {@code computeIndexAtSecondLocked()} 写入**（位置 + cue 区间，纯本地推算）。
     *
     * <p>索引为 -1（本秒落在 cue 空隙 / 尚未定位到）时返回空：宁可「自算拿不出行」，
     * 也不拿别的来源凑数 —— 观测值失真比没有观测值更糟。
     */
    public List<String> selfComputedLines() {
        synchronized (lock) {
            // 【code 1053 / A2】→ {@link DisplayContract#hideSelfComputed}。
            if (DisplayContract.hideSelfComputed(
                    pendingTrackDecision, previousTrackCuesHidden, cues.isEmpty())) {
                return new ArrayList<>();
            }
            int idx = currentCueIndex;
            if (idx < 0 || idx >= cues.size()) {
                return new ArrayList<>();
            }
            SubtitleCue c = cues.get(idx);
            if (c == null || c.subtitles == null || c.subtitles.isEmpty()) {
                return new ArrayList<>();
            }
            return new ArrayList<>(c.subtitles);
        }
    }

    /**
     * 当前 cue 索引。
     * 优先用播放进度算出的索引；没有进度信息时回退到「屏上文本精确匹配」。
     */
    public int findCurrentCueIndex() {
        synchronized (lock) {
            // 【973】previousTrackCuesHidden：上一轨的 cue 不再定位（否则显示层会画出上一轨的句子）
            if (pendingTrackDecision || previousTrackCuesHidden || cues.isEmpty()) {
                return -1;
            }
            if (seekAnchorCue != null) {
                if (isSeekAnchorAllowedLocked() && isSeekAnchorValidLocked()
                        && SystemClock.uptimeMillis() < seekAnchorUntilMs) {
                    return seekAnchorIndex;
                }
                clearSeekAnchorLocked();
            }
            if (currentCueIndex >= 0 && currentCueIndex < cues.size()) {
                return currentCueIndex;
            }
            if (currentSubtitles.isEmpty()) {
                return -1;
            }
            String current = normalize(currentSubtitles);
            if (current.isEmpty()) {
                return -1;
            }
            for (int i = 0; i < cues.size(); i++) {
                if (normalize(cues.get(i).subtitles).equals(current)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String normalize(List<String> lines) {
        if (lines == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            sb.append(line.trim().replaceAll("\\s+", " ")).append("\n");
        }
        return sb.toString().trim();
    }

    // ======================================================================
    // 悬浮窗开关 / 观察者
    // ======================================================================

    public void setFloatingWindowOpen(boolean open) {
        synchronized (lock) {
            if (floatingWindowOpen == open) {
                return;
            }
            floatingWindowOpen = open;
            // 任何「显式开关」（点播放页按钮 / 点 ✕）都代表用户的决定 →
            // 撤销所有「自动关窗」的记忆（无字幕 / 播放结束），
            // 避免之后字幕晚到或重新开播又把用户刚关掉的窗口打开。
            autoClosedForNoSubtitle = false;
            autoClosedForPlaybackEnded = false;
        }
        notifyObservers();
    }

    public boolean isFloatingWindowOpen() {
        synchronized (lock) {
            return floatingWindowOpen;
        }
    }

    public void toggleFloatingWindow() {
        setFloatingWindowOpen(!isFloatingWindowOpen());
    }

    /** 当前 cues 归属的作品键（可能为 null）。全屏封面刷新用。 */
    public String getCuesWorkKey() {
        return cuesWorkKey;
    }

    public void setFullscreenOpen(boolean open) {
        synchronized (lock) {
            if (fullscreenOpen == open) {
                return;
            }
            fullscreenOpen = open;
        }
        notifyObservers();
    }

    public boolean isFullscreenOpen() {
        synchronized (lock) {
            return fullscreenOpen;
        }
    }

    public void addObserver(Runnable observer) {
        synchronized (observers) {
            observers.add(observer);
        }
    }

    public void removeObserver(Runnable observer) {
        synchronized (observers) {
            observers.remove(observer);
        }
    }

    /**
     * 通知 UI 观察者（悬浮窗 / 状态栏桥 / 胶囊文案）。
     *
     * <p>【优化 P0-1】原先对每个 observer 单独 {@code mainHandler.post}，位置 tick
     * 频繁时主线程消息队列会叠多条；现在合并为「最多一条 pending 投递」，
     * 真正执行时同步拷贝列表再依次 {@code run()}，同一次状态变更只调度一轮。
     */
    private void notifyObservers() {
        synchronized (observers) {
            if (notifyPending) {
                return;
            }
            notifyPending = true;
        }
        mainHandler.post(notifyDispatch);
    }

    /** 主线程：清空 pending，快照 observers，依次回调（单条消息跑完全部观察者）。 */
    private void dispatchObservers() {
        final List<Runnable> snapshot;
        synchronized (observers) {
            notifyPending = false;
            if (observers.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<>(observers);
        }
        for (int i = 0; i < snapshot.size(); i++) {
            snapshot.get(i).run();
        }
    }
}
