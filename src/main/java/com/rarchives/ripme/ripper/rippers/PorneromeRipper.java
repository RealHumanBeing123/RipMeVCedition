package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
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
 * Pornerome (pornerome.com) and XXXCoomer (xxxcoomer.com, the same site under another name), an archive of creators' posts.
 * pornerome.com/model/onlyfans/338170/belledelphine (xxxcoomer.com/creator/onlyfans/347569/NAME, onlyfaphouse.com/c/onlyfans/327325/NAME, coomerfans.com/u/fansly/330289/NAME) saves every post of a creator (all pages),
 * pornerome.com/post/73783008/338170/onlyfans/belledelphine saves one post.
 *
 * A model page lists the posts (a "View Post" link each, 20 per page, "Next" goes on). Each post page holds
 * the photos and videos of that post in its "post-body".
 */
public class PorneromeRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(PorneromeRipper.class);

    private static final Pattern MODEL = Pattern.compile(
            "^https?://(?:www\\.)?(?:pornerome|xxxcoomer|onlyfaphouse|coomerfans)\\.com/(?:model|creator|c|u)/([A-Za-z0-9_-]+)/(\\d+)/([^/?#]+)/?(?:[?#].*)?$");
    // post/ID/CREATORID/PLATFORM/NAME  (coomerfans.com: p/ID/CREATORID/PLATFORM, without the name)
    private static final Pattern POST = Pattern.compile(
            "^https?://(?:www\\.)?(?:pornerome|xxxcoomer|onlyfaphouse|coomerfans)\\.com/(?:post/(\\d+)/(\\d+)/([A-Za-z0-9_-]+)/([^/?#]+)|p/(\\d+)/(\\d+)/([A-Za-z0-9_-]+))/?(?:[?#].*)?$");
    private static final Pattern MEDIA_EXT = Pattern.compile("(?i)\\.(jpe?g|png|gif|webp|mp4|webm|mov|m4v)(?:[?#].*)?$");
    

    public PorneromeRipper(URL url) throws IOException {
        super(url);
    }

    /** pornerome.com, xxxcoomer.com, onlyfaphouse.com and coomerfans.com are built the same way */
    private String siteName() {
        String h = url == null ? "" : url.getHost();
        return h.contains("xxxcoomer") ? "xxxcoomer" : h.contains("onlyfaphouse") ? "onlyfaphouse"
                : h.contains("coomerfans") ? "coomerfans" : "pornerome";
    }

    private String site() {
        return "https://" + siteName() + ".com";
    }

    @Override
    public String getHost() {
        return siteName();
    }

    @Override
    protected String getDomain() {
        return siteName() + ".com";
    }

    @Override
    public boolean canRip(URL url) {
        String u = url.toExternalForm();
        return MODEL.matcher(u).matches() || POST.matcher(u).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = MODEL.matcher(url.toExternalForm());
        if (m.matches()) {
            return m.group(3);
        }
        m = POST.matcher(url.toExternalForm());
        if (m.matches()) {
            return m.group(1) != null ? m.group(4) + "_post_" + m.group(1) : "creator" + m.group(6) + "_post_" + m.group(5);
        }
        throw new MalformedURLException("Expected pornerome.com/model/onlyfans/ID/NAME or pornerome.com/post/... - got " + url);
    }

    private boolean isPost() {
        return POST.matcher(url.toExternalForm()).matches();
    }

    @Override
    public Document getFirstPage() throws IOException {
        return Http.url(url).referrer(site() + "/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        if (isPost()) {
            throw new IOException("No more pages");
        }
        Element next = doc.selectFirst(".pagination-bottom a.next, a.next");
        if (next == null || next.attr("abs:href").isEmpty()) {
            throw new IOException("No more pages");
        }
        sleep(1000);
        logger.info("Loading " + next.attr("abs:href"));
        return Http.url(next.attr("abs:href")).referrer(doc.location()).get();
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        Set<String> out = new LinkedHashSet<>();
        if (isPost()) {
            out.addAll(mediaOfPost(page));
        } else {
            List<String> posts = new ArrayList<>();
            for (Element a : page.select(".posts-list a.view-post")) {
                String href = a.attr("abs:href");
                if (!href.isEmpty() && !posts.contains(href)) {
                    posts.add(href);
                }
            }
            logger.info("This page lists " + posts.size() + " posts");
            for (String post : posts) {
                if (isStopped()) {
                    break;
                }
                try {
                    sleep(800);
                    Document d = Http.url(post).referrer(page.location()).get();
                    out.addAll(mediaOfPost(d));
                } catch (IOException e) {
                    logger.warn("Could not open the post " + post + ": " + e.getMessage());
                }
            }
        }
        return new ArrayList<>(out);
    }

    /** The photos and videos shown in one post. */
    private List<String> mediaOfPost(Document d) {
        Set<String> found = new LinkedHashSet<>();
        for (Element e : d.select(".post-body a[href]")) {
            String h = e.attr("abs:href");
            if (MEDIA_EXT.matcher(h).find() && h.contains("/") && !h.startsWith(site() + "/post/")) {
                found.add(h);
            }
        }
        for (Element v : d.select(".post-body video[src], .post-body video source[src], .post-body video[poster]")) {
            String h = v.attr("abs:src");
            if (!h.isEmpty()) {
                found.add(h);
            }
        }
        for (Element img : d.select(".post-body img[src]")) {
            String h = img.attr("abs:src");
            if (!h.isEmpty()) {
                found.add(h);
            }
        }
        if (found.isEmpty()) {
            logger.warn("No photos or videos found on " + d.location());
        }
        return new ArrayList<>(found);
    }

    @Override
    protected void downloadURL(URL url, int index) {
        Map<String, String> options = new HashMap<>();
        options.put("referrer", site() + "/");
        addURLToDownload(url, options);
    }
}
