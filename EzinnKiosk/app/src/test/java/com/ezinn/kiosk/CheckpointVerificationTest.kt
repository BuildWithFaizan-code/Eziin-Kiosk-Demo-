package com.ezinn.kiosk

import com.ezinn.kiosk.domain.cash.ChangeCalculator
import com.ezinn.kiosk.domain.model.DenominationStock
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.domain.model.IdDocumentType
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.domain.model.RoomInfo
import com.ezinn.kiosk.domain.model.RoomStatus
import com.ezinn.kiosk.domain.pms.RoomCardPayloadCodec
import com.ezinn.kiosk.hardware.hal.SimulatorEngine
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointVerificationTest {

    @Test
    fun checkpoint1_changeSolverNonGreedyAndDynamicInhibit() {
        // Recycler has $10 x 1 and $20 x 3 (NO $5 bills!)
        val stock = listOf(
            DenominationStock(KioskCurrency.USD, 1000L, recyclerCount = 1, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 2000L, recyclerCount = 3, cashboxCount = 0)
        )
        // Due = $40. If guest inserts $100 -> change $60 = 20x3 (must succeed via backtracking even without $50!)
        val plan60 = ChangeCalculator.solveChangePlan(6000L, stock)
        assertTrue(plan60.possible)
        assertEquals(3, plan60.notesToDispense[2000L])

        val allow100 = ChangeCalculator.computeDynamicInhibits(KioskCurrency.USD, 4000L, stock)
        assertTrue(10000L in allow100.allowedDenominationsCents)

        // Due = $45. If guest inserts $100 -> change $55 is IMPOSSIBLE without $5 bill -> $100 MUST be inhibited!
        val block100 = ChangeCalculator.computeDynamicInhibits(KioskCurrency.USD, 4500L, stock)
        assertTrue(10000L in block100.inhibitedDenominationsCents)
        assertTrue(block100.exactChangeWarning)
    }

    @Test
    fun checkpoint2_icao9303MrzValidExpiredAndTamperRejection() {
        val validPassport = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<\n" +
            "L898902C36UTO7408122F3204153ZE184226B<<<<<16"
        val res = NativeHalBridge.parseMrzJvm(validPassport, 2026, 12, 14)
        assertTrue(res.mrzCheckPassed)
        assertFalse(res.isExpired)
        assertEquals("ANNA MARIA ERIKSSON", res.fullName)
        assertEquals("L898902C3", res.documentNumber)
        assertEquals("UTO", res.nationality)
        assertEquals("1974-08-12", res.dateOfBirth)
        assertEquals("2032-04-15", res.expiryDate)

        // Expired passport check (expiry 2021-01-01)
        val expiredMrz = "P<USASMITH<<JOHN<<<<<<<<<<<<<<<<<<<<<<<<<<<<\n" +
            "5429812344USA8807146M2101015<<<<<<<<<<<<<<00"
        val exp = NativeHalBridge.parseMrzJvm(expiredMrz, 2026, 12, 14)
        assertTrue(exp.mrzCheckPassed)
        assertTrue(exp.isExpired)

        // Tampered document check digit
        val forged = validPassport.replace("L898902C36", "L898902C39")
        val bad = NativeHalBridge.parseMrzJvm(forged, 2026, 12, 14)
        assertFalse(bad.mrzCheckPassed)

        // TD1 ID Card
        val td1 = "IDUTOD231458907<<<<<<<<<<<<<<<\n" +
            "7408122F3204153UTO<<<<<<<<<<<2\n" +
            "ERIKSSON<<ANNA<MARIA<<<<<<<<<<"
        val td1Res = NativeHalBridge.parseMrzJvm(td1, 2026, 12, 14)
        assertTrue(td1Res.mrzCheckPassed)
        assertEquals(IdDocumentType.NATIONAL_ID, td1Res.documentType)
        assertEquals("ANNA MARIA ERIKSSON", td1Res.fullName)
    }

    @Test
    fun checkpoint3_roomCardSector48HmacEncodeAndTamperDetection() {
        val sector = RoomCardPayloadCodec.encodeJvm(
            bookingId = "BK-103",
            roomNumber = "103",
            keySeq = 2,
            validFromSec = 1700000000L,
            validUntilSec = 1700172800L,
            active = true
        )
        assertEquals(48, sector.size)
        val decoded = RoomCardPayloadCodec.decode48Bytes(sector)
        assertTrue(decoded.validMagic)
        assertTrue(decoded.hmacValid)
        assertTrue(decoded.activeFlag)
        assertEquals("103", decoded.roomNumber)
        assertEquals(2, decoded.keySeq)

        // Tamper 1 byte in room number -> HMAC must fail!
        val tampered = sector.copyOf().also { it[5] = '9'.code.toByte() }
        val decodedBad = RoomCardPayloadCodec.decode48Bytes(tampered)
        assertFalse(decodedBad.hmacValid)

        // Revoked payload
        val revoked = RoomCardPayloadCodec.encodeJvm("REVOKED", "103", 3, 0L, 0L, false)
        val decRev = RoomCardPayloadCodec.decode48Bytes(revoked)
        assertTrue(decRev.hmacValid)
        assertFalse(decRev.activeFlag)
    }

    @Test
    fun checkpoint4_simulatorSingleCurrencyLockAndHardwareFaultIsolation() {
        val sim = SimulatorEngine()
        assertTrue(sim.startCashSession("USD", longArrayOf(10000L)))

        // Valid USD $20 accepted
        assertTrue(sim.validateInsertedBill("USD", 2000L).first)
        // Inhibited USD $100 rejected
        assertFalse(sim.validateInsertedBill("USD", 10000L).first)
        // EUR rejected when locked to USD
        assertFalse(sim.validateInsertedBill("EUR", 2000L).first)
        // Prohibited currency GBP strictly rejected
        val gbp = sim.validateInsertedBill("GBP", 2000L)
        assertFalse(gbp.first)
        assertTrue(gbp.second.contains("PROHIBITED_CURRENCY"))

        // Card dispense -> re-encode -> revoke cycle
        val s1 = RoomCardPayloadCodec.encodeJvm("BK-9", "401", 1, 100L, 200L, true)
        val uid = sim.dispenseAndEncodeNewCard(s1)
        assertNotNull(uid)
        assertTrue(sim.readVirtualCardSectorHex(uid!!).isNotEmpty())

        val s2 = RoomCardPayloadCodec.encodeJvm("BK-9", "401", 2, 100L, 300L, true)
        assertTrue(sim.reencodeCard(uid, s2))

        val revoked = RoomCardPayloadCodec.encodeJvm("REVOKED", "401", 3, 0L, 0L, false)
        assertTrue(sim.captureAndRevokeCard(uid, revoked))

        // Fault injection blocks only affected device
        sim.setDeviceFault(DeviceType.MASUNG_PRINTER, true, "PAPER_OUT")
        assertFalse(sim.printReceipt())
        sim.setDeviceFault(DeviceType.MASUNG_PRINTER, false, "")
        assertTrue(sim.printReceipt())
    }

    @Test
    fun checkpoint5_drivingLicenseAndPerRoomPricingAndSpectralDenominations() {
        // 1. Exact USD ($1, $2, $5, $10, $20, $50, $100) & EUR (5, 10, 20, 50, 100, 200, 500) support
        assertEquals(
            listOf(100L, 200L, 500L, 1000L, 2000L, 5000L, 10000L),
            ChangeCalculator.allowedDenominationsFor(KioskCurrency.USD)
        )
        assertEquals(
            listOf(500L, 1000L, 2000L, 5000L, 10000L, 20000L, 50000L),
            ChangeCalculator.allowedDenominationsFor(KioskCurrency.EUR)
        )

        val sim = SimulatorEngine()
        assertTrue(sim.startCashSession("USD", longArrayOf()))
        assertTrue(sim.validateInsertedBill("USD", 200L).first) // $2 bill accepted
        assertFalse(sim.validateInsertedBill("USD", 300L).first) // Invalid $3 rejected
        sim.stopCashSession()

        assertTrue(sim.startCashSession("EUR", longArrayOf()))
        assertTrue(sim.validateInsertedBill("EUR", 50000L).first) // €500 accepted in EUR mode
        sim.stopCashSession()

        // 2. US AAMVA PDF417 Driving License exact extraction + review readiness
        val usDl = "@\n\u001E\rANSI 636014090002DL00410268\n" +
            "DLDAQD82940173\nDCSSAMPLE\nDACALEX\nDADROBERT\nDBB07141988\nDBA07142031\nDBC1\nDAJCA\nDCGUSA"
        val usDlRes = NativeHalBridge.parseMrzJvm(usDl, 2026, 12, 14)
        assertTrue(usDlRes.mrzCheckPassed)
        assertFalse(usDlRes.isExpired)
        assertEquals(IdDocumentType.DRIVING_LICENSE, usDlRes.documentType)
        assertEquals("D82940173", usDlRes.documentNumber)
        assertEquals("ALEX ROBERT SAMPLE", usDlRes.fullName)
        assertEquals("1988-07-14", usDlRes.dateOfBirth)
        assertEquals("2031-07-14", usDlRes.expiryDate)

        // EU TD1 Driving License + Expired DL rejection
        val euDl = "DLDEUD918402159<<<<<<<<<<<<<<<\n8905215M3308154DEU<<<<<<<<<<<2\nWEBER<<LUKAS<<<<<<<<<<<<<<<<<<"
        val euDlRes = NativeHalBridge.parseMrzJvm(euDl, 2026, 12, 14)
        assertTrue(euDlRes.mrzCheckPassed && !euDlRes.isExpired)
        assertEquals(IdDocumentType.DRIVING_LICENSE, euDlRes.documentType)
        assertEquals("LUKAS WEBER", euDlRes.fullName)

        val expiredDl = usDl.replace("DBA07142031", "DBA07142024")
        val expDlRes = NativeHalBridge.parseMrzJvm(expiredDl, 2026, 12, 14)
        assertTrue(expDlRes.isExpired)

        // 3. Per-room pricing + exact overpayment change plan
        val room202 = RoomInfo("202", "DLX_KING", 2, "Corner Skyline Suite", 16500L, 15500L, RoomStatus.AVAILABLE)
        assertEquals(16500L, room202.rateFor(KioskCurrency.USD))
        assertEquals(15500L, room202.rateFor(KioskCurrency.EUR))

        // Guest pays $200 cash for 1 night in Room 202 ($165) -> change due back = $35 ($20x1 + $10x1 + $5x1)
        val stock = listOf(
            DenominationStock(KioskCurrency.USD, 100L, recyclerCount = 8, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 200L, recyclerCount = 4, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 500L, recyclerCount = 8, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 1000L, recyclerCount = 8, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 2000L, recyclerCount = 6, cashboxCount = 0)
        )
        val changePlan = ChangeCalculator.solveChangePlan(20000L - room202.rateFor(KioskCurrency.USD), stock)
        assertTrue(changePlan.possible)
        assertEquals(3500L, changePlan.totalCents)
    }
}
