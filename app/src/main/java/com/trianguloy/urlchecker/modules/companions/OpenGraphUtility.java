package com.trianguloy.urlchecker.modules.companions;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

import android.text.Html;

import com.trianguloy.urlchecker.utilities.methods.HttpUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Logic to retrieve the metadata of a page: OpenGraph (https://ogp.me/) and similar tags. */
public class OpenGraphUtility {

    /** Maximum html to read, the rest is ignored. */
    private static final int MAX_HTML = 1024 * 1024;
    private static final int MAX_IMAGE = 5 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 10;
    private static final int MAX_TAGS = 200;

    /** A page property. Note that the same key can appear multiple times. */
    public record Tag(String key, String value) {
    }

    /** All the data extracted from a page */
    public record Page(int code, String contentType, String url, List<Tag> tags) {

        /** Returns the value of the first key that exists, null if none does. */
        public String get(String... keys) {
            for (var key : keys) {
                for (var tag : tags) {
                    if (tag.key.equals(key)) return tag.value;
                }
            }
            return null;
        }

        /** Same as [get], but as an absolute url. Null also if not valid. */
        public String getUrl(String... keys) {
            var value = get(keys);
            if (value == null) return null;
            try {
                return new URL(new URL(url), value).toExternalForm();
            } catch (MalformedURLException e) {
                return null;
            }
        }
    }

    // ------------------- network -------------------

    /** Retrieves and parses the page from a url */
    public static Page getPage(String url) throws IOException {
        var conn = open(url);
        try {
            var contentType = conn.getContentType() == null ? "" : conn.getContentType();
            // assume html if unknown
            var isHtml = contentType.isEmpty() || contentType.toLowerCase(Locale.ROOT).contains("html");
            return new Page(
                    conn.getResponseCode(),
                    contentType,
                    conn.getURL().toExternalForm(),
                    isHtml ? parse(readHtml(getStream(conn)), contentType) : List.of()
            );
        } finally {
            conn.disconnect();
        }
    }

    /** Retrieves the bytes of an image */
    public static byte[] getImage(String url) throws IOException {
        var conn = open(url);
        try (var in = getStream(conn)) {
            var out = new ByteArrayOutputStream();
            var buffer = new byte[10240];
            int read;
            while (in != null && (read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                if (out.size() > MAX_IMAGE) throw new IOException("Image too big");
            }
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    /** Opens a connection following redirects (java doesn't follow those that change the protocol, like http to https) */
    private static HttpURLConnection open(String url) throws IOException {
        var current = new URL(url);
        for (var i = 0; i <= MAX_REDIRECTS; i++) {
            if (!(current.openConnection() instanceof HttpURLConnection conn)) {
                throw new IOException("Not a web url: " + current);
            }
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(HttpUtils.CONNECT_TIMEOUT);
            conn.setReadTimeout(HttpUtils.READ_TIMEOUT);

            var location = conn.getHeaderField("Location");
            if (conn.getResponseCode() / 100 != 3 || location == null) return conn;

            conn.disconnect();
            current = new URL(current, location);
        }
        throw new IOException("Too many redirects");
    }

    /** Returns the stream of a connection, even for error pages. Null if there is no content. */
    private static InputStream getStream(HttpURLConnection conn) throws IOException {
        return conn.getResponseCode() < 400 ? conn.getInputStream() : conn.getErrorStream();
    }

    /** Reads a page (all of it, some sites have tags outside the head). Returned as latin1, which keeps the original bytes. */
    private static String readHtml(InputStream stream) throws IOException {
        var html = new StringBuilder();
        if (stream == null) return "";
        try (var in = stream) {
            var buffer = new byte[10240];
            int read;
            while (html.length() < MAX_HTML && (read = in.read(buffer)) != -1) {
                html.append(new String(buffer, 0, read, ISO_8859_1));
            }
        }
        return html.toString();
    }

    // ------------------- parse -------------------

    // The page can be malicious: these patterns must not scan the text multiple times (unclosed elements extend until the end)
    private static final Pattern CHARSET = Pattern.compile("charset\\s*=\\s*[\"']?([\\w:.-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern IGNORED = Pattern.compile("<!--.*?(?:-->|\\z)|<script\\b.*?(?:</script|\\z)|<style\\b.*?(?:</style|\\z)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TITLE = Pattern.compile("<title\\b[^<>]*>([^<]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ELEMENT = Pattern.compile("<(meta|link)(?=[\\s/])", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile("[\\s/]*([^\\s=>/\"']+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>\"']+)))?");
    private static final Pattern ENTITY = Pattern.compile("&(?:#(\\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|(\\w+));");

    /** Extracts the known properties of an html (as latin1) */
    static List<Tag> parse(String latin1, String contentType) {
        var html = IGNORED.matcher(decode(latin1, contentType)).replaceAll("");
        var tags = new ArrayList<Tag>();

        var title = TITLE.matcher(html);
        if (title.find()) addTag(tags, "title", unescape(title.group(1)));

        var elements = ELEMENT.matcher(html);
        var position = 0;
        while (tags.size() < MAX_TAGS && elements.find(position)) {
            var attributes = new HashMap<String, String>();
            position = parseAttributes(html, elements.end(), attributes);

            if ("link".equalsIgnoreCase(elements.group(1))) {
                // <link rel="canonical" href="..."/>
                if ("canonical".equalsIgnoreCase(attributes.get("rel"))) addTag(tags, "canonical", attributes.get("href"));
                continue;
            }

            // <meta property="..." content="..."/>, some pages use 'name' instead
            var key = attributes.containsKey("property") ? attributes.get("property") : attributes.get("name");
            if (key == null) continue;
            key = key.trim().toLowerCase(Locale.ROOT);
            if (key.matches("(og|twitter|al|article|video|music|book|profile|product|fb):.+|description|author")) {
                addTag(tags, key, attributes.get("content"));
            }
        }

        return tags;
    }

    /** Adds a tag, unless empty or duplicated */
    private static void addTag(List<Tag> tags, String key, String value) {
        if (value == null || value.trim().isEmpty()) return;
        var tag = new Tag(key, value.trim());
        if (!tags.contains(tag)) tags.add(tag);
    }

    /** Extracts into [attributes] those of the element that starts at a specific position. Returns where it ends. */
    private static int parseAttributes(String html, int start, Map<String, String> attributes) {
        var matcher = ATTRIBUTE.matcher(html);
        while (matcher.region(start, html.length()).lookingAt()) {
            var value = matcher.group(2) != null ? matcher.group(2)
                    : matcher.group(3) != null ? matcher.group(3)
                    : matcher.group(4) != null ? matcher.group(4)
                    : "";
            var name = matcher.group(1).toLowerCase(Locale.ROOT);
            // the first one has priority
            if (!attributes.containsKey(name)) attributes.put(name, unescape(value));
            start = matcher.end();
        }
        return start;
    }

    /** Converts from latin1 to the charset of the page: from the header, the html or utf-8 by default */
    private static String decode(String latin1, String contentType) {
        var charset = UTF_8;
        for (var source : List.of(contentType, latin1)) {
            var matcher = CHARSET.matcher(source);
            if (!matcher.find()) continue;
            try {
                charset = Charset.forName(matcher.group(1));
                break;
            } catch (IllegalArgumentException ignored) {
                // unknown charset, try next
            }
        }
        return new String(latin1.getBytes(ISO_8859_1), charset);
    }

    /** Replaces html entities. [Html.fromHtml] is not used for the whole text because it changes tags and spaces. */
    private static String unescape(String text) {
        var matcher = ENTITY.matcher(text);
        var result = new StringBuilder();
        var last = 0;
        while (matcher.find()) {
            result.append(text, last, matcher.start());
            if (matcher.group(3) != null) {
                // &name;
                result.append("amp".equals(matcher.group(3)) ? "&" : Html.fromHtml(matcher.group()).toString());
            } else {
                // &#decimal; or &#xhexadecimal;
                var codePoint = matcher.group(1) != null ? Integer.parseInt(matcher.group(1)) : Integer.parseInt(matcher.group(2), 16);
                if (Character.isValidCodePoint(codePoint)) result.appendCodePoint(codePoint);
            }
            last = matcher.end();
        }
        return result.append(text, last, text.length()).toString();
    }

    // ------------------- utilities -------------------

    /** Returns true if both urls have the same host (ignoring www and mobile prefixes) */
    public static boolean isSameHost(String url1, String url2) {
        try {
            return getHost(url1).equals(getHost(url2));
        } catch (MalformedURLException e) {
            return false;
        }
    }

    private static String getHost(String url) throws MalformedURLException {
        return new URL(url).getHost().toLowerCase(Locale.ROOT).replaceFirst("^(www|m)\\.(?=.*\\.)", "");
    }
}
