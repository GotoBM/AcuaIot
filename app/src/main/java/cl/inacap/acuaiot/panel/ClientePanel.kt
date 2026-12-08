package cl.inacap.acuaiot.panel

/**
 * Lo que Sesion y las pantallas necesitan del lado Panel, sea cual sea el medio:
 * [PanelCliente] (simulación y Bluetooth, tramas por un flujo) o [PanelHttp] (placa ESP32 por Wi-Fi).
 */
interface ClientePanel {
    var alEvento: (EventoPanel) -> Unit

    fun enviarComando(nombre: String, valor: Int, alTerminar: (ResultadoComando) -> Unit = {})

    /** Modo de pruebas: envía el texto tal cual. */
    fun enviarCrudo(linea: String)

    /** Modo de pruebas: el mismo comando dos veces (el segundo debe rechazarse por repetido, E04). */
    fun enviarDuplicado(nombre: String, valor: Int)

    fun tick()
    fun estado(): EstadoPanel
    fun cerrar()
}
