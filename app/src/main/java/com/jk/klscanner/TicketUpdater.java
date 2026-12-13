package com.jk.klscanner;

import java.util.ArrayList;
import java.util.List;

/** Checks saved tickets whose results were not out yet. Used by the background job. */
public final class TicketUpdater {

    private TicketUpdater() {}

    private static final long GIVE_UP_MS = 5L * 24 * 60 * 60 * 1000;

    /** Records a checked result on a ticket. */
    public static void apply(TicketStore.Ticket t, ResultData r, Draw drawn) {
        TicketChecker.Verdict v = TicketChecker.check(r, t.series, t.number);
        t.status = v.won ? TicketStore.WON : TicketStore.NO_PRIZE;
        t.message = v.message;
        if (drawn != null) {
            if (t.date.isEmpty() && drawn.date != null) t.date = drawn.date;
            if (t.name.isEmpty() && drawn.name != null) t.name = drawn.name;
        }
    }

    /** Returns the tickets that got a result in this run. */
    public static List<TicketStore.Ticket> checkWaiting(TicketStore store, ResultRepository repo,
                                                        long now) {
        List<TicketStore.Ticket> decided = new ArrayList<>();
        for (TicketStore.Ticket t : store.all()) {
            if (!TicketStore.WAITING.equals(t.status) || !t.hasDraw()) continue;
            ResultRepository.Outcome o = repo.findExact(t.draw());
            if (o.result != null) {
                apply(t, o.result, o.draw);
                store.put(t);
                decided.add(t);
            } else if (o.draw != null && ((t.date.isEmpty() && o.draw.date != null)
                    || (t.name.isEmpty() && o.draw.name != null))) {
                // Still waiting, but now shows its draw date and lottery name
                if (t.date.isEmpty() && o.draw.date != null) t.date = o.draw.date;
                if (t.name.isEmpty() && o.draw.name != null) t.name = o.draw.name;
                store.put(t);
            }
            if (o.result == null && !o.notYet && now - t.added > GIVE_UP_MS) {
                t.status = TicketStore.UNKNOWN;
                t.message = "Couldn't find this draw's result. Check it manually.";
                store.put(t);
            }
        }
        return decided;
    }
}
