using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using System.ComponentModel;
using System.Security.Authentication;
using Zhuoyu.Bim.WorkerNode.Core;

namespace Zhuoyu.Bim.WorkerNode.WindowsService;

internal sealed class BimWorkerBackgroundService : BackgroundService
{
    internal const int NotConfiguredExitCode = 78;

    private readonly BimWorkerServiceLoop loop;
    private readonly ServiceConfiguration configuration;
    private readonly IHostApplicationLifetime lifetime;
    private readonly ILogger<BimWorkerBackgroundService> logger;

    public BimWorkerBackgroundService(
        BimWorkerServiceLoop loop,
        ServiceConfiguration configuration,
        IHostApplicationLifetime lifetime,
        ILogger<BimWorkerBackgroundService> logger)
    {
        this.loop = loop ?? throw new ArgumentNullException(nameof(loop));
        this.configuration = configuration
            ?? throw new ArgumentNullException(nameof(configuration));
        this.lifetime = lifetime
            ?? throw new ArgumentNullException(nameof(lifetime));
        this.logger = logger ?? throw new ArgumentNullException(nameof(logger));
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        try
        {
            await loop.RunAsync(stoppingToken).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
            when (stoppingToken.IsCancellationRequested)
        {
        }
        catch (Exception error)
        {
            Environment.ExitCode = NotConfiguredExitCode;
            if (error is WorkerServiceStartupException startupFailure)
            {
                logger.LogCritical(
                    "Windows BIM worker stopped after a fatal failure ({FailureType}, {FailureCode}).",
                    error.GetType().Name,
                    startupFailure.Code);
            }
            else if (error is BimWorkerTrustedClientException trustedFailure)
            {
                logger.LogCritical(
                    "Windows BIM worker stopped after a fatal failure ({FailureType}, {FailureCode}).",
                    error.GetType().Name,
                    trustedFailure.Code);
            }
            else if (TryGetSafeFailureCode(error) is string safeFailureCode)
            {
                logger.LogCritical(
                    "Windows BIM worker stopped after a fatal failure ({FailureType}, {FailureCode}).",
                    error.GetType().Name,
                    safeFailureCode);
            }
            else
            {
                logger.LogCritical(
                    "Windows BIM worker stopped after a fatal failure ({FailureType}).",
                    error.GetType().Name);
            }
        }
        finally
        {
            lifetime.StopApplication();
        }
    }

    private static string? TryGetSafeFailureCode(Exception error)
    {
        string? candidate = error switch
        {
            IfcHostOperationException hostFailure => hostFailure.Code,
            HttpRequestException transportFailure =>
                SafeHttpTransportFailureCode(transportFailure),
            _ => error.Data["BimWorkerSafeFailureCode"] as string,
        };
        if (candidate is null
            && error is ArgumentException { ParamName: not null } argument)
        {
            string parameter = string.Concat(argument.ParamName.Where(
                value => char.IsAsciiLetterOrDigit(value) || value == '_'))
                .ToUpperInvariant();
            if (parameter.Length is >= 1 and <= 48)
            {
                candidate = "ARGUMENT_" + parameter;
            }
        }
        if (candidate is null
            || candidate.Length is < 1 or > 64)
        {
            return null;
        }
        foreach (char value in candidate)
        {
            if (value != '_'
                && (value < 'A' || value > 'Z')
                && (value < '0' || value > '9'))
            {
                return null;
            }
        }
        return candidate;
    }

    private static string SafeHttpTransportFailureCode(
        HttpRequestException failure)
    {
        bool authenticationFailure = false;
        Exception? current = failure.InnerException;
        for (int depth = 0; current is not null && depth < 8; depth++)
        {
            if (current is AuthenticationException)
            {
                authenticationFailure = true;
            }
            if (current is Win32Exception win32Failure)
            {
                return "REMOTE_TLS_WIN32_" + unchecked(
                    (uint)win32Failure.NativeErrorCode).ToString(
                        "X8",
                        System.Globalization.CultureInfo.InvariantCulture);
            }
            current = current.InnerException;
        }
        return authenticationFailure
            ? "REMOTE_TLS_AUTHENTICATION_FAILED"
            : "REMOTE_HTTP_TRANSPORT_FAILED";
    }

    public override async Task StopAsync(CancellationToken cancellationToken)
    {
        using var timeout = new CancellationTokenSource(
            configuration.GracefulDrainTimeout);
        using var drain = CancellationTokenSource.CreateLinkedTokenSource(
            cancellationToken,
            timeout.Token);
        try
        {
            await loop.RequestDrainAsync(
                WorkerDrainReason.OPERATOR_REQUEST,
                drain.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (drain.IsCancellationRequested)
        {
            logger.LogWarning(
                "Windows BIM worker drain acknowledgement timed out safely before service cancellation.");
        }
        catch (Exception error) when (error is
            IOException
            or TimeoutException
            or BimWorkerTrustedClientException
            or InvalidOperationException)
        {
            logger.LogWarning(
                "Windows BIM worker drain failed safely ({FailureType}) before service cancellation.",
                error.GetType().Name);
        }

        await base.StopAsync(cancellationToken).ConfigureAwait(false);
    }

    public override void Dispose()
    {
        base.Dispose();
        loop.DisposeAsync().AsTask().GetAwaiter().GetResult();
    }
}
