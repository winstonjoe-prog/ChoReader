package com.momobook.inkread;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java offline reader for DRM-free Amazon Kindle AZW3 (KF8), MOBI (MOBI6),
 * Joint MOBI+KF8 (Combo), and PalmDOC e-book files.
 * Supports:
 * - PalmDOC LZ77 & HUFF/CDIC decompression + extraDataFlags trailing strip
 * - EXTH metadata (title, author, language, cover offset, KF8 BOUNDARY)
 * - KF8 FDST flows (HTML + embedded CSS), SKEL/FRAG XHTML reconstruction, NCX TOC
 * - MOBI6 <mbp:pagebreak/> chapter splitting & recindex images
 * - On-demand lazy image reading directly from PDB records
 */
public final class MobiAzw3Parser implements Closeable {

    public static class ChapterData {
        public final String path;
        public final String title;
        public final String html;
        public final int rawStartOffset;

        public ChapterData(String path, String title, String html, int rawStartOffset) {
            this.path = path;
            this.title = title;
            this.html = html;
            this.rawStartOffset = rawStartOffset;
        }
    }

    public static class TocData {
        public final String title;
        public final int spineIndex;
        public final int depth;

        public TocData(String title, int spineIndex, int depth) {
            this.title = title;
            this.spineIndex = spineIndex;
            this.depth = depth;
        }
    }

    private static class ImageEntry {
        final String path;
        final int pdbRecordIndex;

        ImageEntry(String path, int pdbRecordIndex) {
            this.path = path;
            this.pdbRecordIndex = pdbRecordIndex;
        }
    }

    private static class MobiHeaderInfo {
        int baseRec = 0;
        int compression = 1;
        int textLength = 0;
        int textRecCount = 0;
        int encryptionType = 0;
        int headerLen = 0;
        int formatVersion = 6;
        int textEncoding = 65001;
        int firstImageIndex = -1;
        int huffRecIndex = -1;
        int huffRecCount = 0;
        int extraDataFlags = 0;
        int fdstIndex = -1;
        int ncxIndex = -1;
        int fragIndex = -1;
        int skelIndex = -1;
        String title = "";
        String author = "";
        String language = "";
        int coverOffset = -1;
        int thumbOffset = -1;
        int kf8Boundary = -1;
        boolean fixedLayout = false;
        String pageProgression = "";
    }

    private static class IndxEntry {
        final String label;
        final Map<Integer, List<Integer>> tags = new HashMap<>();

        IndxEntry(String label) {
            this.label = label;
        }

        int firstTag(int id, int defVal) {
            List<Integer> v = tags.get(id);
            return (v != null && !v.isEmpty()) ? v.get(0) : defVal;
        }
    }

    private static class IndxTable {
        final List<IndxEntry> entries = new ArrayList<>();
        final Map<Integer, String> cncxStrings = new HashMap<>();
    }

    private static final Pattern RE_KINDLE_EMBED = Pattern.compile(
            "kindle:embed:([0-9A-Za-z]+)(?:\\?[^\"'\\s<>]*)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern RE_KINDLE_FLOW = Pattern.compile(
            "kindle:flow:([0-9A-Za-z]+)(?:\\?[^\"'\\s<>]*)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern RE_KINDLE_POS = Pattern.compile(
            "kindle:pos:fid:([0-9A-Za-z]+):off:([0-9A-Za-z]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RE_A_FILEPOS = Pattern.compile(
            "<a\\b([^>]*?)\\bfilepos\\s*=\\s*[\"']?0*([0-9]+)[\"']?([^>]*)>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern RE_ATTR_ID = Pattern.compile(
            "\\bid\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern RE_ATTR_AID = Pattern.compile(
            "\\baid\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern RE_IMG_RECINDEX = Pattern.compile(
            "<img\\b([^>]*?)\\b(?:media)?recindex\\s*=\\s*[\"']?0*([0-9]+)[\"']?([^>]*)>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern RE_PAGEBREAK = Pattern.compile(
            "(?is)<mbp:pagebreak\\b[^>]*?/?>|<div\\b[^>]*page-break-before\\s*:\\s*always[^>]*>\\s*</div>");
    private static final Pattern RE_HEADING = Pattern.compile(
            "(?is)<h[1-4][^>]*>(.*?)</h[1-4]>");
    private static final Pattern RE_TITLE_TAG = Pattern.compile(
            "(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern RE_BODY_INNER = Pattern.compile(
            "(?is)<body[^>]*>(.*)</body\\s*>");
    private static final Pattern RE_STYLE_TAG = Pattern.compile(
            "(?is)<style[^>]*>.*?</style>");
    private static final Pattern RE_LINK_CSS = Pattern.compile(
            "(?is)<link\\b[^>]*rel\\s*=\\s*[\"']?stylesheet[\"']?[^>]*>");

    private final File file;
    private RandomAccessFile raf;
    private int[] recOffsets;
    private int numRecords;

    public String title = "";
    public String author = "";
    public String language = "";
    public String coverPath = null;
    public boolean isKf8 = false;
    public boolean fixedLayout = false;
    public String pageProgression = "";

    public final List<ChapterData> chapters = new ArrayList<>();
    public final List<TocData> toc = new ArrayList<>();
    private final Map<String, ChapterData> chapterByPath = new HashMap<>();
    private final Map<Integer, Integer> spineIndexByFid = new HashMap<>();
    private final Map<String, byte[]> flowBytesByPath = new HashMap<>();
    private final Map<Integer, ImageEntry> imageBy1BasedIndex = new LinkedHashMap<>();
    private final Map<String, ImageEntry> imageByPath = new HashMap<>();

    public MobiAzw3Parser(File file) throws IOException {
        this.file = file;
        this.raf = new RandomAccessFile(file, "r");
        try {
            parseAll();
        } catch (IOException e) {
            close();
            throw e;
        } catch (Throwable t) {
            close();
            throw new IOException("解析電子書失敗：" + t.getMessage(), t);
        }
    }

    @Override
    public void close() {
        if (raf != null) {
            try {
                raf.close();
            } catch (Exception ignored) {
            }
            raf = null;
        }
    }

    public byte[] readResourceBytes(String normPath) throws IOException {
        if (normPath == null) return null;
        ChapterData ch = chapterByPath.get(normPath);
        if (ch != null) {
            return ch.html.getBytes(StandardCharsets.UTF_8);
        }
        byte[] fl = flowBytesByPath.get(normPath);
        if (fl != null) {
            return fl;
        }
        ImageEntry img = imageByPath.get(normPath);
        if (img != null && raf != null) {
            synchronized (this) {
                if (raf != null) {
                    return readRecord(img.pdbRecordIndex);
                }
            }
        }
        return null;
    }

    public String readResourceText(String normPath) throws IOException {
        if (normPath == null) return null;
        ChapterData ch = chapterByPath.get(normPath);
        if (ch != null) return ch.html;
        byte[] b = readResourceBytes(normPath);
        return b != null ? new String(b, StandardCharsets.UTF_8) : null;
    }

    private void parseAll() throws IOException {
        long fileLen = raf.length();
        if (fileLen < 86) {
            throw new IOException("檔案過小或格式不完整");
        }
        byte[] pdbHdr = new byte[78];
        raf.seek(0);
        raf.readFully(pdbHdr);
        String pdbName = readNullTerminated(pdbHdr, 0, 32, StandardCharsets.UTF_8).trim();
        numRecords = u16(pdbHdr, 76);
        if (numRecords < 2 || numRecords > 200000) {
            throw new IOException("無效的 MOBI / AZW3 標頭（記錄數異常：" + numRecords + "）");
        }

        recOffsets = new int[numRecords + 1];
        byte[] recTbl = new byte[numRecords * 8];
        raf.readFully(recTbl);
        for (int i = 0; i < numRecords; i++) {
            recOffsets[i] = (int) u32(recTbl, i * 8);
        }
        recOffsets[numRecords] = (int) Math.min(fileLen, Integer.MAX_VALUE);

        MobiHeaderInfo hdr0 = parseMobiHeader(0);
        int globalFirstImage = hdr0.firstImageIndex;
        MobiHeaderInfo active = hdr0;

        // Check for Joint MOBI6 + KF8 (Combo) BOUNDARY record
        if (hdr0.kf8Boundary > 0 && hdr0.kf8Boundary + 1 < numRecords) {
            byte[] bRec = readRecord(hdr0.kf8Boundary);
            if (startsWithAscii(bRec, "BOUNDARY")) {
                MobiHeaderInfo kf8Hdr = parseMobiHeader(hdr0.kf8Boundary + 1);
                if (kf8Hdr.textRecCount > 0) {
                    active = kf8Hdr;
                    if (active.title.isEmpty()) active.title = hdr0.title;
                    if (active.author.isEmpty()) active.author = hdr0.author;
                    if (active.language.isEmpty()) active.language = hdr0.language;
                    if (active.coverOffset < 0) active.coverOffset = hdr0.coverOffset;
                    if (active.thumbOffset < 0) active.thumbOffset = hdr0.thumbOffset;
                    if (globalFirstImage < 0 && active.firstImageIndex > 0) {
                        globalFirstImage = active.firstImageIndex;
                    }
                }
            }
        }
        if (globalFirstImage < 0) globalFirstImage = active.firstImageIndex;

        if (active.encryptionType != 0) {
            throw new IOException("此檔案受 Amazon DRM 加密保護，無法直接開啟（請先解密或轉檔）");
        }

        isKf8 = (active.formatVersion >= 8);
        title = !active.title.isEmpty() ? active.title : (!pdbName.isEmpty() ? pdbName : stripExt(file.getName()));
        author = active.author;
        language = active.language;
        fixedLayout = active.fixedLayout;
        pageProgression = active.pageProgression;

        // Index image records (lazy on-demand read)
        indexImageRecords(globalFirstImage, active.coverOffset, active.thumbOffset);

        // Decompress raw text stream
        byte[] rawStream = decompressAllText(active);
        Charset textCs = (active.textEncoding == 1252)
                ? safeCharset("windows-1252", StandardCharsets.UTF_8)
                : StandardCharsets.UTF_8;

        // Split FDST flows if KF8
        byte[] htmlBytes = rawStream;
        List<String> cssFlowPaths = new ArrayList<>();
        if (isKf8 && active.fdstIndex > 0) {
            int absFdst = resolveRecordIndex(active.baseRec, active.fdstIndex, "FDST");
            if (absFdst > 0 && absFdst < numRecords) {
                byte[] fdstRec = readRecord(absFdst);
                if (fdstRec.length >= 12 && startsWithAscii(fdstRec, "FDST")) {
                    int secStart = (int) u32(fdstRec, 4);
                    int numFlows = (int) u32(fdstRec, 8);
                    if (secStart >= 12 && numFlows >= 1 && secStart + numFlows * 8 <= fdstRec.length) {
                        int f0s = (int) u32(fdstRec, secStart);
                        int f0e = (int) u32(fdstRec, secStart + 4);
                        if (f0s >= 0 && f0e > f0s && f0e <= rawStream.length) {
                            htmlBytes = sliceBytes(rawStream, f0s, f0e);
                        }
                        for (int fi = 1; fi < numFlows; fi++) {
                            int fs = (int) u32(fdstRec, secStart + fi * 8);
                            int fe = (int) u32(fdstRec, secStart + fi * 8 + 4);
                            if (fs >= 0 && fe > fs && fe <= rawStream.length) {
                                byte[] fb = sliceBytes(rawStream, fs, fe);
                                String fpath = String.format(Locale.US, "mobi_flow_%04d.css", fi);
                                // Rewrite kindle:embed inside CSS too
                                String cssStr = rewriteKindleUrls(new String(fb, textCs));
                                flowBytesByPath.put(fpath, cssStr.getBytes(StandardCharsets.UTF_8));
                                if (cssStr.contains("{") && cssStr.contains(":") && !cssStr.toLowerCase(Locale.US).contains("<html")) {
                                    cssFlowPaths.add(fpath);
                                }
                            }
                        }
                    }
                }
            }
        }

        // Attempt KF8 SKEL + FRAG reconstruction first
        boolean builtFromSkel = false;
        if (isKf8 && active.skelIndex > 0 && active.fragIndex > 0) {
            builtFromSkel = tryBuildKf8SkelChapters(active, htmlBytes, textCs, cssFlowPaths);
        }

        if (!builtFromSkel) {
            String fullHtml = new String(htmlBytes, textCs);
            buildChaptersFromHtmlStream(fullHtml, cssFlowPaths);
        }

        // Parse NCX TOC if available
        boolean builtNcx = false;
        if (active.ncxIndex > 0) {
            int absNcx = resolveRecordIndex(active.baseRec, active.ncxIndex, "INDX");
            if (absNcx > 0 && absNcx < numRecords) {
                builtNcx = tryBuildNcxToc(absNcx, textCs);
            }
        }
        if (!builtNcx || toc.isEmpty()) {
            toc.clear();
            for (int i = 0; i < chapters.size(); i++) {
                toc.add(new TocData(chapters.get(i).title, i, 0));
            }
        }
    }

    private MobiHeaderInfo parseMobiHeader(int baseRec) throws IOException {
        MobiHeaderInfo h = new MobiHeaderInfo();
        h.baseRec = baseRec;
        byte[] rec = readRecord(baseRec);
        if (rec.length < 16) {
            throw new IOException("MOBI Record 0 過短");
        }
        h.compression = u16(rec, 0);
        h.textLength = (int) u32(rec, 4);
        h.textRecCount = u16(rec, 8);
        h.encryptionType = u16(rec, 12);

        if (rec.length >= 32 && startsWithAsciiOffset(rec, 16, "MOBI")) {
            h.headerLen = (int) u32(rec, 20);
            h.textEncoding = (int) u32(rec, 28);
            if (rec.length >= 40) h.formatVersion = (int) u32(rec, 36);

            Charset cs = (h.textEncoding == 1252)
                    ? safeCharset("windows-1252", StandardCharsets.UTF_8)
                    : StandardCharsets.UTF_8;

            if (rec.length >= 92) {
                int fnOff = (int) u32(rec, 84);
                int fnLen = (int) u32(rec, 88);
                if (fnOff > 0 && fnLen > 0 && fnOff + fnLen <= rec.length) {
                    h.title = new String(rec, fnOff, fnLen, cs).trim();
                }
            }
            if (rec.length >= 112) {
                long fii = u32(rec, 108);
                if (fii != 0xFFFFFFFFL && fii < numRecords) h.firstImageIndex = (int) fii;
            }
            if (rec.length >= 120) {
                long hi = u32(rec, 112);
                long hc = u32(rec, 116);
                if (hi != 0xFFFFFFFFL && hi < numRecords) {
                    h.huffRecIndex = (int) hi;
                    h.huffRecCount = (int) hc;
                }
            }
            if (rec.length >= 196 && h.formatVersion >= 8) {
                long fi = u32(rec, 192);
                if (fi != 0xFFFFFFFFL && fi < numRecords) h.fdstIndex = (int) fi;
            }
            if (rec.length >= 244 && h.headerLen >= 228) {
                h.extraDataFlags = u16(rec, 242);
            }
            if (rec.length >= 248 && h.headerLen >= 232) {
                long ni = u32(rec, 244);
                if (ni != 0xFFFFFFFFL && ni < numRecords) h.ncxIndex = (int) ni;
            }
            if (rec.length >= 256 && h.formatVersion >= 8 && h.headerLen >= 240) {
                long fri = u32(rec, 248);
                long ski = u32(rec, 252);
                if (fri != 0xFFFFFFFFL && fri < numRecords) h.fragIndex = (int) fri;
                if (ski != 0xFFFFFFFFL && ski < numRecords) h.skelIndex = (int) ski;
            }

            // Parse EXTH header
            if (rec.length >= 132) {
                long exthFlags = u32(rec, 128);
                int exthPos = 16 + h.headerLen;
                if ((exthFlags & 0x40L) != 0 && exthPos + 12 <= rec.length
                        && startsWithAsciiOffset(rec, exthPos, "EXTH")) {
                    int count = (int) u32(rec, exthPos + 8);
                    int p = exthPos + 12;
                    for (int i = 0; i < count && p + 8 <= rec.length; i++) {
                        int type = (int) u32(rec, p);
                        int len = (int) u32(rec, p + 4);
                        if (len < 8 || p + len > rec.length) break;
                        int dataOff = p + 8;
                        int dataLen = len - 8;
                        if (type == 100 && h.author.isEmpty()) {
                            h.author = new String(rec, dataOff, dataLen, cs).trim();
                        } else if (type == 503 && dataLen > 0) {
                            h.title = new String(rec, dataOff, dataLen, cs).trim();
                        } else if (type == 524 && h.language.isEmpty()) {
                            h.language = new String(rec, dataOff, dataLen, cs).trim();
                        } else if (type == 201 && dataLen == 4) {
                            long v = u32(rec, dataOff);
                            if (v != 0xFFFFFFFFL) h.coverOffset = (int) v;
                        } else if (type == 202 && dataLen == 4) {
                            long v = u32(rec, dataOff);
                            if (v != 0xFFFFFFFFL) h.thumbOffset = (int) v;
                        } else if (type == 121 && dataLen == 4) {
                            long v = u32(rec, dataOff);
                            if (v != 0xFFFFFFFFL && v < numRecords) h.kf8Boundary = (int) v;
                        } else if (type == 122 && dataLen > 0) {
                            String v = new String(rec, dataOff, dataLen, StandardCharsets.UTF_8).trim();
                            if ("true".equalsIgnoreCase(v)) h.fixedLayout = true;
                        } else if (type == 525 && dataLen > 0) {
                            String v = new String(rec, dataOff, dataLen, StandardCharsets.UTF_8).trim().toLowerCase(Locale.US);
                            if (v.contains("rl") || v.contains("rtl")) h.pageProgression = "rtl";
                            else if (v.contains("lr") || v.contains("ltr")) h.pageProgression = "ltr";
                        }
                        p += len;
                    }
                }
            }
        }
        return h;
    }

    private void indexImageRecords(int firstImgRec, int coverOffset, int thumbOffset) throws IOException {
        if (firstImgRec <= 0 || firstImgRec >= numRecords) return;
        int fallbackCoverRec = -1;
        for (int r = firstImgRec; r < numRecords; r++) {
            int recLen = recOffsets[r + 1] - recOffsets[r];
            if (recLen < 12) continue;
            byte[] head = readRecordPrefix(r, 16);
            String ext = detectImageExt(head);
            if (ext == null) continue;
            int idx1 = (r - firstImgRec) + 1;
            String path = String.format(Locale.US, "mobi_img_%04d.%s", idx1, ext);
            ImageEntry ie = new ImageEntry(path, r);
            imageBy1BasedIndex.put(idx1, ie);
            imageByPath.put(path, ie);
            if (fallbackCoverRec < 0 && recLen > 3000) {
                fallbackCoverRec = idx1;
            }
        }
        if (coverOffset >= 0) {
            ImageEntry ce = imageBy1BasedIndex.get(coverOffset + 1);
            if (ce != null) coverPath = ce.path;
        }
        if (coverPath == null && thumbOffset >= 0) {
            ImageEntry te = imageBy1BasedIndex.get(thumbOffset + 1);
            if (te != null) coverPath = te.path;
        }
        if (coverPath == null && fallbackCoverRec > 0) {
            ImageEntry fe = imageBy1BasedIndex.get(fallbackCoverRec);
            if (fe != null) coverPath = fe.path;
        }
    }

    private static String detectImageExt(byte[] b) {
        if (b == null || b.length < 8) return null;
        int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF, b2 = b[2] & 0xFF, b3 = b[3] & 0xFF;
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return "jpg";
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return "png";
        if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return "gif";
        if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46
                && b.length >= 12 && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "webp";
        if (b0 == 0x42 && b1 == 0x4D) return "bmp";
        return null;
    }

    private byte[] decompressAllText(MobiHeaderInfo h) throws IOException {
        HuffCdicDecoder huff = null;
        if (h.compression == 17480) {
            int absHuff = resolveRecordIndex(h.baseRec, h.huffRecIndex, "HUFF");
            if (absHuff < 0) throw new IOException("找不到 HUFF/CDIC 解壓表");
            huff = new HuffCdicDecoder(absHuff, Math.max(2, h.huffRecCount));
        }

        int est = Math.min(Math.max(h.textLength, 65536), 32 * 1024 * 1024);
        ByteArrayOutputStream out = new ByteArrayOutputStream(est);
        int maxRec = Math.min(h.textRecCount, numRecords - h.baseRec - 1);
        for (int i = 1; i <= maxRec; i++) {
            byte[] raw = readRecord(h.baseRec + i);
            int validLen = stripTrailingDataLength(raw, h.extraDataFlags);
            if (validLen <= 0) continue;
            if (h.compression == 1) {
                out.write(raw, 0, validLen);
            } else if (h.compression == 2) {
                decompressPalmDocLz77(raw, validLen, out);
            } else if (h.compression == 17480 && huff != null) {
                huff.unpack(raw, validLen, out);
            } else {
                throw new IOException("不支援的壓縮格式代碼：" + h.compression);
            }
        }
        return out.toByteArray();
    }

    private static int stripTrailingDataLength(byte[] rec, int extraFlags) {
        int end = rec.length;
        if (extraFlags == 0 || end == 0) return end;
        for (int bit = 15; bit >= 1; bit--) {
            if ((extraFlags & (1 << bit)) != 0) {
                int size = readBackwardVarInt(rec, end);
                if (size > 0 && size <= end) {
                    end -= size;
                }
            }
        }
        if ((extraFlags & 1) != 0 && end > 0) {
            int b = rec[end - 1] & 0xFF;
            int trim = (b & 0x03) + 1;
            if (trim <= end) end -= trim;
        }
        return Math.max(0, end);
    }

    private static int readBackwardVarInt(byte[] data, int end) {
        int val = 0;
        int shift = 0;
        int pos = end - 1;
        int limit = Math.max(0, end - 4);
        while (pos >= limit) {
            int b = data[pos] & 0xFF;
            val |= (b & 0x7F) << shift;
            shift += 7;
            if ((b & 0x80) != 0) break;
            pos--;
        }
        return val;
    }

    private static void decompressPalmDocLz77(byte[] src, int len, ByteArrayOutputStream out) {
        ByteArrayOutputStream recOut = new ByteArrayOutputStream(4096);
        int i = 0;
        while (i < len) {
            int b = src[i++] & 0xFF;
            if (b == 0 || (b >= 0x09 && b <= 0x7F)) {
                recOut.write(b);
            } else if (b >= 0x01 && b <= 0x08) {
                int cnt = Math.min(b, len - i);
                recOut.write(src, i, cnt);
                i += cnt;
            } else if (b >= 0x80 && b <= 0xBF) {
                if (i >= len) break;
                int b2 = src[i++] & 0xFF;
                int pair = ((b << 8) | b2) & 0x3FFF;
                int dist = pair >> 3;
                int clen = (pair & 0x07) + 3;
                byte[] cur = recOut.toByteArray();
                int curLen = cur.length;
                if (dist > 0 && dist <= curLen) {
                    // Handle overlapping copies byte by byte
                    byte[] tmp = new byte[clen];
                    for (int k = 0; k < clen; k++) {
                        int srcPos = curLen - dist + k;
                        tmp[k] = (srcPos < curLen) ? cur[srcPos] : tmp[srcPos - curLen];
                    }
                    recOut.write(tmp, 0, clen);
                }
            } else {
                recOut.write(' ');
                recOut.write(b ^ 0x80);
            }
        }
        byte[] finished = recOut.toByteArray();
        out.write(finished, 0, finished.length);
    }

    private class HuffCdicDecoder {
        private final long[] dict1 = new long[256];
        private final long[] mincode = new long[33];
        private final long[] maxcode = new long[33];
        private final List<byte[]> cdics = new ArrayList<>();
        private final int cdicBits;
        private final int totalPhrases;

        HuffCdicDecoder(int huffRecIdx, int huffCount) throws IOException {
            byte[] huff = readRecord(huffRecIdx);
            if (huff.length < 24 || !startsWithAscii(huff, "HUFF")) {
                throw new IOException("無效的 HUFF 記錄");
            }
            int off1 = (int) u32(huff, 16);
            int off2 = (int) u32(huff, 20);
            for (int i = 0; i < 256; i++) {
                dict1[i] = u32le(huff, off1 + i * 4);
            }
            mincode[0] = 0;
            maxcode[0] = 0;
            for (int cl = 1; cl <= 32; cl++) {
                long mn = u32le(huff, off2 + (cl - 1) * 8);
                long mx = u32le(huff, off2 + (cl - 1) * 8 + 4);
                mincode[cl] = mn << (32 - cl);
                maxcode[cl] = ((mx + 1L) << (32 - cl)) - 1L;
            }

            int bits = 0;
            int phrases = 0;
            for (int c = 1; c < huffCount && huffRecIdx + c < numRecords; c++) {
                byte[] cd = readRecord(huffRecIdx + c);
                if (cd.length < 16 || !startsWithAscii(cd, "CDIC")) break;
                if (c == 1) {
                    phrases = (int) u32(cd, 8);
                    bits = (int) u32(cd, 12);
                }
                cdics.add(cd);
            }
            this.cdicBits = bits;
            this.totalPhrases = phrases;
        }

        void unpack(byte[] data, int len, ByteArrayOutputStream out) throws IOException {
            unpackSlice(data, 0, len, out, 0);
        }

        private void unpackSlice(byte[] data, int off, int len, ByteArrayOutputStream out, int depth) throws IOException {
            if (depth > 32 || len <= 0) return;
            int bitsLeft = len * 8;
            int pos = 0;
            long x = read64bePadded(data, off, len, 0);
            int n = 32;

            while (true) {
                if (n <= 0) {
                    pos += 4;
                    x = read64bePadded(data, off, len, pos);
                    n += 32;
                }
                long code = (x >>> n) & 0xFFFFFFFFL;
                long t1 = dict1[(int) (code >>> 24)];
                int codelen = (int) (t1 & 0x1FL);
                long maxc = (((t1 >>> 8) + 1L) << (32 - codelen)) - 1L;

                if ((t1 & 0x80L) == 0) {
                    while (code < mincode[codelen] && codelen < 32) {
                        codelen++;
                    }
                    maxc = maxcode[codelen];
                }
                n -= codelen;
                bitsLeft -= codelen;
                if (bitsLeft < 0) break;

                int r = (int) ((maxc - code) >>> (32 - codelen));
                int cdicIdx = (cdicBits > 0) ? (r >>> cdicBits) : 0;
                if (cdicIdx < 0 || cdicIdx >= cdics.size()) break;
                byte[] cd = cdics.get(cdicIdx);
                int idxInCdic = (cdicBits > 0) ? (r & ((1 << cdicBits) - 1)) : r;
                int ptrPos = 16 + idxInCdic * 2;
                if (ptrPos + 2 > cd.length) break;
                int entryOff = 16 + u16(cd, ptrPos);
                if (entryOff + 2 > cd.length) break;
                int blen = u16(cd, entryOff);
                int slen = blen & 0x7FFF;
                if (entryOff + 2 + slen > cd.length) slen = cd.length - (entryOff + 2);
                if ((blen & 0x8000) != 0) {
                    out.write(cd, entryOff + 2, slen);
                } else {
                    unpackSlice(cd, entryOff + 2, slen, out, depth + 1);
                }
            }
        }
    }

    private static long read64bePadded(byte[] data, int baseOff, int len, int relPos) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v <<= 8;
            int idx = relPos + i;
            if (idx >= 0 && idx < len) {
                v |= (data[baseOff + idx] & 0xFFL);
            }
        }
        return v;
    }

    private boolean tryBuildKf8SkelChapters(MobiHeaderInfo h, byte[] flow0, Charset cs, List<String> cssFlows) {
        try {
            int absSkel = resolveRecordIndex(h.baseRec, h.skelIndex, "INDX");
            int absFrag = resolveRecordIndex(h.baseRec, h.fragIndex, "INDX");
            if (absSkel < 0 || absFrag < 0) return false;
            IndxTable skelTbl = readIndxTable(absSkel, cs);
            IndxTable fragTbl = readIndxTable(absFrag, cs);
            if (skelTbl.entries.isEmpty()) return false;

            // Group fragments by skeleton file number
            // In KF8 FRAG INDX:
            //   label = absolute insert position in flow0 (inside skeleton)
            //   tag 3 = skeleton file number (0-based)
            //   tag 6 = [relOffsetFromEndOfSkel, fragLength]
            Map<Integer, List<int[]>> fragsBySkel = new HashMap<>();
            for (int fi = 0; fi < fragTbl.entries.size(); fi++) {
                IndxEntry fe = fragTbl.entries.get(fi);
                int insertPos = parseIntSafe(fe.label, -1);
                int skelNum = fe.firstTag(3, -1);
                List<Integer> t6 = fe.tags.get(6);
                int fragRelOff = (t6 != null && t6.size() >= 1) ? t6.get(0) : -1;
                int fragLen = (t6 != null && t6.size() >= 2) ? t6.get(1) : -1;
                if (skelNum >= 0 && fragRelOff >= 0 && fragLen > 0) {
                    List<int[]> list = fragsBySkel.get(skelNum);
                    if (list == null) {
                        list = new ArrayList<>();
                        fragsBySkel.put(skelNum, list);
                    }
                    list.add(new int[]{insertPos, fragRelOff, fragLen, fi});
                }
            }

            List<ChapterData> built = new ArrayList<>();
            Map<Integer, int[]> fragLocByFid = new HashMap<>(); // fid -> {chapIdx, absFragStart, absFragLen}
            spineIndexByFid.clear();
            for (int si = 0; si < skelTbl.entries.size(); si++) {
                IndxEntry se = skelTbl.entries.get(si);
                List<Integer> t6 = se.tags.get(6);
                if (t6 == null || t6.size() < 2) continue;
                int sOff = t6.get(0);
                int sLen = t6.get(1);
                if (sOff < 0 || sLen <= 0 || sOff + sLen > flow0.length) continue;

                byte[] skelBytes = sliceBytes(flow0, sOff, sOff + sLen);
                int fragBase = sOff + sLen;
                List<int[]> flist = fragsBySkel.get(si);
                byte[] assembled;
                if (flist != null && !flist.isEmpty()) {
                    Collections.sort(flist, new Comparator<int[]>() {
                        @Override public int compare(int[] a, int[] b) {
                            int c = Integer.compare(a[0], b[0]);
                            return (c != 0) ? c : Integer.compare(a[3], b[3]);
                        }
                    });
                    ByteArrayOutputStream baos = new ByteArrayOutputStream(sLen + 4096);
                    int cursor = 0;
                    for (int[] fr : flist) {
                        int insRel = fr[0] - sOff;
                        if (insRel < 0) insRel = 0;
                        if (insRel > skelBytes.length) insRel = skelBytes.length;
                        if (insRel > cursor) {
                            baos.write(skelBytes, cursor, insRel - cursor);
                            cursor = insRel;
                        }
                        int absFragStart = fragBase + fr[1];
                        int absFragLen = fr[2];
                        if (absFragStart >= 0 && absFragStart + absFragLen <= flow0.length) {
                            baos.write(flow0, absFragStart, absFragLen);
                        }
                    }
                    if (cursor < skelBytes.length) {
                        baos.write(skelBytes, cursor, skelBytes.length - cursor);
                    }
                    assembled = baos.toByteArray();
                } else {
                    assembled = skelBytes;
                }

                String html = rewriteKindleUrls(new String(assembled, cs));
                html = ensureValidHtmlDoc(html, cssFlows);
                String plain = stripHtmlToPlain(html);
                boolean hasImg = html.toLowerCase(Locale.US).contains("<img") || html.toLowerCase(Locale.US).contains("<svg");
                if (plain.isEmpty() && !hasImg) continue;

                int idx = built.size();
                if (flist != null) {
                    for (int[] fr : flist) {
                        spineIndexByFid.put(fr[3], idx);
                        int absFragStart = fragBase + fr[1];
                        int absFragLen = fr[2];
                        if (absFragStart >= 0 && absFragStart + absFragLen <= flow0.length) {
                            fragLocByFid.put(fr[3], new int[]{idx, absFragStart, absFragLen});
                        }
                    }
                }
                String chPath = String.format(Locale.US, "mobi_chap_%04d.xhtml", idx);
                String chTitle = extractChapterTitle(html, plain, idx);
                ChapterData cd = new ChapterData(chPath, chTitle, html, sOff);
                built.add(cd);
            }

            if (built.isEmpty()) return false;

            // Second pass: resolve KF8 internal links (kindle:pos:fid:XXXX:off:YYYY -> mobi_chap_NNNN.xhtml#id)
            chapters.clear();
            chapterByPath.clear();
            for (ChapterData cd : built) {
                String resolvedHtml = resolveKf8PosLinks(cd.html, flow0, fragLocByFid, cs);
                ChapterData finalCd = (resolvedHtml == cd.html)
                        ? cd
                        : new ChapterData(cd.path, cd.title, resolvedHtml, cd.rawStartOffset);
                chapters.add(finalCd);
                chapterByPath.put(finalCd.path, finalCd);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void buildChaptersFromHtmlStream(String rawHtml, List<String> cssFlows) {
        String cleaned = rewriteKindleUrls(rawHtml);

        // Preserve any inline <style> blocks from original <head>
        StringBuilder inlineStyles = new StringBuilder();
        Matcher sm = RE_STYLE_TAG.matcher(cleaned);
        while (sm.find()) {
            inlineStyles.append(sm.group()).append('\n');
        }
        StringBuilder cssLinks = new StringBuilder();
        for (String cp : cssFlows) {
            cssLinks.append("<link rel=\"stylesheet\" type=\"text/css\" href=\"").append(cp).append("\"/>");
        }

        // Extract inner body if single HTML document
        String bodyContent = cleaned;
        Matcher bm = RE_BODY_INNER.matcher(cleaned);
        if (bm.find()) {
            bodyContent = bm.group(1);
        }

        // Split on <mbp:pagebreak/> or explicit page-break divs
        List<String> rawChunks = new ArrayList<>();
        List<Integer> rawOffsets = new ArrayList<>();
        Matcher pb = RE_PAGEBREAK.matcher(bodyContent);
        int lastPos = 0;
        while (pb.find()) {
            String part = bodyContent.substring(lastPos, pb.start());
            if (!part.trim().isEmpty()) {
                rawChunks.add(part);
                rawOffsets.add(lastPos);
            }
            lastPos = pb.end();
        }
        if (lastPos < bodyContent.length()) {
            String tail = bodyContent.substring(lastPos);
            if (!tail.trim().isEmpty()) {
                rawChunks.add(tail);
                rawOffsets.add(lastPos);
            }
        }
        if (rawChunks.isEmpty()) {
            rawChunks.add(bodyContent);
            rawOffsets.add(0);
        }

        // Split oversized chunks (> 24000 chars) safely at </p> or </div> boundaries for smooth E-Ink layout
        final int MAX_HTML_CHUNK = 24000;
        chapters.clear();
        chapterByPath.clear();

        for (int ci = 0; ci < rawChunks.size(); ci++) {
            String chunk = rawChunks.get(ci);
            int baseOff = rawOffsets.get(ci);
            if (chunk.length() <= MAX_HTML_CHUNK) {
                addHtmlChapter(chunk, baseOff, cssLinks.toString(), inlineStyles.toString());
            } else {
                int pos = 0;
                while (pos < chunk.length()) {
                    int target = Math.min(chunk.length(), pos + MAX_HTML_CHUNK);
                    if (target < chunk.length()) {
                        int cut = findSafeHtmlCut(chunk, pos, target);
                        if (cut > pos + 2000) target = cut;
                    }
                    addHtmlChapter(chunk.substring(pos, target), baseOff + pos, cssLinks.toString(), inlineStyles.toString());
                    pos = target;
                }
            }
        }

        if (chapters.isEmpty()) {
            String fallback = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body><p>（本章無內容）</p></body></html>";
            ChapterData cd = new ChapterData("mobi_chap_0000.xhtml", title, fallback, 0);
            chapters.add(cd);
            chapterByPath.put(cd.path, cd);
        } else {
            // Resolve MOBI6 <a filepos="NNNN"> internal links to chapter paths
            int bodyStartOff = 0;
            Matcher bm2 = RE_BODY_INNER.matcher(cleaned);
            if (bm2.find()) bodyStartOff = bm2.start(1);
            for (int i = 0; i < chapters.size(); i++) {
                ChapterData cd = chapters.get(i);
                String resolved = resolveMobiFileposLinks(cd.html, bodyStartOff);
                if (resolved != cd.html) {
                    ChapterData upd = new ChapterData(cd.path, cd.title, resolved, cd.rawStartOffset);
                    chapters.set(i, upd);
                    chapterByPath.put(upd.path, upd);
                }
            }
        }
    }

    private String resolveKf8PosLinks(String html, byte[] flow0, Map<Integer, int[]> fragLocByFid, Charset cs) {
        if (html == null || !html.contains("kindle:pos:")) return html;
        Matcher pm = RE_KINDLE_POS.matcher(html);
        if (!pm.find()) return html;
        StringBuffer sb = new StringBuffer(html.length());
        pm.reset();
        while (pm.find()) {
            int fid = parseBase32(pm.group(1));
            int relOff = parseBase32(pm.group(2));
            int[] loc = fragLocByFid.get(fid);
            if (loc != null) {
                int targetChapIdx = loc[0];
                int fragStart = loc[1];
                int fragEnd = fragStart + loc[2];
                int absTarget = Math.min(fragEnd, fragStart + Math.max(0, relOff));
                String anchor = extractAnchorIdNearOffset(flow0, absTarget, fragStart, fragEnd, cs);
                String targetPath = String.format(Locale.US, "mobi_chap_%04d.xhtml", targetChapIdx);
                String rep = (anchor != null && !anchor.isEmpty()) ? (targetPath + "#" + anchor) : targetPath;
                pm.appendReplacement(sb, Matcher.quoteReplacement(rep));
            } else {
                pm.appendReplacement(sb, Matcher.quoteReplacement(pm.group(0)));
            }
        }
        pm.appendTail(sb);
        return sb.toString();
    }

    private static String extractAnchorIdNearOffset(byte[] flow0, int targetOff, int minOff, int maxOff, Charset cs) {
        if (targetOff < minOff || targetOff > maxOff || flow0.length == 0) return null;
        int winStart = Math.max(minOff, targetOff - 220);
        int winEnd = Math.min(maxOff, targetOff + 260);
        // Align UTF-8 leading byte if needed
        while (winStart < targetOff && (flow0[winStart] & 0xC0) == 0x80) winStart++;
        String before = new String(flow0, winStart, Math.max(0, targetOff - winStart), cs);
        String after = new String(flow0, targetOff, Math.max(0, winEnd - targetOff), cs);

        // 1. Check the tag starting at or right after targetOff
        int firstLt = after.indexOf('<');
        if (firstLt >= 0 && firstLt <= 8) {
            int closeGt = after.indexOf('>', firstLt);
            if (closeGt > firstLt) {
                String tag = after.substring(firstLt, closeGt + 1);
                String id = matchFirstGroup(RE_ATTR_ID, tag);
                if (id != null) return id;
            }
        }

        // 2. If targetOff is right inside an opening tag (e.g. '<li id="fn1">' or '<a id="fnref1">')
        int lastLt = before.lastIndexOf('<');
        int lastGt = before.lastIndexOf('>');
        if (lastLt > lastGt) {
            int closeGt = after.indexOf('>');
            String tag = before.substring(lastLt) + (closeGt >= 0 ? after.substring(0, closeGt + 1) : "");
            String id = matchFirstGroup(RE_ATTR_ID, tag);
            if (id != null) return id;
            String aid = matchFirstGroup(RE_ATTR_AID, tag);
            if (aid != null) return aid;
        }

        // 3. Check the immediately preceding opening tag (e.g. <li id="fn1"><p>...)
        if (lastLt >= 0) {
            String prevSeg = before.substring(Math.max(0, before.length() - 180));
            Matcher im = RE_ATTR_ID.matcher(prevSeg);
            String lastId = null;
            while (im.find()) lastId = im.group(1);
            if (lastId != null) return lastId;
        }

        // 4. Fallback: check `aid` on the tag starting at targetOff
        if (firstLt >= 0 && firstLt <= 8) {
            int closeGt = after.indexOf('>', firstLt);
            if (closeGt > firstLt) {
                String tag = after.substring(firstLt, closeGt + 1);
                String aid = matchFirstGroup(RE_ATTR_AID, tag);
                if (aid != null) return aid;
            }
        }
        return null;
    }

    private static String matchFirstGroup(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1).trim() : null;
    }

    private String resolveMobiFileposLinks(String html, int bodyStartOff) {
        if (html == null || !html.toLowerCase(Locale.US).contains("filepos")) return html;
        Matcher fm = RE_A_FILEPOS.matcher(html);
        if (!fm.find()) return html;
        StringBuffer sb = new StringBuffer(html.length());
        fm.reset();
        while (fm.find()) {
            String before = fm.group(1);
            int fpos = parseIntSafe(fm.group(2), -1);
            String after = fm.group(3);
            if (fpos >= 0) {
                int spIdx = findClosestSpineByRawOffset(Math.max(0, fpos - bodyStartOff));
                if (spIdx >= 0 && spIdx < chapters.size()) {
                    String rep = "<a" + before + " href=\"" + chapters.get(spIdx).path + "\"" + after + ">";
                    fm.appendReplacement(sb, Matcher.quoteReplacement(rep));
                    continue;
                }
            }
            fm.appendReplacement(sb, Matcher.quoteReplacement(fm.group(0)));
        }
        fm.appendTail(sb);
        return sb.toString();
    }

    private void addHtmlChapter(String bodyFrag, int rawOff, String cssLinks, String inlineStyles) {
        String plain = stripHtmlToPlain(bodyFrag);
        boolean hasImg = bodyFrag.toLowerCase(Locale.US).contains("<img") || bodyFrag.toLowerCase(Locale.US).contains("<svg");
        if (plain.isEmpty() && !hasImg) return;

        int idx = chapters.size();
        String chPath = String.format(Locale.US, "mobi_chap_%04d.xhtml", idx);
        String chTitle = extractChapterTitle(bodyFrag, plain, idx);
        String fullDoc = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + cssLinks + inlineStyles
                + "</head><body>" + bodyFrag + "</body></html>";
        ChapterData cd = new ChapterData(chPath, chTitle, fullDoc, rawOff);
        chapters.add(cd);
        chapterByPath.put(chPath, cd);
    }

    private static int findSafeHtmlCut(String html, int start, int target) {
        String lower = html.toLowerCase(Locale.US);
        int pEnd = lower.lastIndexOf("</p>", target);
        if (pEnd > start + 2000) return pEnd + 4;
        int dEnd = lower.lastIndexOf("</div>", target);
        if (dEnd > start + 2000) return dEnd + 6;
        int brEnd = lower.lastIndexOf("<br", target);
        if (brEnd > start + 2000) return brEnd;
        return target;
    }

    private String ensureValidHtmlDoc(String html, List<String> cssFlows) {
        String lower = html.toLowerCase(Locale.US);
        if (lower.contains("<html") && lower.contains("<body")) {
            return html;
        }
        StringBuilder sb = new StringBuilder(html.length() + 256);
        sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">");
        for (String cp : cssFlows) {
            sb.append("<link rel=\"stylesheet\" type=\"text/css\" href=\"").append(cp).append("\"/>");
        }
        sb.append("</head><body>").append(html).append("</body></html>");
        return sb.toString();
    }

    private String rewriteKindleUrls(String html) {
        if (html == null || html.isEmpty()) return "";

        // 1. KF8 kindle:embed:XXXX (base-32 1-based image index)
        Matcher em = RE_KINDLE_EMBED.matcher(html);
        if (em.find()) {
            StringBuffer sb = new StringBuffer(html.length());
            em.reset();
            while (em.find()) {
                int idx = parseBase32(em.group(1));
                ImageEntry ie = imageBy1BasedIndex.get(idx);
                String rep = (ie != null) ? ie.path : em.group(0);
                em.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            em.appendTail(sb);
            html = sb.toString();
        }

        // 2. KF8 kindle:flow:XXXX (base-32 CSS flow index)
        Matcher fm = RE_KINDLE_FLOW.matcher(html);
        if (fm.find()) {
            StringBuffer sb = new StringBuffer(html.length());
            fm.reset();
            while (fm.find()) {
                int idx = parseBase32(fm.group(1));
                String rep = String.format(Locale.US, "mobi_flow_%04d.css", idx);
                fm.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            fm.appendTail(sb);
            html = sb.toString();
        }

        // 3. MOBI6 <img recindex="00001">
        Matcher rm = RE_IMG_RECINDEX.matcher(html);
        if (rm.find()) {
            StringBuffer sb = new StringBuffer(html.length());
            rm.reset();
            while (rm.find()) {
                String before = rm.group(1);
                int idx = parseIntSafe(rm.group(2), -1);
                String after = rm.group(3);
                ImageEntry ie = imageBy1BasedIndex.get(idx);
                if (ie != null) {
                    String rep = "<img" + before + " src=\"" + ie.path + "\"" + after + ">";
                    rm.appendReplacement(sb, Matcher.quoteReplacement(rep));
                } else {
                    rm.appendReplacement(sb, Matcher.quoteReplacement(rm.group(0)));
                }
            }
            rm.appendTail(sb);
            html = sb.toString();
        }

        return html;
    }

    private boolean tryBuildNcxToc(int absNcxRec, Charset cs) {
        try {
            IndxTable ncx = readIndxTable(absNcxRec, cs);
            if (ncx.entries.isEmpty()) return false;
            toc.clear();
            for (IndxEntry e : ncx.entries) {
                int labelOff = e.firstTag(3, -1);
                String lbl = (labelOff >= 0) ? ncx.cncxStrings.get(labelOff) : null;
                if (lbl == null || lbl.trim().isEmpty()) continue;
                lbl = lbl.trim();
                int depth = Math.max(0, Math.min(3, e.firstTag(4, 0)));
                int spIdx = -1;
                List<Integer> t6 = e.tags.get(6);
                if (t6 != null && !t6.isEmpty()) {
                    Integer mapped = spineIndexByFid.get(t6.get(0));
                    if (mapped != null) spIdx = mapped;
                }
                if (spIdx < 0) {
                    int posOff = e.firstTag(1, -1);
                    spIdx = findClosestSpineByRawOffset(posOff);
                }
                if (spIdx >= 0) {
                    toc.add(new TocData(lbl, spIdx, depth));
                }
            }
            return !toc.isEmpty();
        } catch (Exception ignored) {
            return false;
        }
    }

    private int findClosestSpineByRawOffset(int rawOff) {
        if (chapters.isEmpty()) return -1;
        if (rawOff < 0) return 0;
        int best = 0;
        for (int i = 0; i < chapters.size(); i++) {
            if (chapters.get(i).rawStartOffset <= rawOff) {
                best = i;
            } else {
                break;
            }
        }
        return best;
    }

    private IndxTable readIndxTable(int headerRecIdx, Charset cs) throws IOException {
        IndxTable tbl = new IndxTable();
        byte[] hdr = readRecord(headerRecIdx);
        if (hdr.length < 56 || !startsWithAscii(hdr, "INDX")) return tbl;

        int indxCount = (int) u32(hdr, 24);
        int cncxCount = (int) u32(hdr, 52);
        int tagxOff = (int) u32(hdr, 180);

        // Parse TAGX definition table
        List<int[]> tagxDefs = new ArrayList<>(); // {tagId, numValues, bitMask, isEnd}
        int controlByteCount = 0;
        if (hdr.length >= 184 && tagxOff > 0 && tagxOff + 12 <= hdr.length
                && startsWithAsciiOffset(hdr, tagxOff, "TAGX")) {
            int tagxLen = (int) u32(hdr, tagxOff + 4);
            controlByteCount = (int) u32(hdr, tagxOff + 8);
            int p = tagxOff + 12;
            int end = Math.min(hdr.length, tagxOff + tagxLen);
            while (p + 4 <= end) {
                int tid = hdr[p] & 0xFF;
                int nval = hdr[p + 1] & 0xFF;
                int mask = hdr[p + 2] & 0xFF;
                int eof = hdr[p + 3] & 0xFF;
                tagxDefs.add(new int[]{tid, nval, mask, eof});
                p += 4;
            }
        }

        // Parse CNCX string records (located right after indxCount INDX records)
        int cncxStartRec = headerRecIdx + 1 + indxCount;
        int cncxBaseOffset = 0;
        for (int c = 0; c < cncxCount && cncxStartRec + c < numRecords; c++) {
            byte[] cre = readRecord(cncxStartRec + c);
            int p = 0;
            while (p < cre.length) {
                int[] v = readForwardVarInt(cre, p);
                int slen = v[0];
                int nextP = v[1];
                if (slen <= 0 || nextP + slen > cre.length) break;
                String s = new String(cre, nextP, slen, cs);
                tbl.cncxStrings.put(cncxBaseOffset + p, s);
                p = nextP + slen;
            }
            cncxBaseOffset += 0x10000;
        }

        // Parse secondary INDX entry records
        for (int ri = 1; ri <= indxCount && headerRecIdx + ri < numRecords; ri++) {
            byte[] rec = readRecord(headerRecIdx + ri);
            if (rec.length < 28 || !startsWithAscii(rec, "INDX")) continue;
            int idxtOff = (int) u32(rec, 20);
            int entryCount = (int) u32(rec, 24);
            if (idxtOff <= 0 || idxtOff + 4 + entryCount * 2 > rec.length) continue;

            for (int ei = 0; ei < entryCount; ei++) {
                int pos = u16(rec, idxtOff + 4 + ei * 2);
                int nextPos = (ei + 1 < entryCount) ? u16(rec, idxtOff + 4 + (ei + 1) * 2) : idxtOff;
                if (pos >= rec.length || pos >= nextPos) continue;
                int labelLen = rec[pos] & 0xFF;
                pos++;
                if (pos + labelLen > nextPos) continue;
                String lbl = new String(rec, pos, labelLen, StandardCharsets.UTF_8);
                pos += labelLen;

                IndxEntry entry = new IndxEntry(lbl);
                if (controlByteCount > 0 && pos + controlByteCount <= nextPos) {
                    int ctrlStart = pos;
                    int valPos = pos + controlByteCount;
                    int ctrlIdx = 0;
                    for (int[] td : tagxDefs) {
                        if (td[3] == 1) {
                            ctrlIdx++;
                            continue;
                        }
                        if (ctrlIdx >= controlByteCount) break;
                        int cb = rec[ctrlStart + ctrlIdx] & 0xFF;
                        int masked = cb & td[2];
                        if (masked == 0) continue;

                        int bitShift = 0;
                        int mTmp = td[2];
                        while (mTmp != 0 && (mTmp & 1) == 0) {
                            mTmp >>>= 1;
                            bitShift++;
                        }
                        int valCount;
                        if (masked == td[2]) {
                            // Count of values stored as varint in data stream
                            if ((td[2] & (td[2] - 1)) != 0) {
                                int[] vc = readForwardVarInt(rec, valPos);
                                valCount = vc[0];
                                valPos = vc[1];
                                // For multi-value tags, valCount is byte count or value count
                                List<Integer> vals = new ArrayList<>();
                                int targetEnd = Math.min(nextPos, valPos + valCount);
                                while (valPos < targetEnd) {
                                    int[] vv = readForwardVarInt(rec, valPos);
                                    vals.add(vv[0]);
                                    if (vv[1] <= valPos) break;
                                    valPos = vv[1];
                                }
                                entry.tags.put(td[0], vals);
                                continue;
                            } else {
                                valCount = 1;
                            }
                        } else {
                            valCount = masked >>> bitShift;
                        }

                        List<Integer> vals = new ArrayList<>();
                        int totalReads = valCount * Math.max(1, td[1]);
                        for (int k = 0; k < totalReads && valPos < nextPos; k++) {
                            int[] vv = readForwardVarInt(rec, valPos);
                            vals.add(vv[0]);
                            if (vv[1] <= valPos) break;
                            valPos = vv[1];
                        }
                        if (!vals.isEmpty()) {
                            entry.tags.put(td[0], vals);
                        }
                    }
                }
                tbl.entries.add(entry);
            }
        }
        return tbl;
    }

    private static int[] readForwardVarInt(byte[] buf, int pos) {
        int val = 0;
        int p = pos;
        int limit = Math.min(buf.length, pos + 5);
        while (p < limit) {
            int b = buf[p++] & 0xFF;
            val = (val << 7) | (b & 0x7F);
            if ((b & 0x80) != 0) break;
        }
        return new int[]{val, p};
    }

    private int resolveRecordIndex(int baseRec, int rawIdx, String expectedMagic) throws IOException {
        if (rawIdx < 0) return -1;
        // Try relative to baseRec first (Combo KF8)
        int rel = baseRec + rawIdx;
        if (rel >= 0 && rel < numRecords) {
            byte[] pfx = readRecordPrefix(rel, expectedMagic.length());
            if (startsWithAscii(pfx, expectedMagic)) return rel;
        }
        // Fallback: try absolute index
        if (rawIdx < numRecords) {
            byte[] pfx = readRecordPrefix(rawIdx, expectedMagic.length());
            if (startsWithAscii(pfx, expectedMagic)) return rawIdx;
        }
        return -1;
    }

    private String extractChapterTitle(String html, String plain, int idx) {
        Matcher hm = RE_HEADING.matcher(html);
        if (hm.find()) {
            String h = stripHtmlToPlain(hm.group(1)).trim();
            if (!h.isEmpty() && h.length() <= 50) return h;
        }
        Matcher tm = RE_TITLE_TAG.matcher(html);
        if (tm.find()) {
            String t = stripHtmlToPlain(tm.group(1)).trim();
            if (!t.isEmpty() && t.length() <= 50 && !"unknown".equalsIgnoreCase(t) && !"untitled".equalsIgnoreCase(t)) {
                return t;
            }
        }
        if (plain != null && !plain.isEmpty()) {
            String first = plain.length() > 30 ? plain.substring(0, 30) : plain;
            int cut = first.indexOf('。');
            if (cut >= 2 && cut <= 24) first = first.substring(0, cut);
            if (first.startsWith("第") && first.length() <= 28) return first.trim();
        }
        return "第 " + (idx + 1) + " 節";
    }

    private byte[] readRecord(int idx) throws IOException {
        if (idx < 0 || idx >= numRecords) return new byte[0];
        int start = recOffsets[idx];
        int end = recOffsets[idx + 1];
        int len = Math.max(0, end - start);
        if (len == 0) return new byte[0];
        byte[] buf = new byte[len];
        raf.seek(start);
        raf.readFully(buf);
        return buf;
    }

    private byte[] readRecordPrefix(int idx, int maxLen) throws IOException {
        if (idx < 0 || idx >= numRecords) return new byte[0];
        int start = recOffsets[idx];
        int end = recOffsets[idx + 1];
        int len = Math.min(maxLen, Math.max(0, end - start));
        if (len == 0) return new byte[0];
        byte[] buf = new byte[len];
        raf.seek(start);
        raf.readFully(buf);
        return buf;
    }

    private static byte[] sliceBytes(byte[] src, int start, int end) {
        int len = Math.max(0, end - start);
        byte[] dst = new byte[len];
        System.arraycopy(src, start, dst, 0, len);
        return dst;
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static long u32(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 24)
                | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8)
                | (b[off + 3] & 0xFFL);
    }

    private static long u32le(byte[] b, int off) {
        return (b[off] & 0xFFL)
                | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    private static boolean startsWithAscii(byte[] b, String s) {
        return startsWithAsciiOffset(b, 0, s);
    }

    private static boolean startsWithAsciiOffset(byte[] b, int off, String s) {
        if (b == null || off + s.length() > b.length) return false;
        for (int i = 0; i < s.length(); i++) {
            if ((b[off + i] & 0xFF) != s.charAt(i)) return false;
        }
        return true;
    }

    private static String readNullTerminated(byte[] b, int off, int maxLen, Charset cs) {
        int len = 0;
        while (len < maxLen && off + len < b.length && b[off + len] != 0) len++;
        return new String(b, off, len, cs);
    }

    private static int parseBase32(String s) {
        if (s == null) return -1;
        int val = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int d;
            if (c >= '0' && c <= '9') d = c - '0';
            else if (c >= 'A' && c <= 'V') d = 10 + (c - 'A');
            else if (c >= 'a' && c <= 'v') d = 10 + (c - 'a');
            else return -1;
            val = (val << 5) | d;
        }
        return val;
    }

    private static int parseIntSafe(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static Charset safeCharset(String name, Charset fallback) {
        try {
            return Charset.forName(name);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return (dot > 0) ? name.substring(0, dot) : name;
    }

    private static String stripHtmlToPlain(String html) {
        if (html == null) return "";
        String s = html.replaceAll("(?is)<(head|style|script)[^>]*>.*?</\\1>", " ");
        s = s.replaceAll("(?s)<[^>]+>", " ");
        s = s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'");
        return s.replaceAll("\\s+", " ").trim();
    }
}
