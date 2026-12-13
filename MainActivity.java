package com.jk.klscanner;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.Image;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.util.Size;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private PreviewView previewView;
    private TextView drawText, numberText, verdictText, rawText;
    private Button btnNext;

    private ExecutorService cameraExecutor;
    private ExecutorService workExecutor;
    private BarcodeScanner barcodeScanner;
    private TextRecognizer textRecognizer;
    private Camera camera;
    private boolean torchOn = false;

    /** True while a result is on screen, so the scanner does not overwrite it. */
    private volatile boolean paused = false;
    private String lastOcr = null;
    private int ocrHits = 0;

    private ActivityResultLauncher<String> permissionLauncher;
    private ActivityResultLauncher<String[]> pdfPicker;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        previewView = findViewById(R.id.preview);
        drawText = findViewById(R.id.drawText);
        numberText = findViewById(R.id.numberText);
        verdictText = findViewById(R.id.verdictText);
        rawText = findViewById(R.id.rawText);
        btnNext = findViewById(R.id.btnNext);

        cameraExecutor = Executors.newSingleThreadExecutor();
        workExecutor = Executors.newSingleThreadExecutor();
        barcodeScanner = BarcodeScanning.getClient();
        textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);

        permissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> {
                    if (granted) startCamera();
                    else Toast.makeText(this, R.string.camera_denied, Toast.LENGTH_LONG).show();
                });

        pdfPicker = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(), this::importPdf);

        findViewById(R.id.btnResults).setOnClickListener(
                v -> startActivity(new Intent(this, ResultsActivity.class)));
        findViewById(R.id.btnPdf).setOnClickListener(
                v -> pdfPicker.launch(new String[] {"application/pdf"}));
        findViewById(R.id.btnManual).setOnClickListener(v -> askManual());
        findViewById(R.id.btnTorch).setOnClickListener(v -> toggleTorch());
        btnNext.setOnClickListener(v -> resume());

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshDraw();
    }

    private void refreshDraw() {
        String title = ResultStore.title(this);
        drawText.setText(title == null ? getString(R.string.no_draw) : "Checking against: " + title);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cameraExecutor.shutdown();
        workExecutor.shutdown();
        barcodeScanner.close();
        textRecognizer.close();
    }

    // ---------- Camera ----------

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();

                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setTargetResolution(new Size(1280, 720))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                analysis.setAnalyzer(cameraExecutor, this::analyze);

                provider.unbindAll();
                camera = provider.bindToLifecycle(
                        this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis);
            } catch (Exception e) {
                Toast.makeText(this, "Camera error: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void toggleTorch() {
        if (camera == null || !camera.getCameraInfo().hasFlashUnit()) return;
        torchOn = !torchOn;
        camera.getCameraControl().enableTorch(torchOn);
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    private void analyze(@NonNull ImageProxy proxy) {
        Image media = proxy.getImage();
        if (paused || media == null) {
            proxy.close();
            return;
        }
        InputImage image = InputImage.fromMediaImage(
                media, proxy.getImageInfo().getRotationDegrees());

        Task<List<Barcode>> barcodeTask = barcodeScanner.process(image);
        Task<Text> textTask = textRecognizer.process(image);

        Tasks.whenAllComplete(barcodeTask, textTask).addOnCompleteListener(
                ContextCompat.getMainExecutor(this), done -> {
                    try {
                        handleFrame(
                                barcodeTask.isSuccessful() ? barcodeTask.getResult() : null,
                                textTask.isSuccessful() ? textTask.getResult() : null);
                    } finally {
                        proxy.close();
                    }
                });
    }

    private void handleFrame(List<Barcode> barcodes, Text text) {
        if (paused) return;

        // 1. Barcodes: a linear barcode that carries the ticket number is accepted at once.
        if (barcodes != null) {
            for (Barcode bc : barcodes) {
                String raw = bc.getRawValue();
                if (raw == null || raw.isEmpty()) continue;
                String[] ticket = TicketChecker.extract(raw);
                if (ticket != null) {
                    showTicket(ticket[0], ticket[1], "Read from barcode: " + shorten(raw));
                    return;
                }
                if (bc.getFormat() == Barcode.FORMAT_QR_CODE) {
                    rawText.setText("QR code seen. It is encrypted by the lottery department, "
                            + "so aim at the printed ticket number instead.");
                } else {
                    String digits = TicketChecker.extractDigits(raw);
                    rawText.setText("Barcode seen: " + shorten(raw)
                            + (digits != null ? "  (digits " + digits + ")" : "")
                            + ". Reading the printed number too...");
                }
            }
        }

        // 2. Printed number via on-device text recognition. Needs two matching frames.
        if (text != null) {
            String[] ticket = TicketChecker.extract(text.getText());
            if (ticket != null) {
                String key = ticket[0] + ticket[1];
                if (key.equals(lastOcr)) ocrHits++;
                else { lastOcr = key; ocrHits = 1; }
                if (ocrHits >= 2) {
                    showTicket(ticket[0], ticket[1], "Read from the printed number");
                }
            }
        }
    }

    // ---------- Result display ----------

    private void showTicket(String series, String number, String source) {
        paused = true;
        previewView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        numberText.setText(series + " " + number);
        rawText.setText(source);

        String result = ResultStore.load(this);
        if (result == null) {
            verdictText.setTextColor(ContextCompat.getColor(this, R.color.muted));
            verdictText.setText(R.string.no_draw);
        } else {
            TicketChecker.Verdict v = TicketChecker.check(result, series, number);
            verdictText.setTextColor(ContextCompat.getColor(this, v.won ? R.color.win : R.color.lose));
            verdictText.setText(v.message);
        }
        btnNext.setVisibility(View.VISIBLE);
    }

    private void resume() {
        paused = false;
        lastOcr = null;
        ocrHits = 0;
        numberText.setText(R.string.waiting);
        verdictText.setText("");
        rawText.setText("");
        btnNext.setVisibility(View.GONE);
    }

    private void askManual() {
        EditText input = new EditText(this);
        input.setHint("e.g. PA 123456");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        new AlertDialog.Builder(this)
                .setTitle(R.string.type_number)
                .setView(input)
                .setPositiveButton("Check", (d, w) -> {
                    String s = input.getText().toString();
                    String[] ticket = TicketChecker.extract(s);
                    if (ticket != null) {
                        showTicket(ticket[0], ticket[1], "Typed in");
                    } else {
                        Toast.makeText(this, "Enter 2 letters and 6 digits, like PA 123456",
                                Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void importPdf(Uri uri) {
        if (uri == null) return;
        Toast.makeText(this, "Reading result...", Toast.LENGTH_SHORT).show();
        workExecutor.execute(() -> {
            String msg;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                String text = ResultStore.pdfToText(this, in);
                if (ResultStore.looksLikeResult(text)) {
                    ResultStore.save(this, text);
                    msg = "Loaded: " + TicketChecker.title(text);
                } else {
                    msg = "That PDF does not look like a lottery result.";
                }
            } catch (Exception e) {
                msg = "Could not read the PDF: " + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> {
                Toast.makeText(this, m, Toast.LENGTH_LONG).show();
                refreshDraw();
            });
        });
    }

    private static String shorten(String s) {
        return s.length() > 40 ? s.substring(0, 40) + "..." : s;
    }
}
