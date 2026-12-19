"""Runtime language selection and the English interface catalog."""
from __future__ import annotations

from collections.abc import Callable

from core import settings

LANGUAGES = (("zh_CN", "简体中文"), ("en_US", "English"))
_DEFAULT_LANGUAGE = "zh_CN"
_SUPPORTED = tuple(code for code, _ in LANGUAGES)
_language: str | None = None
_settings_path: str | None = None
_listeners: list[Callable[[], None]] = []


def _normalize(lang: object) -> str:
    return lang if isinstance(lang, str) and lang in _SUPPORTED else _DEFAULT_LANGUAGE


def get_language() -> str:
    """Read the active language, reloading when the settings file changes."""
    global _language, _settings_path
    try:
        path = settings._path()
    except OSError:
        path = None
    if _language is None or path != _settings_path:
        _language = _normalize(settings.get("language", _DEFAULT_LANGUAGE))
        _settings_path = path
    return _language


def set_language(lang: str, *, persist: bool = True) -> str:
    """Activate a supported language and notify registered callbacks."""
    global _language
    get_language()
    lang = _normalize(lang)
    if persist:
        settings.set("language", lang)
    _language = lang
    for callback in tuple(_listeners):
        try:
            callback()
        except Exception:
            # A callback may belong to a widget that has since been destroyed.
            continue
    return lang


def register_listener(cb: Callable[[], None]) -> None:
    if cb not in _listeners:
        _listeners.append(cb)


def unregister_listener(cb: Callable[[], None]) -> None:
    if cb in _listeners:
        _listeners.remove(cb)


def tr(zh_text: str, *, _lang: str | None = None, **kwargs) -> str:
    """Translate interface text and interpolate any named arguments."""
    lang = _lang if _lang is not None else get_language()
    text = _EN_CATALOG.get(zh_text, zh_text) if lang == "en_US" else zh_text
    return text.format(**kwargs) if kwargs else text


_EN_CATALOG = {
    "电荷 {q}": "Charge {q}",
    "多重度 {m}": "Multiplicity {m}",
    "{n} 面": "Faces: {n}",
    "{name} · ORCA 输入": "{name} · ORCA input",
    "已打开 ESP 表面：{name}": "ESP surface opened: {name}",
    "载入中：{name}": "Loading {name}…",
    "解析失败：{error}": "Parsing failed: {error}",
    "无法解析输入文件": "Unable to parse input",

    "请在原文中调整任务和继承的坐标。": "Edit the job sequence and inherited coordinates directly in the input.",
    "目标文件不可写。请检查权限或另存为新文件。": "Cannot write to this file. Check permissions or save to a new file.",
    "无法安全修改 %scf，请检查输入。": "Cannot safely edit %scf. Check the input.",
    "当前任务摘要": "Job summary",

    "未保存的修改": "Unsaved changes",
    "是否保存对 {name} 的修改？": "Save changes to {name}?",
    "保存 / 另存为…": "Save / Save as…",
    "不保存": "Don't save",
    "未命名": "Untitled",
    "保存失败：{error}": "Save failed: {error}",
    "已保存：{path}": "Saved: {path}",
    "已保存 {name}": "Saved {name}",
    "保存结构": "Save structure",
    "保存分子结构": "Save molecular structure",
    "导出失败": "Export failed",
    "ORCA 输入文件 (*.inp);;XYZ 结构文件 (*.xyz)": "ORCA input (*.inp);;XYZ structure (*.xyz)",
    "XYZ 结构文件 (*.xyz);;ORCA 输入文件 (*.inp)": "XYZ structure (*.xyz);;ORCA input (*.inp)",
    "当前结构与轨道不匹配，已暂时隐藏等值面。": "Orbitals hidden because the geometry has changed.",
    "已恢复匹配的轨道等值面。": "Matching orbital surfaces restored.",
    "无法安全修改 %pal，请检查输入。": "Cannot safely edit %pal. Check the input.",
    "发现 {version} 的新构建": "A newer build of {version} is available",
    "无法保存设置，请检查文件权限和可用空间后重试。": "Could not save settings. Check permissions and free disk space, then try again.",
    " · 待核对输出": " · Output unverified",
    "优化 + 数值频率 Opt NumFreq": "Optimization + numerical frequencies (Opt NumFreq)",
    "已同步": "Synced",
    "请核对原文": "Check input",
    "无法无损同步。请手动编辑原文，或重新同步以按表单生成。": "Some original directives may be lost. Edit the text directly or resync to rebuild from the form.",
    "任务 {n}": "Job {n}",
    "电荷 {q} · 多重度 {m}": "Charge {q} · Multiplicity {m}",
    "无法安全替换原文件的坐标，请将当前结构另存为新文件。": "Cannot safely replace coordinates. Save the structure as a new file.",
    "请选择 .inp 或 .xyz 文件。": "Choose an .inp or .xyz file.",

    # Calculation monitor
    "初始化": "Initialization",
    "SCF 求解": "SCF",
    "势能面扫描": "Surface scan",
    "激发态求解": "Excited states",
    "完成": "Complete",
    "等待输出": "Waiting for output",
    "迭代中": "Iterating",
    "几何优化与路径求解已收敛": "Geometry optimization and path search converged",
    "ORCA 异常终止，请检查实时日志中的错误位置": "ORCA terminated abnormally. Check the live log for errors.",
    "检测到 {n} 个虚频（最低 {low:.1f} cm⁻¹）": "Imaginary frequencies: {n} (lowest {low:.1f} cm⁻¹)",
    "自旋污染偏高：<S²> = {s:.4f}（偏差 {dev:+.4f}）": "High spin contamination: <S²> = {s:.4f} (deviation {dev:+.4f})",
    "优化信赖半径收缩至 {radius:.4f} Bohr，势能面可能较平坦或震荡": "Trust radius reduced to {radius:.4f} bohr. The surface may be flat or the optimizer may be oscillating.",
    "{n} 核并行": "Parallel cores: {n}",
    "MaxCore {mb:.0f} MB/核": "MaxCore {mb:.0f} MB/core",
    "{n} 原子": "Atoms: {n}",
    "最新 SCF（第 {index} 轮 · {algos}）：{n} 步，{status}": "SCF cycle {index} · {algos} · {n} iterations · {status}",
    " · 收敛项 {ok}/{total}": " · Converged criteria {ok}/{total}",
    "几何优化第 {step} 步{de}{crit}": "Geometry step {step}{de}{crit}",
    "频率分析完成：{n} 个振动模式（{imag} 个虚频）": "Frequency analysis complete · {n} modes ({imag} imaginary)",
    "数值频率位移进度：{done}{total}": "Numerical frequency displacements {done}{total}",
    "TD-DFT 解析 {n} 个激发态 · 最强跃迁 S{state} ": "TD-DFT · {n} excited states · strongest transition S{state} ",
    "TD-DFT 已求得 {n} 个激发态": "TD-DFT · {n} excited states",
    " · 总耗时 {time}": " · Total time {time}",
    "ORCA 正常结束{time}": "ORCA terminated normally{time}",
    "SCF 迭代": "SCF iterations",
    "资源监控": "Resources",
    "实时日志": "Live log",
    "ORCA 作业监控": "ORCA job monitor",
    "ORCA 磁盘使用量": "ORCA disk usage",
    "SCF 能量": "SCF energy",
    "✓ 已完成": "✓ Completed",
    "✓ 已收敛": "✓ Converged",
    "内存 {m}": "Memory {m}",
    "内存占用": "Memory usage",
    "几何优化": "Geometry optimization",
    "均方根步长": "RMS step",
    "密度变化": "Density change",
    "左:% · 右:MB": "Left % · right MB",
    "左:MB/s · 右:MB": "Left MB/s · right MB",
    "打开作业所在目录": "Open job folder",
    "收敛残差": "Convergence residual",
    "最大步长": "Maximum step",
    "点击优化点锁定该步并同步 SCF · ←/→ 切步 · 滚轮缩放 · 双击复位": "Click a step to pin it and sync SCF · ←/→ change step · Scroll to zoom · Double-click to reset",
    "独占内存 MB": "Private memory (MB)",
    "进程": "Processes",
    "累计 读 {rt} / 写 {wt}": "Total read {rt} / written {wt}",
    "读 {r:.2f} / 写 {w:.2f}": "Read {r:.2f} / write {w:.2f}",
    "ORCA磁盘 读{r:.1f}/写{w:.1f} MB/s · 累计 {rt}/{wt}": "ORCA disk read {r:.1f} / write {w:.1f} MB/s · Total {rt}/{wt}",
    "ORCA 占用 MB": "ORCA usage (MB)",
    "t = {t:.0f}s · ORCA 读速 {r:.2f} MB/s · 写速 {w:.2f} MB/s · 累计读 {rt} · 累计写 {wt}": "t = {t:.0f}s · ORCA read {r:.2f} MB/s · write {w:.2f} MB/s · Total read {rt} · written {wt}",
    "|E - E末|": "|E - E(final)|",
    "写速 MB/s": "Write (MB/s)",
    "整机占用 %": "System usage (%)",
    "等待光谱数据…": "Waiting for spectrum data…",
    "等待收敛指标…": "Waiting for convergence data…",
    "等待计算数据…": "Waiting for calculation data…",
    "累计写 MB": "Written (MB)",
    "累计读 MB": "Read (MB)",
    "读速 MB/s": "Read (MB/s)",
    "能量": "Energy",
    "等待 SCF 迭代…": "Waiting for SCF iterations…",
    "正在采集…": "Sampling…",
    "整机 CPU %": "System CPU (%)",
    "暂存 MB": "Scratch (MB)",
    "未检测到 orca.exe，请在设置中指定 ORCA 安装目录或配置环境变量 ORCA_PATH": "Set the ORCA folder in Settings or define ORCA_PATH to locate orca.exe.",
    "同名 .gbw 已存在。请使用新的输入文件名。": "A .gbw file already exists. Use a new input name.",
    "同名 .out 已存在。请监控该输出或另存为新的输入文件名。": "An output file already exists. Monitor it or save the input under a new name.",
    "SCF #{i}（{n} 步）": "SCF #{i} ({n} steps)",
    "未同步：主窗口暂时无法重新载入 {name}（详见主窗口状态栏）": "Sync failed. See the main window status bar for details about {name}.",
    "已发起同步：主窗口正在载入最新文件 {name}": "Sync started. Loading the latest {name} in the main window.",
    "输入文件不存在：{inp}": "Input file not found — {inp}",
    "等待 {name}…": "Waiting for {name}…",
    " · 较上步 {de:+.3f} kcal/mol": " · {de:+.3f} kcal/mol vs previous",
    "（点击锁定此步）": " (click to pin this step)",
    "（阈值 {tol:.2e} · {tag} · 点击锁定此步）": " (threshold {tol:.2e} · {tag} · click to pin this step)",
    "t = {t:.0f}s · 整机 CPU {v:.0f}% · ORCA CPU {o:.0f}%": "t = {t:.0f}s · System CPU {v:.0f}% · ORCA CPU {o:.0f}%",
    "t = {t:.0f}s · 整机内存 {v:.0f}% · ORCA 独占 {o:.1f} MB": "t = {t:.0f}s · System memory {v:.0f}% · ORCA private {o:.1f} MB",
    "t = {t:.0f}s · 作业暂存 {v:.1f} MB": "t = {t:.0f}s · Job scratch {v:.1f} MB",
    "模块 {module} · 峰值内存 {mb:.1f} MB": "{module} · Peak memory {mb:.1f} MB",
    "1 个态": "1 state",
    "主窗口": "Main window",
    "当前锁定查看的优化步（Esc）": "Viewing a pinned optimization step. Press Esc to return to the latest step.",
    "在主窗口三维视图中载入此计算结果": "Load this result in the main 3D view",
    "电子能量": "Electronic energy",
    "上一轮 SCF": "Previous SCF cycle",
    "下一轮 SCF / 回到最新": "Next SCF cycle or return to latest",
    "最新": "Latest",
    "能量变化 |ΔE|": "Energy change |ΔE|",
    "CPU 占用率": "CPU usage",
    "模块峰值内存": "Peak memory by module",
    "活跃进程": "Active processes",
    "ORCA 内存与进程": "ORCA memory and processes",
    "全部": "All",
    "关键步": "Key steps",
    "告警/错误": "Warnings and errors",
    "检索 ORCA 输出内容…": "Search ORCA output…",
    "自动滚动": "Auto-scroll",
    "复制": "Copy",
    "末尾": "End",
    "终止计算": "Stop calculation",
    "确定终止当前 ORCA 计算吗？已运行的计算进度将丢失。": "Stop this ORCA calculation? Current progress will be lost.",
    "作业仍在运行": "Job still running",
    "当前 ORCA 计算尚未结束，关闭监控窗口前请选择处理方式：": "Choose what to do with the running ORCA job before closing the monitor.",
    "保持后台运行": "Keep running in background",
    "终止计算并关闭": "Stop job and close",
    "起始构型": "Initial geometry",
    "已收敛": "Converged",
    "模块峰值": "Module peak",
    "错误终止": "Abnormal termination",
    "外部运行中": "Running externally",
    "监控中": "Monitoring",
    "待启动": "Ready to start",
    "{n} 核": "{n} cores",
    "{mb:.0f} MB/核": "{mb:.0f} MB/core",
    "较上步 {de:+.2f} kcal/mol": "{de:+.2f} kcal/mol vs previous",
    "共 {n} 步": "{n} steps",
    "阈值 {value:.1e}": "Threshold {value:.1e}",
    "共 {n} 步 · {algo}": "{n} steps · {algo}",
    "Iter {i} · 阈值 {tol:.0e}": "Iter {i} · threshold {tol:.0e}",
    "{name} · 阈值 {tol:.0e}": "{name} · threshold {tol:.0e}",
    "{n} 进程": "{n} processes",
    # Input generator and cluster scheduling
    "默认详略": "Default",
    " 核": " cores",
    "并行核数与单核内存": "Cores and memory per core",
    "可直接输入核数或微调": "Type a value or use the arrows",
    "输出详略与附加关键词": "Output and additional keywords",
    "附加输入块（可选）": "Additional blocks (optional)",
    "计算相态与隐式溶剂模型": "Phase and implicit solvation model",
    "常用溶剂快捷选择": "Common solvents",
    "选择溶剂": "Solvent",
    "打开监控会关闭输入窗口并清空待办列表，磁盘上的文件将保留。继续吗？": "Close the editor and clear pending jobs to open the monitor? Files on disk will be kept.",
    "未识别提交返回的作业号。": "Could not read the submitted job ID.",
    "集群命令执行失败（退出码 {n}），请核对命令、环境和目录权限。": "The scheduler command exited with code {n}. Check the commands, environment and folder permissions.",
    "请选择非空且不超过 16 MiB 的文本输入文件。": "Select a nonempty text input up to 16 MiB.",
    "输入文件与上传分隔符冲突。": "The input conflicts with the upload delimiter.",
    "请移除脚本或命令中的密钥、口令和令牌。": "Remove keys, passwords and tokens from the commands and script.",
    "请在设置中选择集群调度器并填写队列查询命令。": "Select a scheduler and enter a queue command in Settings.",
    "输出规则请使用 .out 或 .log，可用 {job_name} 和 {job_id}。": "Use an .out or .log pattern with optional {job_name} and {job_id}.",
    "请在设置中填写远程工作目录和集群上的 ORCA 可执行文件。": "Set the remote working directory and ORCA executable in Settings.",
    "集群 ORCA 程序须使用远程绝对路径。": "Use the absolute path to ORCA on the cluster.",
    "队列名称仅支持字母、数字、点、下划线和短横线。": "Use letters, digits, dots, underscores and hyphens for the queue name.",
    "时限请填写正的 HH:MM:SS。": "Enter a positive HH:MM:SS duration.",
    "提交命令必须包含 {script}。": "The submit command must include {script}.",
    "脚本须以 #! 开头，并包含 {orca}、{input} 和 {output}。": "Start the script with #! and include {orca}, {input} and {output}.",
    "SSH 命令超时或无法连接。": "The SSH command timed out or could not connect.",
    "返回的队列过大，请缩短历史范围。": "Queue response too large. Shorten the history range.",
    "脚本占位符无效或缺少队列名称，请检查模板。": "Check the script placeholders and queue name.",
    "提交未确认，请先在队列核对 {name}，避免重复提交。": "Submission unconfirmed. Look up {name} in the queue before trying again. ",
    "状态未知": "Unknown",
    "队列响应不完整，请刷新。": "Incomplete queue response. Refresh to retry.",
    "已提交": "Submitted",
    "排队中": "Pending",
    "运行中": "Running",
    "正在收尾": "Finishing",
    "已挂起": "Suspended",
    "调度已结束": "Scheduler finished",
    "已取消": "Cancelled",
    "超出时限": "Timed out",
    "内存不足": "Out of memory",
    "节点故障": "Node failure",
    "被抢占": "Preempted",
    "异常结束": "Failed",
    "部分队列记录的列数不符，已跳过。": "Skipped records with unexpected column counts.",
    "无法解析调度器返回的队列，请核对预设和字段顺序。": "Could not parse the queue. Check the preset and field order.",
    "历史查询不可用，离队作业可能无法确认终态。": "History unavailable. Final status may be unknown for jobs outside the active queue.",
    "队列中未找到，等待历史记录": "Missing from queue, awaiting history",
    "退出码 {code}": "Exit code {code}",
    "选择作业后可指定对应的 .out 或 .log": "Select a job and enter its .out or .log path",
    "监控输出": "Monitor output",
    "计算监控 · SSH 作业队列": "Monitor · SSH job queue",
    "切换到本机或其他输出…": "Switch to local or another output…",
    "仅 ORCA 作业": "ORCA jobs only",
    "当前账号全部作业": "All my jobs",
    "全部状态": "All states",
    "仅队列查询": "Queue query only",
    "仅历史记录": "History only",
    "队列 {live} · 仅历史 {past} · 识别为 ORCA {matched}/{total}": "Queue {live} · History only {past} · ORCA matches {matched}/{total}",
    "切换到「当前账号全部作业」可查看未识别项。": "Choose “All my jobs” to view unmatched jobs.",
    "部分记录的作业号无效，已跳过。": "Skipped records with invalid job IDs.",
    "识别依据": "Matched by",
    "已跟踪": "Tracked",
    "未识别": "Unmatched",
    "执行命令": "Command",
    "上一页": "Previous",
    "下一页": "Next",
    "活动作业": "Active",
    "异常作业": "Failed or cancelled",
    "已结束": "Finished",
    "作业号": "Job ID",
    "作业名称": "Name",
    "调度状态": "Scheduler state",
    "退出码与原因": "Exit code and reason",
    "请先选择一个作业。": "Select a job first.",
    "查询失败。": "Query failed.",
    "队列未更新。": "Queue not updated. ",
    "正在查询…": "Querying…",
    "找到 {n} 个 ORCA 作业。": "Found {n} ORCA jobs. ",
    "配置名称（可选）": "Profile name (optional)",
    "记住此配置": "Save profile",
    "移除": "Remove",
    "仅 SFTP 文件监控": "SFTP file only",
    "调度系统": "Scheduler",
    "打开计算监控时自动进入我的 ORCA 队列": "Open my ORCA queue automatically when starting the monitor",
    "仅查询登录用户的作业": "Query only the signed-in user's jobs",
    "可留空，部分集群未启用历史查询": "Optional for sites without accounting",
    "额外的 ORCA 作业名规则，如 chem-orca-*": "Extra ORCA job name pattern, e.g. chem-orca-*",
    "相对工作目录，例如 {job_name}.out 或 run.log": "Relative to the job folder, e.g. {job_name}.out or run.log",
    "队列查询": "Queue command",
    "历史查询": "History command",
    "作业名匹配": "Job name filter",
    "输出文件规则": "Output pattern",
    "测试查询": "Test query",
    "刷新间隔": "Refresh interval",
    "留空使用集群默认队列": "Leave blank for the site's default queue",
    "工作目录": "Working folder",
    "远程 ORCA": "Remote ORCA",
    "分区或队列": "Partition or queue",
    "时限（时:分:秒）": "Time (HH:MM:SS)",
    "提交命令": "Submit command",
    "恢复当前调度器的命令与脚本": "Restore scheduler commands and script",
    "远程提交（可选） · 仅使用可信的远程命令和脚本，不要填写密码或密钥内容。": "Optional remote submission · Use trusted commands and scripts. Keep secrets out of these fields.",
    "可在脚本中加载模块。{cores} 为峰值核数，{maxcore} 为单核 MB，{memory_mb} 为峰值总内存预留 25% 余量后的申请量。": "Load modules here if needed. {cores} is peak CPU count, {maxcore} is MB per core and {memory_mb} includes 25% headroom on the requested memory.",
    "恢复预设": "Restore preset",
    "覆盖当前查询命令、提交命令及脚本？": "Replace the current commands and job script?",
    "自定义命令": "Custom commands",
    "请输入一个配置名称。": "Enter a profile name.",
    "提示": "Notice",
    "覆盖配置": "Replace profile",
    "替换这个名称下的连接和脚本？": "Replace the connection and script for this profile?",
    "每行用 | 分隔作业号、状态、名称、目录、命令、退出码、输出路径、原因。后五列可省略。提交命令须输出作业号。": "Separate ID, state, name, directory, command, exit code, output path and reason with |. The last five are optional. Print the ID on submission.",
    "使用 PBS Professional 或 OpenPBS 的 JSON 输出。": "Use PBS Professional or OpenPBS JSON output.",
    "使用 squeue 和 sacct 的竖线分隔格式。历史默认查询最近一天。": "Use pipe-separated squeue and sacct output. History defaults to one day.",
    "bjobs 使用竖线分隔。预设按整机预留内存，按槽计费的站点请调整 rusage。": "Use pipe-separated bjobs output. Adjust the per-host rusage preset for sites that reserve memory per slot.",
    "提交到集群": "Submit to cluster",
    "当前提交结束后暂停": "Pause after this submission",
    "正在等待集群确认，不会提交后续作业。": "Waiting for acknowledgement. Remaining jobs are paused.",
    "计算设置…": "Settings…",
    "每个输入文件单独提交，文件内的串联步骤保持原顺序。并发和资源分配由集群调度器管理。": "Each file is submitted independently. Steps within one file run in order. The scheduler manages concurrency and resources.",
    "保存 ORCA 输入": "Save ORCA input",
    "批量添加文件…": "Add files…",
    "确认提交": "Confirm submission",
    "提交 {n} 份输入到 {host} 的 {system} 队列？": "Submit {n} inputs to {system} on {host}?",
    "未找到本机 ORCA，请在计算设置中指定程序位置。": "Local ORCA was not found. Set the executable location in Settings.",
    "无法启动计算": "Cannot start job",
    "多作业提交 · SSH": "Multiple jobs · SSH",
    "文件已在调度队列中": "File already queued",
    "写入失败": "Write failed",
    "请先添加输入文件。": "Add input files first.",
    "只上传输入和脚本。外部依赖文件请预先放到远程，并使用远程绝对路径。可能产生计算费用。": "Only inputs and scripts are uploaded. Stage dependencies separately and use absolute remote paths. Compute charges may apply.",
    "已暂停提交": "Submissions paused",
    "提交状态未知，请检查队列。": "Submission status unknown. Check your queue.",
    "本机": "Local",
    "保存并提交 SSH": "Save and submit via SSH",
    "保存并运行 ORCA": "Save and run ORCA",
    "在远程独立目录提交并监控作业": "Submit in a separate folder and monitor the job",
    "保存输入文件并立即启动实时作业监控": "Save the input and start live monitoring",
    "保存当前输入并加入队列…": "Save and enqueue…",
    "提交待办作业": "Submit pending jobs",
    "上移": "Move up",
    "下移": "Move down",
    "移除选中": "Remove selected",
    "查看集群队列": "View cluster queue",
    "输入文件读取失败，请检查路径和内容。": "Cannot read the input. Check the path and file contents.",
    "SSH 未配置完整。": "Incomplete SSH settings. ",
    "请在下方填写参数，或按手册用逗号分隔各分量。": "Use the fields below or separate components with commas.",
    "坐标原点": "Coordinate origin",
    "指定坐标（与分子坐标单位一致）": "Custom coordinates (molecular coordinate units)",
    "电场原点": "Field origin",
    "电子展宽温度": "Smearing (K)",
    "原点坐标": "Origin",
    "电场 EField": "EField",
    "四极场 QField": "QField",
    "电子展宽": "SmearTemp",
    "稳定性检查": "Stability",
    "用于远程计算监控。只保存连接信息和密钥路径，提交脚本可稍后在设置中配置。": "For remote monitoring. Only connection details and the key path are saved. Set up job scripts later in Settings.",
    "连接信息与脚本保存在本机。只监控文件时无需配置调度器。": "Connection details and scripts are stored locally. A scheduler is optional for file monitoring.",
    "可选，用作业号关联调度状态": "Optional job ID for scheduler status",
    "SSH 输出文件": "SSH output file",
    "SSH 作业队列": "SSH queue",
    "打开作业队列": "Open job queue",
    "已保存的配置": "Saved profile",
    "作业号格式无效。": "Invalid job ID.",
    "作业队列": "Job queue",
    "等待队列匹配": "Matching queue…",
    "未匹配作业，请从队列选择或指定作业号": "No matching job. Pick a job or enter its ID.",
    "输出尚未确认正常结束": "Normal termination unconfirmed",
    "均匀电场，按 X、Y、Z 输入原子单位分量": "Uniform field components X, Y, Z in atomic units",
    "电子占据展宽温度（K）": "Electronic smearing temperature (K)",
    "四极电场，输入六个独立分量": "Six independent quadrupole field components",
    "自动生成拟合辅助基组": "Generate an auxiliary fitting basis",
    "慢收敛阻尼 SCF": "Use SCF damping for slow convergence",
    "KDIIS 加速收敛": "Accelerate SCF with KDIIS",
    "忽略已有 .gbw 重新初猜": "Ignore existing .gbw for the initial guess",
    "保留电子密度文件": "Keep the electron density file",
    "输出分子轨道系数": "Print molecular orbital coefficients",
    "输出完整基组信息": "Print full basis information",
    "MBIS 原子电荷": "MBIS charges",
    "Hirshfeld 电荷分析": "Hirshfeld charges",
    "CHELPG 静电势拟合电荷": "CHELPG electrostatic charges",
    "Mayer 键级分析": "Mayer bond orders",
    "输出 .wfx 供波函数分析": "Write a .wfx file for wavefunction analysis",
    "自然布居分析，需配置 NBO": "Natural population analysis, requires NBO",
    "自然键轨道分析，需配置 NBO": "Natural bond orbital analysis, requires NBO",
    "启用二阶自洽场收敛": "Enable second-order SCF",
    "禁用二阶自洽场收敛": "Disable second-order SCF",
    "信赖域增广海森矩阵优化": "Trust-region augmented Hessian",
    "禁用自动 TRAH": "Disable automatic TRAH",
    "为难收敛体系增强阻尼": "Increase damping for difficult convergence",
    "关闭对称性处理": "Disable symmetry handling",
    "输出全部布居分析": "Print all population analyses",
    "2016 同位素精确质量": "2016 isotope masses",
    "全电子相关（不冻结内层）": "Correlate all electrons",
    "强制数值梯度": "Force numerical gradients",
    "波函数稳定性检查": "Check wavefunction stability",
    "空格分隔，如 EField SlowConv PrintBasis": "Space-separated, e.g. EField SlowConv PrintBasis",
    "气相（无）": "Gas (none)",
    "第 {n} 步的关键词参数无效，请检查各分量。": "Invalid keyword parameters in step {n}. Check the components.",
    "ORCA 批处理工具": "ORCA batch processing",
    "选择多个 .out / .log 文件…": "Choose output files…",
    "导出汇总表…": "Export summary…",
    "批量提取最终 .xyz…": "Extract final XYZ structures…",
    "最终能量 (Eh)": "Final energy (Eh)",
    "虚频数": "Imaginary frequencies",
    "峰值内存 (MB)": "Peak memory (MB)",
    "输出批量汇总": "Output summary",
    "选择多个 .inp 文件…": "Choose input files…",
    "已选 0 个 .inp": "0 input files selected",
    "统一核数 (0=不改)": "Cores (0 keeps original)",
    "统一 MaxCore MB (0=不改)": "MaxCore in MB (0 keeps original)",
    "关键词替换": "Replace keywords",
    "原字符串（如 def2-SVP）": "Find (e.g. def2-SVP)",
    "替换为（如 def2-TZVP）": "Replace with (e.g. def2-TZVP)",
    "执行批量改写（输出到选定目录）…": "Rewrite inputs in a selected folder…",
    "输入文件批量改写": "Rewrite inputs",
    "选择多个 .xyz 结构文件…": "Choose XYZ structures…",
    "已选 0 个 .xyz": "0 XYZ files selected",
    "计算路由 (!)": "Keywords (!)",
    "多重度": "Multiplicity",
    "核数": "Cores",
    "批量生成 .inp（输出到选定目录）…": "Generate inputs in a selected folder…",
    "批量结构转输入 (.xyz→.inp)": "Convert XYZ to INP",
    "选择输出文件": "Choose output files",
    "是": "Yes",
    "否": "No",
    "选择 .xyz 批量输出目录": "Choose XYZ output folder",
    "选择多个 .xyz 结构文件": "Choose XYZ structures",
    "XYZ 结构 (*.xyz);;所有文件 (*)": "XYZ files (*.xyz);;All files (*)",
    "选择 .inp 批量输出目录": "Choose INP output folder",
    "导出批量汇总": "Export summary",
    "导出完成": "Export complete",
    "选择输入文件": "Choose inputs",
    "ORCA 输入 (*.inp);;所有文件 (*)": "ORCA inputs (*.inp);;All files (*)",
    "选择批量输出目录": "Choose an output folder",
    "已选 {n} 个 .inp": "{n} input files selected",
    "已选 {n} 个 .xyz": "{n} XYZ files selected",
    "自动识别 {n} 组热力学组合配对": "Detected {n} composite thermochemistry pairs",
    "帧 {i} / {n}": "Frame {i} / {n}",
    "首末帧原子数不一致，无法插值。": "Cannot interpolate between different atom counts.",
    "正在播放首末帧插值动画…": "Interpolating between first and last frames…",
    "插值播放已到末帧。": "Interpolation reached the last frame.",
    "正在核对远程输出 {pct}%": "Verifying remote output {pct}%",
    "已打开作业监控 {name}": "Monitoring {name}",
    "ORCA 文件 (*.inp *.out *.log);;所有文件 (*)": "ORCA files (*.inp *.out *.log);;All files (*)",
    "按缩放调整大分子球体细节（实验性）": "Adaptive sphere detail (experimental)",
    "正交远景使用简化球体，放大后恢复网格。带预计算阴影的样式和高清导出保留网格。": "Simplify distant spheres in orthographic views. Keep meshes for baked shadows and high-resolution exports.",
    "屏幕空间环境光遮蔽（实验性）": "Screen-space ambient occlusion (experimental)",
    "用深度信息增强相邻表面的阴影。显存不足时恢复标准绘制。": "Use depth to shade nearby surfaces. Low GPU memory triggers standard rendering.",
    "轨道顺序无关透明（实验性）": "Order-independent orbital transparency (experimental)",
    "混合相互遮挡的半透明轨道。剖切和高清导出沿用标准绘制。": "Blend overlapping translucent orbitals. Clipping and high-resolution exports use standard rendering.",
    "自适应轨道预览网格（实验性）": "Adaptive orbital preview grid (experimental)",
    "仅在大网格预览时减少远离原子的采样点，最终结果仍按指定步长计算。": "Reduce samples far from atoms in large previews. Final results use the requested grid spacing.",
    "使用 OpenCL 求值和提取等值面（实验性）": "OpenCL orbital grids and isosurfaces (experimental)",
    "重启后生效。设备不支持或显存不足时自动使用 CPU。":
        "Restart to apply. Falls back to CPU for unsupported devices or insufficient memory.",
    "已取消优化，保留当前结构。": "Optimization cancelled. Current geometry retained.",
    "正在优化结构{hint}，再次点击可取消。": "Optimizing geometry{hint}. Click again to cancel.",
    "正在优化 {n} 个氢原子，再次点击可取消。": "Optimizing {n} hydrogen atoms. Click again to cancel.",
    "取消批处理": "Cancel batch",
    "正在取消，已完成的文件将保留…": "Cancelling. Completed files will be kept…",
    "批处理失败": "Batch failed",
    "批处理完成": "Batch complete",
    "已写出 {ok} 个文件，共选择 {total} 个。": "Wrote {ok} of {total} selected files.",
    "取消加载并关闭标签页": "Cancel loading and close tab",
    "准备解析": "Preparing to parse",
    "SSH 连接中断，请检查网络、主机和端口。": "SSH disconnected. Check the network, host and port.",
    "主机尚未验证或指纹已变化。请向管理员核对指纹，在系统 SSH 中确认后重试。":
        "Unknown or changed host key. Verify the fingerprint with the administrator and confirm it in your SSH client.",
    "私钥权限过宽。请限制为当前用户可读，或启用受保护的临时副本。":
        "Restrict private key access to your account or enable the protected temporary copy.",
    "身份验证失败。请检查用户名和密钥。加密密钥请先加入 SSH 代理，密钥路径留空。":
        "Authentication failed. Check your username and key. For encrypted keys, use an SSH agent and leave the path blank.",
    "集群未启用 SFTP，请联系管理员。": "SFTP is unavailable. Contact the cluster administrator.",
    "请填写集群上的文件路径。": "Enter a path on the cluster.",
    "请选择远程 .out 或 .log 输出文件。": "Select a remote .out or .log file.",
    "未找到系统 OpenSSH 客户端，请安装后重试。": "Install the OpenSSH client and try again.",
    "请填写集群登录用户名。": "Enter the cluster username.",
    "SSH 端口应在 1 至 65535 之间。": "The SSH port must be between 1 and 65535.",
    "SFTP 响应无效。": "Invalid SFTP response.",
    "SSH 连接超时。": "SSH connection timed out.",
    "连接已取消。": "Connection cancelled.",
    "目录过大，请直接输入完整输出路径。": "Directory too large. Enter the full output path.",
    "请选择可读取的普通输出文件。": "Choose a readable, regular output file.",
    "请填写密钥文件路径，勿粘贴密钥内容。": "Enter the key path. Never paste the private key.",
    "请选择本机有效的 SSH 私钥文件。": "Select a valid local SSH private key file.",
    "无法创建仅当前用户可读的临时密钥。": "Could not create a temporary key restricted to your account.",
    "远程路径不存在，正在等待输出文件。": "Path not found. Waiting for remote output.",
    "无权读取该远程路径。": "Access denied on the remote path.",
    "集群拒绝了文件读取请求。": "The cluster denied the read request.",
    "请输入 SSH 主机名或 IP 地址。": "Enter an SSH hostname or IP address.",
    "主机名或 IP 地址": "Hostname or IP address",
    "登录节点": "Login node",
    "集群登录用户名": "Cluster username",
    "用户名": "Username",
    "可留空，使用 SSH 代理或默认密钥": "Leave blank for an agent or default key",
    "私钥文件": "Private key",
    "使用仅当前用户可读的临时密钥副本": "Use a temporary key copy restricted to my account",
    "适用于下载目录权限过宽的密钥。握手后删除副本，原文件保持不变。":
        "For keys with broad download permissions. The copy is removed after authentication. The original is unchanged.",
    "测试连接": "Test connection",
    "选择 SSH 私钥文件": "Select an SSH private key",
    "密钥文件 (*.pem *.key *.txt);;所有文件 (*)": "Key files (*.pem *.key *.txt);;All files (*)",
    "正在连接…": "Connecting…",
    "选择远程 ORCA 输出": "Choose remote ORCA output",
    "远程目录，留空进入主目录": "Remote directory, blank for home",
    "上一级": "Up",
    "刷新": "Refresh",
    "正在读取远程目录…": "Loading remote directory…",
    "计算监控": "Job monitor",
    "本地任务": "Local job",
    "例如 ~/jobs/water.out": "e.g. ~/jobs/water.out",
    "浏览远程目录…": "Browse cluster…",
    "输出文件": "Output file",
    "保存 SSH 配置到设置，仅记录连接信息和密钥路径": "Save SSH settings (connection details and key path only)",
    "超算集群 · SSH": "Cluster · SSH",
    "超算集群 · SSH（可选）": "Cluster · SSH (optional)",
    "用于只读监控远程 ORCA 输出。仅保存连接信息和密钥路径，可在设置中修改。":
        "Monitor remote ORCA output in read-only mode. Edit the connection and key path in Settings.",
    "选择输入文件…": "Choose input…",
    "选择本地文件…": "Choose local file…",
    "首次连接请先在系统 SSH 中核对并确认主机指纹。":
        "Before connecting, verify the host fingerprint in your system SSH client.",
    "选择本机输入文件并启动 ORCA，或监控已有的输出文件。":
        "Start ORCA from a local input file or monitor an existing output file.",
    "只读跟踪集群输出。关闭监控不会终止远程作业。":
        "Read-only monitoring. Closing this window leaves the remote job running.",
    "选择本地 .inp 文件，启动 ORCA 并监控计算。": "Select a local .inp file to run ORCA and monitor the job.",
    "开始监控": "Start monitoring",
    "端口": "Port",
    "连接成功，SFTP 可用。": "Connected. SFTP is available.",
    "无法读取远程目录。": "Could not list the remote directory.",
    "双击进入目录，或选择 .out 和 .log 文件。": "Double-click a folder or choose an .out or .log file.",
    "连接失败，请检查配置。": "Connection failed. Check the settings.",
    "已暂停读取，远程作业不受影响。": "Monitoring paused. Remote job unaffected.",
    "本地临时文件写入失败，请检查可用空间。": "Could not write the local copy. Check disk space.",
    "{n} 秒后重试": "Retrying in {n} s",
    "已连接 · 已同步 {size} MiB": "Connected · {size} MiB synced",
    "正在同步 {pct}%": "Syncing {pct}%",
    "读取期间文件发生变化，将重新同步。": "Output changed during transfer. Retrying.",
    "正在等待远程输出文件…": "Waiting for remote output…",
    "正在监控远程输出 {name}": "Monitoring remote output {name}",
    "打开本地临时副本所在目录": "Open the local temporary folder",
    "继续监控": "Resume",
    "暂停监控": "Pause",
    "仅控制本地读取，不会启动或停止远程作业。": "Only controls monitoring. Remote jobs are unaffected.",
    "正在取消": "Cancelling",
    "超出资源上限": "Exceeds resource limits",
    "终止失败，仍在监控": "Termination failed, still monitoring",
    "未找到结构匹配的单点计算。": "No single-point calculation matched this structure.",
    "正在计算轨道 {n}…": "Computing orbital {n}…",
    "网格 {x}×{y}×{z}（{step} Å · {size}k 点）": "Grid {x}×{y}×{z} ({step} Å · {size}k points)",
    "重建网格（{quality}）…": "Rebuilding the grid ({quality})…",
    "轨道计算失败：{error}": "Orbital calculation failed: {error}",
    "未收敛，请检查结构": "Not converged. Check the structure.",
    "备用方法 {engine}": "Fallback method {engine}",
    "（迭代 {n} 次）": " ({n} iterations)",
    # Top bar
    "工具 ▾": "Tools ▾",
    "设置": "Settings",
    "帮助": "Help",
    "打开文件": "Open File",
    "新建分子": "New Molecule",
    "新建空白分子 (Ctrl+N)": "New Blank Molecule (Ctrl+N)",
    "拖入量子化学文件  ·  Ctrl+O 打开  ·  Ctrl+N 新建":
        "Drop quantum chemistry files · Ctrl+O Open · Ctrl+N New",
    "就绪": "Ready",
    "编辑模式": "Edit Mode",
    "已退出编辑模式": "Exited Edit Mode",
    # Tools and help menus
    "结果汇总…": "Results Summary…",
    "作业监控…": "Job Monitor…",
    "队列调度…": "Job Scheduler…",
    "进程管理…": "Process Manager…",
    "已向 {killed} 个运行中的 ORCA 进程发送终止信号":
        "Sent termination signal to {killed} running ORCA process(es)",
    "当前没有运行中的 ORCA 进程": "No running ORCA processes",
    "批处理…": "Batch Processor…",
    "生成 cube（orca_plot）…": "Generate Cube (orca_plot)…",
    "生成 molden（orca_2mkl）…": "Generate Molden (orca_2mkl)…",
    "orca_2mkl（GBW 转 Molden 轨道）…": "orca_2mkl (GBW to Molden)…",
    "orca_plot（GBW 生成 Cube 格点）…": "orca_plot (GBW to Cube)…",
    "orca_2aim（GBW 转 WFN/WFX）…": "orca_2aim (GBW to WFN/WFX)…",
    "orca_2json（GBW 转 JSON）…": "orca_2json (GBW to JSON)…",
    "orca_mapspc（光谱展宽导出）…": "orca_mapspc (Spectrum Broadening)…",
    "启动 ORCA 计算并监控…": "Launch & Monitor ORCA Job…",
    "任务队列与调度…": "Job Queue & Scheduler…",
    "使用说明与快捷键…": "User Guide & Shortcuts…",
    "检查 ORCA 环境…": "Check ORCA Environment…",
    "打开数据与缓存目录…": "Open Data & Cache Folder…",
    "关于 ORCA View": "About OrcaView",
    "关于 OrcaView": "About OrcaView",
    "使用说明与功能介绍": "User Guide & Features",
    # Sidebar and results
    "基本信息": "Molecule Info",
    "保存结构 (Ctrl+S)": "Save Structure (Ctrl+S)",
    "分子编辑 (E)": "Molecule Editor (E)",
    "进入分子编辑": "Open Molecule Editor",
    "退出分子编辑": "Exit Molecule Editor",
    "分子编辑": "Molecule Editor",
    "原子群": "Atom Groups",
    "隐藏分子编辑面板": "Hide molecule editor",
    "未更改结构。{error}": "Structure unchanged. {error}",
    "无法确定新增片段的连接位置。": "Cannot locate the attachment site for the new fragment.",
    "删除范围未覆盖等价原子。": "The selection does not cover all equivalent atoms.",
    "该位置的对称操作与片段成键或空键方向不相容，请降低约束。": "The site symmetry conflicts with the fragment bonds or open valences. Choose a lower point group.",
    "没有可用的点群参考结构，请先解除约束。": "No reference geometry is available. Release the constraint first.",
    "当前结构不满足约束，请先对称化或解除约束。": "The geometry does not satisfy the constraint. Symmetrize it or release the constraint first.",
    "新增片段坐标无效或存在重叠原子。": "Invalid coordinates or overlapping atoms in the new fragment.",
    "线性点群仅允许沿分子轴添加原子，请先降低或解除约束。": "Linear groups allow atoms only along the molecular axis. Lower or release the constraint first.",
    "片段与 {pg} 不相容或原子重叠，请改用裸原子或降低约束。": "The fragment is incompatible with {pg} or overlaps other atoms. Choose a bare atom or lower the constraint.",
    "编辑结果与当前点群不相容，请降低或解除约束。": "The edit is incompatible with this group. Lower or release the constraint.",
    "约束将导致原子重叠或破坏对称性，已取消编辑。": "Edit cancelled to prevent overlapping atoms or lost symmetry.",
    "点群 {pg}（无约束）": "{pg} (unconstrained)",
    "点群 {pg}（已约束）": "{pg} (constrained)",
    "点群 {pg} / 约束 {target}": "{pg} / constrained to {target}",
    "约束为": "Constrain to",
    "选择分子编辑期间要保持的点群或子群": "Choose the group or subgroup to maintain while editing",
    "开启或取消按所选点群约束分子编辑": "Toggle the selected symmetry constraint",
    "当前选择为 C1（无对称性约束）": "C1 selected (no constraint)",
    "近似高阶点群与对称化": "Higher symmetry and projection",
    "启用点群对称性": "Enable point group symmetry",
    "识别容差": "Matching tolerance",
    "目标点群": "Target group",
    "选择要立即投影对称化的目标点群（含近似高阶点群）": "Choose a target group, including approximate higher symmetry",
    "对称化": "Symmetrize",
    "始终实时追踪点群变化": "Track point group during edits",
    "对称化后重新识别成键": "Reassign bonds after symmetrizing",
    "正在识别点群…": "Identifying point group…",
    "点群识别失败": "Point group identification failed",
    "正在计算对称化坐标…": "Symmetrizing coordinates…",
    "对称化失败": "Symmetrization failed",
    "当前": "Current",
    "当前最高": "Highest",
    "子群": "Subgroup",
    "结构已更改，请重新识别。": "Structure changed. Repeat the analysis.",
    "当前容差内无法为目标点群建立一致的原子映射。": "No consistent atom mapping at this tolerance.",
    "无法识别目标点群。": "Unknown target point group.",
    "已约束为 {active}（几何识别 {pg}）": "Constrained to {active} (detected {pg})",
    "已约束为 {active}": "Constrained to {active}",
    "{n} 原子 · 容差 {tol:.2f} Å": "{n} atoms · tolerance {tol:.2f} Å",
    "请先对称化至 {pg}，再开启约束。": "Symmetrize to {pg} before constraining.",
    "RMSD {rmsd:.4f} Å  ·  最大 {shift:.4f} Å": "RMSD {rmsd:.4f} Å  ·  max {shift:.4f} Å",
    "匹配容差 {tol:.2f} Å，保留原子顺序与质心。": "Tolerance {tol:.2f} Å. Atom order and center of mass are preserved.",
    "当前结构不满足 {pg}，已解除约束。": "Constraint released. The structure no longer matches {pg}.",
    "{pg}（近似 · {tol:.2f} Å）": "{pg} (approx. {tol:.2f} Å)",
    "已对称化至 {pg} · 最大位移 {shift:.4f} Å": "Symmetrized to {pg} · max shift {shift:.4f} Å",
    "已约束点群": "Constrained group",
    "当前点群": "Current point group",
    "取消约束": "Release",
    "已取消点群约束": "Constraint released",
    "解除约束": "Release",
    "切换约束": "Change",
    "约束": "Constrain",
    "当前点群与分子编辑对称性约束状态": "Current point group and symmetry constraint",
    "点群与对称性": "Symmetry & Point Group",
    "创建输入文件": "Create Input File",
    "作业监控": "Job Monitor",
    "计算结果": "Results",
    "分子表面": "Surfaces",
    "优化与反应路径": "Optimization / Path",
    "振动频率": "Vibrations",
    "光谱": "Spectra",
    "原子电荷": "Atomic Charges",
    "键级分析": "Bond Orders",
    "分子轨道": "Molecular Orbitals",
    "热化学": "Thermochemistry",
    "分子动力学": "Molecular Dynamics",
    "电磁性质": "EM / EPR Properties",
    "计算详情": "Compute Details",
    "还原输入": "Reconstruct Input",
    # Inspector
    "概览": "Overview",
    "优化曲线": "Optimization",
    "振动": "Vibrations",
    "电荷": "Charges",
    "电磁/EPR": "EM / EPR",
    "热力学": "Thermo",
    "组合候选": "Composite",
    "热力学组合": "Composite Thermo",
    "MD 轨迹": "MD Trajectory",
    "输入文件还原": "Input File",
    "停靠回面板": "Dock to Panel",
    "弹出为独立窗口": "Pop Out Window",
    "松手转为独立窗口": "Release to pop out",
    "关闭检查器": "Close Inspector",
    # Export and shared actions
    "导出图片": "Export Image",
    "导出图像": "Export Image",
    "导出高清分子图像": "Export High-Res Molecule Image",
    "导出带轨道的高清图像": "Export High-Res Orbital Image",
    "图片格式：": "Image Format:",
    "输出分辨率：": "Resolution:",
    "固定尺寸：": "Dimensions:",
    "透明背景（仅 PNG / TIFF 生效）": "Transparent background (PNG / TIFF only)",
    "启用 2× 超采样抗锯齿与原子细节锐化（推荐）":
        "Enable 2× supersampling AA & sharpening (recommended)",
    "选择保存位置…": "Save As…",
    "取消": "Cancel",
    "关闭": "Close",
    "应用": "Apply",
    "确定": "OK",
    "恢复默认": "Reset Defaults",
    "恢复默认设置": "Reset All to Defaults",
    # Settings navigation and general
    "常规与语言": "General & Language",
    "三维显示": "3D Display",
    "ORCA 与计算": "ORCA & Computing",
    "交互与快捷键": "Interaction & Shortcuts",
    "导出与缓存": "Export & Cache",
    "语言与单位": "Language & Units",
    "界面语言": "Interface Language",
    "简体中文 (zh_CN)": "简体中文 (zh_CN)",
    "English (en_US)": "English (en_US)",
    "主界面、设置中心与主要结果分析面板支持英文；分子编辑器、作业监控与输入生成器暂仅提供中文":
        "The main window, settings, and primary analysis panels are available in English; the builder, job monitor, and input generator are currently Chinese only.",
    "能量显示单位": "Energy Unit",
    "Hartree (Eh)": "Hartree (Eh)",
    "电子伏特 (eV)": "Electronvolt (eV)",
    "千卡/摩尔 (kcal/mol)": "Kilocalories per Mole (kcal/mol)",
    "长度显示单位": "Length Unit",
    "埃 (Å)": "Ångström (Å)",
    "玻尔 (Bohr)": "Bohr (a₀)",
    "文档": "Documents",
    "关闭前提示未保存修改": "Warn of Unsaved Changes on Close",
    "自动检测已打开文件的外部修改": "Detect External Changes to Open Files",
    "启动时显示免责声明": "Show Disclaimer at Startup",
    "每次启动软件时显示项目免责声明窗口": "Show the project disclaimer window each time OrcaView starts",
    "开启后，当前文档对应的磁盘文件被外部程序（如正在运行的 ORCA）修改后，将弹窗询问是否重新载入":
        "When enabled, OrcaView asks whether to reload the active document after its file is modified by "
        "another program (for example, a running ORCA job)",
    # 3D display
    "不显示表面": "No surface",
    "退出编辑模式后可设置分子表面。": "Exit edit mode to configure molecular surfaces.",
    "显示设置": "Display Settings",
    "背景颜色": "Background",
    "原子配色": "Atom colors",
    "原子大小": "Atom size",
    "键粗细": "Bond radius",
    "键颜色": "Bond color",
    "跟随原子配色": "Match atom colors",
    "显示氢键 / 非共价接触": "Show hydrogen bonds and noncovalent contacts",
    "左下角 XYZ 坐标轴": "Show XYZ axes in the lower left",
    "论文渲染": "Publication rendering",
    "加强轮廓线、深度雾化及相邻原子间环境光遮蔽": "Enhance outlines, depth fog and ambient occlusion between atoms.",
    "VDW / SAS / SES / 静电势 (ESP)。选择静电势会同步在源目录生成标准 *_esp.cube 文件；振动播放期间自动隐藏。": "VDW, SAS, SES or electrostatic potential (ESP). ESP also saves an *_esp.cube file beside the source. Surfaces are hidden during vibrations.",
    "表面颜色": "Surface color",
    "静电势色带": "ESP colors",
    "负 (红)  ·  0 (白)  ·  正 (蓝) · 同步生成 _esp.cube": "− Red  ·  0 White  ·  + Blue  ·  Save _esp.cube",
    "表面透明度": "Transparency",
    "表面精细度": "Surface detail",
    "三维网格细分程度：精度越高越平滑，大体系建议使用「流畅」或「标准」": "Finer meshes look smoother. For large systems, choose Smooth or Standard.",
    "明亮（默认）": "Bright (default)",
    "高对比": "High contrast",
    "经典 CPK": "Classic CPK",
    "单色": "Single color",
    "单色配色": "Choose a single color",
    "非共价接触虚线仅在查看模式下显示，退出编辑模式后可切换": "Exit editing mode to show dashed noncovalent contacts.",
    "分子表面颜色": "Molecular surface color",
    "渲染精度": "Render quality",
    "饱满柔和的陶瓷高光球体与浅灰圆柱化学键，日常浏览与汇报均衡。": "Soft ceramic highlights with light gray bonds for everyday viewing.",
    "深石墨碳与纯白氢柔光立体球体，搭配标准粗细的浅灰圆柱化学键。": "Graphite carbon and white hydrogen atoms with soft highlights and light gray bonds.",
    "亮灰碳、雪白氢配色与硬质高光塑料质感球棍。": "Light gray carbon, white hydrogen and glossy highlights.",
    "传统 CPK 配色与标准双色半键球棍比例。": "Traditional CPK colors with two-tone bonds.",
    "紧凑型球径与利落双色键，减少对轨道等值面与表面的遮挡。": "Compact atoms and slim two-tone bonds reveal more of the orbital or molecular surface.",
    "通透镜面高光与双色跟随原子渐变化学键，适合期刊配图。": "Smooth specular highlights and gradient bonds for publication figures.",
    "低刺激学术莫兰迪色板、哑光柔射照明与轻柔环境遮蔽。": "Muted colors, matte reflections and soft ambient occlusion.",
    "精炼球径、高对比主色与利落深色外轮廓线。": "Compact atoms, high contrast and dark outlines.",
    "针对过渡金属配合物与团簇优化：锐利金属镜面与纤细配体骨架。": "Metallic highlights and slim coordination bonds for transition metal complexes and clusters.",
    "青色碳原子球棍与高光瓷釉材质。": "Cyan carbon atoms with a glossy ceramic finish.",
    "中性灰碳紧凑球棍，适合搭配高对比青黄轨道。": "Compact gray carbon atoms complement cyan and yellow orbitals.",
    "暖沙棕碳骨架搭配清晰深色轮廓与锐利高光。": "Warm sand-colored carbon atoms, dark outlines and crisp highlights.",
    "等径光洁棒状模式，适合大分子、超分子与孔道骨架展示。": "Uniform sticks for large molecules, supramolecular structures and channels.",
    "饱满范德华球填充模式，直观呈现立体位阻与分子堆积。": "Van der Waals spheres reveal steric effects and molecular packing.",
    "中性银灰单色骨架，适合与高饱和轨道等值面或 ESP 表面搭配。": "Neutral silver tones complement bright orbital and ESP surfaces.",
    "高环境光平涂科研插画风与清晰黑色外轮廓。": "Flat colors with strong ambient light and crisp black outlines.",
    "低反光哑光球体搭配锐利深色轮廓边，边界层次清晰。": "Matte spheres with dark, high-contrast edges.",
    "极细深石墨碳骨架，适合搭配冷色调半透明轨道。": "Thin graphite sticks for cool, translucent orbital surfaces.",
    "分子外观": "Molecular Appearance",
    "骨架样式": "Skeleton Style",
    "默认分子外观预设": "Default Skeleton Style",
    "默认骨架样式": "Default Skeleton Style",
    "显示设置…": "Display Settings…",
    "系统设置…": "Preferences…",
    "陶瓷球棍（默认）": "Ceramic ball & stick",
    "默认陶瓷球棍": "Ceramic ball & stick",
    "石墨球棍": "Graphite Satin",
    "高光球棍": "Glossy Ball-and-Stick",
    "经典球棍": "Classic CPK",
    "纤细球棍": "Slim Ball-and-Stick",
    "柔光渐变": "Soft Gradient Gloss",
    "莫兰迪哑光": "Morandi Matte",
    "高对比描边": "High-Contrast Outline",
    "金属配位": "Metallic Coordination",
    "青碳球棍": "Cyan-Carbon Glossy",
    "灰碳球棍": "Gray-Carbon Glossy",
    "暖沙球棍": "Warm Sand Outline",
    "等径棒状": "Licorice Stick",
    "空间填充": "Space-Filling (VDW)",
    "单色银灰": "Monochrome Silver",
    "扁平插画": "Flat Illustration",
    "深描边哑光": "Matte Ink Outline",
    "深灰细棍": "Dark Graphite Stick",
    "网格精细度": "Mesh Quality",
    "流畅 (balanced)": "Smooth (Balanced)",
    "标准 (high)": "Standard (High)",
    "高清 (ultra)": "HD (Ultra)",
    "极致 (extreme)": "Extreme",
    "流畅 (smooth)": "Smooth",
    "均衡 (balanced)": "Balanced",
    "高 (high)": "High",
    "极细 (ultra)": "Ultra",
    "画布背景色": "Canvas Background",
    "选择画布背景色": "Choose Canvas Background",
    "白色": "White",
    "深色": "Dark",
    "显示左下角 XYZ 坐标轴": "Show XYZ Axes in the Lower Left",
    "默认显示氢键与非共价接触": "Show Hydrogen Bonds and Noncovalent Contacts by Default",
    "轨道显示": "Orbital Display",
    "默认轨道样式": "Default Orbital Preset",
    "经典红蓝": "Classic Red / Blue",
    "青绿清漆": "Cyan / Green Gloss",
    "青黄高光": "Cyan / Yellow Highlight",
    "靛灰丝绒": "Indigo / Gray Velvet",
    "默认轨道网格精度": "Orbital Grid Spacing",
    "低 (0.16 Å)": "Low (0.16 Å)",
    "中 (0.08 Å · 默认)": "Medium (0.08 Å · Default)",
    "高 (0.05 Å)": "High (0.05 Å)",
    "极细 (0.035 Å)": "Ultra (0.035 Å)",
    # ORCA
    "ORCA 安装目录": "ORCA Installation Folder",
    "浏览…": "Browse…",
    "自动探测": "Auto-Detect",
    "打开目录": "Open Folder",
    "选择 ORCA 安装目录": "Select ORCA Installation Folder",
    "未找到 ORCA 安装目录。": "No ORCA installation folder was found.",
    "已找到": "Found",
    "未找到": "Missing",
    "计算默认值": "Calculation Defaults",
    "计算后自动生成 Molden": "Auto-generate Molden",
    "不自动生成": "Do Not Generate",
    "生成 .molden（推荐）": "Generate .molden (Recommended)",
    "生成 .molden.input": "Generate .molden.input",
    "生成 .molden.input（推荐）": "Generate .molden.input (Recommended)",
    "生成 .molden": "Generate .molden",
    "默认 CPU 核数": "Default CPU Core Count",
    "默认单核内存 (MB)": "Memory per core (MB)",
    # Interaction
    "鼠标设置": "Mouse Settings",
    "反转滚轮缩放方向": "Invert Scroll Wheel Zoom",
    "滚轮缩放灵敏度": "Wheel zoom sensitivity",
    "鼠标与快捷键速查表": "Mouse and Keyboard Shortcuts",
    "左键拖动": "Left Drag",
    "绕分子重心自由旋转": "Rotate freely about the molecular center of mass",
    "Shift + 左键 / 中键拖动": "Shift + Left Drag / Middle Drag",
    "平移视图": "Pan the view",
    "滚轮": "Scroll Wheel",
    "以鼠标位置为中心缩放": "Zoom about the pointer position",
    "Ctrl + 左键单击 / 拖动": "Ctrl + Left Click / Drag",
    "仅选择原子（单击多选 / 拖动框选，无缩放）":
        "Select atoms only (click for multi-selection or drag a selection box, without zooming)",
    "Alt + Shift + 左键拖动（分子编辑）": "Alt + Shift + Left Drag (Molecule Editor)",
    "正对原子时单独移动该原子；空白处无效果":
        "Move only the atom under the pointer. Dragging over empty space has no effect.",
    "Ctrl + Alt + 左键拖动（分子编辑）": "Ctrl + Alt + Left Drag (Molecule Editor)",
    "位于孤立分子片段区域时单独旋转该分子": "Rotate only the isolated molecular fragment under the pointer",
    "打开 / 新建 / 保存": "Open / New / Save",
    "隐藏选中原子 / 显示全部": "Hide Selected Atoms / Show All",
    # Export and cache settings
    "图像导出": "Image Export",
    "默认导出格式": "Default Export Format",
    "默认输出分辨率": "Default Export Resolution",
    "2400 × 1800 (4:3 出版标准)": "2400 × 1800 (4:3 Publication)",
    "默认启用透明背景": "Use a Transparent Background by Default",
    "默认启用 2× 超采样抗锯齿": "Enable 2× Supersampling Antialiasing by Default",
    "默认导出目录": "Default Export Folder",
    "默认与当前文件同目录": "Same Folder as the Current File",
    "选择默认导出目录": "Select Default Export Folder",
    "清除": "Clear",
    "缓存": "Cache",
    "缓存上限 (MB)": "Cache Limit (MB)",
    "缓存用量": "Cache Usage",
    "{size} · {count} 个文件": "{size} · {count} file(s)",
    "清理轨道缓存": "Clear Orbital Cache",
    "清理全部缓存": "Clear All Cache",
    "打开缓存目录": "Open Cache Folder",
    "是否清理磁盘上的轨道网格与等值面缓存？":
        "Clear the orbital grids and isosurfaces cached on disk?",
    "是否清理磁盘上的全部计算缓存？": "Clear all calculation data cached on disk?",
    "无法打开目录：{path}": "Could not open the folder: {path}",
    "是否将本对话框中的设置恢复为默认值？选择「应用」或「确定」后保存。":
        "Reset the settings in this dialog to their defaults? Select Apply or OK to save.",
    "表格数值按化学意义着色": "Color Table Values by Chemical Significance",
    "新增原子时自动按 VSEPR 调整配位构型": "Auto-Relax Coordination Geometry by VSEPR When Adding Atoms",
    "向已有中心原子添加新化学键时，自动将非成环取代基微调为合理的 VSEPR 配位几何；关闭后保持原构型原子位置不变":
        "Automatically relax acyclic substituents toward VSEPR coordination geometry when bonding a new atom to an existing center; disable to keep existing atom positions unchanged.",
    "流畅": "Balanced",
    "标准": "Standard",
    "高清": "High",
    "极致": "Extreme",
    "任务队列与调度…": "Task Queue & Scheduler…",
    "生成格点文件…": "Generate Grid File…",
    "生成轨道文件…": "Generate Orbital File…",
    "分子表面设置": "Molecular Surface Settings",
    "分子轨道": "Molecular Orbitals",
    "优化曲线": "Optimization Curve",
    "频率分析": "Frequency Analysis",
    "过渡态优化": "Transition-State Optimization",
    "内禀反应路径": "Intrinsic Reaction Coordinate",
    "红外光谱": "Infrared Spectrum",
    "拉曼光谱": "Raman Spectrum",
    "紫外可见光谱": "UV-Vis Spectrum",
    "核磁共振": "NMR Spectrum",
    "分子动力学轨迹": "Molecular Dynamics Trajectory",
    "电磁与磁共振性质": "Electromagnetic & Magnetic Resonance Properties",
    "实时同步": "Live Sync",
    "点击开启持续实时同步：计算产生新数据时自动更新到主窗口":
        "Toggle continuous live sync: automatically update the main window as new calculation steps arrive.",
    "实时同步已开启：新步骤产生时自动更新主窗口（点击关闭）":
        "Live sync is active: new calculation steps automatically update the main window (click to disable).",
    "已关闭实时同步": "Live sync disabled",
    "实时同步中：主窗口已关联并持续跟踪 {name}":
        "Live sync active: main window is tracking {name}",
    "对 IR/Raman/UV-Vis 强度、原子电荷、键级与化学位移等列表数值按化学惯例着色（如弱峰蓝→强峰红、负电荷红/正电荷蓝）":
        "Apply chemistry-aware pastel shading to numeric table cells (e.g., IR/Raman/UV intensity blue→red, charges red=positive/blue=negative, bond orders, NMR shifts).",
    # Startup boot preferences dialog
    "启动显示偏好 — OrcaView": "Startup Preferences — OrcaView",
    "请选择打开 ORCA 计算结果文件时，是否自动展开右侧结果面板（优化曲线、振动、轨道、电荷等）：":
        "Choose whether to automatically expand the right-hand results panel when opening ORCA output files (optimization, vibrations, orbitals, charges, etc.):",
    "打开文件时自动显示结果面板（优化曲线、频率、电荷等）（默认）":
        "Automatically show the results panel when opening files (Recommended)",
    "仅显示三维分子结构，需要查看结果时再手动展开":
        "Show 3D molecular structure only; expand results manually when needed",
    "请选择界面显示语言：": "Choose interface display language:",
    "简体中文（默认）": "Simplified Chinese (Default)",
    "简体中文": "Simplified Chinese",
    "English": "English",
    "前往设置…": "Open Settings…",
    "三维万向节尺寸": "3D Triad Gizmo Size",
    "调节分子编辑模式下三维万向节的屏幕显示大小（默认 100%）":
        "Adjust the screen size of the 3D transform Triad gizmo in the molecule editor (default 100%).",
    "拖入量子化学文件  ·  Ctrl+O 打开  ·  Ctrl+N 新建  ·  Ctrl+V 粘贴结构":
        "Drop quantum chemistry files · Ctrl+O Open · Ctrl+N New · Ctrl+V Paste Structure",
    "剪贴板中未检测到可识别的化学结构": "No recognizable chemical structure detected in clipboard",
    "粘贴结构 {n}": "Pasted {n}",
    "正在解析并生成三维分子构象…": "Parsing and generating 3D conformation…",
    "正在生成三维分子构象…": "Generating 3D conformation…",
    "剪贴板结构未包含有效原子": "Clipboard structure contains no valid atoms",
    "无法解析 ChemDraw CDX 数据。": "Could not read the ChemDraw CDX data.",
    "无法解析 ChemDraw CDXML 数据。": "Could not read the ChemDraw CDXML data.",
    "无法解析 MDL Molfile 数据。": "Could not read the MDL Molfile data.",
    "无法解析 MDLCT 剪贴板数据。": "Could not read the MDLCT clipboard data.",
    "包含未定义的通用基团（R、X 等）。": "The structure contains an undefined group such as R or X.",
    "缩写节点缺少可展开的分子片段。": "An abbreviated group has no fragment to expand.",
    "包含无法转换为具体元素的查询原子。": "A query atom cannot be resolved to a specific element.",
    "无法解码二维结构文本。": "Could not decode the 2D structure text.",
    "无法识别二维化学结构格式。": "Unrecognized 2D structure format.",
    "无法根据楔形键生成一致的立体构型。": "The wedge bonds give conflicting stereochemistry.",
    "二维分子图包含无效的原子或化学键。": "The 2D structure contains an invalid atom or bond.",
    "正在构建分子三维网格…": "Building 3D molecular mesh…",
    "准备显示…": "Preparing view…",
    "粘贴结构失败：{err}": "Failed to paste structure: {err}",
    "已从剪贴板导入": "Imported from clipboard",
    # Updater & Settings Update tab
    "检查更新": "Check for Updates",
    "版本与更新": "Version & Updates",
    "便携免安装版": "Portable Edition",
    "安装程序版": "Installer Edition",
    "源码运行": "Running from Source",
    "点击「检查更新」获取 GitHub 上的最新版本与安装包。":
        "Click \"Check for Updates\" to fetch the latest release and packages from GitHub.",
    "更新安装包": "Update Package",
    "一键下载并更新": "Download & Update",
    "取消下载": "Cancel Download",
    "前往 Releases 页面": "Open Releases Page",
    "更新偏好": "Update Preferences",
    "检查更新时包含内测版（Pre-release）": "Include pre-release builds when checking for updates",
    "下载安装包时将自动校验文件大小与 SHA-256 哈希，仅从 GitHub 官方发布源获取。":
        "Downloads are fetched only from official GitHub releases and verified by size and SHA-256 checksum.",
    "正在检查…": "Checking…",
    "正在下载…": "Downloading…",
    "正在连接 GitHub 检查最新版本…": "Connecting to GitHub to check for the latest release…",
    "暂未查询到可用的发布版本。": "No published releases found.",
    "发现新版本 {latest}（当前 v{current}）": "Update available: {latest} (current: v{current})",
    "当前已是最新版本（v{current}）": "You are up to date (v{current})",
    "内测版": "Pre-release",
    "暂无更新说明。": "No release notes provided.",
    "检查更新失败：{err}": "Failed to check for updates: {err}",
    "正在连接下载服务器…": "Connecting to download server…",
    "正在取消下载…": "Cancelling download…",
    "软件更新": "Software Update",
    "更新包已下载并校验完成（{name}），是否立即打开所在文件夹？":
        "Update package downloaded and verified ({name}). Open the containing folder now?",
    "更新包已下载并校验完成（{name}）。\n\n是否立即关闭当前软件并启动更新？":
        "Update package downloaded and verified ({name}).\n\nClose OrcaView and start the updater now?",
    "更新包已保存至：{path}": "Update package saved to: {path}",
    "下载更新失败：{err}": "Failed to download update: {err}",
    "正在解压并等待更新程序就绪…": "Extracting files and waiting for the updater…",
    "正在准备更新…": "Preparing update…",
    "取消更新": "Cancel update",
    "无法启动更新：{err}": "Could not start the update. {err}",
    "便携版更新失败。请查看日志：": "Portable update failed. See the log at",
    "更新程序未就绪，请查看日志：{path}": "The updater did not start. See the log at {path}",
    "当前目录不可写，请将便携包解压到可写目录：{path}":
        "The application folder is read-only. Extract the portable ZIP to a writable folder. {path}",
    "无效的更新下载地址": "Invalid update download URL",
    "更新地址必须使用 HTTPS 协议：{url}": "Update URL must use HTTPS: {url}",
    "拒绝访问非 GitHub 官方域名：{host}": "Refused to access non-GitHub host: {host}",
    "已取消下载": "Download cancelled",
    "网络初始化失败（错误码 {code}）": "Network initialization failed (code {code})",
    "无法连接 GitHub 服务器（错误码 {code}）": "Unable to connect to GitHub (code {code})",
    "创建请求失败（错误码 {code}）": "Failed to create HTTP request (code {code})",
    "连接 GitHub 失败（错误码 {code}）": "Failed to connect to GitHub (code {code})",
    "接收服务器响应失败（错误码 {code}）": "Failed to receive response from server (code {code})",
    "读取响应状态失败（错误码 {code}）": "Failed to read HTTP status (code {code})",
    "下载数据中断（错误码 {code}）": "Download stream interrupted (code {code})",
    "网络请求失败：{err}": "Network request failed: {err}",
    "服务器返回格式异常": "Unexpected server response format",
    "GitHub API 请求频率受限，请稍后再试或前往 Releases 页面查看":
        "GitHub API rate limit exceeded. Please try again later or open the Releases page.",
    "未找到发布仓库或 Release 信息": "Release repository or release entry not found",
    "检查更新失败（HTTP {status}）": "Update check failed (HTTP {status})",
    "解析更新信息失败：{err}": "Failed to parse update metadata: {err}",
    "非法的安装包文件名：{name}": "Invalid update filename: {name}",
    "下载安装包失败（HTTP {status}）": "Failed to download package (HTTP {status})",
    "安装包大小校验失败（期望 {expected} 字节，实际 {actual} 字节）":
        "Package size mismatch (expected {expected} bytes, got {actual} bytes)",
    "安装包 SHA-256 校验失败，文件可能已损坏，请重试下载":
        "Package SHA-256 verification failed. The file may be corrupted; please retry.",
    "下载的安装包格式无效（非有效的 Windows 可执行文件）":
        "Downloaded installer is invalid (not a valid Windows executable).",
    "下载的压缩包已损坏，无法通过 ZIP 完整性检查":
        "Downloaded archive failed ZIP integrity verification.",
    "便携更新包缺少 ORCA-View.exe 或 _internal 目录":
        "Portable update package is missing ORCA-View.exe or _internal directory.",
    "更新压缩包包含不安全的路径条目：{name}": "Archive contains unsafe path entry: {name}",
    "更新压缩包包含越界路径：{name}": "Archive contains out-of-bounds path: {name}",
    "未找到已下载的更新文件：{path}": "Downloaded update file not found: {path}",
}

# 分析模块词条（按模块分批接入，见 core/i18n_modules.py）
try:
    from core.i18n_modules import EN_MODULES as _EN_MODULES
except ImportError:  # pragma: no cover
    _EN_MODULES = {}
_EN_CATALOG.update({k: v for k, v in _EN_MODULES.items() if k not in _EN_CATALOG})

# ------------------------------------------------------------------ 已打开界面的即时重译
_REVERSE: dict[str, str] | None = None


def _source_text(text: str) -> str | None:
    """由当前显示文本反查中文原文（中文直接返回；英文经目录反查）。"""
    global _REVERSE
    if not text:
        return None
    if text in _EN_CATALOG:
        return text
    if _REVERSE is None:
        _REVERSE = {}
        for zh, en in _EN_CATALOG.items():
            _REVERSE.setdefault(en, zh)
    return _REVERSE.get(text)


def option_text(label: str) -> str:
    """Resolve a static choice that may have been imported in another language."""
    return tr(_source_text(label) or label)


def retranslate_tree(root) -> None:
    """按当前语言重设 root 及其全部子控件的静态文本（标签、按钮、复选框、分组框、页签、
    表头、下拉项、提示与窗口标题）。带格式化参数的动态文本由各控件自行刷新。"""
    from PySide6.QtCore import QSignalBlocker
    from PySide6.QtWidgets import (QAbstractButton, QAbstractSpinBox, QComboBox, QGroupBox,
                                   QLabel, QLineEdit, QPlainTextEdit, QTabBar, QTableWidget,
                                   QTabWidget, QTextEdit, QWidget)

    lang = get_language()

    def _apply(get, set_, field=None):
        value = get()
        if not value:
            return
        # Multiple source strings can share one English translation. Keep
        # the original with the property and only reuse it while it matches.
        key = field or get.__name__
        originals = getattr(w, "_ov_i18n_sources", {})
        if lang == "en_US":
            if value not in _EN_CATALOG:
                return
            translated = _EN_CATALOG[value]
            if _source_text(translated) != value:
                originals[key] = (value, translated)
                w._ov_i18n_sources = originals
            else:
                originals.pop(key, None)
        else:
            source, previous = originals.pop(key, (None, None))
            translated = source if value == previous else _source_text(value)
        if translated is not None and translated != value:
            set_(translated)

    widgets = [root] + list(root.findChildren(QWidget))
    for w in widgets:
        try:
            if isinstance(w, (QLabel, QAbstractButton)):
                if not w.property("literalText"):
                    _apply(w.text, w.setText)
            elif isinstance(w, QGroupBox):
                _apply(w.title, w.setTitle)
            if isinstance(w, (QTabWidget, QTabBar)):
                for i in range(w.count()):
                    _apply(lambda i=i: w.tabText(i), lambda t, i=i: w.setTabText(i, t), ("tab", i))
            if isinstance(w, (QLineEdit, QPlainTextEdit, QTextEdit)):
                _apply(w.placeholderText, w.setPlaceholderText)
            if isinstance(w, QAbstractSpinBox):
                _apply(w.specialValueText, w.setSpecialValueText)
                if hasattr(w, "suffix"):
                    _apply(w.suffix, w.setSuffix)
            if isinstance(w, QComboBox) and not w.isEditable():
                # Changing visible choices must not run handlers for input generation.
                with QSignalBlocker(w):
                    for i in range(w.count()):
                        _apply(lambda i=i: w.itemText(i), lambda t, i=i: w.setItemText(i, t), ("item", i))
            if isinstance(w, QTableWidget):
                for c in range(w.columnCount()):
                    it = w.horizontalHeaderItem(c)
                    if it is not None:
                        _apply(it.text, it.setText, ("header", c))
            _apply(w.toolTip, w.setToolTip)
            _apply(w.accessibleName, w.setAccessibleName)
            if w.isWindow():
                _apply(w.windowTitle, w.setWindowTitle)
        except RuntimeError:   # 控件已被销毁
            continue


def attach_retranslator(widget, *, static=True) -> None:
    """语言切换时自动重译 widget 子树；控件销毁后自动注销（弱引用，不延长控件生命周期）。"""
    import weakref
    ref = weakref.ref(widget)

    def _cb():
        w = ref()
        if w is None:
            unregister_listener(_cb)
            return
        if static:
            retranslate_tree(w)
        hook = getattr(w, "on_language_changed", None)
        if callable(hook):
            hook()

    register_listener(_cb)
    try:
        widget.destroyed.connect(lambda *_: unregister_listener(_cb))
    except (AttributeError, RuntimeError):
        pass
