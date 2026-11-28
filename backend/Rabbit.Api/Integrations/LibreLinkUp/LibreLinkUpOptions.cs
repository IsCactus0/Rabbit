namespace Rabbit.Api.Integrations.LibreLinkUp;

public sealed class LibreLinkUpOptions {
    public string Email { get; set; } = string.Empty;
    public string Password { get; set; } = string.Empty;

    public string Version { get; set; } = "4.16.0";
    public string? PatientID { get; set; }
}