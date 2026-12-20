// SPDX-License-Identifier: GPL-3.0-or-later
//
// Three views of the second screen's top row, as panels ("panel" ids):
//   DualMessages  the messages (the top-left lines of the game), kept here as a log; hidden on the top
//                 screen by taking them out of the game's list once copied
//   DualWeather   date, season, temperature, weather and the map's conditions (heat wave ...)
//   DualOverlays  the game's play settings (zones, beauty, roofs, fertility ... the icons bottom right)
// The home state carries "msgN", the number of messages logged so far (unread ones: the app's count).

using System;
using System.Collections;
using System.Collections.Generic;
using System.Reflection;
using System.Text.Json;

internal static partial class DualBridge
{
    static volatile bool hideMsgs = true;
    static bool msgsHiddenNow;

    static readonly List<object> msgLog = new List<object>();
    static readonly List<DateTime> msgTimes = new List<DateTime>();
    static readonly HashSet<object> msgSeen = new HashSet<object>(ReferenceEqualityComparer.Instance);
    static int msgTotal;
    static List<object> panelMsgs = new List<object>();

    /** Copies new messages into the log; while hidden on top, takes them out of the game's list. */
    static void CollectMessages(bool hideOnTop)
    {
        Type tMessages = game.GetType("Verse.Messages");
        IList live = tMessages?.GetField("liveMessages", All)?.GetValue(null) as IList;
        if (live == null) return;
        foreach (object m in live)
        {
            if (m == null || !msgSeen.Add(m)) continue;
            msgLog.Add(m);
            msgTimes.Add(DateTime.UtcNow);
            msgTotal++;
        }
        while (msgLog.Count > 60) { msgSeen.Remove(msgLog[0]); msgLog.RemoveAt(0); msgTimes.RemoveAt(0); }
        if (hideOnTop && live.Count > 0) live.Clear();
        if (hideOnTop != msgsHiddenNow) { msgsHiddenNow = hideOnTop; Log(4, "messages " + (hideOnTop ? "hidden" : "shown") + " on top"); }
    }

    static string Ago(DateTime t)
    {
        double s = (DateTime.UtcNow - t).TotalSeconds;
        if (s < 60) return "now";
        if (s < 3600) return (int)(s / 60) + " min";
        return (int)(s / 3600) + " h";
    }

    static void WriteMessagesPanel(Utf8JsonWriter w)
    {
        panelMsgs = new List<object>();
        w.WriteString("title", "Messages");
        w.WriteStartArray("groups");
        w.WriteStartObject();
        w.WriteString("h", "Newest first");
        w.WriteStartArray("items");
        for (int i = msgLog.Count - 1; i >= 0; i--)
        {
            object m = msgLog[i];
            string text = Mem(m, "text") as string;
            if (string.IsNullOrEmpty(text)) continue;
            w.WriteStartObject();
            w.WriteString("k", panelMsgs.Count.ToString());
            w.WriteString("l", StripTags(text));
            w.WriteString("sub", Ago(msgTimes[i]));
            w.WriteBoolean("clip", true);   // two lines; a tap shows all of it
            object look = Mem(m, "lookTargets");
            if (look != null && Mem(look, "IsValid") is bool v && v) w.WriteBoolean("go", true);
            string def = DefName(Mem(m, "def") ?? "");
            if (def == "ThreatBig" || def == "ThreatSmall" || def == "NegativeEvent" || def == "NegativeHealthEvent" || def == "RejectInput")
                w.WriteString("st", "bad");
            w.WriteEndObject();
            panelMsgs.Add(m);
        }
        w.WriteEndArray();
        w.WriteEndObject();
        w.WriteEndArray();
        if (msgLog.Count == 0) w.WriteString("note", "No messages yet.");
    }

    static void WriteWeatherPanel(Utf8JsonWriter w, object map)
    {
        w.WriteString("title", "Weather & date");
        w.WriteStartArray("groups");
        w.WriteStartObject();
        w.WriteString("h", "Now");
        w.WriteStartArray("items");
        void Item(string k, string l, string sub, string desc = null)
        {
            if (string.IsNullOrEmpty(l)) return;
            w.WriteStartObject();
            w.WriteString("k", k);
            w.WriteString("l", l);
            if (!string.IsNullOrEmpty(sub)) w.WriteString("sub", sub);
            if (!string.IsNullOrEmpty(desc)) w.WriteString("desc", StripTags(desc));
            w.WriteEndObject();
        }
        try
        {
            Type genDate = game.GetType("RimWorld.GenDate") ?? game.GetType("Verse.GenDate");
            object tm = Get(pTickManager, null);
            object ticks = Mem(tm, "TicksAbs");
            object ticksAbs = ticks != null ? (object)Convert.ToInt64(ticks) : null;   // int; GenDate takes long
            object tile = Mem(map, "Tile");
            object longLat = null;
            try
            {
                object grid = FindProp("WorldGrid");
                longLat = grid != null && tile != null ? InvokeOpt(grid, grid.GetType(), "LongLatOf", tile) : null;
            }
            catch { }
            string date = genDate != null && ticksAbs != null && longLat != null
                ? (InvokeOpt(null, genDate, "DateFullStringWithHourAt", ticksAbs, longLat) ?? InvokeOpt(null, genDate, "DateReadoutStringAt", ticksAbs, longLat)) as string
                : null;
            Item("date", "Date", date != null ? StripTags(date) : null, DateTip(genDate, ticksAbs, longLat));
            Type localDate = game.GetType("RimWorld.GenLocalDate") ?? game.GetType("Verse.GenLocalDate");
            object season = localDate != null ? InvokeOpt(null, localDate, "Season", map) : null;
            Type seasonUtil = game.GetType("RimWorld.SeasonUtility");
            if (season != null)
                Item("season", "Season", StripTags((seasonUtil != null ? (InvokeOpt(null, seasonUtil, "LabelCap", season) ?? InvokeOpt(null, seasonUtil, "Label", season))?.ToString() : null) ?? season.ToString()));
        }
        catch (Exception e) { LogOnce("weatherdate", "weather panel date: " + e.Message); }
        try
        {
            object temp = Mem(Mem(map, "mapTemperature"), "OutdoorTemp");
            if (temp is float t)
            {
                Type genText = game.GetType("Verse.GenText");
                string ts = genText != null ? InvokeOpt(null, genText, "ToStringTemperature", t, "F0") as string : null;
                Item("temp", "Outdoor temperature", ts ?? Math.Round(t) + "°C");
            }
            object weather = Mem(Mem(map, "weatherManager"), "curWeather");
            if (weather != null) Item("weather", "Weather", Label(weather), Mem(weather, "description") as string);
        }
        catch (Exception e) { LogOnce("weathernow", "weather panel: " + e.Message); }
        w.WriteEndArray();
        w.WriteEndObject();

        w.WriteStartObject();
        w.WriteString("h", "Conditions");
        w.WriteStartArray("items");
        try
        {
            var conds = new List<object>();
            conds.AddRange(List(Mem(Mem(map, "gameConditionManager"), "ActiveConditions")));
            object world = game.GetType("Verse.Find")?.GetProperty("World", All)?.GetValue(null);
            conds.AddRange(List(Mem(Mem(world, "gameConditionManager"), "ActiveConditions")));
            int n = 0;
            foreach (object c in conds)
            {
                string left = null;
                try { left = Mem(c, "TicksLeft") is int tl && !(Mem(c, "Permanent") is bool perm && perm) ? Ticks(tl) : null; } catch { }
                string tip = null;
                try { tip = Mem(c, "TooltipString") as string; } catch { }
                Item("cond" + n++, Label(c), left, tip ?? (Mem(c, "Description") ?? Mem(Mem(c, "def"), "description")) as string);
            }
            if (n == 0) Item("none", "None", null);
        }
        catch (Exception e) { LogOnce("conditions", "weather panel conditions: " + e.Message); }
        w.WriteEndArray();
        w.WriteEndObject();
        w.WriteEndArray();
    }

    /** What the game's date readout shows on hover: time, days passed, the quadrums and their seasons. */
    static string DateTip(Type genDate, object ticksAbs, object longLat)
    {
        if (genDate == null || ticksAbs == null || longLat == null) return null;
        var sb = new System.Text.StringBuilder();
        try
        {
            float lon = (float)Mem(longLat, "x"), lat = (float)Mem(longLat, "y");
            object hour = InvokeOpt(null, genDate, "HourInteger", ticksAbs, lon);
            if (hour != null) sb.AppendLine("Time: " + hour + "h");
            object days = genDate.GetProperty("DaysPassed", All)?.GetValue(null);
            if (days != null) sb.AppendLine("Days passed: " + days);
            Type tQuad = game.GetType("RimWorld.Quadrum");
            Type qUtil = game.GetType("RimWorld.QuadrumUtility");
            Type sUtil = game.GetType("RimWorld.SeasonUtility");
            object cur = InvokeOpt(null, genDate, "Quadrum", ticksAbs, lon);
            if (tQuad != null && qUtil != null)
            {
                sb.AppendLine("Each quadrum lasts 15 days.");
                if (cur != null) sb.AppendLine("Now: " + InvokeOpt(null, qUtil, "Label", cur));
                sb.AppendLine();
                for (int i = 0; i < 4; i++)
                {
                    object q = Enum.ToObject(tQuad, i);
                    object season = InvokeOpt(null, qUtil, "GetSeason", q, lat);
                    string sl = season != null && sUtil != null ? InvokeOpt(null, sUtil, "LabelCap", season)?.ToString() : null;
                    sb.AppendLine(InvokeOpt(null, qUtil, "Label", q) + " - " + StripTags(sl ?? season?.ToString() ?? "?"));
                }
            }
        }
        catch (Exception e) { LogOnce("datetip", "date tip: " + (e.InnerException ?? e).Message); }
        return sb.ToString().TrimEnd();
    }

    static string Ticks(int ticks)
    {
        double days = ticks / 60000.0;
        if (days >= 1) return Math.Round(days, 1) + " days";
        return Math.Max(1, (int)Math.Round(ticks / 2500.0)) + " h";
    }

    // The play settings shown as the icons bottom right of the game (map view), in its order.
    static readonly string[][] OverlayFields =
    {
        new[] { "showZones", "Zones", "ShowZones" },
        new[] { "showBeauty", "Beauty", "ShowBeauty" },
        new[] { "showRoomStats", "Room stats", "ShowRoomStats" },
        new[] { "showColonistBar", "Colonist bar", "ShowColonistBar" },
        new[] { "showRoofOverlay", "Roofs", "ShowRoofOverlay" },
        new[] { "showFertilityOverlay", "Fertility", "ShowFertilityOverlay" },
        new[] { "showTerrainAffordanceOverlay", "Terrain affordance", "ShowTerrainAffordanceOverlay" },
        new[] { "showTemperatureOverlay", "Temperature", "ShowTemperatureOverlay" },
        new[] { "showPollutionOverlay", "Pollution", "ShowPollutionOverlay" },
        new[] { "autoHomeArea", "Auto home area", "AutoHomeArea" },
        new[] { "autoRebuild", "Auto rebuild", "AutoRebuild" },
        new[] { "showLearningHelper", "Learning helper", "ShowLearningHelper" },
    };

    static object PlaySettings() => game.GetType("Verse.Find")?.GetProperty("PlaySettings", All)?.GetValue(null);

    static void WriteOverlaysPanel(Utf8JsonWriter w)
    {
        object ps = PlaySettings();
        Type texButton = game.GetType("Verse.TexButton") ?? game.GetType("RimWorld.TexButton");
        bool biotech = game.GetType("Verse.ModsConfig")?.GetProperty("BiotechActive", All)?.GetValue(null) is bool b && b;
        w.WriteString("title", "Overlays");
        w.WriteStartArray("groups");
        w.WriteStartObject();
        w.WriteString("h", "Map");
        w.WriteStartArray("items");
        foreach (string[] o in OverlayFields)
        {
            if (o[0] == "showPollutionOverlay" && !biotech) continue;
            FieldInfo f = ps?.GetType().GetField(o[0], All);
            if (f == null || f.FieldType != typeof(bool)) continue;
            bool on = (bool)f.GetValue(ps);
            w.WriteStartObject();
            w.WriteString("k", o[0]);
            w.WriteString("l", o[1]);
            w.WriteString("sub", on ? "On" : "Off");
            w.WriteBoolean("act", true);
            if (on) w.WriteString("st", "cur");
            try
            {
                object tex = texButton?.GetField(o[2], All)?.GetValue(null);
                int ic = IconId(tex);
                if (ic >= 0) w.WriteNumber("ic", ic);
            }
            catch { }
            w.WriteEndObject();
        }
        w.WriteEndArray();
        w.WriteEndObject();
        w.WriteEndArray();
    }

    /** A tap in one of these panels; true if it was one of them. */
    static bool OverlayPanelCell(string panel, string row, string col)
    {
        if (panel == "DualMessages")
        {
            if (int.TryParse(row, out int i) && i >= 0 && i < panelMsgs.Count && col == "go")
            {
                object target = Mem(Mem(panelMsgs[i], "lookTargets"), "PrimaryTarget");
                Type jumper = (game.GetType("Verse.CameraJumper") ?? game.GetType("RimWorld.CameraJumper"));
                if (target != null && jumper != null) InvokeOpt(null, jumper, "TryJumpAndSelect", target);
            }
            return true;
        }
        if (panel == "DualOverlays")
        {
            object ps = PlaySettings();
            foreach (string[] o in OverlayFields)
            {
                if (o[0] != row) continue;
                FieldInfo f = ps?.GetType().GetField(o[0], All);
                if (f != null && f.FieldType == typeof(bool)) f.SetValue(ps, !(bool)f.GetValue(ps));
            }
            return true;
        }
        return panel == "DualWeather";
    }
}
