import asyncio
from collections.abc import Awaitable, Callable, Iterable
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from typing import Any

from sqlalchemy.ext.asyncio import AsyncSession

from app.audit import add_audit
from app.binance.algo import CONDITIONAL_TYPES, algo_to_order, to_algo_params
from app.binance.client import BinanceFuturesClient, fmt_decimal
from app.binance.errors import BinanceAPIError, BinanceError
from app.binance.exchange_info import (
    ExchangeInfoCache,
    OrderValidationError,
    check_min_notional,
    normalize_price,
    normalize_quantity,
    quote_to_quantity,
)
from app.futures import schemas as s
from app.models import BinanceAccount

MARKET_LOT_TYPES = {"MARKET", "STOP_MARKET", "TAKE_PROFIT_MARKET", "TRAILING_STOP_MARKET"}
LIMIT_TIF_TYPES = {"LIMIT", "STOP", "TAKE_PROFIT"}
TP_TYPE = "TAKE_PROFIT_MARKET"
SL_TYPE = "STOP_MARKET"
ALREADY_GONE_CODES = {-2011, -2013}
INCOME_TYPES = ("REALIZED_PNL", "FUNDING_FEE", "COMMISSION")
INCOME_PAGE_LIMIT = 1000
INCOME_MAX_PAGES = 20


def _d(value: Any) -> Decimal:
    return Decimal(str(value))


def _f(value: Any) -> float:
    try:
        return float(value)
    except (TypeError, ValueError):
        return 0.0


def _jsonable(obj: Any) -> Any:
    if isinstance(obj, Decimal):
        return fmt_decimal(obj)
    if isinstance(obj, dict):
        return {k: _jsonable(v) for k, v in obj.items()}
    if isinstance(obj, (list, tuple)):
        return [_jsonable(v) for v in obj]
    return obj


def _order_summary(order: Any) -> Any:
    if isinstance(order, dict) and "orderId" in order:
        keys = ("orderId", "symbol", "side", "type", "status", "origQty", "executedQty", "price", "avgPrice", "stopPrice")
        return {k: order[k] for k in keys if k in order}
    return order


def _opt(value: Decimal | None) -> str | None:
    return fmt_decimal(value) if value is not None else None


def validate_tpsl_direction(is_long: bool, kind: str, stop: Decimal, ref: Decimal, ref_label: str) -> None:
    """TP must be on the profit side of ``ref``, SL on the loss side."""
    want_above = (kind == "take_profit") == is_long
    if want_above and stop <= ref:
        side_word = "lớn hơn"
    elif not want_above and stop >= ref:
        side_word = "nhỏ hơn"
    else:
        return
    name = "Take Profit" if kind == "take_profit" else "Stop Loss"
    direction = "Long" if is_long else "Short"
    raise OrderValidationError(
        f"Giá {name} của vị thế {direction} phải {side_word} {ref_label} ({fmt_decimal(ref)}).",
        "INVALID_TPSL_PRICE",
    )


def _is_attached_tpsl(order: dict[str, Any], order_type: str) -> bool:
    return order.get("type") == order_type and bool(order.get("closePosition"))


class FuturesService:
    def __init__(
        self,
        *,
        account: BinanceAccount,
        client: BinanceFuturesClient,
        rules: ExchangeInfoCache,
        session: AsyncSession,
    ):
        self.account = account
        self.client = client
        self.rules = rules
        self.session = session
        self.is_testnet = account.is_testnet

    # --- audit wrapper ---------------------------------------------------------

    async def _audited(
        self,
        action: str,
        symbol: str | None,
        payload: dict[str, Any],
        call: Callable[[], Awaitable[Any]],
        *,
        ok_codes: Iterable[int] = (),
    ) -> Any:
        """Run a Binance call and always persist an audit row (success or failure)."""
        try:
            result = await call()
        except BinanceAPIError as exc:
            if exc.code in set(ok_codes):
                add_audit(
                    self.session,
                    action=action,
                    status="success",
                    account_id=self.account.id,
                    symbol=symbol,
                    payload=_jsonable({**payload, "no_change": True, "binance_code": exc.code}),
                )
                await self.session.commit()
                return None
            await self._audit_failure(action, symbol, payload, exc.user_message, exc.code)
            raise
        except BinanceError as exc:
            await self._audit_failure(action, symbol, payload, exc.user_message, None)
            raise
        except OrderValidationError as exc:
            # raised mid-operation (e.g. algo replace failed after the old order was cancelled)
            await self._audit_failure(action, symbol, payload, exc.message, None)
            raise
        add_audit(
            self.session,
            action=action,
            status="success",
            account_id=self.account.id,
            symbol=symbol,
            payload=_jsonable({**payload, "result": _order_summary(result) if isinstance(result, dict) else None}),
        )
        await self.session.commit()
        return result

    async def _audit_failure(self, action: str, symbol: str | None, payload: dict, message: str, code: int | None):
        add_audit(
            self.session,
            action=action,
            status="failed",
            account_id=self.account.id,
            symbol=symbol,
            payload=_jsonable({**payload, "binance_code": code}),
            error_message=message,
        )
        await self.session.commit()

    # --- read models -----------------------------------------------------------

    async def balance(self) -> s.BalanceOut:
        info = await self.client.get_account()
        margin_balance = _d(info.get("totalMarginBalance", 0))
        maint = _d(info.get("totalMaintMargin", 0))
        ratio = (maint / margin_balance * 100) if margin_balance > 0 else Decimal(0)
        return s.BalanceOut(
            wallet_balance=_f(info.get("totalWalletBalance")),
            margin_balance=float(margin_balance),
            available_balance=_f(info.get("availableBalance")),
            unrealized_pnl=_f(info.get("totalUnrealizedProfit")),
            maint_margin=float(maint),
            initial_margin=_f(info.get("totalInitialMargin")),
            margin_ratio=round(float(ratio), 4),
            can_trade=bool(info.get("canTrade")),
            assets=[
                s.AssetBalanceOut(
                    asset=str(a.get("asset", "")),
                    wallet_balance=_f(a.get("walletBalance")),
                    available_balance=_f(a.get("availableBalance")),
                    unrealized_pnl=_f(a.get("unrealizedProfit")),
                    margin_balance=_f(a.get("marginBalance")),
                )
                for a in info.get("assets", [])
                if _f(a.get("walletBalance")) != 0 or _f(a.get("unrealizedProfit")) != 0
            ],
        )

    async def all_open_orders(self, symbol: str | None = None, *, strict: bool = False) -> list[dict[str, Any]]:
        """Regular open orders + algo (conditional) orders in one list, algo rows flagged ``isAlgo``.

        Reads tolerate a failing algo endpoint (e.g. an environment without it); ``strict`` re-raises.
        """

        async def algo() -> list[dict[str, Any]]:
            try:
                return [algo_to_order(a) for a in await self.client.get_open_algo_orders(symbol)]
            except BinanceAPIError:
                if strict:
                    raise
                return []

        regular, conditional = await asyncio.gather(self.client.get_open_orders(symbol), algo())
        return [*regular, *conditional]

    async def positions(
        self, symbol: str | None = None, open_orders: list[dict[str, Any]] | None = None
    ) -> list[s.PositionOut]:
        if open_orders is None:
            risk, open_orders = await asyncio.gather(
                self.client.get_position_risk(symbol), self.all_open_orders(symbol)
            )
        else:
            risk = await self.client.get_position_risk(symbol)
        out: list[s.PositionOut] = []
        for pos in risk:
            amt = _d(pos.get("positionAmt", 0))
            if amt == 0:
                continue
            position_side = pos.get("positionSide", "BOTH")
            side = ("LONG" if amt > 0 else "SHORT") if position_side == "BOTH" else position_side
            leverage = int(_f(pos.get("leverage")) or 1)
            notional = _d(pos.get("notional", 0))
            unrealized = _d(pos.get("unRealizedProfit", 0))
            initial_margin = abs(notional) / leverage if leverage else Decimal(0)
            roe = (unrealized / initial_margin * 100) if initial_margin > 0 else Decimal(0)

            def attached(order_type: str) -> s.AttachedOrderOut | None:
                for o in open_orders:
                    if (
                        o.get("symbol") == pos["symbol"]
                        and o.get("positionSide", "BOTH") == position_side
                        and _is_attached_tpsl(o, order_type)
                    ):
                        return s.AttachedOrderOut(
                            order_id=o["orderId"],
                            type=o["type"],
                            stop_price=_f(o.get("stopPrice")),
                            working_type=o.get("workingType"),
                            is_algo=bool(o.get("isAlgo")),
                        )
                return None

            out.append(
                s.PositionOut(
                    symbol=pos["symbol"],
                    side=side,
                    position_side=position_side,
                    size=float(abs(amt)),
                    position_amt=float(amt),
                    entry_price=_f(pos.get("entryPrice")),
                    mark_price=_f(pos.get("markPrice")),
                    liquidation_price=_f(pos.get("liquidationPrice")),
                    leverage=leverage,
                    margin_type=str(pos.get("marginType", "")).upper(),
                    unrealized_pnl=float(unrealized),
                    roe_percent=round(float(roe), 4),
                    notional=float(notional),
                    isolated_margin=_f(pos.get("isolatedMargin")),
                    take_profit=attached(TP_TYPE),
                    stop_loss=attached(SL_TYPE),
                )
            )
        return out

    async def open_orders(self, symbol: str | None = None) -> list[dict[str, Any]]:
        return await self.all_open_orders(symbol)

    async def symbol_config(self, symbol: str) -> dict[str, Any]:
        """Leverage / margin type of a symbol (positionRisk lists it even without a position)."""
        risk = await self.client.get_position_risk(symbol)
        row = next((r for r in risk if r.get("symbol") == symbol), None)
        if row is None:
            return {"symbol": symbol, "leverage": None, "margin_type": None}
        return {
            "symbol": symbol,
            "leverage": int(_f(row.get("leverage")) or 0) or None,
            "margin_type": str(row.get("marginType", "")).upper() or None,
        }

    async def position_mode(self) -> dict[str, bool]:
        data = await self.client.signed_get("/fapi/v1/positionSide/dual")
        return {"dual_side_position": bool(data.get("dualSidePosition"))}

    async def pnl_history(self, days: int, tz_offset_minutes: int, symbol: str | None) -> s.PnlHistoryOut:
        offset = timedelta(minutes=tz_offset_minutes)
        now_local = datetime.now(timezone.utc) + offset
        first_day = now_local.date() - timedelta(days=days - 1)
        start_utc = datetime(first_day.year, first_day.month, first_day.day, tzinfo=timezone.utc) - offset
        start_ms = int(start_utc.timestamp() * 1000)
        end_ms = int((now_local - offset).timestamp() * 1000)

        batches = await asyncio.gather(*(self._income(t, start_ms, end_ms, symbol) for t in INCOME_TYPES))

        buckets: dict[str, dict[str, Any]] = {}
        for i in range(days):
            day = (first_day + timedelta(days=i)).isoformat()
            buckets[day] = {"REALIZED_PNL": Decimal(0), "FUNDING_FEE": Decimal(0), "COMMISSION": Decimal(0), "trades": 0}
        for income_type, rows in zip(INCOME_TYPES, batches):
            for row in rows:
                local = datetime.fromtimestamp(int(row["time"]) / 1000, tz=timezone.utc) + offset
                bucket = buckets.get(local.date().isoformat())
                if bucket is None:
                    continue
                bucket[income_type] += _d(row.get("income", 0))
                if income_type == "REALIZED_PNL":
                    bucket["trades"] += 1

        days_out: list[s.PnlDay] = []
        cumulative = Decimal(0)
        totals = {k: Decimal(0) for k in INCOME_TYPES}
        trades = profitable = losing = 0
        for day, b in buckets.items():
            net = b["REALIZED_PNL"] + b["FUNDING_FEE"] + b["COMMISSION"]
            cumulative += net
            for k in INCOME_TYPES:
                totals[k] += b[k]
            trades += b["trades"]
            if b["trades"] or net != 0:
                profitable += net > 0
                losing += net < 0
            days_out.append(
                s.PnlDay(
                    date=day,
                    realized_pnl=float(b["REALIZED_PNL"]),
                    funding_fee=float(b["FUNDING_FEE"]),
                    commission=float(b["COMMISSION"]),
                    net=float(net),
                    cumulative_net=float(cumulative),
                    trades=b["trades"],
                )
            )
        return s.PnlHistoryOut(
            start_date=first_day.isoformat(),
            end_date=now_local.date().isoformat(),
            tz_offset_minutes=tz_offset_minutes,
            days=days_out,
            totals=s.PnlTotals(
                realized_pnl=float(totals["REALIZED_PNL"]),
                funding_fee=float(totals["FUNDING_FEE"]),
                commission=float(totals["COMMISSION"]),
                net=float(cumulative),
                trades=trades,
                profitable_days=profitable,
                losing_days=losing,
            ),
        )

    async def history_orders(self, symbol: str, limit: int) -> list[dict[str, Any]]:
        rows = await self.client.signed_get("/fapi/v1/allOrders", {"symbol": symbol, "limit": limit})
        return sorted(rows, key=lambda r: int(r.get("time", 0)), reverse=True)

    async def history_trades(self, symbol: str, days: int, limit: int) -> list[dict[str, Any]]:
        # userTrades only accepts a window of at most 7 days
        start_ms = int((datetime.now(timezone.utc) - timedelta(days=days)).timestamp() * 1000)
        rows = await self.client.signed_get(
            "/fapi/v1/userTrades", {"symbol": symbol, "startTime": start_ms, "limit": limit}
        )
        return sorted(rows, key=lambda r: int(r.get("time", 0)), reverse=True)

    async def history_funding(self, days: int, symbol: str | None) -> list[dict[str, Any]]:
        end_ms = int(datetime.now(timezone.utc).timestamp() * 1000)
        start_ms = end_ms - days * 86_400_000
        rows = await self._income("FUNDING_FEE", start_ms, end_ms, symbol)
        return sorted(rows, key=lambda r: int(r.get("time", 0)), reverse=True)

    async def _income(self, income_type: str, start_ms: int, end_ms: int, symbol: str | None) -> list[dict[str, Any]]:
        rows: list[dict[str, Any]] = []
        cursor = start_ms
        for _ in range(INCOME_MAX_PAGES):
            page = await self.client.signed_get(
                "/fapi/v1/income",
                {
                    "incomeType": income_type,
                    "symbol": symbol,
                    "startTime": cursor,
                    "endTime": end_ms,
                    "limit": INCOME_PAGE_LIMIT,
                },
            )
            rows.extend(page)
            if len(page) < INCOME_PAGE_LIMIT:
                break
            cursor = max(int(r["time"]) for r in page) + 1
        return rows

    # --- account settings ------------------------------------------------------

    async def set_leverage(self, req: s.LeverageRequest) -> dict[str, Any]:
        payload = {"leverage": req.leverage}
        return await self._audited(
            "LEVERAGE_CHANGE",
            req.symbol,
            payload,
            lambda: self.client.signed_post("/fapi/v1/leverage", {"symbol": req.symbol, "leverage": req.leverage}),
        )

    async def set_margin_type(self, req: s.MarginTypeRequest) -> dict[str, Any]:
        result = await self._audited(
            "MARGIN_TYPE_CHANGE",
            req.symbol,
            {"margin_type": req.margin_type},
            lambda: self.client.signed_post(
                "/fapi/v1/marginType", {"symbol": req.symbol, "marginType": req.margin_type}
            ),
            ok_codes=(-4046,),
        )
        return {"symbol": req.symbol, "margin_type": req.margin_type, "changed": result is not None}

    async def set_position_mode(self, req: s.PositionModeRequest) -> dict[str, Any]:
        result = await self._audited(
            "POSITION_MODE_CHANGE",
            None,
            {"dual_side_position": req.dual_side_position},
            lambda: self.client.signed_post(
                "/fapi/v1/positionSide/dual", {"dualSidePosition": req.dual_side_position}
            ),
            ok_codes=(-4059,),
        )
        return {"dual_side_position": req.dual_side_position, "changed": result is not None}

    async def adjust_position_margin(self, req: s.PositionMarginRequest) -> dict[str, Any]:
        params = {
            "symbol": req.symbol,
            "amount": req.amount,
            "type": 1 if req.action == "add" else 2,
            "positionSide": req.position_side if req.position_side in ("LONG", "SHORT") else None,
        }
        return await self._audited(
            "POSITION_MARGIN_CHANGE",
            req.symbol,
            {"action": req.action, "amount": req.amount, "position_side": req.position_side},
            lambda: self.client.signed_post("/fapi/v1/positionMargin", params),
        )

    # --- orders ----------------------------------------------------------------

    async def place_order(self, req: s.OrderCreate) -> s.OrderResult:
        rules = await self.rules.get_tradable_rules(req.symbol, self.is_testnet)
        market_lot = req.type in MARKET_LOT_TYPES
        price = normalize_price(rules, req.price) if req.price is not None else None
        stop_price = (
            normalize_price(rules, req.stop_price, field="giá kích hoạt") if req.stop_price is not None else None
        )
        activation = (
            normalize_price(rules, req.activation_price, field="giá kích hoạt trailing")
            if req.activation_price is not None
            else None
        )

        ref = price or stop_price or activation
        needs_ref = req.quote_amount is not None
        wants_ref = needs_ref or bool(req.take_profit or req.stop_loss) or not (req.reduce_only or req.close_position)
        ref_label = "giá đặt lệnh"
        if ref is None and wants_ref:
            try:
                ref = _d(await self.client.get_mark_price(req.symbol))
                ref_label = "giá đánh dấu hiện tại"
            except BinanceError:
                if needs_ref:
                    raise

        quantity: Decimal | None = None
        if not req.close_position:
            if req.quantity is not None:
                quantity = normalize_quantity(rules, req.quantity, market=market_lot)
            else:
                assert ref is not None and req.quote_amount is not None
                quantity = quote_to_quantity(rules, req.quote_amount, ref, market=market_lot)
            if ref is not None and not req.reduce_only:
                check_min_notional(rules, ref, quantity)

        attached: list[tuple[str, s.TpSlSpec, Decimal]] = []
        for kind, spec in (("take_profit", req.take_profit), ("stop_loss", req.stop_loss)):
            if spec is None:
                continue
            stop = normalize_price(rules, spec.stop_price, field=f"giá {kind.replace('_', ' ')}")
            if ref is not None:
                validate_tpsl_direction(req.side == "BUY", kind, stop, ref, ref_label)
            attached.append((kind, spec, stop))

        params = {
            "symbol": req.symbol,
            "side": req.side,
            "type": req.type,
            "quantity": quantity,
            "price": price,
            "stopPrice": stop_price,
            "timeInForce": req.time_in_force or ("GTC" if req.type in LIMIT_TIF_TYPES else None),
            "reduceOnly": req.reduce_only or None,
            "positionSide": req.position_side,
            "closePosition": req.close_position or None,
            "workingType": req.working_type,
            "priceProtect": req.price_protect,
            "activationPrice": activation,
            "callbackRate": req.callback_rate,
            "newClientOrderId": req.client_order_id,
            "newOrderRespType": "RESULT",
        }
        order = await self._audited(
            "ORDER_CREATE", req.symbol, {"params": params}, lambda: self._submit_order(params)
        )

        result = s.OrderResult(
            order=order,
            normalized={
                "quantity": _opt(quantity),
                "price": _opt(price),
                "stop_price": _opt(stop_price),
                "activation_price": _opt(activation),
            },
        )
        closing_side = "SELL" if req.side == "BUY" else "BUY"
        for kind, spec, stop in attached:
            try:
                placed = await self._place_close_conditional(
                    kind, req.symbol, closing_side, req.position_side, spec, stop, parent_order_id=order.get("orderId")
                )
                setattr(result, kind, placed)
            except BinanceError as exc:
                code = exc.code if isinstance(exc, BinanceAPIError) else None
                msg = exc.user_message
                setattr(result, f"{kind}_error", {"code": code, "message": msg, "detail": msg})
        return result

    async def _place_close_conditional(
        self,
        kind: str,
        symbol: str,
        closing_side: str,
        position_side: str | None,
        spec: s.TpSlSpec,
        stop: Decimal,
        *,
        parent_order_id: int | None = None,
        action: str = "ORDER_CREATE",
    ) -> dict[str, Any]:
        params = {
            "symbol": symbol,
            "side": closing_side,
            "type": TP_TYPE if kind == "take_profit" else SL_TYPE,
            "stopPrice": stop,
            "closePosition": True,
            "workingType": spec.working_type,
            "priceProtect": spec.price_protect,
            "positionSide": position_side if position_side in ("LONG", "SHORT") else None,
            "newOrderRespType": "RESULT",
        }
        payload = {"params": params, "kind": kind, "parent_order_id": parent_order_id}
        return await self._audited(action, symbol, payload, lambda: self._submit_order(params))

    async def _submit_order(self, params: dict[str, Any]) -> dict[str, Any]:
        """Send an order via the right endpoint: conditional types use the Algo Order API."""
        if params.get("type") in CONDITIONAL_TYPES:
            return algo_to_order(await self.client.new_algo_order(to_algo_params(params)))
        return await self.client.new_order(params)

    async def _cancel_any(self, symbol: str, order: dict[str, Any]) -> None:
        if order.get("isAlgo"):
            await self.client.cancel_algo_order(int(order["algoId"]))
        else:
            await self.client.cancel_order(symbol, order["orderId"])

    async def amend_order(self, order_id: int, req: s.OrderAmend) -> dict[str, Any]:
        if req.is_algo:
            return await self._amend_algo_order(order_id, req)
        assert req.quantity is not None and req.price is not None
        rules = await self.rules.get_tradable_rules(req.symbol, self.is_testnet)
        quantity = normalize_quantity(rules, req.quantity)
        price = normalize_price(rules, req.price)
        check_min_notional(rules, price, quantity)
        params = {
            "symbol": req.symbol,
            "orderId": order_id,
            "side": req.side,
            "quantity": quantity,
            "price": price,
        }
        return await self._audited(
            "ORDER_AMEND", req.symbol, {"params": params}, lambda: self.client.modify_order(params)
        )

    async def _amend_algo_order(self, algo_id: int, req: s.OrderAmend) -> dict[str, Any]:
        """Algo orders cannot be amended in place: cancel, then re-place with the new values (restore on failure)."""
        rules = await self.rules.get_tradable_rules(req.symbol, self.is_testnet)
        current = algo_to_order(await self.client.get_algo_order(algo_id))
        if current.get("symbol") not in (None, req.symbol):
            raise OrderValidationError("Lệnh điều kiện không thuộc cặp giao dịch này.", "ALGO_SYMBOL_MISMATCH")
        old = self._algo_order_params(current)
        new = dict(old)
        market_lot = old["type"] in MARKET_LOT_TYPES
        if req.stop_price is not None:
            new["stopPrice"] = normalize_price(rules, req.stop_price, field="giá kích hoạt")
        if req.price is not None and not market_lot:
            new["price"] = normalize_price(rules, req.price)
        if req.quantity is not None and not old.get("closePosition"):
            new["quantity"] = normalize_quantity(rules, req.quantity, market=market_lot)
        if req.callback_rate is not None:
            new["callbackRate"] = req.callback_rate
        if req.activation_price is not None:
            new["activationPrice"] = normalize_price(rules, req.activation_price, field="giá kích hoạt trailing")
        if req.working_type is not None:
            new["workingType"] = req.working_type
        if new.get("price") is not None and new.get("quantity") is not None and not new.get("reduceOnly"):
            check_min_notional(rules, new["price"], new["quantity"])

        payload: dict[str, Any] = {"algo_id": algo_id, "old": old, "new": new, "restored": None}

        async def operation() -> dict[str, Any]:
            try:
                await self.client.cancel_algo_order(algo_id)
            except BinanceAPIError as exc:
                if exc.code not in ALREADY_GONE_CODES:
                    raise
                raise OrderValidationError(
                    "Lệnh điều kiện không còn tồn tại (có thể đã kích hoạt hoặc đã bị hủy).", "ALGO_ORDER_GONE"
                ) from None
            try:
                return await self._submit_order(new)
            except BinanceError as exc:
                try:
                    await self._submit_order(old)
                    payload["restored"] = True
                    tail = "Đã khôi phục lệnh cũ."
                except BinanceError:
                    payload["restored"] = False
                    tail = "KHÔNG khôi phục được lệnh cũ, hãy kiểm tra lại các lệnh đang mở."
                raise OrderValidationError(
                    f"Sửa lệnh điều kiện thất bại khi đặt lại lệnh mới: {exc.user_message} {tail}", "ALGO_REPLACE_FAILED"
                ) from exc

        return await self._audited("ORDER_AMEND", req.symbol, payload, operation)

    @staticmethod
    def _algo_order_params(order: dict[str, Any]) -> dict[str, Any]:
        """Rebuild /order style params from a normalised algo order so it can be re-submitted."""
        close = bool(order.get("closePosition"))
        position_side = order.get("positionSide", "BOTH")
        order_type = order["type"]
        price = _d(order.get("price", 0))
        activation = _d(order.get("activatePrice", 0))
        rate = _d(order.get("priceRate", 0))
        return {
            "symbol": order["symbol"],
            "side": order["side"],
            "type": order_type,
            "quantity": None if close else _d(order.get("origQty", 0)),
            "price": price if price > 0 else None,
            "stopPrice": _d(order.get("stopPrice", 0)) or None,
            "timeInForce": order.get("timeInForce") if order_type in LIMIT_TIF_TYPES else None,
            "reduceOnly": True if order.get("reduceOnly") and not close else None,
            "positionSide": position_side if position_side in ("LONG", "SHORT") else None,
            "closePosition": True if close else None,
            "workingType": order.get("workingType"),
            "priceProtect": True if order.get("priceProtect") else None,
            "activationPrice": activation if activation > 0 else None,
            "callbackRate": rate if rate > 0 else None,
        }

    async def cancel_order(self, symbol: str, order_id: int, is_algo: bool = False) -> dict[str, Any]:
        if is_algo:
            return await self._audited(
                "ORDER_CANCEL",
                symbol,
                {"algo_id": order_id, "is_algo": True},
                lambda: self.client.cancel_algo_order(order_id),
            )
        return await self._audited(
            "ORDER_CANCEL", symbol, {"order_id": order_id}, lambda: self.client.cancel_order(symbol, order_id)
        )

    async def cancel_all_orders(self, symbol: str) -> dict[str, Any]:
        async def operation() -> dict[str, Any]:
            regular = await self.client.cancel_all_open_orders(symbol)
            algo = await self.client.cancel_all_algo_orders(symbol)
            return {**regular, "algo": algo}

        return await self._audited("ORDER_CANCEL_ALL", symbol, {}, operation)

    # --- positions -------------------------------------------------------------

    async def _find_position(self, symbol: str, position_side: str | None) -> dict[str, Any]:
        risk = await self.client.get_position_risk(symbol)
        open_positions = [p for p in risk if _d(p.get("positionAmt", 0)) != 0]
        if position_side is not None:
            open_positions = [p for p in open_positions if p.get("positionSide", "BOTH") == position_side]
        if not open_positions:
            raise OrderValidationError(f"Không có vị thế đang mở cho {symbol}.", "NO_POSITION")
        if len(open_positions) > 1:
            raise OrderValidationError(
                f"{symbol} có cả vị thế LONG và SHORT, hãy chỉ định position_side.", "POSITION_SIDE_REQUIRED"
            )
        return open_positions[0]

    def _closing_params(
        self,
        pos: dict[str, Any],
        order_type: str,
        quantity: Decimal,
        price: Decimal | None = None,
    ) -> dict[str, Any]:
        amt = _d(pos["positionAmt"])
        position_side = pos.get("positionSide", "BOTH")
        hedge = position_side in ("LONG", "SHORT")
        return {
            "symbol": pos["symbol"],
            "side": "SELL" if amt > 0 else "BUY",
            "type": order_type,
            "quantity": quantity,
            "price": price,
            "timeInForce": "GTC" if order_type == "LIMIT" else None,
            "positionSide": position_side if hedge else None,
            # reduceOnly is rejected by Binance in hedge mode (positionSide already bounds the order).
            "reduceOnly": None if hedge else True,
            "newOrderRespType": "RESULT",
        }

    async def set_position_tpsl(self, req: s.TpSlRequest) -> dict[str, Any]:
        rules = await self.rules.get_tradable_rules(req.symbol, self.is_testnet)
        pos = await self._find_position(req.symbol, req.position_side)
        amt = _d(pos["positionAmt"])
        is_long = amt > 0
        position_side = pos.get("positionSide", "BOTH")
        closing_side = "SELL" if is_long else "BUY"
        mark = _d(pos.get("markPrice", 0))

        new_orders: list[tuple[str, s.TpSlSpec, Decimal]] = []
        for kind, spec in (("take_profit", req.take_profit), ("stop_loss", req.stop_loss)):
            if spec is None:
                continue
            stop = normalize_price(rules, spec.stop_price, field=f"giá {kind.replace('_', ' ')}")
            if mark > 0:
                validate_tpsl_direction(is_long, kind, stop, mark, "giá đánh dấu hiện tại")
            new_orders.append((kind, spec, stop))

        replace_kinds = {k for k, _, _ in new_orders}
        if req.cancel_take_profit:
            replace_kinds.add("take_profit")
        if req.cancel_stop_loss:
            replace_kinds.add("stop_loss")
        wanted_types = {TP_TYPE if k == "take_profit" else SL_TYPE for k in replace_kinds}

        payload: dict[str, Any] = {
            "position_side": position_side,
            "take_profit": req.take_profit.model_dump() if req.take_profit else None,
            "stop_loss": req.stop_loss.model_dump() if req.stop_loss else None,
            "cancel_take_profit": req.cancel_take_profit,
            "cancel_stop_loss": req.cancel_stop_loss,
            "cancelled_order_ids": [],
            "placed_order_ids": [],
        }

        async def operation() -> dict[str, Any]:
            existing = await self.all_open_orders(req.symbol, strict=True)
            for order in existing:
                if (
                    order.get("symbol", req.symbol) == req.symbol
                    and order.get("positionSide", "BOTH") == position_side
                    and order.get("type") in wanted_types
                    and order.get("closePosition")
                ):
                    try:
                        await self._cancel_any(req.symbol, order)
                    except BinanceAPIError as exc:
                        if exc.code not in ALREADY_GONE_CODES:
                            raise
                    payload["cancelled_order_ids"].append(order["orderId"])
            placed: dict[str, Any] = {"take_profit": None, "stop_loss": None}
            for kind, spec, stop in new_orders:
                params = {
                    "symbol": req.symbol,
                    "side": closing_side,
                    "type": TP_TYPE if kind == "take_profit" else SL_TYPE,
                    "stopPrice": stop,
                    "closePosition": True,
                    "workingType": spec.working_type,
                    "priceProtect": spec.price_protect,
                    "positionSide": position_side if position_side in ("LONG", "SHORT") else None,
                }
                placed[kind] = await self._submit_order(params)
                payload["placed_order_ids"].append(placed[kind].get("orderId"))
            return placed

        placed = await self._audited("POSITION_TPSL", req.symbol, payload, operation)
        return {
            "symbol": req.symbol,
            "position_side": position_side,
            "cancelled_order_ids": payload["cancelled_order_ids"],
            "take_profit": placed["take_profit"],
            "stop_loss": placed["stop_loss"],
        }

    async def close_position(self, req: s.ClosePositionRequest) -> dict[str, Any]:
        pos = await self._find_position(req.symbol, req.position_side)
        rules = await self.rules.get_tradable_rules(req.symbol, self.is_testnet)
        market = req.type == "MARKET"
        full = abs(_d(pos["positionAmt"]))
        if req.quantity is not None:
            if req.quantity > full:
                raise OrderValidationError(
                    f"Số lượng đóng {fmt_decimal(req.quantity)} lớn hơn vị thế hiện có ({fmt_decimal(full)}).", "CLOSE_QTY_TOO_HIGH"
                )
            quantity = full if req.quantity == full else normalize_quantity(rules, req.quantity, market=market)
        elif req.percent == 100:
            quantity = full
        else:
            quantity = normalize_quantity(rules, full * req.percent / 100, market=market)
        percent = (quantity / full * 100).quantize(Decimal("0.01")) if req.quantity is not None and full else req.percent
        price = normalize_price(rules, req.price) if req.price is not None else None
        params = self._closing_params(pos, req.type, quantity, price)
        payload = {"percent": percent, "params": params}
        order = await self._audited("POSITION_CLOSE", req.symbol, payload, lambda: self.client.new_order(params))
        return {"order": order, "closed_quantity": fmt_decimal(quantity), "percent": fmt_decimal(percent)}

    async def close_all_positions(self) -> dict[str, Any]:
        risk = await self.client.get_position_risk()
        results: list[dict[str, Any]] = []
        for pos in risk:
            amt = _d(pos.get("positionAmt", 0))
            if amt == 0:
                continue
            entry: dict[str, Any] = {"symbol": pos["symbol"], "position_side": pos.get("positionSide", "BOTH")}
            try:
                params = self._closing_params(pos, "MARKET", abs(amt))
                order = await self._audited(
                    "POSITION_CLOSE_ALL", pos["symbol"], {"params": params}, lambda p=params: self.client.new_order(p)
                )
                entry.update(status="success", order=order)
            except BinanceError as exc:
                entry.update(
                    status="failed",
                    error={"code": exc.code if isinstance(exc, BinanceAPIError) else None, "message": exc.user_message},
                )
            results.append(entry)
        failed = sum(1 for r in results if r["status"] == "failed")
        return {"total": len(results), "closed": len(results) - failed, "failed": failed, "results": results}
