#include "masung_escpos.h"
#include <algorithm>

namespace ezinn::hal {

std::vector<uint8_t> MasungEscPos::cmdInitClean() {
    return {0x1B, 0x40};
}

std::vector<uint8_t> MasungEscPos::cmdStatusQuery4() {
    return {
        0x10, 0x04, 0x01,
        0x10, 0x04, 0x02,
        0x10, 0x04, 0x03,
        0x10, 0x04, 0x04
    };
}

std::vector<uint8_t> MasungEscPos::cmdAlignment(int align) {
    uint8_t a = static_cast<uint8_t>(std::clamp(align, 0, 2));
    return {0x1B, 0x61, a};
}

std::vector<uint8_t> MasungEscPos::cmdBold(bool on) {
    return {0x1B, 0x47, static_cast<uint8_t>(on ? 1 : 0)};
}

std::vector<uint8_t> MasungEscPos::cmdTextSize(int widthMul, int heightMul) {
    uint8_t w = static_cast<uint8_t>(std::clamp(widthMul, 0, 7));
    uint8_t h = static_cast<uint8_t>(std::clamp(heightMul, 0, 7));
    return {0x1D, 0x21, static_cast<uint8_t>((w << 4) | h)};
}

std::vector<uint8_t> MasungEscPos::cmdTextLine(const std::string& text) {
    std::vector<uint8_t> out(text.begin(), text.end());
    out.push_back(0x0A);
    return out;
}

std::vector<uint8_t> MasungEscPos::cmdFeedLines(int lines) {
    return {0x1B, 0x64, static_cast<uint8_t>(std::clamp(lines, 1, 20))};
}

std::vector<uint8_t> MasungEscPos::cmdCutPaper(bool partial) {
    return {0x1B, static_cast<uint8_t>(partial ? 0x6D : 0x69)};
}

std::vector<uint8_t> MasungEscPos::cmdQrCodeII(const std::string& payload, int moduleSize) {
    uint8_t sizeByte = static_cast<uint8_t>(std::clamp(moduleSize, 1, 16));
    uint16_t len = static_cast<uint16_t>(std::min<size_t>(payload.size(), 1024));
    std::vector<uint8_t> cmd;
    cmd.reserve(26 + len);

    // Exact PrintCmd.PrintQrcodeII sequence verified from Masung SDK V3.0
    const uint8_t hdr1[] = {0x13, 0x50, 0x48, 0x01, 0x01};
    const uint8_t hdr2[] = {0x13, 0x50, 0x48, 0x02, 0x01};
    const uint8_t hdr3[] = {0x13, 0x50, 0x48, 0x03, sizeByte};
    const uint8_t hdr4[] = {0x13, 0x50, 0x48, 0x04, 0x01, static_cast<uint8_t>(len / 256), static_cast<uint8_t>(len % 256)};
    const uint8_t hdr5[] = {0x13, 0x50, 0x48, 0x05};

    cmd.insert(cmd.end(), std::begin(hdr1), std::end(hdr1));
    cmd.insert(cmd.end(), std::begin(hdr2), std::end(hdr2));
    cmd.insert(cmd.end(), std::begin(hdr3), std::end(hdr3));
    cmd.insert(cmd.end(), std::begin(hdr4), std::end(hdr4));
    cmd.insert(cmd.end(), payload.begin(), payload.begin() + len);
    cmd.insert(cmd.end(), std::begin(hdr5), std::end(hdr5));
    return cmd;
}

MasungStatusReport MasungEscPos::decodeStatus4(const uint8_t* recv, size_t len) {
    MasungStatusReport r;
    if (!recv || len < 4) {
        r.code = 2;
        r.message = "Printer status buffer incomplete";
        return r;
    }
    if ((recv[0] & 0x16) != 0x16) {
        r.code = 2;
        r.message = "Printer offline or mismatched protocol";
        return r;
    }
    if ((recv[1] & 0x04) == 0x04) {
        r.code = 3;
        r.coverOpen = true;
        r.message = "Printer cover open";
        return r;
    }
    if ((recv[2] & 0x08) == 0x08) {
        r.code = 4;
        r.cutterJam = true;
        r.message = "Printer cutter not reset / jam";
        return r;
    }
    if ((recv[2] & 0x40) == 0x40) {
        r.code = 5;
        r.headOverheat = true;
        r.message = "Thermal print head overheated";
        return r;
    }
    if ((recv[2] & 0x20) == 0x20) {
        r.code = 6;
        r.message = "Blackmark sensor error";
        return r;
    }
    if ((recv[3] & 0x60) == 0x60) {
        r.code = 7;
        r.paperOut = true;
        r.message = "Paper out";
        return r;
    }
    if ((recv[3] & 0x0C) == 0x0C) {
        r.code = 8;
        r.paperNearEnd = true;
        r.message = "Paper near end";
        return r;
    }
    r.code = 0;
    r.message = "Printer ready";
    return r;
}

} // namespace ezinn::hal
