package com.smoray.masterbook;

import org.json.JSONObject;

/** What headphones can send, and what each press does. Nothing here depends on the brand. */
final class Keys {
    private Keys() { }

    /** The kind of press behind an Android key code, or null when it isn't one for a player. */
    static String signal(int code) {
        switch (code) {
            case 79: case 85: case 126: case 127: return "tap"; // headset hook, play/pause, play, pause
            case 87: return "next";
            case 88: return "prev";
            case 90: case 272: case 274: return "ff";
            case 89: case 273: case 275: return "rew";
            case 86: return "stop";
            case 130: return "rec";
            default: return null;
        }
    }

    /** mark, toggle, back, next or none. Anything not set up by hand has a sensible default. */
    static String action(String signal, String chosen, boolean eitherSide) {
        try {
            String a = new JSONObject(chosen).optString(signal);
            if (a.matches("mark|toggle|back|next|none")) return a;
        } catch (Exception ignored) { }
        if (signal.equals("tap") || signal.equals("stop")) return "toggle";
        return signal.equals("prev") && !eitherSide ? "back" : "mark";
    }
}
