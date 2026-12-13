package com.jk.klscanner;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.List;

/** Background job: checks waiting tickets and sends a notification when results are out. */
public class ResultCheckWorker extends Worker {

    public ResultCheckWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        TicketStore store = Services.store(c);
        List<TicketStore.Ticket> decided =
                TicketUpdater.checkWaiting(store, Services.repo(c), System.currentTimeMillis());
        Services.notifyResults(c, decided);
        for (TicketStore.Ticket t : decided) {
            t.notified = true;
            store.put(t);
        }
        Services.schedule(c); // stops the hourly job once nothing is waiting
        return Result.success();
    }
}
