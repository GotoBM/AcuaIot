package cl.inacap.acuaiot.protocolo

/**
 * Constantes del proceso y del protocolo (las mismas de nodo1_sensor.ino).
 * Las usan el motor del Nodo (para decidir) y el Panel (para validar antes de enviar).
 */
object Reglas {
    // Umbrales por defecto (%) y protección de marcha en seco
    const val UON_DEF = 70
    const val UOFF_DEF = 40
    const val NIVEL_MIN_SECO = 10      // bajo este nivel la bomba NUNCA opera

    // Rangos de los comandos UON y UOFF
    const val UON_MIN = 20
    const val UON_MAX = 95
    const val UOFF_MIN = 5
    const val UOFF_MAX = 90
    const val GAP_MIN = 5              // separación mínima entre umbrales (histéresis)

    // Tiempos (ms)
    const val T_LECTURA_MS = 200L      // el Nodo lee el sensor (perfil Placas)
    const val T_REPORTE_MS = 1_000L    // el Nodo envía DATA
    const val T_LATIDO_MS = 1_000L     // el Panel envía HB
    const val T_FAILSAFE_MS = 15_000L  // sin trama válida => fail-safe
    const val T_MANUAL_MAX_MS = 60_000L // el modo manual caduca solo

    /** UON válido: 20..95 y al menos GAP_MIN sobre el UOFF actual. */
    fun uonValido(valor: Int, uoffActual: Int): Boolean =
        valor in UON_MIN..UON_MAX && valor >= uoffActual + GAP_MIN

    /** UOFF válido: 5..90 y al menos GAP_MIN bajo el UON actual. */
    fun uoffValido(valor: Int, uonActual: Int): Boolean =
        valor in UOFF_MIN..UOFF_MAX && valor <= uonActual - GAP_MIN
}
