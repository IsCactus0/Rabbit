namespace Rabbit.Api.Integrations.LibreLinkUp;

public sealed class GlucoseCollectionGate : IDisposable {
    private readonly SemaphoreSlim _semaphore = new(1, 1);

    public async Task<T> RunAsync<T>(
        Func<Task<T>> operation,
        CancellationToken cancellationToken) {
        await _semaphore.WaitAsync(cancellationToken);

        try {
            return await operation();
        } finally {
            _semaphore.Release();
        }
    }

    public void Dispose() {
        _semaphore.Dispose();
    }
}
