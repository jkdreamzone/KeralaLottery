package com.jk.klscanner;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pulls a ticket number out of scanned text and checks it against a draw's
 * prize list. Kerala rules:
 *  - 1st to 3rd prize (and any prize listed as full tickets): series + number match.
 *  - Consolation: the 1st prize number in any other series.
 *  - Lower prizes: the last four digits match.
 * A ticket wins only its highest prize, so sections are checked top down.
 */
public final class TicketChecker {

    private TicketChecker() {}

    private static final Pattern TICKET =
            Pattern.compile("(?<![A-Z])([A-Z]{2})\\s?-?\\s?(\\d{6})(?!\\d)");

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
        while (m.find()) {
            // Skip draw codes that happen to sit next to a 6-digit figure
            if (m.group(1).equals("RS")) continue;
            return new String[] {m.group(1), m.group(2)};
        }
        return null;
    }

    /** Six digits on their own, for barcodes that carry only the number. */
    public static String extractDigits(String s) {
        if (s == null) return null;
        Matcher m = Pattern.compile("(?<!\\d)(\\d{6})(?!\\d)").matcher(s);
        return m.find() ? m.group(1) : null;
    }

    public static Verdict check(ResultData r, String series, String number) {
        String ticket = series + " " + number;
        String last4 = number.substring(2);

        for (ResultData.Section s : r.sections) {
            if (s.tickets.contains(ticket)) {
                return new Verdict(true, "WINNER: " + s.label());
            }
            // Consolation: same number as the 1st prize, different series.
            // Some pages list every consolation ticket, some do not.
            if (s.rank == 1) {
                for (String t : s.tickets) {
                    if (t.endsWith(" " + number)) {
                        ResultData.Section cons = r.section(ResultData.CONS);
                        String label = cons != null ? cons.label() : "Consolation prize";
                        return new Verdict(true, "WINNER: " + label);
                    }
                }
            }
            if (s.last4.contains(last4)) {
                return new Verdict(true, "WINNER: " + s.label() + ", last 4 digits " + last4);
            }
        }
        return new Verdict(false, "No prize this time.");
    }
}
