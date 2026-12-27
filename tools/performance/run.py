#!/usr/bin/env python3
"""Paired benchmarks using production Java sources in two independent compilations."""
import argparse
import csv
import io
import json
import os
import re
import subprocess
import tempfile
import zipfile
import hashlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
JAVA_ROOT = Path("android/app/src/main/java")
PACKAGE = Path("com/ai/codex/nativechat")


def old_projection(source):
    """Use the complete original projector verbatim, excluding Android widget state."""
    original = (source / "MessageList.java").read_text()
    start = original.index("    private List<Timeline.Row> project(")
    end = original.index("    void update(", start)
    return """package com.ai.codex.nativechat;
import java.util.*;
final class ProjectionDriver {
    private Map<String, CommandSummary> groups = Map.of();
    private final Map<String, String> commandParents = new HashMap<>();
    private final Set<String> expanded = new HashSet<>();
    List<Timeline.Row> update(List<Timeline.Row> rows) { return project(rows); }
""" + original[start:end] + "}\n"


def old_runtime(source):
    """Extract the unchanged manifest parsing and hashing from the .51 runtime constructor."""
    runtime = (source / "TermuxRuntime.java").read_text()
    check = runtime[runtime.index("        if (manifestBytes.length >"):runtime.index("        // Prefer the legacy alias")]
    hash_line = next(line for line in runtime.splitlines() if "String hash = hex(" in line)
    prefix = next(line for line in runtime.splitlines() if "String SOURCE_ROOT =" in line)
    helper = runtime[runtime.index("    private static String hex("):]
    return """package com.ai.codex.termux;
import com.ai.codex.InputStreams;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.json.JSONObject;
public final class RuntimeProbe {
""" + prefix + """
    public static long read(File folder) {
        try (var input = new FileInputStream(new File(folder, "manifest.json"))) {
            String version;
            JSONObject manifest;
            byte[] manifestBytes = InputStreams.readAllBytes(input);
""" + check + hash_line + """
            return version.hashCode() * 31L + hash.hashCode();
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
""" + helper


def fixture(work):
    """64 turns, 5,120 irrelevant output events and 256 usage/timing records."""
    sessions = work / "logs" / "sessions"
    sessions.mkdir(parents=True)
    path = sessions / "rollout-synthetic-00000000-0000-0000-0000-000000000001.jsonl"
    with path.open("w") as dst:
        def write(kind, **fields):
            record = {"type": kind, "payload": fields}
            dst.write(json.dumps(record, separators=(",", ":"), ensure_ascii=False) + "\n")
        for i in range(64):
            name = f"turn-{i}"
            write("event_msg", type="task_started", turn_id=name, started_at=1700000000 + 10 * i)
            write("turn_context", turn_id=name, model="local-fixture")
            for j in range(80):
                write("response_item", type="output_text", output=f"测试 {j} " + "x" * 256)
            last = {"total_tokens": 100, "input_tokens": 80, "output_tokens": 20, "cached_input_tokens": 15}
            write("event_msg", type="token_count", info={"last_token_usage": last,
                  "total_token_usage": {k: v * (i + 1) for k, v in last.items()}})
            write("event_msg", type="task_complete", turn_id=name, completed_at=1700000003 + 10 * i)


def compile_variant(args, work, checkout):
    work.mkdir()
    sources = checkout / JAVA_ROOT
    target = sources / PACKAGE
    legacy = (target / "Timeline.java").is_file()
    classes = work / "classes"
    classes.mkdir()
    driver = (HERE / "ChatWorkloads.java").read_text()
    if legacy:
        # The only adaptations to the common workload are package names.
        driver = re.sub(r"import com\.ai\.codex\.nativechat\.\w+\.\w+;\n", "", driver)
        driver = driver.replace("nativechat.transport.Protocol.", "nativechat.Protocol.")
    projection = old_projection(target) if legacy else (HERE / "ProjectionDriver.java").read_text()
    usage = (HERE / "UsageProbe.java").read_text()
    if legacy:
        usage = usage.replace("package com.ai.codex.nativechat.usage;", "package com.ai.codex.nativechat;")
    runtime = old_runtime(target.parent / "termux") if legacy else (HERE / "RuntimeProbe.java").read_text()
    stream = (HERE / "StreamProbe.java").read_text()
    if legacy:
        original = (target / "BpsStream.java").read_text()
        line = original[original.index("    private static String line("):original.index("    JSONObject read(")]
        stream = stream.replace("import com.ai.codex.nativechat.transport.EventLines;",
                                "import java.io.*;\nimport com.ai.codex.nativechat.BpsGrant.Problem;")
        stream = stream.replace("    static ChatWorkloads.Batch prepare(", line + "    static ChatWorkloads.Batch prepare(")
        stream = stream.replace("new EventLines(stream, MAX_EVENT)",
                                "new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8), 16384)")
        stream = stream.replace("lines.next()", "line(lines)")
    (work / "StreamProbe.java").write_text(stream)
    engine = (HERE / "EngineProbe.java").read_text()
    if legacy:
        engine = engine.replace("nativechat.transport.Protocol.", "nativechat.Protocol.")
        engine = engine.replace("return chat.workspace.receive(message, foreground);",
                                "chat.workspace.receive(message); return true;")
    (work / "EngineProbe.java").write_text(engine)
    directory = (HERE / "DirectoryProbe.java").read_text()
    if legacy:
        directory = directory.replace("PickerOrder.DEFAULT.sort(entries);",
                                      "entries.sort(PickerOrder.DEFAULT.comparator());")
    (work / "DirectoryProbe.java").write_text(directory)
    (work / "RuntimeProbe.java").write_text(runtime)
    (work / "UsageProbe.java").write_text(usage)
    (work / "ChatWorkloads.java").write_text(driver)
    (work / "ProjectionDriver.java").write_text(projection)
    subprocess.run(["javac", "-J-XX:ActiveProcessorCount=3", "-encoding", "UTF-8", "-proc:none",
                    "--release", "17", "-cp", args.android_jar, "-sourcepath", sources, "-d", classes,
                    HERE / args.runtime / "Metrics.java", work / "ProjectionDriver.java",
                    work / "StreamProbe.java", work / "UsageProbe.java", work / "EngineProbe.java", work / "DirectoryProbe.java", work / "RuntimeProbe.java", work / "ChatWorkloads.java"], check=True)
    if args.runtime == "jvm":
        return ["java", "-XX:ActiveProcessorCount=2", "-Xms128m", "-Xmx384m", "-cp",
                os.pathsep.join(map(str, (classes, args.json_jar)))]
    dex = work / "bench.jar"
    subprocess.run(["java", "-XX:ActiveProcessorCount=3", "-Xmx512m", "-cp", args.d8_jar,
                    "com.android.tools.r8.D8", "--release", "--min-api", "30", "--lib", args.android_jar,
                    "--output", dex, *sorted(classes.rglob("*.class"))], check=True)
    dex.chmod(0o400)
    vm = ["sh", args.dalvikvm] if args.dalvikvm.endswith(".sh") else [args.dalvikvm]
    return [*vm, "-Xms128m", "-Xmx384m", "-cp", dex]


def measure(args, work, output):
    fixture(work)
    extra = []
    if args.apk:
        with zipfile.ZipFile(args.apk) as archive:
            for name in ("manifest.json", "identity.json"):
                (work / name).write_bytes(archive.read("assets/termux-runtime/" + name))
        manifest = (work / "manifest.json").read_bytes()
        identity = json.loads((work / "identity.json").read_bytes())
        if identity["manifestSha256"] != hashlib.sha256(manifest).hexdigest():
            raise ValueError("Different runtime inventories")
        extra.append(work)
    commands = {
        "before": compile_variant(args, work / "before", args.before.resolve()),
        "after": compile_variant(args, work / "after", args.after.resolve()),
    }
    reference = {}
    writer = None
    for run in range(args.runs):
        for variant in (list(commands) if run % 2 == 0 else list(reversed(commands))):
            pin = [] if args.cpu is None else ["taskset", "-c", str(args.cpu)]
            print(f"Running {variant} {run + 1}/{args.runs} on {args.runtime}", flush=True)
            result = subprocess.run([*pin, *commands[variant], "com.ai.codex.nativechat.ChatWorkloads",
                                     str(args.warmup), str(args.samples), work / "logs", *extra],
                                    check=True, text=True, stdout=subprocess.PIPE)
            data = csv.DictReader(io.StringIO(result.stdout))
            rows = list(data)
            if not rows or not data.fieldnames or "digest" not in data.fieldnames:
                raise ValueError("Missing benchmark rows")
            if writer is None:
                writer = csv.DictWriter(output, ["runtime", "variant", "run", *data.fieldnames])
                writer.writeheader()
            counts = {}
            for row in rows:
                key = row["scenario"], row["size"]
                counts[key] = counts.get(key, 0) + 1
                if reference.setdefault(key, row["digest"]) != row["digest"]:
                    raise ValueError(f"Different output at {key}")
                if int(row["wall_ns"]) < 1 or int(row["cpu_ns"]) < 1:
                    raise ValueError(f"Clock not supported at {key}")
                writer.writerow(dict(row, runtime=args.runtime, variant=variant, run=run))
            if set(counts) != set(reference) or set(counts.values()) != {args.samples}:
                raise ValueError("Unpaired workloads or missing samples")
            output.flush()


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--before", type=Path, required=True, help="unmodified 1.0.0.51 checkout")
    cli.add_argument("--after", type=Path, default=HERE.parents[1])
    cli.add_argument("--android-jar", type=Path, required=True)
    cli.add_argument("--runtime", choices=["jvm", "art"], default="jvm")
    cli.add_argument("--json-jar", type=Path, help="org.json for JVM execution")
    cli.add_argument("--d8-jar", type=Path, help="D8 compiler in Android SDK Build Tools")
    cli.add_argument("--dalvikvm", default="dalvikvm")
    cli.add_argument("--runs", type=int, default=2)
    cli.add_argument("--warmup", type=int, default=6)
    cli.add_argument("--samples", type=int, default=9)
    cli.add_argument("--apk", type=Path, help="Also measure startup identity using this .52 APK")
    cli.add_argument("--cpu", type=int)
    cli.add_argument("--output", type=Path, required=True)
    args = cli.parse_args()
    if min(args.runs, args.samples) < 1 or args.warmup < 0:
        cli.error("runs and samples must be positive, warmup must be non-negative")
    if args.runtime == "art" and not args.d8_jar:
        cli.error("ART needs --d8-jar")
    if args.runtime == "jvm" and not args.json_jar:
        cli.error("JVM needs --json-jar")
    with tempfile.TemporaryDirectory() as temp, args.output.open("x", newline="") as output:
        measure(args, Path(temp), output)


if __name__ == "__main__":
    main()
