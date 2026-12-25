/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.inbox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeSet;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.settings.BaseSettings;
import app.morphe.extension.shared.settings.Setting;
import app.morphe.extension.tiktok.SignedInUser;
import app.morphe.extension.tiktok.settings.L10n;
import app.morphe.extension.tiktok.settings.Settings;
import app.morphe.extension.tiktok.settings.SettingsStatus;

/**
 * Local-only streak display overrides for DM and group chats.
 *
 * <p>Never modifies TikTok's cached or server-backed streak record and never sends synthetic counts
 * to TikTok servers. Analytics listeners are suppressed for chats with an active override.
 *
 * <p>Progression rules:
 * <ul>
 *     <li>When a real streak is active, the displayed count tracks {@code baseFake + (real - baseReal)}.
 *     Days with no real increment keep the displayed count fixed.</li>
 *     <li>When a chat has no real streak (null, 0, or expired), a synthetic active streak is shown
 *     locally. Sending a message increments it by +1 at most once per calendar day; days with no
 *     message leave it fixed. If a real streak later appears, {@code baseReal} syncs without
 *     double-counting.</li>
 * </ul>
 */
public final class LocalStreaks {
    public static final String LOCAL_MARKER = "local";
    static final int[] DEFAULT_MILESTONE_LEVELS = {3, 10, 30, 100, 200};
    static final int[] PRESET_VALUES = {3, 10, 30, 100, 200, 500, 1000};
    static final int MAX_STREAK = 99999;

    private static final long ACTIVE_LOOKBACK_SEC = 3600L;
    private static final long SYNTHETIC_ACTIVE_WINDOW_SEC = 30L * 86400L;
    private static final long SYNTHETIC_END_WINDOW_SEC = 31L * 86400L;
    private static final long MILESTONE_CACHE_TTL_MS = 10L * 60L * 1000L;
    private static final int MAX_CONTACTS_LIST = 300;
    private static final String STREAK_DATA_CLASS = "com.ss.android.ugc.aweme.im.streak.api.StreakData";
    private static final String FIRE_ICON_NAME = "icon_fire";

    private static final Object LOCK = new Object();
    private static final ThreadLocal<Boolean> BYPASS_CLICK = new ThreadLocal<>();
    private static final ThreadLocal<String> PENDING_LONG_PRESS_CONV_ID = new ThreadLocal<>();

    private static String cachedRawJson;
    private static Map<String, Map<String, Entry>> cache = new HashMap<>();
    private static volatile int[] cachedMilestoneLevels;
    private static volatile long milestoneCachedAtMs;
    private static volatile int cachedFireIcon = -1;
    private static volatile Object cachedKotlinUnit;

    // Test hooks; untouched in production.
    static volatile Clock clock = new SystemClock();
    static volatile String signedInUidForTests;
    static volatile int[] milestoneLevelsForTests;

    interface Clock {
        long nowMillis();
        String today();
    }

    private static final class SystemClock implements Clock {
        @Override public long nowMillis() {
            return System.currentTimeMillis();
        }

        @Override public String today() {
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            fmt.setTimeZone(TimeZone.getDefault());
            return fmt.format(new Date(nowMillis()));
        }
    }

    static final class Entry {
        int baseFake;
        int baseReal;
        int lastReal;
        boolean synthetic;
        String lastIncDay;
        long updatedAt;

        Entry(int baseFake, int baseReal, int lastReal, boolean synthetic, String lastIncDay, long updatedAt) {
            this.baseFake = Math.max(1, Math.min(MAX_STREAK, baseFake));
            this.baseReal = Math.max(0, baseReal);
            this.lastReal = Math.max(0, lastReal);
            this.synthetic = synthetic;
            this.lastIncDay = lastIncDay == null ? "" : lastIncDay;
            this.updatedAt = updatedAt;
        }

        JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("f", baseFake);
            obj.put("r", baseReal);
            obj.put("lr", lastReal);
            obj.put("s", synthetic);
            obj.put("d", lastIncDay);
            obj.put("u", updatedAt);
            return obj;
        }

        static Entry fromJson(JSONObject obj) {
            if (obj == null) return null;
            int f = obj.optInt("f", 0);
            if (f <= 0) return null;
            int r = obj.optInt("r", 0);
            int lr = obj.optInt("lr", r);
            boolean s = obj.optBoolean("s", r <= 0);
            String d = obj.optString("d", "");
            long u = obj.optLong("u", 0L);
            return new Entry(f, r, lr, s, d, u);
        }
    }

    static final class ChatItem {
        final String convId;
        final String title;
        final String subtitle;

        ChatItem(String convId, String title, String subtitle) {
            this.convId = convId;
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    /** Cached reflection handle for TikTok's unobfuscated {@code StreakData} model. */
    static final class StreakDataAccess {
        private static volatile Holder holder;

        private static final class Holder {
            final Class<?> cls;
            final Constructor<?> ctor;
            final Field convType;
            final Field convId;
            final Field serverMsgId;
            final Field timeZoneId;
            final Field activeStart;
            final Field activeBefore;
            final Field endAt;
            final Field remindAt;
            final Field streak;
            final Field userStreak;
            final Field restoreAvailableTime;
            final Field remainRestoreCnt;
            final Field totalRestoreCntThisWindow;
            final Field cmdType;
            final Field level;
            final Field dayBeginArray;
            final Field createTime;
            final Field logId;
            final Field uuid;
            final Field version;
            final Field source;
            final Field msgScene;

            Holder(Class<?> cls) throws Exception {
                this.cls = cls;
                this.ctor = cls.getConstructor(
                        int.class, String.class, String.class, String.class,
                        long.class, long.class, long.class, long.class,
                        int.class, List.class, long.class, int.class, int.class,
                        Integer.class, Integer.class, List.class, long.class,
                        String.class, String.class, String.class, String.class, String.class
                );
                this.convType = field(cls, "convType");
                this.convId = field(cls, "convId");
                this.serverMsgId = field(cls, "serverMsgId");
                this.timeZoneId = field(cls, "timeZoneId");
                this.activeStart = field(cls, "activeStart");
                this.activeBefore = field(cls, "activeBefore");
                this.endAt = field(cls, "endAt");
                this.remindAt = field(cls, "remindAt");
                this.streak = field(cls, "streak");
                this.userStreak = field(cls, "userStreak");
                this.restoreAvailableTime = field(cls, "restoreAvailableTime");
                this.remainRestoreCnt = field(cls, "remainRestoreCnt");
                this.totalRestoreCntThisWindow = field(cls, "totalRestoreCntThisWindow");
                this.cmdType = field(cls, "cmdType");
                this.level = field(cls, "level");
                this.dayBeginArray = field(cls, "dayBeginArray");
                this.createTime = field(cls, "createTime");
                this.logId = field(cls, "logId");
                this.uuid = field(cls, "uuid");
                this.version = field(cls, "version");
                this.source = field(cls, "source");
                this.msgScene = field(cls, "msgScene");
            }

            private static Field field(Class<?> cls, String name) throws NoSuchFieldException {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            }
        }

        private static Holder get(Object sample) {
            Holder h = holder;
            if (h != null && (sample == null || h.cls.isInstance(sample))) return h;
            synchronized (StreakDataAccess.class) {
                h = holder;
                if (h != null && (sample == null || h.cls.isInstance(sample))) return h;
                try {
                    Class<?> cls = sample != null ? sample.getClass() : Class.forName(STREAK_DATA_CLASS);
                    if (!STREAK_DATA_CLASS.equals(cls.getName())) return null;
                    h = new Holder(cls);
                    holder = h;
                    return h;
                } catch (Throwable t) {
                    Logger.printException(() -> "Local streaks: StreakData unavailable", t);
                    return null;
                }
            }
        }

        static boolean isLocal(Object data) {
            if (data == null) return false;
            Holder h = get(data);
            if (h == null) return false;
            try {
                return LOCAL_MARKER.equals(h.serverMsgId.get(data))
                        || LOCAL_MARKER.equals(h.source.get(data));
            } catch (Throwable ignored) {
                return false;
            }
        }

        static int getStreak(Object data) {
            if (data == null) return 0;
            Holder h = get(data);
            if (h == null) return 0;
            try {
                return h.streak.getInt(data);
            } catch (Throwable ignored) {
                return 0;
            }
        }

        static boolean isActive(Object data, long nowSec) {
            if (data == null) return false;
            Holder h = get(data);
            if (h == null) return false;
            try {
                int days = h.streak.getInt(data);
                Object users = h.userStreak.get(data);
                long endAt = h.endAt.getLong(data);
                return days > 0 && users != null && nowSec < endAt;
            } catch (Throwable ignored) {
                return false;
            }
        }

        static Object copyWith(Object real, int displayDays, int level) {
            Holder h = get(real);
            if (h == null) return real;
            try {
                return h.ctor.newInstance(
                        h.convType.getInt(real),
                        h.convId.get(real),
                        h.serverMsgId.get(real),
                        null, // Skip streak_timezone_check_monitor telemetry for overridden views.
                        h.activeStart.getLong(real),
                        h.activeBefore.getLong(real),
                        h.endAt.getLong(real),
                        h.remindAt.getLong(real),
                        displayDays,
                        h.userStreak.get(real),
                        h.restoreAvailableTime.getLong(real),
                        h.remainRestoreCnt.getInt(real),
                        h.totalRestoreCntThisWindow.getInt(real),
                        h.cmdType.get(real),
                        Integer.valueOf(level),
                        null, // Skip timezone dayBegin check for overridden views.
                        h.createTime.getLong(real),
                        h.logId.get(real),
                        h.uuid.get(real),
                        h.version.get(real),
                        LOCAL_MARKER,
                        h.msgScene.get(real)
                );
            } catch (Throwable t) {
                Logger.printException(() -> "Local streaks: copy failed", t);
                return real;
            }
        }

        static Object createSynthetic(String convId, int displayDays, int level, long nowSec) {
            Holder h = get(null);
            if (h == null) return null;
            try {
                int convType = convId.indexOf(':') >= 0 ? 1 : 2;
                long activeStart = nowSec - ACTIVE_LOOKBACK_SEC;
                long activeBefore = nowSec + SYNTHETIC_ACTIVE_WINDOW_SEC;
                long endAt = nowSec + SYNTHETIC_END_WINDOW_SEC;
                return h.ctor.newInstance(
                        convType,
                        convId,
                        LOCAL_MARKER,
                        null,
                        activeStart,
                        activeBefore,
                        endAt,
                        activeBefore,
                        displayDays,
                        Collections.emptyList(),
                        0L,
                        0,
                        0,
                        Integer.valueOf(0),
                        Integer.valueOf(level),
                        null,
                        nowSec,
                        "",
                        LOCAL_MARKER,
                        "",
                        LOCAL_MARKER,
                        ""
                );
            } catch (Throwable t) {
                Logger.printException(() -> "Local streaks: synthetic build failed", t);
                return null;
            }
        }

        static Object createInactive(String convId, long nowSec) {
            Holder h = get(null);
            if (h == null) return null;
            try {
                int convType = convId.indexOf(':') >= 0 ? 1 : 2;
                return h.ctor.newInstance(
                        convType,
                        convId,
                        LOCAL_MARKER,
                        null,
                        0L,
                        0L,
                        0L,
                        0L,
                        0,
                        null,
                        0L,
                        0,
                        0,
                        Integer.valueOf(0),
                        Integer.valueOf(0),
                        null,
                        nowSec,
                        "",
                        LOCAL_MARKER,
                        "",
                        LOCAL_MARKER,
                        ""
                );
            } catch (Throwable t) {
                Logger.printException(() -> "Local streaks: inactive build failed", t);
                return null;
            }
        }

        static void resetForTests() {
            holder = null;
        }
    }

    private LocalStreaks() {}

    // -------------------------------------------------------------------------
    // Patch-filled native bridges (overwritten by LocalStreaksPatch.kt)
    // -------------------------------------------------------------------------

    /** Reads TikTok's unhooked raw in-memory StreakData cache, or null. */
    static Object readRawStreakData(String convId) {
        return null;
    }

    /** Copies a WeakHashMap's live observer keys under its monitor so patch smali needs no lock. */
    static List<Object> snapshotObservers(java.util.WeakHashMap<?, ?> map) {
        if (map == null) return Collections.emptyList();
        synchronized (map) {
            return new ArrayList<>(map.keySet());
        }
    }

    /** Notifies all registered streak UI observers, skipping TikTok's analytics observer. */
    static void notifyStreakObservers(String convId, Object streakData) {}

    /** Reads the conversation/bond id from TikTok's streak badge handler. */
    static String readHandlerConvId(Object handler) {
        return null;
    }

    /** Reads the conversation id from BaseSingleChatTitleBarCenterAssem. */
    static String readTitleBarConvId(Object assem) {
        return null;
    }

    /** Reads TikTok's live StreakMilestoneConf object, or null. */
    static Object readMilestoneConfig() {
        return null;
    }

    /** Reads the conversation id from TikTok's Inbox long-press info object, or null. */
    static String readLongPressConvId(Object info) {
        return null;
    }

    /** Builds a TikTok Inbox long-press popover row carrying a Kotlin Function0 click handler. */
    static Object buildPopoverMenuRow(String title, int iconRes, Object onClickFn0) {
        return null;
    }

    /** Builds a TikTok Inbox long-press TuxActionSheet row carrying an Android click listener. */
    static Object buildActionSheetMenuRow(String title, int iconRes, View.OnClickListener listener) {
        return null;
    }

    // -------------------------------------------------------------------------
    // Public state & runtime hooks
    // -------------------------------------------------------------------------

    public static boolean enabled() {
        return SettingsStatus.localStreaksEnabled
                && Settings.LOCAL_STREAKS.get()
                && !Setting.isPaused()
                && !BaseSettings.SAFE_MODE.get();
    }

    public static boolean hasOverride(String convId) {
        if (!enabled() || convId == null || convId.isEmpty()) return false;
        String uid = currentUid();
        if (uid == null) return false;
        synchronized (LOCK) {
            Map<String, Entry> userMap = loadedLocked().get(uid);
            return userMap != null && userMap.containsKey(convId);
        }
    }

    public static int overrideCount() {
        String uid = currentUid();
        if (uid == null) return 0;
        synchronized (LOCK) {
            Map<String, Entry> userMap = loadedLocked().get(uid);
            return userMap == null ? 0 : userMap.size();
        }
    }

    /**
     * Transforms a read or broadcast StreakData for UI display only. Never throws and never
     * mutates the input object.
     */
    public static Object apply(String convId, Object realStreakData) {
        try {
            if (!enabled() || convId == null || convId.isEmpty()) return realStreakData;
            if (StreakDataAccess.isLocal(realStreakData)) return realStreakData;
            String uid = currentUid();
            if (uid == null) return realStreakData;

            long nowMs = clock.nowMillis();
            long nowSec = nowMs / 1000L;
            boolean realActive = StreakDataAccess.isActive(realStreakData, nowSec);
            int realDays = realActive ? StreakDataAccess.getStreak(realStreakData) : 0;

            int displayDays;
            boolean useRealCopy;
            synchronized (LOCK) {
                Map<String, Map<String, Entry>> root = loadedLocked();
                Map<String, Entry> userMap = root.get(uid);
                Entry entry = userMap == null ? null : userMap.get(convId);
                if (entry == null) return realStreakData;

                boolean dirty = false;
                if (realActive) {
                    if (entry.synthetic) {
                        // A real streak started while a local streak was active: keep the current
                        // displayed value (do not double-count if onMessageSent already ran today).
                        entry.synthetic = false;
                        entry.baseReal = realDays;
                        entry.lastReal = realDays;
                        entry.updatedAt = nowMs;
                        dirty = true;
                        displayDays = entry.baseFake;
                    } else if (realDays < entry.lastReal) {
                        // Real streak broke and restarted at a smaller number: keep displayed value
                        // anchored instead of subtracting the drop.
                        int anchored = Math.max(1, entry.baseFake + Math.max(0, entry.lastReal - entry.baseReal));
                        entry.baseFake = anchored;
                        entry.baseReal = realDays;
                        entry.lastReal = realDays;
                        entry.updatedAt = nowMs;
                        dirty = true;
                        displayDays = anchored;
                    } else {
                        displayDays = Math.max(1, entry.baseFake + (realDays - entry.baseReal));
                        if (realDays != entry.lastReal) {
                            entry.lastReal = realDays;
                            entry.updatedAt = nowMs;
                            dirty = true;
                        }
                    }
                    useRealCopy = true;
                } else {
                    if (!entry.synthetic) {
                        entry.baseFake = Math.max(1, entry.baseFake + Math.max(0, entry.lastReal - entry.baseReal));
                        entry.baseReal = 0;
                        entry.lastReal = 0;
                        entry.synthetic = true;
                        entry.updatedAt = nowMs;
                        dirty = true;
                    }
                    displayDays = Math.max(1, entry.baseFake);
                    useRealCopy = false;
                }
                if (dirty) persistLocked(root);
            }

            displayDays = Math.max(1, Math.min(MAX_STREAK, displayDays));
            int level = resolveLevel(displayDays);
            if (useRealCopy) {
                return StreakDataAccess.copyWith(realStreakData, displayDays, level);
            }
            Object synthetic = StreakDataAccess.createSynthetic(convId, displayDays, level, nowSec);
            return synthetic != null ? synthetic : realStreakData;
        } catch (Throwable t) {
            Logger.printException(() -> "Local streaks: apply failed", t);
            return realStreakData;
        }
    }

    /**
     * Called when TikTok confirms an outgoing message succeeded ({@code msgStatus == 1}).
     * For chats without an active real streak, increments the local count by +1 at most once per
     * calendar day. Days with no message never increment.
     */
    public static void onMessageSent(String convId) {
        try {
            if (!enabled() || convId == null || convId.isEmpty()) return;
            String uid = currentUid();
            if (uid == null) return;

            long nowMs = clock.nowMillis();
            long nowSec = nowMs / 1000L;
            String today = clock.today();

            Object raw = readRawStreakData(convId);
            boolean realActive = StreakDataAccess.isActive(raw, nowSec);
            if (realActive) return;

            boolean changed = false;
            synchronized (LOCK) {
                Map<String, Map<String, Entry>> root = loadedLocked();
                Map<String, Entry> userMap = root.get(uid);
                Entry entry = userMap == null ? null : userMap.get(convId);
                if (entry == null) return;

                if (!entry.synthetic) {
                    entry.baseFake = Math.max(1, entry.baseFake + Math.max(0, entry.lastReal - entry.baseReal));
                    entry.baseReal = 0;
                    entry.lastReal = 0;
                    entry.synthetic = true;
                    changed = true;
                }
                if (!today.equals(entry.lastIncDay)) {
                    entry.baseFake = Math.min(MAX_STREAK, Math.max(1, entry.baseFake) + 1);
                    entry.lastIncDay = today;
                    entry.updatedAt = nowMs;
                    changed = true;
                }
                if (changed) persistLocked(root);
            }

            if (changed) refreshChat(convId, raw);
        } catch (Throwable t) {
            Logger.printException(() -> "Local streaks: onMessageSent failed", t);
        }
    }

    /** Called by the patch from the streak badge click handler (CHAT_PAGE). */
    public static boolean interceptBadgeClick(Object handler, View view) {
        try {
            if (!enabled() || view == null || Boolean.TRUE.equals(BYPASS_CLICK.get())) return false;
            String convId = readHandlerConvId(handler);
            if (convId == null || convId.isEmpty()) return false;
            Runnable openNative = (handler instanceof View.OnClickListener) ? () -> {
                BYPASS_CLICK.set(Boolean.TRUE);
                try {
                    ((View.OnClickListener) handler).onClick(view);
                } finally {
                    BYPASS_CLICK.remove();
                }
            } : null;
            openEditor(view.getContext(), convId, null, openNative);
            return true;
        } catch (Throwable t) {
            Logger.printException(() -> "Local streaks: interceptBadgeClick failed", t);
            return false;
        }
    }

    /** Called by the patch when a streak badge view is created; makes inbox badges tappable. */
    public static void attachBadgeView(Object handler, View view, boolean isChatList) {
        try {
            if (!isChatList || view == null || handler == null) return;
            if (!enabled() || view.hasOnClickListeners()) return;
            view.setOnClickListener(v -> {
                if (!enabled()) return;
                String convId = readHandlerConvId(handler);
                if (convId == null || convId.isEmpty()) return;
                openEditor(v.getContext(), convId, null, null);
            });
        } catch (Throwable t) {
            Logger.printException(() -> "Local streaks: attachBadgeView failed", t);
        }
    }

    /** Called by the patch on the chat title bar name view so zero-streak chats are editable too. */
    public static void attachTitleBar(Object assem, View titleView) {
        try {
            if (assem == null || titleView == null) return;
            titleView.setLongClickable(true);
            titleView.setOnLongClickListener(v -> {
                if (!enabled()) return false;
                String convId = readTitleBarConvId(assem);
                if (convId == null || convId.isEmpty()) return false;
                openEditor(v.getContext(), convId, null, null);
                return true;
            });
        } catch (Throwable t) {
            Logger.printException(() -> "Local streaks: attachTitleBar failed", t);
        }
    }

    /** Seam for JVM unit tests covering Inbox long-press menu row creation. */
    interface MenuRows {
        String convId(Object info);
        int icon();
        Object popoverRow(String title, int iconRes, Object onClickFn0);
        Object sheetRow(String title, int iconRes, View.OnClickListener listener);
    }

    static volatile MenuRows menuRowsForTests;

    /**
     * Captures the conversation id at entry to TikTok's Inbox long-press menu builder because the
     * method reuses its {@code info} parameter register while populating popover rows.
     */
    public static void captureLongPress(Object info) {
        try {
            if ((!enabled() && !LocalChats.enabled()) || info == null) {
                PENDING_LONG_PRESS_CONV_ID.remove();
                return;
            }
            MenuRows factory = menuRowsForTests;
            String convId = factory != null ? factory.convId(info) : readLongPressConvId(info);
            if (convId == null || convId.isEmpty()) {
                PENDING_LONG_PRESS_CONV_ID.remove();
            } else {
                PENDING_LONG_PRESS_CONV_ID.set(convId);
            }
        } catch (Throwable t) {
            PENDING_LONG_PRESS_CONV_ID.remove();
            Logger.printException(() -> "Local streaks: captureLongPress failed", t);
        }
    }

    /** Appends "Edit local streak" (and "Edit local chat" when enabled) to the Inbox popover row list. */
    @SuppressWarnings("unchecked")
    public static void appendPopoverRow(Context context, List<?> rows) {
        String convId = takePendingLongPressConvId();
        try {
            if (context == null || rows == null || convId == null || convId.isEmpty()) return;
            if (enabled()) {
                Class<?> function0 = Class.forName("kotlin.jvm.functions.Function0", false,
                        LocalStreaks.class.getClassLoader());
                Object unit = kotlinUnit(function0.getClassLoader());
                Object click = function0Click(function0, unit, () ->
                        Utils.runOnMainThread(() -> openEditor(context, convId, null, null)));
                String title = L10n.t(context, "Edit local streak");
                MenuRows factory = menuRowsForTests;
                int icon = factory != null ? factory.icon() : fireIcon();
                Object row = factory != null
                        ? factory.popoverRow(title, icon, click)
                        : buildPopoverMenuRow(title, icon, click);
                if (row != null) ((List<Object>) rows).add(row);
            }
            LocalChats.appendPopoverRow(context, rows, convId);
        } catch (Throwable t) {
            Logger.printException(() -> "Local streaks: appendPopoverRow failed", t);
        }
    }

    /** Appends "Edit local streak" (and "Edit local chat" when enabled) to the TuxActionSheet row list. */
    @SuppressWarnings("unchecked")
    public static void appendActionSheetRow(Context context, List<?> rows) {
        String convId = takePendingLongPressConvId();
        try {
            if (context == null || rows == null || convId == null || convId.isEmpty()) return;
            if (enabled()) {
                View.OnClickListener click = v ->
                        Utils.runOnMainThread(() -> openEditor(context, convId, null, null));
                String title = L10n.t(context, "Edit local streak");
                MenuRows factory = menuRowsForTests;
                int icon = factory != null ? factory.icon() : fireIcon();
                Object row = factory != null
                        ? factory.sheetRow(title, icon, click)
                        : buildActionSheetMenuRow(title, icon, click);
                if (row != null) ((List<Object>) rows).add(row);
            }
            LocalChats.appendActionSheetRow(context, rows, convId);
        } catch (Throwable t) {
            Logger.printException(() -> "Local streaks: appendActionSheetRow failed", t);
        }
    }

    private static String takePendingLongPressConvId() {
        String convId = PENDING_LONG_PRESS_CONV_ID.get();
        PENDING_LONG_PRESS_CONV_ID.remove();
        return convId;
    }

    private static int fireIcon() {
        int id = cachedFireIcon;
        if (id > 0) return id;
        try {
            id = Math.max(0, ResourceUtils.getIdentifier(ResourceType.RAW, FIRE_ICON_NAME));
            if (id > 0) cachedFireIcon = id;
            return id;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Object kotlinUnit(ClassLoader loader) {
        Object unit = cachedKotlinUnit;
        if (unit != null) return unit;
        try {
            unit = Class.forName("kotlin.Unit", false, loader).getField("INSTANCE").get(null);
            cachedKotlinUnit = unit;
            return unit;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Object function0Click(Class<?> function0, Object unit, Runnable action) {
        return Proxy.newProxyInstance(function0.getClassLoader(), new Class<?>[]{function0}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "invoke":
                    action.run();
                    return unit;
                case "toString":
                    return "LocalStreaksEdit";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return args != null && args.length == 1 && proxy == args[0];
                default:
                    throw new IllegalStateException("Unexpected local streak menu callback " + method.getName());
            }
        });
    }

    // -------------------------------------------------------------------------
    // Persistence and mutation
    // -------------------------------------------------------------------------

    public static boolean saveOverride(String convId, int targetDays) {
        if (convId == null || convId.isEmpty() || targetDays < 1 || targetDays > MAX_STREAK) return false;
        String uid = currentUid();
        if (uid == null) return false;

        long nowMs = clock.nowMillis();
        long nowSec = nowMs / 1000L;
        Object raw = readRawStreakData(convId);
        boolean realActive = StreakDataAccess.isActive(raw, nowSec);
        int realDays = realActive ? StreakDataAccess.getStreak(raw) : 0;

        synchronized (LOCK) {
            Map<String, Map<String, Entry>> root = loadedLocked();
            Map<String, Entry> userMap = root.computeIfAbsent(uid, k -> new LinkedHashMap<>());
            userMap.put(convId, new Entry(targetDays, realDays, realDays, !realActive, "", nowMs));
            persistLocked(root);
        }
        refreshChat(convId, raw);
        return true;
    }

    public static boolean clearOverride(String convId) {
        if (convId == null || convId.isEmpty()) return false;
        String uid = currentUid();
        if (uid == null) return false;

        boolean removed;
        synchronized (LOCK) {
            Map<String, Map<String, Entry>> root = loadedLocked();
            Map<String, Entry> userMap = root.get(uid);
            if (userMap == null) return false;
            removed = userMap.remove(convId) != null;
            if (userMap.isEmpty()) root.remove(uid);
            if (removed) persistLocked(root);
        }
        if (removed) {
            Object raw = readRawStreakData(convId);
            refreshChat(convId, raw);
        }
        return removed;
    }

    public static int clearAllOverrides() {
        String uid = currentUid();
        if (uid == null) return 0;

        List<String> cleared;
        synchronized (LOCK) {
            Map<String, Map<String, Entry>> root = loadedLocked();
            Map<String, Entry> userMap = root.remove(uid);
            if (userMap == null || userMap.isEmpty()) return 0;
            cleared = new ArrayList<>(userMap.keySet());
            persistLocked(root);
        }
        for (String convId : cleared) {
            Object raw = readRawStreakData(convId);
            refreshChat(convId, raw);
        }
        return cleared.size();
    }

    public static void refreshAllActive() {
        String uid = currentUid();
        if (uid == null) return;
        List<String> ids;
        synchronized (LOCK) {
            Map<String, Entry> userMap = loadedLocked().get(uid);
            if (userMap == null || userMap.isEmpty()) return;
            ids = new ArrayList<>(userMap.keySet());
        }
        for (String convId : ids) {
            refreshChat(convId, readRawStreakData(convId));
        }
    }

    private static void refreshChat(String convId, Object raw) {
        try {
            Object effective = apply(convId, raw);
            if (effective == null) {
                effective = StreakDataAccess.createInactive(convId, clock.nowMillis() / 1000L);
            }
            if (effective != null) {
                notifyStreakObservers(convId, effective);
            }
        } catch (Throwable t) {
            Logger.printException(() -> "Local streaks: refresh failed", t);
        }
    }

    static Entry getEntry(String convId) {
        String uid = currentUid();
        if (uid == null || convId == null) return null;
        synchronized (LOCK) {
            Map<String, Entry> userMap = loadedLocked().get(uid);
            Entry e = userMap == null ? null : userMap.get(convId);
            if (e == null) return null;
            return new Entry(e.baseFake, e.baseReal, e.lastReal, e.synthetic, e.lastIncDay, e.updatedAt);
        }
    }

    static int displayDaysFor(Entry entry, Object raw, long nowSec) {
        if (entry == null) return StreakDataAccess.isActive(raw, nowSec) ? StreakDataAccess.getStreak(raw) : 0;
        if (StreakDataAccess.isActive(raw, nowSec) && !entry.synthetic) {
            int realDays = StreakDataAccess.getStreak(raw);
            if (realDays >= entry.lastReal) {
                return Math.max(1, entry.baseFake + (realDays - entry.baseReal));
            }
            return Math.max(1, entry.baseFake + Math.max(0, entry.lastReal - entry.baseReal));
        }
        return Math.max(1, entry.baseFake);
    }

    // -------------------------------------------------------------------------
    // Milestone level resolution
    // -------------------------------------------------------------------------

    static int resolveLevel(int displayDays) {
        return resolveLevel(displayDays, currentMilestoneLevels());
    }

    static int resolveLevel(int displayDays, int[] levels) {
        if (displayDays <= 0 || levels == null || levels.length == 0) return 0;
        int best = 0;
        for (int level : levels) {
            if (level > 0 && level <= displayDays && level > best) {
                best = level;
            }
        }
        return best;
    }

    static int[] currentMilestoneLevels() {
        int[] test = milestoneLevelsForTests;
        if (test != null) return test;
        long now = clock.nowMillis();
        int[] cached = cachedMilestoneLevels;
        if (cached != null && now - milestoneCachedAtMs < MILESTONE_CACHE_TTL_MS) return cached;
        int[] parsed = extractLevels(readMilestoneConfig());
        if (parsed.length == 0) parsed = DEFAULT_MILESTONE_LEVELS;
        cachedMilestoneLevels = parsed;
        milestoneCachedAtMs = now;
        return parsed;
    }

    static int[] extractLevels(Object milestoneConf) {
        if (milestoneConf == null) return DEFAULT_MILESTONE_LEVELS;
        try {
            Object rawList;
            try {
                Method getter = milestoneConf.getClass().getMethod("getLevelDataList");
                rawList = getter.invoke(milestoneConf);
            } catch (NoSuchMethodException ignored) {
                Field f = milestoneConf.getClass().getDeclaredField("levelDataList");
                f.setAccessible(true);
                rawList = f.get(milestoneConf);
            }
            if (!(rawList instanceof List<?>)) return DEFAULT_MILESTONE_LEVELS;
            TreeSet<Integer> sorted = new TreeSet<>();
            for (Object item : (List<?>) rawList) {
                if (item == null) continue;
                Field lf = item.getClass().getDeclaredField("level");
                lf.setAccessible(true);
                Object val = lf.get(item);
                if (val instanceof Integer && ((Integer) val) > 0) {
                    sorted.add((Integer) val);
                }
            }
            if (sorted.isEmpty()) return DEFAULT_MILESTONE_LEVELS;
            int[] result = new int[sorted.size()];
            int i = 0;
            for (Integer n : sorted) result[i++] = n;
            return result;
        } catch (Throwable t) {
            return DEFAULT_MILESTONE_LEVELS;
        }
    }

    // -------------------------------------------------------------------------
    // Dialog UI
    // -------------------------------------------------------------------------

    public static void openManagerDialog(Context context) {
        Context ui = dialogContext(context);
        if (ui == null) return;
        String uid = currentUid();
        if (uid == null) {
            Utils.showToastShort(L10n.t(ui, "Sign in to TikTok first"));
            return;
        }
        List<ChatItem> items = buildChatList(ui, uid);
        if (items.isEmpty()) {
            Utils.showToastShort(L10n.t(ui, "Open your Inbox first"));
            return;
        }
        CharSequence[] labels = new CharSequence[items.size()];
        for (int i = 0; i < items.size(); i++) {
            ChatItem item = items.get(i);
            labels[i] = item.subtitle.isEmpty() ? item.title : item.title + "\n" + item.subtitle;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(ui)
                .setTitle(L10n.t(ui, "Manage local streaks"))
                .setItems(labels, (dialog, which) -> {
                    ChatItem picked = items.get(which);
                    openEditor(ui, picked.convId, picked.title, null);
                })
                .setNegativeButton(L10n.t(ui, "Cancel"), null);
        if (overrideCount() > 0) {
            builder.setNeutralButton(L10n.t(ui, "Reset all"), (dialog, which) -> {
                int count = clearAllOverrides();
                if (count > 0) {
                    Utils.showToastShort(L10n.t(ui, "Restored TikTok's real streaks"));
                }
            });
        }
        builder.show();
    }

    static List<ChatItem> buildChatList(Context context, String uid) {
        Map<String, String> namesByConv = new LinkedHashMap<>();
        Map<String, String> subtitlesByConv = new LinkedHashMap<>();

        // 1. DM contacts from TikTok's local read-only SQLite file.
        File contactsFile = context.getDatabasePath("db_im_contact-" + uid);
        if (contactsFile.isFile()) {
            SQLiteDatabase db = null;
            try {
                db = ImContacts.openReadOnly(contactsFile);
                try (Cursor row = db.rawQuery(
                        "SELECT UID, NICK_NAME, UNIQUE_ID FROM IM_USER_BASE_INFO "
                                + "WHERE UID IS NOT NULL AND UID != '' AND UID != ? "
                                + "ORDER BY NICK_NAME COLLATE NOCASE LIMIT " + MAX_CONTACTS_LIST,
                        new String[]{uid})) {
                    while (row.moveToNext()) {
                        String peerUid = row.getString(0);
                        String nick = row.getString(1);
                        String handle = row.getString(2);
                        if (peerUid == null || peerUid.isEmpty()) continue;
                        String convId = StreakMessenger.conversationId(uid, peerUid);
                        String display = (nick != null && !nick.trim().isEmpty()) ? nick.trim()
                                : (handle != null && !handle.trim().isEmpty()) ? "@" + handle.trim() : peerUid;
                        namesByConv.put(convId, display);
                        if (handle != null && !handle.trim().isEmpty()) {
                            subtitlesByConv.put(convId, "@" + handle.trim());
                        }
                    }
                }
            } catch (RuntimeException unreadable) {
                Logger.printInfo(() -> "Local streaks: contacts unreadable", unreadable);
            } finally {
                if (db != null) db.close();
            }
        }

        // 2. Remembered group chats.
        for (GroupChats.Chat group : GroupChats.listAll(context, uid)) {
            namesByConv.put(group.id, group.name);
            subtitlesByConv.put(group.id, L10n.t(context, "Group chat"));
        }

        // 3. Existing local overrides come first so they are quick to inspect or reset.
        long nowSec = clock.nowMillis() / 1000L;
        List<ChatItem> result = new ArrayList<>();
        Map<String, Entry> overrides;
        synchronized (LOCK) {
            Map<String, Entry> userMap = loadedLocked().get(uid);
            overrides = userMap == null ? Collections.emptyMap() : new LinkedHashMap<>(userMap);
        }
        for (Map.Entry<String, Entry> ov : overrides.entrySet()) {
            String convId = ov.getKey();
            Entry entry = ov.getValue();
            Object raw = readRawStreakData(convId);
            int shown = displayDaysFor(entry, raw, nowSec);
            String title = namesByConv.getOrDefault(convId, convId);
            String sub = L10n.f(context, "Local streak: %1$d days", shown);
            result.add(new ChatItem(convId, title, sub));
        }
        for (Map.Entry<String, String> known : namesByConv.entrySet()) {
            String convId = known.getKey();
            if (overrides.containsKey(convId)) continue;
            Object raw = readRawStreakData(convId);
            int real = StreakDataAccess.isActive(raw, nowSec) ? StreakDataAccess.getStreak(raw) : 0;
            String sub = real > 0
                    ? L10n.f(context, "TikTok streak: %1$d days", real)
                    : subtitlesByConv.getOrDefault(convId, "");
            result.add(new ChatItem(convId, known.getValue(), sub));
        }
        return result;
    }

    public static void openEditor(Context context, String convId, String label, Runnable openNative) {
        Context ui = dialogContext(context);
        if (ui == null || convId == null || convId.isEmpty()) return;

        long nowSec = clock.nowMillis() / 1000L;
        Object raw = readRawStreakData(convId);
        boolean realActive = StreakDataAccess.isActive(raw, nowSec);
        int realDays = realActive ? StreakDataAccess.getStreak(raw) : 0;
        Entry entry = getEntry(convId);
        int currentShown = displayDaysFor(entry, raw, nowSec);
        int prefill = currentShown > 0 ? currentShown : (realDays > 0 ? realDays : 100);

        int pad = dp(ui, 18);
        LinearLayout body = new LinearLayout(ui);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(pad, dp(ui, 10), pad, dp(ui, 6));

        TextView status = new TextView(ui);
        String realLine = realActive
                ? L10n.f(ui, "TikTok streak: %1$d days", realDays)
                : L10n.t(ui, "No active TikTok streak");
        String shownLine = entry != null
                ? L10n.f(ui, "Local streak: %1$d days", currentShown)
                : L10n.t(ui, "Local streak: off");
        status.setText(realLine + "\n" + shownLine);
        status.setTextSize(14f);
        body.addView(status);

        TextView note = new TextView(ui);
        note.setText(L10n.t(ui, "Shown on this device only. Never sent to TikTok. Days without messaging stay fixed."));
        note.setTextSize(12f);
        note.setAlpha(0.75f);
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        noteLp.topMargin = dp(ui, 6);
        body.addView(note, noteLp);

        EditText input = new EditText(ui);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(prefill));
        input.setSelection(input.getText().length());
        input.setHint(L10n.t(ui, "Enter streak days (1–99999)"));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        inputLp.topMargin = dp(ui, 12);
        body.addView(input, inputLp);

        TextView tierPreview = new TextView(ui);
        tierPreview.setTextSize(12f);
        tierPreview.setTypeface(tierPreview.getTypeface(), Typeface.BOLD);
        LinearLayout.LayoutParams tierLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tierLp.topMargin = dp(ui, 4);
        body.addView(tierPreview, tierLp);

        Runnable updateTier = () -> {
            int parsed = parsePositiveInt(input.getText().toString().trim());
            int tier = resolveLevel(parsed);
            tierPreview.setText(L10n.f(ui, "Badge level: %1$s", badgeLabel(ui, tier)));
            tierPreview.setTextColor(badgeColor(tier));
        };
        updateTier.run();

        HorizontalScrollView scroll = new HorizontalScrollView(ui);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(ui);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        for (int preset : PRESET_VALUES) {
            TextView chip = new TextView(ui);
            chip.setText(String.valueOf(preset));
            chip.setTextSize(13f);
            chip.setTypeface(chip.getTypeface(), Typeface.BOLD);
            chip.setTextColor(Color.WHITE);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(badgeColor(resolveLevel(preset)));
            bg.setCornerRadius(dp(ui, 14));
            chip.setBackground(bg);
            chip.setPadding(dp(ui, 12), dp(ui, 6), dp(ui, 12), dp(ui, 6));
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            chipLp.rightMargin = dp(ui, 6);
            chip.setOnClickListener(v -> {
                input.setText(String.valueOf(preset));
                input.setSelection(input.getText().length());
                updateTier.run();
            });
            chips.addView(chip, chipLp);
        }
        scroll.addView(chips);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        scrollLp.topMargin = dp(ui, 10);
        body.addView(scroll, scrollLp);

        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                updateTier.run();
            }
        });

        String title = (label != null && !label.isEmpty())
                ? L10n.t(ui, "Local streak") + " · " + label
                : L10n.t(ui, "Edit local streak");

        AlertDialog.Builder builder = new AlertDialog.Builder(ui)
                .setTitle(title)
                .setView(body)
                .setPositiveButton(L10n.t(ui, "Save"), (dialog, which) -> {
                    int value = parsePositiveInt(input.getText().toString().trim());
                    if (value < 1 || value > MAX_STREAK) {
                        Utils.showToastShort(L10n.t(ui, "Enter a number between 1 and 99999"));
                        return;
                    }
                    if (saveOverride(convId, value)) {
                        Utils.showToastShort(L10n.f(ui, "Local streak set to %1$d days", value));
                    }
                })
                .setNegativeButton(L10n.t(ui, "Cancel"), null);

        if (entry != null) {
            builder.setNeutralButton(L10n.t(ui, "Reset"), (dialog, which) -> {
                if (clearOverride(convId)) {
                    Utils.showToastShort(L10n.t(ui, "Restored TikTok's real streak"));
                }
            });
        }

        AlertDialog dialog = builder.create();
        if (openNative != null) {
            Button nativeBtn = new Button(ui);
            nativeBtn.setText(L10n.t(ui, "Open TikTok streak info"));
            nativeBtn.setAllCaps(false);
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            btnLp.topMargin = dp(ui, 12);
            nativeBtn.setOnClickListener(v -> {
                dialog.dismiss();
                openNative.run();
            });
            body.addView(nativeBtn, btnLp);
        }
        dialog.show();
    }

    private static String badgeLabel(Context context, int level) {
        if (level >= 200) return L10n.t(context, "Level 5 (200+)");
        if (level >= 100) return L10n.t(context, "Level 4 (100+)");
        if (level >= 30) return L10n.t(context, "Level 3 (30+)");
        if (level >= 10) return L10n.t(context, "Level 2 (10+)");
        if (level >= 3) return L10n.t(context, "Level 1 (3+)");
        return L10n.t(context, "Default");
    }

    private static int badgeColor(int level) {
        if (level >= 200) return Color.rgb(0xA6, 0x56, 0xFF);
        if (level >= 100) return Color.rgb(0xFD, 0x21, 0xF6);
        if (level >= 30) return Color.rgb(0xFF, 0x30, 0x54);
        if (level >= 10) return Color.rgb(0xFF, 0x48, 0x0F);
        return Color.rgb(0xFF, 0x66, 0x13);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static String currentUid() {
        String test = signedInUidForTests;
        if (test != null) return test.isEmpty() ? null : test;
        String uid = SignedInUser.id();
        return (uid == null || uid.isEmpty()) ? null : uid;
    }

    private static Map<String, Map<String, Entry>> loadedLocked() {
        String raw = Settings.LOCAL_STREAKS_DATA.savedValue();
        if (raw == null) raw = "";
        if (raw.equals(cachedRawJson)) return cache;
        Map<String, Map<String, Entry>> parsed = parseJson(raw);
        cachedRawJson = raw;
        cache = parsed;
        return parsed;
    }

    private static void persistLocked(Map<String, Map<String, Entry>> root) {
        String json = formatJson(root);
        cachedRawJson = json;
        cache = root;
        Settings.LOCAL_STREAKS_DATA.save(json);
    }

    static Map<String, Map<String, Entry>> parseJson(String raw) {
        Map<String, Map<String, Entry>> out = new HashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(raw);
            Iterator<String> uids = root.keys();
            while (uids.hasNext()) {
                String uid = uids.next();
                JSONObject convObj = root.optJSONObject(uid);
                if (convObj == null) continue;
                Map<String, Entry> userMap = new LinkedHashMap<>();
                Iterator<String> convIds = convObj.keys();
                while (convIds.hasNext()) {
                    String convId = convIds.next();
                    Entry e = Entry.fromJson(convObj.optJSONObject(convId));
                    if (e != null) userMap.put(convId, e);
                }
                if (!userMap.isEmpty()) out.put(uid, userMap);
            }
        } catch (JSONException ignored) {
            return new HashMap<>();
        }
        return out;
    }

    static String formatJson(Map<String, Map<String, Entry>> root) {
        try {
            JSONObject out = new JSONObject();
            for (Map.Entry<String, Map<String, Entry>> userEntry : root.entrySet()) {
                if (userEntry.getValue().isEmpty()) continue;
                JSONObject convObj = new JSONObject();
                for (Map.Entry<String, Entry> entry : userEntry.getValue().entrySet()) {
                    convObj.put(entry.getKey(), entry.getValue().toJson());
                }
                out.put(userEntry.getKey(), convObj);
            }
            return out.length() == 0 ? "" : out.toString();
        } catch (JSONException e) {
            return "";
        }
    }

    private static int parsePositiveInt(String text) {
        if (text == null || text.isEmpty()) return 0;
        try {
            long val = Long.parseLong(text);
            return val > Integer.MAX_VALUE ? MAX_STREAK + 1 : (int) val;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static Context dialogContext(Context context) {
        Context candidate = context != null ? context : Utils.getContext();
        if (candidate == null) return null;
        Activity activity = findActivity(candidate);
        if (activity != null) {
            return activity.isFinishing() ? null : activity;
        }
        return candidate;
    }

    private static Activity findActivity(Context context) {
        Context cur = context;
        for (int i = 0; i < 8 && cur instanceof ContextWrapper; i++) {
            if (cur instanceof Activity) return (Activity) cur;
            cur = ((ContextWrapper) cur).getBaseContext();
        }
        return null;
    }

    private static int dp(Context context, int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    static void resetForTests() {
        synchronized (LOCK) {
            cachedRawJson = null;
            cache = new HashMap<>();
        }
        cachedMilestoneLevels = null;
        milestoneCachedAtMs = 0L;
        signedInUidForTests = null;
        milestoneLevelsForTests = null;
        clock = new SystemClock();
        BYPASS_CLICK.remove();
        PENDING_LONG_PRESS_CONV_ID.remove();
        menuRowsForTests = null;
        cachedFireIcon = -1;
        StreakDataAccess.resetForTests();
    }
}
