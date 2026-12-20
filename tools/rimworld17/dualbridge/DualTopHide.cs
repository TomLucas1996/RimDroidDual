// RimDroidDualBridge: what the top screen leaves out while the second screen shows it — chosen in the
// second screen's settings ({"hide":{"bar","letters","alerts","res"}} with hello and hideTop).
//
// No game code is changed; each piece is kept from drawing by the data its draw code reads:
//  - letters: Letter.DrawButtonAt slides a letter in from above for one second after arrivalTime;
//    an arrivalTime far ahead puts the button far above the screen, fully transparent. The real time
//    is kept and put back.
//  - alerts: AlertsReadoutOnGUI draws the active alerts priority by priority, in PriosInDrawOrder
//    (built once): emptied, nothing is drawn; the alerts stay active and are listed below.
//  - resources: the categorized readout draws the categories in its RootThingCategories; the map
//    interface gets a second readout with none, and the categorized readout is chosen (in memory,
//    not saved) while it is hidden. The real readout and the player's choice come back after.

using System;
using System.Collections;
using System.Collections.Generic;
using System.Reflection;
using System.Text.Json;

internal static partial class DualBridge
{
    static volatile bool hideBar = true, hideLetters = true, hideAlerts = true, hideRes = true, hideLearn = true, hideHud = true;

    static void ReadHide(JsonElement msg)
    {
        if (!msg.TryGetProperty("hide", out JsonElement h) || h.ValueKind != JsonValueKind.Object) return;
        bool On(string k) => !h.TryGetProperty(k, out JsonElement v) || v.ValueKind != JsonValueKind.False;
        hideBar = On("bar");
        hideLetters = On("letters");
        hideAlerts = On("alerts");
        hideRes = On("res");
        hideLearn = On("learn");
        hideHud = On("hud");
        hideMsgs = On("msgs");
        if (h.TryGetProperty("zoomMin", out JsonElement z) && z.ValueKind == JsonValueKind.Number) zoomMin = (float)z.GetDouble();
        Log(4, "top screen hides: bar=" + hideBar + " letters=" + hideLetters + " alerts=" + hideAlerts + " resources=" + hideRes
               + " learning=" + hideLearn + " hud=" + hideHud + " messages=" + hideMsgs);
    }

    // ---- closest zoom: the camera config's sizeRange.min (the game: 11, Steam Deck 7.2) lowered while
    // the second screen is connected; each config's own value comes back when it is gone.

    static volatile float zoomMin = -1f;
    static readonly Dictionary<object, float> zoomOriginal = new Dictionary<object, float>(ReferenceEqualityComparer.Instance);

    static void ApplyZoom(bool connected)
    {
        try
        {
            object config = Mem(FindProp("CameraDriver"), "config");
            if (config == null) return;
            FieldInfo fRange = config.GetType().GetField("sizeRange", All);
            object range = fRange?.GetValue(config);
            FieldInfo fMin = range?.GetType().GetField("min", All);
            if (fMin == null) { LogOnce("zoomnames", "zoom: sizeRange not found"); return; }
            float cur = (float)fMin.GetValue(range);
            if (!zoomOriginal.TryGetValue(config, out float orig)) { orig = cur; zoomOriginal[config] = cur; }
            float want = connected && zoomMin > 0 ? Math.Min(orig, zoomMin) : orig;
            if (Math.Abs(cur - want) < 0.01f) return;
            fMin.SetValue(range, want);
            fRange.SetValue(config, range);
            Log(4, "closest zoom " + want + " (game " + orig + ")");
        }
        catch (Exception e) { LogOnce("zoom", "zoom failed: " + (e.InnerException ?? e).Message); }
    }

    static void ApplyOverlayHiding(bool want)
    {
        try { HideLetters(want && hideLetters); } catch (Exception e) { LogOnce("hideletters", "hiding letters failed: " + (e.InnerException ?? e).Message); }
        try { HideAlerts(want && hideAlerts); } catch (Exception e) { LogOnce("hidealerts", "hiding alerts failed: " + (e.InnerException ?? e).Message); }
        try { HideResources(want && hideRes); } catch (Exception e) { LogOnce("hideres", "hiding resources failed: " + (e.InnerException ?? e).Message); }
        try { HideLearning(want && hideLearn); } catch (Exception e) { LogOnce("hidelearn", "hiding the learning helper failed: " + (e.InnerException ?? e).Message); }
        try { HideHud(want && hideHud); } catch (Exception e) { LogOnce("hidehud", "hiding the map overlays failed: " + (e.InnerException ?? e).Message); }
    }

    // ---- learning helper: adaptive training off in memory (not saved), the player's choice back after.

    static bool? savedTraining;

    static void HideLearning(bool hide)
    {
        if (!hide && savedTraining == null) return;
        Type tPrefs = game.GetType("Verse.Prefs") ?? game.GetType("RimWorld.Prefs");
        object data = tPrefs?.GetField("data", All)?.GetValue(null);
        FieldInfo f = data?.GetType().GetField("adaptiveTrainingEnabled", All);
        if (f == null) { LogOnce("learnnames", "learning helper: preference not found"); return; }
        if (hide)
        {
            if (savedTraining != null) { if ((bool)f.GetValue(data)) f.SetValue(data, false); return; }
            savedTraining = (bool)f.GetValue(data);
            f.SetValue(data, false);
            Log(4, "learning helper hidden on top");
        }
        else
        {
            f.SetValue(data, savedTraining.Value);
            savedTraining = null;
            Log(4, "learning helper shown on top");
        }
    }

    // ---- the game's screenshot mode: the time and date controls, weather, temperature, the cursor's
    // readout, the colonist bar, messages and tooltips are not drawn (the game draws them together).

    static object hudHandler;
    static bool hudWasActive;

    static void HideHud(bool hide)
    {
        if (!hide && hudHandler == null) return;
        object handler = Mem(FindProp("UIRoot"), "screenshotMode");
        if (handler == null) return;
        PropertyInfo active = handler.GetType().GetProperty("Active", All);
        if (active == null) return;
        if (hide)
        {
            if (!ReferenceEquals(handler, hudHandler))
            {
                hudWasActive = (bool)active.GetValue(handler);
                hudHandler = handler;
                Log(4, "map overlays hidden on top");
            }
            if (!(bool)active.GetValue(handler)) active.SetValue(handler, true);
        }
        else
        {
            if (ReferenceEquals(handler, hudHandler)) active.SetValue(handler, hudWasActive);
            hudHandler = null;
            Log(4, "map overlays shown on top");
        }
    }

    // ---- letters ------------------------------------------------------------------------------------

    const float FarAhead = 1e9f;
    static Dictionary<object, float> letterTimes = new Dictionary<object, float>(ReferenceEqualityComparer.Instance);
    static bool lettersHidden;

    static void HideLetters(bool hide)
    {
        if (!hide && !lettersHidden) return;
        object stack = FindProp("LetterStack");
        if (stack == null) return;
        List<object> letters = List(Mem(stack, "LettersListForReading", "letters"));
        object bundle = Mem(stack, "BundleLetter");
        if (bundle != null) letters.Add(bundle);
        var kept = new Dictionary<object, float>(ReferenceEqualityComparer.Instance);
        foreach (object l in letters)
        {
            FieldInfo f = l.GetType().GetField("arrivalTime", All);
            if (f == null) continue;
            float t = (float)f.GetValue(l);
            if (hide)
            {
                if (t != FarAhead) { kept[l] = t; f.SetValue(l, FarAhead); }
                else if (letterTimes.TryGetValue(l, out float old)) kept[l] = old;
            }
            else if (t == FarAhead) f.SetValue(l, letterTimes.TryGetValue(l, out float old) ? old : -100f);
        }
        letterTimes = hide ? kept : new Dictionary<object, float>(ReferenceEqualityComparer.Instance);
        if (hide != lettersHidden) Log(4, hide ? "letters hidden on top" : "letters shown on top");
        lettersHidden = hide;
    }

    // ---- alerts -------------------------------------------------------------------------------------

    static object hiddenAlertsReadout;
    static List<object> savedPrios;

    static void HideAlerts(bool hide)
    {
        if (!hide && savedPrios == null) return;
        object readout = FindProp("Alerts") ?? Mem(FindProp("UIRoot"), "alerts");
        IList prios = Mem(readout, "PriosInDrawOrder") as IList;
        if (prios == null) return;
        if (hide)
        {
            if (prios.Count == 0 && ReferenceEquals(readout, hiddenAlertsReadout)) return;
            savedPrios = new List<object>();
            foreach (object p in prios) savedPrios.Add(p);
            prios.Clear();
            hiddenAlertsReadout = readout;
            Log(4, "alerts hidden on top");
        }
        else
        {
            if (ReferenceEquals(readout, hiddenAlertsReadout) && prios.Count == 0)
                foreach (object p in savedPrios) prios.Add(p);
            savedPrios = null;
            hiddenAlertsReadout = null;
            Log(4, "alerts shown on top");
        }
    }

    // ---- resources ----------------------------------------------------------------------------------

    static object realReadout, emptyReadout, readoutOwner;
    static bool? savedCategorized;

    static void HideResources(bool hide)
    {
        if (!hide && realReadout == null && savedCategorized == null) return;
        object mapUI = Mem(FindProp("UIRoot"), "mapUI");
        FieldInfo fReadout = mapUI?.GetType().GetField("resourceReadout", All);
        Type tPrefs = game.GetType("Verse.Prefs") ?? game.GetType("RimWorld.Prefs");
        object data = tPrefs?.GetField("data", All)?.GetValue(null);
        FieldInfo fCat = data?.GetType().GetField("resourceReadoutCategorized", All);
        if (fReadout == null || fCat == null) { LogOnce("hideresnames", "resources: readout or preference not found"); return; }
        object cur = fReadout.GetValue(mapUI);
        if (hide)
        {
            if (cur != null && !ReferenceEquals(cur, emptyReadout))
            {
                object empty = Activator.CreateInstance(cur.GetType(), true);
                (Mem(empty, "RootThingCategories") as IList)?.Clear();
                realReadout = cur;
                emptyReadout = empty;
                readoutOwner = mapUI;
                fReadout.SetValue(mapUI, empty);
                Log(4, "resources hidden on top");
            }
            if (savedCategorized == null)
            {
                savedCategorized = (bool)fCat.GetValue(data);
                fCat.SetValue(data, true);
            }
        }
        else
        {
            if (realReadout != null && ReferenceEquals(mapUI, readoutOwner) && ReferenceEquals(cur, emptyReadout))
                fReadout.SetValue(mapUI, realReadout);
            realReadout = emptyReadout = readoutOwner = null;
            if (savedCategorized != null) { fCat.SetValue(data, savedCategorized.Value); savedCategorized = null; }
            Log(4, "resources shown on top");
        }
    }
}
