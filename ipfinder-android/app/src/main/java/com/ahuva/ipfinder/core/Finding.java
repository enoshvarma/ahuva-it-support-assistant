package com.ahuva.ipfinder.core;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * One security finding about a device: what is wrong, the evidence, and how to fix it.
 * Findings are produced by {@link SecurityRules} (passive) and {@link CredentialAudit} (active, authorized).
 */
public class Finding {
    public final Severity severity;
    public final String category;     // e.g. "Exposed management", "Cleartext protocol"
    public final String title;        // short headline
    public final String detail;       // what was observed (evidence)
    public final String remediation;  // how to fix it
    public final int port;            // -1 when not port-specific

    public Finding(Severity severity, String category, String title, String detail, String remediation, int port) {
        this.severity = severity;
        this.category = category;
        this.title = title;
        this.detail = detail == null ? "" : detail;
        this.remediation = remediation == null ? "" : remediation;
        this.port = port;
    }

    public Finding(Severity severity, String category, String title, String detail, String remediation) {
        this(severity, category, title, detail, remediation, -1);
    }

    /** Stable key for de-duplication: same rule on the same port is the same finding. */
    public String key() {
        return category + "|" + title + "|" + port;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("severity", severity.name());
            o.put("category", category);
            o.put("title", title);
            if (!detail.isEmpty()) o.put("detail", detail);
            if (!remediation.isEmpty()) o.put("remediation", remediation);
            if (port >= 0) o.put("port", port);
        } catch (JSONException ignored) {
        }
        return o;
    }

    @Override public String toString() {
        return "[" + severity.label + "] " + title + (port >= 0 ? " (:" + port + ")" : "");
    }
}
