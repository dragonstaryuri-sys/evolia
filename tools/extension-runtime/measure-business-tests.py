"""Compare two matched ExtensionBusinessFlowTest traces. Requires tiktoken.

Run with SINGLE.json BATCH.json. Inputs contain synthetic test calls/results only.
Measures compact JSON independently for each call and receipt. No prompt, chat
envelope, model answer, cache, history retransmission or provider billing estimate.
"""
import argparse
import json
from pathlib import Path

import tiktoken


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read_trace(path, batch):
    frames = json.loads(path.read_bytes())
    require(len(frames) == (1 if batch else 5), "wrong number of fixture calls")
    plans, reports = [], []
    ids, revisions, candidates = set(), set(), set()
    for frame in frames:
        call, receipt = frame["call"], frame["result"]
        require(call["op"] == "test" and receipt["status"] == "ok", "unexpected operation")
        args = call["args"]
        ids.update((args["draft"], receipt["draft"]))
        revisions.update((args["rev"], receipt["rev"]))
        candidates.add(receipt["candidate_id"])
        if batch:
            plans.extend(args["suites"])
            reports.extend(receipt["reports"])
        else:
            plans.append({k: v for k, v in args.items() if k not in ("draft", "rev")})
            reports.append(receipt)

    require(len(ids) == len(revisions) == len(candidates) == 1, "candidate changed")
    require(len(plans) == len(reports) == 5, "missing groups")
    require(len({r["run_id"] for r in reports}) == 5, "duplicate run")
    require([p["tool_id"] for p in plans] == ["add", "range", "expenses", "range", "expenses"],
            "unexpected tools")
    for plan, report in zip(plans, reports):
        require(plan["tool_id"] == report["tool_id"] and report["result"] == "PASS", "test failed")
        require(not {"access", "synthetic", "rerun_id"}.intersection(plan), "unexpected test mode")
        require(report["simulated"] is False, "simulated outcome")
        count = len(plan["cases"]) + len(plan.get("steps", []))
        # Invalid arguments should be rejected before the script runs.
        expected_runs = [True] * len(plan.get("steps", [])) + [
            case["expect"].get("code") != "INVALID_ARGUMENTS" for case in plan["cases"]
        ]
        if batch:
            require(report["case_count"] == report["matched"] == count, "incomplete batch")
            require(report["executed"] == sum(expected_runs), "unexpected script runs")
        else:
            page = report["cases"]
            require(len(page) == min(8, count), "missing case page")
            require(all(r["matched"] for r in page) and
                    [r["executed"] for r in page] == expected_runs[:8], "unexpected case result")
    proposal = frames[-1]["result"]["progress"]["proposal_if_inapplicable"]
    require(proposal["op"] == "request_install" and
            proposal["args"] == dict(draft=receipt["draft"], rev=receipt["rev"],
                                     candidate_id=receipt["candidate_id"],
                                     exemptions=["tool:add:shared"]), "different review decision")
    return frames, plans, [(r["suite_id"], r["sections"]) for r in reports]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("single", type=Path)
    parser.add_argument("batch", type=Path)
    args = parser.parse_args()
    single, plan, proof = read_trace(args.single, False)
    batch, other_plan, other_proof = read_trace(args.batch, True)
    require(plan == other_plan and proof == other_proof, "test plans or results differ")
    encoding = tiktoken.get_encoding("o200k_base")

    def size(obj):
        return len(encoding.encode(json.dumps(obj, ensure_ascii=False, separators=(",", ":")),
                                   disallowed_special=()))

    print("mode calls groups args receipts combined")
    for name, frames in (("single", single), ("batch", batch)):
        calls = sum(size(f["call"]) for f in frames)
        results = sum(size(f["result"]) for f in frames)
        print(name, len(frames), len(plan), calls, results, calls + results)


if __name__ == "__main__":
    main()
