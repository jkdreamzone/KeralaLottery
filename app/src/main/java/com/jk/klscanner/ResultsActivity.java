package com.jk.klscanner;

import android.annotation.SuppressLint;
import android.os.Bundle;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Opens the official Kerala State Lotteries result page. When the user taps a
 * result PDF, the app downloads it, reads the text on the phone and stores it
 * as the draw to check tickets against.
 */
public class ResultsActivity extends AppCompatActivity {

    private static final String RESULTS_URL =
            "https://statelottery.kerala.gov.in/index.php/lottery-result-view";

    private WebView web;
    private ProgressBar progress;
    private TextView status;
    private String userAgent;
    private volatile boolean busy = false;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_results);

        web = findViewById(R.id.web);
        progress = findViewById(R.id.progress);
        status = findViewById(R.id.status);

        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setBuiltInZoomControls(true);
        web.getSettings().setDisplayZoomControls(false);
        web.getSettings().setLoadWithOverviewMode(true);
        web.getSettings().setUseWideViewPort(true);
        web.getSettings().setSupportMultipleWindows(false);
        userAgent = web.getSettings().getUserAgentString();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.toLowerCase(Locale.ROOT).contains(".pdf")) {
                    fetchPdf(url);
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (!busy) progress.setVisibility(View.GONE);
            }
        });

        // Links that serve a PDF without ".pdf" in the address arrive here
        web.setDownloadListener((url, ua, contentDisposition, mimeType, length) -> fetchPdf(url));

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (web.canGoBack()) web.goBack();
                else finish();
            }
        });

        progress.setVisibility(View.VISIBLE);
        web.loadUrl(RESULTS_URL);
    }

    private void fetchPdf(String url) {
        if (busy) return;
        busy = true;
        progress.setVisibility(View.VISIBLE);
        status.setText("Downloading and reading the result...");
        final String cookies = CookieManager.getInstance().getCookie(url);

        executor.execute(() -> {
            String error = null;
            String title = null;
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                conn.setRequestProperty("User-Agent", userAgent);
                if (cookies != null) conn.setRequestProperty("Cookie", cookies);

                byte[] bytes;
                try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] b = new byte[16384];
                    int n;
                    while ((n = in.read(b)) > 0) buf.write(b, 0, n);
                    bytes = buf.toByteArray();
                } finally {
                    conn.disconnect();
                }

                String text = ResultStore.pdfToText(this, new ByteArrayInputStream(bytes));
                if (ResultStore.looksLikeResult(text)) {
                    ResultStore.save(this, text);
                    title = TicketChecker.title(text);
                } else {
                    error = "That file does not look like a lottery result.";
                }
            } catch (Exception e) {
                error = "Could not load the result: " + e.getMessage()
                        + ". You can download the PDF in your browser and use \"Open result PDF\".";
            }

            final String err = error;
            final String t = title;
            runOnUiThread(() -> {
                busy = false;
                progress.setVisibility(View.GONE);
                if (err != null) {
                    status.setText(err);
                } else {
                    Toast.makeText(this, "Loaded: " + t, Toast.LENGTH_LONG).show();
                    finish();
                }
            });
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
        web.destroy();
    }
}
