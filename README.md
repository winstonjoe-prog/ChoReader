# 卓閱 · ChoReader

專為彩色／黑白電子紙閱讀器（Android 8–15，零 Google Play 相依、單一純 Java 通用 APK，僅約 554 KB）打造的極致省電離線電子書與漫畫閱讀器。

> **目前穩定版：`v1.3.10`**（`com.momobook.inkread`，`versionCode: 50`）  
> 可直接於本倉庫右側 **[Releases](https://github.com/winstonjoe-prog/ChoReader/releases/tag/v1.3.10)** 下載簽章好的 `ChoReader-v1.3.10.apk`。

---

## 實機功能截圖（momoBOOK 7 吋彩色電子紙實拍）

| 書櫃與閱讀進度 | 繁中直排＋離線簡轉繁＋原生註解彈窗 | 單頁 5 列排版設定＋高對比連續進度條 |
| :---: | :---: | :---: |
| ![書櫃畫面](docs/screenshots/01_shelf.jpg) | ![直排與註解彈窗](docs/screenshots/02_vertical_footnote.jpg) | ![排版面板與進度條](docs/screenshots/03_settings_seekbar.jpg) |

---

## 主要特色

### 1. 多格式純 Java 原生離線解析
- **EPUB 2 / 3**：支援流式文字排版、內嵌插圖、固定版面（漫畫／圖文）、多層目錄、書內超連結與註解。
- **Kindle AZW3 (KF8) & MOBI (MOBI6 / PalmDOC / 複合檔)**：內建自研純 Java 解析引擎（無需轉檔），支援無 DRM 檔案的 LZ77 & HUFF/CDIC 解壓、EXTH 書目與封面縮圖、FDST 樣式、SKEL/FRAG 章節重組、NCX 目錄、圖片按需延遲載入，以及 `kindle:pos`／`filepos` 書內註解定位。
- **純文字 TXT 與 ZIP 內 TXT 免解壓直讀**：自動偵測 UTF-8 / UTF-16 / GB18030 / Big5 檔名與內文編碼，直接串流讀取 `.zip` 壓縮檔內的文字檔（自動過濾 `< 1 KB` 廣告／說明檔、自然卷數排序合卷與智慧分章，零磁碟解壓暫存）。
- **CBZ 與圖片 ZIP 漫畫串流直讀**：按需串流載入漫畫圖檔，自然頁碼排序、多分話資料夾自動生成目錄、第 1 頁自動做封面，免解壓、省空間。

### 2. 為電子紙優化的文字排版與漫畫引擎
- **精準直排（由右至左）＆ 橫排分頁**：橫直排字級一致、翻頁無橫排閃爍、長分隔線防跨頁溢出、支援系統自動旋轉即時重排，並針對注音字型與特殊直排字型提供自動 `vhea/vmtx` 修復與左右邊界防切字保護。
- **漫畫專屬動態「橫頁切割」與「翻頁方向」**：統一支援 **CBZ、圖片 ZIP、固定版面漫畫 EPUB / AZW3 / MOBI**；可一鍵循環切換 **`橫頁切割：自動(1.2)` / `寬鬆(1.05)` / `關閉`**（無損將橫幅跨頁切為直幅半頁閱讀，頁尾標示 `（右半）`/`（左半）`，雙擊仍可放大看完整原跨頁），以及 **`翻頁：日漫(右→左)` ↔ `美漫(左→右)`**。
- **單頁 5 列精簡排版面板**：字級、粗體、行距、字距、段距、句首縮排（0 / 1 / 2 字）、邊距、覆寫 CSS、自訂 `/Fonts` 字型。
- **離線簡轉繁（每本書各自記憶）**：內建 OpenCC 兩階段 `s2tw` 繁體詞庫（支援台灣引號 `「」`/`『』`），新書預設保留原書字體，僅針對開啟轉換的書獨立記憶。
- **原生註解彈窗與全螢幕看圖**：點擊書內註解圖示直接彈出高對比註解視窗（附「跳轉至該處」）；點擊插圖進入全螢幕純白頂列檢視器，支援雙指縮放且完全不遮擋畫面。
- **高對比連續拖拉進度條與置中提示**：44dp 加大觸控進度軌支援章內秒切與跨章跳轉；翻至首／末頁於畫面正中央顯示高對比中英並列大字提示（`已到達全書最末頁 · End of Book`）。

### 3. 極致省電與極簡書櫃
- **零網路權限、零 `WAKE_LOCK`、零背景排程**：阻擋所有非本地外部連線、全域停用 CSS 動畫與過渡效果、切至背景自動凍結 WebView 計時器；實機量測靜止閱讀 CPU **0.0%**、閒置刷新 **0 次**。
- **手動匯入書櫃**：不主動掃描整個裝置、保持書櫃清爽，支援多選匯入與檔案總管直接開啟，提供書格／列表切換、閱讀進度條與百分比顯示、書籤與全書關鍵字搜尋。

---

## 使用限制與注意事項

安裝與使用前，請留意以下刻意設計或技術限制：

1. **僅支援無 DRM 加密之電子書**
   - 受 Amazon DRM 加密保護的 `.azw3` / `.mobi`，或受 Adobe DRM / 各書店專屬加密的 `.epub` 無法直接開啟（匯入或開啟時會顯示提示，不會閃退）。
2. **系統與 WebView 版本需求**
   - 需 **Android 8.0（API 26）以上**。
   - 本 App 使用系統內建 `Android System WebView` 進行直橫排分頁與字型渲染；若裝置出廠 WebView 版本過舊（例如早於 Chromium 90），建議先更新系統 WebView 以獲得最精準的繁中直排與效能體驗。
3. **本穩定版（`v1.3.10`）支援與未支援格式**
   - **支援**：`.epub`、`.azw3`、`.mobi`、`.azw`、`.kf8`、`.prc`、`.cbz`、`.txt`、`.zip`（內含 TXT 或漫畫圖片，未設密碼）。
   - **不支援**：PDF、DJVU、DOCX、Kindle KFX，以及 `.cbr` / `.rar` / `.7z` 壓縮檔與加密 ZIP。
4. **純粹離線閱讀定位（無雲端／筆記功能）**
   - 為維持「零網路權限、極致省電、約 554 KB 超輕量」，刻意**不包含**雲端書庫同步、螢光筆劃線、手寫批註、語音朗讀（TTS）、網路書城與內建字典下載。
5. **手動匯入書櫃與檔案位置**
   - 書櫃**不會自動掃描全機資料夾**，請點擊右上角 **「＋ 匯入書籍」** 挑選，或直接從檔案總管點選檔案以「卓閱」開啟。
   - 透過「＋ 匯入書籍」匯入的書籍會複製一份到 App 內部空間；日後長按「從書櫃移除」只會刪除 App 內部複本，**不會刪除您原本資料夾內的檔案**。
6. **離線簡轉繁準確度說明**
   - 採用完全離線的 OpenCC `s2tw` 兩階段詞庫轉換（免聯網、不耗電），常見詞彙與台灣引號轉換準確，但極少數高度仰賴上下文語意的「一簡對多繁」字詞（如冷僻專有名詞或特殊語境）仍可能與原意略有差異。
7. **閱讀底色與固定版面說明**
   - 閱讀底色固定為**純白底黑字**，建議直接搭配電子紙裝置的系統冷／暖前光燈調節色溫（最省電且無灰階殘影）。
   - **固定版面漫畫／圖文書**自動以原比例滿版呈現（提供橫頁切割與日／美漫翻頁方向切換），不套用字級、行距、簡轉繁等流式文字排版設定。
8. **自訂字型掃描路徑**
   - 僅自動讀取內部儲存空間的 `/Fonts`、`/fonts` 或 `/Documents/Fonts` 目錄下的 `.ttf` / `.otf` / `.ttc` 字型檔。

---

## 專案結構

```text
├── AndroidManifest.xml             # 套件設定、檔案關聯與極簡權限（無網路/無喚醒）
├── build_choreader.ps1             # 無 Gradle 一鍵編譯、對齊、簽章與驗證腳本
├── keystore.properties.example     # 本機簽章金鑰設定範本（請勿提交真實 .jks）
├── CHANGELOG.md                    # 版本更新紀錄
├── LICENSE                         # MIT 授權與 OpenCC Apache-2.0 聲明
├── docs/screenshots/               # momoBOOK 實機功能截圖
├── res/
│   ├── mipmap-xxhdpi & xxxhdpi/    # 白底金裝 × 寶藍書籤線裝書圖示
│   ├── raw/opencc_*.txt            # 離線 OpenCC 簡轉繁詞庫（Apache-2.0）
│   └── values*/strings.xml         # 多語系名稱（卓閱 / ChoReader）
└── src/com/momobook/inkread/
    ├── ShelfActivity.java          # 書櫃介面、手動匯入與書目管理
    ├── ReaderActivity.java         # 主閱讀引擎（直橫排分頁、漫畫橫頁切割、註解、進度條）
    ├── EpubBook.java               # EPUB / TXT / ZIP / CBZ 串流解析與統一電子書抽象層
    ├── MobiAzw3Parser.java         # 純 Java 離線 AZW3 (KF8) / MOBI 解析引擎
    ├── S2TConverter.java           # 離線兩階段 OpenCC 簡轉繁轉換器
    ├── FontSanitizer.java          # 直排字型 vhea/vmtx 自動修復器
    ├── BookStore.java              # 書櫃快取、進度、書籤與單書／漫畫設定儲存
    └── ImageViewerActivity.java    # 全螢幕插圖雙指縮放檢視器
```

---

## 自行編譯方式（Windows PowerShell，免 Gradle）

需求：JDK 17（或 JDK 11+）與 Android SDK Build-Tools（`aapt2`、`d8`、`zipalign`、`apksigner`）及 `android.jar`（API 29+）。

1. 產生您自己的本機簽章金鑰（或使用既有 `.jks`）：
   ```powershell
   keytool -genkeypair -v -keystore choreader_release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias choreader
   ```
2. 複製 `keystore.properties.example` 為 `keystore.properties` 並填入您的金鑰路徑與密碼（此檔已加入 `.gitignore`，不會被提交）。
3. 執行編譯腳本：
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\build_choreader.ps1 `
     -JdkBin "<path-to-jdk>\bin" `
     -BuildTools "<path-to-android-sdk>\build-tools\34.0.0" `
     -AndroidJar "<path-to-android-sdk>\platforms\android-30\android.jar"
   ```

---

## 授權條款

本專案原始碼採用 **MIT License** 釋出；內含之 OpenCC 簡轉繁詞庫依原專案採用 **Apache License 2.0**。
