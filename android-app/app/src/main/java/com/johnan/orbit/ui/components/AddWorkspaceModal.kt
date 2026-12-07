package com.johnan.orbit.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.johnan.orbit.ui.theme.AccentBlue
import com.johnan.orbit.ui.theme.AccentGreen
import com.johnan.orbit.ui.theme.BackgroundDark
import com.johnan.orbit.ui.theme.BorderDark
import com.johnan.orbit.ui.theme.SurfaceDark
import com.johnan.orbit.ui.theme.SurfaceVariantDark
import com.johnan.orbit.ui.theme.TextPrimaryDark
import com.johnan.orbit.ui.theme.TextSecondaryDark

/**
 * Dialog for adding / opening a new workspace
 */
@Composable
fun AddWorkspaceModal(
    isOpen: Boolean,
    availableWorkspaces: List<String>,
    onClose: () -> Unit,
    onOpenWorkspace: (name: String) -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
) {
    if (!isOpen) return

    var workspaceInput by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onClose) {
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
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Open Workspace",
                        color = TextPrimaryDark,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = TextSecondaryDark,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Input
                Text(
                    text = "Workspace Directory / Name",
                    color = TextSecondaryDark,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = workspaceInput,
                    onValueChange = { workspaceInput = it },
                    placeholder = {
                        Text(
                            "e.g., my-project or /workspace/app",
                            color = TextSecondaryDark,
                            fontSize = 13.sp,
                        )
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
                        androidx.compose.ui.text
                            .TextStyle(fontSize = 13.sp),
                )

                // Quick suggestions from available workspaces
                if (isLoading || availableWorkspaces.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Discovered Workspaces:",
                            color = TextSecondaryDark,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                                color = AccentBlue,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    if (availableWorkspaces.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(availableWorkspaces) { ws ->
                                Row(
                                    modifier =
                                        Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(SurfaceVariantDark)
                                            .border(1.dp, BorderDark, RoundedCornerShape(6.dp))
                                            .clickable { onOpenWorkspace(ws) }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = AccentBlue,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = ws,
                                        color = TextPrimaryDark,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Actions (Cancel / Open)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onClose,
                        shape = RoundedCornerShape(6.dp),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                contentColor = TextPrimaryDark,
                            ),
                        border = androidx.compose.foundation.BorderStroke(1.dp, BorderDark),
                    ) {
                        Text("Cancel", fontSize = 13.sp)
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Button(
                        onClick = {
                            val name = workspaceInput.trim()
                            if (name.isNotEmpty()) {
                                onOpenWorkspace(name)
                            }
                        },
                        enabled = workspaceInput.isNotBlank(),
                        shape = RoundedCornerShape(6.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AccentGreen,
                                contentColor = Color.White,
                            ),
                    ) {
                        Text("Open", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
