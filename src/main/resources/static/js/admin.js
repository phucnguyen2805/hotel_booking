let hotels = [];
let roomsById = new Map();
let editingHotelId = null;
let editingRoomId = null;
let lastRevenueData = null;
let lastAdminBookings = [];
let userNames = null;

let dashboardChartInstance = null;
let statusChartInstance = null;
let revenueChartInstance = null;
let bookingChartInstance = null;

const SECTION_TITLES = {
  dashboard: "Tổng quan",
  hotels: "Khách sạn",
  rooms: "Phòng",
  bookings: "Booking",
  revenue: "Doanh thu",
  users: "Người dùng",
  feedbacks: "Góp ý",
  audit: "Nhật ký",
  backup: "Sao lưu và phục hồi",
};

const BOOKING_STATUS = {
  confirmed: ["Đã xác nhận", "badge-success"],
  cancelled: ["Đã hủy", "badge-danger"],
  completed: ["Hoàn tất", "badge-info"],
};

const PAYMENT_STATUS = {
  paid: ["Đã thanh toán", "badge-success"],
  refund_pending: ["Chờ hoàn tiền", "badge-warning"],
  refunded: ["Đã hoàn tiền", "badge-info"],
  unpaid: ["Chưa thanh toán", "badge-neutral"],
};

const CHART_TEAL = "#0f766e";

document.addEventListener("DOMContentLoaded", async function () {
  if (!requireLogin()) return;

  const user = getCurrentUser();
  if (!user || user.role !== "ADMIN") {
    window.location.replace("/search.html?denied=admin");
    return;
  }

  const name = user.name || user.email || "Admin";
  document.getElementById("adminName").textContent = name;
  document.getElementById("adminAvatar").textContent = initialsOf(name);
  document.getElementById("revenueMonth").value = new Date().toISOString().slice(0, 7);

  document.getElementById("restoreFile").addEventListener("change", (e) => {
    const f = e.target.files && e.target.files[0];
    document.getElementById("restoreFileName").textContent = f ? f.name : "Chọn file JSON";
  });
  document.querySelectorAll(".modal").forEach((m) =>
    m.addEventListener("click", (e) => {
      if (e.target === m) closeDialog(m);
    }),
  );

  await loadHotels();
  await loadDashboardOverview();
  loadRecentBookings();
});

function getAdminId() {
  return getCurrentUserId();
}

function showSection(sectionId, button) {
  document.querySelectorAll(".admin-section").forEach((s) => s.classList.toggle("active", s.id === sectionId));
  document.querySelectorAll(".menu-item").forEach((item) => {
    item.classList.remove("active");
    item.removeAttribute("aria-current");
  });
  if (button) {
    button.classList.add("active");
    button.setAttribute("aria-current", "page");
  }
  document.getElementById("pageTitle").textContent = SECTION_TITLES[sectionId] || "Quản trị";
  toggleAdminSidebar(false);
  window.scrollTo({ top: 0 });

  const loaders = {
    dashboard: () => {
      loadDashboardOverview();
      loadRecentBookings();
    },
    hotels: loadHotels,
    rooms: async () => {
      await loadHotels();
      loadRooms();
    },
    revenue: loadRevenueHotels,
    bookings: loadAdminBookings,
    users: loadAdminUsers,
    feedbacks: loadAdminFeedbacks,
    audit: loadAuditLogs,
    backup: loadBackupList,
  };
  if (loaders[sectionId]) loaders[sectionId]();
}

function openSection(sectionId) {
  const button = document.querySelector(`.menu-item[onclick*="'${sectionId}'"]`);
  showSection(sectionId, button);
}

function toggleAdminSidebar(force) {
  const sidebar = document.querySelector(".sidebar");
  const overlay = document.getElementById("sidebarOverlay");
  if (!sidebar) return;
  const open = typeof force === "boolean" ? force : !sidebar.classList.contains("open");
  sidebar.classList.toggle("open", open);
  if (overlay) overlay.classList.toggle("show", open);
  const toggle = document.querySelector(".admin-menu-toggle");
  if (toggle) toggle.setAttribute("aria-expanded", String(open));
  if (!open && toggle && sidebar.contains(document.activeElement)) toggle.focus();
}

/* Esc đóng sidebar dạng ngăn kéo (màn hình hẹp); bỏ qua khi đang mở hộp thoại. */
document.addEventListener("keydown", (e) => {
  if (e.key !== "Escape" || document.querySelector(".ui-modal, .modal.show, dialog[open]")) return;
  const sidebar = document.querySelector(".sidebar");
  if (sidebar && sidebar.classList.contains("open")) toggleAdminSidebar(false);
});

function showMessage(elementId, message, success) {
  const element = document.getElementById(elementId);
  if (!element) return;
  element.textContent = message.trim();
  element.className = "message " + (success ? "success" : "error");
  clearTimeout(element._timer);
  element._timer = setTimeout(() => {
    element.className = "message";
    element.textContent = "";
  }, 5000);
}

function formatMoney(value) {
  return Number(value || 0).toLocaleString("vi-VN") + " đ";
}

function escapeAttr(value) {
  return String(value ?? "").replaceAll("\\", "\\\\").replaceAll("'", "\\'").replaceAll('"', "&quot;");
}

function badge(map, key) {
  const [text, cls] = map[key] || [key || "Không rõ", "badge-neutral"];
  return `<span class="badge ${cls}">${escHtml(text)}</span>`;
}

function emptyRow(cols, text, error = false) {
  return `<tr><td colspan="${cols}" class="table-empty${error ? " error" : ""}">${escHtml(text)}</td></tr>`;
}

function formatDateTime(value) {
  if (!value) return "--";
  const d = new Date(value);
  return isNaN(d) ? String(value) : d.toLocaleString("vi-VN", { hour12: false });
}

function hotelName(id) {
  const h = hotels.find((x) => (x.hotelId || x.id) === id);
  return h ? h.name : id;
}

function iconButton(icon, label, onclick, danger = false, disabled = false) {
  return `<button type="button" class="icon-action${danger ? " danger" : ""}" title="${escHtml(label)}" aria-label="${escHtml(label)}" onclick="${onclick}" ${disabled ? "disabled" : ""}><i class="${icon}" aria-hidden="true"></i></button>`;
}

const PAGE_SIZE = 10;
const tablePages = {};

// Với ô select chỉ lấy lựa chọn đang chọn, không lấy văn bản của mọi option.
function rowSearchText(row) {
  return [...row.cells]
    .map((td) => {
      const select = td.querySelector("select");
      return select ? select.selectedOptions[0]?.text || "" : td.textContent;
    })
    .join(" ")
    .toLowerCase();
}

// keepPage = true khi tải lại dữ liệu để giữ trang đang xem.
function filterTable(inputId, tbodyId, keepPage = false) {
  const q = (document.getElementById(inputId)?.value || "").trim().toLowerCase();
  const tbody = document.getElementById(tbodyId);
  if (!tbody) return;
  const rows = [...tbody.rows].filter((r) => !r.querySelector(".table-empty"));
  const matched = rows.filter((r) => !q || rowSearchText(r).includes(q));
  const pages = Math.max(1, Math.ceil(matched.length / PAGE_SIZE));
  const page = Math.min(Math.max(1, keepPage ? tablePages[tbodyId] || 1 : 1), pages);
  tablePages[tbodyId] = page;
  rows.forEach((r) => (r.style.display = "none"));
  matched.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE).forEach((r) => (r.style.display = ""));
  renderTablePager(inputId, tbodyId, page, pages, matched.length, rows.length);
}

function goTablePage(inputId, tbodyId, page) {
  tablePages[tbodyId] = page;
  filterTable(inputId, tbodyId, true);
  document.getElementById(tbodyId)?.closest(".card")?.scrollIntoView({ block: "start", behavior: "smooth" });
}

function renderTablePager(inputId, tbodyId, page, pages, matched, total) {
  const tbody = document.getElementById(tbodyId);
  let pager = document.getElementById(tbodyId + "Pager");
  if (!pager) {
    pager = document.createElement("nav");
    pager.id = tbodyId + "Pager";
    pager.className = "pagination table-pager";
    pager.setAttribute("aria-label", "Phân trang");
    tbody.closest(".table-wrap").insertAdjacentElement("afterend", pager);
  }
  if (!total) {
    pager.innerHTML = "";
    return;
  }
  const from = matched ? (page - 1) * PAGE_SIZE + 1 : 0;
  const to = Math.min(page * PAGE_SIZE, matched);
  const info = `<span class="pager-info">Hiển thị ${from}–${to} trong ${matched}${matched !== total ? ` (lọc từ ${total})` : ""}</span>`;
  if (pages <= 1) {
    pager.innerHTML = info;
    return;
  }
  const wanted = new Set([1, pages, page - 1, page, page + 1].filter((n) => n >= 1 && n <= pages));
  const list = [...wanted].sort((a, b) => a - b);
  const btn = (n, label, aria, disabled = false) =>
    `<button type="button" ${aria ? `aria-label="${aria}"` : ""} ${disabled ? "disabled" : ""} ${n === page && !aria ? 'class="active" aria-current="page"' : ""} onclick="goTablePage('${inputId}','${tbodyId}',${n})">${label}</button>`;
  let html = info + btn(page - 1, "‹", "Trang trước", page <= 1);
  list.forEach((n, i) => {
    if (i && n - list[i - 1] > 1) html += `<span class="pager-gap" aria-hidden="true">…</span>`;
    html += btn(n, n);
  });
  pager.innerHTML = html + btn(page + 1, "›", "Trang sau", page >= pages);
}

function filterHotels(keepPage = false) {
  filterTable("hotelSearch", "hotelTable", keepPage);
}

function filterRooms(keepPage = false) {
  filterTable("roomSearch", "roomTable", keepPage);
}

function filterBookings(keepPage = false) {
  filterTable("bookingSearch", "bookingTable", keepPage);
}

function filterUsers(keepPage = false) {
  filterTable("userSearch", "userTable", keepPage);
}

async function getUserNames() {
  if (userNames) return userNames;
  try {
    const res = await fetch(`/admin/users?userId=${encodeURIComponent(getAdminId())}`);
    const list = res.ok ? await res.json() : [];
    userNames = new Map((Array.isArray(list) ? list : []).map((u) => [u.userId, u.name || u.email || u.userId]));
  } catch (e) {
    userNames = new Map();
  }
  return userNames;
}

async function loadDashboardOverview() {
  try {
    const res = await fetch(`/admin/dashboard?userId=${encodeURIComponent(getAdminId())}`);
    if (!res.ok) throw new Error("Không tải được dashboard");
    const data = await res.json();

    document.getElementById("hotelCount").textContent = Number(data.hotels ?? 0).toLocaleString("vi-VN");
    document.getElementById("roomCount").textContent = Number(data.rooms ?? 0).toLocaleString("vi-VN");
    document.getElementById("bookingCount").textContent = data.monthBookings ?? 0;
    document.getElementById("revenueCount").textContent = Number(data.monthRevenue || 0).toLocaleString("vi-VN") + " đ";
    if (data.monthPaidRevenue != null) {
      document.getElementById("paidRevenueNote").textContent = "Đã thu: " + formatMoney(data.monthPaidRevenue);
    }
    if (data.month) {
      const [y, m] = String(data.month).split("-");
      document.getElementById("dashMonth").textContent = `Tháng ${m}/${y}`;
    }

    const noti = document.getElementById("adminNotifications");
    noti.innerHTML = (Array.isArray(data.notifications) ? data.notifications : [])
      .map((n) => {
        const warn = n.type === "warn";
        return `<div class="alert ${warn ? "alert-warning" : "alert-info"}"><i class="fa-solid ${warn ? "fa-triangle-exclamation" : "fa-bell"}" aria-hidden="true"></i><span>${escHtml(n.text)}</span></div>`;
      })
      .join("");

    renderDashboardChart(Array.isArray(data.monthlyRevenue) ? data.monthlyRevenue : []);
    renderStatusChart(Number(data.bookings || 0), Number(data.paid || 0), Number(data.cancelled || 0));
  } catch (e) {
    console.error(e);
    showToast(e.message, "error");
  }
}

function renderDashboardChart(monthly) {
  const canvas = document.getElementById("dashboardChart");
  if (!canvas || typeof Chart === "undefined") return;
  if (dashboardChartInstance) dashboardChartInstance.destroy();
  const ctx = canvas.getContext("2d");
  const gradient = ctx.createLinearGradient(0, 0, 0, 280);
  gradient.addColorStop(0, "#14a597");
  gradient.addColorStop(1, "#7fd3c4");
  dashboardChartInstance = new Chart(canvas, {
    type: "bar",
    data: {
      labels: monthly.map((m) => {
        const [y, mo] = String(m.month).split("-");
        return `Tháng ${Number(mo)}/${y}`;
      }),
      datasets: [{ label: "Doanh thu", data: monthly.map((m) => Number(m.revenue || 0)), backgroundColor: gradient, borderRadius: 10, maxBarThickness: 70 }],
    },
    options: {
      responsive: true,
      maintainAspectRatio: false,
      plugins: {
        legend: { display: false },
        tooltip: { callbacks: { label: (c) => " " + formatMoney(c.parsed.y) } },
      },
      scales: {
        x: { grid: { display: false }, ticks: { color: "#5b6b78" } },
        y: { beginAtZero: true, grid: { color: "#edf1f0" }, ticks: { color: "#5b6b78", callback: (v) => (v >= 1e6 ? v / 1e6 + " tr" : v) } },
      },
    },
  });
}

// /admin/dashboard: "bookings" chỉ đếm booking chưa hủy, "cancelled" đếm riêng booking đã hủy.
function renderStatusChart(active, paid, cancelled) {
  const canvas = document.getElementById("statusChart");
  const legend = document.getElementById("statusLegend");
  const total = active + cancelled;
  const open = Math.max(0, active - paid);
  const parts = [
    ["Đã thanh toán", paid, CHART_TEAL],
    ["Chưa thanh toán", open, "#9adbd0"],
    ["Đã hủy", cancelled, "#f3b4b4"],
  ];
  const pct = (n) => (total ? Math.round((n / total) * 100) : 0);
  document.getElementById("paidRate").textContent = total ? pct(paid) + "%" : "--";
  legend.innerHTML = parts
    .map(([label, n, color]) => `<li><span class="dot" style="background:${color}"></span>${label}<strong>${n.toLocaleString("vi-VN")} (${pct(n)}%)</strong></li>`)
    .join("") + `<li class="legend-total">Tổng booking<strong>${total.toLocaleString("vi-VN")}</strong></li>`;
  if (!canvas || typeof Chart === "undefined") return;
  if (statusChartInstance) statusChartInstance.destroy();
  statusChartInstance = new Chart(canvas, {
    type: "doughnut",
    data: { labels: parts.map((p) => p[0]), datasets: [{ data: parts.map((p) => p[1]), backgroundColor: parts.map((p) => p[2]), borderWidth: 0 }] },
    options: { cutout: "72%", responsive: true, maintainAspectRatio: false, plugins: { legend: { display: false } } },
  });
}

async function loadRecentBookings() {
  const tbody = document.getElementById("recentBookings");
  try {
    const [res, names] = await Promise.all([fetch("/bookings"), getUserNames()]);
    if (!res.ok) throw new Error("Không tải được booking gần đây");
    const list = normalizeBookings(await res.json()).slice(0, 5);
    if (!list.length) {
      tbody.innerHTML = emptyRow(6, "Chưa có booking nào");
      return;
    }
    tbody.innerHTML = list
      .map(
        (b) => `<tr>
          <td class="mono">${escHtml(b.bookingId)}</td>
          <td>${escHtml(names.get(b.guestId) || b.guestId || "--")}</td>
          <td>${escHtml(b.hotelName || hotelName(b.hotelId) || "--")}</td>
          <td>${formatDateVN(b.checkIn)}</td>
          <td class="num">${formatMoney(b.total)}</td>
          <td>${badge(BOOKING_STATUS, b.status)}</td>
        </tr>`,
      )
      .join("");
  } catch (e) {
    tbody.innerHTML = emptyRow(6, e.message, true);
  }
}

async function runSeedData() {
  const ok = await showConfirm("Nạp dữ liệu khách sạn và phòng mẫu vào hệ thống?", {
    title: "Nạp dữ liệu mẫu",
    okText: "Nạp dữ liệu",
    danger: false,
  });
  if (!ok) return;
  try {
    const res = await fetch(`/admin/seed?userId=${encodeURIComponent(getAdminId())}`, { method: "POST" });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.message || "Nạp dữ liệu thất bại");
    showToast(data.message || "Nạp dữ liệu thành công", "success");
    loadDashboardOverview();
  } catch (e) {
    showToast(e.message, "error");
  }
}

async function loadHotels() {
  try {
    const response = await fetch("/hotels");
    if (!response.ok) throw new Error("Không thể tải danh sách khách sạn");
    hotels = await response.json();
    renderHotels();
    populateHotelSelects();
  } catch (error) {
    console.error(error);
    showMessage("hotelMessage", error.message, false);
  }
}

function renderHotels() {
  const table = document.getElementById("hotelTable");
  document.getElementById("hotelTotal").textContent = `${hotels.length} khách sạn`;
  if (!hotels.length) {
    table.innerHTML = emptyRow(6, "Chưa có khách sạn");
    return;
  }
  table.innerHTML = hotels
    .map((hotel) => {
      const id = hotel.hotelId || hotel.id || "";
      const stars = Math.min(5, Math.max(0, Number(hotel.stars) || 0));
      const own = hasOwnImage(hotel);
      return `<tr>
        <td class="mono">${escHtml(id)}</td>
        <td><strong class="cell-title">${escHtml(hotel.name || "")}</strong><span class="cell-sub">${escHtml(hotel.address || "")}</span></td>
        <td>${escHtml(hotel.city || "")}</td>
        <td><span class="stars" role="img" aria-label="${stars} sao">${"★".repeat(stars)}<span class="off">${"★".repeat(5 - stars)}</span></span></td>
        <td>${own ? '<span class="badge badge-success">Ảnh riêng</span>' : '<span class="badge badge-neutral">Ảnh minh họa</span>'}</td>
        <td><div class="row-actions">
          ${iconButton("fa-solid fa-pen", "Sửa " + (hotel.name || id), `editHotel('${escapeAttr(id)}')`)}
          ${iconButton("fa-regular fa-trash-can", "Xóa " + (hotel.name || id), `deleteHotel('${escapeAttr(id)}')`, true)}
        </div></td>
      </tr>`;
    })
    .join("");
  filterHotels(true);
}

function openHotelModal(hotel = null) {
  const cities = [...new Set(hotels.map((h) => h.city).filter(Boolean))].sort((a, b) => a.localeCompare(b, "vi"));
  document.getElementById("adminCityList").innerHTML = cities.map((c) => `<option value="${escHtml(c)}">`).join("");

  if (hotel) {
    editingHotelId = hotel.hotelId || hotel.id;
    document.getElementById("hotelModalTitle").textContent = "Sửa khách sạn";
    document.getElementById("hotelId").value = editingHotelId;
    document.getElementById("hotelId").disabled = true;
    document.getElementById("hotelName").value = hotel.name || "";
    document.getElementById("hotelCity").value = hotel.city || "";
    document.getElementById("hotelAddress").value = hotel.address || "";
    document.getElementById("hotelStars").value = String(Number(hotel.stars) || 5);
    document.getElementById("hotelImageUrl").value = hotel.imageUrl || "";
    document.getElementById("hotelImageFile").value = "";
    setImagePreview("hotelImageUrl", hotel.imageUrl || "");
  } else {
    editingHotelId = null;
    document.getElementById("hotelModalTitle").textContent = "Thêm khách sạn";
    document.getElementById("hotelId").disabled = false;
    clearHotelForm();
  }
  openDialog(document.getElementById("hotelModal"));
}

function closeHotelModal() {
  closeDialog(document.getElementById("hotelModal"));
}

function clearHotelForm() {
  ["hotelId", "hotelName", "hotelCity", "hotelAddress", "hotelImageUrl", "hotelImageFile"].forEach((id) => {
    document.getElementById(id).value = "";
  });
  document.getElementById("hotelStars").value = "5";
  setImagePreview("hotelImageUrl", "");
}

function editHotel(hotelId) {
  const hotel = hotels.find((h) => (h.hotelId || h.id) === hotelId);
  if (!hotel) {
    showToast("Không tìm thấy khách sạn", "error");
    return;
  }
  openHotelModal(hotel);
}

async function saveHotel() {
  const hotelId = document.getElementById("hotelId").value.trim();
  const name = document.getElementById("hotelName").value.trim();
  const city = document.getElementById("hotelCity").value.trim();
  const address = document.getElementById("hotelAddress").value.trim();
  const stars = Number(document.getElementById("hotelStars").value);

  if (!hotelId || !name || !city || !address) {
    showToast("Vui lòng nhập đầy đủ thông tin.", "error");
    return;
  }

  const userId = getAdminId();
  const body = { hotelId, name, city, address, stars, imageUrl: document.getElementById("hotelImageUrl").value.trim() };
  const url = editingHotelId
    ? `/admin/hotels/${encodeURIComponent(editingHotelId)}?userId=${encodeURIComponent(userId)}`
    : `/admin/hotels?userId=${encodeURIComponent(userId)}`;

  try {
    const response = await fetch(url, {
      method: editingHotelId ? "PUT" : "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Không thể lưu khách sạn");
    closeHotelModal();
    showMessage("hotelMessage", editingHotelId ? "Cập nhật khách sạn thành công" : "Thêm khách sạn thành công", true);
    showToast(editingHotelId ? "Đã cập nhật khách sạn" : "Đã thêm khách sạn", "success");
    editingHotelId = null;
    await loadHotels();
  } catch (error) {
    console.error(error);
    showToast(error.message, "error");
  }
}

async function deleteHotel(hotelId) {
  const ok = await showConfirm(`Bạn có chắc muốn xóa khách sạn <strong>${escHtml(hotelName(hotelId))}</strong> (${escHtml(hotelId)})?`, {
    title: "Xóa khách sạn?",
    okText: "Xóa khách sạn",
    cancelText: "Giữ lại",
    note: "Thao tác xóa không thể hoàn tác.",
    danger: true,
  });
  if (!ok) return;
  try {
    const response = await fetch(`/admin/hotels/${encodeURIComponent(hotelId)}?userId=${encodeURIComponent(getAdminId())}`, { method: "DELETE" });
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Xóa khách sạn thất bại");
    showMessage("hotelMessage", "Xóa khách sạn thành công", true);
    await loadHotels();
  } catch (error) {
    showToast(error.message, "error");
  }
}

function populateHotelSelects() {
  const options = hotels
    .map((hotel) => {
      const id = hotel.hotelId || hotel.id;
      return `<option value="${escHtml(id)}">${escHtml(id)} - ${escHtml(hotel.name || id)}</option>`;
    })
    .join("");
  const roomFilter = document.getElementById("roomHotelFilter");
  const current = roomFilter.value;
  roomFilter.innerHTML = `<option value="">Tất cả khách sạn</option>` + options;
  roomFilter.value = current;
  document.getElementById("roomHotelId").innerHTML = options;
  const revenueHotel = document.getElementById("revenueHotel");
  const currentRevenue = revenueHotel.value;
  revenueHotel.innerHTML = options;
  if (currentRevenue) revenueHotel.value = currentRevenue;
}

function openRoomModal(room = null) {
  if (room) {
    editingRoomId = room.roomId;
    document.getElementById("roomModalTitle").textContent = "Sửa phòng";
    document.getElementById("roomHotelId").value = room.hotelId;
    document.getElementById("roomHotelId").disabled = true;
    document.getElementById("roomId").value = room.roomId;
    document.getElementById("roomId").disabled = true;
    document.getElementById("roomType").value = room.type || "";
    document.getElementById("roomPrice").value = room.price || "";
    document.getElementById("roomMaxGuest").value = room.maxGuest || 2;
    document.getElementById("roomImageUrl").value = room.imageUrl || "";
    document.getElementById("roomImageFile").value = "";
    setImagePreview("roomImageUrl", room.imageUrl || "");
  } else {
    editingRoomId = null;
    document.getElementById("roomModalTitle").textContent = "Thêm phòng";
    document.getElementById("roomHotelId").disabled = false;
    document.getElementById("roomId").disabled = false;
    const filter = document.getElementById("roomHotelFilter").value;
    document.getElementById("roomHotelId").value = filter || (hotels.length ? hotels[0].hotelId || hotels[0].id : "");
    clearRoomForm();
  }
  openDialog(document.getElementById("roomModal"));
}

function closeRoomModal() {
  closeDialog(document.getElementById("roomModal"));
}

function clearRoomForm() {
  ["roomId", "roomType", "roomPrice", "roomImageUrl", "roomImageFile"].forEach((id) => {
    document.getElementById(id).value = "";
  });
  document.getElementById("roomMaxGuest").value = 2;
  setImagePreview("roomImageUrl", "");
}

async function getRoomsByHotel(hotelId) {
  const response = await fetch(`/hotels/${encodeURIComponent(hotelId)}/rooms`);
  if (!response.ok) throw new Error("Không thể lấy phòng");
  return await response.json();
}

async function loadRooms() {
  const hotelId = document.getElementById("roomHotelFilter").value;
  const table = document.getElementById("roomTable");
  table.innerHTML = emptyRow(6, "Đang tải...");
  try {
    const ids = hotelId ? [hotelId] : hotels.map((h) => h.hotelId || h.id);
    const lists = await Promise.all(ids.map(getRoomsByHotel));
    renderRooms(lists.flat());
  } catch (error) {
    console.error(error);
    table.innerHTML = emptyRow(6, "Không thể tải danh sách phòng", true);
  }
}

function renderRooms(rooms) {
  const table = document.getElementById("roomTable");
  roomsById = new Map(rooms.map((r) => [`${r.hotelId}|${r.roomId}`, r]));
  if (!rooms.length) {
    table.innerHTML = emptyRow(6, "Chưa có phòng");
    return;
  }
  table.innerHTML = rooms
    .map((room) => {
      const key = `${escapeAttr(room.hotelId)}','${escapeAttr(room.roomId)}`;
      return `<tr>
        <td class="mono">${escHtml(room.roomId)}</td>
        <td><strong class="cell-title">${escHtml(hotelName(room.hotelId))}</strong><span class="cell-sub">${escHtml(room.hotelId)}</span></td>
        <td>${escHtml(room.type || "")}</td>
        <td class="num">${formatMoney(room.price)}</td>
        <td>${escHtml(room.maxGuest || "")} khách</td>
        <td><div class="row-actions">
          ${iconButton("fa-solid fa-pen", "Sửa phòng " + room.roomId, `editRoom('${key}')`)}
          ${iconButton("fa-regular fa-trash-can", "Xóa phòng " + room.roomId, `deleteRoom('${key}')`, true)}
        </div></td>
      </tr>`;
    })
    .join("");
  filterRooms(true);
}

function editRoom(hotelId, roomId) {
  const room = roomsById.get(`${hotelId}|${roomId}`);
  if (room) openRoomModal(room);
}

async function saveRoom() {
  const hotelId = document.getElementById("roomHotelId").value;
  const roomId = document.getElementById("roomId").value.trim();
  const type = document.getElementById("roomType").value.trim();
  const price = Number(document.getElementById("roomPrice").value);
  const maxGuest = Number(document.getElementById("roomMaxGuest").value);

  if (!hotelId || !roomId || !type || !price || !maxGuest) {
    showToast("Vui lòng nhập đầy đủ thông tin.", "error");
    return;
  }

  const body = { roomId, type, price, maxGuest, imageUrl: document.getElementById("roomImageUrl").value.trim() };
  const admin = encodeURIComponent(getAdminId());
  const url = editingRoomId
    ? `/admin/hotels/${encodeURIComponent(hotelId)}/rooms/${encodeURIComponent(editingRoomId)}?userId=${admin}`
    : `/admin/hotels/${encodeURIComponent(hotelId)}/rooms?userId=${admin}`;

  try {
    const response = await fetch(url, {
      method: editingRoomId ? "PUT" : "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Không thể lưu phòng");
    closeRoomModal();
    showMessage("roomMessage", editingRoomId ? "Cập nhật phòng thành công" : "Thêm phòng thành công", true);
    showToast(editingRoomId ? "Đã cập nhật phòng" : "Đã thêm phòng", "success");
    editingRoomId = null;
    await loadRooms();
  } catch (error) {
    showToast(error.message, "error");
  }
}

async function deleteRoom(hotelId, roomId) {
  const ok = await showConfirm(`Bạn có chắc muốn xóa phòng <strong>${escHtml(roomId)}</strong> của ${escHtml(hotelName(hotelId))}?`, {
    title: "Xóa phòng?",
    okText: "Xóa phòng",
    cancelText: "Giữ lại",
    note: "Thao tác xóa không thể hoàn tác.",
    danger: true,
  });
  if (!ok) return;
  try {
    const response = await fetch(
      `/admin/hotels/${encodeURIComponent(hotelId)}/rooms/${encodeURIComponent(roomId)}?userId=${encodeURIComponent(getAdminId())}`,
      { method: "DELETE" },
    );
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Xóa phòng thất bại");
    showMessage("roomMessage", "Xóa phòng thành công", true);
    await loadRooms();
  } catch (error) {
    showToast(error.message, "error");
  }
}

function setImagePreview(urlInputId, url) {
  const preview = document.getElementById(urlInputId + "Preview");
  if (!preview) return;
  if (url) {
    preview.src = url;
    preview.style.display = "block";
  } else {
    preview.removeAttribute("src");
    preview.style.display = "none";
  }
}

async function uploadImage(fileInputId, urlInputId, type) {
  const input = document.getElementById(fileInputId);
  const file = input && input.files ? input.files[0] : null;
  if (!file) {
    showToast("Chọn file ảnh trước", "error");
    return;
  }
  const form = new FormData();
  form.append("file", file);
  form.append("type", type || "hotel");
  try {
    showToast("Đang tải ảnh lên...", "info");
    const res = await fetch("/admin/upload-image", { method: "POST", body: form });
    if (!res.ok) {
      // Backend trả JSON lỗi chuẩn của Spring; chỉ lấy trường message để hiển thị.
      const err = await res.json().catch(() => ({}));
      throw new Error(err.message || `Máy chủ trả mã ${res.status}`);
    }
    const data = await res.json();
    const url = data.imageUrl || "";
    document.getElementById(urlInputId).value = url;
    setImagePreview(urlInputId, url);
    showToast("Tải ảnh lên thành công", "success");
  } catch (e) {
    console.error(e);
    showToast("Tải ảnh thất bại: " + e.message, "error");
  }
}

function loadRevenueHotels() {
  populateHotelSelects();
}

async function loadRevenue() {
  const hotelId = document.getElementById("revenueHotel").value;
  const month = document.getElementById("revenueMonth").value;
  if (!hotelId || !month) {
    showToast("Vui lòng chọn khách sạn và tháng.", "warning");
    return;
  }
  try {
    const response = await fetch(
      `/admin/revenue?userId=${encodeURIComponent(getAdminId())}&hotelId=${encodeURIComponent(hotelId)}&month=${encodeURIComponent(month)}`,
    );
    if (!response.ok) throw new Error("Không thể tải doanh thu");
    const data = await response.json();
    const kpi = (label, value, icon) =>
      `<article class="stat-card"><div class="stat-top"><div class="stat-label">${label}</div><span class="stat-icon" aria-hidden="true"><i class="${icon}"></i></span></div><div class="stat-value">${value}</div></article>`;
    document.getElementById("revenueResult").innerHTML = `<div class="stat-grid">
        ${kpi("Tổng doanh thu", formatMoney(data.totalRevenue), "fa-solid fa-coins")}
        ${kpi("Tổng booking", data.totalBookings || 0, "fa-regular fa-calendar-check")}
        ${kpi("Đã thanh toán", data.paidBookings || 0, "fa-solid fa-circle-check")}
        ${kpi("Đã hủy", data.cancelledBookings || 0, "fa-solid fa-ban")}
      </div>`;
    lastRevenueData = data;
    renderRevenueCharts(data);
    showMessage("revenueMessage", `Đã tải doanh thu ${hotelName(hotelId)}, tháng ${month.split("-").reverse().join("/")}`, true);
  } catch (error) {
    console.error(error);
    showToast(error.message, "error");
  }
}

function renderRevenueCharts(data) {
  const daily = Array.isArray(data.daily) ? data.daily : [];
  const labels = daily.map((d) => {
    const parts = String(d.date).split("-");
    return parts.length === 3 ? `${parts[2]}/${parts[1]}` : d.date;
  });
  document.getElementById("revenueCharts").hidden = false;
  if (typeof Chart === "undefined") {
    showToast("Không tải được thư viện biểu đồ", "error");
    return;
  }
  if (revenueChartInstance) revenueChartInstance.destroy();
  if (bookingChartInstance) bookingChartInstance.destroy();
  const baseScales = (money) => ({
    x: { grid: { display: false }, ticks: { color: "#5b6b78" } },
    y: {
      beginAtZero: true,
      grid: { color: "#edf1f0" },
      ticks: money ? { color: "#5b6b78", callback: (v) => Number(v).toLocaleString("vi-VN") } : { color: "#5b6b78", stepSize: 1 },
    },
  });
  revenueChartInstance = new Chart(document.getElementById("revenueChart"), {
    type: "line",
    data: {
      labels,
      datasets: [{ label: "Doanh thu (đ)", data: daily.map((d) => Number(d.revenue || 0)), borderColor: CHART_TEAL, backgroundColor: "rgba(15,118,110,0.12)", fill: true, tension: 0.35, pointRadius: 3, pointBackgroundColor: CHART_TEAL }],
    },
    options: { responsive: true, maintainAspectRatio: false, plugins: { legend: { display: false } }, scales: baseScales(true) },
  });
  bookingChartInstance = new Chart(document.getElementById("bookingChart"), {
    type: "bar",
    data: { labels, datasets: [{ label: "Số booking", data: daily.map((d) => Number(d.bookings || 0)), backgroundColor: "rgba(13,148,136,0.78)", borderRadius: 6 }] },
    options: { responsive: true, maintainAspectRatio: false, plugins: { legend: { display: false } }, scales: baseScales(false) },
  });
}

function exportRevenueCsv() {
  if (!lastRevenueData || !Array.isArray(lastRevenueData.daily)) {
    showToast("Hãy xem doanh thu trước khi xuất CSV", "warning");
    return;
  }
  const rows = lastRevenueData.daily.map((d) => ({ date: d.date, revenue: d.revenue, bookings: d.bookings }));
  exportToCsv(`revenue-${lastRevenueData.month || "export"}.csv`, rows);
}

function normalizeBookings(list) {
  return (Array.isArray(list) ? list : [])
    .map((b) => {
      const row = { ...b };
      if (!row.bookingId && row.SK) row.bookingId = String(row.SK).replace(/^BOOKING#/, "");
      if (!row.guestId && row.PK) row.guestId = String(row.PK).replace(/^GUEST#/, "");
      return row;
    })
    .sort((a, b) => String(b.createdAt || b.checkIn || "").localeCompare(String(a.createdAt || a.checkIn || "")));
}

async function loadAdminBookings() {
  const tbody = document.getElementById("bookingTable");
  const stats = document.getElementById("bookingStats");
  tbody.innerHTML = emptyRow(8, "Đang tải danh sách booking...");
  try {
    const [response, names] = await Promise.all([fetch("/bookings"), getUserNames()]);
    if (!response.ok) throw new Error("Không thể tải danh sách booking");
    const bookings = normalizeBookings(await response.json());
    lastAdminBookings = bookings;

    const count = (fn) => bookings.filter(fn).length;
    const stat = (label, value, icon) => `<div class="mini-stat"><span class="mini-icon" aria-hidden="true"><i class="${icon}"></i></span><span>${label}</span><strong>${value}</strong></div>`;
    stats.innerHTML =
      stat("Tổng booking", bookings.length, "fa-solid fa-list") +
      stat("Đã xác nhận", count((b) => b.status === "confirmed"), "fa-solid fa-circle-check") +
      stat("Đã hủy", count((b) => b.status === "cancelled"), "fa-solid fa-ban") +
      stat("Đã thanh toán", count((b) => b.paymentStatus === "paid"), "fa-solid fa-coins");

    if (!bookings.length) {
      tbody.innerHTML = emptyRow(8, "Chưa có booking nào");
      return;
    }

    tbody.innerHTML = bookings
      .map((b) => {
        const status = b.status || "unknown";
        const guest = names.get(b.guestId) || "";
        const option = (v, t) => `<option value="${v}" ${status === v ? "selected" : ""}>${t}</option>`;
        return `<tr>
          <td class="mono">${escHtml(b.bookingId)}</td>
          <td><strong class="cell-title">${escHtml(guest || b.guestId || "--")}</strong><span class="cell-sub">${escHtml(b.guestId || "")}</span></td>
          <td><strong class="cell-title">${escHtml(b.hotelName || hotelName(b.hotelId) || "--")}</strong><span class="cell-sub">${escHtml([b.roomType, b.roomId].filter(Boolean).join(", "))}</span></td>
          <td class="nowrap">${formatDateVN(b.checkIn)}<span class="cell-sub">đến ${formatDateVN(b.checkOut)}</span></td>
          <td class="num">${formatMoney(b.total)}</td>
          <td>
            <label class="sr-only" for="st-${escHtml(b.bookingId)}">Trạng thái ${escHtml(b.bookingId)}</label>
            <select id="st-${escHtml(b.bookingId)}" class="status-select st-${escHtml(status)}" data-guest="${escHtml(b.guestId || "")}" data-id="${escHtml(b.bookingId)}" onchange="adminChangeBookingStatus(this)">
              ${option("confirmed", "Đã xác nhận")}${option("cancelled", "Đã hủy")}${option("completed", "Hoàn tất")}
            </select>
          </td>
          <td>${badge(PAYMENT_STATUS, b.paymentStatus || "unpaid")}</td>
          <td><div class="row-actions">${iconButton("fa-solid fa-ban", "Hủy booking " + b.bookingId, `adminCancelBooking('${escapeAttr(b.guestId || "")}','${escapeAttr(b.bookingId)}')`, true, status === "cancelled")}</div></td>
        </tr>`;
      })
      .join("");
    filterBookings(true);
  } catch (error) {
    console.error(error);
    tbody.innerHTML = emptyRow(8, error.message, true);
    showToast(error.message, "error");
  }
}

async function adminChangeBookingStatus(selectEl) {
  const guestId = selectEl.getAttribute("data-guest");
  const bookingId = selectEl.getAttribute("data-id");
  const status = selectEl.value;
  try {
    const response = await fetch(
      `/bookings/${encodeURIComponent(bookingId)}/status?guestId=${encodeURIComponent(guestId)}&status=${encodeURIComponent(status)}`,
      { method: "PUT" },
    );
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Cập nhật thất bại");
    selectEl.className = "status-select st-" + status;
    showToast("Đã cập nhật trạng thái booking", "success");
  } catch (error) {
    console.error(error);
    showToast(error.message, "error");
    loadAdminBookings();
  }
}

async function adminCancelBooking(guestId, bookingId) {
  const booking = lastAdminBookings.find((b) => b.bookingId === bookingId) || {};
  const ok = await showConfirm(
    `Bạn có chắc chắn muốn hủy booking <strong>${escHtml(bookingId)}</strong>${booking.hotelName ? " tại " + escHtml(booking.hotelName) : ""}?`,
    {
      title: "Xác nhận hủy booking?",
      okText: "Xác nhận hủy",
      cancelText: "Không, giữ lại",
      note: booking.paymentStatus === "paid" ? "Booking đã thanh toán sẽ chuyển sang Chờ hoàn tiền." : "Khóa đêm của phòng sẽ được giải phóng.",
      danger: true,
    },
  );
  if (!ok) return;
  try {
    const response = await fetch(`/bookings/${encodeURIComponent(bookingId)}/cancel?guestId=${encodeURIComponent(guestId)}`, { method: "PUT" });
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Hủy thất bại");
    showToast("Đã hủy booking", "success");
    loadAdminBookings();
  } catch (error) {
    console.error(error);
    showToast(error.message, "error");
  }
}

function exportBookingsCsv() {
  const rows = (lastAdminBookings || []).map((b) => ({
    bookingId: b.bookingId || "",
    guestId: b.guestId || "",
    hotelId: b.hotelId || "",
    roomId: b.roomId || "",
    checkIn: b.checkIn || "",
    checkOut: b.checkOut || "",
    total: b.total || "",
    status: b.status || "",
    paymentStatus: b.paymentStatus || "",
  }));
  exportToCsv("bookings.csv", rows);
}

async function loadAdminUsers() {
  const tbody = document.getElementById("userTable");
  tbody.innerHTML = emptyRow(5, "Đang tải...");
  try {
    const response = await fetch(`/admin/users?userId=${encodeURIComponent(getAdminId())}`);
    if (!response.ok) throw new Error("Không thể tải danh sách người dùng");
    const users = await response.json();
    userNames = new Map(users.map((u) => [u.userId, u.name || u.email || u.userId]));
    document.getElementById("userTotal").textContent = `${users.length} tài khoản`;
    if (!users.length) {
      tbody.innerHTML = emptyRow(5, "Chưa có người dùng");
      return;
    }
    tbody.innerHTML = users
      .map((u) => {
        const locked = (u.status || "active") === "locked";
        const admin = u.role === "ADMIN";
        const id = escapeAttr(u.userId);
        return `<tr>
          <td><div class="user-cell"><span class="avatar" aria-hidden="true">${escHtml(initialsOf(u.name || u.email || ""))}</span><span><strong class="cell-title">${escHtml(u.name || "")}</strong><span class="cell-sub">${escHtml(u.email || "")}</span></span></div></td>
          <td class="mono">${escHtml(u.userId || "")}</td>
          <td>${admin ? '<span class="badge badge-brand">Quản trị viên</span>' : '<span class="badge badge-neutral">Khách hàng</span>'}</td>
          <td>${locked ? '<span class="badge badge-danger">Đã khóa</span>' : '<span class="badge badge-success">Hoạt động</span>'}</td>
          <td><div class="row-actions">
            <button type="button" class="btn btn-sm ${locked ? "btn-soft" : "btn-danger-outline"}" onclick="toggleUserStatus('${id}','${locked ? "active" : "locked"}')"><i class="fa-solid fa-${locked ? "lock-open" : "lock"}" aria-hidden="true"></i> ${locked ? "Mở khóa" : "Khóa"}</button>
            <button type="button" class="btn btn-sm btn-outline" onclick="changeUserRole('${id}','${admin ? "CUSTOMER" : "ADMIN"}')"><i class="fa-solid fa-user-gear" aria-hidden="true"></i> Đổi vai trò</button>
          </div></td>
        </tr>`;
      })
      .join("");
    filterUsers(true);
  } catch (e) {
    tbody.innerHTML = emptyRow(5, e.message, true);
    showToast(e.message, "error");
  }
}

async function toggleUserStatus(targetUserId, status) {
  const lock = status === "locked";
  const ok = await showConfirm(lock ? "Khóa tài khoản này? Người dùng sẽ không đăng nhập được." : "Mở khóa tài khoản này?", {
    title: lock ? "Khóa tài khoản" : "Mở khóa tài khoản",
    okText: "Xác nhận",
    danger: lock,
  });
  if (!ok) return;
  try {
    const response = await fetch(
      `/admin/users/${encodeURIComponent(targetUserId)}/status?userId=${encodeURIComponent(getAdminId())}&status=${encodeURIComponent(status)}`,
      { method: "PUT" },
    );
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Cập nhật thất bại");
    showToast("Đã cập nhật trạng thái tài khoản", "success");
    loadAdminUsers();
  } catch (e) {
    showToast(e.message, "error");
  }
}

async function changeUserRole(targetUserId, role) {
  const roleText = role === "ADMIN" ? "Quản trị viên" : "Khách hàng";
  const ok = await showConfirm("Đổi vai trò tài khoản này thành " + roleText + "?", { title: "Đổi vai trò", okText: "Xác nhận", danger: false });
  if (!ok) return;
  try {
    const res = await fetch(
      `/admin/users/${encodeURIComponent(targetUserId)}/role?userId=${encodeURIComponent(getAdminId())}&role=${encodeURIComponent(role)}`,
      { method: "PUT" },
    );
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.message || "Đổi vai trò thất bại");
    showToast("Đã đổi vai trò", "success");
    loadAdminUsers();
  } catch (e) {
    showToast(e.message, "error");
  }
}

async function loadAdminFeedbacks() {
  const tbody = document.getElementById("feedbackTable");
  tbody.innerHTML = emptyRow(6, "Đang tải...");
  try {
    const res = await fetch(`/admin/feedbacks?userId=${encodeURIComponent(getAdminId())}`);
    if (!res.ok) throw new Error("Không tải được danh sách góp ý");
    const rows = await res.json();
    if (!rows.length) {
      tbody.innerHTML = emptyRow(6, "Chưa có góp ý nào");
      return;
    }
    tbody.innerHTML = rows
      .map((f) => {
        const done = f.status === "done";
        const id = escapeAttr(f.feedbackId);
        return `<tr>
          <td class="nowrap">${escHtml(formatDateTime(f.createdAt))}</td>
          <td><strong class="cell-title">${escHtml(hotelName(f.hotelId))}</strong><span class="cell-sub">${escHtml(f.hotelId)}</span></td>
          <td>${escHtml(f.userName)}</td>
          <td class="wrap-cell">${escHtml(f.content)}</td>
          <td>${done ? '<span class="badge badge-success">Đã xử lý</span>' : '<span class="badge badge-warning">Mới</span>'}</td>
          <td><div class="row-actions">
            ${iconButton(`fa-solid fa-${done ? "rotate-left" : "check"}`, done ? "Mở lại góp ý" : "Đánh dấu đã xử lý", `setFeedbackStatus('${id}','${done ? "new" : "done"}')`)}
            ${iconButton("fa-regular fa-trash-can", "Xóa góp ý", `deleteFeedback('${id}')`, true)}
          </div></td>
        </tr>`;
      })
      .join("");
  } catch (e) {
    tbody.innerHTML = emptyRow(6, e.message, true);
  }
}

async function setFeedbackStatus(feedbackId, status) {
  try {
    const res = await fetch(
      `/admin/feedbacks/${encodeURIComponent(feedbackId)}/status?userId=${encodeURIComponent(getAdminId())}&status=${status}`,
      { method: "PUT" },
    );
    if (!res.ok) throw new Error("Cập nhật thất bại");
    showToast(status === "done" ? "Đã đánh dấu đã xử lý" : "Đã mở lại góp ý", "success");
    loadAdminFeedbacks();
  } catch (e) {
    showToast(e.message, "error");
  }
}

async function deleteFeedback(feedbackId) {
  const ok = await showConfirm("Xóa góp ý này?", { title: "Xóa góp ý", okText: "Xóa", cancelText: "Giữ lại", danger: true });
  if (!ok) return;
  try {
    const res = await fetch(`/admin/feedbacks/${encodeURIComponent(feedbackId)}?userId=${encodeURIComponent(getAdminId())}`, { method: "DELETE" });
    if (!res.ok) throw new Error("Xóa thất bại");
    showToast("Đã xóa góp ý", "success");
    loadAdminFeedbacks();
  } catch (e) {
    showToast(e.message, "error");
  }
}

async function loadAuditLogs() {
  const tbody = document.getElementById("auditTable");
  tbody.innerHTML = emptyRow(4, "Đang tải...");
  try {
    const [res, names] = await Promise.all([fetch(`/admin/audit?userId=${encodeURIComponent(getAdminId())}&limit=50`), getUserNames()]);
    if (!res.ok) throw new Error("Không tải được nhật ký");
    const rows = await res.json();
    if (!rows.length) {
      tbody.innerHTML = emptyRow(4, "Chưa có nhật ký");
      return;
    }
    tbody.innerHTML = rows
      .map(
        (r) => `<tr>
          <td class="nowrap">${escHtml(formatDateTime(r.createdAt))}</td>
          <td><strong class="cell-title">${escHtml(names.get(r.actorId) || r.actorId || "")}</strong><span class="cell-sub">${escHtml(r.actorId || "")}</span></td>
          <td><span class="badge badge-info">${escHtml(r.action || "")}</span></td>
          <td class="wrap-cell">${escHtml(r.detail || "")}</td>
        </tr>`,
      )
      .join("");
  } catch (e) {
    tbody.innerHTML = emptyRow(4, e.message, true);
  }
}

async function backupData() {
  // Sao lưu chỉ đọc dữ liệu nên không cần hộp xác nhận
  const button = document.querySelector("#backup .backup-card .btn");
  setLoading(button, true);
  try {
    const response = await fetch(`/admin/backup?userId=${encodeURIComponent(getAdminId())}`);
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Sao lưu thất bại");
    const mongo = result.mongodb || {};
    showMessage(
      "backupMessage",
      `Sao lưu thành công: ${result.file}. DynamoDB ${result.totalItems} item; MongoDB reviews ${mongo.reviews ?? 0}, hotel_feedbacks ${mongo.hotel_feedbacks ?? 0}; leaderboard ${result.leaderboardEntries ?? 0} mục.`,
      true,
    );
    await loadBackupList();
  } catch (error) {
    showMessage("backupMessage", error.message, false);
  } finally {
    setLoading(button, false);
  }
}

async function restoreData() {
  const ok = await showConfirm("Khôi phục dữ liệu từ bản sao lưu mới nhất trên máy chủ?", {
    title: "Khôi phục dữ liệu",
    okText: "Khôi phục",
    cancelText: "Hủy",
    note: "Các item cùng khóa sẽ bị ghi đè bằng dữ liệu trong bản sao lưu.",
    danger: true,
  });
  if (!ok) return;
  try {
    const response = await fetch(`/admin/restore?userId=${encodeURIComponent(getAdminId())}`, { method: "POST" });
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Khôi phục thất bại");
    showMessage("backupMessage", `Khôi phục thành công từ ${result.file}: ${result.restoredItems} item DynamoDB.`, true);
    await loadHotels();
  } catch (error) {
    showMessage("backupMessage", error.message, false);
  }
}

function backupTime(file) {
  const m = /(\d{4})(\d{2})(\d{2})-(\d{2})(\d{2})(\d{2})/.exec(file || "");
  return m ? `${m[3]}/${m[2]}/${m[1]} ${m[4]}:${m[5]}:${m[6]}` : "--";
}

async function loadBackupList() {
  const body = document.getElementById("backupList");
  try {
    const response = await fetch("/admin/backups");
    const list = await response.json();
    if (!response.ok) throw new Error(list.message || "Không tải được danh sách");
    if (!list.length) {
      body.innerHTML = emptyRow(4, "Chưa có bản sao lưu");
      return;
    }
    body.innerHTML = list
      .map(
        (b) => `<tr>
          <td class="mono">${escHtml(b.file)}</td>
          <td>${backupTime(b.file)}</td>
          <td class="num">${(Number(b.sizeBytes || 0) / 1024).toFixed(1)} KB</td>
          <td><button type="button" class="btn btn-sm btn-outline" onclick="downloadBackup('${escapeAttr(b.file)}')"><i class="fa-solid fa-download" aria-hidden="true"></i> Tải về</button></td>
        </tr>`,
      )
      .join("");
  } catch (error) {
    body.innerHTML = emptyRow(4, error.message, true);
  }
}

async function downloadBackup(file) {
  try {
    const response = await fetch(`/admin/backup/download?file=${encodeURIComponent(file)}`);
    if (!response.ok) {
      const err = await response.json().catch(() => ({}));
      throw new Error(err.message || "Không tải được file");
    }
    const blob = await response.blob();
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = file;
    a.click();
    URL.revokeObjectURL(a.href);
  } catch (error) {
    showMessage("backupMessage", error.message, false);
  }
}

async function importBackupFile() {
  const input = document.getElementById("restoreFile");
  if (!input || !input.files || !input.files[0]) {
    showMessage("backupMessage", "Hãy chọn file JSON sao lưu.", false);
    return;
  }
  const ok = await showConfirm(`Khôi phục dữ liệu từ file <strong>${escHtml(input.files[0].name)}</strong>?`, {
    title: "Nhập dữ liệu từ file",
    okText: "Nhập dữ liệu",
    cancelText: "Hủy",
    note: "Các item cùng khóa sẽ được ghi đè bằng dữ liệu trong file.",
    danger: true,
  });
  if (!ok) return;
  const form = new FormData();
  form.append("file", input.files[0]);
  try {
    const response = await fetch("/admin/restore/upload", { method: "POST", body: form });
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Nhập dữ liệu thất bại");
    showMessage(
      "backupMessage",
      `Nhập thành công: ${result.restoredItems} item DynamoDB, bỏ qua ${result.skippedInvalidItems} item không hợp lệ.`,
      true,
    );
    await loadHotels();
  } catch (error) {
    showMessage("backupMessage", error.message, false);
  }
}
