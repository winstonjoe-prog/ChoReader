package com.momobook.inkread;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Full offline 2-stage OpenCC (s2twp: Simplified -> Taiwan Traditional with Taiwan phrases)
 * engine backed by Apache 2.0 OpenCC official dictionaries (~50,000+ phrases + ~4,000 chars).
 * Uses per-first-char max-length index arrays so ASCII & non-phrase characters take O(1) with zero allocations.
 */
public final class S2TConverter {

    private static volatile boolean loaded = false;

    // Stage 1: STPhrases + STCharacters (Simplified -> Standard Traditional)
    private static final char[] S1_CHARS = new char[65536];
    private static final Map<String, String> S1_PHRASES = new HashMap<>(65536);
    private static final byte[] S1_MAXLEN = new byte[65536];

    // Stage 2: TWPhrases + TWVariants + Taiwan corner quotes (Standard Traditional -> Taiwan Standard)
    private static final char[] S2_CHARS = new char[65536];
    private static final Map<String, String> S2_PHRASES = new HashMap<>(2048);
    private static final byte[] S2_MAXLEN = new byte[65536];

    private S2TConverter() {}

    public static synchronized void ensureLoaded(Context ctx) {
        if (loaded) return;
        loadCharTable(ctx, "opencc_s1_chars", S1_CHARS);
        loadPhraseTable(ctx, "opencc_s1_phrases", S1_PHRASES, S1_MAXLEN);
        loadCharTable(ctx, "opencc_s2_chars", S2_CHARS);
        loadPhraseTable(ctx, "opencc_s2_phrases", S2_PHRASES, S2_MAXLEN);
        loaded = true;
    }

    private static void loadCharTable(Context ctx, String rawName, char[] target) {
        try {
            int resId = ctx.getResources().getIdentifier(rawName, "raw", ctx.getPackageName());
            if (resId == 0) return;
            InputStream is = ctx.getResources().openRawResource(resId);
            try {
                BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8), 16384);
                String line;
                while ((line = br.readLine()) != null) {
                    if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                        line = line.substring(1);
                    }
                    int tab = line.indexOf('\t');
                    if (tab == 1 && line.length() >= 3) {
                        target[line.charAt(0)] = line.charAt(2);
                    }
                }
            } finally {
                is.close();
            }
        } catch (Exception ignored) {
        }
    }

    private static void loadPhraseTable(Context ctx, String rawName, Map<String, String> map, byte[] maxLenArr) {
        try {
            int resId = ctx.getResources().getIdentifier(rawName, "raw", ctx.getPackageName());
            if (resId == 0) return;
            InputStream is = ctx.getResources().openRawResource(resId);
            try {
                BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8), 32768);
                String line;
                while ((line = br.readLine()) != null) {
                    if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                        line = line.substring(1);
                    }
                    int tab = line.indexOf('\t');
                    if (tab <= 0 || tab >= line.length() - 1) continue;
                    String k = line.substring(0, tab);
                    String v = line.substring(tab + 1);
                    map.put(k, v);
                    int kl = k.length();
                    if (kl > 120) kl = 120;
                    char c0 = k.charAt(0);
                    if (kl > (maxLenArr[c0] & 0xFF)) {
                        maxLenArr[c0] = (byte) kl;
                    }
                }
            } finally {
                is.close();
            }
        } catch (Exception ignored) {
        }
    }

    private static String applyStage(String input, Map<String, String> phrases, byte[] maxLenArr, char[] chars) {
        int len = input.length();
        StringBuilder out = new StringBuilder(len + 16);
        int i = 0;
        while (i < len) {
            char c = input.charAt(i);
            if (c < 0x2000) {
                out.append(c);
                i++;
                continue;
            }
            int ml = maxLenArr[c] & 0xFF;
            boolean matched = false;
            if (ml > 0) {
                int maxTry = Math.min(ml, len - i);
                for (int l = maxTry; l >= 1; l--) {
                    String rep = phrases.get(input.substring(i, i + l));
                    if (rep != null) {
                        out.append(rep);
                        i += l;
                        matched = true;
                        break;
                    }
                }
            }
            if (!matched) {
                char mapped = chars[c];
                out.append(mapped != 0 ? mapped : c);
                i++;
            }
        }
        return out.toString();
    }

    public static String convertText(Context ctx, String input) {
        if (input == null || input.isEmpty()) return input;
        if (!loaded) ensureLoaded(ctx);
        String stage1 = applyStage(input, S1_PHRASES, S1_MAXLEN, S1_CHARS);
        return applyStage(stage1, S2_PHRASES, S2_MAXLEN, S2_CHARS);
    }

    /**
     * Converts only visible text nodes in HTML/XHTML, leaving tags, attributes,
     * <style>, <script>, and comments 100% untouched.
     */
    public static String convertHtml(Context ctx, String html) {
        if (html == null || html.isEmpty()) return html;
        if (!loaded) ensureLoaded(ctx);

        int len = html.length();
        StringBuilder out = new StringBuilder(len + 64);
        int i = 0;
        boolean skipText = false;

        while (i < len) {
            int lt = html.indexOf('<', i);
            if (lt < 0) {
                String tail = html.substring(i);
                out.append(skipText ? tail : convertText(ctx, tail));
                break;
            }
            if (lt > i) {
                String textSeg = html.substring(i, lt);
                out.append(skipText ? textSeg : convertText(ctx, textSeg));
            }
            if (lt + 3 < len && html.charAt(lt + 1) == '!' && html.charAt(lt + 2) == '-' && html.charAt(lt + 3) == '-') {
                int endC = html.indexOf("-->", lt + 4);
                int stop = (endC >= 0) ? (endC + 3) : len;
                out.append(html, lt, stop);
                i = stop;
                continue;
            }
            int gt = html.indexOf('>', lt + 1);
            if (gt < 0) {
                out.append(html, lt, len);
                break;
            }
            String tag = html.substring(lt, gt + 1);
            out.append(tag);

            String lower = tag.toLowerCase();
            if (lower.startsWith("<style") || lower.startsWith("<script")) {
                if (!lower.endsWith("/>")) skipText = true;
            } else if (lower.startsWith("</style") || lower.startsWith("</script")) {
                skipText = false;
            }
            i = gt + 1;
        }
        return out.toString();
    }
}
