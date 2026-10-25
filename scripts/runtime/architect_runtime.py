#!/usr/bin/env python3
"""Qz Architect 实机运行工具。持久交付脚本，不自删；只使用 Python 标准库。"""
from __future__ import annotations

import argparse
import ctypes
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import stat
import struct
import sys
import tempfile
import time
import uuid
import zipfile
from datetime import datetime, timezone

REPO = Path(__file__).resolve().parents[2]
DEFAULT_TARGET = REPO / ".superpowers" / "runtime-target.json"
COMMAND_LIMIT = 16 * 1024
RESPONSE_LIMIT = 4 * 1024 * 1024
JOURNAL_LIMIT = 8 * 1024 * 1024
COLLECTION_LIMIT = 64 * 1024 * 1024
ARCHITECT_CLASS = "club/heiqi/qz_architect/QzArchitect.class"
ID_PATTERN = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}\Z")
SENSITIVE_KEY = re.compile(r"(?i)^(access_?token|client_?token|refresh_?token|password|authorization|credentials|sessionid)$")
TOKEN_ARGUMENT = re.compile(r'(?i)(--(?:accessToken|clientToken|refreshToken|password|session)(?:=|\s+))("[^"]*"|\S+)')
TOKEN_VALUE = re.compile(r'(?i)((?:access[_-]?token|client[_-]?token|refresh[_-]?token|password|authorization)\s*[=:]\s*)("[^"]*"|\S+)')


class RuntimeToolError(Exception):
    def __init__(self, status: str, reason: str, **details):
        super().__init__(reason)
        self.result = {"status": status, "reason": reason, **details}


def emit(value):
    print(json.dumps(value, ensure_ascii=False, indent=2))


def epoch_ms():
    return time.time_ns() // 1_000_000


def stamp():
    return datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")


def native_path(path: Path):
    """Windows 目标统一使用原生长路径；备份子路径可能超过 MAX_PATH。"""
    absolute = Path(os.path.abspath(path))
    value = str(absolute)
    if os.name != "nt" or value.startswith("\\\\?\\"):
        return absolute
    if value.startswith("\\\\"):
        return Path("\\\\?\\UNC\\" + value[2:])
    return Path("\\\\?\\" + value)


def is_link(path: Path):
    try:
        info = path.lstat()
    except FileNotFoundError:
        return False
    return stat.S_ISLNK(info.st_mode) or bool(getattr(info, "st_file_attributes", 0) & getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0))


def no_links(path: Path, anchor: Path):
    """拒绝受限树内任意 symlink/junction；只接受已经确认的绝对父路径。"""
    path = native_path(path)
    anchor = native_path(anchor)
    try:
        relative = path.relative_to(anchor)
    except ValueError as exc:
        raise RuntimeToolError("path_rejected", "路径越过受限目录", path=str(path)) from exc
    current = anchor
    for part in (None, *relative.parts):
        if part is not None:
            current = current / part
        if is_link(current):
            raise RuntimeToolError("path_rejected", "受限目录不接受符号链接或 junction", path=str(current))
    return path


def mkdir_safe(path: Path, anchor: Path):
    no_links(path, anchor)
    path.mkdir(parents=True, exist_ok=True)
    no_links(path, anchor)
    if not path.is_dir():
        raise RuntimeToolError("path_rejected", "预期目录实际不是目录", path=str(path))


def read_bytes(path: Path, limit: int):
    path = native_path(path)
    if is_link(path) or not path.is_file():
        raise RuntimeToolError("path_rejected", "只读取普通文件", path=str(path))
    with path.open("rb") as stream:
        body = stream.read(limit + 1)
    if len(body) > limit:
        raise RuntimeToolError("size_limit", "文件超过读取上限", path=str(path), limitBytes=limit)
    return body


def read_json(path: Path, limit=RESPONSE_LIMIT):
    try:
        return json.loads(read_bytes(path, limit).decode("utf-8"))
    except (UnicodeError, json.JSONDecodeError) as exc:
        raise RuntimeToolError("invalid_json", "文件不是完整 UTF-8 JSON", path=str(path)) from exc


def atomic_bytes(path: Path, body: bytes, anchor: Path):
    mkdir_safe(path.parent, anchor)
    no_links(path, anchor)
    descriptor, name = tempfile.mkstemp(prefix="." + path.name + ".", suffix=".tmp", dir=path.parent)
    temporary = Path(name)
    try:
        with os.fdopen(descriptor, "wb") as output:
            output.write(body)
            output.flush()
            os.fsync(output.fileno())
        no_links(path, anchor)
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def json_bytes(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")


def sha256(path: Path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def redact_text(value: str):
    value = TOKEN_ARGUMENT.sub(lambda match: match.group(1) + "[REDACTED]", value)
    return TOKEN_VALUE.sub(lambda match: match.group(1) + "[REDACTED]", value)


def redact(value):
    if isinstance(value, dict):
        return {key: "[REDACTED]" if SENSITIVE_KEY.fullmatch(key) else redact(item) for key, item in value.items()}
    if isinstance(value, list):
        return [redact(item) for item in value]
    return redact_text(value) if isinstance(value, str) else value


class Target:
    def __init__(self, args):
        config = {}
        config_path = Path(args.target_file).expanduser().resolve()
        if not args.instance and config_path.is_file():
            config = read_json(config_path, 64 * 1024)
            if not isinstance(config, dict):
                raise RuntimeToolError("target_rejected", "目标配置顶层必须是 JSON object")
        selected = args.instance or config.get("instance")
        if not isinstance(selected, str) or not selected:
            raise RuntimeToolError("target_missing", "需要 --instance，或在忽略的 runtime-target.json 中写入 instance")
        raw = Path(selected).expanduser()
        if not raw.is_absolute():
            raise RuntimeToolError("target_rejected", "instance 必须是明确的绝对路径")
        raw = native_path(raw)
        if not raw.is_dir() or is_link(raw):
            raise RuntimeToolError("target_rejected", "instance 必须是已存在且非链接的目录", instance=str(raw))
        self.instance = raw.resolve(strict=True)
        candidates = [child for child in (self.instance / ".minecraft", self.instance / "minecraft") if child.is_dir()]
        if (self.instance / "mods").is_dir():
            candidates.append(self.instance)
        if len(candidates) != 1:
            raise RuntimeToolError("target_ambiguous", "不能唯一确定游戏根；传 Prism 实例根或含 mods 的游戏根", instance=str(self.instance))
        self.game = no_links(candidates[0], self.instance).resolve(strict=True)
        self.root = self.game / "qz_architect" / "runtime"
        self.inbox = self.root / "inbox"
        self.outbox = self.root / "responses"
        no_links(self.root, self.game)

    def state(self):
        state_file = self.root / "state.json"
        no_links(state_file, self.game)
        return read_json(state_file, 64 * 1024) if state_file.is_file() else None

    def active_hint(self):
        no_links(self.root / "disable", self.game)
        no_links(self.root / "enable", self.game)
        if (self.root / "disable").exists():
            return False, "本机 disable 标记存在"
        state = self.state()
        if state and state.get("state") == "ready" and pid_alive(state.get("pid")):
            return True, "存在仍存活的探针进程；实时事实以响应为准"
        if (self.root / "enable").is_file():
            return True, "enable 标记已准备；正在运行的 disabled 实例需要重启才能启用"
        return False, "没有 enable 标记，也没有可识别的存活 ready 探针；JVM 开关启动后将发布 state"


def pid_alive(pid):
    try:
        pid = int(pid)
    except (ValueError, TypeError):
        return False
    if pid <= 0:
        return False
    if os.name == "nt":
        from ctypes import wintypes
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        kernel.OpenProcess.restype = wintypes.HANDLE
        kernel.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
        kernel.GetExitCodeProcess.restype = wintypes.BOOL
        kernel.CloseHandle.argtypes = [wintypes.HANDLE]
        handle = kernel.OpenProcess(0x1000, False, pid)
        if not handle:
            return ctypes.get_last_error() == 5
        try:
            code = wintypes.DWORD()
            return bool(kernel.GetExitCodeProcess(handle, ctypes.byref(code)) and code.value == 259)
        finally:
            kernel.CloseHandle(handle)
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True


def windows_java_processes():
    """仅在内存中解析 java 命令以识别 gameDir；返回摘要，绝不打印完整命令或环境。"""
    from ctypes import wintypes
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    ntdll = ctypes.WinDLL("ntdll")

    class Entry(ctypes.Structure):
        _fields_ = [("dwSize", wintypes.DWORD), ("cntUsage", wintypes.DWORD), ("pid", wintypes.DWORD),
                    ("heap", ctypes.c_size_t), ("module", wintypes.DWORD), ("threads", wintypes.DWORD),
                    ("parent", wintypes.DWORD), ("priority", wintypes.LONG), ("flags", wintypes.DWORD),
                    ("exe", wintypes.WCHAR * 260)]

    class UnicodeString(ctypes.Structure):
        _fields_ = [("length", wintypes.USHORT), ("maximum", wintypes.USHORT), ("buffer", ctypes.c_void_p)]

    kernel.CreateToolhelp32Snapshot.argtypes = [wintypes.DWORD, wintypes.DWORD]
    kernel.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
    kernel.Process32FirstW.argtypes = [wintypes.HANDLE, ctypes.POINTER(Entry)]
    kernel.Process32FirstW.restype = wintypes.BOOL
    kernel.Process32NextW.argtypes = [wintypes.HANDLE, ctypes.POINTER(Entry)]
    kernel.Process32NextW.restype = wintypes.BOOL
    kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel.OpenProcess.restype = wintypes.HANDLE
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    ntdll.NtQueryInformationProcess.argtypes = [wintypes.HANDLE, wintypes.ULONG, ctypes.c_void_p,
                                              wintypes.ULONG, ctypes.POINTER(wintypes.ULONG)]
    ntdll.NtQueryInformationProcess.restype = wintypes.LONG
    snapshot = kernel.CreateToolhelp32Snapshot(2, 0)
    if snapshot == ctypes.c_void_p(-1).value:
        raise RuntimeToolError("process_check_failed", "无法枚举进程；部署被拒绝")
    result = []
    try:
        entry = Entry()
        entry.dwSize = ctypes.sizeof(entry)
        more = kernel.Process32FirstW(snapshot, ctypes.byref(entry))
        while more:
            executable = entry.exe
            if executable.lower() in {"java.exe", "javaw.exe", "minecraft.exe"}:
                command = None
                handle = kernel.OpenProcess(0x1000, False, entry.pid)
                if handle:
                    try:
                        needed = wintypes.ULONG()
                        ntdll.NtQueryInformationProcess(handle, 60, None, 0, ctypes.byref(needed))
                        if ctypes.sizeof(UnicodeString) <= needed.value <= 1024 * 1024:
                            buffer = ctypes.create_string_buffer(needed.value)
                            status = ntdll.NtQueryInformationProcess(handle, 60, buffer, needed.value, ctypes.byref(needed))
                            if status >= 0:
                                value = UnicodeString.from_buffer(buffer)
                                base = ctypes.addressof(buffer)
                                if value.buffer and base <= value.buffer <= base + ctypes.sizeof(buffer) - value.length:
                                    command = ctypes.wstring_at(value.buffer, value.length // ctypes.sizeof(wintypes.WCHAR))
                    finally:
                        kernel.CloseHandle(handle)
                result.append((int(entry.pid), executable, command))
            more = kernel.Process32NextW(snapshot, ctypes.byref(entry))
    finally:
        kernel.CloseHandle(snapshot)
    return result


def game_processes(target: Target):
    if os.name == "nt":
        processes = windows_java_processes()
    elif Path("/proc").is_dir():
        processes = []
        for path in Path("/proc").iterdir():
            if not path.name.isdigit():
                continue
            try:
                executable = (path / "comm").read_text().strip()
                if executable in {"java", "javaw", "minecraft"}:
                    command = (path / "cmdline").read_bytes().replace(b"\0", b" ").decode("utf-8", "replace")
                    processes.append((int(path.name), executable, command))
            except (OSError, ProcessLookupError):
                continue
    else:
        raise RuntimeToolError("process_check_failed", "此平台没有标准库进程识别实现；部署被拒绝")
    roots = {str(path).removeprefix("\\\\?\\").replace("\\", "/").lower() for path in (target.instance, target.game)}
    blocked = []
    for pid, executable, command in processes:
        normalized = command.replace("\\", "/").lower() if command else ""
        if any(root in normalized for root in roots):
            classification = "target_instance"
        elif command and re.search(r"(?:org\.gradle\.(?:launcher\.daemon\.bootstrap\.GradleDaemon|wrapper\.GradleWrapperMain|launcher\.GradleMain)|worker\.org\.gradle\.process\.internal\.worker\.GradleWorkerMain)", command):
            continue
        else:
            # 无法从只读进程信息排除目标游戏时保守拒绝；不给绕过/强杀参数。
            classification = "unclassified_java"
        blocked.append({"pid": pid, "executable": executable, "classification": classification})
    return blocked


def journal(target: Target, value):
    if not target.root.is_dir():
        return
    path = target.root / "cli-events.jsonl"
    no_links(path, target.game)
    line = json_bytes(redact({"recordedAtEpochMillis": epoch_ms(), **value})) + b"\n"
    previous = target.root / "cli-events.previous.jsonl"
    if path.exists() and path.stat().st_size + len(line) > 1024 * 1024:
        no_links(previous, target.game)
        os.replace(path, previous)
    with path.open("ab") as output:
        output.write(line)


# 实例定位参数与协议中的 target UUID 分离，语义操作经 **fields 传入时不会重名。
def submit(runtime_target: Target, op: str, timeout: float, **fields):
    if not math.isfinite(timeout) or not 0 < timeout <= 60:
        raise RuntimeToolError("invalid_timeout", "timeout 必须是有限正数且不超过探针命令有效期上限")
    request_id = "r" + str(epoch_ms()) + "_" + uuid.uuid4().hex
    active, reason = runtime_target.active_hint()
    if not active:
        result = {"id": request_id, "op": op, "status": "disabled", "reason": reason}
        journal(runtime_target, result)
        return result
    mkdir_safe(runtime_target.inbox, runtime_target.game)
    mkdir_safe(runtime_target.outbox, runtime_target.game)
    request = {"id": request_id, "op": op, "expiresAtEpochMillis": epoch_ms() + math.ceil(timeout * 1000), **fields}
    body = json_bytes(request)
    if len(body) > COMMAND_LIMIT:
        raise RuntimeToolError("command_size_limit", "命令 UTF-8 长度超过探针上限", id=request_id, bytes=len(body), limitBytes=COMMAND_LIMIT)
    start = time.monotonic()
    destination = no_links(runtime_target.inbox / (request_id + ".json"), runtime_target.game)
    atomic_bytes(destination, body, runtime_target.game)
    response = no_links(runtime_target.outbox / (request_id + ".json"), runtime_target.game)
    deadline = start + timeout
    while True:
        if response.is_file():
            value = read_json(response)
            if value.get("id") != request_id or value.get("op") != op:
                raise RuntimeToolError("correlation_failed", "响应 id/op 与请求不一致", id=request_id)
            expected_session = fields.get("probeSession")
            if expected_session and value.get("probeSession") != expected_session:
                raise RuntimeToolError("stale_session", "响应来自另一探针会话", id=request_id)
            value["responseFile"] = str(response)
            value["elapsedMillis"] = round((time.monotonic() - start) * 1000, 3)
            journal(runtime_target, {key: value.get(key) for key in ("id", "op", "probeSession", "status", "reason", "elapsedMillis")})
            return value
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            result = {"id": request_id, "op": op, "probeSession": fields.get("probeSession"), "status": "timeout",
                      "reason": "没有在截止时刻收到相关响应；可能尚未启用、客户端未 tick 或后台 I/O 未完成。不会自动重发语义操作。",
                      "elapsedMillis": round((time.monotonic() - start) * 1000, 3), "responseFile": str(response)}
            journal(runtime_target, result)
            return result
        time.sleep(min(0.1, remaining))


def command_status(target: Target, args):
    active, reason = target.active_hint()
    result = {"instance": str(target.instance), "gameDirectory": str(target.game), "probeDirectory": str(target.root),
              "enableMarker": (target.root / "enable").is_file(), "disableMarker": (target.root / "disable").exists(),
              "state": target.state(), "activationHint": reason}
    if active and not args.offline:
        result["live"] = submit(target, "status", args.timeout)
    return result


def command_marker(target: Target, enabled: bool, args):
    marker = target.root / ("enable" if enabled else "disable")
    opposite = target.root / ("disable" if enabled else "enable")
    if not args.dry_run:
        atomic_bytes(marker, json_bytes({"requestedAtEpochMillis": epoch_ms(), "requestedBy": "architect_runtime.py"}), target.game)
        no_links(opposite, target.game)
        opposite.unlink(missing_ok=True)
    return {"status": "planned" if args.dry_run else "marker_written", "enabled": enabled, "marker": str(marker),
            "reason": "启用需在客户端探针 start 前完成；已处于 disabled 的游戏须重启。" if enabled else "已运行探针通过 WatchService 退休；JVM 开关也受本机 disable 标记抑制。",
            "dryRun": args.dry_run}


def command_request(target: Target, args):
    fields = {}
    if args.op == "open":
        if not args.page:
            raise RuntimeToolError("invalid_request", "open 需要 --page")
        fields["page"] = args.page
    if args.op in {"invoke", "select", "text"}:
        if not args.target:
            raise RuntimeToolError("invalid_request", "语义命令需要从真实快照取得 --target")
        fields["target"] = args.target
        if args.op == "text":
            if args.text is None:
                raise RuntimeToolError("invalid_request", "text 命令需要 --text，可显式传空字符串")
            fields["text"] = args.text
    if args.from_snapshot:
        source = read_json(Path(args.from_snapshot).expanduser().resolve())
        fields["probeSession"] = source.get("probeSession")
        fields["screenGeneration"] = source.get("screenGeneration")
    if args.session:
        fields["probeSession"] = args.session
    if args.generation is not None:
        fields["screenGeneration"] = args.generation
    if args.op in {"open", "invoke", "select", "text"} and (not fields.get("probeSession") or fields.get("screenGeneration") is None):
        raise RuntimeToolError("correlation_required", "页面操作必须带 --from-snapshot，或同时给 --session 与 --generation；禁止对未知当前屏幕操作")
    return submit(target, args.op, args.timeout, **fields)


def inspect_jar(path: Path):
    has_architect_class = False
    try:
        with zipfile.ZipFile(path) as jar:
            names = set(jar.namelist())
            has_architect_class = ARCHITECT_CLASS in names
            if len(names) > 100_000:
                raise RuntimeToolError("jar_rejected", "JAR 条目数超过检查上限", jar=str(path))
            metadata = []
            if "mcmod.info" in names:
                entry = jar.getinfo("mcmod.info")
                if entry.file_size > 1024 * 1024:
                    raise RuntimeToolError("jar_rejected", "mcmod.info 超过检查上限", jar=str(path))
                document = json.loads(jar.read(entry).decode("utf-8"))
                if not isinstance(document, (list, dict)):
                    raise ValueError("mcmod.info 顶层必须是 list 或 object")
                metadata = document if isinstance(document, list) else document.get("modList", [document])
                if not isinstance(metadata, list):
                    raise ValueError("mcmod.info.modList 必须是 list")
            metadata = [item for item in metadata if isinstance(item, dict)]
            mod_ids = [item["modid"] for item in metadata if isinstance(item.get("modid"), str)]
            architect = "qz_architect" in mod_ids or ARCHITECT_CLASS in names
            result = {"modIds": mod_ids, "architect": architect}
            if architect:
                if set(mod_ids) != {"qz_architect"} or ARCHITECT_CLASS not in names:
                    raise RuntimeToolError("jar_rejected", "Architect 候选包身份不唯一或缺少正式主类；不会移动混合 Mod 包", jar=str(path))
                if any(name.startswith(("club/heiqi/uilib/", "club/heiqi/qz_miner/")) for name in names):
                    raise RuntimeToolError("jar_rejected", "Architect 候选包包含 UILib/Miner 类，拒绝部署混合包", jar=str(path))
                with jar.open(ARCHITECT_CLASS) as source:
                    header = source.read(8)
                if len(header) != 8 or header[:4] != b"\xca\xfe\xba\xbe":
                    raise RuntimeToolError("jar_rejected", "主类 class 头无效", jar=str(path))
                result["classMajor"] = struct.unpack(">H", header[6:8])[0]
                result["version"] = next(item.get("version") for item in metadata if item.get("modid") == "qz_architect")
            return result
    except (OSError, zipfile.BadZipFile, UnicodeError, ValueError) as exc:
        status = "jar_rejected" if has_architect_class else "jar_unreadable"
        raise RuntimeToolError(status, "无法检查 JAR 元数据；含 Architect 主类的候选包不会被当作其他 Mod 跳过", jar=str(path), error=type(exc).__name__) from exc


def mod_paths(target: Target):
    mods = no_links(target.game / "mods", target.game)
    if not mods.is_dir():
        raise RuntimeToolError("mods_missing", "明确实例的游戏根没有 mods 目录")
    # Forge 1.7.10 实际扫描根与版本目录；不递归进入任意自定义目录或链接。
    result = []
    for directory in (mods, mods / "1.7.10"):
        if directory.is_dir():
            no_links(directory, target.game)
            result.extend(path for path in directory.iterdir() if path.suffix.lower() == ".jar")
    for path in result:
        no_links(path, target.game)
        if not path.is_file():
            raise RuntimeToolError("path_rejected", "mods 中的 JAR 不是普通文件", jar=str(path))
    return sorted(result, key=lambda item: str(item).lower())


def refuse_running(target: Target):
    blocked = game_processes(target)
    if blocked:
        raise RuntimeToolError("game_running_or_unclassified", "游戏在运行或存在不能排除的 Java 进程；拒绝部署，不强杀。请正常退出游戏后再运行。", processes=blocked)


def command_deploy(target: Target, args):
    if not args.jar:
        raise RuntimeToolError("jar_required", "deploy 必须显式给 --jar；不会猜测最近构建产物")
    source = native_path(Path(args.jar).expanduser()).resolve(strict=True)
    if source.suffix.lower() != ".jar" or not source.is_file():
        raise RuntimeToolError("jar_rejected", "--jar 必须指向普通 JAR 文件")
    mods = target.game / "mods"
    if source.is_relative_to(mods) or source.is_relative_to(target.root):
        raise RuntimeToolError("jar_rejected", "部署源必须在 mods 与诊断备份目录之外")
    new_metadata = inspect_jar(source)
    if not new_metadata["architect"] or new_metadata["classMajor"] > 52:
        raise RuntimeToolError("jar_rejected", "源包不是目标 Architect 的 Java 8 制品", metadata=new_metadata)
    source_hash = sha256(source)
    if args.sha256 and args.sha256.lower() != source_hash:
        raise RuntimeToolError("sha256_mismatch", "源 JAR 与 --sha256 不一致", observed=source_hash)
    current = mod_paths(target)
    old = []
    other = {}
    warnings = []
    for path in current:
        try:
            metadata = inspect_jar(path)
        except RuntimeToolError as exc:
            if exc.result["status"] == "jar_unreadable":
                warnings.append({"jar": str(path), "reason": exc.result["reason"]})
                metadata = {"architect": False}
            else:
                raise
        if metadata["architect"]:
            old.append({"path": path, "sha256": sha256(path), "bytes": path.stat().st_size})
        else:
            info = path.stat()
            other[path] = (info.st_size, info.st_mtime_ns)
    destination = no_links(mods / source.name, target.game)
    if destination.exists() and all(item["path"] != destination for item in old):
        raise RuntimeToolError("destination_exists", "目标文件名属于其他包；拒绝覆盖", destination=str(destination))
    backup = target.root / "deploy-backups" / (stamp() + "_" + uuid.uuid4().hex)
    plan = {"status": "planned", "dryRun": args.dry_run, "instance": str(target.instance), "gameDirectory": str(target.game),
            "source": str(source), "sourceSha256": source_hash, "sourceBytes": source.stat().st_size,
            "metadata": new_metadata, "destination": str(destination), "backup": str(backup),
            "oldArchitect": [{**item, "path": str(item["path"])} for item in old], "otherJarCount": len(other), "warnings": warnings}
    refuse_running(target)
    if args.dry_run:
        return plan
    refuse_running(target)
    if sha256(source) != source_hash:
        raise RuntimeToolError("source_changed", "源 JAR 在部署计划后改变；未部署")
    mkdir_safe(backup, target.game)
    staged = no_links(mods / (".qz-architect-deploy-" + uuid.uuid4().hex + ".part"), target.game)
    moved = []
    installed = False
    try:
        shutil.copy2(source, staged)
        if sha256(staged) != source_hash:
            raise RuntimeToolError("sha256_mismatch", "暂存副本 SHA256 不一致")
        refuse_running(target)
        for item in old:
            path = item["path"]
            no_links(path, target.game)
            if sha256(path) != item["sha256"]:
                raise RuntimeToolError("old_jar_changed", "旧 Architect 包在部署前改变", jar=str(path))
            target_backup = no_links(backup / path.relative_to(mods), target.game)
            mkdir_safe(target_backup.parent, target.game)
            shutil.move(str(path), str(target_backup))
            moved.append((path, target_backup, item["sha256"]))
            if path.exists() or sha256(target_backup) != item["sha256"]:
                raise RuntimeToolError("backup_verification_failed", "旧包移入备份后校验失败", jar=str(path))
        # 旧包全部移出且摘要匹配之后，才把已核验的新包安装到 mods。
        no_links(destination, target.game)
        if destination.exists():
            raise RuntimeToolError("destination_changed", "部署期间目标名被其他进程占用")
        os.replace(staged, destination)
        installed = True
        if sha256(destination) != source_hash:
            raise RuntimeToolError("sha256_mismatch", "安装后的 JAR SHA256 不一致")
        for path, expected in other.items():
            info = path.stat()
            if (info.st_size, info.st_mtime_ns) != expected:
                raise RuntimeToolError("other_mod_changed", "部署期间其他 Mod 文件发生外部变更", jar=str(path))
        remaining = [path for path in mod_paths(target) if inspect_jar_safe_architect(path)]
        if remaining != [destination]:
            raise RuntimeToolError("architect_set_changed", "安装后的 Architect 包集合与计划不一致", jars=[str(path) for path in remaining])
        plan.update(status="deployed", installedSha256=sha256(destination), oldArchitectMoved=len(moved), verifiedAtEpochMillis=epoch_ms())
        atomic_bytes(backup / "deployment.json", json_bytes(plan), target.game)
        journal(target, {"op": "deploy", "status": "deployed", "sourceSha256": source_hash, "oldArchitectMoved": len(moved)})
        return plan
    except Exception as failure:
        rollback = []
        if installed and destination.is_file() and sha256(destination) == source_hash:
            # 仅移走本次安装且内容仍相同的包；不覆盖外部新改动。
            failed_new = backup / "failed-new.jar"
            shutil.move(str(destination), str(failed_new))
        for original, saved, expected_hash in reversed(moved):
            try:
                no_links(original, target.game)
                no_links(saved, target.game)
                if original.exists() or not saved.is_file() or sha256(saved) != expected_hash:
                    raise OSError("原位置被占用或备份摘要变化；保留现场")
                shutil.move(str(saved), str(original))
                if sha256(original) != expected_hash:
                    raise OSError("恢复后摘要不一致")
                rollback.append({"jar": str(original), "status": "restored"})
            except Exception as rollback_failure:
                rollback.append({"jar": str(original), "status": "restore_failed", "reason": str(rollback_failure)})
        detail = failure.result if isinstance(failure, RuntimeToolError) else {"reason": str(failure), "error": type(failure).__name__}
        raise RuntimeToolError("deployment_failed", "部署未完成；已按可证明安全的范围恢复旧包", failure=detail, rollback=rollback, backup=str(backup)) from failure
    finally:
        if staged.exists():
            no_links(staged, target.game)
            staged.unlink()


def inspect_jar_safe_architect(path):
    try:
        return inspect_jar(path)["architect"]
    except RuntimeToolError as exc:
        if exc.result["status"] == "jar_unreadable":
            return False
        raise


def collection_body(path: Path, limit):
    body = read_bytes(path, limit)
    if path.suffix == ".json":
        return json_bytes(redact(json.loads(body.decode("utf-8"))))
    lines = []
    for line in body.decode("utf-8", "replace").splitlines():
        try:
            lines.append(json.dumps(redact(json.loads(line)), ensure_ascii=False, separators=(",", ":")))
        except json.JSONDecodeError:
            lines.append(redact_text(line))
    return ("\n".join(lines) + "\n").encode("utf-8")


def command_collect(target: Target, args):
    output = Path(args.output).expanduser().resolve() if args.output else REPO / ".superpowers" / "runtime-collections" / (stamp() + ".zip")
    if output.is_relative_to(target.root) or output.exists():
        raise RuntimeToolError("output_rejected", "采集输出必须是诊断目录外的新文件", output=str(output))
    output.parent.mkdir(parents=True, exist_ok=True)
    files = []
    missing = []
    for name in ("state.json", "events.jsonl", "events.previous.jsonl", "cli-events.jsonl", "cli-events.previous.jsonl"):
        path = no_links(target.root / name, target.game)
        if path.is_file():
            files.append(path)
        else:
            missing.append(name)
    if target.outbox.is_dir():
        no_links(target.outbox, target.game)
        responses = [path for path in target.outbox.iterdir() if path.suffix == ".json" and ID_PATTERN.fullmatch(path.stem)]
        files.extend(sorted(responses, key=lambda path: path.stat().st_mtime_ns, reverse=True)[:128])
    entries = []
    skipped = []
    total = 0
    temporary = output.with_name("." + output.name + ".part")
    if temporary.exists():
        raise RuntimeToolError("output_rejected", "采集临时输出名已存在", output=str(temporary))
    try:
        with zipfile.ZipFile(temporary, "x", compression=zipfile.ZIP_DEFLATED) as archive:
            for path in files:
                try:
                    no_links(path, target.game)
                    body = collection_body(path, JOURNAL_LIMIT if path.suffix == ".jsonl" else RESPONSE_LIMIT)
                    if total + len(body) > COLLECTION_LIMIT:
                        skipped.append({"name": str(path.relative_to(target.root)), "reason": "collection_size_limit"})
                        continue
                    name = str(path.relative_to(target.root)).replace("\\", "/")
                    archive.writestr("probe/" + name, body)
                    entries.append({"name": name, "bytes": len(body), "sha256": hashlib.sha256(body).hexdigest()})
                    total += len(body)
                except (RuntimeToolError, ValueError) as exc:
                    skipped.append({"name": path.name, "reason": str(exc)})
            if args.include_log:
                # 只摘选 Architect 标记行，不打包启动器、账户信息、整份日志或环境。
                log = target.game / "logs" / "latest.log"
                if log.is_file():
                    no_links(log, target.game)
                    with log.open("rb") as source:
                        source.seek(max(0, log.stat().st_size - JOURNAL_LIMIT))
                        text = source.read(JOURNAL_LIMIT).decode("utf-8", "replace")
                    lines = []
                    for line in text.splitlines():
                        match = re.search(r"\[(?:ArchitectRuntimeProbe|QzArchitect|qz_architect)\]", line, re.IGNORECASE)
                        if match:
                            lines.append(redact_text(line[match.start():]))
                    body = ("\n".join(lines) + "\n").encode("utf-8")
                    if total + len(body) <= COLLECTION_LIMIT:
                        archive.writestr("architect-log-excerpt.txt", body)
                        entries.append({"name": "architect-log-excerpt.txt", "bytes": len(body), "sha256": hashlib.sha256(body).hexdigest()})
                        total += len(body)
                else:
                    missing.append("logs/latest.log")
            manifest = {"collectedAtEpochMillis": epoch_ms(), "instance": str(target.instance), "gameDirectory": str(target.game),
                        "fileCount": len(entries), "uncompressedBytes": total, "limitBytes": COLLECTION_LIMIT,
                        "entries": entries, "missing": missing, "skipped": skipped, "gameplayVerified": False,
                        "reason": "这里只收集真实运行产物；没有自动判定游戏行为通过"}
            archive.writestr("manifest.json", json_bytes(manifest))
        os.replace(temporary, output)
    finally:
        temporary.unlink(missing_ok=True)
    return {"status": "collected", "archive": str(output), "archiveBytes": output.stat().st_size,
            "sha256": sha256(output), "fileCount": len(entries), "uncompressedBytes": total, "missing": missing, "skipped": skipped}


def command_launch(target: Target, args):
    if not args.launcher:
        raise RuntimeToolError("launcher_required", "launch 只准备入口，需要显式 --launcher PrismLauncher.exe")
    launcher = Path(args.launcher).expanduser().resolve(strict=True)
    if not launcher.is_file():
        raise RuntimeToolError("launcher_rejected", "launcher 不是文件")
    if not (target.instance / "instance.cfg").is_file():
        raise RuntimeToolError("instance_rejected", "准备 Prism 启动入口需要传实例根目录")
    return {"status": "prepared_only", "executed": False, "argv": [str(launcher), "--launch", target.instance.name],
            "reason": "本命令不启动游戏。由用户在启动器确认账户、Java 与 JVM 参数后显式运行。"}


def parser():
    root = argparse.ArgumentParser(description=__doc__)
    root.add_argument("--instance", help="明确的绝对 Prism 实例根或游戏根；覆盖忽略的目标配置")
    root.add_argument("--target-file", default=str(DEFAULT_TARGET), help="只读取 instance 字段，不输出其它配置")
    commands = root.add_subparsers(dest="command", required=True)
    for name in ("status", "enable", "disable", "request", "collect", "deploy", "launch"):
        sub = commands.add_parser(name)
        sub.add_argument("--instance", default=argparse.SUPPRESS)
        if name in {"status", "request"}:
            sub.add_argument("--timeout", type=float, default=10.0)
        if name == "status":
            sub.add_argument("--offline", action="store_true", help="只读取标记和最近状态，不请求游戏")
        if name in {"enable", "disable", "deploy"}:
            sub.add_argument("--dry-run", action="store_true")
        if name == "request":
            sub.add_argument("--op", choices=("status", "snapshot", "open", "invoke", "select", "text"), default="snapshot")
            sub.add_argument("--page", choices=("library", "console", "settings", "hudlayout"))
            sub.add_argument("--target", help="正式 semantics 快照中的挂载 UUID")
            sub.add_argument("--text")
            sub.add_argument("--from-snapshot", help="先前单响应 JSON，用来绑定 probeSession/screenGeneration")
            sub.add_argument("--session")
            sub.add_argument("--generation", type=int)
        if name == "collect":
            sub.add_argument("--output", help="新的 ZIP 输出路径，默认放仓库 .superpowers/runtime-collections")
            sub.add_argument("--include-log", action="store_true", help="仅摘选已脱敏的 Architect 标记行")
        if name == "deploy":
            sub.add_argument("--jar", required=True, help="明确的新 Architect JAR；不选择最近文件")
            sub.add_argument("--sha256", help="可选的预期源包 SHA256，仍会核验暂存/备份/安装摘要")
        if name == "launch":
            sub.add_argument("--launcher", required=True, help="只准备 Prism 启动 argv，不执行")
    return root


def main(argv=None):
    args = parser().parse_args(argv)
    target = Target(args)
    handlers = {"status": command_status, "request": command_request, "collect": command_collect,
                "deploy": command_deploy, "launch": command_launch}
    if args.command in {"enable", "disable"}:
        result = command_marker(target, args.command == "enable", args)
    else:
        result = handlers[args.command](target, args)
    emit(redact(result))
    failed = result.get("status") in {"timeout", "disabled", "error", "invalid_command", "busy", "stale_screen", "stale_session", "control_disabled", "not_found", "unsupported", "unsupported_action", "no_data", "no_world", "unavailable", "io_error", "response_size_limit", "closed", "screen_changed"}
    live = result.get("live")
    if live:
        failed = live.get("status") != "observed"
    if result.get("status") == "semantic_completed":
        failed = result.get("snapshot", {}).get("semanticResult") != "APPLIED"
    return 2 if failed else 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except RuntimeToolError as exc:
        emit(redact(exc.result))
        raise SystemExit(2)
    except (OSError, ValueError) as exc:
        emit({"status": "error", "reason": redact_text(str(exc)), "error": type(exc).__name__})
        raise SystemExit(2)
