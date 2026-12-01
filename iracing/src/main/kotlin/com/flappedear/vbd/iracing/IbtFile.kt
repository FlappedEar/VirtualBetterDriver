package com.flappedear.vbd.iracing

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * An iRacing .ibt telemetry file (FBBD-490): written by the sim while it records (Alt+L, or always
 * with disk logging on), one row per tick at [IrsdkHeader.tickRate] Hz.
 */
class IbtFile private constructor(private val data: ByteBuffer, private val closer: Closeable?) : Closeable {
    val header: IrsdkHeader = IrsdkHeader.read(data)
    val disk: DiskSubHeader = DiskSubHeader.read(data)
    val variables: Variables = Variables.read(data, header)

    /** The session info YAML. */
    val sessionInfo: String by lazy {
        val raw = ByteArray(header.sessionInfoLen)
        data.duplicate().position(header.sessionInfoOffset).get(raw)
        Irsdk.decodeSessionInfo(raw)
    }

    private val firstRow = header.varBufs[0].bufOffset

    /**
     * Rows in the file: the disk sub-header's count, or fewer when the file was cut short (the sim
     * still writing it, or a crash).
     */
    val rowCount: Int = run {
        if (header.bufLen == 0) return@run 0
        val fit = ((data.limit().toLong() - firstRow) / header.bufLen).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        minOf(disk.sessionRecordCount.coerceAtLeast(0), fit)
    }

    init {
        if (header.sessionInfoOffset.toLong() + header.sessionInfoLen > data.limit()) {
            throw IrsdkFormatException("session info runs past the end")
        }
    }

    fun row(i: Int): Row {
        require(i in 0 until rowCount) { "row $i of $rowCount" }
        return Row.of(data, firstRow + i * header.bufLen)
    }

    fun rows(): Sequence<Row> = (0 until rowCount).asSequence().map(::row)

    override fun close() {
        closer?.close()
    }

    companion object {
        fun open(path: Path): IbtFile {
            val channel = FileChannel.open(path, StandardOpenOption.READ)
            try {
                return IbtFile(channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size()), channel)
            } catch (e: Exception) {
                channel.close()
                throw e
            }
        }

        fun of(bytes: ByteArray): IbtFile = IbtFile(ByteBuffer.wrap(bytes), null)
    }
}
