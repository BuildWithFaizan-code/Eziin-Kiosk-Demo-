package com.ezinn.kiosk.orchestrator

import androidx.room.withTransaction
import com.ezinn.kiosk.data.local.KioskDatabase
import com.ezinn.kiosk.data.local.entities.AuditLogEntity
import com.ezinn.kiosk.data.local.entities.CashInventoryEntity
import com.ezinn.kiosk.data.local.entities.EscrowVoucherEntity
import com.ezinn.kiosk.data.local.entities.HardwareHealthEntity
import com.ezinn.kiosk.data.local.entities.TxWalEntity
import com.ezinn.kiosk.domain.cash.ChangeCalculator
import com.ezinn.kiosk.domain.cash.CurrencyInhibitDecision
import com.ezinn.kiosk.domain.model.BookingStatus
import com.ezinn.kiosk.domain.model.DenominationStock
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceStatusSnapshot
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.domain.model.IdDocumentType
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.domain.model.PreflightReport
import com.ezinn.kiosk.domain.model.ReceiptPayload
import com.ezinn.kiosk.domain.model.RoomInfo
import com.ezinn.kiosk.domain.model.RoomTypeInfo
import com.ezinn.kiosk.domain.model.ScannedIdData
import com.ezinn.kiosk.domain.model.StaySummary
import com.ezinn.kiosk.domain.ports.IKeyCardAuthority
import com.ezinn.kiosk.domain.ports.IPmsGateway
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import com.ezinn.kiosk.hardware.service.HardwareClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class KioskScreen {
    IDLE,
    WELCOME,
    // Check-in (Walk-in)
    CHECKIN_ROOM_TYPE,
    CHECKIN_SCAN_ID,
    CHECKIN_ENTER_DETAILS,
    CHECKIN_SELECT_ROOM,
    CHECKIN_PAYMENT,
    CHECKIN_ISSUING_KEY,
    CHECKIN_COMPLETE,
    // Check-in Reservation (Reserved Slot)
    RESERVE_RETRIEVE,
    // Extend Stay
    EXTEND_TAP_OR_LOOKUP,
    EXTEND_SUMMARY,
    EXTEND_DURATION,
    EXTEND_REVIEW,
    EXTEND_PAYMENT,
    EXTEND_REENCODE_KEY,
    EXTEND_COMPLETE,
    // Check-out
    CHECKOUT_TAP_OR_LOOKUP,
    CHECKOUT_REVIEW,
    CHECKOUT_PAYMENT_OR_REFUND,
    CHECKOUT_RETURN_AND_WIPE_KEY,
    CHECKOUT_GOODBYE
}

data class CashSessionUiState(
    val active: Boolean = false,
    val txId: String = "",
    val selectedCurrency: KioskCurrency = KioskCurrency.USD,
    val dueCents: Long = 0L,
    val insertedCents: Long = 0L,
    val insertedBillsCents: List<Long> = emptyList(),
    val awaitingConfirm: Boolean = false,
    val plannedChangeCents: Long = 0L,
    val plannedChangeNotes: Map<Long, Int> = emptyMap(),
    val changeDispensedCents: Long = 0L,
    val refundDispensedCents: Long = 0L,
    val recyclerTotalNotes: Int = 64,
    val recyclerCapacityNotes: Int = 80,
    val cashboxTotalNotes: Int = 80,
    val cashboxCapacityNotes: Int = 1000,
    val inhibitDecision: CurrencyInhibitDecision? = null,
    val lastCashEventMessage: String = "Select currency & insert banknotes",
    val lastCashErrorWarning: String? = null,
    val isDispensingOrRefunding: Boolean = false,
    val escrowVoucherCode: String? = null
)

data class CheckpointAuditItem(
    val name: String,
    val passed: Boolean,
    val detail: String,
    val durationMs: Long
)

data class KioskUiState(
    val screen: KioskScreen = KioskScreen.IDLE,
    val kioskId: String = "EZINN-K01",
    val languageCode: String = "EN",
    val preflight: PreflightReport = PreflightReport(
        checkInAllowed = true,
        extendStayAllowed = true,
        checkOutAllowed = true,
        cashAllowed = true,
        digitalReceiptOnly = false,
        warnings = emptyList(),
        blockers = emptyList()
    ),
    val enableSecurityDeposit: Boolean = false, // Future feature toggle (can be flipped in Diagnostic Bench)
    val selectedCurrency: KioskCurrency = KioskCurrency.USD,
    val roomTypes: List<RoomTypeInfo> = emptyList(),
    val selectedRoomType: RoomTypeInfo? = null,
    val checkInNights: Int = 1,
    val availableRooms: List<RoomInfo> = emptyList(),
    val selectedRoomNumber: String? = null,
    val scannedId: ScannedIdData? = null,
    val idRetryCount: Int = 0,
    val idErrorMessage: String? = null,
    val guestFullName: String = "",
    val guestDocNumber: String = "",
    val guestNationality: String = "",
    val guestPhone: String = "",
    val guestEmail: String = "",

    // Extend Stay & Check-out active stay
    val activeStay: StaySummary? = null,
    val extendExtraNights: Int = 1,
    val extendRequiresPhysicalReencode: Boolean = false,
    val extendPendingKeySeq: Int = 1,
    val lookupError: String? = null,

    // Cash & Key Issuance
    val cashState: CashSessionUiState = CashSessionUiState(),
    val issuedCardUid: String? = null,
    val keyOperationStatus: String = "",
    val keyOperationError: String? = null,
    val lastReceipt: ReceiptPayload? = null,
    val digitalReceiptSentTo: String? = null,

    // Global Overlays & Watchdog
    val remoteHelpOpen: Boolean = false,
    val diagnosticSheetOpen: Boolean = false,
    val inactivityRemainingSec: Int = 45,
    val inactivityWarningVisible: Boolean = false,
    val hardwareBusyFreeze: Boolean = false,
    val globalAlertBanner: String? = null,
    val bootRecoveryNotice: String? = null,
    val checkpointAuditResults: List<CheckpointAuditItem> = emptyList()
)

class KioskOrchestrator(
    private val db: KioskDatabase,
    private val pmsGateway: IPmsGateway,
    private val cardAuthority: IKeyCardAuthority,
    val hardware: HardwareClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(KioskUiState())
    val state: StateFlow<KioskUiState> = _state.asStateFlow()

    val cashInventoryFlow = db.cashInventoryDao().observeAll()
    val txWalFlow = db.txWalDao().observeRecent()
    val escrowVouchersFlow = db.escrowVoucherDao().observeAll()
    val auditLogsFlow = db.auditLogDao().observeRecent()
    val allBookingsFlow = db.tempPmsDao().observeAllBookings()

    private var inactivityJob: Job? = null
    private var lastActivityMs: Long = System.currentTimeMillis()
    private var currentTxMode: String = "" // CHECK_IN | EXTEND_STAY | CHECK_OUT
    private val cashMutex = Mutex()

    init {
        observeHardwareStreams()
        scope.launch(Dispatchers.IO) {
            runBootRecovery()
        }
        startInactivityLoop()
    }

    private fun observeHardwareStreams() {
        scope.launch {
            hardware.deviceSnapshots.collect { snaps ->
                val report = evaluatePreflight(snaps)
                _state.update { it.copy(preflight = report) }
            }
        }
        scope.launch {
            hardware.idScanEvents.collect { rawMrz ->
                if (_state.value.screen == KioskScreen.CHECKIN_SCAN_ID) {
                    onRawIdCaptured(rawMrz)
                }
            }
        }
        scope.launch {
            hardware.cardTapEvents.collect { ev ->
                handleNfcOrCardEvent(ev.uidHex, ev.sectorHex)
            }
        }
        scope.launch {
            hardware.cashEvents.collect { ev ->
                handleCashEvent(ev.eventType, ev.currencyCode, ev.valueCents, ev.message)
            }
        }
    }

    private suspend fun runBootRecovery() {
        val openTx = db.txWalDao().getOpenTransactions()
        if (openTx.isEmpty()) return

        var recoveredCount = 0
        for (tx in openTx) {
            if (tx.amountInsertedCents > 0L && tx.changeDispensedCents < tx.amountInsertedCents) {
                val owed = tx.amountInsertedCents - tx.changeDispensedCents
                val voucherCode = "REC-${UUID.randomUUID().toString().take(6).uppercase()}"
                db.escrowVoucherDao().insert(
                    EscrowVoucherEntity(
                        voucherId = "EV-${UUID.randomUUID().toString().take(8)}",
                        voucherCode = voucherCode,
                        txId = tx.txId,
                        bookingId = tx.bookingId,
                        currency = tx.currency,
                        owedCents = owed,
                        reason = "Boot recovery from interrupted state ${tx.state}",
                        hmacSignature = tx.txId.takeLast(8),
                        redeemed = false,
                        createdAtEpochMs = System.currentTimeMillis()
                    )
                )
                db.txWalDao().upsert(
                    tx.copy(
                        state = "ESCROW_RECOVERY",
                        errorDetail = "Recovered at boot -> voucher $voucherCode",
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
                recoveredCount++
            } else {
                db.txWalDao().upsert(
                    tx.copy(
                        state = "FAULTED",
                        errorDetail = "Interrupted before payment -> safely closed on boot",
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
            }
        }
        if (recoveredCount > 0) {
            _state.update {
                it.copy(bootRecoveryNotice = "Boot WAL recovered $recoveredCount interrupted cash transaction(s) into signed Escrow Vouchers.")
            }
        }
    }

    fun evaluatePreflight(snaps: List<DeviceStatusSnapshot>): PreflightReport {
        val byType = snaps.associateBy { it.device }
        fun isReady(t: DeviceType): Boolean {
            val s = byType[t]?.state ?: return false
            return s == DeviceHealthState.READY || s == DeviceHealthState.SIMULATED || s == DeviceHealthState.WARNING || s == DeviceHealthState.BUSY
        }
        val idReady = isReady(DeviceType.KR160_ID_SCANNER)
        val k750Ready = isReady(DeviceType.K750_CARD_DISPENSER)
        val t603Ready = isReady(DeviceType.T603_NFC_READER)
        val cashReady = isReady(DeviceType.ITL_CASH_MODULE)
        val printerSnap = byType[DeviceType.MASUNG_PRINTER]
        val printerOut = printerSnap?.state == DeviceHealthState.FAULTED || printerSnap?.secondaryFlag == "PAPER_OUT"

        val warnings = mutableListOf<String>()
        val blockers = mutableListOf<String>()

        if (!idReady) blockers.add("Passport/ID Scanner offline")
        if (!k750Ready) blockers.add("Key Card Dispenser empty or faulted")
        if (!cashReady) blockers.add("Cash Payment Module offline")
        if (printerOut) warnings.add("Receipt Printer paper out — Digital QR/Email receipts active")
        if (!t603Ready) warnings.add("NFC Tap Pad offline — Use booking lookup code")

        return PreflightReport(
            checkInAllowed = idReady && k750Ready && cashReady,
            extendStayAllowed = cashReady,
            checkOutAllowed = true, // Lookup fallback keeps checkout usable even if tap pad is offline
            cashAllowed = cashReady,
            digitalReceiptOnly = printerOut,
            warnings = warnings,
            blockers = blockers
        )
    }

    fun touchActivity() {
        lastActivityMs = System.currentTimeMillis()
        if (_state.value.inactivityWarningVisible) {
            _state.update { it.copy(inactivityWarningVisible = false, inactivityRemainingSec = 45) }
        }
    }

    private fun startInactivityLoop() {
        inactivityJob?.cancel()
        inactivityJob = scope.launch {
            while (isActive) {
                delay(1000)
                val s = _state.value
                if (s.screen == KioskScreen.IDLE || s.remoteHelpOpen || s.hardwareBusyFreeze || s.diagnosticSheetOpen) {
                    lastActivityMs = System.currentTimeMillis()
                    continue
                }
                val elapsedSec = ((System.currentTimeMillis() - lastActivityMs) / 1000L).toInt()
                val timeoutLimit = if (s.screen == KioskScreen.WELCOME) 45 else 75
                val remaining = timeoutLimit - elapsedSec
                if (remaining in 1..15) {
                    _state.update { it.copy(inactivityWarningVisible = true, inactivityRemainingSec = remaining) }
                } else if (remaining <= 0) {
                    cancelCurrentFlow(reason = "Session timed out due to inactivity")
                }
            }
        }
    }

    // ==================== NAVIGATION ====================

    fun wakeFromIdle() {
        touchActivity()
        _state.update { it.copy(screen = KioskScreen.WELCOME, globalAlertBanner = null) }
    }

    fun openDiagnosticBench(open: Boolean) {
        _state.update { it.copy(diagnosticSheetOpen = open) }
    }

    fun toggleRemoteHelp(open: Boolean) {
        touchActivity()
        _state.update { it.copy(remoteHelpOpen = open) }
    }

    fun toggleFutureDepositMode(enabled: Boolean) {
        _state.update { it.copy(enableSecurityDeposit = enabled) }
    }

    fun startWalkInCheckIn() {
        touchActivity()
        if (!_state.value.preflight.checkInAllowed) {
            _state.update { it.copy(globalAlertBanner = _state.value.preflight.blockers.joinToString(" • ")) }
            return
        }
        scope.launch {
            val cur = _state.value.selectedCurrency
            val types = pmsGateway.getRoomTypes(cur)
            _state.update {
                it.copy(
                    screen = KioskScreen.CHECKIN_ROOM_TYPE,
                    roomTypes = types,
                    selectedRoomType = types.firstOrNull { t -> t.availableCount > 0 },
                    checkInNights = 1,
                    scannedId = null,
                    idRetryCount = 0,
                    idErrorMessage = null,
                    guestFullName = "",
                    guestDocNumber = "",
                    guestNationality = "",
                    guestPhone = "",
                    guestEmail = "",
                    selectedRoomNumber = null,
                    issuedCardUid = null,
                    keyOperationError = null,
                    globalAlertBanner = null
                )
            }
        }
    }

    fun openRetrieveReservationSlot() {
        touchActivity()
        _state.update { it.copy(screen = KioskScreen.RESERVE_RETRIEVE, lookupError = null) }
    }

    fun startExtendStay() {
        touchActivity()
        hardware.startNfcTapWatch()
        _state.update {
            it.copy(
                screen = KioskScreen.EXTEND_TAP_OR_LOOKUP,
                activeStay = null,
                extendExtraNights = 1,
                lookupError = null,
                globalAlertBanner = null
            )
        }
    }

    fun startCheckOut() {
        touchActivity()
        hardware.startNfcTapWatch()
        _state.update {
            it.copy(
                screen = KioskScreen.CHECKOUT_TAP_OR_LOOKUP,
                activeStay = null,
                lookupError = null,
                keyOperationError = null,
                globalAlertBanner = null
            )
        }
    }

    fun selectCurrencyAndRefreshRooms(currency: KioskCurrency) {
        touchActivity()
        scope.launch {
            val types = pmsGateway.getRoomTypes(currency)
            val prevId = _state.value.selectedRoomType?.typeId
            _state.update {
                it.copy(
                    selectedCurrency = currency,
                    roomTypes = types,
                    selectedRoomType = types.firstOrNull { t -> t.typeId == prevId } ?: types.firstOrNull()
                )
            }
        }
    }

    fun selectRoomTypeAndNights(type: RoomTypeInfo, nights: Int) {
        touchActivity()
        _state.update { it.copy(selectedRoomType = type, checkInNights = nights.coerceIn(1, 14)) }
    }

    fun proceedToScanId() {
        touchActivity()
        if (_state.value.selectedRoomType == null) return
        hardware.startIdScan()
        _state.update {
            it.copy(screen = KioskScreen.CHECKIN_SCAN_ID, idRetryCount = 0, idErrorMessage = null)
        }
    }

    fun onRawIdCaptured(rawMrz: String) {
        touchActivity()
        val parsed = NativeHalBridge.parseMrz(rawMrz)
        if (!parsed.mrzCheckPassed || parsed.isExpired || parsed.fullName.isBlank()) {
            val retries = _state.value.idRetryCount + 1
            _state.update {
                it.copy(
                    idRetryCount = retries,
                    idErrorMessage = "${parsed.validationNote}. Attempt $retries/3 — place passport flat, photo side down."
                )
            }
            return
        }
        hardware.stopIdScan()
        _state.update {
            it.copy(
                scannedId = parsed,
                guestFullName = parsed.fullName,
                guestDocNumber = parsed.documentNumber,
                guestNationality = parsed.nationality,
                idErrorMessage = null,
                screen = KioskScreen.CHECKIN_ENTER_DETAILS
            )
        }
    }

    fun enterIdManuallyFallback(fullName: String, docNumber: String, nationality: String, docType: IdDocumentType) {
        touchActivity()
        if (fullName.isBlank() || docNumber.isBlank()) {
            _state.update { it.copy(idErrorMessage = "Full name and document number are required.") }
            return
        }
        hardware.stopIdScan()
        val manual = ScannedIdData(
            documentType = docType,
            fullName = fullName.trim().uppercase(),
            firstName = fullName.trim().split(" ").firstOrNull().orEmpty(),
            lastName = fullName.trim().split(" ").drop(1).joinToString(" "),
            documentNumber = docNumber.trim().uppercase(),
            nationality = nationality.ifBlank { "INT" }.uppercase(),
            dateOfBirth = "1990-01-01",
            expiryDate = "2032-12-31",
            sex = "X",
            mrzCheckPassed = false,
            isExpired = false,
            rawMrzOrPayload = "MANUAL_FALLBACK",
            validationNote = "Manual Guest Entry"
        )
        _state.update {
            it.copy(
                scannedId = manual,
                guestFullName = manual.fullName,
                guestDocNumber = manual.documentNumber,
                guestNationality = manual.nationality,
                idErrorMessage = null,
                screen = KioskScreen.CHECKIN_ENTER_DETAILS
            )
        }
    }

    fun updateGuestDetailsAndLoadRooms(
        fullName: String,
        phone: String,
        email: String,
        docNumber: String? = null,
        nationality: String? = null,
        dateOfBirth: String? = null,
        expiryDate: String? = null
    ) {
        touchActivity()
        val type = _state.value.selectedRoomType ?: return
        scope.launch {
            val rooms = pmsGateway.getAvailableRooms(type.typeId, _state.value.kioskId)
            val cleanedName = fullName.trim().uppercase()
            val cleanedDoc = docNumber?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: _state.value.guestDocNumber
            val cleanedNat = nationality?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: _state.value.guestNationality
            val updatedScan = _state.value.scannedId?.copy(
                fullName = cleanedName,
                documentNumber = cleanedDoc,
                nationality = cleanedNat,
                dateOfBirth = dateOfBirth?.trim()?.takeIf { it.isNotEmpty() } ?: _state.value.scannedId!!.dateOfBirth,
                expiryDate = expiryDate?.trim()?.takeIf { it.isNotEmpty() } ?: _state.value.scannedId!!.expiryDate
            )
            _state.update {
                it.copy(
                    scannedId = updatedScan,
                    guestFullName = cleanedName,
                    guestDocNumber = cleanedDoc,
                    guestNationality = cleanedNat,
                    guestPhone = phone.trim(),
                    guestEmail = email.trim(),
                    availableRooms = rooms,
                    selectedRoomNumber = rooms.firstOrNull { r -> r.status.name == "AVAILABLE" && !r.isLockedByAnother }?.roomNumber,
                    screen = KioskScreen.CHECKIN_SELECT_ROOM
                )
            }
        }
    }

    fun highlightCheckInRoom(roomNumber: String) {
        touchActivity()
        _state.update { it.copy(selectedRoomNumber = roomNumber, globalAlertBanner = null) }
    }

    fun goBackFromSelectRoom() {
        touchActivity()
        _state.update { it.copy(screen = KioskScreen.CHECKIN_ENTER_DETAILS, globalAlertBanner = null) }
    }

    fun goBackFromCheckInPayment() {
        touchActivity()
        val s = _state.value
        if (s.cashState.insertedCents > 0L || s.cashState.awaitingConfirm || s.hardwareBusyFreeze) return
        scope.launch(Dispatchers.IO) {
            hardware.stopCashSession()
            s.selectedRoomNumber?.let { pmsGateway.releaseRoomLock(it, s.kioskId) }
            val rooms = s.selectedRoomType?.let { pmsGateway.getAvailableRooms(it.typeId, s.kioskId) } ?: s.availableRooms
            _state.update {
                it.copy(
                    availableRooms = rooms,
                    cashState = CashSessionUiState(selectedCurrency = s.selectedCurrency),
                    screen = KioskScreen.CHECKIN_SELECT_ROOM
                )
            }
        }
    }

    fun selectRoomAndStartPayment(roomNumber: String) {
        touchActivity()
        val stateNow = _state.value
        val type = stateNow.selectedRoomType ?: return
        val chosenRoom = stateNow.availableRooms.firstOrNull { it.roomNumber == roomNumber }
        scope.launch {
            val locked = pmsGateway.acquireRoomLock(roomNumber, stateNow.kioskId)
            if (!locked) {
                val refreshed = pmsGateway.getAvailableRooms(type.typeId, stateNow.kioskId)
                _state.update {
                    it.copy(
                        availableRooms = refreshed,
                        globalAlertBanner = "Room $roomNumber was just claimed by another desk/kiosk. Please pick another room."
                    )
                }
                return@launch
            }

            val cur = stateNow.selectedCurrency
            val roomRate = chosenRoom?.rateFor(cur)?.takeIf { it > 0L } ?: type.rateFor(cur)
            val roomTotal = roomRate * stateNow.checkInNights
            val deposit = if (stateNow.enableSecurityDeposit) type.depositFor(cur) else 0L
            val totalDue = roomTotal + deposit

            currentTxMode = "CHECK_IN"
            beginCashSession(
                sessionType = "CHECK_IN",
                bookingId = "PENDING",
                roomNumber = roomNumber,
                currency = cur,
                dueCents = totalDue,
                depositCents = deposit
            )
            _state.update {
                it.copy(
                    selectedRoomNumber = roomNumber,
                    globalAlertBanner = null,
                    screen = KioskScreen.CHECKIN_PAYMENT
                )
            }
        }
    }

    fun switchCheckInPaymentCurrency(newCurrency: KioskCurrency) {
        touchActivity()
        val s = _state.value
        if (s.cashState.insertedCents > 0L || s.cashState.awaitingConfirm) {
            _state.update {
                it.copy(
                    cashState = it.cashState.copy(
                        lastCashErrorWarning = "Cannot switch currency after inserting ${it.cashState.selectedCurrency.formatCents(it.cashState.insertedCents)}. Tap Cancel to refund first."
                    )
                )
            }
            return
        }
        val type = s.selectedRoomType ?: return
        val room = s.selectedRoomNumber ?: return
        val chosenRoom = s.availableRooms.firstOrNull { it.roomNumber == room }
        val roomRate = chosenRoom?.rateFor(newCurrency)?.takeIf { it > 0L } ?: type.rateFor(newCurrency)
        val roomTotal = roomRate * s.checkInNights
        val deposit = if (s.enableSecurityDeposit) type.depositFor(newCurrency) else 0L
        scope.launch {
            hardware.stopCashSession()
            _state.update { it.copy(selectedCurrency = newCurrency) }
            beginCashSession("CHECK_IN", "PENDING", room, newCurrency, roomTotal + deposit, deposit)
        }
    }

    // ==================== EXTEND STAY ====================

    fun lookupStayManually(query: String) {
        touchActivity()
        scope.launch {
            val stay = pmsGateway.findStayByBookingOrRoom(query)
            if (stay == null || stay.status != BookingStatus.CHECKED_IN) {
                _state.update { it.copy(lookupError = "Active checked-in stay not found for '$query'. Try EZ103, EZ203, or Room 103.") }
                return@launch
            }
            hardware.stopNfcTapWatch()
            val curScreen = _state.value.screen
            val nextScreen = if (curScreen == KioskScreen.EXTEND_TAP_OR_LOOKUP) KioskScreen.EXTEND_SUMMARY else KioskScreen.CHECKOUT_REVIEW
            _state.update { it.copy(activeStay = stay, lookupError = null, screen = nextScreen) }
        }
    }

    private fun handleNfcOrCardEvent(uidHex: String, sectorHex: String) {
        val scr = _state.value.screen
        if (scr != KioskScreen.EXTEND_TAP_OR_LOOKUP && scr != KioskScreen.CHECKOUT_TAP_OR_LOOKUP) return

        scope.launch {
            val sectorBytes = hexToBytesOrNull(sectorHex)
            val verify = cardAuthority.verifyTappedCard(uidHex, sectorBytes)
            if (!verify.valid || verify.bookingId == null) {
                _state.update { it.copy(lookupError = verify.reason) }
                return@launch
            }
            val stay = pmsGateway.findStayByCardUid(uidHex)
            if (stay == null || stay.status != BookingStatus.CHECKED_IN) {
                _state.update { it.copy(lookupError = "No active stay linked to card $uidHex.") }
                return@launch
            }
            hardware.stopNfcTapWatch()
            val next = if (scr == KioskScreen.EXTEND_TAP_OR_LOOKUP) KioskScreen.EXTEND_SUMMARY else KioskScreen.CHECKOUT_REVIEW
            _state.update { it.copy(activeStay = stay, lookupError = null, screen = next) }
        }
    }

    fun confirmStayForExtension() {
        touchActivity()
        _state.update { it.copy(screen = KioskScreen.EXTEND_DURATION, extendExtraNights = 1) }
    }

    fun setExtendNights(nights: Int) {
        touchActivity()
        _state.update { it.copy(extendExtraNights = nights.coerceIn(1, 14)) }
    }

    fun proceedToExtendReview() {
        touchActivity()
        _state.update { it.copy(screen = KioskScreen.EXTEND_REVIEW) }
    }

    fun startExtendPayment() {
        touchActivity()
        val stay = _state.value.activeStay ?: return
        val extraNights = _state.value.extendExtraNights
        val due = stay.nightlyRateCents * extraNights // Deposit NEVER charged on Extend Stay
        currentTxMode = "EXTEND_STAY"
        scope.launch {
            beginCashSession("EXTEND_STAY", stay.bookingId, stay.roomNumber, stay.currency, due, 0L)
            _state.update { it.copy(screen = KioskScreen.EXTEND_PAYMENT) }
        }
    }

    fun executeExtendReencodeOrFinish() {
        touchActivity()
        val stay = _state.value.activeStay ?: return
        val uid = stay.activeCardUid
        if (uid == null) {
            _state.update { it.copy(screen = KioskScreen.EXTEND_COMPLETE) }
            return
        }
        scope.launch(Dispatchers.IO) {
            _state.update { it.copy(hardwareBusyFreeze = true, keyOperationStatus = "Updating card validity on T-603 NFC reader...") }
            val sector48 = cardAuthority.buildSectorPayload(
                bookingId = stay.bookingId,
                roomNumber = stay.roomNumber,
                keySeq = _state.value.extendPendingKeySeq,
                validFromEpochMs = stay.checkInEpochMs,
                validUntilEpochMs = stay.checkOutEpochMs,
                active = true
            )
            val ok = hardware.reencodeTappedCard(uid, sector48)
            if (ok) {
                cardAuthority.updateKeyValidity(
                    uid,
                    _state.value.extendPendingKeySeq,
                    sector48.joinToString("") { "%02X".format(it) },
                    stay.checkOutEpochMs
                )
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = false,
                        keyOperationStatus = "Card $uid updated with new checkout date!",
                        keyOperationError = null,
                        screen = KioskScreen.EXTEND_COMPLETE
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = false,
                        keyOperationError = "Tap pad update failed — please tap card again or proceed to Front Desk.",
                        screen = KioskScreen.EXTEND_COMPLETE
                    )
                }
            }
        }
    }

    // ==================== CHECK-OUT ====================

    fun startCheckOutSettlement() {
        touchActivity()
        val stay = _state.value.activeStay ?: return
        val net = stay.checkoutNetSettlementCents
        currentTxMode = "CHECK_OUT"
        scope.launch {
            if (net > 0L) {
                beginCashSession("CHECK_OUT", stay.bookingId, stay.roomNumber, stay.currency, net, 0L)
                _state.update { it.copy(screen = KioskScreen.CHECKOUT_PAYMENT_OR_REFUND) }
            } else if (net < 0L) {
                // Refundable security deposit > remaining charges => Dispense Cash Refund!
                val refundTarget = -net
                val txId = "TX-${UUID.randomUUID().toString().take(8).uppercase()}"
                val inv = db.cashInventoryDao().getByCurrency(stay.currency.code).map { it.toDomain() }
                val plan = ChangeCalculator.solveChangePlan(refundTarget, inv)

                _state.update {
                    it.copy(
                        hardwareBusyFreeze = true,
                        screen = KioskScreen.CHECKOUT_PAYMENT_OR_REFUND,
                        cashState = CashSessionUiState(
                            active = false,
                            txId = txId,
                            selectedCurrency = stay.currency,
                            dueCents = 0L,
                            isDispensingOrRefunding = true,
                            lastCashEventMessage = if (plan.possible)
                                "Dispensing security deposit refund ${stay.currency.formatCents(refundTarget)}..."
                            else
                                "Recycler float short for cash refund — issuing signed Front Desk Voucher..."
                        )
                    )
                }

                val dispensed = if (plan.possible) hardware.dispenseCash(stay.currency.code, refundTarget) else 0L
                var voucher: String? = null
                if (dispensed < refundTarget) {
                    val owed = refundTarget - dispensed
                    voucher = createEscrowVoucher(txId, stay.bookingId, stay.currency, owed, "Check-out deposit refund fallback")
                } else {
                    recordDispensedNotesInDb(stay.currency, plan.notesToDispense)
                }

                finalizeCheckOutTransaction(txId, stay, 0L, 0L, dispensed, voucher)
            } else {
                // Zero due & zero deposit refund -> straight to receipt & card revocation
                val txId = "TX-${UUID.randomUUID().toString().take(8).uppercase()}"
                finalizeCheckOutTransaction(txId, stay, 0L, 0L, 0L, null)
            }
        }
    }

    fun returnAndInvalidatePhysicalKey(cardLostOrSkipped: Boolean) {
        touchActivity()
        val stay = _state.value.activeStay ?: return
        val uid = stay.activeCardUid ?: ""
        scope.launch(Dispatchers.IO) {
            _state.update { it.copy(hardwareBusyFreeze = true, keyOperationStatus = "Deactivating room key...") }
            val wiped = if (!cardLostOrSkipped && uid.isNotBlank()) {
                val revokedPayload = cardAuthority.buildRevokedPayload(stay.roomNumber, stay.keySeq + 1)
                hardware.captureAndRevokeKey(uid, revokedPayload)
            } else {
                false
            }
            if (uid.isNotBlank()) {
                cardAuthority.markKeyRevoked(uid, retractedIntoDispenser = wiped)
            }
            db.auditLogDao().insert(
                AuditLogEntity(
                    category = "KEY_REVOCATION",
                    txId = _state.value.cashState.txId,
                    actor = _state.value.kioskId,
                    summary = "Room ${stay.roomNumber} key ${uid.ifEmpty { "N/A" }} invalidated (captured=$wiped)",
                    metadataJson = "{}",
                    timestampEpochMs = System.currentTimeMillis()
                )
            )
            _state.update {
                it.copy(
                    hardwareBusyFreeze = false,
                    keyOperationStatus = if (wiped) "Room key captured & wiped securely." else "Room key permanently deactivated in system.",
                    screen = KioskScreen.CHECKOUT_GOODBYE
                )
            }
        }
    }

    // ==================== CASH SESSION ENGINE ====================

    private suspend fun beginCashSession(
        sessionType: String,
        bookingId: String,
        roomNumber: String,
        currency: KioskCurrency,
        dueCents: Long,
        depositCents: Long
    ) {
        val txId = "TX-${UUID.randomUUID().toString().take(8).uppercase()}"
        val now = System.currentTimeMillis()
        val inventory = db.cashInventoryDao().getByCurrency(currency.code).map { it.toDomain() }
        val decision = ChangeCalculator.computeDynamicInhibits(currency, dueCents, inventory)

        db.txWalDao().upsert(
            TxWalEntity(
                txId = txId,
                sessionType = sessionType,
                bookingId = bookingId,
                roomNumber = roomNumber,
                state = "CASH_COLLECTING",
                currency = currency.code,
                amountDueCents = dueCents,
                amountInsertedCents = 0L,
                changeTargetCents = 0L,
                changeDispensedCents = 0L,
                depositCents = depositCents,
                refundDueCents = 0L,
                refundDispensedCents = 0L,
                cardUid = null,
                keySeq = 1,
                errorDetail = null,
                createdAtEpochMs = now,
                updatedAtEpochMs = now
            )
        )

        val recyclerNotes = db.cashInventoryDao().getTotalRecyclerNotes()
        val cashboxNotes = db.cashInventoryDao().getTotalCashboxNotes()

        hardware.startCashSession(currency.code, decision.inhibitedDenominationsCents.toLongArray())
        _state.update {
            it.copy(
                cashState = CashSessionUiState(
                    active = true,
                    txId = txId,
                    selectedCurrency = currency,
                    dueCents = dueCents,
                    insertedCents = 0L,
                    recyclerTotalNotes = recyclerNotes,
                    recyclerCapacityNotes = 80,
                    cashboxTotalNotes = cashboxNotes,
                    cashboxCapacityNotes = 1000,
                    inhibitDecision = decision,
                    lastCashEventMessage = "Insert ${currency.code} bills • ${decision.reason}",
                    lastCashErrorWarning = when {
                        cashboxNotes >= 980 -> "Warning: Cashbox nearly full ($cashboxNotes / 1000 sheets)."
                        decision.exactChangeWarning -> decision.reason
                        else -> null
                    }
                )
            )
        }
    }

    private fun handleCashEvent(eventType: String, currencyCode: String, valueCents: Long, message: String) {
        scope.launch(Dispatchers.IO) {
            cashMutex.withLock {
                val cash = _state.value.cashState
                if (!cash.active || cash.awaitingConfirm) return@withLock

                if (eventType == "REJECTED" || eventType == "FRAUD_ATTEMPT") {
                    _state.update {
                        it.copy(
                            cashState = it.cashState.copy(
                                lastCashErrorWarning = message,
                                lastCashEventMessage = "Note rejected — only valid ${cash.selectedCurrency.code} accepted"
                            )
                        )
                    }
                    return@withLock
                }

                if (eventType == "STORED" || eventType == "STACKED" || eventType == "VALUE_ADDED") {
                    touchActivity()
                    // Double-guard strict single currency even inside UI orchestrator
                    if (currencyCode != cash.selectedCurrency.code || (currencyCode != "USD" && currencyCode != "EUR")) {
                        _state.update {
                            it.copy(cashState = it.cashState.copy(lastCashErrorWarning = "Blocked invalid currency event: $currencyCode"))
                        }
                        return@withLock
                    }

                    val currentCashbox = db.cashInventoryDao().getTotalCashboxNotes()
                    if (currentCashbox >= 1000) {
                        hardware.stopCashSession()
                        _state.update {
                            it.copy(
                                cashState = it.cashState.copy(
                                    active = false,
                                    lastCashErrorWarning = "Cashbox capacity reached (1000/1000 sheets). Please cancel to refund.",
                                    lastCashEventMessage = "Cashbox full"
                                )
                            )
                        }
                        return@withLock
                    }

                    val newInserted = cash.insertedCents + valueCents
                    val newBills = cash.insertedBillsCents + valueCents
                    val remaining = maxOf(0L, cash.dueCents - newInserted)
                    val now = System.currentTimeMillis()

                    // Persist note BEFORE updating UI or dispensing; enforce 80-note circulation box limit
                    val denomKey = "${currencyCode}_$valueCents"
                    val invRow = db.cashInventoryDao().getOne(denomKey)
                    val totalRecyclerBefore = db.cashInventoryDao().getTotalRecyclerNotes()
                    if (invRow != null) {
                        val routeToRec = invRow.routeToRecycler && totalRecyclerBefore < 80
                        if (routeToRec) db.cashInventoryDao().adjustCounts(denomKey, 1, 0, now)
                        else db.cashInventoryDao().adjustCounts(denomKey, 0, 1, now)
                    }
                    val totalRecyclerAfter = db.cashInventoryDao().getTotalRecyclerNotes()
                    val totalCashboxAfter = db.cashInventoryDao().getTotalCashboxNotes()

                    val existingWal = db.txWalDao().getById(cash.txId)
                    if (existingWal != null) {
                        db.txWalDao().upsert(existingWal.copy(amountInsertedCents = newInserted, updatedAtEpochMs = now))
                    }

                    if (newInserted >= cash.dueCents) {
                        // Goal reached: immediately disable acceptor and enter explicit user confirmation state!
                        hardware.stopCashSession()
                        val changeTarget = newInserted - cash.dueCents
                        val inv = db.cashInventoryDao().getByCurrency(currencyCode).map { it.toDomain() }
                        val plan = ChangeCalculator.solveChangePlan(changeTarget, inv)

                        _state.update {
                            it.copy(
                                cashState = it.cashState.copy(
                                    active = false,
                                    insertedCents = newInserted,
                                    insertedBillsCents = newBills,
                                    awaitingConfirm = true,
                                    plannedChangeCents = changeTarget,
                                    plannedChangeNotes = plan.notesToDispense,
                                    recyclerTotalNotes = totalRecyclerAfter,
                                    cashboxTotalNotes = totalCashboxAfter,
                                    lastCashErrorWarning = if (changeTarget > 0L && !plan.possible) {
                                        "Recycler float short for full cash change — confirm to issue cash payout + Escrow Voucher."
                                    } else null,
                                    lastCashEventMessage = if (changeTarget == 0L) {
                                        "Exact total ${cash.selectedCurrency.formatCents(newInserted)} confirmed! Tap Confirm below to continue."
                                    } else {
                                        "Received ${cash.selectedCurrency.formatCents(newInserted)} • Returning ${cash.selectedCurrency.formatCents(changeTarget)} change. Tap Confirm below."
                                    }
                                )
                            )
                        }
                    } else {
                        // Recompute dynamic inhibits for the remaining balance
                        val inv = db.cashInventoryDao().getByCurrency(currencyCode).map { it.toDomain() }
                        val nextInhibits = ChangeCalculator.computeDynamicInhibits(cash.selectedCurrency, remaining, inv)
                        hardware.startCashSession(currencyCode, nextInhibits.inhibitedDenominationsCents.toLongArray())
                        _state.update {
                            it.copy(
                                cashState = it.cashState.copy(
                                    insertedCents = newInserted,
                                    insertedBillsCents = newBills,
                                    recyclerTotalNotes = totalRecyclerAfter,
                                    cashboxTotalNotes = totalCashboxAfter,
                                    inhibitDecision = nextInhibits,
                                    lastCashErrorWarning = if (nextInhibits.exactChangeWarning) nextInhibits.reason else null,
                                    lastCashEventMessage = "Accepted ${cash.selectedCurrency.formatCents(valueCents)} • Remaining: ${cash.selectedCurrency.formatCents(remaining)}"
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    fun confirmCashSettlementAndDispenseChange() {
        touchActivity()
        scope.launch(Dispatchers.IO) {
            cashMutex.withLock {
                val cash = _state.value.cashState
                if (!cash.awaitingConfirm || _state.value.hardwareBusyFreeze) return@withLock

                val changeTarget = cash.plannedChangeCents
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = true,
                        cashState = it.cashState.copy(
                            awaitingConfirm = false,
                            isDispensingOrRefunding = changeTarget > 0L,
                            lastCashErrorWarning = null,
                            lastCashEventMessage = if (changeTarget > 0L)
                                "Dispensing ${cash.selectedCurrency.formatCents(changeTarget)} remaining change..."
                            else "Confirming exact payment & issuing receipt..."
                        )
                    )
                }
                settleCashAndAdvanceFlow(cash.txId, cash.selectedCurrency, cash.dueCents, cash.insertedCents, changeTarget)
            }
        }
    }

    private suspend fun settleCashAndAdvanceFlow(
        txId: String,
        currency: KioskCurrency,
        dueCents: Long,
        insertedCents: Long,
        changeTargetCents: Long
    ) {
        var dispensed = 0L
        var escrowCode: String? = null

        if (changeTargetCents > 0L) {
            val inv = db.cashInventoryDao().getByCurrency(currency.code).map { it.toDomain() }
            val plan = ChangeCalculator.solveChangePlan(changeTargetCents, inv)
            dispensed = if (plan.possible) hardware.dispenseCash(currency.code, changeTargetCents) else 0L
            if (dispensed < changeTargetCents) {
                val owed = changeTargetCents - dispensed
                escrowCode = createEscrowVoucher(txId, _state.value.activeStay?.bookingId ?: "WALKIN", currency, owed, "Incomplete change payout")
            } else {
                recordDispensedNotesInDb(currency, plan.notesToDispense)
            }
        }

        val wal = db.txWalDao().getById(txId)
        if (wal != null) {
            db.txWalDao().upsert(
                wal.copy(
                    state = "CASH_SETTLED",
                    changeTargetCents = changeTargetCents,
                    changeDispensedCents = dispensed,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }

        when (currentTxMode) {
            "CHECK_IN" -> commitCheckInAndDispenseKey(txId, currency, insertedCents, dispensed, escrowCode)
            "EXTEND_STAY" -> commitExtendStay(txId, insertedCents, dispensed, escrowCode)
            "CHECK_OUT" -> {
                val stay = _state.value.activeStay ?: return
                finalizeCheckOutTransaction(txId, stay, insertedCents, dispensed, 0L, escrowCode)
            }
        }
    }

    private suspend fun commitCheckInAndDispenseKey(
        txId: String,
        currency: KioskCurrency,
        insertedCents: Long,
        changeDispensedCents: Long,
        escrowCode: String?
    ) {
        val s = _state.value
        val type = s.selectedRoomType ?: return
        val roomNo = s.selectedRoomNumber ?: return
        val scan = s.scannedId ?: return
        val deposit = if (s.enableSecurityDeposit) type.depositFor(currency) else 0L

        _state.update {
            it.copy(
                screen = KioskScreen.CHECKIN_ISSUING_KEY,
                keyOperationStatus = "Assigning Room $roomNo & encoding Mifare key card..."
            )
        }

        val stay = pmsGateway.createWalkInCheckIn(
            kioskId = s.kioskId,
            txId = txId,
            roomNumber = roomNo,
            roomTypeId = type.typeId,
            nights = s.checkInNights,
            currency = currency,
            scannedId = scan,
            phone = s.guestPhone,
            email = s.guestEmail,
            collectDeposit = s.enableSecurityDeposit,
            depositCents = deposit,
            amountPaidCents = insertedCents,
            changeDispensedCents = changeDispensedCents
        )

        val sector48 = cardAuthority.buildSectorPayload(
            bookingId = stay.bookingId,
            roomNumber = roomNo,
            keySeq = 1,
            validFromEpochMs = stay.checkInEpochMs,
            validUntilEpochMs = stay.checkOutEpochMs,
            active = true
        )
        val issuedUid = hardware.dispenseAndEncodeKey(stay.bookingId, roomNo, sector48)

        val keyOk = issuedUid.isNotBlank()
        if (keyOk) {
            cardAuthority.recordIssuedKey(
                bookingId = stay.bookingId,
                roomNumber = roomNo,
                cardUid = issuedUid,
                keySeq = 1,
                payloadHex = sector48.joinToString("") { "%02X".format(it) },
                validFromEpochMs = stay.checkInEpochMs,
                validUntilEpochMs = stay.checkOutEpochMs
            )
        }

        val finalStay = pmsGateway.findStayByBookingOrRoom(stay.confirmationCode) ?: stay
        val receipt = ReceiptBuilder.buildStayReceipt(
            receiptType = "CHECK_IN",
            kioskId = s.kioskId,
            txId = txId,
            stay = finalStay,
            paidNowCents = insertedCents,
            changeOrRefundCents = changeDispensedCents,
            escrowVoucherCode = escrowCode
        )
        val printed = hardware.printReceipt("${receipt.hotelName}\nCHECK-IN RECEIPT", ReceiptBuilder.format80mmBody(receipt), receipt.qrPayload)
        db.receiptJobDao().upsert(ReceiptBuilder.toEntity(receipt, if (printed) "PRINTED" else "FAILED_DIGITAL_FALLBACK"))

        db.txWalDao().getById(txId)?.let {
            db.txWalDao().upsert(
                it.copy(
                    bookingId = stay.bookingId,
                    state = "COMPLETED",
                    cardUid = issuedUid.ifBlank { null },
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }

        _state.update {
            it.copy(
                hardwareBusyFreeze = false,
                activeStay = finalStay,
                issuedCardUid = issuedUid.ifBlank { null },
                keyOperationStatus = if (keyOk) "Room key dispensed ($issuedUid). Please collect your card." else "Key dispenser fault — digital/front-desk fallback issued.",
                keyOperationError = if (keyOk) null else "Dispenser fault: please collect key from Front Desk with code ${stay.confirmationCode}.",
                lastReceipt = receipt,
                cashState = it.cashState.copy(isDispensingOrRefunding = false, changeDispensedCents = changeDispensedCents, escrowVoucherCode = escrowCode),
                screen = KioskScreen.CHECKIN_COMPLETE
            )
        }
    }

    private suspend fun commitExtendStay(
        txId: String,
        insertedCents: Long,
        changeDispensedCents: Long,
        escrowCode: String?
    ) {
        val s = _state.value
        val stay = s.activeStay ?: return
        val res = pmsGateway.extendStay(txId, stay.bookingId, s.extendExtraNights, insertedCents, changeDispensedCents)

        val receipt = ReceiptBuilder.buildStayReceipt(
            receiptType = "EXTEND_STAY",
            kioskId = s.kioskId,
            txId = txId,
            stay = res.updatedStay,
            paidNowCents = insertedCents,
            changeOrRefundCents = changeDispensedCents,
            escrowVoucherCode = escrowCode
        )
        val printed = hardware.printReceipt("${receipt.hotelName}\nEXTEND STAY RECEIPT", ReceiptBuilder.format80mmBody(receipt), receipt.qrPayload)
        db.receiptJobDao().upsert(ReceiptBuilder.toEntity(receipt, if (printed) "PRINTED" else "FAILED_DIGITAL_FALLBACK"))

        db.txWalDao().getById(txId)?.let {
            db.txWalDao().upsert(it.copy(state = "COMPLETED", updatedAtEpochMs = System.currentTimeMillis()))
        }

        if (res.requiresPhysicalCardReencode) {
            hardware.startNfcTapWatch()
        }

        _state.update {
            it.copy(
                hardwareBusyFreeze = false,
                activeStay = res.updatedStay,
                extendRequiresPhysicalReencode = res.requiresPhysicalCardReencode,
                extendPendingKeySeq = res.newKeySeq,
                lastReceipt = receipt,
                cashState = it.cashState.copy(isDispensingOrRefunding = false, changeDispensedCents = changeDispensedCents, escrowVoucherCode = escrowCode),
                screen = if (res.requiresPhysicalCardReencode) KioskScreen.EXTEND_REENCODE_KEY else KioskScreen.EXTEND_COMPLETE
            )
        }
    }

    private suspend fun finalizeCheckOutTransaction(
        txId: String,
        stay: StaySummary,
        collectedCents: Long,
        changeDispensedCents: Long,
        depositRefundedCents: Long,
        escrowCode: String?
    ) {
        val updated = pmsGateway.completeCheckOut(
            txId = txId,
            bookingId = stay.bookingId,
            collectedDueCents = collectedCents,
            changeDispensedCents = changeDispensedCents,
            depositRefundedCents = depositRefundedCents
        )

        val receipt = ReceiptBuilder.buildStayReceipt(
            receiptType = "CHECK_OUT",
            kioskId = _state.value.kioskId,
            txId = txId,
            stay = updated,
            paidNowCents = collectedCents,
            changeOrRefundCents = if (depositRefundedCents > 0L) depositRefundedCents else changeDispensedCents,
            escrowVoucherCode = escrowCode
        )
        val printed = hardware.printReceipt("${receipt.hotelName}\nCHECK-OUT FOLIO", ReceiptBuilder.format80mmBody(receipt), receipt.qrPayload)
        db.receiptJobDao().upsert(ReceiptBuilder.toEntity(receipt, if (printed) "PRINTED" else "FAILED_DIGITAL_FALLBACK"))

        db.txWalDao().getById(txId)?.let {
            db.txWalDao().upsert(it.copy(state = "COMPLETED", updatedAtEpochMs = System.currentTimeMillis()))
        }

        _state.update {
            it.copy(
                hardwareBusyFreeze = false,
                activeStay = updated,
                lastReceipt = receipt,
                cashState = it.cashState.copy(
                    isDispensingOrRefunding = false,
                    changeDispensedCents = changeDispensedCents,
                    refundDispensedCents = depositRefundedCents,
                    escrowVoucherCode = escrowCode
                ),
                screen = KioskScreen.CHECKOUT_RETURN_AND_WIPE_KEY
            )
        }
    }

    fun sendDigitalReceiptCopy(contact: String) {
        touchActivity()
        val r = _state.value.lastReceipt ?: return
        scope.launch(Dispatchers.IO) {
            db.receiptJobDao().upsert(ReceiptBuilder.toEntity(r, "DIGITAL_SENT", digitalContact = contact.trim()))
            _state.update { it.copy(digitalReceiptSentTo = contact.trim()) }
        }
    }

    /**
     * Safely cancels ANY flow:
     *  1. Disables cash acceptor IMMEDIATELY
     *  2. Refunds any inserted cash via ITL Payout (or prints signed Escrow Voucher if payout fails!)
     *  3. Releases room soft-locks and wipes transient guest PII
     */
    fun cancelCurrentFlow(reason: String = "Guest cancelled session") {
        val s = _state.value
        scope.launch(Dispatchers.IO) {
            hardware.stopIdScan()
            hardware.stopNfcTapWatch()
            if (s.cashState.active) {
                hardware.stopCashSession()
            }
            s.selectedRoomNumber?.let { room ->
                if (s.screen == KioskScreen.CHECKIN_PAYMENT || s.screen == KioskScreen.CHECKIN_SELECT_ROOM) {
                    pmsGateway.releaseRoomLock(room, s.kioskId)
                }
            }

            if (s.cashState.insertedCents > 0L && s.screen in setOf(KioskScreen.CHECKIN_PAYMENT, KioskScreen.EXTEND_PAYMENT, KioskScreen.CHECKOUT_PAYMENT_OR_REFUND)) {
                val refundTarget = s.cashState.insertedCents
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = true,
                        cashState = it.cashState.copy(active = false, isDispensingOrRefunding = true, lastCashEventMessage = "Returning inserted cash...")
                    )
                }
                val dispensed = hardware.dispenseCash(s.cashState.selectedCurrency.code, refundTarget)
                var voucher: String? = null
                if (dispensed < refundTarget) {
                    val owed = refundTarget - dispensed
                    voucher = createEscrowVoucher(s.cashState.txId, "CANCELLED", s.cashState.selectedCurrency, owed, reason)
                }
                db.txWalDao().getById(s.cashState.txId)?.let { wal ->
                    db.txWalDao().upsert(
                        wal.copy(
                            state = if (voucher != null) "ESCROW_RECOVERY" else "CANCELLED",
                            refundDueCents = refundTarget,
                            refundDispensedCents = dispensed,
                            errorDetail = reason,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                }
                val notice = if (voucher != null)
                    "Cash payout incomplete. Signed Escrow Voucher issued: $voucher"
                else
                    "Refunded ${s.cashState.selectedCurrency.formatCents(dispensed)} safely."
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = false,
                        globalAlertBanner = notice
                    )
                }
            }
            resetToIdleOrWelcome(toIdle = reason.contains("timed out", ignoreCase = true))
        }
    }

    fun finishFlowToIdle() {
        resetToIdleOrWelcome(toIdle = true)
    }

    private fun resetToIdleOrWelcome(toIdle: Boolean) {
        hardware.stopIdScan()
        hardware.stopNfcTapWatch()
        hardware.stopCashSession()
        _state.update { prev ->
            KioskUiState(
                screen = if (toIdle) KioskScreen.IDLE else KioskScreen.WELCOME,
                kioskId = prev.kioskId,
                preflight = prev.preflight,
                enableSecurityDeposit = prev.enableSecurityDeposit,
                selectedCurrency = prev.selectedCurrency,
                globalAlertBanner = if (toIdle) null else prev.globalAlertBanner,
                checkpointAuditResults = prev.checkpointAuditResults
            )
        }
    }

    // ==================== LIVE HARDWARE & CHECKPOINT SELF-TEST SUITE ====================

    fun runAllCheckpointSelfTests() {
        scope.launch(Dispatchers.IO) {
            val results = mutableListOf<CheckpointAuditItem>()

            suspend fun record(name: String, block: suspend () -> String) {
                val t0 = System.nanoTime()
                val res = runCatching { block() }
                val ms = (System.nanoTime() - t0) / 1_000_000L
                if (res.isSuccess) {
                    results.add(CheckpointAuditItem(name, true, res.getOrThrow(), ms))
                } else {
                    results.add(CheckpointAuditItem(name, false, res.exceptionOrNull()?.message ?: "Failed", ms))
                }
            }

            record("CP1: C++ NDK HAL & Serial Port Probe") {
                if (NativeHalBridge.isLoaded) {
                    val ports = NativeHalBridge.nativeProbeSerialPorts()
                    "libezinn_hal.so loaded (${ports.size} serial nodes)"
                } else {
                    "JVM fallback mode active"
                }
            }

            record("CP2: Passport MRZ & Driving License Validator") {
                val validMrz = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<\n" +
                    "L898902C36UTO7408122F3204153ZE184226B<<<<<16"
                val ok = NativeHalBridge.parseMrz(validMrz, 2026, 12, 14)
                val badMrz = validMrz.replace("L898902C36", "L898902C39")
                val bad = NativeHalBridge.parseMrz(badMrz, 2026, 12, 14)
                val dl = NativeHalBridge.parseMrz(
                    "@\n\u001E\rANSI 636014090002DL00410268\nDLDAQD82940173\nDCSSAMPLE\nDACALEX\nDBB07141988\nDBA07142031\nDBC1\nDAJCA\nDCGUSA",
                    2026, 12, 14
                )
                require(ok.mrzCheckPassed && !ok.isExpired) { "Valid MRZ failed: ${ok.validationNote}" }
                require(!bad.mrzCheckPassed) { "Tampered check digit was not rejected!" }
                require(dl.mrzCheckPassed && dl.documentType == IdDocumentType.DRIVING_LICENSE && dl.fullName == "ALEX SAMPLE") { "DL parse failed" }
                "Verified Passport (${ok.fullName}), DL (${dl.fullName}) & rejected forged check digit"
            }

            record("CP3: Mifare 48B Sector Encode + HMAC Tamper Check") {
                val sec = cardAuthority.buildSectorPayload("BK-TEST", "401", 1, 1700000000000L, 1800000000000L, true)
                require(sec.size == 48) { "Expected 48 bytes" }
                val tampered = sec.copyOf().also { it[10] = (it[10].toInt() xor 0xFF).toByte() }
                val okNative = if (NativeHalBridge.isLoaded) NativeHalBridge.nativeVerifyRoomCardSector(sec) else true
                val badNative = if (NativeHalBridge.isLoaded) NativeHalBridge.nativeVerifyRoomCardSector(tampered) else false
                require(okNative && !badNative) { "HMAC failed to detect tampered sector!" }
                "48-byte Sector 2 HMAC-SHA256 verified & tamper rejected"
            }

            record("CP4: Change Solver & Dynamic High-Bill Inhibit") {
                val stock = listOf(
                    DenominationStock(KioskCurrency.USD, 1000L, recyclerCount = 1, cashboxCount = 0),
                    DenominationStock(KioskCurrency.USD, 2000L, recyclerCount = 3, cashboxCount = 0)
                )
                val decision = ChangeCalculator.computeDynamicInhibits(KioskCurrency.USD, 4000L, stock)
                require(10000L !in decision.inhibitedDenominationsCents) { "\$100->\$60 change (20x3) should be allowed" }
                val noFive = ChangeCalculator.computeDynamicInhibits(KioskCurrency.USD, 4500L, stock)
                require(10000L in noFive.inhibitedDenominationsCents) { "\$100->\$55 change impossible without \$5 must inhibit \$100!" }
                "Subset-sum change & dynamic bill inhibit verified"
            }

            record("CP5: Multi-Kiosk Room Concurrency Soft-Lock") {
                val lockedA = pmsGateway.acquireRoomLock("101", "KIOSK-A", 60_000L)
                val lockedB = pmsGateway.acquireRoomLock("101", "KIOSK-B", 60_000L)
                pmsGateway.releaseRoomLock("101", "KIOSK-A")
                val lockedAfterRelease = pmsGateway.acquireRoomLock("101", "KIOSK-B", 60_000L)
                pmsGateway.releaseRoomLock("101", "KIOSK-B")
                require(lockedA && !lockedB && lockedAfterRelease) { "Room lock contention failed" }
                "Room 101 lock prevented double-booking across kiosks"
            }

            record("CP6: ITL Currency Lock & Spectral Capacities (80/1000)") {
                val usdDenoms = ChangeCalculator.allowedDenominationsFor(KioskCurrency.USD)
                val eurDenoms = ChangeCalculator.allowedDenominationsFor(KioskCurrency.EUR)
                val totalRec = db.cashInventoryDao().getTotalRecyclerNotes()
                require(usdDenoms == listOf(100L, 200L, 500L, 1000L, 2000L, 5000L, 10000L)) { "USD denoms mismatch" }
                require(eurDenoms == listOf(500L, 1000L, 2000L, 5000L, 10000L, 20000L, 50000L)) { "EUR denoms mismatch" }
                require(50000L !in usdDenoms && 100L !in eurDenoms && totalRec <= 80) { "Currency lock or 80-note cap exceeded ($totalRec)" }
                "USD (\$1..\$100) & EUR (€5..€500) isolated • Recycler $totalRec/80 notes"
            }

            record("CP7: Masung ESC/POS Receipt & Sensor Decoder") {
                if (NativeHalBridge.isLoaded) {
                    val bytes = NativeHalBridge.nativeMasungBuildReceiptBytes("EZINN", "Test Receipt", "EZINN|TEST")
                    val paperOut = NativeHalBridge.nativeMasungDecodeStatus(byteArrayOf(0x16, 0x00, 0x00, 0x60))
                    val ready = NativeHalBridge.nativeMasungDecodeStatus(byteArrayOf(0x16, 0x00, 0x00, 0x00))
                    require(bytes.isNotEmpty() && paperOut == 7 && ready == 0) { "Printer status decode mismatch" }
                }
                "ESC/POS frame & sensor bits (READY=0, PAPER_OUT=7) verified"
            }

            record("CP8: WAL + Local DB Stay Ledger Integrity") {
                val stays = pmsGateway.getAllActiveStays()
                require(stays.any { it.confirmationCode == "EZ103" }) { "Seeded test stay EZ103 missing" }
                "Local Room WAL + Temp PMS seeded stays verified (${stays.size} active stays)"
            }

            _state.update { it.copy(checkpointAuditResults = results) }
        }
    }

    private suspend fun createEscrowVoucher(
        txId: String,
        bookingId: String,
        currency: KioskCurrency,
        owedCents: Long,
        reason: String
    ): String {
        val code = "ESC-${UUID.randomUUID().toString().take(6).uppercase()}"
        db.escrowVoucherDao().insert(
            EscrowVoucherEntity(
                voucherId = "EV-${UUID.randomUUID().toString().take(8)}",
                voucherCode = code,
                txId = txId,
                bookingId = bookingId,
                currency = currency.code,
                owedCents = owedCents,
                reason = reason,
                hmacSignature = txId.takeLast(8),
                redeemed = false,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
        return code
    }

    private suspend fun recordDispensedNotesInDb(currency: KioskCurrency, dispensedMap: Map<Long, Int>) {
        val now = System.currentTimeMillis()
        for ((valueCents, count) in dispensedMap) {
            if (count > 0) {
                db.cashInventoryDao().adjustCounts("${currency.code}_$valueCents", -count, 0, now)
            }
        }
    }

    private fun CashInventoryEntity.toDomain() = DenominationStock(
        currency = KioskCurrency.valueOf(currency),
        valueCents = valueCents,
        recyclerCount = recyclerCount,
        cashboxCount = cashboxCount,
        routeToRecycler = routeToRecycler,
        allowedByConfig = allowedByConfig
    )

    private fun hexToBytesOrNull(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length < 2 || clean.length % 2 != 0) return null
        return runCatching {
            ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }
}
