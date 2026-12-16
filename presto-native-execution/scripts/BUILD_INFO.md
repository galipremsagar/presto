# Local runtime build provenance

This is a local packaging customization, kept separate from upstream changes.
It records source provenance in `/usr/share/presto/build-info.json`.

From `presto-native-execution`, build with:

```bash
python3 scripts/build-runtime-image.py centos-native-runtime \
  --build-arg CUDA_ARCHITECTURES=90 \
  --build-arg 'EXTRA_CMAKE_FLAGS=-DPRESTO_ENABLE_TESTING=OFF -DPRESTO_ENABLE_CUDF=ON'
```

Use `ubuntu-native-runtime` for the Ubuntu service. The helper reads the Compose
configuration and Dockerfile defaults, applies overrides, and passes the same
settings to Docker. Python 3, Git and Docker Compose v2 are required on the host.
The source checkout must remain unchanged until Docker has captured its context.

The manifest includes full Presto and actual Velox commit IDs, branches (null for
a detached HEAD), Git status, the Velox submodule commit recorded by Presto,
effective build arguments, build time, shipped configuration checksums, and
locally available base/dependency image IDs and repository digests. Image IDs
are observations before the build, not a claim about Docker's final resolution;
use digest-pinned BASE_IMAGE and DEPENDENCY_IMAGE arguments for reproducible
inputs. Dependency versions are identified through these images; the manifest
does not inventory every installed library or the host NVIDIA driver.

Dirty checkouts are rejected by default. `--allow-dirty` records their status
but does not archive patches or untracked files. Commit source changes before
sharing an image if you need to reproduce it later. The helper verifies that
the completed image contains exactly the captured JSON.

For an existing workflow that packages a prebuilt native binary:

```bash
python3 scripts/build-runtime-image.py --manifest-only \
  --prebuilt-binary /path/to/presto_server \
  --build-arg CUDA_ARCHITECTURES=90 \
  --build-arg 'EXTRA_CMAKE_FLAGS=-DPRESTO_ENABLE_TESTING=OFF -DPRESTO_ENABLE_CUDF=ON' \
  > /path/to/packaging-context/build-info.json
```

Run this from the checkout that actually produced the binary, supplying its
actual build settings. This mode records the binary's SHA-256 and only the
explicitly supplied settings; it cannot reconstruct historical compilation
settings or prove that a binary came from the current checkout. In this mode,
configuration and entrypoint checksums describe source templates, not the
contents of the packaging image. Add this to
that packaging Dockerfile's final stage:

```dockerfile
COPY build-info.json /usr/share/presto/build-info.json
```

The standard runtime Dockerfile requires PRESTO_BUILD_INFO; direct Docker or
Compose invocations must pass the JSON via `--build-arg PRESTO_BUILD_INFO=...`.
The helper handles this automatically without creating files in the source
context or invalidating the compilation cache solely for a new timestamp.

Inspect an image or running container with:

```bash
docker run --rm --entrypoint cat IMAGE /usr/share/presto/build-info.json
docker exec CONTAINER cat /usr/share/presto/build-info.json
```

Configuration checksums describe the `etc` files shipped in the image. Mounted
configuration, Kubernetes ConfigMaps, and other deployment overrides need a
separate deployment record. Never put credentials into build arguments.

Run the focused checks with:

```bash
python3 -m unittest discover -s scripts -p test_build_runtime_image.py
```
