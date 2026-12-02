(() => {
    const root = document.getElementById("progress");
    if (!root) return;
    const url = root.dataset.statusUrl;
    const interval = 3000;

    const el = (tag, className, text) => {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text) node.textContent = text;
        return node;
    };

    const columnOf = (title, items) => {
        const column = el("div", "live-col");
        const list = el("ul", "live-list");
        items.forEach((item) => list.append(item));
        column.append(el("h3", "live-title", title), list);
        return column;
    };

    const liveOf = (live) => {
        const box = el("div", "live");
        const pages = live.recentPages.map((page) => el("li", "live-page", page));
        const alerts = live.alerts.map((alert) => {
            const item = el("li", "live-alert");
            item.append(
                el("span", "badge " + alert.badge, alert.riskLabel),
                el("span", "live-name", alert.name),
                el("span", "live-count", alert.count + "건"),
            );
            return item;
        });
        box.append(
            columnOf("연 페이지 " + live.pagesOpened + "개", pages),
            columnOf("찾은 문제 " + live.alerts.length + "종", alerts),
        );
        return box;
    };

    const panelOf = (panel) => {
        const box = el("div", "progress-panel");
        const head = el("div", "progress-head");
        head.append(el("strong", null, panel.title));
        if (panel.note) head.append(el("span", "progress-note", panel.note));
        const steps = el("ol", "steps");
        let current = null;
        panel.steps.forEach((step) => {
            const item = el("li", "step is-" + step.state);
            if (step.state === "current") {
                item.setAttribute("aria-current", "step");
                current = step;
            }
            const dot = el("span", "dot");
            dot.setAttribute("aria-hidden", "true");
            item.append(dot, el("span", "step-label", step.label));
            if (step.detail) item.append(el("span", "step-detail", step.detail));
            steps.append(item);
        });
        box.append(head, steps);
        if (current) box.append(el("p", "step-desc", current.description));
        if (panel.live) box.append(liveOf(panel.live));
        return box;
    };

    const render = (status) => {
        root.querySelectorAll(".progress-panel").forEach((node) => node.remove());
        const anchor = root.querySelector("noscript");
        status.panels.forEach((panel) => root.insertBefore(panelOf(panel), anchor));
    };

    const poll = () => {
        fetch(url, { headers: { Accept: "application/json" } })
            .then((response) => (response.ok ? response.json() : null))
            .then((status) => {
                if (status && !status.running) {
                    window.location.reload();
                    return;
                }
                if (status) render(status);
                setTimeout(poll, interval);
            })
            .catch(() => setTimeout(poll, interval));
    };

    setTimeout(poll, interval);
})();
