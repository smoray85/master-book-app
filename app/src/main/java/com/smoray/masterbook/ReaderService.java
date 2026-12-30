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
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Reads paragraphs aloud with the screen off and takes spoken notes.
 * The phone's voice is first written to a sound file and then played by this app, so Android
 * treats it as this app's own media and sends the earbud buttons here.
 */
public class ReaderService extends Service {
    static final String OPEN = "open", PLAY = "play", BACK = "back", NEXT = "next", TOGGLE = "toggle", TEST = "test", MARK = "mark", STOP = "stop";
    static ReaderService live;
    static Runnable onChange;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Store store;
    private List<String> paras = new ArrayList<>();
    private String bookId = "", bookTitle = "", chapterId = "", chapterTitle = "";
    private int chapterNo, part;
    private float rate = 1f;
    private final Set<String> ready = new HashSet<>(), asked = new HashSet<>();
    private MediaSession session;
    private TextToSpeech tts;
    private boolean ttsReady, wantPlay, hearing, focusPaused, fromTap, onCall, afterCall, earbud;
    private Runnable afterSay;
    private Object modeListener;
    private boolean pressed, tapPaused;
    private long lastTap, markAt;
    private boolean linked, unplugged;
    /** While buttons are being set up, presses are only reported to the screen. */
    boolean testing;
    String lastKey = "";
    int keyCount;
    private String pressSig = "";
    private long pressAt;
    private final Runnable testOver = () -> test(false);
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            store.log("Headphones disconnected" + screen());
            afterCall = false;
            focusPaused = false;
            if (hearing) { unplugged = true; return; }
            boolean speaking = afterSay != null;
            afterSay = null;
            if (speaking && tts != null) tts.stop();
            if (wantPlay) pause("Paused so it doesn't play out loud");
            else if (speaking) rest("Paused so it doesn't play out loud");
        }
    };
    private final BroadcastReceiver link = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            linked = i.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) == AudioManager.SCO_AUDIO_STATE_CONNECTED;
        }
    };
    private int noteAt;
    private final Runnable held = () -> { pressed = false; store.log("Long press" + screen()); press("hold"); };
    private MediaPlayer player;
    private SpeechRecognizer ear;
    private PowerManager.WakeLock wake;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private int at, errors;
    private String partial = "", heardSoFar = "";
    private boolean finish;
    private final Runnable quiet = () -> heard(heardSoFar, null);
    private Runnable earLimit;

    boolean playing() { return wantPlay && !hearing; }
    boolean hearing() { return hearing; }
    int position() { return at; }
    String book() { return bookId; }
    String chapter() { return chapterId; }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        live = this;
        store = Store.get(this);
        rate = store.prefs.getFloat("rate", 1f);
        audio = getSystemService(AudioManager.class);
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "masterbook:reading");
        wake.setReferenceCounted(false);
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
                    store.log("Headphones sent: " + KeyEvent.keyCodeToString(k.getKeyCode()).replace("KEYCODE_", "") + screen());
                int c = k.getKeyCode();
                String sig = Keys.signal(c);
                if (sig == null) return super.onMediaButtonEvent(i);
                boolean down = k.getAction() == KeyEvent.ACTION_DOWN && k.getRepeatCount() == 0;
                if (!sig.equals("tap")) { if (down) press(sig); return true; }
                if (down) {
                    ui.removeCallbacks(held);
                    pressed = true;
                    ui.postDelayed(held, 650);
                } else if (k.getAction() == KeyEvent.ACTION_UP && pressed) {
                    ui.removeCallbacks(held);
                    pressed = false;
                    tapped(c, k.getEventTime());
                }
                return true;
            }
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause("Paused from a button"); }
            @Override public void onStop() { pause("Stopped from a button"); }
            @Override public void onSkipToNext() { press("next"); }
            @Override public void onSkipToPrevious() { press("prev"); }
        }, ui);
        session.setActive(true);
        registerReceiver(link, new IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED));
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));

        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(speech())
                .setOnAudioFocusChangeListener(this::focusChanged, ui).build();

        if (Build.VERSION.SDK_INT >= 31) {
            AudioManager.OnModeChangedListener l = m -> callChanged();
            audio.addOnModeChangedListener(getMainExecutor(), l);
            modeListener = l;
        }

        tts = new TextToSpeech(this, s -> ui.post(() -> {
            if (s != TextToSpeech.SUCCESS) { store.log("The phone's voice didn't start (" + s + ")"); return; }
            ttsReady = true;
            applyVoice();
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) {
                    if (id.equals("say")) ui.post(() -> { if (afterSay != null) afterSay.run(); });
                    else ui.post(() -> made(id));
                }
                @Override public void onError(String id) {
                    if (id.equals("say")) { ui.post(() -> { if (afterSay != null) afterSay.run(); }); return; }
                    ui.post(() -> {
                        asked.remove(id);
                        store.log("The voice had trouble with a paragraph, so it was skipped");
                        if (wantPlay && !hearing && player == null && id.equals(key(at, part))) next();
                    });
                }
            });
            ahead();
        }));
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null || i.getAction() == null ? "" : i.getAction();
        foreground();
        switch (a) {
            case OPEN: open(i.getStringExtra("book"), i.getStringExtra("chapter"), i.getIntExtra("p", -1), true); break;
            case PLAY: ensure(); play(); break;
            case BACK: hop(-1); break;
            case NEXT: hop(1); break;
            case TOGGLE: if (playing()) pause("Paused"); else { ensure(); play(); } break;
            case MARK: mark(); break;
            case TEST: test(true); break;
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
        unregisterReceiver(link);
        unregisterReceiver(noisy);
        ui.removeCallbacksAndMessages(null);
        if (Build.VERSION.SDK_INT >= 31 && modeListener != null) audio.removeOnModeChangedListener((AudioManager.OnModeChangedListener) modeListener);
        session.release();
        if (wake.isHeld()) wake.release();
        live = null;
        changed();
        super.onDestroy();
    }

    /* ---- reading ---- */

    private File[] files() {
        File[] f = getCacheDir().listFiles((d, n) -> n.startsWith("v") && n.endsWith(".wav"));
        return f == null ? new File[0] : f;
    }

    /** Opens the book that was last heard, if nothing is open yet. */
    private void ensure() {
        if (!paras.isEmpty()) return;
        String b = store.prefs.getString("lastBook", "");
        open(b, store.prefs.getString("last:" + b, ""), -1, false);
    }

    private boolean open(String book, String chapter, int p, boolean start) {
        JSONObject b = book == null ? null : store.book(book);
        JSONArray cs = b == null ? null : b.optJSONArray("chapters");
        for (int i = 0; cs != null && i < cs.length(); i++) {
            JSONObject c = cs.optJSONObject(i);
            if (c == null || !c.optString("id").equals(chapter)) continue;
            if (hearing) stopEar();
            drop();
            afterSay = null;
            JSONArray ps = c.optJSONArray("paras");
            paras = new ArrayList<>();
            for (int k = 0; ps != null && k < ps.length(); k++) paras.add(ps.optString(k));
            bookId = book;
            bookTitle = b.optString("title");
            chapterId = chapter;
            chapterTitle = c.optString("title");
            chapterNo = c.optInt("n", i + 1);
            at = Math.max(0, Math.min(paras.size() - 1, p >= 0 ? p : store.spot(book, chapter)));
            part = 0;
            savePlace();
            ahead();
            if (start) { wantPlay = false; play(); }
            changed();
            return true;
        }
        return false;
    }

    /** After a new copy of the book is brought in, keep the place but use the new words. */
    void reload(String book) {
        if (!book.equals(bookId)) return;
        boolean was = playing();
        if (was) { wantPlay = false; drop(); }
        if (!open(bookId, chapterId, at, was)) { paras = new ArrayList<>(); pause("Chapter removed"); }
    }

    private static String spoken(String t) { return t.replaceAll("[*_#`]+", "").trim(); }

    /** The phone's voice takes about 4,000 characters at a time, so very long paragraphs are read in parts. */
    private List<String> parts(int n) {
        List<String> o = new ArrayList<>();
        if (n < 0 || n >= paras.size()) return o;
        String t = spoken(paras.get(n));
        while (t.length() > 3000) {
            int c = Math.max(t.lastIndexOf(". ", 3000), Math.max(t.lastIndexOf("? ", 3000), t.lastIndexOf("! ", 3000)));
            if (c < 500) c = 2999;
            o.add(t.substring(0, c + 1));
            t = t.substring(c + 1).trim();
        }
        if (t.matches("(?s).*[\\p{L}\\p{N}].*")) o.add(t);
        return o;
    }

    private String key(int n, int k) {
        List<String> l = parts(n);
        if (k >= l.size()) return "";
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest((store.prefs.getString("voice", "") + "|" + l.get(k)).getBytes("UTF-8"));
            StringBuilder s = new StringBuilder("v");
            for (int i = 0; i < 12; i++) s.append(String.format("%02x", h[i]));
            return s.toString();
        } catch (Exception e) { return ""; }
    }

    private File file(String key) { return new File(getCacheDir(), key + ".wav"); }

    private void make(int n, int k) {
        String id = key(n, k);
        if (!ttsReady || id.isEmpty() || ready.contains(id) || !asked.add(id)) return;
        tts.synthesizeToFile(parts(n).get(k), new Bundle(), file(id), id);
    }

    /** Prepares the next few paragraphs and clears out sound files that are no longer needed. */
    private void ahead() {
        Set<String> keep = new HashSet<>();
        for (int n = at - 1; n <= at + 3; n++) for (int k = 0; k < parts(n).size(); k++) { keep.add(key(n, k)); if (n >= at) make(n, k); }
        for (File f : files()) {
            String id = f.getName().replace(".wav", "");
            if (ready.contains(id) && !keep.contains(id)) { ready.remove(id); asked.remove(id); f.delete(); }
        }
    }

    private void made(String id) {
        ready.add(id);
        if (wantPlay && !hearing && player == null && id.equals(key(at, part))) start();
    }

    private void applyVoice() {
        String want = store.prefs.getString("voice", "");
        Voice found = null;
        try { if (!want.isEmpty()) for (Voice v : tts.getVoices()) if (v.getName().equals(want)) found = v; } catch (RuntimeException ignored) { }
        if (found == null || tts.setVoice(found) != TextToSpeech.SUCCESS) tts.setLanguage(Locale.US);
    }

    /** Called when the voice or speed is changed on the settings screen. */
    void settingsChanged() {
        float was = rate;
        rate = store.prefs.getFloat("rate", 1f);
        if (player != null && was != rate && player.isPlaying()) player.setPlaybackParams(new PlaybackParams().setSpeed(rate));
        if (!ttsReady) return;
        applyVoice();
        if (player != null && !ready.contains(key(at, part))) { boolean p = playing(); drop(); if (p) { ahead(); go(); } }
        ahead();
    }

    private AudioAttributes speech() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    }

    void play() {
        if (hearing) return;
        if (inCall()) { store.log("Not reading during a call"); return; }
        if (wantPlay && player != null && player.isPlaying()) return;
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { store.log("Another app is using the sound"); return; }
        wantPlay = true;
        focusPaused = false;
        wake.acquire(6 * 60 * 60 * 1000L);
        if (paras.isEmpty()) { wantPlay = false; changed(); return; }
        if (player != null) { player.setPlaybackParams(new PlaybackParams().setSpeed(rate)); player.start(); }
        else go();
        changed();
    }

    /** Plays the current paragraph now, or as soon as it's ready. */
    private void go() {
        if (parts(at).isEmpty()) { next(); return; }
        if (ready.contains(key(at, part))) start(); else make(at, part);
    }

    private void start() {
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(speech());
            player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            player.setDataSource(file(key(at, part)).getPath());
            player.setOnCompletionListener(m -> next());
            player.setOnErrorListener((m, a, b) -> { store.log("Playback error " + a + "/" + b); drop(); ui.postDelayed(() -> { if (wantPlay && player == null) next(); }, 500); return true; });
            player.prepare();
            player.setPlaybackParams(new PlaybackParams().setSpeed(rate));
            player.start();
            errors = 0;
            ahead();
        } catch (Exception e) {
            store.log("Couldn't play a paragraph: " + e.getMessage());
            drop();
            String id = key(at, part);
            ready.remove(id);
            asked.remove(id);
            if (++errors < 3) ui.postDelayed(() -> { if (wantPlay && player == null) go(); }, 500); else pause("Stopped after repeated errors");
        }
        changed();
    }

    private void drop() { if (player != null) { player.release(); player = null; } }

    private void next() {
        drop();
        if (part + 1 < parts(at).size()) { part++; if (wantPlay) go(); return; }
        part = 0;
        if (at + 1 < paras.size()) {
            at++;
            savePlace();
            if (wantPlay) go();
            changed();
            return;
        }
        String done = chapterId;
        String to = beside(1);
        boolean on = wantPlay;
        if (to.isEmpty()) { store.spot(bookId, done, 0); at = 0; wantPlay = on; pause("End of the book" + screen()); return; }
        store.spot(bookId, done, 0);
        store.log("Next chapter" + screen());
        open(bookId, to, 0, on);
    }

    private String beside(int d) {
        JSONObject b = store.book(bookId);
        JSONArray cs = b == null ? null : b.optJSONArray("chapters");
        for (int i = 0; cs != null && i < cs.length(); i++)
            if (cs.optJSONObject(i).optString("id").equals(chapterId)) { JSONObject n = cs.optJSONObject(i + d); return n == null ? "" : n.optString("id"); }
        return "";
    }

    void hop(int d) {
        if (paras.isEmpty()) return;
        boolean on = wantPlay && !hearing;
        drop();
        part = 0;
        if (at + d >= paras.size()) { String to = beside(1); if (!to.isEmpty()) { open(bookId, to, 0, on); return; } }
        at = Math.max(0, Math.min(paras.size() - 1, at + d));
        savePlace();
        ahead();
        if (on) go();
        changed();
    }

    void pause(String why) {
        if (hearing) stopEar();
        if (!wantPlay) return;
        wantPlay = false;
        if (player != null && player.isPlaying()) player.pause();
        if (wake.isHeld()) wake.release();
        savePlace();
        store.log(why);
        changed();
    }

    private void savePlace() { if (!chapterId.isEmpty()) store.spot(bookId, chapterId, at); }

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
                String said = join(heardSoFar, partial);
                stopEar();
                if (!said.isEmpty()) keep(said);
            }
            wantPlay = false;
            focusPaused = false;
            if (player != null && player.isPlaying()) player.pause();
            savePlace();
            changed();
            session.setActive(false);
            store.log("Phone call: stepped aside");
        } else if (!inCall() && onCall) {
            onCall = false;
            session.setActive(true);
            store.log("Call over");
            if (afterCall) ui.postDelayed(() -> { if (!inCall() && !hearing && !wantPlay) play(); }, 2000);
            else if (wake.isHeld()) wake.release();
            afterCall = false;
        }
    }

    /* ---- spoken notes ---- */

    /** One press of any kind except a plain play/pause press, which needs timing and is handled in tapped(). */
    private void press(String sig) {
        long now = SystemClock.uptimeMillis();
        if (sig.equals(pressSig) && now - pressAt < 350) return; // some headphones send the same press twice
        pressSig = sig;
        pressAt = now;
        if (testing) { report(sig); return; }
        if (inCall()) return;
        String a = Keys.action(sig, store.prefs.getString("keys", ""), store.prefs.getBoolean("eitherside", true));
        if (a.equals("none")) return;
        if (hearing) { mark(); return; }
        switch (a) {
            case "toggle": if (playing()) pause("Paused" + screen()); else { ensure(); play(); } break;
            case "back": hop(-1); break;
            case "next": hop(1); break;
            default: cue("caught"); mark();
        }
    }

    private void report(String sig) {
        lastKey = sig;
        keyCount++;
        ui.removeCallbacks(testOver);
        ui.postDelayed(testOver, 180000);
        changed();
    }

    void test(boolean on) {
        ui.removeCallbacks(testOver);
        if (on == testing) return;
        testing = on;
        lastTap = 0;
        if (on) {
            if (hearing) stopEar();
            afterSay = null;
            pause("Setting up buttons");
            lastKey = "";
            // The phone sends buttons to whichever app made a sound last, so make one.
            audio.requestAudioFocus(focus);
            session.setActive(true);
            tone("[[523,150,0.2],[659,260,0.2]]");
            ui.postDelayed(testOver, 180000);
            changed();
        } else {
            audio.abandonAudioFocusRequest(focus);
            changed();
            if (paras.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
        }
    }

    /** The headphones in use now: their name, and whether they have a microphone. */
    static JSONObject phones(AudioManager m) throws JSONException {
        String name = "", kind = "";
        for (AudioDeviceInfo d : m.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            boolean air = t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_HEARING_AID;
            boolean wire = t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_USB_HEADSET;
            if (!air && !wire) continue;
            if (kind.equals("air") && !air) continue;
            kind = air ? "air" : "wire";
            name = air ? String.valueOf(d.getProductName()) : "Wired headphones";
        }
        boolean mic = false;
        for (AudioDeviceInfo d : m.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            int t = d.getType();
            mic |= kind.equals("air") ? t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == AudioDeviceInfo.TYPE_BLE_HEADSET : t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_USB_HEADSET;
        }
        return new JSONObject().put("name", name).put("kind", kind).put("mic", mic && !kind.isEmpty());
    }

    private boolean noPhones() { try { return phones(audio).optString("kind").isEmpty(); } catch (JSONException e) { return false; } }

    /** Short press: pause or play. Two quick presses: a note, for earbuds that don't send "next track". */
    private void tapped(int key, long when) {
        // Use the time the press happened, not when this app got around to it.
        long now = when > 0 ? when : SystemClock.uptimeMillis(), gap = now - lastTap;
        // After a press that paused the reading there's no rush: some earbuds send the second half of a double tap late.
        boolean twice = lastTap > 0 && gap >= 0 && gap < (tapPaused ? 2200 : 800);
        if (lastTap > 0 && gap < 5000) store.log("  " + gap + " ms after the last press" + (twice ? ", so a double tap" : ""));
        lastTap = twice ? 0 : now;
        if (testing) { tapPaused = !twice; report(twice ? "double" : "tap"); return; }
        if (hearing) { mark(); return; }
        if (twice) { tapPaused = false; press("double"); return; }
        if (afterSay != null) { afterSay = null; pause("Paused" + screen()); rest("Paused"); return; }
        tapPaused = playing();
        if (playing()) { if (tapListens()) mark(true); else pause("Paused" + screen()); }
        else if (key != KeyEvent.KEYCODE_MEDIA_PAUSE) play();
    }

    private boolean tapListens() { return store.prefs.getBoolean("tapnote", false); }

    void mark() { mark(false); }

    /** @param tap true when a plain play/pause tap started it, so silence means "just pause". */
    void mark(boolean tap) {
        if (inCall()) return;
        if (hearing) { finish = true; if (ear != null) ear.stopListening(); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            store.log("The microphone isn't allowed yet. Open the app and allow it.");
            if (tap) pause("Paused");
            return;
        }
        if (paras.isEmpty()) return;
        // A press in the first moments of a paragraph is nearly always about the one before.
        noteAt = at > 0 && part == 0 && player != null && player.getCurrentPosition() < 1800 ? at - 1 : at;
        hearing = true;
        finish = false;
        unplugged = false;
        afterSay = null;
        fromTap = tap;
        wantPlay = false;
        partial = "";
        wake.acquire(6 * 60 * 60 * 1000L);
        if (player != null && player.isPlaying()) player.pause();
        changed();
        heardSoFar = "";
        earbud = false;
        ui.postDelayed(() -> {
            if (!hearing || inCall()) return;
            linked = false;
            earbud = store.prefs.getBoolean("earbud", false) && useEarbudMic(true);
            markAt = SystemClock.elapsedRealtime();
            if (earbud) waitForLink(); else listen();
        }, 260);
    }

    /** Starts listening the moment the earbud microphone is connected, instead of after a fixed wait. */
    private void waitForLink() {
        if (!hearing || inCall()) return;
        long waited = SystemClock.elapsedRealtime() - markAt;
        // Newer Bluetooth LE headphones don't announce the connection the older way.
        if (Build.VERSION.SDK_INT >= 31 && waited > 300) { AudioDeviceInfo d = audio.getCommunicationDevice(); if (d != null && d.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) linked = true; }
        if (linked || waited > 2000) { store.log("  Headphone microphone ready in " + waited + " ms" + (linked ? "" : " (gave up waiting)")); listen(); }
        else ui.postDelayed(this::waitForLink, 60);
    }

    private void listen() {
        if (!hearing || inCall()) return;
        boolean local = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
        if (!local && !SpeechRecognizer.isRecognitionAvailable(this)) { heard("", "This phone has no speech recognition"); return; }
        ear = local ? SpeechRecognizer.createOnDeviceSpeechRecognizer(this) : SpeechRecognizer.createSpeechRecognizer(this);
        ear.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) {
                if (!heardSoFar.isEmpty()) return; // still the same note
                store.log("Listening" + screen());
                cue("ready");
                buzz();
            }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float v) {}
            @Override public void onBufferReceived(byte[] b) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onPartialResults(Bundle b) { String t = best(b); if (t.length() >= partial.length()) partial = t; if (!t.isEmpty()) ui.removeCallbacks(quiet); }
            @Override public void onEvent(int t, Bundle b) {}
            @Override public void onResults(Bundle b) { String t = best(b); piece(t.length() * 2 < partial.length() ? partial : t, null); }
            @Override public void onError(int e) { piece(partial, "Speech error " + e + " (" + name(e) + ")"); }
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
        if (heardSoFar.isEmpty()) {
            earLimit = () -> { heardSoFar = join(heardSoFar, partial); heard(heardSoFar, "Listening took too long"); };
            ui.postDelayed(earLimit, 90000);
        } else ui.postDelayed(quiet, 3000);
    }

    private static String join(String a, String b) { return (a + " " + b).trim(); }

    /** One stretch of speech has ended. Listen for a little more, and finish once it stays quiet. */
    private void piece(String text, String problem) {
        if (!hearing) return;
        ui.removeCallbacks(quiet);
        partial = "";
        if (text.isEmpty() || finish) { heard(join(heardSoFar, text), problem); return; }
        heardSoFar = join(heardSoFar, text);
        if (heardSoFar.matches("(?i)(pause|stop|stop reading|pause reading)\\W*")) { heard(heardSoFar, null); return; }
        if (ear != null) { ear.destroy(); ear = null; }
        listen();
    }

    /**
     * Plays one of the short sounds. They're lists of [pitch, milliseconds, loudness 0 to 1] chosen on the
     * settings screen, so new sounds don't need a new install.
     */
    void cue(String which) {
        String soft = "{\"caught\":[[330,160,0.16]],\"ready\":[[523,150,0.2],[659,260,0.2]]}";
        try {
            String set = store.prefs.getString("sounds", "");
            JSONArray notes = new JSONObject(set.isEmpty() ? soft : set).optJSONArray(which);
            if (notes != null && notes.length() > 0) tone(notes.toString());
        } catch (JSONException e) { store.log("A sound failed: " + e.getClass().getSimpleName()); }
    }

    private void tone(String list) {
        try {
            JSONArray notes = new JSONArray(list);
            int rate = 24000, n = 0;
            for (int k = 0; k < notes.length(); k++) n += rate * Math.min(1500, notes.getJSONArray(k).getInt(1)) / 1000;
            short[] d = new short[n + rate / 10];
            int o = 0;
            for (int k = 0; k < notes.length(); k++) {
                double hz = notes.getJSONArray(k).getDouble(0), loud = Math.max(0, Math.min(1, notes.getJSONArray(k).getDouble(2)));
                int len = rate * Math.min(1500, notes.getJSONArray(k).getInt(1)) / 1000;
                for (int x = 0; x < len; x++) {
                    double t = (double) x / rate, fade = Math.min(1, x / 240.0) * Math.exp(-4.0 * x / len) * Math.min(1, (len - x) / 240.0);
                    d[o + x] = (short) (30000 * loud * fade * (Math.sin(2 * Math.PI * hz * t) * 0.85 + Math.sin(4 * Math.PI * hz * t) * 0.15));
                }
                o += len;
            }
            boolean mic = hearing && earbud;
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(mic ? AudioAttributes.USAGE_VOICE_COMMUNICATION : AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(d.length * 2).build();
            t.write(d, 0, d.length);
            if (mic && Build.VERSION.SDK_INT >= 31 && audio.getCommunicationDevice() != null) t.setPreferredDevice(audio.getCommunicationDevice());
            t.play();
            ui.postDelayed(t::release, d.length * 1000L / rate + 700);
        } catch (Exception e) { store.log("A sound failed: " + e.getClass().getSimpleName()); }
    }

    private void buzz() {
        if (!store.prefs.getBoolean("buzz", true)) return;
        try {
            getSystemService(Vibrator.class).vibrate(VibrationEffect.createOneShot(120, 180), new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
        } catch (RuntimeException ignored) { }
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

    private void keep(String text) {
        if (noteAt < 0 || noteAt >= paras.size()) return;
        store.addNote(bookId, chapterId, noteAt, paras.get(noteAt), text);
        store.log("Note saved" + screen() + ", " + text.split("\\s+").length + " words");
    }

    private void heard(String text, String problem) {
        if (!hearing) return;
        stopEar();
        if (text.matches("(?i)(pause|stop|stop reading|pause reading)\\W*")) { rest("Paused by voice"); return; }
        if (!text.isEmpty()) {
            keep(text);
            if (unplugged && noPhones()) { rest("Paused so it doesn't play out loud"); return; }
            say("Noted: " + text, this::play);
            return;
        } else {
            store.log((problem == null ? "Heard nothing" : problem) + screen());
            if (fromTap || (unplugged && noPhones())) { rest("Paused"); return; }
            say(problem != null && problem.contains("not installed") ? "Speech recognition isn't set up on this phone." : "I didn't catch that.", this::play);
        }
    }

    /** Speaks a short message, then carries on. */
    private void say(String text, Runnable then) {
        Runnable[] once = new Runnable[1];
        once[0] = () -> { if (afterSay == once[0]) { afterSay = null; ui.removeCallbacks(once[0]); if (!hearing && !inCall()) then.run(); } };
        afterSay = once[0];
        ui.postDelayed(once[0], 5000 + text.length() * 90L);
        // Give the earbuds a moment to switch back from microphone quality.
        ui.postDelayed(() -> { if (afterSay == once[0]) tts.speak(text, TextToSpeech.QUEUE_ADD, null, "say"); }, earbud ? 1700 : 150);
    }

    private void rest(String why) {
        if (wake.isHeld()) wake.release();
        savePlace();
        store.log(why);
        changed();
    }

    private void stopEar() {
        hearing = false;
        ui.removeCallbacks(quiet);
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
                store.log(ok ? "Using the headphone microphone" : "The headphone microphone was refused");
                return ok;
            }
        store.log("These headphones have no microphone to use, so the phone's will listen");
        return false;
    }

    /* ---- lock screen and notification ---- */

    private PendingIntent action(String a, int n) {
        return PendingIntent.getForegroundService(this, n, new Intent(this, ReaderService.class).setAction(a), PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification() {
        boolean p = playing();
        return new Notification.Builder(this, "read")
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(hearing ? "Listening to your note" : chapterTitle.isEmpty() ? "Master Book" : chapterNo + ". " + chapterTitle)
                .setContentText(bookTitle)
                .setOngoing(p || hearing)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(PendingIntent.getActivity(this, 9, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder(icon(p ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play), p ? "Pause" : "Play", action(TOGGLE, 1)).build())
                .addAction(new Notification.Action.Builder(icon(R.drawable.ic_note), "Marker", action(MARK, 2)).build())
                .addAction(new Notification.Action.Builder(icon(android.R.drawable.ic_menu_close_clear_cancel), "Close", action(STOP, 3)).build())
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
            store.log("Background microphone refused: " + e.getClass().getSimpleName());
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification(), types);
        }
    }

    private void changed() {
        if (live != null) {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, chapterTitle.isEmpty() ? "Master Book" : chapterNo + ". " + chapterTitle)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, bookTitle.isEmpty() ? "Master Book" : bookTitle).build());
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                    .setState(playing() || hearing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build());
            getSystemService(NotificationManager.class).notify(1, notification());
        }
        if (onChange != null) ui.post(onChange);
    }
}
