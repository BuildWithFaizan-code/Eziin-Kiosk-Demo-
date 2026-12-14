package com.ezinn.kiosk.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.ui.theme.EzinnColors
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * GPU-light animated concierge attract loop (eliminates heavy media codec leaks during 24/7 idle runs).
 */
@Composable
fun IdleScreen(onWake: () -> Unit) {
    val inf = rememberInfiniteTransition(label = "idle")
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing), RepeatMode.Restart),
        label = "ring"
    )
    val glowPulse by inf.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1800), RepeatMode.Reverse),
        label = "glow"
    )

    var clockText by remember { mutableStateOf("") }
    var dateText by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val tFmt = SimpleDateFormat("HH:mm", Locale.US)
        val dFmt = SimpleDateFormat("EEEE, MMM d", Locale.US)
        while (true) {
            val now = Date()
            clockText = tFmt.format(now)
            dateText = dFmt.format(now)
            delay(15_000)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF04070D), Color(0xFF0A1424), Color(0xFF060A11))
                )
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onWake
            ),
        contentAlignment = Alignment.Center
    ) {
        // Subtle animated concierge pulse rings
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height * 0.46f)
            val baseR = size.minDimension * 0.22f
            for (i in 0..2) {
                val p = (phase + i * 0.33f) % 1f
                val radius = baseR + p * (size.minDimension * 0.28f)
                val alpha = (1f - p) * 0.24f
                drawCircle(
                    color = EzinnColors.CyanGlow.copy(alpha = alpha),
                    radius = radius,
                    center = center,
                    style = Stroke(width = 3f)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 40.dp, vertical = 56.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(clockText, fontSize = 54.sp, fontWeight = FontWeight.Light, color = EzinnColors.TextPrimary)
                Text(dateText, fontSize = 18.sp, color = EzinnColors.TextSecondary, letterSpacing = 1.sp)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(120.dp)
                        .clip(CircleShape)
                        .background(EzinnColors.CyanGlow.copy(alpha = 0.12f))
                        .border(2.dp, EzinnColors.CyanGlow.copy(alpha = glowPulse), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text("EZinn", color = EzinnColors.CyanGlow, fontSize = 30.sp, fontWeight = FontWeight.Black)
                }
                Spacer(Modifier.height(28.dp))
                Text(
                    "SELF-SERVICE HOTEL CONCIERGE",
                    color = EzinnColors.CyanGlow,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "Check In, Extend Your Stay\nor Check Out in Seconds",
                    style = MaterialTheme.typography.displayLarge,
                    color = EzinnColors.TextPrimary,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf("24/7 Instant Key", "USD $ & EUR € Accepted", "Passport & ID Ready").forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = EzinnColors.SurfaceElevated.copy(alpha = 0.85f),
                            border = BorderStroke(1.dp, EzinnColors.BorderBright)
                        ) {
                            Text(
                                tag,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                color = EzinnColors.TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(24.dp),
                color = EzinnColors.CyanGlow.copy(alpha = 0.14f * glowPulse + 0.08f),
                border = BorderStroke(1.5.dp, EzinnColors.CyanGlow.copy(alpha = glowPulse))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 36.dp, vertical = 20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.TouchApp, contentDescription = null, tint = EzinnColors.CyanGlow, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(
                        "TOUCH ANYWHERE TO BEGIN",
                        color = EzinnColors.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp
                    )
                }
            }
        }
    }
}
