package com.rarchives.ripme.ripper.rippers;

import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * Kadokomi / ComicWalker (comic-walker.com).
 *   Episode: https://comic-walker.com/detail/KC_006067_S/episodes/KC_0060670005200011_E
 *   Series:  https://comic-walker.com/detail/KC_006067_S   (every episode listed on the page that can be read)
 *
 * The page lists the episodes; for each one the site's viewer address returns the picture list.
 * The picture files are lightly scrambled (XOR with a short key that comes with each picture); this
 * ripper unscrambles them and saves normal picture files.
 */
public class ComicwalkerRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(ComicwalkerRipper.class);
    private static final String SITE = "https://comic-walker.com";
    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:www\\.)?comic-walker\\.com/detail/([A-Za-z0-9_]+)(?:/episodes/([A-Za-z0-9_]+))?(?:[/?#].*)?$");

    public ComicwalkerRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "comic-walker";
    }

    @Override
    protected String getDomain() {
        return "comic-walker.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected comic-walker.com/detail/WORKCODE[/episodes/EPISODECODE] - got " + url);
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

    @Override
    public boolean hasASAPRipping() {
        return true;
    }

    /** Turns the first 16 hex characters of the picture's hash into the 8 key bytes; every byte of the file is XORed with them in turn. */
    static byte[] keyFromHash(String hash) {
        byte[] key = new byte[8];
        for (int i = 0; i < 8; i++) {
            key[i] = (byte) Integer.parseInt(hash.substring(i * 2, i * 2 + 2), 16);
        }
        return key;
    }

    static byte[] xor(byte[] data, byte[] key) {
        byte[] out = new byte[data.length];
        for (int i = 0; i < data.length; i++) {
            out[i] = (byte) (data[i] ^ key[i % key.length]);
        }
        return out;
    }

    /** File ending from the first bytes of the real picture. */
    static String extensionOf(byte[] d) {
        if (d.length > 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F') {
            return "webp";
        }
        if (d.length > 3 && (d[0] & 255) == 0xFF && (d[1] & 255) == 0xD8) {
            return "jpg";
        }
        if (d.length > 3 && (d[0] & 255) == 0x89 && d[1] == 'P') {
            return "png";
        }
        return null;
    }

    private static String clean(String t) {
        String n = t.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return n.isEmpty() ? "episode" : n;
    }

    private void ripEpisode(String id, String folder) {
        try {
            String api = SITE + "/api/contents/viewer?episodeId=" + id + "&imageSizeType=width%3A1284";
            String body;
            try {
                body = Http.url(api).referrer(SITE + "/").ignoreContentType().response().body();
            } catch (IOException e) {
                logger.warn(folder + ": the site would not give the pictures (" + e.getMessage()
                        + "). The episode may be locked or need a log-in, so it is skipped.");
                return;
            }
            JSONArray pages = new JSONObject(body).optJSONArray("manuscripts");
            if (pages == null || pages.length() == 0) {
                logger.warn(folder + ": no pictures listed (locked episode?)");
                return;
            }
            File dir = new File(getWorkingDir(), folder);
            dir.mkdirs();
            int saved = 0;
            for (int i = 0; i < pages.length() && !isStopped(); i++) {
                JSONObject p = pages.getJSONObject(i);
                String src = p.optString("drmImageUrl", "");
                String hash = p.optString("drmHash", "");
                int page = p.optInt("page", i + 1);
                if (src.isEmpty()) {
                    continue;
                }
                byte[] data = Http.url(src).referrer(SITE + "/").ignoreContentType().response().bodyAsBytes();
                String ext = extensionOf(data);
                if (ext == null && hash.length() >= 16) {
                    data = xor(data, keyFromHash(hash));
                    ext = extensionOf(data);
                }
                if (ext == null) {
                    logger.warn(folder + ": picture " + page + " could not be unscrambled, skipped");
                    continue;
                }
                File out = new File(dir, String.format("%03d.%s", page, ext));
                Files.write(out.toPath(), data);
                saved++;
                logger.info("[+] Saved " + out);
                sleep(300);
            }
            logger.info(folder + ": " + saved + " pictures");
        } catch (Exception e) {
            logger.error("Could not rip " + folder + ": " + e.getMessage(), e);
        }
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            return new ArrayList<>();
        }
        try {
            Element holder = page.getElementById("__NEXT_DATA__");
            if (holder == null) {
                logger.error("The page has no data block");
                return new ArrayList<>();
            }
            JSONArray queries = new JSONObject(holder.data()).getJSONObject("props").getJSONObject("pageProps")
                    .getJSONObject("dehydratedState").getJSONArray("queries");
            String workTitle = "";
            JSONObject single = null;
            Map<String, String[]> episodes = new LinkedHashMap<>(); // id -> {code, title}
            for (int i = 0; i < queries.length(); i++) {
                JSONObject data = queries.getJSONObject(i).getJSONObject("state").optJSONObject("data");
                if (data == null) {
                    continue;
                }
                JSONObject work = data.optJSONObject("work");
                if (work != null) {
                    workTitle = work.optString("title", workTitle);
                }
                JSONObject ep = data.optJSONObject("episode");
                if (ep != null) {
                    single = ep;
                }
                for (String key : new String[] {"firstEpisodes", "latestEpisodes"}) {
                    JSONObject group = data.optJSONObject(key);
                    if (group == null || group.optJSONArray("result") == null) {
                        continue;
                    }
                    JSONArray result = group.getJSONArray("result");
                    for (int j = 0; j < result.length(); j++) {
                        JSONObject e = result.getJSONObject(j);
                        if (e.optBoolean("isActive", true)) {
                            episodes.putIfAbsent(e.optString("id"), new String[] {e.optString("code"), e.optString("title")});
                        }
                    }
                }
            }
            workTitle = clean(workTitle);
            if (m.group(2) != null) {
                if (single == null || single.optString("id").isEmpty()) {
                    logger.error("The page does not say which episode this is (is it free to read?)");
                    return new ArrayList<>();
                }
                ripEpisode(single.getString("id"), workTitle + " " + clean(single.optString("title", m.group(2))));
            } else {
                logger.info("Found " + episodes.size() + " episodes on the series page");
                for (Map.Entry<String, String[]> e : episodes.entrySet()) {
                    if (isStopped()) {
                        break;
                    }
                    ripEpisode(e.getKey(), workTitle + " " + clean(e.getValue()[1]));
                }
            }
        } catch (Exception e) {
            logger.error("Could not read the page: " + e.getMessage(), e);
        }
        return new ArrayList<>();
    }

    @Override
    protected void downloadURL(URL url, int index) {
        // pictures are saved directly in getURLsFromPage
    }
}
