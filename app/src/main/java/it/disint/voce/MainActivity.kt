package it.disint.voce

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.*
import kotlin.math.roundToInt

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

    // Studio Waveform UI views
    private lateinit var langPill: TextView
    private lateinit var waveBox: LinearLayout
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
    private lateinit var cardRetryPill: TextView
    private lateinit var transcriptView: TextView

    private lateinit var dockCopyBtn: TextView
    private lateinit var dockFileBtn: TextView
    private lateinit var dockClearBtn: TextView

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) handleAudioUri(uri)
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

        // 2) STUDIO WAVEFORM STRIP (#060A12 + onda animata 60fps + readout destro)
        waveBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#060A12", "#263B59", 18)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        waveformView = WaveformView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                rightMargin = dp(12)
            }
        }
        waveBox.addView(waveformView)

        val waveReadoutCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            minimumWidth = dp(64)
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
        cardRetryPill = TextView(this).apply {
            text = "⚡ Rifai Turbo"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
            background = pillBg("#0C2438", "#38BDF8", 10)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            visibility = View.GONE
            setOnClickListener {
                if (lastRunWasOnline) switchToOfflineLive() else switchToOnlineLive()
            }
        }
        cardTopRow.addView(cardMetaText)
        cardTopRow.addView(cardRetryPill)
        transcriptCard.addView(cardTopRow)

        val textScroll = ScrollView(this).apply {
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

        // 7) FLOATING ACTION DOCK (#060A12: Copia | File | Cancella)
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
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(12), dp(10), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener { copyTranscript() }
        }
        dockFileBtn = TextView(this).apply {
            text = "📂 File"
            gravity = Gravity.CENTER
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E2E8F0"))
            background = pillBg("#1E293B", "#2B3B54", 12)
            setPadding(dp(10), dp(12), dp(10), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener {
                pickAudioLauncher.launch(arrayOf("audio/*", "application/ogg", "*/*"))
            }
        }
        dockClearBtn = TextView(this).apply {
            text = "🗑"
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(Color.parseColor("#F87171"))
            background = pillBg("#1E293B", "#3B2229", 12)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { wipeTranscript() }
        }
        dock.addView(dockCopyBtn)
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
        extractSharedAudio(intent)?.let { handleAudioUri(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedAudio(intent)?.let { handleAudioUri(it) }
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
            "Condividi un messaggio vocale da WhatsApp verso Disint Voce, oppure tocca 📂 File qui sotto.\n\n• ✨ Auto: fino a 10s sul telefono; da 11s (o >3s) usa Online Turbo (ZDR)\n• 🔒 Offline: 100% sullo smartphone (181 MB · zero invii di rete)\n• ⚡ Online: HTTPS cifrato → disint.it → GroqCloud (Global ZDR · 0 dati salvati)\n\nTocca 🔒 Privacy in alto per informativa completa GDPR e scelta consenso."
        wavePrimaryText.text = "READY"
        waveSubText.text = when (mode) {
            EngineMode.AUTO -> "AUTO ≤10s"
            EngineMode.ONLINE -> "ZDR"
            EngineMode.OFFLINE -> "181 MB"
        }
        waveformView.setMode(WaveformView.State.IDLE, mode != EngineMode.OFFLINE)
    }

    private fun refreshStudioChrome() {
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

        val hasText = currentTranscript.isNotBlank() && !isBusy
        if (hasText) {
            dockCopyBtn.setTextColor(if (isCyan) Color.parseColor("#082F49") else if (isPurple) Color.WHITE else Color.parseColor("#052E16"))
            dockCopyBtn.background = pillBg(accentHex, accentHex, 12)
        } else {
            dockCopyBtn.setTextColor(Color.parseColor("#64748B"))
            dockCopyBtn.background = pillBg("#131B2B", "#1E293B", 12)
        }

        if (!isBusy) {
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
    private fun extractSharedAudio(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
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
                val uriToRun = thenTranscribeUri ?: pendingAudioUri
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

        if (isBusy) {
            WhisperEngine.requestAbort()
            activeJob?.cancel()
            activeJob = null
            isOfflineRunning = false
        }

        lastRawAudio?.wipe()
        lastRawAudio = null
        lastAudioUri = uri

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
        transcriptView.text = "Trascrizione rapida in corso (whisper-large-v3-turbo · 0 dati salvati)…"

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

                transcriptView.setTextColor(Color.parseColor("#F1F5F9"))
                transcriptView.text = currentTranscript
                cardMetaText.text = meta
                wavePrimaryText.text = String.format("%.1fs", elapsed)
                waveSubText.text = "ZDR"
                isBusy = false
                updateRetryPill()
                refreshStudioChrome()
                ModelManager.saveLastTranscript(this@MainActivity, currentTranscript, meta, lastDurationLabel)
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

                    override fun onSegment(text: String) {
                        if (activeSessionId != sessionId) return
                        val clean = text.trim()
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

                val text = withContext(Dispatchers.Default) {
                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                    val res = WhisperEngine.transcribe(modelPath, threads, lang, samples, cb)
                    samples.fill(0f)
                    res.trim()
                }

                watchdogJob?.cancel()
                if (activeSessionId != sessionId) return@launch

                val elapsed = (System.currentTimeMillis() - totalStart) / 1000.0
                currentTranscript = text.ifBlank { "(Nessun parlato rilevato nell'audio)" }
                lastRunWasOnline = false
                val prefix = if (autoTimeoutMs > 0L) "AUTO " else fallbackNote
                val meta = String.format("✓ %sOFFLINE 181 MB · %.1fs · %s", prefix, elapsed, durFmt)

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

    private fun wipeTranscript() {
        WhisperEngine.requestAbort()
        activeJob?.cancel()
        activeJob = null
        activeSessionId++
        isBusy = false
        isOfflineRunning = false
        lastRawAudio?.wipe()
        lastRawAudio = null
        lastAudioUri = null

        ModelManager.clearLastTranscript(this)
        cardRetryPill.visibility = View.GONE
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
            append("Disint Voce supporta due modalità di trascrizione:\n\n")
            append("🔒 OFFLINE (100% sullo smartphone)\n")
            append("L'audio viene elaborato interamente sul tuo telefono (modello Whisper 181 MB). Nessun dato lascia mai il dispositivo: usa questa modalità per messaggi strettamente riservati.\n\n")
            append("⚡ ONLINE TURBO / ✨ AUTO\n")
            append("Solo con il tuo consenso esplicito, l'audio viene inviato via HTTPS/TLS cifrato (con verifica certificati) tramite il proxy www.disint.it (zero salvataggi, cancellazione immediata) a GroqCloud (Groq Inc., USA) con Global Zero Data Retention (ZDR): nessuna conservazione dei file audio/testi e nessun uso per addestramento AI.\n")
            append("Nota trasparente: non è crittografia end-to-end tra utenti perché il servizio AI deve leggere l'audio per trascriverlo.\n\n")
            append(statusLine)
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("🔒 Privacy & Elaborazione Dati (GDPR)")
            .setMessage(msg)
            .setNeutralButton("📄 Privacy Policy") { _, _ -> openPrivacyPolicyWeb() }

        if (pendingOnlineAction != null) {
            cardMetaText.text = "CONSENSO RICHIESTO PER ONLINE TURBO"
            builder.setCancelable(true)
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
        WhisperEngine.requestAbort()
        lastRawAudio?.wipe()
        lastRawAudio = null
        scope.cancel()
    }
}
