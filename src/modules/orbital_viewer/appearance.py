"""Projection, material and lighting controls."""
from __future__ import annotations



class AppearanceMixin:
    def _set_projection_mode(self, *, ortho: bool, emit: bool = True) -> None:
        self._proj_ortho = bool(ortho)
        self._refresh_proj_buttons()
        if emit:
            self.projectionFovRequested.emit(0.0 if self._proj_ortho else float(self._fov_deg))

    def _on_fov_slider_changed(self, val: int) -> None:
        self._fov_deg = int(val)
        self.lbl_fov.setText(f"{self._fov_deg}°")
        if not self._proj_ortho:
            self.projectionFovRequested.emit(float(self._fov_deg))

    def _on_mesh_quality_changed(self, idx: int) -> None:
        key = str(self.combo_mesh_quality.itemData(idx) or "")
        if key and key != self._mesh_quality:
            self._mesh_quality = key
            self.meshQualityRequested.emit(key)

    def _on_analytic_normals_toggled(self, checked: bool) -> None:
        self._analytic_normals = bool(checked)
        self._prefetch_gen += 1
        if self._current >= 0 and self._orbitals_shown and not self._closed:
            self._refresh_surface()

    def _on_depth_cue_changed(self, *_args) -> None:
        on = bool(self.cb_depth_cue.isChecked())
        val = int(self.slider_depth_cue.value())
        self.slider_depth_cue.setEnabled(on)
        self.lbl_depth_cue.setText(f"{val}%")
        self.depthCueRequested.emit(on, val / 100.0)

    def _on_light_rig_changed(self, idx: int) -> None:
        from vendor.orcaview.lighting import STUDIO_LIGHT_RIGS
        rkey = str(self.combo_light_rig.itemData(idx) or "standard")
        spec = STUDIO_LIGHT_RIGS.get(rkey, STUDIO_LIGHT_RIGS["standard"])
        kx, ky = spec["key_xy"]
        amb_pct = int(round(float(spec["ambient_scale"]) * 100))
        sp_pct = int(round(float(spec["spec_gain"]) * 100))
        self.light_pad.set_default_xy(kx, ky)
        self.light_pad.set_direction_xy(kx, ky, emit=False)
        self.slider_ambient.blockSignals(True)
        self.slider_ambient.setValue(amb_pct)
        self.lbl_ambient.setText(f"{amb_pct}%")
        self.slider_ambient.blockSignals(False)
        self.slider_spec_gain.blockSignals(True)
        self.slider_spec_gain.setValue(sp_pct)
        self.lbl_spec_gain.setText(f"{sp_pct}%")
        self.slider_spec_gain.blockSignals(False)
        self.studioLightRequested.emit({
            "rig": rkey,
            "key_xy": (kx, ky),
            "ambient_scale": amb_pct / 100.0,
            "spec_gain": sp_pct / 100.0,
        })

    def _on_light_pad_moved(self, kx: float, ky: float) -> None:
        rkey = str(self.combo_light_rig.currentData() or "standard")
        self.studioLightRequested.emit({
            "rig": rkey,
            "key_xy": (float(kx), float(ky)),
            "ambient_scale": self.slider_ambient.value() / 100.0,
            "spec_gain": self.slider_spec_gain.value() / 100.0,
        })

    def _on_light_sliders_changed(self, *_args) -> None:
        amb_v = int(self.slider_ambient.value())
        sp_v = int(self.slider_spec_gain.value())
        self.lbl_ambient.setText(f"{amb_v}%")
        self.lbl_spec_gain.setText(f"{sp_v}%")
        self.studioLightRequested.emit({
            "rig": None,
            "key_xy": self.light_pad.direction_xy(),
            "ambient_scale": amb_v / 100.0,
            "spec_gain": sp_v / 100.0,
        })

    def _on_ao_slider_changed(self, val: int) -> None:
        self.lbl_ao.setText(f"{int(val)}%")
        self.aoStrengthRequested.emit(float(val) / 100.0)

    def _on_material_sliders_changed(self, *_args) -> None:
        sh = int(self.slider_shininess.value())
        tm = int(self.slider_transmode.value())
        ol = int(self.slider_outline.value())
        self.lbl_shininess.setText(str(sh))
        self.lbl_transmode.setText(f"{tm}%")
        self.lbl_outline.setText(f"{ol}%")
        self.materialParamsRequested.emit({
            "shininess": float(sh),
            "transmode": float(tm) / 100.0,
            "outline": float(ol) / 100.0,
        })

    def _on_clip_plane_changed(self, *_args) -> None:
        on = bool(self.cb_clip_plane.isChecked())
        val = int(self.slider_clip_plane.value())
        self.slider_clip_plane.setEnabled(on)
        self.lbl_clip_plane.setText(f"{val:+d}%" if val != 0 else "0%")
        self.clipPlaneRequested.emit(on, float(val))

    def _sync_material_sliders_from_style(self) -> None:
        if not hasattr(self, "slider_shininess"):
            return
        from vendor.orcaview.lighting import SURFACE_STYLE_PRESETS
        is_wire = (self._surface_style == "wireframe")
        cfg = SURFACE_STYLE_PRESETS.get(self._surface_style, SURFACE_STYLE_PRESETS["vmd_semi_rb"])
        sh = int(round(float(cfg.get("shininess", 98.0))))
        tm = int(round(float(cfg.get("transmode", 0.22)) * 100))
        ol = int(round(float(cfg.get("outline", 0.12)) * 100))
        ao = int(round(float(cfg.get("ao_strength", 0.24)) * 100))
        for sld, lbl, val, fmt in (
            (self.slider_shininess, self.lbl_shininess, sh, str(sh)),
            (self.slider_transmode, self.lbl_transmode, tm, f"{tm}%"),
            (self.slider_outline, self.lbl_outline, ol, f"{ol}%"),
            (self.slider_ao, self.lbl_ao, ao, f"{ao}%"),
        ):
            sld.blockSignals(True)
            sld.setValue(max(sld.minimum(), min(sld.maximum(), val)))
            lbl.setText(fmt)
            sld.blockSignals(False)
            sld.setEnabled(not is_wire)

    def _on_reset_advanced_clicked(self) -> None:
        from vendor.orcaview.lighting import STUDIO_LIGHT_RIGS
        if not self._analytic_normals:
            self.cb_analytic_normals.setChecked(True)
        self._fov_deg = 25
        self.slider_fov.blockSignals(True)
        self.slider_fov.setValue(25)
        self.lbl_fov.setText("25°")
        self.slider_fov.blockSignals(False)
        self._set_projection_mode(ortho=False, emit=False)

        self.cb_depth_cue.blockSignals(True)
        self.slider_depth_cue.blockSignals(True)
        self.cb_depth_cue.setChecked(False)
        self.slider_depth_cue.setValue(35)
        self.slider_depth_cue.setEnabled(False)
        self.lbl_depth_cue.setText("35%")
        self.cb_depth_cue.blockSignals(False)
        self.slider_depth_cue.blockSignals(False)

        std = STUDIO_LIGHT_RIGS["standard"]
        self.combo_light_rig.blockSignals(True)
        self.combo_light_rig.setCurrentIndex(max(0, self.combo_light_rig.findData("standard")))
        self.combo_light_rig.blockSignals(False)
        self.light_pad.set_default_xy(*std["key_xy"])
        self.light_pad.set_direction_xy(*std["key_xy"], emit=False)
        self.slider_ambient.blockSignals(True)
        self.slider_ambient.setValue(100)
        self.lbl_ambient.setText("100%")
        self.slider_ambient.blockSignals(False)
        self.slider_spec_gain.blockSignals(True)
        self.slider_spec_gain.setValue(100)
        self.lbl_spec_gain.setText("100%")
        self.slider_spec_gain.blockSignals(False)

        self.cb_clip_plane.blockSignals(True)
        self.slider_clip_plane.blockSignals(True)
        self.cb_clip_plane.setChecked(False)
        self.slider_clip_plane.setValue(0)
        self.slider_clip_plane.setEnabled(False)
        self.lbl_clip_plane.setText("0%")
        self.cb_clip_plane.blockSignals(False)
        self.slider_clip_plane.blockSignals(False)

        self._sync_material_sliders_from_style()
        self.resetAdvancedRequested.emit()

    def sync_from_canvas(self, canvas, *, mesh_quality: str | None = None) -> None:
        """首次挂载到主窗口画布时静默对齐画布当前投影 FOV 与骨架精度。"""
        if mesh_quality and hasattr(self, "combo_mesh_quality"):
            idx_mq = self.combo_mesh_quality.findData(str(mesh_quality))
            if idx_mq >= 0:
                self._mesh_quality = str(mesh_quality)
                self.combo_mesh_quality.blockSignals(True)
                self.combo_mesh_quality.setCurrentIndex(idx_mq)
                self.combo_mesh_quality.blockSignals(False)
        if canvas is not None and hasattr(canvas, "get_projection_fov"):
            fov = float(canvas.get_projection_fov())
            self._proj_ortho = (fov <= 0.5)
            if not self._proj_ortho:
                self._fov_deg = int(round(max(10.0, min(45.0, fov))))
                self.slider_fov.blockSignals(True)
                self.slider_fov.setValue(self._fov_deg)
                self.lbl_fov.setText(f"{self._fov_deg}°")
                self.slider_fov.blockSignals(False)
            self._refresh_proj_buttons()
