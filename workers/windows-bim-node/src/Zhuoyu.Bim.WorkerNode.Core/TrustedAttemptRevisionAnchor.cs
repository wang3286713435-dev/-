namespace Zhuoyu.Bim.WorkerNode.Core;

/// <summary>
/// Supplies the minimum attempt revision reconciled from the trusted platform.
/// Only the trusted client assembly may implement and inject this boundary.
/// </summary>
internal interface ITrustedAttemptRevisionAnchor
{
    long ReadMinimumAcceptedRevision(string attemptHandle);
}
