# AcuaIoT

App Android para monitorear y controlar la bomba de un estanque acuapónico usando **dos teléfonos conectados por Bluetooth**: uno hace de **Nodo IoT** (sensor de nivel y bomba, simulados) y el otro de **Panel de control**.

Asignatura: Aplicaciones Móviles para IoT (TI3042) · INACAP · Unidad 2 (evaluación formativa y sumativa).

---

## 1. Problemática

> ✏️ *Ajustar con el texto del proyecto de la Unidad 1.*

En un sistema acuapónico el agua circula entre el estanque de los peces y las camas de cultivo impulsada por una bomba. Si la bomba funciona con el estanque casi vacío se daña (marcha en seco); si no se enciende a tiempo, el agua se estanca y el cultivo y los peces se ven afectados. Hoy esa vigilancia se hace a mano.

AcuaIoT automatiza el control de la bomba según el nivel del estanque, permite que un operador la controle a distancia, avisa cuando hay un problema (nivel crítico, pérdida de conexión) y guarda el historial del nivel. En esta unidad el dispositivo de campo se simula con un segundo teléfono; en la Unidad 4 lo reemplaza la placa real (ESP32).

## 2. Funcionalidades

| ID | Funcionalidad | Quién la usa | Evaluación |
|---|---|---|---|
| F1 | El Nodo mide el nivel del estanque (deslizador) y envía una trama `DATA` cada 1 s. | Nodo | Formativa y sumativa |
| F2 | El Panel muestra nivel, bomba, modo, umbrales y calidad del enlace en vivo. | Panel | Formativa y sumativa |
| F3 | El Panel envía comandos (encender/apagar bomba, modo automático, umbrales) y el Nodo confirma con `ACK`. | Panel → Nodo | Formativa y sumativa |
| F4 | Notificaciones: nivel crítico, enlace perdido y fail-safe en el Panel; comando recibido en el Nodo. | Ambos | Formativa y sumativa |
| F5 | Si se pierde el enlace, el Nodo pasa a un estado seguro (fail-safe) y ambos teléfonos avisan. | Ambos | Formativa y sumativa |
| F6 | Login con usuario y contraseña; roles operador y observador. | Ambos | Sumativa |
| F7 | Cada lectura y cada evento se guardan en SQLite y se consultan en el Historial (lista y curva de nivel). | Panel | Sumativa |

**Control automático del Nodo:** la bomba se enciende cuando el nivel llega al umbral de encendido (UON, 70 % por defecto) y se apaga al bajar al umbral de apagado (UOFF, 40 %), con histéresis. Bajo el **10 %** la bomba nunca opera, ni siquiera con una orden manual (protección de marcha en seco). Una orden manual caduca a los 60 s.

## 3. Herramientas y justificación

| Pieza | Elección | Por qué |
|---|---|---|
| IDE y lenguaje | Android Studio + **Kotlin** | Lenguaje recomendado por Google para Android («Kotlin-first»); evita errores por nulos y trae corrutinas para trabajar con conexiones. |
| Interfaz | **Jetpack Compose + Material 3** | Viene en la plantilla de Android Studio y sigue las guías de diseño de Android. |
| Conectividad | APIs nativas `android.bluetooth` | Sin librerías externas. Las tareas de red corren fuera del hilo de la interfaz. |
| Autenticación y datos | **SQLite** (`SQLiteOpenHelper`) | Incluido en Android: funciona sin Internet dentro del invernadero, sin cuentas ni configuración. |
| Seguridad | `javax.crypto`: **PBKDF2** y **AES-256-GCM** | Incluidos en Android; nada que instalar. |
| Notificaciones | Locales con `NotificationCompat` | Llegan al instante al recibir un dato o un comando, sin servidor. |

- Paquete `cl.inacap.acuaiot` · minSdk 26 (Android 8.0) · targetSdk 37 · Kotlin DSL.
- No se agregan librerías fuera de la plantilla, salvo `material-icons-core` para los íconos de la barra inferior.

## 4. Medio inalámbrico: Bluetooth clásico

| Criterio | Situación | Conclusión |
|---|---|---|
| Distancia | Nodo y Panel en la misma sala (menos de 10 m). | Bluetooth alcanza. |
| Energía | El Nodo real (ESP32) podría funcionar a batería. | Bluetooth consume menos que Wi-Fi. |
| Estabilidad | La red de la sede aísla a los equipos entre sí. | Bluetooth no depende de la red. |
| Volumen de datos | Una trama corta por segundo. | Cualquier medio sirve. |

Se usa **Bluetooth clásico RFCOMM** en su variante segura (`listenUsingRfcommWithServiceRecord`, sin «Insecure»): solo se conectan equipos **emparejados** y el enlace queda cifrado por el propio Bluetooth. Encima va el cifrado AES-GCM de la app. Es el mismo perfil serie (SPP) del HC-05 y del ESP32, así que en la Unidad 4 el Panel podrá conectarse a la placa casi sin cambios.

La app tiene además un modo **Simulación** (Nodo y Panel en un solo teléfono, en memoria) para probar sin un segundo equipo.

## 5. Protocolo de mensajes

Una trama ASCII por línea, con checksum XOR: `$CUERPO*CS`.

| Trama | Dirección | Significado |
|---|---|---|
| `DATA,seq,nivel,bomba,modo,uon,uoff,fs` | Nodo → Panel, cada 1 s | Lectura: nivel (%), bomba (0/1), modo (0 = AUTO, 1 = MANUAL), umbrales y fail-safe. |
| `CMD,seq,NOMBRE,valor` | Panel → Nodo | Comandos `BOMBA 0/1`, `AUTO 1`, `UON n`, `UOFF n`. |
| `ACK,seq,OK` · `ACK,seq,ERR,Exx` | Nodo → Panel | Confirmación o rechazo del comando. |
| `HB,seq` | Panel → Nodo, cada 1 s | Latido: le dice al Nodo que el Panel sigue ahí. |

Códigos de error: `E01` formato o checksum inválido · `E02` comando desconocido · `E03` valor fuera de rango · `E04` número de secuencia repetido · `E05` marcha en seco.

Toda línea que no cumpla el formato se descarta.

**Perfiles** (deben coincidir en ambos teléfonos):
- **Seguro:** cada trama viaja cifrada con AES-256-GCM. Es el que se usa en la demostración.
- **Placas EVA1:** texto plano y comportamiento idéntico a los `.ino` de la evaluación anterior, para conectar con placas reales.

## 6. Autenticación y almacenamiento

- **Método:** usuarios locales en SQLite. Se eligió porque la app opera sin Internet garantizado, hay pocos usuarios por equipo y no se necesita sincronizar entre sedes. Si más adelante hiciera falta compartir usuarios, se migraría a Firebase Authentication.
- La contraseña **nunca se guarda**: se almacena un resumen **PBKDF2-HMAC-SHA256** con sal aleatoria de 16 bytes y 120 000 iteraciones.
- El primer usuario registrado es **operador** (monitorea y envía comandos); los siguientes son **observadores** (solo monitorean).
- Contraseña de 8 a 128 caracteres. Tras **5 intentos fallidos** el usuario queda bloqueado **30 s**.
- Base `acuaiot.db`, versión 2:

| Tabla | Contenido |
|---|---|
| `usuarios` | usuario, sal, hash, rol, iteraciones |
| `lecturas` | momento, nivel, bomba, modo, umbrales, fail-safe (una fila por trama `DATA`) |
| `eventos` | momento, origen (Panel/Nodo), tipo, texto |

El historial guarda como máximo 20 000 lecturas (unas 5,5 horas) y 2 000 eventos; lo más antiguo se borra solo.

## 7. Mockup y navegación

> ✏️ *Agregar la imagen del mockup en `docs/mockup.png` y enlazarla aquí.*

```
Login ──► Conexión ──┬──► Nodo (sensor y bomba)
                     ├──► Panel ─ Dashboard │ Enlace │ Reglas │ Historial
                     └──► Historial guardado (sin conexión)
```

| Pantalla | Qué muestra |
|---|---|
| **Login** | Usuario, contraseña, «Ingresar» y «Crear cuenta». |
| **Conexión** | Sesión y rol; 1) rol del teléfono, 2) medio (Simulación o Bluetooth), 3) protocolo, 4) código de vinculación de 6 dígitos, 5) teléfono Nodo emparejado. |
| **Nodo** | Deslizador de nivel (reemplaza al sensor), estado de la bomba, modo, fail-safe y registro. |
| **Panel · Dashboard** | Nivel con barra y umbrales, bomba, modo y botones de control (solo operador). |
| **Panel · Enlace** | Estado y calidad del enlace (latencia, tramas perdidas o inválidas), modo de pruebas y consola. |
| **Panel · Reglas** | Umbrales UON y UOFF y salvaguardas. |
| **Historial** | Resumen, curva de nivel, últimas lecturas y eventos guardados. |

## 8. Medidas de seguridad (ISO/IEC 27400 y lineamientos OT)

| Medida | Qué hace | Dónde | Criterio |
|---|---|---|---|
| PBKDF2-SHA256 con sal y 120 000 iteraciones | La contraseña nunca se guarda; adivinarla es lento. | `seguridad/Cripto.kt`, `datos/BaseDatos.kt` | Cifrado de credenciales |
| Comparación en tiempo constante | `MessageDigest.isEqual` no revela cuántos bytes coinciden. | `Cripto.verificar` | Cifrado de credenciales |
| Respuesta igual para usuario inexistente | Mismo mensaje y mismo tiempo de cálculo: no revela qué usuarios existen. | `seguridad/Autenticador.kt` | Control de acceso |
| Bloqueo tras 5 fallos (30 s) | Frena la fuerza bruta. Vive fuera de la pantalla: rotar el teléfono no lo reinicia. | `Autenticador.kt` | Control de acceso |
| Roles operador y observador | Solo el operador envía comandos (mínimo privilegio). | `Autenticador.kt`, `Sesion.kt` | Control de acceso |
| AES-256-GCM en cada trama | Sin el código de vinculación nadie lee ni altera lo que viaja; GCM detecta alteraciones. | `Cripto.kt`, `seguridad/CanalCifrado.kt` | Cifrado de datos |
| Datos asociados distintos por sentido | Un mensaje del Nodo no se puede reenviar al Nodo como si fuera del Panel (reflexión). | `CanalCifrado.kt` | Cifrado de datos |
| Número de secuencia y checksum | Rechaza tramas repetidas (`E04`) o corruptas (`E01`). | `protocolo/`, `nodo/NodoMotor.kt` | Protección de datos |
| Validación estricta de tramas | Formato, largo máximo y rangos; lo demás se descarta. | `protocolo/Protocolo.kt` | Protección de datos |
| Bluetooth RFCOMM seguro | Solo equipos emparejados; enlace cifrado por Bluetooth. | `enlace/BluetoothEnlace.kt` | Conexiones seguras |
| `usesCleartextTraffic="false"` | Android bloquea cualquier HTTP sin TLS. | `AndroidManifest.xml` | HTTPS / TLS |
| Consultas con parámetros (`?`) | Evita la inyección SQL. | `BaseDatos.kt` | Protección de datos |
| Sin respaldo ni traspaso de datos | `allowBackup="false"` y reglas que excluyen todo: la base no sale del teléfono. | Manifiesto, `res/xml/` | Protección de datos |
| Retención limitada | Solo se guardan las lecturas y eventos más recientes. | `datos/Historial.kt` | Protección de datos |
| Permisos mínimos, en tiempo de ejecución | Solo `BLUETOOTH_CONNECT` y `POST_NOTIFICATIONS`; sin ubicación, escaneo ni Internet. | Manifiesto, `MainActivity.kt`, `PantallaConexion.kt` | Permisos adecuados |
| Fail-safe del Nodo | Sin tramas válidas en 15 s: cancela el modo manual y vuelve a AUTO con los umbrales por defecto. | `NodoMotor.kt` | Lineamiento OT (estado seguro) |
| Protección de marcha en seco | Bajo 10 % la bomba nunca opera, aunque llegue una orden manual (`E05`). | `NodoMotor.kt` | Lineamiento OT |
| Caducidad del modo manual | Una orden remota no deja la bomba forzada más de 60 s. | `NodoMotor.kt` | Lineamiento OT |

**Límites declarados:** un código de 6 dígitos con sal fija es suficiente para la demostración, pero no para producción. En producción se usaría un intercambio de claves (por ejemplo ECDH) o claves guardadas en el Android Keystore. Además, el Nodo confía en cualquier Panel que conozca el código: no verifica el rol del usuario que envía cada comando (el rol se controla en el Panel). El perfil «Placas EVA1» no cifra; existe solo para compatibilidad con las placas.

## 9. Pruebas

### Pruebas unitarias

`app/src/test` tiene **223 pruebas** (protocolo, Nodo, Panel, enlace cifrado sobre sockets, autenticación e historial). Para correrlas, en Android Studio: clic derecho en `app/src/test` → **Run Tests**. Desde la terminal:

```powershell
.\gradlew.bat testDebugUnitTest
```

### Pruebas de funcionamiento

> ✏️ *Completar «Resultado obtenido» y agregar las capturas en `docs/capturas/`.*

| ID | Caso | Pasos | Resultado esperado | Resultado obtenido |
|---|---|---|---|---|
| P1 | Conexión | Nodo espera; el Panel elige al Nodo e inicia (perfil Seguro, mismo código). | Ambos muestran «Conectado». | Pendiente |
| P2 | Monitoreo | Mover el deslizador del Nodo a 55 %. | El Panel muestra 55 % en 1 s o menos. | Pendiente |
| P3 | Alerta | Bajar el nivel bajo 10 %. | Notificación «Nivel crítico» en el Panel; no se repite hasta subir y volver a bajar. | Pendiente |
| P4 | Control | Panel: encender la bomba (nivel sobre 10 %). | El Nodo muestra la bomba encendida y recibe la notificación; el Panel registra el `ACK`. | Pendiente |
| P5 | Código distinto | Nodo con 111111 y Panel con 222222. | Se conectan, pero no pasa ningún dato. | Pendiente |
| P6 | Pérdida de enlace | Apagar el Bluetooth del Nodo con la bomba en manual. | Aviso «Enlace perdido» en ambos; a los 15 s el Nodo entra en fail-safe y vuelve a AUTO. | Pendiente |
| P7 | Permiso negado | Negar el permiso de Bluetooth e intentar iniciar. | Mensaje claro en pantalla; la app no se cierra. | Pendiente |
| P8 | Registro y roles | Crear dos cuentas. | La primera es operador y la segunda observador. | Pendiente |
| P9 | Login incorrecto | Contraseña equivocada 5 veces. | Mensaje de error y bloqueo de 30 s. | Pendiente |
| P10 | Contraseña corta | Registrar con 5 caracteres. | Se rechaza (mínimo 8). | Pendiente |
| P11 | Control de acceso | Ingresar como observador y abrir el Panel. | Ve los datos; los controles están deshabilitados. | Pendiente |
| P12 | Almacenamiento | Conectar 1 minuto y abrir el Historial. | Unas 60 lecturas con su hora y la curva de nivel. | Pendiente |
| P13 | Persistencia | Cerrar la app del todo y abrir «Ver historial guardado». | El historial sigue ahí. | Pendiente |
| P14 | Credenciales protegidas | App Inspection → Database Inspector → tabla `usuarios`. | Solo se ven la sal y el hash (BLOB), no la contraseña. | Pendiente |
| P15 | Marcha en seco | Con nivel bajo 10 %: el botón de encender queda deshabilitado; en la consola de la pestaña Enlace escribir `BOMBA 1`. | El Nodo responde `E05`; el Panel notifica «comando rechazado». | Pendiente |

## 10. Cómo ejecutar

1. Clonar el repositorio y abrir la carpeta en **Android Studio** (File → Open). Esperar la sincronización de Gradle.
2. En cada teléfono, activar **Opciones de desarrollador → Depuración por USB**, conectarlo y presionar **Run ▶**. La app queda instalada en ambos.
3. Emparejar los dos teléfonos una vez en **Ajustes → Bluetooth**.
4. Aceptar los permisos de **Dispositivos cercanos** y **Notificaciones**.
5. Crear una cuenta (la primera es operador) e ingresar.
6. **Teléfono A:** rol Nodo · Bluetooth · perfil Seguro · código, por ejemplo `123456` → Iniciar.
7. **Teléfono B:** rol Panel · Bluetooth · perfil Seguro · mismo código · elegir el teléfono A → Iniciar.

Para probar con un solo teléfono, elegir el medio **Simulación**.

Para llevar un APK: **Build → Generate App Bundles or APKs → Generate APKs**. Queda en `app/build/outputs/apk/debug/app-debug.apk`.

## 11. Estructura del código

```
app/src/main/java/cl/inacap/acuaiot/
├── MainActivity.kt        Punto de entrada, permiso de notificaciones y navegación
├── Sesion.kt              Estado de la app: usuario, rol, conexión, registro, historial
├── Notificaciones.kt      Canales y notificaciones locales
├── datos/                 SQLite: usuarios, lecturas y eventos
├── enlace/                Bluetooth (servidor y cliente), enlace en memoria, lectura de líneas
├── nodo/                  Lógica del Nodo: control con histéresis, fail-safe, marcha en seco
├── panel/                 Lógica del Panel: latido, comandos con ACK, estadísticas
├── protocolo/             Tramas $CUERPO*CS, checksum, reglas y perfiles
├── seguridad/             PBKDF2, AES-GCM, canal cifrado, autenticador y roles
└── ui/                    Pantallas en Compose y tema oscuro Material 3
```
