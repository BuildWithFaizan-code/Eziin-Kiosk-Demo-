#ifndef EZINN_CARD_CRYPTO_H
#define EZINN_CARD_CRYPTO_H

#include <array>
#include <cstdint>
#include <string>
#include <vector>

namespace ezinn::hal {

class CardCrypto {
public:
    static std::array<uint8_t, 32> sha256(const uint8_t* data, size_t len);
    static std::array<uint8_t, 32> hmacSha256(const uint8_t* key, size_t keyLen, const uint8_t* data, size_t dataLen);

    static int32_t javaStringHashCode(const std::string& s);

    // Produces bit-identical 48-byte Mifare Classic Sector 2 payload matching RoomCardPayloadCodec.
    static std::array<uint8_t, 48> encodeRoomKey48(
        const std::string& bookingId,
        const std::string& roomNumber,
        int32_t keySeq,
        int64_t validFromSec,
        int64_t validUntilSec,
        bool active
    );

    static bool verifyRoomKey48(const uint8_t* sector48);
};

} // namespace ezinn::hal

#endif
