package com.momobook.inkread;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class BookStore {

    private static final String PREF_MAIN = "inkread_main_prefs";
    private static final String KEY_BOOKS_JSON = "books_cache_v1";
    private static final String KEY_PROGRESS_JSON = "progress_map_v1";
    private static final String KEY_BOOKMARKS_JSON = "bookmarks_map_v1";
    private static final String KEY_BOOK_S2T_JSON = "book_s2t_map_v1";
    private static final String KEY_SCAN_DIRS = "scan_dirs_v1";

    public static class BookEntry {
        public String path;
        public String title;
        public String author;
        public String folderName;
        public long fileSize;
        public long lastModified;
        public String thumbPath;
        public boolean fixedLayout;
        public int spineCount;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("path", path);
                o.put("title", title != null ? title : "");
                o.put("author", author != null ? author : "");
                o.put("folderName", folderName != null ? folderName : "");
                o.put("fileSize", fileSize);
                o.put("lastModified", lastModified);
                o.put("thumbPath", thumbPath != null ? thumbPath : "");
                o.put("fixedLayout", fixedLayout);
                o.put("spineCount", spineCount);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static BookEntry fromJson(JSONObject o) {
            BookEntry e = new BookEntry();
            e.path = o.optString("path", "");
            e.title = o.optString("title", "");
            e.author = o.optString("author", "");
            e.folderName = o.optString("folderName", "");
            e.fileSize = o.optLong("fileSize", 0);
            e.lastModified = o.optLong("lastModified", 0);
            e.thumbPath = o.optString("thumbPath", "");
            e.fixedLayout = o.optBoolean("fixedLayout", false);
            e.spineCount = o.optInt("spineCount", 1);
            return e;
        }
    }

    public static class BookProgress {
        public int spineIndex;
        public float pageFraction;
        public int totalSpine;
        public long lastReadMs;
        public String chapterTitle;

        public int getPercent() {
            if (totalSpine <= 0) return 0;
            float p = ((float) spineIndex + Math.max(0f, Math.min(1f, pageFraction))) / (float) totalSpine;
            int pct = Math.round(p * 100f);
            return Math.max(0, Math.min(100, pct));
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("spineIndex", spineIndex);
                o.put("pageFraction", pageFraction);
                o.put("totalSpine", totalSpine);
                o.put("lastReadMs", lastReadMs);
                o.put("chapterTitle", chapterTitle != null ? chapterTitle : "");
            } catch (Exception ignored) {
            }
            return o;
        }

        public static BookProgress fromJson(JSONObject o) {
            BookProgress p = new BookProgress();
            p.spineIndex = o.optInt("spineIndex", 0);
            p.pageFraction = (float) o.optDouble("pageFraction", 0.0);
            p.totalSpine = o.optInt("totalSpine", 1);
            p.lastReadMs = o.optLong("lastReadMs", 0L);
            p.chapterTitle = o.optString("chapterTitle", "");
            return p;
        }
    }

    public static class Bookmark {
        public String id;
        public int spineIndex;
        public float pageFraction;
        public String chapterTitle;
        public String note;
        public long createdMs;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("spineIndex", spineIndex);
                o.put("pageFraction", pageFraction);
                o.put("chapterTitle", chapterTitle != null ? chapterTitle : "");
                o.put("note", note != null ? note : "");
                o.put("createdMs", createdMs);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static Bookmark fromJson(JSONObject o) {
            Bookmark b = new Bookmark();
            b.id = o.optString("id", "");
            b.spineIndex = o.optInt("spineIndex", 0);
            b.pageFraction = (float) o.optDouble("pageFraction", 0.0);
            b.chapterTitle = o.optString("chapterTitle", "");
            b.note = o.optString("note", "");
            b.createdMs = o.optLong("createdMs", 0L);
            return b;
        }
    }

    public static class ReaderPrefs {
        public String writingMode = "auto"; // "auto", "horizontal", "vertical"
        public int fontSizeSp = 21;
        public int lineHeightPct = 155;
        public int letterSpacePct = 0;      // -5 ~ +25 (-0.05em ~ +0.25em)
        public int paraSpacePct = 0;        // 0=無, 25=小(0.25em), 60=中(0.60em)
        public int textIndentEm = 2;        // 0, 1, 2 (首行縮排字數)
        public int marginDp = 20;
        public String fontPath = "";
        public String theme = "white";      // "white", "warm", "dark"
        public boolean overrideCss = false;
        public boolean invertTap = false;
        public int comicSplitMode = 1;      // 0=關閉, 1=自動(1.2), 2=寬鬆(1.05)
        public boolean s2t = false;
        public boolean boldText = false;
        public boolean shelfGrid = true;
        public String shelfSort = "recent"; // "recent", "title", "folder"
    }

    private final Context appCtx;
    private final SharedPreferences prefs;
    private final File thumbDir;
    private final File importedDir;

    public BookStore(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        this.prefs = appCtx.getSharedPreferences(PREF_MAIN, Context.MODE_PRIVATE);
        this.thumbDir = new File(appCtx.getCacheDir(), "cover_thumbs");
        if (!thumbDir.exists()) thumbDir.mkdirs();
        this.importedDir = new File(appCtx.getFilesDir(), "imported_books");
        if (!importedDir.exists()) importedDir.mkdirs();
    }

    public File getImportedDir() {
        return importedDir;
    }

    public ReaderPrefs loadReaderPrefs() {
        ReaderPrefs rp = new ReaderPrefs();
        rp.writingMode = prefs.getString("rp_writingMode", "auto");
        rp.fontSizeSp = prefs.getInt("rp_fontSizeSp", 21);
        rp.lineHeightPct = prefs.getInt("rp_lineHeightPct", 155);
        rp.letterSpacePct = prefs.getInt("rp_letterSpacePct", 0);
        rp.paraSpacePct = prefs.getInt("rp_paraSpacePct", 0);
        rp.textIndentEm = prefs.getInt("rp_textIndentEm", 2);
        rp.marginDp = prefs.getInt("rp_marginDp", 20);
        rp.fontPath = prefs.getString("rp_fontPath", "");
        rp.theme = prefs.getString("rp_theme", "white");
        rp.overrideCss = prefs.getBoolean("rp_overrideCss", false);
        rp.invertTap = prefs.getBoolean("rp_invertTap", false);
        rp.comicSplitMode = prefs.getInt("rp_comicSplitMode", 1);
        rp.s2t = false; // Per-book setting via getBookS2t(bookPath)
        rp.boldText = prefs.getBoolean("rp_boldText", false);
        rp.shelfGrid = prefs.getBoolean("rp_shelfGrid", true);
        rp.shelfSort = prefs.getString("rp_shelfSort", "recent");
        return rp;
    }

    public void saveReaderPrefs(ReaderPrefs rp) {
        prefs.edit()
                .putString("rp_writingMode", rp.writingMode)
                .putInt("rp_fontSizeSp", rp.fontSizeSp)
                .putInt("rp_lineHeightPct", rp.lineHeightPct)
                .putInt("rp_letterSpacePct", rp.letterSpacePct)
                .putInt("rp_paraSpacePct", rp.paraSpacePct)
                .putInt("rp_textIndentEm", rp.textIndentEm)
                .putInt("rp_marginDp", rp.marginDp)
                .putString("rp_fontPath", rp.fontPath)
                .putString("rp_theme", rp.theme)
                .putBoolean("rp_overrideCss", rp.overrideCss)
                .putBoolean("rp_invertTap", rp.invertTap)
                .putInt("rp_comicSplitMode", rp.comicSplitMode)
                .putBoolean("rp_boldText", rp.boldText)
                .putBoolean("rp_shelfGrid", rp.shelfGrid)
                .putString("rp_shelfSort", rp.shelfSort)
                .apply();
    }

    public List<String> getScanDirs() {
        List<String> dirs = new ArrayList<>();
        String raw = prefs.getString(KEY_SCAN_DIRS, null);
        if (raw == null) {
            File ext = Environment.getExternalStorageDirectory();
            dirs.add(new File(ext, "Books").getAbsolutePath());
            dirs.add(new File(ext, "Documents").getAbsolutePath());
            dirs.add(new File(ext, "Download").getAbsolutePath());
            return dirs;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i, "").trim();
                if (!p.isEmpty()) dirs.add(p);
            }
        } catch (Exception ignored) {
        }
        return dirs;
    }

    public void saveScanDirs(List<String> dirs) {
        JSONArray arr = new JSONArray();
        for (String d : dirs) {
            if (d != null && !d.trim().isEmpty()) arr.put(d.trim());
        }
        prefs.edit().putString(KEY_SCAN_DIRS, arr.toString()).apply();
    }

    public List<BookEntry> loadCachedBooks() {
        List<BookEntry> list = new ArrayList<>();
        String raw = prefs.getString(KEY_BOOKS_JSON, null);
        if (raw == null) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                BookEntry e = BookEntry.fromJson(arr.getJSONObject(i));
                if (e.path != null && !e.path.isEmpty() && new File(e.path).exists()) {
                    list.add(e);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public void saveCachedBooks(List<BookEntry> books) {
        JSONArray arr = new JSONArray();
        for (BookEntry b : books) {
            arr.put(b.toJson());
        }
        prefs.edit().putString(KEY_BOOKS_JSON, arr.toString()).apply();
    }

    public BookEntry registerOrUpdateBook(File epubFile) {
        List<BookEntry> current = loadCachedBooks();
        Map<String, BookEntry> byPath = new HashMap<>();
        for (BookEntry e : current) byPath.put(e.path, e);

        BookEntry updated = buildBookEntry(epubFile, byPath.get(epubFile.getAbsolutePath()));
        if (updated != null) {
            byPath.put(updated.path, updated);
            saveCachedBooks(new ArrayList<>(byPath.values()));
        }
        return updated;
    }

    public void removeBookFromShelf(String bookPath) {
        if (bookPath == null) return;
        List<BookEntry> current = loadCachedBooks();
        List<BookEntry> kept = new ArrayList<>();
        for (BookEntry e : current) {
            if (bookPath.equals(e.path)) {
                if (e.thumbPath != null && !e.thumbPath.isEmpty()) {
                    try { new File(e.thumbPath).delete(); } catch (Exception ignored) {}
                }
            } else {
                kept.add(e);
            }
        }
        saveCachedBooks(kept);
        setBookS2t(bookPath, false);
        if (bookPath.startsWith(importedDir.getAbsolutePath())) {
            try { new File(bookPath).delete(); } catch (Exception ignored) {}
        }
    }

    public void clearShelfCache() {
        prefs.edit().remove(KEY_BOOKS_JSON).apply();
    }

    public List<BookEntry> scanAllBooks() {
        Map<String, BookEntry> prevByPath = new HashMap<>();
        for (BookEntry e : loadCachedBooks()) {
            prevByPath.put(e.path, e);
        }

        List<File> foundFiles = new ArrayList<>();
        Set<String> seenPaths = new HashSet<>();

        // 1. Scan user configured directories
        for (String dirPath : getScanDirs()) {
            collectEpubsRecursive(new File(dirPath), 0, foundFiles, seenPaths);
        }
        // 2. Always include app-imported books
        collectEpubsRecursive(importedDir, 0, foundFiles, seenPaths);

        List<BookEntry> result = new ArrayList<>();
        for (File f : foundFiles) {
            BookEntry entry = buildBookEntry(f, prevByPath.get(f.getAbsolutePath()));
            if (entry != null) result.add(entry);
        }
        saveCachedBooks(result);
        return result;
    }

    private BookEntry buildBookEntry(File f, BookEntry existing) {
        if (f == null || !f.isFile()) return null;
        String path = f.getAbsolutePath();
        long size = f.length();
        long mtime = f.lastModified();
        File thumbFile = new File(thumbDir, md5Hex(path) + ".jpg");

        if (existing != null && existing.fileSize == size && existing.lastModified == mtime
                && existing.title != null && !existing.title.isEmpty()) {
            existing.thumbPath = thumbFile.exists() ? thumbFile.getAbsolutePath() : "";
            return existing;
        }

        EpubBook.BookMeta meta = EpubBook.peekMetadataAndThumb(f, thumbFile);
        BookEntry e = new BookEntry();
        e.path = path;
        e.fileSize = size;
        e.lastModified = mtime;
        File parent = f.getParentFile();
        e.folderName = (parent != null) ? parent.getName() : "";
        if ("imported_books".equals(e.folderName)) e.folderName = "已匯入";

        if (meta != null) {
            e.title = (meta.title != null && !meta.title.isEmpty()) ? meta.title : stripExt(f.getName());
            e.author = meta.author != null ? meta.author : "";
            e.fixedLayout = meta.fixedLayout;
            e.spineCount = Math.max(1, meta.spineCount);
        } else {
            e.title = stripExt(f.getName());
            e.author = "";
            e.fixedLayout = false;
            e.spineCount = 1;
        }
        e.thumbPath = thumbFile.exists() ? thumbFile.getAbsolutePath() : "";
        return e;
    }

    private void collectEpubsRecursive(File dir, int depth, List<File> out, Set<String> seen) {
        if (dir == null || !dir.exists() || !dir.isDirectory() || depth > 5) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) {
                if ("Android".equals(name)) continue;
                collectEpubsRecursive(f, depth + 1, out, seen);
            } else if (f.isFile() && EpubBook.isSupportedBookFile(f) && f.length() > 0) {
                String abs = f.getAbsolutePath();
                if (seen.add(abs)) {
                    out.add(f);
                }
            }
        }
    }

    public Map<String, BookProgress> loadAllProgress() {
        Map<String, BookProgress> map = new HashMap<>();
        String raw = prefs.getString(KEY_PROGRESS_JSON, null);
        if (raw == null) return map;
        try {
            JSONObject root = new JSONObject(raw);
            JSONArray names = root.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String k = names.getString(i);
                    map.put(k, BookProgress.fromJson(root.getJSONObject(k)));
                }
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    public BookProgress getProgress(String bookPath) {
        return loadAllProgress().get(bookPath);
    }

    public void saveProgress(String bookPath, BookProgress progress) {
        Map<String, BookProgress> all = loadAllProgress();
        all.put(bookPath, progress);
        JSONObject root = new JSONObject();
        try {
            for (Map.Entry<String, BookProgress> en : all.entrySet()) {
                root.put(en.getKey(), en.getValue().toJson());
            }
        } catch (Exception ignored) {
        }
        prefs.edit().putString(KEY_PROGRESS_JSON, root.toString()).apply();
    }

    public boolean getBookS2t(String bookPath) {
        if (bookPath == null || bookPath.isEmpty()) return false;
        String raw = prefs.getString(KEY_BOOK_S2T_JSON, null);
        if (raw == null) return false;
        try {
            JSONObject root = new JSONObject(raw);
            return root.optBoolean(bookPath, false);
        } catch (Exception ignored) {
            return false;
        }
    }

    public void setBookS2t(String bookPath, boolean enabled) {
        if (bookPath == null || bookPath.isEmpty()) return;
        try {
            String raw = prefs.getString(KEY_BOOK_S2T_JSON, null);
            JSONObject root = (raw != null) ? new JSONObject(raw) : new JSONObject();
            if (enabled) {
                root.put(bookPath, true);
            } else {
                root.remove(bookPath);
            }
            prefs.edit().putString(KEY_BOOK_S2T_JSON, root.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public List<Bookmark> getBookmarks(String bookPath) {
        List<Bookmark> list = new ArrayList<>();
        String raw = prefs.getString(KEY_BOOKMARKS_JSON, null);
        if (raw == null) return list;
        try {
            JSONObject root = new JSONObject(raw);
            JSONArray arr = root.optJSONArray(bookPath);
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    list.add(Bookmark.fromJson(arr.getJSONObject(i)));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public void saveBookmarks(String bookPath, List<Bookmark> list) {
        JSONObject root;
        try {
            String raw = prefs.getString(KEY_BOOKMARKS_JSON, null);
            root = (raw != null) ? new JSONObject(raw) : new JSONObject();
            JSONArray arr = new JSONArray();
            for (Bookmark b : list) arr.put(b.toJson());
            root.put(bookPath, arr);
            prefs.edit().putString(KEY_BOOKMARKS_JSON, root.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static List<File> listCustomFonts() {
        List<File> fonts = new ArrayList<>();
        File ext = Environment.getExternalStorageDirectory();
        File[] candidates = new File[]{
                new File(ext, "Fonts"),
                new File(ext, "fonts"),
                new File(ext, "Documents/Fonts")
        };
        Set<String> seen = new HashSet<>();
        for (File dir : candidates) {
            if (!dir.exists() || !dir.isDirectory()) continue;
            File[] files = dir.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.isFile()) continue;
                String l = f.getName().toLowerCase(Locale.US);
                if (l.endsWith(".ttf") || l.endsWith(".otf") || l.endsWith(".ttc")) {
                    if (seen.add(f.getName().toLowerCase(Locale.US))) {
                        fonts.add(f);
                    }
                }
            }
        }
        Collections.sort(fonts, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return fonts;
    }

    private static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return (dot > 0) ? name.substring(0, dot) : name;
    }

    private static String md5Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] dig = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }
}
