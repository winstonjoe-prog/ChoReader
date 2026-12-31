package com.momobook.inkread;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class ReaderActivity extends Activity {

    public static final String EXTRA_BOOK_PATH = "book_path";

    private static final int COL_TEAL = Color.parseColor("#0F4C5C");
    private static final int COL_TEAL_DARK = Color.parseColor("#09333E");
    private static final int COL_ACCENT = Color.parseColor("#C64322");

    private BookStore store;
    private BookStore.ReaderPrefs rp;
    private EpubBook epubBook;
    private String bookPath;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private FrameLayout rootFrame;
    private WebView webView;
    private LinearLayout footerBar;
    private TextView tvFooterLeft;
    private TextView tvFooterRight;
    private TextView tvBoundaryBanner;

    // Overlay bars
    private LinearLayout topOverlay;
    private LinearLayout bottomOverlay;
    private LinearLayout settingsPanel;
    private TextView tvTopTitle;
    private Button btnBookmark;
    private Button btnSettingsToggle;
    private SeekBar seekPage;
    private TextView tvSeekInfo;

    // Settings controls
    private Button btnModeAuto, btnModeHoriz, btnModeVert;
    private TextView tvFontSizeVal;
    private Button btnBoldText;
    private TextView tvLineHeightVal;
    private TextView tvLetterSpaceVal;
    private Button btnParaCycle, btnIndentCycle, btnMarginCycle;
    private Button btnFontPick, btnS2t, btnOverrideCss, btnInvertTap, btnComicSplit;

    // Reading state
    private int currentSpine = 0;
    private int currentPage = 0;
    private int totalPages = 1;
    private float pendingRestoreFraction = -1f;
    private String pendingFragment = "";
    private boolean jumpToLastPageOnLoad = false;
    private boolean menuVisible = false;
    private boolean settingsVisible = false;
    private boolean isVerticalEffective = false;
    private boolean isRtlEffective = false;
    private int lastWebW = 0;
    private int lastWebH = 0;
    private boolean pageLoadedOnce = false;
    private final Runnable relayoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (webView == null || epubBook == null || !pageLoadedOnce) return;
            float keepFrac = (totalPages > 1)
                    ? ((float) currentPage / (float) (totalPages - 1)) : 0f;
            loadSpine(currentSpine, keepFrac, false, "");
        }
    };
    private long lastLinkTapMs = 0L;
    private boolean isSeekingProgress = false;
    private String currentComicImageUrl = "";
    private final Runnable hideBannerRunnable = new Runnable() {
        @Override
        public void run() {
            if (tvBoundaryBanner != null) {
                tvBoundaryBanner.setVisibility(View.GONE);
            }
        }
    };
    private final Runnable revealWebViewFallback = new Runnable() {
        @Override
        public void run() {
            if (webView != null) {
                webView.setVisibility(View.VISIBLE);
                webView.setAlpha(1.0f);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        store = new BookStore(this);
        rp = store.loadReaderPrefs();
        bookPath = getIntent().getStringExtra(EXTRA_BOOK_PATH);
        if (bookPath == null || !new File(bookPath).exists()) {
            Toast.makeText(this, "找不到書籍檔案", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        rp.s2t = store.getBookS2t(bookPath);
        if (rp.s2t) {
            S2TConverter.ensureLoaded(this);
        }

        try {
            epubBook = new EpubBook(new File(bookPath));
            if (epubBook.spine.isEmpty()) {
                throw new Exception("書中沒有可閱讀的章節內容");
            }
        } catch (Exception e) {
            Toast.makeText(this, "無法開啟書籍：" + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        BookStore.BookProgress saved = store.getProgress(bookPath);
        if (saved != null) {
            currentSpine = Math.max(0, Math.min(epubBook.spine.size() - 1, saved.spineIndex));
            pendingRestoreFraction = Math.max(0f, Math.min(1f, saved.pageFraction));
        }

        buildUi();
        applyThemeChrome();
        updateSettingsButtons();
        loadSpine(currentSpine, pendingRestoreFraction, false, "");
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        scheduleRelayoutOnResize();
    }

    private void scheduleRelayoutOnResize() {
        if (!pageLoadedOnce || webView == null) return;
        mainHandler.removeCallbacks(relayoutRunnable);
        mainHandler.postDelayed(relayoutRunnable, 150);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            webView.resumeTimers();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        persistProgress();
        if (webView != null) {
            webView.onPause();
            webView.pauseTimers();
        }
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(relayoutRunnable);
        mainHandler.removeCallbacks(revealWebViewFallback);
        mainHandler.removeCallbacks(hideBannerRunnable);
        persistProgress();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        if (epubBook != null) {
            epubBook.close();
            epubBook = null;
        }
        super.onDestroy();
    }

    private void persistProgress() {
        if (epubBook == null || bookPath == null) return;
        BookStore.BookProgress p = new BookStore.BookProgress();
        p.spineIndex = currentSpine;
        p.pageFraction = (totalPages > 1) ? ((float) currentPage / (float) (totalPages - 1)) : 0f;
        p.totalSpine = Math.max(1, epubBook.spine.size());
        p.lastReadMs = System.currentTimeMillis();
        p.chapterTitle = epubBook.getChapterTitleForSpine(currentSpine);
        store.saveProgress(bookPath, p);
    }

    private void buildUi() {
        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(Color.WHITE);

        // Main content column: WebView + thin footer
        LinearLayout contentCol = new LinearLayout(this);
        contentCol.setOrientation(LinearLayout.VERTICAL);

        webView = new WebView(this);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(false);
        ws.setDatabaseEnabled(false);
        ws.setGeolocationEnabled(false);
        ws.setMediaPlaybackRequiresUserGesture(true);
        ws.setAllowFileAccess(false);
        ws.setSupportZoom(false);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setDefaultTextEncodingName("UTF-8");
        ws.setTextZoom(100);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);

        webView.addJavascriptInterface(new JsBridge(), "AndroidBridge");
        webView.setWebViewClient(new EpubWebViewClient());
        webView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                int nw = right - left;
                int nh = bottom - top;
                if (nw > 0 && nh > 0 && (nw != lastWebW || nh != lastWebH)) {
                    boolean hadPrev = (lastWebW > 0 && lastWebH > 0);
                    lastWebW = nw;
                    lastWebH = nh;
                    if (hadPrev && pageLoadedOnce) {
                        scheduleRelayoutOnResize();
                    }
                }
            }
        });
        attachNativeTouchNavigation();

        contentCol.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Micro footer
        footerBar = new LinearLayout(this);
        footerBar.setOrientation(LinearLayout.HORIZONTAL);
        footerBar.setGravity(Gravity.CENTER_VERTICAL);
        footerBar.setPadding(dp(16), dp(3), dp(16), dp(4));

        tvFooterLeft = new TextView(this);
        tvFooterLeft.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvFooterLeft.setMaxLines(1);
        tvFooterLeft.setEllipsize(TextUtils.TruncateAt.END);
        footerBar.addView(tvFooterLeft, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvFooterRight = new TextView(this);
        tvFooterRight.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvFooterRight.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams frLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        frLp.leftMargin = dp(10);
        footerBar.addView(tvFooterRight, frLp);

        contentCol.addView(footerBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rootFrame.addView(contentCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // High-contrast E-Ink boundary notice banner (bilingual, large font, zero animation)
        tvBoundaryBanner = new TextView(this);
        tvBoundaryBanner.setTextColor(COL_TEAL_DARK);
        tvBoundaryBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        tvBoundaryBanner.setTypeface(Typeface.DEFAULT_BOLD);
        tvBoundaryBanner.setGravity(Gravity.CENTER);
        tvBoundaryBanner.setPadding(dp(22), dp(12), dp(22), dp(12));
        tvBoundaryBanner.setElevation(dp(4));
        GradientDrawable bannerBg = new GradientDrawable();
        bannerBg.setColor(Color.WHITE);
        bannerBg.setStroke(dp(2), COL_TEAL);
        bannerBg.setCornerRadius(dp(10));
        tvBoundaryBanner.setBackground(bannerBg);
        tvBoundaryBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams bannerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bannerLp.gravity = Gravity.CENTER;
        bannerLp.leftMargin = dp(20);
        bannerLp.rightMargin = dp(20);
        rootFrame.addView(tvBoundaryBanner, bannerLp);

        // Top Overlay Bar (hidden by default)
        topOverlay = new LinearLayout(this);
        topOverlay.setOrientation(LinearLayout.HORIZONTAL);
        topOverlay.setGravity(Gravity.CENTER_VERTICAL);
        topOverlay.setBackgroundColor(Color.WHITE);
        topOverlay.setPadding(dp(10), dp(8), dp(10), dp(8));
        topOverlay.setElevation(dp(4));
        topOverlay.setClickable(true);
        topOverlay.setFocusable(true);
        topOverlay.setVisibility(View.GONE);
        GradientDrawable topBg = new GradientDrawable();
        topBg.setColor(Color.WHITE);
        topBg.setStroke(dp(1), Color.BLACK);
        topOverlay.setBackground(topBg);

        Button btnBack = makeBarBtn("← 書櫃", false);
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        topOverlay.addView(btnBack, mrLp(dp(6)));

        tvTopTitle = new TextView(this);
        tvTopTitle.setText(epubBook.title);
        tvTopTitle.setTextColor(Color.BLACK);
        tvTopTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tvTopTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTopTitle.setMaxLines(1);
        tvTopTitle.setEllipsize(TextUtils.TruncateAt.END);
        topOverlay.addView(tvTopTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnBookmark = makeBarBtn("☆書籤", false);
        btnBookmark.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleCurrentBookmark(); }
        });
        topOverlay.addView(btnBookmark, mrLp(dp(6)));

        Button btnSearch = makeBarBtn("搜尋", false);
        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSearchDialog(); }
        });
        topOverlay.addView(btnSearch, mrLp(dp(6)));

        Button btnToc = makeBarBtn("目錄", true);
        btnToc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTocAndBookmarksDialog(); }
        });
        topOverlay.addView(btnToc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));

        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.gravity = Gravity.TOP;
        rootFrame.addView(topOverlay, topLp);

        // Bottom Overlay Bar (hidden by default)
        bottomOverlay = new LinearLayout(this);
        bottomOverlay.setOrientation(LinearLayout.VERTICAL);
        bottomOverlay.setPadding(dp(12), dp(10), dp(12), dp(10));
        bottomOverlay.setElevation(dp(4));
        bottomOverlay.setClickable(true);
        bottomOverlay.setFocusable(true);
        bottomOverlay.setVisibility(View.GONE);
        GradientDrawable botBg = new GradientDrawable();
        botBg.setColor(Color.WHITE);
        botBg.setStroke(dp(1), Color.BLACK);
        bottomOverlay.setBackground(botBg);

        // Settings Panel (expandable inside bottomOverlay)
        settingsPanel = buildSettingsPanel();
        settingsPanel.setVisibility(View.GONE);
        bottomOverlay.addView(settingsPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Progress SeekBar row
        tvSeekInfo = new TextView(this);
        tvSeekInfo.setTextColor(Color.BLACK);
        tvSeekInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvSeekInfo.setTypeface(Typeface.DEFAULT_BOLD);
        tvSeekInfo.setGravity(Gravity.CENTER);
        bottomOverlay.addView(tvSeekInfo, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        seekPage = new SeekBar(this);
        seekPage.setMax(1000);
        seekPage.setPadding(dp(16), dp(8), dp(16), dp(8));
        seekPage.setSplitTrack(false);
        styleEinkSeekBar(seekPage);
        seekPage.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int spineCount = Math.max(1, epubBook.spine.size());
                if (epubBook.fixedLayout) {
                    int target = Math.min(spineCount - 1, progress);
                    int pct = Math.round((target * 100f) / Math.max(1, spineCount - 1));
                    tvSeekInfo.setText("跳至：第 " + (target + 1) + " / " + spineCount + " 頁（" + pct + "%）");
                } else if (spineCount == 1) {
                    int targetP = Math.min(Math.max(0, totalPages - 1), progress);
                    int pct = (totalPages > 1) ? Math.round((targetP * 100f) / (totalPages - 1)) : 0;
                    tvSeekInfo.setText("跳至：第 " + (targetP + 1) + " / " + Math.max(1, totalPages) + " 頁（" + pct + "%）");
                } else {
                    float ratio = progress / 1000f;
                    float exactPos = ratio * spineCount;
                    int targetSpine = Math.min(spineCount - 1, (int) Math.floor(exactPos));
                    float targetFrac = (progress >= 1000) ? 1f : Math.max(0f, Math.min(1f, exactPos - targetSpine));
                    int pct = Math.round(ratio * 100f);
                    String tTitle = displayText(epubBook.getChapterTitleForSpine(targetSpine));
                    if (targetSpine == currentSpine && totalPages > 1) {
                        int targetP = Math.round(targetFrac * (totalPages - 1));
                        tvSeekInfo.setText("跳至：" + tTitle + " · 第 " + (targetP + 1) + "/" + totalPages + " 頁（" + pct + "%）");
                    } else {
                        tvSeekInfo.setText("跳至：" + tTitle + "（章節 " + (targetSpine + 1) + "/" + spineCount + " · " + pct + "%）");
                    }
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {
                isSeekingProgress = true;
                if (seekBar.getParent() != null) {
                    seekBar.getParent().requestDisallowInterceptTouchEvent(true);
                }
            }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                isSeekingProgress = false;
                int p = seekBar.getProgress();
                int spineCount = Math.max(1, epubBook.spine.size());
                if (epubBook.fixedLayout) {
                    int target = Math.min(spineCount - 1, p);
                    if (target != currentSpine) {
                        loadSpine(target, 0f, false, "");
                    }
                } else if (spineCount == 1) {
                    if (totalPages > 1) {
                        goToPageInCurrentSpine(Math.min(totalPages - 1, p));
                    }
                } else {
                    float ratio = p / 1000f;
                    float exactPos = ratio * spineCount;
                    int targetSpine = Math.min(spineCount - 1, (int) Math.floor(exactPos));
                    float targetFrac = (p >= 1000) ? 1f : Math.max(0f, Math.min(1f, exactPos - targetSpine));
                    if (targetSpine == currentSpine) {
                        if (totalPages > 1) {
                            goToPageInCurrentSpine(Math.round(targetFrac * (totalPages - 1)));
                        }
                    } else {
                        loadSpine(targetSpine, targetFrac, false, "");
                    }
                }
            }
        });
        LinearLayout.LayoutParams skLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        skLp.topMargin = dp(4);
        skLp.bottomMargin = dp(6);
        bottomOverlay.addView(seekPage, skLp);

        // Chapter nav + Typography button row
        LinearLayout navRow = new LinearLayout(this);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        navRow.setGravity(Gravity.CENTER_VERTICAL);

        Button btnPrevChap = makeBarBtn(epubBook.fixedLayout ? "上一頁" : "上一章", false);
        btnPrevChap.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (currentSpine > 0) loadSpine(currentSpine - 1, 0f, false, "");
                else showBoundaryBanner("已在全書第一頁 · Start of Book");
            }
        });
        navRow.addView(btnPrevChap, weightBtnLp(1f, dp(8)));

        btnSettingsToggle = makeBarBtn("排版設定", true);
        btnSettingsToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                settingsVisible = !settingsVisible;
                settingsPanel.setVisibility(settingsVisible ? View.VISIBLE : View.GONE);
                btnSettingsToggle.setText(settingsVisible ? "收合排版" : "排版設定");
            }
        });
        navRow.addView(btnSettingsToggle, weightBtnLp(1.2f, dp(8)));

        Button btnNextChap = makeBarBtn(epubBook.fixedLayout ? "下一頁" : "下一章", false);
        btnNextChap.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (currentSpine + 1 < epubBook.spine.size()) loadSpine(currentSpine + 1, 0f, false, "");
                else showBoundaryBanner("已到達全書最末頁 · End of Book");
            }
        });
        navRow.addView(btnNextChap, weightBtnLp(1f, 0));

        bottomOverlay.addView(navRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        FrameLayout.LayoutParams botLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        botLp.gravity = Gravity.BOTTOM;
        rootFrame.addView(bottomOverlay, botLp);

        setContentView(rootFrame);
    }

    private LinearLayout buildSettingsPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(0, 0, 0, dp(10));

        if (epubBook.fixedLayout) {
            TextView tvFixed = new TextView(this);
            tvFixed.setText("漫畫／固定版面模式：原比例滿版顯示（雙擊畫面看完整原圖並縮放）");
            tvFixed.setTextColor(Color.parseColor("#333333"));
            tvFixed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            LinearLayout.LayoutParams fxLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fxLp.bottomMargin = dp(8);
            panel.addView(tvFixed, fxLp);

            LinearLayout rComic = makeSettingRow("漫畫設定：");
            btnInvertTap = makeOptBtn("翻頁：日漫(右→左)");
            btnInvertTap.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    rp.invertTap = !rp.invertTap;
                    saveAndReapplyLayout(true);
                }
            });
            btnComicSplit = makeOptBtn("橫頁切割：自動(1.2)");
            btnComicSplit.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    rp.comicSplitMode = (rp.comicSplitMode + 1) % 3;
                    saveAndReapplyLayout(true);
                }
            });
            rComic.addView(btnInvertTap, weightBtnLp(0.95f, dp(8)));
            rComic.addView(btnComicSplit, weightBtnLp(1.1f, 0));
            panel.addView(rComic);
            return panel;
        }

        // 1. Writing Mode
        LinearLayout rMode = makeSettingRow("排版方向：");
        btnModeAuto = makeOptBtn("原書");
        btnModeAuto.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { rp.writingMode = "auto"; saveAndReapplyLayout(true); }
        });
        btnModeHoriz = makeOptBtn("橫排");
        btnModeHoriz.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { rp.writingMode = "horizontal"; saveAndReapplyLayout(true); }
        });
        btnModeVert = makeOptBtn("直排(繁中)");
        btnModeVert.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { rp.writingMode = "vertical"; saveAndReapplyLayout(true); }
        });
        rMode.addView(btnModeAuto, weightBtnLp(1f, dp(6)));
        rMode.addView(btnModeHoriz, weightBtnLp(1f, dp(6)));
        rMode.addView(btnModeVert, weightBtnLp(1.3f, 0));
        panel.addView(rMode);

        // 2. Font size + Bold toggle
        LinearLayout rFont = makeSettingRow("字體樣式：");
        Button btnDec = makeOptBtn("A −");
        btnDec.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (rp.fontSizeSp > 12) { rp.fontSizeSp -= 2; saveAndReapplyLayout(true); }
            }
        });
        tvFontSizeVal = new TextView(this);
        tvFontSizeVal.setGravity(Gravity.CENTER);
        tvFontSizeVal.setTextColor(Color.BLACK);
        tvFontSizeVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvFontSizeVal.setTypeface(Typeface.DEFAULT_BOLD);
        Button btnInc = makeOptBtn("A ＋");
        btnInc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (rp.fontSizeSp < 42) { rp.fontSizeSp += 2; saveAndReapplyLayout(true); }
            }
        });
        btnBoldText = makeOptBtn("粗體");
        btnBoldText.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                rp.boldText = !rp.boldText;
                saveAndReapplyLayout(true);
            }
        });
        rFont.addView(btnDec, weightBtnLp(0.9f, dp(5)));
        rFont.addView(tvFontSizeVal, weightBtnLp(0.55f, dp(5)));
        rFont.addView(btnInc, weightBtnLp(0.9f, dp(6)));
        rFont.addView(btnBoldText, weightBtnLp(0.95f, 0));
        panel.addView(rFont);

        // 3. Line height (1.15~2.20) + Letter spacing (-0.05~+0.25) combined on 1 row
        LinearLayout rSpace = makeSettingRow("行距字距：");
        Button btnLineDec = makeOptBtn("行−");
        btnLineDec.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int next = Math.max(115, rp.lineHeightPct - 10);
                if (next != rp.lineHeightPct) { rp.lineHeightPct = next; saveAndReapplyLayout(true); }
            }
        });
        tvLineHeightVal = new TextView(this);
        tvLineHeightVal.setGravity(Gravity.CENTER);
        tvLineHeightVal.setTextColor(Color.BLACK);
        tvLineHeightVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvLineHeightVal.setTypeface(Typeface.DEFAULT_BOLD);
        Button btnLineInc = makeOptBtn("行＋");
        btnLineInc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int next = Math.min(220, rp.lineHeightPct + 10);
                if (next != rp.lineHeightPct) { rp.lineHeightPct = next; saveAndReapplyLayout(true); }
            }
        });
        Button btnLetterDec = makeOptBtn("字−");
        btnLetterDec.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int next = Math.max(-5, rp.letterSpacePct - 5);
                if (next != rp.letterSpacePct) { rp.letterSpacePct = next; saveAndReapplyLayout(true); }
            }
        });
        tvLetterSpaceVal = new TextView(this);
        tvLetterSpaceVal.setGravity(Gravity.CENTER);
        tvLetterSpaceVal.setTextColor(Color.BLACK);
        tvLetterSpaceVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvLetterSpaceVal.setTypeface(Typeface.DEFAULT_BOLD);
        Button btnLetterInc = makeOptBtn("字＋");
        btnLetterInc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int next = Math.min(25, rp.letterSpacePct + 5);
                if (next != rp.letterSpacePct) { rp.letterSpacePct = next; saveAndReapplyLayout(true); }
            }
        });
        rSpace.addView(btnLineDec, weightBtnLp(0.85f, dp(3)));
        rSpace.addView(tvLineHeightVal, weightBtnLp(0.72f, dp(3)));
        rSpace.addView(btnLineInc, weightBtnLp(0.85f, dp(10)));
        rSpace.addView(btnLetterDec, weightBtnLp(0.85f, dp(3)));
        rSpace.addView(tvLetterSpaceVal, weightBtnLp(0.80f, dp(3)));
        rSpace.addView(btnLetterInc, weightBtnLp(0.85f, 0));
        panel.addView(rSpace);

        // 4. Paragraph spacing + First-line indent + Margin (3 cycle buttons on 1 row)
        LinearLayout rLayout = makeSettingRow("版面微調：");
        btnParaCycle = makeOptBtn("段距：無");
        btnParaCycle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (rp.paraSpacePct <= 10) rp.paraSpacePct = 25;
                else if (rp.paraSpacePct < 45) rp.paraSpacePct = 60;
                else rp.paraSpacePct = 0;
                saveAndReapplyLayout(true);
            }
        });
        btnIndentCycle = makeOptBtn("縮排：2字");
        btnIndentCycle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (rp.textIndentEm >= 2) rp.textIndentEm = 0;
                else if (rp.textIndentEm <= 0) rp.textIndentEm = 1;
                else rp.textIndentEm = 2;
                saveAndReapplyLayout(true);
            }
        });
        btnMarginCycle = makeOptBtn("邊距：中");
        btnMarginCycle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (rp.marginDp <= 15) rp.marginDp = 20;
                else if (rp.marginDp < 26) rp.marginDp = 32;
                else rp.marginDp = 12;
                saveAndReapplyLayout(true);
            }
        });
        rLayout.addView(btnParaCycle, weightBtnLp(1f, dp(6)));
        rLayout.addView(btnIndentCycle, weightBtnLp(1f, dp(6)));
        rLayout.addView(btnMarginCycle, weightBtnLp(1f, 0));
        panel.addView(rLayout);

        // 5. Custom Font + S2T + Override CSS + Invert tap (pure white E-Ink background always)
        LinearLayout rAdv = makeSettingRow("進階選項：");
        btnFontPick = makeOptBtn("字型");
        btnFontPick.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showFontPickerDialog(); }
        });
        btnS2t = makeOptBtn("簡轉繁");
        btnS2t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                rp.s2t = !rp.s2t;
                store.setBookS2t(bookPath, rp.s2t);
                if (rp.s2t) S2TConverter.ensureLoaded(ReaderActivity.this);
                saveAndReapplyLayout(true);
            }
        });
        btnOverrideCss = makeOptBtn("覆寫CSS");
        btnOverrideCss.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { rp.overrideCss = !rp.overrideCss; saveAndReapplyLayout(true); }
        });
        btnInvertTap = makeOptBtn("反轉翻頁");
        btnInvertTap.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { rp.invertTap = !rp.invertTap; saveAndReapplyLayout(false); }
        });
        rAdv.addView(btnFontPick, weightBtnLp(1f, dp(5)));
        rAdv.addView(btnS2t, weightBtnLp(1f, dp(5)));
        rAdv.addView(btnOverrideCss, weightBtnLp(1.05f, dp(5)));
        rAdv.addView(btnInvertTap, weightBtnLp(1.05f, 0));
        panel.addView(rAdv);

        View sep = new View(this);
        sep.setBackgroundColor(Color.parseColor("#CCCCCC"));
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        sepLp.topMargin = dp(8);
        panel.addView(sep, sepLp);

        return panel;
    }

    private LinearLayout makeSettingRow(String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        lp.bottomMargin = dp(6);
        row.setLayoutParams(lp);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.BLACK);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT);
        row.addView(tv, tlp);
        return row;
    }

    private void updateSettingsButtons() {
        if (btnInvertTap != null) {
            if (epubBook.fixedLayout) {
                boolean effRtl = isRtlEffective ^ rp.invertTap;
                btnInvertTap.setText(effRtl ? "翻頁：日漫(右→左)" : "翻頁：美漫(左→右)");
                styleCycleBtn(btnInvertTap);
            } else {
                styleOptBtn(btnInvertTap, rp.invertTap);
            }
        }
        if (btnComicSplit != null && epubBook.fixedLayout) {
            if (rp.comicSplitMode == 1) {
                btnComicSplit.setText("橫頁切割：自動(1.2)");
                styleOptBtn(btnComicSplit, true);
            } else if (rp.comicSplitMode == 2) {
                btnComicSplit.setText("橫頁切割：寬鬆(1.05)");
                styleOptBtn(btnComicSplit, true);
            } else {
                btnComicSplit.setText("橫頁切割：關閉");
                styleOptBtn(btnComicSplit, false);
            }
        }
        if (epubBook.fixedLayout) return;

        styleOptBtn(btnModeAuto, "auto".equals(rp.writingMode));
        styleOptBtn(btnModeHoriz, "horizontal".equals(rp.writingMode));
        styleOptBtn(btnModeVert, "vertical".equals(rp.writingMode));

        if (tvFontSizeVal != null) tvFontSizeVal.setText(rp.fontSizeSp + "");
        if (btnBoldText != null) styleOptBtn(btnBoldText, rp.boldText);
        if (tvLineHeightVal != null) tvLineHeightVal.setText(String.format(Locale.US, "%.2f", rp.lineHeightPct / 100.0));
        if (tvLetterSpaceVal != null) {
            if (rp.letterSpacePct > 0) {
                tvLetterSpaceVal.setText(String.format(Locale.US, "+%.2f", rp.letterSpacePct / 100.0));
            } else {
                tvLetterSpaceVal.setText(String.format(Locale.US, "%.2f", rp.letterSpacePct / 100.0));
            }
        }
        if (btnParaCycle != null) {
            String pLbl = (rp.paraSpacePct <= 10) ? "無" : ((rp.paraSpacePct < 45) ? "小" : "中");
            btnParaCycle.setText("段距：" + pLbl);
            styleCycleBtn(btnParaCycle);
        }
        if (btnIndentCycle != null) {
            int ind = Math.max(0, Math.min(2, rp.textIndentEm));
            btnIndentCycle.setText("縮排：" + ind + "字");
            styleCycleBtn(btnIndentCycle);
        }
        if (btnMarginCycle != null) {
            String mLbl = (rp.marginDp <= 15) ? "窄" : ((rp.marginDp < 26) ? "中" : "寬");
            btnMarginCycle.setText("邊距：" + mLbl);
            styleCycleBtn(btnMarginCycle);
        }

        String fontLabel = "系統字型";
        if (rp.fontPath != null && !rp.fontPath.isEmpty()) {
            File f = new File(rp.fontPath);
            if (f.exists()) fontLabel = f.getName().replaceAll("\\.(ttf|otf|ttc)$", "");
        }
        if (fontLabel.length() > 6) fontLabel = fontLabel.substring(0, 6);
        btnFontPick.setText(fontLabel);
        styleOptBtn(btnFontPick, rp.fontPath != null && !rp.fontPath.isEmpty());
        if (btnS2t != null) styleOptBtn(btnS2t, rp.s2t);
        styleOptBtn(btnOverrideCss, rp.overrideCss);
    }

    private String displayText(String s) {
        if (s == null || s.isEmpty() || !rp.s2t) return s != null ? s : "";
        return S2TConverter.convertText(this, s);
    }

    private void saveAndReapplyLayout(boolean reRender) {
        store.saveReaderPrefs(rp);
        applyThemeChrome();
        updateSettingsButtons();
        if (reRender) {
            float keepFrac = (totalPages > 1) ? ((float) currentPage / (float) (totalPages - 1)) : 0f;
            loadSpine(currentSpine, keepFrac, false, "");
        }
    }

    private void applyThemeChrome() {
        rootFrame.setBackgroundColor(Color.WHITE);
        webView.setBackgroundColor(Color.WHITE);
        footerBar.setBackgroundColor(Color.WHITE);
        tvFooterLeft.setTextColor(Color.parseColor("#444444"));
        tvFooterRight.setTextColor(Color.parseColor("#444444"));
    }

    private void showFontPickerDialog() {
        final List<File> fonts = BookStore.listCustomFonts();
        List<String> labels = new ArrayList<>();
        labels.add("系統預設字型");
        for (File f : fonts) labels.add(f.getName());

        if (fonts.isEmpty()) {
            Toast.makeText(this, "將 .ttf / .otf 字型放入平板 /Fonts 資料夾即可選用", Toast.LENGTH_LONG).show();
        }

        new AlertDialog.Builder(this)
                .setTitle("選擇閱讀字型（掃描 /Fonts 資料夾）")
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            rp.fontPath = "";
                        } else {
                            rp.fontPath = fonts.get(which - 1).getAbsolutePath();
                        }
                        saveAndReapplyLayout(true);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void attachNativeTouchNavigation() {
        final GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (epubBook == null || !epubBook.fixedLayout || menuVisible || webView == null) {
                    return false;
                }
                String cbzImg = epubBook.getCbzImagePath(currentSpine);
                if (cbzImg != null && !cbzImg.isEmpty()) {
                    openImageEntry(cbzImg);
                    return true;
                }
                if (currentComicImageUrl != null && currentComicImageUrl.contains("epub.local/")) {
                    openImageFromUrl(currentComicImageUrl);
                    return true;
                }
                WebView.HitTestResult hit = webView.getHitTestResult();
                if (hit != null && hit.getExtra() != null && hit.getExtra().contains("epub.local/")) {
                    openImageFromUrl(hit.getExtra());
                    return true;
                }
                return false;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (webView == null || webView.getWidth() <= 0) return false;
                if (android.os.SystemClock.uptimeMillis() - lastLinkTapMs < 650L) {
                    return true;
                }

                // 1. If user tapped a hyperlink (text OR linked icon like [注]), let DOM link/footnote handler handle it
                WebView.HitTestResult hit = webView.getHitTestResult();
                if (hit != null) {
                    int type = hit.getType();
                    String extra = hit.getExtra();
                    if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE
                            || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                        return false;
                    }
                    if (!epubBook.fixedLayout && type == WebView.HitTestResult.IMAGE_TYPE
                            && extra != null && extra.contains("epub.local/")) {
                        if (!menuVisible) {
                            openImageFromUrl(extra);
                            return true;
                        }
                    }
                }

                // 2. Crisp E-Ink 3-zone tap navigation
                float xr = e.getX() / (float) webView.getWidth();
                if (xr < 0.30f) {
                    handleSideTap(true);
                } else if (xr > 0.70f) {
                    handleSideTap(false);
                } else {
                    setMenuVisible(!menuVisible);
                }
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null || menuVisible) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > Math.abs(dy) && Math.abs(dx) > dp(45)) {
                    // Swipe left (dx < 0) = natural next in LTR, prev in RTL
                    boolean swipeLeft = dx < 0;
                    boolean goNext = isRtlEffective ? !swipeLeft : swipeLeft;
                    if (rp.invertTap) goNext = !goNext;
                    if (goNext) turnNextPage();
                    else turnPrevPage();
                    return true;
                }
                return false;
            }
        });

        webView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                detector.onTouchEvent(event);
                // Block free drag-scrolling in WebView to keep E-Ink page snap crisp
                return event.getActionMasked() == MotionEvent.ACTION_MOVE;
            }
        });
    }

    private void handleSideTap(boolean tapLeft) {
        if (menuVisible) {
            setMenuVisible(false);
            return;
        }
        boolean goNext = isRtlEffective ? tapLeft : !tapLeft;
        if (rp.invertTap) goNext = !goNext;
        if (goNext) turnNextPage();
        else turnPrevPage();
    }

    private void openImageEntry(String entryPath) {
        if (entryPath == null || entryPath.isEmpty()) return;
        Intent i = new Intent(ReaderActivity.this, ImageViewerActivity.class);
        i.putExtra(ImageViewerActivity.EXTRA_BOOK_PATH, bookPath);
        i.putExtra(ImageViewerActivity.EXTRA_ENTRY_PATH, entryPath);
        startActivity(i);
    }

    private void openImageFromUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isEmpty()) return;
        try {
            Uri u = Uri.parse(rawUrl);
            if ("epub.local".equalsIgnoreCase(u.getHost()) && u.getPath() != null) {
                String entryPath = EpubBook.normalizePath(URLDecoder.decode(u.getPath(), "UTF-8"));
                openImageEntry(entryPath);
            }
        } catch (Exception ignored) {
        }
    }

    private void loadSpine(int spineIdx, float restoreFraction, boolean goLastPage, String fragment) {
        if (epubBook == null || spineIdx < 0 || spineIdx >= epubBook.spine.size()) return;
        currentSpine = spineIdx;
        currentPage = 0;
        totalPages = 1;
        pendingRestoreFraction = restoreFraction;
        jumpToLastPageOnLoad = goLastPage;
        pendingFragment = fragment != null ? fragment : "";

        // Determine effective writing mode
        if (epubBook.fixedLayout) {
            isVerticalEffective = false;
            isRtlEffective = "rtl".equalsIgnoreCase(epubBook.pageProgression);
        } else if ("vertical".equals(rp.writingMode)) {
            isVerticalEffective = true;
            isRtlEffective = true;
        } else if ("horizontal".equals(rp.writingMode)) {
            isVerticalEffective = false;
            isRtlEffective = false;
        } else {
            // Auto: follow EPUB spine page-progression-direction
            isVerticalEffective = "rtl".equalsIgnoreCase(epubBook.pageProgression);
            isRtlEffective = isVerticalEffective;
        }

        // Hide WebView completely during chapter load & vertical layout snap
        // (avoids intermediate horizontal flash and extra E-Ink waveform refresh)
        pageLoadedOnce = false;
        currentComicImageUrl = "";
        mainHandler.removeCallbacks(relayoutRunnable);
        mainHandler.removeCallbacks(revealWebViewFallback);
        webView.setVisibility(View.INVISIBLE);
        mainHandler.postDelayed(revealWebViewFallback, 4000);
        EpubBook.SpineItem item = epubBook.spine.get(spineIdx);
        String url = "https://epub.local/" + encodeUrlPath(item.zipPath) + (rp.s2t ? "?s2t=1" : "?s2t=0");
        webView.loadUrl(url);
        updateSettingsButtons();
        updateBookmarkButtonState();
    }

    private void goToPageInCurrentSpine(int pageIdx) {
        if (pageIdx < 0) pageIdx = 0;
        if (pageIdx >= totalPages) pageIdx = totalPages - 1;
        currentPage = pageIdx;
        webView.evaluateJavascript("window.__inkGoPage && window.__inkGoPage(" + pageIdx + ");", null);
        updateFooterAndSeek();
        persistProgress();
    }

    private void turnNextPage() {
        if (currentPage + 1 < totalPages) {
            goToPageInCurrentSpine(currentPage + 1);
        } else if (currentSpine + 1 < epubBook.spine.size()) {
            loadSpine(currentSpine + 1, 0f, false, "");
        } else {
            showBoundaryBanner("已到達全書最末頁 · End of Book");
        }
    }

    private void turnPrevPage() {
        if (currentPage > 0) {
            goToPageInCurrentSpine(currentPage - 1);
        } else if (currentSpine > 0) {
            loadSpine(currentSpine - 1, -1f, true, "");
        } else {
            showBoundaryBanner("已在全書第一頁 · Start of Book");
        }
    }

    private void showBoundaryBanner(String msg) {
        if (tvBoundaryBanner == null) return;
        mainHandler.removeCallbacks(hideBannerRunnable);
        tvBoundaryBanner.setText(msg);
        tvBoundaryBanner.setVisibility(View.VISIBLE);
        mainHandler.postDelayed(hideBannerRunnable, 2200);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_PAGE_DOWN) {
            if (menuVisible) setMenuVisible(false);
            turnNextPage();
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_PAGE_UP) {
            if (menuVisible) setMenuVisible(false);
            turnPrevPage();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (menuVisible) {
            setMenuVisible(false);
            return;
        }
        super.onBackPressed();
    }

    private void setMenuVisible(boolean show) {
        menuVisible = show;
        topOverlay.setVisibility(show ? View.VISIBLE : View.GONE);
        bottomOverlay.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) {
            settingsVisible = false;
            settingsPanel.setVisibility(View.GONE);
            btnSettingsToggle.setText("排版設定");
        } else {
            updateFooterAndSeek();
            updateBookmarkButtonState();
        }
    }

    private void updateFooterAndSeek() {
        if (tvTopTitle != null) tvTopTitle.setText(displayText(epubBook.title));
        String chapTitle = displayText(epubBook.getChapterTitleForSpine(currentSpine));
        tvFooterLeft.setText(chapTitle);

        int spineCount = Math.max(1, epubBook.spine.size());
        float fracInSpine = (totalPages > 1) ? ((float) currentPage / (float) (totalPages - 1)) : 0f;
        int overallPct = Math.round(((currentSpine + fracInSpine) / (float) spineCount) * 100f);
        overallPct = Math.max(0, Math.min(100, overallPct));

        if (epubBook.fixedLayout) {
            if (totalPages == 2) {
                boolean effRtl = isRtlEffective ^ rp.invertTap;
                String halfLabel = (currentPage == 0) ? (effRtl ? "右半" : "左半") : (effRtl ? "左半" : "右半");
                tvFooterRight.setText((currentSpine + 1) + " / " + spineCount + " 頁（" + halfLabel + "）· " + overallPct + "%");
            } else {
                tvFooterRight.setText((currentSpine + 1) + " / " + spineCount + " 頁 · " + overallPct + "%");
            }
        } else {
            tvFooterRight.setText((currentPage + 1) + " / " + totalPages + " 頁 · " + overallPct + "%");
        }

        if (isSeekingProgress) return;

        if (epubBook.fixedLayout) {
            seekPage.setMax(Math.max(1, spineCount - 1));
            seekPage.setProgress(currentSpine);
            tvSeekInfo.setText(chapTitle + "（第 " + (currentSpine + 1) + "/" + spineCount + " 頁 · 全書 " + overallPct + "%）");
        } else if (spineCount == 1) {
            seekPage.setMax(Math.max(1, totalPages - 1));
            seekPage.setProgress(currentPage);
            tvSeekInfo.setText(chapTitle + "（第 " + (currentPage + 1) + "/" + totalPages + " 頁 · 全書 " + overallPct + "%）");
        } else {
            seekPage.setMax(1000);
            int continuousProg = Math.round(((currentSpine + fracInSpine) / (float) spineCount) * 1000f);
            seekPage.setProgress(Math.max(0, Math.min(1000, continuousProg)));
            tvSeekInfo.setText(chapTitle + "（章節 " + (currentSpine + 1) + "/" + spineCount + " · 全書 " + overallPct + "%）");
        }
    }

    private void toggleCurrentBookmark() {
        List<BookStore.Bookmark> list = store.getBookmarks(bookPath);
        float frac = (totalPages > 1) ? ((float) currentPage / (float) (totalPages - 1)) : 0f;
        int foundIdx = findMatchingBookmark(list, currentSpine, frac);
        if (foundIdx >= 0) {
            list.remove(foundIdx);
            store.saveBookmarks(bookPath, list);
            Toast.makeText(this, "已移除此頁書籤", Toast.LENGTH_SHORT).show();
        } else {
            BookStore.Bookmark bm = new BookStore.Bookmark();
            bm.id = String.valueOf(System.currentTimeMillis());
            bm.spineIndex = currentSpine;
            bm.pageFraction = frac;
            bm.chapterTitle = epubBook.getChapterTitleForSpine(currentSpine);
            bm.note = "第 " + (currentPage + 1) + "/" + totalPages + " 頁";
            bm.createdMs = System.currentTimeMillis();
            list.add(0, bm);
            store.saveBookmarks(bookPath, list);
            Toast.makeText(this, "已加入書籤", Toast.LENGTH_SHORT).show();
        }
        updateBookmarkButtonState();
    }

    private int findMatchingBookmark(List<BookStore.Bookmark> list, int spineIdx, float frac) {
        for (int i = 0; i < list.size(); i++) {
            BookStore.Bookmark b = list.get(i);
            if (b.spineIndex == spineIdx && Math.abs(b.pageFraction - frac) < 0.08f) {
                return i;
            }
        }
        return -1;
    }

    private void updateBookmarkButtonState() {
        if (btnBookmark == null) return;
        float frac = (totalPages > 1) ? ((float) currentPage / (float) (totalPages - 1)) : 0f;
        boolean marked = findMatchingBookmark(store.getBookmarks(bookPath), currentSpine, frac) >= 0;
        btnBookmark.setText(marked ? "★已簽" : "☆書籤");
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        if (marked) {
            bg.setColor(COL_ACCENT);
            bg.setStroke(dp(2), Color.parseColor("#8E2B12"));
            btnBookmark.setTextColor(Color.WHITE);
        } else {
            bg.setColor(Color.WHITE);
            bg.setStroke(dp(2), Color.BLACK);
            btnBookmark.setTextColor(Color.BLACK);
        }
        btnBookmark.setBackground(bg);
    }

    private void showTocAndBookmarksDialog() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(12), dp(10), dp(12), dp(10));

        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        final Button tabToc = makeOptBtn("章節目錄 (" + epubBook.toc.size() + ")");
        final List<BookStore.Bookmark> bookmarks = store.getBookmarks(bookPath);
        final Button tabBm = makeOptBtn("我的書籤 (" + bookmarks.size() + ")");
        tabRow.addView(tabToc, weightBtnLp(1f, dp(8)));
        tabRow.addView(tabBm, weightBtnLp(1f, 0));
        container.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));

        final ListView lv = new ListView(this);
        LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(420));
        lvLp.topMargin = dp(8);
        container.addView(lv, lvLp);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(displayText(epubBook.title))
                .setView(container)
                .setNegativeButton("關閉", null)
                .create();

        final Runnable showTocMode = new Runnable() {
            @Override
            public void run() {
                styleOptBtn(tabToc, true);
                styleOptBtn(tabBm, false);
                List<String> items = new ArrayList<>();
                int selIdx = 0;
                for (int i = 0; i < epubBook.toc.size(); i++) {
                    EpubBook.TocItem ti = epubBook.toc.get(i);
                    StringBuilder indent = new StringBuilder();
                    for (int d = 0; d < Math.min(ti.depth, 3); d++) indent.append("　");
                    String prefix = (ti.spineIndex == currentSpine) ? "▶ " : "";
                    if (ti.spineIndex <= currentSpine) selIdx = i;
                    items.add(prefix + indent.toString() + displayText(ti.title));
                }
                lv.setAdapter(new ArrayAdapter<>(ReaderActivity.this, android.R.layout.simple_list_item_1, items));
                lv.setSelection(Math.max(0, selIdx - 2));
                lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                    @Override
                    public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                        EpubBook.TocItem ti = epubBook.toc.get(pos);
                        dlg.dismiss();
                        setMenuVisible(false);
                        loadSpine(ti.spineIndex, 0f, false, ti.fragment);
                    }
                });
                lv.setOnItemLongClickListener(null);
            }
        };

        final Runnable showBmMode = new Runnable() {
            @Override
            public void run() {
                styleOptBtn(tabToc, false);
                styleOptBtn(tabBm, true);
                final List<BookStore.Bookmark> curBms = store.getBookmarks(bookPath);
                List<String> items = new ArrayList<>();
                if (curBms.isEmpty()) {
                    items.add("尚無書籤（可按上方「☆書籤」新增）");
                } else {
                    for (BookStore.Bookmark b : curBms) {
                        items.add("★ " + b.chapterTitle + "  (" + b.note + ")");
                    }
                }
                lv.setAdapter(new ArrayAdapter<>(ReaderActivity.this, android.R.layout.simple_list_item_1, items));
                lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                    @Override
                    public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                        if (curBms.isEmpty()) return;
                        BookStore.Bookmark b = curBms.get(pos);
                        dlg.dismiss();
                        setMenuVisible(false);
                        loadSpine(b.spineIndex, b.pageFraction, false, "");
                    }
                });
                lv.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
                    @Override
                    public boolean onItemLongClick(AdapterView<?> parent, View view, int pos, long id) {
                        if (curBms.isEmpty()) return false;
                        curBms.remove(pos);
                        store.saveBookmarks(bookPath, curBms);
                        tabBm.setText("我的書籤 (" + curBms.size() + ")");
                        updateBookmarkButtonState();
                        run();
                        return true;
                    }
                });
            }
        };

        tabToc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTocMode.run(); }
        });
        tabBm.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showBmMode.run(); }
        });

        showTocMode.run();
        dlg.show();
    }

    private void showSearchDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(10));

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText et = new EditText(this);
        et.setHint("輸入關鍵字搜尋全書…");
        et.setSingleLine(true);
        inputRow.addView(et, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Button btnGo = makeBarBtn("搜尋", true);
        inputRow.addView(btnGo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        box.addView(inputRow);

        final TextView tvCount = new TextView(this);
        tvCount.setTextColor(Color.parseColor("#444444"));
        tvCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvCount.setPadding(0, dp(6), 0, dp(4));
        box.addView(tvCount);

        final ListView lv = new ListView(this);
        box.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340)));

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("全書關鍵字搜尋")
                .setView(box)
                .setNegativeButton("關閉", null)
                .create();

        btnGo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String q = et.getText().toString().trim();
                if (q.isEmpty()) return;
                tvCount.setText("搜尋中…");
                btnGo.setEnabled(false);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final List<EpubBook.SearchHit> hits = searchBookWithS2t(q, 80);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                btnGo.setEnabled(true);
                                tvCount.setText("找到 " + hits.size() + " 筆結果" + (hits.size() >= 80 ? "（顯示前 80 筆）" : ""));
                                List<String> rows = new ArrayList<>();
                                for (EpubBook.SearchHit h : hits) {
                                    rows.add("【" + displayText(h.chapterTitle) + "】\n" + displayText(h.snippet));
                                }
                                lv.setAdapter(new ArrayAdapter<>(ReaderActivity.this, android.R.layout.simple_list_item_1, rows));
                                lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                                    @Override
                                    public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                                        EpubBook.SearchHit hit = hits.get(pos);
                                        dlg.dismiss();
                                        setMenuVisible(false);
                                        loadSpine(hit.spineIndex, hit.approxFraction, false, "");
                                    }
                                });
                            }
                        });
                    }
                }).start();
            }
        });

        dlg.show();
    }

    private List<EpubBook.SearchHit> searchBookWithS2t(String query, int maxResults) {
        if (!rp.s2t) {
            return epubBook.searchText(query, maxResults);
        }
        List<EpubBook.SearchHit> hits = new ArrayList<>();
        String qTrad = S2TConverter.convertText(this, query.trim()).toLowerCase(Locale.US);
        for (int i = 0; i < epubBook.spine.size() && hits.size() < maxResults; i++) {
            try {
                String html = epubBook.readEntryText(epubBook.spine.get(i).zipPath);
                if (html == null || html.isEmpty()) continue;
                String plain = S2TConverter.convertText(this, EpubBook.stripHtmlToPlainText(html));
                if (plain.isEmpty()) continue;
                String pLower = plain.toLowerCase(Locale.US);
                int pos = 0;
                int hitsInChap = 0;
                String chapTitle = epubBook.getChapterTitleForSpine(i);
                while (hits.size() < maxResults && hitsInChap < 5) {
                    int found = pLower.indexOf(qTrad, pos);
                    if (found < 0) break;
                    int s = Math.max(0, found - 22);
                    int e = Math.min(plain.length(), found + qTrad.length() + 36);
                    String snip = (s > 0 ? "…" : "") + plain.substring(s, e).trim() + (e < plain.length() ? "…" : "");
                    float frac = plain.length() > 0 ? ((float) found / (float) plain.length()) : 0f;
                    hits.add(new EpubBook.SearchHit(i, chapTitle, snip, frac));
                    pos = found + qTrad.length();
                    hitsInChap++;
                }
            } catch (Exception ignored) {
            }
        }
        return hits;
    }

    private class EpubWebViewClient extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri == null) return null;
            String host = uri.getHost();
            if ("epub.local".equalsIgnoreCase(host)) {
                String path = uri.getPath();
                if (path == null) return null;
                try {
                    path = URLDecoder.decode(path, "UTF-8");
                } catch (Exception ignored) {
                }
                if ("/__ink_font__".equals(path)) {
                    if (rp.fontPath != null && !rp.fontPath.isEmpty()) {
                        File f = new File(rp.fontPath);
                        if (f.exists() && f.isFile()) {
                            try {
                                File usable = FontSanitizer.getUsableFontFile(ReaderActivity.this, f);
                                java.util.Map<String, String> hdrs = new java.util.HashMap<>();
                                hdrs.put("Access-Control-Allow-Origin", "*");
                                hdrs.put("Cache-Control", "public, max-age=31536000, immutable");
                                return new WebResourceResponse(
                                        EpubBook.guessMimeType(usable.getName()),
                                        null,
                                        200,
                                        "OK",
                                        hdrs,
                                        new FileInputStream(usable));
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                }
                path = EpubBook.normalizePath(path);
                try {
                    String mime = EpubBook.guessMimeType(path);
                    boolean isHtmlDoc = "application/xhtml+xml".equals(mime) || "text/html".equals(mime);
                    if (isHtmlDoc && !epubBook.fixedLayout) {
                        String html = epubBook.readEntryText(path);
                        if (html != null) {
                            if (rp.s2t) {
                                html = S2TConverter.convertHtml(ReaderActivity.this, html);
                            }
                            html = injectBootCss(html, isVerticalEffective);
                            byte[] outBytes = html.getBytes("UTF-8");
                            java.util.Map<String, String> hdrs = new java.util.HashMap<>();
                            hdrs.put("Cache-Control", "no-store");
                            return new WebResourceResponse("text/html", "UTF-8", 200, "OK", hdrs, new ByteArrayInputStream(outBytes));
                        }
                    }
                    InputStream is = epubBook.openEntryStream(path);
                    if (is != null) {
                        if ("application/xhtml+xml".equals(mime)) {
                            mime = "text/html";
                        }
                        String enc = (mime.startsWith("text/") || mime.contains("xml") || mime.contains("javascript"))
                                ? "UTF-8" : null;
                        if (isHtmlDoc) {
                            java.util.Map<String, String> hdrs = new java.util.HashMap<>();
                            hdrs.put("Cache-Control", "no-store");
                            return new WebResourceResponse(mime, enc, 200, "OK", hdrs, is);
                        }
                        return new WebResourceResponse(mime, enc, is);
                    }
                } catch (Exception ignored) {
                }
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
            } else if ("fonts.local".equalsIgnoreCase(host)) {
                if (rp.fontPath != null && !rp.fontPath.isEmpty()) {
                    File f = new File(rp.fontPath);
                    if (f.exists() && f.isFile()) {
                        try {
                            return new WebResourceResponse(EpubBook.guessMimeType(f.getName()), null, new FileInputStream(f));
                        } catch (Exception ignored) {
                        }
                    }
                }
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
            }
            // Block all external network requests (100% offline, zero radio/DNS wakeups)
            return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri != null && "epub.local".equalsIgnoreCase(uri.getHost())) {
                lastLinkTapMs = android.os.SystemClock.uptimeMillis();
                navigateToResolvedLink(uri.toString(), uri.getFragment());
            }
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            pageLoadedOnce = true;
            injectPaginationEngine();
        }
    }

    private void injectPaginationEngine() {
        String bgHex = "#FFFFFF";
        String fgHex = "#000000";

        String customFontCss = "";
        String customFontVer = "";
        String fontFamilyVal = "serif";
        String forceFontCss = "";
        boolean isRubyFont = false;
        if (rp.fontPath != null && !rp.fontPath.isEmpty() && new File(rp.fontPath).exists()) {
            customFontVer = String.valueOf(Math.abs(rp.fontPath.hashCode()));
            customFontCss = "@font-face { font-family: InkCustomFont; src: url(https://epub.local/__ink_font__?v=" + customFontVer + "); font-display: swap; } ";
            fontFamilyVal = "InkCustomFont, serif";
            forceFontCss = "body,body *,#ink-stage,#ink-stage *{font-family:InkCustomFont,serif!important;}";
            String fl = new File(rp.fontPath).getName().toLowerCase(Locale.US);
            if (fl.contains("bpmf") || fl.contains("zhuyin") || fl.contains("bopomofo")
                    || fl.contains("注音") || fl.contains("破音")) {
                isRubyFont = true;
            }
        }

        String imp = rp.overrideCss ? " !important" : "";
        String boldCss = rp.boldText
                ? "body,body *, #ink-stage, #ink-stage *{font-weight:700!important;font-synthesis:weight!important;}"
                : "";
        String lineHeightVal = String.format(Locale.US, "%.2f", rp.lineHeightPct / 100.0);

        String js;
        if (epubBook.fixedLayout) {
            boolean effRtl = isRtlEffective ^ rp.invertTap;
            String splitThresh = (rp.comicSplitMode == 1) ? "1.2" : ((rp.comicSplitMode == 2) ? "1.05" : "0");
            js = "(function(){"
                    + "var vp=document.querySelector('meta[name=\"viewport\"]');"
                    + "if(!vp){vp=document.createElement('meta');vp.name='viewport';document.head.appendChild(vp);}"
                    + "vp.content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no';"
                    + "var bt=document.getElementById('ink-boot'); if(bt) bt.remove();"
                    + "var st=document.getElementById('ink-style'); if(st) st.remove();"
                    + "st=document.createElement('style'); st.id='ink-style';"
                    + "st.textContent='*{animation:none!important;transition:none!important;} html,body{margin:0!important;padding:0!important;width:100vw!important;height:100vh!important;overflow:hidden!important;background:" + bgHex + "!important;display:flex!important;align-items:center!important;justify-content:center!important;} body>div,body>center{max-width:100vw!important;max-height:100vh!important;margin:0!important;padding:0!important;display:flex!important;align-items:center!important;justify-content:center!important;} svg,img,canvas{max-width:100vw!important;max-height:100vh!important;width:auto!important;height:auto!important;object-fit:contain!important;}';"
                    + "document.head.appendChild(st);"
                    + "var oldCv=document.getElementById('ink-split-canvas'); if(oldCv) oldCv.remove();"
                    + "var thresh=" + splitThresh + ";"
                    + "var effRtl=" + (effRtl ? "true" : "false") + ";"
                    + "var jumpLast=" + (jumpToLastPageOnLoad ? "true" : "false") + ";"
                    + "var restFrac=" + Math.max(-1f, pendingRestoreFraction) + ";"
                    + "var done=false;"
                    + "function finishSingle(){"
                    + "  if(done) return; done=true;"
                    + "  window.__inkGoPage=function(p){};"
                    + "  AndroidBridge.onLayoutReady(1, 0);"
                    + "}"
                    + "function applyImage(srcImg){"
                    + "  if(done) return;"
                    + "  var nw=srcImg.naturalWidth||0, nh=srcImg.naturalHeight||0;"
                    + "  if(srcImg.src){ AndroidBridge.setCurrentComicImageUrl(srcImg.src); }"
                    + "  if(thresh>0 && nw>0 && nh>0 && (nw/nh)>=thresh){"
                    + "    done=true;"
                    + "    var kids=Array.prototype.slice.call(document.body.children);"
                    + "    for(var i=0;i<kids.length;i++){ kids[i].style.setProperty('display','none','important'); }"
                    + "    var halfW=Math.floor(nw/2);"
                    + "    var remW=nw-halfW;"
                    + "    var maxDim=2400;"
                    + "    var sc=Math.min(1, maxDim/Math.max(remW, nh));"
                    + "    var cw=Math.max(1, Math.round(halfW*sc));"
                    + "    var ch=Math.max(1, Math.round(nh*sc));"
                    + "    var cv=document.createElement('canvas'); cv.id='ink-split-canvas';"
                    + "    cv.width=cw; cv.height=ch;"
                    + "    cv.style.cssText='display:block!important;max-width:100vw!important;max-height:100vh!important;width:auto!important;height:auto!important;object-fit:contain!important;';"
                    + "    document.body.appendChild(cv);"
                    + "    var ctx=cv.getContext('2d');"
                    + "    function drawHalf(p){"
                    + "      var showRight=effRtl ? (p===0) : (p===1);"
                    + "      var sx=showRight ? halfW : 0;"
                    + "      var sw=showRight ? remW : halfW;"
                    + "      ctx.fillStyle='#FFFFFF'; ctx.fillRect(0,0,cw,ch);"
                    + "      ctx.drawImage(srcImg, sx, 0, sw, nh, 0, 0, cw, ch);"
                    + "    }"
                    + "    window.__inkGoPage=function(p){ drawHalf(p?1:0); };"
                    + "    var sp=jumpLast ? 1 : ((restFrac>=0.5) ? 1 : 0);"
                    + "    drawHalf(sp);"
                    + "    AndroidBridge.onLayoutReady(2, sp);"
                    + "  }else{"
                    + "    finishSingle();"
                    + "  }"
                    + "}"
                    + "var img=document.querySelector('img');"
                    + "if(img){"
                    + "  if(img.complete && img.naturalWidth>0){ applyImage(img); }"
                    + "  else{"
                    + "    img.addEventListener('load', function(){ applyImage(img); }, {once:true});"
                    + "    img.addEventListener('error', function(){ finishSingle(); }, {once:true});"
                    + "    setTimeout(finishSingle, 2500);"
                    + "  }"
                    + "}else{"
                    + "  var svgImg=document.querySelector('svg image');"
                    + "  var href=svgImg ? (svgImg.getAttribute('href') || svgImg.getAttribute('xlink:href') || '') : '';"
                    + "  if(href){"
                    + "    var tmp=new Image();"
                    + "    tmp.onload=function(){ applyImage(tmp); };"
                    + "    tmp.onerror=function(){ finishSingle(); };"
                    + "    tmp.src=href;"
                    + "    setTimeout(finishSingle, 2500);"
                    + "  }else{ finishSingle(); }"
                    + "}"
                    + "})();";
        } else {
            int fontPx = rp.fontSizeSp;
            int marginPx = rp.marginDp;
            int paraPx = Math.round(fontPx * (rp.paraSpacePct / 100.0f));
            int indentEm = Math.max(0, Math.min(2, rp.textIndentEm));
            String letterSpaceCss = String.format(Locale.US, "%.2fem", rp.letterSpacePct / 100.0);
            float dens = getResources().getDisplayMetrics().density;
            int exactCssW = (webView != null && webView.getWidth() > 0 && dens > 0f)
                    ? Math.max(100, (int) Math.floor(webView.getWidth() / dens)) : 0;
            int exactCssH = (webView != null && webView.getHeight() > 0 && dens > 0f)
                    ? Math.max(100, (int) Math.floor(webView.getHeight() / dens)) : 0;
            String fragJs = pendingFragment.replace("\\", "\\\\").replace("'", "\\'");
            js = "(function(){"
                    + "var vp=document.querySelector('meta[name=\"viewport\"]');"
                    + "if(!vp){vp=document.createElement('meta');vp.name='viewport';document.head.appendChild(vp);}"
                    + "vp.content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no';"
                    + "var W=" + exactCssW + " || Math.floor(window.innerWidth || document.documentElement.clientWidth);"
                    + "var H=" + exactCssH + " || Math.floor(window.innerHeight || document.documentElement.clientHeight);"
                    + "var vert=" + (isVerticalEffective ? "true" : "false") + ";"
                    + "var m=" + marginPx + ";"
                    + "var fpx=" + fontPx + ";"
                    + "var lh=" + lineHeightVal + ";"
                    + "var paraPx=" + paraPx + ";"
                    + "var indEm=" + indentEm + ";"
                    + "var lsp=\"" + letterSpaceCss + "\";"
                    + "var fst=document.getElementById('ink-font-style');"
                    + "var fver=\"" + customFontVer + "\";"
                    + "var fcss=\"" + customFontCss + "\";"
                    + "if(!fcss){ if(fst) fst.remove(); }"
                    + "else if(!fst || fst.getAttribute('data-ver')!==fver){"
                    + "  if(fst) fst.remove();"
                    + "  fst=document.createElement('style'); fst.id='ink-font-style'; fst.setAttribute('data-ver', fver);"
                    + "  fst.textContent=fcss; document.head.appendChild(fst);"
                    + "}"
                    + "var st=document.getElementById('ink-style'); if(st) st.remove();"
                    + "st=document.createElement('style'); st.id='ink-style';"
                    + "var baseCss='';"
                    + "var extraImp=\"" + imp + "\";"
                    + "var ovCss=" + (rp.overrideCss ? "true" : "false") + ";"
                    + "var stride=W;"
                    + "var sideMaskW=m;"
                    + "if(!vert){"
                    + "  var colW=Math.max(120, W-2*m);"
                    + "  stride=W;"
                    + "  st.textContent=baseCss"
                    + "    +'*{animation:none!important;transition:none!important;}'"
                    + "    +'html{height:'+H+'px!important;width:100vw!important;overflow:hidden!important;background:" + bgHex + "!important;color:" + fgHex + "!important;margin:0!important;padding:0!important;font-size:'+fpx+'px!important;}'"
                    + "    +'body{margin:0!important;padding:'+m+'px '+m+'px!important;width:'+W+'px!important;height:'+H+'px!important;box-sizing:border-box!important;overflow:visible!important;'"
                    + "    +'column-width:'+colW+'px!important;column-gap:'+(2*m)+'px!important;column-fill:auto!important;'"
                    + "    +'font-size:'+fpx+'px!important;line-height:'+lh+extraImp+';letter-spacing:'+lsp+'!important;font-family:" + fontFamilyVal + "'+extraImp+';background:" + bgHex + "!important;color:" + fgHex + "'+extraImp+';writing-mode:horizontal-tb!important;}'"
                    + "    +'p{margin-top:0!important;margin-bottom:'+paraPx+'px!important;line-height:'+lh+'!important;letter-spacing:'+lsp+'!important;text-indent:'+indEm+'em!important;}'"
                    + "    +'body,body *{overflow-wrap:anywhere!important;word-wrap:break-word!important;}'"
                    + "    +'p,div,h1,h2,h3,h4,blockquote,li,pre,code{max-width:100%!important;box-sizing:border-box!important;}'"
                    + "    +'pre{white-space:pre-wrap!important;}'"
                    + "    +(ovCss?'body *{font-family:" + fontFamilyVal + "!important;font-size:inherit!important;line-height:inherit!important;color:" + fgHex + "!important;background-color:transparent!important;}':'')"
                    + "    +'" + forceFontCss + "'"
                    + "    +'" + boldCss + "'"
                    + "    +'img,svg{max-width:'+colW+'px!important;max-height:'+(H-2*m-12)+'px!important;height:auto!important;object-fit:contain!important;break-inside:avoid!important;}';"
                    + "}else{"
                    + "  var isRuby=" + (isRubyFont ? "true" : "false") + ";"
                    + "  var rubyL=isRuby ? Math.round(fpx * 0.35) : 0;"
                    + "  var rubyR=isRuby ? Math.round(fpx * 0.42) : 0;"
                    + "  var lineStep=Math.max(20, Math.round(fpx * Math.max(lh, isRuby ? 1.95 : lh)));"
                    + "  st.textContent=baseCss"
                    + "    +'*{animation:none!important;transition:none!important;}'"
                    + "    +'html,body{height:'+H+'px!important;width:'+W+'px!important;overflow:hidden!important;background:" + bgHex + "!important;color:" + fgHex + "!important;margin:0!important;padding:0!important;writing-mode:horizontal-tb!important;font-size:'+fpx+'px!important;}'"
                    + "    +'#ink-stage{position:absolute!important;top:0!important;right:0!important;height:'+H+'px!important;min-width:'+W+'px!important;box-sizing:border-box!important;padding:'+m+'px '+m+'px!important;margin:0!important;overflow:visible!important;'"
                    + "    +'writing-mode:vertical-rl!important;-webkit-writing-mode:vertical-rl!important;'"
                    + "    +'font-size:'+fpx+'px!important;line-height:'+lineStep+'px'+extraImp+';letter-spacing:'+lsp+'!important;font-family:" + fontFamilyVal + "'+extraImp+';background:" + bgHex + "!important;color:" + fgHex + "'+extraImp+';}'"
                    + "    +'#ink-stage p{margin-top:0!important;margin-bottom:0!important;margin-right:0!important;margin-left:'+paraPx+'px!important;line-height:'+lineStep+'px!important;letter-spacing:'+lsp+'!important;text-indent:'+indEm+'em!important;}'"
                    + "    +'#ink-stage,#ink-stage *{overflow-wrap:anywhere!important;word-wrap:break-word!important;}'"
                    + "    +'#ink-stage pre{white-space:pre-wrap!important;}'"
                    + "    +(ovCss?'#ink-stage *{font-family:" + fontFamilyVal + "!important;font-size:inherit!important;line-height:'+lineStep+'px!important;color:" + fgHex + "!important;background-color:transparent!important;}':'')"
                    + "    +'" + forceFontCss + "'"
                    + "    +'" + boldCss + "'"
                    + "    +'#ink-stage div,#ink-stage h1,#ink-stage h2,#ink-stage h3,#ink-stage h4{margin-top:0!important;margin-bottom:0!important;}'"
                    + "    +'#ink-stage img,#ink-stage svg{max-width:'+(W-2*m)+'px!important;max-height:'+(H-2*m-12)+'px!important;height:auto!important;object-fit:contain!important;}';"
                    + "}"
                    + "document.head.appendChild(st);"
                    + "document.body.style.transform='';"
                    + "var endMk=document.getElementById('ink-end'); if(endMk) endMk.remove();"
                    + "var ml=document.getElementById('ink-ml'); if(ml) ml.remove();"
                    + "var mr=document.getElementById('ink-mr'); if(mr) mr.remove();"
                    + "var stage=document.getElementById('ink-stage');"
                    + "if(!vert){"
                    + "  if(stage){ while(stage.firstChild){ document.body.insertBefore(stage.firstChild, stage); } stage.remove(); stage=null; }"
                    + "  endMk=document.createElement('span'); endMk.id='ink-end'; endMk.textContent='\\u200B'; document.body.appendChild(endMk);"
                    + "}else{"
                    + "  if(!stage){"
                    + "    stage=document.createElement('div'); stage.id='ink-stage';"
                    + "    while(document.body.firstChild){ stage.appendChild(document.body.firstChild); }"
                    + "    document.body.appendChild(stage);"
                    + "  }"
                    + "  stage.style.transform='';"
                    + "  ml=document.createElement('div'); ml.id='ink-ml';"
                    + "  ml.style.cssText='position:fixed!important;top:0!important;left:0!important;height:'+H+'px!important;width:'+m+'px!important;background:" + bgHex + "!important;pointer-events:none!important;z-index:99999!important;margin:0!important;padding:0!important;border:0!important;';"
                    + "  mr=document.createElement('div'); mr.id='ink-mr';"
                    + "  mr.style.cssText='position:fixed!important;top:0!important;left:'+(W-m+1)+'px!important;height:'+H+'px!important;width:'+(m+120)+'px!important;background:" + bgHex + "!important;pointer-events:none!important;z-index:99999!important;margin:0!important;padding:0!important;border:0!important;';"
                    + "  document.body.appendChild(ml); document.body.appendChild(mr);"
                    + "}"
                    + "var __inkGen=(window.__inkGen||0)+1; window.__inkGen=__inkGen;"
                    + "var __inkCurPage=0;"
                    + "var __inkCurTx=0;"
                    + "var __inkTotal=1;"
                    + "var __inkHasMeasured=false;"
                    + "function __inkFindAnchor(frag){"
                    + "  if(!frag) return null;"
                    + "  var el=document.getElementById(frag);"
                    + "  if(!el){ try{ el=document.querySelector('[aid=\"'+frag.replace(/\"/g,'\\\\\"')+'\"]') || document.querySelector('[name=\"'+frag.replace(/\"/g,'\\\\\"')+'\"]'); }catch(e){} }"
                    + "  return el;"
                    + "}"
                    + "if(!window.__inkLinkHooked){"
                    + "  window.__inkLinkHooked=true;"
                    + "  document.addEventListener('click', function(ev){"
                    + "    var t=ev.target;"
                    + "    var a=(t && t.closest) ? t.closest('a[href]') : null;"
                    + "    if(!a) return;"
                    + "    var rawHref=a.getAttribute('href')||'';"
                    + "    if(!rawHref || rawHref.indexOf('javascript:')===0) return;"
                    + "    ev.preventDefault(); ev.stopPropagation();"
                    + "    var fullUrl=a.href || rawHref;"
                    + "    var hIdx=fullUrl.indexOf('#');"
                    + "    var frag='';"
                    + "    if(hIdx>=0){ try{ frag=decodeURIComponent(fullUrl.substring(hIdx+1)); }catch(e){ frag=fullUrl.substring(hIdx+1); } }"
                    + "    var cls=(a.className||'').toLowerCase();"
                    + "    var epT=(a.getAttribute('epub:type')||a.getAttribute('role')||'').toLowerCase();"
                    + "    var aTxt=(a.textContent||'').trim();"
                    + "    var isBack=/^(fnref|noteref|ref|back)/i.test(frag) || (a.closest && !!a.closest('aside, .duokan-footnote-item, .footnote, .footnotes'));"
                    + "    var isFn=!isBack && (cls.indexOf('footnote')>=0 || cls.indexOf('noteref')>=0 || epT.indexOf('noteref')>=0 || (a.closest && !!a.closest('sup')) || /^(fn|note|ftn|foot|endnote|zhushi|zhu)[0-9_\\-]/i.test(frag));"
                    + "    var noteTxt='';"
                    + "    var curBase=window.location.href.split('#')[0].split('?')[0];"
                    + "    var tgtBase=fullUrl.split('#')[0].split('?')[0];"
                    + "    if(isFn && frag && curBase===tgtBase){"
                    + "      var el=__inkFindAnchor(frag);"
                    + "      if(el){"
                    + "        var raw=(el.innerText||el.textContent||'').replace(/[\\u200B-\\u200D\\uFEFF]/g,'').replace(/\\s+/g,' ').trim();"
                    + "        if(raw.length>0 && raw.length<=1600) noteTxt=raw;"
                    + "      }"
                    + "    }"
                    + "    AndroidBridge.onLinkClicked(fullUrl, frag, isFn, noteTxt);"
                    + "  }, true);"
                    + "}"
                    + "function __inkMeasure(fromFontReady){"
                    + "  if(__inkGen !== window.__inkGen) return;"
                    + "  if(__inkHasMeasured && !fromFontReady) return;"
                    + "  var prevFrac=(__inkHasMeasured && __inkTotal > 1) ? (__inkCurPage / (__inkTotal - 1)) : -1;"
                    + "  __inkHasMeasured=true;"
                    + "  if(stage) stage.style.transform='';"
                    + "  var total=1;"
                    + "  var vPages=null;"
                    + "  if(!vert){"
                    + "    var maxRight=W;"
                    + "    if(endMk){ var er=endMk.getBoundingClientRect(); if(er && er.right>0) maxRight=Math.max(maxRight, er.right); }"
                    + "    maxRight=Math.max(maxRight, document.body.scrollWidth);"
                    + "    total=Math.max(1, Math.floor((maxRight-m-1)/stride)+1);"
                    + "    window.__inkGoPage=function(p){"
                    + "      if(p<0) p=0; if(p>=total) p=total-1;"
                    + "      __inkCurPage=p;"
                    + "      document.body.style.transform='translateX('+(-p*stride)+'px)';"
                    + "    };"
                    + "  }else{"
                    + "    var bands=[];"
                    + "    var tw=document.createTreeWalker(stage, NodeFilter.SHOW_TEXT, null, false);"
                    + "    var rng=document.createRange();"
                    + "    var nd;"
                    + "    while((nd=tw.nextNode())){"
                    + "      if(!nd.nodeValue || !nd.nodeValue.trim()) continue;"
                    + "      rng.selectNodeContents(nd);"
                    + "      var rects=rng.getClientRects();"
                    + "      for(var ri=0;ri<rects.length;ri++){"
                    + "        var rr=rects[ri];"
                    + "        if(rr.width>=2 && rr.height>=2){ bands.push({l:rr.left, r:rr.right}); }"
                    + "      }"
                    + "    }"
                    + "    var imgs=stage.querySelectorAll('img,svg');"
                    + "    for(var ii=0;ii<imgs.length;ii++){"
                    + "      var ir=imgs[ii].getBoundingClientRect();"
                    + "      if(ir.width>=4 && ir.height>=4){ bands.push({l:ir.left, r:ir.right}); }"
                    + "    }"
                    + "    bands.sort(function(a,b){ return b.r - a.r; });"
                    + "    var cols=[];"
                    + "    for(var bi=0;bi<bands.length;bi++){"
                    + "      var b=bands[bi];"
                    + "      if(cols.length===0){ cols.push({l:b.l, r:b.r}); }"
                    + "      else{"
                    + "        var last=cols[cols.length-1];"
                    + "        var overlap=Math.min(b.r, last.r) - Math.max(b.l, last.l);"
                    + "        var minW=Math.min(b.r - b.l, last.r - last.l);"
                    + "        if(overlap > Math.max(4, minW * 0.45)){"
                    + "          if(b.l < last.l) last.l=b.l; if(b.r > last.r) last.r=b.r;"
                    + "        }else{ cols.push({l:b.l, r:b.r}); }"
                    + "      }"
                    + "    }"
                    + "    vPages=[];"
                    + "    var availW=Math.max(80, W - 2*m - rubyL - rubyR);"
                    + "    var ci=0;"
                    + "    while(ci<cols.length){"
                    + "      var pR=cols[ci].r, pL=cols[ci].l;"
                    + "      var rColW=cols[ci].r - cols[ci].l;"
                    + "      var lColW=rColW;"
                    + "      ci++;"
                    + "      while(ci<cols.length && (pR - cols[ci].l) <= availW){"
                    + "        if(cols[ci].l < pL){ pL=cols[ci].l; lColW=cols[ci].r - cols[ci].l; }"
                    + "        ci++;"
                    + "      }"
                    + "      vPages.push({r:pR, l:pL, rColW:rColW, lColW:lColW});"
                    + "    }"
                    + "    if(vPages.length===0){ vPages.push({r:W-m-rubyR, l:m+rubyL, rColW:fpx, lColW:fpx}); }"
                    + "    total=vPages.length;"
                    + "    window.__inkGoPage=function(p){"
                    + "      if(p<0) p=0; if(p>=total) p=total-1;"
                    + "      __inkCurPage=p;"
                    + "      var pg=vPages[p];"
                    + "      var curRubyL=isRuby ? Math.round(Math.max(fpx, pg.lColW) * 0.35) : 0;"
                    + "      var curRubyR=isRuby ? Math.round(Math.max(fpx, pg.rColW) * 0.42) : 0;"
                    + "      var pageW=Math.max(0, pg.r - pg.l);"
                    + "      var slack=Math.max(0, availW - pageW);"
                    + "      var padR=(pageW > availW * 0.60) ? (m + curRubyR + Math.floor(slack / 2)) : (m + curRubyR);"
                    + "      var tx=Math.round((W - padR) - pg.r);"
                    + "      __inkCurTx=tx;"
                    + "      stage.style.transform='translateX('+tx+'px)';"
                    + "      var visL=pg.l + tx;"
                    + "      var visR=pg.r + tx;"
                    + "      if(ml){"
                    + "        if(p >= total - 1){ ml.style.setProperty('width', '0px', 'important'); }"
                    + "        else{"
                    + "          var nextPg=vPages[p + 1];"
                    + "          var nextR=nextPg.r + tx;"
                    + "          var nxtRubyR=isRuby ? Math.round(Math.max(fpx, nextPg.rColW) * 0.42) : 0;"
                    + "          var lSafeMax=Math.floor(visL - curRubyL) - 2;"
                    + "          var lNeedMin=Math.ceil(nextR + nxtRubyR) + 2;"
                    + "          var lWidth=(lNeedMin <= lSafeMax) ? Math.round((lNeedMin + lSafeMax) / 2) : Math.round(((nextR + nxtRubyR) + (visL - curRubyL)) / 2);"
                    + "          ml.style.setProperty('width', Math.max(0, lWidth)+'px', 'important');"
                    + "        }"
                    + "      }"
                    + "      if(mr){"
                    + "        if(p <= 0){ mr.style.setProperty('left', (W + 10)+'px', 'important'); }"
                    + "        else{"
                    + "          var prevPg=vPages[p - 1];"
                    + "          var prevL=prevPg.l + tx;"
                    + "          var prvRubyL=isRuby ? Math.round(Math.max(fpx, prevPg.lColW) * 0.35) : 0;"
                    + "          var rNeedMin=Math.ceil(visR + curRubyR) + 2;"
                    + "          var rSafeMax=Math.floor(prevL - prvRubyL) - 2;"
                    + "          var rStart=(rNeedMin <= rSafeMax) ? Math.round((rNeedMin + rSafeMax) / 2) : Math.round(((visR + curRubyR) + (prevL - prvRubyL)) / 2);"
                    + "          if(rStart < Math.ceil(visR) + 1){ rStart=Math.ceil(visR) + 1; }"
                    + "          mr.style.setProperty('left', rStart+'px', 'important');"
                    + "        }"
                    + "      }"
                    + "    };"
                    + "  }"
                    + "  __inkTotal=total;"
                    + "  window.__inkGoToFragment=function(f){"
                    + "    var el=__inkFindAnchor(f);"
                    + "    if(!el) return -1;"
                    + "    var rc=el.getBoundingClientRect();"
                    + "    var targetPage=__inkCurPage;"
                    + "    if(!vert){"
                    + "      var absLeft=rc.left + (__inkCurPage * stride);"
                    + "      targetPage=Math.max(0,Math.min(total-1,Math.floor(absLeft/stride)));"
                    + "    }else if(vPages){"
                    + "      var absRight=rc.right - __inkCurTx;"
                    + "      for(var pi=0;pi<vPages.length;pi++){ if(absRight >= vPages[pi].l - 2){ targetPage=pi; break; } }"
                    + "    }"
                    + "    window.__inkGoPage(targetPage);"
                    + "    AndroidBridge.onPageSnapped(targetPage);"
                    + "    return targetPage;"
                    + "  };"
                    + "  var startPage=0;"
                    + "  var frag='" + fragJs + "';"
                    + "  if(prevFrac >= 0){"
                    + "    startPage=Math.max(0,Math.min(total-1,Math.round(prevFrac*(total-1))));"
                    + "  }else if(frag){"
                    + "    var el=__inkFindAnchor(frag);"
                    + "    if(el){"
                    + "      var rc=el.getBoundingClientRect();"
                    + "      if(!vert){ startPage=Math.max(0,Math.min(total-1,Math.floor(rc.left/stride))); }"
                    + "      else if(vPages){"
                    + "        for(var pi=0;pi<vPages.length;pi++){ if(rc.right >= vPages[pi].l - 2){ startPage=pi; break; } }"
                    + "      }"
                    + "    }"
                    + "  }else if(" + (jumpToLastPageOnLoad ? "true" : "false") + "){"
                    + "    startPage=total-1;"
                    + "  }else if(" + (pendingRestoreFraction >= 0f ? "true" : "false") + "){"
                    + "    startPage=Math.max(0,Math.min(total-1,Math.round(" + Math.max(0f, pendingRestoreFraction) + "*(total-1))));"
                    + "  }"
                    + "  window.__inkGoPage(startPage);"
                    + "  var bt=document.getElementById('ink-boot'); if(bt) bt.remove();"
                    + "  AndroidBridge.onLayoutReady(total, startPage);"
                    + "}"
                    + "if(document.fonts && document.fonts.ready){"
                    + "  document.fonts.ready.then(function(){ setTimeout(function(){ __inkMeasure(true); }, 60); });"
                    + "  setTimeout(function(){ __inkMeasure(false); }, 3500);"
                    + "}else{ setTimeout(function(){ __inkMeasure(true); }, 80); }"
                    + "})();";
        }
        webView.evaluateJavascript(js, null);
    }

    private class JsBridge {
        @JavascriptInterface
        public void onLayoutReady(final int pages, final int startPage) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    mainHandler.removeCallbacks(revealWebViewFallback);
                    totalPages = Math.max(1, pages);
                    currentPage = Math.max(0, Math.min(totalPages - 1, startPage));
                    pendingRestoreFraction = -1f;
                    jumpToLastPageOnLoad = false;
                    pendingFragment = "";
                    webView.setAlpha(1.0f);
                    webView.setVisibility(View.VISIBLE);
                    updateFooterAndSeek();
                    updateBookmarkButtonState();
                    persistProgress();
                }
            });
        }

        @JavascriptInterface
        public void toggleMenu() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    setMenuVisible(!menuVisible);
                }
            });
        }

        @JavascriptInterface
        public void onTapSide(final String side) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    handleSideTap("left".equals(side));
                }
            });
        }

        @JavascriptInterface
        public void openImage(final String rawUrl) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    openImageFromUrl(rawUrl);
                }
            });
        }

        @JavascriptInterface
        public void setCurrentComicImageUrl(final String rawUrl) {
            currentComicImageUrl = (rawUrl != null) ? rawUrl : "";
        }

        @JavascriptInterface
        public void onPageSnapped(final int pageIdx) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (pageIdx >= 0 && pageIdx < totalPages) {
                        currentPage = pageIdx;
                        updateFooterAndSeek();
                        persistProgress();
                    }
                }
            });
        }

        @JavascriptInterface
        public void onLinkClicked(final String resolvedUrl, final String fragment, final boolean isFootnote, final String inlineNoteText) {
            lastLinkTapMs = android.os.SystemClock.uptimeMillis();
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    handleLinkClick(resolvedUrl, fragment, isFootnote, inlineNoteText);
                }
            });
        }
    }

    private void handleLinkClick(final String resolvedUrl, final String fragment, boolean isFootnote, String inlineNoteText) {
        if (menuVisible) setMenuVisible(false);
        String note = (inlineNoteText != null) ? inlineNoteText.trim() : "";
        if (isFootnote && note.isEmpty() && fragment != null && !fragment.isEmpty()) {
            note = extractCrossChapterFootnote(resolvedUrl, fragment);
        }
        if (isFootnote && !note.isEmpty()) {
            showFootnoteDialog(note, resolvedUrl, fragment);
            return;
        }
        navigateToResolvedLink(resolvedUrl, fragment);
    }

    private String extractCrossChapterFootnote(String resolvedUrl, String fragment) {
        if (epubBook == null || resolvedUrl == null || fragment == null || fragment.isEmpty()) return "";
        try {
            Uri uri = Uri.parse(resolvedUrl);
            if (!"epub.local".equalsIgnoreCase(uri.getHost()) || uri.getPath() == null) return "";
            String p = EpubBook.normalizePath(URLDecoder.decode(uri.getPath(), "UTF-8"));
            String html = epubBook.readEntryText(p);
            if (html == null || html.isEmpty()) return "";
            String quoted = java.util.regex.Pattern.quote(fragment);
            java.util.regex.Pattern pat = java.util.regex.Pattern.compile(
                    "(?is)<([a-z0-9]+)\\b[^>]*\\b(?:id|aid)\\s*=\\s*[\"']" + quoted + "[\"'][^>]*>(.*?)</\\1>");
            java.util.regex.Matcher m = pat.matcher(html);
            if (m.find()) {
                String plain = EpubBook.stripHtmlToPlainText(m.group(2))
                        .replace("\u200B", "").replace("\uFEFF", "").trim();
                if (!plain.isEmpty() && plain.length() <= 1600) {
                    return displayText(plain);
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private void showFootnoteDialog(String noteText, final String resolvedUrl, final String fragment) {
        String cleanNote = noteText.replace("\u200B", "").replace("\uFEFF", "").trim();
        TextView tv = new TextView(this);
        tv.setText(cleanNote);
        tv.setTextColor(Color.BLACK);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        tv.setLineSpacing(dp(5), 1.15f);
        tv.setPadding(dp(20), dp(16), dp(20), dp(12));

        ScrollView sv = new ScrollView(this);
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("註解")
                .setView(sv)
                .setPositiveButton("關閉", null)
                .setNeutralButton("跳轉至該處", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        navigateToResolvedLink(resolvedUrl, fragment);
                    }
                })
                .show();
    }

    private void navigateToResolvedLink(String resolvedUrl, String fragment) {
        if (epubBook == null || resolvedUrl == null) return;
        try {
            Uri uri = Uri.parse(resolvedUrl);
            if (!"epub.local".equalsIgnoreCase(uri.getHost())) return;
            String p = uri.getPath();
            if (p == null) return;
            p = EpubBook.normalizePath(URLDecoder.decode(p, "UTF-8"));
            int spIdx = epubBook.findSpineIndex(p);
            String frag = (fragment != null && !fragment.isEmpty()) ? fragment : (uri.getFragment() != null ? uri.getFragment() : "");
            if (spIdx == currentSpine && !frag.isEmpty() && webView != null) {
                String fragJs = frag.replace("\\", "\\\\").replace("'", "\\'");
                webView.evaluateJavascript("window.__inkGoToFragment && window.__inkGoToFragment('" + fragJs + "');", null);
            } else if (spIdx >= 0) {
                loadSpine(spIdx, 0f, false, frag);
            }
        } catch (Exception ignored) {
        }
    }

    private static String injectBootCss(String html, boolean vertical) {
        String boot = "<style id=\"ink-boot\">html,body{background:#FFFFFF!important;color:#FFFFFF!important;overflow:hidden!important;visibility:hidden!important;"
                + (vertical ? "writing-mode:vertical-rl!important;-webkit-writing-mode:vertical-rl!important;" : "")
                + "}</style>";
        String lower = html.toLowerCase(Locale.US);
        int headIdx = lower.indexOf("<head");
        if (headIdx >= 0) {
            int gt = html.indexOf('>', headIdx);
            if (gt >= 0) {
                return html.substring(0, gt + 1) + boot + html.substring(gt + 1);
            }
        }
        return boot + html;
    }

    private static String encodeUrlPath(String zipPath) {
        String[] segs = zipPath.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segs.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(Uri.encode(segs[i]));
        }
        return sb.toString();
    }

    private Button makeBarBtn(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(10), dp(2), dp(10), dp(2));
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

    private Button makeOptBtn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(4), dp(2), dp(4), dp(2));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        styleOptBtn(b, false);
        return b;
    }

    private void styleOptBtn(Button b, boolean selected) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        if (selected) {
            bg.setColor(COL_TEAL);
            bg.setStroke(dp(2), COL_TEAL_DARK);
            b.setTextColor(Color.WHITE);
        } else {
            bg.setColor(Color.WHITE);
            bg.setStroke(dp(1), Color.parseColor("#333333"));
            b.setTextColor(Color.BLACK);
        }
        b.setBackground(bg);
    }

    private void styleCycleBtn(Button b) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        bg.setColor(Color.parseColor("#F2F7F8"));
        bg.setStroke(dp(1), COL_TEAL);
        b.setTextColor(COL_TEAL_DARK);
        b.setBackground(bg);
    }

    private void styleEinkSeekBar(SeekBar sb) {
        GradientDrawable bgTrack = new GradientDrawable();
        bgTrack.setShape(GradientDrawable.RECTANGLE);
        bgTrack.setCornerRadius(dp(3));
        bgTrack.setColor(Color.parseColor("#CCCCCC"));
        bgTrack.setSize(-1, dp(6));

        GradientDrawable progFill = new GradientDrawable();
        progFill.setShape(GradientDrawable.RECTANGLE);
        progFill.setCornerRadius(dp(3));
        progFill.setColor(COL_TEAL);
        progFill.setSize(-1, dp(6));
        ClipDrawable progClip = new ClipDrawable(progFill, Gravity.START, ClipDrawable.HORIZONTAL);

        LayerDrawable track = new LayerDrawable(new android.graphics.drawable.Drawable[]{bgTrack, progClip});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        track.setLayerHeight(0, dp(6));
        track.setLayerGravity(0, Gravity.CENTER_VERTICAL);
        track.setLayerHeight(1, dp(6));
        track.setLayerGravity(1, Gravity.CENTER_VERTICAL);
        sb.setProgressDrawable(track);

        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setSize(dp(24), dp(24));
        thumb.setColor(COL_TEAL);
        thumb.setStroke(dp(2), Color.WHITE);
        sb.setThumb(thumb);
        sb.setThumbOffset(dp(12));
    }

    private LinearLayout.LayoutParams mrLp(int r) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.rightMargin = r;
        return lp;
    }

    private LinearLayout.LayoutParams weightBtnLp(float w, int r) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w);
        lp.rightMargin = r;
        return lp;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
