const resumeInput = document.getElementById("resume");
const fileName = document.getElementById("file-name");
const findJobsButton = document.getElementById("findJobs");
const status = document.getElementById("status");

// Show selected file name
resumeInput.addEventListener("change", function () {
    if (resumeInput.files.length > 0) {
        fileName.textContent = resumeInput.files[0].name;
    } else {
        fileName.textContent = "Choose your resume";
    }
});

// Upload resume to n8n webhook
findJobsButton.addEventListener("click", async function () {

    const file = resumeInput.files[0];

    if (!file) {
        status.textContent = "Please select a resume first.";
        return;
    }

    if (file.type !== "application/pdf") {
        status.textContent = "Please upload a PDF resume.";
        return;
    }

    const formData = new FormData();
    formData.append("Resume", file);

    findJobsButton.disabled = true;
    status.textContent = "Uploading resume and starting AI Job Finder...";

    try {
        const response = await fetch("http://localhost:5678/webhook/ai-jobfinder", {
            method: "POST",
            body: formData
        });

        if (!response.ok) {
            throw new Error("n8n returned HTTP " + response.status);
        }

        const result = await response.json();
        console.log("n8n response:", result);

        status.textContent = "✅ Job Finder workflow started successfully!";
    } catch (error) {
        console.error("Request failed:", error);
        status.textContent = "❌ Failed to start Job Finder: " + error.message;
    } finally {
        findJobsButton.disabled = false;
    }

});