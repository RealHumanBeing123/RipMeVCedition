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
import org.jsoup.nodes.Element;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * Gangan Online (ganganonline.com). A chapter link (/title/35/chapter/259) rips that chapter; a series link
 * (/title/35) rips every chapter that is free to read in the browser.
 * The pages are listed in the JSON block (__NEXT_DATA__) inside the chapter's web page.
 */
public class GanganonlineRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(GanganonlineRipper.class);
    private static final String SITE = "https://www.ganganonline.com";
    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?ganganonline\\.com/title/(\\d+)(?:/chapter/(\\d+))?(?:[/?#].*)?$");

    private final Map<String, String> where = new LinkedHashMap<>();
    private int queued = 0;

    public GanganonlineRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "ganganonline";
    }

    @Override
    protected String getDomain() {
        return "ganganonline.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected ganganonline.com/title/ID or /title/ID/chapter/ID - got " + url);
        }
        return m.group(2) == null ? "title_" + m.group(1) : "title_" + m.group(1) + "_chapter_" + m.group(2);
    }

    @Override
    public Document getFirstPage() throws IOException {
        return Http.url(url).referrer(SITE + "/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        throw new IOException("No more pages");
    }

    @Override
    public boolean hasASAPRipping() {
        return true;
    }

    static JSONObject nextData(Document doc) {
        Element e = doc.getElementById("__NEXT_DATA__");
        if (e == null) {
            return null;
        }
        return new JSONObject(e.data());
    }

    /** Full picture addresses of one chapter; skips the advertising pages at the end. */
    static List<String> pagesOf(JSONObject chapterData) {
        List<String> out = new ArrayList<>();
        JSONArray pages = chapterData.getJSONArray("pages");
        for (int i = 0; i < pages.length(); i++) {
            JSONObject p = pages.getJSONObject(i);
            JSONObject img = p.optJSONObject("image");
            if (img == null) {
                continue;
            }
            String u = img.optString("imageUrl", "");
            if (u.isEmpty() || u.contains("extra_manga_page")) {
                continue;
            }
            out.add(u.startsWith("http") ? u : SITE + u);
        }
        return out;
    }

    private void queue(String folder, List<String> pages) {
        int i = 1;
        for (String u : pages) {
            if (isStopped()) {
                return;
            }
            try {
                where.put(u, folder + "|" + i++);
                downloadURL(new java.net.URI(u).toURL(), ++queued);
            } catch (Exception e) {
                logger.warn("Skipping bad address " + u, e);
            }
        }
    }

    private void ripChapter(Document page, String fallbackName) {
        JSONObject root = nextData(page);
        if (root == null) {
            logger.error("The page has no chapter data (maybe the chapter is only in the app)");
            return;
        }
        JSONObject data = root.getJSONObject("props").getJSONObject("pageProps").getJSONObject("data");
        String name = data.optString("chapterName", fallbackName);
        List<String> pages = pagesOf(data);
        logger.info("Chapter " + name + ": " + pages.size() + " pictures");
        queue(name.replaceAll("[\\\\/:*?\"<>|]", "_"), pages);
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            return new ArrayList<>();
        }
        try {
            if (m.group(2) != null) {
                ripChapter(page, "chapter_" + m.group(2));
                return new ArrayList<>();
            }
            JSONObject root = nextData(page);
            JSONArray chapters = root.getJSONObject("props").getJSONObject("pageProps").getJSONObject("data")
                    .getJSONObject("default").getJSONArray("chapters");
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < chapters.length(); i++) {
                JSONObject c = chapters.getJSONObject(i);
                // chapters with an app link are only readable in the phone app
                if (c.optString("appLaunchUrl", "").isEmpty() && c.optInt("id", 0) > 0) {
                    ids.add(String.valueOf(c.optInt("id", 0)));
                }
            }
            logger.info("Found " + ids.size() + " chapters readable on the website");
            for (String id : ids) {
                if (isStopped()) {
                    break;
                }
                try {
                    Document chapterPage = Http.url(SITE + "/title/" + m.group(1) + "/chapter/" + id).referrer(url.toExternalForm()).get();
                    ripChapter(chapterPage, "chapter_" + id);
                    sleep(700);
                } catch (IOException e) {
                    logger.warn("Could not load chapter " + id, e);
                }
            }
        } catch (Exception e) {
            logger.error("Could not read the page data: " + e.getMessage(), e);
        }
        return new ArrayList<>();
    }

    @Override
    protected void downloadURL(URL url, int index) {
        Map<String, String> options = new LinkedHashMap<>();
        String w = where.get(url.toExternalForm());
        if (w != null) {
            String[] parts = w.split("\\|");
            options.put("subdirectory", parts[0]);
            options.put("prefix", String.format("%03d_", Integer.parseInt(parts[1])));
        } else {
            options.put("prefix", getPrefix(index));
        }
        options.put("referrer", SITE + "/");
        addURLToDownload(url, options);
    }
}
