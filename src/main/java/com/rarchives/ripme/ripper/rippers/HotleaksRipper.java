package com.rarchives.ripme.ripper.rippers;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.ripper.HlsHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * Hotleaks (hotleaks.tv). hotleaks.tv/NAME rips a model, /NAME/photo only photos, /NAME/video only videos,
 * /NAME/photo/ID and /NAME/video/ID one post.
 *
 * Model pages load their items with an ajax call: GET hotleaks.tv/NAME?page=N&type=all|photos|videos&order=0
 * answers a JSON list (24+ items per page) whose entries have "type" (1 = video), "get_id", "player" (a photo's
 * full-size file) and "stream_url_play" (a video's address, scrambled). A post page holds the same: the photo in
 * an img[data-fancybox], the video in a jwplayer call f("..."). The scrambling (cut 16 characters off both ends,
 * reverse, base64) turns into the address of an HLS playlist (.m3u8), which is saved here by fetching its
 * segments and joining them into one file.
 */
public class HotleaksRipper extends HlsHTMLRipper {

    private static final Logger logger = LogManager.getLogger(HotleaksRipper.class);

    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?hotleaks\\.tv/([A-Za-z0-9._-]+)(?:/(photo|video)(?:/(\\d+))?)?/?(?:[?#].*)?$");
    private static final Set<String> RESERVED = Set.of("hot", "creators", "videos", "photos", "search", "usc2257",
            "view_incr", "m3u8", "login", "register", "dmca", "terms", "privacy", "contact", "about", "api");
    private static final String SITE = "https://hotleaks.tv";

    private int pageNo = 1;
    private int lastCount = 0;

    public HotleaksRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    protected String hlsReferer() {
        return SITE + "/";
    }

    @Override
    public String getHost() {
        return "hotleaks";
    }

    @Override
    protected String getDomain() {
        return "hotleaks.tv";
    }

    @Override
    public boolean canRip(URL url) {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() && !RESERVED.contains(m.group(1).toLowerCase());
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches() || RESERVED.contains(m.group(1).toLowerCase())) {
            throw new MalformedURLException("Expected hotleaks.tv/NAME or hotleaks.tv/NAME/photo/123 - got " + url);
        }
        StringBuilder sb = new StringBuilder(m.group(1));
        if (m.group(2) != null) {
            sb.append('_').append(m.group(2));
        }
        if (m.group(3) != null) {
            sb.append('_').append(m.group(3));
        }
        return sb.toString();
    }

    private String model() {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() ? m.group(1) : "";
    }

    private boolean isPost() {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() && m.group(3) != null;
    }

    private String ajaxType() {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (m.matches() && m.group(2) != null) {
            return "photo".equals(m.group(2)) ? "photos" : "videos";
        }
        return "all";
    }

    /** The site's scrambling of video addresses. */
    static String decode(String token) {
        if (token == null || token.length() <= 32) {
            return null;
        }
        String cut = token.substring(16, token.length() - 16);
        String reversed = new StringBuilder(cut).reverse().toString();
        try {
            return new String(Base64.getDecoder().decode(reversed), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private JSONArray fetchItems(int n) throws IOException {
        Http h = Http.url(SITE + "/" + model() + "?page=" + n + "&type=" + ajaxType() + "&order=0")
                .referrer(SITE + "/" + model()).ignoreContentType();
        h.header("X-Requested-With", "XMLHttpRequest");
        h.header("Accept", "application/json, text/javascript, */*; q=0.01");
        return h.getJSONArray();
    }

    private Document wrap(JSONArray items, int n) {
        Document d = Jsoup.parse("<html><body></body></html>", SITE + "/" + model() + "?page=" + n + "&type=" + ajaxType());
        d.body().attr("data-items", items.toString());
        return d;
    }

    @Override
    public Document getFirstPage() throws IOException {
        if (isPost()) {
            return Http.url(url).referrer(SITE + "/" + model()).get();
        }
        try {
            JSONArray items = fetchItems(1);
            lastCount = items.length();
            logger.info("Page 1: " + items.length() + " items");
            return wrap(items, 1);
        } catch (IOException | JSONException e) {
            logger.warn("The item list did not load (" + e.getMessage() + "); reading the page itself");
            return Http.url(url).referrer(SITE + "/").get();
        }
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        if (isPost() || !doc.body().hasAttr("data-items") || lastCount < 24) {
            throw new IOException("No more pages");
        }
        sleep(500);
        int n = pageNo + 1;
        JSONArray items;
        try {
            items = fetchItems(n);
        } catch (JSONException e) {
            throw new IOException("No more pages");
        }
        if (items.length() == 0) {
            throw new IOException("No more pages");
        }
        pageNo = n;
        lastCount = items.length();
        logger.info("Loaded page " + n + " (" + items.length() + " items)");
        return wrap(items, n);
    }

    private static final Pattern PLAYER_FILE = Pattern.compile("file:\\s*f\\(\"([^\"]+)\"\\)");

    @Override
    public List<String> getURLsFromPage(Document page) {
        Set<String> out = new LinkedHashSet<>();
        if (page.body() != null && page.body().hasAttr("data-items")) {
            JSONArray items = new JSONArray(page.body().attr("data-items"));
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                if (it.optInt("type", 0) == 1) {
                    String v = decode(it.optString("stream_url_play", ""));
                    if (v != null) {
                        out.add(v);
                    } else {
                        logger.warn("Could not read the video address of item " + it.optString("get_id"));
                    }
                } else {
                    String p = it.optString("player", "");
                    if (p.isEmpty()) {
                        p = it.optString("thumbnail", "").replace("_thumb", "");
                    }
                    if (!p.isEmpty()) {
                        out.add(p);
                    }
                }
            }
            return new ArrayList<>(out);
        }
        // a post page, or a model page whose list did not load
        Element photo = page.selectFirst(".photo-detail img[data-fancybox]");
        if (photo != null) {
            out.add(photo.absUrl("src").isEmpty() ? photo.attr("src") : photo.absUrl("src"));
        }
        for (Element script : page.select("script")) {
            Matcher m = PLAYER_FILE.matcher(script.data());
            if (m.find()) {
                String v = decode(m.group(1));
                if (v != null) {
                    out.add(v);
                }
            }
        }
        for (Element item : page.select(".light-gallery-item")) {
            String src = item.attr("data-src");
            if (!src.isEmpty()) {
                out.add(src);
            }
            String video = item.attr("data-video");
            if (!video.isEmpty()) {
                try {
                    String v = decode(new JSONObject(video).getJSONArray("source").getJSONObject(0).getString("src"));
                    if (v != null) {
                        out.add(v);
                    }
                } catch (JSONException e) {
                    // skip
                }
            }
        }
        if (out.isEmpty()) {
            logger.warn("No media found on " + url);
        }
        return new ArrayList<>(out);
    }

    @Override
    protected void downloadURL(URL url, int index) {
        if (url.getPath().endsWith(".m3u8")) {
            try {
                saveStream(url, index);
            } catch (IOException | RuntimeException e) {
                logger.error("Could not save the video " + url.getPath() + ": " + e.getMessage());
            } catch (Exception e) {
                logger.error("Could not save the video " + url.getPath() + ": " + e.getMessage());
            }
            return;
        }
        Map<String, String> options = new LinkedHashMap<>();
        options.put("prefix", getPrefix(index));
        options.put("referrer", SITE + "/");
        addURLToDownload(url, options);
    }
}
