#include "CompanionHostSerial.h"
#if defined(DEVICE_S3DEVKIT)
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLE2902.h>
#include <BLESecurity.h>
#include <esp_system.h>
#include <atomic>

namespace {
constexpr char SERVICE[] = "b9710001-04b8-4e17-a1b9-9ce42d0d12af";
constexpr char inputUuid[] = "b9710002-04b8-4e17-a1b9-9ce42d0d12af";
constexpr char outputUuid[] = "b9710003-04b8-4e17-a1b9-9ce42d0d12af";
std::atomic<bool> active{false}, authenticated{false};
std::atomic<int> peer{-1};
std::atomic<uint32_t> epoch{0};
BLECharacteristic* outputChar = nullptr;
QueueHandle_t rxQueue = nullptr, txQueue = nullptr;
TaskHandle_t worker = nullptr;
SemaphoreHandle_t notifyMutex = nullptr;

#if defined(CONFIG_NIMBLE_ENABLED)
class SecurityCallbacks : public BLESecurityCallbacks {
    void onAuthenticationComplete(ble_gap_conn_desc* info) override {
        if (info && info->conn_handle == peer.load())
            authenticated.store(info->sec_state.encrypted && info->sec_state.authenticated);
    }
};
class ServerCallbacks : public BLEServerCallbacks {
    void onConnect(BLEServer* server, ble_gap_conn_desc* info) override {
        int expected = -1;
        if (!peer.compare_exchange_strong(expected, info->conn_handle))
            server->disconnect(info->conn_handle);
    }
    void onDisconnect(BLEServer* server, ble_gap_conn_desc* info) override {
        if (peer.load() != info->conn_handle) return;
        authenticated.store(false); peer.store(-1); ++epoch;
        if (rxQueue) xQueueReset(rxQueue);
        if (txQueue) xQueueReset(txQueue);
        if (active.load()) server->startAdvertising();
    }
};
#else
class SecurityCallbacks : public BLESecurityCallbacks {
    void onAuthenticationComplete(esp_ble_auth_cmpl_t info) override {
        authenticated.store(info.success && (info.auth_mode & ESP_LE_AUTH_REQ_MITM));
    }
};
class ServerCallbacks : public BLEServerCallbacks {
    void onConnect(BLEServer* server, esp_ble_gatts_cb_param_t* param) override {
        int expected = -1;
        if (!peer.compare_exchange_strong(expected, param->connect.conn_id))
            server->disconnect(param->connect.conn_id);
    }
    void onDisconnect(BLEServer* server, esp_ble_gatts_cb_param_t* param) override {
        if (peer.load() != param->disconnect.conn_id) return;
        authenticated.store(false); peer.store(-1); ++epoch;
        if (rxQueue) xQueueReset(rxQueue);
        if (txQueue) xQueueReset(txQueue);
        if (active.load()) server->startAdvertising();
    }
};
#endif
class InputCallbacks : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* c) override {
        if (!authenticated.load() || !active.load()) return;
        auto value = c->getValue();
        for (size_t i = 0; i < value.length(); ++i) {
            uint8_t b = value[i];
            xQueueSend(rxQueue, &b, 0);
        }
    }
};
SecurityCallbacks securityCallbacks;
ServerCallbacks serverCallbacks;
InputCallbacks inputCallbacks;

void transmit(void*) {
    for (;;) {
        uint8_t bytes[20], b;
        const uint32_t batchEpoch = epoch.load();
        if (xQueueReceive(txQueue, &b, pdMS_TO_TICKS(20)) != pdTRUE) continue;
        size_t n = 0;
        bytes[n++] = b;
        while (n < sizeof(bytes) && xQueueReceive(txQueue, &b, 0) == pdTRUE) bytes[n++] = b;
        xSemaphoreTake(notifyMutex, portMAX_DELAY);
        if (batchEpoch == epoch.load() && active.load() && authenticated.load() && outputChar) {
            outputChar->setValue(bytes, n);
            outputChar->notify();
        }
        xSemaphoreGive(notifyMutex);
        delay(12);
    }
}
}

namespace CompanionBle {
bool start(uint32_t& passkey) {
    if (active.load() || BLEDevice::getInitialized()) return false;
    if (!rxQueue) rxQueue = xQueueCreate(2048, sizeof(uint8_t));
    if (!txQueue) txQueue = xQueueCreate(4096, sizeof(uint8_t));
    if (!rxQueue || !txQueue) return false;
    if (!notifyMutex) notifyMutex = xSemaphoreCreateMutex();
    if (!notifyMutex) return false;
    if (!worker && xTaskCreate(transmit, "companion-tx", 4096, nullptr, 1, &worker) != pdPASS) return false;
    xQueueReset(rxQueue); xQueueReset(txQueue);
    peer.store(-1); authenticated.store(false); ++epoch;
    BLEDevice::init("Bit-Pirate-Companion");
    passkey = 100000 + esp_random() % 900000;
    BLESecurity::setAuthenticationMode(true, true, true);
    BLESecurity::setCapability(ESP_IO_CAP_OUT);
    BLESecurity::setPassKey(true, passkey);
    BLEDevice::setSecurityCallbacks(&securityCallbacks);
    BLEServer* server = BLEDevice::createServer();
    server->setCallbacks(&serverCallbacks);
    BLEService* service = server->createService(SERVICE);
    #if defined(CONFIG_NIMBLE_ENABLED)
    BLECharacteristic* input = service->createCharacteristic(inputUuid, BLECharacteristic::PROPERTY_WRITE |
        BLECharacteristic::PROPERTY_WRITE_ENC | BLECharacteristic::PROPERTY_WRITE_AUTHEN);
    #else
    BLECharacteristic* input = service->createCharacteristic(inputUuid, BLECharacteristic::PROPERTY_WRITE);
    input->setAccessPermissions(ESP_GATT_PERM_WRITE_ENC_MITM);
    #endif
    input->setCallbacks(&inputCallbacks);
    outputChar = service->createCharacteristic(outputUuid, BLECharacteristic::PROPERTY_NOTIFY);
    #if !defined(CONFIG_NIMBLE_ENABLED)
    outputChar->addDescriptor(new BLE2902());
    #endif
    service->start();
    BLEAdvertising* advertising = server->getAdvertising();
    advertising->addServiceUUID(SERVICE);
    advertising->setScanResponse(true);
    active.store(true);
    advertising->start();
    return true;
}
void stop() {
    if (!active.exchange(false)) return;
    authenticated.store(false);
    xSemaphoreTake(notifyMutex, portMAX_DELAY);
    BLEDevice::deinit(true);
    outputChar = nullptr;
    xSemaphoreGive(notifyMutex);
    peer.store(-1);
    xQueueReset(rxQueue); xQueueReset(txQueue);
}
int available() { return active.load() && rxQueue ? uxQueueMessagesWaiting(rxQueue) : 0; }
int peek() { uint8_t b; return active.load() && rxQueue && xQueuePeek(rxQueue, &b, 0) == pdTRUE ? b : -1; }
int read() { uint8_t b; return active.load() && rxQueue && xQueueReceive(rxQueue, &b, 0) == pdTRUE ? b : -1; }
void publish(const uint8_t* data, size_t size) {
    if (!active.load() || !authenticated.load() || !txQueue) return;
    for (size_t i = 0; i < size; ++i) xQueueSend(txQueue, data + i, 0);
}
}
#endif
