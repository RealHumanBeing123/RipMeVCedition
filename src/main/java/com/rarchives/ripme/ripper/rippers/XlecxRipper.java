package com.rarchives.ripme.ripper.rippers;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * XlecX (xlecx.one / xlecx.org / xlecx.com). A comic page such as xlecx.one/65358-name.html lists its
 * full-size pictures as links inside ul.xfieldimagegallery.
 */
public class XlecxRipper extends XcartxRipper {

    private static final Pattern PAGE = Pattern.compile("^https?://(?:www\\.)?xlecx\\.(?:org|com|one)/([^/?#]+)\\.html(?:[?#].*)?$");

    public XlecxRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "xlecx";
    }

    @Override
    public String getDomain() {
        return "xlecx.one";
    }

    @Override
    public boolean canRip(URL url) {
        return PAGE.matcher(url.toExternalForm()).matches();
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Matcher m = PAGE.matcher(url.toExternalForm());
        if (m.matches()) {
            String name = m.group(1);
            try {
                name = URLDecoder.decode(name, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                // keep the name as it is
            }
            return name.replaceAll("[\\\\/:*?\"<>|]", "_");
        }
        throw new MalformedURLException("Expected URL format: https://xlecx.one/12345-name.html, got: " + url);
    }

    @Override
    public List<String> getURLsFromPage(Document page) {
        List<String> urls = new ArrayList<>();
        for (Element a : page.select("ul.xfieldimagegallery a[href]")) {
            String href = a.absUrl("href");
            if (href.isEmpty()) {
                href = a.attr("href");
            }
            if (href.startsWith("http") && !urls.contains(href)) {
                urls.add(href);
            }
        }
        if (urls.isEmpty()) {
            // older page layout
            return super.getURLsFromPage(page);
        }
        return urls;
    }
}
