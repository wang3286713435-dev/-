from pathlib import Path


def test_containerfile_builds_a_non_root_credential_free_worker() -> None:
    source = (
        Path(__file__).resolve().parents[1] / "Dockerfile"
    ).read_text(encoding="utf-8")

    assert (
        "ARG PYTHON_BASE_IMAGE=python@sha256:"
        "57cd7c3a7a273101a6485ba99423ee568157882804b1124b4dd04266317710de"
    ) in source
    assert "FROM ${PYTHON_BASE_IMAGE}" in source
    assert "ARG WORKER_BUILD_ID" in source
    assert "@sha256:" in source
    assert "git-[0-9a-f]{40}" in source
    assert "BIM_LW_WORKER_BUILD_ID=${WORKER_BUILD_ID}" in source
    assert "USER 65532:65532" in source
    assert 'ENTRYPOINT ["zhuoyu-ifc-worker"]' in source
    assert "AWS_ACCESS_KEY_ID" not in source
    assert "MINIO_SECRET_KEY" not in source


def test_package_exposes_a_dedicated_analysis_evidence_entrypoint() -> None:
    source = (
        Path(__file__).resolve().parents[1] / "pyproject.toml"
    ).read_text(encoding="utf-8")

    assert (
        'zhuoyu-ifc-evidence = "zhuoyu_ifc_worker.evidence_cli:entrypoint"'
        in source
    )
