from flask import Flask, request, jsonify

from services.ai_service import analyze_workflow_failure


app = Flask(__name__)


@app.route("/analyze", methods=["POST"])
def analyze():

    data = request.get_json()

    if not data:
        return jsonify({
            "error": "Request body is required"
        }), 400

    required_fields = [
        "workflow",
        "executionId",
        "node",
        "error"
    ]

    for field in required_fields:

        if field not in data:
            return jsonify({
                "error": f"Missing field: {field}"
            }), 400

    try:

        result = analyze_workflow_failure(
            data["workflow"],
            data["executionId"],
            data["node"],
            data["error"]
        )

        return jsonify({
            "workflow": data["workflow"],
            "executionId": data["executionId"],
            "analysis": result
        })

    except Exception as e:

        return jsonify({
            "error": "AI analysis failed",
            "details": str(e)
        }), 500


if __name__ == "__main__":

    app.run(
        host="0.0.0.0",
        port=5000,
        debug=True
    )