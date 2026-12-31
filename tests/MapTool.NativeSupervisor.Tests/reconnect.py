# SPDX-License-Identifier: AGPL-3.0-or-later
"""Drive the packaged Java adapter through the independent C# owner on Windows."""
import argparse
from contextlib import contextmanager
from concurrent.futures import ThreadPoolExecutor
import ctypes
from ctypes import wintypes
import hashlib
import json
import msvcrt
import threading
import os
import secrets
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import uuid
import zipfile


def receive(stream):
    line = stream.readline()
    assert line, "Unexpected end of controller stream"
    return json.loads(line)


def send(stream, id, operation, **parameters):
    payload = (json.dumps(dict(id=id, operation=operation, parameters=parameters)) + "\n").encode()
    assert stream.write(payload) == len(payload)


def request(stream, id, operation, **params):
    send(stream, id, operation, **params)
    response = receive(stream)
    assert response["id"] == id, response
    return response


def ok(stream, id, operation, **params):
    response = request(stream, id, operation, **params)
    assert response["success"], response
    return response["result"]


def connect(name):
    win = ctypes.WinDLL("kernel32", use_last_error=True)
    win.CreateFileW.argtypes = (wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, wintypes.LPVOID,
                               wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE)
    win.CreateFileW.restype = wintypes.HANDLE
    pipe_name = "\\\\.\\pipe\\" + name
    handle = win.CreateFileW(pipe_name, 0xc0000000, 0, None, 3, 0, None)
    if handle == ctypes.c_void_p(-1).value:
        raise ctypes.WinError(ctypes.get_last_error())
    return os.fdopen(msvcrt.open_osfhandle(handle, os.O_RDWR | os.O_BINARY), "r+b", buffering=0)


def controller_a(name, reference):
    with connect(name) as pipe:
        session = receive(pipe)["data"]
        campaign = ok(pipe, "reuse", "create_campaign")
        assert ok(pipe, "read", "get_campaign_info") == campaign
        items = reference | {"campaignId": campaign["id"]}
        prepared = ok(pipe, "prepare", "prepare_library", **items)
        send(pipe, "reuse", "register_prepared_library", **items, assetKey=prepared["assetKey"])
        print(json.dumps(dict(session=session, campaign=campaign)), flush=True)
        sys.stdin.readline()  # The test parent kills this controller after the native lookup is held.


class McpPeer:
    def __init__(self, child):
        self.child = child
        self.events = []
        hello = self.request("initialize", "initialize", protocolVersion="2025-11-25",
                             capabilities={}, clientInfo=dict(name="owner-integration", version="1"))
        assert hello["result"]["serverInfo"]["name"] == "MapTool", hello
        self.send(None, "notifications/initialized")

    def send(self, id, method, **params):
        frame = dict(jsonrpc="2.0", method=method, params=params)
        if id is not None:
            frame["id"] = id
        self.child.stdin.write(json.dumps(frame) + "\n")
        self.child.stdin.flush()

    def request(self, id, method, **params):
        self.send(id, method, **params)
        return receive_reply(self.child.stdout, self.events, id)

    def call(self, id, name, **arguments):
        return self.request(id, "tools/call", name=name, arguments=arguments)

    def ok(self, id, name, **arguments):
        response = self.call(id, name, **arguments)
        result = response["result"]
        assert not result.get("isError"), response
        return result["structuredContent"]


def console_window(pid, close=False):
    # Run in a separate helper process so inspecting a console cannot change
    # the harness or owner process's console attachment.
    win = ctypes.WinDLL("kernel32", use_last_error=True)
    user = ctypes.WinDLL("user32", use_last_error=True)
    win.GetConsoleWindow.restype = wintypes.HWND
    user.IsWindowVisible.argtypes = (wintypes.HWND,)
    user.SendMessageTimeoutW.argtypes = (wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM,
                                         wintypes.UINT, wintypes.UINT, ctypes.POINTER(ctypes.c_size_t))
    user.SendMessageTimeoutW.restype = wintypes.LPARAM
    win.FreeConsole()
    if not win.AttachConsole(pid):
        return {"attached": False, "visible": False, "closePosted": False}
    try:
        hwnd = win.GetConsoleWindow()
        visible = bool(hwnd and user.IsWindowVisible(hwnd))
    finally:
        win.FreeConsole()
    # Detach the inspector before asking the console host to close the target.
    result = ctypes.c_size_t()
    delivered = bool(close and visible and user.SendMessageTimeoutW(
        hwnd, 0x0112, 0xf060, 0, 2, 2500, ctypes.byref(result)))
    return {"attached": True, "visible": visible, "closePosted": delivered}


def console_handoff(dotnet, dll, pipe_name, stage, env, stderr, start_mcp, wait_for, records, canary,
                    argument_canary, reference, pid, manual_close=False):
    @contextmanager
    def owned(child):
        try:
            yield child
        finally:
            if child.poll() is None:
                child.kill()
                child.wait(timeout=5)
            child.stdin.close()
            child.stdout.close()

    def detach(child, session_id):
        child.stdin.close()
        assert child.wait(timeout=10) == 0
        wait_detach(session_id)

    def wait_detach(session_id):
        wait_for(stage, lambda: any(row["event"] == "controller_detached" and
            row["details"]["sessionId"] == session_id for row in records()))

    def start_console(*args, visible=False):
        info = subprocess.STARTUPINFO()
        info.dwFlags |= subprocess.STARTF_USESHOWWINDOW
        info.wShowWindow = 1 if visible else 0
        return owned(subprocess.Popen([dotnet, str(dll), *args],
            cwd=stage, env=env | {"MAPTOOL_REPO": str(stage / "operator"), "MAPTOOL_GM_PASSWORD": canary},
            text=True, encoding="utf8", stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=stderr,
            startupinfo=info, creationflags=subprocess.CREATE_NEW_CONSOLE if visible else subprocess.CREATE_NO_WINDOW))

    def startup(child):
        hello = receive(child.stdout)
        assert hello["event"] == "controller_attached" and hello["data"]["javaPid"] == pid, hello
        status = receive(child.stdout)
        assert status["result"]["state"] == "ApplicationReady"
        result = receive(child.stdout)
        assert result["success"] and result["result"] == campaign, result
        return hello["data"]["sessionId"]

    def window(child, close=False):
        args = [sys.executable, "-I", __file__, "--console-window", str(child.pid)]
        if close:
            args.append("close")
        result = subprocess.run(args, capture_output=True, text=True, check=True, timeout=10,
                                creationflags=subprocess.CREATE_NO_WINDOW)
        return json.loads(result.stdout)

    with owned(start_mcp("handoff-a", stderr)) as child:
        a = McpPeer(child)
        status = a.ok("status", "get_status")
        assert status["javaPid"] == pid and status["state"] == "ApplicationReady"
        session_a = status["controllerSessionId"]
        campaign = a.ok("create", "create_campaign")
        maps = a.ok("maps", "list_maps")["maps"]
        identity = reference | {"campaignId": campaign["id"]}
        prepared = a.ok("prepare", "prepare_library", **identity)
        a.send("register", "tools/call", name="register_prepared_library",
               arguments=identity | {"assetKey": prepared["assetKey"]})
        wait_for(stage, (stage / "lookup-held").exists)
        (stage / "release-lookup").touch()
        registered = receive(child.stdout)
        assert registered["id"] == "register" and registered["result"]["structuredContent"]["registered"]
        with start_console("-status", pipe_name) as contender:
            assert contender.wait(timeout=15) == 1 and not contender.stdout.read()
        detach(child, session_a)
    mcp_log, = (stage / "handoff-a").glob("artifacts/native-headless/lifecycle/*.jsonl")
    monitor = stage / "monitor.jsonl"
    monitor.write_text(mcp_log.read_text(encoding="utf8") + json.dumps({"event":"owner_controller_command",
        "javaProcessId":pid,"details":{"origin":"mcp","operation":argument_canary}})+"\n", encoding="utf8")

    with start_console("-console", pipe_name, "--monitor-log", str(monitor), visible=True) as console:
        session_console = startup(console)
        activity = receive(console.stdout)
        assert activity["event"] == "mcp_activity"
        assert any(item["operation"] == "register_prepared_library" and item["sessionId"] == session_a
                   for item in activity["data"]), activity
        assert all(item["origin"] == "mcp" and "executionId" in item and "durationMs" in item
                   for item in activity["data"]), activity
        assert argument_canary not in json.dumps(activity)
        assert console.stdout.readline().startswith("Commands:")
        visible = window(console)
        console.stdin.write("list_tokens " + maps[0]["id"] + "\n")
        console.stdin.flush()
        assert receive(console.stdout)["result"] == []
        console.stdin.write("shutdown\nlist_prepared_libraries\n")
        console.stdin.flush()
        assert receive(console.stdout)["result"][0]["registered"]
        console.stdin.write("-hide-console\n")
        console.stdin.flush()
        assert console.wait(timeout=10) == 0
        wait_detach(session_console)

    with start_console("-status", pipe_name) as hidden:
        session_hidden = startup(hidden)
        assert hidden.wait(timeout=5) == 0
        wait_detach(session_hidden)

    with start_console("-console", pipe_name, visible=True) as reopened:
        session_reopened = startup(reopened)
        close = window(reopened, close=not manual_close)
        close["exitObserved"] = False
        close["manual"] = manual_close
        if manual_close:
            assert close["visible"], "The disposable console window is not visible on this desktop"
            print(f"MANUAL CLOSE: Click X in the newly opened fixture console only. "
                  f"Console PID {reopened.pid}, Java PID {pid}, campaign {campaign['id']}. "
                  "Do not close this runner or use a typed detach command. Waiting up to 120 seconds.",
                  flush=True)
            reopened.wait(timeout=120)
            close["exitObserved"] = True
            close["exitCode"] = reopened.returncode
        elif close["closePosted"]:
            try:
                reopened.wait(timeout=8)
                close["exitObserved"] = True
            except subprocess.TimeoutExpired:
                pass
        if not close["exitObserved"]:
            # An automated close message can be ignored by the terminal host.
            # Exercise abrupt console process loss independently in that case.
            reopened.kill()
            assert reopened.wait(timeout=5) == 1
        wait_detach(session_reopened)

    post_close = []
    if manual_close:
        with start_console("-console", pipe_name, visible=True) as verification:
            post_close = [startup(verification)]
            verification.stdin.write("detach\n")
            verification.stdin.flush()
            assert verification.wait(timeout=10) == 0
        wait_detach(post_close[0])

    with owned(start_mcp("handoff-b", stderr)) as child:
        b = McpPeer(child)
        status = b.ok("status", "get_status")
        assert status["javaPid"] == pid and status["state"] == "ApplicationReady"
        session_b = status["controllerSessionId"]
        sessions = [session_a, session_console, session_hidden, session_reopened, *post_close, session_b]
        assert len(set(sessions)) == len(sessions)
        assert b.ok("read", "get_campaign_info") == campaign
        assert b.ok("maps", "list_maps")["maps"] == maps
        assert b.ok("libraries", "list_prepared_libraries")["libraries"][0]["registered"]
        assert not list((stage / "data").rglob("*.cmpgn"))
        detach(child, session_b)
    return dict(javaPid=pid, campaign=campaign, maps=maps, registered=True, popup=visible, windowClose=close,
                hiddenLaunch="CREATE_NO_WINDOW", sessions=sessions,
                activity=activity["data"])



def concurrent_handoff(case, dotnet, dll, name, stage, env, stderr, start_mcp, wait_for, records,
                       owner, reference, pid, notes, secrets_to_check):
    @contextmanager
    def managed(child):
        try:
            yield child
        finally:
            if child.poll() is None:
                child.kill()
                child.wait(timeout=5)
            child.stdin.close()
            child.stdout.close()

    def detached(session):
        wait_for(stage, lambda: any(row["event"] == "controller_detached" and
            row["details"]["sessionId"] == session for row in records()))

    def close_mcp(child, session):
        child.stdin.close()
        assert child.wait(timeout=10) == 0
        detached(session)

    def provide_grant():
        grant = secrets.token_hex(32)
        secrets_to_check.append(grant)
        owner.stdin.write("grant-operate " + grant + "\n")
        owner.stdin.flush()
        assert receive(owner.stdout) == {"event": "operate_grant_ready"}
        return grant

    def start_console(label):
        return managed(subprocess.Popen([dotnet, str(dll), "-console", name],
            cwd=stage, env=env | {"MAPTOOL_REPO": str(stage / label)}, text=True, encoding="utf8",
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=stderr, creationflags=subprocess.CREATE_NO_WINDOW))

    def console_request(child, command):
        child.stdin.write(command + "\n")
        child.stdin.flush()
        return receive(child.stdout)

    def console_ready(child, expected_campaign):
        hello = receive(child.stdout)
        assert hello["event"] == "controller_attached", hello
        assert hello["data"]["javaPid"] == pid and hello["data"]["permission"] == "observe", hello
        status = receive(child.stdout)
        assert status["result"]["state"] == "ApplicationReady", status
        assert receive(child.stdout)["result"] == expected_campaign
        assert child.stdout.readline().startswith("Commands:")
        return hello["data"]

    def mcp_status(peer, permission):
        status = peer.ok("status", "get_status")
        assert status["state"] == "ApplicationReady" and status["javaPid"] == pid, status
        assert status["controllerPermission"] == permission, status
        return dict(sessionId=status["controllerSessionId"], generation=status["controllerGeneration"])

    def raw_attach(pipe, **kwargs):
        assert receive(pipe) == {"event": "controller_auth_required", "version": 2}
        payload = (json.dumps(dict(operation="attach", **kwargs)) + "\n").encode("utf8")
        assert pipe.write(payload) == len(payload)
        return receive(pipe)

    grant = provide_grant()
    if case == "concurrent":
        fake = secrets.token_hex(32)
        secrets_to_check.append(fake)
        with connect(name) as invalid:
            assert raw_attach(invalid, operateGrant=fake)["event"] == "controller_rejected"
        wait_for(stage, lambda: any(row["event"] == "controller_attachment_denied" for row in records()))
        with connect(name) as left, connect(name) as right:
            left_session = raw_attach(left)["data"]
            right_session = raw_attach(right)["data"]
            assert left_session["sessionId"] != right_session["sessionId"]
            send(left, "shared-wire-id", "get_status")
            send(right, "shared-wire-id", "get_campaign_info")
            left_reply, right_reply = receive(left), receive(right)
            assert left_reply["id"] == right_reply["id"] == "shared-wire-id"
            if left_reply["success"]:
                assert left_reply["result"]["state"] == "ApplicationReady"
            else:
                assert left_reply["error"]["code"] == "runtime_busy"
            assert not right_reply["success"] and right_reply["error"]["code"] in ("unsupported_operation", "runtime_busy")
            assert left_reply["success"] or right_reply["error"]["code"] == "unsupported_operation"
            assert ok(left, "shared-wire-id", "get_status")["state"] == "ApplicationReady"
            assert request(right, "shared-wire-id", "get_campaign_info")["error"]["code"] == "unsupported_operation"
        detached(left_session["sessionId"])
        detached(right_session["sessionId"])
    with managed(start_mcp("mcp-operate", stderr, grant)) as first:
        a = McpPeer(first)
        operator = mcp_status(a, "operate")
        campaign = a.ok("create", "create_campaign")
        assert a.ok("maps", "list_maps")["maps"][0]["name"] == "Grasslands"
        identity = reference | {"campaignId": campaign["id"]}
        prepared = a.ok("prepare", "prepare_library", **identity)

        with start_console("console-observe") as second:
            observer = console_ready(second, campaign)
            try:
                with connect(name):
                    raise AssertionError("A third pipe instance was available")
            except OSError as error:
                assert error.winerror == 231, error
            assert operator["sessionId"] != observer["sessionId"]
            assert operator["generation"] != observer["generation"]

            a.send("shared", "tools/call", name="register_prepared_library",
                   arguments=identity | {"assetKey": prepared["assetKey"]})
            wait_for(stage, (stage / "lookup-held").exists)
            busy = console_request(second, "get_campaign_info")
            assert not busy["success"] and busy["error"]["code"] == "runtime_busy", busy

            if case == "concurrent-shutdown":
                owner.stdin.write("shutdown\n")
                owner.stdin.flush()
                detached(operator["sessionId"])
                detached(observer["sessionId"])
                assert owner.poll() is None
                (stage / "release-lookup").touch()
                assert owner.wait(timeout=40) == 0
                for client in (first, second):
                    client.stdin.close()
                    assert client.wait(timeout=10) == 0
                notes.update(javaPid=pid, campaign=campaign, operator=operator, observer=observer,
                             busy=busy["error"]["code"], shutdownDuringWork=True)
                return

            if case == "concurrent-detach":
                first.kill()
                assert first.wait(timeout=5) == 1
                detached(operator["sessionId"])
                assert console_request(second, "get_status")["error"]["code"] == "runtime_busy"
                with connect(name) as stale:
                    denied = raw_attach(stale, operateGrant=grant)
                    assert denied["event"] == "controller_rejected", denied
                wait_for(stage, lambda: any(row["event"] == "controller_attachment_denied" for row in records()))
            else:
                (stage / "release-lookup").touch()
                private = receive(first.stdout)
                assert private["id"] == "shared" and private["result"]["structuredContent"]["registered"], private
                assert console_request(second, "get_campaign_info")["result"] == campaign
                close_mcp(first, operator["sessionId"])

            assert second.poll() is None
            with managed(start_mcp("mcp-observe", stderr)) as replacement:
                b = McpPeer(replacement)
                if case == "concurrent-detach":
                    response = b.call("shared", "get_status")["result"]
                    assert response["isError"] and response["structuredContent"]["code"] == "runtime_busy", response
                    (stage / "release-lookup").touch()
                    wait_for(stage, lambda: any(row["event"] == "detached_command_completed" and
                        row["details"] == dict(sessionId=operator["sessionId"], outcome="succeeded") for row in records()))
                    status = console_request(second, "get_status")
                    assert status["result"]["lastDetachedOutcome"] == "succeeded", status
                replace = mcp_status(b, "observe")
                assert replace["generation"] > observer["generation"]
                assert len({operator["sessionId"], observer["sessionId"], replace["sessionId"]}) == 3
                assert b.ok("shared", "get_campaign_info") == campaign
                assert console_request(second, "list_prepared_libraries")["result"][0]["registered"]
                denied = b.call("denied", "create_campaign")["result"]
                assert denied["isError"] and denied["structuredContent"]["code"] == "permission_denied", denied
                shutdown = b.call("shutdown", "shutdown")
                assert "error" in shutdown or shutdown["result"]["isError"], shutdown

                second.stdin.write("detach\n")
                second.stdin.flush()
                assert second.wait(timeout=5) == 0
                detached(observer["sessionId"])
                assert b.ok("still-attached", "list_maps")["maps"][0]["name"] == "Grasslands"

                # Use the raw protocol to test forged authority and exact reused request IDs.
                with connect(name) as raw:
                    raw_session = raw_attach(raw)["data"]
                    assert raw_session["permission"] == "observe" and raw_session["generation"] > replace["generation"]
                    for operation in ("grant-operate", "revoke", "shutdown"):
                        denial = request(raw, "shared", operation, sessionId=replace["sessionId"])
                        assert denial["error"]["code"] == "operation_not_allowed", denial
                    forged = (json.dumps(dict(id="shared", operation="get_status", parameters={},
                                            generation=observer["generation"], permission="operate")) + "\n").encode()
                    raw.write(forged)
                    assert receive(raw)["error"]["code"] == "invalid_request"
                    assert ok(raw, "shared", "get_campaign_info") == campaign
                    assert b.ok("shared", "get_campaign_info") == campaign
                detached(raw_session["sessionId"])
                with start_console("console-reopened") as reopened:
                    next_console = console_ready(reopened, campaign)
                    assert next_console["generation"] > raw_session["generation"]
                    assert replacement.poll() is None and reopened.poll() is None
                    owner.stdin.write("shutdown\n")
                    owner.stdin.flush()
                    assert owner.wait(timeout=40) == 0
                    detached(replace["sessionId"])
                    detached(next_console["sessionId"])
                    # Idle frontends may remain open after owner shutdown. Their routes are gone.
                    reopened.stdin.close()
                    assert reopened.wait(timeout=10) == 0
                    replacement.stdin.close()
                    assert replacement.wait(timeout=10) == 0
    assert not list((stage / "data").rglob("*.cmpgn"))
    notes.update(javaPid=pid, campaign=campaign, operator=operator, observer=observer, replacement=replace,
                 nextConsole=next_console, busy=busy["error"]["code"],
                 detachedDuringWork=case == "concurrent-detach", registered=True)

def runtime_event(frame):
    if frame.get("method") == "notifications/maptool/runtime":
        assert "id" not in frame
        return frame["params"]
    if frame.get("event") == "runtime_event":
        assert "id" not in frame
        return frame["data"]
    return None


def receive_reply(stream, events, id=None):
    while True:
        frame = receive(stream)
        event = runtime_event(frame)
        if event is None:
            assert "id" in frame and (id is None or frame["id"] == id), frame
            return frame
        events.append(event)


def event_until(stream, events, predicate):
    while not any(predicate(event) for event in events):
        frame = receive(stream)
        event = runtime_event(frame)
        assert event is not None, frame
        events.append(event)
    return next(event for event in events if predicate(event))


def notification_handoff(dotnet, dll, name, stage, env, stderr, start_mcp, wait_for, records,
                         owner, reference, pid, secrets_to_check, old_cursor, stop_java=None):
    @contextmanager
    def manage(child):
        try:
            yield child
        finally:
            if child.poll() is None:
                child.kill()
                child.wait(timeout=5)
            child.stdin.close()
            child.stdout.close()

    def detach(session):
        wait_for(stage, lambda: any(row["event"] == "controller_detached" and
            row["details"]["sessionId"] == session for row in records()))

    def attach(pipe, grant=None):
        assert receive(pipe) == {"event": "controller_auth_required", "version": 2}
        payload = {"operation": "attach"}
        if grant is not None:
            payload["operateGrant"] = grant
        pipe.write((json.dumps(payload) + "\n").encode())
        return receive(pipe)["data"]

    def provision():
        grant = secrets.token_hex(32)
        secrets_to_check.append(grant)
        owner.stdin.write("grant-operate " + grant + "\n")
        owner.stdin.flush()
        assert receive(owner.stdout) == {"event": "operate_grant_ready"}
        return grant

    def validate_snapshot(snapshot, campaign, registered):
        assert snapshot["status"]["state"] == "ApplicationReady" and not snapshot["busy"]
        assert snapshot["operationId"] is None and snapshot["campaign"] == campaign
        assert not snapshot["registrationUncertain"]
        assert snapshot["maps"][0]["name"] == "Grasslands"
        assert snapshot["campaignGeneration"] >= 1
        assert snapshot["registeredLibraries"] == ([dict(namespace=reference["namespace"], version=reference["version"])]
                                                     if registered else [])

    def start_console(label):
        return manage(subprocess.Popen([dotnet, str(dll), "-console", name, "--runtime-events"],
            cwd=stage, env=env | {"MAPTOOL_REPO": str(stage / label)}, text=True, encoding="utf8",
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=stderr,
            creationflags=subprocess.CREATE_NO_WINDOW))

    def console_ready(child, expected_campaign):
        observer = receive(child.stdout)["data"]
        assert observer["javaPid"] == pid and observer["permission"] == "observe"
        assert receive(child.stdout)["result"]["state"] == "ApplicationReady"
        assert receive(child.stdout)["result"] == expected_campaign
        assert child.stdout.readline().startswith("Commands:")
        return observer

    def console_call(child, events, command):
        child.stdin.write(command + "\n")
        child.stdin.flush()
        return receive_reply(child.stdout, events)

    if stop_java is not None:
        with connect(name) as pipe:
            attach(pipe)
            baseline = ok(pipe, "subscribe", "subscribe_runtime")
            stop_java()
            unavailable = event_until(pipe, [], lambda e: e["type"] == "runtime_state_changed")
            assert unavailable["runtimeId"] == baseline["runtimeId"]
            assert unavailable["data"] == {"state": "unavailable"}
        assert owner.wait(timeout=15) == 1
        return dict(javaPid=pid, unavailable=unavailable)

    if old_cursor:
        with connect(name) as pipe:
            attach(pipe)
            baseline = ok(pipe, "restart", "subscribe_runtime", **old_cursor)
            assert baseline["requiresSnapshot"] and baseline["runtimeId"] != old_cursor["runtimeId"]
            send(pipe, "new-runtime", "runtime_snapshot")
            snapshot = receive_reply(pipe, [], "new-runtime")["result"]
            assert snapshot["runtimeId"] == baseline["runtimeId"] and snapshot["campaign"] is None
            assert snapshot["status"]["state"] == "ApplicationReady" and snapshot["campaignGeneration"] == 0
            assert snapshot["maps"] == snapshot["registeredLibraries"] == []
        owner.stdin.write("shutdown\n")
        owner.stdin.flush()
        assert owner.wait(timeout=40) == 0
        return dict(restartedRuntimeId=baseline["runtimeId"], previous=old_cursor)

    with connect(name) as unauthenticated:
        assert receive(unauthenticated)["event"] == "controller_auth_required"
        send(unauthenticated, "premature", "subscribe_runtime")
        assert receive(unauthenticated)["event"] == "controller_rejected"
    wait_for(stage, lambda: any(row["event"] == "controller_attachment_denied" for row in records()))

    console_events, slow_events, reconnect_events, reopened_events = [], [], [], []
    with manage(start_mcp("mcp-operate", stderr, provision())) as first:
        mcp = McpPeer(first)
        assert "runtime_snapshot" in {tool["name"] for tool in mcp.request("tools", "tools/list")["result"]["tools"]}
        status = mcp.ok("status", "get_status")
        assert status["javaPid"] == pid and status["controllerPermission"] == "operate"
        mcp_session = status["controllerSessionId"]
        campaign = mcp.ok("create", "create_campaign")
        identity = reference | {"campaignId": campaign["id"]}
        prepared = mcp.ok("prepare", "prepare_library", **identity)
        assert event_until(first.stdout, mcp.events, lambda e: e["type"] == "library_prepared")

        with start_console("console-observe") as second:
            observer = console_ready(second, campaign)
            validate_snapshot(console_call(second, console_events, "runtime_snapshot")["result"], campaign, False)
            bad = mcp.call("private-failed-id", "prepare_library", **(identity | {"namespace": secrets_to_check[1]}))
            assert bad["result"]["isError"] and bad["result"]["structuredContent"]["code"] == "library_not_authorized"
            mcp.send("private-registration-id", "tools/call", name="register_prepared_library",
                     arguments=identity | {"assetKey": prepared["assetKey"]})
            wait_for(stage, (stage / "lookup-held").exists)
            busy = console_call(second, console_events, "runtime_snapshot")["error"]
            assert busy["code"] == "runtime_busy" and busy["busy"]
            started = event_until(second.stdout, console_events, lambda e: e["operationId"] == busy["operationId"])
            assert started["type"] == "operation_started" and started["data"]["origin"] == mcp_session
            (stage / "release-lookup").touch()
            private = receive_reply(first.stdout, mcp.events, "private-registration-id")
            assert private["result"]["structuredContent"]["registered"]

            for stream, events in ((first.stdout, mcp.events), (second.stdout, console_events)):
                registered = event_until(stream, events, lambda e: e["type"] == "library_registered")
                assert registered["campaignId"] == campaign["id"] and registered["operationId"] == started["operationId"]
                assert event_until(stream, events, lambda e: e["type"] == "operation_failed" and
                                   e["data"]["operation"] == "prepare_library")

            assert console_call(second, console_events, "list_maps")["result"][0]["name"] == "Grasslands"
            for stream, events in ((first.stdout, mcp.events), (second.stdout, console_events)):
                event_until(stream, events, lambda e: e["type"] == "operation_completed" and
                            e["data"]["origin"] == observer["sessionId"] and e["data"]["operation"] == "list_maps")
            second.stdin.write("detach\n")
            second.stdin.flush()
            assert second.wait(timeout=10) == 0
            detach(observer["sessionId"])

        with connect(name) as slow:
            slower = attach(slow)
            baseline = ok(slow, "subscribe", "subscribe_runtime")
            assert not baseline["requiresSnapshot"]
            send(slow, "duplicate-subscription", "subscribe_runtime")
            assert receive_reply(slow, slow_events, "duplicate-subscription")["error"]["code"] == "already_subscribed"
            # Leave the raw pipe unread. These real native queries fill the peer's Windows
            # pipe and owner buffer. The healthy MCP host keeps issuing private commands.
            for index in range(96):
                assert mcp.ok(f"healthy-{index}", "get_campaign_info") == campaign
            gap = event_until(slow, slow_events, lambda e: e["type"] == "event_gap")
            assert gap["data"]["reason"] == "owner_buffer_overflow"
            assert gap["data"]["toSequence"] - gap["data"]["fromSequence"] >= 32, gap
            send(slow, "recover", "runtime_snapshot")
            snapshot = receive_reply(slow, slow_events, "recover")["result"]
            validate_snapshot(snapshot, campaign, True)
            assert snapshot["runtimeId"] == baseline["runtimeId"] and snapshot["sequence"] > gap["sequence"]
        detach(slower["sessionId"])

        with connect(name) as reconnect:
            replacement = attach(reconnect, provision())
            assert replacement["generation"] > slower["generation"]
            baseline = ok(reconnect, "resume", "subscribe_runtime", runtimeId=snapshot["runtimeId"],
                          afterSequence=gap["sequence"])
            assert baseline["requiresSnapshot"] and baseline["sequence"] == snapshot["sequence"]
            send(reconnect, "resnapshot", "runtime_snapshot")
            validate_snapshot(receive_reply(reconnect, reconnect_events, "resnapshot")["result"], campaign, True)

            send(reconnect, "change", "create_campaign", expectedCampaignId=campaign["id"])
            next_campaign = receive_reply(reconnect, reconnect_events, "change")["result"]
            assert next_campaign["id"] != campaign["id"]
            for stream, events in ((first.stdout, mcp.events), (reconnect, reconnect_events)):
                disposed = event_until(stream, events, lambda e: e["type"] == "library_disposed")
                replaced = event_until(stream, events, lambda e: e["type"] == "campaign_replaced")
                assert disposed["sequence"] < replaced["sequence"] and disposed["campaignId"] == campaign["id"]
                assert replaced["campaignId"] == next_campaign["id"] and replaced["data"]["campaignGeneration"] == 2
                assert disposed["operationId"] == replaced["operationId"]
            validate_snapshot(mcp.ok("still-attached", "runtime_snapshot"), next_campaign, False)

        detach(replacement["sessionId"])
        with start_console("console-reopened") as reopened:
            new_observer = console_ready(reopened, next_campaign)
            assert new_observer["generation"] > replacement["generation"]
            validate_snapshot(console_call(reopened, reopened_events, "runtime_snapshot")["result"], next_campaign, False)
            assert console_call(reopened, reopened_events, "get_campaign_info")["result"] == next_campaign
            event_until(first.stdout, mcp.events, lambda e: e["type"] == "operation_completed" and
                        e["data"]["origin"] == new_observer["sessionId"])
            owner.stdin.write("shutdown\n")
            owner.stdin.flush()
            for stream, events in ((first.stdout, mcp.events), (reopened.stdout, reopened_events)):
                event_until(stream, events, lambda e: e["type"] == "shutdown_started")
            assert owner.wait(timeout=40) == 0
            reopened.stdin.close()
            assert reopened.wait(timeout=10) == 0
        first.stdin.close()
        assert first.wait(timeout=10) == 0

    for events in (mcp.events, console_events, slow_events, reconnect_events, reopened_events):
        last = None
        for event in events:
            assert set(event) == {"version", "runtimeId", "sequence", "type", "timestamp", "campaignId", "operationId", "data"}
            assert event["version"] == 1 and event["runtimeId"] == snapshot["runtimeId"]
            if last is not None:
                if event["type"] == "event_gap":
                    assert event["data"]["fromSequence"] == last + 1
                    assert event["data"]["toSequence"] == event["sequence"]
                else:
                    assert event["sequence"] == last + 1
            last = event["sequence"]
        serialized = json.dumps(events)
        assert all(value not in serialized for value in (*secrets_to_check, reference["sha256"], prepared["assetKey"],
                                                         "private-registration-id", "private-failed-id"))
    return dict(javaPid=pid, campaign=campaign["id"], replacedCampaign=next_campaign["id"], gap=gap,
                recoveredLibraries=snapshot["registeredLibraries"], shutdownSequence=mcp.events[-1]["sequence"],
                cursor=dict(runtimeId=snapshot["runtimeId"], afterSequence=mcp.events[-1]["sequence"]))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("headless", "adapter", "standalone", "java", "owner", "evidence"):
        parser.add_argument(key, type=lambda value: Path(value).resolve())
    parser.add_argument("--mcp", type=lambda value: Path(value).resolve(strict=True),
                        help="Use the built production MapTool.Console DLL for controller A and B")
    parser.add_argument("--console-handoff", action="store_true",
                        help="Qualify sequential MCP, console and MCP attachment with the production CLI")
    parser.add_argument("--manual-close", action="store_true",
                        help="Wait for an operator to click the fixture console's Close button")
    parser.add_argument("--concurrent", action="store_true",
                        help="Qualify two simultaneous controller sessions on the real owner")
    parser.add_argument("--runtime-events", action="store_true",
                        help="Qualify real opt-in notification delivery, gaps, snapshots and epoch restart")
    args = parser.parse_args()
    if args.runtime_events and not args.concurrent:
        parser.error("--runtime-events requires --concurrent")
    if args.concurrent and (args.mcp is None or args.console_handoff or args.manual_close):
        parser.error("--concurrent requires --mcp and excludes the sequential console modes")
    if args.manual_close and not args.console_handoff:
        parser.error("--manual-close requires --console-handoff")
    if args.console_handoff and args.mcp is None:
        parser.error("--console-handoff requires --mcp")
    module = args.headless / "src/MapTool.Headless.Java"
    source = module / "Test-NativeOfflineLifecycle.py"
    probe = {"__name__": "offline_fixture", "__file__": str(source)}
    exec(compile(source.read_bytes(), str(source), "exec"), probe)
    assert probe["digest"](args.standalone) == probe["STANDALONE_SHA"]
    args.evidence.mkdir(parents=True, exist_ok=False)
    win = ctypes.WinDLL("kernel32", use_last_error=True)
    win.OpenProcess.argtypes = (wintypes.DWORD, wintypes.BOOL, wintypes.DWORD)
    win.OpenProcess.restype = wintypes.HANDLE
    win.WaitForSingleObject.argtypes = (wintypes.HANDLE, wintypes.DWORD)
    win.TerminateProcess.argtypes = (wintypes.HANDLE, wintypes.UINT)
    win.GetExitCodeProcess.argtypes = (wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD))
    win.CloseHandle.argtypes = (wintypes.HANDLE,)
    win.FindFirstChangeNotificationW.argtypes = (wintypes.LPCWSTR, wintypes.BOOL, wintypes.DWORD)
    win.FindFirstChangeNotificationW.restype = wintypes.HANDLE
    win.FindNextChangeNotification.argtypes = (wintypes.HANDLE,)
    win.FindCloseChangeNotification.argtypes = (wintypes.HANDLE,)

    def wait_for(directory, predicate):
        watcher = win.FindFirstChangeNotificationW(str(directory), True, 0x11)
        assert watcher and watcher != ctypes.c_void_p(-1).value
        try:
            while not predicate():
                assert win.WaitForSingleObject(watcher, 40000) == 0, "Expected fixture signal"
                assert win.FindNextChangeNotification(watcher)
        finally:
            win.FindCloseChangeNotification(watcher)

    with tempfile.TemporaryDirectory(prefix="headless-owner-") as temporary:
        root = Path(temporary)
        support = root / "support"
        support.mkdir()
        for name in ("tmp", "home"):
            (support / name).mkdir()
        monitor = support / "OfflineLifecycleMonitor.java"
        monitor.write_text(probe["MONITOR"], encoding="utf8")
        cp = os.pathsep.join(map(str, (args.adapter, args.standalone, support)))
        subprocess.run([str(args.java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", cp,
                        "-d", str(support), str(module / "src/isolatedHost/java/IsolatedNetworkGuard.java"), str(monitor)],
                       cwd=support, env=probe["isolated_env"](support, args.java), check=True, timeout=30)
        files = probe["javascript_first_initialization_sources"]()
        files.pop("failure")
        fixture = root / "reviewed-js-first.mtlib"
        with zipfile.ZipFile(fixture, "x", compression=zipfile.ZIP_STORED) as archive:
            for path, content in files.items():
                archive.writestr(zipfile.ZipInfo(path), content.encode())
        reference = dict(namespace="org.headless.jsfirstinit", version="1.0.0", sha256=probe["digest"](fixture).upper())
        resource_key = hashlib.md5(files["library/public/init.js"].encode(), usedforsecurity=False).hexdigest()
        asset_key = hashlib.md5(fixture.read_bytes(), usedforsecurity=False).hexdigest()
        dotnet = shutil.which("dotnet")

        restart_name = "headless-test-" + uuid.uuid4().hex

        def run(case, previous_cursor=None):
            stage = root / case
            stage.mkdir()
            for name in ("tmp", "home", "data", "logs"):
                (stage / name).mkdir()
            name = restart_name if args.runtime_events else "headless-test-" + uuid.uuid4().hex
            env = probe["isolated_env"](stage, args.java) | {"MAPTOOL_REPO": str(stage)}
            cmd = [dotnet, str(args.owner), name, *(["--concurrent"] if args.concurrent else []),
                   "--", str(args.java / "bin/java.exe"),
                   "-Djava.awt.headless=true", "-Dmaptool.stageOne=true", "-Dmaptool.ipc=true",
                   "-Dmaptool.mcpObserver=true", "-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8",
                   f"-Duser.home={stage / 'home'}", f"-Djava.io.tmpdir={stage / 'tmp'}",
                   f"-DMAPTOOL_DATADIR={stage / 'data'}", f"-DMAPTOOL_LOGDIR={stage / 'logs'}",
                   f"-Disolated.root={stage}", "-Disolated.mode=offline",
                   "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard",
                   "-Dheadless.test.registration=resource-reconnect", "-Dheadless.test.supervisorEvidence=true",
                   f"-Dheadless.test.resourceKey={resource_key}", f"-Dheadless.test.scopedAsset={asset_key}",
                   f"-Dheadless.test.registrationNamespace={reference['namespace']}",
                   "-cp", cp, probe["MAIN"], "--mode", "application", "--library-input", str(fixture),
                   "--library-sha256", reference["sha256"], "--library-namespace", reference["namespace"],
                   "--library-version", reference["version"]]

            def records():
                paths = list(stage.glob("artifacts/native-headless/lifecycle/*.jsonl"))
                if not paths:
                    return []
                return [json.loads(line) for line in paths[0].read_text(encoding="utf8").splitlines() if line.endswith("}")]

            canary = "fixture-gm-credential-must-stay-private"
            argument_canary = "fixture-sensitive-argument-must-stay-private"

            secrets_to_check = [canary, argument_canary]

            def start_mcp(label, stderr, grant=None):
                mcp_env = env | {"MAPTOOL_REPO": str(stage / label), "MAPTOOL_GM_PASSWORD": canary}
                if grant is not None:
                    mcp_env["MAPTOOL_CONTROLLER_OPERATE_GRANT"] = grant
                return subprocess.Popen([dotnet, str(args.mcp), "--mcp", "--runtime-owner", name,
                                         *(["--runtime-events"] if args.runtime_events else [])],
                                        cwd=stage, env=mcp_env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=stderr, text=True, encoding="utf8")

            @contextmanager
            def second_controller(stderr):
                if args.mcp is None:
                    with connect(name) as pipe:
                        yield pipe
                else:
                    child = start_mcp("mcp-b", stderr)
                    try:
                        yield McpPeer(child)
                        child.stdin.close()
                        assert child.wait(timeout=15) == 0
                    finally:
                        if child.poll() is None:
                            child.kill()
                            child.wait(timeout=5)
                        child.stdin.close()
                        child.stdout.close()

            with (args.evidence / f"{case}.stderr.log").open("wb") as stderr:
                owner = subprocess.Popen(cmd, cwd=stage, env=env, text=True, stdin=subprocess.PIPE,
                                         stdout=subprocess.PIPE, stderr=stderr)
                watchdog_seconds = 240 if args.manual_close else 120 if args.console_handoff or args.concurrent else 65
                watchdog = threading.Timer(watchdog_seconds, owner.kill)
                watchdog.start()
                java = None
                first = None
                try:
                    if case == "concurrent":
                        wait_for(stage, lambda: any(row["event"] == "adapter_started" for row in records()))
                        # The instances are already reserved while Java starts. Abandon
                        # a raw connection before sending any authentication frame.
                        with connect(name):
                            pass
                    ready = receive(owner.stdout)
                    assert ready["event"] == "owner_ready"
                    pid = ready["javaPid"]
                    java = win.OpenProcess(0x00101001, False, pid)
                    assert java and win.WaitForSingleObject(java, 0) == 258
                    if args.runtime_events:
                        def stop_java():
                            assert win.TerminateProcess(java, 17)

                        notes = notification_handoff(dotnet, args.mcp, name, stage, env, stderr, start_mcp,
                                                     wait_for, records, owner, reference, pid, secrets_to_check,
                                                     previous_cursor, stop_java if case == "events-abnormal" else None)
                        (args.evidence / f"{case}-sessions.json").write_text(json.dumps(notes, indent=2), encoding="utf8")
                        for label in ("mcp-operate", "console-observe", "console-reopened"):
                            for log in (stage / label).glob("artifacts/native-headless/lifecycle/*.jsonl"):
                                log_text = log.read_text(encoding="utf8")
                                assert all(secret not in log_text for secret in secrets_to_check)
                                (args.evidence / f"{case}-{label}.jsonl").write_text(log_text, encoding="utf8")
                    elif args.concurrent:
                        notes = {}
                        concurrent_handoff(case, dotnet, args.mcp, name, stage, env, stderr, start_mcp, wait_for,
                                           records, owner, reference, pid, notes, secrets_to_check)
                        (args.evidence / f"{case}-sessions.json").write_text(json.dumps(notes, indent=2), encoding="utf8")
                        for label in ("mcp-operate", "mcp-observe", "console-observe", "console-reopened"):
                            if not (stage / label).exists() and case == "concurrent-shutdown":
                                continue
                            log, = (stage / label).glob("artifacts/native-headless/lifecycle/*.jsonl")
                            text = log.read_text(encoding="utf8")
                            assert all(secret not in text for secret in secrets_to_check)
                            assert '"event":"adapter_started"' not in text
                            (args.evidence / f"{case}-{label}.jsonl").write_text(text, encoding="utf8")
                    elif args.console_handoff:
                        try:
                            evidence = console_handoff(dotnet, args.mcp, name, stage, env, stderr, start_mcp,
                                wait_for, records, canary, argument_canary, reference, pid, args.manual_close)
                            assert owner.poll() is None and win.WaitForSingleObject(java, 0) == 258
                        finally:
                            if owner.poll() is None:
                                owner.stdin.write("shutdown\n")
                                owner.stdin.flush()
                                assert owner.wait(timeout=40) == 0
                        (args.evidence / "handoff.json").write_text(json.dumps(evidence, indent=2), encoding="utf8")
                        for label in ("handoff-a", "handoff-b", "operator"):
                            for log in (stage / label).glob("artifacts/native-headless/lifecycle/*.jsonl"):
                                text = log.read_text(encoding="utf8")
                                assert canary not in text and argument_canary not in text
                                shutil.copyfile(log, args.evidence / f"{label}-{log.name}")
                    elif case == "abnormal":
                        # Cut only the test JVM. The runtime owner remains alive to classify exit.
                        assert win.TerminateProcess(java, 17)
                        assert owner.wait(timeout=15) == 1
                    else:
                        if args.mcp is None:
                            first = subprocess.Popen([sys.executable, "-I", __file__, "--controller-a", name,
                                                      json.dumps(reference)], stdin=subprocess.PIPE,
                                                     stdout=subprocess.PIPE, stderr=stderr, text=True)
                            info = receive(first.stdout)
                        else:
                            first = start_mcp("mcp-a", stderr)
                            peer = McpPeer(first)
                            tools = peer.request("tools", "tools/list")["result"]["tools"]
                            assert {tool["name"] for tool in tools} == {
                                "get_status", "list_maps", "list_tokens", "create_campaign",
                                "get_campaign_info", "prepare_library", "register_prepared_library",
                                "list_prepared_libraries"}
                            invalid = peer.call("invalid", "create_campaign", ignored=argument_canary)
                            assert invalid["result"]["isError"] and argument_canary not in json.dumps(invalid)
                            status = peer.ok("ready", "get_status")
                            assert status["mode"] == "application" and status["state"] == "ApplicationReady"
                            campaign = peer.ok("reuse", "create_campaign")
                            assert peer.ok("read", "get_campaign_info") == campaign
                            items = reference | {"campaignId": campaign["id"]}
                            denied_library = peer.call("foreign", "prepare_library",
                                **(items | {"namespace": argument_canary}))["result"]
                            assert denied_library["isError"]
                            assert denied_library["structuredContent"]["code"] == "library_not_authorized"
                            assert argument_canary not in json.dumps(denied_library)
                            prepared = peer.ok("prepare", "prepare_library", **items)
                            peer.send("reuse", "tools/call", name="register_prepared_library",
                                      arguments=items | {"assetKey": prepared["assetKey"]})
                            info = dict(campaign=campaign, session=dict(
                                sessionId=status["controllerSessionId"], javaPid=status["javaPid"]))
                        session_a = info["session"]["sessionId"]
                        assert info["session"]["javaPid"] == pid
                        wait_for(stage, (stage / "lookup-held").exists)
                        first.kill()
                        assert first.wait(timeout=5) == 1
                        wait_for(stage, lambda: any(record["event"] == "controller_detached" and
                            record["details"]["sessionId"] == session_a for record in records()))
                        assert win.WaitForSingleObject(java, 0) == 258
                        with second_controller(stderr) as second:
                            if args.mcp is None:
                                session_b = receive(second)["data"]
                                assert request(second, "denied", "shutdown")["error"]["code"] == "operation_not_allowed"
                                assert request(second, "busy", "get_status")["error"]["code"] == "runtime_busy"
                            else:
                                denied = second.call("denied", "shutdown")
                                assert "error" in denied or denied["result"]["isError"], denied
                                busy = second.call("busy", "get_status")["result"]
                                assert busy["isError"] and busy["structuredContent"]["code"] == "runtime_busy", busy
                                # The MCP status command will report B's identity after settlement.
                                session_b = None
                            if case == "reconnect":
                                (stage / "release-lookup").touch()
                                wait_for(stage, lambda: any(record["event"] == "detached_command_completed" and
                                    record["details"] == dict(sessionId=session_a, outcome="succeeded") for record in records()))
                                if args.mcp is None:
                                    assert ok(second, "reuse", "get_status")["state"] == "ApplicationReady"
                                    assert ok(second, "read", "get_campaign_info") == info["campaign"]
                                    maps = ok(second, "maps", "list_maps")
                                    library, = ok(second, "libs", "list_prepared_libraries")
                                else:
                                    status = second.ok("reuse", "get_status")
                                    assert status["state"] == "ApplicationReady" and status["mode"] == "application"
                                    session_b = dict(sessionId=status["controllerSessionId"], javaPid=status["javaPid"])
                                    assert second.ok("read", "get_campaign_info") == info["campaign"]
                                    maps = second.ok("maps", "list_maps")["maps"]
                                    library, = second.ok("libs", "list_prepared_libraries")["libraries"]
                                    assert second.ok("tokens", "list_tokens", mapId=maps[0]["id"])["tokens"] == []
                                assert session_b["sessionId"] != session_a and session_b["javaPid"] == pid
                                assert len(maps) == info["campaign"]["mapCount"] == 1
                                assert library["registered"]
                                assert not list((stage / "data").rglob("*.cmpgn"))
                                assert win.WaitForSingleObject(java, 0) == 258
                                (args.evidence / "reconnect.json").write_text(json.dumps(
                                    dict(javaPid=pid, sessionA=session_a, sessionB=session_b["sessionId"],
                                         campaign=info["campaign"], maps=maps, registered=True), indent=2), encoding="utf8")
                        wait_for(stage, lambda: any(record["event"] == "controller_detached" and
                            record["details"]["sessionId"] == session_b["sessionId"] for record in records()))
                        if args.mcp is not None:
                            for invalid_args in (["--runtime-owner", name, "--host", "localhost"],
                                                 ["--runtime-owner", "//remote/pipe/maptool"]):
                                rejected = subprocess.run([dotnet, str(args.mcp), "--mcp", *invalid_args],
                                                          cwd=stage, env=env, capture_output=True, timeout=8)
                                assert rejected.returncode == 2 and not rejected.stdout
                            assert owner.poll() is None and win.WaitForSingleObject(java, 0) == 258
                            with connect(name) as ordinary:
                                receive(ordinary)
                                assert request(ordinary, "denied", "shutdown")["error"]["code"] == "operation_not_allowed"
                            for label in ("mcp-a", "mcp-b"):
                                log, = (stage / label).glob("artifacts/native-headless/lifecycle/*.jsonl")
                                text = log.read_text(encoding="utf8")
                                assert canary not in text and argument_canary not in text
                                assert '"event":"adapter_started"' not in text
                                (args.evidence / f"{label}.jsonl").write_text(text, encoding="utf8")
                        owner.stdin.write("shutdown\n")
                        owner.stdin.flush()
                        assert owner.wait(timeout=40) == (0 if case == "reconnect" else 1)
                    assert win.WaitForSingleObject(java, 0) == 0
                    exit_code = wintypes.DWORD()
                    assert win.GetExitCodeProcess(java, ctypes.byref(exit_code))
                    owner_records = records()
                    assert sum(item["event"] == "adapter_started" for item in owner_records) == 1
                    assert all(item["javaProcessId"] in (None, pid) for item in owner_records)
                    assert all(secret not in json.dumps(owner_records) for secret in secrets_to_check)
                    observation, = [item["details"] for item in owner_records if item["event"] == "adapter_cleanup_complete"]
                    assert observation["exitCode"] & 0xffffffff == exit_code.value
                    assert observation["supervisorTerminationInitiated"] == (case == "forced")
                    if case == "forced":
                        assert observation["nativeShutdownIncomplete"] and observation["outcome"] == "timeout_fallback"
                        assert not (stage / "native-exit.txt").exists()
                    if case in ("abnormal", "events-abnormal"):
                        assert observation["exitCode"] == 17 and observation["outcome"] == "unexpected_child_exit"
                    if (case == "reconnect" or args.console_handoff or args.concurrent) and case not in ("events-restart", "events-abnormal"):
                        assert observation["outcome"] == "graceful_shutdown" and observation["exitCode"] == 0
                        assert (stage / "native-exit.txt").read_text(encoding="utf8") == (
                            "settled=true ownerReleased=true campaignReleased=true workers=0 network=0 writes=0")
                        shutil.copyfile(stage / "native-exit.txt", args.evidence / (f"{case}-native-exit.txt" if args.concurrent else "native-exit.txt"))
                    if case == "events-restart":
                        assert observation["outcome"] == "graceful_shutdown" and observation["exitCode"] == 0
                    assert not list((stage / "data").glob("offline-library-*"))
                finally:
                    watchdog.cancel()
                    for child in (first, owner):
                        if child is None:
                            continue
                        if child.poll() is None:
                            child.kill()
                            child.wait(timeout=5)
                        child.stdin.close()
                        child.stdout.close()
                    if java:
                        if win.WaitForSingleObject(java, 0) == 258:
                            win.TerminateProcess(java, 1)
                            win.WaitForSingleObject(java, 5000)
                        win.CloseHandle(java)
                    (args.evidence / f"{case}.jsonl").write_text(
                        "".join(json.dumps(record) + "\n" for record in records()), encoding="utf8")
            diagnostic = (args.evidence / f"{case}.stderr.log").read_text(encoding="utf8")
            assert all(secret not in diagnostic for secret in secrets_to_check)
            if args.console_handoff:
                assert "runtime_busy" in diagnostic and "operation_not_allowed" in diagnostic, diagnostic
            print(f"PASS {case}", flush=True)
            if args.runtime_events:
                return notes

        if args.runtime_events:
            evidence = run("events")
            run("events-restart", evidence["cursor"])
            run("events-abnormal")
        else:
            with ThreadPoolExecutor(max_workers=3) as workers:
                cases = ("concurrent", "concurrent-detach", "concurrent-shutdown") if args.concurrent else ("handoff",) if args.console_handoff else ("reconnect",) if args.mcp else ("reconnect", "abnormal", "forced")
                list(workers.map(run, cases))
    assert not root.exists()
    print("PASS temporary resources removed")


if __name__ == "__main__":
    if sys.argv[1:2] == ["--console-window"]:
        print(json.dumps(console_window(int(sys.argv[2]), len(sys.argv) == 4)), flush=True)
    elif len(sys.argv) == 4 and sys.argv[1] == "--controller-a":
        controller_a(sys.argv[2], json.loads(sys.argv[3]))
    else:
        main()
