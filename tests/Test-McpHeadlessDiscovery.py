# SPDX-License-Identifier: AGPL-3.0-or-later
"""Run the MCP consumer tests against the reviewed offline Headless fixture."""
import argparse
import json
import os
from pathlib import Path
import runpy
import subprocess
import tempfile
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for field in ("headless", "artifact", "java-home", "framework", "occurrence-inventory", "evidence"):
        parser.add_argument("--" + field, required=True, type=Path)
    args = parser.parse_args()
    headless = args.headless.resolve(strict=True)
    artifact = args.artifact.resolve(strict=True)
    java = args.java_home.resolve(strict=True)
    framework = args.framework.resolve(strict=True)
    module = headless / "src/MapTool.Headless.Java"
    fixture = runpy.run_path(str(module / "Test-NativeOfflinePf2eInitialization.py"))
    support, memory = fixture["SUPPORT"], fixture["MEMORY"]
    archive = framework / "PF2e_MT_Framework.mtlib"
    props = framework / "PZ2E_Campaign_Properties.mtprops"
    jar = headless / "MapTool-1.18.9.jar"
    classes = artifact / "classes"
    manifest = json.loads((artifact / "production.json").read_text(encoding="utf-8-sig"))
    assert manifest["upstreamRevision"] == "0016acbddd8958a588caa0c8faaee862420251e9"
    assert not manifest["companions"] and manifest["classesSha256"] == memory["class_tree"](classes)
    assert memory["digest"](jar) == manifest["mapToolJarSha256"] == support["MAPTOOL_SHA"].upper()
    assert memory["digest"](archive) == memory["ARCHIVE_SHA"] and memory["digest"](props) == memory["PROPERTIES_SHA"]
    assert subprocess.check_output(["git", "-C", str(framework), "rev-parse", "HEAD"], text=True).strip() == memory["REVISION"]
    assert not subprocess.check_output(["git", "-C", str(framework), "status", "--porcelain"], text=True)
    evidence = args.evidence.resolve()
    evidence.mkdir(parents=True, exist_ok=False)
    occurrence = json.loads(args.occurrence_inventory.read_text(encoding="utf-8"))
    reviewed = fixture["make_review"](archive, occurrence, evidence)
    with tempfile.TemporaryDirectory(dir=evidence, prefix="fixture-") as directory:
        stage = Path(directory)
        for name in ("home", "tmp", "data", "logs", "classes"):
            (stage / name).mkdir()
        cp = os.pathsep.join(map(str, (classes, jar)))
        sources = [module / "src/isolatedHost/java/IsolatedNetworkGuard.java", *(
            module / f"src/offlineBootstrap/java/{name}.java" for name in
            ("OfflineFrameworkPreparationProbe", "OfflinePf2eQualificationPlan",
             "OfflinePf2eInitializationProbe", "OfflineDiscoveryPipe"))]
        compile_command = [str(java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", cp,
                           "-d", str(stage / "classes"), *map(str, sources)]
        support["execute"](compile_command, stage=stage, java=java, timeout=35, log=evidence / "compile")
        with zipfile.ZipFile(jar) as stock:
            names = {path.relative_to(stage / "classes").as_posix() for path in (stage / "classes").rglob("*.class")}
            assert names and names.isdisjoint(stock.namelist()) and all(not (classes / name).exists() for name in names)
        command = support["guarded_command"](stage, java, "@verified-classpath@", "OfflinePf2eInitializationProbe",
                                             str(props), str(archive), str(reviewed), str(4 * 1024 ** 3), "--mcp-discovery")
        command[1:1] = ["--add-opens=java.base/java.util=ALL-UNNAMED",
                        "--add-opens=java.desktop/java.awt=ALL-UNNAMED", "-Xmx4g"]
        descriptor = stage / "launch.json"
        descriptor.write_text(json.dumps(dict(root=str(headless), artifact=str(artifact), app=str(stage),
            support=str(stage / "classes"), stage=str(stage), java=command[0], arguments=command[1:],
            environment=support["environment"](stage, java))), encoding="utf-8")
        env = {k: v for k, v in os.environ.items() if not k.upper().startswith("MAPTOOL_")}
        env["MAPTOOL_MCP_DISCOVERY_FIXTURE"] = str(descriptor)
        repo = Path(__file__).resolve().parents[1]
        with (evidence / "consumer.log").open("wb") as log:
            result = subprocess.run(["dotnet", "test", "tests/MapTool.Protocol.Tests/MapTool.Protocol.Tests.csproj",
                "--no-restore", "-m:1", "-nr:false", "--filter", "FullyQualifiedName~MacroDiscovery",
                "--logger", "console;verbosity=normal"], cwd=repo, env=env, stdout=log,
                stderr=subprocess.STDOUT, timeout=160)
    (evidence / "artifact.json").write_text(json.dumps(dict(artifact=artifact.name,
        classesSha256=manifest["classesSha256"], mapToolJarSha256=manifest["mapToolJarSha256"],
        sessionRemoved=not stage.exists(), testExitCode=result.returncode), indent=2), encoding="utf-8")
    return result.returncode


if __name__ == "__main__":
    raise SystemExit(main())
