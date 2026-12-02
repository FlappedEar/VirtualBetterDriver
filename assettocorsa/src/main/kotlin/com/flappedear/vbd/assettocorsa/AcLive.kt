package com.flappedear.vbd.assettocorsa

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One read of the three pages. */
data class AcFrame(val physics: AcPhysics, val graphics: AcGraphics, val static: AcStatic)

/**
 * Assetto Corsa's live shared memory (FBBD-535), Windows only. [open] returns null while the game is not
 * running. The game has no data-ready event, as iRacing has; the pages are read when asked, and a
 * physics page whose packet id changed while it was copied is copied again.
 */
class AcLive private constructor(
    val layout: AcLayout,
    private val maps: List<Pair<Pointer, Pointer>>,
) : Closeable {
    private val physics: ByteBuffer = maps[0].second.getByteBuffer(0, layout.physicsBytes.toLong())
    private val graphics: ByteBuffer = maps[1].second.getByteBuffer(0, layout.graphicsBytes.toLong())
    private val static: ByteBuffer = maps[2].second.getByteBuffer(0, layout.staticBytes.toLong())

    /** The pages as they are now, or null when the physics kept changing under the copy. */
    fun read(): AcFrame? {
        repeat(CopyAttempts) {
            val p = copy(physics)
            val g = copy(graphics)
            if (physics.le().getInt(0) == p.getInt(0)) {
                return AcFrame(AcPhysics.read(p), AcGraphics.read(g, layout), AcStatic.read(copy(static)))
            }
        }
        return null
    }

    private fun copy(b: ByteBuffer): ByteBuffer {
        val bytes = ByteArray(b.capacity())
        b.duplicate().position(0).get(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    override fun close() {
        for ((mapping, view) in maps) {
            Kernel.lib.UnmapViewOfFile(view)
            Kernel.lib.CloseHandle(mapping)
        }
    }

    @Suppress("FunctionName") // Win32 names.
    private interface Kernel32 : Library {
        fun OpenFileMappingW(access: Int, inherit: Boolean, name: WString): Pointer?
        fun MapViewOfFile(mapping: Pointer, access: Int, offsetHigh: Int, offsetLow: Int, bytes: Long): Pointer?
        fun UnmapViewOfFile(view: Pointer): Boolean
        fun CloseHandle(handle: Pointer): Boolean
    }

    private object Kernel {
        val lib: Kernel32 by lazy { Native.load("kernel32", Kernel32::class.java) }
    }

    companion object {
        private const val FileMapRead = 0x0004
        private const val CopyAttempts = 3

        /** The game's executables: acs.exe, and acs_x86.exe for the 32-bit build. */
        private val GameExecutables = setOf("acs.exe", "acs_x86.exe")

        /**
         * Whether the game's process runs (FBBD-537): paused or in a replay its pages stand still as they do
         * after it closed, and the memory stays while this app has it open.
         */
        fun gameRunning(): Boolean = ProcessHandle.allProcesses().anyMatch { p ->
            p.info().command().map { java.io.File(it).name.lowercase() in GameExecutables }.orElse(false)
        }

        val supported: Boolean get() = System.getProperty("os.name").orEmpty().startsWith("Windows")

        /** The game's shared memory in [layout], or null when it is not running (or not on Windows). */
        fun open(layout: AcLayout = AcLayout.AssettoCorsa): AcLive? {
            if (!supported) return null
            val k = Kernel.lib
            val opened = ArrayList<Pair<Pointer, Pointer>>()
            for ((name, bytes) in listOf(
                layout.physicsMap to layout.physicsBytes,
                layout.graphicsMap to layout.graphicsBytes,
                layout.staticMap to layout.staticBytes,
            )) {
                val mapping = k.OpenFileMappingW(FileMapRead, false, WString(name))
                val view = mapping?.let { k.MapViewOfFile(it, FileMapRead, 0, 0, bytes.toLong()) }
                if (mapping == null || view == null) {
                    mapping?.let { k.CloseHandle(it) }
                    for ((m, v) in opened) {
                        k.UnmapViewOfFile(v)
                        k.CloseHandle(m)
                    }
                    return null
                }
                opened += mapping to view
            }
            return AcLive(layout, opened)
        }
    }
}
