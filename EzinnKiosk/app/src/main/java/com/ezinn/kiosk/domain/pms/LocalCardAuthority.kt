package com.ezinn.kiosk.domain.pms

import com.ezinn.kiosk.data.local.KioskDatabase
import com.ezinn.kiosk.data.local.entities.RoomKeyEntity
import com.ezinn.kiosk.domain.model.CardVerificationResult
import com.ezinn.kiosk.domain.ports.IKeyCardAuthority
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure deterministic Mifare 48-byte (3 x 16-byte blocks in Sector 2) room key codec + HMAC-SHA256 signer.
 * Delegates cryptographic framing to C++ NDK via [NativeHalBridge] on Android runtime,
 * with a bit-identical pure JVM implementation for host unit tests and fallback safety.
 */
object RoomCardPayloadCodec {
    private const val MAGIC = 0x455A // "EZ"
    private const val VERSION: Byte = 1
    private val HOTEL_SIGNING_SECRET = "EZINN-KIOSK-LOCAL-CARD-AUTH-2026".toByteArray(Charsets.UTF_8)

    data class DecodedPayload(
        val validMagic: Boolean,
        val hmacValid: Boolean,
        val activeFlag: Boolean,
        val roomNumber: String,
        val keySeq: Int,
        val validFromSec: Long,
        val validUntilSec: Long,
        val bookingHash: Int
    )

    fun encode48Bytes(
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validFromEpochMs: Long,
        validUntilEpochMs: Long,
        active: Boolean
    ): ByteArray {
        if (NativeHalBridge.isLoaded) {
            val nativeOut = NativeHalBridge.encodeRoomCardSector(
                bookingId = bookingId,
                roomNumber = roomNumber,
                keySeq = keySeq,
                validFromSec = validFromEpochMs / 1000L,
                validUntilSec = validUntilEpochMs / 1000L,
                active = active
            )
            if (nativeOut != null && nativeOut.size == 48) {
                return nativeOut
            }
        }
        return encodeJvm(bookingId, roomNumber, keySeq, validFromEpochMs / 1000L, validUntilEpochMs / 1000L, active)
    }

    fun decode48Bytes(sectorBytes: ByteArray): DecodedPayload {
        if (sectorBytes.size < 48) {
            return DecodedPayload(false, false, false, "", 0, 0L, 0L, 0)
        }
        val buf = ByteBuffer.wrap(sectorBytes, 0, 48).order(ByteOrder.BIG_ENDIAN)
        val magic = buf.short.toInt() and 0xFFFF
        val version = buf.get()
        val active = buf.get().toInt() == 1
        val roomBytes = ByteArray(8)
        buf.get(roomBytes)
        val roomNumber = roomBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.US_ASCII)
        val bookingHash = buf.int
        val keySeq = buf.int
        val validFromSec = buf.long
        val validUntilSec = buf.long
        val reserved = buf.int
        val embeddedTag = ByteArray(8)
        buf.get(embeddedTag)

        val expectedTag = computeHmac8(sectorBytes.copyOfRange(0, 40))
        val hmacValid = expectedTag.contentEquals(embeddedTag)

        return DecodedPayload(
            validMagic = (magic == MAGIC && version == VERSION),
            hmacValid = hmacValid,
            activeFlag = active && reserved == 0,
            roomNumber = roomNumber,
            keySeq = keySeq,
            validFromSec = validFromSec,
            validUntilSec = validUntilSec,
            bookingHash = bookingHash
        )
    }

    internal fun encodeJvm(
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validFromSec: Long,
        validUntilSec: Long,
        active: Boolean
    ): ByteArray {
        val out = ByteArray(48)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(MAGIC.toShort()) // 2
        buf.put(VERSION) // 1
        buf.put(if (active) 1.toByte() else 0.toByte()) // 1
        val roomAscii = roomNumber.take(8).toByteArray(Charsets.US_ASCII)
        val roomSlot = ByteArray(8)
        roomAscii.copyInto(roomSlot)
        buf.put(roomSlot) // 8
        buf.putInt(bookingId.hashCode()) // 4
        buf.putInt(keySeq) // 4
        buf.putLong(validFromSec) // 8
        buf.putLong(validUntilSec) // 8
        buf.putInt(0) // 4 -> total 40 bytes

        val hmac8 = computeHmac8(out.copyOfRange(0, 40))
        buf.put(hmac8) // 8 -> total 48 bytes
        return out
    }

    private fun computeHmac8(data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(HOTEL_SIGNING_SECRET, "HmacSHA256"))
        return mac.doFinal(data).copyOfRange(0, 8)
    }
}

class LocalCardAuthority(private val db: KioskDatabase) : IKeyCardAuthority {

    private val pms = db.tempPmsDao()

    override fun buildSectorPayload(
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validFromEpochMs: Long,
        validUntilEpochMs: Long,
        active: Boolean
    ): ByteArray = RoomCardPayloadCodec.encode48Bytes(
        bookingId = bookingId,
        roomNumber = roomNumber,
        keySeq = keySeq,
        validFromEpochMs = validFromEpochMs,
        validUntilEpochMs = validUntilEpochMs,
        active = active
    )

    override fun buildRevokedPayload(roomNumber: String, keySeq: Int): ByteArray =
        RoomCardPayloadCodec.encode48Bytes(
            bookingId = "REVOKED",
            roomNumber = roomNumber,
            keySeq = keySeq,
            validFromEpochMs = 0L,
            validUntilEpochMs = 0L,
            active = false
        )

    override suspend fun verifyTappedCard(cardUid: String, sectorBytes: ByteArray?): CardVerificationResult {
        val cleanUid = cardUid.trim().uppercase()
        val dbKey = pms.getLatestKeyByUid(cleanUid)
            ?: return CardVerificationResult(
                valid = false,
                cardUid = cleanUid,
                bookingId = null,
                roomNumber = null,
                keySeq = 0,
                validUntilEpochMs = 0L,
                status = "UNKNOWN_CARD",
                reason = "Card UID $cleanUid is not registered to any active room."
            )

        if (dbKey.status != "ACTIVE") {
            return CardVerificationResult(
                valid = false,
                cardUid = cleanUid,
                bookingId = dbKey.bookingId,
                roomNumber = dbKey.roomNumber,
                keySeq = dbKey.keySeq,
                validUntilEpochMs = dbKey.validUntilEpochMs,
                status = dbKey.status,
                reason = "Room key was deactivated (${dbKey.status})."
            )
        }

        if (sectorBytes != null && sectorBytes.size >= 48) {
            val decoded = RoomCardPayloadCodec.decode48Bytes(sectorBytes)
            if (!decoded.validMagic || !decoded.hmacValid) {
                return CardVerificationResult(
                    valid = false,
                    cardUid = cleanUid,
                    bookingId = dbKey.bookingId,
                    roomNumber = dbKey.roomNumber,
                    keySeq = dbKey.keySeq,
                    validUntilEpochMs = dbKey.validUntilEpochMs,
                    status = "TAMPERED_OR_CORRUPT",
                    reason = "Card cryptographic signature failed verification."
                )
            }
            if (!decoded.activeFlag) {
                return CardVerificationResult(
                    valid = false,
                    cardUid = cleanUid,
                    bookingId = dbKey.bookingId,
                    roomNumber = dbKey.roomNumber,
                    keySeq = dbKey.keySeq,
                    validUntilEpochMs = dbKey.validUntilEpochMs,
                    status = "REVOKED_ON_CHIP",
                    reason = "Physical card chip is marked REVOKED."
                )
            }
        }

        return CardVerificationResult(
            valid = true,
            cardUid = cleanUid,
            bookingId = dbKey.bookingId,
            roomNumber = dbKey.roomNumber,
            keySeq = dbKey.keySeq,
            validUntilEpochMs = dbKey.validUntilEpochMs,
            status = "ACTIVE",
            reason = "Verified active room key for Room ${dbKey.roomNumber}"
        )
    }

    override suspend fun recordIssuedKey(
        bookingId: String,
        roomNumber: String,
        cardUid: String,
        keySeq: Int,
        payloadHex: String,
        validFromEpochMs: Long,
        validUntilEpochMs: Long
    ) {
        pms.upsertRoomKey(
            RoomKeyEntity(
                keyId = "KEY-${UUID.randomUUID().toString().take(8).uppercase()}",
                bookingId = bookingId,
                roomNumber = roomNumber,
                cardUid = cardUid.trim().uppercase(),
                keySeq = keySeq,
                payloadHex = payloadHex,
                status = "ACTIVE",
                validFromEpochMs = validFromEpochMs,
                validUntilEpochMs = validUntilEpochMs,
                issuedAtEpochMs = System.currentTimeMillis(),
                revokedAtEpochMs = null
            )
        )
    }

    override suspend fun updateKeyValidity(
        cardUid: String,
        newKeySeq: Int,
        newPayloadHex: String,
        newValidUntilEpochMs: Long
    ) {
        pms.updateKeyValidity(cardUid.trim().uppercase(), newKeySeq, newPayloadHex, newValidUntilEpochMs)
    }

    override suspend fun markKeyRevoked(cardUid: String, retractedIntoDispenser: Boolean) {
        val status = if (retractedIntoDispenser) "RETRACTED_REVOKED" else "REVOKED"
        pms.revokeKeyByUid(cardUid.trim().uppercase(), status, System.currentTimeMillis())
    }
}
