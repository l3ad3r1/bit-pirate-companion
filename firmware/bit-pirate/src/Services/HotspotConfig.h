#pragma once

#include <Arduino.h>
#include <Preferences.h>
#include <string>

// One NVS value keeps the SSID and password together across updates.
class HotspotConfig {
public:
    static bool valid(const std::string& ssid, const std::string& password) {
        if (ssid.empty() || ssid.size() > 32 || password.size() < 8 || password.size() > 63)
            return false;
        for (unsigned char c : ssid)
            if (c < 32 || c == 127 || c == '|') return false;
        for (unsigned char c : password)
            if (c <= 32 || c > 126 || c == '|') return false;
        return true;
    }

    static bool read(std::string& ssid, std::string& password) {
        Preferences prefs;
        if (!prefs.begin("pirate_ap", true)) return false;
        String value = prefs.getString("credentials", "");
        prefs.end();
        int split = value.indexOf('\n');
        if (split < 1) return false;
        std::string name = value.substring(0, split).c_str();
        std::string pass = value.substring(split + 1).c_str();
        if (!valid(name, pass)) return false;
        ssid = name;
        password = pass;
        return true;
    }

    static bool save(const std::string& ssid, const std::string& password) {
        if (!valid(ssid, password)) return false;
        Preferences prefs;
        if (!prefs.begin("pirate_ap", false)) return false;
        String value = (ssid + "\n" + password).c_str();
        bool ok = prefs.putString("credentials", value) > 0;
        prefs.end();
        return ok;
    }

    static bool reset() {
        Preferences prefs;
        if (!prefs.begin("pirate_ap", false)) return false;
        bool ok = !prefs.isKey("credentials") || prefs.remove("credentials");
        prefs.end();
        return ok;
    }
};
