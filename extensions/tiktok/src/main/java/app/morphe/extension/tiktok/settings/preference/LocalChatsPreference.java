/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.settings.preference;

import android.content.Context;
import android.preference.Preference;
import android.view.View;

import app.morphe.extension.shared.settings.preference.ImmediateAction;
import app.morphe.extension.tiktok.inbox.LocalChats;
import app.morphe.extension.tiktok.settings.L10n;

/**
 * Opens a picker of DM and remembered group chats so local chat order, preview/seen text,
 * timestamp labels, and unread badges can be edited or reset.
 */
@SuppressWarnings("deprecation")
public final class LocalChatsPreference extends Preference implements ImmediateAction {
    @Override public boolean actsOnTap() {
        return true;
    }

    public LocalChatsPreference(Context context) {
        super(context);
        setKey("action_local_chats_manage");
        setTitle(L10n.t(context, "Manage local chats"));
        setSummary(L10n.t(context, "Reorder chats or edit seen text, timestamp, and unread badge on this device only."));
        setOnPreferenceClickListener(preference -> {
            LocalChats.openManagerDialog(context);
            return true;
        });
    }

    @Override
    protected void onBindView(View view) {
        super.onBindView(view);
        app.morphe.extension.tiktok.Utils.setTitleAndSummaryColor(view);
    }
}
