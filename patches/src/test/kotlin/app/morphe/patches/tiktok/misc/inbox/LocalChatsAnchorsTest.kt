/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.patches.tiktok.misc.inbox

import app.morphe.Fixtures
import app.morphe.takes
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.ClassDef
import org.junit.Assert.assertEquals
import org.junit.Test

/** Verifies every structural anchor used by Yerel sohbet düzenleyici resolves uniquely on declared APKs. */
class LocalChatsAnchorsTest {
    @Test
    fun `chat list data update and ChatListIMBaseVH bind shape resolve uniquely`() {
        Fixtures.forEachDeclared { apk ->
            val version = Fixtures.versionOf(apk)
            val container = Fixtures.dexContainer(apk, Opcodes.getDefault())
            val classes = container.dexEntryNames.asSequence()
                .flatMap { container.getEntry(it)!!.dexFile.classes.asSequence() }
                .toList()
            val byType = classes.associateBy(ClassDef::getType)

            val dataUpdates = classes.flatMap { cls ->
                cls.methods.filter { ChatListDataUpdateFingerprint.takes(it, cls) }.map { cls to it }
            }
            assertEquals("$version: ChatListDataUpdateFingerprint matches", 1, dataUpdates.size)

            val baseClass = byType[CHAT_LIST_BASE_VH] ?: error("$version: missing ChatListBaseVH")
            val imBaseClass = byType[CHAT_LIST_IM_BASE_VH] ?: error("$version: missing ChatListIMBaseVH")
            val binds = imBaseClass.methods.filter { ChatListIMBaseVHBindFingerprint.takes(it, imBaseClass) }
            assertEquals("$version: ChatListIMBaseVHBindFingerprint matches", 1, binds.size)

            findChatListVHShape(baseClass, imBaseClass, binds.single()) { byType[it] }.getOrElse {
                throw AssertionError("$version: chatListVH: ${it.message}")
            }
        }
    }
}
