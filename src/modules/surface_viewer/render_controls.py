"""Surface-only light and material controls. No changes to the MO renderer."""
from PySide6.QtCore import Qt, QSignalBlocker, Signal
from PySide6.QtWidgets import QGridLayout, QLabel, QPushButton, QSlider, QVBoxLayout, QWidget

from core.i18n import tr
from core import ui_tokens as T
from vendor.orcaview.lighting import SURFACE_STYLE_PRESETS


class RenderControls(QWidget):
    changed = Signal(dict)

    def __init__(self, parent):
        super().__init__(parent)
        self.style = "scientific"
        self.controls = {}
        self.labels = []
        root = QVBoxLayout(self)
        root.setContentsMargins(12, 10, 12, 8)
        root.setSpacing(6)
        root.setAlignment(Qt.AlignmentFlag.AlignTop)
        for title, group in (
            (lambda: tr("光照"), (("ambient", lambda: tr("环境光"), 0, 180), ("specular", lambda: tr("高光强度"), 0, 200),
                     ("ao", lambda: tr("环境光遮蔽"), 0, 100))),
            (lambda: tr("材质"), (("shininess", lambda: tr("高光锐度"), 4, 160), ("outline", lambda: tr("轮廓强度"), 0, 100),
                      ("transmode", lambda: tr("边缘通透度"), 0, 100))),
        ):
            header = QLabel(title())
            self.labels.append((header, title))
            header.setStyleSheet(f"color:{T.TEXT};font-weight:600;")
            root.addWidget(header)
            grid = QGridLayout()
            grid.setHorizontalSpacing(5)
            grid.setVerticalSpacing(4)
            for i, (key, text, low, high) in enumerate(group):
                label = QLabel(text())
                self.labels.append((label, text))
                val = QLabel()
                val.setAlignment(Qt.AlignRight | Qt.AlignVCenter)
                val.setMinimumWidth(40)
                slider = QSlider(Qt.Horizontal)
                slider.setRange(low, high)
                slider.valueChanged.connect(self._update)
                self.controls[key] = slider, val
                grid.addWidget(label, i*2, 0)
                grid.addWidget(val, i*2, 1)
                grid.addWidget(slider, i*2 + 1, 0, 1, 2)
            root.addLayout(grid)
        self.reset = QPushButton(tr("恢复样式默认值"))
        self.reset.clicked.connect(self._reset)
        root.addWidget(self.reset)
        self.labels.append((self.reset, lambda: tr("恢复样式默认值")))
        self.load(self.style)

    def translate(self):
        for label, name in self.labels:
            label.setText(name())

    def load(self, style, options=None):
        self.style = style
        cfg = SURFACE_STYLE_PRESETS.get(style, {})
        self.default = dict(ambient=1., specular=1., ao=cfg.get("ao_strength", 0.),
                            shininess=cfg.get("shininess", 32.), outline=cfg.get("outline", 0.),
                            transmode=cfg.get("transmode", 0.))
        for key, (slider, _) in self.controls.items():
            value = (options or {}).get(key, self.default[key])
            with QSignalBlocker(slider):
                slider.setValue(round(value * (1 if key == "shininess" else 100)))
        self.setEnabled(style not in ("wireframe", "raw"))
        self._values()

    def _reset(self):
        self.load(self.style)
        self.changed.emit({})

    def _values(self):
        changed = {}
        for key, (slider, label) in self.controls.items():
            scale = 1 if key == "shininess" else 100
            n = slider.value()
            label.setText(str(n) if scale == 1 else f"{n}%")
            if n != round(self.default[key]*scale):
                changed[key] = n / scale
        return changed

    def _update(self):
        self.changed.emit(self._values())
