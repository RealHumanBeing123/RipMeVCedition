package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * Hitomi.la. Links look like https://hitomi.la/doujinshi/some-title-japanese-3765219.html (or /manga/, /cg/,
 * /gamecg/, /imageset/, or /reader/3765219.html); the number at the end is the gallery id.
 *
 * The site works like this (the same steps its own page runs in the browser):
 *   1. https://ltn.gold-usergeneratedcontent.net/galleries/ID.js lists every picture (hash, name, haswebp, ...).
 *   2. https://ltn.gold-usergeneratedcontent.net/gg.js holds three small pieces: b (a folder number),
 *      s(hash) (a number worked out from the end of the hash) and m(number) (picks server 1 or 2).
 *   3. A picture lives at https://w{1+m}.gold-usergeneratedcontent.net/{b}{s}/{hash}.webp
 *      and the site only answers when the Referer is https://hitomi.la/
 */
public class HitomiRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(HitomiRipper.class);

    private static final String LTN = "https://ltn.gold-usergeneratedcontent.net";
    private static final String DOMAIN = "gold-usergeneratedcontent.net";
    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?hitomi\\.la/[^/?#]+/(?:[^?#]*?[-/])?([0-9]+)\\.html(?:[?#].*)?$");

    private String galleryJs = null;

    public HitomiRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "hitomi";
    }

    @Override
    public String getDomain() {
        return "hitomi.la";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    /**
     * Titles in the link can hold Japanese letters, spaces, % codes and other odd characters. Only the number at the
     * end matters, so the link is shortened to https://hitomi.la/reader/NUMBER.html before anything else sees it.
     */
    @Override
    public URL sanitizeURL(URL url) throws MalformedURLException, URISyntaxException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (m.matches()) {
            return new java.net.URI("https://hitomi.la/reader/" + m.group(1) + ".html").toURL();
        }
        return url;
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (m.matches()) {
            return m.group(1);
        }
        throw new MalformedURLException("Expected hitomi URL format: "
                + "https://hitomi.la/manga/some-title-ID.html - got " + url + " instead");
    }

    private String fetch(String address) throws IOException {
        return Http.url(address).referrer("https://hitomi.la/").ignoreContentType().response().body();
    }

    private String galleryJs() throws IOException {
        if (galleryJs == null) {
            try {
                galleryJs = fetch(LTN + "/galleries/" + getGID(url) + ".js");
            } catch (MalformedURLException e) {
                throw new IOException(e);
            }
        }
        return galleryJs;
    }

    @Override
    public String getAlbumTitle(URL url) throws MalformedURLException, URISyntaxException {
        try {
            String js = galleryJs();
            String title = new JSONObject(js.substring(js.indexOf('{'))).optString("title", "");
            title = title.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
            if (!title.isEmpty()) {
                return getHost() + "_" + getGID(url) + "_" + title;
            }
        } catch (Exception e) {
            logger.info("Falling back to the plain gallery id as the folder name");
        }
        return super.getAlbumTitle(url);
    }

    @Override
    public Document getFirstPage() throws IOException {
        galleryJs();
        return Jsoup.parse("<html></html>");
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        throw new IOException("No more pages");
    }

    // ---- the three little functions of gg.js ----

    static final class Gg {
        String b = "";
        final Set<Integer> cases = new HashSet<>();
        int caseValue = 1;
        int defaultValue = 0;

        static Gg parse(String js) {
            Gg gg = new Gg();
            Matcher b = Pattern.compile("\\bb\\s*:\\s*['\"]([^'\"]*)['\"]").matcher(js);
            if (b.find()) {
                gg.b = b.group(1);
            }
            int mStart = js.indexOf("m:");
            String mBody = mStart >= 0 ? js.substring(mStart) : js;
            Matcher d = Pattern.compile("var\\s+o\\s*=\\s*(\\d+)\\s*;").matcher(mBody);
            if (d.find()) {
                gg.defaultValue = Integer.parseInt(d.group(1));
            }
            Matcher c = Pattern.compile("case\\s+(\\d+)\\s*:").matcher(mBody);
            while (c.find()) {
                gg.cases.add(Integer.parseInt(c.group(1)));
            }
            Matcher v = Pattern.compile("case\\s+\\d+\\s*:\\s*o\\s*=\\s*(\\d+)\\s*;").matcher(mBody);
            if (v.find()) {
                gg.caseValue = Integer.parseInt(v.group(1));
            } else {
                Matcher w = Pattern.compile("o\\s*=\\s*(\\d+)\\s*;\\s*break").matcher(mBody);
                if (w.find()) {
                    gg.caseValue = Integer.parseInt(w.group(1));
                }
            }
            return gg;
        }

        int m(int g) {
            return cases.contains(g) ? caseValue : defaultValue;
        }

        /** the number made from the last three hex characters: the last one first, then the two before it */
        static int s(String hash) {
            Matcher m = Pattern.compile("(..)(.)$").matcher(hash);
            return m.find() ? Integer.parseInt(m.group(2) + m.group(1), 16) : 0;
        }
    }

    /** Asks the server if a .webp version exists (the site flag is often 0 although it does). */
    static boolean webpWorks(Gg gg, String hash) {
        int g = Gg.s(hash);
        String address = "https://w" + (1 + gg.m(g)) + "." + DOMAIN + "/" + gg.b + g + "/" + hash + ".webp";
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new URL(address).openConnection();
                c.setRequestMethod("HEAD");
                c.setRequestProperty("Referer", "https://hitomi.la/");
                c.setRequestProperty("User-Agent", "Mozilla/5.0");
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                int code = c.getResponseCode();
                c.disconnect();
                if (code == 200) {
                    return true;
                }
                if (code == 404 || code == 403) {
                    return false;
                }
            } catch (Exception e) {
                // try again
            }
            try {
                Thread.sleep(1000L * (attempt + 1));
            } catch (InterruptedException ie) {
                return false;
            }
        }
        return false;
    }

    /** Address of one picture. dir is "webp", "avif" or "images" (original file). */
    static String imageUrl(Gg gg, JSONObject file) {
        String hash = file.getString("hash");
        String name = file.optString("name", "");
        String dir;
        String ext;
        if (file.optInt("haswebp", 0) == 1 || webpWorks(gg, hash)) {
            dir = "webp";
            ext = "webp";
        } else if (file.optInt("hasavif", 0) == 1) {
            dir = "avif";
            ext = "avif";
        } else {
            dir = "images";
            ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "jpg";
        }
        int g = Gg.s(hash);
        String sub;
        if (dir.equals("webp")) {
            sub = "w" + (1 + gg.m(g));
        } else if (dir.equals("avif")) {
            sub = "a" + (1 + gg.m(g));
        } else {
            sub = "a";
        }
        String path = dir.equals("images") ? "images/" : "";
        return "https://" + sub + "." + DOMAIN + "/" + path + gg.b + g + "/" + hash + "." + ext;
    }

    @Override
    public List<String> getURLsFromPage(Document doc) {
        List<String> result = new ArrayList<>();
        try {
            String js = galleryJs();
            JSONObject info = new JSONObject(js.substring(js.indexOf('{')));
            JSONArray files = info.getJSONArray("files");
            Gg gg = Gg.parse(fetch(LTN + "/gg.js"));
            logger.info("Gallery has " + files.length() + " pictures; gg.b=" + gg.b + ", " + gg.cases.size() + " server rules");
            for (int i = 0; i < files.length(); i++) {
                result.add(imageUrl(gg, files.getJSONObject(i)));
            }
        } catch (Exception e) {
            logger.error("Could not read the gallery: " + e.getMessage(), e);
        }
        return result;
    }

    @Override
    public void downloadURL(URL url, int index) {
        Map<String, String> options = new LinkedHashMap<>();
        options.put("prefix", getPrefix(index));
        options.put("referrer", "https://hitomi.la/");
        addURLToDownload(url, options);
    }
}
