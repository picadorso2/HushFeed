/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.inbox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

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
 * Local-only Inbox chat editor and reorderer.
 *
 * <p>Allows moving any DM or group chat to a custom list position (for example, bringing the
 * bottom chat to position 1 or pinning a chat to the bottom), replacing the preview/seen line and
 * timestamp label, and showing a fake unread dot or count pill. All overrides stay on this device
 * only and are never sent to TikTok servers or analytics.
 */
public final class LocalChats {
    static final String BADGE_TAG = "hush_local_chat_unread_badge";
    static final String EDIT_ICON_NAME = "icon_2pt_pen";

    static final int MAX_POSITION = 999;
    static final int MAX_UNREAD_COUNT = 999;
    private static final int MAX_CONTACTS_LIST = 300;
    private static final int MAX_TEXT_LENGTH = 160;
    private static final int MAX_TIME_LENGTH = 40;

    static final int UNREAD_MODE_NORMAL = 0;
    static final int UNREAD_MODE_DOT = 1;
    static final int UNREAD_MODE_COUNT = 2;
    static final int UNREAD_MODE_READ = 3;

    private static final int BADGE_RED = Color.rgb(0xFE, 0x2C, 0x55);
    private static final int UNREAD_COLOR_DARK = Color.WHITE;
    private static final int UNREAD_COLOR_LIGHT = Color.rgb(0x16, 0x18, 0x23);
    private static final int READ_COLOR_DARK = Color.argb(0xA6, 0xFF, 0xFF, 0xFF);
    private static final int READ_COLOR_LIGHT = Color.argb(0x99, 0x16, 0x18, 0x23);

    private static final int TUX_FONT_NAME_NORMAL = 41;
    private static final int TUX_FONT_NAME_BOLD = 42;
    private static final int TUX_FONT_PREVIEW_NORMAL = 51;
    private static final int TUX_FONT_PREVIEW_BOLD = 52;

    private static final Object LOCK = new Object();
    private static final Object SNAPSHOT_LOCK = new Object();
    private static final Object VIEW_LOCK = new Object();

    private static final WeakHashMap<Object, ListSnapshot> SNAPSHOTS = new WeakHashMap<>();
    private static final WeakHashMap<Object, Object> BOUND_VIEWS = new WeakHashMap<>();
    private static final ConcurrentHashMap<String, String> KNOWN_NAMES = new ConcurrentHashMap<>();

    private static final ThreadLocal<Boolean> REPLAYING = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> REBINDING = new ThreadLocal<>();

    private static String cachedRawJson;
    private static Map<String, Map<String, Entry>> cache = new HashMap<>();
    private static volatile int cachedEditIcon = -1;
    private static volatile Method cachedSetTuxFont;
    private static volatile Class<?> cachedSetTuxFontOwner;
    private static volatile boolean setTuxFontMissing;

    // Test hooks; untouched in production.
    static volatile Clock clock = System::currentTimeMillis;
    static volatile String signedInUidForTests;
    static volatile Bridge bridgeForTests;
    static volatile MenuRows menuRowsForTests;

    interface Clock {
        long nowMillis();
    }

    /** Test seam substituting the patch-filled native bridge methods. */
    interface Bridge {
        String convId(Object vo);
        String name(Object vo);
        TextView nameView(Object vh);
        TextView previewView(Object vh);
        TextView timeView(Object vh);
        FrameLayout badgeFrame(Object vh);
        View rightContainer(Object vh);
        void rebindRow(Object vh, Object vo);
        void replayListUpdate(Object listener, Object page, List<?> list, boolean hasMore, String source);
    }

    /** Test seam covering Inbox long-press menu row creation. */
    interface MenuRows {
        int icon();
        Object popoverRow(String title, int iconRes, Object onClickFn0);
        Object sheetRow(String title, int iconRes, View.OnClickListener listener);
    }

    static final class Entry {
        /** 0 = TikTok order, >=1 = 1-based slot from top, -1 = pin to bottom. */
        int position;
        /** Empty string keeps TikTok's real preview text. */
        String previewText;
        /** Empty string keeps TikTok's real timestamp. */
        String timeLabel;
        /** One of UNREAD_MODE_*. */
        int unreadMode;
        /** Count shown when unreadMode == UNREAD_MODE_COUNT (>=1). */
        int unreadCount;
        long updatedAt;

        Entry(int position, String previewText, String timeLabel, int unreadMode, int unreadCount, long updatedAt) {
            this.position = normalizePosition(position);
            this.previewText = clampText(previewText, MAX_TEXT_LENGTH);
            this.timeLabel = clampText(timeLabel, MAX_TIME_LENGTH);
            this.unreadMode = normalizeUnreadMode(unreadMode, unreadCount);
            this.unreadCount = this.unreadMode == UNREAD_MODE_COUNT
                    ? Math.max(1, Math.min(MAX_UNREAD_COUNT, unreadCount))
                    : 0;
            this.updatedAt = updatedAt;
        }

        Entry copy() {
            return new Entry(position, previewText, timeLabel, unreadMode, unreadCount, updatedAt);
        }

        boolean isEmpty() {
            return position == 0
                    && previewText.isEmpty()
                    && timeLabel.isEmpty()
                    && unreadMode == UNREAD_MODE_NORMAL;
        }

        JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            if (position != 0) obj.put("p", position);
            if (!previewText.isEmpty()) obj.put("t", previewText);
            if (!timeLabel.isEmpty()) obj.put("tm", timeLabel);
            if (unreadMode != UNREAD_MODE_NORMAL) obj.put("um", unreadMode);
            if (unreadMode == UNREAD_MODE_COUNT && unreadCount > 0) obj.put("uc", unreadCount);
            obj.put("u", updatedAt);
            return obj;
        }

        static Entry fromJson(JSONObject obj) {
            if (obj == null) return null;
            int p = obj.optInt("p", 0);
            String t = obj.optString("t", "");
            String tm = obj.optString("tm", "");
            int um = obj.optInt("um", UNREAD_MODE_NORMAL);
            int uc = obj.optInt("uc", 0);
            long u = obj.optLong("u", 0L);
            Entry entry = new Entry(p, t, tm, um, uc, u);
            return entry.isEmpty() ? null : entry;
        }
    }

    private static final class ListSnapshot {
        final WeakReference<Object> listener;
        final WeakReference<Object> page;
        final List<Object> rawList;
        final boolean hasMore;
        final String source;

        ListSnapshot(Object listener, Object page, List<?> rawList, boolean hasMore, String source) {
            this.listener = new WeakReference<>(listener);
            this.page = new WeakReference<>(page);
            this.rawList = new ArrayList<>(rawList);
            this.hasMore = hasMore;
            this.source = source;
        }
    }

    private static final class PinnedItem {
        final Object item;
        final int position;
        final long updatedAt;

        PinnedItem(Object item, int position, long updatedAt) {
            this.item = item;
            this.position = position;
            this.updatedAt = updatedAt;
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

    private LocalChats() {}

    // -------------------------------------------------------------------------
    // Patch-filled native bridges (overwritten by LocalChatsPatch.kt)
    // -------------------------------------------------------------------------

    static String readVoConvId(Object vo) {
        return null;
    }

    static String readVoName(Object vo) {
        return null;
    }

    static TextView readNameView(Object vh) {
        return null;
    }

    static TextView readPreviewView(Object vh) {
        return null;
    }

    static TextView readTimeView(Object vh) {
        return null;
    }

    static FrameLayout readBadgeFrame(Object vh) {
        return null;
    }

    static View readRightContainer(Object vh) {
        return null;
    }

    static void rebindRowNative(Object vh, Object vo) {}

    static void replayListUpdateNative(Object listener, Object page, List<?> list, boolean hasMore, String source) {}

    // -------------------------------------------------------------------------
    // Bridge dispatch helpers
    // -------------------------------------------------------------------------

    private static String convIdOf(Object vo) {
        if (vo == null) return null;
        Bridge b = bridgeForTests;
        return b != null ? b.convId(vo) : readVoConvId(vo);
    }

    private static String nameOf(Object vo) {
        if (vo == null) return null;
        Bridge b = bridgeForTests;
        return b != null ? b.name(vo) : readVoName(vo);
    }

    private static TextView nameViewOf(Object vh) {
        Bridge b = bridgeForTests;
        return b != null ? b.nameView(vh) : readNameView(vh);
    }

    private static TextView previewViewOf(Object vh) {
        Bridge b = bridgeForTests;
        return b != null ? b.previewView(vh) : readPreviewView(vh);
    }

    private static TextView timeViewOf(Object vh) {
        Bridge b = bridgeForTests;
        return b != null ? b.timeView(vh) : readTimeView(vh);
    }

    private static FrameLayout badgeFrameOf(Object vh) {
        Bridge b = bridgeForTests;
        return b != null ? b.badgeFrame(vh) : readBadgeFrame(vh);
    }

    private static View rightContainerOf(Object vh) {
        Bridge b = bridgeForTests;
        return b != null ? b.rightContainer(vh) : readRightContainer(vh);
    }

    private static void rebindRow(Object vh, Object vo) {
        REBINDING.set(Boolean.TRUE);
        try {
            Bridge b = bridgeForTests;
            if (b != null) {
                b.rebindRow(vh, vo);
            } else {
                rebindRowNative(vh, vo);
            }
        } finally {
            REBINDING.remove();
        }
    }

    private static void replayListUpdate(Object listener, Object page, List<?> list, boolean hasMore, String source) {
        REPLAYING.set(Boolean.TRUE);
        try {
            Bridge b = bridgeForTests;
            if (b != null) {
                b.replayListUpdate(listener, page, list, hasMore, source);
            } else {
                replayListUpdateNative(listener, page, list, hasMore, source);
            }
        } finally {
            REPLAYING.remove();
        }
    }

    // -------------------------------------------------------------------------
    // Public state & runtime hooks
    // -------------------------------------------------------------------------

    public static boolean enabled() {
        return SettingsStatus.localChatsEnabled
                && Settings.LOCAL_CHATS.get()
                && !Setting.isPaused()
                && !BaseSettings.SAFE_MODE.get();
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
     * Hooked at the start of TikTok's chat-list data update handler ({@code LX/0FuY;.LIZJ}).
     * Snapshots the untouched list per page for instant live re-ordering, and returns a
     * shallow copy reordered according to local position overrides. Never throws.
     */
    @SuppressWarnings("rawtypes")
    public static List reorderList(Object listener, Object page, List list, boolean hasMore, String source) {
        try {
            if (list == null) return null;
            if (listener != null && page != null && !Boolean.TRUE.equals(REPLAYING.get())) {
                synchronized (SNAPSHOT_LOCK) {
                    SNAPSHOTS.put(page, new ListSnapshot(listener, page, list, hasMore, source));
                }
            }
            if (!enabled() || list.size() <= 1) return list;

            String uid = currentUid();
            if (uid == null) return list;
            Map<String, Entry> overrides = snapshotUserMap(uid);
            if (overrides.isEmpty()) return list;

            return applyOrder(list, overrides);
        } catch (Throwable t) {
            Logger.printException(() -> "Local chats: reorderList failed", t);
            return list;
        }
    }

    static List<Object> applyOrder(List<?> rawList, Map<String, Entry> overrides) {
        if (rawList == null || rawList.isEmpty() || overrides == null || overrides.isEmpty()) {
            return rawList == null ? Collections.emptyList() : new ArrayList<>(rawList);
        }
        List<PinnedItem> pinned = new ArrayList<>();
        List<PinnedItem> bottom = new ArrayList<>();
        List<Object> normal = new ArrayList<>(rawList.size());

        boolean anyMoved = false;
        for (Object item : rawList) {
            String convId = convIdOf(item);
            if (convId != null && !convId.isEmpty()) {
                rememberName(convId, nameOf(item));
            }
            Entry entry = convId == null ? null : overrides.get(convId);
            if (entry != null && entry.position >= 1) {
                pinned.add(new PinnedItem(item, entry.position, entry.updatedAt));
                anyMoved = true;
            } else if (entry != null && entry.position == -1) {
                bottom.add(new PinnedItem(item, -1, entry.updatedAt));
                anyMoved = true;
            } else {
                normal.add(item);
            }
        }
        if (!anyMoved) return new ArrayList<>(rawList);

        // Sort top-pinned by slot ascending; newest override wins ties for the same slot.
        pinned.sort(Comparator
                .comparingInt((PinnedItem p) -> p.position)
                .thenComparing((PinnedItem a, PinnedItem b) -> Long.compare(b.updatedAt, a.updatedAt)));
        // Newest bottom-pinned lands at the very end.
        bottom.sort(Comparator.comparingLong((PinnedItem p) -> p.updatedAt));

        List<Object> out = new ArrayList<>(rawList.size());
        int pIdx = 0;
        int nIdx = 0;
        while (pIdx < pinned.size() || nIdx < normal.size()) {
            if (pIdx < pinned.size()
                    && (nIdx >= normal.size() || pinned.get(pIdx).position - 1 <= out.size())) {
                out.add(pinned.get(pIdx++).item);
            } else {
                out.add(normal.get(nIdx++));
            }
        }
        for (PinnedItem item : bottom) {
            out.add(item.item);
        }
        return out;
    }

    /**
     * Hooked at the end of {@code ChatListIMBaseVH.F7}. Applies any local preview text,
     * timestamp label, bold/read typography, and unread badge dot/count pill. Never throws.
     */
    public static void applyToRow(Object vh, Object vo) {
        try {
            if (vh == null || vo == null || Boolean.TRUE.equals(REBINDING.get())) return;
            synchronized (VIEW_LOCK) {
                BOUND_VIEWS.put(vh, vo);
            }
            String convId = convIdOf(vo);
            if (convId == null || convId.isEmpty()) return;
            rememberName(convId, nameOf(vo));

            FrameLayout badgeFrame = badgeFrameOf(vh);
            removeTaggedBadge(badgeFrame);

            if (!enabled()) return;
            String uid = currentUid();
            if (uid == null) return;
            Entry entry = getEntryForUid(uid, convId);
            if (entry == null) return;

            TextView nameView = nameViewOf(vh);
            TextView previewView = previewViewOf(vh);
            TextView timeView = timeViewOf(vh);
            View rightContainer = rightContainerOf(vh);

            if (!entry.previewText.isEmpty() && previewView != null) {
                previewView.setText(entry.previewText);
                previewView.setVisibility(View.VISIBLE);
            }
            if (!entry.timeLabel.isEmpty() && timeView != null) {
                timeView.setText(entry.timeLabel);
                timeView.setVisibility(View.VISIBLE);
            }

            if (entry.unreadMode == UNREAD_MODE_DOT || entry.unreadMode == UNREAD_MODE_COUNT) {
                applyTypography(nameView, previewView, true);
                if (badgeFrame != null) {
                    setNativeChildrenVisibility(badgeFrame, View.GONE);
                    View badge = buildBadgeView(badgeFrame.getContext(), entry.unreadMode, entry.unreadCount);
                    badge.setTag(BADGE_TAG);
                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                            badge.getLayoutParams().width,
                            badge.getLayoutParams().height,
                            Gravity.CENTER
                    );
                    badgeFrame.addView(badge, lp);
                    badgeFrame.setVisibility(View.VISIBLE);
                }
                if (rightContainer != null) {
                    rightContainer.setVisibility(View.VISIBLE);
                }
            } else if (entry.unreadMode == UNREAD_MODE_READ) {
                applyTypography(nameView, previewView, false);
                if (badgeFrame != null) {
                    setNativeChildrenVisibility(badgeFrame, View.GONE);
                }
            }
        } catch (Throwable t) {
            Logger.printException(() -> "Local chats: applyToRow failed", t);
        }
    }

    private static void applyTypography(TextView nameView, TextView previewView, boolean unread) {
        if (nameView != null) {
            applyFont(nameView, unread ? TUX_FONT_NAME_BOLD : TUX_FONT_NAME_NORMAL, unread);
        }
        if (previewView != null) {
            applyFont(previewView, unread ? TUX_FONT_PREVIEW_BOLD : TUX_FONT_PREVIEW_NORMAL, unread);
            boolean dark = isDarkTheme(previewView.getContext());
            int color = unread
                    ? (dark ? UNREAD_COLOR_DARK : UNREAD_COLOR_LIGHT)
                    : (dark ? READ_COLOR_DARK : READ_COLOR_LIGHT);
            previewView.setTextColor(color);
        }
    }

    private static void applyFont(TextView view, int tuxFont, boolean bold) {
        Method m = findSetTuxFont(view.getClass());
        if (m != null) {
            try {
                m.invoke(view, tuxFont);
                return;
            } catch (Throwable ignored) {
                // Fall through to standard Typeface weight.
            }
        }
        int style = bold ? Typeface.BOLD : Typeface.NORMAL;
        Typeface base = view.getTypeface();
        Typeface target = (base == null || base == Typeface.DEFAULT || base == Typeface.DEFAULT_BOLD)
                ? Typeface.defaultFromStyle(style)
                : Typeface.create(base, style);
        view.setTypeface(target);
    }

    private static Method findSetTuxFont(Class<?> cls) {
        if (setTuxFontMissing && cachedSetTuxFontOwner == cls) return null;
        if (cachedSetTuxFont != null && cachedSetTuxFontOwner != null && cachedSetTuxFontOwner.isAssignableFrom(cls)) {
            return cachedSetTuxFont;
        }
        try {
            Method m = cls.getMethod("setTuxFont", int.class);
            cachedSetTuxFont = m;
            cachedSetTuxFontOwner = cls;
            setTuxFontMissing = false;
            return m;
        } catch (NoSuchMethodException ignored) {
            cachedSetTuxFontOwner = cls;
            setTuxFontMissing = true;
            return null;
        }
    }

    private static boolean isDarkTheme(Context context) {
        if (context == null || context.getResources() == null) return false;
        Configuration cfg = context.getResources().getConfiguration();
        return cfg != null && (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private static void removeTaggedBadge(FrameLayout badgeFrame) {
        if (badgeFrame == null) return;
        for (int i = badgeFrame.getChildCount() - 1; i >= 0; i--) {
            View child = badgeFrame.getChildAt(i);
            if (BADGE_TAG.equals(child.getTag())) {
                badgeFrame.removeViewAt(i);
            }
        }
    }

    private static void setNativeChildrenVisibility(FrameLayout badgeFrame, int visibility) {
        for (int i = 0; i < badgeFrame.getChildCount(); i++) {
            View child = badgeFrame.getChildAt(i);
            if (!BADGE_TAG.equals(child.getTag())) {
                child.setVisibility(visibility);
            }
        }
    }

    static View buildBadgeView(Context context, int unreadMode, int unreadCount) {
        if (unreadMode == UNREAD_MODE_COUNT && unreadCount > 0) {
            TextView pill = new TextView(context);
            String label = unreadCount > 99 ? "99+" : String.valueOf(unreadCount);
            pill.setText(label);
            pill.setTextColor(Color.WHITE);
            pill.setTextSize(11f);
            pill.setTypeface(Typeface.DEFAULT_BOLD);
            pill.setGravity(Gravity.CENTER);
            pill.setIncludeFontPadding(false);
            int hPad = dp(context, 5);
            pill.setPadding(hPad, 0, hPad, 0);
            int height = dp(context, 16);
            pill.setMinWidth(height);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(BADGE_RED);
            bg.setCornerRadius(height / 2f);
            pill.setBackground(bg);
            pill.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, height));
            return pill;
        }
        View dot = new View(context);
        int size = dp(context, 8);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(BADGE_RED);
        dot.setBackground(bg);
        dot.setLayoutParams(new ViewGroup.LayoutParams(size, size));
        return dot;
    }

    // -------------------------------------------------------------------------
    // Inbox long-press menu helpers (invoked from LocalStreaks menu hook)
    // -------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    static void appendPopoverRow(Context context, List<?> rows, String convId) {
        try {
            if (!enabled() || context == null || rows == null || convId == null || convId.isEmpty()) return;
            Class<?> function0 = Class.forName("kotlin.jvm.functions.Function0", false,
                    LocalChats.class.getClassLoader());
            Object unit = kotlinUnit(function0.getClassLoader());
            Object click = LocalStreaks.function0Click(function0, unit, () ->
                    Utils.runOnMainThread(() -> openEditor(context, convId, KNOWN_NAMES.get(convId))));
            String title = L10n.t(context, "Edit local chat");
            MenuRows factory = menuRowsForTests;
            int icon = factory != null ? factory.icon() : editIcon();
            Object row = factory != null
                    ? factory.popoverRow(title, icon, click)
                    : LocalStreaks.buildPopoverMenuRow(title, icon, click);
            if (row != null) ((List<Object>) rows).add(row);
        } catch (Throwable t) {
            Logger.printException(() -> "Local chats: appendPopoverRow failed", t);
        }
    }

    @SuppressWarnings("unchecked")
    static void appendActionSheetRow(Context context, List<?> rows, String convId) {
        try {
            if (!enabled() || context == null || rows == null || convId == null || convId.isEmpty()) return;
            View.OnClickListener click = v ->
                    Utils.runOnMainThread(() -> openEditor(context, convId, KNOWN_NAMES.get(convId)));
            String title = L10n.t(context, "Edit local chat");
            MenuRows factory = menuRowsForTests;
            int icon = factory != null ? factory.icon() : editIcon();
            Object row = factory != null
                    ? factory.sheetRow(title, icon, click)
                    : LocalStreaks.buildActionSheetMenuRow(title, icon, click);
            if (row != null) ((List<Object>) rows).add(row);
        } catch (Throwable t) {
            Logger.printException(() -> "Local chats: appendActionSheetRow failed", t);
        }
    }

    private static int editIcon() {
        int id = cachedEditIcon;
        if (id > 0) return id;
        try {
            id = Math.max(0, ResourceUtils.getIdentifier(ResourceType.RAW, EDIT_ICON_NAME));
            if (id > 0) cachedEditIcon = id;
            return id;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Object kotlinUnit(ClassLoader loader) {
        try {
            return Class.forName("kotlin.Unit", false, loader).getField("INSTANCE").get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Persistence and live refresh
    // -------------------------------------------------------------------------

    public static boolean saveOverride(String convId, int position, String previewText,
                                       String timeLabel, int unreadMode, int unreadCount) {
        if (convId == null || convId.isEmpty()) return false;
        String uid = currentUid();
        if (uid == null) return false;

        Entry entry = new Entry(position, previewText, timeLabel, unreadMode, unreadCount, clock.nowMillis());
        if (entry.isEmpty()) {
            return clearOverride(convId);
        }
        synchronized (LOCK) {
            Map<String, Map<String, Entry>> root = loadedLocked();
            Map<String, Entry> userMap = root.computeIfAbsent(uid, k -> new LinkedHashMap<>());
            userMap.put(convId, entry);
            persistLocked(root);
        }
        refreshLive(convId);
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
        if (removed) refreshLive(convId);
        return removed;
    }

    public static int clearAllOverrides() {
        String uid = currentUid();
        if (uid == null) return 0;

        int count;
        synchronized (LOCK) {
            Map<String, Map<String, Entry>> root = loadedLocked();
            Map<String, Entry> userMap = root.remove(uid);
            if (userMap == null || userMap.isEmpty()) return 0;
            count = userMap.size();
            persistLocked(root);
        }
        refreshLive(null);
        return count;
    }

    public static void refreshAllActive() {
        refreshLive(null);
    }

    static void refreshLive(String targetConvId) {
        List<ListSnapshot> snapshots;
        synchronized (SNAPSHOT_LOCK) {
            snapshots = new ArrayList<>(SNAPSHOTS.values());
        }
        for (ListSnapshot snap : snapshots) {
            Object listener = snap.listener.get();
            Object page = snap.page.get();
            if (listener == null || page == null) continue;
            try {
                List<?> updated = reorderList(listener, page, snap.rawList, snap.hasMore, snap.source);
                replayListUpdate(listener, page, updated, snap.hasMore, snap.source);
            } catch (Throwable t) {
                Logger.printException(() -> "Local chats: replay list failed", t);
            }
        }

        List<Map.Entry<Object, Object>> views;
        synchronized (VIEW_LOCK) {
            views = new ArrayList<>(BOUND_VIEWS.entrySet());
        }
        for (Map.Entry<Object, Object> pair : views) {
            Object vh = pair.getKey();
            Object vo = pair.getValue();
            if (vh == null || vo == null) continue;
            String id = convIdOf(vo);
            if (targetConvId != null && !targetConvId.equals(id)) continue;
            try {
                rebindRow(vh, vo);
                applyToRow(vh, vo);
            } catch (Throwable t) {
                Logger.printException(() -> "Local chats: rebind row failed", t);
            }
        }
    }

    static Entry getEntry(String convId) {
        String uid = currentUid();
        if (uid == null || convId == null) return null;
        return getEntryForUid(uid, convId);
    }

    private static Entry getEntryForUid(String uid, String convId) {
        synchronized (LOCK) {
            Map<String, Entry> userMap = loadedLocked().get(uid);
            Entry e = userMap == null ? null : userMap.get(convId);
            return e == null ? null : e.copy();
        }
    }

    private static Map<String, Entry> snapshotUserMap(String uid) {
        synchronized (LOCK) {
            Map<String, Entry> userMap = loadedLocked().get(uid);
            if (userMap == null || userMap.isEmpty()) return Collections.emptyMap();
            Map<String, Entry> copy = new LinkedHashMap<>();
            for (Map.Entry<String, Entry> e : userMap.entrySet()) {
                copy.put(e.getKey(), e.getValue().copy());
            }
            return copy;
        }
    }

    private static void rememberName(String convId, String name) {
        if (convId == null || convId.isEmpty() || name == null) return;
        String trimmed = name.trim();
        if (!trimmed.isEmpty()) {
            KNOWN_NAMES.put(convId, trimmed);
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
                .setTitle(L10n.t(ui, "Manage local chats"))
                .setItems(labels, (dialog, which) -> {
                    ChatItem picked = items.get(which);
                    openEditor(ui, picked.convId, picked.title);
                })
                .setNegativeButton(L10n.t(ui, "Cancel"), null);
        if (overrideCount() > 0) {
            builder.setNeutralButton(L10n.t(ui, "Reset all"), (dialog, which) -> {
                int count = clearAllOverrides();
                if (count > 0) {
                    Utils.showToastShort(L10n.t(ui, "Restored TikTok's real chats"));
                }
            });
        }
        builder.show();
    }

    static List<ChatItem> buildChatList(Context context, String uid) {
        Map<String, String> namesByConv = new LinkedHashMap<>(KNOWN_NAMES);
        Map<String, String> subtitlesByConv = new LinkedHashMap<>();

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
                Logger.printInfo(() -> "Local chats: contacts unreadable", unreadable);
            } finally {
                if (db != null) db.close();
            }
        }

        for (GroupChats.Chat group : GroupChats.listAll(context, uid)) {
            namesByConv.put(group.id, group.name);
            subtitlesByConv.put(group.id, L10n.t(context, "Group chat"));
        }

        List<ChatItem> result = new ArrayList<>();
        Map<String, Entry> overrides = snapshotUserMap(uid);
        for (Map.Entry<String, Entry> ov : overrides.entrySet()) {
            String convId = ov.getKey();
            String title = namesByConv.getOrDefault(convId, convId);
            result.add(new ChatItem(convId, title, summarizeEntry(context, ov.getValue())));
        }
        for (Map.Entry<String, String> known : namesByConv.entrySet()) {
            String convId = known.getKey();
            if (overrides.containsKey(convId)) continue;
            result.add(new ChatItem(convId, known.getValue(), subtitlesByConv.getOrDefault(convId, "")));
        }
        return result;
    }

    static String summarizeEntry(Context context, Entry entry) {
        List<String> parts = new ArrayList<>();
        if (entry.position >= 1) {
            parts.add(L10n.f(context, "Position %1$d", entry.position));
        } else if (entry.position == -1) {
            parts.add(L10n.t(context, "Bottom"));
        }
        if (!entry.previewText.isEmpty()) {
            parts.add(entry.previewText);
        }
        if (!entry.timeLabel.isEmpty()) {
            parts.add(entry.timeLabel);
        }
        if (entry.unreadMode == UNREAD_MODE_DOT) {
            parts.add(L10n.t(context, "Unread dot"));
        } else if (entry.unreadMode == UNREAD_MODE_COUNT) {
            parts.add(L10n.f(context, "%1$d unread", entry.unreadCount));
        } else if (entry.unreadMode == UNREAD_MODE_READ) {
            parts.add(L10n.t(context, "Seen / read"));
        }
        return String.join(" · ", parts);
    }

    public static void openEditor(Context context, String convId, String label) {
        Context ui = dialogContext(context);
        if (ui == null || convId == null || convId.isEmpty()) return;

        Entry existing = getEntry(convId);
        int initPos = existing != null ? existing.position : 0;
        String initPreview = existing != null ? existing.previewText : "";
        String initTime = existing != null ? existing.timeLabel : "";
        int initMode = existing != null ? existing.unreadMode : UNREAD_MODE_NORMAL;
        int initCount = existing != null && existing.unreadCount > 0 ? existing.unreadCount : 1;

        int pad = dp(ui, 18);
        LinearLayout body = new LinearLayout(ui);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(pad, dp(ui, 10), pad, dp(ui, 8));

        TextView note = new TextView(ui);
        note.setText(L10n.t(ui, "Shown on this device only. Never sent to TikTok."));
        note.setTextSize(12f);
        note.setAlpha(0.75f);
        body.addView(note);

        // --- 1. Position ---
        body.addView(sectionLabel(ui, L10n.t(ui, "Chat position")));
        EditText posInput = new EditText(ui);
        posInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        posInput.setHint(L10n.t(ui, "1 = top, -1 = bottom, blank = default"));
        if (initPos != 0) posInput.setText(String.valueOf(initPos));
        body.addView(posInput, matchWrap(ui, 4));

        HorizontalScrollView posScroll = new HorizontalScrollView(ui);
        posScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout posChips = chipRow(ui);
        addChip(ui, posChips, L10n.t(ui, "Default"), () -> posInput.setText(""));
        addChip(ui, posChips, L10n.t(ui, "Top (1)"), () -> posInput.setText("1"));
        addChip(ui, posChips, "2", () -> posInput.setText("2"));
        addChip(ui, posChips, "3", () -> posInput.setText("3"));
        addChip(ui, posChips, "4", () -> posInput.setText("4"));
        addChip(ui, posChips, "5", () -> posInput.setText("5"));
        addChip(ui, posChips, L10n.t(ui, "Bottom"), () -> posInput.setText("-1"));
        posScroll.addView(posChips);
        body.addView(posScroll, matchWrap(ui, 6));

        // --- 2. Unread / seen mode ---
        body.addView(sectionLabel(ui, L10n.t(ui, "Read / unread style")));
        final int[] selectedMode = {initMode};
        EditText unreadCountInput = new EditText(ui);
        unreadCountInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        unreadCountInput.setHint(L10n.t(ui, "Unread count (1–999)"));
        unreadCountInput.setText(String.valueOf(initCount));

        TextView modeHint = new TextView(ui);
        modeHint.setTextSize(12f);
        modeHint.setAlpha(0.8f);

        Runnable syncModeUi = () -> {
            modeHint.setText(modeLabel(ui, selectedMode[0]));
            unreadCountInput.setVisibility(selectedMode[0] == UNREAD_MODE_COUNT ? View.VISIBLE : View.GONE);
        };
        syncModeUi.run();

        HorizontalScrollView modeScroll = new HorizontalScrollView(ui);
        modeScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout modeChips = chipRow(ui);
        addChip(ui, modeChips, L10n.t(ui, "Default"), () -> {
            selectedMode[0] = UNREAD_MODE_NORMAL;
            syncModeUi.run();
        });
        addChip(ui, modeChips, L10n.t(ui, "Seen / read"), () -> {
            selectedMode[0] = UNREAD_MODE_READ;
            syncModeUi.run();
        });
        addChip(ui, modeChips, L10n.t(ui, "Unread dot"), () -> {
            selectedMode[0] = UNREAD_MODE_DOT;
            syncModeUi.run();
        });
        addChip(ui, modeChips, L10n.t(ui, "Unread count"), () -> {
            selectedMode[0] = UNREAD_MODE_COUNT;
            syncModeUi.run();
        });
        modeScroll.addView(modeChips);
        body.addView(modeScroll, matchWrap(ui, 4));
        body.addView(modeHint, matchWrap(ui, 4));
        body.addView(unreadCountInput, matchWrap(ui, 4));

        // --- 3. Preview / seen text ---
        body.addView(sectionLabel(ui, L10n.t(ui, "Message / seen text")));
        EditText previewInput = new EditText(ui);
        previewInput.setHint(L10n.t(ui, "Leave blank to keep TikTok's text"));
        previewInput.setSingleLine(true);
        previewInput.setText(initPreview);
        body.addView(previewInput, matchWrap(ui, 4));

        HorizontalScrollView textScroll = new HorizontalScrollView(ui);
        textScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout textChips = chipRow(ui);
        addChip(ui, textChips, L10n.t(ui, "Default"), () -> previewInput.setText(""));
        addChip(ui, textChips, L10n.t(ui, "Seen"), () -> {
            previewInput.setText(L10n.t(ui, "Seen"));
            selectedMode[0] = UNREAD_MODE_READ;
            syncModeUi.run();
        });
        addChip(ui, textChips, L10n.t(ui, "Seen 10m ago"), () -> {
            previewInput.setText(L10n.t(ui, "Seen 10m ago"));
            selectedMode[0] = UNREAD_MODE_READ;
            syncModeUi.run();
        });
        addChip(ui, textChips, L10n.t(ui, "Seen 30m ago"), () -> {
            previewInput.setText(L10n.t(ui, "Seen 30m ago"));
            selectedMode[0] = UNREAD_MODE_READ;
            syncModeUi.run();
        });
        addChip(ui, textChips, L10n.t(ui, "Seen 1h ago"), () -> {
            previewInput.setText(L10n.t(ui, "Seen 1h ago"));
            selectedMode[0] = UNREAD_MODE_READ;
            syncModeUi.run();
        });
        addChip(ui, textChips, L10n.t(ui, "Seen 2h ago"), () -> {
            previewInput.setText(L10n.t(ui, "Seen 2h ago"));
            selectedMode[0] = UNREAD_MODE_READ;
            syncModeUi.run();
        });
        addChip(ui, textChips, L10n.t(ui, "Seen yesterday"), () -> {
            previewInput.setText(L10n.t(ui, "Seen yesterday"));
            selectedMode[0] = UNREAD_MODE_READ;
            syncModeUi.run();
        });
        addChip(ui, textChips, L10n.t(ui, "New message"), () -> {
            previewInput.setText(L10n.t(ui, "New message"));
            selectedMode[0] = UNREAD_MODE_DOT;
            syncModeUi.run();
        });
        textScroll.addView(textChips);
        body.addView(textScroll, matchWrap(ui, 6));

        // --- 4. Timestamp label ---
        body.addView(sectionLabel(ui, L10n.t(ui, "Time label")));
        EditText timeInput = new EditText(ui);
        timeInput.setHint(L10n.t(ui, "e.g. now, 10m, 1h (blank = default)"));
        timeInput.setSingleLine(true);
        timeInput.setText(initTime);
        body.addView(timeInput, matchWrap(ui, 4));

        HorizontalScrollView timeScroll = new HorizontalScrollView(ui);
        timeScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout timeChips = chipRow(ui);
        addChip(ui, timeChips, L10n.t(ui, "Default"), () -> timeInput.setText(""));
        addChip(ui, timeChips, L10n.t(ui, "Now"), () -> timeInput.setText(L10n.t(ui, "Now")));
        addChip(ui, timeChips, L10n.t(ui, "10m"), () -> timeInput.setText(L10n.t(ui, "10m")));
        addChip(ui, timeChips, L10n.t(ui, "1h"), () -> timeInput.setText(L10n.t(ui, "1h")));
        addChip(ui, timeChips, L10n.t(ui, "Yesterday"), () -> timeInput.setText(L10n.t(ui, "Yesterday")));
        timeScroll.addView(timeChips);
        body.addView(timeScroll, matchWrap(ui, 6));

        ScrollView scroll = new ScrollView(ui);
        scroll.addView(body);

        String displayName = (label != null && !label.isEmpty()) ? label : KNOWN_NAMES.get(convId);
        String title = (displayName != null && !displayName.isEmpty())
                ? L10n.t(ui, "Local chat") + " · " + displayName
                : L10n.t(ui, "Edit local chat");

        AlertDialog.Builder builder = new AlertDialog.Builder(ui)
                .setTitle(title)
                .setView(scroll)
                .setPositiveButton(L10n.t(ui, "Save"), (dialog, which) -> {
                    int pos = parsePosition(posInput.getText().toString().trim());
                    String preview = previewInput.getText().toString().trim();
                    String time = timeInput.getText().toString().trim();
                    int mode = selectedMode[0];
                    int count = 0;
                    if (mode == UNREAD_MODE_COUNT) {
                        count = Math.max(1, parseIntOrDefault(unreadCountInput.getText().toString().trim(), 1));
                    }
                    if (saveOverride(convId, pos, preview, time, mode, count)) {
                        Utils.showToastShort(L10n.t(ui, "Local chat updated"));
                    }
                })
                .setNegativeButton(L10n.t(ui, "Cancel"), null);

        if (existing != null) {
            builder.setNeutralButton(L10n.t(ui, "Reset"), (dialog, which) -> {
                if (clearOverride(convId)) {
                    Utils.showToastShort(L10n.t(ui, "Restored TikTok's real chat"));
                }
            });
        }
        builder.show();
    }

    private static String modeLabel(Context context, int mode) {
        switch (mode) {
            case UNREAD_MODE_READ:
                return L10n.t(context, "Style: seen / read");
            case UNREAD_MODE_DOT:
                return L10n.t(context, "Style: unread red dot");
            case UNREAD_MODE_COUNT:
                return L10n.t(context, "Style: unread count badge");
            default:
                return L10n.t(context, "Style: TikTok default");
        }
    }

    private static TextView sectionLabel(Context context, String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(13f);
        tv.setTypeface(tv.getTypeface(), Typeface.BOLD);
        tv.setLayoutParams(matchWrap(context, 12));
        return tv;
    }

    private static LinearLayout chipRow(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private static void addChip(Context context, LinearLayout row, String label, Runnable onClick) {
        TextView chip = new TextView(context);
        chip.setText(label);
        chip.setTextSize(12f);
        chip.setTypeface(chip.getTypeface(), Typeface.BOLD);
        chip.setTextColor(Color.WHITE);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(0x3A, 0x3A, 0x3C));
        bg.setCornerRadius(dp(context, 14));
        chip.setBackground(bg);
        chip.setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(context, 6);
        chip.setOnClickListener(v -> onClick.run());
        row.addView(chip, lp);
    }

    private static LinearLayout.LayoutParams matchWrap(Context context, int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(context, topMarginDp);
        return lp;
    }

    // -------------------------------------------------------------------------
    // Helpers & serialization
    // -------------------------------------------------------------------------

    static int normalizePosition(int pos) {
        if (pos == -1) return -1;
        if (pos < 0) return 0;
        return Math.min(pos, MAX_POSITION);
    }

    static int normalizeUnreadMode(int mode, int count) {
        if (mode == UNREAD_MODE_DOT || mode == UNREAD_MODE_READ) return mode;
        if (mode == UNREAD_MODE_COUNT) return count > 0 ? UNREAD_MODE_COUNT : UNREAD_MODE_DOT;
        return UNREAD_MODE_NORMAL;
    }

    static String clampText(String s, int maxLen) {
        if (s == null) return "";
        String trimmed = s.trim();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    static int parsePosition(String text) {
        if (text == null || text.isEmpty()) return 0;
        try {
            return normalizePosition(Integer.parseInt(text));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static int parseIntOrDefault(String text, int fallback) {
        if (text == null || text.isEmpty()) return fallback;
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String currentUid() {
        String test = signedInUidForTests;
        if (test != null) return test.isEmpty() ? null : test;
        String uid = SignedInUser.id();
        return (uid == null || uid.isEmpty()) ? null : uid;
    }

    private static Map<String, Map<String, Entry>> loadedLocked() {
        String raw = Settings.LOCAL_CHATS_DATA.savedValue();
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
        Settings.LOCAL_CHATS_DATA.save(json);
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
                    if (entry.getValue().isEmpty()) continue;
                    convObj.put(entry.getKey(), entry.getValue().toJson());
                }
                if (convObj.length() > 0) out.put(userEntry.getKey(), convObj);
            }
            return out.length() == 0 ? "" : out.toString();
        } catch (JSONException e) {
            return "";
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
        synchronized (SNAPSHOT_LOCK) {
            SNAPSHOTS.clear();
        }
        synchronized (VIEW_LOCK) {
            BOUND_VIEWS.clear();
        }
        KNOWN_NAMES.clear();
        REPLAYING.remove();
        REBINDING.remove();
        signedInUidForTests = null;
        bridgeForTests = null;
        menuRowsForTests = null;
        clock = System::currentTimeMillis;
        cachedEditIcon = -1;
        cachedSetTuxFont = null;
        cachedSetTuxFontOwner = null;
        setTuxFontMissing = false;
    }
}
