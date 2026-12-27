"""Run three builds on one Android core, never using the installed app or its data."""
import argparse
import csv
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess

HERE = Path(__file__).resolve().parent
MAIN = Path("android/app/src/main/java")
CHAT = Path("com/ai/codex/nativechat")
ORDER = [
    ("52", "53", "kt"), ("53", "kt", "52"), ("kt", "52", "53"),
    ("kt", "53", "52"), ("53", "52", "kt"), ("52", "kt", "53"),
]
JAVA = ["java", "-XX:ActiveProcessorCount=3", "-Xmx768m", "-Djava.io.tmpdir=" + os.environ["TMPDIR"]]


def call(cmd, cwd, log):
    with (cwd / log).open("w") as out:
        r = subprocess.run(list(map(str, cmd)), cwd=cwd, stdout=out, stderr=subprocess.STDOUT)
    data = (cwd / log).read_text(errors="replace")
    if r.returncode:
        raise SystemExit(str(cwd / log) + "\n" + data[:1800])
    return data


def adapter(root, legacy):
    template = (HERE / "Variant.java.in").read_text()
    text = re.sub(r" *// @old\n(.*?) *// @new\n(.*?) *// @end\n",
                  lambda m: m[1 if legacy else 2], template, flags=re.S)
    if legacy:
        # Lift the .52 pure computation verbatim. Omit the URI read, UI calls, syntax and Canvas.
        source = (root / MAIN / CHAT / "files/ViewerSource.java").read_text()
        locator = source[source.index("int lines = 1, width = 0;"):source.index("Styles styles = ViewerSyntax.")]
        panel = (root / MAIN / CHAT / "FilePanel.java").read_text()
        mark = panel[panel.index("styles.lineStyles = null;"):panel.index("editor.setStyles(styles);")]
        text = text.replace("/* PREVIOUS_LOCATOR */", locator).replace(
            "/* PREVIOUS_MARK */", mark.replace("ui.dark", "false"))
    return text


def old_markdown(root):
    # Extract only the .52 formatting code. Use the same platform span factory for both versions.
    s = (root / MAIN / CHAT / "ChatMarkdown.java").read_text()
    imports = (root / MAIN / CHAT / "ChatMarkdown.java").read_text().split("/**", 1)[0]
    imports = imports.replace("package com.ai.codex.nativechat;", "package com.ai.codex.nativechat.markdown;")
    renderer = s[s.index("    CharSequence render("):s.index("    private final class WebLink")]
    renderer += s[s.index("    private void mono("):]
    return (imports + "public final class MarkdownRenderer {\n"
            + s[s.index("    private static final Pattern TOKEN"):s.index("    private final ChatStyle ui;")]
            + """    public interface Links { ClickableSpan create(Uri uri, boolean fromAgent); }
    private final int surface;
    private final Links links;
    public MarkdownRenderer(int color, Links factory) { surface = color; links = factory; }
    public """ + renderer.strip().replace("new WebLink(", "links.create(").replace("ui.surface", "surface"))


def compile_all(args):
    sdk, sora, std, d8, compiler = (os.environ[n] for n in ("sdk", "sora", "standard", "d8", "compiler"))
    dex = JAVA + ["-cp", d8, "com.android.tools.r8.D8", "--release", "--min-api", "30", "--lib", sdk]
    shared = args.work / "shared.jar"
    libhash = hashlib.sha256(b"".join(Path(p).read_bytes() for p in (sdk, d8, sora, std))).hexdigest()
    stamp = args.work / "libraries.sha256"
    if not shared.exists() or not stamp.exists() or stamp.read_text() != libhash:
        shared.unlink(missing_ok=True)
        call(dex + ["--output", shared, sora, std], args.work, "shared.log")
        shared.chmod(0o400)
        stamp.write_text(libhash)
    for name in ORDER[0]:
        root = args.old if name == "52" else args.current
        work = args.work / name
        work.mkdir(exist_ok=True)
        classes = work / "classes"
        if classes.exists():
            shutil.rmtree(classes)
        classes.mkdir()
        if name == "kt":
            shutil.copytree(args.work / "53/classes", classes, dirs_exist_ok=True)
            for family in ("transport/EventLines", "timeline/StreamingText"):
                for f in (classes / CHAT).glob(family + "*.class"):
                    f.unlink()
            call(JAVA + ["-cp", compiler, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib",
                         "-no-reflect", "-jvm-target", "17", "-classpath", std, "-d", classes,
                         *sorted((HERE / "kotlin").glob("*.kt"))], work, "kotlin.log")
        else:
            (work / "Variant.java").write_text(adapter(root, name == "52"))
            extra = []
            if name == "52":
                source = work / "MarkdownRenderer.java"
                source.write_text(old_markdown(root))
                extra.append(source)
            call(["javac", "-J-XX:ActiveProcessorCount=3", "-proc:none", "--release", "17", "-encoding",
                  "UTF-8", "-classpath", ":".join([sdk, sora, std]), "-sourcepath", root / MAIN,
                  "-d", classes, HERE / "Workloads.java", HERE / "Equivalence.java",
                  HERE / "BackgroundProbe.java", work / "Variant.java", *extra], work, "compile.log")
        jar = work / "case.jar"
        jar.unlink(missing_ok=True)
        call(dex + ["--classpath", sora, "--classpath", std, "--output", jar,
                    *sorted(classes.rglob("*.class"))], work, "dex.log")
        jar.chmod(0o400)
        print("compiled", name, flush=True)


def verify(args):
    previous = None
    for name in ORDER[0]:
        folder = args.work / name
        result = call(["taskset", "-c", args.cpu, "sh", HERE.parent / "art-termux.sh",
                       "-Xms128m", "-Xmx384m", "-cp", f"{folder}/case.jar:{args.work}/shared.jar",
                       "com.ai.codex.nativechat.files.Equivalence"], folder, "equivalence.log")
        values = [row for row in result.splitlines() if row.startswith("checked,")]
        assert len(values) == 4
        if previous is not None and previous != values:
            raise SystemExit("non-equivalent output " + name + ": " + str(set(previous) ^ set(values)))
        previous = values
        print(name, "output checks passed", flush=True)


def run(args):
    checks = {}
    with args.out.open("x") as out:
        rows = csv.writer(out, lineterminator="\n")
        rows.writerow("round,order,variant,case,sample,repeat,wall_ns,cpu_ns,allocated_bytes,checksum".split(","))
        for i in range(args.rounds):
            for j, name in enumerate(ORDER[i % len(ORDER)]):
                folder = args.work / name
                result = call(["taskset", "-c", args.cpu, "sh", HERE.parent / "art-termux.sh",
                               "-Xms128m", "-Xmx384m", "-cp", f"{folder}/case.jar:{args.work}/shared.jar",
                               "com.ai.codex.nativechat.files.Workloads", args.warmup, args.samples,
                               "language" if name == "kt" else "full"], folder, f"run-{i}.log")
                if name != "kt":
                    expected = 257 if name == "52" else 1
                    assert f"publication-requests,{expected}\n" in result, (name, "publication count")
                count = 0
                for line in result.splitlines():
                    if not line.startswith("result,"):
                        continue
                    _, scenario, *fields = line.split(",")
                    if checks.setdefault(scenario, fields[-1]) != fields[-1]:
                        raise SystemExit(f"checksum changed: {scenario}")
                    rows.writerow([i, j, name, scenario, *fields])
                    count += 1
                assert count == args.samples * (6 if name == "kt" else 17), (name, count)
                out.flush()
                print(i, j, name, count, "samples", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--old", type=Path, required=True)
    parser.add_argument("--current", type=Path, default=HERE.parents[2])
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--cpu", default="3")
    parser.add_argument("--rounds", type=int, default=6)
    parser.add_argument("--warmup", type=int, default=10)
    parser.add_argument("--samples", type=int, default=11)
    parser.add_argument("--skip-build", action="store_true")
    args = parser.parse_args()
    args.old, args.current, args.work = args.old.resolve(), args.current.resolve(), args.work.resolve()
    args.work.mkdir(parents=True, exist_ok=True)
    marker = args.work / ".codex-art-v53"
    if not marker.is_file():
        if any(args.work.iterdir()):
            parser.error("Use an empty, dedicated working directory")
        marker.touch()
    if args.rounds > 0 and args.out.exists():
        parser.error("Use a new CSV output path")
    for folder in ORDER[0]:
        if (args.work / folder).is_symlink():
            parser.error("Variant work directories cannot be symbolic links")
    if not args.skip_build:
        compile_all(args)
    verify(args)
    if args.rounds > 0:
        run(args)
