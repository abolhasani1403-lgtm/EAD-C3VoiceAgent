/*
 * EAD-C3VoiceAgent V1.2 — ESP32-C3 Smart Home Node
 * Compatible with ArduinoDroid (Android) & Arduino IDE
 *
 * Required Library:
 *   - Adafruit NeoPixel (install via Library Manager)
 *
 * Pinout (ESP32-C3):
 *   - GPIO 8  : Onboard WS2812 RGB LED (Light — color + 1..100% brightness, 25% steps)
 *   - GPIO 10 : AC Output (Relay / Test LED for Cooler)
 *
 * Fixes in V1.2:
 *   - Removed WiFi.disconnect(true, true), forced 8.5dBm TX power, and pre-scan
 *   - Uses clean WiFi.persistent(false) + WiFi.mode(WIFI_STA) + default WiFi.begin()
 *   - Prints exact 802.11 disconnect reason code via WiFi.onEvent (no more guessing)
 */

#include <WiFi.h>
#include <WebServer.h>
#include <Adafruit_NeoPixel.h>

// ======= Wi-Fi Settings (EDIT THESE — 2.4 GHz ONLY!) =======
const char* WIFI_SSID     = "YOUR_WIFI_NAME";
const char* WIFI_PASSWORD = "YOUR_WIFI_PASSWORD";

// ======= Hardware Pins =======
#define WS2812_PIN    8
#define NUM_PIXELS    1
#define AC_PIN        10
#define AC_ACTIVE_LOW false   // Set true if your relay module is Active-LOW

Adafruit_NeoPixel pixel(NUM_PIXELS, WS2812_PIN, NEO_GRB + NEO_KHZ800);
WebServer server(80);

// ======= State =======
bool lightOn    = false;
uint8_t curR    = 255;
uint8_t curG    = 255;
uint8_t curB    = 255;
int brightness  = 100;   // 1 .. 100
bool acOn       = false;
volatile int lastDisconnectReason = -1;

void applyLight() {
  if (!lightOn) {
    pixel.setPixelColor(0, 0, 0, 0);
  } else {
    int scale = map(constrain(brightness, 1, 100), 1, 100, 3, 255);
    uint8_t outR = (uint8_t)((curR * scale) / 255);
    uint8_t outG = (uint8_t)((curG * scale) / 255);
    uint8_t outB = (uint8_t)((curB * scale) / 255);
    pixel.setPixelColor(0, pixel.Color(outR, outG, outB));
  }
  pixel.show();
}

void applyAC() {
  bool level = AC_ACTIVE_LOW ? !acOn : acOn;
  digitalWrite(AC_PIN, level ? HIGH : LOW);
}

String buildStatusJson() {
  String s = "{";
  s += "\"light\":\"" + String(lightOn ? "on" : "off") + "\",";
  s += "\"r\":" + String(curR) + ",";
  s += "\"g\":" + String(curG) + ",";
  s += "\"b\":" + String(curB) + ",";
  s += "\"brightness\":" + String(brightness) + ",";
  s += "\"ac\":\"" + String(acOn ? "on" : "off") + "\",";
  s += "\"ip\":\"" + WiFi.localIP().toString() + "\"";
  s += "}";
  return s;
}

void sendCorsJson(int code, const String& json) {
  server.sendHeader("Access-Control-Allow-Origin", "*");
  server.send(code, "application/json", json);
}

void handleStatus() {
  sendCorsJson(200, buildStatusJson());
}

void handleLight() {
  bool explicitOff = false;

  if (server.hasArg("state")) {
    String st = server.arg("state");
    st.toLowerCase();
    if (st == "on") lightOn = true;
    else if (st == "off") { lightOn = false; explicitOff = true; }
  }

  bool colorOrBrightChanged = false;
  if (server.hasArg("r") && server.hasArg("g") && server.hasArg("b")) {
    curR = (uint8_t)constrain(server.arg("r").toInt(), 0, 255);
    curG = (uint8_t)constrain(server.arg("g").toInt(), 0, 255);
    curB = (uint8_t)constrain(server.arg("b").toInt(), 0, 255);
    colorOrBrightChanged = true;
  }

  if (server.hasArg("brightness")) {
    brightness = constrain(server.arg("brightness").toInt(), 1, 100);
    colorOrBrightChanged = true;
  }

  if (server.hasArg("step")) {
    int delta = server.arg("step").toInt();
    if (delta > 0 && brightness == 1) {
      brightness = 25;
    } else if (delta < 0 && brightness <= 25 && brightness > 1) {
      brightness = 1;
    } else {
      brightness = constrain(brightness + delta, 1, 100);
    }
    colorOrBrightChanged = true;
  }

  if (colorOrBrightChanged && !explicitOff) {
    lightOn = true;
  }

  applyLight();
  sendCorsJson(200, buildStatusJson());
}

void handleAC() {
  if (server.hasArg("state")) {
    String st = server.arg("state");
    st.toLowerCase();
    if (st == "on") acOn = true;
    else if (st == "off") acOn = false;
  }
  applyAC();
  sendCorsJson(200, buildStatusJson());
}

void handleNotFound() {
  sendCorsJson(404, "{\"error\":\"not_found\"}");
}

void onWiFiEvent(WiFiEvent_t event, WiFiEventInfo_t info) {
  if (event == ARDUINO_EVENT_WIFI_STA_DISCONNECTED) {
    lastDisconnectReason = info.wifi_sta_disconnected.reason;
    Serial.printf("\n[WiFi] Disconnected, reason=%d\n", lastDisconnectReason);
  }
}

void setup() {
  Serial.begin(115200);
  delay(500);
  Serial.println("\n=== EAD-C3VoiceAgent V1.2 ===");

  pinMode(AC_PIN, OUTPUT);
  applyAC();

  pixel.begin();
  pixel.setBrightness(255);
  pixel.setPixelColor(0, pixel.Color(0, 12, 40)); // Blue while connecting
  pixel.show();

  WiFi.onEvent(onWiFiEvent);
  WiFi.persistent(false);
  WiFi.mode(WIFI_STA);
  delay(200);

  Serial.printf("Connecting to [%s] ...\n", WIFI_SSID);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);

  int tries = 0;
  while (WiFi.status() != WL_CONNECTED) {
    delay(500);
    Serial.print(".");
    tries++;
    if (tries % 20 == 0) {
      Serial.printf(" [status=%d, reason=%d]\n", WiFi.status(), lastDisconnectReason);
    }
  }

  Serial.println("\nConnected!");
  Serial.print("IP address: ");
  Serial.println(WiFi.localIP());
  Serial.print("RSSI: ");
  Serial.print(WiFi.RSSI());
  Serial.println(" dBm");

  // Brief green flash when connected
  pixel.setPixelColor(0, pixel.Color(0, 40, 10));
  pixel.show();
  delay(500);
  applyLight();

  server.on("/", handleStatus);
  server.on("/status", handleStatus);
  server.on("/light", handleLight);
  server.on("/ac", handleAC);
  server.onNotFound(handleNotFound);

  server.begin();
  Serial.println("HTTP server started on port 80");
}

void loop() {
  server.handleClient();
}
