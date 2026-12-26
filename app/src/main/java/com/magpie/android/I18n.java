package com.magpie.android;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-app language + English lookup for legacy hard-coded UI copy.
 *
 * <p>Long-term the app's copy lives in {@code strings.xml} / {@code values-en}.
 * Until every legacy Java literal is migrated, this class resolves those
 * literals through the generated {@link I18nCatalog} (key = Chinese runtime
 * text, value = R.string.i18n_*) and a small phrase table for strings that
 * were assembled with {@code +}/{@code append}. The translation text itself
 * is still stored in Android string resources.
 *
 * <p>Chinese mode (default / system-Chinese) is a no-op and does not even load
 * the catalog.
 */
final class I18n {

    private static volatile Context appContext;
    private static volatile boolean english;
    private static volatile Context englishContext;
    private static volatile boolean initialised;

    private static volatile Map<String, Integer> index;
    private static volatile Map<Character, List<Phrase>> phrases;
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private static final class Phrase {
        final String zh;
        final String en;

        Phrase(String zh, String en) {
            this.zh = zh;
            this.en = en;
        }
    }

    private I18n() {
    }

    /** Called once from {@link App#onCreate()}. */
    static synchronized void init(Context ctx) {
        if (ctx != null) {
            appContext = ctx.getApplicationContext();
        }
        refresh(appContext);
    }

    /** Re-reads the preference (and system locale when in follow-system mode). */
    static synchronized void refresh(Context ctx) {
        if (appContext == null && ctx != null) {
            appContext = ctx.getApplicationContext();
        }
        if (appContext == null && ctx != null) {
            appContext = ctx;
        }
        int mode = appContext == null ? Prefs.LANG_SYSTEM : Prefs.languageMode(appContext);
        boolean en;
        if (mode == Prefs.LANG_EN) {
            en = true;
        } else if (mode == Prefs.LANG_ZH) {
            en = false;
        } else {
            Locale sys = null;
            try {
                sys = Resources.getSystem().getConfiguration().getLocales().get(0);
            } catch (Throwable ignored) {
            }
            en = sys != null && !"zh".equals(sys.getLanguage());
        }
        if (en != english) {
            english = en;
            englishContext = null;
            CACHE.clear();
        }
        initialised = true;
    }

    static boolean isEnglish() {
        return english;
    }

    static String langCode() {
        return english ? "en" : "zh";
    }

    /** Java locale for dates/numbers that follow the selected app language. */
    static Locale javaLocale() {
        return english ? Locale.ENGLISH : Locale.SIMPLIFIED_CHINESE;
    }

    /** Format a y-m-d triple for the selected UI language. */
    static String date(String y, String m, String d) {
        return english ? y + "-" + m + "-" + d : y + "年" + m + "月" + d + "日";
    }

    /**
     * Returns a context whose Resources resolve the currently selected app
     * language. Used by Activities/Services in {@code attachBaseContext} and
     * wherever a background component needs {@code getString(R.string)}.
     */
    static Context wrap(Context base) {
        if (base == null) {
            return null;
        }
        if (!initialised) {
            init(base);
        }
        Locale loc = english ? Locale.ENGLISH : Locale.SIMPLIFIED_CHINESE;
        try {
            Configuration cfg = new Configuration(base.getResources().getConfiguration());
            cfg.setLocale(loc);
            if (Build.VERSION.SDK_INT >= 24) {
                cfg.setLocales(new LocaleList(loc));
            }
            return base.createConfigurationContext(cfg);
        } catch (Throwable ignored) {
            return base;
        }
    }

    private static Context englishContext() {
        Context c = englishContext;
        if (c == null) {
            Context a = appContext;
            if (a == null) {
                return null;
            }
            c = wrap(a);
            englishContext = c;
        }
        return c;
    }

    private static Map<String, Integer> index() {
        Map<String, Integer> m = index;
        if (m == null) {
            synchronized (I18n.class) {
                m = index;
                if (m == null) {
                    HashMap<String, Integer> tmp = new HashMap<>(8192);
                    I18nCatalog.fill(tmp);
                    m = tmp;
                    index = m;
                }
            }
        }
        return m;
    }

    private static Map<Character, List<Phrase>> phrases() {
        Map<Character, List<Phrase>> m = phrases;
        if (m == null) {
            synchronized (I18n.class) {
                m = phrases;
                if (m == null) {
                    HashMap<String, String> tmp = new HashMap<>(2048);
                    I18nCatalog.fillPhrases(tmp);
                    HashMap<Character, List<Phrase>> built = new HashMap<>();
                    for (Map.Entry<String, String> e : tmp.entrySet()) {
                        String zh = e.getKey();
                        if (zh == null || zh.isEmpty()) {
                            continue;
                        }
                        built.computeIfAbsent(zh.charAt(0), k -> new ArrayList<>())
                                .add(new Phrase(zh, e.getValue()));
                    }
                    for (List<Phrase> list : built.values()) {
                        list.sort((a, b) -> b.zh.length() - a.zh.length());
                    }
                    m = built;
                    phrases = m;
                }
            }
        }
        return m;
    }

    private static boolean hasHan(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4e00 && c <= 0x9fff) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAsciiWordChar(char c) {
        return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    /** Translate a legacy hard-coded UI string. No-op in Chinese mode. */
    static String t(CharSequence s) {
        if (s == null) {
            return null;
        }
        if (!english) {
            return s.toString();
        }
        String z = s.toString();
        if (z.isEmpty() || !hasHan(z)) {
            return z;
        }
        String hit = CACHE.get(z);
        if (hit != null) {
            return hit;
        }
        String out = z;
        Integer id = index().get(z);
        if (id != null) {
            Context c = englishContext();
            if (c != null) {
                try {
                    out = c.getResources().getString(id);
                } catch (Throwable ignored) {
                }
            }
        } else {
            out = translatePhrases(z);
        }
        if (!out.equals(z) && CACHE.size() < 16384) {
            CACHE.put(z, out);
        }
        return out;
    }

    /**
     * Fallback for strings built with {@code +} / {@code append}: translates
     * the known Chinese fragments (longest match first). This keeps e.g.
     * {@code "已用 " + n + "%"} readable without rewriting every concatenation.
     */
    private static String translatePhrases(String z) {
        Map<Character, List<Phrase>> table = phrases();
        if (table.isEmpty()) {
            return z;
        }
        StringBuilder out = null;
        int i = 0;
        int n = z.length();
        while (i < n) {
            char c = z.charAt(i);
            List<Phrase> cands = table.get(c);
            int matched = 0;
            String replacement = null;
            if (cands != null) {
                for (Phrase p : cands) {
                    if (z.startsWith(p.zh, i)) {
                        matched = p.zh.length();
                        replacement = p.en;
                        break;
                    }
                }
            }
            if (matched > 0) {
                if (out == null) {
                    out = new StringBuilder(n + 16);
                    out.append(z, 0, i);
                }
                // "3个模型" -> "3 models": an English fragment that starts with a
                // letter after a number/ASCII word gets a separating space. Do not
                // do this when the raw fragment itself starts with ASCII (e.g. "5h20m 后").
                if (i > 0 && !isAsciiWordChar(z.charAt(i))
                        && isAsciiWordChar(out.charAt(out.length() - 1))
                        && replacement != null && !replacement.isEmpty()
                        && isAsciiWordChar(replacement.charAt(0))) {
                    out.append(' ');
                }
                out.append(replacement);
                i += matched;
            } else {
                if (out != null) {
                    out.append(c);
                }
                i++;
            }
        }
        return out == null ? z : out.toString();
    }

    /** {@code String.format} with the format template translated first. */
    static String format(String fmt, Object... args) {
        return String.format(t(fmt), args);
    }

    static String format(Locale locale, String fmt, Object... args) {
        return String.format(locale, t(fmt), args);
    }

    /** Drop-in replacement for {@code Toast.makeText(ctx, text, duration)}. */
    static Toast toast(Context ctx, CharSequence msg, int duration) {
        return Toast.makeText(ctx, t(msg), duration);
    }

    static Toast toast(Context ctx, int resId, int duration) {
        Context c = wrap(ctx);
        String s;
        try {
            s = c.getResources().getString(resId);
        } catch (Throwable ignored) {
            s = "";
        }
        return Toast.makeText(ctx, s, duration);
    }

    /** Resource lookup using the current app language (for non-Activity contexts). */
    static String s(int resId) {
        Context c = wrap(appContext);
        try {
            return c == null ? "" : c.getResources().getString(resId);
        } catch (Throwable ignored) {
            return "";
        }
    }

    static String s(int resId, Object... args) {
        Context c = wrap(appContext);
        try {
            return c == null ? "" : c.getResources().getString(resId, args);
        } catch (Throwable ignored) {
            return "";
        }
    }
}
