using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Zhuoyu.Bim.WorkerNode.Protocol.V1;

/// <summary>
/// Frozen JSON configuration for the version-one DataHub/worker protocol.
/// </summary>
public static class BimWorkerProtocolJson
{
    private static readonly JsonSerializerOptions BaseOptions = CreateBaseOptions();

    public static T Deserialize<T>(string json)
    {
        ArgumentNullException.ThrowIfNull(json);
        ValidateSingleValueAndNoDuplicateProperties(json);

        return JsonSerializer.Deserialize<T>(json, BaseOptions)
            ?? throw new JsonException("Protocol payload must not be JSON null.");
    }

    public static string Serialize<T>(T value)
    {
        ArgumentNullException.ThrowIfNull(value);
        return JsonSerializer.Serialize(value, BaseOptions);
    }

    private static JsonSerializerOptions CreateBaseOptions()
    {
        var options = new JsonSerializerOptions
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            PropertyNameCaseInsensitive = false,
            AllowTrailingCommas = false,
            ReadCommentHandling = JsonCommentHandling.Disallow,
            DefaultIgnoreCondition = JsonIgnoreCondition.Never,
            NumberHandling = JsonNumberHandling.Strict,
        };
        options.Converters.Add(new InstantDateTimeOffsetConverter());
        options.Converters.Add(new BimProfileConverter());
        options.Converters.Add(new StrictStringEnumConverterFactory());
        return options;
    }

    private static void ValidateSingleValueAndNoDuplicateProperties(string json)
    {
        JsonDocument document;
        try
        {
            document = JsonDocument.Parse(
                json,
                new JsonDocumentOptions
                {
                    AllowTrailingCommas = false,
                    CommentHandling = JsonCommentHandling.Disallow,
                });
        }
        catch (JsonException error)
        {
            throw new JsonException("Protocol payload is not one complete JSON value.", error);
        }

        using (document)
        {
            RejectDuplicateProperties(document.RootElement, "$");
        }
    }

    private static void RejectDuplicateProperties(JsonElement element, string path)
    {
        if (element.ValueKind == JsonValueKind.Object)
        {
            var names = new HashSet<string>(StringComparer.Ordinal);
            foreach (JsonProperty property in element.EnumerateObject())
            {
                if (!names.Add(property.Name))
                {
                    throw new JsonException(
                        $"Duplicate JSON property '{property.Name}' at {path}.");
                }

                RejectDuplicateProperties(
                    property.Value,
                    path == "$" ? $"$.{property.Name}" : $"{path}.{property.Name}");
            }

            return;
        }

        if (element.ValueKind == JsonValueKind.Array)
        {
            int index = 0;
            foreach (JsonElement item in element.EnumerateArray())
            {
                RejectDuplicateProperties(item, $"{path}[{index}]");
                index++;
            }
        }
    }

    private sealed class InstantDateTimeOffsetConverter
        : JsonConverter<DateTimeOffset>
    {
        private static readonly Regex InstantPattern = new(
            @"\A\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z\z",
            RegexOptions.CultureInvariant);

        public override DateTimeOffset Read(
            ref Utf8JsonReader reader,
            Type typeToConvert,
            JsonSerializerOptions options)
        {
            if (reader.TokenType != JsonTokenType.String)
            {
                throw new JsonException("Instant must be an ISO-8601 string.");
            }

            string? text = reader.GetString();
            if (text is null
                || !InstantPattern.IsMatch(text)
                || !DateTimeOffset.TryParse(
                    text,
                    CultureInfo.InvariantCulture,
                    DateTimeStyles.AssumeUniversal
                        | DateTimeStyles.AdjustToUniversal,
                    out DateTimeOffset value))
            {
                throw new JsonException("Instant must be a valid UTC ISO-8601 value.");
            }

            return value;
        }

        public override void Write(
            Utf8JsonWriter writer,
            DateTimeOffset value,
            JsonSerializerOptions options)
        {
            writer.WriteStringValue(
                value.UtcDateTime.ToString(
                    "yyyy-MM-dd'T'HH:mm:ss.FFFFFFF'Z'",
                    CultureInfo.InvariantCulture));
        }
    }

    private sealed class StrictStringEnumConverterFactory : JsonConverterFactory
    {
        public override bool CanConvert(Type typeToConvert)
        {
            return typeToConvert.IsEnum;
        }

        public override JsonConverter CreateConverter(
            Type typeToConvert,
            JsonSerializerOptions options)
        {
            return (JsonConverter)Activator.CreateInstance(
                typeof(StrictStringEnumConverter<>).MakeGenericType(typeToConvert))!;
        }
    }

    private sealed class BimProfileConverter : JsonConverter<BimProfile>
    {
        public override BimProfile Read(
            ref Utf8JsonReader reader,
            Type typeToConvert,
            JsonSerializerOptions options)
        {
            if (reader.TokenType != JsonTokenType.String)
            {
                throw new JsonException("BimProfile must be a string.");
            }

            string? wireValue = reader.GetString();
            if (string.IsNullOrWhiteSpace(wireValue))
            {
                throw new JsonException("BimProfile must not be blank.");
            }

            string normalized = wireValue.Trim().ToUpperInvariant();
            if (normalized == "IFC_BIM")
            {
                return BimProfile.BIM_VIEW;
            }

            if (!Enum.TryParse(
                normalized,
                ignoreCase: false,
                out BimProfile profile)
                || !Enum.IsDefined(profile))
            {
                throw new JsonException($"Unsupported BimProfile: {wireValue}.");
            }

            return profile;
        }

        public override void Write(
            Utf8JsonWriter writer,
            BimProfile value,
            JsonSerializerOptions options)
        {
            if (!Enum.IsDefined(value))
            {
                throw new JsonException($"Unsupported BimProfile: {value}.");
            }

            writer.WriteStringValue(value.ToString());
        }
    }

    private sealed class StrictStringEnumConverter<TEnum> : JsonConverter<TEnum>
        where TEnum : struct, Enum
    {
        private static readonly IReadOnlyDictionary<string, TEnum> Values =
            Enum.GetValues<TEnum>().ToDictionary(
                value => value.ToString(),
                value => value,
                StringComparer.Ordinal);

        public override TEnum Read(
            ref Utf8JsonReader reader,
            Type typeToConvert,
            JsonSerializerOptions options)
        {
            if (reader.TokenType != JsonTokenType.String)
            {
                throw new JsonException($"{typeof(TEnum).Name} must be a string.");
            }

            string? wireValue = reader.GetString();
            if (wireValue is null || !Values.TryGetValue(wireValue, out TEnum value))
            {
                throw new JsonException(
                    $"Unknown {typeof(TEnum).Name} wire value: {wireValue ?? "<null>"}.");
            }

            return value;
        }

        public override void Write(
            Utf8JsonWriter writer,
            TEnum value,
            JsonSerializerOptions options)
        {
            string? wireValue = Enum.GetName(value);
            if (wireValue is null)
            {
                throw new JsonException(
                    $"Unknown {typeof(TEnum).Name} value: {value}.");
            }

            writer.WriteStringValue(wireValue);
        }
    }
}
