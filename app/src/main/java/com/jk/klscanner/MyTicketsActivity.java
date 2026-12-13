package com.jk.klscanner;

import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The list of saved tickets with their status. */
public class MyTicketsActivity extends AppCompatActivity {

    private final List<TicketStore.Ticket> items = new ArrayList<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private TicketStore store;
    private TicketAdapter adapter;
    private TextView empty;
    private Button checkNow;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("My tickets");
        store = Services.store(this);
        int pad = dp(12);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(pad, pad, pad, 0);
        checkNow = new Button(this);
        checkNow.setText("Check now");
        Button clear = new com.google.android.material.button.MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        clear.setText("Remove checked");
        bar.addView(checkNow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMarginStart(pad);
        bar.addView(clear, lp);
        root.addView(bar);

        TextView hint = new TextView(this);
        hint.setPadding(pad, pad / 2, pad, pad / 2);
        hint.setTextSize(12);
        hint.setTextColor(ContextCompat.getColor(this, R.color.muted));
        hint.setText("Tickets waiting for a result are checked about every hour. "
                + "You get a notification when the result is out. Long-press a ticket to remove it.");
        root.addView(hint);

        empty = new TextView(this);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(pad, dp(40), pad, pad);
        empty.setText("No saved tickets yet. Every ticket you scan is saved here.");
        root.addView(empty);

        ListView list = new ListView(this);
        adapter = new TicketAdapter();
        list.setAdapter(adapter);
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            TicketStore.Ticket t = items.get(position);
            new AlertDialog.Builder(this)
                    .setMessage("Remove " + t.ticket() + " from My tickets?")
                    .setPositiveButton("Remove", (d, w) -> { store.remove(t.key()); refresh(); })
                    .setNegativeButton("Cancel", null)
                    .show();
            return true;
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        checkNow.setOnClickListener(v -> checkNow(false));
        clear.setOnClickListener(v -> { store.removeChecked(); refresh(); });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        if (store.waitingCount() > 0) checkNow(true);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdown();
    }

    private void refresh() {
        items.clear();
        items.addAll(store.all());
        adapter.notifyDataSetChanged();
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void checkNow(boolean quiet) {
        if (!checkNow.isEnabled()) return; // a check is already running
        if (store.waitingCount() == 0) {
            Toast.makeText(this, "No tickets are waiting for a result.", Toast.LENGTH_SHORT).show();
            return;
        }
        checkNow.setEnabled(false);
        checkNow.setText("Checking...");
        executor.execute(() -> {
            List<TicketStore.Ticket> decided = TicketUpdater.checkWaiting(
                    store, Services.repo(this), System.currentTimeMillis());
            runOnUiThread(() -> {
                checkNow.setEnabled(true);
                checkNow.setText("Check now");
                if (!quiet || !decided.isEmpty()) {
                    Toast.makeText(this, decided.isEmpty()
                                    ? "No new results yet."
                                    : decided.size() + " ticket(s) updated.",
                            Toast.LENGTH_SHORT).show();
                }
                refresh();
                Services.schedule(this);
            });
        });
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private final class TicketAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            LinearLayout row;
            TextView top, bottom;
            if (convert instanceof LinearLayout) {
                row = (LinearLayout) convert;
                top = (TextView) row.getChildAt(0);
                bottom = (TextView) row.getChildAt(1);
            } else {
                row = new LinearLayout(MyTicketsActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(16), dp(10), dp(16), dp(10));
                top = new TextView(MyTicketsActivity.this);
                top.setTextSize(18);
                top.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                bottom = new TextView(MyTicketsActivity.this);
                bottom.setTextSize(13);
                row.addView(top);
                row.addView(bottom);
            }
            TicketStore.Ticket t = items.get(position);
            String draw = t.hasDraw() || !t.name.isEmpty() ? t.draw().describe() : "Draw unknown";
            top.setText(t.ticket());
            String status;
            int color;
            switch (t.status) {
                case TicketStore.WON:
                    status = t.message;
                    color = R.color.win;
                    break;
                case TicketStore.NO_PRIZE:
                    status = "No prize";
                    color = R.color.lose;
                    break;
                case TicketStore.UNKNOWN:
                    status = t.message;
                    color = R.color.muted;
                    break;
                default:
                    status = "Waiting for result";
                    color = R.color.muted;
            }
            bottom.setText(draw + "\n" + status);
            bottom.setTextColor(ContextCompat.getColor(MyTicketsActivity.this, color));
            return row;
        }
    }
}
