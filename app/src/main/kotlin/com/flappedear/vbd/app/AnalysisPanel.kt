package com.flappedear.vbd.app

import com.flappedear.betterdriver.analysis.review.ReviewCompare
import com.flappedear.betterdriver.analysis.review.ReviewLap
import com.flappedear.vbd.coach.ReviewedReport
import com.flappedear.vbd.coach.SaidCue
import com.flappedear.vbd.coach.SessionReport
import com.flappedear.vbd.coach.SessionReports
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.Scrollable
import javax.swing.SwingConstants
import kotlin.math.abs
import kotlin.math.max

/** Wrapped text in the driving view's type, for sentences that do not fit one line. */
private fun text(value: String, size: Int, color: Color = ink, bold: Boolean = false) = JTextArea(value).apply {
    isEditable = false
    isFocusable = false
    isOpaque = false
    lineWrap = true
    wrapStyleWord = true
    font = Font(Font.SANS_SERIF, if (bold) Font.BOLD else Font.PLAIN, size)
    foreground = color
    border = null
    alignmentX = Component.LEFT_ALIGNMENT
}

/** A rounded card on the surface colour with an accent bar on the left, as the driving view's cue card. */
private class Card(caption: String, private val accent: Color, body: JComponent) : JPanel(BorderLayout(0, 8)) {
    init {
        isOpaque = false
        border = BorderFactory.createEmptyBorder(12, 16, 14, 14)
        add(label(caption, 10, muted, true), BorderLayout.NORTH)
        add(body)
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = surface
        g.fillRoundRect(0, 0, width, height, 12, 12)
        g.color = accent
        g.fillRoundRect(0, 13, 3, (height - 26).coerceAtLeast(0), 3, 3)
        g.dispose()
    }
}

private fun column(): JPanel = JPanel().apply {
    isOpaque = false
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
}

private fun stat(name: String, value: String, color: Color = ink, hint: String? = null) =
    Card(name, rule, digits(value, 26, color)).apply { toolTipText = hint }

/** Signed seconds, "+0.412 s" behind, "−0.120 s" ahead, with a real minus sign. */
private fun delta(seconds: Double) = String.format(Locale.ROOT, "%+.3f s", seconds).replace('-', '−')

/** The delta of one lap against the best by distance, the corners shaded behind it. */
private class DeltaChart : JComponent() {
    var compare: ReviewCompare? = null
        set(value) {
            field = value
            repaint()
        }

    init {
        preferredSize = Dimension(10, 220)
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val c = compare
        val left = 52
        val top = 18
        val w = width - left - 8
        val h = height - top - 22
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 10)
        if (c == null || c.lengthMeters <= 0 || w <= 0 || h <= 0) {
            g.color = muted
            g.drawString("Wybierz okrążenie, by porównać je z najlepszym", left, height / 2)
            g.dispose()
            return
        }
        val points = c.delta.flatten()
        val span = max(0.1, points.maxOfOrNull { abs(it.value) } ?: 0.1)
        fun x(m: Double) = left + (m / c.lengthMeters * w).toFloat()
        fun y(v: Double) = top + h / 2f - (v / span * (h / 2f)).toFloat()
        // Corners behind the line, as the phone shades them.
        for (band in c.corners) {
            val pieces = if (band.endMeters >= band.startMeters) {
                listOf(band.startMeters to band.endMeters)
            } else {
                listOf(band.startMeters to c.lengthMeters, 0.0 to band.endMeters)
            }
            for ((a, b) in pieces) {
                g.color = Color(rule.red, rule.green, rule.blue, 110)
                g.fillRect(x(a).toInt(), top, (x(b) - x(a)).toInt().coerceAtLeast(1), h)
            }
            g.color = muted
            g.drawString(SessionReports.polishName(band.name).replace("Zakręt ", "Z").replace("Zakręty ", "Z"), x(band.startMeters) + 2f, (top - 5).toFloat())
        }
        g.color = rule
        g.drawLine(left, y(0.0).toInt(), left + w, y(0.0).toInt())
        g.color = muted
        g.drawString(delta(span), 4, top + 10)
        g.drawString(delta(-span), 4, top + h)
        g.drawString("0", 4, y(0.0).toInt() + 4)
        g.drawString("${c.lengthMeters.toInt()} m", left + w - 40, top + h + 16)
        // The line: above zero the lap is behind the best (coral), below it ahead (mint).
        g.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (run in c.delta) {
            if (run.size < 2) continue
            val p = Path2D.Float()
            p.moveTo(x(run[0].distanceMeters), y(run[0].value))
            run.drop(1).forEach { p.lineTo(x(it.distanceMeters), y(it.value)) }
            val clip = g.clip
            g.clipRect(0, 0, width, y(0.0).toInt())
            g.color = coral
            g.draw(p)
            g.clip = clip
            g.clipRect(0, y(0.0).toInt(), width, height)
            g.color = mint
            g.draw(p)
            g.clip = clip
        }
        g.dispose()
    }
}

/** The page grows with its cards and scrolls only up and down. */
private class Page : JPanel(), Scrollable {
    init {
        isOpaque = true
        background = ground
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = pad(26, 30)
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(r: java.awt.Rectangle, o: Int, d: Int) = 24
    override fun getScrollableBlockIncrement(r: java.awt.Rectangle, o: Int, d: Int) = r.height - 48
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
}

/**
 * After a session (FBBD-506): what went well, what did not, what to work on next time, what came of the
 * coach's cues, the laps and any lap against the best one. The numbers are BetterDriver's own analysis
 * ([SessionReports]); this only shows them, in the driving view's look.
 */
internal class AnalysisPanel(private val onExport: (id: String, track: String?) -> Unit) : JPanel(BorderLayout()) {
    private val page = Page()
    private var reviewed: ReviewedReport? = null

    init {
        background = ground
        add(JScrollPane(page).apply {
            border = null
            viewport.background = ground
            verticalScrollBar.unitIncrement = 24
        })
        message("Wybierz sesję na ekranie Sesje albo dokończ jazdę: tu pojawi się jej analiza.")
    }

    /** Shows [text] alone, e.g. while a session is analysed. */
    fun message(text: String) {
        reviewed = null
        page.removeAll()
        page.add(label("Analiza sesji", 24, ink, true).apply { alignmentX = LEFT_ALIGNMENT })
        page.add(Box.createVerticalStrut(14))
        page.add(text(text, 14, muted))
        page.add(Box.createVerticalGlue())
        page.revalidate()
        page.repaint()
    }

    fun show(r: ReviewedReport) {
        reviewed = r
        val report = r.report
        page.removeAll()
        page.add(header(report))
        page.add(Box.createVerticalStrut(14))
        report.note?.let {
            page.add(text(it, 14, muted))
            page.add(Box.createVerticalStrut(14))
        }
        page.add(stats(report))
        page.add(Box.createVerticalStrut(10))
        page.add(panel(GridLayout(1, 2, 10, 0)).apply {
            add(Card("CO POSZŁO DOBRZE", mint, lines(report.good, "Brak wyraźnych plusów w tej sesji")))
            add(Card("CO POSZŁO ŹLE", coral, lines(report.bad, "Brak wyraźnych strat w tej sesji")))
            alignmentX = LEFT_ALIGNMENT
        })
        page.add(Box.createVerticalStrut(10))
        page.add(Card("NASTĘPNYM RAZEM", amber, nextSteps(report)).apply { alignmentX = LEFT_ALIGNMENT })
        if (report.laps.isNotEmpty()) {
            page.add(Box.createVerticalStrut(10))
            page.add(lapsAndCompare(r))
        }
        page.add(Box.createVerticalStrut(10))
        page.add(Card("WSKAZÓWKI COACHA", rule, cues(report)).apply { alignmentX = LEFT_ALIGNMENT })
        page.revalidate()
        page.repaint()
    }

    private fun header(report: SessionReport) = panel(BorderLayout(12, 0)).apply {
        alignmentX = LEFT_ALIGNMENT
        add(column().apply {
            add(label(report.track ?: "Sesja bez toru", 24, ink, true))
            add(Box.createVerticalStrut(4))
            add(label(listOfNotNull(report.car, SessionReports.sessionLabel(report.startUtcMillis)).joinToString(" · "), 13, muted))
        })
        add(panel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply {
            add(JButton("Eksportuj VBO").apply {
                toolTipText = "Zapisz sesję jako plik VBO do importu w BetterDriverze"
                addActionListener { onExport(report.id, report.track) }
            })
        }, BorderLayout.EAST)
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    private fun stats(report: SessionReport) = panel(GridLayout(1, 4, 10, 0)).apply {
        alignmentX = LEFT_ALIGNMENT
        fun t(s: Double?) = s?.let(SessionReports::lapTime) ?: lapTime(null)
        add(stat("NAJLEPSZE", t(report.bestLapSeconds), amber))
        add(stat("TEORETYCZNE", t(report.theoreticalBestSeconds), ink, "Suma Twoich najlepszych zakrętów i prostych z tej sesji"))
        add(stat("TYPOWE", t(report.typicalLapSeconds), ink,
            report.lapSpreadSeconds?.let { "Mediana okrążeń; rozrzut ${SessionReports.seconds(it)}" } ?: "Mediana okrążeń (od 3 okrążeń)"))
        add(stat("OKRĄŻENIA", report.laps.count { it.counts }.toString()))
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    private fun lines(items: List<String>, empty: String) = column().apply {
        if (items.isEmpty()) add(text(empty, 13, muted))
        items.forEach {
            add(text("•  $it", 13))
            add(Box.createVerticalStrut(6))
        }
    }

    private fun nextSteps(report: SessionReport) = column().apply {
        if (report.next.isEmpty()) {
            add(text("Za mało równych okrążeń, żeby wskazać zakręt. Przejedź kilka okrążeń więcej.", 13, muted))
        }
        report.next.forEach { n ->
            add(panel(BorderLayout(10, 0)).apply {
                alignmentX = LEFT_ALIGNMENT
                add(label(n.name + if (n.primary) "  ·  NAJWAŻNIEJSZE" else "", 15, if (n.primary) amber else ink, true))
                n.time?.let { add(label(it, 12, muted), BorderLayout.EAST) }
                maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
            })
            add(Box.createVerticalStrut(3))
            add(text(n.what, 13))
            add(Box.createVerticalStrut(10))
        }
    }

    private fun lapsAndCompare(r: ReviewedReport): JComponent {
        val laps = r.report.laps
        val model = DefaultListModel<ReviewLap>().apply { laps.forEach(::addElement) }
        val chart = DeltaChart()
        val title = label("", 10, muted, true)
        val list = JList(model).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            background = surface
            visibleRowCount = laps.size.coerceIn(3, 10)
            cellRenderer = LapRenderer()
            addListSelectionListener { e ->
                if (e.valueIsAdjusting) return@addListSelectionListener
                val i = selectedIndex.takeIf { it >= 0 } ?: return@addListSelectionListener
                val lap = laps[i]
                val best = laps.firstOrNull { it.fastest }
                chart.compare = r.compare(i)
                title.text = when {
                    chart.compare == null -> "OKRĄŻENIE ${lap.number}: BRAK PORÓWNANIA"
                    lap.fastest -> "NAJLEPSZE OKRĄŻENIE (${lap.number}.)"
                    else -> "OKRĄŻENIE ${lap.number}. WZGLĘDEM NAJLEPSZEGO (${best?.number}.)  ·  POWYŻEJ ZERA TRACISZ"
                }
            }
        }
        // As the phone opens Compare: the second fastest counted lap, else the first other lap.
        val pick = laps.withIndex().filter { it.value.counts && !it.value.fastest }.minByOrNull { it.value.seconds }?.index
            ?: laps.indexOfFirst { !it.fastest }.takeIf { it >= 0 } ?: 0
        list.selectedIndex = pick
        val left = Card("OKRĄŻENIA", rule, JScrollPane(list).apply {
            border = null
            preferredSize = Dimension(230, 220)
        })
        val right = Card("PORÓWNANIE OKRĄŻEŃ", rule, panel(BorderLayout(0, 6)).apply {
            add(title, BorderLayout.NORTH)
            add(chart)
        })
        return panel(BorderLayout(10, 0)).apply {
            alignmentX = LEFT_ALIGNMENT
            add(left, BorderLayout.WEST)
            add(right)
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }
    }

    private class LapRenderer : ListCellRenderer<ReviewLap> {
        private val number = label("", 13, muted, true)
        private val time = digits("", 14)
        private val change = digits("", 12, muted)
        private val row = panel(BorderLayout(10, 0)).apply {
            border = pad(5, 8)
            add(number, BorderLayout.WEST)
            add(time)
            add(change, BorderLayout.EAST)
        }

        override fun getListCellRendererComponent(
            list: JList<out ReviewLap>, value: ReviewLap, index: Int, selected: Boolean, focus: Boolean,
        ): Component {
            number.text = "${value.number}."
            number.preferredSize = Dimension(30, number.preferredSize.height)
            time.text = SessionReports.lapTime(value.seconds)
            time.foreground = when {
                value.fastest -> amber
                !value.counts -> muted
                else -> ink
            }
            change.text = when {
                value.fastest -> "najlepsze"
                !value.counts -> "nie liczy się"
                else -> delta(value.deltaSeconds)
            }
            row.isOpaque = selected
            row.background = rule
            return row
        }
    }

    private fun cues(report: SessionReport) = column().apply {
        add(label(report.cueSummary, 14, ink, true))
        add(Box.createVerticalStrut(8))
        report.cues.forEach { add(cueRow(it)) }
    }

    private fun cueRow(c: SaidCue) = panel(BorderLayout(10, 0)).apply {
        alignmentX = LEFT_ALIGNMENT
        border = pad(3, 0)
        add(label("okr. ${c.lap}", 12, muted).apply { preferredSize = Dimension(52, preferredSize.height) }, BorderLayout.WEST)
        add(text(c.text, 13))
        // Whether the cue was done, and the corner's time apart from it (FBBD-530).
        val color = when (c.improved) {
            true -> mint
            false -> coral
            null -> muted
        }
        if (c.verdict.isNotEmpty()) {
            add(label(c.verdict, 12, color, true).apply { horizontalAlignment = SwingConstants.RIGHT }, BorderLayout.EAST)
        }
        maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
    }
}
