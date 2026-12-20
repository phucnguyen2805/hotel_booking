
function escHtml(value) {
  return String(value ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#039;");
}

function formatVnd(value) {
  return Number(value || 0).toLocaleString("vi-VN") + " đ";
}

function formatDateVN(value) {
  if (!value) return "--";
  const p = String(value).slice(0, 10).split("-");
  return p.length === 3 ? `${p[2]}/${p[1]}/${p[0]}` : String(value);
}

function toISODate(date) {
  return new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
}

function starsHtml(count) {
  const n = Math.max(0, Math.min(5, Number(count) || 0));
  return `<span class="stars" role="img" aria-label="${n} sao">${"★".repeat(n)}<span class="off">${"★".repeat(5 - n)}</span></span>`;
}

function initialsOf(name) {
  const parts = String(name || "").trim().split(/\s+/).filter(Boolean);
  if (!parts.length) return "?";
  const first = parts.length > 1 ? parts[parts.length - 2][0] : parts[0][0];
  const last = parts.length > 1 ? parts[parts.length - 1][0] : parts[0][1] || "";
  return (first + last).toUpperCase();
}

function setLoading(button, loading) {
  if (!button) return;
  button.classList.toggle("is-loading", loading);
  button.disabled = loading;
  button.setAttribute("aria-busy", loading ? "true" : "false");
}

function ensureToastContainer() {
  let el = document.getElementById("toast-container");
  if (!el) {
    el = document.createElement("div");
    el.id = "toast-container";
    el.setAttribute("role", "status");
    el.setAttribute("aria-live", "polite");
    document.body.appendChild(el);
  }
  return el;
}

function showToast(message, type = "info", duration = 3200) {
  const container = ensureToastContainer();
  const icons = {
    success: "fa-solid fa-check",
    error: "fa-solid fa-xmark",
    info: "fa-solid fa-circle-info",
    warning: "fa-solid fa-triangle-exclamation",
  };
  const toast = document.createElement("div");
  toast.className = `toast toast-${type}`;
  toast.innerHTML = `
    <div class="toast-icon" aria-hidden="true"><i class="${icons[type] || icons.info}"></i></div>
    <div class="toast-body">${escHtml(message)}</div>
    <button type="button" class="toast-close" aria-label="Đóng thông báo">&times;</button>`;
  const remove = () => {
    toast.classList.add("hide");
    setTimeout(() => toast.remove(), 220);
  };
  toast.querySelector(".toast-close").onclick = remove;
  container.appendChild(toast);
  if (duration > 0) setTimeout(remove, duration);
  return toast;
}

window.alert = function (msg) {
  showToast(String(msg), "info");
};

const FOCUSABLE =
  'a[href], button:not([disabled]), input:not([disabled]):not([type="hidden"]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

// Giữ tiêu điểm Tab trong container, Esc gọi onEscape; trả về hàm gỡ bẫy.
function trapFocus(container, onEscape) {
  const previous = document.activeElement;
  const handler = (e) => {
    if (e.key === "Escape" && onEscape) {
      e.preventDefault();
      onEscape();
      return;
    }
    if (e.key !== "Tab") return;
    const items = [...container.querySelectorAll(FOCUSABLE)].filter((el) => el.offsetParent !== null);
    if (!items.length) return;
    const first = items[0];
    const last = items[items.length - 1];
    if (e.shiftKey && document.activeElement === first) {
      e.preventDefault();
      last.focus();
    } else if (!e.shiftKey && document.activeElement === last) {
      e.preventDefault();
      first.focus();
    }
  };
  document.addEventListener("keydown", handler);
  document.body.classList.add("modal-open");
  return () => {
    document.removeEventListener("keydown", handler);
    if (!document.querySelector(".ui-modal-overlay, .modal.show")) document.body.classList.remove("modal-open");
    if (previous && typeof previous.focus === "function") previous.focus();
  };
}

function closeOverlay(overlay, done) {
  overlay.classList.add("closing");
  setTimeout(() => {
    overlay.remove();
    if (done) done();
  }, 170);
}

// Thao tác nguy hiểm đặt tiêu điểm sẵn ở nút hủy để phím Enter không xác nhận nhầm.
function showConfirm(message, options = {}) {
  return new Promise((resolve) => {
    const danger = options.danger !== false;
    const icon = options.icon || (danger ? "fa-solid fa-exclamation" : "fa-solid fa-circle-question");
    const overlay = document.createElement("div");
    overlay.className = "ui-modal-overlay";
    overlay.innerHTML = `
      <div class="ui-modal" role="alertdialog" aria-modal="true" aria-labelledby="uiModalTitle" aria-describedby="uiModalDesc">
        <div class="ui-modal-icon ${danger ? "danger" : ""}" aria-hidden="true"><i class="${icon}"></i></div>
        <h3 id="uiModalTitle">${escHtml(options.title || "Xác nhận")}</h3>
        <p id="uiModalDesc">${message}</p>
        ${options.note ? `<div class="alert ${danger ? "alert-error" : "alert-info"}">${escHtml(options.note)}</div>` : ""}
        <div class="ui-modal-actions">
          <button type="button" class="ui-btn ui-btn-ghost" data-act="cancel">${escHtml(options.cancelText || "Hủy")}</button>
          <button type="button" class="ui-btn ${danger ? "ui-btn-danger" : "ui-btn-primary"}" data-act="ok">${escHtml(options.okText || "Đồng ý")}</button>
        </div>
      </div>`;
    let release = null;
    let settled = false;
    const close = (val) => {
      if (settled) return;
      settled = true;
      if (release) release();
      closeOverlay(overlay);
      resolve(val);
    };
    overlay.addEventListener("click", (e) => {
      if (e.target === overlay) close(false);
    });
    overlay.querySelector('[data-act="cancel"]').onclick = () => close(false);
    overlay.querySelector('[data-act="ok"]').onclick = () => close(true);
    document.body.appendChild(overlay);
    release = trapFocus(overlay, () => close(false));
    overlay.querySelector(danger ? '[data-act="cancel"]' : '[data-act="ok"]').focus();
  });
}

function showResult({ type = "success", title, message, note, actions } = {}) {
  return new Promise((resolve) => {
    const ok = type === "success";
    const buttons = actions && actions.length ? actions : [{ id: "close", text: "Đóng", primary: true }];
    const overlay = document.createElement("div");
    overlay.className = "ui-modal-overlay";
    overlay.innerHTML = `
      <div class="ui-modal" role="dialog" aria-modal="true" aria-labelledby="uiResultTitle">
        <div class="ui-modal-icon ${ok ? "" : "danger"}" aria-hidden="true"><i class="fa-solid ${ok ? "fa-check" : "fa-xmark"}"></i></div>
        <h3 id="uiResultTitle">${escHtml(title || (ok ? "Thành công" : "Không thành công"))}</h3>
        <p>${escHtml(message || "")}</p>
        ${note ? `<div class="alert ${ok ? "alert-success" : "alert-error"}">${escHtml(note)}</div>` : ""}
        <div class="ui-modal-actions">
          ${buttons
            .map(
              (b) =>
                `<button type="button" class="ui-btn ${b.primary ? "ui-btn-primary" : "ui-btn-ghost"}" data-result="${escHtml(b.id)}">${escHtml(b.text)}</button>`,
            )
            .join("")}
        </div>
      </div>`;
    let release = null;
    let settled = false;
    const close = (id) => {
      if (settled) return;
      settled = true;
      if (release) release();
      closeOverlay(overlay);
      const action = buttons.find((b) => b.id === id);
      if (action && action.href) window.location.href = action.href;
      resolve(id);
    };
    overlay.addEventListener("click", (e) => {
      const btn = e.target.closest("[data-result]");
      if (btn) close(btn.dataset.result);
      else if (e.target === overlay) close("close");
    });
    document.body.appendChild(overlay);
    release = trapFocus(overlay, () => close("close"));
    overlay.querySelector("[data-result]").focus();
  });
}

// Hộp thoại biểu mẫu tĩnh (<div class="modal">) của trang quản trị.
const openDialogs = new Map();

function openDialog(modal) {
  if (!modal || modal.classList.contains("show")) return;
  modal.classList.remove("closing");
  modal.classList.add("show");
  const release = trapFocus(modal, () => closeDialog(modal));
  openDialogs.set(modal, release);
  const first = modal.querySelector("input:not([disabled]):not([type=hidden]), select:not([disabled]), textarea");
  if (first) setTimeout(() => first.focus(), 30);
}

function closeDialog(modal) {
  if (!modal || !modal.classList.contains("show")) return;
  modal.classList.add("closing");
  const release = openDialogs.get(modal);
  openDialogs.delete(modal);
  setTimeout(() => {
    modal.classList.remove("show", "closing");
    if (release) release();
  }, 170);
}

const HOTEL_PHOTOS = [
  "https://images.unsplash.com/photo-1566073771259-6a8506099945?auto=format&fit=crop&w=1200&q=80",
  "https://images.unsplash.com/photo-1551882547-ff40c63fe5fa?auto=format&fit=crop&w=1200&q=80",
  "https://images.unsplash.com/photo-1564501049412-61c2a3083791?auto=format&fit=crop&w=1200&q=80",
  "https://images.unsplash.com/photo-1601918774946-25832a4e3d7a?auto=format&fit=crop&w=1200&q=80",
  "https://images.unsplash.com/photo-1571896349842-33c89424de2d?auto=format&fit=crop&w=1200&q=80",
  "https://images.unsplash.com/photo-1542314831-068cd1dbfeeb?auto=format&fit=crop&w=1200&q=80",
  "https://images.unsplash.com/photo-1540541338287-41700207dee6?auto=format&fit=crop&w=1200&q=80",
];

const ROOM_PHOTOS = {
  R101: "https://images.unsplash.com/photo-1590490360182-c33d57733427?auto=format&fit=crop&w=900&q=80",
  R102: "https://images.unsplash.com/photo-1611892440504-42a792e24d32?auto=format&fit=crop&w=900&q=80",
  R103: "https://images.unsplash.com/photo-1618773928121-c32242e63f39?auto=format&fit=crop&w=900&q=80",
  R201: "https://images.unsplash.com/photo-1582719478250-c89cae4dc85b?auto=format&fit=crop&w=900&q=80",
  R202: "https://images.unsplash.com/photo-1595576508898-0ad5c879a061?auto=format&fit=crop&w=900&q=80",
};

const FALLBACK_IMAGE = ROOM_PHOTOS.R103;

function hashCode(str) {
  let h = 0;
  for (let i = 0; i < str.length; i++) {
    h = (h << 5) - h + str.charCodeAt(i);
    h |= 0;
  }
  return h;
}

function hasOwnImage(item) {
  return Boolean(item && item.imageUrl && String(item.imageUrl).trim());
}

// Khách sạn chưa có ảnh dùng ảnh minh họa cố định và được gắn nhãn "Ảnh minh họa".
function getHotelImage(hotel) {
  if (hasOwnImage(hotel)) return String(hotel.imageUrl).trim();
  const id = String(hotel?.hotelId || "").toUpperCase();
  const known = { H01: 0, H02: 1, H03: 2, H04: 3 };
  if (id in known) return HOTEL_PHOTOS[known[id]];
  const exterior = HOTEL_PHOTOS.filter((_, i) => i !== known.H04);
  return exterior[Math.abs(hashCode(id)) % exterior.length];
}

function getRoomImage(room) {
  if (hasOwnImage(room)) return String(room.imageUrl).trim();
  const id = String(room?.roomId || room?.id || "").toUpperCase();
  if (ROOM_PHOTOS[id]) return ROOM_PHOTOS[id];
  const type = String(room?.type || "").toLowerCase();
  if (type.includes("deluxe")) return ROOM_PHOTOS.R101;
  if (type.includes("superior")) return ROOM_PHOTOS.R102;
  if (type.includes("standard")) return ROOM_PHOTOS.R103;
  return ROOM_PHOTOS.R201;
}

function imgFallback(img) {
  img.onerror = null;
  img.src = FALLBACK_IMAGE;
}

function getFavorites() {
  const user = getCurrentUser();
  const key = user?.userId ? `hotelFavorites:${user.userId}` : "favorites";
  try {
    let raw = localStorage.getItem(key);
    if (!raw && user?.userId) {
      const legacy = JSON.parse(localStorage.getItem("favorites") || "[]");
      if (Array.isArray(legacy) && legacy.length) {
        localStorage.setItem(key, JSON.stringify(legacy));
        raw = JSON.stringify(legacy);
      }
    }
    const current = JSON.parse(raw || "[]");
    return Array.isArray(current) ? current.map(String) : [];
  } catch {
    return [];
  }
}

function toggleFavorite(hotelId) {
  const user = getCurrentUser();
  if (!user) {
    showToast("Vui lòng đăng nhập để lưu khách sạn yêu thích.", "warning");
    setTimeout(() => {
      window.location.href = "/login.html";
    }, 500);
    return false;
  }
  const key = `hotelFavorites:${user.userId}`;
  let fav = getFavorites();
  hotelId = String(hotelId);
  if (fav.includes(hotelId)) fav = fav.filter((id) => id !== hotelId);
  else fav.push(hotelId);
  localStorage.setItem(key, JSON.stringify(fav));
  showToast(fav.includes(hotelId) ? "Đã thêm vào yêu thích" : "Đã bỏ khỏi yêu thích", "success");
  return fav.includes(hotelId);
}

function isFavorite(hotelId) {
  return getFavorites().includes(String(hotelId));
}

function onFavoriteClick(event, hotelId) {
  event.preventDefault();
  event.stopPropagation();
  const btn = event.currentTarget;
  const saved = toggleFavorite(hotelId);
  btn.classList.toggle("is-favorite", saved);
  btn.setAttribute("aria-pressed", saved ? "true" : "false");
  btn.querySelector("i").className = saved ? "fa-solid fa-heart" : "fa-regular fa-heart";
  btn.classList.remove("pop");
  void btn.offsetWidth;
  btn.classList.add("pop");
}

// rating: {averageStars, totalReviews} từ /reviews/hotel/{id}/summary, có thể null.
function hotelCardHtml(hotel, { rating = null, cta = "Xem chi tiết", query = "" } = {}) {
  const id = escHtml(hotel.hotelId);
  const fav = isFavorite(hotel.hotelId);
  const stars = Number(hotel.stars || 0);
  const ratingChip =
    rating && rating.totalReviews
      ? `<span class="rating-chip" title="${rating.totalReviews} đánh giá"><i class="fa-solid fa-star" aria-hidden="true"></i> ${Number(rating.averageStars).toFixed(1)}</span>`
      : `<span class="rating-chip is-empty">Chưa có đánh giá</span>`;
  const price = hotel.minPrice
    ? `<div><span class="price-label">Giá từ / đêm</span><span class="price">${Number(hotel.minPrice).toLocaleString("vi-VN")} đ</span></div>`
    : `<div><span class="price-label">${escHtml(hotel.address || "")}</span></div>`;
  return `
    <article class="hotel-card">
      <div class="hotel-media">
        <img src="${escHtml(getHotelImage(hotel))}" alt="${escHtml(hotel.name || "Khách sạn")}" loading="lazy" width="400" height="250" onerror="imgFallback(this)">
        ${hasOwnImage(hotel) ? "" : '<span class="media-note">Ảnh minh họa</span>'}
        <button type="button" class="fav-btn favorite-button ${fav ? "is-favorite" : ""}" aria-pressed="${fav}" aria-label="Lưu ${escHtml(hotel.name || "")} vào yêu thích" onclick="onFavoriteClick(event,'${id}')">
          <i class="${fav ? "fa-solid" : "fa-regular"} fa-heart"></i>
        </button>
      </div>
      <div class="hotel-body">
        <div class="hotel-meta-row">${ratingChip}<span>${stars} sao</span></div>
        <h3 class="hotel-name">${escHtml(hotel.name || "Chưa có tên")}</h3>
        <div class="hotel-loc"><i class="fa-solid fa-location-dot" aria-hidden="true"></i><span>${escHtml(hotel.city || "")}${hotel.address && hotel.minPrice ? ", " + escHtml(hotel.address) : ""}</span></div>
        <div>${starsHtml(stars)}</div>
        <div class="hotel-foot">
          ${price}
          <a class="btn btn-primary btn-sm view-button" href="/hotel.html?id=${encodeURIComponent(hotel.hotelId)}${query}">${escHtml(cta)} <i class="fa-solid fa-arrow-right" aria-hidden="true"></i></a>
        </div>
      </div>
    </article>`;
}

// Lỗi tải điểm được bỏ qua; thẻ khi đó hiển thị "Chưa có đánh giá".
async function loadRatings(ids) {
  const out = {};
  await Promise.all(
    ids.map(async (id) => {
      try {
        const res = await fetch(`/reviews/hotel/${encodeURIComponent(id)}/summary`);
        if (res.ok) out[id] = await res.json();
      } catch {
        /* điểm đánh giá không bắt buộc */
      }
    }),
  );
  return out;
}

function renderSkeletonCards(container, count = 3) {
  if (!container) return;
  container.innerHTML = Array.from({ length: count })
    .map(() => `<div class="skeleton skeleton-card" aria-hidden="true"></div>`)
    .join("");
}

function renderSkeletonRows(container, count = 5) {
  if (!container) return;
  container.innerHTML = Array.from({ length: count })
    .map(() => `<div class="skeleton skeleton-row" aria-hidden="true"></div>`)
    .join("");
}

function exportToCsv(filename, rows) {
  if (!rows || !rows.length) {
    showToast("Không có dữ liệu để xuất", "warning");
    return;
  }
  const headers = Object.keys(rows[0]);
  const escape = (v) => {
    const s = String(v ?? "");
    if (/[",\n]/.test(s)) return `"${s.replace(/"/g, '""')}"`;
    return s;
  };
  const lines = [headers.join(",")];
  rows.forEach((r) => lines.push(headers.map((h) => escape(r[h])).join(",")));
  const blob = new Blob(["﻿" + lines.join("\n")], { type: "text/csv;charset=utf-8;" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
  showToast("Đã xuất file CSV", "success");
}

document.addEventListener("click", (e) => {
  const toggle = e.target.closest(".password-toggle");
  if (!toggle) return;
  const input = toggle.parentElement.querySelector("input");
  if (!input) return;
  const show = input.type === "password";
  input.type = show ? "text" : "password";
  toggle.setAttribute("aria-label", show ? "Ẩn mật khẩu" : "Hiện mật khẩu");
  toggle.setAttribute("aria-pressed", show ? "true" : "false");
  toggle.querySelector("i").className = show ? "fa-regular fa-eye-slash" : "fa-regular fa-eye";
});

function observeReveal(root = document) {
  const items = root.querySelectorAll(".reveal:not(.in)");
  if (!("IntersectionObserver" in window)) {
    items.forEach((el) => el.classList.add("in"));
    return;
  }
  const io = new IntersectionObserver(
    (entries) => {
      entries.forEach((entry) => {
        if (entry.isIntersecting) {
          entry.target.classList.add("in");
          io.unobserve(entry.target);
        }
      });
    },
    { rootMargin: "0px 0px -40px 0px" },
  );
  items.forEach((el) => io.observe(el));
}

document.addEventListener("DOMContentLoaded", () => observeReveal());
