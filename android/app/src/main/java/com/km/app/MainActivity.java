package com.km.app;

import android.app.Activity;
import android.content.ContentValues;
import android.graphics.Color;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;

public class MainActivity extends Activity {
    private FrameLayout root;
    private WebView mainView;
    private final ArrayList<WebView> popupViews = new ArrayList<>();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Window window = getWindow();
        window.setStatusBarColor(Color.rgb(238, 238, 239));
        window.setNavigationBarColor(Color.rgb(238, 238, 239));
        int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        window.getDecorView().setSystemUiVisibility(flags);

        root = new FrameLayout(this);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            });
        } else root.setFitsSystemWindows(true);
        setContentView(root);

        WebView.enableSlowWholeDocumentDraw();
        mainView = new WebView(this);
        root.addView(mainView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings settings = mainView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        mainView.setWebViewClient(new WebViewClient());
        mainView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView view, boolean isDialog,
                    boolean isUserGesture, Message resultMsg) {
                WebView popup = new WebView(MainActivity.this);
                WebSettings popupSettings = popup.getSettings();
                popupSettings.setJavaScriptEnabled(true);
                popupSettings.setDomStorageEnabled(true);
                popupSettings.setSupportMultipleWindows(false);
                popup.setWebViewClient(new WebViewClient() {
                    private boolean handlePdfUrl(WebView view, String url) {
                        if (url != null && url.startsWith("kmapp://savepdf")) {
                            Uri request = Uri.parse(url);
                            String name = request.getQueryParameter("name");
                            createAndSavePdf(view, name);
                            return true;
                        }
                        return false;
                    }

                    @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                        return handlePdfUrl(view, url);
                    }

                    @Override public boolean shouldOverrideUrlLoading(
                            WebView view, android.webkit.WebResourceRequest request) {
                        return handlePdfUrl(view, request.getUrl().toString());
                    }
                });
                popup.setWebChromeClient(new WebChromeClient() {
                    @Override public void onCloseWindow(WebView window) { closePopup(window); }
                });
                root.addView(popup, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                popupViews.add(popup);
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }
        });
        mainView.loadUrl("file:///android_asset/km-pwa.html");
    }

    private final class InvoicePrintBridge {
        private final WebView target;
        InvoicePrintBridge(WebView target) { this.target = target; }
        @JavascriptInterface public void saveInvoicePdf(String requestedName) {
            runOnUiThread(() -> createAndSavePdf(target, requestedName));
        }
    }

    private void createAndSavePdf(WebView source, String requestedName) {
        if (source == null || source.getParent() == null) {
            Toast.makeText(this, "ইনভয়েস উইন্ডো পাওয়া যায়নি। আবার খুলুন।", Toast.LENGTH_LONG).show();
            return;
        }
        String safeName = (requestedName == null ? "Valuation-Invoice" : requestedName)
            .replaceAll("[^a-zA-Z0-9_-]", "-");
        if (safeName.isEmpty()) safeName = "Valuation-Invoice";
        final String fileName = safeName.endsWith(".pdf") ? safeName : safeName + ".pdf";
        Toast.makeText(this, "PDF তৈরি হচ্ছে...", Toast.LENGTH_SHORT).show();

        // Hide the on-screen Save PDF control while capturing the invoice.
        source.evaluateJavascript(
            "(function(){document.body.classList.add('km-pdf-capture');" +
            "var s=document.getElementById('kmPdfCaptureStyle');" +
            "if(!s){s=document.createElement('style');s.id='kmPdfCaptureStyle';" +
            "s.textContent='.actions{display:none!important}';document.head.appendChild(s);}return true;})()",
            null);

        source.postDelayed(() -> {
            File temp = new File(getCacheDir(), "invoice-" + System.currentTimeMillis() + ".pdf");
            PdfDocument pdf = new PdfDocument();
            int oldWidth = source.getWidth();
            int oldHeight = source.getHeight();
            try {
                int contentWidth = oldWidth > 0 ? oldWidth : getResources().getDisplayMetrics().widthPixels;
                int documentHeight = (int) Math.ceil(source.getContentHeight() * source.getScale());
                if (contentWidth <= 0 || documentHeight <= 0) {
                    throw new Exception("ইনভয়েসের কনটেন্ট পাওয়া যায়নি");
                }
                // Expand the WebView to the full HTML document height, not just the screen viewport.
                source.measure(
                    View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(documentHeight, View.MeasureSpec.EXACTLY));
                source.layout(0, 0, contentWidth, documentHeight);
                int contentHeight = documentHeight;

                final int pageWidth = 595;
                final int pageHeight = 842;
                float scale = (float) pageWidth / contentWidth;
                int pageCount = Math.max(1, (int) Math.ceil((contentHeight * scale) / pageHeight));
                for (int pageIndex = 0; pageIndex < pageCount; pageIndex++) {
                    PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(
                        pageWidth, pageHeight, pageIndex + 1).create();
                    PdfDocument.Page page = pdf.startPage(info);
                    android.graphics.Canvas canvas = page.getCanvas();
                    canvas.save();
                    canvas.scale(scale, scale);
                    canvas.translate(0, -(pageIndex * pageHeight / scale));
                    source.draw(canvas);
                    canvas.restore();
                    pdf.finishPage(page);
                }
                try (FileOutputStream out = new FileOutputStream(temp)) {
                    pdf.writeTo(out);
                }
                savePdfToDownloads(temp, fileName);
            } catch (Exception e) {
                Toast.makeText(this, "PDF সেভ হয়নি: " + e.getMessage(), Toast.LENGTH_LONG).show();
            } finally {
                pdf.close();
                source.evaluateJavascript(
                    "(function(){document.body.classList.remove('km-pdf-capture');" +
                    "var s=document.getElementById('kmPdfCaptureStyle');if(s)s.remove();return true;})()",
                    null);
                if (oldWidth > 0 && oldHeight > 0 && source.getParent() != null) {
                    source.layout(0, 0, oldWidth, oldHeight);
                }
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }, 700);
    }

    private void savePdfToDownloads(File source, String fileName) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            values.put(MediaStore.Downloads.MIME_TYPE, "application/pdf");
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("Downloads ফোল্ডার খোলা যায়নি");
            try {
                try (InputStream in = new FileInputStream(source);
                     OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new Exception("PDF ফাইল লেখা যায়নি");
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                }
                Toast.makeText(this, "PDF Downloads ফোল্ডারে সেভ হয়েছে: " + fileName, Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                getContentResolver().delete(uri, null, null);
                throw e;
            }
        } else {
            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!downloads.exists() && !downloads.mkdirs()) throw new Exception("Downloads ফোল্ডার তৈরি হয়নি");
            File output = new File(downloads, fileName);
            try (InputStream in = new FileInputStream(source); OutputStream out = new FileOutputStream(output)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            }
            Toast.makeText(this, "PDF Downloads ফোল্ডারে সেভ হয়েছে: " + fileName, Toast.LENGTH_LONG).show();
        }
    }

    private void closePopup(WebView popup) {
        root.removeView(popup);
        popupViews.remove(popup);
        popup.destroy();
    }

    @Override public void onBackPressed() {
        if (!popupViews.isEmpty()) {
            closePopup(popupViews.get(popupViews.size() - 1));
            return;
        }
        if (mainView != null && mainView.canGoBack()) {
            mainView.goBack();
            return;
        }
        super.onBackPressed();
    }
}
