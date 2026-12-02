package com.flappedear.vbd.app

import com.flappedear.betterdriver.analysis.compare.ChartPoint
import com.flappedear.betterdriver.analysis.map.MapPoint
import com.flappedear.betterdriver.analysis.review.ReviewLap
import com.flappedear.betterdriver.feature.analysis.MapFrame
import com.flappedear.betterdriver.feature.analysis.gainLossColor
import com.flappedear.betterdriver.feature.analysis.gainLossLimit
import com.flappedear.vbd.coach.LapStudy
import com.flappedear.vbd.coach.ReviewedReport
import com.flappedear.vbd.coach.SessionReports
import com.flappedear.vbd.coach.StudySector
import com.flappedear.vbd.coach.Trace
import com.flappedear.vbd.coach.valueAt
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Path2D
import java.util.Locale
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** "Z3" for "Corner 3", "Z2–3" for "Corners 2–3": a corner's short name on the map and the charts. */
internal fun shortName(name: String) =
    SessionReports.polishName(name).replace("Zakręty ", "Z").replace("Zakręt ", "Z").replace("Prosta ", "P")

/** Signed seconds, "+0.119", with a real minus sign. */
private fun signed(seconds: Double, decimals: Int = 3) =
    String.format(Locale.ROOT, "%+.${decimals}f", seconds).replace('-', '−')

private fun plain(seconds: Double?) = seconds?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "–"

/**
 * What the lap views show together: the study, the stretch of the lap in view (the whole lap, or a
 * corner's close-up) and the point the mouse is on, in metres along the session's axis.
 */
private class StudyState {
    var study: LapStudy? = null
    var focus: StudySector? = null
    var cursor: Double? = null
    private val listeners = mutableListOf<() -> Unit>()

    fun listen(l: () -> Unit) {
        listeners += l
    }

    fun changed() = listeners.forEach { it() }

    val length: Double get() = study?.lengthMeters ?: 0.0

    /** The metres in view: the lap, or the corner's window (which may run past the start/finish line). */
    val window: ClosedFloatingPointRange<Double>
        get() = focus?.window(length) ?: 0.0..length

    /** [meters] on the window's scale (a point past the line moved by a lap's length); null outside it. */
    fun inWindow(meters: Double): Double? {
        val w = window
        val l = length
        return listOf(meters, meters + l, meters - l).firstOrNull { it in w }
    }

    /** A window distance back on the lap. */
    fun onLap(meters: Double): Double = if (length > 0) ((meters % length) + length) % length else meters
}

/** Runs of a trace cut to the window, a run broken wherever it leaves the window or wraps the line. */
private fun windowRuns(state: StudyState, trace: Trace): List<List<ChartPoint>> {
    val out = mutableListOf<List<ChartPoint>>()
    for (run in trace) {
        var piece = mutableListOf<ChartPoint>()
        for (p in run) {
            val d = state.inWindow(p.distanceMeters)
            if (d == null || (piece.isNotEmpty() && d < piece.last().distanceMeters)) {
                if (piece.size > 1) out += piece
                piece = mutableListOf()
            }
            if (d != null) piece += ChartPoint(d, p.value)
        }
        if (piece.size > 1) out += piece
    }
    return out
}

private val mineColor = ink
private val referenceColor = amber
private val dashed = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(6f, 5f), 0f)
private fun solid(w: Float) = BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)

/**
 * The two laps on the track (FBBD-527): the track as a dark band, the reference lap dashed in amber and
 * the studied lap coloured by where it gains (mint) or loses (coral) time, as the phone's Map tab colours
 * it. A corner's close-up zooms to its window. The mouse moves the shared point; a click on a corner's
 * label opens its close-up.
 */
private class TrackView(private val state: StudyState, private val onCorner: (StudySector?) -> Unit) : JComponent() {
    private var frame: MapFrame? = null
    private var labels: List<Pair<StudySector, java.awt.geom.Point2D.Float>> = emptyList()

    init {
        preferredSize = Dimension(10, 440)
        state.listen { repaint() }
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val f = frame ?: return
                val s = state.study ?: return
                labels.firstOrNull { (_, p) -> p.distance(e.x.toDouble(), e.y.toDouble()) < 16 }?.let {
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                } ?: run { cursor = Cursor.getDefaultCursor() }
                val near = s.mine.line.flatten()
                    .filter { state.inWindow(it.distanceMeters) != null }
                    .minByOrNull { hypot(f.x(it.eastMeters) - e.x.toDouble(), f.y(it.northMeters) - e.y.toDouble()) }
                if (near != null && hypot(f.x(near.eastMeters) - e.x.toDouble(), f.y(near.northMeters) - e.y.toDouble()) < 40) {
                    state.cursor = near.distanceMeters
                    state.changed()
                }
            }

            override fun mouseClicked(e: MouseEvent) {
                labels.firstOrNull { (_, p) -> p.distance(e.x.toDouble(), e.y.toDouble()) < 16 }?.let { onCorner(it.first) }
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        val s = state.study
        val mine = s?.mine?.line.orEmpty()
        if (s == null || mine.flatten().isEmpty()) {
            g.color = muted
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 12)
            g.drawString(if (s == null) "Liczę okrążenia…" else "Brak mapy: to okrążenie nie ma pozycji", 12, height / 2)
            g.dispose()
            return
        }
        val inView = (mine.flatten() + s.reference.line.flatten()).filter { state.inWindow(it.distanceMeters) != null }
        val east = (if (state.focus == null) s.outline.map { it.eastMeters } else emptyList()) + inView.map { it.eastMeters }
        val north = (if (state.focus == null) s.outline.map { it.northMeters } else emptyList()) + inView.map { it.northMeters }
        if (east.isEmpty()) {
            g.dispose()
            return
        }
        val margin = if (state.focus == null) 0.0 else 15.0
        val f = MapFrame(
            (east.min() - margin)..(east.max() + margin), (north.min() - margin)..(north.max() + margin),
            width.toFloat(), height.toFloat(), 26f,
        )
        frame = f
        // The track: the session's axis as a band about 12 m wide, as the line sits on the road.
        if (s.outline.size > 1) {
            val p = Path2D.Float()
            p.moveTo(f.x(s.outline[0].eastMeters), f.y(s.outline[0].northMeters))
            s.outline.drop(1).forEach { p.lineTo(f.x(it.eastMeters), f.y(it.northMeters)) }
            if (s.closed) p.closePath()
            g.color = Color(0x0D1013)
            g.stroke = solid((12 * f.scale).toFloat().coerceIn(7f, 60f))
            g.draw(p)
        }
        // The reference lap, dashed.
        g.color = referenceColor
        g.stroke = dashed
        for (run in s.reference.line) g.draw(path(f, run))
        // The studied lap, by time gained or lost per 100 m.
        val rates = mine.flatten().mapNotNull { it.deltaRate }
        val limit = gainLossLimit(rates)
        g.stroke = solid(3f)
        for (run in mine) {
            for (i in 1 until run.size) {
                val a = run[i - 1]
                val b = run[i]
                g.color = Color(gainLossColor(b.deltaRate ?: Double.NaN, limit, mint.rgb, mineColor.rgb, coral.rgb), true)
                g.drawLine(f.x(a.eastMeters).toInt(), f.y(a.northMeters).toInt(), f.x(b.eastMeters).toInt(), f.y(b.northMeters).toInt())
            }
        }
        corners(g, f, s)
        cursorDot(g, f, s)
        // The key.
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 11)
        var x = 12
        val y = height - 12
        for ((text, color) in listOf("okr. ${s.mine.number}" to mineColor, "wzorzec: okr. ${s.reference.number}" to referenceColor,
            "zysk" to mint, "strata" to coral)) {
            g.color = color
            g.fillRoundRect(x, y - 8, 10, 10, 3, 3)
            g.color = muted
            g.drawString(text, x + 14, y + 1)
            x += 26 + g.fontMetrics.stringWidth(text)
        }
        g.dispose()
    }

    private fun path(f: MapFrame, run: List<MapPoint>): Path2D.Float {
        val p = Path2D.Float()
        run.firstOrNull()?.let { p.moveTo(f.x(it.eastMeters), f.y(it.northMeters)) }
        run.drop(1).forEach { p.lineTo(f.x(it.eastMeters), f.y(it.northMeters)) }
        return p
    }

    /** The corners' labels, on the outside of each turn; the one in close-up is not labelled again. */
    private fun corners(g: Graphics2D, f: MapFrame, s: LapStudy) {
        val placed = mutableListOf<Pair<StudySector, java.awt.geom.Point2D.Float>>()
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 11)
        for (c in s.mapCorners) {
            val sector = s.corners.firstOrNull { it.name == c.name } ?: continue
            if (state.focus != null && state.inWindow(c.distanceMeters) == null) continue
            val x = f.x(c.anchor.eastMeters) + (c.outward.eastMeters * 22).toFloat()
            val y = f.y(c.anchor.northMeters) - (c.outward.northMeters * 22).toFloat()
            val text = shortName(c.name)
            val w = g.fontMetrics.stringWidth(text) + 10
            val focused = state.focus?.id == sector.id
            g.color = if (focused) amber else surface
            g.fillRoundRect((x - w / 2).toInt(), (y - 9).toInt(), w, 18, 9, 9)
            g.color = if (focused) ground else ink
            g.drawString(text, x - w / 2 + 5, y + 4)
            placed += sector to java.awt.geom.Point2D.Float(x, y)
        }
        labels = placed
    }

    /** Where the mouse is on both laps, and the time between them there. */
    private fun cursorDot(g: Graphics2D, f: MapFrame, s: LapStudy) {
        val at = state.cursor ?: return
        fun nearest(line: List<List<MapPoint>>) = line.flatten().minByOrNull { abs(it.distanceMeters - at) }
            ?.takeIf { abs(it.distanceMeters - at) < 25 }
        nearest(s.reference.line)?.let {
            g.color = referenceColor
            g.fillOval(f.x(it.eastMeters).toInt() - 4, f.y(it.northMeters).toInt() - 4, 8, 8)
        }
        val p = nearest(s.mine.line) ?: return
        val x = f.x(p.eastMeters).toInt()
        val y = f.y(p.northMeters).toInt()
        g.color = ink
        g.fillOval(x - 6, y - 6, 12, 12)
        g.color = ground
        g.stroke = solid(2f)
        g.drawOval(x - 6, y - 6, 12, 12)
        val delta = valueAt(s.delta, at) ?: return
        val text = "${signed(delta)} s"
        g.font = Font(Font.MONOSPACED, Font.BOLD, 15)
        val w = g.fontMetrics.stringWidth(text) + 16
        val bx = (x - w / 2).coerceIn(4, width - w - 4)
        val by = (y - 44).coerceAtLeast(4)
        val color = if (delta > 0) coral else mint
        g.color = Color(color.red, color.green, color.blue, 50)
        g.fillRoundRect(bx, by, w, 26, 10, 10)
        g.color = color
        g.drawString(text, bx + 8, by + 18)
    }
}

/** One chart of the stack: a name, how its values are read and both laps' traces. */
private class ChartRow(
    val name: String,
    val unit: String,
    val mine: Trace,
    val reference: Trace?,
    val range: (List<Double>) -> ClosedFloatingPointRange<Double>,
    val format: (Double) -> String,
    val delta: Boolean = false,
)

/**
 * The laps by distance, one chart under another on one scale (FBBD-527): time delta, speed, throttle,
 * brake and the steering wheel, the studied lap solid and the reference dashed in amber, the corners
 * shaded. The mouse moves the shared point; the values there are written in each chart.
 */
private class TraceCharts(private val state: StudyState, private val onCorner: (StudySector?) -> Unit) : JComponent() {
    private val left = 104
    private val right = 14
    private val top = 22
    private val gap = 10
    private val heights = listOf(90, 110, 80, 80, 90)

    init {
        preferredSize = Dimension(10, top + heights.sum() + gap * heights.size + 18)
        state.listen { repaint() }
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val w = state.window
                val span = width - left - right
                if (span <= 0 || state.study == null) return
                val m = w.start + (e.x - left).toDouble() / span * (w.endInclusive - w.start)
                state.cursor = if (e.x < left) null else state.onLap(m.coerceIn(w.start, w.endInclusive))
                state.changed()
            }

            override fun mouseExited(e: MouseEvent) {
                state.cursor = null
                state.changed()
            }

            override fun mouseClicked(e: MouseEvent) {
                if (e.y > top || state.focus != null) return
                val s = state.study ?: return
                val span = width - left - right
                val m = (e.x - left).toDouble() / span * s.lengthMeters
                s.corners.firstOrNull { c -> state.inWindow(m)?.let { inBand(c, it, s.lengthMeters) } == true }?.let(onCorner)
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    private fun inBand(c: StudySector, m: Double, length: Double) =
        if (c.endMeters >= c.startMeters) m in c.startMeters..c.endMeters else m >= c.startMeters || m <= c.endMeters

    private fun rows(s: LapStudy): List<ChartRow> {
        fun symmetric(v: List<Double>): ClosedFloatingPointRange<Double> {
            val top = max(v.maxOfOrNull { abs(it) } ?: 0.0, 0.05) * 1.1
            return -top..top
        }
        return listOf(
            ChartRow("Strata", "s", s.delta, null, ::symmetric, { "${signed(it)} s" }, delta = true),
            ChartRow("Prędkość", "km/h", s.mine.speed, s.reference.speed, { v ->
                val lo = v.minOrNull() ?: 0.0
                val hi = v.maxOrNull() ?: 1.0
                (lo - 5).coerceAtLeast(0.0)..(hi + 5)
            }, { String.format(Locale.ROOT, "%.0f", it) }),
            ChartRow("Gaz", "%", s.mine.throttle, s.reference.throttle, { 0.0..100.0 }, { String.format(Locale.ROOT, "%.0f", it) }),
            ChartRow("Hamulec", "%", s.mine.brake, s.reference.brake, { 0.0..100.0 }, { String.format(Locale.ROOT, "%.0f", it) }),
            ChartRow("Skręt", "°", s.mine.steering, s.reference.steering, ::symmetric, { String.format(Locale.ROOT, "%.0f", it) }),
        )
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val s = state.study
        val w = state.window
        val span = width - left - right
        if (s == null || span <= 0 || w.endInclusive <= w.start) {
            g.dispose()
            return
        }
        fun x(m: Double) = left + ((m - w.start) / (w.endInclusive - w.start) * span).toFloat()
        val cursorX = state.cursor?.let(state::inWindow)?.let(::x)
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 10)
        // Corners: shaded through every chart, named over the first.
        val chartsBottom = top + heights.sum() + gap * (heights.size - 1)
        for (c in s.corners) {
            val end = if (c.endMeters >= c.startMeters) c.endMeters else c.endMeters + s.lengthMeters
            for (shift in listOf(-s.lengthMeters, 0.0, s.lengthMeters)) {
                val a = max(c.startMeters + shift, w.start)
                val b = min(end + shift, w.endInclusive)
                if (b <= a) continue
                g.color = Color(rule.red, rule.green, rule.blue, if (state.focus?.id == c.id) 150 else 90)
                g.fillRect(x(a).toInt(), top, (x(b) - x(a)).toInt().coerceAtLeast(1), chartsBottom - top)
                g.color = if (state.focus?.id == c.id) amber else muted
                g.drawString(shortName(c.name), x(a) + 2f, (top - 6).toFloat())
            }
        }
        var y = top
        for ((i, row) in rows(s).withIndex()) {
            val h = heights[i]
            chart(g, row, y, h, ::x, cursorX)
            y += h + gap
        }
        // The distance scale.
        g.color = muted
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 10)
        g.drawString("${state.onLap(w.start).toInt()} m", left.toFloat(), (chartsBottom + 14).toFloat())
        val endText = "${state.onLap(w.endInclusive).toInt().let { if (state.focus == null) s.lengthMeters.toInt() else it }} m"
        g.drawString(endText, (left + span - g.fontMetrics.stringWidth(endText)).toFloat(), (chartsBottom + 14).toFloat())
        cursorX?.let {
            g.color = Color(ink.red, ink.green, ink.blue, 150)
            g.stroke = solid(1f)
            g.drawLine(it.toInt(), top, it.toInt(), chartsBottom)
            g.drawString("${state.cursor!!.toInt()} m", it + 4f, (chartsBottom + 14).toFloat())
        }
        g.dispose()
    }

    private fun chart(g: Graphics2D, row: ChartRow, top: Int, h: Int, x: (Double) -> Float, cursorX: Float?) {
        val mine = windowRuns(state, row.mine)
        val reference = row.reference?.let { windowRuns(state, it) }.orEmpty()
        val values = (mine + reference).flatten().map { it.value }
        val r = row.range(values)
        fun y(v: Double) = top + h - ((v - r.start) / (r.endInclusive - r.start) * h).toFloat()
        val chartRight = width - right
        g.color = Color(ground.red, ground.green, ground.blue, 140)
        g.fillRect(left, top, chartRight - left, h)
        g.color = rule
        g.stroke = solid(1f)
        if (0.0 in r && r.start < 0) g.drawLine(left, y(0.0).toInt(), chartRight, y(0.0).toInt())
        g.color = muted
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 11)
        g.drawString(row.name, 6, top + 13)
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 10)
        g.drawString(row.unit, 6, top + 27)
        g.drawString(row.format(r.endInclusive), left - 6 - g.fontMetrics.stringWidth(row.format(r.endInclusive)), top + 10)
        g.drawString(row.format(r.start), left - 6 - g.fontMetrics.stringWidth(row.format(r.start)), top + h)
        if (values.isEmpty()) {
            g.drawString("brak danych", left + 8, top + h / 2 + 4)
            return
        }
        val clip = g.clip
        g.clipRect(left, top - 1, chartRight - left, h + 2)
        fun path(run: List<ChartPoint>) = Path2D.Float().apply {
            moveTo(x(run[0].distanceMeters), y(run[0].value))
            run.drop(1).forEach { lineTo(x(it.distanceMeters), y(it.value)) }
        }
        g.color = referenceColor
        g.stroke = dashed
        reference.forEach { g.draw(path(it)) }
        g.stroke = solid(if (row.delta) 2f else 1.6f)
        for (run in mine) {
            val p = path(run)
            if (row.delta) {
                // Above zero the lap is behind the reference (coral), below it ahead (mint).
                val zero = y(0.0).toInt()
                g.clipRect(left, top - 1, chartRight - left, zero - top + 1)
                g.color = coral
                g.draw(p)
                g.clip = clip
                g.clipRect(left, zero, chartRight - left, top + h - zero + 1)
                g.color = mint
                g.draw(p)
                g.clip = clip
                g.clipRect(left, top - 1, chartRight - left, h + 2)
            } else {
                g.color = mineColor
                g.draw(p)
            }
        }
        g.clip = clip
        // The values at the mouse, top right of the chart.
        val at = state.cursor ?: return
        if (cursorX == null) return
        val a = valueAt(row.mine, at)
        val b = row.reference?.let { valueAt(it, at) }
        g.font = Font(Font.MONOSPACED, Font.BOLD, 12)
        val parts = listOfNotNull(
            a?.let { (if (row.delta) row.format(it) else "Ty ${row.format(it)}") to if (row.delta) (if (it > 0) coral else mint) else mineColor },
            b?.let { "Wz ${row.format(it)}" to referenceColor },
        )
        var tx = chartRight - 8 - parts.sumOf { g.fontMetrics.stringWidth(it.first) + 12 }
        for ((text, color) in parts) {
            g.color = Color(surface.red, surface.green, surface.blue, 220)
            g.fillRoundRect(tx - 4, top + 3, g.fontMetrics.stringWidth(text) + 8, 17, 6, 6)
            g.color = color
            g.drawString(text, tx, top + 16)
            tx += g.fontMetrics.stringWidth(text) + 12
        }
    }
}

/**
 * The corners and straights of both laps (FBBD-527): your time, the reference's and the difference, the
 * lap's total under them. A corner's row opens its close-up.
 */
private class SectorTable(private val state: StudyState, private val onCorner: (StudySector?) -> Unit) : JPanel() {
    init {
        isOpaque = false
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        state.listen { if (built !== state.study || shownFocus != state.focus) rebuild() }
    }

    private var built: LapStudy? = null
    private var shownFocus: StudySector? = null

    private fun cell(text: String, color: Color = ink, bold: Boolean = false, align: Int = SwingConstants.RIGHT) =
        (if (bold) label(text, 12, color, true) else digits(text, 13, color)).apply { horizontalAlignment = align }

    private fun row(vararg cells: JComponent) = panel(GridLayout(1, 4, 8, 0)).apply {
        alignmentX = Component.LEFT_ALIGNMENT
        border = pad(4, 6)
        cells.forEach { add(it) }
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    private fun rebuild() {
        built = state.study
        shownFocus = state.focus
        removeAll()
        val s = state.study
        if (s == null) {
            revalidate()
            repaint()
            return
        }
        add(row(cell("", align = SwingConstants.LEFT), cell("Ty", muted, true), cell("Wzorzec", amber, true), cell("Różnica", muted, true)))
        if (s.sectors.isEmpty()) add(text("Brak zakrętów: tego okrążenia nie udało się podzielić na zakręty i proste.", 12, muted))
        for (sec in s.sectors) {
            val diff = sec.diff
            val r = row(
                cell(shortName(sec.name), if (sec.corner) ink else muted, sec.corner, SwingConstants.LEFT),
                cell(plain(sec.mine)),
                cell(plain(sec.reference), muted),
                cell(diff?.let(::signed) ?: "–", when {
                    diff == null -> muted
                    diff > 0.0005 -> coral
                    diff < -0.0005 -> mint
                    else -> ink
                }),
            )
            if (sec.corner) {
                r.toolTipText = "Pokaż ${SessionReports.polishName(sec.name)} w zbliżeniu"
                r.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                r.addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) = onCorner(sec)
                })
            }
            if (state.focus?.id == sec.id) {
                r.isOpaque = true
                r.background = rule
            }
            add(r)
        }
        add(Box.createVerticalStrut(4))
        add(JPanel().apply {
            background = rule
            maximumSize = Dimension(Int.MAX_VALUE, 1)
            alignmentX = Component.LEFT_ALIGNMENT
        })
        val total = s.mine.seconds - s.reference.seconds
        add(row(
            cell("Okrążenie", ink, true, SwingConstants.LEFT),
            cell(SessionReports.lapTime(s.mine.seconds)),
            cell(SessionReports.lapTime(s.reference.seconds), muted),
            cell(signed(total), if (total > 0) coral else mint),
        ))
        revalidate()
        repaint()
    }
}

/**
 * Two laps side by side (FBBD-527), as Arek's example and the phone's Compare and Map tabs: pick a lap and
 * the lap it is held against (the best one at first); the map, the corner times and the charts of speed,
 * throttle, brake and steering wheel follow one point under the mouse. A corner, picked on the map, in the
 * table, over the charts or by its button, is shown in close-up: the braking before it to the drive out.
 */
internal class LapStudyPanel(private val reviewed: ReviewedReport) : JPanel(BorderLayout()) {
    private val state = StudyState()
    private val laps: List<ReviewLap> = reviewed.report.laps
    private val cache = HashMap<Pair<Int, Int>, LapStudy?>()
    private val mineBox = lapBox()
    private val referenceBox = lapBox()
    private val whole = JButton("Całe okrążenie").apply {
        isEnabled = false
        addActionListener { focus(null) }
    }
    private val chips = panel(FlowLayout(FlowLayout.LEFT, 4, 0))
    private val status = label("", 12, muted)
    private var asked: Pair<Int, Int>? = null

    init {
        background = ground
        val page = Page()
        page.add(controls())
        page.add(Box.createVerticalStrut(12))
        val track = TrackView(state, ::focus)
        page.add(panel(BorderLayout(10, 0)).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            add(Card("MAPA", rule, panel(BorderLayout(0, 6)).apply {
                add(chips, BorderLayout.NORTH)
                add(track)
            }))
            add(Card("ZAKRĘTY I PROSTE", rule, JScrollPane(SectorTable(state, ::focus)).apply {
                border = null
                isOpaque = false
                viewport.isOpaque = false
                preferredSize = Dimension(340, 460)
            }), BorderLayout.EAST)
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        })
        page.add(Box.createVerticalStrut(10))
        page.add(Card("PRZEBIEG OKRĄŻENIA", rule, TraceCharts(state, ::focus)).apply { alignmentX = Component.LEFT_ALIGNMENT })
        add(JScrollPane(page).apply {
            border = null
            viewport.background = ground
            verticalScrollBar.unitIncrement = 24
        })
        state.listen(::syncChips)
        val best = laps.indexOfFirst { it.fastest }.takeIf { it >= 0 } ?: 0
        referenceBox.selectedIndex = best
        mineBox.selectedIndex = defaultLap(best)
        mineBox.addActionListener { load() }
        referenceBox.addActionListener { load() }
        load()
    }

    /** As the phone opens Compare: the second fastest counted lap, else the first other lap. */
    private fun defaultLap(best: Int) = laps.withIndex().filter { it.value.counts && it.index != best }
        .minByOrNull { it.value.seconds }?.index ?: laps.indices.firstOrNull { it != best } ?: best

    private var pendingCorner: String? = null

    /**
     * Shows corner [polishName] ("Zakręt 3", as the summary names it) in close-up, once the laps are worked
     * out if they are not yet.
     */
    fun showCorner(polishName: String) {
        pendingCorner = polishName
        applyPending()
    }

    private fun applyPending() {
        val name = pendingCorner ?: return
        val corner = state.study?.corners?.firstOrNull { SessionReports.polishName(it.name) == name } ?: return
        pendingCorner = null
        focus(corner)
    }

    /** Shows timed lap [index] against the reference picked. */
    fun select(index: Int) {
        if (index in laps.indices) mineBox.selectedIndex = index
    }

    private fun lapBox() = JComboBox(laps.toTypedArray()).apply {
        renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?, value: Any?, index: Int, selected: Boolean, focus: Boolean,
            ): Component = super.getListCellRendererComponent(list, value, index, selected, focus).also {
                val lap = value as? ReviewLap ?: return@also
                text = "Okr. ${lap.number}  (${SessionReports.lapTime(lap.seconds)})" +
                    if (lap.fastest) "  najlepsze" else if (!lap.counts) "  nie liczy się" else ""
            }
        }
        maximumSize = Dimension(240, preferredSize.height)
    }

    private fun controls() = panel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
        alignmentX = Component.LEFT_ALIGNMENT
        add(label("Okrążenie", 12, muted, true))
        add(Box.createHorizontalStrut(8))
        add(mineBox)
        add(Box.createHorizontalStrut(18))
        add(label("Wzorzec", 12, amber, true))
        add(Box.createHorizontalStrut(8))
        add(referenceBox)
        add(Box.createHorizontalStrut(18))
        add(whole)
        add(Box.createHorizontalStrut(18))
        add(status)
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    private fun focus(corner: StudySector?) {
        state.focus = corner
        state.cursor = null
        whole.isEnabled = corner != null
        state.changed()
    }

    private fun syncChips() {
        val s = state.study
        val names = s?.corners.orEmpty()
        if (chips.componentCount != names.size || chips.getClientProperty("study") !== s) {
            chips.removeAll()
            chips.putClientProperty("study", s)
            for (c in names) {
                chips.add(JButton(shortName(c.name)).apply {
                    putClientProperty("JButton.buttonType", "roundRect")
                    font = font.deriveFont(11f)
                    margin = java.awt.Insets(1, 6, 1, 6)
                    toolTipText = SessionReports.polishName(c.name)
                    addActionListener { focus(if (state.focus?.id == c.id) null else c) }
                })
            }
            chips.revalidate()
        }
        for ((i, b) in chips.components.withIndex()) {
            val c = names.getOrNull(i) ?: continue
            (b as JButton).foreground = if (state.focus?.id == c.id) amber else ink
        }
        chips.repaint()
    }

    /** Works the picked pair out off the UI thread (the first one analyses the session), then shows it. */
    private fun load() {
        val mine = mineBox.selectedIndex
        val reference = referenceBox.selectedIndex
        if (mine < 0 || reference < 0) return
        val key = mine to reference
        asked = key
        if (cache.containsKey(key)) return show(cache[key])
        status.text = "Liczę…"
        Thread({
            val study = reviewed.study(mine, reference)
            SwingUtilities.invokeLater {
                cache[key] = study
                if (asked == key) show(study)
            }
        }, "lap-study").apply { isDaemon = true }.start()
    }

    private fun show(study: LapStudy?) {
        status.text = when {
            study == null -> "Tych okrążeń nie da się porównać po dystansie"
            mineBox.selectedIndex == referenceBox.selectedIndex -> "To samo okrążenie: wybierz inne do porównania"
            else -> "Najedź na mapę lub wykres; kliknij zakręt, by go powiększyć"
        }
        val keep = state.focus?.id
        state.study = study
        state.focus = study?.corners?.firstOrNull { it.id == keep }
        whole.isEnabled = state.focus != null
        state.cursor = null
        state.changed()
        applyPending()
    }
}
