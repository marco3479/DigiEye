package com.digieye.core

enum class PipelineState {
    IDLE,
    LISTENING,
    PROCESSING,
    PRESENTING,
    CONFIRMING
}

data class ConversationTurn(
    val userText: String,
    val intent: DigiEyeIntent,
    val response: String
)

class ConversationState {

    var pipelineState: PipelineState = PipelineState.IDLE
        private set

    private val _history = mutableListOf<ConversationTurn>()
    val history: List<ConversationTurn> get() = _history

    var lastResponse: String? = null
        private set

    // Domain context — populated by adapters as the user navigates
    var currentDomain: String? = null
    var pendingDraft: String? = null

    fun transitionTo(state: PipelineState) {
        pipelineState = state
    }

    fun addTurn(turn: ConversationTurn) {
        _history.add(turn)
        lastResponse = turn.response
        // Keep last 5 turns for context
        while (_history.size > 5) _history.removeAt(0)
    }

    fun reset() {
        pipelineState = PipelineState.IDLE
        currentDomain = null
        pendingDraft = null
    }

    fun recentTurnsForContext(): List<ConversationTurn> = _history.toList()
}
