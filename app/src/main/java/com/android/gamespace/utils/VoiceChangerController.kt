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
package com.android.gamespace.utils

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import com.android.gamespace.data.AppSettings
import com.android.gamespace.data.VoicePreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.ceil

@Singleton
class VoiceChangerController @Inject constructor(
    private val context: Context,
    private val appSettings: AppSettings,
) {
    private val audioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    private val _activePreset = MutableStateFlow(VoicePreset.ORIGINAL)
    val activePreset: StateFlow<VoicePreset> = _activePreset.asStateFlow()

    private val _isPreviewing = MutableStateFlow(false)
    val isPreviewing: StateFlow<Boolean> = _isPreviewing.asStateFlow()

    private val _previewRemainingSeconds = MutableStateFlow(0)
    val previewRemainingSeconds: StateFlow<Int> = _previewRemainingSeconds.asStateFlow()

    private val _previewLevel = MutableStateFlow(0f)
    val previewLevel: StateFlow<Float> = _previewLevel.asStateFlow()

    private var activePackageName: String? = null
    private var activeTargetUid: Int = 0
    private var pausedForCall: Boolean = false
    private val previewRunning = AtomicBoolean(false)
    private val previewGeneration = AtomicLong(0L)
    @Volatile
    private var previewThread: Thread? = null

    fun onGameStart(packageName: String) {
        activePackageName = packageName
        pausedForCall = false
        activeTargetUid = resolveUid(packageName)

        val initialPreset = if (appSettings.rememberVoicePreset) {
            VoicePreset.fromId(appSettings.getVoicePresetFor(packageName))
        } else {
            VoicePreset.ORIGINAL
        }
        _activePreset.value = initialPreset
        pushAudioParameters(mode = initialPreset.id, uid = activeTargetUid)
    }

    fun setPreset(preset: VoicePreset, persist: Boolean = true) {
        _activePreset.value = preset
        if (persist) {
            activePackageName?.let { pkg ->
                appSettings.setVoicePresetFor(pkg, preset.id)
            }
        }
        if (!pausedForCall) {
            pushAudioParameters(mode = preset.id, uid = activeTargetUid)
        }
    }

    fun resetToOriginal(persist: Boolean = false) {
        stopMicPreview()
        setPreset(VoicePreset.ORIGINAL, persist = persist)
    }

    fun onGameStop() {
        stopMicPreview()
        pausedForCall = false
        activePackageName = null
        activeTargetUid = 0
        _activePreset.value = VoicePreset.ORIGINAL
        pushAudioParameters(mode = VoicePreset.ORIGINAL.id, uid = 0, preview = false)
    }

    fun pauseForCall() {
        if (pausedForCall) return
        pausedForCall = true
        stopMicPreview()
        pushAudioParameters(mode = VoicePreset.ORIGINAL.id, uid = activeTargetUid, preview = false)
    }

    fun resumeAfterCall() {
        if (!pausedForCall) return
        pausedForCall = false
        pushAudioParameters(mode = _activePreset.value.id, uid = activeTargetUid)
    }

    fun toggleMicPreview() {
        if (_isPreviewing.value) {
            stopMicPreview()
        } else {
            startMicPreview()
        }
    }

    fun startMicPreview() {
        if (!previewRunning.compareAndSet(false, true)) return
        val generation = previewGeneration.incrementAndGet()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            previewRunning.set(false)
            Log.w(TAG, "RECORD_AUDIO permission not granted; cannot start mic preview")
            return
        }

        _isPreviewing.value = true
        _previewRemainingSeconds.value = PREVIEW_DURATION_SEC
        _previewLevel.value = 0f

        val previousThread = previewThread
        previewThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var recorder: AudioRecord? = null
            var track: AudioTrack? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            try {
                if (previousThread != null && previousThread !== Thread.currentThread()) {
                    runCatching { previousThread.join(250L) }
                }
                if (previewGeneration.get() != generation || !previewRunning.get()) {
                    return@Thread
                }
                pushPreviewParameter(true)

                val minRecBuf = AudioRecord.getMinBufferSize(
                    PREVIEW_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                val minPlayBuf = AudioTrack.getMinBufferSize(
                    PREVIEW_SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                if (minRecBuf <= 0 || minPlayBuf <= 0) {
                    Log.e(TAG, "Invalid audio buffer sizes: rec=$minRecBuf play=$minPlayBuf")
                    return@Thread
                }

                // 20 ms chunks with generous 4x-8x ring buffers to prevent underruns under game load.
                val chunkSamples = PREVIEW_SAMPLE_RATE / 50
                val recBufSize = maxOf(minRecBuf * 4, chunkSamples * 2 * 8)
                val playBufSize = maxOf(minPlayBuf * 4, chunkSamples * 2 * 8)

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    PREVIEW_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recBufSize,
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    recorder = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        PREVIEW_SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        recBufSize,
                    )
                }

                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    val sessionId = recorder.audioSessionId
                    if (AcousticEchoCanceler.isAvailable()) {
                        runCatching {
                            aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                        }
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        runCatching {
                            ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                        }
                    }
                }

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(PREVIEW_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    )
                    .setBufferSizeInBytes(playBufSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                if (recorder.state != AudioRecord.STATE_INITIALIZED ||
                    track.state != AudioTrack.STATE_INITIALIZED
                ) {
                    Log.e(TAG, "Failed to initialize AudioRecord or AudioTrack for preview")
                    return@Thread
                }

                val buffer = ShortArray(chunkSamples)
                val startTimeMs = System.currentTimeMillis()
                val endTimeMs = startTimeMs + (PREVIEW_DURATION_SEC * 1000L)

                recorder.startRecording()

                // Pre-fill 2 chunks (~40 ms) before starting playback to create a jitter cushion
                // and avoid initial underrun crackles.
                val prefillSilence = ShortArray(chunkSamples)
                track.write(prefillSilence, 0, prefillSilence.size, AudioTrack.WRITE_BLOCKING)
                track.write(prefillSilence, 0, prefillSilence.size, AudioTrack.WRITE_BLOCKING)
                track.play()

                var firstChunk = true
                var uiCounter = 0

                while (previewRunning.get() && previewGeneration.get() == generation
                    && System.currentTimeMillis() < endTimeMs
                ) {
                    val read = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (read > 0) {
                        if (firstChunk) {
                            // 10 ms linear fade-in on first captured chunk to prevent start pop.
                            val ramp = minOf(read, PREVIEW_SAMPLE_RATE / 100)
                            for (i in 0 until ramp) {
                                buffer[i] = ((buffer[i].toInt() * i) / ramp).toShort()
                            }
                            firstChunk = false
                        }
                        val written = track.write(buffer, 0, read, AudioTrack.WRITE_BLOCKING)
                        if (written < 0) {
                            break
                        }

                        // Throttle UI level/countdown updates to reduce Compose recomposition jitter.
                        if ((uiCounter++ and 1) == 0) {
                            var peak = 0
                            for (i in 0 until read step 2) {
                                val sample = abs(buffer[i].toInt())
                                if (sample > peak) peak = sample
                            }
                            _previewLevel.value = (peak / 32768f).coerceIn(0f, 1f)
                            val remainingMs = (endTimeMs - System.currentTimeMillis()).coerceAtLeast(0L)
                            _previewRemainingSeconds.value = ceil(remainingMs / 1000.0).toInt()
                        }
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error during voice changer mic preview", e)
            } finally {
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                runCatching { track?.pause() }
                runCatching { track?.flush() }
                runCatching { track?.stop() }
                runCatching { track?.release() }
                // Only the owning preview session may reset shared state and disable preview param.
                if (previewGeneration.get() == generation) {
                    previewThread = null
                    pushPreviewParameter(false)
                    previewRunning.set(false)
                    _isPreviewing.value = false
                    _previewRemainingSeconds.value = 0
                    _previewLevel.value = 0f
                }
            }
        }, "VoiceChangerPreview").apply { start() }
    }

    fun stopMicPreview() {
        previewGeneration.incrementAndGet()
        previewRunning.set(false)
        if (_isPreviewing.value) {
            _isPreviewing.value = false
            _previewRemainingSeconds.value = 0
            _previewLevel.value = 0f
            pushPreviewParameter(false)
        }
    }

    private fun resolveUid(packageName: String): Int = runCatching {
        context.packageManager.getPackageUid(packageName, 0)
    }.getOrDefault(0)

    private fun pushAudioParameters(mode: Int, uid: Int, preview: Boolean? = null) {
        val params = buildString {
            append("$PARAM_MODE=$mode;$PARAM_UID=$uid")
            if (preview != null) {
                append(";$PARAM_PREVIEW=${if (preview) 1 else 0}")
            }
        }
        runCatching {
            audioManager.setParameters(params)
        }.onFailure {
            Log.e(TAG, "Failed to apply voice changer parameters: $params", it)
        }
    }

    private fun pushPreviewParameter(active: Boolean) {
        runCatching {
            audioManager.setParameters("$PARAM_PREVIEW=${if (active) 1 else 0}")
        }.onFailure {
            Log.e(TAG, "Failed to set voice changer preview=$active", it)
        }
    }

    companion object {
        private const val TAG = "VoiceChangerController"
        private const val PARAM_MODE = "voice_changer_mode"
        private const val PARAM_UID = "voice_changer_uid"
        private const val PARAM_PREVIEW = "voice_changer_preview"
        private const val PREVIEW_SAMPLE_RATE = 48000
        const val PREVIEW_DURATION_SEC = 10
    }
}
