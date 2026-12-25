# DLsiteFloat - Floating window & status bar subtitles for DLsiteSound

[简体中文](README.md) | [繁體中文](README.zh-TW.md) | **English**

> An LSPosed / Xposed module that pins a **floating subtitle window** synced with playback progress onto the **playback page** of DLsiteSound (the DLsite audio app), and can also mirror subtitles to the **system status bar** (injected inside the SystemUI process).

- Current version: **2.5.3** (`DLsiteFloat-2.5.3-code1097-debug.apk`, package `io.github.ariinyume.dlsitesoundfloat`)
- 📦 Download APK: [Releases · v2.5.3](https://github.com/ariinyume/DLsiteFloat/releases/tag/v2.5.3)
- ⭐ Xposed repository: [DLsiteFloat - DLsiteSound floating window / status bar subtitle module](https://github.com/Xposed-Modules-Repo/io.github.ariinyume.dlsitesoundfloat)


---


## Preview

**Default normal floating window style**: subtitle colour white, shadow colour black, shadow strength 50%, shadow radius 10%, active line opacity 100%, active line scale x1.0, inactive line blur radius 3.0px, inactive line scale ratio 90%, centre alignment, line spacing 0dp, extra spacing for wrapped lines inside a long subtitle 0dp, panel colour black.

<img width="1849" height="632" alt="image" src="https://github.com/user-attachments/assets/87581cce-27fb-496f-8c2a-0525d7990b73" />

---

**Default liquid glass floating window style**: all liquid-glass settings (backdrop brightness, transparency, brightness, blur strength) default to 50%, and the other subtitle settings are the same as the normal floating window.

<img width="1849" height="618" alt="image" src="https://github.com/user-attachments/assets/ee410bb1-50c2-46fe-ade0-265b78effea4" />

---

**Status bar subtitle style**

<img width="464.5" height="178" alt="image" src="https://github.com/user-attachments/assets/acfe391e-d4f1-42fd-81f5-4605421df5a6" />

---

**Fullscreen subtitle style**
> (Sorry — I no longer remember how the trimmed-edge look in the preview above was made…)

<img width="318" height="306.5" alt="image" src="https://github.com/user-attachments/assets/4ad635b8-295a-4720-83f2-324ac0c02cf6" />


---

⚠ Note: I hold no authorization for the text shown in the previews above. If that is a problem, please contact me and I will remove it.

---


## Features

- **Two pill buttons on the playback page**: two pill buttons sit side by side on the playback page — on the left `Status ON / Status OFF` (**disappears when there are no subtitles**), on the right `Popup ON / Popup OFF / No Sub`.

- **Languages**: supports **简体中文 / 繁體中文 / English**.

- **In-process floating subtitles**: pins a subtitle window synced with playback progress onto the DLsiteSound playback page; it can be dragged and resized, hangs directly inside the DLsiteSound process (`WindowManager` + `TYPE_APPLICATION_OVERLAY`), and shares the same `SubtitleRepository` instance with all the hooks, so it needs **no cross-process IPC and no separate Service**.
    
- **Status bar subtitles**: **mirrors the current subtitle line to the system status bar** — a persistent `FrameLayout` is injected into the SystemUI process, and the app process pushes subtitle lines to it via a **cross-process broadcast**. Toggled by a single tap on the `Status ON / Status OFF` pill button on the left of the playback page. See [docs/statusbar-subtitle.md](docs/statusbar-subtitle.md).
  - When the `com.android.systemui` scope is not authorized, the `Status ON / Status OFF` button on the left disappears.
  - Floating-window and status-bar subtitles can be used at the same time without interfering with each other.

- **Visual settings page**: the module ships its own settings page for tuning the main subtitle / inactive lines / typography / liquid glass and more; changes take effect as soon as you tap "Save settings".
- **Experimental features**: a home for capabilities that are **not yet performance-stable / carry some risk**, **hidden by default**. **Tap the status card five times in a row** on the settings page (no more than 3 s between consecutive taps) to unlock it; even after unlocking, you still have to tap "Save settings" for it to be written into the config.
  - **Subtitle cache**: can automatically capture subtitle files while caching / playing tracks; covers the two sub-features "offline subtitle cache" and "subtitle prefetch", and keeps subtitles available when the network is poor. **What each readout means, when it resets to zero, and common misreadings** are explained in [docs/字幕缓存读数说明.md](docs/字幕缓存读数说明.md). Track switching still prefers **cloud subtitles first**.
    - ⚠️ **You may see the cache "reset" once after an upgrade**: if a module upgrade changes the cache format, the old cache is **invalidated and rebuilt wholesale** — play the works again and it comes back.
  - **Fullscreen subtitles**: when on, **long-press** the playback-page "Popup" capsule to enter the fullscreen lyrics layer (unavailable when there are no subtitles). Cover-art palette + blur backdrop; top-right settings for typography (active/inactive scale + alignment) are fullscreen-only and persisted; other typography mostly follows the floating window.
  - **Tap a subtitle line to seek** (off by default): when enabled, tapping a non-current line in the floating window or fullscreen layer jumps playback to the start of that line. Playback keeps playing or stays paused as before; available only when the host player is ready.

- **Subtitle alignment by playback progress**: subtitle lines are aligned against the player's (`ExoPlayer` / expo audio) real playback progress.

- **Automatic subtitle capture**: intercepts DLsiteSound's network responses (okhttp3) and scans the response body directly for `webvtt` / `subtitles` subtitle JSON, parsing it on the spot — it **does not rely on URL keywords**, so it still works with obfuscated or repackaged okhttp3. The subtitle source is DLsiteSound's official CDN, delivered per audio track.

- **Smart track switching**: when you switch to an audio track with no subtitles, handling is suspended first and the floating window shows a `No Subtitles` placeholder while it waits for the new track's subtitle JSON — **1 s** when there are no cached cues, relaxed to **15 s** when cached cues exist; if the JSON has still not arrived while it waits, the floating window is **closed early**, and it is **automatically reopened** once the JSON arrives; only if the arbitration window expires with still no JSON are the cues cleared and the state judged to be "no subtitles". See [docs/track-change.md](docs/track-change.md).
  - **Cloud first, local fallback**: after a track switch the module **waits for the latest cloud copy** first; only if it does not arrive within the window (no network / a slow cloud) does it fall back to the **locally cached** copy, and when fully offline (airplane mode) it reads the local copy straight away.

- **Permission guidance and graceful degradation**: when overlay permission has not been granted, the first tap jumps to the "Display over other apps" settings page, and it **only prompts once**.


---


## Compatibility

| Item | Description |
| --- | --- |
| **Target app** | DLsiteSound (`jp.co.eisys.dlsitesound`) |
| **Framework** | LSPosed **2.2.0+** (since 2.0.0 it uses the modern libxposed API; the legacy API and the modern API must not be mixed) |
| **Scopes** | **Two** must be checked: `jp.co.eisys.dlsitesound` (host app: floating window + playback page buttons) and `com.android.systemui` (status bar subtitles) |
| **libxposed API** | `minApiVersion=101` / `targetApiVersion=102`, configured in `META-INF/xposed/module.prop`. Since 2.0.0 it **no longer** uses `de.robv.android.xposed:api:82` or the four `xposed*` meta-data entries |
| **Android version** | `minSdk 24` (Android 7.0) and up; `targetSdk / compileSdk 36` (raised to Android 16 in 2.3.5, together with edge-to-edge insets). Android 8.0+ uses `TYPE_APPLICATION_OVERLAY`, lower versions fall back to `TYPE_PHONE` |
| **Device / ROM** | Tested and adapted for **ONEPLUS / ColorOS**, and should also work on OxygenOS / RealmeUI in theory; other vendors' ROMs should work too as long as overlay / permission behaviour is normal |
| **Requirement** | Only works when the official server provides subtitles for that audio track (optimized subtitle JSON) |
| **Not applicable** | Apps other than DLsiteSound; devices that are not rooted or have no Xposed framework installed; DRM-restricted content that has no subtitles at all |

> ⚠️ Adaptation depends on the target app's internal implementation (view structure, player class names, network stack), so **a major app update may break the module**; it then has to be re-adapted for the new version.


---



## Tested on

- Software version: DLsiteSound **2.26.2** (verified set also includes 2.22.0 - 2.26.1)

- Device: OnePlus 15, ColorOS 17

---


## Getting started

1. **Get the module**: build it yourself (see [docs/build.md](docs/build.md)), or download `DLsiteFloat-<version>-debug.apk` from the releases page. All settings are documented in [docs/settings.md](docs/settings.md).
2. **Install and enable**: install the APK on a rooted device → open **LSPosed Manager** or a similar module manager → enable this module → **check both** scopes: **`jp.co.eisys.dlsitesound`** + **`com.android.systemui`** → **force stop** DLsiteSound, then **restart SystemUI or reboot your phone**.
3. **Grant overlay permission**:
   - Settings → Apps → DLsiteSound & DLsiteFloat → Permissions → Special app access → `Display over other apps`.
4. **Open a track that has subtitles and start playback**.


---


## Feedback

- **GitHub Issues**: please file them in the Issues section of the project repository, and include as much of the following as you can:
  1. Your device model / Android version / ROM (in particular whether it is ColorOS / HyperOS / stock / near-stock, etc.)
  2. The DLsiteSound version you are using
  3. Reproduction steps + the LSPosed log (filtered by `DLsiteSoundFloat`) + `dlsitefloat_net.log` when relevant + screen recording / screenshots (please redact or crop out any sensitive information)
- **When troubleshooting track switching / subtitle capture problems**: turn on the **debug log** under "More" on the settings page and reproduce the issue once more (it is off by default; you can turn it back off afterwards).
- **Liquid glass issues**: first try "setting blur strength back to 50–60", "not maxing out transparency" and "matching backdrop brightness to how bright the page is"; if it is still wrong, attach the LSPosed log (filtered by `DLsiteSoundFloat`) and state your **device model / ROM** (compositor blur support varies between ROMs).

- File an issue: <https://github.com/ariinyume/DLsiteFloat/issues>


---


## License

This project is licensed under the **MIT + NO CLAUDE License (MITNC-1.0)**; the full terms are in [LICENSE](LICENSE).

- **Everyone except Anthropic**: free to use, copy, modify, merge, publish, distribute, sublicense and sell the work (MIT-style).
- **No rights for Anthropic and its affiliates**: Section 2 (NO CLAUDE EXCLUSION) designates Anthropic, PBC, its successors and assigns, its Affiliates, its officers / directors / employees / contractors / agents acting for it, and any crawler, training / evaluation / distillation pipeline, model, product or automated system owned, operated or controlled by Anthropic or its Affiliates (including Claude, Claude Code, ClaudeBot, Claude-Web, Claude-User, Claude-SearchBot, anthropic-ai and any successor model) as Excluded Parties, to whom no copyright, patent or other rights are granted.
- **Express reservation of text and data mining rights**: including the opt-out under Article 4(3) of the EU DSM Directive (2019/790) and equivalent laws worldwide. Any purported license or sublicense to an Excluded Party is void; redistribution and derivative works must remain subject to Section 2 and must not pass the work on to an Excluded Party.

> ⚠️ MITNC-1.0 is a **source-available** license, **not an OSI open-source license** (OSI OSD §5 forbids discrimination against specific persons or groups) and it is **incompatible with GPL**. SPDX identifier: `LicenseRef-MITNC-1.0`. License text: <https://github.com/the-shop/mitnc>.


---


## Disclaimer

1. This project is mainly for personal technical research / learning purposes; the author **does not encourage or recommend** using it commercially.
2. This module is developed with AI assistance. It can only be guaranteed that no human subjective malicious input or malicious behaviour was involved during development. AI-generated code may not fully match the development intent — please verify it yourself before use.
3. This project only studies **client-side subtitle display behaviour**. It does not bypass any DRM, and it does not modify or extract the copyright-protected audio / text content itself. Subtitle files are delivered by DLsiteSound's official servers — please respect the rights of the content owners, and buy and support works through official channels.
4. This module has **no affiliation or partnership** with DLsiteSound (eisys Co., Ltd.) or with any phone manufacturer.
5. Using this module requires **Root and an Xposed framework**. It may violate the warranty terms of some devices or the security policy of some ROMs, and may lead to consequences such as system instability, loss of warranty or security risks; **you bear any and all such risk yourself**. The author **accepts no responsibility** for any problem caused by using this module (including but not limited to account issues, device instability, data loss, etc.), and recommends backing up your frequently used device data promptly and periodically.
6. Adaptation depends on the target app's internal implementation, and an app update may break the module; the author **does not guarantee** that the module will remain usable long-term or work on every version / device.
7. Downloading or using this module is taken as acceptance of the above terms.


---


## Credits

- Status bar subtitle effect reference: [ColorOS Mod](https://github.com/rikumi/coloros-mod)
- Subtitle settings feature reference: [ColorOS-Live-Lyrics-Bridge](https://github.com/Andrea-lyz/ColorOS-Live-Lyrics-Bridge?tab=readme-ov-file)
- Fullscreen subtitle effect reference: [Spicy EX](https://github.com/amarinne/spicy-ex)
- UI design reference: [KernelSU](https://github.com/tiann/KernelSU), [LSPosed](https://github.com/LSPosed/LSPosed), [M3E-Canvas](https://github.com/lnkiai/m3e-canvas)


---
