// RimDroidDualBridge — the game side of the dual-screen UI on RimWorld 1.7 (.NET engine).
//
// A second startup hook (listed before RimDroidClrHooks, whose Initialize never returns on 1.7.5013+).
// It only runs when the app sets RIMDROID_DUAL_TOKEN (the instance's "game UI on the second screen").
//
// The app's bottom screen (com.rimdroid.dual.DualUiClient) connects to 127.0.0.1:RIMDROID_DUAL_PORT,
// sends {"c":"hello","token":...} and then gets one JSON line per change of what it shows: the main
// tabs, game speed, the selection and its gizmos (commands). It sends commands back ("tab", "speed",
// "pause", "gizmo", "deselect", "hideTop"). Everything touching the game runs on the game's thread,
// through Waylith's AndroidHost.Post (as RimDroidClrHooks' placing pump), about ten times a second.
//
// Reflection only: no game assembly is referenced or shipped. Every lookup may fail on another game
// build; what fails is left out of the state and logged once.
//
// hideTop: the game's own bottom bar (main buttons) and the inspect pane with its gizmo grid are
// hidden while the bottom screen shows them: MainButtonDef.buttonVisible off, the Inspect tab closed
// whenever it opens (the selection must survive that; if it does not, inspect hiding turns itself off).
using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;

internal static class StartupHook
{
    public static void Initialize()
    {
        try { DualBridge.Start(); }
        catch (Exception e) { DualBridge.Log(6, "start failed: " + e); }
    }
}

internal static partial class DualBridge
{
    const string Tag = "RimDroid/DualBridge";
    const BindingFlags All = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.Static;

    static string token;
    static int port;

    // ---- threads ----------------------------------------------------------------------------------

    static readonly object gate = new object();
    static readonly Queue<JsonElement> commands = new Queue<JsonElement>();
    static Stream clientStream;        // the connected, authenticated client (null: none)
    static int clientGeneration;       // bumps on each new client: the next state is sent in full
    static string lastSent;
    static volatile bool hideTopWanted;
    static int pumpPending;

    public static void Start()
    {
        token = Environment.GetEnvironmentVariable("RIMDROID_DUAL_TOKEN");
        if (string.IsNullOrEmpty(token)) return;   // the feature is off for this instance
        if (!int.TryParse(Environment.GetEnvironmentVariable("RIMDROID_DUAL_PORT"), out port)) port = 47617;
        new Thread(ServerLoop) { IsBackground = true, Name = "rd-dual-server" }.Start();
        new Thread(PumpLoop) { IsBackground = true, Name = "rd-dual-pump" }.Start();
        Log(4, "started on 127.0.0.1:" + port);
    }

    static void ServerLoop()
    {
        TcpListener listener;
        try
        {
            listener = new TcpListener(IPAddress.Loopback, port);
            listener.Start();
        }
        catch (Exception e) { Log(6, "cannot listen on " + port + ": " + e.Message); return; }
        for (;;)
        {
            TcpClient c;
            try { c = listener.AcceptTcpClient(); }
            catch (Exception e) { Log(5, "accept: " + e.Message); Thread.Sleep(500); continue; }
            new Thread(() => ServeClient(c)) { IsBackground = true, Name = "rd-dual-client" }.Start();
        }
    }

    static void ServeClient(TcpClient c)
    {
        NetworkStream s = null;
        bool authed = false;
        try
        {
            c.NoDelay = true;
            s = c.GetStream();
            var reader = new StreamReader(s, new UTF8Encoding(false));
            string line;
            while ((line = reader.ReadLine()) != null)
            {
                JsonElement msg;
                try { msg = JsonDocument.Parse(line).RootElement.Clone(); }
                catch { continue; }
                string cmd = Str(msg, "c");
                if (!authed)
                {
                    if (cmd != "hello" || Str(msg, "token") != token) { Log(5, "client refused"); break; }
                    authed = true;
                    lock (gate)
                    {
                        try { clientStream?.Dispose(); } catch { }
                        clientStream = s;
                        clientGeneration++;
                        lastSent = null;
                        ResetIcons();
                    }
                    hideTopWanted = Bool(msg, "hideTop");
                    ReadHide(msg);
                    Log(4, "client connected (hideTop=" + hideTopWanted + ")");
                    continue;
                }
                if (cmd == "hideTop") { ReadHide(msg); hideTopWanted = Bool(msg, "v"); continue; }
                lock (gate) { if (commands.Count < 64) commands.Enqueue(msg); }
            }
        }
        catch (Exception e) { if (authed) Log(4, "client gone: " + e.Message); }
        finally
        {
            lock (gate)
            {
                if (clientStream == s) { clientStream = null; hideTopWanted = false; }
            }
            try { c.Dispose(); } catch { }
        }
    }

    static void Send(string json)
    {
        Stream s;
        lock (gate) s = clientStream;
        if (s == null) return;
        try
        {
            byte[] b = Encoding.UTF8.GetBytes(json + "\n");
            lock (s) s.Write(b, 0, b.Length);
        }
        catch (Exception e)
        {
            Log(4, "send failed: " + e.Message);
            lock (gate) { if (clientStream == s) clientStream = null; }
        }
    }

    // The game's thread, through Waylith's AndroidHost.Post (1.7.5013+). Older builds (GLFW) get nothing.
    static void PumpLoop()
    {
        MethodInfo post = null;
        object[] postArgs = null;
        for (int tries = 0; post == null; tries++)
        {
            Thread.Sleep(1000);
            Type host = Type.GetType("Waylith.Windowing.Backends.Android.AndroidHost, Waylith.Windowing", false);
            Type platform = host?.Assembly.GetType("Waylith.Windowing.Backends.Android.AndroidPlatform");
            Type action = platform != null ? typeof(Action<>).MakeGenericType(platform) : null;
            post = action != null ? host.GetMethod("Post", BindingFlags.NonPublic | BindingFlags.Static, null, new[] { action }, null) : null;
            if (post != null)
            {
                Delegate d = Delegate.CreateDelegate(action, typeof(DualBridge).GetMethod(nameof(OnGameThread), BindingFlags.NonPublic | BindingFlags.Static));
                postArgs = new object[] { d };
            }
            else if (tries == 30) { Log(5, "AndroidHost.Post not found (game older than 1.7.5013?): bridge idle"); return; }
        }
        Log(4, "game-thread pump bound");
        for (;;)
        {
            Thread.Sleep(100);
            if (Interlocked.CompareExchange(ref pumpPending, 1, 0) != 0) continue;
            try { post.Invoke(null, postArgs); }
            catch { pumpPending = 0; }
        }
    }

    static void OnGameThread(object platform)
    {
        try
        {
            if (!Bind())
            {
                // Still loading or in the main menu: tell the app so, once per connection.
                const string menu = "{\"t\":\"state\",\"inGame\":false}";
                bool linked;
                lock (gate) linked = clientStream != null;
                if (linked && lastSent != menu) { lastSent = menu; Send(menu); }
                return;
            }
            List<JsonElement> todo = null;
            lock (gate)
            {
                if (commands.Count > 0) { todo = new List<JsonElement>(commands); commands.Clear(); }
            }
            if (todo != null) foreach (JsonElement c in todo) Run(c);
            SendIcons();
            ApplyHideTop();
            bool connected;
            lock (gate) connected = clientStream != null;
            if (!connected) return;
            List<GizmoGroup> groups;
            string state = BuildState(out groups);
            if (state != null && state != lastSent)
            {
                lastSent = state;
                sentGroups = groups;
                sentArchItems = archItems;
                sentLetters = homeLetters;
                sentAlerts = homeAlerts;
                sentMessages = homeMessages;
                sentVersion++;
                Send("{\"v\":" + sentVersion + "," + state.Substring(1));
            }
        }
        catch (Exception e) { LogOnce("tick", "tick failed: " + e); }
        finally { pumpPending = 0; }
    }

    // ---- game binding -----------------------------------------------------------------------------

    static bool bound;
    static Assembly game;
    static Type tFind, tThing, tGizmo, tCommand, tCommandToggle, tISelectable, tEvent, tMainButtonDef;
    static PropertyInfo pCurrentMap, pTickManager, pSelector, pMainTabsRoot, pReverseDesignators;
    static IList mainButtonDefs;
    static object inspectDef;
    static FieldInfo fButtonVisible;
    static readonly Dictionary<object, bool> originalVisible = new Dictionary<object, bool>();

    static bool Bind()
    {
        if (bound) return true;
        if (game == null)
        {
            foreach (Assembly a in AppDomain.CurrentDomain.GetAssemblies())
            {
                if (a.IsDynamic) continue;
                if (a.GetType("Verse.Find", false) != null) { game = a; break; }
            }
            if (game == null) return false;
        }
        // Nothing below may run before the game has loaded its defs: touching a DefOf class (or the
        // def lists) that early initialises it empty, and the bridge would find no tabs.
        if (!DefsLoaded()) return false;
        tFind = game.GetType("Verse.Find");
        tThing = game.GetType("Verse.Thing");
        tGizmo = game.GetType("Verse.Gizmo");
        tCommand = game.GetType("Verse.Command");
        tCommandToggle = game.GetType("Verse.Command_Toggle");
        tISelectable = game.GetType("Verse.ISelectable");
        tMainButtonDef = FindType("MainButtonDef");
        tEvent = FindTypeAnywhere("UnityEngine.Event");
        pCurrentMap = tFind?.GetProperty("CurrentMap", All);
        pTickManager = tFind?.GetProperty("TickManager", All);
        pSelector = tFind?.GetProperty("Selector", All);
        pMainTabsRoot = tFind?.GetProperty("MainTabsRoot", All);
        pReverseDesignators = tFind?.GetProperty("ReverseDesignatorDatabase", All);
        if (tMainButtonDef != null)
        {
            Type db = game.GetType("Verse.DefDatabase`1")?.MakeGenericType(tMainButtonDef);
            mainButtonDefs = db?.GetProperty("AllDefsListForReading", All)?.GetValue(null) as IList;
            fButtonVisible = tMainButtonDef.GetField("buttonVisible", All);
            FieldInfo fDefName = game.GetType("Verse.Def")?.GetField("defName", All);
            if (mainButtonDefs != null && fDefName != null)
                foreach (object d in mainButtonDefs)
                    if ((fDefName.GetValue(d) as string) == "Inspect") { inspectDef = d; break; }
        }
        if (pCurrentMap == null || pSelector == null || mainButtonDefs == null) return false;
        bound = true;
        Log(4, "bound to " + game.GetName().Name + ": tabs=" + mainButtonDefs.Count + " event=" + (tEvent != null)
            + " reverseDesignators=" + (pReverseDesignators != null) + " inspect=" + (inspectDef != null));
        return true;
    }

    static PropertyInfo pProgramState;

    /** True once the game has reached a map (Verse.Current.ProgramState == Playing): defs are loaded by then. */
    static bool DefsLoaded()
    {
        if (pProgramState == null) pProgramState = game.GetType("Verse.Current")?.GetProperty("ProgramState", All);
        object st = pProgramState?.GetValue(null);
        return st != null && st.ToString() == "Playing";
    }

    static Type FindType(string simpleName)
    {
        return game.GetType("RimWorld." + simpleName, false) ?? game.GetType("Verse." + simpleName, false);
    }

    static Type FindTypeAnywhere(string fullName)
    {
        foreach (Assembly a in AppDomain.CurrentDomain.GetAssemblies())
        {
            if (a.IsDynamic) continue;
            Type t = a.GetType(fullName, false);
            if (t != null) return t;
        }
        return null;
    }

    // ---- state ------------------------------------------------------------------------------------

    sealed class GizmoGroup
    {
        public object first;
        public List<object> members = new List<object>();
    }

    static List<GizmoGroup> gizmoGroups = new List<GizmoGroup>();
    static List<GizmoGroup> sentGroups = new List<GizmoGroup>();   // the gizmos of the last state sent
    static int sentVersion;

    static string BuildState(out List<GizmoGroup> groups)
    {
        groups = null;
        var ms = new MemoryStream();
        using (var w = new Utf8JsonWriter(ms))
        {
            w.WriteStartObject();
            w.WriteString("t", "state");
            object map = Get(pCurrentMap, null);
            try { CollectMessages(hideTopWanted && map != null && hideMsgs); } catch (Exception e) { LogOnce("collectmsgs", "messages log: " + e.Message); }
            w.WriteBoolean("inGame", map != null);
            WriteSpeed(w);
            WriteTabs(w);
            WriteSelection(w, map != null);
            WriteMenu(w);
            WriteArchitect(w, map != null);
            WritePanelTabs(w);
            WritePanel(w, map);
            WriteHome(w, map);
            WriteDialog(w);
            w.WriteEndObject();
        }
        groups = gizmoGroups;
        return Encoding.UTF8.GetString(ms.ToArray());
    }

    static void WriteSpeed(Utf8JsonWriter w)
    {
        object tm = Get(pTickManager, null);
        if (tm == null) return;
        try
        {
            object speed = tm.GetType().GetProperty("CurTimeSpeed", All)?.GetValue(tm);
            if (speed != null) w.WriteNumber("speed", Convert.ToInt32(speed));
            object paused = tm.GetType().GetProperty("Paused", All)?.GetValue(tm);
            if (paused is bool p) w.WriteBoolean("paused", p);
        }
        catch (Exception e) { LogOnce("speed", "speed: " + e.Message); }
    }

    static void WriteTabs(Utf8JsonWriter w)
    {
        object root = Get(pMainTabsRoot, null);
        object open = null;
        try { open = root?.GetType().GetProperty("OpenTab", All)?.GetValue(root); } catch { }
        w.WriteStartArray("tabs");
        foreach (object def in mainButtonDefs)
        {
            try
            {
                if (def == null || ReferenceEquals(def, inspectDef)) continue;
                bool visible = originalVisible.TryGetValue(def, out bool ov) ? ov : (fButtonVisible == null || (bool)fButtonVisible.GetValue(def));
                if (!visible) continue;
                object worker = def.GetType().GetProperty("Worker", All)?.GetValue(def);
                bool disabled = false;
                if (worker != null)
                {
                    object v = worker.GetType().GetProperty("Disabled", All)?.GetValue(worker);
                    if (v is bool b) disabled = b;
                }
                w.WriteStartObject();
                w.WriteString("id", DefName(def));
                w.WriteString("label", Label(def));
                w.WriteBoolean("active", ReferenceEquals(def, open));
                if (disabled) w.WriteBoolean("disabled", true);
                w.WriteEndObject();
            }
            catch (Exception e) { LogOnce("tab", "tab: " + e.Message); }
        }
        w.WriteEndArray();
    }

    static void WriteSelection(Utf8JsonWriter w, bool inGame)
    {
        gizmoGroups = new List<GizmoGroup>();
        IList selected = SelectedObjects();
        w.WriteStartObject("sel");
        int count = selected?.Count ?? 0;
        w.WriteNumber("count", count);
        if (count > 0)
        {
            object first = selected[0];
            w.WriteString("label", count == 1 ? Label(first) : Label(first) + " (+" + (count - 1) + ")");
            if (tPawn == null) tPawn = game.GetType("Verse.Pawn");
            if (count == 1 && tPawn != null && tPawn.IsInstanceOfType(first)) w.WriteBoolean("pawn", true);
            if (count == 1)
            {
                string info = null;
                try { info = first.GetType().GetMethod("GetInspectString", All, null, Type.EmptyTypes, null)?.Invoke(first, null) as string; }
                catch { }
                if (!string.IsNullOrEmpty(info))
                {
                    info = StripTags(info);
                    if (info.Length > 600) info = info.Substring(0, 600);
                    w.WriteString("info", info);
                }
            }
        }
        w.WriteEndObject();
        w.WriteStartArray("gizmos");
        if (inGame && count > 0)
        {
            CollectGizmos(selected);
            for (int i = 0; i < gizmoGroups.Count; i++) WriteGizmo(w, i, gizmoGroups[i]);
        }
        w.WriteEndArray();
        if (inGame) WriteStore(w, selected);   // a stockpile, a shelf ...: its storage settings
        if (inGame) WriteBills(w, selected);   // a work table: its bills
    }

    static IList SelectedObjects()
    {
        object sel = Get(pSelector, null);
        if (sel == null) return null;
        try { return sel.GetType().GetProperty("SelectedObjects", All)?.GetValue(sel) as IList; }
        catch { return null; }
    }

    static void CollectGizmos(IList selected)
    {
        var all = new List<object>();
        MethodInfo getGizmos = tISelectable?.GetMethod("GetGizmos");
        foreach (object o in selected)
        {
            if (o == null || getGizmos == null || !tISelectable.IsInstanceOfType(o)) continue;
            try
            {
                if (getGizmos.Invoke(o, null) is IEnumerable gizmos)
                    foreach (object g in gizmos) if (g != null) all.Add(g);
            }
            catch (Exception e) { LogOnce("gizmos", "GetGizmos: " + (e.InnerException ?? e).Message); }
            AddReverseDesignations(o, all);
        }
        MethodInfo groupsWith = tGizmo?.GetMethod("GroupsWith", All);
        PropertyInfo visibleProp = tGizmo?.GetProperty("Visible", All);
        foreach (object g in all)
        {
            try { if (visibleProp != null && visibleProp.GetValue(g) is bool vis && !vis) continue; } catch { }
            GizmoGroup into = null;
            if (groupsWith != null)
            {
                foreach (GizmoGroup gg in gizmoGroups)
                {
                    try { if ((bool)groupsWith.Invoke(gg.first, new[] { g })) { into = gg; break; } }
                    catch { }
                }
            }
            if (into == null) { into = new GizmoGroup { first = g }; gizmoGroups.Add(into); }
            into.members.Add(g);
        }
        PropertyInfo orderProp = tGizmo?.GetProperty("Order", All);
        if (orderProp != null)
        {
            var keyed = new List<KeyValuePair<float, GizmoGroup>>();
            for (int i = 0; i < gizmoGroups.Count; i++)
            {
                float order = 0f;
                try { order = Convert.ToSingle(orderProp.GetValue(gizmoGroups[i].first)); } catch { }
                keyed.Add(new KeyValuePair<float, GizmoGroup>(order + i * 1e-4f, gizmoGroups[i]));   // stable
            }
            keyed.Sort((a, b) => a.Key.CompareTo(b.Key));
            gizmoGroups = keyed.ConvertAll(k => k.Value);
        }
    }

    // As InspectGizmoGrid: the reverse designators (hunt, deconstruct, cut ...) that accept the thing.
    static void AddReverseDesignations(object thing, List<object> into)
    {
        if (pReverseDesignators == null || tThing == null || !tThing.IsInstanceOfType(thing)) return;
        try
        {
            object db = pReverseDesignators.GetValue(null);
            if (!(db?.GetType().GetProperty("AllDesignators", All)?.GetValue(db) is IEnumerable designators)) return;
            foreach (object des in designators)
            {
                try
                {
                    MethodInfo can = des.GetType().GetMethod("CanDesignateThing", All, null, new[] { tThing }, null);
                    object report = can?.Invoke(des, new[] { thing });
                    object accepted = report?.GetType().GetProperty("Accepted", All)?.GetValue(report)
                                      ?? report?.GetType().GetField("accepted", All)?.GetValue(report);
                    if (!(accepted is bool ok) || !ok) continue;
                    MethodInfo create = des.GetType().GetMethod("CreateReverseDesignationCommand", All, null, new[] { tThing }, null);
                    object cmd = create?.Invoke(des, new[] { thing });
                    if (cmd != null) into.Add(cmd);
                }
                catch { }
            }
        }
        catch (Exception e) { LogOnce("reverse", "reverse designators: " + e.Message); }
    }

    static void WriteGizmo(Utf8JsonWriter w, int index, GizmoGroup group)
    {
        object g = group.first;
        Type t = g.GetType();
        string label = null, desc = null, reason = null;
        bool disabled = false;
        try { label = t.GetProperty("LabelCap", All)?.GetValue(g)?.ToString(); } catch { }
        if (string.IsNullOrEmpty(label)) try { label = t.GetField("defaultLabel", All)?.GetValue(g)?.ToString(); } catch { }
        try { desc = t.GetProperty("Desc", All)?.GetValue(g)?.ToString(); } catch { }
        if (string.IsNullOrEmpty(desc)) try { desc = t.GetField("defaultDesc", All)?.GetValue(g)?.ToString(); } catch { }
        try { disabled = t.GetField("disabled", All)?.GetValue(g) is bool d && d; } catch { }
        try { reason = t.GetField("disabledReason", All)?.GetValue(g)?.ToString(); } catch { }
        // A weapon's attack command has no label or icon of its own: the game draws the weapon.
        if (string.IsNullOrEmpty(label)) label = Label(Mem(Mem(g, "ownerThing"), "def"));
        if (string.IsNullOrEmpty(label))
        {
            label = !string.IsNullOrEmpty(desc) ? FirstLine(desc) : t.Name;
            if (label.Length > 40) label = label.Substring(0, 40);
        }
        w.WriteStartObject();
        w.WriteNumber("i", index);
        w.WriteString("label", StripTags(label));
        if (!string.IsNullOrEmpty(desc)) w.WriteString("desc", StripTags(desc.Length > 400 ? desc.Substring(0, 400) : desc));
        if (disabled)
        {
            w.WriteBoolean("disabled", true);
            if (!string.IsNullOrEmpty(reason)) w.WriteString("reason", StripTags(reason));
        }
        if (tCommandToggle != null && tCommandToggle.IsInstanceOfType(g))
        {
            try
            {
                if (tCommandToggle.GetField("isActive", All)?.GetValue(g) is Delegate active)
                    w.WriteBoolean("toggle", (bool)active.DynamicInvoke());
            }
            catch { }
        }
        if (group.members.Count > 1) w.WriteNumber("n", group.members.Count);
        WriteIcon(w, g);
        w.WriteEndObject();
    }

    // ---- commands ---------------------------------------------------------------------------------

    static void Run(JsonElement c)
    {
        string cmd = Str(c, "c");
        try
        {
            switch (cmd)
            {
                case "tab": OpenTab(Str(c, "id")); break;
                case "speed": SetSpeed(Int(c, "v")); break;
                case "pause": Call(Get(pTickManager, null), "TogglePaused"); break;
                case "speedStep": SpeedStep(Int(c, "d")); break;
                case "nextColonist": NextColonist(Int(c, "d")); break;
                case "gizmo": ClickGizmo(Int(c, "i"), Int(c, "v")); break;
                case "deselect": Call(Get(pSelector, null), "ClearSelection"); break;
                case "menuPick": PickMenuOption(Int(c, "id"), Int(c, "i")); break;
                case "menuClose": CloseMenu(Int(c, "id")); break;
                case "arch": archOpen = Bool(c, "open"); string cat = Str(c, "cat"); if (cat != null) archCat = cat; break;
                case "archPick": PickDesignator(Int(c, "i"), Int(c, "v")); break;
                case "archCancel": Call(Get(pDesignatorManager, null), "Deselect"); break;
                case "archRotate": RotatePlacing(Int(c, "d")); break;
                case "drawStyle": DrawStyleStep(Int(c, "d")); break;
                case "stuff": PickStuff(Int(c, "i")); break;
                case "panel": panelOpen = Str(c, "id"); break;
                case "cell": PanelCell(c); break;
                case "store": StoreCommand(c); break;
                case "bill": BillCommand(c); break;
                case "letter": LetterCommand(Int(c, "i"), false); break;
                case "letterDismiss": LetterCommand(Int(c, "i"), true); break;
                case "alert": AlertCommand(Int(c, "i")); break;
                case "msg": MessageCommand(Int(c, "i")); break;
                case "gameMenu": GameMenuCommand(Str(c, "a")); break;
                case "dialogPick": DialogPick(Int(c, "id"), Int(c, "i")); break;
                case "dialogTop": DialogToTop(Int(c, "id")); break;
                case "icon": QueueIcon(Int(c, "id")); break;
            }
        }
        catch (Exception e) { Log(5, "command " + cmd + " failed: " + (e.InnerException ?? e)); }
    }

    static void OpenTab(string id)
    {
        foreach (object def in mainButtonDefs)
        {
            if (def == null || DefName(def) != id) continue;
            object worker = def.GetType().GetProperty("Worker", All)?.GetValue(def);
            MethodInfo activate = worker?.GetType().GetMethod("InterfaceTryActivate", All, null, Type.EmptyTypes, null);
            if (activate != null) { activate.Invoke(worker, null); return; }
            object root = Get(pMainTabsRoot, null);
            MethodInfo toggle = root?.GetType().GetMethod("ToggleTab", All);
            if (toggle != null)
            {
                ParameterInfo[] ps = toggle.GetParameters();
                toggle.Invoke(root, ps.Length == 2 ? new object[] { def, true } : new object[] { def });
            }
            return;
        }
    }

    // A controller's trigger: one step slower (down to paused) or faster (paused -> normal, up to 3).
    static void SpeedStep(int d)
    {
        object tm = Get(pTickManager, null);
        PropertyInfo p = tm?.GetType().GetProperty("CurTimeSpeed", All);
        if (p == null || !p.CanWrite) return;
        int cur = Convert.ToInt32(p.GetValue(tm));
        bool paused = tm.GetType().GetProperty("Paused", All)?.GetValue(tm) is bool b && b;
        if (paused && cur > 0) cur = 0;
        int next = Math.Max(0, Math.Min(3, cur + (d > 0 ? 1 : -1)));
        p.SetValue(tm, Enum.ToObject(p.PropertyType, next));
    }

    // The next (d > 0) or previous free colonist after the selected one: selected, the camera on them.
    static void NextColonist(int d)
    {
        object map = Get(pCurrentMap, null);
        object selector = Get(pSelector, null);
        if (map == null || selector == null) return;
        List<object> colonists = new List<object>();
        object bar = Get(tFind?.GetProperty("ColonistBar", All), null);
        try { foreach (object pawn in List(InvokeOpt(bar, bar?.GetType() ?? typeof(object), "GetColonistsInOrder"))) if (ReferenceEquals(Mem(pawn, "Map"), map)) colonists.Add(pawn); } catch { }
        if (colonists.Count == 0) colonists = List(Mem(Mem(map, "mapPawns"), "FreeColonistsSpawned", "FreeColonists"));
        if (colonists.Count == 0) return;
        object single = Mem(selector, "SingleSelectedThing");
        int at = single != null ? colonists.FindIndex(x => ReferenceEquals(x, single)) : -1;
        int step = d < 0 ? -1 : 1;
        object pick = colonists[((at < 0 ? (step > 0 ? -1 : 0) : at) + step + colonists.Count) % colonists.Count];
        Call(selector, "ClearSelection");
        InvokeOpt(selector, selector.GetType(), "Select", pick);
        JumpTo(pick);
    }

    // CameraJumper.TryJump(GlobalTargetInfo): a thing goes in through GlobalTargetInfo(Thing).
    static void JumpTo(object thing)
    {
        Type jumper = (game.GetType("Verse.CameraJumper") ?? game.GetType("RimWorld.CameraJumper"));
        Type gti = game.GetType("RimWorld.Planet.GlobalTargetInfo");
        if (jumper == null || gti == null || thing == null) return;
        object target = null;
        foreach (ConstructorInfo ctor in gti.GetConstructors())
        {
            ParameterInfo[] ps = ctor.GetParameters();
            if (ps.Length == 1 && ps[0].ParameterType.IsInstanceOfType(thing)) { target = ctor.Invoke(new[] { thing }); break; }
        }
        if (target != null) InvokeOpt(null, jumper, "TryJump", target);
    }

    static void SetSpeed(int speed)
    {
        object tm = Get(pTickManager, null);
        PropertyInfo p = tm?.GetType().GetProperty("CurTimeSpeed", All);
        if (p == null || !p.CanWrite) return;
        p.SetValue(tm, Enum.ToObject(p.PropertyType, speed));
    }

    // Only a gizmo of the state the client saw (v): the groups are rebuilt every state.
    static void ClickGizmo(int index, int version)
    {
        if (version != sentVersion || index < 0 || index >= sentGroups.Count) { Log(4, "gizmo " + index + " is stale"); return; }
        ClickGroup(sentGroups[index]);
    }

    static void ClickGroup(GizmoGroup group)
    {
        object g = group.first;
        if (g.GetType().GetField("disabled", All)?.GetValue(g) is bool d && d) return;
        object ev = null;
        try { if (tEvent != null) ev = Activator.CreateInstance(tEvent); } catch { }
        MethodInfo process = g.GetType().GetMethod("ProcessInput", All, null, tEvent != null ? new[] { tEvent } : Type.EmptyTypes, null)
                             ?? FindByName(g.GetType(), "ProcessInput");
        if (process == null) { Log(5, "no ProcessInput on " + g.GetType().Name); return; }
        process.Invoke(g, process.GetParameters().Length == 1 ? new[] { ev } : null);
        // As GizmoGridDrawer: the group's other members that inherit the interaction get it too.
        MethodInfo inherit = tGizmo?.GetMethod("InheritInteractionsFrom", All);
        if (inherit == null) return;
        foreach (object other in group.members)
        {
            if (ReferenceEquals(other, g)) continue;
            try
            {
                if ((bool)inherit.Invoke(other, new[] { g }))
                {
                    MethodInfo p2 = FindByName(other.GetType(), "ProcessInput");
                    p2?.Invoke(other, p2.GetParameters().Length == 1 ? new[] { ev } : null);
                }
            }
            catch { }
        }
    }

    // ---- architect (stage 3) -----------------------------------------------------------------------
    // The build menu's categories and their designators, sent only while the app shows it. Choosing a
    // designator works as a click on it in the game's menu; placing it stays on the top screen.

    static volatile bool archOpen;
    static string archCat;
    static PropertyInfo pDesignatorManager;
    static IList categoryDefs;
    static bool archBound;
    static List<GizmoGroup> archItems = new List<GizmoGroup>();
    static List<GizmoGroup> sentArchItems = new List<GizmoGroup>();

    static void BindArchitect()
    {
        if (archBound) return;
        archBound = true;
        pDesignatorManager = tFind?.GetProperty("DesignatorManager", All);
        Type tCat = FindType("DesignationCategoryDef");
        if (tCat != null)
            categoryDefs = game.GetType("Verse.DefDatabase`1")?.MakeGenericType(tCat).GetProperty("AllDefsListForReading", All)?.GetValue(null) as IList;
        Log(4, "architect: categories=" + (categoryDefs?.Count ?? -1) + " designatorManager=" + (pDesignatorManager != null));
    }

    static bool BoolProp(object o, string name, bool fallback)
    {
        try
        {
            object v = o.GetType().GetProperty(name, All)?.GetValue(o);
            return v is bool b ? b : fallback;
        }
        catch { return fallback; }
    }

    static IEnumerable DesignatorsOf(object cat)
    {
        foreach (string name in new[] { "ResolvedAllowedDesignators", "AllResolvedAndIdeoDesignators", "AllResolvedDesignators" })
        {
            try { if (cat.GetType().GetProperty(name, All)?.GetValue(cat) is IEnumerable e) return e; } catch { }
        }
        try { return cat.GetType().GetField("resolvedDesignators", All)?.GetValue(cat) as IEnumerable; } catch { return null; }
    }

    static void WriteArchitect(Utf8JsonWriter w, bool inGame)
    {
        archItems = new List<GizmoGroup>();
        if (!inGame) return;
        BindArchitect();
        WritePlacing(w);
        if (!archOpen || categoryDefs == null) return;
        var cats = new List<object>();
        foreach (object c in categoryDefs) if (c != null && BoolProp(c, "Visible", true)) cats.Add(c);
        FieldInfo fOrder = cats.Count > 0 ? cats[0].GetType().GetField("order", All) : null;
        if (fOrder != null) cats.Sort((a, b) => Convert.ToInt32(fOrder.GetValue(a)).CompareTo(Convert.ToInt32(fOrder.GetValue(b))));
        // The most used first; the rest (DLC, mods) after them in the game's order.
        cats = cats.Select((c, i) => (c, i)).OrderBy(t =>
        {
            int k = Array.IndexOf(ArchFirst, DefName(t.c));
            return k >= 0 ? k : ArchFirst.Length + t.i;
        }).Select(t => t.c).ToList();
        object current = null;
        foreach (object c in cats) if (DefName(c) == archCat) current = c;
        if (current == null && cats.Count > 0) { current = cats[0]; archCat = DefName(current); }
        w.WriteStartObject("arch");
        w.WriteString("cat", archCat ?? "");
        w.WriteStartArray("cats");
        foreach (object c in cats)
        {
            w.WriteStartObject();
            w.WriteString("id", DefName(c));
            w.WriteString("label", Label(c));
            w.WriteEndObject();
        }
        w.WriteEndArray();
        w.WriteStartArray("items");
        IEnumerable designators = current != null ? DesignatorsOf(current) : null;
        if (designators != null)
        {
            foreach (object d in designators)
            {
                if (d == null || !BoolProp(d, "Visible", true)) continue;
                var group = new GizmoGroup { first = d };
                group.members.Add(d);
                try { WriteGizmo(w, archItems.Count, group); archItems.Add(group); }
                catch (Exception e) { LogOnce("archItem", "architect item: " + e.Message); }
            }
        }
        w.WriteEndArray();
        w.WriteEndObject();
    }

    static object SelectedDesignator()
    {
        object dm = Get(pDesignatorManager, null);
        try { return dm?.GetType().GetProperty("SelectedDesignator", All)?.GetValue(dm); } catch { return null; }
    }

    static void WritePlacing(Utf8JsonWriter w)
    {
        object des = SelectedDesignator();
        if (des == null) return;
        w.WriteStartObject("placing");
        w.WriteString("label", Label(des));
        if (PlacingRotField(des) != null) w.WriteBoolean("rot", true);
        // Dragged (walls, floors, zones): 1.7 gives the designator a draw style (lines, rectangles ...);
        // older versions had DraggableDimensions.
        try
        {
            if (Mem(des, "DrawStyleCategory") != null) w.WriteNumber("drag", 2);
            else if (Mem(des, "DraggableDimensions") is int drag && drag > 0) w.WriteNumber("drag", drag);
        }
        catch { }
        // The draw style (rectangle, line, ...) chosen for a dragged designator, when there is a choice.
        try
        {
            IList styles = Mem(Mem(des, "DrawStyleCategory"), "styles") as IList;
            object style = Mem(Get(pDesignatorManager, null), "SelectedStyle");
            if (styles != null && styles.Count > 1 && style != null)
            {
                w.WriteStartObject("style");
                w.WriteString("l", Label(style));
                w.WriteNumber("i", styles.IndexOf(style));
                w.WriteNumber("n", styles.Count);
                int sic = IconId(Mem(style, "uiIcon"));
                if (sic >= 0) w.WriteNumber("ic", sic);
                w.WriteEndObject();
            }
        }
        catch (Exception e) { LogOnce("drawStyle", "draw style: " + e.Message); }
        try { WriteStuff(w, des); } catch (Exception e) { LogOnce("stuff", "materials: " + e.Message); }
        WriteIcon(w, des);
        w.WriteEndObject();
    }

    // LT / RT, or the second screen's arrows: the next or previous draw style, as the game's popup.
    static void DrawStyleStep(int d)
    {
        object dm = Get(pDesignatorManager, null);
        if (dm != null) Call(dm, d < 0 ? "PreviousDrawStyle" : "AdvanceDrawStyle");
    }

    static FieldInfo PlacingRotField(object des)
    {
        for (Type t = des.GetType(); t != null; t = t.BaseType)
        {
            FieldInfo f = t.GetField("placingRot", BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.DeclaredOnly);
            if (f != null) return f;
        }
        return null;
    }

    static void PickDesignator(int index, int version)
    {
        if (version != sentVersion || index < 0 || index >= sentArchItems.Count) { Log(4, "architect item " + index + " is stale"); return; }
        ClickGroup(sentArchItems[index]);
        TakeStuffMenu();
    }

    // A building made of materials (a wall ...): the game opens a menu of them, and until it is
    // closed a click on the map only closes it. The menu closes at once (the designator keeps its
    // material, as when it is closed in the game); its materials go to the second screen's placing bar.
    static object stuffDes;
    static List<object[]> stuffOpts;   // { label, action, stuff def }

    static void TakeStuffMenu()
    {
        stuffDes = null;
        stuffOpts = null;
        object des = SelectedDesignator();
        Type tBuild = game.GetType("RimWorld.Designator_Build");
        if (des == null || tBuild == null || !tBuild.IsInstanceOfType(des)) return;
        object menu = TopFloatMenu();
        IList options = menu != null ? tFloatMenu.GetField("options", All)?.GetValue(menu) as IList : null;
        if (options == null || options.Count == 0) return;
        var opts = new List<object[]>();
        foreach (object o in options)
        {
            object def = o.GetType().GetField("shownItem", All)?.GetValue(o);
            object action = o.GetType().GetField("action", All)?.GetValue(o);
            if (def == null || action == null) return;   // not the materials menu
            opts.Add(new[] { Label(def), action, def });
        }
        stuffDes = des;
        stuffOpts = opts;
        RemoveWindow(menu);
    }

    static void WriteStuff(Utf8JsonWriter w, object des)
    {
        if (stuffOpts == null || !ReferenceEquals(des, stuffDes)) return;
        object cur = Mem(des, "StuffDef");
        w.WriteStartArray("mats");
        for (int i = 0; i < stuffOpts.Count; i++)
        {
            w.WriteStartObject();
            w.WriteString("l", (string)stuffOpts[i][0]);
            int ic = IconId(Mem(stuffOpts[i][2], "uiIcon"));
            if (ic >= 0) w.WriteNumber("ic", ic);
            if (ReferenceEquals(stuffOpts[i][2], cur)) w.WriteBoolean("on", true);
            w.WriteEndObject();
        }
        w.WriteEndArray();
    }

    static void PickStuff(int i)
    {
        if (stuffOpts == null || i < 0 || i >= stuffOpts.Count) return;
        if (!ReferenceEquals(SelectedDesignator(), stuffDes)) return;
        (stuffOpts[i][1] as Delegate)?.DynamicInvoke();
    }

    // Q / E as in the game: the rotation a building is placed with (Rot4: 0..3, clockwise).
    static void RotatePlacing(int dir)
    {
        object des = SelectedDesignator();
        FieldInfo f = des != null ? PlacingRotField(des) : null;
        if (f == null) return;
        object rot = f.GetValue(des);
        object asInt = rot.GetType().GetProperty("AsInt", All)?.GetValue(rot);
        if (!(asInt is int cur)) return;
        int next = ((cur + (dir < 0 ? 3 : 1)) % 4);
        ConstructorInfo ctor = rot.GetType().GetConstructor(new[] { typeof(int) });
        if (ctor == null) return;
        f.SetValue(des, ctor.Invoke(new object[] { next }));
    }

    // ---- icons --------------------------------------------------------------------------------------
    // A command's texture gets a number in the state ("ic"); the app asks for the pixels of numbers it
    // has not seen ({"c":"icon","id"}) and gets {"t":"icon","id","w","h","rgba"} (top row first),
    // read on the game thread from a mip level of at most 128 px.

    static readonly Dictionary<object, int> iconIds = new Dictionary<object, int>(ReferenceEqualityComparer.Instance);
    static readonly List<object> iconTextures = new List<object>();
    static readonly Queue<int> iconQueue = new Queue<int>();

    static void ResetIcons()
    {
        lock (gate) { iconIds.Clear(); iconTextures.Clear(); iconQueue.Clear(); }
    }

    static int IconId(object tex)
    {
        if (tex == null) return -1;
        lock (gate)
        {
            if (iconIds.TryGetValue(tex, out int id)) return id;
            id = iconTextures.Count;
            iconTextures.Add(tex);
            iconIds[tex] = id;
            return id;
        }
    }

    static object IconOf(object o)
    {
        for (Type t = o.GetType(); t != null; t = t.BaseType)
        {
            FieldInfo f = t.GetField("icon", BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.DeclaredOnly);
            if (f != null) { try { object v = f.GetValue(o); if (v != null) return v; } catch { } break; }
        }
        try { object v = o.GetType().GetProperty("Icon", All)?.GetValue(o); if (v != null) return v; } catch { }
        return Mem(Mem(Mem(o, "ownerThing"), "def"), "uiIcon");
    }

    static void WriteIcon(Utf8JsonWriter w, object o)
    {
        int id = -1;
        try { id = IconId(IconOf(o)); } catch { }
        if (id < 0) return;
        w.WriteNumber("ic", id);
        object color = null;
        try { color = o.GetType().GetProperty("IconDrawColor", All)?.GetValue(o); } catch { }
        if (color == null) try { color = o.GetType().GetField("defaultIconColor", All)?.GetValue(o); } catch { }
        int argb = ColorToArgb(color);
        if (argb != -1 && argb != 0) w.WriteNumber("tint", argb);
    }

    static int ColorToArgb(object c)
    {
        if (c == null) return -1;
        Type t = c.GetType();
        float F(string n) { object v = t.GetField(n)?.GetValue(c); return v is float f ? f : 1f; }
        int B(float v) => Math.Clamp((int)Math.Round(v * 255f), 0, 255);
        return (B(F("a")) << 24) | (B(F("r")) << 16) | (B(F("g")) << 8) | B(F("b"));
    }

    static void QueueIcon(int id)
    {
        lock (gate) if (id >= 0 && id < iconTextures.Count && iconQueue.Count < 256) iconQueue.Enqueue(id);
    }

    static void SendIcons()
    {
        for (int n = 0; n < 6; n++)
        {
            int id;
            object tex;
            lock (gate)
            {
                if (iconQueue.Count == 0) return;
                id = iconQueue.Dequeue();
                tex = id < iconTextures.Count ? iconTextures[id] : null;
            }
            int w = 0, h = 0;
            string rgba = "";
            try
            {
                if (tex != null && ReadIcon(tex, out w, out h, out byte[] px)) rgba = Convert.ToBase64String(px);
                else { w = 0; h = 0; }
            }
            catch (Exception e) { LogOnce("icon", "icon read failed: " + (e.InnerException ?? e).Message); w = h = 0; }
            Send("{\"t\":\"icon\",\"id\":" + id + ",\"w\":" + w + ",\"h\":" + h + ",\"rgba\":\"" + rgba + "\"}");
        }
    }

    static bool ReadIcon(object tex, out int w, out int h, out byte[] px)
    {
        w = h = 0; px = null;
        Type t = tex.GetType();
        int width = Convert.ToInt32(t.GetProperty("width", All)?.GetValue(tex) ?? 0);
        int height = Convert.ToInt32(t.GetProperty("height", All)?.GetValue(tex) ?? 0);
        MethodInfo get = t.GetMethod("GetPixels32", All, null, new[] { typeof(int) }, null);
        if (width <= 0 || height <= 0 || get == null) return false;
        int mip = 0;
        while (Math.Max(width >> mip, height >> mip) > 128) mip++;
        if (!(get.Invoke(tex, new object[] { mip }) is Array colors) || colors.Length == 0) return false;
        w = Math.Max(1, width >> mip);
        h = Math.Max(1, height >> mip);
        if (colors.Length != w * h) { w = h = (int)Math.Sqrt(colors.Length); if (w * h != colors.Length) return false; }
        byte[] raw = new byte[colors.Length * 4];
        GCHandle pin = GCHandle.Alloc(colors, GCHandleType.Pinned);
        try { Marshal.Copy(pin.AddrOfPinnedObject(), raw, 0, raw.Length); }
        finally { pin.Free(); }
        // Unity order is the bottom row first: flip to top first.
        px = new byte[raw.Length];
        int row = w * 4;
        for (int y = 0; y < h; y++) Buffer.BlockCopy(raw, (h - 1 - y) * row, px, y * row, row);
        return true;
    }

    // ---- float menus (stage 2) ---------------------------------------------------------------------
    // The game's pop-up option lists (orders at a spot, a gizmo's choices): listed on the second
    // screen, moved off the top screen while it is free of UI, chosen as the game would choose them.

    static Type tFloatMenu, tWindow;
    static PropertyInfo pWindowStack;
    static bool menuBound, menuBroken;
    static object currentMenu;                 // the top float menu, as the last state saw it
    static int currentMenuId;
    static List<object> currentMenuOptions = new List<object>();
    static object movedMenu;                   // the menu moved off screen, and where it was
    static float movedMenuX;

    static bool BindMenus()
    {
        if (menuBound) return !menuBroken;
        menuBound = true;
        tFloatMenu = game.GetType("Verse.FloatMenu", false);
        tWindow = game.GetType("Verse.Window", false);
        pWindowStack = tFind?.GetProperty("WindowStack", All);
        menuBroken = tFloatMenu == null || tWindow == null || pWindowStack == null;
        Log(4, menuBroken ? "float menus not found: they stay on the top screen" : "float menus bound");
        return !menuBroken;
    }

    static object TopFloatMenu()
    {
        if (!BindMenus()) return null;
        object stack = Get(pWindowStack, null);
        IEnumerable windows = null;
        try { windows = stack?.GetType().GetProperty("Windows", All)?.GetValue(stack) as IEnumerable; } catch { }
        object top = null;
        if (windows != null) foreach (object win in windows) if (win != null && tFloatMenu.IsInstanceOfType(win)) top = win;
        return top;
    }

    // The log names every window that opens (what the top screen shows that the second does not).
    static readonly HashSet<object> seenWindows = new HashSet<object>(ReferenceEqualityComparer.Instance);
    static void WatchWindows()
    {
        try
        {
            List<object> wins = List(Mem(Get(pWindowStack, null), "Windows"));
            var now = new HashSet<object>(wins, ReferenceEqualityComparer.Instance);
            foreach (object win in wins) if (!seenWindows.Contains(win)) Log(4, "window opened: " + win.GetType().FullName);
            seenWindows.Clear();
            seenWindows.UnionWith(now);
        }
        catch { }
    }

    static readonly string[] ArchFirst =
        { "Orders", "Zone", "Structure", "Floors", "Furniture", "Production", "Power", "Temperature", "Security", "Joy", "Misc", "Ship" };

    static void WriteMenu(Utf8JsonWriter w)
    {
        object menu = TopFloatMenu();
        if (!ReferenceEquals(menu, currentMenu))
        {
            currentMenu = menu;
            if (menu != null)
            {
                currentMenuId++;
                int n = (tFloatMenu.GetField("options", All)?.GetValue(menu) as IList)?.Count ?? -1;
                Log(4, "float menu " + menu.GetType().Name + " with " + n + " option(s)");
            }
        }
        WatchWindows();
        currentMenuOptions = new List<object>();
        if (menu == null) return;
        IList options = null;
        try { options = tFloatMenu.GetField("options", All)?.GetValue(menu) as IList; } catch { }
        if (options == null) return;
        w.WriteStartObject("menu");
        w.WriteNumber("id", currentMenuId);
        string title = null;
        try { title = tFloatMenu.GetField("title", All)?.GetValue(menu) as string; } catch { }
        if (!string.IsNullOrEmpty(title)) w.WriteString("title", StripTags(title));
        w.WriteStartArray("opts");
        foreach (object o in options)
        {
            if (o == null) continue;
            string label = null;
            bool disabled = false;
            try { label = o.GetType().GetProperty("Label", All)?.GetValue(o) as string; } catch { }
            try { disabled = o.GetType().GetProperty("Disabled", All)?.GetValue(o) is bool d && d; } catch { }
            w.WriteStartObject();
            w.WriteNumber("i", currentMenuOptions.Count);
            w.WriteString("l", StripTags(label ?? o.ToString()));
            if (disabled) w.WriteBoolean("d", true);
            w.WriteEndObject();
            currentMenuOptions.Add(o);
        }
        w.WriteEndArray();
        w.WriteEndObject();
    }

    // As FloatMenu.DoWindowContents: the option is chosen, then the menu closes.
    static void PickMenuOption(int id, int index)
    {
        object menu = currentMenu;
        if (menu == null || id != currentMenuId || index < 0 || index >= currentMenuOptions.Count) { Log(4, "menu option " + index + " is stale"); return; }
        object option = currentMenuOptions[index];
        bool colonistOrders = false;
        try { colonistOrders = tFloatMenu.GetField("givesColonistOrders", All)?.GetValue(menu) is bool b && b; } catch { }
        MethodInfo chosen = option.GetType().GetMethod("Chosen", All, null, new[] { typeof(bool), tFloatMenu }, null);
        bool close = true;
        if (chosen != null)
        {
            object r = chosen.Invoke(option, new[] { (object)colonistOrders, menu });
            if (r is bool ok) close = ok;
        }
        else if (option.GetType().GetField("action", All)?.GetValue(option) is Delegate action)
        {
            if (option.GetType().GetProperty("Disabled", All)?.GetValue(option) is bool d && d) return;
            action.DynamicInvoke();
        }
        else { Log(5, "no way to choose a " + option.GetType().Name); return; }
        if (close) RemoveWindow(menu);
    }

    static void CloseMenu(int id)
    {
        if (currentMenu != null && id == currentMenuId) RemoveWindow(currentMenu);
    }

    static void RemoveWindow(object window)
    {
        object stack = Get(pWindowStack, null);
        if (stack == null) return;
        foreach (MethodInfo m in stack.GetType().GetMethods(All))
        {
            if (m.Name != "TryRemove") continue;
            ParameterInfo[] ps = m.GetParameters();
            if (ps.Length == 0 || !ps[0].ParameterType.IsAssignableFrom(window.GetType())) continue;
            object[] args = new object[ps.Length];
            args[0] = window;
            for (int i = 1; i < ps.Length; i++) args[i] = ps[i].ParameterType == typeof(bool) ? (object)true : null;
            m.Invoke(stack, args);
            return;
        }
    }

    // While the top screen is free of UI the menu waits off screen (it must not vanish when the mouse
    // is far away, so that is turned off); back where it was when the player switches to the touchpad.
    static void PlaceMenu(bool hide)
    {
        if (menuBroken) return;
        object menu = TopFloatMenu();
        try
        {
            FieldInfo rect = tWindow.GetField("windowRect", All);
            if (rect == null) return;
            if (movedMenu != null && (!hide || !ReferenceEquals(movedMenu, menu)))
            {
                if (!hide) SetRectX(rect, movedMenu, movedMenuX);
                movedMenu = null;
            }
            if (hide && menu != null && movedMenu == null)
            {
                tFloatMenu.GetField("vanishIfMouseDistant", All)?.SetValue(menu, false);
                object r = rect.GetValue(menu);
                movedMenuX = (float)r.GetType().GetProperty("x").GetValue(r);
                SetRectX(rect, menu, -100000f);
                movedMenu = menu;
            }
        }
        catch (Exception e) { LogOnce("placemenu", "moving the float menu failed: " + e.Message); }
    }

    static void SetRectX(FieldInfo rect, object window, float x)
    {
        object r = rect.GetValue(window);
        r.GetType().GetProperty("x").SetValue(r, x);
        rect.SetValue(window, r);
    }

    // ---- hiding the game's own bottom UI -----------------------------------------------------------

    static bool hideApplied;
    static bool inspectHidingBroken;

    static void ApplyHideTop()
    {
        bool want = hideTopWanted && Get(pCurrentMap, null) != null;
        ApplyOverlayHiding(want);
        ApplyZoom(clientStream != null);
        bool barWant = want && hideBar;
        if (fButtonVisible != null && barWant != hideApplied)
        {
            foreach (object def in mainButtonDefs)
            {
                if (def == null) continue;
                try
                {
                    if (barWant)
                    {
                        originalVisible[def] = (bool)fButtonVisible.GetValue(def);
                        fButtonVisible.SetValue(def, false);
                    }
                    else if (originalVisible.TryGetValue(def, out bool v)) fButtonVisible.SetValue(def, v);
                }
                catch { }
            }
            if (!barWant) originalVisible.Clear();
            hideApplied = barWant;
            Log(4, barWant ? "game bottom bar hidden" : "game bottom bar restored");
        }
        if (barWant && !inspectHidingBroken && inspectDef != null) CloseInspectPane();
        PlaceMenu(hideTopWanted);
        PlaceDialog(hideTopWanted);
    }

    static void CloseInspectPane()
    {
        object root = Get(pMainTabsRoot, null);
        object open = root?.GetType().GetProperty("OpenTab", All)?.GetValue(root);
        if (!ReferenceEquals(open, inspectDef)) return;
        IList before = SelectedObjects();
        var keep = before != null ? new List<object>(AsObjects(before)) : new List<object>();
        MethodInfo escape = root.GetType().GetMethod("EscapeCurrentTab", All);
        if (escape == null) { inspectHidingBroken = true; Log(5, "no EscapeCurrentTab: inspect pane stays"); return; }
        escape.Invoke(root, escape.GetParameters().Length == 1 ? new object[] { false } : null);
        IList after = SelectedObjects();
        if (keep.Count > 0 && (after == null || after.Count == 0))
        {
            // Closing the pane dropped the selection on this build: put it back, leave the pane alone.
            inspectHidingBroken = true;
            object sel = Get(pSelector, null);
            MethodInfo select = sel?.GetType().GetMethod("Select", All);
            if (select != null)
            {
                foreach (object o in keep)
                {
                    try
                    {
                        ParameterInfo[] ps = select.GetParameters();
                        object[] args = new object[ps.Length];
                        args[0] = o;
                        for (int i = 1; i < ps.Length; i++) args[i] = ps[i].ParameterType == typeof(bool) ? (object)false : null;
                        select.Invoke(sel, args);
                    }
                    catch { }
                }
            }
            Log(5, "closing the inspect pane clears the selection here: inspect pane stays visible");
        }
    }

    // ---- helpers ----------------------------------------------------------------------------------

    static IEnumerable<object> AsObjects(IList list) { foreach (object o in list) yield return o; }

    static object Get(PropertyInfo p, object target)
    {
        try { return p?.GetValue(target); } catch { return null; }
    }

    static void Call(object target, string method)
    {
        MethodInfo m = target?.GetType().GetMethod(method, All, null, Type.EmptyTypes, null);
        m?.Invoke(target, null);
    }

    static MethodInfo FindByName(Type t, string name)
    {
        foreach (MethodInfo m in t.GetMethods(All))
            if (m.Name == name && m.GetParameters().Length <= 1) return m;
        return null;
    }

    static string DefName(object def)
    {
        try { return def.GetType().GetField("defName", All)?.GetValue(def) as string ?? def.ToString(); }
        catch { return def.ToString(); }
    }

    static string Label(object o)
    {
        if (o == null) return "";
        string s = null;
        try { s = o.GetType().GetProperty("LabelCap", All)?.GetValue(o)?.ToString(); } catch { }
        if (string.IsNullOrEmpty(s)) try { s = o.GetType().GetProperty("Label", All)?.GetValue(o)?.ToString(); } catch { }
        if (string.IsNullOrEmpty(s)) try { s = o.GetType().GetField("label", All)?.GetValue(o)?.ToString(); } catch { }
        if (string.IsNullOrEmpty(s)) s = o.ToString();
        return StripTags(s);
    }

    static readonly Regex tags = new Regex("<[^>]*>", RegexOptions.Compiled);
    static string StripTags(string s) => s == null ? null : tags.Replace(s, "");
    static string FirstLine(string s) { int n = s.IndexOf('\n'); return n < 0 ? s : s.Substring(0, n); }

    static string Str(JsonElement e, string name) =>
        e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out JsonElement v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;
    static int Int(JsonElement e, string name) =>
        e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out JsonElement v) && v.ValueKind == JsonValueKind.Number ? v.GetInt32() : -1;
    static bool Bool(JsonElement e, string name) =>
        e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out JsonElement v) && v.ValueKind == JsonValueKind.True;

    static readonly HashSet<string> logged = new HashSet<string>();
    static void LogOnce(string key, string text) { lock (logged) { if (!logged.Add(key)) return; } Log(5, text); }

    [DllImport("log", EntryPoint = "__android_log_write")]
    static extern int AndroidLog(int priority, string tag, string text);

    internal static void Log(int priority, string text)
    {
        try { AndroidLog(priority, Tag, text); } catch { }
    }
}
