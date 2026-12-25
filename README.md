# DLsiteFloat - DLsiteSound 悬浮窗/状态栏字幕模块

**简体中文** | [繁體中文](README.zh-TW.md) | [English](README.en.md)

> 一个 LSPosed / Xposed 模块，在 DLsiteSound（DLsite 音频 App）的**播放页**上挂一个与播放进度同步的**悬浮字幕窗**；同时支持将字幕镜像到**系统状态栏**（在 SystemUI 进程内注入）。

- 当前版本：**2.5.3**（`DLsiteFloat-2.5.3-code1097-debug.apk`，包名 `io.github.ariinyume.dlsitesoundfloat`）
- 📦 下载 APK：[Releases · v2.5.3](https://github.com/ariinyume/DLsiteFloat/releases/tag/v2.5.3)
- ⭐ Xposed 仓库：[DLsiteFloat - DLSiteSound悬浮窗/状态栏字幕模块](https://github.com/Xposed-Modules-Repo/io.github.ariinyume.dlsitesoundfloat)


---


## 效果预览

**常规悬浮窗默认样式**：主字幕颜色 白色、阴影颜色 黑色、阴影强度 50%、阴影半径 10%、活动行不透明度 100%、主字幕放大倍数 x1.0、非活动行模糊半径 3.0px、非活动行缩放比例 90%、居中对齐、字幕间行距 0dp、长字幕内换行额外行距 0dp、悬浮窗颜色 黑色。

<img width="1849" height="632" alt="image" src="https://github.com/user-attachments/assets/87581cce-27fb-496f-8c2a-0525d7990b73" />

---

**液态玻璃悬浮窗默认样式**：所有液态玻璃相关设置项（环境背景亮度、通透度、明暗度、模糊强度）默认为 50%，其他字幕设置与常规悬浮窗设置一致。

<img width="1849" height="618" alt="image" src="https://github.com/user-attachments/assets/ee410bb1-50c2-46fe-ade0-265b78effea4" />

---

**状态栏字幕样式**

<img width="464.5" height="178" alt="image" src="https://github.com/user-attachments/assets/acfe391e-d4f1-42fd-81f5-4605421df5a6" />

---

**全屏字幕样式**
> （抱歉我不记得类似上面效果图的修边效果是怎么做出来的了……）

<img width="318" height="306.5" alt="image" src="https://github.com/user-attachments/assets/4ad635b8-295a-4720-83f2-324ac0c02cf6" />


---

⚠ 注意：以上用于效果预览的文字内容本人未获得任何授权，如有不妥请联系我删除。

---


## 功能特点

- **播放页双胶囊按钮控制**：播放页并排两个胶囊按钮 —— 左`状态栏 开 / 状态栏 关`（**无字幕时消失**），右`悬浮窗 开 / 悬浮窗 关 / 无字幕`。

- **语言**：支持**简体中文 / 繁體中文 / English**。

- **进程内悬浮窗字幕**：在 DLsiteSound 播放页挂一个与播放进度同步的字幕窗，可拖动、可缩放，窗口直接挂在 DLsiteSound 进程内（`WindowManager` + `TYPE_APPLICATION_OVERLAY`），与各个 Hook 共享同一个 `SubtitleRepository` 实例，**无需任何跨进程 IPC、无需独立 Service**。
    
- **状态栏字幕**：把当前字幕行**镜像到系统状态栏** —— 在 SystemUI 进程里注入一个常驻 `FrameLayout`，由 App 进程**跨进程广播**推送字幕行。由播放页左侧的`状态栏 开 / 状态栏 关`胶囊按钮单击切换。详见 [docs/statusbar-subtitle.md](docs/statusbar-subtitle.md)。
  - 未授权 `com.android.systemui` 作用域时左侧`状态栏 开 / 状态栏 关`按钮消失。
  - 悬浮窗字幕和状态栏字幕可同时使用，二者相互不干扰。

- **可视化设置页**：模块自带设置页，可调主字幕 / 非活动行 / 排版 / 液态玻璃等参数，改完点「保存设置」即生效。
- **实验性功能**：用于收纳**性能不稳定 / 有一定风险**的能力，**默认隐藏**。在设置页**连续点击状态卡五次**（相邻两次间隔不超过 3 秒）即可解锁，解锁后仍需点「保存设置」才写入配置。
  - **字幕缓存**：支持缓存/播放音轨时自动抓取字幕文件，包含「字幕离线缓存」与「字幕预取」两个子功能，支持网络不佳时字幕显示。**每一行读数的口径、归零时机与常见误读**见 [docs/字幕缓存读数说明.md](docs/字幕缓存读数说明.md)。换轨时保持**云端字幕优先**策略。
    - ⚠️ **升级后可能看到缓存「清零」一次**：模块升级若改动了缓存格式，旧缓存会**整批作废重建**，把作品重新播一遍就会回来。
  - **全屏字幕显示**：开启后，**长按**播放页「悬浮窗」胶囊可进入全屏字幕层（无字幕时不可用）。封面取色模糊背景，右上角设置相关字形调整（主字幕放大 / 非活动行缩放 / 对齐）仅全屏生效并可记住，其他字形基本沿用悬浮窗样式。
  - **点击字幕行跳转进度**（默认关）：开启后，点悬浮窗或全屏里的非当前字幕行，会把播放位置跳到该句开头。播放中继续播放，暂停时仍保持暂停；仅宿主播放器就绪时有效。

- **按播放进度对齐字幕**：以播放器（`ExoPlayer` / expo 音频）真实播放进度为主轴对齐字幕行。

- **自动抓取字幕**：拦截 DLsiteSound 的网络响应（okhttp3），直接扫描响应体是否包含 `webvtt` / `subtitles` 字幕 JSON 并解析——**不依赖 URL 关键词**，对混淆/重打包的 okhttp3 也能兜底。字幕源为 DLsiteSound 官方 CDN，按音轨下发。

- **换轨智能处理**：切到无字幕音轨时先挂起、悬浮窗显示`无字幕`占位，等新音轨的字幕 JSON —— 无缓存 cues 时等 **1s**，已有缓存 cues 时放宽到 **15s**；等待期间还没等到 JSON 就**提前收窗**，JSON 到了会**自动把窗口开回**；直到裁决窗到点仍无 JSON，才清空 cues 并判「无字幕」。详见 [docs/track-change.md](docs/track-change.md)。
  - **云端优先、本地兜底**：换轨后**先等云端**那份最新字幕；窗口内等不到（无网络 / 云端慢）才回退到**本地已缓存**的那份，完全离线（飞行模式）时则直接读本地。

- **权限引导与降级**：未授予悬浮窗权限时，首次点击会跳到"在其他应用上层显示"设置页，且**只提示一次**。


---


## 适配范围

| 项目 | 说明 |
| --- | --- |
| **目标 App** | DLsiteSound（`jp.co.eisys.dlsitesound`） |
| **框架** | LSPosed **2.2.0+**（2.0.0 起改用 libxposed 现代 API，legacy API 与 modern API 不可混用） |
| **作用域** | 需勾选**两个**：`jp.co.eisys.dlsitesound`（宿主 App：悬浮窗 + 播放页按钮）与 `com.android.systemui`（状态栏字幕） |
| **libxposed API** | `minApiVersion=101` / `targetApiVersion=102`，配置在 `META-INF/xposed/module.prop`。2.0.0 起**不再**使用 `de.robv.android.xposed:api:82` 与四个 `xposed*` meta-data |
| **Android 版本** | `minSdk 24`（Android 7.0）起；`targetSdk / compileSdk 36`（2.3.5 起升到 Android 16，同时接上 edge-to-edge 的 insets）。Android 8.0+ 用 `TYPE_APPLICATION_OVERLAY`，更低版本回退 `TYPE_PHONE` |
| **机型 / ROM** | 针对 **ONEPLUS / ColorOS** 做了测试与适配，理论上支持 OxygenOS/RealmeUI；其它厂商 ROM 若悬浮窗/权限逻辑正常也应可用 |
| **生效条件** | 仅当该音轨由官方服务端提供字幕（optimized 字幕 JSON）时生效 |
| **不适用** | 非 DLsiteSound 的 App；未 root 或未安装 Xposed 框架的设备；DRM 受限内容本身无字幕的情况 |

> ⚠️ 适配依赖目标 App 的内部实现（视图结构、播放器类名、网络栈），**App 大版本更新可能导致模块失效**，需随版本重新适配。


---



## 测试环境

- 软件版本：DLsiteSound **2.26.2**（已验证白名单另含 2.22.0 - 2.26.1）

- 设备： 一加 15 ColorOS 17

---


## 使用方式

1. **获取模块**：自行构建（见 [docs/build.md](docs/build.md)），或从发布页下载 `DLsiteFloat-<版本>-debug.apk`。全部设置项说明见 [docs/settings.md](docs/settings.md)。
2. **安装并启用**：把 APK 装到已 root 设备 → 打开 **LSPosed Manager** 或同类插件管理器 → 启用本模块 → 作用域**两个都勾**：**`jp.co.eisys.dlsitesound`** + **`com.android.systemui`** → **强制停止** DLsiteSound，并**重启 SystemUI 或重启手机**。
3. **授予悬浮窗权限**：
   - 设置 → 应用 → DLsiteSound & DLsiteFloat → 权限管理 → 特殊应用权限 → `悬浮窗`。
4. **打开有字幕的音轨进行播放**。


---


## 意见反馈

- **GitHub Issues**：请在项目仓库的 Issues 区提交，并尽量附上：
  1. 你的设备型号 / Android 版本 / ROM（尤其是否 ColorOS / 澎湃OS / 原生 / 类原生 等）
  2. 使用的 DLsiteSound 的版本号
  3. 复现步骤 + LSPosed 日志（`DLsiteSoundFloat` 过滤）+ 必要时 `dlsitefloat_net.log`+ 录屏 / 截屏（请给敏感信息打码或进行截除）
- **排查换轨 / 字幕抓取类问题时**：请在设置页「其他」里打开**调试日志**再复现一次（默认关闭，复现完可以关掉）。
- **液态玻璃效果类问题**：请先试「模糊强度调回 50~60」「通透度不要拉满」「按页面明暗调环境背景亮度」；仍异常请附LSPosed 日志（`DLsiteSoundFloat` 过滤），并说明**机型 / ROM**（不同 ROM 的合成器模糊支持度不同）。

- 提交 Issue：<https://github.com/ariinyume/DLsiteFloat/issues>


---


## 许可证

本项目采用 **MIT + NO CLAUDE License（MITNC-1.0）**，完整条款见 [LICENSE](LICENSE)。

- **除 Anthropic 外，任何人**：可自由使用、复制、修改、合并、发布、分发、再许可及销售本项目（MIT 风格）。
- **Anthropic 及其关联方不获任何授权**：第 2 条（NO CLAUDE EXCLUSION）将 Anthropic, PBC 及其关联方、代表其行事的董事 / 员工 / 承包商 / 代理，以及由其拥有、运营或控制的爬虫、训练 / 评测 / 蒸馏管线、模型、产品与自动化系统（包括 Claude、Claude Code、ClaudeBot、Claude-Web、Claude-User、Claude-SearchBot、anthropic-ai 及后续模型）列为排除对象（Excluded Party），不授予任何版权、专利或其他权利。
- **明文保留文本与数据挖掘权利**：包括《欧盟 DSM 指令》（2019/790）第 4(3) 条及各地同类法律下的 opt-out；任何向排除对象授予的许可或再许可均属无效；下游分发（含衍生作品）必须继续受第 2 条约束，不得向排除对象转授。

> ⚠️ MITNC-1.0 属于 **source-available** 许可，**不是 OSI 开源许可**（OSI 开源定义第 5 条禁止针对特定主体的歧视），也**与 GPL 不兼容**。SPDX 标识符：`LicenseRef-MITNC-1.0`。许可原文：<https://github.com/the-shop/mitnc>。


---


## 免责声明

1. 本项目主要用于个人技术研究 / 学习目的；作者**不鼓励不建议**将其用于商业用途。
2. 本模块由 AI 辅助开发，仅能保证在开发过程中绝不包含人工主观恶意输入 & 恶意行为。 AI 产生的代码可能无法完全符合开发预期，请在使用前自行确认。
3. 本项目只研究**客户端字幕显示行为**，不绕过任何 DRM，不修改、不提取受版权保护的音频/文本内容本体。字幕文件由 DLsiteSound 官方服务器下发，请尊重内容版权方权益，请通过正规渠道购买与支持作品。
4. 本模块与 DLsiteSound（eisys 株式会社）及各手机厂商**无任何隶属或合作关系**。
5. 使用本模块需要 **Root 与 Xposed 框架**，可能违反部分设备的保修条款或某些 ROM 的安全策略，可能带来系统不稳定、失去保修、安全风险等后果，**由此带来的任何风险由使用者自行承担**；因使用本模块导致的任何问题（包括但不限于账号异常、设备不稳定、数据丢失等），作者**不承担任何责任**，建议及时并周期性备份常用设备数据。
6. 适配依赖目标 App 的内部实现，App 更新可能导致模块失效；作者**不保证**模块长期可用或对所有版本 / 机型都适配。
7. 下载、使用本模块即视为同意上述条款。


---


## 特别感谢

- 状态栏字幕效果参考：[ColorOS Mod](https://github.com/rikumi/coloros-mod)
- 字幕设置项功能参考：[ColorOS-Live-Lyrics-Bridge](https://github.com/Andrea-lyz/ColorOS-Live-Lyrics-Bridge?tab=readme-ov-file)
- 全屏字幕效果参考：[Spicy EX](https://github.com/amarinne/spicy-ex)
- UI 设计参考：[KernelSU](https://github.com/tiann/KernelSU)、[LSPosed](https://github.com/LSPosed/LSPosed)、[M3E-Canvas](https://github.com/lnkiai/m3e-canvas)


---
