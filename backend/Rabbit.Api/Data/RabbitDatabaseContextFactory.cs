using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Design;

namespace Rabbit.Api.Data;

/// <summary>
/// Used only by the EF Core tools (dotnet ef migrations add, has-pending-model-changes,
/// migrations script). They find this class instead of running Program.cs, so they need
/// no API key or server configuration. The app itself never uses this factory.
/// </summary>
public class RabbitDatabaseContextFactory :
    IDesignTimeDbContextFactory<RabbitDatabaseContext> {

    public RabbitDatabaseContext CreateDbContext(string[] args) {
        // Migrations are generated from the model, not from a live database, so this
        // path is only a placeholder; the file is not created by migrations add.
        DbContextOptions<RabbitDatabaseContext> options =
            new DbContextOptionsBuilder<RabbitDatabaseContext>()
                .UseSqlite("Data Source=design-time.db")
                .Options;

        return new RabbitDatabaseContext(options);
    }
}
