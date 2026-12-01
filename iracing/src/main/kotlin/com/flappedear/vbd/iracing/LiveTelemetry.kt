package com.flappedear.vbd.iracing

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * iRacing's live telemetry from its shared memory (FBBD-491), Windows only. [open] returns null while
 * the sim is not running. The memory holds [IrsdkHeader.numBuf] rotating buffers; [latest] copies the
 * newest one and checks it was not overwritten while copying, as the irsdk sample code does.
 */
class LiveTelemetry private constructor(
    private val mapping: Pointer,
    private val view: Pointer,
    private val event: Pointer?,
) : Closeable {
    private var memory: ByteBuffer = view.getByteBuffer(0, Irsdk.HeaderBytes.toLong()).order(ByteOrder.LITTLE_ENDIAN)
    private var sessionInfoUpdate = -1
    private var cachedVariables: Variables? = null

    /** The header as it is now. */
    fun header(): IrsdkHeader {
        val h = IrsdkHeader.read(memory)
        if (h.extent() > memory.capacity()) memory = view.getByteBuffer(0, h.extent()).order(ByteOrder.LITTLE_ENDIAN)
        return h
    }

    /**
     * The header, or null while iRacing has the memory open but has not filled it in yet (FBBD-495):
     * the sim starts with a buffer count of 0 until a session is loaded.
     */
    fun headerOrNull(): IrsdkHeader? = if (memory.getInt(NumBufOffset) == 0) null else header()

    /** The variables, read again only when the session changes. */
    fun variables(header: IrsdkHeader = header()): Variables {
        val cached = cachedVariables
        if (cached != null && header.sessionInfoUpdate == sessionInfoUpdate) return cached
        return Variables.read(memory, header).also { cachedVariables = it }
    }

    /** The session info YAML, and its update count. */
    fun sessionInfo(header: IrsdkHeader = header()): Pair<Int, String> {
        val raw = ByteArray(header.sessionInfoLen)
        memory.duplicate().position(header.sessionInfoOffset).get(raw)
        sessionInfoUpdate = header.sessionInfoUpdate
        return header.sessionInfoUpdate to Irsdk.decodeSessionInfo(raw)
    }

    /** Waits up to [timeoutMillis] for the next tick; false on timeout. */
    fun waitForData(timeoutMillis: Int): Boolean =
        event == null || Kernel.lib.WaitForSingleObject(event, timeoutMillis) == WaitObject0

    /** A copy of the newest row and its tick, or null while the sim is not connected or kept writing it. */
    fun latest(): Pair<Int, Row>? {
        val h = headerOrNull() ?: return null
        if (!h.connected) return null
        repeat(CopyAttempts) {
            val buf = h.latest
            val index = h.varBufs.indexOf(buf)
            val copy = ByteArray(h.bufLen)
            memory.duplicate().position(buf.bufOffset).get(copy)
            val tickAfter = memory.getInt(Irsdk.VarBufOffset + index * Irsdk.VarBufBytes)
            if (tickAfter == buf.tickCount) return buf.tickCount to Row.of(ByteBuffer.wrap(copy), 0)
        }
        return null
    }

    override fun close() {
        Kernel.lib.UnmapViewOfFile(view)
        Kernel.lib.CloseHandle(mapping)
        event?.let { Kernel.lib.CloseHandle(it) }
    }

    @Suppress("FunctionName") // Win32 names.
    private interface Kernel32 : Library {
        fun OpenFileMappingW(access: Int, inherit: Boolean, name: WString): Pointer?
        fun MapViewOfFile(mapping: Pointer, access: Int, offsetHigh: Int, offsetLow: Int, bytes: Long): Pointer?
        fun UnmapViewOfFile(view: Pointer): Boolean
        fun OpenEventW(access: Int, inherit: Boolean, name: WString): Pointer?
        fun WaitForSingleObject(handle: Pointer, millis: Int): Int
        fun CloseHandle(handle: Pointer): Boolean
    }

    private object Kernel {
        val lib: Kernel32 by lazy { Native.load("kernel32", Kernel32::class.java) }
    }

    companion object {
        private const val FileMapRead = 0x0004
        private const val Synchronize = 0x00100000
        private const val WaitObject0 = 0
        private const val CopyAttempts = 3
        /** Where the header keeps its buffer count. */
        private const val NumBufOffset = 32

        val supported: Boolean get() = System.getProperty("os.name").orEmpty().startsWith("Windows")

        /** The sim's shared memory, or null when it is not running (or not on Windows). */
        fun open(): LiveTelemetry? {
            if (!supported) return null
            val k = Kernel.lib
            val mapping = k.OpenFileMappingW(FileMapRead, false, WString(Irsdk.MemMapName)) ?: return null
            // Size 0 maps the whole section.
            val view = k.MapViewOfFile(mapping, FileMapRead, 0, 0, 0L)
            if (view == null) {
                k.CloseHandle(mapping)
                return null
            }
            val event = k.OpenEventW(Synchronize, false, WString(Irsdk.DataValidEventName))
            return LiveTelemetry(mapping, view, event)
        }
    }
}
