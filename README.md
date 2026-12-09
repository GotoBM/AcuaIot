# AcuaIoT · EVA2

App Android que **monitorea y controla la bomba de un estanque acuapónico** conectándose por **Wi-Fi + HTTP** a la placa de la EVA1 (ahora un **ESP32**). La app reemplaza al Nodo 2 de la EVA1: muestra y guarda las lecturas del sensor de nivel, cambia los umbrales y enciende o apaga la bomba, con login y comunicación protegida. El sistema completo se prueba emulado en **Hertzbench**.

Aplicaciones Móviles para IoT (TI3V42) · INACAP · Evaluación 13 (EVA2) · en dupla.

## Integrantes

> ✏️ *Confirmar nombres.*

- René Arancibia
- Gustavo Barrientos

## Contenido del repositorio

```
app/                 Proyecto Android Studio (Kotlin + Jetpack Compose)
firmware/
  firmware.ino       Nodo ESP32: sensor de nivel + bomba, servidor HTTP con comandos firmados
  secretos.h.ejemplo Plantilla de la clave y la red (secretos.h no se sube)
eva2.yaml            Escenario de Hertzbench (placa + teléfono emulados)
```

---

## 1. Problema

> ✏️ *Ajustar con el texto de la EVA1.*

En un sistema acuapónico la bomba mueve el agua entre el estanque de los peces y las camas de cultivo. Si funciona con el estanque casi vacío se daña (marcha en seco); si no se enciende a tiempo, el agua se estanca. En la EVA1 se construyó un prototipo con dos microcontroladores: el **Nodo 1** mide el nivel y controla la bomba con histéresis, y el **Nodo 2** es una consola remota. En la EVA2 el Nodo 2 se reemplaza por una **app Android** que permite al operador ver el nivel en vivo, consultar el historial y controlar la bomba desde el teléfono, de forma autenticada y segura.

## 2. Funcionalidades

| ID | Funcionalidad |
|---|---|
| F1 | La placa mide el nivel (0–100 %) y controla la bomba en modo automático con histéresis (UON 70 % / UOFF 40 %), aunque la app no esté conectada. |
| F2 | La app consulta la placa cada 1 s y muestra nivel, bomba, modo, umbrales y estado del enlace. |
| F3 | La app cambia los umbrales (UON, UOFF), enciende o apaga la bomba (modo manual) y vuelve a modo automático; la placa responde con `ACK`. |
| F4 | Login con usuario y contraseña; roles operador (controla) y observador (solo mira). |
| F5 | Cada lectura y cada evento se guardan en SQLite; historial con resumen, curva de nivel y lista. |
| F6 | Contingencia: si la placa deja de responder, la app muestra «Reconectando…», reintenta con espera creciente y envía los comandos pendientes al volver. |
| F7 | Notificaciones: nivel crítico, enlace perdido, fail-safe y comandos rechazados. |
| F8 | Salvaguardas de la placa (EVA1): bomba bloqueada bajo 10 % (marcha en seco), modo manual que caduca a los 60 s y fail-safe a los 15 s sin comandos válidos. |

## 3. Herramientas

| Pieza | Elección | Por qué |
|---|---|---|
| App | Android Studio + **Kotlin** + **Jetpack Compose / Material 3** | Lenguaje y kit de interfaz recomendados por Google; corrutinas para la red. |
| Red en la app | `HttpURLConnection` (incluido en Android) | Sin librerías externas: menos dependencias que auditar. |
| Login y datos | **SQLite** (`SQLiteOpenHelper`) | Viene con Android y funciona sin Internet. Room también sirve; SQLite directo evita agregar dependencias. |
| Seguridad | `javax.crypto`: **PBKDF2** (contraseñas), **HMAC-SHA256** (firma), AES-GCM (perfil Bluetooth) | Incluidos en Android; en la placa, HMAC con **mbedTLS** del ESP32. |
| Placa | **ESP32** con Arduino (`WiFi.h`, `WebServer.h`) | El Arduino Uno de la EVA1 no tiene Wi-Fi; el ESP32 sí y lo emula Hertzbench. |
| Pruebas | JUnit (246 pruebas) y **Hertzbench** (sistema completo emulado) | |

## 4. Enlace elegido: Wi-Fi + HTTP

| Criterio | Análisis |
|---|---|
| Compatibilidad | Hertzbench emula Wi-Fi y BLE, **no Bluetooth clásico**. La EVA1 usaba un enlace serie (HC-12), así que se cambia. |
| Distancia | Wi-Fi en interior alcanza 30–50 m, más que BLE (~10–30 m): el teléfono no necesita estar junto al estanque. |
| Energía | La placa va enchufada (mueve una bomba), así que el mayor consumo del Wi-Fi no es problema; BLE sería mejor solo con batería. |
| Simplicidad | HTTP es pedir/responder: cada comando tiene su respuesta y su código (200, 401, 409…), fácil de depurar y de probar. |
| Recomendación de la guía | Wi-Fi + HTTP es el camino recomendado en la guía EVA2. |

La app sigue teniendo los medios de la Unidad 2 (Simulación y Bluetooth entre dos teléfonos), pero el de esta evaluación es **«Placa Wi-Fi»**.

## 5. Formato de mensajes

Se conservan las **tramas de la EVA1** (`$CUERPO*CS`, checksum XOR de 2 dígitos hex), ahora dentro de HTTP:

| Petición | Respuesta |
|---|---|
| `GET /lectura?r=<desafío>` | `$DATA,seq,nivel,bomba,modo,uon,uoff,fs*CS;firma` |
| `GET /cmd?n=<contador>&trama=<$CMD,seq,NOMBRE,valor*CS>&sig=<firma>` | `$ACK,seq,OK*CS` o `$ACK,seq,ERR,Exx*CS` |
| `GET /cmd?…&trama=<$HB,seq*CS>…` (latido cada 5 s) | `$ACK,seq,OK*CS` |

- **Firma de comando:** `HMAC-SHA256(clave, "CMD;" + n + ";" + trama)` en hexadecimal.
- **Firma de lectura:** `HMAC-SHA256(clave, "LEC;" + r + ";" + trama)`, donde `r` es un desafío aleatorio de 16 bytes que la app inventa en cada consulta. Así una lectura vieja grabada por un tercero no sirve como respuesta a otra consulta. El prefijo distinto impide usar una firma de lectura como firma de comando.
- **Contador `n`:** número de 64 bits que solo crece (la app parte de la hora en milisegundos).
- **Comandos:** `UON n` (20–95), `UOFF n` (5–90), con al menos 5 % de separación; `BOMBA 0|1` (modo manual); `AUTO 1`.

| Código HTTP | Trama | Significado |
|---|---|---|
| 200 | `ACK,seq,OK` | Aceptado |
| 400 | `E01` | Formato o checksum inválido |
| 401 | `E06` | **Firma inválida**: comando no autenticado |
| 409 | `E04` | **Comando repetido**: contador repetido o menor |
| 422 | `E02` / `E03` / `E05` | Comando desconocido / valor fuera de rango / marcha en seco |

Lo que no calza con el formato se descarta en ambos lados.

## 6. Medidas de seguridad

| Medida | Dónde | Qué protege |
|---|---|---|
| Contraseñas con PBKDF2-SHA256, sal de 16 bytes y 120 000 iteraciones | `seguridad/Cripto.kt`, `datos/BaseDatos.kt` | Credenciales guardadas |
| Bloqueo de 30 s tras 5 intentos fallidos; misma respuesta si el usuario no existe | `seguridad/Autenticador.kt` | Fuerza bruta y enumeración de usuarios |
| Roles operador y observador | `Sesion.kt`, pantallas del Panel | Control de acceso (mínimo privilegio) |
| **Firma HMAC-SHA256 de cada comando** (401 si no coincide) | `seguridad/Firma.kt`, `firmware.ino` | Solo quien tiene la clave controla la bomba |
| **Contador anti-repetición** (409 si se repite) | `panel/PanelHttp.kt`, `firmware.ino` | Reenvío de comandos capturados |
| **Firma de cada lectura con desafío aleatorio** y checksum | `PanelHttp.kt`, `firmware.ino` | Lecturas falsas, alteradas o **viejas reenviadas** |
| Comparación de firmas en tiempo constante | `Firma.verificar`, `igualSeguro()` | Ataques por tiempo |
| Validación estricta de tramas y rangos (E01–E05) | `protocolo/`, `firmware.ino` | Datos malformados |
| HTTP sin TLS **solo** hacia la IP de la placa | `res/xml/network_security_config.xml` | Todo lo demás exige HTTPS |
| La clave de la placa no está en el repositorio y **no hay clave por defecto**: sin `secretos.h` el firmware no compila, y con una clave pública o corta la placa rechaza todo comando | `firmware/secretos.h` en `.gitignore`, `claveSegura()` | Fuga de secretos y placas con clave conocida |
| Consultas SQL con parámetros; sin respaldo ni traspaso de datos | `BaseDatos.kt`, manifiesto | Inyección SQL y fuga de la base |
| Prueba automática solo en la versión de depuración, con sesión en memoria (no crea cuentas) y sin clave de placa por defecto | `MainActivity.kt`, `Sesion.kt` | Que otra app abra AcuaIoT con extras y deje una cuenta con contraseña conocida o controle la placa |
| Fail-safe, marcha en seco y caducidad del modo manual | `firmware.ino` | Estado seguro de la bomba (lineamiento OT) |
| Los comandos en cola caducan a los 60 s | `PanelHttp.kt` | Que se aplique una orden vieja al reconectar |

**Límites declarados:**
- HTTP no cifra el contenido: alguien en la misma red puede **leer** el nivel, pero no puede alterarlo ni enviar comandos sin la clave. Para ocultarlo haría falta HTTPS en el ESP32 o cifrado AES-GCM de las tramas.
- La clave es compartida y fija. En producción se usaría una clave por dispositivo guardada en el Android Keystore y en la eFuse/NVS cifrada del ESP32.
- Si el ESP32 se reinicia, su contador vuelve a 0 y aceptaría un comando viejo capturado antes del reinicio. Se resolvería guardando el contador en la memoria no volátil (NVS).
- La placa no conoce los roles: el control de acceso por rol se hace en la app.
- La prueba automática de Hertzbench usa la clave **pública** de demostración `acuaiot-demo-2026`. La placa solo la acepta si `secretos.h` la habilita a propósito (`PERMITIR_CLAVE_DEMO 1`), y eso es solo para el emulador.

## 7. Pruebas

### Pruebas unitarias (en el PC)

**246 pruebas** en `app/src/test`. Las de EVA2 son `FirmaTest` (vector oficial del RFC 4231), `PanelHttpTest` (contra una placa simulada con las mismas reglas que el firmware: firma, anti-repetición, reconexión, cola y caducidad) y `TransporteUrlTest` (contra un servidor HTTP real).

```powershell
.\gradlew.bat testDebugUnitTest
```

### Pruebas del sistema en Hertzbench

> ✏️ *Completar «Resultado» con la salida de `hertzbench run` y pegarla abajo.*

| Prueba | Qué tiene que pasar | Cómo se verifica | Resultado |
|---|---|---|---|
| Login | Sin sesión no se ven los controles; credenciales incorrectas se rechazan. | Manual en la app; `login OK usuario=demo` en el escenario | Pendiente |
| Lecturas | Llegan a la app, se ven y se guardan. | `lectura nivel=… guardada` (tag HZB); pestaña Historial | Pendiente |
| Comandos | Cambiar el umbral y la bomba responde ACK. | `cmd UON=55 -> 200 ACK OK`, `cmd OK UON=55`, `cmd BOMBA=1 -> 200 ACK OK`, `cmd OK BOMBA=1` | Pendiente |
| Seguridad | Comando adulterado da 401 y repetido da 409; el serial lo registra. | `cmd firma alterada -> 401`, `seguridad RECHAZADO firma`, `cmd repetido -> 409`, `seguridad RECHAZADO repeticion` | Pendiente |
| Contingencia | Con el nodo detenido, la app muestra «Reconectando…» y se recupera sola. | Manual: detener la placa y volver a iniciarla | Pendiente |
| Dos dispositivos | El escenario pasa con dos AVD distintos. | `eva2.yaml` con `pixel8` y una copia con otro AVD | Pendiente |

```
(pegar aquí la salida de hertzbench run con RESULT: PASS)
```

## 8. Cómo ejecutar

### En Hertzbench (emulado)

Requiere Linux con KVM (en Windows, WSL2), Android SDK, un AVD llamado `pixel8` y Hertzbench. Antes, crear `firmware/secretos.h` con el bloque «SOLO PARA EL EMULADOR» de `secretos.h.ejemplo`.

```bash
./gradlew assembleDebug
deno task hertzbench run /ruta/al/repo/eva2.yaml     # debe terminar en RESULT: PASS
```

### Con la app a mano

1. Abrir el proyecto en Android Studio y presionar **Run ▶**.
2. Crear una cuenta (la primera es operador) e ingresar.
3. En la pantalla de conexión elegir **Placa Wi-Fi**, escribir la dirección de la placa (`http://192.168.4.1/` o `http://192.168.4.11/`) y la **clave de la placa**.
4. **Iniciar**: el Panel muestra el nivel; la pestaña **Enlace** tiene los botones de prueba (E01, E02, E03, E04 repetido, E06 firma alterada).

### Firmware

1. Copiar `firmware/secretos.h.ejemplo` como `firmware/secretos.h` y escribir una clave propia de al menos 16 caracteres y la red. **Sin ese archivo el firmware no compila**, y si la clave es la del ejemplo o la de demostración, la placa rechaza todos los comandos. Para Hertzbench, usar el bloque «SOLO PARA EL EMULADOR» del ejemplo.
2. `SENSOR_SIMULADO 1` usa un nivel simulado (para el emulador); con `0` lee el potenciómetro en el pin 34, como en la EVA1.
3. Pines: nivel GPIO 34, relé GPIO 26, LED GPIO 27.

## 9. Estructura de la app

```
app/src/main/java/cl/inacap/acuaiot/
├── MainActivity.kt        Entrada, permisos, navegación y prueba automática (solo depuración)
├── Sesion.kt              Estado: usuario, rol, conexión, registro, historial, log HZB
├── Notificaciones.kt      Notificaciones locales
├── datos/                 SQLite: usuarios, lecturas y eventos
├── enlace/                TransporteHttp (Wi-Fi), Bluetooth y enlace en memoria
├── panel/                 PanelHttp (placa Wi-Fi), PanelCliente (Bluetooth/simulación)
├── protocolo/             Tramas $CUERPO*CS, checksum, reglas
├── seguridad/             PBKDF2, HMAC, AES-GCM, autenticador y roles
└── ui/                    Pantallas en Compose
```
