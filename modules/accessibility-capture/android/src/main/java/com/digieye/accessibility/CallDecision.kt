package com.digieye.accessibility

internal enum class CallDecision {
    ANSWER, DECLINE;

    companion object {
        private val answer = listOf("answer", "answer phone", "answer the phone", "answer call", "answer the call",
            "answer it", "pick up", "pick it up", "pick up the phone", "accept", "accept the call", "take the call")
        private val decline = listOf("decline", "decline it", "decline call", "decline the call", "reject",
            "reject call", "reject the call", "ignore the call")
        val byPhrase = buildMap {
            for ((commands, decision) in listOf(answer to ANSWER, decline to DECLINE)) {
                for (phrase in commands) {
                    put(phrase, decision)
                    put("please $phrase", decision)
                    put("$phrase please", decision)
                }
            }
        }
    }
}

/** A continuous ringtone can prevent Vosk from producing an end-of-speech result. */
internal class RingingCommand {
    private var candidate: CallDecision? = null
    private var since = 0L
    private var emitted: CallDecision? = null

    fun observe(words: String, final: Boolean, elapsedMs: Long): CallDecision? {
        val decision = CallDecision.byPhrase[words]
        if (decision != candidate) {
            candidate = decision
            since = elapsedMs
        }
        val ready = decision != null && decision != emitted && (final || elapsedMs - since >= 650)
        if (ready) emitted = decision
        if (final) {
            candidate = null
            emitted = null
        }
        return if (ready) decision else null
    }
}
