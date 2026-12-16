package net.sandihidayat.nightdl;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;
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
import android.widget.BaseAdapter;
import android.widget.ListView;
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
    private Button downloadsBtn;
    private ProgressBar progress;

    private final Map<String, Detected> detected = new LinkedHashMap<>();
    private String lastStartedUrl;
    private String pageTitle;
    private Option pendingAfterFolder;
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
        downloadsBtn = Ui.button(this, "Downloads");
        downloadsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, DownloadsActivity.class));
            }
        });
        updateDownloadsLabel();
        final Button menu = navButton("⋮", null);
        menu.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMenu(menu); }
        });
        addNav(navRow, back);
        addNav(navRow, fwd);
        addNav(navRow, reload);
        LinearLayout.LayoutParams vidLp = Ui.weight(1);
        vidLp.rightMargin = Ui.dp(this, 4);
        videosBtn.setSingleLine(true);
        navRow.addView(videosBtn, vidLp);
        LinearLayout.LayoutParams dlLp = Ui.wrap();
        dlLp.rightMargin = Ui.dp(this, 4);
        navRow.addView(downloadsBtn, dlLp);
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

    /** Full label when there is room, a compact arrow on narrow (portrait) screens. */
    private void updateDownloadsLabel() {
        boolean wide = getResources().getConfiguration().screenWidthDp >= 520;
        downloadsBtn.setText(wide ? "Downloads" : "↓");
        downloadsBtn.setTextSize(wide ? 13 : 16);
        downloadsBtn.setContentDescription("Downloads");
        downloadsBtn.setMinWidth(Ui.dp(this, 40));
        downloadsBtn.setMinimumWidth(Ui.dp(this, 40));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateDownloadsLabel();
    }

    private Button navButton(String label, View.OnClickListener listener) {
        Button b = Ui.button(this, label);
        b.setTextSize(16);
        b.setMinWidth(Ui.dp(this, 40));
        b.setMinimumWidth(Ui.dp(this, 40));
        if (listener != null) b.setOnClickListener(listener);
        return b;
    }

    private void addNav(LinearLayout row, Button b) {
        LinearLayout.LayoutParams lp = Ui.wrap();
        lp.rightMargin = Ui.dp(this, 4);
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

    /** One selectable row in the detected-videos list (a file, or one HLS quality). */
    private static final class Option {
        Detected detected;
        String url;              // what to download
        boolean hls;
        boolean master;          // a quality picked from a master playlist
        boolean loading;         // info still being fetched
        boolean failed;          // info could not be fetched
        String fileName;         // suggested file name
        String resolution;       // "1280x720" or null
        double durationSec;
        long bytes = -1;
        boolean estimated;
        int segments;
        boolean live;
        boolean audioOnly;

        String info() {
            List<String> parts = new ArrayList<>();
            parts.add(hls ? "HLS" : Util.extensionOf(url).replace(".", "").toUpperCase());
            if (audioOnly) parts.add("audio only");
            else if (resolution != null && !resolution.isEmpty()) parts.add(resolution);
            String dur = Fmt.formatDuration(durationSec);
            if (!dur.isEmpty()) parts.add(dur);
            if (bytes > 0) parts.add((estimated ? "~" : "") + Util.formatBytes(bytes));
            if (hls && segments > 0) parts.add(segments + " parts");
            if (live) parts.add("live");
            if (loading) parts.add("reading info…");
            else if (failed) parts.add("info unavailable");
            StringBuilder sb = new StringBuilder();
            for (String p : parts) {
                if (sb.length() > 0) sb.append("  ·  ");
                sb.append(p);
            }
            return sb.toString();
        }
    }

    private Option makeOption(Detected d) {
        Option o = new Option();
        o.detected = d;
        o.url = d.url;
        o.hls = d.hls;
        if (d.size > 0) o.bytes = d.size;
        o.fileName = Util.suggestedFileName(d.url, pageTitle, d.hls);
        return o;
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
        final List<Option> options = new ArrayList<>();
        for (Detected d : items) {
            Option o = makeOption(d);
            o.loading = true;
            options.add(o);
        }
        final OptionAdapter adapter = new OptionAdapter(options);
        AlertDialog dlg = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Detected videos")
                .setAdapter(adapter, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        startOption(options.get(which));
                    }
                })
                .setNegativeButton("Close", null)
                .show();
        for (Option o : new ArrayList<>(options)) probeOption(o, options, adapter);
    }

    private final class OptionAdapter extends BaseAdapter {
        private final List<Option> options;

        OptionAdapter(List<Option> options) { this.options = options; }

        @Override public int getCount() { return options.size(); }
        @Override public Object getItem(int i) { return options.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            Option o = options.get(pos);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(Ui.dp(MainActivity.this, 20), Ui.dp(MainActivity.this, 10),
                    Ui.dp(MainActivity.this, 20), Ui.dp(MainActivity.this, 10));
            TextView title = Ui.text(MainActivity.this, o.fileName, 14, Ui.TEXT);
            title.setMaxLines(2);
            row.addView(title);
            TextView info = Ui.text(MainActivity.this, o.info(), 12, Ui.ACCENT);
            info.setPadding(0, Ui.dp(MainActivity.this, 3), 0, 0);
            row.addView(info);
            TextView host = Ui.text(MainActivity.this, Util.hostOf(o.url), 11, Ui.MUTED);
            row.addView(host);
            return row;
        }
    }

    /**
     * Gather resolution/duration/size in the background and refresh the list.
     * Everything touching {@code options} happens on the main thread.
     */
    private void probeOption(final Option o, final List<Option> options,
                             final OptionAdapter adapter) {
        // Capture headers on the UI thread: WebView must not be touched
        // from background threads.
        final Map<String, String> headers = pageHeaders(o.url);
        final String suggestionBase = o.fileName;
        if (o.hls) {
            bg.execute(new Runnable() {
                @Override public void run() {
                    List<Probe.HlsInfo> infos = null;
                    try {
                        infos = Probe.probeHls(o.url, headers);
                    } catch (Exception ignored) {
                    }
                    final List<Probe.HlsInfo> res = infos;
                    handler.post(new Runnable() {
                        @Override public void run() {
                            int idx = options.indexOf(o);
                            if (idx < 0) return;
                            if (res == null || res.isEmpty()) {
                                o.loading = false;
                                o.failed = true;
                            } else if (res.get(0).master) {
                                options.remove(idx);
                                int at = idx;
                                for (Probe.HlsInfo i : res) {
                                    options.add(at++, optionFromHls(o, i, suggestionBase));
                                }
                            } else {
                                applyHls(o, res.get(0));
                            }
                            adapter.notifyDataSetChanged();
                        }
                    });
                }
            });
        } else {
            bg.execute(new Runnable() {
                @Override public void run() {
                    long size = -1;
                    try {
                        Core.Response r = Core.get(o.url, headers, 0, 0);
                        try {
                            size = Core.totalFromContentRange(r.contentRange);
                            if (size <= 0 && r.code >= 200 && r.code < 300) {
                                size = r.contentLength;
                            }
                        } finally {
                            r.close();
                        }
                    } catch (Exception ignored) {
                    }
                    final long fsize = size;
                    handler.post(new Runnable() {
                        @Override public void run() {
                            if (fsize > 0) o.bytes = fsize;
                            adapter.notifyDataSetChanged();
                        }
                    });
                    // Duration and resolution straight from the media container.
                    String res = null;
                    double dur = 0;
                    MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                    try {
                        mmr.setDataSource(o.url, headers);
                        String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                        String w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                        String h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                        if (d != null) dur = Long.parseLong(d) / 1000.0;
                        if (w != null && h != null && !"0".equals(w) && !"0".equals(h)) {
                            res = w + "x" + h;
                        }
                    } catch (Exception ignored) {
                    } finally {
                        try { mmr.release(); } catch (Exception ignored) {}
                    }
                    final String fres = res;
                    final double fdur = dur;
                    handler.post(new Runnable() {
                        @Override public void run() {
                            o.resolution = fres;
                            o.durationSec = fdur;
                            o.loading = false;
                            if (fres == null && fdur <= 0 && o.bytes <= 0) o.failed = true;
                            if (fres != null) {
                                o.fileName = Fmt.withSuffix(o.fileName,
                                        Fmt.heightOf(fres) + "p");
                            }
                            adapter.notifyDataSetChanged();
                        }
                    });
                }
            });
        }
    }

    private void applyHls(Option o, Probe.HlsInfo i) {
        o.url = i.url;
        o.resolution = i.resolution;
        o.durationSec = i.durationSec;
        o.segments = i.segments;
        o.live = i.live;
        o.audioOnly = i.audioOnly;
        o.bytes = i.bytes;
        o.estimated = i.estimated;
        o.loading = false;
        o.master = i.master;
    }

    private Option optionFromHls(Option base, Probe.HlsInfo i, String baseName) {
        Option o = new Option();
        o.detected = base.detected;
        o.hls = true;
        applyHls(o, i);
        int h = Fmt.heightOf(i.resolution);
        String suffix = i.audioOnly ? "audio" : (h > 0 ? h + "p" : "");
        o.fileName = Fmt.withSuffix(baseName, suffix);
        return o;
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

    /** Entry point for a bare detected URL (download prompt from the page). */
    private void startDownloadFlow(final Detected d) {
        startOption(makeOption(d));
    }

    private void startOption(final Option o) {
        if (Store.folderUri(this) == null) {
            pendingAfterFolder = o;
            Toast.makeText(this, "Choose where to save videos first", Toast.LENGTH_LONG).show();
            pickFolder();
            return;
        }
        if (o.hls && !o.master && o.loading) {
            // Stream info not ready yet: fall back to asking for the quality.
            askQualityThenDownload(o);
        } else {
            showFilenameDialog(o);
        }
    }

    private void askQualityThenDownload(final Option o) {
        Toast.makeText(this, "Checking stream qualities…", Toast.LENGTH_SHORT).show();
        final Map<String, String> headers = pageHeaders(o.url);
        bg.execute(new Runnable() {
            @Override public void run() {
                List<Probe.HlsInfo> infos = null;
                try {
                    infos = Probe.probeHls(o.url, headers);
                } catch (Exception ignored) {
                    // Fall through: engine will surface the real error.
                }
                final List<Probe.HlsInfo> res = infos;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (res != null && res.size() > 1 && res.get(0).master) {
                            showQualityPicker(o, res);
                        } else {
                            if (res != null && res.size() == 1) applyHls(o, res.get(0));
                            showFilenameDialog(o);
                        }
                    }
                });
            }
        });
    }

    private void showQualityPicker(final Option base, final List<Probe.HlsInfo> infos) {
        final List<Option> picks = new ArrayList<>();
        for (Probe.HlsInfo i : infos) picks.add(optionFromHls(base, i, base.fileName));
        final OptionAdapter adapter = new OptionAdapter(picks);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Choose quality")
                .setAdapter(adapter, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        showFilenameDialog(picks.get(which));
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showFilenameDialog(final Option o) {
        final EditText input = new EditText(this);
        input.setText(o.fileName);
        input.setTextColor(Ui.TEXT);
        input.setSingleLine(true);
        input.setSelectAllOnFocus(true);
        int pad = Ui.dp(this, 20);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, Ui.dp(this, 8), pad, 0);
        wrap.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        String info = o.info().replace("  ·  reading info…", "");
        TextView infoView = Ui.text(this, info, 12, Ui.ACCENT);
        infoView.setPadding(0, Ui.dp(this, 8), 0, 0);
        wrap.addView(infoView);

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Download video")
                .setView(wrap)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Download", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        String ext = o.hls ? ".ts" : Util.extensionOf(o.url);
                        if (ext.isEmpty()) ext = ".mp4";
                        String name = Util.ensureExtension(input.getText().toString(), ext);
                        enqueueDownload(o, name);
                    }
                })
                .show();
    }

    private void enqueueDownload(Option o, String fileName) {
        Map<String, String> headers = pageHeaders(o.url);
        Task t = DownloadManager.get(this).enqueue(o.url, fileName, o.hls,
                headers.get("Referer"), headers.get("User-Agent"), headers.get("Cookie"));
        // Display-only info; saved with the task on its next persist.
        t.resolution = o.audioOnly ? null : o.resolution;
        t.durationSec = o.durationSec;
        t.estBytes = o.bytes;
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

    // flags is masked to READ|WRITE below; lint can't prove that through the variable
    @SuppressLint("WrongConstant")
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
                Option o = pendingAfterFolder;
                pendingAfterFolder = null;
                startOption(o);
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
