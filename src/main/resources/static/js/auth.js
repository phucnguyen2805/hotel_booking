// Cần nạp ui.js trước tệp này.

const AUTH_KEY = "hotelBookingUser";

function saveUser(user) {
  localStorage.setItem(AUTH_KEY, JSON.stringify(user));
}

function getCurrentUser() {
  const data = localStorage.getItem(AUTH_KEY);
  if (!data) return null;
  try {
    return JSON.parse(data);
  } catch (error) {
    console.error("Lỗi đọc tài khoản:", error);
    return null;
  }
}

function isLoggedIn() {
  return getCurrentUser() !== null;
}

function getCurrentUserId() {
  const user = getCurrentUser();
  return user ? user.userId : null;
}

function logout() {
  localStorage.removeItem(AUTH_KEY);
  window.location.href = "/login.html";
}

function requireLogin() {
  if (!isLoggedIn()) {
    showToast("Vui lòng đăng nhập để sử dụng chức năng này.", "warning");
    setTimeout(function () {
      const back = encodeURIComponent(window.location.pathname + window.location.search);
      window.location.href = "/login.html?next=" + back;
    }, 800);
    return false;
  }
  return true;
}

function getToken() {
  const user = getCurrentUser();
  return user && user.token ? user.token : localStorage.getItem("token");
}

function renderHeader() {
  const header = document.querySelector("header.site-header");
  if (!header || header.dataset.rendered) return;
  header.dataset.rendered = "1";
  const active = header.dataset.nav || "";
  const nav = [
    { key: "home", href: "/about.html", text: "Trang chủ" },
    { key: "hotels", href: "/search.html", text: "Khách sạn" },
    { key: "account", href: "/user.html", text: "Tài khoản", id: "accountLink" },
    { key: "admin", href: "/admin.html", text: "Quản trị", id: "adminLink" },
  ];
  header.insertAdjacentHTML(
    "beforebegin",
    '<a class="skip-link" href="#main">Bỏ qua đến nội dung chính</a>',
  );
  header.innerHTML = `
    <div class="header-inner">
      <a class="brand" href="/about.html" aria-label="Hotel Booking, trang chủ">
        <span class="brand-mark" aria-hidden="true"><i class="fa-solid fa-bed"></i></span><span>Hotel Booking</span>
      </a>
      <nav class="main-nav" id="mainNav" aria-label="Điều hướng chính">
        ${nav
          .map(
            (n) =>
              `<a href="${n.href}"${n.id ? ` id="${n.id}"` : ""} class="${n.key === active ? "active" : ""}"${n.key === active ? ' aria-current="page"' : ""}>${n.text}</a>`,
          )
          .join("")}
      </nav>
      <div class="header-actions">
        <a class="icon-btn" id="favoriteShortcut" href="/user.html?tab=favorites" aria-label="Khách sạn yêu thích" title="Khách sạn yêu thích"><i class="fa-regular fa-heart" aria-hidden="true"></i></a>
        <a id="loginLink" class="btn btn-primary btn-sm" href="/login.html">Đăng nhập</a>
        <div class="user-menu" id="userMenu" hidden>
          <button type="button" class="user-trigger" id="userTrigger" aria-haspopup="menu" aria-expanded="false" aria-controls="userDropdown">
            <span class="avatar" id="userAvatar" aria-hidden="true"></span>
            <span id="userInfo" class="user-name"></span>
            <i class="fa-solid fa-chevron-down" aria-hidden="true"></i>
          </button>
          <div class="dropdown" id="userDropdown" role="menu">
            <div class="dropdown-head"><strong id="menuName"></strong><span id="menuEmail"></span></div>
            <a href="/user.html" role="menuitem"><i class="fa-regular fa-user" aria-hidden="true"></i>Tài khoản của tôi</a>
            <a href="/user.html?tab=history" role="menuitem"><i class="fa-regular fa-calendar-check" aria-hidden="true"></i>Lịch sử đặt phòng</a>
            <a href="/admin.html" role="menuitem" id="menuAdmin" hidden><i class="fa-solid fa-gauge" aria-hidden="true"></i>Trang quản trị</a>
            <button type="button" role="menuitem" id="logoutButton" class="danger-item" onclick="logout()"><i class="fa-solid fa-arrow-right-from-bracket" aria-hidden="true"></i>Đăng xuất</button>
          </div>
        </div>
        <button type="button" class="icon-btn nav-toggle" id="navToggle" aria-label="Mở menu" aria-controls="mainNav" aria-expanded="false"><i class="fa-solid fa-bars" aria-hidden="true"></i></button>
      </div>
    </div>`;
  setupHeaderInteractions();
}

function renderFooter() {
  const footer = document.querySelector("footer.site-footer");
  if (!footer || footer.dataset.rendered) return;
  footer.dataset.rendered = "1";
  footer.innerHTML = `
    <div class="footer-inner">
      <a class="brand" href="/about.html" aria-label="Hotel Booking, trang chủ"><span class="brand-mark" aria-hidden="true"><i class="fa-solid fa-bed"></i></span><span>Hotel Booking</span></a>
      <nav class="footer-links" aria-label="Liên kết chân trang">
        <a href="/about.html">Trang chủ</a>
        <a href="/search.html">Khách sạn</a>
        <a href="/user.html">Tài khoản</a>
      </nav>
      <p>&copy; 2026 Hotel Booking. Tất cả quyền được bảo lưu.</p>
    </div>`;
}

function setupHeaderInteractions() {
  const trigger = document.getElementById("userTrigger");
  const dropdown = document.getElementById("userDropdown");
  const setMenu = (open) => {
    dropdown.classList.toggle("open", open);
    trigger.setAttribute("aria-expanded", open ? "true" : "false");
  };
  trigger.addEventListener("click", (e) => {
    e.stopPropagation();
    setMenu(!dropdown.classList.contains("open"));
  });
  document.addEventListener("click", (e) => {
    if (!e.target.closest("#userMenu")) setMenu(false);
  });
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && dropdown.classList.contains("open")) {
      setMenu(false);
      trigger.focus();
    }
  });

  const toggle = document.getElementById("navToggle");
  const nav = document.getElementById("mainNav");
  toggle.addEventListener("click", () => {
    const open = !nav.classList.contains("open");
    nav.classList.toggle("open", open);
    toggle.setAttribute("aria-expanded", open ? "true" : "false");
    toggle.setAttribute("aria-label", open ? "Đóng menu" : "Mở menu");
    toggle.querySelector("i").className = open ? "fa-solid fa-xmark" : "fa-solid fa-bars";
  });
}

function updateAuthUI() {
  const user = getCurrentUser();
  const show = (id, visible) => {
    const el = document.getElementById(id);
    if (el) el.hidden = !visible;
  };
  show("accountLink", !!user);
  show("adminLink", !!user && user.role === "ADMIN");
  show("menuAdmin", !!user && user.role === "ADMIN");
  show("loginLink", !user);
  show("userMenu", !!user);
  if (user) {
    const name = user.name || user.email || user.userId;
    const set = (id, text) => {
      const el = document.getElementById(id);
      if (el) el.textContent = text;
    };
    set("userInfo", name);
    set("menuName", name);
    set("menuEmail", user.email || "");
    set("userAvatar", initialsOf(name));
  }
}

renderHeader();
renderFooter();
updateAuthUI();

if ("serviceWorker" in navigator) {
  window.addEventListener("load", function () {
    navigator.serviceWorker.register("/sw.js?v=11").catch(function () {});
  });
}

(function installAuthFetch() {
  if (window.__authFetchInstalled) return;
  window.__authFetchInstalled = true;
  const originalFetch = window.fetch.bind(window);

  function isSameOrigin(url) {
    if (typeof url !== "string") return false;
    if (url.startsWith("/") && !url.startsWith("//")) return true;
    return url.startsWith(window.location.origin + "/");
  }

  window.fetch = function (input, init) {
    const url = typeof input === "string" ? input : (input && input.url) || "";
    let options = init || {};
    if (isSameOrigin(url)) {
      const token = getToken();
      if (token) {
        const headers = new Headers(options.headers || (typeof input !== "string" && input.headers) || undefined);
        if (!headers.has("Authorization")) headers.set("Authorization", "Bearer " + token);
        options = { ...options, headers };
      }
    }
    return originalFetch(input, options).then(function (response) {
      const onAuthPage = /\/(login|register)\.html$/.test(window.location.pathname);
      if (response.status === 401 && isSameOrigin(url) && !url.startsWith("/auth/") && !onAuthPage && getCurrentUser()) {
        localStorage.removeItem(AUTH_KEY);
        const back = encodeURIComponent(window.location.pathname + window.location.search);
        window.location.href = "/login.html?expired=1&next=" + back;
      }
      return response;
    });
  };
})();
