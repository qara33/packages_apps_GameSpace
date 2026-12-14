/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.gamespace.data

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.android.gamespace.R

enum class VoicePreset(
    val id: Int,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
) {
    ORIGINAL(0, R.string.voice_preset_original, R.drawable.ic_voice_original),
    GIRL(1, R.string.voice_preset_girl, R.drawable.ic_voice_girl),
    WOMAN(2, R.string.voice_preset_woman, R.drawable.ic_voice_woman),
    MAN(3, R.string.voice_preset_man, R.drawable.ic_voice_man),
    ROBOT(4, R.string.voice_preset_robot, R.drawable.ic_voice_robot),
    CARTOON(5, R.string.voice_preset_cartoon, R.drawable.ic_voice_cartoon);

    val isActive: Boolean
        get() = this != ORIGINAL

    companion object {
        fun fromId(id: Int): VoicePreset = entries.firstOrNull { it.id == id } ?: ORIGINAL
    }
}
