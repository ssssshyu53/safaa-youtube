#!/usr/bin/env python3
"""Select every expected APK from AGP metadata, verify its ABIs, and name release assets."""

import argparse
import json
from pathlib import Path
import shutil
import subprocess


ARM_ABIS = {"arm64-v8a", "armeabi-v7a"}


def select_outputs(metadata, target):
    expected = {"", *ARM_ABIS} if target == "arm" else {"x86_64"}
    outputs = {}
    versions = set()
    for element in metadata["elements"]:
        filters = element["filters"]
        if not filters:
            abi = "" if target == "arm" else "x86_64"
        elif len(filters) == 1 and filters[0]["filterType"] == "ABI":
            abi = filters[0]["value"]
        else:
            raise ValueError(f"Unexpected APK filters: {filters}")
        filename = element["outputFile"]
        if Path(filename).name != filename or not filename.endswith(".apk"):
            raise ValueError(f"Unsafe APK filename: {filename}")
        if abi not in expected or abi in outputs:
            raise ValueError(f"Unexpected or duplicate ABI: {abi!r}")
        outputs[abi] = filename
        versions.add((element["versionCode"], element["versionName"]))
    if outputs.keys() != expected or len(versions) != 1:
        raise ValueError(f"Expected APKs {sorted(expected)} with one version, found {outputs}")
    return outputs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("metadata", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("prefix", help="Asset basename without ABI suffix or .apk")
    parser.add_argument("target", choices=("arm", "x86_64"))
    args = parser.parse_args()
    outputs = select_outputs(json.loads(args.metadata.read_text()), args.target)
    args.destination.mkdir(parents=True, exist_ok=True)
    verifier = Path(__file__).with_name("verify-apk-abis.sh")
    for abi, filename in sorted(outputs.items()):
        source = args.metadata.parent / filename
        abis = [abi] if abi else sorted(ARM_ABIS)
        subprocess.run([str(verifier), str(source), *abis], check=True)
        destination = args.destination / f"{args.prefix}{'_' + abi if abi else ''}.apk"
        shutil.copyfile(source, destination)
        print(destination)


if __name__ == "__main__":
    main()
