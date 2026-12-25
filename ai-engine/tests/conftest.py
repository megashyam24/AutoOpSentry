import pytest


@pytest.fixture(autouse=True)
def no_retrieval_unless_asked(monkeypatch):
    """Tests that are not about RAG must not try to reach the backend or the embedding model."""
    monkeypatch.setenv("RAG_ENABLED", "false")
