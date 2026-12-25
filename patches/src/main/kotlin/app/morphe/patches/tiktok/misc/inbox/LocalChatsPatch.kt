/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.patches.tiktok.misc.inbox

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefBy
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.SettingsStatusLoadFingerprint
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.tiktok.misc.settings.settingsPatch
import app.morphe.util.addInstruction
import app.morphe.util.addInstructions
import app.morphe.util.addInstructionsAtControlFlowLabel
import app.morphe.util.addInstructionsWithLabels
import app.morphe.util.getReference
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter

internal const val LOCAL_CHATS = "Lapp/morphe/extension/tiktok/inbox/LocalChats;"
internal const val CHAT_LIST_BASE_VH =
    "Lcom/ss/android/ugc/aweme/im/chatlist/impl/ui/viewholder/chatlistvo/ChatListBaseVH;"
internal const val CHAT_LIST_IM_BASE_VH =
    "Lcom/ss/android/ugc/aweme/im/chatlist/impl/ui/viewholder/chatlistvo/ChatListIMBaseVH;"
private const val LIST = "Ljava/util/List;"
private const val STRING = "Ljava/lang/String;"
private const val OBJECT = "Ljava/lang/Object;"
private const val VIEW = "Landroid/view/View;"
private const val TEXT_VIEW = "Landroid/widget/TextView;"
private const val FRAME_LAYOUT = "Landroid/widget/FrameLayout;"
private const val TUX_TEXT_VIEW = "Lcom/bytedance/tux/input/TuxTextView;"
private const val LINEAR_LAYOUT = "Landroid/widget/LinearLayout;"
private const val CHATS_PATCH_NAME = "Yerel sohbet düzenleyici"

private fun MethodReference.descriptor() =
    "$definingClass->$name(${parameterTypes.joinToString("")})$returnType"

internal object ChatListDataUpdateFingerprint : Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.FINAL),
    returnType = "V",
    strings = listOf("onChatListDataUpdate size=", ", source=", ", current="),
    custom = { method, _ ->
        val params = method.parameterTypes.map(CharSequence::toString)
        params.size == 4 && params[1] == LIST && params[2] == "Z" && params[3] == STRING
    },
)

internal object ChatListIMBaseVHBindFingerprint : Fingerprint(
    definingClass = CHAT_LIST_IM_BASE_VH,
    returnType = "V",
    custom = { method, _ ->
        val params = method.parameterTypes.map(CharSequence::toString)
        params.size == 2 && params[1] == "I" &&
            method.implementation?.instructions?.any {
                it.getReference<MethodReference>()?.name == "getShowStarIcon"
            } == true
    },
)

internal data class ChatListVHShape(
    val voBaseType: String,
    val voGetExtra: MethodReference,
    val voGetName: MethodReference,
    val extraGetSessionId: MethodReference,
    val nameViewGetter: MethodReference,
    val previewViewGetter: MethodReference,
    val timeLazyField: FieldReference,
    val lazyGetValue: MethodReference,
    val badgeFrameGetter: MethodReference,
    val rightContainerGetter: MethodReference,
    val positionField: FieldReference?,
    val bindReturnIdx: Int,
)

internal fun findChatListVHShape(
    baseClass: ClassDef,
    imBaseClass: ClassDef,
    bindMethod: Method,
    resolveClass: (String) -> ClassDef?,
): Result<ChatListVHShape> {
    val bindParams = bindMethod.parameterTypes.map(CharSequence::toString)
    val voSubType = bindParams.firstOrNull()
        ?: return Result.failure(IllegalStateException("bind method missing VO parameter"))
    val voSubClass = resolveClass(voSubType)
        ?: return Result.failure(IllegalStateException("VO class $voSubType missing"))

    // Resolve the common base VO interface (LX/0FgD;) shared across all Inbox items.
    val voBaseType = voSubClass.interfaces.singleOrNull { iface ->
        resolveClass(iface)?.methods?.any {
            it.name == "getExtra" && it.parameterTypes.isEmpty() && it.returnType.startsWith("L")
        } == true
    } ?: return Result.failure(IllegalStateException("base chat VO interface not found on $voSubType"))
    val voBaseClass = resolveClass(voBaseType)!!

    val voGetExtra = voBaseClass.methods.singleOrNull {
        it.name == "getExtra" && it.parameterTypes.isEmpty() && it.returnType.startsWith("L")
    } ?: return Result.failure(IllegalStateException("getExtra() missing on $voBaseType"))
    val extraClass = resolveClass(voGetExtra.returnType)
        ?: return Result.failure(IllegalStateException("extra class ${voGetExtra.returnType} missing"))
    val extraGetSessionId = extraClass.methods.singleOrNull {
        it.name == "getSessionId" && it.parameterTypes.isEmpty() && it.returnType == STRING
    } ?: return Result.failure(IllegalStateException("getSessionId() missing on ${voGetExtra.returnType}"))

    val voGetName = voSubClass.methods.singleOrNull {
        it.name == "getName" && it.parameterTypes.isEmpty() && it.returnType == STRING
    } ?: voBaseClass.methods.singleOrNull {
        it.name == "getName" && it.parameterTypes.isEmpty() && it.returnType == STRING
    } ?: return Result.failure(IllegalStateException("getName() missing on $voSubType / $voBaseType"))

    // P6 calls getName() and z6() -> TuxTextView.
    val p6 = imBaseClass.methods.singleOrNull { m ->
        !AccessFlags.STATIC.isSet(m.accessFlags) &&
            m.returnType == "V" &&
            m.parameterTypes.map(CharSequence::toString) == listOf(voSubType) &&
            m.implementation?.instructions?.any {
                it.getReference<MethodReference>()?.name == "getName"
            } == true
    } ?: return Result.failure(IllegalStateException("name bind method (P6) not found"))
    val nameViewGetter = p6.implementation!!.instructions
        .mapNotNull { it.getReference<MethodReference>() }
        .singleOrNull {
            it.definingClass == baseClass.type && it.parameterTypes.isEmpty() && it.returnType == TUX_TEXT_VIEW
        } ?: return Result.failure(IllegalStateException("nameView getter (z6) not found in P6"))

    val tuxGetters = baseClass.methods.filter {
        !AccessFlags.STATIC.isSet(it.accessFlags) &&
            it.parameterTypes.isEmpty() &&
            it.returnType == TUX_TEXT_VIEW
    }
    val previewViewGetter = tuxGetters.singleOrNull { it.name != nameViewGetter.name }
        ?: return Result.failure(IllegalStateException("previewView getter (v6) not unique (${tuxGetters.size})"))

    // R6 calls getTimestamp() right after reading the timestamp Lazy field.
    val r6 = imBaseClass.methods.singleOrNull { m ->
        !AccessFlags.STATIC.isSet(m.accessFlags) &&
            m.returnType == "V" &&
            m.parameterTypes.map(CharSequence::toString) == listOf(voSubType) &&
            m.implementation?.instructions?.any {
                it.getReference<MethodReference>()?.name == "getTimestamp"
            } == true
    } ?: return Result.failure(IllegalStateException("timestamp bind method (R6) not found"))
    val r6Insns = r6.implementation!!.instructions.toList()
    val tsIdx = r6Insns.indexOfFirst { it.getReference<MethodReference>()?.name == "getTimestamp" }
    val timeLazyField = r6Insns.subList(0, tsIdx).lastOrNull { ins ->
        ins.opcode == Opcode.IGET_OBJECT &&
            ins.getReference<FieldReference>()?.let { ref ->
                ref.definingClass == imBaseClass.type && ref.type.startsWith("L")
            } == true
    }?.getReference<FieldReference>()
        ?: return Result.failure(IllegalStateException("timestamp lazy field not found in R6"))
    val lazyClass = resolveClass(timeLazyField.type)
        ?: return Result.failure(IllegalStateException("lazy class ${timeLazyField.type} missing"))
    val lazyGetValue = lazyClass.methods.singleOrNull {
        it.name == "getValue" && it.parameterTypes.isEmpty() && it.returnType == OBJECT
    } ?: return Result.failure(IllegalStateException("getValue() missing on ${timeLazyField.type}"))

    // X6 calls setVariant(int) and adds the badge into p7() -> FrameLayout.
    val x6 = imBaseClass.methods.singleOrNull { m ->
        !AccessFlags.STATIC.isSet(m.accessFlags) &&
            m.returnType == "V" &&
            m.parameterTypes.size == 1 &&
            m.implementation?.instructions?.any {
                it.getReference<MethodReference>()?.name == "setVariant"
            } == true
    } ?: return Result.failure(IllegalStateException("unread badge bind method (X6) not found"))
    val badgeFrameGetter = x6.implementation!!.instructions
        .mapNotNull { it.getReference<MethodReference>() }
        .filter {
            it.definingClass == imBaseClass.type && it.parameterTypes.isEmpty() && it.returnType == FRAME_LAYOUT
        }
        .distinctBy { it.descriptor() }
        .singleOrNull()
        ?: return Result.failure(IllegalStateException("badgeFrame getter (p7) not unique in X6"))

    // F7 calls s7() -> LinearLayout right before getChildCount() at the end.
    val bindInsns = bindMethod.implementation?.instructions?.toList()
        ?: return Result.failure(IllegalStateException("bind method has no body"))
    val rightContainerGetter = bindInsns.indices
        .filter { i ->
            bindInsns[i].opcode == Opcode.INVOKE_VIRTUAL &&
                bindInsns[i].getReference<MethodReference>()?.let { ref ->
                    ref.definingClass == imBaseClass.type &&
                        ref.parameterTypes.isEmpty() &&
                        ref.returnType == LINEAR_LAYOUT
                } == true &&
                (i + 1 until minOf(bindInsns.size, i + 4)).any { j ->
                    bindInsns[j].getReference<MethodReference>()?.name == "getChildCount"
                }
        }
        .map { bindInsns[it].getReference<MethodReference>()!! }
        .distinctBy { it.descriptor() }
        .singleOrNull()
        ?: return Result.failure(IllegalStateException("rightContainer getter (s7) not unique in F7"))

    val returnIndices = bindInsns.indices.filter { bindInsns[it].opcode == Opcode.RETURN_VOID }
    if (returnIndices.size != 1) {
        return Result.failure(IllegalStateException("expected single return-void in F7, found ${returnIndices.size}"))
    }

    val positionField = baseClass.instanceFields.singleOrNull { it.type == "I" }

    return Result.success(
        ChatListVHShape(
            voBaseType = voBaseType,
            voGetExtra = voGetExtra,
            voGetName = voGetName,
            extraGetSessionId = extraGetSessionId,
            nameViewGetter = nameViewGetter,
            previewViewGetter = previewViewGetter,
            timeLazyField = timeLazyField,
            lazyGetValue = lazyGetValue,
            badgeFrameGetter = badgeFrameGetter,
            rightContainerGetter = rightContainerGetter,
            positionField = positionField,
            bindReturnIdx = returnIndices.single(),
        ),
    )
}

private fun MutableClass.replaceChatStub(
    name: String,
    parameters: List<String>,
    returnType: String,
    registerCount: Int,
    smali: String,
) {
    val stub = methods.singleOrNull {
        it.name == name && it.returnType == returnType &&
            it.parameterTypes.map(CharSequence::toString) == parameters
    } ?: throw PatchException("$CHATS_PATCH_NAME: extension stub $name not found.")
    val replacement = MutableMethod(
        ImmutableMethod(
            type,
            name,
            parameters.map { ImmutableMethodParameter(it, null, null) },
            returnType,
            stub.accessFlags,
            stub.annotations,
            stub.hiddenApiRestrictions,
            ImmutableMethodImplementation(registerCount, emptyList(), null, null),
        ),
    )
    replacement.addInstructionsWithLabels(0, smali)
    methods.remove(stub)
    methods.add(replacement)
}

@Suppress("unused")
val localChatsPatch = bytecodePatch(
    name = "Yerel sohbet düzenleyici",
    description = "Gelen Kutusu'nda bir sohbete uzun basarak sohbetin sırasını değiştirmene (en alta olanı en üste taşıma, seçtiğin konuma veya en alta sabitleme), görüldü/mesaj önizleme yazısını ve saat bilgisini düzenlemene ya da okunmadı noktası/sayısı göstermene olanak tanır. Her şey yalnızca bu cihazda çalışır ve TikTok'a gönderilmez.",
) {
    category("Gelen Kutusu")
    dependsOn(settingsPatch, sharedExtensionPatch)

    compatibleWith(*AppCompatibilities.tiktok())

    execute {
        val dataUpdateMethod = ChatListDataUpdateFingerprint.method
        val updatePageType = dataUpdateMethod.parameterTypes[0].toString()

        val baseClass = classDefByOrNull(CHAT_LIST_BASE_VH)
            ?: throw PatchException("$CHATS_PATCH_NAME: ChatListBaseVH not found.")
        val imBaseClass = classDefByOrNull(CHAT_LIST_IM_BASE_VH)
            ?: throw PatchException("$CHATS_PATCH_NAME: ChatListIMBaseVH not found.")
        val bindMethod = ChatListIMBaseVHBindFingerprint.method
        val voSubType = bindMethod.parameterTypes[0].toString()

        val shape = findChatListVHShape(baseClass, imBaseClass, bindMethod) { classDefByOrNull(it) }
            .getOrElse { throw PatchException("$CHATS_PATCH_NAME: ${it.message}") }

        val posReadSmali = if (shape.positionField != null) {
            "iget v1, p0, ${shape.positionField}"
        } else {
            "const/4 v1, 0x0"
        }

        // 1. Fill LocalChats native bridge stubs (no obfuscated TikTok names in Java).
        val ext = mutableClassDefBy(LOCAL_CHATS)
        ext.replaceChatStub(
            "readVoConvId", listOf(OBJECT), STRING, 2,
            """
                instance-of v0, p0, ${shape.voBaseType}
                if-eqz v0, :none
                check-cast p0, ${shape.voBaseType}
                invoke-interface { p0 }, ${shape.voGetExtra.descriptor()}
                move-result-object v0
                if-eqz v0, :none
                invoke-interface { v0 }, ${shape.extraGetSessionId.descriptor()}
                move-result-object v0
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceChatStub(
            "readVoName", listOf(OBJECT), STRING, 2,
            """
                instance-of v0, p0, ${shape.voGetName.definingClass}
                if-eqz v0, :none
                check-cast p0, ${shape.voGetName.definingClass}
                invoke-interface { p0 }, ${shape.voGetName.descriptor()}
                move-result-object v0
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceChatStub(
            "readNameView", listOf(OBJECT), TEXT_VIEW, 2,
            """
                instance-of v0, p0, $CHAT_LIST_BASE_VH
                if-eqz v0, :none
                check-cast p0, $CHAT_LIST_BASE_VH
                invoke-virtual { p0 }, ${shape.nameViewGetter.descriptor()}
                move-result-object v0
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceChatStub(
            "readPreviewView", listOf(OBJECT), TEXT_VIEW, 2,
            """
                instance-of v0, p0, $CHAT_LIST_BASE_VH
                if-eqz v0, :none
                check-cast p0, $CHAT_LIST_BASE_VH
                invoke-virtual { p0 }, ${shape.previewViewGetter.descriptor()}
                move-result-object v0
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceChatStub(
            "readTimeView", listOf(OBJECT), TEXT_VIEW, 3,
            """
                instance-of v0, p0, $CHAT_LIST_IM_BASE_VH
                if-eqz v0, :none
                check-cast p0, $CHAT_LIST_IM_BASE_VH
                iget-object v0, p0, ${shape.timeLazyField}
                if-eqz v0, :none
                invoke-interface { v0 }, ${shape.lazyGetValue.descriptor()}
                move-result-object v1
                instance-of v0, v1, $TEXT_VIEW
                if-eqz v0, :none
                check-cast v1, $TEXT_VIEW
                return-object v1
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceChatStub(
            "readBadgeFrame", listOf(OBJECT), FRAME_LAYOUT, 2,
            """
                instance-of v0, p0, $CHAT_LIST_IM_BASE_VH
                if-eqz v0, :none
                check-cast p0, $CHAT_LIST_IM_BASE_VH
                invoke-virtual { p0 }, ${shape.badgeFrameGetter.descriptor()}
                move-result-object v0
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceChatStub(
            "readRightContainer", listOf(OBJECT), VIEW, 2,
            """
                instance-of v0, p0, $CHAT_LIST_IM_BASE_VH
                if-eqz v0, :none
                check-cast p0, $CHAT_LIST_IM_BASE_VH
                invoke-virtual { p0 }, ${shape.rightContainerGetter.descriptor()}
                move-result-object v0
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceChatStub(
            "rebindRowNative", listOf(OBJECT, OBJECT), "V", 4,
            """
                instance-of v0, p0, $CHAT_LIST_IM_BASE_VH
                if-eqz v0, :done
                instance-of v0, p1, $voSubType
                if-eqz v0, :done
                check-cast p0, $CHAT_LIST_IM_BASE_VH
                check-cast p1, $voSubType
                $posReadSmali
                invoke-virtual { p0, p1, v1 }, ${bindMethod.descriptor()}
                :done
                return-void
            """,
        )
        ext.replaceChatStub(
            "replayListUpdateNative", listOf(OBJECT, OBJECT, LIST, "Z", STRING), "V", 6,
            """
                instance-of v0, p0, ${dataUpdateMethod.definingClass}
                if-eqz v0, :done
                instance-of v0, p1, $updatePageType
                if-eqz v0, :done
                check-cast p0, ${dataUpdateMethod.definingClass}
                check-cast p1, $updatePageType
                invoke-virtual/range { p0 .. p4 }, ${dataUpdateMethod.descriptor()}
                :done
                return-void
            """,
        )

        // 2. Hook chat-list data update to reorder rows according to local overrides.
        dataUpdateMethod.addInstructions(
            0,
            """
                invoke-static/range { p0 .. p4 }, $LOCAL_CHATS->reorderList($OBJECT$OBJECT${LIST}Z$STRING)$LIST
                move-result-object p2
            """,
        )

        // 3. Hook ChatListIMBaseVH.F7 return-void to apply text, timestamp, typography, and badge.
        bindMethod.addInstructionsAtControlFlowLabel(
            shape.bindReturnIdx,
            "invoke-static { p0, p1 }, $LOCAL_CHATS->applyToRow($OBJECT$OBJECT)V",
        )

        SettingsStatusLoadFingerprint.method.addInstruction(
            0,
            "invoke-static {}, Lapp/morphe/extension/tiktok/settings/SettingsStatus;->enableLocalChats()V",
        )
    }
}
