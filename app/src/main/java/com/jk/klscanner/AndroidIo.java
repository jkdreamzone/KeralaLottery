package com.jk.klscanner;

import android.content.Context;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Network and PDF helpers that need Android. */
final class AndroidIo {

    private AndroidIo() {}

    private static final String UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36";

    static Sources.Fetcher fetcher() {
        return url -> {
            String current = url;
            for (int hop = 0; hop < 5; hop++) {
                HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(20000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", UA);
                c.setRequestProperty("Accept", "text/html,application/pdf,*/*");
                try {
                    int code = c.getResponseCode();
                    if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                        current = new URL(new URL(current), c.getHeaderField("Location")).toString();
                        continue;
                    }
                    if (code >= 400) throw new IOException("HTTP " + code + " from " + current);
                    try (InputStream in = new BufferedInputStream(c.getInputStream())) {
                        ByteArrayOutputStream buf = new ByteArrayOutputStream();
                        byte[] b = new byte[16384];
                        int n;
                        while ((n = in.read(b)) > 0) buf.write(b, 0, n);
                        return buf.toByteArray();
                    }
                } finally {
                    c.disconnect();
                }
            }
            throw new IOException("Too many redirects");
        };
    }

    static Sources.PdfReader pdfReader(Context context) {
        Context app = context.getApplicationContext();
        return bytes -> {
            PDFBoxResourceLoader.init(app);
            try (PDDocument doc = PDDocument.load(new ByteArrayInputStream(bytes))) {
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setSortByPosition(true);
                return stripper.getText(doc);
            }
        };
    }
}
