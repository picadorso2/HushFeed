/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.settings.preference;

import android.content.Context;
import android.preference.Preference;
import android.view.View;

import app.morphe.extension.shared.settings.preference.ImmediateAction;
import app.morphe.extension.tiktok.inbox.LocalStreaks;
import app.morphe.extension.tiktok.settings.L10n;

/**
 * Opens a picker of DM and remembered group chats so local streaks can be edited or enabled even
 * on chats that have no streak yet.
 */
@SuppressWarnings("deprecation")
public final class LocalStreaksPreference extends Preference implements ImmediateAction {
    @Override public boolean actsOnTap() {
        return true;
    }

    public LocalStreaksPreference(Context context) {
        super(context);
        setKey("action_local_streaks_manage");
        setTitle(L10n.t(context, "Manage local streaks"));
        setSummary(L10n.t(context, "Pick any DM or group chat to set or reset a local streak, even if it has none yet."));
        setOnPreferenceClickListener(preference -> {
            LocalStreaks.openManagerDialog(context);
            return true;
        });
    }

    @Override
    protected void onBindView(View view) {
        super.onBindView(view);
        app.morphe.extension.tiktok.Utils.setTitleAndSummaryColor(view);
    }
}
