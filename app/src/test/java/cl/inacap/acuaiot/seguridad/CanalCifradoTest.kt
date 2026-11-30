package cl.inacap.acuaiot.seguridad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CanalCifradoTest {
    private val clave = Cripto.claveDesdeCodigo("123456", 1_000)
    private val nodo = CanalCifrado.paraNodo(clave)
    private val panel = CanalCifrado.paraPanel(clave)

    @Test
    fun `lo que envia el Nodo lo abre el Panel`() {
        assertEquals("\$DATA,1*00", panel.abrir(nodo.sellar("\$DATA,1*00")))
    }

    @Test
    fun `lo que envia el Panel lo abre el Nodo`() {
        assertEquals("\$HB,5*13", nodo.abrir(panel.sellar("\$HB,5*13")))
    }

    @Test
    fun `un extremo no puede abrir sus propios mensajes reflejados`() {
        assertNull(nodo.abrir(nodo.sellar("\$DATA,1*00")))
        assertNull(panel.abrir(panel.sellar("\$HB,5*13")))
    }

    @Test
    fun `un mensaje del Panel no se puede hacer pasar por uno del Nodo`() {
        assertNull(panel.abrir(panel.sellar("\$CMD,1,UON,50*06")))
    }

    @Test
    fun `con otro codigo no se abre nada`() {
        val intruso = CanalCifrado.paraPanel(Cripto.claveDesdeCodigo("999999", 1_000))
        assertNull(intruso.abrir(nodo.sellar("\$DATA,1*00")))
        assertNull(nodo.abrir(intruso.sellar("\$HB,5*13")))
    }

    @Test
    fun `los mensajes sellados son distintos cada vez`() {
        assertFalse(nodo.sellar("\$HB,5*13") == nodo.sellar("\$HB,5*13"))
    }
}
