/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.patches.tiktok.misc.inbox

import app.morphe.Fixtures
import app.morphe.takes
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.ClassDef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies every structural anchor used by Yerel seri düzenleyici resolves uniquely on declared APKs. */
class LocalStreaksAnchorsTest {
    @Test
    fun `streak repository, handler, analytics, send hook, title bar, and milestone config resolve uniquely`() {
        Fixtures.forEachDeclared { apk ->
            val version = Fixtures.versionOf(apk)
            val container = Fixtures.dexContainer(apk, Opcodes.getDefault())
            val classes = container.dexEntryNames.asSequence()
                .flatMap { container.getEntry(it)!!.dexFile.classes.asSequence() }
                .toList()
            val byType = classes.associateBy(ClassDef::getType)

            val streakData = byType[STREAK_DATA] ?: error("$version: missing StreakData")
            assertTrue(
                "$version: StreakData ctor changed",
                streakData.methods.any { it.name == "<init>" && it.parameterTypes.size == 22 },
            )

            val repoFallbacks = classes.flatMap { cls ->
                cls.methods.filter { StreakRepoFallbackFingerprint.takes(it, cls) }.map { cls to it }
            }
            assertEquals("$version: StreakRepoFallbackFingerprint matches", 1, repoFallbacks.size)
            val (repoClass, dbRead) = repoFallbacks.single()
            val repo = findStreakRepoShape(repoClass, dbRead).getOrElse {
                throw AssertionError("$version: repo: ${it.message}")
            }
            assertTrue(AccessFlags.STATIC.isSet(repo.rawRead.accessFlags))
            assertTrue(AccessFlags.STATIC.isSet(repo.publicRead.accessFlags))
            assertTrue(AccessFlags.STATIC.isSet(repo.fallbackRead.accessFlags))
            assertTrue(AccessFlags.STATIC.isSet(repo.broadcast.accessFlags))

            val analyticsShows = classes.flatMap { cls ->
                cls.methods.filter { StreakBadgeShowAnalyticsFingerprint.takes(it, cls) }.map { cls to it }
            }
            assertEquals("$version: StreakBadgeShowAnalyticsFingerprint matches", 1, analyticsShows.size)
            val (analyticsClass, _) = analyticsShows.single()
            assertTrue(
                "$version: analytics uG1 missing",
                analyticsClass.methods.any {
                    !AccessFlags.STATIC.isSet(it.accessFlags) &&
                        it.returnType == "V" &&
                        it.parameterTypes.map(CharSequence::toString) == listOf(STREAK_DATA, "Ljava/lang/String;")
                },
            )

            val binds = classes.flatMap { cls ->
                cls.methods.filter { StreakHandlerBindFingerprint.takes(it, cls) }.map { cls to it }
            }
            assertEquals("$version: StreakHandlerBindFingerprint matches", 1, binds.size)
            val (handlerClass, bindMethod) = binds.single()
            findStreakHandlerShape(handlerClass, bindMethod) { byType[it] }.getOrElse {
                throw AssertionError("$version: handler: ${it.message}")
            }

            val sendClass = byType[STREAK_SERVICE] ?: error("$version: missing StreakService")
            val sends = sendClass.methods.filter { StreakOnSendMessageFingerprint.takes(it, sendClass) }
            assertEquals("$version: StreakOnSendMessageFingerprint matches", 1, sends.size)
            findSendMessageInsertIndex(sends.single()).getOrElse {
                throw AssertionError("$version: send: ${it.message}")
            }

            val titleBarClass = byType[TITLE_BAR_CENTER_ASSEM] ?: error("$version: missing title bar assem")
            val onViews = titleBarClass.methods.filter { TitleBarOnViewCreatedFingerprint.takes(it, titleBarClass) }
            assertEquals("$version: TitleBarOnViewCreatedFingerprint matches", 1, onViews.size)
            findTitleBarConvIdAccess(titleBarClass, onViews.single()).getOrElse {
                throw AssertionError("$version: titleBar: ${it.message}")
            }

            val loaders = classes.flatMap { cls ->
                cls.methods.filter { StreakMilestoneConfigLoaderFingerprint.takes(it, cls) }.map { cls to it }
            }
            assertEquals("$version: StreakMilestoneConfigLoaderFingerprint matches", 1, loaders.size)

            val longPressMenus = classes.flatMap { cls ->
                cls.methods.filter { InboxLongPressMenuFingerprint.takes(it, cls) }.map { cls to it }
            }
            assertEquals("$version: InboxLongPressMenuFingerprint matches", 1, longPressMenus.size)
            val (_, longPressMenu) = longPressMenus.single()
            findInboxLongPressMenuShape(longPressMenu) { byType[it] }.getOrElse {
                throw AssertionError("$version: inboxLongPressMenu: ${it.message}")
            }
        }
    }
}
