package app.nexyr.patches.gboard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.booleanOption
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.intSliderOption
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val TUNING = "Lapp/nexyr/extension/gboard/TrackpadTuning;"
private const val TRIGGER_HANDLER =
    "Lcom/google/android/libraries/inputmethod/freecursor/TriggerFreeCursorMotionEventHandler;"
private const val POINT_F = "Landroid/graphics/PointF;"
private const val SOFT_KEYBOARD_VIEW = "Lcom/google/android/libraries/inputmethod/widgets/SoftKeyboardView;"

/** A double flag and a long flag of the trackpad: their definitions show Gboard's flag factories. */
private const val DOUBLE_FLAG = "free_cursor_horizontal_distance_mm_per_step"
private const val LONG_FLAG = "free_cursor_trigger_maintenance_duration_millisec"

@Suppress("unused")
val trackpadSensitivityPatch = bytecodePatch(
    name = "Trackpad sensitivity",
    description = "Changes how fast the cursor trackpad moves the cursor, how far the finger goes before the cursor " +
        "starts moving, and opens the trackpad from a swipe after a set distance instead of a delay, from any key " +
        "(this one stops glide typing: see its option).",
    default = true,
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    dependsOn(gboardExtensionPatch)

    val speed = intSliderOption(
        "speed", 20, 200, 60, 5,
        "Cursor speed",
        "Cursor speed in percent of Gboard's (100). Lower moves the cursor less for the same finger movement.",
    )
    val start = intSliderOption(
        "start", 10, 100, 40, 5,
        "Start distance",
        "Finger travel before the cursor starts moving, in percent of Gboard's (100).",
    )
    val acceleration = intSliderOption(
        "acceleration", 0, 100, 100, 10,
        "Acceleration",
        "How much faster the cursor goes when the finger moves fast, in percent of Gboard's (100: up to 3 times " +
            "faster). 0: the cursor always follows the finger at the same speed.",
    )
    val activation = intSliderOption(
        "activationDistance", 0, 10, 3, 1,
        "Activation distance",
        "Finger travel in mm on the space bar that opens the trackpad, with no waiting time. " +
            "0 keeps Gboard's rule: the finger has to keep moving for about 150 ms.",
    )
    val anyKey = booleanOption(
        key = "anyKey",
        default = true,
        title = "Start from any key",
        description = "A swipe that starts on any key but Shift opens the trackpad, not only one on the space bar, " +
            "the arrows or delete.\n\n" +
            "⚠ Warning: with this on, glide typing (writing words by sliding the finger over the letters) " +
            "no longer works: the slide opens the trackpad instead.",
    )

    execute {
        // Gboard defines each flag with a factory call in a static initializer: "name", default.
        fun definesFlag(method: com.android.tools.smali.dexlib2.iface.Method) =
            method.name == "<clinit>" && method.implementation?.instructions?.any {
                ((it as? ReferenceInstruction)?.reference as? StringReference)?.string == DOUBLE_FLAG
            } == true
        val init = classDefByStrings(DOUBLE_FLAG).flatMap { it.methods }.singleOrNull(::definesFlag)
            ?: throw PatchException("Trackpad flags not found")
        val instructions = init.implementation!!.instructions.toList()

        fun factoryAfter(flag: String): MethodReference {
            val at = instructions.indexOfFirst {
                ((it as? ReferenceInstruction)?.reference as? StringReference)?.string == flag
            }
            if (at < 0) throw PatchException("Flag $flag not found")
            return instructions.drop(at).firstNotNullOfOrNull {
                if (it.opcode == Opcode.INVOKE_STATIC || it.opcode == Opcode.INVOKE_STATIC_RANGE) {
                    (it as ReferenceInstruction).reference as MethodReference
                } else {
                    null
                }
            } ?: throw PatchException("Factory of flag $flag not found")
        }

        fun hookFactory(ref: MethodReference, type: String, hook: String) {
            val params = ref.parameterTypes.map(CharSequence::toString)
            if (params != listOf("Ljava/lang/String;", type)) {
                throw PatchException("Unexpected flag factory ${ref.name}$params")
            }
            mutableClassDefBy(ref.definingClass).methods.single {
                it.name == ref.name && it.returnType == ref.returnType &&
                    it.parameterTypes.map(CharSequence::toString) == params
            }.addInstructions(
                0,
                """
                    invoke-static/range {p0 .. p2}, $TUNING->$hook(Ljava/lang/String;$type)$type
                    move-result-wide p1
                """,
            )
        }

        hookFactory(factoryAfter(DOUBLE_FLAG), "D", "doubleFlag")
        hookFactory(factoryAfter(LONG_FLAG), "J", "longFlag")

        // The picked values, in place of the extension's defaults.
        val tuning = mutableClassDefBy(TUNING)
        fun setPercent(method: String, value: Int) {
            tuning.methods.single { it.name == method }.replaceInstruction(0, "const/16 v0, $value")
        }
        setPercent("speedPercent", speed.value ?: 100)
        setPercent("startPercent", start.value ?: 100)
        setPercent("accelerationPercent", acceleration.value ?: 100)
        setPercent("activationDistanceMm", activation.value ?: 0)
        setPercent("anyKey", if (anyKey.value == true) 1 else 0)

        // The swipe trigger (opens the trackpad from a swipe on the space bar, delete or arrows) has two
        // states: idle until a finger goes down on one of those keys, then armed for that finger.
        fun touchHandler(type: String) = mutableClassDefBy(type).methods.filter {
            it.parameterTypes.map(CharSequence::toString) == listOf("Landroid/view/MotionEvent;") &&
                it.returnType.startsWith("L") && it.implementation != null
        }.let { if (it.size != 1) throw PatchException("Swipe trigger $type: ${it.size} touch handlers") else it[0] }

        val armed = classDefBy { cd ->
            cd.methods.any { m ->
                m.name == "<init>" && m.parameterTypes.map(CharSequence::toString).let {
                    it.firstOrNull() == TRIGGER_HANDLER && POINT_F in it
                }
            }
        }
        val idle = classDefBy { cd ->
            cd.methods.any { m ->
                m.name == "<init>" && m.parameterTypes.map(CharSequence::toString) == listOf(TRIGGER_HANDLER)
            } && cd.methods.any { m ->
                m.parameterTypes.map(CharSequence::toString) == listOf("Landroid/view/MotionEvent;") &&
                    m.implementation?.instructions?.any {
                        it.opcode == Opcode.NEW_INSTANCE &&
                            ((it as ReferenceInstruction).reference as TypeReference).type == armed.type
                    } == true
            }
        }

        val idleHandler = touchHandler(idle.type)
        // Idle: the keys a swipe may start on are Gboard's set of key codes (space, arrows): any key with the option.
        val idleInstructions = idleHandler.implementation!!.instructions.toList()
        val keyView = idleInstructions.indexOfFirst {
            it.opcode == Opcode.INVOKE_VIRTUAL && ((it as ReferenceInstruction).reference as MethodReference).let { m ->
                m.definingClass == SOFT_KEYBOARD_VIEW && m.returnType == "Landroid/view/View;" &&
                    m.parameterTypes.map(CharSequence::toString) == listOf("Landroid/view/MotionEvent;", "I")
            }
        }
        val keySet = idleInstructions.indexOfFirst {
            it.opcode == Opcode.SGET_OBJECT && ((it as ReferenceInstruction).reference as FieldReference).let { f ->
                f.definingClass == TRIGGER_HANDLER && f.type == "Ljava/util/Set;"
            }
        }
        if (keyView < 0 || keySet < keyView ||
            idleInstructions[keyView + 1].opcode != Opcode.MOVE_RESULT_OBJECT ||
            idleInstructions[keySet + 1].opcode != Opcode.INVOKE_STATIC ||
            idleInstructions[keySet + 2].opcode != Opcode.MOVE_RESULT
        ) throw PatchException("Swipe trigger: start keys not found")
        val viewRegister = (idleInstructions[keyView + 1] as OneRegisterInstruction).registerA
        val allowedRegister = (idleInstructions[keySet + 2] as OneRegisterInstruction).registerA
        idleHandler.addInstructions(
            keySet + 3,
            """
                invoke-static {v$allowedRegister, v$viewRegister}, $TUNING->startKey(ZLandroid/view/View;)Z
                move-result v$allowedRegister
            """,
        )

        // Idle: a finger landing on a key while another one holds Shift arms it too.
        idleHandler.addInstructions(
            0,
            """
                move-object/from16 v0, p1
                invoke-static {v0}, $TUNING->triggerDownEvent(Landroid/view/MotionEvent;)Landroid/view/MotionEvent;
                move-result-object v0
                move-object/from16 p1, v0
            """,
        )

        // Armed: follows its finger alone, and opens the trackpad once that finger went the distance.
        val startField = armed.fields.singleOrNull { it.type == POINT_F }
            ?: throw PatchException("Swipe trigger: start point not found")
        val armedHandler = touchHandler(armed.type)
        val armedInstructions = armedHandler.implementation!!.instructions.toList()
        val getPointerId = armedInstructions.indexOfFirst {
            it.opcode == Opcode.INVOKE_VIRTUAL &&
                ((it as ReferenceInstruction).reference as MethodReference).name == "getPointerId"
        }
        val pointerField = armedInstructions.drop(getPointerId + 1).firstOrNull { it.opcode == Opcode.IGET }
            ?.let { (it as ReferenceInstruction).reference as FieldReference }
            ?.takeIf { getPointerId >= 0 && it.type == "I" && it.definingClass == armed.type }
            ?: throw PatchException("Swipe trigger: pointer id not found")
        armedHandler.addInstructions(
            0,
            """
                move-object/from16 v1, p0
                iget v2, v1, ${armed.type}->${pointerField.name}:I
                move-object/from16 v0, p1
                invoke-static {v0, v2}, $TUNING->triggerEvent(Landroid/view/MotionEvent;I)Landroid/view/MotionEvent;
                move-result-object v0
                move-object/from16 p1, v0
                iget-object v2, v1, ${armed.type}->${startField.name}:$POINT_F
                invoke-static {v2, v0}, $TUNING->swipeTooShort(${POINT_F}Landroid/view/MotionEvent;)Z
                move-result v2
                if-eqz v2, :far_enough
                return-object p0
                :far_enough
                nop
            """,
        )
    }
}
