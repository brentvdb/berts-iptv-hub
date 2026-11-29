using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace BertsIptvHub;

/// <summary>A followable sport: how to recognise its broadcasts in the TV guide.</summary>
public sealed record SportRule(string Id, string Name, Regex Match, Regex? Exclude = null, Regex? ChannelHint = null);

/// <summary>Built-in sports plus the user's own keywords (shared by every TV via data\sports.json).</summary>
public static class SportRules
{
    private const RegexOptions O = RegexOptions.IgnoreCase | RegexOptions.Compiled | RegexOptions.CultureInvariant;

    /// <summary>Checked in this order; a programme belongs to the first sport that matches.</summary>
    public static readonly SportRule[] BuiltIn =
    {
        new("motogp", "MotoGP", new(@"\bmoto\s?gp\b|\bmoto[23]\b|\bmotoe\b", O)),
        new("f1", "Formula 1", new(@"\bformula\s?(?:1|one)\b|\bf1\b|\bgrand prix\b", O),
            Exclude: new(@"\bmoto|\bf1 academy\b|\bf1 2[0-9]\b.*game|\bformula e\b|\bindycar\b|\bsnooker\b|\bdarts\b|\bhorse|\bgolf", O)),
        new("ucl", "Champions League", new(@"\bchampions league\b|\bucl\b", O),
            Exclude: new(@"\brugby\b|\bcricket\b|\bhockey\b|\bbasketball\b|\bvolleyball\b|\bwomen'?s\b.*\bhandball", O),
            ChannelHint: new(@"champions league|tnt sports|uefa", O)),
        new("epl", "Premier League", new(@"\bpremier league\b|\bepl\b", O),
            Exclude: new(@"\bdarts\b|\brugby\b|\bnetball\b|\bcricket\b|\bkabaddi\b|\bsnooker\b|\bpsl\b|\bscottish\b|\bwomen'?s super league\b", O),
            ChannelHint: new(@"premier league|\bpl\b|\bepl\b", O)),
        new("rugby", "Rugby", new(@"\brugby\b|\burc\b|\bsix nations\b|\bsuper rugby\b|\bcurrie cup\b|\bspringboks?\b|\btop 14\b|\bchampions cup\b|\bsvns\b|\bsevens\b|\ball blacks\b|\bwallabies\b|\bpumas\b", O),
            ChannelHint: new(@"rugby|florugby", O)),
        new("cricket", "Cricket", new(@"\bcricket\b|\bodi\b|\bt20i?\b|\bipl\b|\bbig bash\b|\bthe hundred\b|\btest match\b|\bproteas\b|\bsa20\b|\bashes\b", O),
            ChannelHint: new(@"cricket", O)),
        new("tennis", "Tennis", new(@"\btennis\b|\batp\b|\bwta\b|\bwimbledon\b|\broland[- ]garros\b|\bfrench open\b|\baustralian open\b|\bdavis cup\b|\bbillie jean king\b|\blaver cup\b", O),
            Exclude: new(@"\btable tennis\b|\bpadel\b|\bgolf\b", O),
            ChannelHint: new(@"tennis", O)),
    };

    /// <summary>"Live Formula 1: Abu Dhabi GP" / "LIVE:" / "(L)".</summary>
    public static readonly Regex Live = new(@"\blive\b|\(l\)|^l:", O);
    public static readonly Regex NotLive = new(@"\bhighlights?\b|\breview\b|\breplay\b|\bclassics?\b|\brewind\b|\bmagazine\b|\bpreview\b|\breaction\b|\bbest of\b|\bgoals\b|\bdocumentary\b|\b(?:re-?run|repeat)\b", O);
    private static readonly Regex Versus = new(@"\s(?:v|vs\.?)\s", O);

    private sealed record State(SportRule[] Rules, Regex? Any, int Version);
    private static volatile State _active = new(BuiltIn, Combined(BuiltIn), 0);

    public static SportRule[] Active => _active.Rules;
    public static int Version => _active.Version;

    /// <summary>Rules for the sports the user follows, plus one rule per custom keyword.</summary>
    public static void Configure(IEnumerable<string> enabledIds, IEnumerable<string> customKeywords)
    {
        var enabled = enabledIds.ToHashSet(StringComparer.OrdinalIgnoreCase);
        var rules = BuiltIn.Where(r => enabled.Contains(r.Id)).ToList();
        foreach (var kw in customKeywords.Select(k => k.Trim()).Where(k => k.Length >= 2).Distinct(StringComparer.OrdinalIgnoreCase))
            rules.Insert(0, new SportRule("custom:" + kw.ToLowerInvariant(), kw, new Regex(@"\b" + Regex.Escape(kw) + @"\b", O)));
        var arr = rules.ToArray();
        _active = new State(arr, Combined(arr), _active.Version + 1);
    }

    private static Regex? Combined(SportRule[] rules) =>
        rules.Length == 0 ? null : new Regex(string.Join("|", rules.Select(r => "(?:" + r.Match + ")")), O);

    /// <summary>Quick test used while reading the guide, to keep sports programmes up to 7 days ahead.</summary>
    public static bool AnyMatch(string title, string? desc) =>
        _active.Any is { } rx && (rx.IsMatch(title) || (desc != null && rx.IsMatch(desc)));

    public static SportRule? Classify(string title, string? desc, string channelName)
    {
        var text = title + " " + desc;
        foreach (var r in _active.Rules)
        {
            var hit = r.Match.IsMatch(title) || (desc != null && r.Match.IsMatch(desc));
            // e.g. "Arsenal v Chelsea" on "Sky Sports Premier League" with no league named in the listing.
            if (!hit && r.ChannelHint != null && r.ChannelHint.IsMatch(channelName) && Versus.IsMatch(title)) hit = true;
            if (!hit) continue;
            if (r.Exclude != null && r.Exclude.IsMatch(text)) continue;
            return r;
        }
        return null;
    }
}

/// <summary>Which sports to follow and extra keywords, shared by all TVs (data\sports.json).</summary>
public sealed class SportsSettingsStore
{
    public sealed class Data
    {
        public List<string> Enabled { get; set; } = SportRules.BuiltIn.Select(r => r.Id).ToList();
        public List<string> Keywords { get; set; } = new();
        public int AlertMinutes { get; set; } = 5;
    }

    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web) { WriteIndented = true };
    private readonly string _path;
    private readonly object _lock = new();
    private Data _data = new();

    public SportsSettingsStore(HubOptions o)
    {
        _path = Path.Combine(o.DataDirFull, "sports.json");
        try
        {
            if (File.Exists(_path)) _data = JsonSerializer.Deserialize<Data>(File.ReadAllText(_path), Json) ?? new Data();
        }
        catch { _data = new Data(); }
        SportRules.Configure(_data.Enabled, _data.Keywords);
    }

    public Data Snapshot()
    {
        lock (_lock) return new Data { Enabled = _data.Enabled.ToList(), Keywords = _data.Keywords.ToList(), AlertMinutes = _data.AlertMinutes };
    }

    public void Save(Data d)
    {
        lock (_lock)
        {
            _data = new Data
            {
                Enabled = d.Enabled.Where(id => SportRules.BuiltIn.Any(r => r.Id == id)).Distinct().ToList(),
                Keywords = d.Keywords.Select(k => k.Trim()).Where(k => k.Length >= 2).Distinct(StringComparer.OrdinalIgnoreCase).Take(30).ToList(),
                AlertMinutes = Math.Clamp(d.AlertMinutes, 0, 60),
            };
            var tmp = _path + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(_data, Json));
            File.Move(tmp, _path, overwrite: true);
            SportRules.Configure(_data.Enabled, _data.Keywords);
        }
    }
}

public sealed record SportChannelRef(int Id, string Name, bool Favorite);

public sealed record SportEvent(
    string Key, string Sport, string SportName, string Title, string? Desc,
    long Start, long End, string Day, string StartText, string EndText,
    bool Live, bool OnNow, List<SportChannelRef> Channels);

/// <summary>
/// Finds sports broadcasts in the merged TV guide (provider + public guides), groups the same event across
/// channels, and formats times in South African time (SAST, UTC+2, no daylight saving).
/// </summary>
public sealed class SportsService : BackgroundService
{
    public static readonly TimeSpan Sast = TimeSpan.FromHours(2);
    public static readonly TimeSpan Horizon = TimeSpan.FromDays(7);

    private readonly EpgIndex _epg;
    private readonly ProviderClient _provider;
    private readonly FavoritesStore _favorites;
    private readonly SportsSettingsStore _settings;
    private readonly SyncService _sync;
    private readonly HubOptions _o;
    private readonly ILogger<SportsService> _log;
    private readonly HashSet<string> _alerted = new();
    private (string sig, List<SportEvent> events) _cache = ("", new());
    private string _lastPushed = "";

    public SportsService(EpgIndex epg, ProviderClient provider, FavoritesStore favorites, SportsSettingsStore settings,
        SyncService sync, HubOptions o, ILogger<SportsService> log)
    {
        _epg = epg;
        _provider = provider;
        _favorites = favorites;
        _settings = settings;
        _sync = sync;
        _o = o;
        _log = log;
    }

    public static string FormatDay(long ms)
    {
        var t = DateTimeOffset.FromUnixTimeMilliseconds(ms).ToOffset(Sast);
        var today = DateTimeOffset.UtcNow.ToOffset(Sast).Date;
        if (t.Date == today) return "Today · " + t.ToString("ddd d MMM", CultureInfo.InvariantCulture);
        if (t.Date == today.AddDays(1)) return "Tomorrow · " + t.ToString("ddd d MMM", CultureInfo.InvariantCulture);
        return t.ToString("dddd d MMM", CultureInfo.InvariantCulture);
    }

    public static string FormatTime(long ms) =>
        DateTimeOffset.FromUnixTimeMilliseconds(ms).ToOffset(Sast).ToString("HH:mm", CultureInfo.InvariantCulture);

    public async Task<List<SportEvent>> GetAsync(CancellationToken ct)
    {
        var guide = await _epg.GetAsync(ct);
        var live = await _provider.GetLiveIndexAsync(ct);
        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var favs = _favorites.Snapshot().Live.ToHashSet();
        // Recompute when the guide or settings change, and at least every minute (for "on now").
        var sig = $"{guide.Signature}|{SportRules.Version}|{nowMs / 60000}|{string.Join(",", favs)}";
        if (_cache.sig == sig) return _cache.events;

        var horizonMs = DateTimeOffset.UtcNow.Add(Horizon).ToUnixTimeMilliseconds();
        var groups = new Dictionary<string, (SportRule rule, Programme p, bool live, List<SportChannelRef> chans)>();

        foreach (var (streamId, programmes) in guide.ByStream)
        {
            if (!live.TryGetValue(streamId, out var ch)) continue;
            foreach (var p in programmes)
            {
                if (p.End <= nowMs || p.Start >= horizonMs) continue;
                var rule = SportRules.Classify(p.Title, p.Desc, ch.Name);
                if (rule is null) continue;
                var isLive = SportRules.Live.IsMatch(p.Title) && !SportRules.NotLive.IsMatch(p.Title);
                var key = $"{rule.Id}|{p.Start / 60000}|{EpgIndex.Normalize(StripLive(p.Title))}";
                if (!groups.TryGetValue(key, out var g))
                {
                    g = (rule, p, isLive, new List<SportChannelRef>());
                    groups[key] = g;
                }
                else if (isLive && !g.live)
                {
                    groups[key] = g = (g.rule, g.p, true, g.chans);
                }
                if (g.chans.All(c => c.Id != streamId)) g.chans.Add(new SportChannelRef(streamId, ch.Name, favs.Contains(streamId)));
            }
        }

        var events = groups.Select(kv =>
            {
                var (rule, p, isLive, chans) = kv.Value;
                var ordered = chans
                    .OrderByDescending(c => c.Favorite)
                    .ThenBy(c => Regex.IsMatch(c.Name, @"backup|\bsd\b|\(b\)", RegexOptions.IgnoreCase))
                    .ThenBy(c => c.Name, StringComparer.OrdinalIgnoreCase)
                    .ToList();
                return new SportEvent(kv.Key, rule.Id, rule.Name, p.Title, p.Desc, p.Start, p.End,
                    FormatDay(p.Start), FormatTime(p.Start), FormatTime(p.End), isLive,
                    p.Start <= nowMs && nowMs < p.End, ordered);
            })
            .OrderBy(e => e.Start).ThenByDescending(e => e.Live).ThenBy(e => e.SportName)
            .ToList();

        _cache = (sig, events);
        return events;
    }

    private static string StripLive(string title) => Regex.Replace(title, @"^\s*(?:live|\(l\)|l:)\s*[:\-–]?\s*", "", RegexOptions.IgnoreCase);

    /// <summary>Every minute: tell the TVs when the list changed, and alert shortly before live events start.</summary>
    protected override async Task ExecuteAsync(CancellationToken stop)
    {
        try { await Task.Delay(TimeSpan.FromSeconds(20), stop); } catch { return; }
        while (!stop.IsCancellationRequested)
        {
            try
            {
                if (_o.ProviderConfigured)
                {
                    var events = await GetAsync(stop);
                    var pushSig = string.Join(";", events.Select(e => e.Key));
                    if (pushSig != _lastPushed)
                    {
                        _lastPushed = pushSig;
                        _sync.Broadcast(new { type = "sportsChanged", count = events.Count });
                    }

                    var minutes = _settings.Snapshot().AlertMinutes;
                    if (minutes > 0)
                    {
                        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                        foreach (var e in events.Where(e => e.Live && e.Start > nowMs && e.Start - nowMs <= minutes * 60_000L))
                        {
                            if (!_alerted.Add(e.Key)) continue;
                            _log.LogInformation("Sports alert: {Sport} {Title} at {Time} SAST", e.SportName, e.Title, e.StartText);
                            _sync.Broadcast(new { type = "sportAlert", @event = e });
                        }
                        if (_alerted.Count > 500) _alerted.Clear();
                    }
                }
            }
            catch (Exception ex) when (!stop.IsCancellationRequested)
            {
                _log.LogWarning("Sports update failed: {Msg}", ex.Message);
            }
            try { await Task.Delay(TimeSpan.FromMinutes(1), stop); } catch { return; }
        }
    }
}
