
let userHotels = [];
let userBookings = [];
let userHistoryPage = 1;
const USER_HISTORY_SIZE = 5;
const USER_TABS = ["profile", "favorites", "history", "reviews"];

const STATUS_BADGES = {
    confirmed: '<span class="badge badge-success">Đã xác nhận</span>',
    cancelled: '<span class="badge badge-danger">Đã hủy</span>',
    completed: '<span class="badge badge-info">Hoàn tất</span>'
};

const PAYMENT_TEXT = {
    paid: ["Đã thanh toán", "pay-paid"],
    refund_pending: ["Chờ hoàn tiền", "pay-refund"],
    refunded: ["Đã hoàn tiền", "pay-refund"],
    unpaid: ["Chưa thanh toán", "pay-unpaid"]
};

document.addEventListener("DOMContentLoaded", async () => {
    if (!requireLogin()) return;
    renderProfile(getCurrentUser());

    document.querySelectorAll("button.user-tab[data-tab]").forEach(btn =>
        btn.addEventListener("click", () => switchUserTab(btn.dataset.tab)));
    document.querySelector(".account-menu").addEventListener("keydown", onTabKeydown);
    document.getElementById("historyStatusFilter").addEventListener("change", () => onFilterChange());
    document.getElementById("historyPaymentFilter").addEventListener("change", () => onFilterChange());
    document.getElementById("historyChips").addEventListener("click", onChipClick);
    document.getElementById("refreshHistory").addEventListener("click", loadUserHistory);
    document.getElementById("favoriteList").addEventListener("click", onFavoriteListClick);

    const requestedTab = new URLSearchParams(window.location.search).get("tab");
    if (USER_TABS.includes(requestedTab)) switchUserTab(requestedTab);

    await Promise.all([loadFavorites(), loadUserHistory()]);
});

function renderProfile(user) {
    const name = user.name || user.email || user.userId || "Khách hàng";
    const role = user.role === "ADMIN" ? "Quản trị viên" : "Khách hàng";
    const initials = initialsOf(name);
    document.getElementById("profileName").textContent = name;
    document.getElementById("profileEmail").textContent = user.email || "";
    document.getElementById("profileAvatar").textContent = initials;
    document.getElementById("profileAvatarLg").textContent = initials;
    document.getElementById("infoNameBig").textContent = name;
    document.getElementById("infoRoleBadge").textContent = role;
    document.getElementById("memberBadge").textContent = role === "Khách hàng" ? "Thành viên Hotel Booking" : "Tài khoản quản trị";
    document.getElementById("infoName").value = name;
    document.getElementById("infoEmail").value = user.email || "--";
    document.getElementById("infoId").value = user.userId || "--";
    document.getElementById("infoRole").value = role;
}

function switchUserTab(tab) {
    document.querySelectorAll("button.user-tab[data-tab]").forEach(b => {
        const on = b.dataset.tab === tab;
        b.classList.toggle("active", on);
        b.setAttribute("aria-selected", on ? "true" : "false");
        b.tabIndex = on ? 0 : -1;
    });
    document.querySelectorAll(".user-tab-panel").forEach(p => p.classList.toggle("active", p.id === `tab-${tab}`));
    const url = new URL(window.location.href);
    url.searchParams.set("tab", tab);
    history.replaceState(null, "", url);
}

function onTabKeydown(e) {
    if (!["ArrowDown", "ArrowUp", "ArrowRight", "ArrowLeft", "Home", "End"].includes(e.key)) return;
    const tabs = [...document.querySelectorAll("button.user-tab[data-tab]")];
    const i = tabs.indexOf(document.activeElement);
    if (i < 0) return;
    e.preventDefault();
    let next = i;
    if (e.key === "ArrowDown" || e.key === "ArrowRight") next = (i + 1) % tabs.length;
    if (e.key === "ArrowUp" || e.key === "ArrowLeft") next = (i - 1 + tabs.length) % tabs.length;
    if (e.key === "Home") next = 0;
    if (e.key === "End") next = tabs.length - 1;
    tabs[next].focus();
    switchUserTab(tabs[next].dataset.tab);
}

function emptyState(icon, title, text, link) {
    return `<div class="empty-state"><span class="empty-icon"><i class="${icon}" aria-hidden="true"></i></span>
        <h3>${escHtml(title)}</h3><p>${escHtml(text)}</p>${link || ""}</div>`;
}

async function loadFavorites() {
    const box = document.getElementById("favoriteList");
    const ids = getFavorites();
    document.getElementById("favoriteCount").textContent = ids.length;
    if (!ids.length) {
        box.innerHTML = emptyState("fa-regular fa-heart", "Chưa có khách sạn yêu thích",
            "Nhấn biểu tượng trái tim ở thẻ khách sạn để lưu lại.",
            '<a class="btn btn-primary" href="/search.html">Khám phá khách sạn</a>');
        return;
    }
    renderSkeletonCards(box, Math.min(ids.length, 3));
    try {
        if (!userHotels.length) {
            const res = await fetch("/hotels/search");
            if (!res.ok) throw new Error("Không thể tải danh sách khách sạn");
            const hotels = await res.json();
            userHotels = Array.isArray(hotels) ? hotels : [];
        }
        const favorites = userHotels.filter(h => ids.includes(String(h.hotelId)));
        if (!favorites.length) {
            box.innerHTML = emptyState("fa-regular fa-heart", "Danh sách yêu thích đang trống",
                "Các khách sạn đã lưu có thể đã được thay đổi.", "");
            return;
        }
        const ratings = await loadRatings(favorites.map(h => h.hotelId));
        box.innerHTML = favorites.map(h => hotelCardHtml(h, { rating: ratings[h.hotelId] })).join("");
    } catch (e) {
        box.innerHTML = emptyState("fa-solid fa-triangle-exclamation", "Không tải được dữ liệu", e.message, "");
    }
}

function onFavoriteListClick(e) {
    if (!e.target.closest(".fav-btn")) return;
    // onFavoriteClick (ui.js) đã cập nhật localStorage; vẽ lại danh sách sau hiệu ứng
    setTimeout(loadFavorites, 280);
}

async function loadUserHistory() {
    const id = getCurrentUserId();
    const box = document.getElementById("userBookingList");
    if (!id) return;
    renderSkeletonRows(box, 4);
    try {
        const res = await fetch(`/bookings/guest/${encodeURIComponent(id)}`);
        if (!res.ok) throw new Error("Không thể tải lịch sử booking");
        const data = await res.json();
        userBookings = (Array.isArray(data) ? data : [])
            .map(normalizeUserBooking)
            .sort((a, b) => String(b.createdAt || b.checkIn || "").localeCompare(String(a.createdAt || a.checkIn || "")));
        userHistoryPage = 1;
        applyUserHistoryFilters();
        renderReviewHotels();
    } catch (e) {
        box.innerHTML = emptyState("fa-solid fa-triangle-exclamation", "Không tải được lịch sử", e.message, "");
        showToast(e.message, "error");
    }
}

function normalizeUserBooking(b) {
    const x = { ...b };
    if (!x.bookingId && x.SK) x.bookingId = String(x.SK).replace(/^BOOKING#/, "");
    x.status = x.status || "unknown";
    x.paymentStatus = x.paymentStatus || "unpaid";
    return x;
}

function onChipClick(e) {
    const chip = e.target.closest(".chip");
    if (!chip) return;
    document.getElementById("historyStatusFilter").value = chip.dataset.status;
    document.getElementById("historyPaymentFilter").value = chip.dataset.payment;
    onFilterChange();
}

function onFilterChange() {
    const status = document.getElementById("historyStatusFilter").value;
    const payment = document.getElementById("historyPaymentFilter").value;
    document.querySelectorAll("#historyChips .chip").forEach(c => {
        const on = c.dataset.status === status && c.dataset.payment === payment;
        c.classList.toggle("active", on);
        c.setAttribute("aria-pressed", on ? "true" : "false");
    });
    userHistoryPage = 1;
    applyUserHistoryFilters();
}

function applyUserHistoryFilters() {
    const status = document.getElementById("historyStatusFilter").value;
    const payment = document.getElementById("historyPaymentFilter").value;
    const list = userBookings
        .filter(b => !status || b.status === status)
        .filter(b => !payment || (payment === "paid" ? b.paymentStatus === "paid" : b.paymentStatus !== "paid"));
    document.getElementById("historyCount").textContent = userBookings.length;
    document.getElementById("chipAll").textContent = `(${userBookings.length})`;
    const total = Math.max(1, Math.ceil(list.length / USER_HISTORY_SIZE));
    userHistoryPage = Math.min(userHistoryPage, total);
    const items = list.slice((userHistoryPage - 1) * USER_HISTORY_SIZE, userHistoryPage * USER_HISTORY_SIZE);
    displayUserBookings(items, userBookings.length === 0);
    renderUserPagination(total);
}

function displayUserBookings(items, noBookingsAtAll) {
    const box = document.getElementById("userBookingList");
    if (!items.length) {
        box.innerHTML = noBookingsAtAll
            ? emptyState("fa-regular fa-calendar", "Chưa có đặt phòng", "Đặt phòng đầu tiên của bạn ngay hôm nay.",
                '<a class="btn btn-primary" href="/search.html">Tìm khách sạn</a>')
            : emptyState("fa-solid fa-filter", "Không có đặt phòng phù hợp", "Thử chọn bộ lọc khác.", "");
        return;
    }
    const rows = items.map(b => {
        const id = escHtml(b.bookingId || "--");
        const confirmed = b.status === "confirmed";
        const paid = b.paymentStatus === "paid";
        const [payText, payClass] = PAYMENT_TEXT[b.paymentStatus] || PAYMENT_TEXT.unpaid;
        const status = STATUS_BADGES[b.status] || '<span class="badge">Không xác định</span>';
        let actions = "";
        if (confirmed && !paid) {
            actions += `<a class="btn btn-primary btn-sm pay-button" href="/payment.html?bookingId=${encodeURIComponent(b.bookingId)}">Thanh toán</a>`;
        }
        if (confirmed) {
            actions += `<button type="button" class="btn btn-danger-outline btn-sm cancel-button" data-id="${id}">Hủy</button>`;
        }
        if (!actions) actions = '<span class="cell-sub" aria-label="Không có thao tác">--</span>';
        return `<tr>
            <td class="mono">${id}</td>
            <td><a class="hotel-link" href="/hotel.html?id=${encodeURIComponent(b.hotelId || "")}">${escHtml(b.hotelName || b.hotelId || "--")}</a><span class="cell-sub">${escHtml([b.roomType, b.roomId].filter(Boolean).join(", "))}</span></td>
            <td class="nowrap">${formatDateVN(b.checkIn)}<span class="cell-sub">đến ${formatDateVN(b.checkOut)}</span></td>
            <td class="num">${formatVnd(b.total)}</td>
            <td>${status}<span class="pay-text ${payClass} cell-sub">${payText}</span></td>
            <td><div class="row-actions">${actions}</div></td>
        </tr>`;
    }).join("");
    box.innerHTML = `<div class="table-wrap"><table class="data-table history-table">
        <caption class="sr-only">Lịch sử đặt phòng</caption>
        <thead><tr><th scope="col">Mã đặt phòng</th><th scope="col">Khách sạn</th><th scope="col">Nhận, trả</th><th scope="col" class="num">Tổng tiền</th><th scope="col">Trạng thái</th><th scope="col">Thao tác</th></tr></thead>
        <tbody>${rows}</tbody></table></div>`;
    box.querySelectorAll(".cancel-button").forEach(btn =>
        btn.addEventListener("click", () => cancelUserBooking(btn.dataset.id)));
}

function renderUserPagination(total) {
    const el = document.getElementById("userHistoryPagination");
    if (total <= 1) {
        el.innerHTML = "";
        return;
    }
    let h = `<button type="button" aria-label="Trang trước" ${userHistoryPage <= 1 ? "disabled" : ""} data-page="${userHistoryPage - 1}">‹</button>`;
    for (let i = 1; i <= total; i++) {
        h += `<button type="button" class="${i === userHistoryPage ? "active" : ""}" ${i === userHistoryPage ? 'aria-current="page"' : ""} data-page="${i}">${i}</button>`;
    }
    h += `<button type="button" aria-label="Trang sau" ${userHistoryPage >= total ? "disabled" : ""} data-page="${userHistoryPage + 1}">›</button>`;
    el.innerHTML = h;
    el.querySelectorAll("button[data-page]").forEach(b => b.addEventListener("click", () => {
        userHistoryPage = Number(b.dataset.page);
        applyUserHistoryFilters();
    }));
}

async function cancelUserBooking(bookingId) {
    const booking = userBookings.find(b => b.bookingId === bookingId) || {};
    const where = booking.hotelName ? ` tại ${escHtml(booking.hotelName)}` : "";
    const note = booking.paymentStatus === "paid"
        ? "Booking đã thanh toán sẽ chuyển sang trạng thái Chờ hoàn tiền."
        : "Thao tác hủy không thể hoàn tác.";
    const ok = await showConfirm(`Bạn có chắc chắn muốn hủy đặt phòng <strong>${escHtml(bookingId)}</strong>${where}?`, {
        title: "Xác nhận hủy đặt phòng?",
        okText: "Xác nhận hủy",
        cancelText: "Không, giữ lại",
        note,
        danger: true
    });
    if (!ok) return;
    try {
        const res = await fetch(`/bookings/${encodeURIComponent(bookingId)}/cancel?guestId=${encodeURIComponent(getCurrentUserId())}`, { method: "PUT" });
        const data = await res.json().catch(() => ({}));
        if (!res.ok) throw new Error(data.message || "Hủy booking thất bại");
        await loadUserHistory();
        const refund = data.paymentStatus === "refund_pending" || booking.paymentStatus === "paid";
        showResult({
            type: "success",
            title: "Đã hủy đặt phòng",
            message: `Đặt phòng ${bookingId} đã được hủy.`,
            note: refund ? "Trạng thái thanh toán chuyển sang Chờ hoàn tiền." : "",
            actions: [{ id: "close", text: "Đóng", primary: true }]
        });
    } catch (e) {
        showResult({ type: "error", title: "Không thể hủy", message: e.message });
    }
}

function renderReviewHotels() {
    const box = document.getElementById("reviewHotels");
    const seen = new Map();
    userBookings.forEach(b => {
        if (b.hotelId && !seen.has(b.hotelId)) seen.set(b.hotelId, b);
    });
    if (!seen.size) {
        box.innerHTML = emptyState("fa-regular fa-star", "Chưa có khách sạn để đánh giá",
            "Sau khi đặt phòng, bạn có thể viết đánh giá và gửi góp ý cho khách sạn.", "");
        return;
    }
    box.innerHTML = [...seen.values()].map(b => {
        const href = `/hotel.html?id=${encodeURIComponent(b.hotelId)}`;
        const img = escHtml(getHotelImage({ hotelId: b.hotelId }));
        return `<article class="review-hotel">
            <img src="${img}" alt="" width="96" height="72" loading="lazy" onerror="imgFallback(this)">
            <div><strong>${escHtml(b.hotelName || b.hotelId)}</strong><span class="cell-sub">Lần đặt gần nhất: nhận phòng ${formatDateVN(b.checkIn)}</span></div>
            <div class="row-actions">
                <a class="btn btn-soft btn-sm" href="${href}#reviews"><i class="fa-regular fa-star" aria-hidden="true"></i> Viết đánh giá</a>
                <a class="btn btn-outline btn-sm" href="${href}#feedback"><i class="fa-regular fa-comment" aria-hidden="true"></i> Gửi góp ý</a>
            </div>
        </article>`;
    }).join("");
}

function viewHotel(hotelId) {
    if (!hotelId) return;
    window.location.href = `/hotel.html?id=${encodeURIComponent(hotelId)}`;
}
