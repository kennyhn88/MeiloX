package com.ljyh.mei.ui.component.utils

import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioAlertFieldGroup
import io.github.neoruaa.glasmio.ui.GlasmioAlertTextField
import io.github.neoruaa.glasmio.core.LocalGlassColors


@Composable
fun AlertDialogInput(
    showDialog: Boolean,
    title: String,
    label:String,
    secure: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var inputText by remember(showDialog) { mutableStateOf(TextFieldValue()) }
    var submitted by remember(showDialog) { mutableStateOf(false) }

    GlasmioAlertDialog(
        visible = showDialog,
        onDismissRequest = onDismiss,
        title = title,
        buttons = listOf(
            GlasmioAlertButtonSpec(
                label = stringResource(android.R.string.cancel),
                onClick = onDismiss,
                role = GlasmioAlertButtonRole.Cancel,
            ),
            GlasmioAlertButtonSpec(
                label = stringResource(android.R.string.ok),
                onClick = {
                    if (showDialog && !submitted) {
                        submitted = true
                        onConfirm(inputText.text)
                        onDismiss()
                    }
                },
            ),
        ),
    ) {
        GlasmioAlertFieldGroup {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(LocalGlassColors.current.separator),
            )
            if (secure) {
                BasicTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                    decorationBox = { innerTextField ->
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                            if (inputText.text.isEmpty()) Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge)
                            innerTextField()
                        }
                    },
                )
            } else {
                GlasmioAlertTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = label,
                )
            }
        }
    }
}

/** Keeps an alert's last payload available while its controlled window fades out. */
@Composable
internal fun <T : Any> rememberAlertContent(value: T?): T? {
    var retained by remember { mutableStateOf(value) }
    SideEffect { if (value != null) retained = value }
    return value ?: retained
}
