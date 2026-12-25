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
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter

internal const val LOCAL_STREAKS = "Lapp/morphe/extension/tiktok/inbox/LocalStreaks;"
internal const val STREAK_DATA = "Lcom/ss/android/ugc/aweme/im/streak/api/StreakData;"
internal const val STREAK_SERVICE = "Lcom/ss/android/ugc/aweme/im/streak/impl/StreakService;"
internal const val STREAK_MILESTONE_CONF =
    "Lcom/ss/android/ugc/aweme/im/strategy/businessconfig/StreakMilestoneConf;"
internal const val TITLE_BAR_CENTER_ASSEM =
    "Lcom/ss/android/ugc/aweme/im/chatroom/common/titlebar/BaseSingleChatTitleBarCenterAssem;"
internal const val SESSION_INFO = "Lcom/ss/android/ugc/aweme/im/chatroom/api/model/SessionInfo;"
internal const val TUX_ACTION_SHEET = "Lcom/bytedance/tux/sheet/actionsheet/TuxActionSheet;"
private const val CONVERSATION = "Lcom/bytedance/im/core/conversation/core/model/Conversation;"
private const val CONTEXT = "Landroid/content/Context;"
private const val LIST = "Ljava/util/List;"
private const val COLLECTIONS = "Ljava/util/Collections;"
private const val CHAR_SEQUENCE = "Ljava/lang/CharSequence;"
private const val FUNCTION0 = "Lkotlin/jvm/functions/Function0;"
private const val FUNCTION1 = "Lkotlin/jvm/functions/Function1;"
private const val ON_CLICK_LISTENER = "Landroid/view/View\$OnClickListener;"
private const val STRING = "Ljava/lang/String;"
private const val OBJECT = "Ljava/lang/Object;"
private const val VIEW = "Landroid/view/View;"
private const val TEXT_SWITCHER = "Landroid/widget/TextSwitcher;"
private const val WEAK_HASH_MAP = "Ljava/util/WeakHashMap;"
private const val STREAK_PATCH_NAME = "Yerel seri düzenleyici"

private val STREAK_DATA_CTOR_PARAMS = listOf(
    "I", STRING, STRING, STRING,
    "J", "J", "J", "J",
    "I", "Ljava/util/List;", "J", "I", "I",
    "Ljava/lang/Integer;", "Ljava/lang/Integer;", "Ljava/util/List;", "J",
    STRING, STRING, STRING, STRING, STRING,
)

private fun MethodReference.descriptor() =
    "$definingClass->$name(${parameterTypes.joinToString("")})$returnType"

private fun Method.containsString(value: String): Boolean =
    implementation?.instructions?.any {
        (it as? ReferenceInstruction)?.reference?.let { ref ->
            (ref as? StringReference)?.string == value
        } == true
    } == true

private fun Method.callsMethod(target: MethodReference): Boolean =
    implementation?.instructions?.any {
        val ref = it.getReference<MethodReference>() ?: return@any false
        ref.definingClass == target.definingClass &&
            ref.name == target.name &&
            ref.parameterTypes == target.parameterTypes &&
            ref.returnType == target.returnType
    } == true

internal object StreakRepoFallbackFingerprint : Fingerprint(
    returnType = STREAK_DATA,
    parameters = listOf(STRING),
    strings = listOf("getServerDataOrFakeDataFromDatabase, serverData is null, convId="),
)

internal object StreakBadgeShowAnalyticsFingerprint : Fingerprint(
    returnType = "V",
    strings = listOf("streak_counter_show"),
)

internal object StreakHandlerBindFingerprint : Fingerprint(
    returnType = "V",
    strings = listOf("StreakHandler: bind: bondId="),
)

internal object StreakOnSendMessageFingerprint : Fingerprint(
    definingClass = STREAK_SERVICE,
    returnType = "V",
    strings = listOf("StreakService: onSendMessage: logId="),
)

internal object TitleBarOnViewCreatedFingerprint : Fingerprint(
    definingClass = TITLE_BAR_CENTER_ASSEM,
    name = "onViewCreated",
    returnType = "V",
    parameters = listOf(VIEW),
)

internal object StreakMilestoneConfigLoaderFingerprint : Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = STREAK_MILESTONE_CONF,
    parameters = emptyList(),
    custom = { method, _ ->
        method.implementation?.instructions?.any {
            it.opcode == Opcode.SGET_OBJECT &&
                it.getReference<FieldReference>()?.name == "STREAK_MILESTONE"
        } == true
    },
)

internal object InboxLongPressMenuFingerprint : Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = TUX_ACTION_SHEET,
    strings = listOf("IMSessionLongPressHelper", "long_press"),
)

internal data class InboxLongPressMenuShape(
    val infoType: String,
    val infoConvField: FieldReference,
    val convGetId: MethodReference,
    val popoverInsertIdx: Int,
    val popoverActivityReg: Int,
    val popoverListReg: Int,
    val popoverRowType: String,
    val popoverRowCtor: MethodReference,
    val sheetInsertIdx: Int,
    val sheetActivityReg: Int,
    val sheetListReg: Int,
    val sheetRowType: String,
    val sheetTitleField: FieldReference,
    val sheetClickField: FieldReference,
    val sheetIconSetter: MethodReference,
)

private val POPOVER_ROW_CTOR_PARAMS = listOf(
    CHAR_SEQUENCE, FUNCTION0, "I", FUNCTION1, "I", FUNCTION1, "I", "Z", "Z", FUNCTION0,
)

internal fun findInboxLongPressMenuShape(
    menuMethod: Method,
    resolveClass: (String) -> ClassDef?,
): Result<InboxLongPressMenuShape> {
    val params = menuMethod.parameterTypes.map(CharSequence::toString)
    if (params.size != 4 || params[2] != LIST || params[3] != VIEW) {
        return Result.failure(IllegalStateException("unexpected Inbox long-press menu params: $params"))
    }
    val infoType = params[1]
    val infoClass = resolveClass(infoType)
        ?: return Result.failure(IllegalStateException("Inbox long-press info class $infoType missing"))
    val infoConvField = infoClass.instanceFields.singleOrNull { it.type == OBJECT }
        ?: return Result.failure(IllegalStateException("info class $infoType lost its single Object payload field"))

    val convClass = resolveClass(CONVERSATION)
        ?: return Result.failure(IllegalStateException("Conversation class missing"))
    val convGetId = convClass.methods.singleOrNull {
        it.name == "getConversationId" && it.parameterTypes.isEmpty() && it.returnType == STRING
    } ?: return Result.failure(IllegalStateException("Conversation.getConversationId() missing"))

    val insns = menuMethod.implementation?.instructions?.toList()
        ?: return Result.failure(IllegalStateException("Inbox long-press menu has no body"))

    // Branch 1: Popover menu (anchorView != null && helper != null).
    val popoverInsertIdx = insns.indices.singleOrNull { i ->
        insns[i].opcode == Opcode.INVOKE_STATIC &&
            insns[i].getReference<MethodReference>()?.let { ref ->
                ref.definingClass == COLLECTIONS &&
                    ref.name == "singletonList" &&
                    ref.parameterTypes.map(CharSequence::toString) == listOf(OBJECT) &&
                    ref.returnType == LIST
            } == true
    } ?: return Result.failure(IllegalStateException("popover Collections.singletonList site not unique"))

    val popoverListReg = (insns[popoverInsertIdx] as FiveRegisterInstruction).registerC
    val popoverInvokeIdx = (popoverInsertIdx + 1 until minOf(insns.size, popoverInsertIdx + 5))
        .singleOrNull { i ->
            insns[i].opcode == Opcode.INVOKE_INTERFACE &&
                insns[i].getReference<MethodReference>()?.let { ref ->
                    ref.definingClass.endsWith("IInboxLongPressMenuPopoverHelper;") &&
                        ref.parameterTypes.size == 3
                } == true
        } ?: return Result.failure(IllegalStateException("popover helper invoke not found after singletonList"))
    val popoverActivityReg = (insns[popoverInvokeIdx] as FiveRegisterInstruction).registerD

    val popoverRowType = (0 until popoverInsertIdx).mapNotNull { i ->
        insns[i].takeIf { it.opcode == Opcode.NEW_INSTANCE }?.getReference<TypeReference>()?.type
    }.distinct().singleOrNull { type ->
        resolveClass(type)?.methods?.any { m ->
            m.name == "<init>" && m.parameterTypes.map(CharSequence::toString) == POPOVER_ROW_CTOR_PARAMS
        } == true
    } ?: return Result.failure(IllegalStateException("popover row class not found"))
    val popoverRowCtor = resolveClass(popoverRowType)!!.methods.single { m ->
        m.name == "<init>" && m.parameterTypes.map(CharSequence::toString) == POPOVER_ROW_CTOR_PARAMS
    }

    // Branch 2: TuxActionSheet fallback.
    val sheetInsertIdx = (popoverInsertIdx + 1 until insns.size).singleOrNull { i ->
        insns[i].opcode == Opcode.INVOKE_VIRTUAL &&
            insns[i].getReference<MethodReference>()?.let { ref ->
                ref.returnType == "V" && ref.parameterTypes.map(CharSequence::toString) == listOf(LIST)
            } == true
    } ?: return Result.failure(IllegalStateException("action sheet list setter not unique"))
    val sheetListReg = (insns[sheetInsertIdx] as FiveRegisterInstruction).registerD

    val sheetActivityIdx = (sheetInsertIdx + 1 until insns.size).singleOrNull { i ->
        insns[i].opcode == Opcode.INVOKE_VIRTUAL &&
            insns[i].getReference<MethodReference>()?.name == "getSupportFragmentManager"
    } ?: return Result.failure(IllegalStateException("getSupportFragmentManager call not found"))
    val sheetActivityReg = (insns[sheetActivityIdx] as FiveRegisterInstruction).registerC

    val sheetRowCandidates = (popoverInsertIdx + 1 until sheetInsertIdx).mapNotNull { i ->
        insns[i].takeIf { it.opcode == Opcode.NEW_INSTANCE }?.getReference<TypeReference>()?.type
    }.distinct().mapNotNull { type ->
        val rowCls = resolveClass(type) ?: return@mapNotNull null
        val superCls = rowCls.superclass?.let(resolveClass) ?: return@mapNotNull null
        val titleField = superCls.instanceFields.singleOrNull { it.type == STRING } ?: return@mapNotNull null
        val clickField = superCls.instanceFields.singleOrNull { it.type == ON_CLICK_LISTENER } ?: return@mapNotNull null
        val iconSetter = rowCls.methods.singleOrNull { m ->
            !AccessFlags.STATIC.isSet(m.accessFlags) &&
                m.returnType == "V" &&
                m.parameterTypes.map(CharSequence::toString) == listOf("I")
        } ?: return@mapNotNull null
        Triple(type, Triple(titleField, clickField, iconSetter), rowCls)
    }
    val (sheetRowType, sheetMembers, _) = sheetRowCandidates.singleOrNull()
        ?: return Result.failure(IllegalStateException("action sheet row class not unique (${sheetRowCandidates.size})"))
    val (sheetTitleField, sheetClickField, sheetIconSetter) = sheetMembers

    if (listOf(popoverActivityReg, popoverListReg, sheetActivityReg, sheetListReg).any { it > 15 }) {
        return Result.failure(IllegalStateException("unexpected high register in Inbox long-press menu"))
    }

    return Result.success(
        InboxLongPressMenuShape(
            infoType = infoType,
            infoConvField = infoConvField,
            convGetId = convGetId,
            popoverInsertIdx = popoverInsertIdx,
            popoverActivityReg = popoverActivityReg,
            popoverListReg = popoverListReg,
            popoverRowType = popoverRowType,
            popoverRowCtor = popoverRowCtor,
            sheetInsertIdx = sheetInsertIdx,
            sheetActivityReg = sheetActivityReg,
            sheetListReg = sheetListReg,
            sheetRowType = sheetRowType,
            sheetTitleField = sheetTitleField,
            sheetClickField = sheetClickField,
            sheetIconSetter = sheetIconSetter,
        ),
    )
}

/**
 * Helper to locate the four StreakData methods and the observer map on TikTok's streak repository
 * without hardcoding obfuscated names.
 */
internal data class StreakRepoShape(
    val rawRead: Method,
    val dbRead: Method,
    val publicRead: Method,
    val fallbackRead: Method,
    val broadcast: Method,
    val observersField: FieldReference,
    val observerMethod: MethodReference,
)

internal fun findStreakRepoShape(repoClass: ClassDef, dbRead: Method): Result<StreakRepoShape> {
    val stringToData = repoClass.methods.filter {
        AccessFlags.STATIC.isSet(it.accessFlags) &&
            it.returnType == STREAK_DATA &&
            it.parameterTypes.map(CharSequence::toString) == listOf(STRING)
    }
    val rawRead = stringToData.singleOrNull { candidate ->
        candidate != dbRead &&
            candidate.implementation?.instructions?.none { ins ->
                val ref = ins.getReference<MethodReference>() ?: return@none false
                ref.definingClass == repoClass.type &&
                    ref.returnType == STREAK_DATA &&
                    ref.parameterTypes.map(CharSequence::toString) == listOf(STRING)
            } == true
    } ?: return Result.failure(IllegalStateException("raw cache reader not found (${stringToData.size} candidates)"))

    val publicRead = stringToData.singleOrNull {
        it != rawRead && it != dbRead && it.containsString("im_nudge_streak")
    } ?: return Result.failure(IllegalStateException("public streak reader (im_nudge_streak) not found"))

    val fallbackRead = stringToData.singleOrNull { candidate ->
        candidate != rawRead && candidate != dbRead && candidate != publicRead &&
            candidate.callsMethod(rawRead) && candidate.callsMethod(dbRead)
    } ?: return Result.failure(IllegalStateException("fallback streak reader not found"))

    val broadcast = repoClass.methods.singleOrNull {
        AccessFlags.STATIC.isSet(it.accessFlags) &&
            it.returnType == "V" &&
            it.parameterTypes.map(CharSequence::toString) == listOf(STREAK_DATA, STRING)
    } ?: return Result.failure(IllegalStateException("static streak broadcast method not found"))

    val broadcastInsns = broadcast.implementation?.instructions?.toList()
        ?: return Result.failure(IllegalStateException("broadcast method has no body"))
    val observersField = broadcastInsns.firstNotNullOfOrNull { ins ->
        ins.takeIf { it.opcode == Opcode.SGET_OBJECT }
            ?.getReference<FieldReference>()
            ?.takeIf { it.definingClass == repoClass.type && it.type == WEAK_HASH_MAP }
    } ?: return Result.failure(IllegalStateException("observers WeakHashMap field not found"))

    val observerMethod = broadcastInsns.firstNotNullOfOrNull { ins ->
        ins.takeIf { it.opcode == Opcode.INVOKE_INTERFACE }
            ?.getReference<MethodReference>()
            ?.takeIf {
                it.returnType == "V" &&
                    it.parameterTypes.map(CharSequence::toString) == listOf(STREAK_DATA, STRING)
            }
    } ?: return Result.failure(IllegalStateException("observer notify method not found"))

    return Result.success(
        StreakRepoShape(rawRead, dbRead, publicRead, fallbackRead, broadcast, observersField, observerMethod),
    )
}

internal data class StreakHandlerShape(
    val convIdField: FieldReference,
    val createView: Method,
    val onClick: Method,
    val sceneField: FieldReference,
    val chatListConstant: FieldReference,
)

internal fun findStreakHandlerShape(
    handlerClass: ClassDef,
    bindMethod: Method,
    resolveClass: (String) -> ClassDef?,
): Result<StreakHandlerShape> {
    val bindInsns = bindMethod.implementation?.instructions?.toList()
        ?: return Result.failure(IllegalStateException("bind method has no body"))
    val convIdField = bindInsns.firstNotNullOfOrNull { ins ->
        ins.takeIf { it.opcode == Opcode.IPUT_OBJECT }
            ?.getReference<FieldReference>()
            ?.takeIf { it.definingClass == handlerClass.type && it.type == STRING }
    } ?: return Result.failure(IllegalStateException("handler convId field not found"))

    val createView = handlerClass.methods.singleOrNull { m ->
        !AccessFlags.STATIC.isSet(m.accessFlags) &&
            m.parameterTypes.isEmpty() &&
            m.returnType.startsWith("L") &&
            m.implementation?.instructions?.any {
                it.getReference<MethodReference>()?.let { ref ->
                    ref.definingClass == VIEW && ref.name == "setOnClickListener"
                } == true
            } == true
    } ?: return Result.failure(IllegalStateException("badge view creator method not found"))

    val onClick = handlerClass.methods.singleOrNull {
        !AccessFlags.STATIC.isSet(it.accessFlags) &&
            it.name == "onClick" &&
            it.returnType == "V" &&
            it.parameterTypes.map(CharSequence::toString) == listOf(VIEW)
    } ?: return Result.failure(IllegalStateException("handler onClick(View) not found"))

    val viewInsns = createView.implementation!!.instructions.toList()
    val chatPageIdx = viewInsns.indexOfFirst { ins ->
        ins.opcode == Opcode.SGET_OBJECT &&
            ins.getReference<FieldReference>()?.name == "CHAT_PAGE"
    }
    if (chatPageIdx < 1) {
        return Result.failure(IllegalStateException("CHAT_PAGE check not found in badge creator"))
    }
    val sceneField = viewInsns.subList(0, chatPageIdx).lastOrNull { ins ->
        ins.opcode == Opcode.IGET_OBJECT &&
            ins.getReference<FieldReference>()?.definingClass == handlerClass.type
    }?.getReference<FieldReference>()
        ?: return Result.failure(IllegalStateException("scene field not found in badge creator"))

    val sceneEnum = resolveClass(sceneField.type)
        ?: return Result.failure(IllegalStateException("scene enum ${sceneField.type} missing"))
    val chatListConstant = viewInsns[chatPageIdx].getReference<FieldReference>()?.let { chatPageRef ->
        sceneEnum.staticFields.singleOrNull {
            it.name == "CHAT_LIST" && it.type == chatPageRef.type
        }
    } ?: return Result.failure(IllegalStateException("CHAT_LIST enum constant not found on ${sceneField.type}"))

    return Result.success(StreakHandlerShape(convIdField, createView, onClick, sceneField, chatListConstant))
}

internal fun findSendMessageInsertIndex(method: Method): Result<Pair<Int, Int>> {
    val insns = method.implementation?.instructions?.toList()
        ?: return Result.failure(IllegalStateException("onSendMessage has no body"))
    val convCallIdx = insns.indexOfFirst {
        it.getReference<MethodReference>()?.let { ref ->
            ref.name == "getConversationId" && ref.returnType == STRING && ref.parameterTypes.isEmpty()
        } == true
    }
    if (convCallIdx < 0 || convCallIdx + 1 >= insns.size || insns[convCallIdx + 1].opcode != Opcode.MOVE_RESULT_OBJECT) {
        return Result.failure(IllegalStateException("getConversationId result missing"))
    }
    val convReg = (insns[convCallIdx + 1] as OneRegisterInstruction).registerA
    val statusCallIdx = insns.indexOfFirst {
        it.getReference<MethodReference>()?.let { ref ->
            ref.name == "getMsgStatus" && ref.returnType == "I" && ref.parameterTypes.isEmpty()
        } == true
    }
    if (statusCallIdx < 0) return Result.failure(IllegalStateException("getMsgStatus check missing"))
    val returnVoidIdx = (statusCallIdx until minOf(insns.size, statusCallIdx + 8))
        .firstOrNull { insns[it].opcode == Opcode.RETURN_VOID }
        ?: return Result.failure(IllegalStateException("early return after msgStatus check missing"))
    val insertAt = returnVoidIdx + 1
    if (insertAt >= insns.size) return Result.failure(IllegalStateException("onSendMessage ended too early"))
    return Result.success(insertAt to convReg)
}

internal fun findTitleBarConvIdAccess(titleBarClass: ClassDef, onViewCreated: Method): Result<Triple<FieldReference, MethodReference, MethodReference>> {
    val titleField = onViewCreated.implementation?.instructions
        ?.filter { it.opcode == Opcode.IPUT_OBJECT }
        ?.mapNotNull { it.getReference<FieldReference>() }
        ?.singleOrNull { it.definingClass == titleBarClass.type && it.type == TEXT_SWITCHER }
        ?: return Result.failure(IllegalStateException("title TextSwitcher field not found"))

    val convMethod = titleBarClass.methods.firstNotNullOfOrNull { method ->
        val insns = method.implementation?.instructions?.toList() ?: return@firstNotNullOfOrNull null
        val convIdx = insns.indexOfFirst {
            it.getReference<MethodReference>()?.let { ref ->
                ref.definingClass == SESSION_INFO &&
                    ref.name == "getConversationId" &&
                    ref.returnType == STRING &&
                    ref.parameterTypes.isEmpty()
            } == true
        }
        if (convIdx < 0) return@firstNotNullOfOrNull null
        val convRef = insns[convIdx].getReference<MethodReference>()!!
        val sessionGetter = insns.subList(0, convIdx).lastOrNull { ins ->
            ins.opcode == Opcode.INVOKE_VIRTUAL &&
                ins.getReference<MethodReference>()?.let { ref ->
                    ref.definingClass == titleBarClass.type && ref.parameterTypes.isEmpty() && ref.returnType.startsWith("L")
                } == true
        }?.getReference<MethodReference>() ?: return@firstNotNullOfOrNull null
        Triple(titleField, sessionGetter, convRef)
    } ?: return Result.failure(IllegalStateException("SessionInfo.getConversationId lookup not found"))

    return Result.success(convMethod)
}

private fun MutableClass.replaceStub(name: String, parameters: List<String>, returnType: String, registerCount: Int, smali: String) {
    val stub = methods.singleOrNull {
        it.name == name && it.returnType == returnType &&
            it.parameterTypes.map(CharSequence::toString) == parameters
    } ?: throw PatchException("$STREAK_PATCH_NAME: extension stub $name not found.")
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

private fun verifyStreakDataSchema(streakDataClass: ClassDef) {
    val ctor = streakDataClass.methods.singleOrNull {
        it.name == "<init>" &&
            it.parameterTypes.map(CharSequence::toString) == STREAK_DATA_CTOR_PARAMS
    } ?: throw PatchException("$STREAK_PATCH_NAME: StreakData constructor schema changed.")
    val required = listOf(
        "convType", "convId", "serverMsgId", "timeZoneId",
        "activeStart", "activeBefore", "endAt", "remindAt",
        "streak", "userStreak", "restoreAvailableTime", "remainRestoreCnt",
        "totalRestoreCntThisWindow", "cmdType", "level", "dayBeginArray",
        "createTime", "logId", "uuid", "version", "source", "msgScene",
    )
    val present = streakDataClass.instanceFields.map { it.name }.toSet()
    val missing = required.filterNot { it in present }
    if (missing.isNotEmpty() || ctor.returnType != "V") {
        throw PatchException("$STREAK_PATCH_NAME: StreakData missing fields: $missing")
    }
}

private fun hookReturnObjects(method: MutableMethod, convIdParamRegister: String) {
    val returns = method.implementation!!.instructions.withIndex()
        .filter { it.value.opcode == Opcode.RETURN_OBJECT }
        .map { it.index to (it.value as OneRegisterInstruction).registerA }
        .toList()
    if (returns.isEmpty()) {
        throw PatchException("$STREAK_PATCH_NAME: ${method.name} has no return-object sites.")
    }
    for ((index, reg) in returns.asReversed()) {
        val regName = "v$reg"
        val invoke = if (reg <= 15 && method.implementation!!.registerCount <= 16) {
            "invoke-static { $convIdParamRegister, $regName }, $LOCAL_STREAKS->apply($STRING$OBJECT)$OBJECT"
        } else {
            // Fall back to copying into scratch registers only if needed (0Fxu getters have <= 10 regs).
            throw PatchException("$STREAK_PATCH_NAME: unexpected high register v$reg in ${method.name}.")
        }
        method.addInstructionsAtControlFlowLabel(
            index,
            """
                $invoke
                move-result-object $regName
                check-cast $regName, $STREAK_DATA
            """,
        )
    }
}

private fun guardAnalyticsByConvId(method: MutableMethod, convIdParam: String) {
    method.addInstructionsWithLabels(
        0,
        """
            invoke-static/range { $convIdParam .. $convIdParam }, $LOCAL_STREAKS->hasOverride($STRING)Z
            move-result v0
            if-eqz v0, :proceed
            return-void
            :proceed
        """,
    )
}

@Suppress("unused")
val localStreaksPatch = bytecodePatch(
    name = "Yerel seri düzenleyici",
    description = "Gelen Kutusu'nda bir sohbete uzun basarak, mevcut seri rozetine dokunarak veya sohbet adına uzun basarak yalnızca bu cihazda görünen özel seri günü ve rozet seviyesi ayarlamanı sağlar. Hiç serisi olmayan sohbetlerde de seri varmış gibi açılabilir; TikTok sunucularına veya analitiklere gönderilmez. Mesaj yazdığın günlerde günde en fazla +1 artar, yazmadığın günlerde sabit kalır.",
) {
    category("Gelen Kutusu")
    dependsOn(settingsPatch, sharedExtensionPatch)

    compatibleWith(*AppCompatibilities.tiktok())

    execute {
        val streakDataClass = classDefByOrNull(STREAK_DATA)
            ?: throw PatchException("$STREAK_PATCH_NAME: StreakData class not found.")
        verifyStreakDataSchema(streakDataClass)

        val dbRead = StreakRepoFallbackFingerprint.method
        val repoClass = classDefBy(dbRead.definingClass)
        val repo = findStreakRepoShape(repoClass, dbRead).getOrElse {
            throw PatchException("$STREAK_PATCH_NAME: ${it.message}")
        }

        val analyticsShow = StreakBadgeShowAnalyticsFingerprint.method
        val analyticsClass = classDefBy(analyticsShow.definingClass)
        val analyticsUpdate = analyticsClass.methods.singleOrNull {
            !AccessFlags.STATIC.isSet(it.accessFlags) &&
                it.returnType == "V" &&
                it.parameterTypes.map(CharSequence::toString) == listOf(STREAK_DATA, STRING)
        } ?: throw PatchException("$STREAK_PATCH_NAME: analytics observer uG1 not found.")
        val analyticsPanel = analyticsClass.methods.singleOrNull {
            AccessFlags.STATIC.isSet(it.accessFlags) &&
                it.returnType == "V" &&
                it.parameterTypes.firstOrNull()?.toString() == STRING &&
                it.containsString("streak_panel_show")
        }

        val bindMethod = StreakHandlerBindFingerprint.method
        val handlerClass = classDefBy(bindMethod.definingClass)
        val handler = findStreakHandlerShape(handlerClass, bindMethod) { classDefByOrNull(it) }.getOrElse {
            throw PatchException("$STREAK_PATCH_NAME: ${it.message}")
        }

        val sendMethod = StreakOnSendMessageFingerprint.method
        val (sendInsertAt, sendConvReg) = findSendMessageInsertIndex(sendMethod).getOrElse {
            throw PatchException("$STREAK_PATCH_NAME: ${it.message}")
        }

        val titleBarOnViewCreated = TitleBarOnViewCreatedFingerprint.method
        val titleBarClass = classDefBy(titleBarOnViewCreated.definingClass)
        val (titleField, sessionGetter, convIdGetter) = findTitleBarConvIdAccess(titleBarClass, titleBarOnViewCreated).getOrElse {
            throw PatchException("$STREAK_PATCH_NAME: ${it.message}")
        }

        val milestoneLoader = StreakMilestoneConfigLoaderFingerprint.method
        val milestoneClass = classDefBy(milestoneLoader.definingClass)
        val milestoneSingleton = milestoneClass.staticFields.singleOrNull { it.type == milestoneClass.type }
            ?: throw PatchException("$STREAK_PATCH_NAME: milestone config singleton field not found.")
        val milestoneGetter = milestoneClass.methods.singleOrNull {
            !AccessFlags.STATIC.isSet(it.accessFlags) &&
                it.returnType == STREAK_MILESTONE_CONF &&
                it.parameterTypes.isEmpty()
        } ?: throw PatchException("$STREAK_PATCH_NAME: milestone config getter not found.")

        val longPressMenu = InboxLongPressMenuFingerprint.method
        val menuShape = findInboxLongPressMenuShape(longPressMenu) { classDefByOrNull(it) }.getOrElse {
            throw PatchException("$STREAK_PATCH_NAME: ${it.message}")
        }

        // 1. Fill LocalStreaks native bridge stubs (no hardcoded obfuscated names in extension Java).
        val ext = mutableClassDefBy(LOCAL_STREAKS)
        ext.replaceStub(
            "readRawStreakData", listOf(STRING), OBJECT, 2,
            """
                invoke-static { p0 }, ${repo.rawRead.descriptor()}
                move-result-object v0
                return-object v0
            """,
        )
        ext.replaceStub(
            "notifyStreakObservers", listOf(STRING, OBJECT), "V", 6,
            """
                if-eqz p1, :done
                sget-object v0, ${repo.observersField}
                invoke-static { v0 }, $LOCAL_STREAKS->snapshotObservers($WEAK_HASH_MAP)Ljava/util/List;
                move-result-object v0
                invoke-interface { v0 }, Ljava/util/List;->iterator()Ljava/util/Iterator;
                move-result-object v0
                check-cast p1, $STREAK_DATA
                :loop
                invoke-interface { v0 }, Ljava/util/Iterator;->hasNext()Z
                move-result v1
                if-eqz v1, :done
                invoke-interface { v0 }, Ljava/util/Iterator;->next()Ljava/lang/Object;
                move-result-object v1
                if-eqz v1, :loop
                instance-of v2, v1, ${analyticsClass.type}
                if-nez v2, :loop
                instance-of v2, v1, ${repo.observerMethod.definingClass}
                if-eqz v2, :loop
                check-cast v1, ${repo.observerMethod.definingClass}
                invoke-interface { v1, p1, p0 }, ${repo.observerMethod.descriptor()}
                goto :loop
                :done
                return-void
            """,
        )
        ext.replaceStub(
            "readHandlerConvId", listOf(OBJECT), STRING, 2,
            """
                instance-of v0, p0, ${handlerClass.type}
                if-eqz v0, :none
                check-cast p0, ${handlerClass.type}
                iget-object v0, p0, ${handler.convIdField}
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceStub(
            "readTitleBarConvId", listOf(OBJECT), STRING, 2,
            """
                instance-of v0, p0, ${titleBarClass.type}
                if-eqz v0, :none
                check-cast p0, ${titleBarClass.type}
                invoke-virtual { p0 }, ${sessionGetter.descriptor()}
                move-result-object v0
                if-eqz v0, :none
                invoke-virtual { v0 }, ${convIdGetter.descriptor()}
                move-result-object v0
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceStub(
            "readMilestoneConfig", emptyList(), OBJECT, 1,
            """
                sget-object v0, $milestoneSingleton
                if-eqz v0, :none
                invoke-virtual { v0 }, ${milestoneGetter.descriptor()}
                move-result-object v0
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceStub(
            "readLongPressConvId", listOf(OBJECT), STRING, 3,
            """
                instance-of v0, p0, ${menuShape.infoType}
                if-eqz v0, :none
                check-cast p0, ${menuShape.infoType}
                iget-object v0, p0, ${menuShape.infoConvField}
                instance-of v1, v0, $CONVERSATION
                if-eqz v1, :none
                check-cast v0, $CONVERSATION
                invoke-virtual { v0 }, ${menuShape.convGetId.descriptor()}
                move-result-object v0
                return-object v0
                :none
                const/4 v0, 0x0
                return-object v0
            """,
        )
        ext.replaceStub(
            "buildPopoverMenuRow", listOf(STRING, "I", OBJECT), OBJECT, 14,
            """
                new-instance v0, ${menuShape.popoverRowType}
                move-object v1, p0
                check-cast p2, $FUNCTION0
                move-object v2, p2
                move v3, p1
                const/4 v4, 0x0
                const/4 v5, 0x0
                const/4 v6, 0x0
                const/4 v7, 0x0
                const/4 v8, 0x0
                const/4 v9, 0x0
                const/4 v10, 0x0
                invoke-direct/range { v0 .. v10 }, ${menuShape.popoverRowCtor.descriptor()}
                return-object v0
            """,
        )
        ext.replaceStub(
            "buildActionSheetMenuRow", listOf(STRING, "I", ON_CLICK_LISTENER), OBJECT, 4,
            """
                new-instance v0, ${menuShape.sheetRowType}
                invoke-direct { v0 }, ${menuShape.sheetRowType}-><init>()V
                iput-object p0, v0, ${menuShape.sheetTitleField}
                iput-object p2, v0, ${menuShape.sheetClickField}
                if-lez p1, :no_icon
                invoke-virtual { v0, p1 }, ${menuShape.sheetIconSetter.descriptor()}
                :no_icon
                return-object v0
            """,
        )

        // 2. Hook repository read & broadcast methods (leaving rawRead untouched).
        val mutableRepo = mutableClassDefBy(repoClass.type)
        val mutablePublicRead = mutableRepo.methods.single {
            it.name == repo.publicRead.name && it.parameterTypes == repo.publicRead.parameterTypes &&
                it.returnType == repo.publicRead.returnType
        }
        val mutableFallbackRead = mutableRepo.methods.single {
            it.name == repo.fallbackRead.name && it.parameterTypes == repo.fallbackRead.parameterTypes &&
                it.returnType == repo.fallbackRead.returnType
        }
        val mutableBroadcast = mutableRepo.methods.single {
            it.name == repo.broadcast.name && it.parameterTypes == repo.broadcast.parameterTypes &&
                it.returnType == repo.broadcast.returnType
        }
        hookReturnObjects(mutablePublicRead, "p0")
        hookReturnObjects(mutableFallbackRead, "p0")
        mutableBroadcast.addInstructions(
            0,
            """
                invoke-static { p1, p0 }, $LOCAL_STREAKS->apply($STRING$OBJECT)$OBJECT
                move-result-object p0
                check-cast p0, $STREAK_DATA
            """,
        )

        // 3. Guard TikTok streak analytics so spoofed counts are never logged/reported.
        val mutableAnalytics = mutableClassDefBy(analyticsClass.type)
        val mutableAnalyticsShow = mutableAnalytics.methods.single {
            it.name == analyticsShow.name && it.parameterTypes == analyticsShow.parameterTypes
        }
        val mutableAnalyticsUpdate = mutableAnalytics.methods.single {
            it.name == analyticsUpdate.name && it.parameterTypes == analyticsUpdate.parameterTypes
        }
        guardAnalyticsByConvId(mutableAnalyticsShow, "p0")
        guardAnalyticsByConvId(mutableAnalyticsUpdate, "p2")
        if (analyticsPanel != null) {
            val mutableAnalyticsPanel = mutableAnalytics.methods.single {
                it.name == analyticsPanel.name && it.parameterTypes == analyticsPanel.parameterTypes
            }
            guardAnalyticsByConvId(mutableAnalyticsPanel, "p0")
        }

        // 4. Intercept streak badge tap (chat page) & make inbox badges tappable.
        val mutableHandler = mutableClassDefBy(handlerClass.type)
        val mutableOnClick = mutableHandler.methods.single {
            it.name == handler.onClick.name && it.parameterTypes == handler.onClick.parameterTypes
        }
        mutableOnClick.addInstructionsWithLabels(
            0,
            """
                invoke-static/range { p0 .. p1 }, $LOCAL_STREAKS->interceptBadgeClick($OBJECT$VIEW)Z
                move-result v0
                if-eqz v0, :proceed
                return-void
                :proceed
            """,
        )
        val mutableCreateView = mutableHandler.methods.single {
            it.name == handler.createView.name && it.parameterTypes == handler.createView.parameterTypes
        }
        val returnSites = mutableCreateView.implementation!!.instructions.withIndex()
            .filter { it.value.opcode == Opcode.RETURN_OBJECT }
            .map { it.index to (it.value as OneRegisterInstruction).registerA }
            .toList()
        val lastReturn = returnSites.maxByOrNull { it.first }
            ?: throw PatchException("$STREAK_PATCH_NAME: badge creator has no return-object.")
        mutableCreateView.addInstructionsAtControlFlowLabel(
            lastReturn.first,
            """
                iget-object v0, p0, ${handler.sceneField}
                sget-object v1, ${handler.chatListConstant}
                if-ne v0, v1, :not_chat_list
                const/4 v0, 0x1
                goto :attach_badge
                :not_chat_list
                const/4 v0, 0x0
                :attach_badge
                invoke-static { p0, v${lastReturn.second}, v0 }, $LOCAL_STREAKS->attachBadgeView($OBJECT${VIEW}Z)V
            """,
        )

        // 5. Increment synthetic/no-real-streak chats (+1 max once per day) when sending succeeds.
        sendMethod.addInstruction(
            sendInsertAt,
            "invoke-static { v$sendConvReg }, $LOCAL_STREAKS->onMessageSent($STRING)V",
        )

        // 6. Long-press chat title name to edit or enable a streak even when none exists.
        val titleReturns = titleBarOnViewCreated.implementation!!.instructions.withIndex()
            .filter { it.value.opcode == Opcode.RETURN_VOID }
            .map { it.index }
            .toList()
        if (titleReturns.size != 1) {
            throw PatchException("$STREAK_PATCH_NAME: title bar onViewCreated has ${titleReturns.size} returns.")
        }
        titleBarOnViewCreated.addInstructionsAtControlFlowLabel(
            titleReturns.single(),
            """
                iget-object v0, p0, $titleField
                invoke-static { p0, v0 }, $LOCAL_STREAKS->attachTitleBar($OBJECT$VIEW)V
            """,
        )

        // 7. Add "Edit local streak" directly to the Inbox chat row long-press menu (popover & sheet).
        // Insert bottom-to-top so earlier instruction indices stay valid.
        longPressMenu.addInstructionsAtControlFlowLabel(
            menuShape.sheetInsertIdx,
            "invoke-static { v${menuShape.sheetActivityReg}, v${menuShape.sheetListReg} }, $LOCAL_STREAKS->appendActionSheetRow($CONTEXT$LIST)V",
        )
        longPressMenu.addInstructionsAtControlFlowLabel(
            menuShape.popoverInsertIdx,
            "invoke-static { v${menuShape.popoverActivityReg}, v${menuShape.popoverListReg} }, $LOCAL_STREAKS->appendPopoverRow($CONTEXT$LIST)V",
        )
        longPressMenu.addInstructions(
            0,
            "invoke-static/range { p1 .. p1 }, $LOCAL_STREAKS->captureLongPress($OBJECT)V",
        )

        SettingsStatusLoadFingerprint.method.addInstruction(
            0,
            "invoke-static {}, Lapp/morphe/extension/tiktok/settings/SettingsStatus;->enableLocalStreaks()V",
        )
    }
}
