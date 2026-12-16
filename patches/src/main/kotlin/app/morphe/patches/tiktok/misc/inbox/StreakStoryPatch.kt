/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/picadorso2/HushFeed
 */
package app.morphe.patches.tiktok.misc.inbox

import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.SettingsStatusLoadFingerprint
import app.morphe.patches.tiktok.misc.settings.settingsPatch
import app.morphe.util.addInstruction

@Suppress("unused")
val streakStoryPatch = bytecodePatch(
    name = "Seri hikayesi oluştur",
    description = "Tamamen cihazınızda çalışarak TikTok DM kişilerinizden kişi seçip gün ve mesaj sayısı belirleyerek TikTok'un kendi seri görselleri veya GIF'leriyle 9:16 yerel seri hikayesi oluşturmanızı sağlar. Hikayeyi galeriye PNG veya MP4 olarak kaydedebilir ya da doğrudan TikTok Hikaye paylaşımına gönderebilirsiniz. Hushfeed ayarları > Gelen Kutusu altından açılır.",
) {
    category("Gelen Kutusu")
    dependsOn(settingsPatch, sharedExtensionPatch)

    compatibleWith(*AppCompatibilities.tiktok())

    execute {
        SettingsStatusLoadFingerprint.method.addInstruction(
            0,
            "invoke-static {}, Lapp/morphe/extension/tiktok/settings/SettingsStatus;->enableStreakStory()V",
        )
    }
}
