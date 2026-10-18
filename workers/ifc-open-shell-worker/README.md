# Zhuoyu IFC Worker

> Controlled backflow source: Git commit
> `526c9e2c8d06d9dcc911981295495c8bd9abcda8`. The Windows/WSL composition
> record is maintained in
> `../windows-bim-node/composite-ifc-worker/SOURCE-PROVENANCE.md`.

该 Worker 是 BIM-LW 的 IFC 候选转换内核。它只处理一次 attempt 目录中的相对路径，
不连接 MySQL、MinIO、NAS 或公网。

当前输出：

- `quick-3d.glb`：快速几何预览；
- `thumbnail.png`：由已校验 GLB 生成的低精度工程线框缩略图；
- `model-metadata.json`；
- `component-index.json`；
- `quality-report.json`；
- `manifest.json`。

当前 manifest 始终是 `CANDIDATE_UNBOUND`，不能直接发布为正式
`BIM_VIEW READY`。Main 必须在重新校验每个产物的 SHA-256/size 后，将完整
Artifact Set 绑定到精确的 model revision 和 MinIO object version。

## 本地检查

```bash
python -m venv /tmp/zhuoyu-ifc-worker-venv
/tmp/zhuoyu-ifc-worker-venv/bin/pip install -e '.[test]'
BIM_LW_IFC_PYTHON=/tmp/zhuoyu-ifc-worker-venv/bin/python \
  ../../scripts/dev/check-bim-lw2c-ifc-worker.sh
```

## 候选执行

直接运行 Python CLI 仅用于开发调试，`worker-build-id` 必须是生成该
Worker 的完整 Git SHA：

```bash
BIM_LW_WORKER_BUILD_ID="git-<immutable-sha>" \
  zhuoyu-ifc-worker \
  --attempt-root /isolated/attempt \
  --source input/source.ifc \
  --output output/artifact-set \
  --worker-build-id git-<immutable-sha>
```

源 IFC 会先复制到 attempt 私有 `0700` 目录中的 `0400` 快照。

## 隔离容器候选

镜像构建必须从干净、已提交的 checkout（或该提交导出的 `git archive`）执行，
并同时锁定基础镜像 digest 和完整 Git SHA。镜像会把
`WORKER_BUILD_ID` 烘焙成只读运行身份；运行参数与镜像身份不一致时，
Worker 会在读取 IFC 前拒绝任务：

```bash
WORKER_SHA="$(git rev-parse HEAD)"
docker build \
  --build-arg WORKER_BUILD_ID="git-${WORKER_SHA}" \
  -t "zhuoyu-ifc-worker:candidate-${WORKER_SHA}" \
  .

WORKER_IMAGE_ID="$(docker image inspect \
  "zhuoyu-ifc-worker:candidate-${WORKER_SHA}" \
  --format '{{.Id}}')"

zhuoyu-ifc-worker-sandbox \
  --attempt-root /private/attempt \
  --source input/source.ifc \
  --output artifact-set \
  --worker-image "${WORKER_IMAGE_ID}" \
  --worker-build-id "git-${WORKER_SHA}" \
  --runtime docker
```

以上 Docker 命令只用于 macOS Docker Desktop 候选验证。Linux 工作站必须使用
rootless Podman，并由运行账户拥有权限为 `0700` 的独立 attempt 目录：

```bash
zhuoyu-ifc-worker-sandbox \
  --attempt-root /private/attempt \
  --source input/source.ifc \
  --output artifact-set \
  --worker-image "registry.example/ifc-worker@sha256:<digest>" \
  --worker-build-id "git-<full-sha>" \
  --runtime podman
```

容器禁网、只读根文件系统、移除全部 capability，并限制 CPU、RSS、PID、墙钟、
临时磁盘、日志、输入和输出大小。Worker 环境中不得出现 MinIO/S3 凭据；
Main 负责受控下载源对象、复核结果，并在候选产物上传 MinIO 后重新校验每一项
SHA-256 和 size。

正式部署还必须：

- 每个 attempt 使用独立进程/容器；正式并发工作站可再分配独立服务账户；
- 禁止网络；
- 限制 CPU、RSS、PID、墙钟、临时磁盘和输出字节数；
- 由外部 watchdog 终止超时的 IfcOpenShell 原生调用；
- 异常退出后清理私有快照、staging 和孤儿候选产物。
