/*
 * Forked from:
 * https://gitlab.com/ReVanced/revanced-patches/-/blob/main/patches/src/main/kotlin/app/revanced/patches/tiktok/misc/login/disablerequirement/DisableLoginRequirementPatch.kt
 */
package app.morphe.patches.tiktok.misc.login.disablerequirement

import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.registerForBuildDetails
import app.morphe.util.returnEarly

@Suppress("unused")
val disableLoginRequirementPatch = bytecodePatch(
    name = "Giriş zorunluluğunu devre dışı bırak",
    description = "TikTok'un gezinmeye devam etmeden önce seni giriş yapmaya zorlamasını durdurur. Yama uygulandığı anda anahtar olmadan çalışır.",
    default = true,
) {
    category("Ayarlar")
    // Only so Build details can list it: the patch itself runs no extension code.
    dependsOn(sharedExtensionPatch)
    compatibleWith(*AppCompatibilities.tiktok())

    execute {
        listOf(
            MandatoryLoginServiceFingerprint,
            MandatoryLoginService2Fingerprint,
        ).forEach { fp ->
            fp.method.returnEarly(false)
        }
        registerForBuildDetails("enableNoLoginRequirement")
    }
}

