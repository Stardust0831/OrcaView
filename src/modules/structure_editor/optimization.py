"""Force-field optimization of structures and hydrogens."""
from __future__ import annotations

from core.i18n import tr


class OptimizationMixin:
    def _optimize(self):
        """后台线程异步力场优化（全面剔除已冻结原子；绝不阻塞 GUI）。"""
        from core.atom_groups import frozen_atom_indices
        if self._optimizing:
            if self._opt_token is not None:
                self._opt_token.cancel()
                self._opt_token = None
                self._optimizing = False
            self._status(tr("已取消优化，保留当前结构。"))
            return
        if not self.struct.n_atoms:
            return
        n = self.struct.n_atoms
        frozen = frozen_atom_indices(self.struct.atom_groups, n)
        target = set(self._selected) if self._selected else set(range(n))
        movable = sorted(target - frozen)
        if not movable:
            self._status(tr("所选目标原子均已冻结，未执行力场优化"))
            return
        from core.tasks import run_in_background
        from . import forcefield

        idxs = movable if (self._selected or frozen) else None
        snap = self.struct.copy()
        frozen_snap = set(frozen)
        from core.cancellation import CancellationToken
        self._opt_token = CancellationToken()
        self._optimizing = True
        frozen_hint = tr("（已固定 {n} 个冻结原子）", n=len(frozen)) if frozen else ""
        self._status(tr("正在优化结构{hint}，再次点击可取消。", hint=frozen_hint))

        def _done(out, err):
            self._optimizing = False
            self._opt_token = None
            if self._closed:
                return
            if err is not None or out is None:
                self._status(tr("力场优化失败：{err}", err=err))
                return
            self._finish_gimbal_drag()
            if self.struct.atoms != snap.atoms or self.struct.bond_overrides() != snap.bond_overrides():
                self._status(tr("结构在优化期间已编辑，已保留当前结构"))
                return
            if frozen_atom_indices(self.struct.atom_groups, self.struct.n_atoms) != frozen_snap:
                self._status(tr("冻结状态在优化期间已变更，已保留当前结构"))
                return
            self._history.append(self.struct.copy())
            self._future.clear()
            self.struct.atoms = out.atoms
            self.struct._bond_overrides = out._bond_overrides
            self._changed(forcefield.optimization_status(out) + frozen_hint, keep_selection=True)

        run_in_background(forcefield.optimize, (snap, idxs, "OV_UFF", 800), on_done=_done, token=self._opt_token)

    def _clean_hydrogens(self):
        """仅优化氢原子（Clean H）：固定全部重原子及已冻结氢原子，有选区时仅优化选区内未冻结 H。"""
        from core.atom_groups import frozen_atom_indices
        if self._optimizing:
            if self._opt_token is not None:
                self._opt_token.cancel()
                self._opt_token = None
                self._optimizing = False
            self._status(tr("已取消优化，保留当前结构。"))
            return
        if not self.struct.n_atoms:
            return
        n = self.struct.n_atoms
        all_h = {i for i in range(n) if self.struct.symbol(i) == "H"}
        if not all_h:
            self._status(tr("当前结构不含氢原子，未执行氢原子优化"))
            return
        scope = set(self._selected) if self._selected else set(range(n))
        target_h = scope & all_h
        if not target_h:
            self._status(tr("当前选区不含氢原子，未执行氢原子优化"))
            return
        frozen = frozen_atom_indices(self.struct.atom_groups, n)
        movable = sorted(target_h - frozen)
        if not movable:
            self._status(tr("目标氢原子均已冻结，未执行氢原子优化"))
            return

        from core.tasks import run_in_background
        from . import forcefield

        snap = self.struct.copy()
        frozen_snap = set(frozen)
        from core.cancellation import CancellationToken
        self._opt_token = CancellationToken()
        self._optimizing = True
        self._status(tr("正在优化 {n} 个氢原子，再次点击可取消。", n=len(movable)))

        def _done(out, err):
            self._optimizing = False
            self._opt_token = None
            if self._closed:
                return
            if err is not None or out is None:
                self._status(tr("氢原子优化失败：{err}", err=err))
                return
            self._finish_gimbal_drag()
            if self.struct.atoms != snap.atoms or self.struct.bond_overrides() != snap.bond_overrides():
                self._status(tr("结构在优化期间已编辑，已保留当前结构"))
                return
            if frozen_atom_indices(self.struct.atom_groups, self.struct.n_atoms) != frozen_snap:
                self._status(tr("冻结状态在优化期间已变更，已保留当前结构"))
                return
            self._history.append(self.struct.copy())
            self._future.clear()
            self.struct.atoms = out.atoms
            self.struct._bond_overrides = out._bond_overrides
            self._changed(f"{forcefield.optimization_status(out)} · {len(movable)} H", keep_selection=True)

        run_in_background(forcefield.optimize, (snap, movable, "OV_UFF", 600), on_done=_done, token=self._opt_token)
