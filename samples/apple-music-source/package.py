#!/usr/bin/env python3
"""Build the API 2 Apple Music source package using Python's standard library."""
from pathlib import Path
import zipfile

root = Path(__file__).resolve().parent
output = root / 'apple-music.meisource'
with zipfile.ZipFile(output, 'w', compression=zipfile.ZIP_DEFLATED) as package:
    for name in ('manifest.json', 'index.js'):
        package.write(root / name, name)
print(output)
