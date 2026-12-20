// AutoOps Sentinel shared UI helpers: icons, theme, API access, formatting.
// Exposed as window.Sentinel. Data from the API is only ever inserted as text.

(function () {
    "use strict";

    // ---------- icons (inline sprite, referenced with <svg class="icon"><use href="#i-name"/></svg>) ----------
    const ICONS = {
        shield: '<path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/><path d="m9 12 2 2 4-4"/>',
        "check-circle": '<circle cx="12" cy="12" r="10"/><path d="m8.5 12 2.5 2.5 4.5-5"/>',
        check: '<path d="M20 6 9 17l-5-5"/>',
        alert: '<path d="M10.29 3.86 1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z"/><path d="M12 9v4"/><path d="M12 17h.01"/>',
        "x-circle": '<circle cx="12" cy="12" r="10"/><path d="m15 9-6 6"/><path d="m9 9 6 6"/>',
        refresh: '<path d="M21 12a9 9 0 0 1-15.5 6.2L3 16"/><path d="M3 12a9 9 0 0 1 15.5-6.2L21 8"/><path d="M21 3v5h-5"/><path d="M3 21v-5h5"/>',
        loader: '<path d="M21 12a9 9 0 1 1-6.22-8.56"/>',
        sparkles: '<path d="M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9z"/><path d="M19 15l.8 2.2L22 18l-2.2.8L19 21l-.8-2.2L16 18l2.2-.8z"/>',
        book: '<path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20"/><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z"/>',
        sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41"/>',
        moon: '<path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z"/>',
        external: '<path d="M15 3h6v6"/><path d="M10 14 21 3"/><path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"/>',
        copy: '<rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>',
        search: '<circle cx="11" cy="11" r="7"/><path d="m21 21-4.3-4.3"/>',
        activity: '<path d="M22 12h-4l-3 9L9 3l-3 9H2"/>',
        grid: '<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/>',
        list: '<path d="M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01"/>',
        briefcase: '<rect x="2" y="7" width="20" height="14" rx="2"/><path d="M16 21V5a2 2 0 0 0-2-2h-4a2 2 0 0 0-2 2v16"/>',
        clock: '<circle cx="12" cy="12" r="10"/><path d="M12 6v6l4 2"/>',
        zap: '<path d="M13 2 3 14h9l-1 8 10-12h-9l1-8z"/>',
        server: '<rect x="2" y="3" width="20" height="8" rx="2"/><rect x="2" y="13" width="20" height="8" rx="2"/><path d="M6 7h.01M6 17h.01"/>',
        x: '<path d="M18 6 6 18M6 6l12 12"/>',
        "arrow-right": '<path d="M5 12h14M12 5l7 7-7 7"/>',
        upload: '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><path d="m17 8-5-5-5 5"/><path d="M12 3v12"/>',
        file: '<path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><path d="M14 2v6h6"/>',
        user: '<circle cx="12" cy="8" r="4"/><path d="M4 21a8 8 0 0 1 16 0"/>',
        table: '<rect x="3" y="3" width="18" height="18" rx="2"/><path d="M3 9h18M3 15h18M9 3v18"/>',
        chart: '<path d="M3 3v18h18"/><path d="M7 16V10M12 16V6M17 16v-3"/>',
        inbox: '<path d="M22 12h-6l-2 3h-4l-2-3H2"/><path d="M5.45 5.11 2 12v6a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-6l-3.45-6.89A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11z"/>',
        wrench: '<path d="M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.77-3.77a6 6 0 0 1-7.94 7.94l-6.91 6.91a2.12 2.12 0 0 1-3-3l6.91-6.91a6 6 0 0 1 7.94-7.94l-3.76 3.76z"/>',
    };

    function injectSprite() {
        const symbols = Object.entries(ICONS)
            .map(([name, paths]) => `<symbol id="i-${name}" viewBox="0 0 24 24">${paths}</symbol>`)
            .join("");
        document.body.insertAdjacentHTML("afterbegin",
            `<svg xmlns="http://www.w3.org/2000/svg" style="display:none" aria-hidden="true">${symbols}</svg>`);
    }

    function icon(name, extraClass) {
        const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
        svg.setAttribute("class", "icon" + (extraClass ? " " + extraClass : ""));
        svg.setAttribute("aria-hidden", "true");
        const use = document.createElementNS("http://www.w3.org/2000/svg", "use");
        use.setAttribute("href", "#i-" + name);
        svg.append(use);
        return svg;
    }

    // ---------- DOM ----------
    function el(tag, className, text) {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text !== undefined && text !== null) node.textContent = text;
        return node;
    }

    // ---------- theme ----------
    function currentTheme() {
        return document.documentElement.dataset.theme || "dark";
    }

    function setTheme(theme) {
        document.documentElement.dataset.theme = theme;
        localStorage.setItem("sentinel.theme", theme);
        document.querySelectorAll("[data-theme-toggle]").forEach(syncThemeButton);
        document.dispatchEvent(new CustomEvent("themechange", { detail: theme }));
    }

    function syncThemeButton(button) {
        const dark = currentTheme() === "dark";
        button.replaceChildren(icon(dark ? "sun" : "moon"));
        button.setAttribute("aria-label", dark ? "Switch to light theme" : "Switch to dark theme");
        button.title = button.getAttribute("aria-label");
    }

    // ---------- API ----------
    const params = new URLSearchParams(location.search);
    if (params.get("api")) localStorage.setItem("sentinel.api", params.get("api"));
    const API = (localStorage.getItem("sentinel.api") || "http://localhost:8080").replace(/\/+$/, "");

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

    // ---------- formatting ----------
    const nf = new Intl.NumberFormat();

    function number(n) {
        if (n === null || n === undefined) return "-";
        return Math.abs(n) >= 10000
            ? new Intl.NumberFormat(undefined, { notation: "compact", maximumFractionDigits: 1 }).format(n)
            : nf.format(n);
    }

    function percent(ratio) {
        return ratio === null || ratio === undefined ? "-" : Math.round(ratio * 100) + "%";
    }

    function duration(seconds) {
        if (seconds === null || seconds === undefined) return "-";
        if (seconds < 60) return Math.max(0, Math.round(seconds)) + "s";
        if (seconds < 3600) {
            const m = Math.floor(seconds / 60), s = Math.round(seconds % 60);
            return s ? `${m}m ${s}s` : `${m}m`;
        }
        const h = Math.floor(seconds / 3600), m = Math.round((seconds % 3600) / 60);
        return m ? `${h}h ${m}m` : `${h}h`;
    }

    function relativeTime(iso) {
        if (!iso) return "-";
        const diff = (Date.now() - new Date(iso).getTime()) / 1000;
        if (diff < 45) return "just now";
        if (diff < 3600) return Math.round(diff / 60) + " min ago";
        if (diff < 86400) return Math.round(diff / 3600) + " h ago";
        if (diff < 7 * 86400) return Math.round(diff / 86400) + " d ago";
        return new Date(iso).toLocaleDateString();
    }

    function dateTime(iso) {
        return iso ? new Date(iso).toLocaleString(undefined, {
            month: "short", day: "numeric", hour: "2-digit", minute: "2-digit", second: "2-digit",
        }) : "-";
    }

    function humanize(value) {
        if (!value) return "-";
        const text = String(value).toLowerCase().replace(/_/g, " ");
        return text.charAt(0).toUpperCase() + text.slice(1);
    }

    // ---------- boot ----------
    function boot() {
        injectSprite();
        document.querySelectorAll(".api-base").forEach((node) => { node.textContent = API; });
        document.querySelectorAll("[data-theme-toggle]").forEach((button) => {
            syncThemeButton(button);
            button.addEventListener("click", () => setTheme(currentTheme() === "dark" ? "light" : "dark"));
        });
    }

    if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", boot);
    } else {
        boot();
    }

    window.Sentinel = { API, api, icon, el, number, percent, duration, relativeTime, dateTime, humanize, currentTheme };
})();
