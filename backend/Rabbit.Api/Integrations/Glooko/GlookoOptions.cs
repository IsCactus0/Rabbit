namespace Rabbit.Api.Integrations.Glooko;

/// <summary>Settings for the Glooko collector (the "Glooko" section). Off until enabled.</summary>
public sealed class GlookoOptions {
    public bool Enabled { get; set; } = false;
    public string Email { get; set; } = string.Empty;
    public string Password { get; set; } = string.Empty;

    /// <summary>The account's region (eu, us, ca or de-fr). Empty asks Glooko which one holds the account.</summary>
    public string? Region { get; set; }

    /// <summary>The pump's time zone. Glooko gives the pump's local time.</summary>
    public string TimeZone { get; set; } = "Australia/Perth";

    /// <summary>Between 15 and 1440. The pump's data reaches Glooko in batches, so reading often gains little.</summary>
    public int IntervalMinutes { get; set; } = 30;
}
