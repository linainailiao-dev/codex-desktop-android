"""Replay real command grouping and gesture planning using a virtual clock and passive input on ART."""
import argparse
import csv
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
MAIN = Path("android/app/src/main/java/com/ai/codex")
PKG = "com.ai.codex.nativechat.skydive"
SDK = os.environ["sdk"]
STD = os.environ["standard"]
JAVA = ["java", "-Xmx720m", "-XX:ActiveProcessorCount=3", "-Djava.io.tmpdir=" + os.environ["TMPDIR"]]


def run(folder, args, log):
    with (folder / log).open("w") as stream:
        proc = subprocess.run(list(map(str, args)), cwd=folder, stdout=stream, stderr=subprocess.STDOUT)
    output = (folder / log).read_text(errors="replace")
    if proc.returncode:
        raise RuntimeError(output[-2500:])
    return output


def replay(root, version, work, shared):
    target = work / version
    target.mkdir()
    src = root / MAIN
    chat = src / "nativechat"
    sky = chat / "skydive"
    phone = src / "phone/a11y"
    receiver = (sky / "SkydiveCommands.java").read_text()
    # Keep the receiver, executor, parser, grouping, freshness and result handling unchanged.
    for old, new in [("android.os.Handler", "Handler"), ("android.os.Looper", "Looper"),
                     ("android.os.SystemClock", "SystemClock"), ("com.ai.codex.phone.a11y.SkydiveDevice", "SkydiveDevice")]:
        original = "import " + old + ";"
        assert original in receiver
        receiver = receiver.replace(original, "import " + PKG + ".SkydiveReplay." + new + ";")
    (target / "SkydiveCommands.java").write_text(receiver)
    output = target / "classes"
    kotlin = [phone / "SkydiveTouch.kt"]
    extra = []
    if version == "54":
        kotlin.append(phone / "StrokePath.kt")
        extra.append(sky / "StrokeBatch.java")
    run(target, JAVA + ["-cp", os.environ["compiler"], "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-d", output,
                        "-classpath", f"{STD}:{SDK}", *kotlin], "kotlinc.log")
    run(target, ["javac", "-J-XX:ActiveProcessorCount=2", "--release", "17", "-proc:none", "-encoding", "UTF-8",
                 "-cp", f"{output}:{STD}:{SDK}", "-d", output, HERE / "SkydiveReplay.java",
                 "SkydiveCommands.java", chat / "transport/Protocol.java", *extra], "javac.log")
    dex = target / "commands.jar"
    run(target, JAVA + ["-cp", os.environ["d8"], "com.android.tools.r8.D8", "--min-api", "30", "--release",
                        "--lib", SDK, "--classpath", STD, "--output", dex, *sorted(output.rglob("*.class"))], "dex.log")
    dex.chmod(0o400)
    text = run(target, ["sh", HERE.parent / "art-termux.sh", "-cp", f"{dex}:{shared}",
                        PKG + ".SkydiveReplay"], "replay.log")
    rows = {line.split(",")[1]: [int(value) for value in line.split(",")[2:]]
            for line in text.splitlines() if line.startswith("trace,")}
    assert len(rows) == 16, text
    assert all(values[4] == (3 if key == "continued" else 1) for key, values in rows.items() if key != "continuous")
    return rows


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--old", type=Path, required=True, help="1.0.0.53")
    parser.add_argument("--current", type=Path, default=HERE.parents[2])
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if args.out.exists():
        parser.error("choose an unused output path")
    with tempfile.TemporaryDirectory(prefix="skydive-art-", dir=os.environ["TMPDIR"]) as tmp:
        work = Path(tmp).resolve()
        shared = work / "kotlin.jar"
        run(work, JAVA + ["-cp", os.environ["d8"], "com.android.tools.r8.D8", "--min-api", "30", "--release",
                          "--lib", SDK, "--output", shared, STD], "stdlib.log")
        shared.chmod(0o400)
        a = replay(args.old.resolve(), "53", work, shared)
        b = replay(args.current.resolve(), "54", work, shared)
        assert a.keys() == b.keys()
        assert all(a[name] == b[name] for name in ("long-press", "fling", "pinch"))
        assert a["line-512"][0] == 85 and b["line-512"][0] == 0
        assert b["line-2"] == b["line-1024"] and b["timed-512"][1] == 180
        assert b["anchor"][3] == 0 and b["continued"][3] == 2
        assert a["continuous"][4] == b["continuous"][4] == 22
        assert a["continuous"][0] == 210 and b["continuous"][0] == 32
        with args.out.open("x") as stream:
            writer = csv.writer(stream, lineterminator="\n")
            writer.writerow(["scenario", "version", "first_wait_ms", "planned_duration_ms",
                             "planned_points", "planned_paths", "receipts"])
            for name in a:
                print(name, a[name], "->", b[name])
                for version, data in [("1.0.0.53", a), ("1.0.0.54", b)]:
                    writer.writerow([name, version, *data[name]])


if __name__ == "__main__":
    main()
