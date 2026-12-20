// SPDX-License-Identifier: GPL-3.0-or-later
//
// The storage settings of the selection (a stockpile zone, a shelf, ...) for the second screen:
// what the game's Storage tab shows (ITab_Storage, ThingFilterUI), as one level of the category
// tree at a time, plus priority, hit points and quality. Everything through reflection, as the
// rest of the bridge.
//
// state:   "store": { pri, pris[], hp?[min,max], q?[min,max], qn[], path[{k,l}], rows[{t,k,l,st,sub?}] }
//          t: c = category, d = thing, s = special filter; st: 0 off, 1 partial, 2 on
// command: "store" { a: open|up|toggle|pri|hp|q|all|none, ... }

using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using System.Text.Json;

internal static partial class DualBridge
{
    static object storeOwner;     // whose settings are shown; another selection starts at the root again
    static string storeCat;       // the category shown (defName); null: the root

    static Type tStoreParent, tThingWithComps, tThingCategoryDef, tFloatRange, tQualityRange, tQualityCategory, tStoragePriority;
    static MethodInfo mHiddenSpecial;

    static bool BindStorage()
    {
        if (tStoreParent != null) return true;
        tStoreParent = game.GetType("RimWorld.IStoreSettingsParent");
        tThingWithComps = game.GetType("Verse.ThingWithComps");
        tThingCategoryDef = game.GetType("Verse.ThingCategoryDef");
        tFloatRange = game.GetType("Verse.FloatRange");
        tQualityRange = game.GetType("RimWorld.QualityRange");
        tQualityCategory = game.GetType("RimWorld.QualityCategory");
        tStoragePriority = game.GetType("RimWorld.StoragePriority");
        mHiddenSpecial = game.GetType("Verse.Listing_TreeThingFilter")?.GetMethod("GetCachedHiddenSpecialFilters", All);
        return tStoreParent != null;
    }

    /** The storage settings owner of one selected object (the object or one of its comps), visible as a tab. */
    static object StoreParentOf(object o)
    {
        if (o == null || !BindStorage()) return null;
        object found = null;
        if (tStoreParent.IsInstanceOfType(o)) found = o;
        else if (tThingWithComps != null && tThingWithComps.IsInstanceOfType(o))
            foreach (object comp in List(Mem(o, "AllComps"))) if (tStoreParent.IsInstanceOfType(comp)) { found = comp; break; }
        if (found == null) return null;
        try { if (tStoreParent.GetProperty("StorageTabVisible")?.GetValue(found) is bool v && !v) return null; } catch { }
        return found;
    }

    sealed class StoreCtx
    {
        public object settings, filter, parentFilter, root;
        public IList hiddenRoot;
        public HashSet<string> ideoHidden = new HashSet<string>();
    }

    static StoreCtx StoreContext(object owner)
    {
        var x = new StoreCtx();
        x.settings = tStoreParent.GetMethod("GetStoreSettings").Invoke(owner, null);
        x.filter = Mem(x.settings, "filter");
        if (x.filter == null) return null;
        object parentSettings = null;
        try { parentSettings = tStoreParent.GetMethod("GetParentStoreSettings").Invoke(owner, null); } catch { }
        x.parentFilter = Mem(parentSettings, "filter");
        x.root = x.parentFilter != null ? Mem(x.parentFilter, "DisplayRootCategory") : Mem(x.filter, "RootNode");
        if (x.root == null) return null;
        try { x.hiddenRoot = mHiddenSpecial?.Invoke(null, new[] { x.root, x.parentFilter }) as IList; } catch { }
        try
        {
            if (game.GetType("Verse.ModsConfig")?.GetProperty("IdeologyActive", All)?.GetValue(null) is bool ideo && ideo)
                foreach (string n in new[] { "AllowVegetarian", "AllowCarnivore", "AllowCannibal", "AllowInsectMeat" }) x.ideoHidden.Add(n);
        }
        catch { }
        return x;
    }

    static bool Allows(object filter, object def) => Invoke(filter, "Allows", def) is bool b && b;

    static bool StoreVisible(StoreCtx x, object td)
    {
        if (!(Mem(td, "PlayerAcquirable") is bool acq) || !acq) return false;
        if (Mem(td, "virtualDefParent") != null) return false;
        if (x.parentFilter != null)
        {
            if (!Allows(x.parentFilter, td)) return false;
            if (Invoke(x.parentFilter, "IsAlwaysDisallowedDueToSpecialFilters", td) is bool d && d) return false;
        }
        return true;
    }

    static bool StoreSpecialVisible(StoreCtx x, object sf, object node)
    {
        if (x.parentFilter != null && !Allows(x.parentFilter, sf)) return false;
        if (x.ideoHidden.Contains(DefName(sf))) return false;
        if (Mem(x.filter, "OnlySpecialFilters") is bool only && only) return true;
        IList hidden = null;
        try { hidden = mHiddenSpecial?.Invoke(null, new[] { node, x.parentFilter }) as IList; } catch { }
        return hidden == null || !hidden.Contains(sf);
    }

    static bool StoreNodeVisible(StoreCtx x, object node)
    {
        object cat = Mem(node, "catDef");
        foreach (object td in List(Mem(cat, "DescendantThingDefs"))) if (StoreVisible(x, td)) return true;
        return false;
    }

    /** As Listing_TreeThingFilter.AllowanceStateOf: 0 off, 1 partial, 2 on. */
    static int StoreState(StoreCtx x, object node)
    {
        object cat = Mem(node, "catDef");
        int n = 0, on = 0, ns = 0, ons = 0;
        foreach (object td in List(Mem(cat, "DescendantThingDefs")))
            if (StoreVisible(x, td)) { n++; if (Allows(x.filter, td)) on++; }
        foreach (object sf in List(Mem(cat, "DescendantSpecialThingFilterDefs")))
            if (StoreSpecialVisible(x, sf, node)) { ns++; if (Allows(x.filter, sf)) ons++; }
        if (Mem(x.filter, "OnlySpecialFilters") is bool only && only) return ons == 0 ? 0 : ons < ns ? 1 : 2;
        if (on == 0) return 0;
        return n == on && ns == ons ? 2 : 1;
    }

    /** The node shown: the chosen category, if it lies under the root, else the root. */
    static object StoreNode(StoreCtx x)
    {
        if (storeCat == null) return x.root;
        object rootCat = Mem(x.root, "catDef");
        foreach (object def in AsObjects(DefList("ThingCategoryDef") ?? new List<object>()))
        {
            if (DefName(def) != storeCat) continue;
            for (object p = def; p != null; p = Mem(p, "parent"))
                if (ReferenceEquals(p, rootCat)) return Mem(def, "treeNode") ?? x.root;
        }
        storeCat = null;
        return x.root;
    }

    static void WriteStore(Utf8JsonWriter w, IList selected)
    {
        if (selected == null || selected.Count != 1) { storeOwner = null; return; }
        object owner;
        try { owner = StoreParentOf(selected[0]); } catch { owner = null; }
        if (owner == null) { storeOwner = null; return; }
        if (!ReferenceEquals(owner, storeOwner)) { storeOwner = owner; storeCat = null; }
        StoreCtx x;
        try { x = StoreContext(owner); }
        catch (Exception e) { LogOnce("storeCtx", "storage: " + e.Message); return; }
        if (x == null) return;

        w.WriteStartObject("store");
        try
        {
            object pri = Mem(x.settings, "Priority");
            w.WriteNumber("pri", pri != null ? Convert.ToInt32(pri) : 2);
            w.WriteStartArray("pris");
            MethodInfo priLabel = game.GetType("RimWorld.StoragePriorityUtility")?.GetMethod("Label", All);
            foreach (object v in Enum.GetValues(tStoragePriority))
            {
                string l = null;
                try { l = priLabel?.Invoke(null, new[] { v }) as string; } catch { }
                w.WriteStringValue(Cap(l ?? v.ToString()));
            }
            w.WriteEndArray();

            bool hpOk = Mem(x.filter, "allowedHitPointsConfigurable") is bool h1 && h1
                        && (x.parentFilter == null || Mem(x.parentFilter, "allowedHitPointsConfigurable") is bool h2 && h2);
            if (hpOk && Mem(x.filter, "AllowedHitPointsPercents") is object hp)
            {
                w.WriteStartArray("hp");
                w.WriteNumberValue(Math.Round(Convert.ToDouble(Mem(hp, "min") ?? 0f), 2));
                w.WriteNumberValue(Math.Round(Convert.ToDouble(Mem(hp, "max") ?? 1f), 2));
                w.WriteEndArray();
            }
            bool qOk = Mem(x.filter, "allowedQualitiesConfigurable") is bool q1 && q1
                       && (x.parentFilter == null || Mem(x.parentFilter, "allowedQualitiesConfigurable") is bool q2 && q2);
            if (qOk && Mem(x.filter, "AllowedQualityLevels") is object q)
            {
                w.WriteStartArray("q");
                w.WriteNumberValue(Convert.ToInt32(Mem(q, "min") ?? 0));
                w.WriteNumberValue(Convert.ToInt32(Mem(q, "max") ?? 6));
                w.WriteEndArray();
                w.WriteStartArray("qn");
                MethodInfo qLabel = game.GetType("RimWorld.QualityUtility")?.GetMethod("GetLabelShort", All);
                foreach (object v in Enum.GetValues(tQualityCategory))
                {
                    string l = null;
                    try { l = qLabel?.Invoke(null, new[] { v }) as string; } catch { }
                    w.WriteStringValue(Cap(l ?? v.ToString()));
                }
                w.WriteEndArray();
            }

            object node = StoreNode(x);
            // The way from the root down to the category shown.
            var path = new List<object>();
            object rootCat = Mem(x.root, "catDef");
            for (object c = Mem(node, "catDef"); c != null && !ReferenceEquals(c, rootCat); c = Mem(c, "parent")) path.Insert(0, c);
            w.WriteStartArray("path");
            foreach (object c in path)
            {
                w.WriteStartObject();
                w.WriteString("k", DefName(c));
                w.WriteString("l", Label(c));
                w.WriteEndObject();
            }
            w.WriteEndArray();

            w.WriteStartArray("rows");
            object cat = Mem(node, "catDef");
            object hiddenItems = null;
            try { hiddenItems = game.GetType("Verse.Find")?.GetProperty("HiddenItemsManager", All)?.GetValue(null); } catch { }
            foreach (object sf in List(Mem(cat, "childSpecialFilters")))
            {
                if (!StoreSpecialVisible(x, sf, node)) continue;
                w.WriteStartObject();
                w.WriteString("t", "s");
                w.WriteString("k", DefName(sf));
                w.WriteString("l", Label(sf));
                w.WriteNumber("st", Allows(x.filter, sf) ? 2 : 0);
                w.WriteEndObject();
            }
            foreach (object child in List(Mem(node, "ChildCategoryNodes")))
            {
                if (!StoreNodeVisible(x, child)) continue;
                object cd = Mem(child, "catDef");
                w.WriteStartObject();
                w.WriteString("t", "c");
                w.WriteString("k", DefName(cd));
                w.WriteString("l", Label(cd));
                w.WriteNumber("st", StoreState(x, child));
                w.WriteEndObject();
            }
            foreach (object td in List(Mem(cat, "SortedChildThingDefs")))
            {
                if (!StoreVisible(x, td)) continue;
                if (hiddenItems != null && Invoke(hiddenItems, "Hidden", td) is bool hid && hid) continue;   // not discovered yet
                w.WriteStartObject();
                w.WriteString("t", "d");
                w.WriteString("k", DefName(td));
                w.WriteString("l", Label(td));
                w.WriteNumber("st", Allows(x.filter, td) ? 2 : 0);
                w.WriteEndObject();
            }
            w.WriteEndArray();
        }
        catch (Exception e) { LogOnce("store", "storage: " + e.Message); }
        w.WriteEndObject();
    }

    static string Cap(string s) => string.IsNullOrEmpty(s) ? s : char.ToUpperInvariant(s[0]) + s.Substring(1);

    static object DefByName(string simpleType, string defName)
    {
        IList all = DefList(simpleType);
        if (all == null || defName == null) return null;
        foreach (object d in all) if (DefName(d) == defName) return d;
        return null;
    }

    static float Flt(JsonElement e, string name) =>
        e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out JsonElement v) && v.ValueKind == JsonValueKind.Number ? (float)v.GetDouble() : -1f;

    static void StoreCommand(JsonElement c)
    {
        IList selected = SelectedObjects();
        object owner = selected != null && selected.Count == 1 ? StoreParentOf(selected[0]) : null;
        if (owner == null) return;
        StoreCtx x = StoreContext(owner);
        if (x == null) return;
        switch (Str(c, "a"))
        {
            case "open":
                storeCat = Str(c, "k");
                break;
            case "up":
            {
                object node = StoreNode(x);
                object parent = Mem(Mem(node, "catDef"), "parent");
                storeCat = parent == null || ReferenceEquals(parent, Mem(x.root, "catDef")) ? null : DefName(parent);
                break;
            }
            case "toggle":
            {
                string t = Str(c, "t"), k = Str(c, "k");
                if (t == "d")
                {
                    object td = DefByName("ThingDef", k);
                    if (td != null) Invoke(x.filter, "SetAllow", td, !Allows(x.filter, td));
                }
                else if (t == "s")
                {
                    object sf = DefByName("SpecialThingFilterDef", k);
                    if (sf != null) Invoke(x.filter, "SetAllow", sf, !Allows(x.filter, sf));
                }
                else if (t == "c")
                {
                    object cd = DefByName("ThingCategoryDef", k);
                    object node = Mem(cd, "treeNode");
                    if (node != null)
                    {
                        bool on = StoreState(x, node) != 2;
                        foreach (MethodInfo m in x.filter.GetType().GetMethods(All))
                        {
                            ParameterInfo[] ps = m.GetParameters();
                            if (m.Name != "SetAllow" || ps.Length != 4 || !ps[0].ParameterType.IsInstanceOfType(cd)) continue;
                            m.Invoke(x.filter, new object[] { cd, on, null, x.hiddenRoot });
                            break;
                        }
                    }
                }
                break;
            }
            case "pri":
            {
                int v = Int(c, "v");
                if (v >= 1 && v <= 5)
                    x.settings.GetType().GetProperty("Priority", All)?.SetValue(x.settings, Enum.ToObject(tStoragePriority, (byte)v));
                break;
            }
            case "hp":
            {
                float a = Math.Clamp(Flt(c, "min"), 0f, 1f), b = Math.Clamp(Flt(c, "max"), 0f, 1f);
                if (a > b) (a, b) = (b, a);
                object range = Activator.CreateInstance(tFloatRange, a, b);
                x.filter.GetType().GetProperty("AllowedHitPointsPercents", All)?.SetValue(x.filter, range);
                break;
            }
            case "q":
            {
                int a = Math.Clamp(Int(c, "min"), 0, 6), b = Math.Clamp(Int(c, "max"), 0, 6);
                if (a > b) (a, b) = (b, a);
                object range = Activator.CreateInstance(tQualityRange, Enum.ToObject(tQualityCategory, (byte)a), Enum.ToObject(tQualityCategory, (byte)b));
                x.filter.GetType().GetProperty("AllowedQualityLevels", All)?.SetValue(x.filter, range);
                break;
            }
            case "all":
                foreach (MethodInfo m in x.filter.GetType().GetMethods(All))
                    if (m.Name == "SetAllowAll" && m.GetParameters().Length == 2) { m.Invoke(x.filter, new object[] { x.parentFilter, false }); break; }
                break;
            case "none":
                foreach (MethodInfo m in x.filter.GetType().GetMethods(All))
                    if (m.Name == "SetDisallowAll" && m.GetParameters().Length == 2) { m.Invoke(x.filter, new object[] { null, x.hiddenRoot }); break; }
                break;
        }
    }
}
