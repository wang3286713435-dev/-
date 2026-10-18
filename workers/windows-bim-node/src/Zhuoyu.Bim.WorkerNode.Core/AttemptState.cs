namespace Zhuoyu.Bim.WorkerNode.Core;

public enum AttemptState
{
    UNCLAIMED,
    CLAIMED,
    DOWNLOADING,
    CONVERTING,
    UPLOADING,
    AWAITING_PUBLICATION,
    CLEANUP_ALLOWED,
    CLEANING,
    AWAITING_CLEANUP_ACK,
    COMPLETED,
    FAILED,
    CANCELLED,
}
