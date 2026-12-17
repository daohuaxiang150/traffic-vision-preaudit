package com.zhengshen.citizen

import com.zhengshen.citizen.core.plate.PlateNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateNormalizerTest {
    @Test
    fun normalizesSeparatorsAndCaseConsistently() {
        assertEquals("京AT0001", PlateNormalizer.normalize("京A·t0001"))
        assertEquals("京AT0001", PlateNormalizer.normalize(" 京A-T0001 "))
        assertEquals("京A·T0001", PlateNormalizer.formatDisplay("京AT0001"))
    }

    @Test
    fun distinguishesStandardAndNewEnergyPlates() {
        assertTrue(PlateNormalizer.isValidChinesePlate("京A·T0001"))
        assertFalse(PlateNormalizer.isNewEnergyPlate("京A·T0001"))
        assertTrue(PlateNormalizer.isValidChinesePlate("京AD88219"))
        assertTrue(PlateNormalizer.isNewEnergyPlate("京AD88219"))
        assertFalse(PlateNormalizer.isValidChinesePlate("INVALID"))
    }
}
