"""Measure synthetic ExtensionDeliveryLoopTest frames, without printing message content.

Usage: python3 measure-replay.py FRAME_DIRECTORY INSTRUMENTATION_LOG
Requires tiktoken and the cached o200k_base encoding. This is not provider billing.
"""

import argparse
import json
from pathlib import Path

import tiktoken


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("frames", type=Path)
    parser.add_argument("log", type=Path)
    args = parser.parse_args()
    enc = tiktoken.get_encoding("o200k_base")

    def size(value):
        raw = value if isinstance(value, str) else json.dumps(
            value, ensure_ascii=False, separators=(",", ":")
        )
        return len(enc.encode(raw, disallowed_special=()))

    totals = [0] * 4
    calls = 0
    help_calls = 0
    print("step operation call_args result definition tool_history")
    for step in range(1, 20):
        frame = json.loads((args.frames / f"{step}.json").read_bytes())
        definition = frame.get("definition")
        pending = frame.get("result", {}).get("status") == "pending"
        expected = step in {13, 17} and pending
        if frame["step"] != step or (definition is None) != expected or (
            definition is not None and definition["name"] != "ext_dev"
        ):
            raise ValueError(f"unexpected fixture step {step}")
        call = frame.get("call", "")
        op = json.loads(call).get("op", "call_extension_tool") if call else "-"
        calls += int(bool(call))
        help_calls += int(op == "help")
        counts = [
            size(call),
            size(frame["result"]) if frame["result"] else 0,
            size({"type": "function", "function": definition}) if definition is not None else 0,
            size(frame["tool_history"]),
        ]
        print(step, op, *counts)
        totals = [old + count for old, count in zip(totals, counts)]
    print("sums -", *totals)
    print("calls", calls, "help", help_calls)
    protocols = set()
    for line in args.log.read_text(encoding="utf-8").splitlines():
        if "extDevDeclaration=" in line:
            proto, wire = line.split("extDevDeclaration=", 1)[1].split(" ", 1)
            protocols.add(proto)
            print(proto, size(json.loads(wire)), len(wire.encode()))
    if protocols != {"CHAT", "RESPONSES", "CLAUDE", "GOOGLE"}:
        raise ValueError("incomplete protocol capture")


if __name__ == "__main__":
    main()
