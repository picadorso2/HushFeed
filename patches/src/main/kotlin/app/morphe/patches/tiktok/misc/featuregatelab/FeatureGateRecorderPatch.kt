/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 *
 * Built on icysymmetra/tiktok-patches-for-morphe (GPL-3.0).
 */
package app.morphe.patches.tiktok.misc.featuregatelab

import app.morphe.util.addInstruction
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.settings.SettingsStatusLoadFingerprint
import app.morphe.patches.tiktok.misc.settings.settingsPatch

@Suppress("unused")
val featureGateRecorderPatch = bytecodePatch(
    name = "Özellik Kapısı Kaydedici",
    description = "Uygulamayı kullanırken TikTok'un hangi gizli ayarları okuduğunu ve hangilerinin değiştiğini kaydeder. Bir araştırma aracıdır ve TikTok'ta hiçbir şeyi değiştirmez. Hushfeed ayarları > Tanılama bölümünden kayıt başlatabilirsin.",
    default = false,
) {
    category("Ayarlar")
    dependsOn(settingsPatch, featureGateLabPatch)
    compatibleWith(*AppCompatibilities.tiktok())
    execute {
        SettingsStatusLoadFingerprint.method.addInstruction(0,
            "invoke-static {}, Lapp/morphe/extension/tiktok/settings/SettingsStatus;->enableFeatureGateRecorder()V")
    }
}
