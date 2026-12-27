"""Verify APK runtime inventories and full/update payload separation."""
import argparse
import hashlib
import json
from pathlib import Path
import zipfile


def digest(archive, name):
    with archive.open(name) as stream:
        return hashlib.file_digest(stream,'sha256').hexdigest()


IMAGE = 'assets/phone-runtime/codex-phone-rootfs.tgz'
DESKTOP = 'assets/desktop-client/client.tgz'
PAYLOAD = 'assets/termux-runtime/runtime.tgz'
IDENTITY = 'assets/termux-runtime/identity.json'


def check_native_assets(names):
    # Catch an accidental srcDir pointing at an entire desktop or image build tree.
    allowed = {PAYLOAD, 'assets/termux-runtime/manifest.json', 'assets/termux-runtime/packages.lock.json',
               'assets/phone-runtime/release.json', 'assets/phone-runtime/inventory.json',
               'assets/desktop-client/manifest.json', 'assets/termux-va/driver.tgz'}
    if not allowed.issubset(names):
        raise ValueError('Incomplete native full APK runtime assets')
    for name in names:
        if name == IDENTITY or name in allowed or not name.startswith('assets/') or name.endswith('/'):
            continue
        if (name.startswith(('assets/termux-runtime/', 'assets/phone-runtime/', 'assets/desktop-client/'))
                or name.lower().endswith(('.tgz', '.tar', '.tar.gz', '.tar.zst', '.tar.xz', '.deb', '.asar', '.zip'))):
            raise ValueError('Unexpected payload in native full APK: ' + name)


def check_identity(header, manifest, inventory_bytes):
    expected = {key: manifest[key] for key in
                ('schema', 'architecture', 'codexVersion', 'sourceRoot', 'prefixRelocation')}
    expected.update(manifestBytes=len(inventory_bytes),
                    manifestSha256=hashlib.sha256(inventory_bytes).hexdigest())
    if json.loads(header) != expected:
        raise ValueError('Termux startup identity differs from signed inventory')


def verify(path, full=False, hotfix_base=None, native_full=False, require_identity=False):
    if sum(map(bool, (full, native_full, hotfix_base))) > 1:
        raise ValueError('Select exactly one full or hotfix package type')
    if hotfix_base:
        with zipfile.ZipFile(hotfix_base) as base:
            has_image = IMAGE in base.namelist()
        verify(hotfix_base, full=has_image, native_full=not has_image)
    with zipfile.ZipFile(path) as archive:
        names=archive.namelist()
        if len(names)!=len(set(names)): raise ValueError('Duplicate APK entries')
        if native_full: check_native_assets(names)
        retired=('assets/codex-executor','assets/gnu-engine/','assets/bionic-python/',
                 'assets/codex-python-runtime.json','lib/arm64-v8a/libcodex_')
        if any(name.startswith(retired) for name in names): raise ValueError('Retired executor payload in APK')
        inventory_bytes = archive.read('assets/termux-runtime/manifest.json')
        manifest = json.loads(inventory_bytes)
        if IDENTITY in names:  # Pre-1.0.0.52 packages are also valid upgrade bases.
            if archive.getinfo(IDENTITY).file_size > 4096:
                raise ValueError('Termux startup identity exceeds its size limit')
            check_identity(archive.read(IDENTITY), manifest, inventory_bytes)
        elif require_identity:
            raise ValueError('Missing Termux startup identity')
        lock=archive.read('assets/termux-runtime/packages.lock.json')
        if (manifest.get('schema')!='codex.termux.runtime.v1' or manifest.get('architecture')!='aarch64'
                or hashlib.sha256(lock).hexdigest()!=manifest['packageLockSha256']
                or (not hotfix_base and (archive.getinfo(PAYLOAD).file_size!=manifest['archiveBytes']
                    or digest(archive,PAYLOAD)!=manifest['archiveSha256']))):
            raise ValueError('Termux payload differs from its manifest/lock')
        expected=Path(__file__).resolve().parents[2]/'runtime/termux/packages.lock.json'
        if lock!=expected.read_bytes(): raise ValueError('APK Termux packages differ from source lock')
        descriptor=json.loads(archive.read('assets/desktop-client/manifest.json'))
        if descriptor.get('schema')!='codex.desktop.payload.v1' or descriptor.get('architecture')!='arm64':
            raise ValueError('Unsupported desktop payload')
        required=('assets/codex-tools/termux-cli-bridge.py','assets/codex-tools/codex-session.sh',
            'lib/arm64-v8a/libproot.so','lib/arm64-v8a/libXlorie.so',
            'lib/arm64-v8a/libcodex-termux.so', 'lib/arm64-v8a/libtermux-va.so','lib/arm64-v8a/libtva-probe.so',
            'assets/codex-tools/terminal.py','assets/codex-tools/codex-file-picker.cjs',
            'assets/upstream/twig-folders/LICENSE','assets/stock-apt-v4.json')
        driver=json.loads(archive.read('assets/termux-va/driver.json'))
        if digest(archive,'assets/termux-va/driver.tgz')!=driver['sha256']:raise ValueError('Video driver binding differs')
        for name in required:
            if name not in names: raise ValueError('Missing APK entry: '+name)
        if hotfix_base:
            if any(entry in names for entry in (IMAGE, DESKTOP, PAYLOAD)):
                raise ValueError('Unexpected runtime payload in hotfix')
            with zipfile.ZipFile(hotfix_base) as base:
                for entry in ('assets/termux-runtime/manifest.json','assets/termux-runtime/packages.lock.json',
                              'assets/desktop-client/manifest.json','assets/phone-runtime/release.json',
                              'assets/phone-runtime/inventory.json','assets/termux-va/driver.json'):
                    if digest(archive,entry)!=digest(base,entry):
                        raise ValueError('Hotfix runtime differs from base: '+entry)
        elif full or native_full:
            release=json.loads(archive.read('assets/phone-runtime/release.json'))
            inventory='assets/phone-runtime/inventory.json'
            if (release['format']!='codex.phone-image.v1' or release['clientPayload']!=descriptor
                    or release['accountIncluded'] or release['keyringIncluded']
                    or archive.getinfo(inventory).file_size!=release['inventoryBytes']
                    or digest(archive,inventory)!=release['inventorySha256'] or DESKTOP in names):
                raise ValueError('Image metadata differs or desktop is duplicated')
            if full and (archive.getinfo(IMAGE).file_size!=release['spec']['compressedBytes']
                         or digest(archive,IMAGE)!=release['spec']['sha256']):
                raise ValueError('Full image binding differs')
        else:
            if IMAGE in names: raise ValueError('Update APK unexpectedly contains a complete Debian image')
            if (archive.getinfo(DESKTOP).file_size!=descriptor['compressedBytes']
                    or digest(archive,DESKTOP)!=descriptor['sha256']):
                raise ValueError('Desktop update differs from its descriptor')
    return {'apk':str(path),'full':full or native_full,'nativeFull':native_full,
            'backend':manifest['codexVersion'],'desktop':None if native_full else descriptor['version']}


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk',type=Path)
    parser.add_argument('--require-identity', action='store_true')
    package=parser.add_mutually_exclusive_group()
    package.add_argument('--full',action='store_true')
    package.add_argument('--native-full',action='store_true')
    package.add_argument('--hotfix-base',type=Path)
    args=parser.parse_args()
    print(json.dumps(verify(args.apk,args.full,args.hotfix_base,args.native_full,args.require_identity)))
