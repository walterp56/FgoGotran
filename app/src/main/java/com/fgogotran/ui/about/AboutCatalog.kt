package com.fgogotran.ui.about

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import com.fgogotran.R
import com.fgogotran.localization.AppLanguageManager

/**
 * Project external links, safe support-info formatting, and bundled offline legal/open-source
 * notices for the About and Open-Source Licenses screens.
 */
object AboutLinks {
    const val WEBSITE_BASE = "https://fgogotran.com"
    const val GITHUB_URL = "https://github.com/walterp56/FgoGotran"
    const val PRIVACY_POLICY_URL = "https://github.com/walterp56/FgoGotran/blob/main/PRIVACY_POLICY.md"
    const val CONTACT_EMAIL = "garygeo57@gmail.com"

    /** Maps an effective app language tag to the live website's locale path segment. */
    fun websiteLocaleSegment(languageTag: String): String {
        val normalized = languageTag.trim().lowercase()
        return when {
            normalized == AppLanguageManager.LANGUAGE_TRADITIONAL.lowercase() ||
                normalized.startsWith("zh-hant") ||
                normalized.startsWith("zh-tw") ||
                normalized.startsWith("zh-hk") ||
                normalized.startsWith("zh-mo") -> "zh-TW"

            normalized == AppLanguageManager.LANGUAGE_ENGLISH.lowercase() ||
                normalized.startsWith("en") -> "en"

            else -> "zh-CN"
        }
    }

    fun websiteUrl(languageTag: String): String =
        "$WEBSITE_BASE/${websiteLocaleSegment(languageTag)}/"
}

/**
 * Normalizes manufacturer + model into a concise device label without repeating the brand prefix.
 */
fun formatDeviceLabel(manufacturer: String, model: String): String {
    val cleanManufacturer = manufacturer.trim()
    val cleanModel = model.trim()
    return when {
        cleanManufacturer.isEmpty() && cleanModel.isEmpty() -> "Unknown"
        cleanManufacturer.isEmpty() -> cleanModel
        cleanModel.isEmpty() -> cleanManufacturer
        cleanModel.startsWith(cleanManufacturer, ignoreCase = true) -> cleanModel
        else -> "$cleanManufacturer $cleanModel"
    }
}

/**
 * Formats safe diagnostic metadata for bug reports or email support.
 *
 * Intentionally excludes API keys, endpoints, tokens, account identifiers, and Master names.
 */
fun buildSupportInfo(
    versionName: String,
    versionCode: Long,
    androidRelease: String,
    sdkInt: Int,
    deviceLabel: String,
    uiLanguage: String,
    targetLanguage: String,
    gameServer: String,
    translationBackend: String,
    apiModel: String,
    analyticsEnabled: Boolean,
    isDebugBuild: Boolean
): String {
    val buildType = if (isDebugBuild) "debug" else "release"
    val analyticsState = if (analyticsEnabled) "Enabled" else "Off"
    val modelSuffix = apiModel.trim().takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
    return buildString {
        appendLine("App: FgoGotran v$versionName (Build $versionCode, $buildType)")
        appendLine("Android: $androidRelease (API $sdkInt)")
        appendLine("Device: ${deviceLabel.ifBlank { "Unknown" }}")
        appendLine("UI Language: ${uiLanguage.ifBlank { "unknown" }}")
        appendLine("Target Language: ${targetLanguage.ifBlank { "unknown" }}")
        appendLine("Game Server: ${gameServer.ifBlank { "unknown" }}")
        appendLine("Backend: ${translationBackend.ifBlank { "unknown" }}$modelSuffix")
        append("Usage Statistics: $analyticsState")
    }
}

fun openExternalUrl(context: Context, url: String): Boolean = runCatching {
    context.startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    )
    true
}.getOrDefault(false)

fun openEmailClient(context: Context, email: String, subject: String): Boolean = runCatching {
    context.startActivity(
        Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$email")).apply {
            putExtra(Intent.EXTRA_SUBJECT, subject)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    )
    true
}.getOrDefault(false)

enum class OpenSourceCategory(@StringRes val labelRes: Int) {
    OCR_AI(R.string.licenses_category_ocr),
    FONTS(R.string.licenses_category_fonts),
    ANDROID(R.string.licenses_category_android),
    THIRD_PARTY_SDK(R.string.licenses_category_sdk)
}

data class OpenSourceNotice(
    val id: String,
    val name: String,
    val version: String,
    val licenseName: String,
    val category: OpenSourceCategory,
    @StringRes val summaryRes: Int,
    val copyright: String,
    val projectUrl: String,
    val licenseText: String
)

fun openSourceNoticesByCategory(): List<Pair<OpenSourceCategory, List<OpenSourceNotice>>> =
    OpenSourceCategory.entries.mapNotNull { category ->
        val items = OPEN_SOURCE_NOTICES.filter { it.category == category }
        if (items.isEmpty()) null else category to items
    }

val APACHE_2_0_TEXT: String = """
Apache License
Version 2.0, January 2004
http://www.apache.org/licenses/

TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

1. Definitions.
"License" shall mean the terms and conditions for use, reproduction, and distribution as defined by Sections 1 through 9 of this document.
"Licensor" shall mean the copyright owner or entity authorized by the copyright owner that is granting the License.
"You" (or "Your") shall mean an individual or Legal Entity exercising permissions granted by this License.
"Work" shall mean the work of authorship, whether in Source or Object form, made available under the License.
"Derivative Works" shall mean any work, whether in Source or Object form, that is based on (or derived from) the Work.
"Contribution" shall mean any work of authorship intentionally submitted to Licensor for inclusion in the Work.
"Contributor" shall mean Licensor and any individual or Legal Entity on behalf of whom a Contribution has been received by Licensor and subsequently incorporated within the Work.

2. Grant of Copyright License.
Subject to the terms and conditions of this License, each Contributor hereby grants to You a perpetual, worldwide, non-exclusive, no-charge, royalty-free, irrevocable copyright license to reproduce, prepare Derivative Works of, publicly display, publicly perform, sublicense, and distribute the Work and such Derivative Works in Source or Object form.

3. Grant of Patent License.
Subject to the terms and conditions of this License, each Contributor hereby grants to You a perpetual, worldwide, non-exclusive, no-charge, royalty-free, irrevocable (except as stated in this section) patent license to make, have made, use, offer to sell, sell, import, and otherwise transfer the Work. If You institute patent litigation against any entity alleging that the Work or a Contribution incorporated within the Work constitutes direct or contributory patent infringement, then any patent licenses granted to You under this License for that Work shall terminate as of the date such litigation is filed.

4. Redistribution.
You may reproduce and distribute copies of the Work or Derivative Works thereof in any medium, with or without modifications, and in Source or Object form, provided that You meet the following conditions:
(a) You must give any other recipients of the Work or Derivative Works a copy of this License; and
(b) You must cause any modified files to carry prominent notices stating that You changed the files; and
(c) You must retain, in the Source form of any Derivative Works that You distribute, all copyright, patent, trademark, and attribution notices from the Source form of the Work; and
(d) If the Work includes a "NOTICE" text file as part of its distribution, then any Derivative Works that You distribute must include a readable copy of the attribution notices contained within such NOTICE file.

5. Submission of Contributions.
Unless You explicitly state otherwise, any Contribution intentionally submitted for inclusion in the Work by You to the Licensor shall be under the terms and conditions of this License, without any additional terms or conditions.

6. Trademarks.
This License does not grant permission to use the trade names, trademarks, service marks, or product names of the Licensor, except as required for reasonable and customary use in describing the origin of the Work and reproducing the content of the NOTICE file.

7. Disclaimer of Warranty.
Unless required by applicable law or agreed to in writing, Licensor provides the Work (and each Contributor provides its Contributions) on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied, including, without limitation, any warranties or conditions of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A PARTICULAR PURPOSE.

8. Limitation of Liability.
In no event and under no legal theory, whether in tort (including negligence), contract, or otherwise, unless required by applicable law or agreed to in writing, shall any Contributor be liable to You for damages, including any direct, indirect, special, incidental, or consequential damages of any character arising as a result of this License or out of the use or inability to use the Work.

9. Accepting Warranty or Additional Liability.
While redistributing the Work or Derivative Works thereof, You may choose to offer, and charge a fee for, acceptance of support, warranty, indemnity, or other liability obligations and/or rights consistent with this License, solely on Your own behalf and responsibility.

END OF TERMS AND CONDITIONS
""".trimIndent()

val MIT_TEXT: String = """
MIT License

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
""".trimIndent()

val SIL_OFL_1_1_TEXT: String = """
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide development of collaborative font projects, to support the font creation efforts of academic and linguistic communities, and to provide a free and open framework in which fonts may be shared and improved in partnership with others.

The OFL allows the licensed fonts to be used, studied, modified and redistributed freely as long as they are not sold by themselves. The fonts, including any derivative works, can be bundled, embedded, redistributed and/or sold with any software provided that any reserved names are not used by derivative works. The fonts and derivatives, however, cannot be released under any other type of license. The requirement for fonts to remain under this license does not apply to any document created using the fonts or their derivatives.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining a copy of the Font Software, to use, study, copy, merge, embed, modify, redistribute, and sell modified and unmodified copies of the Font Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components, in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled, redistributed and/or sold with any software, provided that each copy contains the above copyright notice and this license. These can be included either as stand-alone text files, human-readable headers or in the appropriate machine-readable metadata fields within text or binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font Name(s) unless explicit written permission is granted by the corresponding Copyright Holder. This restriction only applies to the primary font name as presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font Software shall not be used to promote, endorse or advertise any Modified Version, except to acknowledge the contribution(s) of the Copyright Holder(s) and the Author(s) or with their explicit written permission.

5) The Font Software, modified or unmodified, in part or in whole, must be distributed entirely under this license, and must not be distributed under any other license. The requirement for fonts to remain under this license does not apply to any document created using the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE FONT SOFTWARE OR FROM OTHER DEALINGS IN THE FONT SOFTWARE.
""".trimIndent()

val EPL_2_0_EDL_1_0_TEXT: String = """
Eclipse Public License 2.0 / Eclipse Distribution License 1.0 (BSD-3-Clause)

JTS Topology Suite (org.locationtech.jts:jts-core) is dual-licensed under the Eclipse Public License 2.0 (EPL-2.0) and the Eclipse Distribution License 1.0 (EDL-1.0).

FgoGotran uses JTS Topology Suite under the Eclipse Distribution License 1.0 (BSD 3-Clause):

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.
2. Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.
3. Neither the name of the Eclipse Foundation, Inc. nor the names of its contributors may be used to endorse or promote products derived from this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO THE IMPLIED WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES.

Full license texts:
https://www.eclipse.org/legal/epl-2.0/
https://www.eclipse.org/org/documents/edl-v10.php
""".trimIndent()

val MICROSOFT_SPEECH_SDK_NOTICE: String = """
Microsoft Software License Terms — Microsoft Cognitive Services Speech SDK

Artifact: com.microsoft.cognitiveservices.speech:client-sdk:1.51.0
Copyright (c) Microsoft Corporation. All rights reserved.

This proprietary third-party SDK is governed by the Microsoft Software License Terms for Microsoft Cognitive Services Speech SDK and is not covered by FgoGotran's Apache License 2.0.

In FgoGotran, the Speech SDK is invoked only when you explicitly configure your own Azure AI Speech subscription key and region/endpoint and enable Live Voice Translation or AI Read-Aloud. Usage, billing, and data handling are governed by your agreement with Microsoft Azure.

Documentation & license terms:
https://learn.microsoft.com/azure/ai-services/speech-service/
""".trimIndent()

val OPEN_SOURCE_NOTICES: List<OpenSourceNotice> = listOf(
    OpenSourceNotice(
        id = "paddleocr",
        name = "PaddleOCR (PP-OCRv6)",
        version = "PP-OCRv6 ONNX",
        licenseName = "Apache-2.0",
        category = OpenSourceCategory.OCR_AI,
        summaryRes = R.string.license_summary_paddleocr,
        copyright = "Copyright (c) PaddlePaddle Authors",
        projectUrl = "https://github.com/PaddlePaddle/PaddleOCR",
        licenseText = "Copyright (c) PaddlePaddle Authors\n\n$APACHE_2_0_TEXT"
    ),
    OpenSourceNotice(
        id = "onnxruntime",
        name = "ONNX Runtime",
        version = "1.27.0",
        licenseName = "MIT",
        category = OpenSourceCategory.OCR_AI,
        summaryRes = R.string.license_summary_onnxruntime,
        copyright = "Copyright (c) Microsoft Corporation",
        projectUrl = "https://github.com/microsoft/onnxruntime",
        licenseText = "Copyright (c) Microsoft Corporation\n\n$MIT_TEXT"
    ),
    OpenSourceNotice(
        id = "jts",
        name = "JTS Topology Suite",
        version = "1.19.0",
        licenseName = "EPL-2.0 / EDL-1.0",
        category = OpenSourceCategory.OCR_AI,
        summaryRes = R.string.license_summary_jts,
        copyright = "Copyright (c) Contributors to the Eclipse Foundation",
        projectUrl = "https://github.com/locationtech/jts",
        licenseText = "Copyright (c) Contributors to the Eclipse Foundation\n\n$EPL_2_0_EDL_1_0_TEXT"
    ),
    OpenSourceNotice(
        id = "glow-sans-sc",
        name = "Glow Sans SC Normal Medium",
        version = "v0.93 subset · FgoStory.otf",
        licenseName = "SIL OFL 1.1",
        category = OpenSourceCategory.FONTS,
        summaryRes = R.string.license_summary_glow_sans,
        copyright = "Copyright 2020-2021 Project Welai (derived from Source Han Sans, Adobe)",
        projectUrl = "https://github.com/welai/glow-sans",
        licenseText = "Glow Sans SC Normal Medium (未来荧黑 / FgoStory.otf)\nCopyright 2020-2021 Project Welai\nDerived from Source Han Sans, Copyright 2014-2021 Adobe\n\n$SIL_OFL_1_1_TEXT"
    ),
    OpenSourceNotice(
        id = "genryumin",
        name = "GenRyuMin2 TW SB (源流明體)",
        version = "FgoStory_td.otf",
        licenseName = "SIL OFL 1.1",
        category = OpenSourceCategory.FONTS,
        summaryRes = R.string.license_summary_genryu,
        copyright = "Copyright (c) ButKo (derived from Source Han Serif, Adobe)",
        projectUrl = "https://github.com/ButTaiwan/genryu-font",
        licenseText = "GenRyuMin2 TW SB (源流明體 / FgoStory_td.otf)\nCopyright (c) ButKo\nDerived from Source Han Serif, Copyright Adobe\n\n$SIL_OFL_1_1_TEXT"
    ),
    OpenSourceNotice(
        id = "zen-kaku-gothic",
        name = "Zen Kaku Gothic New Medium",
        version = "FgoStory_en.ttf",
        licenseName = "SIL OFL 1.1",
        category = OpenSourceCategory.FONTS,
        summaryRes = R.string.license_summary_zen_kaku,
        copyright = "Copyright 2021 The Zen Kaku Gothic New Project Authors",
        projectUrl = "https://github.com/googlefonts/zen-kakugothic",
        licenseText = "Zen Kaku Gothic New Medium (FgoStory_en.ttf)\nCopyright 2021 The Zen Kaku Gothic New Project Authors\n\n$SIL_OFL_1_1_TEXT"
    ),
    OpenSourceNotice(
        id = "androidx",
        name = "AndroidX & Jetpack Compose",
        version = "Compose BOM 2024.09.03",
        licenseName = "Apache-2.0",
        category = OpenSourceCategory.ANDROID,
        summaryRes = R.string.license_summary_androidx,
        copyright = "Copyright (c) The Android Open Source Project",
        projectUrl = "https://developer.android.com/jetpack",
        licenseText = "Copyright (c) The Android Open Source Project\n\n$APACHE_2_0_TEXT"
    ),
    OpenSourceNotice(
        id = "hilt",
        name = "Dagger Hilt & KSP",
        version = "2.51.1",
        licenseName = "Apache-2.0",
        category = OpenSourceCategory.ANDROID,
        summaryRes = R.string.license_summary_hilt,
        copyright = "Copyright (c) Google LLC",
        projectUrl = "https://dagger.dev/hilt/",
        licenseText = "Copyright (c) Google LLC\n\n$APACHE_2_0_TEXT"
    ),
    OpenSourceNotice(
        id = "kotlin",
        name = "Kotlin, Coroutines, Serialization & Ktor",
        version = "Ktor 2.3.12 · Coroutines 1.8.1",
        licenseName = "Apache-2.0",
        category = OpenSourceCategory.ANDROID,
        summaryRes = R.string.license_summary_kotlin,
        copyright = "Copyright (c) JetBrains s.r.o.",
        projectUrl = "https://kotlinlang.org/",
        licenseText = "Copyright (c) JetBrains s.r.o.\n\n$APACHE_2_0_TEXT"
    ),
    OpenSourceNotice(
        id = "azure-speech",
        name = "Microsoft Azure AI Speech SDK",
        version = "1.51.0",
        licenseName = "Microsoft Software License",
        category = OpenSourceCategory.THIRD_PARTY_SDK,
        summaryRes = R.string.license_summary_azure_speech,
        copyright = "Copyright (c) Microsoft Corporation",
        projectUrl = "https://learn.microsoft.com/azure/ai-services/speech-service/",
        licenseText = MICROSOFT_SPEECH_SDK_NOTICE
    )
)
