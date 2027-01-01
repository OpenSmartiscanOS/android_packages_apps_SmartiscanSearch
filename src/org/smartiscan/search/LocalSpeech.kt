package org.smartiscan.search

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

internal class LocalSpeech(private val speech: SpeechRecognizer) : VoiceInput.Engine {
    constructor(context: Context) : this(SpeechRecognizer.createOnDeviceSpeechRecognizer(context))

    override fun listen(onReady: () -> Unit, complete: (String?) -> Unit) {
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = onReady()
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rms: Float) {}
            override fun onBufferReceived(data: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) = complete(null)
            override fun onResults(results: Bundle) = complete(
                results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            )
            override fun onPartialResults(results: Bundle?) {}
            override fun onEvent(event: Int, params: Bundle?) {}
        })
        speech.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true))
    }

    override fun close() {
        try { speech.cancel() } finally { speech.destroy() }
    }
}
