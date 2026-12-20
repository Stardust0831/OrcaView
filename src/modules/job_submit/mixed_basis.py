"""Grouped assignments. All atom indices in stored rules and builders are zero-based."""

from __future__ import annotations

from collections import Counter
from copy import deepcopy
from dataclasses import dataclass
import hashlib
import math
import re

import numpy as np

from core.i18n import tr
from .basis_counts import SIZES
from .data import BASIS_MIN_VERSION, version_supports

REMOVE = "DelECP"
MODES = ("element", "atom", "group")


def signature(structure):
    h = hashlib.sha256(",".join(structure["symbols"]).encode())
    coords = structure.get("coords")
    if coords is not None:
        h.update(np.round(np.asarray(coords, dtype="<f8"), 6).tobytes())
    return h.hexdigest()


def atom_rule(entry):
    return entry.get("mode") in ("atom", "group") or entry.get("atom_index") is not None or "indices" in entry


def normalize(entry):
    rule = deepcopy(entry)
    i = rule.pop("atom_index", None)
    if i is not None:
        rule["indices"] = [i]
    if "elements" not in rule and rule.get("element"):
        rule["elements"] = [rule["element"]]
    rule.setdefault("mode", "atom" if atom_rule(rule) else "element")
    rule.setdefault("ecp_mode", "manual" if rule.get("ecp") else "inherit")
    return rule


def numbers(text, n):
    ids = set()
    for part in re.split(r"[,，;]+", text):
        if not part.strip():
            continue
        match = re.fullmatch(r"\s*(\d+)(?:\s*[-–]\s*(\d+))?\s*", part)
        if not match:
            raise ValueError(tr("原子序号应为整数或范围，例如 1-4, 7。"))
        start, end = int(match[1]), int(match[2] or match[1])
        if not 1 <= start <= end <= n:
            raise ValueError(tr("原子序号必须在 1 到 {size} 之间。", size=n))
        ids.update(range(start - 1, end))
    return sorted(ids)


def labels(ids):
    runs = []
    for i in sorted(set(ids)):
        if runs and runs[-1][1] == i:
            runs[-1][1] = i + 1
        else:
            runs.append([i + 1, i + 1])
    return ", ".join(str(a) if a == b else f"{a}-{b}" for a, b in runs)


def composition(symbols, ids):
    return "  ".join(f"{el} × {n}" for el, n in Counter(symbols[i] for i in ids).items())


def target(rule, symbols):
    rule = normalize(rule)
    if rule["mode"] == "element":
        return [i for i, s in enumerate(symbols) if s in rule.get("elements", ())]
    return sorted(set(i for i in rule.get("indices", ()) if type(i) is int and 0 <= i < len(symbols)))


def summary(entries, symbols):
    ids = {i for rule in entries for i in target(rule, symbols)}
    return tr("{n} 条规则 · {m} 个原子", n=len(entries), m=len(ids)) if entries else tr("未设置")


def _numeric(word):
    value = float(word.upper().replace("D", "E"))
    if not math.isfinite(value):
        raise ValueError
    return value


def definition(raw, elements, *, ecp=False):
    """Accept one verified shell block. Strip wrappers only after checking their target."""
    error = tr("请检查元素、壳层、系数和定义边界。")
    lines = [ln.partition("#")[0].strip() for ln in raw.splitlines()]
    lines = [ln for ln in lines if ln]
    if not lines:
        raise ValueError(error)
    gaussian = "****" in lines
    declared = ""
    try:
        if gaussian:
            if ecp or lines[-1] != "****":
                raise ValueError
            if lines[0] == "****":
                lines.pop(0)
            lines.pop()
            name, zero = lines.pop(0).split()
            if zero != "0":
                raise ValueError
            declared = name.title()
        else:
            if lines[0].casefold() == "%basis":
                lines.pop(0)
                if lines.pop().lower() != "end":
                    raise ValueError
            if lines[0].lower().startswith("new"):
                head = lines.pop(0).split()
                if (
                    len(head) > 2
                    or head[0].lower() != ("newecp" if ecp else "newgto")
                    or lines.pop().lower() != "end"
                ):
                    raise ValueError
                declared = head[1].title() if len(head) == 2 else ""
        if declared and set(elements) != {declared}:
            raise ValueError
        out = []
        if ecp:
            if not re.fullmatch(r"(?i)N_core\s+\d+", lines[0]) or not re.fullmatch(
                r"(?i)lmax\s+[spdfghi]", lines[1]
            ):
                raise ValueError
            out = lines[:2]
            lines = lines[2:]
        if not lines:
            raise ValueError
        while lines:
            head = lines.pop(0).split()
            shell = head[0].upper()
            if shell not in list("SPDFGHI") + (["SP"] if gaussian else []):
                raise ValueError
            count = int(head[1])
            if not 1 <= count <= len(lines) or len(head) != (3 if gaussian else 2):
                raise ValueError
            if gaussian and _numeric(head[2]) != 1:
                raise ValueError
            blocks = [[f"{l} {count}"] for l in shell]
            for i in range(1, count + 1):
                fields = lines.pop(0).split()
                if not gaussian and int(fields.pop(0)) != i:
                    raise ValueError
                vals = [_numeric(v) for v in fields]
                if len(vals) != (3 if ecp else 1 + len(shell)) or vals[0] <= 0:
                    raise ValueError
                if ecp and not vals[2].is_integer():
                    raise ValueError
                for col, block in enumerate(blocks):
                    terms = fields if ecp else [fields[0], fields[col + 1]]
                    block.append(f"{i} " + " ".join(t.upper().replace("D", "E") for t in terms))
            for block in blocks:
                out.extend(block)
        return "\n".join(out)
    except (ValueError, IndexError, OverflowError):
        raise ValueError(error) from None


def field(entry, name, elements):
    raw = entry.get("raw_" + name) or ""
    value = str(entry.get(name) or "").strip()
    if raw.strip() or "\n" in value:
        return definition(raw or value, elements, ecp=name == "ecp")
    if name == "basis" and value.casefold() in ("def2-ecp", "dhf-ecp"):
        raise ValueError(tr("仅为赝势"))
    if value and not re.fullmatch(r"[\w+*().,/ \-]+", value):
        raise ValueError(tr("基组或赝势名称含无效字符。"))
    return value


def matched_ecp(basis, el, version):
    from .basis_advice import canonical

    basis = canonical(basis)
    info = SIZES.get(basis, {}).get(el)
    if info is None or not version_supports(version, BASIS_MIN_VERSION.get(basis)):
        return None
    if not info[1]:
        return REMOVE
    if basis.lower().startswith("def2-"):
        return "def2-ECP"
    if basis.lower().startswith("dhf-"):
        return "dhf-ECP"
    return None


def ecp_info(primary, element, explicit):
    from .basis_advice import canonical

    if explicit == REMOVE:
        return "—", 0
    if explicit:
        if "\n" in explicit:
            num = re.search(r"(?i)n_core\s+(\d+)", explicit)
            return tr("自定义"), int(num[1]) if num else None
        ref = {"def2-ecp": "def2-SVP", "dhf-ecp": "dhf-SVP"}.get(explicit.lower())
        core = SIZES.get(ref, {}).get(element, (0, None))[1]
        return explicit, core or None
    base = canonical(primary)
    info = SIZES.get(base, {}).get(element)
    if not info:
        return "?", None
    if not info[1]:
        return "—", 0
    return matched_ecp(base, element, None) or "?", info[1]


@dataclass
class Resolution:
    elements: list
    atoms: dict
    problems: list
    owners: dict

    def flat(self):
        return self.elements + list(self.atoms.values())


def resolve(entries, symbols=(), *, primary="", version=None, structure=None):
    """Merge complementary assignments; reject inconsistent fields at equal precedence."""
    assignments, owners, problems = {}, {}, []
    fingerprint = signature(structure) if structure is not None else ""
    for index, item in enumerate(entries or (), 1):
        rule = normalize(item)

        def problem(msg):
            problems.append((index, tr("规则 {n} · {msg}", n=index, msg=msg)))

        atomic = atom_rule(rule)
        keys = list(dict.fromkeys(rule.get("indices" if atomic else "elements", [])))
        if atomic and rule.get("members") and len(keys) != len(rule["members"]):
            problem(tr("原子或结构已变化，请重新确认编号。"))
            continue
        if not keys:
            problem(tr("请选择目标。"))
            continue
        if atomic and (
            any(type(k) is not int or k < 0 or len(symbols) > 0 and k >= len(symbols) for k in keys)
            or rule.get("stale")
            or (fingerprint and rule.get("signature", fingerprint) != fingerprint)
        ):
            problem(tr("原子或结构已变化，请重新确认编号。"))
            continue
        if rule["mode"] == "group" and structure is not None:
            group = (structure.get("atom_groups") or {}).get(rule.get("group"), {})
            if set(group.get("atoms", [])) != set(keys):
                problem(tr("原子群成员已变化，请重新选择。"))
                continue
        els = rule.get("members", []) if atomic else keys
        if atomic and len(symbols):
            els = [symbols[k] for k in keys]
            if (rule.get("members") and els != rule["members"]) or (
                item.get("atom_index") is not None and item.get("element") and els != [item["element"]]
            ):
                problem(tr("原子或结构已变化，请重新确认编号。"))
                continue
        if atomic and not els:
            els = [rule.get("element", "")] * len(keys)
        try:
            basis = field(rule, "basis", els)
            ecp = field(rule, "ecp", els) if rule["ecp_mode"] == "manual" else ""
            if rule["ecp_mode"] == "manual" and not ecp:
                raise ValueError(tr("请填写手动赝势。"))
            if rule["ecp_mode"] == "none":
                ecp = REMOVE
            if not basis and not ecp and rule["ecp_mode"] != "auto":
                raise ValueError(tr("请选择轨道基组或赝势。"))
            if any(not re.fullmatch("[A-Z][a-z]?", e) for e in els if e):
                raise ValueError(tr("请选择目标。"))
        except ValueError as exc:
            problem(str(exc))
            continue
        for k, el in zip(keys, els):
            if rule["ecp_mode"] == "auto":
                ecp = matched_ecp(basis or primary, el, version)
                if ecp is None:
                    problem(tr("{el} 的 ECP 无法自动确定，请手动指定或继承。", el=el))
                    continue
            slot = assignments.setdefault(k, {"element": el, "basis": "", "ecp": ""})
            if atomic:
                slot["atom_index"] = k
            for name, value in (("basis", basis), ("ecp", ecp)):
                if not value:
                    continue
                prev = slot[name]
                if prev and prev.casefold() != value.casefold():
                    other = owners[k, name]
                    label = f"#{k + 1}" if atomic else k
                    problem(tr("与规则 {n} 在 {target} 上冲突。", n=other, target=label))
                    continue
                if not prev:
                    slot[name] = value
                    owners[k, name] = index
    return Resolution(
        [v for k, v in assignments.items() if isinstance(k, str)],
        {k: v for k, v in assignments.items() if type(k) is int},
        problems,
        owners,
    )


def materialize(res, symbols, primary):
    elements = {entry["element"]: entry for entry in res.elements}
    rows = []
    for i, el in enumerate(symbols):
        e, a = elements.get(el, {}), res.atoms.get(i, {})
        basis = a.get("basis") or e.get("basis") or primary
        ecp = a.get("ecp") or e.get("ecp") or ""
        owner = next(
            (res.owners[k, field] for k in (i, el) for field in ("basis", "ecp") if (k, field) in res.owners),
            0,
        )
        rows.append((el, basis, ecp, owner))
    return rows


def inheritance_conflict(step, cfg):
    return bool(
        step
        and cfg.get("inherit_geometry", True)
        and any(atom_rule(r) for r in cfg.get("custom_basis") or ())
    )


def summary_error(cfg, structure, step, version):
    if inheritance_conflict(step, cfg):
        return tr("单原子规则不能与上一步构型继承同时使用。请改用元素规则，或明确取消继承。")
    resolved = resolve(
        cfg.get("custom_basis"),
        structure["symbols"],
        primary=cfg.get("basis") or "",
        structure=structure,
        version=version,
    )
    return resolved.problems[0][1] if resolved.problems else ""


def directive(name, value, el=""):
    key = "NewGTO" if name == "basis" else "NewECP"
    if value == REMOVE and name == "ecp":
        return "DelECP" + (" " + el if el else "")
    head = key + (" " + el if el else "")
    if "\n" in value:
        return head + "\n" + "\n".join("  " + s for s in value.splitlines()) + "\nend"
    return f'{head} "{value}" end'


def directives(entry, element=False):
    return [
        directive(key, entry[key], entry["element"] if element else "")
        for key in ("basis", "ecp")
        if entry.get(key)
    ]


_CMD = re.compile(r"(?i)\b(NewGTO|NewECP|DelECP)\b")
_SIMPLE = re.compile(
    r'(?i)\b(NewGTO|NewECP)\s+(?:([A-Za-z]{1,2})\s+)?"([^"\r\n]+)"\s+end\b|\b(DelECP)(?:\s+([A-Za-z]{1,2})\b)?'
)
_COORD = re.compile(r"(?i)^\s*([a-z]{1,2})(?:\(\d+\))?\s+[-+.\d]")
_START = re.compile(r"(?i)^\s*\*\s*(xyz|int)\s+[-+]?\d+\s+\d+")


def read_section(section, *, rewrite=None, n_atoms=None, primary=""):
    """Read simple built-in assignments or replace them in place without touching unrelated lines."""
    rows, rules, positions = [], {}, {}
    geom, atom, el, safe = False, -1, "", True
    basis_line, in_basis = None, False
    for line in section.splitlines(keepends=True):
        code, mark, comment = line.partition("#")
        if _START.match(code):
            geom = True
        elif geom and code.lstrip().startswith("*"):
            geom = False
        elif geom and (hit := _COORD.match(code)):
            atom += 1
            el = hit[1].title()
            positions[atom] = (len(rows), el)
        if re.match(r"(?i)^\s*%basis\b", code):
            if basis_line is not None:
                safe = False
            in_basis, basis_line = True, len(rows)
        hits = list(_SIMPLE.finditer(code))
        if len(hits) != len(_CMD.findall(code)):
            safe = False
        cleaned = code
        for hit in reversed(hits):
            kind = (hit[1] or hit[4]).lower()
            element = (hit[2] or hit[5] or "").title()
            if (geom and (element or atom < 0)) or (not geom and (not in_basis or not element)):
                safe = False
                continue
            key = atom if geom else element
            entry = rules.setdefault(
                key, {"atom_index": atom, "element": el} if geom else {"element": element}
            )
            field_name = "basis" if kind == "newgto" else "ecp"
            if field_name in entry or "ecp_mode" in entry and field_name == "ecp":
                safe = False
            if kind == "delecp":
                entry["ecp_mode"] = "none"
            else:
                entry[field_name] = hit[3]
            cleaned = cleaned[: hit.start()] + cleaned[hit.end() :]
        if in_basis and re.search(r"(?i)\bend\s*$", cleaned):
            in_basis = False
        rows.append(cleaned + mark + comment)
    if not safe:
        if rewrite is not None:
            raise ValueError
        return [], section
    if rewrite is not None:
        resolved = resolve(rewrite, primary=primary)
        if resolved.problems:
            raise ValueError
        if resolved.atoms and n_atoms is not None and len(positions) != n_atoms:
            if positions or re.search(r"(?im)^\s*(?:\*|%coords|\$new_job)", section):
                raise ValueError
            # Form previews contain no geometry. The builder appends the validated inline rules.
            resolved.atoms.clear()
        for i, entry in resolved.atoms.items():
            line, symbol = positions[i]
            if entry["element"] and entry["element"] != symbol:
                raise ValueError
            head, mark, tail = rows[line].partition("#")
            rows[line] = (
                head.rstrip() + "  " + "  ".join(directives(entry)) + ("  #" + tail if mark else "\n")
            )
        if resolved.elements:
            content = "\n".join("  " + cmd for e in resolved.elements for cmd in directives(e, True))
            if basis_line is not None:
                rows[basis_line] = re.sub(
                    r"(?i)%basis\b", lambda m: m[0] + "\n" + content + "\n", rows[basis_line], count=1
                )
            else:
                start = next((i for i, row in enumerate(rows) if _START.match(row)), len(rows))
                rows.insert(start, "\n%basis\n" + content + "\nend\n\n")
    text = "".join(rows)
    text = re.sub(r"(?im)^[ \t]*%basis\s+end[ \t]*\r?\n?", "", text)
    return list(rules.values()), text
