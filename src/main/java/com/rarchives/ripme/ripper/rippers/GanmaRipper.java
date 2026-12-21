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
import org.jsoup.nodes.Document;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * GANMA! (ganma.jp). A reader link (ganma.jp/web/reader/NAME/STORY-ID/0) rips that episode; a series link
 * (ganma.jp/web/magazine/NAME) rips every episode listed on it that can be read.
 *
 * The reader page contains one signed web address that works for every picture of the episode
 * (the pictures are named 1.jpg, 2.jpg, 3.jpg ...), so the ripper tries numbers until the site says no.
 */
public class GanmaRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(GanmaRipper.class);
    private static final String SITE = "https://ganma.jp";
    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?ganma\\.jp/(?:web/)?(reader|magazine)/([^/?#]+)(?:/([0-9a-f]{8}-[0-9a-f-]{27}))?(?:[/?#].*)?$");
    private static final Pattern SIGNED = Pattern.compile(
            "(https://[a-z0-9.-]+\\.cloudfront\\.net/story_[0-9a-f-]+_pages_\\d+_orig/)\\d+\\.jpg\\?Policy=([A-Za-z0-9_~=%-]+)"
                    + "(?:&amp;|&|\\\\u0026)Signature=([A-Za-z0-9_~=%-]+)(?:&amp;|&|\\\\u0026)Key-Pair-Id=([A-Z0-9]+)");
    private static final Pattern STORY = Pattern.compile(
            "storyId\\\\+\":\\\\+\"([0-9a-f]{8}-[0-9a-f-]{27})\\\\+\",\\\\+\"title\\\\+\":\\\\+\"([^\"\\\\]+)");

    private final Map<String, String> where = new LinkedHashMap<>();
    private int queued = 0;

    public GanmaRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "ganma";
    }

    @Override
    protected String getDomain() {
        return "ganma.jp";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected ganma.jp/web/reader/NAME/ID/0 or ganma.jp/web/magazine/NAME - got " + url);
        }
        return m.group(3) == null ? m.group(2) : m.group(2) + "_" + m.group(3).substring(0, 8);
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

    /** {base address, policy, signature, key id} of the first signed picture address in the page source, or null. */
    static String[] signedParts(String html) {
        Matcher m = SIGNED.matcher(html);
        if (!m.find()) {
            return null;
        }
        return new String[] {m.group(1), m.group(2), m.group(3), m.group(4)};
    }

    private static String pictureUrl(String[] p, int n) {
        return p[0] + n + ".jpg?Policy=" + p[1] + "&Signature=" + p[2] + "&Key-Pair-Id=" + p[3];
    }

    private static boolean exists(String address, int n) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new URL(address).openConnection();
                c.setRequestMethod("GET");
                c.setRequestProperty("Range", "bytes=0-0");
                c.setRequestProperty("Referer", SITE + "/");
                c.setRequestProperty("Origin", SITE);
                c.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8");
                c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                int code = c.getResponseCode();
                c.disconnect();
                if (code == 200 || code == 206) {
                    return true;
                }
                logger.info("Picture " + n + " check: server answered " + code);
                if (code == 403 || code == 404) {
                    return false;
                }
            } catch (IOException e) {
                logger.info("Picture " + n + " check failed: " + e);
            }
            try {
                Thread.sleep(800L * (attempt + 1));
            } catch (InterruptedException ie) {
                return false;
            }
        }
        return false;
    }

    private void ripStory(String html, String folder) {
        String[] parts = signedParts(html);
        if (parts == null) {
            logger.warn("No picture address found for " + folder + " (is the episode free to read?)");
            return;
        }
        int found = 0;
        for (int n = 1; n <= 500 && !isStopped(); n++) {
            String address = pictureUrl(parts, n);
            if (!exists(address, n)) {
                if (n == 1) {
                    logger.warn("First picture address was refused: " + address);
                }
                break;
            }
            found++;
            try {
                where.put(address, folder + "|" + n);
                downloadURL(new java.net.URI(address).toURL(), ++queued);
            } catch (Exception e) {
                logger.warn("Skipping bad address " + address, e);
            }
        }
        logger.info(folder + ": " + found + " pictures");
    }

    private static String folderName(String t) {
        String n = t.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return n.isEmpty() ? "episode" : n;
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            return new ArrayList<>();
        }
        try {
            if (m.group(1).equals("reader")) {
                String title = page.title().split("[｜|]")[0];
                ripStory(page.outerHtml(), folderName(title));
                return new ArrayList<>();
            }
            Matcher s = STORY.matcher(page.outerHtml().replace("\\\\\\\"", "\\\""));
            Map<String, String> stories = new LinkedHashMap<>();
            while (s.find()) {
                stories.putIfAbsent(s.group(1), s.group(2));
            }
            logger.info("Found " + stories.size() + " episodes on the series page");
            for (Map.Entry<String, String> e : stories.entrySet()) {
                if (isStopped()) {
                    break;
                }
                try {
                    Document reader = Http.url(SITE + "/web/reader/" + m.group(2) + "/" + e.getKey() + "/0")
                            .referrer(url.toExternalForm()).get();
                    ripStory(reader.outerHtml(), folderName(e.getValue()));
                    sleep(800);
                } catch (IOException ex) {
                    logger.warn("Could not load episode " + e.getValue(), ex);
                }
            }
        } catch (Exception e) {
            logger.error("Could not read the page: " + e.getMessage(), e);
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
            options.put("fileName", String.format("%03d", Integer.parseInt(parts[1])));
            options.put("extension", "jpg");
        } else {
            options.put("prefix", getPrefix(index));
        }
        options.put("referrer", SITE + "/");
        addURLToDownload(url, options);
    }
}
