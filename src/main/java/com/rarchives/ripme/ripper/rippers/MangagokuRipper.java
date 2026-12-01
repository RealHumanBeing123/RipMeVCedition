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
import org.jsoup.nodes.Element;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * MangaGoku (mangagoku.com) and MangaKakalot (mangakakalot.gg), the same kind of site as MangaNato.
 * A series link (.../manga/name) rips every chapter into its own folder; a chapter link
 * (.../manga/name/chapter-14) rips only that chapter.
 *
 * The pictures of a chapter are ordinary img tags whose address ends in name/14/0.webp, name/14/1.webp ...
 * MangaKakalot sits behind a Cloudflare "Just a moment" check; if that is what comes back, the log says so.
 */
public class MangagokuRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(MangagokuRipper.class);

    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?(mangagoku\\.com|mangakakalot\\.gg)/manga/([A-Za-z0-9._-]+)(?:/(chapter-[A-Za-z0-9._-]+))?(?:[/?#].*)?$");

    public MangagokuRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "mangagoku";
    }

    @Override
    protected String getDomain() {
        return "mangagoku.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    private String site() {
        Matcher m = LINK.matcher(url.toExternalForm());
        return "https://www." + (m.matches() ? m.group(1) : "mangagoku.com");
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected mangagoku.com/manga/name or .../manga/name/chapter-N - got " + url);
        }
        return m.group(3) == null ? m.group(2) : m.group(2) + "_" + m.group(3);
    }

    @Override
    public Document getFirstPage() throws IOException {
        Matcher m = LINK.matcher(url.toExternalForm());
        boolean series = m.matches() && m.group(3) == null;
        try {
            Document doc = Http.url(url).referrer(site() + "/").get();
            checkChallenge(doc);
            return doc;
        } catch (IOException e) {
            if (!series) {
                throw e;
            }
            // A series page may be blocked while the chapter list address (used below) still answers.
            logger.warn("Could not read the series page (" + e.getMessage() + "); trying the chapter list directly");
            return org.jsoup.Jsoup.parse("<html></html>", site() + "/");
        }
    }

    private static void checkChallenge(Document doc) throws IOException {
        String title = doc.title();
        if (title != null && title.toLowerCase().contains("just a moment")) {
            throw new IOException("The site answered with a Cloudflare 'Just a moment' check instead of the page. "
                    + "A Java program cannot pass that check, so this site cannot be ripped right now.");
        }
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        throw new IOException("No more pages");
    }

    /** The picture addresses of one chapter page, in page order. */
    static List<String> imagesOf(Document doc, String slug) {
        Pattern pic = Pattern.compile("/" + Pattern.quote(slug) + "/[^/]+/(\\d+)\\.(?:webp|jpe?g|png|avif)(?:\\?.*)?$");
        Map<Integer, String> byNumber = new java.util.TreeMap<>();
        for (Element img : doc.select("img[src]")) {
            String src = img.absUrl("src");
            if (src.isEmpty()) {
                src = img.attr("src");
            }
            Matcher m = pic.matcher(src);
            if (m.find()) {
                byNumber.putIfAbsent(Integer.parseInt(m.group(1)), src);
            }
        }
        return new ArrayList<>(byNumber.values());
    }

    /** Every chapter-N link of a series page (links in the page text as well as in its scripts). */
    static List<String> chapterSlugsOf(Document page, String slug) {
        Set<String> found = new LinkedHashSet<>();
        Matcher m = Pattern.compile("/manga/" + Pattern.quote(slug) + "/(chapter-[0-9][A-Za-z0-9._-]*)").matcher(page.outerHtml());
        while (m.find()) {
            found.add(m.group(1));
        }
        List<String> list = new ArrayList<>(found);
        list.sort((a, b) -> Double.compare(ManganatoRipper.number(a), ManganatoRipper.number(b)));
        return list;
    }

    private List<String> chapterList(String slug, Document page) throws IOException {
        List<String> slugs = chapterSlugsOf(page, slug);
        if (!slugs.isEmpty()) {
            return slugs;
        }
        // The site's own page asks for /api/manga/NAME/chapters?limit=50&offset=0, then offset=50, ...
        Set<String> all = new LinkedHashSet<>();
        String lastBody = "";
        String api = site() + "/api/manga/" + slug + "/chapters";
        for (int offset = 0; offset < 20000; offset += 50) {
            String call = api + "?limit=50&offset=" + offset;
            String body;
            try {
                body = Http.url(call).referrer(site() + "/manga/" + slug).header("Accept", "application/json, text/plain, */*")
                        .ignoreContentType().response().body();
            } catch (IOException e) {
                logger.warn("Could not read the chapter list " + call + ": " + e.getMessage());
                break;
            }
            lastBody = body;
            if (offset == 0) {
                logger.debug("Chapter list answer began: " + (body.length() > 300 ? body.substring(0, 300) : body));
            }
            int before = all.size();
            all.addAll(ManganatoRipper.chapterSlugs(body));
            if (all.size() == before) {
                break;
            }
            sleep(500);
        }
        slugs = new ArrayList<>(all);
        slugs.sort((a, b) -> Double.compare(ManganatoRipper.number(a), ManganatoRipper.number(b)));
        if (slugs.isEmpty()) {
            String snippet = lastBody.length() > 300 ? lastBody.substring(0, 300) : lastBody;
            throw new IOException("No chapter list found on the series page or at " + api
                    + ". Answer began: " + snippet + " - send ripme.log and the Response tab text of that address.");
        }
        return slugs;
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
        String slug = m.group(2);
        List<String> chapters = new ArrayList<>();
        Document first = null;
        if (m.group(3) != null) {
            chapters.add(m.group(3));
            first = page;
        } else {
            try {
                chapters = chapterList(slug, page);
                logger.info("Found " + chapters.size() + " chapters");
            } catch (IOException e) {
                logger.error(e.getMessage());
                return urls;
            }
        }
        boolean firstRequest = true;
        for (String chapter : chapters) {
            if (isStopped()) {
                break;
            }
            try {
                Document doc;
                if (first != null) {
                    doc = first;
                    first = null;
                } else {
                    if (!firstRequest) {
                        sleep(800);
                    }
                    doc = Http.url(site() + "/manga/" + slug + "/" + chapter).referrer(site() + "/manga/" + slug).get();
                    checkChallenge(doc);
                }
                firstRequest = false;
                List<String> images = imagesOf(doc, slug);
                if (images.isEmpty()) {
                    logger.warn("No pictures found in " + slug + " " + chapter);
                }
                queue(images);
            } catch (IOException e) {
                logger.warn("Could not load " + slug + " " + chapter, e);
            }
        }
        return urls;
    }

    @Override
    protected void downloadURL(URL url, int index) {
        Map<String, String> options = new LinkedHashMap<>();
        // .../name/14/3.webp -> folder "chapter-14", file 004
        Matcher c = Pattern.compile("/([^/]+)/([^/]+)/(\\d+)\\.[A-Za-z0-9]+(?:\\?.*)?$").matcher(url.toExternalForm());
        if (c.find()) {
            options.put("subdirectory", "chapter-" + c.group(2));
            options.put("prefix", String.format("%03d_", Integer.parseInt(c.group(3)) + 1));
        } else {
            options.put("prefix", getPrefix(index));
        }
        options.put("referrer", site() + "/");
        addURLToDownload(url, options);
    }
}
