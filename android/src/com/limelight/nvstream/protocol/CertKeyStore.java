package com.limelight.nvstream.protocol;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;

public class CertKeyStore {
    private static final String CERT_FILE = "moonshine_client_cert.der";
    private static final String KEY_FILE = "moonshine_client_key.pkcs8";

    private X509Certificate clientCert;
    private PrivateKey clientKey;
    private byte[] pemCertBytes;

    public CertKeyStore(Context context) {
        loadOrCreate(context.getFilesDir());
    }

    public X509Certificate getClientCertificate() {
        return clientCert;
    }

    public PrivateKey getClientPrivateKey() {
        return clientKey;
    }

    public byte[] getPemEncodedClientCertificate() {
        return pemCertBytes;
    }

    public synchronized String getClientCertSha256Hex() {
        if (clientCert == null) return "";
        try {
            byte[] der = clientCert.getEncoded();
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(der);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private synchronized void loadOrCreate(File dir) {
        File certFile = new File(dir, CERT_FILE);
        File keyFile = new File(dir, KEY_FILE);
        if (certFile.exists() && keyFile.exists()) {
            try {
                byte[] certDer = readBytes(certFile);
                byte[] keyPkcs8 = readBytes(keyFile);
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                this.clientCert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(certDer));
                KeyFactory kf = KeyFactory.getInstance("RSA");
                this.clientKey = kf.generatePrivate(new PKCS8EncodedKeySpec(keyPkcs8));
                this.pemCertBytes = encodePem(certDer);
                return;
            } catch (Exception ignored) {
                // Regenerate on corruption
            }
        }

        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048, new SecureRandom());
            KeyPair kp = kpg.generateKeyPair();

            byte[] certDer = buildSelfSignedX509v3(kp);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            this.clientCert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(certDer));
            this.clientKey = kp.getPrivate();
            this.pemCertBytes = encodePem(certDer);

            writeBytes(certFile, certDer);
            writeBytes(keyFile, kp.getPrivate().getEncoded());
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize client certificate", e);
        }
    }

    private static byte[] encodePem(byte[] derBytes) {
        String b64 = Base64.encodeToString(derBytes, Base64.DEFAULT);
        StringBuilder sb = new StringBuilder();
        sb.append("-----BEGIN CERTIFICATE-----\n");
        sb.append(b64);
        if (!b64.endsWith("\n")) {
            sb.append('\n');
        }
        sb.append("-----END CERTIFICATE-----\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] buildSelfSignedX509v3(KeyPair kp) throws Exception {
        // Version: [0] EXPLICIT INTEGER 2 (v3)
        byte[] version = derTag(0xA0, derInteger(BigInteger.valueOf(2)));

        // Serial number: random positive 64-bit integer
        byte[] serialBytes = new byte[8];
        new SecureRandom().nextBytes(serialBytes);
        serialBytes[0] &= 0x7F;
        if (serialBytes[0] == 0) serialBytes[0] = 0x01;
        byte[] serial = derInteger(new BigInteger(1, serialBytes));

        // sha256WithRSAEncryption: 1.2.840.113549.1.1.11 + NULL
        byte[] sha256RsaOid = new byte[] {
            0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B,
            0x05, 0x00
        };
        byte[] sigAlg = derSequence(sha256RsaOid);

        // Issuer / Subject: CN=NVIDIA GameStream Client
        byte[] cnOid = new byte[] { 0x06, 0x03, 0x55, 0x04, 0x03 };
        byte[] cnVal = derTag(0x0C, "NVIDIA GameStream Client".getBytes(StandardCharsets.UTF_8));
        byte[] nameAttr = derSequence(concat(cnOid, cnVal));
        byte[] rdn = derTag(0x31, nameAttr);
        byte[] name = derSequence(rdn);

        // Validity: 2025-01-01 to 2045-01-01 UTCTime
        byte[] notBefore = derTag(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII));
        byte[] notAfter = derTag(0x17, "450101000000Z".getBytes(StandardCharsets.US_ASCII));
        byte[] validity = derSequence(concat(notBefore, notAfter));

        // SubjectPublicKeyInfo (already DER-encoded)
        byte[] spki = kp.getPublic().getEncoded();

        // Extension: basicConstraints (2.5.29.19) -> OCTET STRING (SEQUENCE {})
        byte[] bcOid = new byte[] { 0x06, 0x03, 0x55, 0x1D, 0x13 };
        byte[] bcVal = derTag(0x04, derSequence(new byte[0]));
        byte[] bcExt = derSequence(concat(bcOid, bcVal));
        byte[] exts = derTag(0xA3, derSequence(bcExt));

        byte[] tbs = derSequence(concatAll(version, serial, sigAlg, name, validity, name, spki, exts));

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sigBytes = sig.sign();

        byte[] bitStringSig = derBitString(sigBytes);
        return derSequence(concatAll(tbs, sigAlg, bitStringSig));
    }

    private static byte[] derInteger(BigInteger v) {
        return derTag(0x02, v.toByteArray());
    }

    private static byte[] derSequence(byte[] content) {
        return derTag(0x30, content);
    }

    private static byte[] derBitString(byte[] content) {
        byte[] padded = new byte[content.length + 1];
        padded[0] = 0x00;
        System.arraycopy(content, 0, padded, 1, content.length);
        return derTag(0x03, padded);
    }

    private static byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 0x80) {
            out.write(len);
        } else if (len <= 0xFF) {
            out.write(0x81);
            out.write(len);
        } else if (len <= 0xFFFF) {
            out.write(0x82);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(0x83);
            out.write((len >> 16) & 0xFF);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        }
        out.write(content, 0, len);
        return out.toByteArray();
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static byte[] concatAll(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p.length;
        byte[] r = new byte[total];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, r, off, p.length);
            off += p.length;
        }
        return r;
    }

    private static byte[] readBytes(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private static void writeBytes(File f, byte[] data) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }
}
