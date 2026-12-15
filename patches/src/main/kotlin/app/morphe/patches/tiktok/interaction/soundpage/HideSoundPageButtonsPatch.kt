/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.patches.tiktok.interaction.soundpage

import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.interaction.blockauthor.MusicDetailActivityOnResumeFingerprint
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.SettingsStatusLoadFingerprint
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.tiktok.misc.settings.settingsPatch
import app.morphe.util.addInstruction

private const val SOUND_PAGE_BUTTONS =
    "Lapp/morphe/extension/tiktok/feed/SoundPageButtons;"

@Suppress("unused")
val hideSoundPageButtonsPatch = bytecodePatch(
    name = "Ses sayfası düğmelerini gizle",
    description = "Bir videodaki dönen plağın açtığı ses sayfasının altındaki Sesi Karıştır ve Bu sesi kullan düğmelerini gizleyen bir anahtar ekler. Hushfeed ayarları > Akış ekranı bölümünden açana kadar kapalıdır.",
) {
    category("Akış")
    dependsOn(settingsPatch, sharedExtensionPatch)

    compatibleWith(*AppCompatibilities.tiktok())

    execute {
        // The same front-of-onResume hook as Block sound on sound pages: the buttons are found
        // from a layout listener, so nothing here has to come after TikTok's code.
        MusicDetailActivityOnResumeFingerprint.method.addInstruction(
            0,
            "invoke-static/range {p0 .. p0}, $SOUND_PAGE_BUTTONS->onResume(Landroid/app/Activity;)V",
        )

        SettingsStatusLoadFingerprint.method.addInstruction(
            0,
            "invoke-static {}, " +
                "Lapp/morphe/extension/tiktok/settings/SettingsStatus;->enableHideSoundPageButtons()V",
        )
    }
}
