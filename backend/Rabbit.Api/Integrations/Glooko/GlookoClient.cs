using Microsoft.Extensions.Options;
using System.Globalization;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Rabbit.Api.Integrations.Glooko;

/// <summary>Glooko refused the account's details, so trying again unchanged would only repeat the refusal.</summary>
public sealed class GlookoSignInException(string message) : Exception(message);

/// <summary>Glooko answered in a form Rabbit doesn't know.</summary>
public sealed class GlookoFormatException(string message) : Exception(message);

/// <summary>One page of a feed and where the next one starts.</summary>
public sealed record GlookoPage(IReadOnlyList<JsonElement> Records, string? LastUpdatedAt, string? LastGuid, bool LastPage);

/// <summary>
/// Reads a Glooko account. Glooko has no public API for individuals: these are the endpoints its own site and app
/// use, and they can change without notice. Apart from signing in, every request is a GET.
/// </summary>
public sealed partial class GlookoClient(
    IHttpClientFactory httpFactory,
    IOptions<GlookoOptions> options,
    TimeProvider time) : IDisposable {
    public const string HttpClientName = "Glooko";
    public const int PageSize = 500;

    private const string RegionLookup = "https://global.api.glooko.com/api/v2/users/region";
    private const string SessionCookie = "_logbook-web_session=";
    private static readonly TimeSpan SessionLifetime = TimeSpan.FromMinutes(50);

    private readonly GlookoOptions _options = options.Value;
    private readonly SemaphoreSlim _sessionLock = new(1, 1);
    private Session? _session;

    private sealed record Session(Uri Host, string Cookie, string PatientCode, DateTimeOffset ExpiresAt);

    public void Dispose() => _sessionLock.Dispose();

    /// <summary>A page of one of the pump feeds, oldest update first, deleted records included.</summary>
    public async Task<GlookoPage> FeedAsync(string path, string property, string lastUpdatedAt, string lastGuid,
        CancellationToken cancellationToken) {
        using JsonDocument page = await GetAsync(_ => path + Query(
            ("lastUpdatedAt", lastUpdatedAt), ("lastGuid", lastGuid),
            ("limit", PageSize.ToString(CultureInfo.InvariantCulture)),
            ("sendSoftDeleted", "true"), ("allDevicesFlag", "true")), cancellationToken);
        JsonElement root = page.RootElement;
        if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty(property, out JsonElement records) ||
            records.ValueKind != JsonValueKind.Array)
            throw new GlookoFormatException($"No {property} list in Glooko's answer.");
        return new GlookoPage(
            records.EnumerateArray().Select(x => x.Clone()).ToList(),
            GlookoJson.Text(root, "lastUpdatedAt"), GlookoJson.Text(root, "lastGuid"),
            root.TryGetProperty("lastPage", out JsonElement last) && last.ValueKind == JsonValueKind.True);
    }

    /// <summary>Chart series between two local times.</summary>
    public async Task<JsonElement> ChartAsync(DateTime fromLocal, DateTime toLocal, IEnumerable<string> series,
        CancellationToken cancellationToken) {
        // Glooko needs the brackets unencoded.
        string names = string.Concat(series.Select(x => $"&series[]={x}"));
        using JsonDocument chart = await GetAsync(patient => "/api/v3/graph/data" + Query(
            ("patient", patient), ("startDate", LocalTime(fromLocal)), ("endDate", LocalTime(toLocal)),
            ("locale", "en-GB"), ("insulinTooltips", "true"), ("filterBgReadings", "false"),
            ("splitByDay", "false")) + names, cancellationToken);
        if (chart.RootElement.ValueKind != JsonValueKind.Object ||
            !chart.RootElement.TryGetProperty("series", out JsonElement found) || found.ValueKind != JsonValueKind.Object)
            throw new GlookoFormatException("No chart series in Glooko's answer.");
        return found.Clone();
    }

    /// <summary>The figures Glooko's summary page shows, for one local day.</summary>
    public async Task<JsonElement> DayStatisticsAsync(DateOnly day, CancellationToken cancellationToken) {
        DateTime start = day.ToDateTime(TimeOnly.MinValue);
        using JsonDocument answer = await GetAsync(patient => "/api/v3/graph/statistics/overall" + Query(
            ("patient", patient), ("startDate", LocalTime(start)),
            ("endDate", LocalTime(start.AddDays(1).AddMilliseconds(-1))),
            ("egv", "false"), ("includeInsulin", "true"), ("includeExercise", "false"),
            ("dow", "monday,tuesday,wednesday,thursday,friday,saturday,sunday"), ("includePumpModes", "true")),
            cancellationToken);
        if (answer.RootElement.ValueKind != JsonValueKind.Object)
            throw new GlookoFormatException("Glooko's statistics weren't an object.");
        return answer.RootElement.Clone();
    }

    /// <summary>
    /// The API address for a host Glooko's region lookup named. Only glooko.com hosts are accepted, because the
    /// password is sent there.
    /// </summary>
    internal static Uri HostFrom(string? address) {
        if (Uri.TryCreate(address, UriKind.Absolute, out Uri? uri) && uri.Scheme == Uri.UriSchemeHttps &&
            GlookoHost().Match(uri.Host) is { Success: true } match) {
            string region = match.Groups[1].Value;
            return new Uri(region is "" or "us" ? "https://api.glooko.com" : $"https://{region}.api.glooko.com");
        }
        throw new GlookoFormatException("Glooko's region lookup named an unexpected server.");
    }

    [GeneratedRegex(@"\A(?:([a-z0-9-]+)\.)?(?:patient-)?api\.glooko\.com\z")]
    private static partial Regex GlookoHost();

    private async Task<JsonDocument> GetAsync(Func<string, string> path, CancellationToken cancellationToken) {
        Session session = await SessionAsync(null, cancellationToken);
        try {
            return await SendAsync(HttpMethod.Get, session.Host, path(session.PatientCode), session.Cookie, null, null, cancellationToken);
        } catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.Unauthorized) {
            // The session ended early. Sign in again, once.
            session = await SessionAsync(session, cancellationToken);
            return await SendAsync(HttpMethod.Get, session.Host, path(session.PatientCode), session.Cookie, null, null, cancellationToken);
        }
    }

    private async Task<Session> SessionAsync(Session? rejected, CancellationToken cancellationToken) {
        await _sessionLock.WaitAsync(cancellationToken);
        try {
            if (_session is null || ReferenceEquals(_session, rejected) || _session.ExpiresAt <= time.GetUtcNow())
                _session = await SignInAsync(cancellationToken);
            return _session;
        } finally {
            _sessionLock.Release();
        }
    }

    private async Task<Session> SignInAsync(CancellationToken cancellationToken) {
        if (string.IsNullOrWhiteSpace(_options.Email) || string.IsNullOrWhiteSpace(_options.Password))
            throw new GlookoSignInException("Glooko:Email and Glooko:Password aren't set.");

        Uri host = string.IsNullOrWhiteSpace(_options.Region)
            ? await FindHostAsync(cancellationToken)
            : HostFrom($"https://{_options.Region.Trim().ToLowerInvariant()}.api.glooko.com");

        string? cookie = null;
        try {
            using JsonDocument answer = await SendAsync(HttpMethod.Post, host, "/api/v3/users/sign_in", null,
                new { user = new { email = _options.Email.Trim(), password = _options.Password } },
                response => cookie = CookieFrom(response), cancellationToken);
            if (new[] { "two_fa_required", "twoFaRequired", "twoFactorRequired" }.Any(name =>
                    answer.RootElement.ValueKind == JsonValueKind.Object &&
                    answer.RootElement.TryGetProperty(name, out JsonElement needed) && needed.ValueKind == JsonValueKind.True))
                throw new GlookoSignInException("The Glooko account needs a two-factor code, which isn't supported.");
        } catch (HttpRequestException e) when (e.StatusCode is HttpStatusCode.Unauthorized or
                                                   HttpStatusCode.Forbidden or HttpStatusCode.UnprocessableEntity) {
            throw new GlookoSignInException($"Glooko refused the sign-in (HTTP {(int)e.StatusCode}).");
        }
        if (cookie is null)
            throw new GlookoFormatException("Glooko's sign-in returned no session.");

        using JsonDocument profile = await SendAsync(HttpMethod.Get, host, "/api/v3/session/users", cookie, null, null, cancellationToken);
        foreach (string owner in new[] { "currentPatient", "currentUser", "patient", "user" })
            if (profile.RootElement.ValueKind == JsonValueKind.Object &&
                profile.RootElement.TryGetProperty(owner, out JsonElement user) && GlookoJson.Text(user, "glookoCode") is { } code)
                return new Session(host, cookie, code, time.GetUtcNow() + SessionLifetime);
        throw new GlookoFormatException("Glooko's profile had no patient code.");
    }

    private async Task<Uri> FindHostAsync(CancellationToken cancellationToken) {
        string hash = Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(_options.Email.Trim().ToLowerInvariant())));
        Uri lookup = new(RegionLookup);
        using JsonDocument answer = await SendAsync(HttpMethod.Get, lookup, $"{lookup.AbsolutePath}?emailHash={hash}", null, null, null, cancellationToken);
        return HostFrom(answer.RootElement.ValueKind == JsonValueKind.Object &&
            answer.RootElement.TryGetProperty("urls", out JsonElement urls) ? GlookoJson.Text(urls, "apiBase") : null);
    }

    /// <summary>Sends one request. Errors carry the path and status only: never the address's query, the body or the cookie.</summary>
    private async Task<JsonDocument> SendAsync(HttpMethod method, Uri host, string pathAndQuery, string? cookie, object? body,
        Action<HttpResponseMessage>? inspect, CancellationToken cancellationToken) {
        using HttpRequestMessage request = new(method, new Uri(host, pathAndQuery));
        string origin = "https://" + host.Host.Replace("api.glooko.com", "my.glooko.com", StringComparison.Ordinal);
        request.Headers.Accept.ParseAdd("application/json");
        request.Headers.UserAgent.ParseAdd("Rabbit/0.1");
        request.Headers.TryAddWithoutValidation("Origin", origin);
        request.Headers.TryAddWithoutValidation("Referer", origin + "/");
        if (cookie is not null) request.Headers.TryAddWithoutValidation("Cookie", cookie);
        if (body is not null) request.Content = JsonContent.Create(body);

        string path = request.RequestUri!.AbsolutePath;
        using HttpClient http = httpFactory.CreateClient(HttpClientName);
        using HttpResponseMessage response = await http.SendAsync(request, cancellationToken);
        if (!response.IsSuccessStatusCode)
            throw new HttpRequestException($"Glooko {path} failed (HTTP {(int)response.StatusCode}).", null, response.StatusCode);
        inspect?.Invoke(response);
        try {
            await using Stream stream = await response.Content.ReadAsStreamAsync(cancellationToken);
            return await JsonDocument.ParseAsync(stream, cancellationToken: cancellationToken);
        } catch (JsonException) {
            throw new GlookoFormatException($"Glooko {path} didn't answer with JSON.");
        }
    }

    private static string? CookieFrom(HttpResponseMessage response) =>
        response.Headers.TryGetValues("Set-Cookie", out IEnumerable<string>? cookies)
            ? cookies.FirstOrDefault(x => x.StartsWith(SessionCookie, StringComparison.Ordinal))?.Split(';')[0]
            : null;

    private static string Query(params (string Name, string Value)[] values) =>
        "?" + string.Join('&', values.Select(x => $"{x.Name}={Uri.EscapeDataString(x.Value)}"));

    /// <summary>Glooko's charts take local clock times written as if they were UTC.</summary>
    private static string LocalTime(DateTime local) =>
        local.ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'", CultureInfo.InvariantCulture);
}
