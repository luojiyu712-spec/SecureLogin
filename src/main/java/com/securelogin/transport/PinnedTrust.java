package com.securelogin.transport;

import java.security.cert.*;
import javax.net.ssl.X509TrustManager;

/** Trust anchor is the configured SPKI, or one explicitly approved by the player. */
final class PinnedTrust implements X509TrustManager {
    interface Confirm { boolean accept(String presented) throws Exception; }

    private final String original;
    private final Confirm confirm;
    volatile String presented;

    PinnedTrust(String original, Confirm confirm) {
        this.original = original;
        this.confirm = confirm;
    }

    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        if (chain == null || chain.length != 1) throw new CertificateException("Expected one SecureLogin identity certificate");
        X509Certificate cert = chain[0];
        cert.checkValidity();
        try {
            cert.verify(cert.getPublicKey());
            String pin = TlsIdentity.fingerprint(cert);
            if (!pin.equals(original) && !confirm.accept(pin)) throw new CertificateException("SecureLogin server identity not accepted");
            presented = pin;
        } catch (CertificateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new CertificateException("Cannot verify SecureLogin server identity", ex);
        }
    }

    @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        throw new CertificateException("Unexpected client certificate");
    }

    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
}
