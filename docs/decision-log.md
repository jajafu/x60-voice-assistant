# Decision Log

## M0（2026-09-22）

- 固定 `targetSdk 35`，採單一 `app` module 與 Version Catalog。
- 前景服務在 M0 即宣告 `microphone` 類型，以驗證正式架構的權限與啟動限制；服務本身不建立任何音訊物件。
- 麥克風服務只由可見 Activity 中的使用者操作啟動，且使用 `START_NOT_STICKY`。
- API 33+ 將通知權限視為產品啟動條件，確保常駐服務通知可由使用者看見與停止。
- 電池最佳化只使用標準狀態 API 與標準設定入口，不依賴 vivo 私有 Component。
- M0 不實作 BootReceiver；開機提醒延後到規格排定的 M4，且永不由開機廣播直接啟動 microphone FGS。

## M1（2026-09-22）

- `VoiceForegroundService` 是 AudioCaptureEngine、sherpa KWS、提示音與 WakeLock 的生命週期總擁有者；`AudioRecord` 只能由 `AudioCaptureEngine` 建立及釋放。
- 固定 16000 Hz、mono、PCM16、20 ms frame；先用 `VOICE_RECOGNITION`，只有初始化或開始錄音失敗才完整 release 後改用 `MIC`。
- Audio Thread 設為 `THREAD_PRIORITY_URGENT_AUDIO`，只 blocking read、時間戳、enqueue 與原子計數；sherpa 在獨立執行緒消費固定 50-frame queue，滿時丟最舊 frame。
- M1 初始策略由 Service 全程持有 non-reference-counted `PARTIAL_WAKE_LOCK`；後續需以完整 8 小時測試比較無全程 WakeLock 的結果。
- 提示音採 `ToneGenerator.TONE_PROP_ACK`，不初始化或呼叫 TTS。
- sherpa-onnx runtime 鎖定 `1.13.8`；官方 AAR 由固定 release URL 解析，並限定 APK 只含 `arm64-v8a`。
- KWS 模型固定為 `sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20` 的 chunk-16 INT8 encoder／joiner組合。模型不提交 Git，由 provisioning script 驗證 archive 與逐檔 SHA256 後放入 ignored assets。
- `zh-en-3M-2025-12-20` 的 ModelScope repo 自 2026-10-08 標示 Apache-2.0；但 sherpa-onnx GitHub archive 未附授權檔，且 archive 內 ONNX／`tokens.txt`／`en.phone` 與訓練資料的授權範圍尚待上游明確確認（追蹤 [#3802](https://github.com/k2-fsa/sherpa-onnx/issues/3802)）。不可把 runtime 的 Apache-2.0 自動套用到模型；上游確認前不公開散布含此模型的 APK。
- sherpa 公開 `KeywordSpotterResult` 不提供 confidence；診斷頁 Score 顯示 configured keyword boosting score 1.5 並明確標示不是 confidence，threshold 固定 0.25。
- Ring Log 只存在記憶體，固定 200 筆，欄位去除換行並限制 160 字元；不記 PCM、tokens、硬體識別碼或任意 exception message。

## M2（2026-09-22）

- `VoiceOrchestrator` 是唯一狀態切換者；Service 擁有 SupervisorJob、Audio、sherpa handle、LLM、TTS 與 WakeLock。
- VAD 使用官方 Silero model；ASR 選 small streaming Zipformer CTC 作 X60 預設，standard 候選只保留 benchmark provisioning。
- 大型 ASR model 放 App Private Storage，載入前逐檔 SHA256；簡繁轉換只改顯示及送出文字，不改原始診斷 hash。

## M3（2026-09-22）

- OpenAI-compatible Provider 使用 OkHttp 4.12.0：5.5.0 的 Android artifact 要求 compileSdk 37，與固定 SDK 35 衝突，因此選擇相容的固定版本。
- Provider 不控制 TTS；SSE 經嚴格 JSON parser、`[DONE]` 驗證與有界句子 queue。任何錯誤只結束 session，不重建 AudioRecord。
- API Key 由 Android Keystore AES-GCM 保存；URL 與其他非敏感設定使用 DataStore。Release network security 明確拒絕 cleartext。
- TTS 先找 zh-TW 離線 voice，再找 zh-CN；提示音與 TTS 都取得 transient-may-duck Audio Focus，播放時 AudioRecord 已停止。

## M4（2026-09-22）

- Follow Up 預設 10 秒，使用 monotonic clock；偵測到 speech 的第一個 frame 直接交給 ASR，避免字首遺失。
- Audio 復原採 0、1、2、4、8、30 秒上限；10 分鐘第 6 次失敗進 ERROR。TTS died 僅重建一次，之後降級顯示文字。
- BootReceiver 只發通知，PendingIntent 只開啟 Activity；仍需使用者按啟動才建立麥克風。

## M5（2026-09-22）

- 設定、控制、診斷集中於可捲動 Material 3 控制中心；互動元件至少 48 dp，狀態以文字而非只靠顏色表示。
- 診斷匯出省略完整逐字稿、回答、API Key、Authorization 與 URL path/query，只保留長度、hash、host、計數與安全錯誤碼。

## rc23（2026-09-28，Issue #7）

- 回答思考與 TTS 朗讀期間重新啟動既有單一 AudioRecord，只執行現有 KWS；再次聽到喚醒詞時取消舊 LLM 串流與 TTS，保留音樂／鬧鐘的暫停狀態，播放既有「我在」後清除音訊 queue，再進入完整 VAD／ASR。
- 沿用音樂外放時的喚醒取捨，不新增 AcousticEchoCanceler 或短暫抑制窗。回答自身說出或近似喚醒詞可能觸發新一輪聆聽，使用者已接受此風險；X60 實際音量下的召回與誤觸仍須真機驗收。

## rc25（2026-09-28，Issue #11）

- 喚醒詞是新話題的邊界：由 `IDLE_KWS` 進入的 `WakeDetected` 會先清空 `ConversationHistory`，只有同一輪 Follow Up 視窗內的追問才延續上下文。修正實測「問完一個話題後，後續問題仍持續回答舊話題」——原因是 `ConversationHistory.clear()` 從未被呼叫，歷史會累積整個服務生命週期。已由使用者在真機把 `Context Turns` 設為 0 確認症狀消失，據此定位為上下文殘留而非 Provider 品質。
- `contextTurns` 語意不變（同一個連續話題內最多保留幾輪），預設仍為 6，只是不再跨喚醒詞保留；使用者已決定不變更預設值。
- `followUpSeconds` 預設由 10 秒改為 3 秒，讓「只保留 Follow Up 視窗內那一輪」的邊界與實際口語對話節奏相符。既有安裝若已存過此設定則維持原值，不做資料遷移。
- 不在 `DEFAULT_SYSTEM_INSTRUCTION` 加「不要延續舊話題」一句：使用者決定不修改預設 system instruction，後續若仍有黏話題再評估。

## rc26（2026-09-29，Issue #12）

- 使用者回報：播放音樂中喚醒小助手，等候一段時間沒回應、音樂恢復後不久又傳出語音 TTS 回覆。靜態分析找到 `beginAudioRecovery` 是唯一把「恢復暫停的鬧鐘／音樂」排在「取消 LLM 串流並停止 TTS」之前的出口，其餘五條結束路徑順序都相反。改為先 `releaseSessionResources()` 再恢復，並加上回歸測試。
- 已用測試證實：修正前在 TTS 朗讀中注入音訊失敗，恢復音樂的當下 TTS 尚未被停止（`朗讀前=7，恢復時=7`）；修正後該測試通過。
- 本次只處理順序，不改喚醒流程、暫停／恢復音樂的策略、TTS 重試或音訊失敗的復原策略。
- 尚未處理、需另行決定：`handleWakeDetected` 把喚醒回應「我在」排在暫停鬧鐘與暫停音樂之後，而這兩者都是跨行程媒體往返（最壞約 4–5 秒靜默），且期間說的話會被 `frameQueue.clear()` 丟棄；`MusicCabinController.pauseForVoice` 在未確認暫停成功時仍回傳 `true`。這兩項需先取得 vivo X60 的診斷 Ring Log 才能確認是否為使用者當次的主因。

## rc27（2026-09-30，Issue #14）

- 使用者回報 TTS 聲音比音樂小聲。以 vivo X60 實測釐清：`dumpsys audio` 的播放器紀錄顯示 TTS 的 AudioTrack 是 `usage=USAGE_MEDIA content=CONTENT_TYPE_SPEECH`，uid 10064（`com.vivo.aiservice`），也就是 TTS 與音樂共用 STREAM_MUSIC 同一個音量級別（該機為 10/15）。**不是音量路由問題，是引擎輸出增益較低。**
- **開發者決定（rc27）**：`AndroidTtsEngine` 從未設定輸出音量，改為每個語句帶 `TextToSpeech.Engine.KEY_PARAM_VOLUME`；`TextToSpeech.setVolume()` 並非公開 API，因此不採用。Android 標示此參數範圍為 0.0–1.0，超過 1.0 是否放大取決於引擎，設定預設維持 1.0 以維持既有行為。
- 同時補上設定頁一直缺少的 TTS 引擎與 voice 選擇器：`ttsEngine` 與 `ttsVoice` 兩個欄位自 M3 起就存在於 `AssistantSettings` 與 `SettingsRepository`，但設定頁沒有任何 UI 可以編輯，使用者只能靠系統「文字轉語音輸出」頁面變更。新增 `TtsEngineCatalog` 讀取引擎清單（PackageManager）與 voice 清單（需綁定引擎，帶 4 秒逾時），排序與 `selectVoice` 的自動選擇一致。
- **不變更**：`USAGE_MEDIA` 不改成 `USAGE_ASSISTANT`（會連帶影響 requestAudioFocus 與喚醒回應、鬧鐘朗讀的混音行為，範圍過大）；不自動下載第三方語音包（沿用 `docs/known-issues.md` 既定設計）；未新增任何權限。
- 引擎清單讀不到語音資料時維持原行為：記 `TTS_ENGINE_MISSING` 並只顯示文字。

## rc28（2026-09-30，Issue #14 + Issue #15 整合）

- **開發者決定**：rc27（TTS 音量／音調選擇，PR #13）與 rc27（語音導航 Google 地圖，PR #15 / PR #16）原本各自獨立開發、互相不知情，兩邊都把版本設成 `rc27` / `versionCode 31`。整合時由本合併PR 統一升為 `1.0.0-rc28` / `versionCode 32`，避免 Android 因 versionCode 相同拒絕覆蓋安裝。
- 兩條分支都從 `main` 開出，重疊 6 個檔案；實際只有 `AssistantSettings.kt` 產生內容衝突，且是雙方各自新增不同欄位，保留兩邊即可。合併時另發現自動合併在該檔留下重複的 `/**`，造成巢狀註解破壞解析並產生一整串假的「Unresolved reference」錯誤；移除重複行後即恢復。其餘 5 個檔案自動合併結果正確（DataStore key 無撞名、兩邊 UI 都在、所有新欄位都有對應的 `normalized()` 夾限）。
- 路由順序為 關閉 → 提醒 → 音樂 → 導航 → LLM，導航插在音樂之後、LLM 之前，兩者沒有觸及同一組詞彙。
- 本次只做整合與版號統一，**未修改兩個功能的任何行為**。rc27 的 TTS 音量假設仍未在真機驗證，見 `docs/known-issues.md`。

## rc29（2026-09-30，Issue #16）

- 使用者在 vivo X60 實測後回報 TTS 音調清單太長（該機引擎回報 30 個以上語言），要求只保留繁中與簡中。
- **開發者決定**：只縮限**設定頁顯示的清單**，不嘗試刪除引擎內建的 voice。引擎沒有提供刪除 voice 的 API，而且保留全部 voice 才能在中文語音損壞時由系統層改用其他語言。引擎若完全沒有中文 voice，仍顯示完整清單而非空白。
- **修正一個只有真機才發現的缺陷**：`AndroidTtsEngine.selectVoice()` 原本以 `locale.country` 比對 `zh-TW`／`zh-CN` 來優先繁中與簡中，但 vivo 引擎回報的是**以書寫系統標記**的 `zh-Hant`／`zh-Hans`，其 `country` 為空字串，導致那兩條規則永遠不成立，只能靠最後的「任何中文」fallback 僥倖命中。這次改成以 `Locale.forLanguageTag` 取 `language` 與 `script`，同時相容書寫系統與地區兩種標記（`zh-Hant`、`zh-TW`、`zh-HK`、`zh-MO` 視為繁中）。
- 設定頁排序與自動選擇改為共用同一套規則（繁中優先、離線優先、名稱），避免清單第一個與實際被選中的不一致。
- 測試樣本改用 vivo 引擎實際回報的 locale 樣式（`zh-Hant`／`zh-Hans`），先前使用 `zh-TW` 的樣本無法涵蓋這個缺陷。

## rc30（2026-10-02，Issue #20）

- **開發者決定（語意）**：「音量調到 50」的 `50` 定義為**百分比**，目標級別 = `round(0.50 × 裝置上限)`，不在解析階段假設固定格數。這樣換手機不必改程式，回話會報出實際級別與上限。超出 0–100 的輸入夾到邊界而不是整句作廢，避免落回 LLM 亂猜。
- **開發者決定（範圍）**：第一輪**只做 `STREAM_MUSIC`**。鈴聲與通知不納入，因為 vivo 勿擾模式的行為差異會放大驗收範圍。
- **開發者決定（下限）**：語音可調整的音量下限設為 **2 格**。rc27 已實測 TTS 與音樂共用 `STREAM_MUSIC`，壓太低會讓小助手自己的回話與喚醒提示音一起變小聲。要求比下限更低時**不執行**，改為回報已到下限，不調成音量 0。
- **API 選擇更正**：`AudioManager.setStreamVolume()` 是公開 SDK API，且同樣使用 `MODIFY_AUDIO_SETTINGS`；先前將其記為 `@SystemApi` 是錯誤。本版仍沿用已實作的 `adjustStreamVolume(±1)` 逐格路徑，逐格提示音副作用與是否改用公開 setter 留待 review／真機驗收決定。相對音量**刻意不用** `adjustSuggestedStreamVolume`：它會依當下有焦點的播放器決定調整哪個 stream，沒有音訊焦點時可能落到 `STREAM_MUSIC` 以外，與「只動媒體音量」的範圍不符。
- **開發者決定（PR #21 review 時）**：不提供語音靜音／解除靜音選項。因此 `VolumeCommand` 僅保留 `Up`／`Down`／`SetTo(percent)`，相關解析分支、AudioManager 呼叫、回覆與測試皆移除。使用者可透過 Android 系統控制靜音。
- **PR #21 code review 修正**：逐格路徑第一步也必須比較目前級別與目標級別來選方向；已將方向規劃抽至 `VolumeTargetPolicy.adjustmentStepsTo()`，並以單元測試覆蓋上調、單格下調與多格下調。
- **開發者決定（PR #21 code review）**：相對調整一律一格，「音量調高一格／兩格」是格數不是百分比，解析比對時排除「格／级／級／个／個」等量詞。
- **開發者決定（PR #21 code review）**：解析只收「要求改變」的說法，移除「有點大／有点大／有點小／有点小」四個描述性詞，避免使用者只是在描述現況卻被反向操作；「音量大一點」仍因含「大一點」照常解析。
- **開發者決定（PR #21 code review）**：語音只處理音量與聲音。亮度、螢幕、屏幕、背光等詞一出現就整句不處理，因此「亮度調到最大」不會命中「調到最大」而誤改媒體音量；最大／最小的無名詞說法只保留「最大聲／最小聲」白名單。
- **開發者決定（PR #21 code review）**：調整後讀回 `getStreamVolume()`，只有讀回值等於目標才回報「音量已調到」，否則回報實際級別並標為未套用。
- **vivo X60 實測後的修正**：rc30 的 `adjustStreamVolume(STREAM_MUSIC, ±1)` 呼叫有送達系統，但音量級別沒有改變；目前實作改用公開 SDK 的 `setStreamVolume()` 一次設定目標，並在診斷頁記錄 current／target／readBack／max／fixed。此修正仍需用新 APK 在 X60 驗收。`WRITE_MEDIA_AUDIO` 是媒體檔案寫入 AppOp，與此操作無關；本功能使用 `MODIFY_AUDIO_SETTINGS`。
- **修正版 X60 驗收結果（2026-10-02）**：新 APK 的 `UP` 指令解析成功，呼叫 `setStreamVolume()` 後仍為 `current=10 target=11 readBack=10 max=15 applied=false fixed=false`。`MODIFY_AUDIO_SETTINGS` 已授予，`AUDIO_MEDIA_VOLUME` 為 allow；setter 在本機也無效。
- **使用者核准的範圍擴充（本對話，2026-10-02）**：使用者同意加入 Accessibility Service 作為 X60 fallback。服務只接收 `com.android.settings` 的視窗事件，在 Android「聲音與震動」頁定位「媒體」SeekBar，設定後返回；不保存或上傳 UI 文字。需要使用者在系統無障礙設定中親自啟用。
- **X60 無障礙 fallback 追測（2026-10-02）**：使用者回報多輪對話中只有一次「音量調到 50」成功。診斷顯示服務已啟用且手勢完成，但 `setProgress=false`；失敗的 100% 案例讀值為 `current=8 target=15 readBack=8 max=15`，SeekBar bounds 為 `150..1035`，range 為 `0..600`。bounds 含左右 thumb travel inset，舊版用整個 bounds 線性映射，使中間點可成功、端點落在實際軌道外。已改用依 SeekBar 高度估算的軌道內縮座標並重新安裝；端點語音操作仍待 X60 複測，不宣稱已通過。
- **與原 Plan 的偏離**：新增最大／最小聲映射到 `SetTo(100)`／`SetTo(0)`，避免這兩種常見說法落回 LLM 被假稱已完成；語音音量下限策略仍會阻止實際調到低於 2 格。
- **路由順序**：關閉 → 提醒 → 音樂 → 導航 → 音量 → LLM。音量插在導航之後，兩組詞彙沒有交疊；提醒路由雖帶數字優先級更高，但沒有裸數字規則，單元測試鎖住「音量調到50」不會被提醒路由吞掉。
- **回話文字集中於 `VolumeReply`**，並用單元測試鎖住「不可用或未改動時不得出現『音量已調到』」，呼應 `docs/phone-control-plan.md` §4.1 不虛報成功的原則。
- **本輪未做真機驗收**：依開發者指示先做 code review。`test`、`lint`、`assembleDebug` 通過；MuMu smoke 與 vivo X60 驗收均未執行，見 `docs/known-issues.md`。

## 2026-10-02：X60 鎖屏語音音量改用 ADB shell helper

- 使用者回報鎖屏時無障礙音量輔助仍無法控制；確認舊執行器在 AudioManager 寫入無效後會開啟系統設定頁，鎖屏時停在 `TIMED_OUT`。因此移除 Accessibility Service 的 Manifest 註冊與調用路徑。
- 使用者先前已明確要求每次重開機後用電腦 USB/ADB 重新啟用。X60 上 `cmd media_session volume --stream 3 --set N` 以 shell UID 執行可改變 STREAM_MUSIC；改採每次開機由 PowerShell 腳本透過 ADB 啟動的狹窄 app_process helper。它僅讀取 app-specific request 檔、驗證 nonce／時間／數值，固定呼叫 media_session 設定音量並讀回；不使用 Shizuku、root 或 Accessibility，也不接受任意命令字串。
- helper 未啟動時，App 明確回報需由電腦啟動；不再打開音效設定頁。重開機會終止 helper，使用者需再次連接 USB 執行 `scripts/start-x60-volume-helper.ps1`；可由 `scripts/stop-x60-volume-helper.ps1` 手動停止。
- 目前 `test`、`lint`、`assembleDebug` 通過。X60 在安裝前從 ADB 斷線，尚未確認 app_process 載入 APK、持續運作或鎖屏語音操作；真人鎖屏驗收未通過／待執行。

## 2026-10-04：移除 ADB shell helper，回到純 AudioManager

- 依使用者要求移除 ADB shell helper（含 `VolumeAdbShellBridge`、`VolumeAdbShellDaemon`、`VolumeShellProtocol`、啟動／停止腳本與診斷頁 helper 狀態），回到純 `AudioManager` 方案：相對調整用 `adjustStreamVolume(STREAM_MUSIC, ±1)`，絕對音量用 `setStreamVolume()`。
- 診斷頁保留「音量指令／音量實測」（current／target／readBack／max／applied／fixed＋path），未生效時仍如實回報。
## 1.0.5（2026-10-15，Issue #29）

- **開發者決定（範圍）**：MusicCabin 走新的公開語音通道（有序廣播），一次呼叫、對方回什麼就說什麼。舊媒體連線只留給非 MusicCabin 播放器與車機 fallback；舊版 MusicCabin 沒有新通道時提示更新，不留舊路備用（本對話已確認）。
- 新增 `PlayArtist`（只講歌手）、`RepeatAll`（全部循環）、`RepeatState`（查循環模式）三種本機指令；「想聽周杰倫的歌」這類結尾是「的歌／的歌曲」的短名字走歌手播，結尾是歌名的不受影響。
- 收藏／循環不再要求小助手的通知權限，改由音樂 App 的隱私開關管；被擋下時指引用戶去音樂 App 開設定。rc19「喜愛清單送出就不檢查」的例外在新通道退役：改播、收藏、循環都有明確回傳才說成功。
- 暫停／恢復／關閉音樂同樣走通道；空隊列按播放時對方改播喜愛，回話照喜愛的說法。
- 版號 `1.0.5`／`versionCode 39`。`test`、`lint`、`assembleDebug` 通過；X60 真機語音驗收待補做。
## 1.0.6（本對話，使用者核准：改由雲端硬碟下載模型＋App 內更新）

- X-ASR 改由 App「模型」頁按鈕從使用者雲端硬碟下載（單次下載、無續傳，失敗重按；下載中可取消，啟動服務會被擋下直到完成），下載後維持逐檔 SHA256 解壓安裝；APK 不再內建，`prepare-bundled-xasr.ps1` 已停用，release workflow 不再呼叫它。
- App 開啟檢查 GitHub releases 有無新版，有就在 App 內下載 APK（比對 release 檔大小）並叫起系統安裝，不跳瀏覽器；需「安裝未知應用」授權。限制：倉庫目前私有且零 releases，檢查一律 404 靜默；需設為公開並發 release，整條更新路徑才會動、才能真機驗收。
- 版號 `1.0.6`／`versionCode 40`。`test`、`lint`、`assembleDebug` 通過；模型下載→解壓→安裝、App 內更新安裝、MuMu 與真機語音驗收待補做。
## 1.0.7（本對話，使用者核准：修好 release APK 缺 VAD 模型）

- 使用者實測發現 release APK 按下「啟動語音助理」後沒有反應；診斷頁「最後錯誤」顯示 `VAD_INIT_FAILED`。核對 APK 內容確認 `assets/models/vad/silero_vad.onnx` 從未進入 CI 產物：release workflow 只執行 `prepare-m1-kws-assets.ps1`，而 VAD 一直是由 `prepare-m2-model-packs.ps1` 準備、該腳本未被 workflow 呼叫。Debug APK 因本機 assets 目錄已有該檔而正常，所以先前沒被發現；已發佈的 v1.0.6 APK 在任何手機都會啟動失敗。
- 新增 `scripts/prepare-vad-asset.ps1` 專責下載並校驗 Silero VAD；release workflow 改為同時執行 KWS 與 VAD 兩支腳本；`prepare-m2-model-packs.ps1` 改呼叫同一支腳本，URL／SHA256 只有一份。`app/build.gradle.kts` 新增 release 專用建置前檢查 `verifyReleaseModelAssets`（掛在 `preReleaseBuild`），缺 KWS／VAD 資產就讓建置失敗；debug／`test`／`lint` 不受影響。
- 已發佈的 v1.0.6 release 標記為 pre-release，避免下載到無法啟動的 APK；改以 1.0.7 取代。
- 版號 `1.0.7`／`versionCode 41`。`test`、`lint`、`assembleDebug` 通過；release APK 內容與真機啟動驗收見 Issue #36。
## 1.0.8（本對話，使用者核准：「照舊可先裝」方案＋review-loop 流程）

- 辨識引擎選擇改為：明確設定的雲端 Whisper 最優先 ＞ 系統語音辨識（啟動時探測）＞ 已下載的 X-ASR ＞ 全部不可用才報 `ASR_MODEL_INVALID` 並提示到「模型」分頁下載。使用者方向：系統可用就優先用，X-ASR 從「必下載」改為「可先裝的後備」，大部分手機不必下載 136 MB 模型。
- 系統引擎（`SystemSpeechRecognizerEngine`）不接受外部 PCM、只能自己開麥，因此新增 `takesOverMicrophone` 標記：進入聆聽前共用 AudioRecord 先停用、整句從 LISTENING 直接交逐字稿（`VoiceStateMachine` 新增 LISTENING→ROUTING）。等待語音／單句上限沿用 VAD 設定（預設 5 秒／20 秒），逾時視為沒聽到回待喚醒；忙線、權限與 client 類錯誤才記 `ASR_RUNTIME_FAILED`。
- 不做現場自動下載後備模型：兩條路都不可用時維持「拒絕啟動＋提示下載」；「模型」分頁下載按鈕照舊，文案不再聲稱「啟動服務前必須先完成下載」。目前無「停用系統辨識偏好」開關；使用者如要完全不上傳的路徑，系統探測通過時系統辨識仍會優先（風險已寫入 privacy.md，真機服務差異大時再考慮開關）。
- 探測機制（真機 debug 後定案）：API 33+ 用 `SpeechRecognizer.checkRecognitionSupport` 直接問辨識服務支不支援候選中文語言；API < 33 或新版 API 沒答案時，退回 `ACTION_GET_LANGUAGE_DETAILS` 有序廣播讀 `EXTRA_SUPPORTED_LANGUAGES`（要帶 `FLAG_RECEIVER_INCLUDE_BACKGROUND`，且判準是 extras 有沒有語言清單、不是 result code）。**兩個來源都問不到時不再擋掉系統這條路**：只要裝置有辨識服務就先信任它，把未驗證原因記進 ring log `SYSTEM_ASR_UNVERIFIED`，成敗由執行中的辨識請求決定；只有來源明說不支援中文才判 `chinese-unsupported`。理由：2026-10-19 在 vivo X200s／Android 16 實測，預設辨識器 `com.google.android.tts/…GoogleTTSRecognitionService` 對 `checkRecognitionSupport` 回 `ERROR_CANNOT_CHECK_SUPPORT`（14），語言詳情廣播只回 Google 私有的 `com.google.recognition.extra.OFFLINE_*`（protobuf `byte[]`、沒有文件化 key），嚴格要求「先問到中文」會讓系統辨識在這種裝置（含 Google 辨識器）完全不能用。使用者在對話中核准放寬（選「放寬：有服務就用」）。
- 版號 `1.0.8`／`versionCode 42`；驗證與驗收狀態見 Issue #38、known-issues 與 testing.md（vivo X200s 真機已確認探測通過並選用系統引擎；實聽逐字稿等項目仍待驗收）。
## 1.0.1（2026-10-05，Issue #24）

- **開發者決定（版號）**：不再使用 `1.0.0-rcN` 候選版號。從本版起為 `1.0.1`／`versionCode 35`，後續行為變更的 APK 依序為 `1.0.2`、`1.0.3`…直到另行決定。`versionCode 35` 高於各分支已用的 34（含 Issue #20 的 rc30），覆蓋安裝不會被 Android 拒絕。
- X-ASR 同音錯字加 LLM 校正（Typeless 兩段式）：本機 Router 全 miss 才打一次 LLM（`temperature 0.0`、固定 JSON），命中導航／音樂就轉回既有本機 Executor；`AssistantSettings.llmCorrectionEnabled`（預設 true）在 LLM Provider 卡片有開關，關閉即回舊行為。校正 prompt 是程式常數，不受 DataStore 舊值影響。

## 1.0.10（2026-10-20，本對話，使用者核准：補齊 MusicCabin 風格的 App 內更新 UI 與續傳）

- 「設定 → App 更新」固定顯示目前版號、啟動檢查結果與手動檢查入口；自動啟動檢查比照 MusicCabin 使用兩小時記憶體快取，手動按鈕才強制重新請求。查到新版時可在設定頁或對話頁橫幅下載、繼續下載，完成後按「安裝更新」開啟系統安裝器。
- 更新檔以版本標籤分開暫存；網路中斷或取消會保留 `.part`，下一次使用 HTTP Range 續傳並重試。缺少「安裝未知應用」授權時，下載仍可完成，再由 App 引導授權。
- 版號 `1.0.10`／`versionCode 44`。`test` 通過；lint、assembleDebug 與真機 App 內更新驗收待完成。

## 1.0.9（2026-10-20，本對話，使用者核准：下載來源改回官方＋移除雲端 ASR）

- X-ASR 下載來源由使用者私人 Google Drive 改回 sherpa-onnx 官方 GitHub release 的同一個壓縮檔（`sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2`，136,396,739 bytes、SHA256 `5d02c36d7b44e886b7c8f0d8e051f8713acab96c264bb6ef9e718be39a6a2224`）。理由：私人雲端硬碟將刪除；原檔案即官方 release 產物，HTTP HEAD 大小與官方 Release API 的 digest 均吻合。下載完成後仍先驗證大小與 SHA256 再解壓，失敗即中止，不會安裝錯誤模型。
- 移除「模型」頁的雲端 ASR（Whisper）設定與整條程式路徑：`CloudSpeechRecognizerEngine`、`OpenAiAudioTranscriptionClient`（含 `AudioTranscriber`）、`cloudAsrEnabled`／`Model`／`Language`、啟動時的雲端優先分支、診斷 `cloud_asr` 行；引擎選擇回到「系統語音辨識優先，系統不可用才用已下載的 X-ASR」。雲端 TTS 保留。理由：系統辨識已可優先使用，雲端 ASR 的 spike 不再需要。
- 升級相容：舊 DataStore 的 `cloud_asr_*` 鍵留在裝置但不讀取；既有 X-ASR 模型檔與舊版模型選擇遷移不變。原 `CloudSpeechRecognizerEngine.pcmToWav` 僅測試使用，移到測試 source set 的 `audio/TestWav.kt`。
- 版號 `1.0.9`／`versionCode 43`。`test`、`lint`、`assembleDebug` 通過；真機驗收項目見 testing.md 與 known-issues。

## 1.0.11（2026-10-21，本對話，使用者核准：移除「模型」頁雲端語音／雲端 TTS）

- 移除「模型」頁的「雲端語音（spike）」與「雲端 TTS」區塊，並整條移除雲端 TTS 程式路徑（含對應測試 `CloudAudioSettingsValidatorTest`、`OpenAiAudioSpeechClientTest`、`WavAudioGainTest`、`WavPlaybackSettingsTest`、`RiffWavTest` 與僅測試用的 `audio/TestWav.kt`）：`CloudTtsEngine`、`OpenAiAudioSpeechClient`、`CloudAudioSettingsValidator`（含 `validateTts`）、`RiffWav`、`WavAudioGain`、`WavPlaybackSettings`（後三者僅雲端 TTS 使用）、`cloudTtsEnabled`／`Model`／`Voice`／`audioBaseUrl` 設定欄位與 DataStore 鍵、`AndroidKeystoreSecretStore.Scope.AUDIO`、`VoiceErrorCode.AUDIO_CONFIG_INVALID`、診斷匯出的 `audio_provider_host`／`cloud_tts` 行、模型頁與主活動的 Audio Key 輸入／刪除／測試流程。TTS 回到純系統引擎；「測試語音」與 TTS 播放失敗重建（`speechOutputFactory`）保留，重建時一律用 `AndroidTtsEngine`。
- 動機：雲端 TTS 只是 spike、預設關閉且從未完成真機驗收，使用者明確要求移除 UI 與殘留程式。1.0.9 移除雲端 ASR 時曾保留雲端 TTS，本版一併收掉。
- 升級相容：舊 DataStore 的 `cloud_tts_*`／`audio_base_url` 鍵留在裝置但不讀取（比照 1.0.9 處理 `cloud_asr_*` 的慣例）；舊 Audio Key 加密檔（`secrets/audio_api_key.v1.json`）不再被讀取，「清除私人資料」會一併刪除該檔與暫存檔，Keystore 內舊 audio alias 不再使用。既有 LLM 設定與驗證狀態不受影響。
- 版號 `1.0.11`／`versionCode 45`（行為變更，依 DEVELOPMENT.md 版本規則遞增）。

## 1.0.12（2026-10-21，本對話，使用者核准：更新檢查改回主倉庫）

- 更新檢查 URL 由舊架構的公開倉庫 `jajafu/x60-voice-assistant-releases/releases/latest` 改回主倉庫 `jajafu/x60-voice-assistant/releases/latest`。主倉庫已開源，App 未登入即可查詢，不需要（也不該再）把 APK 搬到另一個公開專案。1.0.11 真機收不到更新即為此造成：workflow 的「發佈到公開 releases 專案」步驟因 `RELEASES_REPO_TOKEN` 未設定而靜默跳過，公開倉庫始終沒有 release。
- 移除 `build-release-apk.yml` 的「Publish APK to public releases repo」步驟與 `RELEASES_REPO_TOKEN` 密鑰依賴；release 只發佈到主倉庫。同步移除 `docs/release-signing.md` 的 token 設定章節、README 與 ARCHITECTURE 的舊描述。
- 版號 `1.0.12`／`versionCode 46`（行為變更）。

## 1.0.13（2026-10-22，本對話，使用者核准：語音改調音樂 App 音量）

- **開發者決定（範圍）**：MusicCabin 已加入 App 內音量的公開語音指令（`volume_up`／`volume_down`／`volume_set`／`volume_get`，見其 `voice-control.md`）。小助手的「聲音大一點」「小聲一點」「音量調到 80」「現在音量多少」改為走這條通道調整 **音樂 App 自己的音量**。
- **開發者決定（移除舊功能）**：使用者明確要求把 rc30 的「調手機系統媒體音量」整條清掉，並移除「允許語音調整手機音量」開關。理由是 vivo 兩代裝置實測 App UID 的 `AudioManager` 寫入在到達 AudioService 前就被 OEM 丟棄，該路徑已無法使用。清除範圍：`volume/` 套件（`VolumeCommandRouter`／`VolumeCommand`／`VolumeReply`／`VolumeTargetPolicy`／`VolumeActionExecutor`／`AndroidVolumeActionExecutor`）、`VoiceOrchestrator` 的音量路由與 `VolumeActionReady`、`AssistantSettings.voiceVolumeControl` 與 DataStore 鍵、設定頁「語音調音量」區塊、診斷頁「音量指令／音量實測」與 `M1DiagnosticsRepository`／`DiagnosticsExporter` 欄位、Manifest 的 `MODIFY_AUDIO_SETTINGS`。
- **做法**：新增 `MusicVolumeCommandRouter`（沿用原本音量解析：喚醒詞／客套話剝除、繁簡、否定與疑問句拒收、亮度拒收、中文數字、百分比、格數；新增「現在音量多少」等查詢白名單），回傳 `MusicCommand.VolumeUp`／`VolumeDown`／`VolumeSet(percent)`／`VolumeGet`；指定音量要求明確設定動詞（調到／調至／設成／改成／調整為…），命中多個目標時取最後一個，避免「目前音量是 80」誤觸與「音量從 30 調到 80」抓到起點；`MusicCabinVoiceControl` 對應通道命令並解析回傳的 `volume`（0～1）；`MusicCabinVoiceReplies` 優先念音樂 App 的訊息，沒訊息才用回傳音量組句，都沒有就說已送出、不假稱已調到。路由順序為 關閉 → 提醒 → 音樂 → 音樂音量 → 導航 → 校正 → LLM。
- **邊界**：`VolumeSet` 以整數百分比送出（`query=80`）；非 MusicCabin 的播放器不支援此通道，回「不支援用語音調整 App 內音量」且不改動任何音量；「靜音」「取消靜音」不支援；音量指令不觸發音樂暫停／恢復，也不影響小助手自己的 TTS 音量。關閉音樂控制（`musicPackageName` 留空）時沒有音樂執行器，音量指令會回到一般問答，不再有任何系統音量替代路徑。
- **相容性**：舊 DataStore 的 `voice_volume_control` 鍵留在裝置但不讀取（比照既有的孤兒鍵慣例）。APK 移除了 `MODIFY_AUDIO_SETTINGS`（原先只用於已移除的音量功能）。
- **驗證**：`test`（250 項，含新的 `MusicVolumeCommandRouterTest` 與音樂音量路由／回話測試）、`lint`、`assembleDebug` 通過；MuMu vmindex 0（Android 15）覆蓋安裝、啟動、前景顯示正常且無崩潰。受測 commit `87fcdda`，debug APK SHA-256 `B18E0E372854748BC8ADCA5A2346F441D0E4F9BD6F9BA20AA273C05C3B5FD918`。真機與真人語音驗收待補做，見 `docs/testing.md`「語音調整音樂 App 音量（1.0.13，待真機驗收）」。
- **獨立審查**：依 `review-loop` 以三個不同模型只讀審查並逐項處置（B：描述句誤觸／抓錯起點／`volume` 範圍；C：動詞限縮造成的回歸、「15格／一半」設錯值、查詢兜底措辭；D：無高／中問題，補「至」家族動詞與尾語助詞查詢）。D 輪第一次因供應商 rate limit 失敗，原參數重試成功，未替換模型。
- 版號 `1.0.13`／`versionCode 47`（行為變更且交付 APK）。

## 1.0.14（2026-10-22，本對話，使用者核准：修正更新誤報與「太舊」誤判）

- **背景**：使用者在 1.0.13 真機回報三個問題（分析於本對話，未改碼前先確認）：裝完最新版後對話頁仍要求安裝相同版本的更新；設定頁 App 更新回報與安裝版本相同的新版；多筆對話紀錄在 MusicCabin 實際完成播放／調音量的同時出現「太舊沒有語音控制」。
- **根因**：其一，`AppUpdateChecker.checkForUpdate` 的兩小時記憶體快取存的是未過濾的 release（快取命中路徑不重跑 `isNewerVersion`），首次檢查正確回 null 後，快取有效期內每次 `onStart` 都把同一個 tag 當成「新版本」回傳；加上已安裝更新留下的暫存 APK（安裝會殺程序、無法自己清）被 `refreshUpdateDownloadState` 判成「更新已下載完成」，以及每次檢查都重設 `updateIgnored`，讓「稍後」失效。其二，`MusicCabinVoiceReplies.failure` 把廣播逾時（對方冷啟動慢，廣播已送達、動作仍會完成）與「完全沒有接收器」（真舊版）合併成同一句「太舊」。
- **做法**：快取改存過濾後結果並記住計算時的本地版本（版本前進即失效重抓）；每次成功檢查後依暫存檔名的版本標籤與本地版本比對，清除「已安裝版本」的暫存 APK 與 `.apk.part`（`AppUpdateDownloader.removeStaleStagedApks`；較新版本檔與下載中檔案保留，404／檢查失敗不會誤刪可安裝的下載檔）；「稍後」改為記住被忽略的 `versionTag`，自動檢查只在出現不同版本時解除，設定頁手動「立即檢查更新」視為使用者主動關心、會解除同版本忽略（保留反悔路徑），命中被忽略版本的訊息改為如實顯示「已按稍後忽略」。同輪審查（B）另發現並修正既有缺陷：`removeOtherStagedApks` 會把當前版本的 `.apk.part` 當成其他版本刪除，導致續傳功能實際上從未生效，已保留當前目標的續傳檔並補測試。語音通道方面：逾時回「回應逾時，請再試一次」，只有 `no_receiver` 才說「太舊請更新」；逾時後對「重送不會改變結果」的指令（查詢、絕對值音量、循環設定、暫停；`MusicCabinVoiceControl.isRetryableAfterTimeout`）自動重送一次（5 秒上限）；語音暫停的內部路徑逾時時先查 `isMusicActive`（進入前已確認在播，音樂已停即視同暫停成功、照樣排程恢復，避免已暫停的音樂不再恢復），仍在播才重送一次（4 秒）；恢復與停止不重送（已送達的指令遲早生效，且 `play` 對「已在播放」的語義未經 MusicCabin 合約驗證，重送有重播風險）；新增 `M1DiagnosticsRepository.recordMusicVoiceControl`，每次語音通道往返記入 Ring Log 的 `MUSIC_VOICE` 事件（`command`／`status`／`elapsed`）。
- **邊界**：播放／切歌／收藏類逾時不重送，避免重播、跳兩首或「收藏成功」變「已經收藏過了」；恢復與停止的內部路徑同樣不重送（已送達的指令遲早生效），僅逾時重送、送出丟例外（`send_error`）不重送；暫存檔清除以版本標籤比對（不受檢查結果影響），下載中的較新版本檔與續傳檔一律保留；逾時訊息不改變首次逾時上限（語音指令 10 秒、語音暫停 4 秒），暫停重試 4 秒、其他重試 5 秒，重試與 `isMusicActive` 複查是為了把「動作已生效但回覆丟失」轉成確定結果並避免音樂卡在暫停。
- **驗證**：`test`（256 項，含新增的「本地==遠端快取命中」「本地版本前進重抓」「逾時分流回覆」「可重送指令判定」「已安裝版本暫存檔清除」「當前版本續傳檔保留」測試）、`lint`、`assembleDebug` 通過；debug APK SHA-256 `70DB31B8E33C588E4D491F04817728CD5551F59B5504D6892BF781652CD4CEDD`。MuMu vmindex 0（Android 15，arm64-v8a 相容）覆蓋安裝 47→48 成功、launcher 開啟 MainActivity 在前景、程序存活且無該次啟動的致命錯誤（smoke 以 D 輪修正後的最終 build 重跑）。真機驗證（裝 1.0.14 後重開 App、亮屏多次確認不再誤報；冷啟動 MusicCabin 後說「音量調到 10」核對回覆與 Ring Log）待使用者執行。
- **獨立審查**：依 `review-loop` 以三個模型只讀審查並逐項處置。B（`cgu/gpt-5.6-luna`）：快取命中仍解除「稍後」、「回 null 就清檔」會誤刪可安裝暫存檔、`removeOtherStagedApks` 誤刪當前續傳檔（既有缺陷：續傳從未生效）、暫停路徑未納入逾時處理、PROJECT.md 版本未同步——全數修正。C（`nvidia/z-ai/glm-5.3-flash`）：恢復路徑重送 `play` 語義未驗證（撤回重送）、暫停雙重逾時仍卡暫停且最壞延遲變 9 秒（改 `isMusicActive` 複查＋4 秒重送，最壞 8 秒）、按稍後後設定頁「有新版無按鈕」且無反悔路徑（手動檢查解除忽略＋訊息如實顯示）、清理搬 IO 執行緒、補 `send_error` 不重送紀錄、補跑 MuMu smoke——全數修正。D（原定 `opencode/deepseek-v4.1-flash-free` 因免費額度用盡，原參數重試一次仍失敗，依 skill 備援規則改用同名模型 `nvidia/deepseek-ai/deepseek-v4.1-flash`，裸帶無 variant）：無高／中阻擋問題；補暫停逾時誤判反例（自然播畢／手動停止，空佇列恢復可能改播喜愛清單）的 known-issues 與程式註解、按「稍後」後狀態訊息一致性；其餘（`refreshUpdateDownloadState` 既有主執行緒 I/O、無法還原檔名的暫存檔不清、`no_receiver` 同時涵蓋「有接收器但未回 extras」的既有語義）標記不阻擋、維持現狀。
- 版號 `1.0.14`／`versionCode 48`（行為變更且交付 APK）。

## 1.0.15（2026-10-27，本對話，使用者核准：外觀模式設定）

- **背景**：使用者回報畫面顏色一直跟著手機系統的日夜模式切換，希望可以自己指定日間或夜間。
- **使用者決定（本對話提問確認）**：設定頁新增「外觀」三選一（跟隨系統／日間／夜間），預設「跟隨系統」維持既有行為；與其他設定相同走草稿＋「儲存設定」按鈕，存好後畫面立即換色、不需重啟語音服務。
- **做法**：`AssistantSettings` 新增 `themeMode`（只有 `system`／`light`／`dark` 三個合法值，其他值在 `normalized()` 退回 `system`）與 DataStore 鍵 `theme_mode`（讀舊資料預設 `system`）；`VoiceAssistantTheme` 改收 `themeMode` 參數，日間／夜間強制覆蓋、跟隨系統維持 `isSystemInDarkTheme()`；MainActivity 把設定的 `themeMode` 傳入主題（設定流更新即重組換色）；設定頁「App 更新」下方新增「外觀」區塊（三個 `FilterChip`），隨既有「儲存設定」存檔。
- **邊界**：Android 12 以上仍分別套用系統動態色的深／淺色版，低於 12 用內建深／淺色組；服務執行中設定頁仍不可編輯（與其他設定一致）；狀態列圖示顏色由 Activity 主題固定（既有行為，非本次變更）。
- **驗證**：`test`（257 項，含新增的「外觀模式預設跟隨系統、未知值退回系統」測試）、`lint`、`assembleDebug` 通過；debug APK SHA-256 `5B59711BF28EDB3191D353708C290EF4A3ABEE473CEDDA98313F36A5040B3953`。MuMu vmindex 0（Android 15，arm64-v8a 相容）覆蓋安裝 48→49 成功、launcher 開啟 MainActivity 在前景、程序存活、logcat 無致命錯誤；並以 adb 截圖實測 UI：設定頁「外觀」三選項正常渲染（預設跟隨系統）、系統淺色下選「夜間」按儲存立即換深色、改回「跟隨系統」按儲存立即回淺色（測試機已還原為預設）。MuMu 的系統即淺色模式，故「日間」未單獨截圖驗證（與跟隨系統同為淺色，屬同一程式路徑）；真機驗收（含日間與系統切換行為）待補做，見 `docs/testing.md`「外觀模式設定（1.0.15，待真機驗收）」。
- 版號 `1.0.15`／`versionCode 49`（行為變更且交付 APK）。

## 1.0.16（2026-10-27，本對話，使用者核准：移除 X-ASR 模型下載與提醒頁停止鈴聲）

- **背景**：使用者決定只使用手機系統語音辨識，不再需要下載式 ASR 模型；另回報提醒鬧鐘響鈴時除了滑掉 App 無法在畫面上關閉鈴聲。
- **使用者決定（本對話 scope）**：移除「模型」頁的「本機語音模型（X-ASR）」下載卡片與整條 X-ASR 程式；提醒鈴聲響起時「提醒」頁顯示「停止鈴聲」按鈕，未響鈴時不顯示。
- **做法**：刪除 `AsrModelPack`／`AsrModelPacks`（含 Standard／Moonshine pack 目錄）、`OfflineSpeechRecognizerEngine`、`SherpaSpeechRecognizerEngine`、`XAsrDownloadManager`、`BundledAsrInstaller`、`AsrModelDownloadWorker` 與 `ModelPackManager` 的 ASR 目錄／驗證／刪除成員；`VoiceForegroundService` 引擎選擇改為只探測系統語音辨識，探測明說不可用即 `ASR_INIT_FAILED`（`system-asr-unavailable:<原因>`）停止，不再有本機後備；設定移除 `asrModelId` 與 DataStore 鍵 `asr_model_id`（舊鍵留在裝置不讀取），診斷頁只顯示「ASR」實際載入值；刪除已停用的 `scripts/prepare-bundled-xasr.ps1` 與 `scripts/prepare-m2-model-packs.ps1`；一併移除只服務下載／解壓流程的 `commons-compress`、WorkManager 依賴（含 version catalog、Manifest 的 WorkManager 前景服務宣告與 `FOREGROUND_SERVICE_DATA_SYNC` 權限）與無人使用的 `VoiceErrorCode.ASR_MODEL_INVALID`；`LlmTranscriptCorrector` 同音校正保留（對系統辨識逐字稿同樣生效，開關不變）。提醒鈴聲：`ReminderAlarmState` 改為 StateFlow 支撐（`isRinging` 寫入語義不變，新增 `ringing` 供 UI 收集），MainActivity 收集後把 `alarmRinging`／`onStopAlarm` 傳入「提醒」頁，響鈴時在列表頂端顯示紅色橫幅與「停止鈴聲」按鈕，按鈕沿用既有 `AndroidAlarmActionExecutor.stop()` 通道（僅 `isRinging` 時送 `ACTION_STOP`）。
- **相容性**：舊 DataStore `asr_model_id` 鍵不讀不寫、不刪；既有 X-ASR 模型檔不自動刪除（App 內也沒有刪除入口）；KWS／VAD 資產與驗證流程不變。極舊版本若曾把 X-ASR 下載工作排進 WorkManager，本次連同 WorkManager 依賴一併移除後，裝置上的孤兒排程會因找不到 `SystemJobService` 等元件被系統直接丟棄，不會啟動 App 或崩潰（已知、無害的殘留）。
- **驗證**：`test`（含新增 `ReminderAlarmStateTest`）、`lint`、`assembleDebug` 通過；真機項目見 `docs/testing.md`「X-ASR 後備移除與提醒頁停止鈴聲（1.0.16，待真機驗收）」。
- 版號 `1.0.16`／`versionCode 50`（行為變更且交付 APK）。

## 1.0.17（2026-10-30，本對話，使用者核准：語音導航背景直接開地圖）

- **背景**：使用者在車機回報，說「導航到長庚醫院」回話是「請點服務通知上的『開啟地圖』」，但地圖沒開到前景，車機通知被鎖定也看不到，等於沒路可走。
- **根因**：`NavigationAppLauncher` 原設計只在小助手 Activity 可見時直接 `startActivity`，否則不嘗試、把 Intent 交給常駐通知按鈕；車機通知看不到，備案失效。
- **使用者決定（本對話提問確認）**：導航改為背景一律直接嘗試開地圖，並新增「顯示在其他應用程式上層」（SYSTEM_ALERT_WINDOW）權限當保證路徑（Android 官方豁免：取得此權限即可從背景啟動 Activity）；通知按鈕降為最後備案。音樂 App 啟動行為本輪不改（使用者選擇）。
- **做法**：`NavigationAppLauncher.launch()` 移除「僅前景才啟動」閘門，一律嘗試 `startActivity`；小助手在前景或已取得 overlay 權限回 `DIRECT`，兩者皆無仍先嘗試（部分車機 ROM 不執行背景啟動限制），結果無法驗證時回新增的 `DIRECT_UNVERIFIED` 並在回話附授權指引，啟動拋出例外才降級 `geo:` → 通知按鈕。Manifest 新增 `SYSTEM_ALERT_WINDOW`（特殊權限，只能由使用者在系統設定授予，App 不發對話框）；設定頁「導航 App」卡片在未授權時顯示說明與「允許顯示在其他應用程式上層」按鈕（`ACTION_MANAGE_OVERLAY_PERMISSION` 帶套件 URI，不支援時退回 App 詳細設定頁），MainActivity 於 `onResume` 重讀 `Settings.canDrawOverlays()` 更新提示。
- **邊界**：豁免判定用 `Settings.canDrawOverlays()`，不假設車機 ROM 行為；未授權且系統攔截時如實說「畫面沒跳出來就先去授權」，不假稱已開啟；`MusicAppLauncher` 維持原邏輯。
- **驗證**：`test`（254 項，0 失敗 0 跳過）、`lint`、`assembleDebug` 通過；debug APK SHA-256 `481A5BAE42E174431E3CAA5A2F449F40A9E82E17B87784EF25E3E84F54F9D614`。MuMu vmindex 0（Android 15，arm64-v8a 相容）覆蓋安裝 50→51 成功、launcher 開啟 MainActivity 在前景（topResumedActivity）、程序存活、該次啟動 logcat 無致命錯誤（截圖核對主畫面正常）。真機（車機）項目見 `docs/testing.md`「語音導航背景直接開地圖（1.0.17，待真機驗收）」。
- 版號 `1.0.17`／`versionCode 51`（行為變更、新增權限且交付 APK）。

## 1.1.0（2026-11-03，task/tv-support 合併至 main，使用者核准：電視支援與每日定時啟停）

本版為 tv-support 批次（五個 commit 快進合併），除下方定時啟停細節外還包含：
- **armeabi-v7a 安裝支援**：`abiFilters` 加入 v7a（sherpa-onnx 1.13.8 AAR 已內含，實測確認）；麥克風／觸控螢幕 uses-feature 改非必須，電視不被擋安裝。
- **電視桌面圖示與方向**：`MainActivity` 加 `LEANBACK_LAUNCHER` 入口與 `tv_banner` 橫幅；方向改由 `DeviceUiMode` 程式控制，手機維持直式、電視橫向。
- **電視播放音樂先喚起 MusicCabin**：`TvMusicLaunchPolicy`＋`MusicCabinForegroundLauncher`，播放起始指令先把 MusicCabin 電視畫面帶到前景再送語音通道（審查後移除未使用的可行性判斷、補綁定說明）；手機行為不變。
- **啟動流程並行化**：模型驗證、系統辨識探測、TTS 初始化同時執行，await 維持原失敗順序（KWS→VAD→ASR）；使用者回報電視啟動約 15 秒，此改動讓等待趨近最慢一項。
- **每日定時啟動／停止**（細節如下）。

### 每日定時啟動／停止

- **背景**：使用者要求在對話頁最下方新增「每天 HH:MM 啟動語音助理、每天 HH:MM 停止」的定時開關，手機與 TV 都要有；只做每日，不做每週／每月（`work_plans/scheduled-voice-toggle.md`）。
- **決策變更（使用者於對話明確核准）**：原則「麥克風前景服務只由可見 Activity 的使用者操作啟動」放寬——排程到點由 AlarmManager 觸發 `VoiceScheduleReceiver` 直接啟動語音服務，與「開啟 App 自動開始聆聽」同一啟動路徑；差異在到點時 App 在背景，Android 12+/14+ 系統可能限制啟動或靜音麥克風。開機後仍只重新排程、不啟動麥克風，維持「開機不錄音」。
- **使用者決定（對話選項卡）**：手機背景啟動被系統限制時，降級為發高優先通知由使用者點一下啟動；啟動與停止設同一時間視為無效不排程。
- **做法**：`AssistantSettings` 新增 `scheduleEnabled`／`scheduleStartMinutes`／`scheduleStopMinutes`（DataStore 持久化）；新增 `schedule` 套件：`VoiceScheduleTimes`（HH:MM 寬鬆解析，支援 `0800` 連打方便遙控器）、`VoiceSchedulePlanner`（有效性與下次觸發時間，純邏輯）、`VoiceScheduleScheduler`（沿用 `ReminderScheduler` 精確鬧鐘模式，權限未授權退回 inexact）、`VoiceScheduleReceiver`（到點啟動／停止、開機／時間／時區／精確鬧鐘權限變更後重排；啟動失敗降級通知）。對話頁（`VoicePage`）最下方新增「定時啟停」卡，手機與 TV 共用；`MainActivity.saveSchedule()` 儲存並整組重排。
- **邊界**：到點啟動前檢查 `ServiceStateRepository.running`，已運作不重複啟動；到點停止只在運作中 `stopService`；兩個鬧鐘獨立（停止早於啟動也合法）；任何設定變更即整組重排，鬧鐘以 `FLAG_UPDATE_CURRENT` 覆蓋。
- **驗證**：`test`（275 項，含新增 `VoiceScheduleTimesTest`、`VoiceSchedulePlannerTest`）、`lint`、`assembleDebug` 通過。Android 14+ 手機背景啟動／麥克風 while-in-use 限制與 TV 全自動行為**待真機驗收**（`docs/testing.md`「每日定時啟動／停止」）。
- 版號 `1.1.0`／`versionCode 52`（批次行為變更且交付 APK；版號由 1.0.N 進到 1.1.0 對應電視支援大批功能，使用者要求升版以讓已安裝 App 偵測更新）。以標籤 `v1.1.0` 觸發 release 建置並發布 GitHub Release。


## 1.1.1（2026-12-02，task/optimize-tts-perf-ui，使用者核准：TTS 音量放大、效能精簡與 UI/UX 升級）

- **TTS 音量真正放大與焦點穩定**：Android `KEY_PARAM_VOLUME` 上限為 `1.0f`（部分廠商甚至忽略），導致設定頁 `> 1.0` 完全沒有放大效果。`AndroidTtsEngine` 改為優先透過 `synthesizeToFile` 合成至暫存 WAV，以自有 `AudioTrack` + `PcmAudioGain`（0.0–1.0 線性衰減、1.0–2.0 搭配平滑 Soft Limiter 防削波）+ `LoudnessEnhancer`（最高 +900 mB）播放，播畢即刪暫存檔；若個別引擎不支援合成至檔案則自動回退原生 `speak()`。`SpeechOutputEngine` 新增可選 `beginSpeakingSession()`／`endSpeakingSession()`，整輪多句回答只申請一次 Audio Focus。新增 `bargeInEnabled`（預設 `true`）供使用者選擇朗讀期間是否開啟麥克風插話監聽。
- **效能優化與體積精簡**：
  - `MainActivity` 快取 `maskedLlmApiKey` 並將 `onCreate`／`onResume` 所有檔案、PackageManager、RingtoneManager 與 Reminder I/O 移入 `Dispatchers.IO`，根除每秒重組時在主執行緒跑 Keystore AES-GCM 解密。
  - `SherpaVadEngine` 改用 primitive `FloatArray(512)` 緩衝區取代 `ArrayDeque<Short>` 裝箱；`SherpaWakeWordEngine` 重用 `FloatArray`；`AudioCaptureEngine` 優先非阻塞 `pollNow()`；`WakeAcknowledgementPlayer` 延遲初始化 `ToneGenerator` 與執行緒。
  - `VoiceOrchestrator` 將 `LlmTranscriptCorrector` 移入可取消的 `stateJob`，避免等待 HTTP 期間阻塞 `processCommands()`。
  - `VoiceForegroundService` 並行載入 KWS 與 VAD 模型、改以 Flow 訂閱狀態即時更新常駐通知，背景無 UI 訂閱時略過每秒診斷快照發布。
  - Release 啟用 R8 縮減與資源壓縮（`isMinifyEnabled = true`、`isShrinkResources = true`），並排除 `libsherpa-onnx-jni.so` 未相依的 `libsherpa-onnx-c-api.so`／`libsherpa-onnx-cxx-api.so`，維持單一雙 ABI `app-release.apk` 以相容既有更新與 CI 流程。
- **UI/UX 升級與模組拆分**：将 2,157 行的 `DeviceDiagnosticsScreen.kt` 拆為獨立頁面與共用元件；底部導覽整併為 3 分頁（對話／提醒／設定），原「模型」分頁與 LLM 進階參數歸位「設定 → AI 模型與連線」，「定時啟停」移入設定頁並在對話頁改以膠囊顯示；對話頁新增動態 `VoiceOrb`、即時「閉嘴／取消本輪」按鈕與近期記憶體對話歷史（含複製）；設定頁解除外觀鎖定改即時套用、移除系統 ASR 失效的「最短語音／結尾靜音」UI 欄位、修正「系統預設」引擎名稱與「語音聲音」命名、新增系統 TTS 設定捷徑、浮動未儲存儲存列（支援一鍵儲存並重啟套用）、破壞性操作補齊二次確認、統一 `SnackbarHost` 消除訊息串台，並為 Android TV 加上左側 `NavigationRail` 與置中最大寬度版面。
- **驗證**：`.\gradlew.bat --no-daemon test lint assembleDebug assembleRelease` 全部通過（Debug／Release 單元測試各 282 項、0 失敗 0 跳過）；Release DEX 由 9.89 MB（3 檔）縮至 1.46 MB（1 檔），雙 ABI Release APK 為 51.37 MB（未簽章 SHA-256 `E0E2238E64BDB99AC4F7C55C9AD821CA0A657F40CDAC9ECC257F2FF806E85C2B`），Debug APK 為 63.16 MB（SHA-256 `3758A80D5933FDBD65729D51A8E010E748C7523F1E16A97856B0A9C9D7FB9075`）。已於 MuMu `vmindex 0`（Android 15／API 35，arm64-v8a）完成覆蓋安裝（51→53）、啟動（`MainActivity` 在前景、PID 穩定、`logcat` 無致命錯誤）與三頁／夜間即時切換／浮動儲存列截圖檢視。TTS 放大實際聽感、短句尾音、真人語音、鎖屏與首次 R8 Release APK 實測**待真機驗收**。
- 版號 `1.1.1`／`versionCode 53`（行為與 UI 變更且交付新 APK；以 `v1.1.1` 標籤觸發 GitHub Release 建置）。

## 1.1.2（2026-12-02，main，使用者核准：對話紀錄改 10 筆、修正 MusicCabin 誤報與冷啟動喚起、聆聽就緒提示音）

- **近期對話記憶上限改為 10 筆**：`M1DiagnosticsRepository.MAX_RECENT_TURNS` 由 12 改為 10。
- **修正 MusicCabin 誤報「太舊沒有語音控制」**：`OrderedBroadcastVoiceControlSender` 改以 `PackageManager.queryBroadcastReceivers()` 查證目標套件是否真的宣告 `com.metrolist.music.action.VOICE_CONTROL`，只有查無接收器時才回報 `no_receiver`；查得到接收器但 `extras == null` 時，若 `resultCode == RESULT_OK` 視為成功（回簡短確認），否則回 `no_result`（「已送出指令，但未收到回應」），不再誤報太舊。同時為廣播加上 `FLAG_INCLUDE_STOPPED_PACKAGES` 與 `FLAG_RECEIVER_FOREGROUND` 提升派送可靠性。
- **手機上 MusicCabin 冷啟動喚起播放**：`MusicCabinForegroundLauncher` 區分電視（`TvActivity`→Leanback→Package）與手機（直接 `getLaunchIntentForPackage`）；手機在未播放音樂時執行播放起始指令，先以 4 秒探測背景語音通道，若因冷啟動或背景服務限制失敗（非 `denied`/`no_receiver`/`not_found`），自動喚起手機版 MusicCabin 到前景暖機 1.5 秒後補送一次播放指令（無法前景啟動時降級為開啟通知引導）。
- **進入系統聆聽瞬間播放短提示音**：`SystemSpeechRecognizerEngine` 於 `RecognitionListener.onReadyForSpeech()` 單次觸發 `WakeAcknowledgementPlayer.playListeningReadyCue()`（90 ms 短促 `TONE_PROP_BEEP`，不搶 AudioFocus），讓使用者聽到「我在」後的「叮」即可開口，避免說太快漏字。
- **驗證**：`.\gradlew.bat --no-daemon test lint assembleDebug assembleRelease` 全部通過（Debug／Release 單元測試各 285 項、0 失敗 0 跳過）；Debug APK 為 62.89 MB（SHA-256 `55AD76B24F98CD54581FF68828999B240E7234C10FC9922DF3733FED1629876B`），Release APK（未簽章）為 51.37 MB（SHA-256 `3441F010A2B589A53E596FC7B2B24357E6474267B94FB88CBD75B4CB1370EB61`）。已於 MuMu `vmindex 0`（Android 15／API 35，arm64-v8a）完成覆蓋安裝（53→54）、啟動（`MainActivity` 在前景、PID 存活、`logcat` 無致命錯誤）。MusicCabin 手機冷啟動喚起、新通道無誤報與系統 ASR 就緒提示音（含防自錄與實機聽感）**待真機驗收**。
- 版號 `1.1.2`／`versionCode 54`（行為變更且交付新 APK）。

## 1.1.3（2026-12-02，task/v1-1-3-cue-latency-agnes-abi，使用者核准：提示音放大、喚醒延遲優化、Agnes API 預設與教學、三版本 ABI 分包）

- **開始聆聽提示音放大（≥ 2 倍響度）**：新增純 Kotlin 雙音提示音合成器 `ListeningCueSynth`（16 kHz PCM16 單聲道、880 Hz 45 ms + 1318.51 Hz 65 ms、5 ms 平滑餘弦淡入淡出、峰值 0.95）；`WakeAcknowledgementPlayer.playListeningReadyCue()` 改以預熱可重用的 `AudioTrack`（`MODE_STATIC`、`USAGE_MEDIA`、`CONTENT_TYPE_SONIFICATION`）搭配 `LoudnessEnhancer(+900 mB)` 播放且不搶佔 AudioFocus，並於 `reloadStaticData()` 或播放異常時自動釋放重建並回退 `ToneGenerator(100)`。
- **縮短「我在」播完到開始收音的間隔**：
  - 修復 `VoiceOrchestrator.handleWakeDetected()` 與「我在」TTS 並行呼叫 `musicExecutor.pauseForVoice()` 的隱性競態：改於播放「我在」前同步以 `MusicActionExecutor.hasActiveExternalMedia()` 判斷，避免自身 `USAGE_MEDIA` TTS 誤觸 `audioManager.isMusicActive == true` 而對未執行的 MusicCabin 送出暫停廣播並等待逾時（1–4 秒）。
  - `SpeechOutputEngine` 新增 `prewarmPhrase(text)`，`AndroidTtsEngine` 以獨立 `prewarmedPhrase` 釘住預熱喚醒回覆（另附 4 筆短語 LRU）並以 `ttsMutex` 串行保護所有 `TextToSpeech` 呼叫（含 `speakDirect()`），短語（≤ 1 秒）尾靜音縮為 20 ms、排空輪詢縮為 10 ms；`VoiceForegroundService` 啟動後背景預熱喚醒回覆與聆聽提示音。
  - `SpeechRecognizerEngine` 新增 `prepareSession()`，`SystemSpeechRecognizerEngine` 支援主執行緒預建 `SpeechRecognizer` 並於啟動時重用；`VoiceOrchestrator` 於 `WAKE_ACK` 播報「我在」同時提早釋放共用 `AudioRecord` 並預建辨識器，將釋放與建立時間重疊到播報期間。
- **Agnes AI 預設值與 App 內 API 申請教學**：依 `F:\EngRemeber` 設定，全新安裝預設填入 `https://apihub.agnes-ai.com/v1` 與 `agnes-3.0-flash`（既有已儲存設定完整保留，未輸入 API Key 且未驗證前不發送請求）；新增 `AgnesApiGuidePage`（四步驟申請教學、複製參數、開啟 `https://agnes-ai.com`、一鍵套用預設、`agnes-2.5-flash` 2026/11/30 停用與 Keystore 安全提醒、401/403/404/逾時排除），並在「設定 → AI 模型與連線」提供教學與一鍵套用入口。
- **三版本 ABI 分包與自動依位元更新**：`app/build.gradle.kts` 移除 `defaultConfig.ndk.abiFilters`，改啟用 `splits.abi`（`arm64-v8a`、`armeabi-v7a`、`isUniversalApk = true`），並於 `packaging.jniLibs.excludes` 排除未使用的 `lib/x86/**` 與 `lib/x86_64/**`，使三個未簽章 Release APK 分別為 `arm64-v8a` **33.40 MB**、`armeabi-v7a` **25.54 MB**、`universal` **51.37 MB**。`AppUpdateChecker.parseLatestRelease()` 依 `Build.SUPPORTED_ABIS` 優先序匹配精簡 APK，找不到時依序回退 `universal`、舊版無 ABI 標記單檔，避免於無通用版時誤選不相容位元。`.github/workflows/build-release-apk.yml` 驗證、上傳並發布三個簽章 APK，且優先上傳 `app-universal-release.apk` 以維持 1.1.2 以前舊版更新器相容。
- **驗證**：`.\gradlew.bat --no-daemon test lint assembleDebug assembleRelease` 全部通過（Debug／Release 單元測試各 291 項、0 失敗 0 跳過），並經獨立審查子代理完成審查與修正。APK 雜湊（未簽章 Release）：
  - `app-arm64-v8a-release-unsigned.apk`（33.40 MB）：`8E9AA1F7AF724F6803B5501B669D5510242EF20006F8EDCFBD88BEF48F28E56A`
  - `app-armeabi-v7a-release-unsigned.apk`（25.54 MB）：`9F900D34EA355B79AA76FE462151C3386EF57A95B90EAD7AD7C6A9FE090CCE7D`
  - `app-universal-release-unsigned.apk`（51.37 MB）：`50F82821D1C767BEE4E805512A43017E2659DD2A72CF591D4A97D222E009F706`
  - `app-arm64-v8a-debug.apk`（45.26 MB）：`43ED44A1F5C9BBE8DD1307F6AA9EB158351637C820610AFEFC7B1179674A954E`
  已於 MuMu `vmindex 0`（Android 15／API 35，arm64-v8a）完成 `app-arm64-v8a-debug.apk` 覆蓋安裝（54→55）、冷啟動（`MainActivity` 前景、PID 存活、`logcat` 無 App 致命錯誤）與設定頁／Agnes 申請教學頁／一鍵套用預設實測截圖。提示音實機響度與防自收音、喚醒到開始收音實測體感延遲、Agnes 真實 API Key 連線、32/64 位元實機自動更新挑選對應 ABI APK 與 R8 Release 實機表現**待真機驗收**。
- 版號 `1.1.3`／`versionCode 55`（行為、UI 與發佈產物變更，交付三版本 APK）。

## 1.1.4（2026-12-02，main，使用者核准：Follow Up 追問提示音直連系統辨識、點歌查詢改為「歌名 歌手」）

- **背景**：使用者實機安裝 1.1.3 後回饋主流程皆正常，但有兩項問題：(1) 開啟 Follow Up 時不知道何時可開始追問，且追問開口後仍常有開頭漏收；(2) 點歌說「梁靜茹的如果有一天／勇氣」時，MusicCabin 常改播梁靜茹其他歌（不加歌手則都正確）。
- **根因**：
  - Follow Up：`VoiceOrchestrator.enterFollowUp()` 沿用早年本機辨識設計，先用共用 `AudioRecord` + 本機 VAD 偵測開口後才停麥並冷啟動 Android 系統語音辨識，系統引擎無法承接 `firstFrame` 且先前刻意關閉追問提示音，導致無提示且開頭 0.5–1.5 秒漏收。
  - 點歌順序：查核 `jajafu/MusicCabin` 的 `VoiceSearchPolicy.kt` 發現其 `rankVoiceSearchSongs` 會濾除 YouTube Music 的 `Top result` 區段且未做歌名比對排序；小助手原將「歌手的歌名」送成「`歌手 歌名`」，與 MusicCabin 文件範例「`夜曲 周杰倫`」相反，歌手在前更易使 YouTube Music 後續列表偏重該歌手其他熱門曲（徹底根治仍需於 MusicCabin 端修正）。
- **做法**：
  - 系統語音辨識接管模式（`takesOverMicrophone == true`）進入 Follow Up 時，於等待 `audioResumeDelayMs` 期間並行釋放共用 `AudioRecord` 並呼叫 `asr.prepareSession()`，再直接交棒系統語音辨識、`setPlayReadyCue(true)`（就緒即播放與「我在」後相同的開始聆聽提示音）並以 `setWaitForSpeechTimeoutMs(followUpSeconds * 1000L)` 套用追問秒數上限；若無追問回傳空白則靜默回到 `IDLE_KWS`（`FOLLOW_UP_TIMEOUT`、不記 `ASR_NO_RESULT`），若有追問則輪換 `sessionId`、保留上下文並允許 `VoiceStateMachine` 由 `FOLLOW_UP → ROUTING`。
  - 修正 `SystemSpeechRecognizerEngine.cancelActiveRequest()`：無進行中 `episode` 時不再銷毀 `prepareSession()` 預建的 `SpeechRecognizer`（`cancel()`／`close()` 仍一律銷毀並清 `episode`），讓狀態切換前預熱真正生效。
  - 依同模型研究子 Agent 審查發現，抽取 `SystemSpeechRecognizerEngine.computeWatchdogWaitMs()`：未就緒前維持 `waitForSpeechMs` 冷啟動保護上限、單次 `latch.await` 夾於 `minOf(coldRemaining, waitForSpeechBudgetMs)`，確保預設 3 秒等較短 `followUpSeconds` 在延遲 `onReadyForSpeech` 後仍能精準到期，且長追問（如 30 秒）不拉長卡死逾時。
  - `MusicCommandRouter.formatSearchQuery()` 將「歌手的歌名」轉為「`歌名 歌手`」（如 `梁靜茹的如果有一天` → `如果有一天 梁靜茹`、`伍佰的挪威的森林` → `挪威的森林 伍佰`）；若「的」前面僅 1 字（如 `我的未來不是夢`）或屬常見歌名首詞（如 `我們的愛`、`挪威的森林`）則保留原文不對調。
- **邊界**：部分裝置的系統語音辨識內建約 5 秒無語音自動結束（`ERROR_SPEECH_TIMEOUT`／`ERROR_NO_MATCH`），若 `followUpSeconds` 設大於 5 秒且全程未講話，可能會提前自然結束追問回待喚醒；非接管模式（測試替身）維持原本本機 VAD 路徑。點歌順序調整可降低歌手名蓋過歌名之機率，但 MusicCabin 濾除 `Top result` 的根因仍需於 MusicCabin 端修正。
- **驗證**：`.\gradlew.bat --no-daemon test lint assembleDebug` 通過（Debug／Release 單元測試各 300 項，新增 `SystemSpeechRecognizerWatchdogTest`、Follow Up 直接交棒／跨輪重置／暫停測試與 `MusicCommandRouterTest` 歌名歌手順序案例）；`app-arm64-v8a-debug.apk` SHA-256 `04A4A8A23927D41377F42F92879ECD9E75B8AB9E84805CE9A7DC9699FA4DC0A8`；MuMu `vmindex 0`（Android 15／API 35，arm64-v8a）覆蓋安裝（55→56）、冷啟動（`MainActivity` 前景、PID 存活、`logcat` 無致命錯誤）通過。實機 Follow Up 提示音聽感、追問首字收音完整性、長追問逾時表現與「歌手的歌名」實際點歌命中率**待真機驗收**。
- 版號 `1.1.4`／`versionCode 56`（行為變更且交付三版本 APK）。

## 1.1.5（2026-12-03，task/live-info-tools，使用者核准：系統時間注入與免申請即時新聞／天氣查詢）

- **背景**：使用者實測接上 Agnes AI 後詢問今天日期、上網查昨日新聞與查系統日期時，模型均回覆不知道或無法上網。根因為一般問答僅送靜態 `systemInstruction` 與純文字 `messages`，未注入裝置日期／時間，也未實作 OpenAI 相容 Tool Calling 或外部查詢工具。
- **使用者核准範圍（對話確認）**：
  - 採「零申請、裝了就能用」方案：每次一般問答於 system prompt 動態注入手機日期／星期／時間／時區（不另做本機日期／時間 Router），並預設永遠開啟免費即時新聞（Google News RSS）與天氣（Open-Meteo）工具，**不新增設定開關、不設預設城市、不新增 Android 定位權限**。
  - 詢問天氣時若未指定地點，直接讓模型回覆無法取得城市／不知道地點，由使用者再直接告知城市（例如「台灣台北」）。
- **做法**：
  - 新增 `SystemPromptBuilder`：`VoiceOrchestrator.startLlmThinking()` 送出一般問答前，自動附加裝置當下 `yyyy-MM-dd HH:mm（星期X），時區 ...（UTC±HH:mm）` 與即時工具使用／缺地點指引；`healthCheck()` 與 `LlmTranscriptCorrector` 不受影響。
  - 擴充 `LlmProvider`／`OpenAiCompatibleLlmProvider`：支援 OpenAI 相容 `tools`／`tool_choice: "auto"` 與串流（`delta.tool_calls`）／非串流（`message.tool_calls`）工具呼叫迴圈（上限 2 輪、每輪最多 4 個呼叫），兼容重複 `function.name` 無 `id` 與 `arguments` 為 JSON Object 的相容閘道變體；若端點於首輪以 HTTP 400 拒絕 `tools` 則自動降級為純文字請求重送。
  - 新增 `com.va.voiceassistant.liveinfo`（`CancellableHttp`、`GoogleNewsRssClient`、`OpenMeteoWeatherClient`、`LiveInfoToolExecutor`）：
    - `search_news`：向 Google News 繁中台灣 RSS（`/rss/search` 與頭條 `/rss`）查詢，轉換發佈時間為裝置時區、去除重複標題摘要與 HTML 標籤、內建 XXE 防護與 UTF-8 BOM 處理；指定天數查無結果時自動放寬重查一次。
    - `get_weather`：先檢查空白／模糊地點（「目前位置」「這裡」等）直接回報缺地點不連網；針對「台灣台北」「台中市」等自動拆解國名與行政區尾字後呼叫 Open-Meteo Geocoding + Forecast，將 WMO 天氣代碼轉為繁中口語摘要。
    - `LiveInfoToolExecutor` 採可取消 OkHttp 呼叫（回應上限 512 KiB、逾時 6–10 秒），由 `VoiceForegroundService` 建立並於 `VoiceOrchestrator.close()` 一併釋放。
  - 同步更新 `docs/ARCHITECTURE.md` 與 `docs/privacy.md`。
- **審查與修正**：由同模型研究子代理依 `.agents/skills/review-changes/SKILL.md` 審查（非跨模型獨立審查），補齊非基本型別 JSON 參數防呆、串流重複 `function.name` 且無 `id` 防重複拼接、`arguments` 為 JSON Object 相容、UTF-8 BOM／靜默 XML `ErrorHandler`／全形逗號與缺氣象欄位提示，並新增對應測試。
- **驗證**：`.\gradlew.bat --no-daemon test lint assembleDebug` 通過（Debug／Release 單元測試各 318 項、0 失敗 0 跳過，新增 `SystemPromptBuilderTest`、`GoogleNewsRssClientTest`、`OpenMeteoWeatherClientTest`、`LiveInfoToolExecutorTest` 與串流／非串流／400 降級 tool calling 測試）；Debug APK SHA-256：
  - `app-arm64-v8a-debug.apk`（45.15 MB）：`C3C23626D563A658B4B40BD2C26C3FC1EB339AFA68FF0801E693B0463AF2D3DF`
  - `app-armeabi-v7a-debug.apk`（37.29 MB）：`35744FA417DD42FCCB5F7A718B38811F52132FD1C79CBFF05BA9DB2FC2B603B9`
  - `app-universal-debug.apk`（63.12 MB）：`7B359E843B5AB25426D83EE2632F3430F11A7E26974FD9E0CAA489CEBED115B1`
  - MuMu `vmindex 0`（Android 15.0，ABI `x86_64,arm64-v8a,x86`）覆蓋安裝 `app-arm64-v8a-debug.apk`（56→57，`versionName=1.1.5`）、冷啟動（`MainActivity` 前景、PID 36587 存活、`logcat` 無 App 致命錯誤）通過。
  - **待真機驗收**：真實 Agnes AI（`agnes-3.0-flash`）的串流 `tool_calls` 觸發與語音回覆品質、真機網路連往 Google News RSS／Open-Meteo 的即時回應速度、未指定天氣地點的追問互動，以及 R8 Release 建置實測。
- 版號 `1.1.5`／`versionCode 57`（行為變更且交付新 APK；Preview／部署不適用）。

## 1.1.6（2026-12-05，main，使用者核准：喚醒階段收音來源切換、自適應軟體 AGC 與多喚醒詞支援）

- **背景**：
  1. 使用者實測呼叫「小助手」時收音效果不佳，常需靠近麥克風才有反應；主要使用情境包含車內（路噪＋音樂播放）與房間角落（距離約 1 公尺）。查核程式碼確認 `AudioCaptureEngine` 原固定優先使用 `VOICE_RECOGNITION`（多數機型針對近場調校且關閉 AGC），且 PCM16 原始訊號未經增益直接送進 `SherpaWakeWordEngine`。
  2. 使用者將喚醒詞改為「夥計」時，口語發音可能偏向「伙計／火雞」等近音變體，希望可設定多個喚醒詞、命中任一個即喚醒。
- **使用者核准範圍（對話確認）**：
  - 喚醒階段支援切換收音來源（`MIC`／`VOICE_RECOGNITION`／`UNPROCESSED`）與軟體動態增益（Software AGC）；預設值為 `MIC` + 軟體 AGC 開啟。
  - 支援多喚醒詞（以頓號／逗號／斜線分隔，最多 5 組，任一命中即喚醒），一起併入 `1.1.6`／`versionCode 58`，以便 App 內建更新檢查發現新版本。
- **做法**：
  - `AssistantSettings`／`SettingsRepository` 新增 `wakeAudioSource`（預設 `MIC`）與 `wakeSoftwareAgcEnabled`（預設 `true`），舊 DataStore 缺鍵自動套用預設值；`wakePhrase` 支援以頓號／逗號／斜線／空白分隔最多 5 組（每組 2–8 個中文字），正規化以 `、` 串接並提供 `wakePhrases`／`primaryWakePhrase`（單一喚醒詞格式完全向下相容）。
  - `AudioCaptureEngine` 依設定優先建立指定 `AudioSource` 並於初始化／啟動失敗時自動回退；使用 `MIC` 時嘗試掛載系統 `AutomaticGainControl`，確認 `setEnabled(true)` 成功且 `enabled == true` 才保留並於診斷回報 `MIC+HW_AGC`（否則立即釋放），`stop()` 時一併釋放。
  - 新增 `WakeAudioGainProcessor`（自適應底噪追蹤：下降快、上升慢，僅超過底噪 1.6 倍才放大以避開房間環境音與車內持續路噪；最高 6x 增益上限、大聲即時降增益 instant attack ＋ 0.90 峰值保護防止開頭削波、單幀內線性過渡增益與 `tanh` 軟限幅），接入 `SherpaWakeWordEngine`（關閉時原樣直通）。
  - `WakePhraseCompiler` 支援解析並驗證多組中文喚醒詞，自動去除相同拼音（例如「夥計」與「伙計」同為 `h uǒ j ì` 只註冊一次），以 `/` 串接送入 `KeywordSpotter.createStream(...)`；`SherpaWakeWordEngine` 改為比對 `acceptedKeywords` 集合，任一命中即喚醒（並維持對內建 `keywords.txt` 非選定詞的過濾）。
  - 介面與路由：`VoicePage`、常駐通知與 TTS 測試語句顯示主喚醒詞（`primaryWakePhrase`），診斷頁顯示完整清單；`MusicVolumeCommandRouter` 與 `NavigationCommandRouter` 支援剝除清單中任一喚醒詞前綴；`SettingsPage` 更新喚醒詞與收音設定介面與說明；同步更新 `docs/ARCHITECTURE.md`。
- **審查與修正**：收音優化部分於同對話切換 Claude Opus 依 `.agents/skills/review-changes/SKILL.md` 審查（非完全獨立審查）並補齊自適應底噪、instant attack、峰值保護、單幀線性過渡、`+HW_AGC` 診斷標示與對應測試；多喚醒詞變更完成同模型自我審查（非獨立審查）。
- **驗證**：`.\gradlew.bat --no-daemon test lint assembleDebug` 通過（Debug／Release 單元測試各 335 項、0 失敗 0 跳過，含 `WakeAudioGainProcessorTest`、`AudioCaptureSourceFallbackTest`、`WakePhraseCompilerTest`、`AssistantSettingsTest`、`MusicVolumeCommandRouterTest` 與 `NavigationCommandRouterTest` 新增案例）；最新 Debug APK SHA-256：
  - `app-arm64-v8a-debug.apk`（45.33 MB）：`01835588316B9CCD261AF33E7FB0D1F7EC07801FE489ABF5892F7436B58AE1CE`
  - `app-armeabi-v7a-debug.apk`（37.47 MB）：`375E59D3C4CE9E69DAAEE6CA2FD9FD4CFF837803E04691D937694D4F30D4B22A`
  - `app-universal-debug.apk`（63.29 MB）：`CFA59E7EE111717C3E6FD49E87A57803412ACE62E889F81C39BBE7B81A3F460D`
  - MuMu smoke：未執行（目前工作環境 PATH 無 `adb`，未另行啟動模擬器）。
  - **待真機驗收**：房間 1 公尺與車內（路噪＋音樂）情境下，比較 `MIC`／`VOICE_RECOGNITION` 與軟體 AGC 開關的喚醒率、近距離不破音、多喚醒詞（如「夥計、火雞」）任一觸發與誤觸發情形，以及 R8 Release 建置實測。
- 版號 `1.1.6`／`versionCode 58`（行為與 UI 變更且交付新 APK；Preview／部署不適用）。
