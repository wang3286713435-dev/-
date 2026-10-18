namespace Zhuoyu.Bim.WorkerNode.Core;

public static class BimWorkerRemoteRoutes
{
    public const string Base = "/api/internal/bim-worker/v1";
    public const string SourceTickets = Base + "/source/export-tickets";
    public const string SourceSessions = Base + "/source/transfer-sessions";
    public const string SourceRanges = Base + "/source/ranges";
    public const string ArtifactUploads = Base + "/artifact-uploads";
    public const string NodeRegistration = Base + "/nodes:register";
    public const string NodeHeartbeat = Base + "/nodes:heartbeat";
    public const string NodeDrain = Base + "/nodes:drain";
    public const string AttemptClaim = Base + "/attempts:claim";
    public const string AttemptRecovery = Base + "/attempts:recover";

    public static string AttemptLeaseRenew(string attemptHandle) =>
        Base + "/attempts/" + RequirePathHandle(attemptHandle) + ":heartbeat";

    public static string AttemptFinalStatus(string attemptHandle) =>
        Base + "/attempts/" + RequirePathHandle(attemptHandle) + ":final-status";

    public static string AttemptCancelAcknowledgements(string attemptHandle) =>
        Base + "/attempts/" + RequirePathHandle(attemptHandle)
        + "/cancel-acknowledgements";

    public static string AttemptTerminalCleanupAuthorization(
        string attemptHandle) =>
        Base + "/attempts/" + RequirePathHandle(attemptHandle)
        + "/terminal-cleanup-authorization";

    public static string AttemptTerminalCleanupAcknowledgements(
        string attemptHandle) =>
        Base + "/attempts/" + RequirePathHandle(attemptHandle)
        + "/terminal-cleanup-acknowledgements";

    public static string ArtifactParts(string sessionHandle) =>
        ArtifactUploads + "/" + RequirePathHandle(sessionHandle) + "/parts";

    public static string ArtifactFinalize(string sessionHandle) =>
        ArtifactUploads + "/" + RequirePathHandle(sessionHandle) + ":finalize";

    public static string PublicationStatus(string commandHandle) =>
        Base + "/publications/" + RequirePathHandle(commandHandle);

    public static string CleanupAuthorization(string attemptHandle) =>
        Base + "/attempts/" + RequirePathHandle(attemptHandle)
        + "/cleanup-authorization";

    public static string CleanupAcknowledgements(string attemptHandle) =>
        Base + "/attempts/" + RequirePathHandle(attemptHandle)
        + "/cleanup-acknowledgements";

    private static string RequirePathHandle(string value)
    {
        if (string.IsNullOrWhiteSpace(value)
            || value.IndexOfAny(['/', '\\', '?', '#', '%']) >= 0)
        {
            throw new ArgumentException(
                "The opaque route handle is invalid.",
                nameof(value));
        }

        return value;
    }
}
