package it.disint.voce

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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

        // 3) MODE TOGGLE: 🔒 Offline (181 MB) | ⚡ Online Turbo
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        btnModeOffline = TextView(this).apply {
            text = "🔒 Offline · Alta"
            gravity = Gravity.CENTER
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(11), dp(10), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(5)
            }
            setOnClickListener {
                if (isDownloadingModel) return@setOnClickListener
                if (isBusy && !isOfflineRunning && lastAudioUri != null) {
                    switchToOfflineLive()
                    return@setOnClickListener
                }
                ModelManager.setOnlineTurbo(this@MainActivity, false)
                refreshStudioChrome()
                if (ModelManager.isModelReady(this@MainActivity)) {
                    prewarmOfflineModel()
                }
            }
        }
        btnModeTurbo = TextView(this).apply {
            text = "⚡ Online Turbo"
            gravity = Gravity.CENTER
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(11), dp(10), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(5)
            }
            setOnClickListener {
                if (isDownloadingModel) return@setOnClickListener
                if (isBusy && isOfflineRunning && (lastRawAudio != null || lastAudioUri != null)) {
                    switchToOnlineLive()
                    return@setOnClickListener
                }
                ModelManager.setOnlineTurbo(this@MainActivity, true)
                refreshStudioChrome()
            }
        }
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
        if (!ModelManager.isOnlineTurbo(this) && ModelManager.isModelReady(this)) {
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
        currentTranscript = ""
        lastDurationLabel = ""
        cardMetaText.text = "IN ATTESA DI UN VOCALE"
        transcriptView.setTextColor(Color.parseColor("#94A3B8"))
        transcriptView.text =
            "Condividi un messaggio vocale da WhatsApp verso Disint Voce, oppure tocca 📂 File qui sotto.\n\n• 🔒 Offline: motore Alta qualità (181 MB) 100% sul telefono\n• ⚡ Online Turbo: ~2s anche su vocali da 3–4 minuti (0 dati salvati)"
        wavePrimaryText.text = "READY"
        waveSubText.text = if (ModelManager.isOnlineTurbo(this)) "ZDR" else "181 MB"
        waveformView.setMode(WaveformView.State.IDLE, ModelManager.isOnlineTurbo(this))
    }

    private fun refreshStudioChrome() {
        val online = ModelManager.isOnlineTurbo(this)
        val offlineReady = ModelManager.isModelReady(this)
        val lang = ModelManager.getLanguage(this).uppercase()

        langPill.text = "$lang · ${if (offlineReady) "181 MB ✓" else "181 MB"}"

        // Mode buttons styling
        if (online) {
            btnModeTurbo.setTextColor(Color.parseColor("#38BDF8"))
            btnModeTurbo.background = pillBg("#0D263B", "#38BDF8", 13, strokeDp = 2)
            btnModeOffline.setTextColor(Color.parseColor("#94A3B8"))
            btnModeOffline.background = pillBg("#111827", "#1F2937", 13, strokeDp = 1)
        } else {
            btnModeOffline.setTextColor(Color.parseColor("#34D399"))
            btnModeOffline.background = pillBg("#0A2922", "#34D399", 13, strokeDp = 2)
            btnModeTurbo.setTextColor(Color.parseColor("#94A3B8"))
            btnModeTurbo.background = pillBg("#111827", "#1F2937", 13, strokeDp = 1)
        }

        // Dynamic studio borders (emerald in Offline, cyan in Turbo)
        val accentHex = if (online) "#38BDF8" else "#34D399"
        val borderSoftHex = if (online) "#1F4463" else "#174A3C"
        waveBox.background = pillBg("#060A12", borderSoftHex, 18)
        transcriptCard.background = pillBg("#111827", borderSoftHex, 20)
        wavePrimaryText.setTextColor(Color.parseColor(accentHex))

        // Download strip only if Offline selected & 181 MB model missing (or currently downloading)
        downloadBox.visibility = if ((!online && !offlineReady) || isDownloadingModel) View.VISIBLE else View.GONE
        if (!isDownloadingModel && !offlineReady) {
            downloadProgress.visibility = View.GONE
            downloadBtn.visibility = View.VISIBLE
            downloadText.text = "Modello Offline Alta qualità (181 MB) da scaricare 1 sola volta (oppure usa ⚡ Online Turbo subito)."
        }

        // Copy button highlight when transcript exists
        val hasText = currentTranscript.isNotBlank() && !isBusy
        if (hasText) {
            dockCopyBtn.setTextColor(if (online) Color.parseColor("#082F49") else Color.parseColor("#052E16"))
            dockCopyBtn.background = pillBg(accentHex, accentHex, 12)
        } else {
            dockCopyBtn.setTextColor(Color.parseColor("#64748B"))
            dockCopyBtn.background = pillBg("#131B2B", "#1E293B", 12)
        }

        if (!isBusy) {
            val state = if (currentTranscript.isNotBlank()) WaveformView.State.RESULT else WaveformView.State.IDLE
            waveformView.setMode(state, online)
            if (currentTranscript.isBlank()) {
                waveSubText.text = if (online) "ZDR" else "181 MB"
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

    private fun switchToOnlineLive() {
        val raw = lastRawAudio
        val uri = lastAudioUri
        if (raw == null && uri == null) {
            ModelManager.setOnlineTurbo(this, true)
            refreshStudioChrome()
            return
        }
        WhisperEngine.requestAbort()
        activeJob?.cancel()
        activeJob = null
        isOfflineRunning = false

        ModelManager.setOnlineTurbo(this, true)
        refreshStudioChrome()

        val sid = ++activeSessionId
        val lang = ModelManager.getLanguage(this)
        runOnlineTranscription(sid, uri, raw, lang)
    }

    private fun switchToOfflineLive() {
        val uri = lastAudioUri
        if (uri == null) {
            ModelManager.setOnlineTurbo(this, false)
            refreshStudioChrome()
            return
        }
        if (!ModelManager.isModelReady(this)) {
            ModelManager.setOnlineTurbo(this, false)
            refreshStudioChrome()
            pendingAudioUri = uri
            startModelDownload(uri)
            return
        }
        activeJob?.cancel()
        activeJob = null

        ModelManager.setOnlineTurbo(this, false)
        refreshStudioChrome()

        val sid = ++activeSessionId
        val lang = ModelManager.getLanguage(this)
        runOfflineTranscription(sid, uri, lang)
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

        val onlineMode = ModelManager.isOnlineTurbo(this)
        val lang = ModelManager.getLanguage(this)

        if (!onlineMode && !ModelManager.isModelReady(this)) {
            pendingAudioUri = uri
            Toast.makeText(this, "Scarico motore Offline 181 MB (o tocca ⚡ Online Turbo)", Toast.LENGTH_LONG).show()
            startModelDownload(uri)
            return
        }

        val sid = ++activeSessionId
        if (onlineMode) {
            runOnlineTranscription(sid, uri, null, lang)
        } else {
            runOfflineTranscription(sid, uri, lang)
        }
    }

    private fun runOnlineTranscription(
        sessionId: Long,
        uri: Uri?,
        cachedRaw: RawAudio?,
        lang: String
    ) {
        isBusy = true
        isOfflineRunning = false
        currentTranscript = ""
        cardRetryPill.visibility = View.GONE
        liveSwitchBtn.visibility = View.GONE
        refreshStudioChrome()

        waveformView.setMode(WaveformView.State.ACTIVE, isOnlineTurbo = true)
        wavePrimaryText.text = "⚡"
        waveSubText.text = "ZDR"
        cardMetaText.text = "⚡ INVIO CIFRATO ONLINE TURBO…"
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
                val meta = String.format("⚡ ONLINE TURBO · %.1fs · ZDR", elapsed)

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
                    runOfflineTranscription(nextSid, uri, lang, fallbackNote = "FALLBACK ")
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
        fallbackNote: String = ""
    ) {
        isBusy = true
        isOfflineRunning = true
        currentTranscript = ""
        cardRetryPill.visibility = View.GONE
        liveSwitchBtn.visibility = if (fallbackNote.isEmpty()) View.VISIBLE else View.GONE
        refreshStudioChrome()

        waveformView.setMode(WaveformView.State.ACTIVE, isOnlineTurbo = false)
        wavePrimaryText.text = "0%"
        waveSubText.text = "181 MB"
        cardMetaText.text = "${fallbackNote}DECODIFICA AUDIO…"
        transcriptView.setTextColor(Color.parseColor("#94A3B8"))
        transcriptView.text = "Elaborazione offline (Alta qualità 181 MB)…"

        val modelPath = ModelManager.modelFile(this).absolutePath

        activeJob = scope.launch {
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

                val durationSec = (samples.size / 16000.0).toInt().coerceAtLeast(1)
                val durFmt = formatAudioDuration(durationSec)
                lastDurationLabel = durFmt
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

                if (activeSessionId != sessionId) return@launch

                val elapsed = (System.currentTimeMillis() - totalStart) / 1000.0
                currentTranscript = text.ifBlank { "(Nessun parlato rilevato nell'audio)" }
                lastRunWasOnline = false
                val meta = String.format("✓ %sOFFLINE 181 MB · %.1fs · %s", fallbackNote, elapsed, durFmt)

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
                throw e
            } catch (e: Exception) {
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
