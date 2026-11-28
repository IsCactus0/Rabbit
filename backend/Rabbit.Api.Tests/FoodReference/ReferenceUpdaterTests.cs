using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using Microsoft.Extensions.Logging.Abstractions;
using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

public class ReferenceUpdaterTests : IDisposable {
    private const string Page = "https://fsanz.test/ausnut/data-files";
    private const string AfcdPage = "https://fsanz.test/afcd/data-files";
    private const string AfcdDetailsFile = "/files/2025-12/AFCD%20Release%203%20-%20Food%20Details.xlsx";
    private const string AfcdNutrientsFile = "/files/2025-12/AFCD%20Release%203%20-%20Nutrient%20profiles.xlsx";

    private readonly Fixtures.TemporaryFolder folder = new();
    private readonly FakeFsanz fsanz = new();
    private readonly ReferenceFoodStore store;
    private readonly ReferenceUpdater updater;

    public ReferenceUpdaterTests() {
        store = new ReferenceFoodStore(Path.Combine(folder.Path, "reference.db"));
        // AUSNUT alone (AFCD turned off); WithAfcd() adds AFCD, as the default settings do.
        updater = new ReferenceUpdater(
            fsanz, new ReferenceUpdaterOptions { PageUrl = Page, AfcdPageUrl = "" }, store, TimeProvider.System,
            NullLogger<ReferenceUpdater>.Instance, Fixtures.Options with { MinimumFoods = 5 });
        fsanz.Publish("/files/2026-03/AUSNUT-2023-Food-details-4.xlsx", Fixtures.Details);
        fsanz.Publish("/files/2025-09/AUSNUT%202023%20-%20Food%20nutrient%20profiles.xlsx", Fixtures.Nutrients);
        fsanz.Publish("/files/2025-08/AUSNUT%202023%20-%20Food%20measures.xlsx", Fixtures.Measures);
        fsanz.SetPage(
            "/files/2026-03/AUSNUT-2023-Food-details-4.xlsx",
            "/files/2025-09/AUSNUT%202023%20-%20Food%20nutrient%20profiles.xlsx?v=20250903",
            "/files/2025-08/AUSNUT%202023%20-%20Food%20measures.xlsx?v=20250829");
        fsanz.Publish(AfcdDetailsFile, Fixtures.AfcdDetails);
        fsanz.Publish(AfcdNutrientsFile, Fixtures.AfcdNutrients);
        fsanz.SetAfcdPage(AfcdDetailsFile, AfcdNutrientsFile);
    }

    public void Dispose() => folder.Dispose();

    private ReferenceUpdater WithAfcd() => new(
        fsanz, new ReferenceUpdaterOptions { PageUrl = Page, AfcdPageUrl = AfcdPage }, store, TimeProvider.System,
        NullLogger<ReferenceUpdater>.Instance, Fixtures.Options with { MinimumFoods = 5 }, Fixtures.AfcdOptions);

    private static string Variant(string name) =>
        Path.Combine(Fixtures.Folder, "Variants", $"AUSNUT 2023 - Food nutrient profiles ({name}).xlsx");

    private async Task<double?> BananaCarbohydrate() =>
        (await store.SearchAsync("banana cavendish", 1, CancellationToken.None)).Single().CarbohydratePer100;

    [Fact]
    public async Task The_first_check_downloads_builds_and_installs() {
        Assert.False(store.Available);
        ReferenceCheck check = await updater.CheckAsync("startup", CancellationToken.None);

        Assert.Equal("installed", check.Outcome);
        Assert.Equal("AUSNUT 2023", check.Release);
        Assert.True(store.Available);
        Assert.Equal("F001463", (await store.SearchAsync("white bread", 1, CancellationToken.None))[0].Key);

        ReferenceUpdateState state = updater.ReadState();
        Assert.Equal("AUSNUT 2023", state.Active!.Release);
        Assert.Equal(Fixtures.FoodCount, state.Active.FoodCount);
        Assert.Equal(new[] { "details", "nutrients", "measures" }, state.Active.Files.Select(x => x.Role));
        Assert.All(state.Active.Files, x => Assert.NotNull(x.ETag));
        Assert.Null(state.Previous);
        Assert.Equal((check.At, check.Outcome), (state.LastCheck!.At, state.LastCheck.Outcome));
        Assert.Equal(3, Directory.GetFiles(Path.Combine(folder.Path, "downloads"), "*.xlsx").Length);
        Assert.False(File.Exists(Path.Combine(folder.Path, "reference.candidate.db")));

        ReferenceProviderStatus provider = Assert.Single(await store.ProvidersAsync(CancellationToken.None));
        Assert.Equal("ausnut", provider.Provider);
        Assert.Equal("AUSNUT 2023", provider.Release);
    }

    [Fact]
    public async Task Unchanged_files_are_confirmed_without_downloading_them() {
        await updater.CheckAsync("startup", CancellationToken.None);
        fsanz.ResetCounts();

        ReferenceCheck check = await updater.CheckAsync("schedule", CancellationToken.None);

        Assert.Equal("unchanged", check.Outcome);
        Assert.Equal(3, fsanz.NotModified);
        Assert.Equal(0, fsanz.FilesSent);
        Assert.Equal(2, updater.ReadState().History.Count);
    }

    [Fact]
    public async Task A_revision_is_installed_and_the_old_build_kept_for_rollback() {
        await updater.CheckAsync("startup", CancellationToken.None);
        Assert.Equal(19.9, await BananaCarbohydrate());

        // FSANZ re-uploads the nutrient profiles under a new URL, with banana corrected.
        fsanz.Publish("/files/2026-11/AUSNUT-2023-Food-nutrient-profiles-2.xlsx", Variant("revised"));
        fsanz.SetPage(
            "/files/2026-03/AUSNUT-2023-Food-details-4.xlsx",
            "/files/2026-11/AUSNUT-2023-Food-nutrient-profiles-2.xlsx",
            "/files/2025-08/AUSNUT%202023%20-%20Food%20measures.xlsx?v=20250829");
        fsanz.ResetCounts();

        ReferenceCheck check = await updater.CheckAsync("schedule", CancellationToken.None);

        Assert.Equal("installed", check.Outcome);
        Assert.Equal(1, fsanz.FilesSent); // Only the changed file.
        Assert.Equal(new ReferenceDiff(0, 0, 1, check.Diff!.Examples), check.Diff);
        Assert.Contains("ausnut:F000262", check.Diff.Examples.Single());
        Assert.Equal(20.1, await BananaCarbohydrate());
        Assert.NotNull(updater.ReadState().Previous);
        Assert.True(File.Exists(Path.Combine(folder.Path, "reference.previous.db")));

        (bool done, _) = await updater.RollbackAsync(CancellationToken.None);
        Assert.True(done);
        Assert.Equal(19.9, await BananaCarbohydrate());

        // Rolling back again goes forward to the revision.
        await updater.RollbackAsync(CancellationToken.None);
        Assert.Equal(20.1, await BananaCarbohydrate());
    }

    [Fact]
    public async Task A_reupload_at_the_same_address_is_noticed_by_its_ETag() {
        await updater.CheckAsync("startup", CancellationToken.None);

        fsanz.Publish("/files/2025-09/AUSNUT%202023%20-%20Food%20nutrient%20profiles.xlsx", Variant("revised"));
        ReferenceCheck check = await updater.CheckAsync("schedule", CancellationToken.None);

        Assert.Equal("installed", check.Outcome);
        Assert.Equal(20.1, await BananaCarbohydrate());
    }

    [Fact]
    public async Task A_new_release_waits_until_it_is_activated() {
        await updater.CheckAsync("startup", CancellationToken.None);

        fsanz.Publish("/files/2027-06/AUSNUT-2027-Food-details.xlsx", Fixtures.Details);
        fsanz.Publish("/files/2027-06/AUSNUT-2027-Food-nutrient-profiles.xlsx", Fixtures.Nutrients);
        fsanz.Publish("/files/2027-06/AUSNUT-2027-Food-measures.xlsx", Fixtures.Measures);
        fsanz.SetPage(
            "/files/2027-06/AUSNUT-2027-Food-details.xlsx",
            "/files/2027-06/AUSNUT-2027-Food-nutrient-profiles.xlsx",
            "/files/2027-06/AUSNUT-2027-Food-measures.xlsx");

        ReferenceCheck check = await updater.CheckAsync("schedule", CancellationToken.None);
        Assert.Equal("pending-review", check.Outcome);
        Assert.Equal("AUSNUT 2027", check.Release);
        Assert.Equal("AUSNUT 2023", (await store.ProvidersAsync(CancellationToken.None)).Single().Release);
        Assert.Equal("AUSNUT 2027", updater.ReadState().Pending!.Release);

        // Checking again while it waits doesn't rebuild it.
        Assert.Equal("unchanged", (await updater.CheckAsync("schedule", CancellationToken.None)).Outcome);

        (bool done, string message) = await updater.ActivateAsync(CancellationToken.None);
        Assert.True(done, message);
        ReferenceUpdateState state = updater.ReadState();
        Assert.Equal("AUSNUT 2027", state.Active!.Release);
        Assert.Equal("AUSNUT 2023", state.Previous!.Release);
        Assert.Null(state.Pending);
        ReferenceProviderStatus provider = (await store.ProvidersAsync(CancellationToken.None)).Single();
        Assert.Equal("AUSNUT 2027", provider.Name);
        Assert.Contains("AUSNUT 2027", provider.Attribution);
    }

    [Fact]
    public async Task A_revision_that_removes_many_foods_waits_for_review() {
        await updater.CheckAsync("startup", CancellationToken.None);

        fsanz.Publish("/files/2025-09/AUSNUT%202023%20-%20Food%20nutrient%20profiles.xlsx", Variant("reduced"));
        ReferenceCheck check = await updater.CheckAsync("schedule", CancellationToken.None);

        Assert.Equal("pending-review", check.Outcome);
        Assert.Equal(3, check.Diff!.Removed);
        Assert.Contains(check.Problems, x => x.Contains("3 of 10 foods were removed"));
        Assert.Equal(Fixtures.FoodCount, (await store.ProvidersAsync(CancellationToken.None)).Single().FoodCount);
    }

    [Fact]
    public async Task Files_that_fail_the_checks_leave_the_active_build_alone() {
        await updater.CheckAsync("startup", CancellationToken.None);

        // The nutrient profiles address now serves the measures workbook.
        fsanz.Publish("/files/2025-09/AUSNUT%202023%20-%20Food%20nutrient%20profiles.xlsx", Fixtures.Measures);
        ReferenceCheck check = await updater.CheckAsync("schedule", CancellationToken.None);

        Assert.Equal("failed", check.Outcome);
        Assert.NotEmpty(check.Problems);
        Assert.Equal(19.9, await BananaCarbohydrate());
        Assert.False(File.Exists(Path.Combine(folder.Path, "reference.candidate.db")));
        Assert.Null(updater.ReadState().Pending);
    }

    [Fact]
    public async Task An_incomplete_page_downloads_nothing() {
        fsanz.SetPage(
            "/files/2026-03/AUSNUT-2023-Food-details-4.xlsx",
            "/files/2025-09/AUSNUT%202023%20-%20Food%20nutrient%20profiles.xlsx",
            measures: null);

        ReferenceCheck check = await updater.CheckAsync("startup", CancellationToken.None);

        Assert.Equal("failed", check.Outcome);
        Assert.Contains("The page has no link to the 'food measures' file.", check.Problems);
        Assert.Equal(0, fsanz.FilesSent);
        Assert.False(store.Available);
    }

    [Fact]
    public async Task A_server_error_is_recorded_as_a_failed_check() {
        fsanz.PageStatus = HttpStatusCode.InternalServerError;

        ReferenceCheck check = await updater.CheckAsync("startup", CancellationToken.None);

        Assert.Equal("failed", check.Outcome);
        Assert.Contains("500", check.Message);
        Assert.Equal("failed", updater.ReadState().LastCheck!.Outcome);
    }

    [Fact]
    public async Task Adding_AFCD_installs_it_beside_AUSNUT_without_review() {
        await updater.CheckAsync("startup", CancellationToken.None);
        ReferenceUpdater afcd = WithAfcd();
        Assert.True(afcd.SourcesChanged(afcd.ReadState()));

        ReferenceCheck check = await afcd.CheckAsync("sources", CancellationToken.None);

        Assert.Equal("installed", check.Outcome);
        Assert.Equal("AUSNUT 2023 + AFCD Release 3", check.Release);
        Assert.Contains("AFCD Release 3 added", check.Message);
        Assert.Equal(new ReferenceDiff(Fixtures.AfcdOnlyCount, 0, 0, check.Diff!.Examples), check.Diff);
        ReferenceUpdateState state = afcd.ReadState();
        Assert.Equal(Fixtures.FoodCount + Fixtures.AfcdOnlyCount, state.Active!.FoodCount);
        Assert.Equal(new[] { "details", "nutrients", "measures", "afcd-details", "afcd-nutrients" }, state.Active.Files.Select(x => x.Role));
        Assert.Equal("AUSNUT 2023", state.Previous!.Release);
        Assert.False(afcd.SourcesChanged(state));
        Assert.Equal("afcd", (await store.SearchAsync("beef diced", 1, CancellationToken.None))[0].Provider);

        // Nothing changed since: every file is confirmed by its ETag.
        fsanz.ResetCounts();
        Assert.Equal("unchanged", (await afcd.CheckAsync("schedule", CancellationToken.None)).Outcome);
        Assert.Equal(5, fsanz.NotModified);

        // Turning AFCD off again calls for a rebuild too.
        Assert.True(updater.SourcesChanged(afcd.ReadState()));
    }

    [Fact]
    public async Task A_new_AFCD_release_waits_until_it_is_activated() {
        ReferenceUpdater afcd = WithAfcd();
        ReferenceCheck first = await afcd.CheckAsync("startup", CancellationToken.None);
        Assert.Equal(("installed", "AUSNUT 2023 + AFCD Release 3"), (first.Outcome, first.Release));

        fsanz.Publish("/files/2027-01/AFCD%20Release%204%20-%20Food%20Details.xlsx", Fixtures.AfcdDetails);
        fsanz.Publish("/files/2027-01/AFCD%20Release%204%20-%20Nutrient%20profiles.xlsx", Fixtures.AfcdNutrients);
        fsanz.SetAfcdPage("/files/2027-01/AFCD%20Release%204%20-%20Food%20Details.xlsx",
            "/files/2027-01/AFCD%20Release%204%20-%20Nutrient%20profiles.xlsx");

        ReferenceCheck check = await afcd.CheckAsync("schedule", CancellationToken.None);

        Assert.Equal("pending-review", check.Outcome);
        Assert.Equal("AUSNUT 2023 + AFCD Release 4", check.Release);
        Assert.Contains(check.Problems, x => x.StartsWith("AFCD Release 4 is a new release") && x.Contains("AFCD Release 3"));
        Assert.DoesNotContain(check.Problems, x => x.Contains("AUSNUT"));
        Assert.Equal("AFCD Release 3", (await store.ProvidersAsync(CancellationToken.None)).Single(x => x.Provider == "afcd").Release);

        Assert.True((await afcd.ActivateAsync(CancellationToken.None)).Done);
        Assert.Equal("AFCD Release 4", (await store.ProvidersAsync(CancellationToken.None)).Single(x => x.Provider == "afcd").Release);
    }

    [Fact]
    public async Task AFCD_files_that_fail_the_checks_leave_the_build_alone() {
        await updater.CheckAsync("startup", CancellationToken.None);

        // The AFCD nutrient profiles address now serves AUSNUT's workbook.
        fsanz.Publish(AfcdNutrientsFile, Fixtures.Nutrients);
        ReferenceCheck check = await WithAfcd().CheckAsync("sources", CancellationToken.None);

        Assert.Equal("failed", check.Outcome);
        Assert.NotEmpty(check.Problems);
        Assert.All(check.Problems, x => Assert.StartsWith("AFCD: ", x));
        Assert.Equal("AUSNUT 2023", updater.ReadState().Active!.Release);
        Assert.Equal("ausnut", Assert.Single(await store.ProvidersAsync(CancellationToken.None)).Provider);
    }

    [Fact]
    public async Task An_incomplete_AFCD_page_downloads_nothing() {
        fsanz.SetAfcdPage(AfcdDetailsFile, nutrients: null);

        ReferenceCheck check = await WithAfcd().CheckAsync("startup", CancellationToken.None);

        Assert.Equal("failed", check.Outcome);
        Assert.Contains("The page has no link to the 'nutrient profiles' file.", check.Problems);
        Assert.Equal(0, fsanz.FilesSent);
        Assert.False(store.Available);
    }

    [Fact]
    public async Task Activate_and_rollback_say_when_there_is_nothing_to_do() {
        Assert.False((await updater.ActivateAsync(CancellationToken.None)).Done);
        Assert.False((await updater.RollbackAsync(CancellationToken.None)).Done);
    }

    /// <summary>
    /// A stand-in for FSANZ's site: the data-files page and files by path, each file with an ETag of its content, and
    /// 304 for a request whose If-None-Match matches. Also the IHttpClientFactory the updater asks for clients.
    /// </summary>
    private sealed class FakeFsanz : HttpMessageHandler, IHttpClientFactory {
        private readonly Dictionary<string, (byte[] Content, string ETag)> files = new(StringComparer.Ordinal);
        private string page = string.Empty;
        private string afcdPage = string.Empty;

        public HttpStatusCode PageStatus { get; set; } = HttpStatusCode.OK;
        public int FilesSent { get; private set; }
        public int NotModified { get; private set; }

        public HttpClient CreateClient(string name) => new(this, disposeHandler: false);

        public void Publish(string path, string file) {
            byte[] content = File.ReadAllBytes(file);
            files[path] = (content, $"\"{Convert.ToHexStringLower(SHA256.HashData(content))[..16]}\"");
        }

        public void SetPage(string details, string nutrients, string? measures) {
            string Link(string text, string href) => $"""<p><a href="{href}" title="x">{text}&nbsp;(Excel, 1.4MB)</a><br>About it.</p>""";
            page = "<html><body><h3>Foods and nutrients</h3>" +
                   Link("Food details", details) +
                   Link("Food nutrient profiles", nutrients) +
                   Link("Food nutrient recipes", "/files/2025-08/AUSNUT%202023%20-%20Food%20nutrient%20recipes.xlsx") +
                   (measures is null ? "" : Link("AUSNUT 2023 – Food measures", measures)) +
                   "</body></html>";
        }

        /// <summary>AFCD's page as FSANZ lays it out: each file in a list item, plus files Rabbit doesn't need.</summary>
        public void SetAfcdPage(string details, string? nutrients) {
            string Item(string text, string href) =>
                $"""<ul><li><a href="{href}" data-once="terms-conditions-link"><span lang="EN-AU">{text}</span><span> (Excel, 1MB)</span></a></li></ul>""";
            afcdPage = "<article>" +
                       Item("Food details", details) +
                       (nutrients is null ? "" : Item("Nutrient profiles", nutrients)) +
                       Item("Nutrient details", "/files/2025-12/AFCD%20Release%203%20-%20Nutrient%20details.xlsx") +
                       Item("Recipes", "/files/2025-12/AFCD%20Release%203%20-%20Recipes.xlsx") +
                       "</article>";
        }

        public void ResetCounts() => (FilesSent, NotModified) = (0, 0);

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) {
            Uri url = request.RequestUri!;
            bool ausnutPage = url.AbsoluteUri.StartsWith(Page, StringComparison.Ordinal);
            if (ausnutPage || url.AbsoluteUri.StartsWith(AfcdPage, StringComparison.Ordinal)) {
                return Task.FromResult(new HttpResponseMessage(PageStatus) {
                    Content = new StringContent(PageStatus == HttpStatusCode.OK ? ausnutPage ? page : afcdPage : "error"),
                });
            }
            if (!files.TryGetValue(url.AbsolutePath, out (byte[] Content, string ETag) file))
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.NotFound));

            if (request.Headers.IfNoneMatch.Any(x => x.Tag == file.ETag)) {
                NotModified++;
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.NotModified));
            }
            FilesSent++;
            HttpResponseMessage response = new(HttpStatusCode.OK) { Content = new ByteArrayContent(file.Content) };
            response.Headers.ETag = new EntityTagHeaderValue(file.ETag);
            response.Content.Headers.LastModified = DateTimeOffset.UnixEpoch;
            return Task.FromResult(response);
        }
    }
}
