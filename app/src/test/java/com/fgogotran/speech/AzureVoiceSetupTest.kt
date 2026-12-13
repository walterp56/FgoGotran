package com.fgogotran.speech

import com.fgogotran.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AzureVoiceSetupTest {
    @Test fun blankKeyTakesPriorityForBothSwitches() {
        for (key in listOf("", " \t ")) for (live in listOf(false, true)) {
            assertEquals(R.string.voice_status_azure_key_missing,
                azureVoiceSetupError(key, "chinanorth3", "", live))
        }
    }

    @Test fun onlyChinaLiveSubtitlesRequireTheResourceEndpoint() {
        val config = AzureRealtimeTranslationConfig("placeholder", "chinanorth3", "", "zh-Hant")
        assertEquals(R.string.azure_endpoint_required, config.setupError())
        assertNull(azureVoiceSetupError(config.key, config.region, "", liveSubtitles = false))
        assertNull(config.copy(region = "southeastasia").setupError())
        assertEquals(R.string.azure_endpoint_host_required,
            config.copy(chinaEndpoint = "https://example.org").setupError())
        assertNull(config.copy(chinaEndpoint = "https://sample.cognitiveservices.azure.cn").setupError())
    }
}
