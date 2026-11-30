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

class MainActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var whisperCtxPtr: Long = 0L
    private var loadedModelPath: String? = null
    private var pendingAudioUri: Uri? = null
    private var isBusy: Boolean = false

    // Stato SOLO in RAM: mai salvato su disco, sparisce alla chiusura!
    private var currentTranscript: String = ""

    private lateinit var statusBadge: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var progressLabel: TextView
    private lateinit var transcriptView: TextView
    private lateinit var actionRow: LinearLayout
    private lateinit var modelStatusText: TextView
    private lateinit var modelButtonsBox: LinearLayout
    private lateinit var langButtonsBox: LinearLayout

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            handleAudioUri(uri)
        }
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
            text = "100% Offline · Zero salvataggi · Effimera"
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

        // Progress box (visibile durante download modello o trascrizione)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)).apply {
                bottomMargin = dp(6)
            }
        }
        progressLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#38BDF8"))
            visibility = View.GONE
            setPadding(0, 0, 0, dp(10))
        }
        body.addView(progressBar)
        body.addView(progressLabel)

        // Card Trascrizione (area principale)
        val resultCard = makeCard("#111B2E", "#34D399")
        resultCard.addView(TextView(this).apply {
            text = "TRASCRIZIONE (SOLO IN MEMORIA)"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#34D399"))
        })
        transcriptView = TextView(this).apply {
            text = "Condividi un vocale da WhatsApp verso Disint Voce, oppure scegli un file audio qui sotto.\n\nNulla viene salvato: quando chiudi l'app il testo sparisce."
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

        val btnClear = makeActionButton("🗑 Pulisci", "#1E293B", Color.WHITE) {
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

        // Card Motore Offline (Modello + Lingua)
        val setupCard = makeCard("#141C2E", "#26334D")
        setupCard.addView(TextView(this).apply {
            text = "MOTORE WHISPER OFFLINE"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#94A3B8"))
        })
        modelStatusText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(6), 0, dp(10))
        }
        setupCard.addView(modelStatusText)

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

        // Pulsante chiudi & dimentica
        val btnExit = makeActionButton("✕ Chiudi e cancella dalla memoria", "#3B1219", Color.parseColor("#FCA5A5")) {
            wipeTranscript()
            finishAndRemoveTask()
        }
        body.addView(btnExit)

        scroll.addView(body)
        root.addView(scroll)
        setContentView(root)

        // Gestione sicura WindowInsets (Android 15/16/17 edge-to-edge)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(dp(16), sys.top + dp(12), dp(16), dp(12))
            body.setPadding(dp(14), dp(12), dp(14), sys.bottom + dp(20))
            insets
        }

        refreshModelUi()
        extractSharedAudio(intent)?.let { handleAudioUri(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedAudio(intent)?.let { handleAudioUri(it) }
    }

    // NON salviamo nulla nello stato di sistema!
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.clear()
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
        val selected = ModelManager.getSelectedModel(this)
        val ready = ModelManager.isModelReady(this, selected)

        statusBadge.text = if (ready) "OFFLINE ✓" else "DA SCARICARE"
        statusBadge.setTextColor(if (ready) Color.parseColor("#34D399") else Color.parseColor("#FBBF24"))
        statusBadge.background = if (ready) pillBg("#0D2B24", "#34D399", 16) else pillBg("#2B210B", "#FBBF24", 16)

        modelStatusText.text = if (ready) {
            "Modello pronto sul telefono: ${selected.label} (${selected.sizeLabel}). Funziona anche senza internet!"
        } else {
            "Primo utilizzo: tocca un modello qui sotto per scaricarlo 1 volta sola sul telefono (poi è 100% offline)."
        }

        modelButtonsBox.removeAllViews()
        ModelManager.MODELS.forEach { spec ->
            val isSel = spec.id == selected.id
            val isDown = ModelManager.isModelReady(this, spec)
            val txt = "${if (isSel) "● " else ""}${spec.label.substringBefore(" ")}\n${spec.sizeLabel}${if (isDown) " ✓" else ""}"
            val btn = TextView(this).apply {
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
                    }
                }
            }
            modelButtonsBox.addView(btn)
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
        progressLabel.text = "Scaricamento modello offline ${spec.label} (${spec.sizeLabel})…"

        scope.launch {
            try {
                ModelManager.downloadModel(this@MainActivity, spec) { pct, doneMb, totMb ->
                    runOnUiThread {
                        progressBar.progress = pct
                        progressLabel.text = "Scaricamento modello: $pct% ($doneMb / $totMb MB) — solo questa prima volta"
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
        val spec = ModelManager.getSelectedModel(this)
        if (!ModelManager.isModelReady(this, spec)) {
            pendingAudioUri = uri
            Toast.makeText(this, "Scarico il modello offline (solo la prima volta)…", Toast.LENGTH_LONG).show()
            startModelDownload(spec, uri)
            return
        }
        if (isBusy) {
            Toast.makeText(this, "Trascrizione già in corso…", Toast.LENGTH_SHORT).show()
            return
        }

        isBusy = true
        currentTranscript = ""
        actionRow.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressLabel.visibility = View.VISIBLE
        progressLabel.text = "Decodifica audio WhatsApp in RAM…"
        transcriptView.text = "Elaborazione 100% offline in corso…"

        val modelPath = ModelManager.modelFile(this, spec).absolutePath
        val lang = ModelManager.getLanguage(this)

        scope.launch {
            try {
                val t0 = System.currentTimeMillis()
                val samples = AudioDecoder.decodeToMono16k(this@MainActivity, uri)
                if (samples.isEmpty()) {
                    throw IllegalStateException("Audio vuoto o formato non leggibile")
                }

                val durationSec = (samples.size / 16000.0).toInt().coerceAtLeast(1)
                progressLabel.text = "Trascrizione offline (${durationSec}s di audio)…"

                val text = withContext(Dispatchers.Default) {
                    if (whisperCtxPtr == 0L || loadedModelPath != modelPath) {
                        if (whisperCtxPtr != 0L) {
                            WhisperNative.freeContext(whisperCtxPtr)
                            whisperCtxPtr = 0L
                        }
                        whisperCtxPtr = WhisperNative.initContext(modelPath)
                        loadedModelPath = modelPath
                    }
                    if (whisperCtxPtr == 0L) {
                        throw IllegalStateException("Impossibile caricare il modello Whisper")
                    }
                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                    val res = WhisperNative.transcribe(whisperCtxPtr, threads, lang, samples)
                    // Azzera subito i campioni audio in RAM
                    samples.fill(0f)
                    res.trim()
                }

                val elapsed = ((System.currentTimeMillis() - t0) / 1000.0)
                currentTranscript = text.ifBlank { "(Nessun parlato rilevato nell'audio)" }
                transcriptView.text = currentTranscript
                actionRow.visibility = View.VISIBLE
                progressBar.visibility = View.GONE
                progressLabel.text = String.format("✓ Completata offline in %.1f s (audio %ds) · Non salvata", elapsed, durationSec)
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
        transcriptView.text = "Memoria pulita.\n\nCondividi un nuovo vocale da WhatsApp verso Disint Voce."
        actionRow.visibility = View.GONE
        progressLabel.visibility = View.GONE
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
        currentTranscript = ""
        scope.cancel()
        if (whisperCtxPtr != 0L) {
            WhisperNative.freeContext(whisperCtxPtr)
            whisperCtxPtr = 0L
        }
    }
}
