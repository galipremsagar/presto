# Kratos GPU build through patch 180

Use the three `kratos_20261215` branches together. This directory carries the two external source patches and the final image configuration for the native worker and Java coordinator. The native worker targets Linux amd64, CUDA 13.2, SM120 and UCX 1.22.0 with EFA.

## Source inputs

Start in a new directory. These commands obtain the engine sources, check out the Velox revision pinned by Presto, and prepare UCX and the build launcher.

```bash
git clone --branch kratos_20261215 --single-branch https://github.com/galipremsagar/presto.git
git -C presto submodule update --init presto-native-execution/velox
git clone --branch kratos_20261215 --single-branch https://github.com/galipremsagar/cudf.git
git -C cudf checkout --detach 2ade4b7a23236ddf8ecf930735675410c021d182

profile="$PWD/presto/presto-native-execution/kratos-p180"
git clone https://github.com/kjmph/ucx.git
git -C ucx checkout --detach 462c56777aaf268d7daf1b5d43e6f49e69b0207e
git -C ucx apply --check "$profile/ucx-165.patch"
git -C ucx apply "$profile/ucx-165.patch"

git clone https://github.com/kjmph/velox-testing.git
git -C velox-testing checkout --detach d8f6a61556f308a95219627d5434834704baa02c
git -C velox-testing apply --check "$profile/velox-testing.patch"
git -C velox-testing apply "$profile/velox-testing.patch"
```

The [Velox snapshot](https://github.com/galipremsagar/velox/commit/b4849eb18a326851bc771cb9eae76ed08dcd743c) contains the registered-cache free-page index. The [cuDF snapshot](https://github.com/galipremsagar/cudf/commit/2ade4b7a23236ddf8ecf930735675410c021d182) contains the string decoder and host allocation changes. Patch 180 itself only changed Velox.

When using the patched launcher in `velox-testing/presto/scripts`, pass explicit source paths to select these trees. The default cuDF archive in Velox predates the patched cuDF code. For CMake builds, the corresponding local override is `-DFETCHCONTENT_SOURCE_DIR_CUDF=/absolute/path/to/cudf`.

```bash
root="$PWD"
sources=(
  --presto-source "$root/presto"
  --velox-source "$root/presto/presto-native-execution/velox"
  --cudf-source "$root/cudf"
  --ucx-source "$root/ucx"
  --ucx-version 1.22.0 --cuda-version 13.2 --ucx-efa
)
```

Use the source arguments with the build launcher's worker build options. Keep the UCX submodule directory `external/gpunetio` empty, as in a nonrecursive clone. The expected UCX source hash after applying the patch is `9c55bfb25ed682ae7cb0951d2e12527d99cf167f82d3625a28e9aa4b846fb6f5`. The Presto dependency Dockerfile includes the local UCX support used for the build.

## Runtime images

The [worker](worker/) and [coordinator](coordinator/) Dockerfiles package existing compiled runtime images. Supply the corresponding base image for each role. The manifests record which base digests the benchmark used. The registry location is a deployment choice. The worker Dockerfile checks the startup script digest before applying the launch change.

```bash
docker build --network none --build-arg BASE_IMAGE="$WORKER_BASE" -t kratos-worker:p180 "$profile/worker"
docker build --network none --build-arg BASE_IMAGE="$COORDINATOR_BASE" -t kratos-coordinator:p180 "$profile/coordinator"
```

The original manifest tree IDs describe the build workspace. The public snapshots omit internal notes, use a public Velox submodule link and include the packaging material here. Compare the source files and the configuration template checksums when verifying a build.

The benchmark used three single-GPU workers, each with 30 CPUs and a 220 GiB container limit. The coordinator uses a 96 GiB JVM heap. Run with the default container command, leave the Presto configuration directory unmounted and set `PRESTO_COORDINATOR_HOST` on workers. Provide the EFA devices, GPU runtime, private networking, file metastore, dataset and temporary storage credentials at deployment. The profile assumes a static test catalog and enables long metadata caching, permissive infinity parsing and table deletion. Review those settings before using the profile with other data.
