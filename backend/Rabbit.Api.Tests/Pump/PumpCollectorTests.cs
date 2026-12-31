using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.Extensions.Options;
using Rabbit.Api.Data;
using Rabbit.Api.Integrations.Glooko;
using Rabbit.Api.Models;
using System.Net;
using System.Text;
using System.Text.Json;

namespace Rabbit.Api.Tests.Pump;

/// <summary>Reading the pump's records from a stand-in for Glooko. All records are invented.</summary>
public sealed class PumpCollectorTests : IDisposable {
    private const string FirstGuid = "00000000-0000-0000-0000-000000000000";
    private readonly SqliteConnection connection = new("DataSource=:memory:");
    private readonly ServiceProvider services;
    private readonly FakeGlooko glooko = new();
    private readonly Clock clock = new() { Now = new DateTimeOffset(2026, 12, 31, 4, 0, 0, TimeSpan.Zero) }; // Noon in Perth.
    private readonly GlookoClient client;
    private readonly PumpCollector collector;

    public PumpCollectorTests() {
        connection.Open();
        services = new ServiceCollection().AddDbContext<RabbitDatabaseContext>(x => x.UseSqlite(connection)).BuildServiceProvider();
        using (IServiceScope scope = services.CreateScope())
            scope.ServiceProvider.GetRequiredService<RabbitDatabaseContext>().Database.EnsureCreated();
        IOptions<GlookoOptions> options = Options.Create(new GlookoOptions { Email = "someone@example.com", Password = "right", Region = "eu" });
        client = new GlookoClient(glooko, options, clock);
        collector = new PumpCollector(client, services.GetRequiredService<IServiceScopeFactory>(), options, clock, NullLogger<PumpCollector>.Instance);
    }

    public void Dispose() {
        collector.Dispose();
        client.Dispose();
        services.Dispose();
        connection.Dispose();
    }

    private T Read<T>(Func<RabbitDatabaseContext, T> read) {
        using IServiceScope scope = services.CreateScope();
        return read(scope.ServiceProvider.GetRequiredService<RabbitDatabaseContext>());
    }

    private static object Bolus(string guid, string local, double units, string offset = "+08:00", bool deleted = false, string updated = "u1") => new {
        guid, pumpTimestamp = local, pumpTimestampUtcOffset = offset, syncTimestamp = "2026-12-31T03:30:00.000Z",
        insulinDelivered = units, insulinProgrammed = units, carbsInput = 40, type = "suggested", softDeleted = deleted, updatedAt = updated,
    };

    private static object[] Rectangle(string start, string end) {
        long a = DateTimeOffset.Parse(start + "Z").ToUnixTimeSeconds(), b = DateTimeOffset.Parse(end + "Z").ToUnixTimeSeconds();
        return [new { x = a, y = (int?)0 }, new { x = a, y = (int?)1 }, new { x = b, y = (int?)1 }, new { x = b, y = (int?)0 }, new { x = b, y = (int?)null }];
    }

    [Theory]
    [InlineData("+08:00")]
    [InlineData("+00:00")] // Written when Glooko doesn't know the pump's offset.
    public async Task BolusTimeIsThePumpsLocalClock(string offset) {
        glooko.Feeds["normalBoluses"] = [Bolus("a", "2026-12-31T08:00:00.000Z", 4.5, offset)];
        PumpCollectionResult result = await collector.CollectAsync();

        Assert.Equal(1, result.Inserted);
        PumpBolus row = Read(x => x.PumpBoluses.Single());
        Assert.Equal(DateTimeOffset.Parse("2026-12-31T00:00:00Z").ToUnixTimeMilliseconds(), row.TimestampUnixMs);
        Assert.Equal(DateTimeOffset.Parse("2026-12-31T03:30:00Z").ToUnixTimeMilliseconds(), row.SourceSyncedAtUnixMs);
        Assert.Equal(clock.Now.ToUnixTimeMilliseconds(), row.ReceivedAtUnixMs);
        Assert.Equal((4.5, 40d), (row.Units, row.CarbohydrateGrams));
        Assert.Empty(Read(x => x.InsulinDoses.ToList())); // Hand-logged doses are left alone.
    }

    [Fact]
    public async Task ReadsEveryPageAndContinuesFromTheCursor() {
        glooko.PageSize = 2;
        glooko.Feeds["normalBoluses"] = [.. Enumerable.Range(1, 5).Select(i => Bolus($"b{i}", $"2026-12-30T0{i}:00:00.000Z", i))];
        await collector.CollectAsync();
        Assert.Equal(5, Read(x => x.PumpBoluses.Count()));

        glooko.Requests.Clear();
        PumpCollectionResult again = await collector.CollectAsync();
        Assert.Equal((0, 0), (again.Inserted, again.Updated));
        Assert.DoesNotContain(glooko.Requests, x => x.Contains("normal_boluses") && x.Contains(FirstGuid));
    }

    [Fact]
    public async Task ChangedAndDeletedBolusesKeepTheirHistory() {
        glooko.Feeds["normalBoluses"] = [Bolus("a", "2026-12-31T08:00:00.000Z", 4)];
        await collector.CollectAsync();
        glooko.Feeds["normalBoluses"]!.Add(Bolus("a", "2026-12-31T08:00:00.000Z", 4, updated: "u2")); // Touched, not changed.
        Assert.Equal(0, (await collector.CollectAsync()).Updated);
        glooko.Feeds["normalBoluses"]!.Add(Bolus("a", "2026-12-31T08:00:00.000Z", 3));
        Assert.Equal(1, (await collector.CollectAsync()).Updated);
        glooko.Feeds["normalBoluses"]!.Add(new { guid = "a", softDeleted = true });
        Assert.Equal(1, (await collector.CollectAsync()).Updated);

        PumpBolus row = Read(x => x.PumpBoluses.Single());
        Assert.Equal(3, row.Units);
        Assert.NotNull(row.DeletedAtUnixMs);
        Assert.Equal(2, Read(x => x.RecordRevisions.Count(y => y.Kind == RecordKinds.PumpBolus && y.RecordID == "a")));
    }

    [Fact]
    public async Task BolusWithoutAnAmountIsSkippedNotZero() {
        glooko.Feeds["normalBoluses"] = [new { guid = "a", pumpTimestamp = "2026-12-31T08:00:00.000Z" }];
        Assert.Equal(1, (await collector.CollectAsync()).Skipped);
        Assert.Empty(Read(x => x.PumpBoluses.ToList()));
    }

    [Fact]
    public async Task RecordThatNamesAFieldTwiceIsStoredWithTheLastValue() {
        glooko.Feeds["normalBoluses"] = [JsonDocument.Parse("""
            { "guid": "a", "pumpTimestamp": "2026-12-31T08:00:00.000Z", "insulinDelivered": 2, "note": 1, "note": 2, "updatedAt": "u1" }
            """).RootElement];
        await collector.CollectAsync();
        Assert.Equal("""{"guid":"a","pumpTimestamp":"2026-12-31T08:00:00.000Z","insulinDelivered":2,"note":2}""",
            Read(x => x.PumpBoluses.Single()).DocumentJson);
    }

    [Fact]
    public async Task PeriodsFollowTheChartAsItGrows() {
        glooko.Series["basalBarAutomatedSuspend"] = [.. Rectangle("2026-12-31T09:00:00", "2026-12-31T09:30:00")];
        glooko.Series["pumpOp5AutomaticMode"] = [.. Rectangle("2026-12-31T00:00:00", "2026-12-31T10:00:00")];
        await collector.CollectAsync();
        long received = clock.Now.ToUnixTimeMilliseconds();

        clock.Now = clock.Now.AddHours(1);
        glooko.Series["pumpOp5AutomaticMode"] = [.. Rectangle("2026-12-31T00:00:00", "2026-12-31T12:00:00")];
        await collector.CollectAsync();

        List<PumpInterval> rows = Read(x => x.PumpIntervals.ToList());
        PumpInterval mode = Assert.Single(rows, x => x.Kind == PumpIntervalKinds.AutomatedMode);
        Assert.Equal(DateTimeOffset.Parse("2026-12-31T04:00:00Z").ToUnixTimeMilliseconds(), mode.EndUnixMs);
        Assert.Equal(received, Assert.Single(rows, x => x.Kind == PumpIntervalKinds.PausedDelivery).ReceivedAtUnixMs);
    }

    [Fact]
    public async Task UnknownChartShapeIsReportedAndNothingElseIsLost() {
        glooko.Feeds["normalBoluses"] = [Bolus("a", "2026-12-31T08:00:00.000Z", 4)];
        glooko.Series["basalBarAutomated"] = [new { x = 1, y = 0.4 }];
        PumpCollectionResult result = await collector.CollectAsync();

        Assert.Equal(["chart"], result.Unavailable);
        Assert.Equal(1, Read(x => x.PumpBoluses.Count()));
        Assert.Empty(Read(x => x.PumpIntervals.ToList()));
        Assert.Equal("chart", Read(x => x.PumpCollectionStatuses.Single()).LastUnavailable);
    }

    [Fact]
    public async Task DailyTotalsCoverWholeDaysAndFollowLateUploads() {
        glooko.Feeds["events"] = [new { guid = "e", pumpTimestamp = "2026-12-29T10:00:00.000Z", type = "pod_activating" }];
        glooko.Statistics = new { totalInsulinPerDay = 40.0, basalPercentage = 80, bolusPercentage = 20 };
        await collector.CollectAsync();
        List<PumpDailyTotal> days = Read(x => x.PumpDailyTotals.OrderBy(y => y.LocalDate).ToList());
        Assert.Equal(["2026-12-29", "2026-12-30"], days.Select(x => x.LocalDate));
        Assert.All(days, x => Assert.Equal((40d, 32d, 8d), (x.TotalUnits, x.BasalUnits, x.BolusUnits)));

        glooko.Statistics = new { totalInsulinPerDay = 44.0, basalPercentage = 75, bolusPercentage = 25 };
        await collector.CollectAsync();
        Assert.All(Read(x => x.PumpDailyTotals.ToList()), x => Assert.Equal(33d, x.BasalUnits));
    }

    [Fact]
    public async Task DayWithoutInsulinDataHasNoTotalRatherThanZero() {
        glooko.Feeds["events"] = [new { guid = "e", pumpTimestamp = "2026-12-30T10:00:00.000Z", type = "pod_activating" }];
        glooko.Statistics = new { totalInsulinPerDay = 0, basalPercentage = 0 };
        await collector.CollectAsync();
        Assert.Null(Read(x => x.PumpDailyTotals.Single()).TotalUnits);
    }

    [Fact]
    public async Task ExpiredSessionSignsInAgainOnce() {
        await collector.CollectAsync();
        glooko.ExpireSession();
        await collector.CollectAsync();
        Assert.Equal(2, glooko.SignIns);
    }

    [Fact]
    public async Task RefusedSignInIsRecordedWithoutTheDetails() {
        glooko.Password = "changed";
        GlookoSignInException e = await Assert.ThrowsAsync<GlookoSignInException>(() => collector.CollectAsync());
        Assert.DoesNotContain("example.com", e.Message);
        Assert.Equal(nameof(GlookoSignInException), Read(x => x.PumpCollectionStatuses.Single()).LastErrorType);
    }

    [Theory]
    [InlineData("https://eu.patient-api.glooko.com", "https://eu.api.glooko.com/")]
    [InlineData("https://us.patient-api.glooko.com", "https://api.glooko.com/")]
    public void RegionLookupNamesTheApiServer(string found, string expected) =>
        Assert.Equal(expected, GlookoClient.HostFrom(found).ToString());

    [Theory]
    [InlineData("http://eu.api.glooko.com")]
    [InlineData("https://api.glooko.com.example.com")]
    [InlineData("https://example.com")]
    [InlineData(null)]
    public void PasswordIsNeverSentElsewhere(string? found) =>
        Assert.Throws<GlookoFormatException>(() => GlookoClient.HostFrom(found));

    private sealed class Clock : TimeProvider {
        public DateTimeOffset Now { get; set; }
        public override DateTimeOffset GetUtcNow() => Now;
    }

    private sealed class FakeGlooko : HttpMessageHandler, IHttpClientFactory {
        public Dictionary<string, List<object>?> Feeds { get; } = new() {
            ["normalBoluses"] = [], ["scheduledBasals"] = [], ["temporaryBasals"] = [], ["suspendBasals"] = [], ["events"] = [], ["alarms"] = [],
        };
        public Dictionary<string, List<object>> Series { get; } = [];
        public object Statistics { get; set; } = new { totalInsulinPerDay = (double?)null };
        public List<string> Requests { get; } = [];
        public string Password { get; set; } = "right";
        public int PageSize { get; set; } = 500;
        public int SignIns { get; private set; }
        private string session = "none";

        public void ExpireSession() => session = "none";
        public HttpClient CreateClient(string name) => new(this, disposeHandler: false);

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) {
            string path = request.RequestUri!.AbsolutePath;
            Requests.Add(request.RequestUri.PathAndQuery);
            if (path == "/api/v3/users/sign_in") {
                JsonElement body = JsonDocument.Parse(await request.Content!.ReadAsStringAsync(cancellationToken)).RootElement;
                if (body.GetProperty("user").GetProperty("password").GetString() != Password) return new(HttpStatusCode.Unauthorized);
                session = $"_logbook-web_session=s{++SignIns}";
                HttpResponseMessage signedIn = Json(new { success = true });
                signedIn.Headers.Add("Set-Cookie", session + "; Path=/; HttpOnly");
                return signedIn;
            }
            if (!request.Headers.TryGetValues("Cookie", out IEnumerable<string>? cookie) || cookie.Single() != session)
                return new(HttpStatusCode.Unauthorized);
            Assert.Equal(HttpMethod.Get, request.Method);
            if (path == "/api/v3/session/users") return Json(new { currentPatient = new { glookoCode = "code" } });
            if (path == "/api/v3/graph/data") {
                // Only the last request reaches the test's day.
                bool latest = request.RequestUri.Query.Contains("endDate=2026-12-31");
                return Json(new { series = latest ? Series : [] });
            }
            if (path == "/api/v3/graph/statistics/overall") return Json(Statistics);

            string property = path.Split('/')[^1] switch {
                "normal_boluses" => "normalBoluses", "scheduled_basals" => "scheduledBasals", "temporary_basals" => "temporaryBasals",
                "suspend_basals" => "suspendBasals", string other => other,
            };
            string guid = System.Web.HttpUtility.ParseQueryString(request.RequestUri.Query)["lastGuid"]!;
            int from = guid == FirstGuid ? 0 : int.Parse(guid);
            List<object> all = Feeds[property]!;
            List<object> page = all.Skip(from).Take(PageSize).ToList();
            return Json(new Dictionary<string, object?> {
                [property] = page, ["lastPage"] = from + page.Count >= all.Count,
                ["lastUpdatedAt"] = "2026-12-31T00:00:00.000Z", ["lastGuid"] = (from + page.Count).ToString(),
            });
        }

        private static HttpResponseMessage Json(object value) =>
            new(HttpStatusCode.OK) { Content = new StringContent(JsonSerializer.Serialize(value), Encoding.UTF8, "application/json") };
    }
}
