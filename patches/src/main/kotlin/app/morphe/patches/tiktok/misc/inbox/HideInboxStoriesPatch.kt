/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 *
 * Built on icysymmetra/tiktok-patches-for-morphe (GPL-3.0).
 * Follows hxreborn/hxreborn-tiktok-patches (GPL-3.0).
 */
package app.morphe.patches.tiktok.misc.inbox

import app.morphe.util.addInstruction
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.SettingsStatusLoadFingerprint
import app.morphe.patches.tiktok.misc.settings.settingsPatch

/** Shares the live `hide_inbox_stories` row filter with `Hide inbox items`. */
@Suppress("unused")
val hideInboxStoriesPatch = bytecodePatch(
    name = "Gelen Kutusu hikayelerini gizle",
    description = "Gelen Kutusu'nun en üstündeki hikayeler satırını gizler. Gelen Kutusu öğelerini gizle ile aynı anahtarı kullanır. Başlangıçta kapalıdır. Hushfeed ayarları > Gelen Kutusu bölümünden açabilirsin.",
) {
    category("Gelen Kutusu")
    dependsOn(settingsPatch, sharedExtensionPatch)

    compatibleWith(*AppCompatibilities.tiktok())

    execute {
        SettingsStatusLoadFingerprint.method.addInstruction(
            0,
            "invoke-static {}, " +
                "Lapp/morphe/extension/tiktok/settings/SettingsStatus;->enableHideInboxStories()V",
        )

        MainActivityOnCreateFingerprint.method.installInboxLayoutFilter()
    }
}
