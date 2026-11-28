using Rabbit.Monitor;

WebApplicationBuilder builder = WebApplication.CreateBuilder(args);

builder.Services.AddHttpClient("rabbit", client =>
{
    client.BaseAddress = new Uri("http://127.0.0.1:5180/");
    client.Timeout = TimeSpan.FromSeconds(2);
});
builder.Services.AddSingleton<MonitorReader>();

WebApplication app = builder.Build();

// The dashboard should only be exposed through a private reverse proxy.
app.Use(async (context, next) =>
{
    context.Response.Headers["X-Content-Type-Options"] = "nosniff";
    context.Response.Headers["Referrer-Policy"] = "no-referrer";
    context.Response.Headers["Content-Security-Policy"] =
        "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; " +
        "img-src 'self'; base-uri 'none'; frame-ancestors 'none'";

    if (context.Request.Path.StartsWithSegments("/api"))
        context.Response.Headers.CacheControl = "no-store";

    await next();
});

app.UseDefaultFiles();
app.UseStaticFiles();

app.MapGet("/api/status", async (MonitorReader reader, CancellationToken cancellationToken) =>
    Results.Ok(await reader.GetStatusAsync(cancellationToken)));

app.MapGet("/api/logs", async (MonitorReader reader, CancellationToken cancellationToken) =>
    Results.Ok(await reader.GetLogsAsync(cancellationToken)));

// Loopback-only: never bind this monitoring application to 0.0.0.0.
app.Run("http://127.0.0.1:5181");
