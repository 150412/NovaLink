package com.limelight.nvstream.protocol;

import android.content.Context;
import android.os.Build;
import android.util.Base64;

import com.limelight.LimeLog;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

public class GameStreamAutoPairer {
    private static final String APP_VERSION = "3.1.0";
    private final Context context;
    private final CertKeyStore keyStore;

    public GameStreamAutoPairer(Context context, CertKeyStore keyStore) {
        this.context = context;
        this.keyStore = keyStore;
    }

    public interface StatusCallback {
        void onStage(String message);
    }

    public X509Certificate ensurePaired(
            String host,
            int httpPort,
            int httpsPort,
            int coordPort,
            String authSecret,
            String hostKey,
            StatusCallback callback
    ) throws Exception {
        // Step 0: Wait for host Sunshine engine to finish booting (prevents failing or duplicate-pairing during VDD reload!)
        waitForSunshineReady(host, coordPort, callback);

        // Notify PC Device Management registry so this phone shows up live in GT-style 设备管理!
        sendDeviceHeartbeatAsync(host, coordPort);

        X509Certificate savedCert = loadSavedServerCert(hostKey);
        GameStreamHttp http = new GameStreamHttp(host, httpPort, httpsPort, keyStore, savedCert);

        if (savedCert != null) {
            callback.onStage("正在验证主机安全凭据...");
            try {
                GameStreamHttp.ServerInfo info = http.getServerInfo(true);
                if (info.paired) {
                    callback.onStage("已免密复用安全凭据，准备进入桌面");
                    return savedCert;
                }
            } catch (Exception e) {
                LimeLog.warning("Saved cert check failed, will re-pair cleanly: " + e.getMessage());
            }
        } else {
            try {
                http.getServerInfo(false);
            } catch (Exception ignored) {}
        }

        // Perform automatic PIN-less pairing (host deduplicates certs & runs PR #5737 Sunshine!)
        callback.onStage("正在发起免 PIN 自动加密配对...");
        String pin = generatePin();
        String clientName = "MoonShine-" + Build.MANUFACTURER + " " + Build.MODEL;
        final AtomicReference<Exception> bgErr = new AtomicReference<>();

        Thread autoPinThread = new Thread(() -> {
            try {
                Thread.sleep(360);
                String payload = "{\"pin\":" + jsonString(pin)
                        + ",\"clientName\":" + jsonString(clientName)
                        + ",\"os\":\"Android\""
                        + ",\"version\":" + jsonString(APP_VERSION)
                        + ",\"auth\":" + jsonString(authSecret != null ? authSecret : "") + "}";
                String url = "http://" + GameStreamHttp.formatUrlHost(host) + ":" + coordPort + "/api/v1/autopair";
                String resp = GameStreamHttp.postJson(url, payload, 15000);
                LimeLog.info("Autopair coordinator response: " + resp);
            } catch (Exception e) {
                bgErr.set(e);
                LimeLog.warning("Autopair coordinator error: " + e.getMessage());
            }
        }, "MoonShine-AutoPin");
        autoPinThread.start();

        try {
            X509Certificate pairedCert = runPairingHandshake(http, pin);
            autoPinThread.join(4000);
            saveServerCert(hostKey, pairedCert);
            callback.onStage("自动加密配对成功");
            return pairedCert;
        } catch (Exception ex) {
            Exception coordEx = bgErr.get();
            if (coordEx != null) {
                throw new IOException("自动配对失败 (" + coordEx.getMessage() + ")", ex);
            }
            throw ex;
        }
    }

    private void waitForSunshineReady(String host, int coordPort, StatusCallback callback) {
        long deadline = System.currentTimeMillis() + 30000;
        boolean notifiedWaiting = false;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL("http://" + GameStreamHttp.formatUrlHost(host) + ":" + coordPort + "/api/v1/ping").openConnection();
                conn.setRequestProperty("Connection", "close");
                conn.setConnectTimeout(2000);
                conn.setReadTimeout(2000);
                if (conn.getResponseCode() == 200) {
                    String body = readSmallStream(conn.getInputStream());
                    JSONObject obj = new JSONObject(body);
                    if (obj.optBoolean("sunshineReady", true)) {
                        return;
                    }
                    if (!notifiedWaiting) {
                        callback.onStage("电脑正在切换虚拟屏/重载串流内核，自动等待就绪...");
                        notifiedWaiting = true;
                    }
                } else {
                    return;
                }
            } catch (Exception e) {
                return;
            }
            try { Thread.sleep(700); } catch (InterruptedException ignored) { break; }
        }
    }

    private void sendDeviceHeartbeatAsync(String host, int coordPort) {
        new Thread(() -> {
            try {
                String deviceName = (Build.BRAND != null ? Build.BRAND + " " : "") + Build.MODEL;
                String payload = "{\"name\":" + jsonString(deviceName.trim())
                        + ",\"os\":\"Android " + Build.VERSION.RELEASE + "\""
                        + ",\"version\":" + jsonString(APP_VERSION) + "}";
                GameStreamHttp.postJson("http://" + GameStreamHttp.formatUrlHost(host) + ":" + coordPort + "/api/v1/devices/heartbeat", payload, 4000);
            } catch (Exception ignored) {}
        }, "MoonShine-Heartbeat").start();
    }

    private static String readSmallStream(InputStream is) throws IOException {
        try (InputStream in = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private X509Certificate runPairingHandshake(GameStreamHttp http, String pin) throws Exception {
        GameStreamHttp.ServerInfo info = http.getServerInfo(false);
        int majorVersion = 7;
        if (info.appVersion != null && !info.appVersion.isEmpty()) {
            String[] parts = info.appVersion.split("\\.");
            if (parts.length > 0) {
                try { majorVersion = Integer.parseInt(parts[0]); } catch (NumberFormatException ignored) {}
            }
        }
        String hashAlgo = majorVersion >= 7 ? "SHA-256" : "SHA-1";

        byte[] salt = randomBytes(16);
        byte[] saltedPin = concat(salt, pin.getBytes(StandardCharsets.UTF_8));
        byte[] aesKey = Arrays.copyOf(hash(hashAlgo, saltedPin), 16);

        // Step 1: getservercert
        String getCertXml = http.executePairingCommand(
                "phrase=getservercert&salt=" + GameStreamHttp.bytesToHex(salt)
                        + "&clientcert=" + GameStreamHttp.bytesToHex(keyStore.getPemEncodedClientCertificate()),
                20000);
        if (!"1".equals(GameStreamHttp.reqXml(getCertXml, "paired"))) {
            throw new IOException("Host rejected getservercert");
        }
        String plainCertHex = GameStreamHttp.optXml(getCertXml, "plaincert");
        if (plainCertHex.isEmpty()) {
            http.unpairQuietly();
            throw new IOException("主机正在执行另一配对会话，请稍候重试");
        }
        byte[] serverCertDer = GameStreamHttp.hexToBytes(plainCertHex);
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate serverCert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(serverCertDer));
        http.setServerCert(serverCert);

        // Step 2: clientchallenge
        byte[] randomChallenge = randomBytes(16);
        byte[] encChallenge = aesEcb(true, aesKey, randomChallenge);
        String chRespXml = http.executePairingCommand("clientchallenge=" + GameStreamHttp.bytesToHex(encChallenge), 10000);
        if (!"1".equals(GameStreamHttp.reqXml(chRespXml, "paired"))) {
            http.unpairQuietly();
            throw new IOException("Host rejected clientchallenge");
        }
        byte[] encServerChResp = GameStreamHttp.hexToBytes(GameStreamHttp.reqXml(chRespXml, "challengeresponse"));
        byte[] decServerChResp = aesEcb(false, aesKey, encServerChResp);
        int hashLen = "SHA-256".equals(hashAlgo) ? 32 : 20;
        byte[] serverResponse = Arrays.copyOfRange(decServerChResp, 0, hashLen);
        byte[] serverChallenge = Arrays.copyOfRange(decServerChResp, hashLen, hashLen + 16);

        // Step 3: serverchallengeresp
        byte[] clientSecret = randomBytes(16);
        byte[] clientSig = keyStore.getClientCertificate().getSignature();
        byte[] challengeRespHash = hash(hashAlgo, concat(concat(serverChallenge, clientSig), clientSecret));
        byte[] challengeRespEnc = aesEcb(true, aesKey, challengeRespHash);
        String secRespXml = http.executePairingCommand("serverchallengeresp=" + GameStreamHttp.bytesToHex(challengeRespEnc), 10000);
        if (!"1".equals(GameStreamHttp.reqXml(secRespXml, "paired"))) {
            http.unpairQuietly();
            throw new IOException("Host rejected serverchallengeresp");
        }

        byte[] serverSecretResp = GameStreamHttp.hexToBytes(GameStreamHttp.reqXml(secRespXml, "pairingsecret"));
        byte[] serverSecret = Arrays.copyOfRange(serverSecretResp, 0, 16);
        byte[] serverSignature = Arrays.copyOfRange(serverSecretResp, 16, serverSecretResp.length);

        Signature verifySig = Signature.getInstance("SHA256withRSA");
        verifySig.initVerify(serverCert.getPublicKey());
        verifySig.update(serverSecret);
        if (!verifySig.verify(serverSignature)) {
            http.unpairQuietly();
            throw new IOException("Server pairing signature verification failed");
        }

        byte[] expectedServerResp = hash(hashAlgo, concat(concat(randomChallenge, serverCert.getSignature()), serverSecret));
        if (!Arrays.equals(expectedServerResp, serverResponse)) {
            http.unpairQuietly();
            throw new IOException("PIN verification mismatch");
        }

        // Step 4: clientpairingsecret
        byte[] clientSecretSig = signSha256Rsa(clientSecret, keyStore.getClientPrivateKey());
        byte[] clientPairingSecret = concat(clientSecret, clientSecretSig);
        String clientSecXml = http.executePairingCommand("clientpairingsecret=" + GameStreamHttp.bytesToHex(clientPairingSecret), 10000);
        if (!"1".equals(GameStreamHttp.reqXml(clientSecXml, "paired"))) {
            http.unpairQuietly();
            throw new IOException("Host rejected clientpairingsecret");
        }

        // Step 5: HTTPS pairchallenge
        String pairChallengeXml = http.executePairingChallenge();
        if (!"1".equals(GameStreamHttp.reqXml(pairChallengeXml, "paired"))) {
            http.unpairQuietly();
            throw new IOException("Host rejected HTTPS pairchallenge");
        }

        return serverCert;
    }

    private File certFileFor(String hostKey) {
        String safe = Base64.encodeToString(hostKey.getBytes(StandardCharsets.UTF_8), Base64.URL_SAFE | Base64.NO_WRAP);
        File dir = new File(context.getFilesDir(), "paired_hosts");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, safe + ".der");
    }

    private X509Certificate loadSavedServerCert(String hostKey) {
        File f = certFileFor(hostKey);
        if (!f.exists()) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] data = new byte[(int) f.length()];
            int read = fis.read(data);
            if (read != data.length) return null;
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(data));
        } catch (Exception e) {
            return null;
        }
    }

    private void saveServerCert(String hostKey, X509Certificate cert) {
        try (FileOutputStream fos = new FileOutputStream(certFileFor(hostKey))) {
            fos.write(cert.getEncoded());
        } catch (Exception ignored) {}
    }

    private static byte[] aesEcb(boolean encrypt, byte[] key, byte[] input) throws Exception {
        int blockRounded = (input.length + 15) & ~15;
        byte[] padded = Arrays.copyOf(input, blockRounded);
        Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
        cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
        return cipher.doFinal(padded);
    }

    private static byte[] hash(String algo, byte[] data) throws Exception {
        return MessageDigest.getInstance(algo).digest(data);
    }

    private static byte[] signSha256Rsa(byte[] data, PrivateKey key) throws Exception {
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(key);
        sig.update(data);
        return sig.sign();
    }

    private static byte[] randomBytes(int len) {
        byte[] b = new byte[len];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static String generatePin() {
        SecureRandom r = new SecureRandom();
        return String.format(Locale.US, "%d%d%d%d", r.nextInt(10), r.nextInt(10), r.nextInt(10), r.nextInt(10));
    }

    private static String jsonString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else sb.append(c);
        }
        sb.append('"');
        return sb.toString();
    }
}
