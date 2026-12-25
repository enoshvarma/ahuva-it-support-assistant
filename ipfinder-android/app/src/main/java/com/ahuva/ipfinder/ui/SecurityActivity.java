package com.ahuva.ipfinder.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ahuva.ipfinder.core.Device;
import com.ahuva.ipfinder.core.Exporter;
import com.ahuva.ipfinder.core.Finding;
import com.ahuva.ipfinder.core.IpUtils;
import com.ahuva.ipfinder.core.SecurityRules;
import com.ahuva.ipfinder.core.Severity;

import java.util.ArrayList;
import java.util.List;

/** Network-wide security overview: risk score, severity breakdown, every finding with its fix, and report export. */
public class SecurityActivity extends Activity implements ScanSession.Observer {
    private ScanSession session;
    private LinearLayout body;
    private ScrollView scroll;

    public static void open(Context c) {
        c.startActivity(new Intent(c, SecurityActivity.class));
    }

    @Override protected void onCreate(Bundle state) {
        Ui.applyTheme(this);
        super.onCreate(state);
        session = ScanSession.get(this);
        FrameLayout content = Ui.setupScreen(this, "Security", true);
        scroll = new ScrollView(this);
        body = Ui.column(this);
        int p = Ui.dp(this, 12);
        body.setPadding(p, p, p, Ui.dp(this, 24));
        scroll.addView(body);
        content.addView(scroll);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        session.addObserver(this);
        render();
    }

    @Override protected void onPause() {
        super.onPause();
        session.removeObserver(this);
    }

    @Override public void onScanChanged() {
        render();
    }

    private void render() {
        if (body == null) return;
        body.removeAllViews();
        List<Device> all = session.snapshot();
        List<Device> withFindings = new ArrayList<>();
        int[] counts = new int[Severity.values().length];
        boolean anyScanned = false;
        for (Device d : all) {
            synchronized (d) {
                if (d.securityScanned) anyScanned = true;
                if (!d.findings.isEmpty()) {
                    withFindings.add(d);
                    for (Finding f : d.findings) counts[f.severity.ordinal()]++;
                }
            }
        }
        int score = SecurityRules.riskScore(all);

        // Header card: score + severity pills + actions.
        LinearLayout head = Ui.card(this);
        LinearLayout scoreRow = Ui.row(this);
        TextView big = Ui.text(this, String.valueOf(score), 40, riskColor(score), true);
        scoreRow.addView(big);
        LinearLayout sc = Ui.column(this);
        sc.setPadding(Ui.dp(this, 12), 0, 0, 0);
        sc.addView(Ui.text(this, "Risk score / 100", 13, Ui.textSecondary(this), false));
        sc.addView(Ui.text(this, score == 0 ? (anyScanned ? "No issues found" : "Not yet assessed") : riskLabel(score), 16, Ui.textPrimary(this), true));
        scoreRow.addView(sc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(scoreRow);

        LinearLayout pills = Ui.row(this);
        pills.setPadding(0, Ui.dp(this, 10), 0, 0);
        addPill(pills, Severity.CRITICAL, counts[Severity.CRITICAL.ordinal()]);
        addPill(pills, Severity.HIGH, counts[Severity.HIGH.ordinal()]);
        addPill(pills, Severity.MEDIUM, counts[Severity.MEDIUM.ordinal()]);
        addPill(pills, Severity.LOW, counts[Severity.LOW.ordinal()]);
        head.addView(pills);
        body.addView(head, Ui.matchWrap());

        // Actions row.
        LinearLayout actions = Ui.row(this);
        actions.setPadding(0, Ui.dp(this, 10), 0, 0);
        boolean running = session.running && session.lastWasSecurity;
        Button run = Ui.button(this, running ? "Stop" : (anyScanned ? "Re-run security scan" : "Run security scan"), true);
        Ui.ripple(run, running ? Ui.DANGER : Ui.BRAND, Ui.dp(this, 12));
        run.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                runSecurity();
            }
        });
        actions.addView(run, Ui.margins(new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f), this, 0, 0, 8, 0));
        Button exp = Ui.button(this, "Report", false);
        exp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                exportReport();
            }
        });
        actions.addView(exp, new LinearLayout.LayoutParams(Ui.dp(this, 96), Ui.dp(this, 46)));
        body.addView(actions, Ui.matchWrap());

        if (session.running && session.lastWasSecurity) {
            body.addView(hint("Security scan in progress — " + session.stage + "…"));
        } else if (!anyScanned) {
            body.addView(hint("A security scan checks every device for exposed/legacy services, TLS and SMB weaknesses, "
                    + "and default SNMP community strings, then lists how to fix each one. It sends extra probes, so it takes a little longer than a normal scan."));
        }

        if (withFindings.isEmpty()) {
            if (anyScanned && !session.running)
                body.addView(hint("No security issues found on the " + all.size() + " device(s) scanned. Nice."));
            return;
        }

        body.addView(Ui.sectionTitle(this, "Findings by device"));
        for (final Device d : withFindings) {
            LinearLayout card = Ui.card(this);
            LinearLayout dr = Ui.row(this);
            String worst = d.worstSeverity() != null ? d.worstSeverity().label : "";
            dr.addView(severityDot(d.worstSeverity()));
            LinearLayout dc = Ui.column(this);
            dc.setPadding(Ui.dp(this, 10), 0, 0, 0);
            String name = d.displayName();
            dc.addView(Ui.text(this, name.isEmpty() ? d.ip : name, 16, Ui.textPrimary(this), true));
            dc.addView(Ui.mono(this, d.ip + "  ·  " + d.findings.size() + " finding" + (d.findings.size() == 1 ? "" : "s"), 12, Ui.textSecondary(this)));
            dr.addView(dc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView go = Ui.text(this, "›", 22, Ui.textSecondary(this), true);
            dr.addView(go);
            dr.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    DeviceActivity.open(SecurityActivity.this, d.ip);
                }
            });
            card.addView(dr);
            List<Finding> fs;
            synchronized (d) {
                fs = new ArrayList<>(d.findings);
            }
            for (Finding f : fs) {
                card.addView(Ui.spacer(this, 8));
                card.addView(findingView(f));
            }
            body.addView(card, Ui.margins(Ui.matchWrap(), this, 0, 0, 0, 10));
        }
    }

    private View findingView(Finding f) {
        LinearLayout col = Ui.column(this);
        col.setBackground(Ui.round(Ui.surfaceAlt(this), Ui.dp(this, 10)));
        int p = Ui.dp(this, 10);
        col.setPadding(p, p, p, p);
        LinearLayout top = Ui.row(this);
        TextView sev = Ui.text(this, f.severity.label.toUpperCase(java.util.Locale.US), 11, 0xFFFFFFFF, true);
        sev.setPadding(Ui.dp(this, 7), Ui.dp(this, 2), Ui.dp(this, 7), Ui.dp(this, 2));
        sev.setBackground(Ui.round(f.severity.color, Ui.dp(this, 6)));
        top.addView(sev);
        TextView title = Ui.text(this, "  " + f.title + (f.port >= 0 ? "  :" + f.port : ""), 15, Ui.textPrimary(this), true);
        top.addView(title);
        col.addView(top);
        if (!f.detail.isEmpty()) {
            TextView dt = Ui.text(this, f.detail, 13, Ui.textSecondary(this), false);
            dt.setPadding(0, Ui.dp(this, 4), 0, 0);
            col.addView(dt);
        }
        if (!f.remediation.isEmpty()) {
            TextView fix = Ui.text(this, "\u2713 Fix: " + f.remediation, 13, Ui.isLight(this) ? 0xFF1B7A43 : 0xFF57C98A, false);
            fix.setPadding(0, Ui.dp(this, 5), 0, 0);
            col.addView(fix);
        }
        return col;
    }

    private View severityDot(Severity s) {
        TextView t = Ui.text(this, s != null ? s.badge() : "?", 13, 0xFFFFFFFF, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.oval(s != null ? s.color : 0xFF8A9099));
        t.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30)));
        return t;
    }

    private void addPill(LinearLayout row, Severity s, int n) {
        TextView t = Ui.text(this, s.label + " " + n, 13, 0xFFFFFFFF, true);
        t.setPadding(Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 10), Ui.dp(this, 5));
        t.setBackground(Ui.round(n > 0 ? s.color : 0xFF5F6368, Ui.dp(this, 16)));
        t.setAlpha(n > 0 ? 1f : 0.5f);
        row.addView(t, Ui.margins(Ui.wrap(), this, 0, 0, 6, 0));
    }

    private TextView hint(String s) {
        TextView t = Ui.text(this, s, 14, Ui.textSecondary(this), false);
        t.setLineSpacing(0, 1.25f);
        t.setPadding(Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4), 0);
        return t;
    }

    private static int riskColor(int score) {
        if (score >= 70) return Severity.CRITICAL.color;
        if (score >= 40) return Severity.HIGH.color;
        if (score >= 15) return Severity.MEDIUM.color;
        if (score > 0) return Severity.LOW.color;
        return 0xFF2EB67D;
    }

    private static String riskLabel(int score) {
        if (score >= 70) return "Critical exposure";
        if (score >= 40) return "High risk";
        if (score >= 15) return "Moderate risk";
        return "Low risk";
    }

    private void runSecurity() {
        if (session.running) {
            session.stop();
            render();
            return;
        }
        final String range = session.range;
        if (range == null) {
            Ui.toast(this, "Run a scan from the main screen first, then re-run it here with security checks.");
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                List<Long> targets;
                try {
                    targets = IpUtils.parseTargets(range);
                } catch (Exception e) {
                    return;
                }
                final List<Long> t = targets;
                final NetInfo.Iface f = ifaceFor(t);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        session.start(range, t, f, true);
                        render();
                    }
                });
            }
        }).start();
    }

    private NetInfo.Iface ifaceFor(List<Long> targets) {
        if (targets.isEmpty()) return null;
        long first = targets.get(0);
        for (NetInfo.Iface f : NetInfo.interfaces(this)) {
            long mask = IpUtils.maskOf(Math.max(f.prefix, 8));
            if ((IpUtils.toLong(f.ip) & mask) == (first & mask)) return f;
        }
        return null;
    }

    private void exportReport() {
        final List<Device> list = session.snapshot();
        if (Exporter.countFindings(list) == 0) {
            Ui.toast(this, "No findings to export yet.");
            return;
        }
        final String[] fmts = {Exporter.HTML, Exporter.CSV, Exporter.JSON, Exporter.TXT};
        String[] labels = {"HTML report", "CSV (Excel)", "JSON", "Plain text"};
        final int[] chosen = {0};
        new AlertDialog.Builder(this).setTitle("Security report")
                .setSingleChoiceItems(labels, 0, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { chosen[0] = w; }
                })
                .setPositiveButton("Share", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            String fmt = fmts[chosen[0]];
                            String name = Exporter.securityFileName(fmt);
                            Uri uri = ExportProvider.write(SecurityActivity.this, name, Exporter.securityReport(list, fmt, String.valueOf(session.range)));
                            Intent i = new Intent(Intent.ACTION_SEND);
                            i.setType(Exporter.mime(fmt));
                            i.putExtra(Intent.EXTRA_STREAM, uri);
                            i.putExtra(Intent.EXTRA_SUBJECT, "Security audit " + session.range);
                            i.setClipData(android.content.ClipData.newRawUri(name, uri));
                            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(Intent.createChooser(i, "Share security report"));
                        } catch (Exception e) {
                            Ui.toast(SecurityActivity.this, "Export failed: " + e.getMessage());
                        }
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    @Override public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "About security checks");
        return true;
    }

    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) { finish(); return true; }
        if (item.getItemId() == 1) {
            new AlertDialog.Builder(this).setTitle("About the security checks")
                    .setMessage("Passive checks flag exposed, legacy or unauthenticated services from what the scan already saw.\n\n"
                            + "Active checks (enabled during a security scan) add: TLS inspection (protocol, cipher, certificate, legacy TLS 1.0/1.1), "
                            + "SMBv1 detection, and SNMP default-community testing.\n\n"
                            + "The default-credential audit (per device) is separate and only runs after you confirm you're authorized to test the network.\n\n"
                            + "Everything runs locally and only against the addresses you scan.")
                    .setPositiveButton("OK", null).show();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
