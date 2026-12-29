package com.hometv.shell;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Launcher and remote helper settings: tiles, colour, sounds, cursor. Stored on the TV only. */
final class Prefs {

    private final SharedPreferences sp;

    /**
     * The greeting as two lines for the swarm: {"Welcome home,", name}, or a generic
     * {"Welcome", "home"} when res/values/strings.xml leaves owner_name empty.
     */
    static String[] greeting(Context c) {
        String name = c.getString(R.string.owner_name).trim();
        return name.isEmpty() ? new String[] {c.getString(R.string.greeting_hello), c.getString(R.string.greeting_home)}
                : new String[] {c.getString(R.string.greeting_named), name};
    }

    Prefs(Context c) {
        sp = c.getSharedPreferences("home", Context.MODE_PRIVATE);
    }

    int lastWelcomeBoot() { return sp.getInt("welcome_boot", -1); }

    void rememberWelcomeBoot(int boot) {
        sp.edit().putInt("welcome_boot", boot).apply();
    }

    /** Home screen tiles in display order. */
    List<String> favs() {
        List<String> out = new ArrayList<>();
        for (String p : sp.getString("favs", "").split("\n")) {
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    void setFavs(List<String> favs) {
        sp.edit().putString("favs", TextUtils.join("\n", favs)).apply();
    }

    /** Apps the launcher has already auto-pinned to the home screen once. */
    Set<String> seeded() {
        return new HashSet<>(sp.getStringSet("seeded", Collections.<String>emptySet()));
    }

    void setSeeded(Set<String> seeded) {
        sp.edit().putStringSet("seeded", new HashSet<>(seeded)).apply();
    }

    /** Free memory before launching apps: true/false if set manually, null to decide by RAM size. */
    Boolean cleaner() {
        return sp.contains("cleaner") ? sp.getBoolean("cleaner", false) : null;
    }

    void setCleaner(boolean on) {
        sp.edit().putBoolean("cleaner", on).apply();
    }

    /** Whether to intercept the stock home screen (fallback way to claim the Home key). */
    boolean guard() {
        return sp.getBoolean("guard", false);
    }

    void setGuard(boolean on) {
        sp.edit().putBoolean("guard", on).apply();
    }

    String videoApp() {
        return sp.getString("video_app", "");
    }

    void setVideoApp(String pkg) {
        sp.edit().putString("video_app", pkg).apply();
    }

    boolean cursorEnabled() {
        return sp.getBoolean("cursor_enabled", true);
    }

    void setCursorEnabled(boolean on) {
        sp.edit().putBoolean("cursor_enabled", on).apply();
    }

    /** Apps for which the user explicitly enabled the pointer. */
    Set<String> pointerOn() {
        return new HashSet<>(sp.getStringSet("pointer_on", Collections.<String>emptySet()));
    }

    /** Apps for which the user explicitly disabled the pointer. */
    Set<String> pointerOff() {
        return new HashSet<>(sp.getStringSet("pointer_off", Collections.<String>emptySet()));
    }

    /** Apps the user hid from «Все приложения» (All apps) without uninstalling them. */
    Set<String> hidden() {
        return new HashSet<>(sp.getStringSet("hidden", Collections.<String>emptySet()));
    }

    void setHidden(String pkg, boolean on) {
        Set<String> all = hidden();
        if (on) all.add(pkg);
        else all.remove(pkg);
        sp.edit().putStringSet("hidden", all).apply();
    }

    /** UI sounds: 0 off, 1 quiet, 2 normal. */
    int sounds() {
        return sp.getInt("sounds", 1);
    }

    void setSounds(int level) {
        sp.edit().putInt("sounds", level).apply();
    }

    /** Minutes without remote input before showing the clock screensaver; 0 means never. */
    int rest() {
        return sp.getInt("rest", 3);
    }

    void setRest(int minutes) {
        sp.edit().putInt("rest", minutes).apply();
    }

    /** Glow, shine and smooth motion: true/false if set manually, null to decide by benchmark. */
    Boolean effects() {
        return sp.contains("effects") ? sp.getBoolean("effects", true) : null;
    }

    void setEffects(Boolean on) {
        if (on == null) sp.edit().remove("effects").remove("too_slow").apply();
        else sp.edit().putBoolean("effects", on).apply();
    }

    /** The benchmark showed the TV can't keep up with rendering effects. */
    boolean tooSlow() {
        return sp.getBoolean("too_slow", false);
    }

    void setTooSlow(boolean slow) {
        sp.edit().putBoolean("too_slow", slow).apply();
    }

    void setPointer(String pkg, boolean on) {
        Set<String> yes = pointerOn(), no = pointerOff();
        if (on) {
            yes.add(pkg);
            no.remove(pkg);
        } else {
            no.add(pkg);
            yes.remove(pkg);
        }
        sp.edit().putStringSet("pointer_on", yes).putStringSet("pointer_off", no).apply();
    }

    /** Whether to highlight the button under the cursor (iPad-style hover). */
    boolean hover() {
        return sp.getBoolean("hover", true);
    }

    void setHover(boolean on) {
        sp.edit().putBoolean("hover", on).apply();
    }
}
