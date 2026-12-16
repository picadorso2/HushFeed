/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/picadorso2/HushFeed
 */
package app.morphe.extension.tiktok.inbox;

import android.content.Context;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Movie;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;

import androidx.annotation.Nullable;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.tiktok.SignedInUser;
import app.morphe.extension.tiktok.settings.L10n;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Discovers on-device TikTok DM contacts, cached profile pictures, and TikTok's own
 * Streak / Pet GIFs, WebPs, and drawables without making any network requests.
 */
public final class StreakStoryAssets {
    private static final int MAX_DISCOVERED_VISUALS = 24;
    private static final int MAX_ASSET_BYTES = 4 * 1024 * 1024;
    private static final int MAX_SCAN_DEPTH = 5;
    private static final int MAX_SCAN_ENTRIES = 600;
    private static final String[] STREAK_KEYWORDS = {
            "streak", "flame", "spark", "pet", "fire", "milestone", "ignite", "ember"
    };

    private StreakStoryAssets() {}

    /** A TikTok DM contact read from {@code db_im_contact-<uid>}. */
    public static final class ContactItem {
        public final String uid;
        public final String nickname;
        public final String handle;
        public final List<String> avatarUrls;

        public ContactItem(String uid, String nickname, String handle, List<String> avatarUrls) {
            this.uid = uid == null ? "" : uid;
            this.nickname = nickname == null ? "" : nickname.trim();
            this.handle = handle == null ? "" : handle.trim();
            this.avatarUrls = avatarUrls == null ? Collections.emptyList() : avatarUrls;
        }

        public String displayName() {
            if (!nickname.isEmpty()) return nickname;
            if (!handle.isEmpty()) return "@" + handle;
            return uid;
        }

        public String listLabel() {
            String name = displayName();
            if (!handle.isEmpty() && !name.equals("@" + handle)) {
                return name + " (@" + handle + ")";
            }
            return name;
        }
    }

    public enum SourceKind {
        GECKO_CACHE,
        APK_ASSET,
        APK_RESOURCE,
        CUSTOM,
        BUILTIN_TIER
    }

    /** A Streak visual or GIF: either discovered from TikTok on device or a built-in tier. */
    public static final class StreakVisual {
        public final String id;
        public final String label;
        public final SourceKind sourceKind;
        @Nullable public final Bitmap previewBitmap;
        @Nullable public final byte[] rawBytes;
        @Nullable public final String mimeType;
        public final int primaryColor;
        public final int secondaryColor;

        public StreakVisual(String id, String label, SourceKind sourceKind,
                @Nullable Bitmap previewBitmap, @Nullable byte[] rawBytes,
                @Nullable String mimeType, int primaryColor, int secondaryColor) {
            this.id = id;
            this.label = label;
            this.sourceKind = sourceKind;
            this.previewBitmap = previewBitmap;
            this.rawBytes = rawBytes;
            this.mimeType = mimeType;
            this.primaryColor = primaryColor;
            this.secondaryColor = secondaryColor;
        }

        public boolean isAnimated() {
            if (rawBytes == null || rawBytes.length < 12) return false;
            return isGif(rawBytes) || isAnimatedWebp(rawBytes);
        }

        public boolean isGifBytes() {
            return rawBytes != null && isGif(rawBytes);
        }

        public String badgeLabel(Context context) {
            switch (sourceKind) {
                case GECKO_CACHE:
                    return L10n.t(context, "TikTok cache");
                case APK_ASSET:
                    return L10n.t(context, "TikTok asset");
                case APK_RESOURCE:
                    return L10n.t(context, "TikTok icon");
                case CUSTOM:
                    return L10n.t(context, "Custom visual");
                default:
                    return L10n.t(context, label);
            }
        }
    }

    /** Reads the signed-in user's DM contacts from TikTok's SQLite contacts database. */
    public static List<ContactItem> loadContacts(Context context) {
        if (context == null) return Collections.emptyList();
        String selfUid = SignedInUser.id();
        if (selfUid == null || selfUid.isEmpty()) return Collections.emptyList();
        File file = context.getDatabasePath("db_im_contact-" + selfUid);
        if (!file.isFile()) return Collections.emptyList();
        SQLiteDatabase database = null;
        List<ContactItem> results = new ArrayList<>();
        try {
            database = ImContacts.openReadOnly(file);
            Set<String> columns = tableColumns(database, "IM_USER_BASE_INFO");
            if (!columns.contains("UID")) return Collections.emptyList();
            String nickExpr = columns.contains("NICK_NAME") ? "NICK_NAME" : "''";
            String handleExpr = columns.contains("UNIQUE_ID") ? "UNIQUE_ID" : "''";
            String avatarColumn = columns.contains("AVATAR_MEDIUM") ? "AVATAR_MEDIUM"
                    : columns.contains("AVATAR_THUMB") ? "AVATAR_THUMB"
                    : columns.contains("AVATAR_LARGE") ? "AVATAR_LARGE" : null;
            String avatarExpr = avatarColumn != null ? avatarColumn : "''";
            String query = "SELECT UID, " + nickExpr + ", " + handleExpr + ", " + avatarExpr
                    + " FROM IM_USER_BASE_INFO";
            Set<String> seenUids = new HashSet<>();
            try (Cursor cursor = database.rawQuery(query, null)) {
                while (cursor.moveToNext()) {
                    String uid = cursor.getString(0);
                    if (uid == null || uid.isEmpty() || uid.equals(selfUid) || !seenUids.add(uid)) {
                        continue;
                    }
                    String nick = cursor.getString(1);
                    String handle = cursor.getString(2);
                    String rawAvatar = cursor.getString(3);
                    if ((nick == null || nick.trim().isEmpty())
                            && (handle == null || handle.trim().isEmpty())) {
                        continue;
                    }
                    results.add(new ContactItem(uid, nick, handle, parseAvatarUrls(rawAvatar)));
                }
            }
            Collator collator = Collator.getInstance();
            Collections.sort(results, (a, b) -> collator.compare(a.displayName(), b.displayName()));
        } catch (RuntimeException unreadable) {
            Logger.printInfo(() -> "Streak story: could not read IM contacts", unreadable);
        } finally {
            if (database != null) database.close();
        }
        return results;
    }

    private static Set<String> tableColumns(SQLiteDatabase database, String table) {
        Set<String> columns = new HashSet<>();
        try (Cursor cursor = database.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            int nameIndex = cursor.getColumnIndex("name");
            while (cursor.moveToNext()) {
                String name = nameIndex >= 0 ? cursor.getString(nameIndex) : cursor.getString(1);
                if (name != null) columns.add(name.toUpperCase(Locale.ROOT));
            }
        } catch (RuntimeException ignored) {
            // Fall back to empty set if schema probe fails.
        }
        return columns;
    }

    static List<String> parseAvatarUrls(@Nullable String raw) {
        if (raw == null) return Collections.emptyList();
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return Collections.emptyList();
        List<String> urls = new ArrayList<>();
        try {
            if (trimmed.startsWith("{")) {
                JSONObject json = new JSONObject(trimmed);
                JSONArray list = json.optJSONArray("url_list");
                if (list == null) list = json.optJSONArray("UrlList");
                if (list != null) {
                    for (int i = 0; i < list.length(); i++) {
                        String entry = list.optString(i, "").trim();
                        if (!entry.isEmpty()) urls.add(entry);
                    }
                }
            } else if (trimmed.startsWith("[")) {
                JSONArray list = new JSONArray(trimmed);
                for (int i = 0; i < list.length(); i++) {
                    String entry = list.optString(i, "").trim();
                    if (!entry.isEmpty()) urls.add(entry);
                }
            } else if (trimmed.contains("://")) {
                urls.add(trimmed);
            }
        } catch (Exception ignored) {
            // Unparseable avatar field: leave empty so monogram or picker handles it.
        }
        return urls;
    }

    /**
     * Resolves a user's avatar from TikTok's on-device caches (Fresco disk cache or local edits)
     * without opening any network connection.
     */
    @Nullable
    public static Bitmap loadCachedAvatar(Context context, @Nullable List<String> urls, int targetSizePx) {
        if (context == null || urls == null || urls.isEmpty()) return null;
        for (String url : urls) {
            if (url == null || url.isEmpty()) continue;
            File cached = findFrescoCachedFile(url);
            if (cached != null && cached.isFile()) {
                Bitmap decoded = decodeScaledBitmap(cached, targetSizePx);
                if (decoded != null) return decoded;
            }
        }
        return null;
    }

    /** Decodes a user-selected photo URI safely to a bounded square-friendly Bitmap. */
    @Nullable
    public static Bitmap decodeUriBitmap(Context context, @Nullable Uri uri, int maxSidePx) {
        if (context == null || uri == null) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream first = context.getContentResolver().openInputStream(uri)) {
                if (first == null) return null;
                BitmapFactory.decodeStream(first, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSidePx);
            try (InputStream second = context.getContentResolver().openInputStream(uri)) {
                if (second == null) return null;
                return BitmapFactory.decodeStream(second, null, opts);
            }
        } catch (Throwable error) {
            Logger.printException(() -> "Streak story: could not decode picked image", error);
            return null;
        }
    }

    @Nullable
    private static File findFrescoCachedFile(String url) {
        try {
            Class<?> factoryClass = Class.forName("com.facebook.imagepipeline.core.ImagePipelineFactory");
            Object factory = factoryClass.getMethod("getInstance").invoke(null);
            if (factory == null) return null;
            Object diskCache = invokeAny(factory, "getMainFileCache", "getSmallImageFileCache");
            if (diskCache == null) return null;
            Class<?> keyClass = Class.forName("com.facebook.cache.common.SimpleCacheKey");
            Constructor<?> keyCtor = keyClass.getConstructor(String.class);
            Object cacheKey = keyCtor.newInstance(url);
            Class<?> cacheKeyInterface = Class.forName("com.facebook.cache.common.CacheKey");
            Method getResource = diskCache.getClass().getMethod("getResource", cacheKeyInterface);
            Object resource = getResource.invoke(diskCache, cacheKey);
            if (resource == null) return null;
            Object file = resource.getClass().getMethod("getFile").invoke(resource);
            return file instanceof File ? (File) file : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Object invokeAny(Object target, String... names) {
        for (String name : names) {
            try {
                Method method = target.getClass().getMethod(name);
                Object value = method.invoke(target);
                if (value != null) return value;
            } catch (Throwable ignored) {
                // Try next method name.
            }
        }
        return null;
    }

    /**
     * Collects Streak / Pet visuals from TikTok's on-device Gecko cache, APK assets, APK resources,
     * followed by built-in TikTok-styled milestone tiers.
     */
    public static List<StreakVisual> discoverVisuals(Context context) {
        List<StreakVisual> found = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();

        if (context != null) {
            scanGeckoDirectories(context, found, seenIds);
            scanApkAssets(context, found, seenIds);
            scanApkResources(context, found, seenIds);
        }
        appendBuiltinTiers(found, seenIds);
        return found;
    }

    private static void scanGeckoDirectories(Context context, List<StreakVisual> out, Set<String> seenIds) {
        File filesDir = context.getFilesDir();
        if (filesDir == null || !filesDir.isDirectory()) return;
        List<File> roots = new ArrayList<>();
        File offlineX = new File(filesDir, "offlineX");
        if (offlineX.isDirectory()) roots.add(offlineX);
        File[] children = filesDir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (!child.isDirectory()) continue;
                String lower = child.getName().toLowerCase(Locale.ROOT);
                if (lower.contains("gecko") || lower.contains("streak") || lower.contains("im")) {
                    if (!roots.contains(child)) roots.add(child);
                }
            }
        }
        int[] visited = {0};
        for (File root : roots) {
            walkStreakFiles(root, false, 0, visited, out, seenIds);
            if (out.size() >= MAX_DISCOVERED_VISUALS || visited[0] >= MAX_SCAN_ENTRIES) break;
        }
    }

    private static void walkStreakFiles(File dir, boolean underStreakDir, int depth, int[] visited,
            List<StreakVisual> out, Set<String> seenIds) {
        if (depth > MAX_SCAN_DEPTH || visited[0] >= MAX_SCAN_ENTRIES || out.size() >= MAX_DISCOVERED_VISUALS) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (visited[0]++ >= MAX_SCAN_ENTRIES || out.size() >= MAX_DISCOVERED_VISUALS) return;
            String lower = file.getName().toLowerCase(Locale.ROOT);
            boolean matchesKeyword = underStreakDir || containsStreakKeyword(lower);
            if (file.isDirectory()) {
                walkStreakFiles(file, matchesKeyword, depth + 1, visited, out, seenIds);
                continue;
            }
            if (!matchesKeyword || !isSupportedImageFile(lower)) continue;
            if (file.length() <= 0 || file.length() > MAX_ASSET_BYTES) continue;
            byte[] bytes = readFileBytes(file);
            if (bytes == null) continue;
            Bitmap preview = decodePreview(bytes, 360);
            if (preview == null) continue;
            String id = "gecko:" + file.getAbsolutePath();
            if (!seenIds.add(id)) continue;
            out.add(new StreakVisual(
                    id,
                    cleanLabel(file.getName()),
                    SourceKind.GECKO_CACHE,
                    preview,
                    bytes,
                    mimeFor(lower, bytes),
                    Color.rgb(255, 118, 28),
                    Color.rgb(254, 44, 85)
            ));
        }
    }

    private static void scanApkAssets(Context context, List<StreakVisual> out, Set<String> seenIds) {
        AssetManager assets = context.getAssets();
        if (assets == null) return;
        int[] visited = {0};
        scanAssetDir(assets, "", false, 0, visited, out, seenIds);
    }

    private static void scanAssetDir(AssetManager assets, String path, boolean underStreakDir,
            int depth, int[] visited, List<StreakVisual> out, Set<String> seenIds) {
        if (depth > 3 || visited[0] >= 250 || out.size() >= MAX_DISCOVERED_VISUALS) return;
        String[] entries;
        try {
            entries = assets.list(path);
        } catch (IOException ignored) {
            return;
        }
        if (entries == null) return;
        for (String name : entries) {
            if (visited[0]++ >= 250 || out.size() >= MAX_DISCOVERED_VISUALS) return;
            String lower = name.toLowerCase(Locale.ROOT);
            String full = path.isEmpty() ? name : path + "/" + name;
            boolean relevant = underStreakDir || containsStreakKeyword(lower)
                    || (depth == 0 && (lower.contains("im") || lower.contains("story")));
            if (!name.contains(".")) {
                if (relevant) {
                    scanAssetDir(assets, full, underStreakDir || containsStreakKeyword(lower),
                            depth + 1, visited, out, seenIds);
                }
                continue;
            }
            if (!(underStreakDir || containsStreakKeyword(lower)) || !isSupportedImageFile(lower)) {
                continue;
            }
            try (InputStream stream = assets.open(full)) {
                byte[] bytes = readLimited(stream, MAX_ASSET_BYTES);
                if (bytes == null) continue;
                Bitmap preview = decodePreview(bytes, 360);
                if (preview == null) continue;
                String id = "asset:" + full;
                if (!seenIds.add(id)) continue;
                out.add(new StreakVisual(
                        id,
                        cleanLabel(name),
                        SourceKind.APK_ASSET,
                        preview,
                        bytes,
                        mimeFor(lower, bytes),
                        Color.rgb(255, 118, 28),
                        Color.rgb(254, 44, 85)
                ));
            } catch (Throwable ignored) {
                // Skip unreadable asset.
            }
        }
    }

    private static void scanApkResources(Context context, List<StreakVisual> out, Set<String> seenIds) {
        Resources resources = context.getResources();
        String pkg = context.getPackageName();
        if (resources == null || pkg == null) return;
        scanRClass(context, resources, pkg + ".R$raw", true, out, seenIds);
        scanRClass(context, resources, pkg + ".R$drawable", false, out, seenIds);
    }

    private static void scanRClass(Context context, Resources resources, String className,
            boolean isRaw, List<StreakVisual> out, Set<String> seenIds) {
        if (out.size() >= MAX_DISCOVERED_VISUALS) return;
        try {
            Class<?> rClass = Class.forName(className, false, context.getClassLoader());
            for (Field field : rClass.getFields()) {
                if (out.size() >= MAX_DISCOVERED_VISUALS) break;
                String name = field.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                if (!isStreakResourceName(lower)) continue;
                int resId = field.getInt(null);
                if (resId == 0) continue;
                if (isRaw) {
                    try (InputStream stream = resources.openRawResource(resId)) {
                        byte[] bytes = readLimited(stream, MAX_ASSET_BYTES);
                        if (bytes == null) continue;
                        Bitmap preview = decodePreview(bytes, 360);
                        if (preview == null) continue;
                        String id = "raw:" + name;
                        if (!seenIds.add(id)) continue;
                        out.add(new StreakVisual(
                                id,
                                cleanLabel(name),
                                SourceKind.APK_RESOURCE,
                                preview,
                                bytes,
                                mimeFor(lower, bytes),
                                Color.rgb(255, 118, 28),
                                Color.rgb(254, 44, 85)
                        ));
                    } catch (Throwable ignored) {
                        // Non-image raw resource (e.g. Lottie JSON or audio); skip cleanly.
                    }
                } else {
                    try {
                        Drawable drawable = resources.getDrawable(resId, context.getTheme());
                        if (drawable == null) continue;
                        Bitmap preview = drawableToBitmap(drawable, 256);
                        if (preview == null) continue;
                        String id = "drawable:" + name;
                        if (!seenIds.add(id)) continue;
                        out.add(new StreakVisual(
                                id,
                                cleanLabel(name),
                                SourceKind.APK_RESOURCE,
                                preview,
                                null,
                                "image/png",
                                Color.rgb(255, 118, 28),
                                Color.rgb(254, 44, 85)
                        ));
                    } catch (Throwable ignored) {
                        // Skip drawables that cannot render standalone.
                    }
                }
            }
        } catch (Throwable ignored) {
            // No matching R class in unit tests or split bundles.
        }
    }

    private static void appendBuiltinTiers(List<StreakVisual> out, Set<String> seenIds) {
        addTier(out, seenIds, "tier:spark", "First spark",
                Color.rgb(255, 146, 43), Color.rgb(254, 44, 85));
        addTier(out, seenIds, "tier:gold", "Golden flame",
                Color.rgb(255, 214, 70), Color.rgb(255, 107, 0));
        addTier(out, seenIds, "tier:cosmic", "Cosmic streak",
                Color.rgb(179, 102, 255), Color.rgb(254, 44, 85));
        addTier(out, seenIds, "tier:diamond", "Diamond streak",
                Color.rgb(37, 244, 238), Color.rgb(254, 44, 85));
        addTier(out, seenIds, "tier:neon", "TikTok neon",
                Color.rgb(37, 244, 238), Color.rgb(255, 22, 84));
    }

    private static void addTier(List<StreakVisual> out, Set<String> seenIds, String id,
            String label, int primary, int secondary) {
        if (!seenIds.add(id)) return;
        out.add(new StreakVisual(id, label, SourceKind.BUILTIN_TIER, null, null, null, primary, secondary));
    }

    /** Picks the most appropriate default visual for the chosen day count. */
    public static int defaultVisualIndex(List<StreakVisual> visuals, int days) {
        for (int i = 0; i < visuals.size(); i++) {
            if (visuals.get(i).sourceKind != SourceKind.BUILTIN_TIER) return i;
        }
        String wantedId = days >= 365 ? "tier:neon"
                : days >= 100 ? "tier:diamond"
                : days >= 30 ? "tier:cosmic"
                : days >= 10 ? "tier:gold"
                : "tier:spark";
        for (int i = 0; i < visuals.size(); i++) {
            if (wantedId.equals(visuals.get(i).id)) return i;
        }
        return 0;
    }

    private static boolean containsStreakKeyword(String name) {
        for (String keyword : STREAK_KEYWORDS) {
            if (name.contains(keyword)) return true;
        }
        return false;
    }

    private static boolean isStreakResourceName(String name) {
        return name.contains("streak") || name.contains("im_spark")
                || name.contains("streak_pet") || name.contains("flame");
    }

    private static boolean isSupportedImageFile(String lower) {
        return lower.endsWith(".gif") || lower.endsWith(".webp")
                || lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg");
    }

    private static String cleanLabel(String rawName) {
        int dot = rawName.lastIndexOf('.');
        String stem = dot > 0 ? rawName.substring(0, dot) : rawName;
        return stem.replace('_', ' ').replace('-', ' ').trim();
    }

    private static String mimeFor(String name, byte[] bytes) {
        if (isGif(bytes) || name.endsWith(".gif")) return "image/gif";
        if (isWebp(bytes) || name.endsWith(".webp")) return "image/webp";
        return "image/png";
    }

    static boolean isGif(byte[] data) {
        return data.length >= 6 && data[0] == 'G' && data[1] == 'I' && data[2] == 'F';
    }

    static boolean isWebp(byte[] data) {
        return data.length >= 12 && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P';
    }

    static boolean isAnimatedWebp(byte[] data) {
        if (!isWebp(data)) return false;
        // VP8X chunk carries animation flag at byte 20 (bit 1).
        return data.length >= 21 && data[12] == 'V' && data[13] == 'P' && data[14] == '8'
                && data[15] == 'X' && (data[20] & 0x02) != 0;
    }

    @Nullable
    static Bitmap decodePreview(byte[] bytes, int maxSide) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSide);
            Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (decoded != null) return decoded;
        }
        if (isGif(bytes)) {
            Movie movie = Movie.decodeByteArray(bytes, 0, bytes.length);
            if (movie != null && movie.width() > 0 && movie.height() > 0) {
                Bitmap bitmap = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                movie.setTime(0);
                movie.draw(canvas, 0, 0);
                return bitmap;
            }
        }
        return null;
    }

    @Nullable
    private static Bitmap drawableToBitmap(Drawable drawable, int targetSize) {
        if (drawable instanceof BitmapDrawable) {
            Bitmap bmp = ((BitmapDrawable) drawable).getBitmap();
            if (bmp != null && bmp.getWidth() >= 24 && bmp.getHeight() >= 24) return bmp;
        }
        int w = drawable.getIntrinsicWidth();
        int h = drawable.getIntrinsicHeight();
        if (w < 24 || h < 24) return null;
        int outW = Math.min(targetSize, w);
        int outH = Math.min(targetSize, h);
        Bitmap bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        drawable.setBounds(0, 0, outW, outH);
        drawable.draw(canvas);
        return bitmap;
    }

    @Nullable
    private static Bitmap decodeScaledBitmap(File file, int maxSide) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSide);
        return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
    }

    private static int computeSampleSize(int width, int height, int maxSide) {
        int sample = 1;
        while ((width / sample) > maxSide * 2 || (height / sample) > maxSide * 2) {
            sample *= 2;
        }
        return sample;
    }

    @Nullable
    private static byte[] readFileBytes(File file) {
        try (InputStream stream = new FileInputStream(file)) {
            return readLimited(stream, MAX_ASSET_BYTES);
        } catch (IOException ignored) {
            return null;
        }
    }

    @Nullable
    private static byte[] readLimited(InputStream stream, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = stream.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) return null;
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
