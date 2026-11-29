package com.binancemanager.futures.notify

import com.binancemanager.futures.account.Env
import com.binancemanager.futures.domain.OpenOrder
import com.binancemanager.futures.settings.AppSettings
import com.binancemanager.futures.ws.AlgoUpdate
import com.binancemanager.futures.ws.OrderUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FillNoticeTest {
    private val acct = NoticeAccount("a1", "Chính", Env.TESTNET)

    private fun update(
        type: String = "MARKET",
        originalType: String? = type,
        side: String = "BUY",
        positionSide: String = "BOTH",
        status: String = "FILLED",
        exec: String? = "TRADE",
        qty: Double = 0.1,
        filled: Double = 0.1,
        lastQty: Double = filled,
        avg: Double = 60000.0,
        rp: Double = 0.0,
        reduceOnly: Boolean = false,
        closePosition: Boolean = false,
        cid: String? = "web_abc",
        orderId: Long = 111,
    ) = OrderUpdate(
        eventTime = 1L,
        executionType = exec,
        order = OpenOrder(
            orderId = orderId, clientOrderId = cid, symbol = "BTCUSDT", side = side, type = type,
            originalType = originalType, timeInForce = "GTC", status = status, quantity = qty, filledQty = filled,
            price = 0.0, avgPrice = avg, stopPrice = 0.0, reduceOnly = reduceOnly, closePosition = closePosition,
            positionSide = positionSide, workingType = "MARK_PRICE", activationPrice = null, callbackRate = null, updateTime = 1L,
        ),
        lastFilledQty = lastQty,
        lastFilledPrice = avg,
        commission = 0.0,
        realizedPnl = rp,
    )

    @Test fun `opening market fill is ENTRY`() {
        assertEquals(FillKind.ENTRY, classifyOrderUpdate(update()))
    }

    @Test fun `limit entry fill in hedge mode is ENTRY`() {
        assertEquals(FillKind.ENTRY, classifyOrderUpdate(update(type = "LIMIT", positionSide = "LONG", side = "BUY")))
    }

    @Test fun `triggered take profit keeps original type and is TP`() {
        val u = update(type = "MARKET", originalType = "TAKE_PROFIT_MARKET", side = "SELL", closePosition = true, rp = 25.5)
        assertEquals(FillKind.TAKE_PROFIT, classifyOrderUpdate(u))
    }

    @Test fun `triggered stop is SL including trailing`() {
        assertEquals(
            FillKind.STOP_LOSS,
            classifyOrderUpdate(update(type = "MARKET", originalType = "STOP_MARKET", side = "SELL", closePosition = true, rp = -10.0)),
        )
        assertEquals(
            FillKind.STOP_LOSS,
            classifyOrderUpdate(update(type = "MARKET", originalType = "TRAILING_STOP_MARKET", side = "SELL", reduceOnly = true, rp = -3.0)),
        )
    }

    @Test fun `hedge mode closing order of a STOP type counts as SL`() {
        val u = update(type = "MARKET", originalType = "STOP_MARKET", side = "SELL", positionSide = "LONG", rp = -4.0)
        assertEquals(FillKind.STOP_LOSS, classifyOrderUpdate(u))
    }

    @Test fun `STOP order that opens a position is an ENTRY`() {
        val u = update(type = "MARKET", originalType = "STOP", side = "BUY", rp = 0.0)
        assertEquals(FillKind.ENTRY, classifyOrderUpdate(u))
    }

    @Test fun `reduce only market close is CLOSE`() {
        assertEquals(FillKind.CLOSE, classifyOrderUpdate(update(side = "SELL", reduceOnly = true, rp = 5.0)))
    }

    @Test fun `partial fill is flagged and keeps its category`() {
        val u = update(type = "LIMIT", status = "PARTIALLY_FILLED", qty = 1.0, filled = 0.3)
        assertEquals(FillKind.ENTRY, classifyOrderUpdate(u))
        val n = noticeFor(u, acct)!!
        assertTrue(n.partial)
        assertTrue(n.title.contains("một phần"))
        assertTrue(n.body.contains("0.3/1"))
    }

    @Test fun `liquidation and ADL are recognised by client order id`() {
        assertEquals(FillKind.LIQUIDATION, classifyOrderUpdate(update(side = "SELL", cid = "autoclose-1700000000", rp = -90.0)))
        assertEquals(FillKind.ADL, classifyOrderUpdate(update(side = "SELL", cid = "adl_autoclose", rp = 12.0)))
    }

    @Test fun `NEW and replacement updates are ignored`() {
        assertNull(classifyOrderUpdate(update(status = "NEW", exec = "NEW", filled = 0.0, lastQty = 0.0)))
        assertNull(classifyOrderUpdate(update(status = "NEW", exec = "AMENDMENT", filled = 0.0, lastQty = 0.0)))
    }

    @Test fun `rejected expired and cancelled limit orders are reported`() {
        assertEquals(FillKind.REJECTED, classifyOrderUpdate(update(status = "REJECTED", exec = "REJECTED", filled = 0.0, lastQty = 0.0)))
        assertEquals(FillKind.EXPIRED, classifyOrderUpdate(update(type = "LIMIT", status = "EXPIRED", exec = "EXPIRED", filled = 0.0, lastQty = 0.0)))
        assertEquals(FillKind.CANCELED, classifyOrderUpdate(update(type = "LIMIT", status = "CANCELED", exec = "CANCELED", filled = 0.0, lastQty = 0.0)))
    }

    @Test fun `cancel or expiry of protective orders is bookkeeping and ignored`() {
        assertNull(classifyOrderUpdate(update(type = "STOP_MARKET", status = "CANCELED", exec = "CANCELED", closePosition = true, filled = 0.0, lastQty = 0.0)))
        assertNull(classifyOrderUpdate(update(type = "STOP_MARKET", status = "EXPIRED", exec = "EXPIRED", closePosition = true, filled = 0.0, lastQty = 0.0)))
    }

    @Test fun `notice text has symbol side price qty usdt pnl and account`() {
        val u = update(type = "MARKET", originalType = "TAKE_PROFIT_MARKET", side = "SELL", closePosition = true, rp = 25.5, avg = 61000.0, filled = 0.1)
        val n = noticeFor(u, acct)!!
        assertEquals("TP khớp • BTCUSDT BÁN", n.title)
        assertTrue(n.body.contains("Giá 61000"))
        assertTrue(n.body.contains("0.1 BTC ≈ 6100.00 USDT"))
        assertTrue(n.body.contains("PnL +25.50 USDT"))
        assertTrue(n.body.contains("Tài khoản: Chính (Testnet)"))
    }

    @Test fun `entry notice has no pnl line`() {
        assertFalse(noticeFor(update(), acct)!!.body.contains("PnL"))
    }

    @Test fun `deduper accepts an occurrence once but a new cumulative quantity again`() {
        val d = NoticeDeduper()
        val first = noticeFor(update(status = "PARTIALLY_FILLED", qty = 1.0, filled = 0.3), acct)!!
        val repeat = noticeFor(update(status = "PARTIALLY_FILLED", qty = 1.0, filled = 0.3), acct)!!
        val more = noticeFor(update(status = "FILLED", qty = 1.0, filled = 1.0, lastQty = 0.7), acct)!!
        assertTrue(d.firstTime(first.key))
        assertFalse(d.firstTime(repeat.key))
        assertNotEquals(first.key, more.key)
        assertTrue(d.firstTime(more.key))
    }

    @Test fun `same order id on another account is not a duplicate`() {
        val d = NoticeDeduper()
        assertTrue(d.firstTime(noticeFor(update(), acct)!!.key))
        assertTrue(d.firstTime(noticeFor(update(), acct.copy(id = "a2"))!!.key))
    }

    @Test fun `deduper evicts the oldest entries beyond capacity`() {
        val d = NoticeDeduper(capacity = 2)
        assertTrue(d.firstTime("a"))
        assertTrue(d.firstTime("b"))
        assertTrue(d.firstTime("c"))
        assertTrue(d.firstTime("a"))
    }

    private fun algo(status: String, type: String = "STOP_MARKET", cp: Boolean = true, actual: Long = 999, reason: String? = null) = AlgoUpdate(
        eventTime = 1L,
        order = OpenOrder(
            orderId = 55, clientOrderId = null, symbol = "BTCUSDT", side = "SELL", type = type, originalType = type, timeInForce = "GTC",
            status = status, quantity = 0.0, filledQty = 0.0, price = 0.0, avgPrice = 0.0, stopPrice = 60000.0, reduceOnly = false,
            closePosition = cp, positionSide = "BOTH", workingType = "MARK_PRICE", activationPrice = null, callbackRate = null,
            updateTime = 1L, isAlgo = true,
        ),
        actualOrderId = actual,
        executedQty = 0.0,
        failureReason = reason,
    )

    @Test fun `algo hint makes a triggered conditional fill a TP or SL even when ot is MARKET`() {
        val fill = update(type = "MARKET", originalType = "MARKET", side = "SELL", closePosition = true, rp = -10.0, orderId = 999)
        assertEquals(FillKind.CLOSE, classifyOrderUpdate(fill))
        val hints = AlgoHints()
        hints.record("a1", algo("TRIGGERED", type = "STOP_MARKET"))
        assertEquals(FillKind.STOP_LOSS, classifyOrderUpdate(fill, hints.get("a1", 999)))
        assertNull(hints.get("a2", 999))
        hints.record("a1", algo("TRIGGERED", type = "TAKE_PROFIT_MARKET", actual = 1000))
        assertEquals(FillKind.TAKE_PROFIT, classifyOrderUpdate(fill.copy(order = fill.order.copy(orderId = 1000)), hints.get("a1", 1000)))
    }

    @Test fun `algo NEW and canceled updates produce no notice but rejection does`() {
        assertNull(noticeFor(algo("NEW", actual = 0), acct))
        assertNull(noticeFor(algo("CANCELED", actual = 0), acct))
        assertNull(noticeFor(algo("TRIGGERED"), acct))
        val n = noticeFor(algo("REJECTED", actual = 0, reason = "Reduce Only reject"), acct)!!
        assertTrue(n.body.contains("Reduce Only reject"))
    }

    @Test fun `per type settings gate categories`() {
        val s = AppSettings(notifyEntry = false, notifyTp = true, notifySl = false, notifyOther = true)
        assertFalse(s.allows(FillKind.ENTRY.category))
        assertTrue(s.allows(FillKind.TAKE_PROFIT.category))
        assertFalse(s.allows(FillKind.STOP_LOSS.category))
        assertTrue(s.allows(FillKind.LIQUIDATION.category))
    }
}
