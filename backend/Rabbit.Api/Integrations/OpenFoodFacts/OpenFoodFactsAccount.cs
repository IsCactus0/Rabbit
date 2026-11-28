using System.Net;
using System.Net.Http.Headers;
using System.Text.Json;
using Microsoft.Data.Sqlite;

namespace Rabbit.Api.Integrations.OpenFoodFacts;

/// <summary>
/// Rabbit's own Open Food Facts account (<see cref="OpenFoodFactsOptions.Username"/> and
/// <see cref="OpenFoodFactsOptions.Password"/>), optional. Open Food Facts serves anonymous visitors last when it's busy
/// ("Registered users are not subject to request limits and get priority access during peak times"), so when an account
/// is set, the server signs in once (POST cgi/auth.pl, as the official apps do) and sends the session cookie with its
/// barcode lookups and searches (<see cref="OpenFoodFactsSessionHandler"/>).
/// <list type="bullet">
/// <item>The session is kept in barcodes.db, so restarts and deploys reuse it: Open Food Facts allows only a few
/// sessions per account, and a session must be used from the same IP address (the server's).</item>
/// <item>A session that's turned away is dropped and signed in again, but no more often than every
/// <see cref="OpenFoodFactsOptions.SignInRetryMinutes"/>, and a refused sign-in (wrong password) isn't retried until
/// then either. Without a session, requests simply go out anonymously, as before.</item>
/// <item>The password only ever goes to Open Food Facts' sign-in, in the body of an HTTPS request; it's never logged.</item>
/// </list>
/// </summary>
public sealed class OpenFoodFactsAccount(
    IHttpClientFactory httpClients,
    OpenFoodFactsOptions options,
    string cachePath,
    TimeProvider time,
    ILogger<OpenFoodFactsAccount> logger) {
    /// <summary>The client for signing in: no session handler (it's what makes the session).</summary>
    public const string SignInClientName = "OpenFoodFactsSignIn";

    private readonly SemaphoreSlim gate = new(1, 1);
    private bool loaded;
    private string? cookie;
    private DateTimeOffset cookieAt;
    private DateTimeOffset lastSignIn = DateTimeOffset.MinValue;

    public bool Configured => !string.IsNullOrWhiteSpace(options.Username) && !string.IsNullOrEmpty(options.Password);

    private TimeSpan Retry => TimeSpan.FromMinutes(options.SignInRetryMinutes);

    /// <summary>The session cookie to send ("session=…"), signing in first if needed; null to go anonymously.</summary>
    public async Task<string?> CookieAsync(CancellationToken cancellationToken) {
        if (!Configured) return null;
        if (Volatile.Read(ref cookie) is { } current) return current;
        await gate.WaitAsync(cancellationToken);
        try {
            if (!loaded) {
                loaded = true;
                (cookie, cookieAt) = Load();
                if (cookie is not null) return cookie;
            }
            if (cookie is not null) return cookie;
            if (time.GetUtcNow() - lastSignIn < Retry) return null;
            lastSignIn = time.GetUtcNow();
            string? signedIn = await SignInAsync(cancellationToken);
            if (signedIn is not null) {
                cookie = signedIn;
                cookieAt = time.GetUtcNow();
                Save(signedIn, cookieAt);
            }
            return cookie;
        } finally {
            gate.Release();
        }
    }

    /// <summary>
    /// Open Food Facts turned a request made with <paramref name="used"/> away: the session is dropped (so the next
    /// request signs in again, when allowed), unless it's brand new, which means the refusal wasn't about the session.
    /// </summary>
    public void Rejected(string used) {
        if (!string.Equals(Volatile.Read(ref cookie), used, StringComparison.Ordinal)) return;
        if (time.GetUtcNow() - cookieAt < TimeSpan.FromMinutes(5)) return;
        logger.LogInformation("Open Food Facts turned a signed-in request away; signing in again when next allowed.");
        Volatile.Write(ref cookie, null);
        Delete();
    }

    /// <summary>The session cookie from a successful sign-in, else null (with the reason logged).</summary>
    private async Task<string?> SignInAsync(CancellationToken cancellationToken) {
        try {
            HttpClient http = httpClients.CreateClient(SignInClientName);
            using FormUrlEncodedContent form = new(new Dictionary<string, string> {
                ["user_id"] = options.Username!.Trim(),
                ["password"] = options.Password!,
                ["body"] = "1",
            });
            using HttpRequestMessage request = new(HttpMethod.Post, new Uri(new Uri(options.BaseUrl), "cgi/auth.pl")) { Content = form };
            request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
            using HttpResponseMessage response = await http.SendAsync(request, cancellationToken);
            string body = await response.Content.ReadAsStringAsync(cancellationToken);

            int status = 0;
            string? verbose = null;
            try {
                using JsonDocument document = JsonDocument.Parse(body);
                JsonElement root = document.RootElement;
                if (root.ValueKind == JsonValueKind.Object) {
                    if (root.TryGetProperty("status", out JsonElement s)) {
                        status = s.ValueKind == JsonValueKind.Number ? s.GetInt32()
                            : s.ValueKind == JsonValueKind.String && int.TryParse(s.GetString(), out int parsed) ? parsed : 0;
                    }
                    if (root.TryGetProperty("status_verbose", out JsonElement v) && v.ValueKind == JsonValueKind.String) verbose = v.GetString();
                }
            } catch (JsonException) {
                logger.LogWarning("Open Food Facts sign-in answered {Status} without JSON; going anonymously for now.", (int)response.StatusCode);
                return null;
            }
            if (status != 1) {
                logger.LogWarning("Open Food Facts refused the sign-in for {User}: {Reason}. Check Rabbit:OpenFoodFacts:Username and Password.",
                    options.Username, verbose ?? $"HTTP {(int)response.StatusCode}");
                return null;
            }
            string? session = SessionCookie(response);
            if (session is null) {
                logger.LogWarning("Open Food Facts accepted the sign-in but sent no session cookie; going anonymously.");
                return null;
            }
            logger.LogInformation("Signed in to Open Food Facts as {User}.", options.Username);
            return session;
        } catch (Exception e) when (e is HttpRequestException or TaskCanceledException && !cancellationToken.IsCancellationRequested) {
            logger.LogWarning("Open Food Facts sign-in failed ({Reason}); going anonymously for now.", e.Message);
            return null;
        }
    }

    /// <summary>"name=value" of each cookie set (attributes such as Path and Expires dropped), joined for a Cookie header.</summary>
    internal static string? SessionCookie(HttpResponseMessage response) {
        if (!response.Headers.TryGetValues("Set-Cookie", out IEnumerable<string>? values)) return null;
        List<string> pairs = values
            .Select(x => x.Split(';', 2)[0].Trim())
            .Where(x => x.Contains('=') && x.Split('=', 2)[1].Length > 0 && !x.EndsWith("=deleted", StringComparison.Ordinal))
            .ToList();
        return pairs.Count == 0 ? null : string.Join("; ", pairs);
    }

    // Kept in barcodes.db (one row), so a restart reuses the session.

    private SqliteConnection Open() {
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(cachePath))!);
        SqliteConnection connection = new(new SqliteConnectionStringBuilder {
            DataSource = cachePath, Mode = SqliteOpenMode.ReadWriteCreate, Pooling = false,
        }.ToString());
        connection.Open();
        using SqliteCommand create = connection.CreateCommand();
        create.CommandText = """
            CREATE TABLE IF NOT EXISTS off_session (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                username TEXT NOT NULL,
                cookie TEXT NOT NULL,
                created_at TEXT NOT NULL);
            """;
        create.ExecuteNonQuery();
        return connection;
    }

    /// <summary>The saved session, if it was made for the account now configured.</summary>
    private (string? Cookie, DateTimeOffset At) Load() {
        using SqliteConnection connection = Open();
        using SqliteCommand command = connection.CreateCommand();
        command.CommandText = "SELECT username, cookie, created_at FROM off_session WHERE id = 1;";
        using SqliteDataReader reader = command.ExecuteReader();
        if (!reader.Read() || !string.Equals(reader.GetString(0), options.Username?.Trim(), StringComparison.Ordinal)) return (null, default);
        return (reader.GetString(1), DateTimeOffset.Parse(reader.GetString(2), System.Globalization.CultureInfo.InvariantCulture));
    }

    private void Save(string session, DateTimeOffset at) {
        using SqliteConnection connection = Open();
        using SqliteCommand command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO off_session (id, username, cookie, created_at) VALUES (1, $username, $cookie, $createdAt)
            ON CONFLICT (id) DO UPDATE SET username = excluded.username, cookie = excluded.cookie, created_at = excluded.created_at;
            """;
        command.Parameters.AddWithValue("$username", options.Username!.Trim());
        command.Parameters.AddWithValue("$cookie", session);
        command.Parameters.AddWithValue("$createdAt", at.ToString("O"));
        command.ExecuteNonQuery();
    }

    private void Delete() {
        using SqliteConnection connection = Open();
        using SqliteCommand command = connection.CreateCommand();
        command.CommandText = "DELETE FROM off_session;";
        command.ExecuteNonQuery();
    }
}

/// <summary>
/// Adds Rabbit's Open Food Facts session (<see cref="OpenFoodFactsAccount"/>) to requests to openfoodfacts.org and its
/// subdomains, and tells the account when one is turned away (401 or 403, or a web page where JSON was asked for).
/// </summary>
public sealed class OpenFoodFactsSessionHandler(OpenFoodFactsAccount account) : DelegatingHandler {
    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) {
        string host = request.RequestUri?.Host ?? "";
        bool openFoodFacts = host == "openfoodfacts.org" || host.EndsWith(".openfoodfacts.org", StringComparison.OrdinalIgnoreCase);
        string? session = openFoodFacts ? await account.CookieAsync(cancellationToken) : null;
        if (session is not null) {
            request.Headers.Remove("Cookie");
            request.Headers.TryAddWithoutValidation("Cookie", session);
        }

        HttpResponseMessage response = await base.SendAsync(request, cancellationToken);
        if (session is not null && (response.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.Forbidden ||
                                    response.Content.Headers.ContentType?.MediaType == "text/html")) {
            account.Rejected(session);
        }
        return response;
    }
}
