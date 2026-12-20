"""Single-line method control with a temporary, searchable selection panel."""
from collections import Counter

from PySide6.QtCore import Qt, QEvent, QSignalBlocker, QPoint
from PySide6.QtGui import QColor
from PySide6.QtWidgets import (QWidget, QFrame, QVBoxLayout, QHBoxLayout, QGridLayout,
    QLineEdit, QComboBox, QPushButton, QLabel, QTreeWidget, QTreeWidgetItem,
    QHeaderView, QSpinBox, QSizePolicy)

from core import settings, ui_tokens as T
from core.i18n import tr
from . import method_catalog as catalog
from .data import version_supports


class MethodCombo(QComboBox):
    """Keep the form's model as the committed value. A popup only edits a query."""
    def __init__(self, owner, parent):
        super().__init__(parent)
        self.owner = owner
        self.panel = None
        self.setFocusPolicy(Qt.StrongFocus)
        self.setToolTip(tr("单击或键入方法名称以搜索"))
        self.setSizeAdjustPolicy(QComboBox.AdjustToMinimumContentsLengthWithIcon)
        self.setSizePolicy(QSizePolicy.Ignored, QSizePolicy.Fixed)
        self.setMinimumContentsLength(10)

    def showPopup(self):
        if self.panel is None:
            self.panel = MethodPopup(self)
        self.panel.begin()

    def keyPressEvent(self, event):
        if event.key() in (Qt.Key_Down,Qt.Key_Up,Qt.Key_Return,Qt.Key_Enter,Qt.Key_F4,Qt.Key_Space):
            self.showPopup()
        elif event.text().isprintable() and event.text() and not event.modifiers() & (Qt.ControlModifier | Qt.AltModifier):
            self.showPopup()
            self.panel.query.setText(event.text())
        else:
            super().keyPressEvent(event)

    def wheelEvent(self, event):
        event.ignore()

    def commit(self, key):
        if self.panel:
            self.panel.hide()
        owner = self.owner
        old = self.currentData()
        with QSignalBlocker(self):
            self.setCurrentIndex(self.findData(key))
        with QSignalBlocker(owner.dispersion_combo):
            disp = "D3BJ" if key in catalog.D3 else ""
            if key in catalog.D3 or old in catalog.D3 or key != old and (
                    key in ("COACH","WB97M(2)") or key.endswith(("-D4","-D3","-D3BJ","-V","-D4/2021"))):
                owner.dispersion_combo.setCurrentIndex(max(0,owner.dispersion_combo.findData(disp)))
        if key != old:
            owner.method_options.set_config({"reference_method":old if old in ("B3LYP","PBE","PBE0","HF") else "PBE"})
        if key == "WB97M(2)":
            owner._select_task_by_key("sp")
            owner._on_task_changed()
        owner._on_method_changed()
        recent = settings.get("method_recent", [])
        settings.set("method_recent", [key] + [m for m in recent if m != key and m in catalog.NAMES][:7])
        self.setFocus()


class MethodPopup(QFrame):
    def __init__(self, combo):
        super().__init__(combo, Qt.Popup | Qt.FramelessWindowHint)
        self.combo = combo
        self.setObjectName("methodPopup")
        self.setStyleSheet(f"""
            QFrame#methodPopup {{background:{T.SURFACE}; border:1px solid {T.LINE_STRONG}; border-radius:10px;}}
            QPushButton {{padding:3px 7px; border-radius:6px;}}
            QPushButton:checked {{color:{T.ACCENT};background:{T.ACCENT_SOFT};border:1px solid {T.ACCENT_RING};}}
            QTreeWidget {{border:0;background:{T.SURFACE};}}
            QTreeWidget::item {{padding:4px 3px;}}
            QTreeWidget::item:selected {{color:{T.ACCENT};background:{T.ACCENT_SOFT};}}
        """)
        body = QVBoxLayout(self)
        body.setContentsMargins(12,12,12,10)
        body.setSpacing(7)
        top = QHBoxLayout()
        self.query = QLineEdit()
        self.query.setClearButtonEnabled(True)
        self.query.setMinimumHeight(32)
        self.query.installEventFilter(self)
        self.query.textChanged.connect(self.refresh)
        top.addWidget(self.query,1)
        self.clear = QPushButton()
        self.clear.clicked.connect(self.clear_filters)
        top.addWidget(self.clear)
        body.addLayout(top)
        grid = QGridLayout()
        grid.setSpacing(4)
        self.cats = {}
        for i,key in enumerate(catalog.CATEGORIES):
            b = QPushButton()
            b.setCheckable(True)
            b.clicked.connect(lambda _, k=key:self.select_category(k))
            self.cats[key]=b
            grid.addWidget(b, i//4, 3 if i==6 else i%4, 1, 2 if i==5 else 1)
        body.addLayout(grid)
        filters = QHBoxLayout()
        self.filters={}
        for mode in ("type","family"):
            button = QPushButton()
            button.setCheckable(True)
            button.clicked.connect(lambda _,m=mode:self.switch(m))
            clear = QPushButton("×")
            clear.setFixedWidth(26)
            clear.clicked.connect(lambda _,m=mode:self.set_filter(m,""))
            filters.addWidget(button,1)
            filters.addWidget(clear)
            self.filters[mode] = (button,clear)
        body.addLayout(filters)
        self.menu_query = QLineEdit()
        self.menu_query.setClearButtonEnabled(True)
        self.menu_query.textChanged.connect(self.refresh)
        self.menu_query.installEventFilter(self)
        body.addWidget(self.menu_query)
        self.results = QTreeWidget()
        self.results.setHeaderHidden(True)
        self.results.setRootIsDecorated(False)
        self.results.setColumnCount(2)
        self.results.setUniformRowHeights(True)
        self.results.setVerticalScrollMode(QTreeWidget.ScrollPerPixel)
        self.results.header().setSectionResizeMode(0, QHeaderView.Fixed)
        self.results.setColumnWidth(0,235)
        self.results.setFocusPolicy(Qt.NoFocus)
        self.results.itemClicked.connect(self.commit)
        body.addWidget(self.results,1)
        self.more = QPushButton()
        self.more.clicked.connect(self.show_all)
        body.addWidget(self.more)
        self.category = self.mode = ""
        self.selection = {"type":"","family":""}
        self.all = False

    def begin(self):
        self.category = self.mode = ""
        self.all = False
        self.selection = {"type":"","family":""}
        with QSignalBlocker(self.query), QSignalBlocker(self.menu_query):
            self.query.clear()
            self.menu_query.clear()
        self.refresh()
        r = self.combo.screen().availableGeometry().adjusted(6,6,-6,-6)
        pt = self.combo.mapToGlobal(QPoint(0,self.combo.height()+4))
        width = min(r.width(), max(590,self.combo.width()))
        height = min(484,r.height())
        x = min(max(r.left(),pt.x()),r.right()-width+1)
        y = min(max(r.top(),pt.y()),r.bottom()-height+1)
        self.setGeometry(x,y,width,height)
        self.show()
        self.query.setFocus(Qt.PopupFocusReason)

    def clear_filters(self):
        self.category = self.mode = ""
        self.selection = {"type":"","family":""}
        self.refresh()
        self.query.setFocus()

    def show_all(self):
        if self.mode:
            self.switch(self.mode)
            return
        self.all = True
        self.clear_filters()

    def select_category(self, cat):
        self.category = "" if self.category==cat else cat
        self.mode = ""
        self.refresh()
        self.query.setFocus()

    def switch(self, mode):
        self.mode = "" if self.mode==mode else mode
        with QSignalBlocker(self.menu_query):
            self.menu_query.clear()
        self.refresh()
        (self.menu_query if self.mode else self.query).setFocus()

    def set_filter(self, key, value):
        self.selection[key] = value
        self.mode = ""
        self.refresh()
        self.query.setFocus()

    def commit(self, item, *_):
        key = item.data(0,Qt.UserRole)
        if key:
            if self.mode:
                self.set_filter(self.mode, key)
            else:
                self.combo.commit(key)

    def eventFilter(self, obj, event):
        if event.type()==QEvent.KeyPress:
            key=event.key()
            if key==Qt.Key_Escape:
                if self.mode:
                    self.switch(self.mode)
                else:
                    self.hide()
                return True
            if key in (Qt.Key_Return,Qt.Key_Enter):
                if self.results.currentItem():
                    self.commit(self.results.currentItem())
                return True
            if key in (Qt.Key_Up, Qt.Key_Down):
                self.results.keyPressEvent(event)
                return True
        return super().eventFilter(obj,event)

    def _row(self, title, detail="", key=None, warning=""):
        item = QTreeWidgetItem([title,detail])
        item.setData(0,Qt.UserRole,key)
        font = item.font(0)
        font.setBold(True)
        item.setFont(0, font)
        item.setForeground(1,QColor(T.DANGER if warning else T.TEXT_3))
        if key is None:
            item.setFlags(Qt.NoItemFlags)
            for c in (0,1):
                item.setBackground(c,QColor(T.SURFACE_ALT))
                item.setForeground(c,QColor(T.TEXT_2))
        else:
            item.setToolTip(0,warning or title)
            item.setToolTip(1,warning or detail)
        self.results.addTopLevelItem(item)
        if key and self.results.currentItem() is None:
            self.results.setCurrentItem(item)

    def refresh(self,*_):
        owner=self.combo.owner
        version=owner.current_orca_version()
        lang=catalog.labels()
        self.query.setPlaceholderText(tr("搜索方法或关键词，如 M06、CCSD"))
        self.clear.setText(tr("清除筛选"))
        self.clear.setEnabled(bool(self.category or any(self.selection.values())))
        for k,b in self.cats.items():
            b.setText(lang[k].replace("&","&&"))
            b.setChecked(k==self.category)
        for mode,label in (("type",tr("按理论类型筛选")),("family",tr("按方法系列筛选"))):
            btn, clear=self.filters[mode]
            val=self.selection[mode]
            btn.setText((lang.get(val,val) or label)+"  ▾")
            btn.setChecked(bool(val) or mode==self.mode)
            clear.setVisible(bool(val))
            clear.setToolTip(tr("移除筛选"))
        self.menu_query.setVisible(bool(self.mode))
        self.menu_query.setPlaceholderText(tr("搜索分类、系列或成员"))
        query=self.query.text()
        names=catalog.ranked(query, self.category,
            "" if self.mode=="type" else self.selection["type"],
            "" if self.mode=="family" else self.selection["family"],
            owner.task_combo.currentData()=="tddft")
        self.results.setUpdatesEnabled(False)
        self.results.clear()
        try:
            if self.mode:
                self._options(names,lang)
                self.more.setText(tr("返回方法列表"))
                self.more.show()
                return
            initial=not (self.all or query or self.category or any(self.selection.values()))
            def add(key):
                kind=catalog.TYPES[key]
                family=catalog.MEMBERSHIP[key]
                detail=lang.get(kind,kind) + ("  ·  " + lang.get(family[0],family[0]) if family else "")
                reason=catalog.issue(key,version)
                if reason:
                    minimum = catalog.METHOD_MIN_VERSION.get(key)
                    if key=="PM6":
                        detail=tr("需外部程序")
                    elif minimum and not version_supports(version,minimum):
                        detail=tr("需 ORCA {v}+",v=minimum)
                    else:
                        detail=tr("草稿 · 需配置输入块")
                self._row(catalog.display(key),detail,key,reason)
            if initial:
                recent=[m for m in settings.get("method_recent",[]) if m in names][:3]
                for label,items in [(tr("最近使用"),recent),(tr("常用方法"),[k for k in catalog.POPULAR if k not in recent])]:
                    if items:
                        self._row(label)
                        for key in items:
                            add(key)
            else:
                for key in sorted(names,key=lambda m:bool(catalog.issue(m,version))):
                    add(key)
                if not names:
                    self._row(tr("没有匹配的方法"))
            self.more.setText(tr("查看全部") if initial else tr("在全部方法中搜索"))
            self.more.setVisible(initial or not names)
        finally:
            self.results.scrollToTop()
            self.results.setUpdatesEnabled(True)

    def _options(self, names, lang):
        members=catalog.MEMBERSHIP if self.mode=="family" else {m:(catalog.TYPES[m],) for m in catalog.NAMES}
        counts=Counter(k for m in names for k in members[m])
        query=catalog.norm(self.menu_query.text())
        shown=set()
        for group in catalog.CATEGORIES:
            keys=[]
            for m in catalog.NAMES:
                if catalog.GROUPS[m]!=group or m not in names:
                    continue
                for key in members[m]:
                    if key in shown or not counts[key]:
                        continue
                    matches=any(query in value for value in catalog.search_terms(key))
                    if matches or any(query in v for n in catalog.NAMES if key in members[n] for v in catalog.FORMS[n]):
                        keys.append(key)
                        shown.add(key)
            if keys and self.mode=="family":
                self._row(lang[group])
            for k in keys:
                self._row(lang.get(k,k),str(counts[k]),k)
        if not shown:
            self._row(tr("没有匹配的方法"))



class MethodOptions(QWidget):
    """Inputs that belong to a particular method, preserved in each job."""
    def __init__(self, owner, parent):
        super().__init__(parent)
        self.owner = owner
        self.extra = {}
        layout = QVBoxLayout(self)
        layout.setSpacing(4)
        layout.setContentsMargins(0,0,0,0)

        def fields(*pairs):
            pane = QWidget()
            box = QHBoxLayout(pane)
            box.setContentsMargins(0,0,0,0)
            for label, control in pairs:
                box.addWidget(QLabel(label))
                box.addWidget(control,1)
            layout.addWidget(pane)
            return pane
        self.electrons, self.orbitals = QSpinBox(), QSpinBox()
        for spin in (self.electrons,self.orbitals):
            spin.setRange(0,999)
            spin.setSpecialValueText("—")
            spin.setKeyboardTracking(False)
            spin.valueChanged.connect(self._changed)
        self.cas = fields((tr("活性电子数"),self.electrons),(tr("活性轨道数"),self.orbitals))
        self.ref = QComboBox()
        self.ref.addItems(["PBE","PBE0","B3LYP","HF"])
        self.ref.currentIndexChanged.connect(self._changed)
        self.rpa = fields((tr("参考方法"),self.ref))
        self.notice = QLabel()
        self.notice.setWordWrap(True)
        layout.addWidget(self.notice)
        self.hide()

    def set_config(self, cfg):
        self.extra = {k:cfg[k] for k in ("cas_extra","excited_extra","rpa_extra") if cfg.get(k)}
        controls = (self.electrons, self.orbitals, self.ref, self.owner.method_engine)
        with QSignalBlocker(controls[0]), QSignalBlocker(controls[1]), QSignalBlocker(controls[2]), QSignalBlocker(controls[3]):
            self.electrons.setValue(int(cfg.get("active_electrons") or 0))
            self.orbitals.setValue(int(cfg.get("active_orbitals") or 0))
            name = cfg.get("reference_method") or "PBE"
            if self.ref.findText(name)<0 and name in catalog.NAMES:
                self.ref.addItem(name)
            self.ref.setCurrentText(name)
            self.owner.method_engine.setCurrentIndex(int(bool(cfg.get("libxc"))))

    def params(self):
        method = self.owner.method_combo.currentData()
        if method in catalog.ACTIVE:
            return dict(self.extra,active_electrons=self.electrons.value(),active_orbitals=self.orbitals.value())
        if method in catalog.EXCITED:
            return dict(self.extra)
        if method=="RI-RPA":
            return dict(self.extra,reference_method=self.ref.currentText())
        if method in catalog.LIBXC and self.owner.method_engine.currentIndex()==1:
            return {"libxc":True}
        return {}

    def refresh(self):
        form = self.owner
        method = form.method_combo.currentData()
        version = form.current_orca_version()
        form.method_engine.setVisible(method in catalog.LIBXC and
             (version_supports(version,"6.1") or form.method_engine.currentIndex()==1))
        self.cas.setVisible(method in catalog.ACTIVE)
        self.rpa.setVisible(method=="RI-RPA")
        cfg = dict(self.params(), task=form.task_combo.currentData(), mult=form.mult_spin.value())
        if method in catalog.ACTIVE:
            from .builder import n_electrons
            cfg["total_electrons"]=n_electrons(form.structure["symbols"],form.charge_spin.value())
        warning = catalog.issue(method, version, cfg)
        tip = ""
        if method == "WB97M(2)":
            tip = tr("两步单点计算。先生成 ωB97M-V 轨道，再读取轨道计算相关能。")
        if method in catalog.EXCITED:
            tip = tr("激发态数沿用任务页设置。")
        self.notice.setText(warning or tip)
        self.notice.setStyleSheet(f"color:{T.DANGER if warning else T.TEXT_2};")
        self.notice.setVisible(bool(tip or warning))
        self.setVisible(bool(tip or warning) or method in catalog.ACTIVE or method=="RI-RPA")

    def _changed(self, *_):
        if not self.owner._syncing_controls:
            self.refresh()
            self.owner._refresh_summary()
