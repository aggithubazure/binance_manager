from decimal import Decimal
from typing import Any, Literal

from pydantic import BaseModel, Field, field_validator, model_validator

Side = Literal["BUY", "SELL"]
OrderType = Literal[
    "LIMIT",
    "MARKET",
    "STOP",
    "STOP_MARKET",
    "TAKE_PROFIT",
    "TAKE_PROFIT_MARKET",
    "TRAILING_STOP_MARKET",
]
PositionSide = Literal["BOTH", "LONG", "SHORT"]
WorkingType = Literal["MARK_PRICE", "CONTRACT_PRICE"]
TimeInForce = Literal["GTC", "IOC", "FOK", "GTX"]
MarginType = Literal["ISOLATED", "CROSSED"]

SYMBOL_PATTERN = r"^[A-Za-z0-9_]{3,30}$"


class SymbolModel(BaseModel):
    symbol: str = Field(pattern=SYMBOL_PATTERN)

    @field_validator("symbol", mode="after")
    @classmethod
    def _upper(cls, v: str) -> str:
        return v.upper()


class TpSlSpec(BaseModel):
    stop_price: Decimal = Field(gt=0)
    working_type: WorkingType = "MARK_PRICE"
    price_protect: bool | None = None


class OrderCreate(SymbolModel):
    side: Side
    type: OrderType
    quantity: Decimal | None = Field(default=None, gt=0)
    quote_amount: Decimal | None = Field(default=None, gt=0, description="Notional in USDT, converted to coin quantity")
    price: Decimal | None = Field(default=None, gt=0)
    stop_price: Decimal | None = Field(default=None, gt=0)
    time_in_force: TimeInForce | None = None
    reduce_only: bool | None = None
    position_side: PositionSide | None = None
    close_position: bool | None = None
    working_type: WorkingType | None = None
    price_protect: bool | None = None
    activation_price: Decimal | None = Field(default=None, gt=0)
    callback_rate: Decimal | None = Field(default=None, ge=Decimal("0.1"), le=5)
    client_order_id: str | None = Field(default=None, pattern=r"^[\.A-Z\:/a-z0-9_-]{1,36}$")
    take_profit: TpSlSpec | None = None
    stop_loss: TpSlSpec | None = None

    @model_validator(mode="after")
    def _check_shape(self):
        t = self.type
        if self.close_position:
            if t not in ("STOP_MARKET", "TAKE_PROFIT_MARKET"):
                raise ValueError("close_position chỉ dùng được với STOP_MARKET / TAKE_PROFIT_MARKET")
            if self.quantity is not None or self.quote_amount is not None or self.reduce_only:
                raise ValueError("close_position không đi kèm quantity/quote_amount/reduce_only")
        elif (self.quantity is None) == (self.quote_amount is None):
            raise ValueError("Cần đúng một trong hai: quantity hoặc quote_amount")

        if t in ("LIMIT", "STOP", "TAKE_PROFIT") and self.price is None:
            raise ValueError(f"Lệnh {t} cần price")
        if t in ("STOP", "STOP_MARKET", "TAKE_PROFIT", "TAKE_PROFIT_MARKET") and self.stop_price is None:
            raise ValueError(f"Lệnh {t} cần stop_price")
        if t == "TRAILING_STOP_MARKET" and self.callback_rate is None:
            raise ValueError("Lệnh TRAILING_STOP_MARKET cần callback_rate (0.1 - 5)")
        if t == "MARKET" and (self.price is not None or self.stop_price is not None):
            raise ValueError("Lệnh MARKET không nhận price/stop_price")
        if (self.take_profit or self.stop_loss) and (
            self.reduce_only or self.close_position or t in ("STOP_MARKET", "TAKE_PROFIT_MARKET", "TRAILING_STOP_MARKET")
        ):
            raise ValueError("TP/SL đi kèm chỉ áp dụng cho lệnh mở vị thế")
        return self


class OrderAmend(SymbolModel):
    side: Side
    quantity: Decimal | None = Field(default=None, gt=0)
    price: Decimal | None = Field(default=None, gt=0)
    # Algo (conditional) orders cannot be PUT: the service cancels and re-places them with these values.
    is_algo: bool = False
    stop_price: Decimal | None = Field(default=None, gt=0)
    callback_rate: Decimal | None = Field(default=None, ge=Decimal("0.1"), le=5)
    activation_price: Decimal | None = Field(default=None, gt=0)
    working_type: WorkingType | None = None

    @model_validator(mode="after")
    def _check_amend(self):
        if not self.is_algo and (self.quantity is None or self.price is None):
            raise ValueError("Sửa lệnh LIMIT cần cả quantity và price")
        return self


class LeverageRequest(SymbolModel):
    leverage: int = Field(ge=1, le=125)


class MarginTypeRequest(SymbolModel):
    margin_type: MarginType


class PositionModeRequest(BaseModel):
    dual_side_position: bool


class PositionMarginRequest(SymbolModel):
    amount: Decimal = Field(gt=0)
    action: Literal["add", "reduce"] = "add"
    position_side: PositionSide | None = None


class TpSlRequest(SymbolModel):
    position_side: PositionSide | None = None
    take_profit: TpSlSpec | None = None
    stop_loss: TpSlSpec | None = None
    cancel_take_profit: bool = False
    cancel_stop_loss: bool = False

    @model_validator(mode="after")
    def _needs_action(self):
        if not (self.take_profit or self.stop_loss or self.cancel_take_profit or self.cancel_stop_loss):
            raise ValueError("Cần ít nhất một trong: take_profit, stop_loss, cancel_take_profit, cancel_stop_loss")
        if (self.take_profit and self.cancel_take_profit) or (self.stop_loss and self.cancel_stop_loss):
            raise ValueError("Không thể vừa đặt vừa hủy cùng một loại TP/SL")
        return self


class ClosePositionRequest(SymbolModel):
    position_side: PositionSide | None = None
    type: Literal["MARKET", "LIMIT"] = "MARKET"
    percent: Decimal = Field(default=Decimal("100"), gt=0, le=100)
    # Exact coin quantity to close; takes precedence over percent (floored to stepSize, capped by the position size)
    quantity: Decimal | None = Field(default=None, gt=0)
    price: Decimal | None = Field(default=None, gt=0)

    @model_validator(mode="after")
    def _limit_needs_price(self):
        if self.type == "LIMIT" and self.price is None:
            raise ValueError("Đóng vị thế bằng LIMIT cần price")
        return self


# --- responses -----------------------------------------------------------------


class AssetBalanceOut(BaseModel):
    asset: str
    wallet_balance: float
    available_balance: float
    unrealized_pnl: float
    margin_balance: float


class BalanceOut(BaseModel):
    wallet_balance: float
    margin_balance: float
    available_balance: float
    unrealized_pnl: float
    maint_margin: float
    initial_margin: float
    margin_ratio: float = Field(description="Maintenance margin / margin balance, in percent")
    can_trade: bool
    assets: list[AssetBalanceOut] = []


class AttachedOrderOut(BaseModel):
    order_id: int
    type: str
    stop_price: float
    working_type: str | None = None
    is_algo: bool = False


class PositionOut(BaseModel):
    symbol: str
    side: Literal["LONG", "SHORT"]
    position_side: str
    size: float
    position_amt: float
    entry_price: float
    mark_price: float
    liquidation_price: float
    leverage: int
    margin_type: str
    unrealized_pnl: float
    roe_percent: float
    notional: float
    isolated_margin: float
    take_profit: AttachedOrderOut | None = None
    stop_loss: AttachedOrderOut | None = None


class PnlDay(BaseModel):
    date: str
    realized_pnl: float
    funding_fee: float
    commission: float
    net: float
    cumulative_net: float
    trades: int


class PnlTotals(BaseModel):
    realized_pnl: float
    funding_fee: float
    commission: float
    net: float
    trades: int
    profitable_days: int
    losing_days: int


class PnlHistoryOut(BaseModel):
    start_date: str
    end_date: str
    tz_offset_minutes: int
    days: list[PnlDay]
    totals: PnlTotals


class OrderResult(BaseModel):
    order: dict[str, Any]
    normalized: dict[str, str | None]
    take_profit: dict[str, Any] | None = None
    stop_loss: dict[str, Any] | None = None
    take_profit_error: dict[str, Any] | None = None
    stop_loss_error: dict[str, Any] | None = None
