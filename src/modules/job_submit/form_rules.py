"""Shared values for JobSubmitDialog and its supporting panels."""
from __future__ import annotations

import re
from PySide6.QtGui import QFont
from core import ui_tokens as T
from .data import TASKS

TASK_KEYWORDS = {key: kw for _label, kw, key in TASKS}

_OPT_TASKS = {"opt", "copt", "lopt", "lopth", "optfreq", "optnumfreq", "optts", "opttsfreq", "scan", "scants"}

_FREQ_TASKS = {"freq", "numfreq", "optfreq", "optnumfreq", "opttsfreq"}

_TS_TASKS = {"optts", "opttsfreq", "scants"}

_TD_TASKS = {"tddft", "optci"}

_NEB_TASKS = {"neb", "nebci"}

_GEOM_PLACEHOLDER_RE = re.compile(r"^# <<< GEOMETRY_JOB_(\d+): .*? >>>$", re.MULTILINE)

_BAD_SPIN_QSS = (
    f"QSpinBox {{ border: 1.5px solid {T.DANGER}; background: {T.DANGER_SOFT}; border-radius: 6px; }}"
)

_BAD_COMBO_QSS = (
    f"QComboBox {{ border: 1.5px solid {T.DANGER}; background: {T.DANGER_SOFT}; border-radius: 6px; }}"
)

def _mono_font(size: float = 9.0) -> QFont:
    f = QFont()
    try:
        f.setFamilies(list(T.MONO_FAMILIES))
    except AttributeError:
        f.setFamily("Cascadia Mono")
    f.setPointSizeF(size)
    return f
