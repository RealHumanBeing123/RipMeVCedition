package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.nodes.Document;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * Sen Manga (raw.senmanga.com / senmanga.com), one chapter per link:
 *   https://raw.senmanga.com/botsuraku-reiko-no-cinderella-gurume/40
 *   https://raw.senmanga.com/botsuraku-reiko-no-cinderella-gurume/40.444848
 *   https://raw.senmanga.com/api/read/botsuraku-reiko-no-cinderella-gurume/40.444848
 *
 * The page asks the site's own address api/read/SERIES/CHAPTER, which lists the chapter's pictures.
 */
public class SenmangaRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(SenmangaRipper.class);
    private static final String SITE = "https://raw.senmanga.com";
    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:raw\\.|www\\.)?senmanga\\.com/(?:api/read/)?([a-z0-9][a-z0-9_-]*)(?:/(\\d+(?:\\.\\d+)?))?(?:[/?#].*)?$");

    private String json;
    private String title = "";
    private String chapter = "";
    private String seriesSlug = null;
    private final Map<String, String> folderOf = new LinkedHashMap<>();

    public SenmangaRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "senmanga";
    }

    @Override
    protected String getDomain() {
        return "senmanga.com";
    }

    @Override
    public boolean canRip(URL url) {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() && !m.group(1).equals("api") && !m.group(1).equals("assets");
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected raw.senmanga.com/SERIES/CHAPTER - got " + url);
        }
        return m.group(2) == null ? m.group(1) : m.group(1) + "_" + m.group(2);
    }

    private String fetch(String slug, String chap) {
        String api = SITE + "/api/read/" + slug + "/" + chap;
        try {
            String body = Http.url(api).referrer(SITE + "/" + slug + "/" + chap).ignoreContentType().response().body();
            if (body != null && body.contains("\"pages\"")) {
                return body;
            }
            logger.warn("No picture list in the answer from " + api);
        } catch (IOException e) {
            logger.warn("The site refused " + api + " (" + e.getMessage() + ")");
        }
        return null;
    }


    /** Looks for the chapter list in a few likely places and finds the "40.444848" form of a plain "40". */
    private String lookUpFullChapter(String slug, String chap) {
        String[] places = {"/api/series/" + slug, "/api/manga/" + slug, "/api/info/" + slug,
                "/api/chapters/" + slug, "/api/read/" + slug, "/" + slug};
        for (String place : places) {
            try {
                String body = Http.url(SITE + place).referrer(SITE + "/" + slug).ignoreContentType().response().body();
                logger.info("Checked " + place + ": got " + (body == null ? 0 : body.length()) + " characters");
                if (body == null || !body.trim().startsWith("{")) {
                    continue;
                }
                JSONObject o = new JSONObject(body);
                JSONArray list = o.optJSONArray("chapterList");
                if (list == null) {
                    JSONObject s = o.optJSONObject("series");
                    list = s == null ? null : s.optJSONArray("chapterList");
                }
                if (list == null) {
                    list = o.optJSONArray("chapters");
                }
                if (list == null) {
                    continue;
                }
                Pattern want = Pattern.compile("^" + Pattern.quote(chap) + "\\.\\d+$");
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    for (String k : item.keySet()) {
                        String v = String.valueOf(item.opt(k));
                        Matcher w = want.matcher(v);
                        if (w.matches()) {
                            return v;
                        }
                        Matcher tail = Pattern.compile("(?:^|/)(" + Pattern.quote(chap) + "\\.\\d+)/?$").matcher(v);
                        if (tail.find()) {
                            return tail.group(1);
                        }
                    }
                }
                logger.warn("Chapter list found at " + place + " but chapter " + chap + " was not recognised in it. First entry: "
                        + (list.length() > 0 ? list.opt(0) : "none"));
            } catch (Exception e) {
                logger.info("Checked " + place + ": " + e.getMessage());
            }
        }
        return null;
    }

    @Override
    public Document getFirstPage() throws IOException {
        Matcher m = LINK.matcher(url.toExternalForm());
        m.matches();
        String slug = m.group(1);
        String chap = m.group(2);
        if (chap == null) {
            seriesSlug = slug;
            return new Document(SITE);
        }
        json = fetch(slug, chap);
        if (json == null && chap.contains(".")) {
            json = fetch(slug, chap.substring(0, chap.indexOf('.')));
        }
        if (json == null && !chap.contains(".")) {
            String full = lookUpFullChapter(slug, chap);
            if (full != null) {
                logger.info("Chapter " + chap + " is " + full + " on this site");
                json = fetch(slug, full);
            }
        }
        if (json == null) {
            logger.error("Could not get the chapter. Open the chapter in your browser, press F12, Network, XHR, "
                    + "reload, and use the address ending in a number like 40.444848 as the link.");
        }
        return new Document(SITE);
    }


    private List<String> ripSeries(String slug) {
        List<String> out = new ArrayList<>();
        try {
            String body = Http.url(SITE + "/api/manga/" + slug).referrer(SITE + "/" + slug).ignoreContentType().response().body();
            JSONObject o = new JSONObject(body);
            JSONArray list = o.optJSONArray("chapterList");
            if (list == null) {
                JSONObject s = o.optJSONObject("series");
                list = s == null ? null : s.optJSONArray("chapterList");
            }
            if (list == null) {
                logger.error("No chapter list found for " + slug);
                return out;
            }
            Pattern full = Pattern.compile("(?:^|/)(\\d+(?:\\.\\d+)?\\.\\d{4,})/?$");
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String found = null;
                for (String k : item.keySet()) {
                    Matcher w = full.matcher(String.valueOf(item.opt(k)));
                    if (w.find()) {
                        found = w.group(1);
                        break;
                    }
                }
                if (found == null) {
                    logger.warn("Could not read the chapter id from: " + item);
                } else {
                    ids.add(found);
                }
            }
            logger.info("Found " + ids.size() + " chapters");
            for (int i = ids.size() - 1; i >= 0 && !isStopped(); i--) { // list is newest first; rip oldest first
                String id = ids.get(i);
                String chBody = fetch(slug, id);
                if (chBody == null) {
                    logger.warn("Chapter " + id + " skipped");
                    continue;
                }
                JSONObject c = new JSONObject(chBody);
                JSONObject series = c.optJSONObject("series");
                String t = series == null ? slug : series.optString("title", slug);
                String folder = (t + " Chapter " + c.optString("chapter", id)).replaceAll("[\\\\/:*?\"<>|]", "_").trim();
                JSONArray pages = c.optJSONArray("pages");
                for (int j = 0; pages != null && j < pages.length(); j++) {
                    String u = pages.getString(j);
                    folderOf.put(u, folder + "|" + (j + 1));
                    out.add(u);
                }
                sleep(300);
            }
        } catch (Exception e) {
            logger.error("Could not read the series: " + e.getMessage(), e);
        }
        return out;
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        throw new IOException("No more pages");
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        List<String> out = new ArrayList<>();
        if (seriesSlug != null) {
            return ripSeries(seriesSlug);
        }
        if (json == null) {
            return out;
        }
        JSONObject o = new JSONObject(json);
        JSONObject series = o.optJSONObject("series");
        title = series == null ? "" : series.optString("title", "");
        chapter = o.optString("chapter", "");
        JSONArray pages = o.optJSONArray("pages");
        if (pages != null) {
            for (int i = 0; i < pages.length(); i++) {
                out.add(pages.getString(i));
            }
        }
        logger.info("Found " + out.size() + " pictures in chapter " + chapter);
        return out;
    }

    @Override
    protected void downloadURL(URL url, int index) {
        String folder = (title + " Chapter " + chapter).replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        String prefix = String.format("%03d_", index);
        String w = folderOf.get(url.toExternalForm());
        if (w != null) {
            folder = w.substring(0, w.lastIndexOf('|'));
            prefix = String.format("%03d_", Integer.parseInt(w.substring(w.lastIndexOf('|') + 1)));
        }
        Map<String, String> options = new LinkedHashMap<>();
        options.put("subdirectory", folder);
        options.put("prefix", prefix);
        options.put("referrer", SITE + "/");
        addURLToDownload(url, options);
    }
}
