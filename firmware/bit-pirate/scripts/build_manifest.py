"""Write workbench-manifest.json beside the built images.

The companion app only installs files whose SHA-256 matches a manifest. Builds are not
reproducible (they embed the build time), so each build needs its own manifest.

PlatformIO runs this after every s3-supermini build. To describe an existing build:
    python scripts/build_manifest.py .pio/build/s3-supermini
"""
import hashlib
import json
import sys
from pathlib import Path

MANIFEST = "workbench-manifest.json"
IMAGES = ("bootloader.bin", "partitions.bin", "firmware.bin")


def write_manifest(build_dir):
    build_dir = Path(build_dir)
    target = build_dir / MANIFEST
    # Never leave an older manifest beside new images if hashing fails.
    target.unlink(missing_ok=True)
    manifest = {
        "name": "Bit Pirate Workbench",
        "upstreamVersion": "1.9",
        "board": "ESP32-S3 Super Mini",
        "flashBytes": 4 * 1024 * 1024,
        "files": {
            name: hashlib.sha256((build_dir / name).read_bytes()).hexdigest() for name in IMAGES
        },
    }
    target.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return target


def _after_build(target, source, env):
    print(f"Wrote {write_manifest(env.subst('$BUILD_DIR'))}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    print(f"Wrote {write_manifest(sys.argv[1])}")
elif "Import" in globals():
    # PlatformIO (SCons) provides Import() and env.
    Import("env")  # noqa: F821
    env.AddPostAction("$BUILD_DIR/${PROGNAME}.bin", _after_build)  # noqa: F821
