// AutoOps Sentinel incident dashboard.
// Backend URL: ?api=http://host:8080 (remembered), otherwise http://localhost:8080.
// All incident data is inserted with textContent: error messages come from external systems.

(function () {
    "use strict";

    const params = new URLSearchParams(location.search);
    if (params.get("api")) {
        localStorage.setItem("sentinel.api", params.get("api"));
    }
    const API = (localStorage.getItem("sentinel.api") || "http://localhost:8080").replace(/\/+$/, "");
    const REFRESH_MS = 10000;
    const PAGE_SIZE = 20;

    const $ = (id) => document.getElementById(id);
    const state = { page: 0, totalPages: 0, current: null, timer: null, loading: false };

    // ---------- helpers ----------

    async function api(path, options = {}) {
        const response = await fetch(API + path, {
            ...options,
            headers: { "Content-Type": "application/json", ...(options.headers || {}) },
        });
        if (!response.ok) {
            let detail = "HTTP " + response.status;
            try {
                const body = await response.json();
                detail = body.detail || body.error || detail;
            } catch (_) { /* not JSON */ }
            throw new Error(detail);
        }
        return response.json();
    }

    function el(tag, className, text) {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text !== undefined && text !== null) node.textContent = text;
        return node;
    }

    function badge(prefix, value, label) {
        if (!value) return el("span", "cell-muted", "-");
        return el("span", "badge " + prefix + "-" + value, label || humanize(value));
    }

    function humanize(value) {
        return String(value).toLowerCase().replace(/_/g, " ");
    }

    function formatTime(iso) {
        if (!iso) return "-";
        const date = new Date(iso);
        const diff = (Date.now() - date.getTime()) / 1000;
        if (diff < 60) return "just now";
        if (diff < 3600) return Math.floor(diff / 60) + " min ago";
        if (diff < 86400) return Math.floor(diff / 3600) + " h ago";
        return date.toLocaleString();
    }

    function setBackendStatus(ok, message) {
        $("backend-pill").classList.toggle("down", !ok);
        $("backend-label").textContent = ok ? "LIVE" : "OFFLINE";
        $("backend-pill").title = ok ? "Connected to " + API : message + " (" + API + ")";
    }

    // ---------- data ----------

    function query() {
        const q = new URLSearchParams({ page: state.page, size: PAGE_SIZE });
        const status = $("f-status").value;
        if (status === "open") q.set("open", "true");
        else if (status) q.set("status", status);
        if ($("f-severity").value) q.set("severity", $("f-severity").value);
        if ($("f-workflow").value.trim()) q.set("workflow", $("f-workflow").value.trim());
        return q.toString();
    }

    async function load() {
        if (state.loading) return;
        state.loading = true;
        try {
            const [stats, page] = await Promise.all([
                api("/api/incidents/stats"),
                api("/api/incidents?" + query()),
            ]);
            renderStats(stats);
            renderRows(page);
            setBackendStatus(true);
            $("updated").textContent = "Updated " + new Date().toLocaleTimeString();
        } catch (error) {
            setBackendStatus(false, error.message);
            $("updated").textContent = "Cannot reach backend";
        } finally {
            state.loading = false;
        }
    }

    function renderStats(stats) {
        document.querySelectorAll("[data-stat]").forEach((node) => {
            const key = node.dataset.stat;
            const value = key in stats ? stats[key] : (stats.byStatus || {})[key];
            node.textContent = value === undefined ? "-" : value;
        });
    }

    function renderRows(page) {
        const tbody = $("rows");
        tbody.replaceChildren();
        state.totalPages = page.totalPages;

        page.content.forEach((incident) => {
            const tr = el("tr");
            tr.tabIndex = 0;
            tr.addEventListener("click", () => openDrawer(incident.id));
            tr.addEventListener("keydown", (e) => { if (e.key === "Enter") openDrawer(incident.id); });

            const time = el("td", "cell-time", formatTime(incident.receivedAt));
            time.title = new Date(incident.receivedAt).toLocaleString();

            const wf = el("td", "cell-wf");
            wf.append(el("strong", null, incident.workflow), el("span", null, incident.node));

            const sev = el("td"); sev.append(badge("sev", incident.severity, incident.severity));
            const cat = el("td", "cell-muted", incident.category ? humanize(incident.category) : "-");
            const act = el("td"); act.append(badge("act", incident.action));
            const st = el("td"); st.append(badge("st", incident.status));

            tr.append(time, wf, sev, cat, act, st);
            tbody.append(tr);
        });

        $("empty").hidden = page.content.length > 0;
        $("page-info").textContent = page.totalElements
            ? `Page ${page.page + 1} of ${Math.max(page.totalPages, 1)} · ${page.totalElements} incidents`
            : "";
        $("prev").disabled = state.page === 0;
        $("next").disabled = state.page + 1 >= page.totalPages;
    }

    // ---------- drawer ----------

    async function openDrawer(id) {
        $("d-message").textContent = "";
        $("d-note-input").value = "";
        try {
            renderDrawer(await api("/api/incidents/" + id));
            $("drawer").classList.add("open");
            $("drawer").setAttribute("aria-hidden", "false");
            $("drawer-close").focus();
        } catch (error) {
            alert("Could not load incident: " + error.message);
        }
    }

    function closeDrawer() {
        $("drawer").classList.remove("open");
        $("drawer").setAttribute("aria-hidden", "true");
        state.current = null;
    }

    function renderDrawer(incident) {
        state.current = incident;
        $("d-id").textContent = "INCIDENT #" + incident.id + " · EXECUTION " + incident.executionId;
        $("d-title").textContent = incident.workflow + " → " + incident.node;

        const badges = $("d-badges");
        badges.replaceChildren(
            badge("sev", incident.severity, incident.severity),
            badge("st", incident.status),
            badge("act", incident.action),
        );
        if (incident.category) badges.append(el("span", "badge", humanize(incident.category)));

        $("d-cause").textContent = incident.rootCause || "Not analysed yet";
        $("d-recommendation").textContent = incident.recommendation || "-";
        $("d-decision").textContent = incident.decisionReason || "-";

        const source = incident.analysisSource === "RULES" ? "Built-in rules (AI unavailable)" : "AI";
        $("d-analysis").textContent = incident.analysisSource
            ? `${source} · confidence ${Math.round((incident.confidence || 0) * 100)}%`
            : "-";

        const execution = $("d-execution");
        execution.replaceChildren();
        if (incident.executionUrl && /^https?:\/\//i.test(incident.executionUrl)) {
            const link = el("a", null, "Open in n8n ↗");
            link.href = incident.executionUrl;
            link.target = "_blank";
            link.rel = "noopener noreferrer";
            execution.append(link);
        } else {
            execution.textContent = incident.executionId;
        }

        const timeline = [
            "Received " + new Date(incident.receivedAt).toLocaleString(),
            incident.notifiedAt ? "n8n notified " + new Date(incident.notifiedAt).toLocaleString() : null,
            incident.notifyError ? "n8n unreachable: " + incident.notifyError : null,
            incident.closedAt ? "Closed " + new Date(incident.closedAt).toLocaleString() : null,
        ].filter(Boolean);
        const timelineNode = $("d-timeline");
        timelineNode.replaceChildren(...timeline.map((line) => el("div", null, line)));

        const hasNote = Boolean(incident.resolutionNote);
        $("d-note-label").hidden = !hasNote;
        $("d-note").hidden = !hasNote;
        $("d-note").textContent = incident.resolutionNote || "";

        $("d-error").textContent = incident.error;

        const closed = incident.status === "RECOVERED" || incident.status === "RESOLVED";
        $("d-actions").hidden = closed;
    }

    async function act(path, body, busyText) {
        const id = state.current && state.current.id;
        if (!id) return;
        const buttons = [$("d-resolve"), $("d-reprocess")];
        buttons.forEach((b) => (b.disabled = true));
        $("d-message").textContent = busyText;
        try {
            const updated = await api(`/api/incidents/${id}/${path}`, {
                method: "POST",
                body: body ? JSON.stringify(body) : undefined,
            });
            renderDrawer(updated);
            $("d-message").textContent = "Done.";
            load();
        } catch (error) {
            $("d-message").textContent = "Failed: " + error.message;
        } finally {
            buttons.forEach((b) => (b.disabled = false));
        }
    }

    // ---------- wiring ----------

    function resetAndLoad() {
        state.page = 0;
        load();
    }

    let searchDebounce;
    $("f-workflow").addEventListener("input", () => {
        clearTimeout(searchDebounce);
        searchDebounce = setTimeout(resetAndLoad, 300);
    });
    $("f-status").addEventListener("change", resetAndLoad);
    $("f-severity").addEventListener("change", resetAndLoad);
    $("refresh-btn").addEventListener("click", load);
    $("prev").addEventListener("click", () => { if (state.page > 0) { state.page--; load(); } });
    $("next").addEventListener("click", () => { if (state.page + 1 < state.totalPages) { state.page++; load(); } });

    $("drawer-close").addEventListener("click", closeDrawer);
    $("drawer").addEventListener("click", (e) => { if (e.target === $("drawer")) closeDrawer(); });
    document.addEventListener("keydown", (e) => { if (e.key === "Escape") closeDrawer(); });

    $("d-resolve").addEventListener("click", () =>
        act("resolve", { note: $("d-note-input").value.trim() || null }, "Resolving…"));
    $("d-reprocess").addEventListener("click", () =>
        act("reprocess", null, "Re-running analysis (can take a few seconds)…"));

    load();
    state.timer = setInterval(() => { if (!document.hidden) load(); }, REFRESH_MS);
})();
