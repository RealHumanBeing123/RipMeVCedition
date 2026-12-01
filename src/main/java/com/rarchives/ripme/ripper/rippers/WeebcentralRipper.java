package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * Weeb Central (weebcentral.com). A series link (/series/ID/Name) rips every chapter into its own folder;
 * a chapter link (/chapters/ID) rips that chapter only.
 *
 * The chapter list comes from /series/ID/full-chapter-list and a chapter's pictures from
 * /chapters/ID/images?is_prev=False&amp;reading_style=long_strip - the same two requests the site's own page makes.
 */
public class WeebcentralRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(WeebcentralRipper.class);
    private static final String SITE = "https://weebcentral.com";

    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?weebcentral\\.com/(series|chapters)/([A-Za-z0-9]+)(?:/([^/?#]+))?(?:[/?#].*)?$");

    private final Map<String, String> where = new ConcurrentHashMap<>();

    public WeebcentralRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "weebcentral";
    }

    @Override
    protected String getDomain() {
        return "weebcentral.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected weebcentral.com/series/ID/Name or weebcentral.com/chapters/ID - got " + url);
        }
        if (m.group(1).equals("series") && m.group(3) != null && !m.group(3).equals("full-chapter-list")) {
            return m.group(3);
        }
        return (m.group(1).equals("series") ? "series_" : "chapter_") + m.group(2);
    }

    @Override
    public Document getFirstPage() throws IOException {
        return Http.url(url).referrer(SITE + "/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        throw new IOException("No more pages");
    }

    /** chapter id -> label such as "Chapter 141", oldest first. */
    static LinkedHashMap<String, String> chaptersOf(Document list) {
        LinkedHashMap<String, String> newestFirst = new LinkedHashMap<>();
        Pattern id = Pattern.compile("/chapters/([A-Za-z0-9]+)");
        Pattern label = Pattern.compile("((?:Chapter|Episode|Volume|Vol\\.?|Ch\\.?|Special|Extra)[^\\n]*?)\\s*(?:Last Read|\\d{4}-\\d\\d-\\d\\dT|$)");
        for (Element a : list.select("a[href*=/chapters/]")) {
            Matcher m = id.matcher(a.attr("href"));
            if (!m.find() || newestFirst.containsKey(m.group(1))) {
                continue;
            }
            String text = a.text().trim();
            Matcher l = label.matcher(text);
            String name = l.find() ? l.group(1).trim() : m.group(1);
            newestFirst.put(m.group(1), name);
        }
        List<String> ids = new ArrayList<>(newestFirst.keySet());
        Collections.reverse(ids);
        LinkedHashMap<String, String> oldestFirst = new LinkedHashMap<>();
        for (String k : ids) {
            oldestFirst.put(k, newestFirst.get(k));
        }
        return oldestFirst;
    }

    /** The picture addresses in the answer of the chapter's images request. */
    static List<String> imagesOf(Document fragment) {
        List<String> out = new ArrayList<>();
        for (Element img : fragment.select("img")) {
            String u = img.hasAttr("src") ? img.attr("src") : img.attr("data-src");
            if (u.isEmpty()) {
                u = img.attr("data-src");
            }
            u = u.trim();
            if (u.startsWith("//")) {
                u = "https:" + u;
            }
            if (u.startsWith("http") && !u.contains("/static/") && !out.contains(u)) {
                out.add(u);
            }
        }
        return out;
    }

    private static String folderName(String label) {
        return label.replaceAll("[\\\\/:*?\"<>|]", "_").replaceAll("\\s+", "_");
    }

    private List<String> chapterImages(String chapterId, String label) throws IOException {
        String api = SITE + "/chapters/" + chapterId + "/images?is_prev=False&reading_style=long_strip&current_page=1";
        Document fragment = Http.url(api).referrer(SITE + "/chapters/" + chapterId)
                .header("HX-Request", "true").header("HX-Target", "chapter-images").get();
        List<String> imgs = imagesOf(fragment);
        if (imgs.isEmpty()) {
            String html = fragment.outerHtml();
            logger.warn("No pictures found in " + label + ". Answer began: " + (html.length() > 300 ? html.substring(0, 300) : html));
        }
        int i = 1;
        for (String img : imgs) {
            where.put(img, folderName(label) + "|" + i++);
        }
        return imgs;
    }

    private int queued = 0;

    /** Downloads start as soon as each chapter is read, instead of after the whole series has been read. */
    @Override
    public boolean hasASAPRipping() {
        return true;
    }

    private void queue(List<String> images) {
        for (String img : images) {
            if (isStopped()) {
                return;
            }
            try {
                downloadURL(new java.net.URI(img.trim().replace(" ", "%20")).toURL(), ++queued);
            } catch (Exception e) {
                logger.warn("Skipping bad picture address " + img, e);
            }
        }
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        List<String> urls = new ArrayList<>();
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            return urls;
        }
        try {
            if (m.group(1).equals("chapters")) {
                String title = page.title().replaceAll("\\s*\\|.*$", "").trim();
                queue(chapterImages(m.group(2), title.isEmpty() ? m.group(2) : title));
                return urls;
            }
            Document list = Http.url(SITE + "/series/" + m.group(2) + "/full-chapter-list").referrer(url.toExternalForm()).get();
            LinkedHashMap<String, String> chapters = chaptersOf(list);
            if (chapters.isEmpty()) {
                chapters = chaptersOf(page);
            }
            logger.info("Found " + chapters.size() + " chapters");
            boolean first = true;
            for (Map.Entry<String, String> c : chapters.entrySet()) {
                if (isStopped()) {
                    break;
                }
                try {
                    if (!first) {
                        sleep(800);
                    }
                    first = false;
                    queue(chapterImages(c.getKey(), c.getValue()));
                } catch (IOException e) {
                    logger.warn("Could not load " + c.getValue(), e);
                }
            }
        } catch (IOException e) {
            logger.error("Could not read the chapter list: " + e.getMessage());
        }
        return urls;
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
