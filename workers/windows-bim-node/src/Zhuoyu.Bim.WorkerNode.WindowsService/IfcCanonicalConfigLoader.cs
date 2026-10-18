using System.Text;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

internal static class IfcCanonicalConfigLoader
{
    private const int MaximumConfigBytes = 32 * 1024;

    internal static IIfcCanonicalConfigRegistry Load(WorkerNodeOptions options)
    {
        ArgumentNullException.ThrowIfNull(options);
        string root = WorkerNodeOptions.RequireLocalAbsolutePath(
            options.IfcCanonicalConfigDirectory,
            nameof(options.IfcCanonicalConfigDirectory));
        if (!Directory.Exists(root))
        {
            throw new InvalidOperationException(
                "The release-pinned IFC canonical config directory is unavailable.");
        }
        WorkspacePathGuard.RejectExistingLinks(root);

        var configurations = new Dictionary<string, string>(
            StringComparer.Ordinal);
        foreach (string path in Directory.EnumerateFiles(
                     root,
                     "*.json",
                     SearchOption.TopDirectoryOnly)
                 .Order(StringComparer.Ordinal))
        {
            WorkspacePathGuard.RequireWithin(root, path);
            WorkspacePathGuard.RejectExistingLinks(path);
            string digest = Path.GetFileNameWithoutExtension(path);
            if (digest.Length != 64
                || digest.Any(character => character is not (
                    >= '0' and <= '9' or >= 'a' and <= 'f')))
            {
                throw new InvalidDataException(
                    "Each canonical IFC config file name must be its lowercase SHA-256 digest.");
            }
            var info = new FileInfo(path);
            if (!info.Exists || info.Length is < 3 or > MaximumConfigBytes)
            {
                throw new InvalidDataException(
                    "A canonical IFC config file has an invalid bounded size.");
            }
            byte[] encoded = File.ReadAllBytes(path);
            string json;
            try
            {
                json = new UTF8Encoding(
                    encoderShouldEmitUTF8Identifier: false,
                    throwOnInvalidBytes: true).GetString(encoded);
            }
            catch (DecoderFallbackException error)
            {
                throw new InvalidDataException(
                    "A canonical IFC config file is not valid UTF-8.",
                    error);
            }
            if (!configurations.TryAdd(digest, json))
            {
                throw new InvalidDataException(
                    "The canonical IFC config directory contains duplicate digests.");
            }
        }

        return new ReleasePinnedIfcCanonicalConfigRegistry(
            options.IfcCanonicalConfigReleaseIdentity
                ?? throw new InvalidOperationException(
                    "The IFC config release identity is missing."),
            configurations);
    }
}
