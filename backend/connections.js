const form = document.getElementById("owner-login");
const status = document.getElementById("connections-status");
const list = document.getElementById("connections-list");

async function refreshConnections() {
    const response = await fetch("oauth-clients", { cache: "no-store" });
    if (response.status === 401) {
        form.hidden = false;
        list.replaceChildren();
        status.textContent = "请用 Wallos 所有者账号登录。";
        return;
    }
    if (!response.ok) throw new Error("Failed to read connections");
    form.hidden = true;
    const { items } = await response.json();
    status.textContent = items.length ? "" : "当前没有已授权的 AI 连接器。";
    list.replaceChildren(...items.map(item => {
        const row = document.createElement("li");
        const button = document.createElement("button");
        row.textContent = item.client_name;
        button.textContent = "撤销";
        button.addEventListener("click", async () => {
            if (!window.confirm(`撤销「${item.client_name}」的访问权限？`)) return;
            button.disabled = true;
            try {
                const result = await fetch("oauth-clients/" + encodeURIComponent(item.client_id), {
                    method: "DELETE", cache: "no-store",
                });
                if (!result.ok && result.status !== 404) throw new Error("Failed to revoke connection");
                await refreshConnections();
                status.textContent = "已撤销访问权限。";
            } catch {
                status.textContent = "撤销失败，请刷新后重试。";
            } finally {
                button.disabled = false;
            }
        });
        row.append(button);
        return row;
    }));
}

form.addEventListener("submit", async event => {
    event.preventDefault();
    const button = form.querySelector("button");
    button.disabled = true;
    try {
        const response = await fetch("login", {
            method: "POST", cache: "no-store",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(Object.fromEntries(new FormData(form))),
        });
        if (response.status === 429) {
            status.textContent = "尝试次数过多，请稍后再试。";
        } else if (response.status === 401) {
            status.textContent = "Wallos 用户名或密码错误。";
        } else if (!response.ok) {
            status.textContent = "暂时无法登录。";
        } else {
            form.reset();
            await refreshConnections();
        }
    } catch {
        status.textContent = "无法连接，请重试。";
    } finally {
        button.disabled = false;
    }
});

refreshConnections().catch(() => {
    status.textContent = "无法读取连接器，请刷新后重试。";
});
