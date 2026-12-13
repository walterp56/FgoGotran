package com.fgogotran.speech

import androidx.annotation.StringRes
import com.fgogotran.R
import com.fgogotran.data.SettingsRepository

/** Local checks only. Speech synthesis uses the regional host, even in China. */
@StringRes
internal fun azureVoiceSetupError(
    key: String,
    region: String,
    endpoint: String,
    liveSubtitles: Boolean
): Int? {
    if (key.isBlank()) return R.string.voice_status_azure_key_missing
    if (!liveSubtitles || region != SettingsRepository.AZURE_SPEECH_REGION_CHINA_NORTH3) return null
    return try {
        AzureSpeechEndpointPolicy.normalizeChinaResourceEndpoint(endpoint)
        null
    } catch (error: IllegalArgumentException) {
        when (error.message) {
            "中国 Azure 实时翻译需要填写资源端点" -> R.string.azure_endpoint_required
            "中国 Azure 资源端点格式无效" -> R.string.azure_endpoint_invalid_format
            "中国 Azure 资源端点必须使用 HTTPS" -> R.string.azure_endpoint_https_required
            "中国 Azure 资源端点必须是 *.cognitiveservices.azure.cn" -> R.string.azure_endpoint_host_required
            "中国 Azure 资源端点不能包含账号、端口、查询参数或片段" -> R.string.azure_endpoint_components_forbidden
            "请填写 Azure 门户显示的资源根端点" -> R.string.azure_endpoint_root_hint
            else -> R.string.voice_status_endpoint_invalid
        }
    }
}

internal fun AzureRealtimeTranslationConfig.setupError(): Int? =
    azureVoiceSetupError(key, region, chinaEndpoint, liveSubtitles = true)
