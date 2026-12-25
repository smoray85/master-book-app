package com.smoray.masterbook;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.*;
import android.speech.*;
import android.speech.tts.*;
import android.view.KeyEvent;
import java.io.File;
import java.util.*;

/**
 * Reads paragraphs aloud with the screen off and takes spoken notes.
 * The phone's voice is first written to a sound file and then played by this app, so Android
 * treats it as this app's own media and sends the earbud buttons here.
 */
public class ReaderService extends Service {
    static final String PLAY = "play", TOGGLE = "toggle", MARK = "mark", STOP = "stop";
    static ReaderService live;
    static Runnable onChange;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String> paras = Arrays.asList(Sample.TEXT);
    private final Set<Integer> ready = new HashSet<>(), asked = new HashSet<>();
    private MediaSession session;
    private TextToSpeech tts;
    private boolean ttsReady, wantPlay, hearing, focusPaused, fromTap, onCall, afterCall, earbud;
    private Runnable afterSay;
    private Object modeListener;
    private boolean pressed;
    private long lastTap;
    private final Runnable held = () -> { pressed = false; Log.add(this, "Long press" + screen()); mark(); };
    private MediaPlayer player;
    private SpeechRecognizer ear;
    private PowerManager.WakeLock wake;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private int at;
    private String partial = "";
    private Runnable earLimit;

    boolean playing() { return wantPlay && !hearing; }
    boolean hearing() { return hearing; }
    int position() { return at; }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        live = this;
        audio = getSystemService(AudioManager.class);
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "masterbook:reading");
        wake.setReferenceCounted(false);
        at = getSharedPreferences("app", 0).getInt("at", 0) % paras.size();
        for (File f : files()) f.delete();

        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("read", "Reading", NotificationManager.IMPORTANCE_LOW));

        session = new MediaSession(this, "MasterBook");
        session.setCallback(new MediaSession.Callback() {
            @Override public boolean onMediaButtonEvent(Intent i) {
                KeyEvent k = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (k == null) return super.onMediaButtonEvent(i);
                if (inCall()) return false; // the call gets the button
                if (k.getAction() == KeyEvent.ACTION_DOWN && k.getRepeatCount() == 0)
                    Log.add(ReaderService.this, "Earbuds sent: " + KeyEvent.keyCodeToString(k.getKeyCode()).replace("KEYCODE_", "") + screen());
                int c = k.getKeyCode();
                boolean tap = c == KeyEvent.KEYCODE_MEDIA_PAUSE || c == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || c == KeyEvent.KEYCODE_HEADSETHOOK || c == KeyEvent.KEYCODE_MEDIA_PLAY;
                if (!tap) return super.onMediaButtonEvent(i);
                if (k.getAction() == KeyEvent.ACTION_DOWN && k.getRepeatCount() == 0) {
                    ui.removeCallbacks(held);
                    pressed = true;
                    ui.postDelayed(held, 650);
                } else if (k.getAction() == KeyEvent.ACTION_UP && pressed) {
                    ui.removeCallbacks(held);
                    pressed = false;
                    tapped(c);
                }
                return true;
            }
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause("Paused from a button"); }
            @Override public void onStop() { pause("Stopped from a button"); }
            @Override public void onSkipToNext() { Log.add(ReaderService.this, "Button: next track" + screen()); mark(); }
            @Override public void onSkipToPrevious() { Log.add(ReaderService.this, "Button: previous track" + screen()); hop(-1); }
        }, ui);
        session.setActive(true);

        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(speech())
                .setOnAudioFocusChangeListener(this::focusChanged, ui).build();

        if (Build.VERSION.SDK_INT >= 31) {
            AudioManager.OnModeChangedListener l = m -> callChanged();
            audio.addOnModeChangedListener(getMainExecutor(), l);
            modeListener = l;
        }

        tts = new TextToSpeech(this, s -> ui.post(() -> {
            if (s != TextToSpeech.SUCCESS) { Log.add(this, "The phone's voice didn't start (" + s + ")"); return; }
            ttsReady = true;
            tts.setLanguage(Locale.US);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) {
                    if (id.equals("say")) ui.post(() -> { if (afterSay != null) afterSay.run(); });
                    else ui.post(() -> made(Integer.parseInt(id)));
                }
                @Override public void onError(String id) {
                    if (id.equals("say")) { ui.post(() -> { if (afterSay != null) afterSay.run(); }); return; }
                    int n = Integer.parseInt(id);
                    ui.post(() -> { asked.remove(n); Log.add(ReaderService.this, "Voice error on paragraph " + (n + 1)); });
                }
            });
            make(at);
            make(at + 1);
        }));
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null || i.getAction() == null ? "" : i.getAction();
        foreground();
        switch (a) {
            case PLAY: play(); break;
            case TOGGLE: if (playing()) pause("Paused"); else play(); break;
            case MARK: mark(); break;
            case STOP: pause("Closed"); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); break;
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        wantPlay = false;
        stopEar();
        if (player != null) player.release();
        player = null;
        if (tts != null) tts.shutdown();
        audio.abandonAudioFocusRequest(focus);
        if (Build.VERSION.SDK_INT >= 31 && modeListener != null) audio.removeOnModeChangedListener((AudioManager.OnModeChangedListener) modeListener);
        session.release();
        if (wake.isHeld()) wake.release();
        live = null;
        changed();
        super.onDestroy();
    }

    /* ---- reading ---- */

    private File file(int n) { return new File(getCacheDir(), "p" + n + ".wav"); }

    private File[] files() {
        File[] f = getCacheDir().listFiles((d, n) -> n.matches("p\\d+\\.wav"));
        return f == null ? new File[0] : f;
    }

    private void make(int n) {
        n %= paras.size();
        if (!ttsReady || ready.contains(n) || !asked.add(n)) return;
        Bundle b = new Bundle();
        tts.synthesizeToFile(paras.get(n), b, file(n), String.valueOf(n));
    }

    private void made(int n) {
        ready.add(n);
        if (wantPlay && !hearing && player == null && n == at) start();
    }

    private AudioAttributes speech() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    }

    void play() {
        if (hearing) return;
        if (inCall()) { Log.add(this, "Not reading during a call"); return; }
        if (wantPlay && player != null && player.isPlaying()) return;
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { Log.add(this, "Another app is using the sound"); return; }
        wantPlay = true;
        focusPaused = false;
        wake.acquire(6 * 60 * 60 * 1000L);
        if (player != null) player.start();
        else if (ready.contains(at)) start();
        else make(at);
        changed();
    }

    private void start() {
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(speech());
            player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            player.setDataSource(file(at).getPath());
            player.setOnCompletionListener(m -> next());
            player.setOnErrorListener((m, a, b) -> { Log.add(this, "Playback error " + a + "/" + b); drop(); return true; });
            player.prepare();
            player.start();
            Log.add(this, "Reading paragraph " + (at + 1) + screen());
            make(at + 1);
            make(at + 2);
        } catch (Exception e) {
            Log.add(this, "Couldn't play paragraph " + (at + 1) + ": " + e.getMessage());
            drop();
        }
        changed();
    }

    private void drop() { if (player != null) { player.release(); player = null; } }

    private void next() {
        drop();
        at = (at + 1) % paras.size();
        savePlace();
        if (!wantPlay) return;
        if (ready.contains(at)) start(); else make(at);
    }

    private void hop(int d) {
        drop();
        at = Math.floorMod(at + d, paras.size());
        savePlace();
        if (wantPlay && !hearing) { if (ready.contains(at)) start(); else make(at); }
        changed();
    }

    void pause(String why) {
        if (hearing) stopEar();
        if (!wantPlay) return;
        wantPlay = false;
        if (player != null && player.isPlaying()) player.pause();
        if (wake.isHeld()) wake.release();
        savePlace();
        Log.add(this, why);
        changed();
    }

    private void savePlace() { getSharedPreferences("app", 0).edit().putInt("at", at).apply(); }

    private void focusChanged(int f) {
        if (inCall() || onCall) { callChanged(); return; }
        if (hearing) return; // the microphone itself takes the sound for a moment
        if (f == AudioManager.AUDIOFOCUS_GAIN) { if (focusPaused) play(); }
        else if (f == AudioManager.AUDIOFOCUS_LOSS) pause("Another app took over the sound");
        else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT && playing()) { pause("Paused for another sound"); focusPaused = true; }
    }

    private String screen() { return getSystemService(PowerManager.class).isInteractive() ? "" : " (screen off)"; }

    /* ---- phone calls ---- */

    /** Ringing, talking, or on an internet call such as WhatsApp or Meet. */
    private boolean inCall() { return audio.getMode() != AudioManager.MODE_NORMAL; }

    /** While the phone rings or a call is on, let go of the sound, the microphone and the earbud buttons. */
    private void callChanged() {
        if (inCall() && !onCall) {
            onCall = true;
            afterCall = wantPlay || hearing || focusPaused;
            if (hearing) {
                String said = partial;
                stopEar();
                if (!said.isEmpty()) Log.add(this, "NOTE on paragraph " + (at + 1) + " (cut off by a call): \u201c" + said + "\u201d");
            }
            wantPlay = false;
            focusPaused = false;
            if (player != null && player.isPlaying()) player.pause();
            savePlace();
            changed();
            session.setActive(false);
            Log.add(this, "Phone call: stepped aside");
        } else if (!inCall() && onCall) {
            onCall = false;
            session.setActive(true);
            Log.add(this, "Call over");
            if (afterCall) ui.postDelayed(() -> { if (!inCall() && !hearing && !wantPlay) play(); }, 2000);
            else if (wake.isHeld()) wake.release();
            afterCall = false;
        }
    }

    /* ---- spoken notes ---- */

    /** Short press: pause or play. Two quick presses: a note, for earbuds that don't send "next track". */
    private void tapped(int key) {
        long now = SystemClock.elapsedRealtime();
        boolean twice = now - lastTap < 800;
        lastTap = twice ? 0 : now;
        if (hearing) { mark(); return; }
        if (afterSay != null && !twice) { afterSay = null; pause("Paused" + screen()); rest("Paused"); return; }
        if (twice) { Log.add(this, "Two quick presses" + screen()); mark(); return; }
        if (playing()) { if (tapListens()) mark(true); else pause("Paused" + screen()); }
        else if (key != KeyEvent.KEYCODE_MEDIA_PAUSE) play();
    }

    private boolean tapListens() { return getSharedPreferences("app", 0).getBoolean("tapnote", false); }

    void mark() { mark(false); }

    /** @param tap true when a plain play/pause tap started it, so silence means "just pause". */
    void mark(boolean tap) {
        if (inCall()) return;
        if (hearing) { if (ear != null) ear.stopListening(); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.add(this, "The microphone isn't allowed yet. Open the app and allow it.");
            if (tap) pause("Paused");
            return;
        }
        hearing = true;
        afterSay = null;
        fromTap = tap;
        wantPlay = false;
        partial = "";
        wake.acquire(6 * 60 * 60 * 1000L);
        if (player != null && player.isPlaying()) player.pause();
        changed();
        earbud = getSharedPreferences("app", 0).getBoolean("earbud", false) && useEarbudMic(true);
        ui.postDelayed(this::listen, earbud ? 1500 : 350);
    }

    private void listen() {
        if (!hearing || inCall()) return;
        boolean local = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
        if (!local && !SpeechRecognizer.isRecognitionAvailable(this)) { heard("", "This phone has no speech recognition"); return; }
        ear = local ? SpeechRecognizer.createOnDeviceSpeechRecognizer(this) : SpeechRecognizer.createSpeechRecognizer(this);
        ear.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) {
                Log.add(ReaderService.this, "Listening" + screen());
                beep(ToneGenerator.TONE_PROP_BEEP);
            }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float v) {}
            @Override public void onBufferReceived(byte[] b) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onPartialResults(Bundle b) { String t = best(b); if (t.length() >= partial.length()) partial = t; }
            @Override public void onEvent(int t, Bundle b) {}
            @Override public void onResults(Bundle b) { String t = best(b); heard(t.length() * 2 < partial.length() ? partial : t, null); }
            @Override public void onError(int e) { heard(partial, "Speech error " + e + " (" + name(e) + ")"); }
        });
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 4000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        ear.startListening(i);
        earLimit = () -> heard(partial, "Listening took too long");
        ui.postDelayed(earLimit, 45000);
    }

    private static String best(Bundle b) {
        ArrayList<String> r = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return r == null || r.isEmpty() || r.get(0) == null ? "" : r.get(0).trim();
    }

    private static String name(int e) {
        switch (e) {
            case SpeechRecognizer.ERROR_AUDIO: return "microphone";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "not allowed";
            case SpeechRecognizer.ERROR_NETWORK: case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "network";
            case SpeechRecognizer.ERROR_NO_MATCH: return "didn't understand";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "heard nothing";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "busy";
            case 12: case 13: return "language not installed";
            default: return "other";
        }
    }

    private void heard(String text, String problem) {
        if (!hearing) return;
        stopEar();
        if (text.matches("(?i)(pause|stop|stop reading|pause reading)\\W*")) { rest("Paused by voice"); return; }
        if (!text.isEmpty()) {
            Log.add(this, "NOTE on paragraph " + (at + 1) + screen() + ": \u201c" + text + "\u201d");
            say("Noted: " + text, this::play);
            return;
        } else {
            Log.add(this, (problem == null ? "Heard nothing" : problem) + screen());
            if (fromTap) { rest("Paused"); return; }
            say(problem != null && problem.contains("not installed") ? "Speech recognition isn't set up on this phone." : "I didn't catch that.", this::play);
        }
    }

    /** Speaks a short message, then carries on. */
    private void say(String text, Runnable then) {
        Runnable[] once = new Runnable[1];
        once[0] = () -> { if (afterSay == once[0]) { afterSay = null; ui.removeCallbacks(once[0]); if (!hearing && !inCall()) then.run(); } };
        afterSay = once[0];
        ui.postDelayed(once[0], 3000 + text.length() * 90L);
        // Give the earbuds a moment to switch back from microphone quality.
        ui.postDelayed(() -> { if (afterSay == once[0]) tts.speak(text, TextToSpeech.QUEUE_ADD, null, "say"); }, earbud ? 900 : 150);
    }

    private void rest(String why) {
        if (wake.isHeld()) wake.release();
        savePlace();
        Log.add(this, why);
        changed();
    }

    private void stopEar() {
        hearing = false;
        if (earLimit != null) ui.removeCallbacks(earLimit);
        if (ear != null) { ear.destroy(); ear = null; }
        useEarbudMic(false);
        changed();
    }

    private boolean useEarbudMic(boolean on) {
        if (Build.VERSION.SDK_INT < 31) return false;
        if (!on) { audio.clearCommunicationDevice(); return false; }
        for (AudioDeviceInfo d : audio.getAvailableCommunicationDevices())
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || d.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                boolean ok = audio.setCommunicationDevice(d);
                Log.add(this, ok ? "Using the earbud microphone" : "The earbud microphone was refused");
                return ok;
            }
        Log.add(this, "No earbud microphone found");
        return false;
    }

    private void beep(int tone) {
        try {
            ToneGenerator t = new ToneGenerator(hearing && earbud ? AudioManager.STREAM_VOICE_CALL : AudioManager.STREAM_MUSIC, 85);
            t.startTone(tone, 200);
            ui.postDelayed(t::release, 600);
        } catch (RuntimeException ignored) { }
    }

    /* ---- lock screen and notification ---- */

    private PendingIntent action(String a, int n) {
        return PendingIntent.getForegroundService(this, n, new Intent(this, ReaderService.class).setAction(a), PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification() {
        boolean p = playing();
        return new Notification.Builder(this, "read")
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(hearing ? "Listening to your note" : "Master Book")
                .setContentText("Paragraph " + (at + 1) + " of " + paras.size())
                .setOngoing(p || hearing)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(PendingIntent.getActivity(this, 9, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder(icon(p ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play), p ? "Pause" : "Play", action(TOGGLE, 1)).build())
                .addAction(new Notification.Action.Builder(icon(R.drawable.ic_note), "Marker", action(MARK, 2)).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1))
                .build();
    }

    private android.graphics.drawable.Icon icon(int r) { return android.graphics.drawable.Icon.createWithResource(this, r); }

    private void foreground() {
        int types = 0;
        if (Build.VERSION.SDK_INT >= 29) types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(1, notification(), mic ? types | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : types);
            else if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification(), types);
            else startForeground(1, notification());
        } catch (RuntimeException e) {
            // The microphone can only be claimed while the app is open; a button press later keeps what it already has.
            Log.add(this, "Background microphone refused: " + e.getClass().getSimpleName());
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification(), types);
        }
    }

    private void changed() {
        if (live != null) {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Paragraph " + (at + 1))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Master Book").build());
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                    .setState(playing() || hearing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build());
            getSystemService(NotificationManager.class).notify(1, notification());
        }
        if (onChange != null) ui.post(onChange);
    }
}
