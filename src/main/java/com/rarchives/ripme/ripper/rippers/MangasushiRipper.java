package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * Mangasushi (mangasushi.org), a "Madara" WordPress manga site. A series link (/manga/name/) rips every chapter
 * into its own folder; a chapter link (/manga/name/chapter-67/) rips that chapter only.
 *
 * A chapter page lists its pictures as img tags (address in data-src). The series page loads its chapter list
 * with a POST to /manga/name/ajax/chapters/ (older Madara: admin-ajax.php with action=manga_get_chapters).
 */
public class MangasushiRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(MangasushiRipper.class);
    private static final String SITE = "https://mangasushi.org";

    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?mangasushi\\.org/manga/([A-Za-z0-9._%-]+)(?:/(chapter-[A-Za-z0-9._%-]+))?(?:/|[?#].*)?$");

    private final Map<String, String> where = new ConcurrentHashMap<>();

    public MangasushiRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "mangasushi";
    }

    @Override
    protected String getDomain() {
        return "mangasushi.org";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected mangasushi.org/manga/name/ or .../manga/name/chapter-N/ - got " + url);
        }
        return m.group(2) == null ? m.group(1) : m.group(1) + "_" + m.group(2);
    }

    @Override
    public Document getFirstPage() throws IOException {
        return Http.url(url).referrer(SITE + "/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        throw new IOException("No more pages");
    }

    /** The picture addresses of one chapter page, in order. */
    static List<String> imagesOf(Document doc) {
        List<String> out = new ArrayList<>();
        for (Element img : doc.select(".reading-content img")) {
            String u = img.hasAttr("data-src") ? img.attr("data-src") : (img.hasAttr("data-lazy-src") ? img.attr("data-lazy-src") : img.attr("src"));
            u = u.trim();
            if (u.startsWith("//")) {
                u = "https:" + u;
            }
            if (u.startsWith("http") && !out.contains(u)) {
                out.add(u);
            }
        }
        return out;
    }

    /** Chapter slugs (chapter-N) found in a list of links, oldest first. */
    static List<String> chapterSlugsOf(Document list, String slug) {
        Set<String> found = new LinkedHashSet<>();
        Matcher m = Pattern.compile("/manga/" + Pattern.quote(slug) + "/(chapter-[A-Za-z0-9._%-]+)").matcher(list.outerHtml());
        while (m.find()) {
            found.add(m.group(1));
        }
        List<String> out = new ArrayList<>(found);
        out.sort((a, b) -> Double.compare(ManganatoRipper.number(a), ManganatoRipper.number(b)));
        return out;
    }

    private List<String> chapterList(String slug, Document page) throws IOException {
        List<String> slugs = chapterSlugsOf(page, slug);
        if (!slugs.isEmpty()) {
            return slugs;
        }
        try {
            Document list = Http.url(SITE + "/manga/" + slug + "/ajax/chapters/").referrer(SITE + "/manga/" + slug + "/")
                    .header("X-Requested-With", "XMLHttpRequest").data("x", "1").post();
            slugs = chapterSlugsOf(list, slug);
        } catch (IOException e) {
            logger.warn("ajax/chapters failed: " + e.getMessage());
        }
        if (slugs.isEmpty()) {
            Element holder = page.selectFirst("#manga-chapters-holder[data-id], [data-manga]");
            String id = holder == null ? "" : (holder.hasAttr("data-id") ? holder.attr("data-id") : holder.attr("data-manga"));
            if (!id.isEmpty()) {
                Map<String, String> form = new LinkedHashMap<>();
                form.put("action", "manga_get_chapters");
                form.put("manga", id);
                Document list = Http.url(SITE + "/wp-admin/admin-ajax.php").referrer(SITE + "/manga/" + slug + "/")
                        .header("X-Requested-With", "XMLHttpRequest").data(form).post();
                slugs = chapterSlugsOf(list, slug);
            }
        }
        if (slugs.isEmpty()) {
            throw new IOException("No chapter list found for " + slug + ". Send ripme.log.");
        }
        return slugs;
    }

    private List<String> chapterImages(Document doc, String chapter) {
        List<String> imgs = imagesOf(doc);
        if (imgs.isEmpty()) {
            logger.warn("No pictures found in " + chapter);
        }
        int i = 1;
        for (String img : imgs) {
            where.put(img, chapter + "|" + i++);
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
        String slug = m.group(1);
        if (m.group(2) != null) {
            queue(chapterImages(page, m.group(2)));
            return urls;
        }
        List<String> chapters;
        try {
            chapters = chapterList(slug, page);
        } catch (IOException e) {
            logger.error(e.getMessage());
            return urls;
        }
        logger.info("Found " + chapters.size() + " chapters");
        boolean first = true;
        for (String chapter : chapters) {
            if (isStopped()) {
                break;
            }
            try {
                if (!first) {
                    sleep(800);
                }
                first = false;
                Document doc = Http.url(SITE + "/manga/" + slug + "/" + chapter + "/").referrer(SITE + "/manga/" + slug + "/").get();
                queue(chapterImages(doc, chapter));
            } catch (IOException e) {
                logger.warn("Could not load " + chapter, e);
            }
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
