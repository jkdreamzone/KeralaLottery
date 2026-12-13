package com.jk.klscanner;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small, dependency-free helpers for turning web pages into plain text and links. */
public final class HtmlText {

    private HtmlText() {}

    private static final Pattern DROP = Pattern.compile(
            "(?is)<(script|style|noscript|iframe|svg)[^>]*>.*?</\\1\\s*>|<!--.*?-->");
    private static final Pattern BREAK = Pattern.compile(
            "(?i)<\\s*(br|/p|/div|/td|/th|/tr|/li|/h[1-6]|/span|/strong|/b|/a)\\b[^>]*>");
    private static final Pattern TAG = Pattern.compile("(?s)<[^>]*>");
    private static final Pattern NUM_ENTITY = Pattern.compile("&#(x?)([0-9a-fA-F]+);");

    /** Visible text of an HTML page, one block per line. */
    public static String toText(String html) {
        if (html == null) return "";
        String s = DROP.matcher(html).replaceAll(" ");
        s = BREAK.matcher(s).replaceAll("\n");
        s = TAG.matcher(s).replaceAll(" ");
        return decodeEntities(s).replace('\u00A0', ' ');
    }

    public static String decodeEntities(String s) {
        Matcher m = NUM_ENTITY.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            int cp;
            try {
                cp = Integer.parseInt(m.group(2), m.group(1).isEmpty() ? 10 : 16);
            } catch (NumberFormatException e) {
                cp = ' ';
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
        }
        m.appendTail(sb);
        return sb.toString()
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&rupee;", "\u20B9");
    }

    public static final class Link {
        public final String href;
        public final String text;
        Link(String href, String text) { this.href = href; this.text = text; }
    }

    private static final Pattern ANCHOR = Pattern.compile(
            "(?is)<a\\b[^>]*?href\\s*=\\s*([\"'])(.*?)\\1[^>]*>(.*?)</a\\s*>");

    public static List<Link> links(String html) {
        List<Link> out = new ArrayList<>();
        if (html == null) return out;
        Matcher m = ANCHOR.matcher(html);
        while (m.find()) {
            String text = TAG.matcher(m.group(3)).replaceAll(" ");
            out.add(new Link(decodeEntities(m.group(2)).trim(),
                    decodeEntities(text).replaceAll("\\s+", " ").trim()));
        }
        return out;
    }

    private static final Pattern ROW = Pattern.compile("(?is)<tr\\b[^>]*>(.*?)</tr\\s*>");

    /** Table rows as (first link, row text). Rows without a link get an empty href. */
    public static List<Link> rows(String html) {
        List<Link> out = new ArrayList<>();
        if (html == null) return out;
        Matcher m = ROW.matcher(html);
        while (m.find()) {
            String inner = m.group(1);
            List<Link> ls = links(inner);
            String text = toText(inner).replaceAll("\\s+", " ").trim();
            out.add(new Link(ls.isEmpty() ? "" : ls.get(0).href, text));
        }
        return out;
    }

    /** Resolves a link against the page it came from and makes it safe to request. */
    public static String absolute(String base, String href) {
        String h = href.trim().replace(" ", "%20");
        try {
            return new java.net.URL(new java.net.URL(base), h).toString();
        } catch (Exception e) {
            return h;
        }
    }

    /** URL-decodes "%20" style escapes for matching purposes only. */
    public static String forMatching(String s) {
        try {
            return java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8").toUpperCase(Locale.ROOT);
        } catch (Exception e) {
            return s.toUpperCase(Locale.ROOT);
        }
    }
}
