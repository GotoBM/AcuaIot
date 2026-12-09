/*
 * AcuaIoT · EVA2 · NODO (ESP32): nivel del estanque + bomba, controlado por la app Android
 * por Wi-Fi + HTTP. Probado en Hertzbench (ESP32 emulado).
 *
 * Parte de nodo1_sensor.ino (EVA1) y conserva su lógica:
 *  - Lectura no bloqueante (millis) con filtro exponencial.
 *  - Modo AUTOMÁTICO con histéresis: bomba ON si nivel >= umbralOn, OFF si nivel <= umbralOff.
 *  - Validación estricta: formato y checksum (E01), comando desconocido (E02), rango (E03).
 *  - Protección de marcha en seco bajo 10 % (E05), incluso con orden manual.
 *  - FAIL-SAFE: sin comandos válidos de la app en 15 s, vuelve a AUTO con umbrales por defecto.
 *  - El modo manual caduca a los 60 s.
 *  - El control automático funciona aunque no haya Wi-Fi ni app conectada.
 *
 * Cambios respecto de la EVA1:
 *  - Arduino Uno + SoftwareSerial (HC-12)  ->  ESP32 + Wi-Fi + WebServer.
 *  - Las tramas son las mismas ($CUERPO*CS, checksum XOR), pero viajan por HTTP:
 *      GET /lectura?r=<desafío>           -> "$DATA,seq,nivel,bomba,modo,uon,uoff,fs*CS;firma"
 *      GET /cmd?n=<n>&trama=<$CMD...>&sig=<firma>  -> "$ACK,seq,OK*CS" o "$ACK,seq,ERR,Exx*CS"
 *  - AUTENTICACIÓN: cada comando lleva una firma HMAC-SHA256 de "CMD;n;trama" con una clave
 *    compartida. Firma inválida -> 401 (E06). Las lecturas también van firmadas
 *    ("LEC;r;trama"), con el desafío aleatorio r de la app: una lectura vieja no se puede reenviar.
 *  - La clave va en secretos.h (obligatorio). Si es pública o corta, la placa rechaza todo comando.
 *  - ANTI-REPETICIÓN: n es un contador que solo puede crecer. n repetido o menor -> 409 (E04).
 *    (En la EVA1 solo se rechazaba un seq igual al anterior.)
 *  - El latido HB también llega firmado por /cmd y es lo que mantiene fuera del fail-safe.
 *
 * Códigos HTTP: 200 OK · 400 E01 · 401 E06 · 409 E04 · 422 E02/E03/E05.
 */

#include <WiFi.h>
#include <WebServer.h>

// HMAC-SHA256: el núcleo ESP32 4.x trae HMACBuilder (biblioteca Hash) y quitó las funciones
// mbedtls_md_hmac_*; los núcleos 2.x y 3.x tienen mbedTLS con esas funciones. Se usa lo que exista.
#if __has_include(<HMACBuilder.h>)
#include <SHA2Builder.h>
#include <HMACBuilder.h>
#define HMAC_CON_BUILDER 1
#else
#include "mbedtls/md.h"
#define HMAC_CON_BUILDER 0
#endif

// ---------------- Secretos ----------------
// La clave va en secretos.h (no se sube: está en .gitignore). Copia secretos.h.ejemplo y cámbiala.
// SEGURIDAD: no hay clave por defecto. Una clave escrita en el repositorio es pública y cualquiera
// en la red podría firmar comandos; por eso, sin secretos.h el firmware no compila.
#if __has_include("secretos.h")
#include "secretos.h"
#else
#error "Falta firmware/secretos.h: copia secretos.h.ejemplo como secretos.h y escribe una clave propia."
#endif
#ifndef CLAVE_PLACA
#error "secretos.h debe definir CLAVE_PLACA"
#endif
// Solo para el emulador: permite la clave de demostración pública (ver secretos.h.ejemplo).
#ifndef PERMITIR_CLAVE_DEMO
#define PERMITIR_CLAVE_DEMO 0
#endif
#ifndef WIFI_SSID
#define WIFI_SSID "Espressif"   // Hertzbench fija el SSID y el canal
#define WIFI_PASS ""
#define WIFI_CANAL 5
#endif

// ---------------- Sensor ----------------
// 1 = nivel simulado (onda lenta entre ~39 % y ~85 %), para el emulador.
// 0 = potenciómetro real en PIN_NIVEL, como en la EVA1.
#define SENSOR_SIMULADO 1

// ---------------- Pines (ESP32) ----------------
const uint8_t PIN_NIVEL = 34;   // entrada analógica (ADC1, 12 bits: 0..4095)
const uint8_t PIN_RELE  = 26;   // módulo relé de la bomba
const uint8_t PIN_LED   = 27;   // LED indicador de bomba

// ---------------- Temporización (no bloqueante) ----------------
const unsigned long T_LECTURA_MS    = 200;
const unsigned long T_FAILSAFE_MS   = 15000;
const unsigned long T_MANUAL_MAX_MS = 60000;
const unsigned long T_LOG_MS        = 5000;   // resumen en el monitor serial

// ---------------- Parámetros de proceso (iguales a la EVA1) ----------------
const uint8_t UON_DEF = 70, UOFF_DEF = 40;
const uint8_t NIVEL_MIN_SECO = 10;
const uint8_t UON_MIN = 20, UON_MAX = 95;
const uint8_t UOFF_MIN = 5, UOFF_MAX = 90;
const uint8_t GAP_MIN = 5;
const uint8_t LARGO_MAX = 64;

// ---------------- Estado ----------------
WebServer server(80);
bool servidorAnunciado = false;

uint8_t nivel = 0;
float nivelF = -1;
uint8_t umbralOn = UON_DEF, umbralOff = UOFF_DEF;
bool bomba = false, manual = false, failsafe = false;
unsigned long tLectura = 0, tUltimoRx = 0, tManualIni = 0, tLog = 0;
uint16_t seqTx = 0;
uint64_t ultimoN = 0;   // anti-repetición: último contador aceptado

// =====================================================================
// Tramas y firma
// =====================================================================
int hexVal(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  return -1;
}

String armarTrama(const char* cuerpo) {
  uint8_t cs = 0;
  for (const char* p = cuerpo; *p; p++) cs ^= (uint8_t)*p;
  char t[LARGO_MAX + 8];
  snprintf(t, sizeof(t), "$%s*%02X", cuerpo, cs);
  return String(t);
}

// MEDIDA 1 (EVA1): estructura "$...*CS" y checksum.
bool extraerCuerpo(const char* linea, char* cuerpo, size_t max) {
  size_t n = strlen(linea);
  if (n < 6 || n >= LARGO_MAX || linea[0] != '$' || linea[n - 3] != '*') return false;
  int h = hexVal(linea[n - 2]), l = hexVal(linea[n - 1]);
  if (h < 0 || l < 0) return false;
  uint8_t cs = 0;
  for (size_t i = 1; i < n - 3; i++) cs ^= (uint8_t)linea[i];
  if (cs != (uint8_t)((h << 4) | l)) return false;
  size_t m = n - 4;
  if (m >= max) return false;
  memcpy(cuerpo, linea + 1, m);
  cuerpo[m] = 0;
  return true;
}

bool parseEntero(const char* s, long &out) {
  size_t n = strlen(s);
  if (n == 0 || n > 5) return false;
  long v = 0;
  for (size_t i = 0; i < n; i++) {
    if (s[i] < '0' || s[i] > '9') return false;
    v = v * 10 + (s[i] - '0');
  }
  out = v;
  return true;
}

// HMAC-SHA256 en hexadecimal (minúsculas), con la clave compartida.
String hmacHex(const String &msg) {
  uint8_t out[32];
#if HMAC_CON_BUILDER
  SHA256Builder sha256;
  HMACBuilder hmac(&sha256);
  hmac.setKey(CLAVE_PLACA);
  hmac.begin();
  hmac.add((const uint8_t*)msg.c_str(), msg.length());
  hmac.calculate();
  hmac.getBytes(out);
#else
  mbedtls_md_context_t ctx;
  mbedtls_md_init(&ctx);
  mbedtls_md_setup(&ctx, mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), 1);
  mbedtls_md_hmac_starts(&ctx, (const unsigned char*)CLAVE_PLACA, strlen(CLAVE_PLACA));
  mbedtls_md_hmac_update(&ctx, (const unsigned char*)msg.c_str(), msg.length());
  mbedtls_md_hmac_finish(&ctx, out);
  mbedtls_md_free(&ctx);
#endif
  char hex[65];
  for (int i = 0; i < 32; i++) snprintf(hex + 2 * i, 3, "%02x", out[i]);
  return String(hex);
}

// Comparación en tiempo constante: no revela cuántos caracteres coinciden.
bool igualSeguro(const String &a, const String &b) {
  if (a.length() != b.length()) return false;
  uint8_t d = 0;
  for (size_t i = 0; i < a.length(); i++) d |= (uint8_t)(a[i] ^ b[i]);
  return d == 0;
}

// Contador de 64 bits en texto (solo dígitos, máximo 19).
bool parseContador(const String &s, uint64_t &out) {
  if (s.length() == 0 || s.length() > 19) return false;
  uint64_t v = 0;
  for (size_t i = 0; i < s.length(); i++) {
    char c = s[i];
    if (c < '0' || c > '9') return false;
    v = v * 10 + (uint64_t)(c - '0');
  }
  out = v;
  return true;
}

// Intenta leer el seq de una trama para responder con él (0 si no se puede).
uint16_t seqDe(const String &trama) {
  int a = trama.indexOf(','), b = a < 0 ? -1 : trama.indexOf(',', a + 1);
  if (a < 0) return 0;
  String s = b < 0 ? trama.substring(a + 1, trama.indexOf('*')) : trama.substring(a + 1, b);
  long v;
  return (parseEntero(s.c_str(), v) && v <= 65535) ? (uint16_t)v : 0;
}

void responderAck(int http, uint16_t seq, const char* error) {
  char b[28];
  if (error) snprintf(b, sizeof(b), "ACK,%u,ERR,%s", seq, error);
  else snprintf(b, sizeof(b), "ACK,%u,OK", seq);
  server.send(http, "text/plain", armarTrama(b) + "\n");
}

void marcarRxValido() {
  tUltimoRx = millis();
  if (failsafe) {
    failsafe = false;
    Serial.println("[ENLACE] comunicacion restablecida, se sale de FAIL-SAFE");
  }
}

// =====================================================================
// Rutas HTTP
// =====================================================================
// Desafío de la app para /lectura: 16 a 64 caracteres hexadecimales.
bool desafioValido(const String &r) {
  if (r.length() < 16 || r.length() > 64) return false;
  for (size_t i = 0; i < r.length(); i++) if (hexVal(r[i]) < 0) return false;
  return true;
}

// La lectura se firma junto con el desafío (r) que la app eligió al azar para ESTA consulta:
// una lectura vieja grabada por un tercero no sirve como respuesta a otra consulta (anti-reenvío).
void handleLectura() {
  String r = server.arg("r");
  if (!desafioValido(r)) {
    server.send(400, "text/plain", "falta el desafio r\n");
    return;
  }
  char b[56];
  snprintf(b, sizeof(b), "DATA,%u,%u,%d,%d,%u,%u,%d",
           seqTx++, nivel, bomba ? 1 : 0, manual ? 1 : 0, umbralOn, umbralOff, failsafe ? 1 : 0);
  String t = armarTrama(b);
  server.send(200, "text/plain", t + ";" + hmacHex("LEC;" + r + ";" + t) + "\n");
}

// Claves publicadas en el repositorio: nunca protegen nada.
bool claveSegura() {
  const char* k = CLAVE_PLACA;
  if (strlen(k) < 16) return false;
  if (strcmp(k, "cambia-esta-clave-larga") == 0) return false;
  if (strcmp(k, "acuaiot-demo-2026") == 0) return PERMITIR_CLAVE_DEMO;
  return true;
}
bool claveOk = false;

void handleCmd() {
  String trama = server.arg("trama");
  String sN = server.arg("n");
  String sig = server.arg("sig");

  // MEDIDA 0: con una clave pública o corta la placa no acepta ningún comando
  // (el control automático sigue funcionando: estado seguro).
  if (!claveOk) {
    Serial.println("seguridad RECHAZADO clave de placa insegura: cambia CLAVE_PLACA en secretos.h");
    responderAck(401, seqDe(trama), "E06");
    return;
  }

  // MEDIDA 2 (nueva): autenticación del emisor con HMAC-SHA256.
  if (!igualSeguro(sig, hmacHex("CMD;" + sN + ";" + trama))) {
    Serial.println("seguridad RECHAZADO firma " + trama);
    responderAck(401, seqDe(trama), "E06");
    return;
  }
  // MEDIDA 3 (nueva): anti-repetición con contador creciente.
  uint64_t n;
  if (!parseContador(sN, n) || n <= ultimoN) {
    Serial.println("seguridad RECHAZADO repeticion n=" + sN + " " + trama);
    responderAck(409, seqDe(trama), "E04");
    return;
  }
  ultimoN = n;   // firma válida y contador nuevo: se registra

  // MEDIDA 1 (EVA1): formato y checksum.
  char cuerpo[LARGO_MAX];
  if (!extraerCuerpo(trama.c_str(), cuerpo, sizeof(cuerpo))) {
    Serial.println("[RECHAZO E01] " + trama);
    responderAck(400, 0, "E01");
    return;
  }
  char* tipo = strtok(cuerpo, ",");
  char* sSeq = strtok(NULL, ",");
  long seqL;
  if (!tipo || !sSeq || !parseEntero(sSeq, seqL) || seqL > 65535) {
    Serial.println("[RECHAZO E01] " + trama);
    responderAck(400, 0, "E01");
    return;
  }
  uint16_t seq = (uint16_t)seqL;

  // Latido: mantiene vivo el enlace.
  if (strcmp(tipo, "HB") == 0) {
    if (strtok(NULL, ",")) { Serial.println("[RECHAZO E01] " + trama); responderAck(400, seq, "E01"); return; }
    marcarRxValido();
    responderAck(200, seq, NULL);
    return;
  }

  if (strcmp(tipo, "CMD") != 0) { Serial.println("[RECHAZO E01] " + trama); responderAck(400, seq, "E01"); return; }
  char* cmd = strtok(NULL, ",");
  char* sVal = strtok(NULL, ",");
  char* extra = strtok(NULL, ",");
  long val;
  if (!cmd || !sVal || extra || !parseEntero(sVal, val)) {
    Serial.println("[RECHAZO E01] " + trama);
    responderAck(400, seq, "E01");
    return;
  }

  // MEDIDA 4 (EVA1): validación estricta de rangos por comando.
  const char* error = NULL;
  if (strcmp(cmd, "UON") == 0) {
    if (val < UON_MIN || val > UON_MAX || val < (long)umbralOff + GAP_MIN) error = "E03";
    else umbralOn = (uint8_t)val;
  } else if (strcmp(cmd, "UOFF") == 0) {
    if (val < UOFF_MIN || val > UOFF_MAX || val > (long)umbralOn - GAP_MIN) error = "E03";
    else umbralOff = (uint8_t)val;
  } else if (strcmp(cmd, "BOMBA") == 0) {
    if (val != 0 && val != 1) error = "E03";
    // MEDIDA 5 (EVA1): protección de marcha en seco, también con orden manual.
    else if (val == 1 && nivel < NIVEL_MIN_SECO) error = "E05";
    else { manual = true; tManualIni = millis(); bomba = (val == 1); }
  } else if (strcmp(cmd, "AUTO") == 0) {
    if (val != 1) error = "E03";
    else manual = false;
  } else {
    error = "E02";
  }

  if (error) {
    Serial.print("[RECHAZO "); Serial.print(error); Serial.print("] "); Serial.println(trama);
    responderAck(422, seq, error);
    return;
  }
  marcarRxValido();
  Serial.print("cmd OK "); Serial.print(cmd); Serial.print('='); Serial.println(val);
  responderAck(200, seq, NULL);
}

void handleNoEncontrado() {
  server.send(404, "text/plain", "no existe\n");
}

// =====================================================================
// Control de proceso (igual que la EVA1)
// =====================================================================
float leerPorcentaje() {
#if SENSOR_SIMULADO
  float t = millis() / 1000.0f;
  return 62.0f + 23.0f * sinf(2.0f * PI * t / 60.0f);
#else
  return analogRead(PIN_NIVEL) * 100.0f / 4095.0f;
#endif
}

void leerNivel() {
  float pct = leerPorcentaje();
  nivelF = (nivelF < 0) ? pct : (0.7f * nivelF + 0.3f * pct);
  long v = (long)(nivelF + 0.5f);
  nivel = (uint8_t)(v < 0 ? 0 : (v > 100 ? 100 : v));
}

void actualizarControl() {
  bool destino = bomba;
  if (!manual) {
    if (nivel >= umbralOn) destino = true;
    else if (nivel <= umbralOff) destino = false;
  }
  if (nivel < NIVEL_MIN_SECO) destino = false;   // marcha en seco: prioridad máxima
  if (destino != bomba) {
    bomba = destino;
    Serial.println(bomba ? "[BOMBA] ON" : "[BOMBA] OFF");
  }
  digitalWrite(PIN_RELE, bomba ? HIGH : LOW);
  digitalWrite(PIN_LED, bomba ? HIGH : LOW);
}

void vigilarEnlace() {
  if (!failsafe && millis() - tUltimoRx > T_FAILSAFE_MS) {
    failsafe = true;
    manual = false;
    umbralOn = UON_DEF;
    umbralOff = UOFF_DEF;
    Serial.println("[FAIL-SAFE] sin comandos validos de la app: modo AUTO con umbrales por defecto");
  }
}

void vigilarManual() {
  if (manual && millis() - tManualIni > T_MANUAL_MAX_MS) {
    manual = false;
    Serial.println("[MANUAL] tiempo maximo cumplido, vuelve a AUTO");
  }
}

// El servidor se anuncia cuando hay Wi-Fi; mientras tanto el control sigue funcionando.
void vigilarWifi() {
  if (!servidorAnunciado && WiFi.status() == WL_CONNECTED) {
    servidorAnunciado = true;
    Serial.print("wifi conectado ip=");
    Serial.println(WiFi.localIP());
    Serial.println("http listening on 80");
  }
}

// =====================================================================
void setup() {
  Serial.begin(115200);
  pinMode(PIN_RELE, OUTPUT);
  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_RELE, LOW);   // arranque en estado seguro: bomba apagada
  digitalWrite(PIN_LED, LOW);
  tUltimoRx = millis();          // periodo de gracia inicial

  claveOk = claveSegura();
  if (!claveOk) {
    Serial.println("[SEGURIDAD] CLAVE_PLACA es publica o corta: se rechazaran todos los comandos.");
    Serial.println("[SEGURIDAD] Escribe una clave propia de al menos 16 caracteres en secretos.h.");
  } else if (PERMITIR_CLAVE_DEMO && strcmp(CLAVE_PLACA, "acuaiot-demo-2026") == 0) {
    Serial.println("[SEGURIDAD] AVISO: clave de demostracion (solo para el emulador, nunca en una placa real).");
  }

  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASS, WIFI_CANAL);
  server.on("/lectura", HTTP_GET, handleLectura);
  server.on("/cmd", HTTP_GET, handleCmd);
  server.onNotFound(handleNoEncontrado);
  server.begin();
  Serial.println("=== NODO AcuaIoT (ESP32) iniciado ===");
}

void loop() {
  unsigned long ahora = millis();
  server.handleClient();
  vigilarWifi();

  if (ahora - tLectura >= T_LECTURA_MS) {
    tLectura = ahora;
    leerNivel();
    actualizarControl();
  }
  if (ahora - tLog >= T_LOG_MS) {
    tLog = ahora;
    Serial.printf("[DATA] nivel=%u bomba=%s modo=%s uon=%u uoff=%u failsafe=%s\n",
                  nivel, bomba ? "ON" : "OFF", manual ? "MANUAL" : "AUTO",
                  umbralOn, umbralOff, failsafe ? "SI" : "NO");
  }
  vigilarEnlace();
  vigilarManual();
}
