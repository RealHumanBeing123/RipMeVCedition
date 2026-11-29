package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * Picazor (picazor.com). picazor.com/en/NAME rips a model (page after page: /en/NAME/page/2, /3 ...),
 * picazor.com/en/NAME/images or /videos only photos or videos, picazor.com/en/NAME/2440 one post.
 *
 * The pages are ordinary server-made HTML. A post page names its file in a JSON-LD block
 * (ImageObject / VideoObject "contentUrl"); a model page lists its posts as links /en/NAME/ID and repeats the
 * file addresses of some of them in its own JSON-LD "hasPart". Posts not covered there are opened one by one.
 */
public class PicazorRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(PicazorRipper.class);

    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?picazor\\.com/(?:([a-z]{2})/)?([A-Za-z0-9._-]+)"
                    + "(?:/(\\d+|images|videos|reels|albums|page/\\d+))?/?(?:[?#].*)?$");
    private static final Set<String> RESERVED = Set.of("images", "videos", "photos", "reels", "albums", "search",
            "trending", "creators", "models", "categories", "category", "tags", "tag", "login", "signup", "about",
            "contact", "dmca", "terms", "privacy", "2257", "uploads", "api", "profile", "week", "month", "year",
            "all", "new", "popular", "top", "favorites", "bookmarks", "discuss", "most-viewed", "most-liked");
    private static final String SITE = "https://picazor.com";

    private final Set<String> seenIds = new LinkedHashSet<>();
    private int pageNo = 1;

    public PicazorRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "picazor";
    }

    @Override
    protected String getDomain() {
        return "picazor.com";
    }

    @Override
    public boolean canRip(URL url) {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() && !RESERVED.contains(m.group(2).toLowerCase());
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches() || RESERVED.contains(m.group(2).toLowerCase())) {
            throw new MalformedURLException("Expected picazor.com/en/NAME or picazor.com/en/NAME/2440 - got " + url);
        }
        String part = m.group(3);
        if (part != null && (Character.isDigit(part.charAt(0)) || part.matches("images|videos|reels|albums"))) {
            return m.group(2) + "_" + part;
        }
        return m.group(2);
    }

    private String lang() {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() && m.group(1) != null ? m.group(1) : "en";
    }

    private String name() {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() ? m.group(2) : "";
    }

    private String part() {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() ? m.group(3) : null;
    }

    private boolean isPost() {
        String p = part();
        return p != null && Character.isDigit(p.charAt(0));
    }

    /** "" for the whole model, or "/images", "/videos"... */
    private String section() {
        String p = part();
        return p != null && p.matches("images|videos|reels|albums") ? "/" + p : "";
    }

    @Override
    public Document getFirstPage() throws IOException {
        return Http.url(url).referrer(SITE + "/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        if (isPost()) {
            throw new IOException("No more pages");
        }
        sleep(500);
        int n = pageNo + 1;
        String next = SITE + "/" + lang() + "/" + name() + section() + "/page/" + n;
        Document d;
        try {
            d = Http.url(next).referrer(SITE + "/" + lang() + "/" + name()).get();
        } catch (IOException e) {
            logger.info("No page " + n + " (" + e.getMessage() + "); that was the last one");
            throw new IOException("No more pages");
        }
        pageNo = n;
        logger.info("Loaded page " + n);
        return d;
    }

    /** The file named by a post's JSON-LD (ImageObject / VideoObject), or null. */
    static String contentUrlOf(Document page) {
        for (Element ld : page.select("script[type=application/ld+json]")) {
            try {
                JSONObject o = new JSONObject(ld.data());
                String type = o.optString("@type", "");
                if (("ImageObject".equals(type) || "VideoObject".equals(type)) && !o.optString("contentUrl", "").isEmpty()) {
                    return o.getString("contentUrl");
                }
            } catch (JSONException e) {
                // some other block
            }
        }
        return null;
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        List<String> out = new ArrayList<>();
        if (isPost()) {
            String file = contentUrlOf(page);
            if (file == null) {
                String og = page.select("meta[property=og:image]").attr("content");
                // a video's picture is named like the video plus ".jpg"
                file = og.endsWith(".mp4.jpg") ? og.substring(0, og.length() - 4) : og;
            }
            if (file != null && !file.isEmpty()) {
                out.add(file);
            } else {
                logger.warn("No file found on " + url);
            }
            return out;
        }
        // addresses the model page already tells us (id -> file)
        Map<String, String> known = new HashMap<>();
        for (Element ld : page.select("script[type=application/ld+json]")) {
            try {
                JSONObject o = new JSONObject(ld.data());
                JSONArray parts = o.optJSONArray("hasPart");
                for (int i = 0; parts != null && i < parts.length(); i++) {
                    JSONObject p = parts.getJSONObject(i);
                    Matcher im = Pattern.compile("/(\\d+)$").matcher(p.optString("url", ""));
                    if (im.find() && !p.optString("contentUrl", "").isEmpty()) {
                        known.put(im.group(1), p.getString("contentUrl"));
                    }
                }
            } catch (JSONException e) {
                // some other block
            }
        }
        // the posts on this page, in order
        Pattern postLink = Pattern.compile("/" + Pattern.quote(name()) + "/(\\d+)/?$");
        Set<String> ids = new LinkedHashSet<>();
        for (Element a : page.select("a[href]")) {
            Matcher m = postLink.matcher(a.attr("href"));
            if (m.find() && !seenIds.contains(m.group(1))) {
                ids.add(m.group(1));
            }
        }
        if (ids.isEmpty()) {
            logger.info("No new posts on this page - done");
            return out;
        }
        for (String id : ids) {
            if (isStopped()) {
                break;
            }
            seenIds.add(id);
            String file = known.get(id);
            if (file == null) {
                try {
                    sleep(400);
                    Document post = Http.url(SITE + "/" + lang() + "/" + name() + "/" + id)
                            .referrer(SITE + "/" + lang() + "/" + name()).get();
                    file = contentUrlOf(post);
                } catch (IOException e) {
                    logger.warn("Could not open post " + id + ": " + e.getMessage());
                }
            }
            if (file != null) {
                out.add(file);
            }
        }
        return out;
    }

    @Override
    protected void downloadURL(URL url, int index) {
        Map<String, String> options = new LinkedHashMap<>();
        options.put("prefix", getPrefix(index));
        options.put("referrer", SITE + "/");
        addURLToDownload(url, options);
    }
}
