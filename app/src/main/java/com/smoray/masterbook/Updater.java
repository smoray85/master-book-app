package com.smoray.masterbook;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.function.Consumer;
import org.json.JSONObject;

/** On every start, looks for a newer release on GitHub, downloads it and hands it to Android to install. */
final class Updater {
    static final String BASE = "https://github.com/smoray85/master-book-app/releases/latest/download/";
    private static volatile boolean busy, waiting;
    private static long last;

    static void check(Activity a, Consumer<String> say) {
        // Once per start, not every time the screen comes back, so saying no to an update isn't nagged about.
        boolean allowed = waiting && a.getPackageManager().canRequestPackageInstalls();
        long now = android.os.SystemClock.elapsedRealtime();
        if (busy || (last != 0 && !allowed && now - last < 30 * 60 * 1000L)) return;
        busy = true;
        waiting = false;
        last = now;
        new Thread(() -> {
            try {
                JSONObject v = new JSONObject(new String(bytes(open(BASE + "version.json")), "UTF-8"));
                int code = v.getInt("versionCode");
                if (code <= BuildConfig.VERSION_CODE) { post(a, say, "Up to date"); return; }
                if (!a.getPackageManager().canRequestPackageInstalls()) {
                    waiting = true;
                    post(a, say, "Version " + v.getString("versionName") + " is ready. Allow this app to install updates, then come back.");
                    a.runOnUiThread(() -> a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName()))));
                    return;
                }
                post(a, say, "Downloading version " + v.getString("versionName"));
                byte[] apk = bytes(open(BASE + "master-book.apk"));
                StringBuilder h = new StringBuilder();
                for (byte b : MessageDigest.getInstance("SHA-256").digest(apk)) h.append(String.format("%02x", b));
                if (!h.toString().equals(v.getString("sha256"))) { post(a, say, "The update didn't download properly. It will try again next time."); return; }
                install(a, apk);
                post(a, say, "Installing version " + v.getString("versionName"));
            } catch (FileNotFoundException e) {
                post(a, say, "No update posted yet");
            } catch (Exception e) {
                post(a, say, "Couldn't check for updates: " + e.getClass().getSimpleName());
            } finally { busy = false; }
        }).start();
    }

    private static void post(Activity a, Consumer<String> say, String s) { a.runOnUiThread(() -> say.accept(s)); }

    private static InputStream open(String u) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setUseCaches(false);
        if (c.getResponseCode() == 404) throw new FileNotFoundException(u);
        if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
        return c.getInputStream();
    }

    private static byte[] bytes(InputStream in) throws IOException {
        try (in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    private static void install(Activity a, byte[] apk) throws IOException {
        PackageInstaller pi = a.getPackageManager().getPackageInstaller();
        var p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(a.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        try (PackageInstaller.Session s = pi.openSession(pi.createSession(p))) {
            try (OutputStream o = s.openWrite("app", 0, apk.length)) { o.write(apk); s.fsync(o); }
            int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(a, 7, new Intent(a, UpdateReceiver.class), f).getIntentSender());
        }
    }
}
