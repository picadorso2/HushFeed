/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.patches.tiktok.misc.branding

import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.document
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.stringOption
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.diagnostics.BUILD_DETAILS_ASSET
import app.morphe.patches.tiktok.misc.diagnostics.BuildDetails
import app.morphe.patches.tiktok.misc.diagnostics.buildDetailsPatch
import app.morphe.util.releaseResourceTable
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.NodeList

private const val LABEL = "android:label"

/** Longer than any launcher shows on one line, and long enough for any name a person picks. */
internal const val MAX_APP_NAME = 50

@Suppress("unused")
val changeAppNamePatch = patch(
    name = "Uygulama adını değiştir",
    description = "Yamalı TikTok'u diğer kopyalardan kolayca ayırt edebilmen için uygulama simgesinin altında seçtiğin bir adı gösterir. Adı bu yamanın seçeneklerine yaz. Uygulamanın içinde yine TikTok yazar.",
    default = false,
) {
    category("Arayüz")
    compatibleWith(*AppCompatibilities.tiktokAndLite())
    dependsOn(buildDetailsPatch)
    val appName by stringOption(
        key = "appName",
        default = "Hushfeed",
        title = "Uygulama adı",
        description = "Uygulama simgesinin altında gösterilecek ad, en fazla $MAX_APP_NAME karakter.",
        required = true,
    )

    execute {
        // Checked before the manifest is opened, so a refused name changes nothing.
        val name = checkedAppName(appName)
        document("AndroidManifest.xml").use { xml -> renameApp(xml, name) }
        BuildDetails.applied(resourceFile(BUILD_DETAILS_ASSET), "changeAppName")
        releaseResourceTable()
    }
}

/** The name as it will be written, or a refusal that says what to change. */
internal fun checkedAppName(raw: String?): String {
    val name = raw?.trim().orEmpty()
    if (name.isEmpty()) throw PatchException("Uygulama adını değiştir: bu yamanın seçeneklerine gösterilecek adı yazın.")
    // Android reads a label that starts with either as a resource reference, not as text.
    if (name.startsWith("@") || name.startsWith("?")) {
        throw PatchException("Uygulama adını değiştir: ad @ veya ? ile başlayamaz.")
    }
    if (name.length > MAX_APP_NAME) {
        throw PatchException("Uygulama adını değiştir: ad ${name.length} karakter, sınır $MAX_APP_NAME karakterdir.")
    }
    return name
}

/**
 * Writes [name] as the application's label and as the label of every activity or alias the
 * launcher lists. On 47.x TikTok's only launcher entry is an alias with no label of its own, so it
 * shows the application's, but a build that gave an entry its own label would keep showing that
 * one, which is why each entry is labeled too. Returns how many launcher entries it labeled.
 */
internal fun renameApp(manifest: Document, name: String): Int {
    val application = manifest.getElementsByTagName("application").item(0) as? Element
        ?: throw PatchException("Change app name: TikTok's manifest has no application element.")
    var launchers = 0
    val entries = manifest.getElementsByTagName("activity").elements() +
        manifest.getElementsByTagName("activity-alias").elements()
    val listed = entries.filter { it.isLauncherEntry() }
    if (listed.isEmpty()) throw PatchException("Change app name: TikTok's manifest has no launcher entry.")
    application.setAttribute(LABEL, name)
    for (entry in listed) {
        entry.setAttribute(LABEL, name)
        launchers++
    }
    return launchers
}

internal fun Element.isLauncherEntry(): Boolean =
    getElementsByTagName("intent-filter").elements().any { filter ->
        "android.intent.action.MAIN" in filter.getElementsByTagName("action").names() &&
            "android.intent.category.LAUNCHER" in filter.getElementsByTagName("category").names()
    }

internal fun NodeList.elements(): List<Element> = (0 until length).mapNotNull { item(it) as? Element }

private fun NodeList.names(): Set<String> = elements().mapTo(mutableSetOf()) { it.getAttribute("android:name") }
