# FgoGotran 歷史問題回歸案例

配合 [驗收清單](TEST_MATRIX.md) 及 [執行手冊](RUNBOOK.md) 使用。電腦端只核對 [本機對照表](HOST_CASES.tsv) 指定的行為。下方完整場景描述及實機驗收條件保留供參考，不會啟動實機、遊戲或真實 API。新增案例請往後編號並同步更新對照表。

## 判讀方式

- 「回報」指玩家曾描述的現象，「樣本」指現有測試的固定輸入，「模擬」指人工構造的事件或回應。文中的 `\n` 代表換行。A、B、C 代表不同的已確認台詞，重複出現時須區分同一畫面與新事件。
- 測試類名對應 `app/src/test/java/com/fgogotran/`，標有「裝置」的類名對應 `app/src/androidTest/java/com/fgogotran/`。產品程式在 `app/src/main/java/com/fgogotran/`。可用檔名搜尋定位。類名提供查證起點，未必涵蓋整列，尤其要分辨讀原始碼的斷言和實際執行的斷言。
- 優先使用本機輸入、測試資料庫及模擬回應。不得用真實帳號資料填補樣本。需要畫面時用已獲准的截圖、測試裝置或重播片段。標出缺少的資料、權限和跳過原因。若只驗證到部分行為，記為 PARTIAL。沒有執行證據的項目不能列為 PASS。
- 每列記下實際輸入、對照組、輸出、語言、執行環境和證據位置。涉及字形或遮蓋需檢視圖像，涉及順序需保留事件 ID 和相對時間。比較結果時固定字型、縮放和詞庫版本。不要在報告保存金鑰、完整請求標頭或私人日誌。

## 姓名框、術語與翻譯

| ID | Priority | Scope | Check | Steps & input | Expected / evidence |
| --- | --- | --- | --- | --- | --- |
| REG-01 | P0 | full | 姓名保留複數 | 回報。一般翻譯的姓名框，詞庫只有 `エリザベート`。先輸入原名，再輸入 `エリザベートたち`。比較直接查詞、模擬請求和回傳。 | 原名直接命中。群體名保留整串並提供基名術語，驗收譯例為「伊莉莎白們／伊丽莎白们」。若只驗到請求，不能聲稱模型保證用字。參照 NameBoxLookupPolicyTest、NameBoxLabelPolicyTest。 |
| REG-02 | P1 | full | 姓名狀態符號 | 樣本。比較 `シートン（？）`、`シートン`，模擬輸出 `Seton (?)`、`Seton (?) (?)`。 | 不確定標籤只保留一次，普通姓名不可新增 `(?)`。核對接受和拒絕結果，參照 NameBoxLabelPolicyTest。 |
| REG-03 | P1 | full | 沖田別名與繁簡切換 | 回報。用 `オキタ・ノ・ソウジ` 及正名 `オキタ・Ｊ・ソウジ` 跑單獨姓名與場景姓名，繁中 → 簡中 → 繁中，各重讀一次。 | 繁中「沖田·J·總司」，簡中「冲田·J·总司」。冷暖結果一致，不出現「衝田」。比對 character_names.tsv、traditional_glossary_overrides.tsv 及查庫輸出。參照 ChineseHonorificNormalizationTest。 |
| REG-04 | P1 | full | 日文長音與漢字一 | 回報。姓名 `Uーオルガマリー`、`U一オルガマリー`，對照 `U-オルガマリー`。在固定詞庫分三語各讀兩次。 | 同一人物，依目標輸出「U－奧爾嘉瑪麗」「U－奥尔加玛丽」「U-Olga Marie」。姓名命中 character-db，模擬請求數為零。參照 GlossaryOcrTranslationIntegrationTest。 |
| REG-05 | P0 | full | 姓名框尾字與遮蓋 | 回報。使用姓名 `ミス・クレーン` 的同一張無覆蓋畫面，比對劇情庫快速路徑和一般 OCR，再對照無姓名旁白。 | 記錄藍色姓名框位置、OCR 原文及遮蓋右界。無多餘「を」，短譯名也應蓋住末尾「ーン」，旁白不多出人名。參照 FgoAccessibilityService.detectNamePlate、BlueNamePlateDetectorTest、NameRenderGeometryTest。 |
| REG-06 | P0 | full | API 參數相容性 | 回報。以假端點及模擬傳輸測試 GPT 自動模式、其他後端預設，以及手動 GPT 樣本的 1024 預算和 low 推理強度。比較設定頁測試與 `戻りましょう。` 場景。 | GPT 樣本只用 `max_completion_tokens`，避免同送 `max_tokens`。核對其他後端各自預期值。手動樣本兩條路徑皆為 1024 和 low。只記參數名與非敏感值，參照 GlossaryOcrTranslationIntegrationTest。 |
| REG-07 | P0 | full | 手動重譯與殘影 | 模擬。連續兩次手動翻譯同一完整畫面，依次給兩個不同答案，再模擬下一句失敗。以半自動重看不變畫面對照。 | 手動重讀畫面並取新答案，同一句 LOG 與前文更新，失敗不重現上一句。半自動不反覆送相同請求。記錄請求數與畫面，參照 ManualTranslationRefreshWorkflowTest、SessionTranslationHistoryTest。 |

## 劇情庫與畫面

| ID | Priority | Scope | Check | Steps & input | Expected / evidence |
| --- | --- | --- | --- | --- | --- |
| REG-08 | P0 | full | 同字串不同分支 | 樣本。用 StoryChapterResolverTest 的劇情包，分別及同時輸入對話 `だって……、` 和選項 `だって……！`。 | 對話「因為……、」，選項「可是……！」。核對來源類型與回傳順序，正規化相近仍不得互換。 |
| REG-09 | P0 | full | 配錯說話者 | 樣本。以 StoryChapterResolverTest 的 `スラニョっ！？` 配上 `謎之声` 或 `オルガマリー`。再測 `謎之声` 加 `まったく別の文章です` 及只有 `オルガマリー`。 | 命中行對應「史萊姆阿信」「史萊諾！？」。完全未命中不得補造角色，只有姓名時仍可取得「奧爾嘉瑪麗」。記錄劇情庫結果，與後續備援分開。 |
| REG-10 | P0 | full | 短句與劇本位置 | 樣本。StoryChapterFuzzyLookupTest 在 s4 的 12 後以 `ぐつ……………` 比對 `ぐっ………、`。另在 s1 的 2 後先試 `まったく別の文章です`，再試 `ってか、何やらせてくれてんだっつ一の！`。 | 第一組取 seq 13。第二組拒絕無關句，再命中 seq 3。查詢層只證明候選結果，另從 resolver 確認拒絕未推進位置。 |
| REG-11 | P1 | full | 備援失敗冷卻 | 模擬。StoryApiFallbackGuardTest 用假時鐘連續三次非憑證錯誤，分別在 30 秒及 61 秒檢查能否重試。對照兩次失敗後先成功一次。 | 第三次失敗警告一次，30 秒仍暫停，61 秒可試。成功重設連續次數。記錄警告和重試次數。 |
| REG-12 | P1 | full | 雙語行數與 ruby | 回報。2340×1080 用 RubySpacingGraphicsTest 的繁中普通單行與兩行，再測兩行含注音、超長句及小字和大字。英文另測普通對話和選項。 | 空間足夠的普通繁中樣本保持 47／31 px，英譯偏好 53 px。紀錄實際字級與可用高度，核對日文、譯文和注音可見。空間不足才按實際版面縮排或縮字。參照 OverlayRenderer、裝置 DialoguePlaybackRenderTest。 |
| REG-13 | P1 | full | 選項外框及點擊 | 回報。用同一幀的兩個選項，比較日文原圖、單語及雙語覆蓋。另用緊湊尺寸，觀察退出選項後的對話。 | 對齊左上及右下切角、文字中心和點擊區。選項消退不遮住姓名及正文，檢視前後圖。參照 ChoicePlateGeometryTest、裝置 ChoiceExitDeviceRenderTest。 |
| REG-14 | P1 | full | 區域翻譯密集排版 | 回報。區域翻譯選取資料頁多行文字，包含一行小標及大小不同的相鄰行。對照留白足夠的單行與右下角窄區。 | 比對每行的原始位置、字框及底色。相鄰行不重疊，邊緣行仍可見。介面提示不超出螢幕。參照 CropRenderSizingTest、CropRenderColorPolicyTest。 |
| REG-15 | P1 | full | LOG 對話引號 | 回報。提供帶說話者的正文 `Hello!` 和 `「進去吧。」`，再測帶 ruby 的日文。 | 分別得到 `「Hello!」` 和 `「「進去吧。」」`。每次為原正文加一層外框，標點和注音保留。字級和換行另看實際 LOG。參照 HistorySpeakerDialogueFormatterTest、HistoryRubyViewportTest。 |

## 戰鬥、召喚與語音

| ID | Priority | Scope | Check | Steps & input | Expected / evidence |
| --- | --- | --- | --- | --- | --- |
| REG-16 | P1 | full | 戰鬥英文折行 | 回報。將 `right?\nI won't`、`Dr.\nRoman`、`3.\n14`、`anti-\nArmy` 交給英文字幕重排。 | 分別得到 `right? I won't`、`Dr. Roman`、`3.14`、`anti-Army`。參照 BattleLayoutTest。 |
| REG-17 | P0 | full | 戰鬥重播與亂序 | 模擬。已確認台詞 A 重複數幀，再出現 B，讓 B 比 A 早完成。確認空白後再出現 A。對照一次短暫的 OCR 雜訊。 | 首次 A 僅一個事件，B 不超前，重新出現的 A 取得新 ID。弱雜訊不自動升為一條台詞。核對事件及顯示序列，參照 BattleSubtitleTrackerTest、BattleSubtitleDeliveryQueueTest。 |
| REG-18 | P0 | full | 召喚捲行與替換 | 回報。兩行由 A／B 變為 B／C，再換成 D／E，刻意延遲 C 的答案。 | B 隨原文移到上列，沿用相同 ID 且無重複請求或 LOG。換頁後只顯示 D／E，遲來的 C 不覆蓋新列。對照 DialogueSubtitleAssemblerTest、DialogueSubtitlePresentationStateTest 及實際 LOG。 |
| REG-19 | P0 | full | 召喚末句消失 | 模擬。依 DialogueSubtitlePresentationStateTest，最後確認行於 1000 ms 離開，1081 ms 完成，1120 ms 首次畫出。另測中途有新台詞與原文保持超過兩秒。 | 本樣本在 3119 ms 仍可見，3120 ms 退場。新台詞可提前取代，原文仍在時不能只因兩秒到期就清空。分開記錄回覆、上屏及消失時間。 |
| REG-20 | P0 | full | 召喚前文隔離 | 回報。分別開關「參考前文」，對同一召喚提供已確認的 A、B、C 與已完成的 A 譯文，再切離並重新進入召喚，送 D。 | C 的模擬請求可參照本次已確認的日文及對應譯文，不引用未來行。D 不帶前次召喚內容。參照 DialogueSubtitlePromptTest、DialogueSubtitleWorkflowTest。 |
| REG-21 | P1 | full | 即時字幕無金鑰 | 回報。僅在已核准的空白設定裝置，以未填、全空白、已輸入未儲存三種狀態嘗試啟用。另測恢復已開啟但缺金鑰的狀態。 | 懸浮開關維持或回復關閉，黑底警告約 3 秒，連點重新計時。無錄音或擷取授權、無付費請求，OCR 服務可維持。設定頁兩個開關有提示。參照 AzureVoiceSetupTest、裝置 SettingsWorkflowUiTest。 |
| REG-22 | P1 | full | Azure 區域與朗讀 | 模擬。用假金鑰比較中國 Azure 缺端點、無效主機、合法根端點以及全球區域。分別驗證即時字幕與朗讀。 | 只有中國 Azure 即時字幕需要合法資源根端點。全球和朗讀不受此條件阻擋。以 AzureVoiceSetupTest、AzureSpeechEndpointPolicyTest 判斷本機檢查，雲端驗證另記。 |
