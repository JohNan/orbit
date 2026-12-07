package com.johnan.orbit.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.johnan.orbit.ui.theme.AccentGreen
import com.johnan.orbit.ui.theme.BorderDark
import com.johnan.orbit.ui.theme.SurfaceDark
import com.johnan.orbit.ui.theme.SurfaceVariantDark
import com.johnan.orbit.ui.theme.TextPrimaryDark
import com.johnan.orbit.ui.theme.TextSecondaryDark

/**
 * Dialog to confirm and edit multi-line or dangerous text before pasting into the terminal.
 */
@Composable
fun PasteConfirmDialog(
    textToPaste: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var editableText by remember(textToPaste) { mutableStateOf(textToPaste) }
    val focusManager = LocalFocusManager.current
    val view = LocalView.current

    SideEffect {
        view.filterTouchesWhenObscured = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        containerColor = SurfaceDark,
        titleContentColor = TextPrimaryDark,
        textContentColor = TextSecondaryDark,
        icon = {
            Icon(
                imageVector = Icons.Default.ContentPaste,
                contentDescription = "Paste",
                tint = AccentGreen,
            )
        },
        title = {
            Text(
                text = "Confirm Paste",
                fontSize = 18.sp,
                color = TextPrimaryDark,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "You are about to paste multi-line content into the terminal. Review or edit before sending:",
                    fontSize = 13.sp,
                    color = TextSecondaryDark,
                )

                OutlinedTextField(
                    value = editableText,
                    onValueChange = { editableText = it },
                    label = { Text("Content to Paste", color = TextSecondaryDark) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp),
                    textStyle =
                        TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = TextPrimaryDark,
                        ),
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AccentGreen,
                            unfocusedBorderColor = BorderDark,
                            focusedContainerColor = SurfaceVariantDark,
                            unfocusedContainerColor = SurfaceVariantDark,
                            cursorColor = AccentGreen,
                        ),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            autoCorrect = false,
                            imeAction = ImeAction.Done,
                        ),
                    keyboardActions =
                        KeyboardActions(
                            onDone = { focusManager.clearFocus() },
                        ),
                    trailingIcon = {
                        if (editableText.isNotEmpty()) {
                            IconButton(onClick = { editableText = "" }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Clear content",
                                    tint = TextSecondaryDark,
                                )
                            }
                        }
                    },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(editableText) },
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = AccentGreen,
                        contentColor = Color.White,
                    ),
            ) {
                Text("Paste")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
            ) {
                Text("Cancel", color = TextSecondaryDark)
            }
        },
    )
}
