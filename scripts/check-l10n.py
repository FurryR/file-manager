#!/usr/bin/env python3
"""Check Android localization tables and runtime name lookups.

Checks: missing, extra, format, undefined, args, shadow; unused is opt-in.
`undefined` also fails on dynamic consumer keys that cannot be resolved statically:
an unanalysed lookup is not evidence that its resource exists. Constants, finite
if/when branches, enum key fields and key parameters passed to local helpers are
followed. Generic lookup implementations and direct forwarding callbacks are
checked at their callers, rather than treating parameter names as resource keys.

Usage: scripts/check-l10n.py [--module addons/folder] [--only undefined,args]
Module selectors accept paths, Gradle paths (:addons:folder), or unique names.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass, field
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
LOCALE_DIR = re.compile(r"^values-(?:[a-z]{2,3}(?:-r[A-Z]{2})?|b\+[A-Za-z0-9+]+)(?:-|$)")
QUALIFIERS = {"car", "desk", "land", "night", "notnight", "port", "television", "watch"}
FORMAT = re.compile(r"%(?:(\d+)\$)?([-#+ 0,(<]*)(\d+)?(?:\.\d+)?([tT][A-Za-z]|[A-Za-z%])")
DEFAULT_CHECKS = "missing,extra,format,undefined,args,shadow"
ALL_CHECKS = DEFAULT_CHECKS + ",unused"
KEY = re.compile(r'[A-Za-z_][A-Za-z_0-9]*\Z')
IDENTIFIER = re.compile(r"[A-Za-z_$][\w$]*|->|\?:|\?\.|::")


def modules() -> list[Path]:
    """Include source-only APIs: their dialogs may resolve host resources."""
    found = set()
    for source in ROOT.rglob("src/main"):
        if source.is_dir() and "build" not in source.relative_to(ROOT).parts:
            found.add(source.parent.parent)
    return sorted(found)


def resource_dirs(module: Path) -> list[Path]:
    return sorted(p for p in (module / "src/main/res").glob("values*") if p.is_dir())


@dataclass
class Table:
    strings: dict[str, str] = field(default_factory=dict)
    fixed: set[str] = field(default_factory=set)
    unformatted: set[str] = field(default_factory=set)


def read_strings(values_dir: Path) -> Table:
    table = Table()
    for xml in sorted(values_dir.glob("*.xml")):
        try:
            root = ET.parse(xml).getroot()
        except ET.ParseError as error:
            raise ValueError(f"{xml.relative_to(ROOT)}: {error}") from error
        for node in root.findall("string"):
            name = node.get("name")
            if not name:
                continue
            if name in table.strings:
                raise ValueError(f"{xml.relative_to(ROOT)}: duplicate string {name}")
            table.strings[name] = "".join(node.itertext())
            if node.get("translatable") == "false":
                table.fixed.add(name)
            if node.get("formatted") == "false":
                table.unformatted.add(name)
    return table


def placeholders(text: str) -> dict[int, set[str]]:
    """Java Formatter argument indices/types; %% and %n consume no argument."""
    result: dict[int, set[str]] = {}
    implicit, previous = 0, 0
    for match in FORMAT.finditer(text):
        explicit, flags, _, kind = match.groups()
        if kind in ("%", "n"):
            continue
        if "<" in flags:
            index = previous
        elif explicit:
            index = int(explicit)
        else:
            implicit += 1
            index = implicit
        previous = index
        result.setdefault(index, set()).add(kind)
    return result


@dataclass(frozen=True)
class Token:
    text: str
    start: int
    end: int


def tokens(text: str, start: int = 0, interpolation: bool = False) -> tuple[list[Token], int]:
    """Small Kotlin/Java lexer; retain calls inside Kotlin ${...} strings."""
    result = []
    i, braces = start, 0
    while i < len(text):
        ch = text[i]
        if ch.isspace():
            i += 1
            continue
        if text.startswith("//", i):
            end = text.find("\n", i)
            i = len(text) if end < 0 else end
            continue
        if text.startswith("/*", i):
            depth = 1
            i += 2
            while i < len(text) and depth:
                if text.startswith("/*", i):
                    depth += 1
                    i += 2
                elif text.startswith("*/", i):
                    depth -= 1
                    i += 2
                else:
                    i += 1
            continue
        if ch in ('"', "'"):
            begin = i
            quote = '"""' if text.startswith('"""', i) else ch
            i += len(quote)
            inner = []
            while i < len(text):
                if text.startswith(quote, i):
                    i += len(quote)
                    break
                if text.startswith("${", i) and ch == '"':
                    nested, i = tokens(text, i + 2, True)
                    inner.extend(nested)
                elif text[i] == "\\" and len(quote) == 1:
                    i += 2
                else:
                    i += 1
            result.append(Token(text[begin:i], begin, i))
            result.extend(inner)
            continue
        if interpolation and ch == "}" and braces == 0:
            return result, i + 1
        if ch == "{":
            braces += 1
        elif ch == "}":
            braces -= 1
        match = IDENTIFIER.match(text, i)
        end = match.end() if match else i + 1
        result.append(Token(text[i:end], i, end))
        i = end
    return result, i


def closing(ts: list[Token], start: int) -> int:
    pairs = {"(": ")", "[": "]", "{": "}"}
    stack = []
    for i in range(start, len(ts)):
        value = ts[i].text
        if value in pairs:
            stack.append(pairs[value])
        elif stack and value == stack[-1]:
            stack.pop()
            if not stack:
                return i
    return len(ts) - 1


def arguments(ts: list[Token]) -> list[list[Token]]:
    result, begin, i = [], 0, 0
    while i < len(ts):
        if ts[i].text in ("(", "[", "{"):
            i = closing(ts, i)
        elif ts[i].text == ",":
            if i > begin:
                result.append(ts[begin:i])
            begin = i + 1
        i += 1
    if begin < len(ts):
        result.append(ts[begin:])
    return result


@dataclass
class Call:
    name: str
    args: list[list[Token]]
    start: int
    end: int


@dataclass
class Function:
    name: str
    params: list[str]
    start: int
    end: int
    body: list[Token]


def expression_end(ts: list[Token], start: int, text: str, include_else: bool = True) -> int:
    i = start
    while i < len(ts):
        if i > start and "\n" in text[ts[i - 1].end:ts[i].start] and ts[i].text not in (".", "?:") and (not include_else or ts[i].text != "else"):
            break
        if ts[i].text in (";", "}"):
            break
        if ts[i].text in ("(", "[", "{"):
            i = closing(ts, i)
        i += 1
    return i


@dataclass
class Source:
    path: Path
    text: str
    ts: list[Token] = field(init=False)
    calls: list[Call] = field(default_factory=list)
    functions: list[Function] = field(default_factory=list)

    def __post_init__(self):
        self.ts, _ = tokens(self.text)
        declarations = set()
        for i, token in enumerate(self.ts):
            if token.text not in ("fun", "class"):
                continue
            if token.text == "class":
                opening = i + 2 if i + 2 < len(self.ts) and self.ts[i + 2].text == "(" else None
            else:
                opening = next((j for j in range(i + 1, len(self.ts)) if self.ts[j].text == "("), None)
            if opening is None:
                continue
            end = closing(self.ts, opening)
            name = self.ts[opening - 1].text
            declarations.add(opening)
            params = []
            for arg in arguments(self.ts[opening + 1:end]):
                colon = next((k for k, item in enumerate(arg) if item.text == ":"), None)
                params.append(arg[colon - 1].text if colon else "")
            body_start = end + 1
            while body_start < len(self.ts) and self.ts[body_start].text not in ("{", "=", "fun", "}", ";"):
                body_start += 1
            if body_start == len(self.ts) or self.ts[body_start].text not in ("{", "="):
                continue
            body_end = closing(self.ts, body_start) + 1 if self.ts[body_start].text == "{" else expression_end(self.ts, body_start + 1, self.text)
            body = self.ts[body_start:body_end]
            self.functions.append(Function(name, params, token.start, body[-1].end, body))
        for i in range(1, len(self.ts)):
            if self.ts[i].text != "(" or i in declarations or not KEY.fullmatch(self.ts[i - 1].text):
                continue
            begin = i - 1
            while begin >= 2 and self.ts[begin - 1].text in (".", "?.") and KEY.fullmatch(self.ts[begin - 2].text):
                begin -= 2
            end = closing(self.ts, i)
            self.calls.append(Call("".join(t.text for t in self.ts[begin:i]), arguments(self.ts[i + 1:end]), self.ts[begin].start, self.ts[end].end))


def sources(module: Path) -> list[Source]:
    root = module / "src/main"
    return [Source(p, p.read_text(encoding="utf-8")) for p in sorted(root.rglob("*")) if p.suffix in (".kt", ".java")]


def key_values(ts: list[Token], bindings: dict[str, set[str]], text: str | None = None) -> set[str] | None:
    """Evaluate finite keys, never strings appearing only in an if condition."""
    if len(ts) > 2 and ts[1].text == "=":
        ts = ts[2:]  # named argument
    if not ts:
        return None
    if len(ts) == 1 and ts[0].text.startswith('"'):
        literal = ts[0].text[1:-1]
        return {literal} if KEY.fullmatch(literal) else None
    if ts[0].text == "if" and len(ts) > 2 and ts[1].text == "(":
        begin = closing(ts, 1) + 1
        depth, otherwise = 0, None
        for i in range(begin, len(ts)):
            if ts[i].text == "if":
                depth += 1
            elif ts[i].text == "else":
                if depth == 0:
                    otherwise = i
                    break
                depth -= 1
        if otherwise is not None:
            left = key_values(ts[begin:otherwise], bindings, text)
            right = key_values(ts[otherwise + 1:], bindings, text)
            return left | right if left is not None and right is not None else None
    if ts[0].text == "{" and ts[-1].text == "}":
        return key_values(ts[1:-1], bindings, text)
    if ts[0].text == "when" and text is not None:
        body = closing(ts, 1) + 1 if len(ts) > 1 and ts[1].text == "(" else 1
        if body >= len(ts) or ts[body].text != "{":
            return None
        end, i, values = closing(ts, body), body + 1, []
        while i < end:
            if ts[i].text in ("(", "[", "{"):
                i = closing(ts, i)
            elif ts[i].text == "->":
                begin = i + 1
                i = expression_end(ts, begin, text, include_else=ts[begin].text == "if")
                values.append(key_values(ts[begin:i], bindings, text))
            i += 1
        if values and all(value is not None for value in values):
            return set().union(*values)
    if all(KEY.fullmatch(t.text) or t.text in (".", "?.") for t in ts):
        return bindings.get(ts[-1].text)
    return None


def bindings_for(files: list[Source], helpers: set[str]) -> dict[str, set[str]]:
    bindings: dict[str, set[str]] = {}
    pending = []
    for source in files:
        ts = source.ts
        for i, token in enumerate(ts[:-2]):
            if token.text in ("val", "var") and KEY.fullmatch(ts[i + 1].text):
                equals = i + 2
                while equals < len(ts) and ts[equals].text not in ("=", ",", ")", "{", "}"):
                    equals += 1
                if equals < len(ts) and ts[equals].text == "=":
                    pending.append((ts[i + 1].text, ts[equals + 1:expression_end(ts, equals + 1, source.text)], source.text))
            if token.text == "enum" and ts[i + 1].text == "class":
                opening = i + 3
                if opening >= len(ts) or ts[opening].text != "(":
                    continue
                end = closing(ts, opening)
                fields = arguments(ts[opening + 1:end])
                names = [next((arg[k - 1].text for k in range(1, len(arg)) if arg[k].text == ":"), "") for arg in fields]
                body_start = end + 1
                if body_start >= len(ts) or ts[body_start].text != "{":
                    continue
                j, body_end = body_start + 1, closing(ts, body_start)
                while j < body_end and ts[j].text != ";":
                    if j + 1 < body_end and ts[j + 1].text == "(":
                        close = closing(ts, j + 1)
                        for name, value in zip(names, arguments(ts[j + 2:close])):
                            pending.append((name, value, source.text))
                            pending.append((f"{ts[i + 2].text}.{ts[j].text}.{name}", value, source.text))
                        j = close
                    j += 1
        for function in source.functions:
            if function.name in helpers | {"get", "text", "getIdentifier"}:
                continue
            for caller in files:
                for call in caller.calls:
                    if call.name.split(".")[-1] == function.name:
                        pending.extend((name, arg, caller.text) for name, arg in zip(function.params, call.args))
    # Monotone finite propagation; cycles without a literal remain unresolved.
    while True:
        changed = False
        for name, expression, text in pending:
            values = key_values(expression, bindings, text)
            if values and not values <= bindings.get(name, set()):
                bindings.setdefault(name, set()).update(values)
                changed = True
        if not changed:
            return bindings


def lookup(call: Call, helpers: set[str]) -> bool:
    name = call.name.split(".")[-1]
    return name == "text" or name in helpers or bool(re.search(r"(?:Text|Strings)\.get$", call.name)) or (name == "getIdentifier" and len(call.args) > 1 and key_values(call.args[1], {}) == {"string"})


def helper_names(files: list[Source]) -> set[str]:
    # Discover wrappers by their implementation, rather than a closed list of
    # call spellings (which previously missed folderText and ctx.text).
    helpers = {"folderText"}  # Shared API: deliberately resolves only host strings.
    while True:
        added = set()
        for source in files:
            for function in source.functions:
                if function.name not in ("get", "text", "getIdentifier") and function.params and function.params[0] in ("name", "key"):
                    if any(function.start <= call.start < function.end and lookup(call, helpers) for call in source.calls):
                        added.add(function.name)
        if added <= helpers:
            return helpers
        helpers.update(added)


def fallback_helpers(files: list[Source], helpers: set[str]) -> set[str]:
    """Only wrappers that actually implement/delegate a fallback may use it."""
    result = set()
    while True:
        added = set()
        for source in files:
            for function in source.functions:
                if function.name not in helpers:
                    continue
                calls = [call for call in source.calls if function.start <= call.start < function.end and lookup(call, helpers)]
                if sum(call.name.split(".")[-1] == "getIdentifier" for call in calls) > 1 or any(call.name.split(".")[-1] in result | {"text"} or re.search(r"(?:Text|Strings)\.get$", call.name) for call in calls):
                    added.add(function.name)
        if added <= result:
            return result
        result.update(added)


def narrowed_keys(source: Source, call: Call, keys: set[str], bindings: dict[str, set[str]]) -> set[str]:
    """An enum's else arm excludes entries already handled by the same when."""
    expression = call.args[0]
    if len(expression) != 3 or expression[1].text != ".":
        return keys
    subject, _, member = (token.text for token in expression)
    ts = source.ts
    for i, token in enumerate(ts[:-2]):
        if token.text != "when" or ts[i + 1].text != "(":
            continue
        condition_end = closing(ts, i + 1)
        body = condition_end + 1
        if condition_end != i + 3 or ts[i + 2].text != subject or body >= len(ts) or ts[body].text != "{":
            continue
        end = closing(ts, body)
        if not ts[body].start < call.start < ts[end].end:
            continue
        excluded, in_else = set(), False
        j = body + 1
        while j < end and ts[j].start < call.start:
            if ts[j].text in ("(", "{", "["):
                j = closing(ts, j)
            elif ts[j].text == "->":
                in_else = ts[j - 1].text == "else"
                branch = j - 3
                while branch >= body and ts[branch + 1].text == ".":
                    name = f"{ts[branch].text}.{ts[branch + 2].text}.{member}"
                    excluded.update(bindings.get(name, set()))
                    if branch < body + 4 or ts[branch - 1].text != ",":
                        break
                    branch -= 4
            j += 1
        if in_else:
            keys = keys - excluded
    return keys


def wrapped_key_parameters(files: list[Source], helpers: set[str]) -> dict[str, set[int]]:
    result: dict[str, set[int]] = {}
    for source in files:
        for function in source.functions:
            if function.name in helpers | {"get", "text", "getIdentifier"}:
                continue
            for call in source.calls:
                if function.start <= call.start < function.end and lookup(call, helpers) and call.args and len(call.args[0]) == 1:
                    key = call.args[0][0].text
                    if key in function.params:
                        result.setdefault(function.name, set()).add(function.params.index(key))
    return result


def forwarding(source: Source, call: Call, helpers: set[str]) -> bool:
    if not call.args or len(call.args[0]) != 1:
        return False
    key = call.args[0][0].text
    for function in source.functions:
        if function.start <= call.start < function.end and function.name in helpers | {"text", "get"} and key in function.params:
            return True
    # A pure bridge such as RemoteStrings.install { key, args -> app.text(key, *args) }.
    for match in re.finditer(r"\{\s*(\w+)(?:\s*,\s*\w+)*\s*->\s*[\w.]+\(\s*\1\s*(?:,\s*\*?\w+\s*)?\)\s*}", source.text):
        if match.start() <= call.start < call.end <= match.end():
            return True
    return False


def table_owner(module: Path) -> Path:
    relative = module.relative_to(ROOT).parts
    return ROOT.joinpath(*relative[:2]) if relative[0] == "addons" and len(relative) > 1 else module


def check(module: Path, only: set[str], tables: dict[Path, Table], files: list[Source], helpers: set[str], fallbacks: set[str], used: set[str]) -> list[str]:
    default = tables[module]
    host = tables.get(ROOT / "app", Table())
    report = []
    for directory in resource_dirs(module):
        qualifier = directory.name.removeprefix("values-").split("-")[0]
        if not LOCALE_DIR.match(directory.name) or qualifier in QUALIFIERS:
            continue
        locale = read_strings(directory)
        if "missing" in only:
            missing = sorted(default.strings.keys() - locale.strings.keys() - default.fixed)
            if missing:
                report.append(f"{directory.name}: missing {len(missing)}: {', '.join(missing)}")
        if "extra" in only:
            extra = sorted(locale.strings.keys() - default.strings.keys())
            if extra:
                report.append(f"{directory.name}: extra {len(extra)}: {', '.join(extra)}")
        if "format" in only:
            for key in sorted(default.strings.keys() & locale.strings.keys() - default.unformatted):
                want, got = placeholders(default.strings[key]), placeholders(locale.strings[key])
                if want != got:
                    report.append(f"{directory.name}: format {key}: {want} != {got}")
    bindings = bindings_for(files, helpers) if only & {"undefined", "args", "unused"} else {}
    owner = table_owner(module)
    own = tables.get(owner, default)
    wrappers = wrapped_key_parameters(files, helpers) if "undefined" in only else {}
    for source in files:
        for call in source.calls:
            if "undefined" in only and not lookup(call, helpers):
                for index in wrappers.get(call.name.split(".")[-1], set()):
                    if index < len(call.args) and key_values(call.args[index], bindings, source.text) is None:
                        expression = "".join(t.text for t in call.args[index])
                        where = f"{source.path.relative_to(module)}:{source.text.count(chr(10), 0, call.start) + 1}"
                        report.append(f"{where}: dynamic lookup parameter cannot be verified: {call.name}({expression})")
            if not lookup(call, helpers) or not call.args or forwarding(source, call, helpers):
                continue
            keys = key_values(call.args[0], bindings, source.text)
            where = f"{source.path.relative_to(module)}:{source.text.count(chr(10), 0, call.start) + 1}"
            if keys is None:
                if "undefined" in only:
                    expression = "".join(t.text for t in call.args[0])
                    report.append(f"{where}: dynamic lookup cannot be verified: {call.name}({expression})")
                continue
            keys = narrowed_keys(source, call, keys, bindings)
            used.update(keys)
            # folderText explicitly uses the HOST Context. A folder addon table
            # cannot rescue shared picker/dialog keys. AddonContext.text and the
            # editor/browser/terminal wrappers explicitly fall back to the host.
            name = call.name.split(".")[-1]
            host_only = name == "folderText" or module == ROOT / "addon-api"
            fallback = name == "text" or name in fallbacks or bool(re.search(r"(?:Text|Strings)\.get$", call.name))
            for key in sorted(keys):
                table = host if host_only or (fallback and key not in own.strings) else own
                if key not in table.strings:
                    if "undefined" in only:
                        report.append(f"{where}: undefined {key} ({'host' if host_only else 'addon/host' if fallback else 'own table'})")
                    continue
                if "args" in only and name != "getIdentifier":
                    signature = placeholders(table.strings[key])
                    required = max(signature, default=0)
                    supplied = len(call.args) - 1
                    spread = any(arg and arg[0].text == "*" for arg in call.args[1:])
                    if supplied < required and not spread:
                        report.append(f"{where}: args {key}: {supplied} argument(s), requires {required}")
    if "shadow" in only and owner != ROOT / "app" and owner == module and module.relative_to(ROOT).parts[0] == "addons":
        shared = sorted(default.strings.keys() & host.strings.keys())
        differing = [key for key in shared if default.strings[key] != host.strings[key]]
        if differing:
            report.append(f"values: shadows host {len(differing)}: {', '.join(differing)}")
    return report


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--module", help="module path or Gradle path, e.g. app or :addons:apk")
    parser.add_argument("--only", default=DEFAULT_CHECKS, help=f"comma separated checks ({ALL_CHECKS})")
    args = parser.parse_args()
    only = {item.strip() for item in args.only.split(",") if item.strip()}
    unknown = only - set(ALL_CHECKS.split(","))
    if not only or unknown:
        parser.error("--only requires known checks: " + (", ".join(sorted(unknown)) if unknown else ALL_CHECKS))
    all_modules = modules()
    targets = all_modules
    if args.module is not None:
        needle = args.module.removeprefix("./").strip("/:").replace(":", "/")
        targets = [module for module in all_modules if module.relative_to(ROOT).as_posix() == needle]
        if not targets and needle:
            targets = [module for module in all_modules if module.name == needle]
        if len(targets) != 1:
            parser.error(f"module selector must identify one module: {args.module!r}")
    try:
        tables = {module: read_strings(module / "src/main/res/values") for module in all_modules}
        need_sources = bool(only & {"undefined", "args", "unused"})
        by_module = {module: sources(module) for module in all_modules} if need_sources else {}
        all_sources = [source for files in by_module.values() for source in files]
        helpers = helper_names(all_sources)
        fallbacks = fallback_helpers(all_sources, helpers)
        used = set()
        reports = {}
        # Resolve all consumers for --only unused, but only report selected modules.
        for module in (all_modules if "unused" in only else targets):
            reports[module] = check(module, only, tables, by_module.get(module, []), helpers, fallbacks, used)
        if "unused" in only:
            for files in by_module.values():
                for source in files:
                    used.update(re.findall(r"R\.string\.([A-Za-z_0-9]+)", source.text))
            for module in targets:
                unused = sorted(tables[module].strings.keys() - used - tables[module].fixed)
                if unused:
                    reports[module].append(f"values: unused {len(unused)}: {', '.join(unused)}")
    except (ValueError, OSError) as error:
        print(f"localization scan failed: {error}", file=sys.stderr)
        return 2
    findings = 0
    for module in targets:
        if reports[module]:
            print(f"== {module.relative_to(ROOT)}")
            for line in reports[module]:
                print(f"   {line}")
            findings += len(reports[module])
    if findings:
        print(f"\n{findings} finding(s)")
        return 1
    print(f"no findings across {len(targets)} module(s)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
