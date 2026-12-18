package com.techgenius.tvoslauncher;

import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;

final class NetErrors {
    static final String CLOCK_ERROR = "clock_error";

    private NetErrors() {
    }

    static boolean isCertificateTimeError(Throwable error) {
        Throwable cur = error;
        while (cur != null) {
            if (cur instanceof CertificateNotYetValidException || cur instanceof CertificateExpiredException) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(java.util.Locale.US);
                if (lower.contains("certificate") && (lower.contains("not yet valid") || lower.contains("expired"))) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }
}
