package com.jk.klscanner;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Identifies a draw ("KR-779", Karunya, 12-12-2026) and finds draw details in
 * free text: ticket camera text, link text, or web addresses.
 */
public final class Draw {

    /** Lottery name to its two-letter draw code. Longer names first. */
    static final Map<String, String> NAMES = new LinkedHashMap<>();
    static {
        NAMES.put("KARUNYA PLUS", "KN");
        NAMES.put("KARUNYA", "KR");
        NAMES.put("SUVARNA KERALAM", "SK");
        NAMES.put("SUVARNAKERALAM", "SK");
        NAMES.put("SAMRUDHI", "SM");
        NAMES.put("STHREE SAKTHI", "SS");
        NAMES.put("STHREE-SAKTHI", "SS");
        NAMES.put("DHANALEKSHMI", "DL");
        NAMES.put("DHANA LEKSHMI", "DL");
        NAMES.put("BHAGYATHARA", "BT");
        NAMES.put("BHAGYA THARA", "BT");
        NAMES.put("BUMPER", "BR");
        NAMES.put("AKSHAYA", "AK");
        NAMES.put("FIFTY FIFTY", "FF");
        NAMES.put("NIRMAL", "NR");
    }

    static final String CODES = "KR|KN|SK|SM|SS|DL|BT|BR|AK|FF|NR";

    private static final Pattern CODE = Pattern.compile(
            "(?<![A-Z])(" + CODES + ")\\s*[-.:]?\\s*(\\d{1,3})(?!\\d)");
    private static final Pattern DATE = Pattern.compile(
            "(?<!\\d)(\\d{1,2})[-/.](\\d{1,2})[-/.](20\\d{2})(?!\\d)");

    public String letters;   // e.g. "KR", or null
    public int number = -1;  // e.g. 779, or -1
    public String date;      // "dd-mm-yyyy", or null
    public String name;      // e.g. "Karunya", or null

    public boolean hasCode() { return letters != null && number > 0; }

    public String code() {
        return hasCode() ? letters + "-" + number : (letters != null ? letters : "?");
    }

    public String describe() {
        StringBuilder sb = new StringBuilder();
        if (name != null) sb.append(name).append(' ');
        sb.append(code());
        if (date != null) sb.append(" (").append(date).append(')');
        return sb.toString().trim();
    }

    /** Pulls whatever draw details the text contains. Never returns null. */
    public static Draw find(String text) {
        Draw d = new Draw();
        if (text == null) return d;
        String u = text.toUpperCase(Locale.ROOT);
        String spaced = u.replaceAll("[-_%.+]+", " ").replaceAll("\\s+", " ");

        for (Map.Entry<String, String> e : NAMES.entrySet()) {
            if (spaced.contains(e.getKey().replace('-', ' '))) {
                d.letters = e.getValue();
                d.name = title(e.getKey());
                break;
            }
        }
        String firstLetters = null;
        int firstNumber = -1;
        Matcher m = CODE.matcher(u);
        while (m.find()) {
            if (firstLetters == null) {
                firstLetters = m.group(1);
                firstNumber = Integer.parseInt(m.group(2));
            }
            // If the name is known, prefer a code that agrees with it
            if (d.letters == null || d.letters.equals(m.group(1))) {
                d.letters = m.group(1);
                d.number = Integer.parseInt(m.group(2));
                break;
            }
        }
        if (d.number < 0 && firstLetters != null) {
            // The written code wins over a name that does not match it
            d.letters = firstLetters;
            d.number = firstNumber;
            d.name = null;
        }
        Matcher dm = DATE.matcher(u);
        if (dm.find()) {
            int day = Integer.parseInt(dm.group(1));
            int month = Integer.parseInt(dm.group(2));
            if (day >= 1 && day <= 31 && month >= 1 && month <= 12) {
                d.date = String.format(Locale.ROOT, "%02d-%02d-%s", day, month, dm.group(3));
            }
        }
        if (d.name == null && d.letters != null) {
            for (Map.Entry<String, String> e : NAMES.entrySet()) {
                if (e.getValue().equals(d.letters)) { d.name = title(e.getKey()); break; }
            }
        }
        return d;
    }

    /** Fills gaps in this hint from another reading (later camera frames). */
    public void merge(Draw other) {
        if (other == null) return;
        if (!hasCode() && other.hasCode()) { letters = other.letters; number = other.number; }
        if (letters == null) letters = other.letters;
        if (date == null) date = other.date;
        if (name == null) name = other.name;
    }

    private static String title(String s) {
        StringBuilder sb = new StringBuilder();
        for (String w : s.toLowerCase(Locale.ROOT).split("[ -]")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }
}
