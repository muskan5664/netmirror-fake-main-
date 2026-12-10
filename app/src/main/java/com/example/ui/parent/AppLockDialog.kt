package com.example.ui.parent

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Child
import com.example.data.repository.ParentalSafetyRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppLockDialog(
    child: Child,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit
) {
    var pinInput by remember { mutableStateOf(child.appLockPin.ifEmpty { "1234" }) }
    var isLockedState by remember { mutableStateOf(child.isDeviceLocked) }
    var isSaving by remember { mutableStateOf(false) }

    fun applyLockChange(locked: Boolean, pin: String) {
        isSaving = true
        isLockedState = locked
        val targetId = child.id
        CoroutineScope(Dispatchers.IO).launch {
            try {
                repository.setAppLock(targetId, pin, locked)
            } finally {
                isSaving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (isLockedState) Icons.Filled.Lock else Icons.Filled.LockOpen,
                        contentDescription = null,
                        tint = if (isLockedState) MaterialTheme.colorScheme.error else Color(0xFF2E7D32),
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Remote Device & App Lock", fontWeight = FontWeight.Bold)
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close")
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    color = if (isLockedState) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isLockedState) Icons.Filled.Lock else Icons.Filled.LockOpen,
                            contentDescription = null,
                            tint = if (isLockedState) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = if (isLockedState) "DEVICE IS LOCKED 🔒" else "DEVICE IS UNLOCKED 🟢",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isLockedState) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = if (isLockedState) 
                                    "Child cannot open any apps or games. Full screen lock is active on child's phone."
                                    else "Child has normal access to allowed apps.",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isLockedState) MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f) else MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.9f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text("Parent Unlock PIN:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it.filter { ch -> ch.isDigit() }.take(6) },
                    label = { Text("4-Digit PIN") },
                    placeholder = { Text("e.g. 1234") },
                    leadingIcon = { Icon(Icons.Filled.Pin, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    supportingText = {
                        Text("Child can type this PIN in Parental Safety on their phone to unlock it.", style = MaterialTheme.typography.labelSmall)
                    }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // One-click Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { applyLockChange(true, pinInput.ifBlank { "1234" }) },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Lock Phone Now")
                    }

                    FilledTonalButton(
                        onClick = { applyLockChange(false, pinInput.ifBlank { "1234" }) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.LockOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Unlock Phone")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    applyLockChange(isLockedState, pinInput.ifBlank { "1234" })
                    onDismiss()
                }
            ) {
                Text("Done")
            }
        }
    )
}
