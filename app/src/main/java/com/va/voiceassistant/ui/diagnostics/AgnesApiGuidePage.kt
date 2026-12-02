package com.va.voiceassistant.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.va.voiceassistant.data.AssistantSettings

@Composable
internal fun AgnesApiGuidePage(
    modifier: Modifier,
    onBack: () -> Unit,
    onOpenAgnesConsole: () -> Unit,
    onApplyAgnesPreset: () -> Unit,
    onCopiedMessage: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            TextButton(onClick = onBack, modifier = Modifier.height(48.dp)) {
                Text("← 返回設定")
            }
            Text(
                "Agnes API 申請教學",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Agnes AI 提供 OpenAI 相容端點與繁體中文口語回答，約 2 分鐘即可完成設定。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        item {
            SectionCard(
                title = "快速套用參數",
                subtitle = "本 App 預設即使用這組 Agnes 參數；若有修改過可隨時一鍵還原。",
            ) {
                CopyableParamRow(
                    label = "Base URL",
                    value = AssistantSettings.DEFAULT_LLM_BASE_URL,
                    onCopy = {
                        clipboard.setText(AnnotatedString(AssistantSettings.DEFAULT_LLM_BASE_URL))
                        onCopiedMessage("已複製 Base URL")
                    },
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                CopyableParamRow(
                    label = "Model",
                    value = AssistantSettings.DEFAULT_LLM_MODEL,
                    onCopy = {
                        clipboard.setText(AnnotatedString(AssistantSettings.DEFAULT_LLM_MODEL))
                        onCopiedMessage("已複製 Model 名稱")
                    },
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                InfoRow("Endpoint", AssistantSettings.DEFAULT_LLM_ENDPOINT)
                Button(
                    onClick = onOpenAgnesConsole,
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp).height(52.dp),
                ) {
                    Text("前往 Agnes AI 官網（agnes-ai.com）")
                }
                OutlinedButton(
                    onClick = onApplyAgnesPreset,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(50.dp),
                ) {
                    Text("一鍵套用 Agnes 預設並返回設定")
                }
            }
        }

        item {
            SectionCard(title = "申請與設定步驟") {
                GuideStepItem(
                    stepNumber = "1",
                    title = "註冊並登入 Agnes AI",
                    description = "點上方按鈕開啟 agnes-ai.com 建立帳號並登入，進入「開發者後台（Developer / API Console）」。",
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                GuideStepItem(
                    stepNumber = "2",
                    title = "建立並複製 API 金鑰",
                    description = "在開發者後台新增一組 API Key，建立完成後請立即複製保存（金鑰通常只會完整顯示一次）。",
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                GuideStepItem(
                    stepNumber = "3",
                    title = "確認 Base URL 與模型",
                    description = "設定頁預設已帶入 Base URL「${AssistantSettings.DEFAULT_LLM_BASE_URL}」與模型「${AssistantSettings.DEFAULT_LLM_MODEL}」，不需手動輸入。",
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                GuideStepItem(
                    stepNumber = "4",
                    title = "貼上 API Key 並測試連線",
                    description = "回到「設定 → AI 模型與連線」，在「LLM API Key」欄位貼上金鑰，按「測試 LLM 連線」顯示成功即可開始語音問答。",
                )
            }
        }

        item {
            SectionCard(title = "注意事項與安全性") {
                GuideBullet("免費試用額度與收費規則依 Agnes AI 官方公告為準。")
                GuideBullet("舊模型 agnes-2.5-flash 將於 2026/11/30 停用，請使用新版 agnes-3.0-flash。")
                GuideBullet("API Key 以 Android Keystore 加密留在您的裝置上，絕不寫入系統 Log 或診斷匯出檔。")
                GuideBullet("若懷疑金鑰外洩，請立即至 Agnes 後台刪除該組金鑰並重新建立。")
            }
        }

        item {
            SectionCard(title = "常見連線失敗排除") {
                GuideBullet("HTTP 401 / 403：API Key 貼錯、前後有多餘空白，或金鑰已失效／停用。")
                GuideBullet("HTTP 404：請確認 Base URL 為 ${AssistantSettings.DEFAULT_LLM_BASE_URL}、Endpoint 為 /chat/completions，且 Model 為 ${AssistantSettings.DEFAULT_LLM_MODEL}。")
                GuideBullet("連線逾時或無法連線：請確認裝置網路正常，或稍後再試一次。")
            }
        }
    }
}

@Composable
private fun CopyableParamRow(
    label: String,
    value: String,
    onCopy: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        TextButton(onClick = onCopy) {
            Text("複製")
        }
    }
}

@Composable
private fun GuideStepItem(
    stepNumber: String,
    title: String,
    description: String,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "步驟 $stepNumber｜$title",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun GuideBullet(text: String) {
    Text(
        text = "• $text",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}
