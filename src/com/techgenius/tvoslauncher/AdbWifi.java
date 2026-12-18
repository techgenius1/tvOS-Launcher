package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Pure-Java Android 11+ ADB Wireless Debugging (ADB WiFi) client:
 *  - NSD (mDNS) discovery for _adb-tls-pairing._tcp. and _adb-tls-connect._tcp.
 *  - Self-signed X.509v3 certificate generated from LocalAdb's persistent RSA KeyPair
 *  - BoringSSL-exact SPAKE2 over Ed25519 + HKDF-SHA256 + AES-128-GCM PeerInfo pairing over TLS 1.3
 *  - A_STLS socket upgrade to TLS 1.3 for executing normal ADB commands over Wireless Debugging
 *  - Interactive Pairing UI & step-by-step Chromecast with Google TV / Android 14 instructions
 */
final class AdbWifi {

    static final String SERVICE_PAIRING = "_adb-tls-pairing._tcp.";
    static final String SERVICE_CONNECT = "_adb-tls-connect._tcp.";

    private static final String PREF = "adb_state";
    private static final String KEY_WIFI_PAIRED = "wifi_paired";
    private static final String KEY_WIFI_HOST = "wifi_host";
    private static final String KEY_WIFI_CONNECT_PORT = "wifi_connect_port";
    private static final String KEY_WIFI_GUID = "wifi_guid";

    private static final int PEER_INFO_SIZE = 8192;
    private static final byte PEER_TYPE_RSA_PUB_KEY = 0;
    private static final byte PEER_TYPE_DEVICE_GUID = 1;
    private static final byte PKT_VERSION = 1;
    private static final byte PKT_TYPE_SPAKE2 = 0;
    private static final byte PKT_TYPE_PEER_INFO = 1;
    private static final String TLS_EXPORT_LABEL = "adb-label\0";
    private static final int TLS_EXPORT_LEN = 64;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile X509Certificate cachedCert;

    interface PairCallback {
        void onResult(boolean success, String detail);
    }

    static final class Endpoint {
        final String host;
        final int port;

        Endpoint(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    private AdbWifi() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static boolean isSupported() {
        return Build.VERSION.SDK_INT >= 30;
    }

    static boolean isWifiPaired(Context c) {
        return c != null && prefs(c).getBoolean(KEY_WIFI_PAIRED, false);
    }

    static void setWifiPaired(Context c, boolean paired) {
        if (c == null) return;
        prefs(c).edit().putBoolean(KEY_WIFI_PAIRED, paired).apply();
    }

    static String getSavedWifiHost(Context c) {
        if (c == null) return "127.0.0.1";
        String h = prefs(c).getString(KEY_WIFI_HOST, "").trim();
        return h.isEmpty() ? "127.0.0.1" : h;
    }

    static int getSavedConnectPort(Context c) {
        if (c == null) return -1;
        return prefs(c).getInt(KEY_WIFI_CONNECT_PORT, -1);
    }

    static void saveConnectEndpoint(Context c, String host, int port) {
        if (c == null) return;
        SharedPreferences.Editor ed = prefs(c).edit();
        if (host != null && !host.trim().isEmpty()) ed.putString(KEY_WIFI_HOST, host.trim());
        if (port > 0 && port <= 65535) ed.putInt(KEY_WIFI_CONNECT_PORT, port);
        ed.apply();
    }

    static boolean isWirelessDebuggingSettingEnabled(Context c) {
        if (c == null) return false;
        try {
            return Settings.Global.getInt(c.getContentResolver(), "adb_wifi_enabled", 0) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // =========================================================================
    // NSD (mDNS) DISCOVERY FOR WIRELESS DEBUGGING CONNECT & PAIRING PORTS
    // =========================================================================

    static Endpoint discoverServiceSync(Context c, final String serviceType, int timeoutMs) {
        if (c == null || Build.VERSION.SDK_INT < 23) return null;
        final NsdManager nsd;
        try {
            nsd = (NsdManager) c.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        } catch (Throwable ignored) {
            return null;
        }
        if (nsd == null) return null;

        final Endpoint[] found = {null};
        final CountDownLatch latch = new CountDownLatch(1);
        final NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String st, int err) { latch.countDown(); }
            @Override public void onStopDiscoveryFailed(String st, int err) { }
            @Override public void onDiscoveryStarted(String st) { }
            @Override public void onDiscoveryStopped(String st) { }
            @Override public void onServiceLost(NsdServiceInfo info) { }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                if (found[0] != null || info == null) return;
                try {
                    nsd.resolveService(info, new NsdManager.ResolveListener() {
                        @Override public void onResolveFailed(NsdServiceInfo si, int err) { }

                        @Override
                        public void onServiceResolved(NsdServiceInfo si) {
                            if (found[0] != null || si == null) return;
                            InetAddress addr = si.getHost();
                            int port = si.getPort();
                            if (addr != null && port > 0) {
                                String ip = addr.getHostAddress();
                                if (ip != null && !ip.isEmpty()) {
                                    found[0] = new Endpoint(ip, port);
                                    latch.countDown();
                                }
                            }
                        }
                    });
                } catch (Throwable ignored) { }
            }
        };

        try {
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener);
            latch.await(Math.max(400, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        } finally {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (Throwable ignored) { }
        }
        return found[0];
    }

    /**
     * Resolves an active Wireless Debugging connect endpoint (host + dynamic TLS port):
     * 1) Saved connect port on 127.0.0.1 / saved host (fast TCP probe)
     * 2) Live mDNS discovery of _adb-tls-connect._tcp.
     */
    static Endpoint resolveConnectEndpoint(Context c, int probeTimeoutMs) {
        if (c == null) return null;
        int savedPort = getSavedConnectPort(c);
        String savedHost = getSavedWifiHost(c);
        if (savedPort > 0) {
            if (isTcpOpen("127.0.0.1", savedPort, probeTimeoutMs)) {
                return new Endpoint("127.0.0.1", savedPort);
            }
            if (!"127.0.0.1".equals(savedHost) && isTcpOpen(savedHost, savedPort, probeTimeoutMs)) {
                return new Endpoint(savedHost, savedPort);
            }
        }
        Endpoint discovered = discoverServiceSync(c, SERVICE_CONNECT, 1800);
        if (discovered != null && discovered.port > 0) {
            String hostToUse = isTcpOpen("127.0.0.1", discovered.port, probeTimeoutMs)
                    ? "127.0.0.1" : discovered.host;
            saveConnectEndpoint(c, hostToUse, discovered.port);
            return new Endpoint(hostToUse, discovered.port);
        }
        return null;
    }

    private static boolean isTcpOpen(String host, int port, int timeoutMs) {
        if (host == null || host.isEmpty() || port <= 0) return false;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), Math.max(200, timeoutMs));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // =========================================================================
    // TLS 1.3 CONTEXT & SELF-SIGNED X.509v3 CERTIFICATE (PURE JAVA DER)
    // =========================================================================

    static synchronized X509Certificate getOrCreateCert(KeyPair kp) throws Exception {
        if (cachedCert != null) return cachedCert;
        byte[] tbs = buildTbsCertificate(kp);
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sigBytes = sig.sign();

        ByteArrayOutputStream certSeq = new ByteArrayOutputStream();
        certSeq.write(tbs);
        certSeq.write(derSeq(derOid(new byte[]{0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b}),
                new byte[]{0x05, 0x00})); // sha256WithRSAEncryption + NULL
        certSeq.write(derBitString(sigBytes));
        byte[] der = derTag(0x30, certSeq.toByteArray());

        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        cachedCert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der));
        return cachedCert;
    }

    private static byte[] buildTbsCertificate(KeyPair kp) throws Exception {
        ByteArrayOutputStream tbs = new ByteArrayOutputStream();
        // [0] EXPLICIT Version v3 (2)
        tbs.write(derTag(0xA0, derInt(BigInteger.valueOf(2))));
        // Serial number (positive random 64-bit)
        byte[] ser = new byte[8];
        new SecureRandom().nextBytes(ser);
        ser[0] &= 0x7F;
        if (ser[0] == 0) ser[0] = 1;
        tbs.write(derInt(new BigInteger(1, ser)));
        // Signature Algorithm: sha256WithRSAEncryption
        tbs.write(derSeq(derOid(new byte[]{0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b}),
                new byte[]{0x05, 0x00}));
        // Issuer & Subject: CN=tvOS Launcher
        byte[] cnAttr = derSeq(derOid(new byte[]{0x55, 0x04, 0x03}),
                derTag(0x0C, "tvOS Launcher".getBytes(StandardCharsets.UTF_8)));
        byte[] name = derSeq(derTag(0x31, cnAttr));
        tbs.write(name); // Issuer
        // Validity: 2020-01-01 to 2049-12-31 (UTCTime)
        tbs.write(derSeq(
                derTag(0x17, "200101000000Z".getBytes(StandardCharsets.US_ASCII)),
                derTag(0x17, "491231235959Z".getBytes(StandardCharsets.US_ASCII))));
        tbs.write(name); // Subject
        // SubjectPublicKeyInfo (already valid DER from Java RSAPublicKey.getEncoded())
        tbs.write(kp.getPublic().getEncoded());
        return derTag(0x30, tbs.toByteArray());
    }

    private static byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else if (len < 65536) {
            out.write(0x82);
            out.write((len >>> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(0x83);
            out.write((len >>> 16) & 0xFF);
            out.write((len >>> 8) & 0xFF);
            out.write(len & 0xFF);
        }
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static byte[] derSeq(byte[]... parts) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] p : parts) b.write(p);
        return derTag(0x30, b.toByteArray());
    }

    private static byte[] derOid(byte[] oidBytes) {
        return derTag(0x06, oidBytes);
    }

    private static byte[] derInt(BigInteger v) {
        return derTag(0x02, v.toByteArray());
    }

    private static byte[] derBitString(byte[] bytes) {
        byte[] content = new byte[bytes.length + 1];
        content[0] = 0; // 0 unused bits
        System.arraycopy(bytes, 0, content, 1, bytes.length);
        return derTag(0x03, content);
    }

    static SSLContext buildAdbSslContext(final KeyPair kp) throws Exception {
        final X509Certificate cert = getOrCreateCert(kp);
        final X509Certificate[] chain = new X509Certificate[]{cert};

        X509ExtendedKeyManager km = new X509ExtendedKeyManager() {
            @Override public String[] getClientAliases(String keyType, Principal[] issuers) { return new String[]{"adb"}; }
            @Override public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) { return "adb"; }
            @Override public String[] getServerAliases(String keyType, Principal[] issuers) { return null; }
            @Override public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) { return null; }
            @Override public X509Certificate[] getCertificateChain(String alias) { return chain; }
            @Override public PrivateKey getPrivateKey(String alias) { return kp.getPrivate(); }
        };

        X509TrustManager tm = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String authType) { }
            @Override public void checkServerTrusted(X509Certificate[] c, String authType) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };

        SSLContext ctx;
        try {
            ctx = SSLContext.getInstance("TLSv1.3");
        } catch (Throwable ignored) {
            ctx = SSLContext.getInstance("TLS");
        }
        ctx.init(new KeyManager[]{km}, new TrustManager[]{tm}, new SecureRandom());
        return ctx;
    }

    /** Upgrades an open plain TCP socket to TLS 1.3 after the ADB A_STLS handshake. */
    static SSLSocket upgradeSocketToTls(KeyPair kp, Socket plainSocket, String host, int port) throws Exception {
        SSLContext ctx = buildAdbSslContext(kp);
        SSLSocket ssl = (SSLSocket) ctx.getSocketFactory().createSocket(plainSocket, host, port, true);
        ssl.setUseClientMode(true);
        try {
            ssl.setEnabledProtocols(new String[]{"TLSv1.3"});
        } catch (Throwable ignored) {
            // Fall back to default enabled protocols if TLSv1.3 string differs
        }
        ssl.startHandshake();
        return ssl;
    }

    /** Exports 64-byte RFC 5705 TLS keying material with label "adb-label\0" (API 31+ SDK / API 30 Conscrypt). */
    private static byte[] exportAdbKeyingMaterial(SSLSocket sock) throws Exception {
        if (Build.VERSION.SDK_INT >= 31) {
            byte[] res = Api31SslHelper.exportKeyingMaterial(sock, TLS_EXPORT_LABEL, null, TLS_EXPORT_LEN);
            if (res != null && res.length == TLS_EXPORT_LEN) return res;
        }
        // Fallback for Android 11 (API 30) via Conscrypt
        String[] classNames = {
            "com.android.org.conscrypt.Conscrypt",
            "org.conscrypt.Conscrypt"
        };
        for (String cn : classNames) {
            try {
                Class<?> cls = Class.forName(cn);
                java.lang.reflect.Method m = cls.getMethod(
                        "exportKeyingMaterial", SSLSocket.class, String.class, byte[].class, int.class);
                Object r = m.invoke(null, sock, TLS_EXPORT_LABEL, null, TLS_EXPORT_LEN);
                if (r instanceof byte[] && ((byte[]) r).length == TLS_EXPORT_LEN) {
                    return (byte[]) r;
                }
            } catch (Throwable ignored) { }
        }
        throw new Exception("TLS exportKeyingMaterial requires Android 11+");
    }

    private static final class Api31SslHelper {
        static byte[] exportKeyingMaterial(SSLSocket s, String label, byte[] ctx, int len) throws Exception {
            if (Build.VERSION.SDK_INT >= 31) {
                return android.net.ssl.SSLSockets.exportKeyingMaterial(s, label, ctx, len);
            }
            return null;
        }
    }

    // =========================================================================
    // BORINGSSL-EXACT SPAKE2 ON ED25519 + HKDF-SHA256 + AES-128-GCM
    // =========================================================================

    private static final class Ed25519Spake2 {
        private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
        private static final BigInteger L = BigInteger.ONE.shiftLeft(252)
                .add(new BigInteger("27742317777372353535851937790883648493"));
        private static final BigInteger D = BigInteger.valueOf(-121665)
                .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
        private static final BigInteger D2 = D.shiftLeft(1).mod(P);
        private static final BigInteger SQRT_M1 = BigInteger.valueOf(2)
                .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P);
        private static final BigInteger EXP_P5_8 = P.subtract(BigInteger.valueOf(5)).shiftRight(3);

        // Ed25519 base point B
        private static final Pt BASE = Pt.fromAffine(
                new BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
                BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P));

        // BoringSSL SPAKE2 M & N points (verbatim from BoringSSL crypto/curve25519/spake25519.cc)
        private static final Pt POINT_M = Pt.fromAffine(
                new BigInteger("31406539342727633121250288103050113562375374900226415211311216773867585644232"),
                new BigInteger("21177308356423958466833845032658859666296341766942662650232962324899758529114"));
        private static final Pt POINT_N = Pt.fromAffine(
                new BigInteger("49918732221787544735331783592030787422991506689877079631459872391322455579424"),
                new BigInteger("54629554431565467720832445949441049581317094546788069926228343916274969994000"));

        // Exact C++ sizeof() byte arrays INCLUDING trailing NUL terminator (adb pairing_auth.cpp)
        private static final byte[] CLIENT_NAME = "adb pair client\0".getBytes(StandardCharsets.US_ASCII);
        private static final byte[] SERVER_NAME = "adb pair server\0".getBytes(StandardCharsets.US_ASCII);

        private final BigInteger privateKey;
        private final BigInteger passwordScalar;
        private final byte[] passwordHash;
        private final byte[] myMsg;

        Ed25519Spake2(byte[] password) throws Exception {
            byte[] rand = new byte[64];
            new SecureRandom().nextBytes(rand);
            // x25519_sc_reduce + left_shift_3
            this.privateKey = fromLittleEndianUnsigned(rand).mod(L).shiftLeft(3);

            MessageDigest sha512 = MessageDigest.getInstance("SHA-512");
            this.passwordHash = sha512.digest(password);
            BigInteger w = fromLittleEndianUnsigned(this.passwordHash).mod(L);
            // BoringSSL password_scalar multiple-of-8 cofactor clearing hack (spake25519.cc lines 409-431)
            if (w.testBit(0)) w = w.add(L);
            if (w.testBit(1)) w = w.add(L.shiftLeft(1));
            if (w.testBit(2)) w = w.add(L.shiftLeft(2));
            this.passwordScalar = w;

            // P* = privateKey * B + passwordScalar * M
            Pt p = BASE.mul(this.privateKey);
            Pt mask = POINT_M.mul(this.passwordScalar);
            this.myMsg = p.add(mask).toBytes();
        }

        byte[] getMyMsg() {
            return myMsg;
        }

        byte[] processServerMsg(byte[] theirMsg) throws Exception {
            if (theirMsg == null || theirMsg.length != 32) {
                throw new Exception("Invalid SPAKE2 message size");
            }
            Pt qStar = Pt.fromBytes(theirMsg);
            if (qStar == null) {
                throw new Exception("Invalid Ed25519 point from server");
            }
            Pt peersMask = POINT_N.mul(this.passwordScalar);
            Pt q = qStar.add(peersMask.negate());
            byte[] dhShared = q.mul(this.privateKey).toBytes();

            MessageDigest sha512 = MessageDigest.getInstance("SHA-512");
            updateLenPrefixed(sha512, CLIENT_NAME);
            updateLenPrefixed(sha512, SERVER_NAME);
            updateLenPrefixed(sha512, myMsg);
            updateLenPrefixed(sha512, theirMsg);
            updateLenPrefixed(sha512, dhShared);
            updateLenPrefixed(sha512, passwordHash);
            return sha512.digest();
        }

        private static void updateLenPrefixed(MessageDigest md, byte[] data) {
            byte[] lenLe = new byte[8];
            long l = data.length;
            for (int i = 0; i < 8; i++) {
                lenLe[i] = (byte) (l & 0xFF);
                l >>>= 8;
            }
            md.update(lenLe);
            md.update(data);
        }

        private static BigInteger fromLittleEndianUnsigned(byte[] le) {
            byte[] be = new byte[le.length];
            for (int i = 0; i < le.length; i++) be[i] = le[le.length - 1 - i];
            return new BigInteger(1, be);
        }

        private static final class Pt {
            final BigInteger x, y, z, t;
            static final Pt IDENTITY = new Pt(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);

            Pt(BigInteger x, BigInteger y, BigInteger z, BigInteger t) {
                this.x = x;
                this.y = y;
                this.z = z;
                this.t = t;
            }

            static Pt fromAffine(BigInteger ax, BigInteger ay) {
                return new Pt(ax.mod(P), ay.mod(P), BigInteger.ONE, ax.multiply(ay).mod(P));
            }

            Pt negate() {
                return new Pt(P.subtract(x).mod(P), y, z, P.subtract(t).mod(P));
            }

            Pt add(Pt o) {
                BigInteger a = y.subtract(x).multiply(o.y.subtract(o.x)).mod(P);
                BigInteger b = y.add(x).multiply(o.y.add(o.x)).mod(P);
                BigInteger c = D2.multiply(t).multiply(o.t).mod(P);
                BigInteger d = z.multiply(o.z).shiftLeft(1).mod(P);
                BigInteger e = b.subtract(a).mod(P);
                BigInteger f = d.subtract(c).mod(P);
                BigInteger g = d.add(c).mod(P);
                BigInteger h = b.add(a).mod(P);
                return new Pt(
                        e.multiply(f).mod(P),
                        g.multiply(h).mod(P),
                        f.multiply(g).mod(P),
                        e.multiply(h).mod(P));
            }

            Pt mul(BigInteger k) {
                Pt res = IDENTITY;
                Pt base = this;
                int bits = k.bitLength();
                for (int i = 0; i < bits; i++) {
                    if (k.testBit(i)) res = res.add(base);
                    base = base.add(base);
                }
                return res;
            }

            byte[] toBytes() {
                BigInteger zInv = z.modInverse(P);
                BigInteger ax = x.multiply(zInv).mod(P);
                BigInteger ay = y.multiply(zInv).mod(P);
                byte[] be = ay.toByteArray();
                byte[] le = new byte[32];
                int n = Math.min(32, be.length);
                for (int i = 0; i < n; i++) le[i] = be[be.length - 1 - i];
                if (ax.testBit(0)) le[31] |= (byte) 0x80;
                return le;
            }

            static Pt fromBytes(byte[] enc) {
                byte[] copy = Arrays.copyOf(enc, 32);
                int sign = (copy[31] >>> 7) & 1;
                copy[31] &= 0x7F;
                BigInteger ay = fromLittleEndianUnsigned(copy);
                if (ay.compareTo(P) >= 0) return null;
                BigInteger y2 = ay.multiply(ay).mod(P);
                BigInteger u = y2.subtract(BigInteger.ONE).mod(P);
                BigInteger v = D.multiply(y2).add(BigInteger.ONE).mod(P);
                BigInteger v3 = v.multiply(v).mod(P).multiply(v).mod(P);
                BigInteger v7 = v3.multiply(v3).mod(P).multiply(v).mod(P);
                BigInteger ax = u.multiply(v3).mod(P).multiply(u.multiply(v7).mod(P).modPow(EXP_P5_8, P)).mod(P);
                BigInteger vx2 = v.multiply(ax).mod(P).multiply(ax).mod(P);
                if (!vx2.equals(u)) {
                    if (vx2.equals(P.subtract(u).mod(P))) {
                        ax = ax.multiply(SQRT_M1).mod(P);
                    } else {
                        return null;
                    }
                }
                if (ax.signum() == 0 && sign == 1) return null;
                if ((ax.testBit(0) ? 1 : 0) != sign) {
                    ax = P.subtract(ax).mod(P);
                }
                return fromAffine(ax, ay);
            }
        }
    }

    private static byte[] hkdfSha256Aes128Key(byte[] ikm) throws Exception {
        byte[] info = "adb pairing_auth aes-128-gcm key".getBytes(StandardCharsets.US_ASCII);
        Mac extract = Mac.getInstance("HmacSHA256");
        extract.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = extract.doFinal(ikm);

        Mac expand = Mac.getInstance("HmacSHA256");
        expand.init(new SecretKeySpec(prk, "HmacSHA256"));
        expand.update(info);
        expand.update((byte) 1);
        byte[] okm = expand.doFinal();
        return Arrays.copyOf(okm, 16);
    }

    private static byte[] makeNonce12(long seq) {
        byte[] nonce = new byte[12];
        ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).putLong(0, seq);
        return nonce;
    }

    // =========================================================================
    // WIRELESS DEBUGGING PAIRING (adb pair host:port code)
    // =========================================================================

    static void pairAsync(final Context c, final String host, final int port,
                          final String pairingCode, final PairCallback cb) {
        new Thread(() -> {
            try {
                String guid = pairBlocking(c, host, port, pairingCode);
                if (cb != null) MAIN.post(() -> cb.onResult(true, guid));
            } catch (Throwable t) {
                android.util.Log.w("tvOSLauncher", "ADB WiFi pair failed on " + host + ":" + port, t);
                final String err = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                if (cb != null) MAIN.post(() -> cb.onResult(false, err));
            }
        }, "adb-wifi-pair").start();
    }

    static String pairBlocking(Context c, String host, int port, String pairingCode) throws Exception {
        if (!isSupported()) {
            throw new Exception("Wireless Debugging requires Android 11 or newer");
        }
        String cleanCode = pairingCode == null ? "" : pairingCode.replaceAll("\\s+", "");
        if (cleanCode.isEmpty()) throw new Exception("Empty pairing code");
        if (port <= 0 || port > 65535) throw new Exception("Invalid pairing port");
        String targetHost = (host == null || host.trim().isEmpty()) ? "127.0.0.1" : host.trim();

        KeyPair kp = LocalAdb.getOrCreateKeyPair(c);
        SSLContext sslCtx = buildAdbSslContext(kp);

        // Try targetHost first; if TCP connect fails, also try 127.0.0.1 / local LAN IP fallback.
        String[] candidates;
        if ("127.0.0.1".equals(targetHost)) {
            String lan = LocalAdb.localLanIp();
            candidates = (lan != null && !lan.isEmpty() && !"127.0.0.1".equals(lan))
                    ? new String[]{"127.0.0.1", lan} : new String[]{"127.0.0.1"};
        } else {
            candidates = new String[]{targetHost, "127.0.0.1"};
        }

        Socket raw = null;
        String connectedHost = targetHost;
        Exception lastConnectErr = null;
        for (String cand : candidates) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(cand, port), 5000);
                raw = s;
                connectedHost = cand;
                break;
            } catch (Exception e) {
                lastConnectErr = e;
                try { s.close(); } catch (Throwable ignored) { }
            }
        }
        if (raw == null) {
            throw (lastConnectErr != null ? lastConnectErr : new Exception("Could not connect to " + targetHost + ":" + port));
        }

        try (Socket sock = raw) {
            sock.setTcpNoDelay(true);
            sock.setSoTimeout(15000);

            try (SSLSocket ssl = (SSLSocket) sslCtx.getSocketFactory().createSocket(sock, connectedHost, port, true)) {
                ssl.setUseClientMode(true);
                try {
                    ssl.setEnabledProtocols(new String[]{"TLSv1.3"});
                } catch (Throwable ignored) { }
                ssl.startHandshake();

                byte[] exported = exportAdbKeyingMaterial(ssl);
                byte[] codeBytes = cleanCode.getBytes(StandardCharsets.UTF_8);
                byte[] password = new byte[codeBytes.length + exported.length];
                System.arraycopy(codeBytes, 0, password, 0, codeBytes.length);
                System.arraycopy(exported, 0, password, codeBytes.length, exported.length);

                Ed25519Spake2 spake = new Ed25519Spake2(password);
                DataInputStream in = new DataInputStream(ssl.getInputStream());
                OutputStream out = ssl.getOutputStream();

                // 1) Exchange SPAKE2_MSG
                writePairingPacket(out, PKT_TYPE_SPAKE2, spake.getMyMsg());
                byte[] theirSpake = readPairingPacket(in, PKT_TYPE_SPAKE2);
                byte[] spakeKey = spake.processServerMsg(theirSpake);
                byte[] aesKey = hkdfSha256Aes128Key(spakeKey);
                SecretKeySpec keySpec = new SecretKeySpec(aesKey, "AES");

                // 2) Encrypt & send client PeerInfo (ADB RSA Public Key)
                byte[] peerInfo = new byte[PEER_INFO_SIZE];
                peerInfo[0] = PEER_TYPE_RSA_PUB_KEY;
                byte[] pubKeyBytes = LocalAdb.encodeAndroidRsaPublicKey((RSAPublicKey) kp.getPublic());
                System.arraycopy(pubKeyBytes, 0, peerInfo, 1, Math.min(pubKeyBytes.length, PEER_INFO_SIZE - 2));

                Cipher enc = Cipher.getInstance("AES/GCM/NoPadding");
                enc.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(128, makeNonce12(0L)));
                byte[] encPeerInfo = enc.doFinal(peerInfo);
                writePairingPacket(out, PKT_TYPE_PEER_INFO, encPeerInfo);

                // 3) Read & decrypt server PeerInfo (verifies pairing code was right!)
                byte[] theirEncPeer = readPairingPacket(in, PKT_TYPE_PEER_INFO);
                Cipher dec = Cipher.getInstance("AES/GCM/NoPadding");
                dec.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(128, makeNonce12(0L)));
                byte[] theirPeer = dec.doFinal(theirEncPeer);
                if (theirPeer.length != PEER_INFO_SIZE) {
                    throw new Exception("Unexpected PeerInfo length: " + theirPeer.length);
                }
                if (theirPeer[0] != PEER_TYPE_DEVICE_GUID) {
                    throw new Exception("Unexpected PeerInfo type: " + theirPeer[0]);
                }
                int nul = 1;
                while (nul < theirPeer.length && theirPeer[nul] != 0) nul++;
                String guid = new String(theirPeer, 1, nul - 1, StandardCharsets.UTF_8).trim();

                prefs(c).edit()
                        .putBoolean(KEY_WIFI_PAIRED, true)
                        .putString(KEY_WIFI_HOST, connectedHost)
                        .putString(KEY_WIFI_GUID, guid)
                        .apply();
                LocalAdb.setPairedPublic(c, true);
                return guid;
            }
        }
    }

    private static void writePairingPacket(OutputStream out, byte type, byte[] payload) throws Exception {
        ByteBuffer buf = ByteBuffer.allocate(6 + payload.length).order(ByteOrder.BIG_ENDIAN);
        buf.put(PKT_VERSION);
        buf.put(type);
        buf.putInt(payload.length);
        buf.put(payload);
        out.write(buf.array());
        out.flush();
    }

    private static byte[] readPairingPacket(DataInputStream in, byte expectedType) throws Exception {
        byte[] hdr = new byte[6];
        in.readFully(hdr);
        ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN);
        byte ver = bb.get();
        byte type = bb.get();
        int len = bb.getInt();
        if (ver != PKT_VERSION) throw new Exception("Unsupported pairing version: " + ver);
        if (type != expectedType) throw new Exception("Unexpected pairing packet type: " + type);
        if (len <= 0 || len > PEER_INFO_SIZE * 2) throw new Exception("Invalid pairing payload length: " + len);
        byte[] data = new byte[len];
        in.readFully(data);
        return data;
    }

    // =========================================================================
    // ALWAYS-ON-TOP ADB WIFI AUTO-PAIR OVERLAY (mDNS PORT + SCREEN CODE READER)
    // =========================================================================

    private static volatile OverlaySession sOverlaySession;
    private static volatile long sOverlayStartedAtMs = 0L;

    static boolean isPairingOverlayActive() {
        return sOverlaySession != null;
    }

    static boolean canShowPairingOverlay(Context c) {
        if (PowerService.instance != null) return true;
        if (c == null) return false;
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c);
    }

    static void dismissPairingOverlay() {
        OverlaySession s = sOverlaySession;
        sOverlaySession = null;
        sOverlayStartedAtMs = 0L;
        if (s != null) {
            MAIN.post(s::teardown);
        }
    }

    static void dismissPairingOverlayIfReturned() {
        if (sOverlaySession != null && sOverlayStartedAtMs > 0L
                && System.currentTimeMillis() - sOverlayStartedAtMs > 1500L) {
            dismissPairingOverlay();
        }
    }

    /**
     * Launches an always-on-top floating overlay over Android's Developer Options / Wireless Debugging:
     *  - Auto-detects the Pairing Port via mDNS (_adb-tls-pairing._tcp.) and screen IP:Port.
     *  - Auto-reads the 6-digit Pairing Code straight off Android's pairing dialog via PowerService
     *    (AccessibilityService) and completes TLS 1.3 / SPAKE2 pairing automatically WITHOUT leaving
     *    the pairing dialog!
     *  - If Accessibility isn't active (or OEM blocks window text), automatically pops a compact
     *    D-pad 0-9 keypad right over the pairing screen so the user can enter the 6 digits while
     *    Android's code stays visible on screen.
     */
    static boolean startPairingOverlay(final Context c, final Runnable onPairedAndGranted, final boolean openDevOptions) {
        if (c == null || !isSupported()) return false;
        dismissPairingOverlay();
        final Context appCtx = c.getApplicationContext();
        final boolean useAccessibility = PowerService.instance != null;
        if (!useAccessibility && Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(appCtx)) {
            return false;
        }
        final Context winCtx = useAccessibility ? PowerService.instance : appCtx;
        final Class<?> returnActivity = (c instanceof SetupActivity)
                ? SetupActivity.class
                : SettingsActivity.class;
        final OverlaySession session = new OverlaySession(
                appCtx, winCtx, useAccessibility, returnActivity, onPairedAndGranted);
        if (!session.attach()) {
            return false;
        }
        sOverlaySession = session;
        sOverlayStartedAtMs = System.currentTimeMillis();
        if (openDevOptions) {
            MAIN.postDelayed(() -> openDeveloperOptions(appCtx), 120);
        }
        return true;
    }

    static void openDeveloperOptions(Context c) {
        if (c == null) return;
        Intent dev = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!Suggestions.start(c, dev)) {
            Intent about = new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (!Suggestions.start(c, about)) {
                Suggestions.start(c, new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        }
    }

    private static final class OverlaySession {
        final Context appCtx;
        final Context winCtx;
        final boolean useAccessibility;
        final Class<?> returnActivity;
        final Runnable onPairedAndGranted;
        final float unit;

        WindowManager wm;
        FrameLayout root;
        LinearLayout card;
        GradientDrawable cardBg;
        View statusDot;
        GradientDrawable dotBg;
        TextView titleTv;
        TextView statusTv;
        TextView detailTv;
        LinearLayout keypadBox;
        TextView codeDisplayTv;
        final StringBuilder manualCode = new StringBuilder();
        WindowManager.LayoutParams wlp;

        NsdManager nsd;
        NsdManager.DiscoveryListener pairDisc;
        NsdManager.DiscoveryListener connDisc;

        volatile String mdnsPairHost = "";
        volatile int mdnsPairPort = 0;
        volatile long mdnsPairFoundAtMs = 0L;
        volatile int mdnsConnPort = 0;
        volatile boolean pairingInFlight = false;
        volatile boolean pairedSuccess = false;
        volatile boolean keypadShown = false;
        volatile boolean tornDown = false;
        String lastAttemptedKey = "";

        final Runnable pollTask = new Runnable() {
            @Override
            public void run() {
                if (tornDown || sOverlaySession != OverlaySession.this) return;
                pollTick();
                if (!tornDown && !pairedSuccess) {
                    MAIN.postDelayed(this, 350);
                }
            }
        };

        final Runnable safetyTimeout = () -> {
            if (sOverlaySession == OverlaySession.this && !pairedSuccess) {
                dismissPairingOverlay();
            }
        };

        OverlaySession(Context appCtx, Context winCtx, boolean useAccessibility,
                       Class<?> returnActivity, Runnable onPairedAndGranted) {
            this.appCtx = appCtx;
            this.winCtx = winCtx;
            this.useAccessibility = useAccessibility;
            this.returnActivity = returnActivity != null ? returnActivity : SettingsActivity.class;
            this.onPairedAndGranted = onPairedAndGranted;
            this.unit = Ui.unit(appCtx);
        }

        private int dp(float v) {
            return Math.max(1, Math.round(v * unit));
        }

        boolean attach() {
            wm = (WindowManager) winCtx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return false;

            root = new FrameLayout(winCtx) {
                @Override
                public boolean dispatchKeyEvent(KeyEvent ev) {
                    if (keypadShown && ev != null && (ev.getKeyCode() == KeyEvent.KEYCODE_BACK
                            || ev.getKeyCode() == KeyEvent.KEYCODE_ESCAPE)) {
                        if (ev.getAction() == KeyEvent.ACTION_UP) {
                            collapseKeypad();
                        }
                        return true;
                    }
                    return super.dispatchKeyEvent(ev);
                }
            };

            card = new LinearLayout(winCtx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(16), dp(12), dp(16), dp(12));
            cardBg = new GradientDrawable();
            cardBg.setCornerRadius(dp(16));
            cardBg.setColor(0xEB141824);
            cardBg.setStroke(Math.max(2, dp(1.5f)), 0xCC3B82F6);
            card.setBackground(cardBg);

            // Header row: status dot + title + close X
            LinearLayout hdr = new LinearLayout(winCtx);
            hdr.setOrientation(LinearLayout.HORIZONTAL);
            hdr.setGravity(Gravity.CENTER_VERTICAL);

            statusDot = new View(winCtx);
            dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(0xFF3B82F6);
            statusDot.setBackground(dotBg);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
            dlp.setMarginEnd(dp(8));
            hdr.addView(statusDot, dlp);

            titleTv = new TextView(winCtx);
            titleTv.setText(I18n.resourceString(appCtx, R.string.adb_wifi_autopair_title));
            titleTv.setTextColor(Color.WHITE);
            Ui.textSize(titleTv, 13.5f);
            titleTv.setTypeface(Ui.font(appCtx, "semibold"));
            hdr.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView closeBtn = new TextView(winCtx);
            closeBtn.setText("\u2715");
            closeBtn.setTextColor(0xB8FFFFFF);
            Ui.textSize(closeBtn, 12.5f);
            closeBtn.setPadding(dp(8), dp(2), dp(4), dp(2));
            closeBtn.setOnClickListener(v -> dismissPairingOverlay());
            hdr.addView(closeBtn);
            card.addView(hdr, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            statusTv = new TextView(winCtx);
            statusTv.setTextColor(0xF0F4F4F6);
            Ui.textSize(statusTv, 11.5f);
            statusTv.setLineSpacing(0f, 1.15f);
            statusTv.setText(I18n.resourceString(appCtx, useAccessibility
                    ? R.string.adb_wifi_overlay_instr_a11y
                    : R.string.adb_wifi_overlay_instr_keypad));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(6);
            card.addView(statusTv, slp);

            detailTv = new TextView(winCtx);
            detailTv.setTextColor(0xFF93C5FD);
            Ui.textSize(detailTv, 11f);
            detailTv.setTypeface(Ui.font(appCtx, "medium"));
            detailTv.setText(I18n.resourceString(appCtx, R.string.adb_wifi_listening));
            LinearLayout.LayoutParams dtlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dtlp.topMargin = dp(5);
            card.addView(detailTv, dtlp);

            // Compact on-screen D-pad keypad container (hidden until fallback needed)
            keypadBox = buildKeypadBox();
            keypadBox.setVisibility(View.GONE);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            klp.topMargin = dp(8);
            card.addView(keypadBox, klp);

            root.addView(card, new FrameLayout.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT));

            int winType;
            if (useAccessibility) {
                winType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
            } else if (Build.VERSION.SDK_INT >= 26) {
                winType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            } else {
                winType = WindowManager.LayoutParams.TYPE_PHONE;
            }
            wlp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    winType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            wlp.gravity = Gravity.TOP | Gravity.END;
            wlp.x = dp(24);
            wlp.y = dp(22);

            try {
                I18n.keepLtr(appCtx, root);
                wm.addView(root, wlp);
            } catch (Throwable t) {
                android.util.Log.w("tvOSLauncher", "ADB WiFi overlay attach failed", t);
                return false;
            }

            startNsdDiscovery();
            MAIN.postDelayed(pollTask, 350);
            MAIN.postDelayed(safetyTimeout, 4 * 60_000L);
            return true;
        }

        private LinearLayout buildKeypadBox() {
            LinearLayout box = new LinearLayout(winCtx);
            box.setOrientation(LinearLayout.VERTICAL);

            codeDisplayTv = new TextView(winCtx);
            codeDisplayTv.setGravity(Gravity.CENTER);
            codeDisplayTv.setTextColor(Color.WHITE);
            Ui.textSize(codeDisplayTv, 18f);
            codeDisplayTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            codeDisplayTv.setLetterSpacing(0.18f);
            codeDisplayTv.setPadding(dp(10), dp(6), dp(10), dp(6));
            GradientDrawable cbg = new GradientDrawable();
            cbg.setCornerRadius(dp(10));
            cbg.setColor(0x26FFFFFF);
            cbg.setStroke(dp(1), 0x44FFFFFF);
            codeDisplayTv.setBackground(cbg);
            updateManualCodeDisplay();
            LinearLayout.LayoutParams cdlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cdlp.bottomMargin = dp(8);
            box.addView(codeDisplayTv, cdlp);

            String[][] rows = {
                {"1", "2", "3", "4", "5"},
                {"6", "7", "8", "9", "0"},
                {"\u232B", "PAIR", "HIDE"}
            };
            for (int r = 0; r < rows.length; r++) {
                LinearLayout row = new LinearLayout(winCtx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (r > 0) rlp.topMargin = dp(5);
                for (int k = 0; k < rows[r].length; k++) {
                    final String token = rows[r][k];
                    String label = token;
                    if ("PAIR".equals(token)) label = I18n.resourceString(appCtx, R.string.adb_wifi_btn_pair);
                    else if ("HIDE".equals(token)) label = I18n.resourceString(appCtx, R.string.text_close);
                    TextView btn = makeKeyBtn(label, "PAIR".equals(token));
                    btn.setOnClickListener(v -> onKeypadPress(token));
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                            0, dp(32), "PAIR".equals(token) ? 1.8f : 1f);
                    if (k > 0) blp.setMarginStart(dp(5));
                    row.addView(btn, blp);
                }
                box.addView(row, rlp);
            }
            return box;
        }

        private TextView makeKeyBtn(String label, final boolean primary) {
            final TextView tv = new TextView(winCtx);
            tv.setText(label);
            tv.setGravity(Gravity.CENTER);
            tv.setFocusable(true);
            tv.setClickable(true);
            Ui.textSize(tv, 12.5f);
            tv.setTypeface(Ui.font(appCtx, "semibold"));
            final int baseColor = primary ? 0xCC2563EB : 0x26FFFFFF;
            tv.setTextColor(Color.WHITE);
            final GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(9));
            bg.setColor(baseColor);
            bg.setStroke(dp(1), primary ? 0xFF60A5FA : 0x33FFFFFF);
            tv.setBackground(bg);
            tv.setOnFocusChangeListener((v, has) -> {
                bg.setColor(has ? Color.WHITE : baseColor);
                tv.setTextColor(has ? 0xFF111114 : Color.WHITE);
            });
            return tv;
        }

        private void onKeypadPress(String token) {
            if ("HIDE".equals(token)) {
                dismissPairingOverlay();
                return;
            }
            if ("\u232B".equals(token)) {
                if (manualCode.length() > 0) {
                    manualCode.setLength(manualCode.length() - 1);
                    updateManualCodeDisplay();
                }
                return;
            }
            if ("PAIR".equals(token)) {
                submitManualKeypad();
                return;
            }
            if (manualCode.length() < 6) {
                manualCode.append(token);
                updateManualCodeDisplay();
                if (manualCode.length() == 6) {
                    submitManualKeypad();
                }
            }
        }

        private void submitManualKeypad() {
            if (pairingInFlight || pairedSuccess) return;
            String code = manualCode.toString().trim();
            if (code.length() != 6) {
                setBannerStyle(0xFFF59E0B,
                        I18n.resourceString(appCtx, R.string.adb_wifi_enter_6_digits),
                        detailTv.getText().toString());
                return;
            }
            int port = mdnsPairPort;
            String host = !mdnsPairHost.isEmpty() ? mdnsPairHost : LocalAdb.localLanIp();
            if (port <= 0) {
                setBannerStyle(0xFFF59E0B,
                        I18n.resourceString(appCtx, R.string.adb_wifi_waiting_mdns),
                        detailTv.getText().toString());
                return;
            }
            triggerPair(host, port, code);
        }

        private void updateManualCodeDisplay() {
            if (codeDisplayTv == null) return;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                if (i > 0) sb.append(' ');
                sb.append(i < manualCode.length() ? manualCode.charAt(i) : '_');
            }
            codeDisplayTv.setText(sb.toString());
        }

        private void expandKeypad(int port) {
            if (tornDown || keypadShown || pairedSuccess) return;
            keypadShown = true;
            keypadBox.setVisibility(View.VISIBLE);
            setBannerStyle(0xFF3B82F6,
                    I18n.resourceString(appCtx, R.string.adb_wifi_keypad_prompt),
                    I18n.resourceString(appCtx, R.string.adb_wifi_detected_pair_port, port));
            // Anchor bottom-left so Android TV's right-side pairing dialog stays 100% visible!
            wlp.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            wlp.gravity = Gravity.BOTTOM | Gravity.START;
            wlp.x = dp(32);
            wlp.y = dp(34);
            try {
                wm.updateViewLayout(root, wlp);
                keypadBox.postDelayed(() -> {
                    if (tornDown || !keypadShown) return;
                    if (keypadBox.getChildCount() > 1 && keypadBox.getChildAt(1) instanceof LinearLayout) {
                        LinearLayout firstRow = (LinearLayout) keypadBox.getChildAt(1);
                        if (firstRow.getChildCount() > 0) firstRow.getChildAt(0).requestFocus();
                    }
                }, 140);
            } catch (Throwable ignored) { }
        }

        private void collapseKeypad() {
            if (tornDown || !keypadShown) return;
            keypadShown = false;
            keypadBox.setVisibility(View.GONE);
            wlp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            wlp.gravity = Gravity.TOP | Gravity.END;
            wlp.x = dp(24);
            wlp.y = dp(22);
            try {
                wm.updateViewLayout(root, wlp);
            } catch (Throwable ignored) { }
        }

        private void setBannerStyle(int accentColor, String status, String detail) {
            if (tornDown) return;
            cardBg.setStroke(Math.max(2, dp(1.5f)), (accentColor & 0x00FFFFFF) | 0xCC000000);
            dotBg.setColor(accentColor);
            if (status != null) statusTv.setText(status);
            if (detail != null) {
                detailTv.setText(detail);
                detailTv.setTextColor(accentColor == 0xFF22C55E ? 0xFF4ADE80
                        : (accentColor == 0xFFEF4444 ? 0xFFFCA5A5
                        : (accentColor == 0xFFF59E0B ? 0xFFFDE047 : 0xFF93C5FD)));
            }
        }

        private void startNsdDiscovery() {
            try {
                nsd = (NsdManager) appCtx.getSystemService(Context.NSD_SERVICE);
                if (nsd == null) return;
                pairDisc = new NsdManager.DiscoveryListener() {
                    @Override public void onStartDiscoveryFailed(String st, int err) { }
                    @Override public void onStopDiscoveryFailed(String st, int err) { }
                    @Override public void onDiscoveryStarted(String st) { }
                    @Override public void onDiscoveryStopped(String st) { }
                    @Override public void onServiceLost(NsdServiceInfo info) {
                        mdnsPairPort = 0;
                        mdnsPairFoundAtMs = 0L;
                    }
                    @Override public void onServiceFound(NsdServiceInfo info) {
                        try {
                            nsd.resolveService(info, new NsdManager.ResolveListener() {
                                @Override public void onResolveFailed(NsdServiceInfo si, int err) { }
                                @Override public void onServiceResolved(NsdServiceInfo si) {
                                    if (tornDown || si == null || si.getPort() <= 0) return;
                                    final int p = si.getPort();
                                    final String ip = si.getHost() != null ? si.getHost().getHostAddress() : "";
                                    mdnsPairPort = p;
                                    if (ip != null && !ip.isEmpty()) mdnsPairHost = ip;
                                    if (mdnsPairFoundAtMs == 0L) mdnsPairFoundAtMs = System.currentTimeMillis();
                                    MAIN.post(() -> {
                                        if (tornDown || pairedSuccess || pairingInFlight) return;
                                        detailTv.setText(I18n.resourceString(appCtx, R.string.adb_wifi_pair_service_found, p));
                                        detailTv.setTextColor(0xFF4ADE80);
                                        pollTick();
                                    });
                                }
                            });
                        } catch (Throwable ignored) { }
                    }
                };
                connDisc = new NsdManager.DiscoveryListener() {
                    @Override public void onStartDiscoveryFailed(String st, int err) { }
                    @Override public void onStopDiscoveryFailed(String st, int err) { }
                    @Override public void onDiscoveryStarted(String st) { }
                    @Override public void onDiscoveryStopped(String st) { }
                    @Override public void onServiceLost(NsdServiceInfo info) { }
                    @Override public void onServiceFound(NsdServiceInfo info) {
                        try {
                            nsd.resolveService(info, new NsdManager.ResolveListener() {
                                @Override public void onResolveFailed(NsdServiceInfo si, int err) { }
                                @Override public void onServiceResolved(NsdServiceInfo si) {
                                    if (tornDown || si == null || si.getPort() <= 0) return;
                                    final int p = si.getPort();
                                    final String ip = si.getHost() != null ? si.getHost().getHostAddress() : "127.0.0.1";
                                    mdnsConnPort = p;
                                    saveConnectEndpoint(appCtx, ip, p);
                                    MAIN.post(() -> {
                                        if (tornDown || pairedSuccess || pairingInFlight || mdnsPairPort > 0) return;
                                        detailTv.setText(I18n.resourceString(appCtx, R.string.adb_wifi_connect_port_found, p));
                                    });
                                }
                            });
                        } catch (Throwable ignored) { }
                    }
                };
                nsd.discoverServices(SERVICE_PAIRING, NsdManager.PROTOCOL_DNS_SD, pairDisc);
                nsd.discoverServices(SERVICE_CONNECT, NsdManager.PROTOCOL_DNS_SD, connDisc);
            } catch (Throwable ignored) { }
        }

        private void pollTick() {
            if (tornDown || pairingInFlight || pairedSuccess) return;

            PowerService.PairingScreenScan scan = useAccessibility ? PowerService.scanWirelessPairingScreen() : null;
            if (scan != null && scan.connectPort > 0 && mdnsConnPort <= 0) {
                mdnsConnPort = scan.connectPort;
                saveConnectEndpoint(appCtx, scan.connectHost.isEmpty() ? "127.0.0.1" : scan.connectHost, scan.connectPort);
                if (mdnsPairPort <= 0) {
                    detailTv.setText(I18n.resourceString(appCtx, R.string.adb_wifi_connect_port_found, scan.connectPort));
                }
            }

            int effPort = mdnsPairPort > 0 ? mdnsPairPort : (scan != null ? scan.pairPort : 0);
            String effHost = !mdnsPairHost.isEmpty() ? mdnsPairHost
                    : (scan != null && !scan.pairHost.isEmpty() ? scan.pairHost : LocalAdb.localLanIp());
            String effCode = scan != null ? scan.pairCode : "";

            if (effPort > 0 && effCode.length() == 6) {
                String key = effHost + ":" + effPort + ":" + effCode;
                if (!key.equals(lastAttemptedKey)) {
                    lastAttemptedKey = key;
                    triggerPair(effHost, effPort, effCode);
                    return;
                }
            }

            // Fallback to interactive on-screen keypad if pairing service is active and Accessibility
            // isn't available (or couldn't read the code off screen within 2.5 seconds).
            if (effPort > 0 && !keypadShown) {
                if (!useAccessibility || (mdnsPairFoundAtMs > 0 && System.currentTimeMillis() - mdnsPairFoundAtMs >= 2500L)) {
                    expandKeypad(effPort);
                }
            }
        }

        private void triggerPair(final String host, final int port, final String code) {
            if (tornDown || pairingInFlight || pairedSuccess) return;
            pairingInFlight = true;
            collapseKeypad();
            setBannerStyle(0xFFF59E0B,
                    I18n.resourceString(appCtx, R.string.adb_wifi_autopairing),
                    I18n.resourceString(appCtx, R.string.adb_wifi_port_code_detail, port, code));

            pairAsync(appCtx, (host == null || host.isEmpty()) ? "127.0.0.1" : host, port, code, (ok, detail) -> {
                if (tornDown) return;
                pairingInFlight = false;
                if (ok) {
                    pairedSuccess = true;
                    LocalAdb.setAdbMode(appCtx, LocalAdb.ADB_MODE_WIFI);
                    setBannerStyle(0xFF22C55E,
                            I18n.resourceString(appCtx, R.string.adb_wifi_paired_granting),
                            I18n.resourceString(appCtx, R.string.adb_wifi_paired_success_sub));
                    new Thread(() -> {
                        // Ensure connect port is discovered before running permission grant
                        if (getSavedConnectPort(appCtx) <= 0) {
                            Endpoint ep = discoverServiceSync(appCtx, SERVICE_CONNECT, 3000);
                            if (ep != null && ep.port > 0) {
                                saveConnectEndpoint(appCtx, ep.host, ep.port);
                            }
                        }
                        LocalAdb.grantAllPermissions(appCtx, false, (grantedOk, msg) -> MAIN.post(() -> {
                            if (tornDown) return;
                            int cp = getSavedConnectPort(appCtx);
                            boolean toSetup = returnActivity == SetupActivity.class;
                            String statusStr = I18n.resourceString(appCtx,
                                    grantedOk ? R.string.adb_wifi_ready_all_granted : R.string.adb_wifi_paired_short);
                            String detailStr;
                            if (cp > 0) {
                                detailStr = I18n.resourceString(appCtx,
                                        toSetup ? R.string.adb_wifi_connected_returning_setup
                                                : R.string.adb_wifi_connected_returning_settings,
                                        cp);
                            } else {
                                detailStr = I18n.resourceString(appCtx,
                                        toSetup ? R.string.adb_wifi_returning_setup
                                                : R.string.adb_wifi_returning_settings);
                            }
                            setBannerStyle(0xFF22C55E, statusStr, detailStr);
                            if (onPairedAndGranted != null) {
                                try { onPairedAndGranted.run(); } catch (Throwable ignored) { }
                            }
                            MAIN.postDelayed(() -> {
                                // Start target activity BEFORE tearing down our visible overlay window
                                // (using PowerService context when available) so Android 14+ BAL allows
                                // bringing Settings -> Advanced / Setup right back to the foreground.
                                Context starter = PowerService.instance != null ? PowerService.instance : appCtx;
                                try {
                                    Intent back = new Intent(starter, returnActivity)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                                                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                                    if (returnActivity == SettingsActivity.class) {
                                        back.putExtra("page", SettingsActivity.ADVANCED);
                                        back.putExtra("keep_if_same", true);
                                    }
                                    starter.startActivity(LaunchTrust.markInternal(back));
                                } catch (Throwable ignored) { }
                                MAIN.postDelayed(AdbWifi::dismissPairingOverlay, 200);
                                // Belt-and-suspenders fallback on hyper-strict Android 14+ OEM ROMs:
                                // if startActivity was suppressed, bring the screen back via our live ADB WiFi link.
                                MAIN.postDelayed(() -> {
                                    boolean inFg = (returnActivity == SetupActivity.class)
                                            ? SetupActivity.sIsForeground
                                            : SettingsActivity.sIsForeground;
                                    if (inFg) return;
                                    final String pkg = appCtx.getPackageName();
                                    final String cmd = (returnActivity == SetupActivity.class)
                                            ? ("am start -f 0x30020000 -n " + pkg + "/.SetupActivity")
                                            : ("am start -f 0x30020000 -n " + pkg
                                                    + "/.SettingsActivity --es page advanced --ez keep_if_same true");
                                    new Thread(() -> {
                                        try { LocalAdb.execShellOutput(appCtx, cmd); } catch (Throwable ignored) { }
                                    }, "adb-wifi-return").start();
                                }, 750);
                            }, 2000);
                        }));
                    }, "adb-wifi-post-pair").start();
                } else {
                    setBannerStyle(0xFFEF4444,
                            I18n.resourceString(appCtx, R.string.adb_wifi_pair_failed_banner),
                            detail != null ? detail : "TLS/SPAKE2 error");
                    manualCode.setLength(0);
                    updateManualCodeDisplay();
                }
            });
        }

        void teardown() {
            if (tornDown) return;
            tornDown = true;
            MAIN.removeCallbacks(pollTask);
            MAIN.removeCallbacks(safetyTimeout);
            if (nsd != null) {
                try { if (pairDisc != null) nsd.stopServiceDiscovery(pairDisc); } catch (Throwable ignored) { }
                try { if (connDisc != null) nsd.stopServiceDiscovery(connDisc); } catch (Throwable ignored) { }
            }
            if (wm != null && root != null) {
                try { wm.removeViewImmediate(root); } catch (Throwable ignored) { }
            }
            root = null;
            wm = null;
        }
    }

    // =========================================================================
    // INTERACTIVE ADB WIFI PAIRING UI + CHROMECAST / ANDROID 14 INSTRUCTIONS
    // =========================================================================

    static void showPairingDialog(final Activity activity, final Runnable onPairedAndGranted) {
        if (activity == null || activity.isFinishing()) return;
        if (isPairingOverlayActive()) {
            dismissPairingOverlay();
        }
        final Context c = activity;
        int dp12 = Math.max(1, Math.round(12 * Ui.unit(c)));
        int dp8 = Math.max(1, Math.round(8 * Ui.unit(c)));

        ScrollView scroll = new ScrollView(c);
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp12, dp8, dp12, dp8);

        // Live NSD discovery & overlay readiness banner
        final TextView scanTv = new TextView(c);
        scanTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        scanTv.setTypeface(Typeface.DEFAULT_BOLD);
        scanTv.setTextColor(canShowPairingOverlay(c) ? 0xFF4ADE80 : 0xFF93C5FD);
        scanTv.setPadding(dp12, dp8, dp12, dp8);
        GradientDrawable scanBg = new GradientDrawable();
        scanBg.setCornerRadius(dp8);
        scanBg.setColor(canShowPairingOverlay(c) ? 0x2222C55E : 0x223B82F6);
        scanTv.setBackground(scanBg);
        scanTv.setText(!isSupported()
                ? I18n.resourceString(c, R.string.adb_wifi_requires_android_11_detail, Build.VERSION.RELEASE)
                : (PowerService.instance != null
                        ? I18n.resourceString(c, R.string.adb_wifi_banner_handsfree_ready)
                        : (canShowPairingOverlay(c)
                                ? I18n.resourceString(c, R.string.adb_wifi_banner_overlay_ready)
                                : I18n.resourceString(c, R.string.adb_wifi_banner_click_start))));
        root.addView(scanTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Step-by-step instructions specifically helping Chromecast with Google TV (Android 14) users
        TextView instrTv = new TextView(c);
        instrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        instrTv.setTextColor(0xDDF4F4F6);
        instrTv.setLineSpacing(0f, 1.14f);
        instrTv.setText(I18n.resourceString(c, R.string.adb_wifi_instructions));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = Math.max(1, Math.round(6 * Ui.unit(c)));
        ilp.bottomMargin = Math.max(1, Math.round(6 * Ui.unit(c)));
        root.addView(instrTv, ilp);

        // Compact 2x2 optional manual inputs (also auto-populated if pairing service is already active)
        LinearLayout row1 = new LinearLayout(c);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        final EditText hostEt = new EditText(c);
        hostEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        hostEt.setHint(I18n.resourceString(c, R.string.adb_wifi_hint_ip));
        String defIp = LocalAdb.localLanIp();
        hostEt.setText(defIp != null && !defIp.isEmpty() ? defIp : getSavedWifiHost(c));
        hostEt.setSingleLine(true);
        LinearLayout.LayoutParams r1a = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        r1a.setMarginEnd(dp8);
        row1.addView(hostEt, r1a);

        final EditText portEt = new EditText(c);
        portEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        portEt.setHint(I18n.resourceString(c, R.string.adb_wifi_hint_pair_port));
        portEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        portEt.setSingleLine(true);
        row1.addView(portEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row2 = new LinearLayout(c);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        final EditText codeEt = new EditText(c);
        codeEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        codeEt.setHint(I18n.resourceString(c, R.string.adb_wifi_hint_code));
        codeEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeEt.setSingleLine(true);
        LinearLayout.LayoutParams r2a = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        r2a.setMarginEnd(dp8);
        row2.addView(codeEt, r2a);

        final EditText connectPortEt = new EditText(c);
        connectPortEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        connectPortEt.setHint(I18n.resourceString(c, R.string.adb_wifi_hint_connect_port));
        int savedConn = getSavedConnectPort(c);
        if (savedConn > 0) connectPortEt.setText(String.valueOf(savedConn));
        connectPortEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        connectPortEt.setSingleLine(true);
        row2.addView(connectPortEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scroll.addView(root);

        // Background NSD live discovery for pairing & connect ports while dialog is open
        final NsdManager[] nsdRef = {null};
        final NsdManager.DiscoveryListener[] pairDisc = {null};
        final NsdManager.DiscoveryListener[] connDisc = {null};
        if (isSupported()) {
            try {
                final NsdManager nsd = (NsdManager) c.getApplicationContext().getSystemService(Context.NSD_SERVICE);
                nsdRef[0] = nsd;
                if (nsd != null) {
                    pairDisc[0] = new NsdManager.DiscoveryListener() {
                        @Override public void onStartDiscoveryFailed(String st, int err) { }
                        @Override public void onStopDiscoveryFailed(String st, int err) { }
                        @Override public void onDiscoveryStarted(String st) { }
                        @Override public void onDiscoveryStopped(String st) { }
                        @Override public void onServiceLost(NsdServiceInfo info) { }
                        @Override public void onServiceFound(NsdServiceInfo info) {
                            try {
                                nsd.resolveService(info, new NsdManager.ResolveListener() {
                                    @Override public void onResolveFailed(NsdServiceInfo si, int err) { }
                                    @Override public void onServiceResolved(final NsdServiceInfo si) {
                                        if (si == null || si.getPort() <= 0) return;
                                        final int p = si.getPort();
                                        final String ip = si.getHost() != null ? si.getHost().getHostAddress() : "";
                                        MAIN.post(() -> {
                                            if (activity.isFinishing()) return;
                                            if (portEt.getText().toString().trim().isEmpty()) {
                                                portEt.setText(String.valueOf(p));
                                            }
                                            if (ip != null && !ip.isEmpty() && hostEt.getText().toString().trim().isEmpty()) {
                                                hostEt.setText(ip);
                                            }
                                            scanTv.setTextColor(0xFF4ADE80);
                                            scanTv.setText(I18n.resourceString(c, R.string.adb_wifi_detected_pair_port, p)
                                                    + (ip != null && !ip.isEmpty() ? " (" + ip + ")" : ""));
                                        });
                                    }
                                });
                            } catch (Throwable ignored) { }
                        }
                    };
                    connDisc[0] = new NsdManager.DiscoveryListener() {
                        @Override public void onStartDiscoveryFailed(String st, int err) { }
                        @Override public void onStopDiscoveryFailed(String st, int err) { }
                        @Override public void onDiscoveryStarted(String st) { }
                        @Override public void onDiscoveryStopped(String st) { }
                        @Override public void onServiceLost(NsdServiceInfo info) { }
                        @Override public void onServiceFound(NsdServiceInfo info) {
                            try {
                                nsd.resolveService(info, new NsdManager.ResolveListener() {
                                    @Override public void onResolveFailed(NsdServiceInfo si, int err) { }
                                    @Override public void onServiceResolved(final NsdServiceInfo si) {
                                        if (si == null || si.getPort() <= 0) return;
                                        final int p = si.getPort();
                                        final String ip = si.getHost() != null ? si.getHost().getHostAddress() : "127.0.0.1";
                                        saveConnectEndpoint(c, ip, p);
                                        MAIN.post(() -> {
                                            if (activity.isFinishing()) return;
                                            if (connectPortEt.getText().toString().trim().isEmpty()) {
                                                connectPortEt.setText(String.valueOf(p));
                                            }
                                        });
                                    }
                                });
                            } catch (Throwable ignored) { }
                        }
                    };
                    nsd.discoverServices(SERVICE_PAIRING, NsdManager.PROTOCOL_DNS_SD, pairDisc[0]);
                    nsd.discoverServices(SERVICE_CONNECT, NsdManager.PROTOCOL_DNS_SD, connDisc[0]);
                }
            } catch (Throwable ignored) { }
        }

        final Runnable stopScans = () -> {
            if (nsdRef[0] != null) {
                try { if (pairDisc[0] != null) nsdRef[0].stopServiceDiscovery(pairDisc[0]); } catch (Throwable ignored) { }
                try { if (connDisc[0] != null) nsdRef[0].stopServiceDiscovery(connDisc[0]); } catch (Throwable ignored) { }
            }
        };

        AlertDialog dlg = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(I18n.resourceString(c, R.string.adb_wifi_dialog_title))
                .setView(scroll)
                .setPositiveButton(I18n.resourceString(c, R.string.adb_wifi_btn_start_overlay), (d, w) -> {
                    stopScans.run();
                    if (!isSupported()) {
                        android.widget.Toast.makeText(activity,
                                I18n.resourceString(c, R.string.adb_wifi_requires_android_11),
                                android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (canShowPairingOverlay(c)) {
                        if (!startPairingOverlay(activity, onPairedAndGranted, true)) {
                            android.widget.Toast.makeText(activity,
                                    I18n.resourceString(c, R.string.adb_wifi_overlay_failed),
                                    android.widget.Toast.LENGTH_LONG).show();
                        }
                    } else {
                        showOverlayPermissionPrompt(activity, onPairedAndGranted);
                    }
                })
                .setNeutralButton(I18n.resourceString(c, isWifiPaired(c)
                        ? R.string.adb_wifi_btn_grant_manual
                        : R.string.adb_wifi_btn_pair_manual), (d, w) -> {
                    stopScans.run();
                    String h = hostEt.getText().toString().trim();
                    String pStr = portEt.getText().toString().trim();
                    String code = codeEt.getText().toString().trim();
                    String cpStr = connectPortEt.getText().toString().trim();
                    if (!cpStr.isEmpty()) {
                        try {
                            int cp = Integer.parseInt(cpStr);
                            if (cp > 0 && cp <= 65535) saveConnectEndpoint(c, h.isEmpty() ? "127.0.0.1" : h, cp);
                        } catch (Throwable ignored) { }
                    }
                    LocalAdb.setAdbMode(c, LocalAdb.ADB_MODE_WIFI);
                    if (pStr.isEmpty() || code.isEmpty()) {
                        if (isWifiPaired(c)) {
                            runWifiGrantWithProgress(activity, onPairedAndGranted);
                        } else {
                            android.widget.Toast.makeText(activity,
                                    I18n.resourceString(c, R.string.adb_wifi_enter_port_and_code),
                                    android.widget.Toast.LENGTH_LONG).show();
                        }
                        return;
                    }
                    int pairPort;
                    try {
                        pairPort = Integer.parseInt(pStr);
                    } catch (NumberFormatException nfe) {
                        android.widget.Toast.makeText(activity,
                                I18n.resourceString(c, R.string.adb_wifi_invalid_pair_port),
                                android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    AlertDialog prog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(I18n.resourceString(c, R.string.adb_wifi_pairing_progress_title))
                            .setMessage(I18n.resourceString(c, R.string.adb_wifi_pairing_progress_msg))
                            .setCancelable(false)
                            .create();
                    prog.show();
                    pairAsync(c, h.isEmpty() ? "127.0.0.1" : h, pairPort, code, (ok, detail) -> {
                        if (activity.isFinishing()) return;
                        try { prog.dismiss(); } catch (Throwable ignored) { }
                        if (ok) {
                            runWifiGrantWithProgress(activity, onPairedAndGranted);
                        } else {
                            new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                    .setTitle(I18n.resourceString(c, R.string.adb_wifi_pair_failed_title))
                                    .setMessage(I18n.resourceString(c, R.string.adb_wifi_pair_failed_msg, detail))
                                    .setPositiveButton(I18n.resourceString(c, R.string.adb_wifi_btn_try_again),
                                            (d2, w2) -> showPairingDialog(activity, onPairedAndGranted))
                                    .setNegativeButton(I18n.resourceString(c, R.string.text_close), null)
                                    .show();
                        }
                    });
                })
                .setNegativeButton(I18n.resourceString(c, R.string.text_cancel), (d, w) -> stopScans.run())
                .create();
        dlg.setOnDismissListener(dialog -> stopScans.run());
        dlg.show();
        Ui.setupDialogEditText(portEt, dlg);
        Ui.setupDialogEditText(codeEt, dlg);
        Ui.setupDialogEditText(hostEt, dlg);
        Ui.setupDialogEditText(connectPortEt, dlg);
    }

    private static void showOverlayPermissionPrompt(final Activity activity, final Runnable onPairedAndGranted) {
        final Context c = activity;
        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(I18n.resourceString(c, R.string.adb_wifi_overlay_perm_title))
                .setMessage(I18n.resourceString(c, R.string.adb_wifi_overlay_perm_msg))
                .setPositiveButton(I18n.resourceString(c, R.string.adb_wifi_btn_open_a11y), (d, w) -> {
                    Suggestions.start(activity, new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                })
                .setNeutralButton(I18n.resourceString(c, R.string.adb_wifi_btn_display_over_apps), (d, w) -> {
                    Intent ov = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName()));
                    if (!Suggestions.start(activity, ov)) {
                        Suggestions.start(activity, new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
                    }
                })
                .setNegativeButton(I18n.resourceString(c, R.string.text_cancel), null)
                .show();
    }

    private static void runWifiGrantWithProgress(final Activity activity, final Runnable onDone) {
        final Context c = activity;
        AlertDialog prog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(I18n.resourceString(c, R.string.adb_wifi_connected_title))
                .setMessage(I18n.resourceString(c, R.string.adb_wifi_connected_granting_msg))
                .setCancelable(false)
                .create();
        prog.show();
        LocalAdb.grantAllPermissions(c, false, (ok, msg) -> MAIN.post(() -> {
            if (activity.isFinishing()) return;
            try { prog.dismiss(); } catch (Throwable ignored) { }
            if (ok) {
                android.widget.Toast.makeText(activity,
                        I18n.resourceString(c, R.string.adb_wifi_toast_paired_granted),
                        android.widget.Toast.LENGTH_LONG).show();
            } else {
                android.widget.Toast.makeText(activity,
                        I18n.resourceString(c, R.string.adb_wifi_toast_paired_keep_on),
                        android.widget.Toast.LENGTH_LONG).show();
            }
            if (onDone != null) onDone.run();
        }));
    }
}
