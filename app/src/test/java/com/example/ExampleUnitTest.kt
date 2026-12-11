package com.example

import org.junit.Assert.*
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun normalizeBdNumber_acceptsValidFormats() {
        assertEquals("01712345678", IPDialServerMode.normalizeBdNumber("01712345678"))
        assertEquals("01712345678", IPDialServerMode.normalizeBdNumber("+8801712345678"))
        assertEquals("01712345678", IPDialServerMode.normalizeBdNumber("8801712345678"))
        assertEquals("01812-345678".replace("-", ""), IPDialServerMode.normalizeBdNumber("018 12-345 678"))
        assertEquals("09649230864", IPDialServerMode.normalizeBdNumber("09649230864"))
    }

    @Test
    fun normalizeBdNumber_rejectsInvalidFormats() {
        assertNull(IPDialServerMode.normalizeBdNumber("01212345678")) // invalid operator 012
        assertNull(IPDialServerMode.normalizeBdNumber("12345"))
        assertNull(IPDialServerMode.normalizeBdNumber("+14155551234"))
        assertNull(IPDialServerMode.normalizeBdNumber(""))
    }

    @Test
    fun audioCodecUtil_roundTripPcmuAndPcma() {
        val sample: Short = 4200
        val ulaw = AudioCodecUtil.linearToUlaw(sample)
        val decodedU = AudioCodecUtil.decodeUlaw(ulaw)
        assertTrue(Math.abs(sample - decodedU) < 300)

        val alaw = AudioCodecUtil.linearToAlaw(sample)
        val decodedA = AudioCodecUtil.decodeAlaw(alaw)
        assertTrue(Math.abs(sample - decodedA) < 300)
    }
}
