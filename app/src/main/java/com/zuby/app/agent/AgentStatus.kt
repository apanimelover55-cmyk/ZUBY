package com.zuby.app.agent

enum class Phase { IDLE, LISTENING, THINKING, ACTING, CONFIRMING, DONE, ERROR }

data class AgentStatus(
    val phase: Phase,
    val label: String,
    val detail: String = "",
    val countdown: Int? = null,
    /** Set while ZUBY waits for the user's yes to this step. */
    val approval: Approval? = null,
) {
    companion object {
        val idle = AgentStatus(Phase.IDLE, "Off")
        val listening = AgentStatus(Phase.LISTENING, "Listening")
    }
}

class Halt(val title: String, message: String) : Exception(message)

/** The user said no to a step, or didn't answer in time. */
class Declined(val approval: Approval, val timedOut: Boolean) : Exception(approval.summary)
