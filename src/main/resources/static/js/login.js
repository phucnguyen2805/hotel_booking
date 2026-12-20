
const RESEND_SECONDS = 60;
let resendTimer = null;

function setAuthMessage(id, text, type) {
    const el = document.getElementById(id);
    if (!el) return;
    if (!text) {
        el.className = "auth-message";
        el.textContent = "";
        return;
    }
    const icon = type === "success" ? "fa-circle-check" : type === "info" ? "fa-circle-info" : "fa-triangle-exclamation";
    el.className = "auth-message alert alert-" + type;
    el.innerHTML = '<i class="fa-solid ' + icon + '" aria-hidden="true"></i><span></span>';
    el.querySelector("span").textContent = text;
}

function markInvalid(fieldId, invalid) {
    const field = document.getElementById(fieldId);
    if (!field) return;
    field.classList.toggle("invalid", invalid);
    const input = field.querySelector("input");
    if (input) input.setAttribute("aria-invalid", invalid ? "true" : "false");
}

async function login(event) {
    event.preventDefault();

    const email = document.getElementById("email").value.trim();
    const password = document.getElementById("password").value;
    const button = event.target.querySelector("button[type=submit]");

    setAuthMessage("loginMessage", "");
    markInvalid("emailField", false);
    markInvalid("passwordField", false);

    if (!email || !password) {
        markInvalid("emailField", !email);
        markInvalid("passwordField", !password);
        setAuthMessage("loginMessage", "Vui lòng nhập email và mật khẩu.", "error");
        return;
    }

    setLoading(button, true);
    try {
        const response = await fetch("/auth/login", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ email: email, password: password })
        });

        const result = await response.json().catch(() => ({}));

        if (!response.ok) {
            throw new Error(result.message || "Đăng nhập thất bại");
        }

        saveUser({
            userId: result.userId,
            role: result.role,
            token: result.token || "",
            email: email,
            name: result.name || email
        });

        setAuthMessage("loginMessage", "Đăng nhập thành công!", "success");

        setTimeout(function () {
            const next = new URLSearchParams(window.location.search).get("next");
            // chỉ cho phép quay lại đường dẫn nội bộ
            if (next && next.startsWith("/") && !next.startsWith("//") && !next.startsWith("/login.html")) {
                window.location.href = next;
            } else if (result.role === "ADMIN") {
                window.location.href = "/admin.html";
            } else {
                window.location.href = "/about.html";
            }
        }, 600);
    } catch (error) {
        console.error(error);
        markInvalid("passwordField", true);
        setAuthMessage("loginMessage", error.message, "error");
        setLoading(button, false);
    }
}

document.addEventListener("DOMContentLoaded", function () {
    const params = new URLSearchParams(window.location.search);
    if (params.get("expired") === "1") {
        setAuthMessage("loginMessage", "Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại.", "error");
    }
    if (params.get("forgot") === "1") {
        showForgotView();
    }
    setupOtpBoxes();
});

function showForgotView() {
    document.getElementById("loginView").hidden = true;
    document.getElementById("forgotBox").hidden = false;
    const email = document.getElementById("email").value.trim();
    if (email) document.getElementById("forgotEmail").value = email;
    document.getElementById("forgotEmail").focus();
}

function showLoginView() {
    document.getElementById("forgotBox").hidden = true;
    document.getElementById("loginView").hidden = false;
    document.getElementById("email").focus();
}

function toggleForgot(event) {
    event.preventDefault();
    if (document.getElementById("forgotBox").hidden) {
        showForgotView();
    } else {
        showLoginView();
    }
}

function setForgotMessage(text, ok) {
    setAuthMessage("forgotMessage", text, ok ? "success" : "error");
}

async function sendOtpRequest(email) {
    const response = await fetch("/auth/forgot-password", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email })
    });
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || "Không gửi được OTP");
    return result;
}

function showOtpStep(email) {
    document.getElementById("otpRequestForm").hidden = true;
    document.getElementById("resetForm").hidden = false;
    document.getElementById("otpSentTo").textContent = email;
    document.getElementById("forgotTitle").textContent = "Xác thực OTP";
    document.getElementById("forgotLead").textContent = "Nhập mã gồm 6 chữ số và mật khẩu mới để hoàn tất.";
    startResendCountdown();
    document.getElementById("otpCode").focus();
}

async function requestOtp(event) {
    event.preventDefault();
    const email = document.getElementById("forgotEmail").value.trim();
    if (!email) {
        setForgotMessage("Vui lòng nhập email đã đăng ký.", false);
        return;
    }
    const button = document.getElementById("otpBtn");
    setLoading(button, true);
    try {
        const result = await sendOtpRequest(email);
        showOtpStep(email);
        // Chế độ demo: hệ thống chưa gửi email nên hiển thị OTP do server trả về
        setForgotMessage(result.otp ? result.message + ". Mã demo: " + result.otp : result.message, true);
    } catch (error) {
        setForgotMessage(error.message, false);
    } finally {
        setLoading(button, false);
    }
}

async function resendOtp() {
    const email = document.getElementById("forgotEmail").value.trim();
    const button = document.getElementById("resendBtn");
    setLoading(button, true);
    try {
        const result = await sendOtpRequest(email);
        setForgotMessage(result.otp ? result.message + ". Mã demo: " + result.otp : result.message, true);
        startResendCountdown();
    } catch (error) {
        setForgotMessage(error.message, false);
        button.disabled = false;
    } finally {
        button.classList.remove("is-loading");
    }
}

function startResendCountdown() {
    const button = document.getElementById("resendBtn");
    const hint = document.getElementById("resendHint");
    let left = RESEND_SECONDS;
    clearInterval(resendTimer);
    button.disabled = true;
    const tick = () => {
        if (left <= 0) {
            clearInterval(resendTimer);
            hint.textContent = "Chưa nhận được mã?";
            button.disabled = false;
            return;
        }
        hint.textContent = "Có thể gửi lại mã sau 00:" + String(left).padStart(2, "0");
        left -= 1;
    };
    tick();
    resendTimer = setInterval(tick, 1000);
}

function setupOtpBoxes() {
    const input = document.getElementById("otpCode");
    const wrap = document.getElementById("otpWrap");
    if (!input || !wrap) return;
    const boxes = wrap.querySelectorAll(".otp-boxes span");

    const render = () => {
        const digits = input.value.replace(/\D/g, "").slice(0, 6);
        if (digits !== input.value) input.value = digits;
        boxes.forEach((box, i) => {
            box.textContent = digits[i] || "";
            box.classList.toggle("filled", i < digits.length);
            box.classList.toggle("active", i === Math.min(digits.length, 5));
        });
    };

    input.addEventListener("input", render);
    input.addEventListener("focus", () => wrap.classList.add("focused"));
    input.addEventListener("blur", () => wrap.classList.remove("focused"));
    // page.fill hoặc dán mã cũng phát sự kiện input nên các ô luôn đồng bộ
    render();
}

async function resetWithOtp(event) {
    event.preventDefault();
    const email = document.getElementById("forgotEmail").value.trim();
    const otp = document.getElementById("otpCode").value.trim();
    const newPassword = document.getElementById("newPassword").value;
    const button = event.target.querySelector("button[type=submit]");

    if (otp.length !== 6) {
        setForgotMessage("Mã OTP gồm 6 chữ số.", false);
        return;
    }
    if (newPassword.length < 6) {
        setForgotMessage("Mật khẩu mới cần tối thiểu 6 ký tự.", false);
        return;
    }

    setLoading(button, true);
    try {
        const response = await fetch("/auth/reset-password", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ email, otp, newPassword })
        });
        const result = await response.json().catch(() => ({}));
        if (!response.ok) throw new Error(result.message || "Đặt lại mật khẩu thất bại");

        clearInterval(resendTimer);
        document.getElementById("email").value = email;
        document.getElementById("password").value = "";
        document.getElementById("otpCode").value = "";
        document.getElementById("newPassword").value = "";
        document.getElementById("resetForm").hidden = true;
        document.getElementById("otpRequestForm").hidden = false;
        document.getElementById("forgotTitle").textContent = "Quên mật khẩu";
        document.getElementById("forgotLead").textContent = "Nhập email đã đăng ký, hệ thống sẽ tạo mã OTP gồm 6 chữ số để đặt lại mật khẩu.";
        setForgotMessage("", true);
        showLoginView();
        setAuthMessage("loginMessage", result.message || "Đặt lại mật khẩu thành công, vui lòng đăng nhập", "success");
    } catch (error) {
        setForgotMessage(error.message, false);
    } finally {
        setLoading(button, false);
    }
}
