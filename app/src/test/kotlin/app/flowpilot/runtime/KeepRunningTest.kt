package app.flowpilot.runtime

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Settings → Keep running: which manufacturer's steps a device gets. */
class KeepRunningTest {
    @Test
    fun `brands are recognised by manufacturer or brand`() {
        assertEquals(KeepRunning.Brand.XIAOMI, KeepRunning.brand("Xiaomi", "Redmi"))
        assertEquals(KeepRunning.Brand.XIAOMI, KeepRunning.brand("Xiaomi", "POCO"))
        assertEquals(KeepRunning.Brand.SAMSUNG, KeepRunning.brand("samsung", "samsung"))
        assertEquals(KeepRunning.Brand.HUAWEI, KeepRunning.brand("HONOR", "HONOR"))
        assertEquals(KeepRunning.Brand.ONEPLUS, KeepRunning.brand("OnePlus", "OnePlus"))
        assertEquals(KeepRunning.Brand.OTHER, KeepRunning.brand("Google", "google"))
    }

    @Test
    fun `every brand has a guide page`() {
        assertEquals("https://dontkillmyapp.com/xiaomi", KeepRunning.guideUrl(KeepRunning.Brand.XIAOMI))
        assertEquals("https://dontkillmyapp.com/", KeepRunning.guideUrl(KeepRunning.Brand.OTHER))
    }
}
