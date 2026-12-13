package com.jk.klscanner;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java logic: pulls a ticket number out of scanned text and checks it
 * against the text of an official Kerala lottery result.
 *
 * Kerala prize rules this follows:
 *  - Top prizes (1st, 2nd, 3rd) need series + number to match exactly.
 *  - Consolation prize: same 6 digits in a different series.
 *  - Lower prizes (4th onward): the last 4 digits match.
 */
public final class TicketChecker {

    private TicketChecker() {}

    /** Two series letters followed by six digits, e.g. "PA 123456" or "PA123456". */
    private static final Pattern TICKET =
            Pattern.compile("(?<![A-Z])([A-Z]{2})\\s?-?\\s?(\\d{6})(?!\\d)");

    private static final Pattern HEADING = Pattern.compile(
            "(\\d{1,2}\\s?(?:ST|ND|RD|TH)\\s?PRIZE|CONS[A-Z]*\\.?\\s?PRIZE)"
                    + "[^0-9]{0,20}([0-9][0-9,]*)?");

    private static final Pattern DATE = Pattern.compile("\\d{2}[/.-]\\d{2}[/.-]\\d{4}");

    public static final class Verdict {
        public final boolean won;
        public final String message;

        Verdict(boolean won, String message) {
            this.won = won;
            this.message = message;
        }
    }

    /** Returns {series, number} or null. */
    public static String[] extract(String s) {
        if (s == null) return null;
        Matcher m = TICKET.matcher(s.toUpperCase(Locale.ROOT));
        if (m.find()) return new String[] {m.group(1), m.group(2)};
        return null;
    }

    /** Six digits on their own, for barcodes that carry only the number. */
    public static String extractDigits(String s) {
        if (s == null) return null;
        Matcher m = Pattern.compile("(?<!\\d)(\\d{6})(?!\\d)").matcher(s);
        return m.find() ? m.group(1) : null;
    }

    /** A short title for the loaded result, e.g. the lottery name line plus the date. */
    public static String title(String resultText) {
        if (resultText == null) return "";
        String name = null;
        for (String line : resultText.split("\\r?\\n")) {
            String l = line.trim();
            if (l.isEmpty()) continue;
            String u = l.toUpperCase(Locale.ROOT);
            if (u.contains("LOTTERY") && (u.contains("NO") || u.contains("DRAW"))) {
                name = l;
                break;
            }
        }
        if (name == null) {
            for (String line : resultText.split("\\r?\\n")) {
                if (!line.trim().isEmpty()) { name = line.trim(); break; }
            }
        }
        if (name == null) name = "Result";
        if (name.length() > 90) name = name.substring(0, 90);
        Matcher d = DATE.matcher(resultText);
        if (d.find() && !name.contains(d.group())) name = name + "  (" + d.group() + ")";
        return name;
    }

    private static final class Heading {
        final int pos;
        final String label;
        Heading(int pos, String label) { this.pos = pos; this.label = label; }
    }

    private static List<Heading> headings(String t) {
        List<Heading> out = new ArrayList<>();
        Matcher m = HEADING.matcher(t);
        while (m.find()) {
            String label = m.group(1).replaceAll("\\s+", " ");
            if (m.group(2) != null && m.group(2).replace(",", "").length() >= 3) {
                label = label + " (Rs " + m.group(2) + ")";
            }
            out.add(new Heading(m.start(), label));
        }
        return out;
    }

    private static String headingBefore(List<Heading> hs, int pos) {
        String label = null;
        for (Heading h : hs) {
            if (h.pos < pos) label = h.label;
            else break;
        }
        return label;
    }

    /** True when the digits at p are a rupee amount ("RS :5000/-"), not a ticket. */
    private static boolean isAmount(String t, int p) {
        String before = t.substring(Math.max(0, p - 5), p);
        return before.contains("RS") || before.contains(":");
    }

    public static Verdict check(String resultText, String series, String number) {
        if (resultText == null || resultText.isEmpty()) {
            return new Verdict(false, "No result loaded. Load the draw result first.");
        }
        String t = resultText.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        List<Heading> hs = headings(t);
        int firstPrizePos = hs.isEmpty() ? 0 : hs.get(0).pos;

        // 1. Exact series + number (top prizes, or any prize listed in full)
        if (series != null) {
            Matcher full = Pattern.compile("(?<![A-Z])" + Pattern.quote(series)
                    + "\\s?-?\\s?" + number + "(?!\\d)").matcher(t);
            if (full.find()) {
                String h = headingBefore(hs, full.start());
                return new Verdict(true, "WINNER: " + (h != null ? h : "prize") + " (exact match)");
            }
        }

        // 2. Same six digits, different series (consolation)
        Matcher six = Pattern.compile("(?<!\\d)" + number + "(?![\\d/,])").matcher(t);
        String sixLabel = null;
        while (six.find()) {
            int p = six.start();
            if (p < firstPrizePos || isAmount(t, p)) continue;
            String h = headingBefore(hs, p);
            if (h != null && h.startsWith("CONS")) { sixLabel = h; break; }
            if (sixLabel == null) sixLabel = h != null ? h : "";
        }
        if (sixLabel != null) {
            if (series == null) {
                return new Verdict(true, "Number found under " + sixLabel
                        + ". Check the series letters on your ticket to confirm the prize.");
            }
            String label = sixLabel.startsWith("CONS") ? sixLabel
                    : "CONSOLATION PRIZE (same number as " + sixLabel + ", other series)";
            return new Verdict(true, "WINNER: " + label);
        }

        // 3. Last four digits (lower prizes)
        String last4 = number.substring(2);
        Matcher four = Pattern.compile("(?<![\\dA-Z/])" + last4 + "(?![\\d/,])").matcher(t);
        while (four.find()) {
            int p = four.start();
            if (p < firstPrizePos || isAmount(t, p)) continue;
            String h = headingBefore(hs, p);
            return new Verdict(true, "WINNER: " + (h != null ? h : "prize")
                    + " (last 4 digits " + last4 + ")");
        }

        return new Verdict(false, "No prize in this draw.");
    }
}
