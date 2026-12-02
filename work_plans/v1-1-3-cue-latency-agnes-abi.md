# 任務計畫：1.1.3 提示音放大、喚醒延遲優化、Agnes API 教學與三版本 ABI 分包

- **日期**：2026-12-02
- **分支**：`task/v1-1-3-cue-latency-agnes-abi`（高風險變更：Gradle ABI splits 與 GitHub Release workflow 發布產物調整）
- **產品版本目標**：`1.1.3`（`versionCode = 55`）
- **核准來源**：使用者於 2026-12-02 對話明確指示實作 4 項優化，並指定：
  1. Agnes API 教學與預設值參考 `F:\EngRemeber` 的 guide 網頁與設定。
  2. GitHub Release 同時提供 `arm64-v8a`、`armeabi-v7a`、`universal` 三個 APK 版本。

## 目標與範圍

1. **放大開始聆聽提示音（≥ 2 倍響度）**
   - 新增純 Kotlin 兩段高頻提示音合成器 `ListeningCueSynth`（16 kHz PCM16 單聲道，880 Hz 45 ms + 1318.5 Hz 65 ms，平滑淡入淡出防爆音，峰值約 0.95 滿刻度）。
   - `WakeAcknowledgementPlayer.playListeningReadyCue()` 改以可重用 `AudioTrack`（`MODE_STATIC`、`USAGE_MEDIA`、`CONTENT_TYPE_SONIFICATION`）搭配 `LoudnessEnhancer(+900 mB)` 播放，不搶佔 AudioFocus；裝置不支援時無縫回退至 `ToneGenerator(STREAM_MUSIC, 100)`。
2. **縮短「我在」播完到開始收音的間隔（目前 1–2 秒）**
   - **修正隱性競態**：`VoiceOrchestrator.handleWakeDetected()` 原先與「我在」TTS 同時啟動 `musicExecutor.pauseForVoice()`，導致自身 TTS（`USAGE_MEDIA`）搶先令 `audioManager.isMusicActive` 變為 `true`，誤觸發對未執行之 MusicCabin 送出 `PAUSE` 廣播並等待逾時（1–4 秒）。改在開始播放「我在」前同步透過 `MusicActionExecutor.hasActiveExternalMedia()` 檢查，無外部播放時直接跳過暫停廣播。
   - **喚醒語音記憶體快取與預熱**：`SpeechOutputEngine` 新增預設方法 `prewarmPhrase(text)`；`AndroidTtsEngine` 快取短語（如「我在」）合成後的 PCM 位元組，命中時 0 ms 省去每次喚醒的 `synthesizeToFile` Binder IPC 與磁碟讀寫；短語（≤ 1 秒）尾靜音縮至 20 ms、排空輪詢縮至 10 ms。`VoiceForegroundService` 啟動完成後背景預熱 `settings.wakeAcknowledgement`。
   - **提早釋放共麥與預建系統辨識器**：`SpeechRecognizerEngine` 新增預設方法 `prepareSession()`；`SystemSpeechRecognizerEngine` 支援主執行緒預先建立 `SpeechRecognizer`（未開麥）並在 `startOnMainThread()` 重用。`VoiceOrchestrator` 於 `WAKE_ACK` 期間（`asr.takesOverMicrophone == true`）與「我在」並行執行 `audio.stop()` 與 `asr.prepareSession()`，將 AudioRecord 釋放與 HAL 切換重疊到「我在」播放時間內。
3. **Agnes AI API 預設值與 App 內申請教學**
   - 依 `F:\EngRemeber\src\views\GuideView.vue` 與 `F:\EngRemeber\src\services\ai.js` 設定預設常數：
     - `DEFAULT_LLM_BASE_URL = "https://apihub.agnes-ai.com/v1"`
     - `DEFAULT_LLM_MODEL = "agnes-3.0-flash"`
     - `AGNES_CONSOLE_URL = "https://agnes-ai.com"`
   - 全新安裝（DataStore 尚無 `llm_base_url`／`llm_model` 鍵值）自動帶入 Agnes 預設網址與模型；既有使用者已儲存的自訂端點完全保留，且維持 `connectionVerified = false` 與未設定 API Key 前不主動發送請求。
   - 新增 `AgnesApiGuidePage.kt`（比照 `DiagnosticsPage` 作為設定分頁子畫面並支援 `BackHandler`），提供四步驟申請導覽、複製 Base URL／Model、開啟官網連結、「一鍵套用 Agnes 預設」、注意事項（含 `agnes-2.5-flash` 2026/11/30 停用提醒與 Keystore 加密說明）及 401/403/404/逾時排除。
   - `SettingsPage` 的「AI 模型與連線」卡片新增「Agnes API 申請教學」與「套用 Agnes 預設」按鈕。
4. **三版本 ABI 分包（`arm64-v8a`／`armeabi-v7a`／`universal`）＋ 依 ABI 自動更新**
   - `app/build.gradle.kts` 移除 `defaultConfig.ndk.abiFilters`，改啟用 `splits.abi`（`include("arm64-v8a", "armeabi-v7a")`, `isUniversalApk = true`），維持不修改 release 簽章與權限策略，並升級至 `versionCode = 55`、`versionName = "1.1.3"`。
   - `AppUpdateChecker.parseLatestRelease(payload, supportedAbis)` 依裝置 `Build.SUPPORTED_ABIS` 順序優先匹配同 ABI release APK，找不到時回退 `universal` 或舊版單一 `app-release.apk`，避免在無通用版時誤選不相容 ABI 供下載。
   - `.github/workflows/build-release-apk.yml` 驗證、列印 SHA-256、上傳 artifact 並發布三個簽章 APK；發布時優先上傳 `app-universal-release.apk`，確保 1.1.2 以前舊版更新器於 32/64 位元裝置皆能安全升級。

## 驗證計畫

- `.\gradlew.bat --no-daemon test lint assembleDebug assembleRelease`
- 新增單元測試：
  - `ListeningCueSynthTest`（取樣長度、淡入淡出防爆音、音量峰值不破音）
  - `VoiceOrchestratorTest`（`prepareSession` 預熱與 `hasActiveExternalMedia() == false` 不誤送暫停）
  - `AssistantSettingsTest`（Agnes 預設值）
  - `AppUpdateCheckerTest`（`arm64-v8a`、`armeabi-v7a`、`universal`、模擬器多 ABI、舊版單檔與無相容 ABI 案例）
- 獨立 `research` subagent 依 `.agents/skills/review-changes/SKILL.md` 審查變更並修正問題。
- MuMu `vmindex 0`（`arm64-v8a`）安裝 `app-arm64-v8a-debug.apk` 煙霧驗證並截圖確認設定頁與 Agnes API 教學頁。
- 真機待驗項目（不可由單元測試或模擬器替代）：提示音實際響度與防自收音、喚醒到開始收音實測體感延遲、Agnes 真實 API Key 連線、32/64 位元實機自動更新挑選對應 ABI APK。
