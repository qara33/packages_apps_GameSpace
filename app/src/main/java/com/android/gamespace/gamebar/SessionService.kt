/*
 * Copyright (C) 2021 Chaldeaprjkt
 * Copyright (C) 2022-2024 crDroid Android Project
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
package com.android.gamespace.gamebar

import android.annotation.SuppressLint
import android.app.ActivityTaskManager
import android.app.GameManager
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import android.os.UserHandle
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import com.android.gamespace.data.AppSettings
import com.android.gamespace.data.GameSession
import com.android.gamespace.data.SystemSettings
import com.android.gamespace.display.DisplayEnhancer
import com.android.gamespace.utils.GameModeUtils
import com.android.gamespace.utils.ScreenUtils
import com.android.gamespace.utils.VoiceChangerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint(Service::class)
class SessionService : Hilt_SessionService() {
    @Inject
    lateinit var appSettings: AppSettings

    @Inject
    lateinit var settings: SystemSettings

    @Inject
    lateinit var session: GameSession

    @Inject
    lateinit var screenUtils: ScreenUtils

    @Inject
    lateinit var gameModeUtils: GameModeUtils

    @Inject
    lateinit var callListener: CallListener

    @Inject
    lateinit var displayEnhancer: DisplayEnhancer

    @Inject
    lateinit var voiceChangerController: VoiceChangerController

    private val scope = CoroutineScope(Job() + Dispatchers.IO)
    private var isRunning = false
    
    private var tarketPkgName = ""

    private val gameBarConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            isBarConnected = true
            gameBar = (service as GameBarService.GameBarBinder).getService()
            onGameBarReady()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBarConnected = false
            stopSelf()
        }
    }

    private lateinit var gameBar: GameBarService
    private lateinit var gameManager: GameManager
    private var isBarConnected = false
    private var commandIntent: Intent? = null

    private var dndEnabledByUs = false
    private var previousDndFilter = NotificationManager.INTERRUPTION_FILTER_ALL

    @SuppressLint("WrongConstant")
    override fun onCreate() {
        super.onCreate()
        isRunning = true
        alive = true
        try {
            screenUtils.bind()
        } catch (e: RemoteException) {
            Log.e(TAG, "Error binding ScreenUtils: $e")
        }
        gameManager = getSystemService(Context.GAME_SERVICE) as GameManager
        gameModeUtils.bind(gameManager)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) {
            Log.w(TAG, "Service is not properly initialized. Stopping.")
            stopSelf()
            return START_NOT_STICKY
        }

        intent?.let { commandIntent = it }
        super.onStartCommand(intent, flags, startId)

        if (intent == null && flags == 0 && startId > 1) {
            return tryStartFromDeath()
        }

        when (intent?.action) {
            START -> startGameBar()
            STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun startGameBar() {
        if (isBarConnected) {
            Log.i(TAG, "GameBar is already connected.")
            return
        }
        Intent(this, GameBarService::class.java).apply {
            bindServiceAsUser(this, gameBarConnection, Context.BIND_AUTO_CREATE, UserHandle.CURRENT)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        screenUtils.bypassCharge(false)
        if (isBarConnected) {
            gameBar.onGameLeave()
            unbindService(gameBarConnection)
        }

        restoreAutoDnd()
        displayEnhancer.stopSession()
        voiceChangerController.onGameStop()
        session.unregister()
        gameModeUtils.unbind()
        screenUtils.unbind()
        callListener.destroy()

        isRunning = false
        alive = false
        super.onDestroy()
    }

    private fun applyAutoDnd() {
        if (!appSettings.autoDnd) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val currentFilter = nm.currentInterruptionFilter
        if (currentFilter == NotificationManager.INTERRUPTION_FILTER_ALL ||
            currentFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) {
            previousDndFilter = currentFilter
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            dndEnabledByUs = true
        }
    }

    private fun restoreAutoDnd() {
        if (!dndEnabledByUs) return
        dndEnabledByUs = false
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.setInterruptionFilter(previousDndFilter)
    }

    private fun onGameBarReady() {
        if (!isBarConnected) {
            Log.w(TAG, "GameBar is not connected. Retrying connection.")
            startGameBar()
            return
        }

        try {
            commandIntent?.let { intent ->
                val app = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: run {
                    Log.e(TAG, "App package name missing in intent. Stopping service.")
                    stopSelf()
                    return
                }
                tarketPkgName = app
                session.unregister()
                session.register(app)
                applyGameModeConfig(app)
                applyAutoDnd()
                displayEnhancer.startSession()
                voiceChangerController.onGameStart(app)
                gameBar.onGameStart()
                screenUtils.stayAwake = appSettings.stayAwake
                screenUtils.lockGesture = appSettings.lockGesture
                screenUtils.bypassCharge(true)
            } ?: run {
                Log.e(TAG, "Command Intent is uninitialized. Stopping service.")
                stopSelf()
            }

            callListener.init()
        } catch (e: Exception) {
            Log.e(TAG, "Error during GameBar initialization: $e")
            stopSelf()
        }
    }

    private fun tryStartFromDeath(): Int {
        if (isBarConnected) {
            return START_STICKY
        }

        if (tarketPkgName.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val focusedApp = ActivityTaskManager.getService()
            ?.focusedRootTaskInfo
            ?.topActivity
            ?.packageName

        if (focusedApp.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!settings.userGames.any { it.packageName == focusedApp }) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (focusedApp != tarketPkgName) {
            stopSelf()
            return START_NOT_STICKY
        }

        commandIntent = Intent(START).putExtra(EXTRA_PACKAGE_NAME, tarketPkgName)
        startGameBar()
        return START_STICKY
    }

    private fun applyGameModeConfig(app: String) {
        val preferred = settings.userGames.firstOrNull { it.packageName == app }
            ?.mode ?: GameModeUtils.defaultPreferredMode
        gameModeUtils.activeGame = settings.userGames.firstOrNull { it.packageName == app }
        scope.launch {
            gameManager.getAvailableGameModes(app)
                .takeIf { it.contains(preferred) }
                ?.run { gameManager.setGameMode(app, preferred) }
        }
    }

    companion object {
        const val TAG = "SessionService"
        const val START = "game_start"
        const val STOP = "game_stop"
        const val EXTRA_PACKAGE_NAME = "package_name"

        /**
         * Whether the service exists. It is only ever in this process, so it can be kept here:
         * asking the activity manager for the list of all running services, which is what this
         * used to do, copies every service of the system through binder, at the start and the end
         * of each game.
         */
        @Volatile
        private var alive = false

        fun start(context: Context, app: String) = Intent(context, SessionService::class.java)
            .apply {
                action = START
                putExtra(EXTRA_PACKAGE_NAME, app)
            }
            .takeIf { !alive }
            ?.run { context.startServiceAsUser(this, UserHandle.CURRENT) }

        fun stop(context: Context) = Intent(context, SessionService::class.java)
            .apply { action = STOP }
            .run {
                // The system forgets a service the moment it is asked to stop it, and onDestroy
                // only follows later. Without this, a game that starts right after another one
                // has stopped could still find the old service "alive" and not start a new one.
                // Stopping one that is not running does nothing, so there is nothing to check.
                alive = false
                context.stopServiceAsUser(this, UserHandle.CURRENT)
            }
    }
}
