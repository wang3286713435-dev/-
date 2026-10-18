from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def test_containerfile_is_pinned_multistage_amd64_and_non_root() -> None:
    source = (ROOT / "Containerfile").read_text(encoding="utf-8")

    assert source.startswith(
        "# syntax=docker/dockerfile:1.7@sha256:"
        "a57df69d0ea827fb7266491f2813635de6f17269be881f696fbfdf2d83dda33e"
    )
    assert "FROM --platform=$BUILDPLATFORM node:24.14.1-bookworm-slim@sha256:" in source
    assert " AS fragments-build" in source
    assert "FROM --platform=$TARGETPLATFORM node:24.14.1-bookworm-slim@sha256:" in source
    assert " AS node-runtime" in source
    assert "FROM --platform=$TARGETPLATFORM python@sha256:" in source
    assert " AS runtime" in source
    assert "TARGETARCH=amd64" in source
    assert "pnpm install --frozen-lockfile --ignore-scripts" in source
    assert "pnpm prune --prod" in source
    assert "COPY --from=fragments-build" in source
    assert "COPY --from=node-runtime" in source
    assert "USER 65532:65532" in source
    assert 'ENTRYPOINT ["/opt/zhuoyu/bin/convert-ifc"]' in source
    assert "SOURCE_WORKTREE_COMMIT=526c9e2c8d06d9dcc911981295495c8bd9abcda8" in source
    assert "curl" not in source
    assert "wget" not in source
    assert "git clone" not in source


def test_docker_context_allows_only_the_two_workers_and_composite_entrypoint() -> None:
    source = (ROOT / "Containerfile.dockerignore").read_text(encoding="utf-8")

    assert source.startswith("**\n")
    assert "!ifc-open-shell-worker/src/**" in source
    assert "!bim-fragments-worker/src/**" in source
    assert (
        "!windows-bim-node/composite-ifc-worker/entrypoint/convert_ifc.py"
        in source
    )
    assert "node_modules" not in source
    assert "dist" not in source
    assert "evidence" not in source
