package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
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
import org.jsoup.nodes.Document;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * Manga UP! (manga-up.com). A chapter link (/titles/438/chapters/84411) rips that chapter. A series link
 * (/titles/438) rips the chapters the series page shows (the site only shows the newest and oldest few
 * until you press "View more", so for long series paste the chapter links).
 * The picture addresses are in the data block inside the chapter's web page.
 */
public class MangaupRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(MangaupRipper.class);
    private static final String SITE = "https://www.manga-up.com";
    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?manga-up\\.com/titles/(\\d+)(?:/chapters/(\\d+))?(?:[/?#].*)?$");
    private static final Pattern IMAGE = Pattern.compile(
            "imageUrl\\\\+\":\\\\+\"(https://ja-img\\.manga-up\\.com/secure/[^\"\\\\]+(?:\\\\u0026[^\"\\\\]+)?)");

    private final Map<String, String> where = new LinkedHashMap<>();
    private int queued = 0;

    public MangaupRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "manga-up";
    }

    @Override
    protected String getDomain() {
        return "manga-up.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected manga-up.com/titles/ID or /titles/ID/chapters/ID - got " + url);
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

    /** Picture addresses, in reading order, found in the page's source. */
    static List<String> imagesIn(String html) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = IMAGE.matcher(html);
        while (m.find()) {
            out.add(m.group(1).replace("\\u0026", "&"));
        }
        return new ArrayList<>(out);
    }

    private void ripChapter(String chapterId, String referer) throws IOException {
        String html = Http.url(SITE + "/titles/" + titleId() + "/chapters/" + chapterId).referrer(referer)
                .ignoreContentType().response().body();
        List<String> images = imagesIn(html);
        logger.info("Chapter " + chapterId + ": " + images.size() + " pictures");
        int i = 1;
        for (String u : images) {
            if (isStopped()) {
                return;
            }
            try {
                where.put(u, "chapter_" + chapterId + "|" + i++);
                downloadURL(new java.net.URI(u).toURL(), ++queued);
            } catch (Exception e) {
                logger.warn("Skipping bad address " + u, e);
            }
        }
    }

    private String titleId() {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() ? m.group(1) : "";
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            return new ArrayList<>();
        }
        try {
            if (m.group(2) != null) {
                ripChapter(m.group(2), SITE + "/");
                return new ArrayList<>();
            }
            Set<String> ids = new LinkedHashSet<>();
            Matcher c = Pattern.compile("/titles/" + m.group(1) + "/chapters/(\\d+)").matcher(page.outerHtml());
            while (c.find()) {
                ids.add(c.group(1));
            }
            logger.info("Found " + ids.size() + " chapters on the series page");
            for (String id : ids) {
                if (isStopped()) {
                    break;
                }
                try {
                    ripChapter(id, url.toExternalForm());
                    sleep(700);
                } catch (IOException e) {
                    logger.warn("Could not load chapter " + id, e);
                }
            }
        } catch (IOException e) {
            logger.error("Could not read the chapter: " + e.getMessage(), e);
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
