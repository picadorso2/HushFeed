/*
 * Forked from:
 * https://gitlab.com/ReVanced/revanced-patches/-/blob/main/patches/src/main/kotlin/app/revanced/patches/tiktok/misc/login/fixgoogle/FixGoogleLoginPatch.kt
 */
package app.morphe.patches.tiktok.misc.login.fixgoogle

import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.registerForBuildDetails
import app.morphe.util.returnEarly

@Suppress("unused")
val fixGoogleLoginPatch = bytecodePatch(
    name = "Google ile girişi düzelt",
    description = "Aksi halde başarısız olacak olan Google ile giriş yapma özelliğinin yamalı uygulamada çalışmasını sağlar. Yama uygulandığı anda anahtar olmadan çalışır.",
    default = true,
) {
    category("Ayarlar")
    // Only so Build details can list it: the patch itself runs no extension code.
    dependsOn(sharedExtensionPatch)
    compatibleWith(*AppCompatibilities.tiktok())

    execute {
        // returnEarly writes the same two instructions and refuses a method whose return type
        // is not Z first, which the raw smali did not: a build that made this answer a Boolean
        // object would have taken an integer return and failed verification on the phone.
        GoogleAuthAvailableFingerprint.method.returnEarly(false)
        registerForBuildDetails("enableGoogleLoginFix")
    }
}

