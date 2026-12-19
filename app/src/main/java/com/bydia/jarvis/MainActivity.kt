package com.bydia.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Tela simples: colar a chave do Gemini uma vez, ver o estado e instalar atualizações.
 * Depois disso o Jarvis funciona só por voz.
 */
class MainActivity : Activity() {

    companion object {
        const val EXTRA_INSTALL = "install_update"
        private const val REQ_MIC = 10
    }

    private lateinit var prefs: Prefs
    private lateinit var stateText: TextView
    private lateinit var heardText: TextView
    private lateinit var errorText: TextView
    private lateinit var usageText: TextView
    private lateinit var micText: TextView
    private lateinit var sessionText: TextView
    private lateinit var updateText: TextView
    private lateinit var installButton: Button
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var diagBox: LinearLayout
    private val ui = Handler(Looper.getMainLooper())

    private val refresher = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(buildLayout())
        askMicPermission()
        if (intent?.getBooleanExtra(EXTRA_INSTALL, false) == true) {
            Updater.install(this, prefs)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_INSTALL, false) == true) {
            Updater.install(this, prefs)
        }
    }

    override fun onResume() {
        super.onResume()
        ui.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(refresher)
    }

    private fun askMicPermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS),
                REQ_MIC
            )
        } else {
            JarvisService.start(this)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                restartService()
            } else {
                Toast.makeText(this, "Sem o microfone o Jarvis não consegue te ouvir.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restartService() {
        stopService(Intent(this, JarvisService::class.java))
        ui.postDelayed({ JarvisService.start(this) }, 500)
    }

    private fun refresh() {
        stateText.text = "Estado: " + (if (JarvisService.running) Status.state else "Desligado")
        heardText.text = "Última coisa que ouvi: " + Status.lastHeard.ifBlank { "-" } +
            (Status.heardHistory().let { if (it.isBlank()) "" else "\nOuvi antes: $it" }) +
            "\nPalavras de chamada (" + Status.wakeMode.ifBlank { "-" } + "): " + Status.activeWakeWords.ifBlank { "-" } +
            (if (Status.configInfo.isBlank()) "" else "\n" + Status.configInfo)
        errorText.text = if (Status.lastError.isBlank()) "" else "Aviso: " + Status.lastError
        usageText.text = "Uso: " + prefs.usageMinutesText()
        micText.text = "Microfone: " + Status.micInfo.ifBlank { "-" } + "   Nível agora: " + Status.micLevel +
            (if (Status.micReport.isBlank()) "" else "\nTeste das entradas: " + Status.micReport)
        sessionText.text = "Última conversa: " + Status.lastSession.ifBlank { "-" } +
            "   Som: " + Status.audioFocus.ifBlank { "-" } +
            (if (Status.musicInfo.isBlank()) "" else "\n" + Status.musicInfo) +
            (if (Status.soundTest.isBlank()) "" else "\nTeste de som: " + Status.soundTest)
        updateText.text = "Versão ${BuildConfig.VERSION_NAME}. " + Status.updateInfo
        installButton.visibility = if (Updater.hasPending(prefs)) View.VISIBLE else View.GONE
        val p = Status.downloadProgress
        if (p >= 0) {
            val mb = Status.downloadDone / 1048576.0
            val totalMb = Status.downloadTotal / 1048576.0
            progressText.text = Status.downloadLabel + ": " + p + "%  (" +
                String.format("%.1f", mb) + " de " + String.format("%.1f", totalMb) + " MB)"
            progressBar.progress = p
            progressText.visibility = View.VISIBLE
            progressBar.visibility = View.VISIBLE
        } else {
            progressText.text = Status.downloadLabel
            progressText.visibility = if (Status.downloadLabel.isBlank()) View.GONE else View.VISIBLE
            progressBar.visibility = View.GONE
        }
    }

    /** Lista quem está gravando e os apps com microfone. Tocar num app abre a tela dele para desativar. */
    private fun showMicDiagnostics() {
        diagBox.removeAllViews()
        val pad = (8 * resources.displayMetrics.density).toInt()
        fun line(text: String, color: Int = Color.WHITE, size: Float = 18f) = TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            setPadding(0, pad, 0, pad)
        }
        diagBox.addView(line(Diagnostics.recordingSummary(this), Color.rgb(140, 220, 255)))
        diagBox.addView(line("Apps com permissão de microfone (toque para abrir e desativar). Os suspeitos estão em amarelo:", Color.WHITE, 18f))
        val apps = Diagnostics.micApps(this)
        if (apps.isEmpty()) diagBox.addView(line("Nenhum app encontrado.", Color.GRAY))
        for (a in apps) {
            val color = if (a.suspect) Color.rgb(255, 210, 80) else Color.rgb(200, 200, 200)
            val tag = if (a.system) " [sistema]" else ""
            val row = line("• " + a.label + tag + "\n   " + a.pkg, color, 18f)
            row.setOnClickListener {
                try {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (e: Exception) {
                    Toast.makeText(this, "Não deu para abrir: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            diagBox.addView(row)
        }
    }

    private fun buildLayout(): View {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad * 2, pad * 2, pad * 2, pad * 2)
        }

        fun label(text: String, size: Float = 20f, bold: Boolean = false): TextView =
            TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(Color.WHITE)
                if (bold) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, pad / 2, 0, pad / 2)
            }

        fun button(text: String, onClick: () -> Unit): Button =
            Button(this).apply {
                this.text = text
                textSize = 20f
                setOnClickListener { onClick() }
            }

        root.addView(label("Jarvis", 34f, true))
        stateText = label("Estado: -", 24f, true)
        root.addView(stateText)
        heardText = label("Última coisa que ouvi: -")
        root.addView(heardText)
        errorText = label("", 18f).apply { setTextColor(Color.rgb(255, 190, 90)) }
        root.addView(errorText)
        micText = label("Microfone: -", 18f)
        root.addView(micText)
        sessionText = label("Última conversa: -", 18f)
        root.addView(sessionText)
        usageText = label("Uso: -")
        root.addView(usageText)

        root.addView(label("Chave do Gemini (Google AI Studio)", 20f, true))
        val keyInput = EditText(this).apply {
            hint = if (prefs.apiKey.isBlank()) "Cole a chave aqui" else "Chave já salva (cole outra para trocar)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textSize = 20f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        root.addView(keyInput)
        root.addView(button("Salvar chave") {
            val k = keyInput.text.toString().trim()
            if (k.isNotEmpty()) {
                prefs.apiKey = k
                keyInput.setText("")
                keyInput.hint = "Chave já salva (cole outra para trocar)"
                Toast.makeText(this, "Chave salva. Agora é só dizer \"Jarvis\".", Toast.LENGTH_LONG).show()
            }
        })

        root.addView(button("Testar agora (como se dissesse Jarvis)") {
            JarvisService.start(this, JarvisService.ACTION_WAKE)
        })
        root.addView(button("Testar som (1 a 4 bipes + voz)") { SoundTest.runAll(this) })
        root.addView(button("Quem está usando o microfone?") { showMicDiagnostics() })
        root.addView(label("Abrir tela de USB da BYD (para ligar o ADB). Tente um botão de cada vez:", 18f, true))
        val bydScreens = listOf(
            "1) Tela da senha (verificação)" to "android.byd.intent.action.INPUT_CODE_VERIFICATION",
            "2) Verificação" to "android.byd.intent.action.VERIFICATION",
            "3) Configurações de ADB" to "android.byd.intent.action.ADB_SETTINGS",
            "4) Opções de desenvolvedor da BYD" to "android.byd.intent.action.DEVELOPMENT_SETTINGS"
        )
        for ((title, action) in bydScreens) {
            root.addView(button(title) {
                val tries = listOf(
                    Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    Intent(action).setPackage("com.byd.byddevelopmenttools").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                var opened = false
                var lastError = ""
                for (i in tries) {
                    try {
                        startActivity(i)
                        opened = true
                        break
                    } catch (e: Exception) {
                        lastError = e.message ?: e.javaClass.simpleName
                    }
                }
                if (!opened) {
                    Toast.makeText(this, "Essa tela não abriu: $lastError", Toast.LENGTH_LONG).show()
                }
            })
        }
        root.addView(button("Verificar ADB") {
            diagBox.removeAllViews()
            val t = TextView(this).apply {
                text = "Verificando o ADB..."
                textSize = 20f
                setTextColor(Color.rgb(140, 220, 255))
            }
            diagBox.addView(t)
            Thread {
                val r = AdbCheck.run(this)
                runOnUiThread { t.text = r }
            }.start()
        })
        diagBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(diagBox)
        root.addView(button("Reiniciar o Jarvis") { restartService() })

        updateText = label("", 18f)
        root.addView(updateText)
        progressText = label("", 18f)
        progressText.visibility = View.GONE
        root.addView(progressText)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            minimumHeight = pad
            visibility = View.GONE
        }
        root.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, pad * 2))
        root.addView(button("Procurar atualização") {
            Status.updateInfo = "Procurando..."
            JarvisService.start(this, JarvisService.ACTION_CHECK_UPDATE)
        })
        installButton = button("Instalar atualização") { Updater.install(this, prefs) }
        installButton.visibility = View.GONE
        root.addView(installButton)

        return ScrollView(this).apply {
            setBackgroundColor(Color.rgb(12, 18, 28))
            addView(root)
            (root.layoutParams as? android.widget.FrameLayout.LayoutParams)?.gravity = Gravity.TOP
        }
    }
}
