package com.johnan.orbit.ui.components

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.johnan.orbit.state.SettingsRepository
import com.johnan.orbit.ui.AgyUiSettings
import com.johnan.orbit.ui.ThemeOption
import com.johnan.orbit.ui.theme.AccentGreen
import com.johnan.orbit.ui.theme.BackgroundDark
import com.johnan.orbit.ui.theme.BorderDark
import com.johnan.orbit.ui.theme.SurfaceDark
import com.johnan.orbit.ui.theme.SurfaceVariantDark
import com.johnan.orbit.ui.theme.TextPrimaryDark
import com.johnan.orbit.ui.theme.TextSecondaryDark

/**
 * Settings Modal Dialog
 */
@Composable
fun SettingsModal(
    isOpen: Boolean,
    settings: AgyUiSettings,
    onClose: () -> Unit,
    onServerUrlChange: (String) -> Unit,
    onHttpBasicAuthChange: (String, String) -> Unit = { _, _ -> },
    onConnectionSettingsChange: ((String, String, String) -> Unit)? = null,
    onThemeChange: (ThemeOption) -> Unit,
    onFontSizeChange: (Float) -> Unit,
    onNotificationsToggle: (Boolean) -> Unit,
    onBackgroundMonitorToggle: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (!isOpen) return

    val permissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { _ -> }

    var serverUrlInput by remember(settings.serverUrl) { mutableStateOf(settings.serverUrl) }
    var basicUserInput by remember(settings.httpBasicUser) { mutableStateOf(settings.httpBasicUser) }
    var basicPassInput by remember(settings.httpBasicPass) { mutableStateOf(settings.httpBasicPass) }
    var themeDropdownExpanded by remember { mutableStateOf(false) }

    val handleClose = {
        val trimmedUrl = serverUrlInput.trim()
        val trimmedUser = basicUserInput.trim()
        val effectiveUrl = trimmedUrl.ifEmpty { settings.serverUrl }
        val hasConnectionChanges =
            effectiveUrl != settings.serverUrl ||
                trimmedUser != settings.httpBasicUser ||
                basicPassInput != settings.httpBasicPass
        if (hasConnectionChanges) {
            if (onConnectionSettingsChange != null) {
                onConnectionSettingsChange(effectiveUrl, trimmedUser, basicPassInput)
            } else {
                if (effectiveUrl != settings.serverUrl) {
                    onServerUrlChange(effectiveUrl)
                }
                if (trimmedUser != settings.httpBasicUser || basicPassInput != settings.httpBasicPass) {
                    onHttpBasicAuthChange(trimmedUser, basicPassInput)
                }
            }
        }
        onClose()
    }

    Dialog(onDismissRequest = handleClose) {
        Surface(
            modifier =
                modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, BorderDark, RoundedCornerShape(8.dp)),
            color = SurfaceDark,
            tonalElevation = 8.dp,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
            ) {
                // Modal Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Settings",
                        color = TextPrimaryDark,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    IconButton(
                        onClick = handleClose,
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Settings",
                            tint = TextSecondaryDark,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Server WebSocket URL
                Text(
                    text = "Server WebSocket URL",
                    color = TextSecondaryDark,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = serverUrlInput,
                    onValueChange = {
                        serverUrlInput = it
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedTextColor = TextPrimaryDark,
                            unfocusedTextColor = TextPrimaryDark,
                            focusedBorderColor = BorderDark,
                            unfocusedBorderColor = BorderDark,
                            focusedContainerColor = BackgroundDark,
                            unfocusedContainerColor = BackgroundDark,
                        ),
                    textStyle =
                        androidx.compose.ui.text.TextStyle(
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                        ),
                )

                Spacer(modifier = Modifier.height(12.dp))

                // HTTP Basic Auth Credentials (Optional)
                Text(
                    text = "Basic Auth (Optional)",
                    color = TextSecondaryDark,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = basicUserInput,
                        onValueChange = { basicUserInput = it },
                        placeholder = { Text("Username", color = TextSecondaryDark, fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        colors =
                            OutlinedTextFieldDefaults.colors(
                                focusedTextColor = TextPrimaryDark,
                                unfocusedTextColor = TextPrimaryDark,
                                focusedBorderColor = BorderDark,
                                unfocusedBorderColor = BorderDark,
                                focusedContainerColor = BackgroundDark,
                                unfocusedContainerColor = BackgroundDark,
                            ),
                        textStyle =
                            androidx.compose.ui.text
                                .TextStyle(fontSize = 12.sp),
                    )
                    OutlinedTextField(
                        value = basicPassInput,
                        onValueChange = { basicPassInput = it },
                        placeholder = { Text("Password", color = TextSecondaryDark, fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        visualTransformation =
                            androidx.compose.ui.text.input
                                .PasswordVisualTransformation(),
                        colors =
                            OutlinedTextFieldDefaults.colors(
                                focusedTextColor = TextPrimaryDark,
                                unfocusedTextColor = TextPrimaryDark,
                                focusedBorderColor = BorderDark,
                                unfocusedBorderColor = BorderDark,
                                focusedContainerColor = BackgroundDark,
                                unfocusedContainerColor = BackgroundDark,
                            ),
                        textStyle =
                            androidx.compose.ui.text
                                .TextStyle(fontSize = 12.sp),
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Theme Selection Row
                SettingsDropdownRow(
                    label = "Theme",
                    selectedText = settings.theme.displayName,
                    isExpanded = themeDropdownExpanded,
                    onToggleExpand = { themeDropdownExpanded = !themeDropdownExpanded },
                    onDismiss = { themeDropdownExpanded = false },
                ) {
                    ThemeOption.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.displayName, color = TextPrimaryDark, fontSize = 13.sp) },
                            onClick = {
                                onThemeChange(option)
                                themeDropdownExpanded = false
                            },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Font Size Stepper Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Font Size",
                        color = TextPrimaryDark,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(BackgroundDark)
                                .border(1.dp, BorderDark, RoundedCornerShape(6.dp))
                                .padding(2.dp),
                    ) {
                        IconButton(
                            onClick = {
                                val nextSize =
                                    (settings.fontSize - 1f).coerceIn(
                                        SettingsRepository.MIN_FONT_SIZE,
                                        SettingsRepository.MAX_FONT_SIZE,
                                    )
                                onFontSizeChange(nextSize)
                            },
                            enabled = settings.fontSize > SettingsRepository.MIN_FONT_SIZE,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Remove,
                                contentDescription = "Decrease Font Size",
                                tint = TextSecondaryDark,
                                modifier = Modifier.size(14.dp),
                            )
                        }

                        Text(
                            text = "${settings.fontSize.toInt()}",
                            color = TextPrimaryDark,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            modifier =
                                Modifier
                                    .clickable { onFontSizeChange(SettingsRepository.DEFAULT_FONT_SIZE) }
                                    .padding(horizontal = 8.dp),
                        )

                        IconButton(
                            onClick = {
                                val nextSize =
                                    (settings.fontSize + 1f).coerceIn(
                                        SettingsRepository.MIN_FONT_SIZE,
                                        SettingsRepository.MAX_FONT_SIZE,
                                    )
                                onFontSizeChange(nextSize)
                            },
                            enabled = settings.fontSize < SettingsRepository.MAX_FONT_SIZE,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Increase Font Size",
                                tint = TextSecondaryDark,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Session Notifications Toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Session Notifications",
                        color = TextPrimaryDark,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )

                    Switch(
                        checked = settings.notificationsEnabled,
                        onCheckedChange = { checked ->
                            if (checked) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                            onNotificationsToggle(checked)
                        },
                        colors =
                            SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = AccentGreen,
                                uncheckedThumbColor = TextSecondaryDark,
                                uncheckedTrackColor = BackgroundDark,
                            ),
                        modifier = Modifier.height(24.dp),
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Background Monitoring (Doze) Toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Background Monitoring (Doze)",
                        color = if (settings.notificationsEnabled) TextPrimaryDark else TextSecondaryDark,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )

                    Switch(
                        checked = settings.backgroundMonitorEnabled,
                        enabled = settings.notificationsEnabled,
                        onCheckedChange = { checked ->
                            if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            onBackgroundMonitorToggle(checked)
                        },
                        colors =
                            SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = AccentGreen,
                                uncheckedThumbColor = TextSecondaryDark,
                                uncheckedTrackColor = BackgroundDark,
                            ),
                        modifier = Modifier.height(24.dp),
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Close Button
                Button(
                    onClick = handleClose,
                    modifier = Modifier.fillMaxWidth(),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = AccentGreen,
                            contentColor = Color.White,
                        ),
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text("Close", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun SettingsDropdownRow(
    label: String,
    selectedText: String,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onDismiss: () -> Unit,
    dropdownContent: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = TextPrimaryDark,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )

        Box {
            Row(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(BackgroundDark)
                        .border(1.dp, BorderDark, RoundedCornerShape(6.dp))
                        .clickable(onClick = onToggleExpand)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = selectedText,
                    color = TextPrimaryDark,
                    fontSize = 12.sp,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = null,
                    tint = TextSecondaryDark,
                    modifier = Modifier.size(16.dp),
                )
            }

            DropdownMenu(
                expanded = isExpanded,
                onDismissRequest = onDismiss,
                modifier = Modifier.background(SurfaceVariantDark),
            ) {
                dropdownContent()
            }
        }
    }
}
