"""Structured SCF keywords shared by the editor, input reader and writer."""
import math
import re

VECTORS = {"EField": ("X", "Y", "Z"), "QField": ("XX", "YY", "ZZ", "XY", "XZ", "YZ")}
CENTERS = ("CenterOfMass", "CenterOfNucCharge")
BLOCK_KEYS = {"efield", "qfield", "efieldorigin", "smeartemp", "stabilityanalysis"}
FLAGS = {"print_basis": "PrintBasis", "print_mos": "PrintMOs", "keep_dens": "KeepDens",
         "output_aim": "AIM", "pop_hirshfeld": "Hirshfeld", "pop_chelpg": "CHELPG",
         "pop_mayer": "Mayer", "pop_npa": "NPA"}


_NUMBER = r"[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eEdD][+-]?\d+)?"
_INLINE = re.compile(r"(?i)(?<!\S)(EField|QField|SmearTemp)(?=\s*[,=(.\d+-])")


def inline_parameters(text):
    """Accept pasted, complete SCF values. Keep incomplete input out of generated files."""
    values = {}
    for key, n in (("EField", 3), ("QField", 6), ("SmearTemp", 1)):
        numbers = r"\s*,\s*".join([_NUMBER] * n)
        pattern = re.compile(r"(?i)(?<!\S)" + key + r"(?:\s*=\s*|\s+)(" + numbers + r")(?=\s|$)")
        for m in pattern.finditer(text):
            v = [float(x.lower().replace("d", "e")) for x in m[1].split(",")]
            if not all(math.isfinite(x) and abs(x) <= 1e6 and x == round(x, 10) for x in v):
                return text, {}, False
            if n == 1 and (not 0.001 <= v[0] or v[0] != round(v[0], 3)):
                return text, {}, False
            values[key] = v[0] if n == 1 else v
        text = pattern.sub(key, text)
    valid = not _INLINE.search(text) and not re.search(r"(?i)(?<!\S)EFieldOrigin\b", text)
    return text, values, valid


def parameter_lines(cfg):
    text, parsed, valid = inline_parameters(cfg.get("extra_keywords") or "")
    if not valid:
        return
    keys = {k.lower() for k in text.split()}
    values = {**(cfg.get("extra_parameters") or {}), **parsed}
    if cfg.get("stability_check") or "stabilityanalysis" in keys:
        yield "  STABPerform true"
    if "smeartemp" in keys:
        yield f"  SmearTemp {float(values.get('SmearTemp', 5000)):.12g}"
    if keys & {"efield", "qfield"}:
        for key, axes in VECTORS.items():
            if key.lower() in keys:
                v = values.get(key, [0] * len(axes))
                yield f"  {key} " + ", ".join(f"{float(x):.12g}" for x in v)
        origin = values.get("EFieldOrigin")
        if origin in CENTERS:
            yield "  EFieldOrigin " + origin
        elif isinstance(origin, (tuple, list)):
            yield "  EFieldOrigin " + ", ".join(f"{float(x):.12g}" for x in origin)


def read_parameters(body, cfg, tokens):
    params = {}
    body = re.sub(r"#[^\n]*", "", body)
    if re.search(r"\bSTABPerform\s+true\b", body, re.I):
        cfg["stability_check"] = True
    for key, n in (("EField", 3), ("QField", 6), ("EFieldOrigin", 3), ("SmearTemp", 1)):
        match = re.search(r"\b" + key + r"\s+(" + (r"\s*,\s*".join([_NUMBER] * n)) + r")", body, re.I)
        if match:
            values = [float(x.lower().replace("d", "e")) for x in match[1].split(",")]
            if all(math.isfinite(x) for x in values):
                params[key] = values if n > 1 else values[0]
                if key != "EFieldOrigin":
                    tokens.append(key)
    for center in CENTERS:
        if re.search(r"\bEFieldOrigin\s+" + center + r"\b", body, re.I):
            params["EFieldOrigin"] = center
    if params:
        cfg["extra_parameters"] = params
