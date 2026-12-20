// RimDroidDualBridge: what the game shows around the map — date, weather, temperature, the colony's
// resources, letters and alerts ("home", shown on the second screen while no window is open there) —
// and the game's dialogs (letters with choices, confirmations), mirrored like the float menus.
//
// Commands: {"c":"letter","i","v"} opens a letter, {"c":"letterDismiss","i","v"} removes it,
// {"c":"alert","i","v"} jumps to what an alert is about (as clicking it does), {"c":"dialogPick","id","i"}
// chooses a dialog option, {"c":"dialogTop","id"} gives the dialog back to the top screen.

using System;
using System.Collections;
using System.Collections.Generic;
using System.Reflection;
using System.Text.Json;

internal static partial class DualBridge
{
    static List<object> homeLetters = new List<object>(), sentLetters = new List<object>();
    static List<object> homeAlerts = new List<object>(), sentAlerts = new List<object>();
    static List<object> homeMessages = new List<object>(), sentMessages = new List<object>();

    // A method by name whose leading parameters take args; the rest get their default values.
    static object InvokeOpt(object target, Type type, string name, params object[] args)
    {
        foreach (MethodInfo m in type.GetMethods(All))
        {
            if (m.Name != name || m.IsStatic != (target == null)) continue;
            ParameterInfo[] ps = m.GetParameters();
            if (ps.Length < args.Length) continue;
            bool ok = true;
            for (int i = 0; i < ps.Length && ok; i++)
            {
                if (i < args.Length) ok = args[i] == null ? !ps[i].ParameterType.IsValueType : ps[i].ParameterType.IsInstanceOfType(args[i]);
                else ok = ps[i].HasDefaultValue;
            }
            if (!ok) continue;
            object[] full = new object[ps.Length];
            for (int i = 0; i < ps.Length; i++) full[i] = i < args.Length ? args[i] : ps[i].DefaultValue;
            return m.Invoke(target, full);
        }
        return null;
    }

    static Type GameType(string simpleName) => FindType(simpleName);
    static object FindProp(string name) => Get(tFind?.GetProperty(name, All), null);

    // ---- home ------------------------------------------------------------------------------------

    static byte[] homeCache;
    static long homeBuiltAt;

    // Built at most once a second (alerts compute their texts): in between the last one is sent again.
    static void WriteHome(Utf8JsonWriter w, object map)
    {
        if (map == null) { homeLetters = new List<object>(); homeAlerts = new List<object>(); homeCache = null; return; }
        long now = Environment.TickCount64;
        if (homeCache == null || now - homeBuiltAt >= 1000)
        {
            var ms = new System.IO.MemoryStream();
            using (var hw = new Utf8JsonWriter(ms)) BuildHome(hw, map);
            homeCache = ms.ToArray();
            homeBuiltAt = now;
        }
        w.WritePropertyName("home");
        w.WriteRawValue(homeCache);
    }

    static void BuildHome(Utf8JsonWriter w, object map)
    {
        homeLetters = new List<object>();
        homeAlerts = new List<object>();
        homeMessages = new List<object>();
        w.WriteStartObject();
        try { WriteGameMenuFlags(w); } catch (Exception e) { LogOnce("menuflags", "menu flags: " + (e.InnerException ?? e).Message); }
        try { WriteMessages(w); } catch (Exception e) { LogOnce("messages", "messages: " + (e.InnerException ?? e).Message); }
        try { WriteReadouts(w, map); } catch (Exception e) { LogOnce("readouts", "readouts: " + (e.InnerException ?? e).Message); }
        try { WriteLetters(w); } catch (Exception e) { LogOnce("letters", "letters: " + (e.InnerException ?? e).Message); }
        try { WriteAlerts(w); } catch (Exception e) { LogOnce("alerts", "alerts: " + (e.InnerException ?? e).Message); }
        try { WriteResources(w, map); } catch (Exception e) { LogOnce("resources", "resources: " + (e.InnerException ?? e).Message); }
        w.WriteEndObject();
    }

    static void WriteReadouts(Utf8JsonWriter w, object map)
    {
        object tm = Get(pTickManager, null);
        object ticks = Mem(tm, "TicksAbs");
        object ticksAbs = ticks != null ? (object)Convert.ToInt64(ticks) : null;   // int; GenDate takes long
        object tile = Mem(map, "Tile");
        object grid = FindProp("WorldGrid");
        object longLat = grid != null && tile != null ? InvokeOpt(grid, grid.GetType(), "LongLatOf", tile) : null;
        Type genDate = game.GetType("RimWorld.GenDate") ?? game.GetType("Verse.GenDate");
        if (genDate != null && ticksAbs != null && longLat != null)
        {
            string date = InvokeOpt(null, genDate, "DateFullStringWithHourAt", ticksAbs, longLat) as string
                          ?? InvokeOpt(null, genDate, "DateReadoutStringAt", ticksAbs, longLat) as string;
            if (date != null) w.WriteString("date", StripTags(date));
        }
        Type localDate = game.GetType("RimWorld.GenLocalDate") ?? game.GetType("Verse.GenLocalDate");
        object season = localDate != null ? InvokeOpt(null, localDate, "Season", map) : null;
        Type seasonUtil = game.GetType("RimWorld.SeasonUtility");
        if (season != null)
        {
            string s = seasonUtil != null ? (InvokeOpt(null, seasonUtil, "LabelCap", season) ?? InvokeOpt(null, seasonUtil, "Label", season))?.ToString() : null;
            w.WriteString("season", StripTags(s ?? Pretty(season.ToString())));
        }
        object temp = Mem(Mem(map, "mapTemperature"), "OutdoorTemp");
        if (temp is float t)
        {
            Type genText = game.GetType("Verse.GenText");
            string ts = genText != null ? InvokeOpt(null, genText, "ToStringTemperature", t, "F0") as string : null;
            w.WriteString("temp", ts ?? Math.Round(t) + "°C");
        }
        object weather = Mem(Mem(map, "weatherManager"), "curWeather");
        if (weather != null) w.WriteString("weather", Label(weather));
    }

    static void WriteLetters(Utf8JsonWriter w)
    {
        object stack = FindProp("LetterStack");
        List<object> letters = List(Mem(stack, "LettersListForReading", "letters"));
        w.WriteStartArray("letters");
        for (int i = letters.Count - 1; i >= 0; i--)   // newest first
        {
            object l = letters[i];
            w.WriteStartObject();
            w.WriteNumber("i", homeLetters.Count);
            w.WriteString("l", Label(l));
            int c = ColorToArgb(Mem(Mem(l, "def"), "color"));
            if (c != -1) w.WriteNumber("c", c);
            w.WriteEndObject();
            homeLetters.Add(l);
        }
        w.WriteEndArray();
    }

    static void WriteAlerts(Utf8JsonWriter w)
    {
        object readout = FindProp("Alerts");
        if (readout == null)
        {
            object root = FindProp("UIRoot");
            readout = Mem(root, "alerts");
        }
        List<object> alerts = List(Mem(readout, "activeAlerts", "ActiveAlerts"));
        w.WriteStartArray("alerts");
        foreach (object a in alerts)
        {
            string label = null, expl = null;
            try { label = InvokeOpt(a, a.GetType(), "GetLabel") as string; } catch { }
            try { expl = InvokeOpt(a, a.GetType(), "GetExplanation")?.ToString(); } catch { }
            if (string.IsNullOrEmpty(label)) continue;
            w.WriteStartObject();
            w.WriteNumber("i", homeAlerts.Count);
            w.WriteString("l", StripTags(label));
            object prio = Mem(a, "Priority", "defaultPriority");
            if (prio != null) w.WriteString("p", prio.ToString());
            if (!string.IsNullOrEmpty(expl)) w.WriteString("x", StripTags(expl.Length > 500 ? expl.Substring(0, 500) : expl));
            w.WriteEndObject();
            homeAlerts.Add(a);
        }
        w.WriteEndArray();
    }

    static void WriteResources(Utf8JsonWriter w, object map)
    {
        object amounts = Mem(Mem(map, "resourceCounter"), "AllCountedAmounts");
        w.WriteStartArray("res");
        if (amounts is IDictionary dict)
        {
            foreach (DictionaryEntry e in dict)
            {
                int n = Convert.ToInt32(e.Value);
                if (n <= 0) continue;
                w.WriteStartObject();
                w.WriteString("l", Label(e.Key));
                w.WriteNumber("n", n);
                int ic = -1;
                try { ic = IconId(Mem(e.Key, "uiIcon")); } catch { }
                if (ic >= 0) w.WriteNumber("ic", ic);
                w.WriteEndObject();
            }
        }
        w.WriteEndArray();
    }

    // The game's messages (top left, a few seconds each): the newest first.
    static void WriteMessages(Utf8JsonWriter w)
    {
        // The log's newest (DualOverlay.cs): what the game shows top left, about as long as it does.
        w.WriteNumber("msgN", msgTotal);
        w.WriteStartArray("msgs");
        for (int i = msgLog.Count - 1; i >= 0 && homeMessages.Count < 6; i--)
        {
            if ((DateTime.UtcNow - msgTimes[i]).TotalSeconds > 60) break;
            object m = msgLog[i];
            string text = Mem(m, "text") as string;
            if (string.IsNullOrEmpty(text)) continue;
            w.WriteStartObject();
            w.WriteNumber("i", homeMessages.Count);
            w.WriteString("l", StripTags(text));
            object look = Mem(m, "lookTargets");
            if (look != null && Mem(look, "IsValid") is bool v && v) w.WriteBoolean("go", true);
            w.WriteEndObject();
            homeMessages.Add(m);
        }
        w.WriteEndArray();
    }

    static void MessageCommand(int index)
    {
        if (index < 0 || index >= sentMessages.Count) return;
        object target = Mem(Mem(sentMessages[index], "lookTargets"), "PrimaryTarget");
        Type jumper = (game.GetType("Verse.CameraJumper") ?? game.GetType("RimWorld.CameraJumper"));
        if (target != null && jumper != null) InvokeOpt(null, jumper, "TryJumpAndSelect", target);
    }

    // ---- the game menu (Esc), as MainMenuDrawer offers it while playing ------------------------------

    static void WriteGameMenuFlags(Utf8JsonWriter w)
    {
        object info = FindProp("GameInfo");
        bool permadeath = Mem(info, "permadeathMode") is bool p && p;
        Type loader = game.GetType("Verse.GameDataSaveLoader");
        bool savingOff = loader?.GetProperty("SavingIsTemporarilyDisabled", All)?.GetValue(null) is bool off && off;
        w.WriteBoolean("canSave", !permadeath && !savingOff);
        w.WriteBoolean("permadeath", permadeath);
    }

    static void GameMenuCommand(string action)
    {
        BindMenus();
        object stack = Get(pWindowStack, null);
        void Open(string typeName)
        {
            Type t = game.GetType(typeName);
            object win = t != null ? Activator.CreateInstance(t) : null;
            if (win != null && stack != null) InvokeOpt(stack, stack.GetType(), "Add", win);
            else Log(5, "menu: " + typeName + " not found");
        }
        switch (action)
        {
            case "save": Open("RimWorld.Dialog_SaveFileList_Save"); break;
            case "load": Open("RimWorld.Dialog_SaveFileList_Load"); break;
            case "options": Open("RimWorld.Dialog_Options"); break;
            case "mainMenu":
                InvokeOpt(null, game.GetType("Verse.GenScene"), "GoToMainMenu");
                break;
        }
        Log(4, "menu: " + action);
    }

    static void LetterCommand(int index, bool dismiss)
    {
        if (index < 0 || index >= sentLetters.Count) return;
        object l = sentLetters[index];
        if (dismiss)
        {
            object stack = FindProp("LetterStack");
            InvokeOpt(stack, stack.GetType(), "RemoveLetter", l);
        }
        else InvokeOpt(l, l.GetType(), "OpenLetter");
    }

    // As a click on the alert: it cycles through what the alert is about and jumps there.
    static void AlertCommand(int index)
    {
        if (index < 0 || index >= sentAlerts.Count) return;
        object a = sentAlerts[index];
        if (FindByName(a.GetType(), "OnClick") is MethodInfo click && click.GetParameters().Length == 0) { click.Invoke(a, null); return; }
        object report = InvokeOpt(a, a.GetType(), "GetReport");
        object first = null;
        foreach (object t in List(Mem(report, "AllCulprits"))) { first = t; break; }
        Type jumper = (game.GetType("Verse.CameraJumper") ?? game.GetType("RimWorld.CameraJumper"));
        if (first != null && jumper != null) InvokeOpt(null, jumper, "TryJumpAndSelect", first);
    }

    // ---- dialogs ---------------------------------------------------------------------------------
    // Dialog_NodeTree (letters with choices, quests, trader talk) and Dialog_MessageBox (confirmations):
    // their text and options listed below; while the top screen is free the dialog waits off screen.

    static Type tNodeTree, tMessageBox;
    static object currentDialog, movedDialog;
    static float movedDialogX;
    static int currentDialogId;
    static readonly HashSet<object> dialogsOnTop = new HashSet<object>(ReferenceEqualityComparer.Instance);
    static List<Action> currentDialogOptions = new List<Action>();

    static object TopDialog()
    {
        if (!BindMenus()) return null;
        if (tNodeTree == null) tNodeTree = game.GetType("Verse.Dialog_NodeTree");
        if (tMessageBox == null) tMessageBox = game.GetType("Verse.Dialog_MessageBox");
        object stack = Get(pWindowStack, null);
        object top = null;
        foreach (object win in List(Mem(stack, "Windows")))
            if ((tNodeTree != null && tNodeTree.IsInstanceOfType(win)) || (tMessageBox != null && tMessageBox.IsInstanceOfType(win))) top = win;
        return top != null && dialogsOnTop.Contains(top) ? null : top;
    }

    static void WriteDialog(Utf8JsonWriter w)
    {
        object d = null;
        try { d = TopDialog(); } catch { }
        if (!ReferenceEquals(d, currentDialog)) { currentDialog = d; if (d != null) currentDialogId++; }
        currentDialogOptions = new List<Action>();
        if (d == null) return;
        string text = null;
        var labels = new List<KeyValuePair<string, string>>();   // label, disabled reason (null: enabled)
        try
        {
            if (tNodeTree != null && tNodeTree.IsInstanceOfType(d))
            {
                object node = Mem(d, "curNode");
                text = Mem(node, "text")?.ToString();
                foreach (object opt in List(Mem(node, "options")))
                {
                    object o = opt;
                    bool disabled = Mem(o, "disabled") is bool b && b;
                    labels.Add(new KeyValuePair<string, string>(Mem(o, "text")?.ToString() ?? "?", disabled ? (Mem(o, "disabledReason")?.ToString() ?? "") : null));
                    currentDialogOptions.Add(() =>
                    {
                        FieldInfo df = o.GetType().GetField("dialog", All);
                        if (df != null && df.GetValue(o) == null) df.SetValue(o, d);
                        MethodInfo act = o.GetType().GetMethod("Activate", All, null, Type.EmptyTypes, null);
                        act?.Invoke(o, null);
                    });
                }
            }
            else
            {
                text = Mem(d, "text")?.ToString();
                foreach (string k in new[] { "A", "B", "C" })
                {
                    string label = Mem(d, "button" + k + "Text")?.ToString();
                    if (string.IsNullOrEmpty(label)) continue;
                    Delegate act = Mem(d, "button" + k + "Action") as Delegate;
                    labels.Add(new KeyValuePair<string, string>(label, null));
                    currentDialogOptions.Add(() =>
                    {
                        act?.DynamicInvoke();
                        InvokeOpt(d, d.GetType(), "Close");
                    });
                }
            }
        }
        catch (Exception e) { LogOnce("dialog", "dialog: " + (e.InnerException ?? e).Message); }
        if (labels.Count == 0) { currentDialogOptions.Clear(); return; }
        w.WriteStartObject("dialog");
        w.WriteNumber("id", currentDialogId);
        string title = Mem(d, "title")?.ToString();
        if (!string.IsNullOrEmpty(title)) w.WriteString("title", StripTags(title));
        if (!string.IsNullOrEmpty(text)) w.WriteString("text", StripTags(text.Length > 3000 ? text.Substring(0, 3000) : text));
        w.WriteStartArray("opts");
        for (int i = 0; i < labels.Count; i++)
        {
            w.WriteStartObject();
            w.WriteNumber("i", i);
            w.WriteString("l", StripTags(labels[i].Key));
            if (labels[i].Value != null) { w.WriteBoolean("d", true); if (labels[i].Value.Length > 0) w.WriteString("r", StripTags(labels[i].Value)); }
            w.WriteEndObject();
        }
        w.WriteEndArray();
        w.WriteEndObject();
    }

    static void DialogPick(int id, int index)
    {
        if (currentDialog == null || id != currentDialogId || index < 0 || index >= currentDialogOptions.Count) { Log(4, "dialog option " + index + " is stale"); return; }
        currentDialogOptions[index]();
    }

    static void DialogToTop(int id)
    {
        if (currentDialog == null || id != currentDialogId) return;
        dialogsOnTop.Add(currentDialog);
        RestoreDialog();
    }

    static void RestoreDialog()
    {
        if (movedDialog == null) return;
        try { SetRectX(tWindow.GetField("windowRect", All), movedDialog, movedDialogX); } catch { }
        movedDialog = null;
    }

    static void PlaceDialog(bool hide)
    {
        if (menuBroken || tWindow == null) return;
        object d = currentDialog != null && currentDialogOptions.Count > 0 ? currentDialog : null;
        try
        {
            if (movedDialog != null && (!hide || !ReferenceEquals(movedDialog, d))) RestoreDialog();
            if (hide && d != null && movedDialog == null)
            {
                FieldInfo rect = tWindow.GetField("windowRect", All);
                object r = rect.GetValue(d);
                movedDialogX = (float)r.GetType().GetProperty("x").GetValue(r);
                SetRectX(rect, d, -100000f);
                movedDialog = d;
            }
        }
        catch (Exception e) { LogOnce("placedialog", "moving the dialog failed: " + e.Message); }
    }
}
