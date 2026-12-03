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
    private var isBusy: Boolean = false
    private var currentTranscript: String = ""

    private lateinit var statusBadge: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var progressLabel: TextView
    private lateinit var transcriptView: TextView
    private lateinit var actionRow: LinearLayout
    private lateinit var modeButtonsBox: LinearLayout
    private lateinit var modelStatusText: TextView
    private lateinit var modelButtonsBox: LinearLayout
    private lateinit var langButtonsBox: LinearLayout

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) handleAudioUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A101D"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(16), dp(36), dp(16), dp(14))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Disint Voce"
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(this).apply {
            text = "Offline locale o Online Turbo (0 dati salvati)"
            textSize = 12f
            setTextColor(Color.parseColor("#34D399"))
        })
        topBar.addView(titleCol)

        statusBadge = TextView(this).apply {
            text = "OFFLINE"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#34D399"))
            background = pillBg("#0D2B24", "#34D399", 16)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        topBar.addView(statusBadge)
        root.addView(topBar)

        // Scroll Body
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(20))
        }

        // Progress bar reale + tempo stimato rimanente
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)).apply {
                bottomMargin = dp(6)
            }
        }
        progressLabel = TextView(this).apply {
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
            visibility = View.GONE
            setPadding(0, 0, 0, dp(10))
        }
        body.addView(progressBar)
        body.addView(progressLabel)

        // Card Trascrizione
        val resultCard = makeCard("#111B2E", "#34D399")
        resultCard.addView(TextView(this).apply {
            text = "ULTIMA TRASCRIZIONE"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#34D399"))
        })
        transcriptView = TextView(this).apply {
            textSize = 16.5f
            setLineSpacing(dp(4).toFloat(), 1.0f)
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextIsSelectable(true)
            setPadding(0, dp(10), 0, dp(12))
            minHeight = dp(170)
        }
        resultCard.addView(transcriptView)

        actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        val btnCopy = makeActionButton("📋 Copia testo", "#34D399", Color.parseColor("#052E16")) {
            copyTranscript()
        }
        (btnCopy.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; rightMargin = dp(6) }

        val btnClear = makeActionButton("🗑 Cancella", "#7F1D1D", Color.WHITE) {
            wipeTranscript()
        }
        (btnClear.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; leftMargin = dp(6) }

        actionRow.addView(btnCopy)
        actionRow.addView(btnClear)
        resultCard.addView(actionRow)
        body.addView(resultCard)

        // Pulsante scelta manuale file audio
        val btnPick = makeActionButton("📂 Scegli file audio dal telefono", "#1E293B", Color.WHITE) {
            pickAudioLauncher.launch(arrayOf("audio/*", "application/ogg", "*/*"))
        }
        (btnPick.layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(12)
        body.addView(btnPick)

        // Card Motore Trascrizione (Offline / Online Turbo)
        val setupCard = makeCard("#141C2E", "#26334D")
        setupCard.addView(TextView(this).apply {
            text = "MODALITÀ TRASCRIZIONE"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, dp(8))
        })

        modeButtonsBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        setupCard.addView(modeButtonsBox)

        modelStatusText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(2), 0, dp(10))
        }
        setupCard.addView(modelStatusText)

        setupCard.addView(TextView(this).apply {
            text = "MODELLO OFFLINE (LOCALE / PARACADUTE)"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, dp(6))
        })

        modelButtonsBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        setupCard.addView(modelButtonsBox)

        setupCard.addView(TextView(this).apply {
            text = "LINGUA AUDIO"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(2), 0, dp(6))
        })
        langButtonsBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        setupCard.addView(langButtonsBox)
        body.addView(setupCard)

        scroll.addView(body)
        root.addView(scroll)
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(dp(16), sys.top + dp(12), dp(16), dp(12))
            body.setPadding(dp(14), dp(12), dp(14), sys.bottom + dp(20))
            insets
        }

        restoreLastTranscript()
        refreshModelUi()
        prewarmSelectedModel()
        extractSharedAudio(intent)?.let { handleAudioUri(it) }
    }

    private fun prewarmSelectedModel() {
        val spec = ModelManager.getSelectedModel(this)
        if (!ModelManager.isModelReady(this, spec)) return
        val path = ModelManager.modelFile(this, spec).absolutePath
        if (WhisperEngine.isLoaded(path)) return
        scope.launch(Dispatchers.Default) {
            try {
                WhisperEngine.ensureLoaded(path)
            } catch (_: Exception) {}
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedAudio(intent)?.let { handleAudioUri(it) }
    }

    private fun restoreLastTranscript() {
        val (savedText, savedMeta) = ModelManager.getLastTranscript(this)
        if (savedText.isNotBlank()) {
            currentTranscript = savedText
            transcriptView.text = savedText
            actionRow.visibility = View.VISIBLE
            if (savedMeta.isNotBlank()) {
                progressLabel.visibility = View.VISIBLE
                progressLabel.text = savedMeta
            }
        } else {
            transcriptView.text = "Condividi un vocale da WhatsApp verso Disint Voce, oppure scegli un file audio qui sotto.\n\nL'ultima trascrizione resta visibile finché non premi Cancella (o ne invii una nuova)."
            actionRow.visibility = View.GONE
            progressLabel.visibility = View.GONE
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

    private fun refreshModelUi() {
        val online = ModelManager.isOnlineTurbo(this)
        val selected = ModelManager.getSelectedModel(this)
        val ready = ModelManager.isModelReady(this, selected)

        if (online) {
            statusBadge.text = "TURBO ⚡"
            statusBadge.setTextColor(Color.parseColor("#38BDF8"))
            statusBadge.background = pillBg("#0C2438", "#38BDF8", 16)
        } else {
            statusBadge.text = if (ready) "OFFLINE ✓" else "DA SCARICARE"
            statusBadge.setTextColor(if (ready) Color.parseColor("#34D399") else Color.parseColor("#FBBF24"))
            statusBadge.background = if (ready) pillBg("#0D2B24", "#34D399", 16) else pillBg("#2B210B", "#FBBF24", 16)
        }

        modeButtonsBox.removeAllViews()
        listOf(
            false to "🔒 Offline\n100% locale",
            true to "⚡ Online Turbo\n~2s · 0 dati salvati"
        ).forEach { (isOnlineBtn, label) ->
            val active = online == isOnlineBtn
            val activeBg = if (isOnlineBtn) "#38BDF8" else "#34D399"
            val activeText = if (isOnlineBtn) Color.parseColor("#082F49") else Color.parseColor("#052E16")
            modeButtonsBox.addView(TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (active) activeText else Color.parseColor("#CBD5E1"))
                background = if (active) pillBg(activeBg, activeBg, 10) else pillBg("#1E293B", "#334155", 10)
                setPadding(dp(8), dp(9), dp(8), dp(9))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(4), 0, dp(4), 0)
                }
                setOnClickListener {
                    if (isBusy) return@setOnClickListener
                    ModelManager.setOnlineTurbo(this@MainActivity, isOnlineBtn)
                    refreshModelUi()
                    if (!isOnlineBtn) prewarmSelectedModel()
                }
            })
        }

        modelStatusText.text = when {
            online && ready -> "Online Turbo attivo (Groq large-v3-turbo · Zero Data Retention): trascrive audio da 3–4 min in ~2s. Se manca rete passa in automatico a Offline (${selected.label.substringBefore(" ")})."
            online -> "Online Turbo attivo (Groq large-v3-turbo · Zero Data Retention): ~2s anche per audio lunghi, nessun dato salvato. Puoi scaricare un modello qui sotto come paracadute offline."
            ready -> "Offline attivo: ${selected.label} (${selected.sizeLabel}). 100% sul telefono, zero internet."
            else -> "Primo utilizzo Offline: tocca un modello qui sotto (oppure attiva ⚡ Online Turbo sopra per partire subito senza download)."
        }

        modelButtonsBox.removeAllViews()
        ModelManager.MODELS.forEach { spec ->
            val isSel = spec.id == selected.id
            val isDown = ModelManager.isModelReady(this, spec)
            val txt = "${if (isSel) "● " else ""}${spec.label.substringBefore(" ")}\n${spec.sizeLabel}${if (isDown) " ✓" else ""}"
            modelButtonsBox.addView(TextView(this).apply {
                text = txt
                gravity = Gravity.CENTER
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (isSel) Color.parseColor("#052E16") else Color.parseColor("#CBD5E1"))
                background = if (isSel) pillBg("#34D399", "#34D399", 10) else pillBg("#1E293B", "#334155", 10)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(4), 0, dp(4), 0)
                }
                setOnClickListener {
                    if (isBusy) return@setOnClickListener
                    ModelManager.setSelectedModel(this@MainActivity, spec.id)
                    if (!ModelManager.isModelReady(this@MainActivity, spec)) {
                        startModelDownload(spec)
                    } else {
                        refreshModelUi()
                        prewarmSelectedModel()
                    }
                }
            })
        }

        langButtonsBox.removeAllViews()
        val curLang = ModelManager.getLanguage(this)
        listOf("it" to "Italiano (Consigliato)", "auto" to "Automatica").forEach { (code, label) ->
            val active = curLang == code
            langButtonsBox.addView(TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (active) Color.parseColor("#082F49") else Color.parseColor("#CBD5E1"))
                background = if (active) pillBg("#38BDF8", "#38BDF8", 10) else pillBg("#1E293B", "#334155", 10)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(4), 0, dp(4), 0)
                }
                setOnClickListener {
                    ModelManager.setLanguage(this@MainActivity, code)
                    refreshModelUi()
                }
            })
        }
    }

    private fun startModelDownload(spec: WhisperModelSpec, thenTranscribeUri: Uri? = null) {
        if (isBusy) return
        isBusy = true
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        progressLabel.visibility = View.VISIBLE
        progressLabel.text = "Scaricamento modello ${spec.label} (${spec.sizeLabel})…"

        scope.launch {
            try {
                ModelManager.downloadModel(this@MainActivity, spec) { pct, doneMb, totMb ->
                    runOnUiThread {
                        progressBar.progress = pct
                        progressLabel.text = "Scaricamento modello: $pct% ($doneMb / $totMb MB) — solo la prima volta"
                    }
                }
                isBusy = false
                progressBar.visibility = View.GONE
                progressLabel.visibility = View.GONE
                refreshModelUi()
                Toast.makeText(this@MainActivity, "Modello offline pronto!", Toast.LENGTH_SHORT).show()
                val uriToRun = thenTranscribeUri ?: pendingAudioUri
                if (uriToRun != null) {
                    pendingAudioUri = null
                    handleAudioUri(uriToRun)
                }
            } catch (e: Exception) {
                isBusy = false
                progressBar.visibility = View.GONE
                progressLabel.text = "Errore download: ${e.message}"
                refreshModelUi()
            }
        }
    }

    private fun handleAudioUri(uri: Uri) {
        if (isBusy) {
            Toast.makeText(this, "Trascrizione già in corso…", Toast.LENGTH_SHORT).show()
            return
        }

        val onlineMode = ModelManager.isOnlineTurbo(this)
        val spec = ModelManager.getSelectedModel(this)
        val lang = ModelManager.getLanguage(this)

        if (!onlineMode && !ModelManager.isModelReady(this, spec)) {
            pendingAudioUri = uri
            Toast.makeText(this, "Scarico il modello offline (solo la prima volta)…", Toast.LENGTH_LONG).show()
            startModelDownload(spec, uri)
            return
        }

        isBusy = true
        currentTranscript = ""
        actionRow.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressBar.progress = 0
        progressLabel.visibility = View.VISIBLE

        if (onlineMode) {
            progressLabel.text = "⚡ Invio cifrato Online Turbo (Zero Data Retention)…"
            transcriptView.text = "Trascrizione rapida in corso…"
            scope.launch {
                val t0 = System.currentTimeMillis()
                try {
                    val res = OnlineTranscriber.transcribe(this@MainActivity, uri, lang)
                    val elapsed = (System.currentTimeMillis() - t0) / 1000.0
                    currentTranscript = res.text.ifBlank { "(Nessun parlato rilevato nell'audio)" }
                    val meta = String.format("⚡ Online Turbo in %.1fs · large-v3-turbo · 0 dati salvati", elapsed)

                    transcriptView.text = currentTranscript
                    actionRow.visibility = View.VISIBLE
                    progressBar.progress = 100
                    progressBar.visibility = View.GONE
                    progressLabel.text = meta
                    ModelManager.saveLastTranscript(this@MainActivity, currentTranscript, meta)
                    isBusy = false
                } catch (e: Exception) {
                    // Fallback automatico trasparente a Offline se manca rete o limite raggiunto!
                    if (ModelManager.isModelReady(this@MainActivity, spec)) {
                        progressLabel.text = "Online non disponibile (${e.message ?: "rete"}) → passo a Offline…"
                        isBusy = false
                        runOfflineTranscription(uri, spec, lang, fallbackNote = "Fallback Offline · ")
                    } else {
                        progressBar.visibility = View.GONE
                        progressLabel.text = "Errore Online Turbo"
                        transcriptView.text = "Online non disponibile: ${e.message ?: "verifica connessione"}\n\nSuggerimento: scarica un modello Offline qui sotto per avere il paracadute automatico senza internet."
                        isBusy = false
                    }
                }
            }
            return
        }

        isBusy = false
        runOfflineTranscription(uri, spec, lang)
    }

    private fun runOfflineTranscription(
        uri: Uri,
        spec: WhisperModelSpec,
        lang: String,
        fallbackNote: String = ""
    ) {
        isBusy = true
        currentTranscript = ""
        actionRow.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressBar.progress = 0
        progressLabel.visibility = View.VISIBLE
        progressLabel.text = "${fallbackNote}Decodifica audio WhatsApp…"
        transcriptView.text = "Preparazione trascrizione offline…"

        val modelPath = ModelManager.modelFile(this, spec).absolutePath

        scope.launch {
            try {
                val totalStart = System.currentTimeMillis()
                val decodeJob = async { AudioDecoder.decodeToMono16k(this@MainActivity, uri) }
                val loadJob = async(Dispatchers.Default) { WhisperEngine.ensureLoaded(modelPath) }

                val samples = decodeJob.await()
                if (samples.isEmpty()) {
                    throw IllegalStateException("Audio vuoto o formato non leggibile")
                }

                val durationSec = (samples.size / 16000.0).toInt().coerceAtLeast(1)
                progressBar.isIndeterminate = false
                progressBar.progress = 5
                progressLabel.text = "${fallbackNote}Trascrizione offline… (audio ${durationSec}s)"

                val liveBuilder = StringBuilder()
                val transcribeStart = System.currentTimeMillis()

                val cb = object : WhisperProgressCallback {
                    override fun onProgress(percent: Int) {
                        val p = percent.coerceIn(5, 99)
                        val elapsedSec = (System.currentTimeMillis() - transcribeStart) / 1000.0
                        val etaText = if (p >= 10 && elapsedSec >= 0.4) {
                            val rem = ((elapsedSec * (100 - p)) / p).roundToInt().coerceAtLeast(1)
                            " · ~${rem}s rimanenti"
                        } else {
                            ""
                        }
                        runOnUiThread {
                            progressBar.isIndeterminate = false
                            progressBar.progress = p
                            progressLabel.text = "${fallbackNote}Trascrizione: $p%$etaText (audio ${durationSec}s)"
                        }
                    }

                    override fun onSegment(text: String) {
                        val clean = text.trim()
                        if (clean.isNotEmpty()) {
                            if (liveBuilder.isNotEmpty()) liveBuilder.append(" ")
                            liveBuilder.append(clean)
                            val partial = liveBuilder.toString()
                            runOnUiThread {
                                transcriptView.text = partial
                            }
                        }
                    }
                }

                val ptr = loadJob.await()
                if (ptr == 0L) {
                    throw IllegalStateException("Impossibile caricare il modello Whisper")
                }

                val text = withContext(Dispatchers.Default) {
                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                    val res = WhisperEngine.transcribe(modelPath, threads, lang, samples, cb)
                    samples.fill(0f)
                    res.trim()
                }

                val elapsed = ((System.currentTimeMillis() - totalStart) / 1000.0)
                currentTranscript = text.ifBlank { "(Nessun parlato rilevato nell'audio)" }
                val meta = String.format("✓ %sCompletata offline in %.1fs (audio %ds) · %s", fallbackNote, elapsed, durationSec, spec.label.substringBefore(" "))

                transcriptView.text = currentTranscript
                actionRow.visibility = View.VISIBLE
                progressBar.progress = 100
                progressBar.visibility = View.GONE
                progressLabel.text = meta

                ModelManager.saveLastTranscript(this@MainActivity, currentTranscript, meta)
            } catch (e: Exception) {
                progressBar.visibility = View.GONE
                progressLabel.text = "Errore trascrizione"
                transcriptView.text = "Errore: ${e.message ?: "Impossibile leggere questo file audio"}"
            } finally {
                isBusy = false
            }
        }
    }

    private fun copyTranscript() {
        if (currentTranscript.isBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Trascrizione", currentTranscript))
        Toast.makeText(this, "Testo copiato negli appunti", Toast.LENGTH_SHORT).show()
    }

    private fun wipeTranscript() {
        currentTranscript = ""
        ModelManager.clearLastTranscript(this)
        transcriptView.text = "Trascrizione cancellata.\n\nCondividi un nuovo vocale da WhatsApp verso Disint Voce."
        actionRow.visibility = View.GONE
        progressLabel.visibility = View.GONE
        Toast.makeText(this, "Trascrizione eliminata", Toast.LENGTH_SHORT).show()
    }

    private fun makeCard(bgHex: String, borderHex: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg(bgHex, borderHex, 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
    }

    private fun makeActionButton(label: String, bgHex: String, textColor: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textColor)
            background = pillBg(bgHex, bgHex, 12)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { onClick() }
        }
    }

    private fun pillBg(bgHex: String, strokeHex: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        // Mantiene WhisperEngine caldo in RAM a livello di processo per trascrizioni istantanee!
    }
}
