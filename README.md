# AmblyoBye Browser (Meta Quest 弱視訓練 VR 瀏覽器)

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Version](https://img.shields.io/badge/version-1.0.2-green.svg)](https://github.com/joeynan-source/AmblyoBye-Browser/releases)
[![Platform](https://img.shields.io/badge/Meta_Quest-2%20%7C%203%20%7C%203S-purple.svg)](https://github.com/joeynan-source/AmblyoBye-Browser/releases)

> **致謝與獨立開發聲明 / Acknowledgements & Independence Notice**  
> 本專案為**獨立從零開發**的開源專案，採用原生 Android（Kotlin / C++ OpenXR / Chromium WebView）全新撰寫，**未複製或包含任何原專案的程式碼與素材**。本專案的雙眼分視動態遮罩概念受公開臨床研究與開源專案 **[AmblyoBye](https://github.com/alexmuraru27/AmblyoBye)**（作者：**[@alexmuraru27](https://github.com/alexmuraru27)**）啟發；特此致敬並感謝原作者對弱視訓練開源社群的貢獻。本專案與原專案無官方隸屬或授權關係。  
>
> *This is an independent, unofficial open-source project written entirely from scratch using native Android (Kotlin, C++ OpenXR, and Chromium WebView). It contains no source code or assets from the original AmblyoBye repository and is not affiliated with or endorsed by its author. The dichoptic dynamic blob-mask concept is inspired by published clinical research and the open-source project **[AmblyoBye](https://github.com/alexmuraru27/AmblyoBye)** by **[@alexmuraru27](https://github.com/alexmuraru27)**, to whom we express our sincere gratitude for inspiring this work.*

---

## 專案簡介

**AmblyoBye Browser** 是專為 **Meta Quest 2 / 3 / 3S** 打造的原生 Android + OpenXR + Chromium WebView 獨立 VR 瀏覽器，讓使用者能直接觀看 **YouTube、Bilibili、巴哈姆特動畫瘋**等網路影片，同時進行雙眼分視（Dichoptic）弱視訓練。

## 主要功能

1. **VR 網頁瀏覽器**
   - 支援 YouTube、Bilibili、巴哈姆特動畫瘋、Google 等網頁與 HTML5 全螢幕影片播放。
   - **支援 1080p / 2K / 4K 畫質即時切換**（控制面板一鍵切換並自動記憶，同步套用 OpenXR 單眼超採樣與 4-tap RGSS 抗鋸齒降採樣著色器，兼顧 Quest 2 省電流暢與 Quest 3 4K 清晰體驗）。
   - 內建常用影音一鍵書籤、網址列、**離線繁體中文大千注音虛擬鍵盤**（含組字預覽、候選字詞翻頁、聯想詞推薦，並支援一鍵切換注音／英文／數字與中文標點符號模式；點選網頁搜尋框會自動彈出並切換為「網頁搜尋欄」輸入模式）、電腦版／行動版切換。
   - 雙手 Quest Touch 控制器雷射指標點擊與拖曳，指向影片畫面推動搖桿可捲動網頁。

2. **AmblyoBye 雙眼分視弱視訓練引擎**
   - **互補動態斑塊遮罩（Complementary Gradient Noise Blob Mask）**：在左眼與右眼分別顯示互補的動態斑塊遮罩，強迫大腦同時整合雙眼視覺訊號。
   - **即時調整參數（自動儲存）**：
     - 訓練開關（開啟／暫停）
     - 雙眼權重 `Eye Bias`（`0.00 ~ 1.00`，內建左眼弱視 / 雙眼平衡 / 右眼弱視快捷預設）
     - 斑塊密度 `Blob Scale`（`0.5 ~ 6.0`）
     - 遮罩灰階色 `Blob Gray`（`0 ~ 255`）
     - 斑塊變換間隔 `Blob Timer`（`1 ~ 30 秒`）
     - 斑塊邊緣柔化 `Soft Edge`（`0.00 ~ 0.15`）
     - 劇院螢幕寬度 `Screen Size`（`1.5m ~ 4.0m`）
   - **獨立雙眼清晰控制面板**：控制面板位於螢幕下方且不套用遮罩，調整參數與瀏覽書籤時雙眼皆清晰易讀。

## 控制器操作方式

| 按鍵 | 功能 |
|------|------|
| **板機鍵 (Trigger)** | 雷射點擊網頁、播放影片、拖曳訓練參數滑桿、輸入虛擬鍵盤 |
| **搖桿推拉 (Thumbstick)** | 指向網頁螢幕時上下左右捲動頁面 |
| **按壓左/右搖桿 或 B / Y 鍵** | 顯示 / 隱藏下方控制面板 |
| **A 鍵** | 將劇院螢幕重新置中到目前視線前方 |

## 安裝至 Meta Quest

前往本專案的 **Releases** 頁面下載最新版 `AmblyoByeBrowser-v1.0.2.apk`。
安裝至 Meta Quest

1. 接上 USB 線後，安裝Sidequest，使用 SideQuest 直接拖曳安裝編譯好的 AmblyoByeBrowser-v1.0.2.apk。
2. 或是接上 USB 線後，安裝Windows 版 SDK Platform-Tools，將AmblyoByeBrowser-v1.0.2.apk檔案放進platform-tools-latest-windows\platform-tools資料夾，在終端機執行：adb install -r AmblyoByeBrowser-v1.0.2.apk
3. 安裝後，在 Quest 頭顯內的 **應用程式庫 → 未知來源 (Unknown Sources)** 找到 **AmblyoBye Browser** 啟動即可。
---

## 引用與參考文獻 / References & Credits

- **原開源專案 Original Project**: [alexmuraru27/AmblyoBye](https://github.com/alexmuraru27/AmblyoBye)
- **相關臨床研究 Research Papers**（同原專案引用）:
  - Sauvan, L., Stolowy, N., Denis, D., Matonti, F., Chavane, F., Hess, R. F., & Reynaud, A. (2019). *Contribution of Short-Time Occlusion of the Amblyopic Eye to a Passive Dichoptic Video Treatment for Amblyopia beyond the Critical Period*. Neural Plasticity, 2019. [DOI: 10.1155/2019/6208414](https://doi.org/10.1155/2019/6208414)
  - S. Boniquet-Sanchez, N. Sabater-Cruz (2019). *Current Management of Amblyopia with New Technologies for Binocular Treatment*. [DOI: 10.3390/vision5020031](https://doi.org/10.3390/vision5020031)
  - C. Lunghi, M. Berchicci, M. Concetta Morrone, F. Di Russo (2015). *Short-term monocular deprivation alters early components of visual evoked potentials*. [DOI: 10.1113/JP270950](https://doi.org/10.1113/JP270950)

## ⚠️ 免責聲明 / Disclaimer

本軟體僅供輔助訓練與技術研究用途，**不能取代專業眼科醫師的診斷與治療建議**。若您同時有斜視（Strabismus）或其他眼疾，雙眼訓練可能引起複視（Diplopia）等不適，使用前請務必諮詢合格眼科專業人員。

*This software is intended for educational and auxiliary use under the guidance of a qualified eye care professional. It is not a substitute for professional medical advice, diagnosis, or treatment.*

## 📄 授權條款 / License

本專案為獨立開發的非官方延伸專案，採 **Apache License 2.0** 授權，詳見 [LICENSE](LICENSE)。  
Copyright 2026 `joeynan@gmail.com`
