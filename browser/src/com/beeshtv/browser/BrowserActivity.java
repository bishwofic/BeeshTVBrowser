package com.beeshtv.browser;

import android.app.Activity;
import android.app.SearchManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.KeyCharacterMap;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.JavascriptInterface;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.ScriptHandler;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;

import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A browser for the remote. Pages sit under a bar (back, forward, reload, home, the address, voice,
 * ad blocking, desktop site, zoom, tabs, settings); the start screen (Start) has Home, Tabs, History,
 * Settings, Help and About. A pointer moves over everything with the D-pad, like a mouse: OK clicks
 * whatever is under it and pushing it against an edge scrolls. Menu jumps to the address to type.
 */
public class BrowserActivity extends Activity {

    static final String[][] ENGINES = {
            {"Google", "https://www.google.com/search?q="},
            {"DuckDuckGo", "https://duckduckgo.com/?q="},
            {"Bing", "https://www.bing.com/search?q="},
            {"Brave", "https://search.brave.com/search?q="},
    };
    /** Text size in TV mode, as a percentage: readable from the couch without breaking layouts. */
    static final int TV_TEXT = 100;
    /** Width pages are laid out at (then fitted to the screen): a desktop layout in both modes. */
    static final int TV_WIDTH = 1280, DESKTOP_WIDTH = 1280;
    static final float[] ZOOMS = {0.5f, 0.67f, 0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f};
    static final int REQ_VOICE = 7, REQ_MIC = 8, REQ_ROLE = 9;
    /** Each open page takes memory on a TV that has little; more than this and pages start reloading. */
    static final int MAX_TABS = 6;
    /** Hover is passed to the page at most this often while the pointer moves (players react to every move). */
    static final long HOVER_EVERY_MS = 60;

    /** One open page. Its WebView is made when it's first shown, so restored tabs cost nothing until then. */
    final class Tab {
        WebView web;
        String url, title;
        volatile String host;
        /** The website's own colour (its theme colour, or its background), for the bar. 0 until known. */
        int color;
        final AtomicInteger blocked = new AtomicInteger();
        ScriptHandler frameFix;
        /** Frames of this page with a video playing, and when each last said so (uptime ms). */
        final java.util.Map<String, Long> playing = new java.util.HashMap<>();
        /** Its back and forward history while the page itself is unloaded (see freeze). */
        Bundle state;
        /** The shown tab, unloaded while the browser was away: it loads again on return. */
        boolean frozen;
        /** When the page in this tab started loading (uptime ms). */
        long startedAt;

        String url() { return web != null && web.getUrl() != null ? web.getUrl() : url; }
        String title() { return web != null && web.getTitle() != null ? web.getTitle() : title; }
        boolean empty() { String u = url(); return u == null || u.startsWith("about:"); }
    }

    private SharedPreferences sp;
    private AdBlock adblock;
    private Dns dns;
    private Updater updater;
    private History history;
    private final Handler main = new Handler(Looper.getMainLooper());

    private FrameLayout root, pages;
    /** Behind the bar: takes the website's colour, so the bar looks like part of the site. */
    private View topStrip;
    private GradientDrawable barBg;
    private final List<ImageView> barButtons = new ArrayList<>();
    private TextView tip;
    private Start start;
    private Keyboard keyboard;
    private Voice voice;
    private Downloads downloads;
    /** A short message in a pill near the bottom ("Downloading…", "Video playing"), with one button. */
    private LinearLayout notice;
    private TextView noticeText, noticeAction;
    private Runnable noticeDo;
    private long offeredFullAt;
    /** What to do with the words once the microphone is allowed. */
    private java.util.function.Consumer<String> pendingVoice;
    /** The TV's own client hints (mobile, Android), and desktop ones (not mobile, Linux). */
    private androidx.webkit.UserAgentMetadata tvHints, desktopHints;
    /** A keyboard with letters was typed on; ours stays away until it's disconnected. */
    private boolean physicalKeyboard;
    private CursorView cursor;
    private LinearLayout bar;
    private EditText address;
    private TextView blockedCount, tabCount, updateBtn;
    private ImageView desktopBtn, shieldBtn;
    private View progress;
    private View fullscreen;
    private WebChromeClient.CustomViewCallback fullscreenDone;

    private final List<Tab> tabs = new ArrayList<>();
    private Tab tab;
    /** The current tab's page. */
    private WebView web;

    /** TV mode: the TV's own Chrome, minus "Mobile" so sites send their full version. Desktop: Chrome on Windows. */
    private String tvUA, desktopUA;
    /** The D-pad is moving between the bar's buttons (after Menu) rather than the pointer. */
    private boolean inBar;
    private long touchDownAt, backAt, hoverAt;
    private View hovered;

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // The TV's own keyboard never opens here: ours types into every field, and pages that ask for
        // the TV's would get its "use the keyboard on your mobile device" panel over the page instead.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        sp = getSharedPreferences("browser", MODE_PRIVATE);
        downloads = new Downloads(this);
        // Once, from the version with a Browsing mode setting: every site back to TV mode.
        if (!sp.getBoolean("modes_reset", false)) {
            SharedPreferences.Editor e = sp.edit().remove("mode").remove("desktop_default").putBoolean("modes_reset", true);
            for (String k : sp.getAll().keySet()) if (k.startsWith("desktop:")) e.remove(k);
            e.apply();
        }
        Ui.theme(sp.getBoolean("light", false));
        adblock = new AdBlock(this, sp);
        dns = new Dns(sp);
        dns.warmUp();
        updater = new Updater(this, sp);
        updater.onChange = this::onUpdateChanged;
        history = new History(this);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        String base = WebSettings.getDefaultUserAgent(this);
        // The stock WebView agent says "wv" and "Version/4.0", which some sites treat as a lesser
        // browser; without them it reads as Chrome on Android. The TV's model goes too, as in Chrome's
        // own agent ("K"): a model like "Smart TV Pro" gets Google's remote-control pages, which
        // want the TV's keyboard and ignore ours. Desktop mode reads as Chrome on Windows.
        tvUA = base.replace("; wv", "").replaceAll("Version/[\\d.]+ ", "").replace(" Mobile", "")
                .replaceFirst("\\(Linux; Android ([\\d.]+);[^)]*\\)", "(Linux; Android $1; K)");
        Matcher m = Pattern.compile("Chrome/([\\d.]+)").matcher(base);
        String chrome = m.find() ? m.group(1) : "124.0.0.0";
        String major = chrome.contains(".") ? chrome.substring(0, chrome.indexOf('.')) : chrome;
        desktopUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
                + major + ".0.0.0 Safari/537.36";

        // Pages under the bar; the start screen over both; the pointer over everything.
        int barTop = dp(16), barH = dp(56), pageTop = barTop + barH + dp(12);
        keyboard = new Keyboard(this);
        keyboard.setVisibility(View.GONE);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        // Holds focus while the pointer is in charge, so no field takes the D-pad.
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        topStrip = new View(this);
        root.addView(topStrip, new FrameLayout.LayoutParams(-1, pageTop, Gravity.TOP));
        pages = new FrameLayout(this);
        root.addView(pages, lp(-1, -1, Gravity.TOP, 0, pageTop, 0, 0));
        progress = new View(this);
        progress.setBackgroundColor(Ui.RED);
        progress.setPivotX(0);
        progress.setScaleX(0);
        root.addView(progress, lp(-1, dp(2), Gravity.TOP, 0, pageTop, 0, 0));
        root.addView(buildBar(), lp(-1, barH, Gravity.TOP, dp(24), barTop, dp(24), 0));
        start = new Start(this, sp);
        root.addView(start, new FrameLayout.LayoutParams(-1, -1));
        cursor = new CursorView(this);
        cursor.setListener(new CursorView.Listener() {
            @Override public void onMove(float x, float y) { endTvKeyboard(); hover(x, y); }
            @Override public void onEdge(float dx, float dy) {
                if (start.getVisibility() == View.VISIBLE) start.scrollBy(dy);
                else mouse(MotionEvent.ACTION_SCROLL, dx, dy);
            }
        });
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-2, dp(56), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        np.bottomMargin = dp(32);
        root.addView(buildNotice(), np);
        // Along the bottom edge; the keyboard itself is a card the size of its keys.
        root.addView(keyboard, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        voice = new Voice(this);
        root.addView(voice, new FrameLayout.LayoutParams(-1, -1));
        keyboard.setSize(keyboardSize());
        keyboard.setMic(() -> {
            Keyboard.Target t = keyboardTarget;
            listen(text -> { if (t != null) t.type(text); });
        });
        keyboard.setPhone(this::useTvKeyboard);
        // A page from history picked above the keys: it opens, as if typed and Go pressed.
        keyboard.setOnPick(url -> {
            Object f = keyboard.getTag();
            Keyboard.Target t = keyboardTarget;
            if (!(f instanceof EditText) || t == null) return;
            ((EditText) f).setText(url);
            ((EditText) f).setSelection(url.length());
            t.enter();
        });
        int c = CursorView.sizePx(this);
        root.addView(cursor, new FrameLayout.LayoutParams(c, c, Gravity.TOP | Gravity.START));
        // A keyboard going away (unplugged, switched off) brings ours back.
        getSystemService(android.hardware.input.InputManager.class).registerInputDeviceListener(
                new android.hardware.input.InputManager.InputDeviceListener() {
                    @Override public void onInputDeviceAdded(int id) { }
                    @Override public void onInputDeviceChanged(int id) { }
                    @Override public void onInputDeviceRemoved(int id) { physicalKeyboard = false; }
                }, main);
        setContentView(root);
        // From the TV's download service, another app, so it has to be let in.
        android.content.IntentFilter done = new android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(downloadDone, done, RECEIVER_EXPORTED);
        else registerReceiver(downloadDone, done);

        restoreTabs();
        if (b == null) showSplash();
        String url = b == null ? urlFrom(getIntent()) : null;
        if (url != null) openFromOutside(url);
        else if (b != null && b.getBoolean("sheet", false) && !tab.empty()) {
            hideStart();
            showSheet(Start.Page.valueOf(b.getString("page", "SETTINGS")));
        }
        else if (b != null && b.getBoolean("on_start", true)) showStart(Start.Page.valueOf(b.getString("page", "HOME")));
        // Opening the browser again picks up the tab you were on; Home only when that tab is empty.
        else if (!tab.empty()) hideStart();
        else showStart(Start.Page.HOME);
        // First time: the setup list (default browser, microphone, updates) before anything else.
        if (b == null && url == null && !sp.getBoolean("welcomed", false)) showStart(Start.Page.WELCOME);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String url = urlFrom(i);
        if (url != null) openFromOutside(url);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
        updater.check(false);
        adblock.refreshIfDue(false, null);
        if (start.getVisibility() == View.VISIBLE) { start.refresh(); start.show(start.page()); }
        onUpdateChanged();
    }

    /** Switching theme rebuilds the screen; this brings back the page you were on. */
    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("on_start", start.getVisibility() == View.VISIBLE);
        out.putBoolean("sheet", start.isSheet());
        out.putString("page", start.page().name());
    }

    @Override
    protected void onPause() {
        saveTabs();
        if (web != null) web.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(downloadDone);
        voice.release();
        for (Tab t : tabs) if (t.web != null) t.web.destroy();
        super.onDestroy();
    }

    /** A link opened from another app, or a search handed to us. */
    private String urlFrom(Intent i) {
        if (i == null) return null;
        if (Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) return i.getDataString();
        if (Intent.ACTION_WEB_SEARCH.equals(i.getAction())) {
            String q = i.getStringExtra(SearchManager.QUERY);
            if (q != null && !q.trim().isEmpty()) return searchOrUrl(q);
        }
        return null;
    }

    /** A link from another app gets its own tab, unless the current one is empty. */
    private void openFromOutside(String url) {
        if (!tab.empty() && tabs.size() < MAX_TABS) select(addTab());
        load(url);
    }

    // ---------------------------------------------------------------- tabs

    List<Tab> tabs() { return tabs; }

    /** The tabs with a website in them; an empty tab is just Home and isn't counted. */
    List<Tab> openTabs() {
        List<Tab> out = new ArrayList<>();
        for (Tab t : tabs) if (!t.empty()) out.add(t);
        return out;
    }
    Tab currentTab() { return tab; }

    private Tab addTab() {
        Tab t = new Tab();
        tabs.add(t);
        return t;
    }

    /**
     * Shows a tab. The one it replaces is unloaded (its history kept), so only the page on screen
     * holds memory: a TV has under 2 GB for everything, and each page kept loaded costs 100 MB or more.
     * Going back to a tab loads its page again.
     */
    private void select(Tab t) {
        if (tab != null && tab != t) freeze(tab, false);
        tab = t;
        if (t.web == null) {
            t.web = buildWebView(t);
            pages.addView(t.web, new FrameLayout.LayoutParams(-1, -1));
        }
        if (t.frozen || t.web.getUrl() == null) thaw(t);
        web = t.web;
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        web.onResume();
        web.setVisibility(View.VISIBLE);
        refreshBar();
        stayAwake();
    }

    /**
     * Unloads a tab's page, keeping its address and back/forward history. A tab in the background
     * lets go of its WebView altogether; the shown one (keep) gets a fresh, empty one, so the screen
     * always has a page view, and loads again when the browser comes back (thaw).
     */
    private void freeze(Tab t, boolean keep) {
        if (t.web == null) return;
        if (t.frozen) {
            // Already unloaded; a background tab doesn't need even the empty view.
            if (!keep) { pages.removeView(t.web); t.web.destroy(); t.web = null; }
            return;
        }
        String u = t.url(), title = t.title();
        Bundle state = new Bundle();
        t.state = !t.empty() && t.web.saveState(state) != null ? state : null;
        t.url = t.empty() ? null : u;
        t.title = title;
        t.playing.clear();
        pages.removeView(t.web);
        t.web.destroy();
        t.web = null;
        if (keep) {
            t.web = buildWebView(t);
            // Nothing in it: Android may end its page process whenever it needs the memory.
            t.web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_WAIVED, true);
            t.web.setVisibility(t == tab ? View.VISIBLE : View.INVISIBLE);
            pages.addView(t.web, new FrameLayout.LayoutParams(-1, -1));
            t.frozen = true;
            if (t == tab) web = t.web;
        }
    }

    /** Loads a tab's page again: its history as it was, or just its address. */
    private void thaw(Tab t) {
        t.frozen = false;
        if (t == tab) t.web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        if (t.url == null) return;
        applyAgentFor(t.web, t.url);
        if (t.state == null || t.web.restoreState(t.state) == null) t.web.loadUrl(t.url);
        t.state = null;
    }

    /** Away from the browser this long, the page on screen is unloaded too; it loads again on return. */
    private static final long FREEZE_AFTER_MS = 60_000;
    private final Runnable freezeAll = () -> { for (Tab x : tabs) freeze(x, x == tab); };

    @Override
    protected void onStart() {
        super.onStart();
        main.removeCallbacks(freezeAll);
        if (tab != null && tab.frozen) thaw(tab);
    }

    @Override
    protected void onStop() {
        super.onStop();
        main.removeCallbacks(freezeAll);
        main.postDelayed(freezeAll, FREEZE_AFTER_MS);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // The TV is short of memory while the browser is out of sight: let the page go now.
        if (level >= TRIM_MEMORY_BACKGROUND) { main.removeCallbacks(freezeAll); freezeAll.run(); }
    }

    void switchTab(Tab t) {
        select(t);
        if (t.empty()) showStart(Start.Page.HOME); else hideStart();
    }

    void newTab() {
        if (tabs.size() >= MAX_TABS) {
            toast("Close a tab first. " + MAX_TABS + " is the most this TV can keep open");
            return;
        }
        select(addTab());
        showStart(Start.Page.HOME);
        start.focusSearch();
    }

    void closeTab(Tab t) {
        int i = tabs.indexOf(t);
        if (i < 0) return;
        tabs.remove(i);
        if (t.web != null) {
            pages.removeView(t.web);
            t.web.destroy();
        }
        if (t == tab) {
            tab = null;
            if (tabs.isEmpty()) addTab();
            select(tabs.get(Math.min(i, tabs.size() - 1)));
        }
        refreshBar();
        saveTabs();
    }

    private void saveTabs() {
        JSONArray a = new JSONArray();
        for (Tab t : tabs) a.put(t.empty() ? "" : t.url());
        sp.edit().putString("tabs", a.toString()).putInt("tab_now", tabs.indexOf(tab)).apply();
    }

    private void restoreTabs() {
        try {
            JSONArray a = new JSONArray(sp.getString("tabs", "[]"));
            for (int i = 0; i < a.length() && i < MAX_TABS; i++) {
                Tab t = addTab();
                String u = a.getString(i);
                t.url = u.isEmpty() ? null : u;
                t.host = hostOf(t.url);
            }
        } catch (Exception ignored) { }
        if (tabs.isEmpty()) addTab();
        select(tabs.get(Math.max(0, Math.min(sp.getInt("tab_now", 0), tabs.size() - 1))));
    }

    // ---------------------------------------------------------------- a page

    /**
     * A page that never asks the TV for its keyboard: typing reaches it as key presses, from a real
     * keyboard or from ours (shown when a field on the page takes focus).
     */
    static final class PageView extends WebView {
        /** The TV's own keyboard may type here (the phone key on ours): see useTvKeyboard. */
        boolean ime;
        /** Its user agent, for fetches off the main thread, where the WebView can't be asked (Segments). */
        volatile String agent;
        PageView(android.content.Context c) { super(c); }
        @Override public InputConnection onCreateInputConnection(EditorInfo out) { return ime ? super.onCreateInputConnection(out) : null; }
        @Override public boolean onCheckIsTextEditor() { return ime && super.onCheckIsTextEditor(); }
    }

    /** Called by assets/frames.js: a text field on the page gained or lost focus, or a request is due. */
    final class InputBridge {
        private final Tab tab;
        InputBridge(Tab t) { tab = t; }
        @JavascriptInterface public void focus() { main.post(() -> pageFieldFocused(tab, true)); }
        @JavascriptInterface public void blur() { main.post(() -> pageFieldFocused(tab, false)); }
        /** A real video started playing in a frame: offer to show it full screen. */
        @JavascriptInterface public void video(String frame) { main.post(() -> offerFullscreen(tab)); }
        /** A frame's video started or stopped playing; frames that are playing repeat it now and then. */
        @JavascriptInterface public void playing(String frame, boolean on) {
            main.post(() -> {
                if (on) tab.playing.put(frame, SystemClock.uptimeMillis()); else tab.playing.remove(frame);
                stayAwake();
            });
        }
        /** Asked by pages as they start: hide ad boxes (and on YouTube, its in-video ads)? */
        @JavascriptInterface public boolean adsOn(String host) {
            String h = host == null ? null : History.hostOf("https://" + host);
            return adblock.enabled() && !adsAllowed(h);
        }

        /** Asked by the page as it starts: how wide to lay itself out before fitting to the screen. */
        @JavascriptInterface public int layoutWidth(String host) {
            return desktopFor(host == null ? null : History.hostOf("https://" + host)) ? DESKTOP_WIDTH : TV_WIDTH;
        }

        /** Asked by the page before it fetches: would this be blocked here? Answers at once. */
        @JavascriptInterface public boolean blocks(String url) {
            String host = Uri.parse(url).getHost();
            boolean no = host != null && !adsAllowed(tab.host) && (adblock.blocks(host) || dns.blocks(host, false));
            if (no) {
                int n = tab.blocked.incrementAndGet();
                main.post(() -> { if (tab == BrowserActivity.this.tab) showBlocked(n); });
            }
            return no;
        }
    }

    private WebView buildWebView(Tab t) {
        WebView w = new PageView(this);
        // No frame around the page when it has focus: the pointer shows where you are.
        w.setDefaultFocusHighlightEnabled(false);
        w.addJavascriptInterface(new InputBridge(t), "BeeshTVInput");
        w.setBackgroundColor(Ui.BG);
        w.setFocusable(true);
        w.setVerticalScrollBarEnabled(false);
        w.setHorizontalScrollBarEnabled(false);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        // No pinch zoom on a TV; zoom is per site, from the bar.
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        // Pop-ups come to onCreateWindow: blocked, or opened in this tab when they come from a click.
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setAllowFileAccess(false);
        s.setUserAgentString(tvUA);
        if (w instanceof PageView) ((PageView) w).agent = tvUA;
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);
        // WebView tells every site which app it's in (X-Requested-With); players use it to refuse
        // "apps". Send it to nobody.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, java.util.Collections.emptySet());
        }
        installFrameFix(t, w);
        // Where the pointer jumps to; the page answers here, from inside a player's frame too.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(w, "beeshtvJump", java.util.Collections.singleton("*"),
                    (view, message, origin, isMainFrame, reply) -> {
                        if (isMainFrame && view == web) jumpAnswer(message.getData());
                    });
        }

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String scheme = u.getScheme() == null ? "" : u.getScheme();
                if (!scheme.equals("http") && !scheme.equals("https")) return openElsewhere(u.toString());
                // A page sending the whole tab to an ad (a click on a stream's player, often): it stays.
                // When the page was only a stop on the way ("Redirecting…", a link that's really an ad),
                // the tab goes back to where you clicked, rather than sit on an empty page.
                if (r.isForMainFrame() && !sameSite(u.getHost(), t.host) && adHost(t, u.getHost())) {
                    blockedJump(t, u.getHost(), "an ad");
                    if (SystemClock.uptimeMillis() - t.startedAt < 5000 && v.canGoBack()) v.goBack();
                    return true;
                }
                // Never the phone version of a site.
                if (r.isForMainFrame()) {
                    String full = fullSite(u.toString());
                    if (!full.equals(u.toString())) { applyAgentFor(v, full); v.loadUrl(full); return true; }
                }
                // Switching between the phone and desktop agent means loading the page afresh.
                if (r.isForMainFrame() && applyAgentFor(v, u.toString())) { v.loadUrl(u.toString()); return true; }
                return false;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String host = r.getUrl().getHost();
                // A whole site the DNS service blocks (malware, phishing, and for AdGuard ads too).
                if (r.isForMainFrame()) return dns.blocks(host, true) ? blockedPage(host) : null;
                // Ads and trackers inside the page, unless they're allowed on this site.
                if (adsAllowed(t.host) || !adblock.blocks(host) && !dns.blocks(host, false)) {
                    // A live stream's pieces over several connections, for servers far away (Segments).
                    String agent = v instanceof PageView ? ((PageView) v).agent : null;
                    try {
                        return agent != null && Segments.wants(r) ? Segments.fetch(r, agent) : null;
                    } catch (Throwable e) {
                        return null;
                    }
                }
                int n = t.blocked.incrementAndGet();
                if (t == tab) main.post(() -> { if (t == tab) showBlocked(n); });
                return BLOCKED;
            }

            @Override
            public void onPageStarted(WebView v, String url, Bitmap favicon) {
                t.startedAt = SystemClock.uptimeMillis();
                t.host = hostOf(url);
                t.blocked.set(0);
                t.playing.clear();
                if (t == tab) stayAwake();
                if (t == tab) hideTip();
                if (t == tab) refreshBar();
            }

            @Override
            public void onPageCommitVisible(WebView v, String url) { readColor(t, v); }

            // Sites that change page without loading one (ppv's stream pages, say): the bar follows,
            // and the tab remembers the page, so opening the browser again comes back to it.
            @Override
            public void doUpdateVisitedHistory(WebView v, String url, boolean reload) {
                if (reload) return;
                main.post(() -> {
                    saveTabs();
                    if (t == tab) refreshBar();
                });
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                history.add(url, v.getTitle());
                readColor(t, v);
                // Kept as it goes, so tabs survive the app being stopped without warning (updates).
                saveTabs();
                applyZoom(v);
                if (t == tab) refreshBar();
            }

            @Override
            public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) {
                // The page's renderer crashed or was killed for memory: start over rather than close.
                saveTabs();
                recreate();
                return true;
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) {
                if (t != tab) return;
                progress.animate().cancel();
                progress.setAlpha(1f);
                progress.animate().scaleX(p / 100f).setDuration(200).start();
                if (p >= 100) progress.animate().alpha(0f).setStartDelay(300).setDuration(300).start();
            }

            @Override public void onShowCustomView(View v, CustomViewCallback done) {
                if (t == tab) enterFullscreen(v, done); else done.onCustomViewHidden();
            }
            @Override public void onHideCustomView() { exitFullscreen(); }

            @Override public void onPermissionRequest(PermissionRequest r) { r.deny(); }

            /**
             * window.open and target=_blank. A click on a link opens it here, in this tab; anything a
             * page opens on its own is a pop-up, dropped while pop-ups are blocked.
             *
             * Streaming sites lay an invisible link over the player, so the first click on Play opens an
             * ad. Where that would take this tab off the page, it's dropped: an ad or tracker host, any
             * other site from a page with a video player, or an app link. Links within a site, and to
             * other sites from pages without a player, open as before.
             */
            @Override
            public boolean onCreateWindow(WebView v, boolean dialog, boolean userGesture, android.os.Message result) {
                if (!userGesture && popupsBlocked()) return false;
                WebView catcher = new WebView(BrowserActivity.this);
                boolean[] done = {false};
                catcher.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView c, WebResourceRequest r) {
                        if (done[0]) return true;
                        done[0] = true;
                        Uri target = r.getUrl();
                        String u = target.toString(), h = target.getHost();
                        String scheme = target.getScheme() == null ? "" : target.getScheme();
                        main.post(c::destroy);
                        if (!scheme.equals("http") && !scheme.equals("https") || adHost(t, h)) {
                            blockedJump(t, h != null ? h : scheme, "a pop-up");
                        } else if (sameSite(h, t.host) || !popupsBlocked() || adsAllowed(t.host)) {
                            applyAgentFor(v, u);
                            v.loadUrl(u);
                        } else {
                            v.evaluateJavascript(HAS_PLAYER, has -> {
                                if ("true".equals(has)) { blockedJump(t, h, "a pop-up"); return; }
                                applyAgentFor(v, u);
                                v.loadUrl(u);
                            });
                        }
                        return true;
                    }
                });
                // To the page, its window opened, as in any browser: it loses focus for a moment
                // (assets/frames.js), so a player that waits on its ad going up starts playing.
                if (popupsBlocked()) v.evaluateJavascript("window.__beeshtvPopped && window.__beeshtvPopped()", null);
                // A pop-up that never goes anywhere (written into by its opener) is let go of.
                main.postDelayed(() -> { if (!done[0]) { done[0] = true; catcher.destroy(); } }, 10_000);
                ((WebView.WebViewTransport) result.obj).setWebView(catcher);
                result.sendToTarget();
                return true;
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                cb.invoke(origin, false, false);
            }

            /** No grey play-button placeholder over videos before they start. */
            @Override public Bitmap getDefaultVideoPoster() {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }
        });
        w.setDownloadListener((url, ua, disposition, mime, length) -> {
            // A tab opened only for the file (a link from another app, or one that opens a new tab)
            // has nothing to show; it closes, as in Chrome.
            if (w.copyBackForwardList().getSize() == 0) {
                closeTab(t);
                if (tab.empty()) showStart(Start.Page.HOME);
            }
            download(url, ua, disposition, mime);
        });
        return w;
    }

    /**
     * Before any of a page's own scripts, in every frame: keep frames unsandboxed and, with pop-ups
     * blocked, give window.open a stand-in (assets/frames.js). Set again when the pop-up setting changes.
     */
    private void installFrameFix(Tab t, WebView w) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return;
        if (t.frameFix != null) t.frameFix.remove();
        String script;
        try (java.io.InputStream in = getAssets().open("frames.js")) {
            byte[] b = new byte[in.available()];
            int n = in.read(b);
            script = new String(b, 0, Math.max(0, n), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            return;
        }
        if (popupsBlocked()) script = "window.__beeshtvBlockPopups = true;\n" + script;
        if (lighterPages()) script = "window.__beeshtvLight = true;\n" + script;
        script = "window.__beeshtvScreen = " + Math.round(getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density) + ";\n" + script;
        t.frameFix = WebViewCompat.addDocumentStartJavaScript(w, script, java.util.Collections.singleton("*"));
    }

    /**
     * A blocked request fails, as it would with any ad blocker. (An empty "200 OK" instead would look to
     * the page, and to ad-block tests, as if the ad had loaded.)
     */
    private static final WebResourceResponse BLOCKED;
    static {
        BLOCKED = new WebResourceResponse("text/plain", "utf-8", null);
        BLOCKED.setStatusCodeAndReasonPhrase(403, "Blocked");
    }

    /** The website's own colour: its theme-color, else the background of the page. */
    private static final String PAGE_COLOR = "(function(){var m=document.querySelector('meta[name=\"theme-color\"]:not([media]),meta[name=\"theme-color\"]');"
            + "if(m&&m.content)return m.content;var b=document.body&&getComputedStyle(document.body).backgroundColor;"
            + "if(!b||b==='transparent'||/rgba\\(0, 0, 0, 0\\)/.test(b))b=getComputedStyle(document.documentElement).backgroundColor;"
            + "return b||'';})()";

    /** Reads the website's colour; the bar follows it while that tab is shown. */
    private void readColor(Tab t, WebView v) {
        v.evaluateJavascript(PAGE_COLOR, value -> {
            int c = parseColor(value);
            if (c == t.color) return;
            t.color = c;
            if (t == tab) paintBar();
        });
    }

    /** "#abc", "#aabbcc", "rgb(…)" or "rgba(…)" (as a JSON string); white when unknown or see-through. */
    static int parseColor(String json) {
        try {
            String s = json == null ? "" : json.replace("\"", "").trim().toLowerCase(java.util.Locale.ROOT);
            if (s.startsWith("#")) {
                String h = s.substring(1);
                if (h.length() == 3) h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
                if (h.length() >= 6) return 0xFF000000 | Integer.parseInt(h.substring(0, 6), 16);
            }
            Matcher m = Pattern.compile("rgba?\\(\\s*([\\d.]+)[,\\s]+([\\d.]+)[,\\s]+([\\d.]+)(?:[,\\s/]+([\\d.]+))?").matcher(s);
            if (m.find()) {
                if (m.group(4) != null && Float.parseFloat(m.group(4)) < 0.5f) return 0xFFFFFFFF;
                return 0xFF000000 | Math.round(Float.parseFloat(m.group(1))) << 16
                        | Math.round(Float.parseFloat(m.group(2))) << 8 | Math.round(Float.parseFloat(m.group(3)));
            }
        } catch (RuntimeException ignored) { }
        return 0xFFFFFFFF;
    }

    /**
     * The bar in the website's colour: the strip behind it the same, the bar a step off it, and icons
     * and text dark or light, whichever reads on it.
     */
    private void paintBar() {
        int bg = tab != null && tab.color != 0 ? tab.color : Ui.BG;
        boolean darkSite = Ui.luminance(bg) < 0.55f;
        int fg = darkSite ? 0xFFF4F1F0 : 0xFF1C1717;
        topStrip.setBackgroundColor(bg);
        barBg.setColor(Ui.mix(bg, fg, 0.06f));
        int hover = Ui.alpha(fg, 0.12f), selected = Ui.alpha(fg, 0.08f);
        for (ImageView b : barButtons) {
            b.setBackground(Ui.surface(this, 10, 0, hover, selected));
            // What's switched on is red (blocking on this site, the desktop site), so it can be seen at a glance.
            boolean on = b == shieldBtn ? shielded() : b == desktopBtn && tab != null && desktopFor(tab.host);
            b.setImageTintList(ColorStateList.valueOf(on ? Ui.RED : Ui.alpha(fg, b == shieldBtn ? 0.45f : 0.8f)));
        }
        address.setBackground(Ui.surface(this, 10, Ui.alpha(fg, 0.07f), hover, selected));
        address.setTextColor(fg);
        address.setHintTextColor(Ui.alpha(fg, 0.5f));
        address.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_search, Ui.alpha(fg, 0.5f), 16), null, null, null);
        tabCount.setTextColor(Ui.alpha(fg, 0.55f));
        updateBtn.setTextColor(fg);
        updateBtn.setBackground(Ui.surface(this, 8, Ui.alpha(fg, 0.08f), hover, selected));
    }

    private boolean shielded() { return tab != null && adblock.enabled() && !adsAllowed(tab.host); }

    /** Shown in place of a site the DNS service blocks. */
    private WebResourceResponse blockedPage(String host) {
        String html = "<!doctype html><meta name=viewport content='width=device-width'>"
                + "<body style='margin:0;height:100vh;display:flex;flex-direction:column;align-items:center;"
                + "justify-content:center;background:" + Ui.css(Ui.BG) + ";color:" + Ui.css(Ui.TEXT) + ";font:20px system-ui,sans-serif'>"
                + "<div style='font-size:36px;font-weight:500;margin-bottom:14px'>Blocked</div>"
                + "<div style='opacity:.75'>" + TextUtils.htmlEncode(host) + " is blocked by " + dns.name() + "</div>"
                + "<div style='opacity:.5;margin-top:10px;font-size:16px'>Settings, Blocking, DNS protection picks the service or turns it off</div>";
        return new WebResourceResponse("text/html", "utf-8", new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
    }

    private boolean adsAllowed(String host) { return host != null && sp.getBoolean("ads_ok:" + host, false); }

    /** An ad or tracker host, while ads are blocked on the tab's site. */
    private boolean adHost(Tab t, String host) {
        return host != null && adblock.enabled() && !adsAllowed(t.host)
                && (adblock.blocks(host) || dns.blocks(host, false));
    }

    /** The page has a video player, in itself or in a frame: a pop-up from it is almost always an ad. */
    private static final String HAS_PLAYER = "!!document.querySelector('video,iframe[allowfullscreen],"
            + "iframe[allow*=\"autoplay\"],iframe[allow*=\"fullscreen\"],iframe[src*=\"embed\"],iframe[src*=\"player\"]')";

    /** A pop-up or jump to an ad, kept from the tab: counted with the rest, and said once. */
    private void blockedJump(Tab t, String host, String what) {
        int n = t.blocked.incrementAndGet();
        main.post(() -> {
            if (t != tab) return;
            showBlocked(n);
            long now = SystemClock.uptimeMillis();
            if (now - lastJumpToast > 4000) { lastJumpToast = now; toast("Blocked " + what + (host == null ? "" : " to " + host)); }
        });
    }
    private long lastJumpToast;

    /** Same website: example.com, www.example.com and player.example.com; example.co.uk alike. */
    static boolean sameSite(String a, String b) {
        return a != null && b != null && site(a).equals(site(b));
    }

    private static String site(String host) {
        String[] p = host.toLowerCase(java.util.Locale.ROOT).split("\\.");
        int n = p.length;
        if (n <= 2) return host.toLowerCase(java.util.Locale.ROOT);
        // Two-part endings such as co.uk and com.au keep one more label.
        int keep = p[n - 1].length() == 2 && p[n - 2].length() <= 3 ? 3 : 2;
        return String.join(".", java.util.Arrays.copyOfRange(p, n - keep, n));
    }

    /** intent:, market:, mailto: and the like go to whatever app handles them, if any. */
    private boolean openElsewhere(String url) {
        try {
            Intent i = url.startsWith("intent:") ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    : new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            i.setComponent(null);
            startActivity(i);
        } catch (Exception e) {
            toast("No app on this TV opens that link");
        }
        return true;
    }

    /** From Home or History: in a new tab, so the site you had open stays where it was. */
    void open(String text) { openInNewTab(searchOrUrl(text)); }
    void openUrl(String url) { openInNewTab(url); }

    private void openInNewTab(String url) {
        if (!tab.empty()) {
            if (tabs.size() < MAX_TABS) select(addTab());
            else toast("Opened in this tab. " + MAX_TABS + " is the most this TV keeps open");
        }
        load(url);
    }

    void closeAllTabs() {
        for (Tab t : new ArrayList<>(tabs)) {
            if (t.web != null) { pages.removeView(t.web); t.web.destroy(); }
        }
        tabs.clear();
        tab = null;
        select(addTab());
        saveTabs();
        refreshBar();
    }

    private void load(String url) {
        url = fullSite(url);
        hideStart();
        applyAgentFor(web, url);
        web.loadUrl(url);
        address.setText(shown(url));
        exitBar();
    }

    /** How often each phone-site host was sent back to; past a few, it's a phone-only site and left alone. */
    private final java.util.Map<String, Integer> mobileTries = new java.util.HashMap<>();

    /**
     * The full version of a phone-site address: m.youtube.com becomes www.youtube.com and
     * en.m.wikipedia.org becomes en.wikipedia.org.
     */
    String fullSite(String url) {
        Uri u = Uri.parse(url);
        String h = u.getHost();
        if (h == null) return url;
        String to = null;
        if (h.startsWith("m.") && h.indexOf('.', 2) > 0) to = "www." + h.substring(2);
        else if (h.contains(".m.")) to = h.replaceFirst("\\.m\\.", ".");
        else if (h.startsWith("mobile.") && h.indexOf('.', 7) > 0) to = "www." + h.substring(7);
        if (to == null) return url;
        int tries = mobileTries.merge(h, 1, Integer::sum);
        if (tries > 3) return url;
        return u.buildUpon().encodedAuthority(to + (u.getPort() > 0 ? ":" + u.getPort() : "")).build().toString();
    }

    /** A web address opens as is (https:// added); anything else is searched. */
    private String searchOrUrl(String text) {
        String t = text.trim();
        if (t.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) return t;
        if (!t.contains(" ") && (t.matches("(?i)^[a-z0-9-]+(\\.[a-z0-9-]+)+(:\\d+)?(/.*)?$") || t.startsWith("localhost"))) {
            return "https://" + t;
        }
        try {
            return engineEntry()[1] + URLEncoder.encode(t, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return engineEntry()[1] + t;
        }
    }

    int engine() { return Math.floorMod(sp.getInt("engine", 0), ENGINES.length); }
    private String[] engineEntry() { return ENGINES[engine()]; }

    private static String shown(String url) {
        return url == null || url.startsWith("about:") ? "" : url;
    }

    private static String hostOf(String url) {
        if (url == null || url.startsWith("about:")) return null;
        return History.hostOf(url);
    }

    // ---- desktop site and zoom, both remembered per site

    private boolean desktopFor(String host) {
        boolean byDefault = desktopDefault();
        return host == null ? byDefault : sp.getBoolean("desktop:" + host, byDefault);
    }

    /** Sets the user agent (and text size) this address wants; true if the agent changed. */
    private boolean applyAgentFor(WebView w, String url) {
        boolean desktop = desktopFor(hostOf(url));
        String want = desktop ? desktopUA : tvUA;
        WebSettings s = w.getSettings();
        s.setTextZoom(desktop ? 100 : TV_TEXT);
        // Chrome also tells sites "mobile, Android" in separate hints; desktop has to change those too.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            if (tvHints == null) {
                tvHints = WebSettingsCompat.getUserAgentMetadata(s);
                tvHints = new androidx.webkit.UserAgentMetadata.Builder(tvHints).setMobile(false).setModel("").build();
                desktopHints = new androidx.webkit.UserAgentMetadata.Builder(tvHints)
                        .setMobile(false).setPlatform("Windows").setPlatformVersion("10.0.0").setModel("")
                        .setArchitecture("x86").setBitness(64).build();
            }
            WebSettingsCompat.setUserAgentMetadata(s, desktop ? desktopHints : tvHints);
        }
        if (w instanceof PageView) ((PageView) w).agent = want;
        if (want.equals(s.getUserAgentString())) return false;
        s.setUserAgentString(want);
        return true;
    }

    private void toggleDesktop() {
        String host = hostOf(web.getUrl());
        if (host == null) return;
        boolean on = !desktopFor(host);
        sp.edit().putBoolean("desktop:" + host, on).apply();
        toast(on ? "Desktop site for " + host : "Phone site for " + host);
        applyAgentFor(web, web.getUrl());
        web.reload();
        refreshBar();
    }

    private float zoomFor(String host) { return host == null ? 1f : sp.getFloat("zoom:" + host, 1f); }

    private void stepZoom(int dir) {
        String host = hostOf(web.getUrl());
        if (host == null) return;
        float z = zoomFor(host);
        int i = 0;
        for (int k = 0; k < ZOOMS.length; k++) if (Math.abs(ZOOMS[k] - z) < 0.01f) i = k;
        i = Math.max(0, Math.min(ZOOMS.length - 1, i + dir));
        sp.edit().putFloat("zoom:" + host, ZOOMS[i]).apply();
        applyZoom(web);
        toast("Zoom " + Math.round(ZOOMS[i] * 100) + "%");
    }

    private void applyZoom(WebView w) {
        float z = zoomFor(hostOf(w.getUrl()));
        if (z == 1f && w.getTag() == null) return;
        w.setTag(z == 1f ? null : z);
        w.evaluateJavascript("document.documentElement.style.zoom='" + (z == 1f ? "" : String.valueOf(z)) + "'", null);
    }

    // ---- settings, used by Start

    String engineName() { return engineEntry()[0]; }

    void setEngine(int i) {
        sp.edit().putInt("engine", i).apply();
        address.setHint("Search " + engineName() + " or type a web address");
    }

    Dns dns() { return dns; }
    AdBlock adblock() { return adblock; }
    Updater updater() { return updater; }
    History history() { return history; }

    void toggleAds() {
        adblock.setEnabled(!adblock.enabled());
        refreshBar();
    }

    boolean popupsBlocked() { return sp.getBoolean("block_popups", true); }

    /** Backdrop blur off, looping decorations paused while a video plays (see assets/frames.js). */
    boolean lighterPages() { return sp.getBoolean("lighter_pages", true); }

    void toggleLighterPages() {
        sp.edit().putBoolean("lighter_pages", !lighterPages()).apply();
        for (Tab t : tabs) {
            if (t.web == null) continue;
            installFrameFix(t, t.web);
            if (!t.empty()) t.web.reload();
        }
    }

    void togglePopups() {
        sp.edit().putBoolean("block_popups", !popupsBlocked()).apply();
        for (Tab t : tabs) if (t.web != null) installFrameFix(t, t.web);
    }

    /**
     * Every site starts in TV mode, which already gets the desktop layout. Desktop mode (Chrome on
     * Windows) is only for the odd site that insists, switched per site from the bar.
     */
    boolean desktopDefault() { return false; }

    /**
     * The globe and name on the dark background for a moment as the browser opens, fading into it,
     * so the first frame is never a blank screen while the page engine starts.
     */
    private void showSplash() {
        LinearLayout s = new LinearLayout(this);
        s.setOrientation(LinearLayout.VERTICAL);
        s.setGravity(Gravity.CENTER);
        s.setBackgroundColor(0xFF0B0A0A);
        s.setClickable(true);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.mark);
        mark.setImageTintList(ColorStateList.valueOf(0xFFF4F1F0));
        s.addView(mark, new LinearLayout.LayoutParams(dp(72), dp(72)));
        TextView name = Ui.text(this, 22, 500, 0xFFF4F1F0);
        android.text.SpannableStringBuilder n = new android.text.SpannableStringBuilder("BEESH Browser");
        n.setSpan(new android.text.style.ForegroundColorSpan(0xB3F4F1F0), 6, n.length(), 0);
        name.setText(n);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-2, -2);
        np.topMargin = dp(18);
        s.addView(name, np);
        root.addView(s, new FrameLayout.LayoutParams(-1, -1));
        mark.setScaleX(0.9f);
        mark.setScaleY(0.9f);
        mark.animate().scaleX(1f).scaleY(1f).setDuration(500).start();
        main.postDelayed(() -> s.animate().alpha(0f).setDuration(320)
                .withEndAction(() -> root.removeView(s)).start(), 700);
    }

    // ---- standalone setup: default browser, microphone, updates

    boolean isDefaultBrowser() {
        // Roles are Android 10 on; before that, whichever app answers web links is the browser.
        android.app.role.RoleManager rm = android.os.Build.VERSION.SDK_INT >= 29
                ? getSystemService(android.app.role.RoleManager.class) : null;
        if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)) {
            return rm.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER);
        }
        android.content.pm.ResolveInfo r = getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && getPackageName().equals(r.activityInfo.packageName);
    }

    void askDefaultBrowser() {
        // Roles are Android 10 on; before that, whichever app answers web links is the browser.
        android.app.role.RoleManager rm = android.os.Build.VERSION.SDK_INT >= 29
                ? getSystemService(android.app.role.RoleManager.class) : null;
        try {
            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)) {
                startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER), REQ_ROLE);
                return;
            }
        } catch (RuntimeException ignored) { }
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } catch (RuntimeException e) {
            toast("Choose BEESH Browser and Always the next time an app opens a web page");
        }
    }

    boolean micAllowed() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    void askMic() { requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC); }

    void finishWelcome() {
        sp.edit().putBoolean("welcomed", true).apply();
        start.show(Start.Page.HOME);
    }

    void exit() {
        saveTabs();
        finishAndRemoveTask();
    }

    /** Dark or light: everything is drawn again in the new colours, on the same page. */
    void setLight(boolean light) {
        sp.edit().putBoolean("light", light).apply();
        recreate();
    }

    void clearSiteData() {
        CookieManager.getInstance().removeAllCookies(null);
        WebStorage.getInstance().deleteAllData();
        for (Tab t : tabs) if (t.web != null) t.web.clearCache(true);
        toast("Cookies and site data cleared");
    }

    // ---- full-screen video

    private void enterFullscreen(View v, WebChromeClient.CustomViewCallback done) {
        if (fullscreen != null) { done.onCustomViewHidden(); return; }
        fullscreen = v;
        fullscreenDone = done;
        exitBar();
        hideNotice();
        // Only the video on screen: the page, bar and pointer underneath aren't drawn meanwhile.
        cursor.setVisibility(View.GONE);
        pages.setVisibility(View.INVISIBLE);
        bar.setVisibility(View.GONE);
        progress.setVisibility(View.GONE);
        root.addView(v, root.indexOfChild(cursor), new FrameLayout.LayoutParams(-1, -1));
        stayAwake();
    }

    private void exitFullscreen() {
        if (fullscreen == null) return;
        root.removeView(fullscreen);
        fullscreen = null;
        cursor.setVisibility(mouseActive ? View.GONE : View.VISIBLE);
        pages.setVisibility(View.VISIBLE);
        bar.setVisibility(View.VISIBLE);
        progress.setVisibility(View.VISIBLE);
        if (fullscreenDone != null) fullscreenDone.onCustomViewHidden();
        fullscreenDone = null;
        stayAwake();
    }

    /** How long a frame's word that it's playing lasts: it repeats it every 15 seconds while it is. */
    private static final long PLAYING_FOR_MS = 40_000;

    /**
     * The screen stays on while a video plays on the page shown, or one is full screen, as it does in the
     * TV's own video apps: no screensaver, and the TV's "turn off after inactivity" doesn't count the
     * time. Once nothing plays, the TV's usual timers apply again.
     */
    private void stayAwake() {
        main.removeCallbacks(recheckAwake);
        long now = SystemClock.uptimeMillis();
        tab.playing.values().removeIf(at -> now - at > PLAYING_FOR_MS);
        boolean on = fullscreen != null || !tab.playing.isEmpty();
        // Only when it changes: setting a window flag lays the whole window out again, and players say
        // they're playing every few seconds (and after every stall), which showed as a hitch each time.
        if (on != awake) {
            awake = on;
            if (on) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        // A frame that goes away mid-video never says it stopped; its word runs out instead.
        if (!tab.playing.isEmpty()) main.postDelayed(recheckAwake, PLAYING_FOR_MS / 2);
    }

    private final Runnable recheckAwake = this::stayAwake;
    /** Whether the screen is being kept on now. */
    private boolean awake;

    // ---------------------------------------------------------------- notices, full screen, downloads

    private View buildNotice() {
        notice = new LinearLayout(this);
        notice.setGravity(Gravity.CENTER_VERTICAL);
        notice.setPadding(dp(22), 0, dp(8), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(28));
        bg.setColor(Ui.SURFACE);
        notice.setBackground(bg);
        notice.setElevation(dp(10));
        // Clicks on the pill stay on it, not on the page underneath.
        notice.setClickable(true);
        noticeText = Ui.text(this, 15, 400, Ui.TEXT);
        noticeText.setSingleLine(true);
        noticeText.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        noticeText.setMaxWidth(dp(420));
        notice.addView(noticeText);
        noticeAction = Ui.text(this, 14, 600, Ui.BG);
        noticeAction.setGravity(Gravity.CENTER);
        noticeAction.setPadding(dp(18), 0, dp(18), 0);
        // Lime when the pointer is on it, like the keyboard's keys.
        noticeAction.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_hovered}, {}},
                new int[]{Keyboard.ON_LIME, Ui.BG}));
        android.graphics.drawable.StateListDrawable ab = new android.graphics.drawable.StateListDrawable();
        GradientDrawable on = new GradientDrawable(), off = new GradientDrawable();
        on.setCornerRadius(dp(20));
        on.setColor(Keyboard.LIME);
        off.setCornerRadius(dp(20));
        off.setColor(Ui.TEXT);
        ab.addState(new int[]{android.R.attr.state_hovered}, on);
        ab.addState(new int[]{}, off);
        noticeAction.setBackground(ab);
        noticeAction.setClickable(true);
        noticeAction.setOnClickListener(v -> {
            Runnable r = noticeDo;
            hideNotice();
            if (r != null) r.run();
        });
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-2, dp(40));
        ap.leftMargin = dp(18);
        notice.addView(noticeAction, ap);
        notice.setVisibility(View.GONE);
        return notice;
    }

    /** Shows the pill for a few seconds; action may be null for a message alone. */
    private void showNotice(String text, String action, Runnable run, long forMs) {
        noticeText.setText(text);
        noticeAction.setText(action);
        noticeAction.setVisibility(action == null ? View.GONE : View.VISIBLE);
        noticeDo = run;
        main.removeCallbacks(noticeOff);
        if (notice.getVisibility() != View.VISIBLE) {
            notice.setVisibility(View.VISIBLE);
            notice.setAlpha(0f);
            notice.setTranslationY(dp(16));
            notice.animate().alpha(1f).translationY(0).setDuration(180).start();
        }
        main.postDelayed(noticeOff, forMs);
    }

    private final Runnable noticeOff = () ->
            notice.animate().alpha(0f).setDuration(160).withEndAction(this::hideNotice).start();

    private void hideNotice() {
        if (notice == null) return;
        main.removeCallbacks(noticeOff);
        notice.animate().cancel();
        notice.setVisibility(View.GONE);
        noticeDo = null;
    }

    private static boolean over(View v, float x, float y) {
        int[] at = new int[2];
        v.getLocationInWindow(at);
        return x >= at[0] && y >= at[1] && x < at[0] + v.getWidth() && y < at[1] + v.getHeight();
    }

    /** A video with sound began on the page you're looking at: one offer at a time, not every few seconds. */
    private void offerFullscreen(Tab t) {
        if (t != tab || fullscreen != null || start.getVisibility() == View.VISIBLE) return;
        long now = SystemClock.uptimeMillis();
        if (now - offeredFullAt < 30_000) return;
        offeredFullAt = now;
        showNotice("Video playing", "Full screen", this::fullscreenVideo, 8000);
    }

    /**
     * The page puts its playing video full screen (assets/frames.js, 3c). It's asked with a key press,
     * since pages may only go full screen in answer to one; the keys are ones no site uses.
     */
    private void fullscreenVideo() {
        if (web == null) return;
        WebView w = web;
        // The page only hears keys once it has focus, which reaches it a moment after the view's.
        boolean focused = w.hasFocus();
        if (!focused) w.requestFocus();
        main.postDelayed(() -> {
            if (w != web) return;
            int meta = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON | KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON
                    | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
            long now = SystemClock.uptimeMillis();
            w.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F12, 0, meta));
            w.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F12, 0, meta));
        }, focused ? 0 : 250);
    }

    Downloads downloads() { return downloads; }

    /** A site handed us a file: the TV's download service saves it, and the pill says so. */
    void download(String url, String userAgent, String disposition, String mime) {
        String ua = userAgent != null ? userAgent : web != null ? web.getSettings().getUserAgentString() : null;
        String name = downloads.start(url, ua, disposition, mime);
        if (name == null) showNotice("This file can't be downloaded", null, null, 4000);
        else showNotice("Downloading " + name, "Downloads", () -> showStart(Start.Page.DOWNLOADS), 6000);
        start.downloadsChanged();
    }

    /** One finished: say so, with the file a click away. */
    private final android.content.BroadcastReceiver downloadDone = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            long id = i.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            Downloads.Item d = downloads.get(id);
            if (d == null) return;
            start.downloadsChanged();
            // The service sometimes says so again later (after an update, say); old news isn't shown.
            if (System.currentTimeMillis() - d.at > 60_000) return;
            if (fullscreen != null || start.getVisibility() == View.VISIBLE) return;
            if (d.finished()) showNotice(d.name + " downloaded", "Open", () -> openDownload(id), 8000);
            else if (d.failed()) showNotice("Couldn't download " + d.name, "Downloads", () -> showStart(Start.Page.DOWNLOADS), 8000);
        }
    };

    /**
     * Opens a finished download: an app goes to the TV's installer, anything else to an app that opens
     * it. With no such app, pictures, videos, sound and text open in a tab here.
     */
    void openDownload(long id) {
        Uri file = downloads.file(id);
        Downloads.Item d = downloads.get(id);
        if (file == null || d == null) { toast("That file has been deleted"); return; }
        String mime = downloads.mime(id);
        if (d.name != null && d.name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) mime = "application/vnd.android.package-archive";
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(file, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(view);
            return;
        } catch (ActivityNotFoundException | SecurityException ignored) { }
        if (mime != null && (mime.startsWith("video/") || mime.startsWith("audio/") || mime.startsWith("image/")
                || mime.startsWith("text/"))) {
            openInNewTab(file.toString());
        } else {
            toast("No app on this TV opens " + d.name);
        }
    }

    // ---------------------------------------------------------------- the pointer

    /** The pointer moved: light up what's under it on our own screens, or pass the hover to the page. */
    private void hover(float x, float y) {
        View hit = null;
        if (notice.getVisibility() == View.VISIBLE && over(notice, x, y)) { hit = Ui.hit(notice, x, y); hideTip(); }
        else if (start.getVisibility() == View.VISIBLE) hit = Ui.hit(start, x, y);
        else if (y < pages.getTop()) hit = Ui.hit(bar, x, y);
        else { hoverPage(); hideTip(); }
        if (hit == hovered) return;
        if (hovered != null) hovered.setHovered(false);
        if (hit != null) hit.setHovered(true);
        hovered = hit;
        if (hit != null && hit.getParent() == bar && hit.getContentDescription() != null) showTip(hit); else hideTip();
    }

    /**
     * Pages hear the pointer a few times a second, not every frame: video players show their controls
     * on every mouse move, and a stream page re-drawing them sixty times a second stalls the whole TV.
     */
    private void hoverPage() {
        main.removeCallbacks(hoverLast);
        long now = SystemClock.uptimeMillis();
        if (now - hoverAt >= HOVER_EVERY_MS) {
            hoverAt = now;
            mouse(MotionEvent.ACTION_HOVER_MOVE, 0, 0);
        } else {
            main.postDelayed(hoverLast, HOVER_EVERY_MS);
        }
    }

    private final Runnable hoverLast = () -> {
        hoverAt = SystemClock.uptimeMillis();
        mouse(MotionEvent.ACTION_HOVER_MOVE, 0, 0);
    };

    private void wiggle() {
        cursor.moveTo(cursor.pointerX() + 1, cursor.pointerY());
        mouse(MotionEvent.ACTION_HOVER_MOVE, 0, 0);
        cursor.moveTo(cursor.pointerX() - 1, cursor.pointerY());
        mouse(MotionEvent.ACTION_HOVER_MOVE, 0, 0);
    }

    /** Hover and wheel scrolls go to the page as a mouse at the pointer, so menus open and inner panes scroll. */
    private void mouse(int action, float dx, float dy) {
        if (web == null) return;
        MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
        pp.id = 0;
        pp.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
        // In the page's own coordinates; scrolling over the bar scrolls the top of the page.
        pc.x = cursor.pointerX() - pages.getLeft();
        pc.y = Math.max(0, Math.min(pages.getHeight() - 1, cursor.pointerY() - pages.getTop()));
        if (action == MotionEvent.ACTION_SCROLL) {
            ViewConfiguration vc = ViewConfiguration.get(this);
            pc.setAxisValue(MotionEvent.AXIS_VSCROLL, -dy / vc.getScaledVerticalScrollFactor());
            pc.setAxisValue(MotionEvent.AXIS_HSCROLL, dx / vc.getScaledHorizontalScrollFactor());
        }
        long now = SystemClock.uptimeMillis();
        MotionEvent e = MotionEvent.obtain(now, now, action, 1, new MotionEvent.PointerProperties[]{pp},
                new MotionEvent.PointerCoords[]{pc}, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        web.dispatchGenericMotionEvent(e);
        e.recycle();
    }

    /**
     * OK is a finger at the pointer, down when pressed and up when let go (hold = long press), on
     * whatever is there: a button, a field, a site on Home, or the page.
     */
    private void touch(int action) {
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) touchDownAt = now;
        MotionEvent e = MotionEvent.obtain(touchDownAt, now, action, cursor.pointerX(), cursor.pointerY(), 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        root.dispatchTouchEvent(e);
        e.recycle();
    }

    // ---------------------------------------------------------------- jumping pointer

    /** Jumps from link to link on a tap (on by default); off, the arrows glide the pointer as before. */
    boolean jumpPointer() { return sp.getBoolean("jump_pointer", true); }

    void toggleJumpPointer() { sp.edit().putBoolean("jump_pointer", !jumpPointer()).apply(); }

    /** Held this long, an arrow glides the pointer freely instead (into a player's frame, say). */
    private static final long GLIDE_AFTER_MS = 350;
    private int jumping, jumpNext, gliding;
    private final Runnable[] glideLater = new Runnable[9];

    /**
     * An arrow on a web page: a tap jumps the pointer to the next link, button or field that way;
     * holding it glides the pointer as before. On our own screens, or with jumping off, it glides.
     */
    private void arrow(int dir, KeyEvent e, boolean onStart) {
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean jumps = jumpPointer() && !onStart && web != null && !tab.empty();
        if (!jumps) { cursor.press(dir, down); return; }
        if (down) {
            if (e.getRepeatCount() > 0) return;
            // On the bar, left and right step along its buttons and up stays put; down goes into the page.
            if (cursor.pointerY() < pages.getTop() && dir != CursorView.DOWN) jumpInBar(dir);
            else jump(dir);
            Runnable r = () -> { gliding |= dir; cursor.press(dir, true); };
            glideLater[dir] = r;
            main.postDelayed(r, GLIDE_AFTER_MS);
        } else {
            if (glideLater[dir] != null) main.removeCallbacks(glideLater[dir]);
            glideLater[dir] = null;
            if ((gliding & dir) != 0) { gliding &= ~dir; cursor.press(dir, false); }
        }
    }

    /** To the next button along the bar that way; the bar is ours, so no asking the page. */
    private void jumpInBar(int dir) {
        cursor.wake();
        if (dir != CursorView.LEFT && dir != CursorView.RIGHT) return;
        List<View> buttons = new ArrayList<>();
        collectClickable(bar, buttons);
        int[] origin = new int[2], at = new int[2];
        root.getLocationInWindow(origin);
        float px = cursor.pointerX(), py = cursor.pointerY(), best = Float.MAX_VALUE;
        float[] to = null;
        for (View b : buttons) {
            b.getLocationInWindow(at);
            float cx = at[0] - origin[0] + b.getWidth() / 2f, cy = at[1] - origin[1] + b.getHeight() / 2f;
            // The one under the pointer isn't a step away.
            if (px >= at[0] - origin[0] && px <= at[0] - origin[0] + b.getWidth()
                    && py >= at[1] - origin[1] && py <= at[1] - origin[1] + b.getHeight()) continue;
            float along = dir == CursorView.RIGHT ? cx - px : px - cx;
            if (along < dp(4)) continue;
            float score = along + Math.abs(cy - py) * 2;
            if (score < best) { best = score; to = new float[]{cx, cy}; }
        }
        if (to != null) cursor.glideTo(to[0], to[1]);
    }

    private static void collectClickable(View v, List<View> out) {
        if (v.getVisibility() != View.VISIBLE || v.getWidth() == 0) return;
        if (v.isClickable()) { out.add(v); return; }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectClickable(g.getChildAt(i), out);
        }
    }

    private int jumpId;
    private final Runnable jumpGiveUp = () -> endJump(jumpId, null, false);

    /**
     * Asks the page for the next thing to click that way (frames.js, part 9), which answers on the
     * beeshtvJump channel (a player in a frame takes a moment), and slides the pointer there.
     */
    private void jump(int dir) {
        cursor.wake();
        // One at a time, each from where the last one landed.
        if (jumping != 0) { jumpNext = dir; return; }
        jumping = dir;
        int id = ++jumpId;
        WebView w = web;
        // A real mouse move first: players show their hidden controls for it. Chrome ignores a move
        // to where the mouse already is, so it goes a pixel aside and back.
        wiggle();
        float fx = (cursor.pointerX() - pages.getLeft()) / Math.max(1, pages.getWidth());
        float fy = (cursor.pointerY() - pages.getTop()) / Math.max(1, pages.getHeight());
        w.evaluateJavascript("typeof window.__beeshtvJump=='function'?window.__beeshtvJump("
                + fx + "," + fy + "," + dir + "," + id + "):false", v -> {
            // A page this can't read (or an old WebView without the channel): one step instead.
            if (!"true".equals(v)) endJump(id, null, false);
        });
        main.removeCallbacks(jumpGiveUp);
        main.postDelayed(jumpGiveUp, 2300);
    }

    /** The page's answer: {"id": 3, "p": [0.4, 0.7]}, or p null for nothing that way. */
    private void jumpAnswer(String json) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            org.json.JSONArray p = o.optJSONArray("p");
            endJump(o.getInt("id"), p == null ? null : new float[]{(float) p.getDouble(0), (float) p.getDouble(1)}, true);
        } catch (org.json.JSONException | NullPointerException e) {
            // Not ours.
        }
    }

    private void endJump(int id, float[] to, boolean answered) {
        if (id != jumpId || jumping == 0) return;
        int dir = jumping;
        jumping = 0;
        main.removeCallbacks(jumpGiveUp);
        if (to != null) {
            cursor.glideTo(pages.getLeft() + to[0] * pages.getWidth(), pages.getTop() + to[1] * pages.getHeight());
        } else if (answered && web != null && (dir == CursorView.DOWN || dir == CursorView.UP)
                && web.canScrollVertically(dir == CursorView.DOWN ? 1 : -1)) {
            // Nothing more that way on screen: scroll on.
            mouse(MotionEvent.ACTION_SCROLL, 0, (dir == CursorView.DOWN ? 1 : -1) * pages.getHeight() * 0.5f);
        } else {
            // The edge of the page (to the bar, say), or a page this can't read: one step instead.
            cursor.nudge(dir, dp(48));
        }
        int next = jumpNext;
        jumpNext = 0;
        if (next != 0) jump(next);
    }

    private void scrollPage(int dir) {
        cursor.wake();
        if (start.getVisibility() == View.VISIBLE) start.scrollBy(dir * root.getHeight() * 0.6f);
        else mouse(MotionEvent.ACTION_SCROLL, 0, dir * pages.getHeight() * 0.8f);
    }

    // ---------------------------------------------------------------- a real mouse

    /**
     * A Bluetooth or USB mouse moved or clicked: it has its own pointer, so ours steps aside until an
     * arrow on the remote is pressed. Nothing to set up; whichever was used last is in charge.
     */
    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) usingMouse(true);
        return super.dispatchGenericMotionEvent(e);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) usingMouse(true);
        return super.dispatchTouchEvent(e);
    }

    private boolean mouseActive;

    private void usingMouse(boolean on) {
        if (mouseActive == on) return;
        mouseActive = on;
        cursor.setVisibility(on || fullscreen != null ? View.GONE : View.VISIBLE);
        if (on && hovered != null) { hovered.setHovered(false); hovered = null; }
    }

    // ---------------------------------------------------------------- keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean onStart = start.getVisibility() == View.VISIBLE;

        if (voice.listening()) {
            if (code == KeyEvent.KEYCODE_BACK && !down) voice.stop();
            return true;
        }
        if (fullscreen != null) {
            if (code == KeyEvent.KEYCODE_BACK) { if (!down) web.evaluateJavascript("document.exitFullscreen()", null); return true; }
            return super.dispatchKeyEvent(e);
        }
        View focused = getCurrentFocus();
        // A keyboard with letters: it types into the field, and ours steps aside. On Home, typing
        // starts a search.
        if (down && isLetterFromKeyboard(e)) {
            physicalKeyboard = true;
            if (keyboard.isOpen()) keyboard.close();
            if (onStart && !(focused instanceof EditText)) start.focusSearch();
            return super.dispatchKeyEvent(e);
        }
        if (keyboard.isOpen() && keyboard.key(e)) return true;

        if (code == KeyEvent.KEYCODE_MENU) {
            if (!down) {
                if (onStart) start.focusSearch();
                else if (inBar) exitBar();
                else enterBar();
            }
            return true;
        }
        if (inBar) {
            if (code == KeyEvent.KEYCODE_BACK) { if (!down) exitBar(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) { if (down) exitBar(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_UP) return true;
            return super.dispatchKeyEvent(e);
        }
        // Typing in a field on the start screen: the keyboard has the keys.
        View f = getCurrentFocus();
        if (onStart && f instanceof EditText && code != KeyEvent.KEYCODE_BACK
                && code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN) {
            return super.dispatchKeyEvent(e);
        }

        // Moving the pointer up or down leaves a field on the start screen.
        if (onStart && f instanceof EditText && down) { hideKeyboard(f); root.requestFocus(); }

        // An arrow on the remote brings our pointer back after the mouse.
        if (code >= KeyEvent.KEYCODE_DPAD_UP && code <= KeyEvent.KEYCODE_DPAD_RIGHT && down) usingMouse(false);

        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: arrow(CursorView.UP, e, onStart); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: arrow(CursorView.DOWN, e, onStart); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: arrow(CursorView.LEFT, e, onStart); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: arrow(CursorView.RIGHT, e, onStart); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                cursor.wake();
                if (down && e.getRepeatCount() == 0) touch(MotionEvent.ACTION_DOWN);
                else if (!down) touch(MotionEvent.ACTION_UP);
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) return true;
                if (onStart) {
                    if (f instanceof EditText) { root.requestFocus(); hideKeyboard(f); return true; }
                    if (start.back()) return true;
                    if (!tab.empty()) { hideStart(); return true; }
                } else {
                    if (web.canGoBack()) { web.goBack(); return true; }
                    showStart(Start.Page.HOME);
                    return true;
                }
                // On Home with nothing behind it, Back twice closes the browser.
                long now = SystemClock.uptimeMillis();
                if (now - backAt < 2000) finish();
                else { backAt = now; toast("Press Back again to close"); }
                return true;
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                if (down) scrollPage(-1);
                return true;
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                if (down) scrollPage(1);
                return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ---------------------------------------------------------------- typing

    private static boolean isLetterFromKeyboard(KeyEvent e) {
        InputDevice d = e.getDevice();
        return d != null && !d.isVirtual() && d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC
                && Character.isLetter(e.getUnicodeChar());
    }

    /**
     * Our fields use our keyboard, not the TV's (unless handed over with the phone key). Called for the
     * address and the fields on Home. As you type, pages from history that match show above the keys.
     */
    void attachKeyboard(EditText field, Runnable onLeave) {
        field.setShowSoftInputOnFocus(false);
        ownFields.add(field);
        field.setOnFocusChangeListener((v, has) -> {
            if (has && !physicalKeyboard && !tvKeyboard) showKeyboard(fieldTarget(field));
            if (!has) {
                endTvKeyboard();
                if (keyboard.isOpen() && keyboard.getTag() == field) keyboard.close();
                if (onLeave != null) onLeave.run();
            }
        });
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                if (keyboard.getTag() != field || !field.hasFocus()) return;
                String t = s.toString();
                // The page's own address, as the bar shows it on entering, isn't something typed.
                boolean shownUrl = field == address && tab != null && t.equals(shown(tab.url()));
                keyboard.suggest(shownUrl ? null : history.match(t, 4));
            }
        });
        // The first click selects the whole field (an address to replace); clicking it again puts the
        // cursor where you click, to change part of it, as in a desktop browser.
        final boolean[] focusedAtDown = {false};
        field.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) focusedAtDown[0] = v.hasFocus();
            else if (ev.getAction() == MotionEvent.ACTION_UP && focusedAtDown[0]) {
                int at = field.getOffsetForPosition(ev.getX(), ev.getY());
                if (at >= 0) field.post(() -> field.setSelection(Math.min(at, field.length())));
            }
            return false;
        });
        // Clicking a field that already has focus brings the keyboard back after it was put away.
        field.setOnClickListener(v -> { if (!physicalKeyboard && !keyboard.isOpen()) showKeyboard(fieldTarget(field)); });
    }

    private Keyboard.Target keyboardTarget;

    /** Our keyboard: see-through glass over the page, lightly blurred. */
    private void showKeyboard(Keyboard.Target t) {
        if (!keyboard.isOpen()) keyboard.setBackdrop(screenShot(2, true));
        keyboard.suggest(null);
        keyboardTarget = t;
        keyboard.show(t);
    }

    int keyboardSize() { return Math.floorMod(sp.getInt("keyboard_size", 1), Keyboard.SIZES.length); }

    void setKeyboardSize(int i) {
        sp.edit().putInt("keyboard_size", i).apply();
        keyboard.setSize(i);
    }

    /**
     * A blurred, small picture of the screen as it is now, for frosted surfaces to show behind them.
     * The page is drawn in software for this one picture; video and other surfaces come out dark.
     */
    android.graphics.Bitmap frostedScreen() { return screenShot(6, false); }

    /** The screen at 1/div size, frosted, or lightly blurred (soft) for see-through glass. */
    private android.graphics.Bitmap screenShot(int div, boolean soft) {
        int w = Math.max(1, root.getWidth() / div), h = Math.max(1, root.getHeight() / div);
        try {
            android.graphics.Bitmap small = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(small);
            c.scale(w / (float) root.getWidth(), h / (float) root.getHeight());
            boolean k = keyboard.getVisibility() == View.VISIBLE, cur = cursor.getVisibility() == View.VISIBLE;
            keyboard.setVisibility(View.INVISIBLE);
            cursor.setVisibility(View.INVISIBLE);
            root.draw(c);
            if (k) keyboard.setVisibility(View.VISIBLE);
            if (cur) cursor.setVisibility(View.VISIBLE);
            android.graphics.Bitmap out = soft ? Backdrop.soft(small) : Backdrop.blur(small, 0.75f);
            small.recycle();
            return out;
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    private Keyboard.Target fieldTarget(EditText f) {
        keyboard.setTag(f);
        return new Keyboard.Target() {
            @Override public void type(String text) {
                int a = Math.max(0, Math.min(f.getSelectionStart(), f.getSelectionEnd()));
                int b = Math.max(0, Math.max(f.getSelectionStart(), f.getSelectionEnd()));
                f.getText().replace(a, b, text);
            }
            @Override public void backspace() {
                int a = Math.min(f.getSelectionStart(), f.getSelectionEnd()), b = Math.max(f.getSelectionStart(), f.getSelectionEnd());
                if (a < 0) return;
                if (a != b) f.getText().delete(a, b);
                else if (a > 0) f.getText().delete(a - 1, a);
            }
            @Override public void enter() { f.onEditorAction(EditorInfo.IME_ACTION_GO); }
            @Override public void caret(int dir) {
                int a = Math.min(f.getSelectionStart(), f.getSelectionEnd()), b = Math.max(f.getSelectionStart(), f.getSelectionEnd());
                if (a < 0) return;
                f.setSelection(a != b ? (dir < 0 ? a : b) : Math.max(0, Math.min(f.length(), a + dir)));
            }
            @Override public void closed() {
                keyboard.setTag(null);
                if (!f.hasFocus() || handingOver) return;
                if (f == address) exitBar(); else root.requestFocus();
            }
        };
    }

    private final Runnable pageFieldLeft = () -> {
        endTvKeyboard();
        if (keyboard.isOpen() && keyboard.getTag() == this.pageTarget) keyboard.close();
    };

    /** Fields of ours (the address, Home's search), which go back to our keyboard after a handover. */
    private final List<EditText> ownFields = new ArrayList<>();
    /** The TV's own keyboard has the field (the phone key), until it's left. */
    private boolean tvKeyboard, handingOver;

    /**
     * The phone key: the field goes to the TV's own keyboard, so the Google TV app on a phone, or any
     * keyboard the TV has as a remote, can type into it. The TV's keyboard comes up on screen too. Ours
     * is back for the next field, or once the pointer moves again.
     */
    private void useTvKeyboard() {
        Object tag = keyboard.getTag();
        View field = tag instanceof EditText ? (View) tag : keyboardTarget == pageTarget ? web : null;
        if (field == null) return;
        tvKeyboard = true;
        handingOver = true;
        keyboard.close();
        handingOver = false;
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        if (field instanceof EditText) ((EditText) field).setShowSoftInputOnFocus(true);
        if (field instanceof PageView) ((PageView) field).ime = true;
        field.requestFocus();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm == null) return;
        imm.restartInput(field);
        field.postDelayed(() -> imm.showSoftInput(field, InputMethodManager.SHOW_FORCED), 120);
        toast("Type on your phone (Google TV app) or on the TV's keyboard");
    }

    private void endTvKeyboard() {
        if (!tvKeyboard) return;
        tvKeyboard = false;
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        View f = getCurrentFocus();
        if (imm != null && f != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
        for (EditText e : ownFields) e.setShowSoftInputOnFocus(false);
        for (Tab t : tabs) if (t.web instanceof PageView) ((PageView) t.web).ime = false;
        if (imm != null && web != null) imm.restartInput(web);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    }

    /** A field on the page took focus: our keyboard comes up (not over our own screens). */
    private void pageFieldFocused(Tab t, boolean has) {
        if (t != tab) return;
        main.removeCallbacks(pageFieldLeft);
        if (!has) {
            // Pages often redraw a field as you type; only a real move away closes the keyboard.
            main.postDelayed(pageFieldLeft, 300);
            return;
        }
        if (tvKeyboard) return;
        if (physicalKeyboard || start.getVisibility() == View.VISIBLE || fullscreen != null) return;
        showKeyboard(pageTarget);
        keyboard.setTag(pageTarget);
        // Keep the field in view above the keyboard.
        main.postDelayed(() -> web.evaluateJavascript("(function(e){if(e&&e.scrollIntoView)e.scrollIntoView({block:'center'})})(document.activeElement)", null), 260);
    }

    /** Typing on the page arrives as key presses, the way a real keyboard's would. */
    private final Keyboard.Target pageTarget = new Keyboard.Target() {
        private final KeyCharacterMap keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);

        @Override public void type(String text) {
            KeyEvent[] events = keys.getEvents(text.toCharArray());
            if (events != null) {
                for (KeyEvent ev : events) web.dispatchKeyEvent(ev);
            } else {
                web.evaluateJavascript("document.execCommand('insertText',false," + org.json.JSONObject.quote(text) + ")", null);
            }
        }
        @Override public void backspace() { tap(KeyEvent.KEYCODE_DEL); }
        @Override public void enter() { tap(KeyEvent.KEYCODE_ENTER); keyboard.close(); }
        @Override public void closed() { keyboard.setTag(null); }
        @Override public void caret(int dir) { tap(dir < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT); }

        private void tap(int code) {
            long now = SystemClock.uptimeMillis();
            web.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
            web.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
        }
    };

    // ---------------------------------------------------------------- the bar

    private View buildBar() {
        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), 0, dp(6), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(Ui.SURFACE);
        bar.setBackground(bg);
        barBg = bg;

        bar.addView(button(R.drawable.ic_back, "Back", v -> { if (web.canGoBack()) web.goBack(); }));
        bar.addView(button(R.drawable.ic_forward, "Forward", v -> { if (web.canGoForward()) web.goForward(); }));
        bar.addView(button(R.drawable.ic_reload, "Reload", v -> web.reload()));
        bar.addView(button(R.drawable.ic_home, "Home", v -> showStart(Start.Page.HOME)));

        address = new EditText(this);
        address.setSingleLine(true);
        address.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        address.setTypeface(Ui.face(this, 400));
        address.setTextColor(Ui.TEXT);
        address.setHintTextColor(Ui.TEXT_3);
        address.setHint("Search " + engineName() + " or type a web address");
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        address.setSelectAllOnFocus(true);
        address.setPadding(dp(14), 0, dp(14), 0);
        address.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_search, Ui.TEXT_3, 16), null, null, null);
        address.setCompoundDrawablePadding(dp(10));
        address.setBackground(Ui.surface(this, 10, Ui.FROST));
        attachKeyboard(address, null);
        address.setOnEditorActionListener((v, action, ev) -> {
            String t = address.getText().toString();
            if (t.trim().isEmpty()) return true;
            hideKeyboard(address);
            load(searchOrUrl(t));
            return true;
        });
        bar.addView(address, llp(0, dp(40), 1f, dp(8), dp(8)));

        bar.addView(button(R.drawable.ic_mic, "Voice search", v -> voice()));
        // Ads on or off for this site (a site that won't play with ads blocked can be let through).
        shieldBtn = button(R.drawable.ic_shield, "Ad blocking on this site", v -> {
            String h = hostOf(web.getUrl());
            if (h == null) return;
            if (!adblock.enabled()) { toast("Ad blocking is off in Settings"); return; }
            boolean allow = !adsAllowed(h);
            sp.edit().putBoolean("ads_ok:" + h, allow).apply();
            toast(allow ? "Ads allowed on " + h : "Blocking ads on " + h);
            web.reload();
            refreshBar();
        });
        // How many requests were blocked on this page: a small red number above the shield.
        FrameLayout shieldBox = new FrameLayout(this);
        shieldBox.setClipChildren(false);
        shieldBtn.setLayoutParams(new FrameLayout.LayoutParams(dp(42), dp(42)));
        shieldBox.addView(shieldBtn);
        blockedCount = Ui.figures(this, 10, 700, Ui.RED);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        cl.topMargin = -dp(2);
        shieldBox.addView(blockedCount, cl);
        bar.addView(shieldBox, llp(dp(42), dp(42), 0f, dp(1), dp(1)));
        desktopBtn = button(R.drawable.ic_tv, "TV site", v -> toggleDesktop());
        bar.addView(desktopBtn);
        bar.addView(button(R.drawable.ic_zoom_out, "Zoom out", v -> stepZoom(-1)));
        bar.addView(button(R.drawable.ic_zoom_in, "Zoom in", v -> stepZoom(1)));
        bar.addView(button(R.drawable.ic_tabs, "Tabs", v -> showSheet(Start.Page.TABS)));
        tabCount = Ui.figures(this, 13, 400, Ui.TEXT_3);
        bar.addView(tabCount, llp(-2, -2, 0f, 0, dp(4)));

        updateBtn = Ui.text(this, 13, 500, Ui.TEXT);
        updateBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        updateBtn.setBackground(Ui.surface(this, 8, Ui.FROST));
        updateBtn.setFocusable(true);
        updateBtn.setClickable(true);
        updateBtn.setOnClickListener(v -> installUpdate());
        updateBtn.setVisibility(View.GONE);
        bar.addView(updateBtn, llp(-2, -2, 0f, dp(4), dp(4)));

        bar.addView(button(R.drawable.ic_settings, "Settings", v -> showSheet(Start.Page.SETTINGS)));

        // What a bar button does, under it while the pointer or mouse is on it.
        tip = Ui.text(this, 13, 500, Ui.TEXT);
        tip.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable tb = new GradientDrawable();
        tb.setCornerRadius(dp(8));
        tb.setColor(Ui.SURFACE);
        tip.setBackground(tb);
        tip.setElevation(dp(6));
        tip.setVisibility(View.GONE);
        return bar;
    }

    /** The bar shows the current tab: its address, what's blocked, which version of the site, its colour. */
    private void refreshBar() {
        if (tab == null || address == null) return;
        if (!address.hasFocus()) address.setText(shown(tab.url()));
        String h = tab.host;
        showBlocked(tab.blocked.get());
        shieldBtn.setContentDescription(shielded() ? "Ads blocked on this site" : "Ads allowed on this site");
        // Shows the version of the site that's on screen; clicking switches to the other.
        boolean desktop = desktopFor(h);
        desktopBtn.setImageResource(desktop ? R.drawable.ic_desktop : R.drawable.ic_tv);
        desktopBtn.setContentDescription(desktop ? "Desktop site" : "TV site");
        int open = openTabs().size();
        tabCount.setText(open == 0 ? "" : String.valueOf(open));
        paintBar();
    }

    /** The label of a bar button, just under it. */
    private void showTip(View v) {
        CharSequence label = v.getContentDescription();
        if (label == null || bar.getVisibility() != View.VISIBLE || start.getVisibility() == View.VISIBLE) { hideTip(); return; }
        if (tip.getParent() == null) root.addView(tip, root.indexOfChild(cursor), new FrameLayout.LayoutParams(-2, -2));
        tip.setText(label);
        tip.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int[] at = new int[2];
        v.getLocationInWindow(at);
        float x = at[0] + v.getWidth() / 2f - tip.getMeasuredWidth() / 2f;
        tip.setTranslationX(Math.max(dp(8), Math.min(root.getWidth() - tip.getMeasuredWidth() - dp(8), x)));
        tip.setTranslationY(at[1] + v.getHeight() + dp(8));
        tip.setVisibility(View.VISIBLE);
        tip.setAlpha(0f);
        tip.animate().alpha(1f).setStartDelay(250).setDuration(120).start();
    }

    private void hideTip() {
        if (tip == null) return;
        tip.animate().cancel();
        tip.setVisibility(View.GONE);
    }

    /** Menu: the D-pad moves between the bar's buttons, starting at the address, until Down or Back. */
    private void enterBar() {
        inBar = true;
        address.setText(shown(web.getUrl()));
        address.requestFocus();
    }

    /** Back to the pointer. */
    private void exitBar() {
        inBar = false;
        hideKeyboard(address);
        if (address.hasFocus()) address.setText(shown(web.getUrl()));
        web.requestFocus();
        cursor.wake();
    }

    private void hideKeyboard(View v) {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private void showBlocked(int n) {
        blockedCount.setText(n > 0 && adblock.enabled() && !adsAllowed(tab.host) ? String.valueOf(n) : "");
    }

    // ---- the start screen

    void showStart(Start.Page p) {
        // Nothing keeps playing behind it.
        if (web != null) web.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){m.pause()})", null);
        exitBar();
        keyboard.close();
        hideTip();
        hideNotice();
        start.sheet(false);
        if (start.getVisibility() != View.VISIBLE) {
            start.setVisibility(View.VISIBLE);
            start.setAlpha(0f);
            start.animate().alpha(1f).setDuration(160).start();
        }
        start.show(p);
        start.refresh();
        pages.setVisibility(View.INVISIBLE);
        hovered = null;
        root.requestFocus();
    }

    /** Tabs, History, Settings and so on as a card over the website; Back closes it. */
    void showSheet(Start.Page p) {
        if (tab.empty()) { showStart(p); return; }
        exitBar();
        keyboard.close();
        hideTip();
        start.sheet(true, frostedScreen());
        start.setVisibility(View.VISIBLE);
        start.setAlpha(1f);
        start.show(p);
        hovered = null;
        root.requestFocus();
    }

    void closeSheet() { hideStart(); }

    private void hideStart() {
        keyboard.close();
        start.sheet(false);
        start.setVisibility(View.GONE);
        pages.setVisibility(View.VISIBLE);
        hovered = null;
        refreshBar();
    }

    /** Voice search from the bar or Home: what you say is opened or searched. */
    void voice() { listen(text -> load(searchOrUrl(text))); }

    /** Listens with our own bar (Voice), asking for the microphone the first time. */
    void listen(java.util.function.Consumer<String> then) {
        if (!Voice.available(this)) { voiceScreen(); return; }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingVoice = then;
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        voice.listen(frostedScreen(), voiceBottom(), then);
    }

    private int voiceBottom() { return keyboard.isOpen() ? keyboard.getHeight() + dp(16) : dp(32); }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req != REQ_MIC) return;
        if (start.page() == Start.Page.WELCOME) start.show(Start.Page.WELCOME);
        java.util.function.Consumer<String> then = pendingVoice;
        pendingVoice = null;
        if (results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED && then != null) {
            // Once the permission screen has gone and the window is ours again.
            main.postDelayed(() -> voice.listen(frostedScreen(), voiceBottom(), then), 400);
        } else {
            toast("Allow the microphone to type by voice");
        }
    }

    /** Only when the TV has no speech recogniser for apps: its own voice screen. */
    private void voiceScreen() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a search or a website");
        try {
            startActivityForResult(i, REQ_VOICE);
        } catch (ActivityNotFoundException e) {
            toast("Voice search isn't available on this TV");
        }
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_ROLE) { if (start.page() == Start.Page.WELCOME) start.show(Start.Page.WELCOME); return; }
        if (req != REQ_VOICE || result != RESULT_OK || data == null) return;
        ArrayList<String> said = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (said != null && !said.isEmpty()) load(searchOrUrl(said.get(0)));
    }

    // ---------------------------------------------------------------- updates

    private void onUpdateChanged() {
        if (updateBtn == null) return;
        boolean ready = updater.state() == Updater.State.READY;
        updateBtn.setText("Update to " + updater.latest());
        updateBtn.setVisibility(ready ? View.VISIBLE : View.GONE);
        if (start != null) start.onUpdateChanged();
    }

    void installUpdate() {
        if (!updater.canInstall()) {
            toast("Allow BEESH Browser to install apps, then press Back and choose Update again");
            startActivity(updater.installPermissionScreen());
            return;
        }
        if (updater.state() == Updater.State.READY) updater.install(); else updater.download();
    }

    // ---------------------------------------------------------------- small helpers

    private ImageView button(int icon, String label, View.OnClickListener click) {
        ImageView b = new ImageView(this);
        b.setImageResource(icon);
        b.setImageTintList(ColorStateList.valueOf(Ui.TEXT_2));
        b.setPadding(dp(11), dp(11), dp(11), dp(11));
        b.setFocusable(true);
        b.setContentDescription(label);
        b.setBackground(Ui.surface(this, 10, 0));
        b.setOnClickListener(click);
        b.setLayoutParams(llp(dp(42), dp(42), 0f, dp(1), dp(1)));
        // A mouse gets the same label as our pointer.
        b.setOnHoverListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_HOVER_ENTER) showTip(v);
            else if (e.getAction() == MotionEvent.ACTION_HOVER_EXIT) hideTip();
            return false;
        });
        barButtons.add(b);
        return b;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private int dp(float v) { return Ui.dp(this, v); }

    private static FrameLayout.LayoutParams lp(int w, int h, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, gravity);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static LinearLayout.LayoutParams llp(int w, int h, float weight, int l, int r) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(l, 0, r, 0);
        return p;
    }
}
