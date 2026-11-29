#!/usr/bin/env python3
"""Build and copy the pinned Kulao LX compatibility .meisource package."""
from hashlib import sha256
from pathlib import Path
import json
import shutil
import zipfile

root = Path(__file__).resolve().parent
project = root.parents[1]
manifest = json.loads((root / "manifest.json").read_text(encoding="utf-8"))
script = (root / "index.js").read_bytes()
script_digest = sha256(script).hexdigest()
expected_script_digest = "58e8cb1403a0eb394d6405dc560c3cd4329fa62aa19c5d753d048a9a6e626d97"
expected_id = f"compat.lx.{script_digest[:40]}"
if script_digest != expected_script_digest:
    raise SystemExit("upstream Kulao script differs from the pinned source")
if manifest.get("id") != expected_id or manifest.get("providerId") != expected_id:
    raise SystemExit("manifest identity must match the pinned LX script SHA-256")
if manifest.get("compatibility") != "lx" or manifest.get("capabilities") != ["playback.resolve"]:
    raise SystemExit("Kulao must remain an LX playback-only source")

archive = root / "kulao-lx.meisource"
with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as package:
    for name in ("manifest.json", "index.js", "NOTICE"):
        info = zipfile.ZipInfo(name, date_time=(2020, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = 0o100644 << 16
        package.writestr(info, (root / name).read_bytes(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)

asset = project / "app/src/main/assets/music-sources/kulao-lx.meisource"
asset.parent.mkdir(parents=True, exist_ok=True)
shutil.copyfile(archive, asset)
print(asset)
