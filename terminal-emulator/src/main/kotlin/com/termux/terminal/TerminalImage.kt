package com.termux.terminal

/**
 * The pixels of one image, shared by every [TerminalBitmap] that shows a part of it.
 *
 * The pixels are ARGB ints, [width] x [height], row by row. The view converts them once into a platform bitmap kept in
 * [renderCache] and then drops [pixels], so the memory is held only once.
 */
class TerminalImage(
    pixels: IntArray,
    @JvmField val width: Int,
    @JvmField val height: Int
) {
    /** The ARGB pixels, row by row; null once the view has converted them into [renderCache]. */
    @Volatile
    @JvmField
    var pixels: IntArray? = pixels

    /** The platform bitmap the view made from [pixels]; opaque to the emulator. */
    @Volatile
    @JvmField
    var renderCache: Any? = null

    /** The memory this image accounts for, in bytes, whichever form it is held in. */
    val byteCount: Long
        get() = width.toLong() * height * 4
}
