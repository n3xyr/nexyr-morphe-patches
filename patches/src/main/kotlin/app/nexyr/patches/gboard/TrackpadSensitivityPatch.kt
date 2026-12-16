package app.nexyr.patches.gboard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.intSliderOption
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val TUNING = "Lapp/nexyr/extension/gboard/TrackpadTuning;"

/** A double flag and a long flag of the trackpad: their definitions show Gboard's flag factories. */
private const val DOUBLE_FLAG = "free_cursor_horizontal_distance_mm_per_step"
private const val LONG_FLAG = "free_cursor_trigger_maintenance_duration_millisec"

@Suppress("unused")
val trackpadSensitivityPatch = bytecodePatch(
    name = "Trackpad sensitivity",
    description = "Changes how fast the cursor trackpad (long press on the space bar) moves the cursor, and how far " +
        "the finger goes before the cursor starts moving or before a swipe on the space bar opens the trackpad.",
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
        "Finger travel before the cursor starts moving, and before a swipe on the space bar opens the trackpad, " +
            "in percent of Gboard's (100).",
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
    }
}
