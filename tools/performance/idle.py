#!/usr/bin/env python3
"""Run the old and new chat maintenance schedules in two concurrent, isolated JVMs."""
import argparse
import os
import subprocess
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
JAVA_ROOT = Path("android/app/src/main/java")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-jar", required=True, type=Path)
    parser.add_argument("--json-jar", required=True, type=Path)
    parser.add_argument("--before", required=True, type=Path)
    parser.add_argument("--after", type=Path, default=HERE.parents[1])
    parser.add_argument("--millis", type=int, default=60_500)
    args = parser.parse_args()
    commands = []
    with tempfile.TemporaryDirectory() as folder:
        for label, root in [("before", args.before), ("after", args.after)]:
            src = root / JAVA_ROOT
            path = Path(folder) / label
            path.mkdir()
            probe = (HERE / "IdleProbe.java").read_text()
            engine = (src / "com/ai/codex/nativechat/NativeEngine.java").read_text()
            if label == "before":
                a = engine.index("worker.scheduleWithFixedDelay(")
                b = engine.index("TimeUnit.SECONDS);", a) + len("TimeUnit.SECONDS);")
                probe = probe.replace("import com.ai.codex.scheduling.DeadlineAlarm;", "")
                probe = probe[:probe.index("// BEGIN_TIMER")] + engine[a:b] + probe[probe.index("// END_TIMER"):]
            elif "alarm.arm(sessions.nextDeadline(visible))" not in engine:
                raise ValueError("Review updated engine scheduling before benchmarking")
            (path / "IdleProbe.java").write_text(probe)
            subprocess.run(["javac", "-encoding", "UTF-8", "-proc:none", "--release", "17",
                            "-sourcepath", src, "-cp", args.android_jar, "-d", path, path / "IdleProbe.java"], check=True)
            commands.append(["java", "-XX:ActiveProcessorCount=2", "-Xmx128m", "-cp",
                             os.pathsep.join(map(str, (path, args.json_jar))),
                             "com.ai.codex.nativechat.IdleProbe", str(args.millis), label])
        print("variant,elapsed_ms,maintenance_callbacks,pending_timers", flush=True)
        processes = [subprocess.Popen(cmd, stdout=subprocess.PIPE, text=True) for cmd in commands]
        for process in processes:
            out, _ = process.communicate()
            if process.returncode:
                raise RuntimeError("idle probe failed")
            print(out.strip())


if __name__ == "__main__":
    main()
