"""Compare ordered screenshot states from local sequences/index.json.

The Android player advances series by taps. Here we validate the captured
layouts against their labelled order, without inferring game transition times.
"""
import json
from pathlib import Path


def _result(name, status, detail):
    return {"id": name, "status": status, "detail": detail}


def _index(rows):
    entries = {}
    for row in rows:
        if row["id"] in entries:
            raise ValueError("duplicate frame ID")
        entries[row["id"]] = row
    return entries


def _check(sequence, cases, actual):
    name = sequence["id"]
    frames = sequence["frames"]
    if len(frames) < 2 or len(_index(frames)) < 2:
        raise ValueError("at least two distinct frames required")
    order = [frame["order"] for frame in frames]
    if not all(isinstance(value, int) for value in order) or order != sorted(set(order)):
        raise ValueError("invalid capture order")
    observed = []
    problems = []
    for frame in frames:
        key = frame["id"]
        case = cases.get(key)
        if not case or case["sha256"] != frame["sha256"]:
            return _result(name, "BLOCKED", f"{key} missing or source hash changed")
        expected = frame["boxes"]
        if case["count"] != len(expected):
            return _result(name, "BLOCKED", f"{key} frame and sequence annotations disagree")
        row = actual.get(key)
        if not row or "error" in row or "count" not in row or "boxes" not in row:
            return _result(name, "BLOCKED", f"{key} missing replay evidence")
        observed.append(str(row["count"]))
        if row["count"] != len(expected) or len(row["boxes"]) != len(expected):
            problems.append(f"{key} expected {len(expected)} buttons")
            continue
        for i, (reference, box) in enumerate(zip(expected, row["boxes"]), 1):
            if len(reference) != 4 or len(box) != 4:
                raise ValueError("invalid button bounds")
            if any(abs(a - b) > 4 for a, b in zip(reference, box)):
                problems.append(f"{key} button {i} outside 4 px tolerance")
    detail = sequence["label"] + " · observed " + " → ".join(observed)
    if problems:
        return _result(name, "FAIL", detail + " · " + ", ".join(problems))
    return _result(name, "PASS", detail + " · ordered button bounds match")


def evaluate(library: Path, cases: list[dict], actual: list[dict]) -> list[dict]:
    """Join by replay ID, reconstruct the labelled order and validate every state."""
    try:
        sequences = json.loads((library / "sequences" / "index.json").read_text(encoding="utf-8-sig"))
        if not isinstance(sequences, list) or not sequences:
            raise ValueError("empty sequence index")
        expected = _index(cases)
        observed = _index(actual)
        return [_check(group, expected, observed) for group in _index(sequences).values()]
    except (OSError, KeyError, TypeError, ValueError, AttributeError) as error:
        return [_result("SEQ-INDEX", "BLOCKED", f"Missing or invalid sequence inputs ({type(error).__name__})")]
