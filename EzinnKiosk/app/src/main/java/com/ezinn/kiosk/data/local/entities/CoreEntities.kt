package com.ezinn.kiosk.data.local.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * PERMANENT KIOSK CORE SCHEMA — Never deleted when migrating from Temp Hotel DB to Real PMS API.
 */

@Entity(tableName = "tx_wal")
data class TxWalEntity(
    @PrimaryKey val txId: String,
    val sessionType: String, // CHECK_IN | EXTEND_STAY | CHECK_OUT
    val bookingId: String,
    val roomNumber: String,
    val state: String, // INITIATED | CASH_COLLECTING | CASH_SETTLED | PAYOUT_PENDING | DISPENSING_KEY | COMPLETED | CANCELLED | ESCROW_RECOVERY | FAULTED
    val currency: String, // USD | EUR
    val amountDueCents: Long,
    val amountInsertedCents: Long,
    val changeTargetCents: Long,
    val changeDispensedCents: Long,
    val depositCents: Long,
    val refundDueCents: Long,
    val refundDispensedCents: Long,
    val cardUid: String?,
    val keySeq: Int,
    val errorDetail: String?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(tableName = "cash_recycler_inventory")
data class CashInventoryEntity(
    @PrimaryKey val denominationKey: String, // e.g. USD_500, EUR_2000
    val currency: String,
    val valueCents: Long,
    val recyclerCount: Int,
    val cashboxCount: Int,
    val routeToRecycler: Boolean,
    val allowedByConfig: Boolean,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "escrow_vouchers",
    indices = [Index(value = ["voucherCode"], unique = true)]
)
data class EscrowVoucherEntity(
    @PrimaryKey val voucherId: String,
    val voucherCode: String,
    val txId: String,
    val bookingId: String,
    val currency: String,
    val owedCents: Long,
    val reason: String,
    val hmacSignature: String,
    val redeemed: Boolean,
    val createdAtEpochMs: Long
)

@Entity(tableName = "receipt_jobs")
data class ReceiptJobEntity(
    @PrimaryKey val jobId: String,
    val txId: String,
    val receiptType: String,
    val bookingCode: String,
    val payloadJson: String,
    val safetyKeywordsJson: String,
    val qrPayload: String,
    val status: String, // PENDING | PRINTED | FAILED_DIGITAL_FALLBACK
    val digitalContact: String?,
    val attempts: Int,
    val createdAtEpochMs: Long
)

@Entity(tableName = "hardware_health_events")
data class HardwareHealthEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val device: String,
    val severity: String, // INFO | WARN | CRITICAL
    val code: String,
    val message: String,
    val timestampEpochMs: Long
)

@Entity(tableName = "audit_logs")
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: String,
    val txId: String?,
    val actor: String,
    val summary: String,
    val metadataJson: String,
    val timestampEpochMs: Long
)
