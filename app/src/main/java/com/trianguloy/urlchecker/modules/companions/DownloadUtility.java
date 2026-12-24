package com.trianguloy.urlchecker.modules.companions;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.trianguloy.urlchecker.utilities.methods.HttpUtils;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Logic to retrieve the details of a file, without downloading it. */
public class DownloadUtility {

    private static final int MAX_REDIRECTS = 10;
    /** The limit is usually 255 bytes, but the system may need to add a suffix */
    private static final int MAX_NAME_BYTES = 200;
    /** Longer texts are not valid names, and can be slow to parse */
    private static final int MAX_TEXT = 2000;
    private static final int MAX_HEADERS = 200;

    /** A header of the response, or a redirection (status and the url that returned it). */
    public record Entry(String key, String value) {
    }

    /**
     * The details of a file. Type and names are empty if unknown, size is -1 if unknown.
     * [method] is the one used to retrieve them, [headers] are the original ones.
     */
    public record Details(String method, int code, String status, String url, String type, long size, String headerName, String urlName,
                          List<Entry> redirects, List<Entry> headers) {
        public boolean isOk() {
            return code / 100 == 2;
        }

        public boolean isWebPage() {
            return type.equals("text/html") || type.equals("application/xhtml+xml");
        }
    }

    // ------------------- network -------------------

    /** Retrieves the details of the file from a url. */
    public static Details getDetails(String url) throws IOException {
        // HEAD asks for the headers only
        try {
            var details = getDetails(url, "HEAD");
            if (details.isOk()) return details;
        } catch (IOException ignored) {
            // probably unsupported
        }
        // some servers don't support HEAD (or answer it wrongly). Try with GET, but ignoring the content
        return getDetails(url, "GET");
    }

    /** Retrieves the details using a specific method. Follows redirects (java doesn't follow those that change the protocol, like http to https) */
    private static Details getDetails(String url, String method) throws IOException {
        var current = new URL(url);
        var redirects = new ArrayList<Entry>();
        for (var i = 0; i <= MAX_REDIRECTS; i++) {
            if (!(current.openConnection() instanceof HttpURLConnection conn)) {
                throw new IOException("Not a web url: " + current);
            }
            try {
                conn.setRequestMethod(method);
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(HttpUtils.CONNECT_TIMEOUT);
                conn.setReadTimeout(HttpUtils.READ_TIMEOUT);
                // otherwise the size is unknown, or the compressed one
                conn.setRequestProperty("Accept-Encoding", "identity");

                var code = conn.getResponseCode();
                var location = conn.getHeaderField("Location");
                if (code / 100 != 3 || location == null) {
                    return new Details(
                            method,
                            code,
                            getStatus(conn),
                            current.toExternalForm(),
                            getType(conn.getContentType()),
                            getSize(conn.getHeaderField("Content-Length")),
                            getHeaderName(conn.getHeaderField("Content-Disposition")),
                            getUrlName(current),
                            redirects,
                            getHeaders(conn)
                    );
                }
                redirects.add(new Entry(getStatus(conn), current.toExternalForm()));
                current = new URL(current, location);
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    /** Returns the status code and its message (if any) */
    private static String getStatus(HttpURLConnection conn) throws IOException {
        var message = conn.getResponseMessage();
        return conn.getResponseCode() + (message == null || message.isEmpty() ? "" : " " + message);
    }

    /** Returns all the headers of the response, as the server sent them */
    private static List<Entry> getHeaders(HttpURLConnection conn) {
        var headers = new ArrayList<Entry>();
        // index 0 is the status line
        for (var i = 1; headers.size() < MAX_HEADERS && conn.getHeaderField(i) != null; i++) {
            var key = conn.getHeaderFieldKey(i);
            // Android adds its own ones
            if (key == null || key.toLowerCase(Locale.ROOT).startsWith("x-android-")) continue;
            headers.add(new Entry(key, conn.getHeaderField(i)));
        }
        return headers;
    }

    // ------------------- parse -------------------

    private static final Pattern NAME_ENCODED = Pattern.compile("filename\\*\\s*=\\s*\"?([\\w-]+)'[^']*'([^;\\s\"]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NAME = Pattern.compile("filename\\s*=\\s*(?:\"([^\"]*)\"|([^;\"]+))", Pattern.CASE_INSENSITIVE);

    /** "Text/HTML; charset=utf-8" -> "text/html" */
    static String getType(String contentType) {
        return contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    /** Parses the size. Some servers answer 0 to a HEAD, consider it unknown. */
    static long getSize(String contentLength) {
        try {
            var size = contentLength == null ? -1 : Long.parseLong(contentLength.trim());
            return size > 0 ? size : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Returns the name from the Content-Disposition header, empty if there is none. */
    static String getHeaderName(String disposition) {
        if (disposition == null || disposition.length() > MAX_TEXT) return "";
        // the encoded one has priority
        var encoded = NAME_ENCODED.matcher(disposition);
        if (encoded.find()) {
            var name = getLastPart(decode(encoded.group(2), encoded.group(1)));
            if (!name.isEmpty()) return name;
        }
        var plain = NAME.matcher(disposition);
        return plain.find() ? getLastPart(plain.group(1) != null ? plain.group(1) : plain.group(2)) : "";
    }

    /** Returns the name from the last part of the path, empty if there is none. */
    static String getUrlName(URL url) {
        return getLastPart(decode(url.getPath(), "UTF-8"));
    }

    /** Percent-decodes a text. Returns it unchanged if invalid. */
    private static String decode(String text, String charset) {
        try {
            // URLDecoder is for forms, where + is a space
            return URLDecoder.decode(text.replace("+", "%2B"), charset);
        } catch (Exception e) {
            return text;
        }
    }

    /** Returns the last part of a path, as a valid name */
    private static String getLastPart(String path) {
        return cleanName(path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1));
    }

    /** Converts a text into a valid file name. The result may be empty, but it will never contain folders. */
    public static String cleanName(String name) {
        name = name.substring(Math.max(0, name.length() - MAX_TEXT))
                // control and invisible characters, some can even display the extension reversed
                .replaceAll("[\\p{Cc}\\p{Cf}]", "")
                // not allowed
                .replaceAll("[/\\\\:*?\"<>|]", "_")
                // hidden files, '.' and '..'
                .replaceAll("^[\\s.]+|[\\s.]+$", "");

        // too long, cut the name but keep the extension
        var extension = hasExtension(name) ? name.substring(name.lastIndexOf('.')) : "";
        var base = name.substring(0, name.length() - extension.length());
        while ((base + extension).getBytes(UTF_8).length > MAX_NAME_BYTES) {
            base = base.substring(0, base.offsetByCodePoints(base.length(), -1));
        }
        return base + extension;
    }

    /** Returns true if the name seems to have an extension ("file.txt" but not "version 1.2") */
    public static boolean hasExtension(String name) {
        return name.matches(".+\\.(?=\\d*[a-zA-Z])[a-zA-Z0-9]{1,10}");
    }
}
