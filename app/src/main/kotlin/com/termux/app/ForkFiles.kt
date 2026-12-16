package com.termux.app

import android.content.Context
import android.system.Os
import com.termux.shared.logger.Logger
import com.termux.shared.termux.TermuxConstants
import java.io.File

/**
 * Keeps this fork's own files in `$PREFIX` equal to the copies in the app's assets: commands that belong to no
 * package (`termux-audio-output`, `termux-fork-changes`) and the fork changes guide they show. Writing them at service
 * start also updates them when the app is upgraded. See docs/FORK_CHANGES.md.
 */
object ForkFiles {

    private const val LOG_TAG = "ForkFiles"

    private class Entry(val asset: String, val relativePath: String, val mode: Int)

    private val ENTRIES = listOf(
        Entry("termux-scripts/termux-audio-output", "bin/termux-audio-output", 448), // 0700
        Entry("termux-scripts/termux-fork-changes", "bin/termux-fork-changes", 448), // 0700
        Entry("fork-docs/FORK_CHANGES.md", "share/doc/termux-kotlin/FORK_CHANGES.md", 384), // 0600
    )

    @JvmStatic
    fun installAsync(context: Context) {
        val appContext = context.applicationContext
        Thread({ install(appContext) }, "TermuxForkFiles").start()
    }

    private fun install(context: Context) {
        // Bootstrap not installed yet: the next service start installs them.
        if (!File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "bin").isDirectory) return
        for (entry in ENTRIES) {
            try {
                val wanted = context.assets.open(entry.asset).use { it.readBytes() }
                val target = File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, entry.relativePath)
                if (target.isFile && target.readBytes().contentEquals(wanted)) continue
                target.parentFile?.mkdirs()
                val temporary = File(target.parentFile, ".${target.name}.tmp")
                temporary.writeBytes(wanted)
                Os.chmod(temporary.path, entry.mode)
                if (!temporary.renameTo(target)) throw IllegalStateException("rename to ${target.path} failed")
                Logger.logInfo(LOG_TAG, "Installed ${target.path}")
            } catch (e: Exception) {
                Logger.logWarn(LOG_TAG, "Could not install ${entry.relativePath}: ${e.message}")
            }
        }
    }
}
