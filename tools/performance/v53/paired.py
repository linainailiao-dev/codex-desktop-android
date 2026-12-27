"""Adjacent Java and Kotlin runs in one ART process. Run after run.py to reuse both tested Dex jars."""
from run import HERE, JAVA, argparse, csv, os, Path, call

parser = argparse.ArgumentParser()
parser.add_argument("--work", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--cpu", default="3")
args = parser.parse_args()
work = args.work.resolve()
if not (work / ".codex-art-v53").is_file() or not (work / "shared.jar").is_file():
    parser.error("Run run.py first")
sdk, d8 = os.environ["sdk"], os.environ["d8"]
runner = work / "paired.jar"
runner.unlink(missing_ok=True)
call(["javac", "-J-XX:ActiveProcessorCount=2", "-proc:none", "--release", "17", "-encoding", "UTF-8",
      "-classpath", sdk, "-d", work, HERE / "Paired.java"], work, "paired-compile.log")
call(JAVA + ["-cp", d8, "com.android.tools.r8.D8", "--release", "--min-api", "30", "--lib", sdk,
             "--output", runner, work / "Paired.class"], work, "paired-d8.log")
runner.chmod(0o400)
with args.out.open("x") as out:
    rows = csv.writer(out, lineterminator="\n")
    rows.writerow("round,order,variant,case,sample,repeat,wall_ns,cpu_ns,allocated_bytes,checksum".split(","))
    for phase, variants in enumerate([("53", "kt"), ("kt", "53")]):
        result = call(["taskset", "-c", args.cpu, "sh", HERE.parent / "art-termux.sh",
                       "-Xms128m", "-Xmx384m", "-cp", f"{runner}:{work}/shared.jar", "Paired",
                       *(work / variant / "case.jar" for variant in variants), phase], work, f"paired-{phase}.log")
        data = [line.split(",")[1:] for line in result.splitlines() if line.startswith("pair,")]
        assert len(data) == 360
        rows.writerows(data)
        print(phase, len(data), "paired samples", flush=True)
