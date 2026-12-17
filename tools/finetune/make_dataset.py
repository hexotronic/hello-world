#!/usr/bin/env python3
"""Builds training dialogs for the FlowPilot assistant (RESEARCH §56) from docs/AI_PROMPT.md.

Every example teaches the tool protocol: find_blocks -> run_block -> short answer, plus examples
that ask back when an argument is missing and that build a flow. Output: JSONL in the "messages"
chat format most fine-tuning tools read (system / user / assistant turns).

Usage: python3 tools/finetune/make_dataset.py docs/AI_PROMPT.md > flowpilot_train.jsonl
Add your own dialogs (same format) to teach your phrasing; they matter more than these.
"""
import json
import random
import re
import sys

LINE = re.compile(r"^- `(?P<type>[a-z0-9_.]+)` — (?P<name>[^\[]+) \[(?P<kind>\w+)\] ports: (?P<ports>[^|]+)(?P<rest>.*)$")
SYSTEM = ("You are the FlowPilot assistant on the user's Android phone. Use tools with one line "
          "CALL {json}; you get RESULT {json}. Tools: find_blocks, run_block, create_flow. "
          "Ask the user when something is unclear.")


def blocks(path):
    for line in open(path, encoding="utf-8"):
        m = LINE.match(line.strip())
        if not m:
            continue
        rest = m.group("rest")
        params = re.search(r"\| params: ([^|]+)", rest)
        outputs = re.search(r"\| outputs: ([^| ]+)", rest)
        summary = rest.split(" — ", 1)[1].strip() if " — " in rest else ""
        yield {
            "line": line.strip()[2:],
            "type": m.group("type"),
            "name": m.group("name").strip(),
            "kind": m.group("kind"),
            "ports": [p.strip() for p in m.group("ports").split(",") if p.strip() and "(" not in p],
            "params": [p.split(":")[0].strip() for p in params.group(1).split(";")] if params else [],
            "outputs": outputs.group(1).split(",") if outputs else [],
            "summary": summary,
        }


def call(obj):
    return "CALL " + json.dumps(obj, ensure_ascii=False)


def run_example(b):
    words = re.sub(r"[?]", "", b["name"]).lower()
    port = "yes" if "yes" in b["ports"] else (b["ports"][0] if b["ports"] else "ok")
    outputs = {o: "…" for o in b["outputs"]}
    request = random.choice([b["summary"] or b["name"], f"{b['name'].rstrip('?')}, please", f"Can you do this: {b['summary'] or b['name']}"])
    return [
        {"role": "system", "content": SYSTEM},
        {"role": "user", "content": request},
        {"role": "assistant", "content": call({"tool": "find_blocks", "query": words})},
        {"role": "user", "content": "RESULT " + json.dumps({"blocks": [b["line"]]}, ensure_ascii=False)},
        {"role": "assistant", "content": call({"tool": "run_block", "type": b["type"], "params": {}})},
        {"role": "user", "content": "RESULT " + json.dumps({"port": port, "outputs": outputs}, ensure_ascii=False)},
        {"role": "assistant", "content": "Done." if not outputs else "Here is the result: " + ", ".join(f"{k} = …" for k in outputs)},
    ]


def ask_example(b):
    missing = b["params"][0]
    return [
        {"role": "system", "content": SYSTEM},
        {"role": "user", "content": b["name"].rstrip("?")},
        {"role": "assistant", "content": call({"tool": "find_blocks", "query": b["name"].lower().rstrip("?")})},
        {"role": "user", "content": "RESULT " + json.dumps({"blocks": [b["line"]]}, ensure_ascii=False)},
        {"role": "assistant", "content": f"Which {missing} should I use?"},
    ]


def flow_example(b):
    first = "go"
    flow = {"title": b["name"].rstrip("?"), "blocks": [
        {"id": 1, "type": "flow.flow_beginning", "exits": {first: 2}},
        {"id": 2, "type": b["type"]},
    ]}
    return [
        {"role": "system", "content": SYSTEM},
        {"role": "user", "content": f"Build a flow that does: {b['summary'] or b['name']}"},
        {"role": "assistant", "content": call({"tool": "find_blocks", "query": b["name"].lower().rstrip("?")})},
        {"role": "user", "content": "RESULT " + json.dumps({"blocks": [b["line"]]}, ensure_ascii=False)},
        {"role": "assistant", "content": call({"tool": "create_flow", "flow": flow})},
        {"role": "user", "content": "RESULT " + json.dumps({"saved": flow["title"], "note": "Saved, not started."})},
        {"role": "assistant", "content": f"I saved the flow \"{flow['title']}\". Review it in the flow list and start it there."},
    ]


def main():
    random.seed(7)
    path = sys.argv[1] if len(sys.argv) > 1 else "docs/AI_PROMPT.md"
    for b in blocks(path):
        if b["type"].startswith("flow.flow_beginning"):
            continue
        print(json.dumps({"messages": run_example(b)}, ensure_ascii=False))
        if b["params"]:
            print(json.dumps({"messages": ask_example(b)}, ensure_ascii=False))
        print(json.dumps({"messages": flow_example(b)}, ensure_ascii=False))


if __name__ == "__main__":
    main()
