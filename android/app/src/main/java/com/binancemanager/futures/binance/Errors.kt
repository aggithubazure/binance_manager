package com.binancemanager.futures.binance

import java.math.BigDecimal

/** Base class of failures. Messages never contain credentials. */
open class BinanceException(message: String) : Exception(message) {
    open val userMessage: String get() = message ?: "Đã xảy ra lỗi."
}

class BinanceNetworkException(message: String, val timeout: Boolean = false) : BinanceException(message)

/** Local pre-flight validation failure; nothing was sent to Binance. Message is Vietnamese. */
class OrderValidationException(message: String, val code: String = "VALIDATION_ERROR") : BinanceException(message)

class BinanceApiException(val httpStatus: Int, val code: Int?, val msg: String) :
    BinanceException(if (code != null) "Binance API error $code: $msg" else "HTTP $httpStatus: $msg") {
    override val userMessage: String get() = BinanceErrors.translate(code, httpStatus, msg)
}

object BinanceErrors {
    const val TIMESTAMP_OUT_OF_WINDOW = -1021
    const val LISTEN_KEY_NOT_FOUND = -1125
    val FATAL_AUTH_CODES = setOf(-2014, -2015, -2008, -1022)
    val ALREADY_GONE_CODES = setOf(-2011, -2013)

    val messagesVi: Map<Int, String> = mapOf(
        -1000 to "Binance gặp lỗi không xác định, vui lòng thử lại.",
        -1001 to "Mất kết nối nội bộ với Binance, vui lòng thử lại.",
        -1002 to "API Key không có quyền thực hiện thao tác này.",
        -1003 to "Gửi quá nhiều yêu cầu tới Binance, vui lòng chờ một lát rồi thử lại.",
        -1006 to "Binance chưa trả kết quả cho yêu cầu, hãy kiểm tra lại trạng thái lệnh.",
        -1007 to "Binance phản hồi quá thời gian chờ, hãy kiểm tra lại trạng thái lệnh trước khi thử lại.",
        -1013 to "Lệnh không đạt điều kiện bộ lọc của sàn (giá/khối lượng/giá trị tối thiểu).",
        -1015 to "Đặt quá nhiều lệnh trong thời gian ngắn, vui lòng chờ một lát.",
        -1021 to "Đồng hồ điện thoại lệch so với Binance (timestamp ngoài recvWindow). Hãy bật đồng bộ giờ tự động.",
        -1022 to "Chữ ký không hợp lệ, hãy kiểm tra lại API Secret.",
        -1100 to "Tham số chứa ký tự không hợp lệ.",
        -1101 to "Gửi thừa hoặc thiếu tham số bắt buộc.",
        -1102 to "Thiếu tham số bắt buộc hoặc tham số rỗng.",
        -1103 to "Có tham số không được Binance hỗ trợ.",
        -1104 to "Có tham số bắt buộc chưa được gửi.",
        -1105 to "Tham số bị để trống.",
        -1106 to "Tham số không cần thiết đã được gửi (ví dụ reduceOnly khi đang ở chế độ Hedge).",
        -1111 to "Số chữ số thập phân vượt quá độ chính xác cho phép của cặp giao dịch.",
        -1112 to "Sổ lệnh trống, không thể khớp lệnh thị trường.",
        -1114 to "Tham số TimeInForce không hợp lệ cho loại lệnh này.",
        -1115 to "TimeInForce không hợp lệ.",
        -1116 to "Loại lệnh không hợp lệ.",
        -1117 to "Chiều lệnh (BUY/SELL) không hợp lệ.",
        -1118 to "ClientOrderId không được để trống.",
        -1120 to "Khoảng thời gian (interval) không hợp lệ.",
        -1121 to "Cặp giao dịch (symbol) không hợp lệ.",
        -1125 to "ListenKey không tồn tại.",
        -1127 to "Khoảng thời gian truy vấn quá dài.",
        -1128 to "Tổ hợp tham số không hợp lệ.",
        -1130 to "Giá trị tham số không hợp lệ.",
        -2010 to "Lệnh mới bị từ chối.",
        -2011 to "Hủy lệnh bị từ chối (lệnh có thể đã khớp hoặc đã bị hủy).",
        -2013 to "Lệnh không tồn tại (có thể đã khớp hoặc đã bị hủy).",
        -2014 to "Định dạng API Key không hợp lệ.",
        -2015 to "API Key không hợp lệ, IP chưa được whitelist hoặc thiếu quyền Futures.",
        -2016 to "Không thể đổi đòn bẩy vì vượt mức tối đa cho phép với giá trị vị thế hiện tại.",
        -2017 to "API Key bị khóa.",
        -2018 to "Số dư không đủ.",
        -2019 to "Ký quỹ (margin) không đủ để thực hiện lệnh.",
        -2020 to "Không thể khớp lệnh với giá hiện tại.",
        -2021 to "Lệnh sẽ kích hoạt ngay lập tức: giá kích hoạt (stop/TP) không hợp lệ so với giá hiện tại.",
        -2022 to "Lệnh ReduceOnly bị từ chối: không có vị thế để giảm hoặc sai chiều lệnh.",
        -2023 to "Tài khoản đang bị thanh lý.",
        -2024 to "Khối lượng vị thế không đủ.",
        -2025 to "Đã đạt số lượng lệnh mở tối đa.",
        -2026 to "Loại lệnh ReduceOnly không được hỗ trợ cho thao tác này.",
        -2027 to "Vượt quá mức vị thế tối đa với đòn bẩy hiện tại.",
        -2028 to "Ký quỹ không đủ cho đòn bẩy này, hãy giảm đòn bẩy hoặc nạp thêm ký quỹ.",
        -4000 to "Lệnh không hợp lệ.",
        -4001 to "Giá phải lớn hơn 0.",
        -4002 to "Giá quá lớn.",
        -4003 to "Khối lượng phải lớn hơn 0.",
        -4004 to "Khối lượng nhỏ hơn mức tối thiểu của cặp giao dịch.",
        -4005 to "Khối lượng vượt quá mức tối đa của cặp giao dịch.",
        -4006 to "Giá kích hoạt (stop price) phải lớn hơn 0.",
        -4007 to "Giá kích hoạt quá lớn.",
        -4014 to "Giá không phải là bội số của tickSize.",
        -4015 to "ClientOrderId không hợp lệ.",
        -4016 to "Giá vượt quá giới hạn cho phép so với giá đánh dấu (mark price).",
        -4023 to "Khối lượng không phải là bội số của stepSize.",
        -4024 to "Giá kích hoạt không hợp lệ.",
        -4028 to "Đòn bẩy không hợp lệ.",
        -4029 to "Độ chính xác của giá không hợp lệ.",
        -4030 to "Độ chính xác của khối lượng không hợp lệ.",
        -4031 to "Độ chính xác của giá kích hoạt không hợp lệ.",
        -4044 to "Loại ký quỹ không hợp lệ.",
        -4045 to "Đã đạt giới hạn số lệnh Stop tối đa.",
        -4046 to "Loại ký quỹ đã đúng như yêu cầu, không cần thay đổi.",
        -4047 to "Không thể đổi loại ký quỹ khi còn lệnh đang mở.",
        -4048 to "Không thể đổi loại ký quỹ khi đang có vị thế.",
        -4049 to "Số tiền ký quỹ thêm không hợp lệ.",
        -4050 to "Số dư không đủ để thêm ký quỹ.",
        -4051 to "Không đủ ký quỹ để rút.",
        -4052 to "Không thể thay đổi ký quỹ cho vị thế Cross.",
        -4054 to "Không thể thêm ký quỹ cho vị thế Cross.",
        -4055 to "Số tiền ký quỹ phải được nhập.",
        -4056 to "API Key không hợp lệ.",
        -4057 to "ApiSecret không hợp lệ.",
        -4059 to "Chế độ vị thế đã đúng như yêu cầu, không cần thay đổi.",
        -4060 to "Chế độ vị thế (Hedge/One-way) không hợp lệ.",
        -4061 to "positionSide của lệnh không khớp với chế độ vị thế hiện tại của tài khoản.",
        -4062 to "Chế độ vị thế (hedge) đang bật nên không thể đặt lệnh theo cách này.",
        -4063 to "Giá trị duration không hợp lệ.",
        -4064 to "Giá trị khối lượng không hợp lệ.",
        -4067 to "Không thể đổi chế độ vị thế khi còn lệnh đang mở.",
        -4068 to "Không thể đổi chế độ vị thế khi đang có vị thế.",
        -4086 to "Thông số trailing stop không hợp lệ.",
        -4087 to "Chỉ lệnh ReduceOnly mới được phép với cặp giao dịch này.",
        -4088 to "Không được đặt lệnh khi cặp giao dịch đang giới hạn giao dịch.",
        -4104 to "Loại hợp đồng không hợp lệ.",
        -4120 to "Binance yêu cầu đặt lệnh điều kiện (Stop/TP/SL/Trailing) qua Algo Order API. Hãy cập nhật ứng dụng lên phiên bản mới nhất.",
        -4131 to "Giá tốt nhất của đối thủ không thỏa điều kiện PERCENT_PRICE của sàn.",
        -4135 to "Lệnh Stop không hợp lệ với vị thế hiện tại.",
        -4137 to "Giá đóng vị thế không hợp lệ.",
        -4164 to "Giá trị lệnh (notional) nhỏ hơn mức tối thiểu của sàn (thường là 5 USDT).",
        -4165 to "Khoảng thời gian không hợp lệ.",
        -4183 to "Giá vượt quá giới hạn trên của sàn cho cặp giao dịch này.",
        -4184 to "Giá thấp hơn giới hạn dưới của sàn cho cặp giao dịch này.",
        -4192 to "Cross Margin không còn khả dụng cho cặp giao dịch này.",
        -4400 to "Tài khoản bị hạn chế, không thể thực hiện thao tác này.",
        -4401 to "Tài khoản chỉ được phép giao dịch ở chế độ hạn chế.",
        -5021 to "Lệnh FOK không thể khớp toàn bộ.",
        -5022 to "Lệnh Post-only sẽ khớp ngay nên bị từ chối.",
        -5024 to "Số lượng lệnh Stop vượt quá giới hạn.",
    )

    val httpStatusMessagesVi: Map<Int, String> = mapOf(
        401 to "Binance từ chối xác thực (API Key không hợp lệ).",
        403 to "Yêu cầu bị Binance chặn (WAF/IP bị giới hạn).",
        404 to "Không tìm thấy tài nguyên trên Binance.",
        418 to "IP đã bị Binance tạm khóa do gửi quá nhiều yêu cầu.",
        429 to "Gửi quá nhiều yêu cầu tới Binance, vui lòng chờ một lát rồi thử lại.",
        500 to "Binance gặp lỗi nội bộ, vui lòng thử lại sau.",
        502 to "Binance gặp lỗi gateway, vui lòng thử lại sau.",
        503 to "Binance đang quá tải hoặc bảo trì, vui lòng thử lại sau.",
        504 to "Binance phản hồi quá thời gian chờ, hãy kiểm tra lại trạng thái lệnh.",
    )

    fun translate(code: Int?, httpStatus: Int, rawMsg: String): String {
        if (code != null) messagesVi[code]?.let { return it }
        if (code == null) httpStatusMessagesVi[httpStatus]?.let { return it }
        val detail = if (rawMsg.isNotEmpty()) ": $rawMsg" else ""
        return "Binance từ chối yêu cầu$detail"
    }
}

/** Plain (non-scientific) decimal string without trailing zeros, e.g. 1E-8 -> "0.00000001". */
fun BigDecimal.fmt(): String = if (signum() == 0) "0" else stripTrailingZeros().toPlainString()
