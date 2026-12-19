// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The one screen: this phone's name and id, "Available to computers", the permissions calls need, and the paired
 * computers with each one's calls setting (off, notify, voice) and Forget. With the app in front, the phone's prompt
 * (a pairing's code, a computer asking for more of the calls) is a dialog here too.
 */
public class MainActivity extends Activity {
    private static final int REQUEST_SETTING = 1, REQUEST_WHO = 2, REQUEST_ONE = 3;
    private static final List<String> MODES = Arrays.asList(CallsConsent.OFF, CallsConsent.NOTIFY, CallsConsent.VOICE);
    static volatile boolean inFront;

    private LinearLayout list;
    private final Runnable redraw = this::render;
    private AlertDialog promptDialog;
    private PairPrompt promptShown;
    /** A setting waiting for Android's permission dialog. */
    private String pendingFp, pendingMode;

    /** Brings the screen up (a computer was allowed more than the permissions held let it have). */
    static void open(Context c) {
        try {
            c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {   // from the background Android may refuse; the notification is there
            Log.i("main screen not opened: " + e.getClass().getSimpleName());
        }
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Reports.install(this);
        // A debug build's test of the reports: am start -n <pkg>/ru.toxblh.otsvet.MainActivity --ez report_test true
        if (BuildConfig.DEBUG && getIntent().getBooleanExtra("report_test", false)) {
            Log.i("reports: a test, call to +7 916 123-45-67 named Test Person from 192.168.5.84");
            Problems.report("test", "a test report from the app", new IllegalStateException("a test"));
        }
        setTitle(R.string.app_name);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        list.setPadding(pad, pad, pad, pad);
        scroll.addView(list);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        inFront = true;
        Otsvet.listen(redraw);
        if (Otsvet.enabled(this) && !OtsvetService.running) OtsvetService.start(this);
        Calls.refresh(this);
        render();
    }

    @Override
    protected void onPause() {
        super.onPause();
        inFront = false;
        Otsvet.unlisten(redraw);
        if (promptDialog != null) promptDialog.dismiss();
        promptDialog = null;
        promptShown = null;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(CharSequence s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** The full build's voice over Otsvet (Shizuku): a switch and why it is not ready. */
    private void voiceRow(CallsHub hub) {
        VoiceLink link = hub.voiceLink();
        if (link == null) return;
        heading(R.string.voice_group);
        Switch on = new Switch(this);
        on.setText(R.string.voice_switch);
        on.setChecked(link.on());
        on.setOnCheckedChangeListener((b, checked) -> {
            link.setOn(this, checked);
            render();
        });
        list.addView(on);
        String why = link.why();
        list.addView(text(why == null ? getString(R.string.voice_ready) : getString(R.string.voice_not_ready, why),
                13, false));
        list.addView(text(getString(R.string.voice_about), 13, false));
        if (link.on()) {
            Switch ear = new Switch(this);
            ear.setText(R.string.voice_ear);
            ear.setChecked(link.earOn());
            ear.setOnCheckedChangeListener((b, checked) -> link.setEarOn(checked));
            list.addView(ear);
            list.addView(text(getString(R.string.voice_ear_about), 13, false));
        }
    }

    private void heading(int res) {
        TextView t = text(getString(res), 13, true);
        t.setPadding(0, dp(20), 0, dp(6));
        list.addView(t);
    }

    private void render() {
        list.removeAllViews();
        list.addView(text(Otsvet.name(this), 24, true));
        TextView id = text(getString(R.string.main_id, Otsvet.id(this)), 12, false);
        id.setTextIsSelectable(true);
        list.addView(id);

        Switch available = new Switch(this);
        available.setText(R.string.main_available);
        available.setTextSize(17);
        available.setChecked(Otsvet.enabled(this));
        available.setPadding(0, dp(16), 0, dp(4));
        available.setOnCheckedChangeListener((CompoundButton b, boolean on) -> {
            Otsvet.setEnabled(this, on);
            if (on && Build.VERSION.SDK_INT >= 33 && !Calls.granted(this, NOTIFICATIONS)) {
                requestPermissions(new String[]{NOTIFICATIONS}, REQUEST_ONE);
            }
        });
        list.addView(available);
        list.addView(text(OtsvetService.running
                ? (ControlServer.port > 0 ? getString(R.string.main_listening, ControlServer.port)
                : getString(R.string.main_no_port))
                : getString(R.string.main_off), 14, false));

        CallsHub hub = Calls.hub(this);
        heading(R.string.main_permissions);
        if (hub == null) {
            list.addView(text(getString(R.string.main_no_telephony), 14, false));
        } else {
            permission(R.string.perm_phone, PHONE);
            permission(R.string.perm_call_log, new String[]{Calls.CALL_LOG});
            permission(R.string.perm_contacts, new String[]{Calls.CONTACTS});
            if (Build.VERSION.SDK_INT >= 33) permission(R.string.perm_notifications, new String[]{NOTIFICATIONS});
            if (Build.VERSION.SDK_INT >= 31) permission(R.string.perm_bluetooth, new String[]{BtRadio.CONNECT});
            notesRow();

            heading(R.string.calls_group_who);
            Switch who = new Switch(this);
            who.setText(R.string.calls_who);
            who.setChecked(hub.consent().who());
            who.setOnCheckedChangeListener((b, on) -> {
                if (!on) {
                    hub.consent().setWho(false);
                    return;
                }
                b.setChecked(false);
                new AlertDialog.Builder(this).setTitle(R.string.calls_who).setMessage(R.string.calls_who_why)
                        .setPositiveButton(R.string.calls_why_agree, (d, w) -> {
                            hub.consent().setWho(true);
                            List<String> ask = missing(new String[]{Calls.CALL_LOG, Calls.CONTACTS});
                            if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), REQUEST_WHO);
                            render();
                        })
                        .setNegativeButton(R.string.calls_no, null).show();
            });
            list.addView(who);
            list.addView(text(getString(R.string.calls_who_about), 13, false));
            voiceRow(hub);
        }

        if (Reports.available()) {
            Switch reports = new Switch(this);
            reports.setText(R.string.reports_switch);
            reports.setChecked(Reports.enabled(this));
            reports.setOnCheckedChangeListener((b, on) -> Reports.setEnabled(this, on));
            list.addView(reports);
            list.addView(text(getString(R.string.reports_about), 13, false));
        }

        heading(R.string.calls_group_computers);
        List<Gate.Computer> paired = ControlServer.gate(this).paired();
        if (paired.isEmpty()) list.addView(text(getString(R.string.main_none_paired), 14, false));
        for (Gate.Computer c : paired) computer(hub, c);
        if (hub != null && !paired.isEmpty()) list.addView(text(getString(R.string.calls_about), 13, false));

        showPrompt();
    }

    private static final String NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS";
    private static final String[] PHONE = {Calls.PHONE_STATE, TelecomActions.ANSWER, TelecomActions.CALL};

    private List<String> missing(String[] permissions) {
        List<String> out = new ArrayList<>();
        for (String p : permissions) if (declared(p) && !Calls.granted(this, p)) out.add(p);
        return out;
    }

    private java.util.Set<String> declared;

    /** In the merged manifest: the store build has no contacts or call log (app/src/store/AndroidManifest.xml). */
    private boolean declared(String permission) {
        if (declared == null) {
            declared = new java.util.HashSet<>();
            try {
                String[] all = getPackageManager().getPackageInfo(getPackageName(),
                        android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions;
                if (all != null) declared.addAll(java.util.Arrays.asList(all));
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
                // our own package: always there
            }
        }
        return declared.contains(permission);
    }

    /** One permission's row: its name, whether it is granted, and a button to grant it. */
    private void permission(int label, String[] permissions) {
        boolean any = false;
        for (String p : permissions) any |= declared(p);
        if (!any) return;
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        List<String> ask = missing(permissions);
        TextView t = text(getString(label) + (ask.isEmpty() ? " ✓" : ""), 15, false);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!ask.isEmpty()) {
            Button grant = new Button(this);
            grant.setText(R.string.perm_grant);
            grant.setOnClickListener(v -> {
                // Asked and refused twice: Android does not ask again, its settings do.
                boolean blocked = false;
                for (String p : ask) blocked |= !shouldShowRequestPermissionRationale(p) && asked(p);
                if (blocked) openAppSettings();
                else {
                    for (String p : ask) markAsked(p);
                    requestPermissions(ask.toArray(new String[0]), REQUEST_ONE);
                }
            });
            row.addView(grant);
        }
        list.addView(row);
    }

    private boolean asked(String p) {
        return Otsvet.prefs(this).getBoolean("asked:" + p, false);
    }

    private void markAsked(String p) {
        Otsvet.prefs(this).edit().putBoolean("asked:" + p, true).apply();
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } catch (RuntimeException ignored) {
        }
    }

    /** Who is calling from the dialer's notification ({@link CallNotes}): Android's notification access. */
    private void notesRow() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        boolean on = CallNotes.enabled(this);
        row.addView(text(getString(R.string.calls_notes) + (on ? " ✓" : ""), 15, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!on) {
            Button b = new Button(this);
            b.setText(R.string.calls_notes_off);
            b.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle(R.string.calls_notes_title)
                    .setMessage(R.string.calls_notes_text)
                    .setPositiveButton(R.string.calls_notes_agree, (d, w) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                        } catch (RuntimeException ignored) {
                        }
                    })
                    .setNegativeButton(R.string.calls_no, null).show());
            row.addView(b);
        }
        list.addView(row);
    }

    /** A paired computer: its name, whether it is connected, its setting, Bluetooth, Forget. */
    private void computer(CallsHub hub, Gate.Computer c) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(8), 0, dp(8));
        box.addView(text(c.name.isEmpty() ? getString(R.string.calls_a_computer) : c.name, 17, true));
        box.addView(text(getString(Otsvet.connected(c.fp) ? R.string.main_connected : R.string.main_not_connected),
                13, false));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (hub != null) {
            Spinner modes = new Spinner(this);
            ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, new String[]{
                    getString(R.string.calls_mode_off), getString(R.string.calls_mode_notify),
                    getString(R.string.calls_mode_voice)});
            a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            modes.setAdapter(a);
            String now = hub.mode(c.fp, true);
            modes.setSelection(MODES.indexOf(now), false);
            modes.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    String want = MODES.get(position);
                    if (!want.equals(hub.mode(c.fp, true))) choose(hub, c, want);
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {
                }
            });
            row.addView(modes, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (CallsConsent.VOICE.equals(now) && Otsvet.connected(c.fp)) {
                Button bt = new Button(this);
                bt.setText(R.string.calls_pair_bt);
                bt.setOnClickListener(v -> {
                    hub.btWatch((state, detail) -> runOnUiThread(() -> Toast.makeText(this,
                            btText(c.name, state, detail), Toast.LENGTH_LONG).show()));
                    if (hub.btBegin(c.fp)) Calls.ticking(hub);
                    else Toast.makeText(this, getString(R.string.calls_bt_no_computer), Toast.LENGTH_LONG).show();
                });
                row.addView(bt);
            }
        }
        Button forget = new Button(this);
        forget.setText(R.string.main_forget);
        forget.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage(getString(R.string.main_forget_q, c.name))
                .setPositiveButton(R.string.main_forget, (d, w) -> {
                    ControlServer.gate(this).forget(c.fp);
                    Calls.refresh(this);   // the setting goes with the pairing (CallsConsent.keep)
                    render();
                })
                .setNegativeButton(R.string.calls_no, null).show());
        row.addView(forget);
        box.addView(row);
        list.addView(box);
    }

    private String btText(String name, String state, String detail) {
        switch (state) {
            case "pairing": return getString(R.string.calls_bt_pairing);
            case "confirm": return getString(R.string.calls_bt_confirm, name, detail);
            case "bonded": return getString(R.string.calls_bt_checking);
            case "connected": return getString(R.string.calls_bt_connected, name);
            default: return getString(R.string.calls_bt_failed, String.valueOf(detail));
        }
    }

    /**
     * The person picks a setting for a computer: less is set at once; more is explained first (who gets what), then
     * Android asks for the permissions it needs, then it is set.
     */
    private void choose(CallsHub hub, Gate.Computer c, String want) {
        if (CallsConsent.rank(want) <= CallsConsent.rank(hub.mode(c.fp, true))) {
            hub.set(c.fp, want);
            render();
            return;
        }
        boolean voice = CallsConsent.VOICE.equals(want);
        new AlertDialog.Builder(this).setTitle(getString(R.string.calls_why_title, c.name))
                .setMessage(getString(voice ? R.string.calls_why_voice : R.string.calls_why_notify, c.name))
                .setPositiveButton(R.string.calls_why_agree, (d, w) -> {
                    List<String> ask = missing(PHONE);
                    if (voice && Build.VERSION.SDK_INT >= 31 && !Calls.granted(this, BtRadio.CONNECT)) {
                        ask.add(BtRadio.CONNECT);
                    }
                    if (ask.isEmpty()) {
                        hub.set(c.fp, want);
                        render();
                        return;
                    }
                    pendingFp = c.fp;
                    pendingMode = want;
                    requestPermissions(ask.toArray(new String[0]), REQUEST_SETTING);
                })
                .setNegativeButton(R.string.calls_no, (d, w) -> render())
                .setOnCancelListener(d -> render())
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        CallsHub hub = Calls.hub(this);
        if (request == REQUEST_SETTING && hub != null && pendingFp != null) {
            if (Calls.granted(this, Calls.PHONE_STATE)) {
                hub.set(pendingFp, pendingMode);
            } else {
                Gate.Computer c = ControlServer.gate(this).get(pendingFp);
                Toast.makeText(this, getString(R.string.calls_need_state, c == null ? "" : c.name),
                        Toast.LENGTH_LONG).show();
            }
            pendingFp = null;
            pendingMode = null;
        }
        if (request == REQUEST_WHO && !Calls.granted(this, Calls.CALL_LOG) && !Calls.granted(this, Calls.CONTACTS)) {
            Toast.makeText(this, R.string.calls_who_denied, Toast.LENGTH_LONG).show();
        }
        Calls.refresh(this);
        render();
    }

    /** The phone's prompt, as a dialog while the app is in front. */
    private void showPrompt() {
        PairPrompt p = PairPrompt.current;
        if (p == promptShown) return;
        if (promptDialog != null) promptDialog.dismiss();
        promptDialog = null;
        promptShown = p;
        if (p == null || p.answered()) return;
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24), dp(8), dp(24), 0);
        body.addView(text(p.text(), 16, false));
        if (p.code != null) {
            TextView digits = text(p.codeSpaced(), 40, true);
            digits.setLetterSpacing(0.15f);
            digits.setGravity(Gravity.CENTER);
            digits.setPadding(0, dp(12), 0, dp(4));
            body.addView(digits);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(p.title()).setView(body).setCancelable(false)
                .setNegativeButton(R.string.pair_deny, (d, w) -> p.pressDeny());
        if (p.code == null) b.setPositiveButton(R.string.pair_allow, (d, w) -> p.pressAllow());
        promptDialog = b.show();
    }
}
