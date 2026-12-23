package com.zuby.app.service

import com.zuby.app.agent.AgentStatus
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the screen of the app shows about the session. Written on the main thread. */
object SessionBus {
    val serviceConnected = MutableStateFlow(false)
    val running = MutableStateFlow(false)
    val wakeListening = MutableStateFlow(false)
    val status = MutableStateFlow(AgentStatus.idle)
    val heard = MutableStateFlow("")
    val log = MutableStateFlow<List<String>>(emptyList())
    val timeline = MutableStateFlow<List<Pair<String, String>>>(emptyList())

    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun step(what: String, detail: String) {
        timeline.value = (timeline.value + (what to detail)).takeLast(40)
    }

    fun add(line: String) {
        val entry = "${time.format(Date())}  $line"
        log.value = (log.value + entry).takeLast(80)
    }
}
