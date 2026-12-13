package com.jk.klscanner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The prize list of one draw, as read from a result page or PDF. */
public final class ResultData {

    public static final int CONS = 0;

    public static final class Section {
        public final int rank;          // 1..10, or CONS
        public final String amount;     // "1,00,00,000" or ""
        public final List<String> tickets;  // "KU 662632"
        public final List<String> last4;    // "0070"

        public Section(int rank, String amount, List<String> tickets, List<String> last4) {
            this.rank = rank;
            this.amount = amount == null ? "" : amount;
            this.tickets = tickets;
            this.last4 = last4;
        }

        public String label() {
            String name;
            if (rank == CONS) name = "Consolation prize";
            else {
                String suffix = rank == 1 ? "st" : rank == 2 ? "nd" : rank == 3 ? "rd" : "th";
                name = rank + suffix + " prize";
            }
            return amount.isEmpty() ? name : name + " (Rs " + amount + ")";
        }

        int order() { return rank == CONS ? 35 : rank * 10; }
    }

    public String drawCode = "";
    public String date = "";
    public String source = "";
    public String confirmedBy = "";
    public boolean disputed = false;
    public final List<Section> sections = new ArrayList<>();

    public Section section(int rank) {
        for (Section s : sections) if (s.rank == rank) return s;
        return null;
    }

    public Set<String> firstPrize() {
        Section s = section(1);
        return s == null ? Collections.emptySet() : new HashSet<>(s.tickets);
    }

    /** Every series letter pair that appears in the top prizes (identifies the lottery). */
    public Set<String> seriesLetters() {
        Set<String> out = new HashSet<>();
        for (Section s : sections) {
            for (String t : s.tickets) out.add(t.substring(0, 2));
        }
        return out;
    }

    public boolean isValid() {
        Section first = section(1);
        if (first == null || first.tickets.isEmpty()) return false;
        int last4 = 0, tickets = 0;
        for (Section s : sections) { last4 += s.last4.size(); tickets += s.tickets.size(); }
        return last4 >= 10 || tickets >= 5;
    }

    public void sort() {
        sections.sort((a, b) -> Integer.compare(a.order(), b.order()));
    }

    // ---- storage: one line per section ----

    public String serialize() {
        StringBuilder sb = new StringBuilder();
        sb.append("#").append(drawCode).append('|').append(date).append('|').append(source)
                .append('|').append(confirmedBy).append('|').append(disputed).append('\n');
        for (Section s : sections) {
            sb.append(s.rank).append('|').append(s.amount).append('|')
                    .append(String.join(",", s.tickets)).append('|')
                    .append(String.join(",", s.last4)).append('\n');
        }
        return sb.toString();
    }

    public static ResultData deserialize(String text) {
        ResultData r = new ResultData();
        for (String line : text.split("\n")) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\\|", -1);
            if (line.startsWith("#")) {
                r.drawCode = p[0].substring(1);
                r.date = p.length > 1 ? p[1] : "";
                r.source = p.length > 2 ? p[2] : "";
                r.confirmedBy = p.length > 3 ? p[3] : "";
                r.disputed = p.length > 4 && Boolean.parseBoolean(p[4]);
            } else if (p.length >= 4) {
                r.sections.add(new Section(Integer.parseInt(p[0]), p[1], split(p[2]), split(p[3])));
            }
        }
        return r;
    }

    private static List<String> split(String s) {
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split(",")));
    }
}
