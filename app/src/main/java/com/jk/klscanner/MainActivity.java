package com.jk.klscanner;

import android.Manifest;
import android.content.pm.PackageManager;
import android.media.Image;
import android.os.Bundle;
import android.text.InputType;
import android.util.Size;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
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

import java.io.File;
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
    private ResultRepository repository;

    /** Draw details read from recent camera frames (lottery name, draw number, date). */
    private Draw seenDraw = new Draw();
    private long seenDrawAt = 0;
    /** Increases on every new scan so a slow lookup cannot overwrite a newer ticket. */
    private int scanId = 0;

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

        repository = new ResultRepository(new File(getFilesDir(), "results"),
                AndroidIo.fetcher(), AndroidIo.pdfReader(this), Sources.all());
        workExecutor.execute(repository::warmUp);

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
            Draw d = Draw.find(text.getText());
            if (d.letters != null || d.date != null) {
                if (System.currentTimeMillis() - seenDrawAt > 8000) seenDraw = new Draw();
                Draw better = d;
                better.merge(seenDraw);
                seenDraw = better;
                seenDrawAt = System.currentTimeMillis();
            }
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
        Draw hint = new Draw();
        if (System.currentTimeMillis() - seenDrawAt < 8000) hint.merge(seenDraw);
        showTicket(series, number, source, hint);
    }

    private void showTicket(String series, String number, String source, Draw hint) {
        paused = true;
        final int id = ++scanId;
        previewView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        numberText.setText(series + " " + number);
        rawText.setText(source);
        verdictText.setTextColor(ContextCompat.getColor(this, R.color.muted));
        verdictText.setText(hint.letters != null || hint.date != null
                ? "Checking " + hint.describe() + "..."
                : "Finding the draw for this ticket...");
        drawText.setText("");
        btnNext.setVisibility(View.VISIBLE);

        workExecutor.execute(() -> {
            ResultRepository.Outcome o = repository.find(hint, series);
            runOnUiThread(() -> {
                if (id != scanId) return; // a newer scan has started
                showOutcome(o, series, number);
            });
        });
    }

    private void showOutcome(ResultRepository.Outcome o, String series, String number) {
        if (o.result == null) {
            verdictText.setTextColor(ContextCompat.getColor(this, R.color.muted));
            if (o.notYet) {
                verdictText.setText("Result for " + o.draw.describe()
                        + " is not out yet. Draws are at 3 PM; results usually by 4:30 PM.");
            } else {
                verdictText.setText(o.problem);
            }
            return;
        }
        ResultData r = o.result;
        TicketChecker.Verdict v = TicketChecker.check(r, series, number);
        verdictText.setTextColor(ContextCompat.getColor(this, v.won ? R.color.win : R.color.lose));
        verdictText.setText(v.message);

        StringBuilder info = new StringBuilder(o.draw.describe());
        info.append("\nSource: ").append(r.source);
        if (r.disputed) {
            info.append("\nWarning: ").append(r.confirmedBy)
                    .append(" shows a different 1st prize. Confirm with the official result.");
        } else if (!r.confirmedBy.isEmpty()) {
            info.append(", matches ").append(r.confirmedBy);
        } else {
            info.append(" (only one source available right now)");
        }
        drawText.setText(info.toString());
    }

    private void resume() {
        paused = false;
        lastOcr = null;
        ocrHits = 0;
        seenDraw = new Draw();
        seenDrawAt = 0;
        scanId++;
        drawText.setText("");
        numberText.setText(R.string.waiting);
        verdictText.setText("");
        rawText.setText("");
        btnNext.setVisibility(View.GONE);
    }

    private void askManual() {
        EditText ticketInput = new EditText(this);
        ticketInput.setHint("Ticket, e.g. KU 662632");
        ticketInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        EditText drawInput = new EditText(this);
        drawInput.setHint("Draw (optional), e.g. KR-779");
        drawInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(ticketInput);
        box.addView(drawInput);

        new AlertDialog.Builder(this)
                .setTitle(R.string.type_number)
                .setView(box)
                .setPositiveButton("Check", (d, w) -> {
                    String[] ticket = TicketChecker.extract(ticketInput.getText().toString());
                    if (ticket == null) {
                        Toast.makeText(this, "Enter 2 letters and 6 digits, like KU 662632",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    showTicket(ticket[0], ticket[1], "Typed in",
                            Draw.find(drawInput.getText().toString()));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static String shorten(String s) {
        return s.length() > 40 ? s.substring(0, 40) + "..." : s;
    }
}
