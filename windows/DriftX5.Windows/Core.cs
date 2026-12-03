using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace DriftX5;

/// <summary>Résultat brut d'une commande envoyée à la caméra.</summary>
public record ApiResult(string Command, int Code, string Body, string? Error, long Millis, DateTime At)
{
    static readonly Regex RefusedRe = new(@"<Status>\s*0\s*</Status>", RegexOptions.IgnoreCase);
    static readonly Regex ErrMsgRe = new(@"<ErrMsg>([^<]*)</ErrMsg>", RegexOptions.IgnoreCase);

    /// <summary>La caméra répond HTTP 200 même quand elle refuse : &lt;Status&gt;0&lt;/Status&gt;&lt;ErrMsg&gt;…</summary>
    public string? CameraError
    {
        get
        {
            if (!RefusedRe.IsMatch(Body)) return null;
            var m = ErrMsgRe.Match(Body);
            return m.Success && m.Groups[1].Value.Trim().Length > 0 ? m.Groups[1].Value.Trim() : "commande refusée par la caméra";
        }
    }

    public bool Ok => Error == null && Code >= 200 && Code < 300 && CameraError == null;

    public string ShortError
    {
        get
        {
            if (Error == null && CameraError != null) return $"caméra : {CameraError}";
            if (Error == null) return $"HTTP {Code}";
            if (Error.Contains("closed", StringComparison.OrdinalIgnoreCase) ||
                Error.Contains("prematurely", StringComparison.OrdinalIgnoreCase))
                return "la caméra a coupé la connexion sans répondre";
            if (Error.Contains("canceled", StringComparison.OrdinalIgnoreCase) ||
                Error.Contains("timeout", StringComparison.OrdinalIgnoreCase))
                return "pas de réponse de la caméra";
            return Error;
        }
    }
}

public record MediaItem(string Folder, string Name)
{
    public string Path => $"{Folder}/{Name}";
    public string Extension => System.IO.Path.GetExtension(Name).TrimStart('.').ToLowerInvariant();
    public bool IsVideo => Extension is "mp4" or "mov";
    public bool IsPhoto => Extension is "jpg" or "jpeg";
    public string BaseName => System.IO.Path.GetFileNameWithoutExtension(Name);
}

public record FoundCamera(string Ip, string Model, string Serial, bool RtmpLive, string Via)
{
    public override string ToString()
    {
        var s = $"{Model} · {Ip} · {Via}";
        if (!string.IsNullOrWhiteSpace(Serial)) s += $" · n° {Serial}";
        if (RtmpLive) s += " · en direct RTMP";
        return s;
    }
}

/// <summary>Valeurs documentées par Drift pour la X5 / X5 Mini.</summary>
public static class X5
{
    /// <summary>Noms possibles pour la commande du laser (absente de la doc Drift).</summary>
    public static readonly string[] LaserCandidates =
    {
        "laser", "laser_light", "laserlight", "laser_led", "led_laser", "laser_on", "laser_switch",
        "laser_enable", "laser_status", "laser_mode", "laser_pointer", "set_laser", "light", "light_up",
        "lightup", "light_on", "light_switch", "light_mode", "red_light", "redlight", "red_led", "led_red",
        "pointer", "aim", "aim_light", "positioning", "position_light", "locate", "locate_light",
        "center_light", "cross_light", "flashlight", "flash_light", "torch", "lamp", "fill_light", "led2",
    };

    public static readonly (string Value, string Label)[] Resolutions =
    {
        ("0", "4K"), ("1", "4K UHD"), ("2", "2.7K"), ("3", "1080p"), ("4", "720p"), ("5", "WVGA"),
    };

    public static readonly Dictionary<string, int[]> VideoFrameRates = new()
    {
        ["0"] = new[] { 24, 25 },
        ["1"] = new[] { 24, 25, 30 },
        ["2"] = new[] { 24, 25, 30, 50 },
        ["3"] = new[] { 24, 25, 30, 50, 60, 100, 120 },
        ["4"] = new[] { 25, 30, 50, 60, 100, 120, 240 },
        ["5"] = new[] { 25, 30 },
    };

    public static readonly int[] Bitrates = { 2_000_000, 4_000_000, 6_000_000, 8_000_000, 12_000_000, 20_000_000 };

    public static readonly (string, string)[] Exposures = { ("4", "−2"), ("3", "−1"), ("0", "0"), ("1", "+1"), ("2", "+2") };
    public static readonly (string, string)[] Filters = { ("0", "Normal"), ("1", "Vif"), ("2", "Basse lumière"), ("3", "Aquatique") };
    public static readonly (string, string)[] Fovs = { ("140", "140°"), ("115", "115°"), ("90", "90°") };
    public static readonly (string, string)[] Levels0To5 = { ("0", "0"), ("1", "1"), ("2", "2"), ("3", "3"), ("4", "4"), ("5", "5") };

    // Réglages non documentés mais renvoyés par la X5 (get_camera_setting)
    public static readonly (string, string)[] SpeakerVolumes = Enumerable.Range(0, 7).Select(i => (i.ToString(), i.ToString())).ToArray();
    public static readonly (string, string)[] Isos = { ("0", "Auto"), ("1", "100"), ("2", "200"), ("3", "400"), ("4", "800") };
    public static readonly (string, string)[] LoopIntervals = { ("60", "1 min"), ("180", "3 min"), ("300", "5 min"), ("600", "10 min") };
    public static readonly (string, string)[] TimelapseIntervals = { ("1", "1 s"), ("2", "2 s"), ("5", "5 s"), ("10", "10 s"), ("30", "30 s"), ("60", "60 s") };

    public static string BitrateLabel(int b) => b.ToString("N0", System.Globalization.CultureInfo.InvariantCulture).Replace(',', ' ');
}

/// <summary>
/// Client de l'API HTTP publique des caméras Drift :
/// http://&lt;ip&gt;/cgi-bin/foream_remote_control?&lt;commande&gt;. Ne contacte que la caméra.
/// </summary>
public class DriftApi
{
    public static readonly HttpClient Http = new(new SocketsHttpHandler
    {
        ConnectTimeout = TimeSpan.FromSeconds(5),
        PooledConnectionLifetime = TimeSpan.FromSeconds(20),
        UseProxy = false,
    })
    { Timeout = Timeout.InfiniteTimeSpan };

    public string Host { get; }
    public event Action<ApiResult>? Logged;

    public DriftApi(string host) => Host = host.Trim();

    public string BaseUrl => $"http://{Host}";
    public string RtspUrl => $"rtsp://{Host}/live";
    public string RawH264Url => $"tcp://{Host}:8001";
    public string FileUrl(MediaItem m) => $"{BaseUrl}/DCIM/{m.Folder}/{m.Name}";

    public async Task<ApiResult> Send(string command, int timeoutMs = 6000, bool log = true)
    {
        var cleaned = command.Trim().TrimStart('?').Replace(" ", "%20").Replace("|", "%7C");
        var r = await Get("/cgi-bin/foream_remote_control?" + cleaned, timeoutMs);
        r = r with { Command = command.Trim() };
        if (log) Logged?.Invoke(r);
        return r;
    }

    public async Task<ApiResult> Get(string path, int timeoutMs = 6000)
    {
        var sw = Stopwatch.StartNew();
        try
        {
            using var cts = new CancellationTokenSource(timeoutMs);
            using var req = new HttpRequestMessage(HttpMethod.Get, BaseUrl + path);
            req.Headers.ConnectionClose = true;
            using var resp = await Http.SendAsync(req, cts.Token);
            var body = await resp.Content.ReadAsStringAsync(cts.Token);
            return new ApiResult(path, (int)resp.StatusCode, body, null, sw.ElapsedMilliseconds, DateTime.Now);
        }
        catch (Exception e)
        {
            var msg = e.InnerException?.Message ?? e.Message;
            return new ApiResult(path, -1, "", $"{e.GetType().Name}: {msg}", sw.ElapsedMilliseconds, DateTime.Now);
        }
    }

    public async Task<bool> Ping(int timeoutMs = 1500) => (await Send("get_camera_status", timeoutMs, false)).Ok;
}

/// <summary>Analyse tolérante des réponses (XML, JSON ou texte).</summary>
public static class Parsers
{
    static readonly Regex XmlTag = new(@"<([A-Za-z_][\w.-]*)>([^<]*)</\1>");
    static readonly Regex JsonPair = new("\"([A-Za-z_]\\w*)\"\\s*:\\s*(?:\"([^\"]*)\"|([-\\w.]+))");
    static readonly Regex KvLine = new(@"(?m)^\s*([A-Za-z_]\w*)\s*[=:]\s*(.*?)\s*$");
    static readonly Regex KvInline = new(@"([A-Za-z_]\w*)=([^&;,\s]*)");
    static readonly Regex FolderRe = new(@"(?<![\w])(\d{3}[A-Za-z_]{5})(?![\w])");
    static readonly Regex FileRe = new(@"(?:(\d{3}[A-Za-z_]{5})[/\\]+)?([A-Za-z0-9_\-]+\.(?:jpg|jpeg|mp4|mov|thm))", RegexOptions.IgnoreCase);
    static readonly Regex Href = new("href=\"([^\"?#]+)\"", RegexOptions.IgnoreCase);

    public static Dictionary<string, string> KeyValues(string body)
    {
        var m = new Dictionary<string, string>();
        foreach (Match x in XmlTag.Matches(body)) m[x.Groups[1].Value.ToLowerInvariant()] = x.Groups[2].Value.Trim();
        if (m.Count == 0)
            foreach (Match x in JsonPair.Matches(body))
                m[x.Groups[1].Value.ToLowerInvariant()] = (x.Groups[2].Success ? x.Groups[2].Value : x.Groups[3].Value).Trim();
        if (m.Count == 0)
            foreach (Match x in KvLine.Matches(body)) m[x.Groups[1].Value.ToLowerInvariant()] = x.Groups[2].Value;
        if (m.Count == 0)
            foreach (Match x in KvInline.Matches(body)) m[x.Groups[1].Value.ToLowerInvariant()] = x.Groups[2].Value;
        return m;
    }

    public static List<string> Folders(string body) =>
        FolderRe.Matches(body).Select(x => x.Groups[1].Value)
            .Where(f => !body.Contains(f + ".", StringComparison.OrdinalIgnoreCase))
            .Distinct().ToList();

    public static List<MediaItem> Files(string body, string? defaultFolder) =>
        FileRe.Matches(body)
            .Select(x => (Folder: x.Groups[1].Success && x.Groups[1].Value.Length > 0 ? x.Groups[1].Value : defaultFolder, Name: x.Groups[2].Value))
            .Where(t => t.Folder != null)
            .Select(t => new MediaItem(t.Folder!, t.Name))
            .Distinct().ToList();

    public static List<string> Hrefs(string html) =>
        Href.Matches(html).Select(x => x.Groups[1].Value.TrimEnd('/').Split('/').Last())
            .Where(s => s.Length > 0 && s != "..").Distinct().ToList();
}

/// <summary>Recherche de la caméra : annonce UDP (port 5555) + test des adresses du Wi-Fi de la caméra.</summary>
public static class Discovery
{
    public const int UdpPort = 5555;
    public const string ApIp = "192.168.42.1";

    public static async Task Search(Action<FoundCamera> onFound, Action<string> onError, int durationMs = 6000)
    {
        var tasks = new List<Task> { ListenUdp(onFound, onError, durationMs) };
        foreach (var ip in Candidates())
        {
            tasks.Add(Task.Run(async () =>
            {
                if (await new DriftApi(ip).Ping())
                    onFound(new FoundCamera(ip, "Drift", "", false, "Wi-Fi de la caméra"));
            }));
        }
        await Task.WhenAll(tasks);
    }

    public static IEnumerable<string> Candidates()
    {
        var list = new List<string> { ApIp };
        try
        {
            list.AddRange(NetworkInterface.GetAllNetworkInterfaces()
                .Where(n => n.OperationalStatus == OperationalStatus.Up)
                .SelectMany(n => n.GetIPProperties().GatewayAddresses)
                .Select(g => g.Address)
                .Where(a => a.AddressFamily == AddressFamily.InterNetwork && !a.Equals(IPAddress.Any))
                .Select(a => a.ToString()));
        }
        catch
        {
            // pas bloquant
        }
        return list.Distinct();
    }

    static async Task ListenUdp(Action<FoundCamera> onFound, Action<string> onError, int durationMs)
    {
        try
        {
            using var udp = new UdpClient();
            udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            udp.Client.Bind(new IPEndPoint(IPAddress.Any, UdpPort));
            var end = DateTime.UtcNow.AddMilliseconds(durationMs);
            while (true)
            {
                var left = end - DateTime.UtcNow;
                if (left <= TimeSpan.Zero) break;
                using var cts = new CancellationTokenSource(left);
                UdpReceiveResult res;
                try
                {
                    res = await udp.ReceiveAsync(cts.Token);
                }
                catch (OperationCanceledException)
                {
                    break;
                }
                var parts = Encoding.UTF8.GetString(res.Buffer).Trim().Split('|');
                if (parts.Length == 0 || parts[0].Trim() != "5") continue;
                onFound(new FoundCamera(
                    res.RemoteEndPoint.Address.ToString(),
                    parts.Length > 2 && parts[2].Trim().Length > 0 ? parts[2].Trim() : "Drift",
                    parts.Length > 1 ? parts[1].Trim() : "",
                    parts[^1].Trim().Equals("L", StringComparison.OrdinalIgnoreCase),
                    "Réseau local"));
            }
        }
        catch (Exception e)
        {
            onError($"Écoute UDP impossible : {e.Message}");
        }
    }
}

/// <summary>Préférences locales (%AppData%\DriftX5\settings.json).</summary>
public class Prefs
{
    readonly string _file;
    readonly Dictionary<string, string> _values;

    public Prefs()
    {
        var dir = System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "DriftX5");
        Directory.CreateDirectory(dir);
        _file = System.IO.Path.Combine(dir, "settings.json");
        try
        {
            _values = File.Exists(_file)
                ? JsonSerializer.Deserialize<Dictionary<string, string>>(File.ReadAllText(_file)) ?? new()
                : new();
        }
        catch
        {
            _values = new();
        }
    }

    public string Get(string key, string def = "") => _values.TryGetValue(key, out var v) ? v : def;

    public void Set(string key, string value)
    {
        _values[key] = value;
        try { File.WriteAllText(_file, JsonSerializer.Serialize(_values)); } catch { }
    }

    public IEnumerable<KeyValuePair<string, string>> All => _values;
}

/// <summary>
/// Démarrage de l'aperçu comme l'app officielle (puce Ambarella) : session JSON sur le port 7878,
/// démarrage du viseur, puis image H.264 brute sur le port 8001.
/// </summary>
public static class AmbaSession
{
    public const int Port = 7878;
    static readonly Regex TokenRe = new("\"msg_id\"\\s*:\\s*257[^}]*?\"param\"\\s*:\\s*(\\d+)|\"param\"\\s*:\\s*(\\d+)[^}]*?\"msg_id\"\\s*:\\s*257");
    static readonly Regex RvalRe = new("\"rval\"\\s*:\\s*(-?\\d+)[^}]*?\"msg_id\"\\s*:\\s*(\\d+)|\"msg_id\"\\s*:\\s*(\\d+)[^}]*?\"rval\"\\s*:\\s*(-?\\d+)");

    public static async Task<bool> StartViewfinder(string host, Action<string, string, bool> log)
    {
        try
        {
            using var client = new TcpClient();
            using (var cts = new CancellationTokenSource(4000))
                await client.ConnectAsync(host, Port, cts.Token);
            var stream = client.GetStream();

            const string open = "{\"msg_id\":257,\"token\":0}";
            await stream.WriteAsync(Encoding.UTF8.GetBytes(open));
            var r1 = await ReadFor(stream, 1500, b => TokenRe.IsMatch(b));
            log($"7878 · {open}", r1, true);
            var m = TokenRe.Match(r1);
            var token = m.Success ? (m.Groups[1].Success ? m.Groups[1].Value : m.Groups[2].Value) : "0";

            foreach (var param in new[] { "\"none_force\"", null })
            {
                var cmd = param != null
                    ? $"{{\"msg_id\":259,\"token\":{token},\"param\":{param}}}"
                    : $"{{\"msg_id\":259,\"token\":{token}}}";
                await stream.WriteAsync(Encoding.UTF8.GetBytes(cmd));
                var r = await ReadFor(stream, 1500, b => RvalOf(b, 259) != null);
                var rval = RvalOf(r, 259);
                log($"7878 · {cmd}", r.Length == 0 ? "(pas de réponse)" : r, rval is null or 0);
                if (rval == 0) return true;
                if (rval == null) return false;
            }
            return false;
        }
        catch (Exception e)
        {
            log("7878 · connexion", $"{e.GetType().Name}: {e.Message}", false);
            return false;
        }
    }

    static int? RvalOf(string body, int msgId)
    {
        foreach (Match m in RvalRe.Matches(body))
        {
            var (rval, id) = m.Groups[1].Success ? (m.Groups[1].Value, m.Groups[2].Value) : (m.Groups[4].Value, m.Groups[3].Value);
            if (int.TryParse(id, out var i) && i == msgId && int.TryParse(rval, out var r)) return r;
        }
        return null;
    }

    static async Task<string> ReadFor(NetworkStream stream, int maxMs, Func<string, bool> done)
    {
        var sb = new StringBuilder();
        var buf = new byte[4096];
        using var cts = new CancellationTokenSource(maxMs);
        try
        {
            while (true)
            {
                var n = await stream.ReadAsync(buf, cts.Token);
                if (n <= 0) break;
                sb.Append(Encoding.UTF8.GetString(buf, 0, n));
                if (done(sb.ToString())) break;
            }
        }
        catch (OperationCanceledException)
        {
            // délai écoulé
        }
        return sb.ToString();
    }
}
