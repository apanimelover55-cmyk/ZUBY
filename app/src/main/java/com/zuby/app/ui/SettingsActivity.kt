package com.zuby.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zuby.app.BuildConfig
import com.zuby.app.R
import com.zuby.app.data.AppSettings
import com.zuby.app.data.SecretStore
import com.zuby.app.model.ApiKeys
import com.zuby.app.phone.PaymentApps
import com.zuby.app.phone.PaymentPolicy
import com.zuby.app.service.SessionBus
import com.zuby.app.service.ZubyService
import com.zuby.app.stt.SpeechModels
import com.zuby.app.stt.SttPrefs
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private lateinit var settings: AppSettings
    private lateinit var secrets: SecretStore
    private lateinit var setupRows: LinearLayout
    private lateinit var modelRows: LinearLayout
    private lateinit var assistantRows: LinearLayout
    private lateinit var appearanceRows: LinearLayout
    private lateinit var helpRows: LinearLayout

    private var enableWakeAfterMic = false
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (enableWakeAfterMic) {
            enableWakeAfterMic = false
            if (granted) {
                settings.wakeWord = true
                ZubyService.instance?.updateWakeWord()
                toast("Wake word enabled (\u201C${settings.wakePhrase}\u201D)")
            } else {
                toast("Allow microphone permission to use wake word")
            }
        }
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        settings = AppSettings(this)
        secrets = SecretStore(this)
        setupRows = findViewById(R.id.setup_rows)
        modelRows = findViewById(R.id.model_rows)
        assistantRows = findViewById(R.id.assistant_rows)
        appearanceRows = findViewById(R.id.appearance_rows)
        helpRows = findViewById(R.id.help_rows)
        findViewById<ImageButton>(R.id.back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.version).text = "ZUBY ${BuildConfig.VERSION_NAME}"
        // The speech download keeps going in the background; its row follows it here.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                SpeechModels.state.collect { render() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun chooseExcludedApps() {
        val automatic = PaymentPolicy(PaymentApps.automatic(this))
        val selected = PaymentApps.extra(this).toMutableSet()
        val apps = packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .filter { it.first != packageName && !automatic.protects(it.first) }
            .sortedBy { it.second.lowercase() }
        MaterialAlertDialogBuilder(this)
            .setTitle("Stop active sessions when I open…")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(),
                BooleanArray(apps.size) { apps[it].first in selected }) { _, i, checked ->
                if (checked) selected.add(apps[i].first) else selected.remove(apps[i].first)
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton(if (SessionBus.running.value) "Save and stop session" else "Save") { _, _ ->
                PaymentApps.save(this, selected)
                ZubyService.instance?.reloadPaymentApps()
            }.show()
    }

    private fun render() {
        val accent = AccentTheme.current(this)

        setupRows.removeAllViews()
        val accessibility = Setup.accessibilityOn()
        val mic = Setup.micAllowed(this)
        val key = secrets.openRouterKey
        val freeOn = settings.freeBrain && secrets.geminiKey.isNotBlank()
        setupRows.addView(row("Accessibility", if (accessibility) "On" else "Turn on", done = accessibility) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        setupRows.addView(row("Excluded apps", "Stops active sessions") { chooseExcludedApps() })
        setupRows.addView(row("Microphone", if (mic) "Allowed" else "Allow", done = mic) {
            if (mic) openAppSettings() else askMic.launch(Manifest.permission.RECORD_AUDIO)
        })
        setupRows.addView(row("OpenRouter key", when {
            key.isBlank() -> if (freeOn) "Not needed" else "Add"
            ApiKeys.wrongService(key, ApiKeys.Kind.OPENROUTER) -> "Check: not an OpenRouter key"
            else -> "Saved"
        }, done = key.isNotBlank() || freeOn) {
            editKey()
        })
        setupRows.addView(row("Free Google AI brain", if (freeOn) "On" else "Off · free key") {
            editFreeBrain()
        })
        setupRows.addView(speechRow())

        modelRows.removeAllViews()
        modelRows.addView(row("Main", Names.model(settings.primaryModel)) { pickModel(main = true) })
        modelRows.addView(row("Backup", Names.model(settings.fallbackModel)) { pickModel(main = false) })
        modelRows.addView(row("Speech language", Names.language(settings.language)) { pickLanguage() })

        assistantRows.removeAllViews()
        assistantRows.addView(row("Before sending or calling", if (settings.askFirst) "Ask me" else "3-second countdown") {
            pickConfirmStyle()
        })
        assistantRows.addView(
            toggleRow(
                title = "Wake word",
                subtitle = if (settings.wakeWord) "Listening for \u201C${settings.wakePhrase}\u201D" else "Off to save battery",
                checked = settings.wakeWord,
                accent = accent,
            ) { wantOn ->
                if (wantOn && !Setup.micAllowed(this)) {
                    enableWakeAfterMic = true
                    askMic.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    settings.wakeWord = wantOn
                    ZubyService.instance?.updateWakeWord()
                    if (wantOn && !Setup.accessibilityOn()) {
                        toast("Turn on Accessibility so wake word can run")
                    } else {
                        toast(if (wantOn) "Wake word on (\u201C${settings.wakePhrase}\u201D)" else "Wake word off")
                    }
                    render()
                }
            }
        )
        assistantRows.addView(row("Wake phrase", "\u201C${settings.wakePhrase}\u201D") { editWakePhrase() })

        appearanceRows.removeAllViews()
        appearanceRows.addView(accentRow(accent) { pickAccentColor() })

        helpRows.removeAllViews()
        helpRows.addView(row("Session log", "For bug reports") { showLog() })
        helpRows.addView(row("Report a problem", "GitHub") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/apanimelover55-cmyk/ZUBY/issues/new/choose")))
        })
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun row(title: String, value: String, done: Boolean? = null, onClick: () -> Unit): View {
        val accent = AccentTheme.current(this)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_row)
            minimumHeight = dp(58)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        }
        if (done != null) {
            val badge = FrameLayout(this).apply {
                background = if (done) AccentTheme.oval(accent.dim) else ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_todo)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) }
            }
            if (done) {
                badge.addView(ImageView(this).apply {
                    val icon = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_check)?.mutate()
                    if (icon != null) {
                        DrawableCompat.setTint(icon, accent.color)
                        setImageDrawable(icon)
                    } else {
                        setImageResource(R.drawable.ic_check)
                    }
                })
            }
            row.addView(badge)
        }
        row.addView(TextView(this).apply {
            text = title
            setTextAppearance(R.style.RowTitle)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = value
            setTextAppearance(R.style.RowValue)
            if (done == false) setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.amber))
        })
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(10) }
        })
        return row
    }

    private fun toggleRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        accent: AccentTheme.Accent,
        onToggle: (Boolean) -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_row)
            minimumHeight = dp(64)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(TextView(this).apply {
            text = title
            setTextAppearance(R.style.RowTitle)
        })
        texts.addView(TextView(this).apply {
            text = subtitle
            setTextAppearance(R.style.RowValue)
            setPadding(0, dp(2), 0, 0)
        })
        val toggle = SwitchCompat(this).apply {
            isChecked = checked
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(accent.color, Color.parseColor("#8A8DAA")))
            trackTintList = ColorStateList(states, intArrayOf(AccentTheme.withAlpha(accent.color, 0x66), Color.parseColor("#25284A")))
            setOnClickListener { onToggle(isChecked) }
        }
        row.setOnClickListener {
            toggle.isChecked = !toggle.isChecked
            onToggle(toggle.isChecked)
        }
        row.addView(texts)
        row.addView(toggle)
        return row
    }

    private fun accentRow(accent: AccentTheme.Accent, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_row)
            minimumHeight = dp(58)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        }
        row.addView(TextView(this).apply {
            text = "Theme color"
            setTextAppearance(R.style.RowTitle)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(View(this).apply {
            background = AccentTheme.oval(accent.color)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) }
        })
        row.addView(TextView(this).apply {
            text = accent.label
            setTextAppearance(R.style.RowValue)
        })
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(10) }
        })
        return row
    }

    private fun pickAccentColor() {
        val presets = AccentTheme.presets
        val currentId = settings.accent
        val adapter = object : ArrayAdapter<AccentTheme.Accent>(this, android.R.layout.simple_list_item_1, presets) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val preset = presets[position]
                val selected = preset.id == currentId
                return LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(24), dp(14), dp(24), dp(14))
                    addView(View(this@SettingsActivity).apply {
                        background = AccentTheme.oval(preset.color)
                        layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(14) }
                    })
                    addView(TextView(this@SettingsActivity).apply {
                        text = preset.label
                        setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.text_primary))
                        textSize = 15f
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    if (selected) {
                        addView(ImageView(this@SettingsActivity).apply {
                            val icon = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_check)?.mutate()
                            if (icon != null) {
                                DrawableCompat.setTint(icon, preset.color)
                                setImageDrawable(icon)
                            }
                            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
                        })
                    }
                }
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Theme color")
            .setAdapter(adapter) { _, which ->
                settings.accent = presets[which].id
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun editWakePhrase() {
        val field = input("hey zuby", password = false).apply {
            setText(settings.wakePhrase)
            setSelection(text.length)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Wake phrase")
            .setMessage("Say this phrase to start listening hands-free. \u201CZuby\u201D and \u201CHey Zuby\u201D are always accepted too.")
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ ->
                settings.wakePhrase = field.text.toString()
                if (settings.wakeWord) {
                    ZubyService.instance?.let {
                        // Restart wake listener so notification text reflects the new phrase.
                        settings.wakeWord = false
                        it.updateWakeWord()
                        settings.wakeWord = true
                        it.updateWakeWord()
                    }
                }
                toast("Wake phrase saved: \u201C${settings.wakePhrase}\u201D")
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun input(hint: String, password: Boolean): EditText = EditText(this).apply {
        this.hint = hint
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or (if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
    }

    private fun padded(view: View): View = FrameLayout(this).apply {
        setPadding(dp(24), dp(8), dp(24), 0)
        addView(view)
    }

    /** On-device speech: download the models, follow the download, or switch them on and off. */
    private fun speechRow(): View {
        val language = settings.language
        val missing = SpeechModels.missingMb(this, language)
        val state = SpeechModels.state.value
        val value = when {
            state is SpeechModels.State.Downloading -> "Downloading ${state.percent}%"
            missing > 0 && state is SpeechModels.State.Failed -> "Try again · ${state.reason.take(30)}"
            missing > 0 -> "Download · $missing MB"
            SpeechModels.inUse(this) -> "On"
            else -> "Off · phone recognizer"
        }
        val ready = missing == 0 && SpeechModels.inUse(this)
        return row("On-device speech", value, done = ready) {
            when {
                SpeechModels.downloading -> MaterialAlertDialogBuilder(this)
                    .setTitle("Stop the download?")
                    .setPositiveButton("Stop") { _, _ -> SpeechModels.cancel() }
                    .setNegativeButton("Keep going", null)
                    .show()
                missing > 0 -> offerSpeechDownload()
                else -> {
                    val prefs = SttPrefs(this)
                    prefs.useModels = !prefs.useModels
                    toast(if (prefs.useModels) "On-device speech on" else "Using the phone's recognizer")
                    render()
                }
            }
        }
    }

    private fun offerSpeechDownload() {
        val mb = SpeechModels.missingMb(this, settings.language)
        MaterialAlertDialogBuilder(this)
            .setTitle("Download on-device speech?")
            .setMessage(
                "ZUBY will hear you with free models that run on this phone, in English and Telugu. " +
                    "If you also save a Google AI Studio key, Gemini hears each command too. " +
                    "It's a one-time download of about $mb MB, best on Wi-Fi. " +
                    "Until it finishes, the phone's own recognizer is used."
            )
            .setPositiveButton("Download") { _, _ ->
                SpeechModels.download(this, settings.language)
                render()
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    /** The user's own Google AI Studio key: Gemini hears commands with it, and thinks when there's no OpenRouter key. */
    private fun editFreeBrain() {
        val field = input("AQ.… or AIza…", password = true)
        val on = settings.freeBrain && secrets.geminiKey.isNotBlank()
        MaterialAlertDialogBuilder(this)
            .setTitle("Free Google AI brain")
            .setMessage(
                "Get a free key at aistudio.google.com: Get API key, then Create API key, then Copy. New keys start with AQ. With this key, Gemini hears your spoken commands, which fixes most mishearing. " +
                    "Your OpenRouter models still do the thinking; Google's free model thinks only if you have no OpenRouter key, or as the backup when you haven't chosen one. " +
                    "On the free tier Google may use what's sent, including your voice commands and screenshots, to improve its products. " +
                    "The key is stored encrypted on this phone." +
                    if (secrets.geminiKey.isNotBlank()) "\n\nSaved key: ${ApiKeys.describe(secrets.geminiKey, ApiKeys.Kind.GOOGLE)}" else ""
            )
            .setView(padded(field))
            .setPositiveButton("Save and turn on") { _, _ ->
                val value = ApiKeys.clean(field.text.toString())
                if (value.isNotEmpty()) secrets.geminiKey = value
                if (secrets.geminiKey.isBlank()) {
                    toast("Paste your Google AI Studio key first")
                } else {
                    settings.freeBrain = true
                    toast(if (ApiKeys.kind(secrets.geminiKey) == ApiKeys.Kind.GOOGLE) "Free brain on" else "Saved, but Google AI Studio keys start with AQ. or AIza. Check you copied the whole key")
                }
                render()
            }
            .setNeutralButton(if (on) "Turn off" else "Cancel") { _, _ ->
                if (on) {
                    settings.freeBrain = false
                    render()
                }
            }
            .setNegativeButton("Remove key") { _, _ ->
                secrets.geminiKey = ""
                settings.freeBrain = false
                render()
            }
            .show()
    }

    private fun editKey() {
        val field = input("sk-or-…", password = true)
        MaterialAlertDialogBuilder(this)
            .setTitle("OpenRouter key")
            .setMessage(
                "Create one at openrouter.ai/keys. It starts with sk-or-. It's stored encrypted on this phone." +
                    if (secrets.openRouterKey.isNotBlank()) "\n\nSaved key: ${ApiKeys.describe(secrets.openRouterKey, ApiKeys.Kind.OPENROUTER)}" else ""
            )
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ ->
                val value = ApiKeys.clean(field.text.toString())
                when {
                    value.isEmpty() -> Unit
                    ApiKeys.kind(value) == ApiKeys.Kind.GOOGLE -> {
                        // A Google AI Studio key belongs to the free brain, not OpenRouter.
                        secrets.geminiKey = value
                        settings.freeBrain = true
                        toast("That's a Google AI Studio key, so I saved it as the free brain's key")
                    }
                    ApiKeys.kind(value) != ApiKeys.Kind.OPENROUTER -> {
                        secrets.openRouterKey = value
                        val other = ApiKeys.kind(value)
                        toast(
                            if (other == ApiKeys.Kind.UNKNOWN) "Saved, but OpenRouter keys start with sk-or-. Check you copied the whole key"
                            else "Saved, but that's a ${other.label} key. OpenRouter keys start with sk-or-, from openrouter.ai/keys"
                        )
                    }
                    !ApiKeys.looksWhole(value) -> {
                        secrets.openRouterKey = value
                        toast("Saved, but it's not the usual length. Check you copied the whole key")
                    }
                    else -> {
                        secrets.openRouterKey = value
                        toast("Key saved")
                    }
                }
                render()
            }
            .setNeutralButton("Remove") { _, _ ->
                secrets.openRouterKey = ""
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickModel(main: Boolean) {
        val ids = Names.modelIds + (if (main) emptyList() else listOf(""))
        val labels = ids.map { Names.model(it) } + "Custom model ID…"
        val current = if (main) settings.primaryModel else settings.fallbackModel
        MaterialAlertDialogBuilder(this)
            .setTitle(if (main) "Main model" else "Backup model")
            .setSingleChoiceItems(labels.toTypedArray(), ids.indexOf(current)) { dialog, which ->
                dialog.dismiss()
                if (which == ids.size) {
                    customModel(main)
                } else {
                    if (main) settings.primaryModel = ids[which] else settings.fallbackModel = ids[which]
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun customModel(main: Boolean) {
        val field = input("provider/model-name", password = false)
        MaterialAlertDialogBuilder(this)
            .setTitle("OpenRouter model ID")
            .setMessage("Any model on openrouter.ai/models that accepts images.")
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ ->
                val id = field.text.toString().trim()
                if (id.contains('/')) {
                    if (main) settings.primaryModel = id else settings.fallbackModel = id
                    render()
                } else {
                    toast("Model IDs look like provider/model-name")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A picker line, with an optional smaller grey note under it. */
    private fun choice(name: String, note: String?, color: Int): CharSequence {
        if (note == null) return name
        val b = SpannableStringBuilder(name).append('\n')
        val start = b.length
        b.append(note)
        b.setSpan(RelativeSizeSpan(0.85f), start, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.setSpan(ForegroundColorSpan(color), start, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return b
    }

    private fun pickConfirmStyle() {
        val choices = arrayOf("Ask me, and wait for my yes", "3-second countdown I can cancel")
        MaterialAlertDialogBuilder(this)
            .setTitle("Before sending, calling, posting or deleting")
            .setSingleChoiceItems(choices, if (settings.askFirst) 0 else 1) { dialog, which ->
                settings.askFirst = which == 0
                if (SessionBus.running.value) toast("Applies from the next session")
                dialog.dismiss()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickLanguage() {
        val codes = Names.languages.keys.toList()
        val secondary = ContextCompat.getColor(this, R.color.text_secondary)
        val labels: Array<CharSequence> = Names.languages.map { (code, name) -> choice(name, Names.languageNotes[code], secondary) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Speech language")
            .setSingleChoiceItems(labels, codes.indexOf(settings.language).coerceAtLeast(0)) { dialog, which ->
                settings.language = codes[which]
                dialog.dismiss()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showLog() {
        val text = SessionBus.log.value.joinToString("\n").ifEmpty { "Nothing yet. Start a session first." }
        val view = TextView(this).apply {
            this.text = text
            setTextIsSelectable(true)
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.text_secondary))
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Session log")
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("Copy") { _, _ ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ZUBY log", text))
                toast("Copied")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
