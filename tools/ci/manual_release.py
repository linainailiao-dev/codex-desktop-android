"""Manual hosted release stages; never read a phone or a maintainer's profile.

All selected versions and input hashes are frozen before packaging. The native
baseline is binary reuse. The backend uses pinned Termux packages; Debian hosts the desktop.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import sys
import tarfile
import urllib.parse
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / "work/manual-release"
REPOSITORY = "https://persistent.oaistatic.com/codex-app-prod/linux/deb/"
SIGNER = "3BFA0E4AE8B8CC16A2D9BA684A3B4A566C4660E4"
TARGET = "aarch64-unknown-linux-gnu"


def module(name, relative):
    spec = importlib.util.spec_from_file_location(name, ROOT / relative)
    value = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(value)
    return value


def digest(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def state():
    return json.loads((WORK / "plan.json").read_text(encoding="utf-8"))


def run(argv, *, cwd=ROOT, env=None, input=None):
    return subprocess.check_output(list(map(str, argv)), cwd=cwd, env=env,
                                   input=input, text=True).strip()


def command(label, argv, *, cwd=ROOT, env=None, input=None):
    """Stream logs, retaining failures without printing command environment values."""
    logs = WORK / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    print(f"::group::{label}", flush=True)
    with (logs / (label + ".log")).open("w", encoding="utf-8") as log:
        process = subprocess.Popen(list(map(str, argv)), cwd=cwd, env=env, text=True,
            stdin=subprocess.PIPE if input is not None else subprocess.DEVNULL,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, errors="replace")
        if input is not None:
            process.stdin.write(input)
            process.stdin.close()
        for line in process.stdout:
            print(line, end="", flush=True)
            log.write(line)
        process.stdout.close()
        code = process.wait()
    print("::endgroup::", flush=True)
    if code:
        raise RuntimeError(f"{label} failed ({code}); see work/manual-release/logs/{label}.log")
    return (logs / (label + ".log")).read_text(encoding="utf-8")


def fetch(url, destination, *, expected=None, limit=2 * 1024**3):
    """HTTPS only; large payloads are hashed as streams and never loaded in RAM."""
    if urllib.parse.urlsplit(url).scheme != "https":
        raise ValueError("Only HTTPS build inputs are allowed")
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = destination.with_name(destination.name + ".part")
    request = urllib.request.Request(url, headers={"User-Agent": "codex-android-manual-build"})
    count, sha = 0, hashlib.sha256()
    with urllib.request.urlopen(request, timeout=120) as response, temporary.open("xb") as output:
        if urllib.parse.urlsplit(response.url).scheme != "https":
            raise ValueError("Build input redirected away from HTTPS")
        while block := response.read(1024 * 1024):
            count += len(block)
            if count > limit:
                raise ValueError("Build input exceeds its size bound")
            sha.update(block)
            output.write(block)
    if expected is not None and sha.hexdigest() != expected:
        raise ValueError("Build input SHA-256 differs: " + destination.name)
    temporary.rename(destination)
    return {"sha256": sha.hexdigest(), "bytes": count}





def prepare_workspace():
    for path in (WORK, ROOT / "downloads"):
        path.mkdir(parents=True, exist_ok=True)
        if not os.access(path, os.W_OK | os.X_OK):
            raise RuntimeError("Build output is not writable: " + str(path))


def plan():
    if (WORK / "plan.json").exists():
        raise FileExistsError("Use a fresh checkout for another release attempt")
    prepare_workspace()
    version = module("release_version", "tools/termux/version.py").read(ROOT / "version.properties")
    supplied = os.environ.get("INPUT_VERSION_CODE", "").strip()
    code = int(supplied or version["versionCode"])
    if not version["versionCode"] <= code <= 2100000000:
        raise ValueError("versionCode must be at least the source versionCode")
    desktop = os.environ.get("INPUT_DESKTOP_VERSION", "latest").strip() or "latest"
    if desktop != "latest" and not re.fullmatch(r"[0-9][A-Za-z0-9.+:~\-]*", desktop):
        raise ValueError("Invalid desktop version")
    name = version["versionName"]
    tag = os.environ.get("INPUT_RELEASE_TAG", "").strip() or "v" + name
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._\-]{0,99}", tag):
        raise ValueError("Invalid release tag")
    lock = ROOT / "runtime/termux/packages.lock.json"
    packages = json.loads(lock.read_text())["packages"]
    backend = next(p["Version"] for p in packages if p["Package"] == "codex")
    baseline = json.loads((ROOT / "config/android/native-baseline.json").read_text())
    if (baseline.get("schema") != "codex.ci-native-baseline.v1"
            or not re.fullmatch(r"[0-9a-f]{64}", baseline.get("sha256", ""))
            or not re.fullmatch(r"[0-9a-f]{64}", baseline.get("certificateSha256", ""))):
        raise ValueError("Invalid native baseline descriptor")
    # The upstream certificate authenticates the JNI inputs only. This app has its own key.
    signing = (ROOT / "config/android/signing-certificate.sha256").read_text().strip()
    if not re.fullmatch(r"[0-9a-f]{64}", signing):
        raise ValueError("Invalid APK signing certificate SHA-256")
    save(WORK / "plan.json", {"termux": {"version": backend, "packageLockSha256": digest(lock)},
        "applicationId": "com.ai.ncode", "signingCertificateSha256": signing,
        "desktopSelector": desktop, "versionCode": code, "versionName": name, "releaseTag": tag,
        "nativeBaseline": baseline, "nativeRebuilt": False, "deviceQualified": False,
        "sourceCommit": os.environ.get("GITHUB_SHA") or run(["git", "rev-parse", "HEAD"])})
    if os.environ.get("GITHUB_OUTPUT"):
        with Path(os.environ["GITHUB_OUTPUT"]).open("a") as stream:
            stream.write(f"release_tag={tag}\nversion_code={code}\n")
    print(json.dumps(state(), indent=2))


def key_from_package(package, destination):
    """The downloaded key is trusted only after its existing pinned fingerprint matches."""
    raw = subprocess.check_output(["dpkg-deb", "--ctrl-tarfile", str(package)])
    if len(raw) > 8 * 1024**2:
        raise ValueError("Official package control exceeds its bound")
    candidates = []
    with tarfile.open(fileobj=io.BytesIO(raw)) as archive:
        for entry in archive:
            if not entry.isfile() or entry.size > 4 * 1024**2:
                continue
            data = archive.extractfile(entry).read()
            candidates += re.findall(br"-----BEGIN PGP PUBLIC KEY BLOCK-----.*?-----END PGP PUBLIC KEY BLOCK-----", data, re.S)
            for encoded in re.findall(br"(?:[A-Za-z0-9+/=]{40,}\s*){3,}", data):
                try:
                    decoded = base64.b64decode(b"".join(encoded.split()), validate=True)
                except ValueError:
                    continue
                if decoded and (decoded[0] & 0x80 or b"-----BEGIN PGP PUBLIC KEY BLOCK-----" in decoded):
                    candidates.append(decoded)
    gpg_home = WORK / "gpg"
    gpg_home.mkdir(mode=0o700, exist_ok=True)
    for candidate in candidates:
        armored = WORK / "repository-key.asc"
        armored.write_bytes(candidate)
        try:
            listing = run(["gpg", "--homedir", gpg_home, "--batch", "--with-colons", "--show-keys", armored])
        except subprocess.CalledProcessError:
            continue
        fingerprints = [line.split(":")[9] for line in listing.splitlines() if line.startswith("fpr:")]
        if fingerprints and fingerprints[0] == SIGNER:
            if b"-----BEGIN PGP PUBLIC KEY BLOCK-----" in candidate:
                subprocess.run(["gpg", "--homedir", str(gpg_home), "--batch", "--yes", "--dearmor",
                                "--output", str(destination), str(armored)], check=True)
            else:
                destination.write_bytes(candidate)
            return
    raise ValueError("Official package does not contain the expected repository signing key")


def select_client(index, selector):
    sys.path.insert(0, str(ROOT / "tools/install"))
    import official_client_package as client
    records = [client.deb822(row) for row in index.split(b"\n\n") if row.strip()]
    records = [row for row in records if row.get("package") == "chatgpt" and row.get("architecture") == "arm64"]
    if selector != "latest":
        records = [row for row in records if row.get("version") == selector]
    if not records:
        raise ValueError("Requested desktop version is not in the signed official ARM64 index")
    selected = records[0]
    for row in records[1:]:
        if subprocess.run(["dpkg", "--compare-versions", row["version"], "gt", selected["version"]]).returncode == 0:
            selected = row
    name = selected["filename"]
    if (PurePosixPath(name).is_absolute() or ".." in PurePosixPath(name).parts or "\\" in name
            or ":" in name or str(PurePosixPath(name)) != name):
        raise ValueError("Noncanonical package path in the signed index")
    return selected


def acquire_client():
    value = state()
    upstream = WORK / "official-client"
    upstream.mkdir()
    # The latest package supplies a public key, not executable build scripts.
    # Its payload is admitted only after the signed index authenticates it.
    bootstrap = upstream / "latest.deb"
    fetch(REPOSITORY + "latest/chatgpt_arm64.deb", bootstrap, limit=1024**3)
    key_from_package(bootstrap, upstream / "repository-key.gpg")
    fetch(REPOSITORY + "dists/stable/InRelease", upstream / "InRelease", limit=4 * 1024**2)
    verification = run(["gpgv", "--status-fd", "1", "--keyring", upstream / "repository-key.gpg", upstream / "InRelease"])
    if f"[GNUPG:] VALIDSIG {SIGNER} " not in verification:
        raise ValueError("Unexpected official repository signer")
    fetch(REPOSITORY + "dists/stable/main/binary-arm64/Packages", upstream / "Packages.arm64", limit=16 * 1024**2)
    index = (upstream / "Packages.arm64").read_bytes()
    binding = [hashlib.sha256(index).hexdigest(), str(len(index)), "main/binary-arm64/Packages"]
    signed = (upstream / "InRelease").read_text().split("SHA256:\n", 1)[1].split("SHA512:", 1)[0]
    if not any(line.split() == binding for line in signed.splitlines()):
        raise ValueError("ARM64 index does not match the official repository signature")
    selected = select_client(index, value["desktopSelector"])
    package = upstream / PurePosixPath(selected["filename"]).name
    if digest(bootstrap) == selected["sha256"]:
        bootstrap.rename(package)
    else:
        fetch(urllib.parse.urljoin(REPOSITORY, selected["filename"]), package, expected=selected["sha256"], limit=int(selected["size"]))
        bootstrap.unlink()
    if package.stat().st_size != int(selected["size"]):
        raise ValueError("Official desktop package size differs")
    value["desktopVersion"] = selected["version"]
    save(WORK / "plan.json", value)
    # Reject an unsupported ASAR before the expensive Debian/Mesa builds.
    command("client-extract", ["dpkg-deb", "--extract", package, WORK / "client-check"])
    command("client-adapter", [sys.executable, "-B", ROOT / "tools/runtime/install-workspace-provider.py",
        "--asar", WORK / "client-check/usr/lib/chatgpt/resources/app.asar", "--state", WORK / "client-adapter", "--check"])
    print("Authenticated desktop version: " + selected["version"])


def base():
    output = command("debian-base", ["sudo", "env", "CODEX_APT_FORCE_IPV4=1", sys.executable, "-B",
                                    ROOT / "tools/install/build_rootfs.py", "build"])
    result = json.loads(output.splitlines()[-1])
    value = state()
    value["baseArchive"] = str(Path(result["output"]) / "debian-13-arm64-rootfs.tar.gz")
    value["baseSha256"] = result["sha256"]
    value["baseBuildDirectory"] = result["buildDirectory"]
    save(WORK / "plan.json", value)


def gpu():
    command("mesa", ["sudo", "env", "CODEX_MESA_JOBS=2", "bash", ROOT / "tools/gpu/build-mesa.sh"])
    archives = list((ROOT / "downloads/gpu").glob("codex-mesa-*-arm64.tar.gz"))
    if len(archives) != 1:
        raise ValueError("Expected exactly one Mesa release archive")
    value = state()
    value.update(gpuArchive=str(archives[0]), gpuSha256=digest(archives[0]))
    save(WORK / "plan.json", value)














def image():
    value = state()
    command("phone-image", ["sudo", sys.executable, "-B", ROOT / "tools/install/build-phone-image.py",
        "--base", value["baseArchive"], "--base-sha256", value["baseSha256"], "--gpu", value["gpuArchive"],
        "--gpu-sha256", value["gpuSha256"], "--official-input", WORK / "official-client",
        "--client-version", value["desktopVersion"], "--output", WORK / "phone-image", "--embed-archive"])
    command("image-owner", ["sudo", "chown", "-R", f"{os.getuid()}:{os.getgid()}", WORK / "phone-image"])


def acquire_native_baseline():
    value = state()
    baseline = value["nativeBaseline"]
    apk = WORK / "native-baseline.apk"
    if apk.exists():
        if digest(apk) != baseline["sha256"]:
            raise ValueError("Previously downloaded native baseline SHA-256 differs")
    else:
        fetch(baseline["url"], apk, expected=baseline["sha256"])
    print("Native baseline download verified", flush=True)
    return apk


def recover_native():
    baseline = state()["nativeBaseline"]
    apk = acquire_native_baseline()
    sdk = Path(os.environ["ANDROID_HOME"])
    command("recover-native", [sys.executable, "-B", ROOT / "tools/workstation/recover-apk-inputs.py",
        "--apk", apk, "--apk-sha256", baseline["sha256"], "--cert-sha256", baseline["certificateSha256"],
        "--java", Path(os.environ["JAVA_HOME"]) / "bin/java", "--apksigner-jar", sdk / "build-tools/36.0.0/lib/apksigner.jar",
        "--output", WORK / "native"])


def apk():
    value = state()
    native = WORK / "native"
    builder = ROOT / "tools/termux/build_apk.py"
    sdk = Path(os.environ["ANDROID_HOME"])
    # Only this signing stage sees the encrypted repository secret. Do not use
    # set -x, put passwords in argv, or include the key in any upload directory.
    encoded = os.environ.get("CODEX_KEYSTORE_BASE64", "")
    if not encoded:
        raise ValueError("Configure the CODEX_KEYSTORE_BASE64 repository secret before running a release")
    key = Path(os.environ.get("RUNNER_TEMP", WORK / "private")) / "codex-release.keystore"
    key.parent.mkdir(parents=True, exist_ok=True)
    env = dict(os.environ, CODEX_SIGNING_KEYSTORE=str(key),
               CODEX_SIGNING_CERT_SHA256=value["signingCertificateSha256"])
    stream = key.open("xb")
    try:
        with stream:
            os.chmod(key, 0o600)
            stream.write(base64.b64decode(encoded, validate=True))
        command("apk-build", [sys.executable, "-B", builder,
            "--runtime-jni", native / "runtime", "--x11-jni", native / "x11",
            "--termux-assets", WORK / "termux-assets", "--desktop-assets", WORK / "phone-image/assets",
            "--phone-image-assets", WORK / "phone-image/assets", "--native-full", "--variant", "release",
            "--sdk", sdk, "--gradle", shutil.which("gradle"), "--output", WORK / "candidate",
            "--certificate-sha256", value["signingCertificateSha256"],
            "--version-code", str(value["versionCode"]), "--version-name", value["versionName"]], env=env)
    finally:
        key.unlink(missing_ok=True)
    report = json.loads((WORK / "candidate/build-report.json").read_text())
    if (report["applicationId"] != value["applicationId"] or report["variant"] != "release"
            or report["debuggable"] is not False or report["full"] is not True or report["nativeFull"] is not True
            or report["versionName"] != value["versionName"] or report["versionCode"] != value["versionCode"]
            or report["certificateSha256"] != value["signingCertificateSha256"]):
        raise ValueError("Output APK identity differs from the release plan")
    artifact = Path(report["apk"])
    if not report["success"] or artifact.stat().st_size >= 2 * 1024**3:
        raise ValueError("Full APK failed verification or exceeds the Release size limit")
    release = WORK / "release"
    release.mkdir()
    destination = release / f"Codex-Native-{value['releaseTag']}-arm64-release-native-full.apk"
    shutil.copyfile(artifact, destination)
    value.update(apk=destination.name, apkSha256=digest(destination), apkBytes=destination.stat().st_size,
        variant=report["variant"], debuggable=report["debuggable"], nativeFull=True, firstInstallTested=False,
        description=(ROOT / "config/android/release-notes.txt").read_text(encoding="utf-8").strip())
    save(release / "build-info.json", value)
    (release / "SHA256SUMS").write_text(value["apkSha256"] + "  " + destination.name + "\n")
    print(json.dumps({"apk": destination.name, "sha256": value["apkSha256"], "bytes": value["apkBytes"]}))


def upload_release_asset(repository, release_id, path):
    """Stream one public output to its owned draft ID without loading it in RAM."""
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *args, **kwargs):
            return None
    endpoint = f"https://uploads.github.com/repos/{repository}/releases/{release_id}/assets?"
    endpoint += urllib.parse.urlencode({"name": path.name})
    with path.open("rb") as stream:
        request = urllib.request.Request(endpoint, data=stream, method="POST", headers={
            "Authorization": "Bearer " + os.environ["GH_TOKEN"], "Accept": "application/vnd.github+json",
            "User-Agent": "codex-android-manual-build", "Content-Type": "application/octet-stream",
            "Content-Length": str(path.stat().st_size)})
        with urllib.request.build_opener(NoRedirect()).open(request, timeout=120) as response:
            return json.load(response)


def publication_summary(result, value):
    print(result["html_url"])
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a") as stream:
            tag = value["releaseTag"]
            stream.write(f"[Download {tag}]({result['html_url']})\n\n"
                f"Native Android Release with Termux backend {value['termux']['version']}. No desktop image included.\n\n"
                "Native libraries reused from the verified baseline; fresh-device installation still requires validation.\n")


def publish():
    value = json.loads((WORK / "release/build-info.json").read_text())
    env = os.environ
    if env.get("GITHUB_EVENT_NAME") != "workflow_dispatch":
        raise RuntimeError("Releases can only be published from an explicitly dispatched workflow")
    if (value.get("variant") != "release" or value.get("debuggable") is not False
            or value.get("nativeFull") is not True):
        raise ValueError("Public APK must be a non-debuggable native full release")
    repository, tag = env["GITHUB_REPOSITORY"], value["releaseTag"]
    files = [WORK / "release" / name for name in (value["apk"], "build-info.json", "SHA256SUMS")]
    expected = {path.name: {"size": path.stat().st_size, "digest": "sha256:" + digest(path)} for path in files}
    if expected[value["apk"]] != {"size": value["apkBytes"], "digest": "sha256:" + value["apkSha256"]}:
        raise ValueError("Verified APK differs before publication")
    description = (ROOT / "config/android/release-notes.txt").read_text(encoding="utf-8").strip()
    if description != value["description"]:
        raise ValueError("Configured Release notes differ from the APK build record")
    marker = "<!-- codex-manual-release:" + json.dumps({"runId": env["GITHUB_RUN_ID"],
        "sourceCommit": value["sourceCommit"], "apkSha256": value["apkSha256"]}, sort_keys=True) + " -->"

    def lookup():
        rows = json.loads(run(["gh", "api", f"repos/{repository}/releases?per_page=100"]))
        matches = [item for item in rows if item["tag_name"] == tag]
        if len(matches) > 1:
            raise ValueError("Ambiguous Release identity")
        return matches[0] if matches else None

    def assets_match(metadata):
        assets = metadata["assets"]
        return (len(assets) == len(expected) and {item["name"] for item in assets} == set(expected)
                and all({"size": item.get("size"), "digest": item.get("digest")} == expected[item["name"]]
                        for item in assets))

    metadata = lookup()
    if metadata and not metadata["draft"]:
        if (metadata["target_commitish"] != value["sourceCommit"] or not assets_match(metadata)
                or (metadata.get("body") or "").strip() != description):
            raise FileExistsError("An existing published Release is preserved; select a new tag")
        publication_summary(metadata, value)
        return
    if metadata is None:
        probe = subprocess.run(["gh", "api", f"repos/{repository}/git/ref/tags/{tag}"],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if probe.returncode == 0:
            raise FileExistsError("An existing tag is preserved; select a new tag")
        notes = WORK / "draft-notes.txt"
        notes.write_text(description + "\n\n" + marker + "\n", encoding="utf-8")
        command("release-create", ["gh", "release", "create", tag, "--repo", repository,
            "--target", value["sourceCommit"], "--title", "Codex Android " + tag,
            "--notes-file", notes, "--draft"])
        metadata = lookup()
        if metadata is None:
            raise ValueError("Could not identify the new draft; refusing publication")
    if (not metadata["draft"] or metadata["target_commitish"] != value["sourceCommit"]
            or marker not in (metadata.get("body") or "")):
        raise FileExistsError("An existing draft is not owned by this build; it was preserved")
    assets = {item["name"]: item for item in metadata["assets"]}
    if len(assets) != len(metadata["assets"]) or not set(assets).issubset(expected):
        raise ValueError("Unexpected draft assets; refusing publication")
    for path in files:
        existing = assets.get(path.name)
        if existing and {"size": existing.get("size"), "digest": existing.get("digest")} == expected[path.name]:
            continue
        if existing:
            command("release-remove-incomplete-asset", ["gh", "api", "--method", "DELETE",
                    f"repos/{repository}/releases/assets/{existing['id']}"])
        uploaded = upload_release_asset(repository, metadata["id"], path)
        if {"size": uploaded.get("size"), "digest": uploaded.get("digest")} != expected[path.name]:
            raise ValueError("Uploaded file digest/size differs; release remains draft")
    metadata = json.loads(run(["gh", "api", f"repos/{repository}/releases/{metadata['id']}"]))
    if not assets_match(metadata):
        raise ValueError("Uploaded asset inventory differs; release remains draft")
    publication = WORK / "publish-release.json"
    save(publication, {"draft": False, "body": description})
    result = json.loads(command("release-publish", ["gh", "api", "--method", "PATCH",
        f"repos/{repository}/releases/{metadata['id']}", "--input", publication]))
    if result["draft"] or (result["body"] or "").strip() != description:
        raise ValueError("Published Release description/state differs")
    publication_summary(result, value)


def termux():
    lock = ROOT / "runtime/termux/packages.lock.json"
    if digest(lock) != state()["termux"]["packageLockSha256"]:
        raise ValueError("Termux package lock changed after planning")
    command("termux-download", [sys.executable, "-B", ROOT / "tools/termux/download_runtime.py",
        "--lock", lock, "--cache", WORK / "termux-debs"])
    command("termux-package", [sys.executable, "-B", ROOT / "tools/termux/package_runtime.py",
        "--lock", lock, "--cache", WORK / "termux-debs", "--output", WORK / "termux-assets"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    stages = {"plan": plan, "client": acquire_client, "baseline": acquire_native_baseline, "base": base,
        "gpu": gpu, "termux": termux, "image": image, "native": recover_native, "apk": apk, "publish": publish}
    parser.add_argument("stage", choices=stages)
    stages[parser.parse_args().stage]()
