/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.inbox;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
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
            // TikTok's popover click wrapper (LX/1Mx2.invoke) casts the result to Boolean
            // and treats TRUE as "dismiss popover".
            Object click = LocalStreaks.function0Click(function0, Boolean.TRUE, () ->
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
    // Dialog UI palette & styling constants
    // -------------------------------------------------------------------------

    private static final int UI_BG_CARD = Color.rgb(0x16, 0x16, 0x1A);
    private static final int UI_BG_SURFACE = Color.rgb(0x22, 0x22, 0x27);
    private static final int UI_BG_SURFACE_ELEV = Color.rgb(0x2C, 0x2C, 0x33);
    private static final int UI_STROKE = Color.rgb(0x32, 0x32, 0x3A);
    private static final int UI_TEXT_PRIMARY = Color.WHITE;
    private static final int UI_TEXT_MUTED = Color.rgb(0x9E, 0x9E, 0xA8);
    private static final int UI_TEXT_HINT = Color.rgb(0x70, 0x70, 0x7A);
    private static final int UI_ACCENT = BADGE_RED;
    private static final int UI_ACCENT_SOFT = Color.argb(0x2A, 0xFE, 0x2C, 0x55);

    // -------------------------------------------------------------------------
    // Minimal LIS reorder persistence
    // -------------------------------------------------------------------------

    static Map<String, Integer> computeMinimalPositions(List<String> naturalIds, List<String> targetIds) {
        Map<String, Integer> result = new LinkedHashMap<>();
        if (targetIds == null || targetIds.isEmpty()) return result;

        Map<String, Integer> natIndex = new HashMap<>();
        if (naturalIds != null) {
            for (int i = 0; i < naturalIds.size(); i++) {
                natIndex.putIfAbsent(naturalIds.get(i), i);
            }
        }

        int m = targetIds.size();
        int[] seq = new int[m];
        for (int i = 0; i < m; i++) {
            Integer idx = natIndex.get(targetIds.get(i));
            seq[i] = idx != null ? idx : -1;
        }

        int[] dp = new int[m];
        int[] prev = new int[m];
        int bestLen = 0;
        int bestEnd = -1;
        for (int i = 0; i < m; i++) {
            dp[i] = seq[i] >= 0 ? 1 : 0;
            prev[i] = -1;
            if (seq[i] >= 0) {
                for (int j = 0; j < i; j++) {
                    if (seq[j] >= 0 && seq[j] < seq[i] && dp[j] + 1 > dp[i]) {
                        dp[i] = dp[j] + 1;
                        prev[i] = j;
                    }
                }
                if (dp[i] > bestLen) {
                    bestLen = dp[i];
                    bestEnd = i;
                }
            }
        }

        boolean[] inLis = new boolean[m];
        int lastLisTargetPos = -1;
        for (int cur = bestEnd; cur != -1; cur = prev[cur]) {
            inLis[cur] = true;
            if (cur > lastLisTargetPos) lastLisTargetPos = cur;
        }

        for (int i = 0; i < m; i++) {
            String id = targetIds.get(i);
            if (inLis[i]) {
                result.put(id, 0);
            } else if (lastLisTargetPos >= 0 && i > lastLisTargetPos) {
                result.put(id, -1);
            } else {
                result.put(id, Math.min(i + 1, MAX_POSITION));
            }
        }
        return result;
    }

    static boolean saveReorderedList(List<String> naturalIds, List<String> targetIds) {
        if (targetIds == null || targetIds.isEmpty()) return false;
        String uid = currentUid();
        if (uid == null) return false;

        Map<String, Integer> positions = computeMinimalPositions(naturalIds, targetIds);
        long baseNow = clock.nowMillis();
        synchronized (LOCK) {
            Map<String, Map<String, Entry>> root = loadedLocked();
            Map<String, Entry> userMap = root.computeIfAbsent(uid, k -> new LinkedHashMap<>());
            int orderStep = 0;
            for (Map.Entry<String, Integer> item : positions.entrySet()) {
                String convId = item.getKey();
                int newPos = item.getValue();
                Entry existing = userMap.get(convId);
                if (existing == null && newPos == 0) continue;
                long ts = baseNow + (++orderStep);
                if (existing == null) {
                    existing = new Entry(newPos, "", "", UNREAD_MODE_NORMAL, 0, ts);
                } else {
                    existing = new Entry(newPos, existing.previewText, existing.timeLabel,
                            existing.unreadMode, existing.unreadCount, ts);
                }
                if (existing.isEmpty()) {
                    userMap.remove(convId);
                } else {
                    userMap.put(convId, existing);
                }
            }
            if (userMap.isEmpty()) root.remove(uid);
            persistLocked(root);
        }
        refreshLive(null);
        return true;
    }

    public static int clearAllPositions() {
        String uid = currentUid();
        if (uid == null) return 0;

        int changed = 0;
        synchronized (LOCK) {
            Map<String, Map<String, Entry>> root = loadedLocked();
            Map<String, Entry> userMap = root.get(uid);
            if (userMap == null || userMap.isEmpty()) return 0;
            List<String> keys = new ArrayList<>(userMap.keySet());
            for (String convId : keys) {
                Entry e = userMap.get(convId);
                if (e == null || e.position == 0) continue;
                changed++;
                Entry updated = new Entry(0, e.previewText, e.timeLabel, e.unreadMode, e.unreadCount, e.updatedAt);
                if (updated.isEmpty()) {
                    userMap.remove(convId);
                } else {
                    userMap.put(convId, updated);
                }
            }
            if (changed > 0) {
                if (userMap.isEmpty()) root.remove(uid);
                persistLocked(root);
            }
        }
        if (changed > 0) refreshLive(null);
        return changed;
    }

    private static List<ChatItem> liveNaturalChats(Context context, String uid) {
        List<ListSnapshot> snapshots;
        synchronized (SNAPSHOT_LOCK) {
            snapshots = new ArrayList<>(SNAPSHOTS.values());
        }
        List<ChatItem> best = Collections.emptyList();
        for (ListSnapshot snap : snapshots) {
            List<ChatItem> current = new ArrayList<>();
            for (Object item : snap.rawList) {
                String id = convIdOf(item);
                if (id == null || id.isEmpty()) continue;
                String name = nameOf(item);
                rememberName(id, name);
                String display = (name != null && !name.trim().isEmpty())
                        ? name.trim() : KNOWN_NAMES.getOrDefault(id, id);
                current.add(new ChatItem(id, display, ""));
            }
            if (current.size() > best.size()) {
                best = current;
            }
        }
        if (!best.isEmpty()) return best;
        return buildChatList(context, uid);
    }

    // -------------------------------------------------------------------------
    // Dialog UI — Manager, Drag-and-Drop Reorder Sheet, Modern Editor Card
    // -------------------------------------------------------------------------

    public static void openManagerDialog(Context context) {
        try {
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

            Dialog dialog = createDarkDialog(ui);
            LinearLayout card = darkCard(ui);
            card.addView(dialogHeader(ui, L10n.t(ui, "Manage local chats"),
                    L10n.t(ui, "Shown on this device only. Never sent to TikTok."), dialog::dismiss));

            TextView reorderBtn = accentOutlineButton(ui, "≡  " + L10n.t(ui, "Drag to reorder"));
            reorderBtn.setOnClickListener(v -> {
                dialog.dismiss();
                openReorderDialog(ui, null);
            });
            card.addView(reorderBtn, matchWrap(ui, 12));

            ScrollView scroll = new ScrollView(ui);
            LinearLayout list = new LinearLayout(ui);
            list.setOrientation(LinearLayout.VERTICAL);
            Map<String, Entry> overrides = snapshotUserMap(uid);
            for (ChatItem item : items) {
                Entry ov = overrides.get(item.convId);
                LinearLayout row = new LinearLayout(ui);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(roundedRect(UI_BG_SURFACE, dp(ui, 12),
                        ov != null ? UI_ACCENT : 0, ov != null ? dp(ui, 1) : 0));
                row.setPadding(dp(ui, 12), dp(ui, 10), dp(ui, 12), dp(ui, 10));

                row.addView(avatarBadge(ui, item.title, 36));

                LinearLayout texts = new LinearLayout(ui);
                texts.setOrientation(LinearLayout.VERTICAL);
                TextView titleTv = new TextView(ui);
                titleTv.setText(item.title);
                titleTv.setTextColor(UI_TEXT_PRIMARY);
                titleTv.setTextSize(14f);
                titleTv.setTypeface(Typeface.DEFAULT_BOLD);
                titleTv.setSingleLine(true);
                titleTv.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(titleTv);

                if (!item.subtitle.isEmpty()) {
                    TextView subTv = new TextView(ui);
                    subTv.setText(item.subtitle);
                    subTv.setTextColor(ov != null ? UI_ACCENT : UI_TEXT_MUTED);
                    subTv.setTextSize(12f);
                    subTv.setSingleLine(true);
                    subTv.setEllipsize(TextUtils.TruncateAt.END);
                    texts.addView(subTv, matchWrap(ui, 2));
                }
                LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                textsLp.leftMargin = dp(ui, 10);
                row.addView(texts, textsLp);

                TextView editHint = new TextView(ui);
                editHint.setText("›");
                editHint.setTextColor(UI_TEXT_HINT);
                editHint.setTextSize(20f);
                editHint.setPadding(dp(ui, 6), 0, 0, 0);
                row.addView(editHint);

                row.setOnClickListener(v -> {
                    dialog.dismiss();
                    openEditor(ui, item.convId, item.title);
                });
                list.addView(row, matchWrap(ui, 6));
            }
            scroll.addView(list);
            int maxListH = Math.round(ui.getResources().getDisplayMetrics().heightPixels * 0.56f);
            LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            scrollLp.topMargin = dp(ui, 8);
            scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (v.getHeight() > maxListH) {
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    lp.height = maxListH;
                    v.setLayoutParams(lp);
                }
            });
            card.addView(scroll, scrollLp);

            if (!overrides.isEmpty()) {
                TextView resetAllBtn = secondaryPillButton(ui, L10n.t(ui, "Reset all"));
                resetAllBtn.setOnClickListener(v -> {
                    int count = clearAllOverrides();
                    dialog.dismiss();
                    if (count > 0) {
                        Utils.showToastShort(L10n.t(ui, "Restored TikTok's real chats"));
                    }
                });
                card.addView(resetAllBtn, matchWrap(ui, 10));
            }

            showDarkDialog(ui, dialog, card);
        } catch (Throwable t) {
            Logger.printException(() -> "Local chats: openManagerDialog failed", t);
        }
    }

    public static void openReorderDialog(Context context, String focusConvId) {
        try {
            Context ui = dialogContext(context);
            if (ui == null) return;
            String uid = currentUid();
            if (uid == null) {
                Utils.showToastShort(L10n.t(ui, "Sign in to TikTok first"));
                return;
            }
            List<ChatItem> natural = liveNaturalChats(ui, uid);
            if (natural.isEmpty()) {
                Utils.showToastShort(L10n.t(ui, "Open your Inbox first"));
                return;
            }

            Map<String, Entry> overrides = snapshotUserMap(uid);
            List<String> naturalIds = new ArrayList<>(natural.size());
            Map<String, ChatItem> byId = new LinkedHashMap<>();
            for (ChatItem item : natural) {
                naturalIds.add(item.convId);
                byId.put(item.convId, item);
            }

            // Order chat items exactly as currently displayed in the Inbox.
            List<Object> orderedObjects = applyOrder(new ArrayList<>(naturalIds), overrides);
            List<ChatItem> working = new ArrayList<>(orderedObjects.size());
            for (Object idObj : orderedObjects) {
                ChatItem item = byId.get(idObj);
                if (item != null) working.add(item);
            }

            Dialog dialog = createDarkDialog(ui);
            LinearLayout card = darkCard(ui);
            card.addView(dialogHeader(ui, L10n.t(ui, "Reorder chats"),
                    L10n.t(ui, "Hold ≡ and drag to move"), dialog::dismiss));

            ScrollView scroll = new ScrollView(ui);
            LinearLayout listLayout = new LinearLayout(ui);
            listLayout.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(listLayout);

            int rowHeight = dp(ui, 56);
            int rowGap = dp(ui, 6);
            int rowStep = rowHeight + rowGap;
            int hotZone = dp(ui, 56);
            int scrollStep = dp(ui, 12);

            List<View> rowViews = new ArrayList<>(working.size());
            List<TextView> rankViews = new ArrayList<>(working.size());

            Runnable refreshRanks = () -> {
                for (int i = 0; i < rankViews.size(); i++) {
                    TextView rv = rankViews.get(i);
                    rv.setText(String.valueOf(i + 1));
                    boolean isFocus = focusConvId != null && focusConvId.equals(working.get(i).convId);
                    rv.setBackground(roundedRect(isFocus ? UI_ACCENT : UI_BG_SURFACE_ELEV, dp(ui, 12), 0, 0));
                    rv.setTextColor(isFocus ? Color.WHITE : UI_TEXT_MUTED);
                }
            };

            final View[] focusView = new View[1];
            for (int i = 0; i < working.size(); i++) {
                ChatItem item = working.get(i);
                boolean isFocus = focusConvId != null && focusConvId.equals(item.convId);
                Entry ov = overrides.get(item.convId);

                LinearLayout row = new LinearLayout(ui);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(roundedRect(UI_BG_SURFACE, dp(ui, 14),
                        isFocus ? UI_ACCENT : 0, isFocus ? dp(ui, 1) : 0));
                row.setPadding(dp(ui, 4), 0, dp(ui, 8), 0);

                // Wide touch target drag handle.
                TextView handle = new TextView(ui);
                handle.setText("≡");
                handle.setTextColor(isFocus ? UI_ACCENT : UI_TEXT_MUTED);
                handle.setTextSize(22f);
                handle.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(ui, 42), rowHeight);
                row.addView(handle, handleLp);

                TextView rank = new TextView(ui);
                rank.setTextSize(12f);
                rank.setTypeface(Typeface.DEFAULT_BOLD);
                rank.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams rankLp = new LinearLayout.LayoutParams(dp(ui, 26), dp(ui, 26));
                row.addView(rank, rankLp);

                LinearLayout info = new LinearLayout(ui);
                info.setOrientation(LinearLayout.VERTICAL);
                TextView nameTv = new TextView(ui);
                nameTv.setText(item.title);
                nameTv.setTextColor(UI_TEXT_PRIMARY);
                nameTv.setTextSize(14f);
                nameTv.setTypeface(Typeface.DEFAULT_BOLD);
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(nameTv);
                if (ov != null) {
                    String tag = summarizeTextAndBadge(ui, ov);
                    if (!tag.isEmpty()) {
                        TextView subTv = new TextView(ui);
                        subTv.setText(tag);
                        subTv.setTextColor(UI_TEXT_MUTED);
                        subTv.setTextSize(11f);
                        subTv.setSingleLine(true);
                        subTv.setEllipsize(TextUtils.TruncateAt.END);
                        info.addView(subTv);
                    }
                }
                LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                infoLp.leftMargin = dp(ui, 10);
                row.addView(info, infoLp);

                // Quick 1-tap button to jump this chat straight to position 1 (top).
                TextView topBtn = new TextView(ui);
                topBtn.setText("↑");
                topBtn.setTextColor(UI_TEXT_PRIMARY);
                topBtn.setTextSize(15f);
                topBtn.setTypeface(Typeface.DEFAULT_BOLD);
                topBtn.setGravity(Gravity.CENTER);
                topBtn.setBackground(roundedRect(UI_BG_SURFACE_ELEV, dp(ui, 10), 0, 0));
                LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(dp(ui, 34), dp(ui, 34));
                topLp.leftMargin = dp(ui, 6);
                row.addView(topBtn, topLp);

                topBtn.setOnClickListener(v -> {
                    int idx = rowViews.indexOf(row);
                    if (idx <= 0) return;
                    ChatItem moved = working.remove(idx);
                    working.add(0, moved);
                    View mv = rowViews.remove(idx);
                    rowViews.add(0, mv);
                    TextView mr = rankViews.remove(idx);
                    rankViews.add(0, mr);
                    listLayout.removeViewAt(idx);
                    listLayout.addView(mv, 0);
                    refreshRanks.run();
                    scroll.smoothScrollTo(0, 0);
                });

                View.OnTouchListener dragListener = new View.OnTouchListener() {
                    float lastRawY;
                    float dragOffsetY;
                    int dragIdx = -1;

                    @Override
                    public boolean onTouch(View v, MotionEvent event) {
                        int action = event.getActionMasked();
                        if (action == MotionEvent.ACTION_DOWN) {
                            dragIdx = rowViews.indexOf(row);
                            if (dragIdx < 0) return false;
                            lastRawY = event.getRawY();
                            dragOffsetY = 0f;
                            scroll.requestDisallowInterceptTouchEvent(true);
                            row.setElevation(dp(ui, 10));
                            row.setScaleX(1.02f);
                            row.setScaleY(1.02f);
                            row.setBackground(roundedRect(UI_BG_SURFACE_ELEV, dp(ui, 14), UI_ACCENT, dp(ui, 2)));
                            return true;
                        }
                        if (action == MotionEvent.ACTION_MOVE && dragIdx >= 0) {
                            float rawY = event.getRawY();
                            dragOffsetY += rawY - lastRawY;
                            lastRawY = rawY;
                            row.setTranslationY(dragOffsetY);

                            // Swap whenever the dragged row crosses half a row step.
                            while (dragIdx > 0 && dragOffsetY < -rowStep * 0.55f) {
                                int target = dragIdx - 1;
                                swapInLists(working, rowViews, rankViews, listLayout, dragIdx, target);
                                dragIdx = target;
                                dragOffsetY += rowStep;
                                row.setTranslationY(dragOffsetY);
                                refreshRanks.run();
                            }
                            while (dragIdx < working.size() - 1 && dragOffsetY > rowStep * 0.55f) {
                                int target = dragIdx + 1;
                                swapInLists(working, rowViews, rankViews, listLayout, dragIdx, target);
                                dragIdx = target;
                                dragOffsetY -= rowStep;
                                row.setTranslationY(dragOffsetY);
                                refreshRanks.run();
                            }

                            // Gentle edge auto-scroll inside the dialog list.
                            int[] loc = new int[2];
                            scroll.getLocationOnScreen(loc);
                            float localY = rawY - loc[1];
                            if (localY < hotZone) {
                                scroll.scrollBy(0, -scrollStep);
                            } else if (localY > scroll.getHeight() - hotZone) {
                                scroll.scrollBy(0, scrollStep);
                            }
                            return true;
                        }
                        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                            scroll.requestDisallowInterceptTouchEvent(false);
                            boolean keepFocus = focusConvId != null && dragIdx >= 0
                                    && dragIdx < working.size()
                                    && focusConvId.equals(working.get(dragIdx).convId);
                            row.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(140).start();
                            row.setElevation(0f);
                            row.setBackground(roundedRect(UI_BG_SURFACE, dp(ui, 14),
                                    keepFocus ? UI_ACCENT : 0, keepFocus ? dp(ui, 1) : 0));
                            dragIdx = -1;
                            refreshRanks.run();
                            return true;
                        }
                        return false;
                    }
                };
                handle.setOnTouchListener(dragListener);

                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, rowHeight);
                rowLp.bottomMargin = rowGap;
                listLayout.addView(row, rowLp);
                rowViews.add(row);
                rankViews.add(rank);
                if (isFocus) focusView[0] = row;
            }
            refreshRanks.run();

            int maxListH = Math.round(ui.getResources().getDisplayMetrics().heightPixels * 0.56f);
            LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            scrollLp.topMargin = dp(ui, 10);
            scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (v.getHeight() > maxListH) {
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    lp.height = maxListH;
                    v.setLayoutParams(lp);
                }
            });
            card.addView(scroll, scrollLp);

            if (focusView[0] != null) {
                scroll.post(() -> {
                    int targetY = Math.max(0, focusView[0].getTop() - dp(ui, 80));
                    scroll.scrollTo(0, targetY);
                });
            }

            // Action footer.
            TextView saveBtn = primaryPillButton(ui, L10n.t(ui, "Save order"));
            saveBtn.setOnClickListener(v -> {
                List<String> targetIds = new ArrayList<>(working.size());
                for (ChatItem item : working) targetIds.add(item.convId);
                if (saveReorderedList(naturalIds, targetIds)) {
                    Utils.showToastShort(L10n.t(ui, "Chat order saved"));
                }
                dialog.dismiss();
            });
            card.addView(saveBtn, matchWrap(ui, 12));

            LinearLayout bottomRow = new LinearLayout(ui);
            bottomRow.setOrientation(LinearLayout.HORIZONTAL);
            TextView resetBtn = secondaryPillButton(ui, L10n.t(ui, "Reset order"));
            resetBtn.setOnClickListener(v -> {
                clearAllPositions();
                Utils.showToastShort(L10n.t(ui, "Chat order reset"));
                dialog.dismiss();
            });
            TextView cancelBtn = secondaryPillButton(ui, L10n.t(ui, "Cancel"));
            cancelBtn.setOnClickListener(v -> dialog.dismiss());
            LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            b1.rightMargin = dp(ui, 6);
            LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            b2.leftMargin = dp(ui, 6);
            bottomRow.addView(resetBtn, b1);
            bottomRow.addView(cancelBtn, b2);
            card.addView(bottomRow, matchWrap(ui, 8));

            showDarkDialog(ui, dialog, card);
        } catch (Throwable t) {
            Logger.printException(() -> "Local chats: openReorderDialog failed", t);
        }
    }

    private static void swapInLists(List<ChatItem> items, List<View> views, List<TextView> ranks,
                                    LinearLayout container, int from, int to) {
        Collections.swap(items, from, to);
        Collections.swap(views, from, to);
        Collections.swap(ranks, from, to);
        View moved = container.getChildAt(from);
        container.removeViewAt(from);
        container.addView(moved, to);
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
        String rest = summarizeTextAndBadge(context, entry);
        if (!rest.isEmpty()) parts.add(rest);
        return String.join(" · ", parts);
    }

    private static String summarizeTextAndBadge(Context context, Entry entry) {
        List<String> parts = new ArrayList<>();
        if (!entry.previewText.isEmpty()) parts.add(entry.previewText);
        if (!entry.timeLabel.isEmpty()) parts.add(entry.timeLabel);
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
        try {
            Context ui = dialogContext(context);
            if (ui == null || convId == null || convId.isEmpty()) return;

            Entry existing = getEntry(convId);
            final int[] selectedPos = {existing != null ? existing.position : 0};
            final int[] selectedMode = {existing != null ? existing.unreadMode : UNREAD_MODE_NORMAL};
            final int[] selectedCount = {existing != null && existing.unreadCount > 0 ? existing.unreadCount : 1};
            String initPreview = existing != null ? existing.previewText : "";
            String initTime = existing != null ? existing.timeLabel : "";

            String displayName = (label != null && !label.isEmpty()) ? label : KNOWN_NAMES.get(convId);
            String shownName = (displayName != null && !displayName.isEmpty())
                    ? displayName : L10n.t(ui, "Local chat");

            Dialog dialog = createDarkDialog(ui);
            LinearLayout card = darkCard(ui);
            card.addView(dialogHeader(ui, shownName,
                    L10n.t(ui, "Shown on this device only. Never sent to TikTok."), dialog::dismiss));

            ScrollView scroll = new ScrollView(ui);
            LinearLayout body = new LinearLayout(ui);
            body.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(body);

            // --- Live Row Preview Card ---
            LinearLayout previewCard = new LinearLayout(ui);
            previewCard.setOrientation(LinearLayout.HORIZONTAL);
            previewCard.setGravity(Gravity.CENTER_VERTICAL);
            previewCard.setBackground(roundedRect(UI_BG_SURFACE, dp(ui, 14), UI_STROKE, dp(ui, 1)));
            previewCard.setPadding(dp(ui, 12), dp(ui, 10), dp(ui, 12), dp(ui, 10));
            previewCard.addView(avatarBadge(ui, shownName, 44));

            LinearLayout previewTexts = new LinearLayout(ui);
            previewTexts.setOrientation(LinearLayout.VERTICAL);
            TextView pvName = new TextView(ui);
            pvName.setText(shownName);
            pvName.setTextColor(UI_TEXT_PRIMARY);
            pvName.setTextSize(15f);
            pvName.setSingleLine(true);
            pvName.setEllipsize(TextUtils.TruncateAt.END);
            previewTexts.addView(pvName);

            LinearLayout pvSubRow = new LinearLayout(ui);
            pvSubRow.setOrientation(LinearLayout.HORIZONTAL);
            pvSubRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView pvMsg = new TextView(ui);
            pvMsg.setTextSize(13f);
            pvMsg.setSingleLine(true);
            pvMsg.setEllipsize(TextUtils.TruncateAt.END);
            pvSubRow.addView(pvMsg, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView pvTime = new TextView(ui);
            pvTime.setTextColor(UI_TEXT_MUTED);
            pvTime.setTextSize(12f);
            pvTime.setSingleLine(true);
            LinearLayout.LayoutParams pvTimeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pvTimeLp.leftMargin = dp(ui, 6);
            pvSubRow.addView(pvTime, pvTimeLp);
            previewTexts.addView(pvSubRow, matchWrap(ui, 2));

            LinearLayout.LayoutParams pvTextsLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            pvTextsLp.leftMargin = dp(ui, 12);
            previewCard.addView(previewTexts, pvTextsLp);

            FrameLayout pvBadgeHolder = new FrameLayout(ui);
            LinearLayout.LayoutParams pvBadgeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pvBadgeLp.leftMargin = dp(ui, 8);
            previewCard.addView(pvBadgeHolder, pvBadgeLp);

            body.addView(previewCard, matchWrap(ui, 10));

            // Inputs declared early so presets & live preview update them cleanly.
            EditText previewInput = darkEditText(ui, L10n.t(ui, "Custom message or seen text"));
            previewInput.setText(initPreview);
            EditText timeInput = darkEditText(ui, L10n.t(ui, "Time"));
            timeInput.setText(initTime);

            // Live preview refresher.
            final Runnable[] syncUiHolder = new Runnable[1];
            Runnable updatePreview = () -> {
                String msg = previewInput.getText().toString().trim();
                String tm = timeInput.getText().toString().trim();
                boolean isUnread = selectedMode[0] == UNREAD_MODE_DOT || selectedMode[0] == UNREAD_MODE_COUNT;
                pvName.setTypeface(Typeface.defaultFromStyle(isUnread ? Typeface.BOLD : Typeface.NORMAL));
                pvMsg.setTypeface(Typeface.defaultFromStyle(isUnread ? Typeface.BOLD : Typeface.NORMAL));
                pvMsg.setTextColor(isUnread ? Color.WHITE : UI_TEXT_MUTED);
                pvMsg.setText(msg.isEmpty() ? L10n.t(ui, "TikTok default") : msg);
                pvTime.setText(tm.isEmpty() ? "" : "· " + tm);
                pvBadgeHolder.removeAllViews();
                if (isUnread) {
                    View badge = buildBadgeView(ui, selectedMode[0], selectedCount[0]);
                    pvBadgeHolder.addView(badge);
                }
            };

            // --- Section 1: Position (1-tap + drag-and-drop) ---
            LinearLayout posHeader = new LinearLayout(ui);
            posHeader.setOrientation(LinearLayout.HORIZONTAL);
            posHeader.setGravity(Gravity.CENTER_VERTICAL);
            TextView posLabel = sectionLabel(ui, L10n.t(ui, "Chat position"));
            posLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView posStatus = new TextView(ui);
            posStatus.setTextColor(UI_ACCENT);
            posStatus.setTextSize(12f);
            posStatus.setTypeface(Typeface.DEFAULT_BOLD);
            posHeader.addView(posLabel);
            posHeader.addView(posStatus);
            body.addView(posHeader, matchWrap(ui, 14));

            int[] posValues = {0, 1, -1};
            String[] posLabels = {
                    L10n.t(ui, "Default"),
                    L10n.t(ui, "Top (1)"),
                    L10n.t(ui, "Bottom"),
            };
            LinearLayout posBar = segmentedRow(ui);
            List<TextView> posBtns = new ArrayList<>();
            for (int i = 0; i < posValues.length; i++) {
                final int val = posValues[i];
                TextView btn = segmentButton(ui, posLabels[i]);
                btn.setOnClickListener(v -> {
                    selectedPos[0] = val;
                    syncUiHolder[0].run();
                });
                posBtns.add(btn);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ui, 36), 1f);
                if (i > 0) lp.leftMargin = dp(ui, 4);
                posBar.addView(btn, lp);
            }
            body.addView(posBar, matchWrap(ui, 6));

            TextView dragBtn = accentOutlineButton(ui, "≡  " + L10n.t(ui, "Drag to reorder"));
            dragBtn.setOnClickListener(v -> {
                dialog.dismiss();
                openReorderDialog(ui, convId);
            });
            body.addView(dragBtn, matchWrap(ui, 8));

            // --- Section 2: Appearance (Normal / Seen / Dot / Count) ---
            body.addView(sectionLabel(ui, L10n.t(ui, "Read / unread style")), matchWrap(ui, 14));
            int[] modeValues = {UNREAD_MODE_NORMAL, UNREAD_MODE_READ, UNREAD_MODE_DOT, UNREAD_MODE_COUNT};
            String[] modeLabels = {
                    L10n.t(ui, "Default"),
                    L10n.t(ui, "Seen"),
                    "• " + L10n.t(ui, "Dot"),
                    L10n.t(ui, "Count"),
            };
            LinearLayout modeBar = segmentedRow(ui);
            List<TextView> modeBtns = new ArrayList<>();
            for (int i = 0; i < modeValues.length; i++) {
                final int mv = modeValues[i];
                TextView btn = segmentButton(ui, modeLabels[i]);
                btn.setOnClickListener(v -> {
                    selectedMode[0] = mv;
                    syncUiHolder[0].run();
                });
                modeBtns.add(btn);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ui, 36), 1f);
                if (i > 0) lp.leftMargin = dp(ui, 4);
                modeBar.addView(btn, lp);
            }
            body.addView(modeBar, matchWrap(ui, 6));

            // Count stepper (only visible in Count mode).
            LinearLayout stepperRow = new LinearLayout(ui);
            stepperRow.setOrientation(LinearLayout.HORIZONTAL);
            stepperRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView minusBtn = stepperBtn(ui, "−");
            TextView countDisplay = new TextView(ui);
            countDisplay.setTextColor(Color.WHITE);
            countDisplay.setTextSize(15f);
            countDisplay.setTypeface(Typeface.DEFAULT_BOLD);
            countDisplay.setGravity(Gravity.CENTER);
            TextView plusBtn = stepperBtn(ui, "+");
            minusBtn.setOnClickListener(v -> {
                selectedCount[0] = Math.max(1, selectedCount[0] - 1);
                syncUiHolder[0].run();
            });
            plusBtn.setOnClickListener(v -> {
                selectedCount[0] = Math.min(MAX_UNREAD_COUNT, selectedCount[0] + 1);
                syncUiHolder[0].run();
            });
            stepperRow.addView(minusBtn, new LinearLayout.LayoutParams(dp(ui, 40), dp(ui, 36)));
            stepperRow.addView(countDisplay, new LinearLayout.LayoutParams(dp(ui, 44), dp(ui, 36)));
            stepperRow.addView(plusBtn, new LinearLayout.LayoutParams(dp(ui, 40), dp(ui, 36)));

            int[] quickCounts = {1, 3, 5, 10, 99};
            for (int qc : quickCounts) {
                TextView qBtn = quickChip(ui, qc == 99 ? "99+" : String.valueOf(qc));
                qBtn.setOnClickListener(v -> {
                    selectedCount[0] = qc == 99 ? 100 : qc;
                    syncUiHolder[0].run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, dp(ui, 32), 1f);
                lp.leftMargin = dp(ui, 6);
                stepperRow.addView(qBtn, lp);
            }
            body.addView(stepperRow, matchWrap(ui, 8));

            // --- Section 3: One-tap message / seen presets ---
            body.addView(sectionLabel(ui, L10n.t(ui, "Quick text")), matchWrap(ui, 14));
            LinearLayout presetRow1 = new LinearLayout(ui);
            presetRow1.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout presetRow2 = new LinearLayout(ui);
            presetRow2.setOrientation(LinearLayout.HORIZONTAL);

            String[][] presets1 = {
                    {L10n.t(ui, "Seen"), L10n.t(ui, "Seen"), "", String.valueOf(UNREAD_MODE_READ)},
                    {L10n.t(ui, "10m"), L10n.t(ui, "Seen 10m ago"), L10n.t(ui, "10m"), String.valueOf(UNREAD_MODE_READ)},
                    {L10n.t(ui, "30m"), L10n.t(ui, "Seen 30m ago"), L10n.t(ui, "30m"), String.valueOf(UNREAD_MODE_READ)},
                    {L10n.t(ui, "1h"), L10n.t(ui, "Seen 1h ago"), L10n.t(ui, "1h"), String.valueOf(UNREAD_MODE_READ)},
            };
            String[][] presets2 = {
                    {L10n.t(ui, "2h"), L10n.t(ui, "Seen 2h ago"), L10n.t(ui, "2h"), String.valueOf(UNREAD_MODE_READ)},
                    {L10n.t(ui, "Yesterday"), L10n.t(ui, "Seen yesterday"), L10n.t(ui, "Yesterday"), String.valueOf(UNREAD_MODE_READ)},
                    {L10n.t(ui, "New message"), L10n.t(ui, "New message"), L10n.t(ui, "Now"), String.valueOf(UNREAD_MODE_DOT)},
                    {L10n.t(ui, "Clear"), "", "", String.valueOf(UNREAD_MODE_NORMAL)},
            };

            List<TextView> presetBtns = new ArrayList<>();
            List<String> presetTexts = new ArrayList<>();
            populatePresetRow(ui, presetRow1, presets1, previewInput, timeInput, selectedMode, syncUiHolder, presetBtns, presetTexts);
            populatePresetRow(ui, presetRow2, presets2, previewInput, timeInput, selectedMode, syncUiHolder, presetBtns, presetTexts);
            body.addView(presetRow1, matchWrap(ui, 6));
            body.addView(presetRow2, matchWrap(ui, 6));

            // Compact side-by-side custom inputs.
            LinearLayout inputRow = new LinearLayout(ui);
            inputRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.9f);
            msgLp.rightMargin = dp(ui, 6);
            LinearLayout.LayoutParams tmLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            inputRow.addView(previewInput, msgLp);
            inputRow.addView(timeInput, tmLp);
            body.addView(inputRow, matchWrap(ui, 8));

            syncUiHolder[0] = () -> {
                for (int i = 0; i < posValues.length; i++) {
                    styleSegmentButton(ui, posBtns.get(i), selectedPos[0] == posValues[i]);
                }
                if (selectedPos[0] >= 1) {
                    posStatus.setText(L10n.f(ui, "Position %1$d", selectedPos[0]));
                } else if (selectedPos[0] == -1) {
                    posStatus.setText(L10n.t(ui, "Bottom"));
                } else {
                    posStatus.setText("");
                }

                for (int i = 0; i < modeValues.length; i++) {
                    styleSegmentButton(ui, modeBtns.get(i), selectedMode[0] == modeValues[i]);
                }
                stepperRow.setVisibility(selectedMode[0] == UNREAD_MODE_COUNT ? View.VISIBLE : View.GONE);
                countDisplay.setText(selectedCount[0] > 99 ? "99+" : String.valueOf(selectedCount[0]));

                String curMsg = previewInput.getText().toString().trim();
                for (int i = 0; i < presetBtns.size(); i++) {
                    String expected = presetTexts.get(i);
                    boolean active = !expected.isEmpty() && expected.equals(curMsg);
                    presetBtns.get(i).setBackground(roundedRect(
                            active ? UI_ACCENT_SOFT : UI_BG_SURFACE,
                            dp(ui, 10),
                            active ? UI_ACCENT : UI_STROKE,
                            dp(ui, 1)));
                    presetBtns.get(i).setTextColor(active ? Color.WHITE : UI_TEXT_MUTED);
                }
                updatePreview.run();
            };

            TextWatcher watcher = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    syncUiHolder[0].run();
                }
            };
            previewInput.addTextChangedListener(watcher);
            timeInput.addTextChangedListener(watcher);
            syncUiHolder[0].run();

            int maxBodyH = Math.round(ui.getResources().getDisplayMetrics().heightPixels * 0.62f);
            LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (v.getHeight() > maxBodyH) {
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    lp.height = maxBodyH;
                    v.setLayoutParams(lp);
                }
            });
            card.addView(scroll, scrollLp);

            // Bottom action buttons.
            TextView saveBtn = primaryPillButton(ui, L10n.t(ui, "Save"));
            saveBtn.setOnClickListener(v -> {
                String preview = previewInput.getText().toString().trim();
                String time = timeInput.getText().toString().trim();
                int mode = selectedMode[0];
                int count = mode == UNREAD_MODE_COUNT ? Math.max(1, selectedCount[0]) : 0;
                if (saveOverride(convId, selectedPos[0], preview, time, mode, count)) {
                    Utils.showToastShort(L10n.t(ui, "Local chat updated"));
                }
                dialog.dismiss();
            });
            card.addView(saveBtn, matchWrap(ui, 14));

            LinearLayout bottomRow = new LinearLayout(ui);
            bottomRow.setOrientation(LinearLayout.HORIZONTAL);
            if (existing != null) {
                TextView resetBtn = secondaryPillButton(ui, L10n.t(ui, "Reset"));
                resetBtn.setOnClickListener(v -> {
                    if (clearOverride(convId)) {
                        Utils.showToastShort(L10n.t(ui, "Restored TikTok's real chat"));
                    }
                    dialog.dismiss();
                });
                LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                b1.rightMargin = dp(ui, 6);
                bottomRow.addView(resetBtn, b1);
            }
            TextView cancelBtn = secondaryPillButton(ui, L10n.t(ui, "Cancel"));
            cancelBtn.setOnClickListener(v -> dialog.dismiss());
            LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (existing != null) b2.leftMargin = dp(ui, 6);
            bottomRow.addView(cancelBtn, b2);
            card.addView(bottomRow, matchWrap(ui, 8));

            showDarkDialog(ui, dialog, card);
        } catch (Throwable t) {
            Logger.printException(() -> "Local chats: openEditor failed", t);
        }
    }

    private static void populatePresetRow(Context ui, LinearLayout row, String[][] defs,
                                          EditText previewInput, EditText timeInput,
                                          int[] selectedMode, Runnable[] syncUiHolder,
                                          List<TextView> btns, List<String> expectedTexts) {
        for (int i = 0; i < defs.length; i++) {
            String chipLabel = defs[i][0];
            String msgVal = defs[i][1];
            String timeVal = defs[i][2];
            int modeVal = Integer.parseInt(defs[i][3]);
            TextView chip = new TextView(ui);
            chip.setText(chipLabel);
            chip.setTextSize(12f);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setPadding(dp(ui, 4), dp(ui, 8), dp(ui, 4), dp(ui, 8));
            chip.setOnClickListener(v -> {
                previewInput.setText(msgVal);
                previewInput.setSelection(previewInput.getText().length());
                if (!timeVal.isEmpty() || msgVal.isEmpty()) {
                    timeInput.setText(timeVal);
                }
                selectedMode[0] = modeVal;
                syncUiHolder[0].run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(ui, 6);
            row.addView(chip, lp);
            btns.add(chip);
            expectedTexts.add(msgVal);
        }
    }

    // -------------------------------------------------------------------------
    // Dark card UI factory helpers
    // -------------------------------------------------------------------------

    private static Dialog createDarkDialog(Context ui) {
        Dialog dialog = new Dialog(ui);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        return dialog;
    }

    private static void showDarkDialog(Context ui, Dialog dialog, View content) {
        dialog.setContentView(content);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            int width = ui.getResources().getDisplayMetrics().widthPixels - dp(ui, 20);
            w.setLayout(Math.max(dp(ui, 280), width), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            WindowManager.LayoutParams attrs = w.getAttributes();
            attrs.y = dp(ui, 12);
            w.setAttributes(attrs);
        }
        dialog.show();
    }

    private static LinearLayout darkCard(Context ui) {
        LinearLayout card = new LinearLayout(ui);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedRect(UI_BG_CARD, dp(ui, 22), UI_STROKE, dp(ui, 1)));
        int pad = dp(ui, 16);
        card.setPadding(pad, dp(ui, 16), pad, dp(ui, 16));
        return card;
    }

    private static LinearLayout dialogHeader(Context ui, String title, String subtitle, Runnable onClose) {
        LinearLayout header = new LinearLayout(ui);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titles = new LinearLayout(ui);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(ui);
        titleTv.setText(title);
        titleTv.setTextColor(UI_TEXT_PRIMARY);
        titleTv.setTextSize(17f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(titleTv);

        TextView subTv = new TextView(ui);
        subTv.setText(subtitle);
        subTv.setTextColor(UI_TEXT_MUTED);
        subTv.setTextSize(11.5f);
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(subTv, matchWrap(ui, 2));

        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = new TextView(ui);
        close.setText("×");
        close.setTextColor(UI_TEXT_MUTED);
        close.setTextSize(20f);
        close.setGravity(Gravity.CENTER);
        close.setBackground(roundedRect(UI_BG_SURFACE, dp(ui, 16), 0, 0));
        close.setOnClickListener(v -> onClose.run());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(ui, 32), dp(ui, 32));
        closeLp.leftMargin = dp(ui, 10);
        header.addView(close, closeLp);
        return header;
    }

    private static TextView avatarBadge(Context ui, String name, int sizeDp) {
        TextView tv = new TextView(ui);
        String initial = (name != null && !name.trim().isEmpty())
                ? name.trim().substring(0, 1).toUpperCase(java.util.Locale.getDefault()) : "?";
        tv.setText(initial);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(sizeDp >= 40 ? 18f : 15f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.rgb(0x3A, 0x3A, 0x44));
        tv.setBackground(bg);
        int px = dp(ui, sizeDp);
        tv.setLayoutParams(new LinearLayout.LayoutParams(px, px));
        return tv;
    }

    private static LinearLayout segmentedRow(Context ui) {
        LinearLayout row = new LinearLayout(ui);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackground(roundedRect(UI_BG_SURFACE, dp(ui, 12), 0, 0));
        int p = dp(ui, 3);
        row.setPadding(p, p, p, p);
        return row;
    }

    private static TextView segmentButton(Context ui, String label) {
        TextView tv = new TextView(ui);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        return tv;
    }

    private static void styleSegmentButton(Context ui, TextView btn, boolean active) {
        btn.setBackground(active ? roundedRect(UI_ACCENT, dp(ui, 9), 0, 0) : null);
        btn.setTextColor(active ? Color.WHITE : UI_TEXT_MUTED);
    }

    private static TextView stepperBtn(Context ui, String label) {
        TextView tv = new TextView(ui);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(18f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedRect(UI_BG_SURFACE_ELEV, dp(ui, 10), 0, 0));
        return tv;
    }

    private static TextView quickChip(Context ui, String label) {
        TextView tv = new TextView(ui);
        tv.setText(label);
        tv.setTextColor(UI_TEXT_MUTED);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedRect(UI_BG_SURFACE, dp(ui, 10), UI_STROKE, dp(ui, 1)));
        return tv;
    }

    private static EditText darkEditText(Context ui, String hint) {
        EditText et = new EditText(ui);
        et.setHint(hint);
        et.setHintTextColor(UI_TEXT_HINT);
        et.setTextColor(Color.WHITE);
        et.setTextSize(13.5f);
        et.setSingleLine(true);
        et.setBackground(roundedRect(UI_BG_SURFACE, dp(ui, 12), UI_STROKE, dp(ui, 1)));
        et.setPadding(dp(ui, 12), dp(ui, 9), dp(ui, 12), dp(ui, 9));
        return et;
    }

    private static TextView primaryPillButton(Context ui, String label) {
        TextView tv = new TextView(ui);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(14.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedRect(UI_ACCENT, dp(ui, 12), 0, 0));
        tv.setPadding(dp(ui, 14), dp(ui, 11), dp(ui, 14), dp(ui, 11));
        return tv;
    }

    private static TextView secondaryPillButton(Context ui, String label) {
        TextView tv = new TextView(ui);
        tv.setText(label);
        tv.setTextColor(UI_TEXT_PRIMARY);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedRect(UI_BG_SURFACE, dp(ui, 12), UI_STROKE, dp(ui, 1)));
        tv.setPadding(dp(ui, 12), dp(ui, 10), dp(ui, 12), dp(ui, 10));
        return tv;
    }

    private static TextView accentOutlineButton(Context ui, String label) {
        TextView tv = new TextView(ui);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedRect(UI_ACCENT_SOFT, dp(ui, 12), UI_ACCENT, dp(ui, 1)));
        tv.setPadding(dp(ui, 14), dp(ui, 10), dp(ui, 14), dp(ui, 10));
        return tv;
    }

    private static GradientDrawable roundedRect(int fill, int radiusPx, int strokeColor, int strokePx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fill);
        gd.setCornerRadius(radiusPx);
        if (strokePx > 0 && strokeColor != 0) {
            gd.setStroke(strokePx, strokeColor);
        }
        return gd;
    }

    private static TextView sectionLabel(Context context, String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(UI_TEXT_MUTED);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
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
            return (activity.isFinishing() || activity.isDestroyed()) ? null : activity;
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
