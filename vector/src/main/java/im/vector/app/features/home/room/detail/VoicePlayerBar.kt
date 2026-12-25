/*
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 */
package im.vector.app.features.home.room.detail

import android.os.Build
import android.text.format.DateUtils
import android.widget.SeekBar
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import im.vector.app.R
import im.vector.app.databinding.ViewVoicePlayerBinding
import im.vector.app.features.home.room.detail.composer.AudioMessageHelper
import im.vector.app.features.home.room.detail.composer.MessageComposerAction
import im.vector.app.features.home.room.detail.composer.MessageComposerViewModel
import im.vector.app.features.home.room.detail.timeline.helper.AudioMessagePlaybackTracker
import im.vector.app.features.voicebroadcast.isVoiceBroadcast
import im.vector.lib.strings.CommonStrings
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.getRootThreadEventId
import org.matrix.android.sdk.api.session.room.model.message.MessageAudioContent
import org.matrix.android.sdk.api.session.room.model.message.asMessageAudioEvent
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.room.timeline.getLastMessageContent
import java.text.DateFormat
import java.util.Date

/** The SDK timeline is newest first. Never cross another message, thread or broadcast. */
internal fun List<TimelineEvent>.adjacentVoice(id: String, newer: Boolean): TimelineEvent? {
    val index = indexOfFirst { it.eventId == id }
    if (index < 0) return null
    val thread = get(index).root.getRootThreadEventId()
    val step = if (newer) -1 else 1
    var cursor = index + step
    while (cursor in indices) {
        val event = get(cursor)
        cursor += step
        if (event.root.getRootThreadEventId() != thread) continue
        when (event.root.getClearType()) {
            EventType.MESSAGE -> {
                val audio = event.getLastMessageContent() as? MessageAudioContent ?: return null
                if (audio.voiceMessageIndicator == null || event.root.asMessageAudioEvent().isVoiceBroadcast()) return null
                return event
            }
            EventType.STICKER, EventType.ENCRYPTED -> return null
        }
    }
    return null
}

internal class VoicePlayerBar(
        private val ui: ViewVoicePlayerBinding,
        private val composer: MessageComposerViewModel,
        private val timeline: TimelineViewModel,
        private val tracker: AudioMessagePlaybackTracker,
) : DefaultLifecycleObserver {
    private val player = composer.voicePlayer
    private val context = ui.root.context
    private var displayed: String? = null
    private var snapshot: List<TimelineEvent>? = null
    private var dragging = false
    private val updateSpeed: (Float) -> Unit = {
        val label = tracker.speedLabel(it)
        ui.speedVoice.text = label
        ui.speedVoice.contentDescription = context.getString(R.string.voice_player_speed, label)
    }

    fun bind(owner: LifecycleOwner) {
        owner.lifecycle.addObserver(this)
        player.voiceStatus.observe(owner) { render(it) }
        player.onVoiceEnded = { move(it, true) }
        tracker.speedListeners.add(updateSpeed)
        updateSpeed(tracker.speed(context))
        ui.speedVoice.isVisible = Build.VERSION.SDK_INT >= 23
        ui.speedVoice.setOnClickListener { tracker.cycleSpeed(context) }
        ui.voiceSource.setOnClickListener {
            displayed?.let { timeline.handle(RoomDetailAction.NavigateToEvent(it, true)) }
        }
        ui.playVoice.setOnClickListener { displayed?.let { player.toggleExisting(it) } }
        ui.previousVoice.setOnClickListener { displayed?.let { move(it, false) } }
        ui.nextVoice.setOnClickListener { displayed?.let { move(it, true) } }
        ui.closePlayer.setOnClickListener { composer.closeVoicePlayer() }
        ui.muteVoice.setOnClickListener {
            player.muted = !player.muted
            showOptions()
        }
        ui.autoplayVoice.setOnClickListener {
            player.autoplay = !player.autoplay
            showOptions()
        }
        showOptions()
        ui.voiceSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                if (dragging) seek(bar)
                dragging = false
            }
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser && !dragging) seek(bar)
            }
        })
    }

    private fun seek(bar: SeekBar) {
        val status = player.voiceStatus.value ?: return
        player.movePlaybackTo(status.id, bar.progress.toFloat() / bar.max, status.duration)
    }

    private fun showOptions() {
        ui.muteVoice.setImageResource(if (player.muted) R.drawable.ic_voice_player_silent else R.drawable.ic_voice_player_sound)
        ui.muteVoice.contentDescription = context.getString(if (player.muted) R.string.voice_player_unmute else R.string.voice_player_mute)
        ui.autoplayVoice.isSelected = player.autoplay
        ui.autoplayVoice.alpha = if (player.autoplay) 1f else 0.38f
        ui.autoplayVoice.contentDescription = context.getString(
                if (player.autoplay) R.string.voice_player_autoplay_on else R.string.voice_player_autoplay_off
        )
    }

    private fun move(id: String, newer: Boolean) {
        val next = timeline.voiceTimeline.adjacentVoice(id, newer) ?: return
        val audio = next.getLastMessageContent() as? MessageAudioContent ?: return
        composer.handle(MessageComposerAction.PlayOrPauseVoicePlayback(next.eventId, audio))
    }

    private fun render(status: AudioMessageHelper.VoiceStatus?) {
        ui.root.isVisible = status != null
        if (status == null) {
            displayed = null
            snapshot = null
            dragging = false
            return
        }
        val events = timeline.voiceTimeline
        if (displayed != status.id || snapshot !== events) {
            val changed = displayed != status.id
            displayed = status.id
            snapshot = events
            val event = events.firstOrNull { it.eventId == status.id }
            if (event != null) {
                val sender = event.senderInfo.disambiguatedDisplayName
                val date = event.root.originServerTs?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(it)) }.orEmpty()
                ui.voiceSource.text = "$sender\n$date"
                ui.voiceSource.contentDescription = context.getString(R.string.voice_player_jump, sender, date)
            } else if (changed) {
                ui.voiceSource.text = status.id
                ui.voiceSource.contentDescription = status.id
            }
            listOf(ui.previousVoice to false, ui.nextVoice to true).forEach { (button, newer) ->
                button.isEnabled = events.adjacentVoice(status.id, newer) != null
                button.alpha = if (button.isEnabled) 1f else 0.3f
            }
        }
        val ready = status.duration > 0
        ui.playVoice.isEnabled = ready
        ui.playVoice.alpha = if (ready) 1f else 0.35f
        ui.voiceSeek.isEnabled = ready
        if (!ready) {
            ui.elapsed.text = "…"
            ui.voiceSeek.progress = 0
            return
        }
        ui.playVoice.setImageResource(if (status.playing) R.drawable.ic_play_pause_pause else R.drawable.ic_play_pause_play)
        ui.playVoice.contentDescription = context.getString(
                if (status.playing) CommonStrings.a11y_pause_voice_message else CommonStrings.a11y_play_voice_message
        )
        val elapsed = DateUtils.formatElapsedTime(status.position / 1000L)
        val duration = DateUtils.formatElapsedTime(status.duration / 1000L)
        ui.elapsed.text = "$elapsed / $duration"
        if (!dragging) ui.voiceSeek.progress = (status.position * 1000L / status.duration).toInt()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        tracker.speedListeners.remove(updateSpeed)
        player.onVoiceEnded = null
    }
}
