package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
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
 * XMegaDrive (xmegadrive.com), a site of single videos.
 * xmegadrive.com/videos/NAME-OF-THE-VIDEO/ saves that video in the best quality the page offers.
 *
 * The site runs the common "KVS" video script: the page holds a "flashvars" block that lists the video files,
 * video_url (e.g. 480p), video_alt_url (e.g. 720p), video_alt_url2 ... each with a *_text label.
 */
public class XmegadriveRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(XmegadriveRipper.class);

    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?xmegadrive\\.com/(?:videos/([A-Za-z0-9_-]+)|embed/(\\d+))/?(?:[?#].*)?$");
    private static final Pattern FILE_VAR = Pattern.compile("(video(?:_alt)?_url\\d*)\\s*:\\s*'([^']+)'");
    private static final Pattern TEXT_VAR = Pattern.compile("(video(?:_alt)?_url\\d*)_text\\s*:\\s*'([^']*)'");
    private static final String SITE = "https://www.xmegadrive.com";

    private final Map<String, String> names = new HashMap<>();

    public XmegadriveRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "xmegadrive";
    }

    @Override
    protected String getDomain() {
        return "xmegadrive.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected xmegadrive.com/videos/NAME/ - got " + url);
        }
        return m.group(1) != null ? m.group(1) : "embed_" + m.group(2);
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
    public List<String> getURLsFromPage(Document page) {
        List<String> out = new ArrayList<>();
        String html = page.outerHtml();
        Map<String, String> files = new HashMap<>();
        Map<String, String> labels = new HashMap<>();
        List<String> order = new ArrayList<>();
        Matcher f = FILE_VAR.matcher(html);
        while (f.find()) {
            if (!files.containsKey(f.group(1))) {
                files.put(f.group(1), f.group(2));
                order.add(f.group(1));
            }
        }
        Matcher t = TEXT_VAR.matcher(html);
        while (t.find()) {
            labels.put(t.group(1), t.group(2));
        }
        String bestKey = null;
        int bestQuality = -1;
        for (String key : order) {
            if (!files.get(key).contains("/get_file/") && !files.get(key).contains(".mp4")) {
                continue;
            }
            Matcher q = Pattern.compile("(\\d{3,4})").matcher(labels.getOrDefault(key, ""));
            int quality = q.find() ? Integer.parseInt(q.group(1)) : 0;
            if (quality > bestQuality) {
                bestQuality = quality;
                bestKey = key;
            }
        }
        if (bestKey == null) {
            logger.warn("No video file listed on " + page.location());
            return out;
        }
        String file = files.get(bestKey).replace("&amp;", "&");
        if (file.startsWith("function/")) {
            logger.warn("The video address is scrambled (" + file.substring(0, Math.min(40, file.length())) + "...); trying it anyway");
            file = file.replaceFirst("^function/\\d+/", "");
        }
        String label = labels.getOrDefault(bestKey, "").trim();
        logger.info("Found video " + (label.isEmpty() ? "" : "(" + label + ") ") + file);
        Matcher link = LINK.matcher(url.toExternalForm());
        String slug = link.matches() ? (link.group(1) != null ? link.group(1) : "embed_" + link.group(2)) : "video";
        names.put(file, label.isEmpty() ? slug : slug + "_" + label);
        out.add(file);
        return out;
    }

    @Override
    protected void downloadURL(URL url, int index) {
        Map<String, String> options = new HashMap<>();
        options.put("referrer", SITE + "/");
        String name = names.get(url.toExternalForm());
        if (name != null) {
            options.put("fileName", name);
            options.put("extension", "mp4");
        }
        addURLToDownload(url, options);
    }
}
