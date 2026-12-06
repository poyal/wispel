using Dapper;
using Microsoft.Data.Sqlite;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Wispel;
using Xunit;

public class EncryptionTests : IDisposable
{
    readonly string dir = Directory.CreateTempSubdirectory("wispel-crypto-").FullName;
    string PathToDb => Path.Combine(dir, "wispel.db");
    public void Dispose() { SqliteConnection.ClearAllPools(); Directory.Delete(dir, true); }

    [Fact]
    public void EncryptsLegacyDatabasePreservingRowsAndRejectsUnkeyedReads()
    {
        const string marker = "legacy-sensitive-value-182735";
        using (var old = new SqliteConnection($"Data Source={PathToDb};Pooling=False"))
        {
            old.Open();
            old.Execute("PRAGMA journal_mode=WAL; CREATE TABLE previous(value TEXT); INSERT INTO previous VALUES(@marker)", new { marker });
        }
        var config = DatabaseEncryption.ConnectionString(PathToDb);
        using (var db = new SqliteConnection(config))
        {
            db.Open();
            Assert.Equal(marker, db.ExecuteScalar<string>("SELECT value FROM previous"));
            db.Execute("PRAGMA journal_mode=WAL; INSERT INTO previous VALUES(@marker)", new { marker });
            using var wal = File.Open(PathToDb + "-wal",FileMode.Open,FileAccess.Read,FileShare.ReadWrite | FileShare.Delete);
            using var reader = new StreamReader(wal,Encoding.Latin1,false);
            Assert.DoesNotContain(marker,reader.ReadToEnd());
        }
        SqliteConnection.ClearAllPools();
        Assert.False(File.ReadAllBytes(PathToDb).AsSpan().StartsWith("SQLite format 3"u8));
        Assert.DoesNotContain(marker, Encoding.Latin1.GetString(File.ReadAllBytes(PathToDb)));
        using var unkeyed = new SqliteConnection($"Data Source={PathToDb};Pooling=False");
        unkeyed.Open();
        Assert.Throws<SqliteException>(() => unkeyed.ExecuteScalar<long>("SELECT count(*) FROM sqlite_master"));
        using var again = new SqliteConnection(DatabaseEncryption.ConnectionString(PathToDb));
        again.Open();
        Assert.Equal(2, again.ExecuteScalar<int>("SELECT COUNT(*) FROM previous"));
        File.Move(PathToDb + ".dpapi", PathToDb + ".saved");
        Assert.Throws<InvalidDataException>(() => DatabaseEncryption.ConnectionString(PathToDb));
    }

    [Fact]
    public void SealedRetryIsIdempotentAndOnlyAuthenticatedReceiptsAreDisplayedByClients()
    {
        var store = new Store(PathToDb);
        Device Pair(string role) => store.Authenticate(store.Pair(new(store.Issue(role),"android",role)).Token);
        var s=Pair("send"); var r=Pair("receive");
        string Box() => Convert.ToBase64String(RandomNumberGenerator.GetBytes(540));
        var n=new SealedNotice(s.Id,r.Id,Guid.NewGuid().ToString(),store.Now,Box());
        Assert.Equal("queued",store.AcceptSealed(s,n));
        Assert.Equal("duplicate",store.AcceptSealed(s,n));
        Assert.Throws<ApiError>(()=>store.AcceptSealed(s,n with {Box=Box()}));
        Assert.Throws<ApiError>(()=>store.AcceptSealed(s,n with {EventId=Guid.NewGuid().ToString(),Target=s.Id}));
        Assert.Throws<ApiError>(()=>store.AcceptSealed(s,n with {Box="sms"}));
        var wire=Assert.Single(store.Pending(r.Id));
        Assert.Equal(n.Box,wire.Box);
        Assert.Equal("sealed",wire.Kind);
        Assert.Null(wire.Route);
        Assert.DoesNotContain("sms",JsonSerializer.Serialize(AppleDelivery.Payload(wire)));
        Assert.Throws<ApiError>(()=>store.Ack(r.Id,s.Id,n.EventId,"posted"));
        var proof=Box();
        store.Ack(r.Id,s.Id,n.EventId,receipt:proof);
        store.Ack(r.Id,s.Id,n.EventId,receipt:Box());
        var checkedRows=JsonSerializer.SerializeToElement(store.Checks(s)).GetProperty("events");
        Assert.Equal(proof,checkedRows[0].GetProperty("receipt").GetString());
        Assert.Empty(store.Pending(r.Id));
    }
}

