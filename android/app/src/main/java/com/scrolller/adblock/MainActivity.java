package com.scrolller.adblock;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.Log;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Process;
import android.os.Debug;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceError;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

// v3.9.30: equal candidate layers; term/scope/media/read filters are applied locally after merge.
public class MainActivity extends AppCompatActivity implements PostPagerAdapter.Listener {
    // v3.9.24: joined-subreddit search uses per-community requests and strict membership filtering.

    private static final String REDDIT = "https://www.reddit.com";
    private static final String WEB_LOG_TAG = "RedviewWeb";
    private static final String SELF_DIAGNOSTIC_BUILD_TAG = "stream-return-subreddit-read-v9-20261125";
    private static final java.util.concurrent.ExecutorService DIAGNOSTICS_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    // Rank search results away from Android's input-dispatch/UI thread.
    private static final java.util.concurrent.ExecutorService SEARCH_SORT_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicInteger searchSortRevision =
            new java.util.concurrent.atomic.AtomicInteger();
    // Equal-layer search remains pending until all primary sources and their
    // incremental UI match batches finish. Each new query resets this state.
    private int searchPendingSources = 0;
    private int searchPendingMergeBatches = 0;
    private String searchLiveSourceError = "";
    private int diagnosticCaptureGeneration = 0;
    private String pendingDiagnosticExport = "";
    // Registered before onStart, so Save TXT works after process recreation.
    private final ActivityResultLauncher<String> diagnosticSaveLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.CreateDocument("text/plain"), uri -> {
                        if (uri == null || pendingDiagnosticExport.isEmpty()) return;
                        try (OutputStream stream = getContentResolver().openOutputStream(uri)) {
                            if (stream == null) throw new java.io.IOException("Document provider returned no stream");
                            stream.write(pendingDiagnosticExport.getBytes(StandardCharsets.UTF_8));
                            android.widget.Toast.makeText(this, "Diagnostic TXT saved", android.widget.Toast.LENGTH_SHORT).show();
                        } catch (Exception error) {
                            AppDiagnostics.failure("diagnostic-file-export", error);
                            android.widget.Toast.makeText(this, "Could not save diagnostics", android.widget.Toast.LENGTH_LONG).show();
                        } finally {
                            pendingDiagnosticExport = "";
                        }
                    });
    private static final float REQUESTED_DISPLAY_HZ = 120f;
    private static final String[][] CURATED_CATEGORY_ROWS = {
            {"NSFW", "Adult", "General", "NSFW,gonewild,RealGirls"},
            {"NSFW", "Adult", "GIF & video", "nsfw_gif,NSFW_GIF"},
            {"NSFW", "Adult", "Couples", "couplesgonewild"},
            {"NSFW", "Adult", "Cosplay", "cosplaygirls"},
            {"NSFW", "Adult", "Lingerie", "lingerie"},
            {"NSFW", "Adult", "Curvy", "gonewildcurvy,curvy"},
            {"NSFW", "Adult", "Petite", "petitegonewild"},
            {"NSFW", "Adult", "Artistic", "NSFWart,ArtisticNSFW"}
    };
    private static final String[] QUALITY_SEED_SUBREDDITS = {
            "NSFW", "gonewild", "RealGirls", "nsfw_gif", "couplesgonewild",
            "cosplaygirls", "lingerie", "gonewildcurvy", "petitegonewild", "NSFWart"
    };
    private static final String[] QUALITY_TIME_WINDOWS = {"all", "year", "month"};

    private enum Screen { HOME, SEARCH, FAVORITES, ACCOUNT, USER }
    private enum BrowserPurpose { NONE, LOGIN, COMMENTS, SETTINGS }

    private static final class Subscription {
        final String name;
        final String title;
        Subscription(String name, String title) {
            this.name = name;
            this.title = title;
        }
    }

    private static final class NavState {
        final Screen screen;
        final String context;
        final String subreddit;
        final String query;
        final String profileUser;
        final String sort;
        final String topTime;
        final String media;
        final String layoutMode;
        final String searchScope;
        final String favoriteSort;
        final String favoritesView;
        final int pagerPosition;

        NavState(
                Screen screen,
                String context,
                String subreddit,
                String query,
                String profileUser,
                String sort,
                String topTime,
                String media,
                String layoutMode,
                String searchScope,
                String favoriteSort,
                String favoritesView,
                int pagerPosition
        ) {
            this.screen = screen;
            this.context = context;
            this.subreddit = subreddit;
            this.query = query;
            this.profileUser = profileUser;
            this.sort = sort;
            this.topTime = topTime;
            this.media = media;
            this.layoutMode = layoutMode;
            this.searchScope = searchScope;
            this.favoriteSort = favoriteSort;
            this.favoritesView = favoritesView;
            this.pagerPosition = pagerPosition;
        }
    }

    private FrameLayout root;
    private WebView sessionView;
    private FrameLayout appLayer;
    private ViewPager2 pager;
    private View emptyFeedTapTarget;
    private RecyclerView gridView;
    private PostPagerAdapter postAdapter;
    private GridPostAdapter gridAdapter;
    private StreamReturnAnchor streamReturnAnchor;
    private Screen streamReturnScreen;
    private String streamReturnContext = "";
    private String streamReturnSubreddit = "";
    private String streamReturnQuery = "";
    private String streamReturnProfile = "";
    private Button streamReturnButton;
    // Stream read tracking is separate from the Fullscreen pager's existing
    // gesture tracking, but both write through the same saved/hidden store.
    private final StreamReadTracker streamReadTracker = new StreamReadTracker();
    private boolean streamReadSamplingActive = false;
    private RedditPost streamPendingReadPost;
    private final Runnable streamReadTicker = new Runnable() {
        @Override public void run() {
            if (!streamReadSamplingActive) return;
            sampleStreamRead();
            if (streamReadSamplingActive && gridView != null) {
                gridView.postDelayed(this, 120L);
            }
        }
    };
    private LinearLayout topBar;
    private LinearLayout topHeader;
    private LinearLayout controlRow;
    private LinearLayout bottomBar;
    private TextView topTitle;
    private EditText searchInput;
    private Button searchGoButton;
    private LinearLayout searchSuggestionsBox;
    private Runnable searchAutocompleteRunnable;
    private int searchInfiniNextPage = 4;
    private boolean searchInfiniLoadingMore = false;
    private boolean searchInfiniExhausted = false;
    private Button feedButton;
    private Button subscribeButton;
    private Button sortButton;
    private Button filterButton;
    private Button layoutButton;
    private LinearLayout statusPanel;
    private TextView statusText;
    private ProgressBar progress;
    private Button readUndoHud;
    private Button recoveryHud;
    private RedditPost lastUndoReadPost;
    private int statusGeneration = 0;
    private Runnable statusDismissRunnable;
    private Runnable feedRecoveryRunnable;
    private int feedRecoveryToken = 0;
    private boolean feedRecoveryRetried = false;
    private long lastManualFeedRecoveryAtMs = 0L;
    private ScrollView accountView;
    private Button browserBack;
    private Button compactMenuButton;
    private Button saveCommandButton;
    private final LinkedHashMap<String, ArrayList<String>> subredditPresets = new LinkedHashMap<>();
    private final ArrayList<String> multiSubredditRound = new ArrayList<>();
    private final HashSet<String> multiSubredditSeenPostIds = new HashSet<>();
    private int multiSubredditRoundIndex = 0;
    private int multiSubredditGeneration = 0;
    private int multiSubredditRequestsThisLoad = 0;
    private int multiCheckedTotal = 0, multiLiveFailures = 0, multiArchiveAttempts = 0;
    private int multiArchiveFailures = 0, multiFromCache = 0, multiFromLive = 0, multiFromArchive = 0;
    private int multiRejectedRead = 0, multiRejectedOther = 0, multiRejectedMedia = 0;
    private boolean multiPreferArchive = false, multiArchiveUnavailable = false;
    private String multiLastSource = "none";
    private long fullscreenVisitStartedAtMs = 0L;

    private RedditSessionEngine engine;
    private SharedPreferences prefs;
    private ReadHideStore readHideStore;
    private FeedCacheStore feedCacheStore;

    private Screen screen = Screen.HOME;
    private BrowserPurpose browserPurpose = BrowserPurpose.NONE;
    private String context = "home";
    private String subreddit = "";
    private String sort = "random";
    private String topTime = "all";
    private String media = "all";
    private String layoutMode = "fullscreen";
    private String favoriteSort = "saved_newest";
    private String favoritesView = "saved";
    private String searchScope = "global";
    private String searchSubreddit = "";
    private String searchCategoryName = "";
    private final ArrayList<String> searchCategoryCommunities = new ArrayList<>();
    private final ArrayList<String> homeRandomRound = new ArrayList<>();
    private final HashSet<String> homeRandomSeenPostIds = new HashSet<>();
    private int homeRandomRoundIndex = 0;
    private int homeRandomGeneration = 0;
    private int homeRandomRequestsThisLoad = 0;
    private int homeRandomFailuresThisLoad = 0;
    private int homeRandomArchiveFailuresThisLoad = 0;
    private boolean homeRandomPreferArchive = false;
    private String homeRandomLastSource = "none";
    private String lastFeedFailurePath = "";
    private int lastFeedFailureStatus = 0;
    private String lastFeedFailureDetail = "";
    private final ArrayList<RedditPost> searchCollectorSnapshot = new ArrayList<>();
    private final LinkedHashMap<String, RedditPost> searchLayerResults = new LinkedHashMap<>();
    private final HashSet<String> searchLayerMediaKeys = new HashSet<>();
    private int searchGeneration = 0;
    private String query = "";
    private SearchTerms activeSearchTerms = SearchTerms.parse("");
    private String lastSubmittedQuery = "";
    private long lastSubmitAtMs = 0L;
    private int searchProviderFailures = 0;
    private String profileUser = "";
    private String username = "";
    private String modhash = "";
    private String after = "";
    // Legacy aggregate status only. Never use this as a cross-screen request gate.
    private boolean loading;
    private boolean feedLoading;
    private boolean searchLoading;
    private boolean profileLoading;
    private boolean favoritesLoading;
    private Runnable pendingFilterReload;
    private int filterReloadToken = 0;
    private boolean initialized;
    private boolean muted = true;
    private boolean fullscreenChromeVisible = true;
    private boolean blockLgbtTopics = false;
    private boolean blockGoreContent = false;

    // v3.9 discovery controls. A zero people/source mask means "all".
    private int peopleFilterMask = 0;
    private int sourceFilterMask = 0;
    private boolean showViewedPosts = false;
    private boolean joinedOnlyFilter = false;
    private int minimumVideoHeight = 0;
    private int videoLengthMode = 0; // 0 all, 1 <=30s, 2 31-120s, 3 >120s
    private final LinkedHashSet<String> favoriteSubreddits = new LinkedHashSet<>();
    private final LinkedHashSet<String> includedSubreddits = new LinkedHashSet<>();
    private final LinkedHashSet<String> excludedSubreddits = new LinkedHashSet<>();
    private final LinkedHashSet<String> blockedCreators = new LinkedHashSet<>();
    private final LinkedHashMap<String, String> presetFilterSnapshots = new LinkedHashMap<>();

    private int systemTopPx;
    private int systemBottomPx;
    private int pendingRestorePosition = -1;

    private final ArrayList<Subscription> subscriptions = new ArrayList<>();
    private final Set<String> subscriptionNames = new HashSet<>();
    // Joined membership changes rarely; evaluating 500 cached posts must not
    // rebuild it hundreds of times on the UI thread.
    private Set<String> joinedSnapshotCache = Collections.emptySet();
    private boolean joinedSnapshotDirty = true;
    private final Set<String> searchJoinedSnapshot = new HashSet<>();
    private final Set<String> feedSeenPostIds = new HashSet<>();
    private final Set<String> feedSeenCursors = new HashSet<>();
    private final Set<String> savedPostIds = new HashSet<>();
    private final ArrayList<RedditPost> deferredAppends = new ArrayList<>();
    private boolean deferredAppendScheduled = false;
    private static final int FEED_VISIBLE_AHEAD_TARGET = 40;
    private static final int FEED_RESERVOIR_REFILL_LOW = 100;
    private static final int FEED_RESERVOIR_MAX = 500;
    private final ArrayList<RedditPost> feedReservoir = new ArrayList<>();
    private final HashSet<String> feedReservoirIds = new HashSet<>();
    private boolean archivePrefetchRunning = false;
    private boolean archivePrefetchDone = false;
    private boolean scrolllerPrefetchRunning = false;
    private boolean scrolllerPrefetchDone = false;
    private boolean historicalPrefetchRunning = false;
    private boolean historicalPrefetchDone = false;
    private boolean pullPushPrefetchRunning = false;
    private boolean pullPushPrefetchDone = false;
    private long pullPushBeforeUtc = 0L;
    private boolean topAllArchiveRunning = false;
    private boolean topAllArchiveDone = false;
    private int feedGeneration = 0;
    private final LinkedHashMap<String, RedditPost> qualityCatalog = new LinkedHashMap<>();
    private final LinkedHashMap<String, Integer> qualityAuthorHits = new LinkedHashMap<>();
    private String qualityQuery = "";
    private String qualityCategory = "all";
    private boolean qualityCatalogLoaded = false;
    private boolean qualityCrawlRunning = false;
    private boolean qualityCrawlDone = false;
    private int qualityCrawlGeneration = 0;
    private int archivePrefetchGeneration = 0;
    private final LinkedHashMap<String, RedditPost> hiddenPosts = new LinkedHashMap<>();
    private final Set<String> hiddenMediaKeys = new HashSet<>();
    private final LinkedHashMap<String, RedditPost> sessionReadCatalog = new LinkedHashMap<>();
    private final Set<String> sessionReadMediaKeys = new HashSet<>();
    private final Set<String> mediaReadyPostIds = new HashSet<>();
    private final Set<String> mediaFailedPostIds = new HashSet<>();
    private String lastFullscreenPostId = "";
    private boolean fullscreenUserGesture = false;
    private int pendingUserFullscreenPosition = -1;
    private final Deque<NavState> history = new ArrayDeque<>();

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Install crash capture before any OEM display-mode interaction.
        CrashReporter.install(this);
        AppDiagnostics.record("lifecycle", "MainActivity.onCreate");
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.BLACK);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleBackNavigation();
            }
        });

        readHideStore = new ReadHideStore(this);
        feedCacheStore = new FeedCacheStore(this);
        LegacyHiddenPrefsPreflight.migrateIfNeeded(this, readHideStore);
        prefs = getSharedPreferences("native-redview", MODE_PRIVATE);
        Set<String> persistedJoined = prefs.getStringSet("joinedSubredditsV1", null);
        if (persistedJoined != null) {
            for (String value : persistedJoined) {
                String clean = cleanSubredditName(value);
                if (clean.isEmpty()) continue;
                String key = clean.toLowerCase(Locale.US);
                if (subscriptionNames.add(key)) subscriptions.add(new Subscription(clean, ""));
            }
        }
        loadSubredditPresets();
        sort = "random";
        topTime = prefs.getString("topTime", "all");
        media = prefs.getString("media", "all");
        layoutMode = prefs.getString("layout", "fullscreen");
        if (!layoutMode.equals("grid")) layoutMode = "fullscreen";
        searchScope = prefs.getString("searchScope", "global");
        searchSubreddit = prefs.getString("searchSubreddit", "");
        query = "";
        prefs.edit().remove("lastSearch").apply();
        muted = prefs.getBoolean("muted", true);
        // The old one-switch LGBTQ blocker is superseded by the explicit
        // multi-select people/content taxonomy below.
        blockLgbtTopics = false;
        prefs.edit().remove("blockLgbtTopics").apply();
        blockGoreContent = prefs.getBoolean("blockGoreContent", false);
        peopleFilterMask = prefs.getInt("peopleFilterMaskV1", 0);
        sourceFilterMask = prefs.getInt("sourceFilterMaskV1", 0);
        showViewedPosts = prefs.getBoolean("showViewedPostsV1", false);
        joinedOnlyFilter = prefs.getBoolean("joinedOnlyFilterV1", false);
        minimumVideoHeight = prefs.getInt("minimumVideoHeightV1", 0);
        videoLengthMode = prefs.getInt("videoLengthModeV1", 0);
        loadDiscoverySets();
        loadPresetFilterSnapshots();
        Set<String> persistedSavedIds = prefs.getStringSet("savedPostIds", null);
        if (persistedSavedIds != null) savedPostIds.addAll(persistedSavedIds);
        loadReadHideState();

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            applySystemInsets(top, bottom);
            return insets;
        });

        installSessionTransport(false);

        buildNativeUi();
        root.requestApplyInsets();
        // Window refresh preferences are only safe to apply after the native
        // root is attached, not while the Activity window is first created.
        root.post(this::request120HzDisplay);
        sessionView.loadUrl(REDDIT + "/");
    }

    private void buildNativeUi() {
        appLayer = new FrameLayout(this);
        appLayer.setBackgroundColor(Color.BLACK);
        root.addView(appLayer, match());

        pager = new ViewPager2(this);
        pager.setOrientation(ViewPager2.ORIENTATION_VERTICAL);
        pager.setOffscreenPageLimit(1);
        if (pager.getChildCount() > 0 && pager.getChildAt(0) instanceof RecyclerView) {
            RecyclerView pagerRecycler = (RecyclerView) pager.getChildAt(0);
            pagerRecycler.setItemAnimator(null);
            pagerRecycler.setItemViewCacheSize(2);
        }
        appLayer.addView(pager, match());

        // PostPagerAdapter handles media taps, but an empty pager has no media
        // holder to receive one. Keep navigation available during feed errors.
        emptyFeedTapTarget = new View(this);
        emptyFeedTapTarget.setContentDescription("Show or hide main controls");
        emptyFeedTapTarget.setOnClickListener(v -> toggleFullscreenChrome());
        emptyFeedTapTarget.setVisibility(View.GONE);
        appLayer.addView(emptyFeedTapTarget, match());

        postAdapter = new PostPagerAdapter(this, this);
        postAdapter.setMuted(muted);
        HighQualityPlayerFactory.warmup(getApplicationContext());
        pager.setAdapter(postAdapter);
        postAdapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override public void onChanged() { syncEmptyFeedTapTarget(); }
            @Override public void onItemRangeInserted(int start, int count) {
                syncEmptyFeedTapTarget();
            }
            @Override public void onItemRangeRemoved(int start, int count) {
                syncEmptyFeedTapTarget();
            }
        });
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageScrollStateChanged(int state) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                    clearReadUndoHud();
                    postAdapter.setPagerScrolling(true);
                    if (layoutMode.equals("fullscreen")) setFullscreenChrome(false);
                    fullscreenUserGesture = true;
                    pendingUserFullscreenPosition = -1;
                } else if (state == ViewPager2.SCROLL_STATE_SETTLING) {
                    postAdapter.setPagerScrolling(true);
                } else if (state == ViewPager2.SCROLL_STATE_IDLE) {
                    postAdapter.setPagerScrolling(false);
                    if (fullscreenUserGesture && pendingUserFullscreenPosition >= 0
                            && layoutMode.equals("fullscreen")
                            && screen != Screen.ACCOUNT
                            && screen != Screen.FAVORITES) {
                        trackFullscreenVisit(pendingUserFullscreenPosition);
                    }
                    fullscreenUserGesture = false;
                    pendingUserFullscreenPosition = -1;
                }
            }

            @Override
            public void onPageSelected(int position) {
                RedditPost selected = postAdapter.getPost(position);
                AppDiagnostics.record("pager", "page=" + position
                        + " total=" + postAdapter.getItemCount()
                        + " media=" + (selected == null ? "unknown" : selected.mediaKind));
                postAdapter.setActivePosition(layoutMode.equals("fullscreen") ? position : -1);
                boolean readEligible = layoutMode.equals("fullscreen")
                        && screen != Screen.ACCOUNT
                        && screen != Screen.FAVORITES;
                if (readEligible) {
                    // Read classification happens as soon as a post becomes the
                    // active on-screen page. The live pager remains unchanged;
                    // persistence waits for a real subreddit/content-tab boundary.
                    markVisiblePostRead(position);
                    if (fullscreenUserGesture) {
                        pendingUserFullscreenPosition = position;
                    } else {
                        setFullscreenReadBaseline(position);
                    }
                } else {
                    lastFullscreenPostId = "";
                    pendingUserFullscreenPosition = -1;
                }
                updateSaveCommandState();
                if (screen == Screen.HOME) {
                    int ahead = Math.max(0, postAdapter.getItemCount() - position - 1);
                    if (ahead <= 25) drainFeedReservoir();
                    if (ahead <= 15 && feedReservoir.isEmpty()) {
                        armFeedRecoveryWatchdog();
                        maybeRefillFeedReservoir();
                    }
                } else if (screen == Screen.SEARCH) {
                    int ahead = Math.max(0, postAdapter.getItemCount() - position - 1);
                    if (ahead <= 12) {
                        loadMoreSearchInfini();
                    }
                }
            }
        });

        gridView = new RecyclerView(this);
        gridView.setBackgroundColor(Color.BLACK);
        gridView.setClipToPadding(false);
        gridView.setItemAnimator(null);
        gridView.setLayoutManager(new GridLayoutManager(this, 1));
        gridAdapter = new GridPostAdapter(this, new GridPostAdapter.Listener() {
            @Override public void onPostClicked(int position) {
                openFullscreenAt(position);
            }
            @Override public void onSubredditClicked(String name) {
                String clean = cleanSubredditName(name);
                if (!clean.isEmpty()) openSubredditFeed(clean);
            }
        });
        gridView.setAdapter(gridAdapter);
        gridView.setVisibility(View.GONE);
        gridView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    sampleStreamRead();
                } else {
                    // A fling is not continuous viewing. Persist only the last
                    // post that already met the visibility/dwell threshold.
                    persistPendingStreamRead();
                    streamReadTracker.resetContinuity();
                }
            }

            @Override
            public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
                RecyclerView.LayoutManager lm = recyclerView.getLayoutManager();
                if (!(lm instanceof GridLayoutManager)) return;
                int last = ((GridLayoutManager) lm).findLastVisibleItemPosition();
                if (screen == Screen.HOME) {
                    int ahead = Math.max(0, gridAdapter.getItemCount() - last - 1);
                    if (ahead <= 20) drainFeedReservoir();
                    if (ahead <= 3 && feedReservoir.isEmpty()) {
                        armFeedRecoveryWatchdog();
                        maybeRefillFeedReservoir();
                    }
                }
            }
        });
        appLayer.addView(gridView, match());

        accountView = new ScrollView(this);
        accountView.setFillViewport(true);
        accountView.setBackgroundColor(0xFF090909);
        accountView.setVisibility(View.GONE);
        appLayer.addView(accountView, match());

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.VERTICAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF0000000, 0xC8000000, 0x65000000, 0x00000000}));
        appLayer.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(96), Gravity.TOP));

        topHeader = new LinearLayout(this);
        topHeader.setOrientation(LinearLayout.HORIZONTAL);
        topHeader.setGravity(Gravity.CENTER_VERTICAL);
        topBar.addView(topHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        topTitle = new TextView(this);
        topTitle.setText("Home");
        topTitle.setTextColor(Color.WHITE);
        topTitle.setTextSize(18);
        topTitle.setGravity(Gravity.CENTER);
        topTitle.setSingleLine(true);
        topTitle.setPadding(dp(8), 0, dp(8), 0);
        topHeader.addView(topTitle, new LinearLayout.LayoutParams(0, dp(42), 1f));
        topTitle.setOnClickListener(v -> {
            if (screen == Screen.HOME) showFeedSheet();
            else if (screen == Screen.USER && !profileUser.isEmpty()) {
                openBrowser(REDDIT + "/user/" + enc(profileUser) + "/", BrowserPurpose.SETTINGS);
            }
        });

        subscribeButton = topPill("Subscribe");
        subscribeButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams subscribeParams = new LinearLayout.LayoutParams(dp(104), dp(38));
        subscribeParams.leftMargin = dp(4);
        subscribeParams.rightMargin = dp(4);
        topHeader.addView(subscribeButton, subscribeParams);
        subscribeButton.setOnClickListener(v -> toggleSubredditSubscription());

        searchInput = new EditText(this);
        searchInput.setHint("Search Reddit media");
        searchInput.setTextColor(Color.WHITE);
        searchInput.setHintTextColor(0xFF8E8E8E);
        searchInput.setTextSize(14);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setPadding(dp(12), 0, dp(12), 0);
        searchInput.setBackground(rounded(0xE51A1A1A, 14));
        searchInput.setVisibility(View.GONE);
        topHeader.addView(searchInput, new LinearLayout.LayoutParams(0, dp(40), 1f));
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                beginSearch();
                return true;
            }
            return false;
        });

        searchGoButton = topPill("Search");
        searchGoButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams searchButtonParams = new LinearLayout.LayoutParams(dp(76), dp(38));
        searchButtonParams.leftMargin = dp(5);
        topHeader.addView(searchGoButton, searchButtonParams);
        searchGoButton.setOnClickListener(v -> {
            if (screen == Screen.SEARCH) beginSearch();
            else if (screen == Screen.HOME && context.equals("subreddit")) openSearchScreen();
        });

        searchSuggestionsBox = new LinearLayout(this);
        searchSuggestionsBox.setOrientation(LinearLayout.VERTICAL);
        searchSuggestionsBox.setBackground(rounded(0xF5141414, 14));
        searchSuggestionsBox.setPadding(dp(6), dp(4), dp(6), dp(4));
        searchSuggestionsBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sugParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sugParams.topMargin = dp(4);
        topBar.addView(searchSuggestionsBox, sugParams);

        searchInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                if (searchAutocompleteRunnable != null) {
                    searchInput.removeCallbacks(searchAutocompleteRunnable);
                }
                String text = s == null ? "" : s.toString().trim();
                if (screen != Screen.SEARCH || text.length() < 2) {
                    hideSearchSuggestions();
                    return;
                }
                searchAutocompleteRunnable = () -> InfiniClient.autocomplete(text, suggestions -> {
                    if (screen != Screen.SEARCH || !text.equals(searchInput.getText().toString().trim())) return;
                    showSearchSuggestions(suggestions);
                });
                searchInput.postDelayed(searchAutocompleteRunnable, 300L);
            }
        });

        // Bottom pullout UI is the only control surface.
        // Feed / Sort / Media / Layout live under Home/View/Settings below.
        controlRow = null;
        feedButton = null;
        sortButton = null;
        filterButton = null;
        layoutButton = null;

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER);
        bottomBar.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xFA000000, 0xD9000000, 0x70000000, 0x00000000}));
        appLayer.addView(bottomBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64), Gravity.BOTTOM));

        addNavButton("Home", this::showHomeCommandSheet);
        addNavButton("View", this::showViewCommandSheet);
        addNavButton("Collections", this::showCollectionsCommandSheet);
        saveCommandButton = addNavButton("Save", this::saveCurrentPostFromCommandBar);
        addNavButton("Settings", this::showSettingsCommandSheet);

        // Status is intentionally a small transient bottom banner, never a
        // blocking center-screen loading card. Loading work happens silently.
        statusPanel = new LinearLayout(this);
        statusPanel.setOrientation(LinearLayout.HORIZONTAL);
        statusPanel.setGravity(Gravity.CENTER_VERTICAL);
        statusPanel.setPadding(dp(14), dp(8), dp(14), dp(8));
        statusPanel.setBackground(rounded(0xE6151515, 999));
        progress = new ProgressBar(this);
        progress.setVisibility(View.GONE);
        statusText = new TextView(this);
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(12);
        statusText.setGravity(Gravity.CENTER);
        statusPanel.addView(statusText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams statusParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        statusParams.leftMargin = dp(12);
        statusParams.rightMargin = dp(12);
        statusParams.bottomMargin = dp(18);
        appLayer.addView(statusPanel, statusParams);
        statusPanel.setVisibility(View.GONE);

        readUndoHud = new Button(this);
        readUndoHud.setAllCaps(false);
        readUndoHud.setText("Didn't view the last post? Tap to unhide");
        readUndoHud.setTextColor(Color.WHITE);
        readUndoHud.setTextSize(11);
        readUndoHud.setMinHeight(0);
        readUndoHud.setMinimumHeight(0);
        readUndoHud.setPadding(dp(10), 0, dp(10), 0);
        readUndoHud.setBackground(rounded(0xE61B1B1B, 999));
        readUndoHud.setVisibility(View.GONE);
        FrameLayout.LayoutParams rup = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        rup.topMargin = dp(8);
        appLayer.addView(readUndoHud, rup);
        readUndoHud.setOnClickListener(v -> undoLastReadClassification());

        recoveryHud = new Button(this);
        recoveryHud.setAllCaps(false);
        recoveryHud.setText("Feed stalled · Tap to recover");
        recoveryHud.setTextColor(Color.WHITE);
        recoveryHud.setTextSize(11);
        recoveryHud.setMinHeight(0);
        recoveryHud.setMinimumHeight(0);
        recoveryHud.setPadding(dp(10), 0, dp(10), 0);
        recoveryHud.setBackground(rounded(0xE6513B16, 999));
        recoveryHud.setVisibility(View.GONE);
        FrameLayout.LayoutParams rhp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        rhp.topMargin = dp(46);
        appLayer.addView(recoveryHud, rhp);
        recoveryHud.setOnClickListener(v -> recoverStalledFeed(true));

        browserBack = new Button(this);
        browserBack.setAllCaps(false);
        browserBack.setText("‹ Back");
        browserBack.setTextColor(Color.WHITE);
        browserBack.setTextSize(14);
        browserBack.setBackground(rounded(0xE6202020, 999));
        browserBack.setVisibility(View.GONE);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(dp(88), dp(42), Gravity.BOTTOM | Gravity.START);
        bp.bottomMargin = dp(14);
        bp.leftMargin = dp(8);
        root.addView(browserBack, bp);
        browserBack.setOnClickListener(v -> closeBrowser());

        streamReturnButton = new Button(this);
        streamReturnButton.setAllCaps(false);
        streamReturnButton.setText("‹ Stream");
        streamReturnButton.setTextColor(Color.WHITE);
        streamReturnButton.setTextSize(13);
        streamReturnButton.setMinHeight(0);
        streamReturnButton.setMinWidth(0);
        streamReturnButton.setContentDescription("Return to Stream at previous scroll position");
        streamReturnButton.setBackground(rounded(0xE6202020, 999));
        streamReturnButton.setVisibility(View.GONE);
        FrameLayout.LayoutParams srp = new FrameLayout.LayoutParams(
                dp(112), dp(42), Gravity.BOTTOM | Gravity.START);
        srp.leftMargin = dp(8);
        srp.bottomMargin = systemBottomPx + dp(76);
        appLayer.addView(streamReturnButton, srp);
        streamReturnButton.setOnClickListener(v -> returnToStream());

        updateChrome();
        applyLayoutVisibility();
    
        // Fullscreen opens clean. One media tap reveals the bottom pullout command bar.
        setFullscreenChrome(!layoutMode.equals("fullscreen"));
}

    private void applySystemInsets(int top, int bottom) {
        systemTopPx = Math.max(0, top);
        systemBottomPx = Math.max(0, bottom);
        if (readUndoHud != null) {
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) readUndoHud.getLayoutParams();
            p.topMargin = systemTopPx + dp(8);
            readUndoHud.setLayoutParams(p);
        }
        if (recoveryHud != null) {
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) recoveryHud.getLayoutParams();
            p.topMargin = systemTopPx + dp(46);
            recoveryHud.setLayoutParams(p);
        }
        if (streamReturnButton != null) {
            FrameLayout.LayoutParams srp = (FrameLayout.LayoutParams)
                    streamReturnButton.getLayoutParams();
            srp.bottomMargin = systemBottomPx + dp(76);
            streamReturnButton.setLayoutParams(srp);
        }
        if (topBar == null) return;

        boolean compactTop = screen == Screen.ACCOUNT;
        int topContent = compactTop ? dp(52) : dp(96);
        FrameLayout.LayoutParams tp = (FrameLayout.LayoutParams) topBar.getLayoutParams();
        tp.height = systemTopPx + topContent;
        topBar.setLayoutParams(tp);
        topBar.setPadding(dp(8), systemTopPx + dp(4), dp(8), dp(4));

        FrameLayout.LayoutParams bp = (FrameLayout.LayoutParams) bottomBar.getLayoutParams();
        bp.height = systemBottomPx + dp(64);
        bottomBar.setLayoutParams(bp);
        bottomBar.setPadding(dp(5), dp(3), dp(5), systemBottomPx + dp(3));

        gridView.setPadding(0, systemTopPx + dp(96), 0, systemBottomPx + dp(64));

        FrameLayout.LayoutParams ap = (FrameLayout.LayoutParams) accountView.getLayoutParams();
        ap.topMargin = systemTopPx + dp(52);
        ap.bottomMargin = systemBottomPx + dp(64);
        accountView.setLayoutParams(ap);

        FrameLayout.LayoutParams backParams = (FrameLayout.LayoutParams) browserBack.getLayoutParams();
        backParams.topMargin = 0;
        backParams.bottomMargin = systemBottomPx + dp(14);
        browserBack.setLayoutParams(backParams);

        postAdapter.setSystemInsets(systemTopPx, systemBottomPx);

        // System-inset/keyboard updates must not hide Search's input bar.
        // Visibility is controlled by setFullscreenChrome() for the screen.
        if (gridView != null) gridView.setPadding(0, systemTopPx + dp(8), 0, systemBottomPx + dp(72));
        if (statusPanel != null && statusPanel.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams statusParams = (FrameLayout.LayoutParams) statusPanel.getLayoutParams();
            statusParams.bottomMargin = systemBottomPx + dp(78);
            statusPanel.setLayoutParams(statusParams);
        }

        if (compactMenuButton != null) compactMenuButton.setVisibility(View.GONE);
}

    private void installSessionTransport(boolean loadNow) {
        AppDiagnostics.record("session", "creating Reddit transport reload=" + loadNow);
        WebView oldView = sessionView;
        RedditSessionEngine oldEngine = engine;

        if (oldEngine != null) {
            try { oldEngine.cancelPendingRequests(); } catch (Exception ignored) {}
        }

        if (oldView != null) {
            try { oldView.stopLoading(); } catch (Exception ignored) {}
            try { oldView.removeJavascriptInterface("NativeRedditBridge"); } catch (Exception ignored) {}
            try { root.removeView(oldView); } catch (Exception ignored) {}
            try { oldView.destroy(); } catch (Exception ignored) {}
        }

        sessionView = new WebView(this);
        sessionView.setBackgroundColor(Color.BLACK);
        sessionView.setVisibility(browserPurpose == BrowserPurpose.NONE ? View.GONE : View.VISIBLE);

        WebSettings settings = sessionView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cookies.setAcceptThirdPartyCookies(sessionView, true);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        }

        engine = new RedditSessionEngine(sessionView, this::onSessionReady);
        sessionView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleWebNavigation(request.getUrl() != null ? request.getUrl().toString() : null);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleWebNavigation(url);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (view != sessionView || request == null || !request.isForMainFrame()) return;
                Log.e(WEB_LOG_TAG, "Session page load error host="
                        + (request.getUrl() == null ? "unknown" : request.getUrl().getHost())
                        + " code=" + (error == null ? "unknown" : error.getErrorCode())
                        + " description=" + (error == null ? "" : error.getDescription()));
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            WebResourceResponse response) {
                super.onReceivedHttpError(view, request, response);
                if (view != sessionView || request == null || !request.isForMainFrame()) return;
                Log.e(WEB_LOG_TAG, "Session HTTP error host="
                        + (request.getUrl() == null ? "unknown" : request.getUrl().getHost())
                        + " status=" + (response == null ? "unknown" : response.getStatusCode()));
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (view != sessionView || engine == null) return;
                Log.i(WEB_LOG_TAG, "Session page finished host="
                        + (url == null ? "unknown" : Uri.parse(url).getHost()));
                engine.markReady(url);
                if (browserPurpose == BrowserPurpose.LOGIN && !isLoginUrl(url)) {
                    refreshIdentity(() -> {
                        if (!username.isEmpty()) {
                            closeBrowser();
                            loadSubscriptions(null);
                            if (screen == Screen.FAVORITES) loadFavoritesInternal();
                            else if (screen == Screen.HOME && context.equals("home")) loadFeed(true);
                        }
                    });
                }
            }
        });

        FrameLayout.LayoutParams params = match();
        root.addView(sessionView, 0, params);

        if (loadNow) {
            initialized = false;
            browserPurpose = BrowserPurpose.NONE;
            sessionView.setVisibility(View.GONE);
            sessionView.loadUrl(REDDIT + "/");
        }
    }

    private void hardResetRedditTransport() {
        if (root == null) return;

        cancelObsoleteRedditRequests();
        loading = false;
        feedLoading = false;
        feedRecoveryRetried = false;
        feedRecoveryToken++;
        if (feedRecoveryRunnable != null) {
            root.removeCallbacks(feedRecoveryRunnable);
            feedRecoveryRunnable = null;
        }

        setFullscreenChrome(true);
        if (recoveryHud != null) {
            recoveryHud.setText("Reconnecting Reddit session…");
            recoveryHud.setVisibility(View.VISIBLE);
            recoveryHud.bringToFront();
        }

        setStatus("Reconnecting Reddit session…", true);
        installSessionTransport(true);

        root.postDelayed(() -> {
            if (engine != null && !engine.isReady() && screen == Screen.HOME) {
                if (recoveryHud != null) {
                    recoveryHud.setText("Session reconnect failed · Tap to retry");
                    recoveryHud.setVisibility(View.VISIBLE);
                    recoveryHud.bringToFront();
                }
                setStatus("Reddit session did not reconnect.", false);
                setFullscreenChrome(true);
            }
        }, 12000L);
    }

    private void onSessionReady(String url) {
        if (initialized || browserPurpose != BrowserPurpose.NONE) return;
        initialized = true;
        setStatus("Loading Reddit media…", true);
        // The identity request establishes the session, but fetching up to twelve
        // pages of joined communities must not gate the first Home render.
        // Cached joined communities can feed Random immediately; a newly
        // discovered subscription list can refresh Random once it changes.
        refreshIdentity(() -> {
            if (screen == Screen.HOME) loadFeed(true);
            loadSubscriptions(null);
        });
    }

    private boolean handleWebNavigation(String url) {
        if (url == null) return true;
        Uri uri = Uri.parse(url);
        String host = uri.getHost();
        if (host != null && (host.equals("reddit.com") || host.endsWith(".reddit.com"))) return false;
        try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); } catch (Exception ignored) {}
        return true;
    }

    private boolean isLoginUrl(String url) {
        return url != null && (url.contains("/login") || url.contains("/register"));
    }

    private void refreshIdentity(@Nullable Runnable done) {
        if (!engine.isReady()) {
            if (done != null) done.run();
            return;
        }
        engine.get("/api/me.json?raw_json=1", result -> {
            username = "";
            modhash = "";
            JSONObject root = result.jsonObject();
            JSONObject data = root != null ? root.optJSONObject("data") : null;
            if (data != null) {
                username = data.optString("name", "");
                modhash = data.optString("modhash", "");
            }
            if (done != null) done.run();
            if (screen == Screen.ACCOUNT) renderAccount();
        });
    }

    private void loadSubscriptions(@Nullable Runnable done) {
        if (username.isEmpty()) {
            if (done != null) done.run();
            if (screen == Screen.ACCOUNT) renderAccount();
            return;
        }
        loadSubscriptionsPage(
                "", 0, done, new ArrayList<>(), new LinkedHashSet<>());
    }

    private void loadSubscriptionsPage(
            String cursor,
            int page,
            @Nullable Runnable done,
            ArrayList<Subscription> pendingSubscriptions,
            LinkedHashSet<String> pendingNames) {
        if (page >= 12) {
            finishSubscriptions(done, pendingSubscriptions, pendingNames);
            return;
        }
        String path = "/subreddits/mine/subscriber.json?limit=100&raw_json=1";
        if (!cursor.isEmpty()) path += "&after=" + enc(cursor);
        engine.get(path, result -> {
            if (!result.ok) {
                // Keep the last known-good Joined snapshot. A failed refresh must
                // never temporarily turn Joined-only into an empty/allow-all set.
                if (done != null) done.run();
                if (screen == Screen.ACCOUNT) renderAccount();
                updateChrome();
                return;
            }

            JSONObject root = result.jsonObject();
            JSONObject data = root != null ? root.optJSONObject("data") : null;
            JSONArray children = data != null ? data.optJSONArray("children") : null;
            if (children != null) {
                for (int i = 0; i < children.length(); i++) {
                    JSONObject d = children.optJSONObject(i) != null
                            ? children.optJSONObject(i).optJSONObject("data") : null;
                    if (d == null) continue;
                    String name = cleanSubredditName(d.optString("display_name", ""));
                    if (name.isEmpty()) continue;
                    String key = name.toLowerCase(Locale.US);
                    if (!pendingNames.add(key)) continue;
                    pendingSubscriptions.add(new Subscription(
                            name,
                            RedditPost.decode(d.optString("title", ""))));
                }
            }
            String next = data != null ? data.optString("after", "") : "";
            if (!next.isEmpty()) {
                loadSubscriptionsPage(
                        next, page + 1, done, pendingSubscriptions, pendingNames);
            } else {
                finishSubscriptions(done, pendingSubscriptions, pendingNames);
            }
        });
    }

    private void finishSubscriptions(
            @Nullable Runnable done,
            ArrayList<Subscription> pendingSubscriptions,
            LinkedHashSet<String> pendingNames) {
        boolean joinedChanged = pendingNames != null
                && !pendingNames.isEmpty()
                && !subscriptionNames.equals(pendingNames);
        if (pendingNames != null && !pendingNames.isEmpty()) {
            subscriptions.clear();
            subscriptionNames.clear();
            subscriptions.addAll(pendingSubscriptions);
            subscriptionNames.addAll(pendingNames);
            joinedSnapshotDirty = true;
            prefs.edit()
                    .putStringSet("joinedSubredditsV1", new HashSet<>(subscriptionNames))
                    .apply();
        }

        subscriptions.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        if (done != null) done.run();
        if (screen == Screen.ACCOUNT) renderAccount();
        // Don't cancel an in-progress Random round when the refresh found
        // exactly the same joined communities. In particular, the old startup
        // callback launched loadFeed(true) here and then launched it again.
        if (done == null && joinedChanged
                && screen == Screen.HOME && context.equals("home")
                && sort.equals("random")) loadFeed(true);
        updateChrome();
    }

    private NavState captureState() {
        int position = pager != null ? pager.getCurrentItem() : 0;
        return new NavState(
                screen,
                context,
                subreddit,
                query,
                profileUser,
                sort,
                topTime,
                media,
                layoutMode,
                searchScope,
                favoriteSort,
                favoritesView,
                position);
    }

    private void pushCurrentState() {
        NavState current = captureState();
        if (!history.isEmpty() && sameState(history.peek(), current)) return;
        history.push(current);
        while (history.size() > 30) history.removeLast();
    }

    private boolean sameState(NavState a, NavState b) {
        return a.screen == b.screen
                && a.context.equals(b.context)
                && a.subreddit.equals(b.subreddit)
                && a.query.equals(b.query)
                && a.profileUser.equals(b.profileUser)
                && a.layoutMode.equals(b.layoutMode)
                && a.searchScope.equals(b.searchScope)
                && a.favoriteSort.equals(b.favoriteSort)
                && a.favoritesView.equals(b.favoritesView);
    }

    private void restoreState(NavState state) {
        screen = state.screen;
        context = state.context;
        subreddit = state.subreddit;
        query = state.query;
        profileUser = state.profileUser;
        sort = state.sort;
        topTime = state.topTime;
        media = state.media;
        layoutMode = state.layoutMode;
        searchScope = state.searchScope;
        favoriteSort = state.favoriteSort;
        favoritesView = state.favoritesView;
        pendingRestorePosition = Math.max(0, state.pagerPosition);

        accountView.setVisibility(View.GONE);
        updateChrome();

        if (screen == Screen.ACCOUNT) {
            showAccountInternal();
        } else if (screen == Screen.SEARCH) {
            query = "";
            prefs.edit().remove("lastSearch").apply();
            applyLayoutVisibility();
            replacePosts(new ArrayList<>());
            searchInput.setText("");
            setStatus("Search Reddit media by title, community, or creator.", false);
        } else if (screen == Screen.FAVORITES) {
            loadFavoritesInternal();
        } else if (screen == Screen.USER) {
            loadUserProfileInternal();
        } else {
            applyLayoutVisibility();
            loadFeed(true);
        }
    }

    private void restorePendingPosition() {
        if (pendingRestorePosition < 0 || postAdapter.getItemCount() == 0) return;
        int target = Math.min(pendingRestorePosition, postAdapter.getItemCount() - 1);
        pendingRestorePosition = -1;
        pager.setCurrentItem(target, false);
        if (layoutMode.equals("grid")) gridView.scrollToPosition(target);
    }

    private void navigateHome(String which, boolean pushHistory) {
        cancelObsoleteRedditRequests();
        commitSessionReadCatalog();
        if ("quality".equals(which)) which = "home";
        if (pushHistory && !(screen == Screen.HOME && context.equals(which) && subreddit.isEmpty())) {
            pushCurrentState();
        }
        sort = "random";
        screen = Screen.HOME;
        context = which;
        subreddit = "";
        profileUser = "";
        after = "";
        accountView.setVisibility(View.GONE);
        applyLayoutVisibility();
        updateChrome();
        loadFeed(true);
    }

    private void openSubredditFeed(String name) {
        if (name == null || name.isEmpty()) return;
        cancelObsoleteRedditRequests();
        commitSessionReadCatalog();
        history.clear();
        sort = "top";
        topTime = "all";
        screen = Screen.HOME;
        context = "subreddit";
        subreddit = name;
        profileUser = "";
        after = "";
        accountView.setVisibility(View.GONE);
        applyLayoutVisibility();
        updateChrome();
        loadFeed(true);
    }

    private void openSearchScreen() {
        cancelObsoleteRedditRequests();
        commitSessionReadCatalog();
        boolean subredditEntry = screen == Screen.HOME
                && context.equals("subreddit")
                && subreddit != null
                && !subreddit.isEmpty();

        if (screen != Screen.SEARCH) {
            searchCollectorSnapshot.clear();
            searchCollectorSnapshot.addAll(postAdapter.getPosts());
            if (subredditEntry) {
                searchSubreddit = cleanSubredditName(subreddit);
            }
            history.clear();
        }

        if (subredditEntry) {
            searchScope = "subreddit";
            prefs.edit()
                    .putString("searchScope", searchScope)
                    .putString("searchSubreddit", searchSubreddit)
                    .apply();
        }

        query = "";
        prefs.edit().remove("lastSearch").apply();
        if (screen != Screen.SEARCH) {
            sort = "best";
        }
        screen = Screen.SEARCH;
        context = "search";
        profileUser = "";
        accountView.setVisibility(View.GONE);
        applyLayoutVisibility();
        replacePosts(new ArrayList<>());
        pager.setCurrentItem(0, false);
        searchInput.setText("");
        updateChrome();
        setStatus("Search " + searchScopeDescription() + " by title, community, or creator.", false);
        searchInput.requestFocus();
    }

    private void hideSearchSuggestions() {
        if (searchSuggestionsBox != null) {
            searchSuggestionsBox.removeAllViews();
            searchSuggestionsBox.setVisibility(View.GONE);
        }
    }

    private void showSearchSuggestions(List<String> suggestions) {
        if (searchSuggestionsBox == null) return;
        searchSuggestionsBox.removeAllViews();
        if (suggestions == null || suggestions.isEmpty() || screen != Screen.SEARCH) {
            searchSuggestionsBox.setVisibility(View.GONE);
            return;
        }
        int limit = Math.min(6, suggestions.size());
        for (int i = 0; i < limit; i++) {
            final String item = suggestions.get(i);
            TextView row = new TextView(this);
            row.setText(item);
            row.setTextColor(Color.WHITE);
            row.setTextSize(14);
            row.setPadding(dp(12), dp(9), dp(12), dp(9));
            row.setOnClickListener(v -> {
                searchInput.setText(item);
                searchInput.setSelection(item.length());
                hideSearchSuggestions();
                beginSearch();
            });
            searchSuggestionsBox.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        searchSuggestionsBox.setVisibility(View.VISIBLE);
        if (topBar != null && topBar.getLayoutParams() != null) {
            topBar.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
            topBar.requestLayout();
        }
    }

    private void loadMoreSearchInfini() {
        if (screen != Screen.SEARCH || query == null || query.isEmpty()) return;
        if (searchInfiniLoadingMore || searchInfiniExhausted) return;
        if (!SearchProviderCooldown.allowed("infini-search")) return;
        final int generation = searchGeneration;
        final int startPage = searchInfiniNextPage;
        searchInfiniLoadingMore = true;
        String infiniQuery = searchScope.equals("subreddit") && !searchSubreddit.isEmpty()
                ? ("r/" + cleanSubredditName(searchSubreddit) + " " + query)
                : query;
        InfiniClient.searchPostsFromPage(infiniQuery, media, startPage, 2, new InfiniClient.SearchCallback() {
            private int received = 0;
            @Override public void onBatch(List<RedditPost> posts) {
                if (!searchStillValid(generation)) return;
                if (posts != null && !posts.isEmpty()) {
                    received += posts.size();
                    mergeSearchLayerResults(generation, posts);
                }
            }
            @Override public void onComplete() {
                if (!searchStillValid(generation)) return;
                searchInfiniLoadingMore = false;
                if (received == 0) {
                    searchInfiniExhausted = true;
                } else {
                    searchInfiniNextPage = startPage + 2;
                }
                SearchProviderCooldown.success("infini-search");
            }
            @Override public void onError(String error) {
                if (!searchStillValid(generation)) return;
                searchInfiniLoadingMore = false;
                SearchProviderCooldown.failure("infini-search", error);
                AppDiagnostics.record("search-infini-page-error", error);
            }
        });
    }

    private void beginSearch() {
        String next = searchInput.getText().toString().trim();
        long now = android.os.SystemClock.elapsedRealtime();
        if (!next.isEmpty() && next.equals(lastSubmittedQuery)
                && now - lastSubmitAtMs < 850L) {
            AppDiagnostics.record("search-duplicate", "coalesced rapid repeat submission");
            return;
        }
        lastSubmittedQuery = next;
        lastSubmitAtMs = now;
        if (next.isEmpty()) {
            query = "";
            prefs.edit().remove("lastSearch").apply();
            replacePosts(new ArrayList<>());
            setStatus("Enter a search term.", false);
            updateChrome();
            return;
        }
        query = next;
        prefs.edit().remove("lastSearch").apply();
        hideSearchSuggestions();
        searchInfiniNextPage = 4;
        searchInfiniLoadingMore = false;
        searchInfiniExhausted = false;
        searchInput.clearFocus();
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
        // Hide the top search bar once search is initiated; reopening Search
        // from the bottom menu clears query and brings the bar back.
        screen = Screen.SEARCH;
        cancelObsoleteRedditRequests();
        loadSearchInternal();
    }

    private void openUserProfile(String name) {
        if (name == null || name.isEmpty()) return;
        cancelObsoleteRedditRequests();
        commitSessionReadCatalog();
        loading = false;
        feedGeneration++;
        pushCurrentState();
        screen = Screen.USER;
        profileUser = name;
        context = "user";
        subreddit = "";
        accountView.setVisibility(View.GONE);
        applyLayoutVisibility();
        updateChrome();
        loadUserProfileInternal();
    }

    private void cancelObsoleteRedditRequests() {
        if (engine != null) engine.cancelPendingRequests();
        loading = false;
        feedLoading = false;
        searchLoading = false;
        profileLoading = false;
        favoritesLoading = false;
    }

    private void loadFeed(boolean reset) {
        if (reset && screen == Screen.HOME
                && context.equals("subreddit")
                && subreddit != null
                && !subreddit.isEmpty()) {
            hydrateSubredditCache(subreddit);
        }

        if (engine == null || !engine.isReady()) {
            if (screen == Screen.HOME && initialized) hardResetRedditTransport();
            return;
        }
        if (reset) cancelObsoleteRedditRequests();
        if (feedLoading && !reset) return;
        armFeedRecoveryWatchdog();

        if (screen == Screen.HOME && context.equals("multi")) {
            loadMultiSubredditFair(reset);
            return;
        }

        // Home Random is its own round-robin loader. It must handle both the
        // initial reset and every near-end refill; otherwise pagination falls
        // through to the ordinary Reddit listing after the first random batch.
        if (homeSubscriptionRandomEnabled()) {
            loadHomeSubscriptionRandom(reset);
            return;
        }

        if (reset) {
            feedGeneration++;
            loading = false;
            after = "";
            feedSeenPostIds.clear();
            feedSeenCursors.clear();
            archivePrefetchGeneration++;
            archivePrefetchRunning = false;
            archivePrefetchDone = false;
            scrolllerPrefetchRunning = false;
            scrolllerPrefetchDone = false;
            historicalPrefetchRunning = false;
            historicalPrefetchDone = false;
            pullPushPrefetchRunning = false;
            pullPushPrefetchDone = false;
            pullPushBeforeUtc = 0L;
            topAllArchiveRunning = false;
            topAllArchiveDone = false;
            deferredAppends.clear();
            deferredAppendScheduled = false;
            feedReservoir.clear();
            feedReservoirIds.clear();
            replacePosts(new ArrayList<>());
            pager.setCurrentItem(0, false);
            setStatus("Loading media…", true);
        }

        final int generation = feedGeneration;
        loading = true;
        feedLoading = true;
        fetchFeedPages(generation, reset, new ArrayList<>(), 0);
    }

    private void fetchFeedPages(
            int generation,
            boolean reset,
            ArrayList<RedditPost> collected,
            int page) {
        if (generation != feedGeneration || screen != Screen.HOME) return;

        String cursor = after == null ? "" : after;
        if (!cursor.isEmpty() && !feedSeenCursors.add(cursor)) {
            after = "";
            finishFeedCollection(generation, reset, collected);
            return;
        }

        String path = listingPath(cursor);
        engine.get(path, result -> {
            if (generation != feedGeneration || screen != Screen.HOME) return;
            if (!result.ok) {
                recordFeedFailure(path, result);
                // If at least one live page already arrived, keep it instead of
                // turning a later pagination/rate-limit failure into a dead feed.
                if (!collected.isEmpty()) {
                    after = "";
                    finishFeedCollection(generation, reset, collected);
                    return;
                }
                if (context.equals("multi") && result.status == 404) {
                    after = "";
                    setStatus("Preset route unavailable; retrying subreddits individually…", true);
                    fetchMulti404Fallback(
                            generation,
                            reset,
                            collected,
                            multiCommunities(),
                            0);
                    return;
                }
                loading = false;
                feedLoading = false;
                if (context.equals("subreddit") && subreddit != null && !subreddit.isEmpty()) {
                    setStatus("Live Reddit unavailable; loading cached/archive r/" + subreddit + "…", true);
                    hydrateSubredditCache(subreddit);
                    prefetchHistoricalSubredditIfNeeded(true);
                    prefetchPullPushSubredditIfNeeded();
                    return;
                }
                if (reset && (context.equals("home") || context.equals("popular"))) {
                    setStatus("Live Reddit returned HTTP " + result.status + "; loading Infini NSFW feed…", true);
                    InfiniClient.searchPosts("nsfw", media, 2, new InfiniClient.SearchCallback() {
                        private final ArrayList<RedditPost> fallbackPosts = new ArrayList<>();
                        @Override public void onBatch(List<RedditPost> posts) {
                            if (generation != feedGeneration || screen != Screen.HOME) return;
                            if (posts != null) {
                                for (RedditPost p : posts) {
                                    if (p != null && matchesMedia(p)) fallbackPosts.add(p);
                                }
                            }
                        }
                        @Override public void onComplete() {
                            if (generation != feedGeneration || screen != Screen.HOME) return;
                            if (!fallbackPosts.isEmpty()) {
                                finishFeedCollection(generation, true, fallbackPosts);
                            } else if (postAdapter.getItemCount() == 0) {
                                setStatus("Reddit feed failed: HTTP " + result.status, false);
                            } else {
                                hideStatus();
                            }
                        }
                        @Override public void onError(String error) {
                            if (generation != feedGeneration || screen != Screen.HOME) return;
                            if (postAdapter.getItemCount() == 0) {
                                setStatus("Reddit feed failed: HTTP " + result.status, false);
                            } else {
                                hideStatus();
                            }
                        }
                    });
                    return;
                }
                if (postAdapter.getItemCount() == 0) {
                    setStatus("Reddit feed failed: " + lastFeedFailurePath
                            + " · " + friendlyError(result)
                            + (username.isEmpty() ? " · Sign in via Settings > Account" : ""), false);
                }
                return;
            }

            JSONObject rootJson = result.jsonObject();
            JSONObject data = rootJson != null ? rootJson.optJSONObject("data") : null;
            JSONArray children = data != null ? data.optJSONArray("children") : null;
            if (children != null) {
                for (int i = 0; i < children.length(); i++) {
                    RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
                    if (post == null || !matchesMedia(post)) continue;
                    String key = canonicalPostKey(post);
                    if (key.isEmpty() || !feedSeenPostIds.add(key)) continue;
                    if (isReadHiddenForDiscovery(post)
                            || isSavedForUnread(post)
                            || isContentBlocked(post)) continue;
                    collected.add(post);
                }
            }

            String next = data != null ? data.optString("after", "") : "";
            after = next;

            // Make subreddit/feed entry feel immediate, but honor Random before
            // anything reaches the screen. Previously page 0 was shown in Reddit's
            // remote "new" order and only later pages were shuffled.
            if (reset && page == 0 && !collected.isEmpty()) {
                ArrayList<RedditPost> firstBatch = new ArrayList<>(collected);
                if (sort.equals("random")) Collections.shuffle(firstBatch);

                int visibleCount = Math.min(FEED_VISIBLE_AHEAD_TARGET, firstBatch.size());
                replacePosts(new ArrayList<>(firstBatch.subList(0, visibleCount)));
                if (firstBatch.size() > visibleCount) {
                    enqueueFeedReservoir(
                            new ArrayList<>(firstBatch.subList(visibleCount, firstBatch.size())));
                }
                hideStatus();
                updateChrome();
            }

            boolean topAll = sort.equals("top") && topTime.equals("all");
            boolean random = sort.equals("random");
            boolean oldest = sort.equals("oldest");
            boolean multi = context.equals("multi");
            int target = multi ? 180 : oldest ? 350 : random ? 320 : 60;
            int pageLimit = multi ? 2 : topAll ? 4 : oldest ? 5 : random ? 6 : 5;
            boolean canContinue = !next.isEmpty()
                    && !feedSeenCursors.contains(next)
                    && page + 1 < pageLimit;
            boolean needMore = topAll || random || oldest || collected.size() < target;

            if (canContinue && needMore) {
                root.postDelayed(
                        () -> fetchFeedPages(generation, reset, collected, page + 1),
                        180L);
                return;
            }

            finishFeedCollection(generation, reset, collected);
        });
    }

    private ArrayList<String> multiCommunities() {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        String[] parts = subreddit == null ? new String[0] : subreddit.split("\\+");
        for (String part : parts) {
            String clean = cleanSubredditName(part);
            if (!clean.isEmpty()) unique.add(clean);
        }
        return new ArrayList<>(unique);
    }

    private String singlePresetListingPath(String target) {
        String remoteSort = sort;
        if (remoteSort.equals("random") || remoteSort.equals("oldest")) remoteSort = "new";
        String base = remoteSort.equals("best")
                ? "/r/" + enc(target) + "/hot.json"
                : "/r/" + enc(target) + "/" + remoteSort + ".json";
        String path = base + "?limit=50&raw_json=1&show=all";
        if (sort.equals("top")) path += "&t=" + enc(topTime);
        return path;
    }

    private void fetchMulti404Fallback(
            int generation,
            boolean reset,
            ArrayList<RedditPost> collected,
            ArrayList<String> communities,
            int index) {
        if (generation != feedGeneration || screen != Screen.HOME || !context.equals("multi")) return;

        if (index >= communities.size() || collected.size() >= 100) {
            after = "";
            boolean empty = collected.isEmpty();
            finishFeedCollection(generation, reset, collected);
            if (empty) setStatus("No accessible media matched this preset/filter.", false);
            return;
        }

        String target = communities.get(index);
        engine.get(singlePresetListingPath(target), result -> {
            if (generation != feedGeneration || screen != Screen.HOME || !context.equals("multi")) return;

            if (result.ok) {
                JSONObject rootJson = result.jsonObject();
                JSONObject data = rootJson != null ? rootJson.optJSONObject("data") : null;
                JSONArray children = data != null ? data.optJSONArray("children") : null;
                if (children != null) {
                    for (int i = 0; i < children.length(); i++) {
                        RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
                        if (post == null || !matchesMedia(post)) continue;
                        String key = canonicalPostKey(post);
                        if (key.isEmpty() || !feedSeenPostIds.add(key)) continue;
                        if (isReadHiddenForDiscovery(post)
                                || isSavedForUnread(post)
                                || isContentBlocked(post)) continue;
                        collected.add(post);
                    }
                }

                // Show the first successful subreddit immediately while the remaining
                // preset members continue through the serialized request queue.
                if (reset && postAdapter.getItemCount() == 0 && !collected.isEmpty()) {
                    ArrayList<RedditPost> firstVisible = new ArrayList<>(collected);
                    if (sort.equals("random")) Collections.shuffle(firstVisible);
                    replacePosts(firstVisible);
                    hideStatus();
                    updateChrome();
                }
            }

            root.postDelayed(
                    () -> fetchMulti404Fallback(
                            generation,
                            reset,
                            collected,
                            communities,
                            index + 1),
                    180L);
        });
    }

    private void finishFeedCollection(
            int generation,
            boolean reset,
            ArrayList<RedditPost> collected) {
        if (generation != feedGeneration || screen != Screen.HOME) return;
        loading = false;
        feedLoading = false;

        if (sort.equals("random")) {
            Collections.shuffle(collected);
        } else if (sort.equals("oldest")) {
            collected.sort((a, b) -> Long.compare(a.createdUtc, b.createdUtc));
        }

        if (screen == Screen.HOME) {
            enqueueFeedReservoir(collected);
            drainFeedReservoir();
        } else if (reset && postAdapter.getItemCount() == 0) {
            replacePosts(collected);
        } else {
            appendUnique(collected);
        }

        if (postAdapter.getItemCount() == 0) {
            setStatus("No unique media posts match this feed/filter.", false);
        } else {
            hideStatus();
        }
        updateChrome();
        restorePendingPosition();
        prefetchSubredditReservoir();

        if (context.equals("subreddit") && sort.equals("top") && topTime.equals("all")) {
            prefetchHistoricalTopAllIfNeeded(generation);
        }
    }

    private boolean homeSubscriptionRandomEnabled() {
        // Use fair joined-community rotation only when subscriptions exist.
        // Without a joined snapshot, retain the v3.9.5 behavior: load the
        // working Home /new.json listing and shuffle it. Joined-only filtering
        // still fails closed when membership cannot be verified.
        return screen == Screen.HOME
                && context.equals("home")
                && sort.equals("random")
                && !subscriptions.isEmpty();
    }

    private void loadHomeSubscriptionRandom(boolean reset) {
        if (engine == null || !engine.isReady()) {
            setStatus("Random is waiting for a Reddit session.", false);
            return;
        }
        if (reset) cancelObsoleteRedditRequests();
        if (feedLoading && !reset) return;

        if (reset) {
            feedGeneration++;
            homeRandomGeneration++;
            homeRandomFailuresThisLoad = 0;
            homeRandomArchiveFailuresThisLoad = 0;
            homeRandomPreferArchive = false;
            homeRandomLastSource = "none";
            lastFeedFailurePath = "";
            lastFeedFailureStatus = 0;
            lastFeedFailureDetail = "";
            loading = false;
            after = "";
            homeRandomRound.clear();
            homeRandomRoundIndex = 0;
            homeRandomSeenPostIds.clear();
            feedSeenPostIds.clear();
            feedSeenCursors.clear();
            deferredAppends.clear();
            deferredAppendScheduled = false;
            feedReservoir.clear();
            feedReservoirIds.clear();
            pullPushPrefetchRunning = false;
            pullPushPrefetchDone = false;
            pullPushBeforeUtc = 0L;
            replacePosts(new ArrayList<>());
            pager.setCurrentItem(0, false);
            setStatus("Shuffling subscriptions…", true);
        }

        if (subscriptions.isEmpty()) {
            loading = false;
            feedLoading = false;
            setStatus("Random needs joined subreddits. Sign in via Settings > Account and refresh Home.", false);
            return;
        }

        if (homeRandomRoundIndex >= homeRandomRound.size()) prepareHomeRandomRound();
        if (homeRandomRound.isEmpty()) {
            loading = false;
            feedLoading = false;
            setStatus("No usable joined subreddits are available for Random.", false);
            return;
        }

        final int feedGen = feedGeneration;
        final int randomGen = homeRandomGeneration;

        // The local cache makes Random usable during temporary .json outages
        // without replacing the user's joined-community or unread filters.
        if (reset && feedCacheStore != null && !subscriptionNames.isEmpty()) {
            feedCacheStore.searchSubredditsAsync(
                    new HashSet<>(subscriptionNames), "", 500, cached -> {
                        if (!homeRandomContextValid(feedGen, randomGen)) return;
                        Collections.shuffle(cached);
                        // The cache callback runs on the main thread.
                        // Yield between small groups to keep touch input responsive.
                        filterHomeRandomCacheBatch(
                                cached, feedGen, randomGen, 0,
                                new ArrayList<>(), new HashSet<>());
                    });
        }

        homeRandomRequestsThisLoad = 0;
        loading = true;
        feedLoading = true;
        fetchHomeRandomRoundNext(feedGen, randomGen);
    }

    private void filterHomeRandomCacheBatch(
            List<RedditPost> cached,
            int feedGen, int randomGen, int start,
            ArrayList<RedditPost> selected,
            HashSet<String> selectedCommunities) {
        if (!homeRandomContextValid(feedGen, randomGen)) return;
        final int end = Math.min(cached.size(), start + 20);
        for (int i = start; i < end && selected.size() < 24; i++) {
            RedditPost post = cached.get(i);
            if (post == null || !matchesMedia(post)
                    || isReadHiddenForDiscovery(post)
                    || isSavedForUnread(post)
                    || isContentBlocked(post)) continue;
            String community = post.subreddit == null ? ""
                    : post.subreddit.toLowerCase(Locale.US);
            if (!selectedCommunities.add(community)) continue;
            selected.add(post);
        }
        if (end < cached.size() && selected.size() < 24) {
            if (root != null) {
                root.postDelayed(() -> filterHomeRandomCacheBatch(
                        cached, feedGen, randomGen, end,
                        selected, selectedCommunities), 8L);
            }
            return;
        }
        if (!selected.isEmpty()) {
            homeRandomLastSource = "local cache";
            appendUnique(selected);
        }
    }

    private void prepareHomeRandomRound() {
        homeRandomRound.clear();
        homeRandomRoundIndex = 0;
        HashSet<String> seen = new HashSet<>();
        for (Subscription sub : subscriptions) {
            if (sub == null) continue;
            String clean = cleanSubredditName(sub.name);
            String key = clean.toLowerCase(Locale.US);
            if (!clean.isEmpty() && seen.add(key)) homeRandomRound.add(clean);
        }
        Collections.shuffle(homeRandomRound);
    }

    private boolean homeRandomContextValid(int feedGen, int randomGen) {
        return feedGen == feedGeneration
                && randomGen == homeRandomGeneration
                && homeSubscriptionRandomEnabled();
    }

    private void finishHomeRandomBatch() {
        loading = false;
        // Always release the refill lane when a batch finishes.
        feedLoading = false;
        after = "home-random-round";

        // No visible post means the pager cannot trigger the usual near-end
        // refill. Continue the remaining joined communities automatically,
        // rather than abandoning Random after the first twelve SFW-only
        // communities. On actual source failures stop and show diagnostics;
        // don't repeat blocked requests indefinitely.
        if (postAdapter.getItemCount() == 0
                && homeRandomRoundIndex < homeRandomRound.size()
                && homeRandomFailuresThisLoad == 0
                && homeRandomArchiveFailuresThisLoad == 0) {
            final int feedGen = feedGeneration;
            final int randomGen = homeRandomGeneration;
            setStatus("Random checking more joined communities…", true);
            root.postDelayed(() -> {
                if (homeRandomContextValid(feedGen, randomGen)
                        && postAdapter.getItemCount() == 0 && !feedLoading) {
                    loadHomeSubscriptionRandom(false);
                }
            }, 650L);
            return;
        }

        if (postAdapter.getItemCount() == 0) {
            if (homeRandomFailuresThisLoad > 0 || homeRandomArchiveFailuresThisLoad > 0) {
                String reason = lastFeedFailureDetail.isEmpty()
                        ? "No live or archived content could be loaded"
                        : lastFeedFailureDetail;
                setStatus("Random failed: " + lastFeedFailurePath + " · " + reason
                        + " · live failures=" + homeRandomFailuresThisLoad
                        + " archive failures=" + homeRandomArchiveFailuresThisLoad
                        + (username.isEmpty() ? " · Sign in via Settings > Account" : ""), false);
            } else {
                setStatus("No matching media across joined subreddits and current filters.", false);
            }
        } else {
            hideStatus();
        }
        updateChrome();
        restorePendingPosition();
    }

    private void fetchHomeRandomRoundNext(int feedGen, int randomGen) {
        if (!homeRandomContextValid(feedGen, randomGen)) return;
        // Bound both success and failure rounds. A blocked endpoint should not
        // queue hundreds of requests for an account with many subscriptions.
        if (homeRandomRoundIndex >= homeRandomRound.size()
                || homeRandomRequestsThisLoad >= 12) {
            finishHomeRandomBatch();
            return;
        }

        final String targetSubreddit = homeRandomRound.get(homeRandomRoundIndex++);
        homeRandomRequestsThisLoad++;
        if (homeRandomPreferArchive) {
            fetchHomeRandomArchive(targetSubreddit, feedGen, randomGen);
            return;
        }

        String path = "/r/" + enc(targetSubreddit)
                + "/new.json?limit=100&raw_json=1&show=all";
        engine.get(path, result -> {
            if (!homeRandomContextValid(feedGen, randomGen)) return;
            if (result.ok) {
                JSONObject rootJson = result.jsonObject();
                JSONObject data = rootJson != null ? rootJson.optJSONObject("data") : null;
                JSONArray children = data != null ? data.optJSONArray("children") : null;
                if (children == null) {
                    // A 200 response containing an HTML login/challenge page,
                    // or an error JSON object, is not a valid Reddit listing.
                    homeRandomFailuresThisLoad++;
                    recordFeedFailure(path, new RedditSessionEngine.ApiResult(
                            false, result.status, "",
                            "Reddit returned no listing JSON (possible login/challenge response)"));
                    homeRandomPreferArchive = true;
                    fetchHomeRandomArchive(targetSubreddit, feedGen, randomGen);
                    return;
                }
                if (appendHomeRandomListingCandidate(children, false)) {
                    homeRandomLastSource = "Reddit live";
                }
                advanceHomeRandomRound(feedGen, randomGen);
            } else {
                homeRandomFailuresThisLoad++;
                recordFeedFailure(path, result);
                // Status 0 is a WebView transport error, not proof of HTTP 403.
                // Both 403 and status 0 can make further live .json calls futile.
                if (result.status == 0 || result.status == 401
                        || result.status == 403 || result.status == 429) {
                    homeRandomPreferArchive = true;
                }
                fetchHomeRandomArchive(targetSubreddit, feedGen, randomGen);
            }
        });
    }

    private boolean appendHomeRandomListingCandidate(JSONArray children, boolean archived) {
        if (children == null) return false;
        ArrayList<RedditPost> candidates = new ArrayList<>();
        for (int i = 0; i < children.length(); i++) {
            JSONObject raw = children.optJSONObject(i);
            RedditPost post = archived
                    ? redditPostFromArcticArchive(raw)
                    : RedditPost.fromChild(raw);
            if (post == null || !matchesMedia(post)
                    || post.id == null || post.id.isEmpty()
                    || isReadHiddenForDiscovery(post)
                    || isSavedForUnread(post)
                    || isContentBlocked(post)) continue;
            String key = canonicalPostKey(post);
            if (key.isEmpty() || homeRandomSeenPostIds.contains(key)) continue;
            candidates.add(post);
        }
        if (candidates.isEmpty()) return false;
        Collections.shuffle(candidates);
        RedditPost selected = candidates.get(0);
        String key = canonicalPostKey(selected);
        homeRandomSeenPostIds.add(key);
        feedSeenPostIds.add(key);
        ArrayList<RedditPost> one = new ArrayList<>();
        one.add(selected);
        appendUnique(one);
        return true;
    }

    private void fetchHomeRandomArchive(
            String targetSubreddit, int feedGen, int randomGen) {
        final boolean[] found = {false};
        ArcticShiftClient.crawlSubredditNsfw(targetSubreddit, 100, new ArcticShiftClient.CrawlCallback() {
            @Override
            public void onBatch(JSONArray items) {
                if (!homeRandomContextValid(feedGen, randomGen) || found[0]) return;
                if (appendHomeRandomListingCandidate(items, true)) {
                    found[0] = true;
                    homeRandomLastSource = "Arctic Shift archive";
                }
            }

            @Override
            public void onComplete() {
                if (!homeRandomContextValid(feedGen, randomGen)) return;
                advanceHomeRandomRound(feedGen, randomGen);
            }

            @Override
            public void onError(String error) {
                if (!homeRandomContextValid(feedGen, randomGen)) return;
                homeRandomArchiveFailuresThisLoad++;
                Log.e(WEB_LOG_TAG, "Random archive r/" + targetSubreddit + ": " + error);
                advanceHomeRandomRound(feedGen, randomGen);
            }
        });
    }

    private void advanceHomeRandomRound(int feedGen, int randomGen) {
        if (!homeRandomContextValid(feedGen, randomGen)) return;
        root.postDelayed(() -> fetchHomeRandomRoundNext(feedGen, randomGen), 280L);
    }

    private String listingPath(String cursor) {
        if (context.equals("multi")) return multiListingPath(cursor);

        String remoteSort = sort;
        if (remoteSort.equals("random") || remoteSort.equals("oldest")) {
            remoteSort = "new";
        }

        String base;
        if (context.equals("home")) {
            base = remoteSort.equals("best") ? "/.json" : "/" + remoteSort + ".json";
        } else if (context.equals("popular")) {
            base = remoteSort.equals("best")
                    ? "/r/popular/hot.json"
                    : "/r/popular/" + remoteSort + ".json";
        } else {
            base = remoteSort.equals("best")
                    ? "/r/" + enc(subreddit) + "/hot.json"
                    : "/r/" + enc(subreddit) + "/" + remoteSort + ".json";
        }

        String path = base + "?limit=100&raw_json=1&show=all";
        if (sort.equals("top")) path += "&t=" + enc(topTime);
        if (cursor != null && !cursor.isEmpty()) path += "&after=" + enc(cursor);
        return path;
    }

    private String barePostId(String id) {
        if (id == null) return "";
        String clean = id.trim().toLowerCase(Locale.US);
        if (clean.startsWith("t3_")) clean = clean.substring(3);
        return clean;
    }

    private boolean hiddenContainsPostId(String id) {
        if (id == null || id.isEmpty()) return false;
        if (hiddenPosts.containsKey(id)) return true;
        String bare = barePostId(id);
        if (bare.isEmpty()) return false;
        return hiddenPosts.containsKey(bare) || hiddenPosts.containsKey("t3_" + bare);
    }

    private boolean hiddenContainsMedia(RedditPost post) {
        if (post == null) return false;
        String mediaKey = canonicalMediaKey(post);
        return !mediaKey.isEmpty() && hiddenMediaKeys.contains(mediaKey);
    }

    private boolean savedContainsPostId(String id) {
        if (id == null || id.isEmpty()) return false;
        if (savedPostIds.contains(id)) return true;
        String bare = barePostId(id);
        if (bare.isEmpty()) return false;
        return savedPostIds.contains(bare) || savedPostIds.contains("t3_" + bare);
    }

    private boolean sessionReadContainsPostId(String id) {
        String bare = barePostId(id);
        return !bare.isEmpty() && sessionReadCatalog.containsKey(bare);
    }

    private boolean sessionReadContainsMedia(RedditPost post) {
        if (post == null) return false;
        String mediaKey = canonicalMediaKey(post);
        return !mediaKey.isEmpty() && sessionReadMediaKeys.contains(mediaKey);
    }

    private boolean isSavedForUnread(RedditPost post) {
        return post != null
                && post.id != null
                && !post.id.isEmpty()
                && (post.saved || savedContainsPostId(post.id));
    }

    private boolean isContentBlocked(RedditPost post) {
        if (post != null && !post.nsfw) return true;

        if (post == null) return false;
        if (!ContentTaxonomy.matches(post, peopleFilterMask)) return true;
        if (!passesDiscoveryFilters(post)) return true;
        if (!blockLgbtTopics && !blockGoreContent) return false;

        String title = post.title == null ? "" : post.title;
        String community = post.subreddit == null ? "" : post.subreddit;
        String permalink = post.permalink == null ? "" : post.permalink;
        String sourceUrl = post.sourceUrl == null ? "" : post.sourceUrl;
        String normalized = normalizeFilterText(
                title + " " + community + " " + permalink + " " + sourceUrl);
        String communityKey = community.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9]", "");

        if (blockLgbtTopics) {
            if (containsFilterPhrase(normalized,
                    "gay", "lesbian", "bisexual", "bi sexual", "pansexual", "pan sexual",
                    "homosexual", "homosexuality", "trans", "transgender", "transgendered",
                    "transsexual", "trans woman", "trans women", "trans man", "trans men",
                    "transfem", "trans fem", "transmasc", "trans masc",
                    "lgbt", "lgbtq", "lgbtqia", "queer",
                    "nonbinary", "non binary", "genderfluid", "gender fluid",
                    "genderqueer", "gender queer", "mtf", "ftm", "wlw")) {
                return true;
            }

            String[] blockedCommunityFragments = {
                    "asktransgender", "transgender", "transporn", "transgonewild",
                    "transpositive", "transadorable", "transpassing",
                    "gayporn", "gaybros", "gaymers", "lesbian", "bisexual",
                    "pansexual", "nonbinary", "genderfluid", "genderqueer",
                    "lgbt", "lgbtq", "queer", "mtf", "ftm"
            };
            for (String fragment : blockedCommunityFragments) {
                if (communityKey.contains(fragment)) return true;
            }
        }

        if (blockGoreContent) {
            if (containsFilterPhrase(normalized,
                    "gore", "gory", "blood", "bloody", "bloodshed", "nsfl",
                    "dismemberment", "dismembered", "decapitation", "decapitated",
                    "beheading", "beheaded", "mutilation", "mutilated",
                    "exposed organs", "open wound", "open wounds",
                    "graphic injury", "graphic injuries", "graphic death",
                    "violent death", "dead body", "dead bodies", "corpse", "corpses",
                    "human remains", "severed limb", "severed limbs",
                    "gunshot wound", "stab wound", "autopsy", "cadaver")) {
                return true;
            }

            String[] blockedCommunityFragments = {
                    "gore", "medicalgore", "eyeblech", "watchpeopledie",
                    "deadorvegetable", "makemycoffin", "nsfl"
            };
            for (String fragment : blockedCommunityFragments) {
                if (communityKey.contains(fragment)) return true;
            }
        }

        return false;
    }

    private static String normalizeFilterText(String value) {
        String raw = value == null ? "" : value.toLowerCase(Locale.US);
        StringBuilder normalized = new StringBuilder(raw.length() + 2);
        normalized.append(' ');
        boolean gap = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                if (gap && normalized.length() > 1) normalized.append(' ');
                normalized.append(c);
                gap = false;
            } else gap = true;
        }
        normalized.append(' ');
        return normalized.toString();
    }

    private static boolean containsFilterPhrase(String normalized, String... phrases) {
        for (String phrase : phrases) {
            String needle = normalizeFilterText(phrase);
            if (normalized.contains(needle)) return true;
        }
        return false;
    }

    private void persistSavedPostIds() {
        prefs.edit().putStringSet("savedPostIds", new HashSet<>(savedPostIds)).apply();
    }

    private boolean matchesMedia(RedditPost post) {
        if (post == null) return false;
        if (media.equals("all")) return true;

        int imageCount = post.imageUrls == null ? 0 : post.imageUrls.size();
        boolean album = imageCount >= 2;

        if (media.equals("album")) {
            return album;
        }
        if (media.equals("image")) {
            return post.mediaKind == RedditPost.MediaKind.IMAGE && !album;
        }
        if (media.equals("video")) {
            return post.mediaKind == RedditPost.MediaKind.VIDEO
                    || post.mediaKind == RedditPost.MediaKind.GIF;
        }
        return false;
    }

    private boolean showingHiddenLibrary() {
        return screen == Screen.FAVORITES && favoritesView.equals("hidden");
    }

    private void replacePosts(List<RedditPost> items) {
        if (items != null) {
            ArrayList<RedditPost> nsfwOnly = new ArrayList<>();
            for (RedditPost candidate : items) {
                if (candidate != null && candidate.nsfw) nsfwOnly.add(candidate);
            }
            items = nsfwOnly;
        }

        lastFullscreenPostId = "";
        mediaReadyPostIds.clear();
        mediaFailedPostIds.clear();
        boolean hiddenLibrary = showingHiddenLibrary();
        boolean favoritesSaved = screen == Screen.FAVORITES && favoritesView.equals("saved");
        boolean dedupeMedia = !hiddenLibrary && !favoritesSaved;
        postAdapter.setHiddenMode(hiddenLibrary);

        Set<String> ids = new HashSet<>();
        Set<String> mediaKeys = new HashSet<>();
        ArrayList<RedditPost> visible = new ArrayList<>();
        if (items != null) {
            for (RedditPost post : items) {
                if (post == null || post.id == null || post.id.isEmpty()) continue;
                if (!hiddenLibrary && !favoritesSaved
                        && (isReadHiddenForDiscovery(post)
                        || isSavedForUnread(post)
                        || isContentBlocked(post))) continue;

                String key = canonicalPostKey(post);
                if (key.isEmpty() || !ids.add(key)) continue;
                if (dedupeMedia) {
                    String mediaKey = canonicalMediaKey(post);
                    if (!mediaKey.isEmpty() && !mediaKeys.add(mediaKey)) continue;
                }
                visible.add(post);
            }
        }
        if (layoutMode.equals("grid")) {
            // Replacing/reordering a feed invalidates the prior row geometry,
            // but must not lose a post already confirmed as viewed.
            persistPendingStreamRead();
            streamReadTracker.resetContinuity();
        }
        postAdapter.setPosts(visible);
        gridAdapter.setPosts(visible);
        if (!visible.isEmpty()) {
            noteFeedContentAvailable();
            hideStatus();
            if (layoutMode.equals("fullscreen") && root != null) {
                root.post(() -> {
                    if (pager == null || postAdapter.getItemCount() == 0) return;
                    int position = Math.max(0,
                            Math.min(pager.getCurrentItem(), postAdapter.getItemCount() - 1));
                    markVisiblePostRead(position);
                    setFullscreenReadBaseline(position);
                });
            }
        }
    }

    private void hydrateSubredditCache(String targetSubreddit) {
        if (feedCacheStore == null || targetSubreddit == null || targetSubreddit.isEmpty()) return;
        final String target = targetSubreddit;
        feedCacheStore.loadSubredditAsync(target, 1200, cached -> {
            if (screen != Screen.HOME
                    || !context.equals("subreddit")
                    || subreddit == null
                    || !subreddit.equalsIgnoreCase(target)) return;
            if (cached == null || cached.isEmpty()) return;

            ArrayList<RedditPost> usable = new ArrayList<>();
            for (RedditPost post : cached) {
                if (post == null || !matchesMedia(post)) continue;
                if (!localWithinTopTime(post)) continue;
                if (isReadHiddenForDiscovery(post)
                        || isSavedForUnread(post)
                        || isContentBlocked(post)) continue;
                usable.add(post);
            }
            sortCachedFeedForCurrent(usable);
            if (usable.isEmpty()) return;

            enqueueFeedReservoir(usable);
            drainFeedReservoir();
        });
    }

    private void sortCachedFeedForCurrent(ArrayList<RedditPost> posts) {
        if (posts == null || posts.size() < 2) return;
        if (sort.equals("random")) {
            Collections.shuffle(posts);
        } else if (sort.equals("new")) {
            posts.sort((a, b) -> Long.compare(b.createdUtc, a.createdUtc));
        } else if (sort.equals("oldest")) {
            posts.sort((a, b) -> Long.compare(a.createdUtc, b.createdUtc));
        } else if (sort.equals("top")) {
            posts.sort((a, b) -> Integer.compare(b.score, a.score));
        } else if (sort.equals("hot") || sort.equals("best") || sort.equals("rising")) {
            posts.sort((a, b) -> Double.compare(localHotScore(b), localHotScore(a)));
        }
    }

    private void prefetchPullPushSubredditIfNeeded() {
        if (pullPushPrefetchRunning || pullPushPrefetchDone) return;
        if (screen != Screen.HOME || !context.equals("subreddit")) return;
        if (subreddit == null || subreddit.isEmpty()) return;
        if (feedReservoir.size() >= FEED_RESERVOIR_MAX) return;

        pullPushPrefetchRunning = true;
        final int generation = archivePrefetchGeneration;
        final String targetSubreddit = subreddit;
        final long before = pullPushBeforeUtc;

        PullPushClient.fetchSubreddit(targetSubreddit, 100, before, new PullPushClient.Callback() {
            @Override
            public void onComplete(JSONArray items) {
                if (!pullPushContextStillValid(generation, targetSubreddit)) return;
                pullPushPrefetchRunning = false;

                ArrayList<RedditPost> additions = new ArrayList<>();
                long oldest = Long.MAX_VALUE;
                int rawCount = items == null ? 0 : items.length();

                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.optJSONObject(i);
                        if (item == null) continue;
                        long created = (long) item.optDouble("created_utc", 0d);
                        if (created > 0L && created < oldest) oldest = created;

                        RedditPost post = redditPostFromArcticArchive(item);
                        if (post == null || !matchesMedia(post)) continue;
                        post.sourceOrigin = "pullpush";
                        if (post.id == null || post.id.isEmpty()) continue;
                        if (isReadHiddenForDiscovery(post)
                                || isSavedForUnread(post)
                                || isContentBlocked(post)) continue;
                        additions.add(post);
                        if (feedReservoir.size() + additions.size() >= FEED_RESERVOIR_MAX) break;
                    }
                }

                if (oldest != Long.MAX_VALUE) pullPushBeforeUtc = Math.max(1L, oldest - 1L);
                pullPushPrefetchDone = rawCount < 100 || oldest == Long.MAX_VALUE;

                if (!additions.isEmpty()) {
                    sortCachedFeedForCurrent(additions);
                    appendUnique(additions);
                    hideStatus();
                }
            }

            @Override
            public void onError(String error) {
                if (generation != archivePrefetchGeneration) return;
                pullPushPrefetchRunning = false;
                pullPushPrefetchDone = true;
            }
        });
    }

    private boolean pullPushContextStillValid(int generation, String targetSubreddit) {
        return generation == archivePrefetchGeneration
                && screen == Screen.HOME
                && context.equals("subreddit")
                && subreddit != null
                && subreddit.equalsIgnoreCase(targetSubreddit)
                && feedReservoir.size() < FEED_RESERVOIR_MAX;
    }

    private void prefetchSubredditReservoir() {
        if (screen != Screen.HOME || !context.equals("subreddit")
                || subreddit == null || subreddit.isEmpty()) return;

        boolean liveExhausted = after == null || after.isEmpty();
        boolean reservoirLow = feedReservoir.size() < FEED_RESERVOIR_REFILL_LOW;

        if (reservoirLow && liveExhausted) {
            if (!historicalPrefetchRunning) historicalPrefetchDone = false;
            if (sort.equals("random")) {
                if (!archivePrefetchRunning) archivePrefetchDone = false;
                if (!scrolllerPrefetchRunning) scrolllerPrefetchDone = false;
            }
        }

        prefetchScrolllerSubredditIfNeeded();
        prefetchHistoricalSubredditIfNeeded(false);
        if (reservoirLow) prefetchPullPushSubredditIfNeeded();

        if (!feedLoading && reservoirLow && after != null && !after.isEmpty()) {
            final int generation = archivePrefetchGeneration;
            root.postDelayed(() -> {
                if (generation != archivePrefetchGeneration) return;
                if (screen == Screen.HOME && context.equals("subreddit")
                        && !feedLoading && feedReservoir.size() < FEED_RESERVOIR_REFILL_LOW
                        && after != null && !after.isEmpty()) {
                    loadFeed(false);
                }
            }, 40);
            return;
        }

        if (sort.equals("random")
                && (feedReservoir.size() >= FEED_RESERVOIR_REFILL_LOW || after == null || after.isEmpty())) {
            prefetchRandomSubredditArchiveIfNeeded();
        }
    }

private void showQualityBrowseSheet() {
        showPresetSubmenu();
    }



    private void addQualityCategoryButton(
            LinearLayout body,
            BottomSheetDialog dialog,
            String key,
            String label) {
        boolean selected = qualityCategory.equals(key);
        Button button = sheetButton(label + (selected ? "  ✓" : ""));
        body.addView(button, sectionButtonParams());
        button.setOnClickListener(v -> {
            qualityCategory = key;
            dialog.dismiss();
            renderQualityCatalog();
        });
    }

    private boolean eligibleQualityUnread(RedditPost post) {
        if (post == null || !matchesMedia(post)) return false;
        if (post.id == null || post.id.isEmpty()) return false;
        return !isReadHiddenForDiscovery(post)
                && !isSavedForUnread(post)
                && !isContentBlocked(post);
    }

    private boolean matchesQualityBrowse(RedditPost post) {
        if (post == null) return false;

        String category = qualityCategory == null ? "all" : qualityCategory;
        if (category.equals("ultra")) {
            long area = (long) Math.max(0, post.mediaWidth) * Math.max(0, post.mediaHeight);
            int longEdge = Math.max(Math.max(0, post.mediaWidth), Math.max(0, post.mediaHeight));
            if (area < 8_000_000L && longEdge < 3840) return false;
        } else if (category.equals("galleries")) {
            if (post.mediaKind != RedditPost.MediaKind.GALLERY) return false;
        } else if (category.equals("images")) {
            if (post.mediaKind != RedditPost.MediaKind.IMAGE) return false;
        } else if (category.startsWith("subreddit:")) {
            String target = category.substring("subreddit:".length());
            String actual = post.subreddit == null ? "" : post.subreddit.toLowerCase(Locale.US);
            if (!actual.equals(target)) return false;
        }

        String queryText = qualityQuery == null ? "" : qualityQuery.trim().toLowerCase(Locale.US);
        if (queryText.isEmpty()) return true;
        String haystack = ((post.title == null ? "" : post.title)
                + " r/" + (post.subreddit == null ? "" : post.subreddit)
                + " u/" + (post.author == null ? "" : post.author))
                .toLowerCase(Locale.US);
        return haystack.contains(queryText);
    }

private void loadQualityCollection(boolean reset) {
        context = "home";
        sort = "random";
        loadFeed(reset);
    }



    private boolean qualityContextValid(int generation) {
        return generation == qualityCrawlGeneration
                && screen == Screen.HOME
                && context.equals("quality");
    }

    private void renderQualityCatalog() {
        ArrayList<RedditPost> visible = new ArrayList<>();
        for (RedditPost post : qualityCatalog.values()) {
            if (post == null || !matchesMedia(post)) continue;
            if (post.id == null || post.id.isEmpty()) continue;
            if (isReadHiddenForDiscovery(post)
                    || isSavedForUnread(post)
                    || isContentBlocked(post)) continue;
            if (!matchesQualityBrowse(post)) continue;
            visible.add(post);
        }
        orderQualityPosts(visible);
        replacePosts(visible);
        if (visible.isEmpty()) {
            boolean narrowed = (qualityQuery != null && !qualityQuery.trim().isEmpty())
                    || (qualityCategory != null && !qualityCategory.equals("all"));
            if (narrowed) {
                setStatus("No unread Quality posts match this search/category.", false);
            } else {
                setStatus(qualityCrawlRunning
                        ? "Finding high-resolution Reddit media…"
                        : "No unread high-resolution media is cached yet.", qualityCrawlRunning);
            }
        } else {
            hideStatus();
        }
        updateChrome();
        restorePendingPosition();
    }

    private void orderQualityPosts(ArrayList<RedditPost> posts) {
        if (sort.equals("random")) {
            Collections.shuffle(posts);
            return;
        }
        if (sort.equals("new") || sort.equals("rising")) {
            posts.sort((a, b) -> Long.compare(b.createdUtc, a.createdUtc));
            return;
        }
        posts.sort((a, b) -> {
            int quality = Long.compare(qualityRank(b), qualityRank(a));
            if (quality != 0) return quality;
            return Integer.compare(b.score, a.score);
        });
    }

    private void startQualityCrawlIfNeeded(int generation) {
        if (!qualityContextValid(generation) || qualityCrawlRunning || qualityCrawlDone) return;
        qualityCrawlRunning = true;
        qualityAuthorHits.clear();
        crawlQualitySeed(generation, 0, 0);
    }

    private void crawlQualitySeed(int generation, int seedIndex, int windowIndex) {
        if (!qualityContextValid(generation)) return;
        if (seedIndex >= QUALITY_SEED_SUBREDDITS.length) {
            crawlLearnedQualityAuthors(generation);
            return;
        }

        String community = QUALITY_SEED_SUBREDDITS[seedIndex];
        String timeframe = QUALITY_TIME_WINDOWS[windowIndex];
        String path = "/r/" + enc(community)
                + "/top.json?limit=100&raw_json=1&show=all&t=" + enc(timeframe);
        engine.get(path, result -> {
            if (!qualityContextValid(generation)) return;
            if (result.ok) {
                acceptQualityListing(result.jsonObject());
            }

            int nextWindow = windowIndex + 1;
            int nextSeed = seedIndex;
            if (nextWindow >= QUALITY_TIME_WINDOWS.length) {
                nextWindow = 0;
                nextSeed++;
            }
            final int scheduledSeed = nextSeed;
            final int scheduledWindow = nextWindow;
            root.postDelayed(
                    () -> crawlQualitySeed(generation, scheduledSeed, scheduledWindow),
                    180L);
        });
    }

    private void acceptQualityListing(JSONObject rootJson) {
        JSONObject data = rootJson != null ? rootJson.optJSONObject("data") : null;
        JSONArray children = data != null ? data.optJSONArray("children") : null;
        if (children == null) return;

        ArrayList<RedditPost> additions = new ArrayList<>();
        for (int i = 0; i < children.length(); i++) {
            RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
            if (post == null || !qualifiesForQualityCatalog(post)) continue;
            if (post.id == null || post.id.isEmpty()) continue;

            boolean fresh = qualityCatalog.putIfAbsent(post.id, post) == null;
            if (!fresh) continue;

            if (post.author != null && !post.author.isEmpty() && !"[deleted]".equals(post.author)) {
                int weight = qualityRank(post) >= 10_000_000L ? 2 : 1;
                qualityAuthorHits.put(
                        post.author,
                        qualityAuthorHits.getOrDefault(post.author, 0) + weight);
            }

            if (matchesMedia(post)
                    && !isReadHiddenForDiscovery(post)
                    && !isSavedForUnread(post)
                    && !isContentBlocked(post)) {
                additions.add(post);
            }
        }

        if (!additions.isEmpty()) {
            orderQualityPosts(additions);
            appendUnique(additions);
            hideStatus();
        }
    }

    private boolean qualifiesForQualityCatalog(RedditPost post) {
        if (post.mediaKind != RedditPost.MediaKind.IMAGE
                && post.mediaKind != RedditPost.MediaKind.GALLERY) return false;
        int width = Math.max(0, post.mediaWidth);
        int height = Math.max(0, post.mediaHeight);
        if (width <= 0 || height <= 0) return false;

        long area = (long) width * height;
        int longEdge = Math.max(width, height);
        int shortEdge = Math.min(width, height);
        int gallerySize = post.imageUrls != null ? post.imageUrls.size() : 0;

        boolean highResolution = area >= 6_000_000L
                && longEdge >= 3000
                && shortEdge >= 1400;
        boolean richGallery = post.mediaKind == RedditPost.MediaKind.GALLERY
                && gallerySize >= 3
                && area >= 4_000_000L
                && longEdge >= 2400
                && shortEdge >= 1200;
        return highResolution || richGallery;
    }

    private long qualityRank(RedditPost post) {
        if (post == null) return 0L;
        long area = (long) Math.max(0, post.mediaWidth) * Math.max(0, post.mediaHeight);
        int gallerySize = post.imageUrls != null ? post.imageUrls.size() : 0;
        long galleryBonus = post.mediaKind == RedditPost.MediaKind.GALLERY
                ? Math.min(24, gallerySize) * 600_000L : 0L;
        long redditSignal = Math.min(50_000, Math.max(0, post.score)) * 250L;
        return area + galleryBonus + redditSignal;
    }

    private void crawlLearnedQualityAuthors(int generation) {
        if (!qualityContextValid(generation)) return;
        ArrayList<Map.Entry<String, Integer>> ranked = new ArrayList<>(qualityAuthorHits.entrySet());
        ranked.removeIf(entry -> entry.getValue() < 2);
        ranked.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        ArrayList<String> authors = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : ranked) {
            authors.add(entry.getKey());
            if (authors.size() >= 16) break;
        }
        crawlQualityAuthor(generation, authors, 0);
    }

    private void crawlQualityAuthor(int generation, ArrayList<String> authors, int index) {
        if (!qualityContextValid(generation)) return;
        if (index >= authors.size()) {
            finishQualityCrawl(generation);
            return;
        }

        String author = authors.get(index);
        String path = "/user/" + enc(author)
                + "/submitted.json?limit=100&raw_json=1&show=all&sort=top&t=all";
        engine.get(path, result -> {
            if (!qualityContextValid(generation)) return;
            if (result.ok) acceptQualityListing(result.jsonObject());
            root.postDelayed(() -> crawlQualityAuthor(generation, authors, index + 1), 180L);
        });
    }

    private void finishQualityCrawl(int generation) {
        if (!qualityContextValid(generation)) return;
        qualityCrawlRunning = false;
        qualityCrawlDone = true;
        QualityCatalogStore.save(this, new ArrayList<>(qualityCatalog.values()));
        if (postAdapter.getItemCount() == 0) {
            setStatus("No unread high-resolution media remains in the quality catalog.", false);
        } else {
            hideStatus();
        }
        updateChrome();
    }

    private void prefetchHistoricalSubredditIfNeeded(boolean forceFallback) {
        if (historicalPrefetchRunning || historicalPrefetchDone) return;
        if (screen != Screen.HOME || !context.equals("subreddit")) return;
        if (subreddit == null || subreddit.isEmpty()) return;

        historicalPrefetchRunning = true;
        final int generation = archivePrefetchGeneration;
        final String targetSubreddit = subreddit;
        ArcticShiftClient.crawlSubreddit(targetSubreddit, 800, new ArcticShiftClient.CrawlCallback() {
            @Override
            public void onBatch(JSONArray items) {
                if (!historicalSubredditContextValid(generation, targetSubreddit)) return;
                if (feedReservoir.size() >= FEED_RESERVOIR_MAX) return;
                ArrayList<RedditPost> additions = new ArrayList<>();
                for (int i = 0; i < items.length(); i++) {
                    RedditPost post = redditPostFromArcticArchive(items.optJSONObject(i));
                    if (post == null || !matchesMedia(post)) continue;
                    if (post.id == null || post.id.isEmpty()) continue;
                    if (feedSeenPostIds.contains(canonicalPostKey(post))) continue;
                    if (isReadHiddenForDiscovery(post)
                            || isSavedForUnread(post)
                            || isContentBlocked(post)) continue;
                    additions.add(post);
                }
                if (!additions.isEmpty()) {
                    if (sort.equals("random")) {
                        Collections.shuffle(additions);
                    } else if (sort.equals("oldest")) {
                        additions.sort((a, b) -> Long.compare(a.createdUtc, b.createdUtc));
                    } else if (sort.equals("new") || sort.equals("rising")) {
                        additions.sort((a, b) -> Long.compare(b.createdUtc, a.createdUtc));
                    } else {
                        additions.sort((a, b) -> Integer.compare(b.score, a.score));
                    }
                    appendUnique(additions);
                    hideStatus();
                }
            }

            @Override
            public void onComplete() {
                if (generation != archivePrefetchGeneration) return;
                historicalPrefetchRunning = false;
                historicalPrefetchDone = true;
                if (historicalSubredditContextValid(generation, targetSubreddit)
                        && postAdapter.getItemCount() == 0) {
                    setStatus("No unread live or archived media remains in r/" + targetSubreddit + ".", false);
                }
            }

            @Override
            public void onError(String error) {
                if (generation != archivePrefetchGeneration) return;
                historicalPrefetchRunning = false;
                historicalPrefetchDone = true;
                if (historicalSubredditContextValid(generation, targetSubreddit)
                        && postAdapter.getItemCount() == 0) {
                    setStatus("Historical r/" + targetSubreddit + " unavailable: " + error, false);
                }
            }
        });
    }

    private boolean historicalSubredditContextValid(int generation, String targetSubreddit) {
        return generation == archivePrefetchGeneration
                && screen == Screen.HOME
                && context.equals("subreddit")
                && subreddit != null
                && subreddit.equalsIgnoreCase(targetSubreddit);
    }

    private void loadHistoricalUserProfile(boolean replaceEmpty) {
        if (profileUser == null || profileUser.isEmpty()) return;
        final String targetUser = profileUser;
        ArcticShiftClient.crawlAuthor(targetUser, 2400, new ArcticShiftClient.CrawlCallback() {
            private boolean replaced = false;

            @Override
            public void onBatch(JSONArray items) {
                if (screen != Screen.USER || !targetUser.equalsIgnoreCase(profileUser)) return;
                ArrayList<RedditPost> additions = archivePostsFromArray(items);
                if (additions.isEmpty()) return;
                if (replaceEmpty && !replaced && postAdapter.getItemCount() == 0) {
                    replaced = true;
                    replacePosts(additions);
                } else {
                    appendUnique(additions);
                }
                hideStatus();
                updateChrome();
            }

            @Override
            public void onComplete() {
                if (screen != Screen.USER || !targetUser.equalsIgnoreCase(profileUser)) return;
                loading = false;
                profileLoading = false;
                if (postAdapter.getItemCount() == 0) {
                    setStatus("No unread archived media found for u/" + targetUser + ".", false);
                }
            }

            @Override
            public void onError(String error) {
                if (screen != Screen.USER || !targetUser.equalsIgnoreCase(profileUser)) return;
                loading = false;
                profileLoading = false;
                if (postAdapter.getItemCount() == 0) {
                    setStatus("Archived u/" + targetUser + " unavailable: " + error, false);
                }
            }
        });
    }

    private boolean tryHistoricalDirectSearch() {
        if (query == null) return false;
        String clean = query.trim();
        String lower = clean.toLowerCase(Locale.US);

        if (lower.startsWith("r/") || lower.startsWith("/r/")) {
            String target = clean.substring(lower.startsWith("/r/") ? 3 : 2).trim();
            target = target.replaceFirst("/.*$", "");
            if (!target.matches("[A-Za-z0-9_]{1,64}")) return false;
            loadHistoricalSearchCollection("subreddit", target);
            return true;
        }

        if (lower.startsWith("u/") || lower.startsWith("/u/")) {
            String target = clean.substring(lower.startsWith("/u/") ? 3 : 2).trim();
            target = target.replaceFirst("/.*$", "");
            if (!target.matches("[A-Za-z0-9_-]{1,32}")) return false;
            loadHistoricalSearchCollection("author", target);
            return true;
        }

        if (lower.startsWith("post:")) {
            String id = clean.substring(5).trim();
            loadHistoricalPostLookup(id);
            return true;
        }

        return false;
    }

    private void loadHistoricalSearchCollection(String kind, String target) {
        searchLoading = true;
        loading = true;
        replacePosts(new ArrayList<>());
        pager.setCurrentItem(0, false);
        setStatus("Searching historical " + (kind.equals("author") ? "u/" : "r/") + target + "…", true);

        ArcticShiftClient.CrawlCallback callback = new ArcticShiftClient.CrawlCallback() {
            @Override
            public void onBatch(JSONArray items) {
                if (screen != Screen.SEARCH) return;
                ArrayList<RedditPost> additions = archivePostsFromArray(items);
                if (!additions.isEmpty()) {
                    appendUnique(additions);
                    hideStatus();
                }
            }

            @Override
            public void onComplete() {
                if (screen != Screen.SEARCH) return;
                loading = false;
                searchLoading = false;
                if (postAdapter.getItemCount() == 0) {
                    setStatus("No unread archived media found for "
                            + (kind.equals("author") ? "u/" : "r/") + target + ".", false);
                } else {
                    hideStatus();
                }
                updateChrome();
            }

            @Override
            public void onError(String error) {
                if (screen != Screen.SEARCH) return;
                loading = false;
                searchLoading = false;
                if (postAdapter.getItemCount() == 0) {
                    setStatus("Historical lookup failed: " + error, false);
                }
            }
        };

        if (kind.equals("author")) ArcticShiftClient.crawlAuthor(target, 2400, callback);
        else ArcticShiftClient.crawlSubreddit(target, 2400, callback);
    }

    private void loadHistoricalPostLookup(String redditId) {
        searchLoading = true;
        loading = true;
        replacePosts(new ArrayList<>());
        setStatus("Looking up archived post…", true);
        ArcticShiftClient.lookupPost(redditId, new ArcticShiftClient.LookupCallback() {
            @Override
            public void onComplete(JSONArray items) {
                if (screen != Screen.SEARCH) return;
                loading = false;
                searchLoading = false;
                ArrayList<RedditPost> posts = archivePostsFromArray(items);
                replacePosts(posts);
                if (postAdapter.getItemCount() == 0) {
                    setStatus("That archived post has no recoverable unread media.", false);
                } else {
                    hideStatus();
                }
                updateChrome();
            }

            @Override
            public void onError(String error) {
                if (screen != Screen.SEARCH) return;
                loading = false;
                searchLoading = false;
                setStatus("Archived post lookup failed: " + error, false);
            }
        });
    }

    private ArrayList<RedditPost> archivePostsFromArray(JSONArray items) {
        ArrayList<RedditPost> posts = new ArrayList<>();
        if (items == null) return posts;
        for (int i = 0; i < items.length(); i++) {
            RedditPost post = redditPostFromArcticArchive(items.optJSONObject(i));
            if (post == null || !matchesMedia(post)) continue;
            if (post.id == null || post.id.isEmpty()) continue;
            if (isReadHiddenForDiscovery(post)
                    || isSavedForUnread(post)
                    || isContentBlocked(post)) continue;
            posts.add(post);
        }
        return posts;
    }

    private RedditPost redditPostFromArcticArchive(JSONObject item) {
        if (item == null) return null;
        try {
            JSONObject data = new JSONObject(item.toString());
            String id = data.optString("id", "");
            if (id.isEmpty()) return null;
            if (data.optString("name", "").isEmpty()) data.put("name", "t3_" + id);
            if (data.optString("permalink", "").isEmpty()) {
                String sr = data.optString("subreddit", "");
                data.put("permalink", "/r/" + sr + "/comments/" + id + "/");
            }
            if (data.optString("url_overridden_by_dest", "").isEmpty()
                    && !data.optString("url", "").isEmpty()) {
                data.put("url_overridden_by_dest", data.optString("url", ""));
            }
            JSONObject child = new JSONObject();
            child.put("data", data);
            RedditPost archived = RedditPost.fromChild(child);
            if (archived != null) archived.sourceOrigin = "archive";
            return archived;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void prefetchScrolllerSubredditIfNeeded() {
        if (scrolllerPrefetchRunning || scrolllerPrefetchDone) return;
        if (screen != Screen.HOME || !context.equals("subreddit") || !sort.equals("random")) return;
        if (subreddit == null || subreddit.isEmpty()) return;

        scrolllerPrefetchRunning = true;
        final int generation = archivePrefetchGeneration;
        final String targetSubreddit = subreddit;
        ScrolllerClient.crawlSubreddit(targetSubreddit, 600, new ScrolllerClient.Callback() {
            @Override
            public void onBatch(JSONArray items) {
                if (!scrolllerContextStillValid(generation, targetSubreddit)) return;
                if (feedReservoir.size() >= FEED_RESERVOIR_MAX) return;
                ArrayList<RedditPost> additions = new ArrayList<>();
                for (int i = 0; i < items.length(); i++) {
                    RedditPost post = RedditPost.fromScrolller(items.optJSONObject(i));
                    if (post == null || !matchesMedia(post)) continue;
                    if (post.id == null || post.id.isEmpty()) continue;
                    if (!feedSeenPostIds.add(canonicalPostKey(post))) continue;
                    if (isReadHiddenForDiscovery(post) || isSavedForUnread(post) || isContentBlocked(post)) continue;
                    additions.add(post);
                    if (feedReservoir.size() + additions.size() >= FEED_RESERVOIR_MAX) break;
                }
                if (!additions.isEmpty()) {
                    Collections.shuffle(additions);
                    appendUnique(additions);
                    hideStatus();
                }
            }

            @Override
            public void onComplete() {
                if (generation != archivePrefetchGeneration) return;
                scrolllerPrefetchRunning = false;
                scrolllerPrefetchDone = true;
            }

            @Override
            public void onError(String error) {
                if (generation != archivePrefetchGeneration) return;
                // Supplemental source failure must never break the Reddit feed.
                scrolllerPrefetchRunning = false;
                scrolllerPrefetchDone = true;
            }
        });
    }

    private boolean scrolllerContextStillValid(int generation, String targetSubreddit) {
        return generation == archivePrefetchGeneration
                && screen == Screen.HOME
                && context.equals("subreddit")
                && sort.equals("random")
                && subreddit != null
                && subreddit.equalsIgnoreCase(targetSubreddit)
                && feedReservoir.size() < FEED_RESERVOIR_MAX;
    }

    private void prefetchRandomSubredditArchiveIfNeeded() {
        if (archivePrefetchRunning || archivePrefetchDone) return;
        if (screen != Screen.HOME || !context.equals("subreddit") || !sort.equals("random")) return;
        if (subreddit == null || subreddit.isEmpty()) return;

        archivePrefetchRunning = true;
        final int generation = archivePrefetchGeneration;
        final String targetSubreddit = subreddit;
        fetchSubredditArchiveSource(generation, targetSubreddit, 0, "", new HashSet<>(), 0);
    }

    private boolean archiveContextStillValid(int generation, String targetSubreddit) {
        return generation == archivePrefetchGeneration
                && screen == Screen.HOME
                && context.equals("subreddit")
                && sort.equals("random")
                && subreddit != null
                && subreddit.equalsIgnoreCase(targetSubreddit);
    }

    private void fetchSubredditArchiveSource(
            int generation,
            String targetSubreddit,
            int source,
            String cursor,
            Set<String> sourceSeenCursors,
            int page) {
        if (!archiveContextStillValid(generation, targetSubreddit)) return;
        if (feedReservoir.size() >= FEED_RESERVOIR_MAX || source >= 5) {
            archivePrefetchRunning = false;
            archivePrefetchDone = true;
            return;
        }
        if (!cursor.isEmpty() && !sourceSeenCursors.add(cursor)) {
            fetchSubredditArchiveSource(
                    generation, targetSubreddit, source + 1, "", new HashSet<>(), 0);
            return;
        }

        String path = archiveListingPath(targetSubreddit, source, cursor);
        engine.get(path, result -> {
            if (!archiveContextStillValid(generation, targetSubreddit)) return;
            if (!result.ok) {
                fetchSubredditArchiveSource(
                        generation, targetSubreddit, source + 1, "", new HashSet<>(), 0);
                return;
            }

            JSONObject rootJson = result.jsonObject();
            JSONObject data = rootJson != null ? rootJson.optJSONObject("data") : null;
            JSONArray children = data != null ? data.optJSONArray("children") : null;
            ArrayList<RedditPost> additions = new ArrayList<>();
            if (children != null) {
                for (int i = 0; i < children.length(); i++) {
                    RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
                    if (post == null || !matchesMedia(post)) continue;
                    if (post.id == null || post.id.isEmpty()) continue;
                    if (!feedSeenPostIds.add(canonicalPostKey(post))) continue;
                    if (isReadHiddenForDiscovery(post) || isSavedForUnread(post) || isContentBlocked(post)) continue;
                    additions.add(post);
                }
            }
            if (!additions.isEmpty()) {
                Collections.shuffle(additions);
                appendUnique(additions);
            }

            String next = data != null ? data.optString("after", "") : "";
            boolean canContinue = !next.isEmpty()
                    && !sourceSeenCursors.contains(next)
                    && page < 4
                    && feedReservoir.size() < FEED_RESERVOIR_MAX;
            if (canContinue) {
                fetchSubredditArchiveSource(
                        generation,
                        targetSubreddit,
                        source,
                        next,
                        sourceSeenCursors,
                        page + 1);
            } else {
                fetchSubredditArchiveSource(
                        generation, targetSubreddit, source + 1, "", new HashSet<>(), 0);
            }
        });
    }

    private String archiveListingPath(String targetSubreddit, int source, String cursor) {
        String base = "/r/" + enc(targetSubreddit);
        String path;
        switch (source) {
            case 0:
                path = base + "/top.json?limit=100&raw_json=1&show=all&t=all";
                break;
            case 1:
                path = base + "/top.json?limit=100&raw_json=1&show=all&t=year";
                break;
            case 2:
                path = base + "/top.json?limit=100&raw_json=1&show=all&t=month";
                break;
            case 3:
                path = base + "/hot.json?limit=100&raw_json=1&show=all";
                break;
            default:
                path = base + "/controversial.json?limit=100&raw_json=1&show=all&t=all";
                break;
        }
        if (cursor != null && !cursor.isEmpty()) path += "&after=" + enc(cursor);
        return path;
    }

    private void enqueueFeedReservoir(List<RedditPost> incoming) {
        if (incoming == null || incoming.isEmpty()) return;
        if (feedCacheStore != null) feedCacheStore.cacheAsync(incoming);

        HashSet<String> ids = new HashSet<>();
        HashSet<String> mediaKeys = new HashSet<>();
        for (RedditPost post : postAdapter.getPosts()) {
            String key = canonicalPostKey(post);
            if (!key.isEmpty()) ids.add(key);
            String mediaKey = canonicalMediaKey(post);
            if (!mediaKey.isEmpty()) mediaKeys.add(mediaKey);
        }
        for (RedditPost post : feedReservoir) {
            String key = canonicalPostKey(post);
            if (!key.isEmpty()) ids.add(key);
            String mediaKey = canonicalMediaKey(post);
            if (!mediaKey.isEmpty()) mediaKeys.add(mediaKey);
        }

        for (RedditPost post : incoming) {
            if (feedReservoir.size() >= FEED_RESERVOIR_MAX) break;
            if (post == null || post.id == null || post.id.isEmpty()) continue;
            if (isReadHiddenForDiscovery(post)
                    || isSavedForUnread(post)
                    || isContentBlocked(post)) continue;

            String key = canonicalPostKey(post);
            if (key.isEmpty() || ids.contains(key) || !feedReservoirIds.add(key)) continue;
            String mediaKey = canonicalMediaKey(post);
            if (!mediaKey.isEmpty() && mediaKeys.contains(mediaKey)) {
                feedReservoirIds.remove(key);
                continue;
            }

            ids.add(key);
            if (!mediaKey.isEmpty()) mediaKeys.add(mediaKey);
            feedReservoir.add(post);
        }

        if (sort.equals("random") && feedReservoir.size() > 1) {
            Collections.shuffle(feedReservoir);
        }
    }

    private void drainFeedReservoir() {
        if (screen != Screen.HOME) return;

        int current = layoutMode.equals("fullscreen") && pager != null
                ? Math.max(0, pager.getCurrentItem()) : 0;
        int ahead = Math.max(0, postAdapter.getItemCount() - current - 1);
        int needed = Math.max(0, FEED_VISIBLE_AHEAD_TARGET - ahead);

        ArrayList<RedditPost> release = new ArrayList<>();
        while (needed > 0 && !feedReservoir.isEmpty()) {
            RedditPost post = feedReservoir.remove(0);
            String key = canonicalPostKey(post);
            if (!key.isEmpty()) feedReservoirIds.remove(key);
            if (post == null || isReadHiddenForDiscovery(post)
                    || isSavedForUnread(post)
                    || isContentBlocked(post)) continue;
            release.add(post);
            needed--;
        }

        if (!release.isEmpty()) appendUniqueDirect(release);
        maybeRefillFeedReservoir();
    }

    private void maybeRefillFeedReservoir() {
        if (screen != Screen.HOME || feedLoading) return;
        if (feedReservoir.size() >= FEED_RESERVOIR_REFILL_LOW) return;

        if (context.equals("home") && homeSubscriptionRandomEnabled()) {
            loadHomeSubscriptionRandom(false);
            return;
        }
        if (context.equals("multi")) {
            loadMultiSubredditFair(false);
            return;
        }
        if (after != null && !after.isEmpty()) {
            loadFeed(false);
            return;
        }
        if (context.equals("subreddit")) prefetchSubredditReservoir();
    }

    private void appendUnique(List<RedditPost> incoming) {
        if (incoming == null || incoming.isEmpty()) return;
        if (layoutMode.equals("fullscreen") && pager != null
                && pager.getScrollState() != ViewPager2.SCROLL_STATE_IDLE) {
            deferredAppends.addAll(incoming);
            scheduleDeferredAppend();
            return;
        }
        appendUniqueNow(incoming);
    }

    private void scheduleDeferredAppend() {
        if (deferredAppendScheduled || root == null) return;
        deferredAppendScheduled = true;
        root.postDelayed(this::flushDeferredAppends, 120L);
    }

    private void flushDeferredAppends() {
        deferredAppendScheduled = false;
        if (deferredAppends.isEmpty()) return;
        if (layoutMode.equals("fullscreen") && pager != null
                && pager.getScrollState() != ViewPager2.SCROLL_STATE_IDLE) {
            scheduleDeferredAppend();
            return;
        }
        ArrayList<RedditPost> batch = new ArrayList<>(deferredAppends);
        deferredAppends.clear();
        appendUniqueNow(batch);
    }

    private void appendUniqueNow(List<RedditPost> incoming) {
        if (screen == Screen.HOME && !showingHiddenLibrary()) {
            enqueueFeedReservoir(incoming);
            drainFeedReservoir();
            return;
        }
        appendUniqueDirect(incoming);
    }

    private void appendUniqueDirect(List<RedditPost> incoming) {
        if (incoming != null) {
            ArrayList<RedditPost> nsfwOnly = new ArrayList<>();
            for (RedditPost candidate : incoming) {
                if (candidate != null && candidate.nsfw) nsfwOnly.add(candidate);
            }
            incoming = nsfwOnly;
        }

        if (showingHiddenLibrary() || incoming == null || incoming.isEmpty()) return;
        boolean favoritesSaved = screen == Screen.FAVORITES && favoritesView.equals("saved");
        boolean dedupeMedia = !favoritesSaved;

        Set<String> ids = new HashSet<>();
        Set<String> mediaKeys = new HashSet<>();
        for (RedditPost post : postAdapter.getPosts()) {
            String key = canonicalPostKey(post);
            if (!key.isEmpty()) ids.add(key);
            if (dedupeMedia) {
                String mediaKey = canonicalMediaKey(post);
                if (!mediaKey.isEmpty()) mediaKeys.add(mediaKey);
            }
        }

        ArrayList<RedditPost> unique = new ArrayList<>();
        for (RedditPost post : incoming) {
            if (post == null || post.id == null || post.id.isEmpty()) continue;
            if (!favoritesSaved
                    && (isReadHiddenForDiscovery(post)
                    || isSavedForUnread(post)
                    || isContentBlocked(post))) continue;

            String key = canonicalPostKey(post);
            if (key.isEmpty() || !ids.add(key)) continue;
            if (dedupeMedia) {
                String mediaKey = canonicalMediaKey(post);
                if (!mediaKey.isEmpty() && !mediaKeys.add(mediaKey)) continue;
            }
            unique.add(post);
        }
        postAdapter.appendPosts(unique);
        gridAdapter.appendPosts(unique);
        if (!unique.isEmpty()) {
            noteFeedContentAvailable();
            hideStatus();
        }
    }

    private void prefetchHistoricalTopAllIfNeeded(int generation) {
        if (topAllArchiveRunning || topAllArchiveDone) return;
        if (generation != feedGeneration || screen != Screen.HOME) return;
        if (!context.equals("subreddit") || subreddit == null || subreddit.isEmpty()) return;
        if (!sort.equals("top") || !topTime.equals("all")) return;

        topAllArchiveRunning = true;
        final String targetSubreddit = subreddit;
        final int targetArchiveGeneration = archivePrefetchGeneration;
        final ArrayList<RedditPost> historical = new ArrayList<>();
        final Set<String> historicalIds = new HashSet<>();

        ArcticShiftClient.crawlSubreddit(targetSubreddit, 4000, new ArcticShiftClient.CrawlCallback() {
            @Override
            public void onBatch(JSONArray items) {
                if (!topAllContextStillValid(generation, targetArchiveGeneration, targetSubreddit)) return;
                for (int i = 0; i < items.length(); i++) {
                    RedditPost post = redditPostFromArcticArchive(items.optJSONObject(i));
                    if (post == null || !matchesMedia(post)) continue;
                    if (post.id == null || post.id.isEmpty()) continue;
                    if (isReadHiddenForDiscovery(post)
                            || isSavedForUnread(post)
                            || isContentBlocked(post)) continue;
                    String key = canonicalPostKey(post);
                    if (!key.isEmpty() && historicalIds.add(key)) historical.add(post);
                }
            }

            @Override
            public void onComplete() {
                if (!topAllContextStillValid(generation, targetArchiveGeneration, targetSubreddit)) return;
                topAllArchiveRunning = false;
                topAllArchiveDone = true;
                mergeHistoricalTopAll(generation, targetArchiveGeneration, targetSubreddit, historical);
            }

            @Override
            public void onError(String error) {
                if (!topAllContextStillValid(generation, targetArchiveGeneration, targetSubreddit)) return;
                topAllArchiveRunning = false;
                topAllArchiveDone = true;
            }
        });
    }

    private boolean topAllContextStillValid(
            int generation, int targetArchiveGeneration, String targetSubreddit) {
        return generation == feedGeneration
                && targetArchiveGeneration == archivePrefetchGeneration
                && screen == Screen.HOME
                && context.equals("subreddit")
                && sort.equals("top")
                && topTime.equals("all")
                && subreddit != null
                && subreddit.equalsIgnoreCase(targetSubreddit);
    }

    private void mergeHistoricalTopAll(
            int generation,
            int targetArchiveGeneration,
            String targetSubreddit,
            ArrayList<RedditPost> historical) {
        if (!topAllContextStillValid(generation, targetArchiveGeneration, targetSubreddit)) return;
        if (layoutMode.equals("fullscreen") && pager.getScrollState() != ViewPager2.SCROLL_STATE_IDLE) {
            root.postDelayed(() -> mergeHistoricalTopAll(
                    generation, targetArchiveGeneration, targetSubreddit, historical), 140L);
            return;
        }

        // v3.9.5: once a feed prefix has been shown to the user, its order is
        // immutable for the lifetime of that active feed. Historical/background
        // discoveries may extend the stream, but they must never be re-sorted into
        // positions the user has already passed. Doing that made newly-arrived posts
        // appear behind or between already-viewed posts when scrolling backward.
        Set<String> ids = new HashSet<>();
        for (RedditPost post : postAdapter.getPosts()) {
            String key = canonicalPostKey(post);
            if (!key.isEmpty()) ids.add(key);
        }

        ArrayList<RedditPost> historicalAdditions = new ArrayList<>();
        for (RedditPost post : historical) {
            String key = canonicalPostKey(post);
            if (!key.isEmpty() && ids.add(key)) historicalAdditions.add(post);
        }

        historicalAdditions.sort((a, b) -> {
            int scoreOrder = Integer.compare(b.score, a.score);
            if (scoreOrder != 0) return scoreOrder;
            return Long.compare(b.createdUtc, a.createdUtc);
        });
        appendUnique(historicalAdditions);
        hideStatus();
        updateChrome();
    }

    private String canonicalPostKey(RedditPost post) {
        if (post == null) return "";
        String id = post.id == null ? "" : post.id.trim().toLowerCase(Locale.US);
        if (id.startsWith("t3_")) id = id.substring(3);
        if (!id.isEmpty()) return "id:" + id;
        String permalink = post.permalink == null ? "" : post.permalink.trim().toLowerCase(Locale.US);
        return permalink.isEmpty() ? "" : "path:" + permalink;
    }

    private String canonicalMediaKey(RedditPost post) {
        if (post == null) return "";
        String value = post.videoUrl != null && !post.videoUrl.isEmpty()
                ? post.videoUrl : post.sourceUrl;
        if ((value == null || value.isEmpty()) && post.imageUrls != null && !post.imageUrls.isEmpty()) {
            value = post.imageUrls.get(0);
        }
        if (value == null) return "";

        String clean = value.trim().toLowerCase(Locale.US);
        int queryAt = clean.indexOf('?');
        if (queryAt >= 0) clean = clean.substring(0, queryAt);
        int hashAt = clean.indexOf('#');
        if (hashAt >= 0) clean = clean.substring(0, hashAt);
        if (clean.startsWith("redgifs:")) return clean;

        try {
            Uri uri = Uri.parse(clean);
            String host = uri.getHost();
            String path = uri.getPath();
            if (host == null || host.isEmpty()) return clean;
            host = host.toLowerCase(Locale.US);
            path = path == null ? "" : path.toLowerCase(Locale.US);

            String[] parts = path.split("/");
            String first = "";
            String last = "";
            for (String part : parts) {
                if (part == null || part.isEmpty()) continue;
                if (first.isEmpty()) first = part;
                last = part;
            }

            if (host.equals("v.redd.it") && !first.isEmpty()) {
                return "vreddit:" + first;
            }
            if ((host.equals("i.redd.it") || host.equals("preview.redd.it")) && !last.isEmpty()) {
                return "reddit-image:" + last;
            }
            if (host.endsWith("redgifs.com") || host.endsWith("redgifsusercontent.com")) {
                if (!last.isEmpty()) {
                    int dot = last.lastIndexOf('.');
                    if (dot > 0) last = last.substring(0, dot);
                    return "redgifs:" + last;
                }
            }
            return host + path;
        } catch (Exception ignored) {
            return clean;
        }
    }

    private StreamReturnAnchor captureStreamReturnAnchor(int clickedPosition) {
        if (!(gridView.getLayoutManager() instanceof GridLayoutManager)) {
            return new StreamReturnAnchor("", clickedPosition, 0);
        }
        GridLayoutManager manager = (GridLayoutManager) gridView.getLayoutManager();
        int first = manager.findFirstVisibleItemPosition();
        if (first < 0) first = clickedPosition;
        View child = manager.findViewByPosition(first);
        int topOffset = child == null ? 0 : child.getTop() - gridView.getPaddingTop();
        RedditPost post = postAdapter.getPost(first);
        return new StreamReturnAnchor(post == null ? "" : post.id, first, topOffset);
    }

    private ArrayList<String> streamPostIds() {
        ArrayList<String> ids = new ArrayList<>();
        for (RedditPost post : postAdapter.getPosts()) {
            ids.add(post == null ? "" : post.id);
        }
        return ids;
    }

    private boolean canReturnToStream() {
        return streamReturnAnchor != null && layoutMode.equals("fullscreen")
                && screen == streamReturnScreen
                && context.equals(streamReturnContext)
                && subreddit.equals(streamReturnSubreddit)
                && query.equals(streamReturnQuery)
                && profileUser.equals(streamReturnProfile);
    }

    private void clearStreamReturnOrigin() {
        streamReturnAnchor = null;
        if (streamReturnButton != null) streamReturnButton.setVisibility(View.GONE);
    }

    private void syncStreamReturnButton() {
        if (streamReturnButton != null) {
            streamReturnButton.setVisibility(
                    canReturnToStream() ? View.VISIBLE : View.GONE);
        }
    }

    private void openFullscreenAt(int position) {
        if (!layoutMode.equals("grid")
                || position < 0 || position >= postAdapter.getItemCount()) return;
        // Fullscreen is a temporary viewer, not a permanent layout preference.
        streamReturnAnchor = captureStreamReturnAnchor(position);
        streamReturnScreen = screen;
        streamReturnContext = context;
        streamReturnSubreddit = subreddit;
        streamReturnQuery = query;
        streamReturnProfile = profileUser;
        layoutMode = "fullscreen";
        fullscreenChromeVisible = true;
        updateChrome();
        applyLayoutVisibility();
        pager.setCurrentItem(position, false);
        postAdapter.setActivePosition(position);
        // ViewPager2 does not dispatch onPageSelected when the target equals
        // its current item. Record that first visible page explicitly.
        markVisiblePostRead(position);
        setFullscreenReadBaseline(position);
        syncStreamReturnButton();
        AppDiagnostics.record("stream-fullscreen-open", "position=" + position);
    }

    private void returnToStream() {
        if (!canReturnToStream()) return;
        StreamReturnAnchor anchor = streamReturnAnchor;
        // This page was viewed even if no ViewPager2 page-change fired.
        markVisiblePostRead(pager.getCurrentItem());
        clearStreamReturnOrigin();
        lastFullscreenPostId = "";
        fullscreenUserGesture = false;
        pendingUserFullscreenPosition = -1;
        layoutMode = "grid";
        prefs.edit().putString("layout", "grid").apply();
        fullscreenChromeVisible = true;
        updateChrome();
        applyLayoutVisibility();
        gridView.post(() -> {
            if (!layoutMode.equals("grid") || gridView == null
                    || !(gridView.getLayoutManager() instanceof GridLayoutManager)) return;
            int position = anchor.findPosition(streamPostIds());
            if (position >= 0) {
                ((GridLayoutManager) gridView.getLayoutManager())
                        .scrollToPositionWithOffset(position, anchor.getTopOffsetPx());
            }
        });
        AppDiagnostics.record("stream-fullscreen-return", "restored original viewport");
    }

    private void applyLayoutVisibility() {
        if (screen == Screen.ACCOUNT) {
            stopStreamReadSampling();
            gridAdapter.releaseAllPlayers();
            pager.setVisibility(View.GONE);
            gridView.setVisibility(View.GONE);
            postAdapter.setActivePosition(-1);
            setFullscreenChrome(true);
            syncEmptyFeedTapTarget();
            return;
        }
        boolean grid = layoutMode.equals("grid");
        if (grid) {
            boolean wasHidden = gridView.getVisibility() != View.VISIBLE;
            pager.setVisibility(View.GONE);
            gridView.setVisibility(View.VISIBLE);
            if (wasHidden) gridAdapter.notifyDataSetChanged();
            postAdapter.setActivePosition(-1);
            startStreamReadSampling();
        } else {
            stopStreamReadSampling();
            gridView.stopScroll();
            gridAdapter.releaseAllPlayers();
            gridView.setVisibility(View.GONE);
            pager.setVisibility(View.VISIBLE);
            postAdapter.setActivePosition(pager.getCurrentItem());
        }
        setFullscreenChrome(grid || fullscreenChromeVisible);
        syncStreamReturnButton();
        syncEmptyFeedTapTarget();
    }

    private void startStreamReadSampling() {
        if (gridView == null || !layoutMode.equals("grid")
                || screen == Screen.ACCOUNT) return;
        if (streamReadSamplingActive) return;
        streamReadSamplingActive = true;
        streamReadTracker.resetContinuity();
        gridView.post(streamReadTicker);
    }

    private void stopStreamReadSampling() {
        streamReadSamplingActive = false;
        if (gridView != null) gridView.removeCallbacks(streamReadTicker);
        streamReadTracker.resetContinuity();
        persistPendingStreamRead();
    }

    private void persistPendingStreamRead() {
        RedditPost post = streamPendingReadPost;
        streamPendingReadPost = null;
        if (post == null || post.saved || savedContainsPostId(post.id)) return;
        if (!hiddenContainsPostId(post.id) && !hiddenContainsMedia(post)) {
            persistViewedPost(post);
            showReadUndoHud(post);
            AppDiagnostics.record("stream-read-committed", "qualified dwell; kind=" + post.mediaKind);
        }
    }

    private void sampleStreamRead() {
        if (!streamReadSamplingActive || gridView == null
                || !layoutMode.equals("grid") || screen == Screen.ACCOUNT
                || screen == Screen.FAVORITES || !gridView.isShown()
                || !hasWindowFocus() || gridView.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) {
            streamReadTracker.resetContinuity();
            return;
        }

        int viewportTop = gridView.getPaddingTop();
        int viewportBottom = gridView.getHeight() - gridView.getPaddingBottom();
        if (viewportBottom <= viewportTop) {
            streamReadTracker.resetContinuity();
            return;
        }
        ArrayList<StreamViewportPolicy.VisibleItem> visible = new ArrayList<>();
        for (int i = 0; i < gridView.getChildCount(); i++) {
            View view = gridView.getChildAt(i);
            RecyclerView.ViewHolder holder = gridView.getChildViewHolder(view);
            if (!(holder instanceof GridPostAdapter.Holder)) continue;
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION) continue;
            visible.add(new StreamViewportPolicy.VisibleItem(position,
                    view.getTop(), view.getBottom(),
                    ((GridPostAdapter.Holder) holder).isMediaRendered()));
        }
        int position = StreamViewportPolicy.selectActivePosition(
                visible, viewportTop, viewportBottom);
        RedditPost post = position < 0 ? null : postAdapter.getPost(position);

        // Do not remove rows from the active Stream; only persist a previously
        // qualified post as attention moves on to a different visible post.
        if (streamPendingReadPost != null
                && (post == null || !streamPendingReadPost.id.equals(post.id))) {
            persistPendingStreamRead();
        }
        if (post == null || post.id == null || post.id.isEmpty()
                || post.saved || savedContainsPostId(post.id)
                || hiddenContainsPostId(post.id) || hiddenContainsMedia(post)) {
            streamReadTracker.resetContinuity();
            return;
        }
        for (StreamViewportPolicy.VisibleItem item : visible) {
            if (item.position != position) continue;
            int itemHeight = item.bottom - item.top;
            int visiblePx = Math.max(0, Math.min(item.bottom, viewportBottom)
                    - Math.max(item.top, viewportTop));
            String newRead = streamReadTracker.sample(
                    post.id, visiblePx, itemHeight, viewportBottom - viewportTop,
                    item.rendered, true, SystemClock.elapsedRealtime());
            if (newRead != null) {
                catalogSessionRead(post);
                streamPendingReadPost = post;
                AppDiagnostics.record("stream-read-qualified",
                        "dwellMs=1000 kind=" + post.mediaKind);
            }
            break;
        }
    }

    private void syncEmptyFeedTapTarget() {
        if (emptyFeedTapTarget == null || postAdapter == null) return;
        boolean emptyFullscreen = screen != Screen.ACCOUNT
                && layoutMode.equals("fullscreen")
                && postAdapter.getItemCount() == 0;
        emptyFeedTapTarget.setVisibility(emptyFullscreen ? View.VISIBLE : View.GONE);
    }

    private void loadSearchInternal() {
        if (tryHistoricalDirectSearch()) return;
        if (query.isEmpty()) return;
        screen = Screen.SEARCH;
        accountView.setVisibility(View.GONE);
        applyLayoutVisibility();
        replacePosts(new ArrayList<>());
        pager.setCurrentItem(0, false);

        final int generation = ++searchGeneration;
        activeSearchTerms = SearchTerms.parse(query);
        searchProviderFailures = 0;
        searchLayerResults.clear();
        searchLayerMediaKeys.clear();
        searchPendingSources = 0;
        searchPendingMergeBatches = 0;
        searchLiveSourceError = "";
        searchSortRevision.incrementAndGet();
        if (!searchScope.equals("subscribed")) searchJoinedSnapshot.clear();
        loading = true;
        searchLoading = true;
        setStatus("Searching " + searchScopeDescription() + " for “" + query + "”…", true);
        updateChrome();

        if (searchScope.equals("collector")) {
            ArrayList<RedditPost> matches = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (RedditPost post : searchCollectorSnapshot) {
                if (post == null || post.id == null || post.id.isEmpty()) continue;
                if (!matchesMedia(post) || !matchesLocalSearch(post, query)) continue;
                if (!localWithinTopTime(post)) continue;
                if (ids.add(post.id)) matches.add(post);
            }
            sortLocalSearchAsync(generation, matches,
                    sorted -> finishLocalSearchCollection(generation, sorted));
            return;
        }

        if (searchScope.equals("favorites")) {
            if (username.isEmpty()) {
                loading = false;
                searchLoading = false;
                setStatus("Sign in to search Favorites.", false);
                return;
            }
            fetchFavoritesSearchPage(
                    generation, "", new ArrayList<>(), new HashSet<>(), new HashSet<>(), 0, 0);
            return;
        }

        if (searchScope.equals("category")
                || searchScope.equals("subreddit")
                || searchScope.equals("subscribed")
                || searchScope.equals("global")) {
            startEqualSearchLayers(generation, false);
            return;
        }

        searchLoading = false;
        loading = false;
        setStatus("Unsupported search scope.", false);
    }

    private boolean searchStillValid(int generation) {
        return generation == searchGeneration && screen == Screen.SEARCH;
    }

    private void startEqualSearchLayers(int generation, boolean refreshedJoined) {
        if (!searchStillValid(generation)) return;

        LinkedHashSet<String> allowed = new LinkedHashSet<>();
        if (searchScope.equals("subscribed")) {
            allowed.addAll(joinedSubredditSnapshot());
            if (allowed.isEmpty()) {
                if (!refreshedJoined && !username.isEmpty()) {
                    setStatus("Refreshing joined filter…", true);
                    loadSubscriptions(() -> {
                        if (!searchStillValid(generation)) return;
                        startEqualSearchLayers(generation, true);
                    });
                    return;
                }
                loading = false;
                searchLoading = false;
                setStatus("No joined communities are available for this filter.", false);
                return;
            }
            searchJoinedSnapshot.clear();
            searchJoinedSnapshot.addAll(allowed);
        } else if (searchScope.equals("subreddit")) {
            String target = cleanSubredditName(searchSubreddit).toLowerCase(Locale.US);
            if (target.isEmpty()) {
                loading = false;
                searchLoading = false;
                setStatus("Choose a community for this filter.", false);
                return;
            }
            allowed.add(target);
        } else if (searchScope.equals("category")) {
            for (String value : searchCategoryCommunities) {
                String target = cleanSubredditName(value).toLowerCase(Locale.US);
                if (!target.isEmpty()) allowed.add(target);
            }
            if (allowed.isEmpty()) {
                loading = false;
                searchLoading = false;
                setStatus("This category has no communities to search.", false);
                return;
            }
        }

        // An in-memory collection, local cache, live Reddit, PullPush, and
        // Arctic Shift are independent candidate sources. No one provider may
        // make the entire search look empty or prematurely complete.
        ArrayList<String> redditGroups = new ArrayList<>(allowed);
        if (redditGroups.isEmpty()) redditGroups.add("__global__");
        searchPendingSources = (feedCacheStore == null ? 0 : 1)
                + (allowed.isEmpty() ? 1 : allowed.size())
                + 1 // Native Reddit
                + 1 // Arctic Shift
                + 1; // Infini (infini.wtf)
        AppDiagnostics.record("search-start",
                "scope=" + searchScope + " providers=" + searchPendingSources);

        mergeSearchLayerResults(generation, new ArrayList<>(searchCollectorSnapshot));

        if (feedCacheStore != null) {
            FeedCacheStore.LoadCallback cacheCallback = cached -> {
                if (!searchStillValid(generation)) return;
                AppDiagnostics.record("search-cache-result",
                        "candidates=" + (cached == null ? 0 : cached.size()));
                mergeSearchLayerResults(generation, cached);
                finishEqualSearchSource(generation);
            };
            if (allowed.isEmpty()) {
                feedCacheStore.searchAllAsync(query, 1000, cacheCallback);
            } else {
                feedCacheStore.searchSubredditsAsync(allowed, query, 1000, cacheCallback);
            }
        }

        // Restore Reddit's own search.json endpoint, previously left unreachable
        // by the equal-layer search rewrite. Keep paging bounded as before.
        if (SearchProviderCooldown.allowed("reddit-search")) {
            fetchRemoteSearchGroup(
                    generation, redditGroups, 0, "", new ArrayList<>(),
                    new HashSet<>(), new HashSet<>(), 0, 0);
        } else {
            AppDiagnostics.record("search-source-paused", "reddit HTTP="
                    + SearchProviderCooldown.lastStatus("reddit-search"));
            searchProviderFailures++;
            finishEqualSearchSource(generation);
        }

        // Independent archive fallback, useful when live Reddit rejects a
        // request; Arctic Shift requires a subreddit/author scope (global
        // bare queries return HTTP 400).
        if (!allowed.isEmpty() && SearchProviderCooldown.allowed("arctic-search")) {
        ArcticShiftClient.searchPosts(SearchTerms.seed(query), 200, new ArcticShiftClient.CrawlCallback() {
            @Override public void onBatch(JSONArray items) {
                if (!searchStillValid(generation)) return;
                ArrayList<RedditPost> posts = archivePostsFromArray(items);
                mergeSearchLayerResults(generation, posts);
            }
            @Override public void onComplete() {
                if (!searchStillValid(generation)) return;
                SearchProviderCooldown.success("arctic-search");
                finishEqualSearchSource(generation);
            }
            @Override public void onError(String error) {
                if (!searchStillValid(generation)) return;
                SearchProviderCooldown.failure("arctic-search", error);
                searchProviderFailures++;
                AppDiagnostics.record("search-arctic-error", error);
                finishEqualSearchSource(generation);
            }
        });
        } else {
            AppDiagnostics.record("search-source-paused", "arctic HTTP="
                    + SearchProviderCooldown.lastStatus("arctic-search"));
            searchProviderFailures++;
            finishEqualSearchSource(generation);
        }

        // Direct infini.wtf turbo-stream search layer (runs alongside Reddit & archives).
        if (SearchProviderCooldown.allowed("infini-search")) {
            String infiniQuery = searchScope.equals("subreddit") && !searchSubreddit.isEmpty()
                    ? ("r/" + cleanSubredditName(searchSubreddit) + " " + query)
                    : query;
            InfiniClient.searchPosts(infiniQuery, media, 3, new InfiniClient.SearchCallback() {
                @Override public void onBatch(List<RedditPost> posts) {
                    if (!searchStillValid(generation)) return;
                    mergeSearchLayerResults(generation, posts);
                }
                @Override public void onComplete() {
                    if (!searchStillValid(generation)) return;
                    SearchProviderCooldown.success("infini-search");
                    finishEqualSearchSource(generation);
                }
                @Override public void onError(String error) {
                    if (!searchStillValid(generation)) return;
                    SearchProviderCooldown.failure("infini-search", error);
                    searchProviderFailures++;
                    AppDiagnostics.record("search-infini-error", error);
                    finishEqualSearchSource(generation);
                }
            });
        } else {
            AppDiagnostics.record("search-source-paused", "infini HTTP="
                    + SearchProviderCooldown.lastStatus("infini-search"));
            searchProviderFailures++;
            finishEqualSearchSource(generation);
        }

        if (!SearchProviderCooldown.allowed("pullpush")) {
            AppDiagnostics.record("search-source-paused", "pullpush HTTP="
                    + SearchProviderCooldown.lastStatus("pullpush"));
            searchProviderFailures++;
            int skipped = Math.max(1, allowed.size());
            for (int i = 0; i < skipped; i++) finishEqualSearchSource(generation);
        } else if (allowed.isEmpty()) {
            PullPushClient.searchSubmissions(SearchTerms.seed(query), 100, new PullPushClient.Callback() {
                @Override public void onComplete(JSONArray items) {
                    if (!searchStillValid(generation)) return;
                    SearchProviderCooldown.success("pullpush");
                    mergeSearchLayerResults(generation, postsFromPullPush(items));
                    finishEqualSearchSource(generation);
                }
                @Override public void onError(String error) {
                    if (!searchStillValid(generation)) return;
                    SearchProviderCooldown.failure("pullpush", error);
                    searchProviderFailures++;
                    AppDiagnostics.record("search-pullpush-error", error);
                    finishEqualSearchSource(generation);
                }
            });
        } else {
            for (String target : allowed) {
                PullPushClient.searchSubreddit(target, SearchTerms.seed(query), 100, new PullPushClient.Callback() {
                    @Override public void onComplete(JSONArray items) {
                        if (!searchStillValid(generation)) return;
                        SearchProviderCooldown.success("pullpush");
                        mergeSearchLayerResults(generation, postsFromPullPush(items));
                        finishEqualSearchSource(generation);
                    }
                    @Override public void onError(String error) {
                        if (!searchStillValid(generation)) return;
                        SearchProviderCooldown.failure("pullpush", error);
                        searchProviderFailures++;
                        AppDiagnostics.record("search-pullpush-error", error);
                        finishEqualSearchSource(generation);
                    }
                });
            }
        }

        // Discovery lead-ins are separate sources; do not leave them unreachable
        // when the Reddit endpoint fails or returns an empty page.
        startHiddenSearchLeadIns(generation);
        startCategoryMetadataLeadIns(generation);
        startSubredditNameLeadIns(generation);
        updateEqualSearchStatus(generation);
    }

    private void finishEqualSearchSource(int generation) {
        if (!searchStillValid(generation)) return;
        if (searchPendingSources > 0) searchPendingSources--;
        updateEqualSearchStatus(generation);
    }

    private void updateEqualSearchStatus(int generation) {
        if (!searchStillValid(generation)) return;
        if (postAdapter.getItemCount() > 0) {
            hideStatus();
            return;
        }
        if (searchPendingSources > 0 || searchPendingMergeBatches > 0) {
            return; // Still searching/matching. Do not announce a false zero.
        }
        loading = false;
        searchLoading = false;
        if (!searchLayerResults.isEmpty()) {
            setStatus("Ranking matching posts…", true);
        } else if (searchProviderFailures > 0) {
            setStatus("No cached matches; " + searchProviderFailures
                    + " provider request(s) unavailable. Try after providers recover.", false);
        } else if (!searchLiveSourceError.isEmpty()) {
            setStatus("No matching media yet; live Reddit: "
                    + searchLiveSourceError + ".", false);
        } else {
            setStatus("No matching media found for “" + query + "” in "
                    + searchScopeDescription() + ".", false);
        }
    }

    private ArrayList<RedditPost> postsFromPullPush(JSONArray items) {
        ArrayList<RedditPost> posts = new ArrayList<>();
        if (items == null) return posts;
        for (int i = 0; i < items.length(); i++) {
            RedditPost post = redditPostFromArcticArchive(items.optJSONObject(i));
            if (post == null) continue;
            post.sourceOrigin = "pullpush";
            posts.add(post);
        }
        return posts;
    }



    private boolean searchLayerCandidateAccepted(RedditPost post) {
        if (post == null || post.id == null || post.id.isEmpty()) return false;
        if (!postAllowedBySearchScope(post)) return false;
        if (!matchesMedia(post)) return false;
        if (!matchesLocalSearch(post, query)) return false;
        if (!localWithinTopTime(post)) return false;

        // Saved-library and collector searches keep their own semantics.
        if (!searchScope.equals("favorites") && !searchScope.equals("collector")) {
            if (isReadHiddenForDiscovery(post)
                    || isSavedForUnread(post)
                    || isContentBlocked(post)) return false;
        }
        return true;
    }

    private void mergeSearchLayerResults(int generation, List<RedditPost> candidates) {
        if (!searchStillValid(generation) || candidates == null || candidates.isEmpty()) return;
        // Source callbacks arrive on the main Handler. Yield while checking costly
        // fuzzy matches rather than processing 1,000 cached posts in one callback.
        searchPendingMergeBatches++;
        mergeSearchLayerBatch(generation, new ArrayList<>(candidates), 0, 0);
    }

    private void mergeSearchLayerBatch(
            int generation, List<RedditPost> candidates, int start, int acceptedCount) {
        if (!searchStillValid(generation)) return;
        final int end = Math.min(candidates.size(), start + 12);
        int accepted = acceptedCount;
        for (int i = start; i < end; i++) {
            RedditPost post = candidates.get(i);
            if (!searchLayerCandidateAccepted(post)) continue;

            String key = canonicalPostKey(post);
            if (key.isEmpty() || searchLayerResults.containsKey(key)) continue;

            String mediaKey = canonicalMediaKey(post);
            if (!mediaKey.isEmpty() && searchLayerMediaKeys.contains(mediaKey)) continue;

            searchLayerResults.put(key, post);
            accepted++;
            if (!mediaKey.isEmpty()) searchLayerMediaKeys.add(mediaKey);
        }
        if (end < candidates.size()) {
            final int nextAccepted = accepted;
            if (root != null) {
                root.post(() -> mergeSearchLayerBatch(
                        generation, candidates, end, nextAccepted));
            }
            return;
        }

        // Duplicate/filtered batches must not rebuild the pager or video players.
        if (searchPendingMergeBatches > 0) searchPendingMergeBatches--;
        if (accepted > 0) {
            AppDiagnostics.record("search-accepted", "batch=" + accepted
                    + " total=" + searchLayerResults.size());
            ArrayList<RedditPost> snapshot = new ArrayList<>(searchLayerResults.values());
            sortLocalSearchAsync(generation, snapshot,
                    sorted -> applySortedSearchLayerResults(generation, sorted));
        }
        updateEqualSearchStatus(generation);
    }

    private void applySortedSearchLayerResults(
            int generation, ArrayList<RedditPost> merged) {
        if (!searchStillValid(generation)) return;

        // Keep fresh infini.wtf search results ahead of stale local-cache rows.
        ArrayList<RedditPost> infiniFirst = new ArrayList<>(merged.size());
        ArrayList<RedditPost> others = new ArrayList<>(merged.size());
        for (RedditPost p : merged) {
            if (p != null && "infini".equals(p.sourceOrigin)) infiniFirst.add(p);
            else if (p != null) others.add(p);
        }
        if ("random".equals(sort)) {
            Collections.shuffle(infiniFirst);
            Collections.shuffle(others);
        }
        infiniFirst.addAll(others);
        merged = infiniFirst;

        // Preserve posts the user has already scrolled through (0..currentIndex)
        // in their exact order so newly merged batches never insert unseen posts
        // above the current item (preventing backward swipes from introducing new posts).
        int currentIndex = pager != null ? pager.getCurrentItem() : 0;
        List<RedditPost> existing = postAdapter.getPosts();
        int targetIndex = 0;
        if (!existing.isEmpty() && currentIndex >= 0 && currentIndex < existing.size()) {
            ArrayList<RedditPost> pinned = new ArrayList<>(currentIndex + 1);
            HashSet<String> pinnedKeys = new HashSet<>();
            for (int i = 0; i <= currentIndex; i++) {
                RedditPost seen = existing.get(i);
                if (seen == null) continue;
                String key = canonicalPostKey(seen);
                if (!key.isEmpty() && pinnedKeys.add(key)) pinned.add(seen);
            }
            targetIndex = Math.max(0, pinned.size() - 1);
            ArrayList<RedditPost> ordered = new ArrayList<>(merged.size());
            ordered.addAll(pinned);
            for (RedditPost p : merged) {
                if (p == null) continue;
                String key = canonicalPostKey(p);
                if (key.isEmpty() || pinnedKeys.add(key)) ordered.add(p);
            }
            merged = ordered;
        }

        postAdapter.setHiddenMode(false);
        postAdapter.setPosts(merged);
        gridAdapter.setPosts(merged);

        if (!merged.isEmpty()) {
            int clamped = Math.max(0, Math.min(targetIndex, merged.size() - 1));
            pager.setCurrentItem(clamped, false);
            postAdapter.setActivePosition(clamped);
        }

        hideStatus();
        searchLoading = false;
        updateChrome();
    }

    private Set<String> joinedSubredditSnapshot() {
        if (!joinedSnapshotDirty) return joinedSnapshotCache;
        LinkedHashSet<String> joined = new LinkedHashSet<>();
        for (String name : subscriptionNames) {
            String clean = cleanSubredditName(name);
            if (!clean.isEmpty()) joined.add(clean.toLowerCase(Locale.US));
        }
        for (Subscription sub : subscriptions) {
            if (sub == null) continue;
            String clean = cleanSubredditName(sub.name);
            if (!clean.isEmpty()) joined.add(clean.toLowerCase(Locale.US));
        }
        joinedSnapshotCache = Collections.unmodifiableSet(joined);
        joinedSnapshotDirty = false;
        return joinedSnapshotCache;
    }

    private boolean postAllowedBySearchScope(RedditPost post) {
        if (post == null) return false;
        if (screen != Screen.SEARCH) return true;

        String community = cleanSubredditName(post.subreddit).toLowerCase(Locale.US);

        if (searchScope.equals("subscribed")) {
            Set<String> joined = !searchJoinedSnapshot.isEmpty()
                    ? searchJoinedSnapshot
                    : joinedSubredditSnapshot();
            return !joined.isEmpty()
                    && !community.isEmpty()
                    && joined.contains(community);
        }

        if (searchScope.equals("subreddit")) {
            String target = cleanSubredditName(searchSubreddit).toLowerCase(Locale.US);
            return !target.isEmpty() && target.equals(community);
        }

        if (searchScope.equals("category")) {
            if (searchCategoryCommunities.isEmpty()) return false;
            for (String value : searchCategoryCommunities) {
                String target = cleanSubredditName(value).toLowerCase(Locale.US);
                if (!target.isEmpty() && target.equals(community)) return true;
            }
            return false;
        }

        return true;
    }

    private ArrayList<String> subscriptionSearchGroups() {
        ArrayList<String> names = new ArrayList<>(joinedSubredditSnapshot());
        names.sort(String.CASE_INSENSITIVE_ORDER);

        // Search each joined community independently. Reddit's combined
        // /r/a+b/search route is unreliable and one bad community used to make
        // the entire Joined search look broken.
        return names;
    }

    private void startSubscribedSearch(int generation, boolean refreshedOnce) {
        if (!searchStillValid(generation) || !searchScope.equals("subscribed")) return;
        startEqualSearchLayers(generation, refreshedOnce);
        return;
        /*

        if (username.isEmpty()) {
            loading = false;
            searchLoading = false;
            setStatus("Sign in to search joined subreddits.", false);
            return;
        }

        Set<String> joined = joinedSubredditSnapshot();
        ArrayList<String> groups = new ArrayList<>();
        if (!joined.isEmpty()) {
            searchJoinedSnapshot.clear();
            searchJoinedSnapshot.addAll(joined);
            groups.addAll(subscriptionSearchGroups());
            setStatus("Searching " + joined.size() + " joined subreddits for “"
                    + query + "”…", true);

            startJoinedPullPushSearch(generation, joined);

            if (feedCacheStore != null) {
                feedCacheStore.searchSubredditsAsync(
                        joined, query, 250, cached -> {
                            if (!searchStillValid(generation)
                                    || !searchScope.equals("subscribed")) return;

                            if (cached != null && !cached.isEmpty()) {
                                mergeSearchLayerResults(generation, cached);
                            }

                            fetchRemoteSearchGroup(
                                    generation, groups, 0, "", new ArrayList<>(),
                                    new HashSet<>(), new HashSet<>(), 0, 0);
                        });
            } else {
                fetchRemoteSearchGroup(
                        generation, groups, 0, "", new ArrayList<>(),
                        new HashSet<>(), new HashSet<>(), 0, 0);
            }
            return;
        }

        if (refreshedOnce) {
            loading = false;
            searchLoading = false;
            setStatus("No joined subreddits are available to search.", false);
            return;
        }

        setStatus("Refreshing joined subreddits…", true);
        loadSubscriptions(() -> {
            if (!searchStillValid(generation) || !searchScope.equals("subscribed")) return;
            startSubscribedSearch(generation, true);
        });
        */
    }

    private void startJoinedPullPushSearch(
            int generation,
            Set<String> joined) {
        if (!searchStillValid(generation)
                || !searchScope.equals("subscribed")
                || joined == null
                || joined.isEmpty()
                || query == null
                || query.trim().isEmpty()) return;

        ArrayList<String> communities = new ArrayList<>(joined);
        communities.sort(String.CASE_INSENSITIVE_ORDER);
        searchJoinedPullPushNext(generation, communities, 0);
    }

    private void searchJoinedPullPushNext(
            int generation,
            ArrayList<String> communities,
            int index) {
        if (!searchStillValid(generation)
                || !searchScope.equals("subscribed")
                || communities == null
                || index >= communities.size()) return;

        final String target = communities.get(index);
        PullPushClient.searchSubreddit(target, query, 100, new PullPushClient.Callback() {
            @Override
            public void onComplete(JSONArray items) {
                if (!searchStillValid(generation)
                        || !searchScope.equals("subscribed")) return;

                ArrayList<RedditPost> additions = new ArrayList<>();
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        RedditPost post = redditPostFromArcticArchive(items.optJSONObject(i));
                        if (post == null) continue;
                        post.sourceOrigin = "pullpush";
                        additions.add(post);
                    }
                }
                mergeSearchLayerResults(generation, additions);

                if (root != null) {
                    root.postDelayed(() -> searchJoinedPullPushNext(
                            generation, communities, index + 1), 90L);
                }
            }

            @Override
            public void onError(String error) {
                if (!searchStillValid(generation)) return;
                if (root != null) {
                    root.postDelayed(() -> searchJoinedPullPushNext(
                            generation, communities, index + 1), 90L);
                }
            }
        });
    }

    private void fetchRemoteSearchGroup(
            int generation,
            ArrayList<String> groups,
            int groupIndex,
            String cursor,
            ArrayList<RedditPost> collected,
            Set<String> seenPostIds,
            Set<String> seenCursors,
            int page,
            int rawFetched) {
        if (!searchStillValid(generation)) return;
        if (groupIndex >= groups.size()
                || (searchScope.equals("subscribed") && collected.size() >= 250)) {
            finishSearchCollection(generation, collected);
            return;
        }
        if (!cursor.isEmpty() && !seenCursors.add(cursor)) {
            fetchRemoteSearchGroup(
                    generation, groups, groupIndex + 1, "", collected,
                    seenPostIds, new HashSet<>(), 0, 0);
            return;
        }

        String group = groups.get(groupIndex);
        String path = remoteSearchPath(group, cursor, rawFetched);
        engine.get(path, result -> {
            if (!searchStillValid(generation)) return;
            if (!result.ok) {
                SearchProviderCooldown.failure("reddit-search", result.status);
                searchProviderFailures++;
                // A failed group should not poison successful groups. Global and
                // single-subreddit searches still expose the useful Reddit error
                // when nothing at all has been returned.
                if (groupIndex + 1 < groups.size()) {
                    final int nextGroup = groupIndex + 1;
                    root.postDelayed(() -> fetchRemoteSearchGroup(
                            generation, groups, nextGroup, "", collected,
                            seenPostIds, new HashSet<>(), 0, 0), 220L);
                    return;
                }
                if (!collected.isEmpty()) {
                    finishSearchCollection(generation, collected);
                } else {
                    searchLiveSourceError = friendlyError(result);
                    AppDiagnostics.record("search-reddit-error", searchLiveSourceError);
                    finishSearchCollection(generation, collected);
                }
                return;
            }

            SearchProviderCooldown.success("reddit-search");
            JSONObject rootJson = result.jsonObject();
            JSONObject data = rootJson != null ? rootJson.optJSONObject("data") : null;
            JSONArray children = data != null ? data.optJSONArray("children") : null;
            int pageRawCount = children != null ? children.length() : 0;
            int before = collected.size();
            if (children != null) {
                for (int i = 0; i < children.length(); i++) {
                    RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
                    if (!searchLayerCandidateAccepted(post)) continue;
                    if (!seenPostIds.add(post.id)) continue;
                    collected.add(post);
                }
            }

            // First useful page becomes visible now rather than after the entire
            // multi-page/multi-group search finishes.
            if (collected.size() > before) {
                mergeSearchLayerResults(
                        generation,
                        new ArrayList<>(collected.subList(before, collected.size())));
            }

            String next = data != null ? data.optString("after", "") : "";
            int nextRawFetched = rawFetched + pageRawCount;
            boolean deepSingleSource = searchScope.equals("global")
                    || searchScope.equals("subreddit");
            int maxPages = searchScope.equals("subscribed") ? 1
                    : deepSingleSource ? 4 : 1;
            boolean canContinue = !next.isEmpty()
                    && !seenCursors.contains(next)
                    && page + 1 < maxPages;

            if (canContinue) {
                root.postDelayed(() -> fetchRemoteSearchGroup(
                        generation, groups, groupIndex, next, collected,
                        seenPostIds, seenCursors, page + 1, nextRawFetched), 180L);
                return;
            }

            if (groupIndex + 1 < groups.size()) {
                final int nextGroup = groupIndex + 1;
                if (searchScope.equals("subscribed")) {
                    setStatus("Searching joined · r/" + groups.get(nextGroup)
                            + " · " + (nextGroup + 1) + "/" + groups.size() + "…", true);
                } else {
                    setStatus("Searching " + searchScopeDescription() + " · "
                            + (nextGroup + 1) + "/" + groups.size() + "…", true);
                }
                root.postDelayed(() -> fetchRemoteSearchGroup(
                        generation, groups, nextGroup, "", collected,
                        seenPostIds, new HashSet<>(), 0, 0), 220L);
                return;
            }

            finishSearchCollection(generation, collected);
        });
    }

    private String remoteSearchPath(String group, String cursor, int rawFetched) {
        String searchSort = (sort.equals("random") || sort.equals("oldest")) ? "new"
                : sort.equals("best") ? "relevance"
                : sort.equals("rising") ? "new" : sort;
        boolean global = group.equals("__global__");
        String base = global ? "/search.json" : "/r/" + group + "/search.json";
        String path = base + "?q=" + enc(query)
                + "&type=link&limit=100&raw_json=1&show=all&sort=" + enc(searchSort)
                + "&restrict_sr=" + (global ? "off" : "on");
        if (sort.equals("top")) path += "&t=" + enc(topTime);
        if (!cursor.isEmpty()) path += "&after=" + enc(cursor);
        if (rawFetched > 0) path += "&count=" + rawFetched;
        return path;
    }

    private void finishSearchCollection(int generation, ArrayList<RedditPost> collected) {
        if (!searchStillValid(generation)) return;
        // Each page was merged as it arrived; don't resubmit the whole collection
        // or overwrite later cache/archive successes with a premature "no results".
        finishEqualSearchSource(generation);
    }

    private void fetchFavoritesSearchPage(
            int generation,
            String cursor,
            ArrayList<RedditPost> collected,
            Set<String> seenPostIds,
            Set<String> seenCursors,
            int page,
            int rawFetched) {
        if (!searchStillValid(generation)) return;
        if (!cursor.isEmpty() && !seenCursors.add(cursor)) {
            sortLocalSearchAsync(generation, collected,
                    sorted -> finishLocalSearchCollection(generation, sorted));
            return;
        }

        String path = "/user/" + enc(username)
                + "/saved.json?limit=100&raw_json=1&show=all";
        if (!cursor.isEmpty()) path += "&after=" + enc(cursor);
        if (rawFetched > 0) path += "&count=" + rawFetched;
        engine.get(path, result -> {
            if (!searchStillValid(generation)) return;
            if (!result.ok) {
                loading = false;
                searchLoading = false;
                setStatus("Favorites search failed: " + friendlyError(result), false);
                return;
            }

            JSONObject rootJson = result.jsonObject();
            JSONObject data = rootJson != null ? rootJson.optJSONObject("data") : null;
            JSONArray children = data != null ? data.optJSONArray("children") : null;
            int pageRawCount = children != null ? children.length() : 0;
            if (children != null) {
                for (int i = 0; i < children.length(); i++) {
                    RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
                    if (post == null || !matchesMedia(post)) continue;
                    if (post.id == null || post.id.isEmpty()) continue;
                    if (!seenPostIds.add(post.id)) continue;
                    if (!matchesLocalSearch(post, query)) continue;
                    if (!localWithinTopTime(post)) continue;
                    collected.add(post);
                }
            }

            String next = data != null ? data.optString("after", "") : "";
            int nextRawFetched = rawFetched + pageRawCount;
            boolean canContinue = !next.isEmpty()
                    && !seenCursors.contains(next)
                    && page < 49;
            if (canContinue) {
                fetchFavoritesSearchPage(
                        generation, next, collected, seenPostIds, seenCursors,
                        page + 1, nextRawFetched);
                return;
            }
            sortLocalSearchAsync(generation, collected,
                    sorted -> finishLocalSearchCollection(generation, sorted));
        });
    }

private boolean matchesLocalSearch(RedditPost post, String value) {
        if (post == null || !post.nsfw) return false;
        SearchTerms parsed = value != null && value.equals(query)
                ? activeSearchTerms : SearchTerms.parse(value);
        if (parsed.commaMode) return parsed.matches(
                post.title, post.subreddit, post.author, post.searchMetadata,
                post.permalink, post.sourceUrl);
        String normalized = FuzzySearch.normalize(value);
        if (normalized.isEmpty()) return true;
        return fuzzyPostSearchScore(post, value) >= FuzzySearch.thresholdFor(normalized.length());
    }



    private String normalizeLocalSearch(String value) {
        if (value == null) return "";
        return value.toLowerCase(Locale.US)
                .replaceAll("(^|\\s)[ru]/", "$1")
                .replaceAll("[^a-z0-9_]+", " ")
                .trim();
    }
    private int localSearchRelevance(RedditPost post) {
    return fuzzyPostSearchScore(post, query);
}



    private double localHotScore(RedditPost post) {
        long now = System.currentTimeMillis() / 1000L;
        long age = Math.max(1L, now - Math.max(0L, post.createdUtc));
        double hours = age / 3600.0;
        return (Math.max(0, post.score) + 1.0) / Math.pow(hours + 2.0, 0.82);
    }

    private boolean localWithinTopTime(RedditPost post) {
        if (!sort.equals("top") || topTime.equals("all")) return true;
        long seconds;
        if (topTime.equals("hour")) seconds = 3600L;
        else if (topTime.equals("day")) seconds = 86400L;
        else if (topTime.equals("week")) seconds = 604800L;
        else if (topTime.equals("month")) seconds = 2678400L;
        else if (topTime.equals("year")) seconds = 31536000L;
        else return true;
        long now = System.currentTimeMillis() / 1000L;
        return post.createdUtc > 0L && now - post.createdUtc <= seconds;
    }

    // Snapshot query/sort on UI, rank each post ONCE on a background executor,
    // then deliver only the most recent search generation to the Android UI.
    private void sortLocalSearchAsync(
            int generation, ArrayList<RedditPost> items,
            java.util.function.Consumer<ArrayList<RedditPost>> onSorted) {
        final int revision = searchSortRevision.incrementAndGet();
        final String requestedSort = sort;
        final String requestedQuery = query;
        SEARCH_SORT_EXECUTOR.execute(() -> {
            if (revision != searchSortRevision.get()) return;
            if (requestedSort.equals("random")) {
                Collections.shuffle(items);
            } else if (requestedSort.equals("new")) {
                items.sort((a, b) -> Long.compare(b.createdUtc, a.createdUtc));
            } else if (requestedSort.equals("oldest")) {
                items.sort((a, b) -> Long.compare(a.createdUtc, b.createdUtc));
            } else if (requestedSort.equals("top")) {
                items.sort((a, b) -> Integer.compare(b.score, a.score));
            } else if (requestedSort.equals("hot")) {
                items.sort((a, b) -> Double.compare(localHotScore(b), localHotScore(a)));
            } else {
                // TimSort may compare the same post dozens of times. A full
                // Damerau-Levenshtein distance and regex normalization on each
                // comparison caused the November 13 input-dispatch ANR.
                java.util.IdentityHashMap<RedditPost, Integer> relevance =
                        new java.util.IdentityHashMap<>();
                for (int i = 0; i < items.size(); i++) {
                    if ((i & 7) == 0 && revision != searchSortRevision.get()) return;
                    RedditPost post = items.get(i);
                    relevance.put(post, fuzzyPostSearchScore(post, requestedQuery));
                }
                if (revision != searchSortRevision.get()) return;
                items.sort((a, b) -> {
                    int compare = Integer.compare(
                            relevance.getOrDefault(b, 0), relevance.getOrDefault(a, 0));
                    return compare != 0 ? compare : Integer.compare(b.score, a.score);
                });
            }
            if (revision != searchSortRevision.get()) return;
            runOnUiThread(() -> {
                if (revision != searchSortRevision.get()
                        || !searchStillValid(generation)
                        || !sort.equals(requestedSort)
                        || !query.equals(requestedQuery)) return;
                onSorted.accept(items);
            });
        });
    }

    private void finishLocalSearchCollection(int generation, ArrayList<RedditPost> collected) {
        if (!searchStillValid(generation)) return;
        loading = false;
        searchLoading = false;
        lastFullscreenPostId = "";
        mediaReadyPostIds.clear();
        mediaFailedPostIds.clear();
        postAdapter.setHiddenMode(false);
        postAdapter.setPosts(collected);
        gridAdapter.setPosts(collected);
        finishSearchUi(collected.size());
    }

    private void finishSearchUi(int count) {
        if (count <= 0) {
            setStatus("No matching media found for “" + query + "” in "
                    + searchScopeDescription() + ".", false);
        } else {
            hideStatus();
        }
        updateChrome();
        restorePendingPosition();
    }

    private String categoryLabelsForSubreddit(String subredditName) {
        String clean = cleanSubredditName(subredditName);
        if (clean.isEmpty()) return "";
        StringBuilder labels = new StringBuilder();
        HashSet<String> seen = new HashSet<>();
        for (String[] row : CURATED_CATEGORY_ROWS) {
            boolean contains = false;
            for (String community : row[3].split(",")) {
                if (clean.equalsIgnoreCase(cleanSubredditName(community))) {
                    contains = true;
                    break;
                }
            }
            if (!contains) continue;
            for (int i = 0; i < 3; i++) {
                String label = row[i];
                String key = label.toLowerCase(Locale.US);
                if (seen.add(key)) {
                    if (labels.length() > 0) labels.append(' ');
                    labels.append(label);
                }
            }
        }
        return labels.toString();
    }

    private Set<String> hiddenSearchAllowedSubreddits() {
        if (searchScope.equals("subreddit")) {
            HashSet<String> one = new HashSet<>();
            String clean = cleanSubredditName(searchSubreddit);
            if (!clean.isEmpty()) one.add(clean.toLowerCase(Locale.US));
            return one;
        }
        if (searchScope.equals("subscribed")) {
            HashSet<String> allowed = new HashSet<>();
            if (!searchJoinedSnapshot.isEmpty()) allowed.addAll(searchJoinedSnapshot);
            else allowed.addAll(joinedSubredditSnapshot());
            return allowed;
        }
        if (searchScope.equals("category")) {
            HashSet<String> allowed = new HashSet<>();
            for (String community : searchCategoryCommunities) {
                String clean = cleanSubredditName(community);
                if (!clean.isEmpty()) allowed.add(clean.toLowerCase(Locale.US));
            }
            return allowed;
        }
        return null;
    }

    private void startHiddenSearchLeadIns(int generation) {
        if (!searchStillValid(generation) || query == null || query.trim().isEmpty()) return;
        if (searchScope.equals("collector") || searchScope.equals("favorites")) return;
        if (!SearchProviderCooldown.allowed("pullpush")) return;

        Set<String> allowed = hiddenSearchAllowedSubreddits();
        String exactSubreddit = searchScope.equals("subreddit")
                ? cleanSubredditName(searchSubreddit) : "";
        PullPushSearchClient.searchLeadIns(SearchTerms.seed(query), allowed, exactSubreddit,
                new PullPushSearchClient.Callback() {
            @Override
            public void onComplete(ArrayList<String> submissionIds) {
                if (!searchStillValid(generation) || submissionIds == null || submissionIds.isEmpty()) return;
                fetchSearchLeadInPosts(generation, submissionIds, 0, new ArrayList<>());
            }

            @Override
            public void onError(String error) {
                // Hidden index failure must never break ordinary Reddit search.
            }
        });
    }

    private void fetchSearchLeadInPosts(
            int generation,
            ArrayList<String> ids,
            int offset,
            ArrayList<RedditPost> additions) {
        if (!searchStillValid(generation)) return;
        if (offset >= ids.size()) {
            mergeSearchLayerResults(generation, additions);
            return;
        }

        int end = Math.min(ids.size(), offset + 50);
        StringBuilder joined = new StringBuilder();
        for (int i = offset; i < end; i++) {
            String id = ids.get(i);
            if (id == null || id.isEmpty()) continue;
            if (joined.length() > 0) joined.append(',');
            joined.append(id);
        }
        if (joined.length() == 0) {
            fetchSearchLeadInPosts(generation, ids, end, additions);
            return;
        }

        String path = "/by_id/" + joined + ".json?raw_json=1&show=all";
        engine.get(path, result -> {
            if (!searchStillValid(generation)) return;
            if (result.ok) {
                JSONObject rootJson = result.jsonObject();
                JSONObject data = rootJson != null ? rootJson.optJSONObject("data") : null;
                JSONArray children = data != null ? data.optJSONArray("children") : null;
                if (children != null) {
                    for (int i = 0; i < children.length(); i++) {
                        RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
                        if (!searchLayerCandidateAccepted(post)) continue;
                        additions.add(post);
                    }
                }
            }
            fetchSearchLeadInPosts(generation, ids, end, additions);
        });
    }

    private ArrayList<String> categoryCommunitiesMatchingSearch(String value) {
        String nq = normalizeLocalSearch(value);
        ArrayList<String> matches = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        if (nq.isEmpty()) return matches;
        for (String[] row : CURATED_CATEGORY_ROWS) {
            String labels = normalizeLocalSearch(row[0] + " " + row[1] + " " + row[2]);
            if (!labels.contains(nq) && !nq.contains(labels)) continue;
            for (String community : row[3].split(",")) {
                String clean = cleanSubredditName(community);
                String key = clean.toLowerCase(Locale.US);
                if (!clean.isEmpty() && seen.add(key)) matches.add(clean);
            }
        }
        return matches;
    }

    private void startCategoryMetadataLeadIns(int generation) {
        if (!searchStillValid(generation)) return;
        ArrayList<String> communities = categoryCommunitiesMatchingSearch(query);
        if (communities.isEmpty()) return;

        Set<String> allowed = hiddenSearchAllowedSubreddits();
        if (allowed != null && !allowed.isEmpty()) {
            communities.removeIf(name -> !allowed.contains(name.toLowerCase(Locale.US)));
        }
        if (communities.isEmpty()) return;

        ArrayList<String> groups = new ArrayList<>();
        for (int i = 0; i < communities.size(); i += 10) {
            StringBuilder group = new StringBuilder();
            int end = Math.min(communities.size(), i + 10);
            for (int j = i; j < end; j++) {
                if (group.length() > 0) group.append('+');
                group.append(communities.get(j));
            }
            if (group.length() > 0) groups.add(group.toString());
        }
        fetchCategoryMetadataGroup(generation, groups, 0);
    }

    private void fetchCategoryMetadataGroup(int generation, ArrayList<String> groups, int index) {
        if (!searchStillValid(generation) || index >= groups.size()) return;
        String path = "/r/" + groups.get(index) + "/new.json?limit=100&raw_json=1&show=all";
        engine.get(path, result -> {
            if (!searchStillValid(generation)) return;
            if (result.ok) {
                ArrayList<RedditPost> parsed = parseListing(result.jsonObject(), true);
                ArrayList<RedditPost> additions = new ArrayList<>();
                for (RedditPost post : parsed) {
                    if (postAllowedBySearchScope(post)) additions.add(post);
                }
                appendUnique(additions);
                if (postAdapter.getItemCount() > 0) hideStatus();
            }
            fetchCategoryMetadataGroup(generation, groups, index + 1);
        });
    }

    private void loadUserProfileInternal() {
        if (profileLoading || !engine.isReady() || profileUser.isEmpty()) return;
        replacePosts(new ArrayList<>());
        pager.setCurrentItem(0, false);
        setStatus("Loading u/" + profileUser + "…", true);
        loading = true;
        profileLoading = true;
        fetchUserPage("", new ArrayList<>(), 0);
    }

    private void fetchUserPage(String cursor, ArrayList<RedditPost> collected, int page) {
        String userSort = sort.equals("top") ? "top"
                : sort.equals("hot") ? "hot" : "new";
        String path = "/user/" + enc(profileUser)
                + "/submitted.json?limit=100&raw_json=1&sort=" + enc(userSort);
        if (sort.equals("top")) path += "&t=" + enc(topTime);
        if (!cursor.isEmpty()) path += "&after=" + enc(cursor);

        engine.get(path, result -> {
            if (!result.ok) {
                loading = false;
                profileLoading = false;
                setStatus("Live profile unavailable; loading archived u/" + profileUser + "…", true);
                loadHistoricalUserProfile(true);
                return;
            }
            JSONObject root = result.jsonObject();
            JSONObject data = root != null ? root.optJSONObject("data") : null;
            JSONArray children = data != null ? data.optJSONArray("children") : null;
            if (children != null) {
                for (int i = 0; i < children.length(); i++) {
                    RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
                    if (post != null && matchesMedia(post)
                            && post.id != null && !post.id.isEmpty()
                            && !isReadHiddenForDiscovery(post)) collected.add(post);
                }
            }
            String next = data != null ? data.optString("after", "") : "";
            if (collected.size() < 45 && !next.isEmpty() && page < 20) {
                fetchUserPage(next, collected, page + 1);
                return;
            }
            loading = false;
            profileLoading = false;
            if (sort.equals("random")) {
                Collections.shuffle(collected);
            } else if (sort.equals("oldest")) {
                collected.sort((a, b) -> Long.compare(a.createdUtc, b.createdUtc));
            }
            replacePosts(collected);
            if (collected.isEmpty()) {
                setStatus("u/" + profileUser + " has no matching media posts.", false);
            } else {
                hideStatus();
            }
            updateChrome();
            restorePendingPosition();
            loadHistoricalUserProfile(false);
        });
    }

    private void loadFavorites() {
        cancelObsoleteRedditRequests();
        commitSessionReadCatalog();
        if (screen != Screen.FAVORITES) pushCurrentState();
        favoriteSort = prefs.getString("favoriteSort", "saved_newest");
        favoritesView = "saved";
        screen = Screen.FAVORITES;
        profileUser = "";
        updateChrome();
        loadFavoritesInternal();
    }

    private void loadFavoritesInternal() {
        if (favoritesView.equals("hidden")) {
            loadHiddenPostsView();
            return;
        }
        if (username.isEmpty()) {
            updateChrome();
            refreshIdentity(() -> {
                if (screen != Screen.FAVORITES || !favoritesView.equals("saved")) return;
                if (username.isEmpty()) {
                    openBrowser(REDDIT + "/login/?dest=" + enc(REDDIT + "/"), BrowserPurpose.LOGIN);
                } else {
                    loadFavoritesInternal();
                }
            });
            return;
        }
        if (favoritesLoading) return;
        accountView.setVisibility(View.GONE);
        applyLayoutVisibility();
        replacePosts(new ArrayList<>());
        setStatus("Loading Favorites…", true);
        loading = true;
        favoritesLoading = true;
        fetchFavoritesPage("", new ArrayList<>(), new HashSet<>(), new HashSet<>());
    }

    private void fetchFavoritesPage(
            String cursor,
            ArrayList<RedditPost> collected,
            Set<String> seenPostIds,
            Set<String> seenCursors) {
        if (!cursor.isEmpty() && !seenCursors.add(cursor)) {
            finishFavoritesCollection(collected);
            return;
        }

        String path = "/user/" + enc(username) + "/saved.json?limit=100&raw_json=1";
        if (!cursor.isEmpty()) path += "&after=" + enc(cursor);
        engine.get(path, result -> {
            if (!result.ok) {
                if (feedCacheStore != null && !savedPostIds.isEmpty()) {
                    feedCacheStore.searchAllAsync("", 1000, cached -> {
                        ArrayList<RedditPost> localSaved = new ArrayList<>();
                        if (cached != null) {
                            for (RedditPost p : cached) {
                                if (p != null && p.id != null && savedContainsPostId(p.id) && matchesMedia(p)) {
                                    p.saved = true;
                                    if (seenPostIds.add(p.id)) localSaved.add(p);
                                }
                            }
                        }
                        if (!localSaved.isEmpty()) {
                            finishFavoritesCollection(localSaved);
                            setStatus("Showing locally saved posts (Reddit " + friendlyError(result) + ").", false);
                        } else {
                            loading = false;
                            favoritesLoading = false;
                            setStatus("Favorites failed: " + friendlyError(result), false);
                        }
                    });
                    return;
                }
                loading = false;
                favoritesLoading = false;
                setStatus("Favorites failed: " + friendlyError(result), false);
                return;
            }

            JSONObject root = result.jsonObject();
            JSONObject data = root != null ? root.optJSONObject("data") : null;
            ArrayList<RedditPost> pageItems = parseListing(root, true);
            for (RedditPost post : pageItems) {
                if (post.id == null || post.id.isEmpty()) continue;
                if (seenPostIds.add(post.id)) collected.add(post);
            }

            String next = data != null ? data.optString("after", "") : "";
            if (!next.isEmpty() && !seenCursors.contains(next)) {
                fetchFavoritesPage(next, collected, seenPostIds, seenCursors);
                return;
            }

            finishFavoritesCollection(collected);
        });
    }

    private void finishFavoritesCollection(ArrayList<RedditPost> collected) {
        loading = false;
        favoritesLoading = false;
        for (RedditPost savedPost : collected) {
            if (savedPost != null && savedPost.id != null && !savedPost.id.isEmpty()) {
                savedPostIds.add(savedPost.id);
            }
        }
        persistSavedPostIds();
        boolean hiddenChanged = false;
        for (RedditPost savedPost : collected) {
            if (savedPost != null && savedPost.id != null
                    && (hiddenContainsPostId(savedPost.id) || hiddenContainsMedia(savedPost))) {
                hiddenPosts.remove(savedPost.id);
                String mediaKey = canonicalMediaKey(savedPost);
                if (!mediaKey.isEmpty()) hiddenMediaKeys.remove(mediaKey);
                readHideStore.deleteAsync(savedPost.id);
                hiddenChanged = true;
            }
        }
        if (hiddenChanged) trimHiddenPostCache();
        applyFavoriteOrdering(collected);
        replacePosts(collected);
        if (collected.isEmpty()) {
            setStatus("No unique saved media posts match this filter.", false);
        } else {
            hideStatus();
        }
        updateChrome();
        restorePendingPosition();
    }

    private void applyFavoriteOrdering(ArrayList<RedditPost> items) {
        switch (favoriteSort) {
            case "saved_oldest":
                Collections.reverse(items);
                break;
            case "post_newest":
                items.sort((a, b) -> Long.compare(b.createdUtc, a.createdUtc));
                break;
            case "post_oldest":
                items.sort((a, b) -> Long.compare(a.createdUtc, b.createdUtc));
                break;
            case "random":
                Collections.shuffle(items);
                break;
            default:
                break;
        }
    }

    private ArrayList<RedditPost> parseListing(JSONObject root, boolean applyFilter) {
        ArrayList<RedditPost> items = new ArrayList<>();
        JSONObject data = root != null ? root.optJSONObject("data") : null;
        JSONArray children = data != null ? data.optJSONArray("children") : null;
        if (children == null) return items;
        for (int i = 0; i < children.length(); i++) {
            RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
            if (post != null && (!applyFilter || matchesMedia(post))) items.add(post);
        }
        return items;
    }

    private void showAccount() {
        cancelObsoleteRedditRequests();
        commitSessionReadCatalog();
        if (screen != Screen.ACCOUNT) pushCurrentState();
        screen = Screen.ACCOUNT;
        profileUser = "";
        showAccountInternal();
    }

    private void showAccountInternal() {
        pager.setVisibility(View.GONE);
        gridView.setVisibility(View.GONE);
        accountView.setVisibility(View.VISIBLE);
        hideStatus();
        renderAccount();
        updateChrome();
    }

    private void renderAccount() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(14), dp(14), dp(24));
        accountView.removeAllViews();
        accountView.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        body.addView(sectionTitle(username.isEmpty() ? "Reddit account" : "u/" + username));

        TextView filterTitle = sectionTitle("Content filters");
        LinearLayout.LayoutParams filterTitleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        filterTitleParams.topMargin = dp(14);
        body.addView(filterTitle, filterTitleParams);
        body.addView(bodyText("These filters reject posts from Unread discovery only. Saved and Hidden libraries are unchanged."));

        Button peopleFilter = sheetButton("People / content · " + ContentTaxonomy.label(peopleFilterMask));
        body.addView(peopleFilter, sectionButtonParams());
        peopleFilter.setOnClickListener(v -> showPeopleFilterSheet());

        Button goreFilter = sheetButton("Gore / blood · " + (blockGoreContent ? "Blocked" : "Allowed"));
        body.addView(goreFilter, sectionButtonParams());
        goreFilter.setOnClickListener(v -> {
            blockGoreContent = !blockGoreContent;
            prefs.edit().putBoolean("blockGoreContent", blockGoreContent).apply();
            renderAccount();
        });

        if (username.isEmpty()) {
            body.addView(bodyText("Sign in to use Favorites and browse your subscribed communities."));
            Button login = sheetButton("Sign in to Reddit");
            body.addView(login, sectionButtonParams());
            login.setOnClickListener(v -> openBrowser(
                    REDDIT + "/login/?dest=" + enc(REDDIT + "/"),
                    BrowserPurpose.LOGIN));
        } else {
            Button myProfile = sheetButton("View my profile · u/" + username);
            body.addView(myProfile, sectionButtonParams());
            myProfile.setOnClickListener(v -> openUserProfile(username));

            Button settings = sheetButton("Open Reddit account settings");
            body.addView(settings, sectionButtonParams());
            settings.setOnClickListener(v -> openBrowser(
                    REDDIT + "/settings/account/",
                    BrowserPurpose.SETTINGS));

            TextView subsTitle = sectionTitle("Subscriptions · " + subscriptions.size());
            LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            stp.topMargin = dp(22);
            body.addView(subsTitle, stp);
            if (subscriptions.isEmpty()) body.addView(bodyText("No subscriptions returned yet."));
            for (Subscription sub : subscriptions) {
                Button b = sheetButton("r/" + sub.name
                        + (sub.title.isEmpty() ? "" : "\n" + sub.title));
                b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                b.setMaxLines(2);
                body.addView(b, sectionButtonParams());
                b.setOnClickListener(v -> openSubredditFeed(sub.name));
            }
        }
    }

    private void showFeedSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Choose feed");
        scroll.addView(body);
        Button home = sheetButton("Home" + (context.equals("home") ? "  ✓" : ""));
        Button popular = sheetButton("Popular" + (context.equals("popular") ? "  ✓" : ""));
        body.addView(home, sectionButtonParams());
        body.addView(popular, sectionButtonParams());
        home.setOnClickListener(v -> {
            dialog.dismiss();
            navigateHome("home", true);
        });
        popular.setOnClickListener(v -> {
            dialog.dismiss();
            navigateHome("popular", true);
        });
        addCuratedCommunityCategories(body, dialog);

        if (!subscriptions.isEmpty()) {
            TextView t = sectionTitle("Subscriptions");
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.topMargin = dp(16);
            body.addView(t, tp);
            for (Subscription sub : subscriptions) {
                Button b = sheetButton("r/" + sub.name
                        + (context.equals("subreddit")
                        && subreddit.equalsIgnoreCase(sub.name) ? "  ✓" : ""));
                body.addView(b, sectionButtonParams());
                b.setOnClickListener(v -> {
                    dialog.dismiss();
                    openSubredditFeed(sub.name);
                });
            }
        } else if (username.isEmpty()) {
            Button login = sheetButton("Sign in for subscriptions");
            body.addView(login, sectionButtonParams());
            login.setOnClickListener(v -> {
                dialog.dismiss();
                openBrowser(
                        REDDIT + "/login/?dest=" + enc(REDDIT + "/"),
                        BrowserPurpose.LOGIN);
            });
        }
        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showFavoritesViewSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Favorites library");
        Button saved = sheetButton("Saved posts" + (favoritesView.equals("saved") ? "  ✓" : ""));
        Button hidden = sheetButton("Hidden posts · " + hiddenPosts.size()
                + (favoritesView.equals("hidden") ? "  ✓" : ""));
        body.addView(saved, sectionButtonParams());
        body.addView(hidden, sectionButtonParams());
        saved.setOnClickListener(v -> {
            favoritesView = "saved";
            dialog.dismiss();
            loadFavoritesInternal();
            updateChrome();
        });
        hidden.setOnClickListener(v -> {
            favoritesView = "hidden";
            dialog.dismiss();
            loadHiddenPostsView();
            updateChrome();
        });
        dialog.setContentView(body);
        dialog.show();
    }

    private void addCuratedCommunityCategories(
            LinearLayout body, BottomSheetDialog dialog) {
        Button categories = sheetButton("Categories");
        body.addView(categories, sectionButtonParams());
        categories.setOnClickListener(v -> {
            dialog.dismiss();
            showCategoryRoot();
        });
    }

    private void addCuratedCommunityCategory(
            LinearLayout body,
            BottomSheetDialog dialog,
            String title,
            String[] communities) {
        TextView category = sectionTitle(title);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(16);
        body.addView(category, titleParams);

        for (String community : communities) {
            Button button = sheetButton("r/" + community);
            body.addView(button, sectionButtonParams());
            button.setOnClickListener(v -> {
                dialog.dismiss();
                openSubredditFeed(community);
            });
        }
    }

private void showCategoryRoot() {
        showCategorySafety("NSFW");
    }



    private JSONObject customCategoryStore() {
        try {
            return new JSONObject(prefs.getString("customCategories", "{}"));
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    private ArrayList<String> customCategoryNames() {
        ArrayList<String> names = new ArrayList<>();
        JSONObject store = customCategoryStore();
        JSONArray keys = store.names();
        if (keys != null) {
            for (int i = 0; i < keys.length(); i++) {
                String name = keys.optString(i, "").trim();
                if (!name.isEmpty()) names.add(name);
            }
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    private String[] customCategoryCommunities(String name) {
        ArrayList<String> communities = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        JSONObject store = customCategoryStore();
        JSONArray values = store.optJSONArray(name);
        if (values != null) {
            for (int i = 0; i < values.length(); i++) {
                String clean = cleanSubredditName(values.optString(i, ""));
                String key = clean.toLowerCase(Locale.US);
                if (!clean.isEmpty() && seen.add(key)) communities.add(clean);
            }
        }
        return communities.toArray(new String[0]);
    }

    private void showAddCustomCategorySheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Add category");
        scroll.addView(body);

        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Category name");
        name.setTextColor(Color.WHITE);
        name.setHintTextColor(0xFF8E8E8E);
        name.setBackground(rounded(0xE51A1A1A, 14));
        name.setPadding(dp(12), 0, dp(12), 0);
        body.addView(name, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        EditText first = new EditText(this);
        first.setSingleLine(true);
        first.setHint("First subreddit");
        first.setTextColor(Color.WHITE);
        first.setHintTextColor(0xFF8E8E8E);
        first.setBackground(rounded(0xE51A1A1A, 14));
        first.setPadding(dp(12), 0, dp(12), 0);
        LinearLayout.LayoutParams fieldParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        fieldParams.topMargin = dp(10);
        body.addView(first, fieldParams);

        EditText second = new EditText(this);
        second.setSingleLine(true);
        second.setHint("Second subreddit");
        second.setTextColor(Color.WHITE);
        second.setHintTextColor(0xFF8E8E8E);
        second.setBackground(rounded(0xE51A1A1A, 14));
        second.setPadding(dp(12), 0, dp(12), 0);
        LinearLayout.LayoutParams secondParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        secondParams.topMargin = dp(10);
        body.addView(second, secondParams);

        EditText more = new EditText(this);
        more.setSingleLine(false);
        more.setMinLines(2);
        more.setHint("More subreddits (optional, comma separated)");
        more.setTextColor(Color.WHITE);
        more.setHintTextColor(0xFF8E8E8E);
        more.setBackground(rounded(0xE51A1A1A, 14));
        more.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams moreParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        moreParams.topMargin = dp(10);
        body.addView(more, moreParams);

        Button save = sheetButton("Save category");
        body.addView(save, sectionButtonParams());
        save.setOnClickListener(v -> {
            String categoryName = name.getText().toString().trim();
            String firstName = cleanSubredditName(first.getText().toString());
            String secondName = cleanSubredditName(second.getText().toString());
            if (categoryName.isEmpty()) {
                name.setError("Name this category");
                name.requestFocus();
                return;
            }
            if (firstName.isEmpty()) {
                first.setError("Pick a subreddit");
                first.requestFocus();
                return;
            }
            if (secondName.isEmpty()) {
                second.setError("Pick a second subreddit");
                second.requestFocus();
                return;
            }

            ArrayList<String> communities = new ArrayList<>();
            HashSet<String> seen = new HashSet<>();
            String[] raw = (firstName + "," + secondName + "," + more.getText().toString())
                    .split("[,\\n\\r\\t ]+");
            for (String value : raw) {
                String clean = cleanSubredditName(value);
                String key = clean.toLowerCase(Locale.US);
                if (!clean.isEmpty() && seen.add(key)) communities.add(clean);
            }
            if (communities.size() < 2) {
                second.setError("Choose two different subreddits");
                second.requestFocus();
                return;
            }

            try {
                JSONObject store = customCategoryStore();
                JSONArray values = new JSONArray();
                for (String community : communities) values.put(community);
                store.put(categoryName, values);
                prefs.edit().putString("customCategories", store.toString()).apply();
            } catch (Exception ignored) {
                return;
            }
            dialog.dismiss();
            showCategoryRoot();
        });

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showCustomCategory(String name) {
        String[] communities = customCategoryCommunities(name);
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody(name);
        scroll.addView(body);

        Button search = sheetButton("Search this category");
        body.addView(search, sectionButtonParams());
        search.setOnClickListener(v -> {
            dialog.dismiss();
            openCategorySearch(name, communities);
        });

        for (String community : communities) {
            Button button = sheetButton("r/" + community);
            body.addView(button, sectionButtonParams());
            button.setOnClickListener(v -> {
                dialog.dismiss();
                openSubredditFeed(community);
            });
        }

        Button delete = sheetButton("Delete category");
        body.addView(delete, sectionButtonParams());
        delete.setOnClickListener(v -> {
            try {
                JSONObject store = customCategoryStore();
                store.remove(name);
                prefs.edit().putString("customCategories", store.toString()).apply();
            } catch (Exception ignored) {}
            dialog.dismiss();
            showCategoryRoot();
        });

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showCategorySafety(String safety) {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody(safety + " categories");
        scroll.addView(body);

        HashSet<String> seen = new HashSet<>();
        for (String[] row : CURATED_CATEGORY_ROWS) {
            if (!row[0].equals(safety) || !seen.add(row[1])) continue;
            String category = row[1];
            Button button = sheetButton(category);
            body.addView(button, sectionButtonParams());
            button.setOnClickListener(v -> {
                dialog.dismiss();
                showCategoryFolder(safety, category);
            });
        }

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showCategoryFolder(String safety, String category) {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody(safety + " · " + category);
        scroll.addView(body);

        String[] all = categoryCommunities(safety, category, null);
        Button searchAll = sheetButton("Search all in " + category);
        body.addView(searchAll, sectionButtonParams());
        searchAll.setOnClickListener(v -> {
            dialog.dismiss();
            openCategorySearch(category, all);
        });

        HashSet<String> seen = new HashSet<>();
        for (String[] row : CURATED_CATEGORY_ROWS) {
            if (!row[0].equals(safety) || !row[1].equals(category) || !seen.add(row[2])) continue;
            String subcategory = row[2];
            Button button = sheetButton(subcategory);
            body.addView(button, sectionButtonParams());
            button.setOnClickListener(v -> {
                dialog.dismiss();
                showCategorySubfolder(safety, category, subcategory);
            });
        }

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showCategorySubfolder(String safety, String category, String subcategory) {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody(category + " · " + subcategory);
        scroll.addView(body);

        String[] communities = categoryCommunities(safety, category, subcategory);
        Button searchFolder = sheetButton("Search this folder");
        body.addView(searchFolder, sectionButtonParams());
        searchFolder.setOnClickListener(v -> {
            dialog.dismiss();
            openCategorySearch(category + " · " + subcategory, communities);
        });

        for (String community : communities) {
            if (community == null || community.trim().isEmpty()) continue;
            String clean = cleanSubredditName(community);
            if (clean.isEmpty()) continue;
            Button button = sheetButton("r/" + clean);
            body.addView(button, sectionButtonParams());
            button.setOnClickListener(v -> {
                dialog.dismiss();
                openSubredditFeed(clean);
            });
        }

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showCategoryMatches(String term) {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Category search · " + term);
        scroll.addView(body);

        String needle = term.toLowerCase(Locale.US);
        int matches = 0;

        for (String name : customCategoryNames()) {
            StringBuilder customHaystack = new StringBuilder(name);
            for (String community : customCategoryCommunities(name)) {
                customHaystack.append(' ').append(community);
            }
            if (!customHaystack.toString().toLowerCase(Locale.US).contains(needle)) continue;
            matches++;
            Button result = sheetButton("My category · " + name);
            body.addView(result, sectionButtonParams());
            result.setOnClickListener(v -> {
                dialog.dismiss();
                showCustomCategory(name);
            });
        }

        for (String[] row : CURATED_CATEGORY_ROWS) {
            String haystack = (row[0] + " " + row[1] + " " + row[2] + " " + row[3])
                    .toLowerCase(Locale.US);
            if (!haystack.contains(needle)) continue;
            matches++;
            String safety = row[0];
            String category = row[1];
            String subcategory = row[2];
            Button result = sheetButton(safety + " · " + category + " · " + subcategory);
            body.addView(result, sectionButtonParams());
            result.setOnClickListener(v -> {
                dialog.dismiss();
                showCategorySubfolder(safety, category, subcategory);
            });
        }

        if (matches == 0) {
            body.addView(bodyText("No categories matched that search."));
        }

        dialog.setContentView(scroll);
        dialog.show();
    }

    private String[] categoryCommunities(String safety, String category, @Nullable String subcategory) {
        ArrayList<String> communities = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        for (String[] row : CURATED_CATEGORY_ROWS) {
            if (!row[0].equals(safety) || !row[1].equals(category)) continue;
            if (subcategory != null && !row[2].equals(subcategory)) continue;
            for (String community : row[3].split(",")) {
                String clean = cleanSubredditName(community);
                if (!clean.isEmpty() && seen.add(clean.toLowerCase(Locale.US))) {
                    communities.add(clean);
                }
            }
        }
        return communities.toArray(new String[0]);
    }

    private void openCategorySearch(String title, String[] communities) {
        if (communities == null || communities.length == 0) return;
        if (screen != Screen.SEARCH) pushCurrentState();

        searchCategoryName = title == null ? "Category" : title;
        searchCategoryCommunities.clear();
        for (String community : communities) {
            String clean = cleanSubredditName(community);
            if (!clean.isEmpty()) searchCategoryCommunities.add(clean);
        }
        if (searchCategoryCommunities.isEmpty()) return;

        searchScope = "category";
        query = "";
        prefs.edit().remove("lastSearch").apply();
        if (screen != Screen.SEARCH) {
            sort = "best";
        }
        screen = Screen.SEARCH;
        context = "search";
        profileUser = "";
        accountView.setVisibility(View.GONE);
        applyLayoutVisibility();
        replacePosts(new ArrayList<>());
        pager.setCurrentItem(0, false);
        searchInput.setText("");
        updateChrome();
        setStatus("Search " + searchCategoryName + " by title, community, or creator.", false);
        searchInput.requestFocus();
    }

    private ArrayList<String> categorySearchGroups() {
        ArrayList<String> groups = new ArrayList<>();
        for (int i = 0; i < searchCategoryCommunities.size(); i += 10) {
            StringBuilder group = new StringBuilder();
            int end = Math.min(searchCategoryCommunities.size(), i + 10);
            for (int j = i; j < end; j++) {
                if (group.length() > 0) group.append('+');
                group.append(searchCategoryCommunities.get(j));
            }
            if (group.length() > 0) groups.add(group.toString());
        }
        return groups;
    }

    private void showSortSheet() {
        if (screen == Screen.FAVORITES && favoritesView.equals("saved")) {
            showFavoriteSortSheet();
            return;
        }
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Choose sorting option");

        String[] values;
        if (screen == Screen.SEARCH) {
            values = new String[]{"best", "hot", "new", "oldest", "top", "random"};
        } else if (screen == Screen.USER) {
            values = new String[]{"best", "new", "oldest", "hot", "top", "random"};
        } else {
            values = new String[]{"best", "hot", "new", "oldest", "top", "rising", "random"};
        }

        for (String value : values) {
            Button button = sheetButton(label(value) + (sort.equals(value) ? "  ✓" : ""));
            body.addView(button, sectionButtonParams());
            button.setOnClickListener(v -> {
                boolean repeatRandom = "random".equals(value) && "random".equals(sort);
                sort = value;
                prefs.edit().putString("sort", sort).apply();
                dialog.dismiss();
                if (sort.equals("top")) {
                    showTopTimeSheet();
                } else if (repeatRandom) {
                    if (screen == Screen.HOME && context.equals("home")
                            && postAdapter.getItemCount() == 0) {
                        // An empty reroll must retry data loading, not reshuffle nothing.
                        loadFeed(true);
                    } else {
                        reshuffleCurrentRandomOrder();
                    }
                } else {
                    reloadCurrent();
                }
            });
        }

        dialog.setContentView(body);
        dialog.show();
    }

    private void reshuffleCurrentRandomOrder() {
        // The currently-visible post has been consumed even if the user has not
        // swiped away from it yet. Catalog it before rebuilding the Random pool.
        RedditPost current = currentPagerPost();
        if (current != null
                && current.id != null && !current.id.isEmpty()
                && !current.saved
                && !savedContainsPostId(current.id)
                && !hiddenContainsPostId(current.id)) {
            String key = barePostId(current.id);
            if (!key.isEmpty()) sessionReadCatalog.put(key, current);
        }

        ArrayList<RedditPost> unseen = new ArrayList<>();
        ArrayList<RedditPost> rerollPool = new ArrayList<>(postAdapter.getPosts());
        rerollPool.addAll(feedReservoir);
        feedReservoir.clear();
        feedReservoirIds.clear();

        for (RedditPost post : rerollPool) {
            if (post == null || post.id == null || post.id.isEmpty()) continue;
            if (sessionReadContainsPostId(post.id)
                    || hiddenContainsPostId(post.id)
                    || isSavedForUnread(post)
                    || isContentBlocked(post)) continue;
            unseen.add(post);
        }

        Collections.shuffle(unseen);
        if (unseen.size() > FEED_VISIBLE_AHEAD_TARGET) {
            enqueueFeedReservoir(new ArrayList<>(
                    unseen.subList(FEED_VISIBLE_AHEAD_TARGET, unseen.size())));
            unseen = new ArrayList<>(unseen.subList(0, FEED_VISIBLE_AHEAD_TARGET));
        }
        fullscreenUserGesture = false;
        pendingUserFullscreenPosition = -1;
        lastFullscreenPostId = "";
        replacePosts(unseen);

        if (!unseen.isEmpty()) {
            pager.setCurrentItem(0, false);
            if (layoutMode.equals("grid")) {
                gridView.scrollToPosition(0);
            } else {
                setFullscreenReadBaseline(0);
                postAdapter.setActivePosition(0);
            }
            hideStatus();
        }

        updateChrome();
        refillRandomAfterReroll();
    }

    private void refillRandomAfterReroll() {
        if (screen != Screen.HOME || !sort.equals("random") || root == null) return;

        root.postDelayed(() -> {
            if (screen != Screen.HOME || !sort.equals("random")) return;
            if (feedLoading) {
                root.postDelayed(this::refillRandomAfterReroll, 180L);
                return;
            }

            if (context.equals("home") && homeSubscriptionRandomEnabled()) {
                loadHomeSubscriptionRandom(false);
                return;
            }
            if (context.equals("multi")) {
                loadMultiSubredditFair(false);
                return;
            }
            if (context.equals("subreddit")) {
                // Dropping viewed items lowers the usable-pool count. Re-open any
                // supplemental source that previously stopped only because the old
                // visible pool hit its cap, then continue the live cursor as well.
                if (!archivePrefetchRunning) archivePrefetchDone = false;
                if (!scrolllerPrefetchRunning) scrolllerPrefetchDone = false;
                if (!historicalPrefetchRunning) historicalPrefetchDone = false;

                if (after != null && !after.isEmpty()) loadFeed(false);
                prefetchSubredditReservoir();
                return;
            }

            if (after != null && !after.isEmpty()) loadFeed(false);
        }, 80L);
    }

    private void showHiddenManageSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Manage hidden posts");
        scroll.addView(body);

        Button all = sheetButton("Clear hidden list · restore all (" + hiddenPosts.size() + ")");
        Button images = sheetButton("Restore images / galleries");
        Button videos = sheetButton("Restore videos / GIFs");
        body.addView(all, sectionButtonParams());
        body.addView(images, sectionButtonParams());
        body.addView(videos, sectionButtonParams());

        all.setOnClickListener(v -> {
            dialog.dismiss();
            restoreHiddenGroup("all", "");
        });
        images.setOnClickListener(v -> {
            dialog.dismiss();
            restoreHiddenGroup("images", "");
        });
        videos.setOnClickListener(v -> {
            dialog.dismiss();
            restoreHiddenGroup("videos", "");
        });

        ArrayList<String> communities = new ArrayList<>(readHideStore.listCommunities());
        communities.sort(String.CASE_INSENSITIVE_ORDER);
        if (!communities.isEmpty()) {
            TextView title = sectionTitle("Restore by subreddit");
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.topMargin = dp(14);
            body.addView(title, tp);
            for (String community : communities) {
                Button b = sheetButton("r/" + community);
                body.addView(b, sectionButtonParams());
                b.setOnClickListener(v -> {
                    dialog.dismiss();
                    restoreHiddenGroup("subreddit", community);
                });
            }
        }
        dialog.setContentView(scroll);
        dialog.show();
    }

    private void restoreHiddenGroup(String kind, String community) {
        ArrayList<String> removeIds = new ArrayList<>(readHideStore.deleteGroup(kind, community));
        for (String id : removeIds) {
            hiddenPosts.remove(id);
            feedSeenPostIds.remove("id:" + barePostId(id));
        }
        hiddenMediaKeys.clear();
        hiddenMediaKeys.addAll(readHideStore.loadMediaKeys());
        loadHiddenPostsView();
    }

    private void showFavoriteSortSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Favorites order");
        String[][] values = {
                {"saved_newest", "Recently saved"},
                {"random", "Randomize"},
                {"saved_oldest", "Oldest saved"},
                {"post_newest", "Newest post"},
                {"post_oldest", "Oldest post"}
        };
        for (String[] pair : values) {
            Button b = sheetButton(pair[1] + (favoriteSort.equals(pair[0]) ? "  ✓" : ""));
            body.addView(b, sectionButtonParams());
            b.setOnClickListener(v -> {
                favoriteSort = pair[0];
                prefs.edit().putString("favoriteSort", favoriteSort).apply();
                dialog.dismiss();
                loadFavoritesInternal();
            });
        }
        dialog.setContentView(body);
        dialog.show();
    }

    private String favoriteSortLabel() {
        switch (favoriteSort) {
            case "saved_newest": return "Recent saved";
            case "saved_oldest": return "Oldest saved";
            case "post_newest": return "Newest post";
            case "post_oldest": return "Oldest post";
            default: return "Random";
        }
    }

    private void showTopTimeSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Top timeframe");
        String[] values = {"hour", "day", "week", "month", "year", "all"};
        for (String value : values) {
            Button b = sheetButton((value.equals("all") ? "All time" : label(value))
                    + (topTime.equals(value) ? "  ✓" : ""));
            body.addView(b, sectionButtonParams());
            b.setOnClickListener(v -> {
                topTime = value;
                prefs.edit().putString("topTime", topTime).apply();
                dialog.dismiss();
                reloadCurrent();
            });
        }
        dialog.setContentView(body);
        dialog.show();
    }

    private void showMediaSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Media type");
        String[][] values = {
                {"all", "All media"},
                {"image", "Images"},
                {"video", "GIFs & Videos"},
                {"album", "Albums"}
        };
        ArrayList<Button> buttons = new ArrayList<>();
        for (String[] pair : values) {
            Button b = sheetButton(pair[1] + (media.equals(pair[0]) ? "  ✓" : ""));
            buttons.add(b);
            body.addView(b, sectionButtonParams());
            b.setOnClickListener(v -> {
                media = pair[0];
                prefs.edit().putString("media", media).apply();
                for (int i = 0; i < buttons.size(); i++) {
                    buttons.get(i).setText(values[i][1]
                            + (media.equals(values[i][0]) ? "  ✓" : ""));
                }
                scheduleFilterReload();
            });
        }
        dialog.setContentView(body);
        dialog.show();
    }

    private void showLayoutSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Layout");
        String[][] values = {
                {"fullscreen", "Fullscreen"},
                {"grid", "Stream"}
        };
        for (String[] pair : values) {
            Button b = sheetButton(pair[1] + (layoutMode.equals(pair[0]) ? "  ✓" : ""));
            body.addView(b, sectionButtonParams());
            b.setOnClickListener(v -> {
                int current = pager.getCurrentItem();
                clearStreamReturnOrigin();
                layoutMode = pair[0];
                fullscreenChromeVisible = true;
                prefs.edit().putString("layout", layoutMode).apply();
                dialog.dismiss();
                updateChrome();
                applyLayoutVisibility();
                if (layoutMode.equals("grid")) {
                    gridView.scrollToPosition(Math.max(0, current));
                }
            });
        }
        dialog.setContentView(body);
        dialog.show();
    }

    private void showScopeSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Search source");
        scroll.addView(body);

        String[][] values = {
                {"global", "Global Reddit"},
                {"subscribed", "Joined subreddits"},
                {"favorites", "Favorites / Saved"},
                {"collector", "Collector · current app collection"}
        };
        for (String[] pair : values) {
            Button b = sheetButton(pair[1] + (searchScope.equals(pair[0]) ? "  ✓" : ""));
            body.addView(b, sectionButtonParams());
            b.setOnClickListener(v -> {
                searchScope = pair[0];
                prefs.edit().putString("searchScope", searchScope).apply();
                dialog.dismiss();
                if (searchScope.equals("subscribed") && joinedSubredditSnapshot().isEmpty()
                        && !username.isEmpty()) {
                    setStatus("Refreshing joined subreddits…", true);
                    loadSubscriptions(() -> {
                        if (!query.isEmpty() && screen == Screen.SEARCH
                                && searchScope.equals("subscribed")) {
                            loadSearchInternal();
                        }
                    });
                } else if (!query.isEmpty()) {
                    loadSearchInternal();
                }
                updateChrome();
            });
        }

        if (!searchCategoryCommunities.isEmpty()) {
            Button categorySource = sheetButton(
                    "Category · " + searchCategoryName
                    + (searchScope.equals("category") ? "  ✓" : ""));
            body.addView(categorySource, sectionButtonParams());
            categorySource.setOnClickListener(v -> {
                searchScope = "category";
                dialog.dismiss();
                if (!query.isEmpty()) loadSearchInternal();
                updateChrome();
            });
        }

        TextView subTitle = sectionTitle("Subreddit search");
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        stp.topMargin = dp(16);
        body.addView(subTitle, stp);

        EditText subredditInput = new EditText(this);
        subredditInput.setSingleLine(true);
        subredditInput.setHint("Subreddit name");
        subredditInput.setText(searchSubreddit);
        subredditInput.setTextColor(Color.WHITE);
        subredditInput.setHintTextColor(0xFF8E8E8E);
        subredditInput.setTextSize(14);
        subredditInput.setPadding(dp(12), 0, dp(12), 0);
        subredditInput.setBackground(rounded(0xE51A1A1A, 14));
        body.addView(subredditInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        Button subredditButton = sheetButton(
                searchSubreddit.isEmpty()
                        ? "Use subreddit"
                        : "Subreddit · r/" + searchSubreddit
                        + (searchScope.equals("subreddit") ? "  ✓" : ""));
        body.addView(subredditButton, sectionButtonParams());
        subredditButton.setOnClickListener(v -> {
            String target = cleanSubredditName(subredditInput.getText().toString());
            if (target.isEmpty()) {
                subredditInput.requestFocus();
                return;
            }
            searchSubreddit = target;
            searchScope = "subreddit";
            prefs.edit()
                    .putString("searchScope", searchScope)
                    .putString("searchSubreddit", searchSubreddit)
                    .apply();
            dialog.dismiss();
            if (!query.isEmpty()) loadSearchInternal();
            updateChrome();
        });

        dialog.setContentView(scroll);
        dialog.show();
    }

    private String cleanSubredditName(String value) {
        if (value == null) return "";
        String clean = value.trim();
        if (clean.length() >= 2
                && (clean.charAt(0) == 'r' || clean.charAt(0) == 'R')
                && clean.charAt(1) == '/') clean = clean.substring(2);

        // Equivalent ASCII whitelist without compiling a regex for every post.
        StringBuilder filtered = null;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            boolean valid = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '_';
            if (valid) {
                if (filtered != null) filtered.append(c);
            } else if (filtered == null) {
                filtered = new StringBuilder(clean.length());
                filtered.append(clean, 0, i);
            }
        }
        return filtered == null ? clean : filtered.toString();
    }

    private String searchScopeDescription() {
        if (searchScope.equals("subscribed")) return "joined subreddits";
        if (searchScope.equals("favorites")) return "Favorites";
        if (searchScope.equals("collector")) return "Collector";
        if (searchScope.equals("category")) {
            return searchCategoryName.isEmpty() ? "a category" : searchCategoryName;
        }
        if (searchScope.equals("subreddit")) {
            return searchSubreddit.isEmpty() ? "a subreddit" : "r/" + searchSubreddit;
        }
        return "global Reddit";
    }

    private String searchScopeLabel() {
        if (searchScope.equals("subscribed")) return "Joined";
        if (searchScope.equals("favorites")) return "Saved";
        if (searchScope.equals("collector")) return "Collector";
        if (searchScope.equals("category")) {
            return searchCategoryName.isEmpty() ? "Category" : searchCategoryName;
        }
        if (searchScope.equals("subreddit")) {
            return searchSubreddit.isEmpty() ? "Subreddit" : "r/" + searchSubreddit;
        }
        return "Global";
    }

    private void loadHiddenPostsView() {
        loading = false;
        favoritesLoading = false;
        accountView.setVisibility(View.GONE);
        applyLayoutVisibility();
        ArrayList<RedditPost> items = new ArrayList<>();
        for (RedditPost post : readHideStore.loadRecent(1000)) {
            if (post != null && matchesMedia(post)) items.add(post);
        }
        applyFavoriteOrdering(items);
        replacePosts(items);
        if (items.isEmpty()) {
            setStatus("No locally hidden posts.", false);
        } else if (hiddenPosts.size() > 1000) {
            setStatus("Showing the 1,000 most recent hidden posts of " + hiddenPosts.size() + ".", false);
        } else {
            hideStatus();
        }
        updateChrome();
        restorePendingPosition();
    }

private void markVisiblePostRead(int position) {
        if (!layoutMode.equals("fullscreen")
                || screen == Screen.ACCOUNT
                || screen == Screen.FAVORITES) return;
        RedditPost current = postAdapter.getPost(position);
        if (current == null || current.id == null || current.id.isEmpty()) return;
        catalogSessionRead(current);
    }

private void setFullscreenReadBaseline(int position) {
        RedditPost current = postAdapter.getPost(position);
        if (current == null || current.id == null || current.id.isEmpty()) {
            lastFullscreenPostId = "";
            return;
        }
        lastFullscreenPostId = current.id;
    }



private void trackFullscreenVisit(int position) {
        RedditPost current = postAdapter.getPost(position);
        if (current == null || current.id == null || current.id.isEmpty()) return;
        String currentId = current.id;

        if (lastFullscreenPostId.isEmpty()) {
            lastFullscreenPostId = currentId;
            return;
        }
        if (barePostId(lastFullscreenPostId).equals(barePostId(currentId))) return;

        RedditPost previous = null;
        for (RedditPost candidate : postAdapter.getPosts()) {
            if (candidate != null
                    && barePostId(lastFullscreenPostId).equals(barePostId(candidate.id))) {
                previous = candidate;
                break;
            }
        }

        // Persist the page just exited; otherwise an app ANR/process kill
        // before the next subreddit boundary loses the read/hide history.
        // Keep it in the visible pager so swiping remains undisturbed.
        if (previous != null) {
            persistViewedPost(previous);
            showReadUndoHud(previous);
        }
        lastFullscreenPostId = currentId;
    }

    private void catalogSessionRead(RedditPost post) {
        if (post == null || post.id == null || post.id.isEmpty()) return;
        if (post.saved || savedContainsPostId(post.id)) return;

        String key = barePostId(post.id);
        if (!key.isEmpty()) sessionReadCatalog.put(key, post);

        String mediaKey = canonicalMediaKey(post);
        if (!mediaKey.isEmpty()) sessionReadMediaKeys.add(mediaKey);
    }

    private void showReadUndoHud(RedditPost post) {
        if (readUndoHud == null || post == null || post.id == null || post.id.isEmpty()) return;
        lastUndoReadPost = post;
        readUndoHud.setText("Didn't view the last post? Tap to unhide");
        readUndoHud.setVisibility(View.VISIBLE);
        readUndoHud.bringToFront();
    }

    private void clearReadUndoHud() {
        lastUndoReadPost = null;
        if (readUndoHud != null) readUndoHud.setVisibility(View.GONE);
    }

    private void undoLastReadClassification() {
        RedditPost post = lastUndoReadPost;
        if (post == null || post.id == null || post.id.isEmpty()) {
            clearReadUndoHud();
            return;
        }

        String bare = barePostId(post.id);
        if (!bare.isEmpty()) sessionReadCatalog.remove(bare);
        String mediaKey = canonicalMediaKey(post);
        if (!mediaKey.isEmpty()) sessionReadMediaKeys.remove(mediaKey);
        streamReadTracker.forget(post.id);
        if (streamPendingReadPost != null && post.id.equals(streamPendingReadPost.id)) {
            streamPendingReadPost = null;
        }

        // If this post was already hidden from a previous committed session,
        // undo should restore that persistent classification too.
        if (hiddenContainsPostId(post.id) || hiddenContainsMedia(post)) {
            hiddenPosts.remove(post.id);
            hiddenPosts.remove(bare);
            hiddenPosts.remove("t3_" + bare);
            if (!mediaKey.isEmpty()) hiddenMediaKeys.remove(mediaKey);
            readHideStore.deleteAsync(post.id);
        }

        // Let the post become eligible for a later feed/random fetch. Do not
        // force it back into the current pager immediately; that gives failed
        // media time to become available before it cycles around again.
        feedSeenPostIds.remove(canonicalPostKey(post));
        homeRandomSeenPostIds.remove(canonicalPostKey(post));
        multiSubredditSeenPostIds.remove(canonicalPostKey(post));

        readUndoHud.setText("Unhidden · it can return later");
        lastUndoReadPost = null;
        if (root != null) root.postDelayed(() -> {
            if (readUndoHud != null && lastUndoReadPost == null) {
                readUndoHud.setVisibility(View.GONE);
            }
        }, 1100L);
    }

    private void persistViewedPost(RedditPost post) {
        if (post == null || post.id == null || post.id.isEmpty()
                || post.saved || savedContainsPostId(post.id)) return;
        String bare = barePostId(post.id);
        if (!bare.isEmpty()) sessionReadCatalog.remove(bare);
        String mediaKey = canonicalMediaKey(post);
        if (!hiddenContainsPostId(post.id)) hiddenPosts.put(post.id, post);
        if (!mediaKey.isEmpty()) hiddenMediaKeys.add(mediaKey);
        // Serialized on the ReadHideStore database executor, never the UI.
        readHideStore.hideAsync(post, mediaKey);
    }

    private void commitSessionReadCatalog() {
        clearReadUndoHud();
        if (!sessionReadCatalog.isEmpty()) {
            for (RedditPost post : new ArrayList<>(sessionReadCatalog.values())) {
                persistViewedPost(post);
            }
        }

        sessionReadCatalog.clear();
        sessionReadMediaKeys.clear();
        trimHiddenPostCache();
        lastFullscreenPostId = "";
        fullscreenUserGesture = false;
        pendingUserFullscreenPosition = -1;
    }



    private void restoreHiddenPost(RedditPost post) {
        if (post == null || post.id == null || post.id.isEmpty()) return;
        streamReadTracker.forget(post.id);
        if (streamPendingReadPost != null && post.id.equals(streamPendingReadPost.id)) {
            streamPendingReadPost = null;
        }
        hiddenPosts.remove(post.id);
        String mediaKey = canonicalMediaKey(post);
        if (!mediaKey.isEmpty()) hiddenMediaKeys.remove(mediaKey);
        feedSeenPostIds.remove(canonicalPostKey(post));
        readHideStore.deleteAsync(post.id);
        if (showingHiddenLibrary()) loadHiddenPostsView();
        else reloadCurrent();
    }

    private void loadReadHideState() {
        hiddenPosts.clear();
        hiddenMediaKeys.clear();
        try {
            // One-time migration from the old giant SharedPreferences JSON. For a
            // very large legacy value, scan IDs directly instead of constructing a
            // JSONArray/JSONObject graph and duplicating tens of MB on the heap.
            String legacy = prefs.getString("hiddenPosts", "");
            if (legacy != null && !legacy.isEmpty() && !legacy.equals("[]")) {
                LinkedHashSet<String> legacyIds = scanLegacyHiddenIds(legacy);
                if (legacy.length() <= 2_000_000) {
                    ArrayList<RedditPost> legacyPosts = new ArrayList<>();
                    try {
                        JSONArray hidden = new JSONArray(legacy);
                        for (int i = 0; i < hidden.length(); i++) {
                            RedditPost post = postFromJson(hidden.optJSONObject(i));
                            if (post != null && post.id != null && !post.id.isEmpty()) {
                                legacyPosts.add(post);
                            }
                        }
                    } catch (Exception ignored) {}
                    readHideStore.importPosts(legacyPosts);
                }
                readHideStore.importIds(legacyIds);
                // commit() is intentional for the one-time migration so the huge
                // legacy string is removed from the in-memory preference map now.
                prefs.edit()
                        .remove("hiddenPosts")
                        .remove("pendingReadPosts")
                        .commit();
            } else {
                prefs.edit().remove("pendingReadPosts").apply();
            }

            for (String id : readHideStore.loadIds()) {
                if (id != null && !id.isEmpty()) hiddenPosts.put(id, null);
            }
            hiddenMediaKeys.addAll(readHideStore.loadMediaKeys());
            for (RedditPost post : readHideStore.loadRecent(400)) {
                if (post != null && post.id != null && !post.id.isEmpty()) {
                    hiddenPosts.put(post.id, post);
                }
            }
            trimHiddenPostCache();
        } catch (Exception ignored) {
            prefs.edit().remove("hiddenPosts").remove("pendingReadPosts").apply();
        }
    }

    private LinkedHashSet<String> scanLegacyHiddenIds(String legacy) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (legacy == null || legacy.isEmpty()) return ids;
        final String marker = "\"id\":\"";
        int from = 0;
        while (from < legacy.length()) {
            int start = legacy.indexOf(marker, from);
            if (start < 0) break;
            start += marker.length();
            int end = legacy.indexOf('"', start);
            if (end < 0) break;
            String id = legacy.substring(start, end);
            if (!id.isEmpty()) ids.add(id);
            from = end + 1;
        }
        return ids;
    }

    private void trimHiddenPostCache() {
        int materialized = 0;
        for (RedditPost post : hiddenPosts.values()) if (post != null) materialized++;
        if (materialized <= 400) return;
        for (Map.Entry<String, RedditPost> entry : hiddenPosts.entrySet()) {
            if (materialized <= 400) break;
            if (entry.getValue() != null) {
                entry.setValue(null);
                materialized--;
            }
        }
    }

    private void saveReadHideState() {
        // v3.8.9 intentionally never serializes the full hidden library. Each hide
        // or restore is persisted incrementally by ReadHideStore.
        prefs.edit().remove("hiddenPosts").remove("pendingReadPosts").apply();
        trimHiddenPostCache();
    }

    private JSONObject postToJson(RedditPost post) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", post.id);
        o.put("title", post.title);
        o.put("author", post.author);
        o.put("subreddit", post.subreddit);
        o.put("permalink", post.permalink);
        o.put("sourceUrl", post.sourceUrl);
        o.put("score", post.score);
        o.put("comments", post.comments);
        o.put("createdUtc", post.createdUtc);
        o.put("saved", post.saved);
        o.put("nsfw", post.nsfw);
        o.put("mediaKind", post.mediaKind.name());
        JSONArray images = new JSONArray();
        for (String url : post.imageUrls) images.put(url);
        o.put("imageUrls", images);
        o.put("videoUrl", post.videoUrl);
        o.put("posterUrl", post.posterUrl);
        o.put("mediaWidth", post.mediaWidth);
        o.put("mediaHeight", post.mediaHeight);
        o.put("searchMetadata", post.searchMetadata == null ? "" : post.searchMetadata);
        return o;
    }

    private RedditPost postFromJson(JSONObject o) {
        if (o == null) return null;
        try {
            ArrayList<String> images = new ArrayList<>();
            JSONArray imageArray = o.optJSONArray("imageUrls");
            if (imageArray != null) {
                for (int i = 0; i < imageArray.length(); i++) {
                    String url = imageArray.optString(i, "");
                    if (!url.isEmpty()) images.add(url);
                }
            }
            RedditPost.MediaKind kind = RedditPost.MediaKind.valueOf(
                    o.optString("mediaKind", RedditPost.MediaKind.IMAGE.name()));
            RedditPost post = new RedditPost(
                    o.optString("id", ""),
                    o.optString("title", ""),
                    o.optString("author", ""),
                    o.optString("subreddit", ""),
                    o.optString("permalink", ""),
                    o.optString("sourceUrl", ""),
                    o.optInt("score", 0),
                    o.optInt("comments", 0),
                    o.optLong("createdUtc", 0L),
                    o.optBoolean("saved", false),
                    o.optBoolean("nsfw", false),
                    kind,
                    images,
                    o.optString("videoUrl", ""),
                    o.optString("posterUrl", ""),
                    o.optInt("mediaWidth", 0),
                    o.optInt("mediaHeight", 0));
            post.searchMetadata = o.optString("searchMetadata", "");
            return post;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void armFeedRecoveryWatchdog() {
        if (root == null || screen != Screen.HOME) return;
        final int token = ++feedRecoveryToken;
        final int baselineCount = postAdapter == null ? 0 : postAdapter.getItemCount();
        final int baselinePosition = pager == null ? 0 : pager.getCurrentItem();
        final String baselineContext = context + "|" + (subreddit == null ? "" : subreddit);
        if (feedRecoveryRunnable != null) root.removeCallbacks(feedRecoveryRunnable);

        feedRecoveryRunnable = () -> {
            if (token != feedRecoveryToken || screen != Screen.HOME) return;
            String currentContext = context + "|" + (subreddit == null ? "" : subreddit);
            if (!baselineContext.equals(currentContext)) return;

            int currentCount = postAdapter == null ? 0 : postAdapter.getItemCount();
            int currentPosition = pager == null ? 0 : pager.getCurrentItem();
            boolean grew = currentCount > baselineCount;
            boolean nearEnd = currentCount == 0
                    || currentPosition >= Math.max(0, currentCount - 3)
                    || baselinePosition >= Math.max(0, baselineCount - 3);

            // Existing rows are not proof of a healthy feed. What matters here is
            // whether the feed made forward progress after a refill/reset request.
            if (grew || !nearEnd) {
                noteFeedContentAvailable();
                return;
            }

            if (!feedReservoir.isEmpty()) {
                drainFeedReservoir();
                noteFeedContentAvailable();
                return;
            }

            boolean supplementalRunning = archivePrefetchRunning
                    || scrolllerPrefetchRunning
                    || historicalPrefetchRunning
                    || topAllArchiveRunning;
            if (supplementalRunning && !feedRecoveryRetried) {
                feedRecoveryRetried = true;
                if (recoveryHud != null) {
                    recoveryHud.setText("Loading more posts…");
                    recoveryHud.setVisibility(View.VISIBLE);
                    recoveryHud.bringToFront();
                }
                armFeedRecoveryWatchdog();
                return;
            }

            setFullscreenChrome(true);
            if (recoveryHud != null) {
                recoveryHud.setVisibility(View.VISIBLE);
                recoveryHud.bringToFront();
            }

            // Never enter an automatic reset loop: a rejected/empty feed can
            // otherwise repeatedly clear the pager and queue more requests.
            feedRecoveryRetried = true;
            loading = false;
            feedLoading = false;
            if (recoveryHud != null) {
                recoveryHud.setText("Feed stalled · Tap to retry");
            }
        };
        root.postDelayed(feedRecoveryRunnable, 24000L);
    }

    private void recoverStalledFeed(boolean userRequested) {
        if (screen != Screen.HOME) return;
        if (userRequested) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastManualFeedRecoveryAtMs < 3000L) return;
            lastManualFeedRecoveryAtMs = now;
            if (feedLoading) return;
        }
        clearReadUndoHud();

        if (context.equals("subreddit") && subreddit != null && !subreddit.isEmpty()) {
            hydrateSubredditCache(subreddit);
            if (!pullPushPrefetchRunning) pullPushPrefetchDone = false;
            prefetchPullPushSubredditIfNeeded();
        }

        if (engine == null || !engine.isReady()) {
            hardResetRedditTransport();
            return;
        }

        if (context.equals("subreddit") && subreddit != null && !subreddit.isEmpty()) {
            loading = false;
            feedLoading = false;
            if (!historicalPrefetchRunning) historicalPrefetchDone = false;
            if (sort.equals("random")) {
                if (!archivePrefetchRunning) archivePrefetchDone = false;
                if (!scrolllerPrefetchRunning) scrolllerPrefetchDone = false;
            }

            if (recoveryHud != null) {
                recoveryHud.setText("Loading more posts…");
                recoveryHud.setVisibility(View.VISIBLE);
                recoveryHud.bringToFront();
            }

            prefetchSubredditReservoir();
            if (after != null && !after.isEmpty() && !feedLoading) loadFeed(false);
            armFeedRecoveryWatchdog();
            return;
        }

        cancelObsoleteRedditRequests();
        loadFeed(true);
    }

    private void noteFeedContentAvailable() {
        feedRecoveryRetried = false;
        feedRecoveryToken++;
        if (root != null && feedRecoveryRunnable != null) root.removeCallbacks(feedRecoveryRunnable);
        feedRecoveryRunnable = null;
        if (recoveryHud != null) {
            recoveryHud.setText("Feed stalled · Tap to recover");
            recoveryHud.setVisibility(View.GONE);
        }
    }

    private void resetCurrentSubredditFeed() {
        if (screen != Screen.HOME || !context.equals("subreddit")
                || subreddit == null || subreddit.isEmpty()) return;

        cancelObsoleteRedditRequests();
        // Reset stays inside the same subreddit session. Keep the session-read
        // catalog in memory so already-viewed posts remain excluded from fresh
        // fetches, but do not persist the whole session yet.
        loading = false;
        feedRecoveryRetried = false;
        setFullscreenChrome(true);
        if (recoveryHud != null) recoveryHud.setVisibility(View.GONE);
        setStatus("Resetting r/" + subreddit + "…", true);
        loadFeed(true);
        armFeedRecoveryWatchdog();
    }

    private void scheduleFilterReload() {
        if (root == null) {
            reloadCurrent();
            return;
        }
        final int token = ++filterReloadToken;
        if (pendingFilterReload != null) root.removeCallbacks(pendingFilterReload);
        pendingFilterReload = () -> {
            if (token != filterReloadToken) return;
            pendingFilterReload = null;
            reloadCurrent();
        };
        root.postDelayed(pendingFilterReload, 180L);
    }

    private void reloadCurrent() {
        cancelObsoleteRedditRequests();
        updateChrome();
        if (screen == Screen.SEARCH) loadSearchInternal();
        else if (screen == Screen.FAVORITES) loadFavoritesInternal();
        else if (screen == Screen.USER) loadUserProfileInternal();
        else if (screen == Screen.HOME) loadFeed(true);
    }

    private void updateChrome() {
        if (topTitle == null) return;

        boolean searchMode = screen == Screen.SEARCH;
        boolean subredditSearchEntry = screen == Screen.HOME && context.equals("subreddit");
        topTitle.setVisibility(searchMode ? View.GONE : View.VISIBLE);
        searchInput.setVisibility(searchMode ? View.VISIBLE : View.GONE);
        searchGoButton.setVisibility(
                searchMode || subredditSearchEntry ? View.VISIBLE : View.GONE);
        searchGoButton.setText("Search");

        boolean subredditScreen = screen == Screen.HOME
                && context.equals("subreddit")
                && subreddit != null
                && !subreddit.isEmpty();
        subscribeButton.setVisibility(subredditScreen ? View.VISIBLE : View.GONE);
        if (subredditScreen) {
            boolean subscribed = subscriptionNames.contains(subreddit.toLowerCase(Locale.US));
            subscribeButton.setText(subscribed ? "Leave" : "Join");
        }

        String title;
        if (screen == Screen.FAVORITES) title = "Favorites";
        else if (screen == Screen.ACCOUNT) title = "Account";
        else if (screen == Screen.USER) title = "u/" + profileUser;
        else if (context.equals("subreddit")) title = "r/" + subreddit;
        else if (context.equals("quality")) title = "Quality";
        else title = context.equals("popular") ? "Popular" : "Home";
        topTitle.setText(title);

        applySystemInsets(systemTopPx, systemBottomPx);
        setFullscreenChrome(layoutMode.equals("grid") || fullscreenChromeVisible);
        updateSaveCommandState();
}

private void setFullscreenChrome(boolean visible) {
        fullscreenChromeVisible = visible;
        // Keep the top search bar visible only while composing a search;
        // remove it immediately once a search has been initiated.
        boolean showSearchTopBar = screen == Screen.SEARCH && (query == null || query.isEmpty());
        if (topBar != null) topBar.setVisibility(showSearchTopBar ? View.VISIBLE : View.GONE);
        // Navigation must stay visible if there is nothing to tap in the feed.
        boolean showBottom = !layoutMode.equals("fullscreen")
                || screen == Screen.ACCOUNT
                || (postAdapter != null && postAdapter.getItemCount() == 0)
                || visible;
        if (bottomBar != null) bottomBar.setVisibility(showBottom ? View.VISIBLE : View.GONE);
        if (compactMenuButton != null) compactMenuButton.setVisibility(View.GONE);
        if (postAdapter != null) postAdapter.setChromeVisible(visible);
        updateSaveCommandState();
    }



    private void toggleFullscreenChrome() {
        if (!layoutMode.equals("fullscreen") || screen == Screen.ACCOUNT) return;
        setFullscreenChrome(!fullscreenChromeVisible);
    }

    private void toggleSubredditSubscription() {
        if (screen != Screen.HOME || !context.equals("subreddit")
                || subreddit == null || subreddit.isEmpty()) return;

        if (username.isEmpty()) {
            openBrowser(
                    REDDIT + "/login/?dest=" + enc(REDDIT + "/r/" + subreddit + "/"),
                    BrowserPurpose.LOGIN);
            return;
        }

        final String target = subreddit;
        final String key = target.toLowerCase(Locale.US);
        final boolean currentlySubscribed = subscriptionNames.contains(key);

        subscribeButton.setEnabled(false);
        subscribeButton.setText(currentlySubscribed ? "Leaving…" : "Joining…");

        String body = "action=" + enc(currentlySubscribed ? "unsub" : "sub")
                + "&sr_name=" + enc(target)
                + "&uh=" + enc(modhash);
        engine.postForm("/api/subscribe", body, result -> {
            subscribeButton.setEnabled(true);
            if (!result.ok) {
                setStatus((currentlySubscribed ? "Unsubscribe" : "Subscribe")
                        + " failed: " + friendlyError(result), false);
                updateChrome();
                return;
            }

            if (currentlySubscribed) {
                subscriptionNames.remove(key);
                for (int i = subscriptions.size() - 1; i >= 0; i--) {
                    if (subscriptions.get(i).name.equalsIgnoreCase(target)) {
                        subscriptions.remove(i);
                    }
                }
            } else if (subscriptionNames.add(key)) {
                subscriptions.add(new Subscription(target, ""));
                subscriptions.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
            }
            joinedSnapshotDirty = true;

            setStatus((currentlySubscribed ? "Left r/" : "Joined r/") + target, false);
            updateChrome();
        });
    }

    private void openBrowser(String url, BrowserPurpose purpose) {
        browserPurpose = purpose;
        appLayer.setVisibility(View.GONE);
        browserBack.setVisibility(View.VISIBLE);
        sessionView.setVisibility(View.VISIBLE);
        sessionView.loadUrl(url);
    }

    private void closeBrowser() {
        browserPurpose = BrowserPurpose.NONE;
        browserBack.setVisibility(View.GONE);
        appLayer.setVisibility(View.VISIBLE);
        sessionView.loadUrl(REDDIT + "/");
    }

    @Override
    public void onOpenSubreddit(String subreddit) {
        openSubredditFeed(subreddit);
    }

    @Override
    public void onOpenUser(RedditPost post) {
        if (post == null) return;
        String author = post.author == null ? "" : post.author.trim();
        if (!isDeletedAuthorName(author)) {
            openUserProfile(author);
            return;
        }

        setStatus("Resolving deleted account from archive…", true);
        ArcticShiftClient.lookupPost(post.id, new ArcticShiftClient.LookupCallback() {
            @Override
            public void onComplete(JSONArray items) {
                String archivedAuthor = "";
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.optJSONObject(i);
                        if (item == null) continue;
                        String candidate = item.optString("author", "").trim();
                        if (!isDeletedAuthorName(candidate)) {
                            archivedAuthor = candidate;
                            break;
                        }
                    }
                }
                if (archivedAuthor.isEmpty()) {
                    setStatus("The archived post exists, but its original account identity is unavailable.", false);
                    return;
                }
                openUserProfile(archivedAuthor);
            }

            @Override
            public void onError(String error) {
                setStatus("Could not resolve the deleted account from archive: " + error, false);
            }
        });
    }

    private boolean isDeletedAuthorName(String value) {
        if (value == null) return true;
        String clean = value.trim().toLowerCase(Locale.US);
        return clean.isEmpty()
                || clean.equals("[deleted]")
                || clean.equals("deleted")
                || clean.equals("[removed]")
                || clean.equals("removed");
    }

    @Override
    public void onToggleChrome() {
        clearReadUndoHud();
        toggleFullscreenChrome();
    }

    @Override
    public void onMediaReady(RedditPost post) {
        if (post == null || post.id == null || post.id.isEmpty()) return;
        AppDiagnostics.record("media-ready", "kind=" + post.mediaKind);
        mediaFailedPostIds.remove(post.id);
        mediaReadyPostIds.add(post.id);
    }

    @Override
    public void onMediaFailed(RedditPost post) {
        if (post == null || post.id == null || post.id.isEmpty()) return;
        AppDiagnostics.record("media-failed", "kind=" + post.mediaKind);
        mediaReadyPostIds.remove(post.id);
        mediaFailedPostIds.add(post.id);
        // Failure remains uncertain until the user leaves the page. The swipe
        // path classifies it read by default but exposes a one-tap undo HUD.
    }

    @Override
    public void onRestoreHidden(RedditPost post) {
        restoreHiddenPost(post);
    }

    @Override
    public void onSave(RedditPost post) {
        if (post == null || post.id == null || post.id.isEmpty()) {
            setStatus("No current post to save.", false);
            return;
        }
        if (username.isEmpty()) {
            setStatus("Sign in to save posts.", false);
            openBrowser(
                    REDDIT + "/login/?dest=" + enc(REDDIT + "/"),
                    BrowserPurpose.LOGIN);
            return;
        }

        String bare = barePostId(post.id);
        boolean localOnlyId = bare.isEmpty();
        if (localOnlyId && (post.id == null || post.id.isEmpty())) {
            setStatus("This post does not have a valid ID.", false);
            return;
        }
        String fullname = localOnlyId ? post.id : ("t3_" + bare);
        boolean wasSaved = post.saved || savedContainsPostId(post.id);
        boolean targetSaved = !wasSaved;

        if (localOnlyId) {
            post.saved = targetSaved;
            if (targetSaved) {
                savedPostIds.add(post.id);
                if (feedCacheStore != null) {
                    feedCacheStore.cacheAsync(Collections.singletonList(post));
                }
                persistSavedPostIds();
                setStatus("Saved locally.", false);
            } else {
                savedPostIds.remove(post.id);
                persistSavedPostIds();
                setStatus("Removed from saved.", false);
            }
            updateSaveCommandState();
            return;
        }

        if (saveCommandButton != null) {
            saveCommandButton.setEnabled(false);
            saveCommandButton.setText(targetSaved ? "Saving…" : "Unsaving…");
        }

        String body = "id=" + enc(fullname) + "&uh=" + enc(modhash);
        engine.postForm(targetSaved ? "/api/save" : "/api/unsave", body, result -> {
            if (saveCommandButton != null) saveCommandButton.setEnabled(true);

            boolean savedLocallyOnly = false;
            if (!result.ok) {
                // Fall back to local save state when Reddit rejects /api/save (e.g. HTTP 403).
                savedLocallyOnly = true;
            }

            post.saved = targetSaved;
            if (targetSaved) {
                savedPostIds.add(post.id);
                savedPostIds.add(fullname);
                if (feedCacheStore != null) {
                    feedCacheStore.cacheAsync(Collections.singletonList(post));
                }
                sessionReadCatalog.remove(bare);
                String sessionMediaKey = canonicalMediaKey(post);
                if (!sessionMediaKey.isEmpty()) sessionReadMediaKeys.remove(sessionMediaKey);

                hiddenPosts.remove(post.id);
                hiddenPosts.remove(bare);
                hiddenPosts.remove(fullname);
                String mediaKey = canonicalMediaKey(post);
                if (!mediaKey.isEmpty()) hiddenMediaKeys.remove(mediaKey);
                readHideStore.deleteAsync(post.id);
                if (!fullname.equals(post.id)) readHideStore.deleteAsync(fullname);

                persistSavedPostIds();
                setStatus(savedLocallyOnly
                        ? "Saved locally (Reddit " + friendlyError(result) + ")."
                        : "Saved post.", false);
                updateSaveCommandState();

                if (showingHiddenLibrary()) {
                    loadHiddenPostsView();
                    return;
                }
                if (screen != Screen.FAVORITES) {
                    removeSavedFromUnread(post.id);
                    return;
                }
                postAdapter.refreshPost(post);
                return;
            }

            savedPostIds.remove(post.id);
            savedPostIds.remove(bare);
            savedPostIds.remove(fullname);
            feedSeenPostIds.remove(canonicalPostKey(post));
            persistSavedPostIds();
            setStatus("Unsaved post.", false);
            updateSaveCommandState();

            if (screen == Screen.FAVORITES && favoritesView.equals("saved")) {
                loadFavoritesInternal();
                return;
            }
            postAdapter.refreshPost(post);
        });
    }

    private void removeSavedFromUnread(String id) {
        if (id == null || id.isEmpty()) return;
        int previousPosition = pager != null ? pager.getCurrentItem() : 0;

        // A button-triggered removal is never allowed to masquerade as a swipe.
        fullscreenUserGesture = false;
        pendingUserFullscreenPosition = -1;
        lastFullscreenPostId = "";

        postAdapter.removePostById(id);
        gridAdapter.removePostById(id);

        int count = postAdapter.getItemCount();
        if (count <= 0) {
            setStatus("No unread media remains in this collection.", false);
            return;
        }

        int target = Math.max(0, Math.min(previousPosition, count - 1));
        pager.setCurrentItem(target, false);
        if (layoutMode.equals("grid")) {
            gridView.scrollToPosition(target);
        } else {
            setFullscreenReadBaseline(target);
            postAdapter.setActivePosition(target);
        }
        hideStatus();
    }

    @Override
    public void onComments(RedditPost post) {
        openBrowser(REDDIT + post.permalink, BrowserPurpose.COMMENTS);
    }

    @Override
    public void onShare(RedditPost post) {
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_TEXT, REDDIT + post.permalink);
        startActivity(Intent.createChooser(share, "Share Reddit post"));
    }

    @Override
    public void onOpenExternal(RedditPost post) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(post.sourceUrl)));
        } catch (Exception ignored) {}
    }

    @Override
    public void onMutedChanged(boolean muted) {
        this.muted = muted;
        prefs.edit().putBoolean("muted", muted).apply();
    }

    private void setStatus(String message, boolean spinning) {
        if (statusPanel == null || statusText == null) return;

        final int token = ++statusGeneration;
        if (root != null && statusDismissRunnable != null) {
            root.removeCallbacks(statusDismissRunnable);
        }

        // Never cover the feed with a loading card/spinner. The pager remains
        // interactive while network/archive/media work continues in the background.
        if (spinning) {
            progress.setVisibility(View.GONE);
            statusText.setText("");
            statusPanel.setVisibility(View.GONE);
            statusDismissRunnable = null;
            return;
        }

        String text = message == null ? "" : message.trim();
        if (text.isEmpty()) {
            hideStatus();
            return;
        }

        progress.setVisibility(View.GONE);
        statusText.setText(text);
        statusPanel.setVisibility(View.VISIBLE);
        if (text.startsWith("Reddit feed failed:")) Log.e(WEB_LOG_TAG, text);

        // Informational/error banners are self-clearing so a late successful
        // async result can never leave a stale failure message stuck on screen.
        statusDismissRunnable = () -> {
            if (token != statusGeneration || statusPanel == null) return;
            statusPanel.setVisibility(View.GONE);
            statusText.setText("");
            statusDismissRunnable = null;
        };
        long holdMs = text.startsWith("Reddit feed failed:") || text.startsWith("Random failed:")
                ? 20000L : 3500L;
        if (root != null) root.postDelayed(statusDismissRunnable, holdMs);
    }

    private void hideStatus() {
        statusGeneration++;
        if (root != null && statusDismissRunnable != null) {
            root.removeCallbacks(statusDismissRunnable);
        }
        statusDismissRunnable = null;
        if (progress != null) progress.setVisibility(View.GONE);
        if (statusText != null) statusText.setText("");
        if (statusPanel != null) statusPanel.setVisibility(View.GONE);
    }

    private void recordFeedFailure(String path, RedditSessionEngine.ApiResult result) {
        lastFeedFailurePath = path == null ? "" : path.split("\\?", 2)[0];
        lastFeedFailureStatus = result.status;
        lastFeedFailureDetail = friendlyError(result);
        AppDiagnostics.record("feed-request-failed", "HTTP=" + result.status);
        Log.e(WEB_LOG_TAG, "Feed request failed: " + lastFeedFailurePath
                + " status=" + lastFeedFailureStatus
                + " reason=" + lastFeedFailureDetail);
    }

    private String friendlyError(RedditSessionEngine.ApiResult result) {
        if (!result.error.isEmpty()) return result.error;
        if (result.status > 0) return "HTTP " + result.status;
        return "unknown error";
    }

    private Button addNavButton(String label, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextColor(Color.WHITE);
        button.setTextSize(10);
        button.setSingleLine(true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(2), 0, dp(2), 0);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setBackgroundColor(Color.TRANSPARENT);
        bottomBar.addView(button, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private Button topPill(String text) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setTextSize(11);
        button.setSingleLine(true);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setPadding(dp(5), 0, dp(5), 0);
        button.setBackground(rounded(0xD01B1B1B, 12));
        return button;
    }

    private LinearLayout.LayoutParams controlButtonParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(38), 1f);
        p.leftMargin = dp(3);
        p.rightMargin = dp(3);
        return p;
    }

    private LinearLayout sheetBody(String title) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(12), dp(14), dp(22));
        body.setBackgroundColor(0xFF111111);
        body.addView(sectionTitle(title));
        return body;
    }

    private TextView sectionTitle(String text) {
        TextView title = new TextView(this);
        title.setText(text);
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        title.setPadding(dp(4), dp(4), dp(4), dp(10));
        return title;
    }

    private TextView bodyText(String text) {
        TextView body = new TextView(this);
        body.setText(text);
        body.setTextColor(0xFF999999);
        body.setTextSize(13);
        body.setPadding(dp(4), dp(4), dp(4), dp(8));
        return body;
    }

    private Button sheetButton(String text) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setMinHeight(0);
        b.setBackground(rounded(0xFF1B1B1B, 13));
        return b;
    }

    private LinearLayout.LayoutParams sectionButtonParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        p.topMargin = dp(7);
        return p;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String enc(String value) {
        try {
            return URLEncoder.encode(
                    value == null ? "" : value,
                    StandardCharsets.UTF_8.toString());
        } catch (Exception ignored) {
            return value == null ? "" : value;
        }
    }

    private static String label(String value) {
        if (value == null || value.isEmpty()) return "";
        return value.substring(0, 1).toUpperCase(Locale.US) + value.substring(1);
    }

    @Override
    protected void onPause() {
        AppDiagnostics.record("lifecycle", "MainActivity.onPause");
        stopStreamReadSampling();
        // Persist the currently visible post and any pending page transitions
        // before the OS backgrounds/kills the process. No synchronous DB I/O.
        if (pager != null && postAdapter != null && layoutMode.equals("fullscreen")) {
            markVisiblePostRead(pager.getCurrentItem());
        }
        commitSessionReadCatalog();
        super.onPause();
        if (postAdapter != null) postAdapter.setActivePosition(-1);
    }

    @Override
    protected void onResume() {
        super.onResume();
        AppDiagnostics.record("lifecycle", "MainActivity.onResume");
        if (root != null) root.post(this::request120HzDisplay);
        if (postAdapter != null && pager != null && layoutMode.equals("fullscreen")) {
            postAdapter.setActivePosition(pager.getCurrentItem());
        }
        if (layoutMode.equals("grid")) startStreamReadSampling();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) request120HzDisplay();
    }

    private void request120HzDisplay() {
        // This is a preference, not a forced display mode. Some OEM window
        // implementations throw when refresh metadata is changed at startup.
        if (root == null || !root.isAttachedToWindow() || isFinishing() || isDestroyed()) {
            return;
        }
        try {
            WindowManager.LayoutParams params = getWindow().getAttributes();
            if (params.preferredDisplayModeId == 0
                    && Math.abs(params.preferredRefreshRate - REQUESTED_DISPLAY_HZ) < 0.01f) {
                return;
            }
            params.preferredDisplayModeId = 0;
            params.preferredRefreshRate = REQUESTED_DISPLAY_HZ;
            getWindow().setAttributes(params);
            AppDiagnostics.record("display", "requested window refresh Hz=" + REQUESTED_DISPLAY_HZ);
        } catch (RuntimeException displayError) {
            // Keep the already-working feed and Random loader usable even if
            // a vendor display policy refuses this window preference.
            AppDiagnostics.failure("display-120hz-rejected", displayError);
            Log.w(WEB_LOG_TAG, "120 Hz window preference was refused", displayError);
        }
    }

    @Override
    protected void onDestroy() {
        AppDiagnostics.record("lifecycle", "MainActivity.onDestroy");
        commitSessionReadCatalog();
        if (postAdapter != null) postAdapter.releaseAll();
        if (sessionView != null) sessionView.destroy();
        super.onDestroy();
    }

    private void handleBackNavigation() {
        if (browserPurpose != BrowserPurpose.NONE) {
            closeBrowser();
            return;
        }
        if (canReturnToStream()) {
            returnToStream();
            return;
        }

        boolean rootHome = screen == Screen.HOME
                && context.equals("home")
                && subreddit.isEmpty();
        if (!rootHome) {
            history.clear();
            navigateHome("home", false);
            return;
        }
        history.clear();

        // Only root Home can leave the app, and even there require confirmation.
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Exit Reddit Media?")
                .setMessage("There are no previous pages in this app history.")
                .setNegativeButton("Stay", null)
                .setPositiveButton("Exit", (dialog, which) -> moveTaskToBack(true))
                .show();
    }


private void installCompactNavigation() {
        if (compactMenuButton != null) return;
        if (topBar != null) topBar.setVisibility(View.GONE);
        if (bottomBar != null) bottomBar.setVisibility(View.GONE);
        compactMenuButton = new Button(this);
        compactMenuButton.setText("☰");
        compactMenuButton.setTextColor(Color.WHITE);
        compactMenuButton.setTextSize(20);
        compactMenuButton.setMinWidth(0);
        compactMenuButton.setMinHeight(0);
        compactMenuButton.setPadding(0, 0, 0, 0);
        compactMenuButton.setBackground(rounded(0xCC111111, 999));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END | Gravity.BOTTOM);
        p.rightMargin = dp(12);
        p.bottomMargin = systemBottomPx + dp(14);
        appLayer.addView(compactMenuButton, p);
        compactMenuButton.setOnClickListener(v -> showCompactMainMenu());
    }

    private void saveCurrentPostFromCommandBar() {
        RedditPost post = currentPagerPost();
        if (post == null || post.id == null || post.id.isEmpty()) {
            setStatus("No current post to save.", false);
            return;
        }
        onSave(post);
    }

    private void showSaveCommandSheet() {
        RedditPost post = currentPagerPost();
        String targetSubreddit = post != null ? cleanSubredditName(post.subreddit) : "";
        if (targetSubreddit.isEmpty()
                && screen == Screen.HOME
                && context.equals("subreddit")
                && subreddit != null) {
            targetSubreddit = cleanSubredditName(subreddit);
        }

        if (post == null && targetSubreddit.isEmpty()) {
            setStatus("Nothing here to save.", false);
            return;
        }

        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Save");

        if (post != null && post.id != null && !post.id.isEmpty()) {
            boolean saved = post.saved || savedContainsPostId(post.id);
            Button savePost = sheetButton(saved ? "Unsave post" : "Save post");
            body.addView(savePost, sectionButtonParams());
            savePost.setOnClickListener(v -> {
                dialog.dismiss();
                onSave(post);
            });
        }

        if (!targetSubreddit.isEmpty()) {
            final String target = targetSubreddit;
            boolean favorite = favoriteSubreddits.contains(target.toLowerCase(Locale.US));
            Button saveSubreddit = sheetButton(
                    (favorite ? "Remove saved subreddit" : "Save subreddit") + " · r/" + target);
            body.addView(saveSubreddit, sectionButtonParams());
            saveSubreddit.setOnClickListener(v -> {
                dialog.dismiss();
                toggleFavoriteSubreddit(target);
            });
        }

        dialog.setContentView(body);
        dialog.show();
    }

    private void updateSaveCommandState() {
        if (saveCommandButton == null) return;
        RedditPost post = currentPagerPost();
        boolean available = post != null && post.id != null && !post.id.isEmpty();
        saveCommandButton.setEnabled(available);
        saveCommandButton.setText("Save");
        saveCommandButton.setAlpha(available ? 1f : 0.45f);
    }

    private void showHomeCommandSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Home");
        scroll.addView(body);

        if (screen == Screen.HOME && context.equals("subreddit")
                && subreddit != null && !subreddit.isEmpty()) {
            String target = cleanSubredditName(subreddit);
            boolean subscribed = subscriptionNames.contains(target.toLowerCase(Locale.US));
            Button membership = sheetButton(
                    (subscribed ? "Leave subreddit" : "Join subreddit") + " · r/" + target);
            if (subscribed) membership.setTextColor(0xFFFFB0B0);
            body.addView(membership, sectionButtonParams());
            membership.setOnClickListener(v -> {
                dialog.dismiss();
                toggleSubredditSubscription();
            });

            boolean favorite = favoriteSubreddits.contains(target.toLowerCase(Locale.US));
            Button saveSubreddit = sheetButton(
                    (favorite ? "Remove saved subreddit" : "Save subreddit") + " · r/" + target);
            body.addView(saveSubreddit, sectionButtonParams());
            saveSubreddit.setOnClickListener(v -> {
                dialog.dismiss();
                toggleFavoriteSubreddit(target);
            });

            Button resetSubreddit = sheetButton("Reset subreddit · r/" + target);
            body.addView(resetSubreddit, sectionButtonParams());
            resetSubreddit.setOnClickListener(v -> {
                dialog.dismiss();
                resetCurrentSubredditFeed();
            });
        }

        Button home = sheetButton("Go to Home");
        body.addView(home, sectionButtonParams());
        home.setOnClickListener(v -> {
            dialog.dismiss();
            history.clear();
            navigateHome("home", false);
        });

        AutoCompleteTextView input = new AutoCompleteTextView(this);
        input.setSingleLine(true);
        input.setHint("Search posts or open a subreddit");
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0xFF888888);
        input.setThreshold(0);
        body.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        installCommunityAutocomplete(input);

        Button search = sheetButton("Search media");
        Button openSubreddit = sheetButton("Open as subreddit");
        body.addView(search, sectionButtonParams());
        body.addView(openSubreddit, sectionButtonParams());
        search.setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) return;
            dialog.dismiss();
            runMenuSearch(value, "global", "");
        });
        openSubreddit.setOnClickListener(v -> {
            String value = cleanSubredditName(input.getText().toString());
            if (value.isEmpty()) return;
            dialog.dismiss();
            openSubredditFeed(value);
        });

        Button categories = sheetButton("Browse categories");
        body.addView(categories, sectionButtonParams());
        categories.setOnClickListener(v -> { dialog.dismiss(); showCategoryRoot(); });

        addCommunitySection(body, "Favorites", favoriteSubreddits, true);
        LinkedHashSet<String> subscribedNames = new LinkedHashSet<>();
        for (Subscription sub : subscriptions) {
            if (sub == null) continue;
            String clean = cleanSubredditName(sub.name);
            if (!clean.isEmpty()) subscribedNames.add(clean);
        }
        addCommunitySection(body, "Subscribed", subscribedNames, false);

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showViewCommandSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("View");
        Button sortMenu = sheetButton("Sort · " + label(sort));
        Button mediaMenu = sheetButton("Media · " + (media.equals("all") ? "All"
                : media.equals("image") ? "Images"
                : media.equals("album") ? "Albums" : "GIFs / Video"));
        Button filterMenu = sheetButton("Filter");
        Button contentMenu = sheetButton("Content · " + ContentTaxonomy.label(peopleFilterMask));
        Button viewedMenu = sheetButton("Viewed · " + (showViewedPosts ? "Include viewed" : "Unread only"));
        body.addView(sortMenu, sectionButtonParams());
        body.addView(mediaMenu, sectionButtonParams());
        body.addView(filterMenu, sectionButtonParams());
        body.addView(contentMenu, sectionButtonParams());
        body.addView(viewedMenu, sectionButtonParams());
        sortMenu.setOnClickListener(v -> { dialog.dismiss(); showSortSheet(); });
        mediaMenu.setOnClickListener(v -> { dialog.dismiss(); showMediaSheet(); });
        filterMenu.setOnClickListener(v -> { dialog.dismiss(); showViewFilterSheet(); });
        contentMenu.setOnClickListener(v -> { dialog.dismiss(); showPeopleFilterSheet(); });
        viewedMenu.setOnClickListener(v -> { dialog.dismiss(); showViewedModeSheet(); });
        dialog.setContentView(body);
        dialog.show();
    }

    private void showViewedModeSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Viewed posts");
        Button unread = sheetButton((!showViewedPosts ? "✓ " : "") + "Unread only");
        Button all = sheetButton((showViewedPosts ? "✓ " : "") + "Include viewed");
        body.addView(unread, sectionButtonParams());
        body.addView(all, sectionButtonParams());
        unread.setOnClickListener(v -> {
            showViewedPosts = false;
            persistDiscoveryFilterPrefs();
            unread.setText("✓ Unread only");
            all.setText("Include viewed");
            scheduleFilterReload();
        });
        all.setOnClickListener(v -> {
            showViewedPosts = true;
            persistDiscoveryFilterPrefs();
            unread.setText("Unread only");
            all.setText("✓ Include viewed");
            scheduleFilterReload();
        });
        dialog.setContentView(body);
        dialog.show();
    }

    private void showViewFilterSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Filter");
        Button sources = sheetButton("Sources · " + sourceFilterLabel());
        Button joined = sheetButton("Subreddits · " + (joinedOnlyFilter ? "Joined only" : "Any"));
        Button video = sheetButton("Video length / quality");
        Button advanced = sheetButton("Communities / blocked creators");
        body.addView(sources, sectionButtonParams());
        body.addView(joined, sectionButtonParams());
        body.addView(video, sectionButtonParams());
        body.addView(advanced, sectionButtonParams());
        sources.setOnClickListener(v -> { dialog.dismiss(); showSourceFilterSheet(); });
        joined.setOnClickListener(v -> {
            joinedOnlyFilter = !joinedOnlyFilter;
            persistDiscoveryFilterPrefs();
            joined.setText("Subreddits · " + (joinedOnlyFilter ? "Joined only" : "Any"));
            if (joinedOnlyFilter && joinedSubredditSnapshot().isEmpty() && !username.isEmpty()) {
                joined.setEnabled(false);
                joined.setText("Subreddits · Refreshing joined…");
                loadSubscriptions(() -> {
                    joined.setEnabled(true);
                    joined.setText("Subreddits · Joined only");
                    scheduleFilterReload();
                });
            } else {
                scheduleFilterReload();
            }
        });
        video.setOnClickListener(v -> { dialog.dismiss(); showVideoFilterSheet(); });
        advanced.setOnClickListener(v -> { dialog.dismiss(); showAdvancedDiscoveryFilterSheet(); });
        dialog.setContentView(body);
        dialog.show();
    }

    private void showCollectionsCommandSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Collections");
        Button saved = sheetButton("Saved posts");
        Button viewed = sheetButton("Viewed posts");
        Button subscribed = sheetButton("Subscribed subreddits");
        Button presets = sheetButton("Multi-subreddit presets");
        body.addView(saved, sectionButtonParams());
        body.addView(viewed, sectionButtonParams());
        body.addView(subscribed, sectionButtonParams());
        body.addView(presets, sectionButtonParams());
        saved.setOnClickListener(v -> {
            dialog.dismiss();
            favoritesView = "saved";
            loadFavorites();
        });
        viewed.setOnClickListener(v -> {
            dialog.dismiss();
            cancelObsoleteRedditRequests();
            commitSessionReadCatalog();
            if (screen != Screen.FAVORITES) pushCurrentState();
            favoritesView = "hidden";
            screen = Screen.FAVORITES;
            profileUser = "";
            updateChrome();
            loadHiddenPostsView();
        });
        subscribed.setOnClickListener(v -> {
            dialog.dismiss();
            if (username.isEmpty()) {
                refreshIdentity(() -> {
                    if (username.isEmpty()) {
                        openBrowser(REDDIT + "/login/?dest=" + enc(REDDIT + "/"),
                                BrowserPurpose.LOGIN);
                    } else {
                        loadSubscriptions(this::showSubscribedCollectionsSheet);
                    }
                });
            } else {
                loadSubscriptions(this::showSubscribedCollectionsSheet);
            }
        });
        presets.setOnClickListener(v -> { dialog.dismiss(); showPresetSubmenu(); });
        dialog.setContentView(body);
        dialog.show();
    }

    private void showSubscribedCollectionsSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Subscribed subreddits");
        scroll.addView(body);
        LinkedHashSet<String> subscribedNames = new LinkedHashSet<>();
        for (Subscription sub : subscriptions) {
            if (sub == null) continue;
            String clean = cleanSubredditName(sub.name);
            if (!clean.isEmpty()) subscribedNames.add(clean);
        }
        addCommunitySection(body, "Subscribed", subscribedNames, false);
        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showSettingsCommandSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Settings");
        Button account = sheetButton("Account");
        Button layout = sheetButton("Layout");
        Button cache = sheetButton("Media cache");
        Button diagnostics = sheetButton("Feed diagnostics");
        Button crashDump = sheetButton("Crash logs & diagnostic dump");
        body.addView(account, sectionButtonParams());
        body.addView(layout, sectionButtonParams());
        body.addView(cache, sectionButtonParams());
        body.addView(diagnostics, sectionButtonParams());
        body.addView(crashDump, sectionButtonParams());
        account.setOnClickListener(v -> { dialog.dismiss(); showAccount(); });
        layout.setOnClickListener(v -> { dialog.dismiss(); showLayoutSheet(); });
        cache.setOnClickListener(v -> { dialog.dismiss(); showCacheControlSheet(); });
        diagnostics.setOnClickListener(v -> { dialog.dismiss(); showFeedDiagnosticsSheet(); });
        crashDump.setOnClickListener(v -> { dialog.dismiss(); showCrashDiagnosticDumpSheet(); });
        dialog.setContentView(body);
        dialog.show();
    }

    private void showCompactMainMenu() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Menu · NSFW only");
        scroll.addView(body);

        String current = context.equals("subreddit") ? "r/" + subreddit
                : context.equals("multi") ? "Multi-subreddit preset"
                : screen == Screen.SEARCH ? "Search"
                : screen == Screen.FAVORITES ? "Library"
                : "Home";
        TextView where = new TextView(this);
        where.setText(current);
        where.setTextColor(0xFFBDBDBD);
        where.setTextSize(12);
        where.setPadding(dp(14), 0, dp(14), dp(10));
        body.addView(where);

        if (screen == Screen.HOME && context.equals("subreddit")
                && subreddit != null && !subreddit.isEmpty()) {
            boolean subscribed = subscriptionNames.contains(subreddit.toLowerCase(Locale.US));
            Button membership = sheetButton((subscribed ? "Leave / unsubscribe " : "Join / subscribe ")
                    + "r/" + subreddit);
            if (subscribed) membership.setTextColor(0xFFFFB0B0);
            body.addView(membership, sectionButtonParams());
            membership.setOnClickListener(v -> {
                dialog.dismiss();
                toggleSubredditSubscription();
            });
        }

        Button browse = sheetButton("Browse  ›");
        Button search = sheetButton("Search  ›");
        Button presets = sheetButton("Multi-subreddit presets  ›");
        Button library = sheetButton("Saved & hidden  ›");
        Button display = sheetButton("Display & filters  ›");
        Button account = sheetButton("Account  ›");
        body.addView(browse, sectionButtonParams());
        body.addView(search, sectionButtonParams());
        body.addView(presets, sectionButtonParams());
        body.addView(library, sectionButtonParams());
        body.addView(display, sectionButtonParams());
        body.addView(account, sectionButtonParams());
        browse.setOnClickListener(v -> { dialog.dismiss(); showBrowseSubmenu(); });
        search.setOnClickListener(v -> { dialog.dismiss(); showSearchSubmenu(); });
        presets.setOnClickListener(v -> { dialog.dismiss(); showPresetSubmenu(); });
        library.setOnClickListener(v -> { dialog.dismiss(); showLibrarySubmenu(); });
        display.setOnClickListener(v -> { dialog.dismiss(); showDisplaySubmenu(); });
        account.setOnClickListener(v -> { dialog.dismiss(); showAccount(); });

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showBrowseSubmenu() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Browse");
        scroll.addView(body);

        Button home = sheetButton("Browse all / Home");
        Button subredditButton = sheetButton("Find / open subreddit…");
        Button categories = sheetButton("NSFW categories…");
        body.addView(home, sectionButtonParams());
        body.addView(subredditButton, sectionButtonParams());
        body.addView(categories, sectionButtonParams());
        home.setOnClickListener(v -> { dialog.dismiss(); navigateHome("home", true); });
        subredditButton.setOnClickListener(v -> { dialog.dismiss(); showOpenSubredditSheet(); });
        categories.setOnClickListener(v -> { dialog.dismiss(); showCategoryRoot(); });

        if (screen == Screen.HOME && context.equals("subreddit")
                && subreddit != null && !subreddit.isEmpty()) {
            String target = subreddit;
            boolean subscribed = subscriptionNames.contains(target.toLowerCase(Locale.US));
            Button membership = sheetButton((subscribed ? "Leave / unsubscribe " : "Join / subscribe ")
                    + "r/" + target);
            if (subscribed) membership.setTextColor(0xFFFFB0B0);
            body.addView(membership, sectionButtonParams());
            membership.setOnClickListener(v -> { dialog.dismiss(); toggleSubredditSubscription(); });

            boolean favorite = favoriteSubreddits.contains(target.toLowerCase(Locale.US));
            Button favoriteButton = sheetButton((favorite ? "★ Remove favorite " : "☆ Favorite ")
                    + "r/" + target);
            body.addView(favoriteButton, sectionButtonParams());
            favoriteButton.setOnClickListener(v -> {
                dialog.dismiss();
                toggleFavoriteSubreddit(target);
            });
        }

        addCommunitySection(body, "Favorites", favoriteSubreddits, true);
        LinkedHashSet<String> subscribedNames = new LinkedHashSet<>();
        for (Subscription sub : subscriptions) {
            if (sub == null) continue;
            String clean = cleanSubredditName(sub.name);
            if (!clean.isEmpty()) subscribedNames.add(clean);
        }
        addCommunitySection(body, "Subscribed", subscribedNames, false);

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showOpenSubredditSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Find / open subreddit · NSFW posts only");
        scroll.addView(body);

        AutoCompleteTextView input = new AutoCompleteTextView(this);
        input.setSingleLine(true);
        input.setHint("Start typing a subreddit name");
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0xFF888888);
        input.setThreshold(0);
        body.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        installCommunityAutocomplete(input);

        Button open = sheetButton("Open subreddit");
        body.addView(open, sectionButtonParams());
        open.setOnClickListener(v -> {
            String value = cleanSubredditName(input.getText().toString());
            if (value.isEmpty()) return;
            dialog.dismiss();
            openSubredditFeed(value);
        });

        addCommunitySection(body, "Favorites", favoriteSubreddits, true);
        LinkedHashSet<String> subscribedNames = new LinkedHashSet<>();
        for (Subscription sub : subscriptions) {
            if (sub == null) continue;
            String clean = cleanSubredditName(sub.name);
            if (!clean.isEmpty()) subscribedNames.add(clean);
        }
        addCommunitySection(body, "Subscribed", subscribedNames, false);

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showSearchSubmenu() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Fuzzy search · NSFW only");
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("Title, subreddit, creator, flair…");
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0xFF888888);
        body.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        Button global = sheetButton("Search everywhere");
        body.addView(global, sectionButtonParams());
        global.setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) return;
            dialog.dismiss();
            runMenuSearch(value, "global", "");
        });
        if (context.equals("subreddit") && subreddit != null && !subreddit.isEmpty()) {
            Button current = sheetButton("Search current r/" + subreddit);
            body.addView(current, sectionButtonParams());
            current.setOnClickListener(v -> {
                String value = input.getText().toString().trim();
                if (value.isEmpty()) return;
                dialog.dismiss();
                runMenuSearch(value, "subreddit", subreddit);
            });
        }
        Button openSub = sheetButton("Find / change subreddit…");
        body.addView(openSub, sectionButtonParams());
        openSub.setOnClickListener(v -> { dialog.dismiss(); showOpenSubredditSheet(); });
        dialog.setContentView(body);
        dialog.show();
    }

    private void runMenuSearch(String value, String scope, String scopeSubreddit) {
        openSearchScreen();
        searchScope = scope;
        searchSubreddit = scopeSubreddit == null ? "" : scopeSubreddit;
        prefs.edit().putString("searchScope", searchScope)
                .putString("searchSubreddit", searchSubreddit).apply();
        searchInput.setText(value);
        beginSearch();
    }

    private void showPresetSubmenu() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Multi-subreddit presets");
        scroll.addView(body);
        Button create = sheetButton("＋ New preset");
        body.addView(create, sectionButtonParams());
        create.setOnClickListener(v -> { dialog.dismiss(); showCreatePresetSheet(); });

        if (subredditPresets.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No presets yet. Select two or more subreddits and save the group for later.");
            empty.setTextColor(0xFFAAAAAA);
            empty.setPadding(dp(14), dp(18), dp(14), dp(18));
            body.addView(empty);
        } else {
            for (Map.Entry<String, ArrayList<String>> entry : subredditPresets.entrySet()) {
                String name = entry.getKey();
                ArrayList<String> communities = new ArrayList<>(entry.getValue());
                Button open = sheetButton(name + " · " + communities.size() + " subreddits");
                body.addView(open, sectionButtonParams());
                open.setOnClickListener(v -> {
                    dialog.dismiss();
                    applyPresetFilterSnapshot(name);
                    openMultiSubredditFeed(name, communities);
                });
                Button remove = sheetButton("Remove preset: " + name);
                remove.setTextColor(0xFFFF9A9A);
                body.addView(remove, sectionButtonParams());
                remove.setOnClickListener(v -> {
                    subredditPresets.remove(name);
                    removePresetFilterSnapshot(name);
                    saveSubredditPresets();
                    dialog.dismiss();
                    showPresetSubmenu();
                });
            }
        }
        dialog.setContentView(scroll);
        dialog.show();
    }

    private void showCreatePresetSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("New multi-subreddit preset");
        scroll.addView(body);

        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Preset name");
        name.setTextColor(Color.WHITE);
        name.setHintTextColor(0xFF888888);
        body.addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));

        LinkedHashSet<String> selected = new LinkedHashSet<>();
        TextView count = new TextView(this);
        count.setText("0 selected · minimum 2");
        count.setTextColor(0xFFBDBDBD);
        count.setPadding(dp(14), dp(8), dp(14), dp(8));
        body.addView(count);

        EditText custom = new EditText(this);
        custom.setSingleLine(true);
        custom.setHint("Add subreddit name");
        custom.setTextColor(Color.WHITE);
        custom.setHintTextColor(0xFF888888);
        body.addView(custom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        Button addCustom = sheetButton("Add subreddit");
        body.addView(addCustom, sectionButtonParams());
        LinearLayout customList = new LinearLayout(this);
        customList.setOrientation(LinearLayout.VERTICAL);
        body.addView(customList);
        addCustom.setOnClickListener(v -> {
            String clean = cleanSubredditName(custom.getText().toString());
            if (clean.isEmpty()) return;
            String key = clean.toLowerCase(Locale.US);
            boolean exists = false;
            for (String item : selected) if (item.equalsIgnoreCase(clean)) { exists = true; break; }
            if (!exists) {
                selected.add(clean);
                CheckBox cb = new CheckBox(this);
                cb.setText("r/" + clean);
                cb.setTextColor(Color.WHITE);
                cb.setChecked(true);
                customList.addView(cb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
                cb.setOnCheckedChangeListener((buttonView, isChecked) -> {
                    if (isChecked) selected.add(clean); else selected.removeIf(s -> s.equalsIgnoreCase(clean));
                    count.setText(selected.size() + " selected · minimum 2");
                });
            }
            custom.setText("");
            count.setText(selected.size() + " selected · minimum 2");
        });

        TextView knownTitle = new TextView(this);
        knownTitle.setText("Known / subscribed communities");
        knownTitle.setTextColor(Color.WHITE);
        knownTitle.setTextSize(14);
        knownTitle.setPadding(dp(14), dp(18), dp(14), dp(8));
        body.addView(knownTitle);
        for (String community : knownNsfwSubreddits()) {
            CheckBox cb = new CheckBox(this);
            cb.setText("r/" + community);
            cb.setTextColor(Color.WHITE);
            cb.setChecked(false);
            body.addView(cb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
            cb.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (isChecked) selected.add(community); else selected.remove(community);
                count.setText(selected.size() + " selected · minimum 2");
            });
        }

        Button save = sheetButton("Save preset");
        body.addView(save, sectionButtonParams());
        save.setOnClickListener(v -> {
            String presetName = name.getText().toString().trim();
            if (presetName.isEmpty()) {
                android.widget.Toast.makeText(this, "Enter a preset name", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if (selected.size() < 2) {
                android.widget.Toast.makeText(this, "Select at least two subreddits", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            subredditPresets.put(presetName, new ArrayList<>(selected));
            saveSubredditPresets();
            savePresetFilterSnapshot(presetName);
            dialog.dismiss();
            openMultiSubredditFeed(presetName, new ArrayList<>(selected));
        });

        dialog.setContentView(scroll);
        dialog.show();
    }

    private void loadSubredditPresets() {
        subredditPresets.clear();
        if (prefs == null) return;
        String raw = prefs.getString("subredditPresetsV1", "");
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONObject root = new JSONObject(raw);
            JSONArray names = root.names();
            if (names == null) return;
            for (int i = 0; i < names.length(); i++) {
                String name = names.optString(i, "");
                JSONArray array = root.optJSONArray(name);
                if (name.isEmpty() || array == null) continue;
                ArrayList<String> values = new ArrayList<>();
                for (int j = 0; j < array.length(); j++) {
                    String clean = cleanSubredditName(array.optString(j, ""));
                    if (!clean.isEmpty() && !values.contains(clean)) values.add(clean);
                }
                if (values.size() >= 2) subredditPresets.put(name, values);
            }
        } catch (Exception ignored) {}
    }

    private void saveSubredditPresets() {
        if (prefs == null) return;
        try {
            JSONObject root = new JSONObject();
            for (Map.Entry<String, ArrayList<String>> entry : subredditPresets.entrySet()) {
                JSONArray array = new JSONArray();
                for (String community : entry.getValue()) array.put(community);
                root.put(entry.getKey(), array);
            }
            prefs.edit().putString("subredditPresetsV1", root.toString()).apply();
        } catch (Exception ignored) {}
    }

    private void openMultiSubredditFeed(String presetName, List<String> communities) {
        commitSessionReadCatalog();
        LinkedHashSet<String> clean = new LinkedHashSet<>();
        if (communities != null) {
            for (String community : communities) {
                String value = cleanSubredditName(community);
                if (!value.isEmpty()) clean.add(value);
            }
        }
        if (clean.size() < 2) return;
        history.clear();
        sort = "random";
        screen = Screen.HOME;
        context = "multi";
        subreddit = String.join("+", clean);
        query = "";
        profileUser = "";
        accountView.setVisibility(View.GONE);
        applyLayoutVisibility();
        updateChrome();
        setStatus((presetName == null || presetName.isEmpty() ? "Preset" : presetName)
                + " · " + clean.size() + " subreddits · NSFW only", true);
        loadFeed(true);
    }

    private void loadMultiSubredditFair(boolean reset) {
        if (!engine.isReady()) return;
        if (reset) cancelObsoleteRedditRequests();
        if (feedLoading && !reset) return;

        if (reset) {
            feedGeneration++;
            multiSubredditGeneration++;
            loading = false;
            after = "";
            multiSubredditRound.clear();
            multiSubredditRoundIndex = 0;
            multiSubredditSeenPostIds.clear();
            multiCheckedTotal = multiLiveFailures = multiArchiveAttempts = multiArchiveFailures = 0;
            multiFromCache = multiFromLive = multiFromArchive = 0;
            multiRejectedRead = multiRejectedOther = multiRejectedMedia = 0;
            multiPreferArchive = multiArchiveUnavailable = false;
            multiLastSource = "none";
            lastFeedFailurePath = "";
            lastFeedFailureStatus = 0;
            lastFeedFailureDetail = "";
            feedSeenPostIds.clear();
            feedSeenCursors.clear();
            deferredAppends.clear();
            deferredAppendScheduled = false;
            feedReservoir.clear();
            feedReservoirIds.clear();
            pullPushPrefetchRunning = false;
            pullPushPrefetchDone = false;
            pullPushBeforeUtc = 0L;
            replacePosts(new ArrayList<>());
            pager.setCurrentItem(0, false);
            setStatus("Preparing preset round…", true);
        }

        // An exhausted pass can be reshuffled on the next near-end refill.
        // Empty feeds still stop at the explicit bounded no-content checkpoint.
        if (multiSubredditRoundIndex >= multiSubredditRound.size()) {
            prepareMultiSubredditRound();
        }
        if (multiSubredditRound.isEmpty()) {
            loading = false;
            feedLoading = false;
            setStatus("This preset has no usable subreddits.", false);
            return;
        }

        final int feedGen = feedGeneration;
        final int multiGen = multiSubredditGeneration;
        multiSubredditRequestsThisLoad = 0;
        loading = true;
        feedLoading = true;
        if (reset) loadMultiCache(feedGen, multiGen);
        fetchMultiSubredditRoundNext(feedGen, multiGen);
    }

    private void prepareMultiSubredditRound() {
        multiSubredditRound.clear();
        multiSubredditRoundIndex = 0;
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String community : multiCommunities()) {
            String clean = cleanSubredditName(community);
            if (!clean.isEmpty()) unique.add(clean);
        }
        multiSubredditRound.addAll(unique);
        Collections.shuffle(multiSubredditRound);
    }

    private boolean multiSubredditContextValid(int feedGen, int multiGen) {
        return feedGen == feedGeneration
                && multiGen == multiSubredditGeneration
                && screen == Screen.HOME
                && context.equals("multi");
    }

    private void loadMultiCache(int feedGen, int multiGen) {
        if (feedCacheStore == null) return;
        HashSet<String> allowed = new HashSet<>();
        for (String community : multiSubredditRound) {
            String clean = cleanSubredditName(community).toLowerCase(Locale.US);
            if (!clean.isEmpty()) allowed.add(clean);
        }
        if (allowed.isEmpty()) return;
        feedCacheStore.searchSubredditsAsync(allowed, "", 500, cached -> {
            if (!multiSubredditContextValid(feedGen, multiGen) || cached == null) return;
            Collections.shuffle(cached);
            HashSet<String> usedCommunities = new HashSet<>();
            ArrayList<RedditPost> selected = new ArrayList<>();
            for (RedditPost post : cached) {
                if (selected.size() >= 24) break;
                if (post == null || !post.nsfw || !matchesMedia(post)) continue;
                String community = cleanSubredditName(post.subreddit).toLowerCase(Locale.US);
                if (!allowed.contains(community) || usedCommunities.contains(community)) continue;
                if (isReadHiddenForDiscovery(post) || isSavedForUnread(post)
                        || isContentBlocked(post)) continue;
                String key = canonicalPostKey(post);
                if (key.isEmpty() || !multiSubredditSeenPostIds.add(key)) continue;
                usedCommunities.add(community);
                feedSeenPostIds.add(key);
                selected.add(post);
            }
            if (!selected.isEmpty()) {
                multiFromCache += selected.size();
                multiLastSource = "local cache";
                appendUnique(selected);
                hideStatus();
                updateChrome();
            }
            AppDiagnostics.record("multi-cache", "selected=" + selected.size());
        });
    }

    private void finishMultiBatch(boolean allCommunitiesChecked) {
        loading = feedLoading = false;
        after = allCommunitiesChecked ? "multi-round-complete" : "multi-round-continue";
        if (postAdapter.getItemCount() == 0) {
            String reason = multiPreferArchive && multiArchiveUnavailable
                    ? "Live Reddit and archive unavailable"
                    : multiRejectedRead > 0 && !showViewedPosts
                    ? "No unread posts found; previously viewed posts excluded"
                    : multiRejectedOther > 0
                    ? "Loaded posts excluded by filters"
                    : "No eligible media returned by the checked communities";
            if (!allCommunitiesChecked
                    && multiCheckedTotal >= MultiFeedBatchPolicy.MAX_AUTO_EMPTY_CHECKS) {
                reason += "; use Refresh to sample another preset batch";
            }
            setStatus(reason + " · checked " + multiCheckedTotal + "/"
                    + multiSubredditRound.size() + " · live errors " + multiLiveFailures
                    + " · archive errors " + multiArchiveFailures, false);
        } else hideStatus();
        updateChrome();
        restorePendingPosition();
    }

    private void fetchMultiSubredditRoundNext(int feedGen, int multiGen) {
        if (!multiSubredditContextValid(feedGen, multiGen)) return;
        if (multiSubredditRoundIndex >= multiSubredditRound.size()) {
            finishMultiBatch(true);
            return;
        }
        if (multiSubredditRequestsThisLoad >= MultiFeedBatchPolicy.BATCH_SIZE) {
            if (MultiFeedBatchPolicy.continueEmptyBatch(postAdapter.getItemCount(),
                    multiCheckedTotal, multiSubredditRound.size(),
                    multiPreferArchive && multiArchiveUnavailable)) {
                loading = feedLoading = false;
                after = "multi-round-continue";
                setStatus("Checking more communities " + multiCheckedTotal + "/"
                        + multiSubredditRound.size() + "…", true);
                root.postDelayed(() -> {
                    if (multiSubredditContextValid(feedGen, multiGen)
                            && postAdapter.getItemCount() == 0 && !feedLoading) {
                        loadMultiSubredditFair(false);
                    }
                }, 650L);
                return;
            }
            finishMultiBatch(false);
            return;
        }

        final String target = multiSubredditRound.get(multiSubredditRoundIndex++);
        multiSubredditRequestsThisLoad++;
        multiCheckedTotal++;
        if (multiPreferArchive) {
            if (multiArchiveUnavailable) { finishMultiBatch(false); return; }
            fetchMultiArchive(target, feedGen, multiGen);
            return;
        }
        String path = singlePresetListingPath(target);
        engine.get(path, result -> {
            if (!multiSubredditContextValid(feedGen, multiGen)) return;
            if (!result.ok) {
                multiLiveFailures++;
                recordFeedFailure(path, result);
                if (result.status == 0 || result.status == 401 || result.status == 403
                        || result.status == 429) multiPreferArchive = true;
                fetchMultiArchive(target, feedGen, multiGen);
                return;
            }
            JSONObject root = result.jsonObject();
            JSONObject data = root != null ? root.optJSONObject("data") : null;
            JSONArray children = data != null ? data.optJSONArray("children") : null;
            if (children == null) {
                multiLiveFailures++;
                multiPreferArchive = true;
                AppDiagnostics.record("multi-invalid-listing", "missing children array");
                fetchMultiArchive(target, feedGen, multiGen);
                return;
            }
            appendMultiCandidate(children, false);
            advanceMulti(feedGen, multiGen);
        });
    }

    /** Randomly select one eligible result from each community, not every item. */
    private boolean appendMultiCandidate(JSONArray children, boolean archive) {
        if (children == null || children.length() == 0) return false;
        ArrayList<RedditPost> choices = new ArrayList<>();
        for (int i = 0; i < children.length(); i++) {
            JSONObject raw = children.optJSONObject(i);
            RedditPost post = archive
                    ? redditPostFromArcticArchive(raw) : RedditPost.fromChild(raw);
            if (post == null || !post.nsfw || !matchesMedia(post)) {
                multiRejectedMedia++; continue;
            }
            if (post.id == null || post.id.isEmpty()) continue;
            if (isReadHiddenForDiscovery(post) || isSavedForUnread(post)) {
                multiRejectedRead++; continue;
            }
            if (isContentBlocked(post)) {
                multiRejectedOther++; continue;
            }
            String key = canonicalPostKey(post);
            if (key.isEmpty() || multiSubredditSeenPostIds.contains(key)) continue;
            choices.add(post);
        }
        if (choices.isEmpty()) return false;
        Collections.shuffle(choices);
        RedditPost selected = choices.get(0);
        String key = canonicalPostKey(selected);
        if (!multiSubredditSeenPostIds.add(key)) return false;
        feedSeenPostIds.add(key);
        ArrayList<RedditPost> singleton = new ArrayList<>();
        singleton.add(selected);
        appendUnique(singleton);
        if (archive) multiFromArchive++; else multiFromLive++;
        multiLastSource = archive ? "Arctic Shift archive" : "Reddit live";
        hideStatus();
        AppDiagnostics.record("multi-post", "source=" + multiLastSource);
        return true;
    }

    private void fetchMultiArchive(String target, int feedGen, int multiGen) {
        if (!multiSubredditContextValid(feedGen, multiGen)) return;
        if (multiArchiveUnavailable) { advanceMulti(feedGen, multiGen); return; }
        multiArchiveAttempts++;
        final boolean[] selected = {false};
        ArcticShiftClient.crawlSubredditNsfw(target, 100, new ArcticShiftClient.CrawlCallback() {
            @Override public void onBatch(JSONArray items) {
                if (!multiSubredditContextValid(feedGen, multiGen) || selected[0]) return;
                selected[0] = appendMultiCandidate(items, true);
            }
            @Override public void onComplete() {
                if (multiSubredditContextValid(feedGen, multiGen)) advanceMulti(feedGen, multiGen);
            }
            @Override public void onError(String error) {
                if (!multiSubredditContextValid(feedGen, multiGen)) return;
                multiArchiveFailures++;
                AppDiagnostics.record("multi-archive-error", error == null ? "unknown" : error);
                if (multiArchiveFailures >= MultiFeedBatchPolicy.MAX_ARCHIVE_ERRORS)
                    multiArchiveUnavailable = true;
                advanceMulti(feedGen, multiGen);
            }
        });
    }

    private void advanceMulti(int feedGen, int multiGen) {
        if (!multiSubredditContextValid(feedGen, multiGen)) return;
        root.postDelayed(() -> fetchMultiSubredditRoundNext(feedGen, multiGen), 180L);
    }

    private String multiListingPath(String cursor) {
        String remoteSort = sort;
        if (remoteSort.equals("random") || remoteSort.equals("oldest")) remoteSort = "new";
        StringBuilder joined = new StringBuilder();
        String[] parts = subreddit == null ? new String[0] : subreddit.split("\\+");
        for (String part : parts) {
            String clean = cleanSubredditName(part);
            if (clean.isEmpty()) continue;
            if (joined.length() > 0) joined.append('+');
            joined.append(clean);
        }
        if (joined.length() == 0) return "/r/NSFW/new.json?limit=50&raw_json=1&show=all";
        String path = "/r/" + joined + "/" + remoteSort + ".json?limit=100&raw_json=1&show=all";
        if (remoteSort.equals("top")) path += "&t=" + enc(topTime);
        if (cursor != null && !cursor.isEmpty()) path += "&after=" + enc(cursor);
        return path;
    }

    private ArrayList<String> knownNsfwSubreddits() {
        LinkedHashMap<String, String> names = new LinkedHashMap<>();
        for (String[] row : CURATED_CATEGORY_ROWS) {
            if (row.length < 4 || !"NSFW".equals(row[0])) continue;
            for (String raw : row[3].split(",")) {
                String clean = cleanSubredditName(raw);
                if (!clean.isEmpty()) names.putIfAbsent(clean.toLowerCase(Locale.US), clean);
            }
        }
        for (ArrayList<String> preset : subredditPresets.values()) {
            for (String raw : preset) {
                String clean = cleanSubredditName(raw);
                if (!clean.isEmpty()) names.putIfAbsent(clean.toLowerCase(Locale.US), clean);
            }
        }
        for (Subscription sub : subscriptions) {
            if (sub == null) continue;
            String clean = cleanSubredditName(sub.name);
            if (!clean.isEmpty()) names.putIfAbsent(clean.toLowerCase(Locale.US), clean);
        }
        ArrayList<String> result = new ArrayList<>(names.values());
        result.sort(String.CASE_INSENSITIVE_ORDER);
        return result;
    }

    private int fuzzyPostSearchScore(RedditPost post, String value) {
        if (post == null || !post.nsfw) return 0;
        int subredditScore = FuzzySearch.score(value, post.subreddit);
        int titleScore = FuzzySearch.score(value, post.title);
        int authorScore = FuzzySearch.score(value, post.author);
        int metadataScore = FuzzySearch.score(value, post.searchMetadata);
        int combinedScore = FuzzySearch.score(value,
                (post.title == null ? "" : post.title) + " "
                        + (post.subreddit == null ? "" : post.subreddit) + " "
                        + (post.author == null ? "" : post.author));
        int urlScore = Math.max(FuzzySearch.score(value, post.permalink), FuzzySearch.score(value, post.sourceUrl));
        int best = Math.max(combinedScore, Math.max(titleScore, Math.max(authorScore, Math.max(metadataScore, urlScore))));
        if (subredditScore > 0) best = Math.max(best, Math.min(1000, subredditScore + 90));
        return best;
    }

    private void startSubredditNameLeadIns(int generation) {
        if (!searchStillValid(generation)) return;
        if (!(searchScope.equals("global") || searchScope.equals("subscribed"))) return;
        String normalized = FuzzySearch.normalize(query);
        if (normalized.isEmpty()) return;
        ArrayList<String> candidates = knownNsfwSubreddits();
        if (searchScope.equals("subscribed")) {
            Set<String> joined = !searchJoinedSnapshot.isEmpty()
                    ? searchJoinedSnapshot : joinedSubredditSnapshot();
            candidates.removeIf(name -> {
                String key = cleanSubredditName(name).toLowerCase(Locale.US);
                return key.isEmpty() || !joined.contains(key);
            });
        }
        candidates.removeIf(name -> FuzzySearch.score(query, name)
                < FuzzySearch.thresholdFor(normalized.length()));
        candidates.sort((a, b) -> Integer.compare(FuzzySearch.score(query, b), FuzzySearch.score(query, a)));
        if (candidates.size() > 6) candidates = new ArrayList<>(candidates.subList(0, 6));
        fetchSubredditNameLeadIn(generation, candidates, 0);
    }

    private void fetchSubredditNameLeadIn(int generation, ArrayList<String> candidates, int index) {
        if (!searchStillValid(generation) || index >= candidates.size()) return;
        String community = candidates.get(index);
        String path = "/r/" + enc(community) + "/new.json?limit=50&raw_json=1&show=all";
        engine.get(path, result -> {
            if (!searchStillValid(generation)) return;
            ArrayList<RedditPost> additions = new ArrayList<>();
            if (result.ok) {
                JSONObject rootJson = result.jsonObject();
                JSONObject data = rootJson != null ? rootJson.optJSONObject("data") : null;
                JSONArray children = data != null ? data.optJSONArray("children") : null;
                if (children != null) {
                    for (int i = 0; i < children.length(); i++) {
                        RedditPost post = RedditPost.fromChild(children.optJSONObject(i));
                        if (post == null || !postAllowedBySearchScope(post)
                                || !post.nsfw || !matchesMedia(post)
                                || isContentBlocked(post)) continue;
                        additions.add(post);
                    }
                }
            }
            mergeSearchLayerResults(generation, additions);
            if (appLayer != null) appLayer.postDelayed(
                    () -> fetchSubredditNameLeadIn(generation, candidates, index + 1), 120L);
        });
    }

    private void showLibrarySubmenu() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Saved & hidden");
        Button saved = sheetButton("Saved posts");
        Button hidden = sheetButton("Read / hidden posts");
        body.addView(saved, sectionButtonParams());
        body.addView(hidden, sectionButtonParams());
        saved.setOnClickListener(v -> { dialog.dismiss(); loadFavorites(); });
        hidden.setOnClickListener(v -> {
            dialog.dismiss();
            loadFavorites();
            favoritesView = "hidden";
            loadHiddenPostsView();
        });
        dialog.setContentView(body);
        dialog.show();
    }

    private void loadDiscoverySets() {
        favoriteSubreddits.clear();
        includedSubreddits.clear();
        excludedSubreddits.clear();
        blockedCreators.clear();
        copyCleanSubreddits(prefs.getStringSet("favoriteSubredditsV1", null), favoriteSubreddits);
        copyCleanSubreddits(prefs.getStringSet("includedSubredditsV1", null), includedSubreddits);
        copyCleanSubreddits(prefs.getStringSet("excludedSubredditsV1", null), excludedSubreddits);
        Set<String> blocked = prefs.getStringSet("blockedCreatorsV1", null);
        if (blocked != null) {
            for (String value : blocked) {
                String clean = value == null ? "" : value.trim().toLowerCase(Locale.US);
                if (!clean.isEmpty()) blockedCreators.add(clean);
            }
        }
    }

    private void copyCleanSubreddits(Set<String> source, Set<String> target) {
        if (source == null) return;
        for (String value : source) {
            String clean = cleanSubredditName(value);
            if (!clean.isEmpty()) target.add(clean.toLowerCase(Locale.US));
        }
    }

    private void persistDiscoveryFilterPrefs() {
        prefs.edit()
                .putInt("peopleFilterMaskV1", peopleFilterMask)
                .putInt("sourceFilterMaskV1", sourceFilterMask)
                .putBoolean("showViewedPostsV1", showViewedPosts)
                .putBoolean("joinedOnlyFilterV1", joinedOnlyFilter)
                .putInt("minimumVideoHeightV1", minimumVideoHeight)
                .putInt("videoLengthModeV1", videoLengthMode)
                .putStringSet("favoriteSubredditsV1", new HashSet<>(favoriteSubreddits))
                .putStringSet("includedSubredditsV1", new HashSet<>(includedSubreddits))
                .putStringSet("excludedSubredditsV1", new HashSet<>(excludedSubreddits))
                .putStringSet("blockedCreatorsV1", new HashSet<>(blockedCreators))
                .apply();
    }

    private boolean isReadHiddenForDiscovery(RedditPost post) {
        return !showViewedPosts
                && post != null
                && post.id != null
                && !post.id.isEmpty()
                && (hiddenContainsPostId(post.id)
                || hiddenContainsMedia(post)
                || sessionReadContainsPostId(post.id)
                || sessionReadContainsMedia(post));
    }

    private boolean shouldApplyJoinedOnlyFilter() {
        if (!joinedOnlyFilter) return false;
        if (screen == Screen.HOME) {
            if ("subreddit".equals(context) || "multi".equals(context)) return false;
        }
        if (screen == Screen.SEARCH && "subreddit".equals(searchScope)) return false;
        return true;
    }

    private boolean passesDiscoveryFilters(RedditPost post) {
        if (post == null) return false;
        String community = cleanSubredditName(post.subreddit).toLowerCase(Locale.US);
        String author = post.author == null ? "" : post.author.trim().toLowerCase(Locale.US);

        if (!includedSubreddits.isEmpty() && !includedSubreddits.contains(community)) return false;
        if (excludedSubreddits.contains(community)) return false;
        if (!author.isEmpty() && blockedCreators.contains(author)) return false;
        // Joined-only is a discovery constraint, not permission to erase a feed
        // the user explicitly opened. Direct subreddit, multi-preset, and
        // subreddit-scoped search contexts always honor the explicit selection.
        if (shouldApplyJoinedOnlyFilter()) {
            Set<String> joined = screen == Screen.SEARCH && searchScope.equals("subscribed")
                    && !searchJoinedSnapshot.isEmpty()
                    ? searchJoinedSnapshot
                    : joinedSubredditSnapshot();
            // Joined-only must fail closed. An empty membership snapshot is not
            // permission to leak posts from arbitrary subreddits.
            if (joined.isEmpty()) return false;
            if (community.isEmpty() || !joined.contains(community)) return false;
        }

        int sourceBit = 1;
        String origin = post.sourceOrigin == null ? "reddit" : post.sourceOrigin.toLowerCase(Locale.US);
        if (origin.equals("scrolller")) sourceBit = 2;
        else if (origin.equals("archive") || origin.equals("pullpush")) sourceBit = 4;
        if (sourceFilterMask != 0 && (sourceFilterMask & sourceBit) == 0) return false;

        boolean video = post.mediaKind == RedditPost.MediaKind.VIDEO
                || post.mediaKind == RedditPost.MediaKind.GIF;
        if (video && minimumVideoHeight > 0 && post.mediaHeight > 0
                && post.mediaHeight < minimumVideoHeight) return false;
        if (video && videoLengthMode != 0 && post.durationSeconds > 0) {
            if (videoLengthMode == 1 && post.durationSeconds > 30) return false;
            if (videoLengthMode == 2
                    && (post.durationSeconds <= 30 || post.durationSeconds > 120)) return false;
            if (videoLengthMode == 3 && post.durationSeconds <= 120) return false;
        }
        return true;
    }

    private void toggleFavoriteSubreddit(String value) {
        String clean = cleanSubredditName(value);
        if (clean.isEmpty()) return;
        String key = clean.toLowerCase(Locale.US);
        boolean added;
        if (favoriteSubreddits.contains(key)) {
            favoriteSubreddits.remove(key);
            added = false;
        } else {
            favoriteSubreddits.add(key);
            added = true;
        }
        persistDiscoveryFilterPrefs();
        setStatus((added ? "Favorited r/" : "Removed favorite r/") + clean, false);
    }

    private void addCommunitySection(LinearLayout body, String title, Set<String> communities, boolean favorites) {
        TextView heading = sectionTitle(title + " · " + communities.size());
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(14);
        body.addView(heading, hp);
        if (communities.isEmpty()) {
            body.addView(bodyText(favorites ? "No favorite subreddits yet." : "No subscriptions loaded yet."));
            return;
        }
        ArrayList<String> sorted = new ArrayList<>(communities);
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        for (String name : sorted) {
            String clean = cleanSubredditName(name);
            if (clean.isEmpty()) continue;
            Button button = sheetButton((favorites ? "★ " : "r/") + (favorites ? "r/" : "") + clean);
            body.addView(button, sectionButtonParams());
            button.setOnClickListener(v -> openSubredditFeed(clean));
        }
    }

    private ArrayList<String> communityCandidates() {
        LinkedHashMap<String, String> unique = new LinkedHashMap<>();
        for (String name : favoriteSubreddits) {
            String clean = cleanSubredditName(name);
            if (!clean.isEmpty()) unique.putIfAbsent(clean.toLowerCase(Locale.US), clean);
        }
        for (Subscription sub : subscriptions) {
            if (sub == null) continue;
            String clean = cleanSubredditName(sub.name);
            if (!clean.isEmpty()) unique.putIfAbsent(clean.toLowerCase(Locale.US), clean);
        }
        for (String name : knownNsfwSubreddits()) {
            String clean = cleanSubredditName(name);
            if (!clean.isEmpty()) unique.putIfAbsent(clean.toLowerCase(Locale.US), clean);
        }
        ArrayList<String> out = new ArrayList<>(unique.values());
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private void installCommunityAutocomplete(AutoCompleteTextView input) {
        final ArrayList<String> all = communityCandidates();
        final Runnable[] pending = new Runnable[1];

        final Runnable scheduleRefresh = () -> {
            if (pending[0] != null) input.removeCallbacks(pending[0]);
            final String raw = input.getText() == null ? "" : input.getText().toString();
            final String cleanQuery = cleanSubredditName(raw).toLowerCase(Locale.US);

            pending[0] = () -> {
                ArrayList<String> labels = new ArrayList<>();
                if (cleanQuery.isEmpty()) {
                    for (String name : all) {
                        labels.add("r/" + name);
                        if (labels.size() >= 30) break;
                    }
                } else {
                    // Autocomplete is deliberately lightweight. Full fuzzy ranking
                    // belongs to the submitted search, not the keyboard render path.
                    for (String name : all) {
                        if (name.toLowerCase(Locale.US).startsWith(cleanQuery)) {
                            labels.add("r/" + name);
                            if (labels.size() >= 30) break;
                        }
                    }
                    if (labels.size() < 30) {
                        for (String name : all) {
                            String lower = name.toLowerCase(Locale.US);
                            if (!lower.startsWith(cleanQuery) && lower.contains(cleanQuery)) {
                                labels.add("r/" + name);
                                if (labels.size() >= 30) break;
                            }
                        }
                    }
                }

                input.setAdapter(new ArrayAdapter<>(this,
                        android.R.layout.simple_dropdown_item_1line, labels));
                if (input.hasFocus() && !labels.isEmpty()) input.showDropDown();
            };
            input.postDelayed(pending[0], 120L);
        };

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { scheduleRefresh.run(); }
        });
        input.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) scheduleRefresh.run();
            else if (pending[0] != null) input.removeCallbacks(pending[0]);
        });
        input.setOnItemClickListener((parent, view, position, id) -> {
            Object item = parent.getItemAtPosition(position);
            String clean = cleanSubredditName(item == null ? "" : item.toString());
            if (!clean.isEmpty()) input.setText(clean, false);
        });
        scheduleRefresh.run();
    }

    private CheckBox filterCheckBox(String label, boolean checked) {
        CheckBox box = new CheckBox(this);
        box.setText(label);
        box.setTextColor(Color.WHITE);
        box.setChecked(checked);
        box.setPadding(dp(8), dp(3), dp(8), dp(3));
        return box;
    }

    private void showPeopleFilterSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("People / content filter");
        body.addView(bodyText("Multi-select. Categories use explicit subreddit/title/flair/tag metadata only. Posts with no reliable category metadata stay visible instead of being falsely rejected. Explicit non-matching metadata is filtered. The app never guesses identity from an image. No selection shows everything."));
        CheckBox straight = filterCheckBox("Straight", (peopleFilterMask & ContentTaxonomy.STRAIGHT) != 0);
        CheckBox gayLesbian = filterCheckBox("Gay / Lesbian", (peopleFilterMask & ContentTaxonomy.GAY_LESBIAN) != 0);
        CheckBox trans = filterCheckBox("Trans", (peopleFilterMask & ContentTaxonomy.TRANS) != 0);
        body.addView(straight);
        body.addView(gayLesbian);
        body.addView(trans);
        Button apply = sheetButton("Apply people filter");
        body.addView(apply, sectionButtonParams());
        apply.setOnClickListener(v -> {
            int mask = 0;
            if (straight.isChecked()) mask |= ContentTaxonomy.STRAIGHT;
            if (gayLesbian.isChecked()) mask |= ContentTaxonomy.GAY_LESBIAN;
            if (trans.isChecked()) mask |= ContentTaxonomy.TRANS;
            peopleFilterMask = mask;
            blockLgbtTopics = false;
            persistDiscoveryFilterPrefs();
            apply.setText("Apply people filter  ✓");
            scheduleFilterReload();
        });
        dialog.setContentView(body);
        dialog.show();
    }

    private String sourceFilterLabel() {
        if (sourceFilterMask == 0 || sourceFilterMask == 7) return "All";
        ArrayList<String> labels = new ArrayList<>();
        if ((sourceFilterMask & 1) != 0) labels.add("Reddit");
        if ((sourceFilterMask & 2) != 0) labels.add("Scrolller");
        if ((sourceFilterMask & 4) != 0) labels.add("Archive");
        return String.join(" + ", labels);
    }

    private void showSourceFilterSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Content sources");
        int current = sourceFilterMask == 0 ? 7 : sourceFilterMask;
        CheckBox reddit = filterCheckBox("Reddit", (current & 1) != 0);
        CheckBox scrolller = filterCheckBox("Scrolller", (current & 2) != 0);
        CheckBox archive = filterCheckBox("Archive / historical", (current & 4) != 0);
        body.addView(reddit);
        body.addView(scrolller);
        body.addView(archive);
        Button apply = sheetButton("Apply source filter");
        body.addView(apply, sectionButtonParams());
        apply.setOnClickListener(v -> {
            int mask = 0;
            if (reddit.isChecked()) mask |= 1;
            if (scrolller.isChecked()) mask |= 2;
            if (archive.isChecked()) mask |= 4;
            sourceFilterMask = (mask == 0 || mask == 7) ? 0 : mask;
            persistDiscoveryFilterPrefs();
            apply.setText("Apply source filter  ✓");
            scheduleFilterReload();
        });
        dialog.setContentView(body);
        dialog.show();
    }

    private void showVideoFilterSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Video length / quality");
        body.addView(bodyText("Filters use metadata when a source supplies it. Unknown duration/resolution is allowed rather than silently throwing a post away."));

        Button quality = sheetButton("Minimum resolution · "
                + (minimumVideoHeight <= 0 ? "Any" : minimumVideoHeight + "p+"));
        Button length = sheetButton("Length · " + videoLengthLabel());
        body.addView(quality, sectionButtonParams());
        body.addView(length, sectionButtonParams());
        quality.setOnClickListener(v -> {
            minimumVideoHeight = minimumVideoHeight <= 0 ? 720
                    : minimumVideoHeight == 720 ? 1080 : 0;
            persistDiscoveryFilterPrefs();
            quality.setText("Minimum resolution · "
                    + (minimumVideoHeight <= 0 ? "Any" : minimumVideoHeight + "p+"));
            scheduleFilterReload();
        });
        length.setOnClickListener(v -> {
            videoLengthMode = (videoLengthMode + 1) % 4;
            persistDiscoveryFilterPrefs();
            length.setText("Length · " + videoLengthLabel());
            scheduleFilterReload();
        });
        dialog.setContentView(body);
        dialog.show();
    }

    private String videoLengthLabel() {
        if (videoLengthMode == 1) return "Short · ≤30 sec";
        if (videoLengthMode == 2) return "Medium · 31–120 sec";
        if (videoLengthMode == 3) return "Long · >120 sec";
        return "Any";
    }

    private void showAdvancedDiscoveryFilterSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Advanced feed filters");
        scroll.addView(body);
        body.addView(bodyText("Comma-separated names. Include is optional; when it is non-empty, only those subreddits are allowed."));

        EditText include = new EditText(this);
        include.setHint("Included subreddits (optional)");
        include.setText(String.join(", ", includedSubreddits));
        include.setTextColor(Color.WHITE);
        include.setHintTextColor(0xFF888888);
        body.addView(include, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));

        EditText exclude = new EditText(this);
        exclude.setHint("Excluded subreddits");
        exclude.setText(String.join(", ", excludedSubreddits));
        exclude.setTextColor(Color.WHITE);
        exclude.setHintTextColor(0xFF888888);
        body.addView(exclude, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));

        EditText creators = new EditText(this);
        creators.setHint("Blocked creators / usernames");
        creators.setText(String.join(", ", blockedCreators));
        creators.setTextColor(Color.WHITE);
        creators.setHintTextColor(0xFF888888);
        body.addView(creators, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));

        RedditPost current = currentPagerPost();
        if (current != null && current.author != null && !current.author.trim().isEmpty()) {
            String author = current.author.trim();
            Button blockCurrent = sheetButton("Block current creator · u/" + author);
            body.addView(blockCurrent, sectionButtonParams());
            blockCurrent.setOnClickListener(v -> {
                blockedCreators.add(author.toLowerCase(Locale.US));
                persistDiscoveryFilterPrefs();
                blockCurrent.setText("Blocked · u/" + author + "  ✓");
                blockCurrent.setEnabled(false);
                scheduleFilterReload();
            });
        }

        Button save = sheetButton("Save advanced filters");
        body.addView(save, sectionButtonParams());
        save.setOnClickListener(v -> {
            includedSubreddits.clear();
            excludedSubreddits.clear();
            blockedCreators.clear();
            parseSubredditList(include.getText().toString(), includedSubreddits);
            parseSubredditList(exclude.getText().toString(), excludedSubreddits);
            for (String token : creators.getText().toString().split("[,\\s]+")) {
                String clean = token.trim().toLowerCase(Locale.US);
                if (clean.startsWith("u/")) clean = clean.substring(2);
                if (!clean.isEmpty()) blockedCreators.add(clean);
            }
            persistDiscoveryFilterPrefs();
            save.setText("Save advanced filters  ✓");
            scheduleFilterReload();
        });
        dialog.setContentView(scroll);
        dialog.show();
    }

    private void parseSubredditList(String raw, Set<String> target) {
        if (raw == null) return;
        for (String token : raw.split("[,\\s]+")) {
            String clean = cleanSubredditName(token);
            if (!clean.isEmpty()) target.add(clean.toLowerCase(Locale.US));
        }
    }

    private RedditPost currentPagerPost() {
        if (postAdapter == null || pager == null || postAdapter.getItemCount() <= 0) return null;
        return postAdapter.getPost(Math.max(0, Math.min(pager.getCurrentItem(), postAdapter.getItemCount() - 1)));
    }

    private void showCacheControlSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = sheetBody("Media cache");
        body.addView(bodyText("Shared video cache limit: 384 MB. Clearing it does not erase read/hidden history, presets, favorites, or account state."));
        Button cancel = sheetButton("Cancel pending preloads");
        Button clear = sheetButton("Clear media cache");
        body.addView(cancel, sectionButtonParams());
        body.addView(clear, sectionButtonParams());
        cancel.setOnClickListener(v -> {
            HighQualityPlayerFactory.cancelPendingPreloads();
            dialog.dismiss();
            setStatus("Pending media preloads cancelled.", false);
        });
        clear.setOnClickListener(v -> {
            HighQualityPlayerFactory.cancelPendingPreloads();
            dialog.dismiss();
            setStatus("Clearing media cache…", true);
            HighQualityPlayerFactory.clearCacheAsync(this,
                    () -> setStatus("Media cache cleared.", false));
        });
        dialog.setContentView(body);
        dialog.show();
    }

    private void showCrashDiagnosticDumpSheet() {
        AppDiagnostics.record("diagnostics", "Settings crash dump opened");
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Crash logs & diagnostic dump");
        scroll.addView(body);

        body.addView(bodyText("This report is captured by Reddit Media itself. It includes "
                + "recent app events, saved uncaught Java crashes, Android process-exit "
                + "information and current playback/feed state. No ADB or root is needed. "
                + "Crash stack traces and device details may be sensitive; review before sharing."));

        final String[] report = {""};
        TextView preview = bodyText("Collecting Android ANR traces and app events…");
        preview.setTextIsSelectable(true);
        body.addView(preview);

        Button refresh = sheetButton("Capture fresh diagnostic dump");
        Button copy = sheetButton("Copy full report");
        Button share = sheetButton("Share report");
        Button save = sheetButton("Save report as TXT");
        Button clear = sheetButton("Clear stored crash & app logs");
        body.addView(refresh, sectionButtonParams());
        body.addView(copy, sectionButtonParams());
        body.addView(share, sectionButtonParams());
        body.addView(save, sectionButtonParams());
        body.addView(clear, sectionButtonParams());

        refresh.setOnClickListener(v ->
                captureCrashDumpAsync(report, preview, copy, share, save));
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                    getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                        "Reddit Media crash dump", report[0]));
                android.widget.Toast.makeText(this, "Crash report copied",
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        share.setOnClickListener(v -> {
            try {
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType("text/plain");
                intent.putExtra(Intent.EXTRA_SUBJECT, "Reddit Media self-diagnostic report");
                intent.putExtra(Intent.EXTRA_TEXT, report[0]);
                startActivity(Intent.createChooser(intent, "Share Reddit Media diagnostics"));
            } catch (RuntimeException error) {
                AppDiagnostics.failure("diagnostic-share", error);
                android.widget.Toast.makeText(this, "Sharing unavailable",
                        android.widget.Toast.LENGTH_LONG).show();
            }
        });
        save.setOnClickListener(v -> {
            pendingDiagnosticExport = report[0];
            String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                    .format(new java.util.Date());
            diagnosticSaveLauncher.launch("reddit-media-crash-dump-" + stamp + ".txt");
        });
        clear.setOnClickListener(v -> new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Clear captured logs?")
                .setMessage("Only the app-owned event journal and saved Java crash report "
                        + "will be erased. Reddit settings, account, read history and "
                        + "media cache will not be changed. Android OS exit history "
                        + "cannot be cleared here.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear logs", (confirm, which) -> {
                    // Deleting or reading log files is disk I/O: never do
                    // this on the touch-input/UI thread.
                    diagnosticCaptureGeneration++;
                    copy.setEnabled(false);
                    share.setEnabled(false);
                    save.setEnabled(false);
                    preview.setText("Clearing application logs…");
                    DIAGNOSTICS_EXECUTOR.execute(() -> {
                        AppDiagnostics.clear(getApplicationContext());
                        CrashReporter.clearCapturedCrash(getApplicationContext());
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                captureCrashDumpAsync(report, preview, copy, share, save);
                            }
                        });
                    });
                }).show());
        dialog.setContentView(scroll);
        dialog.show();
        captureCrashDumpAsync(report, preview, copy, share, save);
    }

    private void captureCrashDumpAsync(
            String[] report, TextView preview, Button copy, Button share, Button save) {
        // Capture view/model state on the UI thread, then do OS binder calls
        // and filesystem reads on a bounded single background executor.
        final String header = buildSelfDiagnosticHeader();
        final int generation = ++diagnosticCaptureGeneration;
        report[0] = "";
        preview.setText("Collecting Android ANR traces and app events…");
        copy.setEnabled(false);
        share.setEnabled(false);
        save.setEnabled(false);
        final android.content.Context app = getApplicationContext();
        DIAGNOSTICS_EXECUTOR.execute(() -> {
            String assembled;
            try {
                StringBuilder out = new StringBuilder(header);
                out.append("\n=== SAVED CRASHES / OS ANR TRACES ===\n");
                out.append(CrashReporter.diagnosticSnapshot(app)).append('\n');
                out.append("\n=== APPLICATION EVENT JOURNAL ===\n");
                String events = AppDiagnostics.snapshot(app);
                final int maxEvents = 120000;
                if (events.length() > maxEvents) {
                    out.append("[Older events trimmed; newest retained]\n");
                    events = events.substring(events.length() - maxEvents);
                }
                out.append(events);
                assembled = out.toString();
            } catch (Exception error) {
                AppDiagnostics.failure("anr-dump-collection", error);
                assembled = header + "\nANR trace collection failed: "
                        + error.getClass().getSimpleName();
            }
            final String finished = assembled;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || generation != diagnosticCaptureGeneration) {
                    return;
                }
                report[0] = finished;
                preview.setText(previewDiagnosticDump(finished));
                copy.setEnabled(true);
                share.setEnabled(true);
                save.setEnabled(true);
            });
        });
    }

    private String previewDiagnosticDump(String report) {
        // Rendering hundreds of KB in an Android BottomSheet would cause jank.
        final int maxPreview = 14000;
        if (report.length() <= maxPreview) return report;
        return report.substring(0, maxPreview)
                + "\n\n[Preview shortened. Copy, Share, or Save TXT contains the full dump.]";
    }

    private String buildSelfDiagnosticHeader() {
        AppDiagnostics.record("diagnostics", "self-diagnostic snapshot captured");
        StringBuilder out = new StringBuilder();
        out.append("REDDIT MEDIA — SELF-DIAGNOSTIC DUMP\n");
        out.append("Captured: ").append(new java.util.Date()).append('\n');
        out.append("Package: ").append(getPackageName()).append('\n');
        out.append("Diagnostic build tag: ").append(SELF_DIAGNOSTIC_BUILD_TAG).append('\n');
        try {
            android.content.pm.PackageInfo packageInfo =
                    getPackageManager().getPackageInfo(getPackageName(), 0);
            out.append("App version: ").append(packageInfo.versionName).append('\n');
            out.append("Version code: ");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                out.append(packageInfo.getLongVersionCode());
            } else {
                out.append(packageInfo.versionCode);
            }
            out.append('\n');
        } catch (Exception ignored) {
            out.append("App version: unavailable\n");
        }
        out.append("Device: ").append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append('\n');
        out.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        out.append("Process PID: ").append(Process.myPid()).append('\n');
        out.append("Process uptime: ").append(SystemClock.elapsedRealtime()).append("ms since boot\n");

        Runtime runtime = Runtime.getRuntime();
        out.append("Java heap (used/limit MB): ")
                .append((runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024))
                .append('/').append(runtime.maxMemory() / (1024 * 1024)).append('\n');
        out.append("Native allocated heap MB: ")
                .append(Debug.getNativeHeapAllocatedSize() / (1024 * 1024)).append('\n');
        try {
            android.view.Display display = getDisplay();
            if (display != null) {
                out.append("Actual reported display Hz: ")
                        .append(display.getRefreshRate()).append('\n');
            }
            out.append("App requested window Hz: ")
                    .append(getWindow().getAttributes().preferredRefreshRate).append('\n');
        } catch (RuntimeException error) {
            out.append("Display metadata unavailable: ")
                    .append(error.getClass().getSimpleName()).append('\n');
        }

        out.append("\nCURRENT APP STATE\n");
        out.append("Screen: ").append(screen).append('\n');
        out.append("Context: ").append(context).append('\n');
        out.append("Sort: ").append(sort).append('\n');
        out.append("Layout: ").append(layoutMode).append('\n');
        out.append("Media filter: ").append(media).append('\n');
        out.append("Reddit session ready: ")
                .append(engine != null && engine.isReady()).append('\n');
        out.append("Signed in: ").append(username != null && !username.isEmpty()).append('\n');
        out.append("Visible posts: ")
                .append(postAdapter == null ? 0 : postAdapter.getItemCount()).append('\n');
        out.append("Current pager index: ")
                .append(pager == null ? -1 : pager.getCurrentItem()).append('\n');
        RedditPost active = currentPagerPost();
        out.append("Current media type: ")
                .append(active == null ? "none" : active.mediaKind).append('\n');
        out.append("Feed loading: ").append(feedLoading).append('\n');
        if ("multi".equals(context)) {
            out.append("Multi source: ").append(multiLastSource).append('\n');
            out.append("Multi checked: ").append(multiCheckedTotal).append('\n');
            out.append("Multi live/archive failures: ").append(multiLiveFailures)
                    .append('/').append(multiArchiveFailures).append('\n');
        } else {
            out.append("Random source: ").append(homeRandomLastSource).append('\n');
            out.append("Random failed requests: ").append(homeRandomFailuresThisLoad).append('\n');
            out.append("Archive failed requests: ").append(homeRandomArchiveFailuresThisLoad).append('\n');
        }
        out.append("Last HTTP failure status: ").append(lastFeedFailureStatus).append('\n');
        // This header contains only state that belongs to the UI thread.
        // OS exit/ANR binder calls and all log file reads run asynchronously.
        return out.toString();
    }

    private void showFeedDiagnosticsSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Feed diagnostics");
        scroll.addView(body);
        String report = buildFeedDiagnostics();
        TextView text = bodyText(report);
        text.setTextIsSelectable(true);
        body.addView(text);
        Button copy = sheetButton("Copy diagnostics");
        body.addView(copy, sectionButtonParams());
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                    getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (clipboard != null) clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                    "Reddit Media diagnostics", report));
            setStatus("Feed diagnostics copied.", false);
        });
        dialog.setContentView(scroll);
        dialog.show();
    }

    private String buildFeedDiagnostics() {
        StringBuilder out = new StringBuilder();
        out.append("Context: ").append(context).append('\n');
        out.append("Sort: ").append(sort).append('\n');
        out.append("Reddit session ready: ").append(engine != null && engine.isReady()).append('\n');
        out.append("Signed in: ").append(!username.isEmpty()).append('\n');
        if (!lastFeedFailurePath.isEmpty()) {
            out.append("Last failed request: ").append(lastFeedFailurePath).append('\n');
            out.append("HTTP status: ").append(lastFeedFailureStatus).append('\n');
            out.append("Failure: ").append(lastFeedFailureDetail).append('\n');
        }
        if ("multi".equals(context)) {
            out.append("Multi communities in preset: ").append(multiSubredditRound.size()).append('\n');
            out.append("Multi communities checked: ").append(multiCheckedTotal).append('\n');
            out.append("Multi requests this batch: ").append(multiSubredditRequestsThisLoad).append('\n');
            out.append("Multi live failures: ").append(multiLiveFailures).append('\n');
            out.append("Multi archive attempts/failures: ").append(multiArchiveAttempts)
                    .append('/').append(multiArchiveFailures).append('\n');
            out.append("Multi source: ").append(multiLastSource).append('\n');
            out.append("Multi archive fallback: ").append(multiPreferArchive).append('\n');
            out.append("Multi archive unavailable: ").append(multiArchiveUnavailable).append('\n');
            out.append("Multi accepted cache/live/archive: ")
                    .append(multiFromCache).append('/').append(multiFromLive)
                    .append('/').append(multiFromArchive).append('\n');
            out.append("Multi rejected viewed/saved/other/media: ")
                    .append(multiRejectedRead).append('/').append(multiRejectedOther)
                    .append('/').append(multiRejectedMedia).append('\n');
        } else {
            out.append("Random requests failed this load: ").append(homeRandomFailuresThisLoad).append('\n');
            out.append("Random archive failures: ").append(homeRandomArchiveFailuresThisLoad).append('\n');
            out.append("Random source: ").append(homeRandomLastSource).append('\n');
            out.append("Random archive fallback: ").append(homeRandomPreferArchive).append('\n');
            out.append("Random requests this batch: ").append(homeRandomRequestsThisLoad).append('\n');
        }
        out.append("Joined communities available: ").append(subscriptions.size()).append('\n');
        if (subreddit != null && !subreddit.isEmpty()) out.append("Subreddit: r/").append(subreddit).append('\n');
        out.append("Visible posts: ").append(postAdapter == null ? 0 : postAdapter.getItemCount()).append('\n');
        out.append("Read/hidden IDs: ").append(hiddenPosts.size()).append('\n');
        out.append("People: ").append(ContentTaxonomy.label(peopleFilterMask)).append('\n');
        out.append("Sources: ").append(sourceFilterLabel()).append('\n');
        out.append("Viewed: ").append(showViewedPosts ? "All" : "Unread only").append('\n');
        out.append("Subreddit scope: ");
        if (!joinedOnlyFilter) out.append("Any");
        else if (!shouldApplyJoinedOnlyFilter()) out.append("Joined only (ignored for explicit selection)");
        else out.append("Joined only");
        out.append('\n');
        out.append("Include/exclude/blocked creators: ")
                .append(includedSubreddits.size()).append('/')
                .append(excludedSubreddits.size()).append('/')
                .append(blockedCreators.size()).append('\n');
        out.append("Video: ").append(minimumVideoHeight <= 0 ? "any resolution" : minimumVideoHeight + "p+")
                .append(" · ").append(videoLengthLabel()).append('\n');
        RedditPost post = currentPagerPost();
        if (post != null) {
            out.append("\nCurrent post\n");
            out.append("ID: ").append(post.id).append('\n');
            out.append("r/").append(post.subreddit).append(" · u/").append(post.author).append('\n');
            out.append("Origin: ").append(post.sourceOrigin).append('\n');
            out.append("Media: ").append(post.mediaKind).append(" · ")
                    .append(post.mediaWidth).append('x').append(post.mediaHeight).append('\n');
            out.append("Duration: ").append(post.durationSeconds > 0 ? post.durationSeconds + " sec" : "unknown").append('\n');
            out.append("People tags: ").append(ContentTaxonomy.label(ContentTaxonomy.classify(post))).append('\n');
            out.append("Saved: ").append(post.saved || savedContainsPostId(post.id)).append('\n');
            out.append("Read/hidden: ").append(hiddenContainsPostId(post.id)).append('\n');
        }
        return out.toString();
    }

    private void loadPresetFilterSnapshots() {
        presetFilterSnapshots.clear();
        String raw = prefs.getString("subredditPresetFilterSnapshotsV1", "");
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONObject root = new JSONObject(raw);
            JSONArray names = root.names();
            if (names == null) return;
            for (int i = 0; i < names.length(); i++) {
                String name = names.optString(i, "");
                JSONObject value = root.optJSONObject(name);
                if (!name.isEmpty() && value != null) presetFilterSnapshots.put(name, value.toString());
            }
        } catch (Exception ignored) {}
    }

    private void persistPresetFilterSnapshots() {
        try {
            JSONObject root = new JSONObject();
            for (Map.Entry<String, String> entry : presetFilterSnapshots.entrySet()) {
                root.put(entry.getKey(), new JSONObject(entry.getValue()));
            }
            prefs.edit().putString("subredditPresetFilterSnapshotsV1", root.toString()).apply();
        } catch (Exception ignored) {}
    }

    private void savePresetFilterSnapshot(String name) {
        if (name == null || name.isEmpty()) return;
        try {
            JSONObject value = new JSONObject();
            value.put("people", peopleFilterMask);
            value.put("sources", sourceFilterMask);
            value.put("viewed", showViewedPosts);
            value.put("joined", joinedOnlyFilter);
            value.put("height", minimumVideoHeight);
            value.put("length", videoLengthMode);
            presetFilterSnapshots.put(name, value.toString());
            persistPresetFilterSnapshots();
        } catch (Exception ignored) {}
    }

    private void applyPresetFilterSnapshot(String name) {
        String raw = presetFilterSnapshots.get(name);
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONObject value = new JSONObject(raw);
            peopleFilterMask = value.optInt("people", peopleFilterMask);
            sourceFilterMask = value.optInt("sources", sourceFilterMask);
            showViewedPosts = value.optBoolean("viewed", showViewedPosts);
            joinedOnlyFilter = value.optBoolean("joined", joinedOnlyFilter);
            minimumVideoHeight = value.optInt("height", minimumVideoHeight);
            videoLengthMode = value.optInt("length", videoLengthMode);
            persistDiscoveryFilterPrefs();
        } catch (Exception ignored) {}
    }

    private void removePresetFilterSnapshot(String name) {
        if (name == null) return;
        presetFilterSnapshots.remove(name);
        persistPresetFilterSnapshots();
    }

    private void showDisplaySubmenu() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = sheetBody("Display & filters");
        scroll.addView(body);

        Button sortMenu = sheetButton("Sort…");
        Button mediaMenu = sheetButton("Media filter…");
        Button peopleMenu = sheetButton("People · " + ContentTaxonomy.label(peopleFilterMask));
        Button sourceMenu = sheetButton("Sources · " + sourceFilterLabel());
        Button viewedMenu = sheetButton("Viewed posts · " + (showViewedPosts ? "All" : "Unread only"));
        Button joinedMenu = sheetButton("Subreddits · " + (joinedOnlyFilter ? "Joined only" : "Any"));
        Button videoMenu = sheetButton("Video length / quality…");
        Button advancedMenu = sheetButton("Include / exclude / blocked creators…");
        Button layoutMenu = sheetButton("Layout…");
        Button cacheMenu = sheetButton("Media cache…");
        Button diagnosticsMenu = sheetButton("Feed diagnostics…");

        body.addView(sortMenu, sectionButtonParams());
        body.addView(mediaMenu, sectionButtonParams());
        body.addView(peopleMenu, sectionButtonParams());
        body.addView(sourceMenu, sectionButtonParams());
        body.addView(viewedMenu, sectionButtonParams());
        body.addView(joinedMenu, sectionButtonParams());
        body.addView(videoMenu, sectionButtonParams());
        body.addView(advancedMenu, sectionButtonParams());
        body.addView(layoutMenu, sectionButtonParams());
        body.addView(cacheMenu, sectionButtonParams());
        body.addView(diagnosticsMenu, sectionButtonParams());

        sortMenu.setOnClickListener(v -> { dialog.dismiss(); showSortSheet(); });
        mediaMenu.setOnClickListener(v -> { dialog.dismiss(); showMediaSheet(); });
        peopleMenu.setOnClickListener(v -> { dialog.dismiss(); showPeopleFilterSheet(); });
        sourceMenu.setOnClickListener(v -> { dialog.dismiss(); showSourceFilterSheet(); });
        viewedMenu.setOnClickListener(v -> {
            showViewedPosts = !showViewedPosts;
            persistDiscoveryFilterPrefs();
            viewedMenu.setText("Viewed posts · " + (showViewedPosts ? "All" : "Unread only"));
            scheduleFilterReload();
        });
        joinedMenu.setOnClickListener(v -> {
            joinedOnlyFilter = !joinedOnlyFilter;
            persistDiscoveryFilterPrefs();
            joinedMenu.setText("Subreddits · " + (joinedOnlyFilter ? "Joined only" : "Any"));
            if (joinedOnlyFilter && joinedSubredditSnapshot().isEmpty() && !username.isEmpty()) {
                joinedMenu.setEnabled(false);
                joinedMenu.setText("Subreddits · Refreshing joined…");
                loadSubscriptions(() -> {
                    joinedMenu.setEnabled(true);
                    joinedMenu.setText("Subreddits · Joined only");
                    scheduleFilterReload();
                });
            } else {
                scheduleFilterReload();
            }
        });
        videoMenu.setOnClickListener(v -> { dialog.dismiss(); showVideoFilterSheet(); });
        advancedMenu.setOnClickListener(v -> { dialog.dismiss(); showAdvancedDiscoveryFilterSheet(); });
        layoutMenu.setOnClickListener(v -> { dialog.dismiss(); showLayoutSheet(); });
        cacheMenu.setOnClickListener(v -> { dialog.dismiss(); showCacheControlSheet(); });
        diagnosticsMenu.setOnClickListener(v -> { dialog.dismiss(); showFeedDiagnosticsSheet(); });
        dialog.setContentView(scroll);
        dialog.show();
    }
}
