package com.android.gamespace.utils.di

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import com.android.gamespace.data.AppSettings
import com.android.gamespace.data.GameSession
import com.android.gamespace.data.SystemSettings
import com.android.gamespace.utils.FpsRecorder
import com.android.gamespace.utils.TaskFpsMonitor
import com.android.gamespace.utils.GameModeUtils
import com.android.gamespace.utils.ScreenUtils
import com.android.gamespace.utils.VoiceChangerController


@EntryPoint
@InstallIn(SingletonComponent::class)
interface ServiceViewEntryPoint {
    fun appSettings(): AppSettings
    fun systemSettings(): SystemSettings
    fun gameSession(): GameSession
    fun screenUtils(): ScreenUtils
    fun gameModeUtils(): GameModeUtils
    fun fpsRecorder(): FpsRecorder
    fun taskFpsMonitor(): TaskFpsMonitor
    fun voiceChangerController(): VoiceChangerController
}
