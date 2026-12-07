package com.karoq.vehicle

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Sof Android Native Audio Tizimi (MediaPlayer + AudioTrack).
 * - pixabay.com ochiq manbali (royalty-free) audio resurslari uchun tayyor ulanish katalogi
 * - Real vaqtda RPM, gaz, tormoz, shina chiyillashi (drift) va backfire portlashini ijro etadi
 * - Tarmoq yoki local audio fayllar bo'lmasa ham, ichki past kechikishli PCM sintezatori
 *   barcha ovozlarni uzluksiz chiqarib turadi.
 */
class VehicleAudioEngine(private val context: Context) {

    enum class SoundChannel(val assetFileName: String, val pixabayPageUrl: String) {
        ENGINE_LOOP(
            assetFileName = "audio/engine_loop.mp3",
            pixabayPageUrl = "https://pixabay.com/sound-effects/search/car%20engine%20loop/"
        ),
        THROTTLE_ACCEL(
            assetFileName = "audio/throttle_accel.mp3",
            pixabayPageUrl = "https://pixabay.com/sound-effects/search/car%20acceleration/"
        ),
        BRAKE_STOP(
            assetFileName = "audio/brake_squeak.mp3",
            pixabayPageUrl = "https://pixabay.com/sound-effects/search/car%20brake/"
        ),
        TIRE_DRIFT_SQUEAL(
            assetFileName = "audio/tire_screech.mp3",
            pixabayPageUrl = "https://pixabay.com/sound-effects/search/tire%20screech/"
        ),
        EXHAUST_BACKFIRE(
            assetFileName = "audio/exhaust_backfire.mp3",
            pixabayPageUrl = "https://pixabay.com/sound-effects/search/exhaust%20backfire/"
        )
    }

    data class AudioResourceConfig(
        val remoteUrls: Map<SoundChannel, String> = emptyMap(),
        val useProceduralFallbackIfMissing: Boolean = true
    )

    private var config = AudioResourceConfig()
    private val mediaPlayers = HashMap<SoundChannel, MediaPlayer>()
    private val readyChannels = HashSet<SoundChannel>()

    @Volatile
    private var running = false
    @Volatile
    private var muted = false

    @Volatile
    private var targetRpm = 850f
    @Volatile
    private var targetThrottle = 0f
    @Volatile
    private var targetBrake = 0f
    @Volatile
    private var targetTireSlip = 0f
    @Volatile
    private var targetSpeedMs = 0f
    @Volatile
    private var backfireTrigger = 0f

    private var synthThread: Thread? = null
    private var audioTrack: AudioTrack? = null

    fun configure(resourceConfig: AudioResourceConfig) {
        this.config = resourceConfig
    }

    fun start() {
        if (running) return
        running = true
        prepareExternalOrAssetChannels()
        startProceduralSynthLoop()
    }

    fun stop() {
        running = false
        synthThread?.join(250)
        synthThread = null
        audioTrack?.let {
            try {
                it.pause()
                it.flush()
                it.release()
            } catch (_: Exception) {
            }
        }
        audioTrack = null
        mediaPlayers.values.forEach { mp ->
            try {
                if (mp.isPlaying) mp.stop()
                mp.release()
            } catch (_: Exception) {
            }
        }
        mediaPlayers.clear()
        readyChannels.clear()
    }

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
        if (muted) {
            mediaPlayers.values.forEach { runCatching { it.setVolume(0f, 0f) } }
        }
    }

    fun isMuted(): Boolean = muted

    fun updateTelemetry(snapshot: VehiclePhysicsEngine.VehicleSnapshot) {
        targetRpm = snapshot.engineRpm
        targetThrottle = snapshot.throttleLoad
        targetBrake = snapshot.brakeLoad
        targetTireSlip = snapshot.maxTireSlip
        targetSpeedMs = snapshot.speedMs
        if (snapshot.backfirePulse > 0.45f) {
            backfireTrigger = max(backfireTrigger, snapshot.backfirePulse)
        }
        updateMediaPlayers(snapshot)
    }

    private fun prepareExternalOrAssetChannels() {
        thread(name = "KaroqAudioLoader", isDaemon = true) {
            for (channel in SoundChannel.entries) {
                if (!running) break
                val player = tryCreateMediaPlayer(channel)
                if (player != null) {
                    synchronized(mediaPlayers) {
                        mediaPlayers[channel] = player
                        readyChannels.add(channel)
                    }
                }
            }
        }
    }

    private fun tryCreateMediaPlayer(channel: SoundChannel): MediaPlayer? {
        // 1. Loyiha assets/audio/ ichidan yuklash
        try {
            val afd = context.assets.openFd(channel.assetFileName)
            return MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                isLooping = channel != SoundChannel.EXHAUST_BACKFIRE
                prepare()
                setVolume(0f, 0f)
                if (isLooping) start()
            }
        } catch (_: Exception) {
        }

        // 2. Pixabay yoki tashqi ochiq manbali URL berilgan bo'lsa keshlab yuklash
        val remoteUrl = config.remoteUrls[channel] ?: return null
        return try {
            val cacheFile = File(context.cacheDir, channel.name.lowercase() + ".mp3")
            if (!cacheFile.exists()) {
                val conn = (URL(remoteUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 10000
                }
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { inp ->
                        cacheFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                }
            }
            if (!cacheFile.exists() || cacheFile.length() < 512L) return null
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(cacheFile.absolutePath)
                isLooping = channel != SoundChannel.EXHAUST_BACKFIRE
                prepare()
                setVolume(0f, 0f)
                if (isLooping) start()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun updateMediaPlayers(s: VehiclePhysicsEngine.VehicleSnapshot) {
        if (muted) return
        synchronized(mediaPlayers) {
            mediaPlayers[SoundChannel.ENGINE_LOOP]?.let { mp ->
                val pitch = (0.65f + (s.engineRpm / 6500f) * 1.15f).coerceIn(0.55f, 1.95f)
                val vol = (0.28f + s.throttleLoad * 0.45f).coerceIn(0.2f, 0.85f)
                mp.setVolume(vol, vol)
                applyPitch(mp, pitch)
            }
            mediaPlayers[SoundChannel.THROTTLE_ACCEL]?.let { mp ->
                val vol = (s.throttleLoad * 0.65f).coerceIn(0f, 0.7f)
                mp.setVolume(vol, vol)
                applyPitch(mp, (0.8f + (s.engineRpm / 6800f) * 0.75f).coerceIn(0.75f, 1.65f))
            }
            mediaPlayers[SoundChannel.BRAKE_STOP]?.let { mp ->
                val vol = if (s.brakeLoad > 0.25f && s.speedMs > 1.5f) s.brakeLoad * 0.5f else 0f
                mp.setVolume(vol, vol)
            }
            mediaPlayers[SoundChannel.TIRE_DRIFT_SQUEAL]?.let { mp ->
                val vol = if (s.maxTireSlip > 0.25f && s.speedMs > 2.2f) {
                    ((s.maxTireSlip - 0.25f) * 1.25f).coerceIn(0f, 0.88f)
                } else 0f
                mp.setVolume(vol, vol)
                applyPitch(mp, (0.92f + s.maxTireSlip * 0.25f).coerceIn(0.85f, 1.28f))
            }
            if (s.backfirePulse > 0.75f) {
                mediaPlayers[SoundChannel.EXHAUST_BACKFIRE]?.let { mp ->
                    if (!mp.isPlaying) {
                        mp.setVolume(0.9f, 0.9f)
                        mp.seekTo(0)
                        mp.start()
                    }
                }
            }
        }
    }

    private fun applyPitch(mp: MediaPlayer, pitch: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                val params: PlaybackParams = mp.playbackParams
                params.pitch = pitch
                mp.playbackParams = params
            }
        }
    }

    private fun startProceduralSynthLoop() {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(2048)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack = track
        track.play()

        synthThread = thread(name = "KaroqAudioSynth", isDaemon = true) {
            val chunkSamples = 512
            val buffer = ShortArray(chunkSamples)
            var enginePhase = 0.0
            var squealPhase1 = 0.0
            var squealPhase2 = 0.0
            var smoothRpm = 850f
            var smoothSlip = 0f
            var backfireEnv = 0f

            while (running) {
                if (!config.useProceduralFallbackIfMissing && readyChannels.contains(SoundChannel.ENGINE_LOOP)) {
                    Thread.sleep(20)
                    continue
                }
                if (muted) {
                    buffer.fill(0)
                    track.write(buffer, 0, chunkSamples)
                    continue
                }

                val hasExtEngine = readyChannels.contains(SoundChannel.ENGINE_LOOP)
                val hasExtSqueal = readyChannels.contains(SoundChannel.TIRE_DRIFT_SQUEAL)

                if (backfireTrigger > 0.1f) {
                    backfireEnv = max(backfireEnv, backfireTrigger)
                    backfireTrigger = 0f
                }

                for (i in 0 until chunkSamples) {
                    smoothRpm += (targetRpm - smoothRpm) * 0.004f
                    smoothSlip += (targetTireSlip - smoothSlip) * 0.008f

                    var mix = 0.0

                    // 1. Dvigatel va gaz tovushi (4 silindrli garmonik sintez)
                    if (!hasExtEngine) {
                        val firingHz = (smoothRpm / 60.0) * 2.0
                        enginePhase += (2.0 * PI * firingHz) / sampleRate
                        if (enginePhase > 2.0 * PI) enginePhase -= 2.0 * PI

                        val h1 = sin(enginePhase) * 0.45
                        val h2 = sin(enginePhase * 2.0) * (0.28 + targetThrottle * 0.25)
                        val h3 = sin(enginePhase * 3.0) * (0.12 + targetThrottle * 0.22)
                        val intakeNoise = (Random.nextFloat() * 2f - 1f) * (0.04 + targetThrottle * 0.12)
                        val engineGain = 0.18 + targetThrottle * 0.24 + (smoothRpm / 7000.0) * 0.12
                        mix += (h1 + h2 + h3 + intakeNoise) * engineGain
                    }

                    // 2. Drift shinalari chiyillashi (1150 Hz + 1480 Hz rezonans + ishqalanish shovqini)
                    if (!hasExtSqueal && smoothSlip > 0.24f && targetSpeedMs > 2.0f) {
                        val slipGain = ((smoothSlip - 0.24f) * 1.15f).coerceIn(0f, 0.85f)
                        val mod = 1.0 + 0.04 * sin(squealPhase1 * 0.03)
                        squealPhase1 += (2.0 * PI * 1160.0 * mod) / sampleRate
                        squealPhase2 += (2.0 * PI * 1510.0 * mod) / sampleRate
                        val screech = (sin(squealPhase1) * 0.55 + sin(squealPhase2) * 0.45)
                        val skidHiss = (Random.nextFloat() * 2f - 1f) * 0.28
                        mix += (screech * 0.42 + skidHiss * 0.22) * slipGain * 0.45
                    }

                    // 3. Tormoz berilgandagi ishqalanish tovushi
                    if (targetBrake > 0.25f && targetSpeedMs > 1.5f) {
                        val brakeNoise = (Random.nextFloat() * 2f - 1f) * 0.16 * targetBrake
                        mix += brakeNoise
                    }

                    // 4. Backfire (uzatma almashishdagi qisqa kuchli portlash)
                    if (backfireEnv > 0.01f) {
                        val pop = (Random.nextFloat() * 2f - 1f) * backfireEnv * 0.72
                        mix += pop
                        backfireEnv *= 0.9965f
                    }

                    val clamped = max(-0.95, min(0.95, mix))
                    buffer[i] = (clamped * Short.MAX_VALUE).toInt().toShort()
                }

                track.write(buffer, 0, chunkSamples)
            }
        }
    }
}
