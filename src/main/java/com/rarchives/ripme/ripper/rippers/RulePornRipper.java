package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.rarchives.ripme.ripper.AbstractSingleFileRipper;
import org.jsoup.nodes.Document;

import com.rarchives.ripme.utils.Http;

public class RulePornRipper extends AbstractSingleFileRipper {

    public RulePornRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "ruleporn";
    }

    @Override
    public String getDomain() {
        return "ruleporn.com";
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Pattern p = Pattern.compile("^https://.*ruleporn\\.com/(.*)/$");
        Matcher m = p.matcher(url.toExternalForm());
        if (m.matches()) {
            return m.group(1);
        }
        throw new MalformedURLException(
                "Expected ruleporn.com URL format: " + "ruleporn.com/NAME - got " + url + " instead");
    }

    @Override
    public List<String> getURLsFromPage(Document doc) {
        List<String> result = new ArrayList<>();
        // current layout: the player's settings list the files, e.g. video_url (480p), video_alt_url (720p)
        String html = doc.html();
        String best = null;
        int bestQuality = -1;
        Matcher m = Pattern.compile("(video_url|video_alt_url\\d*)\\s*:\\s*'(https?://[^']+)'").matcher(html);
        while (m.find()) {
            String key = m.group(1);
            Matcher q = Pattern.compile(key + "_text\\s*:\\s*'(\\d+)p?'").matcher(html);
            int quality = q.find() ? Integer.parseInt(q.group(1)) : 0;
            if (quality >= bestQuality) {
                bestQuality = quality;
                best = m.group(2);
            }
        }
        if (best != null) {
            result.add(best);
            return result;
        }
        String old = doc.select("source[type=video/mp4]").attr("src");
        if (!old.isEmpty()) {
            result.add(old);
        }
        return result;
    }

    @Override
    public void downloadURL(URL url, int index) {
        java.util.Map<String, String> options = new java.util.HashMap<>();
        options.put("prefix", getPrefix(index));
        options.put("referrer", "https://ruleporn.com/");
        // the address ends in "/?v-acctoken=...", so give the file a proper name and ending ourselves
        Matcher nm = Pattern.compile("/([^/]+)\\.mp4/?(?:\\?|$)").matcher(url.toExternalForm());
        options.put("fileName", nm.find() ? nm.group(1) : "video");
        options.put("extension", "mp4");
        addURLToDownload(url, options);
    }
}