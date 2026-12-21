package com.fgogotran.ui

import android.Manifest
import android.content.pm.PackageManager
import com.fgogotran.MainActivity
import com.fgogotran.storylibrary.StoryCatalogRules
import com.fgogotran.storylibrary.StoryChapterRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel

/** StoryLibraryScreen forces both refreshes. Exercise its real parser and search without a CDN. */
internal object OfflineStoryCatalog {
    const val CHAPTER_ID = "main-qa-sample"
    const val TITLE = "QA Story Sample"
    private const val CATALOG = """{"schemaVersion":1,"chapters":[
        {"chapterId":"$CHAPTER_ID","category":"Main Story","latest":true,"titles":{"jp":"$TITLE"}},
        {"chapterId":"event-qa-sample","category":"Events","titles":{"jp":"QA Event Sample"}}
    ]}"""
    private const val BOARD = """{"schemaVersion":1,"announcements":[]}"""

    @OptIn(io.ktor.util.InternalAPI::class)
    fun run(activity: MainActivity, test: (offline: Boolean) -> Unit) {
        if (activity.packageName != "com.fgogotran.qa") return test(false)
        check(activity.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED)
        val repository = activity.storyChapterRepository
        val field = StoryChapterRepository::class.java.getDeclaredField("httpClient")
            .apply { isAccessible = true }
        val original = field.get(repository) as HttpClient
        val engine = object : HttpClientEngineBase("qa-story-catalog") {
            override val config = HttpClientEngineConfig()
            override val supportedCapabilities = setOf(HttpTimeout)
            @Volatile var catalogRead = false
            @Volatile var boardRead = false

            override suspend fun execute(data: HttpRequestData): HttpResponseData {
                check(data.method == HttpMethod.Get)
                val body = when (data.url.toString().substringBefore('?')) {
                    StoryCatalogRules.CATALOG_URL -> CATALOG.also { catalogRead = true }
                    StoryCatalogRules.ANNOUNCEMENTS_URL -> BOARD.also { boardRead = true }
                    else -> error("Unexpected chapter request during offline UI test")
                }
                return HttpResponseData(HttpStatusCode.OK, GMTDate(),
                    headersOf(HttpHeaders.ContentType, "application/json"),
                    HttpProtocolVersion.HTTP_1_1, ByteReadChannel(body), callContext())
            }
        }
        val client = HttpClient(engine)
        try {
            field.set(repository, client)
            test(true)
            check(engine.catalogRead && engine.boardRead) { "Missing offline catalog or board request" }
            check(repository.catalogState.value.error.isBlank() && repository.announcementsState.value.error.isBlank())
        } finally {
            field.set(repository, original)
            client.close()
            engine.close()
        }
    }
}
