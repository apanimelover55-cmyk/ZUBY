package com.zuby.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zuby.app.R
import com.zuby.app.agent.Phase
import com.zuby.app.data.AppSettings
import com.zuby.app.data.SecretStore
import com.zuby.app.service.SessionBus
import com.zuby.app.service.ZubyService
import com.zuby.app.stt.SpeechModels
import com.zuby.app.stt.SttPrefs
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var settings: AppSettings
    private lateinit var secrets: SecretStore

    private lateinit var idleGroup: View
    private lateinit var liveGroup: View
    private lateinit var historyGroup: View
    private lateinit var tipsGroup: View
    private lateinit var setupCard: View
    private lateinit var setupTitle: TextView
    private lateinit var setupDetail: TextView
    private lateinit var statusIcon: ImageView
    private lateinit var statusLabel: TextView
    private lateinit var statusDetail: TextView
    private lateinit var timeline: LinearLayout
    private lateinit var timelineEmpty: View
    private lateinit var talk: TextView
    private lateinit var haloOuter: View
    private lateinit var haloInner: View
    private lateinit var modelsLine: TextView
    private lateinit var chatInput: EditText
    private lateinit var chatSend: TextView

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!offerSpeech()) start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        settings = AppSettings(this)
        secrets = SecretStore(this)

        idleGroup = findViewById(R.id.idle_group)
        liveGroup = findViewById(R.id.live_group)
        historyGroup = findViewById(R.id.history_group)
        tipsGroup = findViewById(R.id.tips_group)
        setupCard = findViewById(R.id.setup_card)
        setupTitle = findViewById(R.id.setup_title)
        setupDetail = findViewById(R.id.setup_detail)
        statusIcon = findViewById(R.id.status_icon)
        statusLabel = findViewById(R.id.status_label)
        statusDetail = findViewById(R.id.status_detail)
        timeline = findViewById(R.id.timeline)
        timelineEmpty = findViewById(R.id.timeline_empty)
        talk = findViewById(R.id.talk)
        haloOuter = findViewById(R.id.halo_outer)
        haloInner = findViewById(R.id.halo_inner)
        modelsLine = findViewById(R.id.models_line)
        chatInput = findViewById(R.id.chat_input)
        chatSend = findViewById(R.id.chat_send)

        findViewById<ImageButton>(R.id.settings).setOnClickListener { openSettings() }
        setupCard.setOnClickListener { openSettings() }
        talk.setOnClickListener { onTalk() }
        chatSend.setOnClickListener { onSendChat() }
        chatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                onSendChat()
                true
            } else {
                false
            }
        }
        findViewById<View>(R.id.payment_off).setOnClickListener {
            ZubyService.instance?.turnOffAccess()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { SessionBus.running.collect { refresh() } }
                launch { SessionBus.serviceConnected.collect { refresh() } }
                launch { SessionBus.wakeListening.collect { refresh() } }
                launch {
                    SessionBus.status.collect { s ->
                        statusLabel.text = if (s.countdown != null) "${s.label} in ${s.countdown}" else s.label
                        statusDetail.text = s.detail
                        statusDetail.visibility = if (s.detail.isEmpty()) View.GONE else View.VISIBLE
                        statusLabel.setTextColor(
                            ContextCompat.getColor(
                                this@MainActivity,
                                when (s.phase) {
                                    Phase.ERROR -> R.color.error
                                    Phase.CONFIRMING -> R.color.amber
                                    else -> R.color.text_primary
                                }
                            )
                        )
                    }
                }
                launch {
                    SessionBus.timeline.collect {
                        renderTimeline(it)
                        refreshHistoryVisibility()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    private fun onSendChat() {
        val message = chatInput.text.toString().trim()
        if (message.isEmpty()) return
        if (!Setup.accessibilityOn()) {
            Toast.makeText(this, "Turn on Accessibility in Settings first", Toast.LENGTH_SHORT).show()
            openSettings()
            return
        }
        if (!Setup.keySaved(this, secrets)) {
            Toast.makeText(this, "Add an AI key in Settings first", Toast.LENGTH_SHORT).show()
            openSettings()
            return
        }
        val service = ZubyService.instance ?: return openSettings()
        val problem = service.sendText(message)
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
        } else {
            chatInput.text.clear()
            refreshHistoryVisibility()
        }
    }

    private fun onTalk() {
        if (SessionBus.running.value) {
            ZubyService.instance?.stopSession()
            return
        }
        val missing = Setup.missing(this, secrets)
        if (missing.isNotEmpty()) {
            Toast.makeText(this, "Finish setup first: ${missing.first()}", Toast.LENGTH_SHORT).show()
            openSettings()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (offerSpeech()) return
        start()
    }

    /**
     * The first time Talk is tapped without the on-device speech models, offer them once.
     * True when the offer is showing; the session starts when it's answered.
     */
    private fun offerSpeech(): Boolean {
        val prefs = SttPrefs(this)
        val mb = SpeechModels.missingMb(this, settings.language)
        if (prefs.offered || mb == 0 || SpeechModels.downloading) return false
        prefs.offered = true
        MaterialAlertDialogBuilder(this)
            .setTitle("Hear you better, on this phone?")
            .setMessage(
                "ZUBY can listen with free speech models that run on your phone, in English and Telugu. " +
                    "It's a one-time download of about $mb MB, best on Wi-Fi. Until it finishes, " +
                    "the phone's own recognizer is used. You can do this later in Settings."
            )
            .setPositiveButton("Download") { _, _ ->
                SpeechModels.download(this, settings.language)
                Toast.makeText(this, "Downloading speech models. Settings shows the progress.", Toast.LENGTH_LONG).show()
                start()
            }
            .setNegativeButton("Not now") { _, _ -> start() }
            .setCancelable(false)
            .show()
        return true
    }

    private fun start() {
        val service = ZubyService.instance ?: return openSettings()
        val problem = service.startSession(withVoice = true)
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
        } else {
            moveTaskToBack(true)
        }
        refresh()
    }

    private fun refreshHistoryVisibility() {
        if (!::historyGroup.isInitialized) return
        val hasHistory = SessionBus.timeline.value.isNotEmpty()
        val running = SessionBus.running.value
        historyGroup.visibility = if (running || hasHistory) View.VISIBLE else View.GONE
        timelineEmpty.visibility = if (hasHistory) View.GONE else View.VISIBLE
    }

    private fun applyAccent() {
        val accent = AccentTheme.current(this)
        haloOuter.background = AccentTheme.oval(accent.haloOuter)
        haloInner.background = AccentTheme.oval(accent.haloInner)
        statusIcon.background = AccentTheme.oval(accent.color)
        chatSend.background = AccentTheme.rippleRounded(this, accent.color, 20)
        chatSend.setTextColor(accent.onAccent)
        val running = SessionBus.running.value
        if (!running) {
            talk.background = AccentTheme.rippleOval(accent.color)
            talk.setTextColor(accent.onAccent)
        } else {
            talk.setBackgroundResource(R.drawable.bg_talk_stop)
            talk.setTextColor(ContextCompat.getColor(this, R.color.stop_text))
        }
    }

    private fun refresh() {
        findViewById<View>(R.id.payment_off).visibility = if (Setup.accessibilityOn()) View.VISIBLE else View.GONE
        if (!::talk.isInitialized) return
        val running = SessionBus.running.value
        val hasHistory = SessionBus.timeline.value.isNotEmpty()
        val missing = Setup.missing(this, secrets)

        idleGroup.visibility = if (running) View.GONE else View.VISIBLE
        liveGroup.visibility = if (running) View.VISIBLE else View.GONE
        tipsGroup.visibility = if (running || hasHistory) View.GONE else View.VISIBLE
        haloOuter.visibility = if (running) View.INVISIBLE else View.VISIBLE
        haloInner.visibility = if (running) View.INVISIBLE else View.VISIBLE
        refreshHistoryVisibility()

        talk.text = if (running) "Stop" else "Talk"
        applyAccent()
        renderTimeline(SessionBus.timeline.value)

        if (missing.isEmpty() || running) {
            setupCard.visibility = View.GONE
        } else {
            setupCard.visibility = View.VISIBLE
            setupTitle.text = "Finish setup · ${Setup.TOTAL - missing.size} of ${Setup.TOTAL} done"
            setupDetail.text = "Next: ${missing.first()}"
        }

        val backup = settings.fallbackModel
        val modelText = Names.model(settings.primaryModel) +
            if (backup.isNotBlank() && backup != settings.primaryModel) "  ·  backup ${Names.model(backup)}" else ""
        modelsLine.text = if (!running && SessionBus.wakeListening.value) {
            "Wake word on (\u201C${settings.wakePhrase}\u201D)  ·  $modelText"
        } else {
            modelText
        }
    }

    private fun renderTimeline(steps: List<Pair<String, String>>) {
        timeline.removeAllViews()
        val shown = steps.takeLast(20)
        timelineEmpty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        shown.forEachIndexed { i, (what, detail) ->
            val last = i == shown.size - 1
            timeline.addView(stepRow(what, detail, last))
        }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun stepRow(what: String, detail: String, last: Boolean): View {
        val accent = AccentTheme.current(this)
        val dotColor = when (what) {
            "Heard" -> ContextCompat.getColor(this, R.color.text_muted)
            "Problem", "Refused" -> ContextCompat.getColor(this, R.color.error)
            "Your turn" -> ContextCompat.getColor(this, R.color.amber)
            "Done", "Answered" -> ContextCompat.getColor(this, R.color.text_primary)
            else -> accent.color
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(dp(14), LinearLayout.LayoutParams.MATCH_PARENT)
        }
        rail.addView(View(this).apply {
            background = AccentTheme.oval(dotColor)
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { topMargin = dp(6) }
        })
        if (!last) {
            rail.addView(View(this).apply {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.surface_line))
                layoutParams = LinearLayout.LayoutParams(dp(2), 0, 1f).apply { topMargin = dp(4) }
            })
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
            setPadding(0, 0, 0, dp(16))
        }
        texts.addView(TextView(this).apply {
            text = what
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(dp(92), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        texts.addView(TextView(this).apply {
            text = detail
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(rail)
        row.addView(texts)
        return row
    }
}
