class BinanceError(Exception):
    """Base class for Binance client failures. Messages never contain credentials."""

    @property
    def user_message(self) -> str:
        return str(self)


class BinanceNetworkError(BinanceError):
    def __init__(self, message: str, *, timeout: bool = False):
        self.timeout = timeout
        super().__init__(message)


# Mã lỗi Binance Futures -> thông báo tiếng Việt cho người dùng cuối.
ERROR_MESSAGES_VI: dict[int, str] = {
    -1000: "Binance gặp lỗi không xác định, vui lòng thử lại.",
    -1001: "Mất kết nối nội bộ với Binance, vui lòng thử lại.",
    -1002: "API Key không có quyền thực hiện thao tác này.",
    -1003: "Gửi quá nhiều yêu cầu tới Binance, vui lòng chờ một lát rồi thử lại.",
    -1006: "Binance chưa trả kết quả cho yêu cầu, hãy kiểm tra lại trạng thái lệnh.",
    -1007: "Binance phản hồi quá thời gian chờ, hãy kiểm tra lại trạng thái lệnh trước khi thử lại.",
    -1013: "Lệnh không đạt điều kiện bộ lọc của sàn (giá/khối lượng/giá trị tối thiểu).",
    -1015: "Đặt quá nhiều lệnh trong thời gian ngắn, vui lòng chờ một lát.",
    -1021: "Đồng hồ máy chủ lệch so với Binance (timestamp ngoài recvWindow).",
    -1022: "Chữ ký không hợp lệ, hãy kiểm tra lại API Secret.",
    -1100: "Tham số chứa ký tự không hợp lệ.",
    -1101: "Gửi thừa hoặc thiếu tham số bắt buộc.",
    -1102: "Thiếu tham số bắt buộc hoặc tham số rỗng.",
    -1103: "Có tham số không được Binance hỗ trợ.",
    -1104: "Có tham số bắt buộc chưa được gửi.",
    -1105: "Tham số bị để trống.",
    -1106: "Tham số không cần thiết đã được gửi (ví dụ reduceOnly khi đang ở chế độ Hedge).",
    -1111: "Số chữ số thập phân vượt quá độ chính xác cho phép của cặp giao dịch.",
    -1112: "Sổ lệnh trống, không thể khớp lệnh thị trường.",
    -1114: "Tham số TimeInForce không hợp lệ cho loại lệnh này.",
    -1115: "TimeInForce không hợp lệ.",
    -1116: "Loại lệnh không hợp lệ.",
    -1117: "Chiều lệnh (BUY/SELL) không hợp lệ.",
    -1118: "ClientOrderId không được để trống.",
    -1120: "Khoảng thời gian (interval) không hợp lệ.",
    -1121: "Cặp giao dịch (symbol) không hợp lệ.",
    -1125: "ListenKey không tồn tại.",
    -1127: "Khoảng thời gian truy vấn quá dài.",
    -1128: "Tổ hợp tham số không hợp lệ.",
    -1130: "Giá trị tham số không hợp lệ.",
    -2010: "Lệnh mới bị từ chối.",
    -2011: "Hủy lệnh bị từ chối (lệnh có thể đã khớp hoặc đã bị hủy).",
    -2013: "Lệnh không tồn tại (có thể đã khớp hoặc đã bị hủy).",
    -2014: "Định dạng API Key không hợp lệ.",
    -2015: "API Key không hợp lệ, IP chưa được whitelist hoặc thiếu quyền Futures.",
    -2016: "Không thể đổi đòn bẩy vì vượt mức tối đa cho phép với giá trị vị thế hiện tại.",
    -2017: "API Key bị khóa.",
    -2018: "Số dư không đủ.",
    -2019: "Ký quỹ (margin) không đủ để thực hiện lệnh.",
    -2020: "Không thể khớp lệnh với giá hiện tại.",
    -2021: "Lệnh sẽ kích hoạt ngay lập tức: giá kích hoạt (stop/TP) không hợp lệ so với giá hiện tại.",
    -2022: "Lệnh ReduceOnly bị từ chối: không có vị thế để giảm hoặc sai chiều lệnh.",
    -2023: "Tài khoản đang bị thanh lý.",
    -2024: "Khối lượng vị thế không đủ.",
    -2025: "Đã đạt số lượng lệnh mở tối đa.",
    -2026: "Loại lệnh ReduceOnly không được hỗ trợ cho thao tác này.",
    -2027: "Vượt quá mức vị thế tối đa với đòn bẩy hiện tại.",
    -2028: "Ký quỹ không đủ cho đòn bẩy này, hãy giảm đòn bẩy hoặc nạp thêm ký quỹ.",
    -4000: "Lệnh không hợp lệ.",
    -4001: "Giá phải lớn hơn 0.",
    -4002: "Giá quá lớn.",
    -4003: "Khối lượng phải lớn hơn 0.",
    -4004: "Khối lượng nhỏ hơn mức tối thiểu của cặp giao dịch.",
    -4005: "Khối lượng vượt quá mức tối đa của cặp giao dịch.",
    -4006: "Giá kích hoạt (stop price) phải lớn hơn 0.",
    -4007: "Giá kích hoạt quá lớn.",
    -4014: "Giá không phải là bội số của tickSize.",
    -4015: "ClientOrderId không hợp lệ.",
    -4016: "Giá vượt quá giới hạn cho phép so với giá đánh dấu (mark price).",
    -4023: "Khối lượng không phải là bội số của stepSize.",
    -4024: "Giá kích hoạt không hợp lệ.",
    -4028: "Đòn bẩy không hợp lệ.",
    -4029: "Độ chính xác của giá không hợp lệ.",
    -4030: "Độ chính xác của khối lượng không hợp lệ.",
    -4031: "Độ chính xác của giá kích hoạt không hợp lệ.",
    -4044: "Loại ký quỹ không hợp lệ.",
    -4045: "Đã đạt giới hạn số lệnh Stop tối đa.",
    -4046: "Loại ký quỹ đã đúng như yêu cầu, không cần thay đổi.",
    -4047: "Không thể đổi loại ký quỹ khi còn lệnh đang mở.",
    -4048: "Không thể đổi loại ký quỹ khi đang có vị thế.",
    -4049: "Số tiền ký quỹ thêm không hợp lệ.",
    -4050: "Số dư không đủ để thêm ký quỹ.",
    -4051: "Không đủ ký quỹ để rút.",
    -4052: "Không thể thay đổi ký quỹ cho vị thế Cross.",
    -4054: "Không thể thêm ký quỹ cho vị thế Cross.",
    -4055: "Số tiền ký quỹ phải được nhập.",
    -4056: "API Key không hợp lệ.",
    -4057: "ApiSecret không hợp lệ.",
    -4059: "Chế độ vị thế đã đúng như yêu cầu, không cần thay đổi.",
    -4060: "Chế độ vị thế (Hedge/One-way) không hợp lệ.",
    -4061: "positionSide của lệnh không khớp với chế độ vị thế hiện tại của tài khoản.",
    -4062: "Chế độ vị thế (hedge) đang bật nên không thể đặt lệnh theo cách này.",
    -4063: "Giá trị duration không hợp lệ.",
    -4064: "Giá trị khối lượng không hợp lệ.",
    -4067: "Không thể đổi chế độ vị thế khi còn lệnh đang mở.",
    -4068: "Không thể đổi chế độ vị thế khi đang có vị thế.",
    -4086: "Thông số trailing stop không hợp lệ.",
    -4087: "Chỉ lệnh ReduceOnly mới được phép với cặp giao dịch này.",
    -4088: "Không được đặt lệnh khi cặp giao dịch đang giới hạn giao dịch.",
    -4104: "Loại hợp đồng không hợp lệ.",
    -4131: "Giá tốt nhất của đối thủ không thỏa điều kiện PERCENT_PRICE của sàn.",
    -4120: "Loại lệnh điều kiện (Stop/TP/Trailing) phải đặt qua Algo Order API của Binance — hệ thống đã chuyển sang API này, hãy thử lại.",
    -4130: "Đã có lệnh Stop/TP đóng toàn bộ vị thế cùng chiều đang mở cho cặp này.",
    -4135: "Lệnh Stop không hợp lệ với vị thế hiện tại.",
    -4137: "Giá đóng vị thế không hợp lệ.",
    -4164: "Giá trị lệnh (notional) nhỏ hơn mức tối thiểu của sàn (thường là 5 USDT).",
    -4165: "Khoảng thời gian không hợp lệ.",
    -4183: "Giá vượt quá giới hạn trên của sàn cho cặp giao dịch này.",
    -4184: "Giá thấp hơn giới hạn dưới của sàn cho cặp giao dịch này.",
    -4192: "Cross Margin không còn khả dụng cho cặp giao dịch này.",
    -4400: "Tài khoản bị hạn chế, không thể thực hiện thao tác này.",
    -4401: "Tài khoản chỉ được phép giao dịch ở chế độ hạn chế.",
    -5021: "Lệnh FOK không thể khớp toàn bộ.",
    -5022: "Lệnh Post-only sẽ khớp ngay nên bị từ chối.",
    -5024: "Số lượng lệnh Stop vượt quá giới hạn.",
}

HTTP_STATUS_MESSAGES_VI: dict[int, str] = {
    401: "Binance từ chối xác thực (API Key không hợp lệ).",
    403: "Yêu cầu bị Binance chặn (WAF/IP bị giới hạn).",
    404: "Không tìm thấy tài nguyên trên Binance.",
    418: "IP đã bị Binance tạm khóa do gửi quá nhiều yêu cầu.",
    429: "Gửi quá nhiều yêu cầu tới Binance, vui lòng chờ một lát rồi thử lại.",
    500: "Binance gặp lỗi nội bộ, vui lòng thử lại sau.",
    502: "Binance gặp lỗi gateway, vui lòng thử lại sau.",
    503: "Binance đang quá tải hoặc bảo trì, vui lòng thử lại sau.",
    504: "Binance phản hồi quá thời gian chờ, hãy kiểm tra lại trạng thái lệnh.",
}


def translate_error(code: int | None, status_code: int, raw_msg: str) -> str:
    if code is not None and code in ERROR_MESSAGES_VI:
        return ERROR_MESSAGES_VI[code]
    if code is None and status_code in HTTP_STATUS_MESSAGES_VI:
        return HTTP_STATUS_MESSAGES_VI[status_code]
    detail = f": {raw_msg}" if raw_msg else ""
    return f"Binance từ chối yêu cầu{detail}"


class BinanceAPIError(BinanceError):
    def __init__(self, status_code: int, code: int | None, msg: str):
        self.status_code = status_code
        self.code = code
        self.msg = msg
        super().__init__(f"Binance API error {code}: {msg}" if code is not None else f"HTTP {status_code}: {msg}")

    @property
    def user_message(self) -> str:
        return translate_error(self.code, self.status_code, self.msg)

    @property
    def http_status(self) -> int:
        """HTTP status the REST API should answer with."""
        if self.status_code in (418, 429):
            return 429
        if self.status_code >= 500:
            return 502
        return 400
