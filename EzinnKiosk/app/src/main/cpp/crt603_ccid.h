#ifndef EZINN_CRT603_CCID_H
#define EZINN_CRT603_CCID_H

#include <cstdint>
#include <vector>

namespace ezinn::hal {

/**
 * Pure C++17 USB CCID + PC/SC APDU + CRT-603-CZX control framer.
 * Works natively on 64-bit arm64-v8a / armeabi-v7a / x86_64 over Android UsbManager bulk endpoints,
 * bypassing the legacy 32-bit-only libcrt603czxjni.so limitation.
 */
class Crt603Ccid {
public:
    static std::vector<uint8_t> buildCcidPowerOn(uint8_t seq, uint8_t slot = 0);
    static std::vector<uint8_t> buildCcidXfrBlock(uint8_t seq, const uint8_t* apdu, size_t apduLen, uint8_t slot = 0);
    static std::vector<uint8_t> buildCcidEscape(uint8_t seq, const uint8_t* cmd, size_t cmdLen, uint8_t slot = 0);

    // PC/SC standard Mifare Classic APDUs
    static std::vector<uint8_t> apduGetUid();
    static std::vector<uint8_t> apduLoadKey(uint8_t keySlot, const uint8_t key6[6]);
    static std::vector<uint8_t> apduAuthBlock(uint8_t blockNum, bool keyB = false, uint8_t keySlot = 0);
    static std::vector<uint8_t> apduReadBlock(uint8_t blockNum, uint8_t len = 16);
    static std::vector<uint8_t> apduUpdateBlock(uint8_t blockNum, const uint8_t data16[16]);

    // CRT-603-CZX specific control frames verified from Crt603czxActivity.java (0x68 0x92 ...)
    static std::vector<uint8_t> ctrlSwitchRfAntenna(bool on);
    static std::vector<uint8_t> ctrlSwitchToMifareS50();
    static std::vector<uint8_t> ctrlBeep(uint8_t units250ms);

    // Parses RDR_to_PC_DataBlock (0x80) or RDR_to_PC_Escape (0x83); extracts payload and checks SW1 SW2 if APDU
    static bool parseCcidDataBlock(const uint8_t* rx, size_t rxLen, std::vector<uint8_t>& outPayload, uint8_t& outStatus, uint8_t& outError);
};

} // namespace ezinn::hal

#endif
