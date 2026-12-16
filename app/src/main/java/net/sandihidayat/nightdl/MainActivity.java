package net.sandihidayat.nightdl;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Minimalist dark browser with video detection. */
public final class MainActivity extends Activity {
    private static final int REQ_FOLDER = 1001;
    private static final int REQ_NOTIF = 1002;
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private WebView web;
    private EditText address;
    private Button videosBtn;
    private ProgressBar progress;

    private final Map<String, Detected> detected = new LinkedHashMap<>();
    private String lastStartedUrl;
    private String pageTitle;
    private Detected pendingAfterFolder;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newCachedThreadPool();

    private static final class Detected {
        final String url;
        final boolean hls;
        volatile long size = -1;

        Detected(String url) {
            this.url = url;
            this.hls = Util.isHlsUrl(url);
        }

        String label() {
            StringBuilder sb = new StringBuilder();
            sb.append(hls ? "[HLS] " : "[" + Util.extensionOf(url).replace(".", "").toUpperCase() + "] ");
            String name = Util.fileNameFromUrl(url);
            sb.append(name.isEmpty() ? url : name);
            sb.append("\n").append(Util.hostOf(url));
            if (size > 0) sb.append("  ·  ").append(Util.formatBytes(size));
            return sb.toString();
        }
    }

    private final Runnable periodicScan = new Runnable() {
        @Override public void run() {
            injectDarkCss();
            scanDom();
            handler.postDelayed(this, 3000);
        }
    };

    // ------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        setupWebView();
        showCrashIfAny();

        String incoming = urlFromIntent(getIntent());
        if (incoming != null) {
            address.setText(incoming);
            web.loadUrl(incoming);
        } else {
            loadStartPage();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String incoming = urlFromIntent(intent);
        if (incoming != null) {
            address.setText(incoming);
            web.loadUrl(incoming);
        }
    }

    private String urlFromIntent(Intent intent) {
        if (intent == null) return null;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            String u = intent.getData().toString();
            if (u.startsWith("http://") || u.startsWith("https://")) return u;
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text != null) {
                Matcher m = Pattern.compile("https?://\\S+").matcher(text);
                if (m.find()) return m.group();
            }
        }
        return null;
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        handler.postDelayed(periodicScan, 1500);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(periodicScan);
        web.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(periodicScan);
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        LinearLayout addressRow = Ui.row(this);
        addressRow.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 4));
        address = new EditText(this);
        address.setHint("Paste URL or search");
        address.setHintTextColor(Ui.MUTED);
        address.setTextColor(Ui.TEXT);
        address.setTextSize(14);
        address.setSingleLine(true);
        address.setSelectAllOnFocus(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setBackground(Ui.rounded(Ui.SURFACE, Ui.dp(this, 10)));
        address.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        address.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent e) {
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    go();
                    return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams addrLp = Ui.weight(1);
        addrLp.rightMargin = Ui.dp(this, 8);
        addressRow.addView(address, addrLp);
        Button goBtn = Ui.button(this, "Go");
        goBtn.setTextColor(Ui.ACCENT);
        goBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { go(); }
        });
        addressRow.addView(goBtn, Ui.wrap());
        root.addView(addressRow);

        LinearLayout navRow = Ui.row(this);
        navRow.setPadding(Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 6));
        Button back = navButton("←", new View.OnClickListener() {
            @Override public void onClick(View v) { if (web.canGoBack()) web.goBack(); }
        });
        Button fwd = navButton("→", new View.OnClickListener() {
            @Override public void onClick(View v) { if (web.canGoForward()) web.goForward(); }
        });
        Button reload = navButton("↻", new View.OnClickListener() {
            @Override public void onClick(View v) { web.reload(); }
        });
        videosBtn = Ui.button(this, "Videos (0)");
        videosBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showDetected(); }
        });
        Button downloads = Ui.button(this, "Downloads");
        downloads.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, DownloadsActivity.class));
            }
        });
        final Button menu = navButton("⋮", null);
        menu.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMenu(menu); }
        });
        addNav(navRow, back);
        addNav(navRow, fwd);
        addNav(navRow, reload);
        LinearLayout.LayoutParams vidLp = Ui.weight(1);
        vidLp.rightMargin = Ui.dp(this, 6);
        navRow.addView(videosBtn, vidLp);
        LinearLayout.LayoutParams dlLp = Ui.wrap();
        dlLp.rightMargin = Ui.dp(this, 6);
        navRow.addView(downloads, dlLp);
        navRow.addView(menu, Ui.wrap());
        root.addView(navRow);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 3)));

        web = new WebView(this);
        web.setBackgroundColor(Ui.BG);
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
    }

    private Button navButton(String label, View.OnClickListener listener) {
        Button b = Ui.button(this, label);
        b.setTextSize(16);
        if (listener != null) b.setOnClickListener(listener);
        return b;
    }

    private void addNav(LinearLayout row, Button b) {
        LinearLayout.LayoutParams lp = Ui.wrap();
        lp.rightMargin = Ui.dp(this, 6);
        row.addView(b, lp);
    }

    private void showMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        MenuItem desktop = menu.getMenu().add("Desktop site");
        desktop.setCheckable(true);
        desktop.setChecked(Store.desktopUa(this));
        menu.getMenu().add("Choose save folder");
        menu.getMenu().add("Clear detected videos");
        menu.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(MenuItem item) {
                String title = String.valueOf(item.getTitle());
                if ("Desktop site".equals(title)) {
                    boolean now = !Store.desktopUa(MainActivity.this);
                    Store.setDesktopUa(MainActivity.this, now);
                    applyUserAgent();
                    web.reload();
                } else if ("Choose save folder".equals(title)) {
                    pickFolder();
                } else if ("Clear detected videos".equals(title)) {
                    synchronized (detected) { detected.clear(); }
                    updateVideosButton();
                }
                return true;
            }
        });
        menu.show();
    }

    private void go() {
        String url = Util.normalizeInput(address.getText().toString());
        if (url == null) return;
        hideKeyboard();
        web.loadUrl(url);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(address.getWindowToken(), 0);
        address.clearFocus();
    }

    private void loadStartPage() {
        String html = "<html><head><meta name=\"viewport\" content=\"width=device-width\">"
                + "<style>body{background:#121212;color:#e6e6e6;font-family:sans-serif;"
                + "padding:32px 24px;line-height:1.6}h1{font-size:22px;color:#4fc3f7}"
                + "p{color:#bdbdbd}</style></head><body>"
                + "<h1>NightDL</h1>"
                + "<p>Paste a page URL above and tap Go.</p>"
                + "<p>When videos are detected on the page, the "
                + "<b>Videos (n)</b> button lights up — tap it and pick what to download. "
                + "If nothing is detected, press play on the video first, then check again.</p>"
                + "<p>Downloads go to the folder you choose (menu ⋮ → Choose save folder).</p>"
                + "</body></html>";
        web.loadDataWithBaseURL("about:nightdl", html, "text/html", "UTF-8", null);
    }

    // -------------------------------------------------------------- WebView

    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        if (Build.VERSION.SDK_INT >= 33) {
            // Force-dark rendering for pages that don't offer a dark theme.
            s.setAlgorithmicDarkeningAllowed(true);
        }
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        applyUserAgent();

        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void add(String url) {
                addDetected(url);
            }
        }, "NightDL");

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setProgress(newProgress);
                progress.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                pageTitle = title;
            }
        });

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith("http://") || url.startsWith("https://")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view,
                                                              WebResourceRequest request) {
                addDetected(request.getUrl().toString());
                return null; // let the WebView load it normally
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (url != null && !url.equals(lastStartedUrl)
                        && !url.startsWith("about:")) {
                    lastStartedUrl = url;
                    synchronized (detected) { detected.clear(); }
                    updateVideosButton();
                }
                if (url != null && !address.hasFocus() && !url.startsWith("about:")) {
                    address.setText(url);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (url != null && !address.hasFocus() && !url.startsWith("about:")) {
                    address.setText(url);
                }
                CookieManager.getInstance().flush();
                injectDarkCss();
                scanDom();
            }
        });

        web.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent,
                                        String contentDisposition, String mimeType,
                                        long contentLength) {
                if (url == null) return;
                if (Util.isVideoUrl(url) || (mimeType != null && mimeType.startsWith("video/"))) {
                    Detected d = addDetectedForce(url);
                    if (d != null) startDownloadFlow(d);
                } else {
                    Toast.makeText(MainActivity.this,
                            "That file type isn't supported", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void applyUserAgent() {
        if (Store.desktopUa(this)) {
            web.getSettings().setUserAgentString(DESKTOP_UA);
        } else {
            web.getSettings().setUserAgentString(null); // system default
        }
    }

    private void injectDarkCss() {
        String js = "(function(){"
                + "var id='nightdl-dark';"
                + "if(document.getElementById(id))return;"
                + "var st=document.createElement('style');st.id=id;"
                + "st.textContent=':root{color-scheme:dark!important}"
                + "html,body{background-color:#121212!important;color:#e6e6e6!important}';"
                + "(document.head||document.documentElement).appendChild(st);"
                + "var m=document.querySelector('meta[name=\"color-scheme\"]');"
                + "if(!m){m=document.createElement('meta');m.name='color-scheme';"
                + "(document.head||document.documentElement).appendChild(m);}"
                + "m.content='dark';"
                + "})()";
        web.evaluateJavascript(js, null);
    }

    private void scanDom() {
        String js = "(function(){"
                + "function add(u){try{if(u)NightDL.add(new URL(u,location.href).href);}catch(e){}}"
                + "document.querySelectorAll('video').forEach(function(v){"
                + "add(v.currentSrc);add(v.src);"
                + "v.querySelectorAll('source').forEach(function(x){add(x.src);});});"
                + "document.querySelectorAll('source').forEach(function(x){add(x.src);});"
                + "document.querySelectorAll('a[href]').forEach(function(a){add(a.href);});"
                + "try{performance.getEntriesByType('resource')"
                + ".forEach(function(r){add(r.name);});}catch(e){}"
                + "})()";
        web.evaluateJavascript(js, null);
    }

    // ------------------------------------------------------------ detection

    private void addDetected(String url) {
        if (!Util.isVideoUrl(url)) return;
        addDetectedForce(url);
    }

    private Detected addDetectedForce(String url) {
        String clean = Util.stripFragment(url);
        Detected d;
        synchronized (detected) {
            d = detected.get(clean);
            if (d == null) {
                d = new Detected(clean);
                detected.put(clean, d);
            } else {
                return d;
            }
        }
        updateVideosButton();
        return d;
    }

    private void updateVideosButton() {
        handler.post(new Runnable() {
            @Override public void run() {
                int n;
                synchronized (detected) { n = detected.size(); }
                videosBtn.setText("Videos (" + n + ")");
                videosBtn.setTextColor(n > 0 ? Ui.ACCENT : Ui.TEXT);
            }
        });
    }

    private void showDetected() {
        scanDom();
        // Give the JS scan a moment to report, then show the list.
        handler.postDelayed(new Runnable() {
            @Override public void run() { showDetectedNow(); }
        }, 400);
    }

    private void showDetectedNow() {
        final List<Detected> items;
        synchronized (detected) { items = new ArrayList<>(detected.values()); }
        if (items.isEmpty()) {
            Toast.makeText(this,
                    "No videos detected yet — press play on the video, then try again",
                    Toast.LENGTH_LONG).show();
            return;
        }
        // HLS first (usually the real stream), then direct files.
        Collections.sort(items, new Comparator<Detected>() {
            @Override public int compare(Detected a, Detected b) {
                if (a.hls != b.hls) return a.hls ? -1 : 1;
                return 0;
            }
        });
        final List<String> labels = new ArrayList<>();
        for (Detected d : items) labels.add(d.label());
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_list_item_1, labels);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Detected videos")
                .setAdapter(adapter, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        startDownloadFlow(items.get(which));
                    }
                })
                .setNegativeButton("Close", null)
                .show();
        fetchSizes(items, labels, adapter);
    }

    /** Fill in direct-file sizes in the background; never blocks the UI. */
    private void fetchSizes(final List<Detected> items, final List<String> labels,
                            final ArrayAdapter<String> adapter) {
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            final Detected d = items.get(i);
            if (d.hls || d.size > 0) continue;
            // Capture headers on the UI thread: WebView must not be touched
            // from background threads.
            final Map<String, String> headers = pageHeaders(d.url);
            bg.execute(new Runnable() {
                @Override public void run() {
                    try {
                        Core.Response r = Core.get(d.url, headers, 0, 0);
                        try {
                            long total = Core.totalFromContentRange(r.contentRange);
                            if (total <= 0 && r.code >= 200 && r.code < 300) {
                                total = r.contentLength;
                            }
                            if (total > 0) {
                                d.size = total;
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        labels.set(idx, d.label());
                                        adapter.notifyDataSetChanged();
                                    }
                                });
                            }
                        } finally {
                            r.close();
                        }
                    } catch (Exception ignored) {
                    }
                }
            });
        }
    }

    private Map<String, String> pageHeaders(String forUrl) {
        Map<String, String> headers = new java.util.HashMap<>();
        headers.put("User-Agent", web.getSettings().getUserAgentString());
        String page = web.getUrl();
        if (page != null && page.startsWith("http")) headers.put("Referer", page);
        String cookie = CookieManager.getInstance().getCookie(forUrl);
        if (cookie == null && page != null) cookie = CookieManager.getInstance().getCookie(page);
        if (cookie != null) headers.put("Cookie", cookie);
        return headers;
    }

    // --------------------------------------------------------- download flow

    private void startDownloadFlow(final Detected d) {
        if (Store.folderUri(this) == null) {
            pendingAfterFolder = d;
            Toast.makeText(this, "Choose where to save videos first", Toast.LENGTH_LONG).show();
            pickFolder();
            return;
        }
        if (d.hls) {
            Toast.makeText(this, "Checking stream qualities…", Toast.LENGTH_SHORT).show();
            final Map<String, String> headers = pageHeaders(d.url);
            bg.execute(new Runnable() {
                @Override public void run() {
                    List<Hls.Variant> variants = null;
                    try {
                        String text = Core.fetchText(d.url, headers);
                        Hls.Playlist pl = Hls.parse(text, d.url);
                        if (pl.isMaster && pl.variants.size() > 1) variants = pl.variants;
                    } catch (Exception ignored) {
                        // Fall through: engine will surface the real error.
                    }
                    final List<Hls.Variant> vs = variants;
                    handler.post(new Runnable() {
                        @Override public void run() {
                            if (vs != null) showQualityPicker(d, vs);
                            else showFilenameDialog(d.url, true);
                        }
                    });
                }
            });
        } else {
            showFilenameDialog(d.url, false);
        }
    }

    private void showQualityPicker(final Detected d, List<Hls.Variant> variants) {
        final List<Hls.Variant> sorted = new ArrayList<>(variants);
        Collections.sort(sorted, new Comparator<Hls.Variant>() {
            @Override public int compare(Hls.Variant a, Hls.Variant b) {
                return Long.compare(b.bandwidth, a.bandwidth);
            }
        });
        String[] labels = new String[sorted.size()];
        for (int i = 0; i < sorted.size(); i++) labels[i] = sorted.get(i).label();
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Choose quality")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        showFilenameDialog(sorted.get(which).url, true);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showFilenameDialog(final String url, final boolean hls) {
        final EditText input = new EditText(this);
        input.setText(Util.suggestedFileName(url, pageTitle, hls));
        input.setTextColor(Ui.TEXT);
        input.setSingleLine(true);
        input.setSelectAllOnFocus(true);
        int pad = Ui.dp(this, 20);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(pad, Ui.dp(this, 8), pad, 0);
        wrap.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Download video")
                .setView(wrap)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Download", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        String ext = hls ? ".ts" : Util.extensionOf(url);
                        if (ext.isEmpty()) ext = ".mp4";
                        String name = Util.ensureExtension(
                                input.getText().toString(), ext);
                        enqueueDownload(url, name, hls);
                    }
                })
                .show();
    }

    private void enqueueDownload(String url, String fileName, boolean hls) {
        Map<String, String> headers = pageHeaders(url);
        DownloadManager.get(this).enqueue(url, fileName, hls,
                headers.get("Referer"), headers.get("User-Agent"), headers.get("Cookie"));
        requestNotificationPermission();
        Toast.makeText(this, "Downloading: " + fileName, Toast.LENGTH_SHORT).show();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    // ------------------------------------------------------------ folder SAF

    void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, REQ_FOLDER);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FOLDER && resultCode == RESULT_OK && data != null
                && data.getData() != null) {
            Uri uri = data.getData();
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try {
                getContentResolver().takePersistableUriPermission(uri, flags);
            } catch (SecurityException ignored) {
            }
            Store.setFolderUri(this, uri.toString());
            Toast.makeText(this, "Save folder set", Toast.LENGTH_SHORT).show();
            if (pendingAfterFolder != null) {
                Detected d = pendingAfterFolder;
                pendingAfterFolder = null;
                startDownloadFlow(d);
            }
        } else if (requestCode == REQ_FOLDER) {
            pendingAfterFolder = null;
        }
    }

    // ---------------------------------------------------------------- crash

    private void showCrashIfAny() {
        final File crash = new File(getFilesDir(), "last_crash.txt");
        if (!crash.exists() || crash.length() == 0) return;
        try {
            byte[] data = new byte[(int) Math.min(crash.length(), 20000)];
            FileInputStream in = new FileInputStream(crash);
            int off = 0, n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) {
                off += n;
            }
            in.close();
            TextView tv = Ui.text(this,
                    new String(data, 0, off, StandardCharsets.UTF_8), 11, Ui.TEXT);
            ScrollView scroll = new ScrollView(this);
            scroll.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
            scroll.addView(tv);
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("NightDL crashed last time")
                    .setView(scroll)
                    .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            crash.delete();
                        }
                    })
                    .show();
        } catch (Exception ignored) {
        }
    }
}
