package com.rarchives.ripme.tst.ripper.rippers;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import com.rarchives.ripme.ripper.rippers.BooruRipper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

public class BooruRipperTest extends RippersTest {
    @Test
    @Tag("flaky")
    public void testRip() throws IOException, URISyntaxException {
        List<URL> passURLs = new ArrayList<>();
        passURLs.add(new URI("https://xbooru.com/index.php?page=post&s=list&tags=furry").toURL());
        // gelbooru.com has its own ripper (GelbooruRipper) and its own test

        for (URL url : passURLs) {
            BooruRipper ripper = new BooruRipper(url);
            testRipper(ripper);
        }
    }

    @Test
    public void testGetGID() throws IOException, URISyntaxException {
        URL xbooruUrl = new URI("https://xbooru.com/index.php?page=post&s=list&tags=furry").toURL();

        BooruRipper xbooruRipper = new BooruRipper(xbooruUrl);

        Assertions.assertEquals("furry", xbooruRipper.getGID(xbooruUrl));
    }

    @Test
    public void testGetDomain() throws IOException, URISyntaxException {
        URL xbooruUrl = new URI("https://xbooru.com/index.php?page=post&s=list&tags=furry").toURL();

        BooruRipper xbooruRipper = new BooruRipper(xbooruUrl);

        Assertions.assertEquals("xbooru.com", xbooruRipper.getDomain());
    }

    @Test
    public void testGetHost() throws IOException, URISyntaxException {
        URL xbooruUrl = new URI("https://xbooru.com/index.php?page=post&s=list&tags=furry").toURL();

        BooruRipper xbooruRipper = new BooruRipper(xbooruUrl);

        Assertions.assertEquals("xbooru", xbooruRipper.getHost());
    }
}