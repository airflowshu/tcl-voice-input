package com.wangts.tclvoiceinput;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-local Chinese voice command parser and TV channel normalizer.
 * Zero network dependency; converts TCL Walleve ASR text into actionable intents:
 * - WATCH_CHANNEL : launch 我的电视 (top.yogiczy.mytv.tv) and switch channel
 * - PLAY_MUSIC    : launch myMusic (com.github.mytv.music), search and play
 * - OPEN_APP      : launch matching installed TV app
 * - MEDIA_CONTROL : pause/resume/next/prev/volume/home/back
 */
public final class VoiceCommandParser {

    public enum CommandType {
        WATCH_CHANNEL,
        PLAY_MUSIC,
        OPEN_APP,
        MEDIA_CONTROL
    }

    public enum MediaAction {
        PLAY,
        PAUSE,
        NEXT,
        PREVIOUS,
        VOL_UP,
        VOL_DOWN,
        MUTE_TOGGLE,
        HOME,
        BACK
    }

    public static final class ParsedChannel {
        public final String rawQuery;
        public final String canonical;
        public final boolean isCctvNumbered;
        public final String cctvNumber;    // e.g. "5", "13", "4K"
        public final boolean cctvPlus;     // true for CCTV-5+
        public final List<String> preferredGroups;

        ParsedChannel(String rawQuery, String canonical, boolean isCctvNumbered,
                      String cctvNumber, boolean cctvPlus, List<String> preferredGroups) {
            this.rawQuery = rawQuery;
            this.canonical = canonical;
            this.isCctvNumbered = isCctvNumbered;
            this.cctvNumber = cctvNumber;
            this.cctvPlus = cctvPlus;
            this.preferredGroups = preferredGroups;
        }
    }

    public static final class Command {
        public final CommandType type;
        public final String rawText;
        public final String query;
        public final ParsedChannel channel;
        public final MediaAction mediaAction;

        private Command(CommandType type, String rawText, String query,
                        ParsedChannel channel, MediaAction mediaAction) {
            this.type = type;
            this.rawText = rawText;
            this.query = query;
            this.channel = channel;
            this.mediaAction = mediaAction;
        }

        static Command watchChannel(String rawText, ParsedChannel ch) {
            return new Command(CommandType.WATCH_CHANNEL, rawText, ch.canonical, ch, null);
        }

        static Command playMusic(String rawText, String musicQuery) {
            return new Command(CommandType.PLAY_MUSIC, rawText, musicQuery, null, null);
        }

        static Command openApp(String rawText, String appQuery) {
            return new Command(CommandType.OPEN_APP, rawText, appQuery, null, null);
        }

        static Command media(String rawText, MediaAction action) {
            return new Command(CommandType.MEDIA_CONTROL, rawText, action.name(), null, action);
        }
    }

    private static final Pattern LEADING_POLITE = Pattern.compile(
            "^(?:请|麻烦|帮我|给我|我要|我想|想|要|能不能|可以)?");

    private static final Pattern WATCH_VERB = Pattern.compile(
            "^(?:观看|收看|看直播|看电视|看|切换频道到|切换到|切换|换台到|换台|换到|切台到|切台|切到|转到|调到|播台|打开频道|打开直播|打开)(.+)$");

    private static final Pattern MUSIC_EXPLICIT_SUFFIX = Pattern.compile(
            "^(?:播放|播一下|播|放一首|放首|放一下|放|听一首|听首|听一下|听|点一首|点首|点播|点|来一首|来首|来|搜索|搜一下|搜)?(.+?)(?:的歌曲|的歌|的音乐|这首歌|的专辑|歌曲|歌|音乐)$");

    private static final Pattern MUSIC_STRONG_PREFIX = Pattern.compile(
            "^(?:听歌|点歌|搜歌|放歌|听音乐|播放音乐|放音乐|来一首|来首|放一首|放首|听一首|听首|点一首|点首|播放一首|播放首|用我的音乐播放|用mymusic播放|用音乐播放|在音乐里播放)[：:，,\\s]*(.+)$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern MUSIC_GENERAL_PREFIX = Pattern.compile(
            "^(?:播放|播一下|放一下|放|听一下|听|点播)(.+)$");

    private static final Pattern OPEN_APP_PREFIX = Pattern.compile(
            "^(?:打开|启动|进入|运行)(.+)$");

    private static final Pattern CCTV_PATTERN = Pattern.compile(
            "^(?:cctv|中央电视台|中央台|中央|央视|cc)[-\\s_]*(?:第)?([0-9]{1,2}|[一二两三四五六七八九十]{1,3}|4k|8k)(?:套|台|频道)?(\\+|加|plus)?.*$",
            Pattern.CASE_INSENSITIVE);

    private static final Map<String, String> CCTV_NAMED_ALIASES = new LinkedHashMap<String, String>();
    private static final Map<String, String> CHANNEL_ALIASES = new LinkedHashMap<String, String>();
    private static final Map<String, String> PROVINCE_GROUPS = new LinkedHashMap<String, String>();

    static {
        CCTV_NAMED_ALIASES.put("综合", "CCTV-1");
        CCTV_NAMED_ALIASES.put("财经", "CCTV-2");
        CCTV_NAMED_ALIASES.put("综艺", "CCTV-3");
        CCTV_NAMED_ALIASES.put("中文国际", "CCTV-4");
        CCTV_NAMED_ALIASES.put("国际", "CCTV-4");
        CCTV_NAMED_ALIASES.put("体育赛事", "CCTV-5+");
        CCTV_NAMED_ALIASES.put("体育加", "CCTV-5+");
        CCTV_NAMED_ALIASES.put("体育", "CCTV-5");
        CCTV_NAMED_ALIASES.put("电影", "CCTV-6");
        CCTV_NAMED_ALIASES.put("国防军事", "CCTV-7");
        CCTV_NAMED_ALIASES.put("军事", "CCTV-7");
        CCTV_NAMED_ALIASES.put("电视剧", "CCTV-8");
        CCTV_NAMED_ALIASES.put("纪录片", "CCTV-9");
        CCTV_NAMED_ALIASES.put("纪录", "CCTV-9");
        CCTV_NAMED_ALIASES.put("记录", "CCTV-9");
        CCTV_NAMED_ALIASES.put("科教", "CCTV-10");
        CCTV_NAMED_ALIASES.put("戏曲", "CCTV-11");
        CCTV_NAMED_ALIASES.put("社会与法", "CCTV-12");
        CCTV_NAMED_ALIASES.put("法制", "CCTV-12");
        CCTV_NAMED_ALIASES.put("新闻", "CCTV-13");
        CCTV_NAMED_ALIASES.put("少儿", "CCTV-14");
        CCTV_NAMED_ALIASES.put("音乐", "CCTV-15");
        CCTV_NAMED_ALIASES.put("奥林匹克", "CCTV-16");
        CCTV_NAMED_ALIASES.put("农业农村", "CCTV-17");
        CCTV_NAMED_ALIASES.put("农业", "CCTV-17");

        CHANNEL_ALIASES.put("芒果台", "湖南卫视");
        CHANNEL_ALIASES.put("芒果卫视", "湖南卫视");
        CHANNEL_ALIASES.put("番茄台", "东方卫视");
        CHANNEL_ALIASES.put("蓝台", "浙江卫视");
        CHANNEL_ALIASES.put("荔枝台", "江苏卫视");
        CHANNEL_ALIASES.put("北京台", "北京卫视");
        CHANNEL_ALIASES.put("翡翠", "翡翠台");
        CHANNEL_ALIASES.put("tvb", "翡翠台");
        CHANNEL_ALIASES.put("无线翡翠台", "翡翠台");
        CHANNEL_ALIASES.put("明珠", "明珠台");
        CHANNEL_ALIASES.put("凤凰卫视", "凤凰中文");
        CHANNEL_ALIASES.put("凤凰台", "凤凰中文");
        CHANNEL_ALIASES.put("凤凰资讯台", "凤凰资讯");
        CHANNEL_ALIASES.put("凤凰中文台", "凤凰中文");

        String[] provinces = {
                "福建", "安徽", "广东", "湖南", "上海", "浙江", "江西", "江苏",
                "北京", "辽宁", "海南", "四川", "山东", "山西", "云南", "黑龙江",
                "河北", "贵州", "广西", "内蒙古", "陕西", "吉林", "河南", "甘肃",
                "重庆", "湖北", "天津"
        };
        for (String p : provinces) {
            PROVINCE_GROUPS.put(p, p + "频道");
        }
    }

    private VoiceCommandParser() {}

    /**
     * Parses a cleaned ASR string into a local voice command.
     *
     * @param rawText    Cleaned ASR text.
     * @param strictOnly If true, only matches explicit verb-triggered cross-app commands
     *                   (used when inside YouTube TV or an unfocused search screen so plain
     *                   search terms are never accidentally hijacked).
     */
    public static Command parse(String rawText, boolean strictOnly) {
        if (rawText == null) return null;
        String text = rawText.trim();
        if (text.isEmpty()) return null;

        // Strip trailing filler punctuation/spaces if any remain
        text = stripEdgePunct(text);
        if (text.isEmpty()) return null;

        // 1. Media / Navigation controls (short exact commands, only when not strictOnly)
        if (!strictOnly) {
            MediaAction media = parseMediaAction(text);
            if (media != null) {
                return Command.media(rawText, media);
            }
        }

        // Remove optional polite prefixes ("帮我", "我想", "请", "我要"...)
        String body = LEADING_POLITE.matcher(text).replaceFirst("").trim();
        if (body.isEmpty()) return null;

        // 2. Bare music open ("播放音乐" / "听歌" / "放首歌" / "打开myMusic")
        if (isBareMusicTrigger(body)) {
            return Command.playMusic(rawText, "");
        }

        // 3. Strong music prefixes ("来一首稻香", "点歌周杰伦", "放首晴天", "听歌周杰伦")
        Matcher mStrongMusic = MUSIC_STRONG_PREFIX.matcher(body);
        if (mStrongMusic.matches()) {
            String q = cleanMusicQuery(mStrongMusic.group(1));
            if (!q.isEmpty()) {
                return Command.playMusic(rawText, q);
            }
        }

        // 4. Explicit music suffix ("播放周杰伦的歌曲", "听林俊杰的歌", "周杰伦的歌曲")
        Matcher mMusicSuffix = MUSIC_EXPLICIT_SUFFIX.matcher(body);
        if (mMusicSuffix.matches()) {
            String inner = mMusicSuffix.group(1).trim();
            // Avoid mistaking "观看中央音乐" / "看央视音乐" as music search!
            if (!inner.isEmpty() && !looksLikeTvChannel(body) && !looksLikeTvChannel(inner)) {
                // In strictOnly mode, require an explicit leading verb (not bare "周杰伦的歌")
                boolean hasVerb = startsWithMusicVerb(body);
                if (!strictOnly || hasVerb) {
                    String q = cleanMusicQuery(inner);
                    if (!q.isEmpty()) {
                        return Command.playMusic(rawText, q);
                    }
                }
            }
        }

        // 5. Watch / Switch TV channel ("观看CCTV-5", "看湖南卫视", "切换到央视五套", "打开CCTV5")
        Matcher mWatch = WATCH_VERB.matcher(body);
        if (mWatch.matches()) {
            String target = cleanChannelCandidate(mWatch.group(1));
            if (!target.isEmpty()) {
                boolean isOpenVerb = body.startsWith("打开") && !body.startsWith("打开频道") && !body.startsWith("打开直播");
                if (isOpenVerb) {
                    // "打开CCTV-5" -> TV channel; "打开我的电视" / "打开米家" -> open app
                    if (looksLikeTvChannel(target)) {
                        return Command.watchChannel(rawText, parseChannel(target));
                    }
                    // Fall through to OPEN_APP check below
                } else {
                    // Explicit watch/switch verb ("观看", "看", "切换", "换台", "转到", "调到")
                    // Guard against "看我的电视" -> just open app if it's the app name itself
                    if (isMyTvAppName(target)) {
                        return Command.openApp(rawText, "我的电视");
                    }
                    return Command.watchChannel(rawText, parseChannel(target));
                }
            }
        }

        // 6. General playback verb ("播放...", "听...", "放...")
        //    Check if target looks like a TV channel first ("播放CCTV-5" -> 我的电视);
        //    otherwise route to myMusic ("播放周杰伦", "听晴天", "播放周杰伦的晴天")!
        Matcher mGeneralPlay = MUSIC_GENERAL_PREFIX.matcher(body);
        if (mGeneralPlay.matches()) {
            String target = mGeneralPlay.group(1).trim();
            if (!target.isEmpty()) {
                String chCand = cleanChannelCandidate(target);
                if (looksLikeTvChannel(chCand)) {
                    return Command.watchChannel(rawText, parseChannel(chCand));
                }
                String musicQ = cleanMusicQuery(target);
                if (!musicQ.isEmpty()) {
                    return Command.playMusic(rawText, musicQ);
                }
            }
        }

        // 7. Open app ("打开我的电视", "打开myMusic", "打开米家", "打开YouTube")
        Matcher mOpen = OPEN_APP_PREFIX.matcher(body);
        if (mOpen.matches()) {
            String appTarget = mOpen.group(1).trim();
            if (!appTarget.isEmpty()) {
                if (looksLikeTvChannel(appTarget)) {
                    return Command.watchChannel(rawText, parseChannel(appTarget));
                }
                return Command.openApp(rawText, appTarget);
            }
        }

        // 8. Bare TV channel name outside input boxes ("CCTV-5", "央视五套", "湖南卫视", "翡翠台")
        if (!strictOnly) {
            String chCand = cleanChannelCandidate(body);
            if (!chCand.isEmpty() && looksLikeTvChannel(chCand)) {
                return Command.watchChannel(rawText, parseChannel(chCand));
            }
        }

        return null;
    }

    private static MediaAction parseMediaAction(String t) {
        if ("暂停".equals(t) || "暂停播放".equals(t) || "停止播放".equals(t) || "先暂停".equals(t)) {
            return MediaAction.PAUSE;
        }
        if ("继续播放".equals(t) || "恢复播放".equals(t) || "继续".equals(t)) {
            return MediaAction.PLAY;
        }
        if ("下一首".equals(t) || "切歌".equals(t) || "换一首歌".equals(t) || "换首歌".equals(t) || "下一曲".equals(t)) {
            return MediaAction.NEXT;
        }
        if ("上一首".equals(t) || "上一曲".equals(t)) {
            return MediaAction.PREVIOUS;
        }
        if ("调大音量".equals(t) || "音量加".equals(t) || "大声一点".equals(t) || "声音大一点".equals(t) || "增大音量".equals(t)) {
            return MediaAction.VOL_UP;
        }
        if ("调小音量".equals(t) || "音量减".equals(t) || "小声一点".equals(t) || "声音小一点".equals(t) || "减小音量".equals(t)) {
            return MediaAction.VOL_DOWN;
        }
        if ("静音".equals(t) || "取消静音".equals(t)) {
            return MediaAction.MUTE_TOGGLE;
        }
        if ("返回桌面".equals(t) || "回到桌面".equals(t) || "回桌面".equals(t) || "回主页".equals(t) || "返回主页".equals(t)) {
            return MediaAction.HOME;
        }
        if ("返回".equals(t) || "返回上一页".equals(t)) {
            return MediaAction.BACK;
        }
        return null;
    }

    private static boolean isBareMusicTrigger(String s) {
        return "播放音乐".equals(s) || "放音乐".equals(s) || "听音乐".equals(s)
                || "听歌".equals(s) || "放首歌".equals(s) || "放一首歌".equals(s)
                || "来首歌".equals(s) || "来一首歌".equals(s);
    }

    private static boolean startsWithMusicVerb(String s) {
        return s.startsWith("播放") || s.startsWith("播") || s.startsWith("放")
                || s.startsWith("听") || s.startsWith("点") || s.startsWith("来")
                || s.startsWith("搜");
    }

    private static boolean isMyTvAppName(String s) {
        String low = s.toLowerCase(Locale.US).replace(" ", "");
        return "我的电视".equals(low) || "mytv".equals(low) || "直播".equals(low) || "电视直播".equals(low);
    }

    /**
     * Cleans a spoken music query:
     * - "周杰伦的歌曲" -> "周杰伦"
     * - "周杰伦的晴天" -> "周杰伦 晴天"
     * - "一首晴天" -> "晴天"
     */
    static String cleanMusicQuery(String raw) {
        if (raw == null) return "";
        String s = stripEdgePunct(raw.trim());
        // Strip leading quantifiers
        s = s.replaceFirst("^(?:一首|首|一下|一曲|曲|点|几首|歌手)", "").trim();
        // Strip trailing generic words
        s = s.replaceFirst("(?:的歌曲|的歌|的音乐|的专辑|这首歌|那首歌|的歌单|歌曲|音乐|歌)$", "").trim();
        // Convert "<歌手>的<歌名>" into "<歌手> <歌名>" for cleaner multi-platform search
        if (s.contains("的") && !s.startsWith("的") && !s.endsWith("的")) {
            int idx = s.indexOf('的');
            String left = s.substring(0, idx).trim();
            String right = s.substring(idx + 1).trim();
            if (left.length() >= 2 && right.length() >= 1 && !right.contains("的")) {
                s = left + " " + right;
            }
        }
        return stripEdgePunct(s);
    }

    private static String cleanChannelCandidate(String raw) {
        if (raw == null) return "";
        String s = stripEdgePunct(raw.trim());
        s = s.replaceFirst("^(?:频道|直播|电视台|电视)", "").trim();
        s = s.replaceFirst("(?:频道|直播|电视台)$", "").trim();
        // Keep trailing "频道" stripped unless it leaves empty
        return s.isEmpty() ? stripEdgePunct(raw.trim()) : s;
    }

    /**
     * Heuristic check whether a phrase refers to a live TV channel.
     */
    public static boolean looksLikeTvChannel(String s) {
        if (s == null || s.isEmpty()) return false;
        String low = s.toLowerCase(Locale.US).replace(" ", "");
        if (low.contains("cctv") || low.startsWith("央视") || low.startsWith("中央")
                || low.endsWith("卫视") || low.contains("卫视")
                || low.endsWith("频道") || low.contains("凤凰")
                || low.contains("翡翠") || low.contains("明珠") || low.equals("tvb")
                || low.endsWith("体育") || low.endsWith("影视")
                || low.equals("芒果台") || low.equals("番茄台") || low.equals("蓝台") || low.equals("荔枝台")
                || low.equals("北京台")) {
            return true;
        }
        return CCTV_PATTERN.matcher(s).matches();
    }

    /**
     * Normalizes a spoken TV channel query into canonical form + preferred group order
     * for 我的电视 (top.yogiczy.mytv.tv).
     */
    public static ParsedChannel parseChannel(String rawQuery) {
        String q = cleanChannelCandidate(rawQuery);
        String qNoSpace = q.replace(" ", "");
        String lowNoSpace = qNoSpace.toLowerCase(Locale.US);

        // 1. Check direct alias map ("芒果台" -> "湖南卫视", "翡翠" -> "翡翠台", etc.)
        if (CHANNEL_ALIASES.containsKey(lowNoSpace)) {
            q = CHANNEL_ALIASES.get(lowNoSpace);
            qNoSpace = q.replace(" ", "");
            lowNoSpace = qNoSpace.toLowerCase(Locale.US);
        }

        // 2. Check numbered CCTV patterns: CCTV-5, CCTV5+, 央视五套, 中央5台, 央视五加, CCTV4K...
        Matcher mCctv = CCTV_PATTERN.matcher(q);
        if (mCctv.matches()) {
            String numToken = mCctv.group(1);
            String plusToken = mCctv.group(2);
            String num = normalizeCctvNum(numToken);
            boolean hasPlus = plusToken != null && !plusToken.isEmpty();
            // Also handle "5+" embedded or trailing "加"/"plus" in original string
            if (!hasPlus && (lowNoSpace.contains("+") || lowNoSpace.endsWith("加") || lowNoSpace.endsWith("plus"))) {
                hasPlus = true;
            }
            if (num != null) {
                String canonical = "CCTV-" + num + (hasPlus ? "+" : "");
                List<String> groups = new ArrayList<String>();
                groups.add("央视频道");
                if ("5".equals(num)) {
                    groups.add("体育频道");
                }
                return new ParsedChannel(rawQuery, canonical, true, num, hasPlus, groups);
            }
        }

        // 3. Check named CCTV aliases ("央视体育" -> CCTV-5, "中央新闻" -> CCTV-13, "央视电影" -> CCTV-6)
        if (qNoSpace.startsWith("央视") || qNoSpace.startsWith("中央") || lowNoSpace.startsWith("cctv")) {
            String suffix = qNoSpace.replaceFirst("(?i)^(?:cctv-?|中央电视台|中央台|中央|央视)", "");
            for (Map.Entry<String, String> e : CCTV_NAMED_ALIASES.entrySet()) {
                if (suffix.contains(e.getKey())) {
                    String canon = e.getValue();
                    boolean plus = canon.endsWith("+");
                    String num = canon.substring("CCTV-".length(), plus ? canon.length() - 1 : canon.length());
                    List<String> groups = new ArrayList<String>();
                    groups.add("央视频道");
                    if ("5".equals(num)) groups.add("体育频道");
                    return new ParsedChannel(rawQuery, canon, true, num, plus, groups);
                }
            }
            // Other CCTV channels like "CCTV-风云足球", "央视台球"
            List<String> groups = new ArrayList<String>();
            groups.add("央视频道");
            groups.add("数字付费");
            groups.add("体育频道");
            return new ParsedChannel(rawQuery, q, false, null, false, groups);
        }

        // 4. General channel: infer prioritized groups cleanly
        Set<String> groups = new LinkedHashSet<String>();
        if (qNoSpace.contains("凤凰") || qNoSpace.contains("翡翠") || qNoSpace.contains("明珠")
                || qNoSpace.contains("香港") || qNoSpace.contains("澳门") || qNoSpace.contains("澳亚")
                || lowNoSpace.contains("tvb") || lowNoSpace.contains("viu") || qNoSpace.contains("无线")
                || qNoSpace.contains("星河") || qNoSpace.contains("华娱") || qNoSpace.contains("星空")) {
            groups.add("港澳台频道");
            groups.add("台湾");
        }
        if (qNoSpace.contains("台湾") || qNoSpace.contains("东森") || qNoSpace.contains("三立")
                || qNoSpace.contains("中天") || qNoSpace.contains("纬来") || qNoSpace.contains("民视")
                || qNoSpace.contains("台视") || qNoSpace.contains("中视") || qNoSpace.contains("华视")
                || lowNoSpace.contains("hbo")) {
            groups.add("台湾");
            groups.add("港澳台频道");
        }
        if (qNoSpace.contains("卫视") && !qNoSpace.contains("凤凰") && !qNoSpace.contains("澳亚")
                && !qNoSpace.contains("香港")) {
            groups.add("卫视频道");
        }
        if (qNoSpace.contains("体育") || lowNoSpace.contains("nba") || lowNoSpace.contains("cba")
                || qNoSpace.contains("足球") || qNoSpace.contains("高尔夫") || qNoSpace.contains("台球")) {
            groups.add("体育频道");
            groups.add("央视频道");
        }
        if (qNoSpace.contains("少儿") || qNoSpace.contains("卡通") || qNoSpace.contains("动画")
                || qNoSpace.contains("卡酷") || qNoSpace.contains("金鹰") || qNoSpace.contains("炫动")) {
            groups.add("少儿频道");
        }
        if (qNoSpace.contains("纪录") || qNoSpace.contains("记录") || qNoSpace.contains("纪实")
                || qNoSpace.contains("探索") || qNoSpace.contains("地理")) {
            groups.add("纪录片频道");
        }
        if (qNoSpace.contains("电影") || qNoSpace.contains("影视") || lowNoSpace.contains("chc")) {
            groups.add("影视频道");
            groups.add("电影轮播");
        }
        if (qNoSpace.contains("老歌") || qNoSpace.contains("音乐") || lowNoSpace.contains("mv")) {
            groups.add("歌手音乐");
        }
        for (Map.Entry<String, String> e : PROVINCE_GROUPS.entrySet()) {
            if (qNoSpace.contains(e.getKey())) {
                groups.add(e.getValue());
            }
        }
        // Always keep the top common groups as fallbacks
        groups.add("央视频道");
        groups.add("卫视频道");
        groups.add("港澳台频道");
        groups.add("体育频道");

        return new ParsedChannel(rawQuery, q, false, null, false, new ArrayList<String>(groups));
    }

    /**
     * Scores how well a candidate channel label from 我的电视 (e.g. "CCTV-5 体育", "湖南卫视")
     * matches the parsed target channel. Returns 0 for no match, up to 100 for exact match.
     */
    public static int scoreChannelMatch(ParsedChannel target, String candidateName) {
        if (target == null || candidateName == null) return 0;
        String cand = candidateName.trim();
        if (cand.isEmpty()) return 0;

        String candNorm = normalizeCompact(cand);
        String targetNorm = normalizeCompact(target.canonical);

        if (target.isCctvNumbered && target.cctvNumber != null) {
            // Strict boundary check so CCTV-5 matches "CCTV-5 体育" (95) and NEVER "CCTV-5+ 体育赛事" (0),
            // and CCTV-1 matches "CCTV-1 综合" (95) and NEVER "CCTV-10"/"CCTV-15" (0)!
            String upper = cand.toUpperCase(Locale.US).replace(" ", "");
            String prefixDash = "CCTV-" + target.cctvNumber.toUpperCase(Locale.US);
            String prefixNoDash = "CCTV" + target.cctvNumber.toUpperCase(Locale.US);

            int afterIdx = -1;
            if (upper.startsWith(prefixDash)) {
                afterIdx = prefixDash.length();
            } else if (upper.startsWith(prefixNoDash)) {
                afterIdx = prefixNoDash.length();
            } else {
                int i1 = upper.indexOf(prefixDash);
                int i2 = upper.indexOf(prefixNoDash);
                if (i1 >= 0) afterIdx = i1 + prefixDash.length();
                else if (i2 >= 0) afterIdx = i2 + prefixNoDash.length();
            }

            if (afterIdx < 0) return 0;
            char next = afterIdx < upper.length() ? upper.charAt(afterIdx) : '\0';
            if (target.cctvPlus) {
                if (next == '+') return 100;
                return 0;
            } else {
                // Must NOT be followed by another digit or '+' or 'K' (unless target itself is 4K/8K)
                if (next == '+' || (next >= '0' && next <= '9')) return 0;
                if (next == 'K' && !target.cctvNumber.endsWith("K")) return 0;
                return upper.startsWith("CCTV") ? 98 : 90;
            }
        }

        if (candNorm.equals(targetNorm)) return 100;
        if (candNorm.startsWith(targetNorm)) return 92;
        if (candNorm.contains(targetNorm)) return 82;

        // Also check raw query if alias expanded differently
        String rawNorm = normalizeCompact(cleanChannelCandidate(target.rawQuery));
        if (!rawNorm.isEmpty() && !rawNorm.equals(targetNorm)) {
            if (candNorm.equals(rawNorm)) return 96;
            if (candNorm.startsWith(rawNorm)) return 88;
            if (candNorm.contains(rawNorm)) return 78;
        }
        return 0;
    }

    private static String normalizeCompact(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.US)
                .replace(" ", "")
                .replace("-", "")
                .replace("_", "")
                .replace("·", "")
                .replace("（", "")
                .replace("）", "")
                .replace("(", "")
                .replace(")", "");
    }

    private static String normalizeCctvNum(String token) {
        if (token == null || token.isEmpty()) return null;
        String up = token.toUpperCase(Locale.US);
        if ("4K".equals(up) || "8K".equals(up)) return up;
        if (up.matches("^[0-9]{1,2}$")) {
            int n = Integer.parseInt(up);
            if (n >= 1 && n <= 20) return String.valueOf(n);
            return null;
        }
        int cn = parseChineseNumber(token);
        if (cn >= 1 && cn <= 20) return String.valueOf(cn);
        return null;
    }

    private static int parseChineseNumber(String s) {
        if (s == null || s.isEmpty()) return -1;
        if ("十".equals(s)) return 10;
        if (s.length() == 1) {
            return cnDigit(s.charAt(0));
        }
        if (s.length() == 2 && s.charAt(0) == '十') {
            int d = cnDigit(s.charAt(1));
            return d > 0 ? 10 + d : -1;
        }
        if (s.length() == 2 && s.charAt(1) == '十') {
            int d = cnDigit(s.charAt(0));
            return d > 0 ? d * 10 : -1;
        }
        if (s.length() == 3 && s.charAt(1) == '十') {
            int tens = cnDigit(s.charAt(0));
            int ones = cnDigit(s.charAt(2));
            return (tens > 0 && ones >= 0) ? tens * 10 + ones : -1;
        }
        return -1;
    }

    private static int cnDigit(char c) {
        switch (c) {
            case '零': case '〇': return 0;
            case '一': case '幺': return 1;
            case '二': case '两': return 2;
            case '三': return 3;
            case '四': return 4;
            case '五': return 5;
            case '六': return 6;
            case '七': return 7;
            case '八': return 8;
            case '九': return 9;
            default: return -1;
        }
    }

    private static String stripEdgePunct(String s) {
        if (s == null) return "";
        int start = 0;
        int end = s.length();
        while (start < end && isPunct(s.charAt(start))) start++;
        while (end > start && isPunct(s.charAt(end - 1))) end--;
        return s.substring(start, end).trim();
    }

    private static boolean isPunct(char c) {
        return c == '。' || c == '？' || c == '！' || c == '，' || c == '、'
                || c == '：' || c == '；' || c == '“' || c == '”' || c == '‘' || c == '’'
                || c == '.' || c == '?' || c == '!' || c == ',' || c == ':' || c == ';'
                || c == '"' || c == '\'' || c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }
}
