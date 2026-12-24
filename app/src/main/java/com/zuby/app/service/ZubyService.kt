package com.zuby.app.service

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.zuby.app.R
import com.zuby.app.agent.AgentStatus
import com.zuby.app.agent.AppMatch
import com.zuby.app.agent.Hearing
import com.zuby.app.agent.Pilot
import com.zuby.app.agent.WakeWord
import com.zuby.app.data.AppSettings
import com.zuby.app.data.SecretStore
import com.zuby.app.model.ApiKeys
import com.zuby.app.model.BackedUpPlanner
import com.zuby.app.model.Brains
import com.zuby.app.model.OpenRouterPlanner
import com.zuby.app.model.Provider
import com.zuby.app.phone.AccessibilityPhone
import com.zuby.app.phone.PaymentApps
import com.zuby.app.phone.PaymentPolicy
import com.zuby.app.speech.Listening
import com.zuby.app.speech.SpeechListener
import com.zuby.app.stt.ModelListener
import com.zuby.app.stt.SpeechModels
import com.zuby.app.stt.SttEngine
import com.zuby.app.stt.core.GeminiEar
import com.zuby.app.ui.MainActivity
import com.zuby.app.ui.StatusOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The accessibility service: it reads and drives the screen, draws the status pill, and while
 * a session runs, listens (or handles typed chat messages) and hands commands to the agent loop.
 */
class ZubyService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ZubyService? = null
            private set

        private const val CHANNEL = "session"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.zuby.app.STOP_SESSION"
        private const val IDLE_STOP_MS = 5 * 60_000L
        /** The banner warns this long before the idle stop. */
        private const val IDLE_WARN_MS = 30_000L
    }

    private var scope: CoroutineScope? = null
    private var pilot: Pilot? = null
    private lateinit var payments: PaymentPolicy
    private var disabling = false
    private var phone: AccessibilityPhone? = null
    private var speech: Listening? = null
    private var speaker: Speaker? = null
    private var knownApps: List<AppMatch.App> = emptyList()
    private var overlay: StatusOverlay? = null
    private var voiceActive = false
    private var wakeListener: Listening? = null
    private var wakeTriggered = false
    private var receiverRegistered = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (voiceActive) stopSession() else stopWakeWord()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        disabling = false
        payments = PaymentApps.policy(this)
        instance = this
        SessionBus.serviceConnected.value = true
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(this, stopReceiver, IntentFilter(ACTION_STOP), ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
        updateWakeWord()
    }

    fun reloadPaymentApps() {
        if (disabling) return
        stopSession()
        payments = PaymentApps.policy(this)
    }

    /** Manual turn-off triggered only by the user tapping the button on the main screen. */
    fun turnOffAccess() {
        if (disabling) return
        disabling = true
        stopWakeWord()
        phone?.invalidate()
        try {
            disableSelf()
        } finally {
            stopSession()
            instance = null
            SessionBus.serviceConnected.value = false
            SessionBus.add("ZUBY accessibility switch-off requested")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (disabling || !::payments.isInitialized || event == null) return
        phone?.noteEvent()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        stopWakeWord()
        stopSession()
        mainHandler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            try {
                unregisterReceiver(stopReceiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered.
            } finally {
                receiverRegistered = false
            }
        }
        instance = null
        SessionBus.serviceConnected.value = false
        super.onDestroy()
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Starts or stops lightweight on-device wake-word listening to match [AppSettings.wakeWord]. */
    fun updateWakeWord() {
        if (disabling) return
        val settings = AppSettings(this)
        if (voiceActive || !settings.wakeWord || !hasMicPermission()) {
            stopWakeWord()
            return
        }
        startWakeWord(settings)
    }

    private fun startWakeWord(settings: AppSettings) {
        if (wakeListener != null || voiceActive) return
        wakeTriggered = false
        val phrase = settings.wakePhrase
        startForegroundNotice("Waiting for \u201C$phrase\u201D\u2026")
        val useModels = SpeechModels.inUse(this)

        val onWakeHit: (String, Boolean) -> Unit = { text, final ->
            if (!wakeTriggered && WakeWord.matches(text, phrase)) {
                val cmd = WakeWord.stripCommand(text, phrase)
                // On partials, wait briefly if it's only the bare wake word or trigger right away.
                if (final || cmd.isEmpty() || cmd.length >= 3) {
                    wakeTriggered = true
                    SessionBus.add("Wake word heard: \u201C$text\u201D")
                    val handOff = wakeListener as? ModelListener
                    handOff?.releaseOnStop = false
                    stopWakeWord(removeNotice = false)
                    val problem = startSession(withVoice = true)
                    if (problem != null) {
                        SessionBus.add("Wake word couldn't start session: $problem")
                        updateWakeWord()
                    } else if (cmd.isNotBlank()) {
                        mainHandler.post { pilot?.onHeard(cmd, final = true) }
                    }
                }
            }
        }

        fun phoneWakeListener(): SpeechListener = SpeechListener(
            context = this,
            language = settings.language,
            onPartial = { text -> onWakeHit(text, false) },
            onFinal = { text, _ -> onWakeHit(text, true) },
            onProblem = { _ -> },
            onNote = { note -> SessionBus.add("Wake: $note") },
        )

        lateinit var listener: Listening
        listener = if (useModels) {
            ModelListener(
                context = this,
                language = "en-IN",
                ear = null,
                englishOnly = true,
                onPartial = { text -> onWakeHit(text, false) },
                onFinal = { text, _ -> onWakeHit(text, true) },
                onProblem = { _ -> },
                onNote = { note -> SessionBus.add("Wake: $note") },
                onGiveUp = { reason ->
                    SessionBus.add("Wake word fallback ($reason)")
                    if (wakeListener === listener && !voiceActive && !disabling) {
                        stopWakeWord(removeNotice = false)
                        val fallback = phoneWakeListener()
                        wakeListener = fallback
                        SessionBus.wakeListening.value = true
                        fallback.start()
                    }
                },
            )
        } else {
            phoneWakeListener()
        }
        wakeListener = listener
        SessionBus.wakeListening.value = true
        listener.start()
        SessionBus.add("Wake word listening active (\u201C$phrase\u201D)")
    }

    private fun stopWakeWord(removeNotice: Boolean = true) {
        val current = wakeListener ?: run {
            SessionBus.wakeListening.value = false
            return
        }
        wakeListener = null
        SessionBus.wakeListening.value = false
        current.stop()
        if (removeNotice && !voiceActive) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    /** Routes a typed chat message through the exact same command/AI pipeline as voice input. */
    fun sendText(text: String): String? {
        val message = text.trim()
        if (message.isEmpty()) return null
        if (pilot == null) {
            val problem = startSession(withVoice = false)
            if (problem != null) return problem
        }
        SessionBus.heard.value = message
        overlay?.updateHeard(message)
        pilot?.onHeard(message, final = true)
        return null
    }

    /** Starts listening and acting. Returns a problem to show the user, or null when it started. */
    fun startSession(withVoice: Boolean = true): String? {
        if (withVoice && voiceActive && pilot != null) return null
        if (!withVoice && pilot != null) return null
        if (withVoice && !hasMicPermission()) {
            return "Allow microphone permission in Settings first"
        }
        if (withVoice) stopWakeWord(removeNotice = false)

        payments = PaymentApps.policy(this)
        val settings = AppSettings(this)

        // Reuse an already-running text-only session when upgrading to voice.
        if (pilot != null && withVoice && !voiceActive) {
            voiceActive = true
            startForegroundNotice(getString(R.string.notification_text))
            val statusOverlay = StatusOverlay(
                this,
                onStop = { pilot?.stop() },
                onCancel = { pilot?.cancelCountdown() },
                onApprove = { pilot?.approve() },
            )
            overlay = statusOverlay
            statusOverlay.show()
            val sessionScope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
            val agent = pilot!!
            val voice = speaker ?: Speaker(
                this, settings.language,
                onSpeaking = { text -> speech?.speaking = text },
                onVoices = { telugu ->
                    agent.speaksTelugu = telugu
                    if (!telugu) SessionBus.add("This phone has no Telugu voice, so replies are in English")
                },
            ).also { speaker = it }
            val activity = SessionActivity(SystemClock.elapsedRealtime())
            attachListener(settings, agent, voice, statusOverlay, activity, sessionScope)
            startIdleWatcher(sessionScope, activity, statusOverlay, agent)
            voice.say("I'm listening.")
            SessionBus.running.value = true
            SessionBus.add("Voice listening enabled for current session")
            return null
        }

        val hands = AccessibilityPhone(this, payments, ::stopSession, {})
        val secrets = SecretStore(this)
        // A Google AI Studio key pasted where the OpenRouter key goes: use it as the free brain's key.
        if (ApiKeys.kind(secrets.openRouterKey) == ApiKeys.Kind.GOOGLE) {
            if (secrets.geminiKey.isBlank()) secrets.geminiKey = secrets.openRouterKey
            secrets.openRouterKey = ""
            settings.freeBrain = true
            SessionBus.add("The OpenRouter key was a Google AI Studio key, so it's now the free brain's key")
        }
        val key = secrets.openRouterKey
        val freeKey = if (settings.freeBrain) secrets.geminiKey else ""
        if (key.isBlank() && freeKey.isBlank()) {
            return "Add an AI key in Settings first: OpenRouter, or a free Google AI Studio key"
        }
        val brains = Brains.pick(key, freeKey, settings.primaryModel, settings.fallbackModel, settings.freeBrainModel)!!
        fun brain(b: Brains.Brain) = OpenRouterPlanner(b.model, if (b.provider == Provider.GEMINI) freeKey else key, b.provider)
        val main = brain(brains.main)
        val backup = brains.backup?.let(::brain)

        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = sessionScope

        var statusOverlay: StatusOverlay? = null
        if (withVoice) {
            startForegroundNotice(getString(R.string.notification_text))
            statusOverlay = StatusOverlay(
                this,
                onStop = { pilot?.stop() },
                onCancel = { pilot?.cancelCountdown() },
                onApprove = { pilot?.approve() },
            )
            overlay = statusOverlay
            statusOverlay.show()
        }

        val voice = Speaker(
            this, settings.language,
            onSpeaking = { text -> speech?.speaking = text },
            onVoices = { telugu ->
                pilot?.speaksTelugu = telugu
                if (!telugu) SessionBus.add("This phone has no Telugu voice, so replies are in English")
            },
        )
        speaker = voice

        phone = hands
        val planner = BackedUpPlanner(main, backup, note = { SessionBus.add(it) })
        val agent = Pilot(
            phone = hands,
            planner = planner,
            scope = sessionScope,
            onStatus = { status ->
                SessionBus.status.value = status
                overlay?.update(status)
            },
            log = { SessionBus.add(it) },
            selfPkg = packageName,
            onStep = { what, detail -> SessionBus.step(what, detail) },
            speak = { text -> if (voiceActive) voice.say(text) },
            askFirst = settings.askFirst,
        )
        pilot = agent
        voiceActive = withVoice

        if (withVoice && statusOverlay != null) {
            val activity = SessionActivity(SystemClock.elapsedRealtime())
            attachListener(settings, agent, voice, statusOverlay, activity, sessionScope)
            SessionBus.timeline.value = emptyList()
            startIdleWatcher(sessionScope, activity, statusOverlay, agent)
            voice.say("I'm listening.")
            SessionBus.running.value = true
            SessionBus.add("Session started with ${main.name}" + (backup?.let { ", backup ${it.name}" } ?: ""))
        } else {
            SessionBus.add("Chat session ready with ${main.name}" + (backup?.let { ", backup ${it.name}" } ?: ""))
        }

        sessionScope.launch {
            knownApps = hands.installedApps()
            speech?.bias = Hearing.biasing(knownApps)
            (speech as? ModelListener)?.apps = knownApps.map { it.label }
        }
        sessionScope.launch { planner.warm() }
        return null
    }

    private fun attachListener(
        settings: AppSettings,
        agent: Pilot,
        voice: Speaker,
        statusOverlay: StatusOverlay,
        activity: SessionActivity,
        sessionScope: CoroutineScope,
    ) {
        val secrets = SecretStore(this)
        fun heardSpeech() {
            activity.speech(SystemClock.elapsedRealtime())
            statusOverlay.keepScreenOn(true)
        }

        fun phoneListener(): SpeechListener = SpeechListener(
            context = this,
            language = settings.language,
            onPartial = { text ->
                heardSpeech()
                SessionBus.heard.value = text
                statusOverlay.updateHeard(text)
                agent.onHeard(text, final = false)
            },
            onFinal = { text, others ->
                if (text.isNotBlank()) {
                    heardSpeech()
                    SessionBus.heard.value = text
                    statusOverlay.updateHeard(text)
                }
                agent.onHeard(text, final = true, alsoHeard = others)
            },
            onProblem = { problem ->
                SessionBus.add(problem)
                statusOverlay.update(AgentStatus(com.zuby.app.agent.Phase.ERROR, "Speech", problem))
            },
            onNote = { note -> SessionBus.add(note) },
            choose = { guesses -> Hearing.pick(guesses, knownApps) },
            onBargeIn = {
                voice.quiet()
                SessionBus.add("You spoke over me, so I stopped talking")
            },
            onVoice = {
                val audio = getSystemService(AudioManager::class.java)
                if (audio?.isMusicActive != true) {
                    heardSpeech()
                    agent.onVoice()
                }
            },
            onSpeechEnd = { activity.speechEnded(SystemClock.elapsedRealtime()) },
        )

        val onPartialWords = { text: String ->
            heardSpeech()
            SessionBus.heard.value = text
            statusOverlay.updateHeard(text)
            agent.onHeard(text, final = false)
        }
        val useModels = SpeechModels.inUse(this)
        SessionBus.add(
            if (useModels) {
                "Listening with the on-device speech models: " +
                    listOfNotNull(SttEngine.englishEntry(this)?.label, SttEngine.teluguEntry(this)?.label).joinToString(" and ")
            } else {
                "Listening with the phone's recognizer. Download the on-device speech models in Settings to use them instead"
            }
        )
        val googleKey = secrets.geminiKey
        val ear = googleKey.takeIf { it.isNotBlank() }?.let { GeminiEar(it) }
        if (useModels) {
            SessionBus.add(
                if (ear != null) "Gemini hears each command too (your Google key; commands are sent to Google)"
                else "Only the on-device model hears you. Add a free Google AI Studio key in Settings so Gemini hears you better"
            )
        }
        val listener: Listening = if (useModels) ModelListener(
            context = this,
            language = settings.language,
            ear = ear,
            englishOnly = settings.language == "en-IN",
            onPartial = onPartialWords,
            onFinal = { text, others ->
                if (text.isNotBlank()) {
                    heardSpeech()
                    SessionBus.heard.value = text
                    statusOverlay.updateHeard(text)
                }
                agent.onHeard(text, final = true, alsoHeard = others)
            },
            onProblem = { problem ->
                SessionBus.add(problem)
                statusOverlay.update(AgentStatus(com.zuby.app.agent.Phase.ERROR, "Speech", problem))
            },
            onNote = { note -> SessionBus.add(note) },
            onBargeIn = {
                voice.quiet()
                SessionBus.add("You spoke over me, so I stopped talking")
            },
            onVoice = {
                val audio = getSystemService(AudioManager::class.java)
                if (audio?.isMusicActive != true) {
                    heardSpeech()
                    agent.onVoice()
                }
            },
            onSpeechEnd = { activity.speechEnded(SystemClock.elapsedRealtime()) },
            onGiveUp = { reason ->
                SessionBus.add("$reason, so I'm listening with the phone's recognizer instead")
                if (scope === sessionScope && voiceActive && !disabling) {
                    speech?.stop()
                    val fallback = phoneListener()
                    speech = fallback
                    fallback.bias = Hearing.biasing(knownApps)
                    fallback.start()
                }
            },
        ) else phoneListener()
        speech = listener
        listener.start()
    }

    private fun startIdleWatcher(
        sessionScope: CoroutineScope,
        activity: SessionActivity,
        statusOverlay: StatusOverlay,
        agent: Pilot,
    ) {
        sessionScope.launch {
            var warned = false
            while (true) {
                delay(5_000)
                val now = SystemClock.elapsedRealtime()
                statusOverlay.keepScreenOn(activity.keepScreenOn(now))
                val quiet = activity.quietTime(now, agent.busy)
                if (quiet > IDLE_STOP_MS) {
                    SessionBus.add("No speech for 5 minutes, so the session stopped")
                    stopSession()
                    break
                }
                if (quiet > IDLE_STOP_MS - IDLE_WARN_MS) {
                    if (!warned) {
                        warned = true
                        statusOverlay.update(
                            AgentStatus(com.zuby.app.agent.Phase.LISTENING, "Still listening?", "I'll stop in 30 seconds if I hear nothing")
                        )
                    }
                } else if (warned) {
                    warned = false
                    statusOverlay.update(SessionBus.status.value)
                }
            }
        }
    }

    fun stopSession() {
        if (pilot == null && !voiceActive) return
        val wasVoice = voiceActive
        voiceActive = false
        speech?.stop()
        speech = null
        speaker?.shutdown()
        speaker = null
        pilot?.shutdown()
        pilot = null
        phone?.invalidate()
        phone = null
        scope?.cancel()
        scope = null
        overlay?.hide()
        overlay = null
        if (wasVoice) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        SessionBus.running.value = false
        SessionBus.status.value = AgentStatus.idle
        SessionBus.heard.value = ""
        SessionBus.add("Session stopped")
        if (wasVoice && !disabling) updateWakeWord()
    }

    private fun startForegroundNotice(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getBroadcast(
            this, 1, Intent(ACTION_STOP).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_zuby)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            SessionBus.add("Couldn't show the session notification: ${e.message}")
        }
    }
}
