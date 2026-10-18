using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed record WorkerAttemptContext
{
    public WorkerAttemptContext(
        WorkerBinding binding,
        string attemptCredential)
    {
        Binding = binding ?? throw new ArgumentNullException(nameof(binding));
        AttemptCredential = ProtocolWireValidation.RequireHandle(
            attemptCredential,
            "bimcred_",
            nameof(attemptCredential));
    }

    public WorkerBinding Binding { get; }

    public string AttemptCredential { get; }

    public override string ToString() =>
        $"WorkerAttemptContext {{ Binding = {Binding}, AttemptCredential = [REDACTED] }}";
}
