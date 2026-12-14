# /// script
# requires-python = ">=3.11"
# dependencies = [
#   "pydantic>=2.0",
# ]
# ///

from __future__ import annotations

import argparse
import ast
import json
import math
import re
import sys
import tempfile
import tomllib
from collections import defaultdict
from dataclasses import asdict, dataclass
from datetime import datetime
from pathlib import Path
from typing import Any

from pydantic import BaseModel, Field, ValidationError, field_validator

PYPI_TO_IMPORT_ALIASES: dict[str, str] = {
    "beautifulsoup4": "bs4",
    "pillow": "pil",
    "pydantic": "pydantic",
    "pyyaml": "yaml",
    "scikit_learn": "sklearn",
}

SAFE_EVENT_SLUG_RE = re.compile(r"^[A-Za-z0-9_.:/-]{1,96}$")
SSN_LIKE_DIGITS_RE = re.compile(r"(?:\b\d{3}-\d{2}-\d{4}\b|\d{7,})")


class LogEntry(BaseModel):
    timestamp: str = Field(min_length=1)
    event: str = Field(min_length=1, max_length=96)
    latency_ms: float = Field(ge=0.0)
    token_count: int | None = Field(default=None, ge=0)
    status: str | None = None

    @field_validator("timestamp")
    @classmethod
    def check_iso8601_timestamp(cls, value: str) -> str:
        cleaned = value.strip()
        try:
            datetime.fromisoformat(cleaned.replace("Z", "+00:00"))
        except ValueError as exc:
            raise ValueError(f"Invalid ISO-8601 timestamp: {value!r}") from exc
        return cleaned

    @field_validator("event")
    @classmethod
    def check_zero_phi_event_slug(cls, value: str) -> str:
        cleaned = value.strip()
        if not SAFE_EVENT_SLUG_RE.fullmatch(cleaned) or SSN_LIKE_DIGITS_RE.search(cleaned):
            raise ValueError("event must be a safe Zero-PHI telemetry slug without spaces or numeric IDs")
        if not any(ch.isalpha() for ch in cleaned):
            raise ValueError("event slug must contain at least one alphabetic character")
        return cleaned

    @field_validator("latency_ms")
    @classmethod
    def check_finite_latency(cls, value: float) -> float:
        if not math.isfinite(value):
            raise ValueError("latency_ms must be finite")
        return value


@dataclass(frozen=True, slots=True)
class TagBreakdown:
    event: str
    total_events: int
    error_count: int
    p50_latency_ms: float | None
    p95_latency_ms: float | None
    weighted_tokens_per_sec: float | None


@dataclass(frozen=True, slots=True)
class LogSummary:
    files_scanned: int
    unreadable_files: int
    total_events: int
    malformed_lines: int
    error_count: int
    p50_latency_ms: float | None
    p95_latency_ms: float | None
    weighted_tokens_per_sec: float | None
    by_event: tuple[TagBreakdown, ...] = ()


def validate_pep723_header(script_path: Path | None = None) -> dict[str, Any]:
    """Parse and validate this script's inline PEP 723 metadata block."""
    target = script_path or Path(__file__)
    source = target.read_text(encoding="utf-8")

    match = re.search(
        r"(?m)^# /// script\s*\n((?:#(?: .*)?\n)+?)^# ///\s*$",
        source,
    )
    if not match:
        raise ValueError("Missing or malformed '# /// script' PEP 723 header block.")

    raw_toml = "\n".join(
        line[2:] if line.startswith("# ") else line[1:]
        for line in match.group(1).splitlines()
    )
    metadata = tomllib.loads(raw_toml)

    if "requires-python" not in metadata:
        raise ValueError("PEP 723 header missing required 'requires-python' key.")

    deps = metadata.get("dependencies", [])
    if not isinstance(deps, list) or not all(isinstance(d, str) for d in deps):
        raise ValueError("PEP 723 'dependencies' must be a list of strings.")

    declared_imports: set[str] = set()
    for dep in deps:
        if not dep.strip():
            continue
        pkg_norm = (
            re.split(r"[<>=\!~;\[\s]", dep.strip(), maxsplit=1)[0]
            .lower()
            .replace("-", "_")
        )
        declared_imports.add(PYPI_TO_IMPORT_ALIASES.get(pkg_norm, pkg_norm))

    tree = ast.parse(source)
    imported_roots: set[str] = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for alias in node.names:
                imported_roots.add(alias.name.split(".")[0].lower())
        elif isinstance(node, ast.ImportFrom) and node.level == 0 and node.module:
            imported_roots.add(node.module.split(".")[0].lower())

    stdlib_names = getattr(sys, "stdlib_module_names", set())
    third_party_imports = imported_roots - stdlib_names - {"__future__"}
    missing_deps = third_party_imports - declared_imports
    if missing_deps:
        raise ValueError(
            f"Unlisted third-party imports in PEP 723 header: {sorted(missing_deps)}"
        )

    return metadata


def compute_percentile(latencies: list[float], percentile: float) -> float | None:
    """Compute nearest-rank percentile latency in milliseconds."""
    if not latencies:
        return None
    ordered = sorted(latencies)
    rank = math.ceil((percentile / 100.0) * len(ordered)) - 1
    bounded_index = max(0, min(rank, len(ordered) - 1))
    return ordered[bounded_index]


def compute_weighted_tps(entries: list[LogEntry]) -> float | None:
    """Compute token-weighted throughput: sum(tokens) / sum(latency_seconds)."""
    valid = [
        e for e in entries
        if e.token_count is not None and e.token_count > 0 and e.latency_ms > 0.0
    ]
    if not valid:
        return None
    total_tokens = sum(e.token_count for e in valid if e.token_count is not None)
    total_seconds = sum(e.latency_ms for e in valid) / 1_000.0
    if total_seconds <= 0.0:
        return None
    return round(total_tokens / total_seconds, 2)


def is_entry_error(entry: LogEntry) -> bool:
    """Classify failure strictly via status field, falling back to '_error' suffix."""
    if entry.status is not None:
        return entry.status.strip().lower() == "error"
    return entry.event.strip().lower().endswith("_error")


def _has_glob_magic(segment: str) -> bool:
    return any(ch in segment for ch in ("*", "?", "["))


def resolve_log_files(target: str | Path | None) -> list[Path]:
    """Resolve and deduplicate a file path, directory, or cross-platform glob pattern."""
    if target is None:
        return []
    raw_str = str(target).strip()
    if not raw_str:
        return []

    path = Path(raw_str)
    parts = path.parts
    wildcard_idx = next(
        (idx for idx, part in enumerate(parts) if _has_glob_magic(part)),
        None,
    )

    candidates: list[Path]
    if wildcard_idx is not None:
        anchor = Path(*parts[:wildcard_idx]) if wildcard_idx > 0 else Path(".")
        rel_pattern = str(Path(*parts[wildcard_idx:]))
        if not anchor.exists() or not anchor.is_dir():
            return []
        candidates = [p.resolve() for p in anchor.glob(rel_pattern) if p.is_file()]
    elif path.is_file():
        candidates = [path.resolve()]
    elif path.is_dir():
        candidates = [p.resolve() for p in path.glob("*.jsonl") if p.is_file()]
    else:
        return []

    return sorted(dict.fromkeys(candidates))


DEFAULT_LOG_PATTERN = str(Path("logs") / "logs*.jsonl")


def summarize_logs(
    target: str | Path | None = DEFAULT_LOG_PATTERN,
    include_breakdown: bool = False,
) -> LogSummary:
    """Parse matching JSONL log files and compute latency, error, and throughput metrics."""
    files = resolve_log_files(target)
    entries: list[LogEntry] = []
    malformed_lines = 0
    unreadable_files = 0
    files_scanned = 0

    for file_path in files:
        try:
            with file_path.open("r", encoding="utf-8") as handle:
                files_scanned += 1
                for raw_line in handle:
                    line = raw_line.strip()
                    if not line:
                        continue
                    try:
                        entries.append(LogEntry.model_validate_json(line))
                    except (ValidationError, ValueError):
                        malformed_lines += 1
        except (OSError, UnicodeDecodeError):
            unreadable_files += 1

    latencies = [e.latency_ms for e in entries]
    error_count = sum(1 for e in entries if is_entry_error(e))

    breakdown: tuple[TagBreakdown, ...] = ()
    if include_breakdown and entries:
        grouped: dict[str, list[LogEntry]] = defaultdict(list)
        for entry in entries:
            grouped[entry.event].append(entry)
        breakdown = tuple(
            TagBreakdown(
                event=event_key,
                total_events=len(group),
                error_count=sum(1 for e in group if is_entry_error(e)),
                p50_latency_ms=compute_percentile([e.latency_ms for e in group], 50.0),
                p95_latency_ms=compute_percentile([e.latency_ms for e in group], 95.0),
                weighted_tokens_per_sec=compute_weighted_tps(group),
            )
            for event_key, group in sorted(grouped.items())
        )

    return LogSummary(
        files_scanned=files_scanned,
        unreadable_files=unreadable_files,
        total_events=len(entries),
        malformed_lines=malformed_lines,
        error_count=error_count,
        p50_latency_ms=compute_percentile(latencies, 50.0),
        p95_latency_ms=compute_percentile(latencies, 95.0),
        weighted_tokens_per_sec=compute_weighted_tps(entries),
        by_event=breakdown,
    )


def run_self_tests() -> None:
    """Verify PEP 723 header validity, Zero-PHI slug enforcement, and edge-case parsing."""
    meta = validate_pep723_header(Path(__file__))
    assert "pydantic>=2.0" in meta["dependencies"]

    assert summarize_logs(None) == LogSummary(0, 0, 0, 0, 0, None, None, None)

    with tempfile.TemporaryDirectory() as tmp_dir:
        base = Path(tmp_dir)
        missing_summary = summarize_logs(base / "nonexistent" / "logs*.jsonl")
        assert missing_summary.files_scanned == 0
        assert missing_summary.p95_latency_ms is None

        sub = base / "2026-12"
        sub.mkdir()
        log_file = sub / "logs_2026_12_12.jsonl"
        ignored_file = sub / "other.jsonl"
        ignored_file.write_text(
            '{"timestamp": "2026-12-12T08:00:00Z", "event": "ok", "latency_ms": 9999.0}\n',
            encoding="utf-8",
        )

        lines = [
            "",
            "   ",
            "{corrupt json",
            '{"timestamp": "not-an-iso-timestamp", "event": "gemma4:e2b:triage", "latency_ms": 12.0}',
            '{"timestamp": "2026-12-12T08:01:00Z", "event": "gemma4:e2b:triage", "latency_ms": -5.0}',
            # Adversarial PHI inside event field (free-text name and SSN-like digits) MUST be rejected!
            '{"timestamp": "2026-12-12T08:01:30Z", "event": "Resident John Doe fell", "latency_ms": 40.0}',
            '{"timestamp": "2026-12-12T08:01:45Z", "event": "nano:123-45-6789", "latency_ms": 40.0}',
            '{"timestamp": "2026-12-12T08:02:00Z", "event": "gemini-nano:error_handling", "latency_ms": 100.0, "token_count": 20, "status": "ok"}',
            '{"timestamp": "2026-12-12T08:03:00Z", "event": "gemini-nano:triage_summary", "latency_ms": 400.0, "token_count": 80, "status": "ok"}',
            '{"timestamp": "2026-12-12T08:04:00Z", "event": "gemini-nano:triage_summary", "latency_ms": 500.0, "token_count": 0, "status": "error"}',
        ]
        log_file.write_text("\n".join(lines) + "\n", encoding="utf-8")

        pattern = str(base / "2026-*" / "logs*.jsonl")
        summary = summarize_logs(pattern, include_breakdown=True)
        assert summary.files_scanned == 1
        assert summary.unreadable_files == 0
        assert summary.total_events == 3
        assert summary.malformed_lines == 5
        assert summary.error_count == 1
        assert summary.p50_latency_ms == 400.0
        assert summary.p95_latency_ms == 500.0
        assert summary.weighted_tokens_per_sec == 200.0
        assert len(summary.by_event) == 2

        parsed_cli = parse_args(["--input", str(log_file), "--by-tag"])
        assert parsed_cli.resolved_target == str(log_file)


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Analyze local AI JSONL latency telemetry logs."
    )
    parser.add_argument(
        "target",
        nargs="?",
        default=None,
        help="File path, directory, or glob pattern (default: ./logs/logs*.jsonl)",
    )
    parser.add_argument(
        "--input",
        dest="input_target",
        default=None,
        help="Explicit JSONL file path, directory, or glob pattern.",
    )
    parser.add_argument(
        "--by-tag",
        action="store_true",
        help="Include per-model:tag p50/p95 latency and weighted tok/s breakdown.",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        help="Emit machine-readable JSON summary.",
    )
    parser.add_argument(
        "--self-test",
        action="store_true",
        help="Run internal PEP 723 header validation and edge-case assertions.",
    )
    ns = parser.parse_args(argv)
    ns.resolved_target = ns.input_target or ns.target or DEFAULT_LOG_PATTERN
    return ns


def main(argv: list[str] | None = None) -> None:
    args = parse_args(argv)
    if args.self_test:
        run_self_tests()
        print("All self-tests and PEP 723 header checks passed.")
        return

    summary = summarize_logs(args.resolved_target, include_breakdown=args.by_tag)
    if args.json:
        print(json.dumps(asdict(summary), indent=2))
    else:
        print(summary)


if __name__ == "__main__":
    main()
