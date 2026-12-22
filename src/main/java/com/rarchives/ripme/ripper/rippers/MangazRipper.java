package com.rarchives.ripme.ripper.rippers;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Base64;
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
 * Manga Library Z (mangaz.com).
 *   Reader:  https://vw.mangaz.com/virgo/view/4221
 *   Details: https://www.mangaz.com/book/detail/4221
 *
 * The reader page carries the whole book description (picture names and how each picture is cut up
 * and shuffled). This ripper downloads every picture and puts the pieces back in the right place.
 */
public class MangazRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(MangazRipper.class);
    private static final String VIEWER = "https://vw.mangaz.com";
    private static final Pattern LINK = Pattern.compile(
            "^https?://(?:vw\\.mangaz\\.com/virgo/view/|(?:www\\.)?mangaz\\.com/book/detail/)(\\d+)(?:[/?#:].*)?$");

    public MangazRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "mangaz";
    }

    @Override
    protected String getDomain() {
        return "mangaz.com";
    }

    @Override
    public boolean canRip(URL url) {
        return LINK.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = LINK.matcher(url.toExternalForm());
        if (!m.matches()) {
            throw new MalformedURLException("Expected vw.mangaz.com/virgo/view/NUMBER or mangaz.com/book/detail/NUMBER - got " + url);
        }
        return m.group(1);
    }

    @Override
    public Document getFirstPage() throws IOException {
        Matcher m = LINK.matcher(url.toExternalForm());
        m.matches();
        return Http.url(VIEWER + "/virgo/view/" + m.group(1)).referrer("https://www.mangaz.com/").get();
    }

    @Override
    public Document getNextPage(Document doc) throws IOException {
        throw new IOException("No more pages");
    }

    @Override
    public boolean hasASAPRipping() {
        return true;
    }

    private static String clean(String t) {
        String n = t.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return n.isEmpty() ? "book" : n;
    }

    /** Puts the pieces back. Each crop says: the piece sits at (x2,y2) in the downloaded picture and belongs at (x,y). */
    static BufferedImage unscramble(BufferedImage src, JSONObject sc) {
        int w = sc.getInt("w");
        int h = sc.getInt("h");
        JSONArray crops = sc.getJSONArray("crops");
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        for (int i = 0; i < crops.length(); i++) {
            JSONObject c = crops.getJSONObject(i);
            int cw = c.getInt("w");
            int ch = c.getInt("h");
            int sx = c.getInt("x2");
            int sy = c.getInt("y2");
            if (sx + cw > src.getWidth() || sy + ch > src.getHeight()) {
                continue;
            }
            g.drawImage(src.getSubimage(sx, sy, cw, ch), c.getInt("x"), c.getInt("y"), null);
        }
        g.dispose();
        return out;
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        try {
            Element holder = page.getElementById("doc");
            if (holder == null) {
                logger.error("The reader page has no book data (the site may want you to confirm your age or log in)");
                return new ArrayList<>();
            }
            JSONObject doc = new JSONObject(new String(Base64.getDecoder().decode(holder.text().trim()), "UTF-8"));
            JSONObject loc = doc.getJSONObject("Location");
            JSONObject book = doc.getJSONObject("Book");
            String base = loc.getString("base");
            String dir = loc.optString("scramble_dir", "");
            JSONArray orders = doc.getJSONArray("Orders");
            String volume = book.optString("volume", "");
            String folder = clean(book.optString("title", "book") + (volume.isEmpty() ? "" : " " + volume));
            File outDir = new File(getWorkingDir(), folder);
            outDir.mkdirs();
            String working = null; // the address pattern that worked, 0 = with folder, 1 = without
            int saved = 0;
            for (int i = 0; i < orders.length() && !isStopped(); i++) {
                JSONObject o = orders.getJSONObject(i);
                String name = o.getString("name");
                String[] tries = {base + dir + "/" + name, base + name};
                byte[] data = null;
                for (int t = 0; t < tries.length && data == null; t++) {
                    if (working != null && !working.equals(String.valueOf(t))) {
                        continue;
                    }
                    try {
                        data = Http.url(tries[t]).referrer(VIEWER + "/").ignoreContentType().response().bodyAsBytes();
                        working = String.valueOf(t);
                    } catch (IOException e) {
                        if (i == 0) {
                            logger.warn("Picture address refused: " + tries[t] + " (" + e.getMessage() + ")");
                        }
                    }
                }
                if (data == null) {
                    logger.warn("Picture " + (i + 1) + " could not be downloaded, skipped");
                    continue;
                }
                BufferedImage src = ImageIO.read(new ByteArrayInputStream(data));
                if (src == null) {
                    logger.warn("Picture " + (i + 1) + " is not a readable image, skipped");
                    continue;
                }
                File out = new File(outDir, String.format("%03d.jpg", i + 1));
                JSONObject sc = o.optJSONObject("scramble");
                if (sc != null && src.getWidth() >= sc.getInt("w") * 1.5) {
                    ImageIO.write(unscramble(src, sc), "jpg", out);
                } else {
                    if (sc != null && i == 0) {
                        logger.warn("Picture is " + src.getWidth() + "x" + src.getHeight() + ", not the expected strip; saved as it came");
                    }
                    ImageIO.write(src, "jpg", out);
                }
                saved++;
                logger.info("[+] Saved " + out);
                sleep(200);
            }
            logger.info(folder + ": " + saved + " pictures");
        } catch (Exception e) {
            logger.error("Could not rip: " + e.getMessage(), e);
        }
        return new ArrayList<>();
    }

    @Override
    public void downloadURL(URL url, int index) {
        // pictures are saved directly in getURLsFromPage
    }
}
