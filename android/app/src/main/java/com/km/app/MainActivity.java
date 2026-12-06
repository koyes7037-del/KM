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
        String safeName = (requestedName == null ? "KM-Invoice" : requestedName)
            .replaceAll("[^a-zA-Z0-9_-]", "-");
        if (safeName.isEmpty()) safeName = "KM-Invoice";
        final String fileName = safeName.endsWith(".pdf") ? safeName : safeName + ".pdf";
        Toast.makeText(this, "A4 PDF তৈরি হচ্ছে...", Toast.LENGTH_SHORT).show();

        // Use Android's native WebView print pipeline. It paginates the HTML as A4
        // instead of stretching a phone screenshot across manually-created pages.
        source.postDelayed(() -> {
            File temp = new File(getCacheDir(), "invoice-" + System.currentTimeMillis() + ".pdf");
            ParcelFileDescriptor descriptor = null;
            try {
                descriptor = ParcelFileDescriptor.open(temp,
                    ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE |
                    ParcelFileDescriptor.MODE_READ_WRITE);
                final ParcelFileDescriptor output = descriptor;
                PrintDocumentAdapter adapter = source.createPrintDocumentAdapter(fileName);
                PrintAttributes attributes = new PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .setResolution(new PrintAttributes.Resolution("km-pdf", "KM PDF", 300, 300))
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build();

                adapter.onLayout(null, attributes, new CancellationSignal(),
                    new PrintDocumentAdapter.LayoutResultCallback() {
                        @Override public void onLayoutFinished(PrintDocumentInfo info, boolean changed) {
                            adapter.onWrite(new PageRange[]{PageRange.ALL_PAGES}, output,
                                new CancellationSignal(), new PrintDocumentAdapter.WriteResultCallback() {
                                    @Override public void onWriteFinished(PageRange[] pages) {
                                        try {
                                            output.close();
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
                                        try { output.close(); } catch (Exception ignored) {}
                                        Toast.makeText(MainActivity.this,
                                            "PDF তৈরি করা যায়নি: " + error, Toast.LENGTH_LONG).show();
                                        //noinspection ResultOfMethodCallIgnored
                                        temp.delete();
                                    }

                                    @Override public void onWriteCancelled() {
                                        try { output.close(); } catch (Exception ignored) {}
                                        Toast.makeText(MainActivity.this,
                                            "PDF তৈরি বাতিল হয়েছে।", Toast.LENGTH_LONG).show();
                                        //noinspection ResultOfMethodCallIgnored
                                        temp.delete();
                                    }
                                });
                        }

                        @Override public void onLayoutFailed(CharSequence error) {
                            try { output.close(); } catch (Exception ignored) {}
                            Toast.makeText(MainActivity.this,
                                "A4 লেআউট তৈরি হয়নি: " + error, Toast.LENGTH_LONG).show();
                            //noinspection ResultOfMethodCallIgnored
                            temp.delete();
                        }

                        @Override public void onLayoutCancelled() {
                            try { output.close(); } catch (Exception ignored) {}
                            Toast.makeText(MainActivity.this,
                                "PDF লেআউট বাতিল হয়েছে।", Toast.LENGTH_LONG).show();
                            //noinspection ResultOfMethodCallIgnored
                            temp.delete();
                        }
                    }, null);
            } catch (Exception e) {
                if (descriptor != null) {
                    try { descriptor.close(); } catch (Exception ignored) {}
                }
                Toast.makeText(this, "PDF সেভ হয়নি: " + e.getMessage(), Toast.LENGTH_LONG).show();
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }, 500);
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
