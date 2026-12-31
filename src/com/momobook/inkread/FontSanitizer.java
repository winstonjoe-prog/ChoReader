package com.momobook.inkread;

import android.content.Context;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Inspects custom TTF/OTF fonts for broken OpenType vertical metrics (vhea/vmtx)
 * where community-merged CJK fonts leave thousands of glyphs with advanceHeight == 0,
 * causing overlapping characters in CSS writing-mode: vertical-rl.
 *
 * If corrupted vmtx is detected, builds a cached, spec-compliant copy with vhea/vmtx
 * stripped so Chromium/HarfBuzz cleanly synthesizes 1.0em vertical advances.
 * Never modifies the user's original font file.
 */
public final class FontSanitizer {

    private static class TableRec {
        final String tag;
        final int tagInt;
        int checkSum;
        final long origOffset;
        final long length;
        long newOffset;

        TableRec(String tag, int tagInt, int checkSum, long origOffset, long length) {
            this.tag = tag;
            this.tagInt = tagInt;
            this.checkSum = checkSum;
            this.origOffset = origOffset;
            this.length = length;
        }
    }

    private FontSanitizer() {}

    public static File getUsableFontFile(Context ctx, File srcFont) {
        if (srcFont == null || !srcFont.isFile()) return srcFont;
        try {
            File cacheDir = new File(ctx.getCacheDir(), "fixed_fonts");
            String cacheKey = md5(srcFont.getAbsolutePath() + "|" + srcFont.length() + "|" + srcFont.lastModified());
            File cachedFixed = new File(cacheDir, cacheKey + ".ttf");
            if (cachedFixed.exists() && cachedFixed.length() > 1024) {
                return cachedFixed;
            }
            if (!hasBrokenVmtx(srcFont)) {
                return srcFont;
            }
            if (!cacheDir.exists()) cacheDir.mkdirs();
            File tmp = new File(cacheDir, cacheKey + ".tmp");
            if (stripVerticalMetricsTables(srcFont, tmp)) {
                if (cachedFixed.exists()) cachedFixed.delete();
                if (tmp.renameTo(cachedFixed)) {
                    return cachedFixed;
                }
            } else {
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
        return srcFont;
    }

    private static boolean hasBrokenVmtx(File fontFile) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(fontFile, "r");
        try {
            if (raf.length() < 12) return false;
            int sfnt = raf.readInt();
            // TrueType (0x00010000 / 'true') or OpenType CFF ('OTTO')
            if (sfnt != 0x00010000 && sfnt != 0x4F54544F && sfnt != 0x74727565) {
                return false;
            }
            int numTables = raf.readUnsignedShort();
            if (numTables <= 0 || numTables > 200) return false;
            raf.skipBytes(6);

            TableRec vhea = null;
            TableRec vmtx = null;
            for (int i = 0; i < numTables; i++) {
                byte[] tagBytes = new byte[4];
                raf.readFully(tagBytes);
                String tag = new String(tagBytes, StandardCharsets.US_ASCII);
                int csum = raf.readInt();
                long off = raf.readInt() & 0xFFFFFFFFL;
                long len = raf.readInt() & 0xFFFFFFFFL;
                if ("vhea".equals(tag)) vhea = new TableRec(tag, 0, csum, off, len);
                else if ("vmtx".equals(tag)) vmtx = new TableRec(tag, 0, csum, off, len);
            }
            if (vhea == null || vmtx == null) return false;
            if (vhea.length < 36 || vmtx.length < 16) return false;

            raf.seek(vhea.origOffset + 34);
            int numLongVerMetrics = raf.readUnsignedShort();
            int checkCount = (int) Math.min(numLongVerMetrics, vmtx.length / 4L);
            if (checkCount < 50) return false;

            raf.seek(vmtx.origOffset);
            byte[] buf = new byte[Math.min(checkCount * 4, 262144)];
            int read = raf.read(buf);
            int entries = read / 4;
            int zeroAdv = 0;
            for (int i = 0; i < entries; i++) {
                int adv = ((buf[i * 4] & 0xFF) << 8) | (buf[i * 4 + 1] & 0xFF);
                if (adv == 0) zeroAdv++;
            }
            // Broken merged CJK fonts have hundreds/thousands of zero vertical advances
            return zeroAdv > 25;
        } finally {
            raf.close();
        }
    }

    private static boolean stripVerticalMetricsTables(File src, File dst) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(src, "r");
        try {
            int sfnt = raf.readInt();
            int numTables = raf.readUnsignedShort();
            raf.skipBytes(6);

            List<TableRec> kept = new ArrayList<>();
            for (int i = 0; i < numTables; i++) {
                byte[] tagBytes = new byte[4];
                raf.readFully(tagBytes);
                String tag = new String(tagBytes, StandardCharsets.US_ASCII);
                int tagInt = ((tagBytes[0] & 0xFF) << 24)
                        | ((tagBytes[1] & 0xFF) << 16)
                        | ((tagBytes[2] & 0xFF) << 8)
                        | (tagBytes[3] & 0xFF);
                int csum = raf.readInt();
                long off = raf.readInt() & 0xFFFFFFFFL;
                long len = raf.readInt() & 0xFFFFFFFFL;
                if ("vhea".equals(tag) || "vmtx".equals(tag)) continue;
                kept.add(new TableRec(tag, tagInt, csum, off, len));
            }
            if (kept.isEmpty()) return false;

            Collections.sort(kept, new Comparator<TableRec>() {
                @Override
                public int compare(TableRec a, TableRec b) {
                    return a.tag.compareTo(b.tag);
                }
            });

            int newCount = kept.size();
            int entrySelector = 0;
            int maxPow2 = 1;
            while (maxPow2 * 2 <= newCount) {
                maxPow2 *= 2;
                entrySelector++;
            }
            int searchRange = maxPow2 * 16;
            int rangeShift = newCount * 16 - searchRange;

            long curOffset = 12L + (long) newCount * 16L;
            TableRec headRec = null;
            for (TableRec r : kept) {
                r.newOffset = curOffset;
                long padded = (r.length + 3L) & ~3L;
                curOffset += padded;
                if ("head".equals(r.tag)) headRec = r;
            }

            // Write new SFNT file streamingly (low RAM for 35MB+ fonts)
            BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(dst), 65536);
            try {
                writeInt(bos, sfnt);
                writeShort(bos, newCount);
                writeShort(bos, searchRange);
                writeShort(bos, entrySelector);
                writeShort(bos, rangeShift);

                for (TableRec r : kept) {
                    writeInt(bos, r.tagInt);
                    writeInt(bos, r.checkSum);
                    writeInt(bos, (int) r.newOffset);
                    writeInt(bos, (int) r.length);
                }

                byte[] copyBuf = new byte[65536];
                for (TableRec r : kept) {
                    raf.seek(r.origOffset);
                    long rem = r.length;
                    boolean isHead = "head".equals(r.tag);
                    long writtenInTable = 0;
                    while (rem > 0) {
                        int want = (int) Math.min(copyBuf.length, rem);
                        int n = raf.read(copyBuf, 0, want);
                        if (n <= 0) break;
                        // Zero out head.checkSumAdjustment (bytes 8..11) before computing overall checksum
                        if (isHead && writtenInTable == 0 && n >= 12) {
                            copyBuf[8] = 0;
                            copyBuf[9] = 0;
                            copyBuf[10] = 0;
                            copyBuf[11] = 0;
                        }
                        bos.write(copyBuf, 0, n);
                        writtenInTable += n;
                        rem -= n;
                    }
                    int pad = (int) ((4L - (r.length & 3L)) & 3L);
                    for (int p = 0; p < pad; p++) bos.write(0);
                }
                bos.flush();
            } finally {
                bos.close();
            }

            // Patch head.checkSumAdjustment = 0xB1B0AFBA - sumOfAllUInt32(file)
            if (headRec != null && headRec.length >= 12) {
                RandomAccessFile outRaf = new RandomAccessFile(dst, "rw");
                try {
                    long sum = 0;
                    byte[] cbuf = new byte[65536];
                    int n;
                    while ((n = outRaf.read(cbuf)) > 0) {
                        int i = 0;
                        while (i + 4 <= n) {
                            long w = ((cbuf[i] & 0xFFL) << 24)
                                    | ((cbuf[i + 1] & 0xFFL) << 16)
                                    | ((cbuf[i + 2] & 0xFFL) << 8)
                                    | (cbuf[i + 3] & 0xFFL);
                            sum = (sum + w) & 0xFFFFFFFFL;
                            i += 4;
                        }
                    }
                    long adj = (0xB1B0AFBAL - sum) & 0xFFFFFFFFL;
                    outRaf.seek(headRec.newOffset + 8);
                    outRaf.writeInt((int) adj);
                } finally {
                    outRaf.close();
                }
            }
            return true;
        } finally {
            raf.close();
        }
    }

    private static void writeShort(BufferedOutputStream bos, int v) throws IOException {
        bos.write((v >>> 8) & 0xFF);
        bos.write(v & 0xFF);
    }

    private static void writeInt(BufferedOutputStream bos, int v) throws IOException {
        bos.write((v >>> 24) & 0xFF);
        bos.write((v >>> 16) & 0xFF);
        bos.write((v >>> 8) & 0xFF);
        bos.write(v & 0xFF);
    }

    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] dig = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }
}
