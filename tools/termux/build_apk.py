"""Build one signed APK with embedded Termux and optional Debian desktop image.

Signing secrets use the existing CODEX_SIGNING_* environment variables. This
entry point never reads phone data or compiles/patches Codex CLI sources.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

from version import read

ROOT = Path(__file__).resolve().parents[2]
APPLICATION_ID = 'com.ai.ncode'


def run(argv, **kwargs):
    subprocess.run(list(map(str,argv)),check=True,**kwargs)


def check_output(apk, name, code, variant='debug'):
    metadata=json.loads(apk.with_name('output-metadata.json').read_text())
    if (metadata.get('applicationId') != APPLICATION_ID or metadata.get('variantName') != variant
            or not any(row.get('outputFile') == apk.name and row.get('versionName') == name
                       and row.get('versionCode') == code for row in metadata.get('elements', []))):
        raise ValueError(f'Expected a {variant} APK for the selected Codex Native application and version')


def check_manifest(badging, name, code, variant):
    # Verify the packaged manifest independently of Gradle's metadata and file name.
    package = next((line for line in badging.splitlines() if line.startswith('package: ')), '')
    fields = dict(re.findall(r"(\w+)='([^']*)'", package))
    if (fields.get('name') != APPLICATION_ID or fields.get('versionName') != name
            or fields.get('versionCode') != str(code)):
        raise ValueError('Packaged APK identity differs from the requested application and version')
    debuggable = 'application-debuggable' in badging.splitlines()
    if debuggable != (variant == 'debug'):
        raise ValueError(f'Packaged android:debuggable flag differs from {variant} variant')
    return debuggable


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('runtime-jni','x11-jni','termux-assets','desktop-assets','sdk','gradle','output'):
        parser.add_argument('--'+key,type=Path,required=True)
    parser.add_argument('--phone-image-assets',type=Path)
    parser.add_argument('--install-jni',type=Path,help='Optional verified prebuilt arm64 installer JNI directory')
    parser.add_argument('--video-inputs',type=Path,default=ROOT/'work/video',help='Output of tools/video/prepare.py')
    package = parser.add_mutually_exclusive_group()
    package.add_argument('--full',action='store_true',
                         help='Private full APK with the Debian desktop image')
    package.add_argument('--native-full',action='store_true',
                         help='First-install APK with Termux and desktop metadata only')
    package.add_argument('--hotfix-base',type=Path,help='Previous full APK with identical installed runtimes')
    parser.add_argument('--variant', choices=('debug', 'release'), default='debug',
                        help='Android build variant, independent of full/update packaging')
    parser.add_argument('--offline',action='store_true')
    parser.add_argument('--certificate-sha256',required=True)
    parser.add_argument('--version-code',type=int)
    parser.add_argument('--version-name')
    args=parser.parse_args()
    version=read(ROOT/'version.properties')
    name=args.version_name or version['versionName']
    code=args.version_code or version['versionCode']
    if not re.fullmatch(r'(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.[1-9][0-9]*',name):
        raise ValueError('Use major.minor.patch.build version names')
    if not version['versionCode'] <= code <= 2100000000: raise ValueError('Invalid versionCode')
    if (args.full or args.native_full or args.hotfix_base) and not args.phone_image_assets:
        parser.error('Full and hotfix packages require --phone-image-assets')
    if args.hotfix_base and not args.hotfix_base.is_file():
        parser.error('--hotfix-base requires a previous APK')
    if args.output.exists(): raise FileExistsError('Build output must be a new directory')
    if not os.environ.get('CODEX_SIGNING_KEYSTORE'): raise ValueError('Set CODEX_SIGNING_KEYSTORE to the signing key for com.ai.ncode')
    args.output.mkdir(parents=True)
    env=dict(os.environ,ANDROID_HOME=str(args.sdk.resolve()),ANDROID_SDK_ROOT=str(args.sdk.resolve()))
    argv=[args.gradle.resolve(),'-p',ROOT/'android','--no-daemon','--console=plain','--max-workers=4',
        '-PcodexRuntimeJni='+str(args.runtime_jni.resolve()),'-PcodexX11Jni='+str(args.x11_jni.resolve()),
        '-PcodexTermuxAssets='+str(args.termux_assets.resolve()),'-PcodexDesktopClientAssets='+str(args.desktop_assets.resolve()),
        '-PcodexVersionCode='+str(code),'-PcodexVersionName='+name]
    if args.offline: argv.append('--offline')
    if args.install_jni: argv.append('-PcodexInstallJni='+str(args.install_jni.resolve()))
    argv.append('-PcodexVideoInputs='+str(args.video_inputs.resolve()))
    if args.phone_image_assets:
        argv += ['-PcodexPhoneImageAssets='+str(args.phone_image_assets.resolve())]
    if args.full: argv += ['-PcodexEmbedPhoneImage=true','-PcodexPayloadsFromPhoneImage=true']
    if args.native_full: argv.append('-PcodexNativeStandalone=true')
    if args.hotfix_base: argv.append('-PcodexSameRuntimeHotfix=true')
    variant = args.variant
    task = variant.capitalize()
    argv += [f':app:test{task}UnitTest', f':app:assemble{task}']
    run(argv,env=env)
    source=ROOT/'android/app/build/outputs/apk'/variant/f'app-{variant}.apk'
    check_output(source,name,code,variant)
    kind = ('native-full' if args.native_full else 'full' if args.full else
            'hotfix' if args.hotfix_base else 'update')
    artifact=args.output/f'Codex-Native-{name}-arm64-{variant}-{kind}.apk'
    shutil.copyfile(source,artifact)
    badging = subprocess.check_output([args.sdk/'build-tools/36.0.0/aapt2','dump','badging',artifact],text=True)
    debuggable = check_manifest(badging,name,code,variant)
    signer=args.sdk/'build-tools/36.0.0/apksigner'
    signature=subprocess.check_output([str(signer),'verify','--verbose','--print-certs',str(artifact)],text=True)
    certs=re.findall(r'Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)',signature)
    if [c.lower() for c in certs] != [args.certificate_sha256.lower()]: raise ValueError('APK signing identity differs')
    (args.output/'signature.txt').write_text(signature)
    run([args.sdk/'build-tools/36.0.0/zipalign','-c','-P','16','4',artifact])
    run([sys.executable,'-B',ROOT/'tools/termux/verify_apk.py',artifact,'--require-identity',*(['--full'] if args.full else []),
         *(['--native-full'] if args.native_full else []),
         *(['--hotfix-base',args.hotfix_base] if args.hotfix_base else [])])
    with artifact.open('rb') as stream: sha=hashlib.file_digest(stream,'sha256').hexdigest()
    if artifact.stat().st_size >= 2*1024**3: raise ValueError('APK exceeds the GitHub Release asset limit')
    report={'success':True,'apk':str(artifact.resolve()),'sha256':sha,'versionName':name,'versionCode':code,
        'applicationId':APPLICATION_ID,'certificateSha256':certs[0].lower(),
        'variant':variant,'debuggable':debuggable,
        'full':args.full or args.native_full,'nativeFull':args.native_full,
        'deviceQualified':False,'backend':'termux-community'}
    (args.output/'build-report.json').write_text(json.dumps(report,indent=2)+'\n')
    print(json.dumps(report))


if __name__=='__main__': main()
