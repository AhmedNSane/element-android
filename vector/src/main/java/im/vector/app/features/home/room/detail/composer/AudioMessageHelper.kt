/*
 * Copyright 2021-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.composer

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import androidx.lifecycle.MutableLiveData
import androidx.core.content.FileProvider
import im.vector.app.core.resources.BuildMeta
import im.vector.app.features.home.room.detail.timeline.helper.AudioMessagePlaybackTracker
import im.vector.app.features.voice.VoiceFailure
import im.vector.app.features.voice.VoiceRecorder
import im.vector.app.features.voice.VoiceRecorderProvider
import im.vector.lib.core.utils.timer.CountUpTimer
import im.vector.lib.multipicker.entity.MultiPickerAudioType
import im.vector.lib.multipicker.utils.toMultiPickerAudioType
import org.matrix.android.sdk.api.extensions.orFalse
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import javax.inject.Inject

/**
 * Helper class to record audio for voice messages.
 */
class AudioMessageHelper @Inject constructor(
        private val context: Context,
        private val playbackTracker: AudioMessagePlaybackTracker,
        private val buildMeta: BuildMeta,
        voiceRecorderProvider: VoiceRecorderProvider
) {
    data class VoiceStatus(val id: String, val playing: Boolean, val position: Int, val duration: Int)

    val voiceStatus = MutableLiveData<VoiceStatus?>()

    fun showPendingVoice(id: String) {
        voiceStatus.value = VoiceStatus(id, false, 0, 0)
    }

    var onVoiceEnded: ((String) -> Unit)? = null
    var onVoiceError: ((Throwable) -> Unit)? = null
    private val preferences = context.getSharedPreferences("voice_player", Context.MODE_PRIVATE)
    var autoplay: Boolean
        get() = preferences.getBoolean("autoplay", true)
        set(value) { preferences.edit().putBoolean("autoplay", value).apply() }
    var muted = false
        set(value) {
            field = value
            if ((voiceStatus.value?.duration ?: 0) > 0) applyVolume()
        }

    private fun applyVolume() {
        val level = if (muted) 0f else 1f
        mediaPlayer?.setVolume(level, level)
    }

    private val speedListener: (Float) -> Unit = { speed ->
        val player = mediaPlayer
        // setPlaybackParams starts a paused MediaPlayer, so defer until resume.
        if (player != null && voiceStatus.value?.playing == true) applySpeed(player, speed)
    }

    private fun applySpeed(player: MediaPlayer, speed: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                player.playbackParams = player.playbackParams.setPitch(1f).setSpeed(speed)
            } catch (failure: RuntimeException) {
                Timber.w(failure, "Playback speed unsupported by decoder")
            }
        }
    }

    private var mediaPlayer: MediaPlayer? = null
    private var currentPlayingId: String? = null
    private val voiceRecorder: VoiceRecorder by lazy { voiceRecorderProvider.provideVoiceRecorder() }

    private val amplitudeList = mutableListOf<Int>()

    private var amplitudeTicker: CountUpTimer? = null
    private var playbackTicker: CountUpTimer? = null

    fun initializeRecorder(roomId: String, attachmentData: ContentAttachmentData) {
        voiceRecorder.initializeRecord(roomId, attachmentData)
        amplitudeList.clear()
        attachmentData.waveform?.let {
            amplitudeList.addAll(it)
            playbackTracker.updateCurrentRecording(AudioMessagePlaybackTracker.RECORDING_ID, amplitudeList)
        }
    }

    fun startRecording(roomId: String) {
        stopPlayback()
        playbackTracker.pauseAllPlaybacks()
        amplitudeList.clear()

        try {
            voiceRecorder.startRecord(roomId)
        } catch (failure: Throwable) {
            Timber.e(failure, "Unable to start recording")
            throw VoiceFailure.UnableToRecord(failure)
        }
        startRecordingAmplitudes()
    }

    fun stopRecording(): MultiPickerAudioType? {
        val voiceMessageFile = tryOrNull("Cannot stop media recorder!") {
            voiceRecorder.stopRecord()
            voiceRecorder.getVoiceMessageFile()
        }

        tryOrNull("Cannot stop media recording amplitude") {
            stopRecordingAmplitudes()
        }

        return try {
            voiceMessageFile?.let {
                val outputFileUri = FileProvider.getUriForFile(context, buildMeta.applicationId + ".fileProvider", it, "Voice message.${it.extension}")
                outputFileUri
                        .toMultiPickerAudioType(context)
                        ?.apply {
                            waveform = if (amplitudeList.size < 50) {
                                amplitudeList
                            } else {
                                amplitudeList.chunked(amplitudeList.size / 50) { items -> items.maxOrNull() ?: 0 }
                            }
                        }
            }
        } catch (e: FileNotFoundException) {
            Timber.e(e, "Cannot stop voice recording")
            null
        } catch (e: RuntimeException) {
            Timber.e(e, "Error while retrieving metadata")
            null
        }
    }

    /**
     * When entering in playback mode actually.
     */
    fun pauseRecording() {
        // TODO should we pause instead of stop?
        voiceRecorder.stopRecord()
        stopRecordingAmplitudes()
    }

    fun deleteRecording() {
        tryOrNull("Cannot stop media recording amplitude") {
            stopRecordingAmplitudes()
        }
        tryOrNull("Cannot stop media recorder!") {
            voiceRecorder.cancelRecord()
        }
    }

    fun startOrPauseRecordingPlayback() {
        voiceRecorder.getVoiceMessageFile()?.let {
            startOrPausePlayback(AudioMessagePlaybackTracker.RECORDING_ID, it)
        }
    }

    fun toggleExisting(id: String): Boolean {
        val player = mediaPlayer ?: return false
        if (currentPlayingId != id) return false
        val status = voiceStatus.value
        if (status == null) {
            if (playbackTracker.getPlaybackState(id) !is AudioMessagePlaybackTracker.Listener.State.Playing) return false
            stopPlayback()
            return true
        }
        if (status.duration == 0) return false
        if (status.playing) {
            player.pause()
            stopPlaybackTicker()
            val position = player.currentPosition
            playbackTracker.updatePausedAtPlaybackTime(id, position, position.toFloat() / status.duration)
            voiceStatus.value = status.copy(playing = false, position = position)
        } else {
            applySpeed(player, playbackTracker.speed(context))
            player.start()
            playbackTracker.startPlayback(id)
            voiceStatus.value = status.copy(playing = true)
            startPlaybackTicker(id)
        }
        return true
    }

    fun startOrPausePlayback(id: String, file: File, voice: Boolean = false) {
        if (toggleExisting(id)) return
        val pause = playbackTracker.getPlaybackState(id) is AudioMessagePlaybackTracker.Listener.State.Playing
        if (mediaPlayer != null) stopPlayback()
        stopRecordingAmplitudes()
        if (pause) {
            playbackTracker.pausePlayback(id)
            return
        }
        val position = playbackTracker.getPlaybackTime(id) ?: 0
        val player = MediaPlayer()
        mediaPlayer = player
        currentPlayingId = id
        try {
            player.setAudioAttributes(AudioAttributes.Builder()
                    .setContentType(if (voice) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA).build())
            FileInputStream(file).use { player.setDataSource(it.fd) }
            player.setOnErrorListener { failed, _, _ ->
                if (mediaPlayer === failed) failPlayback(id, IllegalStateException("Audio decoder failed"))
                true
            }
            player.setOnCompletionListener { finished ->
                if (mediaPlayer === finished) {
                    stopPlayback()
                    playbackTracker.stopPlaybackOrRecorder(id)
                    if (voice && autoplay) onVoiceEnded?.invoke(id)
                }
            }
            player.setOnPreparedListener { ready ->
                if (mediaPlayer !== ready) return@setOnPreparedListener
                try {
                    val duration = ready.duration.coerceAtLeast(1)
                    if (position in 1 until duration) ready.seekTo(position)
                    if (voice) {
                        applyVolume()
                        applySpeed(ready, playbackTracker.speed(context))
                        playbackTracker.speedListeners.add(speedListener)
                        voiceStatus.value = VoiceStatus(id, true, position, duration)
                    }
                    ready.start()
                    playbackTracker.startPlayback(id)
                    startPlaybackTicker(id)
                } catch (failure: RuntimeException) {
                    failPlayback(id, failure)
                }
            }
            player.prepareAsync()
        } catch (failure: Exception) {
            stopPlayback()
            throw VoiceFailure.UnableToPlay(failure)
        }
    }

    private fun failPlayback(id: String, failure: Throwable) {
        stopPlayback()
        playbackTracker.onError(id, failure)
        onVoiceError?.invoke(VoiceFailure.UnableToPlay(failure))
    }

    fun stopPlayback() {
        stopPlaybackTicker()
        playbackTracker.speedListeners.remove(speedListener)
        currentPlayingId?.let { playbackTracker.pausePlayback(it) }
        currentPlayingId = null
        val old = mediaPlayer
        mediaPlayer = null
        old?.release()
        voiceStatus.value = null
    }

    fun movePlaybackTo(id: String, percentage: Float, totalDuration: Int) {
        if (voiceStatus.value?.let { it.id == id && it.duration == 0 } == true) return
        val fraction = percentage.coerceIn(0f, 1f)
        val position = (totalDuration * fraction).toInt()
        if (currentPlayingId == id && playbackTracker.getPlaybackState(id) is AudioMessagePlaybackTracker.Listener.State.Playing) {
            mediaPlayer?.seekTo(position)
            playbackTracker.updatePlayingAtPlaybackTime(id, position, fraction)
        } else {
            if (currentPlayingId == id && voiceStatus.value != null) mediaPlayer?.seekTo(position)
            playbackTracker.updatePausedAtPlaybackTime(id, position, fraction)
        }
        voiceStatus.value?.takeIf { it.id == id }?.let { voiceStatus.value = it.copy(position = position) }
    }

    private fun startRecordingAmplitudes() {
        amplitudeTicker?.stop()
        amplitudeTicker = CountUpTimer(intervalInMs = 50).apply {
            tickListener = CountUpTimer.TickListener { onAmplitudeTick() }
            start()
        }
    }

    private fun onAmplitudeTick() {
        try {
            val maxAmplitude = voiceRecorder.getMaxAmplitude()
            amplitudeList.add(maxAmplitude)
            playbackTracker.updateCurrentRecording(AudioMessagePlaybackTracker.RECORDING_ID, amplitudeList)
        } catch (e: IllegalStateException) {
            Timber.e(e, "Cannot get max amplitude. Amplitude recording timer will be stopped.")
            stopRecordingAmplitudes()
        } catch (e: RuntimeException) {
            Timber.e(e, "Cannot get max amplitude (native error). Amplitude recording timer will be stopped.")
            stopRecordingAmplitudes()
        }
    }

    private fun stopRecordingAmplitudes() {
        amplitudeTicker?.stop()
        amplitudeTicker = null
    }

    private fun startPlaybackTicker(id: String) {
        playbackTicker?.stop()
        playbackTicker = CountUpTimer(intervalInMs = 200).apply {
            tickListener = CountUpTimer.TickListener { onPlaybackTick(id) }
            start()
        }
        onPlaybackTick(id)
    }

    private fun onPlaybackTick(id: String) {
        if (mediaPlayer?.isPlaying.orFalse()) {
            val currentPosition = mediaPlayer?.currentPosition ?: 0
            val totalDuration = mediaPlayer?.duration?.coerceAtLeast(1) ?: 1
            val percentage = currentPosition.toFloat() / totalDuration
            playbackTracker.updatePlayingAtPlaybackTime(id, currentPosition, percentage)
            voiceStatus.value?.let { voiceStatus.value = it.copy(position = currentPosition) }
        }
    }

    private fun stopPlaybackTicker() {
        playbackTicker?.stop()
        playbackTicker = null
    }

    fun stopTracking() {
        playbackTracker.unregisterListeners()
    }

    fun stopAllVoiceActions(deleteRecord: Boolean = true): MultiPickerAudioType? {
        val audioType = stopRecording()
        stopPlayback()
        if (deleteRecord) {
            deleteRecording()
        }
        return audioType
    }
}
