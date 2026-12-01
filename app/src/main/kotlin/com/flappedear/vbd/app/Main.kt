package com.flappedear.vbd.app

import com.flappedear.betterdriver.coach.CoachLanguage
import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.CoachStatus
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.coach.savedTrackId
import com.flappedear.vbd.coach.SimStore
import com.flappedear.vbd.coach.voice.JavaSoundPlayer
import com.flappedear.vbd.coach.voice.SapiRenderer
import com.formdev.flatlaf.FlatDarkLaf
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Desktop
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.GridLayout
import java.awt.Insets
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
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
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JTable
import javax.swing.JToggleButton
import javax.swing.SpinnerNumberModel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.filechooser.FileNameExtensionFilter
import javax.swing.table.DefaultTableModel

/** The look of the mock-up: dark ground, amber accent. */
private object Look {
    val Ground = Color(0x0F1216)
    val Panel = Color(0x171C23)
    val Nav = Color(0x14181E)
    val Text = Color(0xE8ECF1)
    val Muted = Color(0x9AA6B4)
    val Accent = Color(0xF5A524)
    val Gain = Color(0x4EA1FF)
    val Good = Color(0x3DDC97)

    fun card(content: JComponent, title: String? = null): JPanel = JPanel(BorderLayout(0, 10)).apply {
        background = Panel
        border = BorderFactory.createEmptyBorder(16, 18, 16, 18)
        title?.let { add(label(it, 15f, Font.BOLD), BorderLayout.NORTH) }
        add(content, BorderLayout.CENTER)
    }

    fun label(text: String, size: Float = 13f, style: Int = Font.PLAIN, color: Color = Text) = JLabel(text).apply {
        font = font.deriveFont(style, size)
        foreground = color
    }

    fun mono(text: String, size: Float) = JLabel(text).apply {
        font = Font(Font.MONOSPACED, Font.BOLD, size.toInt())
        foreground = Text
    }
}

private fun time(micros: Long?): String {
    if (micros == null || micros < 0) return "–:––.–––"
    val ms = micros / 1_000
    return "%d:%02d.%03d".format(ms / 60_000, ms / 1_000 % 60, ms % 1_000)
}

/** The window (FBBD-494): Jazda, Sesje and Coach, as in the mock-up. */
class MainWindow(store: SimStore) : JFrame("Virtual BetterDriver"), EngineListener {
    private val engine = Engine(store, this)

    private val connection = Look.label("● Czekam na iRacing", 13f, Font.BOLD, Look.Muted)
    private val track = Look.label("Brak sesji", 22f, Font.BOLD)
    private val car = Look.label("", 13f, color = Look.Muted)
    private val cue = Look.label("Wskazówki pojawią się tutaj", 30f, Font.BOLD)
    private val coachLine = Look.label(" ", 14f, color = Look.Muted)
    private val lastLap = Look.mono(time(null), 30f)
    private val bestLap = Look.mono(time(null), 30f)
    private val currentLap = Look.mono(time(null), 30f)
    private val laps = Look.mono("0", 30f)
    private val inputs = Look.label(" ", 13f, color = Look.Muted)
    private val driveNote = Look.label(" ", 13f, color = Look.Muted)
    private val voiceNote = Look.label(" ", 12f, color = Look.Muted)
    private val sessions = DefaultTableModel(arrayOf("Data", "Tor", "Czas trwania", "Sesja"), 0)
    private var lapCount = 0

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(1000, 680)
        size = Dimension(1180, 760)
        setLocationRelativeTo(null)
        contentPane.background = Look.Ground

        val cards = CardLayout()
        val pages = JPanel(cards).apply {
            background = Look.Ground
            add(drivePage(), "drive")
            add(sessionsPage(), "sessions")
            add(coachPage(), "coach")
        }
        add(nav { cards.show(pages, it) }, BorderLayout.WEST)
        add(pages, BorderLayout.CENTER)
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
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
            background = Look.Nav
            border = BorderFactory.createEmptyBorder(22, 14, 18, 14)
            preferredSize = Dimension(220, 0)
        }
        panel.add(Look.label("<html>Virtual<br>BetterDriver</html>", 17f, Font.BOLD, Look.Accent))
        panel.add(Box.createVerticalStrut(24))
        val group = javax.swing.ButtonGroup()
        listOf("drive" to "Jazda", "sessions" to "Sesje", "coach" to "Coach").forEachIndexed { i, (key, name) ->
            val b = JToggleButton(name).apply {
                isSelected = i == 0
                horizontalAlignment = SwingConstants.LEFT
                maximumSize = Dimension(Int.MAX_VALUE, 42)
                font = font.deriveFont(14f)
                putClientProperty("JButton.buttonType", "borderless")
                addActionListener { show(key) }
            }
            group.add(b)
            panel.add(b)
            panel.add(Box.createVerticalStrut(4))
        }
        panel.add(Box.createVerticalGlue())
        panel.add(connection)
        panel.add(Box.createVerticalStrut(6))
        panel.add(voiceNote)
        return panel
    }

    private fun page(title: String, header: JComponent? = null, body: JComponent): JPanel = JPanel(BorderLayout(0, 16)).apply {
        background = Look.Ground
        border = BorderFactory.createEmptyBorder(22, 26, 22, 26)
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(Look.label(title, 24f, Font.BOLD), BorderLayout.WEST)
            header?.let { add(it, BorderLayout.EAST) }
        }, BorderLayout.NORTH)
        add(body, BorderLayout.CENTER)
    }

    private fun drivePage(): JComponent {
        val mute = JToggleButton("Wycisz coacha").apply {
            addActionListener {
                engine.muted = isSelected
                text = if (isSelected) "Coach wyciszony" else "Wycisz coacha"
            }
        }
        val body = JPanel(BorderLayout(0, 16)).apply { isOpaque = false }
        body.add(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(track, BorderLayout.NORTH)
            add(car, BorderLayout.SOUTH)
        }, BorderLayout.NORTH)
        val center = JPanel(GridBagLayout()).apply { isOpaque = false }
        val c = GridBagConstraints().apply {
            fill = GridBagConstraints.BOTH
            weightx = 1.0
            gridx = 0
            insets = Insets(0, 0, 16, 0)
        }
        center.add(Look.card(JPanel(BorderLayout(0, 8)).apply {
            isOpaque = false
            add(Look.label("Ostatnia wskazówka", 12f, color = Look.Muted), BorderLayout.NORTH)
            add(cue, BorderLayout.CENTER)
            add(coachLine, BorderLayout.SOUTH)
        }), c.apply { gridy = 0; weighty = 0.45 })
        val tiles = JPanel(GridLayout(1, 4, 14, 0)).apply { isOpaque = false }
        listOf("Bieżące" to currentLap, "Ostatnie" to lastLap, "Najlepsze" to bestLap, "Okrążenia" to laps).forEach { (name, value) ->
            tiles.add(Look.card(JPanel(BorderLayout(0, 6)).apply {
                isOpaque = false
                add(Look.label(name, 12f, color = Look.Muted), BorderLayout.NORTH)
                add(value, BorderLayout.CENTER)
            }))
        }
        center.add(tiles, c.apply { gridy = 1; weighty = 0.25 })
        center.add(Look.card(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(inputs, BorderLayout.WEST)
            add(driveNote, BorderLayout.EAST)
        }), c.apply { gridy = 2; weighty = 0.0; insets = Insets(0, 0, 0, 0) })
        body.add(center, BorderLayout.CENTER)
        return page("Jazda", mute, body)
    }

    private fun sessionsPage(): JComponent {
        val table = JTable(sessions).apply {
            setDefaultEditor(Any::class.java, null)
            rowHeight = 32
            fillsViewportHeight = true
        }
        val note = Look.label(" ", 13f, color = Look.Muted)
        fun chooseIbt(): java.io.File? {
            val chooser = JFileChooser(System.getProperty("user.home") + "\\Documents\\iRacing\\telemetry").apply {
                fileFilter = FileNameExtensionFilter("iRacing telemetry (.ibt)", "ibt")
            }
            return if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
        }
        val import = JButton("Importuj plik .ibt").apply {
            addActionListener {
                val f = chooseIbt() ?: return@addActionListener
                note.text = "Importuję ${f.name}…"
                engine.replay(f.toPath(), coached = false) { t -> SwingUtilities.invokeLater { note.text = t } }
            }
        }
        val replay = JButton("Odtwórz .ibt z coachem").apply {
            toolTipText = "Plik jedzie jeszcze raz w czasie rzeczywistym, a coach mówi jak na żywo. Wynik widać na ekranie Jazda."
            addActionListener {
                val f = chooseIbt() ?: return@addActionListener
                note.text = "Odtwarzam ${f.name} w czasie rzeczywistym (ekran Jazda)…"
                engine.replay(f.toPath(), coached = true) { t -> SwingUtilities.invokeLater { note.text = t } }
            }
        }
        val folder = JButton("Otwórz folder danych").apply {
            addActionListener { runCatching { Desktop.getDesktop().open(engine.store.dir.apply { mkdirs() }) } }
        }
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
            isOpaque = false
            add(folder)
            add(replay)
            add(import)
        }
        val body = JPanel(BorderLayout(0, 10)).apply {
            isOpaque = false
            add(JScrollPane(table), BorderLayout.CENTER)
            add(note, BorderLayout.SOUTH)
        }
        return page("Sesje", buttons, body)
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
        return page("Coach", null, Look.card(form, "Ustawienia"))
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
                        time(s.durationMicros).substringBeforeLast('.'),
                        s.id,
                    )
                }
            }.getOrDefault(emptyList())
            SwingUtilities.invokeLater {
                sessions.rowCount = 0
                rows.forEach(sessions::addRow)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun ui(block: () -> Unit) = SwingUtilities.invokeLater(block)

    override fun connection(text: String, connected: Boolean) = ui {
        connection.text = "<html>● $text</html>"
        connection.foreground = if (connected) Look.Good else Look.Muted
    }

    override fun driveStarted(track: String, car: String, replay: Boolean) = ui {
        this.track.text = track
        this.car.text = car + if (replay) " · odtwarzanie .ibt" else " · nagrywanie"
        lapCount = 0
        laps.text = "0"
        lastLap.text = time(null)
        bestLap.text = time(null)
        driveNote.text = "Sesja trwa"
    }

    override fun driveEnded(text: String) = ui { driveNote.text = text }

    override fun lap(number: Int, lapMicros: Long, bestMicros: Long) = ui {
        lapCount++
        laps.text = lapCount.toString()
        lastLap.text = time(lapMicros)
        bestLap.text = time(bestMicros)
        lastLap.foreground = if (lapMicros == bestMicros) Look.Gain else Look.Text
    }

    override fun running(lapMicros: Long?, speedKmh: Double, throttlePct: Double, brakePct: Double, gear: Int) = ui {
        currentLap.text = time(lapMicros)
        inputs.text = "%.0f km/h   gaz %.0f%%   hamulec %.0f%%   bieg %d".format(speedKmh, throttlePct, brakePct, gear)
    }

    override fun cue(text: String) = ui { cue.text = "<html>$text</html>" }

    override fun coachStatus(status: CoachStatus) = ui {
        coachLine.text = listOfNotNull(status.corner, status.text).joinToString(" · ").ifEmpty { " " }
        coachLine.foreground = if (status.praise) Look.Good else Look.Muted
    }

    override fun voiceNote(text: String) = ui { voiceNote.text = "<html>$text</html>" }

    override fun sessionsChanged() = refreshSessions()
}

fun main(args: Array<String>) {
    val dir = args.indexOf("--data").takeIf { it >= 0 }?.let { java.io.File(args[it + 1]) } ?: SimStore.defaultDir()
    FlatDarkLaf.setup()
    UIManager.put("Component.accentColor", Look.Accent)
    UIManager.put("Panel.background", Look.Ground)
    UIManager.put("Table.background", Look.Panel)
    UIManager.put("ToggleButton.selectedBackground", Color(0x212833))
    SwingUtilities.invokeLater { MainWindow(SimStore(dir)).isVisible = true }
}
