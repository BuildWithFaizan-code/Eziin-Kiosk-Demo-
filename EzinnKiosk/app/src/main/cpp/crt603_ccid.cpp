#include "crt603_ccid.h"
#include <cstring>

namespace ezinn::hal {

namespace {
std::vector<uint8_t> buildCcidHeader(uint8_t msgType, uint32_t dataLen, uint8_t slot, uint8_t seq, uint8_t p1 = 0, uint8_t p2 = 0, uint8_t p3 = 0) {
    std::vector<uint8_t> pkt(10 + dataLen, 0);
    pkt[0] = msgType;
    pkt[1] = static_cast<uint8_t>(dataLen & 0xFF);
    pkt[2] = static_cast<uint8_t>((dataLen >> 8) & 0xFF);
    pkt[3] = static_cast<uint8_t>((dataLen >> 16) & 0xFF);
    pkt[4] = static_cast<uint8_t>((dataLen >> 24) & 0xFF);
    pkt[5] = slot;
    pkt[6] = seq;
    pkt[7] = p1;
    pkt[8] = p2;
    pkt[9] = p3;
    return pkt;
}
} // namespace

std::vector<uint8_t> Crt603Ccid::buildCcidPowerOn(uint8_t seq, uint8_t slot) {
    return buildCcidHeader(0x62, 0, slot, seq, 0x00, 0x00, 0x00);
}

std::vector<uint8_t> Crt603Ccid::buildCcidXfrBlock(uint8_t seq, const uint8_t* apdu, size_t apduLen, uint8_t slot) {
    auto pkt = buildCcidHeader(0x6F, static_cast<uint32_t>(apduLen), slot, seq, 0x00, 0x00, 0x00);
    if (apdu && apduLen > 0) {
        std::memcpy(pkt.data() + 10, apdu, apduLen);
    }
    return pkt;
}

std::vector<uint8_t> Crt603Ccid::buildCcidEscape(uint8_t seq, const uint8_t* cmd, size_t cmdLen, uint8_t slot) {
    auto pkt = buildCcidHeader(0x6B, static_cast<uint32_t>(cmdLen), slot, seq);
    if (cmd && cmdLen > 0) {
        std::memcpy(pkt.data() + 10, cmd, cmdLen);
    }
    return pkt;
}

std::vector<uint8_t> Crt603Ccid::apduGetUid() {
    return {0xFF, 0xCA, 0x00, 0x00, 0x00};
}

std::vector<uint8_t> Crt603Ccid::apduLoadKey(uint8_t keySlot, const uint8_t key6[6]) {
    std::vector<uint8_t> out = {0xFF, 0x82, 0x00, keySlot, 0x06};
    out.insert(out.end(), key6, key6 + 6);
    return out;
}

std::vector<uint8_t> Crt603Ccid::apduAuthBlock(uint8_t blockNum, bool keyB, uint8_t keySlot) {
    return {
        0xFF, 0x86, 0x00, 0x00, 0x05,
        0x01, 0x00, blockNum, static_cast<uint8_t>(keyB ? 0x61 : 0x60), keySlot
    };
}

std::vector<uint8_t> Crt603Ccid::apduReadBlock(uint8_t blockNum, uint8_t len) {
    return {0xFF, 0xB0, 0x00, blockNum, len};
}

std::vector<uint8_t> Crt603Ccid::apduUpdateBlock(uint8_t blockNum, const uint8_t data16[16]) {
    std::vector<uint8_t> out = {0xFF, 0xD6, 0x00, blockNum, 0x10};
    out.insert(out.end(), data16, data16 + 16);
    return out;
}

std::vector<uint8_t> Crt603Ccid::ctrlSwitchRfAntenna(bool on) {
    return {0x68, 0x92, 0x10, 0x00, 0x03, static_cast<uint8_t>(on ? 0x00 : 0x01), 0x00, 0x00};
}

std::vector<uint8_t> Crt603Ccid::ctrlSwitchToMifareS50() {
    return {0x68, 0x92, 0x01, 0x02, 0x03, 0x01, 0x00, 0x00};
}

std::vector<uint8_t> Crt603Ccid::ctrlBeep(uint8_t units250ms) {
    return {0x68, 0x92, 0x03, 0x00, 0x01, units250ms};
}

bool Crt603Ccid::parseCcidDataBlock(const uint8_t* rx, size_t rxLen, std::vector<uint8_t>& outPayload, uint8_t& outStatus, uint8_t& outError) {
    if (!rx || rxLen < 10) return false;
    uint32_t dataLen = static_cast<uint32_t>(rx[1])
                     | (static_cast<uint32_t>(rx[2]) << 8)
                     | (static_cast<uint32_t>(rx[3]) << 16)
                     | (static_cast<uint32_t>(rx[4]) << 24);
    outStatus = rx[7];
    outError = rx[8];
    if (rxLen < 10 + dataLen) return false;
    // CCID bStatus bits 7-6: 00 = Command processed without error
    if ((outStatus & 0xC0) != 0) return false;
    outPayload.assign(rx + 10, rx + 10 + dataLen);
    return true;
}

} // namespace ezinn::hal
