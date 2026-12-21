package com.rarchives.ripme.ripper.rippers;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;

/**
 * Tonari no Young Jump (tonarinoyj.jp) episode links: https://tonarinoyj.jp/episode/NUMBER
 *
 * The page holds a JSON block ("episode-json") listing every picture. The pictures are scrambled
 * (cut into 4x4 tiles that are swapped); this ripper puts the tiles back and saves normal pictures.
 */
public class TonarinoyjRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(TonarinoyjRipper.class);
    private static final Pattern LINK = Pattern.compile("^https?://(?:www\\.)?tonarinoyj\\.jp/episode/(\\d+)(?:[/?#].*)?$");

    public TonarinoyjRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "tonarinoyj";
    }

    @Override
    protected String getDomain() {
        return "tonarinoyj.jp";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected tonarinoyj.jp/episode/NUMBER - got " + url);
        }
        return m.group(1);
    }

    @Override
    public Document getFirstPage() throws IOException {
        return Http.url(url).referrer("https://tonarinoyj.jp/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        throw new IOException("No more pages");
    }

    /** Swaps the 4x4 tiles back (the swap is its own opposite, so the same code scrambles and unscrambles). */
    static BufferedImage unscramble(BufferedImage src) {
        return unscramble(src, 8);
    }

    static BufferedImage unscramble(BufferedImage src, int multiple) {
        int w = src.getWidth();
        int h = src.getHeight();
        int cw = (w / (4 * multiple)) * multiple;
        int ch = (h / (4 * multiple)) * multiple;
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.drawImage(src, 0, 0, null);
        for (int e = 0; e < 16; e++) {
            int row = e / 4;
            int col = e % 4;
            g.drawImage(src.getSubimage(col * cw, row * ch, cw, ch), row * cw, col * ch, null);
        }
        g.dispose();
        return out;
    }

    /** How jagged the picture is along the 4x4 tile borders: a correctly assembled picture is smooth there. */
    static long seamScore(BufferedImage img) {
        return seamScore(img, 8);
    }

    static long seamScore(BufferedImage img, int multiple) {
        int w = img.getWidth();
        int h = img.getHeight();
        int cw = (w / (4 * multiple)) * multiple;
        int ch = (h / (4 * multiple)) * multiple;
        long sum = 0;
        for (int k = 1; k < 4; k++) {
            int x = k * cw;
            for (int y = 0; y < h; y += 2) {
                sum += Math.abs(lum(img.getRGB(x - 1, y)) - lum(img.getRGB(x, y)));
            }
            int y2 = k * ch;
            for (int x2 = 0; x2 < w; x2 += 2) {
                sum += Math.abs(lum(img.getRGB(x2, y2 - 1)) - lum(img.getRGB(x2, y2)));
            }
        }
        return sum;
    }

    private static int lum(int rgb) {
        return ((rgb >> 16 & 255) * 3 + (rgb >> 8 & 255) * 6 + (rgb & 255)) / 10;
    }

    @Override
    public boolean hasASAPRipping() {
        return true;
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        List<String> urls = new ArrayList<>();
        try {
            Element holder = page.getElementById("episode-json");
            if (holder == null) {
                logger.error("The page has no picture list (is the episode free to read?)");
                return urls;
            }
            JSONObject product = new JSONObject(holder.attr("data-value")).getJSONObject("readableProduct");
            JSONObject structure = product.getJSONObject("pageStructure");
            boolean scrambled = "baku".equals(structure.optString("choJuGiga", ""));
            String title = product.optString("title", "episode").trim().replaceAll("[\\\\/:*?\"<>|]", "_");
            JSONArray pages = structure.getJSONArray("pages");
            logger.info("Episode " + title + ", scrambled pictures: " + scrambled);
            File dir = new File(getWorkingDir(), title);
            dir.mkdirs();
            int n = 0;
            for (int i = 0; i < pages.length(); i++) {
                if (isStopped()) {
                    break;
                }
                JSONObject p = pages.getJSONObject(i);
                String src = p.optString("src", "");
                if (src.isEmpty()) {
                    continue;
                }
                n++;
                byte[] bytes = Http.url(src).referrer("https://tonarinoyj.jp/").ignoreContentType().response().bodyAsBytes();
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                File out = new File(dir, String.format("%03d.jpg", n));
                if (img == null) {
                    logger.warn("Could not read picture " + src);
                    continue;
                }
                // Choose by looking at the picture itself: whichever version is smoother along the tile borders
                // keep an untouched copy too, so a wrong guess can always be checked
                File rawDir = new File(dir, "_original");
                rawDir.mkdirs();
                Files.write(new File(rawDir, String.format("%03d.jpg", n)).toPath(), bytes);
                int bestMultiple = 0;
                double bestRatio = 0.8; // a variant must make the seams at least 20% smoother to be used
                BufferedImage bestImage = null;
                for (int mult : new int[] {8, 1, 16, 4}) {
                    BufferedImage fixed = unscramble(img, mult);
                    double ratio = (seamScore(fixed, mult) + 1.0) / (seamScore(img, mult) + 1.0);
                    if (ratio < bestRatio) {
                        bestRatio = ratio;
                        bestMultiple = mult;
                        bestImage = fixed;
                    }
                }
                if (bestImage != null) {
                    ImageIO.write(bestImage, "jpg", out);
                } else {
                    Files.write(out.toPath(), bytes);
                }
                logger.info("Picture " + n + ": tile size rule " + bestMultiple + " (0 = left as it is), site flag scrambled = " + scrambled
                        + ", size " + img.getWidth() + "x" + img.getHeight());
                logger.info("[+] Saved " + out);
                sleep(300);
            }
        } catch (Exception e) {
            logger.error("Could not rip this episode: " + e.getMessage(), e);
        }
        return urls;
    }

    @Override
    protected void downloadURL(URL url, int index) {
        // pictures are saved directly in getURLsFromPage
    }
}
