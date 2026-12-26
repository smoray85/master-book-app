package com.smoray.masterbook;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

/** Books, places, notes and the diary. Everything here stays on this phone. */
final class Store {
    private static Store one;
    static synchronized Store get(Context c) { if (one == null) one = new Store(c.getApplicationContext()); return one; }

    private final File books, notesFile;
    final SharedPreferences prefs;
    private JSONArray notes;
    private JSONObject open;

    private Store(Context c) {
        books = new File(c.getFilesDir(), "books");
        books.mkdirs();
        notesFile = new File(c.getFilesDir(), "notes.json");
        prefs = c.getSharedPreferences("app", 0);
        try { notes = notesFile.exists() ? new JSONArray(read(notesFile)) : new JSONArray(); } catch (Exception e) { notes = new JSONArray(); }
        if (!prefs.getBoolean("seeded", false)) {
            try { importBook(read(c.getAssets().open("test-story.json"))); prefs.edit().putBoolean("seeded", true).apply(); } catch (Exception ignored) { }
        }
    }

    static String read(InputStream in) throws IOException {
        try (in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) { o.write(b, 0, n); if (o.size() > 24_000_000) throw new IOException("too big"); }
            return new String(o.toByteArray(), StandardCharsets.UTF_8);
        }
    }
    static String read(File f) throws IOException { return read(new FileInputStream(f)); }

    /** Written beside the old file and then swapped, so a crash can't leave half a file. */
    static void write(File f, String s) throws IOException {
        File t = new File(f.getPath() + ".new");
        try (FileOutputStream o = new FileOutputStream(t)) { o.write(s.getBytes(StandardCharsets.UTF_8)); o.getFD().sync(); }
        Files.move(t.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static String safe(String id) { return id.replaceAll("[^A-Za-z0-9_-]", "_"); }
    private File file(String id) { return new File(books, safe(id) + ".json"); }

    /* ---- books ---- */

    static final String UPDATE = "MASTER BOOK UPDATE";
    /** A whole book copied from the book app: the marker above, then the book file, zipped and written as base64. */
    static String unpack(String clip) throws IOException {
        return read(new java.util.zip.GZIPInputStream(new ByteArrayInputStream(java.util.Base64.getMimeDecoder().decode(clip.substring(UPDATE.length()).trim()))));
    }

    synchronized String importBook(String text) throws Exception {
        JSONObject in = new JSONObject(text);
        if (!"master-book".equals(in.optString("format"))) throw new JSONException("not a Master Book file");
        JSONArray from = in.getJSONArray("chapters"), to = new JSONArray();
        for (int i = 0; i < from.length(); i++) {
            JSONObject c = from.getJSONObject(i);
            JSONArray ps = new JSONArray();
            int words = 0;
            for (String p : c.getString("text").split("\\n\\s*\\n")) {
                p = p.trim();
                if (p.isEmpty()) continue;
                ps.put(p);
                words += p.split("\\s+").length;
            }
            if (ps.length() > 0) to.put(new JSONObject().put("id", c.getString("id")).put("title", c.optString("title")).put("n", c.optInt("n", i + 1)).put("words", words).put("paras", ps));
        }
        if (to.length() == 0) throw new JSONException("no chapters");
        String id = safe(in.getString("id"));
        JSONObject b = new JSONObject().put("id", id).put("title", in.optString("title", "Untitled book")).put("series", in.optString("series"))
                .put("color", in.optInt("color")).put("at", System.currentTimeMillis()).put("chapters", to);
        write(file(id), b.toString());
        open = null;
        // Hand edits that haven't been sent yet aren't in the new copy, so put them back in.
        for (int i = 0; i < notes.length(); i++) {
            JSONObject n = notes.optJSONObject(i);
            if (n != null && id.equals(n.optString("book")) && "edit".equals(n.optString("kind")) && !n.optBoolean("sent")) swap(id, n.optString("chapter"), n.optInt("p"), n.optString("quote"), n.optString("text"));
        }
        return id;
    }

    synchronized JSONObject book(String id) {
        try {
            if (open == null || !open.getString("id").equals(id)) open = new JSONObject(read(file(id)));
            return open;
        } catch (Exception e) { return null; }
    }

    synchronized JSONArray library() {
        JSONArray out = new JSONArray();
        File[] fs = books.listFiles((d, n) -> n.endsWith(".json"));
        if (fs == null) return out;
        for (File f : fs) try {
            JSONObject b = new JSONObject(read(f)), o = new JSONObject();
            JSONArray cs = b.getJSONArray("chapters"), l = new JSONArray();
            for (int i = 0; i < cs.length(); i++) {
                JSONObject c = cs.getJSONObject(i);
                l.put(new JSONObject().put("id", c.getString("id")).put("title", c.getString("title")).put("n", c.getInt("n")).put("words", c.getInt("words"))
                        .put("size", c.getJSONArray("paras").length()).put("p", spot(b.getString("id"), c.getString("id"))));
            }
            out.put(o.put("id", b.getString("id")).put("title", b.getString("title")).put("series", b.optString("series")).put("color", b.optInt("color"))
                    .put("at", b.getLong("at")).put("last", prefs.getString("last:" + b.getString("id"), "")).put("lastAt", prefs.getLong("lastAt:" + b.getString("id"), 0)).put("chapters", l));
        } catch (Exception ignored) { }
        return out;
    }

    private static List<String> split(String t) {
        List<String> o = new ArrayList<>();
        for (String p : t.split("\\n\\s*\\n")) if (!p.trim().isEmpty()) o.add(p.trim());
        return o;
    }

    /** Swaps one passage for another in the copy on this phone. Gives back where it was, or -1 if it isn't there. */
    private int swap(String book, String chapter, int near, String from, String to) {
        try {
            JSONObject b = book(book);
            JSONArray cs = b.getJSONArray("chapters");
            List<String> old = split(from), now = split(to);
            for (int i = 0; i < cs.length(); i++) {
                JSONObject c = cs.getJSONObject(i);
                if (!c.getString("id").equals(chapter)) continue;
                JSONArray ps = c.getJSONArray("paras");
                int at = -1;
                for (int k = 0; k + old.size() <= ps.length() && !old.isEmpty(); k++) {
                    boolean same = true;
                    for (int j = 0; j < old.size() && same; j++) same = ps.getString(k + j).equals(old.get(j));
                    if (same && (at < 0 || Math.abs(k - near) < Math.abs(at - near))) at = k;
                }
                if (old.isEmpty()) at = Math.max(0, Math.min(ps.length(), near));
                if (at < 0 || ps.length() - old.size() + now.size() < 1) return -1;
                JSONArray out = new JSONArray();
                int words = 0;
                for (int k = 0; k < at; k++) out.put(ps.getString(k));
                for (String s : now) out.put(s);
                for (int k = at + old.size(); k < ps.length(); k++) out.put(ps.getString(k));
                for (int k = 0; k < out.length(); k++) words += out.getString(k).split("\\s+").length;
                c.put("paras", out).put("words", words);
                write(file(book), b.toString());
                return at;
            }
        } catch (Exception e) { open = null; log("An edit couldn't be saved: " + e.getMessage()); }
        return -1;
    }

    /** An edit typed by hand. The phone's copy changes now, and the edit waits to be sent to the book app. */
    synchronized int addEdit(String book, String chapter, int p, String from, String to) {
        int at = swap(book, chapter, p, from, to);
        if (at < 0) return -1;
        try {
            for (int i = 0; i < notes.length(); i++) {
                JSONObject n = notes.getJSONObject(i);
                // Editing the same passage again before sending: keep it as one change from the original.
                if ("edit".equals(n.optString("kind")) && !n.optBoolean("sent") && n.getString("book").equals(book) && n.getString("chapter").equals(chapter) && String.join("\n\n", split(n.getString("text"))).equals(String.join("\n\n", split(from))) && !split(from).isEmpty()) {
                    n.put("text", to).put("at", System.currentTimeMillis());
                    save();
                    return at;
                }
            }
            notes.put(new JSONObject().put("id", Long.toString(System.currentTimeMillis(), 36) + Integer.toString(new Random().nextInt(1296), 36)).put("kind", "edit")
                    .put("book", book).put("chapter", chapter).put("p", at).put("quote", from).put("text", to).put("at", System.currentTimeMillis()).put("sent", false));
            save();
        } catch (JSONException ignored) { }
        return at;
    }

    /** Puts the original words back and forgets the edit. */
    synchronized boolean undoEdit(String id) {
        for (int i = 0; i < notes.length(); i++) {
            JSONObject n = notes.optJSONObject(i);
            if (n == null || !id.equals(n.optString("id"))) continue;
            if (swap(n.optString("book"), n.optString("chapter"), n.optInt("p"), n.optString("text"), n.optString("quote")) < 0) return false;
            deleteNote(id);
            return true;
        }
        return false;
    }

    synchronized void removeBook(String id) {
        file(id).delete();
        open = null;
        SharedPreferences.Editor e = prefs.edit();
        for (String k : prefs.getAll().keySet()) if (k.startsWith("spot:" + id + ":") || k.equals("last:" + id) || k.equals("lastAt:" + id)) e.remove(k);
        e.apply();
    }

    int spot(String book, String chapter) { return prefs.getInt("spot:" + book + ":" + chapter, 0); }
    void spot(String book, String chapter, int p) {
        prefs.edit().putInt("spot:" + book + ":" + chapter, p).putString("last:" + book, chapter).putLong("lastAt:" + book, System.currentTimeMillis()).putString("lastBook", book).apply();
    }

    /* ---- notes ---- */

    synchronized JSONArray notes() { return notes; }
    synchronized String notesText() { return notes.toString(); }

    synchronized void addNote(String book, String chapter, int p, String quote, String text) {
        try {
            notes.put(new JSONObject().put("id", Long.toString(System.currentTimeMillis(), 36) + Integer.toString(new Random().nextInt(1296), 36))
                    .put("book", book).put("chapter", chapter).put("p", p).put("quote", quote).put("text", text).put("at", System.currentTimeMillis()).put("sent", false));
            save();
        } catch (JSONException ignored) { }
    }

    synchronized void editNote(String id, String text) {
        try { for (int i = 0; i < notes.length(); i++) if (notes.getJSONObject(i).getString("id").equals(id)) notes.getJSONObject(i).put("text", text).put("sent", false); } catch (JSONException ignored) { }
        save();
    }

    synchronized void sentNotes(String ids, boolean sent) {
        try {
            Set<String> s = new HashSet<>();
            JSONArray a = new JSONArray(ids);
            for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
            for (int i = 0; i < notes.length(); i++) if (s.contains(notes.getJSONObject(i).getString("id"))) notes.getJSONObject(i).put("sent", sent);
        } catch (JSONException ignored) { }
        save();
    }

    synchronized void deleteNote(String id) {
        JSONArray k = new JSONArray();
        for (int i = 0; i < notes.length(); i++) { JSONObject n = notes.optJSONObject(i); if (n != null && !id.equals(n.optString("id"))) k.put(n); }
        notes = k;
        save();
    }

    private void save() { try { write(notesFile, notes.toString()); } catch (IOException e) { log("A note couldn't be saved: " + e.getMessage()); } }

    /* ---- diary, for finding out what happened on a locked phone ---- */

    synchronized void log(String line) {
        String s = new SimpleDateFormat("h:mm:ss a", Locale.US).format(new Date()) + "  " + line + "\n" + prefs.getString("log", "");
        prefs.edit().putString("log", s.length() > 12000 ? s.substring(0, 12000) : s).apply();
    }
}
