#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Build a Prestissimo Compose runtime image with source provenance."""

import argparse
import datetime
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys


def output(command, cwd=None):
    return subprocess.check_output(command, cwd=cwd, text=True).strip()


def git(repo, *args):
    return output(["git", "-C", str(repo), *args])


def source_info(repo):
    # Fail if Velox is uninitialized: Git would otherwise find the parent repo.
    if Path(git(repo, "rev-parse", "--show-toplevel")).resolve() != repo.resolve():
        raise ValueError("Not a Git checkout: " + str(repo))
    status = git(repo, "status", "--porcelain", "--untracked-files=normal")
    return {
        "commit": git(repo, "rev-parse", "HEAD"),
        "branch": git(repo, "branch", "--show-current") or None,
        "dirty": bool(status),
        "status": status.splitlines(),
    }


def file_hashes(root):
    return {
        str(path.relative_to(root)): hashlib.sha256(path.read_bytes()).hexdigest()
        for path in sorted(root.rglob("*"))
        if path.is_file()
    }


def image_info(reference):
    try:
        info = json.loads(output(["docker", "image", "inspect", reference]))[0]
    except subprocess.CalledProcessError:
        return {"reference": reference, "local_image_id": None, "repo_digests": []}
    return {
        "reference": reference,
        "local_image_id": info["Id"],
        "repo_digests": info.get("RepoDigests") or [],
    }


def dockerfile_defaults(path):
    defaults = {}
    for line in path.read_text().splitlines():
        match = re.fullmatch(r"ARG ([A-Z_]+)=(.*)", line)
        if match:
            defaults[match[1]] = match[2].strip("\"'")
    return defaults


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("service", nargs="?", default="centos-native-runtime")
    parser.add_argument("--build-arg", action="append", default=[], metavar="KEY=VALUE")
    parser.add_argument("--allow-dirty", action="store_true",
                        help="Allow modified sources; manifest records status, not patches")
    parser.add_argument("--manifest-only", action="store_true",
                        help="Print the proposed manifest without building")
    parser.add_argument("--prebuilt-binary", type=Path,
                        help="With --manifest-only, describe an already built binary")
    args = parser.parse_args()
    if args.prebuilt_binary and not args.manifest_only:
        parser.error("--prebuilt-binary requires --manifest-only")

    native = Path(__file__).resolve().parents[1]
    presto = native.parent
    compose = ["docker", "compose", "--project-directory", str(native),
               "-f", str(native / "docker-compose.yml")]
    if args.prebuilt_binary:
        # Only explicit settings can be claimed for an existing binary.
        settings = {}
        service = None
    else:
        config = json.loads(output(compose + ["config", "--format", "json"]))
        service = config["services"].get(args.service)
        if not service or not args.service.endswith("-native-runtime"):
            parser.error("Choose a native runtime service from docker-compose.yml")
        build = service["build"]
        if Path(build["context"]).resolve() != native:
            parser.error("Runtime build context must be the current native checkout")
        settings = dockerfile_defaults(native / build["dockerfile"])
        settings.update({key: str(value) for key, value in build.get("args", {}).items()
                         if value is not None})
    for item in args.build_arg:
        key, separator, value = item.partition("=")
        if not separator or key == "PRESTO_BUILD_INFO":
            parser.error("Expected a build argument as KEY=VALUE: " + item)
        if not args.prebuilt_binary and key not in settings:
            parser.error("Unknown Dockerfile build argument: " + key)
        settings[key] = value
    settings.pop("PRESTO_BUILD_INFO", None)

    sources = {"presto": source_info(presto), "velox": source_info(native / "velox")}
    sources["velox"]["recorded_submodule_commit"] = git(
        presto, "rev-parse", "HEAD:presto-native-execution/velox")
    if not args.allow_dirty and any(info["dirty"] for info in sources.values()):
        parser.error("Source checkout is dirty; commit changes or use --allow-dirty")
    manifest = {
        "schema_version": 1,
        "source_metadata_available": True,
        "built_at_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "sources": sources,
        "build": {"method": "prebuilt_binary" if args.prebuilt_binary else "docker_compose",
                  "service": args.service if service else None, "args": settings},
        "images": {key: image_info(settings[key])
                   for key in ("BASE_IMAGE", "DEPENDENCY_IMAGE") if key in settings},
        "shipped_config_sha256": file_hashes(native / "etc"),
        "entrypoint_sha256": hashlib.sha256((native / "entrypoint.sh").read_bytes()).hexdigest(),
    }
    if args.prebuilt_binary:
        manifest["source_config_sha256"] = manifest.pop("shipped_config_sha256")
        manifest["source_entrypoint_sha256"] = manifest.pop("entrypoint_sha256")
        manifest["binary"] = {
            "name": args.prebuilt_binary.name,
            "sha256": hashlib.sha256(args.prebuilt_binary.read_bytes()).hexdigest(),
        }
    if args.manifest_only:
        print(json.dumps(manifest, indent=2, sort_keys=True))
        return
    command = compose + ["build"]
    # Pass the same effective settings that were recorded, including defaults.
    for key, value in settings.items():
        command += ["--build-arg", key + "=" + value]
    command += ["--build-arg", "PRESTO_BUILD_INFO=" + json.dumps(manifest), args.service]
    subprocess.run(command, check=True)
    baked = json.loads(output(["docker", "run", "--rm", "--entrypoint", "cat",
                               service["image"], "/usr/share/presto/build-info.json"]))
    if baked != manifest:
        raise ValueError("Image build-info.json does not match the captured manifest")
    print("Verified /usr/share/presto/build-info.json in " + service["image"])


if __name__ == "__main__":
    try:
        main()
    except (subprocess.CalledProcessError, ValueError, KeyError) as error:
        sys.exit(str(error))
