package cl.inacap.acuaiot.protocolo

/**
 * Cómo se comporta la app al comunicarse. Se elige al conectar y debe ser el mismo en ambos teléfonos.
 *
 *  - [SEGURO]: cada mensaje viaja cifrado con AES-GCM. Solo funciona entre dos teléfonos con esta app.
 *  - [PLACAS]: se comporta como los .ino de EVA1 (nodo1_sensor y nodo2_control): texto plano, mismo
 *    análisis de tramas, filtro del nivel, numeración de secuencia y manejo de líneas largas.
 */
enum class Perfil(val etiqueta: String, val cifrado: Boolean) {
    SEGURO("Seguro (cifrado AES-GCM)", cifrado = true),
    PLACAS("Placas EVA1 (texto plano)", cifrado = false);

    val comoPlacas: Boolean get() = this == PLACAS

    /** Qué análisis de tramas usan el Nodo y el Panel. */
    val decodificador: (String) -> Resultado
        get() = if (comoPlacas) { linea -> ProtocoloPlaca.decodificar(linea) }
        else { linea -> Protocolo.decodificar(linea) }

    /**
     * Largo máximo de una línea recibida. Placas: 63 caracteres, el buffer de los .ino.
     * Seguro: la línea cifrada en Base64 es más larga que la trama.
     */
    val largoMaxLinea: Int get() = if (cifrado) 512 else Protocolo.LARGO_MAX - 1
}
