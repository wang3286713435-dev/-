# Scanner Limit Classification

Scope: isolated candidate, no formal release, configuration or migration.
This is a narrow necessary correction under the human instruction to keep
progressing file-usability fixes without redundant local-development stops.
It does not expand the sealed G candidate or approve formal file repair.

## Observed Defect

The isolated ClamAV experiment in evidence commit `16da2ce` proves distinct
transport, engine-size and exceeded-limit responses. Current Java treats
every `stream: ... FOUND` as malware, including the engine's
`Heuristics.Limits.Exceeded.MaxFileSize` capacity alert. That wrongly labels
an uncompleted safety check as malicious content.

## Decision

Preserve all existing SAFE, REJECTED and UNAVAILABLE decisions. Add one
stable scanner code `FIELD_UPLOAD_SCAN_COVERAGE_EXCEEDED`, with decision
UNAVAILABLE, for complete protocol responses identifying an exceeded engine
limit or INSTREAM-size limit. Never approve the file and never return the
raw engine response in a user message.

NAS generation verification maps that code to the already existing
`STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED`. Existing queue policy classifies
that as SAFETY_LIMIT/GOVERNANCE_REQUIRED, not malware or AUTO_RETRY. This
preserves schema compatibility and avoids introducing a new retry state.
Genuine malware still rejects; unreachable, malformed, truncated or timeout
responses remain unavailable. A socket failure that prevents receiving the
limit reply cannot be classified precisely and stays generic unavailable.

No size cap, source reader, mobile upload limit, scanner configuration,
ordinary mirror path, problem-pool record, object or business identity is
changed. This does not solve full-format/large-file coverage on its own.

## TDD and Acceptance

1. Reproduce MaxFileSize being falsely labelled malware, then correct it.
2. Cover other engine-limit families and complete INSTREAM limit responses;
   retain malware, OK, malformed and truncated-response regressions.
3. Prove NAS verification emits the existing coverage code, deletes replay
   temporary files and never returns verified content.
4. Prove queue classification forbids blind automatic/manual retry of the
   known capacity condition.
5. Run affected tests and full clean package. Preserve experiment evidence
   separately from mocked protocol tests. No formal scan or service switch.
