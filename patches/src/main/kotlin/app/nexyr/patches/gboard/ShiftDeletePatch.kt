package app.nexyr.patches.gboard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel

private const val SHIFT_DELETE = "Lapp/nexyr/extension/gboard/ShiftDelete;"

@Suppress("unused")
val shiftDeletePatch = bytecodePatch(
    name = "Shift + delete deletes a word",
    description = "While Shift is held, the delete key deletes the word before the cursor (or the selected text) " +
        "instead of one letter, and keeps deleting words while held. Shift stays as it was. Can be turned off on the " +
        "\"nexyr patches\" page in Gboard's settings.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    dependsOn(gboardExtensionPatch, settingsPatch)

    execute {
        setConstant(SHIFT_DELETE, "applied", 1)

        // Every touch on the keyboard goes through its view's touch dispatch first.
        mutableClassDefBy(SOFT_KEYBOARD_VIEW).methods.singleOrNull {
            it.name == "dispatchTouchEvent" && it.implementation != null &&
                it.parameterTypes.map(CharSequence::toString) == listOf("Landroid/view/MotionEvent;")
        }?.apply {
            addInstructionsWithLabels(
                0,
                """
                    invoke-static/range {p0 .. p1}, $SHIFT_DELETE->onKeyboardTouch(Landroid/view/View;Landroid/view/MotionEvent;)Landroid/view/MotionEvent;
                    move-result-object p1
                    if-nez p1, :dispatch
                    const/4 v0, 0x1
                    return v0
                """,
                ExternalLabel("dispatch", getInstruction(0)),
            )
        } ?: throw PatchException("Keyboard touch dispatch not found")
    }
}
