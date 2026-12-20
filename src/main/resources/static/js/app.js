
const PRICE_NO_LIMIT = 5000000;
let lastHotels = [];
let lastRatings = {};

document.addEventListener("DOMContentLoaded", () => {
  const params = new URLSearchParams(window.location.search);
  if (params.get("denied") === "admin") {
    document.getElementById("deniedCard").hidden = false;
    document.getElementById("searchArea").hidden = true;
    return;
  }

  setupSearchDates();
  document.getElementById("searchForm").addEventListener("submit", (e) => {
    e.preventDefault();
    searchHotels();
  });
  document.getElementById("hotelSort").addEventListener("change", applyHotelSort);
  document.querySelectorAll('input[name="minStars"]').forEach((r) => r.addEventListener("change", searchHotels));
  const price = document.getElementById("maxPrice");
  price.addEventListener("input", updatePriceLabel);
  price.addEventListener("change", searchHotels);
  document.getElementById("resetFilters").addEventListener("click", resetFilters);

  if (params.get("city")) document.getElementById("city").value = params.get("city");
  if (params.get("roomType")) document.getElementById("roomType").value = params.get("roomType");
  if (params.get("checkIn")) document.getElementById("searchCheckIn").value = params.get("checkIn");
  if (params.get("checkOut")) document.getElementById("searchCheckOut").value = params.get("checkOut");
  const stars = params.get("minStars");
  if (stars) {
    const radio = document.querySelector(`input[name="minStars"][value="${CSS.escape(stars)}"]`);
    if (radio) radio.checked = true;
  }

  loadCities();
  if (["city", "minStars", "roomType", "checkIn"].some((k) => params.get(k))) searchHotels();
});

function setupSearchDates() {
  const inEl = document.getElementById("searchCheckIn");
  const outEl = document.getElementById("searchCheckOut");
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

async function loadCities() {
  try {
    const res = await fetch("/hotels/search");
    if (!res.ok) return;
    const hotels = await res.json();
    const cities = [...new Set(hotels.map((h) => h.city).filter(Boolean))].sort((a, b) => a.localeCompare(b, "vi"));
    document.getElementById("cityList").innerHTML = cities.map((c) => `<option value="${escHtml(c)}"></option>`).join("");
    document.getElementById("cityChips").innerHTML = cities
      .map((c) => `<button type="button" class="chip" data-city="${escHtml(c)}">${escHtml(c)}</button>`)
      .join("");
    document.getElementById("cityChips").addEventListener("click", (e) => {
      const chip = e.target.closest("[data-city]");
      if (!chip) return;
      document.getElementById("city").value = chip.dataset.city;
      searchHotels();
    });
  } catch {
    /* gợi ý thành phố không bắt buộc */
  }
}

function updatePriceLabel() {
  const value = Number(document.getElementById("maxPrice").value);
  document.getElementById("maxPriceLabel").textContent = value >= PRICE_NO_LIMIT ? "Không giới hạn" : formatVnd(value);
}

function resetFilters() {
  document.getElementById("maxPrice").value = PRICE_NO_LIMIT;
  updatePriceLabel();
  document.querySelector('input[name="minStars"][value=""]').checked = true;
  document.getElementById("roomType").value = "";
  searchHotels();
}

function currentQuery() {
  const city = document.getElementById("city").value.trim();
  const minStars = document.querySelector('input[name="minStars"]:checked')?.value || "";
  const maxPrice = Number(document.getElementById("maxPrice").value);
  const roomType = document.getElementById("roomType").value;
  const params = new URLSearchParams();
  if (city) params.append("city", city);
  if (minStars) params.append("minStars", minStars);
  if (maxPrice && maxPrice < PRICE_NO_LIMIT) params.append("maxPrice", String(maxPrice));
  if (roomType) params.append("roomType", roomType);
  return { params, city };
}

async function searchHotels() {
  const checkIn = document.getElementById("searchCheckIn").value;
  const checkOut = document.getElementById("searchCheckOut").value;
  if (checkIn && checkOut && checkOut <= checkIn) {
    showToast("Ngày trả phòng phải sau ngày nhận phòng.", "warning");
    return;
  }
  const { params, city } = currentQuery();
  const container = document.getElementById("hotelResults");
  const resultCount = document.getElementById("resultCount");

  document.getElementById("searchStart").hidden = true;
  document.getElementById("resultsLayout").hidden = false;
  document.getElementById("searchIntro").classList.remove("center");
  document.getElementById("resultTitle").textContent = city ? `Khách sạn tại ${city}` : "Tất cả khách sạn";
  renderSkeletonCards(container, 3);
  resultCount.textContent = "Đang tìm...";

  try {
    const response = await fetch("/hotels/search?" + params.toString());
    if (!response.ok) throw new Error("Không thể tìm khách sạn. Vui lòng thử lại.");
    const hotels = await response.json();
    lastHotels = Array.isArray(hotels) ? hotels : [];
    lastRatings = await loadRatings(lastHotels.map((h) => h.hotelId));
    applyHotelSort();
  } catch (error) {
    console.error(error);
    container.innerHTML = `<div class="empty-state"><span class="empty-icon"><i class="fa-solid fa-triangle-exclamation"></i></span><p>${escHtml(error.message)}</p></div>`;
    resultCount.textContent = "Lỗi";
    showToast(error.message, "error");
  }
}

function applyHotelSort() {
  const sort = document.getElementById("hotelSort").value;
  const hotels = [...lastHotels];
  const num = (v) => Number(v || 0);
  const byName = (a, b) => String(a.name || "").localeCompare(String(b.name || ""), "vi");
  if (sort === "price_asc") hotels.sort((a, b) => num(a.minPrice) - num(b.minPrice));
  else if (sort === "price_desc") hotels.sort((a, b) => num(b.minPrice) - num(a.minPrice));
  else if (sort === "stars_desc") hotels.sort((a, b) => num(b.stars) - num(a.stars));
  else if (sort === "stars_asc") hotels.sort((a, b) => num(a.stars) - num(b.stars));
  else if (sort === "name_asc") hotels.sort(byName);
  else if (sort === "name_desc") hotels.sort((a, b) => byName(b, a));
  displayHotels(hotels);
}

function displayHotels(hotels) {
  const container = document.getElementById("hotelResults");
  document.getElementById("resultCount").textContent = `${hotels.length} khách sạn phù hợp`;
  if (!hotels.length) {
    container.innerHTML = `
      <div class="empty-state">
        <span class="empty-icon"><i class="fa-solid fa-magnifying-glass"></i></span>
        <h3>Không tìm thấy khách sạn phù hợp</h3>
        <p>Hãy thử thành phố khác hoặc nới rộng bộ lọc giá, hạng sao.</p>
      </div>`;
    return;
  }
  const checkIn = document.getElementById("searchCheckIn").value;
  const checkOut = document.getElementById("searchCheckOut").value;
  const query = checkIn && checkOut ? `&checkIn=${checkIn}&checkOut=${checkOut}` : "";
  container.innerHTML = hotels.map((h) => hotelCardHtml(h, { rating: lastRatings[h.hotelId], query })).join("");
}

function viewHotel(hotelId) {
  window.location.href = `/hotel.html?id=${encodeURIComponent(hotelId)}`;
}
