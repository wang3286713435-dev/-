ARG PYTHON_BASE_IMAGE=python@sha256:57cd7c3a7a273101a6485ba99423ee568157882804b1124b4dd04266317710de
FROM ${PYTHON_BASE_IMAGE}

ARG PYTHON_BASE_IMAGE
ARG WORKER_BUILD_ID
RUN python -c 'import os,re; assert re.fullmatch(r".+@sha256:[0-9a-f]{64}", os.environ["PYTHON_BASE_IMAGE"]); assert re.fullmatch(r"git-[0-9a-f]{40}", os.environ["WORKER_BUILD_ID"])'

LABEL com.zhuoyu.bim-lw.worker-build-id="${WORKER_BUILD_ID}"

ENV HOME=/home/worker \
    BIM_LW_WORKER_BUILD_ID=${WORKER_BUILD_ID} \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

COPY pyproject.toml README.md /build/
COPY src /build/src
RUN python -m pip install \
      --no-cache-dir \
      --disable-pip-version-check \
      /build \
    && rm -rf /build

WORKDIR /attempt
USER 65532:65532
ENTRYPOINT ["zhuoyu-ifc-worker"]
