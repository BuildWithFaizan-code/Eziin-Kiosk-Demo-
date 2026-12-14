#ifndef EZINN_MASUNG_ESCPOS_H
#define EZINN_MASUNG_ESCPOS_H

#include <cstdint>
#include <string>
#include <vector>

namespace ezinn::hal {

struct MasungStatusReport {
    int code = 0; // Matches PrintCmd.CheckStatus: 0=READY, 2=MISMATCH, 3=COVER_OPEN, 4=CUTTER_ERR, 5=OVERHEAT, 6=BLACKMARK, 7=PAPER_OUT, 8=PAPER_LOW
    bool paperOut = false;
    bool paperNearEnd = false;
    bool coverOpen = false;
    bool cutterJam = false;
    bool headOverheat = false;
    std::string message;
};

class MasungEscPos {
public:
    static std::vector<uint8_t> cmdInitClean();
    static std::vector<uint8_t> cmdStatusQuery4(); // 10 04 01 .. 04
    static std::vector<uint8_t> cmdAlignment(int align); // 0=left, 1=center, 2=right
    static std::vector<uint8_t> cmdBold(bool on);
    static std::vector<uint8_t> cmdTextSize(int widthMul, int heightMul); // 0..7
    static std::vector<uint8_t> cmdTextLine(const std::string& asciiOrUtf8);
    static std::vector<uint8_t> cmdFeedLines(int lines);
    static std::vector<uint8_t> cmdCutPaper(bool partial = false);
    static std::vector<uint8_t> cmdQrCodeII(const std::string& payload, int moduleSize = 6);

    static MasungStatusReport decodeStatus4(const uint8_t* recv, size_t len);
};

} // namespace ezinn::hal

#endif
