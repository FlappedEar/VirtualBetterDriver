package com.flappedear.vbd.app

import com.flappedear.betterdriver.coach.CoachLanguage
import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.CoachStatus
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.coach.savedTrackId
import com.flappedear.vbd.coach.SessionExport
import com.flappedear.vbd.coach.SessionReports
import com.flappedear.vbd.coach.SimStore
import com.flappedear.vbd.coach.voice.JavaSoundPlayer
import com.flappedear.vbd.coach.voice.SapiRenderer
import com.flappedear.vbd.coach.imagery.MapKeyStore
import com.flappedear.vbd.iracing.account.AccountStore
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Desktop
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridLayout
import java.awt.GridBagLayout
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Insets
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.prefs.Preferences
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JFileChooser
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.KeyStroke
import javax.swing.JTable
import javax.swing.JToggleButton
import javax.swing.SpinnerNumberModel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import javax.swing.table.DefaultTableModel

/** The look of the mock-up: dark ground, amber accent. */
private object Look {
    val Ground = Color(0x0F1216)
    val Panel = Color(0x171C23)
    val Text = Color(0xE8ECF1)
    val Muted = Color(0x9AA6B4)
    val Accent = Color(0xF5A524)
    val Good = Color(0x3DDC97)

    fun card(content: JComponent, title: String? = null): JPanel = JPanel(BorderLayout(0, 10)).apply {
        background = Panel
        border = BorderFactory.createEmptyBorder(16, 18, 16, 18)
        title?.let { add(label(it, 15f, Font.BOLD), BorderLayout.NORTH) }
        add(content, BorderLayout.CENTER)
    }

    fun label(text: String, size: Float = 13f, style: Int = Font.PLAIN, color: Color = Text) = JLabel(text).apply {
        font = AppType.body(size.toInt(), style == Font.BOLD)
        foreground = color
    }
}

/** The window (FBBD-494): Jazda, Sesje and Coach, as in the mock-up. */
class MainWindow(store: SimStore) : JFrame("Virtual BetterDriver"), EngineListener {
    private val engine = Engine(store, this)

    private val connection = Look.label("● Czekam na iRacing", 13f, Font.BOLD, Look.Muted)
    private val prefs = Preferences.userNodeForPackage(MainWindow::class.java).node("window")
    private var compact = prefs.getBoolean("compact", true)
    private var pinned = prefs.getBoolean("pinned", true)
    private var fullBounds: Rectangle? = null
    private var fullState = NORMAL
    private val drive = DrivePanel(::toggleMute, ::togglePin, ::toggleLayout)
    private val sideNav: JComponent
    private val statusBar = JPanel(BorderLayout(16, 0))
    private val voiceNote = Look.label(" ", 12f, color = Look.Muted)
    private val sessions = DefaultTableModel(arrayOf("Data", "Tor", "Czas trwania", "Sesja"), 0)
    private val analysis = AnalysisPanel({ showPage("sessions") }, ::export)
    private val navButtons = mutableMapOf<String, JToggleButton>()
    private lateinit var showPage: (String) -> Unit

    /** The session the analysis shows or is working out, so a newer request wins (FBBD-506). */
    @Volatile
    private var analysing: String? = null

    /** A drive just ended: its session is analysed as soon as the list has it. */
    @Volatile
    private var analyseNewest = false

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        contentPane.background = Look.Ground

        val cards = CardLayout()
        val pages = JPanel(cards).apply {
            background = Look.Ground
            add(drive, "drive")
            add(sessionsPage(), "sessions")
            add(analysis, "analysis")
            add(coachPage(), "coach")
        }
        showPage = { key ->
            navButtons[key]?.apply { isSelected = true; requestFocusInWindow() }
            cards.show(pages, key)
        }
        sideNav = nav { cards.show(pages, it) }
        add(sideNav, BorderLayout.WEST)
        add(pages, BorderLayout.CENTER)
        statusBar.apply {
            background = Color(0x15191C)
            border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, rule), pad(4, 14))
            add(connection)
            add(voiceNote, BorderLayout.EAST)
        }
        add(statusBar, BorderLayout.SOUTH)
        applyLayout()
        rootPane.registerKeyboardAction(
            { if (compact) toggleLayout() }, KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW,
        )
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
                if (compact) rememberCompactPosition()
                // Waits for the drive under way to be saved (FBBD-500).
                engine.close()
                System.exit(0)
            }
        })
        // Errors no screen shows go to app.log (FBBD-500).
        Thread.setDefaultUncaughtExceptionHandler { t, e -> engine.log.error("uncaught in ${t.name}", e) }
        refreshSessions()
        engine.start()
    }

    private fun nav(show: (String) -> Unit): JComponent {
        val panel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = Color(0x101315)
            border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Color(0x313537)),
                BorderFactory.createEmptyBorder(18, 8, 12, 8))
            preferredSize = Dimension(88, 0)
        }
        panel.add(label("VBD", 26, signal, true).apply {
            font = AppType.race(29)
            alignmentX = CENTER_ALIGNMENT
            toolTipText = "Virtual BetterDriver"
        })
        panel.add(Box.createVerticalStrut(26))
        val group = javax.swing.ButtonGroup()
        listOf("drive" to "Jazda", "sessions" to "Sesje", "analysis" to "Analiza", "coach" to "Coach").forEachIndexed { i, (key, name) ->
            val button = object : JToggleButton(name) {
                override fun paintComponent(graphics: java.awt.Graphics) {
                    val g = graphics.create() as java.awt.Graphics2D
                    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
                    if (isSelected || model.isRollover) {
                        g.color = if (isSelected) signal else Color(0x292E30)
                        g.fillRoundRect(1, 1, width - 2, height - 2, 9, 9)
                    }
                    if (isFocusOwner) {
                        g.color = if (isSelected) Color(0x526015) else muted
                        g.drawRoundRect(4, 4, width - 9, height - 9, 6, 6)
                    }
                    g.dispose()
                    super.paintComponent(graphics)
                }
            }.apply {
                alignmentX = CENTER_ALIGNMENT
                icon = NavigationIcon(key)
                iconTextGap = 5
                horizontalTextPosition = SwingConstants.CENTER
                verticalTextPosition = SwingConstants.BOTTOM
                horizontalAlignment = SwingConstants.CENTER
                isContentAreaFilled = false
                isBorderPainted = false
                isFocusPainted = false
                isOpaque = false
                border = pad(5, 1)
                maximumSize = Dimension(Int.MAX_VALUE, 55)
                preferredSize = Dimension(70, 55)
                font = AppType.body(12, true)
                addChangeListener { foreground = if (isSelected) ground else muted }
                isSelected = i == 0
                foreground = if (isSelected) ground else muted
                addActionListener { show(key) }
            }
            group.add(button)
            navButtons[key] = button
            panel.add(button)
            panel.add(Box.createVerticalStrut(6))
        }
        return panel
    }

    private fun page(title: String, header: JComponent? = null, body: JComponent): JPanel = JPanel(BorderLayout(0, 16)).apply {
        background = Look.Ground
        border = BorderFactory.createEmptyBorder(22, 26, 22, 26)
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(Look.label(title, 30f, Font.BOLD).apply { font = AppType.heading(30) }, BorderLayout.WEST)
            header?.let { add(it, BorderLayout.EAST) }
        }, BorderLayout.NORTH)
        add(body, BorderLayout.CENTER)
    }

    private fun toggleMute() {
        engine.muted = !engine.muted
        updateControls()
    }

    private fun togglePin() {
        pinned = !pinned
        prefs.putBoolean("pinned", pinned)
        isAlwaysOnTop = pinned
        updateControls()
    }

    private fun toggleLayout() {
        if (compact) {
            rememberCompactPosition()
        } else {
            fullState = extendedState
            if (fullState == NORMAL) fullBounds = bounds
        }
        compact = !compact
        prefs.putBoolean("compact", compact)
        applyLayout()
    }

    private fun updateControls() = drive.controls(compact, pinned, engine.muted)

    private fun rememberCompactPosition() {
        if (extendedState != NORMAL) return
        prefs.putInt("x", x)
        prefs.putInt("y", y)
    }

    private fun applyLayout() {
        extendedState = NORMAL
        sideNav.isVisible = !compact
        statusBar.isVisible = !compact
        if (isAlwaysOnTopSupported) isAlwaysOnTop = compact && pinned
        minimumSize = if (compact) Dimension(386, 325) else Dimension(1000, 680)
        if (compact) {
            val x = prefs.getInt("x", Int.MIN_VALUE)
            val y = prefs.getInt("y", Int.MIN_VALUE)
            val monitors = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
            val config = monitors.map { it.defaultConfiguration }.firstOrNull { it.bounds.contains(x, y) }
                ?: graphicsConfiguration
            val screen = config.bounds
            val margins = Toolkit.getDefaultToolkit().getScreenInsets(config)
            val left = screen.x + margins.left
            val top = screen.y + margins.top
            val right = (screen.x + screen.width - margins.right - minimumSize.width).coerceAtLeast(left)
            val bottom = (screen.y + screen.height - margins.bottom - minimumSize.height).coerceAtLeast(top)
            val atSavedPosition = config.bounds.contains(x, y)
            setBounds(
                if (atSavedPosition) x.coerceIn(left, right) else (right - 16).coerceAtLeast(left),
                if (atSavedPosition) y.coerceIn(top, bottom) else (top + 16).coerceAtMost(bottom),
                minimumSize.width, minimumSize.height,
            )
        } else {
            fullBounds?.let { bounds = it } ?: run {
                size = Dimension(1180, 760)
                setLocationRelativeTo(null)
            }
            extendedState = fullState
        }
        updateControls()
        revalidate()
    }

    private fun sessionsPage(): JComponent {
        val table = JTable(sessions).apply {
            setDefaultEditor(Any::class.java, null)
            rowHeight = 38
            tableHeader.font = AppType.body(13, true)
            setShowGrid(false)
            intercellSpacing = Dimension(0, 0)
            fillsViewportHeight = true
        }
        val note = Look.label(" ", 13f, color = Look.Muted)
        fun chooseIbt(live: Boolean = false): java.io.File? {
            val start = if (live) engine.store.liveDir.path else System.getProperty("user.home") + "\\Documents\\iRacing\\telemetry"
            val chooser = JFileChooser(start).apply {
                fileFilter = if (live) {
                    FileNameExtensionFilter("iRacing (.ibt) albo jazda na żywo (.vbo)", "ibt", "vbo")
                } else {
                    FileNameExtensionFilter("iRacing telemetry (.ibt)", "ibt")
                }
            }
            return if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
        }
        val import = JButton("Importuj plik").apply {
            toolTipText = "Plik .ibt z iRacinga albo zapisana jazda na żywo (.vbo) jako sesja, bez coacha"
            addActionListener {
                val f = chooseIbt(live = true) ?: return@addActionListener
                note.text = "Importuję ${f.name}…"
                engine.replay(f.toPath(), coached = false) { t -> SwingUtilities.invokeLater { note.text = t } }
            }
        }
        val replay = JButton("Odtwórz z coachem").apply {
            toolTipText = "Plik .ibt albo zapisana jazda na żywo (.vbo) jedzie jeszcze raz w czasie rzeczywistym, a coach mówi jak na żywo. Wynik widać na ekranie Jazda."
            addActionListener {
                val f = chooseIbt(live = true) ?: return@addActionListener
                note.text = "Odtwarzam ${f.name} w czasie rzeczywistym (ekran Jazda)…"
                engine.replay(f.toPath(), coached = true) { t -> SwingUtilities.invokeLater { note.text = t } }
            }
        }
        fun selected(): Pair<String, String?>? {
            val row = table.selectedRow.takeIf { it >= 0 } ?: return null.also { note.text = "Najpierw wybierz sesję z listy" }
            val m = table.convertRowIndexToModel(row)
            return sessions.getValueAt(m, 3) as String to (sessions.getValueAt(m, 1) as String).takeIf { it != "bez toru" }
        }
        val analyse = JButton("Analiza").apply {
            putClientProperty("JButton.buttonType", "default")
            toolTipText = "Co poszło dobrze, co źle, na czym się skupić i co dały wskazówki coacha"
            addActionListener { selected()?.let { openAnalysis(it.first) } }
        }
        val exportVbo = JButton("Eksportuj VBO").apply {
            toolTipText = "Zapisz sesję jako plik VBO do importu w BetterDriverze (Sesje › Importuj)"
            addActionListener { selected()?.let { export(it.first, it.second) } }
        }
        table.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                if (e.clickCount == 2) selected()?.let { openAnalysis(it.first) }
            }
        })
        exportNote = note
        val vboFolder = JButton("Folder VBO").apply {
            toolTipText = "Każda zapisana sesja trafia tu od razu jako plik VBO: ${engine.vboDir.path}"
            addActionListener { runCatching { Desktop.getDesktop().open(engine.vboDir.apply { mkdirs() }) } }
        }
        val folder = JButton("Otwórz folder danych").apply {
            addActionListener { runCatching { Desktop.getDesktop().open(engine.store.dir.apply { mkdirs() }) } }
        }
        val buttons = JPanel(GridLayout(2, 3, 8, 6)).apply {
            isOpaque = false
            add(folder)
            add(vboFolder)
            add(replay)
            add(import)
            add(exportVbo)
            add(analyse)
        }
        val body = JPanel(BorderLayout(0, 10)).apply {
            isOpaque = false
            add(JScrollPane(table), BorderLayout.CENTER)
            add(note, BorderLayout.SOUTH)
        }
        return page("Sesje", buttons, body)
    }

    private var exportNote: JLabel? = null

    /** Opens the analysis page on session [id], worked out in the background (FBBD-506). */
    private fun openAnalysis(id: String) {
        showPage("analysis")
        analyse(id)
    }

    private fun analyse(id: String) {
        if (analysing == id) return
        analysing = id
        analysis.message("Analizuję sesję…")
        Thread {
            val made = runCatching { SessionReports.of(engine.store, id) }
            SwingUtilities.invokeLater {
                if (analysing != id) return@invokeLater
                made.onSuccess(analysis::show).onFailure {
                    engine.log.error("analysis of $id", it)
                    analysing = null
                    analysis.message("Nie udało się przeanalizować sesji: ${it.message}")
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Saves session [id] as a VBO file where the driver picks, for BetterDriver's import (FBBD-506). */
    private fun export(id: String, track: String?) {
        val docs = java.io.File(System.getProperty("user.home"), "Documents")
        val chooser = JFileChooser(docs.takeIf { it.isDirectory }).apply {
            dialogTitle = "Eksportuj sesję do VBO"
            fileFilter = FileNameExtensionFilter("Plik VBO (.vbo)", "vbo")
            selectedFile = java.io.File(currentDirectory, SessionExport.fileName(track, id))
        }
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
        val chosen = chooser.selectedFile
        val out = if (chosen.name.endsWith(".vbo", ignoreCase = true)) chosen else java.io.File(chosen.path + ".vbo")
        exportNote?.text = "Eksportuję ${out.name}…"
        Thread {
            val text = runCatching { SessionExport.vbo(engine.store, id, out) }.fold(
                onSuccess = { "Zapisano ${out.path} (${it.rows} wierszy). W BetterDriverze: Sesje › Importuj." },
                onFailure = {
                    engine.log.error("vbo export of $id", it)
                    "Nie udało się wyeksportować: ${it.message}"
                },
            )
            SwingUtilities.invokeLater {
                exportNote?.text = text
                if (exportNote?.isShowing != true) JOptionPane.showMessageDialog(this, text, "Eksport VBO", JOptionPane.PLAIN_MESSAGE)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun coachPage(): JComponent {
        val s = engine.settings
        val language = JComboBox(arrayOf("Polski", "English")).apply {
            selectedIndex = if (s.language == CoachLanguage.Polish) 0 else 1
        }
        val levels = listOf(
            Verbosity.Off to "Wyłączony",
            Verbosity.LapTimes to "Tylko czasy okrążeń",
            Verbosity.Focus to "Fokus: 3 zakręty z największą stratą + czasy",
            Verbosity.Full to "Pełny: każdy zakręt",
        )
        val verbosity = JComboBox(levels.map { it.second }.toTypedArray()).apply {
            selectedIndex = levels.indexOfFirst { it.first == s.verbosity }
        }
        val voice = JComboBox(arrayOf("Domyślny głos Windows")).apply { isEditable = false }
        val output = JComboBox(arrayOf("Domyślne wyjście Windows"))
        val delay = JSpinner(SpinnerNumberModel(s.delayMillis, 0, CoachSettings.MaxAudioDelayMillis, 50))
        val learning = JSpinner(SpinnerNumberModel(s.learningLaps, 1, CoachSettings.MaxLearningLaps, 1))
        Thread {
            val voices = runCatching { if (SapiRenderer.supported) SapiRenderer.voices() else emptyList() }.getOrDefault(emptyList())
            val outputs = runCatching { JavaSoundPlayer.outputs() }.getOrDefault(emptyList())
            SwingUtilities.invokeLater {
                voices.forEach { voice.addItem("${it.name} (${it.culture})") }
                voices.indexOfFirst { it.name == s.voice }.takeIf { it >= 0 }?.let { voice.selectedIndex = it + 1 }
                outputs.forEach { output.addItem(it) }
                outputs.indexOf(s.output).takeIf { it >= 0 }?.let { output.selectedIndex = it + 1 }
                if (voices.none { it.culture.startsWith("pl") } && SapiRenderer.supported) {
                    voiceNote.text = "Brak polskiego głosu w Windows (Ustawienia › Czas i język › Mowa)"
                }
            }
        }.apply { isDaemon = true }.start()
        val saved = Look.label(" ", 12f, color = Look.Muted)
        fun current() = AppSettings(
            language = if (language.selectedIndex == 0) CoachLanguage.Polish else CoachLanguage.English,
            verbosity = levels[verbosity.selectedIndex].first,
            voice = (voice.selectedItem as String).takeIf { voice.selectedIndex > 0 }?.substringBeforeLast(" ("),
            output = (output.selectedItem as String).takeIf { output.selectedIndex > 0 },
            delayMillis = delay.value as Int,
            learningLaps = learning.value as Int,
        )
        val save = JButton("Zapisz").apply {
            putClientProperty("JButton.buttonType", "default")
            addActionListener {
                engine.update(current())
                saved.text = "Zapisano. Działa od następnej sesji."
            }
        }
        val test = JButton("Odtwórz próbną wskazówkę").apply { addActionListener { engine.testVoice() } }

        val form = JPanel(GridBagLayout()).apply { isOpaque = false }
        val c = GridBagConstraints().apply {
            insets = Insets(6, 0, 6, 16)
            anchor = GridBagConstraints.WEST
        }
        listOf(
            "Język" to language, "Gadatliwość" to verbosity, "Głos Windows" to voice, "Wyjście audio" to output,
            "Opóźnienie audio (ms)" to delay, "Okrążenia nauki przed pierwszą wskazówką" to learning,
        ).forEachIndexed { row, (name, field) ->
            form.add(Look.label(name, 13f, color = Look.Muted), c.apply { gridx = 0; gridy = row; weightx = 0.0; fill = GridBagConstraints.NONE })
            form.add(field, c.apply { gridx = 1; weightx = 1.0; fill = GridBagConstraints.HORIZONTAL })
        }
        form.add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false
            add(save)
            add(Box.createHorizontalStrut(8))
            add(test)
            add(Box.createHorizontalStrut(12))
            add(saved)
        }, c.apply { gridx = 1; gridy = 6; insets = Insets(16, 0, 0, 0) })
        form.add(Box.createVerticalGlue(), c.apply { gridy = 7; weighty = 1.0 })
        // The iRacing account for track maps from iRacing's data API (FBBD-523, FBBD-522).
        val account = AccountPanel(
            AccountStore(java.io.File(engine.store.dir, "iracing-account.dat")), Look.Muted, Look.Good,
        )
        val column = JPanel().apply {
            isOpaque = false
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(Look.card(form, "Ustawienia"))
            add(Box.createVerticalStrut(16))
            add(Look.card(account, "Konto iRacing (mapy torów)"))
            add(Box.createVerticalStrut(16))
            // Satellite images of sim tracks for the model line's edges (FBBD-529).
            add(Look.card(MapKeyPanel(MapKeyStore(java.io.File(engine.store.dir, MapKeyStore.FileName)), Look.Muted, Look.Good), "Zdjęcia satelitarne (MapTiler)"))
        }
        return page("Coach", null, JScrollPane(column).apply {
            border = null
            isOpaque = false
            viewport.isOpaque = false
            verticalScrollBar.unitIncrement = 16
        })
    }

    private fun refreshSessions() {
        val store = engine.store
        Thread {
            val zone = ZoneId.systemDefault()
            val format = DateTimeFormatter.ofPattern("dd.MM HH:mm")
            val rows = runCatching {
                store.sessions.list().sortedByDescending { it.info.startUtcMillis }.map { s ->
                    val trackId = runCatching { store.sessions.read(s.dir, samples = false).savedTrackId() }.getOrNull()
                    val name = trackId?.let { store.tracks.get(it)?.name } ?: "bez toru"
                    arrayOf<Any>(
                        format.format(Instant.ofEpochMilli(s.info.startUtcMillis).atZone(zone)),
                        name,
                        lapTime(s.durationMicros).substringBeforeLast('.'),
                        s.id,
                    )
                }
            }.getOrDefault(emptyList())
            SwingUtilities.invokeLater {
                sessions.rowCount = 0
                rows.forEach(sessions::addRow)
                // The drive that just ended is the newest session: its analysis is ready on the Analiza page.
                if (analyseNewest) {
                    analyseNewest = false
                    rows.firstOrNull()?.let { analyse(it[3] as String) }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun ui(block: () -> Unit) = SwingUtilities.invokeLater(block)

    override fun connection(text: String, connected: Boolean) = ui {
        connection.text = "● $text"
        connection.toolTipText = text
        connection.foreground = if (connected) Look.Good else Look.Muted
        drive.connection(text)
    }

    override fun driveStarted(track: String, car: String, replay: Boolean) = ui { drive.start(track, car, replay) }

    override fun driveEnded(text: String) {
        analyseNewest = text.startsWith("Zapisano")
        ui { drive.finish(text) }
    }

    override fun lap(number: Int, lapMicros: Long, bestMicros: Long) = ui { drive.lap(lapMicros, bestMicros) }

    override fun running(lapMicros: Long?, speedKmh: Double, throttlePct: Double, brakePct: Double, gear: Int?) = ui {
        drive.running(lapMicros, speedKmh, throttlePct, brakePct, gear)
    }

    override fun cue(text: String) = ui { drive.cue(text) }

    override fun coachStatus(status: CoachStatus) = ui {
        drive.status(listOfNotNull(status.corner, status.text).joinToString(" · "), status.praise, status.dim)
    }

    override fun voiceNote(text: String) = ui { voiceNote.text = text; voiceNote.toolTipText = text }

    override fun sessionsChanged() = refreshSessions()
}

fun main(args: Array<String>) {
    val dir = args.indexOf("--data").takeIf { it >= 0 }?.let { java.io.File(args[it + 1]) } ?: SimStore.defaultDir()
    configureAppearance()
    SwingUtilities.invokeLater { MainWindow(SimStore(dir)).isVisible = true }
}
