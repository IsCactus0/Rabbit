using System.Net;
using Microsoft.Extensions.Logging.Abstractions;
using Rabbit.Api.Integrations.OpenFoodFacts;

namespace Rabbit.Api.Tests.OpenFoodFacts;

public sealed class OpenFoodFactsAccountTests : IDisposable {
    private sealed class Clock : TimeProvider {
        public DateTimeOffset Now { get; set; } = new(2026, 10, 23, 2, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
    }

    /// <summary>Open Food Facts: the sign-in (cgi/auth.pl), and everything else answered by <see cref="Answer"/>.</summary>
    private sealed class FakeOpenFoodFacts : HttpMessageHandler, IHttpClientFactory {
        public List<HttpRequestMessage> SignIns { get; } = [];
        public List<string> SignInBodies { get; } = [];
        public List<(Uri Uri, string? Cookie)> Requests { get; } = [];
        public bool AcceptPassword { get; set; } = true;
        public int Sessions { get; private set; }
        public Func<HttpResponseMessage> Answer { get; set; } = () => new HttpResponseMessage(HttpStatusCode.OK) {
            Content = new StringContent("""{"status":1}""", System.Text.Encoding.UTF8, "application/json"),
        };

        public HttpClient CreateClient(string name) {
            Assert.Equal(OpenFoodFactsAccount.SignInClientName, name);
            return new HttpClient(this, disposeHandler: false);
        }

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) {
            if (request.RequestUri!.AbsolutePath == "/cgi/auth.pl") {
                SignIns.Add(request);
                SignInBodies.Add(await request.Content!.ReadAsStringAsync(cancellationToken));
                if (!AcceptPassword) {
                    return new HttpResponseMessage(HttpStatusCode.Forbidden) {
                        Content = new StringContent("""{"status":0,"status_verbose":"user not signed-in"}"""),
                    };
                }
                Sessions++;
                HttpResponseMessage ok = new(HttpStatusCode.OK) {
                    Content = new StringContent("""{"status":1,"status_verbose":"user signed-in","user_id":"rabbit-app"}"""),
                };
                ok.Headers.Add("Set-Cookie", $"session=user_session&abc{Sessions}&user_id&rabbit-app; path=/; domain=.openfoodfacts.org; HttpOnly");
                return ok;
            }
            Requests.Add((request.RequestUri, request.Headers.TryGetValues("Cookie", out IEnumerable<string>? c) ? string.Join("; ", c) : null));
            return Answer();
        }
    }

    private readonly string folder = Directory.CreateTempSubdirectory("rabbit-off-account-").FullName;
    private readonly Clock clock = new();
    private readonly FakeOpenFoodFacts off = new();

    public void Dispose() => Directory.Delete(folder, recursive: true);

    private OpenFoodFactsAccount Account(string? username = "rabbit-app", string? password = "correct horse") =>
        new(off, new OpenFoodFactsOptions { Username = username, Password = password },
            Path.Combine(folder, "barcodes.db"), clock, NullLogger<OpenFoodFactsAccount>.Instance);

    /// <summary>A client like the server's: the session handler in front of Open Food Facts.</summary>
    private HttpClient Client(OpenFoodFactsAccount account) =>
        new(new OpenFoodFactsSessionHandler(account) { InnerHandler = off }, disposeHandler: false);

    [Fact]
    public async Task Without_an_account_requests_go_anonymously() {
        OpenFoodFactsAccount account = Account(username: null, password: null);
        await Client(account).GetAsync("https://world.openfoodfacts.org/api/v2/product/9310072002095.json");
        Assert.Empty(off.SignIns);
        Assert.Null(Assert.Single(off.Requests).Cookie);
    }

    [Fact]
    public async Task It_signs_in_once_and_sends_the_session_to_open_food_facts_only() {
        OpenFoodFactsAccount account = Account();
        HttpClient client = Client(account);
        await client.GetAsync("https://world.openfoodfacts.org/api/v2/product/9310072002095.json");
        await client.GetAsync("https://search.openfoodfacts.org/search?q=kingston");
        await client.GetAsync("https://example.com/other");

        HttpRequestMessage signIn = Assert.Single(off.SignIns);
        Assert.Equal(HttpMethod.Post, signIn.Method);
        Assert.Equal("https://world.openfoodfacts.org/cgi/auth.pl", signIn.RequestUri!.ToString());
        Assert.Equal("user_id=rabbit-app&password=correct+horse&body=1", off.SignInBodies[0]);
        Assert.Equal(
            ["session=user_session&abc1&user_id&rabbit-app", "session=user_session&abc1&user_id&rabbit-app", null],
            off.Requests.Select(x => x.Cookie));

        // A restart (a deploy) reuses the saved session instead of making another.
        await Client(Account()).GetAsync("https://world.openfoodfacts.org/api/v2/product/9300675024235.json");
        Assert.Single(off.SignIns);
        Assert.Equal("session=user_session&abc1&user_id&rabbit-app", off.Requests[^1].Cookie);

        // A different account doesn't use it.
        await Client(Account(username: "someone-else")).GetAsync("https://world.openfoodfacts.org/api/v2/product/9300675024235.json");
        Assert.Equal(2, off.SignIns.Count);
    }

    [Fact]
    public async Task A_refused_sign_in_goes_anonymously_and_isnt_retried_straight_away() {
        off.AcceptPassword = false;
        OpenFoodFactsAccount account = Account(password: "wrong");
        HttpClient client = Client(account);
        await client.GetAsync("https://world.openfoodfacts.org/api/v2/product/9310072002095.json");
        await client.GetAsync("https://world.openfoodfacts.org/api/v2/product/9300675024235.json");

        Assert.Single(off.SignIns);
        Assert.All(off.Requests, x => Assert.Null(x.Cookie));

        clock.Now += TimeSpan.FromMinutes(16);
        await client.GetAsync("https://world.openfoodfacts.org/api/v2/product/9300675024235.json");
        Assert.Equal(2, off.SignIns.Count);
    }

    [Fact]
    public async Task A_session_turned_away_is_replaced_but_not_more_often_than_allowed() {
        OpenFoodFactsAccount account = Account();
        HttpClient client = Client(account);
        await client.GetAsync("https://world.openfoodfacts.org/api/v2/product/9310072002095.json");

        // Turned away (the "page temporarily unavailable" web page) once the session is a while old.
        clock.Now += TimeSpan.FromMinutes(20);
        off.Answer = () => new HttpResponseMessage(HttpStatusCode.OK) {
            Content = new StringContent("<html>Page temporarily unavailable</html>", System.Text.Encoding.UTF8, "text/html"),
        };
        await client.GetAsync("https://world.openfoodfacts.org/api/v2/product/9300675024235.json");

        off.Answer = () => new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("{}") };
        await client.GetAsync("https://world.openfoodfacts.org/api/v2/product/9300675024235.json");
        Assert.Equal(2, off.SignIns.Count);
        Assert.Equal("session=user_session&abc2&user_id&rabbit-app", off.Requests[^1].Cookie);

        // A brand-new session turned away is kept (the refusal wasn't about it).
        off.Answer = () => new HttpResponseMessage(HttpStatusCode.Forbidden);
        await client.GetAsync("https://world.openfoodfacts.org/api/v2/product/9300675024235.json");
        await client.GetAsync("https://world.openfoodfacts.org/api/v2/product/9300675024235.json");
        Assert.Equal(2, off.SignIns.Count);
        Assert.Equal("session=user_session&abc2&user_id&rabbit-app", off.Requests[^1].Cookie);
    }

    [Fact]
    public void Only_the_cookies_name_and_value_are_kept() {
        using HttpResponseMessage response = new(HttpStatusCode.OK);
        response.Headers.Add("Set-Cookie", "session=abc; path=/; HttpOnly");
        response.Headers.Add("Set-Cookie", "old=deleted; expires=Thu, 01 Jan 1970 00:00:00 GMT");
        response.Headers.Add("Set-Cookie", "empty=; path=/");
        Assert.Equal("session=abc", OpenFoodFactsAccount.SessionCookie(response));
    }
}
