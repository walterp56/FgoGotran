package com.fgogotran.translation.assets

import kotlinx.serialization.Serializable

@Serializable
data class TranslationAssetManifest(
    val manifestVersion: Int,
    val contentVersion: String,
    val schemaVersion: Int,
    val generatedAt: String = "",
    val minimumAppVersion: String = "",
    val releaseNotes: String = "",
    val files: Map<String, TranslationAssetFile> = emptyMap()
)

@Serializable
data class TranslationAssetFile(
    val fileName: String,
    val url: String,
    val sha256: String,
    val size: Long,
    val count: Int = 0
)
