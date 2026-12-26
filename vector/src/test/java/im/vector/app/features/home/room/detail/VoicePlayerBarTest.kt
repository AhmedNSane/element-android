/*
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 */
package im.vector.app.features.home.room.detail

import im.vector.app.features.home.room.detail.composer.voice.VoiceMessageConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.room.sender.SenderInfo
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent

class VoicePlayerBarTest {
    @Test
    fun recordingLimitUsesMillisecondsAndRequiresExplicitUnlimited() {
        val config = VoiceMessageConfig(3_600_000L)
        listOf("5", "15", "30", "60").forEach { assertEquals(it.toLong() * 60_000L, config.limitFor(it)) }
        assertNull(config.limitFor("unlimited"))
        assertEquals(3_600_000L, config.limitFor(null))
        assertEquals(3_600_000L, config.limitFor("bad"))
    }

    private val voice = mapOf(
            "msgtype" to "m.audio", "body" to "Voice", "url" to "mxc://example.org/note",
            "org.matrix.msc3245.voice" to emptyMap<String, Any>()
    )

    private fun event(id: String, type: String = EventType.MESSAGE, body: Map<String, Any> = voice) =
            TimelineEvent(
                    root = Event(eventId = id, type = type, content = body),
                    localId = 0L, eventId = id, displayIndex = 0,
                    senderInfo = SenderInfo("@sender:example.org", "Sender", true, null)
            )

    @Test
    fun followsChronologicalOrderAndSkipsReactions() {
        val events = listOf(event("third"), event("reaction", "m.reaction", emptyMap()), event("second"), event("first"))
        assertEquals("third", events.adjacentVoice("second", true)?.eventId)
        assertEquals("first", events.adjacentVoice("second", false)?.eventId)
        assertNull(events.adjacentVoice("third", true))
        assertNull(events.adjacentVoice("missing", false))
    }

    @Test
    fun stopsAtOtherMessagesAndBroadcasts() {
        listOf(
                event("text", body = mapOf("msgtype" to "m.text", "body" to "Hello")),
                event("song", body = voice - "org.matrix.msc3245.voice"),
                event("broadcast", body = voice + ("io.element.voice_broadcast_chunk" to emptyMap<String, Any>())),
                event("sticker", EventType.STICKER),
                event("encrypted", EventType.ENCRYPTED)
        ).forEach {
            val events = listOf(event("last"), it, event("start"))
            assertNull(it.eventId, events.adjacentVoice("start", true))
        }
    }
}
