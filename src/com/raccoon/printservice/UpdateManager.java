package com.raccoon.printservice;

import android.content.Context;
import android.content.pm.PackageInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Checks GitHub Releases for a newer version and downloads the release APK.
 * Network calls are blocking; run them on a background thread.
 */
public final class UpdateManager {

    public static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/Kostya-An/Raccoon-Print-Service/releases/latest";
    public static final String APK_ASSET_NAME = "RaccoonPrintService.apk";
    public static final long CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;

    private static final String USER_AGENT = "RaccoonPrintService-Android";
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 30000;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_API_RESPONSE_BYTES = 512 * 1024;

    private UpdateManager() {
    }

    public interface ProgressListener {
        void onProgress(int percent);
    }

    public static final class UpdateInfo {
        public String tagName = "";
        public String versionName = "";
        public String releaseName = "";
        public String notes = "";
        public String htmlUrl = "";
        public String apkUrl = "";
        public long apkSize;
        public String sha256 = "";
    }

    public static final class CheckResult {
        public final boolean ok;
        public final String currentVersion;
        public final UpdateInfo update;
        public final String message;

        private CheckResult(boolean ok, String currentVersion, UpdateInfo update, String message) {
            this.ok = ok;
            this.currentVersion = currentVersion;
            this.update = update;
            this.message = message;
        }

        static CheckResult upToDate(String currentVersion) {
            return new CheckResult(true, currentVersion, null, "");
        }

        static CheckResult found(String currentVersion, UpdateInfo update) {
            return new CheckResult(true, currentVersion, update, "");
        }

        static CheckResult error(String currentVersion, String message) {
            return new CheckResult(false, currentVersion, null, message);
        }
    }

    /** Directory where downloaded update APKs are stored and served from. */
    public static File updateDir(Context context) {
        File dir = new File(context.getApplicationContext().getFilesDir(), "updates");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static String currentVersionName(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            if (info.versionName != null && !info.versionName.trim().isEmpty()) {
                return info.versionName.trim();
            }
        } catch (Exception ignored) {
        }
        return "0";
    }

    /**
     * Fetches the latest stable GitHub release and compares its tag with the
     * installed versionName. Never throws: errors are returned in {@link CheckResult}.
     */
    public static CheckResult checkForUpdate(Context context) {
        String current = currentVersionName(context);
        HttpURLConnection conn = null;
        try {
            conn = openHttps(LATEST_RELEASE_API, "application/vnd.github+json",
                    CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
            String body;
            try (InputStream in = conn.getInputStream()) {
                body = readText(in, MAX_API_RESPONSE_BYTES);
            }
            JSONObject root = new JSONObject(body);
            if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
                return CheckResult.upToDate(current);
            }
            String tag = root.optString("tag_name", "").trim();
            String version = normalizeVersionLabel(tag);
            if (version.isEmpty()) {
                return CheckResult.error(current, "в ответе GitHub нет номера версии");
            }
            UpdateInfo info = new UpdateInfo();
            info.tagName = tag;
            info.versionName = version;
            info.releaseName = root.optString("name", "").trim();
            info.notes = root.optString("body", "");
            info.htmlUrl = root.optString("html_url", "").trim();

            JSONArray assets = root.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        continue;
                    }
                    if (!APK_ASSET_NAME.equals(asset.optString("name", ""))) {
                        continue;
                    }
                    info.apkUrl = asset.optString("browser_download_url", "").trim();
                    info.apkSize = asset.optLong("size", 0L);
                    String digest = asset.optString("digest", "").trim();
                    if (digest.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
                        info.sha256 = digest.substring(7).trim().toLowerCase(Locale.ROOT);
                    }
                    break;
                }
            }

            if (compareVersions(version, current) <= 0) {
                return CheckResult.upToDate(current);
            }
            if (info.apkUrl.isEmpty()) {
                return CheckResult.error(current,
                        "в релизе " + version + " не найден файл " + APK_ASSET_NAME);
            }
            return CheckResult.found(current, info);
        } catch (Exception e) {
            return CheckResult.error(current, describe(e));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * Downloads the release APK into {@link #updateDir(Context)}, verifies its
     * size and (when GitHub provides it) its SHA-256 digest, and returns the file.
     */
    public static File downloadApk(Context context, UpdateInfo update, ProgressListener listener)
            throws Exception {
        if (update == null || update.apkUrl == null || update.apkUrl.trim().isEmpty()) {
            throw new IOException("не указана ссылка на обновление");
        }
        String apkUrl = update.apkUrl.trim();
        if (!apkUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
            throw new IOException("ссылка на обновление должна использовать HTTPS");
        }
        File dir = updateDir(context);
        cleanDir(dir);

        String safeVersion = update.versionName.replaceAll("[^0-9A-Za-z._-]", "_");
        File part = new File(dir, "RaccoonPrintService-" + safeVersion + ".apk.part");
        File target = new File(dir, "RaccoonPrintService-" + safeVersion + ".apk");

        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long total = update.apkSize;
        long downloaded = 0L;
        int lastPercent = -1;
        boolean success = false;
        HttpURLConnection conn = null;
        try {
            conn = openHttps(apkUrl, "application/octet-stream",
                    CONNECT_TIMEOUT_MS, DOWNLOAD_READ_TIMEOUT_MS);
            long contentLength = conn.getContentLength();
            if (total <= 0 && contentLength > 0) {
                total = contentLength;
            }
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    digest.update(buffer, 0, read);
                    downloaded += read;
                    if (total > 0) {
                        int percent = (int) Math.min(100L, downloaded * 100L / total);
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            if (listener != null) {
                                listener.onProgress(percent);
                            }
                        }
                    }
                }
                out.flush();
            }

            if (downloaded <= 0) {
                throw new IOException("скачанный файл пуст");
            }
            if (update.apkSize > 0 && downloaded != update.apkSize) {
                throw new IOException("размер скачанного файла не совпадает с ожидаемым");
            }
            String actualSha256 = toHex(digest.digest());
            if (update.sha256 != null && !update.sha256.isEmpty()
                    && !update.sha256.equalsIgnoreCase(actualSha256)) {
                throw new IOException("контрольная сумма SHA-256 скачанного APK не совпадает");
            }
            if (target.exists() && !target.delete()) {
                throw new IOException("не удалось заменить старый файл обновления");
            }
            if (!part.renameTo(target)) {
                throw new IOException("не удалось сохранить файл обновления");
            }
            success = true;
            if (listener != null) {
                listener.onProgress(100);
            }
            return target;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
            if (!success && part.exists()) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
    }

    /**
     * Compares two dotted version labels numerically.
     * "v2.10.0" is greater than "2.9"; missing trailing components count as zero,
     * so "2.1" and "v2.1.0" are equal.
     */
    public static int compareVersions(String left, String right) {
        int[] a = parseVersion(left);
        int[] b = parseVersion(right);
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            int av = i < a.length ? a[i] : 0;
            int bv = i < b.length ? b[i] : 0;
            if (av < bv) {
                return -1;
            }
            if (av > bv) {
                return 1;
            }
        }
        return 0;
    }

    public static String normalizeVersionLabel(String tag) {
        String value = tag == null ? "" : tag.trim();
        if (value.startsWith("v") || value.startsWith("V")) {
            value = value.substring(1).trim();
        }
        return value;
    }

    private static int[] parseVersion(String value) {
        String text = normalizeVersionLabel(value);
        int end = text.length();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '-' || c == '+' || c == ' ') {
                end = i;
                break;
            }
        }
        text = text.substring(0, end);
        List<Integer> parts = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            while (i < text.length() && !Character.isDigit(text.charAt(i))) {
                i++;
            }
            if (i >= text.length()) {
                break;
            }
            long number = 0L;
            while (i < text.length() && Character.isDigit(text.charAt(i))) {
                number = number * 10L + (text.charAt(i) - '0');
                if (number > Integer.MAX_VALUE) {
                    number = Integer.MAX_VALUE;
                }
                i++;
            }
            parts.add((int) number);
        }
        int[] result = new int[parts.size()];
        for (int p = 0; p < parts.size(); p++) {
            result[p] = parts.get(p);
        }
        return result;
    }

    private static HttpURLConnection openHttps(String urlText, String accept, int connectTimeout,
                                               int readTimeout) throws IOException {
        URL url = new URL(urlText);
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            if (!"https".equalsIgnoreCase(url.getProtocol())) {
                throw new IOException("разрешены только HTTPS-запросы");
            }
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout(readTimeout);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", accept);
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("сервер вернул редирект без адреса");
                }
                url = new URL(url, location);
                continue;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect();
                throw new IOException("сервер вернул HTTP " + code);
            }
            return conn;
        }
        throw new IOException("слишком много перенаправлений");
    }

    private static String readText(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int read;
        int total = 0;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new IOException("слишком большой ответ сервера");
            }
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), "UTF-8");
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static void cleanDir(File dir) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    private static String describe(Exception e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return e.getClass().getSimpleName();
        }
        return message.trim();
    }
}
