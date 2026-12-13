package com.jk.klscanner;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** One shared result repository and ticket store per app, plus background checks and alerts. */
final class Services {

    private Services() {}

    private static ResultRepository repo;
    private static TicketStore store;

    static synchronized ResultRepository repo(Context c) {
        if (repo == null) {
            Context app = c.getApplicationContext();
            repo = new ResultRepository(new File(app.getFilesDir(), "results-v2"),
                    AndroidIo.fetcher(), AndroidIo.pdfReader(app), Sources.all());
        }
        return repo;
    }

    static synchronized TicketStore store(Context c) {
        if (store == null) {
            Context app = c.getApplicationContext();
            store = new TicketStore(new File(app.getFilesDir(), "tickets.txt"));
            fixEarlyResults(app, store);
        }
        return store;
    }

    /**
     * Version 1 could read a draw's page before the draw was held. Tickets it
     * decided in the last few days go back to waiting and are checked again.
     */
    private static void fixEarlyResults(Context app, TicketStore store) {
        android.content.SharedPreferences prefs =
                app.getSharedPreferences("kl_scanner", Context.MODE_PRIVATE);
        if (prefs.getBoolean("recheck_v2_done", false)) return;
        long cutoff = System.currentTimeMillis() - 4L * 24 * 60 * 60 * 1000;
        for (TicketStore.Ticket t : store.all()) {
            if (t.hasDraw() && t.added > cutoff && !TicketStore.WAITING.equals(t.status)) {
                t.status = TicketStore.WAITING;
                t.message = "";
                t.notified = false;
                store.put(t);
            }
        }
        prefs.edit().putBoolean("recheck_v2_done", true).apply();
    }

    // ---------- background checks ----------

    private static final String PERIODIC = "check-saved-tickets";
    private static final String NOW = "check-saved-tickets-now";

    /** Hourly check while any ticket is waiting. Safe to call often. */
    static void schedule(Context c) {
        Constraints net = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED).build();
        WorkManager wm = WorkManager.getInstance(c.getApplicationContext());
        if (store(c).waitingCount() == 0) {
            wm.cancelUniqueWork(PERIODIC);
            return;
        }
        PeriodicWorkRequest periodic = new PeriodicWorkRequest.Builder(
                ResultCheckWorker.class, 1, TimeUnit.HOURS)
                .setConstraints(net).build();
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, periodic);
    }

    /** One check right away (for example when the app opens). */
    static void checkSoon(Context c) {
        if (store(c).waitingCount() == 0) return;
        Constraints net = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED).build();
        OneTimeWorkRequest once = new OneTimeWorkRequest.Builder(ResultCheckWorker.class)
                .setConstraints(net).build();
        WorkManager.getInstance(c.getApplicationContext())
                .enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, once);
    }

    // ---------- notifications ----------

    private static final String CHANNEL = "results";

    static void notifyResults(Context c, List<TicketStore.Ticket> decided) {
        if (decided.isEmpty()) return;
        Context app = c.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Lottery results",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Results for your saved tickets");
            app.getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
        NotificationManagerCompat nm = NotificationManagerCompat.from(app);
        if (!nm.areNotificationsEnabled()) return;

        Intent open = new Intent(app, MyTicketsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent tap = PendingIntent.getActivity(app, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        // One alert per winning ticket, one summary per draw for the rest
        Map<String, Integer> noPrize = new LinkedHashMap<>();
        for (TicketStore.Ticket t : decided) {
            String draw = t.draw().describe();
            if (TicketStore.WON.equals(t.status)) {
                post(app, nm, t.key().hashCode(), "You won! " + t.ticket(),
                        t.message.replace("WINNER: ", "") + " in " + draw, tap);
            } else {
                Integer n = noPrize.get(draw);
                noPrize.put(draw, n == null ? 1 : n + 1);
            }
        }
        for (Map.Entry<String, Integer> e : noPrize.entrySet()) {
            int n = e.getValue();
            post(app, nm, e.getKey().hashCode(), e.getKey() + " result is out",
                    n == 1 ? "Your ticket did not win this time."
                            : n + " tickets checked, no prize this time.", tap);
        }
    }

    @android.annotation.SuppressLint("MissingPermission") // checked with areNotificationsEnabled()
    private static void post(Context app, NotificationManagerCompat nm, int id, String title,
                             String text, PendingIntent tap) {
        try {
            nm.notify(id, new NotificationCompat.Builder(app, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .setContentIntent(tap)
                    .build());
        } catch (SecurityException ignored) {
            // permission withdrawn: the list in the app still shows the result
        }
    }
}
