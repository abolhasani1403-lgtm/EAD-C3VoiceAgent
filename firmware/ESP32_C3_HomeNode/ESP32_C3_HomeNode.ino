/*
 * EAD-C3VoiceAgent V1.0 — ESP32-C3 Smart Home Node
 * Compatible with ArduinoDroid (Android) & Arduino IDE
 *
 * Required Library:
 *   - Adafruit NeoPixel (install via Library Manager)
 *
 * Pinout (ESP32-C3):
 *   - GPIO 8  : Onboard WS2812 RGB LED (Light — color + 1..100% brightness, 25% steps)
 *   - GPIO 10 : AC Output (Relay / Test LED for Cooler)
 *
 * HTTP Endpoints (Port 80):
 *   GET /status
 *   GET /light?state=on|off&r=0..255&g=0..255&b=0..255&brightness=1..100&step=-25|+25
 *   GET /ac?state=on|off
 */

#include <WiFi.h>
#include <WebServer.h>
#include <Adafruit_NeoPixel.h>

// ======= Wi-Fi Settings (EDIT THESE) =======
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

void applyLight() {
  if (!lightOn) {
    pixel.setPixelColor(0, 0, 0, 0);
  } else {
    // Map 1..100% to 3..255 so 1% is still clearly visible on WS2812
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
    if (st == "on") {
      lightOn = true;
    } else if (st == "off") {
      lightOn = false;
      explicitOff = true;
    }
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
    // Clean step transitions: 1 <-> 25 <-> 50 <-> 75 <-> 100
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

void setup() {
  Serial.begin(115200);
  delay(300);

  pinMode(AC_PIN, OUTPUT);
  applyAC();

  pixel.begin();
  pixel.setBrightness(255);
  // Startup blink: dim blue while connecting
  pixel.setPixelColor(0, pixel.Color(0, 12, 40));
  pixel.show();

  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  Serial.print("Connecting to Wi-Fi");
  while (WiFi.status() != WL_CONNECTED) {
    delay(400);
    Serial.print(".");
  }

  Serial.println();
  Serial.print("Connected! IP address: ");
  Serial.println(WiFi.localIP());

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
