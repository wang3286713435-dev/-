using System.Net;
using System.Net.Http.Headers;
using System.Text;
using Zhuoyu.Bim.WorkerNode.Protocol.V1;

namespace Zhuoyu.Bim.WorkerNode.Core;

public sealed class BimWorkerTrustedClientException : Exception
{
    internal BimWorkerTrustedClientException(string code)
        : base("The trusted BIM worker request failed safely (" + code + ").")
    {
        Code = code;
    }

    public string Code { get; }

    internal static BimWorkerTrustedClientException Http(HttpStatusCode status) =>
        new("HTTP_" + ((int)status).ToString(
            System.Globalization.CultureInfo.InvariantCulture));
}

public sealed partial class BimWorkerTrustedClient
{
    private async Task<TResponse> PostJsonAsync<TRequest, TResponse>(
        string route,
        TRequest request,
        CancellationToken cancellationToken)
    {
        using HttpResponseMessage response = await SendJsonAsync(
            HttpMethod.Post,
            route,
            request,
            cancellationToken).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode)
        {
            throw await ReadFailureAsync(response, cancellationToken)
                .ConfigureAwait(false);
        }
        string json = await response.Content.ReadAsStringAsync(
            cancellationToken).ConfigureAwait(false);
        try
        {
            return BimWorkerProtocolJson.Deserialize<TResponse>(json);
        }
        catch (Exception error) when (
            error is System.Text.Json.JsonException
            or ArgumentException
            or InvalidOperationException)
        {
            throw new BimWorkerTrustedClientException(
                "PROTOCOL_RESPONSE_INVALID");
        }
    }

    private static async Task<BimWorkerTrustedClientException> ReadFailureAsync(
        HttpResponseMessage response,
        CancellationToken cancellationToken)
    {
        try
        {
            string json = await response.Content.ReadAsStringAsync(
                cancellationToken).ConfigureAwait(false);
            ErrorEnvelope envelope = BimWorkerProtocolJson.Deserialize<
                ErrorEnvelope>(json);
            return new BimWorkerTrustedClientException(envelope.RawCode);
        }
        catch (Exception error) when (
            error is System.Text.Json.JsonException
                or ArgumentException
                or InvalidOperationException)
        {
            return BimWorkerTrustedClientException.Http(response.StatusCode);
        }
    }

    private async Task<HttpResponseMessage> SendJsonAsync<TRequest>(
        HttpMethod method,
        string route,
        TRequest request,
        CancellationToken cancellationToken)
    {
        string json = BimWorkerProtocolJson.Serialize(request);
        using var message = new HttpRequestMessage(method, route)
        {
            Content = new StringContent(
                json,
                Encoding.UTF8,
                "application/json"),
        };
        message.Headers.Accept.Add(
            new MediaTypeWithQualityHeaderValue("application/json"));
        return await transport.Client.SendAsync(
            message,
            HttpCompletionOption.ResponseHeadersRead,
            cancellationToken).ConfigureAwait(false);
    }
}
