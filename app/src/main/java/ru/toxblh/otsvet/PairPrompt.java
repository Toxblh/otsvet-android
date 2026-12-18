// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

/**
 * The phone's one prompt (PROTOCOL.md 3, 5): a computer pairing, with the code to type there and Deny (there is no
 * "allow" step: the code is shown at once), or a paired computer asking for more of the calls, with Allow and Deny.
 * It is a notification; with the app in front, {@link MainActivity} shows the same as a dialog. Swiping the
 * notification away closes it, which is not a refusal.
 */
final class PairPrompt {
    interface Answer {
        void allow();

        void deny();

        /** Swiped away, or closed another way: not counted as a refusal. */
        void close();
    }

    /** The prompt up now, for the main screen's dialog. */
    static volatile PairPrompt current;

    private static final String CHANNEL = "otsvet-pair";
    private static final String ACTION = "ru.toxblh.otsvet.PAIR_ANSWER";
    private static final int ID = 2;

    private final Context context;
    final String name;
    /** The six digits, or null for a question. */
    final String code;
    /** A question's words, or null for a pairing. */
    final String question;
    private final Answer answer;
    private volatile boolean answered;
    private BroadcastReceiver actions;
    /** In the notification's intents only: no other app can answer for the person. */
    private final String secret = Long.toHexString(new java.security.SecureRandom().nextLong());

    private PairPrompt(Context context, String name, String code, String question, Answer answer) {
        this.context = context.getApplicationContext();
        this.name = name;
        this.code = code;
        this.question = question;
        this.answer = answer;
    }

    /** A pairing: the code to type on {@code name}, and Deny. Any thread. */
    static PairPrompt code(Context context, String name, String code, Answer answer) {
        PairPrompt p = new PairPrompt(context, name, code, null, answer);
        p.post();
        return p;
    }

    /** {@code question} about {@code name}, with Allow and Deny. Any thread. */
    static PairPrompt ask(Context context, String name, String question, Answer answer) {
        PairPrompt p = new PairPrompt(context, name, null, question, answer);
        p.post();
        return p;
    }

    /** The code as "123 456". */
    String codeSpaced() {
        return code == null ? null : code.substring(0, 3) + " " + code.substring(3);
    }

    String title() {
        return context.getString(code != null ? R.string.pair_title : R.string.ask_title, name);
    }

    String text() {
        return code != null ? context.getString(R.string.pair_type_code, name) : question;
    }

    boolean answered() {
        return answered;
    }

    void dismiss() {
        synchronized (PairPrompt.class) {
            if (current == this) current = null;
        }
        detach();
        Otsvet.changed();
    }

    // ---- what the buttons do ----

    void pressAllow() {
        if (answered || code != null) return;
        answered = true;
        dismiss();
        answer.allow();
    }

    void pressDeny() {
        if (answered) return;
        answered = true;
        dismiss();
        answer.deny();
    }

    void pressBack() {
        if (answered) return;
        answered = true;
        dismiss();
        answer.close();
    }

    // ---- the notification ----

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")   // the flag is given from 33 on
    private void post() {
        synchronized (PairPrompt.class) {
            current = this;
        }
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null) {
            actions = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    if (!secret.equals(i.getStringExtra("secret"))) return;
                    String what = i.getStringExtra("answer");
                    if ("allow".equals(what)) pressAllow();
                    else if ("deny".equals(what)) pressDeny();
                    else pressBack();
                }
            };
            IntentFilter f = new IntentFilter(ACTION);
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(actions, f, Context.RECEIVER_NOT_EXPORTED);
            else context.registerReceiver(actions, f);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, context.getString(R.string.pair_channel),
                    NotificationManager.IMPORTANCE_HIGH));
            Intent open = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            String body = code != null ? text() + " " + codeSpaced() : text();
            Notification.Builder b = new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(code != null ? title() + ": " + codeSpaced() : title())
                    .setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setCategory(Notification.CATEGORY_MESSAGE)
                    .setTimeoutAfter(ControlServer.CODE_MS)
                    .setContentIntent(PendingIntent.getActivity(context, 9, open, PendingIntent.FLAG_IMMUTABLE
                            | PendingIntent.FLAG_UPDATE_CURRENT))
                    .setDeleteIntent(answerIntent("close", 3));
            if (code == null) {
                b.addAction(new Notification.Action.Builder(null, context.getString(R.string.pair_allow),
                        answerIntent("allow", 1)).build());
            }
            b.addAction(new Notification.Action.Builder(null, context.getString(R.string.pair_deny),
                    answerIntent("deny", 2)).build());
            try {
                nm.notify(CHANNEL, ID, b.build());
            } catch (RuntimeException e) {   // notifications not allowed: the app's own dialog still shows it
                Log.w("pair prompt: no notification: " + e.getClass().getSimpleName());
            }
        }
        Otsvet.changed();
    }

    private void detach() {
        BroadcastReceiver r = actions;
        actions = null;
        if (r != null) {
            try {
                context.unregisterReceiver(r);
            } catch (RuntimeException ignored) {
            }
        }
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(CHANNEL, ID);
    }

    private PendingIntent answerIntent(String what, int request) {
        Intent i = new Intent(ACTION).setPackage(context.getPackageName()).putExtra("answer", what)
                .putExtra("secret", secret);
        return PendingIntent.getBroadcast(context, request, i, PendingIntent.FLAG_IMMUTABLE
                | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
