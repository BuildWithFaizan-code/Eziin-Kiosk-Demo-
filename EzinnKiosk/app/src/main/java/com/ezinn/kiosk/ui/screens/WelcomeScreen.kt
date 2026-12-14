package com.ezinn.kiosk.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Hotel
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.orchestrator.KioskUiState
import com.ezinn.kiosk.ui.theme.EzinnColors

@Composable
fun WelcomeScreen(
    uiState: KioskUiState,
    onCheckInWalkIn: () -> Unit,
    onRetrieveBooking: () -> Unit,
    onExtendStay: () -> Unit,
    onCheckOut: () -> Unit
) {
    val preflight = uiState.preflight

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Header Welcome Banner
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    "Welcome to EZinn",
                    style = MaterialTheme.typography.displayLarge,
                    color = EzinnColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Choose how we can assist you today",
                    style = MaterialTheme.typography.titleMedium,
                    color = EzinnColors.TextSecondary
                )
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.dp, EzinnColors.BorderBright)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = EzinnColors.CyanGlow, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("English (EN) • USD / EUR", color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }

        // Pre-flight Hardware Blocker Alert (only when critical devices are faulted)
        if (preflight.blockers.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = EzinnColors.ErrorBg,
                border = BorderStroke(1.5.dp, EzinnColors.CoralError)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        "HARDWARE PRE-FLIGHT NOTICE",
                        color = EzinnColors.CoralError,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        preflight.blockers.joinToString(" • "),
                        color = EzinnColors.TextPrimary,
                        fontSize = 15.sp
                    )
                }
            }
        }

        // Primary 2x2 Action Tiles (4 Main Options matching Flowchart + User Spec)
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.fillMaxWidth()) {
            WelcomeActionCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.Hotel,
                title = "Check-In",
                subtitle = "Walk-in guest registration, ID scan, cash payment & instant key card",
                badge = if (preflight.checkInAllowed) "AVAILABLE NOW" else "OFFLINE",
                accentColor = EzinnColors.CyanGlow,
                enabled = preflight.checkInAllowed,
                onClick = onCheckInWalkIn
            )

            WelcomeActionCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.QrCodeScanner,
                title = "Retrieve Booking",
                subtitle = "Online reservation check-in via booking code or QR (Reserved Slot)",
                badge = "RESERVATION SLOT",
                accentColor = EzinnColors.SkyAccent,
                enabled = true,
                onClick = onRetrieveBooking
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.fillMaxWidth()) {
            WelcomeActionCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.AddCircleOutline,
                title = "Extend Stay",
                subtitle = "Tap your room key card on the NFC pad to add extra nights instantly",
                badge = if (preflight.extendStayAllowed) "NFC TAP READY" else "CASH OFFLINE",
                accentColor = EzinnColors.AmberGold,
                enabled = preflight.extendStayAllowed,
                onClick = onExtendStay
            )

            WelcomeActionCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.Logout,
                title = "Check-Out",
                subtitle = "Tap or insert room key, settle balance / collect deposit & print receipt",
                badge = "FAST EXPRESS",
                accentColor = EzinnColors.EmeraldOk,
                enabled = preflight.checkOutAllowed,
                onClick = onCheckOut
            )
        }

        // Bottom Hardware Readiness Footer
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = EzinnColors.SurfaceDark,
            border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
        ) {
            Row(
                modifier = Modifier.padding(18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CalendarMonth, contentDescription = null, tint = EzinnColors.TextMuted, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Demo Stays Ready: Tap NFC Card or Enter EZ103 (EUR + Deposit) / EZ203 (USD Due)",
                        color = EzinnColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }
                Text(
                    if (uiState.enableSecurityDeposit) "Deposit Policy: ON" else "Deposit Policy: OFF",
                    color = if (uiState.enableSecurityDeposit) EzinnColors.AmberGold else EzinnColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun WelcomeActionCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String,
    accentColor: Color,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(230.dp)
            .alpha(if (enabled) 1f else 0.48f)
            .clip(RoundedCornerShape(24.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(24.dp),
        color = EzinnColors.SurfaceElevated,
        border = BorderStroke(1.5.dp, if (enabled) accentColor.copy(alpha = 0.45f) else EzinnColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(accentColor.copy(alpha = 0.14f))
                        .border(1.dp, accentColor.copy(alpha = 0.5f), RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(30.dp))
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(accentColor.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(badge, color = accentColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                }
            }

            Column {
                Text(title, style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
                Spacer(Modifier.height(6.dp))
                Text(subtitle, color = EzinnColors.TextSecondary, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
    }
}
