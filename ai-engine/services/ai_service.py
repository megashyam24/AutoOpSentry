import os
import json

from dotenv import load_dotenv
from google import genai


load_dotenv()

client = genai.Client(
    api_key=os.getenv("GEMINI_API_KEY")
)


def analyze_workflow_failure(workflow, execution_id, node, error):

    prompt = f"""
You are an AI operations assistant for an automation monitoring system
called AutoOps Sentinel.

Analyze the following workflow failure.

Workflow: {workflow}
Execution ID: {execution_id}
Failed Node: {node}
Error: {error}

Determine:

1. The likely root cause
2. Severity (LOW, MEDIUM, HIGH, CRITICAL)
3. Recommended action
4. Confidence score between 0 and 1

Return ONLY valid JSON.

Do not use Markdown.
Do not use ```json.
Do not include any explanation outside the JSON.

Use exactly this structure:

{{
    "rootCause": "...",
    "severity": "LOW",
    "recommendation": "...",
    "confidence": 0.0
}}
"""

    response = client.models.generate_content(
        model="gemini-3.6-flash",
        contents=prompt
    )

    result = response.text.strip()

    # Remove Markdown code fences if Gemini still returns them
    if result.startswith("```json"):
        result = result[7:]

    elif result.startswith("```"):
        result = result[3:]

    if result.endswith("```"):
        result = result[:-3]

    result = result.strip()

    # Convert Gemini's JSON string into a Python dictionary
    return json.loads(result)