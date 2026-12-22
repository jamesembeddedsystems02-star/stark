package com.jamesembedded.stark;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Speech in and out with the phone's own engines. Use it from the main thread only. */
final class Voice implements RecognitionListener, TextToSpeech.OnInitListener {
    interface Listener {
        void onPartial(String text);
        void onHeard(String text);
        void onListenFailed(String reason);
        void onSpeechDone();
        void onNoVoice();
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<String> waiting = new ArrayList<String>();
    private final TextToSpeech tts;
    private SpeechRecognizer recognizer;
    private String accent;
    private boolean ttsReady;
    private boolean ttsFailed;
    private boolean listening;
    private boolean replyEnded;
    private int pending;
    private int generation;

    Voice(Context c, String accent, Listener l) {
        context = c;
        listener = l;
        this.accent = accent;
        tts = new TextToSpeech(c, this);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { finished(id); }
            @Override public void onError(String id) { finished(id); }
        });
    }

    void setAccent(String a) {
        accent = a;
        if (ttsReady) tts.setLanguage(Locale.forLanguageTag(a));
    }

    @Override public void onInit(final int status) {
        main.post(new Runnable() {
            @Override public void run() {
                if (status == TextToSpeech.SUCCESS) {
                    int r = tts.setLanguage(Locale.forLanguageTag(accent));
                    if (r < 0) r = tts.setLanguage(Locale.US);
                    ttsReady = r >= 0;
                }
                ttsFailed = !ttsReady;
                List<String> queued = new ArrayList<String>(waiting);
                waiting.clear();
                pending -= queued.size();
                for (String s : queued) speak(s);
                if (ttsFailed && !queued.isEmpty()) checkDone();
            }
        });
    }

    void beginReply() { stopSpeaking(); replyEnded = false; }

    void speak(String sentence) {
        if (ttsFailed) { listener.onNoVoice(); return; }
        pending++;
        if (!ttsReady) { waiting.add(sentence); return; }
        int r = tts.speak(sentence, TextToSpeech.QUEUE_ADD, null, String.valueOf(generation));
        if (r != TextToSpeech.SUCCESS) { pending--; checkDone(); }
    }

    void endReply() { replyEnded = true; checkDone(); }

    boolean isSpeaking() { return pending > 0; }

    void stopSpeaking() {
        generation++;
        pending = 0;
        replyEnded = false;
        waiting.clear();
        if (ttsReady) tts.stop();
    }

    private void finished(final String id) {
        main.post(new Runnable() {
            @Override public void run() {
                if (!id.equals(String.valueOf(generation))) return;
                pending--;
                checkDone();
            }
        });
    }

    private void checkDone() {
        if (!replyEnded || pending > 0) return;
        replyEnded = false;
        listener.onSpeechDone();
    }

    boolean isListening() { return listening; }

    void listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onListenFailed("This phone has no speech recognition service. Install or enable the Google app.");
            return;
        }
        stopListening();
        recognizer = SpeechRecognizer.createSpeechRecognizer(context);
        recognizer.setRecognitionListener(this);
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, accent);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.getPackageName());
        listening = true;
        recognizer.startListening(i);
    }

    void stopListening() {
        listening = false;
        if (recognizer != null) {
            recognizer.setRecognitionListener(null);
            recognizer.destroy();
            recognizer = null;
        }
    }

    void close() {
        stopListening();
        stopSpeaking();
        tts.shutdown();
    }

    private static String first(Bundle b) {
        ArrayList<String> r = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return r == null || r.isEmpty() || r.get(0) == null ? "" : r.get(0).trim();
    }

    /** Leaves the recogniser's own callback before destroying it. */
    private void finishListening(final String heard, final String problem) {
        if (!listening) return;
        listening = false;
        main.post(new Runnable() {
            @Override public void run() {
                if (listening) return;
                stopListening();
                if (problem == null) listener.onHeard(heard);
                else listener.onListenFailed(problem);
            }
        });
    }

    @Override public void onPartialResults(Bundle b) {
        String s = first(b);
        if (listening && !s.isEmpty()) listener.onPartial(s);
    }

    @Override public void onResults(Bundle b) {
        String s = first(b);
        finishListening(s, s.isEmpty() ? "I didn't catch that." : null);
    }

    @Override public void onError(int error) {
        String why;
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: why = "I didn't catch that."; break;
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: why = "Speech recognition needs an internet connection."; break;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: why = "Allow microphone access to talk to Stark."; break;
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: why = "The microphone is busy. Try again."; break;
            case 12: case 13: why = "This accent isn't installed for speech recognition. Pick another in Settings."; break;
            default: why = "Speech recognition failed (code " + error + "). Try again.";
        }
        finishListening("", why);
    }

    @Override public void onReadyForSpeech(Bundle b) { }
    @Override public void onBeginningOfSpeech() { }
    @Override public void onRmsChanged(float v) { }
    @Override public void onBufferReceived(byte[] b) { }
    @Override public void onEndOfSpeech() { }
    @Override public void onEvent(int t, Bundle b) { }
}
