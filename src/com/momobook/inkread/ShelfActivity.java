package com.momobook.inkread;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class ShelfActivity extends Activity {

    private static final int REQ_IMPORT_EPUB = 1002;

    private static final int COL_TEAL = Color.parseColor("#0F4C5C");
    private static final int COL_TEAL_DARK = Color.parseColor("#09333E");

    private BookStore store;
    private BookStore.ReaderPrefs readerPrefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private HorizontalScrollView chipScroll;
    private LinearLayout folderChipRow;
    private EditText etFilter;
    private TextView tvSummary;
    private TextView tvEmpty;
    private Button btnToggleLayout;
    private Button btnSort;
    private GridView gridView;
    private ShelfAdapter adapter;

    private List<BookStore.BookEntry> allBooks = new ArrayList<>();
    private List<BookStore.BookEntry> visibleBooks = new ArrayList<>();
    private Map<String, BookStore.BookProgress> progressMap = new LinkedHashMap<>();
    private String selectedFolder = ""; // empty = all
    private String searchQuery = "";

    private final LruCache<String, Bitmap> thumbCache = new LruCache<String, Bitmap>(48) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new BookStore(this);
        readerPrefs = store.loadReaderPrefs();

        buildUi();
        reloadShelfData();

        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        reloadShelfData();
    }

    private void reloadShelfData() {
        allBooks = store.loadCachedBooks();
        progressMap = store.loadAllProgress();
        refreshFolderChips();
        applyFilterAndSort();
    }

    private boolean handleIncomingIntent(Intent intent) {
        if (intent == null) return false;
        if (!Intent.ACTION_VIEW.equals(intent.getAction())) return false;
        Uri uri = intent.getData();
        if (uri == null) return false;

        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            File f = new File(uri.getPath());
            if (f.exists() && f.isFile()) {
                store.registerOrUpdateBook(f);
                reloadShelfData();
                openBook(f.getAbsolutePath());
                return true;
            }
        }
        List<Uri> single = new ArrayList<>();
        single.add(uri);
        importFromUris(single, true);
        return true;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // Top Bar (No auto-scan, clean manual import shelf)
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.WHITE);
        topBar.setPadding(dp(14), dp(10), dp(14), dp(8));

        TextView tvAppTitle = new TextView(this);
        tvAppTitle.setText("卓閱 · ChoReader");
        tvAppTitle.setTextColor(COL_TEAL);
        tvAppTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tvAppTitle.setTypeface(Typeface.DEFAULT_BOLD);
        topBar.addView(tvAppTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnImport = makeSmallBtn("＋ 匯入書籍", true);
        btnImport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openImportPicker();
            }
        });
        topBar.addView(btnImport, marginRightLp(dp(8)));

        btnToggleLayout = makeSmallBtn(readerPrefs.shelfGrid ? "列表" : "書格", false);
        btnToggleLayout.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                readerPrefs.shelfGrid = !readerPrefs.shelfGrid;
                store.saveReaderPrefs(readerPrefs);
                btnToggleLayout.setText(readerPrefs.shelfGrid ? "列表" : "書格");
                updateGridColumns();
                adapter.notifyDataSetChanged();
            }
        });
        topBar.addView(btnToggleLayout, marginRightLp(dp(8)));

        btnSort = makeSmallBtn(sortLabel(readerPrefs.shelfSort), false);
        btnSort.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleSortMode();
            }
        });
        topBar.addView(btnSort, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));

        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Divider
        View div1 = new View(this);
        div1.setBackgroundColor(Color.BLACK);
        root.addView(div1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));

        // Search filter row
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setPadding(dp(14), dp(8), dp(14), dp(6));

        etFilter = new EditText(this);
        etFilter.setHint("篩選書櫃內的書名或作者…");
        etFilter.setSingleLine(true);
        etFilter.setTextColor(Color.BLACK);
        etFilter.setHintTextColor(Color.parseColor("#777777"));
        etFilter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        etFilter.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable etBg = new GradientDrawable();
        etBg.setColor(Color.WHITE);
        etBg.setStroke(dp(1), Color.parseColor("#444444"));
        etBg.setCornerRadius(dp(6));
        etFilter.setBackground(etBg);
        etFilter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s != null ? s.toString().trim() : "";
                applyFilterAndSort();
            }
        });
        searchRow.addView(etFilter, new LinearLayout.LayoutParams(0, dp(38), 1f));

        tvSummary = new TextView(this);
        tvSummary.setText("0 本書");
        tvSummary.setTextColor(Color.parseColor("#333333"));
        tvSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvSummary.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sumLp.leftMargin = dp(10);
        searchRow.addView(tvSummary, sumLp);

        root.addView(searchRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Folder category filter chips (auto-hidden when <= 1 category)
        chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setPadding(dp(14), dp(2), dp(14), dp(6));
        folderChipRow = new LinearLayout(this);
        folderChipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipScroll.addView(folderChipRow);
        root.addView(chipScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Content Frame: GridView + Empty State
        FrameLayout contentFrame = new FrameLayout(this);

        gridView = new GridView(this);
        gridView.setBackgroundColor(Color.WHITE);
        gridView.setPadding(dp(12), dp(6), dp(12), dp(16));
        gridView.setClipToPadding(false);
        gridView.setHorizontalSpacing(dp(10));
        gridView.setVerticalSpacing(dp(12));
        gridView.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        updateGridColumns();

        adapter = new ShelfAdapter();
        gridView.setAdapter(adapter);
        gridView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < visibleBooks.size()) {
                    openBook(visibleBooks.get(position).path);
                }
            }
        });
        gridView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < visibleBooks.size()) {
                    showBookContextMenu(visibleBooks.get(position));
                    return true;
                }
                return false;
            }
        });
        contentFrame.addView(gridView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        tvEmpty = new TextView(this);
        tvEmpty.setText("書櫃目前沒有書籍\n\n請點擊右上角「＋ 匯入書籍」挑選想看的書籍（可多選）\n支援 EPUB / AZW3 / MOBI / CBZ / TXT / ZIP 格式\n或直接從檔案總管點選電子書以「卓閱」開啟\n\n（長按書櫃內的書籍可隨時從書櫃移除）");
        tvEmpty.setTextColor(Color.parseColor("#555555"));
        tvEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tvEmpty.setGravity(Gravity.CENTER);
        tvEmpty.setLineSpacing(dp(6), 1.0f);
        tvEmpty.setPadding(dp(32), dp(32), dp(32), dp(32));
        contentFrame.addView(tvEmpty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(contentFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (gridView != null) {
            updateGridColumns();
            if (adapter != null) adapter.notifyDataSetChanged();
        }
    }

    private void updateGridColumns() {
        if (!readerPrefs.shelfGrid) {
            gridView.setNumColumns(1);
            gridView.setVerticalSpacing(dp(8));
        } else {
            int widthDp = Math.round(getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density);
            int cols = widthDp >= 780 ? 5 : (widthDp >= 560 ? 4 : 3);
            gridView.setNumColumns(cols);
            gridView.setVerticalSpacing(dp(12));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_IMPORT_EPUB && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) {
                importFromUris(uris, false);
            }
        }
    }

    private void openImportPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        // Use */* without restrictive EXTRA_MIME_TYPES so Android 11 SAF never grays out .azw3 / .mobi files
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_IMPORT_EPUB);
        } catch (Exception e) {
            Toast.makeText(this, "無法開啟檔案選取器：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void importFromUris(final List<Uri> uris, final boolean openFirstImmediately) {
        Toast.makeText(this, "正在匯入 " + uris.size() + " 本書籍…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                int okCount = 0;
                String firstPath = null;
                String lastTitle = "";
                String firstError = null;
                for (Uri uri : uris) {
                    try {
                        String displayName = queryDisplayName(uri);
                        String mime = null;
                        try { mime = getContentResolver().getType(uri); } catch (Exception ignored) {}
                        String detectedExt = null;
                        if (displayName != null) {
                            String dl = displayName.toLowerCase(Locale.US);
                            if (dl.endsWith(".epub")) detectedExt = ".epub";
                            else if (dl.endsWith(".azw3")) detectedExt = ".azw3";
                            else if (dl.endsWith(".mobi")) detectedExt = ".mobi";
                            else if (dl.endsWith(".azw")) detectedExt = ".azw";
                            else if (dl.endsWith(".kf8")) detectedExt = ".kf8";
                            else if (dl.endsWith(".prc")) detectedExt = ".prc";
                            else if (dl.endsWith(".cbz")) detectedExt = ".cbz";
                            else if (dl.endsWith(".txt")) detectedExt = ".txt";
                            else if (dl.endsWith(".zip")) detectedExt = ".zip";
                        }
                        if (detectedExt == null && mime != null) {
                            String ml = mime.toLowerCase(Locale.US);
                            if (ml.contains("epub")) detectedExt = ".epub";
                            else if (ml.contains("mobi8") || ml.contains("kf8")) detectedExt = ".azw3";
                            else if (ml.contains("mobipocket") || ml.contains("amazon.ebook")) detectedExt = ".mobi";
                            else if (ml.contains("comicbook+zip") || ml.contains("cbz")) detectedExt = ".cbz";
                            else if (ml.contains("zip")) detectedExt = ".zip";
                            else if (ml.startsWith("text/")) detectedExt = ".txt";
                        }
                        if (detectedExt == null) {
                            if (firstError == null) {
                                firstError = "不支援的檔案格式（僅支援 EPUB / AZW3 / MOBI / CBZ / TXT / ZIP）";
                            }
                            continue;
                        }
                        if (displayName == null || displayName.trim().isEmpty()) {
                            displayName = "imported_" + System.currentTimeMillis() + detectedExt;
                        }
                        if (!displayName.toLowerCase(Locale.US).endsWith(detectedExt)) {
                            displayName = displayName + detectedExt;
                        }
                        displayName = displayName.replaceAll("[\\\\/:*?\"<>|]", "_");
                        File outFile = new File(store.getImportedDir(), displayName);
                        InputStream is = getContentResolver().openInputStream(uri);
                        if (is == null) continue;
                        try {
                            FileOutputStream fos = new FileOutputStream(outFile);
                            try {
                                byte[] buf = new byte[32768];
                                int n;
                                while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
                            } finally {
                                fos.close();
                            }
                        } finally {
                            is.close();
                        }
                        // Pre-validate AZW3/MOBI/EPUB so DRM or broken files report a clear reason immediately
                        try (EpubBook check = new EpubBook(outFile)) {
                            // Validated cleanly
                        } catch (Exception ve) {
                            try { outFile.delete(); } catch (Exception ignored) {}
                            if (firstError == null) {
                                firstError = ve.getMessage();
                            }
                            continue;
                        }
                        BookStore.BookEntry entry = store.registerOrUpdateBook(outFile);
                        if (entry != null) {
                            okCount++;
                            if (firstPath == null) firstPath = entry.path;
                            lastTitle = entry.title;
                        }
                    } catch (Exception e) {
                        if (firstError == null) firstError = e.getMessage();
                    }
                }
                final int finalCount = okCount;
                final String pathToOpen = firstPath;
                final String titleMsg = lastTitle;
                final String errMsg = firstError;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        thumbCache.evictAll();
                        reloadShelfData();
                        if (finalCount == 1) {
                            Toast.makeText(ShelfActivity.this, "已匯入：" + titleMsg, Toast.LENGTH_SHORT).show();
                        } else if (finalCount > 1) {
                            Toast.makeText(ShelfActivity.this, "已匯入 " + finalCount + " 本書籍", Toast.LENGTH_SHORT).show();
                        } else {
                            String msg = (errMsg != null && !errMsg.trim().isEmpty())
                                    ? errMsg
                                    : "未能匯入有效的 EPUB / AZW3 / MOBI / CBZ / TXT / ZIP 檔案";
                            Toast.makeText(ShelfActivity.this, msg, Toast.LENGTH_LONG).show();
                        }
                        if (openFirstImmediately && pathToOpen != null) {
                            openBook(pathToOpen);
                        }
                    }
                });
            }
        }).start();
    }

    private String queryDisplayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = uri.getLastPathSegment();
        if (last != null) {
            int s = last.lastIndexOf('/');
            return (s >= 0) ? last.substring(s + 1) : last;
        }
        return null;
    }

    private void refreshFolderChips() {
        folderChipRow.removeAllViews();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (BookStore.BookEntry b : allBooks) {
            String f = (b.folderName == null || b.folderName.isEmpty()) ? "已匯入" : b.folderName;
            Integer cur = counts.get(f);
            counts.put(f, cur == null ? 1 : (cur + 1));
        }

        if (counts.size() <= 1) {
            selectedFolder = "";
            chipScroll.setVisibility(View.GONE);
            return;
        }
        chipScroll.setVisibility(View.VISIBLE);
        if (!selectedFolder.isEmpty() && !counts.containsKey(selectedFolder)) {
            selectedFolder = "";
        }

        addChip("全部 (" + allBooks.size() + ")", "");
        for (Map.Entry<String, Integer> en : counts.entrySet()) {
            addChip(en.getKey() + " (" + en.getValue() + ")", en.getKey());
        }
    }

    private void addChip(String label, final String folderKey) {
        boolean sel = folderKey.equals(selectedFolder);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(11), dp(5), dp(11), dp(5));
        tv.setTextColor(sel ? Color.WHITE : Color.BLACK);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(sel ? COL_TEAL : Color.WHITE);
        bg.setStroke(dp(1), sel ? COL_TEAL_DARK : Color.parseColor("#555555"));
        tv.setBackground(bg);
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectedFolder = folderKey;
                refreshFolderChips();
                applyFilterAndSort();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(7);
        folderChipRow.addView(tv, lp);
    }

    private void applyFilterAndSort() {
        visibleBooks.clear();
        String qLower = searchQuery.toLowerCase(Locale.US);
        for (BookStore.BookEntry b : allBooks) {
            if (!selectedFolder.isEmpty()) {
                String fn = (b.folderName == null || b.folderName.isEmpty()) ? "已匯入" : b.folderName;
                if (!selectedFolder.equals(fn)) continue;
            }
            if (!qLower.isEmpty()) {
                String t = b.title != null ? b.title.toLowerCase(Locale.US) : "";
                String a = b.author != null ? b.author.toLowerCase(Locale.US) : "";
                if (!t.contains(qLower) && !a.contains(qLower)) continue;
            }
            visibleBooks.add(b);
        }

        final String sort = readerPrefs.shelfSort;
        Collections.sort(visibleBooks, new Comparator<BookStore.BookEntry>() {
            @Override
            public int compare(BookStore.BookEntry a, BookStore.BookEntry b) {
                if ("title".equals(sort)) {
                    return safeStr(a.title).compareToIgnoreCase(safeStr(b.title));
                } else if ("folder".equals(sort)) {
                    int c = safeStr(a.folderName).compareToIgnoreCase(safeStr(b.folderName));
                    if (c != 0) return c;
                    return safeStr(a.title).compareToIgnoreCase(safeStr(b.title));
                } else {
                    BookStore.BookProgress pa = progressMap.get(a.path);
                    BookStore.BookProgress pb = progressMap.get(b.path);
                    long ta = (pa != null && pa.lastReadMs > 0) ? pa.lastReadMs : 0L;
                    long tb = (pb != null && pb.lastReadMs > 0) ? pb.lastReadMs : 0L;
                    if (ta != tb) return Long.compare(tb, ta);
                    if (a.lastModified != b.lastModified) return Long.compare(b.lastModified, a.lastModified);
                    return safeStr(a.title).compareToIgnoreCase(safeStr(b.title));
                }
            }
        });

        tvSummary.setText(visibleBooks.size() + " 本書");
        tvEmpty.setVisibility(allBooks.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private void cycleSortMode() {
        if ("recent".equals(readerPrefs.shelfSort)) readerPrefs.shelfSort = "title";
        else if ("title".equals(readerPrefs.shelfSort)) readerPrefs.shelfSort = "folder";
        else readerPrefs.shelfSort = "recent";
        store.saveReaderPrefs(readerPrefs);
        btnSort.setText(sortLabel(readerPrefs.shelfSort));
        applyFilterAndSort();
    }

    private String sortLabel(String s) {
        if ("title".equals(s)) return "書名";
        if ("folder".equals(s)) return "分類";
        return "最近";
    }

    private void showBookContextMenu(final BookStore.BookEntry book) {
        String[] items = new String[]{"從頭開始閱讀", "查看檔案資訊", "從書櫃移除"};

        new AlertDialog.Builder(this)
                .setTitle(book.title)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            BookStore.BookProgress p = new BookStore.BookProgress();
                            p.spineIndex = 0;
                            p.pageFraction = 0f;
                            p.totalSpine = Math.max(1, book.spineCount);
                            p.lastReadMs = System.currentTimeMillis();
                            store.saveProgress(book.path, p);
                            openBook(book.path);
                        } else if (which == 1) {
                            String badge = EpubBook.getFormatBadge(book.path);
                            String fmt;
                            if ("TXT".equals(badge)) {
                                fmt = "純文字 TXT（自動分章，共 " + Math.max(1, book.spineCount) + " 節）";
                            } else if ("CBZ".equals(badge)) {
                                fmt = "漫畫 CBZ（共 " + Math.max(1, book.spineCount) + " 頁）";
                            } else if ("TXT·ZIP".equals(badge)) {
                                fmt = book.fixedLayout
                                        ? ("漫畫 ZIP（共 " + Math.max(1, book.spineCount) + " 頁）")
                                        : ("壓縮純文字 ZIP（免解壓直讀，共 " + Math.max(1, book.spineCount) + " 節）");
                            } else if ("AZW3".equals(badge) || "MOBI".equals(badge) || "AZW".equals(badge)) {
                                fmt = (book.fixedLayout ? "固定版面 " : "流式排版 ") + "Kindle " + badge + "（共 " + Math.max(1, book.spineCount) + " 節）";
                            } else {
                                fmt = book.fixedLayout ? "固定版面 EPUB（漫畫／圖文）" : "流式排版 EPUB（文字／圖文）";
                            }
                            String info = "書名：" + book.title + "\n"
                                    + (book.author != null && !book.author.isEmpty() ? ("作者：" + book.author + "\n") : "")
                                    + "格式：" + fmt + "\n"
                                    + "路徑：" + book.path + "\n"
                                    + String.format(Locale.US, "大小：%.2f MB", book.fileSize / (1024.0 * 1024.0));
                            new AlertDialog.Builder(ShelfActivity.this)
                                    .setTitle("書籍資訊")
                                    .setMessage(info)
                                    .setPositiveButton("確定", null)
                                    .show();
                        } else if (which == 2) {
                            store.removeBookFromShelf(book.path);
                            reloadShelfData();
                            Toast.makeText(ShelfActivity.this, "已從書櫃移除：" + book.title, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .show();
    }

    private void openBook(String bookPath) {
        Intent i = new Intent(this, ReaderActivity.class);
        i.putExtra(ReaderActivity.EXTRA_BOOK_PATH, bookPath);
        startActivity(i);
    }

    private Bitmap getThumb(String thumbPath) {
        if (thumbPath == null || thumbPath.isEmpty()) return null;
        Bitmap cached = thumbCache.get(thumbPath);
        if (cached != null && !cached.isRecycled()) return cached;
        File f = new File(thumbPath);
        if (!f.exists()) return null;
        try {
            Bitmap b = BitmapFactory.decodeFile(thumbPath);
            if (b != null) thumbCache.put(thumbPath, b);
            return b;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private class ShelfAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleBooks.size(); }
        @Override public Object getItem(int pos) { return visibleBooks.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            BookStore.BookEntry book = visibleBooks.get(position);
            BookStore.BookProgress prog = progressMap.get(book.path);
            int pct = (prog != null && prog.lastReadMs > 0) ? prog.getPercent() : -1;

            if (readerPrefs.shelfGrid) {
                return buildGridCard(book, pct);
            } else {
                return buildListCard(book, prog, pct);
            }
        }

        private View buildGridCard(BookStore.BookEntry book, int pct) {
            LinearLayout card = new LinearLayout(ShelfActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(6), dp(6), dp(6), dp(8));
            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setColor(Color.WHITE);
            cardBg.setStroke(dp(1), Color.parseColor("#BBBBBB"));
            cardBg.setCornerRadius(dp(6));
            card.setBackground(cardBg);

            FrameLayout coverBox = new FrameLayout(ShelfActivity.this);
            int coverH = dp(158);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, coverH);
            card.addView(coverBox, cLp);

            Bitmap thumb = getThumb(book.thumbPath);
            if (thumb != null) {
                ImageView iv = new ImageView(ShelfActivity.this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(thumb);
                coverBox.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                LinearLayout fakeCover = new LinearLayout(ShelfActivity.this);
                fakeCover.setOrientation(LinearLayout.VERTICAL);
                fakeCover.setGravity(Gravity.CENTER);
                fakeCover.setPadding(dp(8), dp(10), dp(8), dp(10));
                GradientDrawable fcBg = new GradientDrawable();
                fcBg.setColor(Color.parseColor("#F7F5EE"));
                fcBg.setStroke(dp(2), COL_TEAL);
                fakeCover.setBackground(fcBg);

                String fmtBadge = EpubBook.getFormatBadge(book.path);
                if (!"EPUB".equals(fmtBadge)) {
                    TextView fmtTag = new TextView(ShelfActivity.this);
                    fmtTag.setText(fmtBadge);
                    fmtTag.setTextColor(Color.WHITE);
                    fmtTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                    fmtTag.setTypeface(Typeface.DEFAULT_BOLD);
                    fmtTag.setPadding(dp(6), dp(1), dp(6), dp(1));
                    GradientDrawable tagBg = new GradientDrawable();
                    tagBg.setColor(COL_TEAL);
                    tagBg.setCornerRadius(dp(3));
                    fmtTag.setBackground(tagBg);
                    LinearLayout.LayoutParams fmtLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    fmtLp.bottomMargin = dp(8);
                    fakeCover.addView(fmtTag, fmtLp);
                }

                TextView ft = new TextView(ShelfActivity.this);
                ft.setText(book.title);
                ft.setTextColor(Color.BLACK);
                ft.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                ft.setTypeface(Typeface.DEFAULT_BOLD);
                ft.setGravity(Gravity.CENTER);
                ft.setMaxLines(4);
                ft.setEllipsize(TextUtils.TruncateAt.END);
                fakeCover.addView(ft);

                if (book.author != null && !book.author.isEmpty()) {
                    TextView fa = new TextView(ShelfActivity.this);
                    fa.setText(book.author);
                    fa.setTextColor(Color.parseColor("#555555"));
                    fa.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                    fa.setGravity(Gravity.CENTER);
                    fa.setMaxLines(1);
                    fa.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams faLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    faLp.topMargin = dp(6);
                    fakeCover.addView(fa, faLp);
                }
                coverBox.addView(fakeCover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }

            TextView tvTitle = new TextView(ShelfActivity.this);
            tvTitle.setText(book.title);
            tvTitle.setTextColor(Color.BLACK);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            tvTitle.setMinLines(2);
            tvTitle.setMaxLines(2);
            tvTitle.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.topMargin = dp(6);
            card.addView(tvTitle, tLp);

            int displayPct = pct >= 0 ? pct : 0;
            View bar = makeProgressBar(displayPct);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
            barLp.topMargin = dp(6);
            card.addView(bar, barLp);

            TextView tvProg = new TextView(ShelfActivity.this);
            tvProg.setText("閱讀進度 " + displayPct + "%");
            tvProg.setTextColor(pct >= 0 ? COL_TEAL : Color.parseColor("#666666"));
            tvProg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tvProg.setTypeface(Typeface.DEFAULT_BOLD);
            tvProg.setSingleLine(true);
            LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            prLp.topMargin = dp(3);
            card.addView(tvProg, prLp);

            return card;
        }

        private View makeProgressBar(int pct) {
            int clamped = Math.max(0, Math.min(100, pct));
            LinearLayout track = new LinearLayout(ShelfActivity.this);
            track.setOrientation(LinearLayout.HORIZONTAL);
            GradientDrawable trBg = new GradientDrawable();
            trBg.setColor(Color.parseColor("#E0E0E0"));
            trBg.setCornerRadius(dp(3));
            track.setBackground(trBg);

            if (clamped > 0) {
                View fill = new View(ShelfActivity.this);
                GradientDrawable flBg = new GradientDrawable();
                flBg.setColor(COL_TEAL);
                flBg.setCornerRadius(dp(3));
                fill.setBackground(flBg);
                track.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, clamped));
            }
            if (clamped < 100) {
                View rem = new View(ShelfActivity.this);
                track.addView(rem, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 100 - clamped));
            }
            return track;
        }

        private View buildListCard(BookStore.BookEntry book, BookStore.BookProgress prog, int pct) {
            LinearLayout row = new LinearLayout(ShelfActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            GradientDrawable rowBg = new GradientDrawable();
            rowBg.setColor(Color.WHITE);
            rowBg.setStroke(dp(1), Color.parseColor("#999999"));
            rowBg.setCornerRadius(dp(6));
            row.setBackground(rowBg);

            Bitmap thumb = getThumb(book.thumbPath);
            if (thumb != null) {
                ImageView iv = new ImageView(ShelfActivity.this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(thumb);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(52), dp(70));
                ilp.rightMargin = dp(12);
                row.addView(iv, ilp);
            } else {
                TextView ph = new TextView(ShelfActivity.this);
                ph.setText(EpubBook.getFormatBadge(book.path));
                ph.setGravity(Gravity.CENTER);
                ph.setTextColor(COL_TEAL);
                ph.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                ph.setTypeface(Typeface.DEFAULT_BOLD);
                GradientDrawable pBg = new GradientDrawable();
                pBg.setColor(Color.parseColor("#F5F3EC"));
                pBg.setStroke(dp(1), COL_TEAL);
                ph.setBackground(pBg);
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(52), dp(70));
                plp.rightMargin = dp(12);
                row.addView(ph, plp);
            }

            LinearLayout info = new LinearLayout(ShelfActivity.this);
            info.setOrientation(LinearLayout.VERTICAL);

            TextView tvTitle = new TextView(ShelfActivity.this);
            tvTitle.setText(book.title);
            tvTitle.setTextColor(Color.BLACK);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            tvTitle.setMaxLines(2);
            tvTitle.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(tvTitle);

            String metaLine = (book.author != null && !book.author.isEmpty() ? (book.author + "  ｜  ") : "")
                    + (book.folderName != null ? book.folderName : "")
                    + (book.fixedLayout ? "  ｜  固定版面" : "");
            TextView tvMeta = new TextView(ShelfActivity.this);
            tvMeta.setText(metaLine);
            tvMeta.setTextColor(Color.parseColor("#555555"));
            tvMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tvMeta.setMaxLines(1);
            tvMeta.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = dp(3);
            info.addView(tvMeta, mlp);

            int displayPct = pct >= 0 ? pct : 0;
            String progText = (pct >= 0)
                    ? ("閱讀進度 " + displayPct + "%" + (prog != null && prog.chapterTitle != null && !prog.chapterTitle.isEmpty() ? (" · " + prog.chapterTitle) : ""))
                    : "閱讀進度 0%（尚未閱讀）";
            TextView tvProg = new TextView(ShelfActivity.this);
            tvProg.setText(progText);
            tvProg.setTextColor(pct >= 0 ? COL_TEAL : Color.parseColor("#666666"));
            tvProg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tvProg.setTypeface(Typeface.DEFAULT_BOLD);
            tvProg.setMaxLines(1);
            tvProg.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            prLp.topMargin = dp(4);
            info.addView(tvProg, prLp);

            View listBar = makeProgressBar(displayPct);
            LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
            lbLp.topMargin = dp(4);
            info.addView(listBar, lbLp);

            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            return row;
        }
    }

    private Button makeSmallBtn(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(12), dp(2), dp(12), dp(2));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        if (primary) {
            bg.setColor(COL_TEAL);
            bg.setStroke(dp(2), COL_TEAL_DARK);
            b.setTextColor(Color.WHITE);
        } else {
            bg.setColor(Color.WHITE);
            bg.setStroke(dp(2), Color.BLACK);
            b.setTextColor(Color.BLACK);
        }
        b.setBackground(bg);
        return b;
    }

    private LinearLayout.LayoutParams marginRightLp(int rightPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.rightMargin = rightPx;
        return lp;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
