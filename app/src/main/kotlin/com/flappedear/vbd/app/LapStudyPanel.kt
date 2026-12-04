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
internal fun signed(seconds: Double, decimals: Int = 3) =
    String.format(Locale.ROOT, "%+.${decimals}f", seconds).replace('-', '−')

internal fun plain(seconds: Double?) = seconds?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "–"

/**
 * What the lap views show together: the study, the stretch of the lap in view (the whole lap, or a
 * corner's close-up) and the point the mouse is on, in metres along the session's axis.
 */
private class StudyState {
    var emptyText = "Przygotowywanie porównania…"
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

/** Clip each continuous run separately. A corner straddling the timing line sees two lap copies. */
private fun windowRuns(state: StudyState, trace: Trace, stepped: Boolean): Trace {
    val window = state.window
    val offsets = buildList {
        if (window.start < 0) add(-state.length)
        add(0.0)
        if (window.endInclusive > state.length) add(state.length)
    }
    return buildList {
        for (offset in offsets) for (run in trace) {
            if (run.isEmpty()) continue
            val from = max(window.start - offset, run.first().distanceMeters)
            val to = min(window.endInclusive - offset, run.last().distanceMeters)
            if (from > to) continue
            if (offset == 0.0 && from == run.first().distanceMeters && to == run.last().distanceMeters) {
                add(run)
                continue
            }
            val part = mutableListOf<ChartPoint>()
            fun boundary(d: Double) {
                valueAt(listOf(run), d, stepped)?.let { part.add(ChartPoint(d + offset, it)) }
            }
            boundary(from)
            for (p in run) if (p.distanceMeters > from && p.distanceMeters < to) {
                part.add(ChartPoint(p.distanceMeters + offset, p.value))
            }
            if (from < to) boundary(to)
            if (part.isNotEmpty()) add(part)
        }
    }
}

internal val mineColor = Color(0xA7D4F5)
internal val referenceColor = amber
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
        preferredSize = Dimension(10, 290)
        toolTipText = "Najedź na linię, aby porównać ten sam punkt na wykresach"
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
                val distance = near?.takeIf { hypot(f.x(it.eastMeters) - e.x.toDouble(), f.y(it.northMeters) - e.y.toDouble()) < 40 }?.distanceMeters
                if (state.cursor != distance) {
                    state.cursor = distance
                    state.changed()
                }
            }

            override fun mouseExited(e: MouseEvent) {
                if (state.cursor != null) {
                    state.cursor = null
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
        g.color = paper
        g.fillRect(0, 0, width, height)
        val plotBottom = height - 31
        fun grid(step: Int, color: Color) {
            g.color = color
            for (x in 0 until width step step) g.drawLine(x, 0, x, plotBottom)
            for (y in 0 until plotBottom step step) g.drawLine(0, y, width, y)
        }
        grid(12, Color(0xDCE0D5))
        grid(60, Color(0xD0D6CA))
        frame = null
        labels = emptyList()
        val s = state.study
        val mine = s?.mine?.line.orEmpty()
        if (s == null || mine.flatten().isEmpty()) {
            g.color = printMuted
            g.font = AppType.body(12)
            g.drawString(if (s == null) state.emptyText else "Brak danych pozycji", 12, height / 2)
            g.dispose()
            return
        }
        val inView = (mine.flatten() + s.reference.line.flatten()).filter { state.inWindow(it.distanceMeters) != null }
        val east = (if (state.focus == null) s.outline.map { it.eastMeters } else emptyList()) + inView.map { it.eastMeters }
        val north = (if (state.focus == null) s.outline.map { it.northMeters } else emptyList()) + inView.map { it.northMeters }
        if (east.isEmpty()) {
            g.color = printMuted
            g.font = AppType.body(12)
            g.drawString("Brak danych pozycji na tym odcinku", 12, height / 2)
            g.dispose()
            return
        }
        val margin = if (state.focus == null) 0.0 else 15.0
        val f = MapFrame(
            (east.min() - margin)..(east.max() + margin), (north.min() - margin)..(north.max() + margin),
            width.toFloat(), plotBottom.toFloat(), 23f,
        )
        frame = f
        // The track: the session's axis as a band about 12 m wide, as the line sits on the road.
        if (s.outline.size > 1) {
            val p = Path2D.Float()
            p.moveTo(f.x(s.outline[0].eastMeters), f.y(s.outline[0].northMeters))
            s.outline.drop(1).forEach { p.lineTo(f.x(it.eastMeters), f.y(it.northMeters)) }
            if (s.closed) p.closePath()
            val road = (12 * f.scale).toFloat().coerceIn(7f, 60f)
            g.color = Color(0xADB5AB)
            g.stroke = solid(road + 8f)
            g.draw(p)
            g.color = paper
            g.stroke = solid(road + 5f)
            g.draw(p)
            g.color = Color(0x46534F)
            g.stroke = solid(road)
            g.draw(p)
        }
        // The reference lap, dashed.
        g.color = referenceColor
        g.stroke = dashed
        for (run in s.reference.line) {
            if (state.focus == null) g.draw(path(f, run))
            else {
                val visible = Path2D.Float()
                var penDown = false
                for (p in run) {
                    if (state.inWindow(p.distanceMeters) == null) { penDown = false; continue }
                    if (penDown) visible.lineTo(f.x(p.eastMeters), f.y(p.northMeters))
                    else visible.moveTo(f.x(p.eastMeters), f.y(p.northMeters))
                    penDown = true
                }
                g.draw(visible)
            }
        }
        // The studied lap, by time gained or lost per 100 m.
        val rates = mine.flatten().mapNotNull { it.deltaRate }
        val limit = gainLossLimit(rates)
        g.stroke = solid(3f)
        for (run in mine) {
            for (i in 1 until run.size) {
                val a = run[i - 1]
                val b = run[i]
                if (state.focus != null && (state.inWindow(a.distanceMeters) == null || state.inWindow(b.distanceMeters) == null)) continue
                g.color = Color(gainLossColor(b.deltaRate ?: Double.NaN, limit, mint.rgb, mineColor.rgb, coral.rgb), true)
                g.drawLine(f.x(a.eastMeters).toInt(), f.y(a.northMeters).toInt(), f.x(b.eastMeters).toInt(), f.y(b.northMeters).toInt())
            }
        }
        state.focus?.let { sector ->
            direction(g, f, s, sector.startMeters)
            direction(g, f, s, sector.endMeters)
        }
        corners(g, f, s)
        if (state.cursor == null) markMinimum(g, f, s)
        cursorDot(g, f, s)
        // The map projects east to the right and north upwards. The bar is calculated in metres.
        g.color = paper
        g.fillRect(0, plotBottom, width, height - plotBottom)
        g.color = Color(0xC2C9BE)
        g.drawLine(0, plotBottom, width, plotBottom)
        g.font = AppType.body(11, true)
        val base = height - 12
        var x = 14
        for ((key, color) in listOf("Wzorzec" to referenceColor, "Zysk" to mint, "Strata" to coral)) {
            g.color = printInk
            g.fillRoundRect(x, base - 7, 18, 8, 3, 3)
            g.color = color
            g.stroke = if (key == "Wzorzec") dashed else solid(2f)
            g.drawLine(x + 2, base - 3, x + 15, base - 3)
            g.color = printInk
            g.drawString(key, x + 22, base + 1)
            x += 32 + g.fontMetrics.stringWidth(key)
        }
        val meters = listOf(1, 2, 5, 10, 20, 50, 100, 200, 500, 1000).lastOrNull { it * f.scale <= 68 }
        if (meters != null) {
            val end = width - 16
            val start = end - (meters * f.scale).toInt()
            val caption = "$meters m"
            if (start - g.fontMetrics.stringWidth(caption) - 8 > x) {
                g.color = printInk
                g.stroke = solid(1.5f)
                g.drawLine(start, base, end, base)
                g.drawLine(start, base, start, base - 4)
                g.drawLine(end, base, end, base - 4)
                g.drawString(caption, start - 6 - g.fontMetrics.stringWidth(caption), base + 2)
            }
        }
        g.dispose()
    }

    private fun markMinimum(g: Graphics2D, f: MapFrame, study: LapStudy) {
        val minimum = state.focus?.minimumSpeed ?: return
        val location = onMap(study.mine.line, minimum.distanceMeters) ?: return
        val x = f.x(location.x).toInt()
        val y = f.y(location.y).toInt()
        val caption = "Min. ${kotlin.math.round(minimum.value).toInt()} km/h"
        g.font = AppType.body(12, true)
        val w = g.fontMetrics.stringWidth(caption) + 18
        val bx = (if (x > width / 2) x - w - 35 else x + 35).coerceIn(5, (width - w - 5).coerceAtLeast(5))
        val by = (y + 22).coerceIn(5, (height - 60).coerceAtLeast(5))
        g.color = printInk
        g.stroke = solid(1.4f)
        g.drawLine(x, y, if (bx > x) bx else bx + w, by + 11)
        g.fillRoundRect(bx, by, w, 23, 6, 6)
        g.fillOval(x - 5, y - 5, 10, 10)
        g.color = signal
        g.fillOval(x - 3, y - 3, 6, 6)
        g.drawString(caption, bx + 9, by + 16)
    }

    /** Locate a measurement only between neighbouring fixes of the same continuous GPS run. */
    private fun onMap(line: List<List<MapPoint>>, meters: Double): java.awt.geom.Point2D.Double? {
        for (run in line) {
            for (i in run.indices) {
                val a = run[i]
                if (a.distanceMeters == meters) return java.awt.geom.Point2D.Double(a.eastMeters, a.northMeters)
                val b = run.getOrNull(i + 1) ?: continue
                if (meters <= a.distanceMeters || meters >= b.distanceMeters) continue
                val t = (meters - a.distanceMeters) / (b.distanceMeters - a.distanceMeters)
                return java.awt.geom.Point2D.Double(a.eastMeters + t * (b.eastMeters - a.eastMeters),
                    a.northMeters + t * (b.northMeters - a.northMeters))
            }
        }
        return null
    }

    private fun direction(g: Graphics2D, f: MapFrame, study: LapStudy, meters: Double) {
        val here = onMap(study.mine.line, meters) ?: return
        val ahead = onMap(study.mine.line, meters + 2.0) ?: return
        if (ahead.distance(here) < 0.1) return
        val arrow = g.create() as Graphics2D
        arrow.translate(f.x(here.x).toDouble(), f.y(here.y).toDouble())
        arrow.rotate(kotlin.math.atan2(here.y - ahead.y, ahead.x - here.x))
        val shape = Path2D.Float().apply { moveTo(-4f, -4f); lineTo(4f, 0f); lineTo(-4f, 4f) }
        arrow.color = printInk
        arrow.stroke = solid(4f)
        arrow.draw(shape)
        arrow.color = ink
        arrow.stroke = solid(1.7f)
        arrow.draw(shape)
        arrow.dispose()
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
        g.font = AppType.body(12, true)
        for (c in s.mapCorners) {
            val sector = s.corners.firstOrNull { it.name == c.name } ?: continue
            if (state.focus != null && state.inWindow(c.distanceMeters) == null) continue
            val x = f.x(c.anchor.eastMeters) + (c.outward.eastMeters * 22).toFloat()
            val y = f.y(c.anchor.northMeters) - (c.outward.northMeters * 22).toFloat()
            val text = shortName(c.name)
            val w = g.fontMetrics.stringWidth(text) + 10
            val focused = state.focus?.id == sector.id
            g.color = if (focused) signal else printInk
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
        g.font = AppType.figure(16)
        val w = g.fontMetrics.stringWidth(text) + 16
        val bx = (x - w / 2).coerceIn(4, (width - w - 4).coerceAtLeast(4))
        val by = (y - 44).coerceAtLeast(4)
        val color = if (delta > 0) coral else mint
        g.color = printInk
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
    val speed: Boolean = false,
    val stepped: Boolean = false,
)

/**
 * The lap traces share a distance axis and cursor. The studied lap is solid and the reference dashed
 * in amber. Corner bands extend across every channel, including RPM and the stepped gear trace.
 */
private class TraceCharts(private val state: StudyState, private val onCorner: (StudySector?) -> Unit) : JComponent() {
    private val left = 89
    private val right = 10
    private val top = 22
    private val gap = 10
    private val heights = listOf(112, 78, 55, 55, 62, 70, 116)

    private fun available(row: ChartRow) = row.mine.any { it.isNotEmpty() } || row.reference.orEmpty().any { it.isNotEmpty() }

    override fun getPreferredSize(): Dimension {
        val channels = state.study?.let(::rows)
        val used = channels?.indices?.filter { available(channels[it]) } ?: listOf(0, 1)
        val note = if (channels != null && used.size < channels.size) 26 else 0
        return Dimension(10, top + used.sumOf { heights[it] + gap } + 18 + note)
    }

    init {
        var displayed: LapStudy? = null
        state.listen {
            if (displayed !== state.study) {
                displayed = state.study
                revalidate()
            }
            repaint()
        }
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
            ChartRow("Prędkość", "km/h", s.mine.speed, s.reference.speed, { v ->
                val lo = v.minOrNull() ?: 0.0
                val hi = v.maxOrNull() ?: 1.0
                (lo - 5).coerceAtLeast(0.0)..(hi + 5)
            }, { String.format(Locale.ROOT, "%.0f", it) }, speed = true),
            ChartRow("Delta okr.", "s", s.delta, null, ::symmetric, { signed(it) }, delta = true),
            ChartRow("Gaz", "%", s.mine.throttle, s.reference.throttle, { 0.0..100.0 }, { String.format(Locale.ROOT, "%.0f", it) }),
            ChartRow("Hamulec", "%", s.mine.brake, s.reference.brake, { 0.0..100.0 }, { String.format(Locale.ROOT, "%.0f", it) }),
            ChartRow("Skręt", "°", s.mine.steering, s.reference.steering, ::symmetric, { String.format(Locale.ROOT, "%.0f", it) }),
            ChartRow("Obroty", "obr/min", s.mine.rpm, s.reference.rpm,
                { v -> 0.0..max(1.0, kotlin.math.ceil(v.maxOrNull() ?: 1.0)) }, { String.format(Locale.ROOT, "%.0f", it) }),
            ChartRow("Bieg", "", s.mine.gear, s.reference.gear,
                { v -> -1.0..max(0.0, v.maxOrNull() ?: 0.0) }, { it.toInt().toString() }, stepped = true),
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
        g.font = AppType.body(11)
        // Corners: shaded through every chart, named over the first.
        val channels = rows(s)
        val used = channels.indices.filter { available(channels[it]) }
        val chartsBottom = top + used.sumOf { heights[it] + gap } - gap
        val missing = channels.filterNot(::available)
        if (missing.isNotEmpty()) {
            g.color = muted
            g.drawString("Brak kanałów: " + missing.joinToString(", ") { it.name.lowercase() }, 6, chartsBottom + 44)
        }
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
        for (i in used) {
            val row = channels[i]
            val h = heights[i]
            chart(g, row, y, h, ::x, cursorX)
            y += h + gap
        }
        // The distance scale.
        g.color = muted
        g.font = AppType.body(11)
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
        val minimum = if (row.speed) state.focus?.minimumSpeed else null
        val mine = windowRuns(state, row.mine, row.stepped).map { run ->
            // The curve is downsampled. Keep the analyzer's measurement on the curve, never across a gap.
            val distance = minimum?.let { state.inWindow(it.distanceMeters) }
            if (minimum == null || distance == null || distance !in run.first().distanceMeters..run.last().distanceMeters) run
            else {
                val point = ChartPoint(distance, minimum.value)
                val i = run.binarySearchBy(distance) { it.distanceMeters }
                run.toMutableList().apply { if (i < 0) add(-i - 1, point) else set(i, point) }
            }
        }
        val reference = row.reference?.let { windowRuns(state, it, row.stepped) }.orEmpty()
        val values = (mine + reference).flatten().map { it.value }
        val r = row.range(values)
        fun y(v: Double) = top + h - ((v - r.start) / (r.endInclusive - r.start) * h).toFloat()
        val chartRight = width - right
        g.color = Color(ground.red, ground.green, ground.blue, 140)
        g.fillRect(left, top, chartRight - left, h)
        g.color = Color(0x333C46)
        g.stroke = solid(1f)
        for (step in 0..4) {
            val xx = left + (chartRight - left) * step / 4
            g.drawLine(xx, top, xx, top + h)
        }
        g.drawLine(left, top + h, chartRight, top + h)
        if (0.0 in r && r.start < 0) g.drawLine(left, y(0.0).toInt(), chartRight, y(0.0).toInt())
        g.color = muted
        g.font = AppType.body(12, true)
        g.drawString(row.name, 2, top + h / 2 - 2)
        g.font = AppType.body(11)
        g.drawString(row.unit, 2, top + h / 2 + 13)
        fun tick(value: Double, baseline: Int) {
            val label = row.format(value)
            g.drawString(label, left - 6 - g.fontMetrics.stringWidth(label), baseline)
        }
        if (row.stepped) {
            val highest = r.endInclusive.toInt()
            val stride = kotlin.math.ceil((highest + 1.0) * g.fontMetrics.height / h).toInt().coerceAtLeast(1)
            for (gear in highest downTo 0 step stride) {
                val yy = y(gear.toDouble()).toInt()
                if (gear != highest && top + h - yy < g.fontMetrics.height) continue
                g.color = Color(0x333C46)
                g.drawLine(left, yy, chartRight, yy)
                g.color = muted
                tick(gear.toDouble(), yy + 4)
            }
            tick(-1.0, top + h + 4)
        } else {
            tick(r.endInclusive, top + 10)
            tick(r.start, top + h)
        }
        if (values.isEmpty()) {
            g.drawString("brak danych", left + 8, top + h / 2 + 4)
            return
        }
        val clip = g.clip
        g.clipRect(left, top - 1, chartRight - left, h + 2)
        fun path(run: List<ChartPoint>) = Path2D.Float().apply {
            moveTo(x(run[0].distanceMeters), y(run[0].value))
            for (i in 1 until run.size) {
                val xx = x(run[i].distanceMeters)
                if (row.stepped) lineTo(xx, y(run[i - 1].value))
                lineTo(xx, y(run[i].value))
            }
            if (run.size == 1) lineTo(x(run[0].distanceMeters) + 0.7f, y(run[0].value))
        }
        if (row.speed) {
            for (run in mine) {
                val area = path(run)
                area.lineTo(x(run.last().distanceMeters), (top + h).toFloat())
                area.lineTo(x(run.first().distanceMeters), (top + h).toFloat())
                area.closePath()
                g.paint = java.awt.GradientPaint(0f, top.toFloat(), Color(125, 213, 244, 83),
                    0f, (top + h).toFloat(), Color(125, 213, 244, 6))
                g.fill(area)
            }
        }
        g.color = referenceColor
        g.stroke = dashed
        reference.forEach { g.draw(path(it)) }
        g.stroke = solid(if (row.speed) 2.4f else 2f)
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
        if (minimum != null && state.cursor == null) {
            state.inWindow(minimum.distanceMeters)?.let { d ->
                if (mine.any { d in it.first().distanceMeters..it.last().distanceMeters }) {
                    val px = x(d).toInt()
                    val py = y(minimum.value).toInt()
                    g.color = ground
                    g.fillOval(px - 5, py - 5, 10, 10)
                    g.color = signal
                    g.stroke = solid(2f)
                    g.drawOval(px - 4, py - 4, 8, 8)
                }
            }
        }
        g.clip = clip
        // The values at the mouse, top right of the chart.
        val at = state.cursor?.let(state::inWindow) ?: return
        if (cursorX == null) return
        val a = valueAt(mine, at, row.stepped)
        val b = valueAt(reference, at, row.stepped)
        g.font = AppType.figure(14)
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
        for ((index, sec) in s.sectors.withIndex()) {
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
            if (index % 2 == 0) {
                r.isOpaque = true
                r.background = Color(0x242C35)
            }
            if (state.focus?.id == sec.id) {
                r.isOpaque = true
                r.background = rule
                SwingUtilities.invokeLater {
                    val vp = parent as? javax.swing.JViewport
                    if (vp != null && r.parent === this && state.focus?.id == sec.id) {
                        val y = (r.y - (vp.height - r.height) / 2).coerceIn(0, (height - vp.height).coerceAtLeast(0))
                        vp.viewPosition = java.awt.Point(0, y)
                    }
                }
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
 * throttle, brake, steering, RPM and gear follow one point under the mouse. A corner, picked on the map, in the
 * table, over the charts or by its button, is shown in close-up: the braking before it to the drive out.
 */
internal class LapStudyPanel(private val reviewed: ReviewedReport, private val onMode: (Boolean) -> Unit) : JPanel(BorderLayout()) {
    private val state = StudyState()
    private val laps: List<ReviewLap> = reviewed.report.laps
    private val cache = HashMap<Pair<Int, Int>, LapStudy?>()
    private val mineBox = lapBox()
    private val referenceBox = lapBox()
    private val cornerBox = JComboBox<String>()
    private var syncingCorner = false
    private val status = label("", 12, muted)
    private var asked: Pair<Int, Int>? = null

    private val page = Page()
    private val mapTitle = panel(BorderLayout())
    private val goal = panel(BorderLayout())
    private val evidence = panel(BorderLayout())
    private val feature = panel(BorderLayout()).apply { alignmentX = LEFT_ALIGNMENT }
    private var cornerMode = false
    private var lastCorner: String? = null
    private val back = JButton("‹").apply {
        accessibleContext.accessibleName = "Poprzedni zakręt"
        toolTipText = "Poprzedni zakręt"
        addActionListener { cornerBox.selectedIndex-- }
    }
    private val forward = JButton("›").apply {
        accessibleContext.accessibleName = "Następny zakręt"
        toolTipText = "Następny zakręt"
        addActionListener { cornerBox.selectedIndex++ }
    }

    init {
        background = analysisGround
        val leftColumn = object : JPanel(BorderLayout(0, 10)) {
            override fun getPreferredSize() = Dimension(1, super.getPreferredSize().height)
        }.apply {
            isOpaque = false
            add(panel(BorderLayout(0, 10)).apply {
                add(JPanel(BorderLayout()).apply {
                    background = paper
                    add(mapTitle, BorderLayout.NORTH)
                    add(TrackView(state, ::pick))
                })
                add(goal, BorderLayout.SOUTH)
            }, BorderLayout.NORTH)
            add(Card("Czasy odcinków", rule, JScrollPane(SectorTable(state, ::pick)).apply {
                border = null
                isOpaque = false
                viewport.isOpaque = false
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
                preferredSize = Dimension(50, 165)
            }))
        }
        val chartCard = Card("Telemetria po dystansie", rule, panel(BorderLayout(0, 8)).apply {
            add(panel(FlowLayout(FlowLayout.LEFT, 5, 0)).apply {
                add(legend("Analizowane", mineColor, false))
                add(Box.createHorizontalStrut(7))
                add(legend("Wzorzec", referenceColor, true))
            }, BorderLayout.NORTH)
            add(TraceCharts(state, ::pick), BorderLayout.CENTER)
        })
        val charts = object : JPanel(BorderLayout()) {
            override fun getPreferredSize() = Dimension(1, super.getPreferredSize().height)
        }.apply {
            isOpaque = false
            add(panel(BorderLayout()).apply {
                add(feature, BorderLayout.NORTH)
                add(chartCard)
            }, BorderLayout.NORTH)
            add(evidence)
        }
        page.add(panel(java.awt.GridBagLayout()).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            val c = java.awt.GridBagConstraints().apply {
                gridy = 0
                anchor = java.awt.GridBagConstraints.NORTH
                fill = java.awt.GridBagConstraints.HORIZONTAL
                weightx = 0.51
                insets = java.awt.Insets(0, 0, 0, 10)
            }
            // Only the available width determines the split, including at the minimum window size.
            c.gridx = 0
            leftColumn.minimumSize = Dimension(1, 1)
            charts.minimumSize = Dimension(1, 1)
            add(leftColumn, c)
            c.gridx = 1
            c.weightx = 0.49
            c.insets = java.awt.Insets(0, 0, 0, 0)
            add(charts, c)
        })
        add(controls(), BorderLayout.NORTH)
        add(JScrollPane(page).apply {
            border = null
            viewport.background = analysisGround
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            verticalScrollBar.unitIncrement = 24
        })
        cornerBox.addActionListener {
            if (!syncingCorner) {
                cornerMode = cornerBox.selectedIndex > 0
                onMode(cornerMode)
                focus(state.study?.corners?.getOrNull(cornerBox.selectedIndex - 1))
            }
        }
        updateCorners(null)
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

    fun setCornerMode(enabled: Boolean) {
        if (enabled == cornerMode) return
        cornerMode = enabled
        pendingCorner = null
        focus(if (enabled) preferredCorner() else null)
    }

    private fun preferredCorner(): StudySector? {
        val corners = state.study?.corners.orEmpty()
        val suggested = reviewed.report.next.firstOrNull { it.primary }?.name ?: reviewed.report.next.firstOrNull()?.name
        return corners.firstOrNull { it.id == lastCorner }
            ?: corners.firstOrNull { SessionReports.polishName(it.name) == suggested }
            ?: corners.firstOrNull()
    }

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
        val study = state.study ?: return
        val corner = study.corners.firstOrNull { SessionReports.polishName(it.name) == name }
        pendingCorner = null
        focus(corner)
        if (corner == null) {
            status.text = "$name nie ma wyznaczonego odcinka dla tej pary okrążeń."
            status.isVisible = true
        }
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
                val note = if (lap.fastest) "najlepsze" else if (!lap.counts) "nie liczy się" else ""
                text = "Okr. ${lap.number}  ·  ${SessionReports.lapTime(lap.seconds)}"
                if (note.isNotEmpty() && (index >= 0 || !lap.counts)) text += "  ·  $note"
            }
        }
        maximumSize = Dimension(240, preferredSize.height)
    }

    private fun legend(name: String, color: Color, reference: Boolean) = label(name, 12, color, true).apply {
        icon = object : javax.swing.Icon {
            override fun getIconWidth() = 19
            override fun getIconHeight() = 8
            override fun paintIcon(c: Component, graphics: Graphics, x: Int, y: Int) {
                val g = graphics.create() as Graphics2D
                g.color = color
                g.stroke = if (reference) dashed else solid(2f)
                g.drawLine(x, y + 4, x + 17, y + 4)
                g.dispose()
            }
        }
        iconTextGap = 6
    }

    private fun controls() = panel(BorderLayout(0, 8)).apply {
        border = javax.swing.BorderFactory.createEmptyBorder(12, 20, 0, 20)
        fun field(title: String, input: JComponent, color: Color) = panel(BorderLayout(8, 0)).apply {
            add(label(title, 12, color, true), BorderLayout.WEST)
            add(input)
        }
        add(panel(GridLayout(1, 3, 10, 0)).apply {
            add(field("Przejazd", mineBox, mineColor))
            add(field("Wzorzec", referenceBox, referenceColor))
            add(field("Odcinek", panel(BorderLayout(4, 0)).apply {
                add(cornerBox)
                add(panel(GridLayout(1, 2, 2, 0)).apply { add(back); add(forward) }, BorderLayout.EAST)
            }, muted))
        })
        add(status, BorderLayout.SOUTH)
    }

    private fun pick(corner: StudySector?) {
        cornerMode = corner != null
        onMode(cornerMode)
        focus(corner)
    }

    private fun refreshFeature() {
        val s = state.study
        val c = state.focus
        mapTitle.removeAll()
        mapTitle.add(mapHeading(s, c))
        goal.removeAll()
        val advice = if (cornerMode && c != null) cornerGoal(reviewed.report, c) else null
        goal.isVisible = advice != null
        advice?.let { goal.add(it) }
        feature.removeAll()
        evidence.removeAll()
        val story = c?.let { sec -> reviewed.report.lessons?.corners?.firstOrNull { it.name == SessionReports.polishName(sec.name) } }
        evidence.isVisible = cornerMode && story != null
        if (cornerMode && story != null) {
            val proof = JPanel().apply { isOpaque = false }
            proof.layout = BoxLayout(proof, BoxLayout.Y_AXIS)
            for ((caption, value) in listOf((if (story.troubled) "Pierwszy problem" else "Regularność") to story.problem,
                "Najszybszy przejazd" to story.fastest.removePrefix("Najszybszy przejazd: "))) {
                proof.add(label(caption, 12, muted, true))
                proof.add(text(value, 14))
                proof.add(Box.createVerticalStrut(5))
            }
            evidence.border = javax.swing.BorderFactory.createEmptyBorder(10, 0, 0, 0)
            evidence.add(Card("Przejazdy w tej sesji", rule, proof))
        }
        feature.isVisible = cornerMode
        if (cornerMode) {
            if (s != null && c != null) feature.add(sectorResult(s, c))
            else feature.add(Card("Analiza zakrętów", rule, text(
                if (asked != null && !cache.containsKey(asked)) state.emptyText else "Dla tej pary okrążeń brakuje podziału na zakręty.", 14, muted)))
            feature.isOpaque = true
            feature.background = Color(0x282E30)
            feature.border = javax.swing.BorderFactory.createMatteBorder(0, 0, 1, 0, rule)
        }
        val index = cornerBox.selectedIndex
        back.isEnabled = index > 1
        forward.isEnabled = index >= 0 && index < cornerBox.itemCount - 1
        feature.revalidate()
        page.revalidate()
        page.repaint()
        SwingUtilities.invokeLater {
            (page.parent as? javax.swing.JViewport)?.viewPosition = java.awt.Point()
        }
    }

    private fun focus(corner: StudySector?) {
        state.focus = corner
        if (corner != null) lastCorner = corner.id
        state.cursor = null
        syncingCorner = true
        cornerBox.selectedIndex = (state.study?.corners?.indexOf(corner) ?: -1) + 1
        syncingCorner = false
        refreshFeature()
        state.changed()
    }

    private fun updateCorners(study: LapStudy?) {
        syncingCorner = true
        val names = listOf("Całe okrążenie") + study?.corners.orEmpty().map { SessionReports.polishName(it.name) }
        cornerBox.model = javax.swing.DefaultComboBoxModel(names.toTypedArray())
        cornerBox.isEnabled = names.size > 1
        cornerBox.selectedIndex = (study?.corners?.indexOf(state.focus) ?: -1) + 1
        syncingCorner = false
        refreshFeature()
    }

    /** Works the picked pair out off the UI thread (the first one analyses the session), then shows it. */
    private fun load() {
        val mine = mineBox.selectedIndex
        val reference = referenceBox.selectedIndex
        if (mine < 0 || reference < 0) return
        val key = mine to reference
        asked = key
        if (cache.containsKey(key)) return show(cache[key])
        state.study = null
        state.focus = null
        state.cursor = null
        state.emptyText = "Przygotowywanie porównania…"
        status.text = state.emptyText
        status.isVisible = true
        updateCorners(null)
        state.changed()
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
            else -> ""
        }
        status.isVisible = status.text.isNotEmpty()
        state.emptyText = "Brak porównania dla tej pary"
        state.study = study
        state.focus = if (cornerMode) preferredCorner() else null
        updateCorners(study)
        state.cursor = null
        state.changed()
        applyPending()
    }
}
