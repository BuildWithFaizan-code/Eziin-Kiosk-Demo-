#ifndef EZINN_SERIAL_PORT_H
#define EZINN_SERIAL_PORT_H

#include <cstdint>
#include <string>
#include <vector>

namespace ezinn::hal {

class SerialPort {
public:
    SerialPort() = default;
    ~SerialPort();

    SerialPort(const SerialPort&) = delete;
    SerialPort& operator=(const SerialPort&) = delete;

    bool openPort(const std::string& devicePath, int baudrate);
    void closePort();
    bool isOpen() const { return fd_ >= 0; }

    // Drains any stale RX bytes before sending a fresh command frame.
    void flushInput();

    bool writeAll(const uint8_t* data, size_t len);

    // Reads up to exactLen bytes within timeoutMs; returns bytes read or -1 on error.
    int readExact(uint8_t* outBuf, size_t exactLen, int timeoutMs);

    static std::vector<std::string> probeCandidatePorts();

private:
    int fd_ = -1;
};

} // namespace ezinn::hal

#endif
