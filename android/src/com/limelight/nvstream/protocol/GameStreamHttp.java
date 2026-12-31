package com.limelight.nvstream.protocol;

import android.util.Xml;

import com.limelight.LimeLog;
import com.limelight.nvstream.jni.MoonBridge;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Stack;
import java.util.UUID;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

public class GameStreamHttp {
    public static final String UNIQUE_ID = "0123456789ABCDEF";
    public static final int DEFAULT_HTTP_PORT = 47989;
    public static final int DEFAULT_HTTPS_PORT = 47984;

    private final String host;
    private final int httpPort;
    private int httpsPort;
    private final CertKeyStore keyStore;
    private X509Certificate serverCert;

    public static class AppInfo {
        public int id;
        public String title;
    }

    public static class ServerInfo {
        public String hostname = "";
        public String uniqueId = "";
        public String appVersion = "";
        public String gfeVersion = "";
        public String state = "";
        public int httpsPort = DEFAULT_HTTPS_PORT;
        public int serverCodecModeSupport = 0;
        public int currentGame = 0;
        public boolean paired = false;
    }

    public GameStreamHttp(String host, int httpPort, int httpsPort, CertKeyStore keyStore, X509Certificate serverCert) {
        this.host = host;
        this.httpPort = httpPort > 0 ? httpPort : DEFAULT_HTTP_PORT;
        this.httpsPort = httpsPort > 0 ? httpsPort : DEFAULT_HTTPS_PORT;
        this.keyStore = keyStore;
        this.serverCert = serverCert;
    }

    public String getHost() {
        return host;
    }

    public int getHttpsPort() {
        return httpsPort;
    }

    public X509Certificate getServerCert() {
        return serverCert;
    }

    public void setServerCert(X509Certificate cert) {
        this.serverCert = cert;
    }

    public ServerInfo getServerInfo(boolean preferHttps) throws IOException, XmlPullParserException {
        String xml;
        if (preferHttps && serverCert != null) {
            try {
                xml = getHttps("serverinfo", null, 5000, 7000);
            } catch (IOException e) {
                xml = getHttp("serverinfo", null, 5000, 7000);
            }
        } else {
            xml = getHttp("serverinfo", null, 5000, 7000);
        }

        ServerInfo info = new ServerInfo();
        info.hostname = optXml(xml, "hostname");
        info.uniqueId = optXml(xml, "uniqueid");
        info.appVersion = optXml(xml, "appversion");
        info.gfeVersion = optXml(xml, "GfeVersion");
        info.state = optXml(xml, "state");
        String hp = optXml(xml, "HttpsPort");
        if (!hp.isEmpty()) {
            try {
                int reportedHttps = Integer.parseInt(hp);
                info.httpsPort = reportedHttps;
                // Keep custom/offset FRP/NAT mapped httpsPort intact; only auto-adopt when using default ports
                if (this.httpsPort == DEFAULT_HTTPS_PORT && this.httpPort == DEFAULT_HTTP_PORT) {
                    this.httpsPort = reportedHttps;
                }
            } catch (NumberFormatException ignored) {}
        }
        String codecStr = optXml(xml, "ServerCodecModeSupport");
        if (!codecStr.isEmpty()) {
            try { info.serverCodecModeSupport = (int) Long.parseLong(codecStr); } catch (NumberFormatException ignored) {}
        }
        info.paired = "1".equals(optXml(xml, "PairStatus"));
        if (info.state.endsWith("_SERVER_BUSY")) {
            String cg = optXml(xml, "currentgame");
            if (!cg.isEmpty()) {
                try { info.currentGame = Integer.parseInt(cg); } catch (NumberFormatException ignored) {}
            }
        }
        return info;
    }

    public String executePairingCommand(String additionalArgs, int readTimeoutMs) throws IOException {
        return getHttp("pair", "devicename=roth&updateState=1&" + additionalArgs, 5000, readTimeoutMs);
    }

    public String executePairingChallenge() throws IOException {
        return getHttps("pair", "devicename=roth&updateState=1&phrase=pairchallenge", 5000, 7000);
    }

    public void unpairQuietly() {
        try {
            getHttp("unpair", null, 3000, 4000);
        } catch (Exception ignored) {}
    }

    public List<AppInfo> getAppList() throws IOException, XmlPullParserException {
        String xml = getHttps("applist", null, 5000, 7000);
        List<AppInfo> apps = new ArrayList<>();
        XmlPullParser xpp = Xml.newPullParser();
        xpp.setInput(new StringReader(xml));
        int event = xpp.getEventType();
        Stack<String> tags = new Stack<>();
        AppInfo current = null;
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String name = xpp.getName();
                if ("root".equals(name)) {
                    verifyRootStatus(xpp);
                } else if ("App".equals(name)) {
                    current = new AppInfo();
                }
                tags.push(name);
            } else if (event == XmlPullParser.END_TAG) {
                if ("App".equals(xpp.getName()) && current != null && current.id != 0) {
                    apps.add(current);
                    current = null;
                }
                if (!tags.isEmpty()) tags.pop();
            } else if (event == XmlPullParser.TEXT && current != null && !tags.isEmpty()) {
                String tag = tags.peek();
                if ("ID".equals(tag)) {
                    try { current.id = Integer.parseInt(xpp.getText().trim()); } catch (NumberFormatException ignored) {}
                } else if ("AppTitle".equals(tag)) {
                    current.title = xpp.getText();
                }
            }
            event = xpp.next();
        }
        return apps;
    }

    public String launchOrResume(String verb, int appId, int width, int height, int fps,
                                 byte[] riKeyBytes, int riKeyId, int surroundAudioInfo) throws IOException, XmlPullParserException {
        String query = "appid=" + appId
                + "&mode=" + width + "x" + height + "x" + fps
                + "&additionalStates=1&sops=1"
                + "&rikey=" + bytesToHex(riKeyBytes)
                + "&rikeyid=" + riKeyId
                + "&localAudioPlayMode=0"
                + "&surroundAudioInfo=" + surroundAudioInfo
                + "&remoteControllersBitmap=0&gcmap=0&gcpersist=0"
                + MoonBridge.getLaunchUrlQueryParameters();
        String xml = getHttps(verb, query, 5000, 30000);
        String key = "launch".equals(verb) ? "gamesession" : "resume";
        String val = reqXml(xml, key);
        if ("0".equals(val)) {
            throw new IOException("Host rejected " + verb + " request: " + xml);
        }
        return optXml(xml, "sessionUrl0");
    }

    public void cancelCurrentApp() throws IOException {
        getHttps("cancel", null, 5000, 15000);
    }

    public static String postJson(String urlStr, String jsonBody, int timeoutMs) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        int code = conn.getResponseCode();
        InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String resp = is != null ? readAll(is) : "";
        if (code < 200 || code >= 300) {
            throw new IOException("HTTP " + code + ": " + resp);
        }
        return resp;
    }

    private String getHttp(String path, String query, int connectTimeoutMs, int readTimeoutMs) throws IOException {
        String fullUrl = buildUrl("http", host, httpPort, path, query);
        HttpURLConnection conn = (HttpURLConnection) new URL(fullUrl).openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Connection", "close");
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeoutMs);
        return readResponse(conn, fullUrl);
    }

    private String getHttps(String path, String query, int connectTimeoutMs, int readTimeoutMs) throws IOException {
        String fullUrl = buildUrl("https", host, httpsPort, path, query);
        HttpsURLConnection conn = (HttpsURLConnection) new URL(fullUrl).openConnection();
        conn.setSSLSocketFactory(createSslSocketFactory());
        conn.setHostnameVerifier(new HostnameVerifier() {
            @Override
            public boolean verify(String hostname, SSLSession session) {
                try {
                    Certificate[] certs = session.getPeerCertificates();
                    if (serverCert != null && certs.length >= 1 && certs[0].equals(serverCert)) {
                        return true;
                    }
                    // Allow pinned or newly paired self-signed cert when serverCert not yet pinned
                    return serverCert == null;
                } catch (Exception e) {
                    return false;
                }
            }
        });
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Connection", "close");
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeoutMs);
        return readResponse(conn, fullUrl);
    }

    private SSLSocketFactory createSslSocketFactory() throws IOException {
        try {
            X509KeyManager km = new X509KeyManager() {
                @Override public String chooseClientAlias(String[] keyTypes, Principal[] issuers, Socket socket) { return "Limelight-RSA"; }
                @Override public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) { return null; }
                @Override public X509Certificate[] getCertificateChain(String alias) {
                    return new X509Certificate[] { keyStore.getClientCertificate() };
                }
                @Override public String[] getClientAliases(String keyType, Principal[] issuers) { return null; }
                @Override public PrivateKey getPrivateKey(String alias) { return keyStore.getClientPrivateKey(); }
                @Override public String[] getServerAliases(String keyType, Principal[] issuers) { return null; }
            };
            X509TrustManager tm = new X509TrustManager() {
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                @Override public void checkClientTrusted(X509Certificate[] certs, String authType) {}
                @Override public void checkServerTrusted(X509Certificate[] certs, String authType) throws CertificateException {
                    if (serverCert != null && (certs == null || certs.length == 0 || !certs[0].equals(serverCert))) {
                        throw new CertificateException("Server certificate mismatch");
                    }
                }
            };
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(new KeyManager[] { km }, new TrustManager[] { tm }, new SecureRandom());
            return sc.getSocketFactory();
        } catch (Exception e) {
            throw new IOException("TLS setup failed", e);
        }
    }

    public static String formatUrlHost(String rawHost) {
        if (rawHost == null) return "";
        String h = rawHost.trim();
        if (h.contains(":") && !h.startsWith("[")) {
            return "[" + h + "]";
        }
        return h;
    }

    private static String buildUrl(String scheme, String host, int port, String path, String query) {
        StringBuilder sb = new StringBuilder();
        sb.append(scheme).append("://").append(formatUrlHost(host)).append(":").append(port).append("/").append(path).append("?");
        if (query != null && !query.isEmpty()) {
            sb.append(query).append("&");
        }
        sb.append("uniqueid=").append(UNIQUE_ID).append("&uuid=").append(UUID.randomUUID().toString());
        return sb.toString();
    }

    private static String readResponse(HttpURLConnection conn, String url) throws IOException {
        int code = conn.getResponseCode();
        InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = is != null ? readAll(is) : "";
        if (code < 200 || code >= 300) {
            LimeLog.warning("HTTP " + code + " for " + url + ": " + body);
            throw new IOException("HTTP " + code + " from " + url);
        }
        return body;
    }

    private static String readAll(InputStream is) throws IOException {
        try (InputStream in = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    public static String reqXml(String xml, String tagName) throws XmlPullParserException, IOException {
        String val = findXmlTag(xml, tagName, true);
        if (val == null) {
            throw new XmlPullParserException("Missing XML tag: " + tagName);
        }
        return val;
    }

    public static String optXml(String xml, String tagName) throws XmlPullParserException, IOException {
        String val = findXmlTag(xml, tagName, false);
        return val != null ? val : "";
    }

    private static String findXmlTag(String xml, String tagName, boolean verifyStatus) throws XmlPullParserException, IOException {
        XmlPullParser xpp = Xml.newPullParser();
        xpp.setInput(new StringReader(xml));
        int event = xpp.getEventType();
        Stack<String> tags = new Stack<>();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                if ("root".equals(xpp.getName()) && verifyStatus) {
                    verifyRootStatus(xpp);
                }
                tags.push(xpp.getName());
            } else if (event == XmlPullParser.END_TAG) {
                if (!tags.isEmpty()) tags.pop();
            } else if (event == XmlPullParser.TEXT) {
                if (!tags.isEmpty() && tagName.equals(tags.peek())) {
                    return xpp.getText();
                }
            }
            event = xpp.next();
        }
        return null;
    }

    private static void verifyRootStatus(XmlPullParser xpp) throws IOException {
        String codeStr = xpp.getAttributeValue(null, "status_code");
        if (codeStr != null) {
            int code = (int) Long.parseLong(codeStr);
            if (code != 200) {
                String msg = xpp.getAttributeValue(null, "status_message");
                throw new IOException("GameStream error " + code + ": " + msg);
            }
        }
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    public static String bytesToHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    public static byte[] hexToBytes(String s) {
        int len = s.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(s.charAt(i), 16) << 4) + Character.digit(s.charAt(i + 1), 16));
        }
        return data;
    }
}
