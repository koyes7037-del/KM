package com.km.app;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.Message;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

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
        } else {
            root.setFitsSystemWindows(true);
        }
        setContentView(root);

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
                popup.addJavascriptInterface(new InvoicePrintBridge(popup), "KMAndroid");
                popup.setWebViewClient(new WebViewClient());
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
        if (source == null || source.getParent() == null) return;
        String safeName = (requestedName == null ? "Valuation-Invoice" : requestedName)
            .replaceAll("[^a-zA-Z0-9_-]", "-");
        if (safeName.isEmpty()) safeName = "Valuation-Invoice";
        final String fileName = safeName.endsWith(".pdf") ? safeName : safeName + ".pdf";
        Toast.makeText(this, "PDF তৈরি হচ্ছে...", Toast.LENGTH_SHORT).show();

        PrintDocumentAdapter adapter = source.createPrintDocumentAdapter(fileName);
        PrintAttributes attributes = new PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setResolution(new PrintAttributes.Resolution("pdf", "pdf", 300, 300))
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build();

        adapter.onLayout(null, attributes, new CancellationSignal(),
            new PrintDocumentAdapter.LayoutResultCallback() {
                @Override public void onLayoutFinished(PrintDocumentInfo info, boolean changed) {
                    try {
                        File temp = new File(getCacheDir(), "invoice-" + System.currentTimeMillis() + ".pdf");
                        ParcelFileDescriptor destination = ParcelFileDescriptor.open(temp,
                            ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE | ParcelFileDescriptor.MODE_WRITE_ONLY);
                        adapter.onWrite(new PageRange[]{PageRange.ALL_PAGES}, destination,
                            new CancellationSignal(), new PrintDocumentAdapter.WriteResultCallback() {
                                @Override public void onWriteFinished(PageRange[] pages) {
                                    try {
                                        savePdfToDownloads(temp, fileName);
                                    } catch (Exception e) {
                                        showPdfResult(false, "PDF সেভ হয়নি: " + e.getMessage());
                                    } finally {
                                        //noinspection ResultOfMethodCallIgnored
                                        temp.delete();
                                    }
                                }
                                @Override public void onWriteFailed(CharSequence error) {
                                    //noinspection ResultOfMethodCallIgnored
                                    temp.delete();
                                    showPdfResult(false, "PDF তৈরি করা যায়নি। আবার চেষ্টা করুন।");
                                }
                                @Override public void onWriteCancelled() {
                                    //noinspection ResultOfMethodCallIgnored
                                    temp.delete();
                                    showPdfResult(false, "PDF তৈরি বাতিল হয়েছে।");
                                }
                            });
                    } catch (Exception e) {
                        showPdfResult(false, "PDF তৈরি করা যায়নি: " + e.getMessage());
                    }
                }
                @Override public void onLayoutFailed(CharSequence error) {
                    showPdfResult(false, "ইনভয়েসের PDF তৈরি করা যায়নি।");
                }
                @Override public void onLayoutCancelled() {
                    showPdfResult(false, "PDF তৈরি বাতিল হয়েছে।");
                }
            }, new Bundle());
    }

    private void savePdfToDownloads(File source, String fileName) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            values.put(MediaStore.Downloads.MIME_TYPE, "application/pdf");
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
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
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, 0);
                getContentResolver().update(uri, done, null, null);
                showPdfResult(true, "PDF Downloads ফোল্ডারে সেভ হয়েছে: " + fileName);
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
            showPdfResult(true, "PDF Downloads ফোল্ডারে সেভ হয়েছে: " + fileName);
        }
    }

    private void showPdfResult(boolean success, String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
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
