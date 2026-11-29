function openCalendarFeed() {
    document.getElementById("subscriptions_calendar").classList.add("is-open");
}

(() => {
    const modal = document.getElementById("subscriptions_calendar");
    const output = document.getElementById("iCalendarUrl");
    const status = modal.querySelector("[data-feed-status]");
    const copy = modal.querySelector("[data-feed-copy]");
    const create = modal.querySelector("[data-feed-create]");
    const revoke = modal.querySelector("[data-feed-revoke]");
    async function update(action) {
        create.disabled = revoke.disabled = true;
        status.textContent = "";
        try {
            const response = await fetch(new URL("calendar-feed-token.php", location.href), {
                method: "POST", credentials: "same-origin", cache: "no-store",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ action, csrf: modal.dataset.feedCsrf }),
            });
            const result = await response.json();
            if (!response.ok || !result.ok) throw new Error("Calendar credential action failed");
            if (action === "create") {
                const feed = new URL("calendar-feed.php", location.href);
                feed.searchParams.set("token", result.token);
                output.value = feed.href;
                copy.disabled = false;
                status.textContent = "只读链接已生成，之前生成的链接已失效。";
            } else {
                output.value = "";
                copy.disabled = true;
                status.textContent = "已撤销日历链接。";
            }
        } catch {
            status.textContent = "无法更新日历链接，请刷新后重试。";
        } finally {
            create.disabled = revoke.disabled = false;
        }
    }
    create.addEventListener("click", () => update("create"));
    revoke.addEventListener("click", () => update("revoke"));
    copy.addEventListener("click", async () => {
        try {
            await navigator.clipboard.writeText(output.value);
            status.textContent = "已复制日历链接。";
        } catch {
            output.select();
            status.textContent = "请手动复制选中的链接。";
        }
    });
})();
