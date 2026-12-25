package com.smoray.masterbook;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int INK = 0xFF231331, RED = 0xFFD92C20;
    private TextView update, state, log;
    private Button play, mark;
    private float d;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        d = getResources().getDisplayMetrics().density;
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        int g = px(18);
        v.setPadding(g, g, g, g);

        text(v, "Master Book", 32, true);
        update = text(v, "Version " + BuildConfig.VERSION_NAME, 14, false);
        text(v, "Test version. Connect your earbuds and press Play, then turn the screen off. Short press: pause or play. Double tap or long press: wait for the beep, then say a note. It reads your note back to you.", 16, false);
        play = button(v, "Play", RED, Color.WHITE, 76, x -> send(ReaderService.TOGGLE));
        mark = button(v, "Marker", INK, Color.WHITE, 64, x -> send(ReaderService.MARK));

        CheckBox mic = new CheckBox(this);
        mic.setText("Use the earbud microphone");
        mic.setTextSize(16);
        mic.setTextColor(INK);
        mic.setMinHeight(px(48));
        SharedPreferences p = getSharedPreferences("app", 0);
        mic.setChecked(p.getBoolean("earbud", false));
        mic.setOnCheckedChangeListener((x, on) -> p.edit().putBoolean("earbud", on).apply());
        if (Build.VERSION.SDK_INT >= 31) v.addView(mic);

        CheckBox tap = new CheckBox(this);
        tap.setText("A short press also listens for a note");
        tap.setTextSize(16);
        tap.setTextColor(INK);
        tap.setMinHeight(px(48));
        tap.setChecked(p.getBoolean("tapnote", false));
        tap.setOnCheckedChangeListener((x, on) -> p.edit().putBoolean("tapnote", on).apply());
        v.addView(tap);

        state = text(v, "", 16, true);
        text(v, "What happened", 20, true);
        log = text(v, "", 15, false);
        log.setTextIsSelectable(true);
        button(v, "Copy results", Color.WHITE, INK, 52, x -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Results", about() + "\n" + Log.all(this)));
            Toast.makeText(this, "Copied. Paste it to Claude.", Toast.LENGTH_SHORT).show();
        });
        button(v, "Clear results", Color.WHITE, INK, 52, x -> { Log.clear(this); paint(); });

        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.addView(v);
        s.setOnApplyWindowInsetsListener((x, i) -> {
            x.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(), i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        setContentView(s);

        List<String> ask = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) ask.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) ask.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), 1);
    }

    @Override protected void onStart() {
        super.onStart();
        ReaderService.onChange = this::paint;
        paint();
        // Never swap the app out from under a reading.
        if (ReaderService.live == null || !(ReaderService.live.playing() || ReaderService.live.hearing()))
            Updater.check(this, s -> update.setText("Version " + BuildConfig.VERSION_NAME + ". " + s));
    }

    @Override protected void onStop() { ReaderService.onChange = null; super.onStop(); }

    private void send(String a) { startForegroundService(new Intent(this, ReaderService.class).setAction(a)); }

    private void paint() {
        ReaderService r = ReaderService.live;
        boolean on = r != null && r.playing(), ear = r != null && r.hearing();
        play.setText(on ? "Pause" : "Play");
        mark.setText(ear ? "Done talking" : "Marker");
        state.setText(ear ? "Listening. Say your note." : on ? "Reading paragraph " + (r.position() + 1) : "Not reading");
        String t = Log.all(this);
        log.setText(t.isEmpty() ? "Nothing yet." : t);
    }

    private String about() { return Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + ", app " + BuildConfig.VERSION_NAME; }

    private int px(int n) { return Math.round(n * d); }

    private TextView text(LinearLayout to, String s, int size, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(INK);
        if (bold) t.setTypeface(size > 18 ? Typeface.SERIF : Typeface.DEFAULT, Typeface.BOLD);
        t.setPadding(0, px(5), 0, px(5));
        to.addView(t);
        return t;
    }

    private Button button(LinearLayout to, String s, int back, int ink, int height, View.OnClickListener f) {
        Button x = new Button(this);
        x.setText(s);
        x.setAllCaps(false);
        x.setTextSize(height > 60 ? 20 : 16);
        x.setTextColor(ink);
        GradientDrawable g = new GradientDrawable();
        g.setColor(back);
        g.setCornerRadius(px(12));
        x.setBackground(g);
        x.setOnClickListener(f);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, px(height));
        p.topMargin = px(10);
        to.addView(x, p);
        return x;
    }
}
