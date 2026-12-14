"""Validate settings and assemble input parameters."""
from __future__ import annotations

from .builder import n_electrons, parity_ok
from .data import basis_covers
from modules.job_submit.form_rules import TASK_KEYWORDS, _BAD_COMBO_QSS, _BAD_SPIN_QSS, _FREQ_TASKS, _NEB_TASKS, _OPT_TASKS, _TD_TASKS, _TS_TASKS


class InputGenerationMixin:
    def _validate_charge_mult(self) -> bool:
        ok = parity_ok(
            self.structure["symbols"],
            self.charge_spin.value(),
            self.mult_spin.value(),
        )
        if ok:
            self.charge_spin.setStyleSheet("")
            self.mult_spin.setStyleSheet("")
            self.err_label.setText("")
        else:
            ne = n_electrons(self.structure["symbols"], self.charge_spin.value())
            self.charge_spin.setStyleSheet(_BAD_SPIN_QSS)
            self.mult_spin.setStyleSheet(_BAD_SPIN_QSS)
            self.err_label.setText(
                f"电荷与多重度奇偶不一致：当前电子数 = {ne}，"
                f"多重度应为 {'奇' if ne % 2 == 0 else '偶'}数"
            )
        self._set_submit_enabled(ok)
        return ok

    def _validate_basis_covers(self) -> bool:
        if self._basis_hidden or self._custom_basis:
            self.basis_combo.setStyleSheet("")
            return self._validate_charge_mult()
        basis = self.basis_combo.currentData()
        if not basis:
            return True
        ok, missing = basis_covers(basis, self.structure["symbols"])
        if not ok:
            self.basis_combo.setStyleSheet(_BAD_COMBO_QSS)
            self.err_label.setText(
                f"基组 {basis} 未覆盖元素 {', '.join(missing)}，请更换基组或配置混合/自定义基组"
            )
            self._set_submit_enabled(False)
        else:
            self.basis_combo.setStyleSheet("")
            self._validate_charge_mult()
        return ok

    # ------------------------------------------------------------ 收集设置

    def collect_settings(self) -> dict:
        task_key = self.task_combo.currentData()
        adv_task = self.chk_adv_task.isChecked()
        adv_method = self.chk_adv_method.isChecked()
        adv_solv = self.chk_adv_solv.isChecked()
        adv_res = self.chk_adv_res.isChecked()
        is_opt = task_key in _OPT_TASKS
        is_freq = task_key in _FREQ_TASKS
        is_ts = task_key in _TS_TASKS
        is_td = task_key in _TD_TASKS
        is_neb = task_key in _NEB_TASKS
        opt_adv = is_opt and adv_task
        freq_adv = is_freq and adv_task
        td_adv = is_td and adv_task
        irc_adv = (task_key == "irc") and adv_task
        neb_adv = is_neb and adv_task
        has_solv = bool(self.solvent_model_combo.currentData())
        return {
            "task": task_key,
            "task_keyword": TASK_KEYWORDS.get(task_key, ""),
            "nroots": self.nroots_spin.value(),
            "tda": self.tda_check.isChecked(),
            "tddft_iroot": self.tddft_iroot_spin.value() if td_adv else 0,
            "tddft_maxdim": self.tddft_maxdim_spin.value() if td_adv else 0,
            "tddft_triplets": self.tddft_triplets_check.isChecked() if td_adv else False,
            "tddft_donto": self.tddft_donto_check.isChecked() if td_adv else False,
            "scan": self._scan if task_key in ("scan", "scants") else None,
            "nprocs": int(self.nprocs_spin.value()),
            "maxcore": self.maxcore_spin.value(),
            "charge": self.charge_spin.value(),
            "mult": self.mult_spin.value(),
            "method": str(self.method_combo.currentData() or self.method_combo.currentText()),
            "dispersion": self.dispersion_combo.currentData(),
            "ref_type": self.ref_type_combo.currentData() if adv_method else "",
            "relativistic": self.rel_combo.currentData() if adv_method else "",
            "finite_nucleus": self.finite_nuc_check.isChecked() if adv_method else False,
            "pno_level": self.pno_combo.currentData() if adv_method else "",
            "basis": "" if self._basis_hidden else self.basis_combo.currentData(),
            "ri_approx": self.ri_combo.currentData() if adv_method else "",
            "autoaux": self.autoaux_check.isChecked() if adv_method else False,
            "aux_basis": self._aux_basis,
            "custom_basis": self._custom_basis,
            "title": self.title_edit.text(),
            "coord_mode": "int" if self.rb_int.isChecked() else "xyz",
            "symmetry": self.symmetry_combo.currentData(),
            "scf": self.scf_combo.currentData(),
            "scf_maxiter": self.scf_maxiter_spin.value() if adv_method else 0,
            "scf_strategy": self.scf_strategy_combo.currentData() if adv_method else "",
            "scf_guess": self.scf_guess_combo.currentData() if adv_method else "",
            "moinp_file": self.moinp_edit.text().strip() if adv_method else "",
            "broken_sym": self.broken_sym_edit.text().strip() if adv_method else "",
            "stability_check": self.stability_check.isChecked() if adv_method else False,
            "scf_custom": {
                "etol": self.scf_etol.value(),
                "rtol": self.scf_rtol.value(),
                "diis": self.scf_diis.value(),
                "maxiter": self.scf_maxdisk.value(),
                "extra": self.scf_extra.value(),
            },
            "opt": (self.opt_combo.currentData() or "none") if opt_adv else "none",
            "opt_custom": {
                "energy": self.opt_energy.value(),
                "maxgrad": self.opt_maxgrad.value(),
                "rmsgrad": self.opt_rmsgrad.value(),
                "maxstep": self.opt_maxstep.value(),
                "rmsstep": self.opt_rmsstep.value(),
            },
            "opt_custom_overrides": self._current_opt_overrides() if opt_adv else [],
            "geom_maxiter": (
                0 if int(self.geom_maxiter_spin.value()) == self._default_geom_maxiter
                else int(self.geom_maxiter_spin.value())
            ) if is_opt else 0,
            "_n_atoms": self.n_atoms,
            "geom_maxstep": self.geom_maxstep_spin.value() if opt_adv else 0.0,
            "geom_trust": self.geom_trust_spin.value() if opt_adv else 0.0,
            "geom_step": self.geom_step_combo.currentData() if opt_adv else "",
            "geom_update": self.geom_update_combo.currentData() if opt_adv else "",
            "geom_coordsys": self.geom_coordsys_combo.currentData() if opt_adv else "",
            "geom_inhess": self.geom_inhess_combo.currentData() if opt_adv else "",
            "geom_inhess_name": self.geom_inhess_name_edit.text().strip() if opt_adv else "",
            "geom_numhess": self.geom_numhess_check.isChecked() if opt_adv else False,
            "optimize_hydrogens": self.opt_h_check.isChecked() if opt_adv else False,
            "freeze_hydrogens": self.freeze_h_check.isChecked() if opt_adv else False,
            "hybrid_hess_atoms": self.hybrid_hess_edit.text().strip() if (opt_adv and is_ts) else "",
            "ts_mode": self.ts_mode_edit.text().strip() if (opt_adv and is_ts) else "",
            "recalc_hess": self.recalc_hess_spin.value() if opt_adv else 0,
            "freq_temp": self.freq_temp_spin.value() if is_freq else 298.15,
            "freq_pressure": self.freq_press_spin.value() if is_freq else 1.0,
            "freq_scale": self.freq_scale_spin.value() if is_freq else 1.0,
            "freq_cutoff": self.freq_cutoff_spin.value() if freq_adv else 0.0,
            "freq_qrrho": self.freq_qrrho_combo.currentData() if freq_adv else "",
            "mass2016": self.mass2016_check.isChecked() if freq_adv else False,
            "irc_maxiter": self.irc_maxiter_spin.value() if irc_adv else 0,
            "irc_direction": self.irc_dir_combo.currentData() if irc_adv else "",
            "irc_inithess": self.irc_hess_combo.currentData() if irc_adv else "",
            "neb_end_xyz": self.neb_end_edit.text().strip() if is_neb else "",
            "neb_nimages": self.neb_nimages_spin.value() if neb_adv else 0,
            "neb_preopt_ends": self.neb_preopt_check.isChecked() if neb_adv else False,
            "def2j": self.def2j_check.isChecked(),
            "grid": self.grid_combo.currentData() if adv_method else "",
            "solvent_model": self.solvent_model_combo.currentData(),
            "solvent": (
                self.solvent_combo.currentText().strip()
                if has_solv
                else ""
            ),
            "cpcm_epsilon": self.cpcm_eps_spin.value() if (has_solv and adv_solv) else 0.0,
            "cpcm_refrac": self.cpcm_refrac_spin.value() if (has_solv and adv_solv) else 0.0,
            "cpcm_draco": self.cpcm_draco_check.isChecked() if (has_solv and adv_solv) else False,
            "constraints": list(self._constraints) if is_opt else [],
            "print_level": str(self.print_level_combo.currentData() or ""),
            "print_basis": self.chk_print_basis.isChecked() if adv_res else False,
            "print_mos": self.chk_print_mos.isChecked() if adv_res else False,
            "keep_dens": self.chk_keep_dens.isChecked() if adv_res else False,
            "output_aim": self.chk_output_aim.isChecked() if adv_res else False,
            "pop_hirshfeld": self.chk_pop_hirshfeld.isChecked() if adv_res else False,
            "pop_chelpg": self.chk_pop_chelpg.isChecked() if adv_res else False,
            "pop_mayer": self.chk_pop_mayer.isChecked() if adv_res else False,
            "pop_npa": self.chk_pop_npa.isChecked() if adv_res else False,
            "extra_keywords": self.extra_kw_edit.text(),
            "extra_blocks": self.extra_blocks_edit.toPlainText(),
            "inherit_geometry": (
                bool(self.inherit_geom_check.isChecked())
                if self._active_job_idx > 0
                else False
            ),
        }
