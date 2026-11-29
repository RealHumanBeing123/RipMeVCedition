package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.rarchives.ripme.ripper.HlsHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * BornToBeFuck (borntobefuck.com), a site of videos only.
 * borntobefuck.com/watch/35501 saves one video, borntobefuck.com/@NAME the videos shown on a model's page.
 *
 * Every video is an HLS stream. Its picture is https://content.zavastream.com/FOLDER/ID/thumbnail.jpg and the
 * playlist lies next to it: .../FOLDER/ID/index.m3u8 (a list of versions such as 720p/video.m3u8 and
 * 480p/video.m3u8, each a list of .ts pieces). The biggest version is saved, its pieces joined into one file.
 */
public class BornToBeFuckRipper extends HlsHTMLRipper {

    private static final Logger logger = LogManager.getLogger(BornToBeFuckRipper.class);

    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?borntobefuck\\.com/(?:watch/(\\d+)|@([A-Za-z0-9._-]+))/?(?:[?#].*)?$");
    private static final String SITE = "https://borntobefuck.com";
    private static final Pattern THUMB = Pattern.compile("^(https://content\\.zavastream\\.com/.+)/thumbnail\\.jpg.*$");

    public BornToBeFuckRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    protected String hlsReferer() {
        return SITE + "/";
    }

    @Override
    public String getHost() {
        return "borntobefuck";
    }

    @Override
    protected String getDomain() {
        return "borntobefuck.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected borntobefuck.com/watch/12345 or borntobefuck.com/@NAME - got " + url);
        }
        return m.group(1) != null ? "watch_" + m.group(1) : m.group(2);
    }

    @Override
    public Document getFirstPage() throws IOException {
        return Http.url(url).referrer(SITE + "/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        // The "Load more" button of model pages is not followed yet (its request is not known).
        throw new IOException("No more pages");
    }

    private static String playlistFor(String thumbnail) {
        Matcher m = THUMB.matcher(thumbnail == null ? "" : thumbnail.trim());
        return m.matches() ? m.group(1) + "/index.m3u8" : null;
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = LINK.matcher(url.toExternalForm());
        boolean watch = m.matches() && m.group(1) != null;
        if (watch) {
            String p = playlistFor(page.select("meta[property=og:image]").attr("content"));
            if (p != null) {
                out.add(p);
            }
        } else {
            for (Element a : page.select("a[href*=/watch/]")) {
                Element img = a.selectFirst("img.thumbnail, img[src*=zavastream.com]");
                if (img == null) {
                    continue;
                }
                String p = playlistFor(img.attr("src"));
                if (p != null) {
                    out.add(p);
                }
            }
            logger.info("This page shows " + out.size() + " videos");
        }
        if (out.isEmpty()) {
            logger.warn("No video found on " + url);
        }
        return new ArrayList<>(out);
    }

    @Override
    protected void downloadURL(URL url, int index) {
        try {
            sleep(1500);
            saveStream(url, index);
        } catch (Exception e) {
            logger.error("Could not save the video " + url + ": " + e.getMessage());
        }
    }
}
