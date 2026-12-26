package dev.rackleff.inbox

import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink

enum class SendResult { SENT, AUTH, PAGE, RATE, OFFLINE, UNCERTAIN, REJECTED }

private val http by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
}

/** Blocking. Appends only the date and note text. The connection needs Insert content. */
class Notion(private val execute: (Request) -> Int = { http.newCall(it).execute().use { res -> res.code } }) {
    fun send(pageId: String, token: String, createdAt: Long, text: String): SendResult {
        if (!PAGE_ID.matches(pageId)) return SendResult.PAGE
        if (token.isEmpty() || token.any { it !in '!'..'~' }) return SendResult.AUTH
        if (text.isBlank() || text.length > 200_000) return SendResult.REJECTED

        // One append avoids partial delivery when a note needs several rich text spans.
        val parts = splitText(text)
        if (parts.size > 100) return SendResult.REJECTED
        val time = DATE.format(Instant.ofEpochMilli(createdAt).atZone(ZoneId.systemDefault()))
        val bytes = buildJsonObject {
            putJsonObject("notifications") { put("mode", "silent") }
            putJsonArray("children") {
                add(block("heading_3", listOf(time)))
                add(block("paragraph", parts))
            }
        }.toString().encodeToByteArray()
        if (bytes.size > 500_000) return SendResult.REJECTED

        val request = Request.Builder()
            .url("https://api.notion.com/v1/blocks/$pageId/children")
            .header("Notion-Version", "2026-12-01")
            .header("Authorization", "Bearer $token")
            .patch(object : RequestBody() {
                // An HTTP 503 with Retry-After: 0 can otherwise replay a non-idempotent PATCH.
                override fun isOneShot() = true
                override fun contentType() = "application/json; charset=utf-8".toMediaType()
                override fun contentLength() = bytes.size.toLong()
                override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
            })
            .build()

        return try {
            when (execute(request)) {
                200 -> SendResult.SENT
                401 -> SendResult.AUTH
                403, 404 -> SendResult.PAGE
                429, 529 -> SendResult.RATE
                408, in 500..599 -> SendResult.UNCERTAIN
                else -> SendResult.REJECTED
            }
        } catch (_: UnknownHostException) {
            SendResult.OFFLINE
        } catch (_: ConnectException) {
            SendResult.OFFLINE
        } catch (_: IOException) {
            // The write may have succeeded before the connection dropped. Check before resending.
            SendResult.UNCERTAIN
        }
    }

    private fun block(type: String, parts: List<String>) = buildJsonObject {
        put("object", "block")
        put("type", type)
        putJsonObject(type) {
            putJsonArray("rich_text") {
                for (part in parts) add(buildJsonObject {
                    put("type", "text")
                    putJsonObject("text") { put("content", part) }
                })
            }
        }
    }

    private fun splitText(text: String) = buildList {
        var start = 0
        while (start < text.length) {
            var end = minOf(start + 2000, text.length)
            if (end < text.length && text[end].isLowSurrogate()) end--
            add(text.substring(start, end))
            start = end
        }
    }

    private companion object {
        val PAGE_ID = Regex("(?i)[a-f0-9]{32}|[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        val DATE = DateTimeFormatter.ofPattern("MMM d, uuuu · h:mm a z", Locale.US)
    }
}
