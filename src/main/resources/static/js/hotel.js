
const params = new URLSearchParams(window.location.search);
const hotelId = params.get("id");

let cachedRooms = [];
let currentHotel = null;

document.addEventListener("DOMContentLoaded", () => {
  setupDates();
  setupTabs();
  buildStarPicker();
  const loggedIn = Boolean(getCurrentUserId());
  document.getElementById("feedbackSection").hidden = !loggedIn;
  document.getElementById("reviewForm").hidden = !loggedIn;
  document.getElementById("reviewLoginHint").hidden = loggedIn;

  if (!hotelId) {
    document.getElementById("hotelName").textContent = "Không tìm thấy khách sạn";
    document.getElementById("crumbName").textContent = "Không tìm thấy";
    document.getElementById("roomResults").innerHTML = emptyHtml("fa-hotel", "Thiếu mã khách sạn trong đường dẫn.");
    return;
  }
  setupFavorite();
  loadHotel();
  loadRooms().then(() => {
    if (params.get("checkIn") && params.get("checkOut")) checkAvailableRooms();
  });
  loadReviews();
});

function emptyHtml(icon, text) {
  return `<div class="empty-state"><span class="empty-icon"><i class="fa-solid ${icon}"></i></span><p>${escHtml(text)}</p></div>`;
}

function setupDates() {
  const inEl = document.getElementById("checkIn");
  const outEl = document.getElementById("checkOut");
  const today = new Date();
  inEl.min = toISODate(today);
  outEl.min = toISODate(new Date(today.getTime() + 86400000));
  if (params.get("checkIn")) inEl.value = params.get("checkIn");
  if (params.get("checkOut")) outEl.value = params.get("checkOut");
  inEl.addEventListener("change", () => {
    if (!inEl.value) return;
    const next = new Date(inEl.value + "T00:00:00");
    next.setDate(next.getDate() + 1);
    outEl.min = toISODate(next);
    if (outEl.value && outEl.value <= inEl.value) outEl.value = "";
  });
}

function setupTabs() {
  const links = [...document.querySelectorAll(".tab-pills a")];
  links.forEach((a) =>
    a.addEventListener("click", () => {
      links.forEach((l) => l.classList.toggle("active", l === a));
    }),
  );
}

function setupFavorite() {
  const btn = document.getElementById("favBtn");
  const paint = (saved) => {
    btn.setAttribute("aria-pressed", saved ? "true" : "false");
    btn.classList.toggle("is-favorite", saved);
    btn.querySelector("i").className = saved ? "fa-solid fa-heart" : "fa-regular fa-heart";
    btn.querySelector("span").textContent = saved ? "Đã lưu yêu thích" : "Lưu yêu thích";
  };
  paint(isFavorite(hotelId));
  btn.addEventListener("click", () => paint(toggleFavorite(hotelId)));
}

async function loadHotel() {
  try {
    const response = await fetch(`/hotels/${encodeURIComponent(hotelId)}`);
    if (!response.ok) throw new Error("Không tìm thấy khách sạn");
    const hotel = await response.json();
    currentHotel = hotel;
    const name = hotel.name || "Chưa có tên";
    document.title = `${name} - Hotel Booking`;
    document.getElementById("hotelName").textContent = name;
    document.getElementById("crumbName").textContent = name;
    document.getElementById("reviewHotelName").textContent = name;
    document.getElementById("hotelStars").innerHTML = starsHtml(hotel.stars);
    document.getElementById("hotelCity").innerHTML =
      `<i class="fa-solid fa-location-dot" aria-hidden="true"></i> ${escHtml([hotel.address, hotel.city].filter(Boolean).join(", "))}`;
    document.getElementById("hotelAddress").innerHTML =
      `<i class="fa-solid fa-map-location-dot" aria-hidden="true"></i> ${escHtml(hotel.address || "")}${hotel.city ? ", " + escHtml(hotel.city) : ""}`;
    if (hotel.phone) {
      const phone = document.getElementById("hotelPhone");
      phone.innerHTML = `<i class="fa-solid fa-phone" aria-hidden="true"></i> ${escHtml(hotel.phone)}`;
      phone.hidden = false;
    }
    document.getElementById("hotelDescription").textContent =
      hotel.description || "Khách sạn chưa cập nhật phần giới thiệu.";
    const img = document.getElementById("reviewHotelImg");
    img.src = getHotelImage(hotel);
    img.onerror = () => imgFallback(img);
    renderGallery();
  } catch (error) {
    console.error(error);
    document.getElementById("hotelName").textContent = "Không thể tải thông tin khách sạn";
    document.getElementById("crumbName").textContent = "Lỗi";
  }
}

// Ảnh khách sạn cùng tối đa bốn ảnh phòng; ảnh không do khách sạn tải lên được gắn nhãn minh họa.
function renderGallery() {
  const box = document.getElementById("hotelGallery");
  if (!currentHotel) return;
  const shots = [{ src: getHotelImage(currentHotel), alt: currentHotel.name, own: hasOwnImage(currentHotel) }];
  const seen = new Set([shots[0].src]);
  cachedRooms.forEach((room) => {
    const src = getRoomImage(room);
    if (!seen.has(src) && shots.length < 5) {
      seen.add(src);
      shots.push({ src, alt: `Phòng ${room.type || ""}`, own: hasOwnImage(room) });
    }
  });
  const illustrative = shots.some((s) => !s.own);
  box.innerHTML =
    shots
      .map(
        (s, i) =>
          `<figure class="${i === 0 ? "gallery-main" : ""}"><img src="${escHtml(s.src)}" alt="${escHtml(s.alt || "")}" ${i ? 'loading="lazy"' : ""} onerror="imgFallback(this)"></figure>`,
      )
      .join("") + (illustrative ? '<span class="media-note gallery-note">Ảnh minh họa</span>' : "");
  box.dataset.count = shots.length;
}

async function loadRooms() {
  try {
    const response = await fetch(`/hotels/${encodeURIComponent(hotelId)}/rooms`);
    if (!response.ok) throw new Error("Không thể lấy danh sách phòng");
    const rooms = await response.json();
    cachedRooms = rooms;
    displayRooms(rooms);
    renderGallery();
    const prices = rooms.map((r) => Number(r.price || 0)).filter((p) => p > 0);
    if (prices.length) {
      const from = document.getElementById("hotelFromPrice");
      from.innerHTML = `<span>Giá từ</span> <strong>${Math.min(...prices).toLocaleString("vi-VN")} đ</strong> <span>/ đêm</span>`;
      from.hidden = false;
    }
  } catch (error) {
    console.error(error);
    document.getElementById("roomResults").innerHTML = emptyHtml("fa-triangle-exclamation", "Không thể tải danh sách phòng");
  }
}

function displayRooms(rooms) {
  const container = document.getElementById("roomResults");
  document.getElementById("roomCount").textContent = `${rooms.length} phòng`;
  if (rooms.length === 0) {
    container.innerHTML = emptyHtml("fa-bed", "Không có phòng phù hợp.");
    return;
  }
  container.innerHTML = rooms
    .map((room) => {
      const isAvailable = (room.status || "available") === "available";
      const id = getRoomId(room) || "";
      return `
      <article class="room-card">
        <img class="room-thumb" src="${escHtml(getRoomImage(room))}" alt="Ảnh phòng ${escHtml(room.type || "")}" loading="lazy" width="150" height="100" onerror="imgFallback(this)">
        <div class="room-main">
          <h3>Phòng ${escHtml(room.type || "")}</h3>
          <div class="room-meta">
            <span><i class="fa-regular fa-user" aria-hidden="true"></i> Tối đa ${escHtml(room.maxGuest || 0)} khách</span>
            <span><i class="fa-solid fa-hashtag" aria-hidden="true"></i> Mã phòng ${escHtml(id)}</span>
          </div>
        </div>
        <div class="room-price">
          <strong>${formatMoney(room.price)} đ</strong><small>/ đêm</small>
          <span class="badge ${isAvailable ? "badge-success" : "badge-danger"}">${isAvailable ? "Còn phòng" : "Đã đặt"}</span>
        </div>
        <button type="button" class="btn btn-primary book-button" ${isAvailable ? "" : "disabled"} onclick="bookingRoom('${escHtml(id)}')">
          Đặt phòng <i class="fa-solid fa-arrow-right" aria-hidden="true"></i>
        </button>
      </article>`;
    })
    .join("");
}

function setAvailabilityMessage(text, type) {
  const message = document.getElementById("availabilityMessage");
  message.textContent = text;
  message.className = `avail-message ${type || ""}`;
}

async function checkAvailableRooms() {
  const checkIn = document.getElementById("checkIn").value;
  const checkOut = document.getElementById("checkOut").value;
  if (!checkIn || !checkOut) {
    setAvailabilityMessage("Vui lòng chọn ngày nhận và ngày trả phòng.", "error");
    return;
  }
  if (checkIn >= checkOut) {
    setAvailabilityMessage("Ngày trả phòng phải sau ngày nhận phòng.", "error");
    return;
  }
  const btn = document.querySelector(".check-button");
  setLoading(btn, true);
  try {
    const response = await fetch(
      `/hotels/${encodeURIComponent(hotelId)}/rooms/available?checkIn=${checkIn}&checkOut=${checkOut}`,
    );
    if (!response.ok) throw new Error("Không thể kiểm tra phòng");
    const rooms = await response.json();
    displayRooms(rooms);
    document.getElementById("roomsTitle").textContent = "Danh sách phòng còn trống";
    setAvailabilityMessage(
      `Có ${rooms.length} phòng còn trống từ ${formatDate(checkIn)} đến ${formatDate(checkOut)}.`,
      "success",
    );
  } catch (error) {
    console.error(error);
    setAvailabilityMessage("Không thể kiểm tra phòng.", "error");
  } finally {
    setLoading(btn, false);
  }
}

function bookingRoom(roomId) {
  const checkIn = document.getElementById("checkIn").value;
  const checkOut = document.getElementById("checkOut").value;
  if (!checkIn || !checkOut) {
    showToast("Vui lòng chọn ngày nhận và ngày trả phòng trước.", "error");
    document.getElementById("availability").scrollIntoView({ behavior: "smooth", block: "center" });
    document.getElementById("checkIn").focus({ preventScroll: true });
    return;
  }
  if (checkIn >= checkOut) {
    showToast("Ngày trả phòng phải sau ngày nhận phòng.", "info");
    return;
  }
  let maxGuest = 2;
  const room = (cachedRooms || []).find((r) => getRoomId(r) === roomId);
  if (room && room.maxGuest) maxGuest = Number(room.maxGuest) || 2;
  window.location.href =
    `/booking.html?hotelId=${hotelId}&roomId=${roomId}&checkIn=${checkIn}&checkOut=${checkOut}&maxGuest=${maxGuest}`;
}

function formatMoney(value) {
  if (!value) return "0";
  return Number(value).toLocaleString("vi-VN");
}

function formatDate(date) {
  const parts = date.split("-");
  return `${parts[2]}/${parts[1]}/${parts[0]}`;
}

function getRoomId(room) {
  if (room.roomId) return room.roomId;
  if (room.SK) return room.SK.replace("ROOM#", "");
  return null;
}

function buildStarPicker() {
  const picker = document.getElementById("starPicker");
  const select = document.getElementById("reviewStars");
  picker.innerHTML = [1, 2, 3, 4, 5]
    .map(
      (n) =>
        `<button type="button" role="radio" data-star="${n}" aria-label="${n} sao"><i class="fa-solid fa-star" aria-hidden="true"></i></button>`,
    )
    .join("");
  const paint = () => {
    const value = Number(select.value);
    picker.querySelectorAll("button").forEach((b) => {
      const n = Number(b.dataset.star);
      b.classList.toggle("on", n <= value);
      b.setAttribute("aria-checked", n === value ? "true" : "false");
      b.tabIndex = n === value ? 0 : -1;
    });
  };
  picker.addEventListener("click", (e) => {
    const b = e.target.closest("[data-star]");
    if (!b) return;
    select.value = b.dataset.star;
    paint();
  });
  picker.addEventListener("keydown", (e) => {
    const delta = { ArrowRight: 1, ArrowUp: 1, ArrowLeft: -1, ArrowDown: -1 }[e.key];
    if (!delta) return;
    e.preventDefault();
    select.value = String(Math.min(5, Math.max(1, Number(select.value) + delta)));
    paint();
    picker.querySelector(`[data-star="${select.value}"]`).focus();
  });
  select.addEventListener("change", paint);
  paint();
}

async function loadReviews() {
  const list = document.getElementById("reviewList");
  if (!list || !hotelId) return;
  loadReviewSummary();
  try {
    const res = await fetch(`/reviews/hotel/${encodeURIComponent(hotelId)}`);
    const rows = await res.json();
    if (!rows.length) {
      list.innerHTML = emptyHtml("fa-comments", "Chưa có đánh giá cho khách sạn này.");
      return;
    }
    list.innerHTML = rows
      .map(
        (r) => `
      <article class="review-card">
        <span class="avatar" aria-hidden="true">${escHtml(initialsOf(r.userName || "Khách"))}</span>
        <div>
          <div class="review-head">
            <strong>${escHtml(r.userName || "Khách")}</strong>
            ${starsHtml(r.stars)}
            ${r.createdAt ? `<time>${escHtml(formatDateVN(r.createdAt))}</time>` : ""}
          </div>
          <p>${escHtml(r.comment || "Chưa có nhận xét.")}</p>
        </div>
      </article>`,
      )
      .join("");
  } catch (e) {
    list.innerHTML = emptyHtml("fa-triangle-exclamation", e.message);
  }
}

async function loadReviewSummary() {
  const box = document.getElementById("reviewSummary");
  try {
    const res = await fetch(`/reviews/hotel/${encodeURIComponent(hotelId)}/summary`);
    if (!res.ok) throw new Error();
    const s = await res.json();
    const total = Number(s.totalReviews || 0);
    const avg = Number(s.averageStars || 0);
    document.getElementById("hotelRating").innerHTML = total
      ? `<span class="rating-chip"><i class="fa-solid fa-star" aria-hidden="true"></i> ${avg.toFixed(1)} (${total} đánh giá)</span>`
      : "";
    const dist = s.distribution || {};
    box.innerHTML = `
      <div class="score">${total ? avg.toFixed(1) : "--"}</div>
      ${starsHtml(Math.round(avg))}
      <p>${total ? `${total} đánh giá` : "Chưa có đánh giá"}</p>
      <ul class="dist">
        ${[5, 4, 3, 2, 1]
          .map((n) => {
            const c = Number(dist[n] || 0);
            const pct = total ? Math.round((c / total) * 100) : 0;
            return `<li><span>${n} sao</span><span class="bar"><span style="width:${pct}%"></span></span><span>${c}</span></li>`;
          })
          .join("")}
      </ul>`;
  } catch {
    box.innerHTML = `<p>Không tải được tổng hợp đánh giá.</p>`;
  }
}

async function submitReview() {
  const user = getCurrentUser();
  if (!user) {
    showToast("Vui lòng đăng nhập để đánh giá", "warning");
    return;
  }
  const stars = Number(document.getElementById("reviewStars").value || 5);
  const comment = document.getElementById("reviewComment").value.trim();
  const btn = document.getElementById("submitReview");
  setLoading(btn, true);
  try {
    const res = await fetch("/reviews", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ hotelId, userId: user.userId, userName: user.name || user.email, stars, comment }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.message || "Gửi đánh giá thất bại");
    showToast("Đã gửi đánh giá", "success");
    document.getElementById("reviewComment").value = "";
    document.getElementById("reviewFormBody").hidden = true;
    document.getElementById("reviewSent").hidden = false;
    loadReviews();
  } catch (e) {
    showToast(e.message, "error");
  } finally {
    setLoading(btn, false);
  }
}

function resetReviewForm() {
  document.getElementById("reviewSent").hidden = true;
  document.getElementById("reviewFormBody").hidden = false;
  document.getElementById("reviewComment").focus();
}

async function submitFeedback() {
  const user = getCurrentUser();
  if (!user) {
    showToast("Vui lòng đăng nhập để gửi góp ý", "warning");
    return;
  }
  const box = document.getElementById("feedbackContent");
  const content = box.value.trim();
  if (content.length < 5) {
    showToast("Góp ý quá ngắn (tối thiểu 5 ký tự)", "warning");
    box.focus();
    return;
  }
  const btn = document.querySelector("#feedbackBody .btn");
  setLoading(btn, true);
  try {
    const res = await fetch("/feedbacks", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ hotelId, userId: user.userId, userName: user.name || user.email, content }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.message || "Gửi góp ý thất bại");
    showToast("Đã gửi góp ý, cảm ơn bạn!", "success");
    box.value = "";
    document.getElementById("feedbackBody").hidden = true;
    document.getElementById("feedbackSent").hidden = false;
  } catch (e) {
    showToast(e.message, "error");
  } finally {
    setLoading(btn, false);
  }
}

function resetFeedbackForm() {
  document.getElementById("feedbackSent").hidden = true;
  document.getElementById("feedbackBody").hidden = false;
  document.getElementById("feedbackContent").focus();
}
