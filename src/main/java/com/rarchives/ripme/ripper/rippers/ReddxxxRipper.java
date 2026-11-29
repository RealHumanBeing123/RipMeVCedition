package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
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
 * Reddxxx (reddxxx.com), a viewer for NSFW Reddit posts.
 * reddxxx.com/r/SUB/comments/ID/title rips one post (all pictures of a gallery, or the video), and
 * reddxxx.com/r/SUB rips the posts the page lists.
 *
 * The pages are Next.js pages: a <script id="__NEXT_DATA__"> block holds the post ("props.pageProps.post") or the
 * list of posts ("props.pageProps.postData.children"). Each post has "Media": entries with an id such as
 * abc123.jpg and a type (image, video, gif, preview, thumbnail). The files are on https://cdnN.reddxxx.com/ID,
 * where N varies from file to file, so the ripper asks each server in turn which one has the file.
 */
public class ReddxxxRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(ReddxxxRipper.class);

    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?reddxxx\\.com/(?:r/([A-Za-z0-9_]+)(?:/comments/([a-z0-9]+)(?:/[^/?#]*)?)?"
                    + "|c/([A-Za-z0-9_]+))/?(?:[?#].*)?$");
    private static final Pattern REDGIFS = Pattern.compile("^https?://[a-zA-Z0-9.]*redgifs\\.com/watch/([a-zA-Z0-9_-]+).*$");
    private static final String SITE = "https://reddxxx.com";
    private static final String[] CDNS = { "cdn7", "cdn6", "cdn5", "cdn4", "cdn3", "cdn2", "cdn1", "cdn8", "cdn9", "cdn10" };
    private static final Map<String, String> CDN_OF = new java.util.concurrent.ConcurrentHashMap<>();

    public ReddxxxRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "reddxxx";
    }

    @Override
    protected String getDomain() {
        return "reddxxx.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected reddxxx.com/r/SUB, reddxxx.com/r/SUB/comments/ID/... or reddxxx.com/c/CATEGORY - got " + url);
        }
        if (m.group(3) != null) {
            Matcher sub = Pattern.compile("[?&]subreddit=([A-Za-z0-9_]+)").matcher(url.toExternalForm());
            return "c_" + m.group(3) + (sub.find() ? "_" + sub.group(1) : "");
        }
        return m.group(2) == null ? m.group(1) : m.group(1) + "_" + m.group(2);
    }

    @Override
    public Document getFirstPage() throws IOException {
        return Http.url(url).referrer(SITE + "/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        // Only the posts on the page itself are known so far (see the note in getURLsFromPage).
        throw new IOException("No more pages");
    }

    static JSONObject pageProps(Document page) {
        Element s = page.selectFirst("script#__NEXT_DATA__");
        if (s == null) {
            return null;
        }
        try {
            return new JSONObject(s.data()).getJSONObject("props").getJSONObject("pageProps");
        } catch (JSONException e) {
            return null;
        }
    }

    /** The files of one post: every picture, or the biggest video; the preview only if nothing else exists. */
    static List<String> mediaOf(JSONObject post) {
        List<String> out = new ArrayList<>();
        JSONArray media = post.optJSONArray("Media");
        String bestVideo = null;
        int bestWidth = -1;
        String preview = null;
        for (int i = 0; media != null && i < media.length(); i++) {
            JSONObject m = media.optJSONObject(i);
            if (m == null) {
                continue;
            }
            String id = m.optString("id", "");
            String type = m.optString("type", "");
            if (id.isEmpty()) {
                continue;
            }
            if ("thumbnail".equals(type)) {
                continue;
            }
            if ("preview".equals(type)) {
                preview = id;
            } else if ("video".equals(type) || "gif".equals(type)) {
                if (m.optInt("width", 0) > bestWidth) {
                    bestWidth = m.optInt("width", 0);
                    bestVideo = id;
                }
            } else if (!out.contains(id)) {
                out.add(id);
            }
        }
        if (bestVideo != null) {
            // The site's own copy of a video sits behind a Cloudflare check that RipMe cannot pass, but the
            // original on RedGIFs can be fetched, so use that when the post came from there.
            Matcher rg = REDGIFS.matcher(post.optString("source", ""));
            String src = post.optString("source", "");
            Matcher direct = Pattern.compile("^https?://(?:i\\.redd\\.it|i\\.imgur\\.com)/[^?#]+\\.(?:gif|mp4|gifv)$").matcher(src);
            if (rg.matches()) {
                out.add("https://www.redgifs.com/watch/" + rg.group(1));
            } else if (direct.matches()) {
                // Reddit / Imgur hosted animation: the original file is public
                out.add(src.endsWith(".gifv") ? src.substring(0, src.length() - 4) + "mp4" : src);
            } else {
                out.add(bestVideo);
            }
        }
        if (out.isEmpty() && preview != null) {
            out.add(preview);
        }
        return out;
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        Set<String> ids = new LinkedHashSet<>();
        JSONObject props = pageProps(page);
        if (props == null) {
            logger.warn("No page data found on " + url);
            return new ArrayList<>();
        }
        JSONObject post = props.optJSONObject("post");
        if (post != null) {
            ids.addAll(mediaOf(post));
        }
        JSONObject list = props.optJSONObject("postData");
        JSONArray children = list == null ? null : list.optJSONArray("children");
        for (int i = 0; children != null && i < children.length(); i++) {
            JSONObject p = children.optJSONObject(i);
            if (p != null) {
                ids.addAll(mediaOf(p));
            }
        }
        if (ids.isEmpty()) {
            logger.warn("No media found on " + url);
        }
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            // the number of the file server is settled when downloading; keep the id in the address
            out.add(id.startsWith("http") ? id : "https://cdn7.reddxxx.com/" + id);
        }
        return out;
    }

    /** Asks the file servers in turn which one has the file; remembers the answer. */
    private static String findServer(String id) {
        String known = CDN_OF.get(id);
        if (known != null) {
            return known;
        }
        for (String cdn : CDNS) {
            String candidate = "https://" + cdn + ".reddxxx.com/" + id;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(candidate).openConnection();
                c.setRequestMethod("HEAD");
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("User-agent", USER_AGENT);
                c.setRequestProperty("Referer", SITE + "/");
                int code = c.getResponseCode();
                c.disconnect();
                if (code == 200 || code == 206) {
                    CDN_OF.put(id, candidate);
                    return candidate;
                }
            } catch (IOException e) {
                // try the next one
            }
        }
        return null;
    }

    @Override
    protected void downloadURL(URL url, int index) {
        if (url.getHost().endsWith("redgifs.com")) {
            try {
                String video = RedgifsRipper.getVideoURL(url);
                sleep(1500);
                Map<String, String> o = new LinkedHashMap<>();
                o.put("prefix", getPrefix(index));
                o.put("referrer", "https://www.redgifs.com/");
                addURLToDownload(new URL(video), o);
            } catch (Exception e) {
                logger.error("Could not get the RedGIFs video for " + url + ": " + e.getMessage());
            }
            return;
        }
        if (!url.getHost().endsWith("reddxxx.com")) {
            Map<String, String> o = new LinkedHashMap<>();
            o.put("prefix", getPrefix(index));
            o.put("referrer", "https://www.reddit.com/");
            addURLToDownload(url, o);
            return;
        }
        String id = url.getPath().replaceFirst("^/", "");
        String found = findServer(id);
        if (found == null) {
            logger.warn("No file server answered for " + id + "; trying cdn7 anyway");
            found = url.toExternalForm();
        }
        Map<String, String> options = new LinkedHashMap<>();
        options.put("prefix", getPrefix(index));
        options.put("referrer", SITE + "/");
        try {
            addURLToDownload(new URL(found), options);
        } catch (MalformedURLException e) {
            logger.error("Bad address " + found);
        }
    }
}
