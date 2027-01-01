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
 * Per-app language + lookup for legacy hard-coded UI copy.
 *
 * <p>Long-term the app's copy lives in {@code strings.xml} / {@code values-en/ru/ko}.
 * Until every legacy Java literal is migrated, this class resolves those
 * literals through the generated {@link I18nCatalog} (key = Chinese runtime
 * text, value = R.string.i18n_*) and a phrase table for strings that
 * were assembled with {@code +}/{@code append}. The translation text itself
 * is stored in Android string resources (values / values-en / values-ru /
 * values-ko), so the same R.string id resolves to the current language.
 *
 * <p>Chinese mode (default / system-Chinese) is a no-op and does not even load
 * the catalog.
 */
final class I18n {

    private static volatile Context appContext;
    /** Current UI language code: "zh", "en", "ru" or "ko". */
    private static volatile String lang = "zh";
    private static volatile Context localizedContext;
    private static volatile boolean initialised;

    private static volatile Map<String, Integer> index;
    private static volatile Map<Character, List<Phrase>> phrases;
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private static final class Phrase {
        final String zh;
        final String text;

        Phrase(String zh, String text) {
            this.zh = zh;
            this.text = text;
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
        String next;
        if (mode == Prefs.LANG_EN) {
            next = "en";
        } else if (mode == Prefs.LANG_RU) {
            next = "ru";
        } else if (mode == Prefs.LANG_KO) {
            next = "ko";
        } else if (mode == Prefs.LANG_ZH) {
            next = "zh";
        } else {
            Locale sys = null;
            try {
                sys = Resources.getSystem().getConfiguration().getLocales().get(0);
            } catch (Throwable ignored) {
            }
            String l = sys == null ? "zh" : sys.getLanguage();
            if ("zh".equals(l)) {
                next = "zh";
            } else if ("ru".equals(l)) {
                next = "ru";
            } else if ("ko".equals(l)) {
                next = "ko";
            } else {
                next = "en";
            }
        }
        if (!next.equals(lang)) {
            lang = next;
            localizedContext = null;
            phrases = null;
            CACHE.clear();
        }
        initialised = true;
    }

    /** UI language is not Chinese (used by callers that fall back to English). */
    static boolean isEnglish() {
        return !"zh".equals(lang);
    }

    /** Current UI language is Russian (layout adapts for longer Cyrillic copy). */
    static boolean isRussian() {
        return "ru".equals(lang);
    }

    /** Resolve a legacy Chinese/English literal without falling back to Chinese in ru/ko. */
    static String alt(String zh, String en) {
        if ("zh".equals(lang)) {
            return zh == null ? "" : zh;
        }
        if ("en".equals(lang)) {
            return en == null ? "" : en;
        }
        String translated = t(zh == null ? "" : zh);
        return translated == null || translated.equals(zh) ? (en == null ? "" : en) : translated;
    }

    static String langCode() {
        return lang;
    }

    private static Locale locale() {
        switch (lang) {
            case "ru":
                return new Locale("ru", "RU");
            case "ko":
                return Locale.KOREAN;
            case "zh":
                return Locale.SIMPLIFIED_CHINESE;
            default:
                return Locale.ENGLISH;
        }
    }

    /** Java locale for dates/numbers that follow the selected app language. */
    static Locale javaLocale() {
        return locale();
    }

    /** Format a y-m-d triple for the selected UI language. */
    static String date(String y, String m, String d) {
        return "zh".equals(lang) ? y + "年" + m + "月" + d + "日" : y + "-" + m + "-" + d;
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
        Locale loc = locale();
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

    private static Context localizedContext() {
        Context c = localizedContext;
        if (c == null) {
            Context a = appContext;
            if (a == null) {
                return null;
            }
            c = wrap(a);
            localizedContext = c;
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
                    I18nCatalog.fillPhrases(tmp, lang);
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

    private static boolean isHan(char c) {
        return c >= 0x4e00 && c <= 0x9fff;
    }

    private static boolean hasHan(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (isHan(s.charAt(i))) {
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
        if ("zh".equals(lang)) {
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
            Context c = localizedContext();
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
                    if (!z.startsWith(p.zh, i)) {
                        continue;
                    }
                    // 数字开头的量词/时间短语只能从完整数字的开头匹配。
                    // 否则「10 次调用未计价」会从个位 0 命中「0 次」，
                    // 「11 天前」会从末位 1 命中「1 天前」。
                    char p0 = p.zh.charAt(0);
                    if (p0 >= '0' && p0 <= '9' && i > 0
                            && z.charAt(i - 1) >= '0' && z.charAt(i - 1) <= '9') {
                        continue;
                    }
                    // 单字中文词（是/否/关/开…）只有独立成词时才替换：
                    // 否则会钻进「是否」「开启」这类词中间，翻出 “yes否” 这种残句。
                    if (p.zh.length() == 1 && isHan(p.zh.charAt(0))) {
                        boolean leftHan = i > 0 && isHan(z.charAt(i - 1));
                        boolean rightHan = i + 1 < n && isHan(z.charAt(i + 1));
                        if (leftHan || rightHan) {
                            continue;
                        }
                    }
                    matched = p.zh.length();
                    replacement = p.text;
                    break;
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
