package com.smoray.masterbook;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.*;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.*;
import org.json.*;

/** Shows the screens and passes messages between them and the reader. */
public class MainActivity extends Activity {
    private static final String HOME = "https://app.masterbook.local/";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView web;
    private Screens screens;
    private Store store;
    private TextToSpeech tts;
    private volatile boolean ttsReady;
    private volatile String newer = "";
    private boolean pageReady;
    private String waiting;
    private final Runnable slow = () -> { if (!pageReady && screens.usingDownload()) { screens.reject(); load(); } };

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = Store.get(this);
        screens = new Screens(this);
        web = new WebView(this);
        web.setBackgroundColor(0xFFF8B825);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        web.addJavascriptInterface(new Bridge(), "Native");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                if (!u.startsWith(HOME)) return none();
                String n = r.getUrl().getPath() == null || r.getUrl().getPath().length() < 2 ? "index.html" : r.getUrl().getPath().substring(1);
                try {
                    String m = n.endsWith(".html") ? "text/html" : n.endsWith(".js") ? "text/javascript" : n.endsWith(".css") ? "text/css" : n.endsWith(".woff2") ? "font/woff2" : n.endsWith(".svg") ? "image/svg+xml" : "application/octet-stream";
                    return new WebResourceResponse(m, m.startsWith("text") ? "utf-8" : null, 200, "OK", Collections.singletonMap("Cache-Control", "no-store"), screens.open(n));
                } catch (IOException e) { return none(); }
            }
            private WebResourceResponse none() { return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", Collections.emptyMap(), new ByteArrayInputStream(new byte[0])); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return !r.getUrl().toString().startsWith(HOME); }
            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) { recreate(); return true; }
        });
        web.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(0, 0, 0, 0);
            ViewGroup.MarginLayoutParams p = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
            p.setMargins(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(), i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            v.setLayoutParams(p);
            return i;
        });
        android.widget.FrameLayout f = new android.widget.FrameLayout(this);
        f.addView(web, new android.widget.FrameLayout.LayoutParams(-1, -1));
        setContentView(f);
        load();

        tts = new TextToSpeech(this, r -> { ttsReady = r == TextToSpeech.SUCCESS; tell("voices", ""); });
        List<String> ask = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) ask.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) ask.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), 1);
        look(false);
        if (b == null) incoming(getIntent());
    }

    private void load() {
        pageReady = false;
        ui.removeCallbacks(slow);
        ui.postDelayed(slow, 10000);
        web.loadUrl(HOME);
    }

    /** Looks for newer screens, and for a newer installed part. */
    private void look(boolean asked) {
        new Thread(() -> {
            boolean fresh = screens.update();
            newer = Updater.newer();
            ui.post(() -> {
                if (isDestroyed()) return;
                if (fresh) { screens.swap(); load(); }
                else tell("update", asked && newer.isEmpty() ? "You have the newest version." : "");
            });
        }).start();
    }

    @Override protected void onStart() { super.onStart(); ReaderService.onChange = () -> tell("state", ""); tell("state", ""); }
    @Override protected void onStop() { ReaderService.onChange = null; super.onStop(); }
    @Override protected void onDestroy() { ui.removeCallbacksAndMessages(null); if (tts != null) tts.shutdown(); web.destroy(); super.onDestroy(); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); incoming(i); }
    @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) { tell("state", ""); }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { web.evaluateJavascript("window.goBack?goBack():false", r -> { if (!"true".equals(r)) moveTaskToBack(true); }); }

    private void tell(String what, String text) {
        ui.post(() -> { if (!isDestroyed() && pageReady) web.evaluateJavascript("window.fromApp&&fromApp(" + JSONObject.quote(what) + "," + JSONObject.quote(text) + ")", null); });
    }

    /* ---- bringing in a book ---- */

    private void incoming(Intent i) {
        if (i == null) return;
        Uri u = Intent.ACTION_VIEW.equals(i.getAction()) ? i.getData() : null;
        if (Intent.ACTION_SEND.equals(i.getAction())) u = i.getParcelableExtra(Intent.EXTRA_STREAM);
        if (u != null) bring(u);
    }

    /**
     * Picks up a book the book app has just copied. It looks by itself only for a day after this app opened the
     * book app, and only at something copied since then, so it never reads anything else you copy.
     */
    @Override public void onWindowFocusChanged(boolean on) { super.onWindowFocusChanged(on); if (on) copied(false); }

    private void copied(boolean asked) {
        ClipboardManager m = getSystemService(ClipboardManager.class);
        ClipDescription d = m.getPrimaryClipDescription();
        long when = d == null ? 0 : d.getTimestamp(), left = store.prefs.getLong("away", 0);
        boolean text = d != null && d.hasMimeType("text/*");
        if (!asked && (!text || when <= left || System.currentTimeMillis() - left > 86_400_000L || when == store.prefs.getLong("clip", 0))) return;
        ClipData c = text ? m.getPrimaryClip() : null;
        CharSequence t = c == null || c.getItemCount() == 0 ? null : c.getItemAt(0).getText();
        store.prefs.edit().putLong("clip", when).apply();
        if (t == null || !t.toString().startsWith(Store.UPDATE)) {
            if (asked) tell("problem", "No book is waiting yet. In your book app, press “Send to phone app”, then come back.");
            return;
        }
        String s = t.toString();
        new Thread(() -> {
            try {
                String id = store.importBook(Store.unpack(s));
                ui.post(() -> { if (Build.VERSION.SDK_INT >= 28) m.clearPrimaryClip(); });
                ready(id);
            } catch (Exception e) { tell("problem", "The book didn't copy across completely. Your phone's copy is unchanged. Press “Send to phone app” again."); }
        }).start();
    }

    private void ready(String id) {
        ui.post(() -> { if (ReaderService.live != null) ReaderService.live.reload(id); if (pageReady) tell("book", id); else waiting = id; });
    }

    private void bring(Uri u) {
        new Thread(() -> {
            try {
                var in = getContentResolver().openInputStream(u);
                if (in == null) throw new IOException();
                ready(store.importBook(Store.read(in)));
            } catch (Exception e) { tell("problem", "That file isn't a Master Book file. In your book app, use “Send to phone app” and open the file it saves."); }
        }).start();
    }

    @Override protected void onActivityResult(int r, int c, Intent d) { if (r == 5 && c == RESULT_OK && d != null && d.getData() != null) bring(d.getData()); }

    private void send(String a, String book, String chapter, int p) {
        ui.post(() -> {
            Intent i = new Intent(this, ReaderService.class).setAction(a).putExtra("book", book).putExtra("chapter", chapter).putExtra("p", p);
            startForegroundService(i);
        });
    }

    /* ---- what the screens can ask for. These run off the main thread. ---- */

    private final class Bridge {
        @JavascriptInterface public void ready() {
            ui.post(() -> {
                pageReady = true;
                ui.removeCallbacks(slow);
                tell("state", "");
                if (waiting != null) { tell("book", waiting); waiting = null; }
            });
        }

        @JavascriptInterface public String state() {
            try {
                ReaderService r = ReaderService.live;
                JSONObject o = new JSONObject();
                o.put("playing", r != null && r.playing()).put("hearing", r != null && r.hearing());
                String book = r != null && !r.book().isEmpty() ? r.book() : store.prefs.getString("lastBook", "");
                String chapter = r != null && !r.book().isEmpty() ? r.chapter() : store.prefs.getString("last:" + book, "");
                o.put("book", book).put("chapter", chapter).put("p", r != null && !r.book().isEmpty() ? r.position() : store.spot(book, chapter));
                o.put("voice", store.prefs.getString("voice", "")).put("rate", (double) store.prefs.getFloat("rate", 1f));
                for (String k : new String[]{"earbud", "tapnote", "logkeys"}) o.put(k, store.prefs.getBoolean(k, false));
                o.put("eitherside", store.prefs.getBoolean("eitherside", true)).put("buzz", store.prefs.getBoolean("buzz", true)).put("sounds", store.prefs.getString("sounds", ""));
                o.put("keys", store.prefs.getString("keys", "")).put("phones", ReaderService.phones(getSystemService(AudioManager.class)));
                o.put("testing", r != null && r.testing).put("key", r == null ? "" : r.lastKey).put("keyn", r == null ? 0 : r.keyCount);
                o.put("mic", checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED);
                o.put("app", BuildConfig.VERSION_NAME).put("shell", BuildConfig.SHELL).put("screens", screens.version()).put("newer", newer);
                return o.put("phone", Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE).toString();
            } catch (JSONException e) { return "{}"; }
        }

        @JavascriptInterface public String library() { return store.library().toString(); }

        @JavascriptInterface public String chapter(String book, String chapter) {
            JSONObject b = store.book(book);
            JSONArray cs = b == null ? null : b.optJSONArray("chapters");
            for (int i = 0; cs != null && i < cs.length(); i++) { JSONObject c = cs.optJSONObject(i); if (c != null && c.optString("id").equals(chapter)) return String.valueOf(c.optJSONArray("paras")); }
            return "[]";
        }

        @JavascriptInterface public void open(String book, String chapter, int p) { send(ReaderService.OPEN, book, chapter, p); }
        @JavascriptInterface public void toggle() { send(ReaderService.TOGGLE, "", "", -1); }
        @JavascriptInterface public void back() { send(ReaderService.BACK, "", "", -1); }
        @JavascriptInterface public void next() { send(ReaderService.NEXT, "", "", -1); }
        @JavascriptInterface public void mark() { send(ReaderService.MARK, "", "", -1); }
        @JavascriptInterface public void stop() { ui.post(() -> { if (ReaderService.live != null) send(ReaderService.STOP, "", "", -1); }); }

        @JavascriptInterface public String notes() { return store.notesText(); }
        @JavascriptInterface public void addNote(String book, String chapter, int p, String quote, String text) { store.addNote(book, chapter, p, quote, text); }
        @JavascriptInterface public int addEdit(String book, String chapter, int p, String from, String to) { int at = store.addEdit(book, chapter, p, from, to); if (at >= 0) fresh(book); return at; }
        @JavascriptInterface public boolean undoEdit(String id, String book) { boolean ok = store.undoEdit(id); if (ok) fresh(book); return ok; }
        private void fresh(String book) { ui.post(() -> { if (ReaderService.live != null) ReaderService.live.reload(book); }); }
        @JavascriptInterface public void editNote(String id, String text) { store.editNote(id, text); }
        @JavascriptInterface public void deleteNote(String id) { store.deleteNote(id); }
        @JavascriptInterface public void sentNotes(String ids, boolean sent) { store.sentNotes(ids, sent); }

        @JavascriptInterface public String voices() {
            JSONArray a = new JSONArray();
            try {
                if (ttsReady) for (Voice v : tts.getVoices()) {
                    if (!"en".equals(v.getLocale().getLanguage()) || v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                    a.put(new JSONObject().put("name", v.getName()).put("place", v.getLocale().getDisplayCountry(Locale.US)).put("quality", v.getQuality()).put("online", v.isNetworkConnectionRequired()));
                }
            } catch (Exception ignored) { }
            return a.toString();
        }

        @JavascriptInterface public void tryVoice(String name) {
            ui.post(() -> {
                if (!ttsReady || (ReaderService.live != null && ReaderService.live.playing())) return;
                try { for (Voice v : tts.getVoices()) if (v.getName().equals(name)) tts.setVoice(v); } catch (RuntimeException ignored) { }
                tts.setSpeechRate(store.prefs.getFloat("rate", 1f));
                tts.speak("This is how your book will sound in this voice.", TextToSpeech.QUEUE_FLUSH, null, "try");
            });
        }

        @JavascriptInterface public void setVoice(String name) { store.prefs.edit().putString("voice", name).apply(); changed(); }
        @JavascriptInterface public void setRate(float r) { store.prefs.edit().putFloat("rate", Math.max(.6f, Math.min(2f, r))).apply(); changed(); }
        @JavascriptInterface public void setOption(String k, boolean on) { if (k.matches("[a-z]{2,16}") && !k.equals("seeded")) store.prefs.edit().putBoolean(k, on).apply(); }
        @JavascriptInterface public void setKeys(String json) { store.prefs.edit().putString("keys", json).apply(); }
        @JavascriptInterface public void testKeys(boolean on) { if (on) send(ReaderService.TEST, "", "", -1); else ui.post(() -> { if (ReaderService.live != null) ReaderService.live.test(false); }); }
        @JavascriptInterface public void setSounds(String json) { store.prefs.edit().putString("sounds", json).apply(); }
        @JavascriptInterface public void trySound(String which) { ui.post(() -> { if (ReaderService.live != null) ReaderService.live.cue(which); else tell("problem", "Press play on a chapter once, then try the sounds."); }); }
        private void changed() { ui.post(() -> { if (ReaderService.live != null) ReaderService.live.settingsChanged(); }); }

        @JavascriptInterface public void pickFile() {
            ui.post(() -> {
                try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 5); }
                catch (ActivityNotFoundException e) { tell("problem", "This phone has no file picker."); }
            });
        }

        @JavascriptInterface public void removeBook(String id) {
            ReaderService r = ReaderService.live;
            if (r != null && r.book().equals(id)) stop();
            store.removeBook(id);
        }

        @JavascriptInterface public void getCopied() { ui.post(() -> copied(true)); }

        @JavascriptInterface public void copy(String text) { ui.post(() -> getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Master Book", text))); }

        /** Opens the Claude book app in the browser. No other address is allowed. */
        @JavascriptInterface public void openLink(String url) {
            if (!url.startsWith("https://claude.ai/")) return;
            store.prefs.edit().putLong("away", System.currentTimeMillis()).apply();
            ui.post(() -> {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { startActivity(new Intent(i).setPackage("com.android.chrome")); }
                catch (ActivityNotFoundException e) { try { startActivity(i); } catch (ActivityNotFoundException x) { tell("problem", "No browser was found."); } }
            });
        }

        @JavascriptInterface public String log() { return store.prefs.getString("log", ""); }
        @JavascriptInterface public void clearLog() { store.prefs.edit().remove("log").apply(); }
        @JavascriptInterface public void checkUpdates() { look(true); }
        @JavascriptInterface public void installApp() { ui.post(() -> { if (ReaderService.live != null && ReaderService.live.playing()) tell("problem", "Pause the reading first, then press Install."); else Updater.install(MainActivity.this, s -> tell("problem", s)); }); }
        @JavascriptInterface public void allowMic() { ui.post(() -> {
            if (shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            else startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        }); }
    }
}
