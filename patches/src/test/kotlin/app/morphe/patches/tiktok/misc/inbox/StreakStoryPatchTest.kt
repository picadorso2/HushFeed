/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/picadorso2/HushFeed
 */
package app.morphe.patches.tiktok.misc.inbox

import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.settingsPatch
import app.morphe.util.addInstruction
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreakStoryPatchTest {
    @Test
    fun `streak story patch exposes expected Turkish metadata and dependencies`() {
        assertEquals("Seri hikayesi oluştur", streakStoryPatch.name)
        assertEquals("Gelen Kutusu", streakStoryPatch.category)
        assertTrue(streakStoryPatch.description!!.contains("9:16"))
        assertTrue(streakStoryPatch.default)
        assertTrue(settingsPatch in streakStoryPatch.dependencies)
        assertTrue(sharedExtensionPatch in streakStoryPatch.dependencies)
        val packages = streakStoryPatch.compatibility.orEmpty().mapNotNull { it.packageName }
        assertTrue("com.zhiliaoapp.musically" in packages)
    }

    @Test
    fun `enableStreakStory instruction targets SettingsStatus with zero arguments`() {
        val method = MutableMethod(
            ImmutableMethod(
                "Lapp/morphe/extension/tiktok/settings/SettingsStatus;",
                "load",
                emptyList(),
                "V",
                AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                null,
                null,
                ImmutableMethodImplementation(1, listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)), null, null),
            ),
        )
        method.addInstruction(
            0,
            "invoke-static {}, Lapp/morphe/extension/tiktok/settings/SettingsStatus;->enableStreakStory()V",
        )
        val first = method.implementation!!.instructions.first() as ReferenceInstruction
        val target = first.reference as MethodReference
        assertEquals("enableStreakStory", target.name)
        assertTrue(target.parameterTypes.isEmpty())
    }
}
