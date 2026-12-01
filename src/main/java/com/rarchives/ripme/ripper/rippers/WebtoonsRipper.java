package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jsoup.Connection.Response;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * WEBTOON (webtoons.com). A series link (.../name/list?title_no=7525) rips every episode into its own folder;
 * an episode link (.../name/episode-1/viewer?title_no=7525&amp;episode_no=1) rips that episode only.
 *
 * The episode page holds the pictures as img tags of class "_images" with the real address in data-url.
 * The series page lists ten episodes per page (&amp;page=2, 3, ...).
 */
public class WebtoonsRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(WebtoonsRipper.class);

    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?webtoons\\.com/([A-Za-z-_]+)/([A-Za-z0-9_-]+)/([A-Za-z0-9_-]+)/(list|[A-Za-z0-9_-]+/viewer)(?:\\?(.*))?$");
    private static final Pattern EPISODE_NO = Pattern.compile("episode_no=(\\d+)");

    private Map<String, String> cookies = new HashMap<>();
    /** picture address -> "episode-N|index" so downloadURL can file it properly */
    private final Map<String, String> where = new ConcurrentHashMap<>();

    public WebtoonsRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "webtoons";
    }

    @Override
    public String getDomain() {
        return "www.webtoons.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getAlbumTitle(URL url) throws MalformedURLException, URISyntaxException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (m.matches()) {
            return getHost() + "_" + m.group(3);
        }
        return super.getAlbumTitle(url);
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected webtoons.com/LANG/GENRE/NAME/list?title_no=N or an episode link - got " + url);
        }
        return m.group(3);
    }

    private boolean isEpisodeLink() {
        Matcher m = LINK.matcher(url.toExternalForm());
        return m.matches() && !m.group(4).equals("list");
    }

    @Override
    public Document getFirstPage() throws IOException {
        Response resp = Http.url(url).referrer("https://www.webtoons.com/").response();
        cookies = new HashMap<>(resp.cookies());
        cookies.put("needCOPPA", "false");
        cookies.put("needCCPA", "false");
        cookies.put("needGDPR", "false");
        return Http.url(url).cookies(cookies).referrer("https://www.webtoons.com/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        throw new IOException("No more pages");
    }

    /** The picture addresses of one episode page, in order. */
    static List<String> imagesOf(Document doc) {
        List<String> out = new ArrayList<>();
        for (Element img : doc.select("img._images")) {
            String u = img.attr("data-url");
            if (u.isEmpty()) {
                u = img.attr("src");
            }
            int q = u.indexOf("?type");
            if (q > 0) {
                u = u.substring(0, q);
            }
            if (u.startsWith("http") && !out.contains(u)) {
                out.add(u);
            }
        }
        return out;
    }

    /** Episode number -> link of every episode on one list page. */
    static Map<Integer, String> episodesOf(Document doc) {
        Map<Integer, String> out = new TreeMap<>();
        for (Element a : doc.select("a.detail_list_link[href], li._episodeItem a[href]")) {
            String href = a.absUrl("href");
            if (href.isEmpty()) {
                href = a.attr("href");
            }
            Matcher m = EPISODE_NO.matcher(href);
            if (m.find()) {
                out.putIfAbsent(Integer.parseInt(m.group(1)), href);
            }
        }
        return out;
    }

    @Override
    public List<String> getURLsFromPage(Document doc) {
        List<String> result = new ArrayList<>();
        if (isEpisodeLink()) {
            Matcher n = EPISODE_NO.matcher(url.toExternalForm());
            String ep = n.find() ? n.group(1) : "1";
            addEpisode(result, imagesOf(doc), ep);
            return result;
        }
        Map<Integer, String> episodes = new TreeMap<>();
        Document page = doc;
        String base = url.toExternalForm().replaceAll("[&?]page=\\d+", "");
        for (int p = 1; p < 500 && !isStopped(); p++) {
            if (p > 1) {
                sleep(600);
                try {
                    page = Http.url(base + (base.contains("?") ? "&" : "?") + "page=" + p).cookies(cookies)
                            .referrer("https://www.webtoons.com/").get();
                } catch (IOException e) {
                    logger.warn("Could not load list page " + p, e);
                    break;
                }
            }
            int before = episodes.size();
            episodes.putAll(episodesOf(page));
            if (episodes.size() == before) {
                break;
            }
        }
        logger.info("Found " + episodes.size() + " episodes");
        boolean first = true;
        for (Map.Entry<Integer, String> e : episodes.entrySet()) {
            if (isStopped()) {
                break;
            }
            try {
                if (!first) {
                    sleep(600);
                }
                first = false;
                Document ep = Http.url(e.getValue()).cookies(cookies).referrer(base).get();
                List<String> imgs = imagesOf(ep);
                if (imgs.isEmpty()) {
                    logger.warn("No pictures found in episode " + e.getKey() + " (locked or needs login?)");
                }
                addEpisode(result, imgs, String.valueOf(e.getKey()));
            } catch (IOException ex) {
                logger.warn("Could not load episode " + e.getKey(), ex);
            }
        }
        return result;
    }

    private int queued = 0;

    /** Downloads start as soon as each episode is read, instead of after the whole series has been read. */
    @Override
    public boolean hasASAPRipping() {
        return true;
    }

    private void addEpisode(List<String> result, List<String> imgs, String episode) {
        int i = 1;
        for (String img : imgs) {
            where.put(img, "episode-" + episode + "|" + i++);
            try {
                downloadURL(new java.net.URI(img).toURL(), ++queued);
            } catch (Exception e) {
                logger.warn("Skipping bad picture address " + img, e);
            }
        }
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
        options.put("referrer", "https://www.webtoons.com/");
        addURLToDownload(url, options);
    }
}
