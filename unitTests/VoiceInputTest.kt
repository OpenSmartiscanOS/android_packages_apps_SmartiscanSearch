package org.smartiscan.search

import org.junit.Assert.*
import org.junit.Test

class VoiceInputTest {
    private class Fake : VoiceInput.Engine {
        lateinit var ready: () -> Unit
        lateinit var finish: (String?) -> Unit
        var closes = 0
        override fun listen(onReady: () -> Unit, complete: (String?) -> Unit) {
            ready = onReady
            finish = complete
        }
        override fun close() { closes++ }
    }
    private val engines = mutableListOf<Fake>()
    private val outcomes = mutableListOf<String>()
    private var granted = true
    private var broken = false
    private val voice = VoiceInput({ granted }, { outcomes += "request" }, {
        if (broken) throw UnsupportedOperationException()
        Fake().also { engines += it }
    }, { outcomes += "ready" }, { outcomes += it }, { outcomes += it?.name ?: "typing" })

    @Test fun absent() {
        voice.tap()
        assertTrue(engines.isEmpty())
        assertEquals(listOf("UNAVAILABLE"), outcomes)
    }
    @Test fun localOnce() {
        voice.service(true); voice.tap()
        val e = engines.single()
        e.ready(); e.finish("  测试  "); e.finish("late"); e.ready()
        assertEquals(listOf("ready", "测试"), outcomes)
        assertEquals(1, e.closes)
    }
    @Test fun denialAndRetry() {
        voice.service(true); granted = false
        voice.tap(); voice.tap(); voice.pause(); voice.permission(false)
        assertTrue(engines.isEmpty())
        voice.tap(); voice.pause(); granted = true; voice.permission(true)
        engines.single().finish("ok")
        assertEquals(listOf("request", "PERMISSION", "request", "ok"), outcomes)
    }
    @Test fun revokedDuringSpeech() {
        voice.service(true); voice.tap(); granted = false
        engines.single().finish("stale")
        assertEquals(listOf("PERMISSION"), outcomes)
    }
    @Test fun cancelPauseAndTypingWin() {
        voice.service(true); voice.tap(); voice.tap()
        voice.tap(); voice.pause(); voice.tap(); voice.cancel(); voice.tap()
        engines.take(3).forEach { it.ready(); it.finish("stale"); assertEquals(1, it.closes) }
        engines.last().finish("new")
        assertEquals(listOf("typing", "new"), outcomes)
    }
    @Test fun unavailableAndEmpty() {
        voice.service(true); voice.tap(); engines.last().finish(null)
        voice.tap(); engines.last().finish("  ")
        voice.tap(); voice.service(false); engines.last().finish("stale")
        broken = true; voice.service(true); voice.tap()
        assertEquals(List(4) { "UNAVAILABLE" }, outcomes)
        assertTrue(engines.all { it.closes == 1 })
    }
    @Test fun boundary() {
        voice.service(true); voice.tap(); engines.single().finish("a".repeat(63) + "😀")
        assertEquals("a".repeat(63), outcomes.single())
    }

    @Test fun disappearanceCancelsPermissionRequest() {
        voice.service(true); granted = false; voice.tap()
        voice.service(false); granted = true; voice.permission(true)
        assertTrue(engines.isEmpty())
        assertEquals(listOf("request", "UNAVAILABLE"), outcomes)
    }
    @Test fun permissionResultChecksActualGrant() {
        voice.service(true); granted = false; voice.tap(); voice.permission(true)
        assertTrue(engines.isEmpty())
        assertEquals(listOf("request", "PERMISSION"), outcomes)
    }
    @Test fun synchronousFailureClosesEngine() {
        var closed = 0
        val failing = VoiceInput({ true }, {}, {
            object : VoiceInput.Engine {
                override fun listen(onReady: () -> Unit, complete: (String?) -> Unit) {
                    throw IllegalStateException("synthetic recognizer failure")
                }
                override fun close() { closed++ }
            }
        }, {}, {}, { outcomes += it?.name ?: "typing" })
        failing.service(true); failing.tap()
        assertEquals(1, closed)
        assertEquals(listOf("UNAVAILABLE"), outcomes)
    }
}
