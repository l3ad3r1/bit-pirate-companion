#pragma once
#if defined(DEVICE_S3DEVKIT)
#include <Interfaces/IHostSerial.h>
#include <cstdint>

namespace CompanionBle {
bool start(uint32_t& passkey);
void stop();
int available();
int peek();
int read();
void publish(const uint8_t* data, size_t size);
}

// Serial remains usable while the authenticated BLE terminal is active.
class CompanionHostSerial : public IHostSerial {
    IHostSerial& host;
public:
    explicit CompanionHostSerial(IHostSerial& serial) : host(serial) {}
    void begin(unsigned long b) override { host.begin(b); }
    void waitReady() override { host.waitReady(); }
    int available() override { return host.available() + CompanionBle::available(); }
    int availableForWrite() override { return host.availableForWrite(); }
    int peek() override { return host.available() ? host.peek() : CompanionBle::peek(); }
    int read() override { return host.available() ? host.read() : CompanionBle::read(); }
    size_t readBytes(uint8_t* b, size_t n) override {
        size_t i = 0;
        uint32_t start = millis();
        while (i < n && millis() - start < 1000) {
            int c = read();
            if (c >= 0) b[i++] = static_cast<uint8_t>(c);
            else delay(1);
        }
        return i;
    }
    size_t write(uint8_t b) override { size_t n = host.write(b); CompanionBle::publish(&b, 1); return n; }
    size_t write(const uint8_t* b, size_t n) override { size_t r = host.write(b, n); CompanionBle::publish(b, n); return r; }
    size_t print(const char* s) override { size_t n = host.print(s); CompanionBle::publish((const uint8_t*)s, strlen(s)); return n; }
    size_t println(const char* s) override { size_t n = print(s); return n + println(); }
    size_t println() override { const uint8_t crlf[] = {'\r','\n'}; return write(crlf, 2); }
    void flush() override { host.flush(); }
    bool setRxBufferSize(size_t n) override { return host.setRxBufferSize(n); }
    void setTimeout(unsigned long n) override { host.setTimeout(n); }
    uint32_t baudRate() override { return host.baudRate(); }
    void disableReboot() override { host.disableReboot(); }
    void waitForPress() override { while (!available()) delay(1); }
};
#endif
