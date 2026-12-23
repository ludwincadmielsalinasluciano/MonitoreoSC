package com.monitoreosc.server

import com.monitoreosc.model.FxSettings
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Corre en una JVM recién abierta: el servidor debe cargar su biblioteca sin ayuda de otra clase. */
class NativeServerTest {
    @Test
    fun elServidorCargaElMotorPorSiMismo() {
        assumeTrue(System.getProperty("os.name").lowercase().contains("win"))
        NativeServer.setFx(FxSettings())
        assertFalse(NativeServer.stats().running)
        assertEquals(48, NativeServer.meters().size)
        assertEquals(0, NativeServer.port())
    }
}
