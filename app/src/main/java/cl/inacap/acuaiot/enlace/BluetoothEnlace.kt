package cl.inacap.acuaiot.enlace

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

// Bluetooth clásico (RFCOMM / SPP) entre dos teléfonos ya emparejados en Ajustes.
// Se usa la variante "segura" (sin "Insecure"): exige emparejamiento y el enlace queda cifrado
// por Bluetooth. Encima va el cifrado AES-GCM de la app (ver CanalCifrado).

/** Identifica el servicio de esta app (perfil Seguro). Debe ser el mismo en ambos teléfonos. */
val UUID_APP: UUID = UUID.fromString("7f3c2a10-5b8e-4d21-9c6f-2e8a4b1d9f03")

/**
 * Perfil serie estándar (SPP): el que exponen los módulos HC-05 y HC-06 y el Bluetooth del ESP32.
 * Con el perfil Placas el teléfono Nodo aparece como un puerto serie y el Panel podría conectarse
 * a un módulo real. Cualquiera de los dos UUID sirve mientras ambos teléfonos usen el mismo.
 */
val UUID_SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

/**
 * En Android 12 o superior hay que pedir BLUETOOTH_CONNECT en tiempo de ejecución.
 * En versiones anteriores basta el permiso BLUETOOTH del manifiesto (se concede al instalar).
 */
fun tienePermisoBluetooth(contexto: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        ContextCompat.checkSelfPermission(contexto, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED

/** Solo lista equipos ya emparejados: no se escanea, así no hace falta el permiso de ubicación. */
@SuppressLint("MissingPermission")
fun equiposEmparejados(adaptador: BluetoothAdapter): List<BluetoothDevice> = try {
    (adaptador.bondedDevices ?: emptySet()).sortedBy { (it.name ?: it.address).lowercase() }
} catch (e: SecurityException) {
    emptyList()
}

@SuppressLint("MissingPermission")
fun etiquetaEquipo(equipo: BluetoothDevice): String = try {
    equipo.name ?: equipo.address
} catch (e: SecurityException) {
    equipo.address
}

private class ConexionBluetooth(private val socket: BluetoothSocket) : Conexion {
    override val entrada: InputStream get() = socket.inputStream
    override val salida: OutputStream get() = socket.outputStream
    override fun cerrar() {
        runCatching { socket.close() }
    }
}

/** Rol Nodo: espera a que el Panel se conecte. Tras una desconexión vuelve a esperar. */
@SuppressLint("MissingPermission")
class BluetoothServidor(
    private val adaptador: BluetoothAdapter,
    private val uuid: UUID = UUID_APP,
) : ProveedorConexion {
    @Volatile
    private var servidor: BluetoothServerSocket? = null

    override fun obtener(): Conexion {
        try {
            val srv = servidor
                ?: adaptador.listenUsingRfcommWithServiceRecord("AcuaIoT", uuid).also { servidor = it }
            return ConexionBluetooth(srv.accept())
        } catch (e: IOException) {
            runCatching { servidor?.close() }
            servidor = null                  // el próximo intento crea un servidor nuevo
            throw e
        }
    }

    override fun cerrar() {
        runCatching { servidor?.close() }
    }
}

/** Rol Panel: se conecta al teléfono Nodo elegido. */
@SuppressLint("MissingPermission")
class BluetoothCliente(
    private val equipo: BluetoothDevice,
    private val uuid: UUID = UUID_APP,
) : ProveedorConexion {
    @Volatile
    private var socket: BluetoothSocket? = null

    override fun obtener(): Conexion {
        val s = equipo.createRfcommSocketToServiceRecord(uuid)
        socket = s
        try {
            s.connect()
        } catch (e: IOException) {
            runCatching { s.close() }
            throw e
        }
        return ConexionBluetooth(s)
    }

    override fun cerrar() {
        runCatching { socket?.close() }
    }
}
