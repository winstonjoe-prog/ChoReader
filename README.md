# 卓閱 · ChoReader

專為彩色／黑白電子紙閱讀器（Android 8–15，零 Google Play 相依、單一純 Java 通用 APK，僅約 545 KB）打造的極致省電離線電子書閱讀器。

> **目前穩定版：`v1.3.4`**（`com.momobook.inkread`，`versionCode: 44`）  
> 可直接於本倉庫右側 **Releases** 下載簽章好的 `ChoReader-v1.3.4.apk`。

---

## 主要特色

### 1. 多格式純 Java 原生離線解析
- **EPUB 2 / 3**：支援流式文字排版、內嵌插圖、固定版面（漫畫／圖文）、多層目錄、書內超連結與註解。
- **Kindle AZW3 (KF8) & MOBI (MOBI6 / PalmDOC / 複合檔)**：內建自研純 Java 解析引擎（無需轉檔），支援無 DRM 檔案的 LZ77 & HUFF/CDIC 解壓、EXTH 書目與封面縮圖、FDST 樣式、SKEL/FRAG 章節重組、NCX 目錄、圖片按需延遲載入，以及 `kindle:pos`／`filepos` 書內註解定位。
- **純文字 TXT**：自動偵測 UTF-8 / UTF-16 / GB18030 / Big5 編碼，智慧辨識章節標題與自動分段。

### 2. 為電子紙優化的閱讀與排版體驗
- **精準直排（由右至左）＆ 橫排分頁**：翻頁無橫排閃爍、支援系統自動旋轉即時重排，並針對注音字型與特殊直排字型提供自動 `vhea/vmtx` 修復與左右邊界防切字保護。
- **單頁 5 列精簡排版面板**：字級、粗體、行距、字距、段距、句首縮排（0 / 1 / 2 字）、邊距、覆寫 CSS、自訂 `/Fonts` 字型。
- **離線簡轉繁（每本書各自記憶）**：內建 OpenCC 兩階段 `s2tw` 繁體詞庫（支援台灣引號 `「」`/`『』`），新書預設保留原書字體，僅針對開啟轉換的書獨立記憶。
- **原生註解彈窗與全螢幕看圖**：點擊書內註解圖示直接彈出高對比註解視窗（附「跳轉至該處」）；點擊插圖進入全螢幕純白頂列檢視器，支援雙指縮放且完全不遮擋畫面。
- **高對比連續拖拉進度條與置中提示**：44dp 加大觸控進度軌支援章內秒切與跨章跳轉；翻至首／末頁於畫面正中央顯示高對比中英並列大字提示（`已到達全書最末頁 · End of Book`）。

### 3. 極致省電與極簡書櫃
- **零網路權限、零 `WAKE_LOCK`**：阻擋所有非本地外部連線、全域停用 CSS 動畫與過渡效果、切至背景自動凍結 WebView 計時器。
- **手動匯入書櫃**：不主動掃描整個裝置、保持書櫃清爽，支援多選匯入與檔案總管直接開啟，提供書格／列表切換、閱讀進度條與百分比顯示、書籤與全書關鍵字搜尋。

---

## 專案結構

```text
├── AndroidManifest.xml             # 套件設定、檔案關聯與極簡權限（無網路/無喚醒）
├── build_choreader.ps1             # 無 Gradle 一鍵編譯、對齊、簽章與驗證腳本
├── keystore.properties.example     # 本機簽章金鑰設定範本（請勿提交真實 .jks）
├── CHANGELOG.md                    # 版本更新紀錄
├── LICENSE                         # MIT 授權與 OpenCC Apache-2.0 聲明
├── res/
│   ├── mipmap-xxhdpi & xxxhdpi/    # 白底金裝 × 寶藍書籤線裝書圖示
│   ├── raw/opencc_*.txt            # 離線 OpenCC 簡轉繁詞庫（Apache-2.0）
│   └── values*/strings.xml         # 多語系名稱（卓閱 / ChoReader）
└── src/com/momobook/inkread/
    ├── ShelfActivity.java          # 書櫃介面、手動匯入與書目管理
    ├── ReaderActivity.java         # 主閱讀引擎（直橫排分頁、排版、註解、進度條）
    ├── EpubBook.java               # EPUB / TXT 解析與統一電子書抽象層
    ├── MobiAzw3Parser.java         # 純 Java 離線 AZW3 (KF8) / MOBI 解析引擎
    ├── S2TConverter.java           # 離線兩階段 OpenCC 簡轉繁轉換器
    ├── FontSanitizer.java          # 直排字型 vhea/vmtx 自動修復器
    ├── BookStore.java              # 書櫃快取、進度、書籤與單書設定儲存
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
