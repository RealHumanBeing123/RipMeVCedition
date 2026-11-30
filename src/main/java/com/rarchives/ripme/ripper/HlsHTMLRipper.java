package com.rarchives.ripme.ripper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.rarchives.ripme.ui.RipStatusMessage.STATUS;


/** Shared by the rippers whose videos are HLS streams (.m3u8 playlists of .ts pieces): joins the pieces into one file. */
public abstract class HlsHTMLRipper extends AbstractHTMLRipper {

    private static final Logger logger = LogManager.getLogger(HlsHTMLRipper.class);

    protected HlsHTMLRipper(URL url) throws IOException {
        super(url);
    }

    /** Address sent as Referer when asking for playlists and pieces. */
    protected abstract String hlsReferer();


    private byte[] fetch(String address) throws IOException {
        return fetch(address, 4);
    }

    private byte[] fetch(String address, int attemptsLeft) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-agent", USER_AGENT);
        c.setRequestProperty("Referer", hlsReferer());
        c.setRequestProperty("Accept", "*/*");
        int code = c.getResponseCode();
        if (code == 429 && attemptsLeft > 0) {
            // the site limits how fast playlists may be asked for: wait and try again
            c.disconnect();
            logger.info("The site asked us to slow down (429); waiting 20 seconds");
            try {
                Thread.sleep(20000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted");
            }
            return fetch(address, attemptsLeft - 1);
        }
        if (code != 200) {
            throw new IOException("HTTP " + code + " for " + address);
        }
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[16384];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return buf.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private static String resolve(String base, String ref) {
        return URI.create(base).resolve(ref.trim()).toString();
    }

    private static byte[] ivFor(String ivText, long sequence) {
        byte[] iv = new byte[16];
        if (ivText != null && ivText.startsWith("0x")) {
            String hex = ivText.substring(2);
            while (hex.length() < 32) {
                hex = "0" + hex;
            }
            for (int i = 0; i < 16; i++) {
                iv[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
            }
        } else {
            for (int i = 0; i < 8; i++) {
                iv[15 - i] = (byte) (sequence >>> (8 * i));
            }
        }
        return iv;
    }

    protected void saveStream(URL playlistUrl, int index) throws Exception {
        RipUrlId ripUrlId = new RipUrlId(getClass(), getHost(), playlistUrl);
        itemsPending.add(ripUrlId);
        sendUpdate(STATUS.DOWNLOAD_STARTED, "Downloading video " + playlistUrl);
        String lastError = "unknown error";
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                File saved = saveStreamOnce(playlistUrl, index);
                if (saved == null) { // the rip was stopped
                    itemsPending.remove(ripUrlId);
                    return;
                }
                logger.info("[+] Video finished: " + saved.getName());
                downloadCompleted(ripUrlId, saved.toPath());
                return;
            } catch (Exception e) {
                lastError = String.valueOf(e);
                logger.warn("Video attempt " + attempt + " of 3 failed for " + playlistUrl + ": " + lastError);
                if (attempt < 3 && !isStopped()) {
                    Thread.sleep(30000L * attempt);
                }
            }
        }
        logger.error("Video failed after 3 attempts: " + playlistUrl + " : " + lastError);
        downloadErrored(ripUrlId, lastError);
    }

    /** Saves one video; returns the finished file (.mp4 if converted), or null if the rip was stopped. */
    private File saveStreamOnce(URL playlistUrl, int index) throws Exception {
        sleep(2500);
        String playlistAddress = playlistUrl.toExternalForm();
        String text = new String(fetch(playlistAddress), StandardCharsets.UTF_8);
        // a master playlist lists versions: take the biggest
        if (text.contains("#EXT-X-STREAM-INF")) {
            String best = null;
            long bestBandwidth = -1;
            String[] lines = text.split("\\R");
            for (int i = 0; i < lines.length - 1; i++) {
                if (lines[i].startsWith("#EXT-X-STREAM-INF")) {
                    Matcher bw = Pattern.compile("BANDWIDTH=(\\d+)").matcher(lines[i]);
                    long b = bw.find() ? Long.parseLong(bw.group(1)) : 0;
                    String next = lines[i + 1].trim();
                    if (!next.isEmpty() && !next.startsWith("#") && b > bestBandwidth) {
                        bestBandwidth = b;
                        best = next;
                    }
                }
            }
            if (best == null) {
                throw new IOException("Empty playlist");
            }
            playlistAddress = resolve(playlistAddress, best);
            text = new String(fetch(playlistAddress), StandardCharsets.UTF_8);
        }
        List<String> segments = new ArrayList<>();
        String keyUri = null;
        String ivText = null;
        String mapUri = null;
        long sequence = 0;
        for (String line : text.split("\\R")) {
            line = line.trim();
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                sequence = Long.parseLong(line.substring(22).trim());
            } else if (line.startsWith("#EXT-X-KEY:")) {
                if (line.contains("METHOD=AES-128")) {
                    Matcher u = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                    Matcher v = Pattern.compile("IV=(0x[0-9A-Fa-f]+)").matcher(line);
                    keyUri = u.find() ? resolve(playlistAddress, u.group(1)) : null;
                    ivText = v.find() ? v.group(1) : null;
                } else if (!line.contains("METHOD=NONE")) {
                    throw new IOException("Unsupported encryption: " + line);
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Matcher u = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                if (u.find()) {
                    mapUri = resolve(playlistAddress, u.group(1));
                }
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                segments.add(resolve(playlistAddress, line));
            }
        }
        if (segments.isEmpty()) {
            throw new IOException("The playlist has no segments");
        }
        byte[] key = keyUri == null ? null : fetch(keyUri);
        String id = playlistUrl.getPath().replaceAll("^.*/", "").replace(".m3u8", "");
        if (id.equals("index") || id.equals("video") || id.equals("playlist")) {
            // such names say nothing: use the folder the playlist lies in
            String[] parts = playlistUrl.getPath().split("/");
            id = parts.length >= 2 ? parts[parts.length - 2] : id;
        }
        File target = new File(getWorkingDir(), getPrefix(index) + id + (mapUri != null ? ".mp4" : ".ts"));
        File converted = new File(target.getPath().replaceAll("\\.ts$", ".mp4"));
        if ((target.exists() && target.length() > 0) || (converted.exists() && converted.length() > 0)) {
            logger.info("Already saved " + target.getName());
            return (converted.exists() && converted.length() > 0) ? converted : target;
        }
        File part = new File(target.getPath() + ".part");
        logger.info("Saving video " + id + " as " + target.getName() + " (" + segments.size() + " segments)");
        try (OutputStream out = new FileOutputStream(part)) {
            if (mapUri != null) {
                out.write(fetch(mapUri));
            }
            for (int i = 0; i < segments.size(); i++) {
                if (isStopped()) {
                    out.close();
                    part.delete();
                    return null;
                }
                byte[] data = null;
                for (int attempt = 1; attempt <= 3 && data == null; attempt++) {
                    try {
                        data = fetch(segments.get(i));
                    } catch (IOException e) {
                        if (attempt == 3) {
                            throw e;
                        }
                        Thread.sleep(1500L * attempt);
                    }
                }
                if (key != null) {
                    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                            new IvParameterSpec(ivFor(ivText, sequence + i)));
                    data = cipher.doFinal(data);
                }
                out.write(data);
            }
        }
        if (!part.renameTo(target)) {
            throw new IOException("Could not rename " + part.getName());
        }
        logger.info("[+] Saved " + target.getName());
        if (target.getName().endsWith(".ts")) {
            return remuxToMp4(target);
        }
        return target;
    }

    /** If ffmpeg is installed, turn the .ts into an .mp4 (no re-encoding) so that every player opens it. */
    private File remuxToMp4(File ts) {
        File mp4 = new File(ts.getPath().replaceAll("\\.ts$", ".mp4"));
        try {
            Process p = new ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", "-i", ts.getPath(), "-c", "copy",
                    mp4.getPath()).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            if (p.waitFor() == 0 && mp4.length() > 0) {
                ts.delete();
                logger.info("Converted to " + mp4.getName());
                return mp4;
            } else {
                mp4.delete();
                logger.info("ffmpeg could not convert " + ts.getName() + "; keeping the .ts file");
            }
        } catch (IOException e) {
            logger.info("ffmpeg is not installed; keeping the .ts file (VLC plays it)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ts;
    }
}
