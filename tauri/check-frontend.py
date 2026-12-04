#!/usr/bin/env python3
"""Static checks for the two frontends.

Every bug shipped in this project so far was one of three shapes: a function that
was called but deleted, an element id that did not exist in the HTML, or a Tauri
API used with its v1 shape. All three are cheap to detect statically, so they are
checked here instead of only when a user reports a blank card.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).parent / "src"
PAIRS = [("main.js", "index.html"), ("popup.js", "popup.html")]

# Globals the webview provides; not our definitions.
BUILTINS = {
    "document", "window", "console", "setTimeout", "clearTimeout",
    "getComputedStyle", "requestAnimationFrame", "alert", "String", "Number",
    "Boolean", "Array", "Object", "JSON", "Promise", "Math", "Date", "Error",
    "if", "for", "while", "switch", "catch", "return", "typeof", "function",
    "async", "await",
}

errors = []

def strip_comments(src: str) -> str:
    """Remove // comments and /* */ blocks before scanning for calls."""
    src = re.sub(r"/\*.*?\*/", "", src, flags=re.S)
    src = re.sub(r"(?m)^\s*//.*$", "", src)
    return src


for js_name, html_name in PAIRS:
    raw_js = (ROOT / js_name).read_text(encoding="utf-8")
    js = strip_comments(raw_js)
    html = (ROOT / html_name).read_text(encoding="utf-8")

    defined = set(re.findall(r"(?:async\s+)?function\s+([A-Za-z_$][\w$]*)", js))
    defined |= set(re.findall(r"(?:const|let|var)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:async\s*)?(?:\(|function)", js))

    # Imports pulled out of the Tauri object count as definitions.
    defined |= set(re.findall(r"const\s*\{([^}]*)\}\s*=\s*window\.__TAURI__", js))
    flattened = set()
    for group in re.findall(r"const\s*\{([^}]*)\}\s*=", js):
        for part in group.split(","):
            name = part.split(":")[-1].strip()
            if name:
                flattened.add(name)
    defined |= flattened

    # Local arrow-function parameters, e.g. `(r) => r()`.
    defined |= set(re.findall(r"\(([A-Za-z_$][\w$]*)\)\s*=>", js))
    defined |= set(re.findall(r"([A-Za-z_$][\w$]*)\s*=>", js))

    # Called names, excluding method calls (preceded by a dot) and declarations.
    called = set(re.findall(r"(?<![\w$.])([A-Za-z_$][\w$]*)\s*\(", js))
    # Drop anything that appears right after `function` or `async function`.
    declared_inline = set(re.findall(r"(?:async\s+)?function\s+([A-Za-z_$][\w$]*)", js))
    unknown = sorted(called - defined - BUILTINS - declared_inline)
    if unknown:
        errors.append(f"{js_name}: calls undefined functions: {', '.join(unknown)}")

    # Element ids referenced through $("...").
    used_ids = set(re.findall(r'\$\("([\w-]+)"\)', js))
    html_ids = set(re.findall(r'id="([\w-]+)"', html))
    missing = sorted(used_ids - html_ids)
    if missing:
        errors.append(f"{js_name}: references ids absent from {html_name}: {', '.join(missing)}")

    # Tauri v1 shapes that silently yield undefined in v2.
    for bad in ["const { invoke", "window.__TAURI__.invoke", "window.__TAURI__.event.listen"]:
        for m in re.finditer(re.escape(bad), js):
            line = js[: m.start()].count("\n") + 1
            if bad == "const { invoke" and ".core" in js[m.start(): m.start() + 60]:
                continue
            errors.append(f"{js_name}:{line}: Tauri v1 API shape `{bad}`")

# Assigned-but-never-declared identifiers (a leftover assignment after a rename
# throws a ReferenceError on the first execution).
for js_name, _html in PAIRS:
    js = strip_comments((ROOT / js_name).read_text(encoding="utf-8"))
    declared = set(re.findall(r"(?:let|const|var)\s+([A-Za-z_$][\w$]*)", js))
    declared |= set(re.findall(r"(?:async\s+)?function\s+([A-Za-z_$][\w$]*)", js))
    declared |= set(re.findall(r"const\s*\{([^}]*)\}\s*=", js))
    flat = set()
    for group in re.findall(r"const\s*\{([^}]*)\}\s*=", js):
        for part in group.split(","):
            flat.add(part.split(":")[-1].strip())
    declared |= flat
    # Simple top-level assignments, excluding property writes.
    assigned = set(re.findall(r"(?m)^\s*([A-Za-z_$][\w$]*)\s*=[^=]", js))
    orphan = sorted(assigned - declared - BUILTINS)
    if orphan:
        errors.append(f"{js_name}: assigns undeclared names: {', '.join(orphan)}")

if errors:
    print("FRONTEND CHECK FAILED")
    for e in errors:
        print("  " + e)
    sys.exit(1)

print("frontend check: OK")
