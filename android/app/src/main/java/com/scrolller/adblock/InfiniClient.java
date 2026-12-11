package com.scrolller.adblock;

import android.os.Handler;
import android.os.Looper;
import android.text.Html;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class InfiniClient {
    interface SearchCallback {
        void onBatch(List<RedditPost> posts);
        void onComplete();
        void onError(String error);
    }

    interface AutocompleteCallback {
        void onSuggestions(List<String> suggestions);
    }

    private static final String BASE = "https://infini.wtf";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2);

    private static final Pattern USER_TOKEN =
            Pattern.compile("\\bu/([A-Za-z0-9_]+(?:-[A-Za-z0-9_]+)*)\\b");
    private static final Pattern CELL_SPLIT =
            Pattern.compile("<div\\s+class=\"grid-cell\\b");
    private static final Pattern ATTR_TITLE =
            Pattern.compile("data-title=\"([^\"]*)\"");
    private static final Pattern ATTR_UUID =
            Pattern.compile("data-uuid=\"([^\"]*)\"");
    private static final Pattern ATTR_SRC =
            Pattern.compile("data-src=\"([^\"]*)\"");
    private static final Pattern ATTR_FALLBACK =
            Pattern.compile("data-fallback-src=\"([^\"]*)\"");
    private static final Pattern ATTR_SUB_HTML =
            Pattern.compile("data-sub-html=\"([^\"]*)\"");
    private static final Pattern REDDIT_LINK =
            Pattern.compile("https?://(?:www\\.)?reddit\\.com(/r/([A-Za-z0-9_]+)/comments/([A-Za-z0-9]+)[^'\"\\s<>]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUBREDDIT_LABEL =
            Pattern.compile(">r/([A-Za-z0-9_]+)<", Pattern.CASE_INSENSITIVE);

    private InfiniClient() {}

    static void autocomplete(String query, AutocompleteCallback callback) {
        if (query == null || query.trim().length() < 2) {
            MAIN.post(() -> callback.onSuggestions(Collections.emptyList()));
            return;
        }
        final String trimmed = query.trim();
        EXECUTOR.execute(() -> {
            try {
                String url = BASE + "/autocomplete?query=" + URLEncoder.encode(trimmed, "UTF-8");
                String body = httpGet(url, "application/json");
                JSONObject json = new JSONObject(body);
                JSONArray arr = json.optJSONArray("suggestions");
                ArrayList<String> out = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String s = arr.optString(i, "").trim();
                        if (!s.isEmpty()) out.add(s);
                    }
                }
                MAIN.post(() -> callback.onSuggestions(out));
            } catch (Exception ignored) {
                MAIN.post(() -> callback.onSuggestions(Collections.emptyList()));
            }
        });
    }

    static void searchPosts(
            String query,
            String mediaFilter,
            int maxPages,
            SearchCallback callback
    ) {
        searchPostsFromPage(query, mediaFilter, 1, maxPages, callback);
    }

    static void searchPostsFromPage(
            String query,
            String mediaFilter,
            int startPage,
            int pageCount,
            SearchCallback callback
    ) {
        if (query == null || query.trim().isEmpty()) {
            MAIN.post(callback::onComplete);
            return;
        }
        final String trimmed = query.trim();
        final String slug = buildSearchSlug(trimmed);
        final int firstPage = Math.max(1, startPage);
        final int endPage = firstPage + Math.max(1, Math.min(4, pageCount)) - 1;
        EXECUTOR.execute(() -> {
            try {
                Set<String> seenIds = new HashSet<>();
                for (int page = firstPage; page <= endPage; page++) {
                    StringBuilder url = new StringBuilder(BASE)
                            .append("/search/")
                            .append(slug)
                            .append("?format=turbo_stream&nsfw=true&page=")
                            .append(page);
                    if ("image".equals(mediaFilter)) {
                        url.append("&media_type=image");
                    } else if ("video".equals(mediaFilter)) {
                        url.append("&media_type=video");
                    }
                    String html = httpGet(url.toString(), "text/vnd.turbo-stream.html, text/html");
                    List<RedditPost> batch = parseTurboStream(html, trimmed, seenIds);
                    if (batch.isEmpty()) break;
                    final List<RedditPost> delivered = batch;
                    MAIN.post(() -> callback.onBatch(delivered));
                }
                MAIN.post(callback::onComplete);
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : "Infini search failed";
                MAIN.post(() -> callback.onError(msg));
            }
        });
    }

    private static String buildSearchSlug(String raw) {
        Matcher m = USER_TOKEN.matcher(raw);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String user = m.group(1);
            String replacement = "u/" + (user != null ? user.replace("-", "--") : "");
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        String normalized = sb.toString().trim().replaceAll("\\s+", "-");
        String[] parts = normalized.split("/");
        StringBuilder encoded = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) encoded.append('/');
            try {
                encoded.append(URLEncoder.encode(parts[i], "UTF-8").replace("+", "%20"));
            } catch (Exception e) {
                encoded.append(parts[i]);
            }
        }
        return encoded.toString();
    }

    private static List<RedditPost> parseTurboStream(String html, String query, Set<String> seenIds) {
        ArrayList<RedditPost> out = new ArrayList<>();
        if (html == null || html.isEmpty()) return out;

        String[] parts = CELL_SPLIT.split(html);
        for (int i = 1; i < parts.length; i++) {
            String chunk = parts[i];
            int limit = Math.min(chunk.length(), 4000);
            String head = chunk.substring(0, limit);

            String src = unescapeHtml(matchGroup(ATTR_SRC, head));
            String fallback = unescapeHtml(matchGroup(ATTR_FALLBACK, head));
            String mediaUrl = !src.isEmpty() ? src : fallback;
            if (mediaUrl.isEmpty() || !mediaUrl.startsWith("http")) continue;

            String uuid = matchGroup(ATTR_UUID, head);
            String title = unescapeHtml(matchGroup(ATTR_TITLE, head));
            String subHtml = unescapeHtml(matchGroup(ATTR_SUB_HTML, head));

            String subreddit = "";
            String permalink = "";
            String postId = "";

            if (!subHtml.isEmpty()) {
                Matcher linkMatcher = REDDIT_LINK.matcher(subHtml);
                if (linkMatcher.find()) {
                    permalink = linkMatcher.group(1) != null ? linkMatcher.group(1) : "";
                    subreddit = linkMatcher.group(2) != null ? linkMatcher.group(2) : "";
                    String base36 = linkMatcher.group(3) != null ? linkMatcher.group(3) : "";
                    if (!base36.isEmpty()) postId = "t3_" + base36;
                }
                if (subreddit.isEmpty()) {
                    Matcher subMatcher = SUBREDDIT_LABEL.matcher(subHtml);
                    if (subMatcher.find() && subMatcher.group(1) != null) {
                        subreddit = subMatcher.group(1);
                    }
                }
            }

            if (postId.isEmpty()) {
                postId = !uuid.isEmpty() ? ("infini_" + uuid) : ("infini_" + mediaUrl.hashCode());
            }
            if (!seenIds.add(postId)) continue;

            String lower = mediaUrl.toLowerCase(Locale.US);
            boolean isVideo = lower.contains(".mp4") || lower.contains(".webm") || lower.contains("v.redd.it");
            boolean isGif = !isVideo && lower.contains(".gif");
            RedditPost.MediaKind kind = isVideo
                    ? RedditPost.MediaKind.VIDEO
                    : (isGif ? RedditPost.MediaKind.GIF : RedditPost.MediaKind.IMAGE);

            List<String> images = isVideo
                    ? Collections.emptyList()
                    : Collections.singletonList(mediaUrl);
            String videoUrl = isVideo ? mediaUrl : "";
            String posterUrl = !fallback.isEmpty() ? fallback : (isVideo ? "" : mediaUrl);

            RedditPost post = new RedditPost(
                    postId,
                    title.isEmpty() ? query : title,
                    "",
                    subreddit,
                    permalink,
                    mediaUrl,
                    0,
                    0,
                    System.currentTimeMillis() / 1000L,
                    false,
                    true,
                    kind,
                    images,
                    videoUrl,
                    posterUrl,
                    0,
                    0
            );
            post.sourceOrigin = "infini";
            post.searchMetadata = query;
            out.add(post);
        }
        return out;
    }

    private static String matchGroup(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() && m.group(1) != null ? m.group(1) : "";
    }

    private static String unescapeHtml(String value) {
        if (value == null || value.isEmpty()) return "";
        try {
            return Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString();
        } catch (Throwable ignored) {
            return value.replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&quot;", "\"")
                    .replace("&#39;", "'");
        }
    }

    private static String httpGet(String urlStr, String accept) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept", accept);
        int code = conn.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (stream != null) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
        }
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("HTTP " + code);
        }
        return sb.toString();
    }
}
