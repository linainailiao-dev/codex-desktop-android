"""Reject an incomplete public source export without building or contacting a device.

Checks build modules, named APK source inputs, guest integration inputs and
Termux runtime integration. Generated native libraries, client binaries and device
qualification evidence are deliberately separate build inputs, not source.
"""
import ast
import hashlib
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
REQUIRED = (
    "android/app/build.gradle",
    "version.properties",
    "runtime/termux/packages.lock.json",
    "tools/termux/package_runtime.py",
    "tools/termux/relocate_packages.py",
    "tools/termux/cli_bridge.py",
    "tools/termux/linker_compat.c",
    "android/app/src/main/java/com/ai/codex/termux/TermuxRuntime.java",
    "android/app/src/main/java/com/ai/codex/termux/RuntimeIdentity.java",
    "android/app/src/main/java/com/ai/codex/termux/SharedGitEnvironment.java",
    "android/app/src/main/java/com/ai/codex/termux/TermuxCliBridge.java",
    "android/app/src/main/AndroidManifest.xml",
    "android/app/src/main/res/values/codex_display.xml",
    "android/app/src/main/res/values/codex_accessibility.xml",
    "android/app/src/main/res/values/codex_android_tools.xml",
    "android/app/src/main/res/xml/codex_shortcuts.xml",
    "android/app/src/main/res/drawable/ic_chat_native.xml",
    "android/app/src/main/res/drawable/ic_chat_sidebar.xml",
    "android/app/src/main/res/drawable/ic_chat_agents.xml",
    "android/app/src/main/res/drawable/ic_source_file.xml",
    "android/app/src/main/res/drawable/ic_chat_prediction.xml",
    "android/app/src/main/assets/licenses/sora-editor-0.24.4.txt",
    "android/app/src/main/res/drawable/ic_workbench_expand.xml",
    "android/app/src/main/res/drawable/ic_workbench_restore.xml",
    "android/app/src/main/res/xml/workbench_network.xml",
    "android/app/src/main/assets/workbench/terminal.html",
    "android/app/src/main/assets/workbench/xterm.css",
    "android/app/src/main/assets/workbench/xterm.js",
    "android/app/src/main/assets/workbench/addon-fit.js",
    "android/app/src/main/assets/workbench/LICENSE-xterm-xterm-5.5.0",
    "android/app/src/main/assets/workbench/LICENSE-xterm-addon-fit-0.10.0",
    "android/app/src/main/res/drawable/ic_chat_shield.xml",
    "android/app/src/main/res/drawable/ic_chat_settings.xml",
    "android/app/src/main/java/com/ai/codex/picker/SystemPickerActivity.java",
    "android/app/src/main/java/com/ai/codex/picker/SystemDocuments.java",
    "android/app/src/main/java/com/ai/codex/picker/DocumentImport.java",
    "android/app/src/main/java/com/ai/codex/RuntimeLease.java",
    "tools/termux/native-chat/probe.py",
    "tools/termux/native-chat/NativeChatProbe.java",
    "android/app/src/main/java/com/termux/x11/CodexRuntimeService.java",
    "android/install-native/CMakeLists.txt",
    "android/install-native/install-files.c",
    "android/shell-loader/build.gradle",
    "tools/recovery/android-signing.gradle",
    "config/android/signing-certificate.sha256",
    "tools/provision-keyring.py",
    "config/pulseaudio/codex-pulse.pa",
    "plugins/codex-android/.codex-plugin/plugin.json",
    "plugins/codex-android/.mcp.json",
    "plugins/codex-android/scripts/server.py",
    "plugins/codex-android/scripts/phone_relay.py",
    "plugins/codex-android/skills/phone/SKILL.md",
    "tools/runtime/install_phone_mcp.py",
    "tools/runtime/codex_phone_profile.py",
    "android/app/src/main/java/com/ai/codex/phone/PhoneControl.kt",
    "android/app/src/main/java/com/ai/codex/phone/PhoneSettingsActivity.kt",
    "third-party/dsh-go-phone/LICENSE",
    "third-party/dsh-go-phone/THIRD_PARTY_NOTICES.md",
    "third-party/dsh-go-phone/UPSTREAM.json",
    "plugins/codex-android/skills/android/SKILL.md",
    "vendor/termux-x11/lorie/build.gradle",
    "vendor/proot/src/GNUmakefile",
    "tools/gpu/termux-x11-upstream.json",
)


def main():
    errors = []
    checked = set()

    def require(relative, base=ROOT):
        path = (base / relative).resolve()
        path.relative_to(ROOT)
        checked.add(path)
        if not path.is_file() or not path.stat().st_size:
            errors.append("Missing or empty source: " + path.relative_to(ROOT).as_posix())

    for relative in REQUIRED:
        require(relative)
    for name in ("transport/AppServer", "transport/EventLines", "transport/Protocol", "timeline/Timeline", "timeline/StreamingText", "timeline/TimelineProjection", "timeline/MessageProjection", "collections/VersionedList", "session/TurnProgress", "ChatSession", "UserRequest", "NativeEngine",
                 "Workbench", "WorkbenchPanels", "TerminalPanel", "TerminalSessions", "BrowserPanel", "FilePanel", "ProjectBrowser", "files/ViewerSource", "files/ViewerSyntax",
                 "files/SourcePositions", "files/FragmentSearch", "files/SourceEditor", "files/LineRange",
                 "ChatSidebar", "AgentPanel", "AgentThreads", "SidebarRows", "SidebarSelection", "ProjectCatalog", "ChatSettings", "SettingsSheet", "SettingsLayout", "CodexAccount", "ChatAccess",
                 "SkydivePanel", "skydive/SkydiveEffort", "skydive/SkydiveOptions", "SkydivePermissions", "SkydiveService", "skydive/SkydivePeer", "skydive/FrameLuma", "skydive/FrameCadence", "skydive/FrameReceipt", "skydive/StrokeBatch", "skydive/SkydiveLink", "skydive/SkydiveCommands",
                 "NativeChatService", "NativeChatActivity", "ChatScreen", "ChatStyle", "ChatDialogs", "MessageList",
                 "NetworkNotice", "files/ChatImage", "ChatImageStrip", "files/ViewedImages", "timeline/CommandSummary",
                 "ShellPanel", "ShellSyntax", "files/CommandFiles", "CommandTracker", "ComposerPrediction", "ComposerHint", "ChatTextActions", "ChatMarkdown", "markdown/MarkdownRenderer", "EffortSlider", "ModelPicker", "AccountQuota", "QuotaDialog",
                 "ThreadHistory", "ThreadActions", "ChatWorkspace", "files/ChatFiles", "ChatFileCards",
                 "provider/BpsGrant", "BpsEditor", "provider/BpsClient", "provider/BpsRequest", "provider/BpsStream", "provider/BpsBridge", "provider/BpsTools",
                 "provider/ProviderProfiles", "provider/Model", "provider/ModelSelections", "provider/ProviderStore", "provider/ProviderRuntime", "ProviderEditor", "provider/ProviderSecrets",
                 "ProviderScreen", "ProviderPage", "provider/ProviderHttp", "ProviderImport", "provider/ProviderJson", "usage/Sub2Usage", "provider/ProviderDiscovery", "ProviderModelPicker", "ProviderModelForm",
                 "usage/TokenUsage", "usage/UsageHistory", "usage/UsageImport", "usage/RolloutEvent", "usage/UsageStore", "UsageChart", "UsagePage", "ContextRing",
                 "PluginCatalog", "PluginPage", "SettingsTabs", "MeterBar", "provider/ModelSelectionStore"):
        require(f"android/app/src/main/java/com/ai/codex/nativechat/{name}.java")
    require("android/app/src/main/java/com/ai/codex/scheduling/DeadlineAlarm.java")
    require("android/app/src/main/java/com/ai/codex/CodexChatFileProvider.java")
    for name in ("a11y/SkydiveBar", "a11y/SkydiveAppTarget", "a11y/SkydiveDevice", "a11y/SkydiveGuard", "a11y/SkydiveTouch",
                 "a11y/StrokePath", "a11y/StrokeCursor", "background/MotionPacing", "background/SkydiveRoot"):
        require(f"android/app/src/main/java/com/ai/codex/phone/{name}.kt")
    require("android/app/src/main/assets/licenses/webrtc-150.7871.04.txt")

    app = (ROOT / "android/app/build.gradle").read_text(encoding="utf-8")
    app_id = re.search(r"^\s*applicationId\s+'([^']+)'", app, re.MULTILINE)
    if not app_id or app_id.group(1) != "com.ai.ncode":
        errors.append("Expected the independent Codex Native application ID")
    profile = (ROOT / "tools/runtime/codex_phone_profile.py").read_text(encoding="utf-8")
    profile_id = re.search(r"^APPLICATION_ID\s*=\s*'([^']+)'", profile, re.MULTILINE)
    if not app_id or not profile_id or app_id.group(1) != profile_id.group(1):
        errors.append("Desktop workspace validation must use the installed Android application ID")
    # The Java namespace and JNI entry points stay unchanged when installing alongside the original.
    a = "{http://schemas.android.com/apk/res/android}"
    try:
        manifest = ET.parse(ROOT / "android/app/src/main/AndroidManifest.xml")
        for cls, suffix in ((".CodexDocumentsProvider", ".documents"), (".CodexApkProvider", ".apk"),
                            (".CodexChatFileProvider", ".attachments")):
            provider = manifest.find(f"application/provider[@{a}name='{cls}']")
            if provider is None or provider.get(a + "authorities") != "${applicationId}" + suffix:
                errors.append("Provider authority must follow the installed package: " + cls)
            elif suffix == ".attachments" and (provider.get(a + "exported") != "false"
                                               or provider.get(a + "grantUriPermissions") != "true"):
                errors.append("Chat attachments must require explicit URI grants")
        launchers = [activity for activity in manifest.findall("application/activity") + manifest.findall("application/activity-alias")
                     if activity.find(f"intent-filter/category[@{a}name='android.intent.category.LAUNCHER']") is not None]
        if (len(launchers) != 1 or launchers[0].get(a + "name") != "com.ai.codex.CodexActivity"
                or launchers[0].get(a + "targetActivity") != "com.ai.codex.nativechat.NativeChatActivity"
                or launchers[0].find(f"meta-data[@{a}resource='@xml/codex_shortcuts']") is None):
            errors.append("Expected the original launcher component to open native chat and provide shortcuts")
        shortcuts = ET.parse(ROOT / "android/app/src/main/res/xml/codex_shortcuts.xml")
        native = shortcuts.find(f"shortcut[@{a}shortcutId='native_chat']/intent")
        if (native is None or native.get(a + "targetClass") != "com.ai.codex.nativechat.NativeChatActivity"):
            errors.append("Missing native chat shortcut or incorrect target")
        desktop = shortcuts.find(f"shortcut[@{a}shortcutId='codex_desktop']/intent")
        if desktop is None or desktop.get(a + "targetClass") != "com.ai.codex.CodexDesktopActivity":
            errors.append("Missing desktop shortcut or incorrect target")
        if app_id and any(item.get(a + "targetPackage") != app_id.group(1)
                          for item in shortcuts.findall("shortcut/intent")):
            errors.append("All shortcuts must target this APK")
        service = manifest.find(f"application/service[@{a}name='.nativechat.NativeChatService']")
        if service is None or service.get(a + "exported") != "false":
            errors.append("Expected a private native chat service")
        share = manifest.find(f"application/service[@{a}name='.nativechat.SkydiveService']")
        if (share is None or share.get(a + "exported") != "false" or share.get(a + "stopWithTask") != "true"
                or set(share.get(a + "foregroundServiceType", "").split("|")) != {"mediaProjection", "microphone"}):
            errors.append("Expected a private, task-bound Skydive screen and microphone service")
        for activity in ("SystemPickerActivity", "NativePickerActivity"):
            picker = manifest.find(f"application/activity[@{a}name='.picker.{activity}']")
            if picker is None or picker.get(a + "exported") != "false":
                errors.append(f"Expected a private picker entry for {activity}")
    except (ET.ParseError, OSError) as error:
        errors.append(str(error))
    settings = (ROOT / "android/settings.gradle").read_text(encoding="utf-8")
    for relative in re.findall(r"projectDir\s*=\s*file\('([^']+)'\)", settings):
        require(relative + "/build.gradle", ROOT / "android")

    # Gradle includes silently ignore absent inputs; verify explicit source names.
    for relative in re.findall(r"'((?:tools|config|plugins)/[^'*]+)'", app):
        require(relative)
    for relative in re.findall(r"rootProject\.file\('\.\./([^']+)'\)", app):
        if relative.startswith("android/native/"):
            continue  # Documented generated inputs, never copied from a device.
        path = ROOT / relative
        if path.is_dir():
            if not any(item.is_file() for item in path.rglob("*")):
                errors.append("Empty source directory: " + relative)
        else:
            require(relative)

    guest = ast.parse((ROOT / "tools/install/guest_bundle.py").read_text(encoding="utf-8"))
    source_map = next(node.value for node in guest.body if isinstance(node, ast.Assign)
                      and any(isinstance(target, ast.Name) and target.id == "SOURCES" for target in node.targets))
    for relative in ast.literal_eval(source_map):
        require(relative)

    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print(f"Source integrity verified: {len(checked)} required files, Gradle modules, guest inputs and embedded Termux integration.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
