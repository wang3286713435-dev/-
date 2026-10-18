using System.Text;
using Xunit;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core.Tests;

public sealed class FileClaimExchangeJournalTests : IDisposable
{
    private readonly string root = Path.Combine(
        Path.GetTempPath(),
        "zhuoyu-claim-journal-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public void ClaimJournalValidatesAnEmptyProtectedTemporaryBeforeWriting()
    {
        Directory.CreateDirectory(root);
        var security = new RecordingRepositoryFileSecurity();
        FileClaimExchangeJournal journal = FileClaimExchangeJournal.CreateForTesting(
            root,
            new Base64Protector(),
            security);

        journal.Begin(Request('9'));

        int prepared = security.Events.IndexOf("prepare:Temporary:0");
        int validated = security.Events.IndexOf("validate:Temporary:0");
        Assert.True(prepared >= 0);
        Assert.True(validated > prepared);
    }

    [Fact]
    public void ReopensTheExactPendingRequestAfterProcessRestart()
    {
        AttemptClaimRequest request = Request('1');
        FileClaimExchangeJournal first = Journal();

        ClaimExchange pending = first.Begin(request);
        FileClaimExchangeJournal restarted = Journal();
        ClaimExchange recovered = Assert.IsType<ClaimExchange>(
            restarted.Load(request.NodeId));

        Assert.Equal(request.Metadata.RequestId, pending.Request.Metadata.RequestId);
        Assert.Equal(request.Metadata.RequestId, recovered.Request.Metadata.RequestId);
        Assert.Equal(
            BimWorkerProtocolJson.Serialize(request),
            BimWorkerProtocolJson.Serialize(recovered.Request));
        Assert.Null(recovered.Response);
    }

    [Fact]
    public void PersistsTheResponseUntilTheAttemptHasBeenAdopted()
    {
        AttemptClaimRequest request = Request('2');
        AttemptClaimResponse response = new(
            request.Metadata,
            ClaimDisposition.NO_WORK,
            null,
            null,
            request.Metadata.SentAt.AddSeconds(30));
        FileClaimExchangeJournal journal = Journal();
        journal.Begin(request);

        journal.RecordResponse(request.NodeId, request.Metadata.RequestId, response);

        ClaimExchange recovered = Assert.IsType<ClaimExchange>(
            Journal().Load(request.NodeId));
        Assert.Equal(response, recovered.Response);

        journal.Complete(
            request.NodeId,
            request.Metadata.RequestId,
            ClaimAdoptionProof.ForNonClaim(response));
        Assert.Null(Journal().Load(request.NodeId));
    }

    [Fact]
    public void ClaimedResponseRequiresTheExactPersistedAttemptBinding()
    {
        AttemptClaimRequest request = Request('6');
        AttemptClaimResponse response = ClaimedResponse(request);

        Assert.Throws<InvalidOperationException>(() =>
            ClaimAdoptionProof.ForPersistedAttempt(
                response,
                new VersionedAttemptSnapshot(0, AttemptSnapshot.Unclaimed)));

        ClaimedAttempt claimed = response.ClaimedAttempt!;
        var binding = new AttemptBinding(
            claimed.NodeId,
            claimed.AttemptHandle,
            claimed.LeaseEpoch,
            claimed.FencingTokenDigest);
        AttemptSnapshot snapshot = AttemptStateMachine.Claim(
            AttemptSnapshot.Unclaimed,
            binding);
        ClaimAdoptionProof proof = ClaimAdoptionProof.ForPersistedAttempt(
            response,
            new VersionedAttemptSnapshot(0, snapshot));
        FileClaimExchangeJournal journal = Journal();
        journal.Begin(request);
        journal.RecordResponse(request.NodeId, request.Metadata.RequestId, response);

        journal.Complete(request.NodeId, request.Metadata.RequestId, proof);

        Assert.Null(Journal().Load(request.NodeId));
    }

    [Fact]
    public void RejectsReplacingAnUnfinishedRequestWithANewIdentity()
    {
        FileClaimExchangeJournal journal = Journal();
        journal.Begin(Request('3'));

        InvalidOperationException error = Assert.Throws<InvalidOperationException>(
            () => journal.Begin(Request('4')));

        Assert.Contains("unfinished claim exchange", error.Message);
    }

    [Fact]
    public void DoesNotPersistNodeOrRequestIdentityInPlaintext()
    {
        AttemptClaimRequest request = Request('5');
        FileClaimExchangeJournal journal = Journal();
        journal.Begin(request);

        string stored = string.Join(
            "\n",
            Directory.EnumerateFiles(root)
                .Where(path => path.EndsWith(".claim", StringComparison.Ordinal))
                .Select(File.ReadAllText));

        Assert.DoesNotContain(request.NodeId, stored);
        Assert.DoesNotContain(request.Metadata.RequestId, stored);
    }

    [Fact]
    public void CommitsAndRetiresTheJournalThroughTheDurableAtomicPort()
    {
        var atomic = new RecordingDurableAtomicFileSystem();
        AttemptClaimRequest request = Request('7');
        AttemptClaimResponse response = new(
            request.Metadata,
            ClaimDisposition.NO_WORK,
            null,
            null,
            request.Metadata.SentAt.AddSeconds(30));
        Directory.CreateDirectory(root);
        FileClaimExchangeJournal journal = FileClaimExchangeJournal.CreateForTesting(
            root,
            new Base64Protector(),
            durableFileSystem: atomic);

        journal.Begin(request);
        journal.RecordResponse(request.NodeId, request.Metadata.RequestId, response);
        journal.Complete(
            request.NodeId,
            request.Metadata.RequestId,
            ClaimAdoptionProof.ForNonClaim(response));

        Assert.Equal(2, atomic.Commits);
        Assert.Equal(1, atomic.Retirements);
        Assert.Null(journal.Load(request.NodeId));
    }

    [Fact]
    public void ACrashAfterDurableRetirementCannotReplayTheOldClaim()
    {
        AttemptClaimRequest request = Request('8');
        FileClaimExchangeJournal journal = Journal();
        journal.Begin(request);
        string live = Assert.Single(
            Directory.EnumerateFiles(root, "*.claim", SearchOption.TopDirectoryOnly));
        string retired = live + ".retired-crash";
        File.Move(live, retired);

        Assert.Null(Journal().Load(request.NodeId));
        Assert.True(File.Exists(retired));
    }

    public void Dispose()
    {
        if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
    }

    private FileClaimExchangeJournal Journal()
    {
        Directory.CreateDirectory(root);
        return FileClaimExchangeJournal.CreateForTesting(
            root,
            new Base64Protector());
    }

    private static AttemptClaimRequest Request(char value) => new(
        new Metadata(
            BimWorkerProtocolV1.Version,
            Handle("bimrequest_", value),
            DateTimeOffset.Parse("2026-08-08T02:00:00Z")),
        Handle("bimnode_", 'a'),
        Digest('b'),
        [NodeCapability.IFC_OPEN_SOURCE],
        availableRvtSlots: 0,
        availableIfcSlots: 1);

    private static AttemptClaimResponse ClaimedResponse(
        AttemptClaimRequest request)
    {
        DateTimeOffset issuedAt = request.Metadata.SentAt;
        var source = new SourceDescriptor(
            Handle("bimsource_", 'c'),
            Handle("bimproject_", 'd'),
            Handle("bimmodel_", 'e'),
            Handle("bimfile_", 'f'),
            Handle("bimrevision_", '1'),
            Digest('2'),
            SourceFormat.IFC,
            1024,
            Digest('3'),
            "application/ifc");
        var claimed = new ClaimedAttempt(
            Handle("bimcred_", '4'),
            request.NodeId,
            Handle("bimjob_", '5'),
            Handle("bimattempt_", '6'),
            NodeCapability.IFC_OPEN_SOURCE,
            7,
            Digest('7'),
            issuedAt,
            issuedAt.AddMinutes(5),
            source);
        var packagePlan = new ArtifactPackagePlan(
            BimWorkerProtocolV1.ExactSourcePackageSchemaVersion,
            Enum.GetValues<BimArtifactPayloadSlot>(),
            Digest('8'));
        var execution = new AttemptExecutionDescriptor(
            1,
            BimProfile.BIM_VIEW,
            "IFC_OPEN_SOURCE",
            Digest('9'),
            packagePlan);
        return new AttemptClaimResponse(
            request.Metadata,
            ClaimDisposition.CLAIMED,
            claimed,
            execution,
            null);
    }

    private static string Handle(string prefix, char value) =>
        prefix + new string(value, 64);

    private static string Digest(char value) => new(value, 64);

    private sealed class Base64Protector : ISensitiveValueProtector
    {
        public string Protect(string plaintext, string purpose) =>
            Convert.ToBase64String(Encoding.UTF8.GetBytes(purpose + "\n" + plaintext));

        public string Unprotect(string protectedValue, string purpose)
        {
            string decoded = Encoding.UTF8.GetString(
                Convert.FromBase64String(protectedValue));
            string prefix = purpose + "\n";
            if (!decoded.StartsWith(prefix, StringComparison.Ordinal))
            {
                throw new InvalidDataException("Protection purpose mismatch.");
            }

            return decoded[prefix.Length..];
        }
    }

    private sealed class RecordingDurableAtomicFileSystem
        : IDurableAtomicFileSystem
    {
        public int Commits { get; private set; }

        public int Retirements { get; private set; }

        public void Commit(string temporaryPath, string destinationPath)
        {
            Commits++;
            PortableDurableAtomicFileSystem.Instance.Commit(
                temporaryPath,
                destinationPath);
        }

        public void Retire(string path, string retiredPath)
        {
            Retirements++;
            PortableDurableAtomicFileSystem.Instance.Retire(path, retiredPath);
        }
    }

    private sealed class RecordingRepositoryFileSecurity
        : IAttemptRepositoryFileSecurity
    {
        internal List<string> Events { get; } = [];

        public void PreparePath(
            string rootDirectory,
            string path,
            AttemptRepositoryPathKind kind)
        {
            PortableAttemptRepositoryFileSecurity.Instance.PreparePath(
                rootDirectory,
                path,
                kind);
            long length = File.Exists(path) ? new FileInfo(path).Length : -1;
            Events.Add($"prepare:{kind}:{length}");
        }

        public void ValidatePath(
            string rootDirectory,
            string path,
            AttemptRepositoryPathKind kind)
        {
            PortableAttemptRepositoryFileSecurity.Instance.ValidatePath(
                rootDirectory,
                path,
                kind);
            long length = File.Exists(path) ? new FileInfo(path).Length : -1;
            Events.Add($"validate:{kind}:{length}");
        }
    }
}
