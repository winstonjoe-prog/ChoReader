package com.momobook.inkread;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Stack;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class EpubBook implements Closeable {

    public static class SpineItem {
        public final int index;
        public final String idref;
        public final String zipPath;
        public final String mediaType;

        public SpineItem(int index, String idref, String zipPath, String mediaType) {
            this.index = index;
            this.idref = idref;
            this.zipPath = zipPath;
            this.mediaType = mediaType;
        }
    }

    public static class TocItem {
        public final String title;
        public final String zipPath;
        public final String fragment;
        public final int spineIndex;
        public final int depth;

        public TocItem(String title, String zipPath, String fragment, int spineIndex, int depth) {
            this.title = title;
            this.zipPath = zipPath;
            this.fragment = fragment;
            this.spineIndex = spineIndex;
            this.depth = depth;
        }
    }

    public static class SearchHit {
        public final int spineIndex;
        public final String chapterTitle;
        public final String snippet;
        public final float approxFraction;

        public SearchHit(int spineIndex, String chapterTitle, String snippet, float approxFraction) {
            this.spineIndex = spineIndex;
            this.chapterTitle = chapterTitle;
            this.snippet = snippet;
            this.approxFraction = approxFraction;
        }
    }

    public static class BookMeta {
        public String title;
        public String author;
        public String language;
        public boolean fixedLayout;
        public String pageProgression; // "rtl", "ltr", ""
        public String coverZipPath;
        public int spineCount;
    }

    private static class ManifestItem {
        final String id;
        final String zipPath;
        final String mediaType;
        final String properties;

        ManifestItem(String id, String zipPath, String mediaType, String properties) {
            this.id = id;
            this.zipPath = zipPath;
            this.mediaType = mediaType;
            this.properties = properties;
        }
    }

    private static class TxtChapter {
        final String title;
        final String bodyText;

        TxtChapter(String title, String bodyText) {
            this.title = title;
            this.bodyText = bodyText;
        }
    }

    private static final int TXT_MAX_CHARS_PER_CHAPTER = 16000;
    private static final Pattern TXT_CHAP_RE = Pattern.compile(
            "^(?:"
            + "第[零〇一二三四五六七八九十百千萬万两兩0-9０-９]{1,9}[章回節节卷部篇集話话](?:$|[\\s\\u3000：:·—\\-\\.、\\]】\\)）].*)"
            + "|[卷部][零〇一二三四五六七八九十百千萬万0-9０-９]{1,6}(?:$|[\\s\\u3000：:·—\\-\\]】\\)）].*)"
            + "|(?:序章|序言|序幕|楔子|前言|引子|簡介|简介|尾聲|尾声|後記|后记|番外|番外篇|終章|终章|大結局|大结局)(?:$|[\\s\\u3000：:·—\\-0-9０-９一二三四五六七八九十].*)"
            + "|(?:Chapter|CHAPTER|Part|PART|Section|SECTION|Prologue|PROLOGUE|Epilogue|EPILOGUE)\\s+[0-9IVXivx]+.*"
            + ")$"
    );
    private static final Pattern TXT_PREFIX_RE = Pattern.compile(
            "^(?:正文卷?|VIP卷?|vip卷?|免費卷?|免费卷?)[\\s\\u3000：:·—\\-]+(.+)$"
    );
    private static final String TXT_DECOR_CHARS = "#*-—=_~·•※§☆★◆◇●○■□▲▼▶▷【[《◎◉✦✧❖❀✿\u200D\uFE0E\uFE0F";

    private final File file;
    public final boolean isTxt;
    public final boolean isZipTxt;
    public final boolean isCbz;
    public final boolean isMobi;
    public boolean isKf8 = false;
    public String detectedEncoding = "UTF-8";
    private ZipFile zipFile;
    private final MobiAzw3Parser mobiParser;
    private final Map<String, ZipEntry> entryMap = new HashMap<>();
    private final Map<String, ZipEntry> lowerEntryMap = new HashMap<>();
    private final Map<String, TxtChapter> txtChaptersByPath = new HashMap<>();
    private final Map<String, String> cbzPageImageByPath = new HashMap<>();
    private final List<String> cbzImagePaths = new ArrayList<>();

    public String title = "";
    public String author = "";
    public String language = "";
    public boolean fixedLayout = false;
    public String pageProgression = "";
    public String coverZipPath = null;

    public final List<SpineItem> spine = new ArrayList<>();
    public final List<TocItem> toc = new ArrayList<>();
    private final Map<String, Integer> spineIndexByPath = new HashMap<>();

    private String opfDir = "";
    private String navZipPath = null;
    private String ncxZipPath = null;

    public static boolean isTxtFile(File f) {
        return f != null && f.getName().toLowerCase(Locale.US).endsWith(".txt");
    }

    public static boolean isZipFile(File f) {
        return f != null && f.getName().toLowerCase(Locale.US).endsWith(".zip");
    }

    public static boolean isCbzFile(File f) {
        return f != null && f.getName().toLowerCase(Locale.US).endsWith(".cbz");
    }

    public static boolean isMobiOrAzw3File(File f) {
        if (f == null) return false;
        return isMobiOrAzw3Name(f.getName());
    }

    public static boolean isMobiOrAzw3Name(String name) {
        if (name == null) return false;
        String l = name.toLowerCase(Locale.US);
        return l.endsWith(".azw3") || l.endsWith(".mobi") || l.endsWith(".azw")
                || l.endsWith(".kf8") || l.endsWith(".prc");
    }

    public static boolean isSupportedBookFile(File f) {
        if (f == null) return false;
        String l = f.getName().toLowerCase(Locale.US);
        return l.endsWith(".epub") || l.endsWith(".txt") || l.endsWith(".zip")
                || l.endsWith(".cbz") || isMobiOrAzw3Name(l);
    }

    public static String getFormatBadge(String path) {
        if (path == null) return "EPUB";
        String l = path.toLowerCase(Locale.US);
        if (l.endsWith(".azw3") || l.endsWith(".kf8")) return "AZW3";
        if (l.endsWith(".mobi") || l.endsWith(".prc")) return "MOBI";
        if (l.endsWith(".azw")) return "AZW";
        if (l.endsWith(".cbz")) return "CBZ";
        if (l.endsWith(".zip")) return "TXT·ZIP";
        if (l.endsWith(".txt")) return "TXT";
        return "EPUB";
    }

    public EpubBook(File file) throws IOException {
        this.file = file;
        boolean plainTxt = isTxtFile(file);
        boolean cbzCandidate = !plainTxt && isCbzFile(file);
        boolean zipCandidate = !plainTxt && !cbzCandidate && isZipFile(file);
        this.isMobi = !plainTxt && !cbzCandidate && !zipCandidate && isMobiOrAzw3File(file);

        boolean parsedAsZipTxt = false;
        boolean parsedAsCbz = false;
        if (plainTxt) {
            this.zipFile = null;
            this.mobiParser = null;
            parseTxtBook();
        } else if (this.isMobi) {
            this.zipFile = null;
            this.mobiParser = new MobiAzw3Parser(file);
            loadFromMobiParser();
        } else if (cbzCandidate) {
            this.mobiParser = null;
            this.zipFile = openZipWithCharsetFallback(file);
            indexZipEntries();
            parseCbzBook();
            parsedAsCbz = true;
        } else if (zipCandidate) {
            this.mobiParser = null;
            this.zipFile = openZipWithCharsetFallback(file);
            indexZipEntries();
            if (findOpfPath() != null) {
                parseOpf();
                parseToc();
            } else if (hasAnyZipTxtEntry()) {
                parseZipTxtBook();
                parsedAsZipTxt = true;
                try { this.zipFile.close(); } catch (Exception ignored) {}
                this.zipFile = null;
            } else if (hasAnyZipImageEntry()) {
                parseCbzBook();
                parsedAsCbz = true;
            } else {
                try { this.zipFile.close(); } catch (Exception ignored) {}
                this.zipFile = null;
                throw new IOException("此 ZIP 壓縮檔內沒有找到 TXT 文字檔或漫畫圖片");
            }
        } else {
            this.mobiParser = null;
            this.zipFile = openZipWithCharsetFallback(file);
            indexZipEntries();
            parseOpf();
            parseToc();
        }
        this.isZipTxt = parsedAsZipTxt;
        this.isCbz = parsedAsCbz;
        this.isTxt = plainTxt || parsedAsZipTxt;

        if (title == null || title.trim().isEmpty()) {
            String n = file.getName();
            int dot = n.lastIndexOf('.');
            if (dot > 0) n = n.substring(0, dot);
            title = n;
        }
    }

    public String getCbzImagePath(int spineIdx) {
        if (!isCbz || spineIdx < 0 || spineIdx >= cbzImagePaths.size()) return null;
        return cbzImagePaths.get(spineIdx);
    }

    private static ZipFile openZipWithCharsetFallback(File file) throws IOException {
        Charset[] candidates = new Charset[]{
                StandardCharsets.UTF_8,
                safeCharset("GB18030", StandardCharsets.UTF_8),
                safeCharset("Big5", StandardCharsets.UTF_8)
        };
        IOException lastIo = null;
        for (Charset cs : candidates) {
            ZipFile zf = null;
            try {
                zf = new ZipFile(file, cs);
                // Probe every entry name to catch MALFORMED UTF-8 immediately
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    en.nextElement().getName();
                }
                return zf;
            } catch (IllegalArgumentException badName) {
                if (zf != null) {
                    try { zf.close(); } catch (Exception ignored) {}
                }
            } catch (IOException ioe) {
                if (zf != null) {
                    try { zf.close(); } catch (Exception ignored) {}
                }
                lastIo = ioe;
                // Continue trying GB18030 / Big5 because JDK/Android may throw ZipException("bad entry name") for non-UTF8 filenames
            }
        }
        if (lastIo != null) {
            throw new IOException("無法開啟 ZIP 壓縮檔（可能已損毀或格式不支援）：" + lastIo.getMessage(), lastIo);
        }
        return new ZipFile(file);
    }

    private void loadFromMobiParser() {
        this.title = mobiParser.title;
        this.author = mobiParser.author;
        this.language = mobiParser.language;
        this.isKf8 = mobiParser.isKf8;
        this.fixedLayout = mobiParser.fixedLayout;
        this.pageProgression = mobiParser.pageProgression;
        this.coverZipPath = mobiParser.coverPath;

        for (int i = 0; i < mobiParser.chapters.size(); i++) {
            MobiAzw3Parser.ChapterData ch = mobiParser.chapters.get(i);
            spine.add(new SpineItem(i, "mobi_" + i, ch.path, "application/xhtml+xml"));
            spineIndexByPath.put(ch.path.toLowerCase(Locale.US), i);
        }
        for (MobiAzw3Parser.TocData td : mobiParser.toc) {
            if (td.spineIndex >= 0 && td.spineIndex < spine.size()) {
                toc.add(new TocItem(td.title, spine.get(td.spineIndex).zipPath, "", td.spineIndex, td.depth));
            }
        }
    }

    public File getFile() {
        return file;
    }

    @Override
    public void close() {
        if (mobiParser != null) {
            try {
                mobiParser.close();
            } catch (Exception ignored) {
            }
        }
        if (zipFile != null) {
            try {
                zipFile.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void indexZipEntries() {
        Enumeration<? extends ZipEntry> en = zipFile.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e.isDirectory()) continue;
            String norm = normalizePath(e.getName());
            entryMap.put(norm, e);
            lowerEntryMap.put(norm.toLowerCase(Locale.US), e);
        }
    }

    public ZipEntry findEntry(String rawPath) {
        if (rawPath == null) return null;
        String p = normalizePath(rawPath);
        ZipEntry e = entryMap.get(p);
        if (e != null) return e;
        try {
            String dec = normalizePath(URLDecoder.decode(p, "UTF-8"));
            e = entryMap.get(dec);
            if (e != null) return e;
            e = lowerEntryMap.get(dec.toLowerCase(Locale.US));
            if (e != null) return e;
        } catch (Exception ignored) {
        }
        return lowerEntryMap.get(p.toLowerCase(Locale.US));
    }

    public InputStream openEntryStream(String path) throws IOException {
        if (isTxt) {
            String html = readEntryText(path);
            if (html == null) return null;
            return new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8));
        }
        if (isCbz) {
            String norm = normalizePath(path);
            String imgPath = cbzPageImageByPath.get(norm);
            if (imgPath != null) {
                return new ByteArrayInputStream(buildCbzPageHtml(imgPath).getBytes(StandardCharsets.UTF_8));
            }
        }
        if (isMobi) {
            byte[] b = mobiParser.readResourceBytes(normalizePath(path));
            if (b == null) return null;
            return new ByteArrayInputStream(b);
        }
        ZipEntry e = findEntry(path);
        if (e == null) return null;
        return zipFile.getInputStream(e);
    }

    public byte[] readEntryBytes(String path) throws IOException {
        if (isTxt) {
            String html = readEntryText(path);
            return html != null ? html.getBytes(StandardCharsets.UTF_8) : null;
        }
        if (isCbz) {
            String norm = normalizePath(path);
            String imgPath = cbzPageImageByPath.get(norm);
            if (imgPath != null) {
                return buildCbzPageHtml(imgPath).getBytes(StandardCharsets.UTF_8);
            }
        }
        if (isMobi) {
            return mobiParser.readResourceBytes(normalizePath(path));
        }
        ZipEntry e = findEntry(path);
        if (e == null) return null;
        InputStream is = zipFile.getInputStream(e);
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream((int) Math.min(Math.max(e.getSize(), 4096), 4 * 1024 * 1024));
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } finally {
            is.close();
        }
    }

    public String readEntryText(String path) throws IOException {
        if (isTxt) {
            TxtChapter ch = txtChaptersByPath.get(normalizePath(path));
            if (ch == null) return null;
            return buildTxtChapterHtml(ch);
        }
        if (isCbz) {
            String imgPath = cbzPageImageByPath.get(normalizePath(path));
            if (imgPath != null) {
                return buildCbzPageHtml(imgPath);
            }
        }
        if (isMobi) {
            return mobiParser.readResourceText(normalizePath(path));
        }
        byte[] b = readEntryBytes(path);
        if (b == null) return null;
        return new String(b, StandardCharsets.UTF_8);
    }

    private void parseTxtBook() throws IOException {
        Charset cs = detectTxtCharset(file);
        detectedEncoding = cs.name();

        String baseName = file.getName();
        if (baseName.toLowerCase(Locale.US).endsWith(".txt")) {
            baseName = baseName.substring(0, baseName.length() - 4);
        }
        title = baseName;

        List<TxtChapter> chapters = new ArrayList<>();
        FileInputStream fis = new FileInputStream(file);
        try {
            parseTxtStream(fis, cs, baseName, null, chapters);
        } finally {
            fis.close();
        }
        populateTxtSpine(chapters);
    }

    private boolean hasAnyZipTxtEntry() {
        for (String p : entryMap.keySet()) {
            String lower = p.toLowerCase(Locale.US);
            if (!lower.endsWith(".txt")) continue;
            if (lower.startsWith("__macosx/") || lower.contains("/__macosx/")) continue;
            if (leafName(p).startsWith("._")) continue;
            return true;
        }
        return false;
    }

    private boolean hasAnyZipImageEntry() {
        for (String p : entryMap.keySet()) {
            if (isComicImagePath(p)) return true;
        }
        return false;
    }

    private static boolean isComicImagePath(String normPath) {
        if (normPath == null || normPath.isEmpty()) return false;
        String lower = normPath.toLowerCase(Locale.US);
        if (lower.startsWith("__macosx/") || lower.contains("/__macosx/")) return false;
        if (leafName(normPath).startsWith("._")) return false;
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".png") || lower.endsWith(".webp")
                || lower.endsWith(".gif") || lower.endsWith(".bmp");
    }

    private void parseCbzBook() throws IOException {
        String baseName = file.getName();
        int dot = baseName.lastIndexOf('.');
        if (dot > 0) baseName = baseName.substring(0, dot);
        title = baseName;
        fixedLayout = true;
        pageProgression = "rtl"; // Default manga right-to-left (user can toggle anytime in settings)

        List<String> imgs = new ArrayList<>();
        for (String p : entryMap.keySet()) {
            if (isComicImagePath(p)) imgs.add(p);
        }
        if (imgs.isEmpty()) {
            throw new IOException("此漫畫壓縮檔內沒有找到任何圖片（支援 JPG / PNG / WebP / GIF）");
        }

        Collections.sort(imgs, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return compareNatural(a, b);
            }
        });

        // Probe first image to detect password-protected CBZ/ZIP cleanly on import
        ZipEntry firstEntry = findEntry(imgs.get(0));
        if (firstEntry != null) {
            try {
                InputStream testIs = zipFile.getInputStream(firstEntry);
                try {
                    byte[] tmp = new byte[16];
                    testIs.read(tmp);
                } finally {
                    testIs.close();
                }
            } catch (IOException ioe) {
                String msg = ioe.getMessage() != null ? ioe.getMessage().toLowerCase(Locale.US) : "";
                if (msg.contains("encrypt") || msg.contains("password")) {
                    throw new IOException("此漫畫壓縮檔受密碼保護，無法直接開啟", ioe);
                }
                throw new IOException("無法讀取漫畫壓縮檔圖片（可能已加密或損毀）：" + ioe.getMessage(), ioe);
            }
        }

        coverZipPath = imgs.get(0);
        cbzImagePaths.clear();
        cbzPageImageByPath.clear();

        // Check if images are organized into multiple subfolders (manga chapters/volumes)
        Map<String, Integer> folderFirstPage = new java.util.LinkedHashMap<>();
        for (int i = 0; i < imgs.size(); i++) {
            String imgPath = imgs.get(i);
            String vpath = String.format(Locale.US, "cbz_page_%05d.xhtml", i);
            cbzImagePaths.add(imgPath);
            cbzPageImageByPath.put(vpath, imgPath);
            spine.add(new SpineItem(i, "cbz_" + i, vpath, "application/xhtml+xml"));
            spineIndexByPath.put(vpath, i);

            int slash = imgPath.lastIndexOf('/');
            if (slash > 0) {
                String folder = imgPath.substring(0, slash);
                if (!folderFirstPage.containsKey(folder)) {
                    folderFirstPage.put(folder, i);
                }
            }
        }

        if (folderFirstPage.size() > 1) {
            for (Map.Entry<String, Integer> en : folderFirstPage.entrySet()) {
                int spIdx = en.getValue();
                String folderLabel = leafName(en.getKey());
                toc.add(new TocItem(folderLabel, spine.get(spIdx).zipPath, "", spIdx, 0));
            }
        } else {
            for (int i = 0; i < spine.size(); i++) {
                toc.add(new TocItem("第 " + (i + 1) + " 頁", spine.get(i).zipPath, "", i, 0));
            }
        }
    }

    private static String buildCbzPageHtml(String imgZipPath) {
        String encoded = encodeZipPathForUrl(imgZipPath);
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no\">"
                + "</head><body><img src=\"" + encoded + "\" alt=\"\"/></body></html>";
    }

    private static String encodeZipPathForUrl(String path) {
        StringBuilder sb = new StringBuilder(path.length() + 16);
        byte[] bytes = path.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) {
            int v = b & 0xFF;
            if ((v >= 'a' && v <= 'z') || (v >= 'A' && v <= 'Z') || (v >= '0' && v <= '9')
                    || v == '/' || v == '-' || v == '_' || v == '.' || v == '~') {
                sb.append((char) v);
            } else {
                sb.append(String.format(Locale.US, "%%%02X", v));
            }
        }
        return sb.toString();
    }

    private void parseZipTxtBook() throws IOException {
        String zipBaseName = file.getName();
        if (zipBaseName.toLowerCase(Locale.US).endsWith(".zip")) {
            zipBaseName = zipBaseName.substring(0, zipBaseName.length() - 4);
        }
        title = zipBaseName;

        List<ZipEntry> txtEntries = new ArrayList<>();
        Enumeration<? extends ZipEntry> en = zipFile.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e.isDirectory()) continue;
            String norm = normalizePath(e.getName());
            String lower = norm.toLowerCase(Locale.US);
            if (!lower.endsWith(".txt")) continue;
            if (lower.startsWith("__macosx/") || lower.contains("/__macosx/")) continue;
            String leaf = leafName(norm);
            if (leaf.startsWith("._")) continue;
            txtEntries.add(e);
        }

        if (txtEntries.isEmpty()) {
            throw new IOException("此 ZIP 壓縮檔內沒有找到任何 TXT 文字檔");
        }

        // Plan A: Auto-filter tiny (< 1KB) readme/ad/disclaimer TXT files when main book TXT exists
        if (txtEntries.size() > 1) {
            boolean hasMainTxt = false;
            for (ZipEntry e : txtEntries) {
                if (e.getSize() < 0 || e.getSize() >= 2048) {
                    hasMainTxt = true;
                    break;
                }
            }
            if (hasMainTxt) {
                List<ZipEntry> filtered = new ArrayList<>();
                for (ZipEntry e : txtEntries) {
                    if (e.getSize() >= 0 && e.getSize() < 1024 && isReadmeOrAdTxt(leafName(normalizePath(e.getName())))) {
                        continue;
                    }
                    filtered.add(e);
                }
                if (!filtered.isEmpty()) {
                    txtEntries = filtered;
                }
            }
        }

        // Natural numeric sort (e.g., 第2卷 < 第10卷, 01.txt < 02.txt < 10.txt)
        Collections.sort(txtEntries, new Comparator<ZipEntry>() {
            @Override
            public int compare(ZipEntry a, ZipEntry b) {
                return compareNatural(normalizePath(a.getName()), normalizePath(b.getName()));
            }
        });

        boolean multiVol = txtEntries.size() > 1;
        List<TxtChapter> allChapters = new ArrayList<>();
        String firstEnc = null;

        for (ZipEntry entry : txtEntries) {
            Charset cs;
            try {
                InputStream sampleIn = zipFile.getInputStream(entry);
                try {
                    cs = detectTxtCharsetFromStream(sampleIn, entry.getSize());
                } finally {
                    sampleIn.close();
                }
            } catch (IOException ioe) {
                String msg = ioe.getMessage() != null ? ioe.getMessage().toLowerCase(Locale.US) : "";
                if (msg.contains("encrypt") || msg.contains("password")) {
                    throw new IOException("此 ZIP 壓縮檔受密碼保護，無法直接開啟", ioe);
                }
                throw new IOException("無法讀取 ZIP 內的 TXT（可能已加密或損毀）：" + ioe.getMessage(), ioe);
            }
            if (firstEnc == null) firstEnc = cs.name();

            String entryLeaf = leafName(normalizePath(entry.getName()));
            String volName = entryLeaf.toLowerCase(Locale.US).endsWith(".txt")
                    ? entryLeaf.substring(0, entryLeaf.length() - 4) : entryLeaf;
            String fallbackTitle = multiVol ? volName : zipBaseName;
            String volPrefix = multiVol ? volName : null;

            InputStream is = zipFile.getInputStream(entry);
            try {
                parseTxtStream(is, cs, fallbackTitle, volPrefix, allChapters);
            } finally {
                is.close();
            }
        }

        detectedEncoding = (firstEnc != null) ? firstEnc : "UTF-8";
        populateTxtSpine(allChapters);
    }

    private void populateTxtSpine(List<TxtChapter> chapters) {
        for (int i = 0; i < chapters.size(); i++) {
            TxtChapter ch = chapters.get(i);
            String vpath = String.format(Locale.US, "txt_chap_%04d.xhtml", i);
            txtChaptersByPath.put(vpath, ch);
            spine.add(new SpineItem(i, "txt_" + i, vpath, "application/xhtml+xml"));
            spineIndexByPath.put(vpath, i);
            toc.add(new TocItem(ch.title, vpath, "", i, 0));
        }
    }

    private static void parseTxtStream(InputStream is, Charset cs, String fallbackTitle,
                                       String volumePrefix, List<TxtChapter> outChapters) throws IOException {
        int startCount = outChapters.size();
        String curTitle = null;
        StringBuilder curBody = new StringBuilder();
        int partNum = 1;
        boolean sawAnyHeading = false;

        BufferedReader br = new BufferedReader(new InputStreamReader(is, cs), 32768);
        String line;
        boolean firstLine = true;
        while ((line = br.readLine()) != null) {
            if (firstLine) {
                firstLine = false;
                if (line.length() > 0 && line.charAt(0) == '\uFEFF') {
                    line = line.substring(1);
                }
            }
            String trimmed = trimCjkWhitespace(line);
            if (trimmed.isEmpty()) continue;

            String heading = extractTxtChapterHeading(trimmed);
            if (heading != null) {
                sawAnyHeading = true;
                if (curBody.length() > 0) {
                    String t = (curTitle != null && !curTitle.isEmpty()) ? curTitle : "前言";
                    outChapters.add(new TxtChapter(partNum > 1 ? (t + "（" + partNum + "）") : t, curBody.toString()));
                    curBody.setLength(0);
                    curTitle = heading;
                    partNum = 1;
                } else if (curTitle != null && !curTitle.isEmpty()) {
                    if (curTitle.length() + heading.length() < 42) {
                        curTitle = curTitle + " · " + heading;
                    } else {
                        curTitle = heading;
                    }
                } else {
                    curTitle = heading;
                }
                continue;
            }

            if (curBody.length() > 0) curBody.append('\n');
            curBody.append(trimmed);

            if (curBody.length() >= TXT_MAX_CHARS_PER_CHAPTER) {
                String t;
                if (curTitle != null && !curTitle.isEmpty()) {
                    t = (partNum == 1) ? curTitle : (curTitle + "（" + partNum + "）");
                } else if (volumePrefix != null && !volumePrefix.isEmpty()) {
                    t = (partNum == 1) ? volumePrefix : (volumePrefix + "（" + partNum + "）");
                } else {
                    t = "第 " + (outChapters.size() + 1) + " 節";
                }
                outChapters.add(new TxtChapter(t, curBody.toString()));
                curBody.setLength(0);
                partNum++;
            }
        }

        if (curBody.length() > 0 || outChapters.size() == startCount) {
            String t;
            if (curTitle != null && !curTitle.isEmpty()) {
                t = (partNum == 1) ? curTitle : (curTitle + "（" + partNum + "）");
            } else if (!sawAnyHeading && outChapters.size() == startCount) {
                t = fallbackTitle;
            } else if (volumePrefix != null && !volumePrefix.isEmpty()) {
                t = (partNum == 1) ? volumePrefix : (volumePrefix + "（" + partNum + "）");
            } else {
                t = "第 " + (outChapters.size() + 1) + " 節";
            }
            outChapters.add(new TxtChapter(t, curBody.toString()));
        }

        // For multi-TXT ZIP volumes, tag the first chapter of each volume so TOC clearly marks volume boundaries
        if (volumePrefix != null && !volumePrefix.isEmpty() && outChapters.size() > startCount) {
            TxtChapter first = outChapters.get(startCount);
            if (first.title != null && !first.title.contains(volumePrefix)) {
                outChapters.set(startCount, new TxtChapter("【" + volumePrefix + "】" + first.title, first.bodyText));
            }
        }
    }

    private static String leafName(String normPath) {
        int slash = normPath.lastIndexOf('/');
        return (slash >= 0) ? normPath.substring(slash + 1) : normPath;
    }

    private static boolean isReadmeOrAdTxt(String name) {
        String l = name.toLowerCase(Locale.US);
        return l.contains("readme") || l.contains("說明") || l.contains("说明")
                || l.contains("免責") || l.contains("免责") || l.contains("聲明") || l.contains("声明")
                || l.contains("廣告") || l.contains("广告") || l.contains("網址") || l.contains("网址")
                || l.contains("下載") || l.contains("下载") || l.contains("論壇") || l.contains("论坛")
                || l.contains("info") || l.contains("notice");
    }

    private static int compareNatural(String a, String b) {
        int ia = 0, ib = 0;
        int la = a.length(), lb = b.length();
        while (ia < la && ib < lb) {
            char ca = a.charAt(ia);
            char cb = b.charAt(ib);
            if (ca >= '0' && ca <= '9' && cb >= '0' && cb <= '9') {
                int sa = ia, sb = ib;
                while (ia < la && a.charAt(ia) >= '0' && a.charAt(ia) <= '9') ia++;
                while (ib < lb && b.charAt(ib) >= '0' && b.charAt(ib) <= '9') ib++;
                String na = a.substring(sa, ia).replaceFirst("^0+", "");
                String nb = b.substring(sb, ib).replaceFirst("^0+", "");
                if (na.length() != nb.length()) return Integer.compare(na.length(), nb.length());
                int cmp = na.compareTo(nb);
                if (cmp != 0) return cmp;
            } else {
                char lca = Character.toLowerCase(ca);
                char lcb = Character.toLowerCase(cb);
                if (lca != lcb) return Character.compare(lca, lcb);
                ia++;
                ib++;
            }
        }
        return Integer.compare(la - ia, lb - ib);
    }

    private static String extractTxtChapterHeading(String line) {
        int len = line.length();
        if (len < 2 || len > 55) return null;
        char last = line.charAt(len - 1);
        if (last == '。' || last == '，' || last == '；' || last == ',' || last == ';') return null;

        // Strip leading emojis / decorative symbols (e.g. "🍎 第623章", "★ 第10章", "### 第3回")
        // without stripping dialogue quotes (“「『"').
        int i = 0;
        while (i < len) {
            int cp = line.codePointAt(i);
            int type = Character.getType(cp);
            boolean isWs = (cp <= ' ' || cp == '\u3000' || cp == '\u00A0' || cp == '\uFEFF');
            boolean isDecor = isWs
                    || cp > 0xFFFF
                    || type == Character.OTHER_SYMBOL
                    || type == Character.MATH_SYMBOL
                    || type == Character.CURRENCY_SYMBOL
                    || type == Character.MODIFIER_SYMBOL
                    || (cp <= 0xFFFF && TXT_DECOR_CHARS.indexOf((char) cp) >= 0);
            if (isDecor) {
                i += Character.charCount(cp);
            } else {
                break;
            }
        }
        if (i >= len) return null;
        String cleaned = line.substring(i);
        java.util.regex.Matcher pm = TXT_PREFIX_RE.matcher(cleaned);
        if (pm.matches()) {
            cleaned = trimCjkWhitespace(pm.group(1));
        }
        if (cleaned.length() < 2 || cleaned.length() > 48) return null;
        return TXT_CHAP_RE.matcher(cleaned).matches() ? cleaned : null;
    }

    private static String trimCjkWhitespace(String s) {
        if (s == null) return "";
        int start = 0;
        int end = s.length();
        while (start < end) {
            char c = s.charAt(start);
            if (c <= ' ' || c == '\u3000' || c == '\u00A0' || c == '\uFEFF') start++;
            else break;
        }
        while (end > start) {
            char c = s.charAt(end - 1);
            if (c <= ' ' || c == '\u3000' || c == '\u00A0' || c == '\uFEFF') end--;
            else break;
        }
        return s.substring(start, end);
    }

    private static String buildTxtChapterHtml(TxtChapter ch) {
        StringBuilder sb = new StringBuilder(ch.bodyText.length() + 512);
        sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>")
                .append("h2.ink-txt-title{font-size:1.25em;font-weight:bold;text-indent:0;margin-block:0.6em;}")
                .append("p.ink-txt-p{text-indent:2em;margin-block:0.35em;}")
                .append("</style></head><body>");
        if (ch.title != null && !ch.title.isEmpty()) {
            sb.append("<h2 class=\"ink-txt-title\">");
            appendHtmlEscaped(sb, ch.title);
            sb.append("</h2>");
        }
        if (ch.bodyText != null && !ch.bodyText.isEmpty()) {
            int pos = 0;
            int len = ch.bodyText.length();
            while (pos < len) {
                int nl = ch.bodyText.indexOf('\n', pos);
                int end = (nl >= 0) ? nl : len;
                if (end > pos) {
                    sb.append("<p class=\"ink-txt-p\">");
                    appendHtmlEscaped(sb, ch.bodyText.substring(pos, end));
                    sb.append("</p>");
                }
                pos = end + 1;
            }
        }
        sb.append("</body></html>");
        return sb.toString();
    }

    private static void appendHtmlEscaped(StringBuilder sb, String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&') sb.append("&amp;");
            else if (c == '<') sb.append("&lt;");
            else if (c == '>') sb.append("&gt;");
            else sb.append(c);
        }
    }

    private static Charset detectTxtCharset(File file) throws IOException {
        FileInputStream fis = new FileInputStream(file);
        try {
            return detectTxtCharsetFromStream(fis, file.length());
        } finally {
            fis.close();
        }
    }

    private static Charset detectTxtCharsetFromStream(InputStream is, long knownTotalSize) throws IOException {
        byte[] sample = new byte[65536];
        int n = 0;
        int r;
        while (n < sample.length && (r = is.read(sample, n, sample.length - n)) > 0) {
            n += r;
        }
        if (n == 0) return StandardCharsets.UTF_8;
        boolean truncated = (knownTotalSize > n) || (knownTotalSize < 0 && n == sample.length);
        return detectTxtCharsetFromSample(sample, n, truncated);
    }

    private static Charset detectTxtCharsetFromSample(byte[] sample, int n, boolean truncated) {
        // 1. Check BOM
        if (n >= 3 && (sample[0] & 0xFF) == 0xEF && (sample[1] & 0xFF) == 0xBB && (sample[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        if (n >= 2 && (sample[0] & 0xFF) == 0xFF && (sample[1] & 0xFF) == 0xFE) {
            return StandardCharsets.UTF_16LE;
        }
        if (n >= 2 && (sample[0] & 0xFF) == 0xFE && (sample[1] & 0xFF) == 0xFF) {
            return StandardCharsets.UTF_16BE;
        }

        // 2. Strict UTF-8 validation
        if (isValidUtf8(sample, n, truncated)) {
            return StandardCharsets.UTF_8;
        }

        // 3. Compare GB18030 vs Big5 for legacy Chinese TXT encodings
        int evalLen = truncated ? Math.max(0, n - 2) : n;
        Charset gb = safeCharset("GB18030", StandardCharsets.UTF_8);
        Charset big5 = safeCharset("Big5", gb);
        if (gb.equals(big5)) return gb;

        int gbScore = scoreChineseText(new String(sample, 0, evalLen, gb));
        int big5Score = scoreChineseText(new String(sample, 0, evalLen, big5));
        return (big5Score > gbScore) ? big5 : gb;
    }

    private static Charset safeCharset(String name, Charset fallback) {
        try {
            return Charset.forName(name);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean isValidUtf8(byte[] buf, int len, boolean allowTrailingPartial) {
        int i = 0;
        while (i < len) {
            int b0 = buf[i] & 0xFF;
            if (b0 < 0x80) {
                i++;
            } else if ((b0 & 0xE0) == 0xC0) {
                if (b0 < 0xC2) return false;
                if (i + 1 >= len) return allowTrailingPartial;
                if ((buf[i + 1] & 0xC0) != 0x80) return false;
                i += 2;
            } else if ((b0 & 0xF0) == 0xE0) {
                if (i + 2 >= len) return allowTrailingPartial;
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80) return false;
                if (b0 == 0xE0 && b1 < 0xA0) return false;
                if (b0 == 0xED && b1 >= 0xA0) return false;
                i += 3;
            } else if ((b0 & 0xF8) == 0xF0) {
                if (b0 > 0xF4) return false;
                if (i + 3 >= len) return allowTrailingPartial;
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                int b3 = buf[i + 3] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) return false;
                if (b0 == 0xF0 && b1 < 0x90) return false;
                if (b0 == 0xF4 && b1 >= 0x90) return false;
                i += 4;
            } else {
                return false;
            }
        }
        return true;
    }

    private static int scoreChineseText(String s) {
        final String common = "的了一是不在人有我他這这為为之大來来以個个中上們们到說说國国和地也子你她沒没會会就都道著着看去想對对裡里";
        final String punct = "，。！？：「」『』、；（）《》“”‘’—…";
        int score = 0;
        int len = Math.min(s.length(), 16000);
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c == '\uFFFD') {
                score -= 50;
            } else if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') {
                score -= 25;
            } else if (common.indexOf(c) >= 0) {
                score += 6;
            } else if (punct.indexOf(c) >= 0) {
                score += 5;
            } else if (c >= 0x4E00 && c <= 0x9FFF) {
                score += 1;
            } else if ((c >= 0xE000 && c <= 0xF8FF) || (c >= 0x0080 && c <= 0x02FF)) {
                score -= 4;
            }
        }
        return score;
    }

    public String getChapterTitleForSpine(int spineIdx) {
        if (spineIdx < 0 || spineIdx >= spine.size()) return "";
        String best = null;
        for (int i = 0; i < toc.size(); i++) {
            TocItem ti = toc.get(i);
            if (ti.spineIndex == spineIdx) {
                return ti.title;
            }
            if (ti.spineIndex >= 0 && ti.spineIndex < spineIdx) {
                best = ti.title;
            }
        }
        if (best != null) return best;
        return "第 " + (spineIdx + 1) + " 節";
    }

    private String findOpfPath() {
        try {
            InputStream is = openEntryStream("META-INF/container.xml");
            if (is != null) {
                try {
                    XmlPullParser p = Xml.newPullParser();
                    p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
                    p.setInput(is, "UTF-8");
                    int ev = p.getEventType();
                    while (ev != XmlPullParser.END_DOCUMENT) {
                        if (ev == XmlPullParser.START_TAG) {
                            String name = localName(p.getName());
                            if ("rootfile".equalsIgnoreCase(name)) {
                                String fp = p.getAttributeValue(null, "full-path");
                                if (fp != null && !fp.trim().isEmpty()) {
                                    return normalizePath(fp.trim());
                                }
                            }
                        }
                        ev = p.next();
                    }
                } finally {
                    is.close();
                }
            }
        } catch (Exception ignored) {
        }
        // Fallback: find any .opf file
        for (String key : entryMap.keySet()) {
            if (key.toLowerCase(Locale.US).endsWith(".opf")) {
                return key;
            }
        }
        return null;
    }

    private void parseOpf() throws IOException {
        String opfPath = findOpfPath();
        if (opfPath == null) {
            throw new IOException("無效的 EPUB 檔案（找不到 content.opf）");
        }
        int slash = opfPath.lastIndexOf('/');
        opfDir = (slash >= 0) ? opfPath.substring(0, slash + 1) : "";

        Map<String, ManifestItem> manifest = new HashMap<>();
        List<String> spineRefs = new ArrayList<>();
        String coverMetaId = null;
        String spineTocId = null;

        InputStream is = openEntryStream(opfPath);
        if (is == null) throw new IOException("無法讀取 OPF：" + opfPath);
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(new BufferedInputStream(is), "UTF-8");

            String currentMetaProp = null;
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String tag = localName(p.getName()).toLowerCase(Locale.US);
                    if ("title".equals(tag) && title.isEmpty()) {
                        title = safeNextText(p).trim();
                    } else if ("creator".equals(tag) && author.isEmpty()) {
                        author = safeNextText(p).trim();
                    } else if ("language".equals(tag) && language.isEmpty()) {
                        language = safeNextText(p).trim();
                    } else if ("meta".equals(tag)) {
                        String nameAttr = p.getAttributeValue(null, "name");
                        String contentAttr = p.getAttributeValue(null, "content");
                        String propAttr = p.getAttributeValue(null, "property");
                        if ("cover".equalsIgnoreCase(nameAttr) && contentAttr != null) {
                            coverMetaId = contentAttr.trim();
                        }
                        if ("rendition:layout".equalsIgnoreCase(propAttr)) {
                            String val = safeNextText(p).trim();
                            if ("pre-paginated".equalsIgnoreCase(val)) {
                                fixedLayout = true;
                            }
                        } else if (propAttr != null) {
                            currentMetaProp = propAttr;
                        }
                    } else if ("item".equals(tag)) {
                        String id = p.getAttributeValue(null, "id");
                        String href = p.getAttributeValue(null, "href");
                        String mt = p.getAttributeValue(null, "media-type");
                        String props = p.getAttributeValue(null, "properties");
                        if (id != null && href != null) {
                            String resolved = resolveRelative(opfDir, href);
                            ManifestItem mi = new ManifestItem(id, resolved, mt != null ? mt : "", props != null ? props : "");
                            manifest.put(id, mi);
                            if (props != null) {
                                String pl = " " + props.toLowerCase(Locale.US) + " ";
                                if (pl.contains(" nav ") && navZipPath == null) {
                                    navZipPath = resolved;
                                }
                                if (pl.contains(" cover-image ") && coverZipPath == null) {
                                    coverZipPath = resolved;
                                }
                            }
                            if ("application/x-dtbncx+xml".equalsIgnoreCase(mt) && ncxZipPath == null) {
                                ncxZipPath = resolved;
                            }
                        }
                    } else if ("spine".equals(tag)) {
                        String ppd = p.getAttributeValue(null, "page-progression-direction");
                        if (ppd != null) pageProgression = ppd.trim().toLowerCase(Locale.US);
                        String tocAttr = p.getAttributeValue(null, "toc");
                        if (tocAttr != null) spineTocId = tocAttr.trim();
                    } else if ("itemref".equals(tag)) {
                        String idref = p.getAttributeValue(null, "idref");
                        String linear = p.getAttributeValue(null, "linear");
                        if (idref != null && !"no".equalsIgnoreCase(linear)) {
                            spineRefs.add(idref.trim());
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    currentMetaProp = null;
                }
                ev = p.next();
            }
        } catch (Exception e) {
            throw new IOException("解析 OPF 失敗：" + e.getMessage(), e);
        } finally {
            is.close();
        }

        if (spineTocId != null && ncxZipPath == null) {
            ManifestItem m = manifest.get(spineTocId);
            if (m != null) ncxZipPath = m.zipPath;
        }

        // Resolve cover fallback
        if (coverZipPath == null && coverMetaId != null) {
            ManifestItem m = manifest.get(coverMetaId);
            if (m != null && m.mediaType.toLowerCase(Locale.US).startsWith("image/")) {
                coverZipPath = m.zipPath;
            }
        }
        if (coverZipPath == null) {
            for (ManifestItem m : manifest.values()) {
                if (m.mediaType.toLowerCase(Locale.US).startsWith("image/")) {
                    String il = m.id.toLowerCase(Locale.US);
                    String pl = m.zipPath.toLowerCase(Locale.US);
                    if (il.contains("cover") || pl.contains("cover")) {
                        coverZipPath = m.zipPath;
                        break;
                    }
                }
            }
        }
        if (coverZipPath == null && fixedLayout) {
            for (ManifestItem m : manifest.values()) {
                if (m.mediaType.toLowerCase(Locale.US).startsWith("image/")) {
                    coverZipPath = m.zipPath;
                    break;
                }
            }
        }

        // Build spine
        for (int i = 0; i < spineRefs.size(); i++) {
            String idref = spineRefs.get(i);
            ManifestItem mi = manifest.get(idref);
            if (mi != null) {
                int idx = spine.size();
                spine.add(new SpineItem(idx, idref, mi.zipPath, mi.mediaType));
                spineIndexByPath.put(mi.zipPath.toLowerCase(Locale.US), idx);
            }
        }
    }

    private void parseToc() {
        if (navZipPath != null) {
            parseNavXhtml(navZipPath);
        }
        if (toc.isEmpty() && ncxZipPath != null) {
            parseNcx(ncxZipPath);
        }
        if (toc.isEmpty()) {
            for (int i = 0; i < spine.size(); i++) {
                SpineItem si = spine.get(i);
                toc.add(new TocItem("第 " + (i + 1) + " 節", si.zipPath, "", i, 0));
            }
        }
    }

    private void parseNavXhtml(String navPath) {
        int slash = navPath.lastIndexOf('/');
        String navDir = (slash >= 0) ? navPath.substring(0, slash + 1) : "";
        InputStream is = null;
        try {
            is = openEntryStream(navPath);
            if (is == null) return;
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(new BufferedInputStream(is), "UTF-8");

            boolean inTocNav = false;
            boolean foundAnyNav = false;
            int olDepth = 0;
            String pendingHref = null;
            StringBuilder linkText = null;

            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String tag = localName(p.getName()).toLowerCase(Locale.US);
                    if ("nav".equals(tag)) {
                        String type = getAttrIgnoreNamespace(p, "type");
                        String id = p.getAttributeValue(null, "id");
                        if ((type != null && type.toLowerCase(Locale.US).contains("toc"))
                                || (id != null && id.toLowerCase(Locale.US).contains("toc"))
                                || !foundAnyNav) {
                            inTocNav = true;
                            foundAnyNav = true;
                            olDepth = 0;
                        }
                    } else if (inTocNav && "ol".equals(tag)) {
                        olDepth++;
                    } else if (inTocNav && "a".equals(tag)) {
                        pendingHref = p.getAttributeValue(null, "href");
                        linkText = new StringBuilder();
                    }
                } else if (ev == XmlPullParser.TEXT) {
                    if (linkText != null) {
                        linkText.append(p.getText());
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String tag = localName(p.getName()).toLowerCase(Locale.US);
                    if ("nav".equals(tag) && inTocNav) {
                        if (!toc.isEmpty()) break;
                        inTocNav = false;
                    } else if (inTocNav && "ol".equals(tag)) {
                        if (olDepth > 0) olDepth--;
                    } else if (inTocNav && "a".equals(tag) && linkText != null) {
                        String label = collapseWhitespace(linkText.toString());
                        if (!label.isEmpty() && pendingHref != null) {
                            addTocHref(label, navDir, pendingHref, Math.max(0, olDepth - 1));
                        }
                        pendingHref = null;
                        linkText = null;
                    }
                }
                ev = p.next();
            }
        } catch (Exception ignored) {
        } finally {
            if (is != null) {
                try { is.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void parseNcx(String ncxPath) {
        int slash = ncxPath.lastIndexOf('/');
        String ncxDir = (slash >= 0) ? ncxPath.substring(0, slash + 1) : "";
        InputStream is = null;
        try {
            is = openEntryStream(ncxPath);
            if (is == null) return;
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(new BufferedInputStream(is), "UTF-8");

            Stack<String> labelStack = new Stack<>();
            Stack<Boolean> emittedStack = new Stack<>();
            boolean inNavLabel = false;
            int depth = 0;

            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String tag = localName(p.getName()).toLowerCase(Locale.US);
                    if ("navpoint".equals(tag)) {
                        labelStack.push("");
                        emittedStack.push(false);
                        depth++;
                    } else if ("navlabel".equals(tag)) {
                        inNavLabel = true;
                    } else if ("text".equals(tag) && inNavLabel && !labelStack.isEmpty()) {
                        String t = collapseWhitespace(safeNextText(p));
                        labelStack.pop();
                        labelStack.push(t);
                    } else if ("content".equals(tag) && !labelStack.isEmpty()) {
                        String src = p.getAttributeValue(null, "src");
                        String lbl = labelStack.peek();
                        if (src != null && !emittedStack.peek()) {
                            emittedStack.pop();
                            emittedStack.push(true);
                            addTocHref(lbl.isEmpty() ? "章節" : lbl, ncxDir, src, Math.max(0, depth - 1));
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String tag = localName(p.getName()).toLowerCase(Locale.US);
                    if ("navlabel".equals(tag)) {
                        inNavLabel = false;
                    } else if ("navpoint".equals(tag)) {
                        if (!labelStack.isEmpty()) labelStack.pop();
                        if (!emittedStack.isEmpty()) emittedStack.pop();
                        if (depth > 0) depth--;
                    }
                }
                ev = p.next();
            }
        } catch (Exception ignored) {
        } finally {
            if (is != null) {
                try { is.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void addTocHref(String label, String baseDir, String rawHref, int depth) {
        String href = rawHref.trim();
        String frag = "";
        int hash = href.indexOf('#');
        if (hash >= 0) {
            frag = href.substring(hash + 1);
            href = href.substring(0, hash);
        }
        String resolved = resolveRelative(baseDir, href);
        int spIdx = findSpineIndex(resolved);
        if (spIdx >= 0) {
            toc.add(new TocItem(label, resolved, frag, spIdx, depth));
        }
    }

    public int findSpineIndex(String zipPath) {
        if (zipPath == null) return -1;
        String norm = normalizePath(zipPath).toLowerCase(Locale.US);
        Integer idx = spineIndexByPath.get(norm);
        if (idx != null) return idx;
        try {
            String dec = normalizePath(URLDecoder.decode(zipPath, "UTF-8")).toLowerCase(Locale.US);
            idx = spineIndexByPath.get(dec);
            if (idx != null) return idx;
        } catch (Exception ignored) {
        }
        return -1;
    }

    public List<SearchHit> searchText(String query, int maxResults) {
        List<SearchHit> hits = new ArrayList<>();
        if (query == null || query.trim().isEmpty()) return hits;
        String qLower = query.trim().toLowerCase(Locale.US);

        for (int i = 0; i < spine.size() && hits.size() < maxResults; i++) {
            try {
                String html = readEntryText(spine.get(i).zipPath);
                if (html == null || html.isEmpty()) continue;
                String plain = stripHtmlToPlainText(html);
                if (plain.isEmpty()) continue;
                String pLower = plain.toLowerCase(Locale.US);
                int pos = 0;
                int hitsInChap = 0;
                String chapTitle = getChapterTitleForSpine(i);
                while (hits.size() < maxResults && hitsInChap < 5) {
                    int found = pLower.indexOf(qLower, pos);
                    if (found < 0) break;
                    int s = Math.max(0, found - 22);
                    int e = Math.min(plain.length(), found + qLower.length() + 36);
                    String snip = (s > 0 ? "…" : "") + plain.substring(s, e).trim() + (e < plain.length() ? "…" : "");
                    float frac = plain.length() > 0 ? ((float) found / (float) plain.length()) : 0f;
                    hits.add(new SearchHit(i, chapTitle, snip, frac));
                    pos = found + qLower.length();
                    hitsInChap++;
                }
            } catch (Exception ignored) {
            }
        }
        return hits;
    }

    public static String stripHtmlToPlainText(String html) {
        if (html == null) return "";
        // Remove <head>, <style>, <script> blocks
        String s = html.replaceAll("(?is)<(head|style|script)[^>]*>.*?</\\1>", " ");
        s = s.replaceAll("(?s)<[^>]+>", " ");
        s = s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&ldquo;", "「")
                .replace("&rdquo;", "」");
        return collapseWhitespace(s);
    }

    public static BookMeta peekMetadataAndThumb(File epubFile, File thumbOutFile) {
        EpubBook book = null;
        try {
            book = new EpubBook(epubFile);
            BookMeta meta = new BookMeta();
            meta.title = book.title;
            meta.author = book.author;
            meta.language = book.language;
            meta.fixedLayout = book.fixedLayout;
            meta.pageProgression = book.pageProgression;
            meta.coverZipPath = book.coverZipPath;
            meta.spineCount = book.spine.size();

            if (thumbOutFile != null && book.coverZipPath != null && !thumbOutFile.exists()) {
                try {
                    byte[] imgBytes = book.readEntryBytes(book.coverZipPath);
                    if (imgBytes != null && imgBytes.length > 64) {
                        saveThumbnail(imgBytes, thumbOutFile, 240, 320);
                    }
                } catch (Exception ignored) {
                }
            }
            return meta;
        } catch (Exception e) {
            return null;
        } finally {
            if (book != null) book.close();
        }
    }

    private static void saveThumbnail(byte[] imgBytes, File outFile, int maxW, int maxH) throws IOException {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.length, opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return;

        int sample = 1;
        while ((opts.outWidth / sample) > maxW * 2 || (opts.outHeight / sample) > maxH * 2) {
            sample *= 2;
        }
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = sample;
        Bitmap raw = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.length, opts);
        if (raw == null) return;
        try {
            float scale = Math.min((float) maxW / raw.getWidth(), (float) maxH / raw.getHeight());
            Bitmap target = raw;
            if (scale < 1.0f) {
                int nw = Math.max(1, Math.round(raw.getWidth() * scale));
                int nh = Math.max(1, Math.round(raw.getHeight() * scale));
                target = Bitmap.createScaledBitmap(raw, nw, nh, true);
            }
            try {
                File parent = outFile.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream fos = new FileOutputStream(outFile);
                try {
                    target.compress(Bitmap.CompressFormat.JPEG, 85, fos);
                } finally {
                    fos.close();
                }
            } finally {
                if (target != raw && !target.isRecycled()) target.recycle();
            }
        } finally {
            if (!raw.isRecycled()) raw.recycle();
        }
    }

    public static String guessMimeType(String path) {
        if (path == null) return "application/octet-stream";
        String l = path.toLowerCase(Locale.US);
        if (l.endsWith(".xhtml") || l.endsWith(".xht")) return "application/xhtml+xml";
        if (l.endsWith(".html") || l.endsWith(".htm")) return "text/html";
        if (l.endsWith(".css")) return "text/css";
        if (l.endsWith(".js")) return "application/javascript";
        if (l.endsWith(".svg")) return "image/svg+xml";
        if (l.endsWith(".jpg") || l.endsWith(".jpeg")) return "image/jpeg";
        if (l.endsWith(".png")) return "image/png";
        if (l.endsWith(".gif")) return "image/gif";
        if (l.endsWith(".webp")) return "image/webp";
        if (l.endsWith(".bmp")) return "image/bmp";
        if (l.endsWith(".ttf")) return "font/ttf";
        if (l.endsWith(".otf")) return "font/otf";
        if (l.endsWith(".woff")) return "font/woff";
        if (l.endsWith(".woff2")) return "font/woff2";
        if (l.endsWith(".xml") || l.endsWith(".ncx") || l.endsWith(".opf")) return "application/xml";
        return "application/octet-stream";
    }

    public static String resolveRelative(String baseDir, String href) {
        if (href == null) return "";
        String clean = href.replace('\\', '/').trim();
        if (clean.startsWith("/")) clean = clean.substring(1);
        else clean = baseDir + clean;
        return normalizePath(clean);
    }

    public static String normalizePath(String p) {
        if (p == null) return "";
        String s = p.replace('\\', '/');
        while (s.startsWith("/")) s = s.substring(1);
        String[] parts = s.split("/");
        List<String> out = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (!out.isEmpty()) out.remove(out.size() - 1);
            } else {
                out.add(part);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(out.get(i));
        }
        return sb.toString();
    }

    private static String localName(String qname) {
        if (qname == null) return "";
        int colon = qname.indexOf(':');
        return (colon >= 0) ? qname.substring(colon + 1) : qname;
    }

    private static String getAttrIgnoreNamespace(XmlPullParser p, String localTarget) {
        int count = p.getAttributeCount();
        for (int i = 0; i < count; i++) {
            if (localTarget.equalsIgnoreCase(localName(p.getAttributeName(i)))) {
                return p.getAttributeValue(i);
            }
        }
        return null;
    }

    private static String safeNextText(XmlPullParser p) {
        try {
            String t = p.nextText();
            return t != null ? t : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String collapseWhitespace(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", " ").trim();
    }
}
