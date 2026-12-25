# DLsiteFloat - DLsiteSound 懸浮窗/狀態欄字幕模組

[简体中文](README.md) | **繁體中文** | [English](README.en.md)

> 一個 LSPosed / Xposed 模組，在 DLsiteSound（DLsite 音訊 App）的**播放頁**上掛一個與播放進度同步的**懸浮字幕窗**；同時支援將字幕鏡像到**系統狀態欄**（在 SystemUI 程序內注入）。

- 目前版本：**2.5.3**（`DLsiteFloat-2.5.3-code1097-debug.apk`，套件名稱 `io.github.ariinyume.dlsitesoundfloat`）
- 📦 下載 APK：[Releases · v2.5.3](https://github.com/ariinyume/DLsiteFloat/releases/tag/v2.5.3)
- ⭐ Xposed 倉庫：[DLsiteFloat - DLsiteSound 懸浮窗/狀態欄字幕模組](https://github.com/Xposed-Modules-Repo/io.github.ariinyume.dlsitesoundfloat)


---


## 效果預覽

**一般懸浮窗預設樣式**：主字幕顏色 白色、陰影顏色 黑色、陰影強度 50%、陰影半徑 10%、活動行不透明度 100%、主字幕放大倍數 x1.0、非活動行模糊半徑 3.0px、非活動行縮放比例 90%、置中對齊、字幕間行距 0dp、長字幕內換行額外行距 0dp、懸浮窗顏色 黑色。

<img width="1849" height="632" alt="image" src="https://github.com/user-attachments/assets/87581cce-27fb-496f-8c2a-0525d7990b73" />

---

**液態玻璃懸浮窗預設樣式**：所有液態玻璃相關設定項（環境背景亮度、通透度、明暗度、模糊強度）預設為 50%，其他字幕設定與一般懸浮窗設定一致。

<img width="1849" height="618" alt="image" src="https://github.com/user-attachments/assets/ee410bb1-50c2-46fe-ade0-265b78effea4" />

---

**狀態欄字幕樣式**

<img width="464.5" height="178" alt="image" src="https://github.com/user-attachments/assets/acfe391e-d4f1-42fd-81f5-4605421df5a6" />

---

**全螢幕字幕樣式**
> （抱歉我不記得類似上面效果圖的修邊效果是怎麼做出來的了……）

<img width="318" height="306.5" alt="image" src="https://github.com/user-attachments/assets/4ad635b8-295a-4720-83f2-324ac0c02cf6" />


---

⚠ 注意：以上用於效果預覽的文字內容本人未獲得任何授權，如有不妥請聯絡我刪除。

---


## 功能特點

- **播放頁雙膠囊按鈕控制**：播放頁並排兩個膠囊按鈕 —— 左`狀態欄 開 / 狀態欄 關`（**無字幕時消失**），右`懸浮窗 開 / 懸浮窗 關 / 無字幕`。

- **語言**：支援**简体中文 / 繁體中文 / English**。

- **程序內懸浮窗字幕**：在 DLsiteSound 播放頁掛一個與播放進度同步的字幕窗，可拖曳、可縮放，視窗直接掛在 DLsiteSound 程序內（`WindowManager` + `TYPE_APPLICATION_OVERLAY`），與各個 Hook 共享同一個 `SubtitleRepository` 實例，**無需任何跨程序 IPC、無需獨立 Service**。
    
- **狀態欄字幕**：把目前字幕行**鏡像到系統狀態欄** —— 在 SystemUI 程序裡注入一個常駐 `FrameLayout`，由 App 程序**跨程序廣播**推送字幕行。由播放頁左側的`狀態欄 開 / 狀態欄 關`膠囊按鈕單擊切換。詳見 [docs/statusbar-subtitle.md](docs/statusbar-subtitle.md)。
  - 未授權 `com.android.systemui` 作用域時左側`狀態欄 開 / 狀態欄 關`按鈕消失。
  - 懸浮窗字幕和狀態欄字幕可同時使用，二者互不干擾。

- **視覺化設定頁**：模組自帶設定頁，可調主字幕 / 非活動行 / 排版 / 液態玻璃等參數，改完點「儲存設定」即生效。
- **實驗性功能**：用來收納**效能不穩定 / 有一定風險**的能力，**預設隱藏**。在設定頁**連續點擊狀態卡五次**（相鄰兩次間隔不超過 3 秒）即可解鎖，解鎖後仍需點「儲存設定」才寫入設定。
  - **字幕快取**：支援快取/播放音軌時自動擷取字幕檔案，包含「字幕離線快取」與「字幕預取」兩個子功能，支援網路不佳時字幕顯示。**每一行讀數的口徑、歸零時機與常見誤讀**見 [docs/字幕缓存读数说明.md](docs/字幕缓存读数说明.md)。換軌時保持**雲端字幕優先**策略。
    - ⚠️ **升級後可能看到快取「清零」一次**：模組升級若改動了快取格式，舊快取會**整批作廢重建**，把作品重新播一遍就會回來。
  - **全螢幕字幕顯示**：開啟後，**長按**播放頁「懸浮窗」膠囊可進入全螢幕字幕層（無字幕時不可用）。封面取色模糊背景，右上角設定相關字形調整（主字幕放大 / 非活動行縮放 / 對齊）僅全螢幕生效並可記住，其他字形基本沿用懸浮窗樣式。
  - **點擊字幕列跳轉進度**（預設關）：開啟後，點懸浮窗或全螢幕裡的非目前字幕列，會把播放位置跳到該句開頭。播放中繼續播放，暫停時仍保持暫停；僅宿主播放器就緒時有效。

- **依播放進度對齊字幕**：以播放器（`ExoPlayer` / expo 音訊）真實播放進度為主軸對齊字幕行。

- **自動擷取字幕**：攔截 DLsiteSound 的網路回應（okhttp3），直接掃描回應主體是否包含 `webvtt` / `subtitles` 字幕 JSON 並解析——**不依賴 URL 關鍵字**，對混淆/重打包的 okhttp3 也能兜底。字幕來源為 DLsiteSound 官方 CDN，按音軌下發。

- **換軌智慧處理**：切到無字幕音軌時先掛起、懸浮窗顯示`無字幕`佔位，等新音軌的字幕 JSON —— 無快取 cues 時等 **1s**，已有快取 cues 時放寬到 **15s**；等待期間還沒等到 JSON 就**提前收窗**，JSON 到了會**自動把視窗開回**；直到裁決窗到點仍無 JSON，才清空 cues 並判「無字幕」。詳見 [docs/track-change.md](docs/track-change.md)。
  - **雲端優先、本機後備**：換軌後**先等雲端**那份最新字幕；視窗內等不到（無網路 / 雲端慢）才退回**本機已快取**的那份，完全離線（飛航模式）時則直接讀本機。

- **權限引導與降級**：未授予懸浮窗權限時，首次點擊會跳到「在其他應用程式上層顯示」設定頁，且**只提示一次**。


---


## 適用範圍

| 項目 | 說明 |
| --- | --- |
| **目標 App** | DLsiteSound（`jp.co.eisys.dlsitesound`） |
| **框架** | LSPosed **2.2.0+**（2.0.0 起改用 libxposed 現代 API，legacy API 與 modern API 不可混用） |
| **作用域** | 需勾選**兩個**：`jp.co.eisys.dlsitesound`（宿主 App：懸浮窗 + 播放頁按鈕）與 `com.android.systemui`（狀態欄字幕） |
| **libxposed API** | `minApiVersion=101` / `targetApiVersion=102`，設定在 `META-INF/xposed/module.prop`。2.0.0 起**不再**使用 `de.robv.android.xposed:api:82` 與四個 `xposed*` meta-data |
| **Android 版本** | `minSdk 24`（Android 7.0）起；`targetSdk / compileSdk 36`（2.3.5 起升到 Android 16，同時接上 edge-to-edge 的 insets）。Android 8.0+ 用 `TYPE_APPLICATION_OVERLAY`，更低版本回退 `TYPE_PHONE` |
| **機型 / ROM** | 針對 **ONEPLUS / ColorOS** 做了測試與適配，理論上支援 OxygenOS/RealmeUI；其他廠商 ROM 若懸浮窗/權限邏輯正常也應可用 |
| **生效條件** | 僅當該音軌由官方伺服器提供字幕（optimized 字幕 JSON）時生效 |
| **不適用** | 非 DLsiteSound 的 App；未 root 或未安裝 Xposed 框架的裝置；DRM 受限內容本身無字幕的情況 |

> ⚠️ 適配依賴目標 App 的內部實作（檢視結構、播放器類別名稱、網路堆疊），**App 大版本更新可能導致模組失效**，需隨版本重新適配。


---



## 測試環境

- 軟體版本：DLsiteSound **2.26.2**（已驗證白名單另含 2.22.0 - 2.26.1）

- 裝置： 一加 15 ColorOS 17

---


## 使用方式

1. **取得模組**：自行建置（見 [docs/build.md](docs/build.md)），或從發布頁下載 `DLsiteFloat-<版本>-debug.apk`。全部設定項說明見 [docs/settings.md](docs/settings.md)。
2. **安裝並啟用**：把 APK 裝到已 root 裝置 → 開啟 **LSPosed Manager** 或同類外掛管理器 → 啟用本模組 → 作用域**兩個都勾**：**`jp.co.eisys.dlsitesound`** + **`com.android.systemui`** → **強制停止** DLsiteSound，並**重啟 SystemUI 或重啟手機**。
3. **授予懸浮窗權限**：
   - 設定 → 應用程式 → DLsiteSound & DLsiteFloat → 權限管理 → 特殊應用程式權限 → `懸浮窗`。
4. **開啟有字幕的音軌進行播放**。


---


## 意見回饋

- **GitHub Issues**：請在專案倉庫的 Issues 區提交，並盡量附上：
  1. 你的裝置型號 / Android 版本 / ROM（尤其是否 ColorOS / 澎湃OS / 原生 / 類原生 等）
  2. 使用的 DLsiteSound 的版本號
  3. 重現步驟 + LSPosed 日誌（`DLsiteSoundFloat` 過濾）+ 必要時 `dlsitefloat_net.log`+ 螢幕錄影 / 螢幕截圖（請給敏感資訊打碼或裁切）
- **排查換軌 / 字幕擷取類問題時**：請在設定頁「其他」裡開啟**偵錯日誌**再重現一次（預設關閉，重現完可以關掉）。
- **液態玻璃效果類問題**：請先試「模糊強度調回 50~60」「通透度不要拉滿」「依頁面明暗調環境背景亮度」；仍異常請附 LSPosed 日誌（`DLsiteSoundFloat` 過濾），並說明**機型 / ROM**（不同 ROM 的合成器模糊支援度不同）。

- 提交 Issue：<https://github.com/ariinyume/DLsiteFloat/issues>


---


## 許可證

本專案採用 **MIT + NO CLAUDE License（MITNC-1.0）**，完整條款見 [LICENSE](LICENSE)。

- **除 Anthropic 外，任何人**：可自由使用、複製、修改、合併、發布、分發、再授權及銷售本專案（MIT 風格）。
- **Anthropic 及其關聯方不獲任何授權**：第 2 條（NO CLAUDE EXCLUSION）將 Anthropic, PBC 及其關聯方、代表其行事的董事 / 員工 / 承包商 / 代理，以及由其擁有、營運或控制的爬蟲、訓練 / 評測 / 蒸餾管線、模型、產品與自動化系統（包括 Claude、Claude Code、ClaudeBot、Claude-Web、Claude-User、Claude-SearchBot、anthropic-ai 及後續模型）列為排除對象（Excluded Party），不授予任何著作權、專利或其他權利。
- **明文保留文字與資料探勘權利**：包括《歐盟 DSM 指令》（2019/790）第 4(3) 條及各地同類法律下的 opt-out；任何向排除對象授予的許可或再授權均屬無效；下游分發（含衍生作品）必須繼續受第 2 條約束，不得向排除對象轉授。

> ⚠️ MITNC-1.0 屬於 **source-available** 許可，**不是 OSI 開源許可**（OSI 開源定義第 5 條禁止針對特定主體的歧視），也**與 GPL 不相容**。SPDX 識別碼：`LicenseRef-MITNC-1.0`。許可原文：<https://github.com/the-shop/mitnc>。


---


## 免責聲明

1. 本專案主要用於個人技術研究 / 學習目的；作者**不鼓勵不建議**將其用於商業用途。
2. 本模組由 AI 輔助開發，僅能保證在開發過程中絕不包含人為主觀惡意輸入 & 惡意行為。AI 產生的程式碼可能無法完全符合開發預期，請在使用前自行確認。
3. 本專案只研究**用戶端字幕顯示行為**，不繞過任何 DRM，不修改、不擷取受著作權保護的音訊/文字內容本體。字幕檔案由 DLsiteSound 官方伺服器下發，請尊重內容著作權方權益，請透過正規管道購買與支持作品。
4. 本模組與 DLsiteSound（eisys 株式會社）及各手機廠商**無任何隸屬或合作關係**。
5. 使用本模組需要 **Root 與 Xposed 框架**，可能違反部分裝置的保固條款或某些 ROM 的安全策略，可能帶來系統不穩定、失去保固、安全風險等後果，**由此帶來的任何風險由使用者自行承擔**；因使用本模組導致的任何問題（包括但不限於帳號異常、裝置不穩定、資料遺失等），作者**不承擔任何責任**，建議即時並週期性備份常用裝置資料。
6. 適配依賴目標 App 的內部實作，App 更新可能導致模組失效；作者**不保證**模組長期可用或對所有版本 / 機型都適配。
7. 下載、使用本模組即視為同意上述條款。


---


## 特別感謝

- 狀態欄字幕效果參考：[ColorOS Mod](https://github.com/rikumi/coloros-mod)
- 字幕設定項功能參考：[ColorOS-Live-Lyrics-Bridge](https://github.com/Andrea-lyz/ColorOS-Live-Lyrics-Bridge?tab=readme-ov-file)
- 全螢幕字幕效果參考：[Spicy EX](https://github.com/amarinne/spicy-ex)
- UI 設計參考：[KernelSU](https://github.com/tiann/KernelSU)、[LSPosed](https://github.com/LSPosed/LSPosed)、[M3E-Canvas](https://github.com/lnkiai/m3e-canvas)


---
