/*
 * Copyright (C) 2021 Chaldeaprjkt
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
package com.android.gamespace.utils.di

import android.content.Context
import com.google.gson.Gson
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import com.android.gamespace.data.AppSettings
import com.android.gamespace.data.GameSession
import com.android.gamespace.data.SystemSettings
import com.android.gamespace.utils.FpsRecorder
import com.android.gamespace.utils.GameModeUtils
import com.android.gamespace.utils.ScreenUtils
import com.android.gamespace.utils.TaskFpsMonitor
import com.android.gamespace.utils.VoiceChangerController
import javax.inject.Singleton


@Module
@InstallIn(SingletonComponent::class)
object MainModule {
    @Provides
    fun provideBaseGson() = Gson()

    @Provides
    @Singleton
    fun provideScreenUtils(@ApplicationContext context: Context) = ScreenUtils(context)

    @Provides
    @Singleton
    fun provideTaskFpsMonitor(@ApplicationContext context: Context) = TaskFpsMonitor(context)

    @Provides
    @Singleton
    fun provideFpsRecorder(@ApplicationContext context: Context, fpsMonitor: TaskFpsMonitor) =
        FpsRecorder(context, fpsMonitor)

    @Provides
    @Singleton
    fun provideGameModeUtils(@ApplicationContext context: Context) = GameModeUtils(context)

    @Provides
    @Singleton
    fun provideAppSettings(@ApplicationContext context: Context) = AppSettings(context)

    @Provides
    @Singleton
    fun provideSystemSettings(@ApplicationContext context: Context, gameModeUtils: GameModeUtils) =
        SystemSettings(context, gameModeUtils)

    @Provides
    @Singleton
    fun provideGameSession(
        @ApplicationContext context: Context,
        appSettings: AppSettings,
        systemSettings: SystemSettings,
        gson: Gson
    ) = GameSession(context, appSettings, systemSettings, gson)

    @Provides
    @Singleton
    fun provideVoiceChangerController(
        @ApplicationContext context: Context,
        appSettings: AppSettings
    ) = VoiceChangerController(context, appSettings)
}
