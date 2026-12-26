"""Recompute Flash trial metrics without emitting prompts, arguments, IDs or results.

Pass the baseline CSV directory or a JSONL trace of provider frames and turn events.
Frame: turn,n,usage,calls[{id,op}],receipts[{id,status,code,...}]. Receipts are
from the next request and must pair by ID within the same turn, in order.
Event: turn,action,ms. A stop event pairs the final local receipts without counting
the unsent request or a model response. Durations exclude time between user actions.
"""

import argparse
import csv
import json
from collections import Counter, defaultdict
from pathlib import Path
import re


def require(condition, error):
    if not condition:
        raise ValueError(error)


def baseline(root):
    def rows(name):
        with (root / (name + ".csv")).open(encoding="utf-8-sig", newline="") as file:
            reader = csv.reader(file)
            next(reader)
            yield from reader

    calls = defaultdict(list)
    for row in rows("tools"):
        _, n, _, _, operation, _, state, result, *_ = row
        code = next((c for c in ("INVALID_ARGUMENTS", "LOOP_BLOCKED") if c in result), None)
        calls[int(n)].append((operation.removeprefix("ext_dev."), None if state == "未采集"
                              else {"status": state, "code": code}))
    frames = {}
    for row in rows("requests"):
        turn, n = row[:2]
        frames[int(n)] = (turn, tuple(map(int, row[6:11])), calls.pop(int(n), []))
    require(not calls, "unmatched baseline tool rows")
    times = {r[0]: int(r[3]) for r in rows("turns") if r[2] == "send"}
    return frames, times


def trial(path):
    frames, times = {}, {}
    pending = []
    for line in path.read_text(encoding="utf-8").splitlines():
        record = json.loads(line)
        turn = record["turn"]
        action = record.get("action")
        if action in ("send", "new", "resume", "stop"):
            times[turn] = record["ms"]
        if action is not None and action != "stop":
            continue
        n = len(frames) + 1
        receipts = record["receipts"]
        require(len(pending) == len(receipts), f"wrong receipt count before request {n}")
        for (original, identity, entries, op), reply in zip(pending, receipts):
            require(original == turn and reply["id"] == identity, f"wrong receipt before request {n}")
            entries.append((op, reply))
        if action == "stop":
            require("usage" not in record and "n" not in record, "unexpected provider frame on stop")
            pending = []
            continue
        require(record["n"] == n, "missing or duplicate request number")
        usage = record["usage"]
        counts = tuple(usage[key] for key in (
            "prompt_tokens", "prompt_cache_hit_tokens", "prompt_cache_miss_tokens",
            "completion_tokens", "total_tokens"))
        calls = []
        frames[n] = (turn, counts, calls)
        pending = [(turn, c["id"], calls, c.get("op", c["tool"])) for c in record["calls"]]
    for _, _, calls, op in pending:
        calls.append((op, None))
    return frames, times


def summarize(frames, times):
    stats = Counter()
    for turn, usage, calls in frames:
        require(re.fullmatch(r"C[1-3][a-zA-Z0-9_]*", turn), "unexpected turn label")
        prompt, hit, miss, completion, total = usage
        require(prompt + completion == total and hit + miss == prompt, "usage mismatch")
        stats.update(requests=1, calls=len(calls), prompt=prompt, cached=hit, uncached=miss,
                     completion=completion, tokens=total)
        invalid = 0
        for op, receipt in calls:
            if receipt is None:
                continue
            stats["receipts"] += 1
            code = receipt.get("code")
            if code == "INVALID_ARGUMENTS":
                invalid += 1
                stats["invalid"] += 1
            elif code == "LOOP_BLOCKED":
                reason = receipt.get("reason")
                stats[reason if reason in ("ROUND_LIMIT", "REPEATED") else "unknown_limit"] += 1
            if op == "help":
                stats["help"] += 1
        if invalid and invalid == len(calls):
            stats.update(invalid_only=1, invalid_only_tokens=total)
    labels = {turn for turn, _, _ in frames}
    stats["turns"] = len(labels)
    if labels <= times.keys():
        stats["turn_ms"] = sum(times[t] for t in labels)
    return dict(stats)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    args = parser.parse_args()
    frames, times = (baseline if args.source.is_dir() else trial)(args.source)
    require(frames, "empty input")
    values = list(frames.values())
    groups = {"total": summarize(values, times)}
    for name in sorted({r[0][:2] for r in values} | {r[0] for r in values}):
        groups[name] = summarize([r for r in values if r[0][:2] == name or r[0] == name], times)
    print(json.dumps(groups, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
