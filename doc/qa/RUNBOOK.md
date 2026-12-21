# FgoGotran Android 全量 QA

說「跑 QA」或 `run app qa`，執行一次下列指令。省略 `-Run` 只預覽計畫。

```powershell
.\scripts\run-app-qa.ps1 -Run
```

每輪只跑一套 Full。PC 負責離線建置、JVM 補充測試、Lint、資料核對與產生報告。Android Studio Emulator 執行 Android 測試及真實遊戲圖庫。沒有 quick 或 release 模式。正式 App 修正、核准基準、線上翻譯測試與發布各自需要授權。

## 環境與隔離

- Windows、Android Studio JBR、Android SDK platform 34、platform-tools、emulator、cmdline-tools/latest、`system-images;android-35;google_apis_playstore_tablet;x86_64` 和硬體加速。SDK 依序讀取 ANDROID_HOME、ANDROID_SDK_ROOT、%LOCALAPPDATA%\Android\Sdk。事先備妥 Gradle、Robolectric 本機快取、Python、Pillow 和 NumPy。QA 不下載依賴。
- 使用 `build/qa-avd/FgoGotran_QA_35.avd`，連線埠 5584，4 核、4096 MB、420 dpi。首次會建立。每項 adb 操作鎖定該模擬器並核對名稱及完整路徑。若其他裝置佔用、映像不符或仍有網路，停止裝置操作。已啟動的專用 AVD 保持開機，本輪自行啟動的會關閉。請勿在此 AVD 存放私人資料或安裝正式 App。一次只執行一輪。
- `-PfgoAndroidQa=true` 啟用獨立 Debug 產物、`com.fgogotran.qa`、測試 APK 和 `com.fgogotran.replay`。只在專用 AVD 設定飛航模式、旋轉、動畫、懸浮與無障礙權限，每階段清除 QA App 資料並安裝本機詞庫及翻譯資源。測試 APK 不得具有 INTERNET 權限。不讀金鑰、不啟動 FGO、不連線至模型或 CDN。
- 原圖、含原圖的重播 APK、測試資料與報告均只留在本機。請勿上傳。一般建置不納入 QA 來源或圖庫。

## 新增回歸畫面

圖庫位於專案根目錄 `real_fgo_screens/`，已受 Git 忽略。新 checkout 須另行還原。要新增失敗案例，將原圖放入 `inbox/`，要求 Agent 整理標註，核對後再收錄。

1. 只將無翻譯覆蓋的遊戲原圖放到 `inbox/`。每輪只掃 inbox 和既有清單。`scripts/qa/screen_library.py --discover` 是另行要求的素材盤點，會搜尋 Downloads 內符合 FateGO 命名的截圖及錄影，以及專案 video/ 內的 MP4。影片只記錄參照。相簿截圖及其他檔名的原圖請放入 inbox/。
2. 以 SHA-256 完整去重，相似群組只協助目視檢查。新素材只有 review 狀態，絕不能自行推斷正確答案。已被 FgoGotran 改寫的對話、姓名、選項、LOG、局部翻譯、標線或來源不明者一律不入測。未遮文字的懸浮鍵可以保留。
3. 人工核對 `cases/index.json`，以穩定 ID、原圖 SHA、`source=native-game`、預期按鈕數及可選的姓名框與菱形標籤建案。在 `cases/required.json` 登記 ID 和 SHA。範圍 `choice-count` 只能用於無選項的對照畫面。對話與選項一律使用 `annotated`。範圍 `annotated` 另需 regions 陣列，每區含 id、box、逐字 text、lines 的文字及位置、三語 translations。box 使用原圖像素的左上右下、右下不含。固定譯文是排版素材，不代表正式譯名或線上品質。
4. `sequences/index.json` 按時間列出 ID、SHA 和每格位置。各組使用相同解析度、互不重複的圖片。播放器收到整串索引後由模擬器點按換圖，每格重新核對擷取像素及選項框。
5. `REG-023` 和 `REG-023-GALLERY` 要找出同一長句的兩個選項。`REG-024` 和 `REG-024-B` 的首句兩側有長橫線，同樣必須偵測兩個按鈕。不能把模型讀出兩行當成按鈕偵測成功。對話完成判定同時記錄嚴格菱形及 `diamondEvidence`。僅有備援證據時，以同張圖重播三次，須經 App 穩定性及 OCR 檢查得出 `Waiting → Waiting → Ready` 才通過。

## 判讀結果

先開 `build/qa/<版本>-<短SHA>-full-<UTC>/index.html` 看原圖、Android 實際合成畫面、各語言與字級變體、辨識差異及失敗 ID。`REPORT.md` 有各階段與 Lint 明細，`checks.tsv` 對應 JVM 案例，`results.json` 保存完整判定。缺資料、漏測或環境失敗不可判定通過。

- **Functional** 檢查選項數量、順序與座標、對話、姓名框、菱形、必要文字、Android UI 與 JVM 測試、實際合成顯示、渲染文字完整性、字體、顏色、字級及範圍。日文修正、標點等價與輕微假名差異另列。結束碼 0 為功能通過，1 為 NO-GO，2 為 HOLD 或執行未完成。
- 局部假名誤讀只列 WARN 的條件為字數相同、同一類假名替換、所在行至少四字、每八個日文字容許一處且每區最多兩處。姓名不套用。選項若辨識成另一條已標註答案仍失敗。這是完整性檢查，無法判斷語意。
- 僅限已核對 SHA-256 的 NEG-209 跳過確認視窗。AUTO 或半自動在嚴格菱形可見時只讀出背景對話與可選姓名，記為場景 WARN，Functional 可通過，Strict 仍失敗。必須維持零個劇情選項。誤報選項、菱形證據不一致或其他對照圖誤判仍為 FAIL。
- JVM 必測清單同時盤點 `app/src/test/java` 和 `app/src/testDebug/java`，逐項對照 `:app:testDebugUnitTest` 的結果。缺漏或額外項目都會阻止通過。
- **Strict** 另要求各模式 OCR 原始與修正後的正文逐字一致、無警告，及核准的全部原生 PNG 像素吻合。缺少 Android 基準時標示待審。舊 PC 圖不會成為 Android 基準。新候選圖在本輪 `screens/renders/`，每張對應 `screens/results.json` 的 ID 和 variant。只有收到批准才可另行存入 `real_fgo_screens/baselines/android/<ID>/<variant>.png` 並用 `screen_typography.py <本輪screens路徑> --native` 核對索引。該工具只在已批准的圖逐張匹配且索引尚不存在時建立 `cases/typography-android.json`。
- **Build / Lint** 獨立列示。建置失敗或 Lint 未正常執行會阻止功能通過。Lint 成功執行時依當輪 XML 另判，必須報告所有錯誤。
- **涵蓋邊界** 包括設定、LOG、章節目錄、詞庫、快取、字幕與語音的離線流程。目錄使用本機回覆。測試以實際 Accessibility 擷取 JP 畫面，暫停自動輪詢，逐次呼叫正式 App 三種模式的掃描方法。手動模式以辨識所得區域和固定繁中譯文實際上屏，另用標註獨立驗證多語渲染。靜態圖重試與播放器換圖無法驗證真實遊戲動畫、轉場延遲、懸浮觸控轉送、真機相容性、即時收音、雲端語音或翻譯品質。

## Lint 例外

僅 Full QA 採用 [FULL_LINT_EXCEPTIONS](../../scripts/qa/app_qa.py) 中於 `62da862` 核對的四處 Error。每處限一次。行號只用來定位本輪原始碼，增刪前面的行不影響判定。規則、專案相對路徑、欄位、報告與原始碼中的程式碼，以及所在類別與函式宣告都必須吻合。類別宣告本身的例外只限檔案頂層。

找不到原始碼、宣告或程式碼改變、同一例外重複出現、單筆含多個位置、新錯誤或嚴重性升為 Fatal 都會攔截。已知例外仍列出本輪實際行號。新增例外須經人工核對與批准，修正後移除相應條目。

| 規則 | 核對位置 |
|---|---|
| WrongCall | `DialoguePlaybackView.drawBaseContent` 內的 `super.onDraw(canvas)` |
| WrongConstant | `DialogueSubtitleOverlay.CaptionView.buildLayout` 內的 `.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)` |
| AppCompatCustomView | `DialoguePlaybackView` 繼承 `ImageView`、`RubyTextView` 繼承 `TextView` 的兩處類別宣告 |

## 維護

修改測試後可用 `python -B -X utf8 -m unittest discover -s scripts/qa -p "test_*.py"` 驗證工具。Android 測試方法會自動盤點，新增 JVM 場景時同步更新 HOST_CASES.tsv。只讀舊結果直接開啟報告。需要從既有快照重建報告時執行 `.\scripts\run-app-qa.ps1 -Mode report -RunDir $existingRunDirectory -Run`，不連線裝置。舊版報告保留原判定規則。
