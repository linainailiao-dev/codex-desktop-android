#!/system/bin/sh
# Only for a Termux app process with a stripped ART environment. No system changes.
set -eu
: "${PREFIX:?Run this in the embedded Termux environment}"
if [ -z "${BOOTCLASSPATH:-}" ] || [ -z "${DEX2OATBOOTCLASSPATH:-}" ]; then
    export ANDROID_ROOT=/system ANDROID_ART_ROOT=/apex/com.android.art ANDROID_RUNTIME_ROOT=/apex/com.android.runtime
    export ANDROID_I18N_ROOT=/apex/com.android.i18n ANDROID_TZDATA_ROOT=/apex/com.android.tzdata
    paths=$(python3 -B - <<'PY'
from pathlib import Path
import re
jars = []
for source in ("/apex/com.android.art/etc/classpaths/bootclasspath.pb", "/system/etc/classpaths/bootclasspath.pb"):
    for raw in re.findall(rb"/[\w./-]+\.jar", Path(source).read_bytes()):
        path = raw.decode()
        if path not in jars and Path(path).is_file():
            jars.append(path)
if not jars or not any(name.endswith("/core-oj.jar") for name in jars):
    raise SystemExit("This device needs an explicit Android boot class path.")
print(":".join(jars))
PY
)
    test -f /apex/com.android.conscrypt/javalib/conscrypt.jar
    export BOOTCLASSPATH="$paths:/apex/com.android.conscrypt/javalib/conscrypt.jar"
    export DEX2OATBOOTCLASSPATH="$paths"
fi
exec "$PREFIX/bin/dalvikvm" "$@"
