package com.jk.klscanner;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.TimeZone;
import java.util.function.LongSupplier;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Finds the result for a ticket's draw with no help from the user:
 *  1. Work out the draw from what the camera read (code, lottery name, date).
 *     If nothing was read, find the latest draw whose series include the ticket's.
 *  2. Try each source in order until one gives a valid prize list.
 *  3. Cross-check the 1st prize with a second source.
 *  4. Keep the result on the phone so the next ticket from that draw is instant.
 */
public final class ResultRepository {

    public static final class Outcome {
        public final ResultData result;   // null when not found
        public final Draw draw;           // the draw that was checked
        public final String problem;      // shown when result is null
        public final boolean notYet;      // draw not published yet
        /** True when the draw was not read off the ticket and the latest matching draw was used. */
        public boolean guessed;
        /** When a guessed ticket was put on the upcoming draw: the last draw already held. */
        public Draw previous;

        Outcome(ResultData r, Draw d, String problem, boolean notYet) {
            this.result = r; this.draw = d; this.problem = problem; this.notYet = notYet;
        }
    }

    private static final long LIST_TTL_MS = 20 * 60 * 1000;
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");
    /**
     * Results sites put up a page for each draw before it is held (often with an
     * older result on it) and fill it in during the 3 PM draw. A result is only
     * trusted from 4:30 PM IST on the draw day.
     */
    private static final int FINAL_HOUR = 16, FINAL_MINUTE = 30;

    /** Current time; replaceable in tests. */
    public LongSupplier clock = System::currentTimeMillis;

    private final File cacheDir;
    private final Sources.Fetcher fetcher;
    private final Sources.PdfReader pdf;
    private final List<Sources.Source> sources;
    private final Map<String, List<Sources.Entry>> lists = new HashMap<>();
    private final Map<String, Long> listTime = new HashMap<>();
    private final Map<String, ResultData> memory = new HashMap<>();

    public ResultRepository(File cacheDir, Sources.Fetcher fetcher, Sources.PdfReader pdf,
                            List<Sources.Source> sources) {
        this.cacheDir = cacheDir;
        this.fetcher = fetcher;
        this.pdf = pdf;
        this.sources = sources;
        //noinspection ResultOfMethodCallIgnored
        cacheDir.mkdirs();
    }

    /** Loads every source's list of draws ahead of the first scan. Background thread. */
    public synchronized void warmUp() {
        for (Sources.Source s : sources) list(s);
    }

    /** Blocking. Call from a background thread. */
    public synchronized Outcome find(Draw hint, String series) {
        Outcome o = findInner(hint, series);
        fillDate(o.draw);
        if ((o.result != null || o.notYet) && (hint == null || !hint.hasCode())) o.guessed = true;
        return o;
    }

    /** For a saved ticket whose draw is known: no guessing, no switching draws. */
    public synchronized Outcome findExact(Draw draw) {
        fillDate(draw);
        ResultData r = load(draw);
        if (r != null) return new Outcome(r, draw, null, false);
        if (isNotYet(draw)) return new Outcome(null, draw, null, true);
        return new Outcome(null, draw, "Result not available yet from any source.", false);
    }

    /**
     * The next draw of this lottery: the listed draw that has not been held yet,
     * or else the one after the newest listed draw (e.g. KR-780).
     */
    public synchronized Draw nextDraw(String letters) {
        int highest = -1;
        String name = null;
        Draw upcoming = null;
        for (Sources.Source s : sources) {
            for (Sources.Entry e : list(s)) {
                if (!letters.equals(e.draw.letters)) continue;
                if (e.draw.number > highest) {
                    highest = e.draw.number;
                    name = e.draw.name;
                }
                String date = dateOf(e.draw);
                if (date != null && beforeFinal(date)
                        && (upcoming == null || e.draw.number > upcoming.number)) {
                    upcoming = e.draw;
                }
            }
        }
        if (upcoming != null) return upcoming;
        if (highest < 0) return null;
        Draw d = new Draw();
        d.letters = letters;
        d.number = highest + 1;
        d.name = name;
        return d;
    }

    private Outcome findInner(Draw hint, String series) {
        Draw target = resolveDraw(hint);

        if (target != null && target.hasCode()) {
            ResultData r = load(target);
            if (r != null && (series == null || r.seriesLetters().contains(series))) {
                return new Outcome(r, target, null, false);
            }
            if (r == null) {
                if (isNotYet(target)) {
                    return new Outcome(null, target, null, true);
                }
                if (series == null) {
                    return new Outcome(null, target,
                            "Couldn't get the result for " + target.describe()
                                    + " from any source. Check your internet connection.", false);
                }
            }
            // Wrong draw (series do not belong to it) or not found: fall through to series search
        }
        if (series == null) {
            return new Outcome(null, hint, "Couldn't read which draw this ticket is for.", false);
        }
        return bySeries(series, hint);
    }

    // ---------- choosing the draw ----------

    private Draw resolveDraw(Draw hint) {
        if (hint == null) return null;
        if (hint.hasCode()) return hint;
        // Only the lottery name and/or date were read: look it up in the listings
        for (Sources.Source s : sources) {
            for (Sources.Entry e : list(s)) {
                boolean lettersOk = hint.letters == null || hint.letters.equals(e.draw.letters);
                boolean dateOk = hint.date == null || hint.date.equals(e.draw.date);
                if (lettersOk && dateOk && (hint.letters != null || hint.date != null)) {
                    Draw d = e.draw;
                    if (d.date == null) d.date = hint.date;
                    return d;
                }
            }
        }
        return null;
    }

    /**
     * Newest draws first; the first held draw whose series include the ticket's
     * identifies the lottery. If that lottery has a draw coming up today that is
     * not decided yet, a freshly scanned ticket is most likely for it.
     */
    private Outcome bySeries(String series, Draw hint) {
        // Draws listed but not decided yet, newest per lottery
        Map<String, Draw> upcoming = new HashMap<>();
        for (Sources.Source s : sources) {
            for (Sources.Entry e : list(s)) {
                String date = dateOf(e.draw);
                if (date == null || !beforeFinal(date)) continue;
                Draw u = upcoming.get(e.draw.letters);
                if (u == null || e.draw.number > u.number) upcoming.put(e.draw.letters, e.draw);
            }
        }
        int checked = 0;
        for (Sources.Source s : sources) {
            for (Sources.Entry e : list(s)) {
                if (checked >= 10) break;
                String date = dateOf(e.draw);
                if (date != null && beforeFinal(date)) continue;
                checked++;
                ResultData r = load(e.draw);
                if (r != null && r.seriesLetters().contains(series)) {
                    Draw next = upcoming.get(e.draw.letters);
                    if (next != null && next.number > e.draw.number) {
                        Outcome o = new Outcome(null, next, null, true);
                        o.guessed = true;
                        o.previous = e.draw;
                        return o;
                    }
                    return new Outcome(r, e.draw, null, false);
                }
            }
            if (checked > 0) break;
        }
        return new Outcome(null, hint,
                "Couldn't match this ticket to a recent draw. Keep the lottery name and "
                        + "draw number in view and scan again.", false);
    }

    private boolean isNotYet(Draw d) {
        int highest = -1;
        for (Sources.Source s : sources) {
            for (Sources.Entry e : list(s)) {
                if (d.letters.equals(e.draw.letters)) highest = Math.max(highest, e.draw.number);
            }
        }
        if (highest >= 0 && d.number > highest) return true;
        String date = dateOf(d);
        return date != null && beforeFinal(date);
    }

    /** Adds the draw date (and lottery name) from the listings when the ticket did not show them. */
    private void fillDate(Draw d) {
        if (d == null || !d.hasCode()) return;
        if (d.date == null) d.date = dateOf(d);
        if (d.name == null) {
            for (Sources.Source s : sources) {
                for (Sources.Entry e : list(s)) {
                    if (e.draw.code().equals(d.code()) && e.draw.name != null) {
                        d.name = e.draw.name;
                        return;
                    }
                }
            }
        }
    }

    /** The draw date, from the ticket or from the listings. */
    private String dateOf(Draw d) {
        if (d.date != null) return d.date;
        if (!d.hasCode()) return null;
        for (Sources.Source s : sources) {
            for (Sources.Entry e : list(s)) {
                if (e.draw.code().equals(d.code()) && e.draw.date != null) return e.draw.date;
            }
        }
        return null;
    }

    /** True before 4:30 PM IST on the given draw date (and for future dates). */
    boolean beforeFinal(String date) {
        Long t = finalTime(date);
        return t != null && clock.getAsLong() < t;
    }

    private static Long finalTime(String date) {
        try {
            String[] p = date.split("-");
            Calendar c = Calendar.getInstance(IST);
            c.clear();
            c.set(Integer.parseInt(p[2]), Integer.parseInt(p[1]) - 1, Integer.parseInt(p[0]),
                    FINAL_HOUR, FINAL_MINUTE, 0);
            return c.getTimeInMillis();
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---------- loading and cross-checking ----------

    private ResultData load(Draw d) {
        String code = d.code();
        String date = dateOf(d);
        if (date != null && beforeFinal(date)) return null; // not decided yet
        ResultData r = memory.get(code);
        if (r != null) return r;
        r = readCache(code);
        if (r != null) {
            memory.put(code, r);
            return r;
        }

        ResultData first = null;
        for (Sources.Source s : sources) {
            ResultData got = fetchFrom(s, d);
            if (got == null) continue;
            if (first == null) {
                first = got;
                continue;
            }
            Set<String> a = first.firstPrize(), b = got.firstPrize();
            if (a.equals(b)) {
                first.confirmedBy = got.source;
            } else {
                first.disputed = true;
                first.confirmedBy = got.source;
            }
            break;
        }
        if (first == null) return null;
        if (isStale(d, date, first)) return null;
        memory.put(code, first);
        // Unconfirmed results are kept for this session only, so a later
        // check can still pick up the second source.
        if (!first.confirmedBy.isEmpty() && !first.disputed) writeCache(code, first);
        return first;
    }

    /**
     * A fresh draw whose 1st prize equals the previous draw's is a page that has
     * not been updated yet. Only checked for draws from the last few days.
     */
    private boolean isStale(Draw d, String date, ResultData r) {
        Long t = date == null ? null : finalTime(date);
        if (t == null || clock.getAsLong() - t > 4L * 24 * 60 * 60 * 1000 || d.number <= 1) {
            return false;
        }
        Draw prev = new Draw();
        prev.letters = d.letters;
        prev.number = d.number - 1;
        ResultData p = load(prev);
        return p != null && !p.firstPrize().isEmpty() && p.firstPrize().equals(r.firstPrize());
    }

    private ResultData fetchFrom(Sources.Source s, Draw d) {
        for (Sources.Entry e : list(s)) {
            if (!e.draw.code().equals(d.code())) continue;
            try {
                String text = s.text(fetcher, pdf, e);
                // The page must actually be about this draw
                if (!mentions(text, d)) return null;
                ResultData r = ResultParser.parse(text);
                if (!r.isValid()) return null;
                r.drawCode = d.code();
                r.date = e.draw.date != null ? e.draw.date : (d.date != null ? d.date : "");
                r.source = s.name();
                if (d.date == null) d.date = e.draw.date;
                if (d.name == null) d.name = e.draw.name;
                return r;
            } catch (IOException | RuntimeException ex) {
                return null;
            }
        }
        return null;
    }

    static boolean mentions(String text, Draw d) {
        return java.util.regex.Pattern.compile("(?<![A-Z])" + d.letters + "\\s*[-.:]?\\s*0*"
                + d.number + "(?!\\d)").matcher(text.toUpperCase(Locale.ROOT)).find();
    }

    private List<Sources.Entry> list(Sources.Source s) {
        Long t = listTime.get(s.name());
        if (t != null && System.currentTimeMillis() - t < LIST_TTL_MS) return lists.get(s.name());
        List<Sources.Entry> l;
        try {
            l = s.list(fetcher);
        } catch (IOException | RuntimeException e) {
            l = new ArrayList<>();
        }
        lists.put(s.name(), l);
        // Retry a failed source sooner
        listTime.put(s.name(), l.isEmpty() ? System.currentTimeMillis() - LIST_TTL_MS + 60_000
                : System.currentTimeMillis());
        return l;
    }

    private ResultData readCache(String code) {
        File f = new File(cacheDir, code + ".txt");
        if (!f.exists()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
            return ResultData.deserialize(new String(buf.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void writeCache(String code, ResultData r) {
        try (FileOutputStream out = new FileOutputStream(new File(cacheDir, code + ".txt"))) {
            out.write(r.serialize().getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // cache is best effort
        }
    }
}
