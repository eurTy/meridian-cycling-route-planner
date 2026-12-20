"""Reconstruct one local Android source snapshot from this checkout, offline."""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ANDROID = HERE.parents[1] / 'android'
HISTORY = HERE / 'history'


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def restore(version, output, manifest):
    if output.exists() or output.is_symlink():
        raise FileExistsError('Choose a new directory for this snapshot')
    files = {}
    with ZipFile(HISTORY / 'overrides.zip') as archive:
        for name, digest in manifest['versions'][version].items():
            relative = PurePosixPath(name)
            if relative.is_absolute() or '..' in relative.parts or '\\' in name or ':' in name:
                raise ValueError(f'Unsafe path in manifest: {name}')
            key = manifest['overrides'].get(digest)
            if key is not None:
                data = archive.read(key)
            else:
                data = (ANDROID / relative).read_bytes()
                if sha256(data) != digest:
                    # Allow Git's automatic LF/CRLF checkout conversion for text only.
                    if b'\0' not in data:
                        lf = data.replace(b'\r\n', b'\n')
                        data = lf if sha256(lf) == digest else lf.replace(b'\n', b'\r\n')
            if sha256(data) != digest:
                raise ValueError(f'{name} differs. Restore from the original migration commit.')
            files[relative] = data
    output.mkdir(parents=True)
    for relative, data in files.items():
        path = output / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open('xb') as stream:
            stream.write(data)
    (output / 'gradlew').chmod(0o755)
    print(f'Android {version}: {len(files)} files verified and restored')


if __name__ == '__main__':
    sources = json.loads((HISTORY / 'sources.json').read_text('utf-8'))
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('version', choices=sorted(sources['versions']))
    cli.add_argument('output', type=Path, help='New directory to create')
    args = cli.parse_args()
    restore(args.version, args.output, sources)
