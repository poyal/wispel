using Dapper;

namespace Wispel;

public record SealedNotice(string SourceId, string Target, string EventId, long OccurredAt, string Box);

public sealed partial class Store
{
    static bool ValidBox(string? value)
    {
        if (value == null || value.Length != 720) return false;
        Span<byte> buf = stackalloc byte[540];
        return Convert.TryFromBase64String(value, buf, out var count) && count == 540
            && value == Convert.ToBase64String(buf[..count]);
    }

    public string AcceptSealed(Device sender, SealedNotice n) => Write((db, tx) =>
    {
        if (sender.Id != n.SourceId || !Active(db, tx, sender.Id) ||
            (sender.Role != "send" && sender.Id != n.Target))
            throw new ApiError(403, "wrong_sender");
        if (!Guid.TryParseExact(n.EventId, "D", out var eid) || eid.ToString() != n.EventId ||
            !ValidBox(n.Box) || n.OccurredAt <= 0 || n.OccurredAt > Now + 300000)
            throw new ApiError(400, "invalid_sealed_event");
        var prior = db.QuerySingleOrDefault<SealedNotice>("""
            SELECT sourceId,target,eventId,occurredAt,box FROM events WHERE sourceId=@SourceId AND eventId=@EventId
            """, n, tx);
        if (prior != null)
            return prior == n ? "duplicate" : throw new ApiError(409, "conflict");
        if (db.ExecuteScalar<long>("SELECT count(*) FROM devices WHERE id=@Target AND active=1 AND role='receive'", n, tx) != 1)
            throw new ApiError(409, "receiver_changed");
        var status = n.OccurredAt <= Now - Day ? "expired" : "queued";
        db.Execute("""
            INSERT INTO events(sourceId,eventId,target,occurredAt,created,status,kind,box)
            VALUES(@SourceId,@EventId,@Target,@OccurredAt,@created,@status,'sealed',@Box)
            """, new { n.SourceId,n.EventId,n.Target,n.OccurredAt,created=Now,status,n.Box },tx);
        db.Execute("UPDATE devices SET lastSeen=@now WHERE id=@id",new { now=Now,id=sender.Id },tx);
        return status;
    });
}

