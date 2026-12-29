package io.github.usermanegermane.secretspace.ui

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/**
 * What the keyboard is told about every field of the app (5.4.0): do not
 * learn from it, suggest nothing and correct nothing. Recovery words, the
 * Secret Key and notes would otherwise end up in the keyboard's dictionary,
 * which some keyboards keep on their maker's servers. It is a request: a
 * keyboard can ignore it.
 */
object PrivateInput {
    fun options(imeOptions: Int): Int = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

    fun type(inputType: Int): Int =
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) inputType
        else (inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) and
            (InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE).inv()
}

/** The text fields in ``content`` tell the keyboard [PrivateInput]. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PrivateKeyboard(content: @Composable () -> Unit) = InterceptPlatformTextInput({ request, next ->
    next.startInputMethod(PlatformTextInputMethodRequest { info ->
        request.createInputConnection(info).also {
            info.imeOptions = PrivateInput.options(info.imeOptions)
            info.inputType = PrivateInput.type(info.inputType)
        }
    })
}, content)
