package com.termux.terminal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.zip.Inflater

/**
 * The kitty graphics protocol: `ESC _ G <control keys> ; <base64 payload> ESC \`.
 *
 * The emulator feeds every byte of an APC string to [feed] between [start] and [end]. Strings not starting with `G`
 * are ignored. The payload is base64-decoded as it streams in, so a large image never sits in memory as text.
 *
 * Supported: actions t, T, p, q, d (all delete selectors); formats 24, 32 and 100 (PNG, decoded by [imageDecoder]);
 * zlib compression; direct, file and temporary-file transmission; chunking; pixel offsets (X, Y); Unicode
 * placeholders (virtual placements); feature queries. Placements stack: a newer one is drawn over the image slices it
 * does not fully hide, and deleting it shows them again ([TerminalBitmap.underlays]). Not supported: shared memory,
 * indexed-colour formats, animation (acknowledged and ignored, so an animated image shows its first frame), z-index
 * (newer is on top; images never go under text), relative placements. Text written over an image replaces it.
 *
 * See https://sw.kovidgoyal.net/kitty/graphics-protocol/
 */
class KittyGraphics(private val host: Host) {

    /** What the protocol needs from the emulator. */
    interface Host {
        val screen: TerminalBuffer
        val cursorRow: Int
        val cursorColumn: Int
        val cellWidthPixels: Int
        val cellHeightPixels: Int

        /** Send [reply] back to the client. */
        fun write(reply: String)

        /** Move the cursor past a placement whose top row is now [topRow], as kitty does. */
        fun moveCursorPastImage(topRow: Int, columns: Int, rows: Int)

        /** Note something only the local user should see, such as why an image file could not be read. */
        fun log(message: String)
    }

    /** Decodes PNG (or any format the platform reads) into pixels; null if it cannot. */
    fun interface ImageDecoder {
        fun decode(data: ByteArray, length: Int, maxPixels: Int): TerminalImage?
    }

    private class Command(val keys: Map<Char, String>) {
        fun char(key: Char, default: Char): Char = keys[key]?.firstOrNull() ?: default
        fun int(key: Char): Int = keys[key]?.toIntOrNull() ?: 0
        fun uint(key: Char): Long = (keys[key]?.toLongOrNull() ?: 0L).let { if (it < 0 || it > 0xFFFF_FFFFL) 0L else it }
        fun has(key: Char) = keys.containsKey(key)
    }

    private class Failure(val reply: String) : Exception(reply)

    /** A growable byte array that refuses to grow past [limit]. */
    private class ByteSink(private val limit: Int) {
        var bytes = ByteArray(1024)
        var size = 0
        var overflow = false

        fun add(b: Int) {
            if (overflow) return
            if (size == bytes.size) {
                if (size >= limit) {
                    overflow = true
                    return
                }
                bytes = bytes.copyOf(minOf(limit, maxOf(1024, size + size / 2)))
            }
            bytes[size++] = b.toByte()
        }
    }

    /** Streaming base64 decoding: whitespace, padding and invalid characters are skipped. */
    private class Base64Decoder {
        private var bits = 0
        private var bitCount = 0

        fun reset() {
            bits = 0
            bitCount = 0
        }

        fun feed(c: Int, sink: ByteSink) {
            val value = when (c) {
                in 'A'.code..'Z'.code -> c - 'A'.code
                in 'a'.code..'z'.code -> c - 'a'.code + 26
                in '0'.code..'9'.code -> c - '0'.code + 52
                '+'.code, '-'.code -> 62
                '/'.code, '_'.code -> 63
                else -> return
            }
            bits = (bits shl 6) or value
            bitCount += 6
            if (bitCount >= 8) {
                bitCount -= 8
                sink.add((bits shr bitCount) and 0xff)
                bits = bits and ((1 shl bitCount) - 1)
            }
        }
    }

    /** A transmission arriving in chunks (`m=1`): its first command and the data so far. */
    private class Pending(val command: Command, val data: ByteSink)

    private var active = false
    private var first = true
    private var inPayload = false
    private val control = StringBuilder()
    private var command: Command? = null
    private var continuation = false
    private var sink: ByteSink? = null
    private val base64 = Base64Decoder()
    private var pending: Pending? = null

    /** An APC string begins. */
    fun start() {
        active = false
        first = true
        inPayload = false
        control.setLength(0)
        command = null
        continuation = false
        sink = null
    }

    /** One code point of the APC string. */
    fun feed(b: Int) {
        if (first) {
            first = false
            active = b == 'G'.code
            return
        }
        if (!active) return
        if (inPayload) {
            sink?.let { base64.feed(b, it) }
        } else if (b == ';'.code) {
            inPayload = true
            beginPayload()
        } else if (control.length < MAX_CONTROL_LENGTH) {
            control.appendCodePoint(b)
        }
    }

    /** The APC string ended with ST. */
    fun end() {
        if (!active) return
        active = false
        if (!inPayload) beginPayload()
        finishCommand()
    }

    /** Drop any half-received transmission, as on a terminal reset. */
    fun reset() {
        start()
        pending = null
    }

    private fun beginPayload() {
        val cmd = parse(control)
        command = cmd
        val inProgress = pending
        continuation = inProgress != null && cmd.keys.keys.all { it == 'm' || it == 'q' || it == 'a' } &&
            cmd.char('a', 't') in "tTqf"
        if (continuation) {
            sink = inProgress!!.data
            return
        }
        pending = null
        base64.reset()
        sink = if (cmd.char('a', 't') in "tTqf") ByteSink(MAX_PAYLOAD_BYTES) else null
    }

    private fun finishCommand() {
        val cmd = command ?: return
        val data = sink
        if (continuation) {
            val inProgress = pending ?: return
            if (inProgress.data.overflow) {
                pending = null
                respond(inProgress.command, "EFBIG:Image data too large", ok = false, quiet = cmd.int('q'))
                return
            }
            if (cmd.int('m') == 1) return
            pending = null
            execute(inProgress.command, inProgress.data, if (cmd.has('q')) cmd.int('q') else inProgress.command.int('q'))
            return
        }
        if (data != null && cmd.int('m') == 1) {
            pending = Pending(cmd, data)
            return
        }
        execute(cmd, data, cmd.int('q'))
    }

    private fun parse(text: CharSequence): Command {
        val keys = HashMap<Char, String>()
        for (pair in text.split(',')) {
            val eq = pair.indexOf('=')
            if (eq != 1) continue
            keys[pair[0]] = pair.substring(2)
        }
        return Command(keys)
    }

    private fun execute(cmd: Command, data: ByteSink?, quiet: Int) {
        // Only ids is the shape of our own reply (`i=31;OK`), echoed back by the tty when nothing reads it. It can
        // never be a valid command (transmitting needs a size or a format), and answering it would be echoed again,
        // in a loop. Measured on the handset: one unread query reply came back 10 times.
        if (cmd.keys.keys.all { it == 'i' || it == 'I' || it == 'p' }) return
        val id = cmd.uint('i')
        val number = cmd.uint('I')
        if (id != 0L && number != 0L) {
            respond(cmd, "EINVAL:Must not specify both i and I", ok = false, quiet = quiet)
            return
        }
        try {
            when (cmd.char('a', 't')) {
                'q' -> {
                    if (cmd.has('e')) {
                        featureQuery(cmd, quiet)
                    } else {
                        load(cmd, data)
                        respond(cmd, "OK", ok = true, quiet = quiet)
                    }
                }
                't', 'T' -> {
                    val image = host.screen.addKittyImage(id, number, load(cmd, data))
                    if (cmd.char('a', 't') == 'T') place(cmd, image)
                    respond(cmd, "OK", ok = true, quiet = quiet, assignedId = image.id)
                }
                'p' -> {
                    val image = findImage(cmd) ?: throw Failure("ENOENT:No such image")
                    place(cmd, image)
                    respond(cmd, "OK", ok = true, quiet = quiet, assignedId = image.id)
                }
                'd' -> delete(cmd)
                'f', 'a', 'c' -> respond(cmd, "OK", ok = true, quiet = quiet) // Animation: acknowledged, ignored.
                else -> throw Failure("EINVAL:Unknown action")
            }
        } catch (f: Failure) {
            respond(cmd, f.reply, ok = false, quiet = quiet)
        } catch (e: OutOfMemoryError) {
            respond(cmd, "ENOMEM:Out of memory", ok = false, quiet = quiet)
        }
    }

    private fun findImage(cmd: Command): KittyImage? {
        val id = cmd.uint('i')
        if (id != 0L) return host.screen.getKittyImage(id)
        val number = cmd.uint('I')
        return if (number != 0L) host.screen.getKittyImageByNumber(number) else null
    }

    private fun respond(cmd: Command, message: String, ok: Boolean, quiet: Int, assignedId: Long = 0) {
        if ((ok && quiet >= 1) || (!ok && quiet >= 2)) return
        val id = cmd.uint('i')
        val number = cmd.uint('I')
        if (id == 0L && number == 0L) return
        val reply = StringBuilder("\u001b_G")
        reply.append("i=").append(if (id != 0L) id else assignedId)
        if (number != 0L) reply.append(",I=").append(number)
        val placementId = cmd.uint('p')
        if (placementId != 0L && cmd.char('a', 't') in "Tp") reply.append(",p=").append(placementId)
        reply.append(';').append(message).append("\u001b\\")
        host.write(reply.toString())
    }

    /** Answer `a=q,e=<action>`: echo the keys we support for that action. See the protocol's feature queries. */
    private fun featureQuery(cmd: Command, quiet: Int) {
        val action = cmd.char('e', ' ')
        val supported = StringBuilder()
        if (action in "tTpqd") {
            supported.append(",e=").append(action)
            for ((key, value) in cmd.keys) {
                val ok = when (key) {
                    'f' -> value in setOf("24", "32", "100")
                    't' -> value in setOf("d", "f", "t")
                    'o' -> value == "z"
                    'U', 'C' -> value == "1"
                    's', 'v', 'S', 'O', 'x', 'y', 'w', 'h', 'c', 'r', 'p', 'X', 'Y' -> true
                    'd' -> action == 'd' && value.length == 1 && value[0] in "aAiInNcCpPqQrRxXyYzZfF"
                    else -> false
                }
                if (ok) supported.append(',').append(key).append('=').append(value)
            }
        }
        if (quiet >= 1) return
        val id = cmd.uint('i')
        if (id == 0L) return
        host.write("\u001b_Gi=$id$supported;OK\u001b\\")
    }

    /** Read, decompress and decode the image data of a transmit or query command. */
    private fun load(cmd: Command, data: ByteSink?): TerminalImage {
        if (data == null) throw Failure("ENODATA:No image data")
        if (data.overflow) throw Failure("EFBIG:Image data too large")
        var bytes: ByteArray
        var length: Int
        when (cmd.char('t', 'd')) {
            'd' -> {
                bytes = data.bytes
                length = data.size
            }
            'f', 't' -> {
                bytes = readFile(String(data.bytes, 0, data.size, StandardCharsets.UTF_8), cmd, cmd.char('t', 'd') == 't')
                length = bytes.size
            }
            's' -> throw Failure("EBADF:Shared memory is not supported")
            else -> throw Failure("EINVAL:Unknown transmission medium")
        }

        val format = if (cmd.has('f')) cmd.int('f') else 32
        val width = cmd.int('s')
        val height = cmd.int('v')
        val bytesPerPixel = when (format) {
            24 -> 3
            32 -> 4
            100 -> 0
            else -> throw Failure("EINVAL:Unsupported format")
        }
        if (bytesPerPixel != 0 && (width <= 0 || height <= 0)) throw Failure("EINVAL:Missing image size")
        if (bytesPerPixel != 0 && width.toLong() * height > TerminalBitmap.MAX_BITMAP_PIXELS) {
            throw Failure("EFBIG:Image too large")
        }

        if (cmd.char('o', ' ') == 'z') {
            val expected = if (bytesPerPixel != 0) width * height * bytesPerPixel else MAX_PAYLOAD_BYTES
            bytes = inflate(bytes, length, expected)
            length = bytes.size
        }

        if (format == 100) {
            return imageDecoder.decode(bytes, length, TerminalBitmap.MAX_BITMAP_PIXELS)
                ?: throw Failure("EBADPNG:Failed to decode image")
        }
        val pixelCount = width * height
        if (length < pixelCount * bytesPerPixel) throw Failure("ENODATA:Insufficient image data")
        val pixels = IntArray(pixelCount)
        var p = 0
        for (i in 0 until pixelCount) {
            val r = bytes[p].toInt() and 0xff
            val g = bytes[p + 1].toInt() and 0xff
            val b = bytes[p + 2].toInt() and 0xff
            val a = if (bytesPerPixel == 4) bytes[p + 3].toInt() and 0xff else 0xff
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            p += bytesPerPixel
        }
        return TerminalImage(pixels, width, height)
    }

    private fun inflate(input: ByteArray, length: Int, limit: Int): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(input, 0, length)
            val out = ByteSink(limit)
            val buffer = ByteArray(64 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                for (i in 0 until n) out.add(buffer[i].toInt())
                if (out.overflow) throw Failure("EFBIG:Image data too large")
            }
            return out.bytes.copyOf(out.size)
        } catch (e: java.util.zip.DataFormatException) {
            throw Failure("EINVAL:Failed to decompress image data")
        } finally {
            inflater.end()
        }
    }

    /**
     * Read an image file named by the client. Every failure gives the same reply, so a client cannot learn anything
     * about files through it; the reason goes to the log only.
     */
    private fun readFile(path: String, cmd: Command, temporary: Boolean): ByteArray {
        val failure = Failure("EBADF:Failed to read image file")
        val canonical = try {
            val file = File(path)
            if (!file.isAbsolute) throw failure
            file.canonicalFile
        } catch (e: java.io.IOException) {
            host.log("Cannot resolve image file: ${e.message}")
            throw failure
        }
        try {
            val canonicalPath = canonical.path
            if (SENSITIVE_DIRS.any { canonicalPath == it || canonicalPath.startsWith("$it/") }) {
                host.log("Refusing image file in a sensitive directory")
                throw failure
            }
            if (!canonical.isFile) throw failure
            val offset = cmd.uint('O')
            val requested = cmd.uint('S')
            RandomAccessFile(canonical, "r").use { file ->
                val available = file.length() - offset
                val size = if (requested != 0L) requested else available
                if (offset < 0 || size <= 0 || size > available || size > MAX_PAYLOAD_BYTES) throw failure
                val bytes = ByteArray(size.toInt())
                file.seek(offset)
                file.readFully(bytes)
                return bytes
            }
        } catch (e: java.io.IOException) {
            host.log("Cannot read image file: ${e.message}")
            throw failure
        } finally {
            if (temporary && isDeletableTempFile(canonical.path)) canonical.delete()
        }
    }

    private fun place(cmd: Command, kittyImage: KittyImage) {
        val placementId = cmd.uint('p')
        val columns = maxOf(0, cmd.int('c'))
        val rows = maxOf(0, cmd.int('r'))
        if (cmd.int('U') == 1) {
            kittyImage.virtualPlacements[placementId] = intArrayOf(columns, rows)
            return
        }
        val image = kittyImage.image
        val srcX = cmd.int('x').coerceIn(0, image.width)
        val srcY = cmd.int('y').coerceIn(0, image.height)
        var srcWidth = cmd.int('w')
        var srcHeight = cmd.int('h')
        if (srcWidth <= 0 || srcX + srcWidth > image.width) srcWidth = image.width - srcX
        if (srcHeight <= 0 || srcY + srcHeight > image.height) srcHeight = image.height - srcY
        if (srcWidth <= 0 || srcHeight <= 0) throw Failure("EINVAL:Empty source rectangle")
        val cellWidth = host.cellWidthPixels
        val cellHeight = host.cellHeightPixels
        if (cellWidth <= 0 || cellHeight <= 0) throw Failure("EINVAL:Cell size unknown")

        val moveCursor = cmd.int('C') != 1
        val placed = host.screen.addKittyPlacement(
            kittyImage, placementId, host.cursorColumn, host.cursorRow, srcX, srcY, srcWidth, srcHeight,
            columns, rows, cellWidth, cellHeight, scroll = moveCursor,
            offsetX = cmd.int('X').coerceIn(0, cellWidth - 1), offsetY = cmd.int('Y').coerceIn(0, cellHeight - 1)
        ) ?: throw Failure("EINVAL:Cannot place image")
        if (moveCursor) host.moveCursorPastImage(placed[0], placed[1], placed[2])
    }

    private fun delete(cmd: Command) {
        pending = null
        val screen = host.screen
        val selector = cmd.char('d', 'a')
        val free = selector.isUpperCase()
        val placementId = cmd.uint('p')
        val x = cmd.int('x') - 1
        val y = cmd.int('y') - 1
        val touched = HashSet<Long>()

        fun deleteImagePlacements(image: KittyImage?) {
            if (image == null) return
            if (placementId != 0L) {
                screen.deleteKittyPlacements { it.kittyImageId == image.id && it.kittyPlacementId == placementId }
                image.virtualPlacements.remove(placementId)
            } else {
                screen.deleteKittyPlacements { it.kittyImageId == image.id }
                image.virtualPlacements.clear()
            }
            touched.add(image.id)
        }

        fun deleteOnScreen(cell: (Int, Int) -> Boolean) {
            val placements = screen.kittyPlacementsOnScreen(cell)
            touched.addAll(screen.deleteKittyPlacements { it in placements })
        }

        when (selector.lowercaseChar()) {
            'a' -> deleteOnScreen { _, _ -> true }
            'i' -> deleteImagePlacements(screen.getKittyImage(cmd.uint('i')))
            'n' -> deleteImagePlacements(screen.getKittyImageByNumber(cmd.uint('I')))
            'c' -> deleteOnScreen { column, row -> column == host.cursorColumn && row == host.cursorRow }
            'p' -> deleteOnScreen { column, row -> column == x && row == y }
            'q' -> if (cmd.int('z') == 0) deleteOnScreen { column, row -> column == x && row == y }
            'x' -> deleteOnScreen { column, _ -> column == x }
            'y' -> deleteOnScreen { _, row -> row == y }
            'z' -> if (cmd.int('z') == 0) deleteOnScreen { _, _ -> true }
            'r' -> {
                val from = cmd.uint('x')
                val to = cmd.uint('y')
                for (id in from..to) {
                    if (id - from > MAX_RANGE_SCAN) break
                    deleteImagePlacements(screen.getKittyImage(id))
                }
            }
            else -> {} // 'f': animation frames, none kept.
        }
        if (free) for (id in touched) screen.freeKittyImageIfUnused(id)
    }

    companion object {
        /** The most raw (base64-decoded, or file) bytes one image may bring. */
        const val MAX_PAYLOAD_BYTES = TerminalBitmap.MAX_BITMAP_BYTES

        private const val MAX_CONTROL_LENGTH = 1024

        /** `d=r` walks the id range one by one; a range wider than this is cut short. */
        private const val MAX_RANGE_SCAN = 65_536L

        private val SENSITIVE_DIRS = listOf("/proc", "/sys", "/dev")

        /** Decodes `f=100` data. Replaceable for tests, where the platform decoder is a stub. */
        @JvmStatic
        var imageDecoder: ImageDecoder = ImageDecoder { data, length, maxPixels -> decodeWithPlatform(data, length, maxPixels) }

        /** Termux's own `$PREFIX/tmp`, in the app's data directory. */
        private val TERMUX_TMP = Regex("^/data/(data|user/\\d+)/[^/]+/files/usr/tmp/")

        /**
         * Whether a `t=t` file may be deleted: its path must contain `tty-graphics-protocol` and lie in a known
         * temporary directory, as the protocol requires.
         */
        @JvmStatic
        fun isDeletableTempFile(canonicalPath: String): Boolean {
            if (!canonicalPath.contains("tty-graphics-protocol")) return false
            if (TERMUX_TMP.containsMatchIn(canonicalPath)) return true
            val dirs = listOfNotNull(System.getenv("TMPDIR"), System.getProperty("java.io.tmpdir"), "/tmp", "/dev/shm", "/data/local/tmp")
            return dirs.any { dir ->
                val canonicalDir = try {
                    File(dir).canonicalPath
                } catch (e: java.io.IOException) {
                    return@any false
                }
                canonicalPath.startsWith("$canonicalDir/")
            }
        }

        private fun decodeWithPlatform(data: ByteArray, length: Int, maxPixels: Int): TerminalImage? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, length, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            // Shrink very large images by powers of two rather than refusing them.
            var sample = 1
            while ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > maxPixels) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeByteArray(data, 0, length, options) ?: return null
            try {
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                return TerminalImage(pixels, bitmap.width, bitmap.height)
            } finally {
                bitmap.recycle()
            }
        }
    }
}
