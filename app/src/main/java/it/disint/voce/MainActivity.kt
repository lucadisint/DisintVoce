package it.disint.voce

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.roundToInt

/** Un vocale di una condivisione multipla, con la sua trascrizione. */
private class BatchItem(val uri: Uri) {
    var text: String = ""
    var meta: String = ""
    var error: String = ""
    var durationMs: Long = 0L
    var words: List<TimedWord> = emptyList()
    var wasOnline: Boolean = false
}

class MainActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var pendingAudioUri: Uri? = null
    private var lastAudioUri: Uri? = null
    private var lastRawAudio: RawAudio? = null
    private var lastRunWasOnline: Boolean = false
    private var lastDurationLabel: String = ""

    private var activeJob: Job? = null
    private var activeSessionId: Long = 0L
    private var isBusy: Boolean = false
    private var isOfflineRunning: Boolean = false
    private var isDownloadingModel: Boolean = false
    private var currentTranscript: String = ""
    private var karaokeWords: List<TimedWord> = emptyList()
    private var lastAudioDurationMs: Long = 0L

    // Coda di più vocali condivisi insieme. batchView: 0..n-1 = singolo vocale, n = pagina "Tutti insieme"
    private val batchItems = mutableListOf<BatchItem>()
    private var batchPos: Int = 0
    private var batchView: Int = 0
    private var batchRunning: Boolean = false
    private var batchPageJob: Job? = null

    // Karaoke Mini-Player (1x / 1.5x / 2x) + Registratore Microfono in-app
    private var mediaPlayer: MediaPlayer? = null
    private var playbackFile: File? = null
    private var playbackJob: Job? = null
    private var playbackSpeed: Float = 1.0f
    private var lastHighlightedWordIdx: Int = -1

    private var mediaRecorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var isRecording: Boolean = false
    private var recordingJob: Job? = null
    private var recordingStartMs: Long = 0L

    // Studio Waveform UI views
    private lateinit var langPill: TextView
    private lateinit var waveBox: LinearLayout
    private lateinit var playBtn: TextView
    private lateinit var speedBtn: TextView
    private lateinit var waveformView: WaveformView
    private lateinit var wavePrimaryText: TextView
    private lateinit var waveSubText: TextView

    private lateinit var btnModeAuto: TextView
    private lateinit var btnModeOffline: TextView
    private lateinit var btnModeTurbo: TextView
    private lateinit var liveSwitchBtn: TextView

    private lateinit var downloadBox: LinearLayout
    private lateinit var downloadText: TextView
    private lateinit var downloadProgress: ProgressBar
    private lateinit var downloadBtn: TextView

    private lateinit var transcriptCard: LinearLayout
    private lateinit var cardMetaText: TextView
    private lateinit var cardSummaryPill: TextView
    private lateinit var cardRetryPill: TextView
    private lateinit var batchBar: LinearLayout
    private lateinit var batchPrevBtn: TextView
    private lateinit var batchLabel: TextView
    private lateinit var batchNextBtn: TextView
    private lateinit var textScroll: ScrollView
    private lateinit var transcriptView: TextView

    private lateinit var dockCopyBtn: TextView
    private lateinit var dockShareBtn: TextView
    private lateinit var dockMicBtn: TextView
    private lateinit var dockFileBtn: TextView
    private lateinit var dockClearBtn: TextView

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        handleIncomingUris(uris)
    }

    private val micPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startVoiceRecording()
        else Toast.makeText(this, "Serve il permesso Microfono per registrare", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#0F172A"), Color.parseColor("#090D16"))
            )
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Main padded vertical container
        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(dp(16), dp(36), dp(16), dp(16))
        }

        // 1) HEADER: DISINT VOCE + pillola lingua (IT / AUTO)
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        val brandSp = SpannableString("DISINT VOCE").apply {
            setSpan(ForegroundColorSpan(Color.WHITE), 0, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(Color.parseColor("#38BDF8")), 7, 11, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val brandView = TextView(this).apply {
            text = brandSp
            textSize = 21f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            letterSpacing = 0.04f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(brandView)

        val privacyPill = TextView(this).apply {
            text = "🔒 Privacy"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#93C5FD"))
            background = pillBg("#162033", "#293852", 10)
            setPadding(dp(9), dp(6), dp(9), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) }
            setOnClickListener { showPrivacyDialog(pendingOnlineAction = null) }
        }
        headerRow.addView(privacyPill)

        langPill = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#CBD5E1"))
            background = pillBg("#162033", "#293852", 10)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener {
                val next = if (ModelManager.getLanguage(this@MainActivity) == "it") "auto" else "it"
                ModelManager.setLanguage(this@MainActivity, next)
                refreshStudioChrome()
                val msg = if (next == "it") "Lingua impostata: Italiano" else "Lingua impostata: Automatica"
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }
        headerRow.addView(langPill)
        mainCol.addView(headerRow)

        // 2) STUDIO WAVEFORM STRIP (#060A12 + mini-player Karaoke ▶/⏸ + onda 60fps + 1×/1.5×/2× + readout)
        waveBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#060A12", "#263B59", 18)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        playBtn = TextView(this).apply {
            text = "▶"
            gravity = Gravity.CENTER
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#090D16"))
            background = pillBg("#FBBF24", "#FBBF24", 18)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                rightMargin = dp(8)
            }
            setOnClickListener { togglePlayback() }
        }
        waveBox.addView(playBtn)

        waveformView = WaveformView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                rightMargin = dp(8)
            }
            onSeekFraction = { frac -> seekPlaybackToFraction(frac) }
        }
        waveBox.addView(waveformView)

        speedBtn = TextView(this).apply {
            text = "1×"
            gravity = Gravity.CENTER
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#FBBF24"))
            background = pillBg("#162033", "#334155", 10)
            setPadding(dp(7), dp(5), dp(7), dp(5))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
            setOnClickListener { cyclePlaybackSpeed() }
        }
        waveBox.addView(speedBtn)

        val waveReadoutCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            minimumWidth = dp(56)
        }
        wavePrimaryText = TextView(this).apply {
            text = "READY"
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#38BDF8"))
            gravity = Gravity.END
        }
        waveSubText = TextView(this).apply {
            text = "181 MB"
            textSize = 11f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.END
        }
        waveReadoutCol.addView(wavePrimaryText)
        waveReadoutCol.addView(waveSubText)
        waveBox.addView(waveReadoutCol)
        mainCol.addView(waveBox)

        // 3) MODE TOGGLE: ✨ Auto (≤10s/3s) | 🔒 Offline | ⚡ Online
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        btnModeAuto = TextView(this).apply {
            text = "✨ Auto"
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(11), dp(8), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(4)
            }
            setOnClickListener {
                if (isDownloadingModel) return@setOnClickListener
                ModelManager.setEngineMode(this@MainActivity, EngineMode.AUTO)
                refreshStudioChrome()
                if (ModelManager.isModelReady(this@MainActivity)) prewarmOfflineModel()
                Toast.makeText(this@MainActivity, "Auto: ≤10s offline (max 3s), poi Online Turbo", Toast.LENGTH_SHORT).show()
            }
        }
        btnModeOffline = TextView(this).apply {
            text = "🔒 Offline"
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(11), dp(8), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(3)
                rightMargin = dp(3)
            }
            setOnClickListener {
                if (isDownloadingModel) return@setOnClickListener
                if (isBusy && !isOfflineRunning && lastAudioUri != null) {
                    switchToOfflineLive()
                    return@setOnClickListener
                }
                ModelManager.setEngineMode(this@MainActivity, EngineMode.OFFLINE)
                refreshStudioChrome()
                if (ModelManager.isModelReady(this@MainActivity)) {
                    prewarmOfflineModel()
                }
            }
        }
        btnModeTurbo = TextView(this).apply {
            text = "⚡ Online"
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(11), dp(8), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(4)
            }
            setOnClickListener {
                if (isDownloadingModel) return@setOnClickListener
                if (isBusy && isOfflineRunning && (lastRawAudio != null || lastAudioUri != null)) {
                    switchToOnlineLive(keepMode = false)
                    return@setOnClickListener
                }
                ModelManager.setEngineMode(this@MainActivity, EngineMode.ONLINE)
                refreshStudioChrome()
            }
        }
        modeRow.addView(btnModeAuto)
        modeRow.addView(btnModeOffline)
        modeRow.addView(btnModeTurbo)
        mainCol.addView(modeRow)

        // 4) LIVE SWITCH BUTTON (visibile SOLO mentre gira Offline per saltare istantaneamente a Online Turbo!)
        liveSwitchBtn = TextView(this).apply {
            text = "⚡ PASSA ORA A ONLINE TURBO (~2s)"
            gravity = Gravity.CENTER
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#0284C7"), Color.parseColor("#38BDF8"))
            ).apply { cornerRadius = dp(14).toFloat() }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            setOnClickListener { switchToOnlineLive() }
        }
        mainCol.addView(liveSwitchBtn)

        // 5) OFFLINE MODEL DOWNLOAD STRIP (visibile solo se il modello 181 MB non è ancora scaricato)
        downloadBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg("#141F35", "#334155", 14)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        downloadText = TextView(this).apply {
            text = "Motore Offline Alta qualità (181 MB) non ancora scaricato"
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 0, 0, dp(6))
        }
        downloadProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply {
                bottomMargin = dp(6)
            }
        }
        downloadBtn = TextView(this).apply {
            text = "⬇ Scarica motore Offline (181 MB · solo la 1ª volta)"
            gravity = Gravity.CENTER
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#052E16"))
            background = pillBg("#34D399", "#34D399", 10)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            setOnClickListener { startModelDownload() }
        }
        downloadBox.addView(downloadText)
        downloadBox.addView(downloadProgress)
        downloadBox.addView(downloadBtn)
        mainCol.addView(downloadBox)

        // 6) HERO TRANSCRIPT CARD (riempie tutto lo spazio centrale con testo grande e scorrevole!)
        transcriptCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg("#111827", "#1F334D", 20)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { bottomMargin = dp(12) }
        }

        val cardTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        cardMetaText = TextView(this).apply {
            text = "IN ATTESA DI UN VOCALE"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        cardSummaryPill = TextView(this).apply {
            text = "📝 Riassumi"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FBBF24"))
            background = pillBg("#261E0A", "#FBBF24", 10)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) }
            setOnClickListener { runSummarizeTranscript() }
        }
        cardRetryPill = TextView(this).apply {
            text = "⚡ Rifai Turbo"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
            background = pillBg("#0C2438", "#38BDF8", 10)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            visibility = View.GONE
            setOnClickListener {
                if (lastRunWasOnline) switchToOfflineLive() else switchToOnlineLive()
            }
        }
        cardTopRow.addView(cardMetaText)
        cardTopRow.addView(cardSummaryPill)
        cardTopRow.addView(cardRetryPill)
        transcriptCard.addView(cardTopRow)

        // Barra ◀ Vocale 2 di 5 ▶ (visibile solo con più vocali condivisi insieme)
        batchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#0B1220", "#24344D", 12)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        fun batchArrow(symbol: String, description: String, step: Int) = TextView(this).apply {
            text = symbol
            contentDescription = description
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener { showBatchPage(batchView + step) }
        }
        batchPrevBtn = batchArrow("◀", "Vocale precedente", -1)
        batchNextBtn = batchArrow("▶", "Vocale successivo", 1)
        batchLabel = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E2E8F0"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        batchBar.addView(batchPrevBtn)
        batchBar.addView(batchLabel)
        batchBar.addView(batchNextBtn)
        transcriptCard.addView(batchBar)

        textScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isFillViewport = true
        }
        transcriptView = TextView(this).apply {
            textSize = 17f
            setLineSpacing(dp(5).toFloat(), 1.0f)
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextIsSelectable(true)
        }
        textScroll.addView(transcriptView)
        transcriptCard.addView(textScroll)
        mainCol.addView(transcriptCard)

        // 7) FLOATING ACTION DOCK (#060A12: Copia | Condividi | Microfono | File | Cancella)
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#060A12", "#1E293B", 18)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        dockCopyBtn = TextView(this).apply {
            text = "📋 Copia"
            gravity = Gravity.CENTER
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(12), dp(8), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f).apply {
                rightMargin = dp(5)
            }
            setOnClickListener { copyTranscript() }
        }
        dockShareBtn = TextView(this).apply {
            text = "↗"
            gravity = Gravity.CENTER
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
            background = pillBg("#132238", "#2B466B", 12)
            setPadding(dp(13), dp(10), dp(13), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(5)
            }
            setOnClickListener { shareTranscript(currentTranscript) }
        }
        dockMicBtn = TextView(this).apply {
            text = "🎙"
            gravity = Gravity.CENTER
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FCA5A5"))
            background = pillBg("#2B1319", "#5C2230", 12)
            setPadding(dp(13), dp(10), dp(13), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(5)
            }
            setOnClickListener { toggleVoiceRecording() }
        }
        dockFileBtn = TextView(this).apply {
            text = "📂"
            gravity = Gravity.CENTER
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E2E8F0"))
            background = pillBg("#1E293B", "#2B3B54", 12)
            setPadding(dp(13), dp(10), dp(13), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(5)
            }
            setOnClickListener {
                if (isRecording) stopVoiceRecording(transcribeAfter = false)
                pickAudioLauncher.launch(arrayOf("audio/*", "application/ogg", "*/*"))
            }
        }
        dockClearBtn = TextView(this).apply {
            text = "🗑"
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(Color.parseColor("#F87171"))
            background = pillBg("#1E293B", "#3B2229", 12)
            setPadding(dp(13), dp(10), dp(13), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { wipeTranscript() }
        }
        dock.addView(dockCopyBtn)
        dock.addView(dockShareBtn)
        dock.addView(dockMicBtn)
        dock.addView(dockFileBtn)
        dock.addView(dockClearBtn)
        mainCol.addView(dock)

        root.addView(mainCol)
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            mainCol.setPadding(dp(16), sys.top + dp(12), dp(16), sys.bottom + dp(14))
            insets
        }

        restoreLastTranscript()
        refreshStudioChrome()
        if (ModelManager.getEngineMode(this) != EngineMode.ONLINE && ModelManager.isModelReady(this)) {
            prewarmOfflineModel()
        }
        handleIncomingUris(extractSharedAudio(intent))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingUris(extractSharedAudio(intent))
    }

    private fun prewarmOfflineModel() {
        val path = ModelManager.modelFile(this).absolutePath
        if (WhisperEngine.isLoaded(path)) return
        scope.launch(Dispatchers.Default) {
            try {
                WhisperEngine.ensureLoaded(path)
            } catch (_: Exception) {}
        }
    }

    private fun restoreLastTranscript() {
        val (savedText, savedMeta, savedDur) = ModelManager.getLastTranscript(this)
        if (savedText.isNotBlank()) {
            currentTranscript = savedText
            lastDurationLabel = savedDur
            transcriptView.text = savedText
            transcriptView.setTextColor(Color.parseColor("#F1F5F9"))
            cardMetaText.text = savedMeta.ifBlank { "ULTIMA TRASCRIZIONE" }
            wavePrimaryText.text = "PRONTO"
            waveSubText.text = savedDur.ifBlank { "ZDR" }
            waveformView.setMode(WaveformView.State.RESULT, ModelManager.isOnlineTurbo(this))
        } else {
            showIdlePlaceholder()
        }
        cardRetryPill.visibility = View.GONE
    }

    private fun showIdlePlaceholder() {
        val mode = ModelManager.getEngineMode(this)
        currentTranscript = ""
        lastDurationLabel = ""
        cardMetaText.text = "IN ATTESA DI UN VOCALE"
        transcriptView.setTextColor(Color.parseColor("#94A3B8"))
        transcriptView.text =
            "Condividi uno o più messaggi vocali da WhatsApp verso Disint Voce, oppure tocca 📂 qui sotto.\n\n• ✨ Auto: fino a 10s sul telefono; da 11s (o >3s) usa Online Turbo (ZDR)\n• 🔒 Offline: 100% sullo smartphone (181 MB · zero invii di rete)\n• ⚡ Online: HTTPS cifrato → disint.it → GroqCloud (audio e testi non conservati)\n\nTocca 🔒 Privacy in alto per informativa completa GDPR e scelta consenso."
        wavePrimaryText.text = "READY"
        waveSubText.text = when (mode) {
            EngineMode.AUTO -> "AUTO ≤10s"
            EngineMode.ONLINE -> "ZDR"
            EngineMode.OFFLINE -> "181 MB"
        }
        waveformView.setMode(WaveformView.State.IDLE, mode != EngineMode.OFFLINE)
    }

    private fun refreshStudioChrome() {
        updateBatchBar()
        val mode = ModelManager.getEngineMode(this)
        val offlineReady = ModelManager.isModelReady(this)
        val lang = ModelManager.getLanguage(this).uppercase()

        langPill.text = "$lang · ${if (offlineReady) "181 MB ✓" else "181 MB"}"

        fun styleBtn(btn: TextView, active: Boolean, activeText: String, activeBg: String, activeStroke: String) {
            if (active) {
                btn.setTextColor(Color.parseColor(activeText))
                btn.background = pillBg(activeBg, activeStroke, 13, strokeDp = 2)
            } else {
                btn.setTextColor(Color.parseColor("#94A3B8"))
                btn.background = pillBg("#111827", "#1F2937", 13, strokeDp = 1)
            }
        }
        styleBtn(btnModeAuto, mode == EngineMode.AUTO, "#C084FC", "#21153A", "#A855F7")
        styleBtn(btnModeOffline, mode == EngineMode.OFFLINE, "#34D399", "#0A2922", "#34D399")
        styleBtn(btnModeTurbo, mode == EngineMode.ONLINE, "#38BDF8", "#0D263B", "#38BDF8")

        val isCyan = (mode == EngineMode.ONLINE) || (isBusy && !isOfflineRunning)
        val isPurple = (mode == EngineMode.AUTO && !isBusy)
        val accentHex = when {
            isPurple -> "#A855F7"
            isCyan -> "#38BDF8"
            else -> "#34D399"
        }
        val borderSoftHex = when {
            isPurple -> "#3B2667"
            isCyan -> "#1F4463"
            else -> "#174A3C"
        }
        waveBox.background = pillBg("#060A12", borderSoftHex, 18)
        transcriptCard.background = pillBg("#111827", borderSoftHex, 20)
        wavePrimaryText.setTextColor(Color.parseColor(accentHex))

        // Download strip solo se Offline o Auto e il modello 181 MB non è ancora scaricato
        downloadBox.visibility = if ((mode != EngineMode.ONLINE && !offlineReady) || isDownloadingModel) View.VISIBLE else View.GONE
        if (!isDownloadingModel && !offlineReady) {
            downloadProgress.visibility = View.GONE
            downloadBtn.visibility = View.VISIBLE
            downloadText.text = if (mode == EngineMode.AUTO) {
                "Scarica il modello 181 MB (1 sola volta) per trascrivere i vocali ≤10s gratis in locale. Nel frattempo Auto usa ⚡ Online."
            } else {
                "Modello Offline Alta qualità (181 MB) da scaricare 1 sola volta (oppure usa ⚡ Online subito)."
            }
        }

        val hasText = currentTranscript.isNotBlank() && !isBusy && !isRecording
        if (hasText) {
            dockCopyBtn.setTextColor(if (isCyan) Color.parseColor("#082F49") else if (isPurple) Color.WHITE else Color.parseColor("#052E16"))
            dockCopyBtn.background = pillBg(accentHex, accentHex, 12)
            dockShareBtn.alpha = 1f
        } else {
            dockCopyBtn.setTextColor(Color.parseColor("#64748B"))
            dockCopyBtn.background = pillBg("#131B2B", "#1E293B", 12)
            dockShareBtn.alpha = 0.45f
        }
        cardSummaryPill.visibility = if (hasText && currentTranscript.length >= 40) View.VISIBLE else View.GONE

        if (isRecording) {
            dockMicBtn.text = "⏹"
            dockMicBtn.setTextColor(Color.WHITE)
            dockMicBtn.background = pillBg("#DC2626", "#F87171", 12)
        } else {
            dockMicBtn.text = "🎙"
            dockMicBtn.setTextColor(Color.parseColor("#FCA5A5"))
            dockMicBtn.background = pillBg("#2B1319", "#5C2230", 12)
        }

        val canPlay = hasText && playbackFile?.exists() == true
        playBtn.visibility = if (canPlay) View.VISIBLE else View.GONE
        speedBtn.visibility = if (canPlay) View.VISIBLE else View.GONE
        waveformView.seekEnabled = canPlay
        if (!canPlay) {
            waveformView.playbackProgress = -1f
        }

        if (!isBusy && !isRecording) {
            val state = if (currentTranscript.isNotBlank()) WaveformView.State.RESULT else WaveformView.State.IDLE
            waveformView.setMode(state, mode != EngineMode.OFFLINE)
            if (currentTranscript.isBlank()) {
                waveSubText.text = when (mode) {
                    EngineMode.AUTO -> "AUTO ≤10s"
                    EngineMode.ONLINE -> "ZDR"
                    EngineMode.OFFLINE -> "181 MB"
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSharedAudio(intent: Intent?): List<Uri> {
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        return when (intent?.action) {
            Intent.ACTION_SEND -> {
                val uri: Uri? = if (modern) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                listOfNotNull(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris: List<Uri?>? = if (modern) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                }
                uris.orEmpty().filterNotNull()
            }
            else -> emptyList()
        }
    }

    // === PIÙ VOCALI INSIEME ===
    /** Nuovi audio scelti dall'utente (condivisione, file o microfono): sostituiscono l'eventuale coda precedente. */
    private fun handleIncomingUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        var accepted = uris
        if (uris.size > 1) {
            accepted = uris.filter { isAudioOrUnknown(it) }
            if (accepted.isEmpty()) {
                Toast.makeText(this, "Nessun file audio tra quelli scelti", Toast.LENGTH_LONG).show()
                return
            }
            val skipped = uris.size - accepted.size
            if (accepted.size > MAX_BATCH) {
                Toast.makeText(this, "Trascrivo i primi $MAX_BATCH vocali su ${accepted.size}", Toast.LENGTH_LONG).show()
                accepted = accepted.take(MAX_BATCH)
            } else if (skipped > 0) {
                Toast.makeText(this, "File non audio ignorati: $skipped", Toast.LENGTH_LONG).show()
            }
        }

        clearBatch()
        if (accepted.size > 1) {
            accepted.forEach { batchItems.add(BatchItem(it)) }
            batchRunning = true
            transcriptCard.keepScreenOn = true
        }
        handleAudioUri(accepted.first())
    }

    private fun isAudioOrUnknown(uri: Uri): Boolean {
        val mime = try { contentResolver.getType(uri)?.lowercase() } catch (_: Exception) { null }
        return mime == null || mime.startsWith("audio/") || mime == "application/ogg" || mime == "application/octet-stream"
    }

    private fun clearBatch() {
        batchItems.clear()
        batchPos = 0
        batchView = 0
        batchRunning = false
        transcriptCard.keepScreenOn = false
        updateBatchBar()
    }

    /** Chiamata alla fine di ogni trascrizione: [error] è null se è riuscita. */
    private fun onTranscriptionFinished(sessionId: Long, error: String?) {
        val item = batchItems.getOrNull(if (batchRunning) batchPos else batchView) ?: return
        if (item.uri != lastAudioUri) return
        if (error == null) {
            item.text = currentTranscript
            item.meta = cardMetaText.text.toString()
            item.error = ""
            item.durationMs = lastAudioDurationMs
            item.words = karaokeWords
            item.wasOnline = lastRunWasOnline
        } else if (item.text.isBlank()) {
            item.error = error
        }

        if (!batchRunning) {
            // Un singolo vocale della coda è stato rifatto: aggiorna il testo complessivo salvato
            saveBatchTranscript()
            return
        }
        scope.launch {
            if (!batchRunning || activeSessionId != sessionId) return@launch
            if (batchPos < batchItems.lastIndex) {
                batchPos++
                handleAudioUri(batchItems[batchPos].uri)
            } else {
                batchRunning = false
                transcriptCard.keepScreenOn = false
                saveBatchTranscript()
                showBatchPage(batchItems.size)
            }
        }
    }

    private fun batchCombinedText(): String = batchItems.withIndex().joinToString("\n\n") { (i, item) ->
        val dur = if (item.durationMs > 0L) " · ${formatAudioDuration((item.durationMs / 1000.0).roundToInt().coerceAtLeast(1))}" else ""
        "Vocale ${i + 1}$dur\n" + item.text.ifBlank { "(Non trascritto: ${item.error.ifBlank { "errore" }})" }
    }

    private fun batchMeta(): String {
        val done = batchItems.count { it.text.isNotBlank() }
        return if (done == batchItems.size) "✓ $done VOCALI TRASCRITTI" else "⚠ TRASCRITTI $done VOCALI SU ${batchItems.size}"
    }

    private fun saveBatchTranscript() {
        if (batchItems.none { it.text.isNotBlank() }) return
        ModelManager.saveLastTranscript(this, batchCombinedText(), batchMeta(), "${batchItems.size} vocali")
    }

    private fun showBatchPage(index: Int) {
        if (batchRunning || isBusy || isRecording || isDownloadingModel) return
        if (batchItems.size < 2 || index !in 0..batchItems.size) return
        stopPlayback()
        clearPlaybackFile()
        lastRawAudio?.wipe()
        lastRawAudio = null
        batchView = index
        transcriptView.setTextColor(Color.parseColor("#F1F5F9"))

        val item = batchItems.getOrNull(index)
        if (item == null) {
            // Pagina "Tutti insieme": Copia, Condividi e Riassumi lavorano sul testo completo
            lastAudioUri = null
            karaokeWords = emptyList()
            lastAudioDurationMs = 0L
            val anyText = batchItems.any { it.text.isNotBlank() }
            currentTranscript = if (anyText) batchCombinedText() else ""
            transcriptView.text = batchCombinedText()
            cardMetaText.text = batchMeta()
            wavePrimaryText.text = "${batchItems.size}"
            waveSubText.text = "VOCALI"
        } else {
            lastAudioUri = item.uri
            lastRunWasOnline = item.wasOnline
            karaokeWords = item.words
            lastAudioDurationMs = item.durationMs
            currentTranscript = item.text
            if (item.text.isBlank()) {
                transcriptView.setTextColor(Color.parseColor("#FCA5A5"))
                transcriptView.text = "Non trascritto: ${item.error.ifBlank { "errore" }}"
                cardMetaText.text = "ERRORE TRASCRIZIONE"
                wavePrimaryText.text = "ERR"
            } else {
                transcriptView.text = item.text
                cardMetaText.text = item.meta
                wavePrimaryText.text = "PRONTO"
                // L'audio viene riletto solo per il vocale aperto: in cache resta sempre una sola copia
                val previous = batchPageJob
                batchPageJob = scope.launch {
                    previous?.join()
                    if (batchItems.getOrNull(batchView) !== item || isBusy) return@launch
                    preparePlaybackFile(null, item.uri)
                    if (batchItems.getOrNull(batchView) !== item) {
                        clearPlaybackFile()
                    } else if (!isBusy) {
                        refreshStudioChrome()
                    }
                }
            }
        }
        updateRetryPill()
        refreshStudioChrome()
        if (item != null && item.durationMs > 0L) {
            waveSubText.text = formatAudioDuration((item.durationMs / 1000.0).roundToInt().coerceAtLeast(1))
        }
        textScroll.scrollTo(0, 0)
    }

    private fun updateBatchBar() {
        val n = batchItems.size
        batchBar.visibility = if (n > 1) View.VISIBLE else View.GONE
        if (n < 2) return
        batchLabel.text = when {
            batchRunning -> "Vocale ${batchPos + 1} di $n in corso…"
            batchView == n -> "Tutti insieme ($n)"
            else -> "Vocale ${batchView + 1} di $n"
        }
        val free = !batchRunning && !isBusy && !isRecording
        batchPrevBtn.isEnabled = free && batchView > 0
        batchNextBtn.isEnabled = free && batchView < n
        batchPrevBtn.alpha = if (batchPrevBtn.isEnabled) 1f else 0.3f
        batchNextBtn.alpha = if (batchNextBtn.isEnabled) 1f else 0.3f
    }

    private fun startModelDownload(thenTranscribeUri: Uri? = null) {
        if (isDownloadingModel) return
        val spec = ModelManager.OFFLINE_MODEL
        isDownloadingModel = true
        isBusy = true
        liveSwitchBtn.visibility = View.GONE
        downloadBox.visibility = View.VISIBLE
        downloadBtn.visibility = View.GONE
        downloadProgress.visibility = View.VISIBLE
        downloadProgress.progress = 0
        downloadText.text = "Scaricamento motore Offline Alta qualità (${spec.sizeLabel})…"
        waveformView.setMode(WaveformView.State.ACTIVE, isOnlineTurbo = false)
        wavePrimaryText.text = "0%"
        waveSubText.text = "181 MB"

        scope.launch {
            try {
                ModelManager.downloadModel(this@MainActivity, spec) { pct, doneMb, totMb ->
                    runOnUiThread {
                        downloadProgress.progress = pct
                        downloadText.text = "Download modello Alta qualità: $pct% ($doneMb / $totMb MB)"
                        wavePrimaryText.text = "$pct%"
                    }
                }
                isDownloadingModel = false
                isBusy = false
                refreshStudioChrome()
                Toast.makeText(this@MainActivity, "Motore Offline 181 MB pronto!", Toast.LENGTH_SHORT).show()
                // Se durante il download è arrivato un altro vocale, vince il più recente
                val uriToRun = pendingAudioUri ?: thenTranscribeUri
                if (uriToRun != null) {
                    pendingAudioUri = null
                    handleAudioUri(uriToRun)
                } else {
                    prewarmOfflineModel()
                }
            } catch (e: Exception) {
                isDownloadingModel = false
                isBusy = false
                downloadProgress.visibility = View.GONE
                downloadBtn.visibility = View.VISIBLE
                downloadText.text = "Errore download: ${e.message}"
                refreshStudioChrome()
            }
        }
    }

    private fun probeAudioDurationSec(uri: Uri): Int? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(this, uri)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            if (durMs != null && durMs > 0L) (durMs / 1000.0).roundToInt().coerceAtLeast(1) else null
        } catch (_: Exception) {
            null
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun switchToOnlineLive(keepMode: Boolean = true, reasonNote: String = "") {
        val raw = lastRawAudio
        val uri = lastAudioUri
        if (raw == null && uri == null) {
            if (!keepMode) ModelManager.setEngineMode(this, EngineMode.ONLINE)
            refreshStudioChrome()
            return
        }
        WhisperEngine.requestAbort()
        activeJob?.cancel()
        activeJob = null
        isOfflineRunning = false

        if (!keepMode) ModelManager.setEngineMode(this, EngineMode.ONLINE)
        refreshStudioChrome()

        val sid = ++activeSessionId
        val lang = ModelManager.getLanguage(this)
        runOnlineTranscription(sid, uri, raw, lang, reasonNote)
    }

    private fun switchToOfflineLive(keepMode: Boolean = false) {
        val uri = lastAudioUri
        if (uri == null) {
            if (!keepMode) ModelManager.setEngineMode(this, EngineMode.OFFLINE)
            refreshStudioChrome()
            return
        }
        if (!ModelManager.isModelReady(this)) {
            if (!keepMode) ModelManager.setEngineMode(this, EngineMode.OFFLINE)
            refreshStudioChrome()
            pendingAudioUri = uri
            startModelDownload(uri)
            return
        }
        activeJob?.cancel()
        activeJob = null

        if (!keepMode) ModelManager.setEngineMode(this, EngineMode.OFFLINE)
        refreshStudioChrome()

        val sid = ++activeSessionId
        val lang = ModelManager.getLanguage(this)
        runOfflineTranscription(sid, uri, lang, autoTimeoutMs = 0L)
    }

    private fun handleAudioUri(uri: Uri) {
        if (isDownloadingModel) {
            pendingAudioUri = uri
            Toast.makeText(this, "Attendi il completamento del download (181 MB)…", Toast.LENGTH_SHORT).show()
            return
        }

        pendingAudioUri = null
        stopPlayback()
        if (isRecording) stopVoiceRecording(transcribeAfter = false)
        if (isBusy) {
            WhisperEngine.requestAbort()
            activeJob?.cancel()
            activeJob = null
            isOfflineRunning = false
        }

        lastRawAudio?.wipe()
        lastRawAudio = null
        lastAudioUri = uri
        karaokeWords = emptyList()
        lastAudioDurationMs = 0L
        clearPlaybackFile()

        val mode = ModelManager.getEngineMode(this)
        val lang = ModelManager.getLanguage(this)
        val offlineReady = ModelManager.isModelReady(this)

        if (mode == EngineMode.OFFLINE && !offlineReady) {
            pendingAudioUri = uri
            Toast.makeText(this, "Scarico motore Offline 181 MB (o tocca ⚡ Online)", Toast.LENGTH_LONG).show()
            startModelDownload(uri)
            return
        }

        val sid = ++activeSessionId
        when (mode) {
            EngineMode.ONLINE -> runOnlineTranscription(sid, uri, null, lang)
            EngineMode.OFFLINE -> runOfflineTranscription(sid, uri, lang, autoTimeoutMs = 0L)
            EngineMode.AUTO -> {
                if (!offlineReady) {
                    runOnlineTranscription(sid, uri, null, lang, reasonNote = "AUTO · ")
                } else {
                    val probedSec = probeAudioDurationSec(uri)
                    if (probedSec != null && probedSec > 10) {
                        runOnlineTranscription(sid, uri, null, lang, reasonNote = "AUTO ${formatAudioDuration(probedSec)} · ")
                    } else {
                        // ≤10s (o durata non nota): prova subito in locale con paracadute automatico a 3,0s!
                        runOfflineTranscription(sid, uri, lang, autoTimeoutMs = 3000L, autoMaxLocalSec = 10)
                    }
                }
            }
        }
    }

    private fun runOnlineTranscription(
        sessionId: Long,
        uri: Uri?,
        cachedRaw: RawAudio?,
        lang: String,
        reasonNote: String = ""
    ) {
        if (!ModelManager.hasOnlineConsent(this)) {
            isBusy = false
            isOfflineRunning = false
            liveSwitchBtn.visibility = View.GONE
            refreshStudioChrome()
            showPrivacyDialog(
                pendingOnlineAction = {
                    val nextSid = ++activeSessionId
                    runOnlineTranscription(nextSid, uri, cachedRaw, lang, reasonNote)
                },
                fallbackOfflineUri = uri
            )
            return
        }
        isBusy = true
        isOfflineRunning = false
        currentTranscript = ""
        cardRetryPill.visibility = View.GONE
        liveSwitchBtn.visibility = View.GONE
        refreshStudioChrome()

        waveformView.setMode(WaveformView.State.ACTIVE, isOnlineTurbo = true)
        wavePrimaryText.text = "⚡"
        waveSubText.text = "ZDR"
        cardMetaText.text = "⚡ ${reasonNote}INVIO CIFRATO ONLINE TURBO…"
        transcriptView.setTextColor(Color.parseColor("#94A3B8"))
        transcriptView.text = "Trascrizione rapida in corso (whisper-large-v3 · audio e testo non conservati online)…"

        activeJob = scope.launch {
            val t0 = System.currentTimeMillis()
            try {
                val raw = cachedRaw ?: run {
                    val u = uri ?: throw IllegalStateException("File audio non disponibile")
                    OnlineTranscriber.readRawAudio(this@MainActivity, u).also {
                        if (activeSessionId == sessionId) lastRawAudio = it
                    }
                }
                val res = OnlineTranscriber.transcribeRaw(raw, lang)
                if (activeSessionId != sessionId) return@launch

                val elapsed = (System.currentTimeMillis() - t0) / 1000.0
                currentTranscript = res.text.ifBlank { "(Nessun parlato rilevato nell'audio)" }
                lastRunWasOnline = true
                lastDurationLabel = "${res.kbUploaded} KB"
                val meta = String.format("⚡ %sONLINE TURBO · %.1fs · ZDR", reasonNote, elapsed)

                preparePlaybackFile(raw, uri)
                val durMs = res.durationMs.takeIf { it > 0L }
                    ?: probePlaybackFileDurationMs()
                    ?: ((probeAudioDurationSec(uri ?: Uri.EMPTY) ?: 5) * 1000L)
                lastAudioDurationMs = durMs
                karaokeWords = KaraokeTimeline.fromWords(currentTranscript, res.words, durMs)
                lastHighlightedWordIdx = -1

                transcriptView.setTextColor(Color.parseColor("#F1F5F9"))
                transcriptView.text = currentTranscript
                cardMetaText.text = meta
                wavePrimaryText.text = String.format("%.1fs", elapsed)
                waveSubText.text = if (durMs > 0L) formatAudioDuration((durMs / 1000.0).roundToInt().coerceAtLeast(1)) else "ZDR"
                isBusy = false
                updateRetryPill()
                refreshStudioChrome()
                ModelManager.saveLastTranscript(this@MainActivity, currentTranscript, meta, lastDurationLabel)
                onTranscriptionFinished(sessionId, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeSessionId != sessionId) return@launch
                if (uri != null && ModelManager.isModelReady(this@MainActivity)) {
                    cardMetaText.text = "ONLINE NON DISPONIBILE → PASSO A OFFLINE…"
                    isBusy = false
                    val nextSid = ++activeSessionId
                    runOfflineTranscription(nextSid, uri, lang, fallbackNote = "FALLBACK ", autoTimeoutMs = 0L)
                } else {
                    isBusy = false
                    cardMetaText.text = "ERRORE ONLINE TURBO"
                    transcriptView.setTextColor(Color.parseColor("#FCA5A5"))
                    transcriptView.text = "Online non disponibile (${e.message ?: "verifica connessione"}).\n\nTocca 🔒 Offline per scaricare il motore locale da 181 MB come paracadute."
                    wavePrimaryText.text = "ERR"
                    refreshStudioChrome()
                    onTranscriptionFinished(sessionId, "Online non disponibile, ${e.message ?: "verifica la connessione"}")
                }
            }
        }
    }

    private fun runOfflineTranscription(
        sessionId: Long,
        uri: Uri,
        lang: String,
        fallbackNote: String = "",
        autoTimeoutMs: Long = 0L,
        autoMaxLocalSec: Int = 0
    ) {
        isBusy = true
        isOfflineRunning = true
        currentTranscript = ""
        cardRetryPill.visibility = View.GONE
        liveSwitchBtn.visibility = if (fallbackNote.isEmpty()) View.VISIBLE else View.GONE
        refreshStudioChrome()

        waveformView.setMode(WaveformView.State.ACTIVE, isOnlineTurbo = false)
        wavePrimaryText.text = "0%"
        waveSubText.text = if (autoTimeoutMs > 0L) "AUTO ≤3s" else "181 MB"
        cardMetaText.text = "${fallbackNote}DECODIFICA AUDIO…"
        transcriptView.setTextColor(Color.parseColor("#94A3B8"))
        transcriptView.text = if (autoTimeoutMs > 0L) {
            "Elaborazione locale veloce (se >3s passa in automatico a Online Turbo)…"
        } else {
            "Elaborazione offline (Alta qualità 181 MB)…"
        }

        val modelPath = ModelManager.modelFile(this).absolutePath

        activeJob = scope.launch {
            var watchdogJob: Job? = null
            try {
                val totalStart = System.currentTimeMillis()
                val rawCacheJob = async(Dispatchers.IO) {
                    try {
                        if (lastRawAudio == null) {
                            val r = OnlineTranscriber.readRawAudio(this@MainActivity, uri)
                            if (activeSessionId == sessionId) lastRawAudio = r else r.wipe()
                        }
                    } catch (_: Exception) {}
                }

                // Watchdog automatico da 3,0 secondi in modalità Auto!
                if (autoTimeoutMs > 0L) {
                    watchdogJob = launch {
                        delay(autoTimeoutMs)
                        if (activeSessionId == sessionId && isOfflineRunning) {
                            switchToOnlineLive(keepMode = true, reasonNote = "AUTO >3s · ")
                        }
                    }
                }

                val decodeJob = async { AudioDecoder.decodeToMono16k(this@MainActivity, uri) }
                val loadJob = async(Dispatchers.Default) { WhisperEngine.ensureLoaded(modelPath) }

                val samples = decodeJob.await()
                rawCacheJob.await()
                if (activeSessionId != sessionId) {
                    samples.fill(0f)
                    return@launch
                }
                if (samples.isEmpty()) {
                    throw IllegalStateException("Audio vuoto o formato non leggibile")
                }

                val durationSec = (samples.size / 16000.0).roundToInt().coerceAtLeast(1)
                val durFmt = formatAudioDuration(durationSec)
                lastDurationLabel = durFmt

                // Se in modalità Auto la durata reale PCM supera i 10s (es. OGG senza durata nei metadata), passa subito Online!
                if (autoMaxLocalSec > 0 && durationSec > autoMaxLocalSec) {
                    watchdogJob?.cancel()
                    samples.fill(0f)
                    switchToOnlineLive(keepMode = true, reasonNote = "AUTO $durFmt · ")
                    return@launch
                }

                waveSubText.text = durFmt
                cardMetaText.text = "${fallbackNote}OFFLINE ALTA QUALITÀ · AUDIO $durFmt"

                val liveBuilder = StringBuilder()
                val transcribeStart = System.currentTimeMillis()

                val cb = object : WhisperProgressCallback {
                    override fun onProgress(percent: Int) {
                        if (activeSessionId != sessionId) return
                        val p = percent.coerceIn(5, 99)
                        val elapsedSec = (System.currentTimeMillis() - transcribeStart) / 1000.0
                        val etaText = if (p >= 10 && elapsedSec >= 0.4) {
                            val rem = ((elapsedSec * (100 - p)) / p).roundToInt().coerceAtLeast(1)
                            " · ~${rem}s"
                        } else ""
                        runOnUiThread {
                            if (activeSessionId != sessionId) return@runOnUiThread
                            wavePrimaryText.text = "$p%"
                            cardMetaText.text = "${fallbackNote}OFFLINE · $p%$etaText · $durFmt"
                        }
                    }

                    override fun onSegmentBytes(utf8: ByteArray) {
                        if (activeSessionId != sessionId) return
                        val clean = String(utf8, Charsets.UTF_8).trim()
                        if (clean.isNotEmpty()) {
                            if (liveBuilder.isNotEmpty()) liveBuilder.append(" ")
                            liveBuilder.append(clean)
                            val partial = liveBuilder.toString()
                            runOnUiThread {
                                if (activeSessionId == sessionId) {
                                    transcriptView.setTextColor(Color.parseColor("#F1F5F9"))
                                    transcriptView.text = partial
                                }
                            }
                        }
                    }
                }

                val ptr = loadJob.await()
                if (activeSessionId != sessionId) {
                    samples.fill(0f)
                    return@launch
                }
                if (ptr == 0L) {
                    samples.fill(0f)
                    throw IllegalStateException("Impossibile caricare il modello Whisper 181 MB")
                }

                val offlineRes = withContext(Dispatchers.Default) {
                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                    val res = WhisperEngine.transcribeTimed(modelPath, threads, lang, samples, cb)
                    samples.fill(0f)
                    res
                }

                watchdogJob?.cancel()
                if (activeSessionId != sessionId) return@launch

                val elapsed = (System.currentTimeMillis() - totalStart) / 1000.0
                currentTranscript = offlineRes.text.trim().ifBlank { "(Nessun parlato rilevato nell'audio)" }
                lastRunWasOnline = false
                val prefix = if (autoTimeoutMs > 0L) "AUTO " else fallbackNote
                val meta = String.format("✓ %sOFFLINE 181 MB · %.1fs · %s", prefix, elapsed, durFmt)

                preparePlaybackFile(lastRawAudio, uri)
                val durMs = probePlaybackFileDurationMs() ?: (durationSec * 1000L)
                lastAudioDurationMs = durMs
                karaokeWords = if (offlineRes.words.isNotEmpty()) {
                    KaraokeTimeline.fromWords(currentTranscript, offlineRes.words, durMs)
                } else {
                    KaraokeTimeline.fromSegments(currentTranscript, offlineRes.segments, durMs)
                }
                lastHighlightedWordIdx = -1

                transcriptView.setTextColor(Color.parseColor("#F1F5F9"))
                transcriptView.text = currentTranscript
                cardMetaText.text = meta
                wavePrimaryText.text = String.format("%.1fs", elapsed)
                waveSubText.text = durFmt
                isBusy = false
                isOfflineRunning = false
                liveSwitchBtn.visibility = View.GONE
                updateRetryPill()
                refreshStudioChrome()
                ModelManager.saveLastTranscript(this@MainActivity, currentTranscript, meta, durFmt)
                onTranscriptionFinished(sessionId, null)
            } catch (e: CancellationException) {
                watchdogJob?.cancel()
                throw e
            } catch (e: Exception) {
                watchdogJob?.cancel()
                if (activeSessionId != sessionId) return@launch
                isBusy = false
                isOfflineRunning = false
                liveSwitchBtn.visibility = View.GONE
                cardMetaText.text = "ERRORE TRASCRIZIONE"
                transcriptView.setTextColor(Color.parseColor("#FCA5A5"))
                transcriptView.text = "Errore: ${e.message ?: "Impossibile leggere questo file audio"}"
                wavePrimaryText.text = "ERR"
                refreshStudioChrome()
                onTranscriptionFinished(sessionId, e.message ?: "file audio non leggibile")
            }
        }
    }

    private fun updateRetryPill() {
        val hasAudio = lastRawAudio != null || lastAudioUri != null
        if (!hasAudio) {
            cardRetryPill.visibility = View.GONE
            return
        }
        cardRetryPill.visibility = View.VISIBLE
        if (lastRunWasOnline) {
            cardRetryPill.text = "🔒 Rifai Offline"
            cardRetryPill.setTextColor(Color.parseColor("#34D399"))
            cardRetryPill.background = pillBg("#0A2922", "#34D399", 10)
        } else {
            cardRetryPill.text = "⚡ Rifai Turbo"
            cardRetryPill.setTextColor(Color.parseColor("#38BDF8"))
            cardRetryPill.background = pillBg("#0C2438", "#38BDF8", 10)
        }
    }

    private fun formatAudioDuration(sec: Int): String {
        val m = sec / 60
        val s = sec % 60
        return String.format("%d:%02d", m, s)
    }

    private fun copyTranscript() {
        if (currentTranscript.isBlank()) {
            Toast.makeText(this, "Nessun testo da copiare", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Trascrizione", currentTranscript))
        Toast.makeText(this, "Testo copiato negli appunti", Toast.LENGTH_SHORT).show()
    }

    private fun shareTranscript(text: String) {
        if (text.isBlank()) {
            Toast.makeText(this, "Nessun testo da condividere", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, "Condividi trascrizione"))
    }

    // === RIASSUNTO 1-TAP (Groq ZDR Online con fallback estrattivo locale) ===
    private fun runSummarizeTranscript() {
        val text = currentTranscript.trim()
        if (text.length < 40) {
            Toast.makeText(this, "Testo troppo breve per un riassunto", Toast.LENGTH_SHORT).show()
            return
        }
        cardSummaryPill.isEnabled = false
        cardSummaryPill.text = "⏳ …"
        val lang = ModelManager.getLanguage(this)
        val allowOnline = ModelManager.hasOnlineConsent(this) &&
            ModelManager.getEngineMode(this) != EngineMode.OFFLINE

        scope.launch {
            var summary: String
            var usedAi = false
            if (allowOnline) {
                summary = try {
                    usedAi = true
                    val out = OnlineTranscriber.summarizeText(text, lang)
                    if (text.length > OnlineTranscriber.MAX_SUMMARY_CHARS) {
                        out + "\n\n⚠ Testo molto lungo: analizzata solo la prima parte."
                    } else out
                } catch (_: Exception) {
                    usedAi = false
                    OnlineTranscriber.localExtractiveSummary(text)
                }
            } else {
                summary = OnlineTranscriber.localExtractiveSummary(text)
            }
            cardSummaryPill.isEnabled = true
            cardSummaryPill.text = "📝 Riassumi"
            showSummaryDialog(summary, usedAi)
        }
    }

    private fun showSummaryDialog(summary: String, isOnlineAi: Boolean) {
        val title = if (isOnlineAi) "📝 Riassunto e cose da fare" else "📝 Punti chiave (sul telefono)"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(summary)
            .setPositiveButton("📋 Copia") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Riassunto", summary))
                Toast.makeText(this, "Riassunto copiato", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("↗ Condividi") { _, _ -> shareTranscript(summary) }
            .setNegativeButton("Chiudi", null)
            .show()
            .findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }

    // === REGISTRATORE MICROFONO IN-APP ===
    private fun toggleVoiceRecording() {
        if (isRecording) {
            stopVoiceRecording(transcribeAfter = true)
            return
        }
        if (isDownloadingModel || isBusy) {
            Toast.makeText(this, "Attendi il termine dell'operazione in corso", Toast.LENGTH_SHORT).show()
            return
        }
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startVoiceRecording()
    }

    @Suppress("DEPRECATION")
    private fun startVoiceRecording() {
        stopPlayback()
        try {
            val outFile = File(cacheDir, "disint_voce_rec.m4a")
            if (outFile.exists()) outFile.delete()
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                MediaRecorder()
            }
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioSamplingRate(44100)
            rec.setAudioEncodingBitRate(96000)
            rec.setOutputFile(outFile.absolutePath)
            rec.prepare()
            rec.start()

            mediaRecorder = rec
            recordingFile = outFile
            isRecording = true
            recordingStartMs = System.currentTimeMillis()
            refreshStudioChrome()

            waveformView.setMode(WaveformView.State.RECORDING, isOnlineTurbo = false)
            wavePrimaryText.setTextColor(Color.parseColor("#EF4444"))
            wavePrimaryText.text = "0:00"
            waveSubText.text = "REC"
            cardMetaText.text = "🎙 REGISTRAZIONE IN CORSO · TOCCA ⏹ PER TRASCRIVERE"

            recordingJob?.cancel()
            recordingJob = scope.launch {
                while (isRecording) {
                    val elapsedSec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt().coerceAtLeast(0)
                    wavePrimaryText.text = formatAudioDuration(elapsedSec)
                    val amp = try { (mediaRecorder?.maxAmplitude ?: 0) / 32767f } catch (_: Exception) { 0.1f }
                    waveformView.updateMicAmplitude(amp)
                    delay(80L)
                }
            }
        } catch (e: Exception) {
            isRecording = false
            releaseRecorder()
            refreshStudioChrome()
            Toast.makeText(this, "Errore microfono: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopVoiceRecording(transcribeAfter: Boolean) {
        if (!isRecording) return
        isRecording = false
        recordingJob?.cancel()
        recordingJob = null
        val elapsedMs = System.currentTimeMillis() - recordingStartMs
        val file = recordingFile
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {}
        releaseRecorder()
        refreshStudioChrome()

        if (transcribeAfter && file != null && file.exists() && file.length() > 100 && elapsedMs >= 350L) {
            handleIncomingUris(listOf(Uri.fromFile(file)))
        } else {
            if (transcribeAfter) {
                Toast.makeText(this, "Registrazione troppo breve", Toast.LENGTH_SHORT).show()
            }
            if (file != null && file.exists()) file.delete()
        }
    }

    private fun releaseRecorder() {
        try { mediaRecorder?.reset() } catch (_: Exception) {}
        try { mediaRecorder?.release() } catch (_: Exception) {}
        mediaRecorder = null
    }

    // === KARAOKE MINI-PLAYER (▶/⏸ + 1×/1.5×/2× + EVIDENZIAZIONE PAROLA PER PAROLA) ===
    private suspend fun preparePlaybackFile(raw: RawAudio?, uri: Uri?) = withContext(Dispatchers.IO) {
        try {
            clearPlaybackFile()
            val ext = raw?.ext ?: "m4a"
            val dst = File(cacheDir, "disint_voce_play.$ext")
            if (raw != null && raw.bytes.isNotEmpty()) {
                dst.writeBytes(raw.bytes)
                playbackFile = dst
            } else if (uri != null) {
                contentResolver.openInputStream(uri)?.use { input ->
                    dst.outputStream().use { output -> input.copyTo(output) }
                }
                if (dst.exists() && dst.length() > 0) playbackFile = dst
            }
        } catch (_: Exception) {
            playbackFile = null
        }
    }

    private fun probePlaybackFileDurationMs(): Long? {
        val f = playbackFile ?: return null
        if (!f.exists()) return null
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(f.absolutePath)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L }
        } catch (_: Exception) {
            null
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun clearPlaybackFile() {
        try { playbackFile?.delete() } catch (_: Exception) {}
        playbackFile = null
    }

    private fun togglePlayback() {
        val mp = mediaPlayer
        if (mp != null) {
            if (mp.isPlaying) {
                mp.pause()
                playBtn.text = "▶"
                playbackJob?.cancel()
            } else {
                applyPlaybackSpeed(mp)
                mp.start()
                playBtn.text = "⏸"
                startKaraokeTicker()
            }
            return
        }

        val f = playbackFile
        if (f == null || !f.exists()) {
            Toast.makeText(this, "Audio non più in memoria per la riproduzione", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val player = MediaPlayer().apply {
                setDataSource(f.absolutePath)
                prepare()
                setOnCompletionListener {
                    runOnUiThread {
                        playBtn.text = "▶"
                        playbackJob?.cancel()
                        waveformView.playbackProgress = 0f
                        lastHighlightedWordIdx = -1
                        transcriptView.text = currentTranscript
                        transcriptView.setTextColor(Color.parseColor("#F1F5F9"))
                    }
                }
            }
            mediaPlayer = player
            val realDur = player.duration.toLong()
            if (realDur > 0L && karaokeWords.isEmpty() && currentTranscript.isNotBlank()) {
                lastAudioDurationMs = realDur
                karaokeWords = KaraokeTimeline.proportional(currentTranscript, 0L, realDur)
            }
            applyPlaybackSpeed(player)
            player.start()
            playBtn.text = "⏸"
            startKaraokeTicker()
        } catch (e: Exception) {
            stopPlayback()
            Toast.makeText(this, "Impossibile riprodurre l'audio: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cyclePlaybackSpeed() {
        playbackSpeed = when {
            playbackSpeed < 1.25f -> 1.5f
            playbackSpeed < 1.75f -> 2.0f
            else -> 1.0f
        }
        speedBtn.text = when {
            playbackSpeed >= 1.9f -> "2×"
            playbackSpeed >= 1.4f -> "1.5×"
            else -> "1×"
        }
        mediaPlayer?.let { mp ->
            if (mp.isPlaying) applyPlaybackSpeed(mp)
        }
    }

    private fun applyPlaybackSpeed(mp: MediaPlayer) {
        try {
            mp.playbackParams = mp.playbackParams.setSpeed(playbackSpeed)
        } catch (_: Exception) {}
    }

    private fun seekPlaybackToFraction(frac: Float) {
        val mp = mediaPlayer
        if (mp != null) {
            val dur = mp.duration.coerceAtLeast(1)
            val targetMs = (dur * frac).toInt().coerceIn(0, dur)
            mp.seekTo(targetMs)
            updateKaraokeHighlight(targetMs.toLong(), dur.toLong())
        } else {
            // Se non era ancora avviato, avvia direttamente dal punto toccato sulla waveform
            togglePlayback()
            mediaPlayer?.let { p ->
                val dur = p.duration.coerceAtLeast(1)
                val targetMs = (dur * frac).toInt().coerceIn(0, dur)
                p.seekTo(targetMs)
                updateKaraokeHighlight(targetMs.toLong(), dur.toLong())
            }
        }
    }

    private fun startKaraokeTicker() {
        playbackJob?.cancel()
        playbackJob = scope.launch {
            while (true) {
                val mp = mediaPlayer ?: break
                if (!mp.isPlaying) break
                val pos = mp.currentPosition.toLong()
                val dur = mp.duration.toLong().coerceAtLeast(1L)
                waveformView.playbackProgress = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                wavePrimaryText.text = formatAudioDuration((pos / 1000L).toInt())
                updateKaraokeHighlight(pos, dur)
                delay(55L)
            }
        }
    }

    private fun updateKaraokeHighlight(posMs: Long, durMs: Long) {
        if (currentTranscript.isBlank()) return
        if (karaokeWords.isEmpty()) {
            karaokeWords = KaraokeTimeline.proportional(currentTranscript, 0L, durMs)
        }
        val words = karaokeWords
        if (words.isEmpty()) return

        // Piccolo anticipo (40 ms) per il ritardo di aggiornamento dello schermo, così l'evidenziazione cade sulla voce reale
        val syncPosMs = (posMs + 40L).coerceAtMost(durMs)
        var activeIdx = -1
        for (i in words.indices) {
            val w = words[i]
            if (syncPosMs >= w.startMs && syncPosMs <= w.endMs) {
                activeIdx = i
                break
            }
            if (syncPosMs > w.endMs) {
                activeIdx = i
            } else {
                break
            }
        }
        if (activeIdx < 0) activeIdx = 0
        if (activeIdx == lastHighlightedWordIdx) return
        lastHighlightedWordIdx = activeIdx

        val w = words[activeIdx]
        val sChar = w.startChar.coerceIn(0, currentTranscript.length)
        val eChar = w.endChar.coerceIn(sChar, currentTranscript.length)
        val sp = SpannableString(currentTranscript)
        if (sChar > 0) {
            sp.setSpan(ForegroundColorSpan(Color.parseColor("#F8FAFC")), 0, sChar, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (eChar > sChar) {
            sp.setSpan(BackgroundColorSpan(Color.parseColor("#FBBF24")), sChar, eChar, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(ForegroundColorSpan(Color.parseColor("#090D16")), sChar, eChar, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(StyleSpan(Typeface.BOLD), sChar, eChar, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (eChar < currentTranscript.length) {
            sp.setSpan(ForegroundColorSpan(Color.parseColor("#94A3B8")), eChar, currentTranscript.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        transcriptView.text = sp

        // Auto-scroll fluido per mantenere sempre visibile la parola evidenziata
        val layout = transcriptView.layout
        if (layout != null && sChar < currentTranscript.length) {
            val line = layout.getLineForOffset(sChar)
            val lineTop = layout.getLineTop(line)
            val lineBottom = layout.getLineBottom(line)
            val scrollY = textScroll.scrollY
            val visibleH = textScroll.height
            if (visibleH > 0 && (lineTop < scrollY || lineBottom > scrollY + visibleH - dp(24))) {
                textScroll.smoothScrollTo(0, (lineTop - visibleH / 3).coerceAtLeast(0))
            }
        }
    }

    private fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        try { mediaPlayer?.stop() } catch (_: Exception) {}
        try { mediaPlayer?.release() } catch (_: Exception) {}
        mediaPlayer = null
        lastHighlightedWordIdx = -1
        if (::playBtn.isInitialized) playBtn.text = "▶"
        if (::waveformView.isInitialized) waveformView.playbackProgress = -1f
        if (currentTranscript.isNotBlank() && ::transcriptView.isInitialized) {
            transcriptView.text = currentTranscript
            transcriptView.setTextColor(Color.parseColor("#F1F5F9"))
        }
    }

    private fun wipeTranscript() {
        stopPlayback()
        clearBatch()
        if (isRecording) stopVoiceRecording(transcribeAfter = false)
        WhisperEngine.requestAbort()
        activeJob?.cancel()
        activeJob = null
        activeSessionId++
        isBusy = false
        isOfflineRunning = false
        lastRawAudio?.wipe()
        lastRawAudio = null
        lastAudioUri = null
        karaokeWords = emptyList()
        lastAudioDurationMs = 0L
        clearPlaybackFile()
        try { recordingFile?.delete() } catch (_: Exception) {}
        recordingFile = null

        ModelManager.clearLastTranscript(this)
        cardRetryPill.visibility = View.GONE
        cardSummaryPill.visibility = View.GONE
        liveSwitchBtn.visibility = View.GONE
        showIdlePlaceholder()
        refreshStudioChrome()
        Toast.makeText(this, "Trascrizione eliminata", Toast.LENGTH_SHORT).show()
    }

    private fun openPrivacyPolicyWeb() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ModelManager.PRIVACY_POLICY_URL)))
        } catch (_: Exception) {
            Toast.makeText(this, ModelManager.PRIVACY_POLICY_URL, Toast.LENGTH_LONG).show()
        }
    }

    private fun showPrivacyDialog(
        pendingOnlineAction: (() -> Unit)?,
        fallbackOfflineUri: Uri? = null
    ) {
        val consented = ModelManager.hasOnlineConsent(this)
        val statusLine = if (consented) {
            "Stato attuale: ✅ Online Turbo consentito (puoi revocarlo in qualsiasi momento passando a Solo Offline)."
        } else {
            "Stato attuale: 🔒 Nessun audio inviato online finché non dai il consenso."
        }
        val msg = buildString {
            append("🔒 OFFLINE (tutto sullo smartphone)\n")
            append("Trascrizione e punti chiave vengono creati sul telefono (modello Whisper 181 MB). Audio e testi non vengono inviati: usa questa modalità per i messaggi riservati.\n\n")
            append("⚡ ONLINE TURBO / ✨ AUTO\n")
            append("Solo con il tuo consenso, l'audio viene inviato con connessione cifrata (HTTPS/TLS) a www.disint.it e da lì a GroqCloud (Groq Inc., USA), che lo trascrive. In Auto i vocali brevi vengono prima elaborati sul telefono.\n\n")
            append("📝 RIASSUMI\n")
            append("Solo quando tocchi il pulsante. In Online o Auto, con il consenso, il testo della trascrizione viene inviato a GroqCloud con lo stesso percorso. In Offline resta sul telefono.\n\n")
            append("🎙 MICROFONO\n")
            append("L'app registra solo dopo che tocchi 🎙 e finché non tocchi ⏹. La registrazione segue la modalità scelta, come ogni altro vocale.\n\n")
            append("COSA VIENE CONSERVATO\n")
            append("Audio e testi non vengono conservati né da disint.it né da GroqCloud (Zero Data Retention) e non vengono usati per addestrare AI. Contro gli abusi, disint.it tiene solo un'impronta dell'indirizzo IP con gli orari delle richieste. Sul telefono restano l'ultima trascrizione e una copia temporanea dell'audio aperto: 🗑 le cancella.\n\n")
            append("Nota: non è crittografia end-to-end, perché il servizio deve leggere l'audio per trascriverlo.\n\n")
            append(statusLine)
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("🔒 Privacy & Elaborazione Dati (GDPR)")
            .setMessage(msg)
            .setNeutralButton("📄 Privacy Policy") { _, _ ->
                if (pendingOnlineAction != null) clearBatch()
                openPrivacyPolicyWeb()
            }

        if (pendingOnlineAction != null) {
            cardMetaText.text = "CONSENSO RICHIESTO PER ONLINE TURBO"
            builder.setCancelable(true)
            builder.setOnCancelListener { clearBatch() }
            builder.setPositiveButton("⚡ Consenti Online (ZDR)") { _, _ ->
                ModelManager.setOnlineConsent(this, true)
                Toast.makeText(this, "Consenso Online Turbo salvato", Toast.LENGTH_SHORT).show()
                pendingOnlineAction()
            }
            builder.setNegativeButton("🔒 Solo Offline") { _, _ ->
                ModelManager.setOnlineConsent(this, false)
                ModelManager.setEngineMode(this, EngineMode.OFFLINE)
                refreshStudioChrome()
                if (fallbackOfflineUri != null) {
                    handleAudioUri(fallbackOfflineUri)
                } else {
                    clearBatch()
                    Toast.makeText(this, "Modalità Solo Offline attiva (100% locale)", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            if (consented) {
                builder.setNegativeButton("🔒 Revoca Online (Solo Offline)") { _, _ ->
                    ModelManager.setOnlineConsent(this, false)
                    ModelManager.setEngineMode(this, EngineMode.OFFLINE)
                    refreshStudioChrome()
                    Toast.makeText(this, "Consenso Online revocato · Solo Offline attivo", Toast.LENGTH_SHORT).show()
                }
                builder.setPositiveButton("Chiudi", null)
            } else {
                builder.setPositiveButton("⚡ Consenti Online (ZDR)") { _, _ ->
                    ModelManager.setOnlineConsent(this, true)
                    Toast.makeText(this, "Consenso Online Turbo attivato", Toast.LENGTH_SHORT).show()
                }
                builder.setNegativeButton("Resta Offline", null)
            }
        }
        builder.show()
    }

    private fun pillBg(bgHex: String, strokeHex: String, radiusDp: Int, strokeDp: Int = 1): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            setStroke(dp(strokeDp), Color.parseColor(strokeHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        stopPlayback()
        if (isRecording) stopVoiceRecording(transcribeAfter = false)
        clearPlaybackFile()
        try { recordingFile?.delete() } catch (_: Exception) {}
        WhisperEngine.requestAbort()
        lastRawAudio?.wipe()
        lastRawAudio = null
        scope.cancel()
    }

    private companion object {
        /** Sotto il limite orario del server (30 richieste), così resta margine per riassunti e singoli vocali. */
        const val MAX_BATCH = 20
    }
}
