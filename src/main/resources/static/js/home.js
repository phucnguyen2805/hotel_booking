
document.addEventListener("DOMContentLoaded", () => {
  setupDateRange("homeCheckIn", "homeCheckOut");
  document.getElementById("homeSearch").addEventListener("submit", onHomeSearch);
  loadHomeData();
});

function setupDateRange(inId, outId) {
  const inEl = document.getElementById(inId);
  const outEl = document.getElementById(outId);
  const today = new Date();
  inEl.min = toISODate(today);
  outEl.min = toISODate(new Date(today.getTime() + 86400000));
  inEl.addEventListener("change", () => {
    if (!inEl.value) return;
    const next = new Date(inEl.value + "T00:00:00");
    next.setDate(next.getDate() + 1);
    outEl.min = toISODate(next);
    if (outEl.value && outEl.value <= inEl.value) outEl.value = "";
  });
}

function onHomeSearch(event) {
  event.preventDefault();
  const q = new URLSearchParams();
  const city = document.getElementById("homeCity").value.trim();
  const stars = document.getElementById("homeStars").value;
  const checkIn = document.getElementById("homeCheckIn").value;
  const checkOut = document.getElementById("homeCheckOut").value;
  if (checkIn && checkOut && checkOut <= checkIn) {
    showToast("Ngày trả phòng phải sau ngày nhận phòng.", "warning");
    return;
  }
  if (city) q.set("city", city);
  if (stars) q.set("minStars", stars);
  if (checkIn) q.set("checkIn", checkIn);
  if (checkOut) q.set("checkOut", checkOut);
  window.location.href = "/search.html" + (q.toString() ? "?" + q : "");
}

async function loadHomeData() {
  const grid = document.getElementById("featuredHotels");
  renderSkeletonCards(grid, 3);
  try {
    const [hotelsRes, topRes] = await Promise.all([fetch("/hotels/search"), fetch("/redis/leaderboard/top")]);
    if (!hotelsRes.ok) throw new Error("Không tải được danh sách khách sạn");
    const hotels = await hotelsRes.json();
    const top = topRes.ok ? await topRes.json() : { topHotels: [] };

    const cities = [...new Set(hotels.map((h) => h.city).filter(Boolean))].sort((a, b) => a.localeCompare(b, "vi"));
    document.getElementById("cityList").innerHTML = cities.map((c) => `<option value="${escHtml(c)}"></option>`).join("");
    document.getElementById("heroBadgeText").textContent = `${hotels.length} khách sạn tại ${cities.length} thành phố`;
    document.getElementById("heroBadge").hidden = false;

    const byId = new Map(hotels.map((h) => [String(h.hotelId), h]));
    const ranked = (top.topHotels || []).map((id) => byId.get(String(id))).filter(Boolean);
    const featured = (ranked.length ? ranked : hotels).slice(0, 3);
    if (!featured.length) {
      grid.innerHTML = `<div class="empty-state"><span class="empty-icon"><i class="fa-solid fa-hotel"></i></span><h3>Chưa có khách sạn</h3><p>Hệ thống chưa có dữ liệu khách sạn.</p></div>`;
      return;
    }
    const ratings = await loadRatings(featured.map((h) => h.hotelId));
    grid.innerHTML = featured.map((h) => hotelCardHtml(h, { rating: ratings[h.hotelId] })).join("");
  } catch (error) {
    grid.innerHTML = `<div class="empty-state"><span class="empty-icon"><i class="fa-solid fa-triangle-exclamation"></i></span><p>${escHtml(error.message)}</p></div>`;
  }
}
