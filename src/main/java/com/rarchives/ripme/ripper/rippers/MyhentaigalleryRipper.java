package com.rarchives.ripme.ripper.rippers;

import com.rarchives.ripme.ripper.AbstractHTMLRipper;
import com.rarchives.ripme.utils.Http;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

public class MyhentaigalleryRipper extends AbstractHTMLRipper {

    private static final Pattern ID = Pattern.compile(
            "^https?://(?:www\\.)?myhentaigallery\\.com/(?:a|gallery/thumbnails|gallery)/([0-9]+)(?:/[0-9]+)?/?(?:[?#].*)?$");

    @Override
    public boolean canRip(URL url) {
        return ID.matcher(url.toExternalForm()).matches();
    }

    @Override
    public org.jsoup.nodes.Document getFirstPage() throws IOException {
        // always start from the gallery page, even when a single picture page (/a/ID/3) was given
        return com.rarchives.ripme.utils.Http.url("https://myhentaigallery.com/a/" + getGID(url)).referrer("https://myhentaigallery.com/").get();
    }

    public MyhentaigalleryRipper(URL url) throws IOException {
        super(url);
    }

    @Override
    public String getHost() {
        return "myhentaigallery";
    }

    @Override
    public String getDomain() {
        return "myhentaigallery.com";
    }

    @Override
    public String getGID(URL url) throws MalformedURLException {
        Pattern p = Pattern.compile("https://myhentaigallery.com/gallery/thumbnails/([0-9]+)/?$");
        Matcher m = p.matcher(url.toExternalForm());
        if (m.matches()) {
            return m.group(1);
        }

        throw new MalformedURLException("Expected myhentaicomics.com URL format: "
                + "myhentaigallery.com/gallery/thumbnails/ID - got " + url + " instead");
    }

    @Override
    public List<String> getURLsFromPage(Document doc) {
        List<String> result = new ArrayList<>();
        for (Element el : doc.select(".comic-thumb > img")) {
            String imageSource = el.attr("src");
            // We replace thumbs with resizes so we can the full sized images
            imageSource = imageSource.replace("thumbnail", "original");
            result.add(imageSource);
        }
        return result;
    }

    @Override
    public void downloadURL(URL url, int index) {
        java.util.Map<String, String> options = new java.util.LinkedHashMap<>();
        options.put("prefix", getPrefix(index));
        options.put("referrer", "https://myhentaigallery.com/");
        addURLToDownload(url, options);
    }

}