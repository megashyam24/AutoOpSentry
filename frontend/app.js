// AI Job Finder: sends a resume to the n8n workflow, and shows what Sentinel does to protect it.

(function () {
    "use strict";

    const S = window.Sentinel;
    const WEBHOOK_URL = "http://localhost:5678/webhook/ai-jobfinder";
    const MAX_BYTES = 10 * 1024 * 1024;

    const resumeInput = document.getElementById("resume");
    const fileName = document.getElementById("file-name");
    const fileMeta = document.getElementById("file-meta");
    const findJobsButton = document.getElementById("findJobs");
    const status = document.getElementById("status");
    const dropzone = document.getElementById("dropzone");

    let selected = null;

    // ---------- progress steps ----------
    function setStep(current) {
        const order = ["choose", "send", "done"];
        const index = order.indexOf(current);
        document.querySelectorAll("#jf-steps li").forEach((li) => {
            const i = order.indexOf(li.dataset.step);
            li.classList.toggle("is-done", i < index || (current === "done" && i === index));
            li.classList.toggle("is-current", i === index && current !== "done");
        });
    }

    // ---------- messages ----------
    const TONE_ICON = { good: "check-circle", critical: "x-circle", warning: "alert", active: "loader" };

    function notify(tone, message, link) {
        status.hidden = false;
        status.className = "notice " + tone;
        const body = S.el("div", null, message);
        if (link) {
            body.append(document.createTextNode(" "));
            const a = S.el("a", null, link.text);
            a.href = link.href;
            body.append(a);
        }
        status.replaceChildren(S.icon(TONE_ICON[tone] || "alert"), body);
    }

    // ---------- file selection ----------
    function formatSize(bytes) {
        return bytes < 1024 * 1024 ? Math.max(1, Math.round(bytes / 1024)) + " KB" : (bytes / 1024 / 1024).toFixed(1) + " MB";
    }

    function choose(file) {
        selected = null;
        dropzone.classList.remove("has-file");
        fileName.textContent = "Drop your resume here, or browse";
        fileMeta.textContent = "PDF, up to 10 MB";
        document.getElementById("dz-icon").replaceChildren(S.icon("upload"));
        status.hidden = true;
        if (!file) return;

        const isPdf = file.type === "application/pdf" || /\.pdf$/i.test(file.name);
        if (!isPdf) {
            notify("warning", "That file isn't a PDF. Please choose a PDF resume.");
            return;
        }
        if (file.size > MAX_BYTES) {
            notify("warning", `That file is ${formatSize(file.size)}. Please choose a PDF under 10 MB.`);
            return;
        }
        selected = file;
        dropzone.classList.add("has-file");
        fileName.textContent = file.name;
        fileMeta.textContent = formatSize(file.size) + " · ready to send · click to change";
        document.getElementById("dz-icon").replaceChildren(S.icon("file"));
    }

    resumeInput.addEventListener("change", () => choose(resumeInput.files[0]));

    ["dragenter", "dragover"].forEach((type) => dropzone.addEventListener(type, (event) => {
        event.preventDefault();
        dropzone.classList.add("is-over");
    }));
    ["dragleave", "drop"].forEach((type) => dropzone.addEventListener(type, (event) => {
        event.preventDefault();
        dropzone.classList.remove("is-over");
    }));
    dropzone.addEventListener("drop", (event) => {
        const file = event.dataTransfer && event.dataTransfer.files[0];
        if (file) choose(file);
    });

    // ---------- send to n8n ----------
    findJobsButton.addEventListener("click", async () => {
        if (!selected) {
            notify("warning", "Choose a PDF resume first.");
            return;
        }

        const formData = new FormData();
        formData.append("Resume", selected);

        findJobsButton.disabled = true;
        setStep("send");
        notify("active", "Uploading your resume and starting the AI Job Finder workflow…");

        try {
            const response = await fetch(WEBHOOK_URL, { method: "POST", body: formData });
            if (!response.ok) throw new Error("n8n returned HTTP " + response.status);
            await response.text();
            setStep("done");
            notify("good", "The Job Finder workflow is running. Matching roles will arrive by email.");
        } catch (error) {
            setStep("choose");
            const unreachable = error instanceof TypeError;
            notify("critical",
                unreachable
                    ? "Couldn't reach n8n at localhost:5678. Is the n8n container running?"
                    : `The workflow didn't start (${error.message}). If it failed inside n8n, Sentinel has already caught it.`,
                { text: "See incidents", href: "dashboard.html#incidents" });
        } finally {
            findJobsButton.disabled = false;
        }
    });

    // ---------- Sentinel protection panel ----------
    async function loadProtection() {
        try {
            const stats = await S.api("/api/incidents/stats");
            const fix = stats.autoFix || {};
            document.getElementById("t-fixed").textContent = S.number(fix.recovered || 0);
            document.getElementById("t-rate").textContent = S.percent(fix.successRate);
            document.getElementById("t-mttr").textContent = S.duration(fix.avgRecoverySeconds);
        } catch (_) { /* backend offline: keep the dashes */ }

        const dot = document.getElementById("system-dot");
        const label = document.getElementById("system-label");
        try {
            const system = await S.api("/api/system/status");
            const down = system.components.filter((c) => c.state !== "UP").map((c) => c.name);
            dot.className = "dot live " + (system.overall === "UP" ? "good" : system.overall === "DEGRADED" ? "warning" : "critical");
            label.textContent = system.overall === "UP" ? "Sentinel is watching" : "Degraded: " + down.join(", ");
        } catch (_) {
            dot.className = "dot critical";
            label.textContent = "Sentinel offline";
        }
    }

    // ---------- this workflow's recent incidents ----------
    const OUTCOME = {
        RECOVERED: ["good", "check-circle", "Fixed automatically"],
        RESOLVED: ["neutral", "check", "Resolved by a person"],
        ESCALATED: ["serious", "alert", "Sent to you with the fix"],
        NOTIFY_FAILED: ["critical", "x-circle", "Alert not delivered"],
        RETRY_REQUESTED: ["active", "refresh", "Retrying automatically"],
    };

    async function loadHistory() {
        const list = document.getElementById("jf-history");
        try {
            const page = await S.api("/api/incidents?workflow=" + encodeURIComponent("AI Job Finder") + "&size=4");
            list.replaceChildren();
            const items = page.content || [];
            if (!items.length) {
                const li = S.el("li", "empty");
                li.append(S.icon("check-circle", "good"), S.el("span", null, "No failures so far. Sentinel will list them here if any happen."));
                list.append(li);
                return;
            }
            for (const i of items) {
                const [tone, iconName, label] = OUTCOME[i.status] || ["active", "loader", "Being analysed"];
                const li = S.el("li");
                const mark = S.el("span", tone);
                mark.append(S.icon(iconName));
                const link = S.el("a");
                link.href = "dashboard.html#incident/" + i.id;
                link.append(S.el("div", "h-title", label),
                    S.el("div", "h-sub", (i.category ? S.humanize(i.category) : "Diagnosing") +
                        (i.node && i.node !== "unknown" ? " at " + i.node : "")));
                const time = S.el("span", "h-time", S.relativeTime(i.receivedAt));
                time.title = S.dateTime(i.receivedAt);
                li.append(mark, link, time);
                list.append(li);
            }
        } catch (_) {
            const li = S.el("li", "empty");
            li.append(S.icon("x-circle", "critical"), S.el("span", null, "Can't reach Sentinel right now."));
            list.replaceChildren(li);
        }
    }

    loadHistory();
    setInterval(() => { if (!document.hidden) loadHistory(); }, 30000);
    loadProtection();
    setInterval(() => { if (!document.hidden) loadProtection(); }, 30000);
})();
