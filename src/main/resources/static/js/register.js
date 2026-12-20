
function setRegisterMessage(id, text, type) {
    const el = document.getElementById(id);
    if (!text) {
        el.className = "auth-message";
        el.textContent = "";
        return;
    }
    const icon = type === "success" ? "fa-circle-check" : "fa-triangle-exclamation";
    el.className = "auth-message alert alert-" + type;
    el.innerHTML = '<i class="fa-solid ' + icon + '" aria-hidden="true"></i><span></span>';
    el.querySelector("span").textContent = text;
}

function setFieldInvalid(fieldId, invalid) {
    const field = document.getElementById(fieldId);
    field.classList.toggle("invalid", invalid);
    field.querySelector("input").setAttribute("aria-invalid", invalid ? "true" : "false");
}

function validateRegisterForm(name, email, password, confirm) {
    const errors = [];
    setFieldInvalid("nameField", !name);
    if (!name) errors.push("Vui lòng nhập họ và tên.");

    const emailOk = /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email);
    setFieldInvalid("emailField", !emailOk);
    if (!emailOk) errors.push("Email không hợp lệ.");

    setFieldInvalid("passwordField", password.length < 6);
    if (password.length < 6) errors.push("Mật khẩu cần tối thiểu 6 ký tự.");

    const confirmOk = password === confirm;
    setFieldInvalid("confirmField", !confirmOk);
    if (!confirmOk) errors.push("Mật khẩu xác nhận không khớp.");

    return errors;
}

async function register(event) {
    event.preventDefault();

    const name = document.getElementById("name").value.trim();
    const email = document.getElementById("email").value.trim();
    const password = document.getElementById("password").value;
    const confirm = document.getElementById("confirmPassword").value;
    const button = event.target.querySelector("button[type=submit]");

    setRegisterMessage("registerMessage", "");
    setRegisterMessage("emailError", "");

    const errors = validateRegisterForm(name, email, password, confirm);
    if (errors.length) {
        setRegisterMessage("registerMessage", errors[0], "error");
        return;
    }

    setLoading(button, true);
    try {
        const response = await fetch("/auth/register", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ name: name, email: email, password: password })
        });

        const result = await response.json().catch(() => ({}));

        if (!response.ok) {
            const error = new Error(result.message || "Đăng ký thất bại");
            error.status = response.status;
            throw error;
        }

        setRegisterMessage("registerMessage",
            "Đăng ký thành công! Mã khách hàng: " + (result.userId || "đã tạo") + ". Đang chuyển đến trang đăng nhập.", "success");

        setTimeout(function () {
            window.location.href = "/login.html";
        }, 1200);
    } catch (error) {
        console.error(error);
        setLoading(button, false);
        if (error.status === 409) {
            // 409: email đã được đăng ký
            setFieldInvalid("emailField", true);
            setRegisterMessage("emailError", error.message + ". Vui lòng dùng địa chỉ khác.", "error");
            document.getElementById("email").focus();
        } else {
            setRegisterMessage("registerMessage", error.message, "error");
        }
    }
}
