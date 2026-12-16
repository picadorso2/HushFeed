/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/picadorso2/HushFeed
 */
package app.morphe.extension.tiktok.settings.preference;

import android.content.Context;
import android.preference.Preference;
import android.view.View;

import app.morphe.extension.shared.settings.preference.ImmediateAction;
import app.morphe.extension.tiktok.inbox.StreakStoryEditor;
import app.morphe.extension.tiktok.settings.L10n;

/**
 * Opens the on-device Streak Story studio where the user can pick a TikTok contact,
 * set streak days and messages, choose TikTok's streak visuals/GIFs, and export or
 * share a 9:16 Streak Story.
 */
@SuppressWarnings("deprecation")
public final class StreakStoryPreference extends Preference implements ImmediateAction {
    public static final String KEY = "action_streak_story";

    @Override
    public boolean actsOnTap() {
        return true;
    }

    public StreakStoryPreference(Context context) {
        super(context);
        setKey(KEY);
        setTitle(L10n.t(context, "Create Streak Story"));
        setSummary(L10n.t(context, "Build a local 9:16 Streak Story with your TikTok contacts, days, message count and TikTok streak GIFs. Save to gallery or share to TikTok Story."));
        setOnPreferenceClickListener(preference -> {
            StreakStoryEditor.open(context);
            return true;
        });
    }

    @Override
    protected void onBindView(View view) {
        super.onBindView(view);
        app.morphe.extension.tiktok.Utils.setTitleAndSummaryColor(view);
    }
}
