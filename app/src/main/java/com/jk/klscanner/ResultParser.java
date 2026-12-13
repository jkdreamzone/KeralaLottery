package com.jk.klscanner;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the prize list out of result text, whether it came from the official
 * PDF or a results web page. Pages carry plenty of other numbers (agent codes,
 * dates, prize amounts, "repeated numbers"), so the parser only keeps:
 *  - full tickets (two letters + six digits) under each prize heading, and
 *  - the unbroken run of four-digit numbers right after a lower-prize heading.
 * When a heading appears several times (intro text, recap boxes), the
 * occurrence with the most numbers wins.
 */
public final class ResultParser {

    private ResultParser() {}

    private static final Pattern HEADING = Pattern.compile(
            "(?<![A-Z0-9])(1ST|2ND|3RD|4TH|5TH|6TH|7TH|8TH|9TH|10TH|FIRST|SECOND|THIRD|FOURTH"
                    + "|FIFTH|SIXTH|SEVENTH|EIGHTH|NINTH|NINETH|TENTH|CONSOLATION|CONS\\.?)"
                    + "\\s*[-:.]?\\s*PRIZES?(?![A-Z])");

    private static final Pattern AMOUNT = Pattern.compile(
            "(?:RS\\.?\\s*[:.]?\\s*|₹\\s*)([0-9][0-9,]*)|([0-9][0-9,]{2,})\\s*₹");

    private static final Pattern[] NOISE = {
            Pattern.compile("(?:RS\\.?|₹)\\s*[:.]?\\s*[0-9][0-9,]*(?:\\.[0-9]+)?(?:\\s*/-)?"),
            Pattern.compile("[0-9][0-9,]*(?:\\.[0-9]+)?\\s*₹"),
            Pattern.compile("[0-9][0-9,]*\\s*/-"),
            Pattern.compile("(?<!\\d)\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{2,4}(?!\\d)"),
            Pattern.compile("(?:AGENCY|AGENT)\\s*(?:NO|NAME)?\\.?\\s*:?\\s*[A-Z]?\\s*\\d+"),
    };

    private static final Pattern TICKET = Pattern.compile(
            "(?<![A-Z])([A-Z]{2})\\s?-?\\s?(\\d{6})(?!\\d)");

    private static final int MAX_SECTION = 8000;

    private static final class Occurrence {
        int rank, start, end;
        String amount;
        List<String> tickets, last4;
        int score() { return tickets.size() * 10 + last4.size(); }
    }

    public static ResultData parse(String raw) {
        ResultData out = new ResultData();
        if (raw == null) return out;
        String t = raw.toUpperCase(Locale.ROOT).replace(' ', ' ').replaceAll("[ \\t\\r\\n]+", " ");

        List<Occurrence> occ = new ArrayList<>();
        Matcher h = HEADING.matcher(t);
        while (h.find()) {
            Occurrence o = new Occurrence();
            o.rank = rank(h.group(1));
            o.start = h.start();
            o.end = h.end();
            occ.add(o);
        }
        for (int i = 0; i < occ.size(); i++) {
            Occurrence o = occ.get(i);
            int stop = i + 1 < occ.size() ? occ.get(i + 1).start : t.length();
            stop = Math.min(stop, o.end + MAX_SECTION);
            String body = t.substring(o.end, stop);
            o.amount = amount(body);
            String clean = body;
            for (Pattern p : NOISE) clean = p.matcher(clean).replaceAll(" ");
            o.tickets = tickets(clean);
            o.last4 = o.tickets.isEmpty() ? lastFourRun(clean) : new ArrayList<>();
        }

        // Pick the best occurrence for each rank. A 1st prize block counts the
        // block after it too, so a lone recap line cannot beat the real result.
        Occurrence[] best = new Occurrence[11];
        int[] bestScore = new int[11];
        for (int i = 0; i < occ.size(); i++) {
            Occurrence o = occ.get(i);
            int score = o.score();
            if (score == 0) continue;
            if (o.rank == 1 && i + 1 < occ.size()) score += occ.get(i + 1).score();
            if (best[o.rank] == null || score > bestScore[o.rank]) {
                best[o.rank] = o;
                bestScore[o.rank] = score;
            }
        }
        for (Occurrence o : best) {
            if (o != null) {
                out.sections.add(new ResultData.Section(o.rank, o.amount, o.tickets, o.last4));
            }
        }
        out.sort();
        return out;
    }

    static int rank(String word) {
        String w = word.replace(".", "");
        if (w.startsWith("CONS")) return ResultData.CONS;
        switch (w) {
            case "1ST": case "FIRST": return 1;
            case "2ND": case "SECOND": return 2;
            case "3RD": case "THIRD": return 3;
            case "4TH": case "FOURTH": return 4;
            case "5TH": case "FIFTH": return 5;
            case "6TH": case "SIXTH": return 6;
            case "7TH": case "SEVENTH": return 7;
            case "8TH": case "EIGHTH": return 8;
            case "9TH": case "NINTH": case "NINETH": return 9;
            default: return 10;
        }
    }

    private static String amount(String body) {
        Matcher m = AMOUNT.matcher(body.substring(0, Math.min(body.length(), 60)));
        if (!m.find()) return "";
        String a = m.group(1) != null ? m.group(1) : m.group(2);
        a = a.replaceAll(",+$", "");
        return a.replace(",", "").length() >= 2 ? a : "";
    }

    private static List<String> tickets(String body) {
        List<String> out = new ArrayList<>();
        Matcher m = TICKET.matcher(body);
        while (m.find()) {
            String tk = m.group(1) + " " + m.group(2);
            if (!out.contains(tk)) out.add(tk);
        }
        return out;
    }

    /**
     * The first run of 4-digit numbers in the section. A few stray words in the
     * middle (a PDF page break, an ad label) are tolerated; five in a row end it.
     */
    static List<String> lastFourRun(String body) {
        List<String> out = new ArrayList<>();
        boolean started = false;
        int gap = 0;
        for (String tok : body.split("[\\s,;|]+")) {
            String x = tok.replaceAll("^[^0-9A-Z]+|[^0-9A-Z]+$", "");
            if (x.isEmpty()) continue;
            if (x.matches("\\d{4}")) {
                started = true;
                gap = 0;
                if (!out.contains(x)) out.add(x);
            } else if (started && ++gap >= 5) {
                break;
            }
        }
        return out;
    }
}
