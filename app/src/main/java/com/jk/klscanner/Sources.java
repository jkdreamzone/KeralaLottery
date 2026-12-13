package com.jk.klscanner;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The places results are read from, tried in the order given by {@link #all}. */
public final class Sources {

    private Sources() {}

    /** Downloads a page or file. Implemented with HttpURLConnection on the phone. */
    public interface Fetcher {
        byte[] get(String url) throws IOException;
    }

    /** Turns PDF bytes into text. Implemented with PdfBox on the phone. */
    public interface PdfReader {
        String text(byte[] pdf) throws IOException;
    }

    /** One draw as listed by a source. */
    public static final class Entry {
        public final Draw draw;
        public final String url;
        Entry(Draw draw, String url) { this.draw = draw; this.url = url; }
    }

    public interface Source {
        String name();
        /** Recent draws, newest first. */
        List<Entry> list(Fetcher f) throws IOException;
        /** The text of one draw's result. */
        String text(Fetcher f, PdfReader pdf, Entry e) throws IOException;
    }

    public static List<Source> all() {
        List<Source> list = new ArrayList<>();
        list.add(new Official());
        list.add(new BlogSource("keralalotteries.net", "https://www.keralalotteries.net/"));
        list.add(new BlogSource("keralalotteryresult.net", "https://www.keralalotteryresult.net/"));
        return list;
    }

    static String utf8(byte[] b) {
        return new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }

    static boolean isPdf(byte[] b) {
        return b.length > 4 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F';
    }

    /** Adds an entry unless the same draw is already listed. */
    static void addUnique(List<Entry> out, Entry e) {
        for (Entry x : out) {
            if (x.draw.code().equals(e.draw.code())) return;
        }
        out.add(e);
    }

    /** Kerala State Lotteries' own results page: a table with a PDF per draw. */
    static final class Official implements Source {
        static final String URL = "https://statelottery.kerala.gov.in/index.php/lottery-result-view";

        public String name() { return "statelottery.kerala.gov.in (official)"; }

        public List<Entry> list(Fetcher f) throws IOException {
            String html = utf8(f.get(URL));
            List<Entry> out = new ArrayList<>();
            for (HtmlText.Link row : HtmlText.rows(html)) {
                if (row.href.isEmpty()) continue;
                Draw d = Draw.find(row.text);
                if (d.hasCode()) addUnique(out, new Entry(d, HtmlText.absolute(URL, row.href)));
            }
            if (out.isEmpty()) {
                // Layout changed: fall back to any link that names a draw
                for (HtmlText.Link l : HtmlText.links(html)) {
                    Draw d = Draw.find(l.text + " " + HtmlText.forMatching(l.href));
                    if (d.hasCode()) addUnique(out, new Entry(d, HtmlText.absolute(URL, l.href)));
                }
            }
            return out;
        }

        public String text(Fetcher f, PdfReader pdf, Entry e) throws IOException {
            byte[] b = f.get(e.url);
            if (isPdf(b)) return pdf.text(b);
            // A viewer page: follow the first PDF link on it
            String html = utf8(b);
            for (HtmlText.Link l : HtmlText.links(html)) {
                if (l.href.toLowerCase(Locale.ROOT).contains(".pdf")) {
                    byte[] p = f.get(HtmlText.absolute(e.url, l.href));
                    if (isPdf(p)) return pdf.text(p);
                }
            }
            return HtmlText.toText(html);
        }
    }

    /**
     * A results website whose home page links each draw's result post, with the
     * draw code in the link text or address (for example "-kr-779-").
     */
    static final class BlogSource implements Source {
        final String name, home;

        BlogSource(String name, String home) { this.name = name; this.home = home; }

        public String name() { return name; }

        public List<Entry> list(Fetcher f) throws IOException {
            String html = utf8(f.get(home));
            List<Entry> out = new ArrayList<>();
            for (HtmlText.Link l : HtmlText.links(html)) {
                String abs = HtmlText.absolute(home, l.href);
                String path = pathOf(abs).toLowerCase(Locale.ROOT);
                if (!abs.startsWith(home) || !path.contains("result") || !path.endsWith(".html")) {
                    continue;
                }
                Draw d = Draw.find(l.text + " " + HtmlText.forMatching(path));
                if (d.hasCode()) addUnique(out, new Entry(d, abs));
            }
            return out;
        }

        public String text(Fetcher f, PdfReader pdf, Entry e) throws IOException {
            return HtmlText.toText(utf8(f.get(e.url)));
        }

        private static String pathOf(String url) {
            int i = url.indexOf("://");
            int j = i < 0 ? -1 : url.indexOf('/', i + 3);
            return j < 0 ? "" : url.substring(j);
        }
    }
}
