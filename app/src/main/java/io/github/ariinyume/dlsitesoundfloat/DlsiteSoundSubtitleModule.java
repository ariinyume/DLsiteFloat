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
package io.github.ariinyume.dlsitesoundfloat;

import android.content.Context;

import io.github.ariinyume.dlsitesoundfloat.config.ConfigBus;
import io.github.ariinyume.dlsitesoundfloat.config.Protocol;
import io.github.ariinyume.dlsitesoundfloat.config.RemoteConfig;
import io.github.ariinyume.dlsitesoundfloat.data.SubtitleRepository;
import io.github.ariinyume.dlsitesoundfloat.hook.ActivityButtonHook;
import io.github.ariinyume.dlsitesoundfloat.window.FloatingWindowManager;
import io.github.ariinyume.dlsitesoundfloat.window.FullscreenSubtitleManager;
import io.github.ariinyume.dlsitesoundfloat.hook.NetworkHook;
import io.github.ariinyume.dlsitesoundfloat.hook.PlayerPositionHook;
import io.github.ariinyume.dlsitesoundfloat.hook.PlayerSourceHook;
import io.github.ariinyume.dlsitesoundfloat.hook.PlayerPageScanner;
import io.github.ariinyume.dlsitesoundfloat.hook.StatusBarSubtitleHook;
import io.github.ariinyume.dlsitesoundfloat.hook.StructureWatcher;
import io.github.ariinyume.dlsitesoundfloat.util.StatusBarSubtitleBridge;
import io.github.ariinyume.dlsitesoundfloat.util.NetLogFile;
import io.github.ariinyume.dlsitesoundfloat.util.XposedCompat;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;
import io.github.ariinyume.dlsitesoundfloat.util.LogGate;

/**
 * 模块入口（libxposed 现代 API，API 102）。
 *
 * ─────────────────────────────────────────────────────────────────────
 * 2.0.0 迁移要点（改本文件前必读）
 *
 * ① 入口形态变了：
 *      旧：{@code implements IXposedHookLoadPackage} + {@code handleLoadPackage(LoadPackageParam)}
 *          —— 一个回调，包名从 {@code lpparam.packageName} 拿，classloader 从 {@code lpparam.classLoader} 拿。
 *      新：{@code extends XposedModule}，回调拆成「加载期」与「就绪期」两个：
 *          · {@link #onPackageLoaded}  —— 应用**尚未**创建 Application，能拿 ClassLoader；
 *            但**不能**在这里做任何依赖 App 上下文的初始化（会拿到半成品环境）。
 *          · {@link #onPackageReady}  —— Application 已创建、上下文可用，适合做真正的工作。
 *          两个回调都会带 {@code getPackageName()} 与 {@code getDefaultClassLoader()/getClassLoader()}。
 *
 * ② 作用域语义变了（**这条最容易踩**）：
 *      旧 API 的 scope 只决定「往哪些包注入」，回调只在被注入的包上触发。
 *      新 API 的 scope 是**进程级**的：scope 内的进程里**所有**被加载的包都会触发回调
 *      （RN 宿主会动态加载一堆包，ColorOS 的 SystemUI 更是）。所以必须在回调里
 *      显式按包名过滤 —— 见 {@link #isTarget}。
 *
 * ③ 日志 API 变了：{@code XposedBridge.log(String)}（静态）→ {@code XposedInterface.log(int, String, String)}
 *      （实例）。本模块 152 处日志调用分散在各层，统一走 {@link XposedCompat#log(String)}，
 *      输出形态与旧版逐字节一致（tag=DLsiteSoundFloat，模块内部前缀留在消息里）。
 *
 * ④ 不再有 {@code XposedHelpers} / {@code XC_MethodHook}：反射助手与回调基类由
 *      {@link XposedCompat} 自带（见该类的类头说明）。
 *
 * ⑤ 职责划分（本轮刻意如此）：{@link #onPackageLoaded} 只做「本类内部 Application#attach 的钩子」，
 *      业务初始化（SubtitleRepository.init / 六个 Hook）全部放在 {@link #onPackageReady}。
 *      理由：onPackageLoaded 早于 Application 创建，此时注册的钩子如果立刻触发，
 *      拿到的 Context 还不完整；而 onPackageReady 之后一切就绪，顺序天然正确。
 *      （旧代码把两者塞在同一个回调里，是传统 API 只给一次机会所致，不是有意设计。）
 * ─────────────────────────────────────────────────────────────────────
 */
public class DlsiteSoundSubtitleModule extends XposedModule {
    private static final String TARGET_PKG = Protocol.HOST_PKG;
    private static final String SYSTEMUI_PKG = Protocol.SYSTEMUI_PKG;

    /** 业务初始化是否已做过 —— 同一进程内两个回调可能都被调用，必须去重。 */
    private static volatile boolean sInitialized = false;
    /** Application#attach 钩子是否已挂 —— 同上，防止重复挂钩。 */
    private static volatile boolean sAppAttachHooked = false;

    // ======================================================================
    // 生命周期回调
    // ======================================================================

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        // 框架把模块载入进程后最先调用。这里注入兼容层，让日志在任何后续回调
        // （含异常路径）里都能用。
        //
        // ⚠️ 不能在这一阶段挂钩子：onModuleLoaded 时**还没有任何 ClassLoader**，
        //    连宿主类都加载不了。真正的挂钩在 onPackageLoaded（有 classloader）
        //    与 onPackageReady（Application 已就绪）里。
        XposedCompat.attach(this);
        XposedCompat.log("[DLsiteSoundFloat] onModuleLoaded process=" + param.getProcessName()
                + " isSystemServer=" + param.isSystemServer()
                + " (hooks will be installed on package load)");
    }

    /**
     * 应用加载期（此时 Application 还没创建）。
     *
     * 只做一件事：挂 {@code Application#attach(Context)} 的钩子 —— 需要在 Application
     * 拿到 Context 的**第一时刻**同步状态栏字幕开关、初始化网络诊断日志（见旧代码注释）。
     * 业务初始化放 {@link #onPackageReady}。
     */
    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        String pkg = param.getPackageName();
        if (!isTarget(pkg)) {
            return; // 作用域内的其它包（RN 动态包等）一律不处理
        }
        // 【2.3.1 根修 · 用例 2.1.1 / 2.6 / 2.8】只给**宿主包**挂 Application#attach 的钩子。
        //
        // ⚠️ 这里以前只判 isTarget()，把 SystemUI 也放进来了 —— 那个钩子的钩子体里有一句
        //    ConfigBus.installResponder(appCtx, "host")，于是 SystemUI 进程里**也**挂上了
        //    一个自称 tag="host" 的应答器。后果（真机日志铁证，LSPosed_20261005_204342）：
        //      (com.android.systemui)[…] [host] scope ping answered -> pong sent (hostAlive=false)
        //      (jp.co.eisys.dlsitesound)[…] [host] scope ping answered -> pong sent (hostAlive=true)
        //    设置页那句 PING 会收到**两条** tag="host" 的 PONG，先到的常常是 SystemUI 那条。
        //    而 SystemUI 进程里的 SubtitleRepository 从没被 init 过播放状态
        //    （playerPageVisible 恒 false、playingState 恒 -1），isHostAlive() 于是返回 false
        //    ⇒ 设置页判成「DLsiteSound 未运行」。
        //    这就是「宿主明明在播/在后台，却显示未运行」「只勾 SystemUI 显示未运行（应为未激活）」
        //    「只勾宿主显示未激活（应为已激活）」三个用例的**同一个根因**：应答端串了进程。
        //
        // SystemUI 侧的配置通道由 StatusBarSubtitleHook#installConfigChannel 用 tag="systemui"
        // 单独安装，不经过这里，因此本改动不影响 SystemUI 的任何既有能力。
        if (!TARGET_PKG.equals(pkg)) {
            return;
        }
        try {
            hookApplicationAttach(param.getDefaultClassLoader());
        } catch (Throwable t) {
            XposedCompat.log("[DLsiteSoundFloat] hookApplicationAttach failed: "
                    + t.getMessage());
        }
    }

    /**
     * 应用就绪期（Application 已创建、ClassLoader 可用）—— 业务初始化全部在这里。
     */
    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        String pkg = param.getPackageName();
        if (!isTarget(pkg)) {
            return;
        }
        if (SYSTEMUI_PKG.equals(pkg)) {
            StatusBarSubtitleHook.hook(param.getClassLoader());
            return;
        }
        initTargetApp(pkg, param.getClassLoader());
    }

    // ======================================================================
    // 分派
    // ======================================================================

    /** 这个包是不是本模块要处理的包。作用域是进程级的，必须自己筛。 */
    private boolean isTarget(String pkg) {
        return TARGET_PKG.equals(pkg) || SYSTEMUI_PKG.equals(pkg);
    }

    private void initTargetApp(String pkg, ClassLoader cl) {
        if (sInitialized) {
            return;
        }
        sInitialized = true;

        XposedCompat.log("[DLsiteSoundFloat] Module loaded for " + pkg);
        // 版本标识：每次排查「功能怎么没生效」时，先看这行确认装的是不是最新 APK。
        // ⚠️ 保留版本号、只改括号描述会产生「同日同名包」，装机前务必核这一行。
        // ⚠️ 横幅纪律（本项目铁律 13）：本行是**普通字符串字面量**，历史段也全都进常量池，
        //    所以**不要**在横幅里点名任何「已被删掉的标识符 / 探针串 / 文案」——
        //    否则负向锚（「某串必须彻底消失」）会被横幅自己命中而假 FAIL（2.1.4 连踩两次）。
        //    下面这段 2.1.4 描述只用**功能性说法**（「按签名形状定位宿主对象」），
        //    绝不写出具体方法名或被移除的类名。
        // 版本核验锚点（**常开、只留这一行**）：详细变更历史已归入「调试日志」开关。
        XposedCompat.log("[DLsiteSoundFloat] ==== BUILD 2.5.3 / code 1097");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.3 / code 1097 （【code 1097 —— 点击字幕行跳转进度 + 宿主 2.26.2】①设置页实验卡新增「点击字幕行跳转进度」，默认关；全屏 / 悬浮窗中点击非当前字幕行，经活跃播放器原生 seek 入口跳到该句起点。仅 READY（含暂停）生效，播放 / 暂停意图不变；滚动、拖动不触发；找不到入口或调用失败不改字幕高亮。②新增 AdapterHealth.SEEK；宿主 2.26.2 入白名单（保留 2.26.1）。③升语义版本：2.5.2 → 2.5.3，code 1096 → 1097、label 1225.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.2 / code 1096 （【code 1096 —— 修「开启模块后宿主缓存的 .txt 变 0 字节」+ 宿主 2.26.0/2.26.1 入白名单】①根因：宿主的下载进度包装体（混淆类名随宿主版本变化）的 source() 每次调用都新建一个 BufferedSource 却包着同一条底层流；NetworkHook 的「非消费 peek」一发 request(N) 就把字节抽进只有我们看得见的缓冲区，宿主随后自己再 source() 只能读到 0 字节 ⇒ 落盘 0 字节文件、点开空白。真机取证：files/dlsitesound 下 23 个 .txt 里 21 个 0 字节，最早坏件 2026-10-11 正是 build+peek 通道上线那天，仅存 2 个正常件停在 2026-09-22；同目录 1104 mp3 / 405 jpg / 4 png 零 0 字节（媒体闸挡掉从未 peek）；ziptree JSON 同样被 peek 却正常（走幂等 body）。②修法：peek 前加 sourceIsIdempotent 闸 —— 连调两次 source() 比对象身份，不幂等一律不 peek，并打一条常开日志。③HostInfo VERIFIED_VERSION→2.26.1，白名单增 2.26.0 / 2.26.1；依据 _host260_scan / _host261_scan 离线体检：静态闸门 9/9 PASS、反篡改 6/6 MISS。④**真升语义版本号**：2.5.1 已于 2026-12-01 发版（code 1095），本轮 2.5.1→2.5.2 / 1095→1096 / 1211.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.1 / code 1095 （【code 1095】全屏对齐改为 M3 Expressive 连通分段：外侧半高胶囊、内侧 8dp、段间距 3dp；选中走封面采样色。只升 code：1094→1095 / 1201.8。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.1 / code 1094 （【code 1094】①设置弹窗霜面改回 1092 frostChip（去掉黑底）。②全屏对齐迁入全屏设置弹窗，Float 设置页去掉该行；FullscreenScalePrefs 持久。③只升 code：1093→1094 / 1201.7。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.1 / code 1093 （【code 1093】①versionName→2.5.1。②设置页全屏字幕显示下加「长按悬浮窗」说明。③设置弹窗深色地板+霜面叠层，不再过透。④非活动缩放>1 restyleAll 后 requestLayout+渐隐重算，修空白。code 1092→1093 / 1201.6。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1092 （【code 1092 —— 全屏设置霜面】①截图+MATCH_PARENT 模糊层把弹窗撑成全屏脏条、黑字叠半透底难读。②改 LiquidGlass frostChip blurPct=30 + 白字；去掉截图层。③只升 code：2.5.0 / 1091→1092 / 1201.5。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1091 （【code 1091 —— 全屏打不开 + 宿主 2.25.0】①1090 在宿主 Activity 里 new Material Slider，无 M3 主题资源 ⇒ 构造抛错 ⇒ show() 清 fullscreenOpen，表现为打不开；改自绘 SeekBar（粗轨+竖手柄，封面采样色）。②HostInfo VERIFIED_VERSION→2.25.0，白名单保留 2.24.1；依据 dlsite2250 delta：FLOAT/MORIMOD PASS、反篡改 CLEAN、原生未动，Ari 真机可用。③只升 code：2.5.0 / 1090→1091 / 1201.4。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1090 （【code 1090 —— 全屏设置弹窗】①弹窗底 30% 高斯模糊（截背后 + RenderEffect）。②M3 Expressive：标题「全屏字幕设置」+ 主字幕放大比例 / 非活动行缩放比例 + 16dp 粗轨竖手柄；滑条主题色用封面采样。③手势 inset 内设置/返回/弹窗不再穿透到宿主信息页；回前台 scheduleKeepFront 多拍置顶。④只升 code：2.5.0 / 1089→1090 / 1201.3。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1089 （【code 1089 —— 全屏字幕四修】①切后台 onPause 清 sActivity 不再连带清 fullscreenOpen；回前台 onResume sync 重挂；decor 父节点对不上则 remount。②换轨瞬时无字幕 / softNoSubtitles 不立刻关。③无字幕排队 5s 再关（timer 不因 sync 重置）。④右上角霜面设置：全屏专用 activeScale/inactiveScalePct（默认 ×1.5/×1.2，FullscreenScalePrefs 持久），其它样式继承悬浮窗。⑤只升 code：2.5.0 / 1088→1089 / 1201.2。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1088 （【code 1088 —— RJ01743395 多语言同长挡字幕】①真机：预取 idx 里 225192ms 同时有 N（日文无 VTT）与 T（简中有字幕），cache gate / find 旧口径「任一 N 即否决」把有字幕轨也挡死；换轨时上一作品的 freshWorkKey 还在 3 分钟窗内 ⇒ CacheIdentity「作品键不在预取池里」假拒。②修法：阻断性负证据改为「整包有 N 且无同长 T」才否决（同包 N+T=兄弟语言）；hint 不在候选且不是「已知无字幕」⇒ 当陈旧丢掉走推断。③只升 code：2.5.0 / 1087→1088 / 1201.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1087 （【code 1087 —— 首行不压灰】① 完全在显示区内的行保持 alpha=1。② 仅行顶裁进死区时按残留高度渐隐。③ 只升 code：2.5.0 / 1086→1087 / 1126.8。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1086 （【code 1086 —— 显示区钉返回钮下】① clipToPadding 硬裁切，字幕不进返回钮背后。② 柔隐只在裁切线以下 soft 带。③ 只升 code：2.5.0 / 1085→1086 / 1126.7。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1085 （【code 1085 —— 全屏空白回归】① 1084 的 DST_IN+硬件层在 ColorOS 上把字幕整层抹掉；改为按行可见 Y 调 alpha 做顶边渐隐。② 滚动条仍关。③ 只升 code：2.5.0 / 1084→1085 / 1126.6。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1084 （【code 1084 —— 全屏顶边渐隐 + 藏滚动条】① 顶边 DST_IN 下→上渐隐，去掉硬分割线。② vertical scrollbar 关闭。③ 只升 code：2.5.0 / 1083→1084 / 1126.5。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1083 （【code 1083 —— 全屏顶边死区 + Spicy 换行】① 顶 padding 改挂 ScrollView + clipToPadding。② 换行去掉 translationY 叠滚，只平滑 scrollY，字号重排后再滚，消除整页上下抖。③ 返回钮跟 statusBars inset。④ 只升 code：2.5.0 / 1082→1083 / 1126.4。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1082 （【code 1082 —— 全屏字幕交互返工】①「跟随字幕」仅手滑出现、文案固定三语、点按才回中、Spicy 显隐动效。② 返回移回左上；顶边=钮底+20dp 红框不显字幕。③ 全屏时强制隐藏状态栏/悬浮窗胶囊（防回前台叠层）。④ 左右 systemGesture 边缘不消费触摸。⑤ KIND_FROST Spicy 白半透霜面。⑥ 全屏显示/对齐两枚描边图标。⑦ 只升 code：2.5.0 / 1081→1082 / 1126.3。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1081 （【code 1081 —— 全屏字幕真机六修】① 改挂宿主 decor（非 overlay）⇒ 系统返回/上划桌面/最近任务随宿主缩放。② Expo 封面：tag 归一 + View.draw 主线程采样。③ 右上角液态玻璃返回；顶边距=钮底+20dp。④ 右下角跟随字幕液态玻璃 pill；手滑暂停、2s 自动回中。⑤ 换行 translationY 位移动画（对齐浮窗 travel）。⑥ 只升 code：2.5.0 / 1080→1081 / 1126.2。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.5.0 / code 1080 （【code 1080 —— 实验性全屏字幕 + 宿主 2.24.1】① 实验性开关「全屏字幕显示」+「全屏字幕对齐」；长按悬浮窗胶囊进入全屏叠加层（无字幕不可用）；字形沿用悬浮窗、对齐独立；封面 player-thumbnail 取色+模糊；跟随滚动；左上角返回；开全屏暂隐浮窗。② HostInfo 最新验证位 2.24.1，白名单保留 2.24.0；离线体检 _host241 静态闸门全过。③ versionName / tag 升 2.5.0，code 1079 → 1080，label 1126.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.6 / code 1079 （【code 1079 —— STATUSBAR Health】① SystemUI scope PONG / 会话开即 HIT。② 只升 code：versionName 保持 2.4.6，code 1078 → 1079，label 1120.5。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.6 / code 1076 （【code 1076 —— 横屏可移到顶】① 真机 175439：1075 insetT=141 状态栏下空一截。② insetT=0；maxH 仍=屏高−statusBarH。③ 只升 code：versionName 保持 2.4.6，code 1075 → 1076，label 1120.2。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.6 / code 1075 （【code 1075 —— 竖屏过长转横屏高度=屏高−状态栏】① Ari：转横屏后高度收到屏高−状态栏。② 横屏 insetT=状态栏高度；右缘 keep 不变。③ 只升 code：versionName 保持 2.4.6，code 1074 → 1075，label 1120.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.6 / code 1074 （【code 1074 —— 横屏高度可纵向满屏】① Ari：横屏不限制高度，可拉满纵向；竖屏仍半屏。② maxHRatio 横屏 100 / 竖屏 50。③ versionName 升 2.4.6，code 1073 → 1074，label 1119.2。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.5 / code 1073 （【code 1073 —— 横屏右缘按状态栏高度】① 真机 170248：1072 keep≈95px 仍贴圆角。② 横屏 insetR=max(状态栏高度, INSET+LEG)；竖屏仍 0。③ 只升 code：versionName 保持 2.4.5，code 1072 → 1073，label 1119.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.5 / code 1072 （【code 1072 —— 横屏贴右停宽护角标】① 真机 190851：1071 横屏拉满宽角标再消失。② 仅横屏 insetR=INSET+LEG，贴右即停宽；竖屏 inset=0 仍可贴右边。③ 只升 code：versionName 保持 2.4.5，code 1071 → 1072，label 1117.6。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.5 / code 1071 （【code 1071 —— 竖屏右边可贴齐】① 真机 185932：右缘 EDGE_KEEP 留空档。② 四边 inset=0；角标靠正确屏宽+自身 INSET/clip。③ 只升 code：versionName 保持 2.4.5，code 1070 → 1071，label 1117.5。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.5 / code 1070 （【code 1070 —— 贴边回修】① 真机 184943：1069 四边 keep 导致竖屏难贴边、横屏左上贴不了。② 左/上 inset=0 可贴齐；右/下仍 EDGE_KEEP 护角标。③ 只升 code：versionName 保持 2.4.5，code 1069 → 1070，label 1117.4。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.5 / code 1069 （【code 1069 —— 横屏满宽角标消失】① 真机 183729：窗贴屏右缘，角标进显示圆角/手势区被裁。② MaximumWindowMetrics+EDGE_KEEP 安全区夹取。③ 只升 code：versionName 保持 2.4.5，code 1068 → 1069，label 1117.3。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.5 / code 1068 （【code 1068 —— 横屏满宽角标出窗】① 真机 182205：液态玻璃 R=28 下 INSET=10+描边擦出圆角透明耳区。② 角标/✕ 外边距 10→14；根视图 clipToOutline。③ 只升 code：versionName 保持 2.4.5，code 1067 → 1068，label 1117.2。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.5 / code 1067 （【code 1067 —— 悬浮窗横竖屏越界回缩】① 真机 173827：已显示 overlay 旋转后宽高不更新，横屏宽窗/竖屏高窗裁出屏外。② WindowGeometry 纯夹取 + ComponentCallbacks→fitGeometryToScreen；拖动/缩放同步夹屏。③ 只升 code：versionName 保持 2.4.5，code 1066 → 1067，label 1117.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.5 / code 1066 （【code 1066 —— 按钮纯判 + Settings Fragment + Health】① CapsuleButtonPolicy / FollowBaseline / Held / Pick / Frame。② SettingsHost 四卡 Fragment。③ 状态卡去掉适配自检小字→LSPosed Health 日志；STATUSBAR/SUB_TEXT/PREFETCH 宿主代理 HIT（164243）。④ versionName 升 2.4.5，code 1065 → 1066，label 1113.7。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1065 （【code 1065 —— 架构收口 B1/B2/B5/C1/C2/C3】① 设置页按卡 Ui 边界；StatusBarScrollOrchestrator；AdapterHealth 进状态卡；Referer/Shape/README 口径。② 只升 code：versionName 保持 2.4.4，code 1064 → 1065，label 1113.6。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1064 （【code 1064 —— 151817 回修】① 非活动不透明度范围改为 20–100%；去掉行距/换行/字体跟随副标题。② 151817 显示宿主仍用旧上限（active≤1.5、inactive≤1.0、alpha=0.21）——安装后需强制停止宿主与 SystemUI。③ 只升 code：versionName 保持 2.4.4，code 1063 → 1064，label 1113.5。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1063 （【code 1063 —— 四项小功能 + 架构 P1/B1】① 真机 145446 确认 1062 健康后：非活动行不透明度滑条、非活动缩放改为 ×0.5–×1.8、主字幕放大上限 ×1.8、字体加粗开关。② SettingsDisplayFormatLogic / SettingsResetLogic 纯判抽出。③ 只升 code：versionName 保持 2.4.4，code 1062 → 1063，label 1113.4。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1062 （【code 1062 —— 架构优化 P1/B1：SettingsPreviewCollapseLogic】① 真机 113540 确认 1061 健康后，抽出预览折叠高度/位移/裁剪/子行累加纯数学。② View.measure/动画未搬。③ 只升 code：versionName 保持 2.4.4，code 1061 → 1062，label 1113.3。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1061 （【code 1061 —— 架构优化 P1/B1：SettingsPreviewBackdropLogic】① 真机 100825 确认 1060 健康后，抽出预览面板渐变 alpha 与连续盒式模糊纯数学。② Bitmap/Canvas/缓存未搬。③ 只升 code：versionName 保持 2.4.4，code 1060 → 1061，label 1113.2。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1060 （【code 1060 —— 架构优化 P1/B1：SettingsImportLogic】① 功能面确认后，抽出导入预检 preflight/looksLike/prepareImportedDraft 与对齐 alignIndex/ValueOf。② Uri/Toast/View 未搬。③ 只升 code：versionName 保持 2.4.4，code 1059 → 1060，label 1113.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1059 （【code 1059 —— 架构优化 P1/B2：ScrollFitRecheck】① 真机 181749 确认 1058 健康后，抽出 fit recheck 入口闸/补起滚与动画末三分支零状态裁决。② View.post/动画未搬。③ 只升 code：versionName 保持 2.4.4，code 1058 → 1059，label 1112.5。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1058 （【code 1058 —— 架构优化 P1/B2：WidthSettlePolicy】① 真机 175842 确认 1057 健康后，抽出宽度迟滞/pending settle/resolveAvail 零状态裁决；LineLeftGate 补黄金向量。② View/Handler/滚动动画未搬。③ 只升 code：versionName 保持 2.4.4，code 1057 → 1058，label 1112.4。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1057 （【code 1057 —— 架构优化 P1：B1 Appearance/LiquidGlass + B2 IntentRouter + B4 Channels】① 功能面确认后，抽出 SettingsAppearanceLogic / SettingsLiquidGlassLogic（页签索引与液态玻璃门控）与 StatusBarIntentRouter（广播分类 + LINE 载荷）。② Protocol.Channel / Channels / channelOf 按通道分组 action。③ 视图拆分与滚动内核未搬。④ 只升 code：versionName 保持 2.4.4，code 1056 → 1057，label 1112.3。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1056 （【code 1056 —— 架构优化 P1：B1 续 + B2】① 真机 153020 确认 1055 健康后，抽出 SettingsExperimentalLogic（连点解锁/显隐/总闸→缓存）与 StatusBarOemHunt（OEM id 目录+锚点裁决）。② 视图拆分与滚动/广播未搬。③ 只升 code：versionName 保持 2.4.4，code 1055 → 1056，label 1112.2。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1055 （【code 1055 —— 架构优化 P1/B1：SettingsDraftPolicy】① 功能面确认后，从 SettingsActivity 抽出草稿/保存栏纯裁决（quantize/isDirty/dirtySectionCount/saveBarState/shouldConfirmUnsaved）并进黄金向量。② 视图与 Dialog 未搬。③ 只升 code：versionName 保持 2.4.4，code 1054 → 1055，label 1112.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1054 （【code 1054 —— 架构优化 P1/B3：PlayerPageScanner】① 真机 175651 确认 1053 健康后，SubtitleViewHook 改名 PlayerPageScanner（本类几乎不挂 hook，是播放页扫描器）。② 旧类名留 Deprecated 转发壳；archive verify_*_src 改读新文件。③ 只升 code：versionName 保持 2.4.4，code 1053 → 1054，label 1111.5。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1053 （【code 1053 —— 架构优化 A2 收口：CueStore + DisplayContract】① 真机 112617 确认 1052 健康后，抽出 CueStore（parseTime/normalize/cue/lineSet）与 DisplayContract（shouldShowNoSubtitles/hide*/join/statusBarLine）并进黄金向量。② Repository 摄入与显隐读路径接线。③ 只升 code：versionName 保持 2.4.4，code 1052 → 1053，label 1111.4。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1052 （【code 1052 —— 架构优化 A2 续：假换轨纯裁决】① 真机 103612 确认 1051 健康后，从 resolvePendingTrack 抽出 resolvePending / isSpuriousChange / softNoSubtitleVerdict。② 接线改用挂起期样本副本（修先清零再判的死代码）；权威序号门宿主行为不变。③ 只升 code：versionName 保持 2.4.4，code 1051 → 1052，label 1111.3。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1051 （【code 1051 —— 架构优化 A2 首批：TrackDecision】① 真机 100419 确认 1050 主路径健康后，从 SubtitleRepository.onTrackChanged 抽出 TrackDecision（keepRecentJson / softSuspend / graceMs / earlyCloseDelayMs）并进黄金向量。② CueStore / DisplayContract / resolvePendingTrack 副作用本轮不动。③ 只升 code：versionName 保持 2.4.4，code 1050 → 1051，label 1111.2。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1050 （【code 1050 —— 架构优化 P0：A3 宿主体检脚本 + A1 几何/OTHER 纯函数】① tools/host_adapter_scan.py 收进仓库，新宿主发版固定跑离线锚点闸门。② GeomSnapshotPolicy / OtherHidePolicy 从 ActivityButtonHook 抽出并进黄金向量。③ 只升 code：versionName 保持 2.4.4，code 1049 → 1050，label 1111.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1049 （【code 1049 —— 宿主 2.23.1 入白名单 + 预取 Referer 同源】① HostInfo 最新验证位升到 2.23.1，白名单增 2.23.0 / 2.23.1；依据离线体检 _host231：ReactSlider / AudioPlaylist / NetworkingModule / 状态 Map 键 / Hermes testID / ziptree.json 全 HIT，无 PlayIntegrity/Xposed 检测串。② 2.23.x CDN 字面量迁到 *.dlsound.jp，旧 play.dl.dlsite.com 已从包内消失；ZiptreePrefetch 的 Referer 改为跟拦到的 ziptree baseUrl 同源，失败回落 play.dlsite.com。③ 架构优化清单沉淀到工作区 docs。④ 只升 code：versionName 保持 2.4.4，code 1048 → 1049，label 1110.1。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.4 / code 1048 （【code 1048 —— 两条真机 bug：缓存音轨挂错字幕 + 浮窗下按钮偏低】① 缓存到本地的音轨偶尔挂到别的作品的缓存字幕。真机 10:05 磁盘缓存 SKIPPED、10:07:57 预取池 HIT work=RJ01552416 —— 两条离线兜底路径的强弱颠倒：磁盘握着作品键却被时长歧义闸挡掉，预取池只有毫秒时长却留着上一版的「全池唯一即采信」。修法：判定收进零状态纯函数内核，三道闸（作品键强证据 / 跨作品歧义 / 磁盘与播放列表指纹反证据），并保留「唯一候选且无反证据」这条兼容路，拒绝与推断分开留痕。② 宿主变浮窗后按钮整体低 166px：测量值出自 getLocationOnScreen（屏幕坐标），却被当成 decor 内坐标去算底边距；全屏时窗口顶端贴 0、两者重合，所以这个错口径安稳活了十几版。修法：换算前减掉窗口原点，且窗口形态（顶端 / 屏宽 / 屏高）一变就无条件强制重落位 —— 浮窗里宿主可能一个控件都不挪。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.3 / code 1047 （【code 1047 —— 三项回归修复 + 按钮材质对齐】①按钮取色：包可见性判定按调用方清单算，宿主进程里查不到 MoriMod，改为用它已注册的广播接收器反推类加载器（本身就是装了且已勾作用域的证据）；液态玻璃分支此前未消费强调色，补齐。②字幕阴影：配置链路正常，是宿主进程里另一位全局美化模块在绘制路径上给每个文本视图重设阴影；新增字幕行视图，在落笔前把配置值重写一次。③预览字体：预览在模块进程、悬浮窗在宿主进程，全局字体替换只在宿主生效；新增字体请求与分片回传通道，宿主把真正在用的字体递给设置页。④按钮材质：底色改为强调色原色加四成不透明度、亮度上限改卡合成后，与宿主播放控件同一档；液态玻璃四档底色同步；底色变透后白字补一层淡暗影。⑤版本纪律：versionName 与 tag 保持 2.4.3，code 推到 1047，label 1029.1。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.3 / code 1044 （【code 1044 —— 新开关「字幕字体跟随系统设定」：悬浮窗字幕的字体从此可选】①背景 —— 宿主装了全局改字体的模块时，它接管的是字体工厂与画笔设定字体这两个入口，而本模块跑在宿主进程里，于是悬浮窗里的字幕也被一起换掉，用户没有选择权。②口径 —— 开关默认关，关时维持上一版行为，即悬浮窗字幕跟随宿主 App 当前字体；开时改用手机系统字体，不再受宿主换字体的影响。③范围 —— 只作用于悬浮窗内的字幕文字；播放页那三枚胶囊按钮（状态栏、悬浮窗、无字幕）保持跟随宿主字体不变，因为它们属于宿主界面。④实现 —— 系统字体的准确表达是画笔不指定字体，此时由平台按系统字体与中文回退链渲染；但直接设成空值恰好会被宿主改字体的钩子接管，所以改走画笔整份复制这条路，复制源是一支全新画笔，从而绕开被接管的入口。代价是字号颜色阴影会被一起清回默认，故落地顺序是先清后写。⑤粗细 —— 系统默认字体没有可选的粗体变体，改用合成加粗顶替，档位口径与跟随时一致：默认档活动行粗、非活动行常规，显式选档则两行一起变。⑥预览 —— 设置页预览与真窗共用同一份换算与同一套落地顺序，两边不会出现一套系统字体一套宿主字体。⑦兼容 —— 新增配置键缺失即回落为关，旧配置与覆盖安装的行为完全不变；无清单与组件变更，可直接覆盖安装。⑧版本纪律 —— 本轮按指令升语义版本号，label 同日递增到 1023.1。⑨履历追加式不覆盖 —— 历史段保持原样，本轮只在其上方新增一条，版本号 2.4.2 升 2.4.3、code 1043 升 1044。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.2 / code 1043 （【code 1043 —— 索引迁移改成定向清理：只删被错标的那几条，缓存不再整体清空】①背景 —— 上一版为了让 1041 写坏的条目作废，把索引版本四升五当成「整批丢弃」，用户的字幕缓存会被整个清空一次。②重新取证 —— 错标其实有可判别的签名：每一份缓存都记着这份字幕自己的最大结束时间，而它被贴上的轨时长是另一个数；真机上那份两分零三秒轨的字幕（结束在约二百零七秒）同时被写在正确的零号槽（时长二十万七千一百二十毫秒，吻合）与被误写的一号槽（时长五十一万三千九百八十四毫秒，差三百零七秒）⇒ 两者一比就分得出谁对。③修法 —— 四升五不再整批丢弃，改为迁移时按「同作品、同内容写到多个槽」分组，逐组挑出标签与内容最吻合的一条保留、删掉其余；缺结束时间或只剩一条就判不了，一条都不动。④边界 —— 其余条目（正常缓存、以及无法判定的条目）原样保留，缓存占用不变；索引仍落到五，迁移只跑一次。⑤判据位置 —— 挑留哪条的算式抽成零状态纯函数放进键工具类，并进单元测试：真机那两条数字就是黄金向量，另覆盖「有一条缺结束时间 ⇒ 判不了」「只剩一条 ⇒ 无需判定」。⑥为什么不会误删 —— 写入侧本来就有同一作品同内容去重，所以「同作品同内容两条并存」本身就是异常态；即便真删错一条，也只是少一份缓存，下次换轨会重新取。⑦版本纪律 —— 本轮按 Ari 指令升语义版本号：versionName 与 tag 2.4.1 升 2.4.2、versionCode 1042 升 1043、label 同日递增到 1022.3。⑧覆盖安装口径 —— 无清单与组件变更，可直接覆盖安装；本次升级不再清空缓存。⑨履历追加式不覆盖 —— 历史段保持原样，本轮只在其上方新增一条，版本号 2.4.1 升 2.4.2、code 1042 升 1043。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.1 / code 1042 （【code 1042 —— 离线读到别人音轨的字幕：缓存与印章各有一个口子】①真机（10-22 17:22:21 截图）切到新作品那部六轨列表的第一轨（一分五十四秒），预取池**正确拒绝**了 —— 依据是同长度在预取池里对应着没有字幕的轨；可下一秒磁盘缓存仍然命中了另一部作品的同长轨字幕，屏上放的是别人家的台词。②根因一 —— 两条兜底路径的判据不一致：预取池有「时长歧义」的负证据，而磁盘缓存只比身份键；离线时手上没有作品键，缓存对「唯一候选」直接放行（这条口径本身是为治「过期作品键造成假漏」定的，没错），于是缓存成了绕过歧义判定的后门。③修法一 —— 给缓存加一道时长闸门，与预取池共用同一把尺子：任一作品存在等长但明确无字幕的轨、或该时长在池里跨两部以上作品 ⇒ 缓存也不命中，宁可空白；池子为空时一律放行（没有证据就不能反向封死缓存）。缓存可用性读数与状态卡同口径，避免「说有垫背却读不到」。④根因二（第二个口子）—— 字幕 JSON 是异步到达的，而「主人印章」取的是宿主状态 Map 的活值；真机 17:24:34.358 这份两分零三秒轨的 JSON 到达并盖印，宿主 17:24:34.859 才报已切到八分三十四秒那轨 ⇒ 印章记成了下一轨 ⇒ 一秒后「切回原轨」被误判，把这份字幕认领给新轨、还盖上新轨的时长戳写进缓存。⑤修法二 —— 印章的时长分量以「这份 JSON 自己的归属」为准：预取池与磁盘缓存都按时长取文件，说得准；与活值身份里的时长对不上就**作废印章**，不走身份认领，交回选择键 / 重建窗口 / 换作品三条有独立证据的路径。两处判据都抽成纯函数进单元测试。⑥索引口径 —— 被 1041 写坏的那条「内容属于甲轨、标签写着乙轨」的条目与正常条目长得一模一样、无法分辨，索引版本四升五让它整批作废，缓存目录从干净状态重新积累（这是本轮为正确性认下的唯一代价）。⑦版本纪律 —— 继续只升 code：versionName 与 tag 保持 2.4.1、versionCode 1041 升 1042、label 同日递增到 1022.2。⑧覆盖安装口径 —— 无清单与组件变更，可直接覆盖安装；升级后旧缓存条目会被整批清掉，属预期行为不是丢功能。⑨履历追加式不覆盖 —— 历史段保持原样，本轮只在其上方新增一条，版本号 2.4.1 不变、code 1041 升 1042。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.1 / code 1041 （【code 1041 —— 按钮不跟随播放页消失：关页后多挂 2.7 秒】①真机日志（10-22 11:05:53~11:06:33）四次关闭播放页，按钮收起分别滞后 2.78 / 2.86 / 2.85 / 2.67 秒，四条收起行的「位移快照距现在」是 2615 / 2654 / 2633 / 2679 毫秒，全部顶在快照有效期 2600 毫秒上，期间每次都是先打一行「页面被拖住、压制收起」然后才收起。②根因 —— 关闭动画本身也在写快照：页面纵向平移从零走到一整屏，每帧都在变化即持续续期，动画末帧把位移快照钉在与「拖到极限」同量级的一屏高（2771 像素，单看位移无法区分拖动与滑走）；页面停下后不再续期，但要等满 2600 毫秒，而「探测参考点已从窗口摘除就放行」这条退路不成立 —— 宿主把栈内播放页停靠在屏幕外并不摘除，四次取证全是仍挂着。③修法 —— 快照有效期分两档：探测锚点占屏面积归零（页面真的看不见了）时改用 500 毫秒短窗；仍有可见面积（真实拖动实测三到四成五）时长窗 2600 毫秒原样不动，手指按住页面停在极限位静止的保护不受影响。④回归 —— 分档判据抽成零状态纯函数，单元测试与离线黄金向量各补三条：零面积短窗已过期不再抑制、零面积短窗内仍抑制、有面积长窗不变。⑤顺带清零一个从一千零一十九就红着的假红 —— 跨进程广播契约自检把协议版本钉在一，而协议在那一轮已升到二，此后每轮单元测试都白挂一条失败，真回归会被它盖住；本轮按协议实际值对齐。⑥版本纪律 —— 继续只升 code：versionName 与 tag 保持 2.4.1、versionCode 1040 升 1041、label 跨日归 1 到 1022.1。⑦覆盖安装口径 —— 无清单与组件变更、索引结构版本不变，升级后缓存不清零，可从上一版直接覆盖安装。⑧验证 —— 产物层十八项（版本与履历、分档方法与签名、门三调用点、常量层五百与长窗二千六百、对照包反向锚）与源码层二十六项全绿，单元测试七十项零失败。⑨履历追加式不覆盖 —— 历史段保持原样，本轮只在其上方新增一条，版本号 2.4.1 不变、code 1040 升 1041。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.1 / code 1040 （【code 1040 —— 预取首次命中不再等满 15 秒】①真机日志：11:46:55.153 换轨 → 11:47:10.155 才 prefetch HIT，差 15.002s。②根因：grace 分级只看 diskFallbackReady，手上有上一轨 cues 时无条件走 NO_SUBTITLE_GRACE_MS_CACHED=15000ms，预取池已就绪也要等满。③修法：ZiptreePrefetch.hasCandidate(durMs, workKey) 只查内存索引 + 文件存在性，仓库把它纳入 grace 分级：预取就绪 ⇒ 走标准窗 1000ms。④云端优先不变：1s 内云端 JSON 到了仍以云端为准；晚到的云端 JSON 照旧覆盖。⑤继续只升 code：versionName / tag 2.4.1、versionCode 1040、label 1020.2。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.1 / code 1039 （【code 1039 —— 新下载作品已预取、关代理后仍无字幕】①真机日志 RJ01560108 预取到 26 轨，但换轨时 REFUSE dur=218280ms (no work key hint)：本进程还没在线加载过任何字幕 JSON，freshWorkKey() 为空，1038 的「必须有作品键」把预取池挡死。②取法改受限推断：全池同一时长只对应一个作品键才采用；任一预取包存在等长但明确无字幕的轨则放弃（宁可空白，不放错台词）；推断出的键仍走严格匹配。③无字幕作品也落索引（只有 N 行、没有 T 行），重启后负证据仍在。④裁决窗到点后的兜底补上预取池：代理断开但 Wi-Fi 还在时 isOffline() 为 false，原逻辑只等宿主 JSON、不读预取池，永远判无字幕。⑤版本纪律：versionName / tag 2.4.1 升 2.4.2，code 1038 升 1039，label 1020.2 升 1020.3。未提交、未打 tag、未发版。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.1 / code 1038 （【code 1038 —— 修复三个 bug：bonus 音轨预取、无字幕轨误配、激活状态记忆位残留】①bonus/特典音轨预取不到 —— 旧预取只拿 vtt.optimized.name 拼 optimized/文件名，bonus 轨道的 vtt 文件常在子目录（如 04_omake/xxx.vtt），optimized.name 只给文件名 ⇒ 请求 optimized/xxx.json 404。修法：按宿主算法从 audio.vtt 路径推导完整相对路径 optimized/ + vttPath.replaceFirst(\"vtt\", \"json\")，bonus 子目录随之保留。②无字幕轨误配别的轨字幕 —— 预取池原按毫秒时长匹配，手上多部作品时，等长轨会跨作品挑错；同一作品内也可能同时存在等长有字幕与等长无字幕轨。修法：take 必须传入当前作品键，只取作品键严格相等且时长匹配的轨；同作品键下若存在等长但无字幕轨，直接放弃命中，宁可空白。③激活状态显示错误 —— 设置页把「本会话曾经授权」与「历史上曾经授权」两个记忆位混进判据，LSPosed 未启用或宿主作用域未勾选时仍显示已激活。修法：彻底移除两个记忆位与相关方法，激活只看本轮 ScopeProbe PING/PONG 结果。④索引兼容：旧 3 列 T 行索引仍可读回，新索引写 4 列带 workKey；schema 仍为 4，缓存不清理。⑤版本纪律：versionName / tag 2.4.0 升 2.4.1，code 1037 升 1038，label 跨日归 1 到 1020.2。未提交、未打 tag、未发版。）");
LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.4.0 / code 1037 （【code 1037 —— 日常日志降噪 ＋ 验证链三处根治 ＋ 升 2.4.0】①验证链第一处：产物层 dump 转储的复用判据原本只看体积，一次被中断的转储只写完前几个 dex、体积照样超阈值 ⇒ 被当成有效缓存永久复用，「这个类在不在包里」一律判否、一次跑出三十六条假失败；现在写完追加完整性哨兵，复用时校验「哨兵在、dex 个数对得上」。②验证链第二处：每个脚本按 dex 个数逐个删临时文件，一轮累计七十余次删除撞上环境的批量删除保护、进程被外部掐断、判据没跑完 ⇒ 被记成环境拦截；现在临时 dex 统一落构建目录覆盖写复用、删除次数归零。③验证链第三处：早期版本的包已不在工作区，对应脚本的主验位改由当前最新包承担，判据语义从「本轮回滚生效」升级为「该回滚一直保持到当前最新版」，期望值一个都没放宽。④日常日志降噪主项：缓存层的日志出口原本是「常开一条加调试一条」双写，等于调试开关形同虚设，而它的调用点里写入缓存、盖时长戳、命中判定都是每轨一条；现在拆成日常明细只走调试开关、告警与里程碑常开两路，十二个失败与拒收与用户清理点归常开侧。⑤另外三组随操作次数增长的日志：进出播放页的生命周期两行、预取命中判定的四行、标签普查的一次全量倒出，一并归入调试开关。⑥轮询自证行的写法统一：原来手写闸门判断再走常开出口，现在统一走调试出口，行为不变、只统一写法。⑦常开侧保留清单：挂载与一次性探针、换轨结论与裁决、全部失败与告警、用户主动动作、行一致观测的分钟级汇总（每六十秒一行，是刻意要留的尺子）。⑧版本纪律：本轮升语义版本号，版本号与文件名标签同为二点四点零、code 推到一千零三十七、构建标签跨日归一到二十日第一版。⑨履历追加式不覆盖：历史段保持原样，本轮只在其上方新增一条。版本号 2.3.5 升 2.4.0、code 1036 升 1037。");
LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1036 （【code 1036 —— 设置页返工：吸顶区随滚动变卡片色根治】①现象 —— 页面下滑预览窗吸顶后，预览窗周围的颜色随滚动进度逐渐变成卡片底色，状态栏却保持页面底色，两块颜色脱节。②实测 —— 逐帧采样：吸顶区色带页顶为页面底色、滚动中渐深、滚深后稳定在比卡片还深一档的灰，状态栏恒为页面底色不变。③根因 —— 这是吸顶组件自带的「滚动时抬升」默认效果：内容一滚它就自动给自己叠一层抬升色，随滚动量渐显，不是项目代码铺的底色；页面底色本身全程恒定。④修法·方案B —— 显式关闭该抬升效果，吸顶区恒为页面大底色，与状态栏、根布局绑同一值，任何滚动位置都无色差。⑤方案A不取的原因 —— 状态栏跟随渐变在目标Sdk三十六强制全面屏手势（边到边）下没有官方入口（染状态栏的旧接口已废弃失效），只能画假色带模拟，与「状态栏区域不染色」的既有口径冲突。⑥副作用核对 —— 抬升效果只影响颜色叠加，不参与滚动与吸顶行为，关闭后滚动、吸顶、收起展开全部不变。⑦覆盖安装口径 —— 本轮无清单与组件变更、索引结构版本不变，版本名保持不变只升构建号，可从上一版直接覆盖安装。⑧验证 —— 资源层验抬升关闭属性进包，真机验收以录屏为准：下滑吸顶后预览窗周围与状态栏同为一色、无渐变。⑨履历追加式不覆盖：版本号 2.3.5 不变、code 1035 升 1036。");
LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1034 （【code 1034 —— 设置页第八轮：吸顶不再漏进状态栏、弹窗阴影对齐保存键、说明改挂标题下、四卡底距拉平、四条历史判据收口】①状态卡漏进状态栏（第一条）—— 预览窗吸顶后继续上滚时，页头与状态卡的内容会画进状态栏区域，状态栏里能读到模块状态卡的文字。根因是滚动容器把裁剪关掉了：内容越出容器顶界的部分没有被切住，直接画进了根布局为状态栏留出的空白。恢复该层裁剪后，滚出顶界的内容被切在状态栏下沿，状态栏处只剩页面纯底色。②重启弹窗阴影（第二条）—— 弹出小窗的投影与保存设置按钮不是一套：影子轮廓是矩形，小窗圆角四角的下面露出直角影子，而且浮得偏轻。原因是弹窗的背景交给了一张全透明图，影子轮廓跟着透明矩形走。改成把同款十六圆角的底图直接交给弹窗当背景，影子轮廓跟着圆角走，浮起高度也从六提到八，与保存键同档。③说明改挂标题下（第三条）—— 液态玻璃卡里「环境背景亮度」与「通透度」两行的说明小字原来挂在滑条下方，与「字幕间行距」把说明挂在标题下面的做法不一致。改为统一挂行头副标题：说明文字直接复用既有三语文案零新增，行下方的独立小字整行删除。④四卡底距拉平·根因（第四条）—— 实验性功能与其他两张卡的底边距看起来比字幕外观和液态玻璃窄。量的是可见底距：恢复默认行是四十八高的行，行内垂直居中一颗三十二的胶囊，按钮下方藏着八的不可见空隙，可见底距是二十二；而导出导入、清除缓存这类按钮条的按钮吃满整行，盒底就是墨迹底，可见底距只有十四，正好差八。⑤四卡底距拉平·修法 —— 给按钮条收尾的两张卡的末行外边距补上八的墨迹补偿，补偿量常量单点定义、只允许经收敛函数的补偿参数消费；实验卡由隐藏转可见时的重钉走同一口径，四张卡的可见底距拉平为二十二。⑥四条历史判据收口（第五条）—— 全量验证里四条历史脚本失败，逐条回源核实全是后续轮次的合法重构让旧锚失配、不是回归：离线直读判据因离线兜底加了预取并列分支多出一层括号；补盖写索引判据与同身份让位判据因作品维强约束改成桶装形态；身份未知早退判据因早退块里合法补了未命中计数而正则失配。四条判据全部改写为新形态并在脚本内注明改写原因。⑦注释口径修正 —— 上一轮为保存键投影补的裁剪注释把滚动容器写进了投影祖先链，实际上底栏是滚动容器的兄弟节点、投影链不经过它；本轮在恢复滚动容器裁剪的同时把两处注释的链路口径改对，避免后人按错误注释把裁剪再关回去、让状态栏漏内容复发。⑧覆盖安装口径 —— 本轮无清单与组件变更、索引结构版本不变，升级后缓存不清零；版本名保持不变只升构建号，文件名随构建号前进，可从上一版直接覆盖安装。⑨验证与交付 —— 全量验证脚本通过后出包；三层验证主验本轮四个落点：滚动容器裁剪属性、弹窗背景与浮起高度、行头副标题查表新增两行、按钮条末行外边距补偿。版本号 2.3.5 不变、code 1033 升 1034。");
LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1035 （【code 1035 —— 设置页返工：吸顶漏状态栏改用渲染层裁剪根治】①返工背景 —— 上一轮把滚动容器的裁剪恢复为开，真机实测状态卡仍漏进状态栏：容器裁剪这个开关对吸顶容器自带的滚动行为位移在硬件渲染路径下不可靠，滚出顶界的内容照样画进状态栏。②修法·渲染层裁剪 —— 给吸顶容器铺上页面大底色并打开按轮廓裁剪：轮廓由背景提供，裁剪作用在渲染节点层、对整棵子树生效，吸顶容器收起时越出顶界的部分一律被切在容器矩形内，状态栏处只剩根布局纯底色。③底色绑定 —— 吸顶容器的底色与根布局、吸顶区绑到同一个值，裁剪线两侧不存在色差，不会显出「另一条底色」。④副作用核对 —— 需要溢出容器的只有底部悬浮按钮，它是吸顶容器的兄弟节点不受影响；卡片投影横向有十六边距兜着，裁剪范围与上一轮完全一致。⑤覆盖安装口径 —— 本轮无清单与组件变更、索引结构版本不变，升级后缓存不清零；版本名保持不变只升构建号，可从上一版直接覆盖安装。⑥验证 —— 三层验证主验本轮落点：吸顶容器裁剪属性、底色应用点、按轮廓裁剪开关；真机验收以录屏为准：预览窗吸顶后继续上滚，状态栏处只露纯底色。⑦历史教训 —— 裁剪类问题的验证不能只看源码属性进包，必须在真机录屏上确认绘制结果；容器裁剪开关是建议层的建议行为，不是渲染层的硬约束。⑧版本号 2.3.5 不变、code 1034 升 1035。⑨履历追加式不覆盖，历史段保持原样。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1033 （【code 1033 —— 设置页第七轮：卡片底距统一、菜单上弹、预览窗不再自己弹回完整】①卡片末行底距跳变、四张卡不一致 —— 上一版的做法是布局完成后实测，把末行底距收敛到首行字形顶距的两倍；而首行字形顶取决于各分组容器自己的上内边距：字幕外观卡里三个分组没有上内边距，目标约十四；液态玻璃、实验性、其他三张的分组有十，目标约三十四，四张卡因此差二十，正是用户说的前三张更宽。跳变则来自实现方式：每次切面都新挂一个全局布局监听，快速切换时多个回调在同一次布局后依次触发，后一个读到的容器高度还是旧值，各自算出不同的底部外边距并互相覆盖，一帧内宽窄各来一次。现在改成纯常量四，不测量、不等布局、不看首行，四张卡与三个面的总底距统一为十四。②三个页签离卡片上端再远一点 —— 字幕外观卡的内层上内边距由十六改二十四；只动这一个值，页签与首个选项之间的十由页签自身的下外边距单独负责。③删掉隐藏桌面图标开关下方那行说明小字 —— 该行回到单行四十八高；安全绳不依赖常驻文案，被拒绝时仍会弹出提示。④重启系统界面的弹出小窗跑到屏幕外 —— 底栏按钮距屏幕底只有四十八，系统菜单判定下方放得下，于是菜单一半被裁在屏幕外。改成自绘弹窗：先量高再显式放在按钮上方八，容器圆角十六，这是表达式风格档位，系统默认的菜单背景是四、改不动；上方真的放不下时才退回下方。⑤编辑字幕或切语言时预览窗自己从迷你弹回完整 —— 真因是折叠尺寸的重算判据：它用当前高度是否不小于自然全高来推断已经按这批子视图排过版，可行刚被重建时高度还是上一次的值，而新的子视图一个都没排过版、坐标全是零，判据却为真，于是取到两个零就提前返回，有效位留假，调用方走量不出来就随内容那条分支，直接把窗口弹成完整。修法两条：尺寸重算改成强制重新测量再一律累加，累加只依赖刚量出的行高、与有没有排过版无关；量不出来时折叠态沿用上次实测窗口高，绝不展开。⑥连点切换时预览窗回弹 —— 两个动画器同时在写同一个折叠进度，后一帧被前一个覆盖；开新动画前先取消上一条。⑦未提交、未打 tag、未发版；版本号 2.3.5 不变、code 1032 升 1033。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1032 （【code 1032 —— 设置页第六轮：预览压扁修复、图标成套、隐藏图标安全绳】①页签下方首个选项比另外三张卡更贴 —— 另外三张卡的距离是卡片上内边距加行头内缩，这张卡是页签下外边距加同一份内缩，差四；现在页签下外边距直接取卡片上内边距那个常量。②预览窗从第二行起整片不显示、英文五行全不显示 —— 这是上一轮引入的回归，真因不在位移也不在裁剪，而在父级把内容压扁：折叠时把卡片高度改成三行净高，而预览行容器是它的直接子视图、高度又是随内容，于是父级用三行净高去量它，竖直排列的每一行只能拿到上一行用剩下的高度，第二行起被压、后两行归零；中文首行短所以只丢后几行，英文首行就换行、首行吃光配额所以五行全没。修法：折叠态把预览行容器的高度钉成自然全高，溢出部分交给卡片自身裁切，展开态放回随内容；顺序必须在设置卡片高度之前。③控件下边距统一四，并把这四补给滑块行与色板行 —— 上一轮只给分段行补了。④小图标成套 —— 上一批是手绘实心块，三、四、二混用，一屏里有粗有细；全部重画为统一二描边加圆头圆角，并给隐藏桌面图标补一枚。⑤保存键再上抬，下外边距二十八改四十八。⑥隐藏桌面图标会导致连管理器的打开按钮一起消失 —— 别名一关，包内一条启动入口都不剩，启动意图查询返回空，管理器与系统应用信息的打开按钮都按空隐藏。修法两条：设置页挂常驻的 MAIN 加 INFO 过滤器，该分类不进桌面、但启动意图查询会先找它；隐藏前再做一次运行期自检，若启动意图解出来的组件就是别名本身，则拒绝隐藏并把开关弹回。⑦页签离卡片上端太近，字幕外观卡的上内边距十改十六。⑧保存键投影四角被切成直角、下方平切 —— 投影画在控件盒子之外，祖先链任何一层裁切都会在矩形边界处切断它，上一轮只关了一层、上面还有三层；现在四层全部关掉。⑨模块简介里英文没显示 —— 上一轮拆成两份语言资源，而管理器按调用方进程的语言解析，系统是中文就只读到中文那份；现在把中英合并成一串。未提交、未打 tag、未发版；版本号 2.3.5 不变、code 1031 升 1032。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1031 （【code 1031 —— 设置页第五轮：间距统一、预览几何重算、实验卡空白、桌面图标隐藏】①三个页签的选项间距统一 —— 差异不在行间留白，而在每行尾部：色板行的色点在触摸热区里居中、滑块行的轨道在触摸区里居中，而分段行的四十高实心轨道贴死行底，少了六dp；现在标签下与控件下各留六dp，行间留白九改十二。②迷你预览窗少一行与英文活动行显示不全 —— 真因是首次测量的宽度兜底值只扣了卡片左右外边距、没扣预览行容器自己的左右内边距，推算宽度比真实值宽二十八dp，英文长句因此少换一行、行高被低估，窗口就短一截；另把窗口几何拆成三个独立量（第二可见行顶边、第四行底边、裁剪区间），卡高等于三行净高、不含容器内边距，折叠动作也改到布局完成之后。③四张卡内上下距离一致 —— 上一轮只把字幕外观卡改成十六dp，另外三张还是六dp；现在四张卡上下内边距一律十dp。④重新打开实验性功能后按钮下方出现大片空白 —— 底距收敛的监听是一次性的，卡片隐藏时容器高为零，算出的底部外边距荒谬地大，重启页面时卡片一开始就可见所以正常；现在高度为零时不计算，转可见后再跑一次。⑤英文模式清除预取字幕按钮下移 —— 两枚按钮原先随内容高度，英文标签换两行把其中一枚撑高、另一枚还停在单行；现在整排钉四十高、按钮撑满并强制单行，英文标签同步缩短，缓存说明小字也压短。⑥页头副标题改为悬浮窗与状态栏字幕模块，英文同步缩短。⑦桌面图标名去掉设置二字。⑧新增隐藏桌面图标开关，摆在其他卡片的调试日志之上 —— 桌面入口独立成别名组件，开关只启停别名、不碰设置页本身，否则管理器的打开按钮也会失效；状态存在界面偏好里，点下即生效、不参与保存。⑨保存按钮上抬并加恒定投影 —— 底栏下外边距十二改二十八，按钮关掉默认的按压动画、给固定高度阴影，溢出键给较浅的一档，容器不再裁剪子视图。⑩模块简介改为悬浮窗与状态栏字幕模块，并新增英文资源。未提交、未打 tag、未发版；版本号 2.3.5 不变、code 1030 升 1031。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1029 （【code 1029 —— 设置页第三轮：预览收起重做、连通按钮组、底栏真悬空、语言循环、预存上限十六部】①预览收纳重做（Ari 录屏反馈百叶窗）—— 上一轮的折叠态是另做一张三行视图，收起时两张几乎一样但不同源的画面逐帧交叉淡入淡出，看上去是横向文字在对穿；现在删掉那张视图，折叠等于同一张卡的高度收到三行实测高，内容顶部锚定、底边被裁掉，观感是窗口底边向上抬，展开走同一条线反向即底边向下落，位移让活动行落在窗口中部。②顺带修「收起后背景取色变了」—— 旧折叠视图的面板固定走悬浮窗基色渐变、不跟液态玻璃；容器合一后背景与面板与字幕全是同一批视图同一份绘制、同一次上色，取色不可能再变。③三处横向相连按钮组改 M3E 连通组（外观页签／对齐／备份）—— 相邻间距三 dp，只把相邻内侧圆角收到八 dp，外侧保持胶囊；逐角设置，因为整角同值会把外侧也削平。④底栏彻底悬空 —— 清掉官方浮动工具条自带的浅色容器层与阴影，只保留它的系统栏内边距行为；溢出键补自己的圆形次级容器底，否则裸图标浮在正文上既不像按钮、对比度也不达标。⑤语言胶囊点一下换一种（简中到繁中到英文循环），删除语言选择弹窗；初始仍跟随系统（显示的是系统解析之后的短名），系统态下首次点击从解析结果的下一个开始，不退回简体；无障碍文案补上「点下去会怎样」。⑥预存字幕上限八部改十六部。未提交、未打 tag、未发版。版本号 2.3.5 不变、code 1028 升 1029。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1028 （【code 1028 —— 设置页第二轮审查：页签语义、热区、撤销、字阶、浮动工具条、迷你预览】①外观卡第一段由「颜色」改名「字幕」—— 这一段六项里有四项不是颜色，叫颜色会让人点进来扑空；行态与排版不动，悬浮窗颜色仍留在排版面。②三个不到四十八dp 的可点元素补热区 —— 语言胶囊外面包四十八 dp 容器、恢复默认胶囊四向各扩八 dp、页签组四十升四十八。③四个恢复默认入口全部挂上撤销 —— 与保存同一套回执，撤销只回滚草稿、不落盘。④字阶拉开 —— 页头二十六升二十八、节标题十四升十六并从主色改到次级前景色、字重七百降六百、滑块读数改正文色。⑤底栏改为官方浮动工具条 —— 不再占高度，内容是脏态圆点、未保存读数、溢出菜单与保存；重启系统界面收进溢出菜单，滚动区改用固定九十六 dp 让位。⑥折叠态加三行迷你预览 —— 与完整预览、与真窗同源，收起动画里两块总高单调递减。⑦未打 tag、未发版；版本号 2.3.5 不变、code 1027 升 1028。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1027 （【code 1027 —— 只加诊断、不发版】①上屏行一致观测加连续次数 —— 原来只记总量，百分之三点八的失配读不出是采样相位差还是索引停住。现在前八次失配逐条落明细并带上 streak，连续三次以上另记一段并计入 persistent，汇总行给 mismatch、persistent、streak 三段。②网络通道静默自检 —— 播放页成立二十秒、两条网络通道仍停在挂上未命中、且一条响应都没读到，就落一行 NET_SILENT；只提示、不改判据，离线播放与整部命中本地缓存也会满足条件。③渲染路径、配置项、设置页一字未动，本轮只增加可观测性。④未打 tag、未发版；版本号 2.3.5 不变、code 1026 升 1027。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1026 （【code 1026 —— 删掉「跟随宿主字幕样式」＋ 三张色板各去掉红与蓝】①起因（Ari 2026-10-19 指令）—— 其一，删除跟随宿主字幕样式功能；其二，主字幕颜色、阴影颜色、悬浮窗颜色三处色板删除红色与蓝色。②为什么删而不是修（跟随宿主）—— 这一项上一版才上屏，它跟的是「抓屏那一刻命中 cue 列表的那几个控件」；宿主字幕控件的数量与层级会随长句换行变化，同一句话在换行前后可能落在不同控件上，字号与颜色并不总有稳定语义。跟得住的时候用户看不出区别，跟不住的时候是忽然变大、忽然换色，比不跟更糟，所以整项摘掉，字号与文字色交回用户自己调。③删除范围（一处不漏）—— 宿主侧采样类整个文件删除；配置键与字段、远端配置读取口、抓屏处的采样调用、绘制参数里那个带宿主样式的重载与字号夹取常量、悬浮窗的宿主样式版本号与对应分支、设置页的开关行与三语小字、以及只为它画的那枚矢量图标，全部移除。④色板改动 —— 主字幕与阴影共用一张表，八色去红去蓝后为白、黑、绿、橙、青、紫六色；悬浮窗那张把黑换成深蓝黑，同样去红去蓝后为深蓝黑、白、绿、橙、青、紫六色。红色在深色面板上偏刺眼，蓝色与默认的深蓝黑糊成一片，这是删除的理由。⑤旧配置怎么办 —— 不迁移、不重置。色板行末本来就有自定义色环，存着红或蓝的旧值不在预设表里，会点亮那个环、颜色照旧渲染，用户想换别的颜色随时点一下即可。⑥不变的部分 —— 设置页分组与三卡合一、行头图标与副标题、状态卡降噪、底部提示条与撤销、联动动效、上屏行观测判据、抓取链路与两条网络通道、换轨判据与裁决窗、缓存与预取链路、悬浮窗与状态栏渲染结构，全部一字未动。⑦恢复默认拆回三条（同日补改）—— 上一版把颜色、行态、排版三条并成一条「恢复字幕外观默认设置」，一键就把整张卡拉回默认；本轮按指令拆回：颜色面是「恢复字幕颜色默认设置」、行态面是「恢复行态默认设置」、排版面是「恢复字幕排版默认设置」，每条只重置自己那一面，按哪条都碰不到另外两面。按钮下方的解释小字三条一并删除，卡片里不再有统一的重置容器；末行底距改由切面时按当前可见面各收一次，免得在隐藏面上量出零高度。⑧未提交、未打 tag、未发版。版本号 2.3.5 不变、code 1025 升 1026。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1025 （【code 1025 —— 平台与设置页现代化：组件库升到官方最新、目标系统升到安卓十六、签名补齐三档、审查稿 P0 三项落地】①起因（Ari 指令，四条一起做）—— 组件库升到官方最新版；目标系统升到安卓十六；签名补齐三档；按设置页设计审查稿把 P0 三项做掉。②为什么这次是被依赖链推着走 —— 组件库最新版把基础库拉到一点一六，后者的构件元数据写着「需要构建插件八点六以上」，而八点六又要求构建工具八点七以上；本机原来钉的是八点四，于是构建在检查构件元数据那一步直接失败。结论：要么放弃升库，要么连构建链一起升。选了后者，构建工具用十三，与组件库的末班车对齐。③组件库新版删掉了一批重复声明的主题属性 —— 主色那个属性在旧版里由组件库自己声明了一份，新版只保留基础库那一份，于是七处「从组件库取主色」的写法全部编译失败。改法：改从基础库取同一个属性（同一个名字、同一个语义，只是声明方变了），不是换色值。④目标系统新版强制边到边 —— 三十五个版本起系统无视「不铺满」的开关，十六个版本起连那个开关都不存在；而这一页此前**一处**窗口内边距都没处理过（全仓检索为零），升上去必然页头被状态栏压掉半行、底栏钻进导航栏。改法：给根布局接上系统栏与刘海两组内边距，并且**不消费**内边距，把吸顶与滚动各自的计算留给它们自己。⑤系统栏图标的明暗改由代码算 —— 边到边之后状态栏是透明的，而「这一页的底色」是运行时按深浅色取色槽算出来的，主题里那两个布尔只跟系统深浅色走，动态取色下可能对不上；现在按同一个判据显式设一遍。⑥签名三档 —— 此前交付包实测只有第二档（第一档在最小系统版本不小于二十四时会被默认关掉，第三档压根没开）。踩到两个坑：其一，只写新版属性名不生效，构件元数据里记着「已开启第一档」但包里根本没有证书摘要文件，打包链路读的是老属性名；其二，第三档**没有**老属性名那个写法，写了会在构建配置阶段直接报错。现在第一、二档用老名字、第三档用新名字，三档齐。⑦校验口径也有坑 —— 签名校验工具在最小系统版本不小于二十四时会**跳过**第一档校验并打印「未使用」，这是假阴性；必须显式把最小系统版本压到二十三再验，此时上一版交付包会直接报「缺清单文件」，两边对照才能证明「旧包确实没有第一档」。⑧P0 之一（点得准）—— 行高与色点热区都抬到四十八，这是无障碍下限；只动行高，控件自身高度（分段按钮与恢复默认胶囊仍是四十）不动。⑨P0 之二（窄屏溢出）—— 色板原来是每枚点固定三十四宽、单行排过去，九枚预设加一枚自定义环共十枚，在三百六十宽的屏上比可用宽多出四十多；本机四百二十八宽不会复现，所以一直没被发现。改成自己量自己摆的网格：格子边长取可用宽除以数量的夹取结果（下限四十八、上限五十六），塞不下就换行，最后一行居中；圆的直径仍是二十二 —— 要的是热区，不是把色点吹大。⑩P0 之三（视口）—— 预览窗原来常驻吃掉三百多，加上吸底双按钮，七百高的屏滚动时真正能看见的设置区只剩两行半。现在标题行变成可点的折叠条（箭头随之翻转），收起时走高度动画、展开时淡入，状态落进界面偏好那份独立存储 —— 它不进配置、不发广播、不参与恢复默认。⑪边界 —— 不动页头「只有回到顶部才出现」的滚动语义、不动底栏真实占位、不动卡内无分隔线、不动滑块那三档度量、不动语言胶囊自绘、不动状态卡三态文案、不动缓存与抓取链路。⑫设置页 P1 三项 —— 三张卡收成一张，卡顶三个分段（外观 / 未激活 / 字体）切换只改可见性、零重建；每个行头配一枚图标加一句副标题（只给容易混淆的五条）；状态卡由四种整卡着色降为单色底加有色状态点，只有错误态保留整卡着色。⑬设置页 P2 三项 —— 提示条从系统短提示改为底部浮动条，保存后带撤销；三组恢复默认合并成一条（玻璃卡自己那条保留）；联动显隐改走一百八十毫秒淡出收高，口径仍是消失而非置灰。⑭上屏行观测判据修正 —— 原判据的参照侧取自自身镜像，而那面镜子正是上一帧自己写进去的，读数实际测的是宿主连续两帧的相同率。改为纯自算、只读当前条目游标、绝不回退镜像；两侧来源的固有差异（宿主显示了而我们表里没有）写进类头。⑮未提交、未打 tag、未发版。版本号 2.3.5 不变、code 1024 升 1025。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1024 （【code 1024 —— 让「下载时同步缓存字幕」真正跑通（压缩正文就解压）＋ 缓存与预取池补上作品这一维＋ 删掉离线专用文案 ＋ 适配体检 P1 三项】①起因（Ari 指令与真机日志包）—— 六条：版本号先保持二点三点五、发版前或另行要求前都不动，只升代码；把「下载时同步缓存字幕」做成；离线与弱网一律回退到「无字幕」，上一版那两句离线专用文案删掉；签名有效期先不处理，拿到字幕就当场下载缓存；缓存补上作品这一维，预防多作品时长撞车；适配体检报告里的 P1 三项做完（P1-6 的开关联动不做）。②预取为什么只跑了一半（日志实证）—— 同一份作品文件树在同一场会话里被读到四次：前三次每次都是四千一百四十三字节的压缩正文、按文本解出来是一串替换字符，解析必然抛异常并被忽略；第四次才是两万九千四百四十七字节的解压正文，于是整部作品的字幕偶尔能预取到，全靠「这一次恰好读到解压的那一份」——运气不是能力。③根因 —— 网络层做的是「窥视响应体前若干字节」：同一个响应在多道拦截层各构建一次，先构建的是压缩态、后构建的才是解压态；而窥视侧从不看正文编码，把压缩字节按文本解出来自然是乱码。④修法一（窥视侧）—— 认出 gzip 魔数就地解压，解完再判一次「这段字节像不像文本」：控制字符与非法编码超过阈值就整段放弃，不再把二进制当正文交给下游。⑤修法二（预取侧）—— 解析前先做结构校验（必须以左花括号开头、且含文件树那个键名），不合格只落一行调试日志、不参与自检表评分 —— 那本来就不是「失败」，而是「还没读到完整的那一份」。⑥作品维强约束一（磁盘缓存）—— 身份键只有曲目数、毫秒时长、序号；两部作品若同曲目数、同时长、同序号就会互相顶掉，而且后写的会把先写的从索引表里悄悄挤走（旧条目还在条目表里占字节，却永远取不到）。现在同一身份允许多条并存，命中时候选不止一条就必须用作品键认人；作品键缺失或对不上时放弃命中 ——按既有政策宁可屏幕空白，也不放来路不明的台词。⑦作品维强约束二（预取池）—— 预取时拿不到曲目数，只能用毫秒时长匹配，多部作品同值时会随便挑第一部。现在按作品分组：给了当前作品键就只在该作品内取；没给、且候选跨多部作品时放弃命中并落一行日志。⑧离线文案删除 —— 上一版把「离线且本轨无缓存」单列成第四态，胶囊与悬浮窗各一句专用文案。按 Ari 的口径回退到最简单的表达：离线与弱网一律只显示「无字幕」，那两句文案连同它们的文案函数一并摘掉。预取与磁盘兜底不动 —— 命中就正常显示字幕，没命中就只是「无字幕」。⑨P1-5 宿主上屏行观测（只统计不接管）—— 抓屏时宿主字幕控件上的文本本来就已经拿到（它被用来判定「这条是不是字幕」）；本轮把「宿主实际在显示哪几句」与「我们自算该显示哪几句」做对比并计数，只在比例异常与首次出现不一致时落日志，不改变任何渲染 —— 报告本身的口径就是先观测一版、确认不影响换轨之后再谈接管。⑩P1-7 样式跟随宿主（可选，默认关）—— 抓屏时顺手记下宿主字幕控件的实际字号与文字色，设置页排版卡新增一个开关；打开后悬浮窗按宿主字号与颜色渲染，读不到宿主样式时静默退回用户自己的配置。默认关是为了不让既有用户的观感被动变化，预览区也不跟（设置页与宿主不同进程，读不到宿主控件）。⑪P1-8 命中率与预取读数 —— 复用既有的跨进程缓存统计广播：宿主侧多带四个数值（命中数、未命中数、已预取作品数、已预取轨数），设置页那行占用读数改成「条目数、占用、命中比、预取进度」四段。整作品预取不需要新入口 —— 宿主取作品文件树时已经整部抓完，这里只是把它读出来。⑫边界 —— 不动抓取链路的形状锚点与两条网络通道、不动换轨判据与裁决窗、不动悬浮窗与状态栏的渲染结构、不动设置页分组结构（只在排版卡新增一个开关行）、不动缓存索引的条目形态（索引结构版本仍为四，上一版积累的缓存继续可用）。顺手把上一版漏降级的那条旧版本常开横幅一并降为调试行，启动时只留一行唯一的版本横幅。⑬未提交、未打 tag、未发版。版本号 2.3.5 不变、code 1023 升 1024。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1023");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.5 / code 1023 （【code 1023 —— 修三处真机回归 加 P0-4 落地：宿主版本不显示、适配自检误报、「下载时同步缓存字幕」证实可行并实现】①起因（Ari 真机反馈加日志包与五份作品文件树，2026-10-18 21:21 导出）—— 其一，设置页状态卡下的宿主版本显示为问号加未验证；其二，要求把版本信息放进状态卡；其三，判断下载时同步缓存字幕是否可行。②版本不显示之根因一（读错进程）—— 上一轮把宿主版本存在宿主进程的静态字段里，而设置页跑在模块自己的进程。同一场会话两边的读数直接对不上：宿主日志写着版本二点二二、代码 612、已验证为是，界面却是问号。③版本不显示之根因二（包可见性）—— 清单里没有声明要查询宿主包，而安卓十一以上没有声明就抛包名未找到；即使改对进程，这一条不补也照样是问号。④修法一（清单）—— 加一条只针对宿主包名的可见性声明，不用查询全部包的宽口子（那个会把整机包列表暴露给模块、且上架审核要理由）。⑤修法二（口径收拢）—— 新增一个在当前进程直接读宿主包信息的入口，它不依赖宿主进程里的任何静态字段；设置页只负责排版，判定全部收在一处。真机还纠了一个假设：宿主代码号是 612、不是版本名里那个数字，一切由版本名推代码号的写法都是错的。⑥修法三（位置）—— 宿主版本行从其它卡片搬进状态卡副标题的第二行，与模块自身版本同屏。⑦自检表与键体检复核结论—— 两项都在跑：六条链路逐条有状态迁移，键体检也在首次拿到状态映射时打了一行。⑧但键体检的判据错了（必须修）—— 上一轮用一张合并的六键表去体检所有状态映射，可宿主有两种形状：列表形状带曲目数与当前序号，单播放器形状根本没有这两个键。于是只要播放器那份先到（真机就是先到），必然报缺键降级，而字幕与进度全部正常——指标错了比没指标更糟。⑨键体检的修法—— 只体检列表形状（判据是带曲目数，它也是磁盘缓存身份键的唯一来源），必备键相应去掉单播放器才有的那一个；单播放器那份不再参与评分。⑩「下载时同步缓存字幕」可行—— 上一轮的前提是字幕文件名只能靠猜，本轮被五份真机文件树直接推翻：作品文件树里每条音频条目自带它自己的字幕文件名，字幕条目又写着它自己的优化名；三份包实测十六、十、二十二轨全命中，一个哈希都不用算。⑪密钥也够用—— 作品文件树的请求本身带签名，而签名策略解出来是作品目录级通配（目录末尾星号），同一份查询串原样拼到字幕路径上就是合法请求。⑫为何「下载时」一定抓得到—— 宿主下载或进入作品都必须先取作品文件树才能列文件，那就是我们的入口；用户只要在联网状态下打开过该作品，字幕就已经到本地了。⑬落地一（预取器）—— 新增一个预取类：拦到作品文件树就把整部作品的字幕排队下载（单线程、离线不发起、单作品四兆上限、最多八部作品），并把音轨时长与字幕文件名写成索引，重启后仍能命中。⑭落地二（为何不直接写缓存）—— 磁盘缓存的强身份键要宿主播放列表的曲目数（真机七），而文件树里是二十个音频条目（含子目录与台本），两个口径推不出来。⑮落地三（消费点）—— 离线且磁盘缓存未命中时，按毫秒级时长从预取池取一份，走正常加载路径，由它自己落盘；下一次换回本轨就是强键命中。首轨冷启动那条只取缓存的入口同步补上这一级。⑯为何敢只凭时长认轨—— 预取的时长与宿主状态里的时长是同一个数字的两份副本（真机七轨全中），容差只用来兜浮点抖动；同一作品内时长相同的那几条恰恰是同一轨的不同语言版本，取哪份都是这条轨的字幕。⑰不回退离线文案—— 可行已经被证实且已经实现，所以上一轮的离线提示不取消；且预取没命中时仍会退回看不到字幕的旧行为。⑱自检表新增一项—— 预取链路加入状态自检，分母随之变七；它与其余六项性质不同（那六项是适配锚点，它是本模块自己的能力），故单独标注。⑲边界—— 不动抓取链路的形状锚点与两条网络通道、不动换轨判据与熵决窗、不动缓存键空间（索引结构版本维持四、不清毒）、不动悬浮窗与状态栏渲染、不动设置页分组结构（仅去掉宿主版本那一行）。未提交、未打 tag、未发版。版本号 2.3.4 升 2.3.5、code 1022 升 1023。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.4 / code 1022");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.4 / code 1022 （【code 1022 —— P0 适配体检四项（依据宿主 2.22.0 实包离线体检）】①宿主版本感知 —— 新增一个工具类读宿主版本名与版本号，启动时打一行常开日志（含是否等于本模块已验证版本、本次启动前是否刚被更新过）；与上次记录比对版本号即可判断宿主刚升级。②适配自检表 —— 新增一张表，把六条链路（网络响应构建点、RN 网络模块锚点、播放状态映射、播放页判定、字幕文本匹配、状态栏注入）各自的上报结论收敛为命中、降级、缺失三态，只在状态变化时落一行常开日志，首次判出播放页时再打一张全表，从而把插件没生效与宿主结构变了这两种情况在日志里区分开；状态栏那一条发生在系统界面进程，只代表本进程该项。③状态映射键体检 —— 每个进程第一次拿到播放状态映射时检查六个必备键是否齐全，缺键显式降级并列出缺了哪些，不再静默不动。④离线播放文案 —— 新增联网状态判定与三语文案：离线且本轨无缓存时，胶囊显示离线无缓存、悬浮窗占位显示联网播放一次即可缓存，与本来就没字幕区分开；判定优先用网络能力接口的已校验标志，读不到状态一律视为在线，绝不误报。⑤取证 —— 调试日志开启时把宿主作品文件树原文落盘（最多五份、单份上限一兆），用于反推字幕文件名的哈希算法，为后续在下载时同步缓存字幕探路；调试关闭时只打一行提示。⑥边界 —— 不动抓取链路、换轨判据、缓存键空间与裁决窗，不动设置页既有分组结构（仅在其它卡片首行加一条只读的宿主版本）。未提交、未打 tag、未发版。版本号 2.3.3 升 2.3.4、code 1021 升 1022。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.3 / code 1021 （【code 1021 —— 改：把「没等到官方字幕的等待窗」由 3 秒收到 1 秒】①起因（Ari 2026-10-15 指令）—— 现在是检测到官方没有返回字幕、等 3 秒才调用本地字幕，改为没收到官方字幕 1 秒后就尝试调用本地字幕。②改前的时序 —— 换轨后数据层立刻清空显示内容并进入「待确认」窗口，等宿主自己取回的云端字幕 JSON；窗口到点仍没等到，才由裁决兜底回退本地磁盘缓存。这个窗口就是「等官方」的时长，标准值 3 秒。③为什么有两个值 —— 窗口是分级的：盘上已有本轨缓存时走标准窗（有本地垫背，不必为云端苦等），手上还握着上一轨的缓存、而盘上又没有本轨缓存时才走 15 秒长窗。本轮只改标准窗这一个数。④改动 —— 标准窗三千毫秒收到一千毫秒。只动一个数值，不动任何结构、不动分级逻辑。⑤为什么 1 秒够 —— 真机实测「换轨到字幕 JSON 到达」的正常延迟是 115 毫秒与 345 毫秒，缓存命中时约 0.2 秒；1 秒足够把「其实有字幕」的轨整个滤掉，真没等到就地取本地，用户体感从「等 3 秒」变成「等 1 秒」。⑥保持不变的部分 —— 15 秒长窗一字未动（那条路上盘上没有本轨缓存、没有本地可退）；已确认离线时直读本地一字未动；提前收窗取「提前收窗值与窗口值的较小者」，窗口变小后它与裁决同时到点，由裁决先行、提前收窗在已裁决时直接空转。⑦联动约束复核 —— 换轨上报后的静默期必须严格大于本窗口，否则会复现「上报、作废、上报」的死循环（974 的教训）；静默期是 20 秒，窗口收到 1 秒后余量更大，约束仍然成立。⑧不清毒 —— 本轮只改等待时长、条目形态未变，缓存索引结构版本维持 4，上一版积累的缓存继续可用（与 1014 同一处理）。⑨安全边界 —— 不动抓取链路、云端优先与本地兜底策略本身、页面判定、悬浮窗与状态栏渲染、设置页与配置链路；只改一个等待时长常量与随它同步的三处注释交叉引用。未提交、未打 tag、未发版。版本号 2.3.3 不变、code 1020 升 1021。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.3 / code 1020 （【code 1020 —— 修：关掉代理后切音轨拉不起本地字幕 ＋ 没有缓存的音轨显示别的音轨的字幕】①起因（Ari 真机日志包，2026-10-14 17:18 导出，跑的是**已发布**的 2.3.2 与 code 1019）—— 宿主使用过程中关掉代理，之后切换音轨拉不起本地字幕；而没有缓存到字幕的音轨，会显示已经缓存的其他音轨的字幕。两个现象指向同一处结构缺陷：缓存索引的键空间里**没有作品这一维**。②根因一（弱键兜底会认错人）—— 查缓存有两条路：强键是「曲目数 加 时长毫秒 加 曲目序号」的三元组指纹，弱键是只有「曲目数 加 序号」的选择键。任何两部作品的同序号音轨都会撞在同一个弱键槽位上。本场两次按弱键兜底命中，**两次放出来的都是别的作品、别的时长那条轨的台词**（16:18:19 与 17:14:54）。同一份字幕在写入时也会被弱键互相顶掉。③根因二（作品键会过期，却仍被当成否决依据）—— 命中时的跨作品校验用的是最近一次抓到在线 JSON 那一刻记下的作品路径。可它只在抓到在线 JSON 时刷新，而切轨那一刻这部作品的字幕还没到手，它便停在上一个作品；但它离上次刷新不到三分钟、仍落在新鲜窗口内，于是三段连续否定（17:17:45 与 17:18:02 与 17:18:34）否掉的恰恰是**正确**的那一条 —— 这就是关掉代理后拉不起本地字幕。同场的反证在 17:16:03：强键命中之后六毫秒到达的那份 JSON 与条目同属一个作品，说明含毫秒级时长的强键本身足以定归属。④根因三（同轨重写按弱键找前身）—— 写入时把同一个弱键槽位上的旧条目当成自己的前身摘掉，而那槽位跨作品共用，于是一部作品写自己的一条轨会把另一部作品那条**已经能命中**的条目从条目表、弱键表和强键表里一并摘掉；真机 17:16:55 摘掉之后，十七秒后那次换轨的主键查询直接落空，它是根因二的上游。⑤改动一（查缓存只认强键）—— 弱键兜底整条删除；强键未知（即时长未知）时按 Ari 的政策**放弃命中**：宁可屏幕空白，也绝不把来路不明的台词放上去。可用性查询同步收成同一口径。⑥改动二（作品键降为只作取证）—— 命中时作品键不一致只打一行日志，不再否决命中。⑦改动三（前身按文件识别）—— 同轨重写的前身改由文件名定位，而文件名由作品键与轨标签共同决定，同一个作品同一条轨必然同名，由此彻底离开跨作品共用的弱键槽位。⑧改动四（时间轴校验补反向）与改动五（清毒）—— 除了字幕最大结束时间不得超过时长加容差，再补一条条目自己记的时长必须与本次请求的时长一致，后者才是有区分力的那一条；缓存索引结构版本三升四，把按旧口径写下的条目整批作废、重新积累。⑨安全边界 —— 不动抓取链路、云端优先与离线兜底策略、页面判定、悬浮窗与状态栏渲染、设置页与配置链路；缓存类的对外签名一字未改，数据仓库与配置总线零改动。未提交、未打 tag、未发版。版本号 2.3.2 升 2.3.3、code 1019 升 1020。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.2 / code 1019 （【code 1019 —— 修：重启后每个作品的第一轨字幕不对（首轨压根不取缓存 ＋ 认领成功却没改签暂存标签，写歪的条目仍能被副键命中）】①起因（Ari 真机日志，2026-10-14 16:23 导出，跑的是 code 1018）—— 重启 App 后打开播放的每个作品，第一轨字幕不对；跳到第二轨及以后就正常。日志还原出的是同一体系下的**两种**失败。②失败一（首轨根本不取）—— 进程首次观测到播放列表身份时只种基线、刻意不发换轨通知，而数据层读缓存的三条路全挂在换轨通知之下 ⇒ 云端那份 JSON 没到手时，首轨永远是空的。铁证：16:14:38 本地缓存可用为真，二十秒后仍是 lastJson 从没来过且 cues 为零。③失败二（认领了却没改签）—— 换轨通知已把这份字幕认成新轨的（四条认领判据之一成立），但暂存落盘仍按**到达那刻**的旧标签写。真机 15:03:27 与 15:04:13 两例：同一份 13086 字节的字幕被写到三个不同槽位，其中 tc 等于九那个槽把**别的作品**的字幕写成了这一轨的。④失败二的放大（读取侧）—— 补盖时长的时间轴校验已经把它认出来了（字幕最大结束时间383.733 秒超出该轨时长 208.08 秒），但只是拒绝补盖、把它留成孤儿，而孤儿**仍然留在副键表里可被命中** ⇒ 16:18:19 按选择键回退命中，屏幕上放的是别人家的台词。⑤改动一（首轨入口）—— 种子路径补一条只取缓存、不挂起不裁决不关窗的入口。它比换轨路径宽松，是因为这里根本没有等待决策：读盘只可能让首轨早一点有字幕，不可能把云端字幕顶掉（云端 JSON 到达照旧整份替换）。⑥改动二（认领即改签）—— 认领成功时把认领到的目标键写回到达印章与暂存标签；同时冻结一枚「到达印章已知陈旧」的旗标（到达那刻手上就挂着换了作品、或列表正在重建的证据），兑现时按它分流：印章可信用印章，印章已知陈旧就用权威目标键或兑现时刻的读数。两条规则不冲突 —— 靠到达时刻冻结的证据旗标分流，而不是靠时间先后猜。⑦改动三（读取侧补校验与自愈）—— 副键命中同样过一遍时间轴交叉校验（与补盖同一把尺子）；证伪即当场把该条目连同文件一起删掉，不再只是拒绝补盖。⑧改动四与五（清毒与可读性）—— 缓存索引结构版本二升三，把已经写歪的旧条目整批作废、重新积累；缓存日志里的作品名原先只取路径末段、所有作品都打成同一个词，改为取末两段以显出 RJ 号。⑨安全边界 —— 不动抓取链路、云端优先与离线兜底策略、页面判定、悬浮窗与状态栏渲染、设置页与配置链路；改动集中在首轨的取数入口、缓存标签的写回、以及读取侧的校验自愈。未提交、未打 tag、未发版。版本号 2.3.2 不变、code 1018 升 1019。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.2 / code 1018 （【code 1018 —— 架构审查三项：检测前的两道闸抽成纯判定层、切断 util 包到数据层的反向依赖、三处 dp 转 px 合并归口】①起因 —— 第二轮架构审查（报告 架构审查报告-20261014）指出三处结构性欠账，本轮按 Ari 指令一次做完：只升 code、不动语义版本号。②第一项（检测前置闸）—— 那个四百行的检测方法，头两段其实是纯前置闸：输入只有当前时刻、上次检测时刻、是否强制复检、跟帧循环是否在跑、页面最后运动时刻，输出只有过或不过。现在把它们抠成一个零状态的纯判定函数，判据顺序与阈值一字未改；写字段与改心跳节奏这些副作用全部留在原处。收益是这段判据从此可以离线喂真实采样节奏对照，而它决定的正是主线程掉不掉帧。③第二项（依赖倒置）—— util 包按约定是公共底座，本该谁都能依赖它、它不依赖任何人，实际却反向依赖了数据层：状态栏字幕桥直接引用数据仓库与字幕条目类型，网络诊断日志也回头找数据仓库要上下文。现在桥只依赖一个只吐算好结果的接口，由数据仓库去实现它，因此调用点一个字都不用改；诊断日志则改读 util 自己的上下文登记点。包级依赖图不再成环。④第二项的安全性 —— 桥是跨进程字幕链路的唯一通道，改错了会整条不显示，因此本次刻意选了零调用点改动的做法：接口由数据仓库本尊实现，传进去的还是同一个对象。⑤第三项（dp 归口）—— 三个自绘视图里各写了一遍 dp 转 px，三处语义本来就相同，现在合并到一个公共方法。刻意不用返回整数的两个旧口径，因为这三处的入参出参都是几何中间量（描边宽度、三角形边长、内缩量），取整会丢精度。⑥行为等价 —— 三处移植都保持逐行同源：检测判据的两道闸顺序与比较符原样，状态栏那一行的取法原样（含空串语义与三个各自加锁的读方法序列），dp 换算等价于原来那行乘法。⑦验证 —— 源码层与字节码层判据、一键全链回归，以及与上一版交付包的同目录逐字节对照。⑧安全边界 —— 不动抓取链路、缓存策略、设置页与悬浮窗渲染、状态栏接收端；改动集中在判定层抽取、依赖方向与数值口径归口。⑨未提交、未打 tag、未发版。版本号 2.3.2 不变、code 1017 升 1018。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.2 / code 1017 （【code 1017 —— 修：字幕缓存的索引一旦作废，盘上旧文件就成永久孤儿，缓存目录只增不减】①起因（Ari 真机日志，2026-10-14 14:34 导出）—— 她报更新版本后之前缓存的 26 轨没了。日志还原出的时间线是：26 条条目在 11:21:35 被索引读回、11:51:58 仍在向设置页报数，11:52:13 被一条来自设置页的清空指令删掉；而那一场跑的是 code 1014，比装 1016 早两个半小时。结论：与升级无关，是清空入口被显式触发，本轮不动那条链路。②顺手挖出的真问题 —— 翻缓存目录时发现「索引结构版本不匹配」那条分支只把内存索引丢掉就返回，盘上的单轨文件一个都没删。③后果 —— 条目没了、文件还在，占用字节数从零重算，而淘汰只按内存里的总字节数挑人，于是这些孤儿永远选不中，只有同作品同轨重新缓存、覆盖写同名文件才会回收。code 1012 把索引版本加一之后，那一批旧文件就一直躺在用户盘里，缓存目录只增不减。④改动一（作废即清扫）—— 索引结构版本不匹配时不再空手返回：把目录里已失去引用的单轨文件清掉，并立刻重写一份空索引，免得下次开进程再判一次不匹配。⑤改动二（开机顺手扫）—— 进程初始化读完索引后补一次孤儿清扫，把历史上各处遗留的半成品一并回收，例如写完文件、落索引之前崩溃留下的残件。⑥清扫的安全性 —— 只删扩展名为 json 的普通文件，白名单是当前内存索引引用的文件名加索引文件本身，正在写入的临时文件一律不碰；因此不可能删掉任何可命中的缓存，最坏情况是把一份孤儿留到下次再删。⑦顺序与自愈 —— 先删文件、再落索引，与既有整库清空同一顺序：万一中途崩溃，残局是索引引用着已不存在的文件，而读索引对单文件缺失本来就是丢条目不报错，两个中断点都能自愈。⑧安全边界 —— 只动缓存索引与缓存目录的回收；抓取链路、云端优先与离线兜底策略、设置页与悬浮窗渲染一字未动。⑨未提交、未打 tag、未发版。版本号 2.3.2 不变、code 1016 升 1017。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.2 / code 1016 （【code 1016 —— 设置页五条：实验卡底色与文案、状态卡提示、模块激活改为「授权即激活」】①需求（Ari 五条）—— 其一，实验性功能卡片底色改为与其他卡片一致；其二，启用实验性功能下方小字全部删除；其三，字幕缓存下方小字改为「播放过的音轨字幕会自动缓存，超出储存上限后按最早缓存顺序自动清除」；其四，已打开实验性功能之后再点击状态卡时弹消息条「你已经打开实验性功能，无需进行此操作」；其五，模块激活逻辑改为：在插件管理中给本插件授权了宿主 APP 即视为模块已激活。②需求一之根因 —— 卡片底色是一份**逐个白名单**（refreshCardTints 挨个 tint 五张卡），上一版新建的实验性卡片没被加进这份名单，于是它顶着样式默认底色、与其余卡片对不上；本轮把它补进名单，五张卡走同一个底色源。③需求二与三 —— 总开关下方那一段说明整段删除（连文案枚举一并摘掉，不留死代码）；缓存说明按新口径改写，去掉了「断网与飞行模式」的旧说法与写死的容量数字，改说「超出储存上限后按最早缓存顺序自动清除」——上限由配置决定，文案不再替它背书。④需求四 —— 连点五次是**未解锁时**的入口，一旦开着这个手势就没有意义了；原先静默返回会让用户以为「点了没反应」，现在改为直接弹一条消息条说明无需此操作，并把连点计数清零（免得退出实验功能时残留旧计数）。⑤需求五之实现边界（关键）—— 插件进程**读不到** LSPosed 的作用域勾选状态（那是管理器的私有数据），唯一的证据是「宿主的 PONG 回来过」。所以把「曾确认授权」这件事**落盘**（界面偏好里的一个新键）：此后即使没启动宿主、甚至重启手机，也一直视为「已激活」；从未握手成功过的（新装、或没勾作用域）仍显示「未激活」并给出引导。⑥需求五之判定收口 —— 激活判定从三分支收成两分支：只看授权位，原来的「已授权但宿主不存活」中间态（DLsiteSound 未运行）整条删除；页面可编辑性与保存按钮仍旧只看授权位，这一条本来就没变。⑦安全边界 —— 只动设置页的显示与提示、以及状态卡的激活口径；探测机制、配置链路、卡片内容与顺序、播放页与悬浮窗渲染一字未动。⑧验证 —— 源码层加 V 段判据；dex 层以 1015 包为反向对照，锁新增文案与移除项只在新包体现。⑨未提交、未打 tag、未发版。版本号 2.3.2 不变、code 1015 升 1016。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.2 / code 1015 （【code 1015 —— 新增「实验性功能」卡片：默认关闭、连点状态卡五次解锁、版本升级后保持】①需求（Ari 五条）—— 其一，新增实验性功能卡片，默认关闭，连续点击五次状态卡开启，即使用户更新插件版本也保持开启（除非用户自行关闭）；其二，卡片摆在「液态玻璃效果调整」与「其他」之间，未开启时不显示；其三，把「字幕缓存功能」移入该卡片并改名为「字幕缓存」；其四，卡内加功能总开关，关闭时下属所有功能关闭加开关置灰加相关缓存全部清除，卡片在保存后不显示；其五，版本号升为二点三点二。②持久化（对应「升级后保持开启」）—— 新增配置键 experimental_enabled，默认关；它随既有配置链路走（标准配置 JSON 与本地偏好两条都写），键名冻结、配置库不清，因此覆盖安装升级之后仍然保持用户上次的选择，直到他自己把总闸关掉。③显隐判据 —— 「草稿或已保存」二者之一为真就显示：刚连点五次解锁时草稿为真、卡片立刻出现（否则用户看不到反馈），已保存为开启时当然显示；关掉总闸并保存之后两者都假、卡片消失，正是需求第四条要的那条。④解锁入口 —— 状态卡上连续点击五次，五次必须落在相邻间隔不超过三秒的连续序列里（中途停顿超三秒即清零重数），免得把几个月里的偶然点击累计成解锁；同时把状态卡的点击涟漪抹掉，不把「这里能点」泄露给普通用户。解锁只改草稿并当场显示卡片，仍需点保存才写入配置，与其余配置行完全一致、不给隐藏入口开特例。⑤关闭总闸的三件后果 —— 卡内子功能一律关掉（草稿当场置假）、子开关置灰（只改界面、不写配置键）、相关缓存全部清除（走既有的「清除所有字幕缓存」显式广播，宿主执行完回执统计再弹提示）。⑥配置层不变式 —— 在 clamp 里补一条「总闸关则卡内子功能一律关」，这样任何读配置的路径都遵守同一条规则，包括手工编辑过的配置、旧版本导入的配置、以及宿主那一侧；界面侧的置灰与它口径一致、互不打架。⑦落点与边界 —— 字幕缓存整组从「其他」卡片整体搬进实验卡（成为该卡最后一行，纳入同一套底部收敛），「其他」卡的最后一行仍是备份恢复那排按钮；页面判定、吸附、预览、液态玻璃、状态栏与悬浮窗渲染一字未动。⑧验证 —— 源码层加 U 段判据（新键七处同步加不变式加卡片落点加连点解锁加置灰与清缓存）；dex 层以 1014 包为反向对照，锁新增符号只在新包出现。⑨未提交、未打 tag、未发版。版本号 2.3.1 升 2.3.2、code 1014 升 1015。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1014 （【code 1014 —— 修：云端优先的窗口分级漏了「本地有垫背」这一档 + 兜底读盘用错了钥匙】①真机回归（2026-10-14 10:24:32，Ari 关代理后重开宿主，RJ01609334 五音轨）——10:25:07 从序号零切序号一，上一份 JSON 从没来过、手上一片空白 ⇒ 等待窗三秒 ⇒ 三秒后磁盘命中，本地字幕出来了；10:25:22 从序号一切序号二、10:25:25 从序号二切序号三，两处都因为手上还握着上一轨的一百四十八条 cues 而走十五秒长窗，盘上明明有这两轨的缓存却要干等满十五秒，Ari 体感就是「本地字幕用不了」（日志 10:25:30 导出，裁决点 10:25:37 尚未到）。②破口一（窗口分级）—— 分级只看了「手上有无 cues」，漏了「盘上有无本轨缓存」。手上有 cues 的原意是「这部作品已被证明有字幕，多等一会儿云端」，但**本地已有该轨字幕**时这个理由不成立 ——云端拿不到就地落本地，等一个标准窗口足够。现改为只有「手上有 cues 且盘上无本轨缓存」才用十五秒长窗。③破口二（兜底钥匙）—— 裁决兜底读盘用的是全局观测键（宿主最近一次报出的身份与选择键），而宿主重建列表或连续快切时它可能已指向别的轨 ⇒ 查不到本轨缓存而空手而归。现于换轨入口记下本次**目标键**（两个新字段），兜底优先用它，观测键只作退路。④新增 hasDiskCacheFor —— 纯内存索引查询、无磁盘 IO，命中口径与既有兜底读盘完全一致（身份主键 → 选择副键）。⑤端到端语义 —— 切轨 ⇒ 立刻清屏（软挂起、上一轨 cues 隔离）⇒ 三秒内云端 JSON 到了就用云端；没到就就地读本地，加载路径会自动撤销软裁决并把窗口开回来，两路都不丢。⑥安全边界 —— 云端优先不变（依旧先等云端），改动只在「等多久」与「兜底查哪把钥匙」两处；页面判定、三档锚点阶梯、悬浮窗与状态栏渲染一字未动。⑦索引结构版本维持二、不清毒 —— 本轮只改标签来源与等待时长，条目形态未变，上一版起积累的缓存继续可用。⑧验证 —— 源码层新增 S 段判据（窗口分级新形态 / 两个新字段 / 新探测方法 / 兜底目标键）；dex 层以上一版包为反向对照，锁「新增符号只在新包出现」。⑨未提交、未打 tag、未发版。版本号 2.3.1 不变、code 1013 升 1014。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1013 （【code 1013 —— 修：暂存落盘的轨标签取自「兑现那一刻」而不是「JSON 到达那一刻」，快速换轨会把一条音轨的字幕错标到另一条音轨头上】①取证（Ari 真机 2026-10-14 挂代理场）—— 云端链路全绿：73 / 190 / 256 / 174 四条 JSON 全部解析成功，换轨字幕跟得上，在线全程未读本地（云端优先生效，符合上一版设计）。②但日志把一处时序缝隙暴露了出来 —— 落盘是「先暂存、等权威轨标签」，而兑现时取的是**当时**的当前选择键；暂存之后 2.5 秒内若又换到别的轨，兜底兑现就会拿**另一轨**的标签去写这份字幕。③这次没炸只是被躲过去 —— 紧接着到达的新 JSON 把上一份暂存按代数令牌作废了（等于没写），是运气不是修复。④判据来源（不靠猜）—— 换轨入口自己的说明与真机实测一致：宿主切音轨时序号**立刻**翻，新轨 JSON 约 165ms 后才到 ⇒ JSON 到达那一刻盖的选择键印章**就是**这一轨的权威标签，兑现时刻的读数不是。⑤改动一（标签来源）—— 暂存时一并记下那份 JSON 自己的选择键印章，兑现时优先用它；印章读不到才退回当前读数，行为与上一版完全一致。⑥改动二（少丢一条）—— 「宿主复用自己 JSON 直接恢复」这条早退分支也补上兑现，否则那条暂存必被下一次暂存作废、永久丢一条缓存。⑦安全边界 —— 只动「缓存条目的轨标签从哪取」，页面判定、三档锚点阶梯、云端优先与离线兜底策略、状态栏与悬浮窗渲染一字未动。⑧索引结构版本不动 —— 本轮只改标签的来源、不改条目形态，且上一版起写入的条目在本场实测中配对正确，无需再清一轮缓存。⑨未提交、未打 tag、未发版。版本号 2.3.1 不变、code 1012 升 1013。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1012 （【code 1012 —— 删手动缓存开关：改成云端优先、本地兜底；修缓存字幕与音轨错位】①现象（Ari 真机）—— 其一，本地字幕能显示了，但显示的字幕与正在播的音轨对不上（播的不是这一轨的字幕）；其二，播放页那枚缓存开关胶囊跑到了屏幕左下角。②取证一（胶囊错位）—— 门控读数与 testID 普查在上一版已双双给出答案（该出现、有缓存、总闸开、收起键已认到、按钮簇已推出），本轮读数再进一格：胶囊确实出现了，锚点来源是结构推断档，但纵向中线取自那个更靠下的容器，于是被推到了屏幕下方；位置来自同一个推断，横竖都不必再修。③取证二（字幕错位，硬证据）—— 真机日志里**同一个播放序号**出现了两个不同的时长标签：本地缓存可用性那行解出的身份键带时长一千二百五十二点五六秒，而同场会话的缓存命中那行解出的身份键带时长一千六百九十八点七六八秒，两者解出的序号相同。再叠加宿主自己的时长读数本就滞后 —— 播放列表已切到下一个序号时，一千八百多次采样里时长仍报着上一个序号的数值。说明写盘那一刻读到的「序号 + 时长」是**撕裂的一对**，贴上去的轨标签根本不是这张字幕真正所属的音轨。④根因 —— 宿主取字幕的时机是用户点下音轨那一刻，比播放列表的当前序号更新更早，于是加载字幕那一刻读到的选择键往往还停在上一轨，旧的落盘口径直接拿它当缓存键，字幕就被整批标错轨；断网读回时命中的是别人家的字幕。⑤改动一（删按钮）—— 播放页那枚缓存胶囊整套视图与落位逻辑全部移除，本地缓存不再需要用户手动开关。⑥改动二（云端优先、本地兜底）—— 缓存读写改为全自动：换轨时不再主动读本地，先照旧等宿主取回的云端字幕；只有裁决窗内一直没等到（云端给不出）才回退本地磁盘缓存；另加一条已确认离线（无活动网络）时直接读盘，免得飞行模式下干等一整个裁决窗。⑦改动三（落盘标签修正）—— 抓到云端字幕不再立刻落盘，先暂存，等权威轨标签（换轨通知的目标选择键；没有通知时用一个短延时兜底）到了再写，从根上消掉错位。⑧改动四（清毒）—— 缓存索引结构版本加一，盘上已被标错的旧条目整批作废，重新按正确标签积累。⑨安全边界 —— 只改「字幕从哪来」与「缓存怎么贴标签」，页面判定、三档锚点阶梯、悬浮窗与状态栏渲染一字未动；离线判定读不到状态时一律按「有网」处理，行为与改动前一致。版本号 2.3.1 不变、code 1011 升 1012。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1011 （【code 1011 —— 修：缓存胶囊不出现（簇推断被全屏手势层挡住）+ 日志精简】①现象：真机复测（首次真正跑上上一版）门控读数是「三个开关全过、收起键已认到、按钮簇仍为 null」——wanted true avail true cfg true cc false mem false close true cluster false，即胶囊唯一缺的就是第三档锚点。②取证（静态判据照不到、只能靠真机读数）：收起键单次会话认到八十一次，矩形左边距六十、键宽一百四十二；同页主滑条 x 六十宽一一五三（屏宽一二七二）即右边距五十九 —— 左右内边距实测对称。而播放页 testID 普查里紧邻收起键的是自 x 零起的全屏手势层，它恰好就是旧判据要找的那个「最后一个可见子」，于是「最后一个可见子在收起键右侧」永不成立、簇推断恒为 null。③改动一（簇推断）：上溯判据由「最后一个可见子」改为「存在可见子整体位于收起键右侧」，手势层因左边界落在收起键左边自然被排除；右侧按钮簇改由「右侧可见子的外接矩形」给出，太宽才下潜收窄。④改动二（第四档兜底）：结构推断三档全失败时，用对称几何把收起键的尺寸与纵向中线镜像到屏幕右端，依据就是②里那组六十与五十九的对称实测 —— 真机上「锚得略偏」远好于「按钮根本不出现」，因为那枚胶囊是本地缓存模式唯一的开关，不出现等于整个离线字幕功能不可用。⑤改动三（日志精简）：认到官方控件的日志加整进程去重 —— 真机五十二秒里这一条自重打了八十一遍，根因是「本趟已认到」这个守卫拦不住下一趟的新扫描对象，而短路条件里还挂着永不置真的普查完成位；现在首次认到常开作里程碑、之后一律降诊断级。普查与顶栏 tag 抄写同降诊断级，普查并补一条六十秒时间窗收口（原来「样本收满才停」在真机上等于永不停）。⑥安全边界：只改「胶囊锚点从哪来」与「打多少日志」，页面判定、三档原有锚点的优先级与本地缓存口径一字未动；对称兜底排在前三档之后，拿不到收起键时行为与上一版完全一致。版本号 2.3.1 不变、code 1010 升 1011。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1010 （【code 1010 —— 修：普查在进播放页之前就停摆（胶囊仍不出现的第二个根因）】①现象 —— Ari 真机复测（日志 2026-10-13T18_52_26）：本地缓存字幕胶囊仍不出现；门控三个开关全过（wanted / avail / cfg 均真），三档锚点却全丢（cc / mem / close / cluster 均假）。该日志横幅实证为 code 1008 包，code 1009 的形态修复尚未跑过真机。②取证 —— tag 普查在进播放页之前就永久停摆：18:52:36 至 18:53:01 打出 census 第 2 至第 10 条（样本仅 14 个），而进入播放页是 18:53:47，播放页顶栏那两枚控件的 testID 一次都没被抄到。读源码定位到根因：censusTag 里把「日志条数打满」误当成「普查结束」，日志一满就置 sTagCensusDone 为真，于是热路径上的非真判断把后续所有 View 的普查统统挡掉。③修法一 —— 解耦「打印上限」与「普查终止」：只有样本集收满（48 条不同 tag）才置 done，日志条数仅控制打印（上限 14 条、每 3 秒最多一条）。④修法二 —— 「像顶栏」独立预算放宽：关键词补 CLOSE / HEADER，上限 8 升 12；并新增 dumpTagSamples()，在门控判定「锚点全丢」的那一刻把窗口内普查到的全部 tag 样本原样抄一条（最贴近现场的唯一读数），给「顶栏控件的 testID 究竟长什么样」这一问兜底。⑤安全边界 —— 只动诊断与比对层：不改判定口径、不改胶囊的落位阶梯与状态机；dumpTagSamples 受门控快照节流、同一现场只打一次；所有新增逻辑都包在 try 里，绝不因认控件把整趟扫描带崩。⑥结论 —— code 1009 的形态归一化（normalizeTag 加后缀匹配）仍是根因修复，本轮补掉的是「诊断能力在关键时刻缺失」的第二个 bug，使「顶栏两个控件到底叫什么」在任何一次复测里都能被读出。版本号 2.3.1 不变、code 1009 升 1010。");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1009 （【code 1009 —— 修：本地缓存字幕胶囊不出现 + 飞行模式读不出本地字幕（code 1008 取证件给出的答案）】①根因 —— 判定官方顶栏那两个控件，用的是宿主 TEST_IDS 表里的**属性名**（字幕键与收起键那两条大写下划线常量），而这两个属性的**取值**是短横线形态：反汇编里 testID 取的是属性、真正落进视图的是值，于是两趟真机三个会话一次都没认到（FOUND 零条），三档锚点全丢、胶囊被永久隐藏；飞行模式那条是它的下游 —— 会话开关只由那枚胶囊点亮，胶囊不出现就永远打不开本地缓存（日志里本地缓存模式零次）。②取证 —— code 1008 的 tag 普查把树上真实 tag 原样抄了回来，全是短横线命名（作品菜单键、主页标签、曲目行这一套），把其中静态的那些拿去宿主串表交叉验证，全部以短横线字面量存在；同一份日志里门控快照是「该出现、有缓存、总闸开」三项全过，而「CC 矩形、记忆位、收起键、按钮簇」四项全丢，正好把根因锁死在字符串比对这一层。③修法一 —— 比对前先把 tag 归一化（整体大写 + 短横线折下划线）再与常量对齐，宿主将来换回下划线形态也照样认；判定改用后缀匹配，顺手排除图标名同前缀一类干扰，门槛不放松。④修法二 —— 把「像顶栏」的 tag 纳入一条独立小预算无条件抄写，不吃普查名额：上一轮普查的样本在首页与作品页就用光了，进播放页时普查已停，最关键的一问落了空。⑤诊断保留 —— 门控快照、tag 普查、react_test_id 兜底通道一并留着，它们正是这一轮定位的功臣。⑥安全边界 —— 归一化与新增日志只影响这两个附加控件的识别，不改页面判定、不改落位口径；认不到时行为与上一版完全一致。版本号 2.3.1 不变、code 1008 升 1009。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1008 （【code 1008 —— 真机取证：字幕缓存胶囊不出现 + 飞行模式读不出本地字幕】①现象 —— Ari 真机：设置页里字幕缓存开关已开、占用读数正常（已缓存五轨），但播放页右上角那枚本地缓存字幕胶囊一直没出现，飞行模式下自然也点不开、读不出。②取证 —— 真机日志证明**数据层全对**：五条落盘、位置信息补盖全部成功、索引载入五条；而胶囊那套代码一行日志都没打 —— 说明要么门控没过（无缓存或配置关）、要么三档锚点全丢，而这两条在上一版里都是静默路径，分不出来。③改动一 —— 把门控拆成四个可直接回答的开关（是否该出现、本轨是否有缓存、总闸是否开、三档锚点各自在不在）并在快照变化时打一行，把为什么没出现从猜变成读数。④改动二 —— 给视图树上真实可读的 testID 做一次性普查（最多十行），把官方顶栏那两个控件的 testID 到底长什么样抄进日志 —— 判定机制成不成立只有真机能回答。⑤改动三 —— 取 testID 增加一条兜底通道：普通 tag 不是字符串时，按名字查到宿主 React Native 的 react_test_id 资源并读第二个槽（编译期拿不到对方的 R，因此只能按名字查）。⑥安全边界 —— 上述改动只加日志与兜底，不改任何既有判定；兜底读不到时行为与上一版完全一致。版本号 2.3.1 不变、code 1007 升 1008。）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1007 （【code 1007 —— 新功能：字幕离线缓存】①需求 —— 宿主 App 的字幕是**每次播放音轨时在线抓取**的，飞行模式或不挂代理时一律没有字幕（Ari 实测确认）。本轮把「已经在线抓到过的音轨字幕」缓存到本地，断网时照常显示。②数据层 —— 新增 SubtitleCache：落盘在宿主私有目录 subtitle_cache 下，一份索引文件加每条音轨一个 JSON 文件（保存的字幕原文与在线拿到的字节一致）；原子写（临时文件改名）避免半截文件；同一音轨重写只留最新一份；按最后一次使用时间做 LRU 淘汰，默认上限 256MB，超出后从最早缓存的那条开始删。③身份口径 —— 落盘标签用「曲目数 加 曲目序号」这个**早可读的选择键**（宿主切换音源的瞬间就有值），再叠「曲目数 加 时长毫秒 加 曲目序号」的完整指纹做二次校验；时间轴交叉校验要求字幕最大结束时间不超过时长加两秒；内容哈希去重；作品键新鲜期内做正向校验，防跨作品冒充。④设置页 —— 「其他」卡片新增「字幕缓存功能」开关（配置键 subtitle_cache_enabled，默认开）与「清除所有字幕缓存」按钮，并显示当前占用；缓存目录在宿主进程私有空间，设置页读不到，占用与清理都经显式广播交给宿主执行、结果再广播回来。⑤播放页 —— 右上角新增一枚胶囊，锚在**官方字幕开关（即 CC）按钮的左边**；官方那个按钮由宿主按「本轨有没有字幕数据」条件渲染，缺席时改用上一次扫到的位置占它的位，再不行由常驻的顶栏收起键推出右侧按钮簇的位置兜底；胶囊**会话级、默认关**，只在「本轨确实有本地缓存」且配置总闸开着时出现，点击才切到本地缓存，关着时照旧抓在线字幕。⑥版本号 2.3.1 不变、code 1006 升 1007）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1006 （【code 1006 —— 修：换作品时插件仍会短暂「无字幕」（上一轮的第三例）】①现象与取证 —— 上一轮（code 1005）为「换作品/换章节」补了判据之后，Ari 反馈同一形态又复现一次：这次连着跳转了几个作品，其中仍有一次插件取不到字幕、而宿主 App 右上角正常显示有字幕（截屏 2026-10-10-22-52-25 等三张与 LSPosed 日志 20261010_225318 按时间线对齐）。真机日志把机制钉死两处：其一，宿主在用户点下新作品的那一刻就把新作品的字幕取回来了 —— 22:51:02.563 加载 73 条（作品号 RJ01126292），而换轨通知拖到 22:51:09.847 才发出，距上次加载字幕已 7284 毫秒；其二，22:52:11.455 加载 343 条（作品号 RJ01536846，同一作品三条音轨各一个 JSON 文件），换轨通知 22:52:17.875 才到，距上次加载 4627 毫秒。两处空窗分别 17.9 秒与 29.7 秒，而宿主 App 全程用缓存正常显示。②根因 —— 先后两条判据各有命门。选择键那条需要列表还在且曲目数大于零，可宿主换作品时列表被整个重建，重建期的读数取不到有效选择键；而「列表重建窗口」那条的起点与终点都不对：宿主的旧列表并不会「归零一次」，它会同时轮询好几个已经结束的幽灵实例，这些实例永远报曲目数为零 —— 本次会话二十二分钟里「播放列表被销毁」这条日志打了 222 次，一秒一到三次，窗口被反复误开、永不闭合，等于没有窗口；而窗口的终点（出现非零曲目数）又关得太早：宿主换列表后的第一拍就报出非零曲目数、时长仍是零，而新作品的字幕 JSON 还在它之后 238 毫秒才到。③修法 —— 换一条正证据：字幕 JSON 的请求地址里带着作品路径（形如作品号的目录），同一部作品的每条音轨共用同一个路径、换作品必变，于是只做两步纯字符串处理（砍掉问号之后的查询串、砍掉最后一个斜杠之后的文件名）就能得到「作品键」；当这一次加载的作品键与上一次不同，就说明宿主的取字幕动作已经跨到了另一部作品，此刻的换轨通知直接认领这份字幕并恢复渲染，不再等宿主重发。同时把「列表重建窗口」的口径修正为：起点必须是同一个播放列表实例自己从非零掉到零的那一次（按状态里的实例编号记账），终点改由带时长的完整读数负责（宿主换列表后第一拍时长为零，不认），窗口才能真正盖住那段空档。④连带 —— 换轨通知的长静默例外同样扩展到这条认领路径。测试新增 11 条纯函数黄金向量断言，取值全部来自本轮真机日志实测数字。版本号 2.3.1 不变、code 1005 升 1006）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.1 / code 1005 （【code 1005 —— 修：换作品/换章节时同样会短暂「无字幕」】①现象与取证 —— 上一轮（code 1004）修好「同一列表内换音轨」之后，Ari 又抓到一个新形态：切到另一部作品/另一个章节时，宿主 App 正常显示字幕，插件却先把悬浮窗关掉、显示无字幕，约二十五秒后才自己恢复（截屏 2026-10-10-21-42-19 与 LSPosed 日志 20261010_214410 按时间线对齐）。真机日志把机制钉死：宿主换作品时会把整个播放列表销毁重建，重建期报出曲目数为零（21:41:53.139 曲目数 0、序号 0、空闲）；而新轨的字幕 JSON 恰恰在三百六十六毫秒后到达（21:41:53.505）；新列表要等到 21:41:58.241 才第一次可读（曲目数 8、序号 2），换轨通知则在 21:41:59.654 才发出，此时距上次加载字幕已 6135 毫秒，远超预载容差 3500 毫秒。②根因 —— 上一轮补的「选择键」由曲目数与序号构成，它需要曲目数大于零才能取值；列表正在重建时曲目数为零，这个键根本取不到值，等于上一轮那条路在这类场景里没有证据可用；而新旧列表的曲目数不同（6 变 8），上一轮为防「跨作品冒充」设的安全阀也必然不放行。于是这份新轨的字幕被判成上一轨的旧数据隔离，显示层清空、悬浮窗五秒后自动关闭。③修法 —— 新增「列表重建窗口」这一判据：从观察到曲目数归零起，到新的非零曲目数出现为止，这段时间里宿主的旧列表已经不存在了，此刻返回的字幕 JSON 只可能属于重建后的新列表，换轨通知到达时直接认领并恢复渲染、不再等宿主重发（它不会重发）。窗口只在「原本有曲目、之后变成零」的跳变上打开，冷启动的空列表不算，避免判据退化。另外两道保险：认领要求本次目标的曲目数与盖章时那份不同（相同就说明只是同一列表内换序号，那该走上一轮那条路），并要求从字幕到达到换轨通知不超过十五秒。④连带 —— 换轨通知的长静默例外同样扩展到这条认领路径。测试新增 11 条纯函数黄金向量断言，取值全部来自本轮真机日志实测数字。版本号 2.3.0→2.3.1、code 1004 升 1005）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.0 / code 1004 （【code 1004 —— 修：点击未缓存音频时 App 有字幕而插件显示无字幕】①现象与取证 —— 用户点选一条尚未在本次会话播放过的音轨后，宿主 App 正常显示字幕，插件却一直显示无字幕并自动关掉悬浮窗（录屏 Record_2026-10-10-18-40-26 与 LSPosed 日志 20261010_184115 按时间线对齐）。真机日志把机制钉死：宿主切换音轨时，播放列表状态里的曲目序号在那一瞬间就翻了，而带时长的身份读数要等新音源装载完才有值 —— 实测 18:40:58.391 序号已翻到 3 而时长仍是 0，直到 18:41:04.430 才拿到真实时长；新轨的字幕 JSON 恰恰落在这段空档里（18:40:58.556 到达 84 条），比换轨通知早约 5.9 秒。②根因 —— 换轨判据用的是曲目数与时长与序号的组合身份，时长没就绪前那一路读数被当作非活跃列表整条丢弃，于是这份新轨的字幕被盖上上一轨的印章；约 5.9 秒后换轨通知才到达，模块见距上次加载字幕已超过预载容差，便把它当成上一轨的旧数据隔离掉，显示层清空并按无字幕呈现，悬浮窗 5 秒后自动关闭。而宿主不会重发这份 JSON，状态于是永不撤销，插件永久停在无字幕。③修法 —— 新增一个只由曲目数与曲目序号构成的早可读选择键，在装载期的读数上照常推送，并在加载字幕的那一刻记下它、以及当时选择是否已跑到身份前面；换轨通知到达时若目标选择键正是盖章时那个，就直接认领这份字幕并恢复渲染，不再等宿主重发。该判定只在同一个列表内换序号时成立，跨作品同序号一律不认领，避免拿上一部作品的字幕冒充新作品；换轨判据本身一字未改，仍用组合身份。④连带 —— 把换轨通知的长静默例外扩展到这条认领路径，免得认领被二十秒静默挡住。测试新增 12 条纯函数黄金向量断言，取值全部来自本轮真机日志实测数字。版本号 2.3.0 不变、code 1003 升 1004）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.3.0 / code 1003 （【code 1003 —— 液态玻璃设置独立成卡 + 删除面板亮度自动取样 + 光圈固定冷白】①设置页新增「液态玻璃效果调整」独立卡片，摆在「其他」卡片之前，内含：总开关、环境背景亮度、通透度、明暗度、模糊强度、恢复默认（全部设置为 50%）；总开关关闭时下方五行全部隐藏。②四项滑条统一为 0–100、步长 5、默认 50（模糊强度原先被收窄到 50–100、默认 60，现放开回 0–100，于是「模糊强度 0% = 完全透明」这条语义在界面上重新可达）；明暗度的分段点随默认值由 40 移到 50，默认 50 仍严格等于历史标定值 0.42（零回归），两端仍是 0.20 与 0.60。③删除「面板亮度自动取样」开关与整套宿主窗口亮度采样功能（连带其过渡缓冲与落盘留底）—— 面板亮度改由「环境背景亮度」滑条**唯一**给出，不再读宿主画面，因此不再有页面切换抖动、拖动暂停、宿主切后台冻结这几类问题。④光圈固定为冷白色（略偏蓝的白），不再随背景上下缘颜色染色，随之删掉整条染色链路。版本号 2.3.0 不变、code 1002 升 1003）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.2.14 / code 992 （【992 第十四轮 —— 玻璃颜色返工：密度降回两成二、霜色回中性灰】①用户反馈玻璃的颜色反而变奇怪了，不如之前的版本。②根因：上一轮为了让**最亮的页面**也能被压到目标亮度，把霜面密度抬到了零点四五（依据是「一减密度」乘背景亮度不超过目标，本机最亮背景约零点七三反解出至少零点四三）。但**密度一大，霜面就只能用灰去补亮度** —— 面板变成一层四成五的灰或灰紫水洗色，把页面本身的颜色洗掉了（真机实测：亮页几乎发白灰、紫页发灰紫）。上一轮还顺手给霜色加了「取背景上下缘平均色」的做法，本意是让玻璃像这一页被压暗后的样子，但一个「被压暗的浅色」看起来就是发闷的灰（越暗越灰），等于在洗色之上再叠一层偏色。③修法两条：其一，密度由零点四五降到**零点二二** —— 背景的颜色以约**七成八**的比例透出来（之前的版本之所以颜色对，正是因为透出比例高），代价是很亮的页面压不到目标亮度、会停在「一减密度」乘背景亮度上（零点七三的亮封面页落在零点五七），这与更早那几版同一量级、也正是用户一直没抱怨过的那一档；其二，霜色**回到中性灰**，砍掉「取背景色相」那整套 —— 面板的颜色只由透出来的背景决定，霜只负责把亮度补到目标值。④保留不动：霜量固定（不再随背景摆动，切页不会一会儿发白一会儿发暗）、留底基线与落盘、以及噪声鲁棒的过渡缓冲。版本号 2.2.14 不变、code 991 升 992）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.2.14 / code 991 （【991 第十三轮 —— 切页亮度跳变的根因返工 + 留底基线落盘】①在宿主应用内来回切页时浮窗亮度仍在跳。上一轮把面板亮度钉住了，但为了钉住它，**霜面的糊度必须随背景大幅变化** —— 按真机页面实算：深色页要蒙两成四白霜、亮封面页要蒙四成五黑霜。面板亮度一样，观感却在「发白」与「发暗」之间来回跳，这正是用户看到的跳变，也是物理上的必然：**单层半透明面板不可能同时做到亮度恒定与糊度恒定**。上一轮选了「霜色写死、霜量随背景摆动」，本轮改选另一头：**霜量写死**（由模糊强度决定，取零点四五），改由**霜色的亮度**去把面板补到目标值；霜色本身取自背景上下缘的平均色，于是切页时亮度与糊度都不动，唯一随页面变的只剩**色相** —— 而色相正是玻璃该随页面变的东西（背景仍以四成五的比例透出）。零点四五这个数不是随手挑的：要让最亮的页面也压得到目标亮度，霜量必须满足「一减霜量」乘背景亮度不超过目标，按本机实测最高背景零点七三反解出至少零点四三。②**留底基线落盘**：新增一个专门的小工具，把内存里那份背景统计顺手写进被注入进程自己的私有偏好文件（节流：数值变化超过零点零二且距上次写盘超过十秒才写一次）。之所以需要它：采集源只能是宿主自己的窗口（这是零权限的前提），用户一在设置页保存、或保存完回到桌面，宿主窗口就不可见，采样**在物理上**拿不到东西 —— 这不是「采样停了」，而是没有可采的对象；把留底写盘后，即使进程被系统回收重启，冷启动第一次开启液态玻璃也有一份值可打底，不必再先黑一下。版本号 2.2.14 不变、code 990 升 991）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.2.14 / code 990 （【990 第十二轮 —— 较暗背景下液态玻璃浮窗整体发白】①用户在较暗背景上看到液态玻璃浮窗整体发白。②根因是上一轮选错了目标值：上一轮把面板目标亮度钉成零点五零，而零点五零其实是旧斜率曲线在**亮背景侧**的落点 —— 把它当成恒定目标，等于把所有背景（含暗背景）都硬拉到同一个亮度上。真机复测（录屏与日志都按时间线对齐）实测：宿主采样均值零点三九的紫色页上，旧版落点是零点四二一，上一轮落点是**零点五零八**，整整白了二十二级灰度，白字对比度也跟着掉 —— 这就是「整体发白」。③修法：目标改取「用户一直没抱怨过的那一档」，也就是旧斜率曲线在暗背景侧给出的**零点四二**。同一个页面上霜面由两成二的白降到**八成之一**的白、面板回到零点四二；亮背景侧（接近纯白的页面）则由旧版的零点五八收到零点四二，白字对比度**同时变好**，与更早那轮「空白页面几乎有点看不太清字幕」的诉求同向。④「反解霜量、把面板亮度钉在目标值」这条机制**一字未动**（切页依然不跳），只是整块的落点更暗、更接近最初那版「烟熏中性玻璃」的口径。版本号 2.2.14 不变、code 989 升 990）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.2.14 / code 989 （【989 第十一轮 —— 切页「亮度跳」根修 + 留底基线】①在宿主应用内来回切页时，液态玻璃浮窗的亮度还是会跳。真机日志把机制钉死：宿主两个页面的采样均值在零点四二五九与零点五三零零之间来回切（差零点一零四），而自适应霜面的旧写法是「霜量等于斜率乘以与目标亮度的差」—— 它只在霜不被任何东西缩放时才恰好把面板压到目标亮度；上一轮给霜面加了一层按模糊强度缩放的系数之后，默认五五成档只剩下约四成补偿，于是面板亮度跟着背景走：按代码实算，深色页落在零点四四、亮色页落在零点四九三，每次切页跳约零点零五三（约十三级灰度），这正是用户看到的跳。本轮把霜量改为**反解方程**：设薄黑底之后的亮度为 X、霜色亮度为 cv，由「X 乘（一减 α）加 cv 乘 α 等于目标亮度」解得 α 等于（X 减目标）除以（X 减 cv），α 与背景亮度一一对应，于是面板亮度在任何背景上都钉在目标值，切页时只有背景的**色相**透过玻璃变化、亮度不再跳。同时把「模糊强度零则全透明」这条既有语义用一条淡出曲线保住：材质量达到阈值就完整补偿，只有最靠近零的一小段才淡出。另外把「确认后每拍最多挪多少」由零点一六收到零点零六：亮度既然已经被钉住，剩下的就只是霜面密度，分两拍（约零点八秒）换过去，不再一步跳完。②采纳用户提议，新增**留底基线**：背景采样不再与液态玻璃开关绑定 —— 开启时按四百毫秒正常采，未开启时按**两千毫秒**低频采一点，都只在悬浮窗显示期间跑、关掉浮窗即刻停止；相对「液态玻璃开启时」多出的开销约为五分之一，换来的是「无论何时切到液态玻璃，第一帧就是自适应玻璃」，不再需要回到宿主、更不需要拖动浮窗。版本号 2.2.14 不变、code 988 升 989）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.2.14 / code 988 （【988 第十轮 —— 真机两条老问题：保存后先变黑、宿主内切页仍会闪】①普通悬浮窗切换为液态玻璃并保存后，面板背景会先变成黑色，要回到宿主应用、再拖一下浮窗才恢复正常。真机日志把时间线钉死：宿主在十分十四分零四秒收到配置广播、重建玻璃并下发模糊半径，可**直到十分十四分十七秒才有第一条背景统计** —— 中间十二点八秒面板一直走「没有统计就退回不透明深色底」那一档，这就是用户看到的黑。根因是两条独立原因叠在一起：其一，用户是在设置页里点的保存，宿主应用在后台，而背景统计的采集源就是宿主自己的窗口，窗口不可见时采样被软跳过，统计「迟迟不来」；其二，普通到液态玻璃这条路**没有可继承的运行时状态** —— 现有的继承逻辑只覆盖「旧底也是玻璃」这一种（玻璃重建玻璃），旧底是扁平色块时新玻璃的第一帧拿不到任何统计，于是必然退回深色底。修法：在浮窗视图里缓存**上一次有效的背景统计**（均值亮度加上下缘颜色），换绘制后端时把它原样打给新玻璃 —— 新玻璃第一帧就画成自适应玻璃，真实样本回来后由过渡缓冲正常接手修正，用户再也不会看到「先黑一下」。②在宿主应用内切换页面时，液态玻璃状态下的悬浮窗仍然会闪白或闪黑一点，模糊始终在。上一轮把候选锚点改成固定不漂移，方向是对的，但**没有堵住噪声**：真机日志实测宿主页面的背景亮度在零点三八五与零点四三二之间**长期来回抖**（相邻两拍的差约零点零四七，大于旧容差零点零四），每拍都被判成「换了新候选」，而上一轮在未确认期间仍允许每拍挪零点零二 —— 面板于是被这些来回抖推着一起抖，肉眼就是「闪一点」。本轮把「跟得动真变化」与「跟不动噪声」彻底分开，三条修正：其一，与当前值同档（相差不超过零点零五）时**不再直接采纳**那个样本（上一轮是直接赋值，等于把噪声一比一抄进面板），改为每拍最多挪零点零八；其二，越档后先进观察期，**观察期内一步不动**（上一轮在这段仍会每拍挪零点零二），于是一两拍的转场瞬态整段进不了面板；其三，出观察期只有两条路 —— 要么连续三拍命中同一个锚点（确实换了一整页，按每拍零点一六平滑走完），要么候选持续越档超过一点六秒仍不收敛（背景真的换了但样本本身很吵，按每拍零点零三很慢地跟过去），既不会把面板永久冻在旧值上，也绝不可能闪。版本号 2.2.14 不变、code 987 升 988）");
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.2.14 / code 987 （【987 第九轮 —— 真机三条反馈：玻璃外围那一圈、切页白闪、角标材质】①玻璃外围那一圈整体删除：真机上是「中心一块长方形比四周更透、缩放控件与关闭按钮也不贴边了、像在原来的悬浮窗外又裹了一层」。根因是上一轮为了让面板浮起来，把窗口做大一圈、玻璃内缩，多出来的一圈画接触阴影 —— 而这一圈不在背景模糊区域内：环里是没糊过的原始背景、玻璃里是糊过的背景，两者亮度与锐度不同，肉眼就是两层；同时两个角标那个十 dp 外边距是相对玻璃算的，离窗口边缘因此有两成二 dp，看起来不再贴边。本轮把环宽由十二 dp 归零（窗口即玻璃，回到更早版本的几何）：不画外阴影、根视图不再补内边距、关闭按钮与缩放手柄重新贴到距窗口边十 dp、背景模糊区域与统计采样矩形就是整个窗口、默认尺寸与最小尺寸与缩放热区全部回到未加环宽的旧算式。接触阴影的绘制实现原样保留（由环宽大于零守护），以后要重做悬浮感只需把该常量改回非零。②切页白闪第三次返工：上一轮的候选确认去抖方向是对的，但候选锚点是活的 —— 每命中一次就把锚点改写成最新样本，于是「连续三拍指向同一个新值」退化成「连续三拍每拍只挪一点点」：转场里背景亮度本来就是斜坡下滑（零点九、零点七六、零点六二、零点五），相邻两拍的差正好不超过旧容差零点一五，三拍接力命中就被采信，面板于是白闪。本轮三条修正：其一，锚点固定不漂移，样本只能与同一个锚点比（正负零点零四），斜坡永远攒不满；其二，未确认期间每拍最多挪零点零二，一条一两秒的转场瞬态最多让面板偏零点零四到零点零六，肉眼不可见；其三，确认之后也限速（每拍零点一五、约两秒平滑走完），不是硬跳，用户只看到玻璃自然换了材质。候选与确认两条日志另加两秒节流，避免转场来回抖时每拍起锚刷屏。③两个角标的材质跟着液态玻璃开关走：关闭按钮与缩放手柄的玻璃材质上一轮是无条件启用的，于是关掉开关后出现「面板是扁平色块、角标却是玻璃」的错配。本轮给这两个控件各加一个选档入口：开则走玻璃语言（渐变受光加一像素描边），关则回到扁平角标（灰或白四成平涂、无描边、叉号仍为镂空），由面板配色与材质的下发点统一驱动，保存后两者同时换材质。版本号 2.2.14 不变、code 986 升 987）==== BUILD 2.2.14 / code 986 （【986 第八轮 —— 真机五条反馈：滑条范围、玻璃四周一圈、外阴影、空白页可读、切页白闪】①模糊强度滑条改成范围五成到十成、步长五（旧键照常读入并被夹到下限，渲染层口径不变）。②玻璃四周那一道「比中心更暗的圈」根修：接触阴影原先用宽度约为圈距两倍的描边来铺，而描边是累乘叠加的，任何一点都被约两圈盖住，贴边那圈实际冲到四成以上黑、还有一条硬边，看起来就是一圈黑框而不是阴影；现在描边宽度收到约等于圈距、每点只被一圈覆盖，贴玻璃处一成六最实、向外十二dp 内平滑衰减到零，亮页面看得见阴影、暗页面几乎不可见，同时保住了「四周有一点阴影把整块托起来」的效果。③空白页面字幕看不清：亮背景侧的深色霜由旧曲线（背景纯白时只有五成三）改为按「纯白背景把面板压到约三成二」反解出的斜率一成四二，霜量上限由六成二提到八成五，暗背景侧一点未动；另按要求在玻璃底加了一层恒定薄黑（八成之一），给白字一个最低对比度地板，并同样随模糊强度缩放。④宿主内切页白闪第二次返工：上一版用的指数平滑加大跳变斜率限幅对「大台阶」天生无效 —— 亮页面上瞬态掉零点三就足以把面板洗白一半；本轮改成候选确认去抖，大跳先当候选、连续三拍（约一点二秒）都指向同一个新值才采信，转场瞬态整段丢弃，并给大跳与确认各留一条日志，下次若还有白闪可直接从日志回答是不是瞬态帧引起。版本号 2.2.13 升 2.2.14、code 985 升 986）==== BUILD 2.2.13 / code 985 （【985 第七轮 —— 真机七条反馈：暂停不隐藏状态栏字幕 + 液态玻璃六条观感】①暂停不隐藏：权威门把用户暂停误判成已停止列表 —— 真机日志实锤用户按下暂停后活跃列表回报的就是 playing=false 且 haltReason=user_request，旧判据凡 haltReason 有值一律当废列表丢弃，暂停信号根本进不了仓库；现在只有非用户请求的停止才算废，暂停即时驱动状态栏字幕隐藏并还原时钟与通知，恢复播放自动回来。②保存后变黑要拖一下：其一配置广播由隐式改为对宿主与系统界面各发一条显式广播（后台进程收不到隐式广播，真机日志里保存后只有系统界面收到）；其二重建玻璃时继承上一块玻璃的运行时状态（系统模糊生效位与背景统计），新玻璃第一帧就画对，不再等下一帧采样；其三样式自愈判据从液态玻璃开关扩到模糊强度与面板色。③模糊强度 0% 现在全透明：面内所有填充（自适应霜面、静态底色、均匀薄雾、霜化颗粒）按模糊强度幂次缩放，顶部受光与边光保留表达玻璃本体。④宿主内切页白闪：背景均值亮度进过渡缓冲（指数平滑加大跳变斜率限幅），转场瞬态帧不再把面板拉成白霜再弹回。⑤边光减紫：染色比例六成二降到两成二，边光以白为主、只留少量背景色相作呼应，与 ColorOS17 参考一致。⑥悬浮感：窗口比玻璃每边大出一圈十二dp，玻璃在这圈里自画由实到虚的接触阴影，根视图内边距让子视图留在玻璃面内，背景模糊区域与统计采样矩形同步内缩，缩放热区与尺寸下限同步补环宽。⑦关闭按钮与缩放手柄液态玻璃化：灰底平涂换成与面板同语言的受光渐变加一像素上亮下暗描边，彩色面板档照旧整体抬一档，三者成为同一套玻璃语言。版本号 2.2.12 升 2.2.13、code 985 维持）==== BUILD 2.2.12b / code 985 （【985 —— 真机四问题修复：四角直角、预览无反应、看不到光圈、保存后变黑】①四角直角：上一版把面板圆角塞进模糊区域定义的第 5 个元素，本机忽略它（日志显示圆角确实下发了 83px，四角照样是直角模糊）。本版改在图层上直接设圆角 —— 图层圆角会把该图层的一切合成结果（含它背后的模糊）一起裁成圆角，这才是正解；同时把系统里所有与模糊、圆角相关的隐藏方法名打进日志，以后不必再靠试错。②预览拖滑条没反应：根因是底图里没有可被糊掉的结构 —— 壁纸本身是平滑渐变，对渐变做模糊在数学上等于没做，上一版加的八团两成透明度淡斑太淡。现在换成高对比结构（十团实色圆斑加三条横向亮条，形似字幕行），越糊越化开一眼可见。③看不到边缘光圈：三处一起调 —— 上缘从四成六提到六成九、下缘从两成四提到四成二、描边从一像素提到一点四像素；染色比例零点五五提到零点六二，且色相提纯更狠（低饱和背景原本几乎染不出来）；并去掉只在系统模糊生效时才染色的限制，只要拿得到背景统计就染。④保存后浮窗变黑要拖动一下才恢复：真机日志实锤是配置被重置（rev19 的面板参数变成白色底加非玻璃档，而模糊强度等键都还在），随后出现样式说玻璃开着、模糊下发却按关掉处理的错位，于是模糊被撤、绘制退回不透明深色底，看起来就是变黑。本版双层兜底：一是把模糊的判据从样式里的开关改成当前背景绘制对象到底是不是玻璃 —— 已经画出来的事实不可能与画面对不上，两者从此不可能互相矛盾；二是新增样式自愈，在尺寸变化或重新挂载时对账视图样式与最新配置，不一致就重算。另外给这两把键加了变化即打印原始负载的诊断日志，便于下次定位写入方。版本号保持 2.2.12 不变，code 984 升 985）==== BUILD 2.2.12 / code 984 （【984 —— 液态玻璃定型：真·背后模糊落地 + 三个观感修复】①突破：真机确认「不碰窗口标志、直接把模糊设到我们自己图层上」这条路成立 —— 面板背后出现真实模糊、半径可随滑条实时变化、其他区域不受影响。前面一直走不通，根因是**发起者错了而不是区域错了**：带窗口标志时模糊由系统窗口管理器发起，在这台机上只有整屏效果，而且应用侧再怎么显式设置模糊区域都无效（已实测证伪）。②收益一次全拿到：天生全局（底下是桌面还是别的应用都糊得到）、零权限（不需录屏授权、没有常驻通知、不进别的进程）、零额外功耗（模糊由合成器直接做，没有回读也没有额外合成）、零延迟（不是每隔一段采一帧）。③重构：原「自己采背景再自己糊一遍」整段删除；那个采集服务收窄成**只采两个统计量** —— 均值亮度（用它选自适应霜面，保证白字在任何背景上都读得清）与上下缘颜色（给光圈染色），周期由二百五十毫秒放宽到四百毫秒，并且不再贴任何背景位图。④修复一（四个圆角处会看到模糊的直角）：把面板圆角一并下发给模糊区域 —— 区域定义里本来就带一个圆角半径，用上它之后模糊区域才与玻璃圆角对齐；尺寸或圆角变化后会自动重设。⑤修复二（预览拖动滑条闪跳而不连续）：三处一起改 —— 一是复用同一个绘制对象、不再每次重建（重建会让面板闪一帧「没有背景的玻璃」）；二是模糊量改为连续（半径取整后与取整加一各糊一遍、再按小数部分插值），取代上一版按整数档位缩放的跳变；三是预览底图加了低对比结构（壁纸本身是平滑渐变，糊它等于没糊，滑条会看起来没反应）。⑥新功能三（边缘光圈颜色随实时背景走）：取背景上下缘的平均色，**只取色相**（饱和度略提、亮度钉在高位，保证无论背景明暗光圈始终是「亮圈」），再与白色按比例混合；取不到背景时（浮窗移到桌面或别的应用上）自动退回纯白光圈，所以它只会更好看、不会让面板变得不可读。⑦清理：诊断件整类删除，正式路径由新的背景模糊工具类承接；可行性分析报告新增一节，把「哪些路已死、本机实际存在哪些模糊接口」全部落档，以后不用重复试错。版本号 2.2.11 升 2.2.12、code 983 升 984）==== BUILD 2.2.11 / code 983 （【983 第五轮（诊断第三轮，功能未变，版本号仍不变）—— 关掉窗口标志，直接把图层级模糊交给合成器】①上一轮结论（真机日志）：本机的视图类里**没有任何**与模糊相关的方法与字段（一千一百六十六个方法全数扫过、零命中），那套「模糊视图背后内容」的公开接口在这台机上是**被删掉的**；所以上一轮「面板全透明、滑条拖动无效」属于预期结果，不是新 bug（诊断期面板本就压到很淡、采集也暂停了）。②本轮换最后一条**没测过**的组合：**不开窗口标志**，直接把「这个图层背后的模糊半径」设到**我们自己的面板图层**上。上一轮的整屏糊来自系统窗口管理器那条路（它见到标志后自行设模糊、并交给厂商的模糊服务按整屏画面来处理）；本轮完全不经过它，而图层尺寸就是面板尺寸，模糊理应被裁在这一块里。③一次尝试三种变体（只设半径 / 半径加附加信息 / 再加把区域压成图层矩形这个从未测过的组合），每种成败都打日志，用反射调用以便把失败原因原样打出来。④诊断期仍把面板压得很淡、并继续暂停我们自己那套就地采集，否则采回来的背景图会把系统的效果整个盖住。⑤不改功能、不改版本号（仍是 2.2.11 / code 983），覆盖安装。）==== BUILD 2.2.11 / code 983 （【983 第四轮（诊断件，继续不升版本号）—— 换入口：验证系统公开的「视图背景模糊」】①第一轮取证结论（真机日志已拿到）：把窗口模糊打开后确实整屏糊；而「应用侧显式设置模糊区域」那个隐藏入口**存在、调用成功、也 apply 了，但对模糊范围毫无影响** —— 于是「区域没裁对」这个病根假设被**证伪**，那条路走到头。②同一批取证还捞出两条关键事实：其一，本机的窗口参数里**已经没有模糊区域列表**，取而代之的是视图根里的一个「模糊区域聚合器」——说明这台机用的是较新那套机制；其二，厂商自己那套模糊服务的五个类在宿主进程里**全部不可见**（不在框架里，只存在于特权应用的包内），所以要勾厂商那套也从应用侧够不着，一并判死。③本轮改押**系统公开接口**：直接把「模糊这个视图背后的内容」这件事交给系统，半径由视图自己决定、范围天生就是视图本身的范围。这条路若成立，等于一次拿到我们要的全部：真·背后模糊、**天生全局**（底下是桌面还是别的应用都糊得到）、无采集、无权限、无额外功耗。④诊断期把面板压到很淡，且**暂停我们自己那套就地采集**，否则采回来的背景图会把系统模糊的效果整个盖住、实验白做。⑤现象请以人眼与截图为准，日志只回答「接口在不在、调用成没成」。⑥不改功能、不改版本号（仍是 2.2.11 / code 983），覆盖安装。）==== BUILD 2.2.11 / code 983 （【983 第三轮（诊断件，功能未变，版本号仍不变）—— ColorOS 窗口模糊取证】①目的：把「ColorOS 上叠加窗口的模糊为什么是整屏」从猜测变成证据，并顺带验证「应用侧到底能不能自己把模糊区域裁到窗口内」（此前那份可行性分析写的是「不能」，本轮就是要验这半句）。②做法：临时打开窗口模糊（诊断期）；一次性列出本机框架上**所有与模糊有关的隐藏方法与字段**（合成控制类及其事务、窗口参数、视图根），并探测厂商那套模糊服务的类在宿主进程里能不能加载、读几条厂商模糊调参系统属性（只读、无副作用）。③关键一步：拿到本窗口的合成控制对象之后，尽最大努力把**模糊区域显式设为窗口矩形**（若该机型与版本提供相应入口；入口不存在本身就是结论）。如果这步生效、整屏糊收窄成只有面板那一块，那这条路当场就成立 —— 零权限、零采集、零额外功耗，而且**天生全局**。④便于观察：窗口模糊生效时把面板压到很淡（约四分之一不透明度），否则面板自己就把背景盖住，根本看不出背后糊没糊。⑤诊断期间**整个屏幕会变糊**（这是已知现象，不是新 bug），关掉悬浮窗即恢复；诊断件集中在一个独立类里，收工时整类删除、开关置假即可。⑥本轮不改功能、不改版本号（仍是 2.2.11 / code 983），覆盖安装。）==== BUILD 2.2.11 / code 983 （【983 第二轮（按用户指令：版本号不变）—— 修卡顿、加「模糊强度」、写清全局边界】①用户反馈三条：只在目标应用内能透出背景、其他页面上不生效；拖动相当卡顿且不跟手；希望更接近桌面文件夹与参考插件底栏那种液态质感。②卡顿的根因与修法：上一版把取像素与三遍模糊都放在主线程、且每约一百五十毫秒一次。本轮把取像回调与模糊**全部移到专用工作线程**（主线程只读一次几何、派发一个任务），周期放宽到二百五十毫秒，缩小倍率由六分之一收到八分之一；并新增**耗时自证**日志（拷贝与模糊各耗时多少毫秒、慢帧单独留痕），下一轮按数字调阈值而不是靠猜。③跟手：**手指按下即暂停背景采集**，抬手或手势被打断时恢复并立即补一帧 —— 拖动期间用户要的是跟手，而背后画面本来就在位移，采了也立刻过期。④新增「模糊强度」滑条（零到一百、步长一、默认六十，**只在液态玻璃开启时出现**）：能取到背后画面时它是对背景施加的模糊半径（零等于完全不糊、画面清晰透出；一百等于糊到只剩色块）；取不到背景时改为作用在玻璃自身（顶部受光与边光更柔、内圈细边光淡出）。设置页预览同步按强度软化它自己那层壁纸底，滑条在预览上看得见效果。⑤材质微调（往「像一块玻璃」的方向）：上缘折射边光加亮、顶部软受光略提，一眼看得出是一块有厚度的玻璃而不是一层灰膜；面内亮度按实测保持不变，白字对比度仍约为四比一。⑥**边界（必须写清楚，避免下一轮重复试错）**：背景采集的源是宿主应用自己的窗口，所以只在浮窗压在目标应用页面上时才有真实背景；移到桌面或其他应用上取不到画面，玻璃自动退回静态材质。要做到真正的「全局」必须由**有截屏权限的进程**提供画面（系统录屏授权需用户同意并有常驻通知；或系统界面侧捕获再跨进程传帧），那是另一件独立的事。另，拆包确认：那个参考插件的底栏只是勾住了微信自带的毛玻璃控件与小米的窗口模糊私有接口，并不是自己实现模糊，对我们不可移植。⑦按用户指令本轮**不升版本号**（仍是 2.2.11 / code 983），装机时以本行括号里的「第二轮」为准，覆盖安装的包名与上一版相同。）==== BUILD 2.2.11 / code 983 （【983 —— 液态玻璃第三步：面板背后换成真实画面】①动因：上一版被用户评价「更不好看了」，并给了 ColorOS17 音乐控件在四种不同背景下的截图。那三张系统面板最抓人的地方不是配色，而是**背后被模糊的画面透过玻璃看得见**：浅灰底上是一块发亮的玻璃，花底上透出模糊的红白斑，暗底上透出紫蓝光晕。也就是说，缺的是背景本身。②路线修正（本轮最重要的一点）：此前那份可行性分析把「自己采背景」判给了「系统界面侧截屏、再跨进程传帧」，因此列为高成本高风险。但悬浮窗其实就挂在目标应用自己的进程里，所以可以在**同一个进程内**直接把宿主窗口的画面取回来 —— 不需要任何权限（取自己的窗口）、不弹录屏授权、不进入别的进程、也不碰系统那个特权模糊服务。这条路比报告里设想的方案便宜得多。③做法：新增一个就地采集与模糊的小模块，每约一百五十毫秒把「面板当前所在的屏幕矩形」按六分之一缩小取一次宿主画面，再跑三遍可分离盒式模糊（等效高斯，放大回原尺寸约十一 dp），顺便算出该区域的均值亮度。④自适应霜面（有背景时不再用固定深色底）：按背景均值亮度把面板压到一个统一落点（目标亮度零点五），亮背景自动上深色霜（面板仍是中灰、白字可读），暗或彩色背景自动上白色霜（面板变亮、背景的模糊色透出来，正是系统那种观感）；霜量在背景亮度恰等于目标值时连续归零，所以不会跳变，此时面板就是画面本体，靠边光、顶部受光与霜化颗粒表达「这是玻璃」。⑤接管点：宿主页面钩子把当前的页面对象交给采集服务，窗口管理器提供面板当前的屏幕矩形，悬浮窗视图在挂载、摘除与开关变化三处对齐采集的启停 —— 关掉开关整条采集链不启动，零开销。⑥容错：系统版本过低、拿不到宿主页面、取像返回错误码等一律退化为「这一帧没有背景」；连续三次真失败即本次会话放弃并自动回到静态玻璃；但「宿主退到后台」这类正常时序只软跳过、不计失败，否则退一次后台就会被永久判死。⑦预览同源：设置页在本模块自己的进程里，采不到宿主，于是预览改用预览卡自己那层壁纸画成小位图当背景，走同一套自适应霜面，避免预览与真窗不是一回事。⑧诊断：新增一个采集标签，会打首次成功（含尺寸、均值亮度、区域）、软跳过、每次真失败的原因与放弃原因，便于真机核对，重点要确认面板里出现的确实是身后的画面、而不是把悬浮窗自己又拍了进去。版本号 2.2.10 升 2.2.11、code 982 升 983）==== BUILD 2.2.10 / code 982 （【982 —— 液态玻璃观感重构：按 ColorOS17 的 WLAN 设置弹窗实测口径重做绘制层】①动因：上一版能把开关打开，但用户反馈「效果欠佳」，并提供了 ColorOS17 那个 WLAN 设置弹窗的截图作参考。②做法：把两张截图逐像素量过 —— 参考弹窗与本插件浮窗的面板尺寸几乎一样，都是宽约一千零五十像素、高约一千一百七十像素，屏幕密度都是三倍。差别在别处：参考弹窗的面内亮度是零点五二到零点五七，只比它背后的模糊背景高约零点一五，而且面内是平的，边缘只有一条一个像素的亮线，没有任何泛光；而上一版把填充抬到了零点五八到零点六八，被整块的径向反光、斜向焦散条纹与顶部乳白薄雾一起从基色约一百一十四一路抬到约一百六十五，于是变成浅灰泥，白色字幕的对比度也跟着下降。③修法一（去泛光）：删掉整块的径向反光与斜向焦散条纹这两层 —— 它们正是泛光的来源。④修法二（面内改平）：底色由「上深下浅的大渐变」改成近乎平的中性烟熏灰（上下两档只差百分之三）。⑤修法三（加亮度地板）：新增一层均匀薄雾（约百分之五），让玻璃落在暗背景上也不会掉进纯黑，仍然像一块玻璃而不是黑影。⑥修法四（受光收窄）：顶部软受光保留但只覆盖上缘约百分之二十二的高度（上一版铺满整块是发灰的主因）；另外新增一层底部薄受光，方向与参考弹窗一致（它的下缘确实比中央更亮）。⑦修法五（加霜化颗粒）：新增一层平铺的白点噪点（一百二十八见方、固定随机种子、平均透明度约百分之五），还原磨砂玻璃的微颗粒感，专治「平面看起来像半透明色块」。⑧修法六（边光改向）：折射边光由「左上到右下」的对角渐变改为「上缘亮、下缘暗」的竖直渐变，与参考弹窗同向；并保留一条更淡的内圈细边光，用来表达玻璃边的厚度层次。⑨修法七（圆角）：面板圆角由二十 dp 放大到二十八 dp（参考弹窗实测约三十六 dp，按面板宽度比例折算约三十四 dp，取折中值）；设置页预览卡的圆角同步跟随，维持「预览与真窗同源」。该圆角**只在液态玻璃档生效**，关掉开关仍是原来的二十 dp，不动存量观感。⑩明确的取舍（写进源码类头）：参考弹窗是浅色霜面，那是因为它背后是系统给的已模糊暗背景；本插件的浮窗是叠加窗口，背后可能是纯白页面（实测二百五十三），同样的浅霜叠上去会落到零点八上下、白字幕直接不可读。所以本版坚持烟熏中性玻璃，靠「干净平面 + 一个像素边光 + 颗粒霜化」去贴近参考，而不是靠把填充调亮。版本号 2.2.9 升 2.2.10、code 981 升 982）==== BUILD 2.2.9 / code 981 （【981 —— 新增「液态玻璃」开关：悬浮窗面板与播放页字幕按钮玻璃化】①需求：做一个「液态玻璃」开关（设置页「其他」卡片，默认关），开启后播放页两个字幕开关按钮与悬浮窗背景以液态玻璃形式呈现；同时设置页里「悬浮窗颜色」不可调整。②可行性依据（工作区根目录那份分析报告的结论）：系统那套液态玻璃是系统应用内部的着色器效果，没有对第三方浮窗开放的接口；公开的跨窗模糊在目标机型上对悬浮窗会糊掉整屏、且应用侧无法限制模糊区域；唯一可控的路是「自己渲染」。本版走其中的**纯自绘制档**：不采集背景、不要任何权限、不进任何别的进程，只用画布与渐变把「圆角折射边光、顶部受光高光、内侧焦散光带、底部内阴影、左上镜面反光」五层叠出来，观感贴近系统那套，但不会被身后的画面扭曲。③落点三处、缺一不可：一是悬浮窗面板背景换成新的玻璃绘制后端；二是播放页两个胶囊按钮同样换该后端，开态与关态各用一套紫调玻璃配色，取代原来的纯色填充；三是设置页「悬浮窗颜色」整行置灰 —— 色点与自定义取色入口都点不动（只置灰、不写配置键，关掉开关后原色立刻恢复），预览卡同步换成同一个玻璃后端，保证「预览与真窗同源」。④口径：该开关开启期间面板颜色不参与渲染，但仍原样保存；关闭时行为与本版之前完全一致。⑤热重载：开关已纳入按钮重绘的签名与面板样式的判等，保存后广播一到就自动换底，无需重启宿主；旧配置没有这个键，读不到即回落为关，天然兼容。版本号 2.2.8 升 2.2.9、code 980 升 981）==== BUILD 2.2.8 / code 980 （【980 —— 反向切轨残留根修：「从无字幕轨切回有字幕轨，插件仍显示『无字幕』」】①用户 2026-10-07 晚反馈：正向（有字幕轨切到无字幕轨）已经能正确判定，但反向切回原先那条有字幕的音轨时，插件仍然显示「无字幕」。真机日志（二十二点二十三分那一份）把过程钉死：十八分十五秒加载了三十九条字幕行，所属播放列表身份为「七轨、二百七十八点六四秒、序号零」；三十八分四八一秒识别到换轨「七轨变一轨」，挂起并把三处界面按「无字幕」呈现（这一步**正确**）；五十三分四八三秒软裁决定案（数据保留但不参与渲染）；五十八分七四六秒又识别到换轨「一轨变回七轨」，**再次**走进同一条挂起路径 —— 而这条轨的字幕其实一直好好地在手上。②根因：字幕的恢复路径**只有一条**，即等宿主重发字幕 JSON（加载成功时清掉挂起与隔离）。可宿主对**同一条轨**的响应是有缓存的，切走再切回来它**不会重新发请求**，于是模块永远等不到新 JSON，就永久停在「无字幕」；数据其实一条都没丢。③修法一（数据层）：给手上的字幕行盖一枚「主人印章」—— 每次成功加载字幕 JSON 时，记下那一刻的活跃播放列表身份；此后换轨时若目标身份**正是这枚印章**，说明这条轨的字幕我们本来就有，于是直接恢复渲染：撤销挂起、撤销软裁决、撤销「上一轨字幕行禁止渲染」，按当前播放进度重新定位到正确的那一句，必要时把先前因无字幕而自动关掉的悬浮窗开回来。判据安全性：印章只在一次成功的字幕加载时盖上，所以「身份一致」等价于「这份字幕行就是这条轨的」，渲染它不可能画错内容。④修法二（换轨闸门）：去抖闸门里那条「同一对身份在二十秒内不再重复上报（含反向）」加一个例外 —— 当目标身份正是手上字幕行的主人时立即放行：这不是宿主在两个列表之间横跳，而是用户切回了他刚离开的那条轨，**没有裁决窗需要保护**，硬静默二十秒只会让「无字幕」白挂十几秒；放行后同时让静默窗失效，避免紧接着的真换轨被「反向同对」吞掉（真机时间线里这两次换轨只隔约七秒，不放行就会白白多显示十几秒「无字幕」）。⑤权威门、软挂起、软裁决、以及「上一轨字幕行禁止渲染」的语义**一行未动**，去抖闸门的两条阈值也一字未改。版本号 2.2.7 升 2.2.8、code 979 升 980）==== BUILD 2.2.7 / code 979 （【979 —— 新增「调试日志」开关，诊断日志默认不再刷屏】①动因：用户反馈日志里出现**大量**状态 Map 转储行（形如「statusMap via=… 实例标识 ihc=…」）。②那是前两版为定位「切到无字幕音轨仍残留」而加的**只读诊断转储**：把宿主整张播放器状态 Map 原样打出来，按「来源加上实例」各自节流二点五秒；它确实是那两轮排查的唯一证据来源、必须留着，但与每秒一次的兜底轮询以及宿主的多个播放器实例相乘，真机上约每分钟二十到七十条，长时间开着会把有用日志淹没。③本版在设置页「其他」卡片新增「调试日志」开关（状态栏字幕功能下方、备份恢复上方），**默认关闭**；关闭时诊断级日志一律不输出 —— 包括状态 Map 全量转储、轮询自证、换轨闸门的抑制与忽略行；只保留里程碑日志：钩子挂载、种基线、真正的换轨上报，以及全部告警。④本开关只改「打多少日志」，**不改任何功能行为** —— 换轨判定、权威门、去抖与静默闸门一行未动。⑤配置键 debug_log（默认关），与其它配置键走同一条链路（本地偏好、标准配置 JSON、跨进程广播），因此设置页一保存即刻在被注入进程生效。版本号 2.2.6 升 2.2.7、code 978 升 979）==== BUILD 2.2.6 / code 978 （【978 —— 换轨判据从「曲目序号」升级为「播放列表身份」】①真机录屏加日志（用户从作品甲切到作品乙）把根因钉死：宿主切「作品 / 音轨」时，播放列表回报的曲目序号**恒为零** —— 六轨列表是零、单轨列表也是零 —— 所以此前五版（九百七十三到九百七十七）所有以序号为核心的判据**一次都没成立过**，这才是连修五轮无效的真正原因。真正随切换变化的是「播放列表身份」：曲目总数与总时长，从「六轨、七百三十一秒」变成「一轨、二千四百三十一秒」。本版把判据升级为三者合一的三元组：曲目总数、总时长、当前序号 —— 跨作品换列表靠前两项触发，同一列表内换轨靠第三项触发，三者全同则不是换轨。去抖与长静默两道闸门一字未动，继续挡住宿主的多实例横跳。②同一份日志还暴露了状态污染：宿主同时持有多个播放列表实例（当前活跃的、已经停止的、以及闲置的单曲播放器），读数交替流进来，于是进度被已停止实例的零值反复拉回起点 —— 字幕因此按旧列表匹配出上一轨的句子；播放态每秒横跳二十几次；播放状态被覆盖，导致「播放结束确认」四十七次全被驳回、悬浮窗不关。本版新增一道权威门：只有「当前活跃的播放列表」（有曲目、有时长、未被停止）这一路读数才有权更新仓库状态，已停止实例与闲置单曲播放器只贡献诊断。宿主从未暴露列表时自动退回旧行为，老环境不受影响。③顺带澄清一条一直被误读的现象：记录里那个「静音、音量为零」并非故障，是宿主的扬声器静音保护（真机提示原文「因将透过设备扬声器输出，正在静音播放」），与有没有字幕无关。④诊断补强两处：状态 Map 转储不再把字符串值一律抹成占位符，而是直接打出实际值（超长截断）；并按实例身份分别节流，这样「同类的实例到底有几个、各自什么状态」一看便知。版本号 2.2.5 升 2.2.6、code 977 升 978）==== BUILD 2.2.5 / code 977 （【977 —— 换轨残留追到「采样层」根修 + 只读诊断】本轮把「换轨检测为什么一次都不触发」追到了采样层，没有再动上一版的去抖判据（上一版的判据本身是对的）。①真机日志铁证：宿主自己读播放器状态 Map 的相邻间隔高达四十到一百四十秒，而兜底轮询当时用的是「连续十五秒没有真实样本就永久停机」的写法，且唯一的重启入口只在进程加载时调一次，于是停机之后再无任何采样，恰好错过用户切轨的那一刻。本版把停机改为只降频 —— 空闲时从一秒一次降到三秒一次，只有「十分钟完全无样本」才真正停；并每十秒打一条轮询自证日志，便于确认真机上轮询还活着。②真机日志还显示：序号判据里有一条「距上次观测太久就重新种基线」的早退，在读数本来就四十到一百四十秒一次的现实下几乎每次都命中，于是相邻两次读数永远走不进「比较」那一步，换轨一次都报不出去。本版改为只在「本进程首次观测到序号」时种基线；进程重建本来就由首次分支独立覆盖，长时间后台若真换了轨也本来就该通知数据层。③只有播放列表对象的状态 Map 才带曲目序号，播放器对象的不带；旧写法在实例表满时无脑淘汰最旧的一个，宿主高频读播放器状态时会把播放列表对象挤出去，轮询就再也读不到序号。本版改为淘汰时优先「同类里最旧的」，并把上限由四提到六，保住跨类多样性。④新增一条按来源分档节流的「状态 Map 全量转储」诊断 —— 本轮根因判决卡在「从哪个通道、多久才读到一次序号」上，静态判据照不到，只能靠真机把 Map 原样打出来看；该诊断只读不改、不参与任何判定。版本号 2.2.4 升 2.2.5、code 976 升 977）==== BUILD 2.2.4 / code 976 （【976 —— 换轨修复返工 + 设置页四条观感调整 + 底部彩蛋】①用户 2026-10-07 晚第二轮真机复测：从有字幕的音轨切到没有字幕的音轨后，上一音轨的字幕依然保留、悬浮窗也不关。上一版的修法方向错了 —— 它要求新序号连续稳定一段时间才采信，而宿主在切轨期间会把曲目序号在两个值之间规律交替，每次交替回来都把那段计时清零，于是换轨通知一次都发不出去、数据层根本不知道换过轨（真机日志佐证：上一版时段里换轨事件一条都没有，再上一版是每秒一条）。本版改判据为「首报即报加长静默」：同一候选序号再次出现即认定换轨，中途回到原值不清零；一旦上报，二十秒内同一对序号（含反向）不再重复上报，好让数据层那一次裁决完整跑完到点（该静默窗必须大于裁决窗，这正是再上一版「每秒上报一次、裁决被反复作废」的根治点）；期间若出现第三个序号则立刻放行，说明用户又主动切了一次轨。②四张卡片最下方内容与卡片底边的距离，在上一版「与首行文字顶距对称」的口径上再翻一倍；同时把「其他」卡片末尾那排按钮也纳入同一套收敛逻辑（上一版只处理了以文字收尾的三张卡）。③预览区底边与下一张卡片主标题之间的距离，在上一版基础上再缩窄百分之三十。④状态卡上方间距翻倍、下方间距再加宽百分之五十。⑤新增页面底部彩蛋：滑到页面最底端后继续上拉，会淡入一行居中小字 SMILE! :D（用触摸位移判定，不拦截事件，故不影响滚动与吸顶）。版本号 2.2.3 升 2.2.4、code 975 升 976）==== BUILD 2.2.3 / code 975 （【975 —— 两条功能修复 + 设置页六条观感返工】①用户 2026-10-07 报：宿主一直开在后台，插件却经常判定它没在运行，状态卡持续停在未激活。根因是两条探测广播过去都是隐式广播，而目标系统在较新版本上禁止后台进程接收隐式广播，宿主退到后台后既收不到探测、也没有机会回话；同时探测窗只有一千二百毫秒，偏短。本版两头都改：探测广播改为显式指定接收方（不受后台广播限制、能直接投递给目标进程），探测窗放宽到二千八百毫秒并在窗口内每四百毫秒重发一轮（约七轮）；另加一层会话内记忆 —— 只要本页曾经确认过一次宿主授权，后续重绘就不再退回未激活。②用户报：从有字幕的音轨切到没有字幕的音轨后，上一音轨的字幕仍然保留、悬浮窗也不关。根因（日志铁证：换轨期间宿主回报的曲目序号在零与二之间每秒来回跳一次，而旧逻辑一读到变化就上报，于是每秒作废一次上一轮的换轨裁决，裁决任务永远等不到点、字幕就一直挂着）。本版两层收口：信号层加「待定 + 连续稳定一点二秒」才采信，并抑制两秒内的同向重复；数据层在换轨瞬间就把显示按无字幕呈现，同时软挂起也排一次提前收窗 —— 五秒内等不到新字幕就关窗。③状态栏字幕允许的末字裁切上限由六像素收紧到五像素（用户复测六像素仍会吃掉一点点笔画）。④整卡最下方那行文字与卡片底边的距离，改成与「卡片顶端到首行文字」的距离一致 —— 做法是用首行的墨迹顶距作目标值，反推末行应补的底边距。⑤恢复默认改为小号按钮，高度与页头的语言胶囊完全一致（原来偏大、占位太多）。⑥页面内其余可改的控件一并收进同一套材质设计最新表达式的度量：底栏两枚按钮统一内缩归零、水平内边距加大、字号升到十四、全圆角；行末辅助按钮统一为小号档。⑦预览区底边与下一张卡片主标题之间的距离缩窄百分之二十（三十 dp 改二十四 dp）。⑧页头行、状态卡、预览窗标题三者过近，状态卡上距与下方标题上距各放宽百分之二十（六 dp 改七点二 dp、十二 dp 改十四点四 dp）。版本号 2.2.2 升 2.2.3、code 974 升 975）==== BUILD 2.2.2 / code 974 （【974 —— 设置页界面五条返工 + 换轨修复首次打包】①用户 2026-10-07 指令：滑块改成材质设计最新表达式的形态 —— 轨道加粗到十六 dp，手柄改成长四十四 dp、宽四 dp 的竖长圆角条，手柄左侧走主色、右侧走次色容器色，拖动改值的交互与刻度维持原样。②卡片内不再用一 dp 细线分隔功能选项，改为等量纯留白（参考稿是每行一块、行与行靠留白分开的列表形态），四个节标题的上边距拉齐，使卡与卡之间的总间距等于参考稿实测的一百八十像素。③对齐分段按钮：已选项铺深重点色、未选项铺浅重点色，并去掉轨道那圈描边。④每张卡片最下方那行文字的字形底端统一压到距卡片底边六 dp —— 做法是布局完成后量出末行的墨迹底与盒子底还差多少，再用等量负底边距抵消，因为行距倍数与字体包围盒都会把这截空档加在末行下方。⑤状态栏字幕允许的末字裁切上限由四像素放宽到六像素，用略多一点的裁切换更短的句尾留白。本轮同时把上一版只改源码、未打包的换轨修复一并出包。版本号 2.2.1 升 2.2.2、code 973 升 974）==== BUILD 2.2.1 / code 973 （【973 —— 切到无字幕音轨不再残留上一音轨字幕】①用户 2026-10-07 报：切到没有字幕的音轨后，插件仍显示上一音轨的字幕（真机截图：新音轨播到四秒，状态栏与悬浮窗却是上一音轨的第二句）。②根因一（权威序号门漏判）：旧版把「曲目序号归零、且旧序号大于一」一律当作播放列表被重置而静默忽略；但零号轨是真实音轨（截图里就是本编），当天五点五小时日志里这类归零事件共十一次，全部伴随真实的切作品或切轨。被吞掉后数据层收不到换轨通知，旧的字幕行列表继续参与渲染，新音轨从零秒起播、走到几秒时按旧列表匹配出上一轨的句子。本版取消该吞并分支：序号一变就上报；进程重建与长时间后台仍由基线过期保护拦住（只重种基线、不发通知）。③根因二（裁决窗到点后旧字幕复活）：换轨瞬间虽已清空显示内容，但裁决窗到点仍没等到新字幕时旧版会放开限制，于是旧列表又能渲染，上一轨字幕十几秒后重新出现。本版把「数据保留」与「可否渲染」彻底分开：旧的字幕行数据一个都不删（新字幕晚到时仍能立刻恢复），但在新字幕到达之前一律不参与渲染。④权威序号门与老信号路径分开：序号门上报的真实换轨不再走「疑似假换轨」的旧兜底（真机两份日志里该兜底从未触发）。⑤新增两条自证日志：换轨上报行会带权威序号门标记；挂起时打一条上一轨字幕行已隔离。版本号 2.2.0 升 2.2.1、code 972 升 973））==== BUILD 2.2.0 / code 972 （【2.2.0 第六版 —— 句尾空白与末字裁切的阈值再收口】"
                + "①上一版（code 971）把吸附改成「就近」，但允许末字被裁的上限设成 8px，Ari 真机反馈仍觉末字偏裁。"
                + "②本轮把该上限从 8px 收紧到 4px（约 1/10 字宽），末字裁切更轻、几乎不可见；"
                + "代价是句尾空白略回升（就近吸附能向下取的空间变小），属于「留白 ↔ 裁切」的正常此消彼长。"
                + "版本号 2.2.0 不变、code 971→972）");
        // 【2.2.13】横幅整链折叠成一个字符串常量后顶到了 class 文件 64KB 上限
        //   （javac: UTF8 representation for string ... is too long for the constant pool）。
        //   版本履历从这里拆成第二条日志调用 —— 全部文字一字未动，只是分两行打。
        LogGate.debug("[DLsiteSoundFloat] ==== BUILD 2.2.0 / code 971 （【2.2.0 第五版 —— 缩短「句尾多余空白」】"
                + "①上一版（code 970）真机结果：最后一个字完整了、也不再飞走，但**每句后面多了一块空白**，观感太大。"
                + "②根因（日志铁证）：滚动终点「吸附到字符边界」时，旧写法只往右取「不小于终点的那个字起点」，"
                + "于是终点被向右多推了平均约 26px、最多 40px（接近一个字宽）—— 这块就是句尾空白。"
                + "③修法：吸附改成「就近」—— 终点取离目标最近的字边界，向右过冲最多半个字、空白砍半；"
                + "但「向左取」必须以「末字仍完整」为前提（向下取会裁掉末尾时自动退回右边界）。"
                + "④新增诊断日志：打印左右两个候选边界与最终选择，便于下一轮取证。"
                + "版本号 2.2.0 不变、code 970→971）"
                + "==== BUILD 2.2.0 / code 970 （【2.2.0 第四版 —— 修上一版引入的「字幕飞走」】"
                + "①上一版（code 969）真机结果：状态栏字幕**被滚出屏幕外**（用户描述「直接飞走」）。"
                + "②根因（新版诊断日志一眼可见）：算「必须完整露出的宽度」时把**排版宽度**也纳入了取最大，"
                + "而真机实测该值在「视图尚未完成一次真实排版」时会返回一个**超大占位值 1048576**（即 1024×1024）——"
                + "于是滚动目标被算到一百多万像素，字幕按最大速度一路滑出屏幕，动画时长也因此被拉到几十分钟。"
                + "③关键教训：**「取最大」只有在「输入可信」的前提下才成立** —— 上一版正是把旧代码里"
                + "一个歪打正着挡住了该脏值的写法改掉，才把它放了进来。"
                + "④修法：三个宽度口径**先过合理性闸门再取最大** —— 任一口径只要比文本步进宽度"
                + "大出一个字宽以上，就判定为脏值、直接忽略并打印一次告警；随后再加一道总闸门与一道"
                + "出口保底（滚动量绝不超过文本总宽）。⑤诊断日志会标出被拒绝的异常值，便于后续取证。"
                + "版本号 2.2.0 不变、code 969→970）"
                + "==== BUILD 2.2.0 / code 969 （【2.2.0 第三版 —— 「半个字」再收口】"
                + "①上一版（code 968）真机结果：左边缘那半个字没有了（终点吸附到字边界有效），"
                + "但用户仍报「最后一个字还是会有一点没显示完全」。"
                + "②把真机截图逐像素量过之后确认：末字右端确实被**垂直硬切**掉约五个像素 —— "
                + "判据是同一行里，普通字的最右墨迹列分散在六列上（笔画自然收尾），"
                + "而末字有七成以上的行都堆积在同一列（硬切边的特征）。"
                + "③根因：算「必须完整露出的宽度」时只用了**字符步进宽度**（advance 总和），"
                + "而字形轮廓、抗锯齿、亚像素定位都可能再往外溢一点点；"
                + "更糟的是旧代码随后还拿「排版宽度」做**向下取最小值**，"
                + "而排版宽度只会小于等于真实需要 —— 两个方向叠加，滚动距离就偏小了几个像素。"
                + "④修法：宽度改成三个口径**取最大**（字符步进 / 字形轮廓 / 排版宽度），"
                + "再补一点末端安全余量；余量只在「确实超出可视宽」时才加，"
                + "免得把「刚好放得下」的短行硬逼成滚动。吸附的上界也加了保护，"
                + "绝不会把可视窗口整段滑到文字之外。⑤起滚日志新增三个宽度口径的数值，"
                + "下一轮核对时可直接看出是哪一项偏小。"
                + "版本号 2.2.0 不变、code 968→969）"
                + "==== BUILD 2.2.0 / code 968 （【2.2.0 第二版 —— 「半个字」根修】"
                + "①上一版（code 967）真机结果：滚动终点已经**算对了**（离线把 9 条实测逐条核对，"
                + "终点全部等于「文字总宽 − 已落地宽度」，0 条不符），但用户仍报「最后一个字只出现一半」。"
                + "②把真机截图放大逐像素量过之后找到真凶：文字本身两端都没被裁，"
                + "**挂掉的是停住那一刻的可视窗口边缘卡在某个字的中间** —— "
                + "终点是个像素值，几乎必然落在字中间，于是屏幕最左边永久残留「半个字」。"
                + "③修法：终点**吸附到字符边界**（取「不小于终点的最小字起点」）。"
                + "副作用是正向的 —— 向右多走最多一个字，文本末尾提前露出，"
                + "**最后一个字反而更完整**（还多留一点空白）。该吸附值必然小于「最后一个字的起点」，"
                + "数学上不可能把末尾推出屏幕。④拿不到字体度量时不吸附，保守维持原行为。"
                + "版本号 2.2.0 不变、code 967→968）"
                + "==== BUILD 2.2.0 / code 967 （【2.2.0 —— 状态栏字幕「最后一个字只出现一半」】"
                + "①症状：状态栏字幕横向滚动时，末尾总差那么一点，最后一个字被裁掉半截；"
                + "短到本该放得下的行也会被裁。②根因：本模块滚动前要先按「可用宽度」算出"
                + "「文字总宽 − 可用宽」当终点，而窗口宽度是**动态**的（右上角那个胶囊会伸缩），"
                + "每次改宽度都只是把新值写进布局参数、真正的排版要等下一帧；"
                + "偏偏算终点时读的是控件的**当前宽度**，它这时还是**上一帧的旧值** —— "
                + "误差恰好等于本次宽度变化量，缩窄时正好是半个到一个汉字，于是末尾被裁。"
                + "③修法：算终点一律改用「刚写进布局参数、下一帧必然生效」的那个宽度，"
                + "而不是去读控件的当前宽度；宽度变化被抖动阈值挡下（实际没改）时，"
                + "重算终点也必须用**真正生效**的宽度，不能用那个被丢弃的值。"
                + "④另加两道兜底：判「放得下、不用滚」之后，下一帧用真实宽度复核一次，"
                + "真放不下就补上滚动；滚动动画自然跑完时再用真实宽度复核一次终点，"
                + "若发现当初算小了就按原速度补完剩余距离 —— 保证末尾一定完整露出来。"
                + "⑤同时把起滚日志补上「已落地宽度」，以后这类问题一眼可辨。"
                + "版本号 2.1.4→2.2.0、code 966→967）"
                + "==== BUILD 2.1.4 / code 966 （【2.1.4 第三版 —— 第二版真机返工】"
                + "①第二版（code 965）真机结果：网络钩子仍然**挂上了但零命中**。两次失败的共性，"
                + "是都在猜「宿主用哪个方法读正文」—— 而同一个 App 里可能同时装了好几套网络栈，"
                + "「类名存活、能挂上」只说明能挂，**不说明那条路会被走**。"
                + "②这一版换思路：不再猜读取方法，改挂在**所有路径都必须经过**的那一步上 —— "
                + "响应对象被构建出来的那一刻。离线实测该步在宿主全包被调用二十处，"
                + "且一旦构建完成，正文对象就挂在响应对象的字段上（方法会被改名内联，**字段不会**）。"
                + "③读正文改成「复刻官方自己的非消费读取」：先把字节拉进响应体**自带的缓冲区**，"
                + "再对缓冲区做一次**写时复制快照**，只消费快照 —— 宿主读到的内容分毫不变。"
                + "（官方原本有一模一样的读取方法，但它被压缩工具当成没人用而删掉了，只能自己复刻。）"
                + "④定位方式全面升级：从「按签名形状」细化到**按字段类型形状 + 方法签名形状**联合判定，"
                + "不写任何被改名的短名；并给「像不像正文对象」加了五中其四的标记阈值，"
                + "实测真正的正文对象命中五个、响应对象自己只有两个 ⇒ 不会误中。"
                + "⑤补了强诊断：这版会记录**每一条经过的响应**（网址、类型、体积），"
                + "所以哪怕还没修好，日志也能直接看出「到底有没有发请求」以及「请求长什么样」。"
                + "版本号保持 2.1.4、code 965→966）"
                + "==== BUILD 2.1.4 / code 965 （【2.1.4 第二版 —— 首版真机返工】"
                + "①首版（code 964）真机结果：网络钩子**挂上了但一次都没触发** —— 日志里既没有「命中字幕数据」"
                + "也没有「非字幕正文」，说明那处方法根本没被宿主调用。根因是宿主实际走的是另一个网络模块"
                + "（expo 那套 fetch 实现），它不读文本，而是把正文按块读进一个累加器对象再取字节。"
                + "现改为挂钩那个累加器的取字节方法，并补一条「按字节读」的兄弟路径；"
                + "读取时只拷贝不动原对象，宿主后续读取完全不受影响。"
                + "②设置页「拉不到底」根修：底栏原先浮在内容之上、靠代码量高让位，"
                + "这条链路依赖两个不肯定的前提，任一不成立最后一行就被压在栏下且滚不出来；"
                + "现改为底栏**真实占位**的兄弟节点，滚动区自动在它上方收口，不再依赖任何时序或高度测量。"
                + "③判据同步升级：网络通道的自证串改盯「累加器锚点就绪」与「首次命中字幕数据」。"
                + "版本号保持 2.1.4、code 964→965）"
                + "==== BUILD 2.1.4 / code 964 （【2.1.4 —— 宿主 2.20.2 适配：R8 混淆后字幕全断】"
                + "①症状：宿主升到 2.20.2 后，插件在播放页一直显示「无字幕」，而画面上明明有字幕。"
                + "真机日志证实是**数据源整体消失**，不是判定逻辑出错 —— 全程没有一条字幕载入记录，"
                + "字幕列表恒为空，于是按钮、悬浮窗、状态栏三处一起显示「无字幕」。"
                + "②根因：宿主改用 R8 混淆，网络库与媒体库、音频模块的类名方法名被整体改名，"
                + "本模块原先「按名字去找宿主对象」的三个采集点同时失效。"
                + "③修法一（字幕）：改从宿主网络模块取响应体。该模块因为被框架按名引用，"
                + "类名与方法名在混淆后仍然存活，而它的某个内部方法的**参数类型**就是响应体类 —— "
                + "于是从签名里直接取出该类，完全不需要知道它叫什么。"
                + "读正文的方式也改了：不再自己截取字节流，而是在宿主自己读完文本之后读同一个返回值，"
                + "零额外开销、零副作用。"
                + "④修法二（进度与播放态）：宿主播放器实现类已不存在，改为读取音频模块暴露的"
                + "**状态字典**（无参、返回值是字典的那个方法）。该字典里同时含播放位置、时长、"
                + "是否在播、播放状态、曲目序号，**一个方法顶替原来的三个采集点**。"
                + "字典的键是字符串常量，混淆不会改字符串池，所以这些键跨版本稳定。"
                + "⑤修法三（换轨）：换轨判据的实质是「曲目序号变没变」，而序号就在上述字典里，"
                + "已并入同一条消费路径；「序号归零视为列表重置」「进程重建后首次读数只种基线」"
                + "这两条历史教训的判据原样保留。"
                + "⑥补一处调用频率的坑：状态字典只在脚本侧主动索取时才构造，不是高频回调，"
                + "只靠挂钩会导致字幕长时间不换行 ⇒ 加了一路每秒一次、连续 15 秒无样本即自动停的兜底轮询。"
                + "⑦防回归的关键设计：**按签名形状定位，不写死混淆名** —— R8 每次宿主发版都会"
                + "重新生成映射表，写死短名下一版就又失效；同时保留旧名字通道，"
                + "所以同一个包在未混淆的老宿主上照样能用。"
                + "⑧真机自证口径：日志里出现「已从网络模块挂上响应体读取」与「首次命中字幕数据」，"
                + "即证明通道已通；出现「已挂上音频模块状态字典」即证明进度通道已通。"
                + "版本号 2.3.3→2.1.4、code 963→964）"
                + "==== BUILD 2.3.3 / code 963 （【2.3.3 —— 设置页闪退热修】"
                + "①设置页「一点就闪退、Activity 起不来」的根因修复 —— 上一版给「导出」按钮新加的那个"
                + "矢量图标，其路径数据里有一段**坐标个数不合法**（一段折线只写了半组坐标，"
                + "而折线命令必须给齐成组的坐标），这一拼写错误编译期检查不出来 —— 打包工具不校验"
                + "路径语法，它在资源表里就是一段普通字符串，只有真机在解析这个矢量图时才会报错，"
                + "于是崩在设置页「创建 → 建行 → 建备份区 → 造按钮 → 载图标」这条链上，"
                + "整页还没来得及显示就结束了；且同一段路径里另有一处「语法合法但画出来是斜线」的写法，"
                + "会把托盘右下角画歪。现改用官方原始路径数据（不再做「把横竖线段改写成斜线命令」这种"
                + "等价改写 —— 那正是漏参数的高发动作），两个图标一并统一。"
                + "②新增一层离线校验补齐盲区 —— 此前只有「字节码层」与「资源表层」两层验证，"
                + "两层都覆盖不到矢量路径的坐标合法性；现增加「路径命令元数自洽 + 子路径包围盒不越界」"
                + "两层离线校验，扫描资源目录下全部矢量图，并配自测样例确认它有区分力、不是永远绿灯。"
                + "本版**代码逻辑零改动**，只修资源层语法错 + 加校验，功能表现与上一版完全一致。"
                + "版本号 2.3.2→2.3.3、code 962→963）"
                + "==== BUILD 2.3.2 / code 962 （【2.3.2 —— code 961 测试结果返工】"
                + "①设置页四组小按钮的真根因修复 —— 此前把一套**样式资源**当成了「样式属性」传给按钮，"
                + "解析不到 ⇒ 浅色容器底与配套的深色文字都没落地，真机上表现为「深底压黑字」读不清、"
                + "分段按钮三段同色看不出选中（被当成「点选不可用」）；现改为显式写入底/字/图标三种色调，"
                + "并补上「禁用态半透明」档 —— 整页禁用时按钮整块消失即由此而来。"
                + "②语言胶囊改为自绘 —— 图标与语言短名是两个并列子视图，不再互相挤掉（此前只画出图标）。"
                + "③状态卡补左右外边距，不再贴屏幕两侧。"
                + "④卡片内选项之间加回细分隔线（一张卡内部按行分隔，与参考稿一致，此前只剩留白、看不出边界）。"
                + "⑤删掉备份区按钮下方那个没有任何文字的空占位，两处底距统一收到 6dp。"
                + "⑥所有选项行统一最小高度并垂直居中 ⇒ 卡片首行的**文字**顶边逐卡一致"
                + "（此前开关行被开关撑高、文字被推低，四张卡首行对不齐）。"
                + "⑦预览卡重做 —— 预览容器原先会顶掉自定义背景，那层「半透明面板」其实从未画出来过；"
                + "现改为三层叠加（不透明壁纸底 → 半透明面板 → 逐行字幕），"
                + "吸顶时下方不再透出滚动内容、左右边缘也不再显出另一种底色，并恒定留 5dp 间距。"
                + "⑧夜间配色上抬一档 —— 页面大底与卡片底色同时提亮，状态栏与导航栏跟着大底走。"
                + "⑨页头行与状态卡改为「只在滚回页面最顶部时出现」，不再随吸顶的预览窗一起回来，"
                + "同时消除与滚动容器争抢滚动量造成的顿挫。"
                + "⑩悬浮窗面板为彩色时，关闭按钮与缩放手柄转白 —— 真根因是配色补写在控件创建之前，"
                + "而运行期那条补色分支在视图重建时走不到，故一直是灰的。"
                + "版本号 2.3.1→2.3.2、code 961→962）"
                + "==== BUILD 2.3.1 / code 961 （【2.3.1 —— code 960 测试结果返工】"
                + "①状态卡判定根修（用例 2.1.1 / 2.6 / 2.8 同一根因）—— 此前 SystemUI 进程也挂了 Application 钩子、"
                + "并以宿主的身份标签抢答作用域探测，于是「只勾 SystemUI、没勾 DLsiteSound」被判成「宿主未运行」；"
                + "现改为只对目标包挂钩子，并在应答侧加「当前进程是不是宿主」的硬闸；"
                + "宿主存活判定改为读进程调度优先级，不再依赖「播放页可见 / 正在播放」这类会随暂停抖动的信号。"
                + "②去掉对远端配置的写入尝试（只读实现下每次都会抛异常刷日志）。"
                + "③关闭「状态栏字幕功能」不再弹提示（常驻小字已足够，用例 7.8）。"
                + "④文案「高亮」→「不透明度」（三语同步，用例 4.10）。"
                + "⑤设置页按钮全面 MD3 化（用例 1.1.1）—— 重置 / 对齐 / 导出 / 导入由描边改为浅色填充（tonal），"
                + "不再是一圈细线加文字；分段按钮同套语言。"
                + "⑥间距统一（用例 1.14 / 7.1.1）—— 卡片间距加大、卡片内上下留白以「字幕排版」卡为准。"
                + "⑦深色模式卡片底色（用例 1.17）—— 补齐容器层级兜底色，卡片比页面底亮一档。"
                + "⑧系统显示大小不再影响本页排版（用例 1.18~1.20）—— 配置覆盖改为在 Activity 自身资源上生效，"
                + "语言胶囊加最大宽度上限防溢出。"
                + "⑨预览区重做（用例 3.2 / 3.4 / 3.5）—— 逐行独立视图与真悬浮窗同构（字号/行距/阴影/模糊逐参数同源）。"
                + "⑩色板行重做（用例 4.1.1 / 4.3 / 6.8）—— 自定义入口改为与色点等大的彩虹色环，"
                + "半透明棋盘格只出现在色点圆内。"
                + "⑪悬浮窗面板为彩色时，关闭按钮与缩放手柄转白（用例 6.1.1，不透明度不变）。"
                + "⑫底栏（用例 8.1 / 8.2）—— 左侧按钮改浅重点色填充；删掉底栏上沿那条分隔线。"
                + "版本号 2.3.0→2.3.1、code 960→961）"
                + "==== BUILD 2.3.0 / code 960 （【2.3.0 —— 核心链路修复】依据真机日志返工：①配置跨进程持久化根修 —— LSPosed 2.2.0 里被注入进程对 getRemotePreferences 是只读实现（日志铁证 Read only implementation 与 remote prefs EMPTY），现改为广播生效后额外写一份本进程本地的 dlsitefloat_hook prefs，读取链新增 hook-local-prefs 一档，重启不再丢配置；②作用域探测 PONG 误判根修 —— 应答端只对宿主 tag 应答并带上「是否真的在用」标志，探测端校验 tag 后才认定宿主已授权，宿主没勾或已划掉时不再谎报已激活；③移除两项实测无效的选项（键名保留解析兼容）；④新增悬浮窗底色配置，面板渐变两档颜色改由配置换算（默认值与旧观感等价）；⑤换轨瞬间显示层清空但数据保留，切到真正无字幕的轨不再残留上一轨字幕；手上没缓存时仍 5 秒提前收窗，手上有缓存则等满裁决窗、字幕晚到照旧自动开回（不闪窗）；⑥保存后即时生效 —— 悬浮窗整屏重画、状态栏当前行立即按新样式重绘；⑦设置页 UI 全面 MD3 化（页头语言胶囊、预览卡真吸顶、悬浮窗底色配置项、状态栏字幕功能开关语义重做等，与本次并行）；版本号 2.2.0→2.3.0、code 959→960）==== BUILD 2.1.2 / code 954 （work_diag_82 第五件事【同版本号第三次打包】⑤【code 955】锁死胶囊大小与文字大小：Ari 2026-09-26 报「按钮大小随显示大小变化」。真机日志 15:34~15:36 铁证：宿主 App 的 density 读数在 OPPO 屏幕缩放档位间长期来回跳（2.9750001 -> 3.875 -> 2.9750001 -> 3.5 -> 2.9750001），而 code 939 的「持续 20s 不一致就重锁」会把每个档位都当新常态锁一遍，于是 `[几何4] capsuleH` 在 95/112/124px 之间反复变（宽、圆角、文字、距滑条偏移同吃一套 dip2px）。本版新增「胶囊度量锁定密度」：首次用到时取宿主稳定密度锁死一次（日志记 appStable 与 system 两个读数），此后 dip2px 一律走它 —— 无论 stableDensity 怎么重锁都不再跟随；胶囊文字同时改为**固定 px**（= 13sp 设计值 × 锁定密度，不吃 scaledDensity）并按「胶囊宽 − 左右各 4dp」用粗体量过当前语言全部文案，放不下就按 0.25dp 步长缩到放得下（下限 10sp 等效），配合 singleLine + 不省略号 + 去字体自带留白 ⇒ 「文字完全显示」是算出来的保证。诊断新增 `[code 955] capsule metrics density locked: …` 与 `[code 955] capsule text locked: …px (design=… avail=… lang=…)` 两行）==== BUILD 2.1.2 / code 954 （work_diag_81 四件事：④【同版本号第二次打包，Ari 2026-09-26 指令】单个胶囊宽由 **75dp 改为 85dp**（versionName/versionCode 均不变，装机前请用本行里的「85dp」确认拿到的是这一版；按钮组总宽随之 160dp→180dp，容器 wrap_content，子视图 CAPSULE_W_DP 是唯一真源）；①【多语言】Ari 2026-09-26 需求 —— 新增 util/I18n 统一对外文案：系统语言为简体中文/中文（简体）时文字不变；为繁體中文/中文（繁體）/繁體中文（中國香港）/繁體中文（中國台灣）/繁體中文（香港）/繁體中文（台灣）时按钮换成 狀態欄 開/關、懸浮窗 開/關、無字幕（悬浮窗占位同为 無字幕）；非中文时换成 Status ON/OFF、Popup ON/OFF、No Sub（悬浮窗占位 No Subtitles）。语言判定走 Resources.getSystem() 的系统配置（不看宿主 App 的 per-app 语言），繁体判定先看 BCP-47 的 script（Hant/Hans）再看地区（TW/HK/MO），进程内只判一次。文案写死在代码里而不用 res/values：注入视图拿的是**宿主** Context，取不到本模块资源。②【无字幕占位 5s】NO_SUBTITLE_EARLY_CLOSE_MS 由 4s 改为 5s（切到无字幕音轨后悬浮窗挂着「无字幕」占位的时长；数据侧裁决窗与「字幕晚到自动开回」逻辑未动）。③并入 code 952/953 两个按钮显隐修复：952 —— 新建按钮不再用「上次结论」预判可见性（一律先 GONE，配 sForceNextDetect 保证播放页上同一帧亮起），治「按钮偶尔在非播放页出现」；953 —— 「整棵树扫成空」的一趟扫描不再当作判隐藏的证据，改为 60ms 后强制补检，治「播放页上按钮每 ~700ms 闪一次」）==== BUILD 2.1.1 / code 951 （work_diag_80 Ari 2026-09-25 反馈「偶尔按键会到页面上不合理的位置（挡住音声的封面）」的根修：**跟手偏置被播放页入场转场位移污染**。日志铁证 09:33:41.155 `page follow bias calibrated: 431px (ref=play-button)`，而同一刻 `[几何4] sliderCy=2233`（稳态 1799，差 434px）—— 打开播放页那一次标定踩进了入场转场中途的 80ms 停顿窗，把「还没走完的 431px」当成宿主静态偏置记了下来；此后 `vis = ΣtranslationY − 431` 在页面真正静止时恒为 −431，被原样写进按钮 translationY ⇒ 两个胶囊整体抬高 431px，从「滑条上方」跑到标题/封面下缘（转场相位更早时抬得更高，正好压在封面上）。旧门「连续两次扫描读到同一个 y」拦不住 —— 转场把扫描踢到 80ms 一次；偏置又只标定一次、`captureFollowBaseline()` 被 `sFollowAppliedY != 0` 挡在门外 ⇒ 标错就整个进程都错，这才是「偶尔」的成因。修法：门①.5「页面最近没动过」接到**位移采样时间轴**（sLastPageMotionMs ≥ 200ms）；门②.5 候选位置连续稳住 400ms（BASE_SETTLE_MS，墙钟口径）；门⑤ 偏置量级闸 64dp（首次标定的 |ΣtranslationY| 超了就不采信为宿主偏置，继续走基线通道，照样跟手）；新增 `healStaleBiasIfAtRest()` 自愈（页面确在布局静止位却还挂着非零位移 → 重标偏置、位移归零，不会误伤「手指按住页面停在半路」）；诊断新增 `baseline deferred:` / `bias NOT adopted:` / `stale bias healed:` 三行。⚠️ 装本包后请**重启 SystemUI 或重启手机**（跨进程握手会带 versionCode，951 != 950 会打一行不一致警告））==== BUILD 2.1.0 / code 950 （work_diag_79 Ari 指令：applicationId 由 com.sena.dlsitesoundfloat 改为 io.github.ariinyume.dlsitesoundfloat，以满足 LSPosed 官方模块仓库对反向域名归你所有的要求，sena.com 不归本项目所有故必须换。Java 包目录树、入口类全名、AndroidManifest 的 package、namespace 与 applicationId 同步迁移；五条跨进程广播 action 串随包名同步改写，App 与 SystemUI 两端一致。本版相对上一版的功能代码零差异，只换包名与版本号。装本包等于装了一个全新 App，旧版可卸载，LSPosed 作用域需重新勾选，装完必须重启 SystemUI 或重启手机）==== BUILD 2.0.3 / code 949 （work_diag_79 Ari 指令：把 948/949 两个「按钮比播放页晚消失」的修复正式发版。948 给锚点面积归零单开 120 毫秒确认窗；949 再压到首次检测即收起并新增页面静止前置门。本版与上一版相比只改 versionName 与构建横幅，代码与此前 949 交付包完全一致）==== BUILD 2.0.2 / code 949 （work_diag_78 Ari 复测：比上一版快了但仍有延时。30fps 视频逐帧像素：页面消失到胶囊消失为 133 100 200 200 67 毫秒，与日志 120 毫秒档完全吻合，残余全部来自 120 毫秒探针周期。本版把归零档改为首次检测即收起，并新增页面静止前置门防惯性滚动误收）==== BUILD 2.0.2 / code 948 （work_diag_76 Ari 报「点击简介回到作品页面时，播放页直接消失而按钮延时了一会才消失」：视频 10fps 逐帧像素取证，播放页特征区在 t=1.05 秒归零而胶囊按钮区到 t=1.80 秒才归零，滞后约 0.75 秒，日志侧对应 anchor dead 那条 need=600ms 的防假死确认窗。本版新增三档确认窗，锚点面积归零时收到 120 毫秒，与播放页同步收起，默认 600 毫秒档保留给拖动场景，诊断日志新增 gone 字段）。==== BUILD 2.0.2 / code 947 （work_diag_74 Ari 报「状态栏字幕打开时徽标里看不到通知数量」：946 的 EVEN_ODD 洞在真机上没出现，实测圆盘 33×33 完全实心、内切 23×23 零个暗像素；根因是每帧调用的 Path.rewind() 会把 FillType 清回 WINDING（Android 的 reset() 专门存取 FillType，rewind() 没有这层保护），于是圆与字形同向取并集成实心圆。本版改用 reset() 并每帧显式再 setFillType 一次兜底，自证日志追加 fill= 与 glyph= 两项直接可验）。==== BUILD 2.0.1 / code 946 （work_diag_72 Ari 报「通知图标直接不显示了」：945 用 saveLayer+BlendMode.CLEAR 画的镂空徽标在这台机器上整块画不出来，实测截图像素证明圆底与数字一起消失；本版改成一条 Path+EVEN_ODD 挖洞（不用图层不用混合模式），并给 onMeasure 加尺寸兜底、给徽标加几何自证日志）。==== BUILD 2.0.1 / code 945 （work_diag_71 Ari 指令：点悬浮窗面板出现的 ✕ 关闭按钮，再点一次按钮外的其他悬浮窗区域立刻收回，并与 5 秒无操作自动隐藏并存；状态栏通知数徽标里的数字改为镂空数字，用 CLEAR 从圆底挖出，数字区域直接透出状态栏自己的底色，不再用近似色填充）。==== BUILD 2.0.1 / code 944 （work_diag_70 Ari 指令：切轨提前收窗阈值由 6 秒收到 4 秒；点悬浮窗面板出现的 ✕ 关闭按钮改为 5 秒内没人点就自动隐藏；未授权 com.android.systemui 作用域时不显示状态栏字幕开关按钮，该闸门本轮才真正打进交付包，并加 0.4 秒与 1.2 秒两拍快速补探）。==== BUILD 2.0.1 / code 943 （work_diag_69：全部 19 个 java 源文件补 GPL-3.0 文件头；提前收窗阈值 2 秒放宽到 6 秒）。==== BUILD 2.0.1 / code 942 （work_diag_68 Ari 指令：切到无字幕音轨时悬浮窗 2 秒内无字幕 JSON 即提前自动关闭，不再挂着无字幕占位等满 10 秒裁决窗；字幕晚到会自动开回）。【bug1 流体云不存在时字幕只显示半截 根修】旧判据只看子视图自身 getVisibility 等于 VISIBLE，容器被摘掉或 GONE 后其子视图仍报 VISIBLE，死容器照样给出 left 等于 454，宽度被压到 341 至 380 即半截；改为容器与子视图一律用 isShown 加上宽高大于零，宽限由 60s 收到 2s，并新增 seeding state 状态翻转日志自证。【bug2 按钮太低 根修】旧口径取简介底边与滑条视图顶边中点，中心 1747 底边 1794，比滑条顶 1772 还低 23px 故压进度条；改为按钮底边强制落在滑条顶边往上 25dp 即 1698，按钮恒定 32dp 不压缩，日志新增 descStable 与 sliderTop 两个诊断量。【bug2 打开播放界面按钮上下抖动 根修】实测转场瞬间 ctx 的密度读数会从常态 2.9688 跳到 3.5 或 3.875（即 476 与 560 与 620dpi，正是 OPPO 屏幕缩放档位表），而按钮底边与右距都直接吃它故按钮上下瞬移 19 至 32px 且左右同偏，斜着抖；改为密度一次性锁定，仅在像素屏幕尺寸变化或持续 20 秒以上不一致时才重新锁定，并打 density spike ignored 诊断行。【bug1 状态栏字幕显示区域被缩到超级短 根修】行左界实测值的采信门旧口径拿自己当锚，sLineLeftAcc 初值为负一故首采样无条件过门，而 showLine 在隐藏时钟通知图标之后一毫秒就采样，那次重排还没跑，读到含通知图标占位的旧值 251 并永久锁存，之后真值 110 因超出容差被永久拒收，字幕宽少 138px 即被压成超级短；改为首采样也以常量 38dp 即 113px 为锚加正负 20dp 容差，单帧失真值直接拒收，并新增连续三拍稳定偏离才重锁的自愈，同时治本，隐藏或还原时钟通知图标真的改了可见性时置布局脏，使紧随其后的采样被 onGlobalLayout 拦掉，日志新增 line left rejected 与 line left relocked 两行诊断。【新增 SystemUI 作用域授权探测】状态栏字幕开关按钮改为仅在 SystemUI 作用域已确认授权时显示，判据用跨进程握手，App 每三秒发一次 PING，被注入 SystemUI 的模块回 PONG，八秒内没收到即视为未授权并隐藏该按钮，PONG 携带 SystemUI 侧构建号，与 App 不一致时打警告提示重启 SystemUI。【承 936 gap 4dp / 935 左界实测 / 934 滚动迟滞与速度下限 / 933 等宽补起滚 / 925 稳定性移回消费端】 基于 2.0.1，含 1.21.1~1.21.16 全部内容） ====");
        XposedCompat.log("[DLsiteSoundFloat] build applicationId=" + BuildConfig.APPLICATION_ID
                + " versionName=" + BuildConfig.VERSION_NAME);

        Context systemCtx = null;
        try {
            Class<?> activityThreadCls = XposedCompat.findClass("android.app.ActivityThread", cl);
            Object activityThread = XposedCompat.callStaticMethod(activityThreadCls, "currentActivityThread");
            systemCtx = (Context) XposedCompat.callMethod(activityThread, "getSystemContext");
        } catch (Throwable t) {
            XposedCompat.log("[DLsiteSoundFloat] getSystemContext failed: " + t.getMessage());
        }

        SubtitleRepository repo = SubtitleRepository.getInstance();
        repo.init(systemCtx, cl);

        // 【M1】宿主侧标准配置通道的安装已移到 hookApplicationAttach 的 afterVoid 里：
        //  这里（onPackageReady / initTargetApp）拿到的 systemCtx 是 system 的 Context，
        //  用它 registerReceiver 会抛 SecurityException（caller package "android" not running
        //  in process），必须在 Application#attach 之后用真实的宿主 Application Context 装。
        //  SystemUI 侧（StatusBarSubtitleHook#installConfigChannel）不受影响，保持不动。

        NetworkHook.hook(cl, repo);
        PlayerPositionHook.hook(cl, repo);
        PlayerSourceHook.hook(cl, repo);
        PlayerPageScanner.hook(cl, repo);
        ActivityButtonHook.hook(cl, repo);
        // v34：钩住宿主视图树的结构事件（挂载/卸载/显隐/转场），把按钮显隐从「600ms 轮询」
        // 改成「宿主一动就扫」。最后一个装 —— 它依赖 ActivityButtonHook 的静态状态。
        StructureWatcher.hook(cl);

        // 悬浮窗与目标 App 同进程，注册观察者后由 FloatingWindowManager 自动对齐显隐与内容
        // 同时把当前字幕行广播给 SystemUI（与悬浮窗生命周期解耦：悬浮窗关了字幕照样在状态栏）
        final Context sysCtx = systemCtx;
        repo.addObserver(() -> {
            Context c = SubtitleRepository.getInstance().getAppContext();
            if (c == null) c = sysCtx;
            FloatingWindowManager.getInstance().sync(c);
            FullscreenSubtitleManager.getInstance().sync(c);
            // 【1.21.15 问题 1】这里原本还有一句
            // StatusBarSubtitleBridge.forceDisabledWhenNoSubtitles(c, repo) ——
            // 含义是「判定本音轨无字幕，就把
            // 用户长按开的状态栏字幕开关强制关掉」。
            // 已删除：它只会让开关在用户不知情的
            // 情况下自己失效，而且没有任何自动
            // 恢复路径。「无字幕时状态栏不挂字幕」
            // 下面这句 sendCurrentFromRepo 已经能保证：
            // 无字幕时它算出 line=""，SystemUI 收到空行就
            // 把字幕容器（连同通知徽标）整体 GONE，
            // 时钟自然还原。
            StatusBarSubtitleBridge.sendCurrentFromRepo(c, SubtitleRepository.getInstance());
        });
    }

    /**
     * 钩 {@code android.app.Application#attach(Context)}，在 Application 拿到 Context 的
     * 第一时间把上下文交给仓库 / 状态栏桥 / 网络诊断日志。
     *
     * 迁移对照：旧 {@code XposedHelpers.findAndHookMethod("android.app.Application", cl,
     * "attach", Context.class, new XC_MethodHook(){ afterHookedMethod … param.args[0] … })}
     * → 新 {@code hook(m).intercept(chain -> { chain.proceed(); chain.getArg(0); return null; })}。
     */
    private void hookApplicationAttach(ClassLoader cl) {
        if (sAppAttachHooked) {
            return;
        }
        sAppAttachHooked = true;
        try {
            Class<?> appCls = XposedCompat.findClass("android.app.Application", cl);
            java.lang.reflect.Method attach = XposedCompat.findMethodExact(appCls, "attach", Context.class);
            XposedCompat.hookMethod(attach, new XposedCompat.VoidHook() {
                @Override
                protected void afterVoid(XposedInterface.Chain chain) {
                    try {
                        Context appCtx = (Context) chain.getArg(0);
                        SubtitleRepository repo = SubtitleRepository.getInstance();
                        repo.setAppContext(appCtx);
                        // 【code 1018 / 架构审查 2.3】把宿主 Application 上下文登记到 util 的
                        //   AppEnv：util 包里需要「宿主上下文」的部件（如 NetLogFile）
                        //   从此不再反向 import 数据层，包级依赖不再成环。
                        io.github.ariinyume.dlsitesoundfloat.util.AppEnv.install(appCtx);
                        // 【M1】宿主侧标准配置通道：必须在**这里**、用 attach 注入的真实宿主
                        // Application Context 安装应答器。initTargetApp（onPackageReady）里拿到的
                        // systemCtx 是 system 的 Context，用它 registerReceiver 会抛
                        // SecurityException（caller package "android" not running in process）。
                        // 此处 appCtx 是真正的宿主 Application，注册成功后才收得到设置页保存广播，
                        // 才能触发热重载（否则所有字幕外观设置恒走 defaults，全部失效）。
                        ConfigBus.installResponder(appCtx, "host");
                        RemoteConfig.logDiagnostics();
                        XposedCompat.log("[DLsiteSoundFloat] config channel ready (source="
                                + RemoteConfig.source() + "): " + RemoteConfig.get().summary());
                        // 【2.3.0 §2.1.1.4】先把 L1 功能级总闸从配置同步进来，再推初始状态：
                        // 冷启动时若用户已在设置页关掉该功能，宿主进程必须**当场**知道
                        // （否则要等下一次配置广播才生效，状态栏会先亮起来再灭）。
                        StatusBarSubtitleBridge.setFeatureEnabled(
                                RemoteConfig.get().statusbarSubtitleEnabled);
                        // 同步状态栏字幕开关（默认关闭），让 SystemUI 侧拿到初始状态
                        StatusBarSubtitleBridge.sendEnabled(appCtx,
                                StatusBarSubtitleBridge.effectiveEnabled());
                        // 此刻上下文才真正可用：初始化网络诊断日志并打印落盘路径
                        NetLogFile.init(appCtx);
                        // 【code 1022 / P0-1】宿主版本感知 —— 必须用**宿主 Application Context**
                        //   （onPackageReady 里的 systemCtx 是 system 的，读不到宿主的 PackageInfo）。
                        //   这一步只读包信息 + 写一行常开日志，失败也不影响任何功能。
                        io.github.ariinyume.dlsitesoundfloat.util.HostInfo.init(appCtx, TARGET_PKG);
                        // 【code 1007】字幕磁盘缓存：在**宿主进程**初始化（缓存目录是宿主的私有目录
                        //   Android/data/<宿主包名>/files/subtitle_cache/；设置页 / SystemUI 进程
                        //   受 SELinux 限制读不到那里，所以只在这里初始化，其余进程一律不碰盘）。
                        io.github.ariinyume.dlsitesoundfloat.data.SubtitleCache.get().init(appCtx);
                        XposedCompat.log("[DLsiteSoundFloat] Application attached, context ready");
                        XposedCompat.log("[DLsiteSoundFloat] net log path -> " + NetLogFile.getPath());
                    } catch (Throwable t) {
                        // 钩子体绝不能把异常抛回宿主
                        XposedCompat.log("[DLsiteSoundFloat] onApplicationAttach body failed: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedCompat.log("[DLsiteSoundFloat] hookApplicationAttach failed: " + t.getMessage());
        }
    }
}
