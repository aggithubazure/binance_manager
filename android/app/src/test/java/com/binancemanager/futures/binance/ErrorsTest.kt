package com.binancemanager.futures.binance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorsTest {
    @Test fun `known codes translate to Vietnamese`() {
        assertTrue(BinanceErrors.translate(-2019, 400, "Margin is insufficient.").isNotBlank())
        assertEquals(BinanceErrors.messagesVi.getValue(-1021), BinanceErrors.translate(-1021, 400, "x"))
        assertEquals(BinanceErrors.messagesVi.getValue(-2015), BinanceErrors.translate(-2015, 401, "Invalid API-key, IP, or permissions for action"))
    }

    @Test fun `algo order required code -4120 is translated`() {
        val text = BinanceErrors.translate(-4120, 400, "Order type not supported for this endpoint. Please use the Algo Order API endpoints instead.")
        assertEquals(BinanceErrors.messagesVi.getValue(-4120), text)
        assertTrue(text.contains("Algo"))
    }

    @Test fun `unknown code falls back to raw message`() {
        assertEquals("Binance từ chối yêu cầu: weird", BinanceErrors.translate(-99999, 400, "weird"))
    }

    @Test fun `http status without code is translated`() {
        assertEquals(BinanceErrors.httpStatusMessagesVi.getValue(503), BinanceErrors.translate(null, 503, ""))
    }

    @Test fun `fatal and already gone code sets match the backend`() {
        assertEquals(setOf(-2014, -2015, -2008, -1022), BinanceErrors.FATAL_AUTH_CODES)
        assertEquals(setOf(-2011, -2013), BinanceErrors.ALREADY_GONE_CODES)
    }

    @Test fun `api exception exposes user message`() {
        assertEquals(BinanceErrors.messagesVi.getValue(-1003), BinanceApiException(429, -1003, "Too many").userMessage)
    }
}
