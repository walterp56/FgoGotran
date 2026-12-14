# FgoGotran Android 電腦端 QA

這套工具只在電腦上執行。無需手機、Android Emulator、FGO、翻譯 API Key 或 Azure 帳戶。啟動器不操作 ADB、不安裝 APK、不下載缺少的依賴。執行 QA 與發版、簽署和發佈分開。若專案內有 AGENTS.md 及 .agents/app-qa-manager.md，可用聊天指令。只有此手冊的 checkout 也可直接執行腳本。

## 如何執行

在專案根目錄使用 PowerShell。**不加 `-Run` 只顯示計劃。** 請讓同一個工作目錄一次只執行一輪建置和測試。

| 聊天指令 | 本機驗收範圍 | 通過時 |
|---|---|---|
| `run app qa quick` | 指定範圍的 JVM 測試，預設 core | QUICK PASS |
| `run app qa full` | 全部 Debug JVM 測試，含 Robolectric、固定場景重播，以及 Debug APK 建置與 Lint | FULL PASS |
| `run app qa release` | full 加本機 Git 基準比較及已簽署正式 APK 靜態查驗 | RELEASE CHECK PASS |

```powershell
.\scripts\run-app-qa.ps1 -Mode full
.\scripts\run-app-qa.ps1 -Mode quick -Area voice -Run
.\scripts\run-app-qa.ps1 -Mode full -Run
.\scripts\run-app-qa.ps1 -Mode release -CompareTo $previousRelease -SignedApk $ownerApk -Run
```

quick 可選 `core`、`ui`、`ocr`、`story`、`voice`、`subtitles`、`translation`、`analytics`。實際套件見 [AREAS](../../scripts/qa/app_qa.py)。跨模組修改建議跑 full。直接用 Python 時，可執行 `python -B -X utf8 scripts/qa/app_qa.py --mode full --run`。舊版裝置參數已停用，所有模式都不會自動切換到實機。

release 的 `$previousRelease` 須為已確認的上次正式版本本機 Git ref，`$ownerApk` 須為擁有者提供的正式 APK 路徑，旁邊要有對應的 `output-metadata.json`。兩者都不會上傳。缺少資料可先跑 full。靜態檢查核對版本、套件、編譯後的統計標記、簽章有效性及 SHA-256。簽署者信任、APK 與原始碼的來源關係、升級和啟動仍需另行核實。嚴禁代改統計或簽署設定。

### Analytics

`quick -Area analytics`、full 和 release 同時要求 JVM 合約及兩組本機 Node.js 測試通過。請準備 Node.js 24，無需 npm、AWS SDK 或雲端憑證。兩組測試從 [Lambda](../../AWS/Lambda/) 以合成資料模擬接收、DynamoDB、排程與指標。缺少套件或測試會攔下驗收。舊 schema 2 報表沿用原先判定。測試無法確認正式 IAM、AWS 容量或手機耗電。

## 本機環境

- 需 Git、Python 3.10+ 標準庫、Android SDK 及現有 Gradle 快取。PowerShell 優先使用本機 Codex Python，可用 `-Python` 指定。專案的 gradle-daemon-jvm.properties 要求 JetBrains JDK 21。啟動器依序檢查 JAVA_HOME、Android Studio 的 JBR、Gradle 的 jdks、~/.jdks 及 PATH，僅為本輪子程序選擇相容版本。release 另需 apkanalyzer 和 apksigner。
- 先備妥與 `gradle/wrapper/gradle-wrapper.properties` 相符的 Gradle 發行版及編譯依賴。啟動器使用 GRADLE_USER_HOME（預設 ~/.gradle）內已解壓的 wrapper 發行版，啟用 `--offline`，停用 SDK 和 Java 工具鏈自動下載。快取不足時列出阻礙，另行準備環境。
- Robolectric 使用 ~/.m2/repository/org/robolectric/android-all-instrumented 已快取的 JAR。僅 QA 指定的 [初始化腳本](../../scripts/qa/host.init.gradle) 將本機索引交給測試 JVM 並限制其主機名稱解析。保留 localhost，供劇情包下載測試使用。這不提供作業系統層級的網路封鎖。若要驗證完全斷網，請在已隔離且備有快取的電腦執行。
- 測試子程序設定 `FGO_HOST_QA=1`，忽略既有評測輸入、錄製回覆與自訂匯出位置。使用[合成三語資料](../../app/src/test/resources/qa/general-prompt-cases.json)。請求樣本輸出在 `app/build/reports/qa/`，不依賴本機 tools 資料。不要提交本機紀錄或私密資訊。

## 案例與證據

[功能驗收](TEST_MATRIX.md) 及 [歷史回歸](REGRESSION_CASES.md) 保留完整玩家需求。[本機對照表](HOST_CASES.tsv) 列出每個 ID 可自動核對的部分和限制。full 和 release 都會報告所有 ID。

| 類型 | 通過條件 |
|---|---|
| behavior | 本輪所有指定測試方法均通過，只涵蓋列明的邏輯、模擬回覆、SQLite 或繪製行為 |
| source | 原始碼或資源斷言通過，只能證明接線或字串等靜態條件 |
| artifact | 只在 release 核對正式 APK，其他模式列為 NOT RUN |
| external | 真實服務、實機效能、升級等皆列為 NOT RUN，不計入本機必要條件 |

例如召喚字幕以合成 OCR 行和固定時間重播 A/B → B/C → D/E，檢查晚到回覆和末句。雙語測試用本機字型與點陣圖檢查逐行顯示。翻譯錯誤測試用 Ktor 模擬 HTTP 狀態和回覆內容。這些測試不證明 Android 截圖權限、原生 OCR 辨識率、實際手機畫面或模型翻譯品質。

## 結果

每輪建立 `build/qa/<版本>-<短SHA>-<模式>-<UTC>/`。先看 `REPORT.md` 的判定和未通過項目，再按需看 `checks.tsv` 的方法證據和 `results.json`。原始快照在 `run.json`。測試時間包括 JVM 初始化等成本，不能換算成手機上屏延遲。JVM 細節另見 `app/build/reports/tests/testDebugUnitTest/`。

### Lint 判定

- **full** 仍執行完整的 `:app:lintDebug`。僅此輪的 Lint 子程序交由 QA 依本輪目錄內的 `lint-results-debug.xml` 判定。報告保留原始錯誤數，逐項標示「⚠ 既有例外」或「攔截」。FULL PASS 可能仍有已核對的錯誤。
- **release** 使用原本的 Gradle 規則和 `app/build/reports/lint-results-debug.xml`，任何 Error 或 Fatal 都會攔截。直接執行 Gradle 也不套用 full 例外。quick 不跑 Lint。
- **所有模式** 都不放行 Gradle 執行失敗。缺少必要的 XML 或無法解析時不可通過。舊報告保留當時的判定。

僅 full 採用 [FULL_LINT_EXCEPTIONS](../../scripts/qa/app_qa.py) 中於 `62da862` 核對的四處 Error。每處限一次，規則、專案相對路徑、行、欄和該行程式碼必須吻合。位置移動、重複出現、新錯誤或嚴重性升為 Fatal 都會攔截。例外清單須經人工核對與批准，修正後移除相應條目。

| 規則 | 核對位置 |
|---|---|
| WrongCall | DialoguePlaybackView.kt 第 220 行 |
| WrongConstant | DialogueSubtitleOverlay.kt 第 173 行 |
| AppCompatCustomView | DialoguePlaybackView.kt 第 14 行、RubyTextView.kt 第 17 行 |

### 結束碼

- **結束碼 0** 只表示本次電腦端範圍通過。沒有手機不會阻礙驗收。任何通過結果都不授權發版。
- **結束碼 1** 表示 NO-GO。先區分程式錯誤、建置或工具失敗，保留第一筆失敗及可重現條件。
- **結束碼 2** 表示 HOLD、未完成或檢查前置條件失敗。缺少必要結果、意外跳過或工作目錄狀態改變不可算通過。四個依賴外部評測資料的選填方法會明列 SKIPPED。任何實際失敗仍會攔截通過。

`review app qa <run>` 唯讀檢視報告。要從原始快照重新產生報告，可使用下方指令。這不重新測試。新版 schema 2 會重建 `checks.tsv`，手動改表不能改判結果。舊版 schema 1 仍使用原本的裝置與人工證據規則。

```powershell
.\scripts\run-app-qa.ps1 -Mode report -RunDir $existingRunDirectory -Run
```

## 維護

新增案例時保留舊 ID，並同步填寫 HOST_CASES.tsv。每項必須標明驗證範圍和限制。測試方法以 `類別名#方法名` 表示，保留 Kotlin 方法名內的空格，省略反引號，多個方法用半形直線分隔。更新必須同時調整工具測試中的案例總數。若使用新的 JUnit 宣告形式，先核對方法探索及實際 XML 名稱，避免遺漏或誤報。

只驗證 QA 工具時使用 `python -B -X utf8 scripts/qa/test_qa_tools.py`。它使用暫存合成資料並封鎖外部指令，不執行 App 測試。
