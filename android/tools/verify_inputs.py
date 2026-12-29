"""Offline checks for the pinned Android engine and assets. No downloads."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
CORE = ROOT / 'brouter-core'
ASSETS = ROOT / 'app/src/main/assets'
RELEASE_HASH = '023fec3ba997758e8cd7ab9e1bae52e962af3f00b57683e3de86b84ffad01532'
LICENSE_HASH = '73408906d3e5226b76a3649051221c7faadb076fac25013feb600821b923f05e'
WRAPPER_HASH = '81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f'


def check(data, digest, name):
    if sha256(data).hexdigest() != digest:
        raise ValueError(f'Unexpected SHA-256 for {name}')


def verify(distribution):
    info = json.loads((CORE / 'upstream.json').read_text('utf-8'))
    patches = {entry['name']: entry['sha256'] for entry in info['patches']}
    wrapper = ROOT / 'gradle/wrapper/gradle-wrapper.jar'
    check(wrapper.read_bytes(), WRAPPER_HASH, wrapper.name)
    check((ASSETS / 'BRouter-LICENSE.txt').read_bytes(), LICENSE_HASH, 'BRouter license')
    entries = (ASSETS / 'engine.txt').read_text('utf-8').splitlines()
    for row in entries:
        digest, size, name = row.split()
        data = (ASSETS / name).read_bytes()
        check(data, digest, name)
        if len(data) != int(size):
            raise ValueError(f'Unexpected file size for {name}')
    profiles = ROOT.parent / 'resources/profiles'
    expected = {'cycling-distance.brf', 'cycling-main-road.brf', 'cycling-frontage-first.brf'}
    if {p.name for p in profiles.glob('*.brf') if p.stat().st_size > 0} != expected:
        raise ValueError('Expected three shared desktop profiles')
    if list((ASSETS / 'profiles2').glob('*.brf')):
        raise ValueError('Stale Android BRF copy')
    if {row.split()[2] for row in entries} != {'profiles2/lookups.dat', 'segments4/E115_N25.rd5'}:
        raise ValueError('Unexpected pinned routing inputs')
    if len(entries) != 2 or len(patches) != 14:
        raise ValueError('Unexpected number of inputs or patched classes')
    core = CORE / 'libs/brouter-1.7.10-meridian.jar'
    check(core.read_bytes(), info['coreSha256'], core.name)
    with ZipFile(core) as jar:
        classes = jar.namelist()
        if len(classes) != info['count'] or len(set(classes)) != 119:
            raise ValueError('Unexpected classes in Android JAR')
        for name, digest in patches.items():
            check(jar.read(name), digest, name)
        print('Verified Gradle wrapper, BRouter license, 5 assets, 119 classes and 14 patch hashes.')
        if distribution is None:
            return
        check(distribution.read_bytes(), RELEASE_HASH, distribution.name)
        with TemporaryDirectory() as tmp, ZipFile(distribution) as release:
            output = Path(tmp)
            original = output / 'brouter-1.7.10-ro.jar'
            original.write_bytes(release.read('brouter-1.7.10/' + original.name))
            sources = sorted((CORE / 'source').glob('*.java'))
            # The pinned Windows build used the JDK 17 default GBK for UTF-8 sources.
            # Reproduce that specific bytecode here, including the degree-sign literal.
            subprocess.run(['javac', '-encoding', 'GBK', '--release', '17', '-g:none',
                            '-classpath', str(original), '-d', tmp, *map(str, sources)], check=True)
            with ZipFile(original) as upstream:
                for name in classes:
                    expected = (output / name).read_bytes() if name in patches else upstream.read(name)
                    if jar.read(name) != expected:
                        raise ValueError(f'Bytecode mismatch for {name}')
            print('Verified 105 upstream classes and 14 recompiled classes byte for byte.')


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--distribution', type=Path, help='Local BRouter 1.7.10 release ZIP for recompilation')
    verify(cli.parse_args().distribution)
