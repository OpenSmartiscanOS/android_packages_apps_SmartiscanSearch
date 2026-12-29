package org.smartiscan.search

/** Main thread only. Each local recognizer owns exactly one attempt. */
internal class VoiceInput(
    private val granted: () -> Boolean,
    private val request: () -> Unit,
    private val factory: () -> Engine,
    private val ready: () -> Unit,
    private val result: (String) -> Unit,
    private val typing: (Failure?) -> Unit,
) {
    enum class Failure { PERMISSION, UNAVAILABLE }
    interface Engine {
        fun listen(onReady: () -> Unit, complete: (String?) -> Unit)
        fun close()
    }

    private var current: Engine? = null
    private var requesting = false
    private var available = false

    fun service(present: Boolean) {
        available = present
        if (!present && (current != null || requesting)) {
            cancel()
            typing(Failure.UNAVAILABLE)
        }
    }

    fun tap() {
        if (requesting) return
        if (current != null) {
            cancel()
            typing(null)
        } else if (!available) typing(Failure.UNAVAILABLE)
        else if (!granted()) {
            requesting = true
            request()
        } else start()
    }

    fun permission(allowed: Boolean) {
        if (!requesting) return
        requesting = false
        if (allowed && granted()) start() else typing(Failure.PERMISSION)
    }

    private fun start() {
        try {
            val engine = factory()
            current = engine
            engine.listen({ if (current === engine) ready() }) { text ->
                if (current !== engine) return@listen
                cancel()
                val value = text?.trim().orEmpty()
                when {
                    !granted() -> typing(Failure.PERMISSION)
                    value.isEmpty() -> typing(Failure.UNAVAILABLE)
                    else -> {
                        val limit = if (value.length > 64 && value[63].isHighSurrogate()) 63 else 64
                        result(value.take(limit))
                    }
                }
            }
        } catch (_: RuntimeException) {
            cancel()
            typing(if (granted()) Failure.UNAVAILABLE else Failure.PERMISSION)
        }
    }

    fun pause() {
        // Android pauses the activity while presenting the microphone dialog.
        if (current != null) cancel()
    }

    fun cancel() {
        requesting = false
        val engine = current ?: return
        current = null
        runCatching { engine.close() }
    }
}
