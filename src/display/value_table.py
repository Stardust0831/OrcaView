"""Read-only result tables with a bounded cache of formatted rows."""
from __future__ import annotations

from collections import OrderedDict

from PySide6.QtCore import QAbstractTableModel, QModelIndex, Qt, Signal
from PySide6.QtWidgets import QTableView, QTableWidgetItem
from core.i18n import attach_retranslator, tr


class _ValueModel(QAbstractTableModel):
    def __init__(self, columns, parent):
        super().__init__(parent)
        self.headers = [QTableWidgetItem() for _ in range(columns)]
        self.rows = []
        self.cache = OrderedDict()
        self.row_factory = self.sort_value = None

    def rowCount(self, parent=QModelIndex()):
        return 0 if parent.isValid() else len(self.rows)

    def columnCount(self, parent=QModelIndex()):
        return 0 if parent.isValid() else len(self.headers)

    def replace(self, count, factory, sort_value):
        self.beginResetModel()
        self.cache.clear()
        self.row_factory, self.sort_value = factory, sort_value
        self.rows = list(range(count))
        self.endResetModel()

    def sort(self, column, order):
        if not self.sort_value or column < 0:
            return
        self.layoutAboutToBeChanged.emit()
        old = self.persistentIndexList()
        sources = [(self.rows[i.row()], i.column()) for i in old]
        self.rows.sort(key=lambda r: self.sort_value(r, column),
                       reverse=order == Qt.DescendingOrder)
        if old:
            positions = {r: i for i, r in enumerate(self.rows)}
            self.changePersistentIndexList(old, [self.index(positions[r], c) for r, c in sources])
        self.layoutChanged.emit()

    def item(self, row, column):
        if not self.hasIndex(row, column):
            return None
        key = self.rows[row]
        if key not in self.cache:
            self.cache[key] = self.row_factory(key)
            if len(self.cache) > 128:
                self.cache.popitem(last=False)
        else:
            self.cache.move_to_end(key)
        return self.cache[key][column]

    def data(self, index, role=Qt.DisplayRole):
        if role in (Qt.DisplayRole, Qt.FontRole, Qt.TextAlignmentRole, Qt.UserRole,
                    Qt.UserRole+1, Qt.BackgroundRole, Qt.ForegroundRole, Qt.ToolTipRole,
                    Qt.AccessibleDescriptionRole) and index.isValid():
            it = self.item(index.row(), index.column())
            return it.data(role) if it is not None else None
        return None

    def headerData(self, section, orientation, role=Qt.DisplayRole):
        if orientation == Qt.Horizontal and 0 <= section < len(self.headers):
            return self.headers[section].data(role)
        return super().headerData(section, orientation, role)


class ValueTable(QTableView):
    """Value delegates receive the same Qt roles as item-based tables."""

    currentCellChanged = Signal(int, int, int, int)
    cellClicked = Signal(int, int)

    def __init__(self, columns, parent=None):
        super().__init__(parent)
        self.values = _ValueModel(columns, self)
        self.setModel(self.values)
        self.horizontalHeader().setResizeContentsPrecision(24)
        self.setEditTriggers(QTableView.NoEditTriggers)
        self.selectionModel().currentChanged.connect(
            lambda i, prev: self.currentCellChanged.emit(i.row(), i.column(), prev.row(), prev.column()))
        self.clicked.connect(lambda i: self.cellClicked.emit(i.row(), i.column()))

    def replace_rows(self, count, row_factory, sort_value=None):
        self.values.replace(count, row_factory, sort_value)
        if self.isSortingEnabled():
            h = self.horizontalHeader()
            self.values.sort(h.sortIndicatorSection(), h.sortIndicatorOrder())

    def invalidate(self, row=None):
        m = self.values
        if row is None:
            m.cache.clear()
            first, last = 0, len(m.rows)-1
        elif 0 <= row < len(m.rows):
            m.cache.pop(m.rows[row], None)
            first = last = row
        else:
            return
        if last >= first:
            m.dataChanged.emit(m.index(first, 0), m.index(last, len(m.headers)-1))

    def rowCount(self):
        return self.values.rowCount()

    def columnCount(self):
        return self.values.columnCount()

    def currentRow(self):
        return self.currentIndex().row()

    def setCurrentCell(self, row, column):
        self.setCurrentIndex(self.values.index(row, column))

    def item(self, row, column):
        return self.values.item(row, column)

    def set_header_sources(self, labels):
        self._labels = tuple(labels)
        attach_retranslator(self, static=False)
        self.on_language_changed()

    def on_language_changed(self):
        self.setHorizontalHeaderLabels([tr(s) for s in self._labels])
        self.invalidate()

    def setHorizontalHeaderLabels(self, labels):
        for it, text in zip(self.values.headers, labels):
            it.setText(text)
        self.values.headerDataChanged.emit(Qt.Horizontal, 0, self.columnCount()-1)

    def horizontalHeaderItem(self, column):
        return self.values.headers[column]

    def sortItems(self, column, order=Qt.AscendingOrder):
        self.sortByColumn(column, order)
