package com.example.ui.child

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ChildDeviceLockScreen(
    onUnlock: (String, (Boolean, String) -> Unit) -> Unit,
    onSos: () -> Unit
) {
    val context = LocalContext.current
    var pinText by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isChecking by remember { mutableStateOf(false) }

    // Intercept back button smoothly so child cannot exit lock screen
    BackHandler {
        // Intentionally absorbed without spamming Toast or minimizing activity
    }

    fun submitPin() {
        if (pinText.isBlank() || isChecking) return
        isChecking = true
        errorMessage = null
        onUnlock(pinText) { success, msg ->
            isChecking = false
            if (!success) {
                errorMessage = msg
                pinText = ""
            } else {
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF1A0A0A))
            .systemBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Static crisp Lock Emblem (zero continuous GPU animation overhead)
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFD32F2F).copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFD32F2F)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = "Device Locked",
                        tint = Color.White,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "DEVICE IS LOCKED",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Black,
                color = Color.White,
                letterSpacing = 1.4.sp
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Locked Remotely by Parent",
                style = MaterialTheme.typography.titleSmall,
                color = Color(0xFFFF6E6E),
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Phone unlock karne ke liye Parent PIN enter karein:",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFD0C4C4),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(20.dp))

            // Built-in PIN Card with on-screen keypad (never opens external IME window -> zero flicker/hang)
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2B1414)),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // PIN dots display (supports 4 to 6 digits)
                    val dotCount = maxOf(4, pinText.length.coerceAtMost(6))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("lock_screen_pin_dots")
                    ) {
                        for (i in 0 until dotCount) {
                            val filled = i < pinText.length
                            Box(
                                modifier = Modifier
                                    .size(if (filled) 18.dp else 16.dp)
                                    .clip(CircleShape)
                                    .background(if (filled) Color(0xFFFF5252) else Color.Transparent)
                                    .border(
                                        width = 2.dp,
                                        color = if (filled) Color(0xFFFF5252) else Color(0xFF8C5252),
                                        shape = CircleShape
                                    )
                            )
                        }
                    }

                    if (errorMessage != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = errorMessage!!,
                            color = Color(0xFFFF6E6E),
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    val keypadRows = listOf(
                        listOf("1", "2", "3"),
                        listOf("4", "5", "6"),
                        listOf("7", "8", "9")
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        keypadRows.forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                row.forEach { digit ->
                                    PinKeypadDigitButton(
                                        digit = digit,
                                        enabled = !isChecking && pinText.length < 6,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("lock_pin_digit_$digit"),
                                        onClick = {
                                            errorMessage = null
                                            if (pinText.length < 6) {
                                                pinText += digit
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        // Bottom row: Clear, 0, Backspace
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    pinText = ""
                                    errorMessage = null
                                },
                                enabled = !isChecking && pinText.isNotEmpty(),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFF3E1F1F),
                                    contentColor = Color(0xFFFFB4AB)
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(54.dp)
                                    .testTag("lock_pin_clear_button")
                            ) {
                                Icon(Icons.Filled.Clear, contentDescription = "Clear PIN", modifier = Modifier.size(20.dp))
                            }

                            PinKeypadDigitButton(
                                digit = "0",
                                enabled = !isChecking && pinText.length < 6,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("lock_pin_digit_0"),
                                onClick = {
                                    errorMessage = null
                                    if (pinText.length < 6) {
                                        pinText += "0"
                                    }
                                }
                            )

                            FilledTonalButton(
                                onClick = {
                                    if (pinText.isNotEmpty()) {
                                        pinText = pinText.dropLast(1)
                                        errorMessage = null
                                    }
                                },
                                enabled = !isChecking && pinText.isNotEmpty(),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFF3E1F1F),
                                    contentColor = Color(0xFFFFB4AB)
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(54.dp)
                                    .testTag("lock_pin_backspace_button")
                            ) {
                                Icon(Icons.Filled.Backspace, contentDescription = "Delete digit", modifier = Modifier.size(20.dp))
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Button(
                        onClick = { submitPin() },
                        enabled = pinText.length >= 4 && !isChecking,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("lock_screen_unlock_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (isChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Filled.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Unlock Device", fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Emergency SOS Option
            OutlinedButton(
                onClick = {
                    onSos()
                    Toast.makeText(context, "Emergency SOS alert sent to parent!", Toast.LENGTH_LONG).show()
                },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFFB4AB)),
                modifier = Modifier
                    .fillMaxWidth(0.9f)
                    .height(48.dp)
                    .testTag("lock_screen_sos_button")
            ) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = Color(0xFFFF5252), modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Emergency SOS (Alert Parent)")
            }
        }
    }
}

@Composable
private fun PinKeypadDigitButton(
    digit: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = Color(0xFF422020),
            contentColor = Color.White
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.height(54.dp)
    ) {
        Text(
            text = digit,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
    }
}
