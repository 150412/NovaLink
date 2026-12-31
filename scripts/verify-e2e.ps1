$ErrorActionPreference = 'Stop'

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$DistDir = Join-Path $ProjectRoot 'dist'
$ExePath = Join-Path $DistDir 'MoonShineLink.exe'
$ApkPath = Join-Path $DistDir 'MoonShineLink-Android.apk'
$ZxingJar = Join-Path $ProjectRoot 'android\libs\zxing-core-3.5.3.jar'
$ApkSigner = Join-Path $env:LOCALAPPDATA 'Android\Sdk\build-tools\35.0.0\apksigner.bat'
$Aapt2 = Join-Path $env:LOCALAPPDATA 'Android\Sdk\build-tools\35.0.0\aapt2.exe'
$Javac = 'C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot\bin\javac.exe'
$Java = 'C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot\bin\java.exe'

if (-not (Test-Path $ExePath)) { throw "Missing $ExePath" }
if (-not (Test-Path $ApkPath)) { throw "Missing $ApkPath" }

Write-Output '=== [1/5] Verifying Android APK v3.0.0 signature, SDK 35 target, version & native libraries ==='
$badgingAll = & $Aapt2 dump badging $ApkPath 2>&1 | Out-String
$badging = ($badgingAll -split "`r?`n" | Select-String -Pattern '^(package:|minSdkVersion:|sdkVersion:|targetSdkVersion:)') -join "`n"
Write-Output $badging
if ($badging -notmatch "versionName='3\.0\.0'" -or $badging -notmatch "versionCode='7'") {
    throw "APK version mismatch! Expected versionCode=7 versionName=3.0.0, got: $badging"
}
if ($badging -notmatch "(minSdkVersion|sdkVersion):'26'" -or $badging -notmatch "targetSdkVersion:'35'") {
    throw "APK SDK target mismatch! Expected minSdk=26 targetSdk=35, got: $badging"
}
$exeVer = (Get-Item $ExePath).VersionInfo.FileVersion
Write-Output "  [OK] Windows EXE FileVersion=$exeVer"
if ($exeVer -notlike '3.0.0*') {
    throw "Windows EXE FileVersion mismatch! Expected 3.0.0.*, got $exeVer"
}
$signOut = & $ApkSigner verify --verbose $ApkPath 2>&1 | Out-String
Write-Output $signOut
if ($LASTEXITCODE -ne 0 -or $signOut -notmatch 'Verified using v2 scheme.*true') {
    throw 'APK v2 signature verification failed!'
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
$apkZip = [System.IO.Compression.ZipFile]::OpenRead($ApkPath)
try {
    $names = $apkZip.Entries | ForEach-Object { $_.FullName }
    foreach ($req in @(
        'classes.dex',
        'lib/arm64-v8a/libmoonlight-core.so',
        'lib/armeabi-v7a/libmoonlight-core.so',
        'lib/x86_64/libmoonlight-core.so'
    )) {
        if ($names -notcontains $req) {
            throw "APK missing required entry: $req"
        }
        Write-Output "  [OK] Entry present: $req"
    }
} finally {
    $apkZip.Dispose()
}

Write-Output '=== [2/5] Testing Single-File Isolation & QR Export + ZXing Decode ==='
$IsoDir = Join-Path $env:TEMP 'MoonShine_IsolationTest'
if (Test-Path $IsoDir) { Remove-Item $IsoDir -Recurse -Force }
New-Item -ItemType Directory -Path $IsoDir -Force | Out-Null

$IsoExe = Join-Path $IsoDir 'MoonShineLink.exe'
Copy-Item $ExePath $IsoExe -Force
$QrPng = Join-Path $IsoDir 'connect_qr.png'

$qrOut = & $IsoExe --export-qr $QrPng 2>&1 | Out-String
Write-Output $qrOut
if ($LASTEXITCODE -ne 0) { throw "QR export failed with exit $LASTEXITCODE" }
if ($qrOut -notmatch 'QR_URL=(.+)') { throw 'Missing QR_URL output' }
$expectedQrUrl = $Matches[1].Trim()

$QrVerifyJava = Join-Path $IsoDir 'VerifyQr.java'
[System.IO.File]::WriteAllText($QrVerifyJava, @'
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

public class VerifyQr {
    public static void main(String[] args) throws Exception {
        BufferedImage img = ImageIO.read(new File(args[0]));
        int w = img.getWidth(), h = img.getHeight();
        int[] pixels = new int[w * h];
        img.getRGB(0, 0, w, h, pixels, 0, w);
        LuminanceSource source = new RGBLuminanceSource(w, h, pixels);
        BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
        Result res = new QRCodeReader().decode(bitmap);
        System.out.println("DECODED_QR=" + res.getText());
    }
}
'@, [System.Text.UTF8Encoding]::new($false))

& $Javac -cp $ZxingJar -d $IsoDir $QrVerifyJava
if ($LASTEXITCODE -ne 0) { throw 'VerifyQr.java compile failed' }
$decodeOut = & $Java -cp "$IsoDir;$ZxingJar" VerifyQr $QrPng 2>&1 | Out-String
Write-Output $decodeOut
if ($decodeOut -notmatch 'DECODED_QR=(.+)') { throw 'ZXing failed to decode exported QR PNG!' }
$decodedQrUrl = $Matches[1].Trim()
if ($decodedQrUrl -ne $expectedQrUrl) {
    throw "QR mismatch! Expected=[$expectedQrUrl], Decoded=[$decodedQrUrl]"
}
Write-Output "  [OK] QR Code round-trip verified via ZXing: $decodedQrUrl"

Write-Output '=== [3/5] Running Isolated Single-File --self-test (Self-Extract + Sunshine + EasyTier + UDP + APK + AutoPair) ==='
$RuntimeDir = Join-Path $env:LOCALAPPDATA 'MoonShineLink\runtime'
if (Test-Path $RuntimeDir) { Remove-Item $RuntimeDir -Recurse -Force }

$stOut = Join-Path $IsoDir 'selftest_out.txt'
$stErr = Join-Path $IsoDir 'selftest_err.txt'
$stProc = Start-Process -FilePath $IsoExe -ArgumentList '--self-test' -Wait -PassThru -NoNewWindow -RedirectStandardOutput $stOut -RedirectStandardError $stErr
$stText = (Get-Content $stOut -Encoding UTF8 -Raw -ErrorAction SilentlyContinue) + "`n" + (Get-Content $stErr -Encoding UTF8 -Raw -ErrorAction SilentlyContinue)
Write-Output $stText
if ($stProc.ExitCode -ne 0 -or $stText -notmatch 'SELFTEST_PASS' -or $stText -notmatch 'CHECK 2B PASS') {
    throw "Self-test failed! ExitCode=$($stProc.ExitCode)"
}

Write-Output '=== [4/5] Running Real Internet P2P Relay Tunnel Test + Java JSSE Full 5-Step AutoPair & mTLS 47984 ==='
$VerifyMtlsJava = Join-Path $IsoDir 'VerifyJavaMtls.java'
[System.IO.File]::WriteAllText($VerifyMtlsJava, @'
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.*;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import java.security.cert.Certificate;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.*;

public class VerifyJavaMtls {
    private static final String UNIQUE_ID = "0123456789ABCDEF";
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    public static void main(String[] args) throws Exception {
        String authPasscode = args[0];

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();
        byte[] certDer = buildSelfSignedX509v3(kp);
        X509Certificate clientCert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));
        byte[] pemBytes = ("-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(certDer)
                + "\n-----END CERTIFICATE-----\n").getBytes(StandardCharsets.UTF_8);

        String pin = String.format(Locale.US, "%04d", new SecureRandom().nextInt(10000));
        byte[] salt = randBytes(16);
        byte[] saltedPin = concat(salt, pin.getBytes(StandardCharsets.UTF_8));
        byte[] aesKey = Arrays.copyOf(MessageDigest.getInstance("SHA-256").digest(saltedPin), 16);

        final AtomicReference<Exception> bgErr = new AtomicReference<>();
        Thread autoPin = new Thread(() -> {
            try {
                Thread.sleep(380);
                String body = "{\"pin\":\"" + pin + "\",\"clientName\":\"MoonShine-JavaMtls\",\"auth\":\"" + authPasscode + "\"}";
                HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:47991/api/v1/autopair").openConnection();
                c.setRequestMethod("POST");
                c.setConnectTimeout(10000);
                c.setReadTimeout(20000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = c.getOutputStream()) { os.write(body.getBytes(StandardCharsets.UTF_8)); }
                int code = c.getResponseCode();
                String resp = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
                if (code < 200 || code >= 300) throw new IOException("autopair HTTP " + code + ": " + resp);
                System.out.println("JAVA_AUTOPAIR_RESP=" + resp);
            } catch (Exception e) {
                bgErr.set(e);
            }
        });
        autoPin.start();

        String xml1 = getHttp("http://127.0.0.1:47989/pair?devicename=roth&updateState=1&phrase=getservercert&salt="
                + toHex(salt) + "&clientcert=" + toHex(pemBytes) + "&uniqueid=" + UNIQUE_ID + "&uuid=" + UUID.randomUUID(), 20000);
        if (!"1".equals(tag(xml1, "paired"))) throw new IOException("Step 1 failed: " + xml1);
        byte[] srvDer = fromHex(tag(xml1, "plaincert"));
        X509Certificate serverCert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(srvDer));

        byte[] randCh = randBytes(16);
        String xml2 = getHttp("http://127.0.0.1:47989/pair?devicename=roth&updateState=1&clientchallenge="
                + toHex(aesEcb(true, aesKey, randCh)) + "&uniqueid=" + UNIQUE_ID + "&uuid=" + UUID.randomUUID(), 10000);
        if (!"1".equals(tag(xml2, "paired"))) throw new IOException("Step 2 failed: " + xml2);
        byte[] decCh = aesEcb(false, aesKey, fromHex(tag(xml2, "challengeresponse")));
        byte[] srvResp = Arrays.copyOfRange(decCh, 0, 32);
        byte[] srvCh = Arrays.copyOfRange(decCh, 32, 48);

        byte[] cliSecret = randBytes(16);
        byte[] chHash = MessageDigest.getInstance("SHA-256").digest(concat(concat(srvCh, clientCert.getSignature()), cliSecret));
        String xml3 = getHttp("http://127.0.0.1:47989/pair?devicename=roth&updateState=1&serverchallengeresp="
                + toHex(aesEcb(true, aesKey, chHash)) + "&uniqueid=" + UNIQUE_ID + "&uuid=" + UUID.randomUUID(), 10000);
        if (!"1".equals(tag(xml3, "paired"))) throw new IOException("Step 3 failed: " + xml3);
        byte[] ps = fromHex(tag(xml3, "pairingsecret"));
        byte[] srvSecret = Arrays.copyOfRange(ps, 0, 16);
        byte[] srvSig = Arrays.copyOfRange(ps, 16, ps.length);
        Signature vs = Signature.getInstance("SHA256withRSA");
        vs.initVerify(serverCert.getPublicKey());
        vs.update(srvSecret);
        if (!vs.verify(srvSig)) throw new IOException("Server signature invalid");
        byte[] expResp = MessageDigest.getInstance("SHA-256").digest(concat(concat(randCh, serverCert.getSignature()), srvSecret));
        if (!Arrays.equals(expResp, srvResp)) throw new IOException("Server challenge response mismatch");

        Signature cs = Signature.getInstance("SHA256withRSA");
        cs.initSign(kp.getPrivate());
        cs.update(cliSecret);
        byte[] cliPs = concat(cliSecret, cs.sign());
        String xml4 = getHttp("http://127.0.0.1:47989/pair?devicename=roth&updateState=1&clientpairingsecret="
                + toHex(cliPs) + "&uniqueid=" + UNIQUE_ID + "&uuid=" + UUID.randomUUID(), 10000);
        if (!"1".equals(tag(xml4, "paired"))) throw new IOException("Step 4 failed: " + xml4);

        autoPin.join(5000);
        if (autoPin.isAlive()) throw new IOException("autoPin thread timed out");
        if (bgErr.get() != null) throw bgErr.get();

        // Step 5: mTLS pairchallenge + serverinfo + applist over HTTPS 47984
        String xml5 = getHttps("https://127.0.0.1:47984/pair?devicename=roth&updateState=1&phrase=pairchallenge&uniqueid="
                + UNIQUE_ID + "&uuid=" + UUID.randomUUID(), makeMtlsSocketFactory(clientCert, kp.getPrivate(), serverCert), serverCert);
        if (!"1".equals(tag(xml5, "paired"))) throw new IOException("Step 5 mTLS pairchallenge failed: " + xml5);

        String infoXml = getHttps("https://127.0.0.1:47984/serverinfo?uniqueid=" + UNIQUE_ID + "&uuid=" + UUID.randomUUID(),
                makeMtlsSocketFactory(clientCert, kp.getPrivate(), serverCert), serverCert);
        if (!"1".equals(tag(infoXml, "PairStatus"))) throw new IOException("mTLS serverinfo PairStatus != 1: " + infoXml);

        String appsXml = getHttps("https://127.0.0.1:47984/applist?uniqueid=" + UNIQUE_ID + "&uuid=" + UUID.randomUUID(),
                makeMtlsSocketFactory(clientCert, kp.getPrivate(), serverCert), serverCert);
        if (!appsXml.contains("Desktop")) throw new IOException("mTLS applist missing Desktop: " + appsXml);

        System.out.println("JAVA_MTLS_E2E_PASS");
    }

    private static SSLSocketFactory makeMtlsSocketFactory(X509Certificate cliCert, PrivateKey cliKey, X509Certificate srvCert) throws Exception {
        X509KeyManager km = new X509KeyManager() {
            public String chooseClientAlias(String[] k, Principal[] i, Socket s) { return "cli"; }
            public String chooseServerAlias(String k, Principal[] i, Socket s) { return null; }
            public X509Certificate[] getCertificateChain(String a) { return new X509Certificate[]{ cliCert }; }
            public String[] getClientAliases(String k, Principal[] i) { return null; }
            public PrivateKey getPrivateKey(String a) { return cliKey; }
            public String[] getServerAliases(String k, Principal[] i) { return null; }
        };
        X509TrustManager tm = new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] c, String a) {}
            public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException {
                if (c == null || c.length == 0 || !c[0].equals(srvCert)) throw new CertificateException("Mismatch");
            }
        };
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(new KeyManager[]{ km }, new TrustManager[]{ tm }, new SecureRandom());
        return sc.getSocketFactory();
    }

    private static String getHttp(String url, int readMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("Connection", "close");
        c.setConnectTimeout(5000);
        c.setReadTimeout(readMs);
        int code = c.getResponseCode();
        if (code != 200) throw new IOException("HTTP " + code + " for " + url);
        return readAll(c.getInputStream());
    }

    private static String getHttps(String url, SSLSocketFactory ssf, X509Certificate srvCert) throws IOException {
        HttpsURLConnection c = (HttpsURLConnection) new URL(url).openConnection();
        c.setSSLSocketFactory(ssf);
        c.setHostnameVerifier((h, s) -> {
            try { Certificate[] certs = s.getPeerCertificates(); return certs.length > 0 && certs[0].equals(srvCert); }
            catch (Exception e) { return false; }
        });
        c.setRequestProperty("Connection", "close");
        c.setConnectTimeout(5000);
        c.setReadTimeout(10000);
        int code = c.getResponseCode();
        if (code != 200) throw new IOException("HTTPS " + code + " for " + url);
        return readAll(c.getInputStream());
    }

    private static String tag(String xml, String name) {
        Matcher m = Pattern.compile("<" + name + ">([^<]*)</" + name + ">").matcher(xml);
        return m.find() ? m.group(1) : "";
    }

    private static String readAll(InputStream is) throws IOException {
        try (InputStream in = is) { return new String(in.readAllBytes(), StandardCharsets.UTF_8); }
    }

    private static byte[] aesEcb(boolean enc, byte[] key, byte[] in) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
        c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
        return c.doFinal(in);
    }

    private static byte[] randBytes(int n) { byte[] b = new byte[n]; new SecureRandom().nextBytes(b); return b; }

    private static byte[] buildSelfSignedX509v3(KeyPair kp) throws Exception {
        byte[] ver = derTag(0xA0, derTag(0x02, BigInteger.valueOf(2).toByteArray()));
        byte[] serBytes = randBytes(8); serBytes[0] &= 0x7F; if (serBytes[0] == 0) serBytes[0] = 1;
        byte[] ser = derTag(0x02, new BigInteger(1, serBytes).toByteArray());
        byte[] alg = derTag(0x30, new byte[]{0x06,0x09,0x2A,(byte)0x86,0x48,(byte)0x86,(byte)0xF7,0x0D,0x01,0x01,0x0B,0x05,0x00});
        byte[] cn = derTag(0x30, concat(new byte[]{0x06,0x03,0x55,0x04,0x03}, derTag(0x0C, "NVIDIA GameStream Client".getBytes(StandardCharsets.UTF_8))));
        byte[] name = derTag(0x30, derTag(0x31, cn));
        byte[] val = derTag(0x30, concat(derTag(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII)), derTag(0x17, "450101000000Z".getBytes(StandardCharsets.US_ASCII))));
        byte[] spki = kp.getPublic().getEncoded();
        byte[] bc = derTag(0x30, concat(new byte[]{0x06,0x03,0x55,0x1D,0x13}, derTag(0x04, derTag(0x30, new byte[0]))));
        byte[] exts = derTag(0xA3, derTag(0x30, bc));
        byte[] tbs = derTag(0x30, concatAll(ver, ser, alg, name, val, name, spki, exts));
        Signature s = Signature.getInstance("SHA256withRSA"); s.initSign(kp.getPrivate()); s.update(tbs);
        byte[] sig = s.sign();
        byte[] bs = new byte[sig.length + 1]; System.arraycopy(sig, 0, bs, 1, sig.length);
        return derTag(0x30, concatAll(tbs, alg, derTag(0x03, bs)));
    }

    private static byte[] derTag(int t, byte[] c) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(t);
        if (c.length < 0x80) o.write(c.length);
        else if (c.length <= 0xFF) { o.write(0x81); o.write(c.length); }
        else { o.write(0x82); o.write(c.length >> 8); o.write(c.length & 0xFF); }
        o.write(c, 0, c.length);
        return o.toByteArray();
    }

    private static byte[] concat(byte[] a, byte[] b) { return concatAll(a, b); }
    private static byte[] concatAll(byte[]... ps) {
        int t = 0; for (byte[] p : ps) t += p.length;
        byte[] r = new byte[t]; int o = 0;
        for (byte[] p : ps) { System.arraycopy(p, 0, r, o, p.length); o += p.length; }
        return r;
    }

    private static String toHex(byte[] b) {
        char[] c = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) { int v = b[i] & 0xFF; c[i*2] = HEX[v>>>4]; c[i*2+1] = HEX[v&0xF]; }
        return new String(c);
    }

    private static byte[] fromHex(String s) {
        byte[] r = new byte[s.length() / 2];
        for (int i = 0; i < s.length(); i += 2) r[i/2] = (byte)((Character.digit(s.charAt(i),16)<<4)+Character.digit(s.charAt(i+1),16));
        return r;
    }
}
'@, [System.Text.UTF8Encoding]::new($false))

& $Javac -d $IsoDir $VerifyMtlsJava
if ($LASTEXITCODE -ne 0) { throw 'VerifyJavaMtls.java compile failed' }

$settingsJson = Get-Content (Join-Path $env:LOCALAPPDATA 'MoonShineLink\settings.json') -Raw | ConvertFrom-Json
$passcode = $settingsJson.ConnectPasscode

$hlOut = Join-Path $IsoDir 'headless_out.txt'
$hlErr = Join-Path $IsoDir 'headless_err.txt'
$hlProc = Start-Process -FilePath $IsoExe -ArgumentList '--headless' -PassThru -NoNewWindow -RedirectStandardOutput $hlOut -RedirectStandardError $hlErr
try {
    $ready = $false
    $deadline = (Get-Date).AddSeconds(50)
    while ((Get-Date) -lt $deadline -and -not $hlProc.HasExited) {
        try {
            $ping = Invoke-RestMethod -Uri 'http://127.0.0.1:47991/api/v1/ping' -TimeoutSec 2
            if ($ping.ok -and $ping.sunshineReady) {
                $ready = $true
                break
            }
        } catch {}
        Start-Sleep -Milliseconds 500
    }
    if (-not $ready) {
        throw "Headless host did not become ready within 50s!"
    }
    Write-Output '  [OK] Headless host online and sunshineReady=true'

    # Stage 4A: Real Internet P2P Relay E2E test via EasyTier client -> public relays -> host 10.144.88.1:47991
    Write-Output '  --- [4A] Testing Real Internet EasyTier P2P Relay Tunnel to Headless Host ---'
    $devId = $settingsJson.DeviceId
    $netName = "moonshine-$devId"
    $sha = [System.Security.Cryptography.SHA256]::Create()
    $hashBytes = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes("moonshine-secret-v1-$devId"))
    $netSecret = ($hashBytes[0..11] | ForEach-Object { $_.ToString('x2') }) -join ''
    $etClientToml = Join-Path $IsoDir 'e2e_p2p_client.toml'
    $etClientCfg = @"
instance_name = "moonshine-e2e-client"
ipv4 = "10.144.88.99"
dhcp = false
listeners = []

[network_identity]
network_name = "$netName"
network_secret = "$netSecret"

[[peer]]
uri = "tcp://easytier.weiai.org.cn:11010"

[[peer]]
uri = "tcp://225284.xyz:11010"

[[port_forward]]
proto = "tcp"
bind_addr = "127.0.0.1:57991"
dst_addr = "10.144.88.1:47991"

[flags]
no_tun = true
bind_device = false
enable_encryption = true
latency_first = true
multi_thread = true
"@
    [System.IO.File]::WriteAllText($etClientToml, $etClientCfg, [System.Text.UTF8Encoding]::new($false))
    $etExePath = Join-Path $env:LOCALAPPDATA 'MoonShineLink\runtime\v2\easytier\easytier-core.exe'
    $etClientProc = Start-Process -FilePath $etExePath -ArgumentList "-c `"$etClientToml`" --rpc-portal 127.0.0.1:15895" -PassThru -NoNewWindow
    try {
        $p2pOk = $false
        $p2pDeadline = (Get-Date).AddSeconds(22)
        while ((Get-Date) -lt $p2pDeadline) {
            try {
                $p2pPing = Invoke-RestMethod -Uri 'http://127.0.0.1:57991/api/v1/ping' -TimeoutSec 2
                if ($p2pPing.ok -and $p2pPing.deviceId -eq $devId) {
                    Write-Output "  [OK] REAL INTERNET P2P RELAY TUNNEL VERIFIED! deviceId=$($p2pPing.deviceId) sunshineReady=$($p2pPing.sunshineReady)"
                    $p2pOk = $true
                    break
                }
            } catch {}
            Start-Sleep -Milliseconds 600
        }
        if (-not $p2pOk) {
            throw 'Real Internet EasyTier P2P tunnel failed to reach headless host over public relays!'
        }
    } finally {
        if ($etClientProc -and -not $etClientProc.HasExited) {
            Stop-Process -Id $etClientProc.Id -Force -ErrorAction SilentlyContinue
        }
    }

    # Stage 4B: Java JSSE full 5-step AutoPair + mTLS port 47984
    $mtlsOut = & $Java -cp $IsoDir VerifyJavaMtls $passcode 2>&1 | Out-String
    Write-Output $mtlsOut
    if ($LASTEXITCODE -ne 0 -or $mtlsOut -notmatch 'JAVA_MTLS_E2E_PASS') {
        throw 'Java JSSE mTLS 5-step pairing & /applist verification failed!'
    }
} finally {
    if ($hlProc -and -not $hlProc.HasExited) {
        Stop-Process -Id $hlProc.Id -Force -ErrorAction SilentlyContinue
    }
}

Write-Output '=== [5/5] Verifying zero stray child processes after exit ==='
Start-Sleep -Seconds 2
$stray = Get-Process -Name 'sunshine', 'easytier-core' -ErrorAction SilentlyContinue | Where-Object {
    try { $_.Path -like '*MoonShineLink*' } catch { $false }
}
if ($stray) {
    $stray | Stop-Process -Force -ErrorAction SilentlyContinue
    throw "Found stray child processes after MoonShineLink exit: $($stray.Name -join ', ')"
}
Write-Output '  [OK] Zero stray sunshine/easytier-core child processes remain'

Remove-Item $IsoDir -Recurse -Force -ErrorAction SilentlyContinue
Write-Output 'E2E_VERIFICATION_COMPLETE'
