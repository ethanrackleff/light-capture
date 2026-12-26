package dev.rackleff.inbox

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer

class NotionTest {
    private val page = "11111111-2222-4333-8444-555555555555"
    private val recorded = LocalDateTime.of(2024, 1, 9, 15, 42)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun onePrivateAppendWithDateAndUnmodifiedTranscript() {
        val transcript = "a".repeat(1999) + "🚲 \"Ride\"\n\\route\t漢字" + "x".repeat(2100)
        var calls = 0
        val client = Notion { request ->
            calls++
            assertEquals("PATCH", request.method)
            assertEquals("https://api.notion.com/v1/blocks/$page/children", request.url.toString())
            assertEquals("Bearer example-key", request.header("Authorization"))
            assertEquals("2026-12-01", request.header("Notion-Version"))
            val body = requireNotNull(request.body)
            assertTrue(body.isOneShot())
            val json = Buffer().also { body.writeTo(it) }.readUtf8()
            assertFalse("example-key" in json)
            val payload = Json.parseToJsonElement(json).jsonObject
            assertEquals("silent", payload.getValue("notifications").jsonObject.getValue("mode").jsonPrimitive.content)
            val children = payload.getValue("children").jsonArray
            assertEquals(2, children.size)
            fun content(index: Int, type: String) =
                children[index].jsonObject.getValue(type).jsonObject.getValue("rich_text").jsonArray.map {
                    it.jsonObject.getValue("text").jsonObject.getValue("content").jsonPrimitive.content
                }
            val heading = content(0, "heading_3").single()
            assertTrue("Jan 9, 2024" in heading && "3:42 PM" in heading)
            val pieces = content(1, "paragraph")
            assertTrue(pieces.all { it.length in 1..2000 && !it.last().isHighSurrogate() })
            assertEquals(transcript, pieces.joinToString(""))
            200
        }
        assertEquals(SendResult.SENT, client.send(page, "example-key", recorded, transcript))
        assertEquals(1, calls)
    }

    @Test fun invalidInputsAndOversizedRequestsNeverReachNetwork() {
        val client = Notion { error("Unexpected send") }
        assertEquals(SendResult.PAGE, client.send("../page", "token", recorded, "x"))
        assertEquals(SendResult.AUTH, client.send(page, "", recorded, "x"))
        assertEquals(SendResult.AUTH, client.send(page, "x\nother", recorded, "x"))
        for (message in listOf("\n ", "x".repeat(200001), "界".repeat(175000))) {
            assertEquals(SendResult.REJECTED, client.send(page, "token", recorded, message))
        }
    }

    @Test fun failuresNeverTriggerAnAutomaticSecondAppend() {
        val cases = mapOf(
            401 to SendResult.AUTH, 403 to SendResult.PAGE, 404 to SendResult.PAGE,
            429 to SendResult.RATE, 529 to SendResult.RATE, 400 to SendResult.REJECTED,
            307 to SendResult.REJECTED, 408 to SendResult.UNCERTAIN,
            500 to SendResult.UNCERTAIN, 503 to SendResult.UNCERTAIN,
            UnknownHostException() to SendResult.OFFLINE, ConnectException() to SendResult.OFFLINE,
            SocketTimeoutException() to SendResult.UNCERTAIN, IOException() to SendResult.UNCERTAIN
        )
        for ((failure, expected) in cases) {
            var calls = 0
            val client = Notion {
                calls++
                if (failure is IOException) throw failure
                failure as Int
            }
            assertEquals(expected, client.send(page.replace("-", ""), "token", recorded, "Hello"))
            assertEquals(1, calls)
        }
    }

    @Test fun pairingRequiresAnExplicitPageAndTokenTogether() {
        val id = page.replace("-", "")
        val key = "ntn_" + "A".repeat(48)
        val valid = "capture:v1:$id:$key"
        val pair = requireNotNull(Pairing.parse(valid))
        assertEquals(id, pair.pageId)
        assertEquals(key, pair.token)
        assertEquals(valid, pair.encoded())
        assertFalse(pair.toString().contains(key))
        assertFalse(pair.toString().contains(id))
        // Old private builds stored just a key. Never guess a page on upgrade.
        for (bad in listOf(key, id, "", " $valid", "$valid ", "$valid\n", "$valid:extra",
                valid.replace("v1", "v2"), valid.replace(id, page), valid.replace(id, "a".repeat(31)),
                valid.replace(id, "../bad"), "capture:v1:$id:", "capture:v1:$id:ntn_bad",
                valid + "x".repeat(300))) {
            assertEquals(null, Pairing.parse(bad))
        }
    }

    @Test fun changingPairingsRoutesOnlyToTheScannedPage() {
        for ((digit, prefix) in listOf("a" to "ntn_", "b" to "secret_")) {
            val id = digit.repeat(32)
            val key = prefix + digit.repeat(42)
            val pairing = requireNotNull(Pairing.parse("capture:v1:$id:$key"))
            val mock = Notion {
                assertEquals("https://api.notion.com/v1/blocks/$id/children", it.url.toString())
                assertEquals("Bearer $key", it.header("Authorization"))
                200
            }
            assertEquals(SendResult.SENT, mock.send(pairing.pageId, pairing.token, recorded, "Test"))
        }
    }
}
