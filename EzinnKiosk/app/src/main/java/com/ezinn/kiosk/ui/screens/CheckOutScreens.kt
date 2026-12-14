package com.ezinn.kiosk.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreditCardOff
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.orchestrator.KioskOrchestrator
import com.ezinn.kiosk.orchestrator.KioskUiState
import com.ezinn.kiosk.ui.components.CashPaymentPanel
import com.ezinn.kiosk.ui.components.PulsingHardwareBeacon
import com.ezinn.kiosk.ui.components.ReceiptCardWidget
import com.ezinn.kiosk.ui.theme.EzinnColors

@Composable
fun CheckOutReviewScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay ?: return
    val cur = stay.currency
    val net = stay.checkoutNetSettlementCents

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text("Check-Out Folio & Settlement", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.dp, EzinnColors.BorderBright)
        ) {
            Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Room ${stay.roomNumber} • ${stay.guest.fullName}", style = MaterialTheme.typography.titleLarge, color = EzinnColors.CyanGlow)
                HorizontalDivider(color = EzinnColors.BorderSubtle)
                stay.folioLines.forEach { line ->
                    val signAmt = if (line.amountCents < 0L) "-${cur.formatCents(-line.amountCents)}" else cur.formatCents(line.amountCents)
                    SummaryRow(line.description, signAmt)
                }
                HorizontalDivider(color = EzinnColors.BorderSubtle)
                SummaryRow("Total Charges", cur.formatCents(stay.totalChargesCents))
                SummaryRow("Total Paid", cur.formatCents(stay.totalPaidCents))
                if (stay.depositCollected && !stay.depositRefunded) {
                    SummaryRow("Refundable Deposit Held", cur.formatCents(stay.depositRequiredCents))
                }
                HorizontalDivider(color = EzinnColors.BorderSubtle)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val label = when {
                        net > 0L -> "REMAINING BALANCE DUE"
                        net < 0L -> "DEPOSIT REFUND TO YOU"
                        else -> "SETTLED IN FULL"
                    }
                    val color = when {
                        net > 0L -> EzinnColors.AmberGold
                        net < 0L -> EzinnColors.EmeraldOk
                        else -> EzinnColors.CyanGlow
                    }
                    Text(label, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = color)
                    Text(cur.formatCents(kotlin.math.abs(net)), fontWeight = FontWeight.Bold, fontSize = 24.sp, color = color)
                }
            }
        }

        Button(
            onClick = { orchestrator.startCheckOutSettlement() },
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
        ) {
            val btnLabel = when {
                net > 0L -> "Pay Remaining Balance (${cur.formatCents(net)})"
                net < 0L -> "Collect Deposit Refund (${cur.formatCents(-net)}) & Check Out"
                else -> "Confirm Check-Out & Print Receipt"
            }
            Text(btnLabel, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun CheckOutPaymentOrRefundScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay ?: return
    if (uiState.cashState.isDispensingOrRefunding || uiState.cashState.dueCents == 0L) {
        Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.8f),
                shape = RoundedCornerShape(24.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.5.dp, EzinnColors.EmeraldOk)
            ) {
                Column(modifier = Modifier.padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Payments, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(16.dp))
                    CircularProgressIndicator(color = EzinnColors.EmeraldOk)
                    Spacer(Modifier.height(16.dp))
                    Text(uiState.cashState.lastCashEventMessage, style = MaterialTheme.typography.titleLarge, color = EzinnColors.TextPrimary)
                }
            }
        }
    } else {
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp)) {
            CashPaymentPanel(
                cashState = uiState.cashState,
                allowCurrencySwitch = false,
                onSwitchCurrency = {},
                breakdownLines = listOf(
                    "Check-Out Balance for Room ${stay.roomNumber}" to uiState.cashState.selectedCurrency.formatCents(uiState.cashState.dueCents)
                ),
                onConfirmSettlement = { orchestrator.confirmCashSettlementAndDispenseChange() },
                onCancelAndRefund = { orchestrator.cancelCurrentFlow("Guest cancelled check-out settlement") },
                simInsertNote = { c, amt -> orchestrator.hardware.simInsertBanknote(c.code, amt) },
                simInsertForbiddenCurrency = { orchestrator.hardware.simInsertBanknote("GBP", 2000L) }
            )
        }
    }
}

@Composable
fun CheckOutReturnAndWipeKeyScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        uiState.lastReceipt?.let { receipt ->
            ReceiptCardWidget(
                receipt = receipt,
                digitalOnlyWarning = uiState.preflight.digitalReceiptOnly,
                digitalSentTo = uiState.digitalReceiptSentTo,
                onSendDigital = { orchestrator.sendDigitalReceiptCopy(it) }
            )
        }

        PulsingHardwareBeacon(
            icon = Icons.Default.CreditCardOff,
            title = "Return & Deactivate Room Key Card",
            subtitle = "Insert card ${stay?.activeCardUid ?: ""} into the front Room Card Dispenser slot (TTCE-K750-L) to wipe and recycle it.",
            accentColor = EzinnColors.EmeraldOk
        )

        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { orchestrator.returnAndInvalidatePhysicalKey(cardLostOrSkipped = false) },
                modifier = Modifier.weight(1.4f).height(64.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.EmeraldOk, contentColor = Color(0xFF041A16))
            ) {
                Text("Insert Card, Wipe & Finish", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = { orchestrator.returnAndInvalidatePhysicalKey(cardLostOrSkipped = true) },
                modifier = Modifier.weight(1f).height(64.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, EzinnColors.BorderBright)
            ) {
                Text("Card Lost / Deactivate Digitally", fontSize = 14.sp)
            }
        }
    }
}

@Composable
fun CheckOutGoodbyeScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay
    Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.88f),
            shape = RoundedCornerShape(26.dp),
            color = EzinnColors.SuccessBg,
            border = BorderStroke(1.5.dp, EzinnColors.EmeraldOk)
        ) {
            Column(modifier = Modifier.padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(68.dp))
                Spacer(Modifier.height(16.dp))
                Text("Safe Travels, ${stay?.guest?.fullName?.substringBefore(' ')?.ifBlank { "Guest" } ?: "Guest"}!", style = MaterialTheme.typography.displayLarge, color = EzinnColors.TextPrimary)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Room ${stay?.roomNumber.orEmpty()} is checked out. ${uiState.keyOperationStatus}",
                    color = EzinnColors.TextSecondary,
                    fontSize = 17.sp
                )
                Spacer(Modifier.height(28.dp))
                Button(
                    onClick = { orchestrator.finishFlowToIdle() },
                    modifier = Modifier.fillMaxWidth(0.7f).height(60.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
                ) {
                    Text("Close Session", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
