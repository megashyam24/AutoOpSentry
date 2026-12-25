// AutoOps Sentinel operations dashboard.
// Everything that comes from the API is inserted with textContent, never as HTML.

(function () {
    "use strict";

    const S = window.Sentinel;
    const { api, icon, el, number, percent, duration, relativeTime, dateTime, humanize } = S;
    const $ = (id) => document.getElementById(id);
    const SVG = "http://www.w3.org/2000/svg";

    const DATA_EVERY_MS = 10000;
    const STATUS_EVERY_MS = 20000;
    const PAGE_SIZE = 12;
    const TZ = Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC";

    const state = {
        view: "overview",
        segment: "",
        workflow: "",
        severity: "",
        page: 0,
        stats: null,
        lastUpdated: null,
        openId: null,
        openIncident: null,
    };

    // ---------------------------------------------------------------- vocabulary

    const STATUS = {
        RECOVERED: { tone: "good", icon: "check-circle", label: "Auto-fixed" },
        RESOLVED: { tone: "neutral", icon: "check", label: "Resolved" },
        ESCALATED: { tone: "serious", icon: "alert", label: "Needs attention" },
        NOTIFY_FAILED: { tone: "critical", icon: "x-circle", label: "Delivery failed" },
        RETRY_REQUESTED: { tone: "active", icon: "loader", label: "Auto-fixing" },
        RETRY_STALE: { tone: "warning", icon: "alert", label: "Retry unconfirmed" },
        RETRY_SCHEDULED: { tone: "active", icon: "clock", label: "Retry scheduled" },
        ANALYZING: { tone: "active", icon: "loader", label: "Analyzing" },
        RECEIVED: { tone: "active", icon: "loader", label: "Analyzing" },
    };

    /** A retry n8n never reported back on within this time is shown as unconfirmed, not spinning forever. */
    const RETRY_STALE_MS = 10 * 60 * 1000;

    function displayStatus(incident) {
        // Decided to retry; the backend waits a few seconds before asking n8n, so a short outage can clear.
        if (incident.status === "ANALYZING" && incident.action === "RETRY") return "RETRY_SCHEDULED";
        if (incident.status === "RETRY_REQUESTED") {
            const since = Date.parse(incident.notifiedAt || incident.updatedAt || incident.receivedAt);
            if (Date.now() - since > RETRY_STALE_MS) return "RETRY_STALE";
        }
        return incident.status;
    }

    const TRANSIENT = new Set(["NETWORK", "TIMEOUT", "RATE_LIMIT", "EXTERNAL_SERVICE"]);

    const SYSTEM_ICON = { backend: "shield", kafka: "server", ai: "sparkles", n8n: "zap" };
    const SYSTEM_STATE = {
        UP: { tone: "good", icon: "check-circle", label: "Operational", dot: "good" },
        DEGRADED: { tone: "warning", icon: "alert", label: "Degraded", dot: "warning" },
        DOWN: { tone: "critical", icon: "x-circle", label: "Down", dot: "critical" },
    };

    function statusChip(status) {
        const s = STATUS[status] || { tone: "neutral", icon: "clock", label: humanize(status) };
        const chip = el("span", "status " + s.tone);
        chip.append(icon(s.icon), document.createTextNode(s.label));
        return chip;
    }

    function sevChip(severity) {
        return severity ? el("span", "sev " + severity, humanize(severity)) : el("span", "faint", "-");
    }

    function chip(text, iconName) {
        const c = el("span", "chip");
        if (iconName) c.append(icon(iconName));
        c.append(document.createTextNode(text));
        return c;
    }

    function setText(id, text) {
        $(id).textContent = text;
    }

    // ---------------------------------------------------------------- routing

    function route() {
        const hash = location.hash.replace(/^#/, "");
        const incident = hash.match(/^incident\/(\d+)$/);
        const view = incident || hash === "incidents" ? "incidents" : "overview";

        if (view !== state.view) {
            state.view = view;
            document.querySelectorAll("[data-view]").forEach((section) => {
                section.hidden = section.dataset.view !== view;
            });
            document.querySelectorAll("[data-view-link]").forEach((link) => {
                if (link.dataset.viewLink === view) link.setAttribute("aria-current", "page");
                else link.removeAttribute("aria-current");
            });
            window.scrollTo({ top: 0 });
        }
        if (view === "incidents") loadIncidents();
        if (view === "overview") requestAnimationFrame(drawCharts);

        if (incident) openDrawer(Number(incident[1]));
        else if (state.openId !== null) closeDrawer(false);
    }

    // ---------------------------------------------------------------- data loading

    async function refresh() {
        let stats, latest;
        try {
            [stats, latest] = await Promise.all([
                api("/api/incidents/stats?tz=" + encodeURIComponent(TZ)),
                api("/api/incidents?page=0&size=5"),
            ]);
        } catch (error) {
            setText("api-url", S.API);
            $("offline").hidden = false;
            renderUpdated();
            return;
        }
        state.stats = stats;
        state.lastUpdated = Date.now();
        $("offline").hidden = true;
        renderUpdated();
        try {
            renderStats(stats);
            renderActivity(latest.content || []);
        } catch (error) {
            console.error("Dashboard render failed", error);
        }
        if (state.view === "incidents") loadIncidents();
        if (state.openId !== null) refreshDrawer();
    }

    async function refreshSystem() {
        try {
            renderSystem(await api("/api/system/status"));
        } catch (_) {
            renderSystem({
                checkedAt: new Date().toISOString(),
                overall: "DOWN",
                components: [{ id: "backend", name: "Sentinel backend", state: "DOWN", detail: "Unreachable from this browser" }],
            });
        }
    }

    function renderUpdated() {
        const label = $("updated");
        label.replaceChildren();
        if (!state.lastUpdated) {
            label.textContent = $("offline").hidden ? "Loading…" : "Waiting for the backend…";
            return;
        }
        const live = el("span", "dot good live");
        label.append(live, document.createTextNode(" Live · updated " + relativeTime(new Date(state.lastUpdated).toISOString())));
    }

    // ---------------------------------------------------------------- overview: KPIs + flow

    function renderStats(stats) {
        const byStatus = stats.byStatus || {};
        const fix = stats.autoFix || {};
        const attention = stats.needsAttention || 0;

        // Hero
        const hero = $("hero");
        hero.classList.toggle("attention", attention > 0);
        hero.classList.toggle("clear", attention === 0);
        $("hero-icon").replaceChildren(icon(attention > 0 ? "alert" : "check-circle"));
        setText("hero-value", attention > 0 ? number(attention) : "All clear");
        if (attention > 0) {
            const failed = byStatus.NOTIFY_FAILED || 0;
            const unconfirmed = stats.retriesUnconfirmed || 0;
            const extras = [
                failed ? `${failed} alert${failed === 1 ? "" : "s"} not delivered` : null,
                unconfirmed ? `${unconfirmed} retr${unconfirmed === 1 ? "y" : "ies"} with no result` : null,
            ].filter(Boolean);
            setText("hero-text", (attention === 1 ? "failure Sentinel" : "failures Sentinel") +
                " couldn't fix safely on its own" + (extras.length ? " · " + extras.join(" · ") : ""));
        } else {
            setText("hero-text", stats.total
                ? "Nothing is waiting for you. Every failure so far was fixed or resolved."
                : "No failures yet. Sentinel is watching your n8n workflows.");
        }
        $("hero-cta").hidden = attention === 0;
        if (attention === 0) $("hero-list").replaceChildren();
        else loadAttentionBreakdown();

        const nav = $("nav-attention");
        nav.hidden = attention === 0;
        nav.textContent = number(attention);
        document.querySelectorAll('[data-seg-count="attention"]').forEach((c) => {
            c.textContent = attention ? number(attention) : "";
        });
        document.title = (attention ? `(${attention}) ` : "") + "AutoOps Sentinel · Operations";

        // KPI tiles
        setText("kpi-fixed", number(fix.recovered || 0));
        setText("kpi-fixed-foot", fix.attempted
            ? `of ${number(fix.attempted)} automatic ${fix.attempted === 1 ? "retry" : "retries"} · no person needed`
            : "No automatic retries yet");

        setText("kpi-rate", fix.successRate === null || fix.successRate === undefined ? "-" : percent(fix.successRate));
        const meter = $("kpi-rate-meter");
        const rate = fix.successRate || 0;
        meter.firstElementChild.style.width = Math.round(rate * 100) + "%";
        meter.classList.toggle("low", fix.successRate !== null && fix.successRate !== undefined && rate < 0.6);
        meter.setAttribute("aria-label", "Auto-fix success rate " + percent(fix.successRate));

        setText("kpi-mttr", duration(fix.avgRecoverySeconds));
        setText("kpi-24h", number(stats.last24h || 0));
        setText("kpi-24h-foot", `in the last 24 hours · ${number(stats.total || 0)} all time`);

        // Flow
        const src = stats.byAnalysisSource || {};
        const ai = src.AI || 0, rules = src.RULES || 0;
        const flow = (key, value) => {
            const node = document.querySelector(`[data-flow="${key}"]`);
            if (node) node.textContent = value;
        };
        flow("detected", number(stats.total || 0));
        flow("diagnosed", number(ai + rules));
        flow("diagnosed-note", `AI ${number(ai)} · built-in rules ${number(rules)}`);
        flow("retried", number(fix.attempted || 0));
        flow("recovered", number(byStatus.RECOVERED || 0));
        flow("person", number((byStatus.ESCALATED || 0) + (byStatus.RESOLVED || 0) + (byStatus.NOTIFY_FAILED || 0)));

        drawCharts();
    }

    /** The workflows behind the "needs your attention" number, most affected first. */
    async function loadAttentionBreakdown() {
        try {
            const page = await api("/api/incidents?attention=true&size=100");
            const counts = new Map();
            for (const i of page.content || []) counts.set(i.workflow, (counts.get(i.workflow) || 0) + 1);
            const top = [...counts.entries()].sort((a, b) => b[1] - a[1]);
            const list = $("hero-list");
            list.replaceChildren();
            top.slice(0, 3).forEach(([workflow, count]) => {
                const li = el("li");
                li.append(el("span", "name", workflow), el("span", "num", count + (count === 1 ? " failure" : " failures")));
                list.append(li);
            });
            if (top.length > 3) {
                const rest = top.slice(3).reduce((sum, [, c]) => sum + c, 0);
                const li = el("li");
                li.append(el("span", "name faint", `${top.length - 3} more workflow${top.length - 3 === 1 ? "" : "s"}`),
                    el("span", "num", rest + (rest === 1 ? " failure" : " failures")));
                list.append(li);
            }
        } catch (_) { /* keep the last list */ }
    }

    // ---------------------------------------------------------------- charts

    const tooltip = $("tooltip");

    function svgEl(tag, attrs, className) {
        const node = document.createElementNS(SVG, tag);
        for (const [k, v] of Object.entries(attrs || {})) node.setAttribute(k, v);
        if (className) node.setAttribute("class", className);
        return node;
    }

    function svgText(x, y, text, className, anchor) {
        const t = svgEl("text", { x, y, "text-anchor": anchor || "start" }, className);
        t.textContent = text;
        return t;
    }

    /** Path for a bar whose data end (top or right) has rounded corners and whose base is square. */
    function barPath(x, y, w, h, r, horizontal) {
        r = Math.max(0, Math.min(r, horizontal ? w : h, horizontal ? h / 2 : w / 2));
        if (horizontal) {
            return `M${x},${y} H${x + w - r} Q${x + w},${y} ${x + w},${y + r} V${y + h - r} Q${x + w},${y + h} ${x + w - r},${y + h} H${x} Z`;
        }
        return `M${x},${y + h} V${y + r} Q${x},${y} ${x + r},${y} H${x + w - r} Q${x + w},${y} ${x + w},${y + r} V${y + h} Z`;
    }

    /** Integer axis for counts: about four steps of 1, 2, 5, 10, 20, 50… */
    function countAxis(max) {
        const raw = Math.max(1, Math.ceil(max / 4));
        const pow = Math.pow(10, Math.floor(Math.log10(raw)));
        const step = [1, 2, 5, 10].map((f) => f * pow).find((v) => v >= raw);
        return { step, top: Math.max(step, Math.ceil(max / step) * step) };
    }

    function showTooltip(event, title, rows) {
        tooltip.replaceChildren(el("div", "tooltip-title", title));
        for (const row of rows) {
            const line = el("div", "tooltip-row");
            if (row.swatch) line.append(el("span", "swatch " + row.swatch));
            line.append(el("span", null, row.label), el("strong", null, row.value));
            tooltip.append(line);
        }
        tooltip.hidden = false;
        const pad = 14;
        const rect = tooltip.getBoundingClientRect();
        let x = event.clientX + pad, y = event.clientY + pad;
        if (x + rect.width > window.innerWidth - 8) x = event.clientX - rect.width - pad;
        if (y + rect.height > window.innerHeight - 8) y = event.clientY - rect.height - pad;
        tooltip.style.left = x + "px";
        tooltip.style.top = y + "px";
    }

    function hideTooltip() {
        tooltip.hidden = true;
    }

    function drawCharts() {
        if (!state.stats || state.view !== "overview") return;
        drawTrend(state.stats.trend || []);
        drawCategories(state.stats.byCategory || {});
    }

    const SERIES = [
        { key: "autoFixed", label: "Fixed automatically", cls: "s1" },
        { key: "neededPerson", label: "Needed a person", cls: "s2" },
        { key: "inProgress", label: "In progress", cls: "s3" },
    ];

    function dayLabel(iso, long) {
        const [y, m, d] = iso.split("-").map(Number);
        return new Date(y, m - 1, d).toLocaleDateString(undefined,
            long ? { weekday: "short", month: "short", day: "numeric" } : { month: "short", day: "numeric" });
    }

    function drawTrend(trend) {
        const host = $("trend-chart");
        const width = Math.max(280, host.clientWidth || 560);
        const height = 220;
        const m = { top: 10, right: 6, bottom: 26, left: 30 };
        const plotW = width - m.left - m.right;
        const plotH = height - m.top - m.bottom;

        const totals = trend.map((d) => SERIES.reduce((sum, s) => sum + (d[s.key] || 0), 0));
        const max = Math.max(0, ...totals);
        const sum = totals.reduce((a, b) => a + b, 0);
        const fixed = trend.reduce((a, d) => a + (d.autoFixed || 0), 0);
        setText("trend-sub", sum
            ? `${number(sum)} failure${sum === 1 ? "" : "s"} in the last 14 days · ${number(fixed)} fixed automatically`
            : "Last 14 days, by outcome");
        if (!trend.length || max === 0) {
            host.replaceChildren(el("div", "chart-empty", "No failures in the last 14 days. Quiet is good."));
            renderTrendTable(trend);
            return;
        }

        const { step, top } = countAxis(max);
        const y = (v) => m.top + plotH - (v / top) * plotH;
        const svg = svgEl("svg", { viewBox: `0 0 ${width} ${height}`, width, height });

        // Grid + y ticks (whole numbers only)
        for (let value = 0; value <= top; value += step) {
            const yy = Math.round(y(value)) + 0.5;
            svg.append(svgEl("line", { x1: m.left, x2: width - m.right, y1: yy, y2: yy }, value === 0 ? "baseline" : "gridline"));
            svg.append(svgText(m.left - 8, yy + 4, number(value), "tick", "end"));
        }

        const band = plotW / trend.length;
        const barW = Math.min(24, Math.max(6, band * 0.56));
        const labelEvery = Math.max(1, Math.ceil(56 / band));

        trend.forEach((day, i) => {
            const cx = m.left + band * i + band / 2;
            const g = svgEl("g", {}, "col");
            g.append(svgEl("rect", { x: m.left + band * i, y: m.top, width: band, height: plotH, rx: 6 }, "band-hover"));

            let cursor = y(0);
            const visible = SERIES.filter((s) => day[s.key] > 0);
            visible.forEach((s, index) => {
                const h = (day[s.key] / top) * plotH;
                const isTop = index === visible.length - 1;
                const gap = isTop ? 0 : 2;
                const segH = Math.max(1, h - gap);
                const yTop = cursor - h + gap;
                g.append(svgEl("path", { d: barPath(cx - barW / 2, yTop, barW, segH, isTop ? 4 : 0, false) }, s.cls));
                cursor -= h;
            });

            // Hit target: the whole column band, much bigger than the bar
            const hit = svgEl("rect", { x: m.left + band * i, y: m.top, width: band, height: plotH + m.bottom }, "hit");
            hit.addEventListener("mousemove", (event) => showTooltip(event, dayLabel(day.date, true), [
                ...SERIES.map((s) => ({ swatch: s.cls, label: s.label, value: number(day[s.key] || 0) })),
                { label: "Total", value: number(totals[i]) },
            ]));
            hit.addEventListener("mouseleave", hideTooltip);
            g.append(hit);
            svg.append(g);

            const fromEnd = trend.length - 1 - i;
            if (fromEnd % labelEvery === 0) {
                svg.append(svgText(cx, height - 8, dayLabel(day.date), "tick", "middle"));
            }
        });

        host.replaceChildren(svg);
        renderTrendTable(trend);
    }

    function renderTrendTable(trend) {
        const table = el("table");
        const head = el("tr");
        head.append(el("th", null, "Day"), ...SERIES.map((s) => el("th", "num", s.label)), el("th", "num", "Total"));
        const thead = el("thead");
        thead.append(head);
        table.append(thead);
        const body = el("tbody");
        [...trend].reverse().forEach((day) => {
            const tr = el("tr");
            const total = SERIES.reduce((sum, s) => sum + (day[s.key] || 0), 0);
            tr.append(el("td", null, dayLabel(day.date, true)),
                ...SERIES.map((s) => el("td", "num", number(day[s.key] || 0))), el("td", "num", number(total)));
            body.append(tr);
        });
        table.append(body);
        $("trend-table").replaceChildren(table);
    }

    function drawCategories(byCategory) {
        const host = $("category-chart");
        const rows = Object.entries(byCategory)
            .filter(([, count]) => count > 0)
            .sort((a, b) => b[1] - a[1]);
        const total = rows.reduce((sum, [, c]) => sum + c, 0);
        const temporary = rows.filter(([c]) => TRANSIENT.has(c)).reduce((sum, [, c]) => sum + c, 0);
        setText("category-sub", total
            ? `${percent(temporary / total)} of failures were temporary and could be retried`
            : "All failures, by diagnosed category");

        if (!rows.length) {
            host.replaceChildren(el("div", "chart-empty", "Categories appear once failures are diagnosed."));
            renderCategoryTable(rows, total);
            return;
        }

        const width = Math.max(260, host.clientWidth || 400);
        const rowH = 34, barH = 14, labelW = Math.min(132, width * 0.38), valueW = 34;
        const height = rows.length * rowH + 4;
        const plotW = width - labelW - valueW;
        const max = rows[0][1];
        const svg = svgEl("svg", { viewBox: `0 0 ${width} ${height}`, width, height });

        rows.forEach(([category, count], i) => {
            const yMid = i * rowH + rowH / 2;
            const g = svgEl("g", {}, "bar");
            g.append(svgEl("rect", { x: 0, y: i * rowH + 2, width, height: rowH - 4, rx: 6 }, "band-hover"));
            g.append(svgText(0, yMid + 4, humanize(category), "label"));
            const w = Math.max(3, (count / max) * plotW);
            g.append(svgEl("line", { x1: labelW, x2: labelW, y1: yMid - barH / 2 - 3, y2: yMid + barH / 2 + 3 }, "baseline"));
            g.append(svgEl("path", { d: barPath(labelW, yMid - barH / 2, w, barH, 4, true) }, "s1"));
            g.append(svgText(labelW + w + 8, yMid + 4, number(count), "value"));

            const hit = svgEl("rect", { x: 0, y: i * rowH, width, height: rowH }, "hit");
            hit.addEventListener("mousemove", (event) => showTooltip(event, humanize(category), [
                { label: "Failures", value: number(count) },
                { label: "Share", value: percent(count / total) },
                { label: TRANSIENT.has(category) ? "Temporary: can be auto-retried" : "Needs a change by a person", value: "" },
            ]));
            hit.addEventListener("mouseleave", hideTooltip);
            g.append(hit);
            svg.append(g);
        });

        host.replaceChildren(svg);
        renderCategoryTable(rows, total);
    }

    function renderCategoryTable(rows, total) {
        const table = el("table");
        const head = el("tr");
        head.append(el("th", null, "Category"), el("th", null, "Handling"), el("th", "num", "Failures"), el("th", "num", "Share"));
        const thead = el("thead");
        thead.append(head);
        table.append(thead);
        const body = el("tbody");
        rows.forEach(([category, count]) => {
            const tr = el("tr");
            tr.append(el("td", null, humanize(category)),
                el("td", null, TRANSIENT.has(category) ? "Auto-retry eligible" : "Person"),
                el("td", "num", number(count)), el("td", "num", percent(count / total)));
            body.append(tr);
        });
        table.append(body);
        $("category-table").replaceChildren(table);
    }

    document.querySelectorAll("[data-table-toggle]").forEach((button) => {
        button.addEventListener("click", () => {
            const name = button.dataset.tableToggle;
            const showTable = button.getAttribute("aria-pressed") !== "true";
            button.setAttribute("aria-pressed", String(showTable));
            button.replaceChildren(icon(showTable ? "chart" : "table"));
            const label = showTable ? "Show as chart" : "Show as table";
            button.title = label;
            button.setAttribute("aria-label", label);
            $(name + "-chart").hidden = showTable;
            $(name + "-table").hidden = !showTable;
            const legend = button.closest(".card").querySelector(".legend");
            if (legend) legend.hidden = showTable;
            if (!showTable) drawCharts();
        });
    });

    let resizeTimer;
    window.addEventListener("resize", () => {
        clearTimeout(resizeTimer);
        resizeTimer = setTimeout(drawCharts, 120);
    });

    // ---------------------------------------------------------------- overview: systems + activity

    function renderSystem(status) {
        const list = $("systems");
        list.replaceChildren();
        for (const c of status.components || []) {
            const s = SYSTEM_STATE[c.state] || SYSTEM_STATE.DOWN;
            const li = el("li");
            const iconBox = el("span", "sys-icon");
            iconBox.append(icon(SYSTEM_ICON[c.id] || "server"));
            const text = el("div");
            text.append(el("div", "sys-name", c.name), el("div", "sys-detail", c.detail || ""));
            const badge = el("span", "status " + s.tone);
            badge.append(icon(s.icon), document.createTextNode(s.label));
            li.append(iconBox, text, badge);
            list.append(li);
        }
        setText("system-checked", "Checked " + relativeTime(status.checkedAt) + " · refreshes every 20 s");

        const overall = SYSTEM_STATE[status.overall] || SYSTEM_STATE.DOWN;
        const affected = (status.components || []).filter((c) => c.state !== "UP").map((c) => c.name);
        $("system-dot").className = "dot live " + overall.dot;
        setText("system-label", status.overall === "UP"
            ? "All systems operational"
            : `${overall.label}: ${affected.join(", ")}`);
    }

    function renderActivity(items) {
        const list = $("activity");
        list.replaceChildren();
        if (!items.length) {
            list.append(el("li", "list-empty", "No failures yet. When an n8n workflow fails, it shows up here."));
            return;
        }
        for (const incident of items) {
            const s = STATUS[displayStatus(incident)] || STATUS.RECEIVED;
            const li = el("li");
            li.tabIndex = 0;
            const iconBox = el("span", "act-icon " + s.tone);
            iconBox.append(icon(s.icon));
            const main = el("div", "act-main");
            main.append(
                el("div", "act-title", incident.workflow),
                el("div", "act-sub", s.label + " · " + (incident.category ? humanize(incident.category) : "Diagnosing") +
                    (incident.node && incident.node !== "unknown" ? " at " + incident.node : "")),
            );
            const time = el("span", "act-time", relativeTime(incident.receivedAt));
            time.title = dateTime(incident.receivedAt);
            li.append(iconBox, main, time);
            const open = () => { location.hash = "incident/" + incident.id; };
            li.addEventListener("click", open);
            li.addEventListener("keydown", (e) => { if (e.key === "Enter") open(); });
            list.append(li);
        }
    }

    // ---------------------------------------------------------------- incidents view

    let loadSeq = 0;

    async function loadIncidents() {
        const params = new URLSearchParams({ page: state.page, size: PAGE_SIZE });
        if (state.segment === "attention") params.set("attention", "true");
        else if (state.segment) params.set("status", state.segment);
        if (state.severity) params.set("severity", state.severity);
        if (state.workflow) params.set("workflow", state.workflow);

        const seq = ++loadSeq;
        try {
            const page = await api("/api/incidents?" + params);
            if (seq !== loadSeq) return;
            renderRows(page);
        } catch (_) {
            if (seq !== loadSeq) return;
            $("offline").hidden = false;
            setText("api-url", S.API);
        }
    }

    function renderRows(page) {
        const rows = $("rows");
        rows.replaceChildren();
        const items = page.content || [];
        $("empty").hidden = items.length > 0;

        for (const incident of items) {
            const tr = el("tr");
            tr.tabIndex = 0;

            const statusCell = el("td");
            statusCell.append(statusChip(displayStatus(incident)));

            const wf = el("td");
            wf.append(el("div", "wf-name", incident.workflow),
                el("div", "wf-node", incident.node && incident.node !== "unknown" ? incident.node : "Node not reported"));

            const category = el("td", null, incident.category ? humanize(incident.category) : "-");

            const sev = el("td");
            sev.append(sevChip(incident.severity));

            const decision = el("td");
            if (incident.action === "RETRY") decision.append(chip("Auto-retry", "refresh"));
            else if (incident.action === "ESCALATE") decision.append(chip("Sent to a person", "user"));
            else decision.append(el("span", "faint", "Pending"));

            const analysis = el("td");
            if (incident.analysisSource) {
                analysis.textContent = (incident.analysisSource === "AI" ? "AI" : "Rules") +
                    (incident.confidence !== null && incident.confidence !== undefined ? " · " + percent(incident.confidence) : "");
            } else {
                analysis.append(el("span", "faint", "-"));
            }

            const when = el("td", "right cell-time", relativeTime(incident.receivedAt));
            when.title = dateTime(incident.receivedAt);

            tr.append(statusCell, wf, category, sev, decision, analysis, when);
            const open = () => { location.hash = "incident/" + incident.id; };
            tr.addEventListener("click", open);
            tr.addEventListener("keydown", (e) => { if (e.key === "Enter" || e.key === " ") { e.preventDefault(); open(); } });
            rows.append(tr);
        }

        const total = page.totalElements || 0;
        const from = total ? page.page * page.size + 1 : 0;
        const to = Math.min(total, (page.page + 1) * page.size);
        setText("page-info", total ? `${number(from)}–${number(to)} of ${number(total)}` : "No incidents");
        $("prev").disabled = page.page <= 0;
        $("next").disabled = page.page + 1 >= (page.totalPages || 0);
    }

    function selectSegment(segment) {
        state.segment = segment;
        state.page = 0;
        document.querySelectorAll("[data-segment]").forEach((b) => {
            b.setAttribute("aria-selected", String(b.dataset.segment === segment));
        });
        loadIncidents();
    }

    document.querySelectorAll("[data-segment]").forEach((button) => {
        button.addEventListener("click", () => selectSegment(button.dataset.segment));
    });

    let searchTimer;
    $("f-workflow").addEventListener("input", (event) => {
        clearTimeout(searchTimer);
        searchTimer = setTimeout(() => {
            state.workflow = event.target.value.trim();
            state.page = 0;
            loadIncidents();
        }, 250);
    });

    $("f-severity").addEventListener("change", (event) => {
        state.severity = event.target.value;
        state.page = 0;
        loadIncidents();
    });

    $("prev").addEventListener("click", () => { state.page = Math.max(0, state.page - 1); loadIncidents(); });
    $("next").addEventListener("click", () => { state.page += 1; loadIncidents(); });

    document.querySelectorAll('[data-filter="attention"]').forEach((link) => {
        link.addEventListener("click", () => selectSegment("attention"));
    });

    $("system-pill").addEventListener("click", (event) => {
        event.preventDefault();
        if (state.view !== "overview") location.hash = "overview";
        requestAnimationFrame(() => $("system").scrollIntoView({ behavior: "smooth", block: "center" }));
    });

    // ---------------------------------------------------------------- drawer

    const drawer = $("drawer");
    let lastFocus = null;

    async function openDrawer(id) {
        const first = state.openId !== id;
        state.openId = id;
        if (first) {
            lastFocus = document.activeElement;
            setText("d-message", "");
            $("d-note-input").value = "";
        }
        drawer.classList.add("open");
        drawer.setAttribute("aria-hidden", "false");
        document.body.style.overflow = "hidden";
        if (first) $("drawer-close").focus();
        await refreshDrawer();
    }

    async function refreshDrawer() {
        const id = state.openId;
        try {
            const incident = await api("/api/incidents/" + id);
            if (state.openId === id) renderDrawer(incident);
        } catch (error) {
            if (state.openId === id) setText("d-message", "Couldn't load incident #" + id + ": " + error.message);
        }
    }

    function closeDrawer(updateHash = true) {
        state.openId = null;
        state.openIncident = null;
        drawer.classList.remove("open");
        drawer.setAttribute("aria-hidden", "true");
        document.body.style.overflow = "";
        hideTooltip();
        if (updateHash && /^#incident\//.test(location.hash)) {
            history.replaceState(null, "", "#incidents");
            route();
        }
        if (lastFocus && document.contains(lastFocus)) lastFocus.focus();
    }

    function step(tone, iconName, title, detail, time) {
        const li = el("li", "step" + (tone ? " " + tone : ""));
        const marker = el("span", "step-marker");
        marker.append(icon(iconName));
        const body = el("div");
        body.append(el("div", "step-title", title));
        if (detail) body.append(el("div", "step-detail", detail));
        if (time) body.append(el("div", "step-time", dateTime(time)));
        li.append(marker, body);
        return li;
    }

    function renderDrawer(i) {
        state.openIncident = i;

        const ids = $("d-ids");
        ids.replaceChildren(chip("Incident #" + i.id));
        if (i.executionId && !i.executionId.startsWith("untracked-")) ids.append(chip("Execution " + i.executionId));

        const title = $("d-title");
        title.replaceChildren(document.createTextNode(i.workflow));
        if (i.node && i.node !== "unknown") title.append(el("span", "node", " · " + i.node));

        const badges = $("d-badges");
        badges.replaceChildren(statusChip(displayStatus(i)));
        if (i.severity) badges.append(sevChip(i.severity));
        if (i.category) badges.append(chip(humanize(i.category)));
        if (i.category && TRANSIENT.has(i.category)) badges.append(chip("Temporary", "clock"));

        // Lifecycle
        const steps = $("d-steps");
        steps.replaceChildren();
        steps.append(step("done", "activity", "Failure detected",
            "n8n reported the failure" + (i.node && i.node !== "unknown" ? " at node " + i.node : ""), i.occurredAt || i.receivedAt));

        const similarCount = (i.similarIncidentIds || []).length;
        if (i.analysisSource) {
            steps.append(step("done", "sparkles", "Diagnosed",
                (i.analysisSource === "AI" ? "By AI (Gemini)" : "By built-in rules") +
                (similarCount ? `, using ${similarCount} similar past incident${similarCount === 1 ? "" : "s"}` : "") +
                (i.category ? " as " + humanize(i.category).toLowerCase() : "") +
                (i.recoverable === true ? ", likely temporary" : i.recoverable === false ? ", needs a change" : "")));
        } else {
            steps.append(step("active", "loader", "Diagnosing", "Working out the cause…"));
        }

        if (i.status === "NOTIFY_FAILED") {
            steps.append(step("critical", "x-circle", "Decision not delivered",
                "Sentinel decided to " + (i.action === "RETRY" ? "retry" : "alert a person") +
                ", but n8n didn't accept it" + (i.notifyError ? ": " + i.notifyError : ""), i.updatedAt));
        } else if (i.action === "RETRY") {
            steps.append(step("done", "refresh", "Decided to retry automatically", "Safe to retry: the failure looks temporary", i.notifiedAt));
        } else if (i.action === "ESCALATE") {
            steps.append(step("done", "user", "Sent to a person", "An alert email went out through n8n", i.notifiedAt));
        } else {
            steps.append(step("", "clock", "Decision", "Waiting for the diagnosis"));
        }

        const outcome = {
            RECOVERED: () => step("done", "check-circle", "Fixed automatically", "The retried run succeeded", i.closedAt),
            RESOLVED: () => step("done", "check", "Resolved by a person", null, i.closedAt),
            RETRY_REQUESTED: () => step("active", "loader", "Retrying in n8n", "Waiting for the new run to finish"),
            RETRY_SCHEDULED: () => step("active", "clock", "Retry scheduled",
                "Sentinel waits a few seconds before retrying, so a short outage has time to clear"),
            RETRY_STALE: () => step("serious", "alert", "No result from n8n",
                "n8n never reported whether the retry worked. Check the execution in n8n, then mark this resolved."),
            ESCALATED: () => step("serious", "alert", "Waiting for a person", "Fix the cause, then mark it resolved here"),
            NOTIFY_FAILED: () => step("critical", "alert", "Needs a person", "Check the n8n Result Handler workflow"),
        }[displayStatus(i)];
        steps.append(outcome ? outcome() : step("", "clock", "Outcome", "Pending"));

        // Fix + facts
        $("d-fix").hidden = !i.recommendation;
        setText("d-recommendation", i.recommendation || "");
        setText("d-cause", i.rootCause || "Not diagnosed yet.");
        setText("d-decision", i.decisionReason || "No decision yet.");
        const note = i.resolutionNote || i.notifyError;
        $("d-note-wrap").hidden = !note;
        setText("d-note", note || "");

        const confidence = i.confidence;
        const bar = $("d-confidence-bar");
        bar.style.width = confidence === null || confidence === undefined ? "0%" : Math.round(confidence * 100) + "%";
        bar.parentElement.classList.toggle("low", confidence !== null && confidence !== undefined && confidence < 0.7);
        setText("d-confidence", percent(confidence));
        setText("d-source", i.analysisSource === "AI"
            ? "Analysed by Gemini. Auto-retry needs at least 70%."
            : i.analysisSource === "RULES"
                ? "Analysed by built-in rules (AI unavailable or not configured)."
                : "");

        setText("d-error", i.error || "");
        renderSimilar(i);
        renderInvestigation(i.id);

        const links = $("d-links");
        links.replaceChildren();
        if (i.executionUrl) {
            const a = el("a", "btn");
            a.href = i.executionUrl;
            a.target = "_blank";
            a.rel = "noopener";
            a.append(icon("external"), document.createTextNode("Open execution in n8n"));
            links.append(a);
        }
        const raw = el("a", "btn btn-ghost");
        raw.href = S.API + "/api/incidents/" + i.id;
        raw.target = "_blank";
        raw.rel = "noopener";
        raw.append(icon("file"), document.createTextNode("Raw JSON"));
        links.append(raw);

        const open = !["RECOVERED", "RESOLVED"].includes(i.status);
        $("d-actions").hidden = !open;
    }

    /** The past incidents (with a known fix) the AI was shown when diagnosing this one: RAG made visible. */
    async function renderSimilar(incident) {
        const ids = incident.similarIncidentIds || [];
        const section = $("d-similar");
        const list = $("d-similar-list");
        if (!ids.length) {
            section.hidden = true;
            list.replaceChildren();
            return;
        }
        const past = await Promise.all(ids.map((id) => api("/api/incidents/" + id).catch(() => null)));
        if (state.openId !== incident.id) return;
        list.replaceChildren();
        for (const p of past.filter(Boolean)) {
            const li = el("li");
            const a = el("a");
            a.href = "#incident/" + p.id;
            const fix = p.status === "RECOVERED"
                ? "Fixed by an automatic retry"
                : "Fixed by a person: " + (p.resolutionNote || "resolved");
            a.append(icon(p.status === "RECOVERED" ? "check-circle" : "check"),
                el("span", "s-title", `#${p.id} · ${p.workflow}` + (p.node && p.node !== "unknown" ? " · " + p.node : "")),
                el("span", "s-fix", fix));
            li.append(a);
            list.append(li);
        }
        section.hidden = list.children.length === 0;
    }

    // ---------------------------------------------------------------- AI investigation (agent)

    const TOOL_LABELS = {
        get_incident_details: ["file", "Read incident details"],
        search_incidents: ["search", "Searched incidents"],
        find_similar_fixed_incidents: ["book", "Looked up similar fixed incidents"],
        check_retry_policy: ["shield", "Checked the retry rules"],
        request_retry: ["refresh", "Asked for a retry"],
    };
    const investigations = new Map(); // incident id -> result, kept while the page is open
    let investigating = null;

    function renderInvestigation(id) {
        const result = investigations.get(id);
        const button = $("d-investigate-btn");
        const busy = investigating === id;
        button.disabled = busy;
        button.replaceChildren(icon(busy ? "loader" : "search"),
            document.createTextNode(busy ? "Investigating…" : result ? "Investigate again" : "Investigate with AI"));
        $("d-investigate-intro").hidden = Boolean(result) && !busy;
        $("d-investigation").hidden = !result;
        if (!result) return;

        const retry = $("d-inv-retry");
        retry.hidden = !result.retry;
        retry.className = "inv-retry " + (result.retryRequested ? "allowed" : "refused");
        if (result.retry) {
            retry.replaceChildren(icon(result.retryRequested ? "check-circle" : "shield"), el("span", null,
                result.retryRequested
                    ? "The agent asked for a retry and Sentinel's rules allowed it: n8n is re-running the execution."
                    : "The agent asked for a retry and Sentinel's rules refused it: " + (result.retry.reason || "")));
        }
        setText("d-inv-answer", result.answer || "");

        const steps = result.steps || [];
        setText("d-inv-summary", `Steps the agent took (${steps.length} of at most ${result.maxToolCalls || steps.length} tool calls` +
            (result.model ? ", " + result.model : "") + ")");
        const list = $("d-inv-steps");
        list.replaceChildren();
        for (const s of steps) {
            const [iconName, label] = TOOL_LABELS[s.tool] || ["zap", s.tool];
            const li = el("li", s.ok ? "" : "failed");
            li.append(icon(s.ok ? iconName : "x-circle"), el("span", "t-name", label),
                el("span", "t-args", s.tool + "(" + Object.entries(s.args || {}).map(([k, v]) => k + "=" + JSON.stringify(v)).join(", ") + ")"),
                el("span", "t-result", s.result || ""));
            list.append(li);
        }
    }

    $("d-investigate-btn").addEventListener("click", async () => {
        const id = state.openId;
        if (id === null || investigating !== null) return;
        investigating = id;
        renderInvestigation(id);
        try {
            const result = await api(`/api/incidents/${id}/investigate`, { method: "POST", body: "{}" });
            investigations.set(id, result);
            toast(result.retryRequested ? "Investigation done: retry requested" : "Investigation done");
            if (result.retryRequested) refresh();
        } catch (error) {
            toast("Investigation failed: " + error.message, "alert");
        } finally {
            investigating = null;
            if (state.openId === id) await refreshDrawer();
        }
    });

    $("drawer-close").addEventListener("click", () => closeDrawer());
    drawer.addEventListener("click", (event) => { if (event.target === drawer) closeDrawer(); });
    document.addEventListener("keydown", (event) => {
        if (event.key === "Escape" && state.openId !== null) closeDrawer();
    });

    $("d-copy").addEventListener("click", async () => {
        try {
            await navigator.clipboard.writeText($("d-error").textContent);
            toast("Error copied to clipboard");
        } catch (_) {
            toast("Couldn't copy. Select the text instead.", "alert");
        }
    });

    async function act(button, path, body, done) {
        const id = state.openId;
        button.disabled = true;
        setText("d-message", "Working…");
        try {
            await api(`/api/incidents/${id}/${path}`, { method: "POST", body: JSON.stringify(body || {}) });
            setText("d-message", "");
            toast(done);
            await refreshDrawer();
            refresh();
        } catch (error) {
            setText("d-message", error.message);
        } finally {
            button.disabled = false;
        }
    }

    $("d-resolve").addEventListener("click", (e) => {
        const note = $("d-note-input").value.trim();
        act(e.currentTarget, "resolve", note ? { note } : {}, "Incident marked resolved");
    });

    $("d-reprocess").addEventListener("click", (e) => {
        act(e.currentTarget, "reprocess", {}, "Analysis re-run requested");
    });

    // ---------------------------------------------------------------- toast

    let toastTimer;
    function toast(message, iconName) {
        const t = $("toast");
        t.replaceChildren(icon(iconName || "check-circle"), document.createTextNode(message));
        t.hidden = false;
        clearTimeout(toastTimer);
        toastTimer = setTimeout(() => { t.hidden = true; }, 2800);
    }

    // ---------------------------------------------------------------- boot

    window.addEventListener("hashchange", route);
    state.view = "";
    route();
    refresh();
    refreshSystem();
    setInterval(() => { if (!document.hidden) refresh(); }, DATA_EVERY_MS);
    setInterval(() => { if (!document.hidden) refreshSystem(); }, STATUS_EVERY_MS);
    setInterval(renderUpdated, 5000);
    document.addEventListener("visibilitychange", () => { if (!document.hidden) { refresh(); refreshSystem(); } });
})();
