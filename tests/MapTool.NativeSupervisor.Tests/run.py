# SPDX-License-Identifier: AGPL-3.0-or-later
"""Exercise the linked production C# supervisor and guarded packaged Java adapter."""
import argparse
import concurrent.futures
import ctypes
from ctypes import wintypes
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("headless", "adapter", "standalone", "java", "driver", "evidence"):
        parser.add_argument(key, type=lambda path: Path(path).resolve())
    args = parser.parse_args()
    module = args.headless / "src/MapTool.Headless.Java"
    probe = {"__name__": "offline_fixture", "__file__": str(module / "Test-NativeOfflineLifecycle.py")}
    source = Path(probe["__file__"])
    exec(compile(source.read_bytes(), str(source), "exec"), probe)
    assert probe["digest"](args.standalone) == probe["STANDALONE_SHA"]
    args.evidence.mkdir(parents=True, exist_ok=False)
    dotnet = shutil.which("dotnet")
    java = args.java
    win = ctypes.WinDLL("kernel32", use_last_error=True)
    win.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    win.OpenProcess.restype = wintypes.HANDLE
    win.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    win.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
    win.TerminateProcess.argtypes = [wintypes.HANDLE, wintypes.UINT]
    win.CloseHandle.argtypes = [wintypes.HANDLE]
    scenarios = {
        "normal": "resource-completed",
        "held": "resource-drain",
        "deadline-settle": "resource-deadline-settle",
        "deadline-kill": "resource-deadline-kill",
        "blocked-edt": "resource-blocked-edt",
        "controller": "resource-eof",
    }

    with tempfile.TemporaryDirectory(prefix="headless-supervisor-") as directory:
        root = Path(directory)
        support = root / "support"
        support.mkdir()
        for name in ("home", "tmp"):
            (support / name).mkdir()
        monitor = support / "OfflineLifecycleMonitor.java"
        monitor.write_text(probe["MONITOR"], encoding="utf-8")
        classpath = os.pathsep.join(map(str, (args.adapter, args.standalone, support)))
        subprocess.run([str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", classpath,
                        "-d", str(support), str(module / "src/isolatedHost/java/IsolatedNetworkGuard.java"), str(monitor)],
                       cwd=support, env=probe["isolated_env"](support, java), check=True, timeout=30)
        files = probe["javascript_first_initialization_sources"]()
        files.pop("failure")
        fixture = root / "reviewed-js-first.mtlib"
        with zipfile.ZipFile(fixture, "x", compression=zipfile.ZIP_STORED) as archive:
            for path, content in files.items():
                archive.writestr(zipfile.ZipInfo(path), content.encode())
        namespace = "org.headless.jsfirstinit"
        resource_key = hashlib.md5(files["library/public/init.js"].encode(), usedforsecurity=False).hexdigest()
        asset_key = hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest()

        def run(scenario):
            stage = root / scenario
            stage.mkdir()
            for name in ("home", "tmp", "logs", "data"):
                (stage / name).mkdir()
            cmd = [dotnet, str(args.driver), scenario, str(stage), str(java / "bin/java.exe"),
                   "-Djava.awt.headless=true", "-Dmaptool.stageOne=true", "-Dmaptool.ipc=true",
                   "-Dmaptool.mcpObserver=true", "-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8",
                   f"-Duser.home={stage / 'home'}", f"-Djava.io.tmpdir={stage / 'tmp'}",
                   f"-DMAPTOOL_DATADIR={stage / 'data'}", f"-DMAPTOOL_LOGDIR={stage / 'logs'}",
                   f"-Disolated.root={stage}", "-Disolated.mode=offline",
                   "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard",
                   f"-Dheadless.test.registration={scenarios[scenario]}",
                   f"-Dheadless.test.resourceKey={resource_key}", f"-Dheadless.test.scopedAsset={asset_key}",
                   f"-Dheadless.test.registrationNamespace={namespace}",
                   "-Dheadless.test.supervisorEvidence=true",
                   "-cp", classpath, probe["MAIN"], "--mode", "application"]
            if scenario != "normal":
                cmd += ["--library-input", str(fixture), "--library-sha256", probe["digest"](fixture).upper(),
                        "--library-namespace", namespace, "--library-version", "1.0.0"]
            handle = None
            with (args.evidence / f"{scenario}.stderr.log").open("wb") as stderr:
                child = subprocess.Popen(cmd, env=probe["isolated_env"](stage, java), stdin=subprocess.PIPE,
                                         stdout=subprocess.PIPE, stderr=stderr, text=True)
                try:
                    if scenario == "controller":
                        # Wait on the controller's readiness line, with an outer failure bound.
                        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as reader:
                            future = reader.submit(child.stdout.readline)
                            try:
                                pid = int(future.result(timeout=30))
                            except Exception:
                                child.kill()
                                raise
                        handle = win.OpenProcess(0x00101001, False, pid)
                        assert handle and win.WaitForSingleObject(handle, 0) == 258, pid
                        child.kill()
                        assert child.wait(timeout=10) == 1
                        assert win.WaitForSingleObject(handle, 15000) == 0
                        code = wintypes.DWORD()
                        assert win.GetExitCodeProcess(handle, ctypes.byref(code)) and code.value == 0
                        marker = (stage / "native-exit.txt").read_text(encoding="utf-8")
                        assert marker == ("settled=true ownerReleased=true campaignReleased=true workers=0 "
                                          "network=0 writes=0"), marker
                        (args.evidence / "controller-exit.txt").write_text(
                            f"javaPid={pid} controllerExit=1 javaExit={code.value} {marker}\n", encoding="utf-8")
                    else:
                        assert child.wait(timeout=65) == 0, scenario
                        marker = stage / "native-exit.txt"
                        if scenario in ("held", "deadline-settle"):
                            assert marker.read_text(encoding="utf-8") == (
                                "settled=true ownerReleased=true campaignReleased=true workers=0 network=0 writes=0")
                        elif scenario in ("deadline-kill", "blocked-edt"):
                            assert not marker.exists()
                        if marker.exists():
                            shutil.copyfile(marker, args.evidence / f"{scenario}.native-exit.txt")
                    assert not list((stage / "data").glob("offline-library-*"))
                finally:
                    if child.poll() is None:
                        child.kill()
                        child.wait(timeout=5)
                    if handle:
                        if win.WaitForSingleObject(handle, 0) == 258:
                            win.TerminateProcess(handle, 1)
                            win.WaitForSingleObject(handle, 5000)
                        win.CloseHandle(handle)
                    child.stdin.close()
                    child.stdout.close()
                    if (stage / "lifecycle.jsonl").exists():
                        shutil.copyfile(stage / "lifecycle.jsonl", args.evidence / f"{scenario}.jsonl")
            print(f"PASS {scenario}", flush=True)

        with concurrent.futures.ThreadPoolExecutor(max_workers=3) as workers:
            list(workers.map(run, scenarios))
    assert not root.exists()
    print("PASS isolated temporary directories removed")


if __name__ == "__main__":
    main()
