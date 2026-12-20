// RimDroidDualBridge: the game's table windows (Work, Schedule, Assign, Animals) and the selected
// colonist's details, as data for the second screen (stage 3).
//
// While the app shows one ({"c":"panel","id":...}) the state carries "panel": a table (columns, one row
// per pawn, cells of a few kinds) or, for "Info", sections of label / value lines. A change comes back as
// {"c":"cell","p":panel,"row":ThingID,"col":column key,"v":value} and is applied as the game's own
// widgets apply it. Every member is looked up by name: what this game build lacks is left out.

using System;
using System.Collections;
using System.Collections.Generic;
using System.Reflection;
using System.Text.Json;

internal static partial class DualBridge
{
    static volatile string panelOpen;                       // null: none
    static readonly Dictionary<string, object> panelRows = new Dictionary<string, object>();
    static readonly Dictionary<string, IList> panelLists = new Dictionary<string, IList>();
    static Type tPawn;

    // The game's tab (MainButtonDef.defName) -> the panel drawn for it.
    static string PanelFor(string tabDefName)
    {
        switch (tabDefName)
        {
            case "Work": return "work";
            case "Schedule": case "Restrict": return "schedule";
            case "Assign": return "assign";
            case "Animals": return "animals";
            case "Wildlife": return "wildlife";
            case "Research": return "research";
            case "Quests": return "quests";
            case "Factions": return "factions";
            case "History": return "history";
            case "DualMessages": return "msgs";
            case "DualWeather": return "weather";
            case "DualOverlays": return "overlays";
        }
        return null;
    }

    static void WritePanelTabs(Utf8JsonWriter w)
    {
        w.WriteStartArray("panels");
        foreach (object def in mainButtonDefs)
        {
            string id = def != null ? DefName(def) : null;
            if (id != null && PanelFor(id) != null) w.WriteStringValue(id);
        }
        w.WriteEndArray();
    }

    static void WritePanel(Utf8JsonWriter w, object map)
    {
        string open = panelOpen;
        if (open == null || map == null) return;
        if (tPawn == null) tPawn = game.GetType("Verse.Pawn");
        panelRows.Clear();
        panelLists.Clear();
        // Written apart, so that a panel failing on this game build leaves the rest of the state intact.
        var ms = new System.IO.MemoryStream();
        try
        {
            using (var pw = new Utf8JsonWriter(ms))
            {
                pw.WriteStartObject();
                pw.WriteString("id", open);
                if (open == "Info") WriteInfo(pw);
                else switch (PanelFor(open))
                {
                    case "work": WriteWork(pw, map); break;
                    case "schedule": WriteSchedule(pw, map); break;
                    case "assign": WriteAssign(pw, map); break;
                    case "animals": WriteAnimals(pw, map); break;
                    case "wildlife": WriteWildlife(pw, map); break;
                    case "research": WriteResearch(pw); break;
                    case "quests": WriteQuests(pw); break;
                    case "factions": WriteFactions(pw); break;
                    case "history": WriteHistory(pw); break;
                    case "msgs": WriteMessagesPanel(pw); break;
                    case "weather": WriteWeatherPanel(pw, map); break;
                    case "overlays": WriteOverlaysPanel(pw); break;
                }
                pw.WriteEndObject();
            }
        }
        catch (Exception e)
        {
            LogOnce("panel" + open, "panel " + open + ": " + (e.InnerException ?? e));
            ms = new System.IO.MemoryStream(System.Text.Encoding.UTF8.GetBytes("{\"id\":\"" + open + "\",\"error\":true}"));
        }
        w.WritePropertyName("panel");
        w.WriteRawValue(ms.ToArray());
    }

    // ---- generic reflection helpers ----------------------------------------------------------------

    static object Mem(object o, params string[] names)
    {
        if (o == null) return null;
        Type t = o.GetType();
        foreach (string n in names)
        {
            try
            {
                PropertyInfo p = t.GetProperty(n, All);
                if (p != null && p.GetIndexParameters().Length == 0) { object v = p.GetValue(o); if (v != null) return v; continue; }
                FieldInfo f = t.GetField(n, All);
                if (f != null) { object v = f.GetValue(o); if (v != null) return v; }
            }
            catch { }
        }
        return null;
    }

    static MemberInfo Settable(Type t, params string[] names)
    {
        foreach (string n in names)
        {
            PropertyInfo p = t.GetProperty(n, All);
            if (p != null && p.CanWrite) return p;
            FieldInfo f = t.GetField(n, All);
            if (f != null) return f;
        }
        return null;
    }

    static void SetMem(object o, MemberInfo m, object v)
    {
        if (m is PropertyInfo p) p.SetValue(o, v);
        else if (m is FieldInfo f) f.SetValue(o, v);
    }

    static object Invoke(object o, string name, params object[] args)
    {
        if (o == null) return null;
        foreach (MethodInfo m in o.GetType().GetMethods(All))
        {
            if (m.Name != name) continue;
            ParameterInfo[] ps = m.GetParameters();
            if (ps.Length != args.Length) continue;
            bool ok = true;
            for (int i = 0; i < ps.Length && ok; i++)
                ok = args[i] == null ? !ps[i].ParameterType.IsValueType : ps[i].ParameterType.IsInstanceOfType(args[i]) || ps[i].ParameterType == args[i].GetType();
            if (ok) return m.Invoke(o, args);
        }
        return null;
    }

    static List<object> List(object o)
    {
        var r = new List<object>();
        if (o is IEnumerable e) foreach (object x in e) if (x != null) r.Add(x);
        return r;
    }

    static IList DefList(string simpleName)
    {
        Type t = FindType(simpleName);
        return t == null ? null : game.GetType("Verse.DefDatabase`1")?.MakeGenericType(t).GetProperty("AllDefsListForReading", All)?.GetValue(null) as IList;
    }

    static string RowId(object pawn)
    {
        string id = Mem(pawn, "ThingID") as string ?? pawn.GetHashCode().ToString();
        panelRows[id] = pawn;
        return id;
    }

    static List<object> Colonists(object map)
    {
        object mp = Mem(map, "mapPawns");
        return List(Mem(mp, "FreeColonists"));
    }

    static List<object> ColonyAnimals(object map)
    {
        object mp = Mem(map, "mapPawns");
        List<object> r = List(Mem(mp, "SpawnedColonyAnimals"));
        if (r.Count > 0) return r;
        foreach (object p in List(Mem(mp, "AllPawnsSpawned")))
        {
            object race = Mem(p, "RaceProps");
            if (!(Mem(race, "Animal") is bool a) || !a) continue;
            object fac = Mem(p, "Faction");
            if (fac != null && Mem(fac, "IsPlayer") is bool pl && pl) r.Add(p);
        }
        return r;
    }

    // Columns: {k: key sent back, h: header}. Lists: named label lists the "choice" cells index into.
    static void WriteCols(Utf8JsonWriter w, List<KeyValuePair<string, string>> cols)
    {
        w.WriteStartArray("cols");
        foreach (var c in cols) { w.WriteStartObject(); w.WriteString("k", c.Key); w.WriteString("h", c.Value); w.WriteEndObject(); }
        w.WriteEndArray();
    }

    static void WriteList(Utf8JsonWriter w, string name, IList items, string noneLabel)
    {
        panelLists[name] = items;
        w.WriteStartArray(name);
        if (noneLabel != null) w.WriteStringValue(noneLabel);
        foreach (object o in items) w.WriteStringValue(o is string s ? s : Label(o));
        w.WriteEndArray();
    }

    static void ChoiceCell(Utf8JsonWriter w, string list, int index)
    {
        w.WriteStartObject(); w.WriteString("t", "choice"); w.WriteString("l", list); w.WriteNumber("v", index); w.WriteEndObject();
    }

    static void BoolCell(Utf8JsonWriter w, bool v)
    {
        w.WriteStartObject(); w.WriteString("t", "bool"); w.WriteBoolean("v", v); w.WriteEndObject();
    }

    static void RowHead(Utf8JsonWriter w, object pawn)
    {
        w.WriteStartObject();
        w.WriteString("id", RowId(pawn));
        w.WriteString("name", Label(pawn));
        w.WriteStartArray("cells");
    }

    static void RowEnd(Utf8JsonWriter w) { w.WriteEndArray(); w.WriteEndObject(); }

    // ---- Work --------------------------------------------------------------------------------------

    static List<object> WorkTypes()
    {
        var r = new List<object>();
        Type util = game.GetType("Verse.WorkTypeDefsUtility") ?? game.GetType("RimWorld.WorkTypeDefsUtility");
        object ordered = null;
        try { ordered = util?.GetProperty("WorkTypeDefsInPriorityOrder", All)?.GetValue(null); } catch { }
        List<object> all = ordered != null ? List(ordered) : List(DefList("WorkTypeDef"));
        if (ordered == null)
        {
            FieldInfo np = all.Count > 0 ? all[0].GetType().GetField("naturalPriority", All) : null;
            if (np != null) all.Sort((a, b) => Convert.ToInt32(np.GetValue(b)).CompareTo(Convert.ToInt32(np.GetValue(a))));
        }
        foreach (object d in all) if (!(Mem(d, "visible") is bool v) || v) r.Add(d);
        return r;
    }

    static bool UseWorkPriorities()
    {
        object ps = Get(tFind?.GetProperty("PlaySettings", All), null);
        return Mem(ps, "useWorkPriorities") is bool b && b;
    }

    static void WriteWork(Utf8JsonWriter w, object map)
    {
        List<object> types = WorkTypes();
        bool prio = UseWorkPriorities();
        w.WriteString("title", "Work");
        w.WriteBoolean("prio", prio);
        var cols = new List<KeyValuePair<string, string>>();
        foreach (object d in types) cols.Add(new KeyValuePair<string, string>("w:" + DefName(d), (Mem(d, "labelShort") as string) ?? Label(d)));
        WriteCols(w, cols);
        w.WriteStartArray("rows");
        foreach (object p in Colonists(map))
        {
            object ws = Mem(p, "workSettings");
            if (ws == null || (Mem(ws, "EverWork") is bool ever && !ever)) continue;
            object skills = Mem(p, "skills");
            RowHead(w, p);
            foreach (object d in types)
            {
                w.WriteStartObject();
                w.WriteString("t", "prio");
                bool disabled = Invoke(p, "WorkTypeIsDisabled", d) is bool dis && dis;
                if (disabled) w.WriteBoolean("d", true);
                else
                {
                    w.WriteNumber("v", Convert.ToInt32(Invoke(ws, "GetPriority", d) ?? 0));
                    object avg = Invoke(skills, "AverageOfRelevantSkillsFor", d);
                    if (avg != null) w.WriteNumber("s", (int)Math.Round(Convert.ToSingle(avg)));
                }
                w.WriteEndObject();
            }
            RowEnd(w);
        }
        w.WriteEndArray();
    }

    // ---- Schedule (timetable and allowed area) ------------------------------------------------------

    static List<object> Areas(object map)
    {
        var r = new List<object>();
        foreach (object a in List(Mem(Mem(map, "areaManager"), "AllAreas")))
            if (!(Invoke(a, "AssignableAsAllowed") is bool ok) || ok) r.Add(a);
        return r;
    }

    static int AreaIndex(object pawn, List<object> areas)
    {
        object area = Mem(Mem(pawn, "playerSettings"), "AreaRestrictionInPawnCurrentMap", "AreaRestriction");
        return area == null ? 0 : areas.IndexOf(area) + 1;
    }

    static void WriteSchedule(Utf8JsonWriter w, object map)
    {
        IList assignments = DefList("TimeAssignmentDef");
        List<object> areas = Areas(map);
        w.WriteString("title", "Schedule");
        w.WriteStartArray("palette");
        if (assignments != null) foreach (object a in assignments)
        {
            w.WriteStartObject();
            w.WriteString("l", Label(a));
            int c = ColorToArgb(Mem(a, "color"));
            w.WriteNumber("c", c == -1 ? unchecked((int)0xFF808080) : c);
            w.WriteEndObject();
        }
        w.WriteEndArray();
        WriteList(w, "areas", areas, "Unrestricted");
        WriteCols(w, new List<KeyValuePair<string, string>> {
            new KeyValuePair<string, string>("hours", "0 … 23"),
            new KeyValuePair<string, string>("area", "Allowed area") });
        w.WriteStartArray("rows");
        foreach (object p in Colonists(map))
        {
            object tt = Mem(p, "timetable");
            if (tt == null) continue;
            RowHead(w, p);
            w.WriteStartObject();
            w.WriteString("t", "hours");
            w.WriteStartArray("v");
            for (int h = 0; h < 24; h++)
            {
                object a = Invoke(tt, "GetAssignment", h);
                w.WriteNumberValue(assignments != null && a != null ? assignments.IndexOf(a) : -1);
            }
            w.WriteEndArray();
            w.WriteEndObject();
            ChoiceCell(w, "areas", AreaIndex(p, areas));
            RowEnd(w);
        }
        w.WriteEndArray();
    }

    // ---- Assign (policies, hostility, medical care) --------------------------------------------------

    sealed class PolicyCol
    {
        public string key, header, tracker;
        public string[] current, database, all;
    }

    static readonly PolicyCol[] policyCols =
    {
        new PolicyCol { key = "outfit", header = "Apparel", tracker = "outfits", current = new[] { "CurrentApparelPolicy", "CurrentOutfit" },
            database = new[] { "outfitDatabase" }, all = new[] { "AllOutfits", "AllPolicies" } },
        new PolicyCol { key = "food", header = "Food", tracker = "foodRestriction", current = new[] { "CurrentFoodPolicy", "CurrentFoodRestriction" },
            database = new[] { "foodRestrictionDatabase" }, all = new[] { "AllFoodRestrictions", "AllPolicies" } },
        new PolicyCol { key = "drugs", header = "Drugs", tracker = "drugs", current = new[] { "CurrentPolicy" },
            database = new[] { "drugPolicyDatabase" }, all = new[] { "AllPolicies" } },
        new PolicyCol { key = "reading", header = "Reading", tracker = "reading", current = new[] { "CurrentPolicy" },
            database = new[] { "readingPolicyDatabase" }, all = new[] { "AllReadingPolicies", "AllPolicies" } },
    };

    static IList PolicyList(PolicyCol c)
    {
        object g = game.GetType("Verse.Current")?.GetProperty("Game", All)?.GetValue(null);
        object db = Mem(g, c.database);
        return Mem(db, c.all) as IList ?? (Mem(db, c.all) is IEnumerable e ? List(e) : null);
    }

    static void WriteEnumList(Utf8JsonWriter w, string name, Type enumType)
    {
        var values = new List<object>();
        foreach (object v in Enum.GetValues(enumType)) values.Add(v);
        panelLists[name] = values;
        w.WriteStartArray(name);
        foreach (object v in values) w.WriteStringValue(Pretty(v.ToString()));
        w.WriteEndArray();
    }

    static string Pretty(string s)
    {
        var sb = new System.Text.StringBuilder();
        for (int i = 0; i < s.Length; i++)
        {
            if (i > 0 && char.IsUpper(s[i]) && !char.IsUpper(s[i - 1])) sb.Append(' ');
            sb.Append(i > 0 && char.IsUpper(s[i]) && !char.IsUpper(s[i - 1]) ? char.ToLowerInvariant(s[i]) : s[i]);
        }
        return sb.ToString();
    }

    static void WriteAssign(Utf8JsonWriter w, object map)
    {
        List<object> pawns = Colonists(map);
        object sample = pawns.Count > 0 ? pawns[0] : null;
        w.WriteString("title", "Assign");
        var cols = new List<KeyValuePair<string, string>>();
        var used = new List<PolicyCol>();
        foreach (PolicyCol c in policyCols)
        {
            if (sample == null || Mem(sample, c.tracker) == null) continue;
            IList list = PolicyList(c);
            if (list == null) continue;
            WriteList(w, c.key, list, null);
            cols.Add(new KeyValuePair<string, string>(c.key, c.header));
            used.Add(c);
        }
        object ps0 = Mem(sample, "playerSettings");
        object hostility = Mem(ps0, "hostilityResponse");
        object med = Mem(ps0, "medCare");
        if (hostility != null) { WriteEnumList(w, "hostility", hostility.GetType()); cols.Add(new KeyValuePair<string, string>("hostility", "Hostility")); }
        if (med != null) { WriteEnumList(w, "med", med.GetType()); cols.Add(new KeyValuePair<string, string>("med", "Medicine")); }
        WriteCols(w, cols);
        w.WriteStartArray("rows");
        foreach (object p in pawns)
        {
            RowHead(w, p);
            foreach (PolicyCol c in used)
            {
                object cur = Mem(Mem(p, c.tracker), c.current);
                ChoiceCell(w, c.key, cur == null ? -1 : panelLists[c.key].IndexOf(cur));
            }
            object ps = Mem(p, "playerSettings");
            if (hostility != null) ChoiceCell(w, "hostility", panelLists["hostility"].IndexOf(Mem(ps, "hostilityResponse")));
            if (med != null) ChoiceCell(w, "med", panelLists["med"].IndexOf(Mem(ps, "medCare")));
            RowEnd(w);
        }
        w.WriteEndArray();
    }

    // ---- Animals -------------------------------------------------------------------------------------

    static void WriteAnimals(Utf8JsonWriter w, object map)
    {
        List<object> animals = ColonyAnimals(map);
        List<object> colonists = Colonists(map);
        List<object> areas = Areas(map);
        object sample = animals.Count > 0 ? Mem(animals[0], "playerSettings") : null;
        w.WriteString("title", "Animals");
        WriteList(w, "masters", colonists, "None");
        WriteList(w, "areas", areas, "Unrestricted");
        object med = Mem(sample, "medCare");
        if (med != null) WriteEnumList(w, "med", med.GetType());
        var cols = new List<KeyValuePair<string, string>> {
            new KeyValuePair<string, string>("master", "Master"),
            new KeyValuePair<string, string>("followD", "Follow drafted"),
            new KeyValuePair<string, string>("followF", "Follow work"),
            new KeyValuePair<string, string>("area", "Allowed area") };
        if (med != null) cols.Add(new KeyValuePair<string, string>("med", "Medicine"));
        WriteCols(w, cols);
        w.WriteStartArray("rows");
        foreach (object a in animals)
        {
            object ps = Mem(a, "playerSettings");
            if (ps == null) continue;
            RowHead(w, a);
            object master = Mem(ps, "Master", "master");
            ChoiceCell(w, "masters", master == null ? 0 : colonists.IndexOf(master) + 1);
            BoolCell(w, Mem(ps, "followDrafted") is bool fd && fd);
            BoolCell(w, Mem(ps, "followFieldwork") is bool ff && ff);
            ChoiceCell(w, "areas", AreaIndex(a, areas));
            if (med != null) ChoiceCell(w, "med", panelLists["med"].IndexOf(Mem(ps, "medCare")));
            RowEnd(w);
        }
        w.WriteEndArray();
    }

    // ---- Info: the selected pawn ---------------------------------------------------------------------

    static void Line(Utf8JsonWriter w, string label, string value, float bar = -1f)
    {
        w.WriteStartObject();
        w.WriteString("l", StripTags(label ?? ""));
        if (!string.IsNullOrEmpty(value)) w.WriteString("v", StripTags(value));
        if (bar >= 0f) w.WriteNumber("bar", Math.Round(Math.Clamp(bar, 0f, 1f), 2));
        w.WriteEndObject();
    }

    static float Float(object o) { try { return o == null ? -1f : Convert.ToSingle(o); } catch { return -1f; } }

    static void Section(Utf8JsonWriter w, string title, Action body)
    {
        w.WriteStartObject();
        w.WriteString("h", title);
        w.WriteStartArray("lines");
        try { body(); } catch (Exception e) { LogOnce("info" + title, "info " + title + ": " + (e.InnerException ?? e).Message); }
        w.WriteEndArray();
        w.WriteEndObject();
    }

    static void WriteInfo(Utf8JsonWriter w)
    {
        IList sel = SelectedObjects();
        object p = sel != null && sel.Count == 1 ? sel[0] : null;
        if (p == null || tPawn == null || !tPawn.IsInstanceOfType(p)) { w.WriteString("title", "Select a colonist"); return; }
        w.WriteString("title", Label(p));
        w.WriteStartArray("sections");

        Section(w, "Overview", () =>
        {
            object story = Mem(p, "story");
            string title = Mem(story, "TitleCap", "Title") as string;
            object age = Mem(Mem(p, "ageTracker"), "AgeBiologicalYears");
            Line(w, "Who", (title ?? "") + (age != null ? (title != null ? ", " : "") + "age " + age : ""));
            string job = null;
            try { job = Invoke(Mem(Mem(p, "jobs"), "curDriver"), "GetReport") as string; } catch { }
            if (!string.IsNullOrEmpty(job)) Line(w, "Doing", job);
            float health = Float(Mem(Mem(Mem(p, "health"), "summaryHealth"), "SummaryHealthPercent"));
            if (health >= 0) Line(w, "Health", (int)Math.Round(health * 100) + "%", health);
            object mood = Mem(Mem(p, "needs"), "mood");
            float m = Float(Mem(mood, "CurLevelPercentage"));
            if (m >= 0) Line(w, "Mood", (int)Math.Round(m * 100) + "%", m);
        });

        Section(w, "Needs", () =>
        {
            foreach (object n in List(Mem(Mem(p, "needs"), "AllNeeds")))
            {
                if (Mem(n, "ShowOnNeedList") is bool show && !show) continue;
                float v = Float(Mem(n, "CurLevelPercentage"));
                Line(w, Label(n), v >= 0 ? (int)Math.Round(v * 100) + "%" : null, v);
            }
        });

        Section(w, "Skills", () =>
        {
            foreach (object s in List(Mem(Mem(p, "skills"), "skills")))
            {
                object def = Mem(s, "def");
                string name = Mem(def, "skillLabel") as string ?? Label(def);
                if (!string.IsNullOrEmpty(name)) name = char.ToUpperInvariant(name[0]) + name.Substring(1);
                if (Mem(s, "TotallyDisabled") is bool off && off) { Line(w, name, "—"); continue; }
                int level = Convert.ToInt32(Mem(s, "Level", "levelInt") ?? 0);
                string passion = Mem(s, "passion")?.ToString();
                string fire = passion == "Major" ? " 🔥🔥" : passion == "Minor" ? " 🔥" : "";
                Line(w, name + fire, level.ToString(), level / 20f);
            }
        });

        Section(w, "Health", () =>
        {
            foreach (object h in List(Mem(Mem(Mem(p, "health"), "hediffSet"), "hediffs")))
            {
                if (Mem(h, "Visible") is bool vis && !vis) continue;
                object part = Mem(h, "Part");
                Line(w, Label(h), part != null ? Label(part) : "whole body");
            }
        });

        Section(w, "Gear", () =>
        {
            foreach (object e in List(Mem(Mem(p, "equipment"), "AllEquipmentListForReading"))) Line(w, Label(e), "equipped");
            foreach (object a in List(Mem(Mem(p, "apparel"), "WornApparel"))) Line(w, Label(a), "worn");
            foreach (object i in List(Mem(Mem(p, "inventory"), "innerContainer"))) Line(w, Label(i), "carried");
        });

        Section(w, "Bio", () =>
        {
            object story = Mem(p, "story");
            object gender = Mem(p, "gender");
            foreach (string slot in new[] { "Childhood", "Adulthood" })
            {
                object b = Mem(story, slot);
                if (b == null) continue;
                string t = null;
                try { t = gender != null ? Invoke(b, "TitleCapFor", gender) as string : null; } catch { }
                Line(w, slot, t ?? Mem(b, "title") as string ?? Label(b));
            }
            foreach (object t in List(Mem(Mem(story, "traits"), "allTraits"))) Line(w, "Trait", Label(t));
        });

        w.WriteEndArray();
    }

    // ---- Wildlife: hunt and tame -----------------------------------------------------------------------

    static object Designator(string typeName)
    {
        Type t = FindType(typeName);
        try { return t != null ? Activator.CreateInstance(t) : null; } catch { return null; }
    }

    static object DesignationDef(string name)
    {
        Type t = FindType("DesignationDefOf");
        return t?.GetField(name, All)?.GetValue(null);
    }

    static object DesignationOn(object map, object thing, object def)
    {
        object dm = Mem(map, "designationManager");
        return dm != null && def != null ? InvokeOpt(dm, dm.GetType(), "DesignationOn", thing, def) : null;
    }

    static bool Accepts(object designator, object thing)
    {
        object report = designator != null ? InvokeOpt(designator, designator.GetType(), "CanDesignateThing", thing) : null;
        return Mem(report, "Accepted", "accepted") is bool ok && ok;
    }

    static void DesignationCell(Utf8JsonWriter w, object map, object pawn, object def, object designator)
    {
        bool on = DesignationOn(map, pawn, def) != null;
        w.WriteStartObject();
        w.WriteString("t", "bool");
        w.WriteBoolean("v", on);
        if (!on && !Accepts(designator, pawn)) w.WriteBoolean("d", true);
        w.WriteEndObject();
    }

    static void WriteWildlife(Utf8JsonWriter w, object map)
    {
        object hunt = DesignationDef("Hunt"), tame = DesignationDef("Tame");
        object dHunt = Designator("Designator_Hunt"), dTame = Designator("Designator_Tame");
        w.WriteString("title", "Wildlife");
        WriteCols(w, new List<KeyValuePair<string, string>> {
            new KeyValuePair<string, string>("hunt", "Hunt"),
            new KeyValuePair<string, string>("tame", "Tame") });
        w.WriteStartArray("rows");
        foreach (object p in List(Mem(Mem(map, "mapPawns"), "AllPawnsSpawned")))
        {
            if (!(Mem(Mem(p, "RaceProps"), "Animal") is bool a) || !a || Mem(p, "Faction") != null) continue;
            RowHead(w, p);
            DesignationCell(w, map, p, hunt, dHunt);
            DesignationCell(w, map, p, tame, dTame);
            RowEnd(w);
        }
        w.WriteEndArray();
    }

    static void ToggleDesignation(object map, object pawn, string defName, string designatorType, bool on)
    {
        object def = DesignationDef(defName);
        object existing = DesignationOn(map, pawn, def);
        object dm = Mem(map, "designationManager");
        if (!on) { if (existing != null) InvokeOpt(dm, dm.GetType(), "RemoveDesignation", existing); return; }
        if (existing != null) return;
        object d = Designator(designatorType);
        if (Accepts(d, pawn)) InvokeOpt(d, d.GetType(), "DesignateThing", pawn);
    }

    // ---- lists: research, quests, factions, history -----------------------------------------------------
    // "groups": [{h, fold?, items: [{k, l, sub?, bar?, st?, desc?, act?}]}]; an item with act is chosen by
    // a tap ({"c":"cell","col":"pick","row":k}); the others show their description.

    static void Item(Utf8JsonWriter w, string key, string label, string sub, float bar, string state, string desc, bool act)
    {
        w.WriteStartObject();
        w.WriteString("k", key ?? "");
        w.WriteString("l", StripTags(label ?? ""));
        if (!string.IsNullOrEmpty(sub)) w.WriteString("sub", StripTags(sub));
        if (bar >= 0) w.WriteNumber("bar", Math.Round(Math.Clamp(bar, 0f, 1f), 3));
        if (state != null) w.WriteString("st", state);
        if (!string.IsNullOrEmpty(desc)) w.WriteString("desc", StripTags(desc.Length > 1500 ? desc.Substring(0, 1500) : desc));
        if (act) w.WriteBoolean("act", true);
        w.WriteEndObject();
    }

    static void Group(Utf8JsonWriter w, string title, bool fold, Action items)
    {
        w.WriteStartObject();
        w.WriteString("h", title);
        if (fold) w.WriteBoolean("fold", true);
        w.WriteStartArray("items");
        try { items(); } catch (Exception e) { LogOnce("group" + title, "list " + title + ": " + (e.InnerException ?? e).Message); }
        w.WriteEndArray();
        w.WriteEndObject();
    }

    static object ResearchManager() => Get(tFind?.GetProperty("ResearchManager", All), null);

    static object CurrentResearch()
    {
        object rm = ResearchManager();
        if (rm == null) return null;
        object cur = null;
        try { cur = InvokeOpt(rm, rm.GetType(), "GetProject"); } catch { }
        return cur ?? Mem(rm, "currentProj", "CurrentProject");
    }

    // Research as the game's tree: each project at its researchViewX/Y (the game draws 190 x 100 px per
    // unit, a node 140 x 50), lines to its prerequisites. Descriptions only for the chosen node.
    static string researchTab, researchSel;

    static bool ResearchVisible(object p, object cur, object difficulty)
    {
        if (ReferenceEquals(p, cur) || difficulty == null) return true;
        object hideWhen = Mem(p, "hideWhen");
        if (hideWhen == null) return true;
        try { return !(InvokeOpt(difficulty, difficulty.GetType(), "AllowedBy", hideWhen) is bool b) || b; } catch { return true; }
    }

    static string ResearchState(object p, object cur)
    {
        if (ReferenceEquals(p, cur)) return "cur";
        if (Mem(p, "IsFinished") is bool f && f) return "done";
        if (Mem(p, "CanStartNow") is bool c && c) return "avail";
        return "locked";
    }

    static void WriteResearch(Utf8JsonWriter w)
    {
        w.WriteString("title", "Research");
        object cur = CurrentResearch();
        object difficulty = Mem(FindProp("Storyteller"), "difficulty");
        var visible = new List<object>();
        IList all = DefList("ResearchProjectDef");
        if (all != null) foreach (object p in all) if (ResearchVisible(p, cur, difficulty)) visible.Add(p);

        IList tabs = DefList("ResearchTabDef");
        var tabIds = new List<string>();
        w.WriteStartArray("tabs");
        if (tabs != null) foreach (object t in tabs)
        {
            string id = DefName(t);
            bool any = false;
            foreach (object p in visible) if (ReferenceEquals(Mem(p, "tab"), t)) { any = true; break; }
            if (!any) continue;
            tabIds.Add(id);
            w.WriteStartObject();
            w.WriteString("id", id);
            w.WriteString("l", Label(t));
            w.WriteEndObject();
        }
        w.WriteEndArray();
        if (researchTab == null || !tabIds.Contains(researchTab))
            researchTab = cur != null && Mem(cur, "tab") is object ct ? DefName(ct) : tabIds.Count > 0 ? tabIds[0] : null;
        if (researchTab != null) w.WriteString("tab", researchTab);
        if (cur != null) w.WriteString("cur", DefName(cur));

        object sel = null;
        w.WriteStartArray("nodes");
        foreach (object p in visible)
        {
            if (DefName(Mem(p, "tab")) != researchTab) continue;
            string k = DefName(p);
            if (k == researchSel) sel = p;
            string st = ResearchState(p, cur);
            bool hidden = st == "locked" && Mem(p, "IsHidden") is bool h && h;
            w.WriteStartObject();
            w.WriteString("k", k);
            w.WriteString("l", hidden ? "???" : Label(p));
            w.WriteNumber("x", Math.Round(Float(Mem(p, "ResearchViewX", "researchViewX")), 2));
            w.WriteNumber("y", Math.Round(Float(Mem(p, "ResearchViewY", "researchViewY")), 2));
            w.WriteString("st", st);
            float prog = Float(Mem(p, "ProgressPercent"));
            if (prog > 0 && st != "done") w.WriteNumber("p", Math.Round(prog, 3));
            w.WriteStartArray("pre");
            foreach (object pre in List(Mem(p, "prerequisites"))) w.WriteStringValue(DefName(pre));
            w.WriteEndArray();
            w.WriteEndObject();
        }
        w.WriteEndArray();

        if (sel != null)
        {
            string st = ResearchState(sel, cur);
            w.WriteStartObject("sel");
            w.WriteString("k", DefName(sel));
            w.WriteString("l", Label(sel));
            w.WriteString("st", st);
            object cost = Mem(sel, "CostApparent", "Cost", "baseCost");
            if (cost != null) w.WriteNumber("cost", Math.Round(Convert.ToSingle(cost)));
            w.WriteNumber("p", Math.Round(Float(Mem(sel, "ProgressPercent")), 3));
            string desc = Mem(sel, "description") as string;
            if (!string.IsNullOrEmpty(desc)) w.WriteString("d", StripTags(desc));
            if (st == "locked")
            {
                var why = new List<string>();
                foreach (object pre in List(Mem(sel, "prerequisites")))
                    if (!(Mem(pre, "IsFinished") is bool f && f)) why.Add("needs " + Label(pre));
                object bench = Mem(sel, "requiredResearchBuilding");
                if (bench != null && Mem(sel, "PlayerHasAnyAppropriateResearchBench") is bool hb && !hb) why.Add("needs a " + Label(bench));
                if (Mem(sel, "TechprintRequirementMet") is bool tp && !tp) why.Add("needs techprints (" + Mem(sel, "TechprintsApplied") + "/" + Mem(sel, "TechprintCount") + ")");
                if (why.Count > 0) w.WriteString("why", string.Join(", ", why));
            }
            w.WriteEndObject();
        }
    }

    static void WriteQuests(Utf8JsonWriter w)
    {
        w.WriteString("title", "Quests");
        w.WriteString("note", "Accepting a quest still happens on the top screen.");
        List<object> quests = List(Mem(FindProp("QuestManager"), "QuestsListForReading", "quests"));
        var open = new List<object>(); var active = new List<object>(); var ended = new List<object>();
        foreach (object q in quests)
        {
            if (Mem(q, "hidden") is bool h && h) continue;
            string st = Mem(q, "State")?.ToString() ?? "";
            if (st == "NotYetAccepted") open.Add(q);
            else if (st == "Ongoing") active.Add(q);
            else ended.Add(q);
        }
        ended.Reverse();
        void Write(List<object> list, string state, int max)
        {
            int n = 0;
            foreach (object q in list)
            {
                if (n++ >= max) break;
                Item(w, Mem(q, "id")?.ToString(), Mem(q, "name")?.ToString() ?? Label(q), Pretty(Mem(q, "State")?.ToString() ?? ""), -1, state, Mem(q, "description")?.ToString(), false);
            }
        }
        w.WriteStartArray("groups");
        Group(w, "Available (" + open.Count + ")", false, () => Write(open, null, 100));
        Group(w, "Active (" + active.Count + ")", false, () => Write(active, "cur", 100));
        Group(w, "Ended", true, () => Write(ended, "done", 30));
        w.WriteEndArray();
    }

    static void WriteFactions(Utf8JsonWriter w)
    {
        w.WriteString("title", "Factions");
        object fm = FindProp("FactionManager");
        List<object> factions = List(Mem(fm, "AllFactionsVisibleInViewOrder", "AllFactionsVisible", "AllFactionsListForReading"));
        w.WriteStartArray("groups");
        Group(w, "Known factions", false, () =>
        {
            foreach (object f in factions)
            {
                if ((Mem(f, "IsPlayer") is bool pl && pl) || (Mem(f, "Hidden") is bool hid && hid)) continue;
                object goodwill = Mem(f, "PlayerGoodwill");
                object rel = Mem(f, "PlayerRelationKind");
                string sub = (rel != null ? Pretty(rel.ToString()) : "") + (goodwill != null ? " · goodwill " + goodwill : "");
                string st = rel?.ToString() == "Hostile" ? "bad" : rel?.ToString() == "Ally" ? "cur" : null;
                Item(w, Mem(f, "loadID")?.ToString(), Mem(f, "Name") as string ?? Label(f), sub, -1, st, Mem(Mem(f, "def"), "description") as string, false);
            }
        });
        w.WriteEndArray();
    }

    /** An IArchivable's text; Verse.Message implements the interface explicitly, so read it through the interface. */
    static string Archived(object a, string prop)
    {
        if (a == null) return null;
        object v = null;
        try { v = Mem(a, prop); } catch { }
        if (v == null)
        {
            Type iface = a.GetType().GetInterface("IArchivable");
            try { v = iface?.GetProperty(prop)?.GetValue(a); } catch { }
        }
        return v?.ToString();
    }

    static void WriteHistory(Utf8JsonWriter w)
    {
        w.WriteString("title", "History");
        List<object> items = List(Mem(FindProp("Archive"), "ArchivablesListForReading", "archivables"));
        w.WriteStartArray("groups");
        Group(w, "Messages and letters", false, () =>
        {
            int n = 0;
            for (int i = items.Count - 1; i >= 0 && n < 80; i--, n++)
            {
                object a = items[i];
                Item(w, i.ToString(), StripTags(Archived(a, "ArchivedLabel") ?? Label(a)), null, -1, null, Archived(a, "ArchivedTooltip"), false);
            }
        });
        w.WriteEndArray();
    }

    // ---- changes from the app ------------------------------------------------------------------------

    static void PanelCell(JsonElement c)
    {
        string panel = Str(c, "p"), col = Str(c, "col"), row = Str(c, "row");
        object map = Get(pCurrentMap, null);
        if (map == null || col == null) return;
        if (OverlayPanelCell(panel, row, col)) return;
        if (col == "prioMode")
        {
            object ps = Get(tFind?.GetProperty("PlaySettings", All), null);
            MemberInfo m = ps != null ? Settable(ps.GetType(), "useWorkPriorities") : null;
            if (m == null) return;
            SetMem(ps, m, Bool(c, "b"));
            foreach (object p in Colonists(map)) Invoke(Mem(p, "workSettings"), "Notify_UseWorkPrioritiesChanged");
            return;
        }
        if (col == "tab" && PanelFor(panel ?? "") == "research") { researchTab = row; researchSel = null; return; }
        if (col == "sel" && PanelFor(panel ?? "") == "research") { researchSel = row; return; }
        if (col == "pick")
        {
            if (PanelFor(panel ?? "") == "research" && row != null)
            {
                IList all = DefList("ResearchProjectDef");
                object rm = ResearchManager();
                if (all != null && rm != null) foreach (object p in all)
                    if (DefName(p) == row) { InvokeOpt(rm, rm.GetType(), "SetCurrentProject", p); break; }
            }
            return;
        }
        if (row == null || !panelRows.TryGetValue(row, out object pawn)) { Log(4, "panel row " + row + " is stale"); return; }
        if (col == "hunt" || col == "tame")
        {
            ToggleDesignation(map, pawn, col == "hunt" ? "Hunt" : "Tame", col == "hunt" ? "Designator_Hunt" : "Designator_Tame", Int(c, "v") != 0);
            return;
        }
        int v = Int(c, "v");
        if (col.StartsWith("w:"))
        {
            object def = null;
            foreach (object d in WorkTypes()) if (DefName(d) == col.Substring(2)) def = d;
            if (def != null) Invoke(Mem(pawn, "workSettings"), "SetPriority", def, Math.Clamp(v, 0, 4));
            return;
        }
        if (col == "hours")
        {
            IList assignments = DefList("TimeAssignmentDef");
            int hour = Int(c, "h");
            if (assignments != null && hour >= 0 && hour < 24 && v >= 0 && v < assignments.Count)
                Invoke(Mem(pawn, "timetable"), "SetAssignment", hour, assignments[v]);
            return;
        }
        object ps2 = Mem(pawn, "playerSettings");
        switch (col)
        {
            case "area":
            {
                List<object> areas = Areas(map);
                MemberInfo m = ps2 != null ? Settable(ps2.GetType(), "AreaRestrictionInPawnCurrentMap", "AreaRestriction") : null;
                if (m != null) SetMem(ps2, m, v <= 0 || v > areas.Count ? null : areas[v - 1]);
                return;
            }
            case "master":
            {
                List<object> colonists = Colonists(map);
                MemberInfo m = ps2 != null ? Settable(ps2.GetType(), "Master") : null;
                if (m != null) SetMem(ps2, m, v <= 0 || v > colonists.Count ? null : colonists[v - 1]);
                return;
            }
            case "followD": case "followF":
            {
                MemberInfo m = ps2 != null ? Settable(ps2.GetType(), col == "followD" ? "followDrafted" : "followFieldwork") : null;
                if (m != null) SetMem(ps2, m, v != 0);
                return;
            }
            case "hostility": case "med":
            {
                MemberInfo m = ps2 != null ? Settable(ps2.GetType(), col == "med" ? "medCare" : "hostilityResponse") : null;
                Type et = m is FieldInfo f ? f.FieldType : (m as PropertyInfo)?.PropertyType;
                if (m != null && et != null && et.IsEnum) SetMem(ps2, m, Enum.GetValues(et).GetValue(Math.Clamp(v, 0, Enum.GetValues(et).Length - 1)));
                return;
            }
        }
        foreach (PolicyCol pc in policyCols)
        {
            if (pc.key != col) continue;
            IList list = PolicyList(pc);
            object tracker = Mem(pawn, pc.tracker);
            MemberInfo m = tracker != null ? Settable(tracker.GetType(), pc.current) : null;
            if (m != null && list != null && v >= 0 && v < list.Count) SetMem(tracker, m, list[v]);
            return;
        }
    }
}
