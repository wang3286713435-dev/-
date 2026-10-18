namespace Zhuoyu.Bim.WorkerNode.Core;

/// <summary>
/// Protects sensitive persisted values with authenticated encryption.
/// A production Windows host must use DPAPI; plaintext, encoding-only, or
/// unauthenticated implementations violate this contract.
/// </summary>
public interface ISensitiveValueProtector
{
    string Protect(string plaintext, string purpose);

    string Unprotect(string protectedValue, string purpose);
}
