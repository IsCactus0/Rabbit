
using Microsoft.Extensions.Options;
using System.Globalization;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Rabbit.Api.Integrations.LibreLinkUp;

public sealed record LibreGlucoseReading(
    DateTimeOffset MeasuredAt,
    double MgDl,
    string Kind) {
    // Kind of the connection's current reading; the graph's points are GraphKind.
    public const string CurrentKind = "Current";
    public const string GraphKind = "Graph";

    public double MmolL =>
        Math.Round(MgDl / 18.01559, 1);
}

public sealed record LibreGlucoseSnapshot(
    LibreGlucoseReading Latest,
    IReadOnlyList<LibreGlucoseReading> History);

internal sealed record LibreLinkUpSession(
    Uri Host,
    string Token,
    string AccountID,
    DateTimeOffset ExpiresAt);

public sealed class LibreLinkUpClient {
    private readonly LibreLinkUpOptions _options;
    private readonly IHttpClientFactory _httpFactory;
    private readonly ILogger<LibreLinkUpClient> _logger;
    private readonly SemaphoreSlim _sessionLock = new(1, 1);

    private LibreLinkUpSession? _session;

    public LibreLinkUpClient(
        IHttpClientFactory httpFactory,
        IOptions<LibreLinkUpOptions> options,
        ILogger<LibreLinkUpClient> logger) {
        _httpFactory = httpFactory;
        _options = options.Value;
        _logger = logger;
    }

    public async Task<LibreGlucoseSnapshot> FetchAsync(
        CancellationToken cancellationToken = default) {

        LibreLinkUpSession session =
            await GetSessionAsync(cancellationToken);

        try {
            return await FetchWithSessionAsync(
                session,
                cancellationToken);
        } catch (HttpRequestException exception)
              when (exception.StatusCode ==
                    System.Net.HttpStatusCode.Unauthorized) {
            _logger.LogWarning(
                "LibreLinkUp rejected the cached session. " +
                "Re-authenticating.");

            await InvalidateSessionAsync(
                session,
                cancellationToken);

            LibreLinkUpSession refreshedSession =
                await GetSessionAsync(cancellationToken);

            // Retry once only.
            return await FetchWithSessionAsync(
                refreshedSession,
                cancellationToken);
        }
    }

    private async Task InvalidateSessionAsync(
        LibreLinkUpSession session,
        CancellationToken cancellationToken) {

        await _sessionLock.WaitAsync(cancellationToken);

        try {
            // Another request may already have refreshed
            // the session. Don't discard its replacement.
            if (ReferenceEquals(_session, session))
                _session = null;
        } finally {
            _sessionLock.Release();
        }
    }

    private async Task<LibreGlucoseSnapshot> FetchWithSessionAsync(
        LibreLinkUpSession session,
        CancellationToken cancellationToken) {

        Uri host = session.Host;
        string token = session.Token;
        string accountID = session.AccountID;

        // Retrieve accounts sharing their readings.
        using JsonDocument connections = await SendAsync(
            HttpMethod.Get,
            new Uri(host, "llu/connections"),
            null,
            token,
            accountID,
            cancellationToken);

        JsonElement patients =
            connections.RootElement.GetProperty("data");

        if (patients.ValueKind != JsonValueKind.Array ||
            patients.GetArrayLength() == 0)
            throw new InvalidOperationException(
                "No LibreLinkUp connections found.");

        string patientID;

        if (!string.IsNullOrWhiteSpace(_options.PatientID)) {
            patientID = _options.PatientID;

            bool found = patients.EnumerateArray().Any(
                p => p.GetProperty("patientId").GetString()
                    == patientID);

            if (!found)
                throw new InvalidOperationException(
                    "Configured patient was not found.");
        } else if (patients.GetArrayLength() == 1) {
            patientID = patients[0]
                .GetProperty("patientId")
                .GetString()!;
        } else {
            throw new InvalidOperationException(
                "Multiple LibreLinkUp connections found. " +
                "Configure LibreLinkUp:PatientID.");
        }

        // Retrieve current and historical measurements.
        using JsonDocument graph = await SendAsync(
            HttpMethod.Get,
            new Uri(
                host,
                $"llu/connections/" +
                $"{Uri.EscapeDataString(patientID)}/graph"),
            null,
            token,
            accountID,
            cancellationToken);

        JsonElement data =
            graph.RootElement.GetProperty("data");

        LibreGlucoseReading latest = ParseReading(
            data.GetProperty("connection")
                .GetProperty("glucoseMeasurement"),
            LibreGlucoseReading.CurrentKind);

        List<LibreGlucoseReading> history = data
            .GetProperty("graphData")
            .EnumerateArray()
            .Select(item => ParseReading(item, LibreGlucoseReading.GraphKind))
            .OrderBy(item => item.MeasuredAt)
            .ToList();

        return new LibreGlucoseSnapshot(
            latest,
            history);
    }

    private async Task<LibreLinkUpSession> LoginAsync(
        CancellationToken cancellationToken) {

        if (string.IsNullOrWhiteSpace(_options.Email) ||
            string.IsNullOrWhiteSpace(_options.Password))
            throw new InvalidOperationException(
                "LibreLinkUp credentials are missing.");

        Uri host = new("https://api-au.libreview.io/");

        // Allow one regional redirect.
        for (int attempt = 0; attempt < 2; attempt++) {
            using JsonDocument login = await SendAsync(
                HttpMethod.Post,
                new Uri(host, "llu/auth/login"),
                new {
                    email = _options.Email,
                    password = _options.Password
                },
                null,
                null,
                cancellationToken);

            JsonElement data =
                login.RootElement.GetProperty("data");

            if (data.TryGetProperty(
                    "redirect", out JsonElement redirect) &&
                redirect.ValueKind == JsonValueKind.True) {
                string region = data
                    .GetProperty("region")
                    .GetString()!
                    .ToLowerInvariant();

                if (!Regex.IsMatch(
                        region, "^[a-z0-9]{2,8}$"))
                    throw new InvalidOperationException(
                        "Invalid LibreLinkUp region.");

                host = new Uri(
                    $"https://api-{region}.libreview.io/");

                continue;
            }

            JsonElement authTicket =
                data.GetProperty("authTicket");

            string token = authTicket
                .GetProperty("token")
                .GetString()!;

            long expiresUnix = authTicket
                .GetProperty("expires")
                .GetInt64();

            DateTimeOffset expiresAt =
                DateTimeOffset.FromUnixTimeSeconds(expiresUnix);

            string userID = data
                .GetProperty("user")
                .GetProperty("id")
                .GetString()!;

            if (string.IsNullOrWhiteSpace(token) ||
                string.IsNullOrWhiteSpace(userID))
                throw new InvalidOperationException(
                    "Incomplete LibreLinkUp session.");

            // Authenticated requests require SHA256(userID).
            byte[] hash = SHA256.HashData(
                Encoding.UTF8.GetBytes(userID));

            string accountID = Convert
                .ToHexString(hash)
                .ToLowerInvariant();

            return new LibreLinkUpSession(
                host,
                token,
                accountID,
                expiresAt);
        }

        throw new InvalidOperationException(
            "Too many LibreLinkUp regional redirects.");
    }

    private async Task<JsonDocument> SendAsync(
        HttpMethod method,
        Uri url,
        object? body,
        string? token,
        string? accountID,
        CancellationToken cancellationToken) {

        using HttpRequestMessage request = new(method, url);

        request.Headers.TryAddWithoutValidation(
            "product", "llu.android");

        request.Headers.TryAddWithoutValidation(
            "version", _options.Version);

        request.Headers.Accept.Add(
            new MediaTypeWithQualityHeaderValue(
                "application/json"));

        request.Headers.UserAgent.ParseAdd(
            "Rabbit/0.1");

        if (token is not null)
            request.Headers.Authorization =
                new AuthenticationHeaderValue(
                    "Bearer", token);

        if (accountID is not null)
            request.Headers.TryAddWithoutValidation(
                "account-id", accountID);

        if (body is not null)
            request.Content = JsonContent.Create(body);

        using HttpClient http =
            _httpFactory.CreateClient("LibreLinkUp");

        using HttpResponseMessage response =
            await http.SendAsync(
                request, cancellationToken);

        if ((int)response.StatusCode == 429 ||
            (int)response.StatusCode == 430)
            throw new HttpRequestException(
                "LibreLinkUp has rate-limited requests.");

        if (!response.IsSuccessStatusCode) {
            string operation = url.AbsolutePath switch {
                "/llu/auth/login" => "Login",
                "/llu/connections" => "Connections",
                string path when path.EndsWith("/graph") => "Graph",
                _ => "Unknown"
            };

            int? abbottStatus = null;
            string? minimumVersion = null;

            try {
                using Stream stream2 = await response.Content
                    .ReadAsStreamAsync(cancellationToken);

                using JsonDocument error =
                    await JsonDocument.ParseAsync(
                        stream2,
                        cancellationToken: cancellationToken);

                JsonElement root = error.RootElement;

                if (root.TryGetProperty(
                    "status", out JsonElement status2) &&
                    status2.ValueKind == JsonValueKind.Number) {
                    abbottStatus = status2.GetInt32();
                }

                if (root.TryGetProperty(
                    "data", out JsonElement data) &&
                    data.ValueKind == JsonValueKind.Object &&
                    data.TryGetProperty(
                        "minimumVersion", out JsonElement version)) {
                    minimumVersion = version.GetString();
                }
            } catch (JsonException) {
                // The error response wasn't JSON.
            }

            string contentType =
                response.Content.Headers.ContentType?.MediaType
                ?? "Unknown";

            string server =
                response.Headers.Server.ToString();

            string mitigation = "None";

            if (response.Headers.TryGetValues(
                "cf-mitigated",
                out IEnumerable<string>? values)) {
                mitigation = string.Join(", ", values);
            }

            throw new HttpRequestException(
                $"LibreLinkUp {operation} failed. " +
                $"Host: {url.Host}, " +
                $"HTTP: {(int)response.StatusCode}, " +
                $"Abbott status: {abbottStatus?.ToString() ?? "N/A"}, " +
                $"Minimum version: {minimumVersion ?? "N/A"}",
                inner: null,
                statusCode: response.StatusCode);
        }

        using Stream stream = await response.Content
            .ReadAsStreamAsync(cancellationToken);

        JsonDocument document =
            await JsonDocument.ParseAsync(
                stream,
                cancellationToken: cancellationToken);

        // Abbott may return an error inside HTTP 200.
        if (document.RootElement.TryGetProperty(
                "status", out JsonElement status) &&
            status.ValueKind == JsonValueKind.Number &&
            status.GetInt32() != 0) {
            int code = status.GetInt32();
            document.Dispose();

            throw new InvalidOperationException(
                $"LibreLinkUp returned API status {code}. " +
                "Check the account in the official app.");
        }

        return document;
    }

    private async Task<LibreLinkUpSession> GetSessionAsync(
        CancellationToken cancellationToken) {

        await _sessionLock.WaitAsync(cancellationToken);

        try {
            // Refresh two minutes before expiration.
            DateTimeOffset minimumExpiry =
                DateTimeOffset.UtcNow.AddMinutes(2);

            if (_session != null &&
                _session.ExpiresAt > minimumExpiry) {
                return _session;
            }

            _logger.LogInformation(
                "Authenticating with LibreLinkUp.");

            LibreLinkUpSession session =
                await LoginAsync(cancellationToken);

            // Only cache a successfully authenticated session.
            _session = session;

            _logger.LogInformation(
                "LibreLinkUp session established. Expires: {Expiry:u}",
                session.ExpiresAt);

            return session;
        } finally {
            _sessionLock.Release();
        }
    }

    private static LibreGlucoseReading ParseReading(
        JsonElement element,
        string kind) {

        string rawTimestamp = element
            .GetProperty("FactoryTimestamp")
            .GetString()!;

        string[] formats =
        {
            "M/d/yyyy h:mm:ss tt",
            "M/d/yyyy H:mm:ss"
        };

        if (!DateTimeOffset.TryParseExact(
                rawTimestamp,
                formats,
                CultureInfo.InvariantCulture,
                DateTimeStyles.AssumeUniversal |
                DateTimeStyles.AdjustToUniversal,
                out DateTimeOffset measuredAt)) {
            throw new FormatException(
                "Unexpected LibreLinkUp timestamp format.");
        }

        double mgDl = element
            .GetProperty("ValueInMgPerDl")
            .GetDouble();

        if (!double.IsFinite(mgDl) || mgDl <= 0)
            throw new FormatException(
                "Invalid LibreLinkUp glucose value.");

        return new LibreGlucoseReading(
            measuredAt,
            mgDl,
            kind);
    }
}
