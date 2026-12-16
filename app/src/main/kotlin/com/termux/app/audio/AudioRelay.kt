package com.termux.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.termux.shared.logger.Logger
import com.termux.shared.termux.TermuxConstants
import java.io.File
import java.io.FileDescriptor

/**
 * Plays PCM that PulseAudio writes into [FIFO_PATH] on an output device chosen by the user.
 *
 * Android sends media to the most recently connected headset, and a native program cannot choose another device:
 * Termux's PulseAudio output modules (OpenSL ES, AAudio) have no device option. An app can choose, per AudioTrack.
 * So `termux-audio-output speaker|bluetooth` points PulseAudio at a `module-pipe-sink` writing into the FIFO, and
 * this relay plays it with [AudioTrack.setPreferredDevice].
 *
 * The pipe sink blocks when the FIFO is full, so playback through the AudioTrack paces PulseAudio: there is no
 * clock drift between the two. The FIFO is shrunk to [PIPE_BYTES] to keep the added delay small.
 */
object AudioRelay {

    private const val LOG_TAG = "AudioRelay"
    private const val PREFS = "audio_relay"
    private const val KEY_OUTPUT = "output"

    const val OUTPUT_AUTO = "auto"
    const val OUTPUT_SPEAKER = "speaker"
    const val OUTPUT_BLUETOOTH = "bluetooth"

    /** Must match the `file=` argument written by `termux-audio-output`. */
    @JvmField
    val FIFO_PATH = "${TermuxConstants.TERMUX_PREFIX_DIR_PATH}/tmp/termux-audio-relay"

    /** Must match the pipe sink's `format=s16le rate=48000 channels=2`. */
    private const val SAMPLE_RATE = 48000
    private const val CHANNELS = 2
    private const val FRAME_BYTES = 2 * CHANNELS

    /** 8192 bytes is 43 ms at 48 kHz stereo s16. */
    private const val PIPE_BYTES = 8192

    /** Release the output device after this long without data, so Android's routing applies to other audio. */
    private const val IDLE_RELEASE_MS = 1000

    private const val F_SETPIPE_SZ = 1031

    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var track: AudioTrack? = null
    private var deviceCallback: AudioDeviceCallback? = null

    @JvmStatic
    fun getOutput(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_OUTPUT, OUTPUT_AUTO) ?: OUTPUT_AUTO

    /** Store [output] and start or stop the relay to match. Returns false for an unknown value. */
    @JvmStatic
    @Synchronized
    fun setOutput(context: Context, output: String): Boolean {
        if (output != OUTPUT_AUTO && output != OUTPUT_SPEAKER && output != OUTPUT_BLUETOOTH) return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_OUTPUT, output).apply()
        if (output == OUTPUT_AUTO) stop(context) else start(context)
        track?.let { applyPreferredDevice(context, it) }
        return true
    }

    /** The device the relay plays on now, or null when nothing is playing. */
    @JvmStatic
    fun currentDeviceName(): String? = if (!running) null else track?.routedDevice?.let { "${typeName(it.type)} (${it.productName})" }

    @JvmStatic
    fun isRunning(): Boolean = running

    /** Start the relay if the stored output asks for it; called when the Termux service starts. */
    @JvmStatic
    fun startIfEnabled(context: Context) {
        if (getOutput(context) != OUTPUT_AUTO) start(context)
    }

    @JvmStatic
    @Synchronized
    fun start(context: Context) {
        if (running) return
        val appContext = context.applicationContext
        running = true
        registerDeviceCallback(appContext)
        thread = Thread({ run(appContext) }, "TermuxAudioRelay").apply {
            isDaemon = true
            start()
        }
    }

    @JvmStatic
    @Synchronized
    fun stop(context: Context) {
        running = false
        thread?.interrupt()
        thread = null
        deviceCallback?.let { (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).unregisterAudioDeviceCallback(it) }
        deviceCallback = null
    }

    private fun run(context: Context) {
        var fd: FileDescriptor? = null
        try {
            val fifo = File(FIFO_PATH)
            fifo.parentFile?.mkdirs()
            if (fifo.exists() && !isFifo(fifo)) fifo.delete()
            if (!fifo.exists()) Os.mkfifo(FIFO_PATH, 384) // 0600
            // Read-write, so opening does not wait for a writer and the FIFO never reports end of file.
            fd = Os.open(FIFO_PATH, OsConstants.O_RDWR or OsConstants.O_NONBLOCK, 0)
            try {
                Os.fcntlInt(fd, F_SETPIPE_SZ, PIPE_BYTES)
            } catch (e: Exception) {
                Logger.logWarn(LOG_TAG, "Could not shrink the relay pipe: ${e.message}")
            }

            val buffer = ByteArray(PIPE_BYTES)
            var pending = 0 // bytes of a partial frame carried over
            var lastData = 0L
            val pollFd = StructPollfd().apply { this.fd = fd; events = OsConstants.POLLIN.toShort() }
            while (running) {
                val ready = Os.poll(arrayOf(pollFd), 200)
                val now = System.nanoTime()
                if (ready <= 0) {
                    if (track != null && now - lastData > IDLE_RELEASE_MS * 1_000_000L) releaseTrack()
                    continue
                }
                val read = try {
                    Os.read(fd, buffer, pending, buffer.size - pending)
                } catch (e: android.system.ErrnoException) {
                    if (e.errno == OsConstants.EAGAIN) 0 else throw e
                }
                if (read <= 0) continue
                lastData = now
                val total = pending + read
                val whole = total - total % FRAME_BYTES
                val out = track ?: createTrack(context).also { track = it }
                var offset = 0
                while (offset < whole && running) {
                    val written = out.write(buffer, offset, whole - offset)
                    if (written < 0) break
                    offset += written
                }
                pending = total - whole
                if (pending > 0) System.arraycopy(buffer, whole, buffer, 0, pending)
            }
        } catch (e: Exception) {
            if (running) Logger.logStackTraceWithMessage(LOG_TAG, "Audio relay stopped", e)
        } finally {
            releaseTrack()
            fd?.let { try { Os.close(it) } catch (_: Exception) {} }
            running = false
        }
    }

    private fun createTrack(context: Context): AudioTrack {
        val minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val newTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuffer, PIPE_BYTES) * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        applyPreferredDevice(context, newTrack)
        newTrack.play()
        Logger.logInfo(LOG_TAG, "Relay playing on ${currentDeviceName() ?: "(routing pending)"}")
        return newTrack
    }

    private fun releaseTrack() {
        val old = track ?: return
        track = null
        try {
            old.pause()
            old.flush()
            old.release()
        } catch (_: Exception) {
        }
    }

    /** Speaker, or the connected Bluetooth output for [OUTPUT_BLUETOOTH] (speaker when none is connected). */
    private fun pickDevice(context: Context): AudioDeviceInfo? {
        val devices = (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val speaker = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        if (getOutput(context) == OUTPUT_BLUETOOTH) {
            val bluetooth = devices.firstOrNull { isBluetoothMedia(it.type) }
            if (bluetooth != null) return bluetooth
        }
        return speaker
    }

    private fun applyPreferredDevice(context: Context, target: AudioTrack) {
        target.setPreferredDevice(pickDevice(context))
    }

    private fun registerDeviceCallback(context: Context) {
        if (deviceCallback != null) return
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                track?.let { applyPreferredDevice(context, it) }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                track?.let { applyPreferredDevice(context, it) }
            }
        }
        (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        deviceCallback = callback
    }

    private fun isBluetoothMedia(type: Int): Boolean = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
        (android.os.Build.VERSION.SDK_INT >= 31 &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER))

    private fun isFifo(file: File): Boolean = try {
        OsConstants.S_ISFIFO(Os.stat(file.path).st_mode)
    } catch (_: Exception) {
        false
    }

    private fun typeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "usb"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired"
        else -> if (isBluetoothMedia(type)) "bluetooth" else "type $type"
    }
}
