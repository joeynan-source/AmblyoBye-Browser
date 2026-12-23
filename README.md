# AmblyoBye Browser (Meta Quest 弱視訓練 VR 瀏覽器)

本專案受開源弱視訓練專案 alexmuraru27/AmblyoBye（作者 @alexmuraru27）啟發並延伸實作，將雙眼分視動態遮罩訓練結合原生 VR 網頁瀏覽器，可直接觀看 YouTube、Bilibili、巴哈姆特動畫瘋等網路影片並同步進行弱視訓練。
Inspired by and built upon the dichoptic amblyopia therapy concepts of alexmuraru27/AmblyoBye by @alexmuraru27. Full credit and gratitude to the original author.

## 主要功能

1. **VR 網頁瀏覽器**
   - 支援 YouTube、Bilibili、巴哈姆特動畫瘋、Google 等網頁與 HTML5 全螢幕影片播放。
   - 內建常用影音一鍵書籤、網址列、虛擬鍵盤、電腦版／行動版切換。
   - 雙手 Quest Touch 控制器雷射指標點擊、拖曳，指向影片畫面推動搖桿可捲動網頁。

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

1. 使用 **SideQuest** 直接拖曳安裝編譯好的 `AmblyoByeBrowser-v1.0.0.apk`。
2. 或接上 USB 線後在終端機執行：
   ```powershell
   D:\Android\sdk\platform-tools\adb.exe install -r AmblyoByeBrowser-v1.0.0.apk
   ```
3. 安裝後，在 Quest 頭顯內的 **應用程式庫 → 未知來源 (Unknown Sources)** 找到 **AmblyoBye Browser** 啟動即可。
