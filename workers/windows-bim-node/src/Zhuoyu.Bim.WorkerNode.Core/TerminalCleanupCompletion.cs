namespace Zhuoyu.Bim.WorkerNode.Core;

internal sealed record TerminalCleanupCompletion
{
    internal TerminalCleanupCompletion(
        AttemptState terminalState,
        AttemptBinding binding,
        string jobHandle,
        string authorizationHandle,
        string authorizationDigest,
        string requestId,
        string receiptHandle,
        WorkerCleanupOutcome outcome,
        string localEvidenceDigest,
        string dataHubAcknowledgementDigest,
        DateTimeOffset completedAt,
        DateTimeOffset acceptedAt)
    {
        TerminalState = terminalState is AttemptState.FAILED or AttemptState.CANCELLED
            ? terminalState
            : throw new ArgumentOutOfRangeException(
                nameof(terminalState),
                "Terminal cleanup evidence requires FAILED or CANCELLED state.");
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        JobHandle = ContractValueValidation.RequireOpaqueHandle(
            jobHandle,
            "bimjob_",
            nameof(jobHandle));
        AuthorizationHandle = ContractValueValidation.RequireOpaqueHandle(
            authorizationHandle,
            "bimattemptcleanupauth_",
            nameof(authorizationHandle));
        AuthorizationDigest = ContractValueValidation.RequireLowercaseSha256(
            authorizationDigest,
            nameof(authorizationDigest));
        RequestId = ContractValueValidation.RequireOpaqueHandle(
            requestId,
            "bimrequest_",
            nameof(requestId));
        ReceiptHandle = ContractValueValidation.RequireOpaqueHandle(
            receiptHandle,
            "bimattemptcleanupack_",
            nameof(receiptHandle));
        Outcome = outcome is WorkerCleanupOutcome.DELETED
            or WorkerCleanupOutcome.ALREADY_ABSENT
                ? outcome
                : throw new ArgumentOutOfRangeException(nameof(outcome));
        LocalEvidenceDigest = ContractValueValidation.RequireLowercaseSha256(
            localEvidenceDigest,
            nameof(localEvidenceDigest));
        DataHubAcknowledgementDigest =
            ContractValueValidation.RequireLowercaseSha256(
                dataHubAcknowledgementDigest,
                nameof(dataHubAcknowledgementDigest));
        CompletedAt = completedAt;
        AcceptedAt = CleanupAcknowledgementTiming.IsAcceptedAfterCompletion(
            acceptedAt,
            completedAt)
            ? acceptedAt
            : throw new ArgumentException(
                "Terminal cleanup acceptance exceeds the allowed clock skew.",
                nameof(acceptedAt));
    }

    internal AttemptState TerminalState { get; }

    internal AttemptBinding Binding { get; }

    internal string JobHandle { get; }

    internal string AuthorizationHandle { get; }

    internal string AuthorizationDigest { get; }

    internal string RequestId { get; }

    internal string ReceiptHandle { get; }

    internal WorkerCleanupOutcome Outcome { get; }

    internal string LocalEvidenceDigest { get; }

    internal string DataHubAcknowledgementDigest { get; }

    internal DateTimeOffset CompletedAt { get; }

    internal DateTimeOffset AcceptedAt { get; }
}
