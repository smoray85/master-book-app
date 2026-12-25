package com.smoray.masterbook;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import java.io.*;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Updates to the installed part of the app. These are rare and wait for a press on Install. */
final class Updater {
    static final String BASE = "https://github.com/smoray85/master-book-app/releases/latest/download/";
    private static volatile boolean busy;

    /** The name of a newer version, or an empty string. Runs off the main thread. */
    static String newer() {
        try {
            JSONObject v = new JSONObject(new String(Screens.get(BASE + "version.json"), "UTF-8"));
            return v.getInt("versionCode") > BuildConfig.VERSION_CODE ? v.getString("versionName") : "";
        } catch (Exception e) { return ""; }
    }

    static void install(Activity a, Consumer<String> say) {
        if (busy) return;
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            say.accept("Allow this app to install updates, then come back and press Install again.");
            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName())));
            return;
        }
        busy = true;
        say.accept("Downloading the update");
        new Thread(() -> {
            String done;
            try {
                JSONObject v = new JSONObject(new String(Screens.get(BASE + "version.json"), "UTF-8"));
                byte[] apk = Screens.get(BASE + "master-book.apk");
                if (!Screens.hash(apk).equals(v.getString("sha256"))) done = "The update didn't download properly. Try again.";
                else { hand(a, apk); done = "Installing the update"; }
            } catch (Exception e) { done = "The update couldn't be downloaded. Check your connection and try again."; }
            finally { busy = false; }
            String d = done;
            a.runOnUiThread(() -> say.accept(d));
        }).start();
    }

    private static void hand(Activity a, byte[] apk) throws IOException {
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
