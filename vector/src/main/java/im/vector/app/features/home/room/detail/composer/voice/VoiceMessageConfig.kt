/*
 * Copyright 2022-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.composer.voice

data class VoiceMessageConfig(
        val lengthLimitMs: Long
) {
    fun limitFor(value: String?): Long? = when (value) {
        "unlimited" -> null
        "5", "15", "30", "60" -> value.toLong() * 60_000L
        else -> lengthLimitMs
    }

    companion object {
        const val LIMIT_KEY = "voice_recording_limit_minutes"
    }
}
