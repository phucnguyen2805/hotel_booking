
const METHOD_NOTES = {
    cash: "Bạn thanh toán trực tiếp tại khách sạn khi nhận phòng.",
    transfer: "Hệ thống ghi nhận phương thức chuyển khoản theo mã đặt phòng.",
    card: "Hệ thống chỉ ghi nhận phương thức thẻ, không yêu cầu nhập số thẻ."
};

const PAYMENT_LABELS = {
    paid: "Đã thanh toán",
    refund_pending: "Chờ hoàn tiền",
    refunded: "Đã hoàn tiền",
    unpaid: "Chưa thanh toán"
};

function selectedMethod() {
    const checked = document.querySelector("input[name=paymentMethod]:checked");
    return checked ? checked.value : "cash";
}

function onMethodChange() {
    const method = selectedMethod();
    document.getElementById("transferInfo").hidden = method !== "transfer";
    document.getElementById("methodNoteText").textContent = METHOD_NOTES[method] || "";
    document.getElementById("methodNote").hidden = method === "transfer";
}

async function loadPaymentBooking(bookingId) {
    const guestId = getCurrentUserId();
    try {
        const res = await fetch(`/bookings/guest/${encodeURIComponent(guestId)}`);
        if (!res.ok) throw new Error("Không tải được thông tin đặt phòng");
        const list = await res.json();
        const booking = (Array.isArray(list) ? list : []).find(b => b.bookingId === bookingId);
        if (!booking) {
            document.getElementById("payHotelName").textContent = "Không tìm thấy đặt phòng";
            setPayDisabled("Không tìm thấy mã đặt phòng này trong tài khoản của bạn.");
            return;
        }
        renderSummary(booking);
    } catch (error) {
        console.error(error);
        document.getElementById("payHotelName").textContent = "--";
        showToast(error.message, "error");
    }
}

function renderSummary(b) {
    document.getElementById("payHotelName").textContent = b.hotelName || b.hotelId || "--";
    const room = [b.roomType ? "Phòng " + b.roomType : "", b.roomId ? "mã " + b.roomId : ""].filter(Boolean).join(", ");
    const stay = [b.nights ? b.nights + " đêm" : "", b.guests ? b.guests + " khách" : ""].filter(Boolean).join(", ");
    document.getElementById("payRoom").textContent = [room, stay].filter(Boolean).join(". ");
    document.getElementById("payDates").textContent = `${formatDateVN(b.checkIn)} đến ${formatDateVN(b.checkOut)}`;
    document.getElementById("payPrice").textContent = b.pricePerNight ? formatVnd(b.pricePerNight) : "--";
    document.getElementById("payTotal").textContent = formatVnd(b.total);
    const payment = b.paymentStatus || "unpaid";
    document.getElementById("payState").textContent = PAYMENT_LABELS[payment] || payment;

    const img = document.getElementById("payHotelImg");
    img.src = getHotelImage({ hotelId: b.hotelId });
    img.alt = "Ảnh minh họa " + (b.hotelName || "");
    img.onerror = () => imgFallback(img);

    if (b.status === "cancelled") {
        setPayDisabled("Đặt phòng này đã bị hủy nên không thể thanh toán.");
    } else if (payment === "paid") {
        setPayDisabled("Đặt phòng này đã được thanh toán.", "success");
    }
}

function setPayDisabled(text, type = "warning") {
    const button = document.getElementById("payBtn");
    button.disabled = true;
    const msg = document.getElementById("payMessage");
    msg.className = "booking-message alert alert-" + type;
    msg.textContent = text;
}

async function submitPayment(bookingId) {
    const guestId = getCurrentUserId();
    const method = selectedMethod();
    const button = document.getElementById("payBtn");
    setLoading(button, true);
    try {
        const res = await fetch(`/bookings/${encodeURIComponent(bookingId)}/pay?guestId=${encodeURIComponent(guestId)}&paymentMethod=${encodeURIComponent(method)}`, { method: "PUT" });
        const data = await res.json().catch(() => ({}));
        if (!res.ok) throw new Error(data.message || "Thanh toán thất bại");
        showToast("Thanh toán thành công", "success");
        document.getElementById("payState").textContent = PAYMENT_LABELS.paid;
        setTimeout(() => { location.href = "/user.html?tab=history"; }, 800);
    } catch (e) {
        setLoading(button, false);
        const msg = document.getElementById("payMessage");
        msg.className = "booking-message alert alert-error";
        msg.textContent = e.message;
        showToast(e.message, "error");
    }
}

document.addEventListener("DOMContentLoaded", () => {
    if (!requireLogin()) return;
    const bookingId = new URLSearchParams(location.search).get("bookingId") || "";
    document.getElementById("pBookingId").textContent = bookingId || "--";
    document.getElementById("transferContent").textContent = "BOOKING " + bookingId;

    document.querySelectorAll("input[name=paymentMethod]").forEach(r => r.addEventListener("change", onMethodChange));
    onMethodChange();

    if (!bookingId) {
        setPayDisabled("Thiếu mã đặt phòng. Vui lòng mở trang thanh toán từ lịch sử đặt phòng.");
        document.getElementById("payHotelName").textContent = "--";
        return;
    }
    document.getElementById("payBtn").addEventListener("click", () => submitPayment(bookingId));
    loadPaymentBooking(bookingId);
});
