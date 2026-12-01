package com.km.app;

import android.app.Activity;
import android.content.ContentValues;
import android.graphics.Color;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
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
        if (source == null || source.getParent() == null) {
            Toast.makeText(this, "ইনভয়েস উইন্ডো পাওয়া যায়নি। আবার খুলুন।", Toast.LENGTH_LONG).show();
            return;
        }
        String safeName = (requestedName == null ? "Valuation-Invoice" : requestedName)
            .replaceAll("[^a-zA-Z0-9_-]", "-");
        if (safeName.isEmpty()) safeName = "Valuation-Invoice";
        final String fileName = safeName.endsWith(".pdf") ? safeName : safeName + ".pdf";
        Toast.makeText(this, "PDF তৈরি হচ্ছে...", Toast.LENGTH_SHORT).show();

        source.postDelayed(() -> {
            if (source == null || source.getParent() == null) {
                Toast.makeText(this, "ইনভয়েস উইন্ডো বন্ধ হয়ে গেছে।", Toast.LENGTH_LONG).show();
                return;
            }
            File temp = new File(getCacheDir(), "invoice-" + System.currentTimeMillis() + ".pdf");
            try {
                ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(temp,
                    ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE
                        | ParcelFileDescriptor.MODE_READ_WRITE);
                PrintDocumentAdapter adapter = source.createPrintDocumentAdapter("Valuation Invoice");
                PrintAttributes attributes = new PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .setResolution(new PrintAttributes.Resolution("pdf", "PDF", 300, 300))
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build();
                adapter.onLayout(null, attributes, new CancellationSignal(),
                    new PrintDocumentAdapter.LayoutResultCallback() {
                        @Override public void onLayoutFinished(PrintDocumentInfo info, boolean changed) {
                            adapter.onWrite(new PageRange[]{PageRange.ALL_PAGES}, descriptor,
                                new CancellationSignal(), new PrintDocumentAdapter.WriteResultCallback() {
                                    private boolean finished;
                                    private void closeDescriptor() {
                                        if (finished) return;
                                        finished = true;
                                        try { descriptor.close(); } catch (Exception ignored) {}
                                    }
                                    @Override public void onWriteFinished(PageRange[] pages) {
                                        closeDescriptor();
                                        try {
                                            if (!temp.exists() || temp.length() < 100) {
                                                throw new Exception("PDF ফাইল তৈরি হয়নি");
                                            }
                                            savePdfToDownloads(temp, fileName);
                                        } catch (Exception e) {
                                            Toast.makeText(MainActivity.this,
                                                "PDF সেভ হয়নি: " + e.getMessage(), Toast.LENGTH_LONG).show();
                                        } finally {
                                            //noinspection ResultOfMethodCallIgnored
                                            temp.delete();
                                        }
                                    }
                                    @Override public void onWriteFailed(CharSequence error) {
                                        closeDescriptor();
                                        //noinspection ResultOfMethodCallIgnored
                                        temp.delete();
                                        Toast.makeText(MainActivity.this,
                                            "PDF তৈরি ব্যর্থ: " + error, Toast.LENGTH_LONG).show();
                                    }
                                    @Override public void onWriteCancelled() {
                                        closeDescriptor();
                                        //noinspection ResultOfMethodCallIgnored
                                        temp.delete();
                                        Toast.makeText(MainActivity.this,
                                            "PDF তৈরি বাতিল হয়েছে।", Toast.LENGTH_LONG).show();
                                    }
                                });
                        }
                        @Override public void onLayoutFailed(CharSequence error) {
                            try { descriptor.close(); } catch (Exception ignored) {}
                            //noinspection ResultOfMethodCallIgnored
                            temp.delete();
                            Toast.makeText(MainActivity.this,
                                "ইনভয়েস সাজানো যায়নি: " + error, Toast.LENGTH_LONG).show();
                        }
                        @Override public void onLayoutCancelled() {
                            try { descriptor.close(); } catch (Exception ignored) {}
                            //noinspection ResultOfMethodCallIgnored
                            temp.delete();
                            Toast.makeText(MainActivity.this,
                                "PDF তৈরি বাতিল হয়েছে।", Toast.LENGTH_LONG).show();
                        }
                    }, null);
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
                Toast.makeText(this, "PDF তৈরি করা যায়নি: " + e.getMessage(), Toast.LENGTH_LONG).show();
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
