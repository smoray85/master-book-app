package com.smoray.masterbook;

import android.content.Context;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** A short on-screen diary of what happened, so results from a locked phone can be read later. */
final class Log {
    static void add(Context c, String line) {
        var p = c.getSharedPreferences("log", 0);
        String s = new SimpleDateFormat("h:mm:ss a", Locale.US).format(new Date()) + "  " + line + "\n" + p.getString("t", "");
        p.edit().putString("t", s.length() > 12000 ? s.substring(0, 12000) : s).apply();
    }
    static String all(Context c) { return c.getSharedPreferences("log", 0).getString("t", ""); }
    static void clear(Context c) { c.getSharedPreferences("log", 0).edit().clear().apply(); }
}
