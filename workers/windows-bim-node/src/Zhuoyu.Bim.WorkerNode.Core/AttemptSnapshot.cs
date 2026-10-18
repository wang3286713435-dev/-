namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed record AttemptSnapshot
{
    internal AttemptSnapshot(
        AttemptState state,
        AttemptBinding? binding,
        PublicationReceipt? publication = null,
        CleanupAuthorization? cleanupAuthorization = null,
        LocalCleanupResult? cleanupResult = null,
        CleanupAcknowledgement? cleanupAcknowledgement = null,
        string? cleanupAcknowledgementRequestId = null,
        TerminalCleanupCompletion? terminalCleanupCompletion = null)
    {
        State = state;
        Binding = binding;
        Publication = publication;
        CleanupAuthorization = cleanupAuthorization;
        CleanupResult = cleanupResult;
        CleanupAcknowledgement = cleanupAcknowledgement;
        CleanupAcknowledgementRequestId = cleanupAcknowledgementRequestId;
        TerminalCleanupCompletion = terminalCleanupCompletion;
    }

    public static AttemptSnapshot Unclaimed { get; } = new(
        AttemptState.UNCLAIMED,
        null);

    public AttemptState State { get; }

    public AttemptBinding? Binding { get; }

    public bool PublicationReady => Publication is not null;

    public PublicationReceipt? Publication { get; }

    public bool CleanupAuthorized => CleanupAuthorization is not null;

    public CleanupAuthorization? CleanupAuthorization { get; }

    public LocalCleanupResult? CleanupResult { get; }

    public CleanupAcknowledgement? CleanupAcknowledgement { get; }

    public string? CleanupAcknowledgementRequestId { get; }

    internal TerminalCleanupCompletion? TerminalCleanupCompletion { get; }
}
