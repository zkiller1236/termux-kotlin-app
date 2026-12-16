package com.termux.app.audio

import android.content.Context
import android.system.Os
import com.termux.shared.logger.Logger
import com.termux.shared.termux.TermuxConstants
import java.io.File

/**
 * Keeps `$PREFIX/bin/termux-audio-output` equal to the copy in the app's assets. It is this fork's own command, so it
 * is not in any package; writing it at service start also updates it when the app is upgraded.
 */
object AudioOutputCommand {

    private const val LOG_TAG = "AudioOutputCommand"
    private const val ASSET = "termux-scripts/termux-audio-output"

    @JvmStatic
    fun installAsync(context: Context) {
        val appContext = context.applicationContext
        Thread({ install(appContext) }, "TermuxAudioOutputCommand").start()
    }

    private fun install(context: Context) {
        try {
            val bin = File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "bin")
            if (!bin.isDirectory) return // Bootstrap not installed yet; the next service start installs it.
            val wanted = context.assets.open(ASSET).use { it.readBytes() }
            val target = File(bin, "termux-audio-output")
            if (target.isFile && target.readBytes().contentEquals(wanted)) return
            val temporary = File(bin, ".termux-audio-output.tmp")
            temporary.writeBytes(wanted)
            Os.chmod(temporary.path, 448) // 0700
            if (!temporary.renameTo(target)) throw IllegalStateException("rename to ${target.path} failed")
            Logger.logInfo(LOG_TAG, "Installed ${target.path}")
        } catch (e: Exception) {
            Logger.logWarn(LOG_TAG, "Could not install termux-audio-output: ${e.message}")
        }
    }
}
