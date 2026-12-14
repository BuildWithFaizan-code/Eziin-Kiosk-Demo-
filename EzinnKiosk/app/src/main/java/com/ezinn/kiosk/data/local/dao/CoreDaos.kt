package com.ezinn.kiosk.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ezinn.kiosk.data.local.entities.AuditLogEntity
import com.ezinn.kiosk.data.local.entities.CashInventoryEntity
import com.ezinn.kiosk.data.local.entities.EscrowVoucherEntity
import com.ezinn.kiosk.data.local.entities.HardwareHealthEntity
import com.ezinn.kiosk.data.local.entities.ReceiptJobEntity
import com.ezinn.kiosk.data.local.entities.TxWalEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TxWalDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(tx: TxWalEntity)

    @Query("SELECT * FROM tx_wal WHERE txId = :txId")
    suspend fun getById(txId: String): TxWalEntity?

    @Query("SELECT * FROM tx_wal WHERE state NOT IN ('COMPLETED', 'CANCELLED', 'ESCROW_RECOVERY', 'FAULTED') ORDER BY updatedAtEpochMs DESC")
    suspend fun getOpenTransactions(): List<TxWalEntity>

    @Query("SELECT * FROM tx_wal ORDER BY updatedAtEpochMs DESC LIMIT 50")
    fun observeRecent(): Flow<List<TxWalEntity>>
}

@Dao
interface CashInventoryDao {
    @Query("SELECT * FROM cash_recycler_inventory ORDER BY currency, valueCents ASC")
    fun observeAll(): Flow<List<CashInventoryEntity>>

    @Query("SELECT * FROM cash_recycler_inventory WHERE currency = :currency ORDER BY valueCents ASC")
    suspend fun getByCurrency(currency: String): List<CashInventoryEntity>

    @Query("SELECT * FROM cash_recycler_inventory WHERE denominationKey = :key")
    suspend fun getOne(key: String): CashInventoryEntity?

    @Query("SELECT COALESCE(SUM(recyclerCount), 0) FROM cash_recycler_inventory")
    suspend fun getTotalRecyclerNotes(): Int

    @Query("SELECT COALESCE(SUM(cashboxCount), 0) FROM cash_recycler_inventory")
    suspend fun getTotalCashboxNotes(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CashInventoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: CashInventoryEntity)

    @Query("UPDATE cash_recycler_inventory SET recyclerCount = recyclerCount + :deltaRecycler, cashboxCount = cashboxCount + :deltaCashbox, updatedAtEpochMs = :now WHERE denominationKey = :key")
    suspend fun adjustCounts(key: String, deltaRecycler: Int, deltaCashbox: Int, now: Long)
}

@Dao
interface EscrowVoucherDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(voucher: EscrowVoucherEntity)

    @Query("SELECT * FROM escrow_vouchers ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<EscrowVoucherEntity>>

    @Query("SELECT * FROM escrow_vouchers WHERE voucherCode = :code LIMIT 1")
    suspend fun findByCode(code: String): EscrowVoucherEntity?
}

@Dao
interface ReceiptJobDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: ReceiptJobEntity)

    @Query("SELECT * FROM receipt_jobs WHERE txId = :txId LIMIT 1")
    suspend fun getByTxId(txId: String): ReceiptJobEntity?

    @Query("SELECT * FROM receipt_jobs ORDER BY createdAtEpochMs DESC LIMIT 30")
    fun observeRecent(): Flow<List<ReceiptJobEntity>>
}

@Dao
interface HardwareHealthDao {
    @Insert
    suspend fun insert(event: HardwareHealthEntity)

    @Query("SELECT * FROM hardware_health_events ORDER BY timestampEpochMs DESC LIMIT 100")
    fun observeRecent(): Flow<List<HardwareHealthEntity>>

    @Query("DELETE FROM hardware_health_events WHERE timestampEpochMs < :cutoffMs")
    suspend fun pruneOlderThan(cutoffMs: Long)
}

@Dao
interface AuditLogDao {
    @Insert
    suspend fun insert(log: AuditLogEntity)

    @Query("SELECT * FROM audit_logs ORDER BY timestampEpochMs DESC LIMIT 100")
    fun observeRecent(): Flow<List<AuditLogEntity>>
}
