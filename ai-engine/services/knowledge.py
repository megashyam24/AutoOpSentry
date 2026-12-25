"""Retrieval-augmented generation (RAG): find similar past incidents and what fixed them.

    backend /api/incidents/knowledge  ->  Documents  ->  Gemini embeddings (cached on disk)
                                                     ->  LangChain InMemoryVectorStore
    new failure  ->  embed query  ->  top-k by cosine similarity  ->  keep those above the threshold

Only closed incidents with a known fix are indexed: recovered by an automatic retry, or resolved by a
person with a note. So every resolution note written in the dashboard improves later diagnoses.

Retrieval is best effort. If the backend, the embedding model or the quota fails, retrieve() returns
nothing and the diagnosis goes ahead without context; it never raises.
"""

import hashlib
import json
import logging
import os
import threading
import time
from dataclasses import dataclass
from pathlib import Path

import httpx
from langchain_core.documents import Document
from langchain_core.embeddings import Embeddings
from langchain_core.vectorstores import InMemoryVectorStore

log = logging.getLogger(__name__)

MAX_QUERY_ERROR_CHARS = 2_000


def enabled() -> bool:
    return os.getenv("RAG_ENABLED", "true").lower() not in ("false", "0", "no", "off")


def backend_url() -> str:
    return os.getenv("SENTINEL_BACKEND_URL", "http://localhost:8080").rstrip("/")


def top_k() -> int:
    return int(os.getenv("RAG_TOP_K", "3"))


def min_similarity() -> float:
    # Measured with gemini-embedding-001: the same failure again ~0.90, the same kind of failure in
    # another workflow ~0.76, unrelated failures 0.61-0.72.
    return float(os.getenv("RAG_MIN_SIMILARITY", "0.75"))


def refresh_seconds() -> float:
    return float(os.getenv("RAG_REFRESH_SECONDS", "60"))


def cache_path() -> Path:
    return Path(os.getenv("EMBEDDING_CACHE_PATH", "data/embeddings.json"))


def document_text(workflow: str, node: str | None, error: str, category: str | None = None) -> str:
    """The text that is embedded, for stored incidents and new failures alike, so they compare well."""
    lines = [f"Workflow: {workflow}", f"Node: {node or 'unknown'}"]
    if category:
        lines.append(f"Category: {category}")
    lines.append(f"Error: {(error or '')[:MAX_QUERY_ERROR_CHARS]}")
    return "\n".join(lines)


class CachedEmbeddings(Embeddings):
    """Wraps an embedding model and keeps document vectors on disk, so each incident is embedded once.

    Queries (new failures) are not cached: each is new by definition.
    """

    def __init__(self, inner: Embeddings, path: Path):
        self.inner = inner
        self.path = path
        self._lock = threading.Lock()
        self._vectors: dict[str, list[float]] = {}
        if path.exists():
            try:
                self._vectors = json.loads(path.read_text(encoding="utf-8"))
            except (OSError, ValueError) as e:
                log.warning("Ignoring unreadable embedding cache %s: %s", path, e)

    @staticmethod
    def key(text: str) -> str:
        return hashlib.sha256(text.encode("utf-8")).hexdigest()

    def embed_documents(self, texts: list[str]) -> list[list[float]]:
        keys = [self.key(t) for t in texts]
        missing = [(k, t) for k, t in zip(keys, texts) if k not in self._vectors]
        if missing:
            vectors = self.inner.embed_documents([t for _, t in missing])
            with self._lock:
                for (k, _), v in zip(missing, vectors):
                    self._vectors[k] = list(v)
                self._save()
        return [self._vectors[k] for k in keys]

    def embed_query(self, text: str) -> list[float]:
        return self.inner.embed_query(text)

    def cached(self) -> int:
        return len(self._vectors)

    def _save(self) -> None:
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self.path.with_suffix(".tmp")
            tmp.write_text(json.dumps(self._vectors), encoding="utf-8")
            tmp.replace(self.path)
        except OSError as e:
            log.warning("Could not save the embedding cache to %s: %s", self.path, e)


@dataclass(frozen=True)
class SimilarIncident:
    id: int
    similarity: float
    workflow: str
    node: str | None
    category: str | None
    error: str
    root_cause: str | None
    fix: str


def _gemini_embeddings() -> Embeddings:
    from langchain_google_genai import GoogleGenerativeAIEmbeddings

    return GoogleGenerativeAIEmbeddings(
        model=os.getenv("EMBEDDING_MODEL", "gemini-embedding-001"),
        # 768 dimensions keep the cache small; retrieval quality is close to the full 3072.
        output_dimensionality=int(os.getenv("EMBEDDING_DIMENSIONS", "768")),
    )


class KnowledgeBase:
    """Past incidents in a vector store, refreshed from the backend at most every RAG_REFRESH_SECONDS."""

    ERROR_COOLDOWN_SECONDS = 60

    def __init__(self, embeddings: Embeddings | None = None, fetch=None):
        self._embeddings = embeddings
        self._fetch = fetch or self._fetch_from_backend
        self._lock = threading.Lock()
        self._store: InMemoryVectorStore | None = None
        self._entries: dict[int, dict] = {}
        self._fingerprint: tuple | None = None
        self._refreshed_at = 0.0
        self._paused_until = 0.0
        self.last_error: str | None = None
        self.last_error_at: float | None = None

    # ---------------------------------------------------------------- public

    def retrieve(self, workflow: str, node: str | None, error: str) -> list[SimilarIncident]:
        """Past incidents similar to this failure, most similar first. Never raises."""
        if not enabled() or time.time() < self._paused_until:
            return []
        try:
            self._refresh_if_due()
            if self._store is None or not self._entries:
                return []
            hits = self._store.similarity_search_with_score(document_text(workflow, node, error), k=top_k())
            threshold = min_similarity()
            similar = []
            for doc, score in hits:
                entry = self._entries.get(int(doc.metadata["id"]))
                if entry is not None and score >= threshold:
                    similar.append(self._similar(entry, score))
            self.last_error = None
            return similar
        except Exception as e:  # noqa: BLE001  retrieval must never stop a diagnosis
            self._failed(e)
            return []

    def status(self) -> dict:
        if not enabled():
            state = "DISABLED"
        elif self.last_error and time.time() < self._paused_until:
            state = "UNAVAILABLE"
        elif not self._entries:
            state = "EMPTY"
        else:
            state = "OK"
        return {
            "state": state,
            "documents": len(self._entries),
            "minSimilarity": min_similarity(),
            "lastError": self.last_error,
            "refreshedAgoSeconds": round(time.time() - self._refreshed_at) if self._refreshed_at else None,
        }

    # ---------------------------------------------------------------- internals

    def _refresh_if_due(self) -> None:
        if self._store is not None and time.time() - self._refreshed_at < refresh_seconds():
            return
        with self._lock:
            if self._store is not None and time.time() - self._refreshed_at < refresh_seconds():
                return
            entries = {int(e["id"]): e for e in self._fetch() if e.get("id") is not None}
            fingerprint = tuple(sorted((i, e.get("fix"), e.get("closedAt")) for i, e in entries.items()))
            if fingerprint != self._fingerprint:
                store = InMemoryVectorStore(embedding=self._embedding_model())
                if entries:
                    docs = [Document(
                        id=str(i),
                        page_content=document_text(e.get("workflow", ""), e.get("node"), e.get("error") or "",
                                                   e.get("category")),
                        metadata={"id": i},
                    ) for i, e in entries.items()]
                    store.add_documents(docs)
                self._store, self._entries, self._fingerprint = store, entries, fingerprint
                log.info("Knowledge base holds %d past incidents", len(entries))
            self._refreshed_at = time.time()

    def _embedding_model(self) -> Embeddings:
        if self._embeddings is None:
            self._embeddings = CachedEmbeddings(_gemini_embeddings(), cache_path())
        return self._embeddings

    @staticmethod
    def _fetch_from_backend() -> list[dict]:
        response = httpx.get(f"{backend_url()}/api/incidents/knowledge", timeout=3.0)
        response.raise_for_status()
        return response.json()

    def _failed(self, e: Exception) -> None:
        self.last_error = f"{type(e).__name__}: {str(e)[:200]}"
        self.last_error_at = time.time()
        self._paused_until = time.time() + self.ERROR_COOLDOWN_SECONDS
        log.warning("Similar-incident retrieval skipped: %s", self.last_error)

    @staticmethod
    def _similar(entry: dict, score: float) -> SimilarIncident:
        return SimilarIncident(
            id=int(entry["id"]),
            similarity=round(float(score), 3),
            workflow=entry.get("workflow") or "",
            node=entry.get("node"),
            category=entry.get("category"),
            error=(entry.get("error") or "")[:600],
            root_cause=entry.get("rootCause"),
            fix=(entry.get("fix") or "")[:600],
        )


def format_for_prompt(similar: list[SimilarIncident]) -> str:
    """Past incidents as plain text for the prompt. Empty list -> a clear 'none'."""
    if not similar:
        return "None found."
    blocks = []
    for s in similar:
        blocks.append("\n".join([
            f"[Incident #{s.id}] similarity {s.similarity:.2f} · workflow {s.workflow} · node {s.node or 'unknown'}"
            + (f" · {s.category}" if s.category else ""),
            f"Error: {s.error}",
            f"Diagnosed cause: {s.root_cause or 'unknown'}",
            f"What fixed it: {s.fix}",
        ]))
    return "\n\n".join(blocks)


_default: KnowledgeBase | None = None
_default_lock = threading.Lock()


def default() -> KnowledgeBase:
    global _default
    with _default_lock:
        if _default is None:
            _default = KnowledgeBase()
        return _default
