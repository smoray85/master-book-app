package com.smoray.masterbook;

import android.content.Context;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONObject;

/**
 * The app's screens are web files. A copy ships inside the app, and newer ones are picked up from
 * the repository each time the app starts, with no install. A set that fails to start is dropped.
 */
final class Screens {
    static final String FROM = "https://raw.githubusercontent.com/smoray85/master-book-app/main/site/web/";
    private static volatile boolean busy;
    private final Context c;
    private final File live, next;
    private boolean downloaded;

    Screens(Context c) {
        this.c = c.getApplicationContext();
        live = new File(c.getFilesDir(), "screens");
        next = new File(c.getFilesDir(), "screens-next");
        choose();
    }

    private static int v(String json) { try { return new JSONObject(json).getInt("v"); } catch (Exception e) { return 0; } }
    private int bundled() { try { return v(Store.read(c.getAssets().open("web/version.json"))); } catch (IOException e) { return 0; } }

    void choose() {
        int d = 0;
        try { File f = new File(live, "version.json"); if (f.exists()) d = v(Store.read(f)); } catch (IOException ignored) { }
        downloaded = d > bundled();
    }

    int version() {
        try { return downloaded ? v(Store.read(new File(live, "version.json"))) : bundled(); } catch (IOException e) { return 0; }
    }

    boolean usingDownload() { return downloaded; }

    InputStream open(String name) throws IOException {
        if (!name.matches("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)+")) throw new FileNotFoundException(name);
        return downloaded ? new FileInputStream(new File(live, name)) : c.getAssets().open("web/" + name);
    }

    /** The downloaded screens didn't start, so go back to the ones that came with the app. */
    void reject() {
        Store.get(c).prefs.edit().putInt("badScreens", version()).apply();
        Store.get(c).log("Screens version " + version() + " didn't start, so the built-in ones are back");
        clear(live);
        downloaded = false;
    }

    private static void clear(File d) {
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        d.delete();
    }

    /** Runs off the main thread. True when a newer set is in place and the page should be reloaded. */
    boolean update() {
        if (busy) return false;
        busy = true;
        try {
            String text = new String(get(FROM + "version.json?t=" + System.currentTimeMillis()), "UTF-8");
            JSONObject m = new JSONObject(text);
            int v = m.getInt("v");
            if (v <= version() || v == Store.get(c).prefs.getInt("badScreens", 0) || m.getInt("shell") > BuildConfig.SHELL) return false;
            clear(next);
            if (!next.mkdirs()) return false;
            JSONObject files = m.getJSONObject("files");
            for (Iterator<String> i = files.keys(); i.hasNext(); ) {
                String n = i.next(), want = files.getString(n);
                if (!n.matches("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)+")) return false;
                byte[] b = null;
                try { b = all(open(n)); if (!hash(b).equals(want)) b = null; } catch (IOException ignored) { }
                if (b == null) b = get(FROM + n + "?v=" + v);
                if (!hash(b).equals(want)) return false; // still spreading across GitHub, so try next time
                try (FileOutputStream o = new FileOutputStream(new File(next, n))) { o.write(b); }
            }
            try (FileOutputStream o = new FileOutputStream(new File(next, "version.json"))) { o.write(text.getBytes("UTF-8")); }
            return true;
        } catch (Exception e) {
            return false;
        } finally { busy = false; }
    }

    /** Swaps in what update() fetched. Runs on the main thread, just before the page reloads. */
    void swap() {
        if (!new File(next, "version.json").exists()) return;
        clear(live);
        if (next.renameTo(live)) Store.get(c).log("Screens updated");
        choose();
    }

    private static byte[] all(InputStream in) throws IOException {
        try (in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    static String hash(byte[] b) throws Exception {
        StringBuilder s = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
        return s.toString();
    }

    static byte[] get(String u) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(12000);
        h.setReadTimeout(30000);
        h.setUseCaches(false);
        int code = h.getResponseCode();
        if (code == 404) throw new FileNotFoundException(u);
        if (code != 200) throw new IOException("HTTP " + code);
        return all(h.getInputStream());
    }
}
