# 系統現況：小助手 Voice Assistant

> 以目前 README、Gradle、Manifest 與程式碼為準；早期規劃文件中的未完成方案不視為已實作。

## 架構與技術

Android Activity 管理設定與顯示，使用者啟動的 microphone foreground service 持有音訊與生命週期；`VoiceOrchestrator` 統一狀態切換，啟動時探測系統語音辨識（存在且支援中文）並直接使用；1.0.16 起移除下載式 X-ASR 後備，系統辨識不可用時服務啟動失敗並說明原因。辨識文字優先送本機音樂（含音樂 App 自己的音量）／提醒／導航指令，再將一般問答送使用者設定的 OpenAI 相容服務，按句交給系統 TTS。設定與提醒留在裝置。

主要技術：Kotlin、Jetpack Compose／Material 3、Android Gradle Plugin、Coroutines、sherpa-onnx、OkHttp、DataStore、Android Keystore、Media3；單一 Android `app` 模組，compile SDK 36、target SDK 35、最低 SDK 26；1.1.3 起透過 Gradle ABI Splits 產出 `arm64-v8a`、`armeabi-v7a` 與 `universal` 三個 APK（Release 啟用 R8 縮減與資源壓縮，並排除 JNI 未相依的 `libsherpa-onnx-c-api.so`／`cxx-api.so`）。目前產品版號為 `1.1.9`／`versionCode 61`，依 `app/build.gradle.kts` 查證。

`VoiceForegroundService` 擁有語音服務生命週期與資源；`AudioCaptureEngine` 建立唯一 `AudioRecord`，以 16 kHz／mono／PCM16／20 ms frame 送入有界佇列（1.1.6 起支援設定頁切換喚醒收音來源 `MIC`／`VOICE_RECOGNITION`／`UNPROCESSED`，預設 `MIC` 並嘗試掛載系統 `AutomaticGainControl` 且於診斷標示 `+HW_AGC`，初始化失敗自動回退；`SherpaWakeWordEngine` 預設啟用 `WakeAudioGainProcessor` 自適應底噪軟體 AGC，並支援以頓號／逗號分隔最多 5 組多喚醒詞，編譯為 `/` 分隔規格、自動去重同音拼音、任一命中即喚醒）。`VoiceOrchestrator` 是唯一狀態切換者，將喚醒後語音交給 VAD／ASR；本機 `MusicCommandRouter`、`MusicVolumeCommandRouter`、`NavigationCommandRouter` 與 `ReminderCommandRouter` 優先處理明確指令，一般問答才走 `OpenAiCompatibleLlmProvider` 的 SSE，完整句送 TTS，結束後可進 Follow Up。實際分支、失敗與恢復策略依程式碼及 `docs/decision-log.md`。

## 重要目錄與模組

`VoiceOrchestrator` 的子工作由專用 Job 管理；切換工作時先取消並等待舊工作完成，事件附工作世代以排除過期結果。回答思考與朗讀期間另以現有 KWS 監聽喚醒詞；再次聽到喚醒詞時取消舊串流與 TTS，保留已暫停的音樂／鬧鐘狀態，播放喚醒回覆、清除其回音後直接進入新一輪 VAD／ASR。服務關閉的背景清理等待所有使用 native handle 的工作結束後才釋放資源。音訊、KWS 與喚醒回覆透過小型介面注入，讓 JVM 測試能驗證跨元件順序；不代表已驗證裝置或 sherpa native 行為。

所有結束一輪語音的出口（`returnToIdle`、`handlePause`、`handleStop`、`handleSessionFailed`、`beginAudioRecovery`、`close`）一律遵守同一順序：先取消 LLM 串流並停止 TTS，再恢復本輪暫停的鬧鐘與音樂。順序相反會讓音樂先播出、正在朗讀的舊回答才補完，聽起來像回答延遲。`beginAudioRecovery` 曾經是唯一寫反的出口，rc26 修正並加上回歸測試。

`StreamingSpeechPlayer` 同時接收回覆與按句朗讀，以 12 個 permit 限制待讀句數，滿時暫停生產者。需要音樂拒絕補救的回覆先緩衝完整文字，決定路由後才朗讀。每次回答獨立持有佇列，取消不會殘留到下一次。

`ConversationHistory` 只保存在 process 記憶體，容量由 `contextTurns` 決定。喚醒詞開啟新一輪（由 `IDLE_KWS` 進入的 `WakeDetected`）時先清空歷史，因此只有同一輪 Follow Up 視窗（`followUpSeconds`，1.1.7 起預設 0 秒關閉，可於設定頁調為 1–30 秒）內、不必再說喚醒詞的追問才帶著上一輪上下文。回答期間插話的喚醒詞不清空，但該輪回答已被取消、不會寫入歷史。`contextTurns` 因此只影響同一個連續話題內的輪數，跨喚醒詞不保留。

`TtsEngineCatalog` 讀取裝置上的 TTS 引擎與 voice。設定頁只顯示中文 voice（引擎若無中文則顯示全部），排序為繁中優先、離線優先、名稱，並與 `AndroidTtsEngine` 的自動選擇共用同一套規則。繁中判斷同時支援以書寫系統（`zh-Hant`）與以地區（`zh-TW`／`zh-HK`／`zh-MO`）標記的 locale，因為部分引擎（如 vivo）回報的是前者。引擎本身仍保有全部 voice，App 不會要求引擎刪除。1.1.1 起 `AndroidTtsEngine` 優先以 `synthesizeToFile` 取得 PCM 並改由自有 `AudioTrack` + `PcmAudioGain`（軟限幅）+ `LoudnessEnhancer` 播放（引擎不支援時自動回退原生 `speak()`），使 `0.0–1.0` 衰減與 `1.0–2.0` 放大均有效；多句連續回答共用單次 Audio Focus，並提供可選的「朗讀中插話監聽」開關。1.1.9 起短語快取（如喚醒回覆「我在」）自動裁切頭尾空白靜音並優先以 `AudioTrack MODE_STATIC` 搭配尾段停滯排空判定播放；短喚醒回覆（≤ 4 字）於共用麥克風釋放與外部音樂暫停完成後，依系統辨識冷啟動速度自適應提早呼叫 `startListening()` 重疊冷啟動（含播報期間提示音暫緩、過早開麥與自錄偵測重啟護欄），並於診斷 Ring Log 記錄不含語音內容的喚醒／就緒耗時拆解。

- `app/src/main/java/com/va/voiceassistant/`：Activity、UI 與 Android 應用入口。
- `service/`、`audio/`、`orchestration/`：前景服務、單一音訊來源、狀態機與恢復策略。
- `kws/`、`vad/`、`asr/`、`model/`：本機語音偵測、系統辨識探測與引擎（`SystemSpeechRecognizer*`）、VAD 資產 SHA256 驗證。
- `music/`、`reminder/`：媒體操作與本機提醒路由、執行與排程。`MusicVolumeCommandRouter` 在本機解析「聲音大一點」「音量調到 80」「現在音量多少」，交給音樂 App 的公開語音通道（`volume_up`／`volume_down`／`volume_set`／`volume_get`）調整 App 自己的音量；不改手機系統媒體音量。
- `navigation/`：語音導航的本機指令解析、地圖 App 目錄與路線預覽啟動。只開啟使用者選定的地圖 App 到路線預覽頁，最後的開始導航由使用者點擊。1.0.17 起說導航時一律直接嘗試開啟（不論小助手是否在前景）；背景且未取得「顯示在其他應用程式上層」權限、系統又執行背景啟動限制時，回話附授權指引，常駐通知的「開啟地圖」按鈕只當最後備案。
- `llm/`、`liveinfo/`、`tts/`：可設定的 OpenAI 相容 SSE 用戶端（1.1.5 起支援 `tools`／`tool_calls`、HTTP 400 自動退回純文字與每次對話注入裝置日期／時間／時區）、免金鑰即時查詢工具（Google News RSS `search_news` 與 Open-Meteo `get_weather`，不索取定位權限、未指定城市時回報缺少地點）與 Android 語音輸出。
- `data/`、`security/`、`diagnostics/`：DataStore 設定、Keystore 密鑰、有限且遮罩的診斷。
- `app/src/test/`、`app/src/androidTest/`、`docs/test-reports/`：單元測試、裝置測試與真機紀錄。
- `scripts/`、`docs/model-packs.md`：模型資產準備及來源／授權資訊。

## 驗收產物識別

人工驗收的來源是要驗收的完整 commit（不是未提交的工作區）。Android 可安裝驗收產物以完整 commit 和 APK SHA-256 對應，並記錄 package、`versionName`／`versionCode` 及測試裝置；測試手機功能證據依 `docs/testing.md` 記錄模型識別、裝置狀態與執行結果。此 Repository 沒有 Preview 網站、套件發布或部署 revision。`assembleDebug` 是既有必要驗證；影響 APK 的內容或建置輸入改變後，原驗收失效並重新建置驗證，受測內容未變則沿用該產物。

## 資料與外部整合

- 16 kHz PCM frame 保持在記憶體的 50-frame 有界佇列；逐字稿、回覆與近期對話預設只在 process 記憶體，不寫入診斷匯出。
- 非敏感設定使用 DataStore；API Key 由 Android Keystore AES-GCM 加密；提醒由裝置內儲存與 Android alarm 排程，重開機或時間變動後補排程。
- 辨識引擎選擇（1.0.16 起）：只使用系統語音辨識（啟動時探測存在且支援中文；系統引擎自己出麥收音，聆聽期間共用 AudioRecord 先停用），探測明說不可用即啟動失敗（`ASR_INIT_FAILED`／`system-asr-unavailable:*`），不再有本機模型後備。KWS／VAD 模型本機執行並內建 APK。App 啟動時另檢查主倉庫（已開源）的 GitHub Release 是否有新版本；1.1.3 起更新器依裝置 `Build.SUPPORTED_ABIS` 優先挑選同位元 APK（找不到才退回 `universal` 或舊版單一 APK）；自動檢查沿用兩小時記憶體快取（1.0.14 起快取存的是「過濾後」的結果：已安裝最新版時快取 `null`，快取命中不會把相同版本再報成更新），設定頁可手動強制檢查。更新 APK 以版本標籤分開暫存，下載中斷後以 HTTP Range 續傳並重試（1.0.14 修正暫存清理誤刪當前版本續傳檔的問題），下載完成後由 App 內按鈕叫起系統安裝（安裝會重啟程序，無法自己清檔；1.0.14 起依檔名標籤與已安裝版本比對，清除已安裝版本的暫存 APK 與續傳檔，較新版本檔一律保留）。模型 binary 不進 Git。
- 一般問答由使用者在 App 設定的 OpenAI 相容 HTTPS endpoint 處理，1.1.3 起全新安裝預設填入 Agnes AI（`https://apihub.agnes-ai.com/v1`、`agnes-3.0-flash`）並提供 App 內申請教學頁與一鍵套用，仍需使用者自行輸入 API Key 並驗證連線後才會啟用。1.1.5 起一般問答會於 system prompt 動態附上裝置目前日期／時間／時區，並預設提供免申請 API Key 的即時新聞（`https://news.google.com/rss`／`/rss/search`）與天氣（`https://geocoding-api.open-meteo.com`、`https://api.open-meteo.com`）Tool Calling；若端點不支援 `tools` 回 HTTP 400 則自動降級為純文字請求。未提供對應 API Key 時不能宣稱真實 Provider 已驗收。
- 選定的播放器以 Android 媒體服務／MediaSession 控制；MusicCabin 走公開語音通道（有序廣播），收藏與循環改由音樂 App 的隱私開關管，不再要求小助手的通知存取。App 內音量也走同一通道（`volume_*`），不是系統媒體音量。1.1.7 起開啟通知存取權後，除了車機備用暫停，也可優先透過 `MediaSessionManager` 控制目前取得媒體控制權的外部 App（如前景播放中的 YouTube）之暫停、繼續播放／繼續撥放、下一個與上一個；其中確認恢復播放（`ResumeMedia`）唸完簡短回覆即略過 Follow Up 立刻恢復，而「播放音樂／放歌／聽歌」與點歌／收藏／循環／App 內音量仍維持交給設定的音樂 App。
- 語音導航以 Intent 開啟使用者選定的地圖 App 到路線預覽頁，不查詢任何雲端地理編碼服務。

## 需保持相容的介面／資料

- `com.va.voiceassistant` application ID、最低／目標 SDK、`arm64-v8a`、錄音格式與 foreground service 啟動／停止規則不可無意改動。
- DataStore 設定、Keystore 密文與提醒持久化格式需在變更時檢查升級相容；舊 DataStore 的 `asr_model_id` 鍵自 1.0.16 起留在裝置但不讀取，舊版 X-ASR 模型檔不自動刪除。
- OpenAI 相容端點使用可設定 Base URL／Model／Endpoint 及 SSE；Release 僅 HTTPS，Debug HTTP 僅限明列本機位址。
- 音樂控制依對方公開能力；不能將發出指令一概表述為已播放。MusicCabin 走語音通道，按回傳的狀態說話（rc19 的喜愛清單例外自 1.0.5 退役，詳見 `docs/known-issues.md`）。App 內音量同樣照回傳的 `volume` 與訊息說話，未回報時不假稱已調到。
- 診斷不得輸出 PCM、完整逐字稿、回答、API Key 或敏感 URL 部分；模型授權與分發限制依 `docs/model-packs.md`。

## 測試方式

- `app/src/test/` 的 JUnit、Coroutines Test 與 MockWebServer 覆蓋狀態機、指令路由、模型、SSE、密鑰與提醒等邏輯；`app/src/androidTest/` 含 Keystore 裝置測試。
- `.\gradlew.bat test`、`.\gradlew.bat lint`、`.\gradlew.bat assembleDebug` 為程式變更的基本自動驗證；KWS 與 VAD 資產須依 `README.md` 先準備。行為變更且有對應 APK 時，按 `docs/ANDROID_MUMU_SMOKE.md` 記錄可行的安裝／啟動 smoke，仍以測試手機真機資料判定語音功能。
- 測試手機實機依 `docs/testing.md` 與 `docs/test-reports/` 記錄錄音、鎖屏、音樂、提醒、真實 Provider 與長時間穩定性；短測及合成音不替代正式門檻。

## 已知風險

- 真實 Provider 需使用者在 App 內提供私人設定；現有 MockWebServer 結果不能替代真實服務驗收。
- 手機背景保活、長時間鎖屏、真人語音與部分 MusicCabin 操作仍須依 `docs/testing.md`、`docs/known-issues.md` 完成驗收。
- 模型來源／授權與含模型 APK 分發受 `docs/model-packs.md`、`docs/decision-log.md` 限制。
- Release variant 尚未配置正式簽章，不可將 `assembleRelease` 產物當作正式可發行版本。
