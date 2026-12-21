package com.wangts.tclvoiceinput;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Rect;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executes parsed local voice commands using Android Intents, local loopback HTTP API,
 * and AccessibilityService UI automation (zero touchscreen / zero root required):
 * 1. myMusic (com.github.mytv.music): direct jump to search via widget TARGET="search",
 *    fill EditText via ACTION_SET_TEXT (without popping IME), select 单曲 tab, click 搜索,
 *    and click 最佳匹配 -> 播放 (or first track row).
 * 2. 我的电视 (top.yogiczy.mytv.tv): read live config via http://127.0.0.1:10481/api/configs,
 *    resolve exact 0-based channel index from current IPTV playlist (cached),
 *    POST updated iptvLastChannelIdx, and relaunch with FLAG_ACTIVITY_CLEAR_TASK for instant switch.
 * 3. Installed TV app launcher & media/volume/navigation controls.
 */
public final class VoiceCommandExecutor {
    private static final String TAG = "TclVoiceCmdExec";

    public static final String PKG_MY_TV = "top.yogiczy.mytv.tv";
    public static final String ACT_MY_TV = "top.yogiczy.mytv.tv.MainActivity";
    private static final String MY_TV_CONFIGS_URL = "http://127.0.0.1:10481/api/configs";

    public static final String PKG_MY_MUSIC = "com.github.mytv.music";
    public static final String ACT_MY_MUSIC = "com.github.mytv.music.MainActivity";
    public static final String EXTRA_MYMUSIC_TARGET = "com.mytv.mymusic.widget.TARGET";

    private static final int MAX_DFS_NODES = 750;
    private static final long PLAYLIST_CACHE_TTL_MS = 30L * 60L * 1000L;
    private static final Pattern GROUP_TITLE_PATTERN = Pattern.compile("group-title=\"([^\"]*)\"");

    private final VoiceHijackAccessibilityService mService;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mBgExecutor = Executors.newSingleThreadExecutor();
    private volatile int mTaskGen = 0;

    // In-memory cache of 我的电视's parsed playlist
    private final Object mPlaylistLock = new Object();
    private String mCachedPlaylistKey = "";
    private long mCachedPlaylistTimeMs = 0L;
    private List<ChannelEntry> mCachedChannels = null;

    private static final class ChannelEntry {
        final int index;
        final String group;
        final String name;

        ChannelEntry(int index, String group, String name) {
            this.index = index;
            this.group = group;
            this.name = name;
        }
    }

    public VoiceCommandExecutor(VoiceHijackAccessibilityService service) {
        mService = service;
    }

    public void cancelPending() {
        mTaskGen++;
        mHandler.removeCallbacksAndMessages(null);
    }

    public boolean execute(VoiceCommandParser.Command cmd) {
        if (cmd == null) return false;
        cancelPending();
        final int gen = mTaskGen;

        switch (cmd.type) {
            case PLAY_MUSIC:
                return executePlayMusic(gen, cmd.query);
            case WATCH_CHANNEL:
                return executeWatchChannel(gen, cmd.channel);
            case OPEN_APP:
                return executeOpenApp(cmd.query);
            case MEDIA_CONTROL:
                return executeMediaControl(cmd.mediaAction);
            default:
                return false;
        }
    }

    // =========================================================================
    // 1. myMusic (com.github.mytv.music) Automation (Pure ACTION_SET_TEXT + ACTION_CLICK)
    // =========================================================================

    private boolean executePlayMusic(final int gen, final String query) {
        if (!isPackageInstalled(PKG_MY_MUSIC)) {
            Prefs.appendLog(mService, "[语音指令] 未安装 myMusic (" + PKG_MY_MUSIC + ")");
            mService.showToastIfEnabled("未安装 myMusic 应用");
            return false;
        }

        if (query == null || query.trim().isEmpty()) {
            boolean ok = launchPackage(PKG_MY_MUSIC);
            Prefs.appendLog(mService, "[语音指令] 打开 myMusic" + (ok ? " ✓" : " ✗"));
            mService.showToastIfEnabled("正在打开 myMusic");
            return ok;
        }

        Prefs.appendLog(mService, "[语音指令→myMusic] 搜索播放: " + query);
        mService.showToastIfEnabled("myMusic 搜索播放: " + query);

        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(PKG_MY_MUSIC, ACT_MY_MUSIC));
            intent.putExtra(EXTRA_MYMUSIC_TARGET, "search");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            mService.startActivity(intent);
        } catch (Throwable t) {
            Log.e(TAG, "Failed launching myMusic search", t);
            return false;
        }

        final MyMusicState state = new MyMusicState(gen, query.trim(), SystemClock.uptimeMillis());
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                stepMyMusic(state);
            }
        }, 650L);
        return true;
    }

    private static final class MyMusicState {
        final int gen;
        final String query;
        final long startMs;
        boolean editClickedForReset = false;
        boolean textSubmitted = false;
        boolean clickedSingleTabOnResults = false;
        boolean clickedSidebarSearch = false;
        boolean triedBackFromPlayer = false;
        boolean dismissedIme = false;
        int submitRetries = 0;
        long submittedAtMs = 0L;
        long resultsEnteredAtMs = 0L;

        MyMusicState(int gen, String query, long startMs) {
            this.gen = gen;
            this.query = query;
            this.startMs = startMs;
        }
    }

    private void stepMyMusic(final MyMusicState st) {
        if (st.gen != mTaskGen) return;
        long elapsed = SystemClock.uptimeMillis() - st.startMs;
        if (elapsed > 20_000L) {
            Prefs.appendLog(mService, "[myMusic] 操作超时: " + st.query);
            return;
        }

        String[] info = new String[3];
        AccessibilityNodeInfo root = mService.getTopAppWindowRoot(info);
        String topPkg = info[0] != null ? info[0] : "";
        boolean imeVisible = "1".equals(info[1]);
        try {
            if (root == null || !PKG_MY_MUSIC.equals(topPkg)) {
                scheduleNext(st.gen, new Runnable() {
                    @Override
                    public void run() {
                        stepMyMusic(st);
                    }
                }, 400L);
                return;
            }

            // Phase A: Before submitting query
            if (!st.textSubmitted) {
                AccessibilityNodeInfo editNode = findEditText(root, new int[]{0});
                if (editNode != null) {
                    try {
                        // Ensure 单曲 tab is selected if visible on the search input page
                        AccessibilityNodeInfo singleTab = findNodeByExactTextWithClickableParent(root, "单曲", false);
                        if (singleTab != null) {
                            try {
                                mService.performClickOrParentClick(singleTab);
                            } finally {
                                singleTab.recycle();
                            }
                        }

                        // CRITICAL: Call ACTION_SET_TEXT directly WITHOUT ACTION_FOCUS so SogouIME
                        // does NOT pop up and cover the search submit button!
                        Bundle args = new Bundle();
                        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, st.query);
                        boolean setOk = editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                        if (!setOk) {
                            setOk = mService.injectEditableNode(editNode, st.query, true);
                        }
                        Log.i(TAG, "myMusic set EditText (no-focus) '" + st.query + "' -> " + setOk);
                    } finally {
                        editNode.recycle();
                    }

                    st.textSubmitted = true;
                    st.submittedAtMs = SystemClock.uptimeMillis();
                    scheduleNext(st.gen, new Runnable() {
                        @Override
                        public void run() {
                            clickMyMusicSearchSubmit(st);
                        }
                    }, 350L);
                    return;
                }

                // If currently on a previous search results page ("修改搜索词：..."), click it to reopen EditText
                AccessibilityNodeInfo modifySearch = findNodeByDescPrefix(root, "修改搜索词");
                if (modifySearch != null) {
                    try {
                        if (!st.editClickedForReset) {
                            st.editClickedForReset = true;
                            Log.i(TAG, "myMusic on prior results page; clicking 修改搜索词");
                            mService.performClickOrParentClick(modifySearch);
                        }
                    } finally {
                        modifySearch.recycle();
                    }
                    scheduleNext(st.gen, new Runnable() {
                        @Override
                        public void run() {
                            stepMyMusic(st);
                        }
                    }, 450L);
                    return;
                }

                // Otherwise we might be on Home / Charts / Player page -> click sidebar "搜索" icon
                AccessibilityNodeInfo sidebarSearch = findSidebarSearchNode(root);
                if (sidebarSearch != null) {
                    try {
                        if (!st.clickedSidebarSearch) {
                            st.clickedSidebarSearch = true;
                            Log.i(TAG, "myMusic clicking sidebar 搜索 icon");
                            mService.performClickOrParentClick(sidebarSearch);
                        }
                    } finally {
                        sidebarSearch.recycle();
                    }
                    scheduleNext(st.gen, new Runnable() {
                        @Override
                        public void run() {
                            stepMyMusic(st);
                        }
                    }, 500L);
                    return;
                }

                // If in full-screen player/lyrics overlay, press BACK once
                if (!st.triedBackFromPlayer && elapsed > 1200L) {
                    st.triedBackFromPlayer = true;
                    Log.i(TAG, "myMusic pressing BACK to exit fullscreen overlay");
                    mService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                }

                scheduleNext(st.gen, new Runnable() {
                    @Override
                    public void run() {
                        stepMyMusic(st);
                    }
                }, 450L);
                return;
            }

            // Phase B: After submitting query -> wait for results & auto-play
            AccessibilityNodeInfo stillEdit = findEditText(root, new int[]{0});
            if (stillEdit != null) {
                stillEdit.recycle();
                if (imeVisible && !st.dismissedIme) {
                    st.dismissedIme = true;
                    Log.i(TAG, "myMusic dismissing stray IME with BACK");
                    mService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                    scheduleNext(st.gen, new Runnable() {
                        @Override
                        public void run() {
                            clickMyMusicSearchSubmit(st);
                        }
                    }, 400L);
                    return;
                }
                if (SystemClock.uptimeMillis() - st.submittedAtMs > 1000L && st.submitRetries < 3) {
                    st.submitRetries++;
                    st.submittedAtMs = SystemClock.uptimeMillis();
                    clickMyMusicSearchSubmit(st);
                    return;
                }
                scheduleNext(st.gen, new Runnable() {
                    @Override
                    public void run() {
                        stepMyMusic(st);
                    }
                }, 400L);
                return;
            }

            // We are on the search results page!
            if (st.resultsEnteredAtMs == 0L) {
                st.resultsEnteredAtMs = SystemClock.uptimeMillis();
            }

            // 1. Best case: "最佳匹配" card has clickable "播放" button (desc == "播放")
            AccessibilityNodeInfo playBtn = findNodeByExactDesc(root, "播放");
            if (playBtn != null) {
                String title = findBestMatchTitle(root);
                try {
                    boolean ok = mService.performClickOrParentClick(playBtn);
                    Log.i(TAG, "myMusic clicked 最佳匹配 播放 button (title=" + title + ") -> " + ok);
                } finally {
                    playBtn.recycle();
                }
                String label = title.isEmpty() ? st.query : title;
                Prefs.appendLog(mService, "[myMusic] 已开始播放: " + label + " ✓");
                mService.showToastIfEnabled("正在播放: " + label);
                return;
            }

            // 2. If landed on 歌手/歌单/专辑 tab instead of 单曲 tab, click 单曲 tab
            if (!st.clickedSingleTabOnResults) {
                boolean isNonTrackTab = hasDescPrefix(root, "歌手：")
                        || hasDescPrefix(root, "在网易云音乐打开")
                        || hasDescPrefix(root, "歌单：")
                        || hasDescPrefix(root, "专辑：");
                if (isNonTrackTab) {
                    AccessibilityNodeInfo singleTab = findNodeByExactTextWithClickableParent(root, "单曲", false);
                    if (singleTab != null) {
                        st.clickedSingleTabOnResults = true;
                        try {
                            Log.i(TAG, "myMusic switching results tab to 单曲");
                            mService.performClickOrParentClick(singleTab);
                        } finally {
                            singleTab.recycle();
                        }
                        scheduleNext(st.gen, new Runnable() {
                            @Override
                            public void run() {
                                stepMyMusic(st);
                            }
                        }, 600L);
                        return;
                    }
                }
            }

            // 3. Fallback after 3.2s on results: click first track row (row containing desc="更多操作：...")
            if (SystemClock.uptimeMillis() - st.resultsEnteredAtMs > 3200L) {
                AccessibilityNodeInfo firstSongRow = findFirstMyMusicSongRow(root);
                if (firstSongRow != null) {
                    try {
                        boolean ok = mService.performClickOrParentClick(firstSongRow);
                        Log.i(TAG, "myMusic clicked first track row fallback -> " + ok);
                    } finally {
                        firstSongRow.recycle();
                    }
                    Prefs.appendLog(mService, "[myMusic] 已点击首条歌曲: " + st.query + " ✓");
                    mService.showToastIfEnabled("正在播放: " + st.query);
                    return;
                }
            }

            scheduleNext(st.gen, new Runnable() {
                @Override
                public void run() {
                    stepMyMusic(st);
                }
            }, 400L);
        } finally {
            if (root != null) {
                try { root.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    private void clickMyMusicSearchSubmit(final MyMusicState st) {
        if (st.gen != mTaskGen) return;
        AccessibilityNodeInfo root = mService.getTopAppWindowRoot(null);
        if (root != null) {
            try {
                // Prefer the "联想" instant-search row ("搜索“周杰伦”") or the bottom "搜索" submit button
                AccessibilityNodeInfo submitBtn = findMyMusicSearchSubmitButton(root);
                if (submitBtn != null) {
                    try {
                        boolean ok = mService.performClickOrParentClick(submitBtn);
                        Log.i(TAG, "myMusic clicked search submit button (retry=" + st.submitRetries + ") -> " + ok);
                    } finally {
                        submitBtn.recycle();
                    }
                } else {
                    Log.w(TAG, "myMusic 搜索 submit button not found");
                }
            } finally {
                root.recycle();
            }
        }
        scheduleNext(st.gen, new Runnable() {
            @Override
            public void run() {
                stepMyMusic(st);
            }
        }, 550L);
    }

    /**
     * Finds the clickable search trigger on myMusic's search page:
     * 1. Bottom submit button: TextView("搜索") whose parent View is clickable (top > 400).
     * 2. Suggestion direct search item: TextView("搜索“<query>”") whose parent View is clickable.
     * Note: Scans without requiring isVisibleToUser() so even if an IME briefly overlapped the
     * bottom button, ACTION_CLICK still reaches the Compose Semantics node directly!
     */
    private AccessibilityNodeInfo findMyMusicSearchSubmitButton(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> matches = new ArrayList<AccessibilityNodeInfo>();
        collectNodesByExactText(root, "搜索", matches, new int[]{0}, false);
        AccessibilityNodeInfo best = null;
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : matches) {
            AccessibilityNodeInfo clickable = getSelfOrClickableParent(n);
            if (clickable != null) {
                clickable.getBoundsInScreen(r);
                if (best == null || r.top > 400) {
                    if (best != null) best.recycle();
                    best = clickable;
                } else {
                    clickable.recycle();
                }
            }
            n.recycle();
        }
        if (best != null) return best;

        // Fallback: suggestion button "搜索“...”" on the right panel
        List<AccessibilityNodeInfo> sugMatches = new ArrayList<AccessibilityNodeInfo>();
        collectNodesByTextPrefix(root, "搜索“", sugMatches, new int[]{0}, false);
        for (AccessibilityNodeInfo n : sugMatches) {
            if (best == null) {
                best = getSelfOrClickableParent(n);
            }
            n.recycle();
        }
        return best;
    }

    private AccessibilityNodeInfo findSidebarSearchNode(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> list = new ArrayList<AccessibilityNodeInfo>();
        collectNodesByExactDesc(root, "搜索", list, new int[]{0});
        AccessibilityNodeInfo best = null;
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : list) {
            n.getBoundsInScreen(r);
            if (r.left < 200) {
                AccessibilityNodeInfo c = getSelfOrClickableParent(n);
                if (c != null) {
                    if (best != null) best.recycle();
                    best = c;
                }
            }
            n.recycle();
        }
        return best;
    }

    private String findBestMatchTitle(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> texts = new ArrayList<AccessibilityNodeInfo>();
        collectAllTextNodes(root, texts, new int[]{0});
        String found = "";
        for (int i = 0; i < texts.size(); i++) {
            CharSequence cs = texts.get(i).getText();
            if (cs != null && "最佳匹配".equals(cs.toString().trim()) && i + 1 < texts.size()) {
                CharSequence next = texts.get(i + 1).getText();
                if (next != null) {
                    found = next.toString().trim();
                }
                break;
            }
        }
        for (AccessibilityNodeInfo n : texts) n.recycle();
        return found;
    }

    private AccessibilityNodeInfo findFirstMyMusicSongRow(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> moreBtns = new ArrayList<AccessibilityNodeInfo>();
        collectNodesByDescPrefix(root, "更多操作：", moreBtns, new int[]{0});
        AccessibilityNodeInfo bestRow = null;
        int bestTop = Integer.MAX_VALUE;
        Rect r = new Rect();
        for (AccessibilityNodeInfo btn : moreBtns) {
            AccessibilityNodeInfo cur = btn.getParent();
            int depth = 0;
            while (cur != null && depth < 5) {
                cur.getBoundsInScreen(r);
                if (cur.isClickable() && r.width() > 500 && r.left >= 550) {
                    if (r.top < bestTop) {
                        if (bestRow != null) bestRow.recycle();
                        bestRow = AccessibilityNodeInfo.obtain(cur);
                        bestTop = r.top;
                    }
                    cur.recycle();
                    break;
                }
                AccessibilityNodeInfo next = cur.getParent();
                cur.recycle();
                cur = next;
                depth++;
            }
            btn.recycle();
        }
        return bestRow;
    }

    // =========================================================================
    // 2. 我的电视 (top.yogiczy.mytv.tv) Instant Channel Switch via :10481/api/configs
    // =========================================================================

    private boolean executeWatchChannel(final int gen, final VoiceCommandParser.ParsedChannel channel) {
        if (channel == null) return false;
        if (!isPackageInstalled(PKG_MY_TV)) {
            Prefs.appendLog(mService, "[语音指令] 未安装 我的电视 (" + PKG_MY_TV + ")");
            mService.showToastIfEnabled("未安装「我的电视」应用");
            return false;
        }

        Prefs.appendLog(mService, "[语音指令→我的电视] 切换频道: " + channel.canonical);
        mService.showToastIfEnabled("我的电视 切换: " + channel.canonical);

        mBgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                runMyTvSwitchBackground(gen, channel);
            }
        });
        return true;
    }

    private void runMyTvSwitchBackground(final int gen, final VoiceCommandParser.ParsedChannel target) {
        if (gen != mTaskGen) return;

        // 1. Read live config from 我的电视's built-in loopback server (127.0.0.1:10481)
        String cfgBody = httpGet(MY_TV_CONFIGS_URL, 1500);
        if (cfgBody == null) {
            // 我的电视 isn't running yet -> launch it so its :10481 server comes online!
            Log.i(TAG, "我的电视 :10481 not listening yet; launching 我的电视 first");
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (gen != mTaskGen) return;
                    launchMyTvActivity(false);
                }
            });
            for (int attempt = 0; attempt < 16 && gen == mTaskGen; attempt++) {
                SystemClock.sleep(450L);
                cfgBody = httpGet(MY_TV_CONFIGS_URL, 1500);
                if (cfgBody != null) break;
            }
        }

        if (gen != mTaskGen) return;
        if (cfgBody == null) {
            Log.e(TAG, "我的电视 :10481/api/configs unreachable after launch");
            Prefs.appendLog(mService, "[我的电视] 无法连接本地设置服务 (:10481)");
            mService.showToastIfEnabled("我的电视 服务未就绪，请稍后再试");
            return;
        }

        try {
            JSONObject cfg = new JSONObject(cfgBody);
            JSONObject src = cfg.optJSONObject("iptvSourceCurrent");
            String playlistUrl = src != null ? src.optString("url", "") : "";
            Set<String> hiddenGroups = new HashSet<String>();
            JSONArray hiddenArr = cfg.optJSONArray("iptvChannelGroupHiddenList");
            if (hiddenArr != null) {
                for (int i = 0; i < hiddenArr.length(); i++) {
                    String g = hiddenArr.optString(i, "");
                    if (!g.isEmpty()) hiddenGroups.add(g);
                }
            }

            if (playlistUrl.isEmpty() || (!playlistUrl.startsWith("http://") && !playlistUrl.startsWith("https://"))) {
                Log.w(TAG, "我的电视 playlistUrl unsupported: " + playlistUrl);
                Prefs.appendLog(mService, "[我的电视] 直播源地址非 HTTP: " + playlistUrl);
                mService.showToastIfEnabled("无法读取当前直播源频道列表");
                return;
            }

            List<ChannelEntry> channels = getOrFetchPlaylist(playlistUrl, hiddenGroups);
            if (gen != mTaskGen) return;
            if (channels == null || channels.isEmpty()) {
                Prefs.appendLog(mService, "[我的电视] 拉取直播源频道列表失败");
                mService.showToastIfEnabled("拉取频道列表失败");
                return;
            }

            ChannelEntry best = findBestChannelEntry(channels, target);
            if (best == null) {
                Prefs.appendLog(mService, "[我的电视] 未在 " + channels.size() + " 个频道中找到: " + target.canonical);
                mService.showToastIfEnabled("未找到频道: " + target.canonical);
                return;
            }

            int prevIdx = cfg.optInt("iptvLastChannelIdx", -1);
            Log.i(TAG, "我的电视 resolved '" + target.canonical + "' -> idx=" + best.index
                    + " (No." + (best.index + 1) + ") [" + best.group + "] " + best.name
                    + " (prevIdx=" + prevIdx + ")");

            cfg.put("iptvLastChannelIdx", best.index);
            String postResp = httpPostJson(MY_TV_CONFIGS_URL, cfg.toString(), 2500);
            if (postResp == null) {
                Prefs.appendLog(mService, "[我的电视] 写入频道索引失败");
                mService.showToastIfEnabled("切台指令发送失败");
                return;
            }

            if (gen != mTaskGen) return;
            final ChannelEntry chosen = best;
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (gen != mTaskGen) return;
                    // Relaunch MainActivity with CLEAR_TASK so 我的电视 immediately loads
                    // the updated iptvLastChannelIdx!
                    boolean ok = launchMyTvActivity(true);
                    Prefs.appendLog(mService, "[我的电视] 已切换到: " + chosen.name
                            + " (No." + (chosen.index + 1) + ")" + (ok ? " ✓" : " ✗"));
                    mService.showToastIfEnabled("已切换到: " + chosen.name);
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "runMyTvSwitchBackground error", t);
            Prefs.appendLog(mService, "[我的电视] 切台异常: " + t.getMessage());
        }
    }

    private boolean launchMyTvActivity(boolean clearTask) {
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(PKG_MY_TV, ACT_MY_TV));
            int flags = Intent.FLAG_ACTIVITY_NEW_TASK;
            if (clearTask) {
                flags |= Intent.FLAG_ACTIVITY_CLEAR_TASK;
            } else {
                flags |= Intent.FLAG_ACTIVITY_SINGLE_TOP;
            }
            intent.addFlags(flags);
            mService.startActivity(intent);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "launchMyTvActivity failed", t);
            return false;
        }
    }

    private List<ChannelEntry> getOrFetchPlaylist(String playlistUrl, Set<String> hiddenGroups) {
        String cacheKey = playlistUrl + "|" + hiddenGroups.toString();
        long now = SystemClock.uptimeMillis();
        synchronized (mPlaylistLock) {
            if (mCachedChannels != null
                    && cacheKey.equals(mCachedPlaylistKey)
                    && (now - mCachedPlaylistTimeMs) < PLAYLIST_CACHE_TTL_MS) {
                return mCachedChannels;
            }
        }

        String raw = httpGet(playlistUrl, 8000);
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }

        List<ChannelEntry> parsed = parsePlaylistMatchingMyTv(raw, hiddenGroups);
        if (!parsed.isEmpty()) {
            synchronized (mPlaylistLock) {
                mCachedPlaylistKey = cacheKey;
                mCachedPlaylistTimeMs = SystemClock.uptimeMillis();
                mCachedChannels = parsed;
            }
            Log.i(TAG, "Cached 我的电视 playlist: " + parsed.size() + " unique channels from " + playlistUrl);
        }
        return parsed;
    }

    /**
     * Parses M3U (#EXTINF) or TVBox TXT (#genre#) playlist in the exact group-preserved
     * deduplicated order used by top.yogiczy.mytv.tv to assign iptvLastChannelIdx.
     */
    private List<ChannelEntry> parsePlaylistMatchingMyTv(String content, Set<String> hiddenGroups) {
        LinkedHashMap<String, LinkedHashSet<String>> grouped = new LinkedHashMap<String, LinkedHashSet<String>>();
        String[] lines = content.split("\\r?\\n");
        boolean isM3u = content.contains("#EXTINF:");

        if (isM3u) {
            String curGroup = null;
            String curName = null;
            for (String line : lines) {
                String s = line.trim();
                if (s.isEmpty()) continue;
                if (s.startsWith("#EXTINF:")) {
                    Matcher m = GROUP_TITLE_PATTERN.matcher(s);
                    curGroup = m.find() ? m.group(1).trim() : "其他";
                    if (curGroup.isEmpty()) curGroup = "其他";
                    int lastComma = s.lastIndexOf(',');
                    curName = lastComma >= 0 ? s.substring(lastComma + 1).trim() : "";
                } else if (!s.startsWith("#") && curName != null && !curName.isEmpty()) {
                    if (hiddenGroups == null || !hiddenGroups.contains(curGroup)) {
                        LinkedHashSet<String> set = grouped.get(curGroup);
                        if (set == null) {
                            set = new LinkedHashSet<String>();
                            grouped.put(curGroup, set);
                        }
                        set.add(curName);
                    }
                    curGroup = null;
                    curName = null;
                }
            }
        } else {
            // TVBox TXT format: "<group>,#genre#" followed by "<channelName>,<url>"
            String curGroup = "其他";
            for (String line : lines) {
                String s = line.trim();
                if (s.isEmpty() || s.startsWith("#")) continue;
                int comma = s.indexOf(',');
                if (comma <= 0) continue;
                String left = s.substring(0, comma).trim();
                String right = s.substring(comma + 1).trim();
                if ("#genre#".equalsIgnoreCase(right)) {
                    curGroup = left.isEmpty() ? "其他" : left;
                } else if (!left.isEmpty() && !right.isEmpty()) {
                    if (hiddenGroups == null || !hiddenGroups.contains(curGroup)) {
                        LinkedHashSet<String> set = grouped.get(curGroup);
                        if (set == null) {
                            set = new LinkedHashSet<String>();
                            grouped.put(curGroup, set);
                        }
                        set.add(left);
                    }
                }
            }
        }

        List<ChannelEntry> result = new ArrayList<ChannelEntry>();
        int idx = 0;
        for (Map.Entry<String, LinkedHashSet<String>> ge : grouped.entrySet()) {
            String g = ge.getKey();
            for (String name : ge.getValue()) {
                result.add(new ChannelEntry(idx++, g, name));
            }
        }
        return result;
    }

    private ChannelEntry findBestChannelEntry(List<ChannelEntry> channels, VoiceCommandParser.ParsedChannel target) {
        ChannelEntry best = null;
        int bestScore = 0;
        for (ChannelEntry ch : channels) {
            int base = VoiceCommandParser.scoreChannelMatch(target, ch.name);
            if (base < 78) continue;
            int total = base;
            // Small priority bonus for preferred group order (e.g. 央视频道 / 卫视频道 / 体育频道)
            if (target.preferredGroups != null) {
                int gi = target.preferredGroups.indexOf(ch.group);
                if (gi >= 0) {
                    total += Math.max(1, 6 - gi);
                }
            }
            if (best == null || total > bestScore) {
                best = ch;
                bestScore = total;
            }
        }
        return best;
    }

    private String httpGet(String urlStr, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("User-Agent", "TclVoiceInput/1.1");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            return readStreamUtf8(conn.getInputStream());
        } catch (Throwable t) {
            Log.d(TAG, "httpGet(" + urlStr + ") failed: " + t.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String httpPostJson(String urlStr, String jsonBody, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            return readStreamUtf8(conn.getInputStream());
        } catch (Throwable t) {
            Log.w(TAG, "httpPostJson(" + urlStr + ") failed: " + t.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String readStreamUtf8(InputStream is) throws Exception {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { is.close(); } catch (Throwable ignored) {}
        }
    }

    // =========================================================================
    // 3. Open App & Media / Volume / Navigation Controls
    // =========================================================================

    private boolean executeOpenApp(String appQuery) {
        if (appQuery == null || appQuery.trim().isEmpty()) return false;
        String q = appQuery.trim().toLowerCase(Locale.US).replace(" ", "");

        String knownPkg = resolveKnownAppAlias(q);
        if (knownPkg != null && isPackageInstalled(knownPkg)) {
            boolean ok = launchPackage(knownPkg);
            Prefs.appendLog(mService, "[语音指令] 打开应用: " + appQuery + (ok ? " ✓" : " ✗"));
            mService.showToastIfEnabled("正在打开: " + appQuery);
            return ok;
        }

        PackageManager pm = mService.getPackageManager();
        Set<String> seenPkgs = new HashSet<String>();
        String bestPkg = null;
        String bestLabel = null;
        int bestScore = 0;

        String[] categories = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
        for (String cat : categories) {
            Intent queryIntent = new Intent(Intent.ACTION_MAIN);
            queryIntent.addCategory(cat);
            List<ResolveInfo> infos = pm.queryIntentActivities(queryIntent, 0);
            if (infos == null) continue;
            for (ResolveInfo ri : infos) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (seenPkgs.contains(pkg)) continue;
                seenPkgs.add(pkg);
                CharSequence lblCs = ri.loadLabel(pm);
                String lbl = lblCs != null ? lblCs.toString().trim() : "";
                String lblNorm = lbl.toLowerCase(Locale.US).replace(" ", "");
                int score = 0;
                if (lblNorm.equals(q)) score = 100;
                else if (lblNorm.startsWith(q) || (q.startsWith(lblNorm) && lblNorm.length() >= 2)) score = 85;
                else if (lblNorm.contains(q)) score = 70;
                if (score > bestScore) {
                    bestScore = score;
                    bestPkg = pkg;
                    bestLabel = lbl;
                }
            }
        }

        if (bestPkg != null) {
            boolean ok = launchPackage(bestPkg);
            Prefs.appendLog(mService, "[语音指令] 打开应用: " + bestLabel + (ok ? " ✓" : " ✗"));
            mService.showToastIfEnabled("正在打开: " + bestLabel);
            return ok;
        }

        Prefs.appendLog(mService, "[语音指令] 未找到应用: " + appQuery);
        mService.showToastIfEnabled("未找到应用: " + appQuery);
        return false;
    }

    private String resolveKnownAppAlias(String q) {
        if (q.contains("我的电视") || q.equals("mytv") || q.equals("电视直播") || q.equals("直播")) {
            return PKG_MY_TV;
        }
        if (q.contains("mymusic") || q.contains("我的音乐") || q.equals("音乐") || q.equals("听歌")) {
            return PKG_MY_MUSIC;
        }
        if (q.contains("米家") || q.equals("mijia") || q.equals("mihome")) {
            return "com.xiaomi.smarthome.tv.global4";
        }
        if (q.contains("youtube") || q.contains("油管") || q.contains("优兔")) {
            return isPackageInstalled("com.amazon.firetv.youtube")
                    ? "com.amazon.firetv.youtube" : "com.google.android.youtube.tv";
        }
        if (q.contains("红果")) {
            return "rocks.aston.hongguotv.mpv";
        }
        if (q.contains("emby")) {
            return "tv.emby.embyatv";
        }
        if (q.contains("抖音")) {
            return "dev.margbug.mydouyin.tv";
        }
        if (q.contains("飞牛") || q.contains("trim")) {
            return "com.trim.tv";
        }
        if (q.contains("小电视") || q.contains("b站") || q.contains("哔哩")) {
            return "com.xiaodianshi.tv.yst";
        }
        if (q.contains("看看")) {
            return "com.kkys.tv1";
        }
        return null;
    }

    private boolean executeMediaControl(VoiceCommandParser.MediaAction action) {
        if (action == null) return false;
        AudioManager am = (AudioManager) mService.getSystemService(Context.AUDIO_SERVICE);
        switch (action) {
            case PAUSE:
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE);
                Prefs.appendLog(mService, "[语音指令] 暂停播放 ✓");
                mService.showToastIfEnabled("已暂停播放");
                return true;
            case PLAY:
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY);
                Prefs.appendLog(mService, "[语音指令] 继续播放 ✓");
                mService.showToastIfEnabled("继续播放");
                return true;
            case NEXT:
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT);
                Prefs.appendLog(mService, "[语音指令] 下一首 ✓");
                mService.showToastIfEnabled("下一首");
                return true;
            case PREVIOUS:
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
                Prefs.appendLog(mService, "[语音指令] 上一首 ✓");
                mService.showToastIfEnabled("上一首");
                return true;
            case VOL_UP:
                if (am != null) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                }
                Prefs.appendLog(mService, "[语音指令] 调大音量 ✓");
                return true;
            case VOL_DOWN:
                if (am != null) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                }
                Prefs.appendLog(mService, "[语音指令] 调小音量 ✓");
                return true;
            case MUTE_TOGGLE:
                if (am != null) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI);
                }
                Prefs.appendLog(mService, "[语音指令] 静音切换 ✓");
                return true;
            case HOME:
                mService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
                Prefs.appendLog(mService, "[语音指令] 返回桌面 ✓");
                return true;
            case BACK:
                mService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                Prefs.appendLog(mService, "[语音指令] 返回 ✓");
                return true;
            default:
                return false;
        }
    }

    private void dispatchMediaKey(AudioManager am, int keyCode) {
        if (am == null) return;
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
    }

    // =========================================================================
    // Shared Accessibility Tree Helpers
    // =========================================================================

    private void scheduleNext(final int gen, final Runnable r, long delayMs) {
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen == mTaskGen) {
                    r.run();
                }
            }
        }, delayMs);
    }

    private boolean isPackageInstalled(String pkg) {
        try {
            mService.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean launchPackage(String pkg) {
        try {
            PackageManager pm = mService.getPackageManager();
            Intent intent = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (intent == null) {
                intent = pm.getLaunchIntentForPackage(pkg);
            }
            if (intent == null) return false;
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            mService.startActivity(intent);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "launchPackage failed for " + pkg, t);
            return false;
        }
    }

    private AccessibilityNodeInfo getSelfOrClickableParent(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isClickable()) return AccessibilityNodeInfo.obtain(node);
        AccessibilityNodeInfo p = node.getParent();
        if (p != null) {
            if (p.isClickable()) return p;
            p.recycle();
        }
        return null;
    }

    private AccessibilityNodeInfo findEditText(AccessibilityNodeInfo node, int[] visited) {
        if (node == null || visited[0] >= MAX_DFS_NODES) return null;
        visited[0]++;
        if (node.isEditable()) {
            return AccessibilityNodeInfo.obtain(node);
        }
        int c = node.getChildCount();
        for (int i = 0; i < c && visited[0] < MAX_DFS_NODES; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    AccessibilityNodeInfo hit = findEditText(child, visited);
                    if (hit != null) return hit;
                } finally {
                    child.recycle();
                }
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findNodeByExactTextWithClickableParent(AccessibilityNodeInfo root, String text, boolean requireVisible) {
        List<AccessibilityNodeInfo> list = new ArrayList<AccessibilityNodeInfo>();
        collectNodesByExactText(root, text, list, new int[]{0}, requireVisible);
        AccessibilityNodeInfo res = null;
        for (AccessibilityNodeInfo n : list) {
            if (res == null) {
                res = getSelfOrClickableParent(n);
            }
            n.recycle();
        }
        return res;
    }

    private void collectNodesByExactText(AccessibilityNodeInfo node, String target,
                                         List<AccessibilityNodeInfo> out, int[] visited, boolean requireVisible) {
        if (node == null || visited[0] >= MAX_DFS_NODES) return;
        visited[0]++;
        if (!requireVisible || node.isVisibleToUser()) {
            CharSequence cs = node.getText();
            if (cs != null && target.equals(cs.toString().trim())) {
                out.add(AccessibilityNodeInfo.obtain(node));
            }
        }
        int c = node.getChildCount();
        for (int i = 0; i < c && visited[0] < MAX_DFS_NODES; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    collectNodesByExactText(child, target, out, visited, requireVisible);
                } finally {
                    child.recycle();
                }
            }
        }
    }

    private void collectNodesByTextPrefix(AccessibilityNodeInfo node, String prefix,
                                          List<AccessibilityNodeInfo> out, int[] visited, boolean requireVisible) {
        if (node == null || visited[0] >= MAX_DFS_NODES) return;
        visited[0]++;
        if (!requireVisible || node.isVisibleToUser()) {
            CharSequence cs = node.getText();
            if (cs != null && cs.toString().trim().startsWith(prefix)) {
                out.add(AccessibilityNodeInfo.obtain(node));
            }
        }
        int c = node.getChildCount();
        for (int i = 0; i < c && visited[0] < MAX_DFS_NODES; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    collectNodesByTextPrefix(child, prefix, out, visited, requireVisible);
                } finally {
                    child.recycle();
                }
            }
        }
    }

    private AccessibilityNodeInfo findNodeByExactDesc(AccessibilityNodeInfo root, String desc) {
        List<AccessibilityNodeInfo> list = new ArrayList<AccessibilityNodeInfo>();
        collectNodesByExactDesc(root, desc, list, new int[]{0});
        AccessibilityNodeInfo res = null;
        for (AccessibilityNodeInfo n : list) {
            if (res == null) {
                res = getSelfOrClickableParent(n);
                if (res == null) res = AccessibilityNodeInfo.obtain(n);
            }
            n.recycle();
        }
        return res;
    }

    private void collectNodesByExactDesc(AccessibilityNodeInfo node, String target,
                                         List<AccessibilityNodeInfo> out, int[] visited) {
        if (node == null || visited[0] >= MAX_DFS_NODES) return;
        visited[0]++;
        if (node.isVisibleToUser()) {
            CharSequence cs = node.getContentDescription();
            if (cs != null && target.equals(cs.toString().trim())) {
                out.add(AccessibilityNodeInfo.obtain(node));
            }
        }
        int c = node.getChildCount();
        for (int i = 0; i < c && visited[0] < MAX_DFS_NODES; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    collectNodesByExactDesc(child, target, out, visited);
                } finally {
                    child.recycle();
                }
            }
        }
    }

    private AccessibilityNodeInfo findNodeByDescPrefix(AccessibilityNodeInfo root, String prefix) {
        List<AccessibilityNodeInfo> list = new ArrayList<AccessibilityNodeInfo>();
        collectNodesByDescPrefix(root, prefix, list, new int[]{0});
        AccessibilityNodeInfo res = null;
        for (AccessibilityNodeInfo n : list) {
            if (res == null) {
                res = getSelfOrClickableParent(n);
                if (res == null) res = AccessibilityNodeInfo.obtain(n);
            }
            n.recycle();
        }
        return res;
    }

    private boolean hasDescPrefix(AccessibilityNodeInfo root, String prefix) {
        AccessibilityNodeInfo n = findNodeByDescPrefix(root, prefix);
        if (n != null) {
            n.recycle();
            return true;
        }
        return false;
    }

    private void collectNodesByDescPrefix(AccessibilityNodeInfo node, String prefix,
                                          List<AccessibilityNodeInfo> out, int[] visited) {
        if (node == null || visited[0] >= MAX_DFS_NODES) return;
        visited[0]++;
        if (node.isVisibleToUser()) {
            CharSequence cs = node.getContentDescription();
            if (cs != null && cs.toString().trim().startsWith(prefix)) {
                out.add(AccessibilityNodeInfo.obtain(node));
            }
        }
        int c = node.getChildCount();
        for (int i = 0; i < c && visited[0] < MAX_DFS_NODES; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    collectNodesByDescPrefix(child, prefix, out, visited);
                } finally {
                    child.recycle();
                }
            }
        }
    }

    private void collectAllTextNodes(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> out, int[] visited) {
        if (node == null || visited[0] >= MAX_DFS_NODES) return;
        visited[0]++;
        if (node.isVisibleToUser() && node.getText() != null && node.getText().length() > 0) {
            out.add(AccessibilityNodeInfo.obtain(node));
        }
        int c = node.getChildCount();
        for (int i = 0; i < c && visited[0] < MAX_DFS_NODES; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    collectAllTextNodes(child, out, visited);
                } finally {
                    child.recycle();
                }
            }
        }
    }
}
