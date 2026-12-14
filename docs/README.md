# 文档索引（OrcaView Python 版）

> 先读根目录 [AGENTS.md](../AGENTS.md)、[PROJECT_STATUS.md](../PROJECT_STATUS.md) 与 [SPEC.md](../SPEC.md)。本目录存放现行专题规范与历史归档。C++ 版文档在独立分支 `C++静态编译重构QT6` 的 `orca-view-v2/`。

## 本轮交接
- [1.0.7 开发与验证记录](archive/DEVELOPMENT_LOG_2026-12.md#v107) 涵盖 SSH、取消、图形加速、回归算例和同版后续工作。
- [本地与集群计算监控](ssh-monitor.zh-CN.md) 说明 SSH 首次连接、设置保存、密钥权限、日志复核和临时文件生命周期。
- [ORCA 6.1.1 本地算例](../tests/data/orca611/README.md) 说明复算顺序、数据来源和期望结果。
- [1.0.6 开发与验证记录](archive/DEVELOPMENT_LOG_2026-12.md#v106) 涵盖 Python 修改入口、验证命令、性能测量、发布范围和 C++ 维护者待复核事项。

## 现行规范
- [modeling-shortcuts.zh-CN.md](modeling-shortcuts.zh-CN.md)：三维视口、选择与建模快捷键的唯一事实来源。
- [UI_DESIGN.md](UI_DESIGN.md)：界面设计令牌、字体、控件尺寸与色彩规范（`core/ui_tokens.py` 对应实现）。

## 冷区归档（`archive/`，平时不读）
- `archive/DEVELOPMENT_LOG_2026-12.md`、`archive/DEVELOPMENT_LOG_2026-11.md`：历史开发流水记录。
- `archive/ORCA-View-任务书-legacy-v2.1.md`：早期重构任务书。
- `archive/architecture-2026-11/`：2026-11-24 src-layout 迁移前架构讲解与图表快照。
- `archive/references/`：早期会议纪要与基组参考表格等内部资料。
- 其余专题归档：`archive/orca-out-versions.md`、`archive/dependency-audit.md`、`archive/architecture-and-size-report.md`、`archive/web-migration-plan.md`、`archive/windows-visual-checklist.md`。
