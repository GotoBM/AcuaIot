package cl.inacap.acuaiot

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.SystemClock
import android.util.Log
import cl.inacap.acuaiot.enlace.TransporteUrl
import cl.inacap.acuaiot.panel.ClientePanel
import cl.inacap.acuaiot.panel.PanelHttp
import cl.inacap.acuaiot.datos.BaseDatos
import cl.inacap.acuaiot.datos.Evento
import cl.inacap.acuaiot.datos.Historial
import cl.inacap.acuaiot.datos.Lectura
import cl.inacap.acuaiot.datos.ResumenLecturas
import cl.inacap.acuaiot.enlace.BluetoothCliente
import cl.inacap.acuaiot.enlace.BluetoothServidor
import cl.inacap.acuaiot.enlace.EnlaceExterno
import cl.inacap.acuaiot.enlace.EnlaceMemoria
import cl.inacap.acuaiot.enlace.EstadoEnlace
import cl.inacap.acuaiot.enlace.PuenteNodo
import cl.inacap.acuaiot.enlace.UUID_APP
import cl.inacap.acuaiot.enlace.UUID_SPP
import cl.inacap.acuaiot.nodo.EstadoNodo
import cl.inacap.acuaiot.nodo.EventoNodo
import cl.inacap.acuaiot.nodo.NodoMotor
import cl.inacap.acuaiot.panel.PanelCliente
import cl.inacap.acuaiot.panel.EstadoPanel
import cl.inacap.acuaiot.panel.EventoPanel
import cl.inacap.acuaiot.panel.ResultadoComando
import cl.inacap.acuaiot.panel.AccionConsola
import cl.inacap.acuaiot.panel.ConsolaNodo2
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Perfil
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Reglas
import cl.inacap.acuaiot.seguridad.Autenticador
import cl.inacap.acuaiot.seguridad.Canal
import cl.inacap.acuaiot.seguridad.CanalCifrado
import cl.inacap.acuaiot.seguridad.CanalPlano
import cl.inacap.acuaiot.seguridad.Cripto
import cl.inacap.acuaiot.seguridad.Motivo
import cl.inacap.acuaiot.seguridad.ResultadoAuth
import cl.inacap.acuaiot.seguridad.Roles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.random.Random

enum class TipoRegistro { INFO, OK, AVISO, ERROR }

data class EntradaRegistro(
    val hora: String,
    val origen: String,   // "Panel" o "Nodo"
    val texto: String,
    val tipo: TipoRegistro,
)

/**
 * Estado de la app mientras dura la conexión. Vive fuera de las pantallas, así que sobrevive
 * a la rotación y al cambio de pantalla. Las pantallas solo observan los flujos y llaman a
 * las funciones de abajo; no conocen NodoMotor ni PanelCliente.
 *
 * Dos medios: "simulación" (EnlaceMemoria, un solo teléfono) y Bluetooth (dos teléfonos,
 * cifrado AES-GCM). En Bluetooth un teléfono hace de Nodo y el otro de Panel.
 */
object Sesion {
    private const val PERIODO_TICK_MS = 200L
    private const val MAX_REGISTRO = 100

    // ------------------------------------------------------------ sesión de usuario

    private var autenticador: Autenticador? = null

    private val _usuario = MutableStateFlow<String?>(null)

    /** Usuario con sesión iniciada; null si no hay. Las pantallas lo observan. */
    val usuarioActual: StateFlow<String?> = _usuario.asStateFlow()
    val usuario: String? get() = _usuario.value

    /** Sin sesión el rol es el de menor privilegio. */
    @Volatile
    var rol: String = Roles.OBSERVADOR
        private set

    val puedeControlar: Boolean get() = rol == Roles.OPERADOR

    /** Contexto de la aplicación (no de una pantalla): sirve para notificar sin fugas de memoria. */
    @Volatile
    private var contextoApp: Context? = null

    /** Se llama una vez al abrir la app (idempotente). */
    fun inicializar(contexto: Context) {
        contextoApp = contexto.applicationContext
        if (autenticador == null) {
            val db = BaseDatos(contexto.applicationContext)
            baseDatos = db
            historial = Historial(db, { System.currentTimeMillis() })
            autenticador = Autenticador(db, { SystemClock.elapsedRealtime() })
        }
    }

    // ------------------------------------------------------------ historial (SQLite)

    @Volatile
    private var baseDatos: BaseDatos? = null

    /** Se crea una vez; sus métodos solo se llaman desde el hilo [escrituraDb]. */
    @Volatile
    private var historial: Historial? = null

    // Un solo hilo para escribir en SQLite: no bloquea la interfaz ni el enlace, y mantiene el orden.
    private val escrituraDb = Executors.newSingleThreadExecutor { r ->
        Thread(r, "escritura-sqlite").apply { isDaemon = true }
    }

    private fun enHistorial(accion: (Historial) -> Unit) {
        val h = historial ?: return
        escrituraDb.execute {
            try {
                accion(h)
            } catch (e: Exception) {
                // Un fallo al guardar (disco lleno, base bloqueada) no debe detener el monitoreo.
            }
        }
    }

    /** El Panel guarda cada DATA nuevo que llega del Nodo. */
    private fun guardarDato(estado: EstadoPanel) {
        val d = estado.data ?: return
        enHistorial { it.alDato(d) }
    }

    /** Lecturas guardadas, la más reciente primero. Se llama desde una corrutina (consulta SQLite). */
    suspend fun leerLecturas(limite: Int): List<Lectura> =
        withContext(Dispatchers.IO) { baseDatos?.lecturas(limite) ?: emptyList() }

    suspend fun leerEventos(limite: Int): List<Evento> =
        withContext(Dispatchers.IO) { baseDatos?.eventos(limite) ?: emptyList() }

    suspend fun leerResumen(): ResumenLecturas =
        withContext(Dispatchers.IO) { baseDatos?.resumenLecturas() ?: ResumenLecturas(0, null, null, null) }

    suspend fun iniciarSesion(nombre: String, clave: CharArray): ResultadoAuth =
        autenticarEn { it.autenticar(nombre, clave) }

    suspend fun crearCuenta(nombre: String, clave: CharArray): ResultadoAuth =
        autenticarEn { it.registrar(nombre, clave) }

    /**
     * PBKDF2 es lento a propósito y SQLite hace entrada/salida: va fuera del hilo de la interfaz.
     * La sesión se fija dentro del mismo bloque, así que no se pierde si la pantalla rota a mitad.
     */
    private suspend fun autenticarEn(accion: (Autenticador) -> ResultadoAuth): ResultadoAuth {
        val auth = autenticador ?: return ResultadoAuth.Rechazo(Motivo.ERROR_INTERNO)
        return withContext(Dispatchers.Default) {
            val r = try {
                accion(auth)
            } catch (e: Exception) {
                ResultadoAuth.Rechazo(Motivo.ERROR_INTERNO)
            }
            if (r is ResultadoAuth.Exito) {
                rol = r.rol                  // primero el rol, después el usuario
                _usuario.value = r.usuario
            }
            r
        }
    }

    /** Cierra la conexión y la sesión: se vuelve a pedir usuario y contraseña. */
    fun cerrarSesion() {
        cerrar()
        rol = Roles.OBSERVADOR
        _usuario.value = null
    }

    // ------------------------------------------------------------ conexión

    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Un solo hilo para todo lo que SALE hacia el enlace: mantiene el orden de los comandos
    // y, con Bluetooth, evita escribir en el socket desde el hilo de la interfaz.
    private val salida = Executors.newSingleThreadExecutor { r ->
        Thread(r, "salida-enlace").apply { isDaemon = true }
    }

    private var trabajo: Job? = null

    @Volatile
    private var memoria: EnlaceMemoria? = null          // modo simulación

    @Volatile
    private var nodoMotor: NodoMotor? = null            // Bluetooth, rol Nodo

    @Volatile
    private var panelCliente: ClientePanel? = null      // Bluetooth (rol Panel) o placa por Wi-Fi

    @Volatile
    private var wifi = false

    @Volatile
    private var externo: EnlaceExterno? = null

    @Volatile
    private var conexionActiva = false

    @Volatile
    private var simulacion = false

    /** Se incrementa en cada inicio y cierre: los callbacks de una conexión anterior se ignoran. */
    @Volatile
    private var generacion = 0

    @Volatile
    private var origenLocal = "Panel"

    @Volatile
    private var medio = "—"

    @Volatile
    private var perfilActual = Perfil.SEGURO

    /** El Nodo solo avisa «enlace perdido» si antes llegó a estar conectado. */
    @Volatile
    private var nodoEstuvoConectado = false

    private val _panel = MutableStateFlow<EstadoPanel?>(null)
    val panel: StateFlow<EstadoPanel?> = _panel.asStateFlow()

    private val _nodo = MutableStateFlow<EstadoNodo?>(null)
    val nodo: StateFlow<EstadoNodo?> = _nodo.asStateFlow()

    private val _registro = MutableStateFlow<List<EntradaRegistro>>(emptyList())
    val registro: StateFlow<List<EntradaRegistro>> = _registro.asStateFlow()

    private val _enlaceCortado = MutableStateFlow(false)
    val enlaceCortado: StateFlow<Boolean> = _enlaceCortado.asStateFlow()

    private val _estadoEnlace = MutableStateFlow("—")

    /** Estado del transporte en texto: "Conectado", "Esperando conexión…", "Desconectado"… */
    val estadoEnlace: StateFlow<String> = _estadoEnlace.asStateFlow()

    val activa: Boolean get() = conexionActiva
    val esSimulacion: Boolean get() = simulacion
    val esWifi: Boolean get() = wifi
    val medioTexto: String get() = medio
    val perfil: Perfil get() = perfilActual
    val cifradoTexto: String
        get() = when {
            simulacion -> "—"
            wifi -> "Firma HMAC-SHA256 (comandos y lecturas)"
            perfilActual.cifrado -> "AES-256-GCM"
            else -> "Ninguno (texto plano, como las placas)"
        }

    /**
     * Placa ESP32 por Wi-Fi + HTTP (EVA2). Este teléfono es el Panel; la placa es el Nodo.
     * [clavePlaca] es la clave compartida con el firmware (CLAVE_PLACA) para las firmas HMAC.
     */
    fun iniciarWifi(url: String, clavePlaca: String) {
        cerrar()
        val gen = ++generacion
        perfilActual = Perfil.SEGURO
        simulacion = false
        wifi = true
        origenLocal = "Panel"
        medio = "Wi-Fi + HTTP (placa ESP32 en ${url.trim()})"
        _registro.value = emptyList()
        _enlaceCortado.value = false
        _estadoEnlace.value = "Conectando…"
        conexionActiva = true

        val panelLocal = PanelHttp(
            { SystemClock.elapsedRealtime() },
            TransporteUrl(url.trim()),
            clavePlaca.toByteArray(Charsets.UTF_8),
        )
        panelLocal.alEvento = { if (gen == generacion) alEventoPanel(it) }
        panelLocal.alTrafico = { if (gen == generacion) Log.i(TAG_HZB, it) }
        panelCliente = panelLocal
        registrar("Panel", TipoRegistro.INFO, "Conectando con la placa en ${url.trim()}…")
        Log.i(TAG_HZB, "conectando con la placa en ${url.trim()}")

        trabajo = alcance.launch(Dispatchers.IO) {
            while (isActive) {
                panelLocal.tick()
                if (gen == generacion) {
                    val estadoPanel = panelLocal.estado()
                    _panel.value = estadoPanel
                    _estadoEnlace.value = panelLocal.textoEstado
                    guardarDato(estadoPanel)
                }
                delay(PERIODO_TICK_MS)
            }
        }
    }

    // ------------------------------------------------------------ prueba automática (Hertzbench)

    /** Tag del log que lee Hertzbench (la "salida serial" del teléfono). */
    const val TAG_HZB = "HZB"

    /**
     * Secuencia de la prueba automática de Hertzbench (solo en compilaciones de depuración: ver MainActivity).
     * Conecta con la placa, abre una sesión de prueba y envía, en orden:
     * umbral UON=55, BOMBA=1, un comando con la firma alterada (401), un comando repetido (409) y AUTO=1.
     *
     * SEGURIDAD: la sesión de prueba vive solo en memoria. NO se crea ninguna cuenta en la base de datos,
     * así no queda un usuario con contraseña conocida en el teléfono. Y los comandos solo llegan a la placa
     * si quien abrió la app conoce su clave ([clavePlaca], sin valor por defecto).
     */
    fun iniciarPruebaAutomatica(url: String, usuario: String, clavePlaca: String) {
        val nombre = usuario.trim().lowercase(Locale.ROOT).takeIf { it.matches(Regex("[a-z0-9._-]{3,20}")) } ?: "demo"
        // Primero la conexión (la pantalla del Panel la necesita activa), después la sesión.
        iniciarWifi(url, clavePlaca)
        alcance.launch {
            Log.i(TAG_HZB, "prueba automatica: inicio")
            rol = Roles.OPERADOR                 // primero el rol, después el usuario
            _usuario.value = nombre
            Log.i(TAG_HZB, "login OK usuario=$nombre rol=${Roles.OPERADOR} (sesion de prueba en memoria, sin cuenta)")

            // Espera el primer dato válido de la placa (hasta 120 s: el emulador tarda en partir).
            var espera = 0
            while (_panel.value?.enlaceOk != true && espera < 120) { delay(1_000); espera++ }
            if (_panel.value?.enlaceOk != true) {
                Log.w(TAG_HZB, "prueba automatica: la placa no respondio")
                return@launch
            }
            enviarComando(Comandos.UON, 55)
            delay(3_000)
            enviarComando(Comandos.BOMBA, 1)
            delay(3_000)
            enviarFirmaAlterada(Comandos.BOMBA, 0)
            delay(3_000)
            enviarDuplicado(Comandos.UON, 55)
            delay(3_000)
            enviarComando(Comandos.AUTO, 1)
            delay(3_000)
            Log.i(TAG_HZB, "prueba automatica: fin")
        }
    }

    // ------------------------------------------------------------ ciclo de vida

    fun iniciarSimulacion(perfil: Perfil = Perfil.SEGURO) {
        cerrar()
        generacion++
        perfilActual = perfil
        val enlace = EnlaceMemoria({ SystemClock.elapsedRealtime() }, nivelInicial = 50, perfil = perfil)
        enlace.panel.alEvento = { alEventoPanel(it) }
        enlace.nodo.alEvento = { alEventoNodo(it) }
        simulacion = true
        origenLocal = "Panel"
        medio = "Simulación en memoria"
        _registro.value = emptyList()
        _enlaceCortado.value = false
        _estadoEnlace.value = EstadoEnlace.Conectado.texto
        memoria = enlace
        conexionActiva = true
        registrar("Panel", TipoRegistro.INFO, "Simulación iniciada: este teléfono hace de Nodo y de Panel")

        trabajo = alcance.launch {
            while (isActive) {
                enlace.tick()
                if (memoria === enlace) {
                    val estadoPanel = enlace.panel.estado()
                    _panel.value = estadoPanel
                    _nodo.value = enlace.nodo.estado()
                    guardarDato(estadoPanel)
                }
                delay(PERIODO_TICK_MS)
            }
        }
    }

    /**
     * Inicia el enlace Bluetooth. Rol Nodo: espera al Panel. Rol Panel: se conecta a [equipo].
     * Antes se deriva la clave AES del [codigo] (lento a propósito, por eso va en segundo plano).
     * Los permisos y el estado del Bluetooth los verifica la pantalla antes de llamar aquí.
     */
    fun iniciarBluetooth(
        adaptador: BluetoothAdapter,
        esNodo: Boolean,
        codigo: String,
        equipo: BluetoothDevice?,
        perfil: Perfil = Perfil.SEGURO,
    ) {
        cerrar()
        if (!esNodo && equipo == null) return
        val gen = ++generacion
        perfilActual = perfil
        simulacion = false
        origenLocal = if (esNodo) "Nodo" else "Panel"
        medio = if (perfil.cifrado) "Bluetooth clásico (RFCOMM)" else "Bluetooth serie SPP (como HC-05)"
        _registro.value = emptyList()
        _enlaceCortado.value = false
        _estadoEnlace.value = "Preparando cifrado…"
        nodoEstuvoConectado = false
        conexionActiva = true
        if (perfil.cifrado) {
            registrar(origenLocal, TipoRegistro.INFO, "Derivando la clave de cifrado desde el código de vinculación…")
        }

        trabajo = alcance.launch {
            // Perfil Placas: texto plano, sin código ni clave. Perfil Seguro: PBKDF2 tarda un instante.
            val clave = if (perfil.cifrado) Cripto.claveDesdeCodigo(codigo) else null
            if (gen != generacion) return@launch
            val uuid = if (perfil.cifrado) UUID_APP else UUID_SPP
            val reloj = { SystemClock.elapsedRealtime() }

            if (esNodo) {
                val canal: Canal = if (clave != null) CanalCifrado.paraNodo(clave) else CanalPlano
                val motor = NodoMotor(reloj, 50, perfil.decodificador, filtrarNivel = perfil.comoPlacas)
                motor.alEvento = { if (gen == generacion) alEventoNodo(it) }
                nodoMotor = motor
                val puente = PuenteNodo(motor) { linea -> externo?.enviar(linea) }
                val enlace = EnlaceExterno(
                    BluetoothServidor(adaptador, uuid), canal, reintentar = true,
                    alRecibir = { if (gen == generacion) puente.alRecibir(it) },
                    alEstado = { alEstadoEnlace(it, gen) },
                    largoMaxLinea = perfil.largoMaxLinea,
                    // Como el Nodo 1: una línea de más de 63 caracteres se responde con ACK,0,ERR,E01.
                    alLineaLarga = { if (gen == generacion && !perfil.cifrado) puente.alLineaLarga() },
                )
                externo = enlace
                enlace.iniciar()
                while (isActive) {
                    puente.tick()
                    if (gen == generacion) _nodo.value = motor.estado()
                    delay(PERIODO_TICK_MS)
                }
            } else {
                val canal: Canal = if (clave != null) CanalCifrado.paraPanel(clave) else CanalPlano
                val panelLocal = PanelCliente(
                    reloj, { linea -> externo?.enviar(linea) },
                    seqInicial = if (perfil.comoPlacas) 0 else Random.nextInt(1, Protocolo.SEQ_MAX + 1),
                    decodificador = perfil.decodificador,
                    comoPlacas = perfil.comoPlacas,
                )
                panelLocal.alEvento = { if (gen == generacion) alEventoPanel(it) }
                panelCliente = panelLocal
                // Contingencia (corrección EVA2): si el Bluetooth se corta, el Panel se reconecta solo,
                // con espera creciente de 1 s a 30 s, sin que el usuario tenga que iniciar de nuevo.
                val enlace = EnlaceExterno(
                    BluetoothCliente(equipo!!, uuid), canal, reintentar = true,
                    alRecibir = { if (gen == generacion) panelLocal.procesarLinea(it) },
                    alEstado = { e ->
                        alEstadoEnlace(e, gen)
                        // Si el transporte se cae, el Panel lo sabe de inmediato (sin esperar 20 s).
                        if (gen == generacion && (e is EstadoEnlace.Desconectado || e is EstadoEnlace.Error)) {
                            panelLocal.enlaceInterrumpido()
                        }
                    },
                    pausaReintentoMs = 1_000L,
                    pausaMaxMs = 30_000L,
                    esCliente = true,
                )
                externo = enlace
                enlace.iniciar()
                while (isActive) {
                    panelLocal.tick()
                    if (gen == generacion) {
                        val estadoPanel = panelLocal.estado()
                        _panel.value = estadoPanel
                        guardarDato(estadoPanel)
                    }
                    delay(PERIODO_TICK_MS)
                }
            }
        }
    }

    fun cerrar() {
        generacion++                       // invalida los callbacks que aún lleguen
        enHistorial { it.reiniciar() }
        trabajo?.cancel()
        trabajo = null
        externo?.cerrar()
        externo = null
        memoria?.panel?.cerrar()
        memoria = null
        panelCliente?.cerrar()
        panelCliente = null
        nodoMotor = null
        conexionActiva = false
        simulacion = false
        wifi = false
        medio = "—"
        _panel.value = null
        _nodo.value = null
        _enlaceCortado.value = false
        _estadoEnlace.value = "—"
    }

    // ------------------------------------------------------------ acciones del Panel

    fun enviarComando(nombre: String, valor: Int) =
        ejecutarComoOperador { it.enviarComando(nombre, valor) }

    /** Modo de pruebas: envía el texto tal cual. */
    fun enviarCrudo(linea: String) = ejecutarComoOperador { it.enviarCrudo(linea) }

    /** Modo de pruebas: el mismo comando dos veces seguidas (el segundo debe dar E04). */
    fun enviarDuplicado(nombre: String, valor: Int) =
        ejecutarComoOperador { it.enviarDuplicado(nombre, valor) }

    /**
     * La consola del Nodo 2: `ON <n>`, `OFF <n>`, `BOMBA <0|1>`, `AUTO`, `RAW <texto>` y `AYUDA`,
     * con las mismas reglas (sin validar rangos: la autoridad es el Nodo).
     */
    fun enviarConsola(texto: String) {
        when (val accion = ConsolaNodo2.interpretar(texto)) {
            is AccionConsola.Comando -> {
                registrar("Panel", TipoRegistro.INFO, "> ${texto.trim()}")
                enviarComando(accion.nombre, accion.valor)
            }
            is AccionConsola.Crudo -> {
                registrar("Panel", TipoRegistro.INFO, "[TX RAW] ${accion.texto}")
                enviarCrudo(accion.texto)
            }
            AccionConsola.Ayuda -> registrar("Panel", TipoRegistro.INFO, ConsolaNodo2.AYUDA)
            AccionConsola.NoReconocido -> {
                registrar("Panel", TipoRegistro.AVISO, "[CONSOLA] Comando no reconocido")
                registrar("Panel", TipoRegistro.INFO, ConsolaNodo2.AYUDA)
            }
            AccionConsola.Vacia -> Unit
        }
    }

    /** Modo de pruebas (solo placa por Wi-Fi): comando con la firma alterada; la placa responde 401. */
    fun enviarFirmaAlterada(nombre: String, valor: Int) =
        ejecutarComoOperador { (it as? PanelHttp)?.enviarFirmaAlterada(nombre, valor) }

    /** Control de acceso por rol: solo el operador envía; el observador solo monitorea. */
    private fun ejecutarComoOperador(accion: (ClientePanel) -> Unit) {
        val m = memoria?.panel ?: panelCliente ?: return
        if (!puedeControlar) {
            registrar("Panel", TipoRegistro.AVISO, "Tu rol es observador: no puedes enviar comandos")
            return
        }
        salida.execute {
            try {
                accion(m)
            } catch (e: IllegalArgumentException) {
                registrar("Panel", TipoRegistro.ERROR, "Comando inválido: ${e.message}")
            }
        }
    }

    // ------------------------------------------------------------ acciones del simulador

    /** El deslizador de nivel: reemplaza al potenciómetro, tanto en simulación como en Bluetooth (Nodo). */
    fun fijarNivelSimulado(nivel: Int) {
        (memoria?.nodo ?: nodoMotor)?.fijarNivel(nivel)
    }

    fun cortarEnlaceSimulado() {
        val m = memoria ?: return
        m.cortarEnlace()
        _enlaceCortado.value = true
        _estadoEnlace.value = "Enlace cortado"
        registrar("Panel", TipoRegistro.AVISO, "Enlace cortado (simulado)")
    }

    fun restablecerEnlaceSimulado() {
        val m = memoria ?: return
        m.restablecerEnlace()
        _enlaceCortado.value = false
        _estadoEnlace.value = EstadoEnlace.Conectado.texto
        registrar("Panel", TipoRegistro.INFO, "Enlace restablecido (simulado)")
    }

    // ------------------------------------------------------------ registro de eventos

    private fun registrar(origen: String, tipo: TipoRegistro, texto: String) {
        val hora = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        _registro.update { (listOf(EntradaRegistro(hora, origen, texto, tipo)) + it).take(MAX_REGISTRO) }
        // Además de la lista en memoria (pestaña Enlace), queda guardado en SQLite.
        enHistorial { it.alEvento(origen, tipo.name, texto) }
    }

    private fun notificar(tipo: Notificaciones.Tipo, titulo: String, texto: String) {
        val ctx = contextoApp ?: return
        Notificaciones.mostrar(ctx, tipo, titulo, texto)
    }

    /** Texto legible de un comando para las notificaciones. */
    private fun describirComando(nombre: String, valor: Int): String = when (nombre) {
        Comandos.BOMBA -> if (valor == 1) "Encender la bomba (modo manual)" else "Apagar la bomba (modo manual)"
        Comandos.AUTO -> "Volver al modo automático"
        Comandos.UON -> "Umbral de encendido: $valor %"
        Comandos.UOFF -> "Umbral de apagado: $valor %"
        else -> "$nombre $valor"
    }

    private fun alEstadoEnlace(e: EstadoEnlace, gen: Int) {
        if (gen != generacion) return
        _estadoEnlace.value = e.texto
        // En el Nodo el aviso sale del transporte; en el Panel, de EventoPanel.EnlacePerdido.
        if (origenLocal == "Nodo") {
            if (e == EstadoEnlace.Conectado) {
                nodoEstuvoConectado = true
            } else if (nodoEstuvoConectado && (e == EstadoEnlace.Desconectado || e is EstadoEnlace.Error)) {
                nodoEstuvoConectado = false
                notificar(
                    Notificaciones.Tipo.ENLACE_PERDIDO, "Enlace perdido con el Panel",
                    "Se cortó el Bluetooth. Si no vuelve en 15 s, el Nodo pasa a fail-safe (modo AUTO).",
                )
            }
        }
        when (e) {
            EstadoEnlace.Conectado -> registrar(origenLocal, TipoRegistro.OK, "Bluetooth conectado")
            EstadoEnlace.Desconectado -> registrar(origenLocal, TipoRegistro.AVISO, "Bluetooth desconectado")
            is EstadoEnlace.Error -> registrar(origenLocal, TipoRegistro.ERROR, "Bluetooth: ${e.mensaje}")
            EstadoEnlace.Esperando, EstadoEnlace.Conectando -> registrar(origenLocal, TipoRegistro.INFO, e.texto)
            // Solo se muestra en el estado del enlace: registrarlo en cada intento llenaría el historial.
            is EstadoEnlace.Reintentando -> Unit
        }
    }

    private fun alEventoPanel(e: EventoPanel) {
        when (e) {
            EventoPanel.EnlaceEstablecido ->
                registrar("Panel", TipoRegistro.OK, "Enlace establecido: llegan datos del Nodo")
            EventoPanel.EnlacePerdido -> {
                registrar("Panel", TipoRegistro.ERROR, "Enlace perdido: ya no llegan datos del Nodo")
                notificar(
                    Notificaciones.Tipo.ENLACE_PERDIDO, "Enlace perdido con el Nodo",
                    "Ya no llegan datos del estanque. Revisa la conexión.",
                )
            }
            is EventoPanel.NivelCritico -> {
                registrar(
                    "Panel", TipoRegistro.ERROR,
                    "Nivel crítico: ${e.nivel} % (bajo ${Reglas.NIVEL_MIN_SECO} %, marcha en seco)",
                )
                // PanelCliente lo emite una sola vez por cruce: no se repite hasta que el nivel suba y vuelva a bajar.
                notificar(
                    Notificaciones.Tipo.NIVEL_CRITICO, "Nivel crítico: ${e.nivel} %",
                    "El estanque bajó de ${Reglas.NIVEL_MIN_SECO} %. La bomba queda bloqueada para no marchar en seco.",
                )
            }
            is EventoPanel.BombaCambio ->
                // En simulación el Nodo ya registra este cambio; aquí se evita el duplicado.
                if (!simulacion) {
                    registrar("Panel", TipoRegistro.INFO, if (e.encendida) "Bomba encendida" else "Bomba apagada")
                }
            EventoPanel.FailSafeNodoActivado ->
                // En simulación el aviso lo da el Nodo (EventoNodo.FailSafeActivado).
                if (!simulacion) {
                    registrar("Panel", TipoRegistro.AVISO, "El Nodo informa fail-safe activo")
                    notificar(
                        Notificaciones.Tipo.FAILSAFE, "Nodo en fail-safe",
                        "El Nodo no recibió tramas válidas y volvió al modo AUTO con los umbrales por defecto.",
                    )
                }
            EventoPanel.FailSafeNodoDesactivado ->
                if (!simulacion) registrar("Panel", TipoRegistro.INFO, "El Nodo salió del fail-safe")
            is EventoPanel.ComandoTerminado -> {
                val c = "${e.nombre} ${e.valor}"
                when (val r = e.resultado) {
                    is ResultadoComando.Aceptado ->
                        registrar("Panel", TipoRegistro.OK, "Comando $c aceptado (${r.latenciaMs} ms)")
                    is ResultadoComando.Rechazado -> {
                        registrar(
                            "Panel", TipoRegistro.ERROR,
                            "Comando $c rechazado: ${r.error.codigo} · ${r.error.descripcion}",
                        )
                        notificar(
                            Notificaciones.Tipo.COMANDO_RECHAZADO, "El Nodo rechazó un comando",
                            "${describirComando(e.nombre, e.valor)}: ${r.error.codigo} · ${r.error.descripcion}",
                        )
                    }
                    ResultadoComando.SinRespuesta ->
                        registrar(
                            "Panel", TipoRegistro.AVISO,
                            "Sin confirmación de $c: el Nodo pudo aplicarlo; revisa el siguiente dato",
                        )
                    ResultadoComando.ColaLlena ->
                        registrar("Panel", TipoRegistro.AVISO, "Cola llena: comando $c descartado")
                    ResultadoComando.Cancelado ->
                        registrar("Panel", TipoRegistro.INFO, "Comando $c cancelado: el enlace se cerró")
                    ResultadoComando.Caducado ->
                        registrar(
                            "Panel", TipoRegistro.AVISO,
                            "Comando $c descartado: esperó demasiado sin enlace (no se aplican órdenes viejas)",
                        )
                }
            }
            is EventoPanel.AckNoSolicitado -> {
                val a = e.ack
                if (a.error == null) {
                    registrar("Panel", TipoRegistro.INFO, "Respuesta extra del Nodo: ACK #${a.seq} OK")
                } else {
                    registrar(
                        "Panel", TipoRegistro.AVISO,
                        "Respuesta del Nodo: ACK #${a.seq} ${a.error.codigo} · ${a.error.descripcion}",
                    )
                }
            }
        }
    }

    private fun alEventoNodo(e: EventoNodo) {
        when (e) {
            is EventoNodo.BombaCambio ->
                registrar("Nodo", TipoRegistro.INFO, if (e.encendida) "Bomba encendida" else "Bomba apagada")
            is EventoNodo.ComandoAceptado -> {
                registrar("Nodo", TipoRegistro.OK, "Comando recibido: ${e.nombre} ${e.valor} (seq ${e.seq})")
                notificar(Notificaciones.Tipo.COMANDO_RECIBIDO, "Comando recibido del Panel", describirComando(e.nombre, e.valor))
            }
            is EventoNodo.TramaRechazada ->
                registrar(
                    "Nodo", TipoRegistro.ERROR,
                    "Rechazó una trama (seq ${e.seq}): ${e.error.codigo} · ${e.error.descripcion}",
                )
            EventoNodo.FailSafeActivado -> {
                registrar(
                    "Nodo", TipoRegistro.AVISO,
                    "FAIL-SAFE: sin tramas válidas por 15 s; vuelve a AUTO con ${Reglas.UON_DEF}/${Reglas.UOFF_DEF}",
                )
                notificar(
                    Notificaciones.Tipo.FAILSAFE, "Fail-safe activado",
                    "Sin tramas válidas por 15 s: el Nodo vuelve a AUTO con umbrales ${Reglas.UON_DEF} % / ${Reglas.UOFF_DEF} %.",
                )
            }
            EventoNodo.FailSafeDesactivado ->
                registrar("Nodo", TipoRegistro.INFO, "Fail-safe terminado: llegó una trama válida")
            EventoNodo.ManualCaducado ->
                registrar("Nodo", TipoRegistro.INFO, "El modo manual caducó (60 s): vuelve a AUTO")
        }
    }
}
