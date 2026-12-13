# FgoGotran Android 發版前 QA 操作手冊

這是手動啟動的 Android 驗收流程。適用於 Codex、DeepSeek Harness 或直接使用 PowerShell 的測試人員。開始前讀取目前的 `AGENTS.md`，並確認 HEAD、工作目錄、版本和授權。本機有 `.agents/app-qa-manager.md` 時依該文件分工。只有本手冊的 checkout 也能操作。

## 選擇範圍

| 聊天指令 | 自動工作 | 由測試人員或 Agent 完成 |
|---|---|---|
| `run app qa quick` | 受影響範圍的 JVM 測試，預設 core | 從改動選區域，對照原始問題和一個正常案例 |
| `run app qa full` | 全部 Debug JVM 測試、Debug App 及測試 APK、lint、獲准的裝置測試 | [功能清單](TEST_MATRIX.md) 的 full、[歷史問題](REGRESSION_CASES.md)、畫面和效能 |
| `run app qa release` | 完整檢查、比較基準版本、唯讀查驗擁有者提供的簽署 APK | 加驗 release 列，核對正式包、升級、安裝後基本操作和變更風險 |

每輪按實際 HEAD 重讀測試及變更。先查 `git status -sb`、`git rev-parse HEAD`、`app/build.gradle.kts` 及上個已發佈 Android 版本的來源。比較新增、刪除、變更路徑及玩家工作流程。未有可靠的上版 SHA 時，保留缺口，不以 HEAD 的上一個提交代替。對新功能補充額外觀察，保留案例編號和原有驗收標準。

## 操作入口

從 repo 根目錄執行。需 Python 3.10+ 標準庫、Git、JDK 17+、Android SDK、已快取的 Gradle 及依賴。PowerShell 啟動器優先使用本機 Codex Python，可傳 `-Python <完整路徑>`。SDK 依次查 ANDROID_HOME、ANDROID_SDK_ROOT 及 Windows 預設位置。安排一位操作員獨佔同一裝置和 Gradle 輸出。

**以下是未來執行範例。** 沒有 `-Run` 只顯示選項，不存檔、不建置、不查裝置。核准建置工具、唯讀審查及 Release Phase 1 都不啟動 QA。

```powershell
.\scripts\run-app-qa.ps1 -Mode quick -Area voice -Run
.\scripts\run-app-qa.ps1 -Mode full -Run
```

第一個範例是語音快速檢查。第二個只跑電腦端完整檢查，裝置步驟保留 BLOCKED。quick 支援以下區域。

| Area | JVM 套件 |
|---|---|
| core | runner、game、network、story |
| ui | ui、overlay、localization |
| ocr | ocr、accessibility、overlay、crop |
| story | story、storylibrary、runner |
| voice | speech、voice、runner |
| subtitles | battle、dialoguesubtitle、speech |
| translation | translation、network、text |

使用者明確同意更新 Debug 並操作指定裝置後，先唯讀確認序號和目標，再使用以下範例。`$serial`、`$previousRelease`、`$ownerApk` 分別代入已確認的序號、上版 Git ref 和擁有者提供的正式 APK 路徑。不要把序號或私人路徑存進共用文件。

```powershell
.\scripts\run-app-qa.ps1 -Mode full -InstallDebug -DeviceSerial $serial -Run
.\scripts\run-app-qa.ps1 -Mode release -InstallDebug -DeviceSerial $serial -CompareTo $previousRelease -SignedApk $ownerApk -Run
```

`-CompareTo` 只讀本機已有的 Git ref。`-SignedApk` 只做唯讀驗證，要求旁邊有對應的 `output-metadata.json`。沒有這兩項仍可收集其他結果。QA 不建立、簽署、安裝或發佈正式 APK，不執行 Release Manager Phase 1 或 2。正式包另依擁有者授權做手動驗收。

## 先保護裝置及資料

1. 確認工作已儲存、沒有未保存的 App 草稿或需保留的本次 LOG、翻譯服務已停止。記錄型號、Android API、ABI、原先無障礙連線、語言、服務及必要設定狀態。裝置要解鎖，單一操作員。不要把使用者的金鑰、帳戶、通知、私人 URL 或原始日誌錄進報告。
2. 依 [裝置測試說明](../../app/src/androidTest/README.md) 保留已有 App 資料。私人手機禁止使用 Gradle 的 `connectedDebugAndroidTest`。流程只在指定序號上以 `adb install --user 0 -r -t` 先裝 Debug 再裝測試包，使用 `am instrument -w -r` 執行選定類別。若只有部分安裝成功需明示。無法相容時保留現場，禁止卸載、清除、降版、改簽章或更改系統權限。
3. Debug 與 Release 共用套件名稱。裝置階段先核對編譯後套件、版本、簽章、測試目標及統計標記。標記不合適或無法核對即停止安裝。擁有者設定由本人管理，不得改動或繞過。另獲正式包實機授權時，使用相容的專用測試環境，切勿只為驗證標記而啟動有統計的版本。
4. 不要求真實付費服務。保留沒有金鑰的裝置或隔離測試環境來跑錯誤案例。切勿為了令測試通過而刪除既有金鑰。App 啟動可能檢查版本，恢復服務測試會啟停真實 runner 並可能檢查資料更新。若要求完全離線，使用已隔離的環境，缺少環境時只做其餘工作。Gradle 的 `--offline` 只約束依賴解析。
5. 只重播已核准的內容。不得消耗資源、抽卡、替玩家作劇情決定或更改帳號。需選分支時使用已錄好的回放或請玩家操作。真實 Azure、TTS、翻譯 API 須先明確核准服務、模型、呼叫數及費用上限。未獲准時採用既有測試替身或離線樣本並記錄限制。

## 執行及交叉驗證

- JVM 使用 `:app:testDebugUnitTest --rerun`，讀取本次產生的 JUnit XML。針對已知需要外部回覆的 opt-in 方法，沒有輸入時列為 SKIPPED。測試程序不繼承既有的評測資料輸入輸出或 Local 匯出選項。Gradle 報表在 `app/build/reports/tests/testDebugUnitTest/`。部分斷言只讀取程式碼，核對每個方法的行為範圍再引用。
- 完整檢查另外執行 `:app:assembleDebug :app:assembleDebugAndroidTest` 和 `:app:lintDebug`。lint 保留錯誤與警告數。查看本機 `app/build/reports/lint-results-debug.xml`，辨別新發現與已知問題。出錯時查看原始工具報告，僅在本機記錄脫敏摘要。沒有新測試結果、安裝未完成或中斷不得沿用上次通過數。
- 手機白名單位於 `scripts/qa/android_qa.py`，涵蓋 ChoiceExitDeviceRenderTest、DialoguePlaybackRenderTest、DialoguePlaybackPreviewTest、GlossaryOcrDeviceTest、HomeScreenUiTest、SettingsWorkflowUiTest。會按原始碼列舉所選方法，逐一核對 runner 回報。缺少詞庫、已有金鑰、缺少覆蓋權限等會令部分測試跳過。不可把 `OK` 當成所有案例通過。新增 Android 測試類別先檢查副作用再納入。
- `TraditionalGlossaryIntegrationTest` 和 `TranslationPreferencesUiTest` 只在已授權可重設的模擬器另測，分別需要 `-e traditionalGlossary true` 和 `-e preferencesUi true`。用上述測試包、指定模擬器序號及單一完整類名調用 runner。前者另要求 ranchu 或 goldfish。前後比對設定。兩者都不傳給私人手機。
- 裝置測試後、開始 FGO 前再次確認首頁、無障礙綁定及服務狀態。Android 結束 instrumentation 後可暫時令服務未連線。等待並重查，必要時在已批准的同版更新範圍內重新安裝同一個已驗證的 Debug 後再確認。無法恢復就報告，不擅自切換系統設定。
- 單一負責人按清單操作手機，其他人只分析差異、既有證據及效能。先測新改動及相鄰正常案例，再逐項核對其餘功能。測試失敗時保留首次證據，安全時重播一次並記下重現率。每個缺陷附輸入、預期、實際、影響、最先出錯的階段及可核對的位置。修改程式和變更驗收標準需另獲批准。

## 固定場景及基準

| 場景代號 | 可重用素材與工作 | 觀察重點 |
|---|---|---|
| dialogue | `app/src/test/resources/ocr/jp-blue-dialogue.png`、`jp-blue-name.png`，另選有姓名的完整遊戲畫面 | 自動、半自動、手動各重放。分開驗證截圖、OCR、查詞、覆蓋及上屏 |
| ruby | 同目錄 `jp-ruby-reference.png`、`jp-emphasis-positions.json` 及配對圖片 | 單行、雙行、大小字、注音與註點。文字判斷和實際字形各有證據 |
| choices | ChoiceExitDeviceRenderTest、同一選項的日文和雙語畫面 | 邊角、點擊、退場、快速換頁及舊譯 |
| pack | StoryChapterResolverTest、StoryChapterFuzzyLookupTest 的本機資料及獲准劇情包 | 精確、模糊、短句拒絕、包外畫面、備援、劇本位置 |
| subtitles | 既有戰鬥及召喚回放、相對時間固定的 A/B → B/C → D/E | 尾句、重複、亂序、停頓、LOG。標註真實或模擬來源 |
| voice | 空白金鑰、未存草稿及模擬錯誤。已核准才做真實音訊 | 黑底警告、連點、權限、停用清理及普通 OCR 是否仍可用 |

固定來源 ID、版本或檔案雜湊、裝置、解析度、字體比例、OCR、語言、服務商、劇情包、網絡和快取狀態。記錄溫度與充電情況。先各自暖機，交替重播同一批輸入，冷啟動和暖路徑分組。將部分場景保留作獨立複驗。缺少真實基準時標明未測，不拿 [舊平均數](../PERFORMANCE.md) 當本輪基準。

## 證據與報告

每輪在 `build/qa/<版本>-<短SHA>-<模式>-<UTC>/` 建立獨立資料夾。首份報告保留待驗事項。操作員要繼續執行合適的場景及正常對照組，依下列方式補證，不能看到 HOLD 就結束全部任務。

1. `run.json` 是該輪的輸入快照及自動結果，保留原值。`checks.tsv` 用 UTF-8，按原 ID 編輯 status、observation、evidence 三欄。每個已執行案例填實際輸入、預期及實際輸出和證據代號或相對路徑。多個語言或機型可另寫同目錄的脫敏說明並連結，缺一部分填 PARTIAL。修改結果時保留先前失敗證據。不要刪列或用通過覆蓋未測。
2. 把已批准且脫敏的同場景 PNG 放在 `screenshots/`，例 `REG-05-zhHant.base.png` 及 `REG-05-zhHant.current.png`。檔名前綴使用英數、底線和連字號。刷新產生本機 `compare.html`，同尺寸可並排或疊放切換。沒有配對或尺寸不同會標示。人工或視覺模型檢視後記錄結果，來源不同的兩張圖不能用來證明像素一致。
3. `timings.csv` 每列一對，欄位為 `scenario,setup,pair,stage,baseline_ms,candidate_ms`。例 `pack-hit,S23-Hant-warm,01,ocr,420,390` 僅示範格式。分開記錄擷取等待、OCR、lookup、翻譯、繪製和有畫面時間點的端到端耗時。場景、條件、階段與配對編號不能重複。失敗、逾時及缺資料的案例在 PERF-01 另記分母及次數，不填 0。列出樣本量、範圍、中位數、每對差值中位數和至少 20 對時的 p95。正值代表慢了。比較兩組輸入及分布後才判定影響。
4. 用以下指令離線刷新同一輪。它只讀這個資料夾並更新 `REPORT.md`、`results.json` 和 `compare.html`。不觸發裝置、Gradle、付費服務或簽署流程。

```powershell
.\scripts\run-app-qa.ps1 -Mode report -RunDir $existingRunDirectory -Run
```

## 決策和交接

- PASS 表示證據與預期一致。FAIL 表示已觀察到不符。PARTIAL 表示只驗證部分。BLOCKED 表示前置條件不足。SKIPPED 表示主動或由框架略過。NOT RUN 表示尚未執行。跳過及受阻需附原因。
- 自動步驟失敗或 P0/P1 驗收失敗為 NO-GO。工具、建置或環境錯誤先排查，報告不可把它推論成 App 缺陷。重要自動結果不全、必要 P0 未通過或正式版憑證不足為 HOLD。剩餘必要 P1 未核實、P2 有缺口等列 CONDITIONAL，交由負責人決定。選填缺口另列。中斷為 INCOMPLETE。
- quick 只會給 QUICK PASS，full 最高為 FULL PASS。只有 release 才可給 GO。若關鍵問題仍未查清，應降低建議，並列出額外風險。結束碼 0 表示本模式通過，1 表示 NO-GO，2 表示受阻、待補或需再審。
- 回報候選版本、HEAD、工作目錄、測試環境、指令、各類證據數、可重現缺陷、未測範圍和報告路徑。確認已停止測試服務、設定與資料完好。只提供發版建議。任何候選程式、資料或 APK 改動都須重新評估適用範圍。正式發版由原本的 Release Manager 接手。

### 驗證工具本身

`python -B -X utf8 scripts/qa/test_qa_tools.py` 僅使用本機清單、原始碼及暫存模擬資料驗證報告輔助函式。它不執行 Android QA，也不代表任何 App 功能通過。
