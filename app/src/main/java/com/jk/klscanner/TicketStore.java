package com.jk.klscanner;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The user's saved tickets, kept in one small text file on the phone. */
public final class TicketStore {

    public static final String WAITING = "WAITING";
    public static final String WON = "WON";
    public static final String NO_PRIZE = "NO_PRIZE";
    public static final String UNKNOWN = "UNKNOWN";

    public static final class Ticket {
        public String series = "";
        public String number = "";
        public String letters = "";   // draw code letters, may be empty
        public int drawNumber = -1;
        public String date = "";
        public String name = "";
        public String status = WAITING;
        public String message = "";
        public long added;
        public boolean notified;

        public String ticket() { return series + " " + number; }

        public boolean hasDraw() { return !letters.isEmpty() && drawNumber > 0; }

        public Draw draw() {
            Draw d = new Draw();
            if (!letters.isEmpty()) d.letters = letters;
            d.number = drawNumber;
            if (!date.isEmpty()) d.date = date;
            if (!name.isEmpty()) d.name = name;
            return d;
        }

        public void setDraw(Draw d) {
            letters = d.letters == null ? "" : d.letters;
            drawNumber = d.number;
            date = d.date == null ? "" : d.date;
            name = d.name == null ? "" : d.name;
        }

        /** One ticket per number and draw. */
        public String key() { return series + number + "@" + letters + drawNumber; }

        String line() {
            return String.join("|", clean(series), clean(number), clean(letters),
                    String.valueOf(drawNumber), clean(date), clean(name), clean(status),
                    clean(message), String.valueOf(added), String.valueOf(notified));
        }

        static Ticket parse(String line) {
            String[] p = line.split("\\|", -1);
            if (p.length < 10) return null;
            Ticket t = new Ticket();
            t.series = p[0];
            t.number = p[1];
            t.letters = p[2];
            t.drawNumber = parseInt(p[3]);
            t.date = p[4];
            t.name = p[5];
            t.status = p[6];
            t.message = p[7];
            t.added = parseLong(p[8]);
            t.notified = Boolean.parseBoolean(p[9]);
            return t;
        }

        private static String clean(String s) {
            return s == null ? "" : s.replace('|', '/').replace('\n', ' ');
        }
    }

    private final File file;

    public TicketStore(File file) { this.file = file; }

    /** Newest first. */
    public synchronized List<Ticket> all() {
        List<Ticket> out = new ArrayList<>();
        if (!file.exists()) return out;
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
            for (String line : new String(buf.toByteArray(), StandardCharsets.UTF_8).split("\n")) {
                Ticket t = line.isEmpty() ? null : Ticket.parse(line);
                if (t != null) out.add(t);
            }
        } catch (IOException ignored) {
            // an unreadable file behaves like an empty list
        }
        out.sort((a, c) -> Long.compare(c.added, a.added));
        return out;
    }

    /** Adds the ticket, or replaces the saved copy with the same number and draw. */
    public synchronized void put(Ticket t) {
        List<Ticket> list = all();
        list.removeIf(x -> x.key().equals(t.key()));
        list.add(0, t);
        write(list);
    }

    /** Replaces the ticket saved under an earlier key (used when its draw changes). */
    public synchronized void replace(String oldKey, Ticket t) {
        List<Ticket> list = all();
        list.removeIf(x -> x.key().equals(oldKey) || x.key().equals(t.key()));
        list.add(0, t);
        write(list);
    }

    public synchronized void remove(String key) {
        List<Ticket> list = all();
        list.removeIf(x -> x.key().equals(key));
        write(list);
    }

    public synchronized void removeChecked() {
        List<Ticket> list = all();
        list.removeIf(x -> !WAITING.equals(x.status));
        write(list);
    }

    public synchronized int waitingCount() {
        int n = 0;
        for (Ticket t : all()) if (WAITING.equals(t.status)) n++;
        return n;
    }

    private void write(List<Ticket> list) {
        StringBuilder sb = new StringBuilder();
        for (Ticket t : list) sb.append(t.line()).append('\n');
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            return;
        }
        if (!tmp.renameTo(file)) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(file);
        }
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return -1; }
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return 0; }
    }
}
