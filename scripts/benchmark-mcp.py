#!/usr/bin/env python3
"""Repeatable packaged-JAR cold/hot query measurements; no private input files required."""
import argparse
import json
import pathlib
import resource
import subprocess
import sys
import tempfile
import threading
import time
import zipfile
from collections import deque


def measure(java, jar, archive):
    diagnostics = deque(maxlen=20)
    process = subprocess.Popen([java, "-jar", str(jar)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE, text=True, encoding="utf-8")
    def drain_stderr():
        for line in process.stderr:
            diagnostics.append(line)
    drain = threading.Thread(target=drain_stderr, daemon=True)
    drain.start()
    watchdog = threading.Timer(60, process.kill)
    watchdog.daemon = True
    watchdog.start()
    sequence = 0

    def request(method, params):
        nonlocal sequence
        sequence += 1
        start = time.perf_counter()
        process.stdin.write(json.dumps(dict(jsonrpc="2.0", id=sequence, method=method, params=params)) + "\n")
        process.stdin.flush()
        line = process.stdout.readline()
        elapsed = (time.perf_counter() - start) * 1000
        if not line:
            raise RuntimeError("MCP exited: " + "".join(diagnostics))
        response = json.loads(line)
        assert response["id"] == sequence and "error" not in response, response
        return response["result"], elapsed, len(line.encode("utf-8"))

    try:
        request("initialize", dict(protocolVersion="2025-11-25", capabilities={},
                                   clientInfo=dict(name="resource-benchmark", version="1")))
        process.stdin.write('{"jsonrpc":"2.0","method":"notifications/initialized"}\n')
        process.stdin.flush()
        opened, _, _ = request("tools/call", dict(name="open_archive", arguments=dict(path=str(archive))))
        assert not opened["isError"], opened
        rows = []
        for tool, args in [
            ("get_bytecode", dict(className="L_GLOBAL;", methodName="ff")),
            ("get_xrefs_to_class", dict(className="L_GLOBAL;")),
            ("search_text", dict(query="call", searchIn="code")),
        ]:
            for phase in ("cold", "hot"):
                result, milliseconds, byte_count = request("tools/call", dict(name=tool, arguments=args))
                assert not result["isError"], result
                rows.append(dict(tool=tool, phase=phase, milliseconds=round(milliseconds, 3),
                                 responseBytes=byte_count))
        status, _, _ = request("tools/call", dict(name="get_project_status", arguments={}))
        request("tools/call", dict(name="close_archive", arguments={}))
        process.stdin.close()
        process.wait(timeout=10)
        assert process.returncode == 0
        drain.join(timeout=2)
        peak = resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss
        return dict(sample=archive.name, queries=rows, state=status["structuredContent"]["data"],
                    childPeakRssMiB=round(peak / (1024 * 1024 if sys.platform == "darwin" else 1024), 2))
    finally:
        watchdog.cancel()
        if process.poll() is None:
            process.kill()
            process.wait()
        for stream in (process.stdin, process.stdout, process.stderr):
            stream.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default="java")
    parser.add_argument("--jar", type=pathlib.Path, default=pathlib.Path("mcp/build/libs/xpanda-mcp.jar"))
    parser.add_argument("--output", type=pathlib.Path, default=pathlib.Path("mcp/build/reports/resource-benchmark.json"))
    args = parser.parse_args()
    root = pathlib.Path(__file__).resolve().parents[1]
    sample = root / "core/src/test/resources/md5.abc"
    with tempfile.TemporaryDirectory(prefix="xpanda-benchmark-") as temporary:
        archive = pathlib.Path(temporary) / "md5.hap"
        with zipfile.ZipFile(archive, "w") as zipped:
            zipped.write(sample, "ets/modules.abc")
            zipped.writestr("module.json", '{"name":"benchmark"}')
        report = dict(java=args.java, samples=[measure(args.java, args.jar.resolve(), path) for path in (sample, archive)],
                      note="Cold is the first query of each kind in one JVM; later kinds may reuse earlier indexes. RSS is the child-process high-water mark, cumulative across children on this platform.")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
