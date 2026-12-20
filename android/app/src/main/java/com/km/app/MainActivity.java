package com.km.app;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.print.PrintManager;
import android.graphics.Color;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PageRange;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.webkit.WebViewAssetLoader;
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
    private WebViewAssetLoader assetLoader;
    private final ArrayList<WebView> popupViews = new ArrayList<>();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Window window = getWindow();
        window.setStatusBarColor(Color.rgb(23, 59, 95));
        window.setNavigationBarColor(Color.rgb(241, 244, 248));
        int flags = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        window.getDecorView().setSystemUiVisibility(flags);

        root = new FrameLayout(this);
        // Use the platform's normal content insets for broad device compatibility.
        root.setFitsSystemWindows(true);
        setContentView(root);

        assetLoader = new WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
            .build();

        mainView = new WebView(this);
        // Work around black WebView surfaces on some Android GPU/driver combinations.
        mainView.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        mainView.setBackgroundColor(Color.WHITE);
        root.addView(mainView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings settings = mainView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        mainView.setWebViewClient(new WebViewClient() {
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(
                    WebView view, android.webkit.WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(
                    WebView view, String url) {
                return assetLoader.shouldInterceptRequest(Uri.parse(url));
            }

            @Override public void onReceivedError(WebView view,
                    android.webkit.WebResourceRequest request,
                    android.webkit.WebResourceError error) {
                if (request.isForMainFrame()) {
                    Toast.makeText(MainActivity.this,
                        "KM খুলতে সমস্যা হচ্ছে। ইন্টারনেট সংযোগ পরীক্ষা করে আবার খুলুন।",
                        Toast.LENGTH_LONG).show();
                }
            }
        });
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
        mainView.setVisibility(View.VISIBLE);
        mainView.loadUrl("https://appassets.androidplatform.net/assets/km-pwa.html");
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
        String safeName = (requestedName == null ? "KM-Invoice" : requestedName)
            .replaceAll("[^a-zA-Z0-9_-]", "-");
        if (safeName.isEmpty()) safeName = "KM-Invoice";
        final String jobName = safeName.endsWith(".pdf")
            ? safeName.substring(0, safeName.length() - 4) : safeName;

        try {
            PrintManager printManager = (PrintManager) getSystemService(Context.PRINT_SERVICE);
            if (printManager == null) throw new Exception("Android Print Service পাওয়া যায়নি");

            PrintAttributes attributes = new PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setResolution(new PrintAttributes.Resolution("km-pdf", "KM PDF", 300, 300))
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build();

            // Android's print service performs the pagination and offers "Save as PDF".
            // This is the supported WebView PDF export path and avoids screenshot slicing.
            PrintDocumentAdapter adapter = source.createPrintDocumentAdapter(jobName);
            printManager.print(jobName, adapter, attributes);
        } catch (Exception e) {
            Toast.makeText(this, "PDF প্রিন্ট চালু হয়নি: " + e.getMessage(),
                Toast.LENGTH_LONG).show();
        }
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
