using System.Security.Cryptography;
using Dapper;
using Microsoft.Data.Sqlite;

namespace Wispel;

public static class DatabaseEncryption
{
    // The Windows service and the portable process each use their own logon identity.
    // Only the account that first opens this database can unwrap its key.
    public static string ConnectionString(string path)
    {
        path = Path.GetFullPath(path);
        using var initLock = new FileStream(path + ".init", FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
        var keyPath = path + ".dpapi";
        var exists = File.Exists(path) && new FileInfo(path).Length > 0;
        var plain = false;
        if (exists)
        {
            using var file = File.Open(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            Span<byte> header = stackalloc byte[16];
            plain = file.Read(header) == header.Length && header.SequenceEqual("SQLite format 3\0"u8);
        }
        if (!File.Exists(keyPath))
        {
            if (exists && !plain) throw new InvalidDataException("Encrypted database key is missing.");
            var raw = RandomNumberGenerator.GetBytes(32);
            try
            {
                var blob = ProtectedData.Protect(raw, null, DataProtectionScope.CurrentUser);
                var temp = keyPath + ".new";
                using (var f = new FileStream(temp, FileMode.Create, FileAccess.Write, FileShare.None))
                {
                    f.Write(blob);
                    f.Flush(true);
                }
                File.Move(temp, keyPath);
            }
            finally { CryptographicOperations.ZeroMemory(raw); }
        }
        var key = ProtectedData.Unprotect(File.ReadAllBytes(keyPath), null, DataProtectionScope.CurrentUser);
        string password;
        try
        {
            if (key.Length != 32) throw new InvalidDataException("Invalid database key.");
            password = Convert.ToHexString(key);
        }
        finally { CryptographicOperations.ZeroMemory(key); }
        var builder = new SqliteConnectionStringBuilder { DataSource = path, DefaultTimeout = 10, Pooling = false };
        if (plain)
        {
            using var old = new SqliteConnection(builder.ToString());
            old.Open();
            // Reading SQLite's schema first also allows recovery of an interrupted native transaction.
            old.ExecuteScalar<long>("SELECT count(*) FROM sqlite_master");
            if (old.ExecuteScalar<string>("PRAGMA journal_mode=DELETE") != "delete")
                throw new IOException("Stop other database users before migration.");
            old.ExecuteScalar<string>("SELECT sqlite3mc_version()"); // Fail closed with a non-encrypting provider.
            old.Execute("PRAGMA synchronous=FULL");
            old.Execute("PRAGMA rekey='" + password + "'");
        }
        builder.Password = password;
        using (var verified = new SqliteConnection(builder.ToString()))
        {
            verified.Open();
            verified.ExecuteScalar<string>("SELECT sqlite3mc_version()");
            if (verified.ExecuteScalar<string>("PRAGMA quick_check") != "ok")
                throw new InvalidDataException("Database verification failed.");
        }
        builder.Pooling = true;
        return builder.ToString();
    }
}

