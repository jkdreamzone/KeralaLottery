package com.jk.klscanner;

import android.content.Context;
import android.content.SharedPreferences;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Keeps the text of the currently loaded draw result on the phone. */
public final class ResultStore {

    private static final String FILE = "draw_result.txt";
    private static final String PREFS = "kl_scanner";
    private static final String KEY_TITLE = "title";

    private ResultStore() {}

    /** Extracts text from a result PDF. Call off the main thread. */
    public static String pdfToText(Context c, InputStream in) throws IOException {
        PDFBoxResourceLoader.init(c.getApplicationContext());
        try (PDDocument doc = PDDocument.load(in)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(doc);
        }
    }

    public static boolean looksLikeResult(String text) {
        return text != null && text.toUpperCase().contains("PRIZE");
    }

    public static void save(Context c, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(new File(c.getFilesDir(), FILE))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        prefs(c).edit().putString(KEY_TITLE, TicketChecker.title(text)).apply();
    }

    public static String load(Context c) {
        File f = new File(c.getFilesDir(), FILE);
        if (!f.exists()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    public static String title(Context c) {
        return prefs(c).getString(KEY_TITLE, null);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
