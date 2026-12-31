package com.momobook.inkread;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

public class ImageViewerActivity extends Activity {

    public static final String EXTRA_BOOK_PATH = "book_path";
    public static final String EXTRA_ENTRY_PATH = "entry_path";

    private Bitmap loadedBitmap;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Hide system status bar while viewing image so our slim white bar occupies that exact top strip
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);

        String bookPath = getIntent().getStringExtra(EXTRA_BOOK_PATH);
        String entryPath = getIntent().getStringExtra(EXTRA_ENTRY_PATH);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // Top pure-white slim bar (replaces status bar space, never overlaps image)
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.WHITE);
        topBar.setPadding(dp(14), dp(4), dp(10), dp(4));

        TextView hint = new TextView(this);
        hint.setText("雙指縮放 · 雙擊放大還原");
        hint.setTextColor(Color.parseColor("#333333"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTypeface(Typeface.DEFAULT_BOLD);
        hint.setSingleLine(true);
        topBar.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnClose = new Button(this);
        btnClose.setText("✕ 關閉");
        btnClose.setAllCaps(false);
        btnClose.setTextColor(Color.WHITE);
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnClose.setTypeface(Typeface.DEFAULT_BOLD);
        btnClose.setPadding(dp(12), dp(2), dp(12), dp(2));
        btnClose.setMinWidth(0);
        btnClose.setMinimumWidth(0);
        btnClose.setMinHeight(0);
        btnClose.setMinimumHeight(0);
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setColor(Color.parseColor("#0F4C5C"));
        closeBg.setCornerRadius(dp(6));
        btnClose.setBackground(closeBg);
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(btnClose, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)));

        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));

        View div = new View(this);
        div.setBackgroundColor(Color.parseColor("#CCCCCC"));
        root.addView(div, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        ZoomImageView zoomView = new ZoomImageView(this, null);
        root.addView(zoomView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (bookPath != null && entryPath != null) {
            EpubBook book = null;
            try {
                book = new EpubBook(new File(bookPath));
                byte[] bytes = book.readEntryBytes(entryPath);
                if (bytes != null) {
                    loadedBitmap = decodeSafe(bytes, 2400);
                    if (loadedBitmap != null) {
                        zoomView.setImageBitmap(loadedBitmap);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (book != null) book.close();
            }
        }

        setContentView(root);
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (loadedBitmap != null && !loadedBitmap.isRecycled()) {
            loadedBitmap.recycle();
            loadedBitmap = null;
        }
    }

    private Bitmap decodeSafe(byte[] bytes, int maxDim) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
        int sample = 1;
        while ((opts.outWidth / sample) > maxDim || (opts.outHeight / sample) > maxDim) {
            sample *= 2;
        }
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    private static class ZoomImageView extends ImageView {
        private final Matrix matrix = new Matrix();
        private final float[] vals = new float[9];
        private final ScaleGestureDetector scaleDetector;
        private final GestureDetector gestureDetector;
        private final PointF lastTouch = new PointF();
        private final PointF downTouch = new PointF();
        private boolean dragging = false;
        private boolean didTransform = false;
        private float baseScale = 1f;
        private float minScale = 1f;
        private float maxScale = 5f;
        private boolean initialized = false;

        ZoomImageView(Context ctx, final Runnable onSingleTapClose) {
            super(ctx);
            setScaleType(ScaleType.MATRIX);
            scaleDetector = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector d) {
                    didTransform = true;
                    float cur = getCurrentScale();
                    float factor = d.getScaleFactor();
                    float next = cur * factor;
                    if (next < minScale) factor = minScale / cur;
                    if (next > maxScale) factor = maxScale / cur;
                    matrix.postScale(factor, factor, d.getFocusX(), d.getFocusY());
                    fixBounds();
                    setImageMatrix(matrix);
                    return true;
                }
            });
            gestureDetector = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onSingleTapConfirmed(MotionEvent e) {
                    if (!didTransform && !scaleDetector.isInProgress() && onSingleTapClose != null) {
                        onSingleTapClose.run();
                        return true;
                    }
                    return false;
                }

                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    didTransform = true;
                    float cur = getCurrentScale();
                    if (cur > minScale * 1.3f) {
                        fitToCenter();
                    } else {
                        float factor = (minScale * 2.5f) / cur;
                        matrix.postScale(factor, factor, e.getX(), e.getY());
                        fixBounds();
                        setImageMatrix(matrix);
                    }
                    return true;
                }
            });
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0 && h > 0) fitToCenter();
        }

        @Override
        public void setImageBitmap(Bitmap bm) {
            super.setImageBitmap(bm);
            initialized = false;
            post(new Runnable() {
                @Override
                public void run() {
                    fitToCenter();
                }
            });
        }

        private void fitToCenter() {
            if (getDrawable() == null || getWidth() == 0 || getHeight() == 0) return;
            float vw = getWidth();
            float vh = getHeight();
            float iw = getDrawable().getIntrinsicWidth();
            float ih = getDrawable().getIntrinsicHeight();
            if (iw <= 0 || ih <= 0) return;

            baseScale = Math.min(vw / iw, vh / ih);
            minScale = baseScale;
            maxScale = baseScale * 5.0f;

            matrix.reset();
            matrix.postScale(baseScale, baseScale);
            matrix.postTranslate((vw - iw * baseScale) / 2f, (vh - ih * baseScale) / 2f);
            setImageMatrix(matrix);
            initialized = true;
        }

        private float getCurrentScale() {
            matrix.getValues(vals);
            return vals[Matrix.MSCALE_X];
        }

        private void fixBounds() {
            if (getDrawable() == null) return;
            matrix.getValues(vals);
            float scale = vals[Matrix.MSCALE_X];
            float tx = vals[Matrix.MTRANS_X];
            float ty = vals[Matrix.MTRANS_Y];
            float vw = getWidth();
            float vh = getHeight();
            float contentW = getDrawable().getIntrinsicWidth() * scale;
            float contentH = getDrawable().getIntrinsicHeight() * scale;

            float dx = 0f, dy = 0f;
            if (contentW <= vw) {
                dx = (vw - contentW) / 2f - tx;
            } else {
                if (tx > 0) dx = -tx;
                else if (tx + contentW < vw) dx = vw - (tx + contentW);
            }
            if (contentH <= vh) {
                dy = (vh - contentH) / 2f - ty;
            } else {
                if (ty > 0) dy = -ty;
                else if (ty + contentH < vh) dy = vh - (ty + contentH);
            }
            matrix.postTranslate(dx, dy);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!initialized) fitToCenter();
            scaleDetector.onTouchEvent(event);
            gestureDetector.onTouchEvent(event);

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastTouch.set(event.getX(), event.getY());
                    downTouch.set(event.getX(), event.getY());
                    dragging = true;
                    didTransform = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (dragging && !scaleDetector.isInProgress() && event.getPointerCount() == 1) {
                        float dx = event.getX() - lastTouch.x;
                        float dy = event.getY() - lastTouch.y;
                        if (Math.hypot(event.getX() - downTouch.x, event.getY() - downTouch.y) > 12f) {
                            didTransform = true;
                        }
                        matrix.postTranslate(dx, dy);
                        fixBounds();
                        setImageMatrix(matrix);
                        lastTouch.set(event.getX(), event.getY());
                    }
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    didTransform = true;
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_UP:
                    dragging = false;
                    break;
            }
            return true;
        }
    }
}
