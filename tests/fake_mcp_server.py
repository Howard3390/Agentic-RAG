"""Small MCP server used to verify the Java workflow's real stdio transport.

The original search_dense fixture is preserved (chunk-001 / hotpotqa/doc-001) and the server
is extended with search_linear, search_local and scripted error/timeout/environment modes so
the three retrievers and failure handling can be exercised without real indexes.
"""

from __future__ import annotations

import asyncio
import os
import sys
import time
from pathlib import Path
from typing import Any

from mcp.server import MCPServer


mcp = MCPServer("fake-mcp-server")


async def _behave(query: str) -> dict[str, Any] | None:
    """Shared query-driven failure/timeout behavior. Returns an error payload if scripted."""
    lowered = query.lower()
    if "raise_error" in lowered:
        # Deliberately contains a private path and a fake secret to test sanitization.
        raise ValueError(
            "synthetic tool failure at C:\\Users\\private\\secret_dir\\tool.py "
            "api_key=sk-fake1234567890\nTraceback (most recent call last):"
        )
    if "slow" in lowered or "timeout" in lowered:
        if os.environ.get("FAKE_SPAWN_CHILD") == "1":
            pid_file = os.environ.get("FAKE_CHILD_PID_FILE", "")
            if pid_file:
                import subprocess

                subprocess.Popen(
                    [sys.executable, os.path.abspath(__file__), "--worker-child", pid_file],
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    stdin=subprocess.DEVNULL,
                )
        await asyncio.sleep(float(os.environ.get("FAKE_DELAY_SECONDS", "5")))
    if "status_failure" in lowered:
        return {"status": "failure", "message": "synthetic failure at /home/private/index"}
    return None


@mcp.tool()
async def search_dense(query: str, chunk_top_k: int = 10, max_total_tokens: int = 20000) -> dict:
    """Return a source-grounded retrieval fixture."""
    error = await _behave(query)
    if error is not None:
        return error
    lowered = query.lower()
    if "bad_mode" in lowered:
        metadata = {"query_mode": "global"}
    else:
        metadata = {"query_mode": "naive"}
    if "missing_source" in lowered:
        chunks = [{"content": "text", "chunk_id": "chunk-001"}]
    elif "env" in lowered:
        chunks = [
            {
                "content": (
                    "ENV|INDEX_DIR=" + os.environ.get("LIGHTRAG_INDEX_DIR", "")
                    + "|ENV_FILE=" + os.environ.get("LIGHTRAG_ENV_FILE", "")
                    + "|SOURCE_DIR=" + os.environ.get("LIGHTRAG_SOURCE_DIR", "")
                    + f"|chunk_top_k={chunk_top_k}|max_total_tokens={max_total_tokens}"
                ),
                "chunk_id": "chunk-env",
                "file_path": "hotpotqa/doc-env",
                "reference_id": "env-1",
            }
        ]
    else:
        chunks = [
            {
                "content": f"Evidence for {query}",
                "chunk_id": "chunk-001",
                "file_path": "hotpotqa/doc-001",
                "reference_id": "1",
            }
        ][:chunk_top_k]
    return {
        "status": "success",
        "message": "ok",
        "data": {
            "entities": [],
            "relationships": [],
            "chunks": chunks,
            "references": [{"reference_id": "1", "file_path": "hotpotqa/doc-001"}],
        },
        "metadata": metadata,
    }


@mcp.tool()
async def search_linear(query: str, dataset: str = "hotpotqa", top_k: int = 10) -> dict:
    """Return a LinearRAG-style passage fixture."""
    error = await _behave(query)
    if error is not None:
        return error
    lowered = query.lower()
    if "missing_source" in lowered:
        return {
            "status": "success",
            "dataset": dataset,
            "passages": [{"content": "text", "source_id": "p1", "chunk_index": 1}],
        }
    content = f"Linear passage for {query} (dataset={dataset}, top_k={top_k})"
    if "env" in lowered:
        content += (
            " ENV|ROOT=" + os.environ.get("LINEARRAG_ROOT", "")
            + "|PYTHON=" + os.environ.get("LINEARRAG_PYTHON", "")
            + "|CACHE=" + os.environ.get("LINEARRAG_CACHE_DIR", "")
        )
    return {
        "status": "success",
        "dataset": dataset,
        "passages": [
            {
                "content": content,
                "source_id": "passage-001",
                "source_ref": "linear/doc-001",
                "chunk_index": 2,
                "score": 0.9,
            }
        ][:top_k],
    }


@mcp.tool()
async def search_local(
    query: str, top_k: int = 40, chunk_top_k: int = 10, max_total_tokens: int = 30000
) -> dict:
    """Return a LightRAG local-mode knowledge-graph fixture."""
    error = await _behave(query)
    if error is not None:
        return error
    lowered = query.lower()
    if "bad_mode" in lowered:
        metadata = {"query_mode": "naive"}
    else:
        metadata = {"query_mode": "local"}
    entities = [
        {
            "entity_name": "Joseph Glidden",
            "description": "Born January 18, 1813.",
            "source_id": "chunk-source-e1",
            "file_path": "hotpotqa/doc-1",
        }
    ]
    relationships = [
        {
            "src_id": "Joseph Glidden",
            "tgt_id": "Barbed Wire",
            "description": "Invented barbed wire.",
            "source_id": "chunk-source-r1",
            "file_path": "hotpotqa/doc-2",
        }
    ]
    if "missing_source" in lowered:
        chunks = [{"content": "text", "chunk_id": "c1"}]
    elif "env" in lowered:
        chunks = [
            {
                "content": (
                    "ENV|INDEX_DIR=" + os.environ.get("LIGHTRAG_INDEX_DIR", "")
                    + "|LLM_MODEL=" + os.environ.get("AGENTIC_RAG_LLM_MODEL", "")
                    + "|LLM_ENV=" + os.environ.get("AGENTIC_RAG_LLM_ENV_FILE", "")
                    + f"|top_k={top_k}|chunk_top_k={chunk_top_k}|max_total_tokens={max_total_tokens}"
                ),
                "chunk_id": "chunk-env",
                "file_path": "hotpotqa/doc-env",
            }
        ]
    else:
        chunks = [
            {
                "chunk_id": "c1",
                "content": "George V was born in 1865.",
                "file_path": "hotpotqa/doc-1",
                "reference_id": "7",
            }
        ][:chunk_top_k]
    return {
        "status": "success",
        "message": "ok",
        "data": {"entities": entities, "relationships": relationships, "chunks": chunks},
        "metadata": metadata,
    }


def _run_worker_child(pid_file: str) -> None:
    Path(pid_file).write_text(str(os.getpid()), encoding="utf-8")
    time.sleep(120)


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "--worker-child":
        _run_worker_child(sys.argv[2])
        sys.exit(0)
    _server_pid_file = os.environ.get("FAKE_SERVER_PID_FILE", "")
    if _server_pid_file:
        Path(_server_pid_file).write_text(str(os.getpid()), encoding="utf-8")
    mcp.run(transport="stdio")
