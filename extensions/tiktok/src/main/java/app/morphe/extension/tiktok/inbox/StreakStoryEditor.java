/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/picadorso2/HushFeed
 */
package app.morphe.extension.tiktok.inbox;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Fragment;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.tiktok.SignedInUser;
import app.morphe.extension.tiktok.comment.StickerCreator;
import app.morphe.extension.tiktok.inbox.StreakStoryAssets.ContactItem;
import app.morphe.extension.tiktok.inbox.StreakStoryAssets.SourceKind;
import app.morphe.extension.tiktok.inbox.StreakStoryAssets.StreakVisual;
import app.morphe.extension.tiktok.inbox.StreakStoryRenderer.AnimatedHero;
import app.morphe.extension.tiktok.inbox.StreakStoryRenderer.SavedMedia;
import app.morphe.extension.tiktok.inbox.StreakStoryRenderer.StoryConfig;
import app.morphe.extension.tiktok.settings.L10n;
import app.morphe.extension.tiktok.settings.preference.SettingsUi;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Interactive on-device Streak Story studio opened from Hushfeed Inbox settings.
 * Lets the user pick a TikTok DM contact (or type any person), customize streak days and
 * message count, choose TikTok's cached Streak GIFs/visuals or built-in flame tiers,
 * preview the 9:16 story live, save as PNG or animated MP4, or share straight to TikTok Story.
 */
public final class StreakStoryEditor {
    private static final String PICKER_TAG = "hushfeed_streak_story_picker";
    private static final int PREVIEW_W = 360;
    private static final int PREVIEW_H = 640;

    private static WeakReference<Session> activeSession = new WeakReference<>(null);

    private StreakStoryEditor() {}

    private enum PickTarget {
        SELF_AVATAR,
        FRIEND_AVATAR,
        CUSTOM_VISUAL
    }

    private static final class Session {
        final Context context;
        final StoryConfig config = new StoryConfig();
        final List<ContactItem> contacts = new ArrayList<>();
        final List<StreakVisual> visuals = new ArrayList<>();
        final Handler handler = new Handler(Looper.getMainLooper());
        ImageView previewView;
        TextView assetStatusView;
        LinearLayout visualStrip;
        LinearLayout themeStrip;
        EditText friendNameInput;
        EditText friendHandleInput;
        EditText daysInput;
        EditText messagesInput;
        EditText noteInput;
        AnimatedHero cachedHero;
        StreakVisual cachedHeroFor;
        Bitmap previewBuffer;
        boolean busy;
        boolean closed;
        long startTimeMs = System.currentTimeMillis();

        Session(Context context) {
            this.context = context;
            String selfNick = SignedInUser.nickname();
            String selfHandle = SignedInUser.handle();
            config.selfName = selfNick != null && !selfNick.isEmpty()
                    ? selfNick : L10n.t(context, "You");
            config.selfHandle = selfHandle != null ? selfHandle : "";
            config.friendName = L10n.t(context, "Friend");
            config.streakDays = 100;
            config.messageCount = 1240;
        }

        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (closed) return;
                renderPreviewFrame();
                handler.postDelayed(this, 80L);
            }
        };

        void renderPreviewFrame() {
            if (closed || previewView == null) return;
            if (cachedHero == null || cachedHeroFor != config.visual) {
                cachedHero = AnimatedHero.from(config.visual);
                cachedHeroFor = config.visual;
            }
            if (previewBuffer == null || previewBuffer.isRecycled()) {
                previewBuffer = Bitmap.createBitmap(PREVIEW_W, PREVIEW_H, Bitmap.Config.ARGB_8888);
            }
            long elapsed = System.currentTimeMillis() - startTimeMs;
            float phase = (elapsed % 4000L) / 4000f;
            Canvas canvas = new Canvas(previewBuffer);
            StreakStoryRenderer.drawFrame(context, canvas, config, cachedHero,
                    PREVIEW_W, PREVIEW_H, phase, elapsed);
            previewView.setImageBitmap(previewBuffer);
            previewView.invalidate();
        }
    }

    /** Opens the Streak Story creator dialog from an Activity or Settings context. */
    public static void open(Context context) {
        if (context == null) return;
        Activity activity = activityOf(context);
        if (activity == null) activity = Utils.getVisibleActivity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            Utils.showToastShort(L10n.t(context, "Couldn't open Streak Story. Try again now."));
            return;
        }
        showDialog(activity);
    }

    private static void showDialog(Activity activity) {
        Session session = new Session(activity);
        activeSession = new WeakReference<>(session);

        int pad = SettingsUi.dp(activity, 14);
        int gap = SettingsUi.dp(activity, 8);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, SettingsUi.dp(activity, 8), pad, pad);
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        // 1. Live 9:16 preview card
        LinearLayout previewBox = new LinearLayout(activity);
        previewBox.setOrientation(LinearLayout.VERTICAL);
        previewBox.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(previewBox, new LinearLayout.LayoutParams(-1, -2));

        session.previewView = new ImageView(activity);
        session.previewView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int previewWidth = SettingsUi.dp(activity, 180);
        int previewHeight = SettingsUi.dp(activity, 320);
        GradientDrawable frameBg = new GradientDrawable();
        frameBg.setColor(Color.BLACK);
        frameBg.setCornerRadius(SettingsUi.dp(activity, 16));
        frameBg.setStroke(SettingsUi.dp(activity, 1), SettingsUi.border());
        session.previewView.setBackground(frameBg);
        session.previewView.setPadding(SettingsUi.dp(activity, 2), SettingsUi.dp(activity, 2),
                SettingsUi.dp(activity, 2), SettingsUi.dp(activity, 2));
        session.previewView.setOnClickListener(v -> showFullScreenPreview(activity, session));
        previewBox.addView(session.previewView, new LinearLayout.LayoutParams(previewWidth, previewHeight));

        TextView tapHint = new TextView(activity);
        tapHint.setText(L10n.t(activity, "Tap preview for full screen"));
        tapHint.setTextColor(SettingsUi.textSecondary());
        tapHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tapHint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2);
        hintLp.topMargin = SettingsUi.dp(activity, 4);
        hintLp.bottomMargin = SettingsUi.dp(activity, 10);
        previewBox.addView(tapHint, hintLp);

        // 2. People section + DM contact picker
        addSectionTitle(activity, root, L10n.t(activity, "People"));

        Button pickContactBtn = new Button(activity);
        pickContactBtn.setText(L10n.t(activity, "Pick from TikTok contacts"));
        SettingsUi.styleActionButton(pickContactBtn, false);
        pickContactBtn.setOnClickListener(v -> openContactPicker(activity, session));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(-1, -2);
        btnLp.bottomMargin = gap;
        root.addView(pickContactBtn, btnLp);

        // Friend Name & Handle
        session.friendNameInput = addLabeledInput(activity, root,
                L10n.t(activity, "Friend name"), session.config.friendName, false);
        session.friendHandleInput = addLabeledInput(activity, root,
                L10n.t(activity, "Friend @username"), session.config.friendHandle, false);

        // Own Name & Handle
        EditText selfNameInput = addLabeledInput(activity, root,
                L10n.t(activity, "Your name"), session.config.selfName, false);
        EditText selfHandleInput = addLabeledInput(activity, root,
                L10n.t(activity, "Your @username"), session.config.selfHandle, false);

        // Photo picker row for both avatars
        LinearLayout photoRow = new LinearLayout(activity);
        photoRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.topMargin = SettingsUi.dp(activity, 4);
        rowLp.bottomMargin = SettingsUi.dp(activity, 10);
        root.addView(photoRow, rowLp);

        Button selfPhotoBtn = new Button(activity);
        selfPhotoBtn.setText(L10n.t(activity, "Your photo"));
        SettingsUi.styleActionButton(selfPhotoBtn, false);
        selfPhotoBtn.setOnClickListener(v -> startMediaPick(activity, PickTarget.SELF_AVATAR));
        LinearLayout.LayoutParams halfLp = new LinearLayout.LayoutParams(0, -2, 1f);
        halfLp.rightMargin = SettingsUi.dp(activity, 4);
        photoRow.addView(selfPhotoBtn, halfLp);

        Button friendPhotoBtn = new Button(activity);
        friendPhotoBtn.setText(L10n.t(activity, "Friend photo"));
        SettingsUi.styleActionButton(friendPhotoBtn, false);
        friendPhotoBtn.setOnClickListener(v -> startMediaPick(activity, PickTarget.FRIEND_AVATAR));
        LinearLayout.LayoutParams halfRightLp = new LinearLayout.LayoutParams(0, -2, 1f);
        halfRightLp.leftMargin = SettingsUi.dp(activity, 4);
        photoRow.addView(friendPhotoBtn, halfRightLp);

        // 3. Streak Counts & Milestone Presets
        addSectionTitle(activity, root, L10n.t(activity, "Streak details"));

        LinearLayout countsRow = new LinearLayout(activity);
        countsRow.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(countsRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout leftCol = new LinearLayout(activity);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLeftLp = new LinearLayout.LayoutParams(0, -2, 1f);
        colLeftLp.rightMargin = SettingsUi.dp(activity, 4);
        countsRow.addView(leftCol, colLeftLp);
        session.daysInput = addLabeledInput(activity, leftCol,
                L10n.t(activity, "Streak days"), String.valueOf(session.config.streakDays), true);

        LinearLayout rightCol = new LinearLayout(activity);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colRightLp = new LinearLayout.LayoutParams(0, -2, 1f);
        colRightLp.leftMargin = SettingsUi.dp(activity, 4);
        countsRow.addView(rightCol, colRightLp);
        session.messagesInput = addLabeledInput(activity, rightCol,
                L10n.t(activity, "Messages"), String.valueOf(session.config.messageCount), true);

        // Milestone preset chips (7, 30, 100, 365)
        HorizontalScrollView presetScroll = new HorizontalScrollView(activity);
        presetScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout presetRow = new LinearLayout(activity);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetScroll.addView(presetRow, new ViewGroup.LayoutParams(-2, -2));
        LinearLayout.LayoutParams presetLp = new LinearLayout.LayoutParams(-1, -2);
        presetLp.bottomMargin = gap;
        root.addView(presetScroll, presetLp);
        for (int preset : new int[]{7, 30, 100, 365}) {
            Button chip = new Button(activity);
            chip.setText(L10n.f(activity, "%1$s days", String.valueOf(preset)));
            SettingsUi.styleActionButton(chip, false);
            chip.setOnClickListener(v -> {
                session.daysInput.setText(String.valueOf(preset));
                session.messagesInput.setText(String.valueOf(preset * 12));
            });
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(-2, -2);
            chipLp.rightMargin = SettingsUi.dp(activity, 6);
            presetRow.addView(chip, chipLp);
        }

        session.noteInput = addLabeledInput(activity, root,
                L10n.t(activity, "Status note"), "", false);

        // 4. TikTok Streak Visual / GIF Selector
        addSectionTitle(activity, root, L10n.t(activity, "TikTok streak visual & GIF"));
        session.assetStatusView = new TextView(activity);
        session.assetStatusView.setText(L10n.t(activity, "Scanning TikTok visuals…"));
        session.assetStatusView.setTextColor(SettingsUi.textSecondary());
        session.assetStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(-1, -2);
        statusLp.bottomMargin = SettingsUi.dp(activity, 6);
        root.addView(session.assetStatusView, statusLp);

        HorizontalScrollView visualScroll = new HorizontalScrollView(activity);
        visualScroll.setHorizontalScrollBarEnabled(false);
        session.visualStrip = new LinearLayout(activity);
        session.visualStrip.setOrientation(LinearLayout.HORIZONTAL);
        visualScroll.addView(session.visualStrip, new ViewGroup.LayoutParams(-2, -2));
        LinearLayout.LayoutParams visLp = new LinearLayout.LayoutParams(-1, -2);
        visLp.bottomMargin = gap;
        root.addView(visualScroll, visLp);

        Button customGifBtn = new Button(activity);
        customGifBtn.setText(L10n.t(activity, "Pick GIF or image"));
        SettingsUi.styleActionButton(customGifBtn, false);
        customGifBtn.setOnClickListener(v -> startMediaPick(activity, PickTarget.CUSTOM_VISUAL));
        LinearLayout.LayoutParams customGifLp = new LinearLayout.LayoutParams(-1, -2);
        customGifLp.bottomMargin = gap;
        root.addView(customGifBtn, customGifLp);

        // 5. Theme selector
        addSectionTitle(activity, root, L10n.t(activity, "Theme"));
        HorizontalScrollView themeScroll = new HorizontalScrollView(activity);
        themeScroll.setHorizontalScrollBarEnabled(false);
        session.themeStrip = new LinearLayout(activity);
        session.themeStrip.setOrientation(LinearLayout.HORIZONTAL);
        themeScroll.addView(session.themeStrip, new ViewGroup.LayoutParams(-2, -2));
        LinearLayout.LayoutParams themeLp = new LinearLayout.LayoutParams(-1, -2);
        themeLp.bottomMargin = gap;
        root.addView(themeScroll, themeLp);
        rebuildThemeStrip(activity, session);

        // 6. Export & Share buttons inside sheet
        LinearLayout exportRow = new LinearLayout(activity);
        exportRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams expLp = new LinearLayout.LayoutParams(-1, -2);
        expLp.topMargin = SettingsUi.dp(activity, 6);
        root.addView(exportRow, expLp);

        Button savePngBtn = new Button(activity);
        savePngBtn.setText(L10n.t(activity, "Save PNG"));
        SettingsUi.styleActionButton(savePngBtn, false);
        savePngBtn.setOnClickListener(v -> exportStory(activity, session, false, false));
        LinearLayout.LayoutParams pngLp = new LinearLayout.LayoutParams(0, -2, 1f);
        pngLp.rightMargin = SettingsUi.dp(activity, 4);
        exportRow.addView(savePngBtn, pngLp);

        Button saveMp4Btn = new Button(activity);
        saveMp4Btn.setText(L10n.t(activity, "Save MP4"));
        SettingsUi.styleActionButton(saveMp4Btn, false);
        saveMp4Btn.setOnClickListener(v -> exportStory(activity, session, true, false));
        LinearLayout.LayoutParams mp4Lp = new LinearLayout.LayoutParams(0, -2, 1f);
        mp4Lp.leftMargin = SettingsUi.dp(activity, 4);
        exportRow.addView(saveMp4Btn, mp4Lp);

        // Bind text watchers to update config live
        bindWatcher(session.friendNameInput, text -> session.config.friendName = text);
        bindWatcher(session.friendHandleInput, text -> session.config.friendHandle = text);
        bindWatcher(selfNameInput, text -> session.config.selfName = text);
        bindWatcher(selfHandleInput, text -> session.config.selfHandle = text);
        bindWatcher(session.noteInput, text -> session.config.subtitle = text);
        bindWatcher(session.daysInput, text -> session.config.streakDays = parseIntOr(text, 1));
        bindWatcher(session.messagesInput, text -> session.config.messageCount = parseIntOr(text, 1));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(L10n.t(activity, "Create Streak Story"))
                .setView(scroll)
                .setPositiveButton(L10n.t(activity, "Share to TikTok Story"), null)
                .setNegativeButton(L10n.t(activity, "Close"), (d, w) -> d.dismiss());

        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> {
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positive != null) {
                positive.setOnClickListener(v -> {
                    boolean animated = session.config.visual != null && session.config.visual.isAnimated();
                    exportStory(activity, session, animated, true);
                });
            }
        });
        dialog.setOnDismissListener(d -> {
            session.closed = true;
            session.handler.removeCallbacks(session.tick);
            if (session.previewBuffer != null && !session.previewBuffer.isRecycled()) {
                session.previewBuffer.recycle();
                session.previewBuffer = null;
            }
        });
        dialog.show();
        SettingsUi.styleDialog(dialog);

        // Seed immediate built-in tiers first, then scan TikTok contacts/cache/APK asynchronously.
        session.visuals.addAll(StreakStoryAssets.discoverVisuals(null));
        int initialTier = StreakStoryAssets.defaultVisualIndex(session.visuals, session.config.streakDays);
        if (!session.visuals.isEmpty()) session.config.visual = session.visuals.get(initialTier);
        rebuildVisualStrip(activity, session);
        session.handler.post(session.tick);

        loadDeviceAssetsAsync(activity, session);
    }

    private static void loadDeviceAssetsAsync(Activity activity, Session session) {
        Context app = activity.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            List<ContactItem> loadedContacts = StreakStoryAssets.loadContacts(app);
            List<StreakVisual> discovered = StreakStoryAssets.discoverVisuals(app);
            Bitmap selfBmp = StreakStoryAssets.loadCachedAvatar(app, SignedInUser.avatarUrls(), 256);
            Bitmap firstFriendBmp = null;
            ContactItem firstContact = loadedContacts.isEmpty() ? null : loadedContacts.get(0);
            if (firstContact != null) {
                firstFriendBmp = StreakStoryAssets.loadCachedAvatar(app, firstContact.avatarUrls, 256);
            }
            Bitmap finalFriendBmp = firstFriendBmp;
            Utils.runOnMainThread(() -> {
                if (session.closed) return;
                session.contacts.clear();
                session.contacts.addAll(loadedContacts);
                if (selfBmp != null && session.config.selfAvatar == null) {
                    session.config.selfAvatar = selfBmp;
                }
                if (firstContact != null && session.friendHandleInput.getText().toString().trim().isEmpty()) {
                    session.friendNameInput.setText(firstContact.displayName());
                    session.friendHandleInput.setText(firstContact.handle);
                    if (finalFriendBmp != null) session.config.friendAvatar = finalFriendBmp;
                }
                session.visuals.clear();
                session.visuals.addAll(discovered);
                int preferred = StreakStoryAssets.defaultVisualIndex(session.visuals, session.config.streakDays);
                if (!session.visuals.isEmpty()) session.config.visual = session.visuals.get(preferred);
                int tikTokCount = 0;
                for (StreakVisual v : discovered) {
                    if (v.sourceKind != SourceKind.BUILTIN_TIER) tikTokCount++;
                }
                session.assetStatusView.setText(tikTokCount > 0
                        ? L10n.f(activity, "Found %1$s TikTok streak assets", String.valueOf(tikTokCount))
                        : L10n.t(activity, "Using built-in TikTok flame tiers"));
                rebuildVisualStrip(activity, session);
            });
        });
    }

    private static void openContactPicker(Activity activity, Session session) {
        if (session.contacts.isEmpty()) {
            Utils.showToastShort(L10n.t(activity, "No TikTok DM contacts found"));
            return;
        }
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = SettingsUi.dp(activity, 12);
        container.setPadding(pad, SettingsUi.dp(activity, 8), pad, pad);

        EditText search = new EditText(activity);
        search.setHint(L10n.t(activity, "Search contacts"));
        SettingsUi.styleEditText(search);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, -2);
        searchLp.bottomMargin = SettingsUi.dp(activity, 8);
        container.addView(search, searchLp);

        List<ContactItem> filtered = new ArrayList<>(session.contacts);
        List<String> labels = new ArrayList<>();
        for (ContactItem c : filtered) labels.add(c.listLabel());

        ArrayAdapter<String> adapter = new ArrayAdapter<String>(activity,
                android.R.layout.simple_list_item_1, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View row = super.getView(position, convertView, parent);
                if (row instanceof TextView) {
                    ((TextView) row).setTextColor(SettingsUi.textPrimary());
                }
                return row;
            }
        };
        ListView list = new ListView(activity);
        list.setAdapter(adapter);
        container.addView(list, new LinearLayout.LayoutParams(-1, SettingsUi.dp(activity, 320)));

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString().trim().toLowerCase(Locale.ROOT);
                filtered.clear();
                labels.clear();
                for (ContactItem c : session.contacts) {
                    if (q.isEmpty() || c.listLabel().toLowerCase(Locale.ROOT).contains(q)) {
                        filtered.add(c);
                        labels.add(c.listLabel());
                    }
                }
                adapter.notifyDataSetChanged();
            }
        });

        AlertDialog picker = new AlertDialog.Builder(activity)
                .setTitle(L10n.t(activity, "Pick from TikTok contacts"))
                .setView(container)
                .setNegativeButton(L10n.t(activity, "Cancel"), null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= filtered.size()) return;
            ContactItem picked = filtered.get(position);
            session.friendNameInput.setText(picked.displayName());
            session.friendHandleInput.setText(picked.handle);
            session.config.friendAvatar = null;
            Context app = activity.getApplicationContext();
            Utils.runOnBackgroundThread(() -> {
                Bitmap bmp = StreakStoryAssets.loadCachedAvatar(app, picked.avatarUrls, 256);
                if (bmp != null) {
                    Utils.runOnMainThread(() -> {
                        if (!session.closed) session.config.friendAvatar = bmp;
                    });
                }
            });
            picker.dismiss();
        });
        picker.show();
        SettingsUi.styleDialog(picker);
    }

    private static void showFullScreenPreview(Activity activity, Session session) {
        Dialog full = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        full.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ImageView image = new ImageView(activity);
        image.setBackgroundColor(Color.BLACK);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap hiRes = StreakStoryRenderer.renderBitmap(activity, session.config,
                StreakStoryRenderer.PNG_WIDTH, StreakStoryRenderer.PNG_HEIGHT, 0f,
                System.currentTimeMillis() - session.startTimeMs);
        image.setImageBitmap(hiRes);
        image.setOnClickListener(v -> full.dismiss());
        full.setOnDismissListener(d -> {
            if (!hiRes.isRecycled()) hiRes.recycle();
        });
        full.setContentView(image);
        full.show();
    }

    private static void exportStory(Activity activity, Session session, boolean asMp4, boolean shareAfter) {
        if (session.busy) return;
        session.busy = true;
        Utils.showToastShort(asMp4
                ? L10n.t(activity, "Rendering MP4 story…")
                : L10n.t(activity, "Saving PNG story…"));
        Context app = activity.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            try {
                SavedMedia saved = asMp4
                        ? StreakStoryRenderer.saveMp4ToGallery(app, session.config)
                        : StreakStoryRenderer.savePngToGallery(app, session.config);
                Utils.runOnMainThread(() -> {
                    session.busy = false;
                    if (shareAfter) {
                        if (!StreakStoryRenderer.shareToTikTokStory(activity, saved)) {
                            Utils.showToastShort(L10n.t(activity, "Saved to gallery"));
                        }
                    } else {
                        Utils.showToastShort(L10n.t(activity, "Saved to gallery"));
                    }
                });
            } catch (Throwable error) {
                Logger.printException(() -> "Streak story: export failed", error);
                Utils.runOnMainThread(() -> {
                    session.busy = false;
                    Utils.showToastShort(L10n.t(activity, "Couldn't save Streak Story. Try again now."));
                });
            }
        });
    }

    private static void rebuildVisualStrip(Activity activity, Session session) {
        session.visualStrip.removeAllViews();
        int thumbW = SettingsUi.dp(activity, 82);
        int thumbH = SettingsUi.dp(activity, 94);
        int gap = SettingsUi.dp(activity, 8);
        for (StreakVisual visual : session.visuals) {
            boolean selected = session.config.visual == visual;
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            int pad = SettingsUi.dp(activity, 6);
            card.setPadding(pad, pad, pad, pad);

            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setColor(SettingsUi.surface());
            cardBg.setCornerRadius(SettingsUi.dp(activity, 12));
            cardBg.setStroke(SettingsUi.dp(activity, selected ? 2 : 1),
                    selected ? SettingsUi.accent() : SettingsUi.border());
            card.setBackground(cardBg);

            ImageView thumb = new ImageView(activity);
            thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
            if (visual.previewBitmap != null && !visual.previewBitmap.isRecycled()) {
                thumb.setImageBitmap(visual.previewBitmap);
            } else {
                Bitmap tierIcon = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
                StoryConfig miniCfg = new StoryConfig();
                miniCfg.visual = visual;
                miniCfg.streakDays = session.config.streakDays;
                StreakStoryRenderer.drawFrame(activity, new Canvas(tierIcon), miniCfg, null, 96, 96, 0f, 0L);
                thumb.setImageBitmap(tierIcon);
            }
            card.addView(thumb, new LinearLayout.LayoutParams(SettingsUi.dp(activity, 48), SettingsUi.dp(activity, 48)));

            TextView caption = new TextView(activity);
            caption.setText(visual.badgeLabel(activity));
            caption.setTextColor(selected ? SettingsUi.textPrimary() : SettingsUi.textSecondary());
            caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            caption.setGravity(Gravity.CENTER);
            caption.setMaxLines(2);
            LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(-1, -2);
            capLp.topMargin = SettingsUi.dp(activity, 4);
            card.addView(caption, capLp);

            card.setOnClickListener(v -> {
                session.config.visual = visual;
                session.cachedHero = null;
                rebuildVisualStrip(activity, session);
                session.renderPreviewFrame();
            });
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(thumbW, thumbH);
            cardLp.rightMargin = gap;
            session.visualStrip.addView(card, cardLp);
        }
    }

    private static void rebuildThemeStrip(Activity activity, Session session) {
        session.themeStrip.removeAllViews();
        for (int i = 0; i < StreakStoryRenderer.THEMES.length; i++) {
            final int index = i;
            boolean selected = session.config.themeIndex == i;
            Button chip = new Button(activity);
            chip.setText(L10n.t(activity, StreakStoryRenderer.THEMES[i].labelKey));
            SettingsUi.styleActionButton(chip, selected);
            chip.setOnClickListener(v -> {
                session.config.themeIndex = index;
                rebuildThemeStrip(activity, session);
                session.renderPreviewFrame();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = SettingsUi.dp(activity, 6);
            session.themeStrip.addView(chip, lp);
        }
    }

    private static void addSectionTitle(Context context, LinearLayout parent, String title) {
        TextView view = new TextView(context);
        view.setText(title);
        view.setTextColor(SettingsUi.heading());
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        view.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = SettingsUi.dp(context, 6);
        lp.bottomMargin = SettingsUi.dp(context, 4);
        parent.addView(view, lp);
    }

    private static EditText addLabeledInput(Context context, LinearLayout parent, String label,
            String initialValue, boolean numeric) {
        TextView labelView = new TextView(context);
        labelView.setText(label);
        labelView.setTextColor(SettingsUi.textSecondary());
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        parent.addView(labelView, new LinearLayout.LayoutParams(-1, -2));

        EditText field = new EditText(context);
        field.setText(initialValue);
        field.setSingleLine(true);
        if (numeric) field.setInputType(InputType.TYPE_CLASS_NUMBER);
        SettingsUi.styleEditText(field);
        LinearLayout.LayoutParams fieldLp = new LinearLayout.LayoutParams(-1, -2);
        fieldLp.topMargin = SettingsUi.dp(context, 2);
        fieldLp.bottomMargin = SettingsUi.dp(context, 6);
        parent.addView(field, fieldLp);
        return field;
    }

    private interface StringConsumer {
        void accept(String value);
    }

    private static void bindWatcher(EditText field, StringConsumer onChange) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                onChange.accept(s == null ? "" : s.toString());
            }
        });
    }

    private static int parseIntOr(String raw, int fallback) {
        try {
            int val = Integer.parseInt(raw.trim());
            return Math.max(fallback, Math.min(val, 999_999));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static void startMediaPick(Activity activity, PickTarget target) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (activity.getFragmentManager().findFragmentByTag(PICKER_TAG) != null) return;
        MediaPicker picker = new MediaPicker();
        Bundle args = new Bundle();
        args.putString(MediaPicker.TARGET, target.name());
        picker.setArguments(args);
        activity.getFragmentManager().beginTransaction().add(picker, PICKER_TAG).commitAllowingStateLoss();
    }

    static void onMediaPicked(Context app, Uri uri, PickTarget target) {
        Session session = activeSession.get();
        if (session == null || session.closed) return;
        Utils.runOnBackgroundThread(() -> {
            if (target == PickTarget.CUSTOM_VISUAL) {
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    if (in == null) return;
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int total = 0, read;
                    while ((read = in.read(chunk)) != -1) {
                        total += read;
                        if (total > 4 * 1024 * 1024) return;
                        buf.write(chunk, 0, read);
                    }
                    byte[] bytes = buf.toByteArray();
                    Bitmap preview = StreakStoryAssets.decodePreview(bytes, 360);
                    if (preview == null) return;
                    StreakVisual custom = new StreakVisual(
                            "custom:" + uri.toString(),
                            "Custom visual",
                            SourceKind.CUSTOM,
                            preview,
                            bytes,
                            StreakStoryAssets.isGif(bytes) ? "image/gif" : "image/png",
                            Color.rgb(255, 118, 28),
                            Color.rgb(254, 44, 85));
                    Utils.runOnMainThread(() -> {
                        if (session.closed) return;
                        session.visuals.add(0, custom);
                        session.config.visual = custom;
                        session.cachedHero = null;
                        Activity act = activityOf(session.context);
                        if (act != null) rebuildVisualStrip(act, session);
                        session.renderPreviewFrame();
                    });
                } catch (Throwable ignored) {
                    Utils.runOnMainThread(() -> Utils.showToastShort(L10n.t(app, "Couldn't open image. Pick another file.")));
                }
                return;
            }
            Bitmap bmp = StreakStoryAssets.decodeUriBitmap(app, uri, 320);
            if (bmp == null) {
                Utils.runOnMainThread(() -> Utils.showToastShort(L10n.t(app, "Couldn't open image. Pick another file.")));
                return;
            }
            Utils.runOnMainThread(() -> {
                if (session.closed) return;
                if (target == PickTarget.SELF_AVATAR) {
                    session.config.selfAvatar = bmp;
                } else {
                    session.config.friendAvatar = bmp;
                }
                session.renderPreviewFrame();
            });
        });
    }

    @Nullable
    private static Activity activityOf(Context context) {
        for (Context cur = context; cur instanceof ContextWrapper; cur = ((ContextWrapper) cur).getBaseContext()) {
            if (cur instanceof Activity) return (Activity) cur;
        }
        return null;
    }

    /** Headless Fragment hosting the system photo/GIF picker for avatars and custom visuals. */
    @SuppressWarnings("deprecation")
    public static final class MediaPicker extends Fragment {
        static final int REQUEST = 0x16B;
        static final String TARGET = "target";

        public MediaPicker() {}

        @Override
        public void onCreate(Bundle state) {
            super.onCreate(state);
            if (state != null) return;
            try {
                Intent intent = StickerCreator.pickIntent();
                startActivityForResult(intent, REQUEST);
            } catch (RuntimeException error) {
                leave();
                Logger.printException(() -> "Streak story: could not open photo picker", error);
                Utils.showToastShort(L10n.t("Couldn't open your photos. Try again."));
            }
        }

        @Override
        public void onActivityResult(int request, int result, Intent data) {
            if (request != REQUEST) return;
            Activity activity = getActivity();
            Bundle args = getArguments();
            leave();
            Uri uri = result == Activity.RESULT_OK && data != null ? data.getData() : null;
            if (uri == null || activity == null || args == null) return;
            try {
                PickTarget target = PickTarget.valueOf(args.getString(TARGET, ""));
                onMediaPicked(activity.getApplicationContext(), uri, target);
            } catch (IllegalArgumentException ignored) {
                // Ignore unknown pick target.
            }
        }

        private void leave() {
            if (getFragmentManager() != null) {
                getFragmentManager().beginTransaction().remove(this).commitAllowingStateLoss();
            }
        }
    }
}
