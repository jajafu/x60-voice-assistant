# 任務計畫：TTS 音量放大、效能精簡與 UI/UX 全面改進

- **核准來源**：使用者於 2026-12-02 對話明確指示「都要改，你可以先寫一個修改計畫後直接逐一完成全部修改嗎?」。
- **分支**：`task/optimize-tts-perf-ui`（自最新 `origin/main` `73dd2ce` 建立；完成驗證並經獨立審查後由使用者確認是否合回 `main` 並推送）。

## 計畫：TTS 音量放大、效能精簡與 UI/UX 全面改進

- **目標與範圍**：
  1. **TTS 音量真正放大（突破 `> 1.0`）與音訊焦點穩定**：
     - 改寫 `AndroidTtsEngine`，透過 `TextToSpeech.synthesizeToFile()` 合成 WAV 到 App 快取暫存檔，以自有 `AudioTrack` 串流播放並搭配 `PcmAudioGain`（PCM16 軟體增益 + 平滑 Soft Limiter 防破音）與 Android 標準 `LoudnessEnhancer(audioSessionId)`（`> 1.0` 啟用 DSP 響度增益），使 `0.0–1.0` 在所有引擎（含忽略 `KEY_PARAM_VOLUME` 的裝置）皆可精準調整、`1.0–2.0` 真正顯著放大且不削波；若個別引擎不支援 `synthesizeToFile`，自動回退 `engine.speak()`。
     - 為 `SpeechOutputEngine` 新增可選的 `beginSpeakingSession()`／`endSpeakingSession()`，使多句串流朗讀只申請／釋放一次 Audio Focus，避免句間焦點閃爍。
     - 修正設定頁「系統預設」引擎標籤未顯示實際預設引擎名稱的問題；補上開啟系統「文字轉語音輸出」設定按鈕與多引擎說明提示；新增「朗讀中插話監聽（`bargeInEnabled`，預設開啟）」設定開關，方便驗證或避免部分裝置錄音時 HAL 降增益。
     - 不在本輪引入未核准授權的離線 `sherpa-onnx` TTS 模型下載（依 `AGENTS.md` 與 `docs/model-packs.md` 規則另案處理）。
  2. **效能提升與專案精簡**：
     - 修正 `MainActivity` 每秒因 `M1DiagnosticsRepository.snapshot` 重組而在主執行緒呼叫 `secretStore.maskedApiKey()`（讀檔 + Keystore IPC + AES-GCM 解密）的問題，改為非同步載入並快取。
     - 將 `MainActivity` `onCreate`／`onResume` 的同步 I/O 與系統查詢（`rescheduleAll`、App 清單、提醒、鈴聲、更新檔檢查）全數移至 `Dispatchers.IO`。
     - 消除音訊熱路徑配置與裝箱：`SherpaVadEngine` 改用 primitive `FloatArray` 緩衝區取代 `ArrayDeque<Short>`；`SherpaWakeWordEngine` 重用 `FloatArray` 緩衝區；`AudioCaptureEngine` 減少重複 `withContext` 切換；`WakeAcknowledgementPlayer` 延遲初始化 `ToneGenerator` 與執行緒。
     - 修正 `VoiceOrchestrator` 中 `LlmTranscriptCorrector` 阻塞 `processCommands()` 主迴圈的問題，改在可取消的 `stateJob` 內執行。
     - `VoiceForegroundService` 並行載入 `SherpaWakeWordEngine` 與 `SherpaVadEngine`，並以 Flow 訂閱狀態即時更新常駐通知。
     - 啟用 Release R8 縮減與資源壓縮（`isMinifyEnabled = true`、`isShrinkResources = true`）並補齊 `app/proguard-rules.pro`；排除 `libsherpa-onnx-jni.so` 未相依的 `libsherpa-onnx-c-api.so` 與 `libsherpa-onnx-cxx-api.so`，維持單一雙 ABI `app-release.apk` 以相容既有 CI 與 App 內更新機制。
  3. **UI/UX 升級與程式碼結構拆分**：
     - 將 2,157 行的 `DeviceDiagnosticsScreen.kt` 拆分為獨立頁面與共用元件（`AppShell`、`VoicePage`、`RemindersPage`、`SettingsPage`、`DiagnosticsPage`、`CommonComponents`）。
     - 底部導覽由 4 分頁整併為 3 分頁（`對話 / 提醒 / 設定`），將原「模型」分頁與進階 LLM 設定整合為「AI 模型與連線」，將「定時啟停」移入設定頁並在對話頁改以精簡狀態膠囊呈現。
     - 對話頁新增：動態波形動畫 `VoiceOrb`、朗讀／思考期間的「閉嘴／取消本輪」快捷按鈕、記憶體內近期對話歷史清單（自適應氣泡高度 + 一鍵複製回答）；不再在服務自動啟動時強行切離設定頁導致草稿遺失。
     - 設定頁改進：外觀切換改為即時套用且不再受服務狀態鎖定；編輯其他設定時於底部顯示浮動「未儲存變更（還原／儲存）」列，服務運作中提供「儲存並重新套用（自動重啟服務）」；移除系統 ASR 不再使用的「最短語音／結尾靜音」UI 欄位（DataStore 舊鍵相容保留不破壞格式）；修正「TTS 語音聲音」與「音高」命名與音量說明文案；「刪除 LLM API Key」與「清除私人資料」補上確認對話框；以 `SnackbarHost` 取代跨頁串台的 `settingsMessage`；Android TV 橫向改用左側 `NavigationRail` 與置中最大寬度版面。
- **做法**：
  - 依序修改 `tts/`、`audio/`、`vad/`、`kws/`、`orchestration/`、`service/`、`data/`、`diagnostics/`、`app/build.gradle.kts`、`app/proguard-rules.pro`、`ui/` 與 `MainActivity.kt`，並同步補齊單元測試與更新文件。
- **驗收**：
  - 單元測試覆蓋新舊行為（含 `PcmAudioGainTest`、`WavPcmParserTest`、更新後的 `VoiceOrchestratorTest`、`StreamingSpeechPlayerTest`、`TtsEngineCatalogTest`、`NumberFieldPolicyTest` 等）。
  - 記錄完整 commit 雜湊、Debug／Release APK SHA-256、APK 體積前後對比、`versionName`／`versionCode`；真機 TTS 放大體感、長時間錄音與 TV 遙控操作標明為待實機驗收。
- **測試**：
  - `.\gradlew.bat test`
  - `.\gradlew.bat lint`
  - `.\gradlew.bat assembleDebug`
  - `.\gradlew.bat assembleRelease`（驗證 R8 縮減與資源壓縮後可正確建置且產物大幅瘦身）
- **產品版本**：
  - **需更新**：由 `1.1.0`（`versionCode 52`，已打 `v1.1.0` tag）升版至 **`1.1.1`（`versionCode 53`）**；本輪包含明顯 App 行為與 UI 變更，並產出可安裝 APK。MuMu smoke 視本機環境可用性執行或如實記錄未執行原因。
- **風險／回退**：
  - **R8 規則風險**：JNI／Kotlin Serialization 若缺 keep 規則可能於 Release 執行期崩潰 → `proguard-rules.pro` 明確保留 `com.k2fsa.sherpa.onnx.**`、`@Serializable` 類別與 OkHttp／DataStore 規則，並實測 `assembleRelease`。
  - **TTS `synthesizeToFile` 裝置相容風險**：部分第三方或網路 TTS 引擎可能不支援合成至檔案 → 失敗或空檔時自動回退至原本 `engine.speak()`，確保不靜音。
  - **回退方式**：所有改動皆隔離在短分支 `task/optimize-tts-perf-ui`，必要時可整批捨棄或分段還原，不動已推送的 `main` 歷史。
- **待決問題**：無（不修改 Android 權限、不修改 DataStore 既有鍵相容性、不改動 CI 單 APK 發布格式）。
