# ORCA 6.1.1 本地回归样例

2026-12-12 在 Windows 本机用本目录的输入文件单核计算。保留输出中的版本、输入回显、计算数值与终止标记，删去程序介绍、路径、主机信息和部分引文。所有数值用于检验解析和显示。测试无需安装 ORCA 或连接网络。

| 样例 | 回归要点 |
| --- | --- |
| `h2_nevpt2` | 两个单重态根，分别核对 NEVPT2 校正与总能量 |
| `water_pair` | 两段作业各有独立的 `JOB NUMBER`，第一段只统计一次 |
| `water_md` | 5 个分子动力学积分步，加初始帧共 6 帧。初速度由程序生成，复算时轨迹可能变化 |
| `so2_soc` | 20 行 SOC 校正的电偶极吸收谱 |
| `so2_phosp` | 只计算第一个三重态子能级的磷光速率，保留单个分量，不推断三态平均或寿命 |

复算磷光前先在同一目录运行 `so2_gs.inp` 与 `so2_ts.inp`，使用生成的几何与 Hessian 文件。输入中的绝热能隙来自两次几何优化的末能量之差，未加零点修正。大体积中间文件未入库。部分输出测试在临时目录内从真实双作业结果截取尚未写完的第二段，再追加完整数据。

计算设置参照 ORCA 6.1 手册的 [NEVPT2](https://www.faccts.de/docs/orca/6.1/manual/contents/modelchemistries/NEVPT2.html)、[分子动力学](https://www.faccts.de/docs/orca/6.1/manual/contents/moleculardynamics/moldyn.html) 和 [ESD 磷光](https://www.faccts.de/docs/orca/6.1/manual/contents/spectroscopyproperties/esd.html)章节。
