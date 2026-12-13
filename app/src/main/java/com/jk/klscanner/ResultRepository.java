package com.jk.klscanner;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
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

        Outcome(ResultData r, Draw d, String problem, boolean notYet) {
            this.result = r; this.draw = d; this.problem = problem; this.notYet = notYet;
        }
    }

    private static final long LIST_TTL_MS = 20 * 60 * 1000;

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
        if (o.result != null && (hint == null || !hint.hasCode())) o.guessed = true;
        return o;
    }

    /** For a saved ticket whose draw is known: no guessing, no switching draws. */
    public synchronized Outcome findExact(Draw draw) {
        ResultData r = load(draw);
        if (r != null) return new Outcome(r, draw, null, false);
        if (isNotYet(draw)) return new Outcome(null, draw, null, true);
        return new Outcome(null, draw, "Result not available yet from any source.", false);
    }

    /** The draw after the newest published one for this lottery, e.g. KR-780. */
    public synchronized Draw nextDraw(String letters) {
        int highest = -1;
        String name = null;
        for (Sources.Source s : sources) {
            for (Sources.Entry e : list(s)) {
                if (letters.equals(e.draw.letters) && e.draw.number > highest) {
                    highest = e.draw.number;
                    name = e.draw.name;
                }
            }
        }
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

    /** Newest draws first; the first one whose series include the ticket's wins. */
    private Outcome bySeries(String series, Draw hint) {
        int checked = 0;
        for (Sources.Source s : sources) {
            for (Sources.Entry e : list(s)) {
                if (checked++ >= 10) break;
                ResultData r = load(e.draw);
                if (r != null && r.seriesLetters().contains(series)) {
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
        if (d.date != null) {
            Calendar now = Calendar.getInstance();
            String today = String.format(Locale.ROOT, "%02d-%02d-%d",
                    now.get(Calendar.DAY_OF_MONTH), now.get(Calendar.MONTH) + 1, now.get(Calendar.YEAR));
            return today.equals(d.date) && now.get(Calendar.HOUR_OF_DAY) < 17;
        }
        return false;
    }

    // ---------- loading and cross-checking ----------

    private ResultData load(Draw d) {
        String code = d.code();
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
        memory.put(code, first);
        // Unconfirmed results are kept for this session only, so a later
        // check can still pick up the second source.
        if (!first.confirmedBy.isEmpty() && !first.disputed) writeCache(code, first);
        return first;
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
